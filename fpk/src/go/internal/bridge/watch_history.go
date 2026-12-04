// watch_history.go —— 网页端观影记录、年度报告与个人评分服务端实现（对齐桌面端 Rust history.rs）。
//
// 职责：
//   1. 实时拉取当前用户飞牛播放记录（GET /v/api/v1/play/list），与服务端按用户隔离落盘的
//      本地播放台账（records.json / days.json / ratings.json）及前端迁入的旧 localStorage 记录合并；
//   2. 并发富化剧集「季 → 剧」seriesGuid + 竖版海报 + tmdbId/bgmId + 剧名（季无海报时自动追查剧级兜底），
//      同时回填旧残缺本地记录的真实元数据，并叠加本地 metadata_overrides 手动覆盖；
//   3. 按作品级（seriesGuid || guid）聚合卡片、计算 episodeCount/progress/finished/sessions，
//      附带当前用户的 myRating/myReview 与永不裁剪的日级热力图台账 heat；
//   4. 严格按飞牛统一网关 X-Trim-Userid（User.ScopeKey）隔离落盘，换设备/清缓存数据不丢。
package bridge

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"math"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"fntvplus/internal/gateway"
)

const (
	watchHistoryMaxRecords = 3000
	watchMinValidMS        = int64(946684800000) // 2000-01-01 00:00:00 UTC，过滤脏时间戳
	watchItemCacheTTL      = 30 * time.Minute
	watchItemCacheMax      = 2000
	watchFinishedThreshold = 0.92
)

// watchRecord 服务端持久化的单条播放台账记录（字段对齐桌面 Rust WatchRecord）。
type watchRecord struct {
	GUID       string  `json:"guid"`
	SeriesKey  string  `json:"seriesKey,omitempty"`
	Title      string  `json:"title"`
	Episode    string  `json:"episode,omitempty"`
	Poster     string  `json:"poster,omitempty"`
	TmdbID     string  `json:"tmdbId,omitempty"`
	BgmID      string  `json:"bgmId,omitempty"`
	MediaType  string  `json:"type,omitempty"`
	PlayedAt   int64   `json:"playedAt"`
	Source     string  `json:"source,omitempty"`
	SourceName string  `json:"sourceName,omitempty"`
	ParentGUID string  `json:"parentGuid,omitempty"`
	SeriesGUID string  `json:"seriesGuid,omitempty"`
	DurationMS int64   `json:"durationMs,omitempty"`
	WatchedMS  int64   `json:"watchedMs,omitempty"`
	Progress   float64 `json:"progress,omitempty"`
	Finished   bool    `json:"finished,omitempty"`
}

// watchDayBucket 日级热力图台账（按天去重记录看过的作品键，永不裁剪）。
type watchDayBucket struct {
	Count int      `json:"count"`
	Keys  []string `json:"keys,omitempty"`
}

// watchMyRating 用户对作品的 5 星评分与评语（对齐桌面 ratings.json）。
type watchMyRating struct {
	Score     int    `json:"score"`
	Review    string `json:"review"`
	UpdatedAt int64  `json:"updatedAt"`
}

// watchItemCacheEntry 服务端对 /v/api/v1/item/{guid} 的短期内存缓存，避免重复打 NAS。
type watchItemCacheEntry struct {
	data      map[string]any
	expiresAt time.Time
}

var (
	watchStoreMu     sync.Mutex
	watchItemCacheMu sync.RWMutex
	watchItemCache   = map[string]watchItemCacheEntry{}
)

// watchUserDir 返回当前用户隔离的观影记录存储目录：<configDir>/watch-history/<scopeDir>。
func (b *Bridge) watchUserDir(scope string) string {
	if b == nil || b.cfg == nil {
		return ""
	}
	base := strings.TrimSpace(b.cfg.Dir())
	if base == "" {
		return ""
	}
	clean := sanitizeWatchScope(scope)
	dir := filepath.Join(base, "watch-history", clean)
	_ = os.MkdirAll(dir, 0o755)
	return dir
}

func sanitizeWatchScope(scope string) string {
	s := strings.TrimSpace(scope)
	if s == "" {
		s = "default"
	}
	var b strings.Builder
	for _, r := range s {
		if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '_' || r == '-' {
			b.WriteRune(r)
		} else {
			b.WriteByte('_')
		}
	}
	out := strings.Trim(b.String(), "_")
	if out == "" {
		sum := sha256.Sum256([]byte(s))
		return hex.EncodeToString(sum[:8])
	}
	if len(out) > 64 {
		sum := sha256.Sum256([]byte(s))
		return out[:48] + "_" + hex.EncodeToString(sum[:6])
	}
	return out
}

func watchScopeFromRequest(r *http.Request) string {
	if r == nil {
		return "tcp"
	}
	return gateway.FromContext(r.Context()).ScopeKey()
}

func writeJSONAtomic(path string, v any) error {
	if path == "" {
		return nil
	}
	data, err := json.Marshal(v)
	if err != nil {
		return err
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, data, 0o644); err != nil {
		return err
	}
	if err := os.Rename(tmp, path); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	return nil
}

func (b *Bridge) loadWatchRecordsLocked(scope string) []watchRecord {
	dir := b.watchUserDir(scope)
	if dir == "" {
		return nil
	}
	raw, err := os.ReadFile(filepath.Join(dir, "records.json"))
	if err != nil || len(raw) < 2 {
		return nil
	}
	var out []watchRecord
	if json.Unmarshal(raw, &out) != nil {
		return nil
	}
	return out
}

func (b *Bridge) saveWatchRecordsLocked(scope string, recs []watchRecord) {
	dir := b.watchUserDir(scope)
	if dir == "" {
		return
	}
	sort.SliceStable(recs, func(i, j int) bool { return recs[i].PlayedAt > recs[j].PlayedAt })
	if len(recs) > watchHistoryMaxRecords {
		recs = recs[:watchHistoryMaxRecords]
	}
	_ = writeJSONAtomic(filepath.Join(dir, "records.json"), recs)
}

func (b *Bridge) loadWatchDaysLocked(scope string) map[string]*watchDayBucket {
	out := map[string]*watchDayBucket{}
	dir := b.watchUserDir(scope)
	if dir == "" {
		return out
	}
	raw, err := os.ReadFile(filepath.Join(dir, "days.json"))
	if err != nil || len(raw) < 2 {
		return out
	}
	_ = json.Unmarshal(raw, &out)
	if out == nil {
		out = map[string]*watchDayBucket{}
	}
	return out
}

func (b *Bridge) saveWatchDaysLocked(scope string, days map[string]*watchDayBucket) {
	dir := b.watchUserDir(scope)
	if dir == "" {
		return
	}
	_ = writeJSONAtomic(filepath.Join(dir, "days.json"), days)
}

func (b *Bridge) loadWatchRatingsLocked(scope string) map[string]watchMyRating {
	out := map[string]watchMyRating{}
	dir := b.watchUserDir(scope)
	if dir == "" {
		return out
	}
	raw, err := os.ReadFile(filepath.Join(dir, "ratings.json"))
	if err != nil || len(raw) < 2 {
		return out
	}
	_ = json.Unmarshal(raw, &out)
	if out == nil {
		out = map[string]watchMyRating{}
	}
	return out
}

func (b *Bridge) saveWatchRatingsLocked(scope string, ratings map[string]watchMyRating) {
	dir := b.watchUserDir(scope)
	if dir == "" {
		return
	}
	_ = writeJSONAtomic(filepath.Join(dir, "ratings.json"), ratings)
}

func watchDayKeyFromMS(tsMS int64) (string, bool) {
	if tsMS < watchMinValidMS {
		return "", false
	}
	t := time.UnixMilli(tsMS).In(time.Local)
	if t.Year() < 2000 {
		return "", false
	}
	return fmt.Sprintf("%d-%d-%d", t.Year(), int(t.Month())-1, t.Day()), true
}

