// Package bridge —— iptv_engine_http.go：内置 IPTV 引擎 Web 设置面板 API、标准公开订阅出口与跨端 /api/v1/iptv/* 接口。
package bridge

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"
)

// MountIptvEngine 注册 Web 设置页「直播源引擎」管理路由（挂载于 /app/anibox/api/bridge/iptv-engine/*）。
func (b *Bridge) MountIptvEngine(mux *http.ServeMux) {
	mux.HandleFunc("/app/anibox/api/bridge/iptv-engine/status", b.handleIptvEngineStatus)
	mux.HandleFunc("/app/anibox/api/bridge/iptv-engine/toggle", b.handleIptvEngineToggle)
	mux.HandleFunc("/app/anibox/api/bridge/iptv-engine/config", b.handleIptvEngineConfig)
	mux.HandleFunc("/app/anibox/api/bridge/iptv-engine/sync", b.handleIptvEngineSync)
	mux.HandleFunc("/app/anibox/api/bridge/iptv-engine/source-test", b.handleIptvEngineSourceTest)
	mux.HandleFunc("/app/anibox/api/bridge/iptv-engine/channels", b.handleIptvEngineChannels)
	mux.HandleFunc("/app/anibox/api/bridge/iptv-engine/channel-probe", b.handleIptvEngineChannelProbe)
	mux.HandleFunc("/app/anibox/api/bridge/iptv-engine/proxy-test", b.handleIptvEngineProxyTest)
	mux.HandleFunc("/app/anibox/api/bridge/iptv-engine/logs", b.handleIptvEngineLogs)
	mux.HandleFunc("/app/anibox/api/bridge/iptv-engine/relay", b.handleIptvEngineWebRelay)
}

func (b *Bridge) handleIptvEngineStatus(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 GET")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     true,
		"status": b.IptvEngineStatusSnapshot(),
	})
}

func (b *Bridge) handleIptvEngineToggle(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 POST")
		return
	}
	if !isBuiltinDanmuAdminRequest(r) {
		writeErr(w, http.StatusForbidden, "仅管理员可修改直播源引擎状态")
		return
	}
	var req struct {
		Enabled bool `json:"enabled"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 4096)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "参数解析失败")
		return
	}
	b.ensureIptvEngineLoaded()
	m := b.iptvEngine
	m.mu.Lock()
	m.cfg.Enabled = req.Enabled
	err := writeJSONFileAtomic(b.iptvConfigPath(), m.cfg)
	m.mu.Unlock()
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "保存配置失败: "+err.Error())
		return
	}
	if req.Enabled {
		m.appendLog("info", "已开启内置 IPTV 直播源引擎")
		b.StartIptvEngineIfEnabled()
	} else {
		m.appendLog("info", "已关闭内置 IPTV 直播源引擎")
	}
	b.wakeIptvScheduler()
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     true,
		"status": b.IptvEngineStatusSnapshot(),
	})
}

func (b *Bridge) handleIptvEngineConfig(w http.ResponseWriter, r *http.Request) {
	b.ensureIptvEngineLoaded()
	m := b.iptvEngine
	isAdmin := isBuiltinDanmuAdminRequest(r)

	switch r.Method {
	case http.MethodGet:
		m.mu.RLock()
		cfg := m.cfg
		m.mu.RUnlock()
		if !isAdmin {
			if cfg.Token != "" {
				cfg.Token = maskProxyURLForNonAdmin(cfg.Token)
			}
			if cfg.Proxy.Server != "" {
				cfg.Proxy.Server = maskProxyURLForNonAdmin(cfg.Proxy.Server)
			}
		}
		danmuProxy := b.readBuiltinDanmuProxyConfig()
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":                true,
			"config":            cfg,
			"presets":           BuiltinIptvPresets(),
			"danmuProxyReady":   danmuProxy.Enabled && strings.TrimSpace(danmuProxy.Server) != "",
			"danmuProxySummary": danmuProxy.Mode,
		})

	case http.MethodPost:
		if !isAdmin {
			writeErr(w, http.StatusForbidden, "仅管理员可修改直播源引擎配置")
			return
		}
		var req struct {
			Config IptvEngineConfig `json:"config"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 2<<20)).Decode(&req); err != nil {
			writeErr(w, http.StatusBadRequest, "配置 JSON 无效: "+err.Error())
			return
		}
		clean := sanitizeIptvEngineConfig(req.Config)

		m.mu.Lock()
		// 保留既有源最近抓取遥测字段，避免前端未回传时被清零
		oldByID := make(map[string]IptvSourceItem, len(m.cfg.Sources))
		for _, os := range m.cfg.Sources {
			oldByID[os.ID] = os
		}
		for i := range clean.Sources {
			if prev, ok := oldByID[clean.Sources[i].ID]; ok && prev.URL == clean.Sources[i].URL {
				clean.Sources[i].LastFetchAt = prev.LastFetchAt
				clean.Sources[i].LastStatus = prev.LastStatus
				clean.Sources[i].LastCount = prev.LastCount
				clean.Sources[i].LastError = prev.LastError
				clean.Sources[i].LastLatencyMs = prev.LastLatencyMs
			}
		}
		m.cfg = clean
		m.epgCacheData = nil
		err := writeJSONFileAtomic(b.iptvConfigPath(), m.cfg)
		m.mu.Unlock()
		if err != nil {
			writeErr(w, http.StatusInternalServerError, "写入配置失败: "+err.Error())
			return
		}
		m.appendLog("info", fmt.Sprintf("配置已更新（启用源 %d 个，定时：%v）", len(clean.Sources), clean.ScheduleEnabled))
		b.wakeIptvScheduler()
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":     true,
			"config": clean,
			"status": b.IptvEngineStatusSnapshot(),
		})

	default:
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 GET / POST")
	}
}

