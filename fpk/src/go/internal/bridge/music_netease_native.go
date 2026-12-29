// Package bridge —— music_netease_native.go：参考 chenpingonline/fnos-music-ext 纯 Go 标准库
// 实现网易云音乐 WEAPI 二维码扫码登录、登录态 0600 持久化、EAPI 搜索、每日推荐、热榜、个人歌单与高品/无损音流。
package bridge

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/md5"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math/big"
	"net/http"
	"net/http/cookiejar"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	neteaseWEAPIUserAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 11_1_0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
	neteaseEAPIUserAgent  = "NeteaseMusic 9.0.90/5038 (iPhone; iOS 16.2; zh_CN)"
	neteaseWEAPIModulus   = "00e0b509f6259df8642dbc35662901477df22677ec152b5ff68ace615bb7b725152b3ab17a876aea8a5aa76d2e417629ec4ee341f56135fccf695280104e0312ecbda92557c93870114af6c9d05c4f7f0c3685b7a46bee255932575cce10b424d813cfe4875d3e82047b97ddef52741d546b8e289dc6935b3ece0462db0a22b8e7"
)

// NeteaseAccountState 网易云登录状态摘要（供 Web 设置页与跨端状态展示，绝不泄露 Cookie 明文）。
type NeteaseAccountState struct {
	LoggedIn  bool   `json:"loggedIn"`
	UID       int64  `json:"uid,omitempty"`
	Nickname  string `json:"nickname,omitempty"`
	AvatarURL string `json:"avatarUrl,omitempty"`
	VipType   int    `json:"vipType,omitempty"`
	UpdatedAt int64  `json:"updatedAt,omitempty"`
}

// NeteaseQRSession 二维码扫码会话。
type NeteaseQRSession struct {
	Key   string `json:"key"`
	QRURL string `json:"qrUrl"`
}

// NeteaseQRCheckResult 二维码轮询状态。
type NeteaseQRCheckResult struct {
	Code     int64                `json:"code"`
	State    string               `json:"state"` // "waiting" | "scanned" | "success" | "expired"
	Message  string               `json:"message"`
	LoggedIn bool                 `json:"loggedIn"`
	Account  *NeteaseAccountState `json:"account,omitempty"`
}

// NeteasePlaylistBrief 网易云歌单/榜单摘要。
type NeteasePlaylistBrief struct {
	ID         string `json:"id"`
	Title      string `json:"title"`
	CoverURL   string `json:"coverUrl,omitempty"`
	TrackCount int    `json:"trackCount,omitempty"`
	Creator    string `json:"creator,omitempty"`
}

type neteaseNativeClient struct {
	mu          sync.Mutex
	sessionPath string
	cookie      string
	deviceID    string
	account     NeteaseAccountState
	webClient   *http.Client
	webBase     *url.URL
	eapiClient  *http.Client
}

type neteasePersistedSession struct {
	Cookie  string              `json:"cookie"`
	Account NeteaseAccountState `json:"account"`
}

var (
	neteaseClientMu  sync.Mutex
	neteaseClientMap = map[string]*neteaseNativeClient{}
)

func (b *Bridge) neteaseClient() *neteaseNativeClient {
	dir := b.musicEngineRootDir()
	neteaseClientMu.Lock()
	defer neteaseClientMu.Unlock()
	if c, ok := neteaseClientMap[dir]; ok {
		return c
	}
	jar, _ := cookiejar.New(nil)
	webBase, _ := url.Parse("https://music.163.com")
	dev := make([]byte, 26)
	_, _ = rand.Read(dev)
	nuid := make([]byte, 16)
	_, _ = rand.Read(nuid)
	devID := strings.ToUpper(hex.EncodeToString(dev))
	now := strconv.FormatInt(time.Now().UnixMilli(), 10)
	defaults := map[string]string{
		"deviceId":      devID,
		"os":            "pc",
		"appver":        "3.1.17.204416",
		"osver":         "Microsoft-Windows-10-Professional-build-19045-64bit",
		"channel":       "netease",
		"__remember_me": "true",
		"_ntes_nuid":    hex.EncodeToString(nuid),
		"_ntes_nnid":    hex.EncodeToString(nuid) + "," + now,
		"WNMCID":        hex.EncodeToString(nuid[:3]) + "." + now + ".01.0",
		"WEVNSM":        "1.0.0",
	}
	for k, v := range defaults {
		jar.SetCookies(webBase, []*http.Cookie{{Name: k, Value: v, Path: "/"}})
	}
	c := &neteaseNativeClient{
		sessionPath: filepath.Join(dir, "netease_session.json"),
		deviceID:    devID,
		webBase:     webBase,
		webClient:   &http.Client{Jar: jar, Timeout: 14 * time.Second},
		eapiClient:  &http.Client{Timeout: 14 * time.Second},
	}
	c.loadSessionLocked()
	neteaseClientMap[dir] = c
	return c
}

