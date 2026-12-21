// webapp_account_mode.go —— 账号使用模式（单人直连共享 vs 多人浏览器独立）与多用户身份隔离核心。
//
// 模式说明：
//   - "single"（单人直连）：飞牛影视 token 同步保存至 NAS 服务端 config.json（webapp_fn_token），
//     局域网新设备免密复用；观影记录、社区、Bangumi、Trakt 走单人作用域（向后兼容老版本）。
//   - "multi"（多人使用）：飞牛影视 token 仅存放在各自浏览器本地 HttpOnly Cookie（anibox_fn_token），
//     绝不写入或回落服务端全局槽位；并基于当前请求 token 对应的飞牛用户身份（guid/username）
//     派生独立 UserScopeKey，实现观影记录/评分、社区账号、Bangumi、Trakt 全量按人隔离。
package bridge

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io"
	"log"
	"net/http"
	"strings"
	"sync"
	"time"

	"fntvplus/internal/gateway"
)

const (
	accountModeSettingKey = "account_mode"
	AccountModeSingle     = "single"
	AccountModeMulti      = "multi"

	fnIdentityCacheTTL = 30 * time.Minute
	fnIdentityCacheMax = 512
)

type fnIdentityEntry struct {
	guid      string
	username  string
	expiresAt time.Time
}

var (
	fnIdentityMu    sync.RWMutex
	fnIdentityCache = map[string]fnIdentityEntry{}
)

// NormalizeAccountMode 归一化账号使用模式；非法值返回空串。
func NormalizeAccountMode(raw string) string {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case AccountModeMulti, "browser", "local":
		return AccountModeMulti
	case AccountModeSingle, "shared", "server":
		return AccountModeSingle
	default:
		return ""
	}
}

// AccountMode 返回当前生效的账号使用模式（未配置时默认 single 以兼容存量老用户）。
func (b *Bridge) AccountMode() string {
	if b == nil || b.cfg == nil {
		return AccountModeSingle
	}
	if m := NormalizeAccountMode(getSetting(b.cfg, accountModeSettingKey)); m != "" {
		return m
	}
	return AccountModeSingle
}

// IsMultiAccountMode 判断当前是否处于「多人使用（浏览器独立会话 + 数据隔离）」模式。
func (b *Bridge) IsMultiAccountMode() bool {
	return b.AccountMode() == AccountModeMulti
}

func tokenHashKey(tok string) string {
	sum := sha256.Sum256([]byte(strings.TrimSpace(tok)))
	return hex.EncodeToString(sum[:16])
}

func resetFnIdentityCache() {
	fnIdentityMu.Lock()
	fnIdentityCache = map[string]fnIdentityEntry{}
	fnIdentityMu.Unlock()
}

// cacheTokenIdentity 记录 token -> 飞牛用户身份映射，供多人模式下派生隔离作用域。
func (b *Bridge) cacheTokenIdentity(tok, guid, username string) {
	tok = strings.TrimSpace(tok)
	guid = strings.TrimSpace(guid)
	username = strings.TrimSpace(username)
	if tok == "" || (guid == "" && username == "") {
		return
	}
	k := tokenHashKey(tok)
	now := time.Now()
	fnIdentityMu.Lock()
	if len(fnIdentityCache) >= fnIdentityCacheMax {
		for ek, ev := range fnIdentityCache {
			if now.After(ev.expiresAt) {
				delete(fnIdentityCache, ek)
			}
		}
		if len(fnIdentityCache) >= fnIdentityCacheMax {
			fnIdentityCache = map[string]fnIdentityEntry{}
		}
	}
	fnIdentityCache[k] = fnIdentityEntry{
		guid:      guid,
		username:  username,
		expiresAt: now.Add(fnIdentityCacheTTL),
	}
	fnIdentityMu.Unlock()
}

