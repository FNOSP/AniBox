package utils

import (
	"bytes"
	"crypto/sha1"
	"crypto/tls"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"proxy/pkg/logger"

	"github.com/gin-gonic/gin"
)

func JsonPrintBytes(v any) []byte {
	if v == nil {
		return []byte("{}")
	}

	b, err := json.Marshal(v)
	if err != nil {
		return []byte("{}")
	}

	return b
}

// JsonPrint 打印JSON
func JsonPrint(v any) string {
	return string(JsonPrintBytes(v))
}

// StringToUUID 将字符串转换为UUID格式
func StringToUUID(s string) string {
	if len(s) == 0 {
		return "00000000-0000-0000-0000-000000000000"
	}

	hash := sha1.Sum([]byte(s))
	hexStr := hex.EncodeToString(hash[:16])

	return hexStr[:8] + "-" + hexStr[8:12] + "-" + hexStr[12:16] + "-" + hexStr[16:20] + "-" + hexStr[20:]
}

// PassthroughHeaders 从HTTP请求中提取需要传递的头信息
func PassthroughHeaders(req *http.Request) map[string]string {
	headers := make(map[string]string)

	// 需要传递的头列表
	passHeaders := []string{
		"User-Agent",
		"Accept",
		"Accept-Language",
		"Accept-Encoding",
		"Cache-Control",
		"Pragma",
		"Range",
		"If-Range",
		"If-Modified-Since",
		"If-None-Match",
	}

	for _, header := range passHeaders {
		if value := req.Header.Get(header); value != "" {
			headers[header] = value
		}
	}

	return headers
}

// [lc-1004] 上游 http.Client 必须**全局复用**。http.Transport 自带连接池，每请求新建会：
//   - 丢掉全部连接复用，播放器的每个 Range/续传/拖动请求都要重做一次 TCP + TLS 握手；
//   - 泄漏每连接一对 readLoop/writeLoop goroutine 与一个本地临时端口，跑久了资源耗尽。
//
// 原先 DynamicProxy 与 cloud.go 的 NewCloudStorageHandler 都在函数内部新建 Transport。
// 按 skipVerify 分成两个池（TLS 配置不同不能混用）。
type upstreamClientKey struct {
	skipVerify           bool
	preserveCloudHeaders bool
}

var (
	upstreamClients   = map[upstreamClientKey]*http.Client{}
	upstreamClientsMu sync.Mutex
)

func upstreamClient(skipVerify bool) *http.Client {
	return upstreamClientWithRedirect(skipVerify, false)
}

