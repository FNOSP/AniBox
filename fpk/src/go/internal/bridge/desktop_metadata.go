// desktop_metadata.go —— [lc-2548] 元数据编辑命令族网页版（metadata_override.rs 照抄）。
//
// 搜索 = TMDB + Bangumi 两路镜像并发合并；override 存 config 键 metadata_overrides
// （桌面落 app_data_dir/metadata_overrides.json——NAS 上 config.json 同目录，安全边界一致）。
// 不调用飞牛任何写接口（桌面同口径：只写本地，前端另有 best-effort 回填链路）。
package bridge

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

var metaSearchCache = &syncMapTTL{}

// tmdbSearchRaw 复用 handleTmdbSearch 的归一（desktop_images.go）。
func (b *Bridge) tmdbSearchItems(query, mt, year string) ([]map[string]any, error) {
	page := int64(1)
	params := map[string]string{"query": query, "include_adult": "false", "page": "1"}
	if y := strings.TrimSpace(year); len(y) == 4 {
		if mt == "movie" {
			params["year"] = y
		} else {
			params["first_air_date_year"] = y
		}
	}
	st, raw, err := b.tmdbGet("/search/"+mt, params)
	if err != nil {
		return nil, errors.New(publicError(err))
	}
	if st < 200 || st >= 300 {
		return nil, fmt.Errorf("TMDB 数据获取失败。")
	}
	today := time.Now().Format("2006-01-02")
	payload := tmdbSearchPayload(raw, mt == "movie", today, int(page), query)
	items, _ := payload["items"].([]map[string]any)
	return items, nil
}

// bgmSearchSubjects 桌面 search_subjects：POST /v0/search/subjects body 只有 keyword。
func (b *Bridge) bgmSearchSubjects(query string, limit int) []any {
	raw, err := b.bgmCall(http.MethodPost, "/v0/search/subjects", "", mustJSONCommunity(map[string]any{"keyword": query}))
	if err != nil {
		return []any{}
	}
	var v struct {
		Data []any `json:"data"`
	}
	if json.Unmarshal(raw, &v) != nil {
		return []any{}
	}
	if len(v.Data) > limit {
		v.Data = v.Data[:limit]
	}
	return v.Data
}

// handleMetadataSearch 两路并发合并（桌面 metadata_search 同形状）。
func (b *Bridge) handleMetadataSearch(arg map[string]any) (any, error) {
	query := strings.TrimSpace(strOf(arg["query"]))
	if query == "" {
		return nil, errors.New("搜索关键词为空")
	}
	mt := strings.ToLower(strOf(arg["mediaType"]))
	type resT struct {
		tmdb []map[string]any
		bgm  []any
		tErr string
		bErr string
	}
	var r resT
	if mt == "movie" || mt == "tv" {
		items, err := b.tmdbSearchItems(query, mt, strOf(arg["year"]))
		if err != nil {
			r.tErr = err.Error()
		} else {
			r.tmdb = items
		}
	} else {
		var wg sync.WaitGroup
		var tvItems, mvItems []map[string]any
		var bgmItems []any
		var tvErr, mvErr string
		wg.Add(3)
		go func() {
			defer wg.Done()
			items, err := b.tmdbSearchItems(query, "tv", "")
			if err != nil {
				tvErr = err.Error()
			} else {
				tvItems = items
			}
		}()
		go func() {
			defer wg.Done()
			items, err := b.tmdbSearchItems(query, "movie", "")
			if err != nil {
				mvErr = err.Error()
			} else {
				mvItems = items
			}
		}()
		go func() {
			defer wg.Done()
			bgmItems = b.bgmSearchSubjects(query, 20)
		}()
		wg.Wait()
		r.tmdb = append(tvItems, mvItems...)
		r.bgm = bgmItems
		if len(r.tmdb) == 0 {
			if tvErr != "" {
				r.tErr = tvErr
			} else if mvErr != "" {
				r.tErr = mvErr
			}
		}
	}
	if mt == "movie" || mt == "tv" {
		// 单类型：bgm 只对 tv 有意义（动画）
		if mt == "tv" {
			r.bgm = b.bgmSearchSubjects(query, 20)
		}
	}

	tmdbOut := []map[string]any{}
	for _, it := range r.tmdb {
		poster := strOf(it["poster"])
		if poster != "" && !strings.HasPrefix(poster, "http") {
			poster = "https://image.tmdb.org/t/p/w500" + poster
		}
		bd := strOf(it["backdropPath"])
		if bd != "" && !strings.HasPrefix(bd, "http") {
			bd = "https://image.tmdb.org/t/p/w780" + bd
		}
		subtitle := "剧集"
		if strOf(it["mediaType"]) == "movie" || strings.Contains(mt, "movie") {
			subtitle = "电影"
		}
		tmdbOut = append(tmdbOut, map[string]any{
			"source": "tmdb", "id": fmt.Sprint(it["tmdbId"]),
			"title": strOf(it["title"]), "originalTitle": strOf(it["originalTitle"]),
			"year": strOf(it["year"]), "date": strOf(it["date"]),
			"overview": strOf(it["overview"]), "rating": it["rating"],
			"poster": poster, "backdrop": bd,
			"seasons": 0, "episodes": 0, "subtitle": subtitle,
		})
	}
	bgmOut := []map[string]any{}
	for _, it := range r.bgm {
		m, ok := it.(map[string]any)
		if !ok {
			continue
		}
		images, _ := m["images"].(map[string]any)
		raw := coverFallback(images, []string{"large", "common", "medium", "small", "grid"})
		poster := ""
		if raw != "" {
			clean := strings.TrimPrefix(raw, "https://lain.bgm.tv")
			clean = strings.TrimPrefix(clean, "http://lain.bgm.tv")
			clean = strings.TrimPrefix(clean, "//lain.bgm.tv")
			if strings.HasPrefix(clean, "/") {
				poster = "/app/fntvplus/img/__bgm" + clean
			} else if strings.HasPrefix(raw, "http://") || strings.HasPrefix(raw, "https://") {
				poster = raw
			} else {
				poster = "/app/fntvplus/img/__bgm/" + strings.TrimPrefix(clean, "/")
			}
		}
		date := strOf(m["date"])
		year := ""
		if len(date) >= 4 {
			year = date[:4]
		}
		eps := int64Of(m["eps"])
		title := strOr(m["name_cn"], strOf(m["name"]))
		bgmOut = append(bgmOut, map[string]any{
			"source": "bgm", "id": fmt.Sprint(int64Of(m["id"])),
			"title": title, "originalTitle": strOf(m["name"]),
			"year": year, "date": date,
			"overview": strOf(m["summary"]), "rating": m["score"],
			"poster": poster, "backdrop": "",
			"seasons": 0, "episodes": int(eps),
			"subtitle": strOr(m["platform"], "Bangumi"),
		})
	}
	errs := map[string]string{}
	if r.tErr != "" {
		errs["tmdb"] = r.tErr
	}
	if len(r.bgm) == 0 {
		errs["bgm"] = ""
	}
	out := map[string]any{"query": query, "tmdb": tmdbOut, "bgm": bgmOut, "errors": errs}
	metaSearchCache.put("ms:"+query+":"+mt, out)
	return out, nil
}

