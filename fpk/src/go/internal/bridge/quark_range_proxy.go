package bridge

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
)

// 对齐 FlyNarwhal quark_cdn_proxy & OpenList v4.2.6：
// 夸克 CDN（含 88VIP / SVIP）对单次 >10MiB 的大 Range 请求会触发限速，
// Web 端 fpk 代理同样采用 <= 10MiB 分片 + 3 并发滑窗预读。
const (
	fpkQuarkChunkSize          int64 = 10 * 1024 * 1024
	fpkQuarkMaxChunksPerReader       = 3
	fpkQuarkMaxChunkRetries          = 3
	fpkQuarkFlushBlockSize           = 64 * 1024
)

type fpkByteRange struct {
	Start int64
	End   int64
}

func (r fpkByteRange) Len() int64 { return r.End - r.Start + 1 }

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

func looksLikeQuarkHost(rawURL string) bool {
	u, err := url.Parse(strings.TrimSpace(rawURL))
	if err != nil {
		return false
	}
	h := strings.ToLower(u.Hostname())
	return strings.Contains(h, "quark.cn") || strings.Contains(h, "uc.cn") || strings.Contains(h, "ucweb.com")
}

type fpkQuarkMeta struct {
	Size        int64
	ContentType string
	Exp         time.Time
}

var (
	fpkQuarkMetaMu    sync.Mutex
	fpkQuarkMetaCache = map[string]fpkQuarkMeta{}
	fpkQuarkClient    = &http.Client{
		Transport: streamClient.Transport,
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			if len(via) >= 10 {
				return fmt.Errorf("stopped after 10 redirects")
			}
			if c := via[0].Header.Get("Cookie"); c != "" && req.Header.Get("Cookie") == "" {
				req.Header.Set("Cookie", c)
			}
			if ref := via[0].Header.Get("Referer"); ref != "" && req.Header.Get("Referer") == "" {
				req.Header.Set("Referer", ref)
			}
			if ua := via[0].Header.Get("User-Agent"); ua != "" && req.Header.Get("User-Agent") == "" {
				req.Header.Set("User-Agent", ua)
			}
			if ori := via[0].Header.Get("Origin"); ori != "" && req.Header.Get("Origin") == "" {
				req.Header.Set("Origin", ori)
			}
			return nil
		},
	}
)

func parseFpkRangeHeader(h string) (start int64, end int64, ok bool) {
	h = strings.TrimSpace(h)
	if h == "" {
		return 0, -1, true
	}
	if !strings.HasPrefix(strings.ToLower(h), "bytes=") {
		return 0, 0, false
	}
	parts := strings.SplitN(h[6:], "-", 2)
	if len(parts) != 2 {
		return 0, 0, false
	}
	s, err := strconv.ParseInt(strings.TrimSpace(parts[0]), 10, 64)
	if err != nil || s < 0 {
		return 0, 0, false
	}
	if strings.TrimSpace(parts[1]) == "" {
		return s, -1, true
	}
	e, err := strconv.ParseInt(strings.TrimSpace(parts[1]), 10, 64)
	if err != nil || e < s {
		return 0, 0, false
	}
	return s, e, true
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

func probeFpkQuarkMeta(ctx context.Context, targetURL string, headers map[string]string) (fpkQuarkMeta, int, error) {
	fpkQuarkMetaMu.Lock()
	if m, ok := fpkQuarkMetaCache[targetURL]; ok && time.Now().Before(m.Exp) {
		fpkQuarkMetaMu.Unlock()
		return m, http.StatusPartialContent, nil
	}
	fpkQuarkMetaMu.Unlock()

	req, err := http.NewRequestWithContext(ctx, http.MethodGet, targetURL, nil)
	if err != nil {
		return fpkQuarkMeta{}, 0, err
	}
	for k, v := range headers {
		if v != "" {
			req.Header.Set(k, v)
		}
	}
	req.Header.Set("Range", "bytes=0-0")
	resp, err := fpkQuarkClient.Do(req)
	if err != nil {
		return fpkQuarkMeta{}, 0, err
	}
	defer resp.Body.Close()
	_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 64))
	if resp.StatusCode != http.StatusPartialContent {
		return fpkQuarkMeta{}, resp.StatusCode, fmt.Errorf("probe status %d", resp.StatusCode)
	}
	total := parseFpkContentRangeTotal(resp.Header.Get("Content-Range"))
	if total <= 0 {
		return fpkQuarkMeta{}, resp.StatusCode, fmt.Errorf("missing total in Content-Range")
	}
	ct := resp.Header.Get("Content-Type")
	if ct == "" {
		ct = "application/octet-stream"
	}
	m := fpkQuarkMeta{Size: total, ContentType: ct, Exp: time.Now().Add(15 * time.Minute)}
	fpkQuarkMetaMu.Lock()
	fpkQuarkMetaCache[targetURL] = m
	fpkQuarkMetaMu.Unlock()
	return m, resp.StatusCode, nil
}

type fpkChunkRes struct {
	data []byte
	err  error
}

