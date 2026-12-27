// Package bridge —— smart_skip_local.go：NAS 本地媒体文件严格鉴别与高速并发筛选/按季分析接口。
//
// 核心原则：片头片尾音频指纹分析仅针对 NAS 本机真实硬盘文件（ext4/btrfs/xfs/zfs 等），
// 严格排除 115 / 阿里云盘 / 夸克 / 百度网盘 / STRM / CloudDrive / Alist / OpenList / WebDAV / SMB / NFS / FUSE 远程挂载。
// 权限自愈：若文件经四重鉴别确认为本机物理硬盘文件，仅因 fpk 包用户（run-as: package）缺少 POSIX/ACL 读权限，
// 分析时自动走本机回环 Range 代理（禁止任何外网重定向），确保不漏分析、不碰网盘。
package bridge

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

const (
	scanTVPageSize = 100
	scanTVMaxPages = 50 // 单维度最多拉取 5000 部剧集，彻底告别仅扫前 100 部的截断
)

type localScanCacheEntry struct {
	updatedAt time.Time
	local     []LocalSeriesEntry
	excluded  []ExcludedSeriesEntry
	libraries []LocalMediaLibraryEntry
	summary   LocalScanSummary
}

type localScanCache struct {
	mu      sync.Mutex
	entries map[string]*localScanCacheEntry
}

var globalLocalScanCache = localScanCache{
	entries: make(map[string]*localScanCacheEntry),
}

// localPathProbe 描述单个路径的本地物理硬盘与可读性探测结果。
type localPathProbe struct {
	IsLocalDisk      bool   // 确认为 NAS 本机物理硬盘文件（非云盘/STRM/FUSE/远程挂载且非物理缺失）
	DirectReadable   bool   // 当前进程可直接 os.Open 读盘
	PermissionDenied bool   // 确认为本机路径，但因包用户权限限制（EACCES）无法直开，可走本机回环直读
	FsType           string // 文件系统类型
	Reason           string // 不可用时的精准原因
}

// episodeLocalProbe 描述单集从飞牛 stream/list 选出的最佳本地媒体文件。
type episodeLocalProbe struct {
	FilePath           string
	MediaGUID          string
	Duration           float64
	IsLocal            bool
	DirectReadable     bool
	PermissionFallback bool
	FsType             string
	Reason             string
}

// nonVideoExtensions 过滤 stream/list files[] 中可能混入的外挂字幕/元数据/图片文件。
var nonVideoExtensions = map[string]bool{
	".srt": true, ".ass": true, ".ssa": true, ".vtt": true, ".sub": true, ".idx": true, ".sup": true,
	".nfo": true, ".jpg": true, ".jpeg": true, ".png": true, ".webp": true, ".bmp": true, ".gif": true,
	".txt": true, ".json": true, ".xml": true, ".lrc": true, ".sfv": true, ".md5": true,
}

func isNonVideoFilePath(fp string) bool {
	ext := strings.ToLower(strings.TrimSpace(filepath.Ext(fp)))
	return ext != "" && nonVideoExtensions[ext]
}

// normalizeDurationSec 将飞牛返回的时长字段统一归一化为秒（兼容个别版本返回毫秒值）。
func normalizeDurationSec(raw float64) float64 {
	if raw <= 0 {
		return 0
	}
	// 单集影视不可能超过 24 小时（86400 秒），大于此值视为毫秒
	if raw > 86400 {
		return raw / 1000.0
	}
	return raw
}

