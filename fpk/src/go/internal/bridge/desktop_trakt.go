// desktop_trakt.go —— [lc-2540] 桌面 trakt 命令族网页版（trakt.rs / trakt_sync.rs 照抄）。
//
// 凭据复用 bridge.go 现有分键 config（trakt_access_token/refresh_token/expires_at/client_id/
// client_secret + 新增 trakt_username/trakt_user_slug），刷新复用 traktRefreshToken()。
// 请求链与桌面一致：api.trakt.tv 直连（与 bridge.go 现有 traktReq 同口径）。响应形状与桌面
// 逐字段对齐（前端组件零改动）。
package bridge

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"sync"
	"time"
)

const (
	traktDiscoverTTL = 3 * 24 * time.Hour
	traktStatsTTL    = 3 * 24 * time.Hour
	traktCalTTL      = 3 * 24 * time.Hour
)

var traktMemCache = &syncMapTTL{}

func (b *Bridge) traktTokenFor(r *http.Request) string     { return b.getUserSetting(r, "trakt_access_token") }
func (b *Bridge) traktRefreshFor(r *http.Request) string   { return b.getUserSetting(r, "trakt_refresh_token") }
func (b *Bridge) traktExpiresAtFor(r *http.Request) string { return b.getUserSetting(r, "trakt_expires_at") }

func (b *Bridge) traktRefreshTokenFor(r *http.Request) bool {
	rt := b.traktRefreshFor(r)
	if rt == "" {
		return false
	}
	payload := map[string]any{
		"refresh_token": rt,
		"client_id":     b.traktClientID(),
		"grant_type":    "refresh_token",
	}
	if sec := b.traktSecret(); sec != "" {
		payload["client_secret"] = sec
	}
	req, err := http.NewRequest(http.MethodPost, traktAuth+"/oauth/token", strings.NewReader(mustJSONCommunity(payload)))
	if err != nil {
		return false
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := b.client.Do(req)
	if err != nil {
		return false
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return false
	}
	var tok struct {
		AccessToken  string `json:"access_token"`
		RefreshToken string `json:"refresh_token"`
		ExpiresIn    int64  `json:"expires_in"`
	}
	if json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&tok) != nil || tok.AccessToken == "" {
		return false
	}
	_ = b.setUserSetting(r, "trakt_access_token", tok.AccessToken)
	if tok.RefreshToken != "" {
		_ = b.setUserSetting(r, "trakt_refresh_token", tok.RefreshToken)
	}
	if tok.ExpiresIn > 0 {
		_ = b.setUserSetting(r, "trakt_expires_at", fmt.Sprintf("%d", time.Now().Add(time.Duration(tok.ExpiresIn)*time.Second).UnixMilli()))
	}
	return true
}

// traktReqRawFor 直连 Trakt API（按请求用户作用域取 token，401 自动刷新一次重试）。
func (b *Bridge) traktReqRawFor(r *http.Request, method, path, body string) (int, []byte, error) {
	call := func() (int, []byte, error) {
		req, err := http.NewRequest(method, traktAPI+path, strings.NewReader(body))
		if err != nil {
			return 0, nil, err
		}
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set("trakt-api-version", "2")
		req.Header.Set("trakt-api-key", b.traktClientID())
		if tk := b.traktTokenFor(r); tk != "" {
			req.Header.Set("Authorization", "Bearer "+tk)
		}
		resp, err := b.client.Do(req)
		if err != nil {
			return 0, nil, err
		}
		defer resp.Body.Close()
		data, _ := io.ReadAll(io.LimitReader(resp.Body, 16*1024*1024))
		return resp.StatusCode, data, nil
	}
	st, data, err := call()
	if err != nil {
		return 0, nil, err
	}
	if st == http.StatusUnauthorized {
		if b.traktRefreshTokenFor(r) {
			st, data, err = call()
			if err != nil {
				return 0, nil, err
			}
		}
	}
	return st, data, nil
}

func (b *Bridge) traktReqRaw(method, path, body string) (int, []byte, error) {
	return b.traktReqRawFor(nil, method, path, body)
}

func (b *Bridge) traktConnectedFor(r *http.Request) bool {
	return b.traktTokenFor(r) != "" || b.traktRefreshFor(r) != ""
}

func (b *Bridge) traktUserSlugFor(r *http.Request) string {
	if s := b.getUserSetting(r, "trakt_user_slug"); s != "" {
		return s
	}
	return "me"
}

// traktPublicStatusV2For 桌面 public_status 形状（按用户作用域隔离）。
func (b *Bridge) traktPublicStatusV2For(r *http.Request) map[string]any {
	id := b.traktClientID()
	source := "builtin"
	if id != "" && id != traktBuiltinClientID {
		source = "custom"
	}
	return map[string]any{
		"configured":     true,
		"connected":      b.traktConnectedFor(r),
		"username":       b.getUserSetting(r, "trakt_username"),
		"userSlug":       b.getUserSetting(r, "trakt_user_slug"),
		"clientSource":   source,
		"customClientId": getSetting(b.cfg, "trakt_client_id"),
		"expiresAt":      toInt64(b.traktExpiresAtFor(r)),
	}
}

