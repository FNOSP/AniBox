// webapp_stream.go —— [fpk-webapp] 网页播放器的播放会话层（照抄桌面端 proxy.exe 的
// FlyNarwhal 协议，源头 D:\AniBox\proxy\internal\logic\api\playvideo.go）。
//
// 与桌面 proxy.exe 的差异（本包是 fpk 后端进程内实现，无独立端口）：
//   - 上游固定 fpk 的影视反代 upstream（127.0.0.1:5666，管理页可热改）；
//   - 凭据：每请求从浏览器 Cookie 提取 Trim-MC-token（Authorization 头 = token 值，
//     Cookie 原样转发 + mode=relay，与 proxy/pkg/fnapi/request.go 同构）；
//   - Authx：服务端 genAuthx（打包注入材料）签名，非硬编码 key（fpk 审核红线）；
//   - HLS 代理前缀 = /app/fntvplus/api/bridge/webapp/stream/hls/（端口直连与网关
//     两种模式下 mux 都能按 path 命中，见 proxy.go 的注册方式）；
//   - 云盘直链车道不进第一版（裁剪项）：direct 只做 NAS 原始文件直读转发。
//
// 端点：
//   GET  /app/fntvplus/api/bridge/webapp/stream/qualities/{guid}   清晰度档位 + mediainfo 全量
//   POST /app/fntvplus/api/bridge/webapp/stream/transcode          建/换转码会话（resetQuality 主路径）
//   POST /app/fntvplus/api/bridge/webapp/stream/stop               显式停止（释放转码会话）
//   GET  /app/fntvplus/api/bridge/webapp/stream/hls/*upstream      m3u8 重写 + 分片转发（410 退避）
//   GET  /app/fntvplus/api/bridge/webapp/stream/direct/{guid}      原始文件直读（Range 透传）
package bridge

import (
	"crypto/sha1"
	"crypto/tls"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"sync"
	"time"

	"fntvplus/internal/gateway"
)

/* ───────────────────────── 凭据与会话客户端 ───────────────────────── */

// streamCreds 从浏览器请求提取的 fnOS 凭据。
type streamCreds struct {
	Token  string // Trim-MC-token 值（Authorization 头用）
	Cookie string // 浏览器全量 Cookie（含 httpOnly 门禁 Cookie）
	Host   string // 浏览器原始 Host（访问码门禁按 Web 主机校验）
}

// credsFromRequest 按当前请求用户作用域提取飞牛影视凭据：
// 优先使用服务端按 X-Trim-Userid 隔离保存的专属 token（避免多用户共用浏览器 Cookie 串号），
// 缺失时回落浏览器 Cookie 中的 Trim-MC-token，保证网关 OAuth 登录与端口登录下播放/字幕全通。
func (b *Bridge) credsFromRequest(r *http.Request) streamCreds {
	c := streamCreds{Cookie: r.Header.Get("Cookie"), Host: r.Host}
	if c.Cookie == "" {
		c.Cookie = r.URL.Query().Get("cookie")
	}
	if tok := b.TokenForRequest(r); tok != "" {
		c.Token = tok
		c.Cookie = mergeCookie(c.Cookie, "Trim-MC-token="+tok)
		return c
	}
	c.Token = extractCookieToken(c.Cookie)
	return c
}

// streamClient 播放链路专用 HTTP 客户端（长超时，自签证书容忍——内网 NAS 常见自签）。
var streamClient = &http.Client{
	Timeout: 30 * time.Second,
	Transport: &http.Transport{
		DisableCompression: true,
		TLSClientConfig:    &tls.Config{InsecureSkipVerify: true},
		MaxIdleConns:       32,
		MaxIdleConnsPerHost: 16,
		IdleConnTimeout:    90 * time.Second,
	},
}

