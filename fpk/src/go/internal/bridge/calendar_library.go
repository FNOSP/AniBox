// calendar_library.go —— 追剧日历「飞牛媒体库在更剧集」自动识别与排期补齐。
//
// 核心目标：用户无需绑定 Trakt 或 Bangumi，也能自动扫描飞牛媒体库中正在连载/更新的剧集，
// 解析出 TMDB ID（支持 tmdb_id / trim_id[tm/tv/纯数字/tt] / 标题+年份精准反查），
// 再结合 TMDB 排期与当季全集播出日期，直接排入上方追剧周日历，并将本周休刊但在更的剧纳入下方追踪清单。
package bridge

import (
	"fmt"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode"
)

const (
	libOngoingCachePrefix = "json:lib:ongoing_tv:v2:"
	libOngoingTTL         = 4 * time.Hour
	seasonAirTTL          = 24 * time.Hour
	libOngoingPageSize    = 60
	libOngoingUpdatePages = 3 // 按 update_time 倒序：每周有新集入库的在更剧天然排在最前
	libOngoingCreatePages = 2 // 按 create_time 倒序：补齐刚入库的新剧
	libOngoingRecentCap   = 48
	libOngoingLimit       = 60
	libOngoingImdbBudget  = 80
	libOngoingTitleBudget = 30
	calendarSchedConcurrency = 6
)

// libTVPage 按指定字段倒序拉一页飞牛 type=TV 列表。
// 必须走入站 fnPost（浏览器 Cookie + 当前用户 token 双带），否则上游会拒签返回空。
func (b *Bridge) libTVPage(sortColumn string, page int, fnPost fnOSPostFunc) []any {
	if fnPost == nil {
		return nil
	}
	body := map[string]any{
		"tags":                  map[string]any{"type": []string{"TV"}},
		"sort_type":             "DESC",
		"sort_column":           sortColumn,
		"exclude_grouped_video": 1,
		"page":                  page,
		"page_size":             libOngoingPageSize,
	}
	v, err := fnPost("/v/api/v1/item/list", body)
	if err != nil {
		return nil
	}
	inner, _ := v["data"].(map[string]any)
	if inner == nil {
		arr, _ := v["list"].([]any)
		return arr
	}
	arr, _ := inner["list"].([]any)
	return arr
}

// isRecentLibraryTVItem 判断一条飞牛无 status 字段的 TV 条目是否属于「近期活跃/可能仍在更」。
// 条件满足其一即可：近 60 天内有文件/条目更新（新集入库），或首播年份在去年及以后。
func isRecentLibraryTVItem(it map[string]any, now time.Time) bool {
	// 1. 检查 update_time / create_time 是否在近 60 天内（新集入库会刷新 update_time）
	cutoffMs := now.AddDate(0, 0, -60).UnixMilli()
	for _, k := range []string{"update_time", "updateTime", "updated_at", "updatedAt", "create_time", "createTime"} {
		ms := parseFnosTimestampMs(it[k])
		if ms >= cutoffMs {
			return true
		}
	}
	// 2. 检查首播日期 / 年份是否在近两年内（例如今年或去年开播的番剧/剧集）
	minYear := now.Year() - 1
	for _, k := range []string{"air_date", "airDate", "release_date", "releaseDate", "first_air_date", "year"} {
		s := strings.TrimSpace(strOf(it[k]))
		if len(s) >= 4 {
			if y, err := strconv.Atoi(s[:4]); err == nil && y >= minYear && y <= now.Year()+2 {
				return true
			}
		}
	}
	return false
}

func parseFnosTimestampMs(v any) int64 {
	if v == nil {
		return 0
	}
	n := int64Of(v)
	if n <= 0 {
		s := strings.TrimSpace(strOf(v))
		if len(s) >= 10 {
			if t, err := time.Parse("2006-01-02", s[:10]); err == nil {
				return t.UnixMilli()
			}
		}
		return 0
	}
	// 秒级时间戳转毫秒
	if n > 1_000_000_000 && n < 10_000_000_000 {
		return n * 1000
	}
	return n
}