func (b *Bridge) traktCmdStatus(r *http.Request) (any, error) { return b.traktPublicStatusV2For(r), nil }

func (b *Bridge) traktCmdSetCredentials(r *http.Request, a map[string]any) (any, error) {
	clientID := strings.TrimSpace(strOf(a["clientId"]))
	if clientID == "" {
		return nil, errors.New("Client ID 不能为空")
	}
	if clientID != b.traktClientID() {
		for _, k := range []string{"trakt_access_token", "trakt_refresh_token", "trakt_expires_at", "trakt_username", "trakt_user_slug"} {
			_ = b.setUserSetting(r, k, "")
		}
	}
	_ = b.cfg.SetSetting("trakt_client_id", clientID)
	_ = b.cfg.SetSetting("trakt_client_secret", strOf(a["clientSecret"]))
	return b.traktPublicStatusV2For(r), nil
}

func (b *Bridge) traktCmdClearCredentials(r *http.Request) (any, error) {
	for _, k := range []string{"trakt_access_token", "trakt_refresh_token", "trakt_expires_at", "trakt_username", "trakt_user_slug"} {
		_ = b.setUserSetting(r, k, "")
	}
	for _, k := range []string{"trakt_client_id", "trakt_client_secret"} {
		_ = b.cfg.SetSetting(k, "")
	}
	return b.traktPublicStatusV2For(r), nil
}

