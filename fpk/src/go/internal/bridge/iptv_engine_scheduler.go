// Package bridge —— iptv_engine_scheduler.go：内置 IPTV 动态定时更新、并发测活测速、EPG 缓存与流中转核心。
package bridge

import (
	"compress/gzip"
	"context"
	"crypto/tls"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"fntvplus/internal/mirror"
)

const iptvFallbackShellUA = "okHttp/Mod-1.5.0.0"

// iptvEngineManager 持有 IPTV 引擎配置、快照、定时调度、日志与流中转白名单。
type iptvEngineManager struct {
	mu           sync.RWMutex
	loaded       bool
	cfg          IptvEngineConfig
	snapshot     *IptvEngineSnapshot
	channelIndex map[string]IptvChannelEntry // chID -> 频道快照（供安全流中转查表，严禁任意 URL SSRF）
	segWhitelist map[string]iptvRelayTarget  // HLS 子分片短时白名单 token -> 上游目标
	progress     IptvSyncProgress
	lastError    string
	nextRunAt    int64
	logs         []string
	epgCacheData []byte
	epgCacheAt   time.Time

	syncCancel context.CancelFunc
	schedStop  chan struct{}
	schedWake  chan struct{}
	started    bool
}

type iptvRelayTarget struct {
	URL       string
	UserAgent string
	Referer   string
	UseProxy  bool
	ExpireAt  time.Time
}

func newIptvEngineManager() *iptvEngineManager {
	return &iptvEngineManager{
		channelIndex: make(map[string]IptvChannelEntry),
		segWhitelist: make(map[string]iptvRelayTarget),
		schedWake:    make(chan struct{}, 1),
	}
}

func (m *iptvEngineManager) appendLog(level, msg string) {
	ts := time.Now().Format("2006-01-02 15:04:05")
	line := fmt.Sprintf("[%s] [%s] %s", ts, strings.ToUpper(level), strings.TrimSpace(msg))
	m.mu.Lock()
	m.logs = append(m.logs, line)
	if len(m.logs) > 300 {
		m.logs = m.logs[len(m.logs)-300:]
	}
	m.mu.Unlock()
}

func (m *iptvEngineManager) getLogs() []string {
	m.mu.RLock()
	defer m.mu.RUnlock()
	out := make([]string, len(m.logs))
	copy(out, m.logs)
	return out
}

func (m *iptvEngineManager) clearLogs() {
	m.mu.Lock()
	m.logs = nil
	m.mu.Unlock()
}

// ensureIptvEngineLoaded 懒加载配置与本地磁盘快照。
func (b *Bridge) ensureIptvEngineLoaded() {
	m := b.iptvEngine
	if m == nil {
		return
	}
	m.mu.Lock()
	if m.loaded {
		m.mu.Unlock()
		return
	}
	cfg := DefaultIptvEngineConfig()
	if raw, err := os.ReadFile(b.iptvConfigPath()); err == nil && len(raw) > 0 {
		var disk IptvEngineConfig
		if json.Unmarshal(raw, &disk) == nil {
			cfg = sanitizeIptvEngineConfig(disk)
		}
	} else {
		// 兼容迁移：若旧设置里用户手工填过 iptvSources，自动迁入引擎源列表
		if legacy := strings.TrimSpace(getSetting(b.cfg, "iptvSources")); legacy != "" {
			for idx, line := range strings.Split(legacy, "\n") {
				if norm, err := iptvNormalizeSource(line); err == nil && norm != "" {
					cfg.Sources = append(cfg.Sources, IptvSourceItem{
						ID:       newIptvSourceID(),
						Name:     fmt.Sprintf("迁移自定义源 %d", idx+1),
						URL:      norm,
						Enabled:  true,
						Format:   "auto",
						IPType:   "all",
						Kind:     "tv",
						Priority: 5 + idx,
					})
				}
			}
			cfg = sanitizeIptvEngineConfig(cfg)
		}
	}
	m.cfg = cfg

	if rawSnap, err := os.ReadFile(b.iptvSnapshotPath()); err == nil && len(rawSnap) > 0 {
		var snap IptvEngineSnapshot
		if json.Unmarshal(rawSnap, &snap) == nil && len(snap.Groups) > 0 {
			m.snapshot = &snap
			m.rebuildIndexLocked(&snap)
		}
	}
	m.loaded = true
	m.mu.Unlock()
}

func (m *iptvEngineManager) rebuildIndexLocked(snap *IptvEngineSnapshot) {
	idx := make(map[string]IptvChannelEntry)
	if snap != nil {
		for _, g := range snap.Groups {
			for _, ch := range g.Channels {
				idx[ch.ID] = ch
			}
		}
	}
	m.channelIndex = idx
}

// StartIptvEngineIfEnabled 启动内置 IPTV 定时更新调度协程。
func (b *Bridge) StartIptvEngineIfEnabled() {
	if b == nil || b.iptvEngine == nil {
		return
	}
	b.ensureIptvEngineLoaded()
	m := b.iptvEngine
	m.mu.Lock()
	if m.started {
		m.mu.Unlock()
		return
	}
	m.started = true
	stopCh := make(chan struct{})
	m.schedStop = stopCh
	needInitialSync := m.cfg.Enabled && len(m.cfg.Sources) > 0 && (m.snapshot == nil || time.Since(time.UnixMilli(m.snapshot.UpdatedAt)) > 20*time.Hour)
	m.mu.Unlock()

	m.appendLog("info", "内置 IPTV 直播源引擎调度器已就绪")
	go b.iptvSchedulerLoop(stopCh)

	if needInitialSync {
		go func() {
			// 延迟 4 秒待应用完全就绪后自动拉取首份动态源
			select {
			case <-stopCh:
				return
			case <-time.After(4 * time.Second):
			}
			_, _ = b.RunIptvSync("startup", false)
		}()
	}
}

