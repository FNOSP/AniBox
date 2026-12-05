// Package bridge —— tmdbshow.go：剧集信息卡完整数据（tmdb:show / tmdb:season-episodes）。
// 忠实移植桌面版 tmdbSync.js 的 fetchShowDetails + normalizeShow + resolveShowId/tmdbSearchBest
// （append_to_response 聚合 + include_image_language + 长标题递进搜索 + 年份就近择优）。
package bridge

import (
	"crypto/md5"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"
)

// logf bridge 包日志（落 fntvplus.log，管理页「实时日志」可见）。
func logf(format string, args ...any) {
	log.Printf("[fntv-bridge] "+format, args...)
}

/* ===== 前端字段兼容类型 ===== */

// flexInt64 兼容「数字 或 数字字符串」。
//
// 由来（网页端「剧集信息：标题为空」的真因）：渲染层 extractTmdbId() 返回的是 **string**
// （如 "66732"），桌面版主进程 resolveShowId 用 /^\d+$/ 正则接受数字字符串；而本文件原先
// 用 `TmdbID int64` 接收 → JSON 反序列化报 "cannot unmarshal string into int64"，
// 该错误又被 `_ = json.NewDecoder(...).Decode(&req)` 直接丢弃 → tmdbId 静默变成 0
// → 只能退回「按标题搜索」，而季页（二级详情页）拿到的季对象往往没有独立标题
// → resolveShowID 返回 "标题为空"。桌面版从不报这个错，正因它接受字符串型 id。
//
// 注意：必须**宽容解析（不返回 error）**。encoding/json 在 object 内遇到字段级类型错误时
// 会记录错误并继续，但任何返回 error 的自定义 UnmarshalJSON 都可能让调用方整体放弃该请求体；
// 这里只把它归零，绝不因此丢掉同结构体的 title / seasonNumber 等关键字段。
type flexInt64 int64

func (f *flexInt64) UnmarshalJSON(b []byte) error {
	s := strings.TrimSpace(string(b))
	if len(s) >= 2 && (s[0] == '"' || s[0] == '\'') && s[len(s)-1] == s[0] {
		s = strings.TrimSpace(s[1 : len(s)-1]) // 引号内可能还带空格：" 66732 "
	}
	if s == "" || s == "null" || s == "undefined" {
		*f = 0
		return nil
	}
	if n, err := strconv.ParseInt(s, 10, 64); err == nil {
		*f = flexInt64(n)
		return nil
	}
	// 浮点写法（123.0）也接受
	if fl, err := strconv.ParseFloat(s, 64); err == nil {
		*f = flexInt64(int64(fl))
	}
	return nil
}

func (f flexInt64) Int64() int64 { return int64(f) }

/* ===== JSON 访问小工具 ===== */

func jArr(v any) []any {
	if a, ok := v.([]any); ok {
		return a
	}
	return nil
}
func jMap(v any) map[string]any {
	if m, ok := v.(map[string]any); ok {
		return m
	}
	return nil
}
func jStr(m map[string]any, k string) string {
	if m == nil {
		return ""
	}
	if s, ok := m[k].(string); ok {
		return s
	}
	return ""
}
func jNum(m map[string]any, k string) float64 {
	if m == nil {
		return 0
	}
	if f, ok := m[k].(float64); ok {
		return f
	}
	return 0
}
func jBool(m map[string]any, k string) bool {
	if m == nil {
		return false
	}
	if b, ok := m[k].(bool); ok {
		return b
	}
	return false
}

// namesOf 取数组元素指定字段（去重、去空白），默认 name。
func namesOf(list []any, field string) []string {
	if field == "" {
		field = "name"
	}
	seen := map[string]bool{}
	out := []string{}
	for _, it := range list {
		m := jMap(it)
		v := jStr(m, field)
		v = strings.TrimSpace(v)
		if v != "" && !seen[v] {
			seen[v] = true
			out = append(out, v)
		}
	}
	return out
}

// yearOfAny 取日期字符串前 4 位年份。
func yearOfAny(date any) string {
	s, _ := date.(string)
	if len(s) >= 4 {
		return s[:4]
	}
	return ""
}

/* ===== 搜索：长标题递进候选 + 年份就近 ===== */

var seasonSuffixRe = regexp.MustCompile(`(?i)\s*(第\s*[0-9一二三四五六七八九十百]+\s*季|season\s*\d{1,3}|s\s*\d{1,3})\s*$`)

// normPunct 全角标点归一化（与桌面版一致）。
func normPunct(s string) string {
	rep := strings.NewReplacer(
		"，", ",", "、", ",", "；", ";", "：", ":", "！", "!", "？", "?",
		"—", "-", "…", "...", "・", "·", "･", "·", "　", " ",
	)
	return rep.Replace(s)
}

// buildRelaxedTitles 长描述性中文标题的递进缩短候选。
func buildRelaxedTitles(title string) []string {
	out := []string{}
	segs := []string{}
	for _, s := range regexp.MustCompile(`[，,、；;：:！!？?。.\s…—\-]`).Split(title, -1) {
		if t := strings.TrimSpace(s); t != "" {
			segs = append(segs, t)
		}
	}
	if len(segs) > 1 {
		out = append(out, segs[0])
		if len(segs) >= 2 && len([]rune(segs[0]))+len([]rune(segs[1])) <= 20 {
			out = append(out, segs[0]+segs[1])
		}
	}
	runeTitle := []rune(title)
	for _, n := range []int{16, 12, 8} {
		if len(runeTitle) > n {
			out = append(out, string(runeTitle[:n]))
		}
	}
	return out
}

