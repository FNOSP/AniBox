// media_versions.go —— [fpk-webapp] 1:1 对齐桌面端 src-tauri/src/lib.rs::get_media_versions，
// 将飞牛 /v/api/v1/stream/list/{guid} + /v/api/v1/play/info 组装为详情页 PolarisSpecs /
// PolarisVersions 所需的 { versions, selected_media_guid, specs } 完整结构。
package bridge

import (
	"path/filepath"
	"strconv"
	"strings"
)

func mvStr(m map[string]any, keys ...string) string {
	for _, k := range keys {
		if v, ok := m[k]; ok && v != nil {
			if s, ok2 := v.(string); ok2 {
				if t := strings.TrimSpace(s); t != "" {
					return t
				}
			}
		}
	}
	return ""
}

func mvInt64(m map[string]any, keys ...string) int64 {
	for _, k := range keys {
		v, ok := m[k]
		if !ok || v == nil {
			continue
		}
		switch t := v.(type) {
		case float64:
			if t != 0 {
				return int64(t)
			}
		case int64:
			if t != 0 {
				return t
			}
		case int:
			if t != 0 {
				return int64(t)
			}
		case string:
			s := strings.TrimSpace(t)
			if s == "" {
				continue
			}
			if n, err := strconv.ParseInt(s, 10, 64); err == nil && n != 0 {
				return n
			}
			if f, err := strconv.ParseFloat(s, 64); err == nil && f != 0 {
				return int64(f)
			}
		}
	}
	return 0
}

func mvFloat64(m map[string]any, k string) float64 {
	v, ok := m[k]
	if !ok || v == nil {
		return 0
	}
	switch t := v.(type) {
	case float64:
		return t
	case int64:
		return float64(t)
	case int:
		return float64(t)
	case string:
		s := strings.TrimSpace(t)
		if strings.Contains(s, "/") {
			parts := strings.SplitN(s, "/", 2)
			n, err1 := strconv.ParseFloat(strings.TrimSpace(parts[0]), 64)
			d, err2 := strconv.ParseFloat(strings.TrimSpace(parts[1]), 64)
			if err1 == nil && err2 == nil && d > 0 {
				return n / d
			}
		}
		if f, err := strconv.ParseFloat(s, 64); err == nil {
			return f
		}
	case map[string]any:
		n := jsNum(t["fps_num"])
		d := jsNum(t["fps_den"])
		if n > 0 && d > 0 {
			return n / d
		}
	}
	return 0
}