func (b *Bridge) handleIptvEngineSync(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 POST")
		return
	}
	if !isBuiltinDanmuAdminRequest(r) {
		writeErr(w, http.StatusForbidden, "仅管理员可触发直播源更新")
		return
	}
	var req struct {
		Stop      bool `json:"stop"`
		SkipProbe bool `json:"skipProbe"`
		Async     bool `json:"async"`
	}
	_ = json.NewDecoder(io.LimitReader(r.Body, 8192)).Decode(&req)

	b.ensureIptvEngineLoaded()
	m := b.iptvEngine
	if req.Stop {
		m.mu.Lock()
		if m.syncCancel != nil {
			m.syncCancel()
		}
		m.mu.Unlock()
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":     true,
			"status": b.IptvEngineStatusSnapshot(),
		})
		return
	}

	if req.Async {
		m.mu.RLock()
		busy := m.progress.Running
		m.mu.RUnlock()
		if busy {
			writeJSON(w, http.StatusOK, map[string]any{
				"ok":      true,
				"started": false,
				"status":  b.IptvEngineStatusSnapshot(),
			})
			return
		}
		go func() {
			_, _ = b.RunIptvSync("manual", req.SkipProbe)
		}()
		time.Sleep(80 * time.Millisecond)
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":      true,
			"started": true,
			"status":  b.IptvEngineStatusSnapshot(),
		})
		return
	}

	snap, err := b.RunIptvSync("manual", req.SkipProbe)
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     true,
		"stats":  snap.Stats,
		"status": b.IptvEngineStatusSnapshot(),
	})
}

