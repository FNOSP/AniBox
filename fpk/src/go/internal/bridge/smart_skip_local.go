// Package bridge —— smart_skip_local.go：NAS 本地媒体文件严格鉴别与剧集筛选/按季分析接口。
//
// 核心原则：片头片尾音频指纹分析仅针对 NAS 本机真实硬盘文件（ext4/btrfs/xfs/zfs 等），
// 严格排除 115 / 阿里云盘 / 夸克 / 百度网盘 / STRM / CloudDrive / Alist / OpenList / WebDAV / SMB / NFS / FUSE 远程挂载。
package bridge

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"sort"
	"strings"
)

// classifyLocalMediaPath 对单个文件路径与可选飞牛 stream 元数据执行四重本地磁盘鉴别：
//  1. 路径格式：必须为 / 开头的本机绝对路径，排除 URL 与 .strm；
//  2. 飞牛云盘元数据：排除 cloud_storage_info / direct_link_qualities / .strm；
//  3. Linux /proc/self/mountinfo 挂载文件系统检查：排除 fuse* / rclone / clouddrive / alist / webdav / smb / cifs / nfs 等；
//  4. 本地文件存在性：os.Stat 确认存在且非目录。
func classifyLocalMediaPath(filePath string, streamMeta map[string]any) (isLocal bool, fsType string, reason string) {
	if streamMeta != nil && isStreamCloudOrRemote(streamMeta) {
		return false, "cloud", "飞牛网盘/STRM 挂载"
	}
	fp := strings.TrimSpace(filePath)
	if fp == "" {
		return false, "", "缺少文件路径"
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
	// 挂载点文件系统校验（Linux NAS 环境下可精准识别 FUSE/网盘/SMB/NFS）
	fsType = detectMountFsTypeFromProc(fp)
	if isNetworkOrVirtualFsType(fsType) {
		return false, fsType, fmt.Sprintf("网盘/远程挂载 (%s)", fsType)
	}
	info, err := os.Stat(fp)
	if err != nil {
		return false, fsType, "本地磁盘文件不可访问或无读取权限"
	}
	if info.IsDir() {
		return false, fsType, "路径指向目录而非媒体文件"
	}
	if fsType == "" {
		fsType = "local"
	}
	return true, fsType, ""
}

// probeEpisodeLocalFile 查询单集的飞牛 stream/list 与 stream 元数据，严格判断其是否为 NAS 本地真实硬盘文件。
func (b *Bridge) probeEpisodeLocalFile(
	fnGet func(string) (map[string]any, error),
	fnPost func(string, any) (map[string]any, error),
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
	files, _ := data["files"].([]any)
	var mediaGUID string
	for _, el := range files {
		f, ok := el.(map[string]any)
		if !ok {
			continue
		}
		fp := mvStr(f, "path", "file_path", "filepath", "full_path")
		mg := mvStr(f, "guid", "media_guid")
		dur := float64(mvInt64(f, "duration"))
		if fp != "" || mg != "" {
			filePath = fp
			mediaGUID = mg
			duration = dur
			break
		}
	}
	if filePath == "" && mediaGUID == "" {
		return "", 0, false, "", "未找到媒体文件记录"
	}

	// 若文件名已明确是 .strm 或 URL，直接短路排除，省一次 /stream 请求
	if strings.HasSuffix(strings.ToLower(strings.TrimSpace(filePath)), ".strm") || strings.Contains(filePath, "://") {
		return filePath, duration, false, "strm", "STRM/远程链接"
	}

	// 调用 /v/api/v1/stream 读取飞牛云盘元数据（cloud_storage_info / direct_link_qualities）
	var streamMeta map[string]any
	if mediaGUID != "" {
		if sRaw, serr := fnPost("/v/api/v1/stream", map[string]any{
			"header":     map[string]any{"User-Agent": []string{"trim_player"}},
			"level":      1,
			"media_guid": mediaGUID,
			"ip":         stringToUUID("webapp"),
		}); serr == nil && fnRespOK(sRaw) {
			streamMeta = fnRespData(sRaw)
			if filePath == "" && streamMeta != nil {
				if fs, ok := streamMeta["file_stream"].(map[string]any); ok {
					filePath = mvStr(fs, "path", "file_path", "local_path")
				}
			}
		}
	}

	okLocal, fs, rsn := classifyLocalMediaPath(filePath, streamMeta)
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

// handleWebSmartSkipScanLocal 扫描飞牛媒体库中的剧集，严格筛出 NAS 本地磁盘剧集，排除网盘/STRM/远程挂载。
func (b *Bridge) handleWebSmartSkipScanLocal(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost && r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	call, ok := b.authedFnOSCall(r)
	if !ok {
		writeErr(w, http.StatusUnauthorized, "请先登录飞牛影视")
		return
	}
	fnGet := func(path string) (map[string]any, error) {
		return b.callFnOSJSON(http.MethodGet, path, nil, call)
	}
	fnPost := func(path string, payload any) (map[string]any, error) {
		raw, _ := json.Marshal(payload)
		return b.callFnOSJSON(http.MethodPost, path, json.RawMessage(raw), call)
	}

	// 拉取媒体库中的全部 TV 剧集（最多前 100 部，控制单次扫描响应时间）
	listRaw, err := fnPost("/v/api/v1/item/list", map[string]any{
		"tags":        map[string]any{"type": []string{"TV"}},
		"page":        1,
		"page_size":   100,
		"sort_column": "create_time",
		"sort_type":   "DESC",
	})
	if err != nil || !fnRespOK(listRaw) {
		writeErr(w, http.StatusBadGateway, "拉取飞牛剧集列表失败")
		return
	}
	data := fnRespData(listRaw)
	rawItems, _ := data["list"].([]any)

	// 预先统计每个 seasonGuid 已有多少集完成分析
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

	localList := make([]LocalSeriesEntry, 0)
	excludedList := make([]ExcludedSeriesEntry, 0)

	for _, rawIt := range rawItems {
		item, ok := rawIt.(map[string]any)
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

		// 拉取本剧季列表
		sRaw, serr := fnGet("/v/api/v1/season/list/" + seriesGUID)
		if serr != nil || !fnRespOK(sRaw) {
			continue
		}
		var seasonMaps []map[string]any
		switch sd := sRaw["data"].(type) {
		case []any:
			for _, x := range sd {
				if m, ok := x.(map[string]any); ok {
					seasonMaps = append(seasonMaps, m)
				}
			}
		case map[string]any:
			if arr, ok := sd["list"].([]any); ok {
				for _, x := range arr {
					if m, ok := x.(map[string]any); ok {
						seasonMaps = append(seasonMaps, m)
					}
				}
			}
		}
		if len(seasonMaps) == 0 {
			continue
		}

		localSeasons := make([]LocalSeasonEntry, 0, len(seasonMaps))
		seriesFsType := ""
		excludedReason := ""

		for idx, sm := range seasonMaps {
			sGUID := mvStr(sm, "guid")
			if sGUID == "" {
				continue
			}
			sTitle := mvStr(sm, "title")
			sNum := int(mvInt64(sm, "season_number"))
			if sNum <= 0 {
				sNum = idx + 1
			}
			if sTitle == "" {
				sTitle = fmt.Sprintf("第 %d 季", sNum)
			}
			epRaw, eerr := fnGet("/v/api/v1/episode/list/" + sGUID)
			if eerr != nil || !fnRespOK(epRaw) {
				continue
			}
			var eps []map[string]any
			switch ed := epRaw["data"].(type) {
			case []any:
				for _, x := range ed {
					if m, ok := x.(map[string]any); ok {
						eps = append(eps, m)
					}
				}
			case map[string]any:
				if arr, ok := ed["list"].([]any); ok {
					for _, x := range arr {
						if m, ok := x.(map[string]any); ok {
							eps = append(eps, m)
						}
					}
				}
			}
			if len(eps) < 2 {
				continue
			}
			// 抽查本季第 1 集的真实存储位置（若第 1 集就属于网盘/STRM/FUSE，整季排除）
			firstEpGUID := mvStr(eps[0], "guid")
			if firstEpGUID == "" {
				continue
			}
			_, _, okLocal, fsType, rsn := b.probeEpisodeLocalFile(fnGet, fnPost, firstEpGUID)
			if !okLocal {
				if excludedReason == "" {
					excludedReason = rsn
				}
				continue
			}
			// 统计本季已分析集数（兼容早期未写 seasonGuid 的记录，按 epGUID 兜底计数）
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
			localList = append(localList, LocalSeriesEntry{
				SeriesGUID: seriesGUID,
				Title:      title,
				Poster:     poster,
				Year:       year,
				FsType:     seriesFsType,
				Seasons:    localSeasons,
			})
		} else if excludedReason != "" {
			excludedList = append(excludedList, ExcludedSeriesEntry{
				SeriesGUID: seriesGUID,
				Title:      title,
				Reason:     excludedReason,
			})
		}
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"ok":             true,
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
	fnPost := func(path string, payload any) (map[string]any, error) {
		raw, _ := json.Marshal(payload)
		return b.callFnOSJSON(http.MethodPost, path, json.RawMessage(raw), call)
	}

	epRaw, err := fnGet("/v/api/v1/episode/list/" + sGUID)
	if err != nil || !fnRespOK(epRaw) {
		writeErr(w, http.StatusBadGateway, "拉取本季剧集列表失败")
		return
	}
	var eps []map[string]any
	switch ed := epRaw["data"].(type) {
	case []any:
		for _, x := range ed {
			if m, ok := x.(map[string]any); ok {
				eps = append(eps, m)
			}
		}
	case map[string]any:
		if arr, ok := ed["list"].([]any); ok {
			for _, x := range arr {
				if m, ok := x.(map[string]any); ok {
					eps = append(eps, m)
				}
			}
		}
	}
	if len(eps) < 2 {
		writeErr(w, http.StatusBadRequest, "本季集数不足 2 集，无法执行同季指纹比对")
		return
	}
	// 最多取前 24 集解析本地路径（覆盖常规番剧/剧集一季）
	if len(eps) > 24 {
		eps = eps[:24]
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
		fp, dur, okLocal, _, rsn := b.probeEpisodeLocalFile(fnGet, fnPost, epGUID)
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