// fnCallSigned 服务端签名 + 凭据的 fnOS JSON 调用（play/stream 族）。
// dataJSON 必须与实际发送的 body 字节一致（Authx 哈希与请求体严格对齐）。
func (b *Bridge) fnCallSigned(creds streamCreds, method, path string, bodyJSON string) (map[string]any, error) {
	var reader io.Reader
	if bodyJSON != "" {
		reader = strings.NewReader(bodyJSON)
	}
	req, err := http.NewRequest(method, b.effectiveUpstream()+path, reader)
	if err != nil {
		return nil, err
	}
	// ⚠ GET（bodyJSON 为空）也必须带 Authx——签名数据 = md5("")，与桌面 fnapi
	// authx(path, None) 同口径。实测缺 Authx 的 GET 返回 code=5000 invalid sign
	// （stream/list 首次联调翻车点；POST 不受影响是因为当时恰好都有 body）。
	if authx := genAuthx(path, bodyJSON); authx != "" {
		req.Header.Set("Authx", authx)
	}
	if bodyJSON != "" {
		req.Header.Set("Content-Type", "application/json")
	}
	if creds.Token != "" {
		req.Header.Set("Authorization", creds.Token)
		req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
	}
	cookie := strings.TrimRight(creds.Cookie, "; ")
	if cookie != "" {
		req.Header.Set("Cookie", cookie+"; mode=relay")
	} else {
		req.Header.Set("Cookie", "mode=relay")
	}
	if creds.Host != "" {
		req.Host = creds.Host // 访问码门禁按 Web 主机校验（同 makeProxy）
	}
	resp, err := streamClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(io.LimitReader(resp.Body, 8*1024*1024))
	var out map[string]any
	if err := json.Unmarshal(data, &out); err != nil {
		return nil, fmt.Errorf("fnOS 响应不是 JSON（HTTP %d）", resp.StatusCode)
	}
	return out, nil
}

// fnRespData 抽 fnOS 响应的 data 层（兼容 data 为对象/数组的形态）。
func fnRespData(v map[string]any) map[string]any {
	if d, ok := v["data"].(map[string]any); ok {
		return d
	}
	return v
}

// fnRespOK fnOS {code:0} 判定。
func fnRespOK(v map[string]any) bool {
	if code, ok := v["code"].(float64); ok {
		return code == 0
	}
	return true
}

/* ───────────────────────── qualities：档位 + mediainfo 全量 ───────────────────────── */

// qualityTier 一个清晰度档位（照桌面 player.rs QualityTier）。
type qualityTier struct {
	Resolution string `json:"resolution"`
	Bitrate    int64  `json:"bitrate"`
	Height     int    `json:"height"`
}

// handleStreamQualities 照桌面 proxy QualitiesHandler（playvideo.go:291）：
//   stream/list/{guid} 选版本 → stream（/v/api/v1/stream）拿 FileStream/Qualities。
// 返回 mediainfo **全量字段**（计划书 §9：容器/codec/音轨列表/字幕列表是路线 B 决策依赖）。
func (b *Bridge) handleStreamQualities(w http.ResponseWriter, r *http.Request, guid string) {
	if !gateway.SafePathToken(guid) {
		writeErr(w, http.StatusBadRequest, "非法 guid")
		return
	}
	creds := b.credsFromRequest(r)
	// ① stream/list：全版本视频流 + 音轨/字幕列表（mediainfo 全量在此）
	listRaw, err := b.fnCallSigned(creds, http.MethodGet, "/v/api/v1/stream/list/"+guid, "")
	if err != nil {
		writeErr(w, http.StatusBadGateway, "stream/list 失败: "+err.Error())
		return
	}
	if !fnRespOK(listRaw) {
		writeErr(w, http.StatusBadGateway, fmt.Sprintf("stream/list 业务错误: %v", listRaw["msg"]))
		return
	}
	list := fnRespData(listRaw)
	videoStreams, _ := list["video_streams"].([]any)
	if len(videoStreams) == 0 {
		writeErr(w, http.StatusNotFound, "该条目没有可播放的视频流")
		return
	}
	// 按 query.sourceIndex 选版本（与桌面同口径；默认 0）
	sourceIdx := 0
	if n := atoiSafe(r.URL.Query().Get("sourceIndex")); n > 0 && n < len(videoStreams) {
		sourceIdx = n
	}
	first, _ := videoStreams[sourceIdx].(map[string]any)
	mediaGUID := strAt(first, "media_guid")

	// ② stream：拿 FileStream.guid（play/play 的 media_guid 真身）+ qualities 档位。
	// ip 字段照桌面 fnapi.GetStream 的 StringToUUID(account)：SHA1 前 16 字节 UUID 化；
	// 网页端无本地账号概念，用稳定占位 "webapp" 派生（同算法），缺 ip 实测 Invalid Params。
	streamRaw, err := b.fnCallSigned(creds, http.MethodPost, "/v/api/v1/stream",
		mustJSON(map[string]any{
			"header":     map[string]any{"User-Agent": []string{"trim_player"}},
			"level":      1,
			"media_guid": mediaGUID,
			"ip":         stringToUUID("webapp"),
		}))
	if err != nil {
		writeErr(w, http.StatusBadGateway, "stream 失败: "+err.Error())
		return
	}
	if !fnRespOK(streamRaw) {
		writeErr(w, http.StatusBadGateway, fmt.Sprintf("stream 业务错误: %v", streamRaw["msg"]))
		return
	}
	st := fnRespData(streamRaw)

	// ③ 组装：档位列表（按高度降序、同高度取最高码率）+ 全量 mediainfo 原样透传
	tiers := []qualityTier{}
	if qs, ok := st["qualities"].([]any); ok {
		for _, q := range qs {
			qm, _ := q.(map[string]any)
			res := strings.TrimSpace(strAt(qm, "resolution"))
			if res == "" {
				continue
			}
			h := parseQualityHeight(res)
			if h <= 0 {
				continue
			}
			tiers = append(tiers, qualityTier{Resolution: res, Bitrate: int64(numAt(qm, "bitrate")), Height: h})
		}
	}
	sortTiers(tiers)

	// 默认音轨（is_default=1 优先，取第一条兜底——桌面同口径）
	audioGUID := ""
	if as, ok := st["audio_streams"].([]any); ok {
		for _, a := range as {
			am, _ := a.(map[string]any)
			if numAt(am, "is_default") == 1 {
				audioGUID = strAt(am, "guid")
				break
			}
		}
		if audioGUID == "" && len(as) > 0 {
			if am, ok := as[0].(map[string]any); ok {
				audioGUID = strAt(am, "guid")
			}
		}
	}
	vs, _ := st["video_stream"].(map[string]any)
	if vs == nil {
		vs = first
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":        true,
		"mediaGuid": mediaGUID,
		"fileGuid":  strAt(st["file_stream"], "guid"),
		"videoGuid": strAt(vs, "guid"),
		"codecName": strAt(vs, "codec_name"),
		"profile":   strAt(vs, "profile"),
		"audioGuid": audioGUID,
		"width":     numAt(vs, "width"),
		"height":    numAt(vs, "height"),
		"qualities": tiers,
		// mediainfo 全量（路线 B 决策依赖；§9 阶段 1 就要留全）
		"mediainfo": map[string]any{
			"video_streams":    list["video_streams"],
			"audio_streams":    list["audio_streams"],
			"subtitle_streams": list["subtitle_streams"],
			"file_stream":      st["file_stream"],
			"video_stream":     st["video_stream"],
			"audio_streams_full": st["audio_streams"],
			"files":            list["files"],
		},
	})
}