func (n *neteaseNativeClient) loadSessionLocked() {
	raw, err := os.ReadFile(n.sessionPath)
	if err != nil || len(raw) == 0 || len(raw) > 16384 {
		return
	}
	var saved neteasePersistedSession
	if err := json.Unmarshal(raw, &saved); err != nil {
		return
	}
	if !validNeteaseCookie(saved.Cookie) {
		return
	}
	n.cookie = saved.Cookie
	n.account = saved.Account
	n.account.LoggedIn = true
	n.seedWebCookies(saved.Cookie)
}

func (n *neteaseNativeClient) seedWebCookies(raw string) {
	req := http.Request{Header: make(http.Header)}
	req.Header.Set("Cookie", raw)
	for _, ck := range req.Cookies() {
		ck.Path = "/"
		n.webClient.Jar.SetCookies(n.webBase, []*http.Cookie{ck})
	}
}

func validNeteaseCookie(v string) bool {
	if len(v) < 6 || len(v) > 4096 || strings.ContainsAny(v, "\r\n\x00") {
		return false
	}
	return strings.Contains(v, "MUSIC_U=")
}

func normalizeNeteaseCookies(raw string) string {
	var out []string
	seen := map[string]bool{}
	for _, part := range strings.Split(raw, ";") {
		kv := strings.SplitN(strings.TrimSpace(part), "=", 2)
		if len(kv) != 2 {
			continue
		}
		k := strings.TrimSpace(kv[0])
		v := strings.TrimSpace(kv[1])
		if v == "" || seen[k] {
			continue
		}
		if k == "MUSIC_U" || k == "__csrf" || k == "NMTID" {
			seen[k] = true
			out = append(out, k+"="+v)
		}
	}
	return strings.Join(out, "; ")
}

func (n *neteaseNativeClient) persistSessionLocked(cookie string, acct NeteaseAccountState) error {
	if !validNeteaseCookie(cookie) {
		return errors.New("未返回有效 MUSIC_U 登录凭据")
	}
	dir := filepath.Dir(n.sessionPath)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	acct.LoggedIn = true
	acct.UpdatedAt = time.Now().UnixMilli()
	raw, err := json.Marshal(neteasePersistedSession{Cookie: cookie, Account: acct})
	if err != nil {
		return err
	}
	tmp := n.sessionPath + ".tmp"
	if err := os.WriteFile(tmp, raw, 0o600); err != nil {
		return err
	}
	if err := os.Rename(tmp, n.sessionPath); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	n.cookie = cookie
	n.account = acct
	n.seedWebCookies(cookie)
	return nil
}

func (n *neteaseNativeClient) Logout() {
	n.mu.Lock()
	defer n.mu.Unlock()
	n.cookie = ""
	n.account = NeteaseAccountState{}
	_ = os.Remove(n.sessionPath)
}

func (n *neteaseNativeClient) CachedStatus() NeteaseAccountState {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.account
}

// ───────────────────────── WEAPI / EAPI 加密（纯 Go 标准库） ─────────────────────────