func (b *Bridge) handleIptvEngineSourceTest(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 POST")
		return
	}
	var req struct {
		Source IptvSourceItem `json:"source"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 64*1024)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "请求参数无效")
		return
	}
	src := req.Source
	src.URL = strings.TrimSpace(src.URL)
	if src.URL == "" {
		writeErr(w, http.StatusBadRequest, "请先填写订阅源地址")
		return
	}
	if !strings.Contains(src.URL, "://") {
		src.URL = "http://" + src.URL
	}

	b.ensureIptvEngineLoaded()
	b.iptvEngine.mu.RLock()
	cfg := b.iptvEngine.cfg
	b.iptvEngine.mu.RUnlock()
	proxyServer, _ := b.resolveIptvProxyServer(cfg)

	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	text, latencyMs, err := b.fetchIptvSourceText(ctx, src, proxyServer, cfg.Proxy.Mode == "all" && proxyServer != "")
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":        false,
			"latencyMs": latencyMs,
			"error":     err.Error(),
		})
		return
	}
	parsed := parseIptvPlaylist(text, src)
	if len(parsed.Channels) == 0 {
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":        false,
			"latencyMs": latencyMs,
			"error":     "连接成功但未解析到有效频道（请确认返回 M3U / TXT / JSON）",
		})
		return
	}
	groups := make(map[string]bool)
	ipv4Count, ipv6Count, radioCount := 0, 0, 0
	var samples []string
	for _, ch := range parsed.Channels {
		groups[canonicalIptvGroup(ch.Group, ch.Name, ch.Kind)] = true
		if ch.Kind == "radio" {
			radioCount++
		}
		if len(samples) < 8 {
			samples = append(samples, ch.Name)
		}
		for _, u := range ch.URLs {
			if isIPv6StreamURL(u) {
				ipv6Count++
			} else {
				ipv4Count++
			}
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":         true,
		"format":     parsed.Format,
		"latencyMs":  latencyMs,
		"channels":   len(parsed.Channels),
		"groups":     len(groups),
		"ipv4Lines":  ipv4Count,
		"ipv6Lines":  ipv6Count,
		"radioCount": radioCount,
		"epgCount":   len(parsed.EPGUrls),
		"samples":    samples,
	})
}

func (b *Bridge) handleIptvEngineChannels(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 GET")
		return
	}
	b.ensureIptvEngineLoaded()
	m := b.iptvEngine
	m.mu.RLock()
	snap := m.snapshot
	cfg := m.cfg
	m.mu.RUnlock()

	if snap == nil {
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":      true,
			"groups":  []any{},
			"stats":   IptvSnapshotStats{},
			"relay":   cfg.RelayMode,
			"updated": 0,
		})
		return
	}

	groupFilter := strings.TrimSpace(r.URL.Query().Get("group"))
	kindFilter := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("kind")))
	kw := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("q")))

	var groupMeta []map[string]any
	var filtered []IptvGroupSnapshot
	for _, g := range snap.Groups {
		groupMeta = append(groupMeta, map[string]any{
			"name":  g.Name,
			"kind":  g.Kind,
			"count": len(g.Channels),
		})
		if groupFilter != "" && g.Name != groupFilter {
			continue
		}
		var chs []IptvChannelEntry
		for _, ch := range g.Channels {
			if kindFilter != "" && kindFilter != "all" && ch.Kind != kindFilter {
				continue
			}
			if kw != "" && !strings.Contains(strings.ToLower(ch.Name+" "+g.Name), kw) {
				continue
			}
			chs = append(chs, ch)
		}
		if len(chs) > 0 {
			filtered = append(filtered, IptvGroupSnapshot{
				Name:     g.Name,
				Kind:     g.Kind,
				Channels: chs,
			})
		}
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"ok":        true,
		"updated":   snap.UpdatedAt,
		"stats":     snap.Stats,
		"relayMode": cfg.RelayMode,
		"groupMeta": groupMeta,
		"groups":    filtered,
	})
}

func (b *Bridge) handleIptvEngineChannelProbe(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 POST")
		return
	}
	var req struct {
		ChannelID string `json:"channelId"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 8192)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "参数无效")
		return
	}
	b.ensureIptvEngineLoaded()
	m := b.iptvEngine
	m.mu.RLock()
	ch, ok := m.channelIndex[strings.TrimSpace(req.ChannelID)]
	cfg := m.cfg
	m.mu.RUnlock()
	if !ok {
		writeErr(w, http.StatusNotFound, "未找到该频道")
		return
	}

	proxyServer := ""
	if cfg.Proxy.Mode == "all" {
		proxyServer, _ = b.resolveIptvProxyServer(cfg)
	}
	client, _ := buildIptvHTTPClient(time.Duration(cfg.ProbeTimeoutSec)*time.Second, proxyServer)
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()

	outLines := make([]IptvStreamLine, len(ch.Lines))
	done := make(chan int, len(ch.Lines))
	for i, ln := range ch.Lines {
		go func(idx int, item IptvStreamLine) {
			outLines[idx] = probeIptvStreamLine(ctx, client, item)
			done <- idx
		}(i, ln)
	}
	for range ch.Lines {
		<-done
	}
	sortLinesByQuality(outLines, cfg.IPPreference)

	// 同步回写内存快照
	m.mu.Lock()
	if m.snapshot != nil {
		for gi := range m.snapshot.Groups {
			for ci := range m.snapshot.Groups[gi].Channels {
				if m.snapshot.Groups[gi].Channels[ci].ID == ch.ID {
					m.snapshot.Groups[gi].Channels[ci].Lines = outLines
					m.channelIndex[ch.ID] = m.snapshot.Groups[gi].Channels[ci]
					break
				}
			}
		}
	}
	m.mu.Unlock()

	writeJSON(w, http.StatusOK, map[string]any{
		"ok":    true,
		"lines": outLines,
	})
}

