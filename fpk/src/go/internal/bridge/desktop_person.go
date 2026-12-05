// desktop_person.go —— 演职人员页桌面命令族网页版（tmdb_person / match_library_works），
// 字段形状与桌面 Rust（tmdb.rs::tmdb_person + lib.rs::match_library_works）完全对齐。
package bridge

import (
	"errors"
	"fmt"
	"net/url"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"unicode"
)

var (
	personYearRe    = regexp.MustCompile(`^(\d{4})`)
	personTmdbTrim  = regexp.MustCompile(`(?i)^(?:tm|tmdb:?|movie:|tv:)?(\d+)$`)
	personBgmTrim   = regexp.MustCompile(`(?i)^(?:bg|bgm:?)(\d+)$`)
)

func personFloatOf(v any) float64 {
	switch n := v.(type) {
	case float64:
		return n
	case float32:
		return float64(n)
	case int:
		return float64(n)
	case int64:
		return float64(n)
	case string:
		f, _ := strconv.ParseFloat(strings.TrimSpace(n), 64)
		return f
	}
	return 0
}

func pickSearchPersonID(d map[string]any, name string) int64 {
	arr, _ := d["results"].([]any)
	needle := strings.ToLower(strings.TrimSpace(name))
	var bestID int64
	bestExact := false
	bestPop := -1.0
	for _, raw := range arr {
		m, ok := raw.(map[string]any)
		if !ok {
			continue
		}
		id := int64Of(m["id"])
		if id <= 0 {
			continue
		}
		nm := strings.ToLower(strings.TrimSpace(strOf(m["name"])))
		orig := strings.ToLower(strings.TrimSpace(strOf(m["original_name"])))
		exact := needle != "" && (nm == needle || orig == needle)
		pop := personFloatOf(m["popularity"])
		if bestID == 0 || (exact && !bestExact) || (exact == bestExact && pop > bestPop) {
			bestID = id
			bestExact = exact
			bestPop = pop
		}
	}
	return bestID
}

func yearPrefix(s string) string {
	m := personYearRe.FindStringSubmatch(strings.TrimSpace(s))
	if len(m) >= 2 {
		return m[1]
	}
	return ""
}

func personWorkFrom(e map[string]any, mt string) map[string]any {
	isMovie := mt == "movie"
	title := strOf(e["name"])
	orig := strOf(e["original_name"])
	date := strOf(e["first_air_date"])
	if isMovie {
		title = strOf(e["title"])
		orig = strOf(e["original_title"])
		date = strOf(e["release_date"])
	}
	return map[string]any{
		"tmdbId":        int64Of(e["id"]),
		"mediaType":     mt,
		"title":         title,
		"originalTitle": orig,
		"year":          yearPrefix(date),
		"poster":        strOf(e["poster_path"]),
		"backdrop":      strOf(e["backdrop_path"]),
		"character":     strOf(e["character"]),
		"job":           strOf(e["job"]),
		"rating":        personFloatOf(e["vote_average"]),
		"votes":         int64Of(e["vote_count"]),
		"episodeCount":  int64Of(e["episode_count"]),
	}
}

func mergePersonWork(dst, src map[string]any, overrideJob bool) {
	for k, v := range src {
		force := overrideJob && k == "job"
		cur, exists := dst[k]
		empty := !exists || cur == nil
		if !empty {
			switch t := cur.(type) {
			case string:
				empty = t == ""
			case int64:
				empty = t == 0
			case float64:
				empty = t == 0
			}
		}
		if empty || force {
			if force {
				if sv, ok := v.(string); ok && sv == "" {
					continue
				}
			}
			dst[k] = v
		}
	}
}

