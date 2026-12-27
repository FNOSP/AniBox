// Package bridge —— smart_skip_loopback.go：NAS 本机硬盘权限受限文件的一次性回环 Range 代理。
//
// 背景：飞牛 fpk 以独立包用户（run-as: package）运行，当媒体目录/文件权限为 0640/0600/0700 或受共享文件夹 ACL 限制时，
// 包进程无法直接 open() 物理文件，但飞牛影视自身（127.0.0.1:5666/5667）具备完整读取权限。
//
// 安全护栏（严守「绝不碰网盘/远程挂载」铁律）：
//  1. 仅允许已通过四重本地硬盘鉴别（cloud_storage_type==0、非 .strm、/proc/self/mountinfo 非 FUSE/SMB/NFS/WebDAV）
//     的本机物理硬盘 mediaGUID 加入本次任务白名单；
//  2. 仅监听 127.0.0.1:0 随机回环端口 + 32 字节一次性随机 URL 令牌，任务结束立刻关闭；
//  3. 上游调用走 b.doFnOSRequest（自动处理 Authx 签名、5666→5667 HTTPS 自签重定向），
//     但若上游意外返回指向非私有/非回环外部主机的 301/302 重定向，立刻阻断并返回 403，杜绝任何外网/网盘流量。
package bridge

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"strings"
	"time"

	"fntvplus/internal/fnos"
)

type localLoopbackRangeProxy struct {
	server   *http.Server
	listener net.Listener
	token    string
	baseURL  string
}

func (b *Bridge) startLocalLoopbackRangeProxy(call fnOSCall, allowedMediaGUIDs map[string]bool) (*localLoopbackRangeProxy, error) {
	if b == nil || strings.TrimSpace(call.Authorization) == "" || len(allowedMediaGUIDs) == 0 {
		return nil, fmt.Errorf("缺少本机飞牛凭据或白名单 mediaGuid")
	}
	tokBytes := make([]byte, 16)
	if _, err := rand.Read(tokBytes); err != nil {
		return nil, err
	}
	token := hex.EncodeToString(tokBytes)

	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return nil, err
	}

	// 复制白名单，避免并发修改
	allowed := make(map[string]bool, len(allowedMediaGUIDs))
	for k, v := range allowedMediaGUIDs {
		if v && strings.TrimSpace(k) != "" {
			allowed[strings.TrimSpace(k)] = true
		}
	}

	mux := http.NewServeMux()
	mux.HandleFunc("/range/", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		rest := strings.TrimPrefix(r.URL.Path, "/range/")
		parts := strings.SplitN(rest, "/", 2)
		if len(parts) != 2 || parts[0] != token {
			http.Error(w, "forbidden", http.StatusForbidden)
			return
		}
		mediaGUID := strings.TrimSpace(parts[1])
		if mediaGUID == "" || !allowed[mediaGUID] {
			http.Error(w, "forbidden", http.StatusForbidden)
			return
		}

		upstreamBase := strings.TrimRight(b.effectiveUpstream(), "/")
		reqPath := "/v/api/v1/media/range/" + url.PathEscape(mediaGUID)
		hdr := make(http.Header)
		if authx := genAuthx("/v/api/v1/media/range/"+mediaGUID, ""); authx != "" {
			hdr.Set("Authx", authx)
		}
		hdr.Set("Authorization", call.Authorization)
		hdr.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
		ck := strings.TrimRight(call.Cookie, "; ")
		if ck != "" {
			hdr.Set("Cookie", ck+"; mode=relay")
		} else {
			hdr.Set("Cookie", "mode=relay")
		}
		if rng := strings.TrimSpace(r.Header.Get("Range")); rng != "" {
			hdr.Set("Range", rng)
		}

		resp, err := b.doFnOSLoopbackOnlyRequest(r.Context(), r.Method, upstreamBase+reqPath, hdr, call.Host)
		if err != nil {
			log.Printf("[smart-skip] 本机回环读取 media=%s 失败: %v", mediaGUID, err)
			http.Error(w, err.Error(), http.StatusBadGateway)
			return
		}
		defer resp.Body.Close()

		for _, h := range []string{"Content-Type", "Content-Length", "Content-Range", "Accept-Ranges", "ETag", "Last-Modified"} {
			if v := resp.Header.Get(h); v != "" {
				w.Header().Set(h, v)
			}
		}
		w.WriteHeader(resp.StatusCode)
		if r.Method == http.MethodHead {
			return
		}
		bufPtr := streamCopyBufPool.Get().(*[]byte)
		defer streamCopyBufPool.Put(bufPtr)
		_, _ = io.CopyBuffer(w, resp.Body, *bufPtr)
	})

	srv := &http.Server{
		Handler:           mux,
		ReadHeaderTimeout: 10 * time.Second,
	}
	go func() {
		_ = srv.Serve(ln)
	}()

	return &localLoopbackRangeProxy{
		server:   srv,
		listener: ln,
		token:    token,
		baseURL:  "http://" + ln.Addr().String(),
	}, nil
}

