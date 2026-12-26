// Package bridge —— webrs_sorani.go：青空次元（sorani）账号服务与直链播放解析。
//
// 1:1 对齐桌面 Rust src-tauri/src/sorani.rs：
//   · 凭据持久化至 $TRIM_PKGVAR/webrs/sorani-account.json（覆盖升级零丢失）；
//   · 支持 login/register 配置查询、Tianai 滑块拼图验证码、邮箱验证码发送、应用内注册、登录、自动续期与退出登录；
//   · 提供 resolveSoraniEpisodePlayURL 供 webrs_resolve 直出 m3u8 直链。
package bridge

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"math"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	soraniSiteBaseURL    = "https://www.sorani.net"
	soraniAPIBaseURL     = "https://api.sorani.cc/sorani-cms/api"
	soraniDefaultLine    = "anime_jp_m3u8"
	soraniUserAgent      = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
	soraniRenewBeforeSec = 5 * 60
	soraniSessionFile    = "sorani-account.json"
)

type soraniSession struct {
	Version      int    `json:"version"`
	AccessToken  string `json:"access_token"`
	RefreshToken string `json:"refresh_token"`
	Name         string `json:"name"`
	Email        string `json:"email"`
}

var soraniSessionMu sync.Mutex

func (b *Bridge) soraniSessionPath() string {
	return filepath.Join(b.webrsRootDir(), soraniSessionFile)
}

func soraniTokenExp(tok string) int64 {
	parts := strings.Split(strings.TrimSpace(tok), ".")
	if len(parts) != 3 || parts[0] == "" || parts[1] == "" || parts[2] == "" {
		return 0
	}
	payload := strings.TrimRight(parts[1], "=")
	dec, err := base64.RawURLEncoding.DecodeString(payload)
	if err != nil {
		return 0
	}
	var claims map[string]any
	if err := json.Unmarshal(dec, &claims); err != nil {
		return 0
	}
	if exp, ok := claims["exp"].(float64); ok {
		return int64(exp)
	}
	return 0
}

func soraniSessionUsable(s soraniSession) bool {
	return s.RefreshToken != "" &&
		soraniTokenExp(s.AccessToken) > 0 &&
		time.Now().Unix() < soraniTokenExp(s.RefreshToken)
}

func (b *Bridge) loadSoraniSession() soraniSession {
	raw, err := os.ReadFile(b.soraniSessionPath())
	if err != nil || len(raw) > 32*1024 {
		return soraniSession{}
	}
	var s soraniSession
	if err := json.Unmarshal(raw, &s); err != nil || !soraniSessionUsable(s) {
		return soraniSession{}
	}
	return s
}

func (b *Bridge) saveSoraniSession(s soraniSession) {
	p := b.soraniSessionPath()
	if s.RefreshToken == "" {
		_ = os.Remove(p)
		return
	}
	_ = os.MkdirAll(filepath.Dir(p), 0o755)
	if data, err := json.MarshalIndent(s, "", "  "); err == nil {
		_ = os.WriteFile(p, data, 0o600)
	}
}

func soraniStatusMap(s soraniSession) map[string]any {
	ok := soraniSessionUsable(s)
	name, email := "", ""
	if ok {
		name, email = s.Name, s.Email
	}
	return map[string]any{
		"loggedIn": ok,
		"name":     name,
		"email":    email,
	}
}

