// webapp_update.go —— Web 端（飞牛 fpk）更新检测接口。
//
// 优先级与手机端 MobileUpdateChecker 完全对齐（命中即停，不强制走 GitHub）：
//   1. 腾讯 CNB 独立免鉴权清单：https://cnb.cool/anibox-releases/app/-/git/raw/main/update-web.json
//   2. 自建 CF 官网版本接口：https://690075.xyz/api/app-version（读取 web 字段）
//   3. 直连 GitHub Releases 兜底：https://api.github.com/repos/FNOSP/AniBox/releases?per_page=20
//      （严格校验 Web 端标题 + .fpk 资产，版本号优先从 .fpk 文件名提取，联合发版仅截取 Web 端章节）
package bridge

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	webUpdateOfficialSiteURL = "https://690075.xyz"
	webUpdateReleasesPageURL = "https://github.com/FNOSP/AniBox/releases"
	webUpdateCacheTTL        = 30 * time.Minute
)

var (
	webUpdateCnbManifestURL = "https://cnb.cool/anibox-releases/app/-/git/raw/main/update-web.json"
	webUpdateOfficialAPIURL = "https://690075.xyz/api/app-version"
	webUpdateGitHubAPIURL   = "https://api.github.com/repos/FNOSP/AniBox/releases?per_page=20"

	reWebVersion      = regexp.MustCompile(`(\d+\.\d+(?:\.\d+)?)`)
	reWebTitleLine    = regexp.MustCompile(`(?im)^(?:#{1,6}\s*|【|\[)?.*?(web\s*端|网页端|飞牛\s*nas|fpk).*$`)
	reMarkdownHeading = regexp.MustCompile(`^\s*#{1,3}\s+`)
)

// WebUpdateResult 返回给前端的 Web 端更新检测结果。
type WebUpdateResult struct {
	OK             bool     `json:"ok"`
	HasRelease     bool     `json:"hasRelease"`
	HasUpdate      bool     `json:"hasUpdate"`
	CurrentVersion string   `json:"currentVersion"`
	LatestVersion  string   `json:"latestVersion"`
	LatestTag      string   `json:"latestTag"`
	PublishedAt    string   `json:"publishedAt"`
	File           string   `json:"file"`
	Size           int64    `json:"size"`
	SHA256         string   `json:"sha256,omitempty"`
	Notes          string   `json:"notes"`
	DownloadURL    string   `json:"downloadUrl"`
	FallbackURLs   []string `json:"fallbackUrls"`
	SourceLabel    string   `json:"sourceLabel"`
	HTMLURL        string   `json:"htmlUrl"`
}

type webUpdateCacheEntry struct {
	appVersion string
	checkedAt  time.Time
	result     WebUpdateResult
}

var (
	webUpdateCacheMu sync.Mutex
	webUpdateCache   *webUpdateCacheEntry
)

func resetWebUpdateCache() {
	webUpdateCacheMu.Lock()
	webUpdateCache = nil
	webUpdateCacheMu.Unlock()
}

// handleWebappUpdateCheck GET /app/anibox/api/bridge/webapp/update/check[?force=1]
func (b *Bridge) handleWebappUpdateCheck(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "GET or POST only")
		return
	}
	force := r.URL.Query().Get("force") == "1" || strings.EqualFold(r.URL.Query().Get("force"), "true")
	curVer := strings.TrimSpace(strings.TrimPrefix(strings.TrimPrefix(b.version, "v"), "V"))

	if !force {
		webUpdateCacheMu.Lock()
		if webUpdateCache != nil &&
			webUpdateCache.appVersion == curVer &&
			time.Since(webUpdateCache.checkedAt) < webUpdateCacheTTL {
			cached := webUpdateCache.result
			webUpdateCacheMu.Unlock()
			writeJSON(w, http.StatusOK, cached)
			return
		}
		webUpdateCacheMu.Unlock()
	}

	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()

	res, err := b.checkWebUpdate(ctx, curVer)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "检查更新失败："+err.Error())
		return
	}

	webUpdateCacheMu.Lock()
	webUpdateCache = &webUpdateCacheEntry{
		appVersion: curVer,
		checkedAt:  time.Now(),
		result:     res,
	}
	webUpdateCacheMu.Unlock()

	writeJSON(w, http.StatusOK, res)
}

