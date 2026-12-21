// webapp_login.go —— 飞牛影视直连登录与极简凭据管理（无统一网关、无 OAuth 授权跳转）。
//
// 数据获取凭据策略（怎么简单怎么来）：
//   1. 自动复用：若浏览器请求已携带有效 anibox_fn_token 或同域原生 Trim-MC-token Cookie，
//      只读复用该凭据访问飞牛影视 API，绝不覆盖或删除原生飞牛影视的 Trim-MC-token；
//   2. 服务端持久化：通过账号密码登录（POST /v/api/v1/login）或首次同域自动识别成功后，
//      凭据加密落盘到 config.json（webapp_fn_token），并下发专属 30 天 HttpOnly Cookie
//      （anibox_fn_token，限定 Path=/app/anibox/），避免同 IP 跨端口污染原生飞牛影视；
//      电视/手机/平板等局域网新设备打开端口即可直接复用服务端凭据，免重复输入密码；
//   3. 升级兼容：从旧统一网关版升级的用户，自动继承历史 webapp_fn_token:* 键，无缝免重登；
//   4. 退出/换号：一键清理服务端全部 token 键并使浏览器 Cookie 立即失效。
package bridge

import (
	"encoding/json"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"fntvplus/internal/gateway"
)

const (
	loginCooldownSecs      = 30
	fnTokenSettingKey      = "webapp_fn_token"
	fnTokenCookieName      = "anibox_fn_token"
	fnTokenCookiePath      = "/app/anibox/"
	fnTokenCookieMaxAge    = 30 * 24 * 3600
	legacyMigratedCookie   = "anibox_cookie_migrated"
	legacyMigratedMaxAge   = 365 * 24 * 3600
)

// storedFnToken 读取服务端持久化保存的飞牛影视 token（兼容历史 :tcp 与旧统一网关 :uid:* 平滑迁移）。
func (b *Bridge) storedFnToken() string {
	if b == nil || b.cfg == nil {
		return ""
	}
	if tok := strings.TrimSpace(getSetting(b.cfg, fnTokenSettingKey)); tok != "" {
		return tok
	}
	if tok := strings.TrimSpace(getSetting(b.cfg, fnTokenSettingKey+":tcp")); tok != "" {
		return tok
	}
	return strings.TrimSpace(b.cfg.FirstSettingByPrefix(fnTokenSettingKey + ":"))
}

// TokenForRequest 返回当前请求可用的飞牛影视 Trim-MC-token：
//   - 多人使用模式（account_mode=multi）：仅读取当前浏览器专属 anibox_fn_token，
//     绝不复用同域原生 Trim-MC-token，也不回落服务端共享 token；
//   - 单人直连模式（account_mode=single）：优先浏览器 Cookie（anibox_fn_token / 原生 Trim-MC-token），其次服务端持久化 token。
func (b *Bridge) TokenForRequest(r *http.Request) string {
	if b.IsMultiAccountMode() {
		if r == nil {
			return ""
		}
		return extractAniboxCookieToken(r.Header.Get("Cookie"))
	}
	if r != nil {
		if tok := extractCookieToken(r.Header.Get("Cookie")); tok != "" {
			return tok
		}
	}
	return b.storedFnToken()
}

// serverFnToken 供后台无 request 上下文任务读取服务端保存的飞牛 token。
func (b *Bridge) serverFnToken() string {
	return b.storedFnToken()
}

// setFnTokenCookie 向浏览器写入或清除 AniBox 专属会话 Cookie（anibox_fn_token，限定 /app/anibox/），
// 绝不写入、覆盖或删除原生飞牛影视的 Trim-MC-token，防止同 IP 跨端口 Cookie 污染。
func setFnTokenCookie(w http.ResponseWriter, r *http.Request, tok string) {
	if w == nil {
		return
	}
	isHTTPS := requestScheme(r) == "https"
	if strings.TrimSpace(tok) == "" {
		http.SetCookie(w, &http.Cookie{
			Name:     fnTokenCookieName,
			Value:    "",
			Path:     fnTokenCookiePath,
			MaxAge:   -1,
			Expires:  time.Unix(0, 0),
			HttpOnly: true,
			Secure:   isHTTPS,
			SameSite: http.SameSiteLaxMode,
		})
		return
	}
	http.SetCookie(w, &http.Cookie{
		Name:     fnTokenCookieName,
		Value:    strings.TrimSpace(tok),
		Path:     fnTokenCookiePath,
		MaxAge:   fnTokenCookieMaxAge,
		HttpOnly: true,
		Secure:   isHTTPS,
		SameSite: http.SameSiteLaxMode,
	})
}

