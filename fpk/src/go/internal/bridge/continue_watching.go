// continue_watching.go —— 「继续观看」剧级改写（照桌面 lib.rs:814 get_continue_watching）。
//
// 背景：飞牛 GET /v/api/v1/play/list 返回的是**集/季级**条目（type=Episode，
// parent_guid = **季** guid）。前端卡片点进详情要传**剧级** guid 与 type=TV，
// 否则 DetailView 的 isSeries 判定失败（type=Episode 既不是 TvSeries 也不是 TV）
// → 剧集被当成电影渲染成「杂志风」单页（mved-detail），海报/选题/右栏全丢。
//
// 桌面 Rust 的做法（lib.rs:814 → history::enrich_series）：
//
//	① 补 parentGuid（camelCase 别名）；
//	② 逐条拉 /v/api/v1/item/{季guid} 拿 parent_guid（= 剧 guid）与竖版海报；
//	③ 把 Episode/Season 条目**改写成剧级**：guid=剧 guid、type="TV"；
//	   改写前把原始集 guid 存进 playGuid（卡片中间的播放按钮用它续播 ——
//	   play/info 对 TV/Season 会直接回「没有可播放的具体媒体」）。
//
// 网页端此前只在 Go case 注释里写了「剧级改写在网页端 api 层做」，前端一行没实现，
// 于是集条目原样透传 → 点卡片进详情进错版式（lc-2565 实证）。
// 这里补齐：改写放在 Go 侧（与桌面同层），前端拿到就是剧级形态，不用改。
package bridge

import (
	"strings"
	"sync"
)

const (
	// 富化网络请求上限与并发（照 Rust ENRICH_MAX_FETCHES / ENRICH_CONCURRENCY）。
	enrichMaxFetches  = 100
	enrichConcurrency = 6
)

// handleContinueWatching 拉 play/list 并做剧级改写。
func (b *Bridge) handleContinueWatching(fnGet func(string) (map[string]any, error)) (map[string]any, error) {
	v, err := fnGet("/v/api/v1/play/list")
	if err != nil {
		return nil, err
	}
	list, ok := v["data"].([]any)
	if !ok {
		return v, nil // 形状不符（上游改版）：原样返回，前端降级
	}

	// ① parent_guid → parentGuid（camelCase 别名，前端按这个键读）
	for _, raw := range list {
		it, ok := raw.(map[string]any)
		if !ok {
			continue
		}
		if s := cwStr(it, "parent_guid"); s != "" && cwStr(it, "parentGuid") == "" {
			it["parentGuid"] = s
		}
	}

	// ② enrich：拿每条待改写项所属**季**的 parent_guid（剧 guid）与竖版海报
	enrichSeries(list, fnGet)

	// ③ 改写成剧级：guid=剧 guid、type=TV；原始集 guid 落到 playGuid
	for _, raw := range list {
		it, ok := raw.(map[string]any)
		if !ok {
			continue
		}
		t := cwStr(it, "type")
		if t != "Episode" && t != "Season" {
			continue
		}
		series := cwStr(it, "seriesGuid")
		if series == "" {
			continue
		}
		if original := cwStr(it, "guid"); original != "" {
			it["playGuid"] = original
		}
		it["guid"] = series
		it["type"] = "TV"
	}
	return v, nil
}