// tmdbSearchBest 候选查询逐个搜索（带年份 → 无年份），命中后取年份差最小的结果。
func (b *Bridge) tmdbSearchBest(mt, title, year string) (int64, error) {
	doSearch := func(q, y string) []any {
		qq := url.Values{}
		qq.Set("language", "zh-CN")
		qq.Set("query", q)
		qq.Set("page", "1")
		if y != "" {
			if mt == "movie" {
				qq.Set("year", y)
			} else {
				qq.Set("first_air_date_year", y)
			}
		}
		_, out, err := b.tmdbGetPWQ("/3/search/" + mt + "?" + qq.Encode())
		if err != nil || out == nil {
			return nil
		}
		return jArr(out["results"])
	}
	tryQuery := func(q string) []any {
		a := doSearch(q, year)
		if len(a) > 0 {
			return a
		}
		return doSearch(q, "")
	}
	queries := []string{}
	norm := normPunct(title)
	if norm != title {
		queries = append(queries, norm)
	}
	queries = append(queries, title)
	for _, q := range buildRelaxedTitles(title) {
		if q != title && q != norm {
			found := false
			for _, exist := range queries {
				if exist == q {
					found = true
					break
				}
			}
			if !found {
				queries = append(queries, q)
			}
		}
	}
	var all []any
	for _, q := range queries {
		r := tryQuery(q)
		if len(r) > 0 {
			all = r
			break
		}
	}
	if len(all) == 0 {
		return 0, fmt.Errorf("TMDB 搜索无果: %s", title)
	}
	yearNum := 0
	_, _ = fmt.Sscanf(year, "%d", &yearNum)
	yearGap := func(m map[string]any) int {
		if yearNum == 0 {
			return 0
		}
		rd := jStr(m, "release_date")
		if mt != "movie" {
			rd = jStr(m, "first_air_date")
		}
		ry := 0
		if len(rd) >= 4 {
			_, _ = fmt.Sscanf(rd[:4], "%d", &ry)
		}
		if ry == 0 {
			return 4
		}
		g := ry - yearNum
		if g < 0 {
			g = -g
		}
		return g
	}
	best := jMap(all[0])
	bestGap := yearGap(best)
	for _, raw := range all {
		m := jMap(raw)
		if m == nil {
			continue
		}
		if g := yearGap(m); g < bestGap {
			bestGap = g
			best = m
		}
	}
	if best == nil || jNum(best, "id") <= 0 {
		return 0, fmt.Errorf("TMDB 搜索无有效结果")
	}
	return int64(jNum(best, "id")), nil
}

// resolveShowID tmdbId 直取；否则去季号后缀走递进搜索。
/* [lc-2575] anchorToTmdbID：把飞牛条目的 trim_id / imdb_id 换算成 TMDB id。
   飞牛刮削结果里常见三种 trim_id 形态（见桌面 resolve_tmdb_id 的类型注释）：
     · `tm63578`     → 直接是 TMDB id
     · `tt43691408`  → IMDb id，需要 /3/find 反查
     · `bg456080`    → Bangumi id，TMDB 侧无对应，换算不出（返回 0）
   另有纯数字（老口径当 TMDB id）。任一锚点成功即返回；全部失败返回 0，
   由调用方回落标题搜索（保持原行为）。 */
func (b *Bridge) anchorToTmdbID(trimID, imdbID, mt string) int64 {
	trim := strings.ToLower(strings.TrimSpace(trimID))
	imdb := strings.TrimSpace(imdbID)

	// 1) trim_id = tmNNN / 纯数字 → 直接是 TMDB id
	if strings.HasPrefix(trim, "tm") {
		if n, err := strconv.ParseInt(trim[2:], 10, 64); err == nil && n > 0 {
			return n
		}
	} else if trim != "" && !strings.HasPrefix(trim, "tt") && !strings.HasPrefix(trim, "bg") {
		if n, err := strconv.ParseInt(trim, 10, 64); err == nil && n > 0 {
			return n
		}
	}

	// 2) trim_id = ttNNN（且没单独给 imdb_id）→ 当作 IMDb id
	if imdb == "" && strings.HasPrefix(trim, "tt") {
		imdb = trim
	}

	// 3) IMDb → TMDB 反查
	if imdb != "" {
		st, raw, err := b.tmdbGetPWQ("/3/find/" + imdb + "?language=zh-CN&external_source=imdb_id")
		if err != nil {
			logf("[tmdb] imdb 反查失败 (%s): %v", imdb, err)
			return 0
		}
		if st < 200 || st >= 300 || raw == nil {
			logf("[tmdb] imdb 反查异常 (%s): status=%d", imdb, st)
			return 0
		}
		key := "tv_results"
		if mt == "movie" {
			key = "movie_results"
		}
		if arr, ok := raw[key].([]any); ok && len(arr) > 0 {
			if m, ok := arr[0].(map[string]any); ok {
				if id := int64Of(m["id"]); id > 0 {
					logf("[tmdb] imdb 反查命中 (%s → %s/%d)", imdb, key, id)
					return id
				}
			}
		}
		logf("[tmdb] imdb 反查无结果 (%s, %s)", imdb, key)
	}
	return 0
}

func (b *Bridge) resolveShowID(mt string, tmdbID int64, title, year string) (int64, error) {
	if tmdbID > 0 {
		return tmdbID, nil
	}
	title = strings.TrimSpace(title)
	title = seasonSuffixRe.ReplaceAllString(title, "")
	if title == "" {
		// 错误信息必须自带诊断信息：用户只看到「标题为空」四个字时无从判断是
		// 「元数据没有 tmdbId」还是「tmdbId 传了但后端没吃下」。带上 mediaType 便于定位。
		return 0, fmt.Errorf("缺少标题且无 TMDB id（mediaType=%s）——季页元数据通常不带标题，"+
			"请确认该剧在飞牛刮削时已写入 TMDB 编号", mt)
	}
	return b.tmdbSearchBest(mt, title, year)
}

/* ===== normalizeShow 完整形状移植 ===== */

// crewByJob 按 CREW_JOBS 别名组筛主创（去重，保序）。
func crewByJob(crew []any, jobs []string) []string {
	want := map[string]bool{}
	for _, j := range jobs {
		j = strings.TrimSpace(j)
		if j != "" {
			want[j] = true
		}
	}
	if len(want) == 0 {
		return []string{}
	}
	seen := map[string]bool{}
	out := []string{}
	for _, raw := range crew {
		c := jMap(raw)
		if c == nil {
			continue
		}
		name := jStr(c, "name")
		if name == "" || seen[name] {
			continue
		}
		hit := false
		if j := jStr(c, "job"); want[strings.TrimSpace(j)] {
			hit = true
		}
		if !hit {
			for _, r := range jArr(c["jobs"]) {
				if j, ok := r.(string); ok && want[strings.TrimSpace(j)] {
					hit = true
					break
				}
			}
		}
		if hit {
			seen[name] = true
			out = append(out, name)
		}
	}
	return out
}