// StopIptvEngine 优雅停止调度器与进行中的同步任务。
func (b *Bridge) StopIptvEngine() {
	if b == nil || b.iptvEngine == nil {
		return
	}
	m := b.iptvEngine
	m.mu.Lock()
	if m.syncCancel != nil {
		m.syncCancel()
		m.syncCancel = nil
	}
	if m.schedStop != nil {
		close(m.schedStop)
		m.schedStop = nil
	}
	m.started = false
	m.mu.Unlock()
}

func (b *Bridge) wakeIptvScheduler() {
	if b == nil || b.iptvEngine == nil {
		return
	}
	select {
	case b.iptvEngine.schedWake <- struct{}{}:
	default:
	}
}

// computeNextIptvRunAt 根据当前配置计算下一次自动动态更新时间。
func computeNextIptvRunAt(cfg IptvEngineConfig, lastUpdatedAt int64, now time.Time) time.Time {
	if !cfg.Enabled || !cfg.ScheduleEnabled {
		return time.Time{}
	}
	if cfg.UpdateMode == "interval" {
		hours := cfg.IntervalHours
		if hours < 1 {
			hours = 24
		}
		interval := time.Duration(hours) * time.Hour
		if lastUpdatedAt > 0 {
			cand := time.UnixMilli(lastUpdatedAt).Add(interval)
			if cand.After(now) {
				return cand
			}
			return now.Add(2 * time.Minute)
		}
		return now.Add(interval)
	}
	// 默认 daily：每日固定时间 HH:MM 自动更新
	loc := now.Location()
	cand := time.Date(now.Year(), now.Month(), now.Day(), cfg.DailyHour, cfg.DailyMinute, 0, 0, loc)
	if !cand.After(now) {
		cand = cand.AddDate(0, 0, 1)
	}
	return cand
}

func (b *Bridge) iptvSchedulerLoop(stopCh <-chan struct{}) {
	m := b.iptvEngine
	for {
		m.mu.RLock()
		cfg := m.cfg
		var lastAt int64
		if m.snapshot != nil {
			lastAt = m.snapshot.UpdatedAt
		}
		m.mu.RUnlock()

		next := computeNextIptvRunAt(cfg, lastAt, time.Now())
		m.mu.Lock()
		if next.IsZero() {
			m.nextRunAt = 0
		} else {
			m.nextRunAt = next.UnixMilli()
		}
		m.mu.Unlock()

		if next.IsZero() {
			select {
			case <-stopCh:
				return
			case <-m.schedWake:
				continue
			}
		}

		wait := time.Until(next)
		if wait < 5*time.Second {
			wait = 5 * time.Second
		}
		timer := time.NewTimer(wait)
		select {
		case <-stopCh:
			timer.Stop()
			return
		case <-m.schedWake:
			timer.Stop()
			continue
		case <-timer.C:
			m.mu.RLock()
			stillEnabled := m.cfg.Enabled && m.cfg.ScheduleEnabled
			m.mu.RUnlock()
			if stillEnabled {
				m.appendLog("info", "到达每日计划更新时间，开始自动采集与测活")
				_, _ = b.RunIptvSync("schedule", false)
			}
		}
	}
}

// resolveIptvProxyServer 解析 IPTV 引擎当前实际使用的代理服务器（可跟随弹幕引擎代理）。
func (b *Bridge) resolveIptvProxyServer(cfg IptvEngineConfig) (server string, label string) {
	if cfg.Proxy.FollowDanmuProxy {
		danmuProxy := b.readBuiltinDanmuProxyConfig()
		if danmuProxy.Enabled && strings.TrimSpace(danmuProxy.Server) != "" {
			return strings.TrimSpace(danmuProxy.Server), "跟随弹幕代理"
		}
	}
	if cfg.Proxy.Enabled && strings.TrimSpace(cfg.Proxy.Server) != "" {
		return strings.TrimSpace(cfg.Proxy.Server), "独立代理"
	}
	if sys := b.customProxyURL(); sys != "" {
		return sys, "全局代理"
	}
	return "", "直连"
}

// buildIptvHTTPClient 构造支持直连 / HTTP(S) / SOCKS5(H) 的专用 HTTP 客户端。
func buildIptvHTTPClient(timeout time.Duration, proxyRaw string) (*http.Client, error) {
	tr := &http.Transport{
		TLSClientConfig:       &tls.Config{InsecureSkipVerify: true},
		MaxIdleConns:          64,
		MaxIdleConnsPerHost:   16,
		IdleConnTimeout:       30 * time.Second,
		ResponseHeaderTimeout: timeout,
		DisableKeepAlives:     false,
	}
	p := strings.TrimSpace(proxyRaw)
	if p != "" {
		pu, err := url.Parse(p)
		if err != nil || pu.Host == "" {
			return nil, fmt.Errorf("无效代理地址: %s", p)
		}
		if isSocks5Scheme(p) {
			tr.Proxy = nil
			tr.DialContext = func(ctx context.Context, network, addr string) (net.Conn, error) {
				return dialViaSocks5(ctx, pu, addr)
			}
		} else {
			tr.Proxy = http.ProxyURL(pu)
		}
	} else {
		tr.Proxy = nil
	}
	return &http.Client{
		Timeout:   timeout,
		Transport: tr,
	}, nil
}

