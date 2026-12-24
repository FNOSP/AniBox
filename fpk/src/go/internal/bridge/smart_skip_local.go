// Package bridge —— smart_skip_local.go：NAS 本地媒体文件严格鉴别与高速并发筛选/按季分析接口。
//
// 核心原则：片头片尾音频指纹分析仅针对 NAS 本机真实硬盘文件（ext4/btrfs/xfs/zfs 等），
// 严格排除 115 / 阿里云盘 / 夸克 / 百度网盘 / STRM / CloudDrive / Alist / OpenList / WebDAV / SMB / NFS / FUSE 远程挂载。
// 性能优化：全库筛选仅查飞牛纯本地数据库接口 stream/list（绝不调用会触发网盘取直链的 /v/api/v1/stream），
// 配合 8 并发 worker 池与服务端扫描结果缓存，1~2 秒完成筛选、二次进入 0ms 秒开。
package bridge

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"sort"
	"strings"
	"sync"
	"time"
)

type localScanCache struct {
	mu        sync.Mutex
	updatedAt time.Time
	local     []LocalSeriesEntry
	excluded  []ExcludedSeriesEntry
}

var globalLocalScanCache localScanCache

// classifyLocalMediaPath 对单个文件路径与可选飞牛元数据执行四重本地磁盘鉴别：
//  1. 路径格式：必须为 / 开头的本机绝对路径，排除 URL 与 .strm；
//  2. 飞牛云盘元数据：排除 cloud_storage_info / direct_link_qualities / .strm；
//  3. Linux /proc/self/mountinfo 挂载文件系统检查：排除 fuse* / rclone / clouddrive / alist / webdav / smb / cifs / nfs 等；
//  4. 本地文件存在性：os.Stat 确认本机磁盘文件真实存在且非目录（网盘挂载无本机物理路径直接淘汰）。
func classifyLocalMediaPath(filePath string, streamMeta map[string]any) (isLocal bool, fsType string, reason string) {
	if streamMeta != nil && isStreamCloudOrRemote(streamMeta) {
		return false, "cloud", "飞牛网盘/STRM 挂载"
	}
	fp := strings.TrimSpace(filePath)
	if fp == "" {
		return false, "", "网盘或无本机路径"
	}
	low := strings.ToLower(fp)
	if strings.Contains(low, "://") {
		return false, "url", "远程 URL 链接"
	}
	if strings.HasSuffix(low, ".strm") {
		return false, "strm", "STRM 远程索引文件"
	}
	if !strings.HasPrefix(fp, "/") {
		return false, "", "非本机绝对路径"
	}
	fsType = detectMountFsTypeFromProc(fp)
	if isNetworkOrVirtualFsType(fsType) {
		return false, fsType, fmt.Sprintf("网盘/远程挂载 (%s)", fsType)
	}
	info, err := os.Stat(fp)
	if err != nil {
		return false, fsType, "非本机磁盘文件或无读取权限"
	}
	if info.IsDir() {
		return false, fsType, "路径指向目录"
	}
	if fsType == "" {
		fsType = "local"
	}
	return true, fsType, ""
}

// probeEpisodeLocalFast 仅通过飞牛纯本地数据库接口 /v/api/v1/stream/list/{epGuid}
// 毫秒级获取文件路径并完成本地硬盘鉴别（不调用慢速的 /v/api/v1/stream 避免触发网盘取直链）。
func (b *Bridge) probeEpisodeLocalFast(
	fnGet func(string) (map[string]any, error),
	epGUID string,
) (filePath string, duration float64, isLocal bool, fsType string, reason string) {
	raw, err := fnGet("/v/api/v1/stream/list/" + epGUID)
	if err != nil || !fnRespOK(raw) {
		return "", 0, false, "", "获取媒体流列表失败"
	}
	data := fnRespData(raw)
	if data == nil {
		return "", 0, false, "", "媒体流列表为空"
	}
	// 检查返回体是否自带云盘标识
	if isStreamCloudOrRemote(data) {
		return "", 0, false, "cloud", "飞牛网盘/STRM 挂载"
	}
	files, _ := data["files"].([]any)
	for _, el := range files {
		f, ok := el.(map[string]any)
		if !ok {
			continue
		}
		if numAt(f, "cloud_storage_type") > 0 || strAt(f, "cloud_storage_name") != "" {
			return "", 0, false, "cloud", "飞牛网盘文件"
		}
		fp := mvStr(f, "path", "file_path", "filepath", "full_path")
		dur := float64(mvInt64(f, "duration"))
		if fp != "" {
			filePath = fp
			duration = dur
			break
		}
	}
	okLocal, fs, rsn := classifyLocalMediaPath(filePath, nil)
	return filePath, duration, okLocal, fs, rsn
}

