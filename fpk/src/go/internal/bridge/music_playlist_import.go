// Package bridge —— music_playlist_import.go：参考 LengxiQwQ/playlistout 与 MusicFree importMusicSheet
// 实现多平台（网易云 / QQ / 汽水抖音 / 酷狗 / 酷我）分享链接与短链歌单解析，并持久化至 $TRIM_PKGVAR/music_engine/playlists.json。
package bridge

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"
)

// ImportedMusicPlaylist 导入并持久化保存的跨平台歌单。
type ImportedMusicPlaylist struct {
	ID         string             `json:"id"`
	Platform   string             `json:"platform"` // "netease" | "tencent" | "qishui" | "kugou" | "kuwo" | "plugin"
	Title      string             `json:"title"`
	Creator    string             `json:"creator,omitempty"`
	CoverURL   string             `json:"coverUrl,omitempty"`
	SourceURL  string             `json:"sourceUrl,omitempty"`
	TrackCount int                `json:"trackCount"`
	Tracks     []MusicOnlineTrack `json:"tracks"`
	ImportedAt int64              `json:"importedAt"`
}

var (
	musicPlaylistMu  sync.RWMutex
	reExtractHTTPURL = regexp.MustCompile(`https?://[^\s<>"'\]）)]+`)
	reNeteasePLID    = regexp.MustCompile(`(?:playlist(?:/|\?id=)|/m/playlist\?id=|id=)(\d{5,16})`)
	reQQPLID         = regexp.MustCompile(`(?:playlist/|taoge/details\?id=|disstid=|id=)(\d{5,16})`)
	reQishuiPLID     = regexp.MustCompile(`(?:playlist_id=|playlist/)(\d{8,24})`)
	reKugouSpecialID = regexp.MustCompile(`(?:special/single/|global_collection_id=|specialid=)(\d{4,16})`)
	reKuwoPLID       = regexp.MustCompile(`(?:playlist_detail/|pid=)(\d{4,16})`)
	reDigitsOnly     = regexp.MustCompile(`^\d{5,20}$`)
)

func (b *Bridge) musicPlaylistsPath() string {
	return filepath.Join(b.musicEngineRootDir(), "playlists.json")
}

func (b *Bridge) ListImportedPlaylists() []ImportedMusicPlaylist {
	musicPlaylistMu.RLock()
	defer musicPlaylistMu.RUnlock()
	raw, err := os.ReadFile(b.musicPlaylistsPath())
	if err != nil || len(raw) == 0 {
		return []ImportedMusicPlaylist{}
	}
	var list []ImportedMusicPlaylist
	if err := json.Unmarshal(raw, &list); err != nil {
		return []ImportedMusicPlaylist{}
	}
	return list
}

func (b *Bridge) saveImportedPlaylist(pl ImportedMusicPlaylist) error {
	musicPlaylistMu.Lock()
	defer musicPlaylistMu.Unlock()
	var list []ImportedMusicPlaylist
	if raw, err := os.ReadFile(b.musicPlaylistsPath()); err == nil && len(raw) > 0 {
		_ = json.Unmarshal(raw, &list)
	}
	replaced := false
	for i := range list {
		if list[i].ID == pl.ID {
			list[i] = pl
			replaced = true
			break
		}
	}
	if !replaced {
		list = append([]ImportedMusicPlaylist{pl}, list...)
	}
	if len(list) > 60 {
		list = list[:60]
	}
	data, err := json.MarshalIndent(list, "", "  ")
	if err != nil {
		return err
	}
	p := b.musicPlaylistsPath()
	tmp := p + ".tmp"
	if err := os.WriteFile(tmp, data, 0o644); err != nil {
		return err
	}
	return os.Rename(tmp, p)
}