func neteaseWeapiForm(params any) (url.Values, error) {
	rnd := make([]byte, 8)
	if _, err := rand.Read(rnd); err != nil {
		return nil, err
	}
	key := []byte(hex.EncodeToString(rnd))
	raw, err := json.Marshal(params)
	if err != nil {
		return nil, err
	}
	aesCBC := func(in, k []byte) []byte {
		pad := aes.BlockSize - len(in)%aes.BlockSize
		plain := make([]byte, len(in)+pad)
		copy(plain, in)
		for i := len(in); i < len(plain); i++ {
			plain[i] = byte(pad)
		}
		block, _ := aes.NewCipher(k)
		out := make([]byte, len(plain))
		cipher.NewCBCEncrypter(block, []byte("0102030405060708")).CryptBlocks(out, plain)
		return []byte(base64.StdEncoding.EncodeToString(out))
	}
	encrypted := aesCBC(aesCBC(raw, []byte("0CoJUm6Qyw8W8jud")), key)
	rev := make([]byte, len(key))
	for i := range key {
		rev[len(key)-1-i] = key[i]
	}
	mod, _ := new(big.Int).SetString(neteaseWEAPIModulus, 16)
	sec := new(big.Int).Exp(new(big.Int).SetBytes(rev), big.NewInt(65537), mod)
	return url.Values{
		"params":    {string(encrypted)},
		"encSecKey": {fmt.Sprintf("%0256x", sec)},
	}, nil
}

func neteaseEapiForm(apiPath string, params any) (url.Values, error) {
	body, err := json.Marshal(params)
	if err != nil {
		return nil, err
	}
	sign := md5.Sum([]byte("nobody" + apiPath + "use" + string(body) + "md5forencrypt"))
	plain := []byte(fmt.Sprintf("%s-36cd479b6b5-%s-36cd479b6b5-%x", apiPath, body, sign))
	block, err := aes.NewCipher([]byte("e82ckenh8dichen8"))
	if err != nil {
		return nil, err
	}
	pad := aes.BlockSize - len(plain)%aes.BlockSize
	for i := 0; i < pad; i++ {
		plain = append(plain, byte(pad))
	}
	enc := make([]byte, len(plain))
	for i := 0; i < len(plain); i += aes.BlockSize {
		block.Encrypt(enc[i:i+aes.BlockSize], plain[i:i+aes.BlockSize])
	}
	return url.Values{"params": {strings.ToUpper(hex.EncodeToString(enc))}}, nil
}

func decodeNeteaseEAPIResponse(body []byte) ([]byte, error) {
	trim := strings.TrimSpace(string(body))
	if strings.HasPrefix(trim, "{") || strings.HasPrefix(trim, "[") {
		return []byte(trim), nil
	}
	if len(body) == 0 || len(body)%aes.BlockSize != 0 {
		return nil, errors.New("网易云 EAPI 响应格式异常")
	}
	b, err := aes.NewCipher([]byte("e82ckenh8dichen8"))
	if err != nil {
		return nil, err
	}
	plain := make([]byte, len(body))
	for i := 0; i < len(body); i += aes.BlockSize {
		b.Decrypt(plain[i:i+aes.BlockSize], body[i:i+aes.BlockSize])
	}
	pad := int(plain[len(plain)-1])
	if pad < 1 || pad > aes.BlockSize {
		return nil, errors.New("网易云 EAPI 填充校验失败")
	}
	plain = plain[:len(plain)-pad]
	if !json.Valid(plain) {
		return nil, errors.New("网易云 EAPI 解密 JSON 无效")
	}
	return plain, nil
}

func (n *neteaseNativeClient) webPost(ctx context.Context, path string, params map[string]any) (map[string]any, string, error) {
	if params == nil {
		params = map[string]any{}
	}
	csrf := ""
	for _, c := range n.webClient.Jar.Cookies(n.webBase) {
		if c.Name == "__csrf" {
			csrf = c.Value
		}
	}
	params["csrf_token"] = csrf
	form, err := neteaseWeapiForm(params)
	if err != nil {
		return nil, "", err
	}
	u := *n.webBase
	u.Path = path
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, u.String(), strings.NewReader(form.Encode()))
	if err != nil {
		return nil, "", err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.Header.Set("Referer", "https://music.163.com/")
	req.Header.Set("User-Agent", neteaseWEAPIUserAgent)
	resp, err := n.webClient.Do(req)
	if err != nil {
		return nil, "", errors.New("网易云接口连接失败，请稍后重试")
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 2<<20))
	if err != nil {
		return nil, "", err
	}
	var obj map[string]any
	if err := json.Unmarshal(raw, &obj); err != nil || obj == nil {
		return nil, "", fmt.Errorf("网易云响应异常 (HTTP %d)", resp.StatusCode)
	}
	var cks []string
	for _, c := range resp.Cookies() {
		if c.Name == "MUSIC_U" || c.Name == "NMTID" || c.Name == "__csrf" {
			cks = append(cks, c.Name+"="+c.Value)
		}
	}
	return obj, strings.Join(cks, "; "), nil
}

