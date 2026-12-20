// Package imgproxy —— [fpk-webapp] 网页端图片代理（对齐桌面端 imgproto.rs 的四条轨）。
//
// 背景：桌面端图片走 Tauri 自定义协议 fntvimg://（imgproto.rs，含三级缓存）；SPA 跑在
// 浏览器里没有这个协议处理器，所有 fntvimg.localhost / fntvimg:// 地址全部裂图。
// 本包把四条代理轨搬到 fpk Go 后端，前端 webapp/src/lib/images.ts 统一输出
// /app/anibox/img/<轨>/<rest>（同源，无跨域问题）。
//
// 路由（前缀 /app/anibox/img/ 由 mux 挂载，本包剥掉）：
//   __tmdb/<rest> → https://tmdb.690075.xyz/img/<rest>  免签名；失败回 workers.dev 备胎
//   __bgm/<rest>  → https://bgm.690075.xyz/img/<rest>   签名轨（FNTV_BGM_SECRET，与 API 同密钥）；
//                   无密钥或镜像 Degradable 时退直连 https://lain.bgm.tv/<rest>
//                   （lain.bgm.tv 在部分网络下被 DNS 污染——退路尽力而为，与桌面语义一致）
//   __dj/<b64url> → base64url（RawURLEncoding）还原出完整 http(s) URL（短剧封面）；
//                   拒绝非 http(s) 与内网/回环目标（服务端代拉，防 SSRF）
//   __cm/<rest>   → https://img.690075.xyz/<rest>       社区图公开域（免签）
//   其余前缀一律 404。NAS 图片不走这里：前端直接输出 /v/api/v1/sys/img/<path>
//   复用 /v/ 反代（浏览器同源 Cookie 自动附带，见 images.ts 的 imgUrl）。
//
// 磁盘缓存：与桌面 disk_cache 同语义（URL 寻址、命中绝不回源、永不过期——图片 URL
// 含内容哈希/尺寸档位，同 URL 内容视作不变）。落 VarDir/imgcache（<hash>.img 正文 +
// <hash>.ct Content-Type），上限 512MiB，写入超限时按 mtime 从旧到新清到 80%。
//
// 已知边界（如实标注）：短剧「红果」源封面是 .heic，桌面端由 Rust heic.rs 转 JPEG；
// Go 侧无 heic 解码能力，本包原样透传（WebView 不支持 heic 时该图不显示，其余站源不受影响）。
package imgproxy

import (
	"context"
	"crypto/sha256"
	"crypto/tls"
	"encoding/base64"
	"encoding/hex"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"

	"fntvplus/internal/gateway"
	"fntvplus/internal/mirror"
)

// 上游基址（与桌面 imgproto.rs / mirror 包一致）。
const (
	tmdbImgBase   = "https://tmdb.690075.xyz"
	tmdbImgAlt    = "https://fntv-tmdb-mirror.122983191.workers.dev"
	tmdbImgDirect = "https://image.tmdb.org"
	bgmImgBase    = "https://bgm.690075.xyz"
	bgmImgAlt     = "https://fntv-bgm-mirror.122983191.workers.dev"
	bgmImgDirect  = "https://lain.bgm.tv"
	cmImgBase     = "https://img.690075.xyz"

	cacheLimitBytes = 512 << 20 // 磁盘缓存上限 512MiB（超过按 mtime 清最旧到 80%）
	cacheTrimTo     = 80        // 清理目标（占上限的百分比）
)

// client 公共图片上游客户端：允许重定向（图片 CDN 常见 302）。
var client = &http.Client{
	Timeout: 20 * time.Second,
	Transport: &http.Transport{
		Proxy:               http.ProxyFromEnvironment, // TMDB/BGM 镜像可能需要系统代理
		MaxIdleConns:        100,
		MaxIdleConnsPerHost: 20,
		IdleConnTimeout:     90 * time.Second,
	},
}