// saveFnTokenFor 保存飞牛影视 token：
//   - 多人使用模式：仅写入当前浏览器专属 HttpOnly Cookie（anibox_fn_token），不落盘服务端全局键；
//   - 单人直连模式：加密保存到服务端 config.json 并同步下发浏览器 Cookie。
func (b *Bridge) saveFnTokenFor(w http.ResponseWriter, r *http.Request, tok string) {
	tok = strings.TrimSpace(tok)
	if tok == "" {
		return
	}
	if !b.IsMultiAccountMode() && b != nil && b.cfg != nil {
		if err := b.cfg.SetSetting(fnTokenSettingKey, tok); err != nil {
			log.Printf("[webapp-login] 保存飞牛影视 token 失败: %v", err)
		}
		_ = b.cfg.DeleteSettingsByPrefix(fnTokenSettingKey + ":")
	}
	setFnTokenCookie(w, r, tok)
}

// clearFnTokenFor 清除登录态：
//   - 多人使用模式：仅清除当前浏览器 Cookie，绝不影响其他用户的登录态；
//   - 单人直连模式：同时清除服务端持久化 token 与浏览器 Cookie。
func (b *Bridge) clearFnTokenFor(w http.ResponseWriter, r *http.Request) {
	if !b.IsMultiAccountMode() && b != nil && b.cfg != nil {
		_ = b.cfg.DeleteSetting(fnTokenSettingKey)
		_ = b.cfg.DeleteSettingsByPrefix(fnTokenSettingKey + ":")
	}
	setFnTokenCookie(w, r, "")
}

// stripFnSessionCookie 从 Cookie 头中剥离 Trim-MC-token 与 AniBox 专属 Cookie（anibox_fn_token / 迁移标记），
// 仅保留其余辅助 Cookie（如访问码），避免向飞牛上游泄露内部 Cookie 或误透传旧会话。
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
		if len(kv) == 2 {
			name := strings.TrimSpace(kv[0])
			if strings.EqualFold(name, "Trim-MC-token") ||
				strings.EqualFold(name, fnTokenCookieName) ||
				strings.EqualFold(name, legacyMigratedCookie) {
				continue
			}
		}
		kept = append(kept, p)
	}
	return strings.Join(kept, "; ")
}

// buildFnOSCallWithToken 使用指定 token 与当前请求上下文构造上游飞牛调用凭据。
func buildFnOSCallWithToken(r *http.Request, tok string) fnOSCall {
	tok = strings.TrimSpace(tok)
	cleanCookie, host := "", ""
	if r != nil {
		cleanCookie = stripFnSessionCookie(r.Header.Get("Cookie"))
		host = stripHostPort(r.Host)
	}
	return fnOSCall{
		Cookie:        mergeCookie(cleanCookie, "Trim-MC-token="+tok),
		Host:          host,
		Authorization: tok,
	}
}

// authedFnOSCall 返回当前请求可用的飞牛影视调用凭据（优先浏览器 Cookie，回落服务端已存 token）。
func (b *Bridge) authedFnOSCall(r *http.Request) (fnOSCall, bool) {
	tok := b.TokenForRequest(r)
	if tok == "" {
		return fnOSCall{}, false
	}
	return buildFnOSCallWithToken(r, tok), true
}

// extractCookieByName 从 Cookie 头中按名称提取值（忽略大小写）。
func extractCookieByName(cookieHeader, target string) string {
	for _, part := range strings.Split(cookieHeader, ";") {
		kv := strings.SplitN(strings.TrimSpace(part), "=", 2)
		if len(kv) == 2 && strings.EqualFold(strings.TrimSpace(kv[0]), target) {
			return strings.TrimSpace(kv[1])
		}
	}
	return ""
}

