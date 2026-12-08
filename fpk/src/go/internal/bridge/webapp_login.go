// webapp_login.go —— 飞牛影视直连登录与极简凭据管理（无统一网关、无 OAuth 授权跳转）。
//
// 数据获取凭据策略（怎么简单怎么来）：
//   1. 自动复用：若浏览器请求已携带有效 Trim-MC-token Cookie（如与飞牛同域反代或本机刚登录过），
//      直接复用该凭据访问飞牛影视 API，零额外弹窗；
//   2. 服务端持久化：通过账号密码登录（POST /v/api/v1/login）或首次同域自动识别成功后，
//      凭据加密落盘到 config.json（webapp_fn_token），并向浏览器下发 30 天 HttpOnly Cookie；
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
	loginCooldownSecs   = 30
	fnTokenSettingKey   = "webapp_fn_token"
	fnTokenCookieMaxAge = 30 * 24 * 3600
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
// 优先浏览器 Cookie 中自带的 Trim-MC-token，其次服务端持久化 token（无则空串）。
func (b *Bridge) TokenForRequest(r *http.Request) string {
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

// setFnTokenCookie 向浏览器写入或清除同源 Trim-MC-token Cookie（HTTP 局域网端口不强制 Secure）。
func setFnTokenCookie(w http.ResponseWriter, r *http.Request, tok string) {
	if w == nil {
		return
	}
	isHTTPS := requestScheme(r) == "https"
	if strings.TrimSpace(tok) == "" {
		http.SetCookie(w, &http.Cookie{
			Name:     "Trim-MC-token",
			Value:    "",
			Path:     "/",
			MaxAge:   -1,
			Expires:  time.Unix(0, 0),
			HttpOnly: true,
			Secure:   isHTTPS,
			SameSite: http.SameSiteLaxMode,
		})
		return
	}
	http.SetCookie(w, &http.Cookie{
		Name:     "Trim-MC-token",
		Value:    strings.TrimSpace(tok),
		Path:     "/",
		MaxAge:   fnTokenCookieMaxAge,
		HttpOnly: true,
		Secure:   isHTTPS,
		SameSite: http.SameSiteLaxMode,
	})
}

// saveFnTokenFor 将有效的 Trim-MC-token 加密保存到服务端并同步下发同源 Cookie。
func (b *Bridge) saveFnTokenFor(w http.ResponseWriter, r *http.Request, tok string) {
	tok = strings.TrimSpace(tok)
	if tok == "" {
		return
	}
	if b != nil && b.cfg != nil {
		if err := b.cfg.SetSetting(fnTokenSettingKey, tok); err != nil {
			log.Printf("[webapp-login] 保存飞牛影视 token 失败: %v", err)
		}
		_ = b.cfg.DeleteSettingsByPrefix(fnTokenSettingKey + ":")
	}
	setFnTokenCookie(w, r, tok)
}

// clearFnTokenFor 清除服务端全部飞牛影视 token 及浏览器同源 Cookie。
func (b *Bridge) clearFnTokenFor(w http.ResponseWriter, r *http.Request) {
	if b != nil && b.cfg != nil {
		_ = b.cfg.DeleteSetting(fnTokenSettingKey)
		_ = b.cfg.DeleteSettingsByPrefix(fnTokenSettingKey + ":")
	}
	setFnTokenCookie(w, r, "")
}

// stripFnSessionCookie 从 Cookie 头中剥离 Trim-MC-token，仅保留其余辅助 Cookie（如访问码）。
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

// HandleWebappOAuthCallback 兼容旧书签或缓存访问：不再走统一网关 OAuth，直接 302 回到主页面。
func (b *Bridge) HandleWebappOAuthCallback(w http.ResponseWriter, r *http.Request) {
	http.Redirect(w, r, "/app/anibox/web/", http.StatusFound)
}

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
	req, err := http.NewRequest(http.MethodPost, b.effectiveUpstream()+"/v/api/v1/login", strings.NewReader(string(payload)))
	if err != nil {
		writeErr(w, http.StatusBadGateway, "build request: "+err.Error())
		return
	}
	if authx := genAuthx("/v/api/v1/login", string(payload)); authx != "" {
		req.Header.Set("Authx", authx)
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
	if h := stripHostPort(r.Host); h != "" {
		req.Host = h
	}

	resp, err := b.client.Do(req)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "无法连接飞牛影视服务："+err.Error())
		return
	}
	defer resp.Body.Close()

	data, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	var out map[string]any
	_ = json.Unmarshal(data, &out)

	isHTTPS := requestScheme(r) == "https"
	// 先透传上游返回的非 token 辅助 Cookie，再由 saveFnTokenFor 统一落规范的 Trim-MC-token Cookie
	for _, sc := range resp.Cookies() {
		if strings.EqualFold(sc.Name, "Trim-MC-token") {
			continue
		}
		sc.Secure = isHTTPS
		sc.Domain = ""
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
			log.Printf("[webapp-login] 账号登录成功并保存飞牛 token (user=%s len=%d)", username, len(tok))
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