// fetchIptvSourceText 拉取单条订阅源原文（自动兼容官方鉴权、代理与 401/403 空壳 UA 重试）。
func (b *Bridge) fetchIptvSourceText(ctx context.Context, src IptvSourceItem, proxyServer string, forceProxy bool) (string, int64, error) {
	start := time.Now()
	cleanURL, inlineUA, inlineRef := splitIptvURLAndHeaders(src.URL)
	useProxy := forceProxy || src.UseProxy
	// 本机回环与内网 Docker 源绝不走外网代理
	if u, err := url.Parse(cleanURL); err == nil {
		h := strings.ToLower(u.Hostname())
		if h == "127.0.0.1" || h == "localhost" || h == "::1" || strings.HasPrefix(h, "192.168.") || strings.HasPrefix(h, "10.") {
			useProxy = false
		}
	}
	effProxy := ""
	if useProxy {
		effProxy = proxyServer
	}
	client, err := buildIptvHTTPClient(18*time.Second, effProxy)
	if err != nil {
		return "", 0, err
	}
	effUA := iptvFirstNonEmpty(src.UserAgent, inlineUA, "AniBox/1.0")
	effRef := iptvFirstNonEmpty(src.Referer, inlineRef)

	doReq := func(ua string) (*http.Response, error) {
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, cleanURL, nil)
		if err != nil {
			return nil, err
		}
		_ = mirror.ApplyOwnPathAuth(req)
		req.Header.Set("User-Agent", ua)
		if effRef != "" {
			req.Header.Set("Referer", effRef)
		}
		return client.Do(req)
	}

	resp, err := doReq(effUA)
	if err != nil {
		return "", time.Since(start).Milliseconds(), err
	}
	// 未手动指定 UA 且遭遇 401/403 时，自动切换空壳常见 UA 重试一次
	if src.UserAgent == "" && inlineUA == "" && (resp.StatusCode == http.StatusUnauthorized || resp.StatusCode == http.StatusForbidden) {
		_ = resp.Body.Close()
		if retryResp, rerr := doReq(iptvFallbackShellUA); rerr == nil {
			resp = retryResp
		} else {
			return "", time.Since(start).Milliseconds(), rerr
		}
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 400 {
		return "", time.Since(start).Milliseconds(), fmt.Errorf("HTTP %d", resp.StatusCode)
	}
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 24<<20))
	if err != nil {
		return "", time.Since(start).Milliseconds(), err
	}
	return string(raw), time.Since(start).Milliseconds(), nil
}

