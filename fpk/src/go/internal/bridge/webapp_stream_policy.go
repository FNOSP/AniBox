package bridge

import (
	"bytes"
	"context"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"fntvplus/internal/gateway"
)

/* ───────────────────────── 飞牛 STRM / 云盘统一策略、嗅探与诊断（对齐 Zerk-Play-2.0） ───────────────────────── */

const (
	fnCloudTypeBaidu = 1
	fnCloudTypeAli   = 2
	fnCloudType115   = 3
	fnCloudTypeQuark = 4
	fnCloudType123   = 5
	fnCloudTypeSTRM  = 9001

	fnWebBrowserUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36"
)

// serializeWpHeaderJSON 将飞牛 /v/api/v1/stream 下发的原始 header 映射原样序列化为 JSON，
// 供回退 /v/api/v1/media/range 时通过 X-Wp-Header 完整透传（对齐 Zerk-Play / FlyNarwhal）。
func serializeWpHeaderJSON(hdr map[string]any) string {
	if len(hdr) == 0 {
		return ""
	}
	b, err := json.Marshal(hdr)
	if err != nil {
		return ""
	}
	s := strings.TrimSpace(string(b))
	if s == "" || s == "{}" || s == "null" {
		return ""
	}
	return s
}

// buildFnMediaRangeURL 构造飞牛 NAS /v/api/v1/media/range/{mediaGuid} 地址，按需附带 direct_link_quality_index。
func buildFnMediaRangeURL(upstreamBase, mediaGUID string, qualityIndex int) string {
	base := strings.TrimRight(upstreamBase, "/") + "/v/api/v1/media/range/" + mediaGUID
	if qualityIndex < 0 {
		return base
	}
	return base + "?direct_link_quality_index=" + strconv.Itoa(qualityIndex)
}

// buildFnWpM3U8URL 构造飞牛 115 m3u8 代理路径 /v/api/v1/wp/m3u8?originalUrl=<encoded>（对齐 Zerk-Play）。
func buildFnWpM3U8URL(upstreamBase, qualityURL string) string {
	return strings.TrimRight(upstreamBase, "/") + "/v/api/v1/wp/m3u8?originalUrl=" + url.QueryEscape(strings.TrimSpace(qualityURL))
}

// looksLikeFpkMediaHead 校验前 16 字节是否命中常见音视频容器魔数（对齐 Zerk-Play QuarkCdnProxy._looksLikeMedia）。
func looksLikeFpkMediaHead(head []byte) bool {
	at := func(offset int, sig ...byte) bool {
		if len(head) < offset+len(sig) {
			return false
		}
		return bytes.Equal(head[offset:offset+len(sig)], sig)
	}
	return at(0, 0x1a, 0x45, 0xdf, 0xa3) || // EBML / MKV / WebM
		at(4, 0x66, 0x74, 0x79, 0x70) || // ....ftyp (MP4 / MOV)
		at(0, 0x52, 0x49, 0x46, 0x46) || // RIFF
		at(0, 0x47) || // MPEG-TS sync byte
		at(0, 0x46, 0x4c, 0x56) || // FLV
		at(0, 0x4f, 0x67, 0x67, 0x53) || // OggS
		at(0, 0x49, 0x44, 0x33) || // ID3
		at(0, 0x00, 0x00, 0x01, 0xba) || // MPEG-PS
		at(0, 0x00, 0x00, 0x01, 0xb3) // MPEG video sequence
}

// sniffFpkHlsPrefix 忽略 UTF-8 BOM 与前导空白，检测前 64 字节是否为 #EXTM3U 播放列表。
func sniffFpkHlsPrefix(head []byte) bool {
	trimmed := bytes.TrimPrefix(head, []byte{0xEF, 0xBB, 0xBF})
	trimmed = bytes.TrimLeft(trimmed, " \t\r\n")
	return bytes.HasPrefix(trimmed, []byte("#EXTM3U"))
}

