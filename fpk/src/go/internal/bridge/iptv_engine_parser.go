// Package bridge —— iptv_engine_parser.go：多格式直播源解析、频道智能归一、分组编排与 M3U/TXT 导出。
//
// 支持格式：
//   - 标准 #EXTM3U / #EXTINF（完整解析 tvg-id、tvg-name、tvg-logo、group-title、catchup、x-tvg-url、#EXTVLCOPT）
//   - TVBox / DIYP TXT 频道表（分组,#genre# + 频道,URL#备线$备注，兼容全角逗号）
//   - JSON 直播源（分组数组或扁平频道数组）
//   - 单路 HLS 播放列表兜底
//   - 管道符内联请求头：https://host/live.m3u8|User-Agent=...&Referer=...
package bridge

import (
	"encoding/json"
	"fmt"
	"net"
	"net/url"
	"regexp"
	"sort"
	"strconv"
	"strings"
)

// parsedRawChannel 单个上游源解析出的原始频道条目。
type parsedRawChannel struct {
	Name      string
	Group     string
	Logo      string
	TvgID     string
	TvgName   string
	Catchup   string
	Kind      string // "tv" | "radio"
	URLs      []string
	UserAgent string
	Referer   string
}

// parsedPlaylistResult 单个订阅源的解析输出。
type parsedPlaylistResult struct {
	Channels []parsedRawChannel
	EPGUrls  []string
	Format   string
}

var (
	reAttrPair   = regexp.MustCompile(`([A-Za-z0-9_-]+)\s*=\s*"([^"]*)"`)
	reCCTVPrefix = regexp.MustCompile(`(?i)^cctv[\s\-_]*(\d+)(\+)?`)
	reRadioWord  = regexp.MustCompile(`(?i)(^fm\s*\d|[\s\-_]fm\d|广播|电台|之声|radio)`)
)

// splitIptvURLAndHeaders 剥离 `url$备注` 与 `url|User-Agent=...&Referer=...`。
func splitIptvURLAndHeaders(raw string) (cleanURL, ua, referer string) {
	s := strings.TrimSpace(strings.TrimPrefix(raw, "\ufeff"))
	if idx := strings.Index(s, "|"); idx >= 0 {
		after := s[idx+1:]
		s = strings.TrimSpace(s[:idx])
		for _, pair := range strings.Split(after, "&") {
			pair = strings.TrimSpace(pair)
			if pair == "" {
				continue
			}
			k, v, ok := strings.Cut(pair, "=")
			if !ok {
				continue
			}
			val := strings.TrimSpace(v)
			if val == "" {
				continue
			}
			switch strings.ToLower(strings.TrimSpace(k)) {
			case "user-agent", "ua", "http-user-agent":
				ua = val
			case "referer", "referrer", "http-referer", "http-referrer":
				referer = val
			}
		}
	}
	if idx := strings.Index(s, "$"); idx >= 0 {
		cand := strings.TrimSpace(s[:idx])
		if isIptvStreamURL(cand) {
			s = cand
		}
	}
	return s, ua, referer
}

func isIptvStreamURL(s string) bool {
	ls := strings.ToLower(strings.TrimSpace(s))
	return strings.HasPrefix(ls, "http://") ||
		strings.HasPrefix(ls, "https://") ||
		strings.HasPrefix(ls, "rtmp://") ||
		strings.HasPrefix(ls, "rtsp://")
}

// isIPv6StreamURL 判断直播地址主机是否为 IPv6 字面量。
func isIPv6StreamURL(raw string) bool {
	u, err := url.Parse(strings.TrimSpace(raw))
	if err != nil || u == nil {
		return false
	}
	host := strings.Trim(u.Hostname(), "[]")
	if host == "" {
		return false
	}
	ip := net.ParseIP(host)
	return ip != nil && ip.To4() == nil
}