// epBrief 播放条目摘要（上一集/下一集）。
func epBrief(e any) any {
	m := jMap(e)
	if m == nil || jNum(m, "id") == 0 {
		return nil
	}
	return map[string]any{
		"seasonNumber":  int64(jNum(m, "season_number")),
		"episodeNumber": int64(jNum(m, "episode_number")),
		"name":          jStr(m, "name"),
		"airDate":       jStr(m, "air_date"),
		"overview":      jStr(m, "overview"),
		"runtime":       int64(jNum(m, "runtime")),
		"voteAverage":   jNum(m, "vote_average"),
		"stillPath":     jStr(m, "still_path"),
	}
}

var crewJobs = map[string][]string{
	"director": {"Director", "Series Director", "Co-Director", "Assistant Director", "Episode Director"},
	"writer":   {"Writer", "Screenplay", "Story", "Original Story", "Series Composition", "Scenario Writer", "Script Editor", "Novel", "Comic Book", "Head Writer", "Storyboard"},
	"composer": {"Original Music Composer", "Music Director", "Music Producer", "Music", "Theme Song Performance", "Sound Director"},
	"producer": {"Producer", "Executive Producer", "Co-Producer", "Co-Executive Producer", "Line Producer", "Supervising Producer", "Animation Producer", "Production Supervisor", "Associate Producer"},
	"designer": {"Character Designer", "Chief Animation Director", "Animation Director", "Color Designer", "Art Direction", "Production Design", "Art Department Coordinator", "Background Designer", "Set Decoration", "Costume Design", "VFX Supervisor", "3D Director", "CGI Director"},
}

/* [lc-2681] pickHeroPath：1:1 对齐桌面 Rust tmdb.rs::pick_hero_path。
   严格取 TMDB 首张图片（顶层主图 backdrop_path/poster_path 优先，缺失则取 images 列表首张），
   确保首页轮播、详情页与艺术图列表首张完全一致。 */
func pickHeroPath(d map[string]any, listKey, singleKey string) string {
	if p := strings.TrimSpace(jStr(d, singleKey)); p != "" {
		return p
	}
	for _, raw := range jArr(jMap(d["images"])[listKey]) {
		if m := jMap(raw); m != nil {
			if p := strings.TrimSpace(jStr(m, "file_path")); p != "" {
				return p
			}
		}
	}
	return ""
}

/* [lc-2681] buildImagePool：1:1 对齐桌面 Rust tmdb.rs::build_image_pool。
   以默认首图 primary 置顶，保留 TMDB 原始顺序去重不漏图；minWidth>0 时过滤小图。 */
func buildImagePool(d map[string]any, listKey, primary string, minWidth int) []string {
	out := []string{}
	seen := map[string]bool{}
	if p0 := strings.TrimSpace(primary); p0 != "" {
		seen[p0] = true
		out = append(out, p0)
	}
	for _, raw := range jArr(jMap(d["images"])[listKey]) {
		m := jMap(raw)
		if m == nil {
			continue
		}
		p := strings.TrimSpace(jStr(m, "file_path"))
		if p == "" || seen[p] {
			continue
		}
		if minWidth > 0 {
			if w := int(jNum(m, "width")); w > 0 && w < minWidth {
				continue
			}
		}
		seen[p] = true
		out = append(out, p)
	}
	return out
}

/* [lc-2681] pickTitleLogos：1:1 对齐桌面 Rust tmdb.rs::pick_title_logos。
   排序口径：中文优先 → 面积降序 → vote_average 降序；同时保留一张不同语种的 alt 供浅色主题兜底。 */
func pickTitleLogos(d map[string]any) (string, string) {
	type item struct {
		isZh bool
		area int
		vote float64
		path string
	}
	arr := jArr(jMap(d["images"])["logos"])
	ranked := make([]item, 0, len(arr))
	for _, raw := range arr {
		m := jMap(raw)
		if m == nil {
			continue
		}
		p := strings.TrimSpace(jStr(m, "file_path"))
		if p == "" {
			continue
		}
		lang := strings.TrimSpace(jStr(m, "iso_639_1"))
		w := int(jNum(m, "width"))
		h := int(jNum(m, "height"))
		ranked = append(ranked, item{
			isZh: lang == "zh",
			area: w * h,
			vote: jNum(m, "vote_average"),
			path: p,
		})
	}
	sort.SliceStable(ranked, func(a, b int) bool {
		if ranked[a].isZh != ranked[b].isZh {
			return ranked[a].isZh
		}
		if ranked[a].area != ranked[b].area {
			return ranked[a].area > ranked[b].area
		}
		return ranked[a].vote > ranked[b].vote
	})
	if len(ranked) == 0 {
		return "", ""
	}
	primary := ranked[0].path
	primaryIsZh := ranked[0].isZh
	alt := ""
	for _, it := range ranked[1:] {
		if it.isZh != primaryIsZh {
			alt = it.path
			break
		}
	}
	return primary, alt
}

/* [lc-2681] airedEpisodes：1:1 对齐桌面 Rust tmdb.rs::aired_episodes。
   按 last_episode_to_air 累加前面各正季（season_number>=1）episode_count + 最新集号。 */
func airedEpisodes(d map[string]any) int64 {
	last := jMap(d["last_episode_to_air"])
	if last == nil {
		return 0
	}
	lastSeason := int64(jNum(last, "season_number"))
	lastEp := int64(jNum(last, "episode_number"))
	if lastSeason <= 0 || lastEp <= 0 {
		return 0
	}
	var before int64
	for _, raw := range jArr(d["seasons"]) {
		s := jMap(raw)
		if s == nil {
			continue
		}
		n := int64(jNum(s, "season_number"))
		if n <= 0 || n >= lastSeason {
			continue
		}
		before += int64(jNum(s, "episode_count"))
	}
	return before + lastEp
}

