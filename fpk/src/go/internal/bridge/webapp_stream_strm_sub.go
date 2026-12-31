package bridge

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"fntvplus/internal/gateway"
	"fntvplus/internal/platform/httpclient"
)

/* ───────────────────────── STRM / 云盘直链缓存与无转码直连 ───────────────────────── */

type directLinkVariant struct {
	URL        string
	Resolution string
	IsM3u8     bool
}

type directLinkEntry struct {
	URL           string
	UserAgent     string
	Cookie        string
	Referer       string
	Origin        string
	IsM3u8        bool
	CloudType     int
	ChosenIndex   int
	RawHeaderJSON string
	RawHeaders    map[string]string
	Variants      []directLinkVariant
	ExpiresAt     time.Time
}

var (
	directLinkMu    sync.Mutex
	directLinkStore = map[string]directLinkEntry{}
)

func directLinkCacheKey(scope, mediaGUID string) string {
	return scope + "|" + mediaGUID
}

func firstNonEmptyStrSlice(v any) string {
	switch arr := v.(type) {
	case []any:
		for _, it := range arr {
			if s, ok := it.(string); ok && strings.TrimSpace(s) != "" {
				return strings.TrimSpace(s)
			}
		}
	case []string:
		for _, s := range arr {
			if strings.TrimSpace(s) != "" {
				return strings.TrimSpace(s)
			}
		}
	case string:
		return strings.TrimSpace(arr)
	}
	return ""
}

func joinCookieSlice(v any) string {
	switch arr := v.(type) {
	case []any:
		parts := make([]string, 0, len(arr))
		for _, it := range arr {
			if s, ok := it.(string); ok && strings.TrimSpace(s) != "" {
				parts = append(parts, strings.TrimSpace(s))
			}
		}
		return strings.Join(parts, "; ")
	case []string:
		return strings.Join(arr, "; ")
	case string:
		return strings.TrimSpace(arr)
	}
	return ""
}