func (b *Bridge) traktCmdDeviceStart() (any, error) {
	body := mustJSONCommunity(map[string]any{"client_id": b.traktClientID()})
	req, err := http.NewRequest(http.MethodPost, traktAuth+"/oauth/device/code", strings.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := b.client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("Trakt 设备码请求失败: %w", err)
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if resp.StatusCode >= 400 {
		return nil, fmt.Errorf("Trakt 设备码请求失败（HTTP %d）", resp.StatusCode)
	}
	var out map[string]any
	if json.Unmarshal(raw, &out) != nil {
		return nil, errors.New("Trakt 设备码响应异常")
	}
	return out, nil
}

func (b *Bridge) traktCmdDevicePoll(r *http.Request, a map[string]any) (any, error) {
	code := strings.TrimSpace(strOf(a["deviceCode"]))
	payload := map[string]any{"code": code, "client_id": b.traktClientID()}
	if sec := b.traktSecret(); sec != "" {
		payload["client_secret"] = sec
	}
	req, err := http.NewRequest(http.MethodPost, traktAuth+"/oauth/device/token", strings.NewReader(mustJSONCommunity(payload)))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	resp, herr := b.client.Do(req)
	if herr == nil {
		defer resp.Body.Close()
		raw, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
		if resp.StatusCode == 200 {
			var tok struct {
				AccessToken  string `json:"access_token"`
				RefreshToken string `json:"refresh_token"`
				ExpiresIn    int64  `json:"expires_in"`
			}
			if json.Unmarshal(raw, &tok) == nil && tok.AccessToken != "" {
				_ = b.setUserSetting(r, "trakt_access_token", tok.AccessToken)
				if tok.RefreshToken != "" {
					_ = b.setUserSetting(r, "trakt_refresh_token", tok.RefreshToken)
				}
				_ = b.setUserSetting(r, "trakt_expires_at", fmt.Sprintf("%d", time.Now().Add(time.Duration(tok.ExpiresIn)*time.Second).UnixMilli()))
				if _, data, e2 := b.traktReqRawFor(r, http.MethodGet, "/users/settings", ""); e2 == nil {
					var ui struct {
						User struct {
							Name     string `json:"name"`
							Username string `json:"username"`
							IDs      struct {
								Slug string `json:"slug"`
							} `json:"ids"`
						} `json:"user"`
					}
					if json.Unmarshal(data, &ui) == nil {
						un := ui.User.Name
						if un == "" {
							un = ui.User.Username
						}
						_ = b.setUserSetting(r, "trakt_username", un)
						_ = b.setUserSetting(r, "trakt_user_slug", ui.User.IDs.Slug)
					}
				}
				return map[string]any{"status": "ok", "session": b.traktPublicStatusV2For(r)}, nil
			}
		}
		switch resp.StatusCode {
		case 400:
			return map[string]any{"status": "pending"}, nil
		case 429:
			return map[string]any{"status": "slow_down"}, nil
		case 410, 404:
			return map[string]any{"status": "expired"}, nil
		case 418:
			return map[string]any{"status": "denied"}, nil
		}
		return nil, fmt.Errorf("授权轮询异常（HTTP %d）", resp.StatusCode)
	}
	return nil, herr
}

func (b *Bridge) traktCmdDisconnect(r *http.Request) (any, error) {
	if tk := b.traktTokenFor(r); tk != "" {
		payload := map[string]any{"token": tk, "client_id": b.traktClientID()}
		if sec := b.traktSecret(); sec != "" {
			payload["client_secret"] = sec
		}
		req, _ := http.NewRequest(http.MethodPost, traktAuth+"/oauth/revoke", strings.NewReader(mustJSONCommunity(payload)))
		req.Header.Set("Content-Type", "application/json")
		if resp, err := b.client.Do(req); err == nil {
			_ = resp.Body.Close()
		}
	}
	for _, k := range []string{"trakt_access_token", "trakt_refresh_token", "trakt_expires_at", "trakt_username", "trakt_user_slug"} {
		_ = b.setUserSetting(r, k, "")
	}
	return b.traktPublicStatusV2For(r), nil
}

// ───────────────────────── discover ─────────────────────────

func (b *Bridge) traktCmdDiscover(a map[string]any) (any, error) {
	mediaRaw := strOr(a["mediaType"], "tv")
	isMovie := mediaRaw == "movie"
	traktType, tmdbMt := "shows", "tv"
	if isMovie {
		traktType, tmdbMt = "movies", "movie"
	}
	mode := strOr(a["mode"], "trending")
	switch mode {
	case "popular", "anticipated", "trending":
	default:
		mode = "trending"
	}
	page := int64Of(a["page"])
	if page < 1 {
		page = 1
	}
	if page > 10 {
		page = 10
	}
	force := boolOf(a["force"])

	cacheKey := fmt.Sprintf("json:trakt:discover:v1|%s|%s|%d", traktType, mode, page)
	if !force {
		if c := traktMemCache.get(cacheKey, traktDiscoverTTL); c != nil {
			if m, ok := c.(map[string]any); ok {
				m["changed"] = false
				return m, nil
			}
		}
	}
	st, raw, err := b.traktReqRaw(http.MethodGet, fmt.Sprintf("/%s/%s?extended=full&page=%d&limit=20", traktType, mode, page), "")
	if err != nil {
		return nil, err
	}
	if st >= 400 {
		return nil, fmt.Errorf("Trakt 请求失败（HTTP %d）", st)
	}
	var arr []any
	if json.Unmarshal(raw, &arr) != nil {
		arr = []any{}
	}

	type seedT struct {
		tmdbID            int64
		title, year, date string
		rating            float64
		votes             int64
		overview          string
		genres            []string
		watchers          float64
	}
	var seeds []seedT
	for _, e := range arr {
		obj, ok := e.(map[string]any)
		if !ok {
			continue
		}
		if mode != "popular" {
			if inner, ok2 := obj[strings.TrimSuffix(traktType, "s")].(map[string]any); ok2 {
				obj = inner
			}
		}
		ids, _ := obj["ids"].(map[string]any)
		tmdbID := int64Of(ids["tmdb"])
		if tmdbID <= 0 {
			continue
		}
		y := ""
		if yv, ok := obj["year"].(float64); ok {
			y = fmt.Sprintf("%d", int(yv))
		}
		date := strOf(obj["released"])
		if !isMovie {
			date = strOf(obj["first_aired"])
		}
		if len(date) > 10 {
			date = date[:10]
		}
		genres := []string{}
		for _, g := range toAnyArr(obj["genres"]) {
			if gs := strOf(g); gs != "" {
				genres = append(genres, gs)
			}
		}
		watchers := jsNum(obj["watchers"])
		if mode == "anticipated" {
			if lc := jsNum(obj["list_count"]); lc > 0 {
				watchers = lc
			}
		}
		seeds = append(seeds, seedT{
			tmdbID: tmdbID, title: strOf(obj["title"]), year: y, date: date,
			rating: jsNum(obj["rating"]), votes: int64(int(jsNum(obj["votes"]))),
			overview: strOf(obj["overview"]), genres: genres, watchers: watchers,
		})
	}

	sem := make(chan struct{}, 6)
	type enriched struct {
		seed seedT
		mini map[string]any
	}
	results := make([]enriched, len(seeds))
	var wg sync.WaitGroup
	for i, sd := range seeds {
		wg.Add(1)
		go func(i int, sd seedT) {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			results[i] = enriched{seed: sd, mini: b.miniMeta(tmdbMt, sd.tmdbID)}
		}(i, sd)
	}
	wg.Wait()

	items := []map[string]any{}
	today := todayYmd()
	for _, r := range results {
		sd := r.seed
		title, original, date, year, overview := sd.title, sd.title, sd.date, sd.year, sd.overview
		genres := sd.genres
		poster, backdrop := "", ""
		tmdbRating := 0.0
		if r.mini != nil {
			if v := strOf(r.mini["title"]); v != "" {
				title = v
			}
			if v := strOf(r.mini["originalTitle"]); v != "" {
				original = v
			}
			if v := strOf(r.mini["date"]); v != "" {
				date = v
			}
			if v := strOf(r.mini["year"]); v != "" {
				year = v
			}
			if v := strOf(r.mini["overview"]); v != "" {
				overview = v
			}
			if g, ok := r.mini["genres"].([]string); ok && len(g) > 0 {
				genres = g
			}
			poster = strOf(r.mini["poster"])
			backdrop = strOf(r.mini["backdropPath"])
			tmdbRating = jsNum(r.mini["rating"])
		}
		rating := sd.rating
		if rating <= 0 {
			rating = tmdbRating
		}
		state := "unknown"
		if date != "" {
			if date > today {
				state = "upcoming"
			} else {
				state = "airing"
			}
		}
		items = append(items, map[string]any{
			"tmdbId": sd.tmdbID, "title": title, "originalTitle": original, "year": year,
			"date": date, "state": state, "rating": rating, "votes": int(sd.votes),
			"popularity": sd.watchers, "poster": poster, "backdropPath": backdrop,
			"genres": genres, "overview": overview,
		})
	}
	out := map[string]any{
		"mode": mode, "mediaType": tmdbMt, "page": int(page),
		"total": len(items), "items": items, "changed": true,
	}
	if len(items) >= 20 {
		out["totalPages"] = int(page) + 1
	} else {
		out["totalPages"] = int(page)
	}
	traktMemCache.put(cacheKey, out)
	return out, nil
}

// ───────────────────────── 追剧主体 ─────────────────────────

// traktSubsGetFor 本地订阅表（单人模式读 trakt_calendar_subs，多人模式按用户隔离）。
func (b *Bridge) traktSubsGetFor(r *http.Request) []map[string]any {
	raw := b.getUserSetting(r, "trakt_calendar_subs")
	if raw == "" {
		return []map[string]any{}
	}
	var arr []map[string]any
	if json.Unmarshal([]byte(raw), &arr) != nil {
		return []map[string]any{}
	}
	return arr
}

func (b *Bridge) traktSubsSaveFor(r *http.Request, arr []map[string]any) {
	raw, _ := json.Marshal(arr)
	_ = b.setUserSetting(r, "trakt_calendar_subs", string(raw))
}

func (b *Bridge) miniBatch(pairs [][2]any) map[string]map[string]any {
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
			if m := b.miniMeta(mt, tid); m != nil {
				mu.Lock()
				out[fmt.Sprintf("%s:%d", mt, tid)] = m
				mu.Unlock()
			}
		}(mt, tid)
	}
	wg.Wait()
	return out
}

