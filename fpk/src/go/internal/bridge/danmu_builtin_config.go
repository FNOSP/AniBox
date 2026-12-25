// Package bridge —— danmu_builtin_config.go：内置 huangxd-/danmu_api 的 .env 持久化与配置管理接口。
//
// 职责：
//   1. 将用户的弹幕引擎配置持久化至 $TRIM_PKGVAR/danmu_api.env，升级覆盖 FPK 不丢失。
//   2. 首次初始化时自动写入开箱即用默认值（开启主流平台源、关闭本机反代限流、自动生成 ADMIN_TOKEN）。
//   3. 提供全量 .env 原子读写接口（/env）与兼容配置接口（/config），双盘写入并同步工作目录
//      config/.env 触发 chokidar 热更新；也提供工作目录回写持久化文件的同步方法。
package bridge

import (
	"bytes"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	builtinDanmuEnvFile        = "danmu_api.env"
	builtinDanmuDefaultSources = "douban,360,tencent,youku,iqiyi,imgo,bilibili,migu"
)

var (
	reBuiltinEnvKey  = regexp.MustCompile(`^[A-Za-z_][A-Za-z0-9_]*$`)
	builtinEnvFileMu sync.Mutex

	// 非管理员只读场景需要打码的敏感键集合（与 danmu_api envs.js encrypt 列表对齐）。
	builtinDanmuSensitiveEnvKeys = map[string]bool{
		"TOKEN":                    true,
		"ADMIN_TOKEN":              true,
		"OTHER_SERVER":             true,
		"CUSTOM_SOURCE_API_URL":    true,
		"VOD_SERVERS":              true,
		"BILIBILI_COOKIE":          true,
		"DOUBAN_COOKIE":            true,
		"DANDANPLAY_ACCOUNT":       true,
		"DANDANPLAY_PASSWORD":      true,
		"TITLE_MAPPING_TABLE_URL":  true,
		"AUTO_MATCH_MAPPING_TABLE_URL": true,
		"AI_API_KEY":               true,
		"DANMU_WATERMARK_SECRET":   true,
		"DANMU_PUSH_URL":           true,
		"UPSTASH_REDIS_REST_URL":   true,
		"UPSTASH_REDIS_REST_TOKEN": true,
		"LOCAL_REDIS_URL":          true,
		"PROXY_URL":                true,
		"HTTP_PROXY":               true,
		"HTTPS_PROXY":              true,
		"ANIBOX_PROXY_SERVER":      true,
		"TMDB_API_KEY":             true,
		"DEPLOY_PLATFROM_ACCOUNT":  true,
		"DEPLOY_PLATFROM_PROJECT":  true,
		"DEPLOY_PLATFROM_TOKEN":    true,
		"IP_BLACKLIST":             true,
	}
)

// BuiltinDanmuConfig 供兼容配置接口读写的常用配置项（不再向前端暴露明文 ADMIN_TOKEN）。
type BuiltinDanmuConfig struct {
	Sources              []string `json:"sources"`
	MergeSourcePairs     string   `json:"mergeSourcePairs"`
	Token                string   `json:"token"`
	AdminTokenSet        bool     `json:"adminTokenSet"`
	RateLimit            int      `json:"rateLimit"`
	OtherServer          string   `json:"otherServer"`
	AnimeTitleSimplified bool     `json:"animeTitleSimplified"`
	BilibiliCookieSet    bool     `json:"bilibiliCookieSet"`
	DoubanCookieSet      bool     `json:"doubanCookieSet"`
}

// BuiltinDanmuConfigSaveInput 前端保存载荷（Cookie 留空表示保持原值不变）。
type BuiltinDanmuConfigSaveInput struct {
	Sources              *[]string `json:"sources"`
	MergeSourcePairs     *string   `json:"mergeSourcePairs"`
	Token                *string   `json:"token"`
	RateLimit            *int      `json:"rateLimit"`
	OtherServer          *string   `json:"otherServer"`
	AnimeTitleSimplified *bool     `json:"animeTitleSimplified"`
	BilibiliCookie       *string   `json:"bilibiliCookie"`
	DoubanCookie         *string   `json:"doubanCookie"`
}

