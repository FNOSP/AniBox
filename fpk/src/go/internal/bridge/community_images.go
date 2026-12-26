// community_images.go —— [lc-2535] 社区图片管线（网页端）+ tmdb_search / tmdb_mini_batch。
//
// 图片管线与桌面 community_images.rs 的分工不同：压缩在浏览器（canvas 十档阶梯，
// platform/communityImage.ts），本文件只做「收压缩结果 → multipart 转发 Worker」：
//   · POST /app/anibox/api/bridge/webapp/community/image
//     body {mode: post|feedback|avatar, full, thumb?, w, h, fmt}（base64 JPEG/GIF）
//     → post/feedback 转发 /v2/images（file+scope+w+h+thumb），avatar 转发 /v2/account/avatar；
//   · GET  /app/anibox/api/bridge/webapp/community/image-data?id=img_xxx
//     → 带鉴权 GET /v2/images/:id/raw → base64 data URL（反馈私有图）。
// Worker 侧会按魔数重验 full/thumb（jpeg|gif），base64 只是传输封装。
//
// tmdb_search / tmdb_mini_batch 与桌面 tmdb.rs::tmdb_search / mini_meta 归一形状逐字段对齐
// （poster/backdropPath 是裸路径，前端 tmdbImg() 拼全 URL——不要照 hot.go 的全 URL 形状）。
package bridge

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"mime/multipart"
	"net/http"
	"strings"
	"sync"
	"time"

	"fntvplus/internal/mirror"
	"fntvplus/internal/platform/cache"
)

// ───────────────────────── 图片上传 ─────────────────────────