// cacheDirectLinkFromStream 从 POST /v/api/v1/stream 响应中提取并缓存 STRM / 网盘直链。
// 严格按用户作用域 scope 隔离，不把网盘 Cookie 暴露给前端。
func cacheDirectLinkFromStream(scope, mediaGUID string, st map[string]any) {
	if mediaGUID == "" || st == nil {
		return
	}
	cloudType := 0
	cloudIsVIP := true
	if cs, ok := st["cloud_storage_info"].(map[string]any); ok {
		if disabled, _ := cs["disabled"].(bool); disabled {
			return
		}
		cloudType = int(numAt(cs, "cloud_storage_type"))
		if v, exists := cs["is_vip"]; exists {
			if b, ok := v.(bool); ok {
				cloudIsVIP = b
			}
		}
	}
	dlList, _ := st["direct_link_qualities"].([]any)
	type indexedDL struct {
		idx int
		m   map[string]any
	}
	validDL := make([]indexedDL, 0, len(dlList))
	for i, it := range dlList {
		if m, ok := it.(map[string]any); ok && strings.TrimSpace(strAt(m, "url")) != "" {
			validDL = append(validDL, indexedDL{idx: i, m: m})
		}
	}
	var chosen map[string]any
	chosenIdx := 0
	if len(validDL) > 0 {
		chosen = validDL[0].m
		chosenIdx = validDL[0].idx
		// 夸克非 VIP：跳过被限速至 ~50KB/s 的原画下载直链（dl-pc-*），优先选用在线播放流（video-play-*），同步记录真实索引
		if cloudType == fnCloudTypeQuark && !cloudIsVIP && len(validDL) > 1 {
			for _, item := range validDL {
				m := item.m
				res := strings.TrimSpace(strAt(m, "resolution"))
				rawU := strings.ToLower(strings.TrimSpace(strAt(m, "url")))
				isThrottledOrig := res == "原画" || strings.EqualFold(res, "original") ||
					strings.Contains(rawU, "://dl-pc-") || strings.Contains(rawU, "://dl-")
				if !isThrottledOrig {
					chosen = m
					chosenIdx = item.idx
					break
				}
			}
		}
	}
	// 部分 STRM 源不填 direct_link_qualities，直链在 qualities[0].url 中，兜底提取外链
	if chosen == nil {
		if qList, ok := st["qualities"].([]any); ok {
			for _, it := range qList {
				if m, ok := it.(map[string]any); ok {
					raw := strings.TrimSpace(strAt(m, "url"))
					if strings.HasPrefix(raw, "http://") || strings.HasPrefix(raw, "https://") {
						chosen = m
						chosenIdx = 0
						break
					}
				}
			}
		}
	}
	if chosen == nil {
		return
	}
	rawURL := strings.TrimPrefix(strings.TrimSpace(strAt(chosen, "url")), "\uFEFF")
	if strings.Contains(rawURL, " ") {
		rawURL = strings.ReplaceAll(rawURL, " ", "%20")
	}
	u, err := url.Parse(rawURL)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		return
	}
	isM3u8, _ := chosen["is_m3u8"].(bool)
	if !isM3u8 && strings.Contains(strings.ToLower(u.Path), ".m3u8") {
		isM3u8 = true
	}
	var ua, cookie, referer, origin, rawHeaderJSON string
	rawHeaders := map[string]string{}
	if hdr, ok := st["header"].(map[string]any); ok {
		rawHeaderJSON = serializeWpHeaderJSON(hdr)
		ua = firstNonEmptyStrSlice(hdr["User-Agent"])
		cookie = joinCookieSlice(hdr["Cookie"])
		referer = firstNonEmptyStrSlice(hdr["Referer"])
		origin = firstNonEmptyStrSlice(hdr["Origin"])
		for k, v := range hdr {
			name := strings.TrimSpace(k)
			lk := strings.ToLower(name)
			if name == "" || lk == "authorization" || lk == "authx" || lk == "signx" || lk == "host" ||
				strings.HasPrefix(lk, "x-trim-") || strings.HasPrefix(lk, "x-fn-") || strings.HasPrefix(lk, "x-nas-") {
				continue
			}
			val := ""
			if lk == "cookie" {
				val = joinCookieSlice(v)
			} else {
				val = firstNonEmptyStrSlice(v)
			}
			if val != "" {
				rawHeaders[name] = val
			}
		}
	}
	isQuark := cloudType == fnCloudTypeQuark ||
		strings.Contains(strings.ToLower(u.Hostname()), "quark.cn") ||
		strings.Contains(strings.ToLower(u.Hostname()), "uc.cn")
	if isQuark {
		if ua == "" || strings.EqualFold(ua, "trim_player") {
			ua = fnWebBrowserUA
		}
		if referer == "" {
			referer = "https://pan.quark.cn/"
		}
	} else if ua == "" || strings.EqualFold(ua, "trim_player") {
		ua = fnWebBrowserUA
	}
	variants := make([]directLinkVariant, 0, len(validDL))
	for _, item := range validDL {
		m := item.m
		uStr := strings.TrimSpace(strAt(m, "url"))
		if uStr == "" {
			continue
		}
		m3u8, _ := m["is_m3u8"].(bool)
		if !m3u8 && strings.Contains(strings.ToLower(uStr), ".m3u8") {
			m3u8 = true
		}
		variants = append(variants, directLinkVariant{
			URL:        uStr,
			Resolution: strings.TrimSpace(strAt(m, "resolution")),
			IsM3u8:     m3u8,
		})
	}
	now := time.Now()
	directLinkMu.Lock()
	defer directLinkMu.Unlock()
	for k, e := range directLinkStore {
		if now.After(e.ExpiresAt) {
			delete(directLinkStore, k)
		}
	}
	// 容量封顶，防止长期运行内存无界膨胀
	if len(directLinkStore) >= 512 {
		var oldestKey string
		var oldestExp time.Time
		for k, e := range directLinkStore {
			if oldestKey == "" || e.ExpiresAt.Before(oldestExp) {
				oldestKey, oldestExp = k, e.ExpiresAt
			}
		}
		if oldestKey != "" {
			delete(directLinkStore, oldestKey)
		}
	}
	directLinkStore[directLinkCacheKey(scope, mediaGUID)] = directLinkEntry{
		URL:           rawURL,
		UserAgent:     ua,
		Cookie:        cookie,
		Referer:       referer,
		Origin:        origin,
		IsM3u8:        isM3u8,
		CloudType:     cloudType,
		ChosenIndex:   chosenIdx,
		RawHeaderJSON: rawHeaderJSON,
		RawHeaders:    rawHeaders,
		Variants:      variants,
		ExpiresAt:     now.Add(15 * time.Minute),
	}
}