// parseIptvPlaylist 智能识别并解析 M3U / TXT / JSON / 单路 HLS。
func parseIptvPlaylist(rawText string, src IptvSourceItem) parsedPlaylistResult {
	text := strings.TrimPrefix(rawText, "\ufeff")
	trimmed := strings.TrimSpace(text)
	if trimmed == "" {
		return parsedPlaylistResult{}
	}

	// 1. JSON 直播源
	if src.Format == "json" || strings.HasPrefix(trimmed, "{") || strings.HasPrefix(trimmed, "[") {
		if res := parseIptvJSON(trimmed, src); len(res.Channels) > 0 {
			return res
		}
	}

	// 2. 标准 M3U（含 #EXTINF）
	if src.Format == "m3u" || strings.Contains(text, "#EXTINF") {
		if res := parseIptvM3UFull(text, src); len(res.Channels) > 0 {
			return res
		}
	}

	// 3. TVBox / DIYP TXT（#genre# 或 频道,URL 行）
	if res := parseIptvTXT(text, src); len(res.Channels) > 0 {
		return res
	}

	// 4. 单路 HLS 播放列表兜底
	if strings.Contains(text, "#EXTM3U") && strings.Contains(text, "#EXT-X-") {
		name := strings.TrimSpace(src.Name)
		if name == "" {
			name = "直播频道"
		}
		return parsedPlaylistResult{
			Format: "hls",
			Channels: []parsedRawChannel{{
				Name:      name,
				Group:     defaultIptvGroup(src.Kind),
				Kind:      detectIptvKind(src.Kind, "", name),
				URLs:      []string{src.URL},
				UserAgent: src.UserAgent,
				Referer:   src.Referer,
			}},
		}
	}

	return parsedPlaylistResult{}
}

func defaultIptvGroup(kind string) string {
	if kind == "radio" {
		return "FM 广播电台"
	}
	return "综合频道"
}

func detectIptvKind(sourceKind, group, name string) string {
	if sourceKind == "radio" {
		return "radio"
	}
	if reRadioWord.MatchString(group) || reRadioWord.MatchString(name) {
		return "radio"
	}
	return "tv"
}

func parseIptvM3UFull(text string, src IptvSourceItem) parsedPlaylistResult {
	res := parsedPlaylistResult{Format: "m3u"}
	epgSeen := make(map[string]bool)
	addEPG := func(raw string) {
		for _, seg := range strings.Split(raw, ",") {
			u := strings.TrimSpace(seg)
			if (strings.HasPrefix(u, "http://") || strings.HasPrefix(u, "https://")) && !epgSeen[u] {
				epgSeen[u] = true
				res.EPGUrls = append(res.EPGUrls, u)
			}
		}
	}

	var cur parsedRawChannel
	haveExtInf := false
	var vlcUA, vlcRef string

	lines := strings.Split(strings.ReplaceAll(text, "\r\n", "\n"), "\n")
	for _, rawLine := range lines {
		line := strings.TrimSpace(rawLine)
		if line == "" {
			continue
		}
		if strings.HasPrefix(line, "#EXTM3U") {
			for _, m := range reAttrPair.FindAllStringSubmatch(line, -1) {
				k := strings.ToLower(m[1])
				if k == "x-tvg-url" || k == "url-tvg" {
					addEPG(m[2])
				}
			}
			continue
		}
		if strings.HasPrefix(line, "#EXTINF") {
			haveExtInf = true
			vlcUA, vlcRef = "", ""
			attrs := line
			name := ""
			if idx := strings.LastIndex(line, ","); idx >= 0 {
				attrs = line[:idx]
				name = strings.TrimSpace(line[idx+1:])
			}
			attrMap := map[string]string{}
			for _, m := range reAttrPair.FindAllStringSubmatch(attrs, -1) {
				attrMap[strings.ToLower(m[1])] = strings.TrimSpace(m[2])
			}
			tvgName := attrMap["tvg-name"]
			if name == "" {
				name = tvgName
			}
			group := attrMap["group-title"]
			if group == "" {
				group = defaultIptvGroup(src.Kind)
			}
			if strings.EqualFold(attrMap["radio"], "true") {
				cur.Kind = "radio"
			} else {
				cur.Kind = detectIptvKind(src.Kind, group, name)
			}
			cur.Name = name
			cur.Group = group
			cur.Logo = attrMap["tvg-logo"]
			cur.TvgID = attrMap["tvg-id"]
			cur.TvgName = tvgName
			cur.Catchup = attrMap["catchup"]
			cur.URLs = nil
			cur.UserAgent = ""
			cur.Referer = ""
			continue
		}
		if strings.HasPrefix(line, "#EXTVLCOPT:") {
			rest := strings.TrimPrefix(line, "#EXTVLCOPT:")
			if k, v, ok := strings.Cut(rest, "="); ok {
				val := strings.TrimSpace(v)
				switch strings.ToLower(strings.TrimSpace(k)) {
				case "http-user-agent", "user-agent":
					vlcUA = val
				case "http-referrer", "http-referer", "referer", "referrer":
					vlcRef = val
				}
			}
			continue
		}
		if strings.HasPrefix(line, "#") {
			continue
		}
		if !haveExtInf {
			continue
		}
		haveExtInf = false

		if isAdOrMetaChannel(cur.Group, cur.Name, cur.TvgID) {
			continue
		}

		cleanURL, inlineUA, inlineRef := splitIptvURLAndHeaders(line)
		if !isIptvStreamURL(cleanURL) {
			continue
		}
		cur.URLs = []string{cleanURL}
		cur.UserAgent = iptvFirstNonEmpty(inlineUA, vlcUA, src.UserAgent)
		cur.Referer = iptvFirstNonEmpty(inlineRef, vlcRef, src.Referer)
		if src.GroupPrefix != "" {
			cur.Group = src.GroupPrefix + cur.Group
		}
		res.Channels = append(res.Channels, cur)
	}
	return res
}