/* [lc-2681] rankStills4K：1:1 对齐桌面 Rust tmdb.rs（width>=3840 面积降序前 6 张）。 */
func rankStills4K(d map[string]any) []string {
	type item struct {
		area int
		path string
	}
	arr := jArr(jMap(d["images"])["backdrops"])
	items := make([]item, 0)
	for _, raw := range arr {
		m := jMap(raw)
		if m == nil {
			continue
		}
		p := strings.TrimSpace(jStr(m, "file_path"))
		w := int(jNum(m, "width"))
		h := int(jNum(m, "height"))
		if p == "" || w < 3840 {
			continue
		}
		items = append(items, item{area: w * h, path: p})
	}
	sort.SliceStable(items, func(a, b int) bool { return items[a].area > items[b].area })
	if len(items) > 6 {
		items = items[:6]
	}
	out := make([]string, 0, len(items))
	for _, it := range items {
		out = append(out, it.path)
	}
	return out
}

/* [lc-2578] rankLogoPaths：images.logos → `[{path, lang}]`。
   桌面 Rust tmdb.rs:1520-1549 的排序规则：**zh 优先**，其次面积降序。
   lang 供前端做中文优先标记（ArtworkRole=logo 的 title 提示）。 */
func rankLogoPaths(images map[string]any, limit int) []map[string]any {
	arr := jArr(images["logos"])
	type item struct {
		zh   bool
		area int
		path string
		lang string
	}
	items := make([]item, 0, len(arr))
	for _, raw := range arr {
		m := jMap(raw)
		if m == nil {
			continue
		}
		p := jStr(m, "file_path")
		if p == "" {
			continue
		}
		lang := jStr(m, "iso_639_1")
		w := int(jNum(m, "width"))
		h := int(jNum(m, "height"))
		items = append(items, item{zh: lang == "zh", area: w * h, path: p, lang: lang})
	}
	sort.SliceStable(items, func(a, b int) bool {
		if items[a].zh != items[b].zh {
			return items[a].zh // zh 排前面
		}
		return items[a].area > items[b].area
	})
	if limit > 0 && len(items) > limit {
		items = items[:limit]
	}
	out := make([]map[string]any, 0, len(items))
	for _, it := range items {
		out = append(out, map[string]any{"path": it.path, "lang": it.lang})
	}
	return out
}

