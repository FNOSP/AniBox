// Package bridge —— smart_skip_nas.go：NAS 本地智能片头片尾分析引擎（借鉴飞鲸分析任务流）。
//
// 核心原理：
//   1. 利用飞牛 NAS 本机 ffmpeg 直接读取本地媒体文件，对同一季多集分别抽取：
//      - 片头窗口（前 6 分钟，上限为时长的 35%）
//      - 片尾窗口（后 5 分钟，上限为时长的 35%）
//      输出 800Hz 单声道 16-bit PCM 流，实时聚合成 4Hz（每 0.25s 一帧）的对数 RMS 能量包络。
//   2. 对同季多集的能量包络做滑动归一化互相关（NCC），定位每集之间高度相似的公共 OP / ED 区间
//      （天然支持不同集数片头前「前情提要」偏移不一致的情况）。
//   3. 分析结果持久化至 $TRIM_PKGVAR/smart_skip_segments.json，供 Web 端、桌面端与手机端共用。
package bridge

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"math"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

const (
	nasSkipSampleRate   = 800
	nasSkipFrameHz      = 4 // 每秒 4 帧（0.25s/帧）
	nasSkipSamplesFrame = nasSkipSampleRate / nasSkipFrameHz
	nasSkipIntroWindow  = 360.0 // 片头扫描前 6 分钟
	nasSkipOutroWindow  = 300.0 // 片尾扫描后 5 分钟
	nasSkipMinSegSec    = 25.0  // 最短有效 OP/ED 时长
	nasSkipMaxSegSec    = 180.0 // 最长有效 OP/ED 时长
	nasSkipSegmentsFile = "smart_skip_segments.json"
	nasSkipConfigKey    = "smart_skip_nas_config"
)

// SmartSkipSegment 单集片头片尾分析结果（秒，与飞鲸 /api/analysis/segments 语义对齐）。
type SmartSkipSegment struct {
	EpisodeGUID   string  `json:"episodeGuid"`
	SeasonGUID    string  `json:"seasonGuid,omitempty"`
	SeriesTitle   string  `json:"seriesTitle,omitempty"`
	SeasonTitle   string  `json:"seasonTitle,omitempty"`
	EpisodeNumber int     `json:"episodeNumber,omitempty"`
	IntroStart    float64 `json:"introStart"`
	IntroEnd      float64 `json:"introEnd"`
	CreditsStart  float64 `json:"creditsStart"`
	CreditsEnd    float64 `json:"creditsEnd"`
	Duration      float64 `json:"duration"`
	Confidence    float64 `json:"confidence"`
	Source        string  `json:"source"`
	UpdatedAt     int64   `json:"updatedAt"`
}

// SmartSkipConfig 跳过策略、分析计划与音频指纹参数配置。
type SmartSkipConfig struct {
	Enabled               bool    `json:"enabled"`
	SkipIntro             bool    `json:"skipIntro"`
	SkipCredits           bool    `json:"skipCredits"`
	AutoSkip              bool    `json:"autoSkip"`
	AutoAnalyzeOnPlay     bool    `json:"autoAnalyzeOnPlay"`
	ScheduleEnabled       bool    `json:"scheduleEnabled"`
	ScheduleIntervalHours int     `json:"scheduleIntervalHours"`
	IntroWindowSec        int     `json:"introWindowSec"`
	OutroWindowSec        int     `json:"outroWindowSec"`
	MinSegmentSec         int     `json:"minSegmentSec"`
	MaxSegmentSec         int     `json:"maxSegmentSec"`
	CorrThreshold         float64 `json:"corrThreshold"`
	MaxEpisodesPerSeason  int     `json:"maxEpisodesPerSeason"`
	ScanRecap             bool    `json:"scanRecap"`
	ScanPreview           bool    `json:"scanPreview"`
	FallbackWeb           bool    `json:"fallbackWeb"`
}

func defaultSmartSkipConfig() SmartSkipConfig {
	return SmartSkipConfig{
		Enabled:               true,
		SkipIntro:             true,
		SkipCredits:           true,
		AutoSkip:              false,
		AutoAnalyzeOnPlay:     false,
		ScheduleEnabled:       false,
		ScheduleIntervalHours: 24,
		IntroWindowSec:        int(nasSkipIntroWindow),
		OutroWindowSec:        int(nasSkipOutroWindow),
		MinSegmentSec:         int(nasSkipMinSegSec),
		MaxSegmentSec:         int(nasSkipMaxSegSec),
		CorrThreshold:         0.78,
		MaxEpisodesPerSeason:  0, // 0 表示不限制，分析整季全部集数
		ScanRecap:             false,
		ScanPreview:           false,
		FallbackWeb:           true,
	}
}

func normalizeSmartSkipConfig(cfg SmartSkipConfig) SmartSkipConfig {
	if cfg.ScheduleIntervalHours < 1 {
		cfg.ScheduleIntervalHours = 24
	} else if cfg.ScheduleIntervalHours > 168 {
		cfg.ScheduleIntervalHours = 168
	}
	if cfg.IntroWindowSec < 120 {
		cfg.IntroWindowSec = 120
	} else if cfg.IntroWindowSec > 600 {
		cfg.IntroWindowSec = 600
	}
	if cfg.OutroWindowSec < 120 {
		cfg.OutroWindowSec = 120
	} else if cfg.OutroWindowSec > 600 {
		cfg.OutroWindowSec = 600
	}
	if cfg.MinSegmentSec < 15 {
		cfg.MinSegmentSec = 15
	} else if cfg.MinSegmentSec > 60 {
		cfg.MinSegmentSec = 60
	}
	if cfg.MaxSegmentSec < cfg.MinSegmentSec+30 {
		cfg.MaxSegmentSec = 180
	} else if cfg.MaxSegmentSec > 240 {
		cfg.MaxSegmentSec = 240
	}
	if cfg.CorrThreshold < 0.55 || cfg.CorrThreshold > 0.95 {
		cfg.CorrThreshold = 0.78
	}
	if cfg.MaxEpisodesPerSeason < 0 {
		cfg.MaxEpisodesPerSeason = 0
	} else if cfg.MaxEpisodesPerSeason > 500 {
		cfg.MaxEpisodesPerSeason = 500
	}
	return cfg
}