func (b *Bridge) DeleteImportedPlaylist(id string) error {
	musicPlaylistMu.Lock()
	defer musicPlaylistMu.Unlock()
	var list []ImportedMusicPlaylist
	if raw, err := os.ReadFile(b.musicPlaylistsPath()); err == nil && len(raw) > 0 {
		_ = json.Unmarshal(raw, &list)
	}
	next := make([]ImportedMusicPlaylist, 0, len(list))
	for _, pl := range list {
		if pl.ID != id {
			next = append(next, pl)
		}
	}
	data, err := json.MarshalIndent(next, "", "  ")
	if err != nil {
		return err
	}
	return os.WriteFile(b.musicPlaylistsPath(), data, 0o644)
}

// resolvePlaylistFinalURL 提取分享文案中的 URL 并跟随短链跳转获取真实落地地址。
func (b *Bridge) resolvePlaylistFinalURL(ctx context.Context, rawInput string) string {
	trimmed := strings.TrimSpace(rawInput)
	m := reExtractHTTPURL.FindString(trimmed)
	if m == "" {
		return trimmed
	}
	reqCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(reqCtx, http.MethodGet, m, nil)
	if err != nil {
		return m
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
	resp, err := webrsHTTP().Do(req)
	if err != nil {
		return m
	}
	_ = resp.Body.Close()
	if resp.Request != nil && resp.Request.URL != nil {
		return resp.Request.URL.String()
	}
	return m
}

// ImportMusicPlaylist 自动识别网易云 / QQ / 汽水 / 酷狗 / 酷我分享文案或链接并解析导入歌单。
func (b *Bridge) ImportMusicPlaylist(ctx context.Context, rawInput, platformHint string) (ImportedMusicPlaylist, error) {
	input := strings.TrimSpace(rawInput)
	if input == "" {
		return ImportedMusicPlaylist{}, errors.New("请粘贴歌单分享链接或歌单 ID")
	}
	if ctx == nil {
		ctx = context.Background()
	}
	resolvedURL := b.resolvePlaylistFinalURL(ctx, input)
	lower := strings.ToLower(resolvedURL + " " + input)
	pf := strings.ToLower(strings.TrimSpace(platformHint))

	if pf == "" || pf == "auto" {
		switch {
		case strings.Contains(lower, "163.com") || strings.Contains(lower, "163cn.tv") || strings.Contains(lower, "网易云"):
			pf = "netease"
		case strings.Contains(lower, "qq.com") || strings.Contains(lower, "qq音乐"):
			pf = "tencent"
		case strings.Contains(lower, "qishui") || strings.Contains(lower, "douyin.com") || strings.Contains(lower, "汽水"):
			pf = "qishui"
		case strings.Contains(lower, "kugou.com") || strings.Contains(lower, "酷狗"):
			pf = "kugou"
		case strings.Contains(lower, "kuwo.cn") || strings.Contains(lower, "酷我"):
			pf = "kuwo"
		case reDigitsOnly.MatchString(input):
			pf = "netease"
		}
	}

	var pl ImportedMusicPlaylist
	var err error
	switch pf {
	case "netease":
		pl, err = b.importNeteasePlaylist(ctx, resolvedURL, input)
	case "tencent", "qq":
		pl, err = b.importQQPlaylist(ctx, resolvedURL, input)
	case "qishui":
		pl, err = b.importQishuiPlaylist(ctx, resolvedURL, input)
	case "kugou":
		pl, err = b.importKugouPlaylist(ctx, resolvedURL, input)
	case "kuwo":
		pl, err = b.importKuwoPlaylist(ctx, resolvedURL, input)
	default:
		// 回退尝试已启用的 MusicFree 歌单导入插件
		pl, err = b.importPlaylistViaMusicFreePlugin(ctx, resolvedURL)
	}
	if err != nil {
		// 若原生解析失败且存在支持 importMusicSheet 的 MusicFree 插件，自动兜底尝试
		if fallback, fErr := b.importPlaylistViaMusicFreePlugin(ctx, resolvedURL); fErr == nil && len(fallback.Tracks) > 0 {
			pl = fallback
			err = nil
		}
	}
	if err != nil {
		return ImportedMusicPlaylist{}, err
	}
	if len(pl.Tracks) == 0 {
		return ImportedMusicPlaylist{}, errors.New("未解析到歌单曲目，请检查链接是否为公开歌单")
	}
	pl.TrackCount = len(pl.Tracks)
	pl.ImportedAt = time.Now().UnixMilli()
	if pl.SourceURL == "" {
		pl.SourceURL = resolvedURL
	}
	_ = b.saveImportedPlaylist(pl)
	return pl, nil
}

func (b *Bridge) importNeteasePlaylist(ctx context.Context, resolvedURL, raw string) (ImportedMusicPlaylist, error) {
	pid := ""
	if m := reNeteasePLID.FindStringSubmatch(resolvedURL); len(m) > 1 {
		pid = m[1]
	} else if reDigitsOnly.MatchString(raw) {
		pid = raw
	}
	if pid == "" {
		return ImportedMusicPlaylist{}, errors.New("未能从链接提取网易云歌单 ID")
	}
	nc := b.neteaseClient()
	obj, err := nc.eapiPost(ctx, "/api/v6/playlist/detail", map[string]any{
		"id": pid,
		"n":  200,
		"s":  0,
	})
	if err != nil {
		// 公开网页 API 兜底
		body, st, gErr := b.fetchUpstreamJSON("https://music.163.com/api/v6/playlist/detail?id=" + url.QueryEscape(pid) + "&n=200")
		if gErr != nil || st >= 400 {
			return ImportedMusicPlaylist{}, fmt.Errorf("网易云歌单请求失败: %v", err)
		}
		if uErr := json.Unmarshal(body, &obj); uErr != nil {
			return ImportedMusicPlaylist{}, uErr
		}
	}
	plObj, _ := obj["playlist"].(map[string]any)
	title := anyToString(plObj["name"])
	if title == "" {
		title = "网易云歌单 " + pid
	}
	cover := strings.Replace(anyToString(plObj["coverImgUrl"]), "http://", "https://", 1)
	creatorObj, _ := plObj["creator"].(map[string]any)
	rows, _ := plObj["tracks"].([]any)
	tracks := make([]MusicOnlineTrack, 0, len(rows))
	for _, r := range rows {
		if m, ok := r.(map[string]any); ok {
			if tr, ok2 := parseNeteaseSongMap(m); ok2 {
				tracks = append(tracks, tr)
			}
		}
	}
	return ImportedMusicPlaylist{
		ID:        "wy_" + pid,
		Platform:  "netease",
		Title:     title,
		Creator:   anyToString(creatorObj["nickname"]),
		CoverURL:  cover,
		SourceURL: "https://music.163.com/#/playlist?id=" + pid,
		Tracks:    tracks,
	}, nil
}

func (b *Bridge) importQQPlaylist(ctx context.Context, resolvedURL, raw string) (ImportedMusicPlaylist, error) {
	pid := ""
	if m := reQQPLID.FindStringSubmatch(resolvedURL); len(m) > 1 {
		pid = m[1]
	} else if reDigitsOnly.MatchString(raw) {
		pid = raw
	}
	if pid == "" {
		return ImportedMusicPlaylist{}, errors.New("未能从链接提取 QQ 音乐歌单 ID")
	}
	apiURL := "https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg?type=1&json=1&utf8=1&onlysong=0&disstid=" + url.QueryEscape(pid) + "&format=json"
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, apiURL, nil)
	if err != nil {
		return ImportedMusicPlaylist{}, err
	}
	req.Header.Set("Referer", "https://y.qq.com/")
	req.Header.Set("User-Agent", qqMusicNativeUA)
	resp, err := b.client.Do(req)
	if err != nil {
		return ImportedMusicPlaylist{}, err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return ImportedMusicPlaylist{}, err
	}
	var obj struct {
		CDList []struct {
			DissName string           `json:"dissname"`
			Nick     string           `json:"nickname"`
			Logo     string           `json:"logo"`
			SongList []map[string]any `json:"songlist"`
		} `json:"cdlist"`
	}
	if err := json.Unmarshal(body, &obj); err != nil || len(obj.CDList) == 0 {
		return ImportedMusicPlaylist{}, errors.New("解析 QQ 音乐公开歌单失败")
	}
	cd := obj.CDList[0]
	tracks := make([]MusicOnlineTrack, 0, len(cd.SongList))
	for _, s := range cd.SongList {
		mid := anyToString(s["songmid"])
		name := anyToString(s["songname"])
		if mid == "" || name == "" {
			continue
		}
		var singers []string
		if arr, ok := s["singer"].([]any); ok {
			for _, it := range arr {
				if sm, ok2 := it.(map[string]any); ok2 {
					if nm := anyToString(sm["name"]); nm != "" {
						singers = append(singers, nm)
					}
				}
			}
		}
		albMid := anyToString(s["albummid"])
		tracks = append(tracks, MusicOnlineTrack{
			ID:       mid,
			Title:    name,
			Artist:   strings.Join(singers, " / "),
			Artists:  singers,
			Album:    anyToString(s["albumname"]),
			Source:   "tencent",
			PicID:    albMid,
			UrlID:    mid,
			LyricID:  mid,
			CoverURL: qqAlbumCoverURL(albMid),
			Duration: anyToInt64(s["interval"]) * 1000,
		})
	}
	return ImportedMusicPlaylist{
		ID:        "tx_" + pid,
		Platform:  "tencent",
		Title:     cd.DissName,
		Creator:   cd.Nick,
		CoverURL:  strings.Replace(cd.Logo, "http://", "https://", 1),
		SourceURL: "https://y.qq.com/n/ryqq/playlist/" + pid,
		Tracks:    tracks,
	}, nil
}