func (b *Bridge) handleGetMediaVersions(
	guid string,
	fnGet func(string) (map[string]any, error),
	fnPost func(string, any) (map[string]any, error),
) (map[string]any, error) {
	raw, err := fnGet("/v/api/v1/stream/list/" + guid)
	if err != nil {
		return nil, err
	}
	data := raw
	if d, ok := raw["data"].(map[string]any); ok && d != nil {
		data = d
	}

	type fileMeta struct {
		name string
		size int64
		path string
		bps  int64
		dur  int64
		ext  string
	}
	filesByGuid := map[string]fileMeta{}
	firstContainer := ""
	if files, ok := data["files"].([]any); ok {
		for _, el := range files {
			f, ok := el.(map[string]any)
			if !ok {
				continue
			}
			g := mvStr(f, "guid", "media_guid")
			fpath := mvStr(f, "path", "file_path", "filepath", "full_path", "dir_path", "dir")
			fname := mvStr(f, "file_name", "name")
			if fname == "" && fpath != "" {
				fname = filepath.Base(strings.ReplaceAll(fpath, "\\", "/"))
			}
			fsize := mvInt64(f, "file_size", "size", "bytes", "fsize", "fileSize")
			fbps := mvInt64(f, "bitrate", "bps", "bit_rate")
			fdur := mvInt64(f, "duration")
			fext := strings.ToUpper(mvStr(f, "container", "format", "ext"))
			if fext == "" && fname != "" {
				if idx := strings.LastIndex(fname, "."); idx >= 0 && idx < len(fname)-1 {
					e := strings.ToUpper(strings.TrimSpace(fname[idx+1:]))
					if len(e) > 0 && len(e) <= 5 {
						fext = e
					}
				}
			}
			if firstContainer == "" && fext != "" {
				firstContainer = fext
			}
			if g != "" {
				filesByGuid[g] = fileMeta{name: fname, size: fsize, path: fpath, bps: fbps, dur: fdur, ext: fext}
			}
		}
	}

	versions := []map[string]any{}
	if streams, ok := data["video_streams"].([]any); ok {
		for _, el := range streams {
			s, ok := el.(map[string]any)
			if !ok {
				continue
			}
			mg := mvStr(s, "media_guid", "guid")
			if mg == "" {
				continue
			}
			fm := filesByGuid[mg]
			bps := mvInt64(s, "bps", "bit_rate", "bitrate")
			if bps == 0 {
				bps = fm.bps
			}
			dur := mvInt64(s, "duration")
			if dur == 0 {
				dur = fm.dur
			}
			bitDepth := mvInt64(s, "bit_depth", "bits_per_raw_sample")
			isBluray, _ := s["is_bluray"].(bool)
			fr := mvFloat64(s, "frame_rate")
			if fr == 0 {
				fr = mvFloat64(s, "avg_frame_rate")
			}
			if fr == 0 {
				fr = mvFloat64(s, "r_frame_rate")
			}
			versions = append(versions, map[string]any{
				"media_guid":       mg,
				"file_name":        fm.name,
				"file_size":        fm.size,
				"file_path":        fm.path,
				"title":            mvStr(s, "title"),
				"resolution_type":  mvStr(s, "resolution_type", "resolution"),
				"color_range_type": mvStr(s, "color_range_type", "video_range"),
				"codec_name":       mvStr(s, "codec_name", "codec"),
				"codec_type":       mvStr(s, "codec_type"),
				"width":            mvInt64(s, "width"),
				"height":           mvInt64(s, "height"),
				"bit_depth":        bitDepth,
				"dv_profile":       mvInt64(s, "dv_profile"),
				"bps":              bps,
				"duration":         dur,
				"is_bluray":        isBluray,
				"is_not_exist":     mvInt64(s, "ext1") == -1,
				"profile":          mvStr(s, "profile"),
				"color_primaries":  mvStr(s, "color_primaries"),
				"color_space":      mvStr(s, "color_space"),
				"color_transfer":   mvStr(s, "color_transfer"),
				"color_range":      mvStr(s, "color_range"),
				"frame_rate":       fr,
			})
		}
	}

	selectedMediaGuid := ""
	selectedAudioGuid := ""
	if pRaw, perr := fnPost("/v/api/v1/play/info", map[string]any{"item_guid": guid}); perr == nil && pRaw != nil {
		pData := pRaw
		if d, ok := pRaw["data"].(map[string]any); ok && d != nil {
			pData = d
		}
		selectedMediaGuid = mvStr(pData, "media_guid")
		selectedAudioGuid = mvStr(pData, "audio_guid")
	}

	audioStreams := []map[string]any{}
	if arr, ok := data["audio_streams"].([]any); ok {
		for _, el := range arr {
			a, ok := el.(map[string]any)
			if !ok {
				continue
			}
			audioStreams = append(audioStreams, map[string]any{
				"guid":           mvStr(a, "guid"),
				"media_guid":     mvStr(a, "media_guid"),
				"codec_name":     mvStr(a, "codec_name", "codec"),
				"language":       mvStr(a, "language"),
				"title":          mvStr(a, "title"),
				"channels":       mvInt64(a, "channels"),
				"channel_layout": mvStr(a, "channel_layout"),
				"bit_rate":       mvInt64(a, "bit_rate", "bps", "bitrate"),
				"sample_rate":    mvInt64(a, "sample_rate"),
				"is_default":     mvInt64(a, "is_default"),
			})
		}
	}

	subCount := 0
	if arr, ok := data["subtitle_streams"].([]any); ok {
		subCount = len(arr)
	}

	return map[string]any{
		"versions":            versions,
		"selected_media_guid": selectedMediaGuid,
		"specs": map[string]any{
			"container":           firstContainer,
			"subtitle_count":      subCount,
			"selected_audio_guid": selectedAudioGuid,
			"audio_streams":       audioStreams,
		},
	}, nil
}