func randomHexToken(nBytes int) string {
	b := make([]byte, nBytes)
	if _, err := rand.Read(b); err != nil {
		return "aniboxadmin2026"
	}
	return hex.EncodeToString(b)
}

func (b *Bridge) builtinDanmuPersistentEnvPath() string {
	if strings.TrimSpace(b.varDir) == "" {
		return ""
	}
	return filepath.Join(b.varDir, builtinDanmuEnvFile)
}

func (b *Bridge) builtinDanmuWorkEnvPath() string {
	entry := b.resolveBuiltinDanmuEntry()
	if entry == "" {
		return ""
	}
	workDir := filepath.Dir(filepath.Dir(entry))
	return filepath.Join(workDir, "config", ".env")
}

// formatEnvValue 将值格式化为与 danmu_api NodeHandler / Envs.parseRawEnvText 完全互通的 .env 右值。
func formatEnvValue(key, val string) string {
	if strings.ContainsAny(val, "\r\n") {
		normalized := strings.ReplaceAll(strings.ReplaceAll(val, "\r\n", "\n"), "\r", "\n")
		b, err := json.Marshal(normalized)
		if err == nil {
			return string(b)
		}
	}
	if key == "BLOCKED_WORDS" && val != "" && !(strings.HasPrefix(val, "\"") && strings.HasSuffix(val, "\"")) {
		return "\"" + val + "\""
	}
	return val
}

// parseEnvMap 解析 .env 文本为键值表（忽略注释和空行，兼容 JSON 编码的多行值）。
func parseEnvMap(raw string) map[string]string {
	out := make(map[string]string)
	for _, line := range strings.Split(strings.ReplaceAll(raw, "\r\n", "\n"), "\n") {
		trimmed := strings.TrimSpace(line)
		if trimmed == "" || strings.HasPrefix(trimmed, "#") {
			continue
		}
		idx := strings.IndexByte(trimmed, '=')
		if idx <= 0 {
			continue
		}
		k := strings.TrimSpace(trimmed[:idx])
		v := strings.TrimSpace(trimmed[idx+1:])
		if len(v) >= 2 && v[0] == '"' && v[len(v)-1] == '"' {
			var unescaped string
			if err := json.Unmarshal([]byte(v), &unescaped); err == nil && strings.Contains(unescaped, "\n") {
				v = unescaped
			} else {
				v = v[1 : len(v)-1]
			}
		} else if len(v) >= 2 && v[0] == '\'' && v[len(v)-1] == '\'' {
			v = v[1 : len(v)-1]
		}
		out[k] = v
	}
	return out
}

// applyEnvMutations 在保留原有注释与未改动键的前提下批量更新与删除指定键值对。
func applyEnvMutations(raw string, updates map[string]string, deletes map[string]bool) string {
	lines := strings.Split(strings.ReplaceAll(raw, "\r\n", "\n"), "\n")
	seen := make(map[string]bool, len(updates))
	out := make([]string, 0, len(lines)+len(updates))

	for _, line := range lines {
		trimmed := strings.TrimSpace(line)
		check := trimmed
		commented := false
		if strings.HasPrefix(check, "#") {
			commented = true
			check = strings.TrimSpace(strings.TrimPrefix(check, "#"))
		}
		if idx := strings.IndexByte(check, '='); idx > 0 {
			k := strings.TrimSpace(check[:idx])
			if !commented && deletes[k] {
				continue
			}
			if val, ok := updates[k]; ok {
				if !seen[k] {
					out = append(out, k+"="+formatEnvValue(k, val))
					seen[k] = true
				}
				continue
			}
		}
		out = append(out, line)
	}

	if len(updates) > 0 {
		extraKeys := make([]string, 0, len(updates))
		for k := range updates {
			if !seen[k] {
				extraKeys = append(extraKeys, k)
			}
		}
		sort.Strings(extraKeys)
		for _, k := range extraKeys {
			out = append(out, k+"="+formatEnvValue(k, updates[k]))
		}
	}
	return strings.Join(out, "\n")
}

// applyEnvUpdates 在保留原有注释与未改动键的前提下更新指定键值对。
func applyEnvUpdates(raw string, updates map[string]string) string {
	return applyEnvMutations(raw, updates, nil)
}