// nasClient 专用于请求本机/内网飞牛影视海报：直连无代理、容忍自签或无 IP SAN 证书，
// 且在飞牛 5666→5667 强制 HTTPS 跳转时保留 Authorization / Cookie / Host。
var nasClient = &http.Client{
	Timeout: 20 * time.Second,
	Transport: &http.Transport{
		Proxy:               nil,
		TLSClientConfig:     &tls.Config{InsecureSkipVerify: true},
		MaxIdleConns:        64,
		MaxIdleConnsPerHost: 32,
		IdleConnTimeout:     90 * time.Second,
	},
	CheckRedirect: func(req *http.Request, via []*http.Request) error {
		if len(via) >= 5 {
			return fmt.Errorf("too many redirects")
		}
		if len(via) > 0 {
			prev := via[0]
			if auth := prev.Header.Get("Authorization"); auth != "" {
				req.Header.Set("Authorization", auth)
			}
			if c := prev.Header.Get("Cookie"); c != "" {
				req.Header.Set("Cookie", c)
			}
			if ua := prev.Header.Get("User-Agent"); ua != "" {
				req.Header.Set("User-Agent", ua)
			}
			if prev.Host != "" {
				req.Host = prev.Host
			}
		}
		return nil
	},
}

// Deps 图片代理的运行期依赖（NAS 图轨需要动态上游与按当前请求用户隔离的 fnapi token）。
type Deps struct {
	CacheDir string
	// Upstream 动态取当前上游（管理页可热改；启动推导值兜底）
	Upstream func() string
	// FnToken 按当前请求身份取专属 fnapi token（统一网关按 X-Trim-Userid 隔离；空=未登录）
	FnToken func(r *http.Request) string
}

// Handler 返回图片代理 handler。Deps.CacheDir 为空 = 不落盘（纯透传）。
func Handler(d Deps) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		// 用 EscapedPath 取原始编码形态：前端 bgmImg 把 query 编成 %3F 塞进路径，
		// r.URL.Path 是解码后的（%3F → ?），会破坏「pathWithQuery 与最终请求完全一致」的签名约束。
		esc := r.URL.EscapedPath()
		rest := strings.TrimPrefix(esc, "/app/anibox/img")
		rest = strings.TrimPrefix(rest, "/")

		switch {
		case strings.HasPrefix(rest, "__tmdb/"):
			serveTMDB(w, d.CacheDir, rest[len("__tmdb/"):])
		case strings.HasPrefix(rest, "__bgm/"):
			serveBGM(w, d.CacheDir, rest[len("__bgm/"):])
		case strings.HasPrefix(rest, "__dj/"):
			serveDJ(w, r, rest[len("__dj/"):], d.CacheDir)
		case strings.HasPrefix(rest, "__cm/"):
			if !mirror.HasOfficialServiceAccess() {
				http.Error(w, "community image service disabled", http.StatusNotFound)
				return
			}
			serveUpstream(w, d.CacheDir, cmImgBase+"/"+rest[len("__cm/"):])
		case strings.HasPrefix(rest, "nas/"):
			rawPath := rest[len("nas/"):]
			cleanPath, ok := gateway.SafeCleanPath(rawPath)
			if !ok {
				http.Error(w, "invalid nas image path", http.StatusBadRequest)
				return
			}
			up := ""
			if d.Upstream != nil {
				up = d.Upstream()
			}
			if up == "" {
				http.Error(w, "upstream unavailable", http.StatusBadGateway)
				return
			}
			serveNAS(w, r, d.CacheDir, up, cleanPath, d.FnToken)
		default:
			http.NotFound(w, r)
		}
	}
}

// ── 各轨上游拼装 ──────────────────────────────────────────────────────────