func recordWatchDay(days map[string]*watchDayBucket, tsMS int64, workKey string) bool {
	dk, ok := watchDayKeyFromMS(tsMS)
	if !ok {
		return false
	}
	wk := strings.TrimSpace(workKey)
	if wk == "" {
		return false
	}
	bk := days[dk]
	if bk == nil {
		bk = &watchDayBucket{Count: 1, Keys: []string{wk}}
		days[dk] = bk
		return true
	}
	for _, existing := range bk.Keys {
		if existing == wk {
			if bk.Count < len(bk.Keys) {
				bk.Count = len(bk.Keys)
				return true
			}
			return false
		}
	}
	bk.Keys = append(bk.Keys, wk)
	if len(bk.Keys) > bk.Count {
		bk.Count = len(bk.Keys)
	}
	return true
}

// watchSeriesKey 计算剧级稳定去重键（对齐桌面 Rust history::series_key_from_parts）。
func watchSeriesKey(r watchRecord) string {
	if k := strings.TrimSpace(r.SeriesKey); k != "" {
		return k
	}
	if sg := strings.TrimSpace(r.SeriesGUID); sg != "" {
		return "series:" + sg
	}
	if bg := strings.TrimSpace(r.BgmID); bg != "" {
		return "bgm:" + bg
	}
	if tm := strings.TrimSpace(r.TmdbID); tm != "" {
		return "tmdb:" + tm
	}
	parent := strings.TrimSpace(r.ParentGUID)
	guid := strings.TrimSpace(r.GUID)
	mt := strings.TrimSpace(r.MediaType)
	episodic := strings.Contains(mt, "Episode") || mt == "TV" || mt == "Season" || mt == "webrs"
	if episodic {
		if parent != "" && parent != guid {
			return "parent:" + parent
		}
		if t := strings.TrimSpace(r.Title); t != "" {
			return "title:" + t
		}
	}
	if guid != "" {
		return "guid:" + guid
	}
	if parent != "" {
		return "parent:" + parent
	}
	if t := strings.TrimSpace(r.Title); t != "" {
		return "title:" + t
	}
	return ""
}

// upsertWatchRecord 按 guid 去重更新本地记录（保留最大进度/时长与已有元数据）。
func upsertWatchRecord(recs []watchRecord, incoming watchRecord) []watchRecord {
	if strings.TrimSpace(incoming.GUID) == "" {
		return recs
	}
	if incoming.Source == "" {
		if strings.HasPrefix(incoming.GUID, "webrs:") {
			incoming.Source = "webrs"
		} else {
			incoming.Source = "fnos"
		}
	}
	if incoming.Progress < 0 {
		incoming.Progress = 0
	} else if incoming.Progress > 1 {
		incoming.Progress = 1
	}
	if incoming.Finished && incoming.Progress < 1 {
		incoming.Progress = 1
	}
	if incoming.SeriesKey == "" {
		incoming.SeriesKey = watchSeriesKey(incoming)
	}
	for i := range recs {
		if recs[i].GUID != incoming.GUID {
			continue
		}
		cur := recs[i]
		newer := incoming.PlayedAt >= cur.PlayedAt
		if newer {
			cur.PlayedAt = incoming.PlayedAt
			if incoming.Title != "" {
				cur.Title = incoming.Title
			}
			if incoming.Episode != "" {
				cur.Episode = incoming.Episode
			}
			if incoming.Poster != "" {
				cur.Poster = incoming.Poster
			}
			if incoming.MediaType != "" {
				cur.MediaType = incoming.MediaType
			}
			if incoming.ParentGUID != "" {
				cur.ParentGUID = incoming.ParentGUID
			}
			if incoming.SeriesGUID != "" {
				cur.SeriesGUID = incoming.SeriesGUID
			}
			if incoming.TmdbID != "" {
				cur.TmdbID = incoming.TmdbID
			}
			if incoming.BgmID != "" {
				cur.BgmID = incoming.BgmID
			}
			if incoming.SourceName != "" {
				cur.SourceName = incoming.SourceName
			}
			if incoming.Progress > 0 {
				cur.Progress = incoming.Progress
			}
		} else {
			if cur.Title == "" && incoming.Title != "" {
				cur.Title = incoming.Title
			}
			if cur.Episode == "" && incoming.Episode != "" {
				cur.Episode = incoming.Episode
			}
			if cur.Poster == "" && incoming.Poster != "" {
				cur.Poster = incoming.Poster
			}
			if cur.MediaType == "" && incoming.MediaType != "" {
				cur.MediaType = incoming.MediaType
			}
			if cur.ParentGUID == "" && incoming.ParentGUID != "" {
				cur.ParentGUID = incoming.ParentGUID
			}
			if cur.SeriesGUID == "" && incoming.SeriesGUID != "" {
				cur.SeriesGUID = incoming.SeriesGUID
			}
			if cur.TmdbID == "" && incoming.TmdbID != "" {
				cur.TmdbID = incoming.TmdbID
			}
			if cur.BgmID == "" && incoming.BgmID != "" {
				cur.BgmID = incoming.BgmID
			}
			if incoming.Progress > cur.Progress {
				cur.Progress = incoming.Progress
			}
		}
		if incoming.DurationMS > cur.DurationMS {
			cur.DurationMS = incoming.DurationMS
		}
		if incoming.WatchedMS > cur.WatchedMS {
			cur.WatchedMS = incoming.WatchedMS
		}
		cur.Finished = cur.Finished || incoming.Finished
		if cur.Finished && cur.Progress < 1 {
			cur.Progress = 1
		}
		cur.SeriesKey = watchSeriesKey(cur)
		recs[i] = cur
		return recs
	}
	return append(recs, incoming)
}

// recordWatchProgressFromReport 在上报飞牛 play/record 时顺带落盘当前用户的服务端播放台账与日级热力图。
func (b *Bridge) recordWatchProgressFromReport(r *http.Request, payload map[string]any, meta map[string]any) {
	if b == nil || payload == nil {
		return
	}
	guid := strings.TrimSpace(cwStr(payload, "item_guid", "itemGuid", "guid"))
	if guid == "" && meta != nil {
		guid = strings.TrimSpace(cwStr(meta, "guid", "itemGuid"))
	}
	if guid == "" {
		return
	}
	tsSec := watchNum(payload, "ts")
	durSec := watchNum(payload, "duration")
	if tsSec <= 0 && durSec <= 0 {
		return
	}
	var prog float64
	if durSec > 0 {
		prog = clamp01(tsSec / durSec)
	}
	finished := durSec > 0 && prog >= watchFinishedThreshold
	if finished {
		prog = 1
	}

	rec := watchRecord{
		GUID:       guid,
		PlayedAt:   time.Now().UnixMilli(),
		Source:     "fnos",
		DurationMS: int64(math.Round(durSec * 1000)),
		WatchedMS:  int64(math.Round(tsSec * 1000)),
		Progress:   prog,
		Finished:   finished,
	}
	if strings.HasPrefix(guid, "webrs:") {
		rec.Source = "webrs"
	}
	if meta != nil {
		tvTitle := cwStr(meta, "tvTitle", "tv_title")
		title := cwStr(meta, "title")
		if tvTitle != "" {
			rec.Title = tvTitle
		} else {
			rec.Title = title
		}
		rec.Episode = cwStr(meta, "episode")
		if rec.Episode == "" {
			rec.Episode = watchEpisodeLabel(
				int64(watchNum(meta, "seasonNumber", "season_number")),
				int64(watchNum(meta, "episodeNumber", "episode_number")),
			)
		}
		rec.Poster = pickImg(meta["poster"])
		if rec.Poster == "" {
			rec.Poster = pickImg(meta["posters"])
		}
		rec.MediaType = cwStr(meta, "type", "mediaType", "media_type")
		rec.ParentGUID = cwStr(meta, "parentGuid", "parent_guid")
		rec.SeriesGUID = cwStr(meta, "seriesGuid", "series_guid", "tvGuid", "tv_guid")
		rec.TmdbID = cwStr(meta, "tmdbId", "tmdb_id")
		rec.BgmID = cwStr(meta, "bgmId", "bgm_id")
		if trim := cwStr(meta, "trimId", "trim_id"); trim != "" {
			tm, bg := parseTrimIDsStrict(trim)
			if rec.TmdbID == "" {
				rec.TmdbID = tm
			}
			if rec.BgmID == "" {
				rec.BgmID = bg
			}
		}
		if rec.SeriesGUID != "" && strings.EqualFold(rec.MediaType, "episode") {
			rec.SeriesKey = "series:" + rec.SeriesGUID
		}
	}

	scope := watchScopeFromRequest(r)
	watchStoreMu.Lock()
	defer watchStoreMu.Unlock()
	recs := b.loadWatchRecordsLocked(scope)
	recs = upsertWatchRecord(recs, rec)
	b.saveWatchRecordsLocked(scope, recs)

	days := b.loadWatchDaysLocked(scope)
	if recordWatchDay(days, rec.PlayedAt, watchSeriesKey(rec)) {
		b.saveWatchDaysLocked(scope, days)
	}
}