// collectOngoingLibraryTVIDs 扫描当前用户飞牛媒体库中正在连载/近期活跃的剧集 TMDB ID。
// 双维度扫描（update_time DESC 优先抓每周新集入库剧 + create_time DESC 补新入库剧），按用户 scope 缓存 4 小时。
func (b *Bridge) collectOngoingLibraryTVIDs(scope string, force bool, fnPost fnOSPostFunc) []int64 {
	if fnPost == nil {
		return nil
	}
	if scope == "" {
		scope = "default"
	}
	cacheKey := libOngoingCachePrefix + scope
	if !force {
		if c := traktMemCache.get(cacheKey, libOngoingTTL); c != nil {
			if arr, ok := c.([]int64); ok && len(arr) > 0 {
				return arr
			}
		}
	}

	// 双维度拉取并按 guid/title 去重，保持 update_time 最近更新排在最前
	var rawItems []map[string]any
	seenRaw := map[string]bool{}
	collectPages := func(sortCol string, maxPages int) {
		for page := 1; page <= maxPages; page++ {
			list := b.libTVPage(sortCol, page, fnPost)
			if len(list) == 0 {
				break
			}
			for _, raw := range list {
				it, ok := raw.(map[string]any)
				if !ok {
					continue
				}
				rk := strings.TrimSpace(strOf(it["guid"]))
				if rk == "" {
					rk = strings.TrimSpace(strOf(it["trim_id"])) + "|" + strings.TrimSpace(strOf(it["title"]))
				}
				if rk != "" {
					if seenRaw[rk] {
						continue
					}
					seenRaw[rk] = true
				}
				rawItems = append(rawItems, it)
			}
			if len(list) < libOngoingPageSize {
				break
			}
		}
	}
	collectPages("update_time", libOngoingUpdatePages)
	collectPages("create_time", libOngoingCreatePages)

	if len(rawItems) == 0 {
		return nil
	}

	now := time.Now()
	var ongoing, recentUnknown, fallbackUnknown []int64
	seenTid := map[int64]bool{}
	imdbLookups := 0
	titleLookups := 0

	for _, it := range rawItems {
		status := strings.ToLower(strings.TrimSpace(strOf(it["status"])))
		switch status {
		case "ended", "canceled", "cancelled", "released", "已完结", "完结":
			continue
		}

		// 先按状态分类确定是否值得消耗外部反查配额
		isExplicitOngoing := false
		switch status {
		case "returning series", "in production", "planned", "pilot", "airing", "连载中", "更新中":
			isExplicitOngoing = true
		}
		isRecent := isExplicitOngoing || isRecentLibraryTVItem(it, now)

		// 远古无状态且最近无更新的旧剧跳过，既不浪费 TMDB 配额也不挤占名额
		if !isRecent && len(fallbackUnknown) >= 12 {
			continue
		}

		// 若本条需要反查且已超预算则跳过
		directTid := extractDirectTmdbID(it)
		var tid int64
		if directTid > 0 {
			tid = directTid
		} else if hasImdbHint(it) {
			if imdbLookups < libOngoingImdbBudget {
				tid = b.resolveLibraryItemTmdbID(it, &imdbLookups, &titleLookups, isRecent)
			}
		} else if isRecent && titleLookups < libOngoingTitleBudget {
			tid = b.resolveLibraryItemTmdbID(it, &imdbLookups, &titleLookups, true)
		}

		if tid <= 0 || seenTid[tid] {
			continue
		}
		seenTid[tid] = true

		switch {
		case isExplicitOngoing:
			ongoing = append(ongoing, tid)
		case isRecent:
			if len(recentUnknown) < libOngoingRecentCap {
				recentUnknown = append(recentUnknown, tid)
			}
		default:
			if len(fallbackUnknown) < 12 {
				fallbackUnknown = append(fallbackUnknown, tid)
			}
		}

		if len(ongoing)+len(recentUnknown) >= libOngoingLimit {
			break
		}
	}

	out := append(ongoing, recentUnknown...)
	if len(out) < libOngoingLimit {
		out = append(out, fallbackUnknown...)
	}
	if len(out) > libOngoingLimit {
		out = out[:libOngoingLimit]
	}
	if len(out) > 0 {
		traktMemCache.put(cacheKey, out)
	}
	return out
}

