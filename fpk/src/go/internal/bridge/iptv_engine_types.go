// Package bridge —— iptv_engine_types.go：内置 IPTV 直播源聚合与测速引擎数据模型、持久化与预设模板。
//
// 职责：
//   1. 定义引擎配置（每日定时更新、测活测速、IPv4/IPv6 策略、频道归一、过滤规则、代理与中转）与运行快照结构。
//   2. 将配置与清洗后的有效频道快照持久化在 $TRIM_PKGVAR/iptv/ 下，覆盖升级不丢配置与缓存。
//   3. 提供社区公开源与本地 Docker 源快捷导入模板（不硬编码私有地址）。
package bridge

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"time"

	"fntvplus/internal/mirror"
)

// IptvSourceItem 单条上游直播订阅源配置与最近抓取状态。
type IptvSourceItem struct {
	ID            string `json:"id"`
	Name          string `json:"name"`
	URL           string `json:"url"`
	Enabled       bool   `json:"enabled"`
	Format        string `json:"format,omitempty"`      // "auto" | "m3u" | "txt" | "json"
	IPType        string `json:"ipType,omitempty"`      // "all" | "ipv4" | "ipv6"
	Kind          string `json:"kind,omitempty"`        // "tv" | "radio" | "mixed"
	UseProxy      bool   `json:"useProxy,omitempty"`    // 是否经代理拉取该订阅源
	UserAgent     string `json:"userAgent,omitempty"`   // 自定义 User-Agent
	Referer       string `json:"referer,omitempty"`     // 自定义 Referer
	GroupPrefix   string `json:"groupPrefix,omitempty"` // 可选分组前缀（如 "4K体育-"）
	Priority      int    `json:"priority"`              // 数字越小优先级越高
	BuiltinKey    string `json:"builtinKey,omitempty"`  // 来自预设模板时的标识
	LastFetchAt   int64  `json:"lastFetchAt,omitempty"`
	LastStatus    string `json:"lastStatus,omitempty"` // "ok" | "error" | ""
	LastCount     int    `json:"lastCount,omitempty"`
	LastError     string `json:"lastError,omitempty"`
	LastLatencyMs int64  `json:"lastLatencyMs,omitempty"`
}

// IptvProxyConfig IPTV 引擎独立网络代理配置（可一键复用内置弹幕引擎代理）。
type IptvProxyConfig struct {
	Enabled          bool   `json:"enabled"`
	FollowDanmuProxy bool   `json:"followDanmuProxy"` // true 时优先复用弹幕引擎配置的正向代理
	Server           string `json:"server"`           // http(s):// 或 socks5(h)://
	Mode             string `json:"mode"`             // "selected"（仅勾选走代理的源） | "all"（全部源走代理）
}

// IptvEngineConfig 内置 IPTV 引擎全量可调配置。
type IptvEngineConfig struct {
	Enabled            bool             `json:"enabled"`
	Token              string           `json:"token"`              // 可选公开订阅访问令牌（留空则免令牌）
	ScheduleEnabled    bool             `json:"scheduleEnabled"`    // 是否开启自动动态更新
	UpdateMode         string           `json:"updateMode"`         // "daily"（每日定时）| "interval"（按小时周期）
	DailyHour          int              `json:"dailyHour"`          // 0-23，默认 4
	DailyMinute        int              `json:"dailyMinute"`        // 0-59，默认 30
	IntervalHours      int              `json:"intervalHours"`      // 1-168，默认 24
	ProbeEnabled       bool             `json:"probeEnabled"`       // 拉取后自动并发测活测速并剔除死链
	ProbeConcurrency   int              `json:"probeConcurrency"`   // 2-32，默认 10
	ProbeTimeoutSec    int              `json:"probeTimeoutSec"`    // 2-15，默认 5
	ProbeKeepUnchecked bool             `json:"probeKeepUnchecked"` // 全部不可用时保留首条兜底
	MaxLinesPerChannel int              `json:"maxLinesPerChannel"` // 单频道保留最多线路数 1-10，默认 4
	IPPreference       string           `json:"ipPreference"`       // "auto" | "ipv4" | "ipv6"
	ExcludeIPv6        bool             `json:"excludeIPv6"`        // 剔除 IPv6 线路（无 IPv6 宽带建议开启）
	ExcludeIPv4        bool             `json:"excludeIPv4"`        // 剔除 IPv4 线路
	MergeSameChannel   bool             `json:"mergeSameChannel"`   // 智能频道别名归一并合并多线路
	RelayMode          string           `json:"relayMode"`          // "direct" | "web_only" | "all"
	EPGUrls            []string         `json:"epgUrls"`            // 自定义 EPG XML 地址（支持 .xml / .xml.gz）
	IncludeKeywords    []string         `json:"includeKeywords"`    // 仅保留命中关键字的频道（留空不过滤）
	ExcludeKeywords    []string         `json:"excludeKeywords"`    // 屏蔽命中关键字的频道
	HiddenGroups       []string         `json:"hiddenGroups"`       // 隐藏的分组名
	PinnedGroups       []string         `json:"pinnedGroups"`       // 置顶排序的分组名
	Proxy              IptvProxyConfig  `json:"proxy"`
	Sources            []IptvSourceItem `json:"sources"`
}