func calendarEntry(obj map[string]any, meta map[string]map[string]any, mt string, tid int64) map[string]any {
	var show, ep map[string]any
	show, _ = obj[mt].(map[string]any)
	ep, _ = obj["episode"].(map[string]any)
	if show == nil {
		show = obj
	}
	ids, _ := show["ids"].(map[string]any)
	title := strOf(show["title"])
	orig := title
	poster, backdrop := "", ""
	firstAired := strOf(show["first_aired"])
	season, episode, epTitle := 0, 0, ""
	if ep != nil {
		season = int(int64Of(ep["season"]))
		episode = int(int64Of(ep["number"]))
		epTitle = strOf(ep["title"])
		firstAired = strOf(ep["first_aired"])
	}
	if len(firstAired) > 10 {
		firstAired = firstAired[:10]
	}
	if m := meta[fmt.Sprintf("%s:%d", mt, tid)]; m != nil {
		if v := strOf(m["title"]); v != "" {
			title = v
		}
		if v := strOf(m["originalTitle"]); v != "" {
			orig = v
		}
		poster = strOf(m["poster"])
		backdrop = strOf(m["backdropPath"])
	}
	return map[string]any{
		"traktId": int64Of(ids["trakt"]), "tmdbId": tid, "mediaType": mt,
		"title": title, "originalTitle": orig, "rawTitle": show["title"],
		"poster": poster, "backdropPath": backdrop, "firstAired": firstAired,
		"season": season, "episode": episode, "episodeTitle": epTitle,
	}
}

