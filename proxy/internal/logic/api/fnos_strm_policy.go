package api

import (
	"net/http"
	"net/url"
	"strings"

	"proxy/pkg/fnapi"
	"proxy/pkg/utils"
)

const fnosWebUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36"

// FnosPlayRoute 统一描述一条飞牛（fnOS）STRM / 云盘 / 本地流的最终路由方案：
// 融合 Zerk-Play-2.0（FlyNarwhal 路由矩阵）与 AniBox 已有增强（夸克非 VIP 跳过限速原画、
// qualities[].url 兜底、百度/夸克滑窗加速、X-Wp-Header + direct_link_quality_index 回退）。
type FnosPlayRoute struct {
	TargetURL            string
	Headers              map[string]string
	SkipVerify           bool
	PreserveCloudHeaders bool
	TransportKind        string // "nas" | "cdn" | "cdn+proxy" | "nas-m3u8"
	UseChunkedProvider   string // "" | "quark" | "baidu"
	IsCloudDirect        bool
	QualityIndex         int
	RawHeaderJSON        string
	CloudType            CloudType
	IsM3U8               bool
}

// sanitizeExternalStreamURL 轻量清洗外部 STRM/网盘 URL（去 BOM/首尾空白，转义裸空格）。
func sanitizeExternalStreamURL(raw string) string {
	s := strings.TrimPrefix(strings.TrimSpace(raw), "\uFEFF")
	if s == "" {
		return ""
	}
	if strings.Contains(s, " ") {
		s = strings.ReplaceAll(s, " ", "%20")
	}
	return s
}

// pickCloudLinkFromStream 从 /v/api/v1/stream 响应中选取最优直链、在 direct_link_qualities 中的真实下标与 m3u8 标记。
// 保留 AniBox 增强：
//  1. 夸克非 VIP 跳过被硬限速的原画（dl-pc-* / 原画），优先选在线流，并保留真实索引供 NAS 回退对齐；
//  2. 部分 STRM 源不填 direct_link_qualities 时，兜底扫描 qualities[].url。
func pickCloudLinkFromStream(info fnapi.StreamResponse) (linkURL string, qualityIdx int, isM3U8 bool, ok bool) {
	if info.CloudStorageInfo == nil || info.CloudStorageInfo.Disabled {
		return "", -1, false, false
	}

	type indexedLink struct {
		idx  int
		item fnapi.DirectLinkQuality
		url  string
	}
	valid := make([]indexedLink, 0, len(info.DirectLinkQualities))
	for i, q := range info.DirectLinkQualities {
		u := sanitizeExternalStreamURL(q.URL)
		if u != "" {
			valid = append(valid, indexedLink{idx: i, item: q, url: u})
		}
	}

	if len(valid) > 0 {
		chosen := valid[0]
		if CloudType(info.CloudStorageInfo.CloudStorageType) == QuarkPan &&
			!info.CloudStorageInfo.IsVIP &&
			len(valid) > 1 {
			for _, cand := range valid {
				if !isQuarkThrottledOriginal(cand.item) {
					chosen = cand
					break
				}
			}
		}
		m3u8 := chosen.item.IsM3U8 || strings.Contains(strings.ToLower(chosen.url), ".m3u8")
		return chosen.url, chosen.idx, m3u8, true
	}

	// 兜底：部分 STRM 源把直链放在 qualities[].url
	for _, q := range info.Qualities {
		u := sanitizeExternalStreamURL(q.URL)
		if strings.HasPrefix(strings.ToLower(u), "http://") || strings.HasPrefix(strings.ToLower(u), "https://") {
			m3u8 := q.IsM3U8 || strings.Contains(strings.ToLower(u), ".m3u8")
			return u, 0, m3u8, true
		}
	}

	return "", -1, false, false
}

// buildNasProxyFallbackHeaders 构造飞牛 NAS /media/range 中转回退请求头：
// 对齐 Zerk-Play / FlyNarwhal，完整携带 NAS 鉴权 + X-Wp-Header（原样 stream.header JSON）。
func buildNasProxyFallbackHeaders(baseReq *http.Request, params *PlayVideoParams, rawHeaderJSON string) map[string]string {
	headers := utils.PassthroughHeaders(baseReq)
	headers["Authorization"] = params.Token
	if strings.TrimSpace(params.Cookie) != "" {
		headers["Cookie"] = strings.TrimRight(strings.TrimSpace(params.Cookie), "; ") + "; mode=relay"
	} else {
		headers["Cookie"] = "mode=relay"
	}
	if strings.TrimSpace(rawHeaderJSON) != "" && strings.TrimSpace(rawHeaderJSON) != "{}" {
		headers["X-Wp-Header"] = strings.TrimSpace(rawHeaderJSON)
	}
	return headers
}

