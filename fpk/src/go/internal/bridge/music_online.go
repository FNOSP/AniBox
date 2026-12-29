// Package bridge —— music_online.go：AniBox 服务端「音乐源引擎」总调度与跨端接口层。
//
// 架构（分层解耦，全部零外部 Go 依赖，复用了飞牛前置 nodejs_v22 运行时）：
//   - music_js_runner.cjs + music_plugin_runtime.go：LX 洛雪自定义源 & MusicFree 插件沙箱与社区预设目录
//     （拾光 Lumen-Music-Source / pdone/lx-music-source / Huibq/keep-alive / 插件订阅一键导入更新测活）；
//   - music_netease_native.go：参考 chenpingonline/fnos-music-ext 纯 Go 网易云 WEAPI 扫码登录、EAPI 搜索、每日推荐与高品音流；
//   - music_qq_native.go：参考 chenpingonline/fnos-music-ext 纯 Go QQ 音乐 zzc 签名搜索与歌词解码；
//   - music_playlist_import.go：参考 LengxiQwQ/playlistout 与 MusicFree 多平台歌单分享链接解析；
//   - music_storage.go：参考 javycoder/fnos_music_ext 实现边听边存进 NAS 本地曲库并自动补全封面与 .lrc 歌词；
//   - 本文件：统一配置、五平台并发聚合检索（参考 musicdl）、无损优先自动降级取流、Range 防盗链流代理与 Web/ABK1_ 路由。
package bridge

import (
	"context"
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
	musicOnlineSettingEnabled          = "music_online_enabled"
	musicOnlineSettingProvider         = "music_online_provider"
	musicOnlineSettingSource           = "music_online_source"
	musicOnlineSettingCustomAPI        = "music_online_custom_api"
	musicOnlineSettingQuality          = "music_online_quality"
	musicOnlineSettingLosslessFallback = "music_online_lossless_fallback"
	musicOnlineSettingLocalFirst       = "music_online_local_first"
	musicOnlineSettingSaveOnPlay       = "music_online_save_on_play"
	musicOnlineSettingSaveDir          = "music_online_save_dir"
	musicOnlineSettingSaveCover        = "music_online_save_cover"
	musicOnlineSettingSaveLyric        = "music_online_save_lyric"

	defaultGDStudioAPI = "https://music-api.gdstudio.xyz/api.php"
)

// MusicOnlineConfig 服务端「音乐源引擎」完整配置快照。
type MusicOnlineConfig struct {
	Enabled          bool   `json:"enabled"`
	Provider         string `json:"provider"`         // "auto" | "gdstudio" | "meting"
	Source           string `json:"source"`           // "all" | "netease" | "tencent" | "kugou" | "kuwo" | "migu" | "joox" | "ytmusic" | "tidal"
	CustomAPI        string `json:"customApi"`        // 可选自定义 GDStudio / Meting 接口 URL
	Quality          string `json:"quality"`          // "128" | "192" | "320" | "740" | "999"
	LosslessFallback bool   `json:"losslessFallback"` // 无损/Hi-Res 失效自动降级
	LocalFirst       bool   `json:"localFirst"`       // 本地曲库优先
	SaveOnPlay       bool   `json:"saveOnPlay"`       // 边听边存进 NAS 本地曲库
	SaveDir          string `json:"saveDir"`          // NAS 本地曲库保存目录
	SaveCover        bool   `json:"saveCover"`        // 自动补全封面 .jpg
	SaveLyric        bool   `json:"saveLyric"`        // 自动补全 .lrc 歌词
}

// MusicOnlineTrack 统一在线曲目结构（兼容手机端与 Web 端）。
type MusicOnlineTrack struct {
	ID       string   `json:"id"`
	Title    string   `json:"title"`
	Artist   string   `json:"artist"`
	Artists  []string `json:"artists"`
	Album    string   `json:"album"`
	Source   string   `json:"source"`
	PluginID string   `json:"pluginId,omitempty"`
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

func getBoolSettingDefault(b *Bridge, key string, def bool) bool {
	if b == nil || b.cfg == nil {
		return def
	}
	raw := strings.TrimSpace(getSetting(b.cfg, key))
	if raw == "" {
		return def
	}
	return raw == "1" || strings.EqualFold(raw, "true")
}

// MusicOnlineConfigSnapshot 读取当前音乐源引擎配置（默认开箱即用：智能聚合 + 320k/无损降级）。
func (b *Bridge) MusicOnlineConfigSnapshot() MusicOnlineConfig {
	provider := strings.ToLower(strings.TrimSpace(getSetting(b.cfg, musicOnlineSettingProvider)))
	if provider != "auto" && provider != "gdstudio" && provider != "meting" {
		provider = "auto"
	}
	source := strings.ToLower(strings.TrimSpace(getSetting(b.cfg, musicOnlineSettingSource)))
	if source == "" {
		source = "all"
	}
	quality := strings.TrimSpace(getSetting(b.cfg, musicOnlineSettingQuality))
	switch quality {
	case "128", "192", "320", "740", "999":
	default:
		quality = "320"
	}
	return MusicOnlineConfig{
		Enabled:          getBoolSettingDefault(b, musicOnlineSettingEnabled, false),
		Provider:         provider,
		Source:           source,
		CustomAPI:        strings.TrimSpace(getSetting(b.cfg, musicOnlineSettingCustomAPI)),
		Quality:          quality,
		LosslessFallback: getBoolSettingDefault(b, musicOnlineSettingLosslessFallback, true),
		LocalFirst:       getBoolSettingDefault(b, musicOnlineSettingLocalFirst, true),
		SaveOnPlay:       getBoolSettingDefault(b, musicOnlineSettingSaveOnPlay, false),
		SaveDir:          strings.TrimSpace(getSetting(b.cfg, musicOnlineSettingSaveDir)),
		SaveCover:        getBoolSettingDefault(b, musicOnlineSettingSaveCover, true),
		SaveLyric:        getBoolSettingDefault(b, musicOnlineSettingSaveLyric, true),
	}
}

func boolFlagStr(v bool) string {
	if v {
		return "1"
	}
	return "0"
}

func (b *Bridge) saveMusicOnlineConfig(cfg MusicOnlineConfig) MusicOnlineConfig {
	cfg.Provider = strings.ToLower(strings.TrimSpace(cfg.Provider))
	if cfg.Provider != "auto" && cfg.Provider != "gdstudio" && cfg.Provider != "meting" {
		cfg.Provider = "auto"
	}
	cfg.Source = strings.ToLower(strings.TrimSpace(cfg.Source))
	if cfg.Source == "" {
		cfg.Source = "all"
	}
	cfg.CustomAPI = strings.TrimSpace(cfg.CustomAPI)
	cfg.SaveDir = strings.TrimSpace(cfg.SaveDir)
	switch strings.TrimSpace(cfg.Quality) {
	case "128", "192", "320", "740", "999":
		cfg.Quality = strings.TrimSpace(cfg.Quality)
	default:
		cfg.Quality = "320"
	}
	_ = b.cfg.SetSetting(musicOnlineSettingEnabled, boolFlagStr(cfg.Enabled))
	_ = b.cfg.SetSetting(musicOnlineSettingProvider, cfg.Provider)
	_ = b.cfg.SetSetting(musicOnlineSettingSource, cfg.Source)
	_ = b.cfg.SetSetting(musicOnlineSettingCustomAPI, cfg.CustomAPI)
	_ = b.cfg.SetSetting(musicOnlineSettingQuality, cfg.Quality)
	_ = b.cfg.SetSetting(musicOnlineSettingLosslessFallback, boolFlagStr(cfg.LosslessFallback))
	_ = b.cfg.SetSetting(musicOnlineSettingLocalFirst, boolFlagStr(cfg.LocalFirst))
	_ = b.cfg.SetSetting(musicOnlineSettingSaveOnPlay, boolFlagStr(cfg.SaveOnPlay))
	_ = b.cfg.SetSetting(musicOnlineSettingSaveDir, cfg.SaveDir)
	_ = b.cfg.SetSetting(musicOnlineSettingSaveCover, boolFlagStr(cfg.SaveCover))
	_ = b.cfg.SetSetting(musicOnlineSettingSaveLyric, boolFlagStr(cfg.SaveLyric))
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
	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Second)
	defer cancel()
	return b.fetchUpstreamJSONWithContext(ctx, rawURL)
}

