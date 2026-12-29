// Package bridge —— music_online.go：服务端在线音乐源接入与跨端代理引擎。
//
// 职责：
//  1. 由服务器端（AniBox NAS / Web 端）统一承载在线音乐源配置、聚合检索、播放地址解析、
//     LRC 歌词拉取、高清封面代理与防盗链 Range 音频流转发，避免客户端重复造轮子与直连受限；
//  2. 开箱即用对接社区公开音乐聚合接口（GDStudio API：netease/kuwo/kugou/migu/joox/tidal/ytmusic），
//     同时支持自定义 GDStudio / Meting 兼容 API 地址，内置短时响应缓存降低上游 429 限流风险；
//  3. 对内暴露 `/app/anibox/api/bridge/music-online/*` 供 Web 端设置中心配置、连通性测试与试搜；
//  4. 对外暴露 `/api/v1/music-online/*`（ABK1_ 授权码）供 Android 手机端与桌面端直接调用。
package bridge

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	musicOnlineSettingEnabled   = "music_online_enabled"
	musicOnlineSettingProvider  = "music_online_provider"
	musicOnlineSettingSource    = "music_online_source"
	musicOnlineSettingCustomAPI = "music_online_custom_api"
	musicOnlineSettingQuality   = "music_online_quality"

	defaultGDStudioAPI = "https://music-api.gdstudio.xyz/api.php"
)

// MusicOnlineConfig 服务端在线音乐源配置快照。
type MusicOnlineConfig struct {
	Enabled   bool   `json:"enabled"`
	Provider  string `json:"provider"`  // "gdstudio" | "meting"
	Source    string `json:"source"`    // "netease" | "tencent" | "kugou" | "kuwo" | "migu" | "joox" | "ytmusic" | "tidal"
	CustomAPI string `json:"customApi"` // 可选自定义上游接口 URL
	Quality   string `json:"quality"`   // "128" | "192" | "320" | "740" | "999"
}

// MusicOnlineTrack 统一在线曲目结构。
type MusicOnlineTrack struct {
	ID       string   `json:"id"`
	Title    string   `json:"title"`
	Artist   string   `json:"artist"`
	Artists  []string `json:"artists"`
	Album    string   `json:"album"`
	Source   string   `json:"source"`
	PicID    string   `json:"picId,omitempty"`
	UrlID    string   `json:"urlId,omitempty"`
	LyricID  string   `json:"lyricId,omitempty"`
	CoverURL string   `json:"coverUrl,omitempty"`
	Duration int64    `json:"durationMs,omitempty"`
}

type musicCacheItem struct {
	val       any
	expiresAt time.Time
}

var (
	musicOnlineCacheMu sync.RWMutex
	musicOnlineCache   = map[string]musicCacheItem{}
)

func musicCacheGet(key string) (any, bool) {
	musicOnlineCacheMu.RLock()
	it, ok := musicOnlineCache[key]
	musicOnlineCacheMu.RUnlock()
	if !ok || time.Now().After(it.expiresAt) {
		return nil, false
	}
	return it.val, true
}

func musicCacheSet(key string, val any, ttl time.Duration) {
	musicOnlineCacheMu.Lock()
	if len(musicOnlineCache) > 512 {
		now := time.Now()
		for k, v := range musicOnlineCache {
			if now.After(v.expiresAt) {
				delete(musicOnlineCache, k)
			}
		}
	}
	musicOnlineCache[key] = musicCacheItem{val: val, expiresAt: time.Now().Add(ttl)}
	musicOnlineCacheMu.Unlock()
}

