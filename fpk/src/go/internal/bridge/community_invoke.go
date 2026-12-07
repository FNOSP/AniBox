// community_invoke.go —— [lc-2535] 社区 v2 命令族转发（网页端）。
//
// 桌面端的社区 v2 命令（community_v2_* / community_admin_*）原本走 Tauri invoke →
// Rust community_auth.rs / community_content.rs / community_admin.rs 三个模块：
// token 只在 Rust 侧持有（AES-GCM 落盘）并直连 inbox.690075.xyz（Cloudflare Worker）。
// 网页端没有 Rust 进程，由本文件在 Go 后端扮演同一角色：
//   · token 服务端持有：config 键 webapp_community_session（JSON 含 token，绝不回传浏览器）；
//   · 设备码：config 键 webapp_community_device，首次使用时生成随机 32hex 持久化
//     （一台 NAS 一个「设备」，与桌面 derive_device_id 的 32hex 形状对齐）；
//   · 每个命令的方法/路径/请求体与 Rust 侧逐条对齐（各 case 注释给出 Rust 文件）。
//
// 统一入口：POST /app/anibox/api/bridge/webapp/community/invoke   body {cmd, args}
// 协议依据：docs/community-v2-design.md §3–§4（服务端源码不入库，文档即协议）。
package bridge

import (
	"bytes"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"fntvplus/internal/gateway"
	"fntvplus/internal/mirror"
)

// ───────────────────────── 常量与 HTTP 核心 ─────────────────────────

var communityBase = "https://inbox.690075.xyz"

const (
	communityReadTimeout  = 20 * time.Second
	communityWriteTimeout = 25 * time.Second
)

var communityStoreMu sync.Mutex

// communityReqScope 提取当前请求的多用户隔离作用域及是否允许读取旧全局迁移槽位。
// 统一网关模式下按 X-Trim-Userid 严格分用户存储；仅 TCP 模式或网关管理员首次升级允许迁移旧全局键。
func communityReqScope(r *http.Request) (scope string, allowLegacy bool) {
	if r == nil {
		return "tcp", true
	}
	u := gateway.FromContext(r.Context())
	if !u.ViaGateway {
		return "tcp", true
	}
	return u.ScopeKey(), u.IsAdmin
}

// communitySession 服务端按用户隔离持久化的社区会话（含 token；绝不下发浏览器）。
type communitySession struct {
	AccountID  string `json:"accountId"`
	Email      string `json:"email"`
	Nick       string `json:"nick"`
	NickSuffix string `json:"nickSuffix"`
	Role       string `json:"role"`
	Badge      string `json:"badge"`
	AvatarKey  string `json:"avatarKey"`
	DeviceID   string `json:"deviceId"`
	Token      string `json:"token"`
}

func (b *Bridge) communityUserDir(scope string) string {
	if b == nil || b.cfg == nil {
		return ""
	}
	base := strings.TrimSpace(b.cfg.Dir())
	if base == "" {
		return ""
	}
	dir := filepath.Join(base, "community", sanitizeWatchScope(scope))
	_ = os.MkdirAll(dir, 0o700)
	return dir
}

func (b *Bridge) communitySessionGetFor(scope string, allowLegacy bool) *communitySession {
	communityStoreMu.Lock()
	defer communityStoreMu.Unlock()

	dir := b.communityUserDir(scope)
	if dir != "" {
		if raw, err := os.ReadFile(filepath.Join(dir, "session.json")); err == nil && len(raw) > 2 {
			var s communitySession
			if json.Unmarshal(raw, &s) == nil && s.Token != "" {
				return &s
			}
		}
	}
	// 仅 TCP 模式或管理员首次升级迁移读取旧全局键，普通网关用户绝不越权读他人会话
	if allowLegacy {
		raw := getSetting(b.cfg, "webapp_community_session")
		if raw != "" {
			var s communitySession
			if json.Unmarshal([]byte(raw), &s) == nil && s.Token != "" {
				if dir != "" {
					_ = os.WriteFile(filepath.Join(dir, "session.json"), []byte(raw), 0o600)
				}
				return &s
			}
		}
	}
	return nil
}