func (b *Bridge) traktCmdCalendarWeek(a map[string]any, fnPost fnOSPostFunc, r *http.Request) (any, error) {
	start := strOf(a["startDate"])
	if len(start) != 10 {
		return nil, errors.New("startDate 需 YYYY-MM-DD")
	}
	days := int64Of(a["days"])
	if days <= 0 {
		days = 7
	}
	if days > 31 {
		days = 31
	}
	endDate := addDaysYMD(start, int(days)-1)
	if endDate == "" {
		return nil, errors.New("startDate 格式无效")
	}
	force := boolOf(a["force"])
	slug := b.traktUserSlugFor(r)
	scope := b.watchScopeFromRequest(r)
	cacheKey := fmt.Sprintf("json:trakt:cal:v5:%s:%s:%s:%d", scope, slug, start, days)
	if !force {
		if c := traktMemCache.get(cacheKey, 4*time.Hour); c != nil {
			return c, nil
		}
	}

	items := []map[string]any{}
	covered := map[int64]bool{}
	var wlExtraTVIDs []int64
	seenWlExtra := map[int64]bool{}

	if b.traktConnectedFor(r) {
		st, calRaw, calErr := b.traktReqRawFor(r, http.MethodGet, "/calendars/my/shows/"+start+"/"+fmt.Sprint(days), "")
		if calErr != nil {
			return nil, calErr
		}
		if st >= 400 {
			return nil, fmt.Errorf("Trakt 请求失败（HTTP %d）", st)
		}
		_, wlRaw, _ := b.traktReqRawFor(r, http.MethodGet, "/sync/watchlist/shows/added/asc?limit=40", "")
		var calArr []any
		_ = json.Unmarshal(calRaw, &calArr)
		var wlArr []any
		_ = json.Unmarshal(wlRaw, &wlArr)

		var pairs [][2]any
		for _, e := range calArr {
			if m, ok := e.(map[string]any); ok {
				if sm, ok := m["show"].(map[string]any); ok {
					if ids, ok := sm["ids"].(map[string]any); ok {
						if tid := int64Of(ids["tmdb"]); tid > 0 && !covered[tid] {
							covered[tid] = true
							pairs = append(pairs, [2]any{"tv", tid})
						}
					}
				}
			}
		}
		meta := b.miniBatch(pairs)
		for _, e := range calArr {
			if m, ok := e.(map[string]any); ok {
				if sm, ok := m["show"].(map[string]any); ok {
					if ids, ok := sm["ids"].(map[string]any); ok {
						if tid := int64Of(ids["tmdb"]); tid > 0 {
							items = append(items, calendarEntry(m, meta, "tv", tid))
						}
					}
				}
			}
		}
		// Trakt Watchlist 里未出现在 /calendars/my/shows 的剧集，同样用 TMDB 真实排期检查本周是否有更新
		for _, e := range wlArr {
			if m, ok := e.(map[string]any); ok {
				if sm, ok := m["show"].(map[string]any); ok {
					if ids, ok := sm["ids"].(map[string]any); ok {
						if tid := int64Of(ids["tmdb"]); tid > 0 && !covered[tid] && !seenWlExtra[tid] {
							seenWlExtra[tid] = true
							wlExtraTVIDs = append(wlExtraTVIDs, tid)
						}
					}
				}
			}
		}
	}

	// 本地追剧订阅：走真实 TMDB 本周分集排期（不再错填首播日期）
	var subTVIDs []int64
	var subMovieIDs []int64
	for _, sub := range b.traktSubsGetFor(r) {
		tid := int64Of(sub["tmdb_id"])
		mt := strOr(sub["media_type"], "tv")
		if tid <= 0 || covered[tid] {
			continue
		}
		if mt == "movie" {
			subMovieIDs = append(subMovieIDs, tid)
		} else if !seenWlExtra[tid] {
			seenWlExtra[tid] = true
			subTVIDs = append(subTVIDs, tid)
		}
	}
	subAndWlIDs := append(wlExtraTVIDs, subTVIDs...)
	for _, it := range b.buildScheduleCalendarEntries(subAndWlIDs, start, endDate, false) {
		if tid := int64Of(it["tmdbId"]); tid > 0 {
			covered[tid] = true
		}
		items = append(items, it)
	}
	if len(subMovieIDs) > 0 {
		var mPairs [][2]any
		for _, tid := range subMovieIDs {
			mPairs = append(mPairs, [2]any{"movie", tid})
		}
		mSched := b.schedBatch(mPairs)
		for _, tid := range subMovieIDs {
			if sc := mSched[fmt.Sprintf("movie:%d", tid)]; sc != nil {
				rd := strings.TrimSpace(strOf(sc["releaseDate"]))
				if len(rd) >= 10 && rd[:10] >= start && rd[:10] <= endDate {
					covered[tid] = true
					items = append(items, map[string]any{
						"traktId": 0, "tmdbId": tid, "mediaType": "movie",
						"title": strOf(sc["title"]), "originalTitle": strOf(sc["originalTitle"]),
						"rawTitle": strOf(sc["originalTitle"]), "poster": strOf(sc["poster"]),
						"backdropPath": strOf(sc["backdropPath"]), "firstAired": rd[:10],
						"season": 0, "episode": 0, "episodeTitle": "电影上映", "fromLibrary": false,
					})
				}
			}
		}
	}

	// 飞牛媒体库在更剧集自动上追剧日历（不绑定 Trakt/Bangumi 亦默认生效）
	for _, it := range b.libraryCalendarEntries(scope, start, endDate, force, fnPost) {
		if tid := int64Of(it["tmdbId"]); tid > 0 && covered[tid] {
			continue
		}
		items = append(items, it)
	}

	out := map[string]any{"startDate": start, "days": int(days), "items": items}
	if len(items) > 0 {
		traktMemCache.put(cacheKey, out)
	}
	return out, nil
}

func (b *Bridge) traktCmdToggleWatch(r *http.Request, a map[string]any) (any, error) {
	mt := "tv"
	if strOf(a["mediaType"]) == "movie" {
		mt = "movie"
	}
	tid := int64Of(a["tmdbId"])
	follow := boolOf(a["follow"])
	key := mt + "s"
	body := mustJSONCommunity(map[string]any{key: []any{map[string]any{"ids": map[string]any{"tmdb": tid}}}})

	subs := b.traktSubsGetFor(r)
	kept := []map[string]any{}
	for _, sub := range subs {
		if !(int64Of(sub["tmdb_id"]) == tid && strOr(sub["media_type"], "tv") == mt) {
			kept = append(kept, sub)
		}
	}
	if follow {
		kept = append([]map[string]any{{"tmdb_id": tid, "media_type": mt, "added_at": time.Now().UnixMilli()}}, kept...)
	}
	b.traktSubsSaveFor(r, kept)

	synced := false
	releaseDate := ""
	if b.traktConnectedFor(r) {
		op := "/sync/watchlist"
		if !follow {
			op = "/sync/watchlist/remove"
		}
		if st, _, err := b.traktReqRawFor(r, http.MethodPost, op, body); err == nil && st < 400 {
			synced = true
		}
		if m := b.miniMeta(mt, tid); m != nil {
			releaseDate = strOr(m["date"], "")
		}
	}
	return map[string]any{
		"ok": true, "following": follow, "traktSynced": synced,
		"nextAirDate": "", "lastAirDate": "", "releaseDate": releaseDate,
	}, nil
}