// extractAniboxCookieToken 提取 AniBox 专属会话 Cookie（anibox_fn_token）。
func extractAniboxCookieToken(cookieHeader string) string {
	return extractCookieByName(cookieHeader, fnTokenCookieName)
}

// extractNativeCookieToken 只读提取飞牛影视原生会话 Cookie（Trim-MC-token）。
func extractNativeCookieToken(cookieHeader string) string {
	return extractCookieByName(cookieHeader, "Trim-MC-token")
}

// extractCookieToken 优先提取 AniBox 专属 anibox_fn_token，其次只读复用同域原生 Trim-MC-token。
func extractCookieToken(cookieHeader string) string {
	if tok := extractAniboxCookieToken(cookieHeader); tok != "" {
		return tok
	}
	return extractNativeCookieToken(cookieHeader)
}

// hasLegacyCookieMigrated 判断当前浏览器是否已完成旧版 Trim-MC-token 一次性迁移。
func hasLegacyCookieMigrated(cookieHeader string) bool {
	return extractCookieByName(cookieHeader, legacyMigratedCookie) == "1"
}

// markLegacyCookieMigrated 下发一次性迁移完成标记（限定 Path=/app/anibox/，1 年有效），
// 确保每个浏览器最多清理一次旧版根路径 Trim-MC-token，后续永不干扰原生飞牛影视会话。
func markLegacyCookieMigrated(w http.ResponseWriter, r *http.Request) {
	if w == nil {
		return
	}
	http.SetCookie(w, &http.Cookie{
		Name:     legacyMigratedCookie,
		Value:    "1",
		Path:     fnTokenCookiePath,
		MaxAge:   legacyMigratedMaxAge,
		HttpOnly: true,
		Secure:   requestScheme(r) == "https",
		SameSite: http.SameSiteLaxMode,
	})
}

// expireLegacyNativeCookie 仅用于「首次一次性迁移」或「明确鉴权失效兜底」：
// 通过 HTTP 响应头清除旧版 AniBox 遗留在根路径 / 的 HttpOnly Trim-MC-token（JS 无法清除）。
func expireLegacyNativeCookie(w http.ResponseWriter, r *http.Request) {
	if w == nil {
		return
	}
	http.SetCookie(w, &http.Cookie{
		Name:     "Trim-MC-token",
		Value:    "",
		Path:     "/",
		MaxAge:   -1,
		Expires:  time.Unix(0, 0),
		HttpOnly: true,
		Secure:   requestScheme(r) == "https",
		SameSite: http.SameSiteLaxMode,
	})
}

// stripHostPort 去掉 Host 中的端口号（如 NAS:22350 -> NAS），避免回环请求上游飞牛时端口不匹配。
func stripHostPort(hostPort string) string {
	hostPort = strings.TrimSpace(hostPort)
	if hostPort == "" {
		return ""
	}
	if host, _, err := net.SplitHostPort(hostPort); err == nil {
		if strings.Contains(host, ":") {
			return "[" + host + "]"
		}
		return host
	}
	return hostPort
}

// requestScheme 推导浏览器实际访问协议（兼容 HTTPS 反向代理与本地 HTTP 端口）。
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

type loginFailEntry struct {
	until time.Time
	fp    string // 密码指纹（md5hex）：改密码立即放行
}

var (
	loginFailMu    sync.Mutex
	loginFailUntil = map[string]loginFailEntry{}
)

// handleWebappLogout POST 退出当前飞牛影视登录态（清除服务端持久化 token 与浏览器 Cookie）。
func (b *Bridge) handleWebappLogout(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	u := gateway.FromContext(r.Context())
	b.clearFnTokenFor(w, r)
	log.Printf("[webapp-login] 已退出飞牛影视账号")
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "gateway": u})
}