// metaOverridesTable config 键 metadata_overrides（map[guid]choice）。
func (b *Bridge) metaOverridesTable() map[string]map[string]any {
	raw := getSetting(b.cfg, "metadata_overrides")
	if raw == "" {
		return map[string]map[string]any{}
	}
	var m map[string]map[string]any
	if json.Unmarshal([]byte(raw), &m) != nil {
		return map[string]map[string]any{}
	}
	return m
}

func (b *Bridge) metaOverridesSave(m map[string]map[string]any) {
	raw, _ := json.Marshal(m)
	_ = b.cfg.SetSetting("metadata_overrides", string(raw))
}

func (b *Bridge) handleMetadataGetOverride(arg map[string]any) (any, error) {
	guid := strings.TrimSpace(strOf(arg["seriesGuid"]))
	if guid == "" {
		return nil, nil
	}
	tbl := b.metaOverridesTable()
	if c, ok := tbl[guid]; ok {
		return c, nil
	}
	return nil, nil
}

// handleMetadataSetOverride 校验 + 写本地（桌面 metadata_set_override 同口径）。
func (b *Bridge) handleMetadataSetOverride(arg map[string]any) (any, error) {
	guid := strings.TrimSpace(strOf(arg["seriesGuid"]))
	if guid == "" {
		return nil, errors.New("缺少剧 guid")
	}
	choice, _ := arg["choice"].(map[string]any)
	if choice == nil {
		return nil, errors.New("缺少 choice")
	}
	if strOf(choice["source"]) == "" || strOf(choice["id"]) == "" || strOf(choice["title"]) == "" {
		return nil, errors.New("choice 缺少 source/id/title")
	}
	choice["updatedAt"] = time.Now().UnixMilli()
	tbl := b.metaOverridesTable()
	tbl[guid] = choice
	b.metaOverridesSave(tbl)
	return choice, nil
}

func (b *Bridge) handleMetadataClearOverride(arg map[string]any) (any, error) {
	guid := strings.TrimSpace(strOf(arg["seriesGuid"]))
	if guid == "" {
		return nil, errors.New("缺少剧 guid")
	}
	tbl := b.metaOverridesTable()
	if _, ok := tbl[guid]; !ok {
		return false, nil
	}
	delete(tbl, guid)
	b.metaOverridesSave(tbl)
	return true, nil
}

// queryEscapeURL 保留给 audit 用的 URL 编码别名。
func queryEscapeURL(s string) string { return url.QueryEscape(s) }