// AnalysisTaskStatus 异步分析任务状态。
type AnalysisTaskStatus struct {
	GUID        string `json:"guid"`
	Type        string `json:"type"` // SEASON | EPISODE
	Title       string `json:"title,omitempty"`
	Status      string `json:"status"` // IDLE | PENDING | RUNNING | COMPLETED | FAILED
	Progress    int    `json:"progress"`
	Total       int    `json:"total"`
	Completed   int    `json:"completed"`
	Message     string `json:"message,omitempty"`
	UpdatedAt   int64  `json:"updatedAt"`
}

// AnalyzeEpisodeInput 单集分析输入参数。
type AnalyzeEpisodeInput struct {
	GUID               string  `json:"guid"`
	MediaGUID          string  `json:"mediaGuid,omitempty"`
	FilePath           string  `json:"filePath"`
	EpisodeNumber      int     `json:"episodeNumber"`
	Duration           float64 `json:"duration"`
	PermissionFallback bool    `json:"permissionFallback,omitempty"`
}

// AnalyzeRequest 提交分析请求。
type AnalyzeRequest struct {
	Type        string                `json:"type"` // SEASON | EPISODE
	SeasonGUID  string                `json:"seasonGuid"`
	GUID        string                `json:"guid"`
	SeriesTitle string                `json:"seriesTitle,omitempty"`
	SeasonTitle string                `json:"seasonTitle,omitempty"`
	Force       bool                  `json:"force"`
	Episodes    []AnalyzeEpisodeInput `json:"episodes"`
	fnCall      *fnOSCall             `json:"-"`
}

type smartSkipManager struct {
	mu       sync.Mutex
	loaded   bool
	segments map[string]*SmartSkipSegment   // episodeGuid -> segment
	tasks    map[string]*AnalysisTaskStatus // type:guid -> status
	sem      chan struct{}                  // 限制并发，避免打满 NAS CPU/IO
}

func newSmartSkipManager() *smartSkipManager {
	return &smartSkipManager{
		segments: make(map[string]*SmartSkipSegment),
		tasks:    make(map[string]*AnalysisTaskStatus),
		sem:      make(chan struct{}, 1),
	}
}

func (b *Bridge) smartSkipSegmentsPath() string {
	if strings.TrimSpace(b.varDir) == "" {
		return ""
	}
	return filepath.Join(b.varDir, nasSkipSegmentsFile)
}

func (b *Bridge) loadSmartSkipLocked() {
	if b.smartSkip.loaded {
		return
	}
	b.smartSkip.loaded = true
	p := b.smartSkipSegmentsPath()
	if p == "" {
		return
	}
	raw, err := os.ReadFile(p)
	if err != nil || len(raw) == 0 {
		return
	}
	var list []*SmartSkipSegment
	if err := json.Unmarshal(raw, &list); err != nil {
		return
	}
	for _, seg := range list {
		if seg != nil && strings.TrimSpace(seg.EpisodeGUID) != "" {
			b.smartSkip.segments[seg.EpisodeGUID] = seg
		}
	}
}

func (b *Bridge) saveSmartSkipLocked() {
	p := b.smartSkipSegmentsPath()
	if p == "" {
		return
	}
	list := make([]*SmartSkipSegment, 0, len(b.smartSkip.segments))
	for _, seg := range b.smartSkip.segments {
		list = append(list, seg)
	}
	sort.Slice(list, func(i, j int) bool {
		return list[i].UpdatedAt > list[j].UpdatedAt
	})
	if data, err := json.MarshalIndent(list, "", "  "); err == nil {
		// 原子写盘（tmp + rename），避免 NAS 断电或并发写入损坏片头片尾缓存文件
		dir := filepath.Dir(p)
		if f, cerr := os.CreateTemp(dir, ".smart_skip_*.tmp"); cerr == nil {
			tmpPath := f.Name()
			_, werr := f.Write(data)
			clErr := f.Close()
			if werr == nil && clErr == nil {
				_ = os.Chmod(tmpPath, 0o600)
				if os.Rename(tmpPath, p) == nil {
					return
				}
			}
			_ = os.Remove(tmpPath)
		}
		_ = os.WriteFile(p, data, 0o600)
	}
}

// GetSmartSkipSegment 查询已落盘的 NAS 本地分析结果（供 Web / 桌面 / 手机端共用）。
func (b *Bridge) GetSmartSkipSegment(episodeGUID string) *SmartSkipSegment {
	episodeGUID = strings.TrimSpace(episodeGUID)
	if b == nil || b.smartSkip == nil || episodeGUID == "" {
		return nil
	}
	b.smartSkip.mu.Lock()
	defer b.smartSkip.mu.Unlock()
	b.loadSmartSkipLocked()
	if seg, ok := b.smartSkip.segments[episodeGUID]; ok && seg != nil {
		cp := *seg
		return &cp
	}
	return nil
}

