// desktop_tmdb.go —— [lc-2540] 桌面 tmdb 命令族网页版（下划线命名 → Go 镜像取数）。
//
// 与桌面 tmdb.rs::tmdb_polaris_shelf / tmdb_discover 逐条对齐：
//
//	· discover_path/popular_path/trending_path/anime_path 四条路径公式原样（language=zh-CN、
//	  vote_count 例外、anime 的 with_genres=16+with_original_language=ja+近半年窗口）；
//	· discover_payload 归一形状同 tmdb.rs（poster/backdropPath 裸路径 + genres 官方中文表）；
//	· 缓存：内存 3 天（桌面 DISCOVER_TTL_* 全 3d）；force 跳缓存（网页端不做 ETag 条件请求，
//	  影响仅是 304 省流量——语义不变）。
package bridge

import (
	"errors"
	"fmt"
	"sync"
	"time"
)

const tmdbLang = "zh-CN"

const desktopTTL = 3 * 24 * time.Hour

// tmdbMemCache 内存缓存（json:tmdb:* 同键名口径）
var tmdbMemCache = &syncMapTTL{}

// civilFromDays 公历日序数 → (y, m, d)（桌面 civil_from_days 等价；epoch=1970-01-01）。
func civilFromDays(z int64) (int, int, int) {
	t := time.Unix(z*86400, 0).UTC()
	return t.Year(), int(t.Month()), t.Day()
}

func daysFromCivil(y, m, d int) int64 {
	return int64(time.Date(y, time.Month(m), d, 0, 0, 0, 0, time.UTC).Unix() / 86400)
}

func todayYmd() string { return time.Now().Format("2006-01-02") }

// quarterBounds 当季/下季首末（桌面 quarter_bounds 原逻辑）。
func quarterBounds(y, m int, next bool) (string, string) {
	startM := (m-1)/3*3 + 1
	year := y
	if next {
		startM += 3
		if startM > 12 {
			startM -= 12
			year++
		}
	}
	endM := startM + 2
	ny, nm := year, endM+1
	if endM == 12 {
		ny, nm = year+1, 1
	}
	lastDay := int(daysFromCivil(ny, nm, 1) - daysFromCivil(year, endM, 1))
	return fmt.Sprintf("%04d-%02d-01", year, startM), fmt.Sprintf("%04d-%02d-%02d", year, endM, lastDay)
}

// tmdbDiscoverPath / popular / trending / anime（桌面同款路径公式）。
func tmdbDiscoverPath(mt, gteKey, gte, lteKey, lte string, voteMin bool, page int64) string {
	p := fmt.Sprintf("/3/discover/%s?sort_by=popularity.desc&%s=%s&language=%s", mt, gteKey, gte, tmdbLang)
	if lte != "" {
		p += fmt.Sprintf("&%s=%s", lteKey, lte)
	}
	if voteMin {
		p += "&vote_count.gte=5"
	}
	return fmt.Sprintf("%s&page=%d", p, page)
}

func tmdbPopularPath(mt string, page int64) string {
	return fmt.Sprintf("/3/discover/%s?sort_by=popularity.desc&vote_count.gte=100&language=%s&page=%d", mt, tmdbLang, page)
}

func tmdbTrendingPath(mt string) string {
	return fmt.Sprintf("/3/trending/%s/week?language=%s", mt, tmdbLang)
}

func tmdbAnimePath(gte string, page int64) string {
	return fmt.Sprintf("/3/discover/tv?sort_by=popularity.desc&with_genres=16&with_original_language=ja&first_air_date.gte=%s&vote_count.gte=50&language=%s&page=%d", gte, tmdbLang, page)
}