// serveTMDB 签名轨（方案 A）：有 FNTV_TMDB_SECRET 时走自建镜像（ApplyAuth 三件套）+ workers.dev 备胎，
// 失败兜底官网直连；无密钥（第三方 fork 构建）直接跳过镜像、直连官方 https://image.tmdb.org。
func serveTMDB(w http.ResponseWriter, cacheDir, rest string) {
	directURL := tmdbImgDirect + "/" + strings.TrimPrefix(rest, "/")
	secret := mirror.ResolveSecret("FNTV_TMDB_SECRET", mirror.TMDBSecret)
	if secret == "" {
		fetchAndServe(w, []upstreamTarget{{url: directURL}}, cacheDir)
		return
	}
	authFn := func(req *http.Request, pathWithQuery string) {
		mirror.ApplyAuth(req, secret, http.MethodGet, pathWithQuery, "")
	}
	fetchAndServe(w, []upstreamTarget{
		{url: tmdbImgBase + "/img/" + rest, auth: authFn},
		{url: tmdbImgAlt + "/img/" + rest, auth: authFn},
		{url: directURL},
	}, cacheDir)
}

// serveBGM 签名轨：优先走主镜像（偶发抖动自动重试 1 次）→ workers.dev 备胎 → 官方直连快速兜底（6s 超时，避免国内超时卡住 20s）。
func serveBGM(w http.ResponseWriter, cacheDir, rest string) {
	secret := mirror.ResolveSecret("FNTV_BGM_SECRET", mirror.BGMSecret)
	if secret == "" {
		fetchAndServe(w, []upstreamTarget{{url: bgmImgDirect + "/" + rest, timeout: 8 * time.Second}}, cacheDir)
		return
	}
	authFn := func(req *http.Request, pathWithQuery string) {
		mirror.ApplyAuth(req, secret, http.MethodGet, pathWithQuery, "")
	}
	fetchAndServe(w, []upstreamTarget{
		{url: bgmImgBase + "/img/" + rest, auth: authFn, timeout: 8 * time.Second},
		{url: bgmImgBase + "/img/" + rest, auth: authFn, timeout: 10 * time.Second}, // 主镜像偶发抖动重试一次
		{url: bgmImgAlt + "/img/" + rest, auth: authFn, timeout: 8 * time.Second},
		{url: bgmImgDirect + "/" + rest, timeout: 6 * time.Second}, // 直连退路（短超时防止国内 DNS 污染卡死）
	}, cacheDir)
}

// serveDJ 短剧封面轨：base64url 还原完整 URL，仅放行公网 http(s)。
func serveDJ(w http.ResponseWriter, r *http.Request, b64 string, cacheDir string) {
	raw, err := base64.RawURLEncoding.DecodeString(b64)
	if err != nil || len(raw) == 0 || len(raw) > 2048 {
		http.Error(w, "bad __dj encoding", http.StatusBadRequest)
		return
	}
	target := string(raw)
	u, err := url.Parse(target)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		http.Error(w, "only http(s) targets allowed", http.StatusBadRequest)
		return
	}
	if privateHost(u.Hostname()) {
		http.Error(w, "internal targets not allowed", http.StatusBadRequest)
		return
	}
	serveUpstream(w, cacheDir, target)
}

// privateHost 拒绝内网/回环目标（服务端代拉的 SSRF 面）：
// 先做字符串级检查，再 DNS 解析校验实际 IP（域名可解析到私网也拦）。
func privateHost(host string) bool {
	h := strings.ToLower(strings.Trim(host, "[]"))
	if h == "localhost" || strings.HasSuffix(h, ".localhost") || strings.HasSuffix(h, ".local") {
		return true
	}
	ip := net.ParseIP(h)
	if ip == nil {
		// 域名：解析后看实际指向（解析失败视为不可达，拒绝）
		addrs, err := net.LookupIP(h)
		if err != nil || len(addrs) == 0 {
			return true
		}
		ip = addrs[0]
	}
	if ip.IsLoopback() || ip.IsPrivate() || ip.IsLinkLocalUnicast() || ip.IsUnspecified() {
		return true
	}
	return false
}