// parseQualityHeight "1080p" / "4K" / "1920x1080" → 高度像素（0 = 不识别）。
func parseQualityHeight(res string) int {
	res = strings.ToLower(strings.TrimSpace(res))
	if res == "4k" {
		return 2160
	}
	if strings.HasSuffix(res, "p") {
		n := atoiSafe(strings.TrimSuffix(res, "p"))
		if n > 0 {
			return n
		}
	}
	if i := strings.IndexByte(res, 'x'); i > 0 {
		h := atoiSafe(res[i+1:])
		if h > 0 {
			return h
		}
		return atoiSafe(res[:i])
	}
	return 0
}

// sortTiers 按高度降序（qualities[0] = 原画口径），同高度保留码率最高的一条。
func sortTiers(t []qualityTier) {
	for i := 1; i < len(t); i++ {
		for j := i; j > 0 && (t[j].Height > t[j-1].Height || (t[j].Height == t[j-1].Height && t[j].Bitrate > t[j-1].Bitrate)); j-- {
			t[j], t[j-1] = t[j-1], t[j]
		}
	}
	// 同高度去重：排序后首个即码率最高，后续同高度丢弃
	out := t[:0]
	prevHeight := -1
	for _, cur := range t {
		if cur.Height == prevHeight {
			continue
		}
		prevHeight = cur.Height
		out = append(out, cur)
	}
}

/* ───────────────────────── transcode：建/换转码会话 ───────────────────────── */

// transcodeReq 照桌面 player.rs switch_quality 发出的 body（proxy TranscodePlayHandler :388）。
type transcodeReq struct {
	ItemGuid     string `json:"itemGuid"`
	MediaGuid    string `json:"mediaGuid"`
	FileGuid     string `json:"fileGuid"`
	VideoGuid    string `json:"videoGuid"`
	AudioGuid    string `json:"audioGuid"`
	SubtitleGuid string `json:"subtitleGuid"`
	VideoEncoder string `json:"videoEncoder"`
	Resolution   string `json:"resolution"`
	Bitrate      int64  `json:"bitrate"`
	StartSeconds int64  `json:"startSeconds"`
	ForcedSDR    int64  `json:"forcedSdr"`
	OldPlayLink  string `json:"oldPlayLink"`
}