// handleRecordWatchSession 播放结束回填真实观看时长/进度/看完状态（对齐 Rust record_watch_session）。
func (b *Bridge) handleRecordWatchSession(r *http.Request, args webappArgs) map[string]any {
	guid := strings.TrimSpace(args.str("guid"))
	if guid == "" {
		return map[string]any{"ok": true}
	}
	var payload map[string]any
	if len(args.raw("meta")) > 0 {
		_ = json.Unmarshal(args.raw("meta"), &payload)
	}
	watchedMS := int64(args.integer("watchedMs", 0))
	durationMS := int64(args.integer("durationMs", 0))
	var progress float64
	if raw := args.raw("progress"); len(raw) > 0 {
		_ = json.Unmarshal(raw, &progress)
	}
	if progress <= 0 && durationMS > 0 && watchedMS > 0 {
		progress = clamp01(float64(watchedMS) / float64(durationMS))
	}
	finished := args.boolean("finished", false) || (durationMS > 0 && progress >= watchFinishedThreshold)
	if finished {
		progress = 1
	}

	rec := watchRecord{
		GUID:       guid,
		PlayedAt:   time.Now().UnixMilli(),
		Source:     "fnos",
		DurationMS: durationMS,
		WatchedMS:  watchedMS,
		Progress:   clamp01(progress),
		Finished:   finished,
	}
	if strings.HasPrefix(guid, "webrs:") {
		rec.Source = "webrs"
	}
	if payload != nil {
		tvTitle := cwStr(payload, "tvTitle", "tv_title")
		if tvTitle != "" {
			rec.Title = tvTitle
		} else {
			rec.Title = cwStr(payload, "title")
		}
		rec.Episode = cwStr(payload, "episode")
		if rec.Episode == "" {
			rec.Episode = watchEpisodeLabel(
				int64(watchNum(payload, "seasonNumber", "season_number")),
				int64(watchNum(payload, "episodeNumber", "episode_number")),
			)
		}
		rec.Poster = pickImg(payload["poster"])
		rec.MediaType = cwStr(payload, "type", "mediaType")
		rec.ParentGUID = cwStr(payload, "parentGuid", "parent_guid")
		rec.SeriesGUID = cwStr(payload, "seriesGuid", "series_guid")
		rec.TmdbID = cwStr(payload, "tmdbId", "tmdb_id")
		rec.BgmID = cwStr(payload, "bgmId", "bgm_id")
	}

	scope := watchScopeFromRequest(r)
	watchStoreMu.Lock()
	defer watchStoreMu.Unlock()
	recs := b.loadWatchRecordsLocked(scope)
	recs = upsertWatchRecord(recs, rec)
	b.saveWatchRecordsLocked(scope, recs)
	days := b.loadWatchDaysLocked(scope)
	if recordWatchDay(days, rec.PlayedAt, watchSeriesKey(rec)) {
		b.saveWatchDaysLocked(scope, days)
	}
	return map[string]any{"ok": true}
}

// handleGetMyRating / handleSetMyRating 个人评分与评语多用户持久化（对齐 Rust ratings.json）。
func (b *Bridge) handleGetMyRating(r *http.Request, args webappArgs) any {
	key := strings.TrimSpace(args.str("key"))
	if key == "" {
		return nil
	}
	scope := watchScopeFromRequest(r)
	watchStoreMu.Lock()
	defer watchStoreMu.Unlock()
	ratings := b.loadWatchRatingsLocked(scope)
	if mr, ok := ratings[key]; ok {
		return mr
	}
	return nil
}

func (b *Bridge) handleSetMyRating(r *http.Request, args webappArgs) map[string]any {
	key := strings.TrimSpace(args.str("key"))
	if key == "" {
		return map[string]any{"ok": false, "error": "缺少作品标识"}
	}
	score := args.integer("score", 0)
	if score < 0 {
		score = 0
	} else if score > 5 {
		score = 5
	}
	review := args.str("review")

	scope := watchScopeFromRequest(r)
	watchStoreMu.Lock()
	defer watchStoreMu.Unlock()
	ratings := b.loadWatchRatingsLocked(scope)
	if score == 0 && strings.TrimSpace(review) == "" {
		delete(ratings, key)
	} else {
		ratings[key] = watchMyRating{
			Score:     score,
			Review:    review,
			UpdatedAt: time.Now().UnixMilli(),
		}
	}
	b.saveWatchRatingsLocked(scope, ratings)
	return map[string]any{"ok": true}
}

// handleGetWatchReport 年度报告数据源（服务端持久化台账 + 日级台账，秒开不触网，对齐 Rust report_data）。
func (b *Bridge) handleGetWatchReport(r *http.Request, args webappArgs) map[string]any {
	scope := watchScopeFromRequest(r)
	clientLocal := parseClientLocalRecords(args.raw("localEntries"))

	watchStoreMu.Lock()
	recs := b.loadWatchRecordsLocked(scope)
	days := b.loadWatchDaysLocked(scope)
	changed := false
	for _, lr := range clientLocal {
		before := len(recs)
		recs = upsertWatchRecord(recs, lr)
		if len(recs) != before {
			changed = true
		}
		if recordWatchDay(days, lr.PlayedAt, watchSeriesKey(lr)) {
			changed = true
		}
	}
	if changed {
		b.saveWatchRecordsLocked(scope, recs)
		b.saveWatchDaysLocked(scope, days)
	}
	watchStoreMu.Unlock()

	yearSet := map[int]bool{time.Now().In(time.Local).Year(): true}
	events := make([]map[string]any, 0, len(recs))
	for _, rec := range recs {
		if rec.PlayedAt < watchMinValidMS || !visibleInWatchHistory(rec.MediaType, rec.Poster) {
			continue
		}
		if strings.TrimSpace(rec.Title) == "" && strings.TrimSpace(rec.Poster) == "" {
			continue
		}
		y := time.UnixMilli(rec.PlayedAt).In(time.Local).Year()
		if y >= 2000 {
			yearSet[y] = true
		}
		events = append(events, map[string]any{
			"ts":         rec.PlayedAt,
			"guid":       rec.GUID,
			"title":      rec.Title,
			"type":       rec.MediaType,
			"source":     rec.Source,
			"ms":         rec.WatchedMS,
			"durationMs": rec.DurationMS,
			"progress":   clamp01(rec.Progress),
			"finished":   rec.Finished,
		})
	}
	dayList := heatDaysFromBuckets(days, yearSet)
	years := make([]int, 0, len(yearSet))
	for y := range yearSet {
		years = append(years, y)
	}
	sort.Ints(years)
	return map[string]any{
		"years":  years,
		"events": events,
		"days":   dayList,
	}
}

