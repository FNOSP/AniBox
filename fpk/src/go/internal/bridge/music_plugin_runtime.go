// Package bridge —— music_plugin_runtime.go：LX 洛雪自定义源 & MusicFree 插件持久化仓库、
// 社区音源预设目录（拾光 / pdone / Huibq / playlistout / musicdl）与零依赖 Node.js 22 沙箱调度。
package bridge

import (
	"bytes"
	"context"
	"crypto/sha1"
	_ "embed"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

//go:embed music_js_runner.cjs
var musicJSRunnerScript []byte

const (
	musicPluginMaxScriptBytes = 2 * 1024 * 1024
	musicJSRunTimeout         = 18 * time.Second
)

// MusicPluginEntry 持久化于 $TRIM_PKGVAR/music_engine/plugins.json 的单个音乐源插件元数据。
type MusicPluginEntry struct {
	ID           string              `json:"id"`
	Name         string              `json:"name"`
	Protocol     string              `json:"protocol"` // "lx" | "musicfree"
	Version      string              `json:"version,omitempty"`
	Author       string              `json:"author,omitempty"`
	Description  string              `json:"description,omitempty"`
	SourceURL    string              `json:"sourceUrl,omitempty"`
	Subscription string              `json:"subscription,omitempty"`
	PresetID     string              `json:"presetId,omitempty"`
	Enabled      bool                `json:"enabled"`
	Priority     int                 `json:"priority"`
	Platforms    []string            `json:"platforms,omitempty"`
	Qualities    map[string][]string `json:"qualities,omitempty"`
	Capabilities []string            `json:"capabilities,omitempty"`
	UpdatedAt    int64               `json:"updatedAt"`
	LastTestOK   *bool               `json:"lastTestOk,omitempty"`
	LastTestMs   int64               `json:"lastTestMs,omitempty"`
	LastTestErr  string              `json:"lastTestErr,omitempty"`
}

// MusicCommunityPreset 内置社区活跃音源仓库预设（一键导入/更新）。
type MusicCommunityPreset struct {
	ID          string   `json:"id"`
	Name        string   `json:"name"`
	Repo        string   `json:"repo"`
	Kind        string   `json:"kind"` // "lx" | "musicfree-sub" | "builtin"
	Description string   `json:"description"`
	URL         string   `json:"url"`
	MirrorURLs  []string `json:"mirrorUrls,omitempty"`
	Tags        []string `json:"tags"`
	Installed   bool     `json:"installed"`
}

var musicCommunityPresets = []MusicCommunityPreset{
	{
		ID:          "lumen-lx",
		Name:        "拾光音源 · LX 五平台一体",
		Repo:        "Miao-moe/Lumen-Music-Source",
		Kind:        "lx",
		Description: "覆盖网易/QQ/酷狗/酷我/咪咕五平台，支持无损/Hi-Res 优先与失效自动降级",
		URL:         "https://raw.githubusercontent.com/Miao-moe/Lumen-Music-Source/main/lumen.js",
		MirrorURLs: []string{
			"https://gh-proxy.org/raw.githubusercontent.com/Miao-moe/Lumen-Music-Source/main/lumen.js",
			"https://fastly.jsdelivr.net/gh/Miao-moe/Lumen-Music-Source@main/lumen.js",
		},
		Tags: []string{"LX 协议", "五平台", "无损优先"},
	},
	{
		ID:          "lumen-mf",
		Name:        "拾光音源 · MusicFree 订阅（5 插件）",
		Repo:        "Miao-moe/Lumen-Music-Source",
		Kind:        "musicfree-sub",
		Description: "MusicFree 官方单平台插件集合（网易/QQ/酷狗/酷我/咪咕），支持搜歌、取流与歌词",
		URL:         "https://raw.githubusercontent.com/Miao-moe/Lumen-Music-Source/main/mf/plugins.json",
		MirrorURLs: []string{
			"https://gh-proxy.org/raw.githubusercontent.com/Miao-moe/Lumen-Music-Source/main/mf/plugins.json",
			"https://fastly.jsdelivr.net/gh/Miao-moe/Lumen-Music-Source@main/mf/plugins.json",
		},
		Tags: []string{"MusicFree", "plugins.json", "五平台"},
	},
	{
		ID:          "pdone-allinone",
		Name:        "pdone 洛雪聚合源 · All in One",
		Repo:        "pdone/lx-music-source",
		Kind:        "lx",
		Description: "整合仓库内全部可用 LX 音源，播放时按实时可用性自动切换回退",
		URL:         "https://raw.githubusercontent.com/pdone/lx-music-source/main/allinone/latest.js",
		MirrorURLs: []string{
			"https://gh-proxy.org/raw.githubusercontent.com/pdone/lx-music-source/main/allinone/latest.js",
			"https://fastly.jsdelivr.net/gh/pdone/lx-music-source@main/allinone/latest.js",
		},
		Tags: []string{"LX 协议", "多源整合", "自动回退"},
	},
	{
		ID:          "huibq-lx",
		Name:        "Huibq Keep-Alive · LX 音源",
		Repo:        "Huibq/keep-alive",
		Kind:        "lx",
		Description: "长期维护的 LX 洛雪五平台自定义音源脚本",
		URL:         "https://raw.githubusercontent.com/Huibq/keep-alive/master/render_api.js",
		MirrorURLs: []string{
			"https://gh-proxy.org/raw.githubusercontent.com/Huibq/keep-alive/master/render_api.js",
			"https://fastly.jsdelivr.net/gh/Huibq/keep-alive@master/render_api.js",
		},
		Tags: []string{"LX 协议", "长期维护"},
	},
	{
		ID:          "huibq-mf",
		Name:        "Huibq Keep-Alive · MusicFree 订阅",
		Repo:        "Huibq/keep-alive",
		Kind:        "musicfree-sub",
		Description: "小秋/小蜗/小芸/小枸/小蜜五平台 MusicFree 插件订阅集合",
		URL:         "https://raw.githubusercontent.com/Huibq/keep-alive/master/Music_Free/myPlugins.json",
		MirrorURLs: []string{
			"https://gh-proxy.org/raw.githubusercontent.com/Huibq/keep-alive/master/Music_Free/myPlugins.json",
			"https://fastly.jsdelivr.net/gh/Huibq/keep-alive@master/Music_Free/myPlugins.json",
		},
		Tags: []string{"MusicFree", "plugins.json", "五平台"},
	},
	{
		ID:          "playlistout-native",
		Name:        "PlaylistOut · 多平台歌单解析（已内置）",
		Repo:        "LengxiQwQ/playlistout",
		Kind:        "builtin",
		Description: "参考 playlistout 内置 Go 原生解析网易云 / QQ / 汽水 / 酷狗 / 酷我歌单分享链接",
		URL:         "https://github.com/LengxiQwQ/playlistout",
		Tags:        []string{"已内置", "歌单导入"},
		Installed:   true,
	},
	{
		ID:          "musicdl-native",
		Name:        "MusicDL / fnos-music-ext · 多平台聚合引擎（已内置）",
		Repo:        "CharlesPikachu/musicdl",
		Kind:        "builtin",
		Description: "参考 musicdl 与 fnos-music-ext 内置网易云扫码、QQ 原生搜索、多平台并发聚合与边听边存",
		URL:         "https://github.com/CharlesPikachu/musicdl",
		Tags:        []string{"已内置", "多平台无损"},
		Installed:   true,
	},
}

var (
	musicPluginMu        sync.RWMutex
	musicRunnerPathOnce  sync.Once
	musicRunnerFilePath  string
	musicRunnerPathErr   error
)

func (b *Bridge) musicEngineRootDir() string {
	base := strings.TrimSpace(b.varDir)
	if base == "" {
		base = filepath.Join(os.TempDir(), "anibox-music-engine")
	} else {
		base = filepath.Join(base, "music_engine")
	}
	_ = os.MkdirAll(base, 0o755)
	return base
}

func (b *Bridge) musicScriptsDir() string {
	dir := filepath.Join(b.musicEngineRootDir(), "scripts")
	_ = os.MkdirAll(dir, 0o755)
	return dir
}

func (b *Bridge) musicPluginsIndexPath() string {
	return filepath.Join(b.musicEngineRootDir(), "plugins.json")
}

func (b *Bridge) detectMusicNodeBinary() (string, string) {
	if b != nil && b.builtinDanmu != nil {
		b.builtinDanmu.mu.Lock()
		p, v := b.builtinDanmu.detectNodeLocked()
		b.builtinDanmu.mu.Unlock()
		if p != "" {
			return p, v
		}
	}
	candidates := []string{
		"/var/apps/nodejs_v22/target/bin/node",
		"/var/apps/nodejs_v20/target/bin/node",
	}
	if p, err := exec.LookPath("node"); err == nil && p != "" {
		candidates = append(candidates, p)
	}
	for _, c := range candidates {
		if st, err := os.Stat(c); err != nil || st.IsDir() {
			continue
		}
		out, err := exec.Command(c, "-v").Output()
		if err == nil {
			return c, strings.TrimSpace(string(out))
		}
	}
	return "", ""
}

func (b *Bridge) ensureMusicJSRunnerFile() (string, error) {
	musicRunnerPathOnce.Do(func() {
		dir := b.musicEngineRootDir()
		p := filepath.Join(dir, "music_js_runner.cjs")
		if err := os.WriteFile(p, musicJSRunnerScript, 0o644); err != nil {
			// 若 varDir 只读则回退临时目录
			p = filepath.Join(os.TempDir(), "anibox_music_js_runner.cjs")
			musicRunnerPathErr = os.WriteFile(p, musicJSRunnerScript, 0o644)
		}
		musicRunnerFilePath = p
	})
	if musicRunnerPathErr != nil {
		return "", musicRunnerPathErr
	}
	// 兜底：若文件被清理则重新落盘
	if _, err := os.Stat(musicRunnerFilePath); err != nil {
		if wErr := os.WriteFile(musicRunnerFilePath, musicJSRunnerScript, 0o644); wErr != nil {
			return "", wErr
		}
	}
	return musicRunnerFilePath, nil
}

// runMusicJSAction 调用内嵌零依赖 Node.js 22 沙箱执行 LX 或 MusicFree 脚本。
func (b *Bridge) runMusicJSAction(ctx context.Context, script, protocol, action string, payload map[string]any) (map[string]any, error) {
	nodeBin, _ := b.detectMusicNodeBinary()
	if nodeBin == "" {
		return nil, errors.New("未检测到 Node.js 22 运行时，请在飞牛应用中心安装 nodejs_v22")
	}
	runnerPath, err := b.ensureMusicJSRunnerFile()
	if err != nil {
		return nil, fmt.Errorf("准备 JS 插件运行器失败: %w", err)
	}
	if ctx == nil {
		ctx = context.Background()
	}
	runCtx, cancel := context.WithTimeout(ctx, musicJSRunTimeout)
	defer cancel()

	reqBytes, err := json.Marshal(map[string]any{
		"script":   script,
		"protocol": protocol,
		"action":   action,
		"payload":  payload,
	})
	if err != nil {
		return nil, err
	}
	cmd := exec.CommandContext(runCtx, nodeBin, runnerPath)
	cmd.Stdin = bytes.NewReader(reqBytes)
	var stdout, stderr bytes.Buffer
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	if err := cmd.Run(); err != nil {
		if runCtx.Err() == context.DeadlineExceeded {
			return nil, errors.New("插件脚本执行超时")
		}
		errMsg := strings.TrimSpace(stderr.String())
		if errMsg == "" {
			errMsg = err.Error()
		}
		return nil, fmt.Errorf("插件运行失败: %s", errMsg)
	}
	raw := strings.TrimSpace(stdout.String())
	if raw == "" {
		return nil, errors.New("插件未返回有效结果")
	}
	var res map[string]any
	if err := json.Unmarshal([]byte(raw), &res); err != nil {
		return nil, fmt.Errorf("解析插件输出失败: %w", err)
	}
	return res, nil
}

func (b *Bridge) loadMusicPluginsLocked() []MusicPluginEntry {
	raw, err := os.ReadFile(b.musicPluginsIndexPath())
	if err != nil || len(raw) == 0 {
		return []MusicPluginEntry{}
	}
	var list []MusicPluginEntry
	if err := json.Unmarshal(raw, &list); err != nil {
		return []MusicPluginEntry{}
	}
	sort.SliceStable(list, func(i, j int) bool {
		if list[i].Priority != list[j].Priority {
			return list[i].Priority < list[j].Priority
		}
		return list[i].UpdatedAt > list[j].UpdatedAt
	})
	return list
}

func (b *Bridge) saveMusicPluginsLocked(list []MusicPluginEntry) error {
	raw, err := json.MarshalIndent(list, "", "  ")
	if err != nil {
		return err
	}
	p := b.musicPluginsIndexPath()
	tmp := p + ".tmp"
	if err := os.WriteFile(tmp, raw, 0o644); err != nil {
		return err
	}
	return os.Rename(tmp, p)
}

func (b *Bridge) ListMusicPlugins() []MusicPluginEntry {
	musicPluginMu.RLock()
	defer musicPluginMu.RUnlock()
	return b.loadMusicPluginsLocked()
}

func (b *Bridge) ListMusicPresets() []MusicCommunityPreset {
	installed := b.ListMusicPlugins()
	presetInstalled := map[string]bool{}
	for _, p := range installed {
		if p.PresetID != "" {
			presetInstalled[p.PresetID] = true
		}
	}
	out := make([]MusicCommunityPreset, 0, len(musicCommunityPresets))
	for _, item := range musicCommunityPresets {
		cp := item
		if cp.Kind != "builtin" {
			cp.Installed = presetInstalled[cp.ID]
		}
		out = append(out, cp)
	}
	return out
}

func (b *Bridge) readMusicPluginScript(id string) (string, error) {
	safe := filepath.Base(strings.TrimSpace(id))
	if safe == "" || safe == "." || safe == ".." {
		return "", errors.New("无效插件 ID")
	}
	raw, err := os.ReadFile(filepath.Join(b.musicScriptsDir(), safe+".js"))
	if err != nil {
		return "", err
	}
	return string(raw), nil
}

func musicScriptIDFor(seed string) string {
	sum := sha1.Sum([]byte(strings.TrimSpace(seed)))
	return "mp_" + hex.EncodeToString(sum[:8])
}

// fetchRemoteMusicText 拉取远程脚本或订阅 JSON，对 GitHub 链接自动支持国内加速镜像回退。
func (b *Bridge) fetchRemoteMusicText(rawURL string, extraMirrors ...string) (string, string, error) {
	u := strings.TrimSpace(rawURL)
	if u == "" {
		return "", "", errors.New("URL 不能为空")
	}
	parsed, err := url.Parse(u)
	if err != nil || (parsed.Scheme != "http" && parsed.Scheme != "https") || parsed.Host == "" {
		return "", "", errors.New("仅支持 http(s):// 地址")
	}
	candidates := []string{u}
	candidates = append(candidates, extraMirrors...)
	if strings.EqualFold(parsed.Host, "raw.githubusercontent.com") {
		candidates = append(candidates,
			"https://gh-proxy.org/"+u,
			"https://gh.llkk.cc/"+u,
		)
	}
	seen := map[string]bool{}
	var lastErr error
	for _, target := range candidates {
		if target == "" || seen[target] {
			continue
		}
		seen[target] = true
		req, err := http.NewRequest(http.MethodGet, target, nil)
		if err != nil {
			lastErr = err
			continue
		}
		req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
		req.Header.Set("Accept", "application/json,text/javascript,text/plain,*/*")
		resp, err := webrsHTTP().Do(req)
		if err != nil {
			lastErr = err
			continue
		}
		body, rErr := io.ReadAll(io.LimitReader(resp.Body, musicPluginMaxScriptBytes+1))
		_ = resp.Body.Close()
		if rErr != nil {
			lastErr = rErr
			continue
		}
		if resp.StatusCode < 200 || resp.StatusCode >= 300 {
			lastErr = fmt.Errorf("HTTP %d (%s)", resp.StatusCode, target)
			continue
		}
		if len(body) > musicPluginMaxScriptBytes {
			return "", "", errors.New("脚本体积超过 2MB 上限")
		}
		txt := strings.TrimSpace(string(body))
		if txt == "" {
			lastErr = errors.New("远程返回内容为空")
			continue
		}
		return txt, target, nil
	}
	if lastErr == nil {
		lastErr = errors.New("下载失败")
	}
	return "", "", lastErr
}

// ImportMusicPluginFromScript 解析、校验并落盘单条 LX 或 MusicFree JS 脚本。
func (b *Bridge) ImportMusicPluginFromScript(ctx context.Context, script, sourceURL, subscription, presetID, protocolHint string) (MusicPluginEntry, error) {
	script = strings.TrimSpace(script)
	if script == "" {
		return MusicPluginEntry{}, errors.New("脚本内容为空")
	}
	if len(script) > musicPluginMaxScriptBytes {
		return MusicPluginEntry{}, errors.New("脚本超过 2MB 上限")
	}
	inspected, err := b.runMusicJSAction(ctx, script, protocolHint, "inspect", nil)
	if err != nil {
		return MusicPluginEntry{}, err
	}
	if ok, _ := inspected["ok"].(bool); !ok {
		return MusicPluginEntry{}, errors.New(anyToString(inspected["error"]))
	}

	proto := anyToString(inspected["protocol"])
	if proto != "lx" && proto != "musicfree" {
		proto = "lx"
	}
	meta, _ := inspected["meta"].(map[string]any)
	name := anyToString(meta["name"])
	if name == "" {
		name = filepath.Base(sourceURL)
	}
	if name == "" || name == "." {
		name = "自定义音源"
	}
	seed := sourceURL
	if seed == "" {
		seed = proto + ":" + name
	}
	id := musicScriptIDFor(seed)

	var platforms []string
	if arr, ok := inspected["platforms"].([]any); ok {
		for _, v := range arr {
			if s := anyToString(v); s != "" {
				platforms = append(platforms, s)
			}
		}
	}
	qualities := map[string][]string{}
	if qm, ok := inspected["qualities"].(map[string]any); ok {
		for pf, rawList := range qm {
			if arr, ok2 := rawList.([]any); ok2 {
				for _, v := range arr {
					if s := anyToString(v); s != "" {
						qualities[pf] = append(qualities[pf], s)
					}
				}
			}
		}
	}
	var caps []string
	if arr, ok := inspected["capabilities"].([]any); ok {
		for _, v := range arr {
			if s := anyToString(v); s != "" {
				caps = append(caps, s)
			}
		}
	}

	scriptPath := filepath.Join(b.musicScriptsDir(), id+".js")
	if err := os.WriteFile(scriptPath, []byte(script), 0o644); err != nil {
		return MusicPluginEntry{}, fmt.Errorf("写入插件脚本失败: %w", err)
	}

	entry := MusicPluginEntry{
		ID:           id,
		Name:         name,
		Protocol:     proto,
		Version:      anyToString(meta["version"]),
		Author:       anyToString(meta["author"]),
		Description:  anyToString(meta["description"]),
		SourceURL:    strings.TrimSpace(sourceURL),
		Subscription: strings.TrimSpace(subscription),
		PresetID:     strings.TrimSpace(presetID),
		Enabled:      true,
		Platforms:    platforms,
		Qualities:    qualities,
		Capabilities: caps,
		UpdatedAt:    time.Now().UnixMilli(),
	}

	musicPluginMu.Lock()
	defer musicPluginMu.Unlock()
	list := b.loadMusicPluginsLocked()
	replaced := false
	for i := range list {
		if list[i].ID == entry.ID {
			entry.Priority = list[i].Priority
			entry.Enabled = list[i].Enabled
			list[i] = entry
			replaced = true
			break
		}
	}
	if !replaced {
		entry.Priority = len(list) + 1
		list = append(list, entry)
	}
	if err := b.saveMusicPluginsLocked(list); err != nil {
		return MusicPluginEntry{}, err
	}
	return entry, nil
}

// ImportMusicPluginFromURL 自动识别单脚本（.js）或 MusicFree 订阅（plugins.json）并批量导入。
func (b *Bridge) ImportMusicPluginFromURL(ctx context.Context, rawURL, presetID, protocolHint string, extraMirrors ...string) ([]MusicPluginEntry, error) {
	txt, _, err := b.fetchRemoteMusicText(rawURL, extraMirrors...)
	if err != nil {
		return nil, err
	}
	trimmed := strings.TrimSpace(txt)
	// MusicFree plugins.json 订阅识别
	if strings.HasPrefix(trimmed, "{") || strings.HasPrefix(trimmed, "[") {
		var subObj struct {
			Plugins []struct {
				Name string `json:"name"`
				URL  string `json:"url"`
			} `json:"plugins"`
		}
		var rawList []struct {
			Name string `json:"name"`
			URL  string `json:"url"`
		}
		if err := json.Unmarshal([]byte(trimmed), &subObj); err == nil && len(subObj.Plugins) > 0 {
			rawList = subObj.Plugins
		} else {
			_ = json.Unmarshal([]byte(trimmed), &rawList)
		}
		if len(rawList) > 0 {
			imported := make([]MusicPluginEntry, 0, len(rawList))
			var errs []string
			for _, item := range rawList {
				u := strings.TrimSpace(item.URL)
				if u == "" {
					continue
				}
				code, _, fErr := b.fetchRemoteMusicText(u)
				if fErr != nil {
					errs = append(errs, item.Name+": "+fErr.Error())
					continue
				}
				entry, iErr := b.ImportMusicPluginFromScript(ctx, code, u, rawURL, presetID, "musicfree")
				if iErr != nil {
					errs = append(errs, item.Name+": "+iErr.Error())
					continue
				}
				imported = append(imported, entry)
			}
			if len(imported) == 0 && len(errs) > 0 {
				return nil, errors.New(strings.Join(errs, "; "))
			}
			return imported, nil
		}
	}

	entry, err := b.ImportMusicPluginFromScript(ctx, trimmed, rawURL, "", presetID, protocolHint)
	if err != nil {
		return nil, err
	}
	return []MusicPluginEntry{entry}, nil
}

func (b *Bridge) ImportMusicPreset(ctx context.Context, presetID string) ([]MusicPluginEntry, error) {
	for _, p := range musicCommunityPresets {
		if p.ID == presetID {
			if p.Kind == "builtin" {
				return []MusicPluginEntry{}, nil
			}
			hint := "lx"
			if p.Kind == "musicfree-sub" {
				hint = "musicfree"
			}
			return b.ImportMusicPluginFromURL(ctx, p.URL, p.ID, hint, p.MirrorURLs...)
		}
	}
	return nil, errors.New("未知社区预设: " + presetID)
}

func (b *Bridge) ToggleMusicPlugin(id string, enabled bool) (MusicPluginEntry, error) {
	musicPluginMu.Lock()
	defer musicPluginMu.Unlock()
	list := b.loadMusicPluginsLocked()
	for i := range list {
		if list[i].ID == id {
			list[i].Enabled = enabled
			if err := b.saveMusicPluginsLocked(list); err != nil {
				return MusicPluginEntry{}, err
			}
			return list[i], nil
		}
	}
	return MusicPluginEntry{}, errors.New("未找到插件: " + id)
}

func (b *Bridge) DeleteMusicPlugin(id string) error {
	musicPluginMu.Lock()
	defer musicPluginMu.Unlock()
	list := b.loadMusicPluginsLocked()
	next := make([]MusicPluginEntry, 0, len(list))
	found := false
	for _, p := range list {
		if p.ID == id {
			found = true
			continue
		}
		next = append(next, p)
	}
	if !found {
		return errors.New("未找到插件: " + id)
	}
	_ = os.Remove(filepath.Join(b.musicScriptsDir(), filepath.Base(id)+".js"))
	return b.saveMusicPluginsLocked(next)
}

func (b *Bridge) UpdateMusicPlugin(ctx context.Context, id string) (MusicPluginEntry, error) {
	plugins := b.ListMusicPlugins()
	var target *MusicPluginEntry
	for i := range plugins {
		if plugins[i].ID == id {
			target = &plugins[i]
			break
		}
	}
	if target == nil {
		return MusicPluginEntry{}, errors.New("未找到插件")
	}
	if target.SourceURL == "" {
		return MusicPluginEntry{}, errors.New("本地粘贴脚本无远程更新地址")
	}
	code, _, err := b.fetchRemoteMusicText(target.SourceURL)
	if err != nil {
		return MusicPluginEntry{}, err
	}
	return b.ImportMusicPluginFromScript(ctx, code, target.SourceURL, target.Subscription, target.PresetID, target.Protocol)
}

// TestMusicPlugin 真实执行插件验证（MusicFree 跑 search「晴天」；LX 跑网易云测试曲目 musicUrl）。
func (b *Bridge) TestMusicPlugin(ctx context.Context, id string) (bool, int64, string) {
	plugins := b.ListMusicPlugins()
	var target *MusicPluginEntry
	for i := range plugins {
		if plugins[i].ID == id {
			target = &plugins[i]
			break
		}
	}
	if target == nil {
		return false, 0, "插件不存在"
	}
	script, err := b.readMusicPluginScript(id)
	if err != nil {
		return false, 0, "读取脚本失败"
	}
	start := time.Now()
	var ok bool
	var errMsg string
	if target.Protocol == "musicfree" {
		res, rErr := b.runMusicJSAction(ctx, script, "musicfree", "search", map[string]any{
			"query": "晴天",
			"page":  1,
			"type":  "music",
		})
		if rErr != nil {
			errMsg = rErr.Error()
		} else if bVal, _ := res["ok"].(bool); bVal {
			arr, _ := res["data"].([]any)
			ok = len(arr) > 0
			if !ok {
				errMsg = "搜索返回空列表"
			}
		} else {
			errMsg = anyToString(res["error"])
		}
	} else {
		// LX 脚本测试：使用网易云经典曲目 ID（186016 晴天）验证 musicUrl 取流链路
		testPlatform := "wy"
		if len(target.Platforms) > 0 {
			hasWy := false
			for _, pf := range target.Platforms {
				if pf == "wy" {
					hasWy = true
					break
				}
			}
			if !hasWy {
				testPlatform = target.Platforms[0]
			}
		}
		res, rErr := b.runMusicJSAction(ctx, script, "lx", "musicUrl", map[string]any{
			"source":           testPlatform,
			"quality":          "320k",
			"qualityFallbacks": []string{"320k", "128k", "flac"},
			"songInfo": map[string]any{
				"id":      "186016",
				"songmid": "186016",
				"name":    "晴天",
				"singer":  "周杰伦",
			},
		})
		if rErr != nil {
			errMsg = rErr.Error()
		} else if bVal, _ := res["ok"].(bool); bVal && anyToString(res["url"]) != "" {
			ok = true
		} else {
			errMsg = anyToString(res["error"])
			if errMsg == "" {
				errMsg = "未返回有效音频直链"
			}
		}
	}
	ms := time.Since(start).Milliseconds()

	// 回写测活状态
	musicPluginMu.Lock()
	list := b.loadMusicPluginsLocked()
	for i := range list {
		if list[i].ID == id {
			okCopy := ok
			list[i].LastTestOK = &okCopy
			list[i].LastTestMs = ms
			list[i].LastTestErr = errMsg
			_ = b.saveMusicPluginsLocked(list)
			break
		}
	}
	musicPluginMu.Unlock()
	return ok, ms, errMsg
}

// ───────────────────────── 运行期调用已启用 LX / MusicFree 插件 ─────────────────────────

func mapSourceToLxCode(source string) string {
	switch strings.ToLower(strings.TrimSpace(source)) {
	case "netease", "wy", "163":
		return "wy"
	case "tencent", "qq", "qqmusic", "tx":
		return "tx"
	case "kugou", "kg":
		return "kg"
	case "kuwo", "kw":
		return "kw"
	case "migu", "mg":
		return "mg"
	default:
		return strings.ToLower(strings.TrimSpace(source))
	}
}

func mapQualityToLxFallbacks(br string) []string {
	switch strings.TrimSpace(br) {
	case "999", "hires", "jymaster", "flac24bit":
		return []string{"flac24bit", "hires", "flac", "320k", "128k"}
	case "740", "lossless", "flac":
		return []string{"flac", "flac24bit", "320k", "128k"}
	case "320", "exhigh", "320k":
		return []string{"320k", "128k"}
	default:
		return []string{"128k", "320k"}
	}
}

func mapQualityToMfFallbacks(br string) []string {
	switch strings.TrimSpace(br) {
	case "999", "740", "hires", "lossless", "flac", "flac24bit":
		return []string{"super", "high", "standard", "low"}
	case "320", "exhigh", "320k":
		return []string{"high", "standard", "low"}
	default:
		return []string{"standard", "low", "high"}
	}
}

func (b *Bridge) resolveAudioURLViaPlugins(ctx context.Context, trackID, source, br string) (string, string, string, bool) {
	plugins := b.ListMusicPlugins()
	if len(plugins) == 0 {
		return "", "", "", false
	}
	lxCode := mapSourceToLxCode(source)
	lxFallbacks := mapQualityToLxFallbacks(br)
	mfFallbacks := mapQualityToMfFallbacks(br)

	// 优先顺序：已启用的 LX 洛雪源 -> 已启用的 MusicFree 插件
	for _, p := range plugins {
		if !p.Enabled || p.Protocol != "lx" {
			continue
		}
		if len(p.Platforms) > 0 {
			matched := false
			for _, pf := range p.Platforms {
				if strings.EqualFold(pf, lxCode) {
					matched = true
					break
				}
			}
			if !matched {
				continue
			}
		}
		script, err := b.readMusicPluginScript(p.ID)
		if err != nil {
			continue
		}
		res, err := b.runMusicJSAction(ctx, script, "lx", "musicUrl", map[string]any{
			"source":           lxCode,
			"quality":          lxFallbacks[0],
			"qualityFallbacks": lxFallbacks,
			"songInfo": map[string]any{
				"id":          trackID,
				"songmid":     trackID,
				"hash":        trackID,
				"copyrightId": trackID,
				"strMediaMid": trackID,
			},
		})
		if err == nil {
			if ok, _ := res["ok"].(bool); ok {
				if u := anyToString(res["url"]); strings.HasPrefix(u, "http") {
					return u, anyToString(res["quality"]), p.Name, true
				}
			}
		}
	}

	// 若未命中 LX，尝试匹配来源平台的 MusicFree 插件
	for _, p := range plugins {
		if !p.Enabled || p.Protocol != "musicfree" {
			continue
		}
		if !musicFreePluginMatchesSource(p, source) {
			continue
		}
		script, err := b.readMusicPluginScript(p.ID)
		if err != nil {
			continue
		}
		res, err := b.runMusicJSAction(ctx, script, "musicfree", "getMediaSource", map[string]any{
			"quality":          mfFallbacks[0],
			"qualityFallbacks": mfFallbacks,
			"musicItem": map[string]any{
				"id":          trackID,
				"songmid":     trackID,
				"hash":        trackID,
				"copyrightId": trackID,
			},
		})
		if err == nil {
			if ok, _ := res["ok"].(bool); ok {
				if u := anyToString(res["url"]); strings.HasPrefix(u, "http") {
					return u, anyToString(res["quality"]), p.Name, true
				}
			}
		}
	}
	return "", "", "", false
}

func musicFreePluginMatchesSource(p MusicPluginEntry, source string) bool {
	s := strings.ToLower(strings.TrimSpace(source))
	if s == "" || s == "all" || s == p.ID {
		return true
	}
	hay := strings.ToLower(p.Name + " " + p.SourceURL + " " + p.Description)
	switch s {
	case "netease", "wy":
		return strings.Contains(hay, "网易") || strings.Contains(hay, "wy") || strings.Contains(hay, "xiaoyun") || strings.Contains(hay, "netease")
	case "tencent", "qq", "tx", "qqmusic":
		return strings.Contains(hay, "qq") || strings.Contains(hay, "tx") || strings.Contains(hay, "xiaoqiu") || strings.Contains(hay, "tencent")
	case "kugou", "kg":
		return strings.Contains(hay, "酷狗") || strings.Contains(hay, "kg") || strings.Contains(hay, "xiaogou") || strings.Contains(hay, "kugou")
	case "kuwo", "kw":
		return strings.Contains(hay, "酷我") || strings.Contains(hay, "kw") || strings.Contains(hay, "xiaowo") || strings.Contains(hay, "kuwo")
	case "migu", "mg":
		return strings.Contains(hay, "咪咕") || strings.Contains(hay, "mg") || strings.Contains(hay, "xiaomi") || strings.Contains(hay, "migu")
	default:
		return strings.Contains(hay, s)
	}
}

func inferSourceFromMusicFreePlugin(p MusicPluginEntry) string {
	hay := strings.ToLower(p.Name + " " + p.SourceURL)
	switch {
	case strings.Contains(hay, "网易") || strings.Contains(hay, "-wy") || strings.Contains(hay, "xiaoyun"):
		return "netease"
	case strings.Contains(hay, "qq") || strings.Contains(hay, "-tx") || strings.Contains(hay, "xiaoqiu"):
		return "tencent"
	case strings.Contains(hay, "酷狗") || strings.Contains(hay, "-kg") || strings.Contains(hay, "xiaogou"):
		return "kugou"
	case strings.Contains(hay, "酷我") || strings.Contains(hay, "-kw") || strings.Contains(hay, "xiaowo"):
		return "kuwo"
	case strings.Contains(hay, "咪咕") || strings.Contains(hay, "-mg") || strings.Contains(hay, "xiaomi"):
		return "migu"
	default:
		return p.ID
	}
}

func (b *Bridge) searchMusicViaMusicFreePlugins(ctx context.Context, query, source string, page int) []MusicOnlineTrack {
	plugins := b.ListMusicPlugins()
	var targets []MusicPluginEntry
	for _, p := range plugins {
		if !p.Enabled || p.Protocol != "musicfree" {
			continue
		}
		if musicFreePluginMatchesSource(p, source) {
			targets = append(targets, p)
		}
	}
	if len(targets) == 0 {
		return nil
	}
	if len(targets) > 4 {
		targets = targets[:4]
	}
	var wg sync.WaitGroup
	var mu sync.Mutex
	var out []MusicOnlineTrack
	for _, p := range targets {
		p := p
		wg.Add(1)
		go func() {
			defer wg.Done()
			script, err := b.readMusicPluginScript(p.ID)
			if err != nil {
				return
			}
			res, err := b.runMusicJSAction(ctx, script, "musicfree", "search", map[string]any{
				"query": query,
				"page":  page,
				"type":  "music",
			})
			if err != nil {
				return
			}
			if ok, _ := res["ok"].(bool); !ok {
				return
			}
			items, _ := res["data"].([]any)
			inferredSrc := inferSourceFromMusicFreePlugin(p)
			var local []MusicOnlineTrack
			for _, raw := range items {
				m, ok := raw.(map[string]any)
				if !ok {
					continue
				}
				id := anyToString(m["id"])
				if id == "" {
					id = anyToString(m["songmid"])
				}
				if id == "" {
					id = anyToString(m["hash"])
				}
				title := anyToString(m["title"])
				if title == "" {
					title = anyToString(m["name"])
				}
				if id == "" || title == "" {
					continue
				}
				artist := anyToString(m["artist"])
				album := anyToString(m["album"])
				cover := anyToString(m["artwork"])
				if cover == "" {
					cover = anyToString(m["coverUrl"])
				}
				var durMs int64
				if d, ok := m["duration"].(float64); ok && d > 0 {
					if d < 36000 {
						durMs = int64(d * 1000)
					} else {
						durMs = int64(d)
					}
				}
				local = append(local, MusicOnlineTrack{
					ID:       id,
					Title:    title,
					Artist:   artist,
					Artists:  splitArtists(artist),
					Album:    album,
					Source:   inferredSrc,
					PluginID: p.ID,
					PicID:    id,
					UrlID:    id,
					LyricID:  id,
					CoverURL: cover,
					Duration: durMs,
				})
			}
			if len(local) > 0 {
				mu.Lock()
				out = append(out, local...)
				mu.Unlock()
			}
		}()
	}
	wg.Wait()
	return out
}