// handleStreamTranscode 三分支照桌面逆向结论（lc-2305~2311）：
//   ① 已有旧会话（oldPlayLink）→ media/p 的 req=media.resetQuality 原地换档（主路径）；
//   ② 原地失败/无旧会话 → play/play 新建（media_guid = FileStream.guid）；
//   ③ playLink 重写为 fpk 同源 hls 代理地址。
func (b *Bridge) handleStreamTranscode(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req transcodeReq
	if err := json.NewDecoder(io.LimitReader(r.Body, 64*1024)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json: "+err.Error())
		return
	}
	// [lc-2311] 请求体校验前置打点：缺关键参数直接 400（客户端打点可见，不再干等超时）
	if req.ItemGuid == "" || req.FileGuid == "" {
		writeErr(w, http.StatusBadRequest, fmt.Sprintf(
			"[webapp-transcode] 缺少必填参数 itemGuid=%q fileGuid=%q videoGuid=%q audioGuid=%q（请求前后打点照桌面 lc-2311）",
			req.ItemGuid, req.FileGuid, req.VideoGuid, req.AudioGuid))
		return
	}
	creds := b.credsFromRequest(r)

	// ① 原地换档主路径
	if req.OldPlayLink != "" {
		reqID := fmt.Sprintf("webapp-%d", time.Now().UnixNano())
		body := mustJSON(map[string]any{
			"req":            "media.resetQuality",
			"reqid":          reqID,
			"playLink":       req.OldPlayLink,
			"clearCache":     true,
			"quality":        map[string]any{"resolution": req.Resolution, "bitrate": req.Bitrate},
			"startTimestamp": req.StartSeconds,
		})
		resp, err := b.fnCallSigned(creds, http.MethodPost, "/v/api/v1/media/p", body)
		if err == nil && fnRespOK(resp) {
			writeJSON(w, http.StatusOK, map[string]any{"ok": true, "playLink": req.OldPlayLink, "inPlace": true})
			return
		}
		// 原地失败 → 退化为重建（play/play）
	}

	// ② play/play 新建会话
	enc := strings.ToLower(strings.TrimSpace(req.VideoEncoder))
	if enc != "h264" && enc != "hevc" {
		// [lc-2309] 按源编码选：hevc/av1/vp8/vp9 → hevc，其余 → h264
		if req.VideoEncoder != "" && matchesCodecFamily(req.VideoEncoder) {
			enc = "hevc"
		} else {
			enc = "h264"
		}
	}
	playMediaGuid := req.FileGuid // [lc-2307] play/play 真正要的是 FileStream.guid
	if playMediaGuid == "" {
		playMediaGuid = req.MediaGuid
	}
	playBody := mustJSON(map[string]any{
		"media_guid":     playMediaGuid,
		"video_guid":     req.VideoGuid,
		"video_encoder":  enc,
		"resolution":     req.Resolution,
		"bitrate":        req.Bitrate,
		"startTimestamp": req.StartSeconds, // 单位秒（不是毫秒）
		"audio_encoder":  "aac",
		"audio_guid":     req.AudioGuid,
		"subtitle_guid":  req.SubtitleGuid,
		"channels":       2,
		"forced_sdr":     req.ForcedSDR,
	})
	resp, err := b.fnCallSigned(creds, http.MethodPost, "/v/api/v1/play/play", playBody)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "play/play 失败: "+err.Error())
		return
	}
	if !fnRespOK(resp) {
		writeErr(w, http.StatusBadGateway, fmt.Sprintf("play/play 业务错误: %v", resp["msg"]))
		return
	}
	data := fnRespData(resp)
	raw := strAt(data, "play_link")
	if raw == "" {
		writeErr(w, http.StatusBadGateway, "play/play 未返回 play_link")
		return
	}
	// ③ 重写为 fpk 同源 hls 代理地址（裸 NAS 地址带 Authx/Cookie 要求，浏览器直连必被拒）
	if strings.HasPrefix(raw, "/") {
		raw = strings.TrimSuffix(raw, "/")
	} else {
		raw = strings.TrimPrefix(raw, strings.TrimRight(b.effectiveUpstream(), "/"))
	}
	link := fmt.Sprintf("/app/fntvplus/api/bridge/webapp/stream/hls/%s", strings.TrimLeft(raw, "/"))
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "playLink": link, "inPlace": false, "encoder": enc})
}

// matchesCodecFamily hevc/av1/vp8/vp9 家族（源编码 → hevc 转码目标）。
func matchesCodecFamily(c string) bool {
	switch strings.ToLower(strings.TrimSpace(c)) {
	case "hevc", "h265", "av1", "vp8", "vp9":
		return true
	}
	return false
}

/* ───────────────────────── stop：显式停止（释放会话） ───────────────────────── */

