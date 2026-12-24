// Package bridge —— danmu_builtin_config.go：内置 huangxd-/danmu_api 的 .env 持久化与简化配置接口。
//
// 职责：
//   1. 将用户的弹幕引擎配置持久化至 $TRIM_PKGVAR/danmu_api.env，升级覆盖 FPK 不丢失。
//   2. 首次初始化时自动写入开箱即用默认值（开启主流平台源、关闭本机反代限流、自动生成 ADMIN_TOKEN）。
//   3. 提供 GET/POST /app/anibox/api/bridge/danmu-builtin/config 简化面板读写，写盘后同步到
//      danmu_api 工作目录 config/.env 触发其内置 chokidar 热更新。
package bridge

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
)

const (
	builtinDanmuEnvFile       = "danmu_api.env"
	builtinDanmuDefaultSources = "douban,360,tencent,youku,iqiyi,imgo,bilibili,migu,renren,hanjutv"
)

// BuiltinDanmuConfig 供 Web 设置页简化面板读写的常用配置项。
type BuiltinDanmuConfig struct {
	Sources              []string `json:"sources"`
	MergeSourcePairs     string   `json:"mergeSourcePairs"`
	Token                string   `json:"token"`
	AdminToken           string   `json:"adminToken"`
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

// parseEnvMap 解析 .env 文本为键值表（忽略注释和空行）。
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
		if len(v) >= 2 && ((v[0] == '"' && v[len(v)-1] == '"') || (v[0] == '\'' && v[len(v)-1] == '\'')) {
			v = v[1 : len(v)-1]
		}
		out[k] = v
	}
	return out
}

// applyEnvUpdates 在保留原有注释与未改动键的前提下更新指定键值对。
func applyEnvUpdates(raw string, updates map[string]string) string {
	lines := strings.Split(strings.ReplaceAll(raw, "\r\n", "\n"), "\n")
	seen := make(map[string]bool, len(updates))
	out := make([]string, 0, len(lines)+len(updates))

	for _, line := range lines {
		trimmed := strings.TrimSpace(line)
		// 匹配有效赋值行或被注释掉的目标键（如 `# ADMIN_TOKEN=`）
		check := trimmed
		commented := false
		if strings.HasPrefix(check, "#") {
			commented = true
			check = strings.TrimSpace(strings.TrimPrefix(check, "#"))
		}
		if idx := strings.IndexByte(check, '='); idx > 0 {
			k := strings.TrimSpace(check[:idx])
			if val, ok := updates[k]; ok {
				if !seen[k] {
					out = append(out, k+"="+val)
					seen[k] = true
				}
				continue
			}
		}
		_ = commented
		out = append(out, line)
	}

	// 追加原本不存在的键
	for k, v := range updates {
		if !seen[k] {
			out = append(out, k+"="+v)
		}
	}
	return strings.Join(out, "\n")
}

// ensureBuiltinDanmuEnv 确保 $TRIM_PKGVAR/danmu_api.env 存在并带有开箱即用默认值，
// 并同步写入 workDir/config/.env。
func (b *Bridge) ensureBuiltinDanmuEnv() (string, error) {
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
	if !fileExists(persistPath) {
		defaults["SOURCE_ORDER"] = builtinDanmuDefaultSources
		defaults["ANIME_TITLE_SIMPLIFIED"] = "true"
	}

	if len(defaults) > 0 {
		raw = applyEnvUpdates(raw, defaults)
	}

	if persistPath != "" {
		_ = os.MkdirAll(filepath.Dir(persistPath), 0o755)
		if err := os.WriteFile(persistPath, []byte(raw), 0o600); err != nil {
			return "", err
		}
	}
	if workEnvPath != "" {
		_ = os.MkdirAll(filepath.Dir(workEnvPath), 0o755)
		_ = os.WriteFile(workEnvPath, []byte(raw), 0o600)
	}
	return raw, nil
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
		AdminToken:           strings.TrimSpace(kv["ADMIN_TOKEN"]),
		RateLimit:            rate,
		OtherServer:          strings.TrimSpace(kv["OTHER_SERVER"]),
		AnimeTitleSimplified: strings.EqualFold(strings.TrimSpace(kv["ANIME_TITLE_SIMPLIFIED"]), "true"),
		BilibiliCookieSet:    strings.TrimSpace(kv["BILIBILI_COOKIE"]) != "",
		DoubanCookieSet:      strings.TrimSpace(kv["DOUBAN_COOKIE"]) != "",
	}
}

func (b *Bridge) handleWebBuiltinDanmuConfig(w http.ResponseWriter, r *http.Request) {
	switch r.Method {
	case http.MethodGet:
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":     true,
			"config": b.readBuiltinDanmuConfig(),
		})
	case http.MethodPost:
		var in BuiltinDanmuConfigSaveInput
		if err := json.NewDecoder(io.LimitReader(r.Body, 64*1024)).Decode(&in); err != nil {
			writeErr(w, http.StatusBadRequest, "bad json")
			return
		}
		raw, _ := b.ensureBuiltinDanmuEnv()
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

		nextRaw := applyEnvUpdates(raw, updates)
		if persistPath := b.builtinDanmuPersistentEnvPath(); persistPath != "" {
			_ = os.MkdirAll(filepath.Dir(persistPath), 0o755)
			if err := os.WriteFile(persistPath, []byte(nextRaw), 0o600); err != nil {
				writeErr(w, http.StatusInternalServerError, "写入持久化配置失败: "+err.Error())
				return
			}
		}
		if workEnvPath := b.builtinDanmuWorkEnvPath(); workEnvPath != "" {
			_ = os.MkdirAll(filepath.Dir(workEnvPath), 0o755)
			_ = os.WriteFile(workEnvPath, []byte(nextRaw), 0o600)
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":     true,
			"config": b.readBuiltinDanmuConfig(),
		})
	default:
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
	}
}