func soraniAPICall(method, route string, query map[string]string, body any, bearer string) (map[string]any, error) {
	u := soraniAPIBaseURL + route
	if len(query) > 0 {
		qv := url.Values{}
		for k, v := range query {
			qv.Set(k, v)
		}
		u += "?" + qv.Encode()
	}
	var bodyReader io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			return nil, fmt.Errorf("编码请求失败: %w", err)
		}
		bodyReader = bytes.NewReader(raw)
	}
	req, err := http.NewRequest(method, u, bodyReader)
	if err != nil {
		return nil, fmt.Errorf("构造青空请求失败: %w", err)
	}
	req.Header.Set("User-Agent", soraniUserAgent)
	req.Header.Set("Accept", "application/json, text/plain, */*")
	req.Header.Set("Accept-Language", "zh-CN,zh;q=0.9")
	req.Header.Set("Referer", soraniSiteBaseURL+"/")
	req.Header.Set("Origin", soraniSiteBaseURL)
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if strings.TrimSpace(bearer) != "" {
		req.Header.Set("Authorization", "Bearer "+strings.TrimSpace(bearer))
	}

	resp, err := webrsHTTP().Do(req)
	if err != nil {
		return nil, fmt.Errorf("青空次元请求失败: %w", err)
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 4*1024*1024))
	if err != nil {
		return nil, fmt.Errorf("青空次元读取响应失败: %w", err)
	}
	var decoded map[string]any
	if err := json.Unmarshal(raw, &decoded); err != nil {
		return nil, fmt.Errorf("青空次元返回数据格式无效（HTTP %d）", resp.StatusCode)
	}

	codeStr := ""
	switch cv := decoded["code"].(type) {
	case float64:
		codeStr = strconv.FormatInt(int64(cv), 10)
	case string:
		codeStr = strings.TrimSpace(cv)
	}
	if codeStr != "" && codeStr != "200" {
		msg := strings.TrimSpace(strOf(decoded["message"]))
		if msg == "" {
			msg = strings.TrimSpace(strOf(decoded["msg"]))
		}
		if msg == "" {
			msg = "上游返回错误"
		}
		return nil, fmt.Errorf("青空次元：%s", msg)
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("青空次元请求失败（HTTP %d）", resp.StatusCode)
	}
	if d, ok := decoded["data"].(map[string]any); ok {
		return d, nil
	}
	return map[string]any{}, nil
}

func soraniValidScene(scene string) string {
	if strings.EqualFold(strings.TrimSpace(scene), "register") {
		return "register"
	}
	return "login"
}