func (b *Bridge) fetchUpstreamJSONWithContext(ctx context.Context, rawURL string) ([]byte, int, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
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

func dedupeMusicTracks(tracks []MusicOnlineTrack, limit int) []MusicOnlineTrack {
	seen := map[string]bool{}
	out := make([]MusicOnlineTrack, 0, len(tracks))
	for _, t := range tracks {
		if t.ID == "" || strings.TrimSpace(t.Title) == "" {
			continue
		}
		key := strings.ToLower(t.Source + ":" + t.ID)
		if seen[key] {
			continue
		}
		seen[key] = true
		out = append(out, t)
		if limit > 0 && len(out) >= limit {
			break
		}
	}
	return out
}

// musicOnlineSearchTracks 多引擎聚合检索：
//  1. provider == "auto" 时并发融合：已启用 MusicFree 插件 + 原生网易云 EAPI + 原生 QQ zzc + GDStudio 多源兜底；
//  2. 支持 source == "all" 跨平台聚合或指定单平台（netease/tencent/kugou/kuwo/migu/joox/ytmusic/tidal）。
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

	cacheKey := fmt.Sprintf("search:v2:%s:%s:%s:%d:%d", cfg.Provider, src, q, page, count)
	if cached, ok := musicCacheGet(cacheKey); ok {
		if list, ok2 := cached.([]MusicOnlineTrack); ok2 {
			return list, nil
		}
	}

	// 智能聚合模式：参考 musicdl / fnos-music-ext，并发融合插件 + 原生网易云 + 原生 QQ + GDStudio
	// 为每个子源加独立短超时，防止任一上游（如 GDStudio）卡顿拖垮整次搜索超时。
	if cfg.Provider == "auto" || src == "all" {
		ctx, cancel := context.WithTimeout(context.Background(), 7*time.Second)
		defer cancel()

		var wg sync.WaitGroup
		var mu sync.Mutex
		var pluginTracks, neteaseTracks, qqTracks, gdTracks []MusicOnlineTrack

		// 1) 已启用 MusicFree 插件
		wg.Add(1)
		go func() {
			defer wg.Done()
			pCtx, pCancel := context.WithTimeout(ctx, 6*time.Second)
			defer pCancel()
			res := b.searchMusicViaMusicFreePlugins(pCtx, q, src, page)
			if len(res) > 0 {
				mu.Lock()
				pluginTracks = res
				mu.Unlock()
			}
		}()

		// 2) 原生网易云 EAPI（chenpingonline/fnos-music-ext）
		if src == "all" || src == "netease" || src == "wy" {
			wg.Add(1)
			go func() {
				defer wg.Done()
				nCtx, nCancel := context.WithTimeout(ctx, 5*time.Second)
				defer nCancel()
				if res, err := b.neteaseClient().Search(nCtx, q, page, count); err == nil && len(res) > 0 {
					mu.Lock()
					neteaseTracks = res
					mu.Unlock()
				} else if fb, fbErr := b.fallbackNeteaseSearchWithContext(nCtx, q, page, count); fbErr == nil && len(fb) > 0 {
					mu.Lock()
					neteaseTracks = fb
					mu.Unlock()
				}
			}()
		}

		// 3) 原生 QQ 音乐 zzc 搜索（chenpingonline/fnos-music-ext）
		if src == "all" || src == "tencent" || src == "qq" || src == "tx" {
			wg.Add(1)
			go func() {
				defer wg.Done()
				qCtx, qCancel := context.WithTimeout(ctx, 5*time.Second)
				defer qCancel()
				if res, err := b.searchQQMusicNative(qCtx, q, page, count); err == nil && len(res) > 0 {
					mu.Lock()
					qqTracks = res
					mu.Unlock()
				}
			}()
		}

		// 4) GDStudio / Meting 聚合兜底（覆盖酷狗/酷我/咪咕/JOOX/Tidal/YTMusic 等，4 秒独立上限绝不拖死搜索）
		gdSrc := src
		if gdSrc == "all" {
			gdSrc = "kuwo"
		}
		wg.Add(1)
		go func() {
			defer wg.Done()
			gCtx, gCancel := context.WithTimeout(ctx, 4*time.Second)
			defer gCancel()
			if res, err := b.searchViaGDStudioOrMetingWithContext(gCtx, cfg, q, gdSrc, page, count); err == nil && len(res) > 0 {
				mu.Lock()
				gdTracks = res
				mu.Unlock()
			}
		}()

		wg.Wait()

		// 交叉归并排序：让多平台结果均匀呈现，避免单一来源霸屏
		buckets := [][]MusicOnlineTrack{pluginTracks, neteaseTracks, qqTracks, gdTracks}
		merged := make([]MusicOnlineTrack, 0, count*2)
		maxLen := 0
		for _, bk := range buckets {
			if len(bk) > maxLen {
				maxLen = len(bk)
			}
		}
		for i := 0; i < maxLen; i++ {
			for _, bk := range buckets {
				if i < len(bk) {
					merged = append(merged, bk[i])
				}
			}
		}
		final := dedupeMusicTracks(merged, count)
		if len(final) > 0 {
			musicCacheSet(cacheKey, final, 3*time.Minute)
			return final, nil
		}
		return nil, fmt.Errorf("未检索到匹配歌曲，请检查网络或导入社区音源插件")
	}

	// 显式指定 gdstudio 或 meting 协议
	list, err := b.searchViaGDStudioOrMeting(cfg, q, src, page, count)
	if err != nil {
		return nil, err
	}
	musicCacheSet(cacheKey, list, 3*time.Minute)
	return list, nil
}

