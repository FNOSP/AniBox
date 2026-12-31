// webapp_stream.go —— [fpk-webapp] 网页播放器的播放会话层（照抄桌面端 proxy.exe 的
// FlyNarwhal 协议，源头 D:\AniBox\proxy\internal\logic\api\playvideo.go）。
//
// 与桌面 proxy.exe 的差异（本包是 fpk 后端进程内实现，无独立端口）：
//   - 上游固定 fpk 的影视反代 upstream（127.0.0.1:5666，管理页可热改）；
//   - 凭据：每请求从浏览器 Cookie 提取 Trim-MC-token（Authorization 头 = token 值，
//     Cookie 原样转发 + mode=relay，与 proxy/pkg/fnapi/request.go 同构）；
//   - Authx：服务端 genAuthx（打包注入材料）签名，非硬编码 key（fpk 审核红线）；
//   - HLS 代理前缀 = /app/anibox/api/bridge/webapp/stream/hls/（端口直连与网关
//     两种模式下 mux 都能按 path 命中，见 proxy.go 的注册方式）；
//   - 云盘直链车道不进第一版（裁剪项）：direct 只做 NAS 原始文件直读转发。
//
// 端点：
//   GET  /app/anibox/api/bridge/webapp/stream/qualities/{guid}   清晰度档位 + mediainfo 全量
//   POST /app/anibox/api/bridge/webapp/stream/transcode          建/换转码会话（resetQuality 主路径）
//   POST /app/anibox/api/bridge/webapp/stream/stop               显式停止（释放转码会话）
//   GET  /app/anibox/api/bridge/webapp/stream/hls/*upstream      m3u8 重写 + 分片转发（410 退避）
//   GET  /app/anibox/api/bridge/webapp/stream/direct/{guid}      原始文件直读（Range 透传）
package bridge

import (
	"context"
	"crypto/sha1"
	"crypto/tls"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"

	"fntvplus/internal/gateway"
	"fntvplus/internal/platform/cache"
)

var streamCopyBufPool = sync.Pool{
	New: func() any {
		b := make([]byte, 256*1024)
		return &b
	},
}

/* ───────────────────────── 凭据与会话客户端 ───────────────────────── */

// streamCreds 从浏览器请求提取的 fnOS 凭据。
type streamCreds struct {
	Token  string // Trim-MC-token 值（Authorization 头用）
	Cookie string // 浏览器全量 Cookie（含 httpOnly 门禁 Cookie）
	Host   string // 浏览器原始 Host（访问码门禁按 Web 主机校验）
}

// credsFromRequest 从浏览器 Cookie 或服务端持久化凭据中提取飞牛影视 token。
func (b *Bridge) credsFromRequest(r *http.Request) streamCreds {
	tok := b.TokenForRequest(r)
	host := stripHostPort(r.Host)
	if tok == "" {
		return streamCreds{Host: host}
	}
	cleanCookie := stripFnSessionCookie(r.Header.Get("Cookie"))
	return streamCreds{
		Token:  tok,
		Cookie: mergeCookie(cleanCookie, "Trim-MC-token="+tok),
		Host:   host,
	}
}

// streamClient 播放链路专用 HTTP 客户端（长超时，自签证书容忍——内网 NAS 常见自签）。
var streamClient = &http.Client{
	Timeout: 30 * time.Second,
	Transport: &http.Transport{
		DisableCompression:    true,
		TLSClientConfig:       &tls.Config{InsecureSkipVerify: true},
		MaxIdleConns:          32,
		MaxIdleConnsPerHost:   16,
		IdleConnTimeout:       90 * time.Second,
		ResponseHeaderTimeout: 25 * time.Second,
	},
}