// handleWatchHistory 拉取飞牛 /v/api/v1/play/list 并与服务端台账合并、富化海报/剧级 guid、作品级聚合。
func (b *Bridge) handleWatchHistory(
	r *http.Request,
	args webappArgs,
	fnGet func(string) (map[string]any, error),
) map[string]any {
	scope := watchScopeFromRequest(r)
	clientLocal := parseClientLocalRecords(args.raw("localEntries"))
	clientRatings := parseClientRatings(args.raw("localRatings"))

	// ① 读取服务端本用户台账，并将浏览器旧 localStorage 记录/评分平滑迁入
	watchStoreMu.Lock()
	recs := b.loadWatchRecordsLocked(scope)
	days := b.loadWatchDaysLocked(scope)
	ratings := b.loadWatchRatingsLocked(scope)
	dirtyRecs := false
	dirtyDays := false
	dirtyRatings := false

	for _, lr := range clientLocal {
		prevLen := len(recs)
		recs = upsertWatchRecord(recs, lr)
		if len(recs) != prevLen {
			dirtyRecs = true
		}
		if recordWatchDay(days, lr.PlayedAt, watchSeriesKey(lr)) {
			dirtyDays = true
		}
	}
	for k, cr := range clientRatings {
		if k == "" || (cr.Score == 0 && strings.TrimSpace(cr.Review) == "") {
			continue
		}
		if cur, ok := ratings[k]; !ok || cr.UpdatedAt > cur.UpdatedAt {
			ratings[k] = cr
			dirtyRatings = true
		}
	}
	if dirtyRecs {
		b.saveWatchRecordsLocked(scope, recs)
	}
	if dirtyDays {
		b.saveWatchDaysLocked(scope, days)
	}
	if dirtyRatings {
		b.saveWatchRatingsLocked(scope, ratings)
	}
	// 复制出副本供后续无锁网络富化使用
	localCopy := make([]watchRecord, len(recs))
	copy(localCopy, recs)
	ratingsCopy := make(map[string]watchMyRating, len(ratings))
	for k, v := range ratings {
		ratingsCopy[k] = v
	}
	watchStoreMu.Unlock()

	// ② 拉取飞牛真实播放记录 GET /v/api/v1/play/list
	var fnosRaw any
	fnosOk := false
	fnosErr := ""
	if v, err := fnGet("/v/api/v1/play/list"); err != nil {
		fnosErr = err.Error()
	} else if code, hasCode := watchCodeField(v); hasCode && code != 0 {
		msg := cwStr(v, "msg", "message", "error")
		if msg == "" {
			msg = fmt.Sprintf("飞牛返回错误码 %d", code)
		}
		fnosErr = msg
	} else {
		fnosOk = true
		if d, ok := v["data"]; ok && d != nil {
			fnosRaw = d
		} else {
			fnosRaw = v
		}
	}

	// ③ 合并飞牛 play/list 与本地台账（同 guid 互补字段、时间优先、进度/时长取较大）
	merged := mergeWatchHistory(fnosRaw, localCopy)

	// ④ 若飞牛已连通：并发富化残缺本地条目 + 剧集「季 → 剧」seriesGuid + 竖版剧海报 + 电影缺图补全
	if fnosOk {
		enrichHistoryItems(merged, fnGet)
	}

	// ⑤ 过滤无效空壳旧脏条目（既无标题又无封面且查无此条目）与无封面个人视频（与桌面同口径）
	filtered := make([]map[string]any, 0, len(merged))
	for _, it := range merged {
		mt := cwStr(it, "type")
		poster := cwStr(it, "poster")
		title := cwStr(it, "title")
		if title == "" && poster == "" {
			continue
		}
		if !visibleInWatchHistory(mt, poster) {
			continue
		}
		filtered = append(filtered, it)
	}

	// ⑥ 把本次富化补齐的元数据回写至本用户服务端台账（让旧残缺条目永久自愈 + 同步日级热力图）
	if fnosOk && len(filtered) > 0 {
		watchStoreMu.Lock()
		curRecs := b.loadWatchRecordsLocked(scope)
		curDays := b.loadWatchDaysLocked(scope)
		recUpdated := false
		dayUpdated := false
		byGUID := map[string]int{}
		for i := range curRecs {
			byGUID[curRecs[i].GUID] = i
		}
		for _, it := range filtered {
			g := cwStr(it, "guid")
			if idx, ok := byGUID[g]; ok {
				r0 := curRecs[idx]
				changed := false
				if r0.Title == "" && cwStr(it, "title") != "" {
					r0.Title = cwStr(it, "title")
					changed = true
				}
				if r0.Poster == "" && cwStr(it, "poster") != "" {
					r0.Poster = cwStr(it, "poster")
					changed = true
				}
				if r0.MediaType == "" && cwStr(it, "type") != "" {
					r0.MediaType = cwStr(it, "type")
					changed = true
				}
				if r0.ParentGUID == "" && cwStr(it, "parentGuid") != "" {
					r0.ParentGUID = cwStr(it, "parentGuid")
					changed = true
				}
				if r0.SeriesGUID == "" && cwStr(it, "seriesGuid") != "" {
					r0.SeriesGUID = cwStr(it, "seriesGuid")
					changed = true
				}
				if r0.Episode == "" && cwStr(it, "episode") != "" {
					r0.Episode = cwStr(it, "episode")
					changed = true
				}
				if r0.TmdbID == "" && cwStr(it, "tmdbId") != "" {
					r0.TmdbID = cwStr(it, "tmdbId")
					changed = true
				}
				if r0.BgmID == "" && cwStr(it, "bgmId") != "" {
					r0.BgmID = cwStr(it, "bgmId")
					changed = true
				}
				if changed {
					r0.SeriesKey = watchSeriesKey(r0)
					curRecs[idx] = r0
					recUpdated = true
				}
			}
			if ts := watchInt64(it, "playedAt"); ts >= watchMinValidMS {
				wk := cwStr(it, "seriesGuid")
				if wk == "" {
					wk = g
				}
				if recordWatchDay(curDays, ts, wk) {
					dayUpdated = true
				}
			}
		}
		if recUpdated {
			b.saveWatchRecordsLocked(scope, curRecs)
		}
		if dayUpdated {
			b.saveWatchDaysLocked(scope, curDays)
		}
		days = curDays
		watchStoreMu.Unlock()
	}

	// ⑦ 按作品级聚合（同一部剧多集只出一张卡）
	aggregated := aggregateHistoryBySeries(filtered)

	// ⑧ 叠加本地手动元数据覆盖（metadata_overrides：标题/海报/TMDB/BGM 即刻生效）
	if b != nil && b.cfg != nil {
		applyMetaOverridesToHistory(aggregated, b.metaOverridesTable())
	}

	// ⑨ 贴入当前用户的个人评分与评语
	for _, it := range aggregated {
		k := cwStr(it, "guid")
		if mr, ok := ratingsCopy[k]; ok {
			it["myRating"] = mr.Score
			it["myReview"] = mr.Review
		}
	}

	// ⑩ 汇总日级热力图（持久化日级台账 ∪ 当前合并条目中带有效时间戳的记录）
	heat := heatDaysFromBuckets(days, nil)

	return map[string]any{
		"items":     aggregated,
		"fnosOk":    fnosOk,
		"fnosError": fnosErr,
		"heat":      heat,
	}
}