// probeLocalPathAccess 对单个文件路径与可选飞牛元数据执行五重本地磁盘与可读性鉴别：
//  1. 飞牛云盘元数据：排除 cloud_storage_info / direct_link_qualities / .strm；
//  2. 路径格式：必须为 / 开头的本机绝对路径，排除 URL 与 .strm；
//  3. Linux /proc/self/mountinfo 挂载文件系统检查：严格排除 fuse* / rclone / clouddrive / alist / webdav / smb / cifs / nfs 等；
//  4. os.Stat 存在性检查：明确区分文件物理不存在（ENOENT）与目录权限受限（EACCES）；
//  5. os.Open 真实可读性测试：明确区分可直接读盘与文件权限受限（0640/0600 导致 os.Stat 通过但 ffmpeg 打不开）。
func probeLocalPathAccess(filePath string, streamMeta map[string]any) localPathProbe {
	if streamMeta != nil && isStreamCloudOrRemote(streamMeta) {
		return localPathProbe{FsType: "cloud", Reason: "飞牛网盘/STRM 挂载"}
	}
	fp := strings.TrimSpace(filePath)
	if fp == "" {
		return localPathProbe{Reason: "网盘或无本机路径"}
	}
	low := strings.ToLower(fp)
	if strings.Contains(low, "://") {
		return localPathProbe{FsType: "url", Reason: "远程 URL 链接"}
	}
	if strings.HasSuffix(low, ".strm") {
		return localPathProbe{FsType: "strm", Reason: "STRM 远程索引文件"}
	}
	if !strings.HasPrefix(fp, "/") {
		return localPathProbe{Reason: "非本机绝对路径"}
	}
	fsType := detectMountFsTypeFromProc(fp)
	if isNetworkOrVirtualFsType(fsType) {
		return localPathProbe{FsType: fsType, Reason: fmt.Sprintf("网盘/远程挂载 (%s)", fsType)}
	}
	if fsType == "" {
		fsType = "local"
	}

	info, err := os.Stat(fp)
	if err != nil {
		if os.IsPermission(err) {
			return localPathProbe{
				IsLocalDisk:      true,
				DirectReadable:   false,
				PermissionDenied: true,
				FsType:           fsType,
				Reason:           "本机目录无访问权限（可走飞牛本机回环读取）",
			}
		}
		if os.IsNotExist(err) {
			return localPathProbe{FsType: fsType, Reason: "本机磁盘文件不存在或已移动"}
		}
		return localPathProbe{FsType: fsType, Reason: "非本机磁盘文件或无法访问"}
	}
	if info.IsDir() {
		return localPathProbe{FsType: fsType, Reason: "路径指向目录"}
	}

	// 必须实际验证 open(O_RDONLY) 可读，防止目录 0755 + 文件 0640 骗过 os.Stat 导致 ffmpeg 批量 Permission denied
	f, oerr := os.Open(fp)
	if oerr != nil {
		if os.IsPermission(oerr) {
			return localPathProbe{
				IsLocalDisk:      true,
				DirectReadable:   false,
				PermissionDenied: true,
				FsType:           fsType,
				Reason:           "本机文件无直接读权限（可走飞牛本机回环读取）",
			}
		}
		return localPathProbe{FsType: fsType, Reason: "本机文件打开失败"}
	}
	_ = f.Close()
	return localPathProbe{
		IsLocalDisk:    true,
		DirectReadable: true,
		FsType:         fsType,
	}
}

// classifyLocalMediaPath 保留原有签名供直接可读性校验与旧调用方使用。
func classifyLocalMediaPath(filePath string, streamMeta map[string]any) (isLocal bool, fsType string, reason string) {
	p := probeLocalPathAccess(filePath, streamMeta)
	return p.IsLocalDisk && p.DirectReadable, p.FsType, p.Reason
}

// probeEpisodeLocalDetail 仅通过飞牛纯本地数据库接口 /v/api/v1/stream/list/{epGuid}
// 毫秒级获取该集全部版本文件，并在多版本/混合源中智能优先选出可用的 NAS 本机真实硬盘视频文件。
func (b *Bridge) probeEpisodeLocalDetail(
	fnGet func(string) (map[string]any, error),
	epGUID string,
) episodeLocalProbe {
	raw, err := fnGet("/v/api/v1/stream/list/" + epGUID)
	if err != nil || !fnRespOK(raw) {
		return episodeLocalProbe{Reason: "获取媒体流列表失败"}
	}
	data := fnRespData(raw)
	if data == nil {
		return episodeLocalProbe{Reason: "媒体流列表为空"}
	}

	// 建立 video_streams[media_guid] 索引：补齐 duration 并过滤 ext1 == -1 的失效/占位流
	type vsMeta struct {
		duration   float64
		isNotExist bool
	}
	vsByGUID := make(map[string]vsMeta)
	firstValidMediaGUID := ""
	firstValidDur := 0.0
	if streams, ok := data["video_streams"].([]any); ok {
		for _, el := range streams {
			s, ok := el.(map[string]any)
			if !ok {
				continue
			}
			mg := mvStr(s, "media_guid", "guid")
			dur := normalizeDurationSec(float64(mvInt64(s, "duration")))
			notExist := mvInt64(s, "ext1") == -1
			if mg != "" {
				vsByGUID[mg] = vsMeta{duration: dur, isNotExist: notExist}
				if !notExist && firstValidMediaGUID == "" {
					firstValidMediaGUID = mg
				}
			}
			if !notExist && firstValidDur == 0 && dur > 0 {
				firstValidDur = dur
			}
		}
	}

	files, _ := data["files"].([]any)
	var permCandidate *episodeLocalProbe
	cloudReason := ""
	fallbackReason := ""

	for _, el := range files {
		f, ok := el.(map[string]any)
		if !ok {
			continue
		}
		if numAt(f, "cloud_storage_type") > 0 || strAt(f, "cloud_storage_name") != "" {
			if cloudReason == "" {
				cloudReason = "飞牛网盘文件"
			}
			continue
		}
		fp := mvStr(f, "path", "file_path", "filepath", "full_path")
		if fp == "" || isNonVideoFilePath(fp) {
			continue
		}
		mg := mvStr(f, "guid", "media_guid")
		if mg == "" {
			mg = firstValidMediaGUID
		}
		if vm, exists := vsByGUID[mg]; exists && vm.isNotExist {
			if fallbackReason == "" {
				fallbackReason = "媒体文件已被标记为失效"
			}
			continue
		}
		dur := normalizeDurationSec(float64(mvInt64(f, "duration")))
		if dur <= 0 {
			if vm, exists := vsByGUID[mg]; exists && vm.duration > 0 {
				dur = vm.duration
			} else if firstValidDur > 0 {
				dur = firstValidDur
			}
		}

		acc := probeLocalPathAccess(fp, nil)
		if acc.IsLocalDisk && acc.DirectReadable {
			return episodeLocalProbe{
				FilePath:       fp,
				MediaGUID:      mg,
				Duration:       dur,
				IsLocal:        true,
				DirectReadable: true,
				FsType:         acc.FsType,
			}
		}
		if acc.IsLocalDisk && acc.PermissionDenied && mg != "" {
			if permCandidate == nil {
				cand := episodeLocalProbe{
					FilePath:           fp,
					MediaGUID:          mg,
					Duration:           dur,
					IsLocal:            true,
					DirectReadable:     false,
					PermissionFallback: true,
					FsType:             acc.FsType,
					Reason:             acc.Reason,
				}
				permCandidate = &cand
			}
			continue
		}
		if acc.FsType == "cloud" || acc.FsType == "strm" || acc.FsType == "url" || isNetworkOrVirtualFsType(acc.FsType) {
			if cloudReason == "" {
				cloudReason = acc.Reason
			}
		} else if fallbackReason == "" && acc.Reason != "" {
			fallbackReason = acc.Reason
		}
	}

	if permCandidate != nil {
		return *permCandidate
	}
	if isStreamCloudOrRemote(data) {
		return episodeLocalProbe{FsType: "cloud", Reason: "飞牛网盘/STRM 挂载"}
	}
	if cloudReason != "" {
		return episodeLocalProbe{FsType: "cloud", Reason: cloudReason}
	}
	if fallbackReason != "" {
		return episodeLocalProbe{Reason: fallbackReason}
	}
	return episodeLocalProbe{Reason: "网盘或无本机物理视频路径"}
}