// fnCallSigned 服务端签名 + 凭据的 fnOS JSON 调用（play/stream 族）。
// dataJSON 必须与实际发送的 body 字节一致（Authx 哈希与请求体严格对齐）。
func (b *Bridge) fnCallSigned(creds streamCreds, method, path string, bodyJSON string) (map[string]any, error) {
	if strings.TrimSpace(creds.Token) == "" {
		return nil, fmt.Errorf("尚未登录飞牛影视，请先登录")
	}
	var bodyBytes []byte
	if bodyJSON != "" {
		bodyBytes = []byte(bodyJSON)
	}
	hdr := make(http.Header)
	// ⚠ GET（bodyJSON 为空）也必须带 Authx——签名数据 = md5("")，与桌面 fnapi
	// authx(path, None) 同口径。实测缺 Authx 的 GET 返回 code=5000 invalid sign
	// （stream/list 首次联调翻车点；POST 不受影响是因为当时恰好都有 body）。
	if authx := genAuthx(path, bodyJSON); authx != "" {
		hdr.Set("Authx", authx)
	}
	if bodyJSON != "" {
		hdr.Set("Content-Type", "application/json")
	}
	if creds.Token != "" {
		hdr.Set("Authorization", creds.Token)
		hdr.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
	}
	cookie := strings.TrimRight(creds.Cookie, "; ")
	if cookie != "" {
		hdr.Set("Cookie", cookie+"; mode=relay")
	} else {
		hdr.Set("Cookie", "mode=relay")
	}
	resp, err := b.doFnOSRequest(context.Background(), fnStreamNoRedirectClient, method, b.effectiveUpstream()+path, bodyBytes, hdr, creds.Host)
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

// qualityTier 一个清晰度档位（对齐飞牛原生网页 /v/api/v1/stream qualities 结构）。
type qualityTier struct {
	Resolution string `json:"resolution"`
	Bitrate    int64  `json:"bitrate"`
	Height     int    `json:"height"`
	IsRemux    bool   `json:"isRemux,omitempty"`
	IsM3u8     bool   `json:"isM3u8,omitempty"`
	URL        string `json:"url,omitempty"`
}

// handleStreamQualities 对齐飞牛官方网页起播链路：
//   stream/list/{guid} 选版本（或优先 query.mediaGuid）→ POST /v/api/v1/stream 拿 FileStream/Qualities/DirectLinkQualities。
// 保留飞牛原始 resolution 字符串（如 "1080"/"720"/"4k"）与 bps 码率，第 0 项标记为原画（isRemux=true）。
func (b *Bridge) handleStreamQualities(w http.ResponseWriter, r *http.Request, guid string) {
	if !gateway.SafePathToken(guid) {
		writeErr(w, http.StatusBadRequest, "非法 guid")
		return
	}
	creds := b.credsFromRequest(r)
	if creds.Token == "" {
		writeErr(w, http.StatusUnauthorized, "未完成飞牛授权，无法访问飞牛影视资源")
		return
	}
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
	// 优先按 query.mediaGuid 精确命中（与 play/info 一致），其次按 sourceIndex
	reqMediaGUID := strings.TrimSpace(r.URL.Query().Get("mediaGuid"))
	sourceIdx := 0
	if reqMediaGUID != "" {
		for idx, item := range videoStreams {
			if m, ok := item.(map[string]any); ok && strAt(m, "media_guid") == reqMediaGUID {
				sourceIdx = idx
				break
			}
		}
	} else if n := atoiSafe(r.URL.Query().Get("sourceIndex")); n > 0 && n < len(videoStreams) {
		sourceIdx = n
	}
	first, _ := videoStreams[sourceIdx].(map[string]any)
	mediaGUID := strAt(first, "media_guid")
	if reqMediaGUID != "" && mediaGUID == "" {
		mediaGUID = reqMediaGUID
	}

	// ② POST /v/api/v1/stream：对齐飞牛官方网页请求体，拿 file_stream / video_stream / qualities / direct_link_qualities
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
	if err != nil {
		writeErr(w, http.StatusBadGateway, "stream 失败: "+err.Error())
		return
	}
	if !fnRespOK(streamRaw) {
		writeErr(w, http.StatusBadGateway, fmt.Sprintf("stream 业务错误: %v", streamRaw["msg"]))
		return
	}
	st := fnRespData(streamRaw)

	vs, _ := st["video_stream"].(map[string]any)
	if vs == nil {
		vs = first
	}
	srcHeight := int(numAt(vs, "height"))

	// ③ 组装清晰度档位：
	//    飞牛官方 qualities 的 resolution 常为纯数字（"1080"/"720"/"480"/"360"/"4k"/"8k"，无 p 后缀），
	//    且第 0 项即原画（isRemux=true）。原样保留 resolution 与 bps 码率，绝不误丢纯数字档位！
	tiers := []qualityTier{}
	if qs, ok := st["qualities"].([]any); ok {
		for idx, q := range qs {
			qm, _ := q.(map[string]any)
			res := strings.TrimSpace(strAt(qm, "resolution"))
			if res == "" {
				continue
			}
			h := parseQualityHeight(res)
			if h <= 0 {
				if idx == 0 && srcHeight > 0 {
					h = srcHeight
				} else {
					continue
				}
			}
			br := numAt(qm, "bitrate")
			isM3u8, _ := qm["is_m3u8"].(bool)
			tiers = append(tiers, qualityTier{
				Resolution: res,
				Bitrate:    br,
				Height:     h,
				IsRemux:    idx == 0,
				IsM3u8:     isM3u8,
				URL:        strAt(qm, "url"),
			})
		}
	}
	tiers = sortAndDedupTiers(tiers)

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
	fileGUID := strAt(st["file_stream"], "guid")
	if fileGUID == "" {
		fileGUID = mediaGUID
	}
	// 缓存当前媒体的 STRM / 云盘直链（按用户作用域隔离，供 handleStreamDirect / direct-hls 零转码代理）
	cacheDirectLinkFromStream(gateway.FromContext(r.Context()).ScopeKey(), mediaGUID, st)
	// 字幕流归属过滤：优先采用 POST /v/api/v1/stream 返回的当前版本精确字幕流；
	// 否则按当前 mediaGUID 过滤 stream/list 字幕流，避免多版本/多文件 STRM 混入其他版本的无效字幕轨。
	subStreams := filterSubStreamsForMedia(st["subtitle_streams"], list["subtitle_streams"], mediaGUID)

	writeJSON(w, http.StatusOK, map[string]any{
		"ok":                  true,
		"mediaGuid":           mediaGUID,
		"fileGuid":            fileGUID,
		"videoGuid":           strAt(vs, "guid"),
		"codecName":           strAt(vs, "codec_name"),
		"profile":             strAt(vs, "profile"),
		"level":               vs["level"],
		"wrapper":             strAt(vs, "wrapper"),
		"audioGuid":           audioGUID,
		"width":               numAt(vs, "width"),
		"height":              numAt(vs, "height"),
		"qualities":           tiers,
		"directLinkQualities": st["direct_link_qualities"],
		"cloudStorageInfo":    st["cloud_storage_info"],
		"mediainfo": map[string]any{
			"video_streams":      list["video_streams"],
			"audio_streams":      list["audio_streams"],
			"subtitle_streams":   subStreams,
			"file_stream":        st["file_stream"],
			"video_stream":       vs,
			"audio_streams_full": st["audio_streams"],
			"files":              list["files"],
		},
	})
}

// filterSubStreamsForMedia 返回归属当前 mediaGUID 的字幕流列表。
// 优先使用 /v/api/v1/stream 返回的精确列表；否则从 stream/list 中筛选同 media_guid（或无绑定）的轨道，
// 若全部带有其他 media_guid 则保守回退全量，避免漏掉合法轨道。
func filterSubStreamsForMedia(streamSubs, listSubs any, mediaGUID string) any {
	if arr, ok := streamSubs.([]any); ok && len(arr) > 0 {
		return arr
	}
	arr, ok := listSubs.([]any)
	if !ok || len(arr) == 0 || mediaGUID == "" {
		return listSubs
	}
	matched := make([]any, 0, len(arr))
	for _, item := range arr {
		m, ok := item.(map[string]any)
		if !ok {
			continue
		}
		mg := strings.TrimSpace(strAt(m, "media_guid"))
		if mg == "" || mg == mediaGUID {
			matched = append(matched, item)
		}
	}
	if len(matched) > 0 {
		return matched
	}
	return listSubs
}

// parseQualityHeight 解析飞牛全部 resolution 格式："8k"/"4k"/"2k"/"1080p"/"1080"/"720"/"1920x1080" → 高度像素。
// 修复原实现不认识纯数字（"1080"/"720"/"480"/"360"）导致飞牛全部清晰度档位被丢光的致命缺陷。
func parseQualityHeight(res string) int {
	res = strings.ToLower(strings.TrimSpace(res))
	switch res {
	case "8k":
		return 4320
	case "4k":
		return 2160
	case "2k":
		return 1440
	}
	if strings.HasSuffix(res, "p") {
		if n := atoiSafe(strings.TrimSuffix(res, "p")); n > 0 {
			return n
		}
	}
	if n := atoiSafe(res); n >= 144 && n <= 8640 {
		return n
	}
	if i := strings.IndexByte(res, 'x'); i > 0 {
		if h := atoiSafe(res[i+1:]); h > 0 {
			return h
		}
		return atoiSafe(res[:i])
	}
	return 0
}

// sortAndDedupTiers 返回排序并去重后的清晰度切片：
//   - 原画（IsRemux=true）恒排第 0 位；
//   - 其余按高度降序、码率降序；
//   - 仅去重完全相同的 (Resolution, Bitrate)，同分辨率不同码率（如原画 vs 转码档）完整保留。
func sortAndDedupTiers(t []qualityTier) []qualityTier {
	if len(t) <= 1 {
		return t
	}
	for i := 1; i < len(t); i++ {
		for j := i; j > 0; j-- {
			a, b := t[j], t[j-1]
			better := false
			if a.IsRemux != b.IsRemux {
				better = a.IsRemux
			} else if a.Height != b.Height {
				better = a.Height > b.Height
			} else {
				better = a.Bitrate > b.Bitrate
			}
			if !better {
				break
			}
			t[j], t[j-1] = t[j-1], t[j]
		}
	}
	out := make([]qualityTier, 0, len(t))
	seen := make(map[string]struct{}, len(t))
	for _, cur := range t {
		key := strings.ToLower(cur.Resolution) + "#" + fmt.Sprintf("%d", cur.Bitrate)
		if _, dup := seen[key]; dup {
			continue
		}
		seen[key] = struct{}{}
		out = append(out, cur)
	}
	return out
}

/* ───────────────────────── transcode：建/换转码会话 ───────────────────────── */

const hlsProxyPrefix = "/app/anibox/api/bridge/webapp/stream/hls/"

// toUpstreamPlayLink 将前端持有的同源 HLS 代理路径还原为飞牛原始 play_link（如 /v/api/v1/media/...）。
// 修复旧版把代理前缀直接回传给 /v/api/v1/media/p 导致 resetQuality/resetAudio/quit 全部失效的问题。
func toUpstreamPlayLink(link string) string {
	s := strings.TrimSpace(link)
	if s == "" {
		return ""
	}
	if i := strings.IndexByte(s, '?'); i > 0 && strings.HasPrefix(s, hlsProxyPrefix) {
		s = s[:i]
	}
	if strings.HasPrefix(s, hlsProxyPrefix) {
		return "/" + strings.TrimLeft(strings.TrimPrefix(s, hlsProxyPrefix), "/")
	}
	return s
}

// transcodeReq 照飞牛官方网页 /v/api/v1/play/play 参数结构。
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
	Channels     int    `json:"channels"`
	StartSeconds int64  `json:"startSeconds"`
	ForcedSDR    int64  `json:"forcedSdr"`
	OldPlayLink  string `json:"oldPlayLink"`
}

