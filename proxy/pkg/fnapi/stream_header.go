package fnapi

import (
	"encoding/json"
	"fmt"
	"net/url"
	"strconv"
	"strings"
)

// UnmarshalJSON 解析飞牛 /v/api/v1/stream 下发的 header 对象，同时保留完整原始 JSON 与扩展字段，
// 供回退飞牛 NAS /v/api/v1/media/range 时通过 X-Wp-Header 原样透传。
func (h *Header) UnmarshalJSON(data []byte) error {
	trimmed := strings.TrimSpace(string(data))
	if trimmed == "" || trimmed == "null" {
		return nil
	}
	type alias Header
	var a alias
	if err := json.Unmarshal(data, &a); err != nil {
		return err
	}
	*h = Header(a)
	h.rawJSON = append([]byte(nil), data...)
	var rawMap map[string]any
	if json.Unmarshal(data, &rawMap) == nil && len(rawMap) > 0 {
		extra := make(map[string][]string, len(rawMap))
		for k, v := range rawMap {
			switch tv := v.(type) {
			case []any:
				vals := make([]string, 0, len(tv))
				for _, item := range tv {
					if s, ok := item.(string); ok && strings.TrimSpace(s) != "" {
						vals = append(vals, strings.TrimSpace(s))
					}
				}
				if len(vals) > 0 {
					extra[k] = vals
				}
			case string:
				if s := strings.TrimSpace(tv); s != "" {
					extra[k] = []string{s}
				}
			}
		}
		if len(extra) > 0 {
			h.Extra = extra
		}
	}
	return nil
}

// RawJSON 返回飞牛 /v/api/v1/stream 下发的原始 header JSON 串（为空或 {} 返回 ""）。
func (h Header) RawJSON() string {
	if s := strings.TrimSpace(string(h.rawJSON)); s != "" && s != "null" && s != "{}" {
		return s
	}
	if len(h.UserAgent) == 0 && len(h.Cookie) == 0 && len(h.Referer) == 0 && len(h.Origin) == 0 && len(h.Extra) == 0 {
		return ""
	}
	b, err := json.Marshal(h)
	if err != nil {
		return ""
	}
	s := strings.TrimSpace(string(b))
	if s == "{}" || s == "null" {
		return ""
	}
	return s
}

// GetVideoURLWithQualityIndex 构造带 direct_link_quality_index 的飞牛 NAS media/range 中转地址（对齐 Zerk-Play / 飞牛官方 Web）。
func (s *ApiService) GetVideoURLWithQualityIndex(mediaGUID string, qualityIndex int) string {
	base := s.GetVideoURL(mediaGUID)
	if qualityIndex < 0 {
		return base
	}
	return fmt.Sprintf("%s?direct_link_quality_index=%d", base, qualityIndex)
}

// BuildWpM3U8URL 构造飞牛 /v/api/v1/wp/m3u8 代理地址（用于 115 网盘 m3u8 切片重写，对齐 Zerk-Play）。
func (s *ApiService) BuildWpM3U8URL(qualityURL string, audioTrackIndex int) string {
	trimmed := strings.TrimSpace(qualityURL)
	if audioTrackIndex >= 0 {
		if parsed, err := url.Parse(trimmed); err == nil {
			q := parsed.Query()
			q.Set("audio_track", strconv.Itoa(audioTrackIndex))
			parsed.RawQuery = q.Encode()
			trimmed = parsed.String()
		}
	}
	return fmt.Sprintf("%s/v/api/v1/wp/m3u8?originalUrl=%s", strings.TrimRight(s.baseURL, "/"), url.QueryEscape(trimmed))
}