func (b *Bridge) searchViaGDStudioOrMeting(cfg MusicOnlineConfig, q, src string, page, count int) ([]MusicOnlineTrack, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Second)
	defer cancel()
	return b.searchViaGDStudioOrMetingWithContext(ctx, cfg, q, src, page, count)
}

func (b *Bridge) searchViaGDStudioOrMetingWithContext(ctx context.Context, cfg MusicOnlineConfig, q, src string, page, count int) ([]MusicOnlineTrack, error) {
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
		body, st, err := b.fetchUpstreamJSONWithContext(ctx, u.String())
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
			id := anyToString(r["id"])
			title := anyToString(r["name"])
			if title == "" {
				title = anyToString(r["title"])
			}
			artist := anyToString(r["artist"])
			if artist == "" {
				artist = anyToString(r["author"])
			}
			cover := anyToString(r["pic"])
			urlField := anyToString(r["url"])
			lrcField := anyToString(r["lrc"])
			if title == "" {
				continue
			}
			list = append(list, MusicOnlineTrack{
				ID:       id,
				Title:    title,
				Artist:   artist,
				Artists:  splitArtists(artist),
				Album:    anyToString(r["album"]),
				Source:   src,
				PicID:    cover,
				UrlID:    urlField,
				LyricID:  lrcField,
				CoverURL: cover,
			})
		}
		return list, nil
	}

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
	body, st, err := b.fetchUpstreamJSONWithContext(ctx, u.String())
	if err != nil {
		return nil, err
	}
	if st >= 400 {
		if fallback, fbErr := b.fallbackNeteaseSearchWithContext(ctx, q, page, count); fbErr == nil && len(fallback) > 0 {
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
		list = append(list, MusicOnlineTrack{
			ID:      idStr,
			Title:   strings.TrimSpace(r.Name),
			Artist:  strings.Join(r.Artist, " / "),
			Artists: r.Artist,
			Album:   strings.TrimSpace(r.Album),
			Source:  trackSrc,
			PicID:   anyToString(r.PicID),
			UrlID:   urlID,
			LyricID: lyricID,
		})
	}
	return list, nil
}

func (b *Bridge) fallbackNeteaseSearch(q string, page, count int) ([]MusicOnlineTrack, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	return b.fallbackNeteaseSearchWithContext(ctx, q, page, count)
}

func (b *Bridge) fallbackNeteaseSearchWithContext(ctx context.Context, q string, page, count int) ([]MusicOnlineTrack, error) {
	offset := (page - 1) * count
	rawURL := fmt.Sprintf(
		"https://music.163.com/api/search/get/web?s=%s&type=1&offset=%d&limit=%d",
		url.QueryEscape(q), offset, count,
	)
	body, st, err := b.fetchUpstreamJSONWithContext(ctx, rawURL)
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
					Name    string `json:"name"`
					PicURL  string `json:"picUrl"`
					BlurPic string `json:"blurPicUrl"`
					PicID   int64  `json:"picId"`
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

// musicOnlineResolveAudioURL 多级音频直链解析（兼容旧调用方，转发至带解灰元信息的完整解析）。
func (b *Bridge) musicOnlineResolveAudioURL(cfg MusicOnlineConfig, id, source, quality string) (string, string, error) {
	return b.musicOnlineResolveAudioURLWithMeta(cfg, id, source, quality, "", "")
}

// probeAudioStreamBytes 发送轻量 Range: bytes=0-0 探测上游音频总字节数（用于识别 30s/45s 试听残片）。
func (b *Bridge) probeAudioStreamBytes(ctx context.Context, rawURL string) int64 {
	if !strings.HasPrefix(rawURL, "http") {
		return -1
	}
	pCtx, cancel := context.WithTimeout(ctx, 2200*time.Millisecond)
	defer cancel()
	req, err := http.NewRequestWithContext(pCtx, http.MethodGet, rawURL, nil)
	if err != nil {
		return -1
	}
	req.Header.Set("Range", "bytes=0-0")
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
	resp, err := b.client.Do(req)
	if err != nil {
		return -1
	}
	defer resp.Body.Close()
	_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 256))
	if cr := resp.Header.Get("Content-Range"); cr != "" {
		if idx := strings.LastIndex(cr, "/"); idx >= 0 {
			if n, err := strconv.ParseInt(strings.TrimSpace(cr[idx+1:]), 10, 64); err == nil && n > 0 {
				return n
			}
		}
	}
	if resp.ContentLength > 1024 {
		return resp.ContentLength
	}
	return -1
}