// RunIptvSync 执行一次完整的动态更新：抓取多源 → 清洗合并 → 并发测活测速 → 淘汰死链 → 落盘。
func (b *Bridge) RunIptvSync(trigger string, skipProbe bool) (*IptvEngineSnapshot, error) {
	b.ensureIptvEngineLoaded()
	m := b.iptvEngine

	m.mu.Lock()
	if m.progress.Running {
		m.mu.Unlock()
		return nil, fmt.Errorf("已有更新任务正在运行中")
	}
	cfg := m.cfg
	enabledSources := make([]IptvSourceItem, 0, len(cfg.Sources))
	for _, s := range cfg.Sources {
		if s.Enabled && strings.TrimSpace(s.URL) != "" {
			enabledSources = append(enabledSources, s)
		}
	}
	if len(enabledSources) == 0 {
		m.mu.Unlock()
		return nil, fmt.Errorf("没有已启用的直播源，请先启用或导入至少一条订阅源")
	}
	sort.SliceStable(enabledSources, func(i, j int) bool {
		return enabledSources[i].Priority < enabledSources[j].Priority
	})

	ctx, cancel := context.WithCancel(context.Background())
	m.syncCancel = cancel
	m.lastError = ""
	m.progress = IptvSyncProgress{
		Running:      true,
		Phase:        "fetching",
		Trigger:      trigger,
		StartedAt:    time.Now().UnixMilli(),
		SourcesTotal: len(enabledSources),
		Message:      fmt.Sprintf("正在并行拉取 %d 个订阅源", len(enabledSources)),
	}
	m.mu.Unlock()

	defer func() {
		cancel()
		m.mu.Lock()
		m.syncCancel = nil
		m.progress.Running = false
		m.progress.Phase = "idle"
		m.mu.Unlock()
		b.wakeIptvScheduler()
	}()

	startAll := time.Now()
	proxyServer, proxyLabel := b.resolveIptvProxyServer(cfg)
	forceProxy := cfg.Proxy.Mode == "all" && proxyServer != ""
	m.appendLog("info", fmt.Sprintf("开始动态更新（触发：%s，源数：%d，测活：%v，代理：%s）", trigger, len(enabledSources), cfg.ProbeEnabled && !skipProbe, proxyLabel))

	// ── 阶段 1：并发拉取与解析各订阅源 ──
	type fetchOut struct {
		src       IptvSourceItem
		parsed    parsedPlaylistResult
		latencyMs int64
		err       error
	}
	fetched := make([]fetchOut, len(enabledSources))
	var wg sync.WaitGroup
	var sourcesDone int32
	for i, src := range enabledSources {
		wg.Add(1)
		go func(idx int, item IptvSourceItem) {
			defer wg.Done()
			text, lat, err := b.fetchIptvSourceText(ctx, item, proxyServer, forceProxy)
			var parsed parsedPlaylistResult
			if err == nil {
				parsed = parseIptvPlaylist(text, item)
				if len(parsed.Channels) == 0 {
					err = fmt.Errorf("解析不到有效频道（非 M3U/TXT/JSON 格式）")
				}
			}
			fetched[idx] = fetchOut{src: item, parsed: parsed, latencyMs: lat, err: err}
			done := int(atomic.AddInt32(&sourcesDone, 1))
			m.mu.Lock()
			m.progress.SourcesDone = done
			m.progress.Message = fmt.Sprintf("已抓取 %d / %d 个订阅源", done, len(enabledSources))
			m.mu.Unlock()
			if err != nil {
				m.appendLog("warn", fmt.Sprintf("源「%s」抓取失败（%dms）：%v", item.Name, lat, err))
			} else {
				m.appendLog("info", fmt.Sprintf("源「%s」抓取成功：%d 条原始频道（%s，%dms）", item.Name, len(parsed.Channels), parsed.Format, lat))
			}
		}(i, src)
	}
	wg.Wait()

	if ctx.Err() != nil {
		m.appendLog("warn", "更新任务已被手动中止")
		return nil, fmt.Errorf("更新已取消")
	}

	// 回写各源最近抓取状态
	nowMs := time.Now().UnixMilli()
	statusByID := make(map[string]IptvSourceItem)
	sourcesOK := 0
	for _, fo := range fetched {
		item := fo.src
		item.LastFetchAt = nowMs
		item.LastLatencyMs = fo.latencyMs
		if fo.err != nil {
			item.LastStatus = "error"
			item.LastError = fo.err.Error()
			item.LastCount = 0
		} else {
			sourcesOK++
			item.LastStatus = "ok"
			item.LastError = ""
			item.LastCount = len(fo.parsed.Channels)
		}
		statusByID[item.ID] = item
	}
	m.mu.Lock()
	for i := range m.cfg.Sources {
		if upd, ok := statusByID[m.cfg.Sources[i].ID]; ok {
			m.cfg.Sources[i].LastFetchAt = upd.LastFetchAt
			m.cfg.Sources[i].LastStatus = upd.LastStatus
			m.cfg.Sources[i].LastCount = upd.LastCount
			m.cfg.Sources[i].LastError = upd.LastError
			m.cfg.Sources[i].LastLatencyMs = upd.LastLatencyMs
		}
	}
	_ = writeJSONFileAtomic(b.iptvConfigPath(), m.cfg)
	m.mu.Unlock()

	if sourcesOK == 0 {
		errMsg := "全部已启用直播源拉取失败，请检查网络或代理设置"
		m.mu.Lock()
		m.lastError = errMsg
		m.mu.Unlock()
		m.appendLog("error", errMsg)
		return nil, fmt.Errorf("%s", errMsg)
	}

	// ── 阶段 2：过滤、频道别名归一与多线路聚合 ──
	m.mu.Lock()
	m.progress.Phase = "merging"
	m.progress.Message = "正在清洗分组与合并同台线路"
	m.mu.Unlock()

	hiddenGroupSet := make(map[string]bool)
	for _, hg := range cfg.HiddenGroups {
		hiddenGroupSet[strings.ToLower(strings.TrimSpace(hg))] = true
	}

	epgSeen := make(map[string]bool)
	var epgUrls []string
	addEPG := func(u string) {
		u = strings.TrimSpace(u)
		if u != "" && !epgSeen[u] {
			epgSeen[u] = true
			epgUrls = append(epgUrls, u)
		}
	}
	for _, u := range cfg.EPGUrls {
		addEPG(u)
	}

	type groupBuild struct {
		name     string
		kind     string
		channels []*IptvChannelEntry
		byKey    map[string]*IptvChannelEntry
	}
	groupMap := make(map[string]*groupBuild)
	var groupList []*groupBuild
	globalChanByKey := make(map[string]*IptvChannelEntry)

	for _, fo := range fetched {
		if fo.err != nil {
			continue
		}
		for _, eu := range fo.parsed.EPGUrls {
			addEPG(eu)
		}
		for _, raw := range fo.parsed.Channels {
			canonGroup := canonicalIptvGroup(raw.Group, raw.Name, raw.Kind)
			if hiddenGroupSet[strings.ToLower(canonGroup)] || hiddenGroupSet[strings.ToLower(raw.Group)] {
				continue
			}
			if !matchesIptvKeywords(canonGroup, raw.Name, cfg.IncludeKeywords, cfg.ExcludeKeywords) {
				continue
			}
			normKey := normalizeIptvChannelKey(raw.Name, cfg.MergeSameChannel)
			mergeKey := raw.Kind + "|" + normKey
			if !cfg.MergeSameChannel {
				mergeKey = strings.ToLower(canonGroup) + "|" + mergeKey
			}

			var ch *IptvChannelEntry
			if cfg.MergeSameChannel {
				ch = globalChanByKey[mergeKey]
			}
			if ch == nil {
				gb := groupMap[canonGroup]
				if gb == nil {
					gb = &groupBuild{
						name:  canonGroup,
						kind:  raw.Kind,
						byKey: make(map[string]*IptvChannelEntry),
					}
					groupMap[canonGroup] = gb
					groupList = append(groupList, gb)
				}
				if existing := gb.byKey[mergeKey]; existing != nil {
					ch = existing
				} else {
					ch = &IptvChannelEntry{
						ID:      fmt.Sprintf("ch_%016x", fnv1a64Iptv(canonGroup+"|"+mergeKey)),
						Name:    raw.Name,
						NormKey: normKey,
						Group:   canonGroup,
						Kind:    raw.Kind,
						Logo:    raw.Logo,
						TvgID:   raw.TvgID,
						TvgName: raw.TvgName,
						Catchup: raw.Catchup,
					}
					gb.byKey[mergeKey] = ch
					gb.channels = append(gb.channels, ch)
					if cfg.MergeSameChannel {
						globalChanByKey[mergeKey] = ch
					}
				}
			} else {
				if ch.Logo == "" && raw.Logo != "" {
					ch.Logo = raw.Logo
				}
				if ch.TvgID == "" && raw.TvgID != "" {
					ch.TvgID = raw.TvgID
				}
				if ch.TvgName == "" && raw.TvgName != "" {
					ch.TvgName = raw.TvgName
				}
			}

			for _, u := range raw.URLs {
				ipv6 := isIPv6StreamURL(u)
				if cfg.ExcludeIPv6 && ipv6 {
					continue
				}
				if cfg.ExcludeIPv4 && !ipv6 {
					continue
				}
				dup := false
				for _, ex := range ch.Lines {
					if ex.URL == u {
						dup = true
						break
					}
				}
				if dup {
					continue
				}
				ch.Lines = append(ch.Lines, IptvStreamLine{
					URL:        u,
					SourceID:   fo.src.ID,
					SourceName: fo.src.Name,
					UserAgent:  raw.UserAgent,
					Referer:    raw.Referer,
					IPv6:       ipv6,
					Alive:      true,
					Checked:    false,
				})
			}
		}
	}

	// ── 阶段 3：并发测活与测速淘汰死链 ──
	doProbe := cfg.ProbeEnabled && !skipProbe
	deadFiltered := 0

	if doProbe {
		// 对每个频道先按 IP 偏好预排序，并限制最多测前 max(MaxLinesPerChannel*2, 6) 条，避免单频道 50 条无效线路拖慢全局
		type probeJob struct {
			ch      *IptvChannelEntry
			lineIdx int
			line    IptvStreamLine
		}
		var jobs []probeJob
		maxProbePerChan := cfg.MaxLinesPerChannel * 2
		if maxProbePerChan < 6 {
			maxProbePerChan = 6
		}
		for _, gb := range groupList {
			for _, ch := range gb.channels {
				if len(ch.Lines) == 0 {
					continue
				}
				sortLinesByIPPref(ch.Lines, cfg.IPPreference)
				limit := len(ch.Lines)
				if limit > maxProbePerChan {
					limit = maxProbePerChan
				}
				for li := 0; li < limit; li++ {
					jobs = append(jobs, probeJob{ch: ch, lineIdx: li, line: ch.Lines[li]})
				}
			}
		}

		m.mu.Lock()
		m.progress.Phase = "probing"
		m.progress.LinesTotal = len(jobs)
		m.progress.Message = fmt.Sprintf("正在并发测活 %d 条直播线路", len(jobs))
		m.mu.Unlock()

		probeTimeout := time.Duration(cfg.ProbeTimeoutSec) * time.Second
		probeClient, _ := buildIptvHTTPClient(probeTimeout, "")
		var proxyProbeClient *http.Client
		if proxyServer != "" {
			proxyProbeClient, _ = buildIptvHTTPClient(probeTimeout, proxyServer)
		}

		sem := make(chan struct{}, cfg.ProbeConcurrency)
		var pwg sync.WaitGroup
		var checkedN, aliveN, deadN int32

		for _, jb := range jobs {
			if ctx.Err() != nil {
				break
			}
			pwg.Add(1)
			go func(job probeJob) {
				defer pwg.Done()
				select {
				case sem <- struct{}{}:
					defer func() { <-sem }()
				case <-ctx.Done():
					return
				}
				c := probeClient
				if forceProxy && proxyProbeClient != nil {
					c = proxyProbeClient
				}
				res := probeIptvStreamLine(ctx, c, job.line)
				job.ch.Lines[job.lineIdx] = res

				chk := int(atomic.AddInt32(&checkedN, 1))
				var alv, dd int
				if res.Alive {
					alv = int(atomic.AddInt32(&aliveN, 1))
					dd = int(atomic.LoadInt32(&deadN))
				} else {
					alv = int(atomic.LoadInt32(&aliveN))
					dd = int(atomic.AddInt32(&deadN, 1))
				}
				if chk%5 == 0 || chk == len(jobs) {
					m.mu.Lock()
					m.progress.LinesChecked = chk
					m.progress.AliveLines = alv
					m.progress.DeadLines = dd
					m.progress.Message = fmt.Sprintf("测活进度 %d / %d（可用 %d，剔除 %d）", chk, len(jobs), alv, dd)
					m.mu.Unlock()
				}
			}(jb)
		}
		pwg.Wait()
	}

	if ctx.Err() != nil {
		m.appendLog("warn", "更新在测活阶段被中止")
		return nil, fmt.Errorf("更新已取消")
	}

	// ── 阶段 4：排序、裁切每台线路数、生成快照与统计 ──
	m.mu.Lock()
	m.progress.Phase = "saving"
	m.progress.Message = "正在生成并持久化最新播放列表"
	m.mu.Unlock()

	var finalGroups []IptvGroupSnapshot
	stats := IptvSnapshotStats{
		SourcesTotal: len(enabledSources),
		SourcesOK:    sourcesOK,
	}

	for _, gb := range groupList {
		var outChans []IptvChannelEntry
		for _, ch := range gb.channels {
			if len(ch.Lines) == 0 {
				continue
			}
			var kept []IptvStreamLine
			if doProbe {
				for _, l := range ch.Lines {
					if l.Checked && l.Alive {
						kept = append(kept, l)
					} else if l.Checked && !l.Alive {
						deadFiltered++
					}
				}
				if len(kept) == 0 && cfg.ProbeKeepUnchecked {
					// 全部测活未通过时，可选保留首条未测或原始线路作为兜底
					kept = append(kept, ch.Lines[0])
				}
			} else {
				kept = append(kept, ch.Lines...)
			}
			if len(kept) == 0 {
				continue
			}
			sortLinesByQuality(kept, cfg.IPPreference)
			if len(kept) > cfg.MaxLinesPerChannel {
				kept = kept[:cfg.MaxLinesPerChannel]
			}
			ch.Lines = kept
			outChans = append(outChans, *ch)

			stats.ChannelsCount++
			if ch.Kind == "radio" {
				stats.RadioCount++
			}
			if len(kept) > 1 {
				stats.MultiLineCount++
			}
			stats.TotalLines += len(kept)
			for _, l := range kept {
				if l.Alive {
					stats.AliveLines++
				}
			}
		}
		if len(outChans) == 0 {
			continue
		}
		finalGroups = append(finalGroups, IptvGroupSnapshot{
			Name:     gb.name,
			Kind:     gb.kind,
			Channels: outChans,
		})
	}

	sortIptvGroups(finalGroups, cfg.PinnedGroups)
	stats.GroupsCount = len(finalGroups)
	stats.DeadFiltered = deadFiltered
	stats.DurationMs = time.Since(startAll).Milliseconds()

	snap := &IptvEngineSnapshot{
		UpdatedAt: time.Now().UnixMilli(),
		Trigger:   trigger,
		EPGUrls:   epgUrls,
		Groups:    finalGroups,
		Stats:     stats,
	}

	m.mu.Lock()
	m.snapshot = snap
	m.rebuildIndexLocked(snap)
	m.lastError = ""
	m.mu.Unlock()

	if err := writeJSONFileAtomic(b.iptvSnapshotPath(), snap); err != nil {
		m.appendLog("warn", fmt.Sprintf("快照落盘失败：%v", err))
	}
	m.appendLog("info", fmt.Sprintf("更新完成：%d 个分组 / %d 个频道（含 %d 个电台）/ %d 条可用线路，剔除 %d 条失效线路，耗时 %.1fs",
		stats.GroupsCount, stats.ChannelsCount, stats.RadioCount, stats.AliveLines, stats.DeadFiltered, float64(stats.DurationMs)/1000.0))

	return snap, nil
}