// extractFnUserIdentityFromMap 从飞牛 /v/api/v1/user/info 或 /v/api/v1/login 的 data 对象提取 guid 与 username。
func extractFnUserIdentityFromMap(dataObj map[string]any) (guid, username string) {
	if dataObj == nil {
		return "", ""
	}
	if s, ok := dataObj["guid"].(string); ok && strings.TrimSpace(s) != "" {
		guid = strings.TrimSpace(s)
	} else if s, ok := dataObj["uid"].(string); ok && strings.TrimSpace(s) != "" {
		guid = strings.TrimSpace(s)
	}
	if s, ok := dataObj["username"].(string); ok && strings.TrimSpace(s) != "" {
		username = strings.TrimSpace(s)
	} else if s, ok := dataObj["user"].(string); ok && strings.TrimSpace(s) != "" {
		username = strings.TrimSpace(s)
	}
	if sub, ok := dataObj["user"].(map[string]any); ok {
		if guid == "" {
			if s, ok := sub["guid"].(string); ok {
				guid = strings.TrimSpace(s)
			}
		}
		if username == "" {
			if s, ok := sub["username"].(string); ok {
				username = strings.TrimSpace(s)
			}
		}
	}
	return guid, username
}

// resolveTokenIdentity 解析当前 token 对应的飞牛用户身份（优先内存缓存，未命中时向飞牛 /v/api/v1/user/info 查询一次）。
func (b *Bridge) resolveTokenIdentity(r *http.Request, tok string) (guid, username string) {
	tok = strings.TrimSpace(tok)
	if tok == "" {
		return "", ""
	}
	k := tokenHashKey(tok)
	now := time.Now()
	fnIdentityMu.RLock()
	if e, ok := fnIdentityCache[k]; ok && now.Before(e.expiresAt) {
		fnIdentityMu.RUnlock()
		return e.guid, e.username
	}
	fnIdentityMu.RUnlock()

	if b == nil || strings.TrimSpace(b.effectiveUpstream()) == "" {
		return "", ""
	}
	call := buildFnOSCallWithToken(r, tok)
	v, err := b.callFnOSJSON(http.MethodGet, "/v/api/v1/user/info", nil, call)
	if err != nil {
		return "", ""
	}
	codeVal, hasCode := v["code"].(float64)
	dataObj, _ := v["data"].(map[string]any)
	if (!hasCode || codeVal == 0) && dataObj != nil {
		g, u := extractFnUserIdentityFromMap(dataObj)
		if g != "" || u != "" {
			b.cacheTokenIdentity(tok, g, u)
			return g, u
		}
	}
	return "", ""
}

// UserScopeKey 返回当前请求的用户数据隔离作用域与是否允许读取旧全局迁移数据。
//   - 统一网关模式：严格按 X-Trim-Userid 隔离；
//   - 多人使用模式：按当前浏览器飞牛 token 对应的用户 guid/username 隔离，绝不读取全局槽位；
//   - 单人直连模式：沿用 "tcp" 作用域并允许读取旧全局键。
func (b *Bridge) UserScopeKey(r *http.Request) (scope string, allowLegacy bool) {
	if r != nil {
		u := gateway.FromContext(r.Context())
		if u.ViaGateway {
			return u.ScopeKey(), u.IsAdmin
		}
	}
	if !b.IsMultiAccountMode() {
		return "tcp", true
	}
	if r == nil {
		return "anon", false
	}
	tok := extractAniboxCookieToken(r.Header.Get("Cookie"))
	if tok == "" {
		return "anon", false
	}
	guid, username := b.resolveTokenIdentity(r, tok)
	if guid != "" {
		return "fn:" + sanitizeWatchScope(guid), false
	}
	if username != "" {
		return "fnuser:" + sanitizeWatchScope(username), false
	}
	return "fntok:" + tokenHashKey(tok)[:12], false
}