func parseIptvTXT(text string, src IptvSourceItem) parsedPlaylistResult {
	res := parsedPlaylistResult{Format: "txt"}
	curGroup := defaultIptvGroup(src.Kind)

	lines := strings.Split(strings.ReplaceAll(text, "\r\n", "\n"), "\n")
	for _, rawLine := range lines {
		line := strings.TrimSpace(rawLine)
		if line == "" || strings.HasPrefix(line, "#") || strings.HasPrefix(line, "//") {
			continue
		}
		// 统一全角逗号
		normLine := strings.ReplaceAll(line, "，", ",")
		left, right, ok := strings.Cut(normLine, ",")
		if !ok {
			continue
		}
		left = strings.TrimSpace(left)
		right = strings.TrimSpace(right)
		if strings.EqualFold(right, "#genre#") {
			if left != "" {
				curGroup = left
			}
			continue
		}
		if left == "" || right == "" {
			continue
		}
		if isAdOrMetaChannel(curGroup, left, "") {
			continue
		}
		var urls []string
		var ua, ref string
		for _, part := range strings.Split(right, "#") {
			cleanURL, iUA, iRef := splitIptvURLAndHeaders(part)
			if !isIptvStreamURL(cleanURL) {
				continue
			}
			urls = append(urls, cleanURL)
			if ua == "" && iUA != "" {
				ua = iUA
			}
			if ref == "" && iRef != "" {
				ref = iRef
			}
		}
		if len(urls) == 0 {
			continue
		}
		group := curGroup
		if src.GroupPrefix != "" {
			group = src.GroupPrefix + group
		}
		res.Channels = append(res.Channels, parsedRawChannel{
			Name:      left,
			Group:     group,
			Kind:      detectIptvKind(src.Kind, group, left),
			URLs:      urls,
			UserAgent: iptvFirstNonEmpty(ua, src.UserAgent),
			Referer:   iptvFirstNonEmpty(ref, src.Referer),
		})
	}
	return res
}