func (b *Bridge) importQishuiPlaylist(ctx context.Context, resolvedURL, raw string) (ImportedMusicPlaylist, error) {
	pid := ""
	if m := reQishuiPLID.FindStringSubmatch(resolvedURL); len(m) > 1 {
		pid = m[1]
	} else if reDigitsOnly.MatchString(raw) {
		pid = raw
	}
	if pid == "" {
		return ImportedMusicPlaylist{}, errors.New("未能从链接提取汽水音乐歌单 ID")
	}
	shareURL := "https://music.douyin.com/qishui/share/playlist?playlist_id=" + url.QueryEscape(pid)
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, shareURL, nil)
	if err != nil {
		return ImportedMusicPlaylist{}, err
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148")
	resp, err := webrsHTTP().Do(req)
	if err != nil {
		return ImportedMusicPlaylist{}, err
	}
	defer resp.Body.Close()
	htmlBytes, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return ImportedMusicPlaylist{}, err
	}
	htmlStr := string(htmlBytes)
	// 提取汽水分享页内嵌 _ROUTER_DATA JSON（参考 LengxiQwQ/playlistout）
	reRouter := regexp.MustCompile(`_ROUTER_DATA\s*=\s*(\{[\s\S]*?\})\s*;</script>`)
	m := reRouter.FindStringSubmatch(htmlStr)
	if len(m) < 2 {
		return ImportedMusicPlaylist{}, errors.New("未从汽水分享页找到歌单数据（可能已设为私密）")
	}
	var root map[string]any
	if err := json.Unmarshal([]byte(m[1]), &root); err != nil {
		return ImportedMusicPlaylist{}, errors.New("解析汽水歌单页面数据失败")
	}
	title := "汽水歌单 " + pid
	var tracks []MusicOnlineTrack
	var walk func(any)
	walk = func(node any) {
		switch x := node.(type) {
		case map[string]any:
			if pl, ok := x["playlist"].(map[string]any); ok {
				if nm := anyToString(pl["title"]); nm != "" {
					title = nm
				}
			}
			if list, ok := x["trackList"].([]any); ok && len(list) > 0 && len(tracks) == 0 {
				for _, item := range list {
					tm, ok2 := item.(map[string]any)
					if !ok2 {
						continue
					}
					if inner, ok3 := tm["track"].(map[string]any); ok3 {
						tm = inner
					}
					name := anyToString(tm["name"])
					if name == "" {
						continue
					}
					var artists []string
					if arr, ok3 := tm["artists"].([]any); ok3 {
						for _, a := range arr {
							if am, ok4 := a.(map[string]any); ok4 {
								if nm := anyToString(am["name"]); nm != "" {
									artists = append(artists, nm)
								}
							}
						}
					}
					albName := ""
					if am, ok3 := tm["album"].(map[string]any); ok3 {
						albName = anyToString(am["name"])
					}
					tid := anyToString(tm["id"])
					if tid == "" {
						tid = fmt.Sprintf("qs_%d", len(tracks)+1)
					}
					tracks = append(tracks, MusicOnlineTrack{
						ID:       tid,
						Title:    name,
						Artist:   strings.Join(artists, " / "),
						Artists:  artists,
						Album:    albName,
						Source:   "netease", // 汽水曲目经聚合源跨平台匹配播放
						PicID:    tid,
						UrlID:    tid,
						LyricID:  tid,
						Duration: anyToInt64(tm["duration"]),
					})
				}
			}
			for _, v := range x {
				walk(v)
			}
		case []any:
			for _, v := range x {
				walk(v)
			}
		}
	}
	walk(root)
	return ImportedMusicPlaylist{
		ID:        "qs_" + pid,
		Platform:  "qishui",
		Title:     title,
		SourceURL: shareURL,
		Tracks:    tracks,
	}, nil
}