func (b *Bridge) communitySessionSaveFor(scope string, s *communitySession) {
	raw, err := json.Marshal(s)
	if err != nil {
		return
	}
	communityStoreMu.Lock()
	defer communityStoreMu.Unlock()
	if dir := b.communityUserDir(scope); dir != "" {
		tmp := filepath.Join(dir, "session.json.tmp")
		dst := filepath.Join(dir, "session.json")
		if os.WriteFile(tmp, raw, 0o600) == nil {
			_ = os.Rename(tmp, dst)
			return
		}
	}
	_ = b.cfg.SetSetting("webapp_community_session", string(raw))
}

func (b *Bridge) communitySessionClearFor(scope string, allowLegacy bool) {
	communityStoreMu.Lock()
	defer communityStoreMu.Unlock()
	if dir := b.communityUserDir(scope); dir != "" {
		_ = os.Remove(filepath.Join(dir, "session.json"))
	}
	if allowLegacy {
		_ = b.cfg.SetSetting("webapp_community_session", "")
	}
}

// publicSession 前端可见会话（community_auth.rs::public_session 同口径：绝无 token）。
func publicSession(s *communitySession) map[string]any {
	return map[string]any{
		"accountId":  s.AccountID,
		"email":      s.Email,
		"nick":       s.Nick,
		"nickSuffix": s.NickSuffix,
		"badge":      s.Badge,
		"role":       s.Role,
		"avatarKey":  s.AvatarKey,
		"deviceId":   s.DeviceID,
	}
}

// communityDeviceCodeFor 设备码：32hex，按统一网关用户分目录持久化。
func (b *Bridge) communityDeviceCodeFor(scope string, allowLegacy bool) string {
	communityStoreMu.Lock()
	defer communityStoreMu.Unlock()

	dir := b.communityUserDir(scope)
	if dir != "" {
		if raw, err := os.ReadFile(filepath.Join(dir, "device.txt")); err == nil {
			v := strings.TrimSpace(string(raw))
			if len(v) == 32 {
				return v
			}
		}
	}
	if allowLegacy {
		if v := strings.TrimSpace(getSetting(b.cfg, "webapp_community_device")); len(v) == 32 {
			if dir != "" {
				_ = os.WriteFile(filepath.Join(dir, "device.txt"), []byte(v), 0o600)
			}
			return v
		}
	}
	raw := make([]byte, 16)
	_, _ = rand.Read(raw)
	code := hex.EncodeToString(raw)
	if dir != "" {
		_ = os.WriteFile(filepath.Join(dir, "device.txt"), []byte(code), 0o600)
	} else {
		_ = b.cfg.SetSetting("webapp_community_device", code)
	}
	return code
}

// communityDevicePayloadFor 登录/验证时的 device 结构（community_auth.rs::device_payload）。
func (b *Bridge) communityDevicePayloadFor(scope string, allowLegacy bool) map[string]any {
	return map[string]any{
		"code":   b.communityDeviceCodeFor(scope, allowLegacy),
		"os":     "Web",
		"screen": "unknown",
		"scale":  100,
	}
}

var communityHTTPClient = &http.Client{Timeout: communityWriteTimeout}

// communityNetErr 网络错误 → 给人看的中文（community_auth.rs::net_err 同口径）。
func communityNetErr(err error) error {
	var ne *netErrorKind
	if errors.As(err, &ne) {
		if ne.timeout {
			return errors.New("社区服务响应超时，请稍后重试")
		}
		if ne.connect {
			return errors.New("无法连接社区服务，请检查网络")
		}
	}
	return fmt.Errorf("社区服务请求失败：%w", err)
}

type netErrorKind struct{ timeout, connect bool }

func (e *netErrorKind) Error() string { return "community http error" }

