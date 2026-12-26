// desktop_trakt_tracking.go —— [lc-2548] trakt_tracking_overview 网页版（桌面 trakt_sync.rs:214 照抄）。
//
// 追剧页主数据源：upNext（继续看）/ playback（接着看）/ calendar（14 天日历）/ watchlist（待看清单）。
// 未连接 Trakt 时回退本地订阅 + TMDB 排期（桌面同口径）；已连接 8 路并行 + progress 并发 4 核查。
package bridge

import (
	"encoding/json"
	"fmt"
	"net/http"
	"sort"
	"strings"
	"sync"
	"time"
)

// ───────────────────────── 排期摘要（桌面 fetch_schedule_summary 等价） ─────────────────────────

// schedSummary GET /3/{mt}/{id} 抽 title/poster/releaseDate/status/inProduction/numberOfSeasons/nextEp/lastEp（12 小时缓存）。
func (b *Bridge) schedSummary(mt string, tid int64) map[string]any {
	if tid <= 0 {
		return nil
	}
	if mt != "movie" {
		mt = "tv"
	}
	key := fmt.Sprintf("json:tmdb:sched:v2:%s:%d", mt, tid)
	if c := traktMemCache.get(key, 12*time.Hour); c != nil {
		if m, ok := c.(map[string]any); ok {
			return m
		}
	}
	_, raw, err := b.tmdbGetPWQ(fmt.Sprintf("/3/%s/%d?language=zh-CN", mt, tid))
	if err != nil {
		return nil
	}
	isMovie := mt == "movie"
	var title, original, releaseDate string
	if isMovie {
		title = strOr(raw["title"], strOf(raw["original_title"]))
		original = strOf(raw["original_title"])
		releaseDate = strOf(raw["release_date"])
	} else {
		title = strOr(raw["name"], strOf(raw["original_name"]))
		original = strOf(raw["original_name"])
		releaseDate = strOf(raw["first_air_date"])
	}
	out := map[string]any{
		"tmdbId":          tid,
		"mediaType":       mt,
		"title":           title,
		"originalTitle":   original,
		"poster":          strOf(raw["poster_path"]),
		"backdropPath":    strOf(raw["backdrop_path"]),
		"releaseDate":     releaseDate,
		"status":          strings.TrimSpace(strOf(raw["status"])),
		"inProduction":    boolOf(raw["in_production"]),
		"numberOfSeasons": int64Of(raw["number_of_seasons"]),
		"nextEp":          parseEpAir(raw["next_episode_to_air"]),
		"lastEp":          parseEpAir(raw["last_episode_to_air"]),
	}
	traktMemCache.put(key, out)
	return out
}

// isTrackableOngoing 判断条目是否属于「真正在更 / 待播 / 待上映」，严格剔除已完结剧集与已上映旧电影。
func isTrackableOngoing(mediaType string, sc map[string]any, today string) bool {
	if sc == nil {
		return false
	}
	status := strings.ToLower(strings.TrimSpace(strOf(sc["status"])))
	inProd := boolOf(sc["inProduction"])
	rd := strings.TrimSpace(strOf(sc["releaseDate"]))
	if len(rd) > 10 {
		rd = rd[:10]
	}

	if mediaType == "movie" {
		if rd != "" && rd >= today {
			return true
		}
		switch status {
		case "planned", "in production", "post production", "rumored":
			return true
		}
		return false
	}

	// TV 剧集：
	// 1. 有未播出的下一集排期（nextEp.airDate >= today）→ 明确在追
	nextAir := ""
	if ne, ok := sc["nextEp"].(map[string]any); ok {
		nextAir = strings.TrimSpace(strOf(ne["airDate"]))
		if len(nextAir) > 10 {
			nextAir = nextAir[:10]
		}
	}
	if nextAir != "" && nextAir >= today {
		return true
	}

	// 2. 明确已完结 / 已取消（且无未来下集排期）→ 坚决剔除，不显示在「追踪中」
	switch status {
	case "ended", "canceled", "cancelled":
		return false
	}

	// 3. 正在连载 / 制作中 / 计划开播 / 试播
	if inProd {
		return true
	}
	switch status {
	case "returning series", "in production", "planned", "pilot":
		return true
	}

	// 4. 缺失 status 字段时按近期活跃兜底：未来首播或近 90 天内有新集播出才保留
	if rd != "" && rd >= today {
		return true
	}
	lastAir := ""
	if le, ok := sc["lastEp"].(map[string]any); ok {
		lastAir = strings.TrimSpace(strOf(le["airDate"]))
		if len(lastAir) > 10 {
			lastAir = lastAir[:10]
		}
	}
	if lastAir != "" {
		if cutoff := addDaysYMD(today, -90); cutoff != "" && lastAir >= cutoff {
			return true
		}
	}
	return false
}