// IptvStreamLine 频道下的一条具体直播线路及测活元数据。
type IptvStreamLine struct {
	URL        string  `json:"url"`
	SourceID   string  `json:"sourceId,omitempty"`
	SourceName string  `json:"sourceName,omitempty"`
	UserAgent  string  `json:"userAgent,omitempty"`
	Referer    string  `json:"referer,omitempty"`
	IPv6       bool    `json:"ipv6,omitempty"`
	Alive      bool    `json:"alive"`
	Checked    bool    `json:"checked"`
	LatencyMs  int64   `json:"latencyMs,omitempty"`
	SpeedBps   float64 `json:"speedBps,omitempty"`
	Error      string  `json:"error,omitempty"`
}

// IptvChannelEntry 聚合清洗后的单个电视频道或 FM 广播电台。
type IptvChannelEntry struct {
	ID       string           `json:"id"`
	Name     string           `json:"name"`
	NormKey  string           `json:"normKey"`
	Group    string           `json:"group"`
	Kind     string           `json:"kind"` // "tv" | "radio"
	Logo     string           `json:"logo,omitempty"`
	TvgID    string           `json:"tvgId,omitempty"`
	TvgName  string           `json:"tvgName,omitempty"`
	Catchup  string           `json:"catchup,omitempty"`
	Lines    []IptvStreamLine `json:"lines"`
}

// IptvGroupSnapshot 分组频道快照。
type IptvGroupSnapshot struct {
	Name     string             `json:"name"`
	Kind     string             `json:"kind"` // "tv" | "radio"
	Channels []IptvChannelEntry `json:"channels"`
}

// IptvSnapshotStats 最近一次清洗测速统计。
type IptvSnapshotStats struct {
	SourcesTotal   int `json:"sourcesTotal"`
	SourcesOK      int `json:"sourcesOk"`
	GroupsCount    int `json:"groupsCount"`
	ChannelsCount  int `json:"channelsCount"`
	RadioCount     int `json:"radioCount"`
	TotalLines     int `json:"totalLines"`
	AliveLines     int `json:"aliveLines"`
	DeadFiltered   int `json:"deadFiltered"`
	MultiLineCount int `json:"multiLineCount"`
	DurationMs     int64 `json:"durationMs"`
}

// IptvEngineSnapshot 持久化到磁盘的可用频道全量快照。
type IptvEngineSnapshot struct {
	UpdatedAt int64               `json:"updatedAt"`
	Trigger   string              `json:"trigger"` // "manual" | "schedule" | "startup"
	EPGUrls   []string            `json:"epgUrls,omitempty"`
	Groups    []IptvGroupSnapshot `json:"groups"`
	Stats     IptvSnapshotStats   `json:"stats"`
}

// IptvSyncProgress 同步与测活实时进度，供前端进度条轮询展示。
type IptvSyncProgress struct {
	Running      bool   `json:"running"`
	Phase        string `json:"phase"` // "idle" | "fetching" | "merging" | "probing" | "saving"
	Trigger      string `json:"trigger,omitempty"`
	StartedAt    int64  `json:"startedAt,omitempty"`
	SourcesDone  int    `json:"sourcesDone"`
	SourcesTotal int    `json:"sourcesTotal"`
	LinesChecked int    `json:"linesChecked"`
	LinesTotal   int    `json:"linesTotal"`
	AliveLines   int    `json:"aliveLines"`
	DeadLines    int    `json:"deadLines"`
	Message      string `json:"message,omitempty"`
}