// extractDirectTmdbID 从条目直接解析无网络开销的 TMDB ID：
// 支持显式 tmdb_id/tmdbId、trim_id 的 tmN / tmN-bgM / tv-N / 纯数字。
func extractDirectTmdbID(it map[string]any) int64 {
	for _, k := range []string{"tmdb_id", "tmdbId"} {
		if n := int64Of(it[k]); n > 0 {
			return n
		}
	}
	trim := strings.TrimSpace(strOr(it["trim_id"], strOf(it["trimId"])))
	if trim == "" {
		return 0
	}
	if tmdbS, _ := parseTrimIDsStrict(trim); tmdbS != "" {
		if n, err := strconv.ParseInt(tmdbS, 10, 64); err == nil && n > 0 {
			return n
		}
	}
	// 兼容 tv-12345 / tmdb-12345 形态（排除 bg-12345）
	lower := strings.ToLower(trim)
	if strings.HasPrefix(lower, "tv-") || strings.HasPrefix(lower, "tmdb-") {
		if n := parseTrimID(trim); n > 0 {
			return n
		}
	}
	return 0
}

func hasImdbHint(it map[string]any) bool {
	trim := strings.ToLower(strings.TrimSpace(strOr(it["trim_id"], strOf(it["trimId"]))))
	if strings.HasPrefix(trim, "tt") {
		return true
	}
	return strings.HasPrefix(strings.ToLower(strings.TrimSpace(strOf(it["imdb_id"]))), "tt")
}

// resolveLibraryItemTmdbID 多路解析飞牛 TV 条目的 TMDB ID（带 7 天正/负缓存）：
// ① 直接 ID（tmdb_id / tmN / tv-N / 纯数字）
// ② IMDb ttN → TMDB /3/find/{imdb}?external_source=imdb_id
// ③ 标题 + 首播年份精准匹配 TMDB /3/search/tv（兜底 bgN 刮削、无 trim_id 或非标准 tt 前缀）
func (b *Bridge) resolveLibraryItemTmdbID(it map[string]any, imdbLookups, titleLookups *int, allowTitleSearch bool) int64 {
	if tid := extractDirectTmdbID(it); tid > 0 {
		return tid
	}

	// ② IMDb 反查
	imdb := ""
	trim := strings.TrimSpace(strOr(it["trim_id"], strOf(it["trimId"])))
	if strings.HasPrefix(strings.ToLower(trim), "tt") {
		imdb = trim
	} else if v := strings.TrimSpace(strOf(it["imdb_id"])); strings.HasPrefix(strings.ToLower(v), "tt") {
		imdb = v
	}
	if imdb != "" {
		cacheKey := "json:tmdb:imdb2tv:" + strings.ToLower(imdb)
		if c := tmdbMemCache.get(cacheKey, 7*24*time.Hour); c != nil {
			if n, ok := c.(int64); ok && n > 0 {
				return n
			}
		} else {
			if imdbLookups != nil {
				*imdbLookups++
			}
			var tid int64
			st, raw, err := b.tmdbGetPWQ("/3/find/" + url.PathEscape(imdb) + "?language=" + tmdbLang + "&external_source=imdb_id")
			if err == nil && st >= 200 && st < 300 {
				if arr, ok := raw["tv_results"].([]any); ok && len(arr) > 0 {
					if m, ok := arr[0].(map[string]any); ok {
						tid = int64Of(m["id"])
					}
				}
			}
			tmdbMemCache.put(cacheKey, tid)
			if tid > 0 {
				return tid
			}
		}
	}

	// ③ 标题 + 年份精准搜索兜底（处理 Bangumi 刮削 bgN、未带 trim_id 或飞牛特化 tt 前缀）
	if !allowTitleSearch {
		return 0
	}
	title := strings.TrimSpace(strOr(it["tv_title"], strOr(it["title"], strOf(it["name"]))))
	if title == "" {
		return 0
	}
	year := extractItemYear(it)
	return b.searchTmdbTVByTitle(title, year, titleLookups)
}

func extractItemYear(it map[string]any) string {
	for _, k := range []string{"air_date", "airDate", "release_date", "releaseDate", "first_air_date", "year"} {
		s := strings.TrimSpace(strOf(it[k]))
		if len(s) >= 4 {
			if y, err := strconv.Atoi(s[:4]); err == nil && y >= 1950 && y <= 2100 {
				return s[:4]
			}
		}
	}
	return ""
}

func normCalTitle(s string) string {
	var b strings.Builder
	for _, r := range strings.ToLower(strings.TrimSpace(s)) {
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			b.WriteRune(r)
		}
	}
	return b.String()
}