// sortOngoingWatchlist 排序「追踪中」清单：有未来下集排期按距今最近升序优先，其次按最近更新降序。
func sortOngoingWatchlist(watchlist []map[string]any, today string) {
	sort.SliceStable(watchlist, func(i, j int) bool {
		ni := strOf(watchlist[i]["nextAirDate"])
		nj := strOf(watchlist[j]["nextAirDate"])
		iFuture := ni != "" && ni >= today
		jFuture := nj != "" && nj >= today
		if iFuture != jFuture {
			return iFuture
		}
		if iFuture && jFuture && ni != nj {
			return ni < nj
		}
		li := strOf(watchlist[i]["lastAirDate"])
		lj := strOf(watchlist[j]["lastAirDate"])
		if li != lj {
			return li > lj
		}
		return strOf(watchlist[i]["listedAt"]) > strOf(watchlist[j]["listedAt"])
	})
}

// parseEpAir TMDB episode 对象 → {airDate, season, episode, episodeTitle}（airDate<10 字符丢弃）。
func parseEpAir(v any) any {
	obj, ok := v.(map[string]any)
	if !ok {
		return nil
	}
	airDate := strings.TrimSpace(strOf(obj["air_date"]))
	if len(airDate) < 10 {
		return nil
	}
	return map[string]any{
		"airDate":      airDate[:10],
		"season":       int(int64Of(obj["season_number"])),
		"episode":      int(int64Of(obj["episode_number"])),
		"episodeTitle": strOf(obj["name"]),
	}
}

// schedBatch 并发 6 批量排期摘要。
func (b *Bridge) schedBatch(pairs [][2]any) map[string]map[string]any {
	sem := make(chan struct{}, 6)
	out := map[string]map[string]any{}
	var mu sync.Mutex
	var wg sync.WaitGroup
	for _, p := range pairs {
		mt, _ := p[0].(string)
		tid := int64Of(p[1])
		if tid <= 0 {
			continue
		}
		wg.Add(1)
		go func(mt string, tid int64) {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			if m := b.schedSummary(mt, tid); m != nil {
				mu.Lock()
				out[fmt.Sprintf("%s:%d", mt, tid)] = m
				mu.Unlock()
			}
		}(mt, tid)
	}
	wg.Wait()
	return out
}

func metaStr(meta map[string]any, key, def string) string {
	if meta != nil {
		if v := strOf(meta[key]); v != "" {
			return v
		}
	}
	return def
}

// collectHiddenTraktIDs hidden 响应里每项 /show/ids/trakt 求并集。
func collectHiddenTraktIDs(arr []any) []int64 {
	out := []int64{}
	for _, e := range arr {
		m, ok := e.(map[string]any)
		if !ok {
			continue
		}
		show, _ := m["show"].(map[string]any)
		if show == nil {
			continue
		}
		ids, _ := show["ids"].(map[string]any)
		if tid := int64Of(ids["trakt"]); tid > 0 {
			out = append(out, tid)
		}
	}
	return out
}

func containsI64(arr []int64, v int64) bool {
	for _, x := range arr {
		if x == v {
			return true
		}
	}
	return false
}