func (b *Bridge) writeBuiltinDanmuEnvRawLocked(raw string) error {
	if persistPath := b.builtinDanmuPersistentEnvPath(); persistPath != "" {
		_ = os.MkdirAll(filepath.Dir(persistPath), 0o755)
		if err := os.WriteFile(persistPath, []byte(raw), 0o600); err != nil {
			return err
		}
	}
	if workEnvPath := b.builtinDanmuWorkEnvPath(); workEnvPath != "" {
		_ = os.MkdirAll(filepath.Dir(workEnvPath), 0o755)
		_ = os.WriteFile(workEnvPath, []byte(raw), 0o600)
	}
	return nil
}

// syncBuiltinDanmuWorkEnvToPersist 在上游 NodeHandler 写入 workDir/config/.env 后同步落盘至 $TRIM_PKGVAR/danmu_api.env。
func (b *Bridge) syncBuiltinDanmuWorkEnvToPersist() error {
	builtinEnvFileMu.Lock()
	defer builtinEnvFileMu.Unlock()
	workEnvPath := b.builtinDanmuWorkEnvPath()
	persistPath := b.builtinDanmuPersistentEnvPath()
	if workEnvPath == "" || persistPath == "" {
		return nil
	}
	data, err := os.ReadFile(workEnvPath)
	if err != nil || len(data) == 0 {
		return err
	}
	_ = os.MkdirAll(filepath.Dir(persistPath), 0o755)
	return os.WriteFile(persistPath, data, 0o600)
}

// notifyBuiltinDanmuEnvMutations 在引擎运行时主动通过本机回环调用 /api/env/set|del，
// 触发 NodeHandler 即时更新内存 globals.reInit() 与 Bangumi/远程映射生命周期，
// 彻底摆脱 NAS 文件系统 chokidar inotify 延迟或漏触发导致「改了配置没生效」的问题。
func (b *Bridge) notifyBuiltinDanmuEnvMutations(updates map[string]string, deletes map[string]bool) {
	if len(updates) == 0 && len(deletes) == 0 {
		return
	}
	rawBase := b.builtinDanmuRawLoopbackBase()
	if rawBase == "" {
		return
	}
	adminTok := strings.TrimSpace(b.readBuiltinDanmuAdminToken())
	if adminTok == "" {
		return
	}

	client := &http.Client{
		Timeout:   2500 * time.Millisecond,
		Transport: builtinDanmuLoopbackTransport,
	}
	basePrefix := rawBase + "/" + url.PathEscape(adminTok)

	postOne := func(endpoint string, payload any) bool {
		body, err := json.Marshal(payload)
		if err != nil {
			return false
		}
		req, err := http.NewRequest(http.MethodPost, basePrefix+endpoint, bytes.NewReader(body))
		if err != nil {
			return false
		}
		req.Header.Set("Content-Type", "application/json")
		resp, err := client.Do(req)
		if err != nil {
			return false
		}
		_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 8192))
		_ = resp.Body.Close()
		return resp.StatusCode >= 200 && resp.StatusCode < 300
	}

	syncedAny := false
	updateKeys := make([]string, 0, len(updates))
	for k := range updates {
		updateKeys = append(updateKeys, k)
	}
	sort.Strings(updateKeys)
	for _, k := range updateKeys {
		if postOne("/api/env/set", map[string]string{"key": k, "value": updates[k]}) {
			syncedAny = true
		}
	}

	deleteKeys := make([]string, 0, len(deletes))
	for k := range deletes {
		deleteKeys = append(deleteKeys, k)
	}
	sort.Strings(deleteKeys)
	for _, k := range deleteKeys {
		if postOne("/api/env/del", map[string]string{"key": k}) {
			syncedAny = true
		}
	}

	if syncedAny {
		_ = b.syncBuiltinDanmuWorkEnvToPersist()
	}
}

// ensureBuiltinDanmuEnv 确保 $TRIM_PKGVAR/danmu_api.env 存在并带有开箱即用默认值，
// 并同步写入 workDir/config/.env。
func (b *Bridge) ensureBuiltinDanmuEnv() (string, error) {
	builtinEnvFileMu.Lock()
	defer builtinEnvFileMu.Unlock()
	return b.ensureBuiltinDanmuEnvLocked()
}

