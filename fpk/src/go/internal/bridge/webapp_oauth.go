// webapp_oauth.go —— 飞牛一键快捷授权登录（免输账号密码，独立端口与反代环境均可用）。
//
// 链路：
//   1. 前端点击「飞牛一键授权登录」→ GET /app/anibox/api/bridge/webapp/oauth/start?origin=<location.origin>
//   2. 后端经 doFnOSRequest（自动容忍 5666→5667 自签 HTTPS 与重定向）拉取 /v/api/v1/sys/config 取得 nas_oauth.app_id
//   3. 精确计算飞牛 /signin 授权页基准地址（独立端口自动指向同主机的飞牛 Web 端口，公网域名绝不回退 127.0.0.1）
//   4. 飞牛确认后回调 GET /app/anibox/oauth/result?code=xxx&state=yyy → 服务端经 doFnOSRequest 换取 Trim-MC-token
//      并加密持久化 + 下发 30 天 HttpOnly Cookie → 302 回 /app/anibox/web/。
package bridge

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

type oauthStateEntry struct {
	expires time.Time
}

var (
	oauthStateMu  sync.Mutex
	oauthStateMap = map[string]oauthStateEntry{}
)

func issueOAuthState() string {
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
	oauthStateMap[st] = oauthStateEntry{expires: now.Add(5 * time.Minute)}
	oauthStateMu.Unlock()
	return st
}