func parseIptvJSON(text string, src IptvSourceItem) parsedPlaylistResult {
	res := parsedPlaylistResult{Format: "json"}
	var anyVal any
	if err := json.Unmarshal([]byte(text), &anyVal); err != nil {
		return res
	}
	var walk func(v any, curGroup string)
	walk = func(v any, curGroup string) {
		switch tv := v.(type) {
		case []any:
			for _, item := range tv {
				walk(item, curGroup)
			}
		case map[string]any:
			// 分组对象：{name, channels: [...]}
			if chs, ok := tv["channels"].([]any); ok {
				g := strings.TrimSpace(strOf(tv["name"]))
				if g == "" {
					g = curGroup
				}
				walk(chs, g)
				return
			}
			if groups, ok := tv["groups"].([]any); ok {
				walk(groups, curGroup)
				return
			}
			// 单频道对象：{name, url / urls}
			name := strings.TrimSpace(strOf(tv["name"]))
			if name == "" {
				name = strings.TrimSpace(strOf(tv["title"]))
			}
			if name == "" {
				return
			}
			var urls []string
			if u := strings.TrimSpace(strOf(tv["url"])); u != "" {
				clean, _, _ := splitIptvURLAndHeaders(u)
				if isIptvStreamURL(clean) {
					urls = append(urls, clean)
				}
			}
			if arr, ok := tv["urls"].([]any); ok {
				for _, x := range arr {
					clean, _, _ := splitIptvURLAndHeaders(strOf(x))
					if isIptvStreamURL(clean) {
						urls = append(urls, clean)
					}
				}
			}
			if len(urls) == 0 {
				return
			}
			group := strings.TrimSpace(strOf(tv["group"]))
			if group == "" {
				group = curGroup
			}
			if group == "" {
				group = defaultIptvGroup(src.Kind)
			}
			if isAdOrMetaChannel(group, name, "") {
				return
			}
			if src.GroupPrefix != "" {
				group = src.GroupPrefix + group
			}
			res.Channels = append(res.Channels, parsedRawChannel{
				Name:      name,
				Group:     group,
				Logo:      strings.TrimSpace(strOf(tv["logo"])),
				Kind:      detectIptvKind(src.Kind, group, name),
				URLs:      urls,
				UserAgent: iptvFirstNonEmpty(strings.TrimSpace(strOf(tv["ua"])), src.UserAgent),
				Referer:   iptvFirstNonEmpty(strings.TrimSpace(strOf(tv["referer"])), src.Referer),
			})
		}
	}
	walk(anyVal, defaultIptvGroup(src.Kind))
	return res
}

func isAdOrMetaChannel(group, name, tvgID string) bool {
	g := strings.TrimSpace(group)
	n := strings.TrimSpace(name)
	if g == "更新时间" || g == "公告" || strings.Contains(g, "更新日期") {
		return true
	}
	if n == "" || strings.Contains(n, "支持作者") || strings.Contains(n, "免费更新") || strings.EqualFold(tvgID, "izbds") {
		return true
	}
	return false
}

func iptvFirstNonEmpty(vals ...string) string {
	for _, v := range vals {
		if t := strings.TrimSpace(v); t != "" {
			return t
		}
	}
	return ""
}

// canonicalIptvGroup 统一常见中文分组别名，避免「央视」「央视频道」「CCTV」各自成组。
func canonicalIptvGroup(group, name, kind string) string {
	g := strings.TrimSpace(group)
	if kind == "radio" {
		if g == "" || g == "其他" || g == "综合频道" {
			return "FM 广播电台"
		}
		if strings.Contains(strings.ToLower(g), "radio") || strings.Contains(g, "广播") || strings.Contains(g, "电台") || strings.Contains(strings.ToUpper(g), "FM") {
			return "FM 广播电台"
		}
	}
	low := strings.ToLower(g)
	switch {
	case g == "" || g == "未分组":
		return "综合频道"
	case low == "cctv" || g == "央视" || g == "央视频道" || strings.Contains(g, "中央电视台"):
		return "央视频道"
	case g == "卫视" || g == "卫视频道" || g == "省级卫视":
		return "卫视频道"
	case strings.Contains(g, "港澳") || strings.Contains(g, "港台") || g == "香港" || g == "台湾" || g == "澳门":
		return "港澳台"
	case strings.Contains(g, "体育") || strings.Contains(low, "sport") || strings.Contains(low, "fifa"):
		return "体育频道"
	case strings.Contains(g, "电影") || strings.Contains(g, "影视") || strings.Contains(g, "剧场") || strings.Contains(g, "动漫") || strings.Contains(g, "少儿"):
		return g
	case strings.Contains(g, "地方") || strings.Contains(g, "省市"):
		return "地方频道"
	case strings.Contains(g, "4k") || strings.Contains(g, "4K") || strings.Contains(low, "uhd"):
		return "4K 超高清"
	default:
		return g
	}
}