// handleStreamStop 计划书 §6.3：**停止必须显式上报**（否则转码进程等空闲超时才被杀）。
// body {playLink} → media/p req=media.stop + play/record 收尾由前端另发。
func (b *Bridge) handleStreamStop(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var body struct {
		PlayLink string `json:"playLink"`
	}
	_ = json.NewDecoder(io.LimitReader(r.Body, 16*1024)).Decode(&body)
	if body.PlayLink == "" {
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "noop": true})
		return
	}
	creds := b.credsFromRequest(r)
	req := mustJSON(map[string]any{
		"req":      "media.stop",
		"playLink": body.PlayLink,
		"clearCache": true,
	})
	_, err := b.fnCallSigned(creds, http.MethodPost, "/v/api/v1/media/p", req)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "media.stop 失败: "+err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

/* ───────────────────────── hls：m3u8 重写 + 分片转发 ───────────────────────── */

// hlsCred / hlsSession [lc-2315 同构] 分片请求只带会话码 sid，凭据存内存（10 分钟 TTL），
// 并绑定创建时的用户作用域（scope），防止跨用户访问其他用户的转码分片。
type hlsCred struct {
	token  string
	cookie string
	host   string
	scope  string
}

var (
	hlsSessions   = map[string]hlsCred{}
	hlsSessionsMu sync.Mutex
	hlsSessionAt  = map[string]time.Time{}
)

func newHlsSession(c hlsCred) string {
	hlsSessionsMu.Lock()
	defer hlsSessionsMu.Unlock()
	// 顺手清过期（>10 分钟未刷新）
	now := time.Now()
	for k, at := range hlsSessionAt {
		if now.Sub(at) > 10*time.Minute {
			delete(hlsSessions, k)
			delete(hlsSessionAt, k)
		}
	}
	sid := fmt.Sprintf("h%d", time.Now().UnixNano())
	hlsSessions[sid] = c
	hlsSessionAt[sid] = now
	return sid
}

func getHlsSession(sid string) (hlsCred, bool) {
	hlsSessionsMu.Lock()
	defer hlsSessionsMu.Unlock()
	c, ok := hlsSessions[sid]
	if ok {
		hlsSessionAt[sid] = time.Now()
	}
	return c, ok
}

// handleStreamHls 照桌面 HlsProxyHandler（playvideo.go:513）：
//   - m3u8：自己拉 + 把所有 URI 重写为「本服务 hls 前缀 + sid」；
//   - 分片：带凭据转发字节流；[lc-2319] 410/404 = 转码器还没产出，退避重试。
func (b *Bridge) handleStreamHls(w http.ResponseWriter, r *http.Request, upstream string) {
	cleanUp, ok := gateway.SafeCleanPath(upstream)
	if !ok {
		writeErr(w, http.StatusBadRequest, "invalid upstream path")
		return
	}
	upstream = strings.TrimLeft(cleanUp, "/")
	reqScope := gateway.FromContext(r.Context()).ScopeKey()
	creds := b.credsFromRequest(r)
	sid := r.URL.Query().Get("sid")
	if sid != "" {
		// 分片请求只带会话码：校验与当前用户作用域一致后恢复凭据
		if c, ok := getHlsSession(sid); ok {
			if c.scope != "" && c.scope != reqScope {
				writeErr(w, http.StatusForbidden, "hls session scope mismatch")
				return
			}
			creds = streamCreds{Token: c.token, Cookie: c.cookie, Host: c.host}
		} else {
			writeErr(w, http.StatusGone, "hls session expired")
			return
		}
	}

	target := strings.TrimRight(b.effectiveUpstream(), "/") + "/" + strings.TrimLeft(upstream, "/")
	isPlaylist := strings.HasSuffix(strings.ToLower(strings.SplitN(upstream, "?", 2)[0]), ".m3u8")

	if isPlaylist {
		req, _ := http.NewRequest(http.MethodGet, target, nil)
		if creds.Token != "" {
			req.Header.Set("Authorization", creds.Token)
			req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
		}
		req.Header.Set("Cookie", strings.TrimRight(creds.Cookie, "; ")+"; mode=relay")
		if authx := genAuthx("/"+strings.TrimLeft(upstream, "/"), ""); authx != "" {
			req.Header.Set("Authx", authx)
		}
		if creds.Host != "" {
			req.Host = creds.Host
		}
		resp, err := streamClient.Do(req)
		if err != nil {
			writeErr(w, http.StatusBadGateway, "拉取播放列表失败: "+err.Error())
			return
		}
		defer resp.Body.Close()
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
		if resp.StatusCode != http.StatusOK {
			w.WriteHeader(resp.StatusCode)
			_, _ = w.Write(body)
			return
		}
		newSid := newHlsSession(hlsCred{token: creds.Token, cookie: creds.Cookie, host: creds.Host, scope: reqScope})
		u, _ := url.Parse(target)
		rewritten := rewriteHlsToProxy(string(body), u,
			"/app/fntvplus/api/bridge/webapp/stream/hls/", "sid="+newSid)
		w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
		w.Header().Set("Cache-Control", "no-store")
		_, _ = w.Write([]byte(rewritten))
		return
	}

	// 分片：410/404 退避重试（转码顺序产出，提前拉取是「还没产出」不是「不存在」）
	serveHlsSegmentWithRetry(w, r, target, creds, "/"+strings.TrimLeft(upstream, "/"))
}