func normalizeTmdbPerson(d map[string]any, fallbackID int64) map[string]any {
	works := []map[string]any{}
	idx := map[string]int{}
	keyOf := func(e map[string]any) (string, string, bool) {
		mt := strOf(e["media_type"])
		if mt != "movie" && mt != "tv" {
			return "", "", false
		}
		id := int64Of(e["id"])
		if id <= 0 {
			return "", "", false
		}
		return fmt.Sprintf("%s:%d", mt, id), mt, true
	}

	if cc, ok := d["combined_credits"].(map[string]any); ok {
		if arr, ok := cc["cast"].([]any); ok {
			for _, raw := range arr {
				m, ok := raw.(map[string]any)
				if !ok {
					continue
				}
				k, mt, ok := keyOf(m)
				if !ok {
					continue
				}
				if _, exists := idx[k]; exists {
					continue
				}
				idx[k] = len(works)
				works = append(works, personWorkFrom(m, mt))
			}
		}
		if arr, ok := cc["crew"].([]any); ok {
			for _, raw := range arr {
				m, ok := raw.(map[string]any)
				if !ok {
					continue
				}
				k, mt, ok := keyOf(m)
				if !ok {
					continue
				}
				if pos, exists := idx[k]; exists {
					mergePersonWork(works[pos], personWorkFrom(m, mt), true)
				} else {
					idx[k] = len(works)
					works = append(works, personWorkFrom(m, mt))
				}
			}
		}
	}

	sort.Slice(works, func(i, j int) bool {
		va := int64Of(works[i]["votes"])
		vb := int64Of(works[j]["votes"])
		if va != vb {
			return va > vb
		}
		ya, _ := strconv.Atoi(strOf(works[i]["year"]))
		yb, _ := strconv.Atoi(strOf(works[j]["year"]))
		return ya > yb
	})

	aka := []string{}
	seenAka := map[string]bool{}
	if arr, ok := d["also_known_as"].([]any); ok {
		for _, item := range arr {
			s := strings.TrimSpace(strOf(item))
			if s == "" || seenAka[s] {
				continue
			}
			seenAka[s] = true
			aka = append(aka, s)
			if len(aka) >= 4 {
				break
			}
		}
	}

	tid := int64Of(d["id"])
	if tid <= 0 {
		tid = fallbackID
	}
	return map[string]any{
		"tmdbId":       tid,
		"name":         strOf(d["name"]),
		"originalName": strOf(d["original_name"]),
		"profile":      strOf(d["profile_path"]),
		"biography":    strOf(d["biography"]),
		"birthday":     strOf(d["birthday"]),
		"deathday":     strOf(d["deathday"]),
		"placeOfBirth": strOf(d["place_of_birth"]),
		"knownFor":     strOf(d["known_for_department"]),
		"gender":       int64Of(d["gender"]),
		"alsoKnownAs":  aka,
		"works":        works,
	}
}

// handleTmdbPerson 桌面 tmdb_person 网页版：支持按 id 直查或按 name 兜底检索，120 天缓存。
func (b *Bridge) handleTmdbPerson(arg map[string]any) (any, error) {
	id := flexStrID(arg["id"])
	if id <= 0 {
		name := strings.TrimSpace(strOf(arg["name"]))
		if name == "" {
			return nil, errors.New("tmdb_person 缺少合法 id 或姓名")
		}
		nameKey := "json:person:name:" + strings.ToLower(name)
		if c, ok := tmdbDetailCache.get(nameKey, creditsTTL).(map[string]any); ok {
			id = int64Of(c["id"])
		}
		if id <= 0 {
			sp := fmt.Sprintf("/3/search/person?query=%s&language=%s&page=1", url.QueryEscape(name), tmdbLang)
			sr, err := b.tmdbDetailGet(sp)
			if err != nil {
				return nil, err
			}
			id = pickSearchPersonID(sr, name)
			if id <= 0 {
				return nil, fmt.Errorf("未在 TMDB 找到演职人员「%s」", name)
			}
			tmdbDetailCache.put(nameKey, map[string]any{"id": id, "name": name})
		}
	}
	key := fmt.Sprintf("json:person:%d", id)
	if c := tmdbDetailCache.get(key, creditsTTL); c != nil {
		return c, nil
	}
	path := fmt.Sprintf("/3/person/%d?language=%s&append_to_response=combined_credits,external_ids", id, tmdbLang)
	d, err := b.tmdbDetailGet(path)
	if err != nil {
		return nil, err
	}
	out := normalizeTmdbPerson(d, id)
	tmdbDetailCache.put(key, out)
	return out, nil
}