func upstreamClientWithRedirect(skipVerify, preserveCloudHeaders bool) *http.Client {
	key := upstreamClientKey{
		skipVerify:           skipVerify,
		preserveCloudHeaders: preserveCloudHeaders,
	}
	upstreamClientsMu.Lock()
	defer upstreamClientsMu.Unlock()
	if c, ok := upstreamClients[key]; ok {
		return c
	}

	c := &http.Client{
		Transport: &http.Transport{
			ResponseHeaderTimeout: 120 * time.Second,
			// 视频流不做自动 gzip（避免 Transport 偷偷解压破坏 Range/Content-Length 语义）
			DisableCompression: true,
			// [lc-1003] 强制上游走 HTTP/1.1，禁用 HTTP/2。原因：Go 的 http.Transport 默认
			// ForceAttemptHttp2=true，对百度/115 等 HTTPS 会协商成 h2；h2 单条 stream 受流控窗口
			// (初始 64KB) 限制，在 Tailscale 隧道等高 RTT 链路上单流 bulk 下载吞吐≈窗口/RTT≈0.5~1MB/s
			// —— 正是 MPV(经 Go proxy 22346)拉网盘直链卡在 <1MB/s、缓冲被码率吃掉而卡顿的根因。
			// Node 兜底代理走 HTTP/1.1 无此流控 → 满速，故 PotPlayer 正常。禁用 h2 后单连接即满带宽。
			ForceAttemptHTTP2: false,
			TLSClientConfig: &tls.Config{
				InsecureSkipVerify: skipVerify,
			},
			// 长视频流会长时间独占连接，放宽空闲池上限，让续传/拖动能复用同一条连接
			MaxIdleConns:        64,
			MaxIdleConnsPerHost: 16,
			IdleConnTimeout:     90 * time.Second,
		},
		// 不设整体 Timeout：长视频流式响应不能被整体超时切断
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			if len(via) >= maxUpstreamRedirects {
				return fmt.Errorf("stopped after %d redirects", maxUpstreamRedirects)
			}
			// Go 跨主机重定向默认剥离 Authorization；网盘/反代场景签名可能在头里，
			// 这里恢复首跳的值（内部代理，泄漏面可控）
			if auth := via[0].Header.Get("Authorization"); auth != "" && req.Header.Get("Authorization") == "" {
				req.Header.Set("Authorization", auth)
			}
			// 云盘直链（尤其是夸克 __puus Cookie / Referer / UA）在 302 跨域名跳转到 CDN 节点时，
			// Go net/http 默认会剥离 Cookie，导致 CDN 返回 403/412。仅云盘直链模式恢复这些头，
			// NAS 本地模式不跨域传 Cookie，避免泄露飞牛 Trim-MC-token。
			if preserveCloudHeaders {
				if cookie := via[0].Header.Get("Cookie"); cookie != "" && req.Header.Get("Cookie") == "" {
					req.Header.Set("Cookie", cookie)
				}
				if ref := via[0].Header.Get("Referer"); ref != "" && req.Header.Get("Referer") == "" {
					req.Header.Set("Referer", ref)
				}
				if ua := via[0].Header.Get("User-Agent"); ua != "" && req.Header.Get("User-Agent") == "" {
					req.Header.Set("User-Agent", ua)
				}
			}
			return nil
		},
	}
	upstreamClients[key] = c
	return c
}

// maxUpstreamRedirects 跟随上游重定向的最大跳数
const maxUpstreamRedirects = 5

// DynamicProxy 透明代理（向后兼容入口，不带 403 自动重签回调）。
func DynamicProxy(c *gin.Context, targetURL string, extraHeaders map[string]string, skipVerify bool) {
	DynamicProxyWithRefresh(c, targetURL, extraHeaders, skipVerify, nil)
}

// UpstreamRefreshFunc 上游云盘直链返回 401/403/410/412 时调用的重签回调：
// 驱逐旧缓存并重新向 NAS 获取最新直链与附加头，返回 ok=true 时用新地址重试一次。
type UpstreamRefreshFunc func() (newTargetURL string, newExtraHeaders map[string]string, ok bool)

// UpstreamFallbackFunc 云盘直链网络失败或重签后仍被拒绝（401/403/410/412/5xx）时的回退回调：
// 用于自动降级到飞牛 NAS 本地转发，避免网盘风控导致完全无法播放。
type UpstreamFallbackFunc func() (fallbackURL string, fallbackHeaders map[string]string, fallbackSkipVerify bool, ok bool)

// DynamicProxyOptions 透明代理扩展选项。
type DynamicProxyOptions struct {
	Refresh              UpstreamRefreshFunc
	Fallback             UpstreamFallbackFunc
	SecondaryFallback    UpstreamFallbackFunc
	PreserveCloudHeaders bool
	TransportTag         string
}

// DynamicProxyWithRefresh 透明代理（支持云盘直链 401/403/410/412 自动重签重试，避免短错误体污染 mpv 流长度）。
func DynamicProxyWithRefresh(c *gin.Context, targetURL string, extraHeaders map[string]string, skipVerify bool, refresh UpstreamRefreshFunc) {
	DynamicProxyWithOptions(c, targetURL, extraHeaders, skipVerify, DynamicProxyOptions{
		Refresh:              refresh,
		PreserveCloudHeaders: refresh != nil,
	})
}

func isAuthOrExpiredStatus(code int) bool {
	return code == http.StatusUnauthorized ||
		code == http.StatusForbidden ||
		code == http.StatusGone ||
		code == http.StatusPreconditionFailed
}

