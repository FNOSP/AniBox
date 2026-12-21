// fnos_http.go —— 飞牛影视本机/内网专用 HTTP 客户端与 HTTP→HTTPS 重定向透明重放。
//
// 解决三类真机高频故障：
//  1. 飞牛 NAS 开启「强制 HTTPS 跳转（如 5666 → 5667）」且证书为自签或仅绑域名不含内网 IP SAN 时，
//     Go 默认 http.Client 校验证书报 x509: cannot validate certificate for <IP> because it doesn't contain any IP SANs；
//  2. 飞牛 5666 返回 301/302 跳转至 5667 时，标准库自动跟随会把 POST 降级为 GET（丢登录/查询 body）
//     并在跨端口跳转时剥离 Authorization / Cookie 头；
//  3. 用户若配置了全局 HTTP_PROXY 代理外网，标准 DefaultTransport 会把 127.0.0.1 / 内网 IP 请求错误送进代理。
//
// 本模块仅用于 AniBox 服务端访问本机/内网飞牛影视上游，外网请求（TMDB/BGM/Trakt 等）继续使用标准严格 TLS 校验的 b.client。
package bridge

import (
	"bytes"
	"context"
	"crypto/tls"
	"fmt"
	"log"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"strings"
	"time"

	"fntvplus/internal/fnos"
)

const maxFnOSRedirects = 4