// isLikelyTrialAudioBytes 判定总字节数是否符合网易云/QQ 30~45 秒 128k 试听片段特征（约 450KB~880KB）。
func isLikelyTrialAudioBytes(totalBytes int64) bool {
	return totalBytes > 120_000 && totalBytes < 960_000
}

// resolveAudioViaCrossPlatformUnblock 当原平台（如非 VIP 网易云账号）仅返回 30 秒试听或无版权时，
// 按歌名与歌手在酷我 / QQ / 酷狗 / 咪咕自动匹配完整版音源并验证非试听流。
func (b *Bridge) resolveAudioViaCrossPlatformUnblock(ctx context.Context, cfg MusicOnlineConfig, origSource, title, artist, br string) (string, string, bool) {
	cleanTitle := strings.TrimSpace(title)
	if cleanTitle == "" {
		return "", "", false
	}
	q := cleanTitle
	cleanArtist := strings.TrimSpace(artist)
	if cleanArtist != "" {
		firstArtist := strings.TrimSpace(strings.Split(cleanArtist, "/")[0])
		if firstArtist != "" {
			q = cleanTitle + " " + firstArtist
		}
	}
	candidates := []string{"kuwo", "tencent", "kugou", "migu"}
	normOrig := strings.ToLower(strings.TrimSpace(origSource))
	for _, altSrc := range candidates {
		if altSrc == normOrig || (normOrig == "wy" && altSrc == "netease") {
			continue
		}
		if ctx.Err() != nil {
			break
		}
		tracks, err := b.musicOnlineSearchTracks(cfg, q, altSrc, 1, 5)
		if err != nil || len(tracks) == 0 {
			continue
		}
		for _, cand := range tracks {
			cSrc := strings.ToLower(strings.TrimSpace(cand.Source))
			if cSrc == normOrig || (normOrig == "wy" && cSrc == "netease") || cand.ID == "" {
				continue
			}
			// 优先通过插件或 GDStudio 解析替代源直链
			u, qLbl, _, ok := b.resolveAudioURLViaPlugins(ctx, cand.ID, cSrc, br)
			if !ok || !strings.HasPrefix(u, "http") {
				u, qLbl = b.resolveAudioURLViaGDStudio(cfg, cand.ID, cSrc, br)
			}
			if !strings.HasPrefix(u, "http") {
				continue
			}
			sz := b.probeAudioStreamBytes(ctx, u)
			if sz >= 1_100_000 || sz < 0 {
				if qLbl == "" {
					qLbl = br
				}
				return u, qLbl, true
			}
		}
	}
	return "", "", false
}

func (b *Bridge) resolveAudioURLViaGDStudio(cfg MusicOnlineConfig, id, src, br string) (string, string) {
	brOrder := []string{br}
	if cfg.LosslessFallback {
		for _, candidate := range []string{"999", "740", "320", "192", "128"} {
			if candidate == br {
				continue
			}
			curN, _ := strconv.Atoi(br)
			candN, _ := strconv.Atoi(candidate)
			if curN == 0 || candN < curN {
				brOrder = append(brOrder, candidate)
			}
		}
	}
	base := b.musicOnlineUpstreamBase(cfg)
	for _, tryBR := range brOrder {
		u, err := url.Parse(base)
		if err != nil {
			return "", ""
		}
		qs := u.Query()
		qs.Set("types", "url")
		qs.Set("source", src)
		qs.Set("id", id)
		qs.Set("br", tryBR)
		u.RawQuery = qs.Encode()
		body, st, err := b.fetchUpstreamJSON(u.String())
		if err != nil || st >= 400 {
			continue
		}
		var res struct {
			URL string `json:"url"`
			BR  any    `json:"br"`
		}
		if err := json.Unmarshal(body, &res); err != nil {
			continue
		}
		audioURL := strings.TrimSpace(res.URL)
		if !strings.HasPrefix(audioURL, "http") {
			continue
		}
		if strings.HasPrefix(audioURL, "http://") && strings.Contains(audioURL, "music.126.net") {
			audioURL = "https://" + strings.TrimPrefix(audioURL, "http://")
		}
		brLabel := anyToString(res.BR)
		if brLabel == "" {
			brLabel = tryBR
		}
		return audioURL, brLabel
	}
	return "", ""
}

