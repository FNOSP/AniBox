// Package bridge —— webrs_catalog.go：Kazumi 番剧规则在线目录与苹果CMS 在线采集源目录。
//
// 1:1 对齐桌面 Rust src-tauri/src/webrs/catalog.rs：
//   · 番剧规则目录：Predidit/KazumiRules（raw.githubusercontent.com 优先，失败回退 raw.gitcode.com 镜像）；
//   · 苹果CMS 采集源目录：FNOSP/AniBox/docs/maccms-catalog/index.json（raw 直连优先，失败回退 jsDelivr CDN）；
//   · 内存 + 落盘（$TRIM_PKGVAR/webrs/）6 小时 TTL 缓存，force=true 跳过缓存强制刷新；
//   · 分段整数版本比对（remoteIsNewer），支持单条安装、单条更新与可更新清单检查。
package bridge

import (
	"encoding/json"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	webrsCatalogBase       = "https://raw.githubusercontent.com/Predidit/KazumiRules/main/"
	webrsCatalogMirror     = "https://raw.gitcode.com/gh_mirrors/ka/KazumiRules/raw/main/"
	webrsMaccmsCatalogBase = "https://raw.githubusercontent.com/FNOSP/AniBox/main/docs/maccms-catalog/"
	webrsMaccmsCatalogCDN  = "https://cdn.jsdelivr.net/gh/FNOSP/AniBox@main/docs/maccms-catalog/"
	webrsCatalogTTLSec     = 6 * 3600
)

type webrsCatalogItem struct {
	Name               string `json:"name"`
	Version            string `json:"version"`
	UseNativePlayer    bool   `json:"useNativePlayer,omitempty"`
	Author             string `json:"author,omitempty"`
	LastUpdate         int64  `json:"lastUpdate,omitempty"`
	AntiCrawlerEnabled bool   `json:"antiCrawlerEnabled,omitempty"`
}

type webrsMaccmsCatalogItem struct {
	Name    string `json:"name"`
	Version string `json:"version"`
	API     string `json:"api"`
	Referer string `json:"referer,omitempty"`
}

var (
	webrsCatMemMu     sync.Mutex
	webrsCatMemAt     int64
	webrsCatMemItems  []webrsCatalogItem
	webrsMacMemMu     sync.Mutex
	webrsMacMemAt     int64
	webrsMacMemItems  []webrsMaccmsCatalogItem
)

func webrsRemoteIsNewer(local, remote string) bool {
	l := strings.TrimSpace(local)
	r := strings.TrimSpace(remote)
	ls := strings.Split(l, ".")
	rs := strings.Split(r, ".")
	n := len(ls)
	if len(rs) > n {
		n = len(rs)
	}
	for i := 0; i < n; i++ {
		var a, b int64
		var err error
		if i < len(ls) {
			a, err = strconv.ParseInt(strings.TrimSpace(ls[i]), 10, 64)
			if err != nil {
				return l != r
			}
		}
		if i < len(rs) {
			b, err = strconv.ParseInt(strings.TrimSpace(rs[i]), 10, 64)
			if err != nil {
				return l != r
			}
		}
		if b > a {
			return true
		}
		if b < a {
			return false
		}
	}
	return false
}

func fetchWebrsCatalogFile(relPath string) (string, error) {
	lastErr := "未知错误"
	for _, base := range []string{webrsCatalogBase, webrsCatalogMirror} {
		u := base + relPath
		resp, err := webrsFetchText(u, webrsUAPool[0], "")
		if err != nil {
			lastErr = err.Error()
			continue
		}
		if resp.Status >= 200 && resp.Status < 300 {
			return resp.Body, nil
		}
		lastErr = fmt.Sprintf("HTTP %d（%s）", resp.Status, u)
	}
	return "", fmt.Errorf("规则目录拉取失败（直连与镜像均不可用）：%s", lastErr)
}