// serveHlsSegmentWithRetry 照桌面 playvideo.go:646（lc-2319）。
func serveHlsSegmentWithRetry(w http.ResponseWriter, r *http.Request, target string, creds streamCreds, signPath string) bool {
	send := func() (*http.Response, error) {
		req, err := http.NewRequestWithContext(r.Context(), http.MethodGet, target, nil)
		if err != nil {
			return nil, err
		}
		if creds.Token != "" {
			req.Header.Set("Authorization", creds.Token)
			req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
		}
		req.Header.Set("Cookie", strings.TrimRight(creds.Cookie, "; ")+"; mode=relay")
		if authx := genAuthx(signPath, ""); authx != "" {
			req.Header.Set("Authx", authx)
		}
		if creds.Host != "" {
			req.Host = creds.Host
		}
		if rg := r.Header.Get("Range"); rg != "" {
			req.Header.Set("Range", rg)
		}
		return streamClient.Do(req)
	}
	const maxTries = 6
	for attempt := 1; attempt <= maxTries; attempt++ {
		resp, err := send()
		if err != nil {
			if r.Context().Err() != nil {
				return true // 播放器已断开
			}
			if attempt == maxTries {
				return false
			}
			time.Sleep(time.Duration(attempt) * 500 * time.Millisecond)
			continue
		}
		switch resp.StatusCode {
		case http.StatusOK, http.StatusPartialContent:
			defer resp.Body.Close()
			copyHeader(w.Header(), resp.Header)
			w.WriteHeader(resp.StatusCode)
			_, _ = io.Copy(w, resp.Body)
			return true
		case http.StatusGone, http.StatusNotFound:
			_ = resp.Body.Close()
			if attempt == maxTries {
				writeErr(w, resp.StatusCode, "segment not ready")
				return true
			}
			time.Sleep(time.Duration(attempt) * 500 * time.Millisecond)
		default:
			_ = resp.Body.Close()
			return false
		}
	}
	return false
}

// rewriteHlsToProxy 照桌面 playvideo.go:760：把 m3u8 里每个 URI 改写为「本服务 hls + sid」。
func rewriteHlsToProxy(content string, base *url.URL, selfBase, qp string) string {
	if base == nil {
		return content
	}
	toProxy := func(raw string) string {
		u, err := url.Parse(strings.TrimSpace(raw))
		if err != nil || u.String() == "" {
			return raw
		}
		abs := base.ResolveReference(u)
		return selfBase + strings.TrimLeft(abs.Path, "/") + "?" + qp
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
					inner := m[len(`URI="`):]
					inner = strings.TrimSuffix(inner, `"`)
					return `URI="` + toProxy(inner) + `"`
				})
			}
			continue
		}
		lines[i] = toProxy(t)
	}
	return strings.Join(lines, "\n")
}

var reHlsURI = regexp.MustCompile(`URI="[^"]*"`)

/* ───────────────────────── direct：原始文件直读（Range 透传） ───────────────────────── */