// musicOnlineResolveAudioURLWithMeta 多级音频直链解析（无损优先 + 拦截 30s 试听 + 跨平台解灰完整版）：
//  1. 已扫码登录网易云且为网易云曲目时，优先尝试官方 EAPI 完整权益直链（自动逐级降码率，严拒 freeTrialInfo）；
//  2. 已启用 LX 洛雪自定义音源 & MusicFree 插件（体积探测拦截 30s 试听残片）；
//  3. GDStudio / 自定义接口同源兜底（同样拦截 30s 试听残片）；
//  4. 若前三级仅拿到 30s 试听或失败，且提供歌名/歌手，自动跨平台（酷我/QQ/酷狗/咪咕）解灰匹配完整版；
//  5. 全网均无完整版时才降级返回此前暂存的试听流。
func (b *Bridge) musicOnlineResolveAudioURLWithMeta(cfg MusicOnlineConfig, id, source, quality, title, artist string) (string, string, error) {
	if strings.HasPrefix(id, "http://") || strings.HasPrefix(id, "https://") {
		return id, "320", nil
	}
	src := strings.ToLower(strings.TrimSpace(source))
	if src == "" || src == "all" {
		src = "netease"
	}
	br := strings.TrimSpace(quality)
	if br == "" {
		br = cfg.Quality
	}
	cacheKey := fmt.Sprintf("url:v3:%s:%s:%s:%s", cfg.Provider, src, id, br)
	if cached, ok := musicCacheGet(cacheKey); ok {
		if pair, ok2 := cached.([2]string); ok2 {
			return pair[0], pair[1], nil
		}
	}

	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()

	var trialFallbackURL, trialFallbackQ string

	// 1. 已扫码登录网易云时优先走官方 EAPI 完整权益直链（确保黑胶 VIP 权益不被普通插件试听流截胡）
	if (src == "netease" || src == "wy") && b.neteaseClient().CachedStatus().LoggedIn {
		if u, qLabel, err := b.neteaseClient().ResolvePlayURL(ctx, id, br); err == nil && strings.HasPrefix(u, "http") {
			sz := b.probeAudioStreamBytes(ctx, u)
			if !isLikelyTrialAudioBytes(sz) {
				musicCacheSet(cacheKey, [2]string{u, qLabel}, 10*time.Minute)
				return u, qLabel, nil
			}
			trialFallbackURL, trialFallbackQ = u, qLabel
		}
	}

	// 2. 尝试已启用的 LX 洛雪自定义源 & MusicFree 社区插件，并校验非 30s 试听残片
	if u, qLabel, _, ok := b.resolveAudioURLViaPlugins(ctx, id, src, br); ok && strings.HasPrefix(u, "http") {
		if qLabel == "" {
			qLabel = br
		}
		sz := b.probeAudioStreamBytes(ctx, u)
		if !isLikelyTrialAudioBytes(sz) {
			musicCacheSet(cacheKey, [2]string{u, qLabel}, 10*time.Minute)
			return u, qLabel, nil
		}
		if trialFallbackURL == "" {
			trialFallbackURL, trialFallbackQ = u, qLabel
		}
	}

	// 3. GDStudio / 自定义 API 同源尝试（同样拦截 30s 试听残片）
	if u, qLabel := b.resolveAudioURLViaGDStudio(cfg, id, src, br); strings.HasPrefix(u, "http") {
		sz := b.probeAudioStreamBytes(ctx, u)
		if !isLikelyTrialAudioBytes(sz) {
			musicCacheSet(cacheKey, [2]string{u, qLabel}, 10*time.Minute)
			return u, qLabel, nil
		}
		if trialFallbackURL == "" {
			trialFallbackURL, trialFallbackQ = u, qLabel
		}
	}

	// 4. 自动跨平台解灰换源（酷我 / QQ / 酷狗 / 咪咕匹配完整版）
	if strings.TrimSpace(title) != "" {
		if u, qLabel, ok := b.resolveAudioViaCrossPlatformUnblock(ctx, cfg, src, title, artist, br); ok {
			musicCacheSet(cacheKey, [2]string{u, qLabel}, 10*time.Minute)
			return u, qLabel, nil
		}
	}

	// 5. 若全网确实无完整版，再回落已获取的试听地址（短缓存 2 分钟）
	if trialFallbackURL != "" {
		musicCacheSet(cacheKey, [2]string{trialFallbackURL, trialFallbackQ}, 2*time.Minute)
		return trialFallbackURL, trialFallbackQ, nil
	}
	return "", "", fmt.Errorf("未获取到可用播放地址")
}

func (b *Bridge) musicOnlineResolveCoverURL(cfg MusicOnlineConfig, picID, source string, size int) (string, error) {
	if strings.HasPrefix(picID, "http://") || strings.HasPrefix(picID, "https://") {
		return picID, nil
	}
	if strings.TrimSpace(picID) == "" {
		return "", fmt.Errorf("缺少 picId")
	}
	src := strings.ToLower(strings.TrimSpace(source))
	if src == "" || src == "all" {
		src = "netease"
	}
	if src == "tencent" || src == "qq" || src == "tx" {
		return qqAlbumCoverURL(picID), nil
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
	if src == "" || src == "all" {
		src = "netease"
	}
	cacheKey := fmt.Sprintf("lrc:v2:%s:%s", src, lyricID)
	if cached, ok := musicCacheGet(cacheKey); ok {
		if pair, ok2 := cached.([2]string); ok2 {
			return pair[0], pair[1], nil
		}
	}

	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()

	// 1. 原生网易云 / QQ 音乐优先（含原文+翻译，无需依赖第三方配额）
	if src == "netease" || src == "wy" {
		if lrc, tlrc, err := b.neteaseClient().GetLyrics(ctx, lyricID); err == nil && strings.TrimSpace(lrc) != "" {
			musicCacheSet(cacheKey, [2]string{lrc, tlrc}, 30*time.Minute)
			return lrc, tlrc, nil
		}
	}
	if src == "tencent" || src == "qq" || src == "tx" {
		if lrc, tlrc, err := b.getQQMusicLyricsNative(ctx, lyricID); err == nil && strings.TrimSpace(lrc) != "" {
			musicCacheSet(cacheKey, [2]string{lrc, tlrc}, 30*time.Minute)
			return lrc, tlrc, nil
		}
	}

	// 2. GDStudio 歌词兜底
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
	} else if strings.Contains(targetURL, "qqmusic.qq.com") || strings.Contains(targetURL, "y.qq.com") {
		req.Header.Set("Referer", "https://y.qq.com/")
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

func qualityLabelToNumericBR(q string) int {
	switch strings.ToLower(strings.TrimSpace(q)) {
	case "jymaster", "hires", "flac24bit", "master", "atmos", "atmos_plus", "999":
		return 999
	case "lossless", "flac", "super", "740":
		return 740
	case "exhigh", "320k", "high", "320":
		return 320
	case "higher", "192k", "192":
		return 192
	default:
		if n, err := strconv.Atoi(strings.TrimSuffix(strings.ToLower(q), "k")); err == nil && n > 0 {
			return n
		}
		return 128
	}
}

// ───────────────────────── Web 管理端路由（/app/anibox/api/bridge/music-online/*） ─────────────────────────

func (b *Bridge) MountMusicOnline(mux *http.ServeMux) {
	mux.HandleFunc("/app/anibox/api/bridge/music-online/status", b.handleWebMusicOnlineStatus)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/config", b.handleWebMusicOnlineConfig)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/test", b.handleWebMusicOnlineTest)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/search", b.handleWebMusicOnlineSearch)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/stream", b.handleWebMusicOnlineStream)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/daily", b.handleWebMusicOnlineDaily)

	// LX / MusicFree 插件与社区预设管理
	mux.HandleFunc("/app/anibox/api/bridge/music-online/plugins", b.handleWebMusicPlugins)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/presets", b.handleWebMusicPresets)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/plugins/import-preset", b.handleWebMusicImportPreset)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/plugins/import-url", b.handleWebMusicImportURL)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/plugins/import-script", b.handleWebMusicImportScript)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/plugins/toggle", b.handleWebMusicTogglePlugin)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/plugins/update", b.handleWebMusicUpdatePlugin)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/plugins/test", b.handleWebMusicTestPlugin)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/plugins/delete", b.handleWebMusicDeletePlugin)

	// 网易云扫码登录（chenpingonline/fnos-music-ext）
	mux.HandleFunc("/app/anibox/api/bridge/music-online/netease/status", b.handleWebNeteaseStatus)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/netease/qr/create", b.handleWebNeteaseQRCreate)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/netease/qr/check", b.handleWebNeteaseQRCheck)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/netease/logout", b.handleWebNeteaseLogout)

	// 多平台歌单导入（LengxiQwQ/playlistout + MusicFree）
	mux.HandleFunc("/app/anibox/api/bridge/music-online/playlists", b.handleWebMusicPlaylists)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/playlists/import", b.handleWebMusicPlaylistImport)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/playlists/delete", b.handleWebMusicPlaylistDelete)

	// NAS 边听边存本地曲库（javycoder/fnos_music_ext）
	mux.HandleFunc("/app/anibox/api/bridge/music-online/saved", b.handleWebMusicSavedList)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/saved/save", b.handleWebMusicSaveTrack)
	mux.HandleFunc("/app/anibox/api/bridge/music-online/saved/delete", b.handleWebMusicDeleteSaved)
}

