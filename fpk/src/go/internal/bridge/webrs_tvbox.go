// Package bridge —— webrs_tvbox.go：TVBox 配置单链接导入、苹果CMS XML 采集与 T4 远程爬虫协议。
//
// 1:1 对齐桌面 Rust tvbox.rs / tvbox_xml.rs / tvbox_t4.rs：
//   · 支持明文 JSON 与图片尾部 Base64 隐写解包、CatVod 宽松去 // 注释与尾逗号；
//   · 支持提取并导入：苹果CMS JSON（type:1）、苹果CMS XML（type:0）、T4 远程源（type:4）；
//   · drpy / csp / jar 等需桌面 WebView 沙箱或 Android 运行时的源如实统计并在预览跳过说明中展示。
package bridge

import (
	"encoding/base64"
	"encoding/json"
	"fmt"
	"html"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
)

const (
	tvboxUA             = "okhttp/3.12.0"
	tvboxMaxConfigBytes = 8 * 1024 * 1024
	t4PlayPrefix        = "t4play://"
)

func decodeBase64Flexible(s string) ([]byte, error) {
	clean := strings.Map(func(r rune) rune {
		if r == '\r' || r == '\n' || r == ' ' || r == '\t' {
			return -1
		}
		return r
	}, s)
	for len(clean)%4 != 0 {
		clean += "="
	}
	return base64.StdEncoding.DecodeString(clean)
}

func normalizeTvboxURL(raw string) (string, error) {
	s := strings.TrimSpace(raw)
	if s == "" {
		return "", fmt.Errorf("地址为空")
	}
	if !strings.Contains(s, "://") {
		s = "http://" + s
	}
	u, err := url.Parse(s)
	if err != nil {
		return "", fmt.Errorf("地址无效：%w", err)
	}
	if u.Scheme != "http" && u.Scheme != "https" {
		return "", fmt.Errorf("%s: 只支持 http/https", u.Scheme)
	}
	if u.Hostname() == "" {
		return "", fmt.Errorf("缺少主机名")
	}
	return u.String(), nil
}

func extractTvboxConfigText(raw []byte) (string, bool, error) {
	s := strings.TrimPrefix(string(raw), "\uFEFF")
	if strings.HasPrefix(strings.TrimSpace(s), "{") {
		return s, false, nil
	}
	// 图片尾部 Base64 隐写块（从后往前找第一个解码为 JSON 对象的连续 Base64 块）
	isB64 := func(c byte) bool {
		return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') ||
			c == '+' || c == '/' || c == '=' || c == '\r' || c == '\n'
	}
	var runs [][]byte
	var cur []byte
	flush := func() {
		meaningful := 0
		for _, c := range cur {
			if c != '\r' && c != '\n' {
				meaningful++
			}
		}
		if meaningful >= 64 {
			cp := append([]byte(nil), cur...)
			runs = append(runs, cp)
		}
		cur = cur[:0]
	}
	for _, c := range raw {
		if isB64(c) {
			cur = append(cur, c)
		} else {
			flush()
		}
	}
	flush()

	lastErr := "返回内容既不是 JSON，也没有找到可解码的数据块"
	for i := len(runs) - 1; i >= 0; i-- {
		dec, err := decodeBase64Flexible(string(runs[i]))
		if err != nil {
			continue
		}
		text := strings.TrimPrefix(string(dec), "\uFEFF")
		if strings.HasPrefix(strings.TrimSpace(text), "{") {
			return text, true, nil
		}
		lastErr = "解码结果不是 TVBox 配置 JSON"
	}
	return "", false, fmt.Errorf("%s", lastErr)
}

