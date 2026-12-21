// desktop_bgm.go —— [lc-2540] 桌面 bgm 命令族网页版（bgm.rs / bgm_account.rs 照抄）。
//
// 链路复用 bgm_mirror.go：镜像优先（准入签名 + Bearer 透传）→ 官方直连回退
// （/v0/* → api.bgm.tv、/p1/* → next.bgm.tv）。缓存/归一/匹配打分与桌面 bgm.rs 逐条对齐。
package bridge

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"
)

const daySecs = int64(86400)

var bgmMemCache = &syncMapTTL{}

// bgmCall 一次 Bangumi 调用：镜像优先（bgmMirrorReq）→ 直连回退。
// 空成功响应 body 可能是空串（写操作 202/204）→ 返回 nil。
func (b *Bridge) bgmCall(method, path, token, bodyText string) ([]byte, error) {
	if resp, err := b.bgmMirrorReq(method, path, token, bodyText); err == nil {
		if resp.Status >= 200 && resp.Status < 300 {
			return resp.Body, nil
		}
		return nil, fmt.Errorf("镜像请求失败（HTTP %d）", resp.Status)
	}
	// 直连回退：/p1/* → next.bgm.tv；其余 → api.bgm.tv
	base := "https://api.bgm.tv"
	if strings.HasPrefix(path, "/p1/") {
		base = "https://next.bgm.tv"
	}
	req, e2 := http.NewRequest(method, base+path, strings.NewReader(bodyText))
	if e2 != nil {
		return nil, e2
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("User-Agent", "AniBox/0.1 (https://github.com/YDMY007/Fntv-Plus)")
	if bodyText != "" {
		req.Header.Set("Content-Type", "application/json")
	}
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	client := &http.Client{Timeout: 10 * time.Second}
	resp, e3 := client.Do(req)
	if e3 != nil {
		return nil, fmt.Errorf("Bangumi 请求失败: %w", e3)
	}
	defer resp.Body.Close()
	raw, _ := ioReadAllLimit(resp.Body, 16<<20)
	if resp.StatusCode >= 400 {
		return nil, fmt.Errorf("HTTP %d", resp.StatusCode)
	}
	return raw, nil
}

func ioReadAllLimit(r interface{ Read([]byte) (int, error) }, n int64) ([]byte, error) {
	buf := make([]byte, 0, 4096)
	chunk := make([]byte, 8192)
	total := int64(0)
	for {
		k, err := r.Read(chunk)
		if k > 0 {
			total += int64(k)
			if total > n {
				return buf, nil
			}
			buf = append(buf, chunk[:k]...)
		}
		if err != nil {
			return buf, nil
		}
	}
}

// bgmCmdCalendar 每日放送（桌面 normalize_calendar 归一 + 封面回退 + 补齐）。
func (b *Bridge) bgmCmdCalendar(a map[string]any) (any, error) {
	force := boolOf(a["force"])
	const calKey = "json:bgm:calendar:v3"
	if !force {
		if c := bgmMemCache.get(calKey, 3*24*time.Hour); c != nil {
			if m, ok := c.(map[string]any); ok {
				m["changed"] = false
				return m, nil
			}
		}
	}
	raw, err := b.bgmCall(http.MethodGet, "/calendar", "", "")
	if err != nil {
		return nil, err
	}
	var groups []any
	if json.Unmarshal(raw, &groups) != nil {
		groups = []any{}
	}
	days := []map[string]any{}
	needBackfill := []map[string]any{}
	for _, g := range groups {
		gm, ok := g.(map[string]any)
		if !ok {
			continue
		}
		wk, _ := gm["weekday"].(map[string]any)
		itemsRaw, _ := gm["items"].([]any)
		items := []map[string]any{}
		for _, it := range itemsRaw {
			im, ok := it.(map[string]any)
			if !ok {
				continue
			}
			id := int64Of(im["id"])
			if id <= 0 {
				continue
			}
			images, _ := im["images"].(map[string]any)
			rating, _ := im["rating"].(map[string]any)
			coll, _ := im["collection"].(map[string]any)
			cover := coverFallback(images, []string{"medium", "common", "large", "grid", "small"})
			coverLarge := coverFallback(images, []string{"large", "common", "medium", "grid", "small"})
			if cover == "" || coverLarge == "" {
				needBackfill = append(needBackfill, im)
			}
			var score any
			if rating != nil {
				score = rating["score"]
			}
			items = append(items, map[string]any{
				"id": id, "type": int64Or(im["type"], 2),
				"name": strOf(im["name"]), "name_cn": strOf(im["name_cn"]),
				"air_date": strOf(im["date"]), "air_weekday": im["air_weekday"],
				"score": score, "votes": int(int64Of(rating["total"])),
				"doing": int(int64Of(coll["doing"])),
				"cover": cover, "coverLarge": coverLarge,
			})
		}
		days = append(days, map[string]any{
			"id": int64Of(wk["id"]), "cn": strOf(wk["cn"]), "en": strOf(wk["en"]),
			"ja": strOf(wk["ja"]), "count": len(items), "items": items,
		})
	}
	// 空 tablos 报错（桌面同口径）
	empty := true
	for _, d := range days {
		if d["count"].(int) > 0 {
			empty = false
			break
		}
	}
	if empty {
		return nil, errors.New("每日放送数据为空")
	}
	// 封面补齐（并发 6，/v0/subjects/{id}）
	if len(needBackfill) > 0 {
		sem := make(chan struct{}, 6)
		var wg sync.WaitGroup
		for _, im := range needBackfill {
			wg.Add(1)
			go func(im map[string]any) {
				defer wg.Done()
				sem <- struct{}{}
				defer func() { <-sem }()
				if raw2, e := b.bgmCall(http.MethodGet, fmt.Sprintf("/v0/subjects/%d", int64Of(im["id"])), "", ""); e == nil {
					if subj := parseJSONMap(raw2); subj != nil {
						imgs, _ := subj["images"].(map[string]any)
						if v := coverFallback(imgs, []string{"medium", "common", "large", "grid", "small"}); v != "" {
							im["_cover"] = v
						}
						if v := coverFallback(imgs, []string{"large", "common", "medium", "grid", "small"}); v != "" {
							im["_coverLarge"] = v
						}
					}
				}
			}(im)
		}
		wg.Wait()
		for _, d := range days {
			for _, it := range d["items"].([]map[string]any) {
				if v := strOf(it["_cover"]); it["cover"] == "" && v != "" {
					it["cover"] = v
				}
				if v := strOf(it["_coverLarge"]); it["coverLarge"] == "" && v != "" {
					it["coverLarge"] = v
				}
				delete(it, "_cover")
				delete(it, "_coverLarge")
			}
		}
	}
	out := map[string]any{"day": strOf(a["day"]), "cachedAt": time.Now().Unix(), "days": days, "changed": true}
	bgmMemCache.put(calKey, out)
	return out, nil
}

// coverFallback 封面回退（keys 顺序取首个非空）。
func coverFallback(images map[string]any, keys []string) string {
	if images == nil {
		return ""
	}
	for _, k := range keys {
		if v := strOf(images[k]); v != "" {
			return v
		}
	}
	return ""
}

func int64Or(v any, def int64) int64 {
	if n := int64Of(v); n != 0 {
		return n
	}
	return def
}

// bgmCmdSubject / episodes / characters / related / persons 透传族（带各自 TTL）。
func (b *Bridge) bgmCmdPassthrough(a map[string]any, pathFmt, idKey, kind string, ttl time.Duration) (any, error) {
	id := int64Of(a[idKey])
	if id <= 0 {
		return nil, errors.New("缺少 id")
	}
	path := fmt.Sprintf(pathFmt, fmt.Sprint(id))
	cacheKey := "json:bgm:" + kind + ":" + fmt.Sprint(id)
	if c := bgmMemCache.get(cacheKey, ttl); c != nil {
		return c, nil
	}
	raw, err := b.bgmCall(http.MethodGet, path, "", "")
	if err != nil {
		return nil, err
	}
	var out any
	if json.Unmarshal(raw, &out) != nil {
		out = nil
	}
	bgmMemCache.put(cacheKey, out)
	return out, nil
}

func (b *Bridge) bgmCmdSubject(a map[string]any) (any, error) {
	id := int64Of(a["id"])
	if id <= 0 {
		return nil, errors.New("缺少 id")
	}
	cacheKey := fmt.Sprintf("json:bgm:subject:%d", id)
	if c := bgmMemCache.get(cacheKey, 6*time.Hour); c != nil {
		return c, nil
	}
	raw, err := b.bgmCall(http.MethodGet, fmt.Sprintf("/v0/subjects/%d", id), "", "")
	if err != nil {
		return nil, err
	}
	var out any
	if json.Unmarshal(raw, &out) != nil {
		out = nil
	}
	bgmMemCache.put(cacheKey, out)
	return out, nil
}

func (b *Bridge) bgmCmdEpisodes(a map[string]any) (any, error) {
	id := int64Of(a["id"])
	if id <= 0 {
		return nil, errors.New("缺少 id")
	}
	limit := int64Of(a["limit"])
	if limit <= 0 {
		limit = 100
	}
	if limit > 200 {
		limit = 200
	}
	cacheKey := fmt.Sprintf("json:bgm:episodes:%d_%d", id, limit)
	if c := bgmMemCache.get(cacheKey, 24*time.Hour); c != nil {
		return c, nil
	}
	raw, err := b.bgmCall(http.MethodGet, fmt.Sprintf("/v0/episodes?subject_id=%d&limit=%d", id, limit), "", "")
	if err != nil {
		return nil, err
	}
	var out any
	if json.Unmarshal(raw, &out) != nil {
		out = nil
	}
	bgmMemCache.put(cacheKey, out)
	return out, nil
}

// bgmCmdP1List /p1/subjects/{id}/reviews|comments（不落盘缓存，镜像边缘缓存承担）。
func (b *Bridge) bgmCmdP1List(a map[string]any, kind string) (any, error) {
	id := int64Of(a["id"])
	if id <= 0 {
		return nil, errors.New("缺少 id")
	}
	limit := int64Of(a["limit"])
	if limit <= 0 {
		limit = 20
	}
	if limit > 50 {
		limit = 50
	}
	offset := int64Of(a["offset"])
	if offset < 0 {
		offset = 0
	}
	raw, err := b.bgmCall(http.MethodGet, fmt.Sprintf("/p1/subjects/%d/%s?limit=%d&offset=%d", id, kind, limit, offset), "", "")
	if err != nil {
		return nil, err
	}
	var out any
	if json.Unmarshal(raw, &out) != nil {
		out = nil
	}
	return out, nil
}

// bgmCmdSeason 季度表（当季 3 天 / 往季 30 天；score/rank 在 rating 里）。
func (b *Bridge) bgmCmdSeason(a map[string]any) (any, error) {
	year := int64Of(a["year"])
	month := int64Of(a["month"])
	if year <= 0 || month <= 0 {
		return nil, errors.New("缺少 year/month")
	}
	now := time.Now().UTC()
	curSeasonStart := (int(now.Month()) - 1) / 3 * 3 + 1
	isCurrent := int(year) == now.Year() && int(month) == curSeasonStart
	ttl := 30 * 24 * time.Hour
	if isCurrent {
		ttl = 3 * 24 * time.Hour
	}
	cacheKey := fmt.Sprintf("json:bgm:season:%d-%d", year, month)
	if c := bgmMemCache.get(cacheKey, ttl); c != nil {
		return c, nil
	}
	raw, err := b.bgmCall(http.MethodGet, fmt.Sprintf("/v0/subjects?type=2&year=%d&month=%d&sort=rank&limit=25&offset=0", year, month), "", "")
	if err != nil {
		return nil, err
	}
	var v struct {
		Data []any `json:"data"`
	}
	if json.Unmarshal(raw, &v) != nil {
		return nil, errors.New("季度表响应异常")
	}
	if v.Data == nil {
		return nil, errors.New("季度表数据为空")
	}
	items := []map[string]any{}
	for _, it := range v.Data {
		m, ok := it.(map[string]any)
		if !ok {
			continue
		}
		id := int64Of(m["id"])
		if id <= 0 {
			continue
		}
		images, _ := m["images"].(map[string]any)
		rating, _ := m["rating"].(map[string]any)
		var score any
		if rating != nil {
			score = rating["score"]
		}
		var rank any
		if rating != nil {
			rank = rating["rank"]
		}
		items = append(items, map[string]any{
			"id": id, "name": strOf(m["name"]), "name_cn": strOf(m["name_cn"]),
			"date": strOf(m["date"]), "score": score, "rank": rank,
			"eps": int(int64Of(m["eps"])),
			"cover": coverFallback(images, []string{"large", "common", "medium", "small", "grid"}),
		})
	}
	out := map[string]any{"items": items}
	bgmMemCache.put(cacheKey, out)
	return out, nil
}

// ───────────────────────── bgm_match（打分选最佳，桌面 pick_best 同口径） ─────────────────────────

var bgmPunctRe = regexp.MustCompile(`[\p{P}\p{S}\s]`)

func bgmNorm(s string) string {
	s = strings.ToLower(s)
	s = strings.Map(func(r rune) rune {
		if r >= 0xFF01 && r <= 0xFF5E {
			return r - 0xFEE0 // 全角 → 半角
		}
		if r == 0x3000 {
			return ' '
		}
		return r
	}, s)
	s = bgmPunctRe.ReplaceAllString(s, "")
	return s
}

func bgmTitleSim(q, cand string) float64 {
	if q == cand {
		return 1.0
	}
	if strings.Contains(cand, q) || strings.Contains(q, cand) {
		short, long := len([]rune(q)), len([]rune(cand))
		if short > long {
			short, long = long, short
		}
		if long == 0 {
			return 0
		}
		return 0.72 + 0.28*(float64(short)/float64(long))
	}
	// 字符二元组 Dice
	bigrams := func(s string) map[string]int {
		r := []rune(s)
		m := map[string]int{}
		for i := 0; i+1 < len(r); i++ {
			m[string(r[i:i+2])]++
		}
		return m
	}
	a, b := bigrams(q), bigrams(cand)
	if len(a) == 0 || len(b) == 0 {
		return 0
	}
	overlap := 0
	for k, n := range a {
		if bn, ok := b[k]; ok {
			if n < bn {
				overlap += n
			} else {
				overlap += bn
			}
		}
	}
	total := 0
	for _, n := range a {
		total += n
	}
	for _, n := range b {
		total += n
	}
	if total == 0 {
		return 0
	}
	return 2.0 * float64(overlap) / float64(total)
}

func bgmStripSeasonSuffix(q string) string {
	r := []rune(q)
	for i, ch := range r {
		if ch == '第' {
			trimmed := strings.TrimRight(string(r[:i]), " (（·--_　 ")
			if len([]rune(trimmed)) >= 2 && trimmed != q {
				return trimmed
			}
			break
		}
	}
	return ""
}

func bgmPickBest(query, year, mediaType string, cands []any) (map[string]any, float64, string, error) {
	nq := bgmNorm(query)
	best := -1.0
	var bestM map[string]any
	bestDetail := ""
	for _, c := range cands {
		m, ok := c.(map[string]any)
		if !ok {
			continue
		}
		cn := bgmNorm(strOf(m["name_cn"]))
		nm := bgmNorm(strOf(m["name"]))
		sim := bgmTitleSim(nq, cn)
		if s2 := bgmTitleSim(nq, nm); s2 > sim {
			sim = s2
		}
		field := "name_cn"
		if bgmTitleSim(nq, nm) > bgmTitleSim(nq, cn) {
			field = "name"
		}
		if sim < 0.45 {
			continue
		}
		yearScore := 0.5
		if yq := strOf(year); len(yq) >= 4 && len(strOf(m["date"])) >= 4 {
			if yq[:4] == strOf(m["date"])[:4] {
				yearScore = 1.0
			} else {
				y1, _ := atoiSafeBgm(yq[:4])
				y2, _ := atoiSafeBgm(strOf(m["date"])[:4])
				if y1-y2 == 1 || y2-y1 == 1 {
					yearScore = 0.45
				} else {
					yearScore = 0.0
				}
			}
		}
		typeScore := 0.5
		platform := strings.ToLower(strOf(m["platform"]))
		lmt := strings.ToLower(mediaType)
		if lmt == "movie" {
			if strings.Contains(platform, "剧场") || strings.Contains(platform, "映画") || strings.Contains(platform, "电影") || strings.Contains(platform, "movie") {
				typeScore = 1.0
			} else if platform != "" {
				typeScore = 0.0
			}
		} else if lmt != "" {
			if platform == "tv" || strings.Contains(platform, "web") || strings.Contains(platform, "电视") {
				typeScore = 1.0
			} else if platform != "" {
				typeScore = 0.0
			}
		}
		total := 0.85*sim + 0.15*typeScore
		if year != "" {
			total = 0.65*sim + 0.25*yearScore + 0.10*typeScore
		}
		if total > best {
			best = total
			bestM = m
			bestDetail = fmt.Sprintf("title=%.2f(%s) year=%s platform=%s total=%.2f", sim, field, strOr(year, "-"), strOr(m["platform"], "-"), total)
		}
	}
	if bestM == nil || best < 0.50 {
		return nil, 0, "", fmt.Errorf("没有足够相似的条目（候选 %d 条）", len(cands))
	}
	return bestM, best, bestDetail, nil
}

func atoiSafeBgm(s string) (int, error) {
	n := 0
	for _, ch := range s {
		if ch < '0' || ch > '9' {
			return 0, errors.New("not num")
		}
		n = n*10 + int(ch-'0')
	}
	return n, nil
}

func (b *Bridge) bgmCmdMatch(a map[string]any) (any, error) {
	query := strings.TrimSpace(strOf(a["query"]))
	if query == "" {
		return nil, errors.New("匹配标题为空")
	}
	year := strOf(a["year"])
	mediaType := strOf(a["mediaType"])
	cacheKey := strOf(a["cacheKey"])
	// [lc-2568] 手动纠正优先（照桌面 bgm.rs：match_manual 命中即直接返回，不再走打分）。
	// disabled → 用户明确解绑，返回空匹配；cleared → 当作没手动过，继续自动匹配。
	if cacheKey != "" {
		if manual, ok := b.bgmManualFor(cacheKey); ok {
			if dis, _ := manual["disabled"].(bool); dis {
				return nil, nil
			}
			if cl, _ := manual["cleared"].(bool); !cl {
				return manual, nil
			}
		}
	}
	if cacheKey != "" {
		if c := bgmMemCache.get("json:bgm:match:"+cacheKey, 30*24*time.Hour); c != nil {
			return c, nil
		}
	}
	body := mustJSONCommunity(map[string]any{
		"keyword": query,
		"filter":  map[string]any{"type": []int{2}},
	})
	raw, err := b.bgmCall(http.MethodPost, "/v0/search/subjects", "", body)
	if err != nil {
		return nil, err
	}
	var v struct {
		Data []any `json:"data"`
	}
	if json.Unmarshal(raw, &v) != nil {
		return nil, errors.New("搜索响应异常")
	}
	if len(v.Data) == 0 {
		// 空结果重试：剥季后缀
		if alt := bgmStripSeasonSuffix(query); alt != "" && alt != query {
			raw2, err2 := b.bgmCall(http.MethodPost, "/v0/search/subjects", "", mustJSONCommunity(map[string]any{
				"keyword": alt, "filter": map[string]any{"type": []int{2}},
			}))
			if err2 == nil {
				var v2 struct {
					Data []any `json:"data"`
				}
				if json.Unmarshal(raw2, &v2) == nil && len(v2.Data) > 0 {
					query = alt
					v.Data = v2.Data
				}
			}
		}
	}
	best, _, detail, err := bgmPickBest(query, year, mediaType, v.Data)
	if err != nil {
		return nil, err
	}
	rating, _ := best["rating"].(map[string]any)
	out := map[string]any{
		"subject_id": int64Of(best["id"]),
		"name":       strOf(best["name"]),
		"name_cn":    strOf(best["name_cn"]),
		"date":       strOf(best["date"]),
		"score":      rating["score"],
		"rank":       rating["rank"],
		"images":     best["images"],
		"matched_by": detail,
	}
	if cacheKey != "" {
		bgmMemCache.put("json:bgm:match:"+cacheKey, out)
	}
	return out, nil
}

// ───────────────────────── 账号族（bgm_account.rs） ─────────────────────────

func (b *Bridge) bgmTokenFor(r *http.Request) string    { return b.getUserSetting(r, "bgm_token") }
func (b *Bridge) bgmUsernameFor(r *http.Request) string { return b.getUserSetting(r, "bgm_username") }

func (b *Bridge) bgmRememberFor(r *http.Request) bool {
	v := b.getUserSetting(r, "bgm_remember")
	return v == "" || v == "1" || v == "true"
}

// bgmCollectTableFor 本地追番表（单人模式读 bgm_collect，多人模式按用户隔离）。
func (b *Bridge) bgmCollectTableFor(r *http.Request) map[string]map[string]any {
	raw := b.getUserSetting(r, "bgm_collect")
	if raw == "" {
		return map[string]map[string]any{}
	}
	var m map[string]map[string]any
	if json.Unmarshal([]byte(raw), &m) != nil {
		return map[string]map[string]any{}
	}
	return m
}

func (b *Bridge) bgmCollectSaveFor(r *http.Request, m map[string]map[string]any) {
	raw, _ := json.Marshal(m)
	_ = b.setUserSetting(r, "bgm_collect", string(raw))
}

func bgmCollectLabel(kind int64) string {
	switch kind {
	case 1:
		return "想看"
	case 2:
		return "看过"
	case 3:
		return "在看"
	case 4:
		return "搁置"
	case 5:
		return "抛弃"
	}
	return "未收藏"
}

func (b *Bridge) bgmMe(token string) (string, error) {
	raw, err := b.bgmCall(http.MethodGet, "/v0/me", token, "")
	if err != nil {
		return "", err
	}
	var me struct {
		Username string `json:"username"`
	}
	if json.Unmarshal(raw, &me) != nil || me.Username == "" {
		return "", errors.New("Bangumi 返回的用户信息不完整")
	}
	return me.Username, nil
}

func bgmAPIErrorText(err error) string {
	msg := err.Error()
	switch {
	case strings.Contains(msg, "HTTP 400"):
		return "请求格式错误（validation error）"
	case strings.Contains(msg, "HTTP 401"):
		return "Access Token 无效或已过期，请更换"
	case strings.Contains(msg, "HTTP 403"):
		return "Bangumi 拒绝访问，请检查 Token 权限"
	case strings.Contains(msg, "HTTP 404"):
		return "接口不存在"
	case strings.Contains(msg, "HTTP 429"):
		return "Bangumi 请求过于频繁，请稍后重试"
	}
	if len(msg) > 200 {
		msg = msg[:200]
	}
	return msg
}

func (b *Bridge) bgmCmdAccountStatus(r *http.Request) (any, error) {
	token := b.bgmTokenFor(r)
	if token == "" {
		return map[string]any{"bound": false, "verified": false, "username": b.bgmUsernameFor(r), "error": "", "remember": b.bgmRememberFor(r)}, nil
	}
	if username, err := b.bgmMe(token); err == nil {
		if b.bgmUsernameFor(r) == "" && username != "" {
			_ = b.setUserSetting(r, "bgm_username", username)
		}
		return map[string]any{"bound": true, "verified": true, "username": username, "error": "", "remember": b.bgmRememberFor(r)}, nil
	} else if msg := bgmAPIErrorText(err); strings.Contains(msg, "过于频繁") || strings.Contains(msg, "拒绝访问") {
		// 网络/风控失败不误判为未绑定
		return map[string]any{"bound": true, "verified": false, "username": b.bgmUsernameFor(r), "error": msg, "remember": b.bgmRememberFor(r)}, nil
	}
	return map[string]any{"bound": true, "verified": false, "username": b.bgmUsernameFor(r), "error": bgmAPIErrorText(errors.New("HTTP 401")), "remember": b.bgmRememberFor(r)}, nil
}

func (b *Bridge) bgmCmdAccountBind(r *http.Request, a map[string]any) (any, error) {
	token := strings.TrimSpace(strOf(a["token"]))
	if token == "" {
		return nil, errors.New("Token 不能为空")
	}
	username, err := b.bgmMe(token)
	if err != nil {
		return nil, err
	}
	remember := true
	if a["remember"] != nil {
		remember = boolOf(a["remember"])
	}
	_ = b.setUserSetting(r, "bgm_token", token)
	_ = b.setUserSetting(r, "bgm_username", username)
	_ = b.setUserSetting(r, "bgm_remember", boolStr(remember))
	return map[string]any{"bound": true, "verified": true, "username": username, "error": "", "remember": remember}, nil
}

func boolStr(v bool) string {
	if v {
		return "1"
	}
	return "0"
}

func (b *Bridge) bgmCmdAccountUnbind(r *http.Request) (any, error) {
	_ = b.setUserSetting(r, "bgm_token", "")
	_ = b.setUserSetting(r, "bgm_username", "")
	return nil, nil
}

func (b *Bridge) bgmCmdSetRemember(r *http.Request, a map[string]any) (any, error) {
	remember := boolOf(a["remember"])
	_ = b.setUserSetting(r, "bgm_remember", boolStr(remember))
	if !remember {
		// 与桌面一致：磁盘 token 净化（内存副本即本次进程，网页端无内存副本 → 直接清）
		_ = b.setUserSetting(r, "bgm_token", "")
	}
	return b.bgmCmdAccountStatus(r)
}

func (b *Bridge) bgmCmdCollectGet(r *http.Request, a map[string]any) (any, error) {
	id := fmt.Sprint(int64Of(a["subjectId"]))
	tbl := b.bgmCollectTableFor(r)
	kind := int64(0)
	updatedAt := int64(0)
	if e, ok := tbl[id]; ok {
		kind = int64Of(e["type"])
		updatedAt = int64Of(e["updated_at"])
	}
	return map[string]any{
		"subjectId": int64Of(a["subjectId"]), "type": kind,
		"label": bgmCollectLabel(kind), "updatedAt": updatedAt,
	}, nil
}

func (b *Bridge) bgmCmdCollectSet(r *http.Request, a map[string]any) (any, error) {
	id := fmt.Sprint(int64Of(a["subjectId"]))
	kind := int64Of(a["kind"])
	tbl := b.bgmCollectTableFor(r)
	if kind <= 0 {
		delete(tbl, id)
		b.bgmCollectSaveFor(r, tbl)
		return map[string]any{"ok": true, "synced": true, "type": kind, "label": bgmCollectLabel(kind)}, nil
	}
	e := tbl[id]
	if e == nil {
		e = map[string]any{}
	}
	if strOf(a["name"]) != "" {
		e["name"] = strOf(a["name"])
	} else if e["name"] == nil {
		e["name"] = ""
	}
	if strOf(a["cover"]) != "" {
		e["cover"] = strOf(a["cover"])
	} else if e["cover"] == nil {
		e["cover"] = ""
	}
	e["type"] = kind
	e["updated_at"] = time.Now().Unix()
	tbl[id] = e
	b.bgmCollectSaveFor(r, tbl)

	token := b.bgmTokenFor(r)
	if token == "" {
		return nil, errors.New("未绑定 Bangumi 账号")
	}
	if _, err := b.bgmCall(http.MethodPost, fmt.Sprintf("/v0/users/-/collections/%s", id), token, mustJSONCommunity(map[string]any{"type": kind})); err != nil {
		return nil, errors.New(bgmAPIErrorText(err))
	}
	return map[string]any{"ok": true, "synced": true, "type": kind, "label": bgmCollectLabel(kind)}, nil
}

func (b *Bridge) bgmCmdCollectStats(r *http.Request) (any, error) {
	tbl := b.bgmCollectTableFor(r)
	byType := map[string]int64{}
	byID := map[string]int64{}
	list := []map[string]any{}
	for id, e := range tbl {
		k := int64Of(e["type"])
		byType[fmt.Sprint(k)]++
		byID[id] = k
		list = append(list, map[string]any{"id": id, "kind": k, "name": strOf(e["name"])})
	}
	sort.Slice(list, func(i, j int) bool { return list[i]["id"].(string) < list[j]["id"].(string) })
	return map[string]any{"total": len(tbl), "byType": byType, "byId": byID, "list": list}, nil
}

func (b *Bridge) bgmCmdEpisodeWatched(r *http.Request, a map[string]any) (any, error) {
	episodeID := int64Of(a["episodeId"])
	if episodeID <= 0 {
		return nil, errors.New("缺少 episodeId")
	}
	token := b.bgmTokenFor(r)
	if token == "" {
		return nil, errors.New("未绑定 Bangumi 账号")
	}
	raw, err := b.bgmCall(http.MethodPut, fmt.Sprintf("/v0/users/-/collections/-/episodes/%d", episodeID), token, mustJSONCommunity(map[string]any{"type": 2}))
	if err != nil {
		return nil, errors.New(bgmAPIErrorText(err))
	}
	var out any
	if json.Unmarshal(raw, &out) != nil {
		out = nil
	}
	return out, nil
}

func (b *Bridge) bgmCmdWatchingCovers(r *http.Request, a map[string]any) (any, error) {
	limit := int64Of(a["limit"])
	if limit <= 0 {
		limit = 12
	}
	if limit > 30 {
		limit = 30
	}
	tbl := b.bgmCollectTableFor(r)
	type entry struct {
		id        int64
		name, cov string
		updatedAt int64
	}
	var entries []entry
	for idStr, e := range tbl {
		if int64Of(e["type"]) != 3 {
			continue
		}
		var idNum int64
		fmt.Sscanf(idStr, "%d", &idNum)
		entries = append(entries, entry{id: idNum, name: strOf(e["name"]), cov: strOf(e["cover"]), updatedAt: int64Of(e["updated_at"])})
	}
	sort.Slice(entries, func(i, j int) bool {
		if entries[i].updatedAt != entries[j].updatedAt {
			return entries[i].updatedAt > entries[j].updatedAt
		}
		return entries[i].id > entries[j].id
	})
	needFetch := len(entries) == 0
	for i, e := range entries {
		if i >= int(limit) {
			break
		}
		if e.cov == "" {
			needFetch = true
		}
	}
	if tok := b.bgmTokenFor(r); needFetch && tok != "" {
		if me, err := b.bgmMe(tok); err == nil && me != "" {
			if raw, err2 := b.bgmCall(http.MethodGet, fmt.Sprintf("/v0/users/%s/collections?subject_type=2&type=3&limit=%d&offset=0", url.PathEscape(me), maxI64(int64(limit), 12)), tok, ""); err2 == nil {
				var v struct {
					Data []any `json:"data"`
				}
				if json.Unmarshal(raw, &v) == nil {
					for _, it := range v.Data {
						m, ok := it.(map[string]any)
						if !ok {
							continue
						}
						sid := int64Of(m["subject_id"])
						subject, _ := m["subject"].(map[string]any)
						images, _ := subject["images"].(map[string]any)
						name := strOr(subject["name_cn"], strOf(subject["name"]))
						cover := coverFallback(images, []string{"common", "medium", "large", "small", "grid"})
						idKey := fmt.Sprint(sid)
						e2 := tbl[idKey]
						if e2 == nil {
							e2 = map[string]any{"type": int64(3), "updated_at": int64Of(m["updated_at"]), "name": name, "cover": cover}
						} else {
							if e2["name"] == nil || e2["name"] == "" {
								e2["name"] = name
							}
							if e2["cover"] == nil || e2["cover"] == "" {
								e2["cover"] = cover
							}
						}
						tbl[idKey] = e2
						entries = append(entries, entry{id: sid, name: name, cov: cover, updatedAt: int64Of(m["updated_at"])})
					}
					b.bgmCollectSaveFor(r, tbl)
				}
			}
		}
	}
	items := []map[string]any{}
	seen := map[int64]bool{}
	for _, e := range entries {
		if seen[e.id] {
			continue
		}
		seen[e.id] = true
		items = append(items, map[string]any{"id": e.id, "name": e.name, "cover": e.cov, "updatedAt": e.updatedAt})
		if len(items) >= int(limit) {
			break
		}
	}
	return map[string]any{"items": items}, nil
}