// handleStreamTranscode 三分支对齐飞牛官方网页：
//   ① 已有旧会话（oldPlayLink）→ 剥离代理前缀后调 /v/api/v1/media/p req=media.resetQuality 原地换档；
//   ② 原地失败/无旧会话 → POST /v/api/v1/play/play 新建会话（保留飞牛原样 resolution 与 bps 码率）；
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
	if req.ItemGuid == "" || (req.FileGuid == "" && req.MediaGuid == "") {
		writeErr(w, http.StatusBadRequest, fmt.Sprintf(
			"[webapp-transcode] 缺少必填参数 itemGuid=%q fileGuid=%q videoGuid=%q audioGuid=%q",
			req.ItemGuid, req.FileGuid, req.VideoGuid, req.AudioGuid))
		return
	}
	// 码率单位防护：飞牛 play/play 的 bitrate 单位为 bps（例如 1080p 约 8,000,000）。
	// 严防异常调用误传 kbps（如 8000）把转码压成 8kbps 马赛克。
	bitrate := req.Bitrate
	if bitrate > 0 && bitrate < 100_000 {
		bitrate = bitrate * 1000
	}
	channels := req.Channels
	if channels < 2 {
		channels = 2
	}
	creds := b.credsFromRequest(r)
	if creds.Token == "" {
		writeErr(w, http.StatusUnauthorized, "未完成飞牛授权，无法访问飞牛影视资源")
		return
	}

	// ① 原地换档主路径（必须还原为飞牛原始 play_link）
	if req.OldPlayLink != "" {
		upstreamLink := toUpstreamPlayLink(req.OldPlayLink)
		reqID := fmt.Sprintf("webapp-%d", time.Now().UnixNano())
		body := mustJSON(map[string]any{
			"req":            "media.resetQuality",
			"reqid":          reqID,
			"playLink":       upstreamLink,
			"clearCache":     true,
			"quality":        map[string]any{"resolution": req.Resolution, "bitrate": bitrate},
			"startTimestamp": req.StartSeconds,
		})
		resp, err := b.fnCallSigned(creds, http.MethodPost, "/v/api/v1/media/p", body)
		if err == nil && fnRespOK(resp) {
			if data := fnRespData(resp); strAt(data, "result") == "" || strAt(data, "result") == "succ" {
				writeJSON(w, http.StatusOK, map[string]any{"ok": true, "playLink": req.OldPlayLink, "inPlace": true})
				return
			}
		}
		// 原地失败 → 先通知释放旧会话再重建（play/play）
		_, _ = b.fnCallSigned(creds, http.MethodPost, "/v/api/v1/media/p", mustJSON(map[string]any{
			"req":      "media.quit",
			"reqid":    fmt.Sprintf("webapp-q-%d", time.Now().UnixNano()),
			"playLink": upstreamLink,
		}))
	}

	// ② play/play 新建会话
	enc := strings.ToLower(strings.TrimSpace(req.VideoEncoder))
	if enc != "h264" && enc != "hevc" {
		if req.VideoEncoder != "" && matchesCodecFamily(req.VideoEncoder) {
			enc = "hevc"
		} else {
			enc = "h264"
		}
	}
	playMediaGuid := req.FileGuid
	if playMediaGuid == "" {
		playMediaGuid = req.MediaGuid
	}
	forcedSDR := 0
	if req.ForcedSDR > 0 {
		forcedSDR = 1
	}
	playPayload := map[string]any{
		"media_guid":     playMediaGuid,
		"video_guid":     req.VideoGuid,
		"video_encoder":  enc,
		"resolution":     req.Resolution,
		"bitrate":        bitrate,
		"startTimestamp": req.StartSeconds,
		"audio_encoder":  "aac",
		"audio_guid":     req.AudioGuid,
		"subtitle_guid":  req.SubtitleGuid,
		"channels":       channels,
		"forced_sdr":     forcedSDR,
	}
	resp, err := b.fnCallSigned(creds, http.MethodPost, "/v/api/v1/play/play", mustJSON(playPayload))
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
	if strings.HasPrefix(raw, "/") {
		raw = strings.TrimSuffix(raw, "/")
	} else {
		raw = strings.TrimPrefix(raw, strings.TrimRight(b.effectiveUpstream(), "/"))
	}
	link := fmt.Sprintf("%s%s", hlsProxyPrefix, strings.TrimLeft(raw, "/"))
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "playLink": link, "inPlace": false, "encoder": enc, "bitrate": bitrate})
}

// handleStreamResetAudio 对齐飞牛官方网页 media.resetAudio 原地切换转码音轨。
func (b *Bridge) handleStreamResetAudio(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var body struct {
		PlayLink     string `json:"playLink"`
		AudioIndex   int    `json:"audioIndex"`
		AudioEncoder string `json:"audioEncoder"`
		Channels     int    `json:"channels"`
		StartSeconds int64  `json:"startSeconds"`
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
	enc := strings.TrimSpace(body.AudioEncoder)
	if enc == "" {
		enc = "aac"
	}
	ch := body.Channels
	if ch < 2 {
		ch = 2
	}
	creds := b.credsFromRequest(r)
	if creds.Token == "" {
		writeErr(w, http.StatusUnauthorized, "未完成飞牛授权，无法访问飞牛影视资源")
		return
	}
	reqBody := mustJSON(map[string]any{
		"req":            "media.resetAudio",
		"reqid":          fmt.Sprintf("webapp-a-%d", time.Now().UnixNano()),
		"audioEncoder":   enc,
		"channels":       ch,
		"audioIndex":     body.AudioIndex,
		"playLink":       upstreamLink,
		"startTimestamp": body.StartSeconds,
	})
	resp, err := b.fnCallSigned(creds, http.MethodPost, "/v/api/v1/media/p", reqBody)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "media.resetAudio 失败: "+err.Error())
		return
	}
	if !fnRespOK(resp) {
		writeErr(w, http.StatusBadGateway, fmt.Sprintf("media.resetAudio 错误: %v", resp["msg"]))
		return
	}
	data := fnRespData(resp)
	if res := strAt(data, "result"); res != "" && res != "succ" {
		writeErr(w, http.StatusBadGateway, "media.resetAudio 未生效: "+res)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "inPlace": true})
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

