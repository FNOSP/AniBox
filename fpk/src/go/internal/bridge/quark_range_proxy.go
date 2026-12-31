package bridge

import (
	"context"
	"crypto/tls"
	"fmt"
	"io"
	"math/rand"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"fntvplus/internal/platform/cache"
)

// Web 端（fpk）夸克网盘专用 10MiB 分片 + 3 并发边下边吐滑窗代理
// 1:1 对齐 FlyNarwhal CdnRangeSession / OpenList v4.2.6：
// 边下边吐（零等待整块 10MiB）、chunk 0 拿到 206 头后才开 3 并发、Accept-Encoding: identity、单分片断点续传。
const (
	fpkQuarkChunkSize          int64 = 10 * 1024 * 1024 // 10 MiB
	fpkQuarkMaxChunksPerReader       = 3
	fpkQuarkMaxChunkRetries          = 3
	fpkQuarkFlushBlockSize           = 64 * 1024
	fpkQuarkReadBufSize              = 32 * 1024
)

type fpkByteRange struct {
	Start int64
	End   int64
}

func (r fpkByteRange) Len() int64 {
	return r.End - r.Start + 1
}

func splitFpkQuarkRange(r fpkByteRange, chunkSize int64) []fpkByteRange {
	if chunkSize <= 0 {
		chunkSize = fpkQuarkChunkSize
	}
	total := r.Len()
	if total <= chunkSize {
		return []fpkByteRange{r}
	}
	rem := total % chunkSize
	half := chunkSize / 2
	out := make([]fpkByteRange, 0, int(total/chunkSize)+2)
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
		out = append(out, fpkByteRange{Start: start, End: end})
		start = end + 1
		idx++
	}
	return out
}

func parseFpkRangeHeader(raw string, totalSize int64) (fpkByteRange, bool, bool) {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return fpkByteRange{Start: 0, End: totalSize - 1}, false, true
	}
	if !strings.HasPrefix(strings.ToLower(raw), "bytes=") {
		return fpkByteRange{}, false, false
	}
	spec := strings.TrimSpace(raw[6:])
	dash := strings.IndexByte(spec, '-')
	if dash < 0 {
		return fpkByteRange{}, false, false
	}
	startStr := strings.TrimSpace(spec[:dash])
	endStr := strings.TrimSpace(spec[dash+1:])
	start, err := strconv.ParseInt(startStr, 10, 64)
	if err != nil || start < 0 || start >= totalSize {
		return fpkByteRange{}, false, false
	}
	end := totalSize - 1
	if endStr != "" {
		e, eerr := strconv.ParseInt(endStr, 10, 64)
		if eerr != nil || e < start {
			return fpkByteRange{}, false, false
		}
		if e < end {
			end = e
		}
	}
	return fpkByteRange{Start: start, End: end}, true, true
}

func parseFpkContentRangeTotal(cr string) int64 {
	idx := strings.LastIndexByte(cr, '/')
	if idx < 0 || idx+1 >= len(cr) {
		return 0
	}
	n, err := strconv.ParseInt(strings.TrimSpace(cr[idx+1:]), 10, 64)
	if err != nil || n <= 0 {
		return 0
	}
	return n
}

type fpkQuarkMeta struct {
	Size        int64
	ContentType string
	Exp         time.Time
}

var fpkQuarkMetaCache = cache.New[string, fpkQuarkMeta](512, 15*time.Minute)

func probeFpkQuarkMeta(ctx context.Context, client *http.Client, targetURL string, headers map[string]string) (fpkQuarkMeta, int, error) {
	if m, ok := fpkQuarkMetaCache.Get(targetURL); ok && time.Now().Before(m.Exp) {
		return m, http.StatusPartialContent, nil
	}

	req, err := http.NewRequestWithContext(ctx, http.MethodGet, targetURL, nil)
	if err != nil {
		return fpkQuarkMeta{}, 0, err
	}
	for k, v := range headers {
		if v != "" {
			req.Header.Set(k, v)
		}
	}
	req.Header.Set("Range", "bytes=0-15")
	req.Header.Set("Accept-Encoding", "identity")
	resp, err := client.Do(req)
	if err != nil {
		return fpkQuarkMeta{}, 0, err
	}
	defer resp.Body.Close()
	head, _ := io.ReadAll(io.LimitReader(resp.Body, 64))

	if resp.StatusCode != http.StatusPartialContent {
		return fpkQuarkMeta{}, resp.StatusCode, fmt.Errorf("probe status %d", resp.StatusCode)
	}
	if len(head) >= 4 && !looksLikeFpkMediaHead(head) {
		return fpkQuarkMeta{}, resp.StatusCode, fmt.Errorf("non-media container head: %s",
			formatFpkHeadDiagnostic("cdn+proxy", "container head mismatch", resp.StatusCode, resp.Header.Get("Content-Type"), head))
	}
	total := parseFpkContentRangeTotal(resp.Header.Get("Content-Range"))
	if total <= 0 {
		return fpkQuarkMeta{}, resp.StatusCode, fmt.Errorf("missing total")
	}
	ct := resp.Header.Get("Content-Type")
	if ct == "" {
		ct = "application/octet-stream"
	}
	m := fpkQuarkMeta{Size: total, ContentType: ct, Exp: time.Now().Add(15 * time.Minute)}
	fpkQuarkMetaCache.Set(targetURL, m)
	return m, resp.StatusCode, nil
}

