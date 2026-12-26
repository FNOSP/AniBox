package bridge

import (
	"bytes"
	"context"
	"fmt"
	"log"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"sync"
	"time"

	"fntvplus/internal/gateway"
)

/* ───────────────────────── 内嵌文本字幕零转码独立抽取（ffmpeg -vn -an） ───────────────────────── */

const (
	subExtractMaxBytes    = 4 << 20 // 单条字幕上限 4MB
	subExtractCacheLimit  = 24
	subExtractCacheTTL    = 30 * time.Minute
	subExtractTimeout     = 90 * time.Second
	subExtractFirstCueMax = 8 * time.Second
	subExtractInitMaxBuf  = 256 * 1024 // 首条真实对白等待缓冲上限（兼容含大样式头的动漫 ASS）
)

// subExtractSem 限制全局并发 ffmpeg 抽轨进程数，避免并发拖动/切集打满 NAS CPU 与磁盘 IO。
var subExtractSem = make(chan struct{}, 2)

type subExtractCacheEntry struct {
	data        []byte
	contentType string
	format      string
	expiresAt   time.Time
	lastUsed    time.Time
}

type subExtractInflight struct {
	done chan struct{}
	data []byte
	ct   string
	fmt  string
	err  error
	code int
}

var (
	ffmpegBinOnce sync.Once
	ffmpegBinPath string

	subExtractMu       sync.Mutex
	subExtractCache    = map[string]subExtractCacheEntry{}
	subExtractInflightMap = map[string]*subExtractInflight{}
)

// findFfmpegBinary 探测飞牛宿主机上可用的 ffmpeg 可执行文件。
func findFfmpegBinary() string {
	ffmpegBinOnce.Do(func() {
		if p, err := exec.LookPath("ffmpeg"); err == nil && p != "" {
			ffmpegBinPath = p
			return
		}
		candidates := []string{
			"/usr/bin/ffmpeg",
			"/usr/local/bin/ffmpeg",
			"/usr/trim/bin/ffmpeg",
			"/usr/trim/media/bin/ffmpeg",
			"/var/apps/trim.media/target/bin/ffmpeg",
			"/var/apps/trim.media/target/ffmpeg/ffmpeg",
		}
		for _, c := range candidates {
			if st, err := os.Stat(c); err == nil && !st.IsDir() {
				ffmpegBinPath = c
				return
			}
		}
	})
	return ffmpegBinPath
}

func getSubExtractCache(key string) (subExtractCacheEntry, bool) {
	subExtractMu.Lock()
	defer subExtractMu.Unlock()
	e, ok := subExtractCache[key]
	if !ok {
		return subExtractCacheEntry{}, false
	}
	now := time.Now()
	if now.After(e.expiresAt) {
		delete(subExtractCache, key)
		return subExtractCacheEntry{}, false
	}
	e.lastUsed = now
	subExtractCache[key] = e
	return e, true
}

func putSubExtractCache(key string, data []byte, contentType, format string) {
	if len(data) == 0 || len(data) > subExtractMaxBytes {
		return
	}
	now := time.Now()
	subExtractMu.Lock()
	defer subExtractMu.Unlock()
	for k, v := range subExtractCache {
		if now.After(v.expiresAt) {
			delete(subExtractCache, k)
		}
	}
	if len(subExtractCache) >= subExtractCacheLimit {
		var oldestKey string
		var oldestAt time.Time
		for k, v := range subExtractCache {
			if oldestKey == "" || v.lastUsed.Before(oldestAt) {
				oldestKey = k
				oldestAt = v.lastUsed
			}
		}
		if oldestKey != "" {
			delete(subExtractCache, oldestKey)
		}
	}
	subExtractCache[key] = subExtractCacheEntry{
		data:        data,
		contentType: contentType,
		format:      format,
		expiresAt:   now.Add(subExtractCacheTTL),
		lastUsed:    now,
	}
}

func sanitizeHeaderVal(v string) string {
	v = strings.ReplaceAll(v, "\r", "")
	v = strings.ReplaceAll(v, "\n", "")
	return strings.TrimSpace(v)
}

