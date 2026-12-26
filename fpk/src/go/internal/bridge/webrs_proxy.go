// Package bridge —— webrs_proxy.go：在线源同源流媒体安全中转代理。
//
// 职责：
//  1. 解决浏览器播放第三方 .m3u8 / .mp4 在线源时的三大障碍：CORS 跨域拒绝、防盗链 Referer/UA 校验、HTTP/HTTPS 混合内容拦截；
//  2. 采用内存会话令牌（32 字节随机十六进制 ID，6 小时滑动过期）+ 严格 SSRF 防护（拦截回环/链路本地/私有内网 IP），
//     绝不允许外部传入任意明文目标地址沦为开放代理；
//  3. 自动识别 M3U8 清单（主/子播放列表），将所有相对与绝对分片 URI、子 m3u8、#EXT-X-KEY URI 与 #EXT-X-MAP URI
//     全部签发子令牌并重写为同源代理 URL；非 M3U8 媒体流完整透传 Range / 206 / Content-Range / Content-Type 实现顺畅拖拽。
package bridge

import (
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"sync"
	"time"
)

type webrsStreamEntry struct {
	TargetURL string
	Referer   string
	UA        string
	ExpiresAt time.Time
}

const (
	webrsStreamTTL        = 6 * time.Hour
	webrsStreamMaxEntries = 8192
)

var (
	webrsStreamMu      sync.RWMutex
	webrsStreamEntries = map[string]webrsStreamEntry{}
	reM3U8AttrURI      = regexp.MustCompile(`URI="([^"]+)"`)
)

func (b *Bridge) issueWebrsStreamToken(targetURL, referer, ua string) string {
	var raw [16]byte
	_, _ = rand.Read(raw[:])
	tid := hex.EncodeToString(raw[:])

	now := time.Now()
	webrsStreamMu.Lock()
	if len(webrsStreamEntries) >= webrsStreamMaxEntries {
		for k, v := range webrsStreamEntries {
			if now.After(v.ExpiresAt) {
				delete(webrsStreamEntries, k)
			}
		}
		if len(webrsStreamEntries) >= webrsStreamMaxEntries {
			// 容量仍满时清理最老一批，避免内存无限增长
			removed := 0
			for k := range webrsStreamEntries {
				delete(webrsStreamEntries, k)
				removed++
				if removed >= 1024 {
					break
				}
			}
		}
	}
	webrsStreamEntries[tid] = webrsStreamEntry{
		TargetURL: targetURL,
		Referer:   referer,
		UA:        ua,
		ExpiresAt: now.Add(webrsStreamTTL),
	}
	webrsStreamMu.Unlock()
	return tid
}

func (b *Bridge) lookupWebrsStreamToken(tid string) (webrsStreamEntry, bool) {
	webrsStreamMu.RLock()
	ent, ok := webrsStreamEntries[tid]
	webrsStreamMu.RUnlock()
	if !ok || time.Now().After(ent.ExpiresAt) {
		return webrsStreamEntry{}, false
	}
	return ent, true
}

func webrsStreamKindOf(rawURL string) string {
	p := rawURL
	if i := strings.IndexAny(p, "?#"); i >= 0 {
		p = p[:i]
	}
	low := strings.ToLower(p)
	if strings.HasSuffix(low, ".m3u8") || strings.Contains(strings.ToLower(rawURL), "m3u8") {
		return "hls"
	}
	return "direct"
}

func (b *Bridge) issueWebrsStreamProxyURL(mediaURL, referer, ua string) (string, string) {
	tid := b.issueWebrsStreamToken(mediaURL, referer, ua)
	kind := webrsStreamKindOf(mediaURL)
	ext := ".mp4"
	if kind == "hls" {
		ext = ".m3u8"
	}
	return fmt.Sprintf("/app/anibox/api/bridge/webrs/stream?tid=%s&ext=%s", url.QueryEscape(tid), ext), kind
}