// normalizeIptvChannelKey 生成频道智能归一键（处理 CCTV1/CCTV-1综合/CCTV-1 HD 等同台异名）。
func normalizeIptvChannelKey(name string, smartMerge bool) string {
	s := strings.TrimSpace(name)
	if !smartMerge {
		return strings.ToLower(s)
	}
	// 1. 央视数字频道精准归一：CCTV-1 综合 / CCTV1 HD / CCTV-5+ 体育赛事 → cctv1 / cctv5+
	if m := reCCTVPrefix.FindStringSubmatch(s); len(m) >= 3 {
		num, _ := strconv.Atoi(m[1])
		return fmt.Sprintf("cctv%d%s", num, m[2])
	}
	// 2. 去掉常见画质/线路修饰后缀再归一化
	s = strings.ToLower(s)
	for _, token := range []string{
		"超高清", "超清", "高清", "标清", "蓝光", "高码", "极速", "备用", "主线", "线路",
		"4k", "8k", "uhd", "fhd", "hd", "sd", "hevc", "h265", "h.265", "50fps", "60fps", "ipv6", "ipv4",
	} {
		s = strings.ReplaceAll(s, token, "")
	}
	var b strings.Builder
	for _, r := range s {
		if r >= 0x1F300 && r <= 0x1FAFF || r >= 0x2600 && r <= 0x27BF {
			continue
		}
		if r == ' ' || r == '-' || r == '_' || r == '[' || r == ']' || r == '(' || r == ')' || r == '（' || r == '）' || r == '·' || r == '.' {
			continue
		}
		b.WriteRune(r)
	}
	out := b.String()
	if out == "" {
		return strings.ToLower(strings.TrimSpace(name))
	}
	return out
}

// matchesIptvKeywords 检查频道名与分组是否满足包含/排除关键字过滤。
func matchesIptvKeywords(group, name string, includes, excludes []string) bool {
	hay := strings.ToLower(group + " " + name)
	for _, ex := range excludes {
		k := strings.ToLower(strings.TrimSpace(ex))
		if k != "" && strings.Contains(hay, k) {
			return false
		}
	}
	if len(includes) == 0 {
		return true
	}
	for _, inc := range includes {
		k := strings.ToLower(strings.TrimSpace(inc))
		if k != "" && strings.Contains(hay, k) {
			return true
		}
	}
	return false
}

// sortIptvGroups 按用户置顶分组 + 默认优先序排列分组。
func sortIptvGroups(groups []IptvGroupSnapshot, pinned []string) {
	pinIdx := make(map[string]int, len(pinned))
	for i, g := range pinned {
		pinIdx[strings.ToLower(strings.TrimSpace(g))] = i
	}
	defaultOrder := map[string]int{
		"央视频道":    100,
		"卫视频道":    101,
		"4K 超高清":  102,
		"体育频道":    103,
		"港澳台":     104,
		"电影频道":    105,
		"地方频道":    106,
		"FM 广播电台": 107,
	}
	rankOf := func(name string) int {
		if idx, ok := pinIdx[strings.ToLower(strings.TrimSpace(name))]; ok {
			return idx
		}
		if idx, ok := defaultOrder[name]; ok {
			return idx
		}
		return 500
	}
	sort.SliceStable(groups, func(i, j int) bool {
		ri, rj := rankOf(groups[i].Name), rankOf(groups[j].Name)
		if ri != rj {
			return ri < rj
		}
		return groups[i].Name < groups[j].Name
	})
}

// buildIptvStreamExportURL 生成单条线路对外输出的 URL（直连或经 NAS 代理中转）。
func buildIptvStreamExportURL(baseURL, token string, chID string, lineIdx int, line IptvStreamLine, relay bool) string {
	if !relay || baseURL == "" {
		return line.URL
	}
	base := strings.TrimRight(baseURL, "/")
	q := url.Values{}
	q.Set("id", chID)
	q.Set("line", strconv.Itoa(lineIdx))
	if token != "" {
		q.Set("token", token)
	}
	return base + "/iptv/relay?" + q.Encode()
}

