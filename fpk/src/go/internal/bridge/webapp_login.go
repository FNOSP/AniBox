// webapp_login.go —— 飞牛统一网关 OAuth 授权登录、账号密码登录与多用户 token 隔离存储。
//
// 身份与授权两层模型（对齐飞牛官方《统一网关》规范）：
//   1. NAS 登录态：经统一网关（/app/anibox → fntvplus.sock）进入的请求，fnOS 已校验会话并注入
//      X-Trim-Userid / X-Trim-Isadmin / X-Trim-Username（由 internal/gateway 绑定至私有 context）；
//   2. 飞牛影视 API 凭据（Trim-MC-token）：必须通过正规授权流程获取，绝不静默复用浏览器原有同域 Cookie：
//      · 首次未授权 → 走飞牛 OAuth 授权页（/signin?client_id=<app_id>&redirect_uri=<origin>/app/anibox/oauth/result），
//        回调由服务端直接完成 code → token 换取，并按当前 X-Trim-Userid 加密隔离落盘，随后干净 302 回 /app/anibox/web/；
//      · 多用户隔离：每位 NAS 用户使用独立加密键 webapp_fn_token:uid:<X-Trim-Userid>，绝不跨用户共享凭据，
//        也不向浏览器 Path=/ 读写全局 Trim-MC-token Cookie（完全隔离飞牛原生影视会话）。
package bridge

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/netip"
	"net/url"
	"strings"
	"sync"
	"time"

	"fntvplus/internal/gateway"
)

const loginCooldownSecs = 30

// legacyFnTokenSetting 旧版单用户全局 token 键（仅用于管理员/TCP 兼容平滑读取，新写入一律按用户作用域隔离）。
const legacyFnTokenSetting = "webapp_fn_token"

func fnTokenKeyFor(u gateway.User) string {
	return legacyFnTokenSetting + ":" + u.ScopeKey()
}

// TokenForRequest 返回当前请求所属用户的飞牛影视 Trim-MC-token（空=尚未授权）。
// 严格按 X-Trim-Userid 隔离：普通非管理员网关用户绝不回落到旧版全局 token。
func (b *Bridge) TokenForRequest(r *http.Request) string {
	if r == nil {
		return getSetting(b.cfg, legacyFnTokenSetting)
	}
	u := gateway.FromContext(r.Context())
	if tok := strings.TrimSpace(getSetting(b.cfg, fnTokenKeyFor(u))); tok != "" {
		return tok
	}
	// 兼容旧版单用户升级：仅 TCP 直连或网关管理员允许读取历史全局键，普通用户严禁复用他人凭据。
	if !u.ViaGateway || u.IsAdmin {
		return strings.TrimSpace(getSetting(b.cfg, legacyFnTokenSetting))
	}
	return ""
}

// serverFnToken 兼容包内无 request 上下文的旧调用（仅用于后台任务等非用户态场景）。
func (b *Bridge) serverFnToken() string {
	return strings.TrimSpace(getSetting(b.cfg, legacyFnTokenSetting))
}

// saveFnTokenFor 将换取到的 Trim-MC-token 绑定保存到当前用户隔离键（config 自动加密落盘）。
// 凭据仅由服务端持有并按 X-Trim-Userid 隔离，不再写入浏览器全局 Path=/ Cookie，避免与飞牛原生影视会话耦合。
func (b *Bridge) saveFnTokenFor(w http.ResponseWriter, r *http.Request, tok string) {
	tok = strings.TrimSpace(tok)
	if tok == "" {
		return
	}
	u := gateway.FromContext(r.Context())
	key := fnTokenKeyFor(u)
	if err := b.cfg.SetSetting(key, tok); err != nil {
		log.Printf("[webapp-login] 保存用户影视 token 失败 (scope=%s): %v", u.ScopeKey(), err)
	}
	// 管理员或 TCP 模式写入新隔离键后，顺手清理旧明文/单用户键避免残留跨用风险
	if (!u.ViaGateway || u.IsAdmin) && getSetting(b.cfg, legacyFnTokenSetting) != "" {
		_ = b.cfg.DeleteSetting(legacyFnTokenSetting)
	}
	_ = w
}