func invalidateDirectLink(scope, mediaGUID string) {
	if mediaGUID == "" {
		return
	}
	directLinkMu.Lock()
	delete(directLinkStore, directLinkCacheKey(scope, mediaGUID))
	directLinkMu.Unlock()
}

func lookupDirectLink(scope, mediaGUID string) (directLinkEntry, bool) {
	if mediaGUID == "" {
		return directLinkEntry{}, false
	}
	directLinkMu.Lock()
	defer directLinkMu.Unlock()
	e, ok := directLinkStore[directLinkCacheKey(scope, mediaGUID)]
	if !ok || time.Now().After(e.ExpiresAt) {
		delete(directLinkStore, directLinkCacheKey(scope, mediaGUID))
		return directLinkEntry{}, false
	}
	return e, true
}

func (b *Bridge) resolveDirectLinkForMedia(r *http.Request, creds streamCreds, scope, mediaGUID string) (directLinkEntry, bool) {
	if e, ok := lookupDirectLink(scope, mediaGUID); ok {
		return e, true
	}
	if mediaGUID == "" || creds.Token == "" {
		return directLinkEntry{}, false
	}
	ua := strings.TrimSpace(r.Header.Get("User-Agent"))
	if ua == "" {
		ua = "trim_player"
	}
	streamRaw, err := b.fnCallSigned(creds, http.MethodPost, "/v/api/v1/stream",
		mustJSON(map[string]any{
			"header":     map[string]any{"User-Agent": []string{ua}},
			"level":      1,
			"media_guid": mediaGUID,
			"ip":         stringToUUID("webapp"),
		}))
	if err != nil || !fnRespOK(streamRaw) {
		return directLinkEntry{}, false
	}
	st := fnRespData(streamRaw)
	cacheDirectLinkFromStream(scope, mediaGUID, st)
	return lookupDirectLink(scope, mediaGUID)
}

/* ───────────────────────── 外部直链 HLS 代理（STRM m3u8 零转码） ───────────────────────── */

type extHlsSession struct {
	targetURL       string
	origHost        string
	origAllowPriv   bool
	ua              string
	cookie          string
	referer         string
	origin          string
	wpHeaderJSON    string
	nasMode         bool
	nasToken        string
	nasCookie       string
	nasHost         string
	scope           string
	at              time.Time
}