// probeEpisodeLocalFast 保留兼容接口，委托给增强后的 probeEpisodeLocalDetail。
func (b *Bridge) probeEpisodeLocalFast(
	fnGet func(string) (map[string]any, error),
	epGUID string,
) (filePath string, duration float64, isLocal bool, fsType string, reason string) {
	p := b.probeEpisodeLocalDetail(fnGet, epGUID)
	return p.FilePath, p.Duration, p.IsLocal, p.FsType, p.Reason
}

// LocalSeasonEntry 本地可分析的季摘要。
type LocalSeasonEntry struct {
	SeasonGUID    string `json:"seasonGuid"`
	SeasonNumber  int    `json:"seasonNumber"`
	Title         string `json:"title"`
	EpisodeCount  int    `json:"episodeCount"`
	AnalyzedCount int    `json:"analyzedCount"`
	FsType        string `json:"fsType"`
	AccessMode    string `json:"accessMode,omitempty"` // "direct" | "loopback"
}

// LocalSeriesEntry 本地可分析的剧集摘要。
type LocalSeriesEntry struct {
	SeriesGUID  string             `json:"seriesGuid"`
	Title       string             `json:"title"`
	Poster      string             `json:"poster,omitempty"`
	Year        string             `json:"year,omitempty"`
	FsType      string             `json:"fsType"`
	LibraryGUID string             `json:"libraryGuid,omitempty"`
	LibraryName string             `json:"libraryName,omitempty"`
	Seasons     []LocalSeasonEntry `json:"seasons"`
}

// ExcludedSeriesEntry 被排除的网盘/远程剧集条目。
type ExcludedSeriesEntry struct {
	SeriesGUID  string `json:"seriesGuid"`
	Title       string `json:"title"`
	Reason      string `json:"reason"`
	LibraryGUID string `json:"libraryGuid,omitempty"`
	LibraryName string `json:"libraryName,omitempty"`
}

// LocalMediaLibraryEntry 媒体库维度聚合统计（用于前端按媒体库名称筛选）。
type LocalMediaLibraryEntry struct {
	GUID          string `json:"guid"`
	Name          string `json:"name"`
	LocalCount    int    `json:"localCount"`
	ExcludedCount int    `json:"excludedCount"`
	TotalCount    int    `json:"totalCount"`
	SeasonCount   int    `json:"seasonCount"`
	EpisodeCount  int    `json:"episodeCount"`
}

// LocalScanSummary 全库扫描检出数据汇总，方便用户核对是否覆盖媒体库全部剧集与文件。
type LocalScanSummary struct {
	MediaLibCount             int `json:"mediaLibCount"`
	TotalSeries               int `json:"totalSeries"`
	TotalSeasons              int `json:"totalSeasons"`
	TotalEpisodes             int `json:"totalEpisodes"`
	LocalSeriesCount          int `json:"localSeriesCount"`
	LocalSeasonCount          int `json:"localSeasonCount"`
	LocalEpisodeCount         int `json:"localEpisodeCount"`
	ExcludedSeriesCount       int `json:"excludedSeriesCount"`
	SkippedSingleCount        int `json:"skippedSingleCount"`
	PermissionFallbackSeasons int `json:"permissionFallbackSeasons"`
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
	if len(out) == 0 {
		if arr, ok := raw["list"].([]any); ok {
			for _, x := range arr {
				if m, ok := x.(map[string]any); ok {
					out = append(out, m)
				}
			}
		}
	}
	return out
}

