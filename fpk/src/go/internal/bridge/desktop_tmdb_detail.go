// desktop_tmdb_detail.go —— [lc-2548] 详情页 TMDB 命令族网页版（tmdb.rs::tmdb_credits /
// tmdb_season_stills / tmdb_rating_details 照抄；归一逻辑与桌面逐字段对齐）。
package bridge

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"sort"
	"strconv"
	"strings"
	"time"

	"fntvplus/internal/mirror"
)

const creditsTTL = 120 * 24 * time.Hour
const ratingTTL = 3 * 24 * time.Hour
const seasonStillsTTL = 7 * 24 * time.Hour

var tmdbDetailCache = &syncMapTTL{}

// flexStrID 前端传的 id 可能是字符串（String(base.tmdb_id)）或数字。
func flexStrID(v any) int64 {
	switch x := v.(type) {
	case string:
		n, _ := strconv.ParseInt(strings.TrimSpace(x), 10, 64)
		return n
	}
	return int64Of(v)
}

// tmdbDetailGet 镜像直通（路径已含 /3 前缀与 query；tmdbGetPWQ 返回已解析的 map）。
func (b *Bridge) tmdbDetailGet(path string) (map[string]any, error) {
	st, out, err := b.tmdbGetPWQ(path)
	if err != nil {
		return nil, errors.New(publicError(err))
	}
	if st < 200 || st >= 300 {
		return nil, fmt.Errorf("TMDB 数据获取失败。")
	}
	if out == nil {
		return nil, errors.New("TMDB 响应不是合法 JSON")
	}
	return out, nil
}

// resolveTmdbIDSimple 定位 TMDB id：tmdbId/imdbId 精确锚优先，锚不到标题搜索。
// （桌面 resolve_tmdb_id 的网页端简化版：搜索取首个结果 + 年份消歧。）
func (b *Bridge) resolveTmdbIDSimple(arg map[string]any, mt, title, year string) (int64, string, error) {
	if tid := flexStrID(arg["tmdbId"]); tid > 0 {
		return tid, "tmdbId", nil
	}
	if tid := flexStrID(arg["trimId"]); tid > 0 {
		return tid, "trimId", nil
	}
	if imdb := strOf(arg["imdbId"]); imdb != "" {
		st, raw, err := b.tmdbGetPWQ("/3/find/" + imdb + "?language=" + tmdbLang + "&external_source=imdb_id")
		if err == nil && st >= 200 && st < 300 {
			key := "tv_results"
			if mt == "movie" {
				key = "movie_results"
			}
			if arr, ok := raw[key].([]any); ok && len(arr) > 0 {
				if m, ok := arr[0].(map[string]any); ok {
					return int64Of(m["id"]), "imdbId", nil
				}
			}
		}
	}
	// 标题搜索
	if title == "" {
		return 0, "", errors.New("缺少标题且无 TMDB 锚")
	}
	searchPath := fmt.Sprintf("/3/search/%s?query=%s&language=%s", mt, queryEscape(title), tmdbLang)
	if y := strings.TrimSpace(year); len(y) == 4 {
		if mt == "movie" {
			searchPath += "&year=" + y
		} else {
			searchPath += "&first_air_date_year=" + y
		}
	}
	st, raw, err := b.tmdbGetPWQ(searchPath)
	if err != nil {
		return 0, "", errors.New(publicError(err))
	}
	if st < 200 || st >= 300 {
		return 0, "", fmt.Errorf("TMDB 数据获取失败。")
	}
	results, _ := raw["results"].([]any)
	for _, r := range results {
		m, ok := r.(map[string]any)
		if !ok {
			continue
		}
		return int64Of(m["id"]), "search", nil
	}
	return 0, "", errors.New("TMDB 搜索无结果（" + title + "）")
}