// handleStreamDirect 照桌面 PlayVideoHandler 的 NAS 本地模式（playvideo.go:145）：
//   stream/list/{guid} 选版本 → stream 解析 → 代理 /v/api/v1/media/range/{mediaGUID}。
// 网页端裁剪项：云盘直链车道不进第一版（§5.4），只做 NAS 原始文件直读。
// Range/Accept-Ranges 原样透传（HTML5 video 的 seek 依赖它）。
func (b *Bridge) handleStreamDirect(w http.ResponseWriter, r *http.Request, guid string) {
	if !gateway.SafePathToken(guid) {
		writeErr(w, http.StatusBadRequest, "非法 guid")
		return
	}
	creds := b.credsFromRequest(r)
	listRaw, err := b.fnCallSigned(creds, http.MethodGet, "/v/api/v1/stream/list/"+guid, "")
	if err != nil {
		writeErr(w, http.StatusBadGateway, "stream/list 失败: "+err.Error())
		return
	}
	list := fnRespData(listRaw)
	videoStreams, _ := list["video_streams"].([]any)
	if len(videoStreams) == 0 {
		writeErr(w, http.StatusNotFound, "该条目没有可播放的视频流")
		return
	}
	sourceIdx := 0
	if n := atoiSafe(r.URL.Query().Get("sourceIndex")); n > 0 && n < len(videoStreams) {
		sourceIdx = n
	}
	first, _ := videoStreams[sourceIdx].(map[string]any)
	mediaGUID := strAt(first, "media_guid")
	if mediaGUID == "" {
		writeErr(w, http.StatusNotFound, "media_guid 为空")
		return
	}
	target := b.effectiveUpstream() + "/v/api/v1/media/range/" + mediaGUID
	req, err := http.NewRequestWithContext(r.Context(), http.MethodGet, target, nil)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	if creds.Token != "" {
		req.Header.Set("Authorization", creds.Token)
		req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
	}
	req.Header.Set("Cookie", strings.TrimRight(creds.Cookie, "; ")+"; mode=relay")
	if authx := genAuthx("/v/api/v1/media/range/"+mediaGUID, ""); authx != "" {
		req.Header.Set("Authx", authx)
	}
	if creds.Host != "" {
		req.Host = creds.Host
	}
	if rg := r.Header.Get("Range"); rg != "" {
		req.Header.Set("Range", rg)
	}
	resp, err := streamClient.Do(req)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "直连拉流失败: "+err.Error())
		return
	}
	defer resp.Body.Close()
	copyHeader(w.Header(), resp.Header)
	w.WriteHeader(resp.StatusCode)
	_, _ = io.Copy(w, resp.Body)
}

/* ───────────────────────── subtitle：NAS 字幕文件签名代理 ───────────────────────── */

// handleStreamSubtitle 代理飞牛真实字幕下载端点 GET /v/api/v1/subtitle/dl/{guid}。
// 对齐桌面 nas_subtitle.rs：注入 Authx 签名 + 当前用户 Trim-MC-token，并跟随 301/302 重定向。
// 旧前端直接请求 /v/api/v1/subtitle/{guid} 既缺 /dl/ 又缺签名，在统一网关下也脱离前缀导致全部失败。
func (b *Bridge) handleStreamSubtitle(w http.ResponseWriter, r *http.Request, guid string) {
	if !gateway.SafePathToken(guid) {
		writeErr(w, http.StatusBadRequest, "非法字幕 guid")
		return
	}
	creds := b.credsFromRequest(r)
	base := strings.TrimRight(b.effectiveUpstream(), "/")
	curPath := "/v/api/v1/subtitle/dl/" + url.PathEscape(guid)

	noRedirectClient := &http.Client{
		Timeout:   20 * time.Second,
		Transport: streamClient.Transport,
		CheckRedirect: func(*http.Request, []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}

	var resp *http.Response
	var err error
	for hop := 0; hop < 5; hop++ {
		target := base + curPath
		req, reqErr := http.NewRequestWithContext(r.Context(), http.MethodGet, target, nil)
		if reqErr != nil {
			writeErr(w, http.StatusInternalServerError, reqErr.Error())
			return
		}
		if creds.Token != "" {
			req.Header.Set("Authorization", creds.Token)
			req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
		}
		req.Header.Set("Cookie", strings.TrimRight(creds.Cookie, "; ")+"; mode=relay")
		if authx := genAuthx(curPath, ""); authx != "" {
			req.Header.Set("Authx", authx)
		}
		if creds.Host != "" {
			req.Host = creds.Host
		}
		resp, err = noRedirectClient.Do(req)
		if err != nil {
			writeErr(w, http.StatusBadGateway, "字幕下载失败: "+err.Error())
			return
		}
		if resp.StatusCode == http.StatusMovedPermanently ||
			resp.StatusCode == http.StatusFound ||
			resp.StatusCode == http.StatusTemporaryRedirect ||
			resp.StatusCode == http.StatusPermanentRedirect {
			loc := strings.TrimSpace(resp.Header.Get("Location"))
			_ = resp.Body.Close()
			if loc == "" {
				writeErr(w, http.StatusBadGateway, "字幕重定向缺少 Location")
				return
			}
			if u, parseErr := url.Parse(loc); parseErr == nil && u.Scheme != "" && u.Host != "" {
				base = u.Scheme + "://" + u.Host
				curPath = u.RequestURI()
			} else if strings.HasPrefix(loc, "/") {
				curPath = loc
			} else {
				writeErr(w, http.StatusBadGateway, "非法字幕重定向目标")
				return
			}
			continue
		}
		break
	}
	if resp == nil {
		writeErr(w, http.StatusBadGateway, "字幕重定向次数过多")
		return
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 16<<20))
	if err != nil {
		writeErr(w, http.StatusBadGateway, "读取字幕正文失败: "+err.Error())
		return
	}
	ct := strings.ToLower(resp.Header.Get("Content-Type"))
	if resp.StatusCode < 200 || resp.StatusCode >= 300 || strings.Contains(ct, "application/json") {
		writeErr(w, http.StatusNotFound, fmt.Sprintf("字幕不可用 (HTTP %d)", resp.StatusCode))
		return
	}
	outCT := resp.Header.Get("Content-Type")
	if outCT == "" || strings.Contains(strings.ToLower(outCT), "octet-stream") {
		outCT = "text/plain; charset=utf-8"
	}
	w.Header().Set("Content-Type", outCT)
	w.Header().Set("Cache-Control", "private, max-age=3600")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(body)
}