func (b *Bridge) traktCmdDismissContinue(r *http.Request, a map[string]any) (any, error) {
	for _, id := range toAnyArr(a["playbackIds"]) {
		if pid := int64Of(id); pid > 0 {
			_, _, _ = b.traktReqRawFor(r, http.MethodDelete, fmt.Sprintf("/sync/playback/%d", pid), "")
		}
	}
	if tid := int64Of(a["showTmdbId"]); tid > 0 {
		body := mustJSONCommunity(map[string]any{"shows": []any{map[string]any{"ids": map[string]any{"tmdb": tid}}}})
		st, _, err := b.traktReqRawFor(r, http.MethodPost, "/users/hidden/progress_watched", body)
		if err != nil || st >= 400 {
			return nil, errors.New("Trakt 隐藏请求失败")
		}
	}
	return map[string]any{"ok": true}, nil
}

func (b *Bridge) traktCmdWatchHistory(r *http.Request, a map[string]any) (any, error) {
	slug := b.traktUserSlugFor(r)
	scope := b.watchScopeFromRequest(r)
	cacheKey := "json:trakt:history:v1:" + scope + ":" + slug
	if !boolOf(a["force"]) {
		if c := traktMemCache.get(cacheKey, traktStatsTTL); c != nil {
			return c, nil
		}
	}
	st, raw, err := b.traktReqRawFor(r, http.MethodGet, "/users/me/history?extended=full&limit=100", "")
	if err != nil {
		return nil, err
	}
	if st >= 400 {
		return nil, fmt.Errorf("Trakt 请求失败（HTTP %d）", st)
	}
	var arr []any
	if json.Unmarshal(raw, &arr) != nil {
		arr = []any{}
	}
	minutes := map[string]int64{}
	plays := map[string]int64{}
	activeDays := map[string]bool{}
	movies, episodes := 0, 0
	for _, e := range arr {
		m, ok := e.(map[string]any)
		if !ok {
			continue
		}
		mt := strOf(m["type"])
		watchedAt := strOf(m["watched_at"])
		if len(watchedAt) >= 10 {
			activeDays[watchedAt[:10]] = true
		}
		var rt float64
		var tid int64
		var title string
		if mt == "episode" {
			ep, _ := m["episode"].(map[string]any)
			show, _ := m["show"].(map[string]any)
			rt = jsNum(ep["runtime"])
			if rt <= 0 && show != nil {
				rt = jsNum(show["runtime"])
			}
			var ids map[string]any
			if show != nil {
				ids, _ = show["ids"].(map[string]any)
			}
			tid = int64Of(ids["trakt"])
			title = strOr(show["title"], "未知剧集")
			episodes++
		} else if mt == "movie" {
			mv, _ := m["movie"].(map[string]any)
			rt = jsNum(mv["runtime"])
			var ids map[string]any
			if mv != nil {
				ids, _ = mv["ids"].(map[string]any)
			}
			tid = int64Of(ids["trakt"])
			title = strOr(mv["title"], "未知电影")
			movies++
		}
		if tid > 0 {
			key := fmt.Sprintf("%s:%d:%s", mt, tid, title)
			minutes[key] += int64(rt)
			plays[key]++
		}
	}
	type topT struct {
		Title   string `json:"title"`
		Minutes int64  `json:"minutes"`
		Plays   int64  `json:"plays"`
		Type    string `json:"type"`
	}
	var tops []topT
	for k, ms := range minutes {
		parts := strings.SplitN(k, ":", 3)
		if len(parts) == 3 {
			tops = append(tops, topT{Title: parts[2], Minutes: ms, Plays: plays[k], Type: k})
		}
	}
	for i := 1; i < len(tops); i++ {
		for j := i; j > 0 && tops[j-1].Minutes < tops[j].Minutes; j-- {
			tops[j-1], tops[j] = tops[j], tops[j-1]
		}
	}
	if len(tops) > 10 {
		tops = tops[:10]
	}
	total := int64(0)
	for _, ms := range minutes {
		total += ms
	}
	out := map[string]any{
		"entries": len(arr), "totalMinutes": total, "movies": movies, "episodes": episodes,
		"activeDays": len(activeDays), "topTitles": tops,
	}
	traktMemCache.put(cacheKey, out)
	return out, nil
}

func maxI64(a, b int64) int64 {
	if a > b {
		return a
	}
	return b
}