// clearFnTokenFor 清除当前用户的服务端影视授权 token（不触碰浏览器 Path=/ 的飞牛原生影视 Cookie）。
func (b *Bridge) clearFnTokenFor(w http.ResponseWriter, r *http.Request) {
	u := gateway.FromContext(r.Context())
	_ = b.cfg.DeleteSetting(fnTokenKeyFor(u))
	if !u.ViaGateway || u.IsAdmin {
		_ = b.cfg.DeleteSetting(legacyFnTokenSetting)
	}
	_ = w
}

// stripFnSessionCookie 从浏览器原始 Cookie 头中彻底剥离 Trim-MC-token，
// 仅保留访问码等非会话 Cookie（如 os-access-code），杜绝未授权时偷用浏览器原有飞牛影视会话。
func stripFnSessionCookie(cookieHeader string) string {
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
		if len(kv) == 2 && strings.EqualFold(strings.TrimSpace(kv[0]), "Trim-MC-token") {
			continue
		}
		kept = append(kept, p)
	}
	return strings.Join(kept, "; ")
}

// authedFnOSCall 仅依据服务端按用户隔离保存的正规授权 token 构造 fnOSCall。
// 若当前用户尚未完成飞牛授权（TokenForRequest == ""），返回 false，绝不回落或透传浏览器原 Trim-MC-token Cookie。
func (b *Bridge) authedFnOSCall(r *http.Request) (fnOSCall, bool) {
	tok := b.TokenForRequest(r)
	if tok == "" {
		return fnOSCall{}, false
	}
	cleanCookie, host := "", ""
	if r != nil {
		cleanCookie = stripFnSessionCookie(r.Header.Get("Cookie"))
		host = r.Host
	}
	return fnOSCall{
		Cookie:        mergeCookie(cleanCookie, "Trim-MC-token="+tok),
		Host:          host,
		Authorization: tok,
	}, true
}

// extractCookieToken 从浏览器请求的 Cookie 头中提取 Trim-MC-token（忽略大小写）。
func extractCookieToken(cookieHeader string) string {
	for _, part := range strings.Split(cookieHeader, ";") {
		kv := strings.SplitN(strings.TrimSpace(part), "=", 2)
		if len(kv) == 2 && strings.EqualFold(strings.TrimSpace(kv[0]), "Trim-MC-token") {
			return strings.TrimSpace(kv[1])
		}
	}
	return ""
}

// requestScheme 推导浏览器实际访问协议（兼容 HTTPS 统一网关、反向代理、FN Connect 与本地 HTTP）。
func requestScheme(r *http.Request) string {
	if r == nil {
		return "http"
	}
	if p := strings.TrimSpace(r.Header.Get("X-Forwarded-Proto")); p != "" {
		first := strings.ToLower(strings.TrimSpace(strings.SplitN(p, ",", 2)[0]))
		if first == "https" || first == "http" {
			return first
		}
	}
	if p := strings.ToLower(strings.TrimSpace(r.Header.Get("X-Scheme"))); p == "https" || p == "http" {
		return p
	}
	if fwd := strings.ToLower(r.Header.Get("Forwarded")); strings.Contains(fwd, "proto=https") {
		return "https"
	}
	if r.TLS != nil {
		return "https"
	}
	if orig := strings.TrimSpace(r.Header.Get("Origin")); orig != "" {
		if u, err := url.Parse(orig); err == nil && (u.Scheme == "https" || u.Scheme == "http") {
			return u.Scheme
		}
	}
	if ref := strings.TrimSpace(r.Header.Get("Referer")); ref != "" {
		if u, err := url.Parse(ref); err == nil && (u.Scheme == "https" || u.Scheme == "http") {
			return u.Scheme
		}
	}
	return "http"
}