func (b *Bridge) ensureBuiltinDanmuEnvLocked() (string, error) {
	persistPath := b.builtinDanmuPersistentEnvPath()
	workEnvPath := b.builtinDanmuWorkEnvPath()

	var raw string
	if persistPath != "" {
		if data, err := os.ReadFile(persistPath); err == nil && len(data) > 0 {
			raw = string(data)
		}
	}
	if raw == "" && workEnvPath != "" {
		if data, err := os.ReadFile(workEnvPath); err == nil && len(data) > 0 {
			raw = string(data)
		}
	}
	if raw == "" && workEnvPath != "" {
		examplePath := filepath.Join(filepath.Dir(workEnvPath), ".env.example")
		if data, err := os.ReadFile(examplePath); err == nil && len(data) > 0 {
			raw = string(data)
		}
	}

	kv := parseEnvMap(raw)
	defaults := make(map[string]string)
	// 首次初始化写入开箱即用默认值
	if raw == "" || kv["ADMIN_TOKEN"] == "" {
		defaults["ADMIN_TOKEN"] = randomHexToken(12)
	}
	if kv["TOKEN"] == "" {
		defaults["TOKEN"] = "87654321"
	}
	if _, hasRate := kv["RATE_LIMIT_MAX_REQUESTS"]; !hasRate || (persistPath != "" && !fileExists(persistPath)) {
		defaults["RATE_LIMIT_MAX_REQUESTS"] = "0"
	}
	if _, hasTimeout := kv["VOD_REQUEST_TIMEOUT"]; !hasTimeout {
		defaults["VOD_REQUEST_TIMEOUT"] = "4500"
	}
	if !fileExists(persistPath) {
		defaults["SOURCE_ORDER"] = builtinDanmuDefaultSources
		defaults["ANIME_TITLE_SIMPLIFIED"] = "true"
	}

	if len(defaults) > 0 {
		raw = applyEnvUpdates(raw, defaults)
	}

	if err := b.writeBuiltinDanmuEnvRawLocked(raw); err != nil {
		return "", err
	}
	b.ensureBuiltinDanmuCacheDir()
	return raw, nil
}

// ensureBuiltinDanmuCacheDir 确保内置 danmu_api 的 .cache 目录就绪并持久化到 $TRIM_PKGVAR/danmu_api_cache，
// 使文件缓存与永久收藏默认可用且覆盖升级 FPK 不丢缓存。
func (b *Bridge) ensureBuiltinDanmuCacheDir() {
	workEnvPath := b.builtinDanmuWorkEnvPath()
	if workEnvPath == "" {
		return
	}
	workDir := filepath.Dir(filepath.Dir(workEnvPath))
	workCacheDir := filepath.Join(workDir, ".cache")

	if strings.TrimSpace(b.varDir) != "" {
		persistCacheDir := filepath.Join(b.varDir, "danmu_api_cache")
		if err := os.MkdirAll(persistCacheDir, 0o755); err == nil {
			if _, lerr := os.Lstat(workCacheDir); os.IsNotExist(lerr) {
				if serr := os.Symlink(persistCacheDir, workCacheDir); serr == nil {
					return
				}
			} else if lerr == nil {
				return
			}
		}
	}
	_ = os.MkdirAll(workCacheDir, 0o755)
}

func fileExists(p string) bool {
	if p == "" {
		return false
	}
	st, err := os.Stat(p)
	return err == nil && !st.IsDir()
}

func splitCSV(s string) []string {
	var out []string
	seen := make(map[string]bool)
	for _, part := range strings.Split(s, ",") {
		p := strings.TrimSpace(part)
		if p != "" && !seen[p] {
			seen[p] = true
			out = append(out, p)
		}
	}
	return out
}

func (b *Bridge) readBuiltinDanmuToken() string {
	raw, _ := b.ensureBuiltinDanmuEnv()
	kv := parseEnvMap(raw)
	if tok := strings.TrimSpace(kv["TOKEN"]); tok != "" {
		return tok
	}
	return "87654321"
}

func (b *Bridge) readBuiltinDanmuAdminToken() string {
	raw, _ := b.ensureBuiltinDanmuEnv()
	kv := parseEnvMap(raw)
	return strings.TrimSpace(kv["ADMIN_TOKEN"])
}