// searchTmdbTVByTitle 通过剧名 + 可选年份精准匹配 TMDB 剧集 ID（7 天正/负缓存，防误匹配）。
func (b *Bridge) searchTmdbTVByTitle(title, year string, budgetCounter *int) int64 {
	wantNorm := normCalTitle(title)
	if len([]rune(wantNorm)) < 2 {
		return 0
	}
	cacheKey := "json:tmdb:title2tv:v1:" + wantNorm + ":" + year
	if c := tmdbMemCache.get(cacheKey, 7*24*time.Hour); c != nil {
		if n, ok := c.(int64); ok {
			return n
		}
	}
	if budgetCounter != nil {
		*budgetCounter++
	}
	q := "/3/search/tv?language=" + tmdbLang + "&query=" + url.QueryEscape(title)
	st, raw, err := b.tmdbGetPWQ(q)
	if err != nil || st < 200 || st >= 300 {
		return 0
	}
	results, _ := raw["results"].([]any)
	var bestID int64
	bestScore := 0
	for _, x := range results {
		m, ok := x.(map[string]any)
		if !ok {
			continue
		}
		id := int64Of(m["id"])
		if id <= 0 {
			continue
		}
		nameNorm := normCalTitle(strOf(m["name"]))
		origNorm := normCalTitle(strOf(m["original_name"]))
		candYear := ""
		if fad := strings.TrimSpace(strOf(m["first_air_date"])); len(fad) >= 4 {
			candYear = fad[:4]
		}
		score := 0
		if nameNorm == wantNorm || origNorm == wantNorm {
			score = 100
		} else if len([]rune(wantNorm)) >= 3 && (strings.Contains(nameNorm, wantNorm) || strings.Contains(wantNorm, nameNorm)) {
			score = 70
		}
		if score == 0 {
			continue
		}
		if year != "" && candYear != "" {
			if year == candYear {
				score += 20
			} else if yi, e1 := strconv.Atoi(year); e1 == nil {
				if ci, e2 := strconv.Atoi(candYear); e2 == nil && absInt(yi-ci) > 2 {
					// 若精确标题匹配（可能是第 2 季入库年份晚于剧集首播年），允许 candYear < year；
					// 若候选剧首播晚于库内年份超过 2 年则降权
					if ci > yi+1 {
						score -= 40
					}
				}
			}
		}
		if score > bestScore {
			bestScore = score
			bestID = id
		}
	}
	if bestScore < 70 {
		bestID = 0
	}
	tmdbMemCache.put(cacheKey, bestID)
	return bestID
}

func absInt(x int) int {
	if x < 0 {
		return -x
	}
	return x
}

// seasonAirDates 拉某剧某季的分集播出日期（24 小时缓存）。
func (b *Bridge) seasonAirDates(tmdbID, season int64) []map[string]any {
	if tmdbID <= 0 || season <= 0 {
		return nil
	}
	key := fmt.Sprintf("json:tmdb:sair:v1:%d:%d", tmdbID, season)
	if c := traktMemCache.get(key, seasonAirTTL); c != nil {
		if arr, ok := c.([]map[string]any); ok {
			return arr
		}
	}
	_, raw, err := b.tmdbGetPWQ(fmt.Sprintf("/3/tv/%d/season/%d?language=zh-CN", tmdbID, season))
	if err != nil {
		return nil
	}
	eps, _ := raw["episodes"].([]any)
	var out []map[string]any
	for _, e := range eps {
		em, ok := e.(map[string]any)
		if !ok {
			continue
		}
		ad := strings.TrimSpace(strOf(em["air_date"]))
		if len(ad) < 10 {
			continue
		}
		out = append(out, map[string]any{
			"airDate":      ad[:10],
			"season":       int64Of(em["season_number"]),
			"episode":      int64Of(em["episode_number"]),
			"episodeTitle": strOf(em["name"]),
		})
	}
	traktMemCache.put(key, out)
	return out
}