// resolvePublicOrigin 计算供浏览器跳转/回调的公开 origin。
// 优先采用同主机的前端显式 origin 参数（避免多层代理未透传 X-Forwarded-Proto 时落回 http）；
// 若反向代理未透传公网 Host（reqHost 为空或为回环/内网地址），在同源 Referer/Origin 校验通过或
// Sec-Fetch-Site=same-origin 时采纳浏览器真实 origin，防止公网域名访问退回到 127.0.0.1。
func resolvePublicOrigin(r *http.Request) string {
	reqHost := forwardedHost(r)
	if reqHost == "" {
		reqHost = strings.TrimSpace(r.Host)
	}
	scheme := requestScheme(r)
	headerOrigin := extractHeaderOrigin(r)
	sameOriginFetch := strings.EqualFold(strings.TrimSpace(r.Header.Get("Sec-Fetch-Site")), "same-origin")

	if qOrig := strings.TrimSpace(r.URL.Query().Get("origin")); qOrig != "" {
		if u, err := url.Parse(qOrig); err == nil && (u.Scheme == "http" || u.Scheme == "https") && u.Host != "" {
			normalized := u.Scheme + "://" + u.Host
			if reqHost == "" || strings.EqualFold(u.Host, reqHost) || strings.EqualFold(u.Hostname(), hostOnly(reqHost)) {
				return normalized
			}
			// 反向代理未透传公网 Host（常见：Nginx/Lucky 默认 Host 为 127.0.0.1 或局域网 IP）时，
			// 浏览器原生 Sec-Fetch-Site=same-origin 或指向本应用路径的 Referer/Origin 可佐证真实公网源。
			if sameOriginFetch && (headerOrigin == "" || strings.EqualFold(headerOrigin, normalized)) {
				return normalized
			}
			if isPrivateOrLocalHost(reqHost) {
				if headerOrigin != "" && strings.EqualFold(headerOrigin, normalized) && isAppRefererOrOrigin(r) {
					return normalized
				}
				if isLoopbackHost(reqHost) && headerOrigin == "" {
					return normalized
				}
			}
		}
	}
	if (reqHost == "" || isLoopbackHost(reqHost)) && headerOrigin != "" && !isLoopbackHost(originHost(headerOrigin)) {
		if sameOriginFetch || isAppRefererOrOrigin(r) {
			return headerOrigin
		}
	}
	if reqHost == "" {
		return ""
	}
	return scheme + "://" + reqHost
}

func forwardedHost(r *http.Request) string {
	if r == nil {
		return ""
	}
	if h := strings.TrimSpace(r.Header.Get("X-Forwarded-Host")); h != "" {
		return strings.TrimSpace(strings.SplitN(h, ",", 2)[0])
	}
	if h := strings.TrimSpace(r.Header.Get("X-Original-Host")); h != "" {
		return strings.TrimSpace(strings.SplitN(h, ",", 2)[0])
	}
	if fwd := strings.TrimSpace(r.Header.Get("Forwarded")); fwd != "" {
		first := strings.SplitN(fwd, ",", 2)[0]
		for _, part := range strings.Split(first, ";") {
			kv := strings.SplitN(strings.TrimSpace(part), "=", 2)
			if len(kv) == 2 && strings.EqualFold(strings.TrimSpace(kv[0]), "host") {
				v := strings.Trim(strings.TrimSpace(kv[1]), `"`)
				if v != "" {
					return v
				}
			}
		}
	}
	return ""
}

func extractHeaderOrigin(r *http.Request) string {
	if r == nil {
		return ""
	}
	for _, raw := range []string{r.Header.Get("Origin"), r.Header.Get("Referer")} {
		raw = strings.TrimSpace(raw)
		if raw == "" || strings.EqualFold(raw, "null") {
			continue
		}
		if u, err := url.Parse(raw); err == nil && (u.Scheme == "http" || u.Scheme == "https") && u.Host != "" {
			return u.Scheme + "://" + u.Host
		}
	}
	return ""
}

func isAppRefererOrOrigin(r *http.Request) bool {
	if r == nil {
		return false
	}
	if ref := strings.TrimSpace(r.Header.Get("Referer")); ref != "" {
		if u, err := url.Parse(ref); err == nil && strings.HasPrefix(u.Path, "/app/anibox/") {
			return true
		}
		return false
	}
	return strings.TrimSpace(r.Header.Get("Origin")) != ""
}

func originHost(rawOrigin string) string {
	if u, err := url.Parse(rawOrigin); err == nil {
		return u.Host
	}
	return ""
}

func hostOnly(hostPort string) string {
	hostPort = strings.TrimSpace(hostPort)
	if strings.HasPrefix(hostPort, "[") {
		if end := strings.Index(hostPort, "]"); end > 0 {
			return hostPort[1:end]
		}
	}
	if i := strings.LastIndex(hostPort, ":"); i > 0 && !strings.Contains(hostPort[i+1:], "]") && !strings.Contains(hostPort[:i], ":") {
		return hostPort[:i]
	}
	return strings.Trim(hostPort, "[]")
}