func stripTvboxJSONComments(raw string) string {
	var out strings.Builder
	out.Grow(len(raw))
	inStr := false
	esc := false
	for i := 0; i < len(raw); i++ {
		c := raw[i]
		if inStr {
			out.WriteByte(c)
			if esc {
				esc = false
			} else if c == '\\' {
				esc = true
			} else if c == '"' {
				inStr = false
			}
			continue
		}
		if c == '"' {
			inStr = true
			out.WriteByte(c)
			continue
		}
		if c == '/' && i+1 < len(raw) && raw[i+1] == '/' {
			for i < len(raw) && raw[i] != '\n' {
				i++
			}
			if i < len(raw) {
				out.WriteByte('\n')
			}
			continue
		}
		out.WriteByte(c)
	}
	return stripTvboxTrailingCommas(out.String())
}

func stripTvboxTrailingCommas(s string) string {
	var out strings.Builder
	out.Grow(len(s))
	inStr := false
	esc := false
	for i := 0; i < len(s); i++ {
		c := s[i]
		if inStr {
			out.WriteByte(c)
			if esc {
				esc = false
			} else if c == '\\' {
				esc = true
			} else if c == '"' {
				inStr = false
			}
			continue
		}
		if c == '"' {
			inStr = true
			out.WriteByte(c)
			continue
		}
		if c == ',' {
			j := i + 1
			for j < len(s) && (s[j] == ' ' || s[j] == '\t' || s[j] == '\r' || s[j] == '\n') {
				j++
			}
			if j < len(s) && (s[j] == '}' || s[j] == ']') {
				continue
			}
		}
		out.WriteByte(c)
	}
	return out.String()
}

func cleanTvboxSourceName(raw string) string {
	var b strings.Builder
	for _, r := range raw {
		if (r >= 0x1F300 && r <= 0x1FAFF) || (r >= 0x2600 && r <= 0x27BF) ||
			(r >= 0xFE00 && r <= 0xFE0F) || (r >= 0x1F000 && r <= 0x1F2FF) ||
			r == '┃' || r == '｜' || r == '|' {
			continue
		}
		b.WriteRune(r)
	}
	t := strings.TrimSpace(b.String())
	if t == "" {
		return strings.TrimSpace(raw)
	}
	return t
}

func tvboxHostOf(rawURL string) string {
	if u, err := url.Parse(rawURL); err == nil && u.Hostname() != "" {
		return u.Hostname()
	}
	return "TVBox 源"
}

func tvboxSiteName(site map[string]any, fallbackURL string) string {
	if n := strings.TrimSpace(strOf(site["name"])); n != "" {
		return cleanTvboxSourceName(n)
	}
	return tvboxHostOf(fallbackURL)
}

func tvboxSiteReferer(site map[string]any) string {
	if m, ok := site["ext"].(map[string]any); ok {
		return strings.TrimSpace(strOf(m["siteUrl"]))
	}
	return ""
}

func tvboxSiteExt(site map[string]any) string {
	switch ev := site["ext"].(type) {
	case string:
		return strings.TrimSpace(ev)
	case map[string]any:
		if len(ev) > 0 {
			raw, _ := json.Marshal(ev)
			return string(raw)
		}
	}
	return ""
}

func isTvboxMaccmsAPI(api string) bool {
	low := strings.ToLower(strings.TrimSpace(api))
	if !strings.HasPrefix(low, "http://") && !strings.HasPrefix(low, "https://") {
		return false
	}
	path := low
	if idx := strings.IndexAny(path, "?#"); idx >= 0 {
		path = path[:idx]
	}
	if !strings.Contains(path, "api.php") || strings.Contains(path, "/at/xml") {
		return false
	}
	idx := strings.Index(path, "/provide/vod")
	if idx < 0 {
		return false
	}
	after := path[idx+len("/provide/vod"):]
	return after == "" || strings.HasPrefix(after, "/")
}

func tvboxMaccmsAPIOf(site map[string]any) string {
	ty := int64(-1)
	if n, ok := site["type"].(float64); ok {
		ty = int64(n)
	}
	if ty == 0 || ty == 4 {
		return ""
	}
	if s := strings.TrimSpace(strOf(site["api"])); isTvboxMaccmsAPI(s) {
		return s
	}
	if s := strings.TrimSpace(strOf(site["ext"])); isTvboxMaccmsAPI(s) {
		return s
	}
	return ""
}