func (b *Bridge) handleIptvEngineProxyTest(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 POST")
		return
	}
	var req struct {
		FollowDanmuProxy bool   `json:"followDanmuProxy"`
		Server           string `json:"server"`
	}
	_ = json.NewDecoder(io.LimitReader(r.Body, 8192)).Decode(&req)

	proxyServer := strings.TrimSpace(req.Server)
	if req.FollowDanmuProxy {
		dp := b.readBuiltinDanmuProxyConfig()
		if dp.Enabled && strings.TrimSpace(dp.Server) != "" {
			proxyServer = strings.TrimSpace(dp.Server)
		}
	}
	client, err := buildIptvHTTPClient(10*time.Second, proxyServer)
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}

	targets := []struct {
		name string
		url  string
	}{
		{"GitHub Raw（海外源订阅）", "https://raw.githubusercontent.com/fanmingming/live/main/tv/m3u/ipv6.m3u"},
		{"iptv-org（全球公开台）", "https://iptv-org.github.io/iptv/languages/zho.m3u"},
	}

	results := make([]BuiltinDanmuProxyProbeItem, len(targets))
	done := make(chan int, len(targets))
	for i, tgt := range targets {
		go func(idx int, name, rawURL string) {
			start := time.Now()
			ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
			defer cancel()
			hreq, herr := http.NewRequestWithContext(ctx, http.MethodHead, rawURL, nil)
			if herr != nil {
				results[idx] = BuiltinDanmuProxyProbeItem{Name: name, Target: rawURL, Error: herr.Error()}
				done <- idx
				return
			}
			hreq.Header.Set("User-Agent", "AniBox/1.0")
			resp, derr := client.Do(hreq)
			lat := time.Since(start).Milliseconds()
			if derr != nil {
				results[idx] = BuiltinDanmuProxyProbeItem{Name: name, Target: rawURL, LatencyMs: lat, Error: derr.Error()}
				done <- idx
				return
			}
			_ = resp.Body.Close()
			results[idx] = BuiltinDanmuProxyProbeItem{
				Name:       name,
				Target:     rawURL,
				OK:         resp.StatusCode >= 200 && resp.StatusCode < 400,
				StatusCode: resp.StatusCode,
				LatencyMs:  lat,
			}
			done <- idx
		}(i, tgt.name, tgt.url)
	}
	for range targets {
		<-done
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":      true,
		"via":     proxyServer != "",
		"results": results,
	})
}

func (b *Bridge) handleIptvEngineLogs(w http.ResponseWriter, r *http.Request) {
	b.ensureIptvEngineLoaded()
	switch r.Method {
	case http.MethodGet:
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":   true,
			"logs": b.iptvEngine.getLogs(),
		})
	case http.MethodPost:
		if !isBuiltinDanmuAdminRequest(r) {
			writeErr(w, http.StatusForbidden, "仅管理员可清空日志")
			return
		}
		b.iptvEngine.clearLogs()
		writeJSON(w, http.StatusOK, map[string]any{"ok": true})
	default:
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 GET / POST")
	}
}

func (b *Bridge) handleIptvEngineWebRelay(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	b.serveIptvRelay(w, r, "/app/anibox/api/bridge/iptv-engine/relay", "")
}

// ───────────────────────── 标准公开订阅出口（/iptv/*）─────────────────────────

func requestOriginBase(r *http.Request) string {
	scheme := "http"
	if r.TLS != nil || strings.EqualFold(r.Header.Get("X-Forwarded-Proto"), "https") {
		scheme = "https"
	}
	host := r.Host
	if host == "" {
		return ""
	}
	return scheme + "://" + host
}