func (n *neteaseNativeClient) eapiPost(ctx context.Context, apiPath string, params map[string]any) (map[string]any, error) {
	n.mu.Lock()
	cookie := n.cookie
	devID := n.deviceID
	n.mu.Unlock()
	if params == nil {
		params = map[string]any{}
	}
	now := time.Now()
	header := map[string]any{
		"os":          "iphone",
		"appver":      "9.0.90",
		"osver":       "16.2",
		"channel":     "distribution",
		"deviceId":    devID,
		"versioncode": "140",
		"mobilename":  "",
		"resolution":  "1920x1080",
		"buildver":    strconv.FormatInt(now.Unix(), 10),
		"__csrf":      "",
		"requestId":   fmt.Sprintf("%d_%04d", now.UnixMilli(), now.UnixNano()%10000),
	}
	if cookie != "" {
		r := &http.Request{Header: make(http.Header)}
		r.Header.Set("Cookie", cookie)
		for _, c := range r.Cookies() {
			if c.Name == "MUSIC_U" || c.Name == "NMTID" || c.Name == "__csrf" {
				header[c.Name] = c.Value
			}
		}
	}
	headerJSON, _ := json.Marshal(header)
	payload := make(map[string]any, len(params)+2)
	for k, v := range params {
		payload[k] = v
	}
	payload["header"] = string(headerJSON)
	payload["e_r"] = true
	form, err := neteaseEapiForm(apiPath, payload)
	if err != nil {
		return nil, err
	}
	target := "https://interface.music.163.com" + strings.Replace(apiPath, "/api/", "/eapi/", 1)
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, target, strings.NewReader(form.Encode()))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.Header.Set("Referer", "https://music.163.com/")
	req.Header.Set("User-Agent", neteaseEAPIUserAgent)
	req.Header.Set("Accept", "*/*")
	keys := make([]string, 0, len(header))
	for k := range header {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, k := range keys {
		req.AddCookie(&http.Cookie{Name: k, Value: fmt.Sprint(header[k])})
	}
	resp, err := n.eapiClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 400 {
		return nil, fmt.Errorf("网易云接口返回 HTTP %d", resp.StatusCode)
	}
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return nil, err
	}
	decoded, err := decodeNeteaseEAPIResponse(raw)
	if err != nil {
		return nil, err
	}
	var obj map[string]any
	if err := json.Unmarshal(decoded, &obj); err != nil {
		return nil, err
	}
	return obj, nil
}

// ───────────────────────── 网易云二维码扫码登录与账号验证 ─────────────────────────

func (n *neteaseNativeClient) BeginQRLogin(ctx context.Context) (NeteaseQRSession, error) {
	obj, _, err := n.webPost(ctx, "/weapi/login/qrcode/unikey", map[string]any{"type": 3})
	if err != nil {
		return NeteaseQRSession{}, err
	}
	key := anyToString(obj["unikey"])
	if key == "" {
		if data, ok := obj["data"].(map[string]any); ok {
			key = anyToString(data["unikey"])
			if key == "" {
				key = anyToString(data["codekey"])
			}
		}
	}
	if key == "" {
		return NeteaseQRSession{}, errors.New("获取网易云登录二维码 Key 失败")
	}
	return NeteaseQRSession{
		Key:   key,
		QRURL: "https://music.163.com/login?codekey=" + url.QueryEscape(key),
	}, nil
}