func soraniValidCaptchaID(id string) bool {
	s := strings.TrimSpace(id)
	if s == "" || len(s) > 128 {
		return false
	}
	for i := 0; i < len(s); i++ {
		c := s[i]
		ok := (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-'
		if !ok {
			return false
		}
	}
	return true
}

func soraniValidTrack(track any) bool {
	obj, ok := track.(map[string]any)
	if !ok {
		return false
	}
	list, ok := obj["trackList"].([]any)
	return ok && len(list) >= 2 && len(list) <= 5000
}

func soraniVerifyCaptcha(scene, captchaID string, track any) (string, error) {
	if !soraniValidCaptchaID(captchaID) || !soraniValidTrack(track) {
		return "", fmt.Errorf("安全验证数据无效，请重新拖动滑块")
	}
	data, err := soraniAPICall(
		http.MethodPost,
		"/auth/behavior-captcha/verify",
		map[string]string{"scene": soraniValidScene(scene)},
		map[string]any{"id": strings.TrimSpace(captchaID), "data": track},
		"",
	)
	if err != nil {
		msg := strings.TrimPrefix(err.Error(), "青空次元：")
		return "", fmt.Errorf("安全验证未通过（%s），请重新拖动滑块", msg)
	}
	tok := strings.TrimSpace(strOf(data["token"]))
	if tok == "" || len(tok) > 4096 {
		return "", fmt.Errorf("安全验证未通过，请重新拖动滑块")
	}
	return tok, nil
}

func soraniSessionFromLogin(data map[string]any, fallbackName, fallbackEmail string) (soraniSession, error) {
	access := strings.TrimSpace(strOf(data["token"]))
	refresh := strings.TrimSpace(strOf(data["refreshToken"]))
	if soraniTokenExp(access) == 0 || soraniTokenExp(refresh) == 0 {
		return soraniSession{}, fmt.Errorf("青空次元未返回有效的登录凭证")
	}
	name := fallbackName
	email := fallbackEmail
	if u, ok := data["user"].(map[string]any); ok {
		if dn := strings.TrimSpace(strOf(u["displayName"])); dn != "" {
			name = dn
		} else if un := strings.TrimSpace(strOf(u["username"])); un != "" {
			name = un
		}
		if em := strings.TrimSpace(strOf(u["email"])); em != "" {
			email = em
		}
	}
	return soraniSession{
		Version:      1,
		AccessToken:  access,
		RefreshToken: refresh,
		Name:         name,
		Email:        email,
	}, nil
}

func (b *Bridge) refreshSoraniSession(cur soraniSession) (soraniSession, error) {
	data, err := soraniAPICall(http.MethodPost, "/auth/refresh", nil, nil, cur.RefreshToken)
	if err != nil {
		msg := err.Error()
		if strings.Contains(msg, "401") || strings.Contains(msg, "403") || strings.Contains(msg, "失效") || strings.Contains(msg, "过期") {
			soraniSessionMu.Lock()
			b.saveSoraniSession(soraniSession{})
			soraniSessionMu.Unlock()
			return soraniSession{}, fmt.Errorf("青空次元登录已失效，请在 设置 → 在线源引擎 中重新登录")
		}
		return soraniSession{}, err
	}
	renewed, err := soraniSessionFromLogin(data, cur.Name, cur.Email)
	if err != nil {
		return soraniSession{}, err
	}
	soraniSessionMu.Lock()
	b.saveSoraniSession(renewed)
	soraniSessionMu.Unlock()
	return renewed, nil
}

func (b *Bridge) ensureSoraniAccessToken() (string, error) {
	soraniSessionMu.Lock()
	sess := b.loadSoraniSession()
	soraniSessionMu.Unlock()
	if !soraniSessionUsable(sess) {
		return "", nil
	}
	if soraniTokenExp(sess.AccessToken)-time.Now().Unix() > soraniRenewBeforeSec {
		return sess.AccessToken, nil
	}
	renewed, err := b.refreshSoraniSession(sess)
	if err != nil {
		return "", err
	}
	return renewed.AccessToken, nil
}

// ───────────────────────── desktop/invoke 命令 ─────────────────────────

func (b *Bridge) soraniCmdAccountStatus() (any, error) {
	soraniSessionMu.Lock()
	sess := b.loadSoraniSession()
	soraniSessionMu.Unlock()
	return soraniStatusMap(sess), nil
}

func (b *Bridge) soraniCmdLoginConfig() (any, error) {
	return soraniAPICall(http.MethodGet, "/auth/login/config", nil, nil, "")
}

func (b *Bridge) soraniCmdRegisterConfig() (any, error) {
	return soraniAPICall(http.MethodGet, "/auth/register/config", nil, nil, "")
}

func (b *Bridge) soraniCmdCaptcha(a map[string]any) (any, error) {
	sc := soraniValidScene(strOf(a["scene"]))
	row, err := soraniAPICall(http.MethodPost, "/auth/behavior-captcha/generate", map[string]string{"scene": sc}, map[string]any{}, "")
	if err != nil {
		return nil, err
	}
	kind := strOf(row["type"])
	if kind != "SLIDER" {
		return nil, fmt.Errorf("青空次元返回了暂不支持的验证方式（%s），请稍后重试", kind)
	}
	id := strOf(row["id"])
	bg := strOf(row["backgroundImage"])
	tpl := strOf(row["templateImage"])
	bgW := int64(jsNum(row["backgroundImageWidth"]))
	bgH := int64(jsNum(row["backgroundImageHeight"]))
	tplW := int64(jsNum(row["templateImageWidth"]))
	tplH := int64(jsNum(row["templateImageHeight"]))
	if !soraniValidCaptchaID(id) || !strings.HasPrefix(bg, "data:image/") || !strings.HasPrefix(tpl, "data:image/") || bgW <= 0 || bgH <= 0 || tplW <= 0 || tplH <= 0 {
		return nil, fmt.Errorf("青空次元验证码数据无效，请重试")
	}
	return map[string]any{
		"id":               id,
		"backgroundImage":  bg,
		"templateImage":    tpl,
		"backgroundWidth":  bgW,
		"backgroundHeight": bgH,
		"templateWidth":    tplW,
		"templateHeight":   tplH,
	}, nil
}

func (b *Bridge) soraniCmdSendCode(a map[string]any) (any, error) {
	email := strings.TrimSpace(strOf(a["email"]))
	if email == "" || !strings.Contains(email, "@") {
		return nil, fmt.Errorf("请输入有效的邮箱地址")
	}
	body := map[string]any{"email": email}
	cid := strings.TrimSpace(strOf(a["captchaId"]))
	if cid == "" {
		cid = strings.TrimSpace(strOf(a["captcha_id"]))
	}
	if cid != "" && a["track"] != nil {
		tok, err := soraniVerifyCaptcha("register", cid, a["track"])
		if err != nil {
			return nil, err
		}
		body["captchaToken"] = tok
	}
	return soraniAPICall(http.MethodPost, "/auth/send-verification-code", nil, body, "")
}

func (b *Bridge) soraniCmdRegister(a map[string]any) (any, error) {
	username := strings.TrimSpace(strOf(a["username"]))
	email := strings.TrimSpace(strOf(a["email"]))
	password := strOf(a["password"])
	confirm := strOf(a["confirmPassword"])
	if confirm == "" {
		confirm = strOf(a["confirm_password"])
	}
	if username == "" || email == "" || password == "" || confirm == "" {
		return nil, fmt.Errorf("请完整填写用户名、邮箱、密码和确认密码")
	}
	if password != confirm {
		return nil, fmt.Errorf("两次输入的密码不一致")
	}
	body := map[string]any{
		"username":        username,
		"email":           email,
		"password":        password,
		"confirmPassword": confirm,
	}
	if nick := strings.TrimSpace(strOf(a["nickname"])); nick != "" {
		body["nickname"] = nick
	}
	evc := strings.TrimSpace(strOf(a["emailVerificationCode"]))
	if evc == "" {
		evc = strings.TrimSpace(strOf(a["email_verification_code"]))
	}
	if evc != "" {
		body["emailVerificationCode"] = evc
	}
	inv := strings.TrimSpace(strOf(a["invitationCode"]))
	if inv == "" {
		inv = strings.TrimSpace(strOf(a["invitation_code"]))
	}
	if inv != "" {
		body["invitationCode"] = inv
	}
	cid := strings.TrimSpace(strOf(a["captchaId"]))
	if cid == "" {
		cid = strings.TrimSpace(strOf(a["captcha_id"]))
	}
	if cid != "" && a["track"] != nil {
		tok, err := soraniVerifyCaptcha("register", cid, a["track"])
		if err != nil {
			return nil, err
		}
		body["captchaToken"] = tok
	}
	return soraniAPICall(http.MethodPost, "/auth/register", nil, body, "")
}

func (b *Bridge) soraniCmdLogin(a map[string]any) (any, error) {
	identifier := strings.TrimSpace(strOf(a["identifier"]))
	password := strOf(a["password"])
	if identifier == "" || len(identifier) > 128 {
		return nil, fmt.Errorf("请输入青空次元用户名或邮箱")
	}
	if password == "" || len(password) > 128 {
		return nil, fmt.Errorf("请输入青空次元密码")
	}
	body := map[string]any{
		"identifier": identifier,
		"password":   password,
	}
	cid := strings.TrimSpace(strOf(a["captchaId"]))
	if cid == "" {
		cid = strings.TrimSpace(strOf(a["captcha_id"]))
	}
	if cid != "" && a["track"] != nil {
		tok, err := soraniVerifyCaptcha("login", cid, a["track"])
		if err != nil {
			return nil, err
		}
		body["captchaToken"] = tok
	}
	data, err := soraniAPICall(http.MethodPost, "/auth/login", nil, body, "")
	if err != nil {
		return nil, err
	}
	fallbackEmail := ""
	if strings.Contains(identifier, "@") {
		fallbackEmail = identifier
	}
	sess, err := soraniSessionFromLogin(data, identifier, fallbackEmail)
	if err != nil {
		return nil, err
	}
	soraniSessionMu.Lock()
	b.saveSoraniSession(sess)
	soraniSessionMu.Unlock()
	return soraniStatusMap(sess), nil
}

func (b *Bridge) soraniCmdLogout() (any, error) {
	soraniSessionMu.Lock()
	old := b.loadSoraniSession()
	b.saveSoraniSession(soraniSession{})
	soraniSessionMu.Unlock()
	if old.AccessToken != "" {
		_, _ = soraniAPICall(http.MethodPost, "/auth/logout", nil, nil, old.AccessToken)
	}
	return map[string]any{"loggedIn": false, "name": "", "email": ""}, nil
}

// parseSoraniEpisodePageURL 解析 https://www.sorani.net/anime/mal/<video_id>/episode/<order>
func parseSoraniEpisodePageURL(pageURL string) (string, string, bool) {
	u, err := url.Parse(strings.TrimSpace(pageURL))
	if err != nil {
		return "", "", false
	}
	rawSegs := strings.Split(strings.Trim(u.Path, "/"), "/")
	epPos := -1
	for i, s := range rawSegs {
		if s == "episode" {
			epPos = i
			break
		}
	}
	if epPos < 1 || epPos+1 >= len(rawSegs) {
		return "", "", false
	}
	vid := strings.TrimSpace(rawSegs[epPos-1])
	order := strings.TrimSpace(rawSegs[epPos+1])
	if vid == "" || order == "" {
		return "", "", false
	}
	return vid, order, true
}

func matchSoraniEpisodeID(detail map[string]any, targetOrder string) string {
	eps, ok := detail["episodes"].([]any)
	if !ok {
		return ""
	}
	wantNum, wantIsNum := strconv.ParseFloat(targetOrder, 64)
	for _, raw := range eps {
		ep, ok := raw.(map[string]any)
		if !ok {
			continue
		}
		if en, ok := ep["enabled"].(bool); ok && !en {
			continue
		}
		matched := false
		switch ov := ep["episodeOrder"].(type) {
		case float64:
			if wantIsNum == nil && math.Abs(ov-wantNum) < 1e-6 {
				matched = true
			}
		case string:
			if strings.TrimSpace(ov) == targetOrder {
				matched = true
			}
		}
		if !matched {
			continue
		}
		idVal := ep["episodeId"]
		if idVal == nil {
			idVal = ep["id"]
		}
		switch iv := idVal.(type) {
		case string:
			if s := strings.TrimSpace(iv); s != "" {
				return s
			}
		case float64:
			if math.Trunc(iv) == iv {
				return strconv.FormatInt(int64(iv), 10)
			}
			return strconv.FormatFloat(iv, 'f', -1, 64)
		}
	}
	return ""
}

func soraniLoginRejected(row map[string]any) bool {
	canPlay, ok := row["canPlay"].(bool)
	msg := strOf(row["message"])
	return ok && !canPlay && strings.Contains(msg, "登录")
}

func (b *Bridge) resolveSoraniEpisodePlayURL(pageURL string) (string, error) {
	vid, epOrder, ok := parseSoraniEpisodePageURL(pageURL)
	if !ok {
		return "", fmt.Errorf("无法从青空播放页提取剧集编号")
	}
	detail, err := soraniAPICall(http.MethodGet, "/video/"+url.PathEscape(vid), nil, nil, "")
	if err != nil {
		return "", err
	}
	episodeID := matchSoraniEpisodeID(detail, epOrder)
	if episodeID == "" {
		return "", fmt.Errorf("青空次元未找到第 %s 集对应分集 ID", epOrder)
	}
	token, err := b.ensureSoraniAccessToken()
	if err != nil {
		return "", err
	}
	route := "/video/episode/" + url.PathEscape(episodeID) + "/play"
	row, err := soraniAPICall(http.MethodGet, route, map[string]string{"lineCode": soraniDefaultLine}, nil, token)
	if err != nil {
		return "", err
	}
	if token != "" && soraniLoginRejected(row) {
		soraniSessionMu.Lock()
		sess := b.loadSoraniSession()
		soraniSessionMu.Unlock()
		if soraniSessionUsable(sess) {
			if renewed, err2 := b.refreshSoraniSession(sess); err2 == nil {
				token = renewed.AccessToken
				row, err = soraniAPICall(http.MethodGet, route, map[string]string{"lineCode": soraniDefaultLine}, nil, token)
				if err != nil {
					return "", err
				}
			}
		}
	}
	if canPlay, ok := row["canPlay"].(bool); ok && !canPlay {
		if soraniLoginRejected(row) {
			if token == "" {
				return "", fmt.Errorf("青空次元需要登录后才能播放，请在 设置 → 在线源引擎 中登录或注册青空账号")
			}
			return "", fmt.Errorf("青空次元登录已失效，请在 设置 → 在线源引擎 中重新登录")
		}
		msg := strings.TrimSpace(strOf(row["message"]))
		if msg == "" {
			msg = "该分集暂不可播放"
		}
		return "", fmt.Errorf("青空次元：%s", msg)
	}
	playURL := strings.TrimSpace(strOf(row["playUrl"]))
	if playURL == "" {
		playURL = strings.TrimSpace(strOf(row["url"]))
	}
	if playURL == "" {
		return "", fmt.Errorf("青空次元该分集暂无可用播放地址（线路 %s）", soraniDefaultLine)
	}
	return playURL, nil
}