// normalizeShow 归一化详情 + append_to_response 各子响应（完整字段形状与桌面版一致）。
func normalizeShow(d map[string]any, mt string, id int64, season any) map[string]any {
	titleKey, origKey := "name", "original_name"
	if mt == "movie" {
		titleKey, origKey = "title", "original_title"
	}
	title := firstNonEmpty(jStr(d, titleKey), jStr(d, origKey))
	original := jStr(d, origKey)
	airDate := jStr(d, "first_air_date")
	if mt == "movie" {
		airDate = jStr(d, "release_date")
	}
	agg := jMap(d["aggregate_credits"])
	credits := jMap(d["credits"])
	crew := jArr(credits["crew"])
	if len(crew) == 0 {
		crew = jArr(agg["crew"])
	}
	castRaw := jArr(agg["cast"])
	if len(castRaw) == 0 {
		castRaw = jArr(credits["cast"])
	}
	if len(castRaw) > 20 {
		castRaw = castRaw[:20]
	}
	cast := []map[string]any{}
	for _, raw := range castRaw {
		c := jMap(raw)
		character := jStr(c, "character")
		if character == "" {
			if roles := jArr(c["roles"]); len(roles) > 0 {
				if r0 := jMap(roles[0]); r0 != nil {
					character = jStr(r0, "character")
				}
			}
		}
		order := jNum(c, "order")
		cast = append(cast, map[string]any{
			"id": int64(jNum(c, "id")),
			"name": jStr(c, "name"), "character": character,
			"profile": jStr(c, "profile_path"), "order": order,
		})
	}
	for i := 1; i < len(cast); i++ {
		for j := i; j > 0 && jNum(cast[j], "order") < jNum(cast[j-1], "order"); j-- {
			cast[j], cast[j-1] = cast[j-1], cast[j]
		}
	}
	runtimes := []float64{}
	for _, r := range jArr(d["episode_run_time"]) {
		if f, ok := r.(float64); ok && f > 0 {
			runtimes = append(runtimes, f)
		}
	}
	if len(runtimes) == 0 && mt == "movie" && jNum(d, "runtime") > 0 {
		runtimes = append(runtimes, jNum(d, "runtime"))
	}
	runtimeAvg := 0
	if len(runtimes) > 0 {
		sum := 0.0
		for _, r := range runtimes {
			sum += r
		}
		runtimeAvg = int(sum/float64(len(runtimes)) + 0.5)
	}
	certification := ""
	certifications := []map[string]any{}
	if mt == "tv" {
		cr := jArr(jMap(d["content_ratings"])["results"])
		for _, raw := range cr {
			m := jMap(raw)
			region := jStr(m, "iso_3166_1")
			rating := jStr(m, "rating")
			if certification == "" && (region == "US" || len(cr) > 0 && false) {
				certification = rating
			}
			if region != "" && rating != "" {
				certifications = append(certifications, map[string]any{"region": region, "rating": rating})
			}
		}
		// US 优先，缺失取第一个
		for _, raw := range cr {
			m := jMap(raw)
			if jStr(m, "iso_3166_1") == "US" {
				certification = jStr(m, "rating")
				break
			}
		}
	} else {
		rd := jArr(jMap(d["release_dates"])["results"])
		for _, raw := range rd {
			m := jMap(raw)
			region := jStr(m, "iso_3166_1")
			for _, dr := range jArr(m["release_dates"]) {
				dm := jMap(dr)
				c := jStr(dm, "certification")
				if certification == "" && region == "US" {
					certification = c
				}
				if region != "" && c != "" {
					certifications = append(certifications, map[string]any{"region": region, "rating": c})
				}
			}
		}
	}
	backdropPath := jStr(d, "backdrop_path")
	/* [lc-2681] 1:1 对齐桌面 Rust tmdb.rs：
	   · heroBackdrop / heroPoster 严格取 TMDB 默认首图（顶层主图优先，缺失取 images 首张）；
	   · backdrops 与 imagePools 均把默认首图置顶首位，保留 TMDB 原序去重；
	   · titleLogo / titleLogoAlt 中文优先 + 面积/票数降序，另存异语种兜底浅色主题。 */
	heroBackdrop := pickHeroPath(d, "backdrops", "backdrop_path")
	heroPoster := pickHeroPath(d, "posters", "poster_path")
	backdrops := buildImagePool(d, "backdrops", heroBackdrop, 400)
	titleLogo, titleLogoAlt := pickTitleLogos(d)
	stills4k := rankStills4K(d)
	imagePools := map[string]any{
		"artPool":    buildImagePool(d, "backdrops", heroBackdrop, 0),
		"posterPool": buildImagePool(d, "posters", heroPoster, 0),
		"logoPool":   rankLogoPaths(jMap(d["images"]), 30),
	}
	airedEp := int64(0)
	if mt == "tv" {
		airedEp = airedEpisodes(d)
	}
	originCountry := ""
	if oc := jArr(d["origin_country"]); len(oc) > 0 {
		if s, ok := oc[0].(string); ok {
			originCountry = s
		}
	}
	recRaw := jArr(jMap(d["recommendations"])["results"])
	recommendations := []map[string]any{}
	for _, raw := range recRaw {
		m := jMap(raw)
		if m == nil {
			continue
		}
		t := firstNonEmpty(jStr(m, "name"), jStr(m, "original_name"))
		if mt == "movie" {
			t = firstNonEmpty(jStr(m, "title"), jStr(m, "original_title"))
		}
		rid := int64(jNum(m, "id"))
		if rid > 0 && t != "" {
			recommendations = append(recommendations, map[string]any{
				"tmdbId":   rid,
				"title":    t,
				"year":     yearOfAny(firstNonEmpty(jStr(m, "release_date"), jStr(m, "first_air_date"))),
				"poster":   jStr(m, "poster_path"),
				"backdrop": jStr(m, "backdrop_path"),
				"rating":   jNum(m, "vote_average"),
				"url":      fmt.Sprintf("https://www.themoviedb.org/%s/%d", mt, rid),
			})
		}
		if len(recommendations) >= 8 {
			break
		}
	}
	vids := jArr(jMap(d["videos"])["results"])
	trailerKey, trailerName := "", ""
	for _, raw := range vids {
		v := jMap(raw)
		if jStr(v, "site") != "YouTube" {
			continue
		}
		if jStr(v, "type") == "Trailer" || trailerKey == "" {
			trailerKey = jStr(v, "key")
			trailerName = jStr(v, "name")
			if jStr(v, "type") == "Trailer" {
				break
			}
		}
	}
	altRaw := jArr(jMap(d["alternative_titles"])["results"])
	if mt == "movie" {
		altRaw = jArr(jMap(d["alternative_titles"])["titles"])
	}
	aliases := []string{}
	for _, a := range namesOf(altRaw, "title") {
		if a != title && a != original {
			aliases = append(aliases, a)
			if len(aliases) >= 8 {
				break
			}
		}
	}
	wp := jMap(d["watch/providers"])
	wpResults := jMap(wp["results"])
	provSeen := map[string]bool{}
	providers := []string{}
	for _, region := range []string{"CN", "HK", "TW", "JP", "KR", "US"} {
		flatrate := jArr(jMap(wpResults[region])["flatrate"])
		for _, n := range namesOf(flatrate, "provider_name") {
			if strings.HasSuffix(strings.ToLower(n), " with ads") {
				continue
			}
			if !provSeen[n] {
				provSeen[n] = true
				providers = append(providers, n)
			}
		}
	}
	kwRaw := jArr(jMap(d["keywords"])["results"])
	if mt == "movie" {
		kwRaw = jArr(jMap(d["keywords"])["keywords"])
	}
	keywords := namesOf(kwRaw, "name")
	if len(keywords) > 16 {
		keywords = keywords[:16]
	}
	countries := namesOf(jArr(d["production_countries"]), "name")
	if len(countries) > 6 {
		countries = countries[:6]
	}
	countryCodes := []string{}
	for _, raw := range jArr(d["origin_country"]) {
		if s, ok := raw.(string); ok && s != "" {
			countryCodes = append(countryCodes, s)
		}
	}
	languages := []string{}
	languageCodes := []string{}
	for _, raw := range jArr(d["spoken_languages"]) {
		l := jMap(raw)
		if en := firstNonEmpty(jStr(l, "english_name"), jStr(l, "name")); en != "" && len(languages) < 8 {
			languages = append(languages, en)
		}
		if iso := jStr(l, "iso_639_1"); iso != "" && len(languageCodes) < 8 {
			languageCodes = append(languageCodes, iso)
		}
	}
	createdBy := namesOf(jArr(d["created_by"]), "name")
	if len(createdBy) > 6 {
		createdBy = createdBy[:6]
	}
	extIDs := jMap(d["external_ids"])
	imdb := firstNonEmpty(jStr(extIDs, "imdb_id"), jStr(d, "imdb_id"))
	tvdb := jStr(extIDs, "tvdb_id")
	if tvdb != "" {
		tvdb = fmt.Sprintf("%v", stripQuotes(tvdb))
	}
	runtimeMin, runtimeMax := 0, 0
	if len(runtimes) > 0 {
		runtimeMin = int(runtimes[0])
		runtimeMax = int(runtimes[0])
		for _, r := range runtimes {
			if int(r) < runtimeMin {
				runtimeMin = int(r)
			}
			if int(r) > runtimeMax {
				runtimeMax = int(r)
			}
		}
	}
	return map[string]any{
		"tmdbId": id, "mediaType": mt,
		"url":   fmt.Sprintf("https://www.themoviedb.org/%s/%d", mt, id),
		"title": title, "originalTitle": original,
		"tagline": jStr(d, "tagline"), "overview": jStr(d, "overview"),
		"year": yearOfAny(airDate), "airDate": airDate,
		"lastAirDate": jStr(d, "last_air_date"), "status": jStr(d, "status"),
		"inProduction": jBool(d, "in_production"),
		"seasons":      int64(jNum(d, "number_of_seasons")), "episodes": int64(jNum(d, "number_of_episodes")),
		"airedEpisodes": airedEp,
		"runtimeAvg": runtimeAvg, "runtimeMin": runtimeMin, "runtimeMax": runtimeMax,
		"genres":   namesOf(jArr(d["genres"]), "name"),
		"showType": jStr(d, "type"), "originCountry": originCountry, "originalLanguage": jStr(d, "original_language"),
		"countries": countries, "countryCodes": countryCodes, "languages": languages,
		"networks":  namesOf(jArr(d["networks"]), "name"),
		"companies": capSlice(namesOf(jArr(d["production_companies"]), "name"), 8),
		"createdBy": capSlice(createdBy, 6),
		"directors": capSlice(crewByJob(crew, crewJobs["director"]), 6),
		"writers":   capSlice(crewByJob(crew, crewJobs["writer"]), 8),
		"composers": capSlice(crewByJob(crew, crewJobs["composer"]), 4),
		"producers": capSlice(crewByJob(crew, crewJobs["producer"]), 6),
		"designers": capSlice(crewByJob(crew, crewJobs["designer"]), 6),
		"cast":      cast,
		"rating":    jNum(d, "vote_average"), "votes": int64(jNum(d, "vote_count")),
		"popularity":    jNum(d, "popularity"),
		"certification": certification, "certifications": certifications,
		"languageCodes": languageCodes, "homepage": jStr(d, "homepage"),
		"externalIds": map[string]any{
			"imdb":      imdb,
			"tvdb":      tvdb,
			"wikidata":  jStr(extIDs, "wikidata_id"),
			"instagram": jStr(extIDs, "instagram_id"),
			"twitter":   jStr(extIDs, "twitter_id"),
			"facebook":  jStr(extIDs, "facebook_id"),
		},
		"trailerKey": trailerKey, "trailerName": trailerName,
		"posterPath": jStr(d, "poster_path"), "backdropPath": backdropPath,
		"heroBackdrop": heroBackdrop, "heroPoster": heroPoster,
		"titleLogo": titleLogo, "titleLogoAlt": titleLogoAlt,
		"stills4k": stills4k,
		"backdrops": backdrops, "keywords": keywords, "aliases": aliases,
		/* [lc-2578/lc-2681] 艺术图候选池（默认首图置顶，与首页轮播/详情页严格对齐） */
		"imagePools": imagePools,
		"providers":       capSlice(providers, 8),
		"recommendations": recommendations,
		"lastEpisode":     epBrief(d["last_episode_to_air"]),
		"nextEpisode":     epBrief(d["next_episode_to_air"]),
		"season":          season,
	}
}