func (n *neteaseNativeClient) CheckQRLogin(ctx context.Context, key string) (NeteaseQRCheckResult, error) {
	key = strings.TrimSpace(key)
	if key == "" {
		return NeteaseQRCheckResult{}, errors.New("缺少二维码 key")
	}
	obj, setCookie, err := n.webPost(ctx, "/weapi/login/qrcode/client/login", map[string]any{
		"type": 3,
		"key":  key,
	})
	if err != nil {
		return NeteaseQRCheckResult{}, err
	}
	code := anyToInt64(obj["code"])
	if (code == 0 || code == 200) && obj["data"] != nil {
		if dm, ok := obj["data"].(map[string]any); ok {
			if nc := anyToInt64(dm["code"]); nc != 0 {
				code = nc
			}
		}
	}
	switch code {
	case 800:
		return NeteaseQRCheckResult{Code: code, State: "expired", Message: "二维码已过期，请重新生成"}, nil
	case 801:
		return NeteaseQRCheckResult{Code: code, State: "waiting", Message: "请使用网易云音乐 App 扫码"}, nil
	case 802:
		return NeteaseQRCheckResult{Code: code, State: "scanned", Message: "已扫码，请在手机端确认登录"}, nil
	case 803:
		rawCookie := setCookie
		if rawCookie == "" {
			rawCookie = anyToString(obj["cookie"])
		}
		norm := normalizeNeteaseCookies(rawCookie)
		if !validNeteaseCookie(norm) {
			return NeteaseQRCheckResult{}, errors.New("网易云授权成功但未获取到有效 MUSIC_U 凭据")
		}
		n.mu.Lock()
		n.cookie = norm
		n.seedWebCookies(norm)
		n.mu.Unlock()
		acct, _ := n.RefreshAccount(ctx)
		n.mu.Lock()
		pErr := n.persistSessionLocked(norm, acct)
		savedAcct := n.account
		n.mu.Unlock()
		if pErr != nil {
			return NeteaseQRCheckResult{}, pErr
		}
		return NeteaseQRCheckResult{
			Code:     code,
			State:    "success",
			Message:  "登录成功",
			LoggedIn: true,
			Account:  &savedAcct,
		}, nil
	default:
		return NeteaseQRCheckResult{
			Code:    code,
			State:   "waiting",
			Message: fmt.Sprintf("等待确认 (%d)", code),
		}, nil
	}
}

func (n *neteaseNativeClient) RefreshAccount(ctx context.Context) (NeteaseAccountState, error) {
	n.mu.Lock()
	cookie := n.cookie
	n.mu.Unlock()
	if cookie == "" {
		return NeteaseAccountState{}, nil
	}
	obj, _, err := n.webPost(ctx, "/weapi/nuser/account/get", nil)
	if err != nil {
		return n.CachedStatus(), err
	}
	acctObj, _ := obj["account"].(map[string]any)
	profObj, _ := obj["profile"].(map[string]any)
	uid := anyToInt64(acctObj["id"])
	if uid <= 0 {
		uid = anyToInt64(profObj["userId"])
	}
	if uid <= 0 {
		return NeteaseAccountState{LoggedIn: false}, nil
	}
	state := NeteaseAccountState{
		LoggedIn:  true,
		UID:       uid,
		Nickname:  anyToString(profObj["nickname"]),
		AvatarURL: anyToString(profObj["avatarUrl"]),
		VipType:   int(anyToInt64(acctObj["vipType"])),
		UpdatedAt: time.Now().UnixMilli(),
	}
	n.mu.Lock()
	n.account = state
	_ = n.persistSessionLocked(cookie, state)
	n.mu.Unlock()
	return state, nil
}

// ───────────────────────── 网易云原生搜索 / 每日推荐 / 榜单 / 歌单 / 音流 ─────────────────────────

func parseNeteaseSongMap(row map[string]any) (MusicOnlineTrack, bool) {
	id := anyToString(row["id"])
	title := anyToString(row["name"])
	if id == "" || title == "" {
		return MusicOnlineTrack{}, false
	}
	var artists []string
	for _, key := range []string{"ar", "artists"} {
		if arr, ok := row[key].([]any); ok {
			for _, it := range arr {
				if m, ok2 := it.(map[string]any); ok2 {
					if nm := anyToString(m["name"]); nm != "" {
						artists = append(artists, nm)
					}
				}
			}
			if len(artists) > 0 {
				break
			}
		}
	}
	albumName := ""
	coverURL := ""
	for _, key := range []string{"al", "album"} {
		if am, ok := row[key].(map[string]any); ok {
			albumName = anyToString(am["name"])
			coverURL = anyToString(am["picUrl"])
			if coverURL != "" {
				coverURL = strings.Replace(coverURL, "http://", "https://", 1)
			}
			break
		}
	}
	dur := anyToInt64(row["dt"])
	if dur <= 0 {
		dur = anyToInt64(row["duration"])
	}
	return MusicOnlineTrack{
		ID:       id,
		Title:    title,
		Artist:   strings.Join(artists, " / "),
		Artists:  artists,
		Album:    albumName,
		Source:   "netease",
		PicID:    id,
		UrlID:    id,
		LyricID:  id,
		CoverURL: coverURL,
		Duration: dur,
	}, true
}