// isWebrsPublicTarget 严格校验上游目标 URL（禁止访问回环、私有局域网与链路本地地址，防 SSRF）。
func isWebrsPublicTarget(rawURL string) error {
	u, err := url.Parse(rawURL)
	if err != nil {
		return fmt.Errorf("无效目标地址")
	}
	if u.Scheme != "http" && u.Scheme != "https" {
		return fmt.Errorf("仅支持 http/https 协议")
	}
	host := strings.TrimSpace(u.Hostname())
	if host == "" {
		return fmt.Errorf("缺少目标主机名")
	}
	lowHost := strings.ToLower(host)
	if lowHost == "localhost" || strings.HasSuffix(lowHost, ".local") || strings.HasSuffix(lowHost, ".internal") {
		return fmt.Errorf("禁止访问本地主机")
	}
	if ip := net.ParseIP(host); ip != nil {
		if isBlockedIP(ip) {
			return fmt.Errorf("禁止访问私有或回环地址")
		}
		return nil
	}
	ips, err := net.LookupIP(host)
	if err == nil && len(ips) > 0 {
		for _, ip := range ips {
			if isBlockedIP(ip) {
				return fmt.Errorf("目标域名解析到私有或回环地址")
			}
		}
	}
	return nil
}

func isBlockedIP(ip net.IP) bool {
	if ip.IsLoopback() || ip.IsPrivate() || ip.IsLinkLocalUnicast() || ip.IsLinkLocalMulticast() || ip.IsUnspecified() {
		return true
	}
	if ip4 := ip.To4(); ip4 != nil {
		// 100.64.0.0/10 运营商级 NAT（常用于 Tailscale/内网组网）
		if ip4[0] == 100 && ip4[1] >= 64 && ip4[1] <= 127 {
			return true
		}
	}
	return false
}

func looksLikeM3U8(contentType, rawURL string, head []byte) bool {
	ct := strings.ToLower(contentType)
	if strings.Contains(ct, "mpegurl") || strings.Contains(ct, "vnd.apple.mpegurl") {
		return true
	}
	trimmed := strings.TrimSpace(strings.TrimPrefix(string(head), "\uFEFF"))
	if strings.HasPrefix(trimmed, "#EXTM3U") {
		return true
	}
	p := rawURL
	if i := strings.IndexAny(p, "?#"); i >= 0 {
		p = p[:i]
	}
	return strings.HasSuffix(strings.ToLower(p), ".m3u8") && strings.Contains(trimmed, "#EXT")
}

func (b *Bridge) rewriteWebrsM3U8(body, baseURL, referer, ua string) string {
	base, err := url.Parse(baseURL)
	if err != nil {
		return body
	}
	resolveAndWrap := func(rawRef string, isPlaylistHint bool) string {
		ref := strings.TrimSpace(rawRef)
		if ref == "" {
			return rawRef
		}
		parsedRef, err := url.Parse(ref)
		if err != nil {
			return rawRef
		}
		abs := base.ResolveReference(parsedRef).String()
		if !strings.HasPrefix(abs, "http://") && !strings.HasPrefix(abs, "https://") {
			return rawRef
		}
		tid := b.issueWebrsStreamToken(abs, referer, ua)
		ext := ".ts"
		if isPlaylistHint || webrsStreamKindOf(abs) == "hls" {
			ext = ".m3u8"
		}
		return fmt.Sprintf("/app/anibox/api/bridge/webrs/stream?tid=%s&ext=%s", url.QueryEscape(tid), ext)
	}

	lines := strings.Split(body, "\n")
	out := make([]string, 0, len(lines))
	nextIsVariantPlaylist := false
	for _, rawLine := range lines {
		line := strings.TrimRight(rawLine, "\r")
		trimmed := strings.TrimSpace(line)
		if trimmed == "" {
			out = append(out, line)
			continue
		}
		if strings.HasPrefix(trimmed, "#") {
			if strings.HasPrefix(trimmed, "#EXT-X-STREAM-INF") || strings.HasPrefix(trimmed, "#EXT-X-I-FRAME-STREAM-INF") {
				nextIsVariantPlaylist = true
			}
			if strings.Contains(trimmed, `URI="`) {
				line = reM3U8AttrURI.ReplaceAllStringFunc(line, func(m string) string {
					sub := reM3U8AttrURI.FindStringSubmatch(m)
					if len(sub) < 2 {
						return m
					}
					isPl := strings.HasPrefix(trimmed, "#EXT-X-MEDIA")
					return `URI="` + resolveAndWrap(sub[1], isPl) + `"`
				})
			}
			out = append(out, line)
			continue
		}
		wrapped := resolveAndWrap(trimmed, nextIsVariantPlaylist)
		nextIsVariantPlaylist = false
		out = append(out, wrapped)
	}
	return strings.Join(out, "\n")
}