func stripQuotes(v any) string {
	if s, ok := v.(string); ok {
		return strings.Trim(s, `"`)
	}
	return fmt.Sprintf("%v", v)
}

func capSlice(in []string, n int) []string {
	if len(in) > n {
		return in[:n]
	}
	return in
}

// normalizeSeason 季摘要。
func normalizeSeason(s map[string]any, seasonNumber int64) any {
	if s == nil || jNum(s, "id") == 0 {
		return nil
	}
	epCount := len(jArr(s["episodes"]))
	if epCount == 0 {
		epCount = int(jNum(s, "episode_count"))
	}
	return map[string]any{
		"seasonNumber": seasonNumber,
		"name":         jStr(s, "name"),
		"overview":     jStr(s, "overview"),
		"airDate":      jStr(s, "air_date"),
		"episodeCount": epCount,
		"posterPath":   jStr(s, "poster_path"),
		"voteAverage":  jNum(s, "vote_average"),
		"voteCount":    int64(jNum(s, "vote_count")),
	}
}

/* ===== Handler：tmdb:show 完整聚合 ===== */

/* ===== 磁盘持久化缓存 [v0.62.0] =====
 * 对齐桌面版 lc-926：详情/分集首次拉取后落盘（config 同目录 tmdb-cache/），之后一律读缓存；
 * 只有请求带 force=true（卡片「刷新」按钮）才重拉。TMDB 内容基本静态 → 缓存永久有效
 * （桌面版 TTL 10 年等效）。失败结果不落盘。缓存键含媒体类型/ID(或标题哈希)/季号。 */

// v2：[lc-2681] 对齐桌面 json:show:v2 —— 补齐 zh/ja/ko 图片语种、heroBackdrop/heroPoster/titleLogo/airedEpisodes
// [v3] 补齐 recommendations 的 poster / backdrop / rating 字段，淘汰旧版缺图缓存
const tmdbCacheVer = "v3"

func (b *Bridge) tmdbCachePath(kind string, keyParts ...string) string {
	base := b.cfg.Dir()
	if base == "" {
		return ""
	}
	sum := md5.Sum([]byte(strings.Join(keyParts, "|")))
	dir := filepath.Join(base, "tmdb-cache")
	_ = os.MkdirAll(dir, 0o755)
	return filepath.Join(dir, kind+"_"+tmdbCacheVer+"_"+hex.EncodeToString(sum[:10])+".json")
}

func tmdbCacheRead(path string) (map[string]any, bool) {
	if path == "" {
		return nil, false
	}
	data, err := os.ReadFile(path)
	if err != nil || len(data) < 8 {
		return nil, false
	}
	var out map[string]any
	if json.Unmarshal(data, &out) != nil || out["data"] == nil {
		return nil, false
	}
	return out, true
}

func tmdbCacheWrite(path string, payload map[string]any) {
	if path == "" {
		return
	}
	data, err := json.Marshal(payload)
	if err != nil {
		return
	}
	tmp := path + ".tmp"
	if os.WriteFile(tmp, data, 0o644) == nil {
		_ = os.Rename(tmp, path)
	}
}