// tryServeQuarkChunkedDirect 尝试用 10MiB 分片 + 3 并发滑窗服务夸克直链。
// 返回 false 表示响应尚未写出，交回原 handleStreamDirect 走重签/回退。
func (b *Bridge) tryServeQuarkChunkedDirect(
	w http.ResponseWriter,
	r *http.Request,
	dl directLinkEntry,
	extHint string,
) bool {
	if r.Method != http.MethodGet || dl.URL == "" || dl.IsM3u8 {
		return false
	}
	hdrs := map[string]string{
		"User-Agent": dl.UserAgent,
		"Cookie":     dl.Cookie,
		"Referer":    dl.Referer,
		"Origin":     dl.Origin,
	}
	if hdrs["User-Agent"] == "" {
		hdrs["User-Agent"] = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 Electron/18.3.5.4-b478491100 Safari/537.36 Channel/pckk_other_ch"
	}
	if hdrs["Referer"] == "" {
		hdrs["Referer"] = "https://pan.quark.cn/"
	}

	meta, _, err := probeFpkQuarkMeta(r.Context(), dl.URL, hdrs)
	if err != nil {
		return false
	}
	rawRange := strings.TrimSpace(r.Header.Get("Range"))
	start, end, ok := parseFpkRangeHeader(rawRange)
	if !ok || start >= meta.Size {
		w.Header().Set("Content-Range", fmt.Sprintf("bytes */%d", meta.Size))
		writeErr(w, http.StatusRequestedRangeNotSatisfiable, "Range not satisfiable")
		return true
	}
	if end < 0 || end >= meta.Size {
		end = meta.Size - 1
	}
	reqRange := fpkByteRange{Start: start, End: end}
	parts := splitFpkQuarkRange(reqRange, fpkQuarkChunkSize)

	ct := meta.ContentType
	if ct == "" || strings.Contains(strings.ToLower(ct), "octet-stream") {
		if m := mimeForVideoExt(extHint); m != "" {
			ct = m
		}
	}
	w.Header().Set("Content-Type", ct)
	w.Header().Set("Accept-Ranges", "bytes")
	w.Header().Set("Content-Length", strconv.FormatInt(reqRange.Len(), 10))
	if rawRange != "" {
		w.Header().Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", start, end, meta.Size))
		w.WriteHeader(http.StatusPartialContent)
	} else {
		w.WriteHeader(http.StatusOK)
	}

	ctx, cancel := context.WithCancel(r.Context())
	defer cancel()

	chans := make([]chan fpkChunkRes, len(parts))
	for i := range chans {
		chans[i] = make(chan fpkChunkRes, 1)
	}
	sem := make(chan struct{}, fpkQuarkMaxChunksPerReader)
	var wg sync.WaitGroup

	go func() {
		for i, part := range parts {
			select {
			case <-ctx.Done():
				return
			case sem <- struct{}{}:
			}
			wg.Add(1)
			go func(idx int, br fpkByteRange) {
				defer wg.Done()
				var lastErr error
				for attempt := 0; attempt <= fpkQuarkMaxChunkRetries; attempt++ {
					if ctx.Err() != nil {
						return
					}
					req, rerr := http.NewRequestWithContext(ctx, http.MethodGet, dl.URL, nil)
					if rerr != nil {
						lastErr = rerr
						break
					}
					for k, v := range hdrs {
						if v != "" {
							req.Header.Set(k, v)
						}
					}
					req.Header.Set("Range", fmt.Sprintf("bytes=%d-%d", br.Start, br.End))
					resp, derr := fpkQuarkClient.Do(req)
					if derr != nil {
						lastErr = derr
						time.Sleep(time.Duration(200+rand.Intn(300)) * time.Millisecond)
						continue
					}
					if resp.StatusCode != http.StatusPartialContent && resp.StatusCode != http.StatusOK {
						_ = resp.Body.Close()
						lastErr = fmt.Errorf("status %d", resp.StatusCode)
						if resp.StatusCode >= 500 || resp.StatusCode == http.StatusTooManyRequests {
							time.Sleep(time.Duration(200+rand.Intn(300)) * time.Millisecond)
							continue
						}
						break
					}
					buf := make([]byte, br.Len())
					n, readErr := io.ReadFull(resp.Body, buf)
					_ = resp.Body.Close()
					if readErr == nil && int64(n) == br.Len() {
						select {
						case chans[idx] <- fpkChunkRes{data: buf}:
						case <-ctx.Done():
						}
						return
					}
					lastErr = fmt.Errorf("short read %d/%d: %v", n, br.Len(), readErr)
					time.Sleep(time.Duration(200+rand.Intn(300)) * time.Millisecond)
				}
				select {
				case chans[idx] <- fpkChunkRes{err: lastErr}:
				case <-ctx.Done():
				}
			}(i, part)
		}
	}()

	flusher, _ := w.(http.Flusher)
	for i := range parts {
		var res fpkChunkRes
		select {
		case <-ctx.Done():
			cancel()
			wg.Wait()
			return true
		case res = <-chans[i]:
		}
		select {
		case <-sem:
		default:
		}
		if res.err != nil {
			cancel()
			wg.Wait()
			return true
		}
		for off := 0; off < len(res.data); off += fpkQuarkFlushBlockSize {
			hi := off + fpkQuarkFlushBlockSize
			if hi > len(res.data) {
				hi = len(res.data)
			}
			if _, werr := w.Write(res.data[off:hi]); werr != nil {
				cancel()
				wg.Wait()
				return true
			}
			if flusher != nil {
				flusher.Flush()
			}
		}
		res.data = nil
	}
	wg.Wait()
	return true
}