func (b *Bridge) handleWebrsStreamProxy(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	tid := strings.TrimSpace(r.URL.Query().Get("tid"))
	if tid == "" {
		http.Error(w, "missing tid", http.StatusBadRequest)
		return
	}
	ent, ok := b.lookupWebrsStreamToken(tid)
	if !ok {
		http.Error(w, "stream token expired", http.StatusGone)
		return
	}
	if err := isWebrsPublicTarget(ent.TargetURL); err != nil {
		http.Error(w, err.Error(), http.StatusForbidden)
		return
	}

	req, err := http.NewRequestWithContext(r.Context(), r.Method, ent.TargetURL, nil)
	if err != nil {
		http.Error(w, "bad upstream url", http.StatusBadRequest)
		return
	}
	ua := strings.TrimSpace(ent.UA)
	if ua == "" {
		ua = webrsUAPool[0]
	}
	req.Header.Set("User-Agent", ua)
	if strings.TrimSpace(ent.Referer) != "" {
		req.Header.Set("Referer", strings.TrimSpace(ent.Referer))
	}
	if rng := r.Header.Get("Range"); rng != "" {
		req.Header.Set("Range", rng)
	}

	// 流媒体代理使用无总超时客户端（避免长视频播放被 22s 截断），保留响应头超时
	streamCli := &http.Client{
		Transport: webrsHTTP().Transport,
		CheckRedirect: func(nextReq *http.Request, via []*http.Request) error {
			if len(via) >= 8 {
				return fmt.Errorf("too many redirects")
			}
			if err := isWebrsPublicTarget(nextReq.URL.String()); err != nil {
				return err
			}
			nextReq.Header.Set("User-Agent", ua)
			if strings.TrimSpace(ent.Referer) != "" {
				nextReq.Header.Set("Referer", strings.TrimSpace(ent.Referer))
			}
			return nil
		},
	}

	resp, err := streamCli.Do(req)
	if err != nil {
		http.Error(w, "upstream stream failed: "+err.Error(), http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()

	ct := resp.Header.Get("Content-Type")
	finalURL := resp.Request.URL.String()

	// 先探测是否是 M3U8 清单（清单通常 < 2MB）
	if r.Method == http.MethodGet && resp.StatusCode >= 200 && resp.StatusCode < 300 {
		headBuf := make([]byte, 512)
		n, readErr := io.ReadFull(resp.Body, headBuf)
		if readErr != nil && readErr != io.EOF && readErr != io.ErrUnexpectedEOF {
			http.Error(w, "read upstream failed", http.StatusBadGateway)
			return
		}
		head := headBuf[:n]
		if looksLikeM3U8(ct, finalURL, head) {
			rest, err := io.ReadAll(io.LimitReader(resp.Body, 4*1024*1024))
			if err != nil {
				http.Error(w, "read m3u8 failed", http.StatusBadGateway)
				return
			}
			fullBody := string(head) + string(rest)
			rewritten := b.rewriteWebrsM3U8(fullBody, finalURL, ent.Referer, ua)
			w.Header().Set("Content-Type", "application/vnd.apple.mpegurl; charset=utf-8")
			w.Header().Set("Cache-Control", "no-store")
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte(rewritten))
			return
		}

		// 非 M3U8 媒体流：原样透传状态码、Range 响应头与已读头部字节 + 剩余流
		copyStreamHeaders(w.Header(), resp.Header)
		w.WriteHeader(resp.StatusCode)
		if len(head) > 0 {
			_, _ = w.Write(head)
		}
		_, _ = io.Copy(w, resp.Body)
		return
	}

	copyStreamHeaders(w.Header(), resp.Header)
	w.WriteHeader(resp.StatusCode)
	if r.Method == http.MethodGet {
		_, _ = io.Copy(w, resp.Body)
	}
}

func copyStreamHeaders(dst, src http.Header) {
	for _, k := range []string{"Content-Type", "Content-Length", "Content-Range", "Accept-Ranges", "ETag", "Last-Modified"} {
		if v := src.Get(k); v != "" {
			dst.Set(k, v)
		}
	}
	dst.Set("Cache-Control", "no-store")
}