func (b *Bridge) readBuiltinDanmuConfig() BuiltinDanmuConfig {
	raw, _ := b.ensureBuiltinDanmuEnv()
	kv := parseEnvMap(raw)
	rate, _ := strconv.Atoi(strings.TrimSpace(kv["RATE_LIMIT_MAX_REQUESTS"]))
	sources := splitCSV(kv["SOURCE_ORDER"])
	if len(sources) == 0 {
		sources = splitCSV(builtinDanmuDefaultSources)
	}
	return BuiltinDanmuConfig{
		Sources:              sources,
		MergeSourcePairs:     strings.TrimSpace(kv["MERGE_SOURCE_PAIRS"]),
		Token:                strings.TrimSpace(kv["TOKEN"]),
		AdminTokenSet:        strings.TrimSpace(kv["ADMIN_TOKEN"]) != "",
		RateLimit:            rate,
		OtherServer:          strings.TrimSpace(kv["OTHER_SERVER"]),
		AnimeTitleSimplified: strings.EqualFold(strings.TrimSpace(kv["ANIME_TITLE_SIMPLIFIED"]), "true"),
		BilibiliCookieSet:    strings.TrimSpace(kv["BILIBILI_COOKIE"]) != "",
		DoubanCookieSet:      strings.TrimSpace(kv["DOUBAN_COOKIE"]) != "",
	}
}

func maskSensitiveEnvMap(kv map[string]string) map[string]string {
	out := make(map[string]string, len(kv))
	for k, v := range kv {
		if builtinDanmuSensitiveEnvKeys[k] && v != "" {
			out[k] = strings.Repeat("*", len([]rune(v)))
		} else {
			out[k] = v
		}
	}
	return out
}