func extractListAndTotal(raw map[string]any) ([]map[string]any, int) {
	items := extractSliceOfMaps(raw)
	total := 0
	if raw != nil {
		if d, ok := raw["data"].(map[string]any); ok && d != nil {
			total = int(mvInt64(d, "total", "Total"))
		} else {
			total = int(mvInt64(raw, "total", "Total"))
		}
	}
	return items, total
}

// sortEpisodesForSkip 将一季内的集列表稳定排序：正片（episode_number > 0）按集号升序在前，特别篇/第 0 集在后。
func sortEpisodesForSkip(eps []map[string]any) []map[string]any {
	if len(eps) <= 1 {
		return eps
	}
	out := make([]map[string]any, len(eps))
	copy(out, eps)
	sort.SliceStable(out, func(i, j int) bool {
		ni := int(mvInt64(out[i], "episode_number", "index_number"))
		nj := int(mvInt64(out[j], "episode_number", "index_number"))
		pi := ni > 0
		pj := nj > 0
		if pi != pj {
			return pi
		}
		if ni != nj {
			return ni < nj
		}
		return mvStr(out[i], "guid") < mvStr(out[j], "guid")
	})
	return out
}

// collectAllLibraryTVSeries 全分页收集全部飞牛媒体库与全局剧集列表并按 guid 去重，
// 优先按 mediadb/list 逐库拉取以精准标记每部剧所属媒体库名称，再以全局列表兜底补漏。
func (b *Bridge) collectAllLibraryTVSeries(
	fnGet func(string) (map[string]any, error),
	fnPost func(string, any) (map[string]any, error),
) (items []map[string]any, libs []LocalMediaLibraryEntry, err error) {
	seenIdx := make(map[string]int)
	addItem := func(m map[string]any, libGUID, libName string) {
		g := mvStr(m, "guid")
		if g == "" {
			return
		}
		if idx, exists := seenIdx[g]; exists {
			// 若首次无库信息、后续按库拉取命中，则补充所属媒体库元数据
			if libGUID != "" && mvStr(items[idx], "_library_guid") == "" {
				items[idx]["_library_guid"] = libGUID
				items[idx]["_library_name"] = libName
			}
			return
		}
		cp := make(map[string]any, len(m)+2)
		for k, v := range m {
			cp[k] = v
		}
		if libGUID != "" {
			cp["_library_guid"] = libGUID
			cp["_library_name"] = libName
		}
		seenIdx[g] = len(items)
		items = append(items, cp)
	}

	fetchPages := func(ancestorGUID, libName string) (fetched int, ferr error) {
		loadedForQuery := 0
		for page := 1; page <= scanTVMaxPages; page++ {
			payload := map[string]any{
				"tags":                  map[string]any{"type": []string{"TV"}},
				"exclude_grouped_video": 1,
				"page":                  page,
				"page_size":             scanTVPageSize,
				"sort_column":           "create_time",
				"sort_type":             "DESC",
			}
			if ancestorGUID != "" {
				payload["ancestor_guid"] = ancestorGUID
			}
			raw, perr := fnPost("/v/api/v1/item/list", payload)
			if perr != nil || !fnRespOK(raw) {
				if page == 1 {
					if perr != nil {
						return 0, perr
					}
					return 0, fmt.Errorf("飞牛剧集列表返回错误")
				}
				break
			}
			pageItems, total := extractListAndTotal(raw)
			if len(pageItems) == 0 {
				break
			}
			for _, m := range pageItems {
				addItem(m, ancestorGUID, libName)
			}
			loadedForQuery += len(pageItems)
			if total > 0 && loadedForQuery >= total {
				break
			}
			if len(pageItems) < scanTVPageSize {
				break
			}
		}
		return loadedForQuery, nil
	}

	// 1. 先按 mediadb/list 遍历全部真实飞牛媒体库，保证精准绑定所属媒体库名称且不遗漏独立库
	if libsRaw, lerr := fnGet("/v/api/v1/mediadb/list"); lerr == nil && fnRespOK(libsRaw) {
		rawLibs := extractSliceOfMaps(libsRaw)
		seenLib := make(map[string]bool)
		for _, lib := range rawLibs {
			lg := mvStr(lib, "guid")
			if lg == "" || seenLib[lg] || strings.HasPrefix(lg, "fncloud:") || strings.HasPrefix(lg, "fnemby:") {
				continue
			}
			seenLib[lg] = true
			lname := mvStr(lib, "title", "name")
			if lname == "" {
				lname = "媒体库"
			}
			libs = append(libs, LocalMediaLibraryEntry{
				GUID: lg,
				Name: lname,
			})
			_, _ = fetchPages(lg, lname)
		}
	}

	// 2. 再拉取全局全分页列表做兜底补漏（保留已标记的所属媒体库）
	_, globalErr := fetchPages("", "")

	if len(items) == 0 && globalErr != nil {
		return nil, libs, globalErr
	}
	return items, libs, nil
}