// traktCmdTrackingOverview 追剧页主数据源（合并 Trakt + 本地订阅 + 飞牛媒体库在更剧集，并严格剔除已完结项）。
func (b *Bridge) traktCmdTrackingOverview(a map[string]any, fnPost fnOSPostFunc, r *http.Request) (any, error) {
	force := boolOf(a["force"])
	slug := b.traktUserSlugFor(r)
	scope := b.watchScopeFromRequest(r)
	cacheKey := "json:trakt:tracking:v3:" + scope + ":" + slug
	if !force {
		if c := traktMemCache.get(cacheKey, 4*time.Hour); c != nil {
			return c, nil
		}
	}
	today := todayYmd()
	localSubs := b.traktSubsGetFor(r)
	libTVIDs := b.collectOngoingLibraryTVIDs(scope, force, fnPost)

	// 未连接 Trakt：本地订阅 ∪ 飞牛媒体库自动识别的在更剧集（仅保留真正在更/待播，不混入已完结老剧）
	if !b.traktConnectedFor(r) {
		reqs := [][2]any{}
		seenReq := map[string]bool{}
		pushReq := func(mt string, tid int64) {
			if tid <= 0 {
				return
			}
			k := mt + ":" + fmt.Sprint(tid)
			if !seenReq[k] {
				seenReq[k] = true
				reqs = append(reqs, [2]any{mt, tid})
			}
		}
		for _, s := range localSubs {
			pushReq(strOr(s["media_type"], "tv"), int64Of(s["tmdb_id"]))
		}
		for _, tid := range libTVIDs {
			pushReq("tv", tid)
		}
		sched := b.schedBatch(reqs)
		watchlist := []map[string]any{}
		added := map[string]bool{}
		appendRow := func(mt string, tid int64, fromLibrary bool) {
			k := mt + ":" + fmt.Sprint(tid)
			if tid <= 0 || added[k] {
				return
			}
			sc := sched[k]
			if !isTrackableOngoing(mt, sc, today) {
				return
			}
			added[k] = true
			rd := strOf(sc["releaseDate"])
			year := ""
			if len(rd) >= 4 {
				year = rd[:4]
			}
			nextAir, lastAir := "", ""
			if ne, ok := sc["nextEp"].(map[string]any); ok {
				nextAir = strOf(ne["airDate"])
			}
			if le, ok := sc["lastEp"].(map[string]any); ok {
				lastAir = strOf(le["airDate"])
			}
			watchlist = append(watchlist, map[string]any{
				"traktId":      0,
				"tmdbId":       tid,
				"mediaType":    mt,
				"title":        strOf(sc["title"]),
				"poster":       strOf(sc["poster"]),
				"backdropPath": strOf(sc["backdropPath"]),
				"year":         year,
				"listedAt":     "",
				"nextAirDate":  nextAir,
				"lastAirDate":  lastAir,
				"releaseDate":  rd,
				"status":       strOf(sc["status"]),
				"inProduction": boolOf(sc["inProduction"]),
				"fromLibrary":  fromLibrary,
			})
		}
		for _, s := range localSubs {
			appendRow(strOr(s["media_type"], "tv"), int64Of(s["tmdb_id"]), false)
		}
		for _, tid := range libTVIDs {
			appendRow("tv", tid, true)
		}
		sortOngoingWatchlist(watchlist, today)
		out := map[string]any{
			"upNext": []any{}, "playback": []any{}, "calendar": []any{},
			"watchlist": watchlist, "fetchedAt": time.Now().UnixMilli(),
		}
		if len(watchlist) > 0 || len(libTVIDs) > 0 {
			traktMemCache.put(cacheKey, out)
		}
		return out, nil
	}

	// 8 路并行（携带下标按固定槽位写回，杜绝并发完成乱序导致张冠李戴）
	type resT struct {
		idx int
		st  int
		raw []byte
		err error
	}
	ch := make(chan resT, 8)
	paths := []string{
		"/sync/playback/episodes?limit=30",
		"/sync/playback/movies?limit=20",
		"/sync/watched/shows?extended=noseasons",
		"/users/hidden/progress_watched?type=show&limit=100",
		"/users/hidden/dropped?type=show&limit=100",
		"/calendars/my/shows/" + ymdFromDays(nowDays()-2) + "/14",
		"/sync/watchlist/movies/added/asc?limit=40",
		"/sync/watchlist/shows/added/asc?limit=40",
	}
	for idx, p := range paths {
		go func(idx int, p string) {
			st, raw, err := b.traktReqRawFor(r, http.MethodGet, p, "")
			ch <- resT{idx: idx, st: st, raw: raw, err: err}
		}(idx, p)
	}
	rs := make([]resT, len(paths))
	for range paths {
		res := <-ch
		if res.idx >= 0 && res.idx < len(rs) {
			rs[res.idx] = res
		}
	}
	for _, i := range []int{0, 2, 5} {
		if rs[i].err != nil {
			return nil, rs[i].err
		}
		if rs[i].st >= 400 {
			return nil, fmt.Errorf("Trakt 请求失败（HTTP %d）", rs[i].st)
		}
	}
	okArr := func(r resT) []any {
		if r.err != nil || r.st >= 400 {
			return []any{}
		}
		var arr []any
		if json.Unmarshal(r.raw, &arr) != nil {
			return []any{}
		}
		return arr
	}
	pbEps, pbMvs, watchedShows := okArr(rs[0]), okArr(rs[1]), okArr(rs[2])
	hiddenShows := append(collectHiddenTraktIDs(okArr(rs[3])), collectHiddenTraktIDs(okArr(rs[4]))...)
	calArr := okArr(rs[5])
	wlM, wlS := okArr(rs[6]), okArr(rs[7])

	// 候选剧：最近在看未隐藏、按 last_watched_at 降序截 16
	type candT struct {
		show          map[string]any
		traktID       int64
		lastWatchedAt string
		plays         int64
	}
	var candidates []candT
	for _, e := range watchedShows {
		m, ok := e.(map[string]any)
		if !ok {
			continue
		}
		show, _ := m["show"].(map[string]any)
		if show == nil {
			continue
		}
		ids, _ := show["ids"].(map[string]any)
		tid := int64Of(ids["trakt"])
		if tid <= 0 || containsI64(hiddenShows, tid) {
			continue
		}
		candidates = append(candidates, candT{show, tid, strOf(m["last_watched_at"]), int64Of(m["plays"])})
	}
	sort.Slice(candidates, func(i, j int) bool { return candidates[i].lastWatchedAt > candidates[j].lastWatchedAt })
	if len(candidates) > 16 {
		candidates = candidates[:16]
	}

	// 并发 4 progress/watched
	progMap := map[int64]map[string]any{}
	{
		sem := make(chan struct{}, 4)
		var mu sync.Mutex
		var wg sync.WaitGroup
		for _, c := range candidates {
			wg.Add(1)
			go func(tid int64) {
				defer wg.Done()
				sem <- struct{}{}
				defer func() { <-sem }()
				st, raw, err := b.traktReqRawFor(r, http.MethodGet, fmt.Sprintf("/shows/%d/progress/watched?hidden=false&specials=false", tid), "")
				if err == nil && st < 400 {
					var v map[string]any
					if json.Unmarshal(raw, &v) == nil {
						mu.Lock()
						progMap[tid] = v
						mu.Unlock()
					}
				}
			}(c.traktID)
		}
		wg.Wait()
	}

	// TMDB 元数据需求（≤56）
	needPairs := [][2]any{}
	seen := map[string]bool{}
	pushNeed := func(mt string, obj map[string]any) {
		ids, _ := obj["ids"].(map[string]any)
		tid := int64Of(ids["tmdb"])
		if tid <= 0 {
			return
		}
		k := mt + ":" + fmt.Sprint(tid)
		if !seen[k] {
			seen[k] = true
			needPairs = append(needPairs, [2]any{mt, tid})
		}
	}
	for _, c := range candidates {
		pushNeed("tv", c.show)
	}
	for _, x := range pbEps {
		if m, ok := x.(map[string]any); ok {
			if s, ok := m["show"].(map[string]any); ok {
				pushNeed("tv", s)
			}
		}
	}
	for _, x := range pbMvs {
		if m, ok := x.(map[string]any); ok {
			if mv, ok := m["movie"].(map[string]any); ok {
				pushNeed("movie", mv)
			}
		}
	}
	for _, x := range calArr {
		if m, ok := x.(map[string]any); ok {
			if s, ok := m["show"].(map[string]any); ok {
				pushNeed("tv", s)
			}
		}
	}
	for _, x := range wlM {
		if m, ok := x.(map[string]any); ok {
			if mv, ok := m["movie"].(map[string]any); ok {
				pushNeed("movie", mv)
			}
		}
	}
	for _, x := range wlS {
		if m, ok := x.(map[string]any); ok {
			if s, ok := m["show"].(map[string]any); ok {
				pushNeed("tv", s)
			}
		}
	}
	if len(needPairs) > 56 {
		needPairs = needPairs[:56]
	}
	metaMap := b.miniBatch(needPairs)

	// upNext（含已完成集索引，供 playback 剔脏）
	completedEps := map[string]string{}
	upNext := []map[string]any{}
	for _, c := range candidates {
		ids, _ := c.show["ids"].(map[string]any)
		tmdbID := int64Of(ids["tmdb"])
		meta := metaMap[fmt.Sprintf("tv:%d", tmdbID)]
		rawTitle := strOf(c.show["title"])
		if prog := progMap[c.traktID]; prog != nil {
			if seasons, ok := prog["seasons"].([]any); ok {
				for _, sea := range seasons {
					sm, ok := sea.(map[string]any)
					if !ok {
						continue
					}
					sNum := int64Of(sm["number"])
					eps, _ := sm["episodes"].([]any)
					for _, ep := range eps {
						em, ok := ep.(map[string]any)
						if !ok {
							continue
						}
						if boolOf(em["completed"]) {
							eNum := int64Of(em["number"])
							completedEps[fmt.Sprintf("%d:%d:%d", c.traktID, sNum, eNum)] = strOf(em["last_watched_at"])
						}
					}
				}
			}
			aired := int64Of(prog["aired"])
			completed := int64Of(prog["completed"])
			if ne, ok := prog["next_episode"].(map[string]any); ok && ne != nil {
				upNext = append(upNext, map[string]any{
					"traktId": c.traktID, "tmdbId": tmdbID, "mediaType": "tv",
					"title": metaStr(meta, "title", rawTitle), "poster": metaStr(meta, "poster", ""),
					"backdropPath": metaStr(meta, "backdropPath", ""), "year": metaStr(meta, "year", ""),
					"season": int(int64Of(ne["season"])), "episode": int(int64Of(ne["number"])),
					"episodeTitle": strOf(ne["title"]), "completed": completed, "aired": aired,
					"lastWatchedAt": c.lastWatchedAt,
				})
			}
		} else {
			upNext = append(upNext, map[string]any{
				"traktId": c.traktID, "tmdbId": tmdbID, "mediaType": "tv",
				"title": metaStr(meta, "title", rawTitle), "poster": metaStr(meta, "poster", ""),
				"backdropPath": metaStr(meta, "backdropPath", ""), "year": metaStr(meta, "year", ""),
				"season": 0, "episode": 0, "episodeTitle": "",
				"completed": c.plays, "aired": 0, "lastWatchedAt": c.lastWatchedAt,
			})
		}
	}

	// playback（剔 hidden + 脏暂停）
	playback := []map[string]any{}
	for _, x := range pbEps {
		m, ok := x.(map[string]any)
		if !ok {
			continue
		}
		show, _ := m["show"].(map[string]any)
		ep, _ := m["episode"].(map[string]any)
		if show == nil || ep == nil {
			continue
		}
		ids, _ := show["ids"].(map[string]any)
		traktID := int64Of(ids["trakt"])
		if containsI64(hiddenShows, traktID) {
			continue
		}
		sNum, eNum := int64Of(ep["season"]), int64Of(ep["number"])
		pausedAt := strOf(m["paused_at"])
		if lw, ok := completedEps[fmt.Sprintf("%d:%d:%d", traktID, sNum, eNum)]; ok && lw != "" && lw >= pausedAt {
			continue
		}
		tmdbID := int64Of(ids["tmdb"])
		meta := metaMap[fmt.Sprintf("tv:%d", tmdbID)]
		playback = append(playback, map[string]any{
			"id": int64Of(m["id"]), "traktId": traktID, "tmdbId": tmdbID, "mediaType": "tv",
			"title": metaStr(meta, "title", strOf(show["title"])), "poster": metaStr(meta, "poster", ""),
			"backdropPath": metaStr(meta, "backdropPath", ""),
			"progress":     jsNum(m["progress"]), "pausedAt": pausedAt,
			"season": int(sNum), "episode": int(eNum), "episodeTitle": strOf(ep["title"]),
		})
	}
	for _, x := range pbMvs {
		m, ok := x.(map[string]any)
		if !ok {
			continue
		}
		mv, _ := m["movie"].(map[string]any)
		if mv == nil {
			continue
		}
		ids, _ := mv["ids"].(map[string]any)
		tmdbID := int64Of(ids["tmdb"])
		meta := metaMap[fmt.Sprintf("movie:%d", tmdbID)]
		playback = append(playback, map[string]any{
			"id": int64Of(m["id"]), "traktId": int64Of(ids["trakt"]), "tmdbId": tmdbID, "mediaType": "movie",
			"title": metaStr(meta, "title", strOf(mv["title"])), "poster": metaStr(meta, "poster", ""),
			"backdropPath": metaStr(meta, "backdropPath", ""),
			"progress":     jsNum(m["progress"]), "pausedAt": strOf(m["paused_at"]),
			"season": 0, "episode": 0, "episodeTitle": "",
		})
	}
	sort.Slice(playback, func(i, j int) bool {
		return strOf(playback[i]["pausedAt"]) > strOf(playback[j]["pausedAt"])
	})

	// calendar（14 天）
	calendar := []map[string]any{}
	for _, x := range calArr {
		if m, ok := x.(map[string]any); ok {
			if s, ok := m["show"].(map[string]any); ok {
				ids, _ := s["ids"].(map[string]any)
				tid := int64Of(ids["tmdb"])
				if tid > 0 {
					calendar = append(calendar, calendarEntry(m, metaMap, "tv", tid))
				}
			}
		}
	}

	// watchlist：Trakt Watchlist ∪ 本地订阅 ∪ 飞牛媒体库在更剧集，全部核验 TMDB 完结状态，剔除已完结剧与已上映旧电影
	wlReqs := [][2]any{}
	wlSeen := map[string]bool{}
	addWlPair := func(mt string, tid int64) {
		if tid > 0 {
			k := mt + ":" + fmt.Sprint(tid)
			if !wlSeen[k] {
				wlSeen[k] = true
				wlReqs = append(wlReqs, [2]any{mt, tid})
			}
		}
	}
	for _, x := range wlS {
		if m, ok := x.(map[string]any); ok {
			if s, ok := m["show"].(map[string]any); ok {
				ids, _ := s["ids"].(map[string]any)
				addWlPair("tv", int64Of(ids["tmdb"]))
			}
		}
	}
	for _, sub := range localSubs {
		addWlPair(strOr(sub["media_type"], "tv"), int64Of(sub["tmdb_id"]))
	}
	for _, tid := range libTVIDs {
		addWlPair("tv", tid)
	}
	for _, x := range wlM {
		if m, ok := x.(map[string]any); ok {
			if mv, ok := m["movie"].(map[string]any); ok {
				ids, _ := mv["ids"].(map[string]any)
				addWlPair("movie", int64Of(ids["tmdb"]))
			}
		}
	}
	if len(wlReqs) > 120 {
		wlReqs = wlReqs[:120]
	}
	sched := b.schedBatch(wlReqs)

	watchlist := []map[string]any{}
	addedKeys := map[string]bool{}
	addWlRow := func(mt string, tid, traktID int64, title, poster, backdrop, year, listedAt string, fromLibrary bool) {
		k := fmt.Sprintf("%s:%d", mt, tid)
		if tid <= 0 || addedKeys[k] {
			return
		}
		sc := sched[k]
		if !isTrackableOngoing(mt, sc, today) {
			return
		}
		addedKeys[k] = true
		nextAir, lastAir, rd := "", "", ""
		if sc != nil {
			rd = strOf(sc["releaseDate"])
			if ne, ok := sc["nextEp"].(map[string]any); ok {
				nextAir = strOf(ne["airDate"])
			}
			if le, ok := sc["lastEp"].(map[string]any); ok {
				lastAir = strOf(le["airDate"])
			}
			if year == "" && len(rd) >= 4 {
				year = rd[:4]
			}
		}
		meta := metaMap[k]
		resolvedTitle := metaStr(meta, "title", strOr(sc["title"], title))
		resolvedPoster := metaStr(meta, "poster", strOr(sc["poster"], poster))
		resolvedBackdrop := metaStr(meta, "backdropPath", strOr(sc["backdropPath"], backdrop))
		watchlist = append(watchlist, map[string]any{
			"traktId":      traktID,
			"tmdbId":       tid,
			"mediaType":    mt,
			"title":        resolvedTitle,
			"poster":       resolvedPoster,
			"backdropPath": resolvedBackdrop,
			"year":         metaStr(meta, "year", year),
			"listedAt":     listedAt,
			"nextAirDate":  nextAir,
			"lastAirDate":  lastAir,
			"releaseDate":  rd,
			"status":       strOf(sc["status"]),
			"inProduction": boolOf(sc["inProduction"]),
			"fromLibrary":  fromLibrary,
		})
	}
	for _, x := range wlS {
		if m, ok := x.(map[string]any); ok {
			if s, ok := m["show"].(map[string]any); ok {
				ids, _ := s["ids"].(map[string]any)
				tid := int64Of(ids["tmdb"])
				if tid <= 0 {
					continue
				}
				y := ""
				if yv, ok := s["year"].(float64); ok {
					y = fmt.Sprintf("%d", int(yv))
				}
				addWlRow("tv", tid, int64Of(ids["trakt"]), strOf(s["title"]), "", "", y, strOf(m["listed_at"]), false)
			}
		}
	}
	for _, x := range wlM {
		if m, ok := x.(map[string]any); ok {
			if mv, ok := m["movie"].(map[string]any); ok {
				ids, _ := mv["ids"].(map[string]any)
				tid := int64Of(ids["tmdb"])
				if tid <= 0 {
					continue
				}
				y := ""
				if yv, ok := mv["year"].(float64); ok {
					y = fmt.Sprintf("%d", int(yv))
				}
				addWlRow("movie", tid, int64Of(ids["trakt"]), strOf(mv["title"]), "", "", y, strOf(m["listed_at"]), false)
			}
		}
	}
	for _, sub := range localSubs {
		tid := int64Of(sub["tmdb_id"])
		mt := strOr(sub["media_type"], "tv")
		if sc := sched[fmt.Sprintf("%s:%d", mt, tid)]; sc != nil {
			addWlRow(mt, tid, 0, strOf(sc["title"]), strOf(sc["poster"]), strOf(sc["backdropPath"]), "", "", false)
		}
	}
	for _, tid := range libTVIDs {
		if sc := sched[fmt.Sprintf("tv:%d", tid)]; sc != nil {
			addWlRow("tv", tid, 0, strOf(sc["title"]), strOf(sc["poster"]), strOf(sc["backdropPath"]), "", "", true)
		}
	}
	sortOngoingWatchlist(watchlist, today)

	out := map[string]any{
		"upNext": upNext, "playback": playback, "calendar": calendar,
		"watchlist": watchlist, "fetchedAt": time.Now().UnixMilli(),
	}
	traktMemCache.put(cacheKey, out)
	return out, nil
}