func (b *Bridge) importKugouPlaylist(ctx context.Context, resolvedURL, raw string) (ImportedMusicPlaylist, error) {
	sid := ""
	if m := reKugouSpecialID.FindStringSubmatch(resolvedURL); len(m) > 1 {
		sid = m[1]
	} else if reDigitsOnly.MatchString(raw) {
		sid = raw
	}
	if sid == "" {
		return ImportedMusicPlaylist{}, errors.New("未能从链接提取酷狗歌单 ID")
	}
	body, st, err := b.fetchUpstreamJSON("http://mobilecdnbj.kugou.com/api/v3/special/song?specialid=" + url.QueryEscape(sid) + "&page=1&pagesize=100")
	if err != nil || st >= 400 {
		return ImportedMusicPlaylist{}, errors.New("获取酷狗歌单失败")
	}
	var obj struct {
		Data struct {
			Info []map[string]any `json:"info"`
		} `json:"data"`
	}
	if err := json.Unmarshal(body, &obj); err != nil {
		return ImportedMusicPlaylist{}, err
	}
	tracks := make([]MusicOnlineTrack, 0, len(obj.Data.Info))
	for _, r := range obj.Data.Info {
		hash := anyToString(r["hash"])
		fn := anyToString(r["filename"])
		if hash == "" || fn == "" {
			continue
		}
		artist, title := "", fn
		if a, t, ok := strings.Cut(fn, " - "); ok {
			artist, title = strings.TrimSpace(a), strings.TrimSpace(t)
		}
		tracks = append(tracks, MusicOnlineTrack{
			ID:       hash,
			Title:    title,
			Artist:   artist,
			Artists:  splitArtists(artist),
			Album:    anyToString(r["remark"]),
			Source:   "kugou",
			PicID:    hash,
			UrlID:    hash,
			LyricID:  hash,
			Duration: anyToInt64(r["duration"]) * 1000,
		})
	}
	return ImportedMusicPlaylist{
		ID:        "kg_" + sid,
		Platform:  "kugou",
		Title:     "酷狗歌单 " + sid,
		SourceURL: resolvedURL,
		Tracks:    tracks,
	}, nil
}