// buildSeasonProbeOrder 为一季多集构造多点抽检顺序（首集、中集、末集优先，其余补齐），
// 避免第 1 集为 SP/失效/网盘时一票否决整季本地剧集。
func buildSeasonProbeOrder(n int) []int {
	if n <= 0 {
		return nil
	}
	seen := make([]bool, n)
	order := make([]int, 0, n)
	push := func(i int) {
		if i >= 0 && i < n && !seen[i] {
			seen[i] = true
			order = append(order, i)
		}
	}
	push(0)
	push(n / 2)
	push(n - 1)
	if n > 3 {
		push(1)
		push(n / 4)
		push((n * 3) / 4)
	}
	for i := 0; i < n; i++ {
		push(i)
	}
	return order
}

// probeSeasonLocalFast 对一季执行快速多点抽检：找到至少 2 集可用 NAS 本地集即提前通过，
// 既防止单集异常误杀整季，也防止仅 1 集本地被误放。
func (b *Bridge) probeSeasonLocalFast(
	fnGet func(string) (map[string]any, error),
	eps []map[string]any,
) (okLocal bool, fsType string, accessMode string, excludeReason string) {
	if len(eps) < 2 {
		return false, "", "", ""
	}
	order := buildSeasonProbeOrder(len(eps))
	// 正常全本地剧只需探 2 集即返回；异常/混合季最多探查 12 集以兼顾准确性与速度
	maxProbes := len(order)
	if maxProbes > 12 {
		maxProbes = 12
	}
	localHits := 0
	directHits := 0
	loopbackHits := 0
	for k := 0; k < maxProbes; k++ {
		epGUID := mvStr(eps[order[k]], "guid")
		if epGUID == "" {
			continue
		}
		p := b.probeEpisodeLocalDetail(fnGet, epGUID)
		if p.IsLocal {
			localHits++
			if p.DirectReadable {
				directHits++
			} else if p.PermissionFallback {
				loopbackHits++
			}
			if fsType == "" {
				fsType = p.FsType
			}
			if localHits >= 2 {
				mode := "direct"
				if directHits == 0 && loopbackHits > 0 {
					mode = "loopback"
				}
				return true, fsType, mode, ""
			}
		} else if excludeReason == "" && p.Reason != "" {
			excludeReason = p.Reason
		}
	}
	if localHits == 1 && excludeReason == "" {
		excludeReason = "本季仅 1 集为 NAS 本地文件，不足 2 集"
	}
	return false, fsType, "", excludeReason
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
			sc.AnalyzedCount = bySeason[sea.SeasonGUID]
			cp.Seasons[j] = sc
		}
		out[i] = cp
	}
	return out
}