// ResolveFnosPlayRoute 按 Zerk-Play 路由矩阵 + AniBox 增强项决策桌面端代理目标与传输方式：
//   - STRM (9001) / 阿里 (2) / 123 (5) / 115 非 m3u8 (3 && !isM3U8)：直连原始外链，不附带飞牛凭据；
//   - 115 m3u8 (3 && isM3U8)：改写经飞牛 /v/api/v1/wp/m3u8?originalUrl=... 代理（携带 NAS 鉴权 + providerHeaders）；
//   - 夸克 (4 && !isM3U8) / 百度 (1 && !isM3U8)：启用 10MiB×3 并发边下边吐滑窗（带 16 字节容器魔数自检）；
//   - 本地文件或强制 UseNasLocal=1：走飞牛 NAS /v/api/v1/media/range/{mediaGuid}。
func ResolveFnosPlayRoute(
	baseReq *http.Request,
	fnApi *fnapi.ApiService,
	params *PlayVideoParams,
	targetMediaGuid string,
	streamData fnapi.StreamResponse,
) FnosPlayRoute {
	cloudInfo := ParseCloudInfo(streamData)
	rawHeaderJSON := streamData.Header.RawJSON()
	nasBaseURL := fnApi.GetVideoURL(targetMediaGuid)

	if cloudInfo == nil || params.UseNasLocal == 1 {
		qIdx := -1
		if cloudInfo != nil && cloudInfo.QualityIndex >= 0 {
			qIdx = cloudInfo.QualityIndex
		}
		target := nasBaseURL
		if qIdx >= 0 && cloudInfo != nil && cloudInfo.CloudType != 0 {
			target = fnApi.GetVideoURLWithQualityIndex(targetMediaGuid, qIdx)
		}
		return FnosPlayRoute{
			TargetURL:            target,
			Headers:              buildNasProxyFallbackHeaders(baseReq, params, rawHeaderJSON),
			SkipVerify:           params.SkipVerify == 1,
			PreserveCloudHeaders: false,
			TransportKind:        "nas",
			IsCloudDirect:        false,
			QualityIndex:         qIdx,
			RawHeaderJSON:        rawHeaderJSON,
		}
	}

	directHeaders := buildCloudDirectHeaders(baseReq, cloudInfo, streamData)
	// 115 m3u8：对齐 Zerk-Play / 飞牛官方，走 /v/api/v1/wp/m3u8?originalUrl=<encoded> 代理以重写切片地址
	if cloudInfo.CloudType == Cloud115Pan && cloudInfo.IsM3U8 {
		wpURL := fnApi.BuildWpM3U8URL(cloudInfo.DownloadURL, -1)
		merged := buildNasProxyFallbackHeaders(baseReq, params, rawHeaderJSON)
		for k, v := range directHeaders {
			lk := strings.ToLower(strings.TrimSpace(k))
			if lk == "authorization" || lk == "cookie" {
				continue
			}
			if v != "" {
				merged[k] = v
			}
		}
		return FnosPlayRoute{
			TargetURL:            wpURL,
			Headers:              merged,
			SkipVerify:           params.SkipVerify == 1,
			PreserveCloudHeaders: false,
			TransportKind:        "nas-m3u8",
			IsCloudDirect:        true,
			QualityIndex:         cloudInfo.QualityIndex,
			RawHeaderJSON:        rawHeaderJSON,
			CloudType:            cloudInfo.CloudType,
			IsM3U8:               true,
		}
	}

	// 检测是否为内网自签地址（如内网 OpenList STRM）：内网保留 skipVerify，公网云厂商保持校验证书
	skipVerify := false
	if parsed, err := url.Parse(cloudInfo.DownloadURL); err == nil {
		host := strings.ToLower(parsed.Hostname())
		if host == "localhost" || strings.HasPrefix(host, "127.") ||
			strings.HasPrefix(host, "10.") || strings.HasPrefix(host, "192.168.") ||
			strings.HasPrefix(host, "172.") || strings.HasSuffix(host, ".local") || strings.HasSuffix(host, ".lan") {
			skipVerify = params.SkipVerify == 1
		}
	}

	chunkProvider := ""
	transport := "cdn"
	if !cloudInfo.IsM3U8 {
		if cloudInfo.CloudType == QuarkPan || looksLikeQuarkURL(cloudInfo.DownloadURL) {
			chunkProvider = "quark"
			transport = "cdn+proxy"
		} else if cloudInfo.CloudType == BaiduPan || looksLikeBaiduURL(cloudInfo.DownloadURL) {
			chunkProvider = "baidu"
			transport = "cdn+proxy"
		}
	}

	return FnosPlayRoute{
		TargetURL:            cloudInfo.DownloadURL,
		Headers:              directHeaders,
		SkipVerify:           skipVerify,
		PreserveCloudHeaders: true,
		TransportKind:        transport,
		UseChunkedProvider:   chunkProvider,
		IsCloudDirect:        true,
		QualityIndex:         cloudInfo.QualityIndex,
		RawHeaderJSON:        rawHeaderJSON,
		CloudType:            cloudInfo.CloudType,
		IsM3U8:               cloudInfo.IsM3U8,
	}
}