func (b *Bridge) checkWebUpdate(ctx context.Context, curVer string) (WebUpdateResult, error) {
	var errs []string
	{
		subCtx, cancel := context.WithTimeout(ctx, 6*time.Second)
		r, err := b.fetchWebUpdateFromCNB(subCtx, curVer)
		cancel()
		if err == nil && r != nil {
			return *r, nil
		}
		if err != nil {
			errs = append(errs, "CNB: "+err.Error())
		}
	}

	{
		subCtx, cancel := context.WithTimeout(ctx, 6*time.Second)
		r, err := b.fetchWebUpdateFromOfficial(subCtx, curVer)
		cancel()
		if err == nil && r != nil {
			return *r, nil
		}
		if err != nil {
			errs = append(errs, "官网: "+err.Error())
		}
	}

	{
		subCtx, cancel := context.WithTimeout(ctx, 7*time.Second)
		r, err := b.fetchWebUpdateFromGitHub(subCtx, curVer)
		cancel()
		if err == nil && r != nil {
			return *r, nil
		}
		if err != nil {
			errs = append(errs, "GitHub: "+err.Error())
		}
	}

	if len(errs) > 0 {
		return WebUpdateResult{}, fmt.Errorf("%s", strings.Join(errs, "；"))
	}
	return WebUpdateResult{
		OK:             true,
		HasRelease:     false,
		HasUpdate:      false,
		CurrentVersion: curVer,
		LatestVersion:  curVer,
		FallbackURLs:   []string{},
		SourceLabel:    "腾讯 CNB",
		HTMLURL:        webUpdateOfficialSiteURL,
	}, nil
}

func (b *Bridge) webUpdateHTTPGet(ctx context.Context, rawURL, accept string) ([]byte, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return nil, err
	}
	if accept != "" {
		req.Header.Set("Accept", accept)
	}
	uaVer := strings.TrimSpace(b.version)
	if uaVer == "" {
		uaVer = "dev"
	}
	req.Header.Set("User-Agent", "AniBox-Web/"+uaVer)

	cli := b.client
	if cli == nil {
		cli = &http.Client{Timeout: 8 * time.Second}
	}
	resp, err := cli.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 2<<20))
	if err != nil {
		return nil, err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("HTTP %d", resp.StatusCode)
	}
	return body, nil
}