// normalizeCredits 桌面 normalize_credits 同口径（cast 40→order 排序截 24；crew Directing/Writing/Production 截 16）。
func normalizeCredits(d map[string]any) ([]map[string]any, []map[string]any) {
	castSrc := firstArr(d, "aggregate_credits.cast", "credits.cast", "cast")
	cast := []map[string]any{}
	for _, c := range castSrc {
		m, ok := c.(map[string]any)
		if !ok {
			continue
		}
		name := strOf(m["name"])
		if name == "" {
			continue
		}
		roles := []map[string]any{}
		episodes := int64(0)
		if rs, ok := m["roles"].([]any); ok {
			type roleT struct {
				character string
				ec        int64
			}
			var sorted []roleT
			for _, r := range rs {
				rm, ok := r.(map[string]any)
				if !ok {
					continue
				}
				sorted = append(sorted, roleT{strOf(rm["character"]), int64Of(rm["episode_count"])})
				episodes += int64Of(rm["episode_count"])
			}
			sort.Slice(sorted, func(i, j int) bool { return sorted[i].ec > sorted[j].ec })
			for i, r := range sorted {
				if i >= 3 {
					break
				}
				roles = append(roles, map[string]any{"character": r.character, "episodes": r.ec})
			}
		}
		character := strOf(m["character"])
		if character == "" && len(roles) > 0 {
			character = strOf(roles[0]["character"])
		}
		if character == "" && len(roles) == 0 {
			roles = append(roles, map[string]any{"character": "", "episodes": 0})
		}
		cast = append(cast, map[string]any{
			"id": int64Of(m["id"]), "name": name, "character": character,
			"roles": roles, "episodes": episodes,
			"profile": strOf(m["profile_path"]), "order": int64Or(m["order"], 999),
		})
	}
	sort.Slice(cast, func(i, j int) bool {
		return int64Of(cast[i]["order"]) < int64Of(cast[j]["order"])
	})
	if len(cast) > 24 {
		cast = cast[:24]
	}

	crewSrc := firstArr(d, "aggregate_credits.crew", "credits.crew", "crew")
	crew := []map[string]any{}
	seen := map[string]bool{}
	for _, c := range crewSrc {
		m, ok := c.(map[string]any)
		if !ok {
			continue
		}
		dept := strOf(m["department"])
		if dept != "Directing" && dept != "Writing" && dept != "Production" {
			continue
		}
		name := strOf(m["name"])
		if name == "" {
			continue
		}
		type jobT struct {
			job string
			ec  int64
		}
		var jobs []jobT
		if js, ok := m["jobs"].([]any); ok {
			for _, j := range js {
				jm, ok := j.(map[string]any)
				if !ok {
					continue
				}
				job := strOf(jm["job"])
				if job != "" {
					jobs = append(jobs, jobT{job, int64Of(jm["episode_count"])})
				}
			}
		} else if job := strOf(m["job"]); job != "" {
			jobs = append(jobs, jobT{job, 0})
		}
		for i, jb := range jobs {
			if i >= 2 {
				break
			}
			seenKey := name + "|" + jb.job
			if seen[seenKey] {
				continue
			}
			seen[seenKey] = true
			crew = append(crew, map[string]any{
				"id": int64Of(m["id"]), "name": name, "job": jb.job,
				"jobLabel":   jobLabelCN(jb.job),
				"department": dept, "episodes": jb.ec,
				"profile": strOf(m["profile_path"]),
			})
			if len(crew) >= 16 {
				break
			}
		}
		if len(crew) >= 16 {
			break
		}
	}
	return cast, crew
}

// firstArr 按 "a.b" 点路径取第一个非空数组。
func firstArr(d map[string]any, paths ...string) []any {
	for _, p := range paths {
		cur := any(d)
		ok := true
		for _, seg := range strings.Split(p, ".") {
			m, isMap := cur.(map[string]any)
			if !isMap {
				ok = false
				break
			}
			cur, ok = m[seg]
			if !ok {
				break
			}
		}
		if ok {
			if arr, isArr := cur.([]any); isArr && len(arr) > 0 {
				return arr
			}
		}
	}
	return nil
}