// handleWebBuiltinDanmuEnv 提供全量持久化 .env 读写与批量原子更新（支持引擎未运行时编辑）。
func (b *Bridge) handleWebBuiltinDanmuEnv(w http.ResponseWriter, r *http.Request) {
	isAdmin := isBuiltinDanmuAdminRequest(r)
	switch r.Method {
	case http.MethodGet:
		raw, err := b.ensureBuiltinDanmuEnv()
		if err != nil {
			writeErr(w, http.StatusInternalServerError, "读取内置弹幕配置失败: "+err.Error())
			return
		}
		kv := parseEnvMap(raw)
		// 内部管理令牌由服务端托管，不向前端明文下发
		if !isAdmin {
			kv = maskSensitiveEnvMap(kv)
		} else if tok := kv["ADMIN_TOKEN"]; tok != "" {
			kv["ADMIN_TOKEN"] = strings.Repeat("*", len([]rune(tok)))
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":     true,
			"values": kv,
		})
	case http.MethodPost:
		if !isAdmin {
			writeErr(w, http.StatusForbidden, "需要 NAS 管理员权限才能修改内置弹幕配置")
			return
		}
		var body struct {
			Set    map[string]string `json:"set"`
			Delete []string          `json:"delete"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 512*1024)).Decode(&body); err != nil {
			writeErr(w, http.StatusBadRequest, "bad json")
			return
		}
		updates := make(map[string]string, len(body.Set))
		for k, v := range body.Set {
			key := strings.TrimSpace(k)
			if !reBuiltinEnvKey.MatchString(key) {
				writeErr(w, http.StatusBadRequest, "非法环境变量键名: "+key)
				return
			}
			// 保护 ADMIN_TOKEN 不被置空或覆盖为脱敏星号串（避免服务端与子进程断联）
			if key == "ADMIN_TOKEN" {
				trimmed := strings.TrimSpace(v)
				if trimmed == "" || strings.Trim(trimmed, "*") == "" {
					continue
				}
				v = trimmed
			}
			if key == "TOKEN" && strings.TrimSpace(v) == "" {
				v = "87654321"
			}
			updates[key] = v
		}
		deletes := make(map[string]bool, len(body.Delete))
		for _, k := range body.Delete {
			key := strings.TrimSpace(k)
			if !reBuiltinEnvKey.MatchString(key) {
				writeErr(w, http.StatusBadRequest, "非法环境变量键名: "+key)
				return
			}
			// ADMIN_TOKEN 必须保留以维持服务端内部管理通信
			if key == "ADMIN_TOKEN" {
				continue
			}
			deletes[key] = true
			delete(updates, key)
		}

		builtinEnvFileMu.Lock()
		raw, err := b.ensureBuiltinDanmuEnvLocked()
		if err != nil {
			builtinEnvFileMu.Unlock()
			writeErr(w, http.StatusInternalServerError, "读取持久化配置失败: "+err.Error())
			return
		}
		nextRaw := applyEnvMutations(raw, updates, deletes)
		if err := b.writeBuiltinDanmuEnvRawLocked(nextRaw); err != nil {
			builtinEnvFileMu.Unlock()
			writeErr(w, http.StatusInternalServerError, "写入持久化配置失败: "+err.Error())
			return
		}
		builtinEnvFileMu.Unlock()

		// 引擎运行中时主动通知上游即时热重载，避免仅靠 chokidar 产生延迟或回弹
		b.notifyBuiltinDanmuEnvMutations(updates, deletes)

		kv := parseEnvMap(nextRaw)
		if tok := kv["ADMIN_TOKEN"]; tok != "" {
			kv["ADMIN_TOKEN"] = strings.Repeat("*", len([]rune(tok)))
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":     true,
			"values": kv,
		})
	default:
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
	}
}

func (b *Bridge) handleWebBuiltinDanmuConfig(w http.ResponseWriter, r *http.Request) {
	switch r.Method {
	case http.MethodGet:
		cfg := b.readBuiltinDanmuConfig()
		if !isBuiltinDanmuAdminRequest(r) {
			cfg.Token = ""
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":     true,
			"config": cfg,
		})
	case http.MethodPost:
		if !isBuiltinDanmuAdminRequest(r) {
			writeErr(w, http.StatusForbidden, "需要 NAS 管理员权限才能修改内置弹幕配置")
			return
		}
		var in BuiltinDanmuConfigSaveInput
		if err := json.NewDecoder(io.LimitReader(r.Body, 64*1024)).Decode(&in); err != nil {
			writeErr(w, http.StatusBadRequest, "bad json")
			return
		}
		updates := make(map[string]string)
		if in.Sources != nil {
			clean := splitCSV(strings.Join(*in.Sources, ","))
			updates["SOURCE_ORDER"] = strings.Join(clean, ",")
		}
		if in.MergeSourcePairs != nil {
			updates["MERGE_SOURCE_PAIRS"] = strings.TrimSpace(*in.MergeSourcePairs)
		}
		if in.Token != nil {
			tok := strings.TrimSpace(*in.Token)
			if tok == "" {
				tok = "87654321"
			}
			updates["TOKEN"] = tok
		}
		if in.RateLimit != nil {
			rl := *in.RateLimit
			if rl < 0 {
				rl = 0
			}
			updates["RATE_LIMIT_MAX_REQUESTS"] = strconv.Itoa(rl)
		}
		if in.OtherServer != nil {
			updates["OTHER_SERVER"] = strings.TrimSpace(*in.OtherServer)
		}
		if in.AnimeTitleSimplified != nil {
			if *in.AnimeTitleSimplified {
				updates["ANIME_TITLE_SIMPLIFIED"] = "true"
			} else {
				updates["ANIME_TITLE_SIMPLIFIED"] = "false"
			}
		}
		if in.BilibiliCookie != nil {
			if v := strings.TrimSpace(*in.BilibiliCookie); v != "" {
				updates["BILIBILI_COOKIE"] = v
			}
		}
		if in.DoubanCookie != nil {
			if v := strings.TrimSpace(*in.DoubanCookie); v != "" {
				updates["DOUBAN_COOKIE"] = v
			}
		}

		builtinEnvFileMu.Lock()
		raw, _ := b.ensureBuiltinDanmuEnvLocked()
		nextRaw := applyEnvUpdates(raw, updates)
		err := b.writeBuiltinDanmuEnvRawLocked(nextRaw)
		builtinEnvFileMu.Unlock()
		if err != nil {
			writeErr(w, http.StatusInternalServerError, "写入持久化配置失败: "+err.Error())
			return
		}
		b.notifyBuiltinDanmuEnvMutations(updates, nil)
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":     true,
			"config": b.readBuiltinDanmuConfig(),
		})
	default:
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
	}
}