func (b *Bridge) webrsKazumiCatalogItems(force bool) ([]webrsCatalogItem, error) {
	now := time.Now().Unix()
	cachePath := filepath.Join(b.webrsRootDir(), "webrs-catalog.json")
	if !force {
		webrsCatMemMu.Lock()
		if len(webrsCatMemItems) > 0 && now-webrsCatMemAt < webrsCatalogTTLSec {
			cp := append([]webrsCatalogItem(nil), webrsCatMemItems...)
			webrsCatMemMu.Unlock()
			return cp, nil
		}
		webrsCatMemMu.Unlock()

		if raw, err := os.ReadFile(cachePath); err == nil {
			var disk struct {
				FetchedAt int64              `json:"fetchedAt"`
				Items     []webrsCatalogItem `json:"items"`
			}
			if json.Unmarshal(raw, &disk) == nil && len(disk.Items) > 0 && now-disk.FetchedAt < webrsCatalogTTLSec {
				webrsCatMemMu.Lock()
				webrsCatMemAt = disk.FetchedAt
				webrsCatMemItems = append([]webrsCatalogItem(nil), disk.Items...)
				webrsCatMemMu.Unlock()
				return disk.Items, nil
			}
		}
	}

	text, err := fetchWebrsCatalogFile("index.json")
	if err != nil {
		return nil, err
	}
	var rawArr []json.RawMessage
	if err := json.Unmarshal([]byte(strings.TrimSpace(text)), &rawArr); err != nil {
		return nil, fmt.Errorf("目录不是合法 JSON 数组: %w", err)
	}
	items := make([]webrsCatalogItem, 0, len(rawArr))
	for _, elem := range rawArr {
		var it webrsCatalogItem
		if json.Unmarshal(elem, &it) == nil && strings.TrimSpace(it.Name) != "" {
			items = append(items, it)
		}
	}
	if len(rawArr) > 0 && len(items) == 0 {
		return nil, fmt.Errorf("规则目录里没有可用条目")
	}

	webrsCatMemMu.Lock()
	webrsCatMemAt = now
	webrsCatMemItems = append([]webrsCatalogItem(nil), items...)
	webrsCatMemMu.Unlock()

	if data, err := json.Marshal(map[string]any{"fetchedAt": now, "items": items}); err == nil {
		_ = os.WriteFile(cachePath, data, 0o644)
	}
	return items, nil
}

func (b *Bridge) webrsCmdCatalog(a map[string]any) (any, error) {
	force, _ := a["force"].(bool)
	items, err := b.webrsKazumiCatalogItems(force)
	if err != nil {
		return nil, err
	}
	return map[string]any{"items": items}, nil
}

func (b *Bridge) webrsFetchAndWriteRule(rawName string, overwrite bool) (any, error) {
	name, err := webrsSafeRuleName(rawName)
	if err != nil {
		return nil, err
	}
	text, err := fetchWebrsCatalogFile(name + ".json")
	if err != nil {
		return nil, err
	}
	var rawObj map[string]any
	if err := json.Unmarshal([]byte(strings.TrimSpace(text)), &rawObj); err != nil {
		return nil, fmt.Errorf("规则不是合法 JSON: %w", err)
	}
	remoteName := strings.TrimSpace(strOf(rawObj["name"]))
	if remoteName == "" {
		return nil, fmt.Errorf("规则缺少 name 字段")
	}
	if !strings.EqualFold(remoteName, name) {
		return nil, fmt.Errorf("下载的规则名「%s」与请求的「%s」不一致", remoteName, name)
	}
	var rule WebrsRule
	if err := json.Unmarshal([]byte(strings.TrimSpace(text)), &rule); err != nil {
		return nil, fmt.Errorf("规则字段不合法: %w", err)
	}
	p := filepath.Join(b.webrsRulesDir(), name+".json")
	if !overwrite {
		if _, err := os.Stat(p); err == nil {
			return nil, fmt.Errorf("规则「%s」已存在，请改用更新", name)
		}
	}
	pretty, err := json.MarshalIndent(rawObj, "", "  ")
	if err != nil {
		return nil, err
	}
	if err := os.WriteFile(p, pretty, 0o644); err != nil {
		return nil, fmt.Errorf("写入规则失败: %w", err)
	}
	return map[string]any{"name": name, "version": rule.Version}, nil
}