// IptvEngineStatus 引擎总览运行态响应。
type IptvEngineStatus struct {
	Enabled       bool              `json:"enabled"`
	HasToken      bool              `json:"hasToken"`
	ScheduleText  string            `json:"scheduleText"`
	NextRunAt     int64             `json:"nextRunAt,omitempty"`
	LastUpdatedAt int64             `json:"lastUpdatedAt,omitempty"`
	LastTrigger   string            `json:"lastTrigger,omitempty"`
	LastError     string            `json:"lastError,omitempty"`
	HasSnapshot   bool              `json:"hasSnapshot"`
	Stats         IptvSnapshotStats `json:"stats"`
	Progress      IptvSyncProgress  `json:"progress"`
	SourcesCount  int               `json:"sourcesCount"`
	EnabledCount  int               `json:"enabledCount"`
	ProxyActive   bool              `json:"proxyActive"`
	ProxyLabel    string            `json:"proxyLabel"`
	FfmpegReady   bool              `json:"ffmpegReady"`
}

// IptvPresetTemplate 一键导入的公开推荐订阅源或本地 Docker 容器模板。
type IptvPresetTemplate struct {
	Key         string `json:"key"`
	Name        string `json:"name"`
	Category    string `json:"category"` // "china" | "radio" | "global" | "docker"
	URL         string `json:"url"`
	Format      string `json:"format"`
	IPType      string `json:"ipType"`
	Kind        string `json:"kind"`
	UseProxy    bool   `json:"useProxy"`
	Description string `json:"description"`
}

// BuiltinIptvPresets 返回推荐公开订阅源与本地 Docker 源快捷导入模板。
func BuiltinIptvPresets() []IptvPresetTemplate {
	out := make([]IptvPresetTemplate, 0, 12)
	if mirror.HasOfficialServiceAccess() {
		out = append(out, IptvPresetTemplate{
			Key:         "anibox_official",
			Name:        "AniBox 官方聚合源",
			Category:    "china",
			URL:         iptvDefaultSource,
			Format:      "m3u",
			IPType:      "all",
			Kind:        "tv",
			UseProxy:    false,
			Description: "官方定时托管的国内主流频道快照（直连高速）",
		})
	}
	out = append(out,
		IptvPresetTemplate{
			Key:         "yuechan_live",
			Name:        "YueChan 国内主流 IPTV（IPv4/IPv6）",
			Category:    "china",
			URL:         "https://testingcf.jsdelivr.net/gh/YueChan/Live@main/IPTV.m3u",
			Format:      "m3u",
			IPType:      "all",
			Kind:        "tv",
			UseProxy:    false,
			Description: "涵盖央视、卫视、地方台及常见特色频道，jsDelivr 加速直连",
		},
		IptvPresetTemplate{
			Key:         "yang_gather",
			Name:        "YanG-1989 聚合直播源（含 4K 与特色台）",
			Category:    "china",
			URL:         "https://raw.githubusercontent.com/YanG-1989/m3u/main/Gather.m3u",
			Format:      "m3u",
			IPType:      "all",
			Kind:        "tv",
			UseProxy:    true,
			Description: "dongyubin/IPTV 推荐的综合聚合 M3U，含央视/卫视/港澳台/电影动漫",
		},
		IptvPresetTemplate{
			Key:         "fanmingming_ipv6",
			Name:        "范明明 IPv6 高清源（含央视/卫视）",
			Category:    "china",
			URL:         "https://raw.githubusercontent.com/fanmingming/live/main/tv/m3u/ipv6.m3u",
			Format:      "m3u",
			IPType:      "ipv6",
			Kind:        "tv",
			UseProxy:    true,
			Description: "家庭宽带具备 IPv6 时极高稳定度，自带完整台标与 EPG",
		},
		IptvPresetTemplate{
			Key:         "fanmingming_radio",
			Name:        "国内 FM 广播电台（范明明 Radio）",
			Category:    "radio",
			URL:         "https://raw.githubusercontent.com/fanmingming/live/main/radio/m3u/index.m3u",
			Format:      "m3u",
			IPType:      "all",
			Kind:        "radio",
			UseProxy:    true,
			Description: "中央人民广播电台、中国国际广播及全国各省市 FM 交通/音乐广播",
		},
		IptvPresetTemplate{
			Key:         "whpsky_chinatv",
			Name:        "ChinaTV 国内频道精选",
			Category:    "china",
			URL:         "https://testingcf.jsdelivr.net/gh/whpsky/iptv@main/chinatv.m3u",
			Format:      "m3u",
			IPType:      "all",
			Kind:        "tv",
			UseProxy:    false,
			Description: "精简央视与省级卫视，适合做快速主备源",
		},
		IptvPresetTemplate{
			Key:         "iptv_org_cn",
			Name:        "iptv-org 中文公开台（全球开源）",
			Category:    "global",
			URL:         "https://iptv-org.github.io/iptv/languages/zho.m3u",
			Format:      "m3u",
			IPType:      "all",
			Kind:        "tv",
			UseProxy:    true,
			Description: "全球最大开源合法公开台项目中文频道合集",
		},
		IptvPresetTemplate{
			Key:         "docker_uhdiptv",
			Name:        "本地 Docker：uhdiptv 4K 赛事源",
			Category:    "docker",
			URL:         "http://127.0.0.1:38766/4kfifa.m3u",
			Format:      "m3u",
			IPType:      "ipv4",
			Kind:        "tv",
			UseProxy:    false,
			Description: "飞牛 Docker 运行 iptvtop/uhdiptv:latest（38766:8766）后即可直连接入",
		},
		IptvPresetTemplate{
			Key:         "docker_guovin_iptv_api",
			Name:        "本地 Docker：Guovin/iptv-api",
			Category:    "docker",
			URL:         "http://127.0.0.1:8000/m3u",
			Format:      "m3u",
			IPType:      "all",
			Kind:        "tv",
			UseProxy:    false,
			Description: "在飞牛 Docker 独立运行 Guovin/iptv-api 后接入其清洗结果",
		},
	)
	return out
}