func (b *Bridge) handleWebMusicOnlineStatus(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	cfg := b.MusicOnlineConfigSnapshot()
	nodePath, nodeVer := b.detectMusicNodeBinary()
	plugins := b.ListMusicPlugins()
	enabledPlugins := 0
	for _, p := range plugins {
		if p.Enabled {
			enabledPlugins++
		}
	}
	saved, savedBytes := b.ListSavedMusicTracks()
	playlists := b.ListImportedPlaylists()
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":                 true,
		"config":             cfg,
		"endpoint":           "/api/v1/music-online",
		"nodeReady":          nodePath != "",
		"nodeVersion":        nodeVer,
		"pluginCount":        len(plugins),
		"enabledPluginCount": enabledPlugins,
		"neteaseAccount":     b.neteaseClient().CachedStatus(),
		"playlistCount":      len(playlists),
		"savedCount":         len(saved),
		"savedBytes":         savedBytes,
		"effectiveSaveDir":   b.effectiveMusicSaveDir(cfg),
	})
}

func (b *Bridge) handleWebMusicOnlineConfig(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req MusicOnlineConfig
	if err := json.NewDecoder(io.LimitReader(r.Body, 32*1024)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	saved := b.saveMusicOnlineConfig(req)
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":               true,
		"config":           saved,
		"effectiveSaveDir": b.effectiveMusicSaveDir(saved),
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
	tracks, err := b.musicOnlineSearchTracks(cfg, q, cfg.Source, 1, 8)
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
		writeErr(w, http.StatusServiceUnavailable, "服务端音乐源引擎未启用")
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

func (b *Bridge) handleWebMusicOnlineStream(w http.ResponseWriter, r *http.Request) {
	cfg := b.MusicOnlineConfigSnapshot()
	if !cfg.Enabled {
		http.Error(w, "music engine disabled", http.StatusServiceUnavailable)
		return
	}
	id := strings.TrimSpace(r.URL.Query().Get("id"))
	src := strings.TrimSpace(r.URL.Query().Get("source"))
	br := strings.TrimSpace(r.URL.Query().Get("br"))
	title := strings.TrimSpace(r.URL.Query().Get("title"))
	artist := strings.TrimSpace(r.URL.Query().Get("artist"))
	audioURL, _, err := b.musicOnlineResolveAudioURLWithMeta(cfg, id, src, br, title, artist)
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadGateway)
		return
	}
	if cfg.SaveOnPlay {
		b.triggerSaveOnPlayAsync(cfg, id, src, r.URL.Query().Get("title"), r.URL.Query().Get("artist"), r.URL.Query().Get("album"), r.URL.Query().Get("coverUrl"), br)
	}
	b.proxyRemoteMedia(w, r, audioURL)
}

func (b *Bridge) handleWebMusicOnlineDaily(w http.ResponseWriter, r *http.Request) {
	tracks, err := b.neteaseClient().DailyRecommend(r.Context())
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"loggedIn": b.neteaseClient().CachedStatus().LoggedIn,
		"list":     tracks,
	})
}

func (b *Bridge) handleWebMusicPlugins(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":      true,
		"plugins": b.ListMusicPlugins(),
		"presets": b.ListMusicPresets(),
	})
}

func (b *Bridge) handleWebMusicPresets(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":      true,
		"presets": b.ListMusicPresets(),
	})
}

func (b *Bridge) handleWebMusicImportPreset(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req struct {
		PresetID string `json:"presetId"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 8*1024)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	imported, err := b.ImportMusicPreset(r.Context(), req.PresetID)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"imported": imported,
		"plugins":  b.ListMusicPlugins(),
		"presets":  b.ListMusicPresets(),
	})
}

func (b *Bridge) handleWebMusicImportURL(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req struct {
		URL      string `json:"url"`
		Protocol string `json:"protocol"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 16*1024)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	imported, err := b.ImportMusicPluginFromURL(r.Context(), req.URL, "", req.Protocol)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"imported": imported,
		"plugins":  b.ListMusicPlugins(),
	})
}