// newFnOSClient 构造专用于连接飞牛影视上游的 HTTP 客户端：
//   - Proxy: nil（绝不走外网代理）；
//   - InsecureSkipVerify: true（容忍飞牛内网 IP / 127.0.0.1 自签或仅含域名 SAN 的证书）；
//   - CheckRedirect 禁止标准库自动跳转，由 doFnOSRequest 保留方法、body 与凭据精确重放。
func newFnOSClient(timeout time.Duration) *http.Client {
	return &http.Client{
		Timeout: timeout,
		Transport: &http.Transport{
			Proxy:               nil,
			DisableCompression:  false,
			TLSClientConfig:     &tls.Config{InsecureSkipVerify: true},
			MaxIdleConns:        64,
			MaxIdleConnsPerHost: 32,
			IdleConnTimeout:     90 * time.Second,
		},
		CheckRedirect: func(*http.Request, []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}
}

// fnStreamNoRedirectClient 流媒体/播放/字幕/HLS 专用的飞牛上游客户端（长超时 + 禁压缩 + 自签容忍）。
// 飞牛为网盘/STRM 或高码率 4K 片源冷启动转码（play/play）可能耗时 20~40 秒，超时放宽至 55 秒避免误杀。
var fnStreamNoRedirectClient = &http.Client{
	Timeout: 55 * time.Second,
	Transport: &http.Transport{
		Proxy:               nil,
		DisableCompression:  true,
		TLSClientConfig:     &tls.Config{InsecureSkipVerify: true},
		MaxIdleConns:        32,
		MaxIdleConnsPerHost: 16,
		IdleConnTimeout:     90 * time.Second,
	},
	CheckRedirect: func(*http.Request, []*http.Request) error {
		return http.ErrUseLastResponse
	},
}

func (b *Bridge) effectiveFnClient(override *http.Client) *http.Client {
	if override != nil {
		return override
	}
	if b != nil && b.fnClient != nil {
		return b.fnClient
	}
	return newFnOSClient(20 * time.Second)
}

// isSameFnOSUpgrade 判断重定向目标是否仍属于飞牛自身服务（典型场景：HTTP 5666 → HTTPS 5667）。
func isSameFnOSUpgrade(nextU, curU, upstreamU *url.URL, reqHost string) bool {
	if nextU == nil {
		return false
	}
	if !strings.HasPrefix(nextU.Path, "/v/") && nextU.Path != "/v" {
		return false
	}
	nh := strings.ToLower(strings.Trim(nextU.Hostname(), "[]"))
	if nh == "" {
		return true
	}
	if curU != nil && strings.EqualFold(nh, strings.Trim(curU.Hostname(), "[]")) {
		return true
	}
	if upstreamU != nil && strings.EqualFold(nh, strings.Trim(upstreamU.Hostname(), "[]")) {
		return true
	}
	if rh := strings.ToLower(strings.Trim(stripHostPort(reqHost), "[]")); rh != "" && rh == nh {
		return true
	}
	return isPrivateOrLoopbackHostname(nh)
}

func isPrivateOrLoopbackHostname(host string) bool {
	h := strings.ToLower(strings.Trim(strings.TrimSpace(host), "[]"))
	if h == "" {
		return false
	}
	if h == "localhost" || strings.HasSuffix(h, ".localhost") {
		return true
	}
	addr, err := netip.ParseAddr(h)
	if err != nil {
		return false
	}
	addr = addr.Unmap()
	return addr.IsLoopback() || addr.IsPrivate() || addr.IsLinkLocalUnicast() || addr.IsUnspecified()
}

// doFnOSRequest 向飞牛影视上游发起请求并透明处理强制 HTTP→HTTPS 重定向：
//   - 完整保留 HTTP Method（POST 绝不被 301/302 降级为 GET）、请求体与全部凭据头（Authx/Authorization/Cookie/Host）；
//   - 容忍飞牛 5667 自签证书及 IP 访问无 IP SAN 的证书；
//   - 若重定向到局域网 IP:端口 因防火墙/回环路由不可达，自动回退尝试同端口 127.0.0.1（保留原 Host）。
func (b *Bridge) doFnOSRequest(
	ctx context.Context,
	client *http.Client,
	method, rawURL string,
	body []byte,
	headers http.Header,
	host string,
) (*http.Response, error) {
	if ctx == nil {
		ctx = context.Background()
	}
	cli := b.effectiveFnClient(client)
	origBase := strings.TrimRight(b.effectiveUpstream(), "/")
	upstreamU, _ := url.Parse(origBase)

	curURL := rawURL
	sendWithCreds := true
	healedOnce := false
	for hop := 0; hop <= maxFnOSRedirects; hop++ {
		curU, err := url.Parse(curURL)
		if err != nil {
			return nil, err
		}
		resp, err := sendFnOSOnce(ctx, cli, method, curURL, body, headers, host, sendWithCreds)
		if err != nil && hop == 0 && !healedOnce && origBase != "" && strings.HasPrefix(curURL, origBase) && fnos.IsLoopbackURL(origBase) {
			// 本机回环上游连接失败（例如旧配置残留死端口 127.0.0.1:17777、用户改了飞牛端口、或开机晚启动）：
			// 触发一次自动发现真实飞牛上游并透明重试本次请求。
			if newBase, ok := b.tryHealUpstream(ctx, origBase); ok && newBase != "" && newBase != origBase {
				healedOnce = true
				healedURL := newBase + strings.TrimPrefix(curURL, origBase)
				if hResp, hErr := sendFnOSOnce(ctx, cli, method, healedURL, body, headers, host, sendWithCreds); hErr == nil {
					resp, err = hResp, nil
					curURL = healedURL
					curU, _ = url.Parse(healedURL)
					origBase = newBase
					upstreamU, _ = url.Parse(newBase)
				}
			}
		}
		if err != nil && hop > 0 && curU != nil && !isLoopbackHostname(curU.Hostname()) {
			// 重定向指向局域网 IP（如 https://192.168.0.201:5667）但本机无法直拨自身外网卡 IP 时，
			// 回退同端口 127.0.0.1（保留原 Host）重试一次。
			if port := curU.Port(); port != "" {
				fb := *curU
				fb.Host = net.JoinHostPort("127.0.0.1", port)
				if fbResp, fbErr := sendFnOSOnce(ctx, cli, method, fb.String(), body, headers, host, sendWithCreds); fbErr == nil {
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
			if loc == "" || hop == maxFnOSRedirects {
				return resp, nil
			}
			nextU, perr := curU.Parse(loc)
			if perr != nil {
				return resp, nil
			}
			_ = resp.Body.Close()
			if sendWithCreds && !isSameFnOSUpgrade(nextU, curU, upstreamU, host) {
				// 跳往非飞牛外部主机：停止附带飞牛凭据与 Authx
				sendWithCreds = false
			}
			curURL = nextU.String()
			continue
		default:
			return resp, nil
		}
	}
	return nil, fmt.Errorf("飞牛上游重定向次数过多")
}

func isLoopbackHostname(host string) bool {
	h := strings.ToLower(strings.Trim(strings.TrimSpace(host), "[]"))
	if h == "localhost" || h == "127.0.0.1" || h == "::1" {
		return true
	}
	if addr, err := netip.ParseAddr(h); err == nil {
		return addr.Unmap().IsLoopback()
	}
	return false
}

// tryHealUpstream 在本机回环飞牛上游不可达时按需重新探测真实飞牛端口并热更新内存与死配置。
// 带 10 秒冷却节流，防并发风暴；仅针对本机回环地址生效，不覆盖用户手动配置的跨机局域网地址。
func (b *Bridge) tryHealUpstream(ctx context.Context, failedBase string) (string, bool) {
	if b == nil || !fnos.IsLoopbackURL(failedBase) {
		return "", false
	}
	failedBase = strings.TrimRight(strings.TrimSpace(failedBase), "/")

	b.healMu.Lock()
	defer b.healMu.Unlock()

	// 若已被其他并发请求修好，直接复用新地址
	if cur := strings.TrimRight(b.effectiveUpstream(), "/"); cur != "" && cur != failedBase {
		return cur, true
	}
	if !b.lastHealAt.IsZero() && time.Since(b.lastHealAt) < 10*time.Second {
		return "", false
	}
	b.lastHealAt = time.Now()

	b.upstreamMu.RLock()
	selfPort := b.selfPort
	extra := append([]string(nil), b.healExtraCandidates...)
	b.upstreamMu.RUnlock()

	var exclude []int
	if selfPort > 0 {
		exclude = append(exclude, selfPort)
	}
	healCtx, cancel := context.WithTimeout(ctx, 3500*time.Millisecond)
	defer cancel()
	discovered, verified := fnos.DiscoverUpstream(healCtx, fnos.DiscoverOptions{
		ExcludePorts:    exclude,
		ExtraCandidates: extra,
		ScanProcNet:     true,
	})
	discovered = strings.TrimRight(strings.TrimSpace(discovered), "/")
	if !verified || discovered == "" || discovered == failedBase {
		return "", false
	}

	b.upstreamMu.Lock()
	b.upstream = discovered
	b.upstreamMu.Unlock()

	if b.cfg != nil {
		if cfgUp := strings.TrimRight(strings.TrimSpace(b.cfg.Get().Upstream), "/"); cfgUp == failedBase && fnos.IsLoopbackURL(cfgUp) {
			// 同步替换 config.json 里死掉的历史自动落盘地址，让反代/图片代理/管理页一并恢复
			_ = b.cfg.Update(map[string]any{"upstream": discovered})
		}
	}
	log.Printf("[fntvplus] 上游自愈成功: %s -> %s", failedBase, discovered)
	return discovered, true
}

func sendFnOSOnce(
	ctx context.Context,
	cli *http.Client,
	method, targetURL string,
	body []byte,
	headers http.Header,
	host string,
	withCreds bool,
) (*http.Response, error) {
	var reader *bytes.Reader
	if len(body) > 0 {
		reader = bytes.NewReader(body)
	}
	var req *http.Request
	var err error
	if reader != nil {
		req, err = http.NewRequestWithContext(ctx, method, targetURL, reader)
	} else {
		req, err = http.NewRequestWithContext(ctx, method, targetURL, nil)
	}
	if err != nil {
		return nil, err
	}
	for k, vals := range headers {
		if !withCreds && (strings.EqualFold(k, "Authorization") ||
			strings.EqualFold(k, "Cookie") ||
			strings.EqualFold(k, "Authx")) {
			continue
		}
		for _, v := range vals {
			req.Header.Add(k, v)
		}
	}
	if withCreds && host != "" {
		req.Host = host
	}
	return cli.Do(req)
}