func (b *Bridge) getSmartSkipConfig() SmartSkipConfig {
	cfg := defaultSmartSkipConfig()
	if b == nil || b.cfg == nil {
		return cfg
	}
	if raw, ok := b.cfg.GetSetting(nasSkipConfigKey); ok && strings.TrimSpace(raw) != "" {
		_ = json.Unmarshal([]byte(raw), &cfg)
	}
	return normalizeSmartSkipConfig(cfg)
}

func (b *Bridge) saveSmartSkipConfig(cfg SmartSkipConfig) {
	if b == nil || b.cfg == nil {
		return
	}
	cfg = normalizeSmartSkipConfig(cfg)
	if raw, err := json.Marshal(cfg); err == nil {
		_ = b.cfg.SetSetting(nasSkipConfigKey, string(raw))
	}
}

// ───────────────────────── 音频包络提取与跨集公共片段比对算法 ─────────────────────────

// extractAudioEnvelope 使用本机 ffmpeg 抽取指定区间的 4Hz 对数 RMS 能量包络。
func extractAudioEnvelope(ctx context.Context, ffmpegBin, filePath string, startSec, maxDurSec float64) ([]float64, error) {
	if startSec < 0 {
		startSec = 0
	}
	if maxDurSec <= 0 {
		return nil, fmt.Errorf("invalid duration")
	}
	args := []string{
		"-hide_banner",
		"-loglevel", "error",
		"-ss", fmt.Sprintf("%.2f", startSec),
		"-t", fmt.Sprintf("%.2f", maxDurSec),
		"-i", filePath,
		"-vn",
		"-ac", "1",
		"-ar", fmt.Sprintf("%d", nasSkipSampleRate),
		"-f", "s16le",
		"pipe:1",
	}
	cmd := exec.CommandContext(ctx, ffmpegBin, args...)
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return nil, err
	}
	if err := cmd.Start(); err != nil {
		return nil, err
	}

	frameBytes := nasSkipSamplesFrame * 2
	buf := make([]byte, frameBytes)
	env := make([]float64, 0, int(maxDurSec*nasSkipFrameHz)+8)
	for {
		_, rerr := io.ReadFull(stdout, buf)
		if rerr != nil {
			break
		}
		var sumSq float64
		for i := 0; i < frameBytes; i += 2 {
			v := int16(binary.LittleEndian.Uint16(buf[i : i+2]))
			f := float64(v) / 32768.0
			sumSq += f * f
		}
		rms := math.Sqrt(sumSq / float64(nasSkipSamplesFrame))
		env = append(env, math.Log1p(rms*50.0))
	}
	_ = cmd.Wait()
	if len(env) < int(nasSkipMinSegSec*nasSkipFrameHz) {
		return nil, fmt.Errorf("音频包络过短（%d 帧）", len(env))
	}
	return env, nil
}

// CommonSegmentMatch 表示在两条包络曲线中找到的共同片段（帧坐标）。
type CommonSegmentMatch struct {
	StartA     float64
	EndA       float64
	StartB     float64
	EndB       float64
	Confidence float64
}

// FindCommonAudioSegment 在两条 4Hz 音频包络曲线中寻找持续 >= minLenSec 的公共片段。
func FindCommonAudioSegment(a, b []float64, frameHz int, minLenSec, maxLenSec float64) (CommonSegmentMatch, bool) {
	return FindCommonAudioSegmentWithThresh(a, b, frameHz, minLenSec, maxLenSec, 0.78)
}

// FindCommonAudioSegmentWithThresh 支持自定义 NCC 相关度阈值的公共片段匹配。
func FindCommonAudioSegmentWithThresh(a, b []float64, frameHz int, minLenSec, maxLenSec, corrThresh float64) (CommonSegmentMatch, bool) {
	if frameHz <= 0 {
		frameHz = nasSkipFrameHz
	}
	if corrThresh < 0.55 || corrThresh > 0.95 {
		corrThresh = 0.78
	}
	minFrames := int(minLenSec * float64(frameHz))
	maxFrames := int(maxLenSec * float64(frameHz))
	if len(a) < minFrames || len(b) < minFrames {
		return CommonSegmentMatch{}, false
	}

	const win = 20 // 5 秒局部窗口做相关度判定
	const gapTol = 12 // 允许最多 3 秒瞬时波动（如旁白/转场）

	best := CommonSegmentMatch{}
	bestScore := 0.0

	maxLag := len(a) - minFrames
	minLag := -(len(b) - minFrames)

	for lag := minLag; lag <= maxLag; lag += 2 {
		// 对齐起点：a[i] 对应 b[i - lag]
		startA := 0
		if lag > 0 {
			startA = lag
		}
		endA := len(a)
		if len(b)+lag < endA {
			endA = len(b) + lag
		}
		overlap := endA - startA
		if overlap < minFrames {
			continue
		}

		// 按步长 2 帧滑动计算局部窗口相关系数
		runStart := -1
		runLastGood := -1
		runCorrSum := 0.0
		runCorrCnt := 0

		flushRun := func() {
			if runStart < 0 || runLastGood <= runStart {
				return
			}
			// 取滑窗中心并向内收紧弱匹配边缘（排除过渡帧），精度收束至 ±1s 内
			half := win / 2
			sa := runStart + half
			ea := runLastGood + half
			for sa < ea && sa < len(a) && sa-lag >= 0 && sa-lag < len(b) && math.Abs(a[sa]-b[sa-lag]) > 0.35 {
				sa++
			}
			for ea > sa && ea-1 < len(a) && ea-1-lag >= 0 && ea-1-lag < len(b) && math.Abs(a[ea-1]-b[ea-1-lag]) > 0.35 {
				ea--
			}
			segFrames := ea - sa
			if segFrames >= minFrames {
				if segFrames > maxFrames {
					segFrames = maxFrames
				}
				avgCorr := runCorrSum / float64(maxInt(runCorrCnt, 1))
				score := avgCorr * math.Sqrt(float64(segFrames))
				if score > bestScore {
					bestScore = score
					sb := sa - lag
					best = CommonSegmentMatch{
						StartA:     float64(sa) / float64(frameHz),
						EndA:       float64(sa+segFrames) / float64(frameHz),
						StartB:     float64(sb) / float64(frameHz),
						EndB:       float64(sb+segFrames) / float64(frameHz),
						Confidence: math.Min(1.0, math.Max(0, avgCorr)),
					}
				}
			}
			runStart = -1
			runLastGood = -1
			runCorrSum = 0
			runCorrCnt = 0
		}

		for i := startA; i+win <= endA; i += 2 {
			j := i - lag
			c := pearsonCorr(a[i:i+win], b[j:j+win])
			if c >= corrThresh {
				if runStart < 0 {
					runStart = i
				}
				runLastGood = i
				runCorrSum += c
				runCorrCnt++
			} else if runStart >= 0 && i-runLastGood > gapTol {
				flushRun()
			}
		}
		flushRun()
	}

	if bestScore <= 0 {
		return CommonSegmentMatch{}, false
	}
	return best, true
}