// DynamicProxyWithOptions 透明代理（支持重签刷新、跨域保留云盘头与失败回退 NAS 中转）。
func DynamicProxyWithOptions(c *gin.Context, targetURL string, extraHeaders map[string]string, skipVerify bool, opts DynamicProxyOptions) {
	refresh := opts.Refresh
	fallback := opts.Fallback
	secondaryFallback := opts.SecondaryFallback
	preserveCloudHeaders := opts.PreserveCloudHeaders
	transportTag := strings.TrimSpace(opts.TransportTag)
	if transportTag == "" {
		if preserveCloudHeaders {
			transportTag = "cdn"
		} else {
			transportTag = "nas"
		}
	}
	// 使用recover来捕获可能的panic
	defer func() {
		if err := recover(); err != nil {
		// 检查是否是http.ErrAbortHandler错误
		if err == http.ErrAbortHandler {
			// logger.Debugf("客户端断开连接，忽略错误: %v", err)
			return
		}
		// 其他panic: 切勿重新抛出! 否则单个坏请求会拖垮整个代理进程(exit 1,
		// 表现为 Proxy 反复崩溃重启)。改为记录日志并返回 502, 让客户端自行处理。
		logger.Errorf("DynamicProxy recovered panic: %v", err)
		if c != nil && !c.Writer.Written() {
			c.AbortWithStatusJSON(502, gin.H{"error": "proxy internal error"})
		}
		}
	}()

	// 解析目标URL
	target, err := url.Parse(targetURL)
	if err != nil {
		c.JSON(500, gin.H{"error": "Invalid target URL"})
		return
	}

	// 兼容webdav 取出 userinfo（如果有）
	var (
		uName   string
		uPass   string
		hasUser bool
	)
	if target.User != nil {
		uName = target.User.Username()
		if p, ok := target.User.Password(); ok {
			uPass = p
		}
		hasUser = (uName != "")
	}

	// 清除URL中的用户信息，避免泄露
	targetNoUser := *target
	targetNoUser.User = nil

	// 构建上游请求。复制客户端头 + extraHeaders（网盘 UA 等签名相关头必须保留，
	// 因为云盘签名 URL 与 User-Agent 绑定，跟随重定向时也不能丢）。
	buildUpstream := func(rawURL string, body io.Reader) (*http.Request, error) {
		req, err := http.NewRequest(c.Request.Method, rawURL, body)
		if err != nil {
			return nil, err
		}
		for key, values := range c.Request.Header {
			for _, value := range values {
				req.Header.Add(key, value)
			}
		}
		for key, value := range extraHeaders {
			req.Header.Set(key, value)
		}
		// 如果客户端没带 Authorization，但 URL 有 userinfo，就补上 BasicAuth
		if req.Header.Get("Authorization") == "" && hasUser {
			req.SetBasicAuth(uName, uPass)
		}
		req.Host = target.Host
		return req, nil
	}

	// 首个请求：若有请求体先缓冲（播放场景为 GET/HEAD 通常无 body；缓冲是为了
	// 跟随重定向时能重放 body）
	var bodyBytes []byte
	var bodyReader io.Reader
	if c.Request.Body != nil && c.Request.Method != http.MethodGet && c.Request.Method != http.MethodHead {
		b, err := io.ReadAll(io.LimitReader(c.Request.Body, 8<<20))
		if err == nil && len(b) > 0 {
			bodyBytes = b
			bodyReader = bytes.NewReader(bodyBytes)
		}
	}

	// [lc-1000] 旁路小范围请求（弹幕脚本 curl --range 0-16777215 算文件 hash）优先走
	// 文件头缓存：视频流转发时已把前 16MB 存进内存，这里直接返回，**零网络开销**。
	// 否则它会与视频流抢带宽 —— 网盘经隧道时带宽≈码率，抢一点就让 MPV 缓冲净流失
	// 触发 --cache-pause 暂停（表现为"卡加载一直转圈"）。
	rangeStart, rangeEnd, hasEnd, rangeOK := parseRangeHeader(c.Request.Header.Get("Range"))
	if rangeOK && hasEnd && (c.Request.Method == http.MethodGet || c.Request.Method == http.MethodHead) {
		if tryServeHeadFromCache(c, targetNoUser.String(), rangeStart, rangeEnd) {
			return
		}
	}

	// [lc-1004] 起播探测直供 + 续拉(splice)。
	// 实测 PotPlayer 起播会串行发 ~7 个不带 Range 的 GET、MPV 则一律发 `bytes=0-`，
	// 每发都要 Go 重新与云盘 CDN 建连（上一发被读几百 KB 就掐断，连接无法回池），
	// 每发 ≈270ms，7 发 ≈1.9s 纯等待，时长要等最后一发才出来（实测 t_meta=3.9s）。
	// 缓存里已有内容就先立刻写出去，再从缓存末尾向上游续拉，首字节从 ~270ms 降到 ~0。
	// 门禁取「起点 0 且不限终点」：这两种请求要的都是整份文件，可以用缓存前缀 + 续拉
	// 拼出与 CDN 逐字节等价的应答（带 Range 的回 206+Content-Range，故可 seek 性不变）。
	// 带终点的区间请求（如弹幕 hash 的 0-16777215）由上面的 tryServeHeadFromCache 负责。
	if c.Request.Method == http.MethodGet && rangeOK && rangeStart == 0 && !hasEnd {
		wantPartial := strings.TrimSpace(c.Request.Header.Get("Range")) != ""
		if serveHeadThenSplice(c, targetNoUser.String(), buildUpstream, skipVerify, wantPartial) {
			return
		}
	}

	upstream, err := buildUpstream(targetNoUser.String(), bodyReader)
	if err != nil {
		c.JSON(500, gin.H{"error": "Invalid target URL"})
		return
	}

	// [lc-999] 手动跟随 3xx 重定向（原 httputil.ReverseProxy 会把 302 原样透传给播放器）。
	// 场景：百度网盘对 bytes=0- 返回 302 做 CDN 调度(Location 指向 *.jomodns.com 签名 URL)，
	// MPV 收到 302 后用自己的默认 UA 去跟 → UA 与签名不匹配 → 仍 302 → 重试耗尽报
	// "Unable to load file or stream"。必须在代理侧用**原始 UA + Range** 跟随重定向，
	// 把最终的 200/206 视频流交给播放器。
	// [lc-1004] Client/Transport 改为全局复用（见 upstreamClient），重定向策略一并上移。
	client := upstreamClientWithRedirect(skipVerify, preserveCloudHeaders)

	tryOneFallback := func(fn UpstreamFallbackFunc, label, reason string) (*http.Response, bool) {
		if fn == nil {
			return nil, false
		}
		fbURL, fbHeaders, fbSkipVerify, ok := fn()
		if !ok || fbURL == "" {
			return nil, false
		}
		ft, perr := url.Parse(fbURL)
		if perr != nil {
			logger.Errorf("回退 %s 地址解析失败: %v", label, perr)
			return nil, false
		}
		logger.Warnf("云盘直链异常（%s），自动回退 %s", reason, label)
		target = ft
		targetNoUser = *ft
		targetNoUser.User = nil
		if fbHeaders != nil {
			extraHeaders = fbHeaders
		}
		var fbBody io.Reader
		if len(bodyBytes) > 0 {
			fbBody = bytes.NewReader(bodyBytes)
		}
		fbReq, rerr := buildUpstream(targetNoUser.String(), fbBody)
		if rerr != nil {
			logger.Errorf("构造回退 %s 请求失败: %v", label, rerr)
			return nil, false
		}
		fbClient := upstreamClientWithRedirect(fbSkipVerify, false)
		fbResp, derr := fbClient.Do(fbReq)
		if derr != nil {
			logger.Errorf("回退 %s 请求失败: %v", label, derr)
			return nil, false
		}
		logger.Infof("回退 %s 响应: %s, len=%s, range=%s",
			label, fbResp.Status, fbResp.Header.Get("Content-Length"), fbResp.Header.Get("Content-Range"))
		return fbResp, true
	}

	tryFallback := func(reason string) (*http.Response, bool) {
		if fbResp, ok := tryOneFallback(fallback, "飞牛 NAS 中转", reason); ok {
			if fbResp.StatusCode < http.StatusBadRequest || secondaryFallback == nil {
				return fbResp, true
			}
			badStatus := fbResp.Status
			_ = fbResp.Body.Close()
			if secResp, ok2 := tryOneFallback(secondaryFallback, "飞牛 HLS 转码(play/play)", "NAS 中转返回 "+badStatus); ok2 {
				return secResp, true
			}
			return nil, false
		}
		if secResp, ok2 := tryOneFallback(secondaryFallback, "飞牛 HLS 转码(play/play)", reason); ok2 {
			return secResp, true
		}
		return nil, false
	}

	resp, err := client.Do(upstream)
	if err != nil {
		// client.Do 在超过重定向次数等情况下也会返回错误
		if c.Writer.Written() {
			logger.Debugf("代理错误，但响应已开始写入: %v", err)
			return
		}
		if fbResp, ok := tryFallback(err.Error()); ok {
			resp = fbResp
		} else {
			diag := FormatHeadDiagnostic(transportTag, err.Error(), 0, "", nil)
			logger.Errorf("代理上游请求失败: %s", diag)
			c.Header("X-AniBox-Stream-Diagnostic", diag)
			c.JSON(502, gin.H{"error": "Proxy error", "details": err.Error(), "diagnostic": diag})
			return
		}
	}

	// 上游云盘直链返回 401/403/410/412（如 115 直链过期或夸克 Cookie/签名失效 412）：
	// 切勿直接把短错误体透传给 mpv（FFmpeg 收到 seek 403 后会把流总长度改写成错误体大小，
	// 导致 MKV 瞬间判定 EOF 并直接蹦到电影最后一帧卡死）。先尝试重签新直链重试一次。
	if isAuthOrExpiredStatus(resp.StatusCode) && refresh != nil {
		origStatus := resp.Status
		logger.Warnf("上游返回 %s，尝试驱逐缓存并重签直链重试", origStatus)
		_ = resp.Body.Close()
		refreshedOK := false
		if newURL, newHeaders, ok := refresh(); ok && newURL != "" {
			nt, perr := url.Parse(newURL)
			if perr != nil {
				logger.Errorf("重签直链 URL 解析失败: %v", perr)
			} else {
				target = nt
				targetNoUser = *nt
				targetNoUser.User = nil
				if newHeaders != nil {
					extraHeaders = newHeaders
				}
				var retryBody io.Reader
				if len(bodyBytes) > 0 {
					retryBody = bytes.NewReader(bodyBytes)
				}
				retryReq, rerr := buildUpstream(targetNoUser.String(), retryBody)
				if rerr != nil {
					logger.Errorf("构造重签重试请求失败: %v", rerr)
				} else {
					retryResp, derr := client.Do(retryReq)
					if derr != nil {
						logger.Errorf("重签直链重试请求失败: %v", derr)
					} else {
						resp = retryResp
						refreshedOK = true
						logger.Infof("重签重试后上游响应: %s, len=%s, range=%s",
							resp.Status, resp.Header.Get("Content-Length"), resp.Header.Get("Content-Range"))
					}
				}
			}
		}
		if !refreshedOK {
			if fbResp, ok := tryFallback("上游 " + origStatus + " 且重签失败"); ok {
				resp = fbResp
			} else {
				diag := InspectUpstreamHead(c.Request.Context(), client, targetNoUser.String(), extraHeaders, transportTag, "上游 "+origStatus+" 且重签/回退均失败")
				logger.Errorf("流代理全部通道失败: %s", diag)
				c.Header("X-AniBox-Stream-Diagnostic", diag)
				c.JSON(http.StatusBadGateway, gin.H{"error": "upstream forbidden and refresh failed", "diagnostic": diag})
				return
			}
		}
	}

	// 重签后仍被云盘拒绝（401/403/410/412）或云盘上游 5xx：自动回退到飞牛 NAS 中转 / HLS 转码。
	if (isAuthOrExpiredStatus(resp.StatusCode) || resp.StatusCode >= http.StatusInternalServerError) && (fallback != nil || secondaryFallback != nil) {
		badStatus := resp.Status
		if fbResp, ok := tryFallback("上游返回 " + badStatus); ok {
			_ = resp.Body.Close()
			resp = fbResp
		}
	}
	defer resp.Body.Close()

	// [lc-1004] 每请求打印完整响应头会产出 500-800B 日志，是撑爆 stdout 管道的主因之一。
	// Info 级只留状态码与关键的长度/区间信息，完整头部降到 Debug（默认 INFO 不输出）。
	logger.Infof("响应状态: %s, len=%s, range=%s",
		resp.Status, resp.Header.Get("Content-Length"), resp.Header.Get("Content-Range"))
	logger.Debugf("响应头部: %v", resp.Header)

	// [lc-652] STRM/网盘直链或飞牛 media/range 隐式返回的 HLS：m3u8 分片常为相对路径（如 media-xxx-549.ts?auth_key=...）。
	// 若不重写，播放器会基于「本地 playvideo 代理 URL」拼接分片 → 请求打回本地代理、
	// 却只有网盘签名参数(缺 domain/token/account) → Go 侧 parseQueryParam 400 → 整集跳过。
	// 故把相对分片/URI 重写为基于上游 m3u8 地址(target)的绝对 URL，让播放器直连网盘 CDN，并补齐标准 HLS Content-Type。
	if isM3U8Response(resp) {
		body, err := io.ReadAll(io.LimitReader(resp.Body, 16<<20))
		if err == nil {
			rewritten, nChanged := rewriteM3U8(string(body), target)
			if nChanged > 0 {
				resp.Body = io.NopCloser(bytes.NewReader(rewritten))
				resp.ContentLength = int64(len(rewritten))
				resp.Header.Set("Content-Length", strconv.Itoa(len(rewritten)))
				logger.Infof("[m3u8] 已重写 %d 行相对分片/URI 为绝对 URL(基于 %s)", nChanged, target.Host+target.Path)
			} else {
				// 即使无需重写（分片已是绝对 URL），也要恢复已被 ReadAll 消费的 Body
				resp.Body = io.NopCloser(bytes.NewReader(body))
			}
			ctLower := strings.ToLower(resp.Header.Get("Content-Type"))
			if !strings.Contains(ctLower, "mpegurl") {
				resp.Header.Set("Content-Type", "application/vnd.apple.mpegurl")
			}
		}
	}

	// 把上游响应头拷回客户端（剔除 hop-by-hop 头，ReverseProxy 原本会处理）
	for key, values := range resp.Header {
		if isHopByHopHeader(key) {
			continue
		}
		for _, value := range values {
			c.Writer.Header().Add(key, value)
		}
	}

	// [lc-1000] 本次响应若从文件头附近开始（<=16MB），转发时顺带把前 16MB 灌进文件头缓存，
	// 供后续弹幕 hash 的旁路请求复用（零网络开销）。200 时数据从 0 开始；206 时从 Range 起点。
	var headT *headTee
	if (resp.StatusCode == http.StatusOK || resp.StatusCode == http.StatusPartialContent) && rangeStart < headCacheBytes {
		hb := getHeadBuffer(targetNoUser.String())
		// [lc-1004] 记下直供/splice 需要的元信息。不带 Range 的 200 没有 Content-Range，
		// 文件总大小只能从 Content-Length 取；缺了 total，serveHeadThenSplice 会被永久禁用。
		// 上游真的回了 206 本身就是「认 Range」的最强证据，有些 CDN 回 206 却不带 Accept-Ranges 头。
		// Content-Encoding 非空（CDN 会 gzip m3u8 这类文本响应）时不记 meta：缓存里存的是压缩字节，
		// 而直供时无法回对 Content-Encoding → 播放器解出来必坏，宁可禁用 splice。
		if resp.Header.Get("Content-Encoding") == "" {
			hb.setMeta(resp.Header.Get("Content-Type"),
				resp.StatusCode == http.StatusPartialContent || strings.EqualFold(resp.Header.Get("Accept-Ranges"), "bytes"))
		}
		if cr := resp.Header.Get("Content-Range"); cr != "" {
			hb.setTotal(parseTotalFromContentRange(cr))
		} else if resp.StatusCode == http.StatusOK && rangeStart == 0 {
			if cl, err := strconv.ParseInt(resp.Header.Get("Content-Length"), 10, 64); err == nil && cl > 0 {
				hb.setTotal(cl)
			}
		}
		if !hb.isFull() {
			// [lc-1090] 206 的正文起点一律取上游 Content-Range 里的 start（缺失才退回客户端
			// Range 起点），**不能**要求客户端 Range 带终点。
			// 原实现是 `if 206 && hasEnd { startOff = rangeStart }`，而 MPV seek/续拉发的
			// 恰恰是无终点的 `bytes=8523-`（实测日志: 响应状态 206, range=bytes 8523-680776773/680776774）
			// → hasEnd=false → startOff 被当成 0 → 文件中段的字节被 copy 进缓存头部并推进 filled。
			// 之后任何 `bytes=0-` 请求走 serveHeadThenSplice 就会把这段错位内容当"文件头"直供，
			// 播放器解不出容器（mpv: "Failed to recognize file format."）——「重新播放」在 EOF
			// 后重载必然踩到，普通起播只要 seek 过一次也会踩到。
			startOff := int64(0)
			if resp.StatusCode == http.StatusPartialContent {
				startOff = rangeStart
				if s, ok := parseStartFromContentRange(resp.Header.Get("Content-Range")); ok {
					startOff = s
				}
			}
			headT = &headTee{hb: hb, offset: startOff}
		}
	}

	c.Writer.WriteHeader(resp.StatusCode)

	// HEAD 请求无响应体；其余流式拷贝（边读边 flush，保证 MPV 秒开首帧）
	if c.Request.Method != http.MethodHead {
		copyStreaming(c.Writer, resp.Body, headT)
	}
}