func (b *Bridge) handleWebMusicImportScript(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req struct {
		Script   string `json:"script"`
		Protocol string `json:"protocol"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, musicPluginMaxScriptBytes+4096)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	entry, err := b.ImportMusicPluginFromScript(r.Context(), req.Script, "", "", "", req.Protocol)
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":      true,
		"plugin":  entry,
		"plugins": b.ListMusicPlugins(),
	})
}

func (b *Bridge) handleWebMusicTogglePlugin(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req struct {
		ID      string `json:"id"`
		Enabled bool   `json:"enabled"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 8*1024)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	entry, err := b.ToggleMusicPlugin(req.ID, req.Enabled)
	if err != nil {
		writeErr(w, http.StatusNotFound, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "plugin": entry})
}

func (b *Bridge) handleWebMusicUpdatePlugin(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req struct {
		ID string `json:"id"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 8*1024)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	entry, err := b.UpdateMusicPlugin(r.Context(), req.ID)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "plugin": entry, "plugins": b.ListMusicPlugins()})
}

func (b *Bridge) handleWebMusicTestPlugin(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req struct {
		ID string `json:"id"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 8*1024)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	ok, ms, errMsg := b.TestMusicPlugin(r.Context(), req.ID)
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":      ok,
		"latency": ms,
		"error":   errMsg,
		"plugins": b.ListMusicPlugins(),
	})
}

func (b *Bridge) handleWebMusicDeletePlugin(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req struct {
		ID string `json:"id"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 8*1024)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	if err := b.DeleteMusicPlugin(req.ID); err != nil {
		writeErr(w, http.StatusNotFound, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "plugins": b.ListMusicPlugins(), "presets": b.ListMusicPresets()})
}

func (b *Bridge) handleWebNeteaseStatus(w http.ResponseWriter, r *http.Request) {
	nc := b.neteaseClient()
	acct := nc.CachedStatus()
	if r.URL.Query().Get("refresh") == "1" && acct.LoggedIn {
		if refreshed, err := nc.RefreshAccount(r.Context()); err == nil {
			acct = refreshed
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "account": acct})
}

func (b *Bridge) handleWebNeteaseQRCreate(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost && r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	sess, err := b.neteaseClient().BeginQRLogin(r.Context())
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "key": sess.Key, "qrUrl": sess.QRURL})
}

func (b *Bridge) handleWebNeteaseQRCheck(w http.ResponseWriter, r *http.Request) {
	key := strings.TrimSpace(r.URL.Query().Get("key"))
	res, err := b.neteaseClient().CheckQRLogin(r.Context(), key)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"code":     res.Code,
		"state":    res.State,
		"message":  res.Message,
		"loggedIn": res.LoggedIn,
		"account":  res.Account,
	})
}

func (b *Bridge) handleWebNeteaseLogout(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	b.neteaseClient().Logout()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (b *Bridge) handleWebMusicPlaylists(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "playlists": b.ListImportedPlaylists()})
}

func (b *Bridge) handleWebMusicPlaylistImport(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req struct {
		Input    string `json:"input"`
		Platform string `json:"platform"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 16*1024)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	pl, err := b.ImportMusicPlaylist(r.Context(), req.Input, req.Platform)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":        true,
		"playlist":  pl,
		"playlists": b.ListImportedPlaylists(),
	})
}

func (b *Bridge) handleWebMusicPlaylistDelete(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req struct {
		ID string `json:"id"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 8*1024)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	_ = b.DeleteImportedPlaylist(req.ID)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "playlists": b.ListImportedPlaylists()})
}

func (b *Bridge) handleWebMusicSavedList(w http.ResponseWriter, r *http.Request) {
	cfg := b.MusicOnlineConfigSnapshot()
	list, totalBytes := b.ListSavedMusicTracks()
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":         true,
		"saveDir":    b.effectiveMusicSaveDir(cfg),
		"totalBytes": totalBytes,
		"list":       list,
	})
}

func (b *Bridge) handleWebMusicSaveTrack(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req struct {
		Track   MusicOnlineTrack `json:"track"`
		Quality string           `json:"quality"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 32*1024)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	cfg := b.MusicOnlineConfigSnapshot()
	rec, err := b.SaveTrackToNASLibrary(r.Context(), cfg, req.Track, req.Quality)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	list, totalBytes := b.ListSavedMusicTracks()
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":         true,
		"record":     rec,
		"list":       list,
		"totalBytes": totalBytes,
	})
}