func (p *localLoopbackRangeProxy) URLFor(mediaGUID string) string {
	if p == nil || strings.TrimSpace(mediaGUID) == "" {
		return ""
	}
	return p.baseURL + "/range/" + p.token + "/" + url.PathEscape(strings.TrimSpace(mediaGUID))
}

func (p *localLoopbackRangeProxy) Close() {
	if p == nil {
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	_ = p.server.Shutdown(ctx)
	_ = p.listener.Close()
}

// doFnOSLoopbackOnlyRequest 仅允许访问本机/内网飞牛上游的 Range 请求，严禁跟随重定向到外部网盘 CDN。
func (b *Bridge) doFnOSLoopbackOnlyRequest(
	ctx context.Context,
	method, rawURL string,
	headers http.Header,
	host string,
) (*http.Response, error) {
	if ctx == nil {
		ctx = context.Background()
	}
	origBase := strings.TrimRight(b.effectiveUpstream(), "/")
	upstreamU, _ := url.Parse(origBase)
	curURL := rawURL
	healedOnce := false

	for hop := 0; hop <= maxFnOSRedirects; hop++ {
		curU, err := url.Parse(curURL)
		if err != nil {
			return nil, err
		}
		resp, err := sendFnOSOnce(ctx, fnStreamNoRedirectClient, method, curURL, nil, headers, host, true)
		if err != nil && hop == 0 && !healedOnce && origBase != "" && strings.HasPrefix(curURL, origBase) && fnos.IsLoopbackURL(origBase) {
			if newBase, ok := b.tryHealUpstream(ctx, origBase); ok && newBase != "" && newBase != origBase {
				healedOnce = true
				healedURL := newBase + strings.TrimPrefix(curURL, origBase)
				if hResp, hErr := sendFnOSOnce(ctx, fnStreamNoRedirectClient, method, healedURL, nil, headers, host, true); hErr == nil {
					resp, err = hResp, nil
					curURL = healedURL
					curU, _ = url.Parse(healedURL)
					origBase = newBase
					upstreamU, _ = url.Parse(newBase)
				}
			}
		}
		if err != nil && hop > 0 && curU != nil && !isLoopbackHostname(curU.Hostname()) {
			if port := curU.Port(); port != "" {
				fb := *curU
				fb.Host = net.JoinHostPort("127.0.0.1", port)
				if fbResp, fbErr := sendFnOSOnce(ctx, fnStreamNoRedirectClient, method, fb.String(), nil, headers, host, true); fbErr == nil {
					resp, err = fbResp, nil
					curU = &fb
					curURL = fb.String()
				}
			}
		}
		if err != nil {
			return nil, err
		}
		switch resp.StatusCode {
		case http.StatusMovedPermanently, http.StatusFound, http.StatusSeeOther,
			http.StatusTemporaryRedirect, http.StatusPermanentRedirect:
			loc := strings.TrimSpace(resp.Header.Get("Location"))
			_ = resp.Body.Close()
			if loc == "" || hop == maxFnOSRedirects {
				return nil, fmt.Errorf("飞牛上游重定向异常")
			}
			nextU, perr := curU.Parse(loc)
			if perr != nil {
				return nil, perr
			}
			// 安全红线：仅允许同源飞牛 HTTPS 升级（如 5666→5667），拒绝跳转到外网或云盘 CDN
			if !isSameFnOSUpgrade(nextU, curU, upstreamU, host) {
				return nil, fmt.Errorf("检测到外部重定向 (%s)，已阻断非本地媒体访问", nextU.Hostname())
			}
			curURL = nextU.String()
			continue
		default:
			return resp, nil
		}
	}
	return nil, fmt.Errorf("飞牛上游重定向次数过多")
}