// tmdbFetchMulti [v1.2.6] 多路兜底 GET TMDB（tmdbGet 同款语义，服务聚合大请求）：
// 自定义代理 → 免梯子直连 IP → 系统直连，网络层错误（EOF/超时/重置——国内直连 TMDB 的常态）
// 自动换下一路；服务器有响应（401/404/429 等）不换路，原样返回状态与解析体。
// 由来：tmdbShow/tmdbSeasonEpisodes 的详情/季请求此前是**单路单次**（tmdbClient().Do 一次即弃），
// tmdbGet 早已多路兜底（v0.74.0）但聚合请求没享受到 → 用户季页频繁看到裸 `Get "https://...": EOF`。
// 超时 30s：聚合响应（aggregate_credits 等）比普通端点大得多。
func (b *Bridge) tmdbFetchMulti(urlStr, bearer string) (int, map[string]any, error) {
	type tmAttempt struct {
		c   *http.Client
		via string
	}
	attempts := []tmAttempt{}
	if proxy := b.customProxyURL(); proxy != "" {
		if pu, perr := url.Parse(proxy); perr == nil && pu.Scheme != "" {
			attempts = append(attempts, tmAttempt{&http.Client{Timeout: 30 * time.Second, Transport: &http.Transport{Proxy: http.ProxyURL(pu)}}, "自定义代理"})
		}
	}
	if dc := b.tmdbDirectClient(); dc != nil {
		attempts = append(attempts, tmAttempt{dc, "免梯子直连"})
	}
	attempts = append(attempts, tmAttempt{b.client, "系统直连"})

	var lastNetErr error
	for _, a := range attempts {
		req, _ := http.NewRequest(http.MethodGet, urlStr, nil)
		req.Header.Set("Accept", "application/json")
		if bearer != "" {
			req.Header.Set("Authorization", bearer)
		}
		resp, err := a.c.Do(req)
		if err != nil {
			lastNetErr = fmt.Errorf("%s：%v", a.via, err)
			logf("[tmdb] multi %s 失败: %v", a.via, err)
			continue
		}
		var out map[string]any
		decodeErr := json.NewDecoder(io.LimitReader(resp.Body, 32*1024*1024)).Decode(&out)
		resp.Body.Close()
		if decodeErr != nil {
			lastNetErr = fmt.Errorf("%s：响应解析失败 %v", a.via, decodeErr)
			continue
		}
		return resp.StatusCode, out, nil
	}
	return 0, nil, lastNetErr
}

// tmdbShow 完整详情（append_to_response 聚合 + include_image_language + 季摘要）。
func (b *Bridge) tmdbShow(w http.ResponseWriter, r *http.Request) {
	if !b.tmdbReady() {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": mirrorUnavailableMsg})
		return
	}
	var req struct {
		// flexInt64：前端 extractTmdbId() 返回字符串（"66732"），必须兼容（详见类型注释）。
		// 用 int64 会把字符串型 id 静默吞成 0 → 退化为「按标题搜索」→ 季页无标题即报错。
		TmdbID flexInt64 `json:"tmdbId"`
		/* [lc-2575] 补两个锚点字段。飞牛条目通常**只有** trim_id 与 imdb_id，
		   没有 tmdb_id：`trim_id` 形如 tm63578 / tt43691408 / bg456080。
		   原结构体没有这两个字段 ⇒ 前端就算传了也会被 json.Decode 静默丢弃
		   （日志里只见 tmdbId=0，连 imdbId 都看不到），只能退回标题搜索；
		   TMDB 无中文剧名的日番搜索必然无果 ⇒ 详情页拿不到 tmdbId
		   ⇒ hasTmdb=false ⇒ 「讨论」页签消失。
		   两者都不参与缓存 key —— imdbId 反查成功后会归一到 tmdbId，
		   走的是同一条 id 缓存路径，无需额外缓存维度。 */
		TrimID       string     `json:"trimId"`
		ImdbID       string     `json:"imdbId"`
		Title        string     `json:"title"`
		Year         string     `json:"year"`
		MediaType    string     `json:"mediaType"`
		SeasonNumber *flexInt64 `json:"seasonNumber"`
		Force        bool       `json:"force"`
	}
	// 解析错误不再静默丢弃：字段类型不匹配曾导致「tmdbId 变 0」这类问题完全无迹可寻。
	if err := json.NewDecoder(io.LimitReader(r.Body, 64*1024)).Decode(&req); err != nil {
		logf("[tmdb] show 请求体解析失败: %v", err)
	}
	mt := req.MediaType
	if mt != "movie" && mt != "tv" {
		mt = "tv"
	}
	logf("[tmdb] show req: tmdbId=%d title=%q year=%q mt=%s trim=%q imdb=%q season=%v",
		req.TmdbID.Int64(), req.Title, req.Year, mt, req.TrimID, req.ImdbID, req.SeasonNumber != nil)
	// [v0.62.0] 磁盘缓存：key = mt + id(或标题/年份哈希) + 季号；force 绕过
	seasonPart := "s-1"
	if req.SeasonNumber != nil {
		seasonPart = "s" + strconv.FormatInt(req.SeasonNumber.Int64(), 10)
	}
	var keyParts []string
	keyParts = append(keyParts, mt)
	if idv := req.TmdbID.Int64(); idv > 0 {
		keyParts = append(keyParts, "id", strconv.FormatInt(idv, 10))
	} else {
		keyParts = append(keyParts, "t", strings.TrimSpace(req.Title), strings.TrimSpace(req.Year))
	}
	cachePath := b.tmdbCachePath("show", append(keyParts, seasonPart)...)
	if !req.Force {
		if cached, ok := tmdbCacheRead(cachePath); ok {
			cached["fromCache"] = true
			writeJSON(w, http.StatusOK, cached)
			logf("[tmdb] show 缓存命中 (%s)", seasonPart)
			return
		}
	}
	/* [lc-2575] 先做锚点解析（trim_id / imdb_id → TMDB id），再交给 resolveShowID。
	   顺序与桌面 Rust `resolve_tmdb_id` 一致：显式 tmdbId > trimId(纯数字/tmNNN) >
	   imdbId(走 /3/find 反查) > 标题搜索。
	   这样「转生哥布林有问题吗？」这类 TMDB 无中文名的日番，可以靠飞牛刮削写好的
	   `imdb_id=tt43691383` 直接反查到 TMDB 条目，不再依赖中文标题搜索。 */
	anchorID := req.TmdbID.Int64()
	if anchorID <= 0 {
		anchorID = b.anchorToTmdbID(req.TrimID, req.ImdbID, mt)
	}
	id, err := b.resolveShowID(mt, anchorID, req.Title, req.Year)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": publicError(err)})
		return
	}
	appendList := "credits,external_ids,keywords,alternative_titles,images,videos,release_dates,watch/providers,recommendations"
	if mt == "tv" {
		appendList = "aggregate_credits,credits,external_ids,keywords,content_ratings,alternative_titles,images,videos,watch/providers,recommendations"
	}
	q := url.Values{}
	q.Set("language", "zh-CN")
	q.Set("append_to_response", appendList)
	q.Set("include_image_language", "zh-CN,zh,en,ja,ko,null")
	q.Set("include_video_language", "zh-CN,en,ja,null")
	// 镜像优先（/3/... + 签名）；镜像不可用时自动回退直连用户 key。
	status, d, ferr := b.tmdbGetPWQ(fmt.Sprintf("/3/%s/%d?%s", mt, id, q.Encode()))
	if ferr != nil {
		logf("[tmdb] show 详情拉取失败: %v", ferr)
		// 原始错误（含镜像地址/域名）只进日志；界面统一显示镜像故障文案。
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": mirrorUnavailableMsg})
		return
	}
	if status != http.StatusOK || d == nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": fmt.Sprintf("详情 %d", status)})
		return
	}
	var season any
	if mt == "tv" && req.SeasonNumber != nil {
		sn := req.SeasonNumber.Int64()
		if sn < 0 {
			sn = -1 // 负季号无意义，跳过分季请求
		}
		if sn >= 0 {
			sq := url.Values{}
			sq.Set("language", "zh-CN")
			spwq := fmt.Sprintf("/3/tv/%d/season/%d?%s", id, sn, sq.Encode())
			if sstatus, sd, serr := b.tmdbGetPWQ(spwq); serr == nil && sstatus == http.StatusOK && sd != nil {
				season = normalizeSeason(sd, sn)
			} else if serr != nil {
				logf("[tmdb] show 季摘要拉取失败: %v", serr)
			}
		}
	}
	out := map[string]any{
		"ok": true, "data": normalizeShow(d, mt, id, season),
		"fetchedAt": time.Now().UnixMilli(),
	}
	// [v1.10.0] OMDb（扩展数据源 ③）：开关开启且有 IMDb id 时补 IMDb 评分/票数，
	// 剧集信息卡评分块渲染「IMDb ★x.x」（tmdbCard.ts）。随 TMDB 磁盘缓存落盘（刷新按钮可更新）。
	if data, ok := out["data"].(map[string]any); ok && b.omdbOn() {
		if ext, ok2 := data["externalIds"].(map[string]any); ok2 {
			if imdb := strings.TrimSpace(jStr(ext, "imdb")); imdb != "" {
				if rating, votes := b.omdbEnrich(imdb); rating > 0 {
					data["imdbRating"] = rating
					data["imdbVotes"] = votes
				}
			}
		}
	}
	tmdbCacheWrite(cachePath, out) // [v0.62.0] 成功结果落盘
	writeJSON(w, http.StatusOK, out)
}