func (b *Bridge) handleWebMusicDeleteSaved(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req struct {
		Key string `json:"key"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 8*1024)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	_ = b.DeleteSavedMusicTrack(req.Key)
	list, totalBytes := b.ListSavedMusicTracks()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "list": list, "totalBytes": totalBytes})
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
		plugins := b.ListMusicPlugins()
		enabledCount := 0
		for _, p := range plugins {
			if p.Enabled {
				enabledCount++
			}
		}
		nodePath, nodeVer := b.detectMusicNodeBinary()
		acct := b.neteaseClient().CachedStatus()
		playlists := b.ListImportedPlaylists()
		savedList, savedBytes := b.ListSavedMusicTracks()
		writeClientAPIJSON(w, map[string]any{
			"enabled":          cfg.Enabled,
			"provider":         cfg.Provider,
			"source":           cfg.Source,
			"quality":          cfg.Quality,
			"ready":            cfg.Enabled,
			"endpoint":         "/api/v1/music-online",
			"nodeReady":        nodePath != "",
			"nodeVersion":      nodeVer,
			"pluginCount":      enabledCount,
			"totalPlugins":     len(plugins),
			"neteaseLoggedIn":  acct.LoggedIn,
			"neteaseNickname":  acct.Nickname,
			"playlistCount":    len(playlists),
			"savedCount":       len(savedList),
			"savedBytes":       savedBytes,
			"saveOnPlay":       cfg.SaveOnPlay,
			"losslessFallback": cfg.LosslessFallback,
			"localFirst":       cfg.LocalFirst,
		})
	case "detail":
		rawIDs := strings.TrimSpace(r.URL.Query().Get("ids"))
		if rawIDs == "" {
			writeClientAPIJSON(w, map[string]any{"list": []MusicOnlineTrack{}})
			return
		}
		parts := strings.Split(rawIDs, ",")
		neteaseIDs := make([]string, 0, len(parts))
		for _, p := range parts {
			s := strings.TrimSpace(p)
			if s == "" {
				continue
			}
			// 兼容 online:netease:123 / online:lx:wy:123 / netease:123 / 纯数字 ID
			lower := strings.ToLower(s)
			switch {
			case strings.HasPrefix(lower, "online:netease:"):
				neteaseIDs = append(neteaseIDs, s[len("online:netease:"):])
			case strings.HasPrefix(lower, "online:lx:wy:"):
				neteaseIDs = append(neteaseIDs, s[len("online:lx:wy:"):])
			case strings.HasPrefix(lower, "online:wy:"):
				neteaseIDs = append(neteaseIDs, s[len("online:wy:"):])
			case strings.HasPrefix(lower, "netease:"):
				neteaseIDs = append(neteaseIDs, s[len("netease:"):])
			case strings.HasPrefix(lower, "wy:"):
				neteaseIDs = append(neteaseIDs, s[len("wy:"):])
			default:
				if _, err := strconv.ParseInt(s, 10, 64); err == nil {
					neteaseIDs = append(neteaseIDs, s)
				}
			}
		}
		ctx, cancel := context.WithTimeout(r.Context(), 8*time.Second)
		defer cancel()
		tracks, err := b.neteaseClient().FetchSongsDetail(ctx, neteaseIDs)
		if err != nil {
			writeClientAPIJSON(w, map[string]any{"list": []MusicOnlineTrack{}, "error": err.Error()})
			return
		}
		writeClientAPIJSON(w, map[string]any{"list": tracks})
	case "save":
		if r.Method != http.MethodPost {
			writeClientAPIError(w, http.StatusMethodNotAllowed, 4005, "仅支持 POST")
			return
		}
		var req struct {
			Track   MusicOnlineTrack `json:"track"`
			Quality string           `json:"quality"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 32*1024)).Decode(&req); err != nil {
			writeClientAPIError(w, http.StatusBadRequest, 4000, "请求体格式错误")
			return
		}
		rec, err := b.SaveTrackToNASLibrary(r.Context(), cfg, req.Track, req.Quality)
		if err != nil {
			writeClientAPIError(w, http.StatusBadGateway, 5106, err.Error())
			return
		}
		writeClientAPIJSON(w, map[string]any{"record": rec})
	case "search":
		if !cfg.Enabled {
			writeClientAPIError(w, http.StatusServiceUnavailable, 5101, "NAS 服务端音乐源引擎未启用")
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
	case "hot", "daily":
		if !cfg.Enabled {
			writeClientAPIError(w, http.StatusServiceUnavailable, 5101, "NAS 服务端音乐源引擎未启用")
			return
		}
		list, err := b.neteaseClient().DailyRecommend(r.Context())
		if err != nil || len(list) == 0 {
			q := strings.TrimSpace(r.URL.Query().Get("q"))
			if q == "" {
				q = "热门华语"
			}
			list, err = b.musicOnlineSearchTracks(cfg, q, cfg.Source, 1, 20)
		}
		if err != nil {
			writeClientAPIError(w, http.StatusBadGateway, 5102, err.Error())
			return
		}
		writeClientAPIJSON(w, map[string]any{
			"source": cfg.Source,
			"list":   list,
			"total":  len(list),
		})
	case "playlists":
		writeClientAPIJSON(w, map[string]any{
			"list": b.ListImportedPlaylists(),
		})
	case "playlist-import":
		if r.Method != http.MethodPost {
			writeClientAPIError(w, http.StatusMethodNotAllowed, 4005, "仅支持 POST")
			return
		}
		var req struct {
			Input    string `json:"input"`
			Platform string `json:"platform"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 16*1024)).Decode(&req); err != nil {
			writeClientAPIError(w, http.StatusBadRequest, 4000, "请求体格式错误")
			return
		}
		pl, err := b.ImportMusicPlaylist(r.Context(), req.Input, req.Platform)
		if err != nil {
			writeClientAPIError(w, http.StatusBadGateway, 5105, err.Error())
			return
		}
		writeClientAPIJSON(w, map[string]any{"playlist": pl})
	case "url":
		if !cfg.Enabled {
			writeClientAPIError(w, http.StatusServiceUnavailable, 5101, "NAS 服务端音乐源引擎未启用")
			return
		}
		id := strings.TrimSpace(r.URL.Query().Get("id"))
		src := strings.TrimSpace(r.URL.Query().Get("source"))
		br := strings.TrimSpace(r.URL.Query().Get("br"))
		title := strings.TrimSpace(r.URL.Query().Get("title"))
		artist := strings.TrimSpace(r.URL.Query().Get("artist"))
		audioURL, qLabel, err := b.musicOnlineResolveAudioURLWithMeta(cfg, id, src, br, title, artist)
		if err != nil {
			writeClientAPIError(w, http.StatusBadGateway, 5103, err.Error())
			return
		}
		writeClientAPIJSON(w, map[string]any{
			"url":     audioURL,
			"br":      qualityLabelToNumericBR(qLabel),
			"quality": qLabel,
		})
	case "lyric":
		if !cfg.Enabled {
			writeClientAPIError(w, http.StatusServiceUnavailable, 5101, "NAS 服务端音乐源引擎未启用")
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
		title := strings.TrimSpace(r.URL.Query().Get("title"))
		artist := strings.TrimSpace(r.URL.Query().Get("artist"))
		audioURL, _, err := b.musicOnlineResolveAudioURLWithMeta(cfg, id, src, br, title, artist)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadGateway)
			return
		}
		if cfg.SaveOnPlay {
			b.triggerSaveOnPlayAsync(cfg, id, src, r.URL.Query().Get("title"), r.URL.Query().Get("artist"), r.URL.Query().Get("album"), r.URL.Query().Get("coverUrl"), br)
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