func isLoopbackHost(host string) bool {
	h := strings.ToLower(strings.TrimSpace(hostOnly(host)))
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
	return addr.IsLoopback() || addr.IsUnspecified()
}

func isPrivateOrLocalHost(host string) bool {
	h := strings.ToLower(strings.TrimSpace(hostOnly(host)))
	if h == "" {
		return false
	}
	if isLoopbackHost(h) {
		return true
	}
	addr, err := netip.ParseAddr(h)
	if err != nil {
		return false
	}
	addr = addr.Unmap()
	return addr.IsPrivate() || addr.IsLinkLocalUnicast() || addr.IsLinkLocalMulticast()
}

// resolveSigninBase 决定浏览器跳转飞牛 OAuth /signin 授权页的基准地址。
//
// 核心原则：
//  1. 统一网关模式（viaGateway=true）：当前 origin 本身即 fnOS 系统 Web 网关入口，
//     /signin 与 /app/anibox/* 同源并共享 NAS 登录态 Cookie，必须直接使用 origin，
//     防止上游 /v/api/v1/sys/config 在回环视角返回的 127.0.0.1 / 内网 IP / HTTP 端口覆盖公网域名。
//  2. 非统一网关模式（如本地 TCP 调试端口）：默认同样使用 origin，仅当 nas_oauth.url 为合法
//     http(s) 地址、非回环/非越界内网、未将 HTTPS 降级为 HTTP 且与当前 origin 同主机名时才采纳。
func resolveSigninBase(origin, rawOAuthURL string, viaGateway bool) string {
	origin = strings.TrimRight(strings.TrimSpace(origin), "/")
	if viaGateway && origin != "" {
		return origin
	}

	rawBase := strings.TrimSpace(rawOAuthURL)
	if rawBase == "" {
		return origin
	}
	u2, err := url.Parse(rawBase)
	if err != nil || (u2.Scheme != "http" && u2.Scheme != "https") || u2.Host == "" {
		return origin
	}
	candidate := strings.TrimRight(u2.Scheme+"://"+u2.Host+u2.Path, "/")

	if origin == "" {
		if isLoopbackHost(u2.Hostname()) {
			return ""
		}
		return candidate
	}
	origURL, err := url.Parse(origin)
	if err != nil || origURL.Host == "" {
		if isLoopbackHost(u2.Hostname()) {
			return origin
		}
		return candidate
	}

	if isLoopbackHost(u2.Hostname()) && !isLoopbackHost(origURL.Hostname()) {
		return origin
	}
	if isPrivateOrLocalHost(u2.Hostname()) && !isPrivateOrLocalHost(origURL.Hostname()) {
		return origin
	}
	if strings.EqualFold(origURL.Scheme, "https") && !strings.EqualFold(u2.Scheme, "https") {
		return origin
	}
	if !strings.EqualFold(u2.Hostname(), origURL.Hostname()) {
		return origin
	}
	return candidate
}

/* ───────────────────────── OAuth state 防 CSRF 缓存 ───────────────────────── */

type oauthStateEntry struct {
	scope   string
	expires time.Time
}

var (
	oauthStateMu  sync.Mutex
	oauthStateMap = map[string]oauthStateEntry{}
)

func issueOAuthState(scope string) string {
	b := make([]byte, 16)
	_, _ = rand.Read(b)
	st := hex.EncodeToString(b)
	now := time.Now()
	oauthStateMu.Lock()
	for k, v := range oauthStateMap {
		if now.After(v.expires) {
			delete(oauthStateMap, k)
		}
	}
	oauthStateMap[st] = oauthStateEntry{scope: scope, expires: now.Add(5 * time.Minute)}
	oauthStateMu.Unlock()
	return st
}

// consumeOAuthState 校验并一次性消费 state。返回 true 表示通过（允许合法匹配）。
func consumeOAuthState(st, scope string) bool {
	st = strings.TrimSpace(st)
	if st == "" {
		return false
	}
	oauthStateMu.Lock()
	defer oauthStateMu.Unlock()
	ent, ok := oauthStateMap[st]
	if !ok {
		return false
	}
	delete(oauthStateMap, st)
	if time.Now().After(ent.expires) {
		return false
	}
	return ent.scope == scope
}