func (b *Bridge) fetchWebUpdateFromCNB(ctx context.Context, curVer string) (*WebUpdateResult, error) {
	raw, err := b.webUpdateHTTPGet(ctx, webUpdateCnbManifestURL, "application/json")
	if err != nil {
		return nil, err
	}
	var obj struct {
		Platform     string   `json:"platform"`
		Version      string   `json:"version"`
		Tag          string   `json:"tag"`
		Date         string   `json:"date"`
		PublishedAt  string   `json:"publishedAt"`
		File         string   `json:"file"`
		Size         int64    `json:"size"`
		SHA256       string   `json:"sha256"`
		DownloadURL  string   `json:"downloadUrl"`
		URL          string   `json:"url"`
		CNBURL       string   `json:"cnbUrl"`
		FallbackURLs []string `json:"fallbackUrls"`
		HTMLURL      string   `json:"htmlUrl"`
		Notes        string   `json:"notes"`
	}
	if err := json.Unmarshal(raw, &obj); err != nil {
		return nil, err
	}
	plat := strings.ToLower(strings.TrimSpace(obj.Platform))
	if plat != "" && plat != "web" && plat != "fpk" {
		return nil, fmt.Errorf("platform mismatch: %s", plat)
	}

	ver := extractWebVersion(obj.Version)
	if ver == "" {
		ver = extractWebVersion(obj.File)
	}
	if ver == "" && strings.HasPrefix(strings.ToLower(strings.TrimSpace(obj.Tag)), "web-v") {
		ver = extractWebVersion(obj.Tag)
	}
	if ver == "" {
		return nil, fmt.Errorf("missing version")
	}

	primaryURL := webUpdateFirstNonEmpty(obj.DownloadURL, obj.URL, obj.CNBURL)
	if primaryURL == "" {
		return nil, fmt.Errorf("missing downloadUrl")
	}

	fallbacks := dedupURLs(obj.FallbackURLs, primaryURL)
	tag := strings.TrimSpace(obj.Tag)
	if tag == "" {
		tag = "web-v" + ver
	}
	pub := formatWebUpdateTime(webUpdateFirstNonEmpty(obj.PublishedAt, obj.Date))
	htmlURL := webUpdateFirstNonEmpty(obj.HTMLURL, webUpdateOfficialSiteURL)

	return &WebUpdateResult{
		OK:             true,
		HasRelease:     true,
		HasUpdate:      compareWebVersion(ver, curVer) > 0,
		CurrentVersion: curVer,
		LatestVersion:  ver,
		LatestTag:      tag,
		PublishedAt:    pub,
		File:           strings.TrimSpace(obj.File),
		Size:           obj.Size,
		SHA256:         strings.TrimSpace(obj.SHA256),
		Notes:          trimRuneLen(strings.TrimSpace(obj.Notes), 1600),
		DownloadURL:    primaryURL,
		FallbackURLs:   fallbacks,
		SourceLabel:    "腾讯 CNB",
		HTMLURL:        htmlURL,
	}, nil
}

func (b *Bridge) fetchWebUpdateFromOfficial(ctx context.Context, curVer string) (*WebUpdateResult, error) {
	raw, err := b.webUpdateHTTPGet(ctx, webUpdateOfficialAPIURL, "application/json")
	if err != nil {
		return nil, err
	}
	var root struct {
		OK  bool `json:"ok"`
		Web *struct {
			Tag         string `json:"tag"`
			Version     string `json:"version"`
			FPK         string `json:"fpk"`
			Date        string `json:"date"`
			PublishedAt string `json:"publishedAt"`
			File        string `json:"file"`
			Size        int64  `json:"size"`
			SHA256      string `json:"sha256"`
			URL         string `json:"url"`
			CNBURL      string `json:"cnbUrl"`
			DownloadURL string `json:"downloadUrl"`
			MirrorURL   string `json:"mirrorUrl"`
			GitHubURL   string `json:"githubUrl"`
			Notes       string `json:"notes"`
			HTMLURL     string `json:"htmlUrl"`
		} `json:"web"`
	}
	if err := json.Unmarshal(raw, &root); err != nil {
		return nil, err
	}
	if !root.OK || root.Web == nil {
		return nil, fmt.Errorf("web node unavailable")
	}
	w := root.Web
	ver := extractWebVersion(webUpdateFirstNonEmpty(w.FPK, w.Version, w.File, w.Tag))
	if ver == "" {
		return nil, fmt.Errorf("missing web version")
	}
	cnbURL := webUpdateFirstNonEmpty(w.CNBURL, w.DownloadURL)
	primaryURL := webUpdateFirstNonEmpty(cnbURL, w.URL, w.MirrorURL, w.GitHubURL)
	if primaryURL == "" {
		return nil, fmt.Errorf("missing web download url")
	}
	fallbacks := dedupURLs([]string{cnbURL, w.URL, w.MirrorURL, w.GitHubURL}, primaryURL)

	label := "官网备用"
	lowerURL := strings.ToLower(primaryURL)
	if strings.Contains(lowerURL, "cnb.cool") {
		label = "腾讯 CNB"
	} else if strings.Contains(lowerURL, "github.com") {
		label = "GitHub 兜底"
	}

	tag := strings.TrimSpace(w.Tag)
	if tag == "" {
		tag = "web-v" + ver
	}
	return &WebUpdateResult{
		OK:             true,
		HasRelease:     true,
		HasUpdate:      compareWebVersion(ver, curVer) > 0,
		CurrentVersion: curVer,
		LatestVersion:  ver,
		LatestTag:      tag,
		PublishedAt:    formatWebUpdateTime(webUpdateFirstNonEmpty(w.PublishedAt, w.Date)),
		File:           strings.TrimSpace(w.File),
		Size:           w.Size,
		SHA256:         strings.TrimSpace(w.SHA256),
		Notes:          trimRuneLen(strings.TrimSpace(w.Notes), 1600),
		DownloadURL:    primaryURL,
		FallbackURLs:   fallbacks,
		SourceLabel:    label,
		HTMLURL:        webUpdateFirstNonEmpty(w.HTMLURL, webUpdateOfficialSiteURL),
	}, nil
}