// mergeWatchHistory 合并本地记录与飞牛 play/list（纯函数，对齐 Rust history::merge）。
func mergeWatchHistory(fnosRaw any, local []watchRecord) []map[string]any {
	out := make([]map[string]any, 0, len(local)+32)
	idx := map[string]int{}

	for _, r := range local {
		g := strings.TrimSpace(r.GUID)
		if g == "" {
			continue
		}
		idx[g] = len(out)
		out = append(out, watchRecordToMap(r))
	}

	for _, raw := range fnosPlayListItems(fnosRaw) {
		m, ok := raw.(map[string]any)
		if !ok {
			continue
		}
		entry := fnosItemToHistoryEntry(m)
		g := cwStr(entry, "guid")
		if g == "" {
			continue
		}
		if pos, exists := idx[g]; exists {
			out[pos] = mergeSameGUIDEntry(out[pos], entry)
		} else {
			idx[g] = len(out)
			out = append(out, entry)
		}
	}

	// 时间倒序；无时间戳（playedAt=0）的飞牛条目保持 play/list 原始顺序沉底
	sort.SliceStable(out, func(i, j int) bool {
		return watchInt64(out[i], "playedAt") > watchInt64(out[j], "playedAt")
	})
	return out
}

func fnosPlayListItems(v any) []any {
	if v == nil {
		return nil
	}
	if arr, ok := v.([]any); ok {
		return arr
	}
	if m, ok := v.(map[string]any); ok {
		if arr, ok := m["list"].([]any); ok {
			return arr
		}
		if arr, ok := m["data"].([]any); ok {
			return arr
		}
		if dataMap, ok := m["data"].(map[string]any); ok {
			if arr, ok := dataMap["list"].([]any); ok {
				return arr
			}
		}
	}
	return nil
}

func watchRecordToMap(r watchRecord) map[string]any {
	src := r.Source
	if src == "" {
		src = "fnos"
	}
	return map[string]any{
		"guid":       r.GUID,
		"title":      r.Title,
		"episode":    r.Episode,
		"poster":     r.Poster,
		"tmdbId":     r.TmdbID,
		"bgmId":      r.BgmID,
		"type":       r.MediaType,
		"playedAt":   r.PlayedAt,
		"source":     src,
		"sourceName": r.SourceName,
		"parentGuid": r.ParentGUID,
		"seriesGuid": r.SeriesGUID,
		"progress":   clamp01(r.Progress),
		"durationMs": r.DurationMS,
		"watchedMs":  r.WatchedMS,
		"finished":   r.Finished,
	}
}

// fnosItemToHistoryEntry 将飞牛 /v/api/v1/play/list 单条映射为统一观影历史条目（对齐 Rust fnos_to_json）。
func fnosItemToHistoryEntry(it map[string]any) map[string]any {
	tvTitle := cwStr(it, "tv_title", "tvTitle")
	title := tvTitle
	if title == "" {
		title = cwStr(it, "title")
	}
	season := int64(watchNum(it, "season_number", "seasonNumber"))
	ep := int64(watchNum(it, "episode_number", "episodeNumber"))
	ts := watchNum(it, "ts")
	dur := watchNum(it, "duration", "runtime")
	watched := watchNum(it, "watched") == 1
	if b, ok := it["watched"].(bool); ok && b {
		watched = true
	}
	var prog float64
	if dur > 0 {
		prog = clamp01(ts / dur)
	}
	if watched || prog >= watchFinishedThreshold {
		if watched {
			prog = 1
		}
	}
	tm, bg := parseTrimIDsStrict(cwStr(it, "trim_id", "trimId"))
	if tm == "" {
		tm = cwStr(it, "tmdb_id", "tmdbId")
	}
	if bg == "" {
		bg = cwStr(it, "bgm_id", "bgmId")
	}
	poster := pickHistoryPoster(it)
	var durMS int64
	if dur > 0 {
		durMS = int64(math.Round(dur * 1000))
	}
	return map[string]any{
		"guid":       cwStr(it, "guid"),
		"title":      title,
		"episode":    watchEpisodeLabel(season, ep),
		"poster":     poster,
		"tmdbId":     tm,
		"bgmId":      bg,
		"type":       cwStr(it, "type"),
		"playedAt":   parseFnosPlayedAt(it),
		"source":     "fnos",
		"sourceName": "",
		"parentGuid": cwStr(it, "parent_guid", "parentGuid"),
		"seriesGuid": cwStr(it, "series_guid", "seriesGuid", "tv_guid", "tvGuid"),
		"progress":   prog,
		"durationMs": durMS,
		"watchedMs":  int64(0),
		"finished":   watched,
	}
}

func mergeSameGUIDEntry(existing, incoming map[string]any) map[string]any {
	keepIncoming := watchInt64(incoming, "playedAt") > watchInt64(existing, "playedAt")
	var keep, other map[string]any
	if keepIncoming {
		keep = cloneAnyMap(incoming)
		other = existing
	} else {
		keep = cloneAnyMap(existing)
		other = incoming
	}
	for _, k := range []string{
		"title", "episode", "poster", "tmdbId", "bgmId", "type", "sourceName", "parentGuid", "seriesGuid",
	} {
		if cwStr(keep, k) == "" {
			if v := cwStr(other, k); v != "" {
				keep[k] = v
			}
		}
	}
	// 来源优先标记为 fnos（当双方之一来自飞牛且非在线源时）
	if cwStr(keep, "source") == "local" && cwStr(other, "source") == "fnos" {
		keep["source"] = "fnos"
	}
	pKeep := watchNum(keep, "progress")
	pOther := watchNum(other, "progress")
	if pOther > pKeep {
		keep["progress"] = clamp01(pOther)
	}
	dKeep := watchInt64(keep, "durationMs")
	dOther := watchInt64(other, "durationMs")
	if dOther > dKeep {
		keep["durationMs"] = dOther
	}
	wKeep := watchInt64(keep, "watchedMs")
	wOther := watchInt64(other, "watchedMs")
	if wOther > wKeep {
		keep["watchedMs"] = wOther
	}
	fin := watchBool(keep, "finished") || watchBool(other, "finished")
	keep["finished"] = fin
	if fin && watchNum(keep, "progress") < 1 {
		keep["progress"] = 1.0
	}
	return keep
}