// tmdbDiscoverPayload 照桌面 discover_payload 归一（TmdbDiscoverItem 形状）。
func tmdbDiscoverPayload(raw map[string]any, isMovie bool, today, mode, mediaType string, next bool, gte, lte string, page int64) map[string]any {
	results, _ := raw["results"].([]any)
	items := []map[string]any{}
	for _, r := range results {
		m, ok := r.(map[string]any)
		if !ok {
			continue
		}
		id := int64Of(m["id"])
		if id <= 0 {
			continue
		}
		var title, original, date string
		if isMovie {
			title = strOr(m["title"], strOf(m["original_title"]))
			original = strOf(m["original_title"])
			date = strOf(m["release_date"])
		} else {
			title = strOr(m["name"], strOf(m["original_name"]))
			original = strOf(m["original_name"])
			date = strOf(m["first_air_date"])
		}
		state := "unknown"
		if date != "" {
			if date > today {
				state = "upcoming"
			} else {
				state = "airing"
			}
		}
		seasonName := "current"
		if mode == "upcoming" || mode == "popular" || mode == "trending" || mode == "anime" {
			seasonName = mode
		} else if next {
			seasonName = "next"
		}
		items = append(items, map[string]any{
			"tmdbId":        id,
			"title":         title,
			"originalTitle": original,
			"year":          yearOfDate(date),
			"date":          date,
			"state":         state,
			"rating":        jsNum(m["vote_average"]),
			"votes":         int(int64Of(m["vote_count"])),
			"popularity":    jsNum(m["popularity"]),
			"poster":        strOf(m["poster_path"]),
			"backdropPath":  strOf(m["backdrop_path"]),
			"genres":        genreNamesFromIDs(m["genre_ids"]),
			"overview":      strOf(m["overview"]),
		})
		_ = seasonName
	}
	season := "current"
	if mode == "upcoming" || mode == "popular" || mode == "trending" || mode == "anime" {
		season = mode
	} else if next {
		season = "next"
	}
	return map[string]any{
		"mode":       mode,
		"mediaType":  mediaType,
		"season":     season,
		"gte":        gte,
		"lte":        lte,
		"page":       int(page),
		"total":      int(int64Of(raw["total_results"])),
		"totalPages": int(int64Of(raw["total_pages"])),
		"items":      items,
	}
}

// handleTmdbPolarisShelf 桌面 tmdb_polaris_shelf 网页版（tmdb.rs:1985 等价）：
// trending_day → /3/trending/{mt}/day；trending_week → /week；discover → 按 def 拼过滤参数。
// animeFilter = 结果保留 genre_ids 含 16 的条目（Rust 原口径）。
func (b *Bridge) handleTmdbPolarisShelf(arg map[string]any) (any, error) {
	keyID := strOr(arg["key"], "shelf")
	kind := strOr(arg["kind"], "discover")
	isMovie := strOf(arg["mediaType"]) == "movie"
	mt := "tv"
	if isMovie {
		mt = "movie"
	}
	animeFilter := boolOf(arg["animeFilter"])
	force := boolOf(arg["force"])
	page := int64Of(arg["page"])
	if page < 1 {
		page = 1
	}
	if page > 5 {
		page = 5
	}
	today := todayYmd()

	var path string
	switch kind {
	case "trending_day":
		path = fmt.Sprintf("/3/trending/%s/day?language=%s&page=%d", mt, tmdbLang, page)
	case "trending_week":
		path = fmt.Sprintf("/3/trending/%s/week?language=%s&page=%d", mt, tmdbLang, page)
	default:
		sortBy := strOr(arg["sortBy"], "popularity.desc")
		p := fmt.Sprintf("/3/discover/%s?sort_by=%s&language=%s&page=%d", mt, sortBy, tmdbLang, page)
		if vc := int64Of(arg["voteCountGte"]); vc > 0 {
			p += fmt.Sprintf("&vote_count.gte=%d", vc)
		}
		if days := int64Of(arg["dateGteDaysAgo"]); days > 0 {
			d := nowDays() - days
			y, m, dd := civilFromDays(d)
			gteKey := "first_air_date.gte"
			if isMovie {
				gteKey = "primary_release_date.gte"
			}
			p += fmt.Sprintf("&%s=%04d-%02d-%02d", gteKey, y, m, dd)
		}
		for param, field := range map[string]string{
			"with_genres": "withGenres", "without_genres": "withoutGenres",
			"with_networks": "withNetworks", "with_companies": "withCompanies",
			"with_original_language": "withOriginalLanguage", "with_origin_country": "withOriginCountry",
		} {
			if val := strOf(arg[field]); val != "" {
				p += fmt.Sprintf("&%s=%s", param, val)
			}
		}
		path = p
	}

	cacheKey := fmt.Sprintf("json:tmdb:polaris:v2|%s|%s|%s|%d|%v", keyID, mt, kind, page, animeFilter)
	if !force {
		if c := tmdbMemCache.get(cacheKey, desktopTTL); c != nil {
			return c, nil
		}
	}
	st, raw, err := b.tmdbGetRaw(path)
	if err != nil {
		return nil, errors.New(publicError(err))
	}
	if st < 200 || st >= 300 {
		return nil, fmt.Errorf("TMDB 数据获取失败。")
	}
	if animeFilter {
		if arr, ok := raw["results"].([]any); ok {
			kept := []any{}
			for _, it := range arr {
				if m, ok := it.(map[string]any); ok {
					for _, g := range toAnyArr(m["genre_ids"]) {
						if int64Of(g) == 16 {
							kept = append(kept, it)
							break
						}
					}
				}
			}
			raw["results"] = kept
		}
	}
	out := tmdbDiscoverPayload(raw, isMovie, today, kind, keyID, false, "", "", page)
	if m, ok := out["mode"].(string); ok {
		out["mode"] = m
	}
	out["key"] = keyID
	out["changed"] = true
	tmdbMemCache.put(cacheKey, out)
	return out, nil
}