// handleWebappLogin POST {username, password} 直连飞牛影视 /v/api/v1/login 登录并保存 token。
func (b *Bridge) handleWebappLogin(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	var body struct {
		Username string `json:"username"`
		Password string `json:"password"`
	}
	raw, err := io.ReadAll(io.LimitReader(r.Body, 64<<10))
	if err != nil || json.Unmarshal(raw, &body) != nil {
		writeErr(w, http.StatusBadRequest, "bad body")
		return
	}
	username := strings.TrimSpace(body.Username)
	if username == "" || body.Password == "" {
		writeErr(w, http.StatusBadRequest, "请填写账号与密码")
		return
	}

	// 节流闸门（防同一错误密码连点触发飞牛临时封禁）
	fp := md5hex(body.Password)
	key := b.effectiveUpstream() + "|" + username
	loginFailMu.Lock()
	if e, ok := loginFailUntil[key]; ok && time.Now().Before(e.until) {
		wait := int(time.Until(e.until).Seconds() + 0.9)
		loginFailMu.Unlock()
		if e.fp == fp {
			writeErr(w, http.StatusTooManyRequests, "刚才用同一份密码登录失败过，请先核对密码再试；为避免触发飞牛账号临时封禁，请等待 "+itoa(wait)+" 秒后再试。")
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
	hdr := make(http.Header)
	if authx := genAuthx("/v/api/v1/login", string(payload)); authx != "" {
		hdr.Set("Authx", authx)
	}
	hdr.Set("Content-Type", "application/json")
	hdr.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")

	resp, err := b.doFnOSRequest(r.Context(), b.fnClient, http.MethodPost, b.effectiveUpstream()+"/v/api/v1/login", payload, hdr, stripHostPort(r.Host))
	if err != nil {
		writeErr(w, http.StatusBadGateway, "无法连接飞牛影视服务："+err.Error())
		return
	}
	defer resp.Body.Close()

	data, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	var out map[string]any
	_ = json.Unmarshal(data, &out)

	isHTTPS := requestScheme(r) == "https"
	// 透传上游返回的非 token 辅助 Cookie 时限定 Path=/app/anibox/，避免污染同 IP 其他端口的原生站点；
	// 会话 token 由 saveFnTokenFor 统一以 anibox_fn_token 写入。
	for _, sc := range resp.Cookies() {
		if strings.EqualFold(sc.Name, "Trim-MC-token") || strings.EqualFold(sc.Name, fnTokenCookieName) {
			continue
		}
		sc.Secure = isHTTPS
		sc.Domain = ""
		sc.Path = fnTokenCookiePath
		http.SetCookie(w, sc)
	}

	if code, ok := out["code"].(float64); ok && code != 0 {
		loginFailMu.Lock()
		loginFailUntil[key] = loginFailEntry{until: time.Now().Add(loginCooldownSecs * time.Second), fp: fp}
		loginFailMu.Unlock()
	} else if c, ok := out["code"].(float64); ok && c == 0 {
		loginFailMu.Lock()
		delete(loginFailUntil, key)
		loginFailMu.Unlock()
		tok := ""
		if dataObj, ok := out["data"].(map[string]any); ok {
			if t, ok := dataObj["token"].(string); ok && strings.TrimSpace(t) != "" {
				tok = strings.TrimSpace(t)
				delete(dataObj, "token")
				if cleaned, err := json.Marshal(out); err == nil {
					data = cleaned
				}
			}
		}
		if tok == "" {
			for _, sc := range resp.Cookies() {
				if strings.EqualFold(sc.Name, "Trim-MC-token") && strings.TrimSpace(sc.Value) != "" {
					tok = strings.TrimSpace(sc.Value)
					break
				}
			}
		}
		if tok != "" {
			b.saveFnTokenFor(w, r, tok)
			if dataObj, ok := out["data"].(map[string]any); ok {
				g, u := extractFnUserIdentityFromMap(dataObj)
				if u == "" {
					u = username
				}
				b.cacheTokenIdentity(tok, g, u)
			} else {
				b.cacheTokenIdentity(tok, "", username)
			}
			log.Printf("[webapp-login] 账号登录成功 (user=%s mode=%s len=%d)", username, b.AccountMode(), len(tok))
		}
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