// MusicOnlineConfigSnapshot 读取当前在线音乐源配置（默认开启 GDStudio 网易云 320k，开箱即用）。
func (b *Bridge) MusicOnlineConfigSnapshot() MusicOnlineConfig {
	enabled := true
	if raw := strings.TrimSpace(getSetting(b.cfg, musicOnlineSettingEnabled)); raw != "" {
		enabled = raw == "1" || strings.EqualFold(raw, "true")
	}
	provider := strings.ToLower(strings.TrimSpace(getSetting(b.cfg, musicOnlineSettingProvider)))
	if provider != "gdstudio" && provider != "meting" {
		provider = "gdstudio"
	}
	source := strings.ToLower(strings.TrimSpace(getSetting(b.cfg, musicOnlineSettingSource)))
	if source == "" {
		source = "netease"
	}
	customAPI := strings.TrimSpace(getSetting(b.cfg, musicOnlineSettingCustomAPI))
	quality := strings.TrimSpace(getSetting(b.cfg, musicOnlineSettingQuality))
	switch quality {
	case "128", "192", "320", "740", "999":
	default:
		quality = "320"
	}
	return MusicOnlineConfig{
		Enabled:   enabled,
		Provider:  provider,
		Source:    source,
		CustomAPI: customAPI,
		Quality:   quality,
	}
}

func (b *Bridge) saveMusicOnlineConfig(cfg MusicOnlineConfig) MusicOnlineConfig {
	if cfg.Provider != "gdstudio" && cfg.Provider != "meting" {
		cfg.Provider = "gdstudio"
	}
	cfg.Source = strings.ToLower(strings.TrimSpace(cfg.Source))
	if cfg.Source == "" {
		cfg.Source = "netease"
	}
	cfg.CustomAPI = strings.TrimSpace(cfg.CustomAPI)
	switch strings.TrimSpace(cfg.Quality) {
	case "128", "192", "320", "740", "999":
		cfg.Quality = strings.TrimSpace(cfg.Quality)
	default:
		cfg.Quality = "320"
	}
	enVal := "0"
	if cfg.Enabled {
		enVal = "1"
	}
	_ = b.cfg.SetSetting(musicOnlineSettingEnabled, enVal)
	_ = b.cfg.SetSetting(musicOnlineSettingProvider, cfg.Provider)
	_ = b.cfg.SetSetting(musicOnlineSettingSource, cfg.Source)
	_ = b.cfg.SetSetting(musicOnlineSettingCustomAPI, cfg.CustomAPI)
	_ = b.cfg.SetSetting(musicOnlineSettingQuality, cfg.Quality)
	return cfg
}

func (b *Bridge) musicOnlineUpstreamBase(cfg MusicOnlineConfig) string {
	if cfg.CustomAPI != "" {
		if u, err := url.Parse(cfg.CustomAPI); err == nil && (u.Scheme == "http" || u.Scheme == "https") && u.Host != "" {
			return cfg.CustomAPI
		}
	}
	return defaultGDStudioAPI
}