// DefaultIptvEngineConfig 生成默认配置。
func DefaultIptvEngineConfig() IptvEngineConfig {
	sources := make([]IptvSourceItem, 0, 3)
	if mirror.HasOfficialServiceAccess() {
		sources = append(sources, IptvSourceItem{
			ID:         "src_anibox_official",
			Name:       "AniBox 官方聚合源",
			URL:        iptvDefaultSource,
			Enabled:    true,
			Format:     "m3u",
			IPType:     "all",
			Kind:       "tv",
			Priority:   10,
			BuiltinKey: "anibox_official",
		})
	}
	sources = append(sources,
		IptvSourceItem{
			ID:         "src_yuechan_live",
			Name:       "YueChan 国内主流 IPTV",
			URL:        "https://testingcf.jsdelivr.net/gh/YueChan/Live@main/IPTV.m3u",
			Enabled:    true,
			Format:     "m3u",
			IPType:     "all",
			Kind:       "tv",
			Priority:   20,
			BuiltinKey: "yuechan_live",
		},
		IptvSourceItem{
			ID:         "src_fanmingming_radio",
			Name:       "国内 FM 广播电台",
			URL:        "https://raw.githubusercontent.com/fanmingming/live/main/radio/m3u/index.m3u",
			Enabled:    false,
			Format:     "m3u",
			IPType:     "all",
			Kind:       "radio",
			UseProxy:   true,
			Priority:   30,
			BuiltinKey: "fanmingming_radio",
		},
	)
	return IptvEngineConfig{
		Enabled:            true,
		Token:              "",
		ScheduleEnabled:    true,
		UpdateMode:         "daily",
		DailyHour:          4,
		DailyMinute:        30,
		IntervalHours:      24,
		ProbeEnabled:       true,
		ProbeConcurrency:   10,
		ProbeTimeoutSec:    5,
		ProbeKeepUnchecked: true,
		MaxLinesPerChannel: 4,
		IPPreference:       "ipv4",
		ExcludeIPv6:        false,
		ExcludeIPv4:        false,
		MergeSameChannel:   true,
		RelayMode:          "web_only",
		EPGUrls:            []string{"https://epg.112114.xyz/pp.xml"},
		IncludeKeywords:    []string{},
		ExcludeKeywords:    []string{},
		HiddenGroups:       []string{},
		PinnedGroups:       []string{"央视频道", "卫视频道", "体育频道", "港澳台", "电影动漫", "FM 广播电台"},
		Proxy: IptvProxyConfig{
			Enabled:          false,
			FollowDanmuProxy: true,
			Server:           "",
			Mode:             "selected",
		},
		Sources: sources,
	}
}