// copyStreaming 流式拷贝响应体，每 100ms 主动 flush 一次，
// 避免大视频流被 Go 的写缓冲攒住导致播放器起播慢。tee 非 nil 时同步写入文件头缓存。
func copyStreaming(dst http.ResponseWriter, src io.Reader, tee *headTee) error {
	buf := make([]byte, 32*1024)
	lastFlush := time.Now()
	for {
		nr, er := src.Read(buf)
		if nr > 0 {
			if _, ew := dst.Write(buf[:nr]); ew != nil {
				return ew
			}
			if tee != nil {
				_, _ = tee.Write(buf[:nr])
			}
			if time.Since(lastFlush) > 100*time.Millisecond {
				if f, ok := dst.(http.Flusher); ok {
					f.Flush()
				}
			lastFlush = time.Now()
		}
		}
		if er != nil {
			if er == io.EOF {
				return nil
			}
			// 客户端断开（播放器停止/拖动）是常态，不算错误
			return er
		}
	}
}

// isHopByHopHeader 判断 RFC 2616 hop-by-hop 头（代理不转发）
func isHopByHopHeader(key string) bool {
	switch strings.ToLower(key) {
	case "connection", "proxy-connection", "keep-alive", "proxy-authenticate",
		"proxy-authorization", "te", "trailer", "transfer-encoding", "upgrade":
		return true
	}
	return false
}