// IptvPublicHandler 处理 /iptv/* 与 /app/anibox/iptv/* 公开订阅路由（兼容所有第三方播放器及跨端订阅）。
// 支持：
//   - GET /iptv/playlist.m3u （或 /iptv/<token>/playlist.m3u、/iptv/interface.m3u）
//   - GET /iptv/playlist.txt
//   - GET /iptv/channels.json
//   - GET /iptv/epg.xml
//   - GET /iptv/relay
func (b *Bridge) IptvPublicHandler(stripPrefix string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		b.ensureIptvEngineLoaded()
		m := b.iptvEngine
		m.mu.RLock()
		cfg := m.cfg
		snap := m.snapshot
		m.mu.RUnlock()

		if !cfg.Enabled {
			writeErr(w, http.StatusServiceUnavailable, "内置 IPTV 直播源引擎未启用")
			return
		}

		rest := strings.TrimPrefix(r.URL.Path, stripPrefix)
		rest = strings.TrimPrefix(rest, "/")

		// 支持路径令牌 /iptv/<token>/playlist.m3u 或查询参数 ?token=<token>
		suppliedToken := strings.TrimSpace(r.URL.Query().Get("token"))
		if cfg.Token != "" {
			if strings.HasPrefix(rest, cfg.Token+"/") {
				suppliedToken = cfg.Token
				rest = strings.TrimPrefix(rest, cfg.Token+"/")
			}
			if suppliedToken != cfg.Token {
				writeErr(w, http.StatusUnauthorized, "缺少或无效的 IPTV 访问令牌")
				return
			}
		}

		baseURL := requestOriginBase(r)
		relayParam := strings.TrimSpace(r.URL.Query().Get("relay"))
		useRelay := cfg.RelayMode == "all"
		if relayParam == "1" || strings.EqualFold(relayParam, "true") {
			useRelay = true
		} else if relayParam == "0" || strings.EqualFold(relayParam, "false") {
			useRelay = false
		}
		ipFilter := strings.TrimSpace(r.URL.Query().Get("ipv"))
		groupFilter := strings.TrimSpace(r.URL.Query().Get("group"))
		kindFilter := strings.TrimSpace(r.URL.Query().Get("type"))

		switch rest {
		case "", "playlist.m3u", "playlist.m3u8", "interface.m3u", "m3u":
			w.Header().Set("Content-Type", "audio/x-mpegurl; charset=utf-8")
			w.Header().Set("Content-Disposition", `inline; filename="anibox-iptv.m3u"`)
			w.Header().Set("Cache-Control", "no-cache")
			w.WriteHeader(http.StatusOK)
			_, _ = io.WriteString(w, renderIptvM3U(snap, baseURL, cfg.Token, useRelay, ipFilter, groupFilter, kindFilter))

		case "playlist.txt", "txt":
			w.Header().Set("Content-Type", "text/plain; charset=utf-8")
			w.Header().Set("Cache-Control", "no-cache")
			w.WriteHeader(http.StatusOK)
			_, _ = io.WriteString(w, renderIptvTXT(snap, baseURL, cfg.Token, useRelay, ipFilter, groupFilter, kindFilter))

		case "channels.json", "json":
			writeJSON(w, http.StatusOK, b.buildIptvChannelsPayload(snap, baseURL, cfg.Token, useRelay))

		case "epg.xml", "epg":
			data, err := b.fetchCachedEPGXML(r.Context())
			if err != nil {
				http.Error(w, err.Error(), http.StatusBadGateway)
				return
			}
			w.Header().Set("Content-Type", "application/xml; charset=utf-8")
			w.Header().Set("Cache-Control", "public, max-age=1800")
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write(data)

		case "relay":
			b.serveIptvRelay(w, r, stripPrefix+"/relay", cfg.Token)

		default:
			http.NotFound(w, r)
		}
	}
}

func (b *Bridge) buildIptvChannelsPayloadForWeb(snap *IptvEngineSnapshot, useWebRelay bool) map[string]any {
	if snap == nil {
		return b.buildIptvChannelsPayload(nil, "", "", false)
	}
	if !useWebRelay {
		return b.buildIptvChannelsPayload(snap, "", "", false)
	}
	groups := make([]map[string]any, 0, len(snap.Groups))
	for _, g := range snap.Groups {
		chs := make([]map[string]any, 0, len(g.Channels))
		for _, ch := range g.Channels {
			urls := make([]string, 0, len(ch.Lines))
			for li := range ch.Lines {
				urls = append(urls, fmt.Sprintf("/app/anibox/api/bridge/iptv-engine/relay?id=%s&line=%d", ch.ID, li))
			}
			if len(urls) == 0 {
				continue
			}
			chs = append(chs, map[string]any{
				"id":    ch.ID,
				"name":  ch.Name,
				"logo":  ch.Logo,
				"kind":  ch.Kind,
				"url":   urls[0],
				"urls":  urls,
				"lines": ch.Lines,
			})
		}
		if len(chs) == 0 {
			continue
		}
		groups = append(groups, map[string]any{
			"name":     g.Name,
			"kind":     g.Kind,
			"channels": chs,
		})
	}
	return map[string]any{
		"updated":   snap.UpdatedAt,
		"groups":    groups,
		"sources":   snap.Stats.SourcesOK,
		"multiLine": snap.Stats.MultiLineCount,
		"custom":    true,
		"engine":    true,
		"stats":     snap.Stats,
		"epgUrls":   snap.EPGUrls,
	}
}

