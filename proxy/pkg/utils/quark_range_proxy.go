package utils

import (
	"context"
	"fmt"
	"io"
	"math/rand"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"proxy/pkg/logger"

	"github.com/gin-gonic/gin"
)

// 1:1 对齐 FlyNarwhal CdnRangeSession & OpenList v4.2.6：
// 1. 夸克 CDN（即便 88VIP / SVIP）对单次 >10MiB 的大 Range 会触发限速，拆分为 <=10MiB 分块；
// 2. 真正的边下边吐（streamingChunk）：上游每读到一批字节立刻 Broadcast 唤醒下游写出并 flush，
//    绝不等整块 10MiB 下完才吐首字节，彻底消除起播卡顿、MKV 索引探测慢与分片边界断流；
// 3. chunk 0 拿到 206 响应头后才开放 3 并发滑窗预读，避免 mpv 仅探 64KB 头就白开 3 条连接；
// 4. 强制 Accept-Encoding: identity，按黑名单排除干扰头，完整保留飞牛下发的有效头；
// 5. 支持单分片断点续传重试（从 start + accepted 续传），客户端断开 ctx 立即取消全部上游连接。
const (
	quarkChunkSize          int64 = 10 * 1024 * 1024 // 10 MiB
	quarkMaxChunksPerReader       = 3                // 单连接最多 3 并发滑窗（<=30 MiB 内存）
	quarkMaxChunkRetries          = 3
	quarkFlushBlockSize           = 64 * 1024
	quarkReadBufSize              = 32 * 1024
)

var quarkExcludedHeaders = map[string]struct{}{
	"host":                {},
	"content-length":      {},
	"connection":          {},
	"keep-alive":          {},
	"proxy-authenticate":  {},
	"proxy-authorization": {},
	"te":                  {},
	"trailer":             {},
	"transfer-encoding":   {},
	"upgrade":             {},
	"range":               {},
	"if-range":            {},
	"if-match":            {},
	"if-none-match":       {},
	"if-modified-since":   {},
	"if-unmodified-since": {},
	"accept-encoding":     {},
	"authorization":       {},
	"authx":               {},
	"signx":               {},
	"x-wp-header":         {},
}

type byteRange struct {
	Start int64
	End   int64
}

func (r byteRange) Len() int64 {
	return r.End - r.Start + 1
}

// splitCdnRange 对齐 OpenList v4.2.6 / FlyNarwhal cdn_range_policy.dart 的分片重平衡算法：
// 绝不超过 chunkSize，且在首两块重平衡余数，避免末尾出现极小残片。
func splitCdnRange(r byteRange, chunkSize int64) []byteRange {
	if chunkSize <= 0 {
		chunkSize = quarkChunkSize
	}
	total := r.Len()
	if total <= chunkSize {
		return []byteRange{r}
	}
	rem := total % chunkSize
	half := chunkSize / 2
	out := make([]byteRange, 0, int(total/chunkSize)+2)
	start := r.Start
	idx := 0
	for start <= r.End {
		remaining := r.End - start + 1
		size := chunkSize
		if rem > 0 {
			if idx == 0 {
				if rem < half {
					size = half
				} else {
					size = rem
				}
			} else if idx == 1 && rem < half {
				size = chunkSize - half + rem
			}
		}
		if size > remaining {
			size = remaining
		}
		end := start + size - 1
		out = append(out, byteRange{Start: start, End: end})
		start = end + 1
		idx++
	}
	return out
}

// normalizeQuarkHeaders 对齐 FlyNarwhal cdn_request_headers.dart（黑名单排除法）：
// 剔除 hop-by-hop / Range / Accept-Encoding / Authx / Authorization / x-trim-* 干扰头，
// 完整保留飞牛 /v/api/v1/stream 下发给夸克 CDN 的全部有效头。
func normalizeQuarkHeaders(src map[string]string) map[string]string {
	out := make(map[string]string, len(src))
	for k, v := range src {
		name := strings.TrimSpace(k)
		lk := strings.ToLower(name)
		v = strings.TrimSpace(v)
		if lk == "" || v == "" {
			continue
		}
		if _, excluded := quarkExcludedHeaders[lk]; excluded {
			continue
		}
		if strings.HasPrefix(lk, "x-trim-") || strings.HasPrefix(lk, "x-fn-") || strings.HasPrefix(lk, "x-nas-") {
			continue
		}
		out[name] = v
	}
	return out
}

type quarkMeta struct {
	Size        int64
	ContentType string
	Exp         time.Time
}