func (b *Bridge) importKuwoPlaylist(ctx context.Context, resolvedURL, raw string) (ImportedMusicPlaylist, error) {
	pid := ""
	if m := reKuwoPLID.FindStringSubmatch(resolvedURL); len(m) > 1 {
		pid = m[1]
	} else if reDigitsOnly.MatchString(raw) {
		pid = raw
	}
	if pid == "" {
		return ImportedMusicPlaylist{}, errors.New("未能从链接提取酷我歌单 ID")
	}
	body, st, err := b.fetchUpstreamJSON("http://nplserver.kuwo.cn/pl.svc?op=getlistinfo&pid=" + url.QueryEscape(pid) + "&pn=0&rn=100&encode=utf8&keyset=pl2012&identity=kuwo&pcmp4=1&vipver=MUSIC_9.0.5.0_W1&newver=1")
	if err != nil || st >= 400 {
		return ImportedMusicPlaylist{}, errors.New("获取酷我歌单失败")
	}
	var obj struct {
		Title     string           `json:"title"`
		Pic       string           `json:"pic"`
		UName     string           `json:"uname"`
		MusicList []map[string]any `json:"musiclist"`
	}
	if err := json.Unmarshal(body, &obj); err != nil {
		return ImportedMusicPlaylist{}, err
	}
	tracks := make([]MusicOnlineTrack, 0, len(obj.MusicList))
	for _, r := range obj.MusicList {
		id := anyToString(r["id"])
		name := anyToString(r["name"])
		if id == "" || name == "" {
			continue
		}
		artist := anyToString(r["artist"])
		tracks = append(tracks, MusicOnlineTrack{
			ID:       id,
			Title:    name,
			Artist:   artist,
			Artists:  splitArtists(artist),
			Album:    anyToString(r["album"]),
			Source:   "kuwo",
			PicID:    id,
			UrlID:    id,
			LyricID:  id,
			Duration: anyToInt64(r["duration"]) * 1000,
		})
	}
	return ImportedMusicPlaylist{
		ID:        "kw_" + pid,
		Platform:  "kuwo",
		Title:     obj.Title,
		Creator:   obj.UName,
		CoverURL:  obj.Pic,
		SourceURL: resolvedURL,
		Tracks:    tracks,
	}, nil
}