// scopedSettingKey 在多人模式或统一网关模式下为个人配置键加上用户前缀隔离；单人模式沿用原键。
func (b *Bridge) scopedSettingKey(r *http.Request, baseKey string) string {
	scope, allowLegacy := b.UserScopeKey(r)
	if allowLegacy && scope == "tcp" {
		return baseKey
	}
	return "user_pref:" + sanitizeWatchScope(scope) + ":" + baseKey
}

func (b *Bridge) getUserSetting(r *http.Request, baseKey string) string {
	if b == nil || b.cfg == nil {
		return ""
	}
	return getSetting(b.cfg, b.scopedSettingKey(r, baseKey))
}

func (b *Bridge) setUserSetting(r *http.Request, baseKey, val string) error {
	if b == nil || b.cfg == nil {
		return nil
	}
	return b.cfg.SetSetting(b.scopedSettingKey(r, baseKey), val)
}

// handleWebappAccountMode GET/POST /app/anibox/api/bridge/webapp/account-mode
// 支持用户在设置页面随时切换「单人直连 (single)」与「多人使用 (multi)」。
func (b *Bridge) handleWebappAccountMode(w http.ResponseWriter, r *http.Request) {
	switch r.Method {
	case http.MethodGet:
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":   true,
			"mode": b.AccountMode(),
		})
		return
	case http.MethodPost:
		u := gateway.FromContext(r.Context())
		if u.ViaGateway && !u.IsAdmin {
			writeErr(w, http.StatusForbidden, "仅管理员可修改账号使用模式")
			return
		}
		var body struct {
			Mode string `json:"mode"`
		}
		raw, err := io.ReadAll(io.LimitReader(r.Body, 16<<10))
		if err != nil || json.Unmarshal(raw, &body) != nil {
			writeErr(w, http.StatusBadRequest, "bad body")
			return
		}
		nextMode := NormalizeAccountMode(body.Mode)
		if nextMode == "" {
			writeErr(w, http.StatusBadRequest, "mode 仅支持 single 或 multi")
			return
		}
		if b.cfg != nil {
			if err := b.cfg.SetSetting(accountModeSettingKey, nextMode); err != nil {
				writeErr(w, http.StatusInternalServerError, "保存账号模式失败："+err.Error())
				return
			}
		}

		// 模式切换时同步处理服务端共享 token，避免切换后串号或新设备不可用
		if nextMode == AccountModeMulti {
			if b.cfg != nil {
				_ = b.cfg.DeleteSetting(fnTokenSettingKey)
				_ = b.cfg.DeleteSettingsByPrefix(fnTokenSettingKey + ":")
			}
			// 保留当前操作者浏览器自带的 anibox_fn_token，不强制掉线
			log.Printf("[webapp-account-mode] 已切换为多人使用模式（浏览器独立会话 + 多用户数据隔离）")
		} else {
			// 切回单人直连模式：若当前浏览器已有有效 token，顺手同步落盘服务端供新设备免密复用
			if tok := extractCookieToken(r.Header.Get("Cookie")); tok != "" {
				b.saveFnTokenFor(w, r, tok)
			}
			log.Printf("[webapp-account-mode] 已切换为单人直连模式（NAS 服务端共享会话）")
		}

		writeJSON(w, http.StatusOK, map[string]any{
			"ok":   true,
			"mode": nextMode,
		})
		return
	default:
		writeErr(w, http.StatusMethodNotAllowed, "GET or POST only")
	}
}

// EnsureDefaultAccountMode 启动时若 config.json 尚未设置 account_mode，则采用向导传入的默认值落盘。
func EnsureDefaultAccountMode(cfg interface {
	GetSetting(string) (string, bool)
	SetSetting(string, any) error
}, defaultMode string) {
	if cfg == nil {
		return
	}
	if cur, ok := cfg.GetSetting(accountModeSettingKey); ok && NormalizeAccountMode(cur) != "" {
		return
	}
	if m := NormalizeAccountMode(defaultMode); m != "" {
		_ = cfg.SetSetting(accountModeSettingKey, m)
	}
}

// initContextNoop 保留 context 导入检查用。
var _ = context.Background