func scanCacheScopeKey(call fnOSCall) string {
	tok := strings.TrimSpace(call.Authorization)
	if tok == "" {
		tok = strings.TrimSpace(call.Cookie)
	}
	if tok == "" {
		return "default"
	}
	sum := sha256.Sum256([]byte(tok))
	return hex.EncodeToString(sum[:8])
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

// handleWebSmartSkipScanLocal 并发扫描飞牛媒体库中的全部剧集，高速区分 NAS 本地硬盘剧集与网盘/STRM 剧集。
// 支持按用户隔离缓存（10 分钟内秒开），传 {"force": true} 强制重新扫描。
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

	call, ok := b.authedFnOSCallForAnalysis(r)
	if !ok {
		writeFail(http.StatusUnauthorized, 4010, "请先在 NAS Web 端登录一次飞牛影视账号")
		return
	}
	scopeKey := scanCacheScopeKey(call)

	// 命中当前用户 10 分钟内缓存直接 0ms 返回
	if !force {
		globalLocalScanCache.mu.Lock()
		ent := globalLocalScanCache.entries[scopeKey]
		cachedFresh := ent != nil && !ent.updatedAt.IsZero() && time.Since(ent.updatedAt) < 10*time.Minute
		var cachedLocal []LocalSeriesEntry
		var cachedExcl []ExcludedSeriesEntry
		var cachedLibs []LocalMediaLibraryEntry
		var cachedSummary LocalScanSummary
		if cachedFresh {
			cachedLocal = ent.local
			cachedExcl = ent.excluded
			cachedLibs = ent.libraries
			cachedSummary = ent.summary
		}
		globalLocalScanCache.mu.Unlock()
		if cachedFresh {
			refreshed := b.refreshAnalyzedCounts(cachedLocal)
			writeResult(map[string]any{
				"ok":             true,
				"cached":         true,
				"localSeries":    refreshed,
				"excludedSeries": cachedExcl,
				"libraries":      cachedLibs,
				"localCount":     len(refreshed),
				"excludedCount":  len(cachedExcl),
				"summary":        cachedSummary,
			})
			return
		}
	}

	fnGet := func(path string) (map[string]any, error) {
		return b.callFnOSJSON(http.MethodGet, path, nil, call)
	}
	fnPost := func(path string, payload any) (map[string]any, error) {
		raw, _ := json.Marshal(payload)
		return b.callFnOSJSON(http.MethodPost, path, json.RawMessage(raw), call)
	}

	rawItems, discoveredLibs, err := b.collectAllLibraryTVSeries(fnGet, fnPost)
	if err != nil {
		writeFail(http.StatusBadGateway, 5002, "拉取飞牛剧集列表失败")
		return
	}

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
		idx              int
		local            *LocalSeriesEntry
		excluded         *ExcludedSeriesEntry
		seasonsFound     int
		episodesFound    int
		localEpisodes    int
		loopbackSeasons  int
		skippedSingle    bool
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
				item := rawItems[idx]
				seriesGUID := mvStr(item, "guid")
				title := mvStr(item, "title", "tv_title")
				if seriesGUID == "" {
					continue
				}
				libGUID := mvStr(item, "_library_guid")
				libName := mvStr(item, "_library_name")
				poster := mvStr(item, "poster")
				year := mvStr(item, "release_date", "air_date")
				if len(year) >= 4 {
					year = year[:4]
				}

				var seasonMaps []map[string]any
				if sRaw, serr := fnGet("/v/api/v1/season/list/" + seriesGUID); serr == nil && fnRespOK(sRaw) {
					seasonMaps = extractSliceOfMaps(sRaw)
				}
				// 兜底：部分单层剧集结构没有 season 中间层，直接查 episode/list/{seriesGUID}
				if len(seasonMaps) == 0 {
					if epRaw, eerr := fnGet("/v/api/v1/episode/list/" + seriesGUID); eerr == nil && fnRespOK(epRaw) {
						directEps := extractSliceOfMaps(epRaw)
						if len(directEps) > 0 {
							seasonMaps = []map[string]any{{
								"guid":          seriesGUID,
								"season_number": 1,
								"title":         "第 1 季",
								"_direct_eps":   directEps,
							}}
						}
					}
				}
				if len(seasonMaps) == 0 {
					results <- scanOutcome{idx: idx, skippedSingle: true}
					continue
				}

				localSeasons := make([]LocalSeasonEntry, 0, len(seasonMaps))
				seriesFsType := ""
				excludedReason := ""
				seasonsFound := 0
				episodesFound := 0
				localEpisodes := 0
				loopbackSeasons := 0
				hasMultiEpSeason := false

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

					var eps []map[string]any
					if cached, ok := sm["_direct_eps"].([]map[string]any); ok {
						eps = cached
					} else {
						epRaw, eerr := fnGet("/v/api/v1/episode/list/" + sGUID)
						if eerr != nil || !fnRespOK(epRaw) {
							continue
						}
						eps = extractSliceOfMaps(epRaw)
					}
					seasonsFound++
					episodesFound += len(eps)
					if len(eps) < 2 {
						continue
					}
					hasMultiEpSeason = true
					eps = sortEpisodesForSkip(eps)

					okLocal, fsType, accessMode, rsn := b.probeSeasonLocalFast(fnGet, eps)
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
					if accessMode == "loopback" {
						loopbackSeasons++
					}
					localEpisodes += len(eps)
					localSeasons = append(localSeasons, LocalSeasonEntry{
						SeasonGUID:    sGUID,
						SeasonNumber:  sNum,
						Title:         sTitle,
						EpisodeCount:  len(eps),
						AnalyzedCount: analyzedCnt,
						FsType:        fsType,
						AccessMode:    accessMode,
					})
				}

				out := scanOutcome{
					idx:             idx,
					seasonsFound:    seasonsFound,
					episodesFound:   episodesFound,
					localEpisodes:   localEpisodes,
					loopbackSeasons: loopbackSeasons,
				}
				if len(localSeasons) > 0 {
					out.local = &LocalSeriesEntry{
						SeriesGUID:  seriesGUID,
						Title:       title,
						Poster:      poster,
						Year:        year,
						FsType:      seriesFsType,
						LibraryGUID: libGUID,
						LibraryName: libName,
						Seasons:     localSeasons,
					}
				} else if excludedReason != "" {
					out.excluded = &ExcludedSeriesEntry{
						SeriesGUID:  seriesGUID,
						Title:       title,
						Reason:      excludedReason,
						LibraryGUID: libGUID,
						LibraryName: libName,
					}
				} else if !hasMultiEpSeason {
					out.skippedSingle = true
				}
				results <- out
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
	for res := range results {
		outs = append(outs, res)
	}
	sort.Slice(outs, func(i, j int) bool { return outs[i].idx < outs[j].idx })

	localList := make([]LocalSeriesEntry, 0)
	excludedList := make([]ExcludedSeriesEntry, 0)
	libMap := make(map[string]*LocalMediaLibraryEntry, len(discoveredLibs)+1)
	libOrder := make([]string, 0, len(discoveredLibs)+1)
	for i := range discoveredLibs {
		cp := discoveredLibs[i]
		libMap[cp.GUID] = &cp
		libOrder = append(libOrder, cp.GUID)
	}
	ensureLibBucket := func(guid, name string) *LocalMediaLibraryEntry {
		key := guid
		if key == "" {
			key = "_unassigned"
		}
		if bkt, ok := libMap[key]; ok {
			return bkt
		}
		if name == "" {
			name = "未分类"
		}
		bkt := &LocalMediaLibraryEntry{GUID: key, Name: name}
		libMap[key] = bkt
		libOrder = append(libOrder, key)
		return bkt
	}

	summary := LocalScanSummary{
		MediaLibCount: len(discoveredLibs),
		TotalSeries:   len(rawItems),
	}
	for _, o := range outs {
		summary.TotalSeasons += o.seasonsFound
		summary.TotalEpisodes += o.episodesFound
		summary.LocalEpisodeCount += o.localEpisodes
		summary.PermissionFallbackSeasons += o.loopbackSeasons
		if o.local != nil {
			localList = append(localList, *o.local)
			summary.LocalSeasonCount += len(o.local.Seasons)
			bkt := ensureLibBucket(o.local.LibraryGUID, o.local.LibraryName)
			bkt.LocalCount++
			bkt.TotalCount++
			bkt.SeasonCount += len(o.local.Seasons)
			bkt.EpisodeCount += o.localEpisodes
		} else if o.excluded != nil {
			excludedList = append(excludedList, *o.excluded)
			bkt := ensureLibBucket(o.excluded.LibraryGUID, o.excluded.LibraryName)
			bkt.ExcludedCount++
			bkt.TotalCount++
		} else if o.skippedSingle {
			summary.SkippedSingleCount++
		}
	}
	summary.LocalSeriesCount = len(localList)
	summary.ExcludedSeriesCount = len(excludedList)

	librariesOut := make([]LocalMediaLibraryEntry, 0, len(libOrder))
	for _, k := range libOrder {
		if bkt := libMap[k]; bkt != nil && (bkt.TotalCount > 0 || k != "_unassigned") {
			if bkt.TotalCount > 0 {
				librariesOut = append(librariesOut, *bkt)
			}
		}
	}

	globalLocalScanCache.mu.Lock()
	if len(globalLocalScanCache.entries) >= 16 {
		// 简单淘汰最旧的 scope，防止内存无限增长
		var oldestK string
		var oldestT time.Time
		for k, v := range globalLocalScanCache.entries {
			if oldestK == "" || v.updatedAt.Before(oldestT) {
				oldestK = k
				oldestT = v.updatedAt
			}
		}
		if oldestK != "" {
			delete(globalLocalScanCache.entries, oldestK)
		}
	}
	globalLocalScanCache.entries[scopeKey] = &localScanCacheEntry{
		updatedAt: time.Now(),
		local:     localList,
		excluded:  excludedList,
		libraries: librariesOut,
		summary:   summary,
	}
	globalLocalScanCache.mu.Unlock()

	writeResult(map[string]any{
		"ok":             true,
		"cached":         false,
		"localSeries":    localList,
		"excludedSeries": excludedList,
		"libraries":      librariesOut,
		"localCount":     len(localList),
		"excludedCount":  len(excludedList),
		"summary":        summary,
	})
}