// enrichSeries 为条目补 seriesGuid（剧 guid）与竖版海报。
// 待富化条件与 Rust 逐条对齐：type 属剧集族、有 parentGuid、尚无 seriesGuid。
func enrichSeries(list []any, fnGet func(string) (map[string]any, error)) {
	type target struct {
		it     map[string]any
		season string
	}
	var targets []target
	for _, raw := range list {
		it, ok := raw.(map[string]any)
		if !ok {
			continue
		}
		if cwStr(it, "seriesGuid") != "" {
			continue
		}
		parent := cwStr(it, "parentGuid")
		if parent == "" {
			continue
		}
		t := cwStr(it, "type")
		if !(strings.Contains(t, "Episode") || t == "TV" || t == "Season") {
			continue
		}
		targets = append(targets, target{it: it, season: parent})
	}
	if len(targets) == 0 {
		return
	}
	if len(targets) > enrichMaxFetches {
		targets = targets[:enrichMaxFetches]
	}

	// 并发拉取（信号量限 enrichConcurrency，照 Rust 分块并发语义）
	sem := make(chan struct{}, enrichConcurrency)
	var wg sync.WaitGroup
	for _, tg := range targets {
		wg.Add(1)
		sem <- struct{}{}
		go func(tg target) {
			defer wg.Done()
			defer func() { <-sem }()
			v, err := fnGet("/v/api/v1/item/" + tg.season)
			if err != nil {
				return
			}
			// [lc-1774 同款坑] 响应外壳 {code,data}：字段在 data 里，直接吃外壳读不到 parent_guid
			inner, ok := v["data"].(map[string]any)
			if !ok {
				inner = v
			}
			applyEnrich(tg.it, inner)
		}(tg)
	}
	wg.Wait()
}

// applyEnrich 把季条目的 parent_guid 与竖版海报贴到集条目上。
// 注意：继续观看卡片是 16:9 横图，飞牛 play/list 原生 item["poster"] 为单集横版剧照/视频截帧；
// 严禁用季的竖版海报覆盖非空的 item["poster"]（否则横卡会被竖版海报裁切变形）。
// 竖版海报单独存入 seriesPoster，仅当原 poster 为空时才兜底。
func applyEnrich(item map[string]any, season map[string]any) {
	if s := cwStr(season, "parent_guid", "parentGuid"); s != "" {
		item["seriesGuid"] = s
	}
	seasonPoster := pickImg(season["posters"])
	if seasonPoster == "" {
		seasonPoster = pickImg(season["poster"])
	}
	if seasonPoster != "" {
		item["seriesPoster"] = seasonPoster
		if cwStr(item, "poster") == "" {
			item["poster"] = seasonPoster
		}
	}
	// trim_id 形如 "tm1234-bg5678"：拆出 TMDB / Bangumi id（前端据此拉高清图）
	if trim := cwStr(season, "trim_id", "trimId"); trim != "" {
		if tm, bg := parseTrimIDs(trim); tm != "" && cwStr(item, "tmdbId") == "" {
			item["tmdbId"] = tm
		} else if bg != "" && cwStr(item, "bgmId") == "" {
			item["bgmId"] = bg
		}
	}
}

// strOf 取第一个非空字符串字段（照 Rust history::str_of）。
func cwStr(v map[string]any, keys ...string) string {
	for _, k := range keys {
		if s, ok := v[k].(string); ok && strings.TrimSpace(s) != "" {
			return s
		}
	}
	return ""
}

// pickImg 从图片字段取值：数组取第一项，元素可以是字符串或 {file_path/url/path/...}。
// 照 Rust history::pick_img。
func pickImg(v any) string {
	extract := func(x any) string {
		if s, ok := x.(string); ok {
			return s
		}
		if m, ok := x.(map[string]any); ok {
			for _, k := range []string{"file_path", "url", "path", "image", "src"} {
				if s, ok := m[k].(string); ok && s != "" {
					return s
				}
			}
		}
		return ""
	}
	switch val := v.(type) {
	case []any:
		if len(val) > 0 {
			return extract(val[0])
		}
		return ""
	case nil:
		return ""
	default:
		return extract(val)
	}
}

// parseTrimIDs 拆 trim_id（"tm1234-bg5678" 形态）为 (tmdbId, bgmId)。
// 照 Rust history::parse_trim_ids 的容错：缺哪段就返回空串。
func parseTrimIDs(trim string) (string, string) {
	var tm, bg string
	for _, part := range strings.FieldsFunc(trim, func(r rune) bool { return r == '-' || r == '_' || r == ',' }) {
		lower := strings.ToLower(strings.TrimSpace(part))
		switch {
		case strings.HasPrefix(lower, "tm") && tm == "":
			tm = strings.TrimPrefix(lower, "tm")
		case strings.HasPrefix(lower, "bg") && bg == "":
			bg = strings.TrimPrefix(lower, "bg")
		}
	}
	return tm, bg
}