// handleStreamStop 显式释放转码会话：对齐飞牛官方网页 req=media.quit + 还原真实 play_link。
func (b *Bridge) handleStreamStop(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var body struct {
		PlayLink string `json:"playLink"`
	}
	_ = json.NewDecoder(io.LimitReader(r.Body, 16*1024)).Decode(&body)
	upstreamLink := toUpstreamPlayLink(body.PlayLink)
	if upstreamLink == "" || strings.HasPrefix(upstreamLink, "/app/anibox/api/bridge/webapp/stream/direct/") {
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "noop": true})
		return
	}
	creds := b.credsFromRequest(r)
	if creds.Token == "" {
		writeErr(w, http.StatusUnauthorized, "未完成飞牛授权，无法访问飞牛影视资源")
		return
	}
	req := mustJSON(map[string]any{
		"req":      "media.quit",
		"reqid":    fmt.Sprintf("webapp-q-%d", time.Now().UnixNano()),
		"playLink": upstreamLink,
	})
	_, err := b.fnCallSigned(creds, http.MethodPost, "/v/api/v1/media/p", req)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "media.quit 失败: "+err.Error())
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
	// 顺手清过期（>30 分钟未刷新；每次分片访问会自动续期，覆盖长片与长时间暂停）
	now := time.Now()
	for k, at := range hlsSessionAt {
		if now.Sub(at) > 30*time.Minute {
			delete(hlsSessions, k)
			delete(hlsSessionAt, k)
		}
	}
	// 容量封顶 512，防止长时间高并发播放导致会话表无界膨胀
	if len(hlsSessions) >= 512 {
		var oldestKey string
		var oldestAt time.Time
		for k, at := range hlsSessionAt {
			if oldestKey == "" || at.Before(oldestAt) {
				oldestKey, oldestAt = k, at
			}
		}
		if oldestKey != "" {
			delete(hlsSessions, oldestKey)
			delete(hlsSessionAt, oldestKey)
		}
	}
	sid := randomStreamSID("h")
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

	if creds.Token == "" {
		writeErr(w, http.StatusUnauthorized, "未完成飞牛授权，无法访问飞牛影视资源")
		return
	}
	target := strings.TrimRight(b.effectiveUpstream(), "/") + "/" + strings.TrimLeft(upstream, "/")
	if rawQ := stripProxyQueryParams(r.URL.RawQuery); rawQ != "" {
		target += "?" + rawQ
	}
	isPlaylist := strings.HasSuffix(strings.ToLower(strings.SplitN(upstream, "?", 2)[0]), ".m3u8")

	if isPlaylist {
		hdr := make(http.Header)
		if creds.Token != "" {
			hdr.Set("Authorization", creds.Token)
			hdr.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
		}
		hdr.Set("Cookie", strings.TrimRight(creds.Cookie, "; ")+"; mode=relay")
		if authx := genAuthx("/"+strings.TrimLeft(upstream, "/"), ""); authx != "" {
			hdr.Set("Authx", authx)
		}
		resp, err := b.doFnOSRequest(r.Context(), fnStreamNoRedirectClient, http.MethodGet, target, nil, hdr, creds.Host)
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
			"/app/anibox/api/bridge/webapp/stream/hls/", "sid="+newSid)
		w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
		w.Header().Set("Cache-Control", "no-store")
		_, _ = w.Write([]byte(rewritten))
		return
	}

	// 分片：410/404 退避重试（转码顺序产出，提前拉取是「还没产出」不是「不存在」）
	b.serveHlsSegmentWithRetry(w, r, target, creds, "/"+strings.TrimLeft(upstream, "/"))
}