// isM3U8Response 判断上游响应是否为 HLS 播放列表(m3u8)（对齐 Zerk-Play 64 字节 #EXTM3U 嗅探，兼容无后缀 media/range）
func isM3U8Response(resp *http.Response) bool {
	ct := strings.ToLower(resp.Header.Get("Content-Type"))
	if strings.Contains(ct, "mpegurl") || strings.Contains(ct, "mpeg-url") {
		return true
	}
	// 有些网盘或飞牛 media/range 不返回标准 Content-Type，通过 body 前 64 字节嗅探 #EXTM3U 兜底判断
	if ct == "" || strings.Contains(ct, "text/") || strings.Contains(ct, "application/octet-stream") || strings.Contains(ct, "binary") {
		probe, err := io.ReadAll(io.LimitReader(resp.Body, 64))
		if err == nil {
			resp.Body = io.NopCloser(io.MultiReader(bytes.NewReader(probe), resp.Body))
			return SniffHlsPrefix(probe)
		}
	}
	return false
}

// rewriteM3U8 将 m3u8 播放列表中的相对分片/URI 重写为基于 base 的绝对 URL。
// 支持三种形态：
//  1. 纯相对路径行（如 media-xxx-549.ts?auth_key=...）
//  2. #EXT-X-KEY / #EXT-X-MAP 等标签中的 URI="..."（可能是相对路径）
//  3. 绝对 URL 行（http(s)://...）—— 保持不变
// 返回重写后的内容与发生变化的行数。
func rewriteM3U8(content string, base *url.URL) ([]byte, int) {
	if base == nil {
		return []byte(content), 0
	}
	lines := strings.Split(content, "\n")
	changed := 0
	for i, line := range lines {
		trimmed := strings.TrimSpace(line)
		if trimmed == "" {
			continue
		}
		// 注释行：检查是否含 URI="..."（EXT-X-KEY / EXT-X-MAP 等）
		if strings.HasPrefix(trimmed, "#") {
			if strings.Contains(trimmed, `URI="`) {
				newLine := rewriteURIInTag(trimmed, base)
				if newLine != line {
					lines[i] = newLine
					changed++
				}
			}
			continue
		}
		// 普通分片行：绝对 URL 跳过；相对路径则基于 base 解析
		if isAbsoluteURL(trimmed) {
			continue
		}
		abs := resolveRelative(trimmed, base)
		if abs != "" && abs != trimmed {
			lines[i] = abs
			changed++
		}
	}
	return []byte(strings.Join(lines, "\n")), changed
}