func (n *neteaseNativeClient) Search(ctx context.Context, keyword string, page, limit int) ([]MusicOnlineTrack, error) {
	if page < 1 {
		page = 1
	}
	if limit <= 0 || limit > 50 {
		limit = 20
	}
	obj, err := n.eapiPost(ctx, "/api/cloudsearch/pc", map[string]any{
		"s":      keyword,
		"type":   1,
		"offset": (page - 1) * limit,
		"limit":  limit,
		"total":  true,
	})
	if err != nil {
		return nil, err
	}
	resObj, _ := obj["result"].(map[string]any)
	rows, _ := resObj["songs"].([]any)
	out := make([]MusicOnlineTrack, 0, len(rows))
	for _, r := range rows {
		if m, ok := r.(map[string]any); ok {
			if tr, ok2 := parseNeteaseSongMap(m); ok2 {
				out = append(out, tr)
			}
		}
	}
	return out, nil
}

func (n *neteaseNativeClient) DailyRecommend(ctx context.Context) ([]MusicOnlineTrack, error) {
	if !n.CachedStatus().LoggedIn {
		// 未登录时回落网易云热歌榜（3778678）
		return n.PlaylistTracks(ctx, "3778678", 30)
	}
	obj, err := n.eapiPost(ctx, "/api/v3/discovery/recommend/songs", map[string]any{})
	if err != nil {
		return n.PlaylistTracks(ctx, "3778678", 30)
	}
	var rows []any
	if dm, ok := obj["data"].(map[string]any); ok {
		rows, _ = dm["dailySongs"].([]any)
	}
	if len(rows) == 0 {
		rows, _ = obj["recommend"].([]any)
	}
	out := make([]MusicOnlineTrack, 0, len(rows))
	for _, r := range rows {
		if m, ok := r.(map[string]any); ok {
			if tr, ok2 := parseNeteaseSongMap(m); ok2 {
				out = append(out, tr)
			}
		}
	}
	if len(out) == 0 {
		return n.PlaylistTracks(ctx, "3778678", 30)
	}
	return out, nil
}

func (n *neteaseNativeClient) PlaylistTracks(ctx context.Context, playlistID string, limit int) ([]MusicOnlineTrack, error) {
	if limit <= 0 || limit > 200 {
		limit = 60
	}
	obj, err := n.eapiPost(ctx, "/api/v6/playlist/detail", map[string]any{
		"id": playlistID,
		"n":  limit,
		"s":  0,
	})
	if err != nil {
		return nil, err
	}
	pl, _ := obj["playlist"].(map[string]any)
	rows, _ := pl["tracks"].([]any)
	out := make([]MusicOnlineTrack, 0, len(rows))
	for _, r := range rows {
		if m, ok := r.(map[string]any); ok {
			if tr, ok2 := parseNeteaseSongMap(m); ok2 {
				out = append(out, tr)
				if len(out) >= limit {
					break
				}
			}
		}
	}
	return out, nil
}