func (b *Bridge) fetchUpstreamJSON(rawURL string) ([]byte, int, error) {
	req, err := http.NewRequest(http.MethodGet, rawURL, nil)
	if err != nil {
		return nil, 0, err
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
	req.Header.Set("Accept", "application/json,text/plain,*/*")
	resp, err := b.client.Do(req)
	if err != nil {
		return nil, 0, err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	return body, resp.StatusCode, err
}

func (b *Bridge) musicOnlineSearchTracks(cfg MusicOnlineConfig, query, source string, page, count int) ([]MusicOnlineTrack, error) {
	q := strings.TrimSpace(query)
	if q == "" {
		return []MusicOnlineTrack{}, nil
	}
	src := strings.ToLower(strings.TrimSpace(source))
	if src == "" {
		src = cfg.Source
	}
	if page < 1 {
		page = 1
	}
	if count <= 0 || count > 50 {
		count = 20
	}

	cacheKey := fmt.Sprintf("search:%s:%s:%s:%d:%d", cfg.Provider, src, q, page, count)
	if cached, ok := musicCacheGet(cacheKey); ok {
		if list, ok2 := cached.([]MusicOnlineTrack); ok2 {
			return list, nil
		}
	}

	base := b.musicOnlineUpstreamBase(cfg)
	var list []MusicOnlineTrack
	if cfg.Provider == "meting" && cfg.CustomAPI != "" {
		u, err := url.Parse(base)
		if err != nil {
			return nil, err
		}
		qs := u.Query()
		qs.Set("server", src)
		qs.Set("type", "search")
		qs.Set("id", q)
		u.RawQuery = qs.Encode()
		body, st, err := b.fetchUpstreamJSON(u.String())
		if err != nil {
			return nil, err
		}
		if st >= 400 {
			return nil, fmt.Errorf("上游 Meting 返回 HTTP %d", st)
		}
		var rows []map[string]any
		if err := json.Unmarshal(body, &rows); err != nil {
			return nil, fmt.Errorf("解析 Meting 搜索响应失败: %w", err)
		}
		for _, r := range rows {
			id := fmt.Sprint(r["id"])
			title := strings.TrimSpace(fmt.Sprint(r["name"]))
			if title == "" || title == "<nil>" {
				title = strings.TrimSpace(fmt.Sprint(r["title"]))
			}
			artist := strings.TrimSpace(fmt.Sprint(r["artist"]))
			if artist == "" || artist == "<nil>" {
				artist = strings.TrimSpace(fmt.Sprint(r["author"]))
			}
			cover := strings.TrimSpace(fmt.Sprint(r["pic"]))
			if cover == "<nil>" {
				cover = ""
			}
			urlField := strings.TrimSpace(fmt.Sprint(r["url"]))
			if urlField == "<nil>" {
				urlField = ""
			}
			lrcField := strings.TrimSpace(fmt.Sprint(r["lrc"]))
			if lrcField == "<nil>" {
				lrcField = ""
			}
			if title == "" {
				continue
			}
			list = append(list, MusicOnlineTrack{
				ID:       id,
				Title:    title,
				Artist:   artist,
				Artists:  splitArtists(artist),
				Album:    strings.TrimSpace(fmt.Sprint(r["album"])),
				Source:   src,
				PicID:    cover,
				UrlID:    urlField,
				LyricID:  lrcField,
				CoverURL: cover,
			})
		}
	} else {
		// GDStudio 聚合接口协议
		u, err := url.Parse(base)
		if err != nil {
			return nil, err
		}
		qs := u.Query()
		qs.Set("types", "search")
		qs.Set("source", src)
		qs.Set("name", q)
		qs.Set("count", strconv.Itoa(count))
		qs.Set("pages", strconv.Itoa(page))
		u.RawQuery = qs.Encode()
		body, st, err := b.fetchUpstreamJSON(u.String())
		if err != nil {
			return nil, err
		}
		if st >= 400 {
			// 自动降级到网易云公开搜索接口，确保搜索可用
			if fallback, fbErr := b.fallbackNeteaseSearch(q, page, count); fbErr == nil && len(fallback) > 0 {
				musicCacheSet(cacheKey, fallback, 3*time.Minute)
				return fallback, nil
			}
			return nil, fmt.Errorf("上游音乐源返回 HTTP %d", st)
		}
		var rows []struct {
			ID      any      `json:"id"`
			Name    string   `json:"name"`
			Artist  []string `json:"artist"`
			Album   string   `json:"album"`
			PicID   any      `json:"pic_id"`
			UrlID   any      `json:"url_id"`
			LyricID any      `json:"lyric_id"`
			Source  string   `json:"source"`
		}
		if err := json.Unmarshal(body, &rows); err != nil {
			return nil, fmt.Errorf("解析音乐搜索结果失败: %w", err)
		}
		for _, r := range rows {
			idStr := anyToString(r.ID)
			if idStr == "" || strings.TrimSpace(r.Name) == "" {
				continue
			}
			trackSrc := strings.TrimSpace(r.Source)
			if trackSrc == "" {
				trackSrc = src
			}
			urlID := anyToString(r.UrlID)
			if urlID == "" {
				urlID = idStr
			}
			lyricID := anyToString(r.LyricID)
			if lyricID == "" {
				lyricID = idStr
			}
			picID := anyToString(r.PicID)
			list = append(list, MusicOnlineTrack{
				ID:      idStr,
				Title:   strings.TrimSpace(r.Name),
				Artist:  strings.Join(r.Artist, " / "),
				Artists: r.Artist,
				Album:   strings.TrimSpace(r.Album),
				Source:  trackSrc,
				PicID:   picID,
				UrlID:   urlID,
				LyricID: lyricID,
			})
		}
	}

	musicCacheSet(cacheKey, list, 3*time.Minute)
	return list, nil
}

func (b *Bridge) fallbackNeteaseSearch(q string, page, count int) ([]MusicOnlineTrack, error) {
	offset := (page - 1) * count
	rawURL := fmt.Sprintf(
		"https://music.163.com/api/search/get/web?s=%s&type=1&offset=%d&limit=%d",
		url.QueryEscape(q), offset, count,
	)
	body, st, err := b.fetchUpstreamJSON(rawURL)
	if err != nil || st >= 400 {
		return nil, fmt.Errorf("netease fallback failed: status=%d err=%v", st, err)
	}
	var resp struct {
		Result struct {
			Songs []struct {
				ID       int64  `json:"id"`
				Name     string `json:"name"`
				Duration int64  `json:"duration"`
				Artists  []struct {
					Name string `json:"name"`
				} `json:"artists"`
				Album struct {
					Name      string `json:"name"`
					PicURL    string `json:"picUrl"`
					BlurPic   string `json:"blurPicUrl"`
					PicID     int64  `json:"picId"`
				} `json:"album"`
			} `json:"songs"`
		} `json:"result"`
	}
	if err := json.Unmarshal(body, &resp); err != nil {
		return nil, err
	}
	out := make([]MusicOnlineTrack, 0, len(resp.Result.Songs))
	for _, s := range resp.Result.Songs {
		idStr := strconv.FormatInt(s.ID, 10)
		arts := make([]string, 0, len(s.Artists))
		for _, a := range s.Artists {
			if strings.TrimSpace(a.Name) != "" {
				arts = append(arts, strings.TrimSpace(a.Name))
			}
		}
		cover := strings.TrimSpace(s.Album.PicURL)
		if cover == "" {
			cover = strings.TrimSpace(s.Album.BlurPic)
		}
		picID := ""
		if s.Album.PicID > 0 {
			picID = strconv.FormatInt(s.Album.PicID, 10)
		}
		out = append(out, MusicOnlineTrack{
			ID:       idStr,
			Title:    strings.TrimSpace(s.Name),
			Artist:   strings.Join(arts, " / "),
			Artists:  arts,
			Album:    strings.TrimSpace(s.Album.Name),
			Source:   "netease",
			PicID:    picID,
			UrlID:    idStr,
			LyricID:  idStr,
			CoverURL: cover,
			Duration: s.Duration,
		})
	}
	return out, nil
}

func (b *Bridge) musicOnlineResolveAudioURL(cfg MusicOnlineConfig, id, source, quality string) (string, int, error) {
	if strings.HasPrefix(id, "http://") || strings.HasPrefix(id, "https://") {
		return id, 320, nil
	}
	src := strings.ToLower(strings.TrimSpace(source))
	if src == "" {
		src = cfg.Source
	}
	br := strings.TrimSpace(quality)
	if br == "" {
		br = cfg.Quality
	}
	cacheKey := fmt.Sprintf("url:%s:%s:%s:%s", cfg.Provider, src, id, br)
	if cached, ok := musicCacheGet(cacheKey); ok {
		if pair, ok2 := cached.(struct {
			URL string
			BR  int
		}); ok2 {
			return pair.URL, pair.BR, nil
		}
	}

	base := b.musicOnlineUpstreamBase(cfg)
	u, err := url.Parse(base)
	if err != nil {
		return "", 0, err
	}
	qs := u.Query()
	qs.Set("types", "url")
	qs.Set("source", src)
	qs.Set("id", id)
	qs.Set("br", br)
	u.RawQuery = qs.Encode()
	body, st, err := b.fetchUpstreamJSON(u.String())
	if err != nil {
		return "", 0, err
	}
	if st >= 400 {
		return "", 0, fmt.Errorf("上游取流返回 HTTP %d", st)
	}
	var res struct {
		URL string `json:"url"`
		BR  any    `json:"br"`
	}
	if err := json.Unmarshal(body, &res); err != nil {
		return "", 0, err
	}
	audioURL := strings.TrimSpace(res.URL)
	if audioURL == "" {
		return "", 0, fmt.Errorf("未获取到可用播放地址")
	}
	if strings.HasPrefix(audioURL, "http://") && strings.Contains(audioURL, "music.126.net") {
		audioURL = "https://" + strings.TrimPrefix(audioURL, "http://")
	}
	brNum, _ := strconv.Atoi(anyToString(res.BR))
	musicCacheSet(cacheKey, struct {
		URL string
		BR  int
	}{URL: audioURL, BR: brNum}, 10*time.Minute)
	return audioURL, brNum, nil
}

func (b *Bridge) musicOnlineResolveCoverURL(cfg MusicOnlineConfig, picID, source string, size int) (string, error) {
	if strings.HasPrefix(picID, "http://") || strings.HasPrefix(picID, "https://") {
		return picID, nil
	}
	if strings.TrimSpace(picID) == "" {
		return "", fmt.Errorf("缺少 picId")
	}
	src := strings.ToLower(strings.TrimSpace(source))
	if src == "" {
		src = cfg.Source
	}
	if size <= 0 {
		size = 500
	}
	cacheKey := fmt.Sprintf("pic:%s:%s:%s:%d", cfg.Provider, src, picID, size)
	if cached, ok := musicCacheGet(cacheKey); ok {
		if s, ok2 := cached.(string); ok2 {
			return s, nil
		}
	}
	base := b.musicOnlineUpstreamBase(cfg)
	u, err := url.Parse(base)
	if err != nil {
		return "", err
	}
	qs := u.Query()
	qs.Set("types", "pic")
	qs.Set("source", src)
	qs.Set("id", picID)
	qs.Set("size", strconv.Itoa(size))
	u.RawQuery = qs.Encode()
	body, st, err := b.fetchUpstreamJSON(u.String())
	if err != nil {
		return "", err
	}
	if st >= 400 {
		return "", fmt.Errorf("上游封面返回 HTTP %d", st)
	}
	var res struct {
		URL string `json:"url"`
	}
	if err := json.Unmarshal(body, &res); err != nil {
		return "", err
	}
	out := strings.TrimSpace(res.URL)
	if out == "" {
		return "", fmt.Errorf("未获取到封面地址")
	}
	musicCacheSet(cacheKey, out, 30*time.Minute)
	return out, nil
}

func (b *Bridge) musicOnlineResolveLyric(cfg MusicOnlineConfig, lyricID, source string) (string, string, error) {
	if strings.TrimSpace(lyricID) == "" {
		return "", "", nil
	}
	src := strings.ToLower(strings.TrimSpace(source))
	if src == "" {
		src = cfg.Source
	}
	cacheKey := fmt.Sprintf("lrc:%s:%s:%s", cfg.Provider, src, lyricID)
	if cached, ok := musicCacheGet(cacheKey); ok {
		if pair, ok2 := cached.([2]string); ok2 {
			return pair[0], pair[1], nil
		}
	}
	base := b.musicOnlineUpstreamBase(cfg)
	u, err := url.Parse(base)
	if err != nil {
		return "", "", err
	}
	qs := u.Query()
	qs.Set("types", "lyric")
	qs.Set("source", src)
	qs.Set("id", lyricID)
	u.RawQuery = qs.Encode()
	body, st, err := b.fetchUpstreamJSON(u.String())
	if err != nil {
		return "", "", err
	}
	if st >= 400 {
		return "", "", fmt.Errorf("上游歌词返回 HTTP %d", st)
	}
	var res struct {
		Lyric  string `json:"lyric"`
		TLyric string `json:"tlyric"`
	}
	if err := json.Unmarshal(body, &res); err != nil {
		return "", "", err
	}
	musicCacheSet(cacheKey, [2]string{res.Lyric, res.TLyric}, 30*time.Minute)
	return res.Lyric, res.TLyric, nil
}

func (b *Bridge) proxyRemoteMedia(w http.ResponseWriter, r *http.Request, targetURL string) {
	req, err := http.NewRequestWithContext(r.Context(), http.MethodGet, targetURL, nil)
	if err != nil {
		http.Error(w, "bad target url", http.StatusBadGateway)
		return
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
	if rng := r.Header.Get("Range"); rng != "" {
		req.Header.Set("Range", rng)
	}
	if strings.Contains(targetURL, "music.126.net") {
		req.Header.Set("Referer", "https://music.163.com/")
	}
	resp, err := b.client.Do(req)
	if err != nil {
		http.Error(w, "upstream error: "+err.Error(), http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()
	for _, h := range []string{"Content-Type", "Content-Length", "Content-Range", "Accept-Ranges", "Cache-Control", "ETag"} {
		if v := resp.Header.Get(h); v != "" {
			w.Header().Set(h, v)
		}
	}
	w.WriteHeader(resp.StatusCode)
	_, _ = io.Copy(w, resp.Body)
}

func anyToString(v any) string {
	switch x := v.(type) {
	case nil:
		return ""
	case string:
		return strings.TrimSpace(x)
	case float64:
		if x == float64(int64(x)) {
			return strconv.FormatInt(int64(x), 10)
		}
		return strconv.FormatFloat(x, 'f', -1, 64)
	case int64:
		return strconv.FormatInt(x, 10)
	case int:
		return strconv.Itoa(x)
	default:
		return strings.TrimSpace(fmt.Sprint(x))
	}
}

func splitArtists(s string) []string {
	s = strings.TrimSpace(s)
	if s == "" {
		return nil
	}
	parts := strings.FieldsFunc(s, func(r rune) bool {
		return r == '/' || r == ',' || r == '、'
	})
	out := make([]string, 0, len(parts))
	for _, p := range parts {
		if t := strings.TrimSpace(p); t != "" {
			out = append(out, t)
		}
	}
	return out
}

// ───────────────────────── Web 管理端路由（/app/anibox/api/bridge/music-online/*） ─────────────────────────

func (b *Bridge) MountMusicOnline(mux *http.ServeMux) {
	mux.HandleFunc("/app/anibox/api/bridge/music-online/status", b.handleWebMusicOnlineStatus)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/config", b.handleWebMusicOnlineConfig)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/test", b.handleWebMusicOnlineTest)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/search", b.handleWebMusicOnlineSearch)
}

func (b *Bridge) handleWebMusicOnlineStatus(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	cfg := b.MusicOnlineConfigSnapshot()
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"config":   cfg,
		"endpoint": "/api/v1/music-online",
	})
}

func (b *Bridge) handleWebMusicOnlineConfig(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req MusicOnlineConfig
	if err := json.NewDecoder(io.LimitReader(r.Body, 16*1024)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	saved := b.saveMusicOnlineConfig(req)
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     true,
		"config": saved,
	})
}

func (b *Bridge) handleWebMusicOnlineTest(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost && r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	cfg := b.MusicOnlineConfigSnapshot()
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" {
		q = "晴天"
	}
	start := time.Now()
	tracks, err := b.musicOnlineSearchTracks(cfg, q, cfg.Source, 1, 5)
	ms := time.Since(start).Milliseconds()
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":      false,
			"error":   err.Error(),
			"latency": ms,
		})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":      true,
		"count":   len(tracks),
		"latency": ms,
		"sample":  tracks,
	})
}