// communityRequestFor 一次 Worker 调用（按当前请求用户 scope 取 token）。
func (b *Bridge) communityRequestFor(scope string, allowLegacy bool, method, path string, body any, authed bool) (any, error) {
	var reader io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			return nil, fmt.Errorf("请求体序列化失败: %w", err)
		}
		reader = bytes.NewReader(raw)
	}
	req, err := http.NewRequest(method, communityBase+path, reader)
	if err != nil {
		return nil, communityNetErr(err)
	}
	if err := mirror.ApplyOwnPathAuth(req); err != nil {
		return nil, err
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if authed {
		s := b.communitySessionGetFor(scope, allowLegacy)
		if s == nil {
			return nil, errors.New("请先登录社区账号")
		}
		req.Header.Set("Authorization", "Bearer "+s.Token)
	}
	timeout := communityReadTimeout
	if body != nil || method == http.MethodPost || method == http.MethodPut || method == http.MethodPatch {
		timeout = communityWriteTimeout
	}
	client := &http.Client{Timeout: timeout}
	resp, err := client.Do(req)
	if err != nil {
		return nil, communityNetErr(classifyHTTPErr(err))
	}
	return communityParseV2(resp)
}

func (b *Bridge) communityRequestWithReq(r *http.Request, method, path string, body any, authed bool) (any, error) {
	scope, allowLegacy := communityReqScope(r)
	return b.communityRequestFor(scope, allowLegacy, method, path, body, authed)
}

func classifyHTTPErr(err error) error {
	msg := err.Error()
	l := strings.ToLower(msg)
	return &netErrorKind{
		timeout: strings.Contains(l, "timeout") || strings.Contains(l, "deadline exceeded") || strings.Contains(l, "context canceled"),
		connect: strings.Contains(l, "connection refused") || strings.Contains(l, "connect") || strings.Contains(l, "dial"),
	}
}

// communityParseV2 v2 统一响应：成功取 data；失败取 error.message
// （community_auth.rs::parse_v2 同口径，服务端 message 已是给人看的中文）。
func communityParseV2(resp *http.Response) (any, error) {
	defer func() { _ = resp.Body.Close() }()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 16*1024*1024))
	if err != nil {
		return nil, fmt.Errorf("读取响应失败：%w", err)
	}
	var v map[string]any
	if json.Unmarshal(raw, &v) != nil {
		return nil, fmt.Errorf("社区服务返回异常（HTTP %d）", resp.StatusCode)
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		if e, ok := v["error"].(map[string]any); ok {
			if m, ok := e["message"].(string); ok && m != "" {
				return nil, errors.New(m)
			}
		}
		return nil, fmt.Errorf("社区服务返回错误（HTTP %d）", resp.StatusCode)
	}
	return v["data"], nil
}

// communityRequestOptionalFor 公开只读接口：已登录附带 Bearer，未登录匿名只读（Rust community_auth.rs::maybe_authed 同口径）。
func (b *Bridge) communityRequestOptionalFor(scope string, allowLegacy bool, method, path string) (any, error) {
	req, err := http.NewRequest(method, communityBase+path, nil)
	if err != nil {
		return nil, communityNetErr(err)
	}
	if err := mirror.ApplyOwnPathAuth(req); err != nil {
		return nil, err
	}
	if s := b.communitySessionGetFor(scope, allowLegacy); s != nil {
		req.Header.Set("Authorization", "Bearer "+s.Token)
	}
	client := &http.Client{Timeout: communityReadTimeout}
	resp, err := client.Do(req)
	if err != nil {
		return nil, communityNetErr(classifyHTTPErr(err))
	}
	return communityParseV2(resp)
}

// communityAccountScopeFor 返回「网关用户 + 社区账号」隔离键，防止登录态切换后缓存 mine 串味。
func (b *Bridge) communityAccountScopeFor(scope string, allowLegacy bool) string {
	if s := b.communitySessionGetFor(scope, allowLegacy); s != nil && s.AccountID != "" {
		return scope + ":" + s.AccountID
	}
	return scope + ":anon"
}

// communityGetFor / communityGetOptionalFor / communityPostFor 隔离态薄壳。
func (b *Bridge) communityGetFor(scope string, allowLegacy bool, path string) (any, error) {
	return b.communityRequestFor(scope, allowLegacy, http.MethodGet, path, nil, true)
}

func (b *Bridge) communityGetOptionalFor(scope string, allowLegacy bool, path string) (any, error) {
	return b.communityRequestOptionalFor(scope, allowLegacy, http.MethodGet, path)
}

func (b *Bridge) communityPostFor(scope string, allowLegacy bool, path string, payload any) (any, error) {
	return b.communityRequestFor(scope, allowLegacy, http.MethodPost, path, payload, true)
}