var extHlsClient = &http.Client{
	Timeout:   30 * time.Second,
	Transport: streamClient.Transport,
	CheckRedirect: func(req *http.Request, via []*http.Request) error {
		if len(via) >= 10 {
			return fmt.Errorf("stopped after 10 redirects")
		}
		if req.URL == nil || (req.URL.Scheme != "http" && req.URL.Scheme != "https") {
			return fmt.Errorf("blocked redirect to unsupported scheme")
		}
		origHost := ""
		if len(via) > 0 && via[0].URL != nil {
			origHost = via[0].URL.Hostname()
		}
		// 禁止从公网直链 302 跳转至内网地址（SSRF 防护）
		if !httpclient.IsPrivateHost(origHost) && httpclient.IsPrivateHost(req.URL.Hostname()) {
			return fmt.Errorf("blocked redirect to private host: %s", req.URL.Hostname())
		}
		// 仅在同根域内保留网盘高权限 Cookie，跨域重定向强制剥离，防止 Cookie 泄露给第三方
		if httpclient.SameSiteDomain(origHost, req.URL.Hostname()) {
			if c := via[0].Header.Get("Cookie"); c != "" && req.Header.Get("Cookie") == "" {
				req.Header.Set("Cookie", c)
			}
		} else {
			req.Header.Del("Cookie")
			req.Header.Del("Authorization")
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

var (
	extHlsMu       sync.Mutex
	extHlsSessions = map[string]extHlsSession{}
)

func randomStreamSID(prefix string) string {
	var b [12]byte
	if _, err := rand.Read(b[:]); err == nil {
		return prefix + hex.EncodeToString(b[:])
	}
	return fmt.Sprintf("%s%d", prefix, time.Now().UnixNano())
}

func putExtHlsSession(s extHlsSession) string {
	extHlsMu.Lock()
	defer extHlsMu.Unlock()
	now := time.Now()
	for k, v := range extHlsSessions {
		if now.Sub(v.at) > 20*time.Minute {
			delete(extHlsSessions, k)
		}
	}
	if len(extHlsSessions) >= 512 {
		var oldestKey string
		var oldestAt time.Time
		for k, v := range extHlsSessions {
			if oldestKey == "" || v.at.Before(oldestAt) {
				oldestKey, oldestAt = k, v.at
			}
		}
		if oldestKey != "" {
			delete(extHlsSessions, oldestKey)
		}
	}
	if u, err := url.Parse(s.targetURL); err == nil {
		s.origHost = u.Hostname()
		s.origAllowPriv = httpclient.IsPrivateHost(s.origHost)
	}
	s.at = now
	sid := randomStreamSID("e")
	extHlsSessions[sid] = s
	return sid
}

func getExtHlsSession(sid, scope string) (extHlsSession, bool) {
	extHlsMu.Lock()
	defer extHlsMu.Unlock()
	s, ok := extHlsSessions[sid]
	if !ok {
		return extHlsSession{}, false
	}
	if s.scope != "" && s.scope != scope {
		return extHlsSession{}, false
	}
	s.at = time.Now()
	extHlsSessions[sid] = s
	return s, true
}

func rewriteExtHlsToProxy(content string, base *url.URL, sid string) string {
	if base == nil {
		return content
	}
	toProxy := func(raw string) string {
		u, err := url.Parse(strings.TrimSpace(raw))
		if err != nil || u.String() == "" {
			return raw
		}
		abs := base.ResolveReference(u)
		if abs.Scheme != "http" && abs.Scheme != "https" {
			return raw
		}
		return "/app/anibox/api/bridge/webapp/stream/ext-hls?sid=" + url.QueryEscape(sid) + "&u=" + url.QueryEscape(abs.String())
	}
	lines := strings.Split(content, "\n")
	for i, line := range lines {
		t := strings.TrimSpace(line)
		if t == "" {
			continue
		}
		if strings.HasPrefix(t, "#") {
			if strings.Contains(t, `URI="`) {
				lines[i] = reHlsURI.ReplaceAllStringFunc(t, func(m string) string {
					inner := strings.TrimSuffix(m[len(`URI="`):], `"`)
					return `URI="` + toProxy(inner) + `"`
				})
			}
			continue
		}
		lines[i] = toProxy(t)
	}
	return strings.Join(lines, "\n")
}

// handleStreamDirectHls 零转码播放 STRM/网盘 m3u8 直链、115 wp/m3u8 与飞牛 media/range 隐式 HLS。
func (b *Bridge) handleStreamDirectHls(w http.ResponseWriter, r *http.Request, guid string) {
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
	scope := gateway.FromContext(r.Context()).ScopeKey()
	entry, ok := b.resolveDirectLinkForMedia(r, creds, scope, mediaGUID)
	upstreamBase := strings.TrimRight(b.effectiveUpstream(), "/")
	forceNasProxy := r.URL.Query().Get("nasProxy") == "1"

	if forceNasProxy {
		qIdx := -1
		if ok && entry.CloudType != 0 {
			qIdx = entry.ChosenIndex
			if qIdx < 0 {
				qIdx = 0
			}
		}
		if idxStr := strings.TrimSpace(r.URL.Query().Get("directLinkQualityIndex")); idxStr != "" {
			if idx := atoiSafe(idxStr); idx >= 0 {
				qIdx = idx
			}
		}
		target := buildFnMediaRangeURL(upstreamBase, mediaGUID, qIdx)
		sess := extHlsSession{
			targetURL:    target,
			ua:           fnWebBrowserUA,
			wpHeaderJSON: entry.RawHeaderJSON,
			nasMode:      true,
			nasToken:     creds.Token,
			nasCookie:    creds.Cookie,
			nasHost:      creds.Host,
			scope:        scope,
		}
		sid := putExtHlsSession(sess)
		b.proxyExtHlsTargetWithSession(w, r, target, sess, sid)
		return
	}

	if ok && len(entry.Variants) > 0 {
		if idxStr := strings.TrimSpace(r.URL.Query().Get("directLinkQualityIndex")); idxStr != "" {
			if idx := atoiSafe(idxStr); idx >= 0 && idx < len(entry.Variants) {
				v := entry.Variants[idx]
				if v.URL != "" {
					entry.URL = v.URL
					entry.IsM3u8 = v.IsM3u8
				}
			}
		}
	}
	if !ok || entry.URL == "" {
		writeErr(w, http.StatusNotFound, "未找到可用的 STRM/网盘直链")
		return
	}

	// 115 m3u8：对齐 Zerk-Play，经飞牛 /v/api/v1/wp/m3u8?originalUrl=<encoded> 代理重写分片
	if entry.CloudType == fnCloudType115 && entry.IsM3u8 {
		wpURL := buildFnWpM3U8URL(upstreamBase, entry.URL)
		sess := extHlsSession{
			targetURL:    wpURL,
			ua:           entry.UserAgent,
			cookie:       entry.Cookie,
			referer:      entry.Referer,
			origin:       entry.Origin,
			wpHeaderJSON: entry.RawHeaderJSON,
			nasMode:      true,
			nasToken:     creds.Token,
			nasCookie:    creds.Cookie,
			nasHost:      creds.Host,
			scope:        scope,
		}
		sid := putExtHlsSession(sess)
		b.proxyExtHlsTargetWithSession(w, r, wpURL, sess, sid)
		return
	}

	sess := extHlsSession{
		targetURL: entry.URL,
		ua:        entry.UserAgent,
		cookie:    entry.Cookie,
		referer:   entry.Referer,
		origin:    entry.Origin,
		scope:     scope,
	}
	sid := putExtHlsSession(sess)
	b.proxyExtHlsTargetWithSession(w, r, entry.URL, sess, sid)
}

func (b *Bridge) handleStreamExtHls(w http.ResponseWriter, r *http.Request) {
	scope := gateway.FromContext(r.Context()).ScopeKey()
	sid := strings.TrimSpace(r.URL.Query().Get("sid"))
	rawU := strings.TrimSpace(r.URL.Query().Get("u"))
	sess, ok := getExtHlsSession(sid, scope)
	if !ok {
		writeErr(w, http.StatusGone, "direct-hls session expired")
		return
	}
	target := rawU
	if target == "" {
		target = sess.targetURL
	}
	parsed, err := url.Parse(target)
	if err != nil || (parsed.Scheme != "http" && parsed.Scheme != "https") || parsed.Host == "" {
		writeErr(w, http.StatusBadRequest, "非法外部 HLS 目标地址")
		return
	}
	targetHost := parsed.Hostname()
	// SSRF 防护：若会话原始直链为公网（网盘/云源），禁止经 u= 探测任何内网地址；
	// 若原始 STRM/NAS 本身就是局域网内网源，仅允许拉取与原始直链同主机的切片。
	if httpclient.IsPrivateHost(targetHost) {
		if !sess.origAllowPriv || !strings.EqualFold(targetHost, sess.origHost) {
			writeErr(w, http.StatusForbidden, "禁止跨主机访问内网 HLS 地址")
			return
		}
	}
	b.proxyExtHlsTargetWithSession(w, r, target, sess, sid)
}

func (b *Bridge) proxyExtHlsTargetWithSession(w http.ResponseWriter, r *http.Request, targetURL string, sess extHlsSession, sid string) {
	req, err := http.NewRequestWithContext(r.Context(), http.MethodGet, targetURL, nil)
	if err != nil {
		writeErr(w, http.StatusBadRequest, err.Error())
		return
	}
	targetHost := ""
	if parsed, perr := url.Parse(targetURL); perr == nil {
		targetHost = parsed.Hostname()
	}
	sameAsOrig := targetHost != "" && strings.EqualFold(targetHost, sess.origHost)

	if sess.nasMode && sameAsOrig {
		if sess.nasToken != "" {
			req.Header.Set("Authorization", sess.nasToken)
		}
		ua := sess.ua
		if ua == "" {
			ua = fnWebBrowserUA
		}
		req.Header.Set("User-Agent", ua)
		cookie := strings.TrimRight(sess.nasCookie, "; ")
		if cookie != "" {
			req.Header.Set("Cookie", cookie+"; mode=relay")
		} else {
			req.Header.Set("Cookie", "mode=relay")
		}
		if u, perr := url.Parse(targetURL); perr == nil {
			if authx := genAuthx(u.Path, ""); authx != "" {
				req.Header.Set("Authx", authx)
			}
		}
		if sess.wpHeaderJSON != "" {
			req.Header.Set("X-Wp-Header", sess.wpHeaderJSON)
		}
		if sess.nasHost != "" {
			req.Host = sess.nasHost
		}
	} else {
		if sess.ua != "" {
			req.Header.Set("User-Agent", sess.ua)
		} else {
			req.Header.Set("User-Agent", fnWebBrowserUA)
		}
		if sess.cookie != "" && httpclient.SameSiteDomain(sess.origHost, targetHost) {
			req.Header.Set("Cookie", sess.cookie)
		}
		if sess.referer != "" {
			req.Header.Set("Referer", sess.referer)
		}
		if sess.origin != "" {
			req.Header.Set("Origin", sess.origin)
		}
	}
	if rg := r.Header.Get("Range"); rg != "" {
		req.Header.Set("Range", rg)
	}
	resp, err := extHlsClient.Do(req)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "直链 HLS 拉取失败: "+err.Error())
		return
	}
	defer resp.Body.Close()

	ct := strings.ToLower(resp.Header.Get("Content-Type"))
	lowPath := strings.ToLower(resp.Request.URL.Path)
	isM3u8 := strings.HasSuffix(lowPath, ".m3u8") ||
		strings.Contains(ct, "mpegurl") ||
		strings.Contains(ct, "x-mpegurl")

	if !isM3u8 && resp.StatusCode >= 200 && resp.StatusCode < 300 {
		// 64 字节轻嗅探：兼容飞牛 media/range 与 wp/m3u8 无 .m3u8 后缀直接返回 #EXTM3U 的场景
		probe, _ := io.ReadAll(io.LimitReader(resp.Body, 64))
		if sniffFpkHlsPrefix(probe) {
			rest, rerr := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
			if rerr != nil {
				writeErr(w, http.StatusBadGateway, "读取播放列表失败: "+rerr.Error())
				return
			}
			full := append(probe, rest...)
			rewritten := rewriteExtHlsToProxy(string(full), resp.Request.URL, sid)
			w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
			w.Header().Set("Cache-Control", "no-store")
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte(rewritten))
			return
		}
		copyHeader(w.Header(), resp.Header)
		w.WriteHeader(resp.StatusCode)
		if len(probe) > 0 {
			_, _ = w.Write(probe)
		}
		_, _ = io.Copy(w, resp.Body)
		return
	}

	if isM3u8 && resp.StatusCode >= 200 && resp.StatusCode < 300 {
		body, err := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
		if err != nil {
			writeErr(w, http.StatusBadGateway, "读取直链播放列表失败: "+err.Error())
			return
		}
		rewritten := rewriteExtHlsToProxy(string(body), resp.Request.URL, sid)
		w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
		w.Header().Set("Cache-Control", "no-store")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(rewritten))
		return
	}
	copyHeader(w.Header(), resp.Header)
	if strings.HasSuffix(lowPath, ".vtt") && (ct == "" || strings.Contains(ct, "octet-stream")) {
		w.Header().Set("Content-Type", "text/vtt; charset=utf-8")
	}
	w.WriteHeader(resp.StatusCode)
	_, _ = io.Copy(w, resp.Body)
}