// jobLabelCN 桌面 job_label 的中文职务映射（常用职务；未收录原样返回）。
func jobLabelCN(job string) string {
	m := map[string]string{
		"Director": "导演", "Writer": "编剧", "Screenplay": "编剧", "Story": "故事",
		"Original Story": "原著", "Executive Producer": "监制", "Producer": "制片人",
		"Series Composition": "系列构成", "Comic Book": "漫画原作", "Novel": "小说原作",
		"Creator": "主创", "Head Writer": "首席编剧",
	}
	if v, ok := m[job]; ok {
		return v
	}
	return job
}

// handleTmdbCredits 桌面 tmdb_credits 网页版（两级内存缓存：guid 级 + id 级，120 天）。
func (b *Bridge) handleTmdbCredits(arg map[string]any) (any, error) {
	mt := "tv"
	if strOf(arg["mediaType"]) == "movie" {
		mt = "movie"
	}
	title := strings.TrimSpace(strOf(arg["title"]))
	year := strOf(arg["year"])
	cacheKey := strings.TrimSpace(strOf(arg["cacheKey"]))
	season := flexStrID(arg["seasonNumber"])
	if mt == "tv" && season <= 0 {
		season = 0
	}
	if mt != "tv" {
		season = 0
	}
	force := boolOf(arg["force"])

	guidKey := ""
	if cacheKey != "" {
		if season > 0 {
			guidKey = fmt.Sprintf("json:credits:guid:%s:s%d", cacheKey, season)
		} else {
			guidKey = "json:credits:guid:" + cacheKey
		}
		if !force {
			if c := tmdbDetailCache.get(guidKey, creditsTTL); c != nil {
				return c, nil
			}
		}
	}

	id, matchedBy, err := b.resolveTmdbIDSimple(arg, mt, title, year)
	if err != nil {
		return nil, err
	}
	dataKey := ""
	if season > 0 {
		dataKey = fmt.Sprintf("json:credits:%s:%d:s%d", mt, id, season)
	} else {
		dataKey = fmt.Sprintf("json:credits:%s:%d", mt, id)
	}
	if !force {
		if c := tmdbDetailCache.get(dataKey, creditsTTL); c != nil {
			if m, ok := c.(map[string]any); ok {
				m["matchedBy"] = matchedBy
				m["cached"] = true
				return m, nil
			}
		}
	}

	var out map[string]any
	if season > 0 {
		d, err := b.tmdbDetailGet(fmt.Sprintf("/3/tv/%d/season/%d/credits?language=%s", id, season, tmdbLang))
		if err != nil {
			return nil, err
		}
		cast, _ := normalizeCredits(d)
		out = map[string]any{
			"tmdbId": id, "mediaType": mt, "seasonNumber": int(season),
			"matchedBy": matchedBy, "cached": false, "cast": cast, "crew": []any{},
		}
	} else {
		append := "credits"
		if mt == "tv" {
			append = "aggregate_credits,credits"
		}
		d, err := b.tmdbDetailGet(fmt.Sprintf("/3/%s/%d?language=%s&append_to_response=%s&include_image_language=zh-CN,en,null", mt, id, tmdbLang, append))
		if err != nil {
			return nil, err
		}
		cast, crew := normalizeCredits(d)
		out = map[string]any{
			"tmdbId": id, "mediaType": mt,
			"matchedBy": matchedBy, "cached": false, "cast": cast, "crew": crew,
		}
	}
	tmdbDetailCache.put(dataKey, out)
	if guidKey != "" {
		tmdbDetailCache.put(guidKey, out)
	}
	return out, nil
}

