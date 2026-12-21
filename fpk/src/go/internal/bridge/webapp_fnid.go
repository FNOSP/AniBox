// webapp_fnid.go —— FN ID 飞牛官方页授权跳转（对齐手机端：填 FN ID → 跳飞牛官方 /signin 登录 → 回调 /v/oauth/result 换票）。
package bridge

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"strings"
	"time"
)

const oauthCtxCookieName = "anibox_oauth_ctx"

type oauthCtxCookie struct {
	State      string `json:"s"`
	TargetBase string `json:"t,omitempty"`
}

func setOAuthCtxCookie(w http.ResponseWriter, r *http.Request, state, targetBase string) {
	if w == nil {
		return
	}
	isHTTPS := requestScheme(r) == "https"
	if strings.TrimSpace(state) == "" {
		http.SetCookie(w, &http.Cookie{
			Name:     oauthCtxCookieName,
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
	raw, _ := json.Marshal(oauthCtxCookie{State: state, TargetBase: strings.TrimRight(targetBase, "/")})
	http.SetCookie(w, &http.Cookie{
		Name:     oauthCtxCookieName,
		Value:    url.QueryEscape(string(raw)),
		Path:     "/",
		MaxAge:   300,
		HttpOnly: true,
		Secure:   isHTTPS,
		SameSite: http.SameSiteLaxMode,
	})
}

func readOAuthCtxCookie(r *http.Request) (state, targetBase string) {
	if r == nil {
		return "", ""
	}
	raw := extractCookieByName(r.Header.Get("Cookie"), oauthCtxCookieName)
	if raw == "" {
		return "", ""
	}
	decoded, err := url.QueryUnescape(raw)
	if err != nil {
		decoded = raw
	}
	var c oauthCtxCookie
	if json.Unmarshal([]byte(decoded), &c) != nil {
		return "", ""
	}
	return strings.TrimSpace(c.State), strings.TrimRight(strings.TrimSpace(c.TargetBase), "/")
}

// normalizeFnIdTarget 将用户输入的 FN ID（如 mynas）或完整地址归一化为飞牛官方访问基址。
func normalizeFnIdTarget(raw string) (string, error) {
	s := strings.TrimSpace(strings.TrimPrefix(raw, "/"))
	if s == "" {
		return "", fmt.Errorf("请填写 FN ID")
	}
	lower := strings.ToLower(s)
	if strings.HasPrefix(lower, "http://") || strings.HasPrefix(lower, "https://") {
		u, err := url.Parse(s)
		if err != nil || u.Host == "" {
			return "", fmt.Errorf("FN ID 或地址格式不正确")
		}
		return u.Scheme + "://" + u.Host, nil
	}
	// 兼容用户粘贴 5ddd.com/xxx
	if strings.HasPrefix(lower, "5ddd.com/") {
		s = strings.TrimSpace(s[len("5ddd.com/"):])
	}
	s = strings.Trim(s, "/")
	if s == "" {
		return "", fmt.Errorf("请填写有效的 FN ID")
	}
	// 若已经带点（域名或 IP），默认补 https://；否则按飞牛 FN Connect 标准子域 https://<fnId>.fnos.net
	if strings.Contains(s, ".") || strings.Contains(s, ":") {
		if isPrivateOrLoopbackHostname(stripHostPort(s)) {
			return "http://" + s, nil
		}
		return "https://" + s, nil
	}
	return "https://" + s + ".fnos.net", nil
}

// fetchOAuthAppIDFromBase 向指定飞牛基址拉取 /v/api/v1/sys/config 获取 nas_oauth.app_id。
func (b *Bridge) fetchOAuthAppIDFromBase(ctx context.Context, base string) (string, error) {
	base = strings.TrimRight(strings.TrimSpace(base), "/")
	if base == "" {
		return "", fmt.Errorf("empty base")
	}
	cfgPath := "/v/api/v1/sys/config"
	hdr := make(http.Header)
	if authx := genAuthx(cfgPath, ""); authx != "" {
		hdr.Set("Authx", authx)
	}
	hdr.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
	hostHeader := ""
	if u, err := url.Parse(base); err == nil && u.Host != "" {
		hostHeader = u.Hostname()
	}
	resp, err := b.doFnOSRequest(ctx, b.fnClient, http.MethodGet, base+cfgPath, nil, hdr, hostHeader)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	var out struct {
		Code int `json:"code"`
		Data struct {
			NasOauth struct {
				AppID string `json:"app_id"`
			} `json:"nas_oauth"`
		} `json:"data"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&out); err != nil || out.Code != 0 {
		return "", fmt.Errorf("sys/config decode failed (code=%d)", out.Code)
	}
	return strings.TrimSpace(out.Data.NasOauth.AppID), nil
}

// handleWebappFnIdOAuthStart POST {fnId, origin}
// 生成直接跳转飞牛官方 /signin 的授权链接（与手机端同口径，用户在飞牛官方页输账号密码，授权后跳回 /v/oauth/result）。
func (b *Bridge) handleWebappFnIdOAuthStart(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	var body struct {
		FnID   string `json:"fnId"`
		Origin string `json:"origin"`
	}
	raw, err := io.ReadAll(io.LimitReader(r.Body, 32<<10))
	if err != nil || json.Unmarshal(raw, &body) != nil {
		writeErr(w, http.StatusBadRequest, "bad body")
		return
	}
	targetBase, err := normalizeFnIdTarget(body.FnID)
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}

	origin := strings.TrimRight(strings.TrimSpace(body.Origin), "/")
	if origin == "" {
		origin = resolvePublicOrigin(r)
	}
	if origin == "" {
		writeErr(w, http.StatusBadGateway, "无法识别当前访问地址，请重试")
		return
	}

	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()

	// 优先从 FN ID 对应的飞牛地址获取 app_id；若中继暂不可达，回退使用本机飞牛的 app_id
	appID, fetchErr := b.fetchOAuthAppIDFromBase(ctx, targetBase)
	if appID == "" {
		if localAppID, lerr := b.fetchOAuthAppIDFromBase(ctx, b.effectiveUpstream()); lerr == nil && localAppID != "" {
			appID = localAppID
		} else if fetchErr != nil {
			writeErr(w, http.StatusBadGateway, "无法获取飞牛授权配置，请检查 FN ID 是否正确："+fetchErr.Error())
			return
		}
	}
	if appID == "" {
		writeErr(w, http.StatusBadGateway, "当前飞牛系统未开启快捷授权，请改用账号登录")
		return
	}

	// 将 state 与 targetBase 存入短时 HttpOnly Cookie，保持 redirect_uri 干净无 query 参数（与手机端 /v/oauth/result 完全一致）
	state := issueOAuthState()
	setOAuthCtxCookie(w, r, state, targetBase)

	callback := origin + "/v/oauth/result"
	signinURL := targetBase + "/signin?client_id=" + url.QueryEscape(appID) +
		"&redirect_uri=" + url.QueryEscape(callback)

	log.Printf("[webapp-fnid] 发起 FN ID 官方页登录跳转 (target=%s callback=%s)", targetBase, callback)
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":         true,
		"signin_url": signinURL,
		"target":     targetBase,
		"callback":   callback,
	})
}