func (b *Bridge) webrsCmdInstallRule(a map[string]any) (any, error) {
	return b.webrsFetchAndWriteRule(strOf(a["name"]), false)
}

func (b *Bridge) webrsCmdUpdateRule(a map[string]any) (any, error) {
	return b.webrsFetchAndWriteRule(strOf(a["name"]), true)
}

func (b *Bridge) webrsCmdCheckUpdates() (any, error) {
	items, err := b.webrsKazumiCatalogItems(false)
	if err != nil {
		return nil, err
	}
	local, err := b.loadWebrsRules()
	if err != nil {
		return nil, err
	}
	localVer := make(map[string]string, len(local))
	for _, r := range local {
		localVer[strings.ToLower(r.Name)] = r.Version
	}
	out := make([]map[string]any, 0)
	for _, it := range items {
		if lv, ok := localVer[strings.ToLower(it.Name)]; ok && webrsRemoteIsNewer(lv, it.Version) {
			out = append(out, map[string]any{
				"name":          it.Name,
				"localVersion":  lv,
				"remoteVersion": it.Version,
			})
		}
	}
	return map[string]any{"items": out}, nil
}

// ───────────────────────── 苹果CMS 在线采集源目录 ─────────────────────────

func fetchWebrsMaccmsIndex() (string, error) {
	lastErr := "未知错误"
	for _, base := range []string{webrsMaccmsCatalogBase, webrsMaccmsCatalogCDN} {
		u := base + "index.json"
		resp, err := webrsFetchText(u, webrsUAPool[0], "")
		if err != nil {
			lastErr = err.Error()
			continue
		}
		if resp.Status >= 200 && resp.Status < 300 {
			return resp.Body, nil
		}
		lastErr = fmt.Sprintf("HTTP %d（%s）", resp.Status, u)
	}
	return "", fmt.Errorf("采集源目录拉取失败（直连与 CDN 均不可用）：%s", lastErr)
}

func (b *Bridge) webrsMaccmsCatalogItems(force bool) ([]webrsMaccmsCatalogItem, error) {
	now := time.Now().Unix()
	cachePath := filepath.Join(b.webrsRootDir(), "webrs-maccms-catalog.json")
	if !force {
		webrsMacMemMu.Lock()
		if len(webrsMacMemItems) > 0 && now-webrsMacMemAt < webrsCatalogTTLSec {
			cp := append([]webrsMaccmsCatalogItem(nil), webrsMacMemItems...)
			webrsMacMemMu.Unlock()
			return cp, nil
		}
		webrsMacMemMu.Unlock()

		if raw, err := os.ReadFile(cachePath); err == nil {
			var disk struct {
				FetchedAt int64                    `json:"fetchedAt"`
				Items     []webrsMaccmsCatalogItem `json:"items"`
			}
			if json.Unmarshal(raw, &disk) == nil && len(disk.Items) > 0 && now-disk.FetchedAt < webrsCatalogTTLSec {
				webrsMacMemMu.Lock()
				webrsMacMemAt = disk.FetchedAt
				webrsMacMemItems = append([]webrsMaccmsCatalogItem(nil), disk.Items...)
				webrsMacMemMu.Unlock()
				return disk.Items, nil
			}
		}
	}

	text, err := fetchWebrsMaccmsIndex()
	if err != nil {
		return nil, err
	}
	var rawArr []json.RawMessage
	if err := json.Unmarshal([]byte(strings.TrimSpace(text)), &rawArr); err != nil {
		return nil, fmt.Errorf("采集源目录不是合法 JSON 数组: %w", err)
	}
	items := make([]webrsMaccmsCatalogItem, 0, len(rawArr))
	for _, elem := range rawArr {
		var it webrsMaccmsCatalogItem
		if json.Unmarshal(elem, &it) == nil && strings.TrimSpace(it.Name) != "" && strings.HasPrefix(strings.TrimSpace(it.API), "http") {
			items = append(items, it)
		}
	}
	if len(rawArr) > 0 && len(items) == 0 {
		return nil, fmt.Errorf("采集源目录里没有可用条目")
	}

	webrsMacMemMu.Lock()
	webrsMacMemAt = now
	webrsMacMemItems = append([]webrsMaccmsCatalogItem(nil), items...)
	webrsMacMemMu.Unlock()

	if data, err := json.Marshal(map[string]any{"fetchedAt": now, "items": items}); err == nil {
		_ = os.WriteFile(cachePath, data, 0o644)
	}
	return items, nil
}