func sortLinesByIPPref(lines []IptvStreamLine, pref string) {
	if pref != "ipv4" && pref != "ipv6" {
		return
	}
	sort.SliceStable(lines, func(i, j int) bool {
		if pref == "ipv4" {
			return !lines[i].IPv6 && lines[j].IPv6
		}
		return lines[i].IPv6 && !lines[j].IPv6
	})
}

func sortLinesByQuality(lines []IptvStreamLine, pref string) {
	sort.SliceStable(lines, func(i, j int) bool {
		a, b := lines[i], lines[j]
		if a.Alive != b.Alive {
			return a.Alive
		}
		if pref == "ipv4" && a.IPv6 != b.IPv6 {
			return !a.IPv6
		}
		if pref == "ipv6" && a.IPv6 != b.IPv6 {
			return a.IPv6
		}
		if a.SpeedBps > 0 && b.SpeedBps > 0 && a.SpeedBps != b.SpeedBps {
			return a.SpeedBps > b.SpeedBps
		}
		if a.LatencyMs > 0 && b.LatencyMs > 0 && a.LatencyMs != b.LatencyMs {
			return a.LatencyMs < b.LatencyMs
		}
		return false
	})
}

// probeIptvStreamLine 对单条直播流线路做快速可用性探测与首分片测速。
func probeIptvStreamLine(ctx context.Context, client *http.Client, line IptvStreamLine) IptvStreamLine {
	line.Checked = true
	line.Error = ""
	u := strings.ToLower(strings.TrimSpace(line.URL))
	if !strings.HasPrefix(u, "http://") && !strings.HasPrefix(u, "https://") {
		// rtmp/rtsp 暂不做 HTTP 探测，保持可用标记
		line.Alive = true
		return line
	}
	start := time.Now()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, line.URL, nil)
	if err != nil {
		line.Alive = false
		line.Error = err.Error()
		return line
	}
	ua := iptvFirstNonEmpty(line.UserAgent, "AniBox/1.0")
	req.Header.Set("User-Agent", ua)
	if line.Referer != "" {
		req.Header.Set("Referer", line.Referer)
	}
	resp, err := client.Do(req)
	if err != nil {
		line.Alive = false
		line.LatencyMs = time.Since(start).Milliseconds()
		line.Error = err.Error()
		return line
	}
	defer resp.Body.Close()
	line.LatencyMs = time.Since(start).Milliseconds()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		line.Alive = false
		line.Error = fmt.Sprintf("HTTP %d", resp.StatusCode)
		return line
	}

	// 读取头部最多 32KB：校验不是 HTML 错误页，并判断是否是 HLS 清单
	head := make([]byte, 0, 32*1024)
	buf := make([]byte, 4096)
	for len(head) < 32*1024 {
		n, rerr := resp.Body.Read(buf)
		if n > 0 {
			head = append(head, buf[:n]...)
			if len(head) >= 512 && !strings.Contains(strings.ToUpper(string(head[:min(len(head), 128)])), "#EXTM3U") {
				// 疑似直连视频流（TS/FLV/MP4），验证完前 512B 即停，不浪费流量
				break
			}
		}
		if rerr != nil {
			break
		}
	}
	if len(head) == 0 {
		line.Alive = false
		line.Error = "空响应"
		return line
	}
	headStr := string(head)
	low := strings.ToLower(strings.TrimSpace(headStr))
	if strings.HasPrefix(low, "<!doctype") || strings.HasPrefix(low, "<html") || strings.HasPrefix(low, "<head") {
		line.Alive = false
		line.Error = "返回网页而非直播流"
		return line
	}
	if !strings.Contains(headStr, "#EXTM3U") {
		// 非 HLS 直连流（HTTP-TS / FLV / 音频广播流）：已收到有效字节即存活
		line.Alive = true
		secs := time.Since(start).Seconds()
		if secs < 0.005 {
			secs = 0.005
		}
		line.SpeedBps = float64(len(head)) / secs
		return line
	}

	// HLS 清单：抽取首个分片（或子播放列表）做轻量 96KB Range 测速
	finalURL := resp.Request.URL
	var seg string
	for _, ln := range strings.Split(headStr, "\n") {
		ln = strings.TrimSpace(ln)
		if ln != "" && !strings.HasPrefix(ln, "#") {
			seg = ln
			break
		}
	}
	if seg == "" {
		line.Alive = false
		line.Error = "HLS 无媒体分片"
		return line
	}
	segURL := seg
	if !strings.HasPrefix(seg, "http://") && !strings.HasPrefix(seg, "https://") {
		if base, err := url.Parse(finalURL.String()); err == nil {
			if ref, err2 := base.Parse(seg); err2 == nil {
				segURL = ref.String()
			}
		}
	}
	req2, err := http.NewRequestWithContext(ctx, http.MethodGet, segURL, nil)
	if err != nil {
		line.Alive = false
		line.Error = err.Error()
		return line
	}
	req2.Header.Set("User-Agent", ua)
	req2.Header.Set("Range", "bytes=0-98303")
	if line.Referer != "" {
		req2.Header.Set("Referer", line.Referer)
	}
	t2 := time.Now()
	resp2, err := client.Do(req2)
	if err != nil {
		line.Alive = false
		line.Error = "分片拉取失败"
		return line
	}
	defer resp2.Body.Close()
	if resp2.StatusCode >= 400 {
		line.Alive = false
		line.Error = fmt.Sprintf("分片 HTTP %d", resp2.StatusCode)
		return line
	}
	n, _ := io.Copy(io.Discard, io.LimitReader(resp2.Body, 128*1024))
	if n == 0 {
		line.Alive = false
		line.Error = "分片为空"
		return line
	}
	secs := time.Since(t2).Seconds()
	if secs < 0.005 {
		secs = 0.005
	}
	line.Alive = true
	line.SpeedBps = float64(n) / secs
	return line
}