func isTvboxXMLSite(site map[string]any, api string) bool {
	low := strings.ToLower(strings.TrimSpace(api))
	if !strings.HasPrefix(low, "http://") && !strings.HasPrefix(low, "https://") {
		return false
	}
	if n, ok := site["type"].(float64); ok && int64(n) == 0 {
		return true
	}
	return strings.Contains(low, "/at/xml")
}

func (b *Bridge) webrsCmdTvboxImport(a map[string]any) (any, error) {
	normURL, err := normalizeTvboxURL(strOf(a["url"]))
	if err != nil {
		return nil, err
	}
	apply, _ := a["apply"].(bool)

	req, err := http.NewRequest(http.MethodGet, normURL, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", tvboxUA)
	resp, err := webrsHTTP().Do(req)
	if err != nil {
		return nil, fmt.Errorf("拉取 TVBox 配置失败：%w", err)
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("TVBox 配置接口返回 HTTP %d", resp.StatusCode)
	}
	rawBytes, err := io.ReadAll(io.LimitReader(resp.Body, tvboxMaxConfigBytes+1))
	if err != nil {
		return nil, fmt.Errorf("读取 TVBox 配置失败：%w", err)
	}
	if len(rawBytes) > tvboxMaxConfigBytes {
		return nil, fmt.Errorf("TVBox 配置超过 8MB 限制")
	}

	cfgText, stego, err := extractTvboxConfigText(rawBytes)
	if err != nil {
		return nil, err
	}
	cleaned := stripTvboxJSONComments(cfgText)
	var cfg map[string]any
	if err := json.Unmarshal([]byte(cleaned), &cfg); err != nil {
		return nil, fmt.Errorf("TVBox JSON 解析失败：%w", err)
	}

	existingRules, _ := b.loadWebrsRules()
	installedNames := map[string]bool{}
	for _, r := range existingRules {
		installedNames[strings.ToLower(strings.TrimSpace(r.Name))] = true
	}

	type siteEntry struct {
		Name    string
		API     string
		Referer string
		Ext     string
	}
	var maccmsList, xmlList, t4List []siteEntry
	seenMac := map[string]bool{}
	seenXML := map[string]bool{}
	seenT4 := map[string]bool{}
	cspCnt, jarCnt, jsCnt, otherCnt := 0, 0, 0, 0

	if sites, ok := cfg["sites"].([]any); ok {
		for _, rawSite := range sites {
			s, ok := rawSite.(map[string]any)
			if !ok {
				continue
			}
			ty := int64(-1)
			if n, ok := s["type"].(float64); ok {
				ty = int64(n)
			}
			api := strings.TrimSpace(strOf(s["api"]))
			lowAPI := strings.ToLower(api)

			if macAPI := tvboxMaccmsAPIOf(s); macAPI != "" {
				if !seenMac[macAPI] {
					seenMac[macAPI] = true
					maccmsList = append(maccmsList, siteEntry{
						Name:    tvboxSiteName(s, macAPI),
						API:     macAPI,
						Referer: tvboxSiteReferer(s),
					})
				}
			} else if isTvboxXMLSite(s, api) {
				if !seenXML[api] {
					seenXML[api] = true
					xmlList = append(xmlList, siteEntry{
						Name:    tvboxSiteName(s, api),
						API:     api,
						Referer: tvboxSiteReferer(s),
					})
				}
			} else if ty == 4 && (strings.HasPrefix(lowAPI, "http://") || strings.HasPrefix(lowAPI, "https://")) {
				ext := tvboxSiteExt(s)
				k := api + "\x00" + ext
				if !seenT4[k] {
					seenT4[k] = true
					t4List = append(t4List, siteEntry{
						Name:    tvboxSiteName(s, api),
						API:     api,
						Ext:     ext,
						Referer: tvboxSiteReferer(s),
					})
				}
			} else if strings.Contains(lowAPI, ".js") || strings.Contains(lowAPI, "drpy") {
				jsCnt++
			} else if strings.HasPrefix(lowAPI, "csp_") {
				cspCnt++
			} else if ty == 3 {
				jarCnt++
			} else {
				otherCnt++
			}
		}
	}

	var livesDetail []map[string]any
	var livesURLs []string
	seenLive := map[string]bool{}
	if lives, ok := cfg["lives"].([]any); ok {
		for _, rawL := range lives {
			l, ok := rawL.(map[string]any)
			if !ok {
				continue
			}
			if n, ok := l["type"].(float64); ok && int64(n) != 0 {
				continue
			}
			u, ok := webrsJoinURL(normURL, strOf(l["url"]))
			if !ok || seenLive[u] {
				continue
			}
			seenLive[u] = true
			livesURLs = append(livesURLs, u)
			livesDetail = append(livesDetail, map[string]any{
				"name": tvboxSiteName(l, u),
				"url":  u,
				"ua":   strings.TrimSpace(strOf(l["ua"])),
			})
		}
	}

	addedVod := 0
	if apply {
		dir := b.webrsMaccmsDir()
		writeOne := func(name string, payload map[string]any) {
			safe, err := webrsSafeRuleName(name)
			if err != nil {
				return
			}
			data, err := json.MarshalIndent(payload, "", "  ")
			if err != nil {
				return
			}
			if os.WriteFile(filepath.Join(dir, safe+".json"), data, 0o644) == nil {
				addedVod++
			}
		}
		for _, it := range maccmsList {
			writeOne(it.Name, buildMaccmsRuleMap(it.Name, "1.0.0", it.API, it.Referer))
		}
		for _, it := range xmlList {
			base := ""
			if u, err := url.Parse(it.API); err == nil {
				base = u.Scheme + "://" + u.Host
			}
			writeOne(it.Name, map[string]any{
				"name":        it.Name,
				"version":     "1.0.0",
				"baseURL":     base,
				"referer":     it.Referer,
				"searchMode":  "tvbox-xml",
				"chapterMode": "tvbox-xml",
				"tvboxConfig": map[string]any{
					"kind":      "xml",
					"api":       it.API,
					"ext":       "",
					"configUrl": normURL,
				},
			})
		}
		for _, it := range t4List {
			base := ""
			if u, err := url.Parse(it.API); err == nil {
				base = u.Scheme + "://" + u.Host
			}
			writeOne(it.Name, map[string]any{
				"name":        it.Name,
				"version":     "1.0.0",
				"baseURL":     base,
				"referer":     it.Referer,
				"searchMode":  "tvbox-t4",
				"chapterMode": "tvbox-t4",
				"tvboxConfig": map[string]any{
					"kind":      "t4",
					"api":       it.API,
					"ext":       it.Ext,
					"configUrl": normURL,
				},
			})
		}
	}

	toJSONItems := func(list []siteEntry) []map[string]any {
		out := make([]map[string]any, 0, len(list))
		for _, it := range list {
			out = append(out, map[string]any{
				"name":      it.Name,
				"api":       it.API,
				"referer":   it.Referer,
				"ext":       it.Ext,
				"installed": installedNames[strings.ToLower(it.Name)],
			})
		}
		return out
	}

	var skipped []string
	if cspCnt > 0 {
		skipped = append(skipped, fmt.Sprintf("%d 个 Android CSP 插件源（需安卓运行时）", cspCnt))
	}
	if jarCnt > 0 {
		skipped = append(skipped, fmt.Sprintf("%d 个 JAR 爬虫源（需安卓运行时）", jarCnt))
	}
	if jsCnt > 0 {
		skipped = append(skipped, fmt.Sprintf("%d 个 drpy/JS 源（Web 服务端暂不执行客户端 JS 沙箱）", jsCnt))
	}
	if otherCnt > 0 {
		skipped = append(skipped, fmt.Sprintf("%d 个其它格式源", otherCnt))
	}

	return map[string]any{
		"url":         normURL,
		"rawBytes":    len(rawBytes),
		"stego":       stego,
		"applied":     apply,
		"addedVod":    addedVod,
		"stats": map[string]any{
			"maccms": len(maccmsList),
			"xml":    len(xmlList),
			"t4":     len(t4List),
			"drpy":   0,
			"csp":    cspCnt,
			"jar":    jarCnt,
			"js":     jsCnt,
			"other":  otherCnt,
		},
		"maccms":       toJSONItems(maccmsList),
		"xml":          toJSONItems(xmlList),
		"t4":           toJSONItems(t4List),
		"drpy":         []map[string]any{},
		"lives":        livesURLs,
		"livesDetail":  livesDetail,
		"iptvAdded":    0,
		"iptvOverflow": 0,
		"skipped":      skipped,
	}, nil
}

// ───────────────────────── 苹果CMS XML 采集实现 ─────────────────────────

var (
	reXMLVideoBlock = regexp.MustCompile(`(?is)<video\b[^>]*>(.*?)</video>`)
	reXMLTagID      = regexp.MustCompile(`(?is)<id\b[^>]*>(.*?)</id>`)
	reXMLTagName    = regexp.MustCompile(`(?is)<name\b[^>]*>(.*?)</name>`)
	reXMLTagDD      = regexp.MustCompile(`(?is)<dd\b([^>]*)>(.*?)</dd>`)
	reXMLFlagAttr   = regexp.MustCompile(`(?is)\bflag\s*=\s*(?:"([^"]*)"|'([^']*)')`)
)

func xmlUnwrapCDATA(s string) string {
	t := strings.TrimSpace(s)
	if strings.HasPrefix(t, "<![CDATA[") && strings.HasSuffix(t, "]]>") {
		t = t[len("<![CDATA[") : len(t)-len("]]>")]
	}
	return strings.TrimSpace(html.UnescapeString(t))
}

func appendQueryPairs(baseAPI string, pairs [][2]string) (string, error) {
	u, err := url.Parse(strings.TrimSpace(baseAPI))
	if err != nil {
		return "", err
	}
	q := u.Query()
	for _, p := range pairs {
		q.Add(p[0], p[1])
	}
	u.RawQuery = q.Encode()
	return u.String(), nil
}

func tvboxXMLSearch(api, keyword, ua, referer string) ([]webrsSearchHit, error) {
	parseBody := func(body string) []webrsSearchHit {
		var out []webrsSearchHit
		for _, m := range reXMLVideoBlock.FindAllStringSubmatch(body, 60) {
			blk := m[1]
			im := reXMLTagID.FindStringSubmatch(blk)
			nm := reXMLTagName.FindStringSubmatch(blk)
			if len(im) < 2 || len(nm) < 2 {
				continue
			}
			id := xmlUnwrapCDATA(im[1])
			name := xmlUnwrapCDATA(nm[1])
			if id != "" && name != "" {
				out = append(out, webrsSearchHit{Name: name, URL: id})
			}
		}
		return out
	}
	u1, err := appendQueryPairs(api, [][2]string{{"ac", "list"}, {"wd", keyword}})
	if err != nil {
		return nil, err
	}
	resp, err := webrsFetchText(u1, ua, referer)
	if err != nil {
		return nil, err
	}
	if resp.Status < 200 || resp.Status >= 300 {
		return nil, fmt.Errorf("XML 接口返回 HTTP %d", resp.Status)
	}
	if items := parseBody(resp.Body); len(items) > 0 {
		return items, nil
	}
	u2, err := appendQueryPairs(api, [][2]string{{"ac", "videolist"}, {"wd", keyword}})
	if err == nil {
		if r2, err2 := webrsFetchText(u2, ua, referer); err2 == nil && r2.Status >= 200 && r2.Status < 300 {
			if items2 := parseBody(r2.Body); len(items2) > 0 {
				return items2, nil
			}
		}
	}
	return nil, nil
}

func tvboxXMLChapters(api, vodID, ua, referer string) (map[string]any, error) {
	id := strings.TrimSpace(vodID)
	if id == "" {
		return nil, fmt.Errorf("缺少资源 id")
	}
	parseRoads := func(body string) []map[string]any {
		var roads []map[string]any
		for _, m := range reXMLTagDD.FindAllStringSubmatch(body, 32) {
			flag := ""
			if fm := reXMLFlagAttr.FindStringSubmatch(m[1]); len(fm) >= 3 {
				flag = strings.TrimSpace(fm[1])
				if flag == "" {
					flag = strings.TrimSpace(fm[2])
				}
			}
			content := xmlUnwrapCDATA(m[2])
			parsed := parseDelimitedRoads(flag, content, "$$$", "#", "$")
			for _, rd := range parsed {
				var eps []map[string]any
				for _, ep := range rd.Episodes {
					eps = append(eps, map[string]any{"name": ep.Name, "url": ep.URL})
				}
				if len(eps) > 0 {
					roads = append(roads, map[string]any{
						"name":     rd.Name,
						"index":    len(roads),
						"episodes": eps,
					})
				}
			}
		}
		return roads
	}
	u1, err := appendQueryPairs(api, [][2]string{{"ac", "videolist"}, {"ids", id}})
	if err != nil {
		return nil, err
	}
	r1, err := webrsFetchText(u1, ua, referer)
	if err != nil {
		return nil, err
	}
	roads := parseRoads(r1.Body)
	if len(roads) == 0 {
		if u2, err := appendQueryPairs(api, [][2]string{{"ac", "detail"}, {"ids", id}}); err == nil {
			if r2, err2 := webrsFetchText(u2, ua, referer); err2 == nil {
				roads = parseRoads(r2.Body)
			}
		}
	}
	if len(roads) == 0 {
		return nil, fmt.Errorf("没解析到播放线路（XML 采集源）")
	}
	return map[string]any{"roads": roads, "pageUrl": u1}, nil
}

// ───────────────────────── TVBox T4 远程协议实现 ─────────────────────────

func buildT4URL(api, ext string, pairs [][2]string) (string, error) {
	u, err := url.Parse(strings.TrimSpace(api))
	if err != nil {
		return "", fmt.Errorf("T4 接口地址无效: %w", err)
	}
	q := u.Query()
	hasExt := q.Has("ext")
	for _, p := range pairs {
		q.Add(p[0], p[1])
	}
	if strings.TrimSpace(ext) != "" && !hasExt {
		q.Add("ext", strings.TrimSpace(ext))
	}
	u.RawQuery = q.Encode()
	return u.String(), nil
}

func fetchT4JSON(rawURL, ua, referer string) (map[string]any, error) {
	effUA := strings.TrimSpace(ua)
	if effUA == "" {
		effUA = "okhttp/3.15"
	}
	resp, err := webrsFetchText(rawURL, effUA, referer)
	if err != nil {
		return nil, err
	}
	if resp.Status < 200 || resp.Status >= 300 {
		return nil, fmt.Errorf("T4 接口返回 HTTP %d", resp.Status)
	}
	var obj map[string]any
	clean := strings.TrimSpace(strings.TrimPrefix(resp.Body, "\uFEFF"))
	if err := json.Unmarshal([]byte(clean), &obj); err != nil {
		return nil, fmt.Errorf("T4 返回的不是 JSON: %w", err)
	}
	return obj, nil
}

func tvboxT4Search(api, ext, keyword, ua, referer string) ([]webrsSearchHit, error) {
	u, err := buildT4URL(api, ext, [][2]string{{"wd", keyword}, {"quick", "false"}, {"pg", "1"}})
	if err != nil {
		return nil, err
	}
	obj, err := fetchT4JSON(u, ua, referer)
	if err != nil {
		return nil, err
	}
	list, _ := obj["list"].([]any)
	var out []webrsSearchHit
	for _, raw := range list {
		it, ok := raw.(map[string]any)
		if !ok {
			continue
		}
		name := strings.TrimSpace(strOf(it["vod_name"]))
		id := strings.TrimSpace(strOf(it["vod_id"]))
		if name != "" && id != "" {
			out = append(out, webrsSearchHit{Name: name, URL: id})
		}
	}
	return out, nil
}

func tvboxT4Chapters(api, ext, vodID, ua, referer string) (map[string]any, error) {
	id := strings.TrimSpace(vodID)
	if id == "" {
		return nil, fmt.Errorf("缺少资源 id")
	}
	u, err := buildT4URL(api, ext, [][2]string{{"ac", "detail"}, {"ids", id}})
	if err != nil {
		return nil, err
	}
	obj, err := fetchT4JSON(u, ua, referer)
	if err != nil {
		return nil, err
	}
	list, _ := obj["list"].([]any)
	if len(list) == 0 {
		return nil, fmt.Errorf("T4 详情为空")
	}
	first, _ := list[0].(map[string]any)
	fromStr := strOf(first["vod_play_from"])
	urlStr := strOf(first["vod_play_url"])
	parsed := parseDelimitedRoads(fromStr, urlStr, "$$$", "#", "$")
	if len(parsed) == 0 {
		return nil, fmt.Errorf("没解析到播放线路（T4 源）")
	}
	var roads []map[string]any
	for _, rd := range parsed {
		var eps []map[string]any
		for _, ep := range rd.Episodes {
			ref := t4PlayPrefix + url.PathEscape(rd.Name) + "/" + ep.URL
			eps = append(eps, map[string]any{"name": ep.Name, "url": ref})
		}
		if len(eps) > 0 {
			roads = append(roads, map[string]any{
				"name":     rd.Name,
				"index":    len(roads),
				"episodes": eps,
			})
		}
	}
	return map[string]any{"roads": roads, "pageUrl": u}, nil
}

func tvboxT4ResolvePlay(api, ext, rawRef, ua, referer string) (playURL, outRef, outUA string, needsParse bool, err error) {
	flag := ""
	playID := rawRef
	if rest, ok := strings.CutPrefix(rawRef, t4PlayPrefix); ok {
		if f, id, ok2 := strings.Cut(rest, "/"); ok2 {
			if dec, err2 := url.PathUnescape(f); err2 == nil {
				flag = dec
			} else {
				flag = f
			}
			playID = id
		}
	}
	pairs := [][2]string{{"play", playID}}
	if flag != "" {
		pairs = append(pairs, [2]string{"flag", flag})
	}
	u, err := buildT4URL(api, ext, pairs)
	if err != nil {
		return "", "", "", false, err
	}
	obj, err := fetchT4JSON(u, ua, referer)
	if err != nil {
		return "", "", "", false, err
	}
	target := strings.TrimSpace(strOf(obj["url"]))
	if target == "" {
		return "", "", "", false, fmt.Errorf("T4 未返回有效播放地址")
	}
	outRef = referer
	outUA = ua
	if hdr, ok := obj["header"].(map[string]any); ok {
		for k, v := range hdr {
			if strings.EqualFold(k, "referer") && strings.TrimSpace(strOf(v)) != "" {
				outRef = strings.TrimSpace(strOf(v))
			} else if strings.EqualFold(k, "user-agent") && strings.TrimSpace(strOf(v)) != "" {
				outUA = strings.TrimSpace(strOf(v))
			}
		}
	} else if hdrStr := strings.TrimSpace(strOf(obj["header"])); strings.HasPrefix(hdrStr, "{") {
		var hm map[string]any
		if json.Unmarshal([]byte(hdrStr), &hm) == nil {
			for k, v := range hm {
				if strings.EqualFold(k, "referer") && strings.TrimSpace(strOf(v)) != "" {
					outRef = strings.TrimSpace(strOf(v))
				} else if strings.EqualFold(k, "user-agent") && strings.TrimSpace(strOf(v)) != "" {
					outUA = strings.TrimSpace(strOf(v))
				}
			}
		}
	}
	if u2 := strings.TrimSpace(strOf(obj["ua"])); u2 != "" {
		outUA = u2
	}
	parseFlag := int(jsNum(obj["parse"]))
	needsParse = parseFlag == 1 && !isWebrsMediaDirectURL(target)
	return target, outRef, outUA, needsParse, nil
}