func (b *Bridge) communityPatchFor(scope string, allowLegacy bool, path string, payload any) (any, error) {
	return b.communityRequestFor(scope, allowLegacy, http.MethodPatch, path, payload, true)
}

func (b *Bridge) communityPutFor(scope string, allowLegacy bool, path string, payload any) (any, error) {
	return b.communityRequestFor(scope, allowLegacy, http.MethodPut, path, payload, true)
}

// ───────────────────────── 会话存取辅助 ─────────────────────────

// communityStoreSessionFor 登录/验证成功 → 先存会话以供后续带 token 请求 → 再补全打码邮箱、徽章、头像与当前设备 id。
func (b *Bridge) communityStoreSessionFor(scope string, allowLegacy bool, data map[string]any) (any, error) {
	accountID, _ := data["accountId"].(string)
	if accountID == "" {
		return nil, errors.New("服务端未返回账号")
	}
	token, _ := data["token"].(string)
	if token == "" {
		return nil, errors.New("服务端未返回会话令牌")
	}
	s := &communitySession{
		AccountID:  accountID,
		Token:      token,
		Nick:       strOf(data["nick"]),
		NickSuffix: strOf(data["nickSuffix"]),
		Role:       strOr(data["role"], "user"),
		Badge:      strOr(data["badge"], strOr(data["role"], "user")),
		AvatarKey:  strOf(data["avatarKey"]),
	}
	// 先落盘再发鉴权请求，修复此前未保存前调 /v2/account/me 与 /v2/devices 必定报“未登录”的缺陷
	b.communitySessionSaveFor(scope, s)

	if me, err := b.communityRequestFor(scope, allowLegacy, http.MethodGet, "/v2/account/me", nil, true); err == nil {
		if m, ok := me.(map[string]any); ok {
			s.Email = strOf(m["email"])
			if badge, ok := m["badge"].(string); ok && badge != "" {
				s.Badge = badge
			}
			if role, ok := m["role"].(string); ok && role != "" {
				s.Role = role
			}
			if ak, ok := m["avatarKey"].(string); ok && ak != "" {
				s.AvatarKey = ak
			}
			if s.Nick == "" {
				s.Nick = strOf(m["nick"])
			}
		}
	}
	if devs, err := b.communityRequestFor(scope, allowLegacy, http.MethodGet, "/v2/devices", nil, true); err == nil {
		if arr, ok := devs.([]any); ok {
			for _, d := range arr {
				if dm, ok := d.(map[string]any); ok {
					if cur, _ := dm["current"].(bool); cur {
						s.DeviceID = strOf(dm["id"])
					}
				}
			}
		}
	}
	b.communitySessionSaveFor(scope, s)
	return publicSession(s), nil
}

// updateSessionAvatarFor 更新当前用户会话头像 key 并返回前端可见会话。
func (b *Bridge) updateSessionAvatarFor(scope string, allowLegacy bool, avatarKey string) (any, error) {
	s := b.communitySessionGetFor(scope, allowLegacy)
	if s == nil {
		return nil, errors.New("未登录")
	}
	s.AvatarKey = avatarKey
	b.communitySessionSaveFor(scope, s)
	return publicSession(s), nil
}

func strOf(v any) string {
	s, _ := v.(string)
	return s
}

func strOr(v any, def string) string {
	if s, ok := v.(string); ok && s != "" {
		return s
	}
	return def
}

// ───────────────────────── 内存缓存（plan / react，45s） ─────────────────────────

type communityCacheEntry struct {
	v  any
	at time.Time
}

var communityJSONCache sync.Map // string → communityCacheEntry

func communityCacheGet(key string, ttl time.Duration) any {
	e, ok := communityJSONCache.Load(key)
	if !ok {
		return nil
	}
	ent := e.(communityCacheEntry)
	if time.Since(ent.at) > ttl {
		return nil
	}
	return ent.v
}

func communityCachePut(key string, v any) {
	communityJSONCache.Store(key, communityCacheEntry{v: v, at: time.Now()})
}

// ───────────────────────── 命令分发入口 ─────────────────────────

// communityInvokeBody 统一入口请求体。
type communityInvokeBody struct {
	Cmd  string          `json:"cmd"`
	Args json.RawMessage `json:"args"`
}