// sanitizeIptvEngineConfig 对配置值做范围与格式清洗，防止非法边界值导致调度或并发异常。
func sanitizeIptvEngineConfig(cfg IptvEngineConfig) IptvEngineConfig {
	cfg.Token = strings.TrimSpace(cfg.Token)
	if cfg.UpdateMode != "interval" {
		cfg.UpdateMode = "daily"
	}
	if cfg.DailyHour < 0 || cfg.DailyHour > 23 {
		cfg.DailyHour = 4
	}
	if cfg.DailyMinute < 0 || cfg.DailyMinute > 59 {
		cfg.DailyMinute = 30
	}
	if cfg.IntervalHours < 1 {
		cfg.IntervalHours = 1
	} else if cfg.IntervalHours > 168 {
		cfg.IntervalHours = 168
	}
	if cfg.ProbeConcurrency < 2 {
		cfg.ProbeConcurrency = 2
	} else if cfg.ProbeConcurrency > 32 {
		cfg.ProbeConcurrency = 32
	}
	if cfg.ProbeTimeoutSec < 2 {
		cfg.ProbeTimeoutSec = 2
	} else if cfg.ProbeTimeoutSec > 15 {
		cfg.ProbeTimeoutSec = 15
	}
	if cfg.MaxLinesPerChannel < 1 {
		cfg.MaxLinesPerChannel = 1
	} else if cfg.MaxLinesPerChannel > 10 {
		cfg.MaxLinesPerChannel = 10
	}
	switch cfg.IPPreference {
	case "ipv4", "ipv6", "auto":
	default:
		cfg.IPPreference = "auto"
	}
	switch cfg.RelayMode {
	case "direct", "web_only", "all":
	default:
		cfg.RelayMode = "web_only"
	}
	if cfg.Proxy.Mode != "all" {
		cfg.Proxy.Mode = "selected"
	}
	cfg.Proxy.Server = strings.TrimSpace(cfg.Proxy.Server)

	cleanStrSlice := func(in []string) []string {
		seen := make(map[string]bool)
		out := make([]string, 0, len(in))
		for _, item := range in {
			t := strings.TrimSpace(item)
			if t == "" || seen[t] {
				continue
			}
			seen[t] = true
			out = append(out, t)
		}
		return out
	}
	cfg.EPGUrls = cleanStrSlice(cfg.EPGUrls)
	cfg.IncludeKeywords = cleanStrSlice(cfg.IncludeKeywords)
	cfg.ExcludeKeywords = cleanStrSlice(cfg.ExcludeKeywords)
	cfg.HiddenGroups = cleanStrSlice(cfg.HiddenGroups)
	cfg.PinnedGroups = cleanStrSlice(cfg.PinnedGroups)

	cleanSources := make([]IptvSourceItem, 0, len(cfg.Sources))
	seenID := make(map[string]bool)
	for idx, src := range cfg.Sources {
		src.URL = strings.TrimSpace(src.URL)
		if src.URL == "" {
			continue
		}
		if !strings.Contains(src.URL, "://") {
			src.URL = "http://" + src.URL
		}
		src.ID = strings.TrimSpace(src.ID)
		if src.ID == "" || seenID[src.ID] {
			src.ID = newIptvSourceID()
		}
		seenID[src.ID] = true
		src.Name = strings.TrimSpace(src.Name)
		if src.Name == "" {
			src.Name = "直播源 " + string(rune('1'+idx%9))
		}
		switch src.Format {
		case "m3u", "txt", "json":
		default:
			src.Format = "auto"
		}
		switch src.IPType {
		case "ipv4", "ipv6":
		default:
			src.IPType = "all"
		}
		switch src.Kind {
		case "tv", "radio", "mixed":
		default:
			src.Kind = "tv"
		}
		if src.Priority <= 0 {
			src.Priority = (idx + 1) * 10
		}
		src.UserAgent = strings.TrimSpace(src.UserAgent)
		src.Referer = strings.TrimSpace(src.Referer)
		src.GroupPrefix = strings.TrimSpace(src.GroupPrefix)
		cleanSources = append(cleanSources, src)
	}
	cfg.Sources = cleanSources
	return cfg
}

func newIptvSourceID() string {
	var buf [6]byte
	_, _ = rand.Read(buf[:])
	return "src_" + hex.EncodeToString(buf[:])
}

func (b *Bridge) iptvDataDir() string {
	base := strings.TrimSpace(b.varDir)
	if base == "" {
		base = os.TempDir()
	}
	return filepath.Join(base, "iptv")
}

func (b *Bridge) iptvConfigPath() string {
	return filepath.Join(b.iptvDataDir(), "config.json")
}

func (b *Bridge) iptvSnapshotPath() string {
	return filepath.Join(b.iptvDataDir(), "snapshot.json")
}

func writeJSONFileAtomic(path string, v any) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	data, err := json.MarshalIndent(v, "", "  ")
	if err != nil {
		return err
	}
	tmp := path + ".tmp." + time.Now().Format("20060102150405.000000")
	if err := os.WriteFile(tmp, data, 0o600); err != nil {
		return err
	}
	if err := os.Rename(tmp, path); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	return nil
}