func (b *Bridge) fetchWebUpdateFromGitHub(ctx context.Context, curVer string) (*WebUpdateResult, error) {
	raw, err := b.webUpdateHTTPGet(ctx, webUpdateGitHubAPIURL, "application/vnd.github+json")
	if err != nil {
		return nil, err
	}
	var releases []struct {
		Draft       bool   `json:"draft"`
		TagName     string `json:"tag_name"`
		Name        string `json:"name"`
		HTMLURL     string `json:"html_url"`
		Body        string `json:"body"`
		PublishedAt string `json:"published_at"`
		CreatedAt   string `json:"created_at"`
		Assets      []struct {
			Name               string `json:"name"`
			Size               int64  `json:"size"`
			BrowserDownloadURL string `json:"browser_download_url"`
		} `json:"assets"`
	}
	if err := json.Unmarshal(raw, &releases); err != nil {
		return nil, err
	}

	var best *WebUpdateResult
	for _, rel := range releases {
		if rel.Draft {
			continue
		}
		tag := strings.TrimSpace(rel.TagName)
		title := strings.TrimSpace(rel.Name)
		body := strings.TrimSpace(rel.Body)

		// 标题命中防误报：必须是 Web 端专属 tag 或标题/正文标题行包含 Web 端关键字
		hasWebHeading := strings.HasPrefix(strings.ToLower(tag), "web-v") ||
			reWebTitleLine.MatchString(title) ||
			reWebTitleLine.MatchString(body)
		if !hasWebHeading {
			continue
		}

		// 查找 .fpk 资产（优先 -all.fpk）
		var fpkName, fpkURL string
		var fpkSize int64
		for _, a := range rel.Assets {
			lower := strings.ToLower(strings.TrimSpace(a.Name))
			if !strings.HasSuffix(lower, ".fpk") || strings.TrimSpace(a.BrowserDownloadURL) == "" {
				continue
			}
			if fpkURL == "" || strings.Contains(lower, "-all.fpk") {
				fpkName = strings.TrimSpace(a.Name)
				fpkURL = strings.TrimSpace(a.BrowserDownloadURL)
				fpkSize = a.Size
			}
		}
		if fpkURL == "" {
			continue
		}

		// 版本号提取优先级：.fpk 文件名 → web-v* 专属 tag → Web 端标题行
		ver := extractWebVersion(fpkName)
		if ver == "" && strings.HasPrefix(strings.ToLower(tag), "web-v") {
			ver = extractWebVersion(tag)
		}
		if ver == "" {
			if m := reWebTitleLine.FindString(title + "\n" + body); m != "" {
				ver = extractWebVersion(m)
			}
		}
		if ver == "" {
			continue
		}

		notes := extractWebReleaseNotes(body)
		cand := &WebUpdateResult{
			OK:             true,
			HasRelease:     true,
			HasUpdate:      compareWebVersion(ver, curVer) > 0,
			CurrentVersion: curVer,
			LatestVersion:  ver,
			LatestTag:      tag,
			PublishedAt:    formatWebUpdateTime(webUpdateFirstNonEmpty(rel.PublishedAt, rel.CreatedAt)),
			File:           fpkName,
			Size:           fpkSize,
			Notes:          trimRuneLen(notes, 1600),
			DownloadURL:    fpkURL,
			FallbackURLs:   []string{},
			SourceLabel:    "GitHub 兜底",
			HTMLURL:        webUpdateFirstNonEmpty(rel.HTMLURL, webUpdateReleasesPageURL),
		}
		if best == nil || compareWebVersion(cand.LatestVersion, best.LatestVersion) > 0 {
			best = cand
		}
	}
	if best == nil {
		return nil, fmt.Errorf("no matching web fpk release found")
	}
	return best, nil
}