func (n *neteaseNativeClient) ResolvePlayURL(ctx context.Context, trackID, br string) (string, string, error) {
	if !n.CachedStatus().LoggedIn {
		return "", "", errors.New("网易云未登录")
	}
	type levelSpec struct {
		level   string
		encType string
	}
	allLevels := []levelSpec{
		{level: "jymaster", encType: "flac"},
		{level: "lossless", encType: "flac"},
		{level: "exhigh", encType: "mp3"},
		{level: "higher", encType: "mp3"},
		{level: "standard", encType: "mp3"},
	}
	startIdx := 2
	switch strings.TrimSpace(br) {
	case "999", "jymaster", "hires", "flac24bit":
		startIdx = 0
	case "740", "lossless", "flac":
		startIdx = 1
	case "320", "exhigh", "320k":
		startIdx = 2
	case "192", "higher":
		startIdx = 3
	case "128", "standard", "128k":
		startIdx = 4
	}
	var lastErr error
	for _, spec := range allLevels[startIdx:] {
		obj, err := n.eapiPost(ctx, "/api/song/enhance/player/url/v1", map[string]any{
			"ids":        "[" + trackID + "]",
			"level":      spec.level,
			"encodeType": spec.encType,
		})
		if err != nil {
			lastErr = err
			continue
		}
		rows, _ := obj["data"].([]any)
		if len(rows) == 0 {
			lastErr = errors.New("网易云未返回直链")
			continue
		}
		first, _ := rows[0].(map[string]any)
		u := anyToString(first["url"])
		durMs := anyToInt64(first["time"])
		sizeBytes := anyToInt64(first["size"])
		// 严格识别 30 秒 / 45 秒 VIP 试听残片：含 freeTrialInfo 或时长 <= 48s 且体积 < 950KB 一律拒绝
		if !strings.HasPrefix(u, "http") || first["freeTrialInfo"] != nil || (durMs > 0 && durMs <= 48_000 && sizeBytes > 0 && sizeBytes < 950_000) {
			lastErr = errors.New("网易云该曲目仅返回试听片段")
			continue
		}
		if strings.HasPrefix(u, "http://") && strings.Contains(u, "music.126.net") {
			u = "https://" + strings.TrimPrefix(u, "http://")
		}
		return u, spec.level, nil
	}
	if lastErr == nil {
		lastErr = errors.New("网易云曲目无完整直链权益")
	}
	return "", "", lastErr
}

func (n *neteaseNativeClient) GetLyrics(ctx context.Context, trackID string) (string, string, error) {
	obj, err := n.eapiPost(ctx, "/api/song/lyric", map[string]any{
		"id": trackID,
		"lv": -1,
		"tv": -1,
	})
	if err != nil {
		return "", "", err
	}
	lrcObj, _ := obj["lrc"].(map[string]any)
	tlrcObj, _ := obj["tlyric"].(map[string]any)
	return anyToString(lrcObj["lyric"]), anyToString(tlrcObj["lyric"]), nil
}

// FetchSongsDetail 批量按网易云歌曲 ID 查询真实元信息（歌名、歌手、专辑、封面、时长），
// 用于手机端自动补全飞牛播放历史中缺失标题与艺术家的 online:netease:* / online:lx:wy:* 曲目。
func (n *neteaseNativeClient) FetchSongsDetail(ctx context.Context, ids []string) ([]MusicOnlineTrack, error) {
	clean := make([]string, 0, len(ids))
	seen := map[string]bool{}
	for _, raw := range ids {
		id := strings.TrimSpace(raw)
		if id == "" || seen[id] {
			continue
		}
		if _, err := strconv.ParseInt(id, 10, 64); err != nil {
			continue
		}
		seen[id] = true
		clean = append(clean, id)
		if len(clean) >= 50 {
			break
		}
	}
	if len(clean) == 0 {
		return []MusicOnlineTrack{}, nil
	}
	cItems := make([]map[string]int64, 0, len(clean))
	for _, id := range clean {
		num, _ := strconv.ParseInt(id, 10, 64)
		cItems = append(cItems, map[string]int64{"id": num})
	}
	cRaw, _ := json.Marshal(cItems)
	obj, err := n.eapiPost(ctx, "/api/v3/song/detail", map[string]any{
		"c": string(cRaw),
	})
	if err != nil {
		return nil, err
	}
	rows, _ := obj["songs"].([]any)
	out := make([]MusicOnlineTrack, 0, len(rows))
	for _, r := range rows {
		if m, ok := r.(map[string]any); ok {
			if tr, ok2 := parseNeteaseSongMap(m); ok2 {
				out = append(out, tr)
			}
		}
	}
	return out, nil
}

func anyToInt64(v any) int64 {
	switch x := v.(type) {
	case float64:
		return int64(x)
	case int64:
		return x
	case int:
		return int64(x)
	case json.Number:
		i, _ := x.Int64()
		return i
	case string:
		i, _ := strconv.ParseInt(strings.TrimSpace(x), 10, 64)
		return i
	}
	return 0
}