func pearsonCorr(x, y []float64) float64 {
	n := len(x)
	if n == 0 || len(y) != n {
		return 0
	}
	var sumX, sumY float64
	for i := 0; i < n; i++ {
		sumX += x[i]
		sumY += y[i]
	}
	mx := sumX / float64(n)
	my := sumY / float64(n)
	var num, denX, denY float64
	for i := 0; i < n; i++ {
		dx := x[i] - mx
		dy := y[i] - my
		num += dx * dy
		denX += dx * dx
		denY += dy * dy
	}
	// 排除双双静音（方差极小）导致的伪高相关
	if denX < 1e-4 || denY < 1e-4 {
		return 0
	}
	return num / math.Sqrt(denX*denY)
}

func maxInt(a, b int) int {
	if a > b {
		return a
	}
	return b
}

// ───────────────────────── 异步任务调度 ─────────────────────────

func taskKey(kind, guid string) string {
	return strings.ToUpper(strings.TrimSpace(kind)) + ":" + strings.TrimSpace(guid)
}

func (b *Bridge) submitAnalysisTask(req AnalyzeRequest) (*AnalysisTaskStatus, error) {
	kind := strings.ToUpper(strings.TrimSpace(req.Type))
	if kind == "" {
		kind = "SEASON"
	}
	targetGUID := strings.TrimSpace(req.SeasonGUID)
	if targetGUID == "" {
		targetGUID = strings.TrimSpace(req.GUID)
	}
	if targetGUID == "" && len(req.Episodes) > 0 {
		targetGUID = strings.TrimSpace(req.Episodes[0].GUID)
	}
	if targetGUID == "" {
		return nil, fmt.Errorf("缺少 guid 或 seasonGuid")
	}
	if len(req.Episodes) < 2 {
		return nil, fmt.Errorf("NAS 本地片头片尾分析至少需要同一季的 2 集本地文件")
	}
	ffmpegBin := findFfmpegBinary()
	if ffmpegBin == "" {
		return nil, fmt.Errorf("当前 NAS 未找到可用的 ffmpeg，无法执行本地分析")
	}

	key := taskKey(kind, targetGUID)
	now := time.Now().UnixMilli()
	b.smartSkip.mu.Lock()
	if cur, ok := b.smartSkip.tasks[key]; ok && (cur.Status == "PENDING" || cur.Status == "RUNNING") {
		cp := *cur
		b.smartSkip.mu.Unlock()
		return &cp, nil
	}
	taskTitle := strings.TrimSpace(req.SeriesTitle)
	if stTitle := strings.TrimSpace(req.SeasonTitle); stTitle != "" && stTitle != taskTitle {
		if taskTitle != "" {
			taskTitle += " " + stTitle
		} else {
			taskTitle = stTitle
		}
	}
	st := &AnalysisTaskStatus{
		GUID:      targetGUID,
		Type:      kind,
		Title:     taskTitle,
		Status:    "PENDING",
		Progress:  0,
		Total:     len(req.Episodes),
		Completed: 0,
		Message:   "已加入分析队列",
		UpdatedAt: now,
	}
	b.smartSkip.tasks[key] = st
	cp := *st
	b.smartSkip.mu.Unlock()

	go b.runSeasonAnalysis(key, ffmpegBin, req)
	return &cp, nil
}

func (b *Bridge) updateTask(key string, fn func(*AnalysisTaskStatus)) {
	b.smartSkip.mu.Lock()
	defer b.smartSkip.mu.Unlock()
	if st, ok := b.smartSkip.tasks[key]; ok {
		fn(st)
		st.UpdatedAt = time.Now().UnixMilli()
	}
}