// enrichHistoryItems 三级并发富化（均带 30 分钟内存缓存与并发/预算闸门）：
//   1. 残缺本地条目 / 缺封面的电影条目 → GET /v/api/v1/item/{guid} 补齐元数据与封面；
//   2. 剧集（Episode/TV/Season）且有 parentGuid → GET /v/api/v1/item/{parentGuid} 取剧 seriesGuid + 竖版季海报；
//   3. 剧集拿到 seriesGuid 后若仍缺封面、缺锚点 ID 或标题仍是空/"Season N" → GET /v/api/v1/item/{seriesGuid} 补剧级竖版海报与剧名。
func enrichHistoryItems(items []map[string]any, fnGet func(string) (map[string]any, error)) {
	if len(items) == 0 || fnGet == nil {
		return
	}
	budget := enrichMaxFetches
	var budgetMu sync.Mutex

	fetchItemCached := func(guid string) map[string]any {
		g := strings.TrimSpace(guid)
		if g == "" || strings.HasPrefix(g, "webrs:") {
			return nil
		}
		now := time.Now()
		watchItemCacheMu.RLock()
		if ce, ok := watchItemCache[g]; ok && now.Before(ce.expiresAt) {
			watchItemCacheMu.RUnlock()
			return ce.data
		}
		watchItemCacheMu.RUnlock()

		budgetMu.Lock()
		if budget <= 0 {
			budgetMu.Unlock()
			return nil
		}
		budget--
		budgetMu.Unlock()

		v, err := fnGet("/v/api/v1/item/" + g)
		if err != nil || v == nil {
			return nil
		}
		if code, hasCode := watchCodeField(v); hasCode && code != 0 {
			return nil
		}
		inner, ok := v["data"].(map[string]any)
		if !ok || inner == nil {
			inner = v
		}
		watchItemCacheMu.Lock()
		if len(watchItemCache) >= watchItemCacheMax {
			watchItemCache = map[string]watchItemCacheEntry{}
		}
		watchItemCache[g] = watchItemCacheEntry{data: inner, expiresAt: time.Now().Add(watchItemCacheTTL)}
		watchItemCacheMu.Unlock()
		return inner
	}

	runConcurrent := func(guids []string) map[string]map[string]any {
		uniq := map[string]struct{}{}
		list := make([]string, 0, len(guids))
		for _, g := range guids {
			g = strings.TrimSpace(g)
			if g == "" || strings.HasPrefix(g, "webrs:") {
				continue
			}
			if _, seen := uniq[g]; !seen {
				uniq[g] = struct{}{}
				list = append(list, g)
			}
		}
		res := make(map[string]map[string]any, len(list))
		if len(list) == 0 {
			return res
		}
		var resMu sync.Mutex
		sem := make(chan struct{}, enrichConcurrency)
		var wg sync.WaitGroup
		for _, g := range list {
			wg.Add(1)
			sem <- struct{}{}
			go func(id string) {
				defer wg.Done()
				defer func() { <-sem }()
				if data := fetchItemCached(id); data != nil {
					resMu.Lock()
					res[id] = data
					resMu.Unlock()
				}
			}(g)
		}
		wg.Wait()
		return res
	}

	// Pass 1：补齐残缺本地记录（缺 title / type / poster / parentGuid）以及缺封面的电影条目
	var selfNeed []string
	for _, it := range items {
		if cwStr(it, "source") == "webrs" {
			continue
		}
		g := cwStr(it, "guid")
		mt := cwStr(it, "type")
		if g == "" {
			continue
		}
		if cwStr(it, "title") == "" || mt == "" ||
			(strings.EqualFold(mt, "movie") && (cwStr(it, "poster") == "" || cwStr(it, "tmdbId") == "")) {
			selfNeed = append(selfNeed, g)
		}
	}
	if len(selfNeed) > 0 {
		fetched := runConcurrent(selfNeed)
		for _, it := range items {
			g := cwStr(it, "guid")
			if detail, ok := fetched[g]; ok {
				applySelfItemDetail(it, detail)
			}
		}
	}

	// Pass 2：剧集「季 → 剧」富化（取剧 seriesGuid + 竖版季海报 + 锚点 ID）
	gotVertical := map[int]bool{}
	var seasonNeed []string
	for _, it := range items {
		if cwStr(it, "source") == "webrs" {
			continue
		}
		parent := cwStr(it, "parentGuid")
		if parent == "" {
			continue
		}
		if !isEpisodicType(cwStr(it, "type")) {
			continue
		}
		seasonNeed = append(seasonNeed, parent)
	}
	if len(seasonNeed) > 0 {
		fetched := runConcurrent(seasonNeed)
		for idx, it := range items {
			parent := cwStr(it, "parentGuid")
			if season, ok := fetched[parent]; ok && isEpisodicType(cwStr(it, "type")) {
				if applySeasonEnrich(it, season) {
					gotVertical[idx] = true
				}
			}
		}
	}

	// Pass 3：剧级兜底富化（季条目缺竖版海报 / 缺剧名 / 缺锚点 ID 时，再查剧本身 /item/{seriesGuid}）
	var seriesNeed []string
	for idx, it := range items {
		if cwStr(it, "source") == "webrs" {
			continue
		}
		sg := cwStr(it, "seriesGuid")
		if sg == "" {
			continue
		}
		title := cwStr(it, "title")
		if !gotVertical[idx] || cwStr(it, "poster") == "" ||
			title == "" || isGenericSeasonTitle(title) ||
			(cwStr(it, "tmdbId") == "" && cwStr(it, "bgmId") == "") {
			seriesNeed = append(seriesNeed, sg)
		}
	}
	if len(seriesNeed) > 0 {
		fetched := runConcurrent(seriesNeed)
		for idx, it := range items {
			sg := cwStr(it, "seriesGuid")
			if series, ok := fetched[sg]; ok {
				applySeriesFallbackEnrich(it, series, !gotVertical[idx])
			}
		}
	}
}

func applySelfItemDetail(it, detail map[string]any) {
	if cwStr(it, "title") == "" {
		if t := cwStr(detail, "tv_title", "tvTitle", "title"); t != "" {
			it["title"] = t
		}
	}
	if cwStr(it, "type") == "" {
		if mt := cwStr(detail, "type"); mt != "" {
			it["type"] = mt
		}
	}
	if cwStr(it, "parentGuid") == "" {
		if pg := cwStr(detail, "parent_guid", "parentGuid"); pg != "" {
			it["parentGuid"] = pg
		}
	}
	if cwStr(it, "seriesGuid") == "" {
		if sg := cwStr(detail, "series_guid", "seriesGuid", "tv_guid", "tvGuid"); sg != "" {
			it["seriesGuid"] = sg
		}
	}
	if cwStr(it, "episode") == "" {
		ep := watchEpisodeLabel(
			int64(watchNum(detail, "season_number", "seasonNumber")),
			int64(watchNum(detail, "episode_number", "episodeNumber")),
		)
		if ep != "" {
			it["episode"] = ep
		}
	}
	if p := pickVerticalPoster(detail); p != "" {
		if cwStr(it, "poster") == "" || strings.EqualFold(cwStr(it, "type"), "movie") {
			it["poster"] = p
		}
	}
	if dur := watchNum(detail, "duration", "runtime"); dur > 0 && watchInt64(it, "durationMs") == 0 {
		it["durationMs"] = int64(math.Round(dur * 1000))
	}
	applyTrimIDsFromObj(it, detail)
}

func applySeasonEnrich(it, season map[string]any) bool {
	// 如果父条目本身就是 TV/Series（某些非标准两层结构），那么 parentGuid 直接就是剧 guid
	seasonType := cwStr(season, "type")
	if strings.EqualFold(seasonType, "tv") || strings.EqualFold(seasonType, "tvseries") {
		if pg := cwStr(it, "parentGuid"); pg != "" {
			it["seriesGuid"] = pg
		}
		if t := cwStr(season, "title", "tv_title", "tvTitle"); t != "" && (cwStr(it, "title") == "" || isGenericSeasonTitle(cwStr(it, "title"))) {
			it["title"] = t
		}
	} else {
		if sg := cwStr(season, "parent_guid", "parentGuid"); sg != "" {
			it["seriesGuid"] = sg
		}
		if t := cwStr(season, "tv_title", "tvTitle"); t != "" && (cwStr(it, "title") == "" || isGenericSeasonTitle(cwStr(it, "title"))) {
			it["title"] = t
		}
	}
	// 用季的竖版海报覆盖集的横版剧照（对齐 Rust apply_enrich）
	gotPoster := false
	if p := pickVerticalPoster(season); p != "" {
		it["poster"] = p
		gotPoster = true
	}
	applyTrimIDsFromObj(it, season)
	return gotPoster
}

func applySeriesFallbackEnrich(it, series map[string]any, allowOverwritePoster bool) {
	if p := pickVerticalPoster(series); p != "" && (allowOverwritePoster || cwStr(it, "poster") == "") {
		it["poster"] = p
	}
	if t := cwStr(series, "title", "tv_title", "tvTitle"); t != "" {
		cur := cwStr(it, "title")
		if cur == "" || isGenericSeasonTitle(cur) {
			it["title"] = t
		}
	}
	applyTrimIDsFromObj(it, series)
}