func (b *Bridge) handleWebMusicOnlineSearch(w http.ResponseWriter, r *http.Request) {
	cfg := b.MusicOnlineConfigSnapshot()
	if !cfg.Enabled {
		writeErr(w, http.StatusServiceUnavailable, "服务端在线音乐源未启用")
		return
	}
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	src := strings.TrimSpace(r.URL.Query().Get("source"))
	page, _ := strconv.Atoi(r.URL.Query().Get("page"))
	count, _ := strconv.Atoi(r.URL.Query().Get("count"))
	list, err := b.musicOnlineSearchTracks(cfg, q, src, page, count)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "list": list})
}

// ───────────────────────── 对外跨端接口（/api/v1/music-online/*，ABK1_ 鉴权） ─────────────────────────

func (b *Bridge) handleV1MusicOnline(w http.ResponseWriter, r *http.Request) {
	if _, _, ok := b.verifyExternalClientAuth(w, r, true); !ok {
		return
	}
	cfg := b.MusicOnlineConfigSnapshot()
	sub := strings.TrimPrefix(r.URL.Path, "/api/v1/music-online")
	sub = strings.Trim(sub, "/")

	switch sub {
	case "", "status":
		writeClientAPIJSON(w, map[string]any{
			"enabled":  cfg.Enabled,
			"provider": cfg.Provider,
			"source":   cfg.Source,
			"quality":  cfg.Quality,
			"ready":    cfg.Enabled,
		})
	case "search":
		if !cfg.Enabled {
			writeClientAPIError(w, http.StatusServiceUnavailable, 5101, "NAS 服务端在线音乐源未启用")
			return
		}
		q := strings.TrimSpace(r.URL.Query().Get("q"))
		src := strings.TrimSpace(r.URL.Query().Get("source"))
		page, _ := strconv.Atoi(r.URL.Query().Get("page"))
		count, _ := strconv.Atoi(r.URL.Query().Get("count"))
		list, err := b.musicOnlineSearchTracks(cfg, q, src, page, count)
		if err != nil {
			writeClientAPIError(w, http.StatusBadGateway, 5102, err.Error())
			return
		}
		writeClientAPIJSON(w, map[string]any{
			"source": cfg.Source,
			"list":   list,
			"total":  len(list),
		})
	case "hot":
		if !cfg.Enabled {
			writeClientAPIError(w, http.StatusServiceUnavailable, 5101, "NAS 服务端在线音乐源未启用")
			return
		}
		q := strings.TrimSpace(r.URL.Query().Get("q"))
		if q == "" {
			q = "热门华语"
		}
		list, err := b.musicOnlineSearchTracks(cfg, q, cfg.Source, 1, 20)
		if err != nil {
			writeClientAPIError(w, http.StatusBadGateway, 5102, err.Error())
			return
		}
		writeClientAPIJSON(w, map[string]any{
			"source": cfg.Source,
			"list":   list,
			"total":  len(list),
		})
	case "url":
		if !cfg.Enabled {
			writeClientAPIError(w, http.StatusServiceUnavailable, 5101, "NAS 服务端在线音乐源未启用")
			return
		}
		id := strings.TrimSpace(r.URL.Query().Get("id"))
		src := strings.TrimSpace(r.URL.Query().Get("source"))
		br := strings.TrimSpace(r.URL.Query().Get("br"))
		audioURL, brVal, err := b.musicOnlineResolveAudioURL(cfg, id, src, br)
		if err != nil {
			writeClientAPIError(w, http.StatusBadGateway, 5103, err.Error())
			return
		}
		writeClientAPIJSON(w, map[string]any{
			"url": audioURL,
			"br":  brVal,
		})
	case "lyric":
		if !cfg.Enabled {
			writeClientAPIError(w, http.StatusServiceUnavailable, 5101, "NAS 服务端在线音乐源未启用")
			return
		}
		id := strings.TrimSpace(r.URL.Query().Get("id"))
		src := strings.TrimSpace(r.URL.Query().Get("source"))
		lrc, tlrc, err := b.musicOnlineResolveLyric(cfg, id, src)
		if err != nil {
			writeClientAPIError(w, http.StatusBadGateway, 5104, err.Error())
			return
		}
		writeClientAPIJSON(w, map[string]any{
			"lyric":  lrc,
			"tlyric": tlrc,
		})
	case "stream":
		if !cfg.Enabled {
			http.Error(w, "music online disabled", http.StatusServiceUnavailable)
			return
		}
		id := strings.TrimSpace(r.URL.Query().Get("id"))
		src := strings.TrimSpace(r.URL.Query().Get("source"))
		br := strings.TrimSpace(r.URL.Query().Get("br"))
		audioURL, _, err := b.musicOnlineResolveAudioURL(cfg, id, src, br)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadGateway)
			return
		}
		b.proxyRemoteMedia(w, r, audioURL)
	case "cover":
		if !cfg.Enabled {
			http.Error(w, "music online disabled", http.StatusServiceUnavailable)
			return
		}
		picID := strings.TrimSpace(r.URL.Query().Get("picId"))
		src := strings.TrimSpace(r.URL.Query().Get("source"))
		size, _ := strconv.Atoi(r.URL.Query().Get("size"))
		coverURL, err := b.musicOnlineResolveCoverURL(cfg, picID, src, size)
		if err != nil {
			http.Error(w, err.Error(), http.StatusNotFound)
			return
		}
		b.proxyRemoteMedia(w, r, coverURL)
	default:
		writeClientAPIError(w, http.StatusNotFound, 4004, "未知 music-online 子路径: "+sub)
	}
}