type seasonAnalyzeParams struct {
	SeasonGUID  string
	SeriesTitle string
	SeasonTitle string
	Force       bool
}

type seasonAnalyzeResult struct {
	Task          *AnalysisTaskStatus
	LocalEpisodes int
	ExcludedCount int
	TotalEpisodes int
}

// prepareAndSubmitSeasonAnalysis Web 端与 /api/v1 外部客户端共用的按季准备与入队逻辑：
// 拉取集列表 → 正片优先排序 → 6 并发本地鉴别（含权限受限本地文件回环标识）→ 提交分析队列。
func (b *Bridge) prepareAndSubmitSeasonAnalysis(call fnOSCall, params seasonAnalyzeParams) (*seasonAnalyzeResult, int, int, error) {
	sGUID := strings.TrimSpace(params.SeasonGUID)
	if sGUID == "" {
		return nil, http.StatusBadRequest, 4001, fmt.Errorf("缺少 seasonGuid")
	}
	fnGet := func(path string) (map[string]any, error) {
		return b.callFnOSJSON(http.MethodGet, path, nil, call)
	}
	epRaw, err := fnGet("/v/api/v1/episode/list/" + sGUID)
	if err != nil || !fnRespOK(epRaw) {
		return nil, http.StatusBadGateway, 5002, fmt.Errorf("拉取本季剧集列表失败")
	}
	eps := sortEpisodesForSkip(extractSliceOfMaps(epRaw))
	totalEps := len(eps)
	if totalEps < 2 {
		return nil, http.StatusBadRequest, 4002, fmt.Errorf("本季集数不足 2 集（仅 %d 集），无法执行同季指纹比对", totalEps)
	}

	maxEps := b.getSmartSkipConfig().MaxEpisodesPerSeason
	if maxEps > 0 && len(eps) > maxEps {
		eps = eps[:maxEps]
	}

	type epProbeResult struct {
		idx     int
		input   *AnalyzeEpisodeInput
		exclude string
	}
	const epWorkers = 6
	jobs := make(chan int, len(eps))
	results := make(chan epProbeResult, len(eps))
	var wg sync.WaitGroup
	for w := 0; w < epWorkers; w++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for idx := range jobs {
				ep := eps[idx]
				epGUID := mvStr(ep, "guid")
				if epGUID == "" {
					continue
				}
				epNum := int(mvInt64(ep, "episode_number", "index_number"))
				if epNum <= 0 {
					epNum = idx + 1
				}
				p := b.probeEpisodeLocalDetail(fnGet, epGUID)
				if !p.IsLocal {
					results <- epProbeResult{idx: idx, exclude: p.Reason}
					continue
				}
				dur := p.Duration
				if dur <= 0 {
					dur = normalizeDurationSec(float64(mvInt64(ep, "duration")))
				}
				results <- epProbeResult{
					idx: idx,
					input: &AnalyzeEpisodeInput{
						GUID:               epGUID,
						MediaGUID:          p.MediaGUID,
						FilePath:           p.FilePath,
						EpisodeNumber:      epNum,
						Duration:           dur,
						PermissionFallback: p.PermissionFallback,
					},
				}
			}
		}()
	}
	for i := range eps {
		jobs <- i
	}
	close(jobs)
	wg.Wait()
	close(results)

	collected := make([]epProbeResult, 0, len(eps))
	for r := range results {
		collected = append(collected, r)
	}
	sort.Slice(collected, func(i, j int) bool { return collected[i].idx < collected[j].idx })

	resolved := make([]AnalyzeEpisodeInput, 0, len(eps))
	excludedReasons := make(map[string]int)
	for _, r := range collected {
		if r.input != nil {
			resolved = append(resolved, *r.input)
		} else if r.exclude != "" {
			excludedReasons[r.exclude]++
		}
	}

	if len(resolved) < 2 {
		reasonSummary := fmt.Sprintf("本季共 %d 集，但未检测到至少 2 集可用 NAS 本地硬盘文件", len(eps))
		bestRsn := ""
		bestCnt := 0
		for rsn, cnt := range excludedReasons {
			if rsn != "" && cnt > bestCnt {
				bestRsn = rsn
				bestCnt = cnt
			}
		}
		if bestRsn != "" {
			reasonSummary = fmt.Sprintf("本季文件不适用于 NAS 本地分析（%s，共排除 %d/%d 集）", bestRsn, bestCnt, len(eps))
		}
		return nil, http.StatusBadRequest, 4003, fmt.Errorf("%s", reasonSummary)
	}

	callCopy := call
	st, err := b.submitAnalysisTask(AnalyzeRequest{
		Type:        "SEASON",
		SeasonGUID:  sGUID,
		SeriesTitle: strings.TrimSpace(params.SeriesTitle),
		SeasonTitle: strings.TrimSpace(params.SeasonTitle),
		Force:       params.Force,
		Episodes:    resolved,
		fnCall:      &callCopy,
	})
	if err != nil {
		return nil, http.StatusBadRequest, 4004, err
	}
	return &seasonAnalyzeResult{
		Task:          st,
		LocalEpisodes: len(resolved),
		ExcludedCount: len(eps) - len(resolved),
		TotalEpisodes: totalEps,
	}, http.StatusOK, 0, nil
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
	res, httpCode, _, err := b.prepareAndSubmitSeasonAnalysis(call, seasonAnalyzeParams{
		SeasonGUID:  body.SeasonGUID,
		SeriesTitle: body.SeriesTitle,
		SeasonTitle: body.SeasonTitle,
		Force:       body.Force,
	})
	if err != nil {
		writeErr(w, httpCode, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":            true,
		"task":          res.Task,
		"localEpisodes": res.LocalEpisodes,
		"excludedCount": res.ExcludedCount,
		"totalEpisodes": res.TotalEpisodes,
	})
}