// MountCommunity 注册社区 v2 三条路由（在 MountWebapp 里调用）。
func (b *Bridge) MountCommunity(mux *http.ServeMux) {
	mux.HandleFunc("/app/anibox/api/bridge/webapp/community/invoke", b.communityInvoke)
	mux.HandleFunc("/app/anibox/api/bridge/webapp/community/image", b.communityImageUpload)
	mux.HandleFunc("/app/anibox/api/bridge/webapp/community/image-data", b.communityImageData)
}

func (b *Bridge) communityInvoke(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var body communityInvokeBody
	if err := json.NewDecoder(io.LimitReader(r.Body, 8*1024*1024)).Decode(&body); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json: "+err.Error())
		return
	}
	var args webappArgs
	if len(body.Args) > 0 && string(body.Args) != "null" {
		if err := json.Unmarshal(body.Args, &args); err != nil {
			writeErr(w, http.StatusBadRequest, "bad args: "+err.Error())
			return
		}
	}
	scope, allowLegacy := communityReqScope(r)
	data, err := b.communityDispatch(scope, allowLegacy, body.Cmd, args)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, data)
}

// communityDispatch 命令 → 方法/路径/请求体（按统一网关用户 scope 隔离会话与设备码）。
func (b *Bridge) communityDispatch(scope string, allowLegacy bool, cmd string, a webappArgs) (any, error) {
	switch cmd {
	/* ── 认证（community_auth.rs）── */
	case "community_v2_register": // :285 POST /v2/auth/register
		return b.communityRequestFor(scope, allowLegacy, http.MethodPost, "/v2/auth/register", map[string]any{
			"email":    strings.TrimSpace(a.str("email")),
			"password": a.str("password"),
			"nick":     strings.TrimSpace(a.str("nick")),
		}, false)
	case "community_v2_resend": // :296
		return b.communityRequestFor(scope, allowLegacy, http.MethodPost, "/v2/auth/resend", map[string]any{
			"pendingId": strings.TrimSpace(a.str("pendingId")),
		}, false)
	case "community_v2_verify": // :302 成功即建号并签发本设备会话
		data, err := b.communityRequestFor(scope, allowLegacy, http.MethodPost, "/v2/auth/verify", map[string]any{
			"pendingId": strings.TrimSpace(a.str("pendingId")),
			"code":      strings.TrimSpace(a.str("code")),
			"device":    b.communityDevicePayloadFor(scope, allowLegacy),
		}, false)
		if err != nil {
			return nil, err
		}
		m, ok := data.(map[string]any)
		if !ok {
			return nil, errors.New("社区服务返回异常")
		}
		return b.communityStoreSessionFor(scope, allowLegacy, m)
	case "community_v2_login": // :314 同 device_code 复用设备行并刷新 token
		data, err := b.communityRequestFor(scope, allowLegacy, http.MethodPost, "/v2/auth/login", map[string]any{
			"email":    strings.ToLower(strings.TrimSpace(a.str("email"))),
			"password": a.str("password"),
			"device":   b.communityDevicePayloadFor(scope, allowLegacy),
		}, false)
		if err != nil {
			return nil, err
		}
		m, ok := data.(map[string]any)
		if !ok {
			return nil, errors.New("社区服务返回异常")
		}
		return b.communityStoreSessionFor(scope, allowLegacy, m)
	case "community_v2_logout": // :327 服务端撤销 best effort，本地必清
		_, remoteErr := b.communityRequestFor(scope, allowLegacy, http.MethodPost, "/v2/auth/logout", map[string]any{}, true)
		b.communitySessionClearFor(scope, allowLegacy)
		return map[string]any{"ok": true, "remoteRevoked": remoteErr == nil}, nil
	case "community_v2_session": // :338 未登录返回 null
		if s := b.communitySessionGetFor(scope, allowLegacy); s != nil {
			return publicSession(s), nil
		}
		return nil, nil
	case "community_v2_set_nick": // :344 1–7 字 + 更新会话
		nick := strings.TrimSpace(a.str("nick"))
		if n := len([]rune(nick)); n == 0 || n > 7 {
			return nil, errors.New("昵称需 1–7 个字")
		}
		data, err := b.communityPatchFor(scope, allowLegacy, "/v2/account", map[string]any{"nick": nick})
		if err != nil {
			return nil, err
		}
		s := b.communitySessionGetFor(scope, allowLegacy)
		if s == nil {
			return nil, errors.New("未登录")
		}
		if m, ok := data.(map[string]any); ok {
			if n, ok := m["nick"].(string); ok && n != "" {
				s.Nick = n
			}
		}
		b.communitySessionSaveFor(scope, s)
		return publicSession(s), nil
	case "community_v2_set_preset_avatar": // :361 内置头像（空串恢复默认）
		preset := strings.TrimSpace(a.str("preset"))
		if preset != "" && (len(preset) > 64 || !isPresetKey(preset)) {
			return nil, errors.New("内置头像标识不合法")
		}
		data, err := b.communityPutFor(scope, allowLegacy, "/v2/account/avatar/preset", map[string]any{"preset": preset})
		if err != nil {
			return nil, err
		}
		key := ""
		if m, ok := data.(map[string]any); ok {
			key = strOf(m["avatarKey"])
		}
		return b.updateSessionAvatarFor(scope, allowLegacy, key)
	case "community_v2_clear_avatar": // :381
		if _, err := b.communityRequestFor(scope, allowLegacy, http.MethodDelete, "/v2/account/avatar", nil, true); err != nil {
			return nil, err
		}
		return b.updateSessionAvatarFor(scope, allowLegacy, "")
	case "community_v2_devices": // :388
		return b.communityGetFor(scope, allowLegacy, "/v2/devices")
	case "community_v2_revoke_device": // :394
		id := strings.TrimSpace(a.str("id"))
		if id == "" || !isProfileID(id) {
			return nil, errors.New("缺少或无效设备 id")
		}
		return b.communityRequestFor(scope, allowLegacy, http.MethodDelete, "/v2/devices/"+id, nil, true)
	case "community_v2_revoke_others": // :404
		return b.communityPostFor(scope, allowLegacy, "/v2/devices/revoke-others", map[string]any{})
	case "community_v2_change_password": // :410
		revoke := true
		if raw, ok := a["revokeOthers"]; ok && len(raw) > 0 {
			_ = json.Unmarshal(raw, &revoke)
		}
		return b.communityPostFor(scope, allowLegacy, "/v2/account/password", map[string]any{
			"currentPassword": a.str("currentPassword"),
			"newPassword":     a.str("newPassword"),
			"revokeOthers":    revoke,
		})
	case "community_v2_delete_account": // :431 成功后清本地会话
		res, err := b.communityPostFor(scope, allowLegacy, "/v2/account/delete", map[string]any{"password": a.str("password")})
		if err != nil {
			return nil, err
		}
		b.communitySessionClearFor(scope, allowLegacy)
		return res, nil
	case "community_v2_reset_request": // :445
		return b.communityRequestFor(scope, allowLegacy, http.MethodPost, "/v2/auth/reset-request", map[string]any{
			"email": strings.ToLower(strings.TrimSpace(a.str("email"))),
		}, false)
	case "community_v2_reset_confirm": // :456
		return b.communityRequestFor(scope, allowLegacy, http.MethodPost, "/v2/auth/reset-confirm", map[string]any{
			"email":       strings.ToLower(strings.TrimSpace(a.str("email"))),
			"code":        strings.TrimSpace(a.str("code")),
			"newPassword": a.str("newPassword"),
		}, false)
	case "community_v2_user_profile": // :475 未登录也可查看公开资料
		id := strings.TrimSpace(a.str("accountId"))
		if id == "" || len(id) > 64 || !isProfileID(id) {
			return nil, errors.New("无效的账号 ID")
		}
		return b.communityGetOptionalFor(scope, allowLegacy, "/v2/accounts/"+id+"/profile")

	/* ── 举报与管理（community_admin.rs）── */
	case "community_v2_report": // :44
		reason := strings.TrimSpace(a.str("reason"))
		if !communityReportReasons[reason] {
			return nil, errors.New("举报原因不合法")
		}
		refID := strings.TrimSpace(a.str("refId"))
		if refID == "" || len(refID) > 64 {
			return nil, errors.New("目标 id 不合法")
		}
		return b.communityPostFor(scope, allowLegacy, "/v2/reports", map[string]any{
			"kind":   strings.TrimSpace(a.str("kind")),
			"refId":  refID,
			"reason": reason,
			"detail": strings.TrimSpace(a.str("detail")),
		})
	case "community_admin_reports": // :71
		cursor := intMax0(a.integer("cursor", 0))
		return b.communityGetFor(scope, allowLegacy, fmt.Sprintf("/v2/admin/reports?status=%s&cursor=%d&limit=20", queryEscape(strings.TrimSpace(a.str("status"))), cursor))
	case "community_admin_report_handle": // :82
		action := strings.TrimSpace(a.str("action"))
		if action != "resolve" && action != "reject" {
			return nil, errors.New("action 需 resolve|reject")
		}
		return b.communityPostFor(scope, allowLegacy, "/v2/admin/reports/"+queryEscape(strings.TrimSpace(a.str("id")))+"/handle", map[string]any{
			"action": action,
			"note":   strings.TrimSpace(a.str("note")),
		})
	case "community_admin_retract_post": // :98
		return b.communityPostFor(scope, allowLegacy, "/v2/admin/posts/"+queryEscape(strings.TrimSpace(a.str("id")))+"/retract", planReasonBody(a))
	case "community_admin_unretract_post": // :114
		return b.communityPostFor(scope, allowLegacy, "/v2/admin/posts/"+queryEscape(strings.TrimSpace(a.str("id")))+"/unretract", map[string]any{})
	case "community_admin_delete_post": // :119
		return b.communityPostFor(scope, allowLegacy, "/v2/admin/posts/"+queryEscape(strings.TrimSpace(a.str("id")))+"/delete", planReasonBody(a))
	case "community_admin_retract_comment": // :134
		return b.communityPostFor(scope, allowLegacy, "/v2/admin/comments/"+queryEscape(strings.TrimSpace(a.str("id")))+"/retract", planReasonBody(a))
	case "community_admin_delete_comment": // :149
		return b.communityPostFor(scope, allowLegacy, "/v2/admin/comments/"+queryEscape(strings.TrimSpace(a.str("id")))+"/delete", planReasonBody(a))
	case "community_admin_delete_image": // :164
		return b.communityPostFor(scope, allowLegacy, "/v2/admin/images/"+queryEscape(strings.TrimSpace(a.str("id")))+"/delete", planReasonBody(a))
	case "community_admin_ban_account": // :179
		return b.communityPostFor(scope, allowLegacy, "/v2/admin/accounts/"+queryEscape(strings.TrimSpace(a.str("id")))+"/ban", planReasonBody(a))
	case "community_admin_unban_account": // :194
		return b.communityPostFor(scope, allowLegacy, "/v2/admin/accounts/"+queryEscape(strings.TrimSpace(a.str("id")))+"/unban", map[string]any{})
	case "community_admin_mute_account": // :200
		return b.communityPostFor(scope, allowLegacy, "/v2/admin/accounts/"+queryEscape(strings.TrimSpace(a.str("id")))+"/mute", map[string]any{
			"minutes": a.integer("minutes", 0),
			"reason":  strings.TrimSpace(a.str("reason")),
		})
	case "community_admin_ban_device": // :216
		return b.communityPostFor(scope, allowLegacy, "/v2/admin/devices/ban-code", map[string]any{
			"deviceCode": strings.TrimSpace(a.str("deviceCode")),
			"reason":     strings.TrimSpace(a.str("reason")),
		})
	case "community_admin_audit": // :234
		cursor := intMax0(a.integer("cursor", 0))
		qs := fmt.Sprintf("cursor=%d&limit=20", cursor)
		if v := strings.TrimSpace(a.str("actorId")); v != "" {
			qs += "&actorId=" + queryEscape(v)
		}
		if v := strings.TrimSpace(a.str("deviceCode")); v != "" {
			qs += "&deviceCode=" + queryEscape(v)
		}
		if v := strings.TrimSpace(a.str("action")); v != "" {
			qs += "&action=" + queryEscape(v)
		}
		return b.communityGetFor(scope, allowLegacy, "/v2/admin/audit?"+qs)
	case "community_admin_stats": // :257
		return b.communityGetFor(scope, allowLegacy, "/v2/admin/stats")
	case "community_admin_set_plan": // community_admin.rs:263 实时计划状态指令
		return b.communityAdminSetPlan(scope, allowLegacy, a)
	}

	return b.communityDispatchContent(scope, allowLegacy, cmd, a)
}