// LocalSeasonEntry 本地可分析的季摘要。
type LocalSeasonEntry struct {
	SeasonGUID    string `json:"seasonGuid"`
	SeasonNumber  int    `json:"seasonNumber"`
	Title         string `json:"title"`
	EpisodeCount  int    `json:"episodeCount"`
	AnalyzedCount int    `json:"analyzedCount"`
	FsType        string `json:"fsType"`
}

// LocalSeriesEntry 本地可分析的剧集摘要。
type LocalSeriesEntry struct {
	SeriesGUID string             `json:"seriesGuid"`
	Title      string             `json:"title"`
	Poster     string             `json:"poster,omitempty"`
	Year       string             `json:"year,omitempty"`
	FsType     string             `json:"fsType"`
	Seasons    []LocalSeasonEntry `json:"seasons"`
}

// ExcludedSeriesEntry 被排除的网盘/远程剧集条目。
type ExcludedSeriesEntry struct {
	SeriesGUID string `json:"seriesGuid"`
	Title      string `json:"title"`
	Reason     string `json:"reason"`
}

func extractSliceOfMaps(raw map[string]any) []map[string]any {
	var out []map[string]any
	if raw == nil {
		return out
	}
	switch d := raw["data"].(type) {
	case []any:
		for _, x := range d {
			if m, ok := x.(map[string]any); ok {
				out = append(out, m)
			}
		}
	case map[string]any:
		if arr, ok := d["list"].([]any); ok {
			for _, x := range arr {
				if m, ok := x.(map[string]any); ok {
					out = append(out, m)
				}
			}
		}
	}
	return out
}

// refreshAnalyzedCounts 用最新已落盘分段数刷新缓存中的 AnalyzedCount。
func (b *Bridge) refreshAnalyzedCounts(list []LocalSeriesEntry) []LocalSeriesEntry {
	b.smartSkip.mu.Lock()
	b.loadSmartSkipLocked()
	bySeason := make(map[string]int)
	for _, seg := range b.smartSkip.segments {
		if seg != nil && seg.SeasonGUID != "" {
			bySeason[seg.SeasonGUID]++
		}
	}
	b.smartSkip.mu.Unlock()

	out := make([]LocalSeriesEntry, len(list))
	for i, s := range list {
		cp := s
		cp.Seasons = make([]LocalSeasonEntry, len(s.Seasons))
		for j, sea := range s.Seasons {
			sc := sea
			if c := bySeason[sea.SeasonGUID]; c > sc.AnalyzedCount {
				sc.AnalyzedCount = c
			}
			cp.Seasons[j] = sc
		}
		out[i] = cp
	}
	return out
}

// authedFnOSCallForAnalysis 优先使用当前请求 Cookie，其次回退 NAS 服务端持久化的飞牛 token（供外部客户端 /api/v1 调用）。
func (b *Bridge) authedFnOSCallForAnalysis(r *http.Request) (fnOSCall, bool) {
	if call, ok := b.authedFnOSCall(r); ok {
		return call, true
	}
	if tok := strings.TrimSpace(b.serverFnToken()); tok != "" {
		return buildFnOSCallWithToken(r, tok), true
	}
	return fnOSCall{}, false
}

// handleWebSmartSkipScanLocal 并发扫描飞牛媒体库中的剧集，高速区分 NAS 本地硬盘剧集与网盘/STRM 剧集。
// 支持缓存（10 分钟内秒开），传 {"force": true} 强制重新扫描。
func (b *Bridge) handleWebSmartSkipScanLocal(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost && r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var reqBody struct {
		Force bool `json:"force"`
	}
	if r.Method == http.MethodPost && r.Body != nil {
		_ = json.NewDecoder(io.LimitReader(r.Body, 4096)).Decode(&reqBody)
	}
	if r.URL.Query().Get("force") == "1" {
		reqBody.Force = true
	}
	b.serveSmartSkipScanLocal(w, r, reqBody.Force, false)
}