func (b *Bridge) traktCmdUserStats(r *http.Request, a map[string]any) (any, error) {
	slug := b.traktUserSlugFor(r)
	scope := b.watchScopeFromRequest(r)
	cacheKey := "json:trakt:stats:v3:" + scope + ":" + slug
	if !boolOf(a["force"]) {
		if c := traktMemCache.get(cacheKey, traktStatsTTL); c != nil {
			return c, nil
		}
	}
	parse := func(raw []byte) map[string]any {
		var v struct {
			Movies struct {
				Watched int64 `json:"watched"`
				Plays   int64 `json:"plays"`
				Minutes int64 `json:"minutes"`
				Ratings struct {
					Total        int64            `json:"total"`
					Distribution map[string]int64 `json:"distribution"`
				} `json:"ratings"`
			} `json:"movies"`
			Shows struct {
				Watched int64 `json:"watched"`
				Plays   int64 `json:"plays"`
				Minutes int64 `json:"minutes"`
				Ratings struct {
					Total        int64            `json:"total"`
					Distribution map[string]int64 `json:"distribution"`
				} `json:"ratings"`
			} `json:"shows"`
			Episodes struct {
				Watched int64 `json:"watched"`
				Plays   int64 `json:"plays"`
				Minutes int64 `json:"minutes"`
			} `json:"episodes"`
		}
		if json.Unmarshal(raw, &v) != nil {
			return nil
		}
		dist := map[string]int64{}
		for _, sec := range []map[string]int64{v.Movies.Ratings.Distribution, v.Shows.Ratings.Distribution} {
			for k, n := range sec {
				dist[k] += n
			}
		}
		ratingDist := [5]int64{}
		for k, n := range dist {
			var score int64
			fmt.Sscanf(k, "%d", &score)
			star := (score + 1) / 2
			if star < 1 {
				star = 1
			}
			if star > 5 {
				star = 5
			}
			ratingDist[star-1] += n
		}
		return map[string]any{
			"watchedMovies": v.Movies.Watched, "watchedShows": v.Shows.Watched,
			"watchedEpisodes": v.Episodes.Watched,
			"totalPlays":      v.Movies.Plays + v.Episodes.Plays,
			"totalMinutes":    v.Movies.Minutes + v.Episodes.Minutes,
			"ratingsCount":    v.Movies.Ratings.Total,
			"commentsCount":   int64(0),
			"ratingDist":      ratingDist,
		}
	}
	allZero := func(m map[string]any) bool {
		return int64Of(m["watchedMovies"]) == 0 && int64Of(m["watchedShows"]) == 0 && int64Of(m["watchedEpisodes"]) == 0 && int64Of(m["totalPlays"]) == 0
	}
	var parsed map[string]any
	st, raw, err := b.traktReqRawFor(r, http.MethodGet, "/users/"+slug+"/stats", "")
	if err == nil && st < 400 {
		parsed = parse(raw)
	} else if slug != "me" {
		st2, raw2, err2 := b.traktReqRawFor(r, http.MethodGet, "/users/me/stats", "")
		if err2 == nil && st2 < 400 {
			parsed = parse(raw2)
		}
	}
	if parsed != nil && !allZero(parsed) {
		traktMemCache.put(cacheKey, parsed)
		return parsed, nil
	}
	var wm, ws int64
	var epPlays, totalPlays, ratingsCount int64
	var mu sync.Mutex
	var wg3 sync.WaitGroup
	go3 := func(path string, fn func([]byte)) {
		wg3.Add(1)
		go func() {
			defer wg3.Done()
			_, raw, e := b.traktReqRawFor(r, http.MethodGet, path, "")
			mu.Lock()
			defer mu.Unlock()
			if e != nil {
				return
			}
			fn(raw)
		}()
	}
	go3("/sync/watched/movies", func(raw []byte) {
		var arr []any
		if json.Unmarshal(raw, &arr) == nil {
			wm = int64(len(arr))
			for _, it := range arr {
				if m, ok := it.(map[string]any); ok {
					p := int64Of(m["plays"])
					if p == 0 {
						p = 1
					}
					totalPlays += p
				}
			}
		}
	})
	go3("/sync/watched/shows?extended=noseasons", func(raw []byte) {
		var arr []any
		if json.Unmarshal(raw, &arr) == nil {
			ws = int64(len(arr))
			for _, it := range arr {
				if m, ok := it.(map[string]any); ok {
					epPlays += int64Of(m["plays"])
					p := int64Of(m["plays"])
					if p == 0 {
						p = 1
					}
					totalPlays += p
				}
			}
		}
	})
	go3("/sync/ratings", func(raw []byte) {
		var arr []any
		if json.Unmarshal(raw, &arr) == nil {
			ratingsCount = int64(len(arr))
		}
	})
	wg3.Wait()
	rt := map[string]any{
		"watchedMovies": wm, "watchedShows": ws, "watchedEpisodes": epPlays,
		"totalPlays": totalPlays, "ratingsCount": ratingsCount,
	}
	if parsed != nil {
		for _, k := range []string{"watchedMovies", "watchedShows", "watchedEpisodes", "totalPlays", "ratingsCount"} {
			if int64Of(rt[k]) > int64Of(parsed[k]) {
				parsed[k] = rt[k]
			}
		}
		parsed["watchedEpisodes"] = maxI64(int64Of(parsed["watchedEpisodes"]), epPlays)
		traktMemCache.put(cacheKey, parsed)
		return parsed, nil
	}
	traktMemCache.put(cacheKey, rt)
	return rt, nil
}