// extractWebReleaseNotes 从联合发版正文中截取 Web 端章节；若为纯 Web 发版则返回全文。
func extractWebReleaseNotes(body string) string {
	body = strings.TrimSpace(body)
	if body == "" {
		return ""
	}
	lines := strings.Split(body, "\n")
	start := -1
	for i, line := range lines {
		trimmed := strings.TrimSpace(line)
		if reMarkdownHeading.MatchString(trimmed) && reWebTitleLine.MatchString(trimmed) {
			start = i
			break
		}
	}
	if start < 0 {
		return body
	}
	end := len(lines)
	for i := start + 1; i < len(lines); i++ {
		trimmed := strings.TrimSpace(lines[i])
		if strings.HasPrefix(trimmed, "## ") || trimmed == "---" {
			end = i
			break
		}
	}
	return strings.TrimSpace(strings.Join(lines[start:end], "\n"))
}

func extractWebVersion(s string) string {
	m := reWebVersion.FindStringSubmatch(strings.TrimSpace(s))
	if len(m) >= 2 {
		return m[1]
	}
	return ""
}

func compareWebVersion(a, b string) int {
	pa := parseVerParts(a)
	pb := parseVerParts(b)
	n := len(pa)
	if len(pb) > n {
		n = len(pb)
	}
	for i := 0; i < n; i++ {
		va, vb := 0, 0
		if i < len(pa) {
			va = pa[i]
		}
		if i < len(pb) {
			vb = pb[i]
		}
		if va != vb {
			if va > vb {
				return 1
			}
			return -1
		}
	}
	return 0
}

func parseVerParts(v string) []int {
	v = strings.TrimSpace(strings.TrimPrefix(strings.TrimPrefix(v, "v"), "V"))
	if v == "" {
		return nil
	}
	segs := strings.Split(v, ".")
	out := make([]int, 0, len(segs))
	for _, seg := range segs {
		numStr := ""
		for _, ch := range seg {
			if ch >= '0' && ch <= '9' {
				numStr += string(ch)
			} else {
				break
			}
		}
		n, _ := strconv.Atoi(numStr)
		out = append(out, n)
	}
	return out
}

func webUpdateFirstNonEmpty(vals ...string) string {
	for _, v := range vals {
		if t := strings.TrimSpace(v); t != "" {
			return t
		}
	}
	return ""
}

func dedupURLs(urls []string, exclude string) []string {
	seen := map[string]struct{}{}
	if exclude != "" {
		seen[exclude] = struct{}{}
	}
	out := make([]string, 0, len(urls))
	for _, raw := range urls {
		u := strings.TrimSpace(raw)
		if u == "" {
			continue
		}
		if _, ok := seen[u]; ok {
			continue
		}
		seen[u] = struct{}{}
		out = append(out, u)
	}
	return out
}

func formatWebUpdateTime(raw string) string {
	s := strings.TrimSpace(raw)
	if s == "" {
		return ""
	}
	if t, err := time.Parse(time.RFC3339, s); err == nil {
		return t.Local().Format("2006-01-02 15:04")
	}
	if len(s) >= 10 {
		return s[:10]
	}
	return s
}

func trimRuneLen(s string, max int) string {
	if max <= 0 {
		return ""
	}
	rs := []rune(s)
	if len(rs) <= max {
		return s
	}
	return string(rs[:max]) + "…"
}