// renderIptvM3U 将快照导出为标准 #EXTM3U 播放列表（兼容 TiviMate / APTV / PotPlayer / Kodi / AniBox）。
func renderIptvM3U(snap *IptvEngineSnapshot, baseURL, token string, relay bool, ipFilter, groupFilter, kindFilter string) string {
	var b strings.Builder
	b.WriteString("#EXTM3U")
	if baseURL != "" {
		epgURL := strings.TrimRight(baseURL, "/") + "/iptv/epg.xml"
		if token != "" {
			epgURL += "?token=" + url.QueryEscape(token)
		}
		b.WriteString(` x-tvg-url="` + epgURL + `"`)
	} else if snap != nil && len(snap.EPGUrls) > 0 {
		b.WriteString(` x-tvg-url="` + strings.Join(snap.EPGUrls, ",") + `"`)
	}
	b.WriteString("\n")
	if snap == nil {
		return b.String()
	}

	gf := strings.TrimSpace(groupFilter)
	kf := strings.ToLower(strings.TrimSpace(kindFilter))
	for _, g := range snap.Groups {
		if gf != "" && g.Name != gf {
			continue
		}
		for _, ch := range g.Channels {
			if kf != "" && kf != "all" && ch.Kind != kf {
				continue
			}
			for li, line := range ch.Lines {
				if ipFilter == "4" && line.IPv6 {
					continue
				}
				if ipFilter == "6" && !line.IPv6 {
					continue
				}
				tvgName := ch.TvgName
				if tvgName == "" {
					tvgName = ch.Name
				}
				b.WriteString("#EXTINF:-1")
				if ch.TvgID != "" {
					b.WriteString(fmt.Sprintf(` tvg-id="%s"`, escapeM3UAttr(ch.TvgID)))
				}
				b.WriteString(fmt.Sprintf(` tvg-name="%s"`, escapeM3UAttr(tvgName)))
				if ch.Logo != "" {
					b.WriteString(fmt.Sprintf(` tvg-logo="%s"`, escapeM3UAttr(ch.Logo)))
				}
				if ch.Kind == "radio" {
					b.WriteString(` radio="true"`)
				}
				if ch.Catchup != "" {
					b.WriteString(fmt.Sprintf(` catchup="%s"`, escapeM3UAttr(ch.Catchup)))
				}
				b.WriteString(fmt.Sprintf(` group-title="%s",%s`+"\n", escapeM3UAttr(g.Name), ch.Name))
				if !relay {
					if line.UserAgent != "" {
						b.WriteString("#EXTVLCOPT:http-user-agent=" + line.UserAgent + "\n")
					}
					if line.Referer != "" {
						b.WriteString("#EXTVLCOPT:http-referrer=" + line.Referer + "\n")
					}
				}
				b.WriteString(buildIptvStreamExportURL(baseURL, token, ch.ID, li, line, relay) + "\n")
			}
		}
	}
	return b.String()
}

// renderIptvTXT 将快照导出为 TVBox / DIYP 兼容的 #genre# 文本格式。
func renderIptvTXT(snap *IptvEngineSnapshot, baseURL, token string, relay bool, ipFilter, groupFilter, kindFilter string) string {
	if snap == nil {
		return ""
	}
	var b strings.Builder
	gf := strings.TrimSpace(groupFilter)
	kf := strings.ToLower(strings.TrimSpace(kindFilter))
	for _, g := range snap.Groups {
		if gf != "" && g.Name != gf {
			continue
		}
		var rows []string
		for _, ch := range g.Channels {
			if kf != "" && kf != "all" && ch.Kind != kf {
				continue
			}
			for li, line := range ch.Lines {
				if ipFilter == "4" && line.IPv6 {
					continue
				}
				if ipFilter == "6" && !line.IPv6 {
					continue
				}
				rows = append(rows, ch.Name+","+buildIptvStreamExportURL(baseURL, token, ch.ID, li, line, relay))
			}
		}
		if len(rows) == 0 {
			continue
		}
		b.WriteString(g.Name + ",#genre#\n")
		for _, r := range rows {
			b.WriteString(r + "\n")
		}
		b.WriteString("\n")
	}
	return b.String()
}

func escapeM3UAttr(s string) string {
	s = strings.ReplaceAll(s, `"`, `'`)
	s = strings.ReplaceAll(s, "\n", " ")
	s = strings.ReplaceAll(s, "\r", "")
	return s
}
