// Package bridge —— webrs_rules.go：在线源规则模型、内置种子播种、落盘管理与 JSONPath/URL 工具。
//
// 职责：
//  1. 随二进制内嵌桌面端同源 builtin_rules.json（16 条番剧规则，含 sorani）与 builtin_maccms.json（苹果CMS 影视采集源）；
//  2. 将全部在线源规则与账号配置持久化至 $TRIM_PKGVAR/webrs/（rules/、maccms/、cache/、sorani-account.json），
//     覆盖升级零丢失，不覆盖用户修改、不复活已删旧失效域名；
//  3. 提供 JSONPath 子集求值（$.list[*] / $[*] / 浮点整数归一）、URL 归一化与共享 HTTP 客户端。
package bridge

import (
	"crypto/tls"
	_ "embed"
	"encoding/json"
	"fmt"
	"io"
	"math"
	"math/rand"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

//go:embed webrs_builtin_rules.json
var webrsBuiltinRulesJSON []byte

//go:embed webrs_builtin_maccms.json
var webrsBuiltinMaccmsJSON []byte

// WebrsRule 对齐桌面 Rust webrs/rules.rs 的 Rule 结构（宽容解析，未知字段不报错）。
type WebrsRule struct {
	API               string                  `json:"api,omitempty"`
	Kind              string                  `json:"type,omitempty"`
	Name              string                  `json:"name"`
	Version           string                  `json:"version,omitempty"`
	BaseURL           string                  `json:"baseURL,omitempty"`
	BaseURLAlt        string                  `json:"baseUrl,omitempty"`
	SearchURL         string                  `json:"searchURL,omitempty"`
	SearchList        string                  `json:"searchList,omitempty"`
	SearchName        string                  `json:"searchName,omitempty"`
	SearchResult      string                  `json:"searchResult,omitempty"`
	ChapterRoads      string                  `json:"chapterRoads,omitempty"`
	ChapterResult     string                  `json:"chapterResult,omitempty"`
	UserAgent         string                  `json:"userAgent,omitempty"`
	Referer           string                  `json:"referer,omitempty"`
	UsePost           bool                    `json:"usePost,omitempty"`
	UseLegacyParser   bool                    `json:"useLegacyParser,omitempty"`
	SearchMode        string                  `json:"searchMode,omitempty"`
	ChapterMode       string                  `json:"chapterMode,omitempty"`
	SearchAPIConfig   *WebrsAPISearchConfig   `json:"searchApiConfig,omitempty"`
	ChapterAPIConfig  *WebrsAPIChapterConfig  `json:"chapterApiConfig,omitempty"`
	AntiCrawlerConfig WebrsAntiCrawlerConfig  `json:"antiCrawlerConfig,omitempty"`
	TvboxConfig       *WebrsTvboxRuleConfig   `json:"tvboxConfig,omitempty"`
}

type WebrsAntiCrawlerConfig struct {
	Enabled           bool   `json:"enabled"`
	CaptchaType       int    `json:"captchaType"`
	CaptchaImage      string `json:"captchaImage"`
	CaptchaInput      string `json:"captchaInput"`
	CaptchaButton     string `json:"captchaButton"`
	CaptchaDetectType int    `json:"captchaDetectType"`
	CaptchaDetectVal  string `json:"captchaDetectValue"`
	CaptchaScript     string `json:"captchaScript"`
}

type WebrsAPISearchConfig struct {
	Request    WebrsAPIRequest `json:"request"`
	ListPath   string          `json:"listPath"`
	NamePath   string          `json:"namePath"`
	SourcePath string          `json:"sourcePath"`
}

type WebrsAPIChapterConfig struct {
	Request          WebrsAPIRequest    `json:"request"`
	Format           string             `json:"format"`
	RoadsPath        string             `json:"roadsPath"`
	RoadNamePath     string             `json:"roadNamePath"`
	EpisodesPath     string             `json:"episodesPath"`
	EpisodeNamePath  string             `json:"episodeNamePath"`
	EpisodeURLPath   string             `json:"episodeUrlPath"`
	EpisodePage      WebrsAPIEpisodePg  `json:"episodePage"`
	RoadNamesPath    string             `json:"roadNamesPath"`
	RoadEpisodesPath string             `json:"roadEpisodesPath"`
	RoadSeparator    string             `json:"roadSeparator"`
	EpisodeSeparator string             `json:"episodeSeparator"`
	FieldSeparator   string             `json:"fieldSeparator"`
}

type WebrsAPIEpisodePg struct {
	URL   string         `json:"url"`
	Query map[string]any `json:"query"`
}

type WebrsAPIRequest struct {
	Method   string            `json:"method"`
	URL      string            `json:"url"`
	Headers  map[string]string `json:"headers"`
	BodyType string            `json:"bodyType"`
	Body     any               `json:"body"`
	Query    map[string]any    `json:"query"`
}

type WebrsTvboxRuleConfig struct {
	Kind      string `json:"kind"` // "xml" | "t4" | "drpy"
	API       string `json:"api"`
	Ext       string `json:"ext"`
	ConfigURL string `json:"configUrl"`
}

func (r *WebrsRule) effectiveBaseURL() string {
	if strings.TrimSpace(r.BaseURL) != "" {
		return strings.TrimSpace(r.BaseURL)
	}
	return strings.TrimSpace(r.BaseURLAlt)
}

func (r *WebrsRule) groupKind() string {
	if r.TvboxConfig != nil {
		return "maccms"
	}
	switch strings.ToLower(strings.TrimSpace(r.SearchMode)) {
	case "tvbox-xml", "tvbox-t4", "tvbox-drpy":
		return "maccms"
	}
	if r.ChapterAPIConfig != nil && strings.EqualFold(strings.TrimSpace(r.ChapterAPIConfig.Format), "delimited") {
		return "maccms"
	}
	return "kazumi"
}

func (req *WebrsAPIRequest) queryPairs(ph [][2]string) [][2]string {
	out := make([][2]string, 0, len(req.Query))
	for k, v := range req.Query {
		var val string
		switch tv := v.(type) {
		case string:
			val = tv
			for _, p := range ph {
				val = strings.ReplaceAll(val, p[0], p[1])
			}
		case float64:
			if math.Trunc(tv) == tv && math.Abs(tv) < 9e15 {
				val = strconv.FormatInt(int64(tv), 10)
			} else {
				val = strconv.FormatFloat(tv, 'f', -1, 64)
			}
		case bool:
			val = strconv.FormatBool(tv)
		default:
			raw, _ := json.Marshal(v)
			val = string(raw)
		}
		out = append(out, [2]string{k, val})
	}
	sort.Slice(out, func(i, j int) bool { return out[i][0] < out[j][0] })
	return out
}

func (req *WebrsAPIRequest) bodyJSON(ph [][2]string) any {
	var walk func(any) any
	walk = func(v any) any {
		switch tv := v.(type) {
		case string:
			s := tv
			for _, p := range ph {
				s = strings.ReplaceAll(s, p[0], p[1])
			}
			return s
		case []any:
			arr := make([]any, len(tv))
			for i, it := range tv {
				arr[i] = walk(it)
			}
			return arr
		case map[string]any:
			m := make(map[string]any, len(tv))
			for k, it := range tv {
				m[k] = walk(it)
			}
			return m
		default:
			return v
		}
	}
	return walk(req.Body)
}

var (
	webrsHTTPOnce sync.Once
	webrsHTTPCli  *http.Client
	webrsSeedMu   sync.Mutex
)

var webrsUAPool = []string{
	"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
	"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36 Edg/125.0.0.0",
	"Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
}

func webrsHTTP() *http.Client {
	webrsHTTPOnce.Do(func() {
		tr := &http.Transport{
			Proxy:                 http.ProxyFromEnvironment,
			TLSClientConfig:       &tls.Config{InsecureSkipVerify: true},
			MaxIdleConns:          128,
			MaxIdleConnsPerHost:   16,
			IdleConnTimeout:       45 * time.Second,
			ResponseHeaderTimeout: 18 * time.Second,
		}
		webrsHTTPCli = &http.Client{
			Transport: tr,
			Timeout:   22 * time.Second,
		}
	})
	return webrsHTTPCli
}

func webrsRuleUA(r *WebrsRule) string {
	if s := strings.TrimSpace(r.UserAgent); s != "" {
		return s
	}
	return webrsUAPool[rand.Intn(len(webrsUAPool))]
}

func webrsRuleReferer(r *WebrsRule) string {
	if s := strings.TrimSpace(r.Referer); s != "" {
		return s
	}
	base := strings.TrimRight(r.effectiveBaseURL(), "/")
	if base == "" {
		return ""
	}
	return base + "/"
}

// webrsPlayReferer 播放阶段 Referer：仅规则显式配置才下发，不用 baseURL 兜底（对齐桌面 lc-1748）。
func webrsPlayReferer(r *WebrsRule) string {
	return strings.TrimSpace(r.Referer)
}

func (b *Bridge) webrsRootDir() string {
	base := strings.TrimSpace(b.varDir)
	if base == "" {
		base = filepath.Join(os.TempDir(), "anibox-webrs")
	} else {
		base = filepath.Join(base, "webrs")
	}
	_ = os.MkdirAll(base, 0o755)
	return base
}

func (b *Bridge) webrsRulesDir() string {
	dir := filepath.Join(b.webrsRootDir(), "rules")
	_ = os.MkdirAll(dir, 0o755)
	return dir
}

func (b *Bridge) webrsMaccmsDir() string {
	dir := filepath.Join(b.webrsRootDir(), "maccms")
	_ = os.MkdirAll(dir, 0o755)
	return dir
}

func webrsSafeRuleName(name string) (string, error) {
	n := strings.TrimSpace(name)
	if n == "" || strings.ContainsAny(n, `/\:`) || strings.Contains(n, "..") {
		return "", fmt.Errorf("规则名不合法")
	}
	return n, nil
}

func isWebrsMaccmsRaw(v map[string]any) bool {
	if _, ok := v["tvboxConfig"].(map[string]any); ok {
		return true
	}
	if sm, ok := v["searchMode"].(string); ok {
		switch strings.ToLower(strings.TrimSpace(sm)) {
		case "tvbox-xml", "tvbox-t4", "tvbox-drpy":
			return true
		}
	}
	if ch, ok := v["chapterApiConfig"].(map[string]any); ok {
		if f, ok := ch["format"].(string); ok && strings.EqualFold(strings.TrimSpace(f), "delimited") {
			return true
		}
	}
	return false
}

func (b *Bridge) seedWebrsDefaults() error {
	webrsSeedMu.Lock()
	defer webrsSeedMu.Unlock()

	rulesDir := b.webrsRulesDir()
	var builtinRules []map[string]any
	if err := json.Unmarshal(webrsBuiltinRulesJSON, &builtinRules); err == nil {
		for _, v := range builtinRules {
			name := strings.TrimSpace(strOf(v["name"]))
			if name == "" {
				continue
			}
			p := filepath.Join(rulesDir, name+".json")
			needWrite := false
			if _, err := os.Stat(p); os.IsNotExist(err) {
				needWrite = true
			} else if strings.EqualFold(name, "sorani") {
				if raw, err := os.ReadFile(p); err == nil {
					if strings.Contains(string(raw), `"https://api.sorani.cc/sorani-cms/api/video"`) {
						needWrite = true
					}
				}
			}
			if needWrite {
				if data, err := json.MarshalIndent(v, "", "  "); err == nil {
					_ = os.WriteFile(p, data, 0o644)
				}
			}
		}
	}

	maccmsDir := b.webrsMaccmsDir()
	// 清理历史失效内置域名，不伤用户自定义源
	for _, pair := range [][2]string{
		{"非凡资源", "ffzy5.tv"},
		{"建安资源", "154.219.117.232:9981"},
	} {
		lp := filepath.Join(maccmsDir, pair[0]+".json")
		if raw, err := os.ReadFile(lp); err == nil && strings.Contains(string(raw), pair[1]) {
			_ = os.Remove(lp)
		}
	}
	var builtinMaccms []map[string]any
	if err := json.Unmarshal(webrsBuiltinMaccmsJSON, &builtinMaccms); err == nil {
		for _, v := range builtinMaccms {
			name := strings.TrimSpace(strOf(v["name"]))
			if name == "" {
				continue
			}
			p := filepath.Join(maccmsDir, name+".json")
			needWrite := false
			if _, err := os.Stat(p); os.IsNotExist(err) {
				needWrite = true
			} else if raw, err := os.ReadFile(p); err == nil {
				s := string(raw)
				if strings.Contains(s, "cj.lziapi.com") || strings.Contains(s, "ffzy5.tv") {
					needWrite = true
				}
			}
			if needWrite {
				if data, err := json.MarshalIndent(v, "", "  "); err == nil {
					_ = os.WriteFile(p, data, 0o644)
				}
			}
		}
	}
	return nil
}

func readWebrsRulesFromDir(dir string, out *[]WebrsRule) error {
	entries, err := os.ReadDir(dir)
	if err != nil {
		if os.IsNotExist(err) {
			return nil
		}
		return fmt.Errorf("读规则目录失败: %w", err)
	}
	for _, ent := range entries {
		if ent.IsDir() || !strings.HasSuffix(strings.ToLower(ent.Name()), ".json") {
			continue
		}
		raw, err := os.ReadFile(filepath.Join(dir, ent.Name()))
		if err != nil {
			continue
		}
		var r WebrsRule
		if err := json.Unmarshal(raw, &r); err != nil {
			continue
		}
		if strings.TrimSpace(r.Name) == "" {
			r.Name = strings.TrimSuffix(ent.Name(), filepath.Ext(ent.Name()))
		}
		if strings.TrimSpace(r.SearchMode) == "" {
			r.SearchMode = "xpath"
		}
		if strings.TrimSpace(r.ChapterMode) == "" {
			r.ChapterMode = "xpath"
		}
		if r.ChapterAPIConfig != nil {
			if r.ChapterAPIConfig.RoadSeparator == "" {
				r.ChapterAPIConfig.RoadSeparator = "$$$"
			}
			if r.ChapterAPIConfig.EpisodeSeparator == "" {
				r.ChapterAPIConfig.EpisodeSeparator = "#"
			}
			if r.ChapterAPIConfig.FieldSeparator == "" {
				r.ChapterAPIConfig.FieldSeparator = "$"
			}
		}
		*out = append(*out, r)
	}
	return nil
}

func (b *Bridge) loadWebrsRules() ([]WebrsRule, error) {
	if err := b.seedWebrsDefaults(); err != nil {
		return nil, err
	}
	var out []WebrsRule
	if err := readWebrsRulesFromDir(b.webrsRulesDir(), &out); err != nil {
		return nil, err
	}
	if err := readWebrsRulesFromDir(b.webrsMaccmsDir(), &out); err != nil {
		return nil, err
	}
	sort.Slice(out, func(i, j int) bool {
		pi := 1
		if strings.EqualFold(out[i].Name, "sorani") {
			pi = 0
		}
		pj := 1
		if strings.EqualFold(out[j].Name, "sorani") {
			pj = 0
		}
		if pi != pj {
			return pi < pj
		}
		return out[i].Name < out[j].Name
	})
	return out, nil
}

func findWebrsRule(rules []WebrsRule, name string) (*WebrsRule, error) {
	for i := range rules {
		if strings.EqualFold(rules[i].Name, strings.TrimSpace(name)) {
			return &rules[i], nil
		}
	}
	return nil, fmt.Errorf("找不到规则「%s」", name)
}

func webrsJoinURL(baseStr, href string) (string, bool) {
	h := strings.TrimSpace(href)
	if h == "" {
		return "", false
	}
	if idx := strings.LastIndex(h, "$"); idx >= 0 {
		tail := strings.TrimSpace(h[idx+1:])
		if strings.HasPrefix(tail, "http://") || strings.HasPrefix(tail, "https://") {
			h = tail
		}
	}
	if strings.HasPrefix(h, "http://") || strings.HasPrefix(h, "https://") {
		return h, true
	}
	if strings.HasPrefix(strings.ToLower(h), "javascript:") || strings.HasPrefix(h, "#") {
		return "", false
	}
	base, err := url.Parse(strings.TrimSpace(baseStr))
	if err != nil || base.Scheme == "" {
		return "", false
	}
	if strings.HasPrefix(h, "//") {
		u, err := url.Parse(base.Scheme + ":" + h)
		if err != nil {
			return "", false
		}
		return u.String(), true
	}
	ref, err := url.Parse(h)
	if err != nil {
		return "", false
	}
	return base.ResolveReference(ref).String(), true
}

// webrsJSONPath 实现与桌面 rules.rs/xpath.rs 相同的 JSONPath 子集（$ / $.a.b[*] / $[*]）。
func webrsJSONPath(root any, path string) ([]any, bool) {
	p := strings.TrimSpace(path)
	if !strings.HasPrefix(p, "$") {
		return nil, false
	}
	p = strings.TrimPrefix(p, "$")
	p = strings.TrimPrefix(p, ".")
	cur := []any{root}
	if p == "" {
		return cur, true
	}
	for _, seg := range strings.Split(p, ".") {
		key := seg
		wildcard := false
		if strings.HasSuffix(seg, "[*]") {
			key = strings.TrimSuffix(seg, "[*]")
			wildcard = true
		}
		var next []any
		for _, item := range cur {
			var targets []any
			if key == "" {
				targets = []any{item}
			} else if m, ok := item.(map[string]any); ok {
				if hit, exists := m[key]; exists && hit != nil {
					targets = []any{hit}
				}
			}
			for _, hit := range targets {
				if wildcard {
					if arr, ok := hit.([]any); ok {
						next = append(next, arr...)
					} else {
						next = append(next, hit)
					}
				} else {
					next = append(next, hit)
				}
			}
		}
		cur = next
	}
	return cur, true
}

func webrsJSONPathStr(root any, path string) (string, bool) {
	vals, ok := webrsJSONPath(root, path)
	if !ok || len(vals) == 0 {
		return "", false
	}
	switch v := vals[0].(type) {
	case string:
		return strings.TrimSpace(v), true
	case float64:
		if math.Trunc(v) == v && math.Abs(v) < 9e15 {
			return strconv.FormatInt(int64(v), 10), true
		}
		return strconv.FormatFloat(v, 'f', -1, 64), true
	case bool:
		return strconv.FormatBool(v), true
	default:
		return "", false
	}
}

type webrsHTTPResp struct {
	Status      int
	Body        string
	CFMitigated bool
}

func webrsFetchText(rawURL, ua, referer string) (*webrsHTTPResp, error) {
	req, err := http.NewRequest(http.MethodGet, rawURL, nil)
	if err != nil {
		return nil, fmt.Errorf("构造请求失败: %w", err)
	}
	if strings.TrimSpace(ua) != "" {
		req.Header.Set("User-Agent", strings.TrimSpace(ua))
	}
	if strings.TrimSpace(referer) != "" {
		req.Header.Set("Referer", strings.TrimSpace(referer))
	}
	req.Header.Set("Accept", "text/html,application/xhtml+xml,application/json,*/*;q=0.8")
	req.Header.Set("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
	resp, err := webrsHTTP().Do(req)
	if err != nil {
		return nil, fmt.Errorf("请求失败 %s: %w", rawURL, err)
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(io.LimitReader(resp.Body, 8*1024*1024))
	if err != nil {
		return nil, fmt.Errorf("读取响应失败: %w", err)
	}
	return &webrsHTTPResp{
		Status:      resp.StatusCode,
		Body:        string(data),
		CFMitigated: strings.EqualFold(strings.TrimSpace(resp.Header.Get("cf-mitigated")), "challenge"),
	}, nil
}

func webrsDetectsCaptcha(resp *webrsHTTPResp, cfg WebrsAntiCrawlerConfig) bool {
	if !cfg.Enabled {
		return false
	}
	if resp.CFMitigated {
		return true
	}
	raw := resp.Body
	if strings.TrimSpace(raw) == "" {
		return false
	}
	detect := strings.TrimSpace(cfg.CaptchaDetectVal)
	if detect != "" {
		switch cfg.CaptchaDetectType {
		case 2:
			return strings.Contains(raw, detect)
		case 3:
			if re, err := regexp.Compile("(?is)" + detect); err == nil {
				return re.MatchString(raw)
			}
			return false
		default:
			doc := parseWebrsHTML(raw)
			nodes, err := evalWebrsXPathNodes(doc, []*htmlNode{doc}, detect)
			return err == nil && len(nodes) > 0
		}
	}
	doc := parseWebrsHTML(raw)
	for _, sel := range []string{strings.TrimSpace(cfg.CaptchaImage), strings.TrimSpace(cfg.CaptchaButton)} {
		if sel != "" {
			if nodes, err := evalWebrsXPathNodes(doc, []*htmlNode{doc}, sel); err == nil && len(nodes) > 0 {
				return true
			}
		}
	}
	return false
}

var (
	reWebrsMediaURL = regexp.MustCompile(`https?://[^\s"'<>\\]+?\.(?:m3u8|mp4|flv)(?:\?[^\s"'<>\\]*)?`)
	reWebrsRelM3U8  = regexp.MustCompile(`["'](/[^\s"'<>\\]{4,200}?\.m3u8(?:\?[^\s"'<>\\]{0,200})?)["']`)
	reWebrsIframe   = regexp.MustCompile(`(?is)<iframe\b[^>]*?\bsrc\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))`)
	reWebrsPlayerJS = regexp.MustCompile(`(?is)player_(?:aaaa|data)\s*=\s*(\{[^;]+?\})`)
)

func isWebrsMediaDirectURL(rawURL string) bool {
	p := rawURL
	if i := strings.IndexAny(p, "?#"); i >= 0 {
		p = p[:i]
	}
	low := strings.ToLower(strings.TrimSpace(p))
	return strings.HasSuffix(low, ".m3u8") || strings.HasSuffix(low, ".mp4") || strings.HasSuffix(low, ".flv")
}

func extractWebrsMediaFromHTML(htmlText, pageURL string) string {
	unescaped := strings.ReplaceAll(htmlText, `\/`, `/`)

	// 1. 优先识别苹果CMS / 常见播放器的 player_aaaa JSON 配置（含 url/encrypt 字段）
	if m := reWebrsPlayerJS.FindStringSubmatch(unescaped); len(m) > 1 {
		var obj map[string]any
		if json.Unmarshal([]byte(m[1]), &obj) == nil {
			rawU := strings.TrimSpace(strOf(obj["url"]))
			enc := strings.TrimSpace(strOf(obj["encrypt"]))
			if enc == "1" {
				if dec, err := url.QueryUnescape(rawU); err == nil {
					rawU = dec
				}
			} else if enc == "2" {
				if b64, err := decodeBase64Flexible(rawU); err == nil {
					if dec, err2 := url.QueryUnescape(string(b64)); err2 == nil {
						rawU = dec
					} else {
						rawU = string(b64)
					}
				}
			}
			if strings.HasPrefix(rawU, "http://") || strings.HasPrefix(rawU, "https://") {
				if isWebrsMediaDirectURL(rawU) {
					return rawU
				}
			}
		}
	}

	// 2. 正则直接提取 m3u8 优先，其次 mp4/flv
	var m3u8Hit, otherHit string
	for _, u := range reWebrsMediaURL.FindAllString(unescaped, -1) {
		if strings.Contains(strings.ToLower(u), ".m3u8") && m3u8Hit == "" {
			m3u8Hit = u
		} else if otherHit == "" {
			otherHit = u
		}
	}
	if m3u8Hit != "" {
		return m3u8Hit
	}
	if m := reWebrsRelM3U8.FindStringSubmatch(unescaped); len(m) > 1 {
		if full, ok := webrsJoinURL(pageURL, m[1]); ok {
			return full
		}
	}
	return otherHit
}

func firstWebrsIframeSrc(htmlText, pageURL string) string {
	for _, m := range reWebrsIframe.FindAllStringSubmatch(htmlText, 12) {
		src := m[1]
		if src == "" {
			src = m[2]
		}
		if src == "" {
			src = m[3]
		}
		if full, ok := webrsJoinURL(pageURL, src); ok && strings.HasPrefix(full, "http") {
			return full
		}
	}
	return ""
}