// formatFpkHeadDiagnostic 格式化与 Zerk-Play 对齐的 32 字节流诊断摘要。
func formatFpkHeadDiagnostic(transport, reason string, statusCode int, contentType string, head []byte) string {
	tag := strings.TrimSpace(transport)
	if tag == "" {
		tag = "stream"
	}
	sample := head
	if len(sample) > 32 {
		sample = sample[:32]
	}
	hexStr := hex.EncodeToString(sample)
	asciiLen := len(sample)
	if asciiLen > 16 {
		asciiLen = 16
	}
	asciiBuf := make([]byte, asciiLen)
	for i := 0; i < asciiLen; i++ {
		b := sample[i]
		if b >= 32 && b < 127 {
			asciiBuf[i] = b
		} else {
			asciiBuf[i] = '.'
		}
	}
	ct := strings.TrimSpace(contentType)
	if ct == "" {
		ct = "-"
	}
	prefix := fmt.Sprintf("[%s]", tag)
	if strings.TrimSpace(reason) != "" {
		prefix += " " + strings.TrimSpace(reason)
	}
	if statusCode > 0 {
		return fmt.Sprintf("%s | http=%d ctype=%s head=%s (%s)", prefix, statusCode, ct, hexStr, string(asciiBuf))
	}
	return prefix
}

