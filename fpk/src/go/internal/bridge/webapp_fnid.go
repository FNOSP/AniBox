// webapp_fnid.go —— FN ID 飞牛官方页授权跳转（调用 5ddd.com 官方 FN Connect 接口解析真实地址 → 跳飞牛官方 /signin 登录 → 回调 /v/oauth/result 换票）。
package bridge

import (
	"bytes"
	"context"
	"crypto/md5"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"math/big"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

const (
	oauthCtxCookieName = "anibox_oauth_ctx"
	fnConnectAPIURL    = "https://5ddd.com/api/v1/fn/con"
	fnConnectAPIPath   = "/api/v1/fn/con"
	fnConnectAPIKey    = "zIGtkc3dqZnJpd29qZXJqa2w7c"
)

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

func md5HexStr(s string) string {
	sum := md5.Sum([]byte(s))
	return hex.EncodeToString(sum[:])
}

func sha256HexStr(s string) string {
	sum := sha256.Sum256([]byte(s))
	return hex.EncodeToString(sum[:])
}

func randomSixDigitNonce() string {
	n, err := rand.Int(rand.Reader, big.NewInt(900000))
	if err != nil {
		return fmt.Sprintf("%06d", time.Now().UnixNano()%900000+100000)
	}
	return fmt.Sprintf("%06d", n.Int64()+100000)
}

func formatFnHostToURL(hostPort string, defaultScheme string) string {
	hp := strings.TrimSpace(hostPort)
	if hp == "" {
		return ""
	}
	lower := strings.ToLower(hp)
	if strings.HasPrefix(lower, "http://") || strings.HasPrefix(lower, "https://") {
		if u, err := url.Parse(hp); err == nil && u.Host != "" {
			return u.Scheme + "://" + u.Host
		}
		return ""
	}
	h, p, err := net.SplitHostPort(hp)
	if err == nil {
		scheme := defaultScheme
		if p == "443" {
			return "https://" + h
		}
		if p == "80" {
			return "http://" + h
		}
		if scheme == "" {
			scheme = "https"
		}
		return scheme + "://" + net.JoinHostPort(h, p)
	}
	if defaultScheme == "" {
		defaultScheme = "https"
	}
	return defaultScheme + "://" + hp
}

// resolveFnIdViaOfficialAPI 调用飞牛官方 FN Connect API (POST https://5ddd.com/api/v1/fn/con) 解析真实访问地址。
func (b *Bridge) resolveFnIdViaOfficialAPI(ctx context.Context, fnId string) (string, error) {
	bodyBytes, _ := json.Marshal(map[string]string{"fnId": fnId})
	bodyStr := string(bodyBytes)
	ts := strconv.FormatInt(time.Now().UnixMilli(), 10)
	nonce := randomSixDigitNonce()

	authxPrefix, _ := effectiveAuthx()
	if authxPrefix == "" {
		return "", fmt.Errorf("missing FNTV_AUTHX_KEY build secret for FN Connect API")
	}
	authxRaw := strings.Join([]string{
		authxPrefix,
		fnConnectAPIPath,
		nonce,
		ts,
		md5HexStr(bodyStr),
		fnConnectAPIKey,
	}, "_")
	authx := fmt.Sprintf("nonce=%s&timestamp=%s&sign=%s", nonce, ts, md5HexStr(authxRaw))
	fnSign := sha256HexStr("trim_connect`" + fnId + "`" + ts + "`anna")

	req, err := http.NewRequestWithContext(ctx, http.MethodPost, fnConnectAPIURL, bytes.NewReader(bodyBytes))
	if err != nil {
		return "", err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("authx", authx)
	req.Header.Set("fn-sign", fnSign)
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")

	cli := b.client
	if cli == nil {
		cli = &http.Client{Timeout: 8 * time.Second}
	}
	resp, err := cli.Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()

	raw, _ := io.ReadAll(io.LimitReader(resp.Body, 512<<10))
	var out struct {
		Code int    `json:"code"`
		Msg  string `json:"msg"`
		Data *struct {
			FN   []string `json:"fn"`
			DDNS []string `json:"ddns"`
			IPv4 []string `json:"ipv4"`
			Port struct {
				HTTPSPort int `json:"httpsPort"`
				HTTPPort  int `json:"httpPort"`
			} `json:"port"`
		} `json:"data"`
	}
	if err := json.Unmarshal(raw, &out); err != nil {
		return "", fmt.Errorf("解析 FN Connect 响应失败")
	}
	if out.Code != 0 || out.Data == nil {
		msg := strings.TrimSpace(out.Msg)
		if msg == "" {
			msg = fmt.Sprintf("FN ID 不存在或未启用 FN Connect（code=%d）", out.Code)
		}
		return "", fmt.Errorf("%s", msg)
	}

	// 1) 首选官方中继域名（如 ydmy007.5ddd.com:443 → https://ydmy007.5ddd.com），内外网全可达
	for _, fnHost := range out.Data.FN {
		if u := formatFnHostToURL(fnHost, "https"); u != "" {
			return u, nil
		}
	}
	// 2) 次选 DDNS
	for _, d := range out.Data.DDNS {
		d = strings.TrimSpace(d)
		if d == "" {
			continue
		}
		if out.Data.Port.HTTPSPort > 0 && !strings.Contains(d, ":") {
			return fmt.Sprintf("https://%s:%d", d, out.Data.Port.HTTPSPort), nil
		}
		if u := formatFnHostToURL(d, "https"); u != "" {
			return u, nil
		}
	}
	// 3) 兜底局域网 IPv4
	for _, ip := range out.Data.IPv4 {
		ip = strings.TrimSpace(ip)
		if ip == "" {
			continue
		}
		if out.Data.Port.HTTPPort > 0 {
			return fmt.Sprintf("http://%s:%d", ip, out.Data.Port.HTTPPort), nil
		}
		if out.Data.Port.HTTPSPort > 0 {
			return fmt.Sprintf("https://%s:%d", ip, out.Data.Port.HTTPSPort), nil
		}
	}
	return "", fmt.Errorf("该 FN ID 未返回可用访问地址")
}

// resolveFnIdTarget 解析用户输入的 FN ID（或完整 URL）为真实可访问的飞牛官方基址。
func (b *Bridge) resolveFnIdTarget(ctx context.Context, raw string) (string, error) {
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
	if strings.HasPrefix(lower, "5ddd.com/") {
		s = strings.TrimSpace(s[len("5ddd.com/"):])
	}
	s = strings.Trim(s, "/")
	if s == "" {
		return "", fmt.Errorf("请填写有效的 FN ID")
	}
	if strings.Contains(s, ".") || strings.Contains(s, ":") {
		if isPrivateOrLoopbackHostname(stripHostPort(s)) {
			return "http://" + s, nil
		}
		return "https://" + s, nil
	}

	// 优先调用飞牛官方 FN Connect 接口解析真实地址（如 ydmy007 → https://ydmy007.5ddd.com）
	if resolved, err := b.resolveFnIdViaOfficialAPI(ctx, s); err == nil && resolved != "" {
		return resolved, nil
	} else {
		log.Printf("[webapp-fnid] 官方 FN Connect 解析失败 (fnId=%s): %v，回退标准 5ddd.com 子域", s, err)
	}
	return "https://" + s + ".5ddd.com", nil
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
// 调用飞牛官方 FN Connect 接口解析真实地址，并生成直接跳转飞牛官方 /signin 的授权链接。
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

	origin := strings.TrimRight(strings.TrimSpace(body.Origin), "/")
	if origin == "" {
		origin = resolvePublicOrigin(r)
	}
	if origin == "" {
		writeErr(w, http.StatusBadGateway, "无法识别当前访问地址，请重试")
		return
	}

	ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
	defer cancel()

	targetBase, err := b.resolveFnIdTarget(ctx, body.FnID)
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}

	// 优先从本机飞牛上游获取 app_id（毫秒级且稳定），未命中再请求 targetBase
	appID, localErr := b.fetchOAuthAppIDFromBase(ctx, b.effectiveUpstream())
	if appID == "" {
		if remoteAppID, rerr := b.fetchOAuthAppIDFromBase(ctx, targetBase); rerr == nil && remoteAppID != "" {
			appID = remoteAppID
		} else if localErr != nil {
			writeErr(w, http.StatusBadGateway, "无法获取飞牛授权配置，请检查网络或改用账号登录")
			return
		}
	}
	if appID == "" {
		writeErr(w, http.StatusBadGateway, "当前飞牛系统未开启快捷授权，请改用账号登录")
		return
	}

	// 将 state 与 targetBase 存入短时 HttpOnly Cookie，保持 redirect_uri 干净无 query 参数
	state := issueOAuthState()
	setOAuthCtxCookie(w, r, state, targetBase)

	callback := origin + "/v/oauth/result"
	signinURL := targetBase + "/signin?client_id=" + url.QueryEscape(appID) +
		"&redirect_uri=" + url.QueryEscape(callback)

	log.Printf("[webapp-fnid] 发起 FN ID 官方页登录跳转 (fnId=%s target=%s callback=%s)", strings.TrimSpace(body.FnID), targetBase, callback)
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":         true,
		"signin_url": signinURL,
		"target":     targetBase,
		"callback":   callback,
	})
}