// ── 上游拉取 + 缓存 ───────────────────────────────────────────────────────

// authFn 签名钩子：签名轨在发请求前对 req 挂三件套（pathWithQuery 与最终 URL 一致）。
type authFn func(req *http.Request, pathWithQuery string)

// upstreamTarget 一个待尝试的上游端点（按序 Degradable 回退）。
type upstreamTarget struct {
	url     string
	auth    authFn
	timeout time.Duration // 可选单次请求超时，0 表示沿用 client 默认超时
}

// serveUpstream 单端点形态（__cm / __dj 用）。
func serveUpstream(w http.ResponseWriter, cacheDir, upstream string) {
	fetchAndServe(w, []upstreamTarget{{url: upstream}}, cacheDir)
}

// fetchResult 单次端点拉取结果。
type fetchResult struct {
	ct       string // 成功时的 Content-Type
	data     []byte // 成功时的正文
	status   int    // 非 degraded 时的落笔状态码（成功 200；确定性失败=上游码/404）
	errText  string
	degraded bool // true = 网络错/5xx/429，可换下一个端点重试
}

// fetchAndServe 按序尝试端点：degradable 换下一个；否则按最后一次结果落笔。
// cacheDir 非空时先查磁盘缓存（按**首个端点 URL** 寻址——同一张图各端点内容
// 相同，避免每端点存一份）。
func fetchAndServe(w http.ResponseWriter, targets []upstreamTarget, cacheDir ...string) {
	dir := ""
	if len(cacheDir) > 0 {
		dir = cacheDir[0]
	}
	if dir != "" {
		if ct, data, ok := cacheGet(dir, targets[0].url); ok {
			writeImg(w, ct, data)
			return
		}
	}

	var last fetchResult
	for _, t := range targets {
		last = fetchUpstream(t)
		if !last.degraded {
			break
		}
	}
	if last.errText != "" {
		log.Printf("[imgproxy] %s: %s", targets[0].url, last.errText)
	}
	if last.data != nil {
		if dir != "" {
			cachePut(dir, targets[0].url, last.ct, last.data)
		}
		writeImg(w, last.ct, last.data)
		return
	}
	if last.status == 0 {
		last.status = http.StatusBadGateway
		if last.errText == "" {
			last.errText = "img upstream unavailable"
		}
	}
	http.Error(w, last.errText, last.status)
}

// fetchUpstream 拉一个端点。
//   - 成功 → ct/data/status=200
//   - 网络错 / 5xx / 429 → degraded=true（换端点重试）
//   - 4xx / 非图片响应 → status+errText 落笔（确定性失败，不重试）
func fetchUpstream(t upstreamTarget) fetchResult {
	ctx := context.Background()
	var cancel context.CancelFunc
	if t.timeout > 0 {
		ctx, cancel = context.WithTimeout(ctx, t.timeout)
		defer cancel()
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, t.url, nil)
	if err != nil {
		return fetchResult{status: http.StatusBadRequest, errText: "bad upstream url: " + err.Error()}
	}
	req.Header.Set("User-Agent", "AniBox-fpk/1.0 (+https://github.com/YDMY007/Fntv-Plus)")
	// pathWithQuery 必须与最终请求 URL 的 path+query 完全一致（签名约束，见 mirror.ApplyAuth）
	pathWithQuery := req.URL.EscapedPath()
	if req.URL.RawQuery != "" {
		pathWithQuery += "?" + req.URL.RawQuery
	}
	if t.auth != nil {
		t.auth(req, pathWithQuery)
	}

	resp, err := client.Do(req)
	if err != nil {
		return fetchResult{degraded: true, errText: "upstream error " + t.url + ": " + err.Error()}
	}
	defer resp.Body.Close()

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<10))
		// 5xx/429 视为 Degradable 换端点；4xx 确定性拒绝（403=签名被拒/404=图不存在）
		if resp.StatusCode >= 500 || resp.StatusCode == http.StatusTooManyRequests {
			return fetchResult{degraded: true, errText: fmt.Sprintf("upstream %s -> %d", t.url, resp.StatusCode)}
		}
		return fetchResult{status: resp.StatusCode, errText: fmt.Sprintf("img upstream HTTP %d %s", resp.StatusCode, strings.TrimSpace(string(body)))}
	}
	ct := resp.Header.Get("Content-Type")
	if !strings.HasPrefix(ct, "image/") && !strings.Contains(ct, "octet-stream") {
		// 非 image 响应（HTML 错误页 / JSON）不透传不缓存，按 404 处理（桌面 imgproto 同语义）
		return fetchResult{status: http.StatusNotFound, errText: "upstream returned non-image (" + ct + ")"}
	}

	data, err := io.ReadAll(resp.Body)
	if err != nil || len(data) == 0 {
		return fetchResult{degraded: true, errText: fmt.Sprintf("upstream %s empty body: %v", t.url, err)}
	}
	return fetchResult{ct: ct, data: data, status: http.StatusOK}
}