// ───────────────────────── match_library_works ─────────────────────────

func normLibTitle(s string) string {
	var b strings.Builder
	for _, r := range strings.ToLower(strings.TrimSpace(s)) {
		if unicode.IsLetter(r) || unicode.IsNumber(r) {
			b.WriteRune(r)
		}
	}
	return b.String()
}

func kindOfMedia(raw string) string {
	t := strings.ToLower(strings.TrimSpace(raw))
	if strings.Contains(t, "movie") || strings.Contains(t, "电影") || strings.Contains(t, "film") {
		return "m"
	}
	if strings.Contains(t, "tv") || strings.Contains(t, "series") || strings.Contains(t, "anime") ||
		strings.Contains(t, "real") || strings.Contains(t, "season") || strings.Contains(t, "剧") {
		return "t"
	}
	return ""
}

func libItemSummary(it map[string]any) map[string]any {
	firstStr := func(keys ...string) string {
		for _, k := range keys {
			if s := strings.TrimSpace(strOf(it[k])); s != "" {
				return s
			}
		}
		return ""
	}
	out := map[string]any{
		"guid":         firstStr("guid", "Guid"),
		"title":        firstStr("title", "name", "tv_title"),
		"type":         firstStr("type", "media_type"),
		"poster":       firstStr("poster", "poster_path"),
		"release_date": firstStr("release_date", "air_date", "date"),
	}
	if tv := firstStr("tv_title", "tvTitle"); tv != "" {
		out["tv_title"] = tv
	}
	if va := firstStr("vote_average"); va != "" {
		out["vote_average"] = va
	} else if f := personFloatOf(it["vote_average"]); f > 0 {
		out["vote_average"] = fmt.Sprintf("%.1f", f)
	}
	if tid := flexStrID(it["tmdb_id"]); tid > 0 {
		out["tmdb_id"] = tid
	} else if tid := flexStrID(it["tmdbId"]); tid > 0 {
		out["tmdb_id"] = tid
	}
	return out
}