func (b *Bridge) serveSmartSkipScanLocal(w http.ResponseWriter, r *http.Request, force bool, v1Wrap bool) {
	writeResult := func(payload map[string]any) {
		if v1Wrap {
			writeClientAPIJSON(w, payload)
		} else {
			writeJSON(w, http.StatusOK, payload)
		}
	}
	writeFail := func(httpCode, apiCode int, msg string) {
		if v1Wrap {
			writeClientAPIError(w, httpCode, apiCode, msg)
		} else {
			writeErr(w, httpCode, msg)
		}
	}

	// 命中 10 分钟内缓存直接 0ms 返回
	if !force {
		globalLocalScanCache.mu.Lock()
		cachedFresh := !globalLocalScanCache.updatedAt.IsZero() && time.Since(globalLocalScanCache.updatedAt) < 10*time.Minute
		cachedLocal := globalLocalScanCache.local
		cachedExcl := globalLocalScanCache.excluded
		globalLocalScanCache.mu.Unlock()
		if cachedFresh {
			refreshed := b.refreshAnalyzedCounts(cachedLocal)
			writeResult(map[string]any{
				"ok":             true,
				"cached":         true,
				"localSeries":    refreshed,
				"excludedSeries": cachedExcl,
				"localCount":     len(refreshed),
				"excludedCount":  len(cachedExcl),
			})
			return
		}
	}

	call, ok := b.authedFnOSCallForAnalysis(r)
	if !ok {
		writeFail(http.StatusUnauthorized, 4010, "请先在 NAS Web 端登录一次飞牛影视账号")
		return
	}
	fnGet := func(path string) (map[string]any, error) {
		return b.callFnOSJSON(http.MethodGet, path, nil, call)
	}
	fnPost := func(path string, payload any) (map[string]any, error) {
		raw, _ := json.Marshal(payload)
		return b.callFnOSJSON(http.MethodPost, path, json.RawMessage(raw), call)
	}

	listRaw, err := fnPost("/v/api/v1/item/list", map[string]any{
		"tags":        map[string]any{"type": []string{"TV"}},
		"page":        1,
		"page_size":   100,
		"sort_column": "create_time",
		"sort_type":   "DESC",
	})
	if err != nil || !fnRespOK(listRaw) {
		writeFail(http.StatusBadGateway, 5002, "拉取飞牛剧集列表失败")
		return
	}
	data := fnRespData(listRaw)
	rawItems, _ := data["list"].([]any)

	b.smartSkip.mu.Lock()
	b.loadSmartSkipLocked()
	analyzedBySeason := make(map[string]int)
	analyzedByEp := make(map[string]bool)
	for epGUID, seg := range b.smartSkip.segments {
		if seg == nil {
			continue
		}
		analyzedByEp[epGUID] = true
		if seg.SeasonGUID != "" {
			analyzedBySeason[seg.SeasonGUID]++
		}
	}
	b.smartSkip.mu.Unlock()

	type scanOutcome struct {
		idx      int
		local    *LocalSeriesEntry
		excluded *ExcludedSeriesEntry
	}

	// 8 并发 worker 池，毫秒级并发筛选（只查纯本地 DB 接口，不触发网盘取直链）
	const workers = 8
	jobs := make(chan int, len(rawItems))
	results := make(chan scanOutcome, len(rawItems))
	var wg sync.WaitGroup

	for wIdx := 0; wIdx < workers; wIdx++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for idx := range jobs {
				item, ok := rawItems[idx].(map[string]any)
				if !ok {
					continue
				}
				seriesGUID := mvStr(item, "guid")
				title := mvStr(item, "title", "tv_title")
				if seriesGUID == "" {
					continue
				}
				poster := mvStr(item, "poster")
				year := mvStr(item, "release_date", "air_date")
				if len(year) >= 4 {
					year = year[:4]
				}

				sRaw, serr := fnGet("/v/api/v1/season/list/" + seriesGUID)
				if serr != nil || !fnRespOK(sRaw) {
					continue
				}
				seasonMaps := extractSliceOfMaps(sRaw)
				if len(seasonMaps) == 0 {
					continue
				}

				localSeasons := make([]LocalSeasonEntry, 0, len(seasonMaps))
				seriesFsType := ""
				excludedReason := ""

				for sIdx, sm := range seasonMaps {
					sGUID := mvStr(sm, "guid")
					if sGUID == "" {
						continue
					}
					sTitle := mvStr(sm, "title")
					sNum := int(mvInt64(sm, "season_number"))
					if sNum <= 0 {
						sNum = sIdx + 1
					}
					if sTitle == "" {
						sTitle = fmt.Sprintf("第 %d 季", sNum)
					}
					epRaw, eerr := fnGet("/v/api/v1/episode/list/" + sGUID)
					if eerr != nil || !fnRespOK(epRaw) {
						continue
					}
					eps := extractSliceOfMaps(epRaw)
					if len(eps) < 2 {
						continue
					}
					firstEpGUID := mvStr(eps[0], "guid")
					if firstEpGUID == "" {
						continue
					}
					_, _, okLocal, fsType, rsn := b.probeEpisodeLocalFast(fnGet, firstEpGUID)
					if !okLocal {
						if excludedReason == "" {
							excludedReason = rsn
						}
						continue
					}
					analyzedCnt := 0
					for _, ep := range eps {
						if analyzedByEp[mvStr(ep, "guid")] {
							analyzedCnt++
						}
					}
					if analyzedCnt == 0 {
						analyzedCnt = analyzedBySeason[sGUID]
					}
					if seriesFsType == "" {
						seriesFsType = fsType
					}
					localSeasons = append(localSeasons, LocalSeasonEntry{
						SeasonGUID:    sGUID,
						SeasonNumber:  sNum,
						Title:         sTitle,
						EpisodeCount:  len(eps),
						AnalyzedCount: analyzedCnt,
						FsType:        fsType,
					})
				}

				if len(localSeasons) > 0 {
					results <- scanOutcome{
						idx: idx,
						local: &LocalSeriesEntry{
							SeriesGUID: seriesGUID,
							Title:      title,
							Poster:     poster,
							Year:       year,
							FsType:     seriesFsType,
							Seasons:    localSeasons,
						},
					}
				} else if excludedReason != "" {
					results <- scanOutcome{
						idx: idx,
						excluded: &ExcludedSeriesEntry{
							SeriesGUID: seriesGUID,
							Title:      title,
							Reason:     excludedReason,
						},
					}
				}
			}
		}()
	}

	for i := range rawItems {
		jobs <- i
	}
	close(jobs)
	wg.Wait()
	close(results)

	var outs []scanOutcome
	for r := range results {
		outs = append(outs, r)
	}
	sort.Slice(outs, func(i, j int) bool { return outs[i].idx < outs[j].idx })

	localList := make([]LocalSeriesEntry, 0)
	excludedList := make([]ExcludedSeriesEntry, 0)
	for _, o := range outs {
		if o.local != nil {
			localList = append(localList, *o.local)
		} else if o.excluded != nil {
			excludedList = append(excludedList, *o.excluded)
		}
	}

	globalLocalScanCache.mu.Lock()
	globalLocalScanCache.updatedAt = time.Now()
	globalLocalScanCache.local = localList
	globalLocalScanCache.excluded = excludedList
	globalLocalScanCache.mu.Unlock()

	writeResult(map[string]any{
		"ok":             true,
		"cached":         false,
		"localSeries":    localList,
		"excludedSeries": excludedList,
		"localCount":     len(localList),
		"excludedCount":  len(excludedList),
	})
}