// inspectFpkStreamHead 轻探目标前 64 字节，返回 (isHls, statusCode, contentType, headBytes, err)。
func (b *Bridge) inspectFpkStreamHead(
	parentCtx context.Context,
	creds streamCreds,
	targetURL string,
	sameUpstream bool,
	extHeaders map[string]string,
	wpHeaderJSON string,
) (isHls bool, statusCode int, contentType string, head []byte, err error) {
	ctx, cancel := context.WithTimeout(parentCtx, 6*time.Second)
	defer cancel()

	upstreamBase := strings.TrimRight(b.effectiveUpstream(), "/")
	upstreamParsed, _ := url.Parse(upstreamBase)
	curURL := targetURL
	curSame := sameUpstream

	for hop := 0; hop < 8; hop++ {
		req, reqErr := http.NewRequestWithContext(ctx, http.MethodGet, curURL, nil)
		if reqErr != nil {
			return false, 0, "", nil, reqErr
		}
		if curSame {
			if creds.Token != "" {
				req.Header.Set("Authorization", creds.Token)
				req.Header.Set("User-Agent", fnWebBrowserUA)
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
			if wpHeaderJSON != "" {
				req.Header.Set("X-Wp-Header", wpHeaderJSON)
			}
			if creds.Host != "" {
				req.Host = creds.Host
			}
		} else {
			hasUA := false
			for k, v := range extHeaders {
				if strings.TrimSpace(k) == "" || strings.TrimSpace(v) == "" {
					continue
				}
				if strings.EqualFold(k, "User-Agent") {
					hasUA = true
				}
				req.Header.Set(k, v)
			}
			if !hasUA {
				req.Header.Set("User-Agent", fnWebBrowserUA)
			}
		}
		req.Header.Set("Range", "bytes=0-63")
		req.Header.Set("Accept-Encoding", "identity")

		resp, doErr := directStreamClient.Do(req)
		if doErr != nil {
			return false, 0, "", nil, doErr
		}
		if resp.StatusCode == http.StatusMovedPermanently ||
			resp.StatusCode == http.StatusFound ||
			resp.StatusCode == http.StatusTemporaryRedirect ||
			resp.StatusCode == http.StatusPermanentRedirect {
			loc := strings.TrimSpace(resp.Header.Get("Location"))
			_ = resp.Body.Close()
			if loc == "" {
				return false, resp.StatusCode, "", nil, fmt.Errorf("重定向缺少 Location")
			}
			nextU, parseErr := url.Parse(loc)
			if parseErr != nil {
				return false, resp.StatusCode, "", nil, fmt.Errorf("非法重定向地址")
			}
			if nextU.Scheme != "" && nextU.Host != "" {
				curParsed, _ := url.Parse(curURL)
				curURL = nextU.String()
				curSame = curSame && ((upstreamParsed != nil && strings.EqualFold(nextU.Host, upstreamParsed.Host)) ||
					isSameFnOSUpgrade(nextU, curParsed, upstreamParsed, creds.Host))
			} else if strings.HasPrefix(loc, "/") {
				if curParsed, cerr := url.Parse(curURL); cerr == nil && curParsed.Scheme != "" && curParsed.Host != "" {
					curURL = curParsed.Scheme + "://" + curParsed.Host + loc
				} else {
					curURL = upstreamBase + loc
					curSame = true
				}
			} else {
				return false, resp.StatusCode, "", nil, fmt.Errorf("不支持的重定向目标")
			}
			continue
		}
		buf, _ := io.ReadAll(io.LimitReader(resp.Body, 64))
		ct := resp.Header.Get("Content-Type")
		code := resp.StatusCode
		_ = resp.Body.Close()
		hls := strings.Contains(strings.ToLower(ct), "mpegurl") || sniffFpkHlsPrefix(buf)
		return hls, code, ct, buf, nil
	}
	return false, 0, "", nil, fmt.Errorf("重定向次数过多")
}

// handleStreamDiagnose 轻量探活与 32 字节响应头诊断接口：
//   GET /app/anibox/api/bridge/webapp/stream/diagnose/{guid}?mediaGuid=...&mode=direct|nas
// 用途：
//   1. 起播/回退 NAS 代理前可探测飞牛 media/range 是否隐式返回 #EXTM3U（对齐 Zerk-Play _sniffMime）；
//   2. 当全部播放路径均失败时，向前端返回可读诊断信息（线路 + HTTP + Content-Type + 前 32 字节 Hex/ASCII）。
func (b *Bridge) handleStreamDiagnose(w http.ResponseWriter, r *http.Request, guid string) {
	if !gateway.SafePathToken(guid) {
		writeErr(w, http.StatusBadRequest, "非法 guid")
		return
	}
	creds := b.credsFromRequest(r)
	if creds.Token == "" {
		writeErr(w, http.StatusUnauthorized, "未完成飞牛授权")
		return
	}
	mediaGUID := strings.TrimSpace(r.URL.Query().Get("mediaGuid"))
	if mediaGUID == "" || !gateway.SafePathToken(mediaGUID) {
		writeErr(w, http.StatusBadRequest, "缺少或非法 mediaGuid")
		return
	}
	mode := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("mode")))
	if mode == "" {
		mode = "nas"
	}
	reqScope := gateway.FromContext(r.Context()).ScopeKey()
	dlEntry, hasDL := b.resolveDirectLinkForMedia(r, creds, reqScope, mediaGUID)

	upstreamBase := strings.TrimRight(b.effectiveUpstream(), "/")
	targetURL := buildFnMediaRangeURL(upstreamBase, mediaGUID, -1)
	sameUpstream := true
	transport := "nas"
	extHeaders := map[string]string{}
	wpHeaderJSON := ""

	if mode == "direct" && hasDL && dlEntry.URL != "" {
		if dlEntry.CloudType == fnCloudType115 && dlEntry.IsM3u8 {
			targetURL = buildFnWpM3U8URL(upstreamBase, dlEntry.URL)
			sameUpstream = true
			transport = "nas-m3u8"
			wpHeaderJSON = dlEntry.RawHeaderJSON
		} else {
			targetURL = dlEntry.URL
			sameUpstream = false
			transport = "cdn"
			for k, v := range dlEntry.RawHeaders {
				extHeaders[k] = v
			}
			if dlEntry.UserAgent != "" {
				extHeaders["User-Agent"] = dlEntry.UserAgent
			}
			if dlEntry.Cookie != "" {
				extHeaders["Cookie"] = dlEntry.Cookie
			}
			if dlEntry.Referer != "" {
				extHeaders["Referer"] = dlEntry.Referer
			}
			if dlEntry.Origin != "" {
				extHeaders["Origin"] = dlEntry.Origin
			}
		}
	} else {
		qIdx := -1
		if hasDL && dlEntry.CloudType != 0 {
			qIdx = dlEntry.ChosenIndex
			if qIdx < 0 {
				qIdx = 0
			}
		}
		if idxStr := strings.TrimSpace(r.URL.Query().Get("directLinkQualityIndex")); idxStr != "" {
			if n := atoiSafe(idxStr); n >= 0 {
				qIdx = n
			}
		}
		targetURL = buildFnMediaRangeURL(upstreamBase, mediaGUID, qIdx)
		sameUpstream = true
		transport = "nas"
		if hasDL {
			wpHeaderJSON = dlEntry.RawHeaderJSON
		}
	}

	isHls, statusCode, ct, head, err := b.inspectFpkStreamHead(r.Context(), creds, targetURL, sameUpstream, extHeaders, wpHeaderJSON)
	reason := ""
	if err != nil {
		reason = err.Error()
	}
	diag := formatFpkHeadDiagnostic(transport, reason, statusCode, ct, head)
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":          err == nil && statusCode >= 200 && statusCode < 400,
		"transport":   transport,
		"isHls":       isHls,
		"statusCode":  statusCode,
		"contentType": ct,
		"diagnostic":  diag,
		"cloudType":   dlEntry.CloudType,
		"chosenIndex": dlEntry.ChosenIndex,
	})
}