func buildMaccmsRuleMap(name, version, api, referer string) map[string]any {
	base := ""
	if u, err := url.Parse(strings.TrimSpace(api)); err == nil && u.Scheme != "" && u.Host != "" {
		base = u.Scheme + "://" + u.Host
	}
	if strings.TrimSpace(version) == "" {
		version = "1.0.0"
	}
	return map[string]any{
		"name":       strings.TrimSpace(name),
		"version":    strings.TrimSpace(version),
		"baseURL":    base,
		"referer":    strings.TrimSpace(referer),
		"searchMode": "api",
		"searchApiConfig": map[string]any{
			"request": map[string]any{
				"method": "GET",
				"url":    strings.TrimSpace(api),
				"query":  map[string]any{"ac": "videolist", "wd": "@keyword"},
			},
			"listPath":   "$.list[*]",
			"namePath":   "$.vod_name",
			"sourcePath": "$.vod_id",
		},
		"chapterMode": "api",
		"chapterApiConfig": map[string]any{
			"request": map[string]any{
				"method": "GET",
				"url":    strings.TrimSpace(api),
				"query":  map[string]any{"ac": "detail", "ids": "@source"},
			},
			"format":           "delimited",
			"roadNamesPath":    "$.list[*].vod_play_from",
			"roadEpisodesPath": "$.list[*].vod_play_url",
		},
	}
}

func (b *Bridge) webrsCmdMaccmsCatalog(a map[string]any) (any, error) {
	force, _ := a["force"].(bool)
	items, err := b.webrsMaccmsCatalogItems(force)
	if err != nil {
		return nil, err
	}
	rules, _ := b.loadWebrsRules()
	out := make([]map[string]any, 0, len(items))
	for _, it := range items {
		localVer := ""
		installed := false
		for _, r := range rules {
			if r.Name == strings.TrimSpace(it.Name) {
				installed = true
				localVer = strings.TrimSpace(r.Version)
				break
			}
		}
		updatable := installed && webrsRemoteIsNewer(localVer, strings.TrimSpace(it.Version))
		out = append(out, map[string]any{
			"name":         it.Name,
			"version":      it.Version,
			"api":          it.API,
			"installed":    installed,
			"localVersion": localVer,
			"updatable":    updatable,
		})
	}
	return map[string]any{"items": out}, nil
}

func (b *Bridge) webrsCmdMaccmsInstall(a map[string]any) (any, error) {
	target := strings.TrimSpace(strOf(a["name"]))
	items, err := b.webrsMaccmsCatalogItems(false)
	if err != nil {
		return nil, err
	}
	var picked *webrsMaccmsCatalogItem
	for i := range items {
		if strings.TrimSpace(items[i].Name) == target {
			picked = &items[i]
			break
		}
	}
	if picked == nil {
		return nil, fmt.Errorf("目录里没有「%s」", target)
	}
	safe, err := webrsSafeRuleName(picked.Name)
	if err != nil {
		return nil, err
	}
	ruleMap := buildMaccmsRuleMap(picked.Name, picked.Version, picked.API, picked.Referer)
	data, err := json.MarshalIndent(ruleMap, "", "  ")
	if err != nil {
		return nil, err
	}
	if err := os.WriteFile(filepath.Join(b.webrsMaccmsDir(), safe+".json"), data, 0o644); err != nil {
		return nil, fmt.Errorf("写入采集源失败: %w", err)
	}
	return map[string]any{"name": picked.Name, "version": picked.Version}, nil
}