// rewriteURIInTag 重写标签行内 URI="..." 的相对路径（仅当相对时）
func rewriteURIInTag(line string, base *url.URL) string {
	return regexReplaceURIAttr(line, func(uri string) string {
		if isAbsoluteURL(uri) {
			return uri
		}
		abs := resolveRelative(uri, base)
		if abs != "" {
			return abs
		}
		return uri
	})
}

// regexReplaceURIAttr 替换行内 URI="..." 的值（保留引号）
func regexReplaceURIAttr(line string, fn func(string) string) string {
	var sb strings.Builder
	rest := line
	for {
		idx := strings.Index(rest, `URI="`)
		if idx < 0 {
			sb.WriteString(rest)
			break
		}
		sb.WriteString(rest[:idx+5]) // 含 URI="
		rest = rest[idx+5:]
		end := strings.IndexByte(rest, '"')
		if end < 0 {
			sb.WriteString(rest)
			break
		}
		uri := rest[:end]
		sb.WriteString(fn(uri))
		sb.WriteString(`"`)
		rest = rest[end+1:]
	}
	return sb.String()
}

// isAbsoluteURL 判断是否为绝对 URL
func isAbsoluteURL(s string) bool {
	lower := strings.ToLower(strings.TrimSpace(s))
	return strings.HasPrefix(lower, "http://") || strings.HasPrefix(lower, "https://")
}

// resolveRelative 将相对 URL 基于 base 解析为绝对 URL；解析失败返回空串
func resolveRelative(ref string, base *url.URL) string {
	u, err := url.Parse(strings.TrimSpace(ref))
	if err != nil {
		return ""
	}
	return base.ResolveReference(u).String()
}