func (b *Bridge) traktCmdScrobble(r *http.Request, a map[string]any) (any, error) {
	action := strOf(a["action"])
	if action != "start" && action != "pause" && action != "stop" {
		return nil, errors.New("action 需 start|pause|stop")
	}
	mt := strOr(a["mediaType"], "tv")
	tid := int64Of(a["tmdbId"])
	pct := jsNum(a["progress"])
	if pct < 0 {
		pct = 0
	}
	if pct > 100 {
		pct = 100
	}
	var body map[string]any
	if mt == "movie" {
		body = map[string]any{"progress": pct, "movie": map[string]any{"ids": map[string]any{"tmdb": tid}}}
	} else {
		season := int64Of(a["season"])
		if season <= 0 {
			season = 1
		}
		episode := int64Of(a["episode"])
		if episode <= 0 {
			episode = 1
		}
		body = map[string]any{
			"progress": pct,
			"show":     map[string]any{"ids": map[string]any{"tmdb": tid}},
			"episode":  map[string]any{"season": season, "number": episode},
		}
	}
	st, raw, err := b.traktReqRawFor(r, http.MethodPost, "/scrobble/"+action, mustJSONCommunity(body))
	if err != nil {
		return nil, err
	}
	if st >= 400 {
		return nil, fmt.Errorf("Trakt 请求失败（HTTP %d）", st)
	}
	var out map[string]any
	_ = json.Unmarshal(raw, &out)
	return out, nil
}

// traktCmdSyncHistory 飞牛库扫描 + 分批上传（桌面 trakt_sync.rs:1264；进度事件网页端省略，
// 完成后一次性返回）。fnGet = 浏览器会话的 fnOS POST 调用。
func (b *Bridge) traktCmdSyncHistory(r *http.Request, fnGet fnOSPostFunc) (any, error) {
	var movies, shows []map[string]any
	seenM, seenS := map[int64]bool{}, map[int64]bool{}
	skipped := 0
	for page := 1; page <= 20; page++ {
		body := map[string]any{
			"tags":                  map[string]any{"type": []string{"Movie", "TV"}},
			"sort_type":             "DESC",
			"sort_column":           "create_time",
			"exclude_grouped_video": 1,
			"page":                  page,
			"page_size":             200,
		}
		res, err := fnGet("/v/api/v1/item/list", body)
		if err != nil {
			return nil, fmt.Errorf("飞牛库扫描失败: %w", err)
		}
		var list []any
		if data, ok := res["data"].(map[string]any); ok {
			list, _ = data["list"].([]any)
		} else if data, ok := res["data"].([]any); ok {
			list = data
		} else {
			list, _ = res["list"].([]any)
		}
		if len(list) == 0 {
			break
		}
		for _, it := range list {
			m, ok := it.(map[string]any)
			if !ok {
				continue
			}
			tid := parseTrimID(strOf(m["trim_id"]))
			mt := strings.ToLower(strOf(m["type"]))
			if tid <= 0 {
				skipped++
				continue
			}
			if mt == "movie" && !seenM[tid] {
				seenM[tid] = true
				movies = append(movies, map[string]any{"ids": map[string]any{"tmdb": tid}})
			} else if mt == "tv" && !seenS[tid] {
				seenS[tid] = true
				shows = append(shows, map[string]any{"ids": map[string]any{"tmdb": tid}})
			}
		}
	}
	addedM, addedE, notFound := int64(0), int64(0), int64(0)
	sendBatch := func(kind string, items []map[string]any) error {
		for start := 0; start < len(items); start += 25 {
			end := start + 25
			if end > len(items) {
				end = len(items)
			}
			batch := items[start:end]
			payload := map[string]any{}
			if kind == "movie" {
				payload["movies"] = batch
			} else {
				payload["shows"] = batch
			}
			st, raw, err := b.traktReqRawFor(r, http.MethodPost, "/sync/history", mustJSONCommunity(payload))
			if err != nil {
				return err
			}
			if st >= 400 {
				return fmt.Errorf("Trakt 上传失败（HTTP %d）", st)
			}
			var resp struct {
				Added struct {
					Movies   int64 `json:"movies"`
					Episodes int64 `json:"episodes"`
				} `json:"added"`
				NotFound struct {
					Movies   []any `json:"movies"`
					Shows    []any `json:"shows"`
					Seasons  []any `json:"seasons"`
					Episodes []any `json:"episodes"`
				} `json:"not_found"`
			}
			if json.Unmarshal(raw, &resp) == nil {
				addedM += resp.Added.Movies
				addedE += resp.Added.Episodes
				notFound += int64(len(resp.NotFound.Movies) + len(resp.NotFound.Shows) + len(resp.NotFound.Seasons) + len(resp.NotFound.Episodes))
			}
		}
		return nil
	}
	if err := sendBatch("movie", movies); err != nil {
		return nil, err
	}
	if err := sendBatch("show", shows); err != nil {
		return nil, err
	}
	return map[string]any{
		"addedMovies": addedM, "addedEpisodes": addedE, "notFound": notFound,
		"skipped": skipped, "submittedMovies": len(movies), "submittedShows": len(shows),
	}, nil
}

// parseTrimID trim_id（"tv-123456" / "movie-789" 等）→ tmdb id。
func parseTrimID(s string) int64 {
	i := strings.LastIndex(s, "-")
	if i < 0 || i+1 >= len(s) {
		return 0
	}
	n := int64(0)
	for _, ch := range s[i+1:] {
		if ch < '0' || ch > '9' {
			return 0
		}
		n = n*10 + int64(ch-'0')
	}
	return n
}