func (b *Bridge) runSeasonAnalysis(key, ffmpegBin string, req AnalyzeRequest) {
	b.smartSkip.sem <- struct{}{}
	defer func() { <-b.smartSkip.sem }()

	b.updateTask(key, func(st *AnalysisTaskStatus) {
		st.Status = "RUNNING"
		st.Message = "正在检测章节与提取 32-bit 声学指纹…"
	})

	type epData struct {
		ep         AnalyzeEpisodeInput
		inputSrc   string
		ch         ChapterSkipResult
		introFP    *AudioFingerprint
		outroFP    *AudioFingerprint
		outroStart float64
		introWin   float64
		outroWin   float64
	}

	valid := make([]epData, 0, len(req.Episodes))
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Minute)
	defer cancel()

	cfg := b.getSmartSkipConfig()
	introWinCfg := float64(cfg.IntroWindowSec)
	outroWinCfg := float64(cfg.OutroWindowSec)
	minSegCfg := float64(cfg.MinSegmentSec)
	maxSegCfg := float64(cfg.MaxSegmentSec)
	corrThreshCfg := cfg.CorrThreshold

	// 预扫描需要走本机回环读取的权限受限本机硬盘文件（严格白名单，绝不放行网盘/远程挂载）
	loopbackWhitelist := make(map[string]bool)
	accessCache := make([]localPathProbe, len(req.Episodes))
	for i, ep := range req.Episodes {
		fp := strings.TrimSpace(ep.FilePath)
		if fp == "" {
			continue
		}
		acc := probeLocalPathAccess(fp, nil)
		accessCache[i] = acc
		if acc.IsLocalDisk && acc.PermissionDenied && strings.TrimSpace(ep.MediaGUID) != "" {
			loopbackWhitelist[strings.TrimSpace(ep.MediaGUID)] = true
		}
	}

	var loopProxy *localLoopbackRangeProxy
	if len(loopbackWhitelist) > 0 {
		var call fnOSCall
		hasCall := false
		if req.fnCall != nil && strings.TrimSpace(req.fnCall.Authorization) != "" {
			call = *req.fnCall
			hasCall = true
		} else if tok := strings.TrimSpace(b.serverFnToken()); tok != "" {
			call = fnOSCall{Authorization: tok, Cookie: "Trim-MC-token=" + tok}
			hasCall = true
		}
		if hasCall {
			if p, perr := b.startLocalLoopbackRangeProxy(call, loopbackWhitelist); perr == nil {
				loopProxy = p
				defer loopProxy.Close()
				log.Printf("[smart-skip] 季=%s 检测到 %d 集本机权限受限文件，已启用一次性本机回环直读", req.SeasonGUID, len(loopbackWhitelist))
			} else {
				log.Printf("[smart-skip] 季=%s 启动本机回环直读失败: %v", req.SeasonGUID, perr)
			}
		}
	}

	skippedNonLocal := 0
	firstSkipReason := ""
	permissionBlocked := 0
	extractFailed := 0
	firstExtractErr := ""
	chapterDirectHits := 0
	loopbackUsed := 0
	seasonForceSpectral := false
	hasChromaprint := false
	hasSpectral := false

	for idx, ep := range req.Episodes {
		fp := strings.TrimSpace(ep.FilePath)
		if fp == "" {
			skippedNonLocal++
			if firstSkipReason == "" {
				firstSkipReason = "缺少本机文件路径"
			}
			continue
		}
		acc := accessCache[idx]
		inputSrc := ""
		if acc.IsLocalDisk && acc.DirectReadable {
			inputSrc = fp
		} else if acc.IsLocalDisk && acc.PermissionDenied {
			if mg := strings.TrimSpace(ep.MediaGUID); mg != "" && loopProxy != nil {
				inputSrc = loopProxy.URLFor(mg)
				loopbackUsed++
			} else {
				permissionBlocked++
				continue
			}
		} else {
			skippedNonLocal++
			if firstSkipReason == "" && acc.Reason != "" {
				firstSkipReason = acc.Reason
			}
			continue
		}

		// 规范化传入时长，并通过 ffprobe 一次读取章节标记与真实媒体时长
		ep.Duration = normalizeDurationSec(ep.Duration)
		ch := probeEpisodeChapters(ctx, ffmpegBin, inputSrc, ep.Duration)
		if ep.Duration <= 0 && ch.Duration > 0 {
			ep.Duration = ch.Duration
		}
		if ch.HasIntro && ch.HasCredits {
			chapterDirectHits++
			valid = append(valid, epData{ep: ep, inputSrc: inputSrc, ch: ch})
		} else {
			// 第 2 层：Chromaprint 优先，不支持或覆盖不足时自动回落纯 Go 32-bit 频谱差分声学指纹
			var introFP *AudioFingerprint
			var introWin float64
			var epIntroErr error
			if !ch.HasIntro {
				introWin = introWinCfg
				if ep.Duration > 0 && ep.Duration*0.40 < introWin {
					introWin = ep.Duration * 0.40
				}
				if introWin < minSegCfg {
					introWin = introWinCfg
				}
				if f, err := extractAudioFingerprintWithOptions(ctx, ffmpegBin, inputSrc, 0, introWin, seasonForceSpectral); err == nil {
					introFP = f
					if f.Method == "spectral32" {
						hasSpectral = true
						seasonForceSpectral = true
					} else if f.Method == "chromaprint" {
						hasChromaprint = true
					}
				} else {
					epIntroErr = err
				}
			}
			var outroFP *AudioFingerprint
			var outroStart float64
			var outroWin float64
			var epOutroErr error
			if !ch.HasCredits && ep.Duration > minSegCfg*2 {
				outroWin = outroWinCfg
				if ep.Duration*0.40 < outroWin {
					outroWin = ep.Duration * 0.40
				}
				outroStart = math.Max(0, ep.Duration-outroWin)
				if f, err := extractAudioFingerprintWithOptions(ctx, ffmpegBin, inputSrc, outroStart, outroWin, seasonForceSpectral); err == nil {
					outroFP = f
					if f.Method == "spectral32" {
						hasSpectral = true
						seasonForceSpectral = true
					} else if f.Method == "chromaprint" {
						hasChromaprint = true
					}
				} else {
					epOutroErr = err
				}
			}
			if ch.HasIntro || ch.HasCredits || introFP != nil || outroFP != nil {
				valid = append(valid, epData{
					ep:         ep,
					inputSrc:   inputSrc,
					ch:         ch,
					introFP:    introFP,
					outroFP:    outroFP,
					outroStart: outroStart,
					introWin:   introWin,
					outroWin:   outroWin,
				})
			} else {
				extractFailed++
				errPick := epIntroErr
				if errPick == nil {
					errPick = epOutroErr
				}
				if errPick != nil {
					if firstExtractErr == "" {
						firstExtractErr = errPick.Error()
					}
					log.Printf("[smart-skip] 季=%s 第%d集(%s) 指纹提取失败: %v", req.SeasonGUID, ep.EpisodeNumber, filepath.Base(fp), errPick)
				}
			}
		}

		prog := int(float64(idx+1) / float64(len(req.Episodes)) * 70.0)
		b.updateTask(key, func(st *AnalysisTaskStatus) {
			st.Completed = idx + 1
			st.Progress = prog
		})
	}

	// 同季若因单集降级导致同时存在 chromaprint 与 spectral32，将少数 chromaprint 集补算为 spectral32 确保全季可互相匹配
	if hasChromaprint && hasSpectral {
		for i := range valid {
			if valid[i].introFP != nil && valid[i].introFP.Method != "spectral32" && valid[i].introWin > 0 {
				if f, err := extractAudioFingerprintWithOptions(ctx, ffmpegBin, valid[i].inputSrc, 0, valid[i].introWin, true); err == nil {
					valid[i].introFP = f
				}
			}
			if valid[i].outroFP != nil && valid[i].outroFP.Method != "spectral32" && valid[i].outroWin > 0 {
				if f, err := extractAudioFingerprintWithOptions(ctx, ffmpegBin, valid[i].inputSrc, valid[i].outroStart, valid[i].outroWin, true); err == nil {
					valid[i].outroFP = f
				}
			}
		}
	}

	if len(valid) == 0 || (len(valid) < 2 && chapterDirectHits == 0) {
		var msg string
		switch {
		case extractFailed > 0:
			detail := firstExtractErr
			if detail == "" {
				detail = "ffmpeg 未能解出有效音频流"
			}
			msg = fmt.Sprintf("本季共 %d 集，音频指纹提取失败 %d 集（%s）", len(req.Episodes), extractFailed, detail)
		case permissionBlocked > 0:
			msg = fmt.Sprintf("本季共 %d 集，%d 集本地文件无直接读取权限且未能启用飞牛本机回环读取，请在 NAS 端重新登录后重试", len(req.Episodes), permissionBlocked)
		case skippedNonLocal > 0:
			rsn := firstSkipReason
			if rsn == "" {
				rsn = "网盘/远程挂载或不可读文件"
			}
			msg = fmt.Sprintf("已自动排除 %d/%d 集（%s），可用 NAS 本地剧集不足 2 集", skippedNonLocal, len(req.Episodes), rsn)
		default:
			msg = fmt.Sprintf("本季共 %d 集，有效可比对集数仅 %d 集（不足 2 集），无法执行同季指纹比对", len(req.Episodes), len(valid))
		}
		log.Printf("[smart-skip] 任务失败 key=%s: %s", key, msg)
		b.updateTask(key, func(st *AnalysisTaskStatus) {
			st.Status = "FAILED"
			st.Progress = 100
			st.Message = msg
		})
		return
	}

	b.updateTask(key, func(st *AnalysisTaskStatus) {
		st.Progress = 75
		st.Message = "正在执行多集共识声学指纹比对…"
	})

	// 为第 i 集挑选最多 6 个邻近与分布参考集（兼顾第 1 集无 OP、特别篇及半年番中途换 OP1/OP2 场景）
	pickPeers := func(i, n int) []int {
		cand := []int{i - 1, i + 1, i - 2, i + 2, i - 3, i + 3, n / 3, (2 * n) / 3, n / 2, 1, n - 1}
		seen := map[int]bool{i: true}
		out := make([]int, 0, 6)
		for _, c := range cand {
			if c < 0 || c >= n || seen[c] {
				continue
			}
			seen[c] = true
			out = append(out, c)
			if len(out) >= 6 {
				break
			}
		}
		return out
	}

	now := time.Now().UnixMilli()
	foundCount := 0
	b.smartSkip.mu.Lock()
	b.loadSmartSkipLocked()
	for i := 0; i < len(valid); i++ {
		cur := valid[i]
		peers := pickPeers(i, len(valid))

		seg := &SmartSkipSegment{
			EpisodeGUID:   cur.ep.GUID,
			SeasonGUID:    req.SeasonGUID,
			SeriesTitle:   strings.TrimSpace(req.SeriesTitle),
			SeasonTitle:   strings.TrimSpace(req.SeasonTitle),
			EpisodeNumber: cur.ep.EpisodeNumber,
			Duration:      cur.ep.Duration,
			Source:        "nas-fp",
			UpdatedAt:     now,
		}

		// 片头：优先章节直读，其次多集声学指纹共识
		if cur.ch.HasIntro {
			seg.IntroStart = cur.ch.IntroStart
			seg.IntroEnd = cur.ch.IntroEnd
			seg.Confidence = 1.0
			seg.Source = "chapter"
		} else if cur.introFP != nil {
			var bestMatch CommonSegmentMatch
			bestFound := false
			for _, p := range peers {
				ref := valid[p]
				if ref.introFP == nil || ref.introFP.Method != cur.introFP.Method {
					continue
				}
				if m, ok := FindCommonFingerprintSegment(cur.introFP, ref.introFP, minSegCfg, maxSegCfg, corrThreshCfg); ok {
					if !bestFound || m.Confidence > bestMatch.Confidence {
						bestMatch = m
						bestFound = true
					}
				}
			}
			if bestFound {
				seg.IntroStart = math.Round(bestMatch.StartA*10) / 10
				seg.IntroEnd = math.Round(bestMatch.EndA*10) / 10
				seg.Confidence = math.Round(bestMatch.Confidence*1000) / 1000
				seg.Source = cur.introFP.Method
			}
		}

		// 片尾：优先章节直读，其次多集声学指纹共识
		if cur.ch.HasCredits {
			seg.CreditsStart = cur.ch.CreditsStart
			seg.CreditsEnd = cur.ch.CreditsEnd
			if seg.Confidence == 0 {
				seg.Confidence = 1.0
				seg.Source = "chapter"
			}
		} else if cur.outroFP != nil {
			var bestMatch CommonSegmentMatch
			bestFound := false
			for _, p := range peers {
				ref := valid[p]
				if ref.outroFP == nil || ref.outroFP.Method != cur.outroFP.Method {
					continue
				}
				if m, ok := FindCommonFingerprintSegment(cur.outroFP, ref.outroFP, minSegCfg, maxSegCfg, corrThreshCfg); ok {
					if !bestFound || m.Confidence > bestMatch.Confidence {
						bestMatch = m
						bestFound = true
					}
				}
			}
			if bestFound {
				seg.CreditsStart = math.Round((cur.outroStart+bestMatch.StartA)*10) / 10
				seg.CreditsEnd = math.Round((cur.outroStart+bestMatch.EndA)*10) / 10
				if seg.Confidence == 0 {
					seg.Confidence = math.Round(bestMatch.Confidence*1000) / 1000
					seg.Source = cur.outroFP.Method
				}
			}
		}

		if seg.IntroEnd > seg.IntroStart || seg.CreditsEnd > seg.CreditsStart {
			b.smartSkip.segments[cur.ep.GUID] = seg
			foundCount++
		}
	}
	b.saveSmartSkipLocked()
	b.smartSkip.mu.Unlock()

	b.updateTask(key, func(st *AnalysisTaskStatus) {
		st.Status = "COMPLETED"
		st.Progress = 100
		st.Completed = len(valid)
		if loopbackUsed > 0 {
			st.Message = fmt.Sprintf("分析完成：共扫描 %d 集（含 %d 集本机回环读取），识别出 %d 集片头/片尾", len(valid), loopbackUsed, foundCount)
		} else {
			st.Message = fmt.Sprintf("分析完成：共扫描 %d 集，识别出 %d 集片头/片尾", len(valid), foundCount)
		}
	})
}