func consumeOAuthState(st string) bool {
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
	return !time.Now().After(ent.expires)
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

// resolvePublicOrigin 计算当前浏览器的真实公开 origin（用于构造 OAuth redirect_uri，防止反代下退回 127.0.0.1）。
func resolvePublicOrigin(r *http.Request) string {
	reqHost := forwardedHost(r)
	if reqHost == "" && r != nil {
		reqHost = strings.TrimSpace(r.Host)
	}
	scheme := requestScheme(r)
	headerOrigin := extractHeaderOrigin(r)
	sameOriginFetch := r != nil && strings.EqualFold(strings.TrimSpace(r.Header.Get("Sec-Fetch-Site")), "same-origin")

	if r != nil {
		if qOrig := strings.TrimSpace(r.URL.Query().Get("origin")); qOrig != "" {
			if u, err := url.Parse(qOrig); err == nil && (u.Scheme == "http" || u.Scheme == "https") && u.Host != "" {
				normalized := u.Scheme + "://" + u.Host
				if reqHost == "" || strings.EqualFold(u.Host, reqHost) || strings.EqualFold(u.Hostname(), stripHostPort(reqHost)) {
					return normalized
				}
				if sameOriginFetch && (headerOrigin == "" || strings.EqualFold(headerOrigin, normalized)) {
					return normalized
				}
				if isPrivateOrLoopbackHostname(stripHostPort(reqHost)) && headerOrigin != "" && strings.EqualFold(headerOrigin, normalized) {
					return normalized
				}
			}
		}
	}
	if (reqHost == "" || isLoopbackHostname(stripHostPort(reqHost))) && headerOrigin != "" {
		if hu, err := url.Parse(headerOrigin); err == nil && !isLoopbackHostname(hu.Hostname()) {
			return headerOrigin
		}
	}
	if reqHost == "" {
		return ""
	}
	return scheme + "://" + reqHost
}

// resolveDirectSigninBase 计算飞牛 /signin 授权页基准地址：
//   - 绝不向非本机浏览器返回 127.0.0.1 / localhost；
//   - 绝不把公网域名用户跳到内网 IP，也绝不把 HTTPS 降级为 HTTP；
//   - 独立端口模式（如 http://192.168.0.201:22350）自动指向同主机的飞牛 Web 端口（如 5666 或强制 HTTPS 后的 5667），
//     以便浏览器直接复用飞牛 NAS 既有登录会话实现免密一键授权。
func resolveDirectSigninBase(origin, rawOAuthURL string, finalUpstream *url.URL) string {
	origin = strings.TrimRight(strings.TrimSpace(origin), "/")
	origU, _ := url.Parse(origin)

	// 1) 优先检验上游 sys/config 返回的 nas_oauth.url
	if rawBase := strings.TrimSpace(rawOAuthURL); rawBase != "" {
		if u2, err := url.Parse(rawBase); err == nil && (u2.Scheme == "http" || u2.Scheme == "https") && u2.Host != "" {
			candidate := strings.TrimRight(u2.Scheme+"://"+u2.Host+u2.Path, "/")
			if origU == nil || origU.Host == "" {
				if !isLoopbackHostname(u2.Hostname()) {
					return candidate
				}
			} else {
				loopbackMismatch := isLoopbackHostname(u2.Hostname()) && !isLoopbackHostname(origU.Hostname())
				privateMismatch := isPrivateOrLoopbackHostname(u2.Hostname()) && !isPrivateOrLoopbackHostname(origU.Hostname())
				httpsDowngrade := strings.EqualFold(origU.Scheme, "https") && !strings.EqualFold(u2.Scheme, "https")
				if !loopbackMismatch && !privateMismatch && !httpsDowngrade && strings.EqualFold(u2.Hostname(), origU.Hostname()) {
					return candidate
				}
			}
		}
	}

	if origU == nil || origU.Host == "" {
		return origin
	}

	// 2) 若上游 nas_oauth.url 给了 127.0.0.1:5666 或空，且浏览器当前为内网/局域网独立端口访问（如 :22350），
	//    用浏览器主机名 + 飞牛真实协议与端口构造授权页地址（若上游已重定向至 https:5667 则自动跟进 https:5667）。
	fnScheme := origU.Scheme
	fnPort := ""
	if finalUpstream != nil && finalUpstream.Host != "" {
		if finalUpstream.Scheme == "https" {
			fnScheme = "https"
		}
		fnPort = finalUpstream.Port()
	}
	if rawBase := strings.TrimSpace(rawOAuthURL); rawBase != "" && fnPort == "" {
		if u2, err := url.Parse(rawBase); err == nil && u2.Host != "" {
			if u2.Scheme == "https" {
				fnScheme = "https"
			}
			fnPort = u2.Port()
		}
	}
	if strings.EqualFold(origU.Scheme, "https") {
		fnScheme = "https"
	}

	// 内网/本机独立端口访问（origU 带端口且不同于飞牛 Web 端口）：直跳同主机的飞牛 Web 端口复用 NAS 登录态
	if isPrivateOrLoopbackHostname(origU.Hostname()) && origU.Port() != "" && fnPort != "" && origU.Port() != fnPort {
		return fnScheme + "://" + net.JoinHostPort(origU.Hostname(), fnPort)
	}

	// 公网域名反代访问（无独立端口或同源网关）：保持当前 origin（走反代同源 /signin，不暴露内网端口）
	return origin
}

// handleWebappOAuthStart GET /app/anibox/api/bridge/webapp/oauth/start?origin=...
func (b *Bridge) handleWebappOAuthStart(w http.ResponseWriter, r *http.Request) {
	cfgPath := "/v/api/v1/sys/config"
	origin := resolvePublicOrigin(r)
	hdr := make(http.Header)
	if authx := genAuthx(cfgPath, ""); authx != "" {
		hdr.Set("Authx", authx)
	}
	hostHeader := stripHostPort(r.Host)
	if origU, perr := url.Parse(origin); perr == nil && origU.Host != "" {
		hostHeader = origU.Hostname()
		hdr.Set("X-Forwarded-Host", origU.Host)
		hdr.Set("X-Forwarded-Proto", origU.Scheme)
	}
	if c := stripFnSessionCookie(r.Header.Get("Cookie")); c != "" {
		hdr.Set("Cookie", c)
	}

	resp, err := b.doFnOSRequest(r.Context(), b.fnClient, http.MethodGet, b.effectiveUpstream()+cfgPath, nil, hdr, hostHeader)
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
		writeErr(w, http.StatusBadGateway, "读取飞牛授权配置失败，请改用账号密码登录")
		return
	}
	appID := strings.TrimSpace(out.Data.NasOauth.AppID)
	if appID == "" {
		writeErr(w, http.StatusBadGateway, "当前飞牛系统未开启快捷授权，请直接使用账号密码登录")
		return
	}

	var finalUpstream *url.URL
	if resp.Request != nil && resp.Request.URL != nil {
		finalUpstream = resp.Request.URL
	} else {
		finalUpstream, _ = url.Parse(b.effectiveUpstream())
	}

	signinBase := resolveDirectSigninBase(origin, out.Data.NasOauth.URL, finalUpstream)
	if signinBase == "" || origin == "" {
		writeErr(w, http.StatusBadGateway, "无法推导飞牛授权地址，请直接使用账号密码登录")
		return
	}
	state := issueOAuthState()
	callback := origin + "/app/anibox/oauth/result?state=" + url.QueryEscape(state)
	signin := signinBase + "/signin?client_id=" + url.QueryEscape(appID) +
		"&redirect_uri=" + url.QueryEscape(callback) +
		"&app_name=" + url.QueryEscape("AniBox")

	writeJSON(w, http.StatusOK, map[string]any{
		"ok":         true,
		"app_id":     appID,
		"signin_url": signin,
		"callback":   callback,
	})
}