// handleWebSmartSkipAnalyzeSeason 后端一键按季分析：自动拉取该季集列表、严格排除网盘/STRM/远程挂载后入队分析。
func (b *Bridge) handleWebSmartSkipAnalyzeSeason(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	call, ok := b.authedFnOSCall(r)
	if !ok {
		writeErr(w, http.StatusUnauthorized, "请先登录飞牛影视")
		return
	}
	var body struct {
		SeasonGUID  string `json:"seasonGuid"`
		SeriesTitle string `json:"seriesTitle"`
		SeasonTitle string `json:"seasonTitle"`
		Force       bool   `json:"force"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 64*1024)).Decode(&body); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	sGUID := strings.TrimSpace(body.SeasonGUID)
	if sGUID == "" {
		writeErr(w, http.StatusBadRequest, "缺少 seasonGuid")
		return
	}

	fnGet := func(path string) (map[string]any, error) {
		return b.callFnOSJSON(http.MethodGet, path, nil, call)
	}

	epRaw, err := fnGet("/v/api/v1/episode/list/" + sGUID)
	if err != nil || !fnRespOK(epRaw) {
		writeErr(w, http.StatusBadGateway, "拉取本季剧集列表失败")
		return
	}
	eps := extractSliceOfMaps(epRaw)
	if len(eps) < 2 {
		writeErr(w, http.StatusBadRequest, "本季集数不足 2 集，无法执行同季指纹比对")
		return
	}
	maxEps := b.getSmartSkipConfig().MaxEpisodesPerSeason
	if maxEps > 0 && len(eps) > maxEps {
		eps = eps[:maxEps]
	}

	resolved := make([]AnalyzeEpisodeInput, 0, len(eps))
	excludedReasons := make(map[string]int)
	for idx, ep := range eps {
		epGUID := mvStr(ep, "guid")
		if epGUID == "" {
			continue
		}
		epNum := int(mvInt64(ep, "episode_number"))
		if epNum <= 0 {
			epNum = idx + 1
		}
		fp, dur, okLocal, _, rsn := b.probeEpisodeLocalFast(fnGet, epGUID)
		if !okLocal {
			excludedReasons[rsn]++
			continue
		}
		if dur <= 0 {
			dur = float64(mvInt64(ep, "duration"))
		}
		resolved = append(resolved, AnalyzeEpisodeInput{
			GUID:          epGUID,
			FilePath:      fp,
			EpisodeNumber: epNum,
			Duration:      dur,
		})
	}

	if len(resolved) < 2 {
		reasonSummary := "未检测到至少 2 集 NAS 本地硬盘文件"
		for rsn, cnt := range excludedReasons {
			if rsn != "" {
				reasonSummary = fmt.Sprintf("本季文件不适用于 NAS 本地分析（%s，共排除 %d 集）", rsn, cnt)
				break
			}
		}
		writeErr(w, http.StatusBadRequest, reasonSummary)
		return
	}

	st, err := b.submitAnalysisTask(AnalyzeRequest{
		Type:        "SEASON",
		SeasonGUID:  sGUID,
		SeriesTitle: strings.TrimSpace(body.SeriesTitle),
		SeasonTitle: strings.TrimSpace(body.SeasonTitle),
		Force:       body.Force,
		Episodes:    resolved,
	})
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":            true,
		"task":          st,
		"localEpisodes": len(resolved),
		"excludedCount": len(eps) - len(resolved),
	})
}

// handleWebSmartSkipList 返回所有已分析分段明细（按剧集/季聚合）及最近分析任务状态。
func (b *Bridge) handleWebSmartSkipList(w http.ResponseWriter, r *http.Request) {
	b.smartSkip.mu.Lock()
	b.loadSmartSkipLocked()
	segments := make([]*SmartSkipSegment, 0, len(b.smartSkip.segments))
	for _, seg := range b.smartSkip.segments {
		if seg != nil {
			cp := *seg
			segments = append(segments, &cp)
		}
	}
	tasks := make([]AnalysisTaskStatus, 0, len(b.smartSkip.tasks))
	for _, t := range b.smartSkip.tasks {
		if t != nil {
			tasks = append(tasks, *t)
		}
	}
	b.smartSkip.mu.Unlock()

	sort.Slice(segments, func(i, j int) bool {
		if segments[i].SeasonGUID != segments[j].SeasonGUID {
			return segments[i].UpdatedAt > segments[j].UpdatedAt
		}
		if segments[i].EpisodeNumber != segments[j].EpisodeNumber {
			return segments[i].EpisodeNumber < segments[j].EpisodeNumber
		}
		return segments[i].EpisodeGUID < segments[j].EpisodeGUID
	})
	sort.Slice(tasks, func(i, j int) bool {
		return tasks[i].UpdatedAt > tasks[j].UpdatedAt
	})
	if len(tasks) > 20 {
		tasks = tasks[:20]
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"ok":          true,
		"ffmpegPath":  findFfmpegBinary(),
		"ffmpegReady": findFfmpegBinary() != "",
		"config":      b.getSmartSkipConfig(),
		"segments":    segments,
		"tasks":       tasks,
	})
}

// handleWebSmartSkipDelete 按 episodeGuid 或 seasonGuid 精准删除缓存分段。
func (b *Bridge) handleWebSmartSkipDelete(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var body struct {
		EpisodeGUID string `json:"episodeGuid"`
		SeasonGUID  string `json:"seasonGuid"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 16*1024)).Decode(&body); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	epGUID := strings.TrimSpace(body.EpisodeGUID)
	sGUID := strings.TrimSpace(body.SeasonGUID)
	if epGUID == "" && sGUID == "" {
		writeErr(w, http.StatusBadRequest, "缺少 episodeGuid 或 seasonGuid")
		return
	}
	removed := 0
	b.smartSkip.mu.Lock()
	b.loadSmartSkipLocked()
	if epGUID != "" {
		if _, ok := b.smartSkip.segments[epGUID]; ok {
			delete(b.smartSkip.segments, epGUID)
			removed++
		}
	} else if sGUID != "" {
		for k, seg := range b.smartSkip.segments {
			if seg != nil && seg.SeasonGUID == sGUID {
				delete(b.smartSkip.segments, k)
				removed++
			}
		}
	}
	b.saveSmartSkipLocked()
	b.smartSkip.mu.Unlock()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "removed": removed})
}