type loginFailEntry struct {
	until time.Time
	fp    string // 密码指纹（md5hex）：改密码立即放行
}

var (
	loginFailMu    sync.Mutex
	loginFailUntil = map[string]loginFailEntry{}
)

// handleWebappOAuthStart 飞牛 OAuth 授权登录第一步：
// 服务端调 /v/api/v1/sys/config 取 nas_oauth.app_id，使用当前真实协议与域名（支持 HTTPS /
// FN Connect / 局域网 HTTP）拼出 fnOS 授权页 URL：
//
//	{origin}/signin?client_id=<app_id>&redirect_uri=<origin>/app/anibox/oauth/result?state=<state>
func (b *Bridge) handleWebappOAuthStart(w http.ResponseWriter, r *http.Request) {
	u := gateway.FromContext(r.Context())
	cfgPath := "/v/api/v1/sys/config"
	req, err := http.NewRequest(http.MethodGet, b.effectiveUpstream()+cfgPath, nil)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "build request: "+err.Error())
		return
	}
	if authx := genAuthx(cfgPath, ""); authx != "" {
		req.Header.Set("Authx", authx)
	}
	origin := resolvePublicOrigin(r)
	if origURL, perr := url.Parse(origin); perr == nil && origURL.Host != "" {
		req.Host = origURL.Host
		req.Header.Set("X-Forwarded-Host", origURL.Host)
		req.Header.Set("X-Forwarded-Proto", origURL.Scheme)
	} else if r.Host != "" {
		req.Host = r.Host
	}
	if c := stripFnSessionCookie(r.Header.Get("Cookie")); c != "" {
		req.Header.Set("Cookie", c)
	}
	resp, err := b.client.Do(req)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "无法连接飞牛服务："+err.Error())
		return
	}
	defer resp.Body.Close()
	var out struct {
		Code int `json:"code"`
		Data struct {
			NasOauth struct {
				AppID string `json:"app_id"`
				URL   string `json:"url"`
			} `json:"nas_oauth"`
		} `json:"data"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&out); err != nil || out.Code != 0 {
		writeErr(w, http.StatusBadGateway, "sys/config 读取失败（code 非零或响应异常）")
		return
	}
	appID := strings.TrimSpace(out.Data.NasOauth.AppID)
	if appID == "" {
		writeErr(w, http.StatusBadGateway, "fnOS 未返回 nas_oauth.app_id（系统版本可能不支持授权登录）")
		return
	}
	signinBase := resolveSigninBase(origin, out.Data.NasOauth.URL, u.ViaGateway)
	state := issueOAuthState(u.ScopeKey())
	callback := origin + "/app/anibox/oauth/result?state=" + url.QueryEscape(state)
	signin := signinBase + "/signin?client_id=" + url.QueryEscape(appID) +
		"&redirect_uri=" + url.QueryEscape(callback) +
		"&app_name=" + url.QueryEscape("AniBox")
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":         true,
		"app_id":     appID,
		"signin_url": signin,
		"callback":   callback,
		"gateway":    u,
	})
}

// HandleWebappOAuthCallback 飞牛 OAuth 回调端点：GET /app/anibox/oauth/result?code=xxx[&state=yyy]。
//
// 按官方《统一网关》安全约定，OAuth 回调位于 gatewayPrefix (/app/anibox) 下：
// 服务端直接完成 code → Trim-MC-token 换取并按当前 X-Trim-Userid 加密落盘，
// 随后 302 回 /app/anibox/web/，避免一次性授权码暴露在前端历史记录中。
func (b *Bridge) HandleWebappOAuthCallback(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	u := gateway.FromContext(r.Context())
	q := r.URL.Query()
	code := strings.TrimSpace(q.Get("code"))
	state := strings.TrimSpace(q.Get("state"))

	if code == "" {
		errParam := strings.TrimSpace(q.Get("error"))
		if errParam != "" {
			http.Redirect(w, r, "/app/anibox/web/?oauth_err="+url.QueryEscape("授权未完成："+errParam), http.StatusFound)
			return
		}
		http.Redirect(w, r, "/app/anibox/web/", http.StatusFound)
		return
	}
	// state 存在时严格校验作用域归属（防止跨用户/CSRF 注入）；部分 fnOS 版本 /signin 重定向可能剥离
	// redirect_uri 上自带的 query 参数，故 state 为空且已通过统一网关校验时允许继续换票。
	if state != "" && !consumeOAuthState(state, u.ScopeKey()) {
		log.Printf("[webapp-oauth] state 校验失败或已过期 (scope=%s)", u.ScopeKey())
		http.Redirect(w, r, "/app/anibox/web/?oauth_err="+url.QueryEscape("授权状态已过期或不匹配，请重新发起授权"), http.StatusFound)
		return
	}

	tok, apiCode, msg, err := b.oauthTokenByCode(code, r.Host, stripFnSessionCookie(r.Header.Get("Cookie")))
	if err != nil {
		log.Printf("[webapp-oauth] 换票网络失败 (scope=%s): %v", u.ScopeKey(), err)
		http.Redirect(w, r, "/app/anibox/web/?oauth_err="+url.QueryEscape("连接飞牛授权服务失败："+err.Error()), http.StatusFound)
		return
	}
	if apiCode != 0 || tok == "" {
		log.Printf("[webapp-oauth] 换票业务失败 (scope=%s): code=%d msg=%s", u.ScopeKey(), apiCode, msg)
		http.Redirect(w, r, "/app/anibox/web/?oauth_err="+url.QueryEscape(fmt.Sprintf("授权码换取凭据失败（code=%d %s），请重试", apiCode, msg)), http.StatusFound)
		return
	}

	b.saveFnTokenFor(w, r, tok)
	log.Printf("[webapp-oauth] 授权成功并绑定用户凭据 (scope=%s viaGateway=%v len=%d)", u.ScopeKey(), u.ViaGateway, len(tok))
	http.Redirect(w, r, "/app/anibox/web/", http.StatusFound)
}

// oauthTokenByCode 授权码换 token：POST /v/api/v1/auth {source:"Trim-NAS", code}。
func (b *Bridge) oauthTokenByCode(code, host, cookie string) (string, int, string, error) {
	payload, _ := json.Marshal(map[string]any{"source": "Trim-NAS", "code": code})
	req, err := http.NewRequest(http.MethodPost, b.effectiveUpstream()+"/v/api/v1/auth", strings.NewReader(string(payload)))
	if err != nil {
		return "", 0, "", err
	}
	if authx := genAuthx("/v/api/v1/auth", string(payload)); authx != "" {
		req.Header.Set("Authx", authx)
	}
	req.Header.Set("Content-Type", "application/json")
	if host != "" {
		req.Host = host
	}
	if cookie != "" {
		req.Header.Set("Cookie", cookie)
	}
	if b.client == nil {
		return "", 0, "", fmt.Errorf("client unavailable")
	}
	resp, err := b.client.Do(req)
	if err != nil {
		return "", 0, "", err
	}
	defer resp.Body.Close()
	var out struct {
		Code int    `json:"code"`
		Msg  string `json:"msg"`
		Data struct {
			Token string `json:"token"`
		} `json:"data"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&out); err != nil {
		return "", 0, "", err
	}
	return out.Data.Token, out.Code, out.Msg, nil
}