// handleMatchLibraryWorks 桌面 match_library_works 网页版：批量拉库并匹配参演作品入库状态。
func (b *Bridge) handleMatchLibraryWorks(arg map[string]any, fnPost fnOSPostFunc) (any, error) {
	worksRaw, _ := arg["works"].([]any)
	if len(worksRaw) == 0 {
		return map[string]any{"owned": []bool{}, "guids": []any{}, "items": []any{}, "libraryCount": 0}, nil
	}
	const pageSize = 60
	const maxPages = 20
	items := []map[string]any{}
	for page := 1; page <= maxPages; page++ {
		resp, err := fnPost("/v/api/v1/item/list", map[string]any{
			"tags":                  map[string]any{"type": []string{"Movie", "TV"}},
			"sort_type":             "DESC",
			"sort_column":           "create_time",
			"exclude_grouped_video": 1,
			"page":                  page,
			"page_size":             pageSize,
		})
		if err != nil {
			if len(items) == 0 {
				return nil, err
			}
			break
		}
		dataMap := resp
		if inner, ok := resp["data"].(map[string]any); ok {
			dataMap = inner
		}
		list, _ := dataMap["list"].([]any)
		for _, raw := range list {
			if m, ok := raw.(map[string]any); ok {
				items = append(items, m)
			}
		}
		if len(list) < pageSize {
			break
		}
	}

	type titleEntry struct {
		year string
		kind string
		guid string
	}
	tmdbIdx := map[string]string{}
	bgmIdx := map[string]string{}
	titleIdx := map[string][]titleEntry{}
	byGuid := map[string]map[string]any{}

	for _, it := range items {
		guid := strings.TrimSpace(strOf(it["guid"]))
		if guid == "" {
			guid = strings.TrimSpace(strOf(it["Guid"]))
		}
		if guid == "" {
			continue
		}
		if _, exists := byGuid[guid]; !exists {
			byGuid[guid] = libItemSummary(it)
		}
		kind := kindOfMedia(strOf(it["type"]))
		if kind == "" {
			kind = kindOfMedia(strOf(it["media_type"]))
		}
		trim := strings.TrimSpace(strOf(it["trim_id"]))
		if trim == "" {
			trim = strings.TrimSpace(strOf(it["trimId"]))
		}
		tid := flexStrID(it["tmdb_id"])
		if tid <= 0 {
			tid = flexStrID(it["tmdbId"])
		}
		if tid <= 0 && trim != "" {
			if m := personTmdbTrim.FindStringSubmatch(trim); len(m) >= 2 {
				tid, _ = strconv.ParseInt(m[1], 10, 64)
			}
		}
		if tid > 0 {
			if kind != "" {
				tmdbIdx[fmt.Sprintf("%s:%d", kind, tid)] = guid
			} else {
				tmdbIdx[fmt.Sprintf("m:%d", tid)] = guid
				tmdbIdx[fmt.Sprintf("t:%d", tid)] = guid
			}
		}
		if trim != "" {
			if m := personBgmTrim.FindStringSubmatch(trim); len(m) >= 2 {
				bgmIdx[m[1]] = guid
			}
		}
		yr := yearPrefix(strOf(it["release_date"]))
		if yr == "" {
			yr = yearPrefix(strOf(it["air_date"]))
		}
		for _, k := range []string{"title", "name", "original_title", "original_name", "tv_title"} {
			n := normLibTitle(strOf(it[k]))
			if len([]rune(n)) >= 2 {
				titleIdx[n] = append(titleIdx[n], titleEntry{year: yr, kind: kind, guid: guid})
			}
		}
	}

	matchWork := func(w map[string]any) string {
		kind := kindOfMedia(strOf(w["mediaType"]))
		if tid := flexStrID(w["tmdbId"]); tid > 0 {
			if kind != "" {
				if g, ok := tmdbIdx[fmt.Sprintf("%s:%d", kind, tid)]; ok {
					return g
				}
			} else {
				if g, ok := tmdbIdx[fmt.Sprintf("m:%d", tid)]; ok {
					return g
				}
				if g, ok := tmdbIdx[fmt.Sprintf("t:%d", tid)]; ok {
					return g
				}
			}
		}
		if bid := flexStrID(w["bgmId"]); bid > 0 {
			if g, ok := bgmIdx[strconv.FormatInt(bid, 10)]; ok {
				return g
			}
		}
		wy := yearPrefix(strOf(w["year"]))
		for _, raw := range []string{strOf(w["title"]), strOf(w["originalTitle"])} {
			n := normLibTitle(raw)
			if len([]rune(n)) < 2 {
				continue
			}
			for _, e := range titleIdx[n] {
				if kind != "" && e.kind != "" && kind != e.kind {
					continue
				}
				if wy != "" && e.year != "" && wy != e.year {
					continue
				}
				return e.guid
			}
		}
		return ""
	}

	owned := make([]bool, len(worksRaw))
	guids := make([]any, len(worksRaw))
	matchedItems := make([]any, len(worksRaw))
	for i, raw := range worksRaw {
		wm, ok := raw.(map[string]any)
		if !ok {
			continue
		}
		if g := matchWork(wm); g != "" {
			owned[i] = true
			guids[i] = g
			if sum, ok := byGuid[g]; ok {
				matchedItems[i] = sum
			}
		}
	}
	return map[string]any{
		"owned":        owned,
		"guids":        guids,
		"items":        matchedItems,
		"libraryCount": len(items),
	}, nil
}