type fpkStreamingChunk struct {
	id        int
	br        fpkByteRange
	buf       []byte
	accepted  int
	delivered int
	complete  bool
	err       error
}

var fpkQuarkTransport = &http.Transport{
	MaxIdleConns:        64,
	MaxIdleConnsPerHost: 16,
	IdleConnTimeout:     60 * time.Second,
	DisableCompression:  true,
	TLSClientConfig:     &tls.Config{InsecureSkipVerify: true},
}

func looksLikeQuarkHost(rawURL string) bool {
	u, err := url.Parse(strings.TrimSpace(rawURL))
	if err != nil {
		return false
	}
	h := strings.ToLower(u.Hostname())
	return strings.Contains(h, "quark.cn") || strings.Contains(h, "uc.cn") || strings.Contains(h, "ucweb.com")
}

// tryServeQuarkChunkedDirect 对非 M3U8 夸克直链执行 10MiB × 3 并发边下边吐滑窗代理。
// 返回 true 表示已处理响应；返回 false 表示交由原有 handleStreamDirect 链路兜底。
func (b *Bridge) tryServeQuarkChunkedDirect(
	w http.ResponseWriter,
	r *http.Request,
	dl directLinkEntry,
	ext string,
) bool {
	return tryServeFpkQuarkChunked(w, r, dl.URL, dl.Cookie, dl.UserAgent, dl.Referer, dl.Origin, ext)
}