func (b *Bridge) communityImageUpload(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	scope, allowLegacy := b.communityReqScope(r)
	s := b.communitySessionGetFor(scope, allowLegacy)
	if s == nil {
		writeErr(w, http.StatusOK, "请先登录社区账号")
		return
	}
	var body struct {
		Mode string `json:"mode"`
		Full string `json:"full"`
		Thumb string `json:"thumb"`
		W    int    `json:"w"`
		H    int    `json:"h"`
		Fmt  string `json:"fmt"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 8*1024*1024)).Decode(&body); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json: "+err.Error())
		return
	}
	mode := strings.TrimSpace(body.Mode)
	full, err := base64.StdEncoding.DecodeString(body.Full)
	if err != nil || len(full) == 0 {
		writeErr(w, http.StatusBadRequest, "full 图 base64 不合法")
		return
	}
	// GIF 原样直传（full 即 gif）；其余一律已是 JPEG（浏览器端阶梯压缩产物）
	isGif := strings.HasPrefix(string(full[:min3(6, len(full))]), "GIF8") || body.Fmt == "gif"
	ext := "jpg"
	if isGif {
		ext = "gif"
	}

	parts := &bytes.Buffer{}
	form := multipart.NewWriter(parts)
	fw, _ := form.CreateFormFile("file", "upload."+ext)
	_, _ = fw.Write(full)
	if mode == "avatar" {
		_ = form.Close()
		req, err := http.NewRequest(http.MethodPost, communityBase+"/v2/account/avatar", parts)
		if err != nil {
			writeErr(w, http.StatusOK, "请求组装失败")
			return
		}
		if err := mirror.ApplyOwnPathAuth(req); err != nil {
			writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		req.Header.Set("Content-Type", form.FormDataContentType())
		req.Header.Set("Authorization", "Bearer "+s.Token)
		resp, err := (&http.Client{Timeout: 20 * time.Second}).Do(req)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": communityNetErr(classifyHTTPErr(err)).Error()})
			return
		}
		data, err := communityParseV2(resp)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		// 桌面 community_v2_set_avatar 同款收尾：avatarKey 回写会话并返回前端可见会话
		key := ""
		if m, ok := data.(map[string]any); ok {
			key = strOf(m["avatarKey"])
		}
		sess, err := b.updateSessionAvatarFor(scope, allowLegacy, key)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, sess)
		return
	}

	if mode != "post" && mode != "feedback" {
		writeErr(w, http.StatusBadRequest, "mode 需 post|feedback|avatar")
		return
	}
	_ = form.WriteField("scope", mode)
	_ = form.WriteField("w", fmt.Sprintf("%d", body.W))
	_ = form.WriteField("h", fmt.Sprintf("%d", body.H))
	if t, err := base64.StdEncoding.DecodeString(body.Thumb); err == nil && len(t) > 0 {
		tw, _ := form.CreateFormFile("thumb", "upload.thumb.jpg")
		_, _ = tw.Write(t)
	}
	_ = form.Close()

	req, err := http.NewRequest(http.MethodPost, communityBase+"/v2/images", parts)
	if err != nil {
		writeErr(w, http.StatusOK, "请求组装失败")
		return
	}
	if err := mirror.ApplyOwnPathAuth(req); err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	req.Header.Set("Content-Type", form.FormDataContentType())
	req.Header.Set("Authorization", "Bearer "+s.Token)
	resp, err := (&http.Client{Timeout: 20 * time.Second}).Do(req)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": communityNetErr(classifyHTTPErr(err)).Error()})
		return
	}
	data, err := communityParseV2(resp)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, data)
}

// communityImageData 反馈私有图 → base64 data URL（Rust community_images.rs:537 同口径）。
func (b *Bridge) communityImageData(w http.ResponseWriter, r *http.Request) {
	scope, allowLegacy := b.communityReqScope(r)
	s := b.communitySessionGetFor(scope, allowLegacy)
	if s == nil {
		writeErr(w, http.StatusOK, "请先登录社区账号")
		return
	}
	id := strings.TrimSpace(r.URL.Query().Get("id"))
	if !strings.HasPrefix(id, "img_") || len(id) > 64 || !isProfileID(id) {
		writeErr(w, http.StatusBadRequest, "图片 id 不合法")
		return
	}
	req, err := http.NewRequest(http.MethodGet, communityBase+"/v2/images/"+id+"/raw", nil)
	if err != nil {
		writeErr(w, http.StatusOK, "请求组装失败")
		return
	}
	if err := mirror.ApplyOwnPathAuth(req); err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	req.Header.Set("Authorization", "Bearer "+s.Token)
	resp, err := (&http.Client{Timeout: 15 * time.Second}).Do(req)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": communityNetErr(classifyHTTPErr(err)).Error()})
		return
	}
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": "图片已过期或不存在"})
		return
	}
	ct := resp.Header.Get("Content-Type")
	if i := strings.Index(ct, ";"); i > 0 {
		ct = ct[:i]
	}
	if ct == "" {
		ct = "image/jpeg"
	}
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 8*1024*1024))
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": "读取图片失败"})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"dataUrl": "data:" + ct + ";base64," + base64.StdEncoding.EncodeToString(raw),
		"ct":      ct,
	})
}

func min3(a, b int) int {
	if a < b {
		return a
	}
	return b
}

// ───────────────────────── tmdb_search / tmdb_mini_batch ─────────────────────────

// tmdbGenreCN 官方题材表 → 中文（tmdb.rs::genre_name 原表；未知 id 丢弃）。
var tmdbGenreCN = map[int64]string{
	28: "动作", 12: "冒险", 16: "动画", 35: "喜剧", 80: "犯罪", 99: "纪录",
	18: "剧情", 10751: "家庭", 14: "奇幻", 36: "历史", 27: "恐怖", 10402: "音乐",
	9648: "悬疑", 10749: "爱情", 878: "科幻", 10770: "电视电影", 53: "惊悚",
	10752: "战争", 37: "西部",
	10759: "动作冒险", 10762: "儿童", 10763: "新闻", 10764: "真人秀",
	10765: "科幻奇幻", 10766: "肥皂剧", 10767: "脱口秀", 10768: "战争政治",
}

func genreNamesFromIDs(raw any) []string {
	arr, _ := raw.([]any)
	out := []string{}
	seen := map[string]bool{}
	for _, x := range arr {
		id := int64Of(x)
		if n, ok := tmdbGenreCN[id]; ok && !seen[n] {
			seen[n] = true
			out = append(out, n)
		}
	}
	return out
}

func yearOfDate(date string) string {
	if len(date) >= 4 {
		return date[:4]
	}
	return ""
}

// tmdbSearchPayload 照桌面 tmdb.rs::discover_payload 归一（item 形状 = TmdbDiscoverItem）。
// today 用于 state 二态：首播未到 = upcoming，否则 airing（不编「连载中/已完结」）。
func tmdbSearchPayload(raw map[string]any, isMovie bool, today string, page int, query string) map[string]any {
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
		items = append(items, map[string]any{
			"tmdbId":       id,
			"title":        title,
			"originalTitle": original,
			"year":         yearOfDate(date),
			"date":         date,
			"state":        state,
			"rating":       jsNum(m["vote_average"]),
			"votes":        int(int64Of(m["vote_count"])),
			"popularity":   jsNum(m["popularity"]),
			"poster":       strOf(m["poster_path"]),
			"backdropPath": strOf(m["backdrop_path"]),
			"genres":       genreNamesFromIDs(m["genre_ids"]),
			"overview":     strOf(m["overview"]),
		})
	}
	return map[string]any{
		"mode":       "search",
		"mediaType":  map[bool]string{true: "movie", false: "tv"}[isMovie],
		"season":     "current",
		"gte":        "",
		"lte":        "",
		"page":       page,
		"total":      int(int64Of(raw["total_results"])),
		"totalPages": int(int64Of(raw["total_pages"])),
		"items":      items,
		"query":      query,
	}
}

// handleTmdbSearch 桌面 tmdb_search 网页版（tmdb.rs:2053）：
// 空查询不请求；page 1–25；可选 year 消歧（movie→year / tv→first_air_date_year）。
func (b *Bridge) handleTmdbSearch(arg map[string]any) (any, error) {
	query := strings.TrimSpace(strOf(arg["query"]))
	isMovie := strOf(arg["mediaType"]) == "movie"
	mt := "tv"
	if isMovie {
		mt = "movie"
	}
	page := int64Of(arg["page"])
	if page < 1 {
		page = 1
	}
	if page > 25 {
		page = 25
	}
	if query == "" {
		return map[string]any{
			"query": "", "mediaType": mt, "page": 1,
			"total": 0, "totalPages": 0, "items": []any{},
		}, nil
	}
	params := map[string]string{"query": query, "include_adult": "false", "page": fmt.Sprintf("%d", page)}
	if year := int64Of(arg["year"]); year >= 1900 && year <= 2100 {
		if mt == "movie" {
			params["year"] = fmt.Sprintf("%d", year)
		} else {
			params["first_air_date_year"] = fmt.Sprintf("%d", year)
		}
	}
	st, raw, err := b.tmdbGet("/search/"+mt, params)
	if err != nil {
		return nil, errors.New(publicError(err))
	}
	if st < 200 || st >= 300 {
		return nil, errors.New("TMDB 数据获取失败。")
	}
	today := time.Now().Format("2006-01-02")
	return tmdbSearchPayload(raw, isMovie, today, int(page), query), nil
}

// ───────────────────────── tmdb_mini_batch（个人面板作品海报） ─────────────────────────

type tmdbMiniEntry struct {
	v   map[string]any
	at  time.Time
}

var tmdbMiniCache = cache.New[string, tmdbMiniEntry](2048, 30*24*time.Hour) // "tv:123" → tmdbMiniEntry（30 天）

func (b *Bridge) miniMeta(mt string, tmdbID int64) map[string]any {
	if tmdbID <= 0 {
		return nil
	}
	if mt != "movie" {
		mt = "tv"
	}
	key := fmt.Sprintf("%s:%d", mt, tmdbID)
	if ent, ok := tmdbMiniCache.Get(key); ok {
		if time.Since(ent.at) < 30*24*time.Hour {
			return ent.v
		}
	}
	_, raw, err := b.tmdbGet(fmt.Sprintf("/%s/%d", mt, tmdbID), nil)
	if err != nil {
		return nil
	}
	isMovie := mt == "movie"
	var title, original, date string
	if isMovie {
		title = strOr(raw["title"], strOf(raw["original_title"]))
		original = strOf(raw["original_title"])
		date = strOf(raw["release_date"])
	} else {
		title = strOr(raw["name"], strOf(raw["original_name"]))
		original = strOf(raw["original_name"])
		date = strOf(raw["first_air_date"])
	}
	genres := []string{}
	if arr, ok := raw["genres"].([]any); ok {
		for _, g := range arr {
			if gm, ok := g.(map[string]any); ok {
				if n := strOf(gm["name"]); n != "" {
					genres = append(genres, n)
				}
			}
		}
	}
	out := map[string]any{
		"tmdbId":       tmdbID,
		"title":        title,
		"originalTitle": original,
		"year":         yearOfDate(date),
		"date":         date,
		"poster":       strOf(raw["poster_path"]),
		"backdropPath": strOf(raw["backdrop_path"]),
		"genres":       genres,
		"overview":     strOf(raw["overview"]),
		"rating":       jsNum(raw["vote_average"]),
		"votes":        int(int64Of(raw["vote_count"])),
	}
	tmdbMiniCache.Set(key, tmdbMiniEntry{v: out, at: time.Now()})
	return out
}

// handleTmdbMiniBatch 桌面 tmdb_mini_batch 网页版（tmdb.rs）：≤40 对、并发 6、只收 tid>0。
func (b *Bridge) handleTmdbMiniBatch(itemsRaw []any) (any, error) {
	type pair struct {
		mt  string
		tid int64
	}
	seen := map[pair]bool{}
	var pairs []pair
	for _, it := range itemsRaw {
		if len(pairs) >= 40 {
			break
		}
		m, ok := it.(map[string]any)
		if !ok {
			continue
		}
		mt := strOr(m["mediaType"], "tv")
		tid := int64Of(m["tmdbId"])
		if tid <= 0 {
			continue
		}
		p := pair{mt, tid}
		if !seen[p] {
			seen[p] = true
			pairs = append(pairs, p)
		}
	}
	sem := make(chan struct{}, 6)
	type kv struct {
		k string
		v map[string]any
	}
	results := make([]kv, len(pairs))
	var wg sync.WaitGroup
	for i, p := range pairs {
		wg.Add(1)
		go func(i int, p pair) {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			results[i] = kv{fmt.Sprintf("%s:%d", p.mt, p.tid), b.miniMeta(p.mt, p.tid)}
		}(i, p)
	}
	wg.Wait()
	out := map[string]any{}
	for _, r := range results {
		if r.v != nil {
			out[r.k] = r.v
		}
	}
	return out, nil
}