// ───────────────────────── 对外 /api/v1/analysis/*（授权码鉴权） ─────────────────────────

func (b *Bridge) handleV1Analyze(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeClientAPIError(w, http.StatusMethodNotAllowed, 4005, "仅支持 POST")
		return
	}
	_, body, ok := b.verifyExternalClientAuth(w, r, false)
	if !ok {
		return
	}
	var req AnalyzeRequest
	if err := json.Unmarshal(body, &req); err != nil {
		writeClientAPIError(w, http.StatusBadRequest, 4000, "请求 JSON 无效")
		return
	}
	st, err := b.submitAnalysisTask(req)
	if err != nil {
		writeClientAPIError(w, http.StatusBadRequest, 4002, err.Error())
		return
	}
	writeClientAPIJSON(w, st)
}

func (b *Bridge) handleV1AnalysisStatus(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeClientAPIError(w, http.StatusMethodNotAllowed, 4005, "仅支持 GET")
		return
	}
	if _, _, ok := b.verifyExternalClientAuth(w, r, true); !ok {
		return
	}
	kind := strings.ToUpper(strings.TrimSpace(r.URL.Query().Get("type")))
	if kind == "" {
		kind = "SEASON"
	}
	guid := strings.TrimSpace(r.URL.Query().Get("guid"))
	key := taskKey(kind, guid)

	b.smartSkip.mu.Lock()
	st, exists := b.smartSkip.tasks[key]
	var out AnalysisTaskStatus
	if exists && st != nil {
		out = *st
	} else {
		out = AnalysisTaskStatus{GUID: guid, Type: kind, Status: "IDLE"}
	}
	b.smartSkip.mu.Unlock()
	writeClientAPIJSON(w, out)
}