// tryServeFpkQuarkChunked 对非 M3U8 夸克直链执行 10MiB × 3 并发边下边吐滑窗代理。
// 返回 true 表示已处理响应；返回 false 表示交由原有 handleStreamDirect 链路兜底。
func tryServeFpkQuarkChunked(
	w http.ResponseWriter,
	r *http.Request,
	targetURL string,
	cookie string,
	ua string,
	referer string,
	origin string,
	ext string,
) bool {
	if r.Method != http.MethodGet {
		return false
	}
	cleanHdrs := map[string]string{}
	if strings.TrimSpace(cookie) != "" {
		cleanHdrs["Cookie"] = strings.TrimSpace(cookie)
	}
	if strings.TrimSpace(ua) != "" && !strings.EqualFold(strings.TrimSpace(ua), "trim_player") {
		cleanHdrs["User-Agent"] = strings.TrimSpace(ua)
	} else {
		cleanHdrs["User-Agent"] = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36"
	}
	if strings.TrimSpace(referer) != "" {
		cleanHdrs["Referer"] = strings.TrimSpace(referer)
	} else {
		cleanHdrs["Referer"] = "https://pan.quark.cn/"
	}
	if strings.TrimSpace(origin) != "" {
		cleanHdrs["Origin"] = strings.TrimSpace(origin)
	}

	client := &http.Client{
		Transport: fpkQuarkTransport,
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			if len(via) >= 6 {
				return http.ErrUseLastResponse
			}
			for k, v := range cleanHdrs {
				if req.Header.Get(k) == "" {
					req.Header.Set(k, v)
				}
			}
			return nil
		},
	}

	meta, _, err := probeFpkQuarkMeta(r.Context(), client, targetURL, cleanHdrs)
	if err != nil {
		return false
	}

	reqRange, isPartial, ok := parseFpkRangeHeader(r.Header.Get("Range"), meta.Size)
	if !ok {
		w.Header().Set("Content-Range", fmt.Sprintf("bytes */%d", meta.Size))
		w.WriteHeader(http.StatusRequestedRangeNotSatisfiable)
		return true
	}

	parts := splitFpkQuarkRange(reqRange, fpkQuarkChunkSize)
	outCT := meta.ContentType
	if outCT == "" || strings.Contains(strings.ToLower(outCT), "octet-stream") {
		if guessed := mimeForVideoExt(ext); guessed != "" {
			outCT = guessed
		}
	}
	w.Header().Set("Content-Type", outCT)
	w.Header().Set("Accept-Ranges", "bytes")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Length", strconv.FormatInt(reqRange.Len(), 10))
	if isPartial {
		w.Header().Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", reqRange.Start, reqRange.End, meta.Size))
		w.WriteHeader(http.StatusPartialContent)
	} else {
		w.WriteHeader(http.StatusOK)
	}
	flusher, _ := w.(http.Flusher)
	if flusher != nil {
		flusher.Flush()
	}

	ctx, cancel := context.WithCancel(r.Context())
	defer cancel()

	var (
		mu              sync.Mutex
		cond            = sync.NewCond(&mu)
		chunks          = make(map[int]*fpkStreamingChunk, 4)
		nextDispatchIdx = 0
		readingIdx      = 0
		prefetchAllowed = false
		wg              sync.WaitGroup
	)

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
		if prefetchAllowed && len(parts) > 1 {
			limit = fpkQuarkMaxChunksPerReader
			if len(parts) < limit {
				limit = len(parts)
			}
		}
		for ctx.Err() == nil && nextDispatchIdx < len(parts) && len(chunks) < limit {
			idx := nextDispatchIdx
			nextDispatchIdx++
			ch := &fpkStreamingChunk{
				id:  idx,
				br:  parts[idx],
				buf: make([]byte, parts[idx].Len()),
			}
			chunks[idx] = ch
			wg.Add(1)
			go func(chunk *fpkStreamingChunk) {
				defer wg.Done()
				downloadFpkQuarkChunkStreaming(ctx, client, targetURL, cleanHdrs, chunk, &mu, cond, func() {
					if chunk.id == 0 && len(parts) > 1 {
						mu.Lock()
						if !prefetchAllowed {
							prefetchAllowed = true
							pumpLocked()
						}
						mu.Unlock()
					}
				})
			}(ch)
		}
	}

	mu.Lock()
	pumpLocked()
	mu.Unlock()

	for readingIdx < len(parts) {
		var (
			sliceBuf []byte
			chunkErr error
			finished bool
		)
		mu.Lock()
		for {
			if ctx.Err() != nil {
				mu.Unlock()
				cancel()
				wg.Wait()
				return true
			}
			ch := chunks[readingIdx]
			if ch == nil {
				cond.Wait()
				continue
			}
			if ch.err != nil {
				chunkErr = ch.err
				break
			}
			avail := ch.accepted - ch.delivered
			if avail > 0 {
				n := avail
				if n > fpkQuarkFlushBlockSize {
					n = fpkQuarkFlushBlockSize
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
			cancel()
			wg.Wait()
			return true
		}
		if finished {
			continue
		}
		if _, werr := w.Write(sliceBuf); werr != nil {
			cancel()
			wg.Wait()
			return true
		}
		if flusher != nil {
			flusher.Flush()
		}
	}
	wg.Wait()
	return true
}

func downloadFpkQuarkChunkStreaming(
	ctx context.Context,
	client *http.Client,
	targetURL string,
	headers map[string]string,
	chunk *fpkStreamingChunk,
	mu *sync.Mutex,
	cond *sync.Cond,
	onFirstHeaders func(),
) {
	expectedLen := int(chunk.br.Len())
	tmp := make([]byte, fpkQuarkReadBufSize)
	var lastErr error

	for attempt := 0; attempt <= fpkQuarkMaxChunkRetries; attempt++ {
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

		req, err := http.NewRequestWithContext(ctx, http.MethodGet, targetURL, nil)
		if err != nil {
			mu.Lock()
			chunk.err = err
			cond.Broadcast()
			mu.Unlock()
			return
		}
		for k, v := range headers {
			req.Header.Set(k, v)
		}
		req.Header.Set("Range", fmt.Sprintf("bytes=%d-%d", chunk.br.Start+int64(resumeOff), chunk.br.End))
		req.Header.Set("Accept-Encoding", "identity")

		resp, err := client.Do(req)
		if err != nil {
			lastErr = err
		} else {
			if resp.StatusCode == http.StatusPartialContent || resp.StatusCode == http.StatusOK {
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
					lastErr = fmt.Errorf("short read %d/%d", chunk.accepted, expectedLen)
				}
			} else {
				lastErr = fmt.Errorf("http %d", resp.StatusCode)
				_ = resp.Body.Close()
			}
		}

		t := time.NewTimer(time.Duration(200+rand.Intn(300)+attempt*200) * time.Millisecond)
		select {
		case <-ctx.Done():
			t.Stop()
			return
		case <-t.C:
		}
	}

	mu.Lock()
	chunk.err = lastErr
	cond.Broadcast()
	mu.Unlock()
}