func applyTrimIDsFromObj(it, obj map[string]any) {
	if trim := cwStr(obj, "trim_id", "trimId"); trim != "" {
		tm, bg := parseTrimIDsStrict(trim)
		if tm != "" && cwStr(it, "tmdbId") == "" {
			it["tmdbId"] = tm
		}
		if bg != "" && cwStr(it, "bgmId") == "" {
			it["bgmId"] = bg
		}
	}
	if tm := cwStr(obj, "tmdb_id", "tmdbId"); tm != "" && cwStr(it, "tmdbId") == "" {
		it["tmdbId"] = tm
	}
	if bg := cwStr(obj, "bgm_id", "bgmId"); bg != "" && cwStr(it, "bgmId") == "" {
		it["bgmId"] = bg
	}
}

// aggregateHistoryBySeries 按作品级（seriesGuid || guid）聚合观影记录（纯函数，对齐 Rust aggregate_by_series）。
func aggregateHistoryBySeries(items []map[string]any) []map[string]any {
	order := make([]string, 0, len(items))
	groups := make(map[string][]map[string]any, len(items))

	for _, it := range items {
		series := cwStr(it, "seriesGuid")
		guid := cwStr(it, "guid")
		key := series
		if key == "" {
			key = guid
		}
		if key == "" {
			continue
		}
		if _, ok := groups[key]; !ok {
			order = append(order, key)
		}
		groups[key] = append(groups[key], it)
	}

	out := make([]map[string]any, 0, len(order))
	for _, key := range order {
		g := groups[key]
		if len(g) == 0 {
			continue
		}
		sort.SliceStable(g, func(i, j int) bool {
			return watchInt64(g[i], "playedAt") > watchInt64(g[j], "playedAt")
		})
		firstNonEmpty := func(field string) string {
			for _, v := range g {
				if s := cwStr(v, field); s != "" {
					return s
				}
			}
			return ""
		}
		isMovie := false
		for _, v := range g {
			if strings.EqualFold(cwStr(v, "type"), "movie") {
				isMovie = true
				break
			}
		}
		mediaType := "Movie"
		if !isMovie {
			mediaType = firstNonEmpty("type")
			if mediaType == "" && cwStr(g[0], "seriesGuid") != "" {
				mediaType = "TV"
			}
		}
		source := firstNonEmpty("source")
		if source == "" || source == "local" {
			source = "fnos"
		}

		// 不同集号标签数（"看过几集"；电影为 0）
		epSet := map[string]struct{}{}
		for _, v := range g {
			if ep := cwStr(v, "episode"); ep != "" {
				epSet[ep] = struct{}{}
			}
		}
		epCount := len(epSet)
		if isMovie {
			epCount = 0
		}

		latest := g[0]
		var maxPlayedAt, maxDurMS int64
		anyFinished := false
		sessions := make([]map[string]any, 0, len(g))
		for _, v := range g {
			pa := watchInt64(v, "playedAt")
			if pa > maxPlayedAt {
				maxPlayedAt = pa
			}
			dm := watchInt64(v, "durationMs")
			if dm > maxDurMS {
				maxDurMS = dm
			}
			if watchBool(v, "finished") {
				anyFinished = true
			}
			sessions = append(sessions, map[string]any{
				"playedAt": pa,
				"episode":  cwStr(v, "episode"),
				"progress": clamp01(watchNum(v, "progress")),
			})
		}
		latestProg := clamp01(watchNum(latest, "progress"))
		if watchBool(latest, "finished") && latestProg < 1 {
			latestProg = 1
		}
		seriesGUID := ""
		if !isMovie {
			seriesGUID = firstNonEmpty("seriesGuid")
		}
		out = append(out, map[string]any{
			"guid":         key,
			"seriesGuid":   seriesGUID,
			"title":        firstNonEmpty("title"),
			"episode":      cwStr(latest, "episode"),
			"episodeCount": epCount,
			"poster":       firstNonEmpty("poster"),
			"tmdbId":       firstNonEmpty("tmdbId"),
			"bgmId":        firstNonEmpty("bgmId"),
			"type":         mediaType,
			"playedAt":     maxPlayedAt,
			"source":       source,
			"sourceName":   firstNonEmpty("sourceName"),
			"progress":     latestProg,
			"durationMs":   maxDurMS,
			"finished":     anyFinished,
			"sessions":     sessions,
		})
	}

	sort.SliceStable(out, func(i, j int) bool {
		return watchInt64(out[i], "playedAt") > watchInt64(out[j], "playedAt")
	})
	return out
}

// applyMetaOverridesToHistory 将用户手动元数据覆盖叠加到观影记录作品卡上（对齐 Rust metadata_override::apply_to_items）。
func applyMetaOverridesToHistory(items []map[string]any, overrides map[string]map[string]any) {
	if len(overrides) == 0 {
		return
	}
	for _, it := range items {
		key := cwStr(it, "seriesGuid")
		if key == "" {
			key = cwStr(it, "guid")
		}
		choice, ok := overrides[key]
		if !ok || choice == nil {
			continue
		}
		if t := cwStr(choice, "title"); t != "" {
			it["title"] = t
		}
		if p := cwStr(choice, "poster"); p != "" {
			it["poster"] = p
		}
		src := strings.ToLower(cwStr(choice, "source"))
		id := cwStr(choice, "id")
		if id != "" {
			if src == "tmdb" {
				it["tmdbId"] = id
			} else if src == "bgm" || src == "bangumi" {
				it["bgmId"] = id
			}
		}
	}
}

func heatDaysFromBuckets(days map[string]*watchDayBucket, yearSet map[int]bool) []map[string]any {
	out := make([]map[string]any, 0, len(days))
	for k, bk := range days {
		if bk == nil || bk.Count <= 0 {
			continue
		}
		parts := strings.Split(k, "-")
		if len(parts) != 3 {
			continue
		}
		y, err1 := strconv.Atoi(parts[0])
		m0, err2 := strconv.Atoi(parts[1])
		d, err3 := strconv.Atoi(parts[2])
		if err1 != nil || err2 != nil || err3 != nil || y < 2000 {
			continue
		}
		if yearSet != nil {
			yearSet[y] = true
		}
		out = append(out, map[string]any{
			"y":     y,
			"m0":    m0,
			"d":     d,
			"count": bk.Count,
		})
	}
	sort.Slice(out, func(i, j int) bool {
		yi, yj := out[i]["y"].(int), out[j]["y"].(int)
		if yi != yj {
			return yi < yj
		}
		mi, mj := out[i]["m0"].(int), out[j]["m0"].(int)
		if mi != mj {
			return mi < mj
		}
		return out[i]["d"].(int) < out[j]["d"].(int)
	})
	return out
}

// visibleInWatchHistory 个人视频（Video/Directory）缺封面时不入作品列表（与桌面 Rust 一致）。
func visibleInWatchHistory(mediaType, poster string) bool {
	if (strings.EqualFold(mediaType, "Video") || strings.EqualFold(mediaType, "Directory")) && strings.TrimSpace(poster) == "" {
		return false
	}
	return true
}

func isEpisodicType(t string) bool {
	if t == "" {
		return false
	}
	low := strings.ToLower(strings.TrimSpace(t))
	return strings.Contains(low, "episode") || low == "tv" || low == "season" || low == "tvseries"
}

func isGenericSeasonTitle(t string) bool {
	low := strings.ToLower(strings.TrimSpace(t))
	if strings.HasPrefix(low, "season ") || strings.HasPrefix(low, "special") {
		return true
	}
	return strings.HasPrefix(t, "第") && (strings.HasSuffix(t, "季") || strings.HasSuffix(t, "集"))
}