func (b *Bridge) buildIptvChannelsPayload(snap *IptvEngineSnapshot, baseURL, token string, relay bool) map[string]any {
	if snap == nil {
		return map[string]any{
			"updated":   0,
			"groups":    []any{},
			"sources":   0,
			"multiLine": 0,
			"custom":    true,
			"engine":    true,
		}
	}
	groups := make([]map[string]any, 0, len(snap.Groups))
	for _, g := range snap.Groups {
		chs := make([]map[string]any, 0, len(g.Channels))
		for _, ch := range g.Channels {
			urls := make([]string, 0, len(ch.Lines))
			var ua, ref string
			for li, ln := range ch.Lines {
				urls = append(urls, buildIptvStreamExportURL(baseURL, token, ch.ID, li, ln, relay))
				if ua == "" && ln.UserAgent != "" {
					ua = ln.UserAgent
				}
				if ref == "" && ln.Referer != "" {
					ref = ln.Referer
				}
			}
			if len(urls) == 0 {
				continue
			}
			item := map[string]any{
				"id":    ch.ID,
				"name":  ch.Name,
				"logo":  ch.Logo,
				"kind":  ch.Kind,
				"url":   urls[0],
				"urls":  urls,
				"lines": ch.Lines,
			}
			if ua != "" {
				item["ua"] = ua
			}
			if ref != "" {
				item["referer"] = ref
			}
			chs = append(chs, item)
		}
		if len(chs) == 0 {
			continue
		}
		groups = append(groups, map[string]any{
			"name":     g.Name,
			"kind":     g.Kind,
			"channels": chs,
		})
	}
	return map[string]any{
		"updated":   snap.UpdatedAt,
		"groups":    groups,
		"sources":   snap.Stats.SourcesOK,
		"multiLine": snap.Stats.MultiLineCount,
		"custom":    true,
		"engine":    true,
		"stats":     snap.Stats,
		"epgUrls":   snap.EPGUrls,
	}
}

// ───────────────────────── 对外 /api/v1/iptv/** 跨端授权接口 ─────────────────────────

// handleV1IptvProxy 供桌面端 / 手机端 / TV 端通过 ABK1_ 授权码访问 NAS 内置 IPTV 引擎。
func (b *Bridge) handleV1IptvProxy(w http.ResponseWriter, r *http.Request) {
	if _, body, ok := b.verifyExternalClientAuth(w, r, true); !ok {
		return
	} else {
		b.ensureIptvEngineLoaded()
		m := b.iptvEngine
		m.mu.RLock()
		cfg := m.cfg
		snap := m.snapshot
		m.mu.RUnlock()

		rest := strings.TrimPrefix(r.URL.Path, "/api/v1/iptv/")
		rest = strings.TrimPrefix(rest, "/")
		baseURL := requestOriginBase(r)
		useRelay := cfg.RelayMode == "all" || r.URL.Query().Get("relay") == "1"

		switch rest {
		case "status":
			writeClientAPIJSON(w, map[string]any{
				"status":      b.IptvEngineStatusSnapshot(),
				"playlistM3U": "/iptv/playlist.m3u",
				"playlistTXT": "/iptv/playlist.txt",
				"epgXML":      "/iptv/epg.xml",
			})
		case "channels":
			writeClientAPIJSON(w, b.buildIptvChannelsPayload(snap, baseURL, cfg.Token, useRelay))
		case "playlist.m3u":
			w.Header().Set("Content-Type", "audio/x-mpegurl; charset=utf-8")
			w.WriteHeader(http.StatusOK)
			_, _ = io.WriteString(w, renderIptvM3U(snap, baseURL, cfg.Token, useRelay, r.URL.Query().Get("ipv"), r.URL.Query().Get("group"), r.URL.Query().Get("type")))
		case "playlist.txt":
			w.Header().Set("Content-Type", "text/plain; charset=utf-8")
			w.WriteHeader(http.StatusOK)
			_, _ = io.WriteString(w, renderIptvTXT(snap, baseURL, cfg.Token, useRelay, r.URL.Query().Get("ipv"), r.URL.Query().Get("group"), r.URL.Query().Get("type")))
		case "probe":
			var req struct {
				URLs []string `json:"urls"`
			}
			_ = json.Unmarshal(body, &req)
			writeClientAPIJSON(w, map[string]any{
				"picked": iptvPlayProbe(req.URLs),
			})
		default:
			writeClientAPIError(w, http.StatusNotFound, 4004, "未知的 IPTV 接口路径")
		}
	}
}
