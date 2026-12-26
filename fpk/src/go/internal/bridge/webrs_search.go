// Package bridge —— webrs_search.go：在线源规则列表、单源/多源并发检索、SSE 流式检索、选集与直链解析。
//
// 1:1 对齐桌面 Rust src-tauri/src/webrs/search.rs + sniff.rs HTTP/API 通道：
//   · webrs_rules / webrs_add_rule / webrs_remove_rule；
//   · webrs_search / webrs_search_multi（并发 + 每源 8s 超时 + sorani 置顶）+ SSE /app/anibox/api/bridge/webrs/search-stream；
//   · webrs_chapters（api nested / api delimited / xpath / tvbox-xml / tvbox-t4）；
//   · webrs_resolve（sorani 官方 API 直出 / T4 解析 / 直链短路 / HTTP 正则 + player_aaaa + legacy iframe，并自动签发同源流代理 URL）。
package bridge

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

type webrsSearchHit struct {
	Name string `json:"name"`
	URL  string `json:"url"`
}

type webrsParsedRoad struct {
	Name     string
	Episodes []webrsSearchHit
}

var errWebrsCaptcha = errors.New("需要人机验证")

func webrsAPIRequest(ctx context.Context, rule *WebrsRule, reqCfg *WebrsAPIRequest, ph [][2]string) (string, error) {
	ua := webrsRuleUA(rule)
	ref := webrsRuleReferer(rule)
	rawURL := strings.TrimSpace(reqCfg.URL)
	for _, p := range ph {
		rawURL = strings.ReplaceAll(rawURL, p[0], p[1])
	}
	if !strings.HasPrefix(rawURL, "http://") && !strings.HasPrefix(rawURL, "https://") {
		joined, ok := webrsJoinURL(rule.effectiveBaseURL(), rawURL)
		if !ok {
			return "", fmt.Errorf("模板 URL 无法拼接: %s", rawURL)
		}
		rawURL = joined
	}

	isPost := strings.EqualFold(strings.TrimSpace(reqCfg.Method), "POST")
	var bodyReader io.Reader
	contentType := ""
	if isPost {
		if strings.EqualFold(strings.TrimSpace(reqCfg.BodyType), "json") {
			raw, _ := json.Marshal(reqCfg.bodyJSON(ph))
			bodyReader = bytes.NewReader(raw)
			contentType = "application/json"
		} else {
			form := url.Values{}
			for _, kv := range reqCfg.queryPairs(ph) {
				form.Add(kv[0], kv[1])
			}
			bodyReader = strings.NewReader(form.Encode())
			contentType = "application/x-www-form-urlencoded"
		}
	} else {
		u, err := url.Parse(rawURL)
		if err != nil {
			return "", fmt.Errorf("URL 解析失败: %w", err)
		}
		q := u.Query()
		for _, kv := range reqCfg.queryPairs(ph) {
			q.Add(kv[0], kv[1])
		}
		u.RawQuery = q.Encode()
		rawURL = u.String()
	}

	method := http.MethodGet
	if isPost {
		method = http.MethodPost
	}
	req, err := http.NewRequestWithContext(ctx, method, rawURL, bodyReader)
	if err != nil {
		return "", fmt.Errorf("构造请求失败: %w", err)
	}
	req.Header.Set("User-Agent", ua)
	if ref != "" {
		req.Header.Set("Referer", ref)
	}
	if contentType != "" {
		req.Header.Set("Content-Type", contentType)
	}
	for k, v := range reqCfg.Headers {
		if strings.TrimSpace(k) != "" {
			req.Header.Set(k, v)
		}
	}

	resp, err := webrsHTTP().Do(req)
	if err != nil {
		return "", fmt.Errorf("请求失败 %s: %w", rawURL, err)
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(io.LimitReader(resp.Body, 8*1024*1024))
	if err != nil {
		return "", fmt.Errorf("读取响应失败: %w", err)
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return "", fmt.Errorf("请求返回 HTTP %d: %s", resp.StatusCode, rawURL)
	}
	return string(data), nil
}

func webrsFetchTextCtx(ctx context.Context, rawURL, ua, referer string) (*webrsHTTPResp, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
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

func parseWebrsXPathSearchItems(rule *WebrsRule, htmlText string) ([]webrsSearchHit, error) {
	if strings.TrimSpace(rule.SearchList) == "" {
		return nil, fmt.Errorf("规则缺少 searchList")
	}
	doc := parseWebrsHTML(htmlText)
	list, err := evalWebrsXPathNodes(doc, []*htmlNode{doc}, rule.SearchList)
	if err != nil {
		return nil, fmt.Errorf("searchList 选择器失败：%w", err)
	}
	out := make([]webrsSearchHit, 0, minInt(len(list), 60))
	limit := len(list)
	if limit > 60 {
		limit = 60
	}
	for _, nd := range list[:limit] {
		nameRes, err := evalWebrsXPath(doc, []*htmlNode{nd}, rule.SearchName)
		if err != nil {
			return nil, fmt.Errorf("searchName 选择器失败：%w", err)
		}
		name := ""
		if nameRes.IsStr && len(nameRes.Strs) > 0 {
			name = nameRes.Strs[0]
		} else if len(nameRes.Nodes) > 0 {
			name = nameRes.Nodes[0].textContent()
		}
		hrefRes, err := evalWebrsXPath(doc, []*htmlNode{nd}, rule.SearchResult)
		if err != nil {
			return nil, fmt.Errorf("searchResult 选择器失败：%w", err)
		}
		href := ""
		if hrefRes.IsStr && len(hrefRes.Strs) > 0 {
			href = hrefRes.Strs[0]
		} else if len(hrefRes.Nodes) > 0 {
			href, _ = hrefRes.Nodes[0].attr("href")
		}
		name = strings.TrimSpace(name)
		if name == "" {
			continue
		}
		full, ok := webrsJoinURL(rule.effectiveBaseURL(), href)
		if !ok {
			continue
		}
		out = append(out, webrsSearchHit{Name: name, URL: full})
	}
	return out, nil
}

func ruleSearchOne(ctx context.Context, rule *WebrsRule, keyword string) ([]webrsSearchHit, error) {
	ua := webrsRuleUA(rule)
	ref := webrsRuleReferer(rule)
	mode := strings.ToLower(strings.TrimSpace(rule.SearchMode))

	if mode == "tvbox-xml" {
		if rule.TvboxConfig == nil {
			return nil, fmt.Errorf("XML 规则缺少 tvboxConfig")
		}
		return tvboxXMLSearch(rule.TvboxConfig.API, keyword, ua, ref)
	}
	if mode == "tvbox-t4" {
		if rule.TvboxConfig == nil {
			return nil, fmt.Errorf("T4 规则缺少 tvboxConfig")
		}
		return tvboxT4Search(rule.TvboxConfig.API, rule.TvboxConfig.Ext, keyword, ua, ref)
	}
	if mode == "tvbox-drpy" {
		return nil, fmt.Errorf("Web 端暂不支持 drpy JS 沙箱源")
	}

	if mode == "api" {
		if rule.SearchAPIConfig == nil {
			return nil, fmt.Errorf("规则缺少 searchApiConfig")
		}
		body, err := webrsAPIRequest(ctx, rule, &rule.SearchAPIConfig.Request, [][2]string{{"@keyword", keyword}})
		if err != nil {
			return nil, err
		}
		var v any
		if err := json.Unmarshal([]byte(strings.TrimSpace(body)), &v); err != nil {
			return nil, fmt.Errorf("API 搜索返回的不是 JSON: %w", err)
		}
		list, ok := webrsJSONPath(v, rule.SearchAPIConfig.ListPath)
		if !ok {
			return nil, fmt.Errorf("listPath 解析失败")
		}
		out := make([]webrsSearchHit, 0, len(list))
		for _, item := range list {
			name, _ := webrsJSONPathStr(item, rule.SearchAPIConfig.NamePath)
			src, _ := webrsJSONPathStr(item, rule.SearchAPIConfig.SourcePath)
			if name == "" || src == "" {
				continue
			}
			out = append(out, webrsSearchHit{Name: name, URL: src})
		}
		return out, nil
	}

	// XPath 模式
	if strings.TrimSpace(rule.SearchURL) == "" || strings.TrimSpace(rule.SearchList) == "" {
		return nil, fmt.Errorf("规则缺少 searchURL/searchList")
	}
	encoded := url.QueryEscape(keyword)
	targetURL := strings.ReplaceAll(rule.SearchURL, "@keyword", encoded)
	resp, err := webrsFetchTextCtx(ctx, targetURL, ua, ref)
	if err != nil {
		return nil, err
	}
	if resp.Status < 200 || resp.Status >= 300 {
		if webrsDetectsCaptcha(resp, rule.AntiCrawlerConfig) {
			return nil, errWebrsCaptcha
		}
		return nil, fmt.Errorf("请求返回 HTTP %d: %s", resp.Status, targetURL)
	}
	if webrsDetectsCaptcha(resp, rule.AntiCrawlerConfig) {
		return nil, errWebrsCaptcha
	}
	return parseWebrsXPathSearchItems(rule, resp.Body)
}

func runSingleWebrsGroup(parentCtx context.Context, rule WebrsRule, keyword string) map[string]any {
	ctx, cancel := context.WithTimeout(parentCtx, 8*time.Second)
	defer cancel()
	items, err := ruleSearchOne(ctx, &rule, keyword)
	if err != nil {
		if errors.Is(err, errWebrsCaptcha) {
			return map[string]any{"name": rule.Name, "status": "captcha", "error": "需要人机验证（Web 端无内置浏览器验证，可切换青空或影视采集源）", "items": []any{}}
		}
		if errors.Is(ctx.Err(), context.DeadlineExceeded) {
			return map[string]any{"name": rule.Name, "status": "error", "error": "超时", "items": []any{}}
		}
		return map[string]any{"name": rule.Name, "status": "error", "error": err.Error(), "items": []any{}}
	}
	if len(items) == 0 {
		return map[string]any{"name": rule.Name, "status": "empty", "error": "", "items": []any{}}
	}
	if len(items) > 20 {
		items = items[:20]
	}
	return map[string]any{"name": rule.Name, "status": "ok", "error": "", "items": items}
}

func sortWebrsGroups(groups []map[string]any) {
	rank := func(g map[string]any) int {
		name := strOf(g["name"])
		st := strOf(g["status"])
		isSorani := strings.EqualFold(name, "sorani")
		if isSorani && st == "ok" {
			return 0
		}
		if st == "ok" {
			return 1
		}
		if isSorani {
			return 2
		}
		return 3
	}
	sort.Slice(groups, func(i, j int) bool {
		ri, rj := rank(groups[i]), rank(groups[j])
		if ri != rj {
			return ri < rj
		}
		return strOf(groups[i]["name"]) < strOf(groups[j]["name"])
	})
}

func filterWebrsRulesByNames(all []WebrsRule, names []string) []WebrsRule {
	if len(names) == 0 {
		return all
	}
	want := make(map[string]bool, len(names))
	for _, n := range names {
		want[strings.ToLower(strings.TrimSpace(n))] = true
	}
	out := make([]WebrsRule, 0, len(names))
	for _, r := range all {
		if want[strings.ToLower(r.Name)] {
			out = append(out, r)
		}
	}
	return out
}

// ───────────────────────── desktop/invoke 命令 ─────────────────────────

func (b *Bridge) webrsCmdRules() (any, error) {
	rules, err := b.loadWebrsRules()
	if err != nil {
		return nil, err
	}
	out := make([]map[string]any, 0, len(rules))
	for _, r := range rules {
		out = append(out, map[string]any{
			"name":    r.Name,
			"version": r.Version,
			"mode":    r.SearchMode,
			"kind":    r.groupKind(),
		})
	}
	return out, nil
}

func (b *Bridge) webrsCmdSearch(a map[string]any) (any, error) {
	ruleName := strings.TrimSpace(strOf(a["ruleName"]))
	if ruleName == "" {
		ruleName = strings.TrimSpace(strOf(a["rule_name"]))
	}
	keyword := strings.TrimSpace(strOf(a["keyword"]))
	if keyword == "" {
		return nil, fmt.Errorf("搜索词为空")
	}
	rules, err := b.loadWebrsRules()
	if err != nil {
		return nil, err
	}
	rule, err := findWebrsRule(rules, ruleName)
	if err != nil {
		return nil, err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 12*time.Second)
	defer cancel()
	items, err := ruleSearchOne(ctx, rule, keyword)
	if err != nil {
		return nil, err
	}
	if len(items) == 0 {
		return nil, fmt.Errorf("没有搜到结果，换个源或换关键词试试")
	}
	return items, nil
}

func (b *Bridge) webrsCmdSearchMulti(a map[string]any) (any, error) {
	keyword := strings.TrimSpace(strOf(a["keyword"]))
	if keyword == "" {
		return nil, fmt.Errorf("搜索词为空")
	}
	var names []string
	if rawList, ok := a["rules"].([]any); ok {
		for _, x := range rawList {
			if s := strings.TrimSpace(strOf(x)); s != "" {
				names = append(names, s)
			}
		}
	}
	all, err := b.loadWebrsRules()
	if err != nil {
		return nil, err
	}
	picked := filterWebrsRulesByNames(all, names)
	if len(picked) == 0 {
		return nil, fmt.Errorf("没有已启用的源，请先勾选启用")
	}

	results := make([]map[string]any, len(picked))
	var wg sync.WaitGroup
	sem := make(chan struct{}, 8)
	for i, rule := range picked {
		wg.Add(1)
		go func(idx int, r WebrsRule) {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			results[idx] = runSingleWebrsGroup(context.Background(), r, keyword)
		}(i, rule)
	}
	wg.Wait()
	sortWebrsGroups(results)
	return results, nil
}

// handleWebrsSearchStream 提供 SSE 实时流式多源搜索（对齐桌面 webrs-search-chunk 体验）。
func (b *Bridge) handleWebrsSearchStream(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var reqBody struct {
		Keyword string   `json:"keyword"`
		Rules   []string `json:"rules"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 512*1024)).Decode(&reqBody); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json: "+err.Error())
		return
	}
	keyword := strings.TrimSpace(reqBody.Keyword)
	if keyword == "" {
		writeErr(w, http.StatusBadRequest, "搜索词为空")
		return
	}
	all, err := b.loadWebrsRules()
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	picked := filterWebrsRulesByNames(all, reqBody.Rules)
	if len(picked) == 0 {
		writeErr(w, http.StatusBadRequest, "没有已启用的源，请先勾选启用")
		return
	}

	w.Header().Set("Content-Type", "text/event-stream; charset=utf-8")
	w.Header().Set("Cache-Control", "no-cache, no-transform")
	w.Header().Set("Connection", "keep-alive")
	w.Header().Set("X-Accel-Buffering", "no")
	flusher, _ := w.(http.Flusher)

	total := len(picked)
	ch := make(chan map[string]any, total)
	ctx := r.Context()
	sem := make(chan struct{}, 8)

	var wg sync.WaitGroup
	for _, rule := range picked {
		wg.Add(1)
		go func(rl WebrsRule) {
			defer wg.Done()
			select {
			case sem <- struct{}{}:
				defer func() { <-sem }()
			case <-ctx.Done():
				return
			}
			res := runSingleWebrsGroup(ctx, rl, keyword)
			select {
			case ch <- res:
			case <-ctx.Done():
			}
		}(rule)
	}
	go func() {
		wg.Wait()
		close(ch)
	}()

	done := 0
	var allGroups []map[string]any
	for g := range ch {
		done++
		allGroups = append(allGroups, g)
		payload, _ := json.Marshal(map[string]any{
			"group": g,
			"done":  done,
			"total": total,
		})
		_, _ = fmt.Fprintf(w, "event: chunk\ndata: %s\n\n", payload)
		if flusher != nil {
			flusher.Flush()
		}
	}
	sortWebrsGroups(allGroups)
	donePayload, _ := json.Marshal(map[string]any{"groups": allGroups, "done": done, "total": total})
	_, _ = fmt.Fprintf(w, "event: done\ndata: %s\n\n", donePayload)
	if flusher != nil {
		flusher.Flush()
	}
}

func (b *Bridge) webrsCmdAddRule(a map[string]any) (any, error) {
	raw := strings.TrimSpace(strOf(a["jsonText"]))
	if raw == "" {
		raw = strings.TrimSpace(strOf(a["json_text"]))
	}
	var obj map[string]any
	if err := json.Unmarshal([]byte(raw), &obj); err != nil {
		return nil, fmt.Errorf("不是合法 JSON: %w", err)
	}
	name, err := webrsSafeRuleName(strOf(obj["name"]))
	if err != nil {
		return nil, fmt.Errorf("规则缺少合法的 name 字段")
	}
	var parsed WebrsRule
	if err := json.Unmarshal([]byte(raw), &parsed); err != nil {
		return nil, fmt.Errorf("规则字段不合法: %w", err)
	}
	for _, dir := range []string{b.webrsRulesDir(), b.webrsMaccmsDir()} {
		if _, err := os.Stat(filepath.Join(dir, name+".json")); err == nil {
			return nil, fmt.Errorf("规则「%s」已存在，请先删掉再加", name)
		}
	}
	targetDir := b.webrsRulesDir()
	if isWebrsMaccmsRaw(obj) {
		targetDir = b.webrsMaccmsDir()
	}
	pretty, err := json.MarshalIndent(obj, "", "  ")
	if err != nil {
		return nil, err
	}
	if err := os.WriteFile(filepath.Join(targetDir, name+".json"), pretty, 0o644); err != nil {
		return nil, fmt.Errorf("写入规则失败: %w", err)
	}
	return name, nil
}

func (b *Bridge) webrsCmdRemoveRule(a map[string]any) (any, error) {
	rawName := strOf(a["ruleName"])
	if rawName == "" {
		rawName = strOf(a["rule_name"])
	}
	name, err := webrsSafeRuleName(rawName)
	if err != nil {
		return nil, err
	}
	for _, dir := range []string{b.webrsMaccmsDir(), b.webrsRulesDir()} {
		p := filepath.Join(dir, name+".json")
		if _, err := os.Stat(p); err == nil {
			if err := os.Remove(p); err != nil {
				return nil, fmt.Errorf("删除失败: %w", err)
			}
			return map[string]any{"ok": true}, nil
		}
	}
	return nil, fmt.Errorf("没找到源「%s」", name)
}

func parseDelimitedRoads(names, episodes, roadSep, epSep, fieldSep string) []webrsParsedRoad {
	if strings.TrimSpace(episodes) == "" || roadSep == "" || epSep == "" || fieldSep == "" {
		return nil
	}
	var roadNames []string
	if strings.TrimSpace(names) != "" {
		roadNames = strings.Split(names, roadSep)
	}
	var out []webrsParsedRoad
	for idx, grp := range strings.Split(episodes, roadSep) {
		var eps []webrsSearchHit
		for _, entry := range strings.Split(grp, epSep) {
			entry = strings.TrimSpace(entry)
			if entry == "" {
				continue
			}
			pos := strings.Index(entry, fieldSep)
			if pos < 0 {
				continue
			}
			epName := strings.TrimSpace(entry[:pos])
			epURL := strings.TrimSpace(entry[pos+len(fieldSep):])
			if epURL == "" {
				continue
			}
			if epName == "" {
				epName = fmt.Sprintf("第%d集", len(eps)+1)
			}
			eps = append(eps, webrsSearchHit{Name: epName, URL: epURL})
		}
		if len(eps) == 0 {
			continue
		}
		rName := ""
		if idx < len(roadNames) {
			rName = strings.TrimSpace(roadNames[idx])
		}
		if rName == "" {
			rName = fmt.Sprintf("线路 %d", len(out)+1)
		}
		out = append(out, webrsParsedRoad{Name: rName, Episodes: eps})
	}
	return out
}

func (b *Bridge) webrsCmdChapters(a map[string]any) (any, error) {
	ruleName := strings.TrimSpace(strOf(a["ruleName"]))
	if ruleName == "" {
		ruleName = strings.TrimSpace(strOf(a["rule_name"]))
	}
	rawURL := strings.TrimSpace(strOf(a["url"]))
	rules, err := b.loadWebrsRules()
	if err != nil {
		return nil, err
	}
	rule, err := findWebrsRule(rules, ruleName)
	if err != nil {
		return nil, err
	}
	ua := webrsRuleUA(rule)
	ref := webrsRuleReferer(rule)
	mode := strings.ToLower(strings.TrimSpace(rule.ChapterMode))

	if mode == "tvbox-xml" {
		if rule.TvboxConfig == nil {
			return nil, fmt.Errorf("XML 规则缺少 tvboxConfig")
		}
		return tvboxXMLChapters(rule.TvboxConfig.API, rawURL, ua, ref)
	}
	if mode == "tvbox-t4" {
		if rule.TvboxConfig == nil {
			return nil, fmt.Errorf("T4 规则缺少 tvboxConfig")
		}
		return tvboxT4Chapters(rule.TvboxConfig.API, rule.TvboxConfig.Ext, rawURL, ua, ref)
	}
	if mode == "tvbox-drpy" {
		return nil, fmt.Errorf("Web 端暂不支持 drpy JS 沙箱源")
	}

	if mode == "api" {
		if rule.ChapterAPIConfig == nil {
			return nil, fmt.Errorf("规则缺少 chapterApiConfig")
		}
		cfg := rule.ChapterAPIConfig
		if rawURL == "" {
			return nil, fmt.Errorf("缺少资源 id")
		}
		ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cancel()

		if strings.EqualFold(strings.TrimSpace(cfg.Format), "delimited") {
			if strings.TrimSpace(cfg.RoadEpisodesPath) == "" {
				return nil, fmt.Errorf("delimited 选集缺少 roadEpisodesPath")
			}
			body, err := webrsAPIRequest(ctx, rule, &cfg.Request, [][2]string{{"@source", rawURL}})
			if err != nil {
				return nil, err
			}
			var v any
			if err := json.Unmarshal([]byte(strings.TrimSpace(body)), &v); err != nil {
				return nil, fmt.Errorf("API 选集返回的不是 JSON: %w", err)
			}
			names := ""
			if strings.TrimSpace(cfg.RoadNamesPath) != "" {
				names, _ = webrsJSONPathStr(v, cfg.RoadNamesPath)
			}
			epsStr, ok := webrsJSONPathStr(v, cfg.RoadEpisodesPath)
			if !ok {
				return nil, fmt.Errorf("roadEpisodesPath 解析失败")
			}
			parsed := parseDelimitedRoads(names, epsStr, cfg.RoadSeparator, cfg.EpisodeSeparator, cfg.FieldSeparator)
			var roads []map[string]any
			for _, rd := range parsed {
				var eps []map[string]any
				for _, ep := range rd.Episodes {
					eurl := ep.URL
					if strings.TrimSpace(cfg.EpisodePage.URL) != "" {
						eurl = strings.ReplaceAll(strings.ReplaceAll(cfg.EpisodePage.URL, "@source", rawURL), "@episodeUrl", ep.URL)
					}
					if eurl == "" {
						continue
					}
					eps = append(eps, map[string]any{"name": ep.Name, "url": eurl})
				}
				if len(eps) > 0 {
					roads = append(roads, map[string]any{"name": rd.Name, "index": len(roads), "episodes": eps})
				}
			}
			if len(roads) == 0 {
				return nil, fmt.Errorf("没解析到播放线路（delimited 选集）")
			}
			return map[string]any{"roads": roads, "pageUrl": rawURL}, nil
		}

		// nested API（sorani / xfdmnext）
		body, err := webrsAPIRequest(ctx, rule, &cfg.Request, [][2]string{{"@source", rawURL}})
		if err != nil {
			return nil, err
		}
		var v any
		if err := json.Unmarshal([]byte(strings.TrimSpace(body)), &v); err != nil {
			return nil, fmt.Errorf("API 选集返回的不是 JSON: %w", err)
		}
		roadsRaw, ok := webrsJSONPath(v, cfg.RoadsPath)
		if !ok {
			return nil, fmt.Errorf("roadsPath 解析失败")
		}
		var roads []map[string]any
		for _, rdRaw := range roadsRaw {
			rName := ""
			if strings.TrimSpace(cfg.RoadNamePath) != "" {
				rName, _ = webrsJSONPathStr(rdRaw, cfg.RoadNamePath)
			}
			epsRaw, _ := webrsJSONPath(rdRaw, cfg.EpisodesPath)
			var eps []map[string]any
			for _, epRaw := range epsRaw {
				eName, _ := webrsJSONPathStr(epRaw, cfg.EpisodeNamePath)
				eURL, _ := webrsJSONPathStr(epRaw, cfg.EpisodeURLPath)
				if eURL == "" {
					continue
				}
				page := strings.ReplaceAll(strings.ReplaceAll(cfg.EpisodePage.URL, "@source", rawURL), "@episodeUrl", eURL)
				if page == "" {
					continue
				}
				if eName == "" {
					eName = fmt.Sprintf("第%d集", len(eps)+1)
				}
				eps = append(eps, map[string]any{"name": eName, "url": page})
			}
			if len(eps) == 0 {
				continue
			}
			if rName == "" {
				rName = fmt.Sprintf("线路 %d", len(roads)+1)
			}
			roads = append(roads, map[string]any{"name": rName, "index": len(roads), "episodes": eps})
		}
		if len(roads) == 0 {
			return nil, fmt.Errorf("没解析到播放线路（api 选集）")
		}
		return map[string]any{"roads": roads, "pageUrl": rawURL}, nil
	}

	// XPath 模式
	if strings.TrimSpace(rule.ChapterRoads) == "" || strings.TrimSpace(rule.ChapterResult) == "" {
		return nil, fmt.Errorf("规则缺少 chapterRoads/chapterResult")
	}
	pageURL, ok := webrsJoinURL(rule.effectiveBaseURL(), rawURL)
	if !ok {
		return nil, fmt.Errorf("详情页 URL 无效")
	}
	resp, err := webrsFetchText(pageURL, ua, ref)
	if err != nil {
		return nil, err
	}
	if resp.Status < 200 || resp.Status >= 300 {
		return nil, fmt.Errorf("请求返回 HTTP %d: %s", resp.Status, pageURL)
	}
	doc := parseWebrsHTML(resp.Body)
	roadNodes, err := evalWebrsXPathNodes(doc, []*htmlNode{doc}, rule.ChapterRoads)
	if err != nil {
		return nil, fmt.Errorf("chapterRoads 选择器失败：%w", err)
	}
	if len(roadNodes) == 0 {
		return nil, fmt.Errorf("未解析到播放线路（该站可能依赖动态脚本加载，建议切换青空或采集源）")
	}
	var roads []map[string]any
	for ri, rd := range roadNodes {
		epRes, err := evalWebrsXPath(doc, []*htmlNode{rd}, rule.ChapterResult)
		if err != nil || epRes.IsStr {
			continue
		}
		var eps []map[string]any
		limit := len(epRes.Nodes)
		if limit > 500 {
			limit = 500
		}
		for ei, epNode := range epRes.Nodes[:limit] {
			href, hasHref := epNode.attr("href")
			if !hasHref {
				continue
			}
			full, ok := webrsJoinURL(pageURL, href)
			if !ok {
				continue
			}
			name := strings.Join(strings.Fields(epNode.textContent()), "")
			if name == "" {
				name = fmt.Sprintf("第%d集", ei+1)
			}
			eps = append(eps, map[string]any{"name": name, "url": full})
		}
		if len(eps) > 0 {
			roads = append(roads, map[string]any{
				"name":     fmt.Sprintf("线路 %d", len(roads)+1),
				"index":    ri,
				"episodes": eps,
			})
		}
	}
	if len(roads) == 0 {
		return nil, fmt.Errorf("线路里没有可用选集")
	}
	return map[string]any{"roads": roads, "pageUrl": pageURL}, nil
}

func (b *Bridge) webrsCmdResolve(a map[string]any) (any, error) {
	ruleName := strings.TrimSpace(strOf(a["ruleName"]))
	if ruleName == "" {
		ruleName = strings.TrimSpace(strOf(a["rule_name"]))
	}
	rawURL := strings.TrimSpace(strOf(a["url"]))
	rules, err := b.loadWebrsRules()
	if err != nil {
		return nil, err
	}
	rule, err := findWebrsRule(rules, ruleName)
	if err != nil {
		return nil, err
	}
	ua := webrsRuleUA(rule)
	ref := webrsRuleReferer(rule)
	outRef := webrsPlayReferer(rule)

	finish := func(mediaURL, referer, userAgent, via string) map[string]any {
		proxyURL, kind := b.issueWebrsStreamProxyURL(mediaURL, referer, userAgent)
		return map[string]any{
			"url":        mediaURL,
			"proxyUrl":   proxyURL,
			"streamKind": kind,
			"referer":    referer,
			"ua":         userAgent,
			"via":        via,
		}
	}

	resolvedTarget := rawURL
	if rule.TvboxConfig != nil && rule.TvboxConfig.Kind == "t4" {
		target, rRef, rUA, needsParse, err := tvboxT4ResolvePlay(rule.TvboxConfig.API, rule.TvboxConfig.Ext, rawURL, ua, outRef)
		if err != nil {
			return nil, err
		}
		if !needsParse {
			return finish(target, rRef, rUA, "t4"), nil
		}
		resolvedTarget = target
		outRef = rRef
		ua = rUA
	}

	pageURL, ok := webrsJoinURL(rule.effectiveBaseURL(), resolvedTarget)
	if !ok {
		return nil, fmt.Errorf("播放页 URL 无效")
	}

	// 青空次元（sorani）：直接调用官方播放 API 直出 m3u8
	if strings.EqualFold(rule.Name, "sorani") {
		playURL, err := b.resolveSoraniEpisodePlayURL(pageURL)
		if err != nil {
			return nil, err
		}
		r := outRef
		if r == "" {
			r = soraniSiteBaseURL + "/"
		}
		return finish(playURL, r, ua, "sorani"), nil
	}

	// 媒体直链短路（苹果CMS / 采集源多直接返回 .m3u8/.mp4）
	if isWebrsMediaDirectURL(pageURL) {
		return finish(pageURL, outRef, ua, "direct"), nil
	}

	// HTTP 源码直解（player_aaaa / 正则 / legacy iframe）
	resp, err := webrsFetchText(pageURL, ua, ref)
	if err == nil && resp.Status >= 200 && resp.Status < 300 {
		if hit := extractWebrsMediaFromHTML(resp.Body, pageURL); hit != "" {
			return finish(hit, outRef, ua, "http"), nil
		}
		if inner := firstWebrsIframeSrc(resp.Body, pageURL); inner != "" {
			if r2, err2 := webrsFetchText(inner, ua, pageURL); err2 == nil && r2.Status >= 200 && r2.Status < 300 {
				if hit := extractWebrsMediaFromHTML(r2.Body, inner); hit != "" {
					return finish(hit, outRef, ua, "legacy"), nil
				}
			}
		}
	}

	return nil, fmt.Errorf("未能从该网页直接提取到视频流（该站点可能依赖前端 JS 混淆嗅探或人机验证，建议切换青空或影视采集源）")
}