func (b *Bridge) handleV1AnalysisSegments(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeClientAPIError(w, http.StatusMethodNotAllowed, 4005, "仅支持 GET")
		return
	}
	if _, _, ok := b.verifyExternalClientAuth(w, r, true); !ok {
		return
	}
	epGUID := strings.TrimSpace(r.URL.Query().Get("episodeGuid"))
	seg := b.GetSmartSkipSegment(epGUID)
	if seg == nil {
		writeClientAPIJSON(w, map[string]any{
			"episodeGuid": epGUID,
			"found":       false,
		})
		return
	}
	writeClientAPIJSON(w, map[string]any{
		"episodeGuid":  seg.EpisodeGUID,
		"seasonGuid":   seg.SeasonGUID,
		"found":        true,
		"introStart":   seg.IntroStart,
		"introEnd":     seg.IntroEnd,
		"creditsStart": seg.CreditsStart,
		"creditsEnd":   seg.CreditsEnd,
		"duration":     seg.Duration,
		"confidence":   seg.Confidence,
		"source":       seg.Source,
		"updatedAt":    seg.UpdatedAt,
	})
}

func (b *Bridge) handleV1SmartSkipConfig(w http.ResponseWriter, r *http.Request) {
	switch r.Method {
	case http.MethodGet:
		if _, _, ok := b.verifyExternalClientAuth(w, r, true); !ok {
			return
		}
		writeClientAPIJSON(w, b.getSmartSkipConfig())
	case http.MethodPost:
		_, body, ok := b.verifyExternalClientAuth(w, r, false)
		if !ok {
			return
		}
		var cfg SmartSkipConfig
		if err := json.Unmarshal(body, &cfg); err != nil {
			writeClientAPIError(w, http.StatusBadRequest, 4000, "配置 JSON 无效")
			return
		}
		b.saveSmartSkipConfig(cfg)
		writeClientAPIJSON(w, normalizeSmartSkipConfig(cfg))
	default:
		writeClientAPIError(w, http.StatusMethodNotAllowed, 4005, "仅支持 GET / POST")
	}
}