func planReasonBody(a webappArgs) map[string]any {
	return map[string]any{"reason": strings.TrimSpace(a.str("reason"))}
}

func (b *Bridge) communityAdminSetPlan(scope string, allowLegacy bool, a webappArgs) (any, error) {
	pid := strings.TrimSpace(a.str("postId"))
	if pid == "" {
		return nil, errors.New("缺少 postId")
	}
	st := strings.TrimSpace(a.str("status"))
	if !communityPlanStatuses[st] {
		return nil, errors.New("计划状态不合法")
	}
	me, err := b.communityGetFor(scope, allowLegacy, "/v2/account/me")
	if err != nil {
		return nil, err
	}
	if m, ok := me.(map[string]any); ok {
		if role, _ := m["role"].(string); role != "admin" {
			return nil, errors.New("需要管理员权限")
		}
	} else {
		return nil, errors.New("需要管理员权限")
	}
	note := []rune(strings.TrimSpace(a.str("note")))
	if len(note) > 240 {
		note = note[:240]
	}
	planObj := map[string]any{
		"status":    st,
		"pinned":    a.boolean("pinned", false),
		"note":      string(note),
		"updatedAt": time.Now().UnixMilli(),
	}
	marker := PLAN_MARKER_PREFIX + mustJSONCommunity(planObj) + PLAN_MARKER_SUFFIX
	ch := postPlanChannelID(pid)
	payload := map[string]any{
		"mediaType":       "tv",
		"tmdbId":          ch,
		"title":           fmt.Sprintf("plan:%s", pid),
		"body":            marker,
		"clientRequestId": communityUUIDv4(),
	}
	if _, err := b.communityPostFor(scope, allowLegacy, "/v2/comments", payload); err != nil {
		return nil, err
	}
	communityCachePut("json:cm:plan:v1:"+pid, planObj)
	return planObj, nil
}