// weekScheduleHits 某剧在 [start, end] 窗口内的所有播出集（nextEp/lastEp + 对应整季全集补齐）。
func (b *Bridge) weekScheduleHits(tmdbID int64, start, end string) ([]map[string]any, map[string]any) {
	sum := b.schedSummary("tv", tmdbID)
	if sum == nil {
		return nil, nil
	}
	var hits []map[string]any
	seen := map[string]bool{}
	add := func(ep map[string]any) {
		ad := strings.TrimSpace(strOf(ep["airDate"]))
		if len(ad) < 10 {
			return
		}
		ad = ad[:10]
		if ad < start || ad > end {
			return
		}
		k := fmt.Sprintf("%v:%v:%s", ep["season"], ep["episode"], ad)
		if seen[k] {
			return
		}
		seen[k] = true
		hits = append(hits, ep)
	}
	for _, key := range []string{"nextEp", "lastEp"} {
		if ep, ok := sum[key].(map[string]any); ok {
			add(ep)
		}
	}

	// 若剧集已明确完结且最近/下集均不在目标时间窗附近，不必再拉整季节省配额
	status := strings.ToLower(strings.TrimSpace(strOf(sum["status"])))
	isEnded := status == "ended" || status == "canceled" || status == "cancelled"
	if isEnded && len(hits) == 0 {
		lastDate := ""
		if le, ok := sum["lastEp"].(map[string]any); ok {
			lastDate = strOf(le["airDate"])
		}
		if lastDate != "" && lastDate < addDaysYMD(start, -45) {
			return nil, sum
		}
	}

	// 补齐整季：nextEp/lastEp 只覆盖两集，查历史周或连播周需翻整季
	var seasons []int64
	for _, key := range []string{"nextEp", "lastEp"} {
		if ep, ok := sum[key].(map[string]any); ok {
			if s := int64Of(ep["season"]); s > 0 {
				dup := false
				for _, x := range seasons {
					if x == s {
						dup = true
					}
				}
				if !dup {
					seasons = append(seasons, s)
				}
			}
		}
	}
	if len(seasons) == 0 {
		if n := int64Of(sum["numberOfSeasons"]); n > 0 {
			seasons = append(seasons, n)
		}
	}
	for _, s := range seasons {
		for _, ep := range b.seasonAirDates(tmdbID, s) {
			add(ep)
		}
	}
	return hits, sum
}

// buildScheduleCalendarEntries 并发把一批 TMDB TV ID 在 [start, end] 窗口内的播出集转成日历条目。
// 供飞牛媒体库在更剧集、本地追剧订阅与 Trakt Watchlist 共用。
func (b *Bridge) buildScheduleCalendarEntries(ids []int64, start, end string, fromLibrary bool) []map[string]any {
	if len(ids) == 0 {
		return nil
	}
	var (
		mu  sync.Mutex
		out []map[string]any
		wg  sync.WaitGroup
	)
	sem := make(chan struct{}, calendarSchedConcurrency)
	for _, tid := range ids {
		if tid <= 0 {
			continue
		}
		wg.Add(1)
		sem <- struct{}{}
		go func(tid int64) {
			defer wg.Done()
			defer func() { <-sem }()
			hits, sum := b.weekScheduleHits(tid, start, end)
			if len(hits) == 0 || sum == nil {
				return
			}
			title := strOf(sum["title"])
			orig := strOr(sum["originalTitle"], title)
			poster := strOf(sum["poster"])
			backdrop := strOf(sum["backdropPath"])
			mu.Lock()
			defer mu.Unlock()
			for _, ep := range hits {
				out = append(out, map[string]any{
					"traktId":       0,
					"tmdbId":        tid,
					"mediaType":     "tv",
					"title":         title,
					"originalTitle": orig,
					"rawTitle":      orig,
					"poster":        poster,
					"backdropPath":  backdrop,
					"firstAired":    strOf(ep["airDate"]),
					"season":        int64Of(ep["season"]),
					"episode":       int64Of(ep["episode"]),
					"episodeTitle":  strOf(ep["episodeTitle"]),
					"fromLibrary":   fromLibrary,
				})
			}
		}(tid)
	}
	wg.Wait()
	return out
}

// libraryCalendarEntries 把当前用户飞牛媒体库中本周有更新的在更剧集转为日历条目。
func (b *Bridge) libraryCalendarEntries(scope, start, end string, force bool, fnPost fnOSPostFunc) []map[string]any {
	ids := b.collectOngoingLibraryTVIDs(scope, force, fnPost)
	if len(ids) == 0 {
		return nil
	}
	return b.buildScheduleCalendarEntries(ids, start, end, true)
}

// addDaysYMD 在 YYYY-MM-DD 上加 offset 天（跨月/跨年由 time 包处理）。
func addDaysYMD(ymd string, offset int) string {
	if len(ymd) < 10 {
		return ""
	}
	t, err := time.Parse("2006-01-02", ymd[:10])
	if err != nil {
		return ""
	}
	return t.AddDate(0, 0, offset).Format("2006-01-02")
}