// handleWebSmartSkipUpdateSegment 手动精准微调单集片头片尾区间（支持一键同步应用至同季全部已缓存集数）。
func (b *Bridge) handleWebSmartSkipUpdateSegment(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var body struct {
		EpisodeGUID   string  `json:"episodeGuid"`
		SeasonGUID    string  `json:"seasonGuid"`
		IntroStart    float64 `json:"introStart"`
		IntroEnd      float64 `json:"introEnd"`
		CreditsStart  float64 `json:"creditsStart"`
		CreditsEnd    float64 `json:"creditsEnd"`
		ApplyToSeason bool    `json:"applyToSeason"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 16*1024)).Decode(&body); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	epGUID := strings.TrimSpace(body.EpisodeGUID)
	if epGUID == "" {
		writeErr(w, http.StatusBadRequest, "缺少 episodeGuid")
		return
	}
	if body.IntroStart < 0 || body.IntroEnd < 0 || body.CreditsStart < 0 || body.CreditsEnd < 0 {
		writeErr(w, http.StatusBadRequest, "时间不能为负数")
		return
	}
	if body.IntroEnd > 0 && body.IntroEnd <= body.IntroStart {
		writeErr(w, http.StatusBadRequest, "片头结束时间必须大于开始时间")
		return
	}
	if body.CreditsEnd > 0 && body.CreditsEnd <= body.CreditsStart {
		writeErr(w, http.StatusBadRequest, "片尾结束时间必须大于开始时间")
		return
	}

	now := time.Now().UnixMilli()
	updated := 0
	b.smartSkip.mu.Lock()
	b.loadSmartSkipLocked()
	cur := b.smartSkip.segments[epGUID]
	if cur == nil {
		cur = &SmartSkipSegment{
			EpisodeGUID: epGUID,
			SeasonGUID:  strings.TrimSpace(body.SeasonGUID),
		}
		b.smartSkip.segments[epGUID] = cur
	}
	applyOne := func(seg *SmartSkipSegment) {
		seg.IntroStart = body.IntroStart
		seg.IntroEnd = body.IntroEnd
		seg.CreditsStart = body.CreditsStart
		seg.CreditsEnd = body.CreditsEnd
		seg.Confidence = 1.0
		seg.Source = "manual"
		seg.UpdatedAt = now
		updated++
	}
	applyOne(cur)
	targetSeason := strings.TrimSpace(body.SeasonGUID)
	if targetSeason == "" {
		targetSeason = cur.SeasonGUID
	}
	if body.ApplyToSeason && targetSeason != "" {
		for k, seg := range b.smartSkip.segments {
			if k == epGUID || seg == nil {
				continue
			}
			if seg.SeasonGUID == targetSeason {
				applyOne(seg)
			}
		}
	}
	b.saveSmartSkipLocked()
	b.smartSkip.mu.Unlock()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "updated": updated})
}

// ───────────────────────── 对外 /api/v1/analysis/* 远程管理接口（供桌面端/手机端 ABK1 签名调用） ─────────────────────────

func (b *Bridge) handleV1AnalysisList(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeClientAPIError(w, http.StatusMethodNotAllowed, 4005, "仅支持 GET")
		return
	}
	if _, _, ok := b.verifyExternalClientAuth(w, r, true); !ok {
		return
	}
	b.smartSkip.mu.Lock()
	b.loadSmartSkipLocked()
	segments := make([]*SmartSkipSegment, 0, len(b.smartSkip.segments))
	for _, seg := range b.smartSkip.segments {
		if seg != nil {
			cp := *seg
			segments = append(segments, &cp)
		}
	}
	tasks := make([]AnalysisTaskStatus, 0, len(b.smartSkip.tasks))
	for _, t := range b.smartSkip.tasks {
		if t != nil {
			tasks = append(tasks, *t)
		}
	}
	b.smartSkip.mu.Unlock()

	sort.Slice(segments, func(i, j int) bool {
		if segments[i].SeasonGUID != segments[j].SeasonGUID {
			return segments[i].UpdatedAt > segments[j].UpdatedAt
		}
		if segments[i].EpisodeNumber != segments[j].EpisodeNumber {
			return segments[i].EpisodeNumber < segments[j].EpisodeNumber
		}
		return segments[i].EpisodeGUID < segments[j].EpisodeGUID
	})
	sort.Slice(tasks, func(i, j int) bool {
		return tasks[i].UpdatedAt > tasks[j].UpdatedAt
	})
	if len(tasks) > 20 {
		tasks = tasks[:20]
	}

	writeClientAPIJSON(w, map[string]any{
		"ok":          true,
		"ffmpegPath":  findFfmpegBinary(),
		"ffmpegReady": findFfmpegBinary() != "",
		"config":      b.getSmartSkipConfig(),
		"segments":    segments,
		"tasks":       tasks,
	})
}

func (b *Bridge) handleV1AnalysisScanLocal(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost && r.Method != http.MethodGet {
		writeClientAPIError(w, http.StatusMethodNotAllowed, 4005, "仅支持 GET / POST")
		return
	}
	_, body, ok := b.verifyExternalClientAuth(w, r, true)
	if !ok {
		return
	}
	force := r.URL.Query().Get("force") == "1"
	if len(body) > 0 {
		var reqBody struct {
			Force bool `json:"force"`
		}
		if json.Unmarshal(body, &reqBody) == nil && reqBody.Force {
			force = true
		}
	}
	b.serveSmartSkipScanLocal(w, r, force, true)
}

func (b *Bridge) handleV1AnalysisAnalyzeSeason(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeClientAPIError(w, http.StatusMethodNotAllowed, 4005, "仅支持 POST")
		return
	}
	_, body, ok := b.verifyExternalClientAuth(w, r, false)
	if !ok {
		return
	}
	var req struct {
		SeasonGUID  string `json:"seasonGuid"`
		SeriesTitle string `json:"seriesTitle"`
		SeasonTitle string `json:"seasonTitle"`
		Force       bool   `json:"force"`
	}
	if err := json.Unmarshal(body, &req); err != nil {
		writeClientAPIError(w, http.StatusBadRequest, 4000, "请求 JSON 无效")
		return
	}
	sGUID := strings.TrimSpace(req.SeasonGUID)
	if sGUID == "" {
		writeClientAPIError(w, http.StatusBadRequest, 4001, "缺少 seasonGuid")
		return
	}
	call, okCall := b.authedFnOSCallForAnalysis(r)
	if !okCall {
		writeClientAPIError(w, http.StatusUnauthorized, 4010, "请先在 NAS Web 端登录一次飞牛影视账号")
		return
	}
	fnGet := func(path string) (map[string]any, error) {
		return b.callFnOSJSON(http.MethodGet, path, nil, call)
	}
	epRaw, err := fnGet("/v/api/v1/episode/list/" + sGUID)
	if err != nil || !fnRespOK(epRaw) {
		writeClientAPIError(w, http.StatusBadGateway, 5002, "拉取本季剧集列表失败")
		return
	}
	eps := extractSliceOfMaps(epRaw)
	if len(eps) < 2 {
		writeClientAPIError(w, http.StatusBadRequest, 4002, "本季集数不足 2 集，无法执行同季指纹比对")
		return
	}
	maxEps := b.getSmartSkipConfig().MaxEpisodesPerSeason
	if maxEps > 0 && len(eps) > maxEps {
		eps = eps[:maxEps]
	}
	resolved := make([]AnalyzeEpisodeInput, 0, len(eps))
	excludedReasons := make(map[string]int)
	for idx, ep := range eps {
		epGUID := mvStr(ep, "guid")
		if epGUID == "" {
			continue
		}
		epNum := int(mvInt64(ep, "episode_number"))
		if epNum <= 0 {
			epNum = idx + 1
		}
		fp, dur, okLocal, _, rsn := b.probeEpisodeLocalFast(fnGet, epGUID)
		if !okLocal {
			excludedReasons[rsn]++
			continue
		}
		if dur <= 0 {
			dur = float64(mvInt64(ep, "duration"))
		}
		resolved = append(resolved, AnalyzeEpisodeInput{
			GUID:          epGUID,
			FilePath:      fp,
			EpisodeNumber: epNum,
			Duration:      dur,
		})
	}
	if len(resolved) < 2 {
		reasonSummary := "未检测到至少 2 集 NAS 本地硬盘文件"
		for rsn, cnt := range excludedReasons {
			if rsn != "" {
				reasonSummary = fmt.Sprintf("本季文件不适用于 NAS 本地分析（%s，共排除 %d 集）", rsn, cnt)
				break
			}
		}
		writeClientAPIError(w, http.StatusBadRequest, 4003, reasonSummary)
		return
	}
	st, err := b.submitAnalysisTask(AnalyzeRequest{
		Type:        "SEASON",
		SeasonGUID:  sGUID,
		SeriesTitle: strings.TrimSpace(req.SeriesTitle),
		SeasonTitle: strings.TrimSpace(req.SeasonTitle),
		Force:       req.Force,
		Episodes:    resolved,
	})
	if err != nil {
		writeClientAPIError(w, http.StatusBadRequest, 4004, err.Error())
		return
	}
	writeClientAPIJSON(w, map[string]any{
		"ok":            true,
		"task":          st,
		"localEpisodes": len(resolved),
		"excludedCount": len(eps) - len(resolved),
	})
}

func (b *Bridge) handleV1AnalysisUpdateSegment(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeClientAPIError(w, http.StatusMethodNotAllowed, 4005, "仅支持 POST")
		return
	}
	_, rawBody, ok := b.verifyExternalClientAuth(w, r, false)
	if !ok {
		return
	}
	var body struct {
		EpisodeGUID   string  `json:"episodeGuid"`
		SeasonGUID    string  `json:"seasonGuid"`
		IntroStart    float64 `json:"introStart"`
		IntroEnd      float64 `json:"introEnd"`
		CreditsStart  float64 `json:"creditsStart"`
		CreditsEnd    float64 `json:"creditsEnd"`
		ApplyToSeason bool    `json:"applyToSeason"`
	}
	if err := json.Unmarshal(rawBody, &body); err != nil {
		writeClientAPIError(w, http.StatusBadRequest, 4000, "请求 JSON 无效")
		return
	}
	epGUID := strings.TrimSpace(body.EpisodeGUID)
	if epGUID == "" {
		writeClientAPIError(w, http.StatusBadRequest, 4001, "缺少 episodeGuid")
		return
	}
	if body.IntroStart < 0 || body.IntroEnd < 0 || body.CreditsStart < 0 || body.CreditsEnd < 0 {
		writeClientAPIError(w, http.StatusBadRequest, 4002, "时间不能为负数")
		return
	}
	if body.IntroEnd > 0 && body.IntroEnd <= body.IntroStart {
		writeClientAPIError(w, http.StatusBadRequest, 4002, "片头结束时间必须大于开始时间")
		return
	}
	if body.CreditsEnd > 0 && body.CreditsEnd <= body.CreditsStart {
		writeClientAPIError(w, http.StatusBadRequest, 4002, "片尾结束时间必须大于开始时间")
		return
	}
	now := time.Now().UnixMilli()
	updated := 0
	b.smartSkip.mu.Lock()
	b.loadSmartSkipLocked()
	cur := b.smartSkip.segments[epGUID]
	if cur == nil {
		cur = &SmartSkipSegment{EpisodeGUID: epGUID, SeasonGUID: strings.TrimSpace(body.SeasonGUID)}
		b.smartSkip.segments[epGUID] = cur
	}
	applyOne := func(seg *SmartSkipSegment) {
		seg.IntroStart = body.IntroStart
		seg.IntroEnd = body.IntroEnd
		seg.CreditsStart = body.CreditsStart
		seg.CreditsEnd = body.CreditsEnd
		seg.Confidence = 1.0
		seg.Source = "manual"
		seg.UpdatedAt = now
		updated++
	}
	applyOne(cur)
	targetSeason := strings.TrimSpace(body.SeasonGUID)
	if targetSeason == "" {
		targetSeason = cur.SeasonGUID
	}
	if body.ApplyToSeason && targetSeason != "" {
		for k, seg := range b.smartSkip.segments {
			if k == epGUID || seg == nil {
				continue
			}
			if seg.SeasonGUID == targetSeason {
				applyOne(seg)
			}
		}
	}
	b.saveSmartSkipLocked()
	b.smartSkip.mu.Unlock()
	writeClientAPIJSON(w, map[string]any{"ok": true, "updated": updated})
}

func (b *Bridge) handleV1AnalysisDelete(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeClientAPIError(w, http.StatusMethodNotAllowed, 4005, "仅支持 POST")
		return
	}
	_, rawBody, ok := b.verifyExternalClientAuth(w, r, false)
	if !ok {
		return
	}
	var body struct {
		EpisodeGUID string `json:"episodeGuid"`
		SeasonGUID  string `json:"seasonGuid"`
	}
	if err := json.Unmarshal(rawBody, &body); err != nil {
		writeClientAPIError(w, http.StatusBadRequest, 4000, "请求 JSON 无效")
		return
	}
	epGUID := strings.TrimSpace(body.EpisodeGUID)
	sGUID := strings.TrimSpace(body.SeasonGUID)
	if epGUID == "" && sGUID == "" {
		writeClientAPIError(w, http.StatusBadRequest, 4001, "缺少 episodeGuid 或 seasonGuid")
		return
	}
	removed := 0
	b.smartSkip.mu.Lock()
	b.loadSmartSkipLocked()
	if epGUID != "" {
		if _, exists := b.smartSkip.segments[epGUID]; exists {
			delete(b.smartSkip.segments, epGUID)
			removed++
		}
	} else if sGUID != "" {
		for k, seg := range b.smartSkip.segments {
			if seg != nil && seg.SeasonGUID == sGUID {
				delete(b.smartSkip.segments, k)
				removed++
			}
		}
	}
	b.saveSmartSkipLocked()
	b.smartSkip.mu.Unlock()
	writeClientAPIJSON(w, map[string]any{"ok": true, "removed": removed})
}

func (b *Bridge) handleV1AnalysisClear(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeClientAPIError(w, http.StatusMethodNotAllowed, 4005, "仅支持 POST")
		return
	}
	if _, _, ok := b.verifyExternalClientAuth(w, r, false); !ok {
		return
	}
	b.smartSkip.mu.Lock()
	b.smartSkip.segments = make(map[string]*SmartSkipSegment)
	b.saveSmartSkipLocked()
	b.smartSkip.mu.Unlock()
	writeClientAPIJSON(w, map[string]any{"ok": true})
}