/* ───────────────────────── 路由注册与小工具 ───────────────────────── */

// MountWebappStream 把播放会话层挂到 bridge 路由（webapp_invoke.go 的 MountWebapp 里调用）。
func (b *Bridge) MountWebappStream(mux *http.ServeMux) {
	prefix := "/app/fntvplus/api/bridge/webapp/stream/"
	mux.HandleFunc(prefix+"qualities/", func(w http.ResponseWriter, r *http.Request) {
		guid := strings.Trim(strings.TrimPrefix(r.URL.Path, prefix+"qualities/"), "/")
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.handleStreamQualities(w, r, guid)
	})
	mux.HandleFunc(prefix+"transcode", b.handleStreamTranscode)
	mux.HandleFunc(prefix+"stop", b.handleStreamStop)
	mux.HandleFunc(prefix+"hls/", func(w http.ResponseWriter, r *http.Request) {
		upstream := strings.TrimPrefix(r.URL.Path, prefix+"hls/")
		if upstream == "" {
			writeErr(w, http.StatusBadRequest, "missing upstream path")
			return
		}
		b.handleStreamHls(w, r, upstream)
	})
	mux.HandleFunc(prefix+"direct/", func(w http.ResponseWriter, r *http.Request) {
		guid := strings.Trim(strings.TrimPrefix(r.URL.Path, prefix+"direct/"), "/")
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.handleStreamDirect(w, r, guid)
	})
	mux.HandleFunc(prefix+"subtitle/", func(w http.ResponseWriter, r *http.Request) {
		guid := strings.Trim(strings.TrimPrefix(r.URL.Path, prefix+"subtitle/"), "/")
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.handleStreamSubtitle(w, r, guid)
	})
}

func atoiSafe(s string) int {
	s = strings.TrimSpace(s)
	n := 0
	for i := 0; i < len(s); i++ {
		if s[i] < '0' || s[i] > '9' {
			return 0
		}
		n = n*10 + int(s[i]-'0')
		if n > 1<<30 {
			return 0
		}
	}
	return n
}

func strAt(v any, key string) string {
	m, ok := v.(map[string]any)
	if !ok {
		return ""
	}
	if s, ok := m[key].(string); ok {
		return s
	}
	return ""
}

func numAt(v any, key string) int64 {
	m, ok := v.(map[string]any)
	if !ok {
		return 0
	}
	switch n := m[key].(type) {
	case float64:
		return int64(n)
	case int64:
		return n
	}
	return 0
}

func mustJSON(v any) string {
	raw, _ := json.Marshal(v)
	return string(raw)
}

// copyHeader 浅拷贝响应头（分片直传时保留 Content-Type/Content-Range/Accept-Ranges）。
func copyHeader(dst, src http.Header) {
	for k, vs := range src {
		for _, v := range vs {
			dst.Add(k, v)
		}
	}
}

// stringToUUID 照桌面 proxy/pkg/utils StringToUUID：SHA1 前 16 字节 UUID 化。
// fnOS /v/api/v1/stream 的 ip 字段要求 UUID 形态（缺省实测 Invalid Params）。
func stringToUUID(s string) string {
	if s == "" {
		return "00000000-0000-0000-0000-000000000000"
	}
	sum := sha1.Sum([]byte(s))
	hexStr := hex.EncodeToString(sum[:16])
	return hexStr[:8] + "-" + hexStr[8:12] + "-" + hexStr[12:16] + "-" + hexStr[16:20] + "-" + hexStr[20:]
}