// ───────────────────────── 小工具 ─────────────────────────

var communityReportReasons = map[string]bool{
	"spam": true, "abuse": true, "porn": true, "illegal": true, "other": true,
}

var communityPlanStatuses = map[string]bool{
	"open": true, "planned": true, "in_progress": true, "completed": true, "declined": true,
}

func isPresetKey(s string) bool {
	for i := 0; i < len(s); i++ {
		c := s[i]
		if !(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_') {
			return false
		}
	}
	return true
}

func isProfileID(s string) bool {
	for i := 0; i < len(s); i++ {
		c := s[i]
		if !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_' || c == '-') {
			return false
		}
	}
	return true
}

func intMax0(v int) int {
	if v < 0 {
		return 0
	}
	return v
}

// strArray / intArray webappArgs 的数组读取（缺键/形状不符返回空切片，不报错）。
func (a webappArgs) strArray(key string) []string {
	raw, ok := a[key]
	if !ok || len(raw) == 0 {
		return []string{}
	}
	var out []string
	if json.Unmarshal(raw, &out) != nil {
		return []string{}
	}
	return out
}

func (a webappArgs) intArray(key string) []int64 {
	raw, ok := a[key]
	if !ok || len(raw) == 0 {
		return []int64{}
	}
	var out []int64
	if json.Unmarshal(raw, &out) != nil {
		return []int64{}
	}
	return out
}

func mustJSONCommunity(v any) string {
	raw, err := json.Marshal(v)
	if err != nil {
		return "{}"
	}
	return string(raw)
}

// communityUUIDv4 UUID v4（幂等键；Worker 按它去重）。与桌面 rand::random 版同形状。
func communityUUIDv4() string {
	var b [16]byte
	_, _ = rand.Read(b[:])
	b[6] = (b[6] & 0x0f) | 0x40
	b[8] = (b[8] & 0x3f) | 0x80
	h := hex.EncodeToString(b[:])
	return h[0:8] + "-" + h[8:12] + "-" + h[12:16] + "-" + h[16:20] + "-" + h[20:32]
}