// handleTmdbDiscover 桌面 tmdb_discover 网页版（tmdb.rs:1924）：五种模式 + 季度窗口。
func (b *Bridge) handleTmdbDiscover(arg map[string]any) (any, error) {
	isMovie := strOf(arg["mediaType"]) == "movie"
	mode := strOr(arg["mode"], "season")
	switch mode {
	case "upcoming", "popular", "trending", "anime":
	default:
		mode = "season"
	}
	next := strOf(arg["season"]) == "next"
	page := int64Of(arg["page"])
	if page < 1 {
		page = 1
	}
	if page > 25 {
		page = 25
	}
	force := boolOf(arg["force"])
	mt := "tv"
	if isMovie {
		mt = "movie"
	}
	gteKey, lteKey := "first_air_date.gte", "first_air_date.lte"
	if isMovie {
		gteKey, lteKey = "primary_release_date.gte", "primary_release_date.lte"
	}
	today := todayYmd()

	var gte, lte string
	switch mode {
	case "upcoming":
		gte = today
	case "popular", "trending":
		// 全时段/周榜端点：无日期窗口
	case "anime":
		gte = ymdFromDays(nowDays() - 180)
	default:
		ty, tm, _ := civilFromDays(nowDays())
		gte, lte = quarterBounds(ty, tm, next)
	}

	var path string
	switch mode {
	case "popular":
		path = tmdbPopularPath(mt, page)
	case "trending":
		path = tmdbTrendingPath(mt)
	case "anime":
		path = tmdbAnimePath(gte, page)
	default:
		path = tmdbDiscoverPath(mt, gteKey, gte, lteKey, lte, mode == "season", page)
	}

	seasonKey := mode
	if mode == "season" {
		if next {
			seasonKey = "next"
		} else {
			seasonKey = "current"
		}
	}
	keyWindow := ""
	if mode == "season" {
		keyWindow = gte + "|" + lte
	}
	cacheKey := fmt.Sprintf("json:tmdb:discover:v2|%s|%s|%s|%d|%s", mt, mode, seasonKey, page, keyWindow)
	if !force {
		if c := tmdbMemCache.get(cacheKey, desktopTTL); c != nil {
			return c, nil
		}
	}
	st, raw, err := b.tmdbGetRaw(path)
	if err != nil {
		return nil, errors.New(publicError(err))
	}
	if st < 200 || st >= 300 {
		return nil, fmt.Errorf("TMDB 数据获取失败。")
	}
	out := tmdbDiscoverPayload(raw, isMovie, today, mode, mt, next, gte, lte, page)
	out["changed"] = true
	tmdbMemCache.put(cacheKey, out)
	return out, nil
}

// ───────────────────────── 小工具 ─────────────────────────

func nowDays() int64 { return int64(time.Now().Unix() / 86400) }

func ymdFromDays(z int64) string {
	y, m, d := civilFromDays(z)
	return fmt.Sprintf("%04d-%02d-%02d", y, m, d)
}

func toAnyArr(v any) []any {
	arr, _ := v.([]any)
	return arr
}

// tmdbGetRaw b.tmdbGetPWQ 直通（path 已含 /3 前缀与全部 query；镜像失败自动降级直连）。
func (b *Bridge) tmdbGetRaw(path string) (int, map[string]any, error) {
	return b.tmdbGetPWQ(path)
}

// syncMapTTL 极简 TTL map（tmdbMemCache / traktMemCache / bgmMemCache 共用）。
type syncMapTTL struct {
	mu sync.Mutex
	m  map[string]cacheEntryV2
}

type cacheEntryV2 struct {
	v  any
	at time.Time
}

func (c *syncMapTTL) get(key string, ttl time.Duration) any {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.m == nil {
		return nil
	}
	e, ok := c.m[key]
	if !ok || time.Since(e.at) > ttl {
		return nil
	}
	return e.v
}

func (c *syncMapTTL) put(key string, v any) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.m == nil {
		c.m = map[string]cacheEntryV2{}
	}
	c.m[key] = cacheEntryV2{v: v, at: time.Now()}
}

// del 删除单个键（用户手动纠正 Bangumi 匹配后要作废自动匹配缓存，见 bgm_manual.go）。
func (c *syncMapTTL) del(key string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.m != nil {
		delete(c.m, key)
	}
}