func (b *Bridge) buildSmartSkipListPayload() map[string]any {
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
	// 放宽至 200 条，完整展示批量分析 50+ 季时的所有任务状态
	if len(tasks) > 200 {
		tasks = tasks[:200]
	}

	return map[string]any{
		"ok":          true,
		"ffmpegPath":  findFfmpegBinary(),
		"ffmpegReady": findFfmpegBinary() != "",
		"config":      b.getSmartSkipConfig(),
		"segments":    segments,
		"tasks":       tasks,
	}
}

// handleWebSmartSkipList 返回所有已分析分段明细（按剧集/季聚合）及最近分析任务状态。
func (b *Bridge) handleWebSmartSkipList(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, b.buildSmartSkipListPayload())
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
	writeClientAPIJSON(w, b.buildSmartSkipListPayload())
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
	call, okCall := b.authedFnOSCallForAnalysis(r)
	if !okCall {
		writeClientAPIError(w, http.StatusUnauthorized, 4010, "请先在 NAS Web 端登录一次飞牛影视账号")
		return
	}
	res, httpCode, apiCode, err := b.prepareAndSubmitSeasonAnalysis(call, seasonAnalyzeParams{
		SeasonGUID:  req.SeasonGUID,
		SeriesTitle: req.SeriesTitle,
		SeasonTitle: req.SeasonTitle,
		Force:       req.Force,
	})
	if err != nil {
		writeClientAPIError(w, httpCode, apiCode, err.Error())
		return
	}
	writeClientAPIJSON(w, map[string]any{
		"ok":            true,
		"task":          res.Task,
		"localEpisodes": res.LocalEpisodes,
		"excludedCount": res.ExcludedCount,
		"totalEpisodes": res.TotalEpisodes,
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