// pickHistoryPoster 从 play/list 单条中提取最佳封面（posters → poster → still_path → backdrop）。
func pickHistoryPoster(it map[string]any) string {
	for _, k := range []string{"posters", "poster", "still_path", "backdrop", "backdrops"} {
		if p := pickImg(it[k]); p != "" {
			return p
		}
	}
	return ""
}

// pickVerticalPoster 从季/剧/电影详情中优先提取竖版海报（posters → poster → series_poster）。
func pickVerticalPoster(obj map[string]any) string {
	for _, k := range []string{"posters", "poster", "series_poster", "seriesPoster"} {
		if p := pickImg(obj[k]); p != "" {
			return p
		}
	}
	return ""
}

// watchEpisodeLabel 季集号 → "S2E1" / "第5集" / ""（对齐 Rust history::episode_label）。
func watchEpisodeLabel(season, episode int64) string {
	if season > 0 && episode > 0 {
		return fmt.Sprintf("S%dE%d", season, episode)
	}
	if episode > 0 {
		return fmt.Sprintf("第%d集", episode)
	}
	return ""
}

// parseTrimIDsStrict 严格解析飞牛 trim_id（tm12345 / bg12345 / tm12345-bg67890 / 纯数字按 TMDB 兜底）。
func parseTrimIDsStrict(trim string) (string, string) {
	t := strings.TrimSpace(trim)
	if t == "" {
		return "", ""
	}
	isDigits := func(s string) bool {
		if s == "" {
			return false
		}
		for i := 0; i < len(s); i++ {
			if s[i] < '0' || s[i] > '9' {
				return false
			}
		}
		return true
	}
	var tm, bg string
	for _, part := range strings.FieldsFunc(t, func(r rune) bool { return r == '-' || r == '_' || r == ',' }) {
		p := strings.ToLower(strings.TrimSpace(part))
		switch {
		case strings.HasPrefix(p, "tm") && tm == "":
			rest := strings.TrimPrefix(p, "tm")
			if isDigits(rest) {
				tm = rest
			}
		case strings.HasPrefix(p, "bg") && bg == "":
			rest := strings.TrimPrefix(p, "bg")
			if isDigits(rest) {
				bg = rest
			}
		case isDigits(p) && tm == "":
			tm = p
		}
	}
	return tm, bg
}

// parseFnosPlayedAt 解析飞牛条目时间戳（ms）；绝不读取进度秒 ts / watched_ts。
func parseFnosPlayedAt(item map[string]any) int64 {
	for _, k := range []string{
		"lastPlayed", "last_played", "lastPlayedAt", "last_played_at",
		"watchedAt", "watched_at", "updateTime", "update_time", "updatedAt", "updated_at",
	} {
		v, ok := item[k]
		if !ok || v == nil {
			continue
		}
		var n int64
		switch val := v.(type) {
		case float64:
			n = int64(val)
		case int64:
			n = val
		case int:
			n = int64(val)
		case json.Number:
			if parsed, err := val.Int64(); err == nil {
				n = parsed
			}
		case string:
			s := strings.TrimSpace(val)
			if parsed, err := strconv.ParseInt(s, 10, 64); err == nil {
				n = parsed
			} else if t, err := time.Parse(time.RFC3339, s); err == nil {
				n = t.UnixMilli()
			}
		}
		if n <= 0 {
			continue
		}
		if n < 1_000_000_000_000 {
			n *= 1000
		}
		if n >= watchMinValidMS {
			return n
		}
	}
	return 0
}

func parseClientLocalRecords(raw json.RawMessage) []watchRecord {
	if len(raw) < 2 {
		return nil
	}
	var list []map[string]any
	if json.Unmarshal(raw, &list) != nil {
		return nil
	}
	out := make([]watchRecord, 0, len(list))
	for _, m := range list {
		g := cwStr(m, "guid")
		if g == "" {
			continue
		}
		posMS := watchInt64(m, "positionMs", "watchedMs")
		durMS := watchInt64(m, "durationMs")
		prog := watchNum(m, "progress")
		if prog <= 0 && durMS > 0 && posMS > 0 {
			prog = clamp01(float64(posMS) / float64(durMS))
		}
		fin := watchBool(m, "finished") || (durMS > 0 && prog >= watchFinishedThreshold)
		if fin {
			prog = 1
		}
		tvTitle := cwStr(m, "tvTitle", "tv_title")
		title := tvTitle
		if title == "" {
			title = cwStr(m, "title")
		}
		ep := cwStr(m, "episode")
		if ep == "" && tvTitle != "" && cwStr(m, "title") != "" && cwStr(m, "title") != tvTitle {
			ep = cwStr(m, "title")
		}
		playedAt := watchInt64(m, "updatedAt", "playedAt")
		if playedAt > 0 && playedAt < 1_000_000_000_000 {
			playedAt *= 1000
		}
		if playedAt < watchMinValidMS {
			playedAt = 0
		}
		src := cwStr(m, "source")
		if src == "" || src == "local" {
			if strings.HasPrefix(g, "webrs:") {
				src = "webrs"
			} else {
				src = "fnos"
			}
		}
		out = append(out, watchRecord{
			GUID:       g,
			Title:      title,
			Episode:    ep,
			Poster:     cwStr(m, "poster"),
			TmdbID:     cwStr(m, "tmdbId"),
			BgmID:      cwStr(m, "bgmId"),
			MediaType:  cwStr(m, "type"),
			PlayedAt:   playedAt,
			Source:     src,
			ParentGUID: cwStr(m, "parentGuid"),
			SeriesGUID: cwStr(m, "seriesGuid"),
			DurationMS: durMS,
			WatchedMS:  posMS,
			Progress:   clamp01(prog),
			Finished:   fin,
		})
	}
	return out
}

func parseClientRatings(raw json.RawMessage) map[string]watchMyRating {
	out := map[string]watchMyRating{}
	if len(raw) < 2 {
		return out
	}
	_ = json.Unmarshal(raw, &out)
	return out
}

func watchNum(m map[string]any, keys ...string) float64 {
	for _, k := range keys {
		v, ok := m[k]
		if !ok || v == nil {
			continue
		}
		switch val := v.(type) {
		case float64:
			return val
		case int:
			return float64(val)
		case int64:
			return float64(val)
		case json.Number:
			if f, err := val.Float64(); err == nil {
				return f
			}
		case string:
			if f, err := strconv.ParseFloat(strings.TrimSpace(val), 64); err == nil {
				return f
			}
		}
	}
	return 0
}

func watchInt64(m map[string]any, keys ...string) int64 {
	return int64(math.Round(watchNum(m, keys...)))
}

func watchBool(m map[string]any, key string) bool {
	v, ok := m[key]
	if !ok || v == nil {
		return false
	}
	switch val := v.(type) {
	case bool:
		return val
	case float64:
		return val != 0
	case int:
		return val != 0
	}
	return false
}

func watchCodeField(v map[string]any) (int, bool) {
	raw, ok := v["code"]
	if !ok || raw == nil {
		return 0, false
	}
	switch val := raw.(type) {
	case float64:
		return int(val), true
	case int:
		return val, true
	case int64:
		return int(val), true
	}
	return 0, false
}

func clamp01(v float64) float64 {
	if math.IsNaN(v) || math.IsInf(v, 0) || v < 0 {
		return 0
	}
	if v > 1 {
		return 1
	}
	return v
}

func cloneAnyMap(src map[string]any) map[string]any {
	dst := make(map[string]any, len(src))
	for k, v := range src {
		dst[k] = v
	}
	return dst
}