/* ───────────────────────── reset-subtitle：对齐飞牛官方 media.resetSubtitle ───────────────────────── */

// handleStreamResetSubtitle 对齐飞牛官方网页 POST /v/api/v1/media/p req=media.resetSubtitle，
// 支持转码态下原地切换内嵌文本/位图字幕轨（subtitleIndex=-1 表示关闭）。
func (b *Bridge) handleStreamResetSubtitle(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var body struct {
		PlayLink      string `json:"playLink"`
		SubtitleIndex int    `json:"subtitleIndex"`
		StartSeconds  int64  `json:"startSeconds"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 16*1024)).Decode(&body); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json: "+err.Error())
		return
	}
	upstreamLink := toUpstreamPlayLink(body.PlayLink)
	if upstreamLink == "" {
		writeErr(w, http.StatusBadRequest, "缺少 playLink")
		return
	}
	creds := b.credsFromRequest(r)
	if creds.Token == "" {
		writeErr(w, http.StatusUnauthorized, "未完成飞牛授权，无法访问飞牛影视资源")
		return
	}
	reqBody := mustJSON(map[string]any{
		"req":            "media.resetSubtitle",
		"reqid":          fmt.Sprintf("webapp-s-%d", time.Now().UnixNano()),
		"playLink":       upstreamLink,
		"subtitleIndex":  body.SubtitleIndex,
		"startTimestamp": body.StartSeconds,
	})
	resp, err := b.fnCallSigned(creds, http.MethodPost, "/v/api/v1/media/p", reqBody)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "media.resetSubtitle 失败: "+err.Error())
		return
	}
	if !fnRespOK(resp) {
		writeErr(w, http.StatusBadGateway, fmt.Sprintf("media.resetSubtitle 错误: %v", resp["msg"]))
		return
	}
	data := fnRespData(resp)
	if res := strAt(data, "result"); res != "" && res != "succ" {
		writeErr(w, http.StatusBadGateway, fmt.Sprintf("media.resetSubtitle 未生效: %s (errno=%v)", res, data["errno"]))
		return
	}
	updateM3u8, _ := data["updateM3u8"].(bool)
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":         true,
		"inPlace":    true,
		"updateM3u8": updateM3u8,
	})
}

/* ───────────────────────── 飞牛内置全量中文字体代理（/v/font/GoNotoCurrent.woff2） ───────────────────────── */

var (
	fnFontMu       sync.Mutex
	fnFontProbed   bool
	fnFontHasFnos  bool
	fnFontProbedAt time.Time
)

func (b *Bridge) proxyUpstreamFnFont(w http.ResponseWriter, r *http.Request) bool {
	upstreamBase := strings.TrimRight(b.effectiveUpstream(), "/")
	if upstreamBase == "" {
		return false
	}
	fnFontMu.Lock()
	recentlyMissing := fnFontProbed && !fnFontHasFnos && time.Since(fnFontProbedAt) < 5*time.Minute
	fnFontMu.Unlock()
	if recentlyMissing {
		return false
	}

	method := http.MethodGet
	if r.Method == http.MethodHead {
		method = http.MethodHead
	}
	target := upstreamBase + "/v/font/GoNotoCurrent.woff2"
	resp, err := b.doFnOSRequest(r.Context(), fnStreamNoRedirectClient, method, target, nil, nil, stripHostPort(r.Host))
	if err != nil {
		log.Printf("[webapp-font] 上游飞牛字体探测失败: %v", err)
		return false
	}
	defer resp.Body.Close()

	if resp.StatusCode != http.StatusOK {
		fnFontMu.Lock()
		fnFontProbed = true
		fnFontHasFnos = false
		fnFontProbedAt = time.Now()
		fnFontMu.Unlock()
		return false
	}
	fnFontMu.Lock()
	fnFontProbed = true
	fnFontHasFnos = true
	fnFontProbedAt = time.Now()
	fnFontMu.Unlock()

	ct := resp.Header.Get("Content-Type")
	if ct == "" {
		ct = "font/woff2"
	}
	w.Header().Set("Content-Type", ct)
	if cl := resp.Header.Get("Content-Length"); cl != "" {
		w.Header().Set("Content-Length", cl)
	}
	w.Header().Set("Cache-Control", "public, max-age=86400")
	w.WriteHeader(http.StatusOK)
	if method == http.MethodGet {
		_, _ = io.Copy(w, resp.Body)
	}
	return true
}