// writeImg 成功响应（immutable：URL 寻址的内容视作不变）。
func writeImg(w http.ResponseWriter, ct string, data []byte) {
	w.Header().Set("Content-Type", ct)
	w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(data)
}

// serveNAS fnOS sys/img 代发：通过 fnToken 获取当前有效飞牛影视 token（Cookie 或服务端持久化）。
func serveNAS(w http.ResponseWriter, r *http.Request, cacheDir, upstream, path string, fnToken func(r *http.Request) string) {
	tok := ""
	if fnToken != nil {
		tok = strings.TrimSpace(fnToken(r))
	}
	if tok == "" {
		http.Error(w, "尚未登录飞牛影视，无法访问影视海报", http.StatusUnauthorized)
		return
	}
	target := strings.TrimRight(upstream, "/") + "/v/api/v1/sys/img" + path
	req, err := http.NewRequest(http.MethodGet, target, nil)
	if err != nil {
		http.Error(w, "bad request", http.StatusBadRequest)
		return
	}
	cleanCookie := stripFnSessionCookieLocal(r.Header.Get("Cookie"))
	if cleanCookie != "" {
		req.Header.Set("Cookie", mergeCookieLocal(cleanCookie, "Trim-MC-token="+tok))
	} else {
		req.Header.Set("Cookie", "mode=relay; Trim-MC-token="+tok)
	}
	req.Header.Set("Authorization", tok)
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
	if r.Host != "" {
		if h, _, err := net.SplitHostPort(r.Host); err == nil {
			req.Host = h
		} else {
			req.Host = r.Host
		}
	}
	resp, err := nasClient.Do(req)
	if err != nil {
		log.Printf("[imgproxy] nas upstream error: %v", err)
		http.Error(w, "img upstream: "+err.Error(), http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()

	ct := resp.Header.Get("Content-Type")
	// 未鉴权/错误时 fnOS 返回 200+application/json——识别后按 404 处理（桌面 imgproto 同语义）
	if !strings.HasPrefix(ct, "image/") && !strings.Contains(ct, "octet-stream") {
		http.Error(w, "unauthorized or bad image response", http.StatusNotFound)
		return
	}
	data, err := io.ReadAll(resp.Body)
	if err != nil || len(data) == 0 {
		http.Error(w, "empty body", http.StatusBadGateway)
		return
	}
	if cacheDir != "" {
		cachePut(cacheDir, "nas:"+path, ct, data)
	}
	writeImg(w, ct, data)
}

// mergeCookieLocal 合并 Cookie 片段（按 name 覆盖保持顺序；bridge.mergeCookie 是
// 包私有，这里同语义本地实现）。
func mergeCookieLocal(base, add string) string {
	if base == "" {
		return add
	}
	addPair := strings.SplitN(add, "=", 2)
	addName := strings.TrimSpace(addPair[0])
	var out []string
	replaced := false
	for _, p := range strings.Split(base, "; ") {
		if strings.TrimSpace(p) == "" {
			continue
		}
		name := strings.TrimSpace(strings.SplitN(p, "=", 2)[0])
		if strings.EqualFold(name, addName) {
			out = append(out, add)
			replaced = true
		} else {
			out = append(out, p)
		}
	}
	if !replaced {
		out = append(out, add)
	}
	return strings.Join(out, "; ")
}

// ── 磁盘缓存（URL 寻址，永不过期；超限按 mtime 清最旧） ─────────────────────

func cachePaths(cacheDir, url string) (imgPath, ctPath string) {
	sum := sha256.Sum256([]byte(url))
	name := filepath.Join(cacheDir, hex.EncodeToString(sum[:8]))
	return name + ".img", name + ".ct"
}

func cacheGet(cacheDir, url string) (ct string, data []byte, ok bool) {
	imgPath, ctPath := cachePaths(cacheDir, url)
	raw, err := os.ReadFile(imgPath)
	if err != nil || len(raw) == 0 {
		return "", nil, false
	}
	ctRaw, err := os.ReadFile(ctPath)
	if err != nil || len(ctRaw) == 0 {
		return "", nil, false
	}
	return string(ctRaw), raw, true
}

func cachePut(cacheDir, url, ct string, data []byte) {
	if err := os.MkdirAll(cacheDir, 0o755); err != nil {
		return
	}
	imgPath, ctPath := cachePaths(cacheDir, url)
	// 原子写：temp + rename，避免读到半截文件
	tmp := imgPath + ".tmp"
	if err := os.WriteFile(tmp, data, 0o644); err != nil {
		return
	}
	if err := os.Rename(tmp, imgPath); err != nil {
		_ = os.Remove(tmp)
		return
	}
	_ = os.WriteFile(ctPath, []byte(ct), 0o644)
	trimCache(cacheDir)
}

// trimCache 总量超限时按 mtime 从旧到新删到上限的 80%（只在写入路径触发）。
func trimCache(cacheDir string) {
	type entry struct {
		path  string
		size  int64
		mtime time.Time
	}
	var entries []entry
	var total int64
	_ = filepath.Walk(cacheDir, func(p string, fi os.FileInfo, err error) error {
		if err != nil || fi.IsDir() || !strings.HasSuffix(p, ".img") {
			return nil
		}
		entries = append(entries, entry{p, fi.Size(), fi.ModTime()})
		total += fi.Size()
		return nil
	})
	if total <= cacheLimitBytes {
		return
	}
	sort.Slice(entries, func(i, j int) bool { return entries[i].mtime.Before(entries[j].mtime) })
	limit := cacheLimitBytes * int64(cacheTrimTo) / 100
	for _, e := range entries {
		if total <= limit {
			break
		}
		if err := os.Remove(e.path); err == nil {
			_ = os.Remove(strings.TrimSuffix(e.path, ".img") + ".ct")
			total -= e.size
		}
	}
}

// stripFnSessionCookieLocal 剥离浏览器原生 Trim-MC-token 与 AniBox 专属 anibox_fn_token，
// 避免未授权复用飞牛影视会话或向飞牛上游泄露 AniBox 私有 Cookie。
func stripFnSessionCookieLocal(cookieHeader string) string {
	if strings.TrimSpace(cookieHeader) == "" {
		return ""
	}
	var kept []string
	for _, part := range strings.Split(cookieHeader, ";") {
		p := strings.TrimSpace(part)
		if p == "" {
			continue
		}
		kv := strings.SplitN(p, "=", 2)
		if len(kv) == 2 {
			name := strings.TrimSpace(kv[0])
			if strings.EqualFold(name, "Trim-MC-token") || strings.EqualFold(name, "anibox_fn_token") {
				continue
			}
		}
		kept = append(kept, p)
	}
	return strings.Join(kept, "; ")
}