func parseNonNegIntParam(raw string) (int, bool) {
	s := strings.TrimSpace(raw)
	if s == "" {
		return -1, false
	}
	n, err := strconv.Atoi(s)
	if err != nil || n < 0 || n > 1024 {
		return -1, false
	}
	return n, true
}

// buildSubExtractArgsAt 构造只抽字幕轨、零视频转码且支持快速输入 seek 的 ffmpeg 参数。
func buildSubExtractArgsAt(input, userAgent string, headers []string, mapSpec, outCodec, outFormat string, startSec float64) []string {
	args := []string{
		"-nostdin",
		"-hide_banner",
		"-loglevel", "error",
	}
	isHTTP := strings.HasPrefix(input, "http://") || strings.HasPrefix(input, "https://")
	if isHTTP {
		if ua := sanitizeHeaderVal(userAgent); ua != "" {
			args = append(args, "-user_agent", ua)
		}
		if len(headers) > 0 {
			clean := make([]string, 0, len(headers))
			for _, h := range headers {
				if s := sanitizeHeaderVal(h); s != "" {
					clean = append(clean, s)
				}
			}
			if len(clean) > 0 {
				args = append(args, "-headers", strings.Join(clean, "\r\n")+"\r\n")
			}
		}
		args = append(args, "-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "2")
	}
	if isHTTP {
		args = append(args,
			"-analyzeduration", "1000000",
			"-probesize", "1000000",
		)
	} else {
		// 本机硬盘读取极快，放宽探测窗口兼容内嵌数十 MB 字体的动漫 ASS MKV
		args = append(args,
			"-analyzeduration", "3000000",
			"-probesize", "8000000",
		)
	}
	if startSec > 2 {
		// -ss 放在 -i 之前走容器索引快速跳读；-copyts 保留绝对时间戳以精准对齐 video.currentTime
		args = append(args, "-ss", fmt.Sprintf("%.2f", startSec), "-copyts")
	}
	args = append(args,
		"-i", input,
		"-map", mapSpec,
		"-vn", "-an", "-dn",
		"-c:s", outCodec,
		"-flush_packets", "1",
		"-f", outFormat,
		"pipe:1",
	)
	return args
}

// buildSubExtractArgs 构造只抽字幕轨、零视频转码的 ffmpeg 参数（保留兼容旧调用/测试）。
func buildSubExtractArgs(input, userAgent string, headers []string, mapSpec, outCodec, outFormat string) []string {
	return buildSubExtractArgsAt(input, userAgent, headers, mapSpec, outCodec, outFormat, 0)
}

func pickExtractProfiles(codecHint string) []struct {
	codec  string
	format string
	ct     string
} {
	low := strings.ToLower(strings.TrimSpace(codecHint))
	if strings.Contains(low, "ass") || strings.Contains(low, "ssa") {
		// 实测飞牛宿主机 ffmpeg 对流式 HTTP MKV 输出 webvtt 首包最稳（683ms 秒出）；
		// 优先 webvtt，避免 copy/ass 失败白等超时。
		return []struct {
			codec  string
			format string
			ct     string
		}{
			{codec: "webvtt", format: "webvtt", ct: "text/vtt; charset=utf-8"},
			{codec: "copy", format: "ass", ct: "text/x-ssa; charset=utf-8"},
		}
	}
	if strings.Contains(low, "vtt") || strings.Contains(low, "mov_text") {
		return []struct {
			codec  string
			format string
			ct     string
		}{
			{codec: "webvtt", format: "webvtt", ct: "text/vtt; charset=utf-8"},
			{codec: "srt", format: "srt", ct: "application/x-subrip; charset=utf-8"},
		}
	}
	return []struct {
		codec  string
		format string
		ct     string
	}{
		{codec: "webvtt", format: "webvtt", ct: "text/vtt; charset=utf-8"},
		{codec: "srt", format: "srt", ct: "application/x-subrip; charset=utf-8"},
	}
}

type limitedBuffer struct {
	buf   bytes.Buffer
	limit int
	over  bool
}

func (l *limitedBuffer) Write(p []byte) (int, error) {
	if l.buf.Len()+len(p) > l.limit {
		l.over = true
		return 0, fmt.Errorf("subtitle exceeds %d bytes", l.limit)
	}
	return l.buf.Write(p)
}

func (b *Bridge) runFfmpegSubExtract(ctx context.Context, ffmpegBin, input, ua string, headers []string, subIndex, subOrder int, codecHint string) ([]byte, string, string, error) {
	mapSpecs := make([]string, 0, 2)
	if subIndex >= 0 {
		mapSpecs = append(mapSpecs, fmt.Sprintf("0:%d", subIndex))
	}
	if subOrder >= 0 {
		spec := fmt.Sprintf("0:s:%d", subOrder)
		if len(mapSpecs) == 0 || mapSpecs[0] != spec {
			mapSpecs = append(mapSpecs, spec)
		}
	}
	if len(mapSpecs) == 0 {
		return nil, "", "", fmt.Errorf("缺少有效的字幕轨索引")
	}
	profiles := pickExtractProfiles(codecHint)
	var lastErr error
	for _, mapSpec := range mapSpecs {
		for _, prof := range profiles {
			args := buildSubExtractArgs(input, ua, headers, mapSpec, prof.codec, prof.format)
			cmd := exec.CommandContext(ctx, ffmpegBin, args...)
			out := &limitedBuffer{limit: subExtractMaxBytes}
			var errBuf bytes.Buffer
			cmd.Stdout = out
			cmd.Stderr = &errBuf
			err := cmd.Run()
			if err == nil && out.buf.Len() > 0 {
				return out.buf.Bytes(), prof.ct, prof.format, nil
			}
			if ctx.Err() != nil {
				return nil, "", "", ctx.Err()
			}
			errMsg := strings.TrimSpace(errBuf.String())
			if len(errMsg) > 240 {
				errMsg = errMsg[:240]
			}
			lastErr = fmt.Errorf("map=%s codec=%s err=%v stderr=%s", mapSpec, prof.codec, err, errMsg)
		}
	}
	if lastErr == nil {
		lastErr = fmt.Errorf("字幕抽取结果为空")
	}
	return nil, "", "", lastErr
}

func parseNonNegFloatParam(raw string) float64 {
	s := strings.TrimSpace(raw)
	if s == "" {
		return 0
	}
	v, err := strconv.ParseFloat(s, 64)
	if err != nil || v < 0 || v > 86400 {
		return 0
	}
	return v
}

// hasSubtitleCuePayload 判断缓冲字节中是否已出现至少一条真实字幕对白，
// 防止 FFmpeg 仅输出 "WEBVTT\n\n" 或 "[Script Info]..." 文件头就骗过首包检测导致前端永久卡在「加载中…」。
func hasSubtitleCuePayload(data []byte, format string) bool {
	if len(data) == 0 {
		return false
	}
	s := strings.ReplaceAll(string(data), "\r\n", "\n")
	lowFmt := strings.ToLower(strings.TrimSpace(format))
	if lowFmt == "ass" || lowFmt == "ssa" {
		for _, line := range strings.Split(s, "\n") {
			trimmed := strings.TrimSpace(line)
			if len(trimmed) > 9 && strings.EqualFold(trimmed[:9], "dialogue:") {
				// 确保整行已完整刷出（位于最后一个换行前，或含足够逗号字段）
				if strings.Count(trimmed, ",") >= 9 {
					return true
				}
			}
		}
		return false
	}
	// WebVTT / SRT：必须出现 "-->" 时间轴行，且其后已有非空字幕文本行
	lines := strings.Split(s, "\n")
	sawArrow := false
	for _, raw := range lines {
		line := strings.TrimSpace(raw)
		if !sawArrow {
			if strings.Contains(line, "-->") {
				sawArrow = true
			}
			continue
		}
		if line == "" {
			sawArrow = false
			continue
		}
		return true
	}
	return false
}

// isNetworkOrVirtualFsType 判断 Linux 挂载文件系统类型是否为网盘/远程/FUSE 挂载（非本机真实硬盘）。
func isNetworkOrVirtualFsType(fsType string) bool {
	low := strings.ToLower(strings.TrimSpace(fsType))
	if low == "" {
		return false
	}
	if strings.HasPrefix(low, "fuse") ||
		strings.HasPrefix(low, "nfs") ||
		strings.HasPrefix(low, "smb") ||
		strings.HasPrefix(low, "cifs") ||
		strings.HasPrefix(low, "dav") ||
		strings.HasPrefix(low, "webdav") ||
		strings.HasPrefix(low, "rclone") ||
		strings.HasPrefix(low, "sshfs") ||
		strings.HasPrefix(low, "clouddrive") ||
		strings.HasPrefix(low, "alist") ||
		strings.HasPrefix(low, "openlist") ||
		low == "9p" ||
		low == "afpfs" ||
		low == "glusterfs" ||
		low == "ceph" {
		return true
	}
	return false
}

// detectMountFsTypeFromProc 从 /proc/self/mountinfo（或 /proc/mounts）按最长前缀解析路径所在挂载文件系统类型。
func detectMountFsTypeFromProc(targetPath string) string {
	data, err := os.ReadFile("/proc/self/mountinfo")
	if err == nil && len(data) > 0 {
		bestLen := -1
		bestFs := ""
		for _, line := range strings.Split(string(data), "\n") {
			if line == "" {
				continue
			}
			sep := strings.Index(line, " - ")
			if sep <= 0 {
				continue
			}
			left := strings.Fields(line[:sep])
			right := strings.Fields(line[sep+3:])
			if len(left) < 5 || len(right) < 1 {
				continue
			}
			mountPoint := strings.ReplaceAll(left[4], `\040`, " ")
			if mountPoint == "" {
				continue
			}
			matched := mountPoint == "/" ||
				targetPath == mountPoint ||
				strings.HasPrefix(targetPath, strings.TrimRight(mountPoint, "/")+"/")
			if matched && len(mountPoint) > bestLen {
				bestLen = len(mountPoint)
				bestFs = right[0]
			}
		}
		if bestFs != "" {
			return bestFs
		}
	}
	return ""
}

// isStreamCloudOrRemote 判断飞牛 /v/api/v1/stream 响应是否指向云盘 / STRM / 远程挂载。
func isStreamCloudOrRemote(st map[string]any) bool {
	if st == nil {
		return false
	}
	if cs, ok := st["cloud_storage_info"].(map[string]any); ok {
		if numAt(cs, "cloud_storage_type") > 0 {
			return true
		}
		if strAt(cs, "cloud_storage_name") != "" || strAt(cs, "mount_type") != "" {
			return true
		}
	}
	if dlList, ok := st["direct_link_qualities"].([]any); ok {
		for _, it := range dlList {
			if m, ok := it.(map[string]any); ok && strings.TrimSpace(strAt(m, "url")) != "" {
				return true
			}
		}
	}
	if fs, ok := st["file_stream"].(map[string]any); ok {
		if strings.HasSuffix(strings.ToLower(strings.TrimSpace(strAt(fs, "file_name"))), ".strm") {
			return true
		}
	}
	return false
}

// resolveLocalMediaPath 尝试从飞牛服务端 stream 接口获取可读的本机真实硬盘路径（严格排除网盘/STRM/FUSE/远程挂载）。
// 返回 (localPath, isCloud)。
func (b *Bridge) resolveLocalMediaPath(creds streamCreds, mediaGUID string) (string, bool) {
	if mediaGUID == "" || creds.Token == "" {
		return "", false
	}
	raw, err := b.fnCallSigned(creds, http.MethodPost, "/v/api/v1/stream",
		mustJSON(map[string]any{
			"header":     map[string]any{"User-Agent": []string{"trim_player"}},
			"level":      1,
			"media_guid": mediaGUID,
			"ip":         stringToUUID("webapp"),
		}))
	if err != nil || !fnRespOK(raw) {
		return "", false
	}
	st := fnRespData(raw)
	if isStreamCloudOrRemote(st) {
		return "", true
	}
	fs, _ := st["file_stream"].(map[string]any)
	if fs == nil {
		return "", false
	}
	for _, key := range []string{"path", "file_path", "local_path"} {
		p := strings.TrimSpace(strAt(fs, key))
		if p == "" || !strings.HasPrefix(p, "/") {
			continue
		}
		if fsType := detectMountFsTypeFromProc(p); isNetworkOrVirtualFsType(fsType) {
			log.Printf("[webapp-subextract] 检测到远程/FUSE 挂载路径 (fstype=%s)，跳过本机直抽: media=%s", fsType, mediaGUID)
			return "", true
		}
		if info, err := os.Stat(p); err == nil && !info.IsDir() {
			return p, false
		}
	}
	return "", false
}

// streamFfmpegSubExtract 流式抽取字幕并边读边 flush 给客户端（避免大文件等 EOF 一直 pending）。
func (b *Bridge) streamFfmpegSubExtract(
	ctx context.Context,
	w http.ResponseWriter,
	flusher http.Flusher,
	ffmpegBin, input, ua string,
	headers []string,
	subIndex, subOrder int,
	codecHint string,
	startSec float64,
) ([]byte, string, string, bool, error) {
	mapSpecs := make([]string, 0, 2)
	if subIndex >= 0 {
		mapSpecs = append(mapSpecs, fmt.Sprintf("0:%d", subIndex))
	}
	if subOrder >= 0 {
		spec := fmt.Sprintf("0:s:%d", subOrder)
		if len(mapSpecs) == 0 || mapSpecs[0] != spec {
			mapSpecs = append(mapSpecs, spec)
		}
	}
	if len(mapSpecs) == 0 {
		return nil, "", "", false, fmt.Errorf("缺少有效的字幕轨索引")
	}
	profiles := pickExtractProfiles(codecHint)
	var lastErr error
	for _, mapSpec := range mapSpecs {
		for _, prof := range profiles {
			attemptCtx, attemptCancel := context.WithCancel(ctx)
			args := buildSubExtractArgsAt(input, ua, headers, mapSpec, prof.codec, prof.format, startSec)
			cmd := exec.CommandContext(attemptCtx, ffmpegBin, args...)
			stdout, err := cmd.StdoutPipe()
			if err != nil {
				attemptCancel()
				lastErr = err
				continue
			}
			var errBuf bytes.Buffer
			cmd.Stderr = &errBuf
			if err := cmd.Start(); err != nil {
				attemptCancel()
				lastErr = err
				continue
			}

			// 持续读取直到真正产出第一条字幕对白（或到达 EOF / 超时），
			// 绝不能仅因读到 8 字节 "WEBVTT\n\n" 或 "[Script Info]" 文件头就提前回 200 卡死前端。
			type readChunk struct {
				data []byte
				err  error
			}
			readCh := make(chan readChunk, 4)
			go func() {
				defer close(readCh)
				tmp := make([]byte, 4096)
				for {
					n, rerr := stdout.Read(tmp)
					var copied []byte
					if n > 0 {
						copied = make([]byte, n)
						copy(copied, tmp[:n])
					}
					select {
					case readCh <- readChunk{data: copied, err: rerr}:
					case <-attemptCtx.Done():
						return
					}
					if rerr != nil {
						return
					}
				}
			}()

			var initBuf bytes.Buffer
			eofReached := false
			gotRealCue := false
			firstTimer := time.NewTimer(subExtractFirstCueMax)
		waitFirstCue:
			for {
				select {
				case ch, ok := <-readCh:
					if !ok {
						eofReached = true
						break waitFirstCue
					}
					if len(ch.data) > 0 {
						if initBuf.Len()+len(ch.data) <= subExtractInitMaxBuf {
							initBuf.Write(ch.data)
						}
						if hasSubtitleCuePayload(initBuf.Bytes(), prof.format) {
							gotRealCue = true
							if ch.err != nil {
								eofReached = true
							}
							break waitFirstCue
						}
					}
					if ch.err != nil {
						eofReached = true
						break waitFirstCue
					}
				case <-firstTimer.C:
					attemptCancel()
					_ = cmd.Process.Kill()
					_ = cmd.Wait()
					lastErr = fmt.Errorf("map=%s codec=%s 真实首条字幕超时(>%s, buf=%dB)", mapSpec, prof.codec, subExtractFirstCueMax, initBuf.Len())
					break waitFirstCue
				case <-ctx.Done():
					firstTimer.Stop()
					attemptCancel()
					_ = cmd.Process.Kill()
					_ = cmd.Wait()
					return nil, "", "", false, ctx.Err()
				}
			}
			firstTimer.Stop()

			if !gotRealCue {
				attemptCancel()
				if eofReached {
					_ = cmd.Wait()
					errMsg := strings.TrimSpace(errBuf.String())
					if len(errMsg) > 200 {
						errMsg = errMsg[:200]
					}
					lastErr = fmt.Errorf("map=%s codec=%s 未产出有效字幕行 (buf=%dB) stderr=%s", mapSpec, prof.codec, initBuf.Len(), errMsg)
				}
				continue
			}

			// 已经拿到真实首批对白：立刻写入响应头并 flush，后续边抽边推给前端实时渲染
			w.Header().Set("Content-Type", prof.ct)
			w.Header().Set("X-Sub-Extract-Format", prof.format)
			w.Header().Set("X-Sub-Extract-Cache", "STREAM")
			w.Header().Set("Cache-Control", "no-store")
			w.WriteHeader(http.StatusOK)

			var cacheBuf bytes.Buffer
			cacheable := startSec <= 2
			initBytes := initBuf.Bytes()
			if _, werr := w.Write(initBytes); werr != nil {
				attemptCancel()
				_ = cmd.Process.Kill()
				_ = cmd.Wait()
				return nil, prof.ct, prof.format, true, nil
			}
			if flusher != nil {
				flusher.Flush()
			}
			if cacheable && len(initBytes) <= subExtractMaxBytes {
				cacheBuf.Write(initBytes)
			} else {
				cacheable = false
			}

			if !eofReached {
				for ch := range readCh {
					if len(ch.data) > 0 {
						if _, werr := w.Write(ch.data); werr != nil {
							attemptCancel()
							_ = cmd.Process.Kill()
							_ = cmd.Wait()
							return nil, prof.ct, prof.format, true, nil
						}
						if flusher != nil {
							flusher.Flush()
						}
						if cacheable && cacheBuf.Len()+len(ch.data) <= subExtractMaxBytes {
							cacheBuf.Write(ch.data)
						} else {
							cacheable = false
						}
					}
					if ch.err != nil {
						break
					}
				}
			}
			attemptCancel()
			waitErr := cmd.Wait()
			// 仅当 ffmpeg 完整正常退出且未超时才写入缓存，严禁缓存超时截断的半截字幕
			if waitErr == nil && ctx.Err() == nil && cacheable && hasSubtitleCuePayload(cacheBuf.Bytes(), prof.format) {
				return cacheBuf.Bytes(), prof.ct, prof.format, true, nil
			}
			return nil, prof.ct, prof.format, true, nil
		}
	}
	if lastErr == nil {
		lastErr = fmt.Errorf("字幕抽取结果为空")
	}
	return nil, "", "", false, lastErr
}

// handleStreamSubtitleExtract 独立抽取内嵌文本字幕轨（零视频转码），供前端 TextSubtitleOverlay / JASSUB 渲染。
// 支持本地直读加速、-ss 快速 seek 及 HTTP 流式边抽边显。
func (b *Bridge) handleStreamSubtitleExtract(w http.ResponseWriter, r *http.Request, guid string) {
	if !gateway.SafePathToken(guid) {
		writeErr(w, http.StatusBadRequest, "非法 guid")
		return
	}
	creds := b.credsFromRequest(r)
	if creds.Token == "" {
		writeErr(w, http.StatusUnauthorized, "未完成飞牛授权，无法访问飞牛影视资源")
		return
	}
	mediaGUID := strings.TrimSpace(r.URL.Query().Get("mediaGuid"))
	if mediaGUID == "" || !gateway.SafePathToken(mediaGUID) {
		writeErr(w, http.StatusBadRequest, "缺少或非法 mediaGuid")
		return
	}
	subIndex, hasSubIdx := parseNonNegIntParam(r.URL.Query().Get("subIndex"))
	subOrder, hasSubOrder := parseNonNegIntParam(r.URL.Query().Get("subOrder"))
	if !hasSubIdx && !hasSubOrder {
		writeErr(w, http.StatusBadRequest, "缺少 subIndex 或 subOrder")
		return
	}
	startSec := parseNonNegFloatParam(r.URL.Query().Get("startSec"))
	codecHint := strings.TrimSpace(r.URL.Query().Get("codec"))
	ffmpegBin := findFfmpegBinary()
	if ffmpegBin == "" {
		writeErr(w, http.StatusNotImplemented, "当前环境未找到 ffmpeg，无法独立抽取内嵌字幕")
		return
	}

	scope := gateway.FromContext(r.Context()).ScopeKey()
	cacheKey := fmt.Sprintf("%s|%s|%d|%d", scope, mediaGUID, subIndex, subOrder)
	if cached, ok := getSubExtractCache(cacheKey); ok {
		w.Header().Set("Content-Type", cached.contentType)
		w.Header().Set("X-Sub-Extract-Format", cached.format)
		w.Header().Set("X-Sub-Extract-Cache", "HIT")
		w.Header().Set("Cache-Control", "private, max-age=1800")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(cached.data)
		return
	}

	// 决定输入源：① 本机真实硬盘文件（秒抽全集，严格排除网盘/STRM/FUSE 远程挂载） → ② 仅当非 localOnly 时才回落 HTTP
	localOnly := r.URL.Query().Get("localOnly") == "1"
	var inputSrc, ua string
	var hdrs []string
	localPath, isCloud := b.resolveLocalMediaPath(creds, mediaGUID)
	if localPath != "" {
		inputSrc = localPath
		startSec = 0 // 仅确认本机真实硬盘文件时才从头秒抽全集并写入缓存
	} else if localOnly || isCloud {
		writeErr(w, http.StatusNotFound, "网盘/远程挂载媒体不走独立抽轨，改由飞牛 HLS 字幕通道加载")
		return
	} else if dl, ok := lookupDirectLink(scope, mediaGUID); ok && dl.URL != "" && !dl.IsM3u8 {
		writeErr(w, http.StatusNotFound, "云盘直链不走独立抽轨，改由飞牛 HLS 字幕通道加载")
		return
	} else {
		upstreamBase := strings.TrimRight(b.effectiveUpstream(), "/")
		path := "/v/api/v1/media/range/" + url.PathEscape(mediaGUID)
		inputSrc = upstreamBase + path
		ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox"
		if creds.Token != "" {
			hdrs = append(hdrs, "Authorization: "+creds.Token)
		}
		cookie := strings.TrimRight(creds.Cookie, "; ")
		if cookie != "" {
			hdrs = append(hdrs, "Cookie: "+cookie+"; mode=relay")
		} else {
			hdrs = append(hdrs, "Cookie: mode=relay")
		}
		if authx := genAuthx("/v/api/v1/media/range/"+mediaGUID, ""); authx != "" {
			hdrs = append(hdrs, "Authx: "+authx)
		}
		if creds.Host != "" {
			hdrs = append(hdrs, "Host: "+creds.Host)
		}
	}

	ctx, cancel := context.WithTimeout(r.Context(), subExtractTimeout)
	defer cancel()
	select {
	case subExtractSem <- struct{}{}:
		defer func() { <-subExtractSem }()
	case <-ctx.Done():
		writeErr(w, http.StatusServiceUnavailable, "字幕抽取繁忙，请稍后重试")
		return
	}
	flusher, _ := w.(http.Flusher)
	startAt := time.Now()
	cachedData, ct, outFmt, wroteHeaders, err := b.streamFfmpegSubExtract(
		ctx, w, flusher, ffmpegBin, inputSrc, ua, hdrs, subIndex, subOrder, codecHint, startSec,
	)
	if len(cachedData) > 0 {
		putSubExtractCache(cacheKey, cachedData, ct, outFmt)
	}
	if err != nil && !wroteHeaders {
		log.Printf("[webapp-subextract] media=%s subIndex=%d subOrder=%d start=%.1f 失败 (cost=%s): %v",
			mediaGUID, subIndex, subOrder, startSec, time.Since(startAt).Round(time.Millisecond), err)
		writeErr(w, http.StatusNotFound, "独立抽取内嵌字幕失败: "+err.Error())
		return
	}
	log.Printf("[webapp-subextract] media=%s subIndex=%d subOrder=%d start=%.1f 结束 fmt=%s cached=%d cost=%s",
		mediaGUID, subIndex, subOrder, startSec, outFmt, len(cachedData), time.Since(startAt).Round(time.Millisecond))
}