func (b *Bridge) importPlaylistViaMusicFreePlugin(ctx context.Context, targetURL string) (ImportedMusicPlaylist, error) {
	plugins := b.ListMusicPlugins()
	for _, p := range plugins {
		if !p.Enabled || p.Protocol != "musicfree" {
			continue
		}
		hasCap := false
		for _, c := range p.Capabilities {
			if c == "importMusicSheet" {
				hasCap = true
				break
			}
		}
		if !hasCap {
			continue
		}
		script, err := b.readMusicPluginScript(p.ID)
		if err != nil {
			continue
		}
		res, err := b.runMusicJSAction(ctx, script, "musicfree", "importMusicSheet", map[string]any{
			"url": targetURL,
		})
		if err != nil {
			continue
		}
		if ok, _ := res["ok"].(bool); !ok {
			continue
		}
		rows, _ := res["data"].([]any)
		if len(rows) == 0 {
			continue
		}
		src := inferSourceFromMusicFreePlugin(p)
		tracks := make([]MusicOnlineTrack, 0, len(rows))
		for _, raw := range rows {
			m, ok := raw.(map[string]any)
			if !ok {
				continue
			}
			id := anyToString(m["id"])
			title := anyToString(m["title"])
			if id == "" || title == "" {
				continue
			}
			artist := anyToString(m["artist"])
			tracks = append(tracks, MusicOnlineTrack{
				ID:       id,
				Title:    title,
				Artist:   artist,
				Artists:  splitArtists(artist),
				Album:    anyToString(m["album"]),
				Source:   src,
				PluginID: p.ID,
				PicID:    id,
				UrlID:    id,
				LyricID:  id,
				CoverURL: anyToString(m["artwork"]),
			})
		}
		if len(tracks) > 0 {
			return ImportedMusicPlaylist{
				ID:        "mf_" + musicScriptIDFor(targetURL),
				Platform:  "plugin",
				Title:     "导入歌单（" + p.Name + "）",
				SourceURL: targetURL,
				Tracks:    tracks,
			}, nil
		}
	}
	return ImportedMusicPlaylist{}, errors.New("暂未识别该歌单平台，可导入对应 MusicFree 歌单插件后重试")
}