// HandleWebappOAuthCallback GET /v/oauth/result?code=xxx 或 /app/anibox/oauth/result?code=xxx[&state=yyy]
func (b *Bridge) HandleWebappOAuthCallback(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	q := r.URL.Query()
	code := strings.TrimSpace(q.Get("code"))
	state := strings.TrimSpace(q.Get("state"))
	cookieState, targetBase := readOAuthCtxCookie(r)
	setOAuthCtxCookie(w, r, "", "")
	if state == "" {
		state = cookieState
	}
	if code == "" {
		if errParam := strings.TrimSpace(q.Get("error")); errParam != "" {
			http.Redirect(w, r, "/app/anibox/web/?oauth_err="+url.QueryEscape("授权未完成："+errParam), http.StatusFound)
			return
		}
		http.Redirect(w, r, "/app/anibox/web/", http.StatusFound)
		return
	}
	if state != "" && !consumeOAuthState(state) {
		log.Printf("[webapp-oauth] state 已过期或不匹配")
		http.Redirect(w, r, "/app/anibox/web/?oauth_err="+url.QueryEscape("授权状态已过期，请重新点击前往飞牛登录"), http.StatusFound)
		return
	}

	tok, apiCode, msg, err := b.oauthTokenByCode(r, code, targetBase)
	if err != nil && targetBase != "" {
		// 若 FN ID 中继换票网络波动，回退本机上游再试一次
		tok, apiCode, msg, err = b.oauthTokenByCode(r, code, "")
	}
	if err != nil {
		log.Printf("[webapp-oauth] 换票网络失败: %v", err)
		http.Redirect(w, r, "/app/anibox/web/?oauth_err="+url.QueryEscape("连接飞牛授权服务失败："+err.Error()), http.StatusFound)
		return
	}
	if apiCode != 0 || tok == "" {
		log.Printf("[webapp-oauth] 换票失败: code=%d msg=%s", apiCode, msg)
		http.Redirect(w, r, "/app/anibox/web/?oauth_err="+url.QueryEscape(fmt.Sprintf("授权换票失败（code=%d %s），请重试或改用账号登录", apiCode, msg)), http.StatusFound)
		return
	}

	b.saveFnTokenFor(w, r, tok)
	// 立即解析并缓存当前飞牛用户身份，保证多人模式下首屏数据严格隔离
	b.resolveTokenIdentity(r, tok)
	log.Printf("[webapp-oauth] 飞牛官方页授权成功 (mode=%s len=%d)", b.AccountMode(), len(tok))
	http.Redirect(w, r, "/app/anibox/web/", http.StatusFound)
}

func (b *Bridge) oauthTokenByCode(r *http.Request, code, overrideBase string) (string, int, string, error) {
	payload, _ := json.Marshal(map[string]any{"source": "Trim-NAS", "code": code})
	hdr := make(http.Header)
	if authx := genAuthx("/v/api/v1/auth", string(payload)); authx != "" {
		hdr.Set("Authx", authx)
	}
	hdr.Set("Content-Type", "application/json")
	hdr.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
	if r != nil {
		if c := stripFnSessionCookie(r.Header.Get("Cookie")); c != "" {
			hdr.Set("Cookie", c)
		}
	}
	base := strings.TrimRight(strings.TrimSpace(overrideBase), "/")
	if base == "" {
		base = strings.TrimRight(b.effectiveUpstream(), "/")
	}
	hostHeader := ""
	if u, err := url.Parse(base); err == nil && u.Host != "" && !isLoopbackHostname(u.Hostname()) {
		hostHeader = u.Hostname()
	} else if r != nil {
		hostHeader = stripHostPort(r.Host)
	}
	ctx := r.Context()
	resp, err := b.doFnOSRequest(ctx, b.fnClient, http.MethodPost, base+"/v/api/v1/auth", payload, hdr, hostHeader)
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
	return strings.TrimSpace(out.Data.Token), out.Code, out.Msg, nil
}