var (
	quarkMetaMu    sync.Mutex
	quarkMetaCache = map[string]quarkMeta{}
)

func getCachedQuarkMeta(rawURL string) (quarkMeta, bool) {
	quarkMetaMu.Lock()
	defer quarkMetaMu.Unlock()
	m, ok := quarkMetaCache[rawURL]
	if !ok || time.Now().After(m.Exp) {
		delete(quarkMetaCache, rawURL)
		return quarkMeta{}, false
	}
	return m, true
}

func putCachedQuarkMeta(rawURL string, size int64, ct string) {
	quarkMetaMu.Lock()
	defer quarkMetaMu.Unlock()
	now := time.Now()
	if len(quarkMetaCache) > 128 {
		for k, v := range quarkMetaCache {
			if now.After(v.Exp) {
				delete(quarkMetaCache, k)
			}
		}
	}
	quarkMetaCache[rawURL] = quarkMeta{
		Size:        size,
		ContentType: ct,
		Exp:         now.Add(15 * time.Minute),
	}
}

func probeQuarkMeta(ctx context.Context, client *http.Client, targetURL string, headers map[string]string) (quarkMeta, int, error) {
	if m, ok := getCachedQuarkMeta(targetURL); ok {
		return m, http.StatusPartialContent, nil
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, targetURL, nil)
	if err != nil {
		return quarkMeta{}, 0, err
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	req.Header.Set("Range", "bytes=0-15")
	req.Header.Set("Accept-Encoding", "identity")
	resp, err := client.Do(req)
	if err != nil {
		return quarkMeta{}, 0, err
	}
	defer resp.Body.Close()
	head, _ := io.ReadAll(io.LimitReader(resp.Body, 64))

	if resp.StatusCode != http.StatusPartialContent {
		return quarkMeta{}, resp.StatusCode, fmt.Errorf("probe status %d", resp.StatusCode)
	}
	if len(head) >= 4 && !LooksLikeMediaHead(head) {
		return quarkMeta{}, resp.StatusCode, fmt.Errorf("probe non-media container head: %s",
			FormatHeadDiagnostic("cdn+proxy", "container head mismatch", resp.StatusCode, resp.Header.Get("Content-Type"), head))
	}
	total := parseTotalFromContentRange(resp.Header.Get("Content-Range"))
	if total <= 0 {
		return quarkMeta{}, resp.StatusCode, fmt.Errorf("missing total in Content-Range: %s", resp.Header.Get("Content-Range"))
	}
	ct := resp.Header.Get("Content-Type")
	if ct == "" {
		ct = "application/octet-stream"
	}
	putCachedQuarkMeta(targetURL, total, ct)
	return quarkMeta{Size: total, ContentType: ct}, resp.StatusCode, nil
}

type streamingChunk struct {
	id        int
	br        byteRange
	buf       []byte
	accepted  int
	delivered int
	complete  bool
	err       error
	code      int
}

func newStreamingChunk(id int, br byteRange) *streamingChunk {
	return &streamingChunk{
		id:  id,
		br:  br,
		buf: make([]byte, br.Len()),
	}
}

// ServeQuarkChunkedProxy 夸克网盘专用 10MiB 分片 + 3 并发边下边吐滑窗代理（兼容入口）。
func ServeQuarkChunkedProxy(c *gin.Context, targetURL string, extraHeaders map[string]string, skipVerify bool, opts DynamicProxyOptions) {
	ServeCloudChunkedProxy(c, "quark", targetURL, extraHeaders, skipVerify, opts)
}

// ServeCloudChunkedProxy 通用云盘（夸克 / 百度网盘等单连接限速 CDN）10MiB 分片 + 3 并发边下边吐滑窗代理。
//   - 对前 16MB 旁路小范围请求优先直供 headCache（零额外网盘流量）；
//   - 从文件头附近读取时顺路回填 headCache；
//   - 首块拿到 206 响应头后才开放 3 并发滑窗（起播探测只开 1 条连接）；
//   - 若探测发现上游返回 200（如 M3U8）或认证/风控失败，自动交由 DynamicProxyWithOptions 兜底（含重签与 NAS/HLS 三级回退）。
func ServeCloudChunkedProxy(c *gin.Context, provider string, targetURL string, extraHeaders map[string]string, skipVerify bool, opts DynamicProxyOptions) {
	if c.Request.Method != http.MethodGet {
		DynamicProxyWithOptions(c, targetURL, extraHeaders, skipVerify, opts)
		return
	}
	if strings.TrimSpace(provider) == "" {
		provider = "cloud"
	}
	logTag := "[" + provider + "-chunk]"

	// 旁路文件头缓存优先直供（例如外部工具/弹幕 hash 请求前 16MB，零网络开销）
	rawRange := strings.TrimSpace(c.Request.Header.Get("Range"))
	if rStart, rEnd, hasEnd, rangeOK := parseRangeHeader(rawRange); rangeOK && hasEnd {
		if tryServeHeadFromCache(c, targetURL, rStart, rEnd) {
			return
		}
	}

	curURL := targetURL
	cleanHdrs := normalizeQuarkHeaders(extraHeaders)
	client := upstreamClientWithRedirect(skipVerify, true)

	// 1) 轻探文件总大小（bytes=0-0，带内存缓存）；若 401/403/410/412 先重签一次
	meta, code, err := probeQuarkMeta(c.Request.Context(), client, curURL, cleanHdrs)
	if err != nil && isAuthOrExpiredStatus(code) && opts.Refresh != nil {
		logger.Warnf("%s 探活返回 %d，尝试重签直链", logTag, code)
		if newURL, newHdrs, ok := opts.Refresh(); ok && newURL != "" {
			curURL = newURL
			cleanHdrs = normalizeQuarkHeaders(newHdrs)
			meta, code, err = probeQuarkMeta(c.Request.Context(), client, curURL, cleanHdrs)
		}
	}
	if err != nil {
		logger.Warnf("%s 探活降级到透明代理: code=%d err=%v", logTag, code, err)
		DynamicProxyWithOptions(c, curURL, extraHeaders, skipVerify, opts)
		return
	}

	// 2) 解析客户端 Range
	rr, rerr := parseRange(rawRange)
	if rerr != nil {
		c.Header("Content-Range", fmt.Sprintf("bytes */%d", meta.Size))
		c.JSON(http.StatusRequestedRangeNotSatisfiable, gin.H{"error": "Range not satisfiable"})
		return
	}
	start := rr.Start
	if start < 0 {
		start = 0
	}
	if start >= meta.Size {
		c.Header("Content-Range", fmt.Sprintf("bytes */%d", meta.Size))
		c.JSON(http.StatusRequestedRangeNotSatisfiable, gin.H{"error": "Range not satisfiable"})
		return
	}
	end := rr.End
	if end < 0 || end >= meta.Size {
		end = meta.Size - 1
	}
	reqRange := byteRange{Start: start, End: end}
	parts := splitCdnRange(reqRange, quarkChunkSize)

	// 若从文件头附近读流，顺路灌入 headCache（仅前 16MB，供后续零开销直供）
	var headT *headTee
	if start < headCacheBytes {
		hb := getHeadBuffer(curURL)
		hb.setMeta(meta.ContentType, true)
		hb.setTotal(meta.Size)
		if !hb.isFull() {
			headT = &headTee{hb: hb, offset: start}
		}
	}

	// 旁路极小 Range（<=10MiB 且只有 1 块）：直接单块流式转发
	if len(parts) == 1 {
		serveSingleQuarkPart(c, client, curURL, cleanHdrs, reqRange, meta, rawRange != "", headT)
		return
	}

	logger.Infof("%s 启动边下边吐分片滑窗: total=%d req=%d-%d parts=%d conc=%d target=%s",
		logTag, meta.Size, start, end, len(parts), quarkMaxChunksPerReader, briefURLOf(curURL))

	// 3) 立刻写响应头并 flush，不阻塞 FFmpeg/mpv 打开连接
	c.Header("Content-Type", meta.ContentType)
	c.Header("Accept-Ranges", "bytes")
	c.Header("Cache-Control", "no-store")
	c.Header("Content-Length", strconv.FormatInt(reqRange.Len(), 10))
	if rawRange != "" {
		c.Header("Content-Range", fmt.Sprintf("bytes %d-%d/%d", start, end, meta.Size))
		c.Status(http.StatusPartialContent)
	} else {
		c.Status(http.StatusOK)
	}
	flusher, _ := c.Writer.(http.Flusher)
	if flusher != nil {
		flusher.Flush()
	}

	// 4) 3 并发边下边吐滑窗（对齐 FlyNarwhal CdnRangeSession）
	ctx, cancel := context.WithCancel(c.Request.Context())
	defer cancel()

	var (
		mu              sync.Mutex
		cond            = sync.NewCond(&mu)
		chunks          = make(map[int]*streamingChunk, 4)
		nextDispatchIdx = 0
		readingIdx      = 0
		prefetchAllowed = false
		wg              sync.WaitGroup
		urlMu           sync.RWMutex
		activeURL       = curURL
		activeHdrs      = cleanHdrs
	)

	// 客户端断开时立刻唤醒可能阻塞在 cond.Wait 的消费循环
	go func() {
		<-ctx.Done()
		mu.Lock()
		cond.Broadcast()
		mu.Unlock()
	}()

	var pumpLocked func()
	pumpLocked = func() {
		if ctx.Err() != nil {
			return
		}
		limit := 1
		if prefetchAllowed {
			limit = quarkMaxChunksPerReader
			if len(parts) < limit {
				limit = len(parts)
			}
		}
		for ctx.Err() == nil && nextDispatchIdx < len(parts) && len(chunks) < limit {
			idx := nextDispatchIdx
			nextDispatchIdx++
			ch := newStreamingChunk(idx, parts[idx])
			chunks[idx] = ch
			wg.Add(1)
			go func(chunk *streamingChunk) {
				defer wg.Done()
				downloadQuarkChunkStreaming(
					ctx,
					client,
					&urlMu,
					&activeURL,
					&activeHdrs,
					chunk,
					&mu,
					cond,
					opts.Refresh,
					func() {
						if chunk.id == 0 {
							mu.Lock()
							if !prefetchAllowed {
								prefetchAllowed = true
								pumpLocked()
							}
							mu.Unlock()
						}
					},
				)
			}(ch)
		}
	}

	mu.Lock()
	pumpLocked()
	mu.Unlock()

	for readingIdx < len(parts) {
		var (
			sliceBuf  []byte
			chunkErr  error
			chunkCode int
			finished  bool
		)
		mu.Lock()
		for {
			if ctx.Err() != nil {
				mu.Unlock()
				cancel()
				wg.Wait()
				return
			}
			ch := chunks[readingIdx]
			if ch == nil {
				cond.Wait()
				continue
			}
			if ch.err != nil {
				chunkErr = ch.err
				chunkCode = ch.code
				break
			}
			avail := ch.accepted - ch.delivered
			if avail > 0 {
				n := avail
				if n > quarkFlushBlockSize {
					n = quarkFlushBlockSize
				}
				sliceBuf = ch.buf[ch.delivered : ch.delivered+n]
				ch.delivered += n
				break
			}
			if ch.complete && ch.delivered >= len(ch.buf) {
				ch.buf = nil
				delete(chunks, readingIdx)
				readingIdx++
				pumpLocked()
				finished = true
				break
			}
			cond.Wait()
		}
		mu.Unlock()

		if chunkErr != nil {
			logger.Warnf("%s 分片 %d/%d 失败 (code=%d): %v", logTag, readingIdx+1, len(parts), chunkCode, chunkErr)
			cancel()
			wg.Wait()
			return
		}
		if finished {
			continue
		}
		if _, werr := c.Writer.Write(sliceBuf); werr != nil {
			cancel()
			wg.Wait()
			return
		}
		if headT != nil {
			_, _ = headT.Write(sliceBuf)
		}
		if flusher != nil {
			flusher.Flush()
		}
	}
	wg.Wait()
}

func serveSingleQuarkPart(c *gin.Context, client *http.Client, targetURL string, headers map[string]string, br byteRange, meta quarkMeta, wantPartial bool, headT *headTee) {
	req, err := http.NewRequestWithContext(c.Request.Context(), http.MethodGet, targetURL, nil)
	if err != nil {
		c.JSON(http.StatusInternalServerError, gin.H{"error": "invalid target url"})
		return
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	req.Header.Set("Range", fmt.Sprintf("bytes=%d-%d", br.Start, br.End))
	req.Header.Set("Accept-Encoding", "identity")
	resp, err := client.Do(req)
	if err != nil {
		c.JSON(http.StatusBadGateway, gin.H{"error": "upstream unavailable"})
		return
	}
	defer resp.Body.Close()

	c.Header("Content-Type", meta.ContentType)
	c.Header("Accept-Ranges", "bytes")
	c.Header("Cache-Control", "no-store")
	c.Header("Content-Length", strconv.FormatInt(br.Len(), 10))
	if wantPartial {
		c.Header("Content-Range", fmt.Sprintf("bytes %d-%d/%d", br.Start, br.End, meta.Size))
		c.Status(http.StatusPartialContent)
	} else {
		c.Status(http.StatusOK)
	}
	_ = copyStreaming(c.Writer, io.LimitReader(resp.Body, br.Len()), headT)
}

func downloadQuarkChunkStreaming(
	ctx context.Context,
	client *http.Client,
	urlMu *sync.RWMutex,
	activeURL *string,
	activeHdrs *map[string]string,
	chunk *streamingChunk,
	mu *sync.Mutex,
	cond *sync.Cond,
	refresh UpstreamRefreshFunc,
	onFirstHeaders func(),
) {
	var lastErr error
	var lastCode int
	refreshedOnce := false
	expectedLen := int(chunk.br.Len())
	tmp := make([]byte, quarkReadBufSize)

	for attempt := 0; attempt <= quarkMaxChunkRetries; attempt++ {
		if ctx.Err() != nil {
			return
		}
		mu.Lock()
		resumeOff := chunk.accepted
		mu.Unlock()
		if resumeOff >= expectedLen {
			mu.Lock()
			chunk.complete = true
			cond.Broadcast()
			mu.Unlock()
			return
		}

		urlMu.RLock()
		u := *activeURL
		hdrs := *activeHdrs
		urlMu.RUnlock()

		req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
		if err != nil {
			mu.Lock()
			chunk.err = err
			cond.Broadcast()
			mu.Unlock()
			return
		}
		for k, v := range hdrs {
			req.Header.Set(k, v)
		}
		req.Header.Set("Range", fmt.Sprintf("bytes=%d-%d", chunk.br.Start+int64(resumeOff), chunk.br.End))
		req.Header.Set("Accept-Encoding", "identity")

		resp, err := client.Do(req)
		if err != nil {
			lastErr = err
			sleepWithJitter(ctx, attempt)
			continue
		}
		lastCode = resp.StatusCode
		if isAuthOrExpiredStatus(resp.StatusCode) && refresh != nil && !refreshedOnce {
			_ = resp.Body.Close()
			refreshedOnce = true
			if newU, newH, ok := refresh(); ok && newU != "" {
				urlMu.Lock()
				*activeURL = newU
				*activeHdrs = normalizeQuarkHeaders(newH)
				urlMu.Unlock()
				continue
			}
			mu.Lock()
			chunk.err = fmt.Errorf("upstream %d and refresh failed", lastCode)
			chunk.code = lastCode
			cond.Broadcast()
			mu.Unlock()
			return
		}
		if resp.StatusCode != http.StatusPartialContent && resp.StatusCode != http.StatusOK {
			_ = resp.Body.Close()
			lastErr = fmt.Errorf("unexpected status %d", resp.StatusCode)
			if resp.StatusCode >= 500 || resp.StatusCode == http.StatusTooManyRequests {
				sleepWithJitter(ctx, attempt)
				continue
			}
			mu.Lock()
			chunk.err = lastErr
			chunk.code = lastCode
			cond.Broadcast()
			mu.Unlock()
			return
		}

		if onFirstHeaders != nil {
			onFirstHeaders()
		}

		for {
			if ctx.Err() != nil {
				_ = resp.Body.Close()
				return
			}
			mu.Lock()
			curAcc := chunk.accepted
			buf := chunk.buf
			mu.Unlock()
			if buf == nil || curAcc >= expectedLen {
				break
			}
			want := expectedLen - curAcc
			if want > len(tmp) {
				want = len(tmp)
			}
			n, rerr := resp.Body.Read(tmp[:want])
			if n > 0 {
				copy(buf[curAcc:curAcc+n], tmp[:n])
				mu.Lock()
				chunk.accepted = curAcc + n
				cond.Broadcast()
				mu.Unlock()
			}
			if rerr != nil {
				if rerr != io.EOF {
					lastErr = rerr
				}
				break
			}
		}
		_ = resp.Body.Close()

		mu.Lock()
		done := chunk.accepted >= expectedLen
		if done {
			chunk.complete = true
			cond.Broadcast()
		}
		mu.Unlock()
		if done {
			return
		}
		if lastErr == nil {
			lastErr = fmt.Errorf("short chunk read %d/%d", chunk.accepted, expectedLen)
		}
		sleepWithJitter(ctx, attempt)
	}

	mu.Lock()
	chunk.err = lastErr
	chunk.code = lastCode
	cond.Broadcast()
	mu.Unlock()
}

func sleepWithJitter(ctx context.Context, attempt int) {
	ms := 200 + rand.Intn(300) + attempt*200
	t := time.NewTimer(time.Duration(ms) * time.Millisecond)
	defer t.Stop()
	select {
	case <-ctx.Done():
	case <-t.C:
	}
}

func briefURLOf(raw string) string {
	u, err := url.Parse(raw)
	if err != nil || u.Host == "" {
		return raw
	}
	return u.Host + u.Path
}