// handleWebappLogout POST 退出当前用户的飞牛影视授权（清除服务端隔离 token 与浏览器 Cookie）。
func (b *Bridge) handleWebappLogout(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	u := gateway.FromContext(r.Context())
	b.clearFnTokenFor(w, r)
	log.Printf("[webapp-login] 已注销当前用户飞牛影视授权 (scope=%s)", u.ScopeKey())
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "gateway": u})
}

// handleWebappLogin POST {username, password} 或 {oauth_code} → 按当前用户作用域保存 token + 下发同源 Cookie。
func (b *Bridge) handleWebappLogin(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	u := gateway.FromContext(r.Context())
	var body struct {
		Username  string `json:"username"`
		Password  string `json:"password"`
		OAuthCode string `json:"oauth_code"`
	}
	raw, err := io.ReadAll(io.LimitReader(r.Body, 64<<10))
	if err != nil || json.Unmarshal(raw, &body) != nil {
		writeErr(w, http.StatusBadRequest, "bad body")
		return
	}
	// 兼容前端主动提交 oauth_code 分支
	if strings.TrimSpace(body.OAuthCode) != "" {
		tok, code, msg, err := b.oauthTokenByCode(strings.TrimSpace(body.OAuthCode), r.Host, stripFnSessionCookie(r.Header.Get("Cookie")))
		if err != nil {
			writeErr(w, http.StatusBadGateway, "无法连接飞牛服务："+err.Error())
			return
		}
		if code != 0 || tok == "" {
			writeErr(w, http.StatusOK, "授权码换取 token 失败（code="+itoa(code)+" "+msg+"），请重新发起授权")
			return
		}
		b.saveFnTokenFor(w, r, tok)
		log.Printf("[webapp-login] OAuth code → token 已按用户绑定存储 (scope=%s len=%d)", u.ScopeKey(), len(tok))
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "code": 0, "gateway": u})
		return
	}
	username := strings.TrimSpace(body.Username)
	if username == "" || body.Password == "" {
		writeErr(w, http.StatusBadRequest, "请填写账号与密码")
		return
	}

	// 节流闸门（防连点触发飞牛临时封禁）
	fp := md5hex(body.Password)
	key := b.effectiveUpstream() + "|" + u.ScopeKey() + "|" + username
	loginFailMu.Lock()
	if e, ok := loginFailUntil[key]; ok && time.Now().Before(e.until) {
		wait := int(time.Until(e.until).Seconds() + 0.9)
		loginFailMu.Unlock()
		if e.fp == fp {
			writeErr(w, http.StatusTooManyRequests, "刚才用同一份密码登录失败过，请先核对密码再试；为避免触发飞牛账号临时封禁，请等待 "+itoa(wait)+" 秒后再试一次（不要连续点击）。")
			return
		}
		loginFailMu.Lock()
		delete(loginFailUntil, key)
		loginFailMu.Unlock()
	} else {
		loginFailMu.Unlock()
	}

	payload, _ := json.Marshal(map[string]any{
		"app_name": "trimemedia-web",
		"username": username,
		"password": body.Password,
	})
	req, err := http.NewRequest(http.MethodPost, b.effectiveUpstream()+"/v/api/v1/login", strings.NewReader(string(payload)))
	if err != nil {
		writeErr(w, http.StatusBadGateway, "build request: "+err.Error())
		return
	}
	if authx := genAuthx("/v/api/v1/login", string(payload)); authx != "" {
		req.Header.Set("Authx", authx)
	}
	req.Header.Set("Content-Type", "application/json")
	req.Host = r.Host

	resp, err := b.client.Do(req)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "无法连接飞牛服务："+err.Error())
		return
	}
	defer resp.Body.Close()

	data, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	var out map[string]any
	_ = json.Unmarshal(data, &out)

	if code, ok := out["code"].(float64); ok && code != 0 {
		loginFailMu.Lock()
		loginFailUntil[key] = loginFailEntry{until: time.Now().Add(loginCooldownSecs * time.Second), fp: fp}
		loginFailMu.Unlock()
	} else if c, ok := out["code"].(float64); ok && c == 0 {
		loginFailMu.Lock()
		delete(loginFailUntil, key)
		loginFailMu.Unlock()
		if dataObj, ok := out["data"].(map[string]any); ok {
			if tok, ok := dataObj["token"].(string); ok && tok != "" {
				b.saveFnTokenFor(w, r, tok)
				log.Printf("[webapp-login] 账号登录成功并按用户绑定 token (scope=%s len=%d)", u.ScopeKey(), len(tok))
				// 不向浏览器明文回传 token（凭据由服务端与 HttpOnly Cookie 持有）
				delete(dataObj, "token")
				if cleaned, err := json.Marshal(out); err == nil {
					data = cleaned
				}
			}
		}
	}

	// 会话 Cookie 剥 Domain，按协议决定 Secure 属性落浏览器
	isHTTPS := requestScheme(r) == "https"
	for _, sc := range resp.Cookies() {
		sc.Secure = isHTTPS
		sc.Domain = ""
		http.SetCookie(w, sc)
	}

	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(data)
}

func itoa(n int) string {
	if n == 0 {
		return "0"
	}
	var buf [20]byte
	i := len(buf)
	for n > 0 {
		i--
		buf[i] = byte('0' + n%10)
		n /= 10
	}
	return string(buf[i:])
}