// handleTmdbSeasonStills 季剧照（桌面 normalize_season_stills 同口径）。
func (b *Bridge) handleTmdbSeasonStills(arg map[string]any) (any, error) {
	tid := flexStrID(arg["tmdbId"])
	if tid <= 0 {
		return nil, errors.New("tmdb_season_stills 缺少合法 tmdbId")
	}
	season := flexStrID(arg["seasonNumber"])
	if season < 0 {
		return nil, errors.New("tmdb_season_stills 缺少合法 seasonNumber")
	}
	force := boolOf(arg["force"])
	key := fmt.Sprintf("json:season_stills:%d:%d", tid, season)
	if !force {
		if c := tmdbDetailCache.get(key, seasonStillsTTL); c != nil {
			return c, nil
		}
	}
	d, err := b.tmdbDetailGet(fmt.Sprintf("/3/tv/%d/season/%d?language=%s", tid, season, tmdbLang))
	if err != nil {
		return nil, err
	}
	episodes := []map[string]any{}
	if arr, ok := d["episodes"].([]any); ok {
		for _, e := range arr {
			m, ok := e.(map[string]any)
			if !ok {
				continue
			}
			num := int64Of(m["episode_number"])
			if num <= 0 {
				continue
			}
			episodes = append(episodes, map[string]any{
				"episodeNumber": int(num),
				"still":         strOf(m["still_path"]),
				"name":          strOf(m["name"]),
				"overview":      strOf(m["overview"]),
			})
		}
	}
	sort.Slice(episodes, func(i, j int) bool {
		return int64Of(episodes[i]["episodeNumber"]) < int64Of(episodes[j]["episodeNumber"])
	})
	out := map[string]any{
		"tmdbId": tid, "seasonNumber": int(season), "episodes": episodes,
	}
	tmdbDetailCache.put(key, out)
	return out, nil
}

// handleTmdbRatingDetails 评分分布（镜像端点 /rating-details/{mt}/{id}，3 天缓存）。
func (b *Bridge) handleTmdbRatingDetails(arg map[string]any) (any, error) {
	id := flexStrID(arg["id"])
	mt := strings.TrimSpace(strOf(arg["mediaType"]))
	if mt != "movie" && mt != "tv" {
		return nil, errors.New("media_type 只支持 movie/tv：" + mt)
	}
	if id <= 0 {
		return nil, fmt.Errorf("id 非法：%d", id)
	}
	key := fmt.Sprintf("json:rating:%s:%d", mt, id)
	if c := tmdbDetailCache.get(key, ratingTTL); c != nil {
		return c, nil
	}
	// 镜像私有端点（直连 api.themoviedb.org 无此路由）
	if b.tmdbSecret() == "" {
		return nil, errors.New("当前镜像站点故障，请稍后尝试")
	}
	resp, err := mirrorDoTMDB(b, "/rating-details/"+mt+"/"+fmt.Sprint(id))
	if err != nil {
		return nil, err
	}
	var v map[string]any
	if json.Unmarshal(resp, &v) != nil {
		return nil, errors.New("TMDB 评分响应异常")
	}
	tmdbDetailCache.put(key, v)
	return v, nil
}

// mirrorDoTMDB 私有镜像端点直调（不走 tmdbGetPWQ 的直连降级——rating-details 仅镜像提供）。
func mirrorDoTMDB(b *Bridge, pathWithQuery string) ([]byte, error) {
	resp, err := mirror.Do(mirror.Request{
		Secret:        b.tmdbSecret(),
		Endpoints:     b.tmdbEndpoints(),
		Method:        http.MethodGet,
		PathWithQuery: pathWithQuery,
		Timeout:       10 * time.Second,
	})
	if err != nil {
		return nil, errors.New(publicError(err))
	}
	if resp.Status < 200 || resp.Status >= 300 {
		return nil, errors.New(publicError(fmt.Errorf("TMDB 数据获取失败（HTTP %d）", resp.Status)))
	}
	return resp.Body, nil
}