// ───────────────────────── Web 管理端接口（/app/anibox/api/bridge/smart-skip/*） ─────────────────────────

func (b *Bridge) MountSmartSkip(mux *http.ServeMux) {
	mux.HandleFunc("/app/anibox/api/bridge/smart-skip/summary", b.handleWebSmartSkipSummary)
	mux.HandleFunc("/app/anibox/api/bridge/smart-skip/config", b.handleWebSmartSkipConfig)
	mux.HandleFunc("/app/anibox/api/bridge/smart-skip/analyze", b.handleWebSmartSkipAnalyze)
	mux.HandleFunc("/app/anibox/api/bridge/smart-skip/analyze-season", b.handleWebSmartSkipAnalyzeSeason)
	mux.HandleFunc("/app/anibox/api/bridge/smart-skip/scan-local", b.handleWebSmartSkipScanLocal)
	mux.HandleFunc("/app/anibox/api/bridge/smart-skip/list", b.handleWebSmartSkipList)
	mux.HandleFunc("/app/anibox/api/bridge/smart-skip/segment/update", b.handleWebSmartSkipUpdateSegment)
	mux.HandleFunc("/app/anibox/api/bridge/smart-skip/delete", b.handleWebSmartSkipDelete)
	mux.HandleFunc("/app/anibox/api/bridge/smart-skip/status", b.handleWebSmartSkipStatus)
	mux.HandleFunc("/app/anibox/api/bridge/smart-skip/segments", b.handleWebSmartSkipSegments)
	mux.HandleFunc("/app/anibox/api/bridge/smart-skip/clear", b.handleWebSmartSkipClear)
}

func (b *Bridge) handleWebSmartSkipSummary(w http.ResponseWriter, r *http.Request) {
	b.smartSkip.mu.Lock()
	b.loadSmartSkipLocked()
	segCount := len(b.smartSkip.segments)
	tasks := make([]AnalysisTaskStatus, 0, len(b.smartSkip.tasks))
	for _, t := range b.smartSkip.tasks {
		tasks = append(tasks, *t)
	}
	b.smartSkip.mu.Unlock()
	sort.Slice(tasks, func(i, j int) bool { return tasks[i].UpdatedAt > tasks[j].UpdatedAt })
	if len(tasks) > 50 {
		tasks = tasks[:50]
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":           true,
		"ffmpegPath":   findFfmpegBinary(),
		"ffmpegReady":  findFfmpegBinary() != "",
		"segmentCount": segCount,
		"config":       b.getSmartSkipConfig(),
		"recentTasks":  tasks,
	})
}

func (b *Bridge) handleWebSmartSkipConfig(w http.ResponseWriter, r *http.Request) {
	if r.Method == http.MethodGet {
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "config": b.getSmartSkipConfig()})
		return
	}
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var cfg SmartSkipConfig
	if err := json.NewDecoder(io.LimitReader(r.Body, 16*1024)).Decode(&cfg); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	b.saveSmartSkipConfig(cfg)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "config": normalizeSmartSkipConfig(cfg)})
}

func (b *Bridge) handleWebSmartSkipAnalyze(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req AnalyzeRequest
	if err := json.NewDecoder(io.LimitReader(r.Body, 1*1024*1024)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	st, err := b.submitAnalysisTask(req)
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "task": st})
}

func (b *Bridge) handleWebSmartSkipStatus(w http.ResponseWriter, r *http.Request) {
	kind := strings.ToUpper(strings.TrimSpace(r.URL.Query().Get("type")))
	if kind == "" {
		kind = "SEASON"
	}
	guid := strings.TrimSpace(r.URL.Query().Get("guid"))
	key := taskKey(kind, guid)
	b.smartSkip.mu.Lock()
	st, ok := b.smartSkip.tasks[key]
	var out AnalysisTaskStatus
	if ok && st != nil {
		out = *st
	} else {
		out = AnalysisTaskStatus{GUID: guid, Type: kind, Status: "IDLE"}
	}
	b.smartSkip.mu.Unlock()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "task": out})
}

func (b *Bridge) handleWebSmartSkipSegments(w http.ResponseWriter, r *http.Request) {
	epGUID := strings.TrimSpace(r.URL.Query().Get("episodeGuid"))
	seg := b.GetSmartSkipSegment(epGUID)
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":      true,
		"found":   seg != nil,
		"segment": seg,
	})
}

func (b *Bridge) handleWebSmartSkipClear(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	b.smartSkip.mu.Lock()
	b.smartSkip.segments = make(map[string]*SmartSkipSegment)
	b.saveSmartSkipLocked()
	b.smartSkip.mu.Unlock()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}