// IptvEngineStatusSnapshot 构建引擎总览状态供前端与 /api/v1/server/version 使用。
func (b *Bridge) IptvEngineStatusSnapshot() IptvEngineStatus {
	b.ensureIptvEngineLoaded()
	m := b.iptvEngine
	m.mu.RLock()
	cfg := m.cfg
	snap := m.snapshot
	prog := m.progress
	lastErr := m.lastError
	nextAt := m.nextRunAt
	m.mu.RUnlock()

	enabledCount := 0
	for _, s := range cfg.Sources {
		if s.Enabled {
			enabledCount++
		}
	}
	proxyServer, proxyLabel := b.resolveIptvProxyServer(cfg)

	schedText := "已关闭自动更新"
	if cfg.ScheduleEnabled {
		if cfg.UpdateMode == "interval" {
			schedText = fmt.Sprintf("每 %d 小时自动更新", cfg.IntervalHours)
		} else {
			schedText = fmt.Sprintf("每天 %02d:%02d 自动更新", cfg.DailyHour, cfg.DailyMinute)
		}
	}

	st := IptvEngineStatus{
		Enabled:      cfg.Enabled,
		HasToken:     cfg.Token != "",
		ScheduleText: schedText,
		NextRunAt:    nextAt,
		LastError:    lastErr,
		Progress:     prog,
		SourcesCount: len(cfg.Sources),
		EnabledCount: enabledCount,
		ProxyActive:  proxyServer != "",
		ProxyLabel:   proxyLabel,
		FfmpegReady:  findFfmpegBinary() != "",
	}
	if snap != nil {
		st.HasSnapshot = true
		st.LastUpdatedAt = snap.UpdatedAt
		st.LastTrigger = snap.Trigger
		st.Stats = snap.Stats
	}
	return st
}