/* ===== Handler：tmdb:season-episodes 双语分集 ===== */

// tmdbSeasonEpisodes {tmdbId?, title?, seasonNumber, force} → 双语分集（zh 主 + en 补）。
func (b *Bridge) tmdbSeasonEpisodes(w http.ResponseWriter, r *http.Request) {
	var req struct {
		// 同 tmdbShow：前端的 tmdbId 是字符串，必须兼容（int64 会静默丢成 0）
		TmdbID       flexInt64  `json:"tmdbId"`
		Title        string     `json:"title"`
		SeasonNumber *flexInt64 `json:"seasonNumber"`
		Force        bool       `json:"force"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 64*1024)).Decode(&req); err != nil {
		logf("[tmdb] season-episodes 请求体解析失败: %v", err)
	}
	if req.SeasonNumber == nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": "缺少季号，无法定位 TMDB 分季。"})
		return
	}
	if !b.tmdbReady() {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": mirrorUnavailableMsg})
		return
	}
	mt := "tv"
	sn := req.SeasonNumber.Int64()
	// [v0.62.0] 磁盘缓存：key = 标题/ID + 季号；force 绕过
	var keyParts []string
	if idv := req.TmdbID.Int64(); idv > 0 {
		keyParts = append(keyParts, "id", strconv.FormatInt(idv, 10))
	} else {
		keyParts = append(keyParts, "t", strings.TrimSpace(req.Title))
	}
	cachePath := b.tmdbCachePath("season", append(keyParts, "s"+strconv.FormatInt(sn, 10))...)
	if !req.Force {
		if cached, ok := tmdbCacheRead(cachePath); ok {
			cached["fromCache"] = true
			writeJSON(w, http.StatusOK, cached)
			logf("[tmdb] season-episodes 缓存命中 (s%d)", sn)
			return
		}
	}
	id, err := b.resolveShowID(mt, req.TmdbID.Int64(), req.Title, "")
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": publicError(err)})
		return
	}
	pull := func(lang string) []map[string]any {
		pwq := fmt.Sprintf("/3/tv/%d/season/%d?language=%s", id, sn, url.QueryEscape(lang))
		// 镜像优先；失败保持原语义：静默 nil，不影响主流程
		_, out, ferr := b.tmdbGetPWQ(pwq)
		if ferr != nil || out == nil {
			return nil
		}
		raw := jArr(out["episodes"])
		eps := []map[string]any{}
		for _, e := range raw {
			if m := jMap(e); m != nil && jNum(m, "episode_number") > 0 {
				eps = append(eps, m)
			}
		}
		return eps
	}
	zhEps := pull("zh-CN")
	enEps := pull("en-US")
	enByNum := map[int64]map[string]any{}
	for _, e := range enEps {
		enByNum[int64(jNum(e, "episode_number"))] = e
	}
	episodes := []map[string]any{}
	for _, e := range zhEps {
		num := int64(jNum(e, "episode_number"))
		en := enByNum[num]
		nameEn, overviewEn := "", ""
		if en != nil {
			nameEn = jStr(en, "name")
			overviewEn = jStr(en, "overview")
		}
		episodes = append(episodes, map[string]any{
			"episodeNumber": num,
			"nameZh":        jStr(e, "name"),
			"overviewZh":    jStr(e, "overview"),
			"nameEn":        nameEn,
			"overviewEn":    overviewEn,
		})
	}
	out := map[string]any{
		"ok": true,
		"data": map[string]any{
			"showTmdbId": id, "seasonNumber": sn, "episodes": episodes,
		},
		"fetchedAt": time.Now().UnixMilli(),
	}
	tmdbCacheWrite(cachePath, out) // [v0.62.0] 成功结果落盘
	writeJSON(w, http.StatusOK, out)
}