// serveHlsSegmentWithRetry 照桌面 playvideo.go:646（lc-2319）。
func (b *Bridge) serveHlsSegmentWithRetry(w http.ResponseWriter, r *http.Request, target string, creds streamCreds, signPath string) bool {
	send := func() (*http.Response, error) {
		hdr := make(http.Header)
		if creds.Token != "" {
			hdr.Set("Authorization", creds.Token)
			hdr.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
		}
		hdr.Set("Cookie", strings.TrimRight(creds.Cookie, "; ")+"; mode=relay")
		if authx := genAuthx(signPath, ""); authx != "" {
			hdr.Set("Authx", authx)
		}
		if rg := r.Header.Get("Range"); rg != "" {
			hdr.Set("Range", rg)
		}
		return b.doFnOSRequest(r.Context(), fnStreamNoRedirectClient, http.MethodGet, target, nil, hdr, creds.Host)
	}
	isVtt := strings.HasSuffix(strings.ToLower(signPath), ".vtt")
	maxTries := 6
	if isVtt {
		// 网盘/大文件切入内嵌字幕或 seek 后，飞牛切片器生成首个 .vtt 分片常需 5~8 秒；适当放宽重试避免误报 404
		maxTries = 8
	}
	vttDelays := []time.Duration{
		300 * time.Millisecond,
		500 * time.Millisecond,
		800 * time.Millisecond,
		1000 * time.Millisecond,
		1200 * time.Millisecond,
		1500 * time.Millisecond,
		1800 * time.Millisecond,
	}
	sleepCtx := func(d time.Duration) bool {
		t := time.NewTimer(d)
		defer t.Stop()
		select {
		case <-r.Context().Done():
			return false
		case <-t.C:
			return true
		}
	}
	for attempt := 1; attempt <= maxTries; attempt++ {
		resp, err := send()
		if err != nil {
			if r.Context().Err() != nil {
				return true // 播放器已断开
			}
			if attempt == maxTries {
				return false
			}
			if !sleepCtx(time.Duration(attempt) * 500 * time.Millisecond) {
				return true
			}
			continue
		}
		switch resp.StatusCode {
		case http.StatusOK, http.StatusPartialContent:
			ct := strings.ToLower(resp.Header.Get("Content-Type"))
			// 守卫：飞牛分片未就绪/异常时偶尔以 200 返回 JSON/HTML 错误文本或 0 字节；
			// 视频与 .vtt 字幕分片均需拦截，避免前端把 JSON 误缓存为空字幕或触发 fragParsingError。
			isInvalidJsonOrHtml := strings.Contains(ct, "application/json") || strings.Contains(ct, "text/html")
			if isInvalidJsonOrHtml || (!isVtt && (strings.Contains(ct, "text/plain") || resp.ContentLength == 0)) {
				_ = resp.Body.Close()
				if attempt == maxTries {
					writeErr(w, http.StatusBadGateway, "segment invalid or empty")
					return true
				}
				if !sleepCtx(time.Duration(attempt) * 400 * time.Millisecond) {
					return true
				}
				continue
			}
			defer resp.Body.Close()
			copyHeader(w.Header(), resp.Header)
			if isVtt && (ct == "" || strings.Contains(ct, "octet-stream")) {
				w.Header().Set("Content-Type", "text/vtt; charset=utf-8")
			}
			w.WriteHeader(resp.StatusCode)
			_, _ = io.Copy(w, resp.Body)
			return true
		case http.StatusGone, http.StatusNotFound:
			_ = resp.Body.Close()
			if attempt == maxTries {
				writeErr(w, resp.StatusCode, "segment not ready")
				return true
			}
			delay := time.Duration(attempt) * 500 * time.Millisecond
			if isVtt {
				idx := attempt - 1
				if idx >= len(vttDelays) {
					idx = len(vttDelays) - 1
				}
				delay = vttDelays[idx]
			}
			if !sleepCtx(delay) {
				return true
			}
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
		q := qp
		if abs.RawQuery != "" {
			q = abs.RawQuery + "&" + qp
		}
		return selfBase + strings.TrimLeft(abs.Path, "/") + "?" + q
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

// stripProxyQueryParams 移除代理私有参数（sid / _subr），保留飞牛原始 query 参数（如字幕 m3u8 的 idx=...）。
func stripProxyQueryParams(rawQuery string) string {
	if rawQuery == "" {
		return ""
	}
	q, err := url.ParseQuery(rawQuery)
	if err != nil {
		return ""
	}
	q.Del("sid")
	q.Del("_subr")
	return q.Encode()
}

/* ───────────────────────── direct：原始文件直读（Range 透传） ───────────────────────── */

// directStreamClient 原始文件流专用的无总超时客户端（大文件播放可能持续数小时，不能设 30s 总超时）。
var directStreamClient = &http.Client{
	Transport: streamClient.Transport,
	CheckRedirect: func(*http.Request, []*http.Request) error {
		return http.ErrUseLastResponse
	},
}

func mimeForVideoExt(ext string) string {
	raw := strings.ToLower(strings.TrimSpace(ext))
	if raw == "" {
		return ""
	}
	tokens := make([]string, 0, 4)
	for _, tok := range strings.Split(raw, ",") {
		if t := strings.TrimPrefix(strings.TrimSpace(tok), "."); t != "" {
			tokens = append(tokens, t)
		}
	}
	has := func(names ...string) bool {
		for _, tok := range tokens {
			for _, n := range names {
				if tok == n {
					return true
				}
			}
		}
		return false
	}
	// 与前端 normalizeContainerName 保持同优先级（ffmpeg MP4 wrapper 为 "mov,mp4,m4a,..."，mp4 优先于 mov）
	switch {
	case has("mp4", "m4v"):
		return "video/mp4"
	case has("mkv", "matroska"):
		return "video/x-matroska"
	case has("webm"):
		return "video/webm"
	case has("mov", "quicktime"):
		return "video/quicktime"
	case has("flv"):
		return "video/x-flv"
	default:
		return ""
	}
}

// handleStreamDirect 原始文件无损直读代理（对齐飞牛官方 RawFile：/v/api/v1/media/range/{mediaGuid}）。
// 优化要点：
//   - 优先使用 query.mediaGuid（零额外 stream/list 往返，Range seek 秒响应）；
//   - 透传可选 direct_link_quality_index，支持跟随上游 302 重定向（外网网盘 CDN 自动剥离飞牛私密头）；
//   - 上游返回 application/octet-stream 时按 ext/wrapper 补齐准确视频 MIME（MKV/MP4/WebM/MOV）；
//   - 无 30s 整请求超时截断（使用 directStreamClient，大文件/高码率原画不断流）。
func (b *Bridge) handleStreamDirect(w http.ResponseWriter, r *http.Request, guid string) {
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
	if mediaGUID != "" && !gateway.SafePathToken(mediaGUID) {
		writeErr(w, http.StatusBadRequest, "非法 mediaGuid")
		return
	}
	if mediaGUID == "" {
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
		mediaGUID = strAt(first, "media_guid")
		if mediaGUID == "" {
			writeErr(w, http.StatusNotFound, "media_guid 为空")
			return
		}
	}

	upstreamBase := strings.TrimRight(b.effectiveUpstream(), "/")
	upstreamParsed, _ := url.Parse(upstreamBase)
	curPath := "/v/api/v1/media/range/" + mediaGUID
	q := url.Values{}
	if dlIdx := strings.TrimSpace(r.URL.Query().Get("directLinkQualityIndex")); dlIdx != "" {
		q.Set("direct_link_quality_index", dlIdx)
	}
	curURL := upstreamBase + curPath
	if encoded := q.Encode(); encoded != "" {
		curURL += "?" + encoded
	}

	// STRM（cloud_storage_type=9001）与显式 directLink=1：优先代理飞牛 stream 返回的真实直链，
	// 零转码、无 Mixed Content / CORS 拦截；未命中直链或直链被网盘拒绝时自动回退
	// /v/api/v1/media/range/{mediaGuid}?direct_link_quality_index=<idx> + X-Wp-Header（对齐 Zerk-Play）。
	nasFallbackURL := curURL
	sameUpstream := true
	extUA := ""
	extCookie := ""
	extReferer := ""
	extOrigin := ""
	var extRawHeaders map[string]string
	wpHeaderJSON := ""
	reqScope := gateway.FromContext(r.Context()).ScopeKey()
	wantDirectLink := r.URL.Query().Get("directLink") == "1"
	forceNasProxy := r.URL.Query().Get("nasProxy") == "1"
	var dlEntry directLinkEntry
	var hasDL bool
	if wantDirectLink {
		dlEntry, hasDL = b.resolveDirectLinkForMedia(r, creds, reqScope, mediaGUID)
	} else {
		// 即使 nasProxy=1 也要查缓存，以便携带 direct_link_quality_index 与 X-Wp-Header 供飞牛 NAS 中转
		dlEntry, hasDL = lookupDirectLink(reqScope, mediaGUID)
		if !hasDL && forceNasProxy {
			dlEntry, hasDL = b.resolveDirectLinkForMedia(r, creds, reqScope, mediaGUID)
		}
	}
	if hasDL {
		wpHeaderJSON = dlEntry.RawHeaderJSON
		if strings.TrimSpace(r.URL.Query().Get("directLinkQualityIndex")) == "" && dlEntry.CloudType != 0 {
			qIdx := dlEntry.ChosenIndex
			if qIdx < 0 {
				qIdx = 0
			}
			nasFallbackURL = buildFnMediaRangeURL(upstreamBase, mediaGUID, qIdx)
			if forceNasProxy {
				curURL = nasFallbackURL
			}
		}
	}
	if !forceNasProxy {
		// 若前端显式指定 directLinkQualityIndex（例如浏览器无法直连原画 MKV/HDR/DTS，改选夸克云端预转码在线流），
		// 精确切换到对应变体 URL。
		if hasDL && len(dlEntry.Variants) > 0 {
			if idxStr := strings.TrimSpace(r.URL.Query().Get("directLinkQualityIndex")); idxStr != "" {
				if idx := atoiSafe(idxStr); idx >= 0 && idx < len(dlEntry.Variants) {
					v := dlEntry.Variants[idx]
					if v.URL != "" {
						dlEntry.URL = v.URL
						dlEntry.IsM3u8 = v.IsM3u8
					}
				}
			}
		}
	}
	if !forceNasProxy && hasDL && dlEntry.URL != "" && !dlEntry.IsM3u8 {
		// 夸克网盘直链（含 88VIP / SVIP）优先走 10MiB 分片 + 3 并发滑窗（含前 16 字节容器魔数自检）；
		// 探活失败则自动回落下方重签与 NAS(X-Wp-Header) 中转流程。
		if dlEntry.CloudType == fnCloudTypeQuark || looksLikeQuarkHost(dlEntry.URL) {
			if b.tryServeQuarkChunkedDirect(w, r, dlEntry, r.URL.Query().Get("ext")) {
				return
			}
		}
		curURL = dlEntry.URL
		if parsedDL, perr := url.Parse(curURL); perr == nil && upstreamParsed != nil {
			sameUpstream = strings.EqualFold(parsedDL.Host, upstreamParsed.Host)
		} else {
			sameUpstream = false
		}
		extUA = dlEntry.UserAgent
		extCookie = dlEntry.Cookie
		extReferer = dlEntry.Referer
		extOrigin = dlEntry.Origin
		extRawHeaders = dlEntry.RawHeaders
	}

	origURL := curURL
	origSameUpstream := sameUpstream
	resolvedKey := reqScope + "|" + mediaGUID
	usedCachedResolved := false
	if cachedRes, ok := lookupResolvedDirect(resolvedKey); ok && cachedRes.URL != "" {
		curURL = cachedRes.URL
		sameUpstream = cachedRes.SameUpstream
		usedCachedResolved = true
	}

	isCloudAuthFail := func(code int) bool {
		return code == http.StatusUnauthorized ||
			code == http.StatusForbidden ||
			code == http.StatusGone ||
			code == http.StatusPreconditionFailed
	}

	var resp *http.Response
	var err error
	refreshedDirect := false
	fellBackToNas := false
	for attempt := 0; attempt < 3; attempt++ {
		resp = nil
		err = nil
		for hop := 0; hop < 10; hop++ {
			req, reqErr := http.NewRequestWithContext(r.Context(), http.MethodGet, curURL, nil)
			if reqErr != nil {
				writeErr(w, http.StatusInternalServerError, reqErr.Error())
				return
			}
			if sameUpstream {
				if creds.Token != "" {
					req.Header.Set("Authorization", creds.Token)
					req.Header.Set("User-Agent", fnWebBrowserUA)
				}
				req.Header.Set("Cookie", strings.TrimRight(creds.Cookie, "; ")+"; mode=relay")
				if u, perr := url.Parse(curURL); perr == nil {
					if authx := genAuthx(u.Path, ""); authx != "" {
						req.Header.Set("Authx", authx)
					}
				}
				if wpHeaderJSON != "" {
					req.Header.Set("X-Wp-Header", wpHeaderJSON)
				}
				if creds.Host != "" {
					req.Host = creds.Host
				}
			} else {
				for k, v := range extRawHeaders {
					if strings.TrimSpace(k) != "" && strings.TrimSpace(v) != "" {
						req.Header.Set(k, v)
					}
				}
				if extUA != "" {
					req.Header.Set("User-Agent", extUA)
				} else {
					req.Header.Set("User-Agent", fnWebBrowserUA)
				}
				// 云盘直链（尤其是夸克 __puus Cookie 与 Referer）在 302 跨域跳转和缓存命中后仍需持续携带
				if extCookie != "" {
					req.Header.Set("Cookie", extCookie)
				}
				if extReferer != "" {
					req.Header.Set("Referer", extReferer)
				}
				if extOrigin != "" {
					req.Header.Set("Origin", extOrigin)
				}
			}
			if rg := r.Header.Get("Range"); rg != "" {
				req.Header.Set("Range", rg)
			}
			resp, err = directStreamClient.Do(req)
			if err != nil {
				if usedCachedResolved {
					directResolvedCache.Delete(resolvedKey)
					curURL = origURL
					sameUpstream = origSameUpstream
					usedCachedResolved = false
					resp = nil
					break
				}
				if !sameUpstream && !fellBackToNas {
					directResolvedCache.Delete(resolvedKey)
					curURL = nasFallbackURL
					sameUpstream = true
					fellBackToNas = true
					resp = nil
					break
				}
				writeErr(w, http.StatusBadGateway, "直连拉流失败: "+err.Error())
				return
			}
			if resp.StatusCode == http.StatusMovedPermanently ||
				resp.StatusCode == http.StatusFound ||
				resp.StatusCode == http.StatusTemporaryRedirect ||
				resp.StatusCode == http.StatusPermanentRedirect {
				loc := strings.TrimSpace(resp.Header.Get("Location"))
				_ = resp.Body.Close()
				if loc == "" {
					writeErr(w, http.StatusBadGateway, "直连重定向缺少 Location")
					return
				}
				nextU, parseErr := url.Parse(loc)
				if parseErr != nil {
					writeErr(w, http.StatusBadGateway, "直连重定向地址非法")
					return
				}
				if nextU.Scheme != "" && nextU.Host != "" {
					curParsed, _ := url.Parse(curURL)
					curURL = nextU.String()
					sameUpstream = sameUpstream && ((upstreamParsed != nil && strings.EqualFold(nextU.Host, upstreamParsed.Host)) ||
						isSameFnOSUpgrade(nextU, curParsed, upstreamParsed, creds.Host))
				} else if strings.HasPrefix(loc, "/") {
					if curParsed, cerr := url.Parse(curURL); cerr == nil && curParsed.Scheme != "" && curParsed.Host != "" {
						curURL = curParsed.Scheme + "://" + curParsed.Host + loc
					} else {
						curURL = upstreamBase + loc
						sameUpstream = true
					}
				} else {
					writeErr(w, http.StatusBadGateway, "非法重定向目标")
					return
				}
				continue
			}
			if usedCachedResolved && (isCloudAuthFail(resp.StatusCode) || resp.StatusCode == http.StatusNotFound) {
				_ = resp.Body.Close()
				directResolvedCache.Delete(resolvedKey)
				curURL = origURL
				sameUpstream = origSameUpstream
				usedCachedResolved = false
				resp = nil
				break
			}
			// 云盘直链 401/403/410/412：先驱逐直链缓存重签一次；若已重签过或直链仍不可用/5xx，自动回退飞牛 NAS 中转
			if !sameUpstream && (isCloudAuthFail(resp.StatusCode) || resp.StatusCode >= http.StatusInternalServerError) {
				if isCloudAuthFail(resp.StatusCode) && !refreshedDirect && wantDirectLink {
					_ = resp.Body.Close()
					refreshedDirect = true
					directResolvedCache.Delete(resolvedKey)
					invalidateDirectLink(reqScope, mediaGUID)
					if fresh, ok := b.resolveDirectLinkForMedia(r, creds, reqScope, mediaGUID); ok && fresh.URL != "" && !fresh.IsM3u8 {
						curURL = fresh.URL
						origURL = fresh.URL
						extUA = fresh.UserAgent
						extCookie = fresh.Cookie
						extReferer = fresh.Referer
						extOrigin = fresh.Origin
						extRawHeaders = fresh.RawHeaders
						wpHeaderJSON = fresh.RawHeaderJSON
						if parsedDL, perr := url.Parse(curURL); perr == nil && upstreamParsed != nil {
							sameUpstream = strings.EqualFold(parsedDL.Host, upstreamParsed.Host)
						} else {
							sameUpstream = false
						}
						origSameUpstream = sameUpstream
						resp = nil
						break
					}
				}
				if !fellBackToNas {
					_ = resp.Body.Close()
					directResolvedCache.Delete(resolvedKey)
					curURL = nasFallbackURL
					sameUpstream = true
					fellBackToNas = true
					resp = nil
					break
				}
			}
			if !usedCachedResolved && curURL != origURL && resp.StatusCode >= 200 && resp.StatusCode < 300 {
				directResolvedCache.Set(resolvedKey, resolvedDirectURL{
					URL:          curURL,
					SameUpstream: sameUpstream,
					Exp:          time.Now().Add(90 * time.Second),
				})
			}
			break
		}
		if resp != nil {
			break
		}
	}
	if resp == nil {
		writeErr(w, http.StatusBadGateway, "直连重定向次数过多")
		return
	}
	defer resp.Body.Close()
	copyHeader(w.Header(), resp.Header)
	ct := strings.ToLower(w.Header().Get("Content-Type"))
	// 64 字节轻嗅探：检测飞牛 media/range 隐式返回的 #EXTM3U 播放列表（对齐 Zerk-Play _sniffMime）
	var bodyReader io.Reader = resp.Body
	if resp.StatusCode >= 200 && resp.StatusCode < 300 && r.Method != http.MethodHead &&
		(ct == "" || strings.Contains(ct, "octet-stream") || strings.Contains(ct, "text/") || strings.Contains(ct, "mpegurl")) {
		probe, _ := io.ReadAll(io.LimitReader(resp.Body, 64))
		if len(probe) > 0 {
			if sniffFpkHlsPrefix(probe) {
				w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
				w.Header().Set("X-AniBox-Sniffed-Hls", "1")
				ct = "application/vnd.apple.mpegurl"
			}
			bodyReader = io.MultiReader(strings.NewReader(string(probe)), resp.Body)
		}
	}
	if ct == "" || strings.Contains(ct, "octet-stream") {
		if m := mimeForVideoExt(r.URL.Query().Get("ext")); m != "" {
			w.Header().Set("Content-Type", m)
		}
	}
	w.WriteHeader(resp.StatusCode)
	bufPtr := streamCopyBufPool.Get().(*[]byte)
	defer streamCopyBufPool.Put(bufPtr)
	_, _ = io.CopyBuffer(w, bodyReader, *bufPtr)
}

type resolvedDirectURL struct {
	URL          string
	SameUpstream bool
	Exp          time.Time
}

var directResolvedCache = cache.New[string, resolvedDirectURL](512, 90*time.Second)

func lookupResolvedDirect(key string) (resolvedDirectURL, bool) {
	e, ok := directResolvedCache.Get(key)
	if !ok || time.Now().After(e.Exp) || e.URL == "" {
		return resolvedDirectURL{}, false
	}
	return e, true
}

/* ───────────────────────── subtitle：NAS 字幕文件签名代理 ───────────────────────── */

// subtitleStreamClient 字幕下载/内嵌抽取专用客户端：
// 网盘 STRM 或大体积 MKV 实时抽取内嵌字幕可能需要数十秒，不能沿用 20s 短超时。
var subtitleStreamClient = &http.Client{
	Timeout:   90 * time.Second,
	Transport: streamClient.Transport,
	CheckRedirect: func(*http.Request, []*http.Request) error {
		return http.ErrUseLastResponse
	},
}

// handleStreamSubtitle 代理飞牛真实字幕下载端点 GET /v/api/v1/subtitle/dl/{guid}。
// 对齐桌面 nas_subtitle.rs 与 handleStreamDirect：
//   - 注入 Authx 签名 + 当前用户 Trim-MC-token，支持跟随 301/302/307/308 重定向；
//   - 跨主机 302 跳转至外部网盘 CDN / Alist / OpenList 时自动剥离飞牛私密头与 NAS Host，
//     修复挂载网盘/STRM 字幕重定向后被外部 CDN 400/403/404 拒收的问题；
//   - 对 202/410/503（内嵌字幕抽取未就绪）做退避重试，并输出诊断日志与上游真实错误文案。
func (b *Bridge) handleStreamSubtitle(w http.ResponseWriter, r *http.Request, guid string) {
	if !gateway.SafePathToken(guid) {
		writeErr(w, http.StatusBadRequest, "非法字幕 guid")
		return
	}
	creds := b.credsFromRequest(r)
	if creds.Token == "" {
		writeErr(w, http.StatusUnauthorized, "未完成飞牛授权，无法访问飞牛影视资源")
		return
	}

	upstreamBase := strings.TrimRight(b.effectiveUpstream(), "/")
	upstreamParsed, _ := url.Parse(upstreamBase)
	initPath := "/v/api/v1/subtitle/dl/" + url.PathEscape(guid)

	fetchOnce := func() (*http.Response, error) {
		curURL := upstreamBase + initPath
		sameUpstream := true
		for hop := 0; hop < 10; hop++ {
			req, reqErr := http.NewRequestWithContext(r.Context(), http.MethodGet, curURL, nil)
			if reqErr != nil {
				return nil, reqErr
			}
			if sameUpstream {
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
				if u, perr := url.Parse(curURL); perr == nil {
					if authx := genAuthx(u.Path, ""); authx != "" {
						req.Header.Set("Authx", authx)
					}
				}
				if creds.Host != "" {
					req.Host = creds.Host
				}
			} else {
				// 跨主机 302 至网盘/Alist/CDN：绝不附带 NAS Host、Authx、Authorization 或 Trim-MC-token
				req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
			}
			resp, err := subtitleStreamClient.Do(req)
			if err != nil {
				return nil, err
			}
			if resp.StatusCode == http.StatusMovedPermanently ||
				resp.StatusCode == http.StatusFound ||
				resp.StatusCode == http.StatusTemporaryRedirect ||
				resp.StatusCode == http.StatusPermanentRedirect {
				loc := strings.TrimSpace(resp.Header.Get("Location"))
				_ = resp.Body.Close()
				if loc == "" {
					return nil, fmt.Errorf("字幕重定向缺少 Location")
				}
				nextU, parseErr := url.Parse(loc)
				if parseErr != nil {
					return nil, fmt.Errorf("字幕重定向地址非法")
				}
				if nextU.Scheme != "" && nextU.Host != "" {
					curParsed, _ := url.Parse(curURL)
					curURL = nextU.String()
					sameUpstream = sameUpstream && ((upstreamParsed != nil && strings.EqualFold(nextU.Host, upstreamParsed.Host)) ||
						isSameFnOSUpgrade(nextU, curParsed, upstreamParsed, creds.Host))
				} else if strings.HasPrefix(loc, "/") {
					if curParsed, cerr := url.Parse(curURL); cerr == nil && curParsed.Scheme != "" && curParsed.Host != "" {
						curURL = curParsed.Scheme + "://" + curParsed.Host + loc
					} else {
						curURL = upstreamBase + loc
						sameUpstream = true
					}
				} else {
					return nil, fmt.Errorf("非法字幕重定向目标")
				}
				continue
			}
			return resp, nil
		}
		return nil, fmt.Errorf("字幕重定向次数过多")
	}

	var resp *http.Response
	var err error
	retryBackoffs := []time.Duration{500 * time.Millisecond, 1200 * time.Millisecond, 2500 * time.Millisecond}
	for attempt := 0; attempt <= len(retryBackoffs); attempt++ {
		resp, err = fetchOnce()
		if err != nil {
			if r.Context().Err() != nil {
				return
			}
			log.Printf("[webapp-subtitle] guid=%s 下载异常 (attempt=%d): %v", guid, attempt+1, err)
			writeErr(w, http.StatusBadGateway, "字幕下载失败: "+err.Error())
			return
		}
		if (resp.StatusCode == http.StatusAccepted ||
			resp.StatusCode == http.StatusGone ||
			resp.StatusCode == http.StatusServiceUnavailable) && attempt < len(retryBackoffs) {
			_ = resp.Body.Close()
			select {
			case <-r.Context().Done():
				return
			case <-time.After(retryBackoffs[attempt]):
			}
			continue
		}
		break
	}
	defer resp.Body.Close()

	body, err := io.ReadAll(io.LimitReader(resp.Body, 16<<20))
	if err != nil {
		log.Printf("[webapp-subtitle] guid=%s 读取正文失败: %v", guid, err)
		writeErr(w, http.StatusBadGateway, "读取字幕正文失败: "+err.Error())
		return
	}
	ct := strings.ToLower(resp.Header.Get("Content-Type"))
	if resp.StatusCode < 200 || resp.StatusCode >= 300 || strings.Contains(ct, "application/json") || len(body) == 0 {
		detail := ""
		if strings.Contains(ct, "application/json") || (len(body) > 0 && body[0] == '{') {
			var j map[string]any
			if json.Unmarshal(body, &j) == nil {
				detail = strings.TrimSpace(strAt(j, "msg"))
				if detail == "" {
					detail = strings.TrimSpace(strAt(j, "message"))
				}
			}
		}
		if detail == "" && len(body) == 0 {
			detail = "空字幕内容"
		}
		log.Printf("[webapp-subtitle] guid=%s 不可用: status=%d ct=%q len=%d detail=%q", guid, resp.StatusCode, ct, len(body), detail)
		msg := fmt.Sprintf("字幕不可用 (HTTP %d)", resp.StatusCode)
		if detail != "" {
			msg = fmt.Sprintf("字幕不可用 (HTTP %d: %s)", resp.StatusCode, detail)
		}
		writeErr(w, http.StatusNotFound, msg)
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

/* ───────────────────────── subtitle-font：系统开源中文字体探测（供 JASSUB ASS 特效回退） ───────────────────────── */

var (
	cjkFontOnce sync.Once
	cjkFontPath string
)

func detectSystemCJKFont() string {
	cjkFontOnce.Do(func() {
		candidates := []string{
			"/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
			"/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc",
			"/usr/share/fonts/truetype/noto/NotoSansSC-Regular.otf",
			"/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc",
			"/usr/share/fonts/truetype/wqy/wqy-microhei.ttc",
			"/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
			"/usr/share/fonts/wqy-microhei/wqy-microhei.ttc",
			"/usr/share/fonts/wqy-zenhei/wqy-zenhei.ttc",
			"/usr/share/fonts/truetype/droid/DroidSansFallbackFull.ttf",
		}
		for _, p := range candidates {
			if st, err := os.Stat(p); err == nil && !st.IsDir() && st.Size() > 100*1024 {
				cjkFontPath = p
				return
			}
		}
		// 兜底浅扫描 /usr/share/fonts 找含 cjk/han/sc/wqy/hei/pingfang 关键字的字体文件
		roots := []string{"/usr/share/fonts", "/usr/local/share/fonts"}
		for _, root := range roots {
			_ = filepath.WalkDir(root, func(p string, d os.DirEntry, err error) error {
				if err != nil || d == nil || d.IsDir() || cjkFontPath != "" {
					return nil
				}
				low := strings.ToLower(d.Name())
				ext := filepath.Ext(low)
				if ext != ".ttf" && ext != ".otf" && ext != ".ttc" && ext != ".woff2" {
					return nil
				}
				if strings.Contains(low, "cjk") || strings.Contains(low, "noto") ||
					strings.Contains(low, "sourcehan") || strings.Contains(low, "wqy") ||
					strings.Contains(low, "hei") || strings.Contains(low, "droidsansfallback") {
					if info, ierr := d.Info(); ierr == nil && info.Size() > 500*1024 {
						cjkFontPath = p
						return filepath.SkipAll
					}
				}
				return nil
			})
			if cjkFontPath != "" {
				return
			}
		}
	})
	return cjkFontPath
}

func (b *Bridge) handleStreamSubtitleFont(w http.ResponseWriter, r *http.Request) {
	// 优先代理飞牛影视内置全量 CJK 字体（/v/font/GoNotoCurrent.woff2），确保所有飞牛主机均有中文字形；
	// 若上游不可用再回落探测本机 /usr/share/fonts 开源中文字体。
	if b.proxyUpstreamFnFont(w, r) {
		return
	}
	p := detectSystemCJKFont()
	if p == "" {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Cache-Control", "public, max-age=86400")
	http.ServeFile(w, r, p)
}

/* ───────────────────────── 路由注册与小工具 ───────────────────────── */

// MountWebappStream 把播放会话层挂到 bridge 路由（webapp_invoke.go 的 MountWebapp 里调用）。
func (b *Bridge) MountWebappStream(mux *http.ServeMux) {
	prefix := "/app/anibox/api/bridge/webapp/stream/"
	mux.HandleFunc(prefix+"qualities/", func(w http.ResponseWriter, r *http.Request) {
		guid := strings.Trim(strings.TrimPrefix(r.URL.Path, prefix+"qualities/"), "/")
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.handleStreamQualities(w, r, guid)
	})
	mux.HandleFunc(prefix+"transcode", b.handleStreamTranscode)
	mux.HandleFunc(prefix+"reset-audio", b.handleStreamResetAudio)
	mux.HandleFunc(prefix+"reset-subtitle", b.handleStreamResetSubtitle)
	mux.HandleFunc(prefix+"stop", b.handleStreamStop)
	mux.HandleFunc(prefix+"hls/", func(w http.ResponseWriter, r *http.Request) {
		upstream := strings.TrimPrefix(r.URL.Path, prefix+"hls/")
		if upstream == "" {
			writeErr(w, http.StatusBadRequest, "missing upstream path")
			return
		}
		b.handleStreamHls(w, r, upstream)
	})
	mux.HandleFunc(prefix+"direct-hls/", func(w http.ResponseWriter, r *http.Request) {
		guid := strings.Trim(strings.TrimPrefix(r.URL.Path, prefix+"direct-hls/"), "/")
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.handleStreamDirectHls(w, r, guid)
	})
	mux.HandleFunc(prefix+"ext-hls", b.handleStreamExtHls)
	mux.HandleFunc(prefix+"direct/", func(w http.ResponseWriter, r *http.Request) {
		guid := strings.Trim(strings.TrimPrefix(r.URL.Path, prefix+"direct/"), "/")
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.handleStreamDirect(w, r, guid)
	})
	mux.HandleFunc(prefix+"diagnose/", func(w http.ResponseWriter, r *http.Request) {
		guid := strings.Trim(strings.TrimPrefix(r.URL.Path, prefix+"diagnose/"), "/")
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.handleStreamDiagnose(w, r, guid)
	})
	mux.HandleFunc(prefix+"subtitle/", func(w http.ResponseWriter, r *http.Request) {
		guid := strings.Trim(strings.TrimPrefix(r.URL.Path, prefix+"subtitle/"), "/")
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.handleStreamSubtitle(w, r, guid)
	})
	mux.HandleFunc(prefix+"subtitle-extract/", func(w http.ResponseWriter, r *http.Request) {
		guid := strings.Trim(strings.TrimPrefix(r.URL.Path, prefix+"subtitle-extract/"), "/")
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.handleStreamSubtitleExtract(w, r, guid)
	})
	mux.HandleFunc(prefix+"font", b.handleStreamSubtitleFont)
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