// serveIptvRelay 安全流中转代理（仅转发当前快照白名单内的频道线路或已派生的 HLS 子分片，防止任意 URL SSRF）。
func (b *Bridge) serveIptvRelay(w http.ResponseWriter, r *http.Request, relayPath, token string) {
	b.ensureIptvEngineLoaded()
	m := b.iptvEngine

	segKey := strings.TrimSpace(r.URL.Query().Get("seg"))
	var target iptvRelayTarget
	found := false

	if segKey != "" {
		now := time.Now()
		m.mu.RLock()
		t, ok := m.segWhitelist[segKey]
		m.mu.RUnlock()
		if ok && now.Before(t.ExpireAt) {
			target = t
			found = true
		}
	} else {
		chID := strings.TrimSpace(r.URL.Query().Get("id"))
		lineIdx, _ := strconv.Atoi(r.URL.Query().Get("line"))
		m.mu.RLock()
		ch, ok := m.channelIndex[chID]
		cfg := m.cfg
		m.mu.RUnlock()
		if ok && len(ch.Lines) > 0 {
			if lineIdx < 0 || lineIdx >= len(ch.Lines) {
				lineIdx = 0
			}
			ln := ch.Lines[lineIdx]
			target = iptvRelayTarget{
				URL:       ln.URL,
				UserAgent: ln.UserAgent,
				Referer:   ln.Referer,
				UseProxy:  cfg.Proxy.Mode == "all",
			}
			found = true
		}
	}

	if !found || !isIptvStreamURL(target.URL) {
		http.Error(w, "无效或已过期的直播线路", http.StatusNotFound)
		return
	}

	m.mu.RLock()
	cfg := m.cfg
	m.mu.RUnlock()
	proxyServer := ""
	if target.UseProxy {
		proxyServer, _ = b.resolveIptvProxyServer(cfg)
	}
	client, err := buildIptvHTTPClient(25*time.Second, proxyServer)
	if err != nil {
		http.Error(w, "代理配置错误", http.StatusBadGateway)
		return
	}

	req, err := http.NewRequestWithContext(r.Context(), http.MethodGet, target.URL, nil)
	if err != nil {
		http.Error(w, "目标地址无效", http.StatusBadRequest)
		return
	}
	req.Header.Set("User-Agent", iptvFirstNonEmpty(target.UserAgent, "AniBox/1.0"))
	if target.Referer != "" {
		req.Header.Set("Referer", target.Referer)
	}
	if rng := r.Header.Get("Range"); rng != "" {
		req.Header.Set("Range", rng)
	}

	resp, err := client.Do(req)
	if err != nil {
		http.Error(w, "上游直播流连接失败", http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()

	ct := resp.Header.Get("Content-Type")
	isM3U8 := strings.Contains(strings.ToLower(ct), "mpegurl") ||
		strings.HasSuffix(strings.ToLower(resp.Request.URL.Path), ".m3u8")

	w.Header().Set("Access-Control-Allow-Origin", "*")
	if !isM3U8 {
		if ct != "" {
			w.Header().Set("Content-Type", ct)
		}
		if cl := resp.Header.Get("Content-Length"); cl != "" {
			w.Header().Set("Content-Length", cl)
		}
		if cr := resp.Header.Get("Content-Range"); cr != "" {
			w.Header().Set("Content-Range", cr)
		}
		w.WriteHeader(resp.StatusCode)
		_, _ = io.Copy(w, resp.Body)
		return
	}

	// HLS 清单：将子清单与分片 URI 签发短时白名单 token 并改写为走本中转接口
	rawM3U8, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		http.Error(w, "读取 HLS 清单失败", http.StatusBadGateway)
		return
	}
	baseURL := resp.Request.URL
	expireAt := time.Now().Add(15 * time.Minute)
	var rewritten strings.Builder

	registerSeg := func(rawRef string) string {
		resolved := strings.TrimSpace(rawRef)
		if !strings.HasPrefix(resolved, "http://") && !strings.HasPrefix(resolved, "https://") {
			if ref, err := baseURL.Parse(resolved); err == nil {
				resolved = ref.String()
			}
		}
		segID := fmt.Sprintf("s_%016x", fnv1a64Iptv(resolved+"|"+target.UserAgent))
		m.mu.Lock()
		if len(m.segWhitelist) > 6000 {
			now := time.Now()
			for k, v := range m.segWhitelist {
				if now.After(v.ExpireAt) {
					delete(m.segWhitelist, k)
				}
			}
		}
		m.segWhitelist[segID] = iptvRelayTarget{
			URL:       resolved,
			UserAgent: target.UserAgent,
			Referer:   target.Referer,
			UseProxy:  target.UseProxy,
			ExpireAt:  expireAt,
		}
		m.mu.Unlock()
		q := url.Values{}
		q.Set("seg", segID)
		if token != "" {
			q.Set("token", token)
		}
		return relayPath + "?" + q.Encode()
	}

	for _, rawLine := range strings.Split(strings.ReplaceAll(string(rawM3U8), "\r\n", "\n"), "\n") {
		trimmed := strings.TrimSpace(rawLine)
		if trimmed == "" {
			continue
		}
		if strings.HasPrefix(trimmed, "#") {
			// 重写 #EXT-X-KEY / #EXT-X-MAP 中的 URI="..."
			if strings.Contains(trimmed, `URI="`) {
				rewritten.WriteString(rewriteHLSURIAttr(trimmed, registerSeg) + "\n")
			} else {
				rewritten.WriteString(trimmed + "\n")
			}
			continue
		}
		rewritten.WriteString(registerSeg(trimmed) + "\n")
	}

	w.Header().Set("Content-Type", "application/vnd.apple.mpegurl; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(http.StatusOK)
	_, _ = io.WriteString(w, rewritten.String())
}

var reHLSURI = regexp.MustCompile(`URI="([^"]+)"`)

func rewriteHLSURIAttr(line string, mapFn func(string) string) string {
	return reHLSURI.ReplaceAllStringFunc(line, func(seg string) string {
		m := reHLSURI.FindStringSubmatch(seg)
		if len(m) < 2 {
			return seg
		}
		return `URI="` + mapFn(m[1]) + `"`
	})
}

// fetchCachedEPGXML 拉取并缓存上游 EPG XML（支持透明解压 .xml.gz，6 小时缓存）。
func (b *Bridge) fetchCachedEPGXML(ctx context.Context) ([]byte, error) {
	b.ensureIptvEngineLoaded()
	m := b.iptvEngine
	m.mu.RLock()
	if len(m.epgCacheData) > 0 && time.Since(m.epgCacheAt) < 6*time.Hour {
		out := make([]byte, len(m.epgCacheData))
		copy(out, m.epgCacheData)
		m.mu.RUnlock()
		return out, nil
	}
	cfg := m.cfg
	snap := m.snapshot
	m.mu.RUnlock()

	var candidates []string
	candidates = append(candidates, cfg.EPGUrls...)
	if snap != nil {
		candidates = append(candidates, snap.EPGUrls...)
	}
	if len(candidates) == 0 {
		return nil, fmt.Errorf("未配置任何 EPG 节目单地址")
	}

	proxyServer, _ := b.resolveIptvProxyServer(cfg)
	client, err := buildIptvHTTPClient(15*time.Second, proxyServer)
	if err != nil {
		client = &http.Client{Timeout: 15 * time.Second}
	}

	var lastErr error
	for _, u := range candidates {
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
		if err != nil {
			lastErr = err
			continue
		}
		req.Header.Set("User-Agent", "AniBox/1.0")
		resp, err := client.Do(req)
		if err != nil {
			lastErr = err
			continue
		}
		var reader io.Reader = resp.Body
		if strings.HasSuffix(strings.ToLower(u), ".gz") || strings.EqualFold(resp.Header.Get("Content-Encoding"), "gzip") {
			if gz, gerr := gzip.NewReader(resp.Body); gerr == nil {
				defer gz.Close()
				reader = gz
			}
		}
		data, rerr := io.ReadAll(io.LimitReader(reader, 20<<20))
		_ = resp.Body.Close()
		if rerr == nil && resp.StatusCode < 400 && len(data) > 64 {
			m.mu.Lock()
			m.epgCacheData = data
			m.epgCacheAt = time.Now()
			m.mu.Unlock()
			return data, nil
		}
		if rerr != nil {
			lastErr = rerr
		} else {
			lastErr = fmt.Errorf("HTTP %d", resp.StatusCode)
		}
	}
	return nil, fmt.Errorf("拉取 EPG 失败：%v", lastErr)
}
