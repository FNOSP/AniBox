// desktop_misc.go —— [lc-2548] 杂项桌面命令网页版：feedback_list / iptv_sources_test /
// bgm_person / bgm_person_works。
package bridge

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"sync"
	"time"
)

// ───────────────────────── feedback_list（feedback.rs 照抄） ─────────────────────────

const feedbackBase = "https://stats.690075.xyz"

func (b *Bridge) handleFeedbackList() (any, error) {
	// 本地索引（config 键 feedback_index；桌面 app_data_dir/feedback.json）
	raw := getSetting(b.cfg, "feedback_index")
	var local []map[string]any
	if raw != "" {
		_ = json.Unmarshal([]byte(raw), &local)
	}
	if len(local) == 0 {
		return []any{}, nil
	}
	// 前 20 条查远端（网络失败整体忽略）
	ids := []string{}
	for i, it := range local {
		if i >= 20 {
			break
		}
		ids = append(ids, url.QueryEscape(strOf(it["id"])))
	}
	remote := map[string]map[string]any{}
	if len(ids) > 0 {
		req, _ := http.NewRequest(http.MethodGet, feedbackBase+"/feedback/mine?ids="+strings.Join(ids, ","), nil)
		req.Header.Set("User-Agent", "AniBox/0.1")
		client := &http.Client{Timeout: 15 * time.Second}
		if resp, err := client.Do(req); err == nil {
			body, _ := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
			_ = resp.Body.Close()
			var v struct {
				OK    bool             `json:"ok"`
				Items []map[string]any `json:"items"`
			}
			if json.Unmarshal(body, &v) == nil && v.OK {
				for _, it := range v.Items {
					remote[strOf(it["id"])] = it
				}
			}
		}
	}
	out := []map[string]any{}
	for _, it := range local {
		id := strOf(it["id"])
		row := map[string]any{
			"id": id, "ts": it["ts"], "title": it["title"],
			"status": "unknown", "updated": nil, "lastRole": nil, "lastTs": nil,
		}
		if r, ok := remote[id]; ok {
			if s := strOr(r["status"], ""); s != "" {
				row["status"] = s
			}
			row["updated"] = r["updated"]
			row["lastRole"] = r["lastRole"]
			row["lastTs"] = r["lastTs"]
		}
		out = append(out, row)
	}
	return out, nil
}

// ───────────────────────── iptv_sources_test（iptv.rs 照抄） ─────────────────────────

func (b *Bridge) handleIptvSourcesTest(arg map[string]any) (any, error) {
	sources := []string{}
	if arr, ok := arg["sources"].([]any); ok {
		for _, s := range arr {
			if v, err := iptvNormalizeSource(strOf(s)); err == nil {
				sources = append(sources, v)
			}
		}
	}
	if len(sources) == 0 {
		sources = []string{iptvDefaultSource}
	}
	type resT struct {
		ok   bool
		n    int
		g    int
		err  string
	}
	client := &http.Client{Timeout: 15 * time.Second}
	results := make([]resT, len(sources))
	var wg sync.WaitGroup
	for i, src := range sources {
		wg.Add(1)
		go func(i int, src string) {
			defer wg.Done()
			req, e := http.NewRequest(http.MethodGet, src, nil)
			if e != nil {
				results[i] = resT{err: e.Error()}
				return
			}
			req.Header.Set("User-Agent", "AniBox/1.0")
			resp, e := client.Do(req)
			if e != nil {
				results[i] = resT{err: e.Error()}
				return
			}
			raw, _ := io.ReadAll(io.LimitReader(resp.Body, 24<<20))
			_ = resp.Body.Close()
			if resp.StatusCode >= 400 {
				results[i] = resT{err: fmt.Sprintf("HTTP %d", resp.StatusCode)}
				return
			}
			text := string(raw)
			if !strings.Contains(text, "#EXTINF") {
				results[i] = resT{err: "不是 m3u"}
				return
			}
			g := iptvParseM3U(text)
			total, groups := 0, 0
			for _, chans := range g {
				total += len(chans)
				groups++
			}
			if total == 0 {
				results[i] = resT{err: "解析为空"}
				return
			}
			results[i] = resT{ok: true, n: total, g: groups}
		}(i, src)
	}
	wg.Wait()
	okN, totalN, groupN := 0, 0, 0
	var fails []string
	for _, r := range results {
		if r.ok {
			okN++
			totalN += r.n
			groupN += r.g
		} else if r.err != "" {
			fails = append(fails, r.err)
		}
	}
	if okN == 0 {
		return nil, errors.New("全部源不可用：" + strings.Join(fails, "；"))
	}
	msg := fmt.Sprintf("%d 个源可用：%d 个频道，%d 个分组", okN, totalN, groupN)
	if len(fails) > 0 {
		msg += fmt.Sprintf("（%d 个源失败：%s）", len(fails), strings.Join(fails, "；"))
	}
	return msg, nil
}

// ───────────────────────── bgm_person / bgm_person_works（bgm.rs 照抄） ─────────────────────────

var bgmInfoboxNameRe = regexp.MustCompile(`(?m)^\|\s*(?:简体中文名|中文名)\s*=\s*(.+)$`)
var bgmInfoboxBirthRe = regexp.MustCompile(`(?m)^\|\s*(?:生日|出生日期)\s*=\s*(.+)$`)
var bgmInfoboxBloodRe = regexp.MustCompile(`(?m)^\|\s*血型\s*=\s*([ABOab0]+)`)

// handleBgmPerson 人物详情（infobox 解析：中文名/生日/血型；TTL 7 天）。
func (b *Bridge) handleBgmPerson(arg map[string]any) (any, error) {
	id := int64Of(arg["id"])
	if id <= 0 {
		return nil, errors.New("缺少人物 id")
	}
	key := fmt.Sprintf("json:bgm:person:%d", id)
	if c := bgmMemCache.get(key, 7*24*time.Hour); c != nil {
		return c, nil
	}
	raw, err := b.bgmCall(http.MethodGet, fmt.Sprintf("/v0/persons/%d", id), "", "")
	if err != nil {
		return nil, err
	}
	var d map[string]any
	if json.Unmarshal(raw, &d) != nil {
		return nil, errors.New("人物响应异常")
	}
	infobox := ""
	if arr, ok := d["infobox"].([]any); ok {
		var sb strings.Builder
		for _, it := range arr {
			if m, ok := it.(map[string]any); ok {
				fmt.Fprintf(&sb, "| %s = %v\n", strOf(m["key"]), m["value"])
			}
		}
		infobox = sb.String()
	}
	name := strOf(d["name"])
	nameCN := ""
	if m := bgmInfoboxNameRe.FindStringSubmatch(infobox); m != nil {
		nameCN = strings.TrimSpace(m[1])
	}
	if nameCN == "" {
		nameCN = strOf(d["name_cn"])
	}
	originalName := name
	if nameCN != "" && nameCN != name {
		originalName = name
	} else {
		originalName = nameCN
	}
	birth := ""
	if m := bgmInfoboxBirthRe.FindStringSubmatch(infobox); m != nil {
		birth = strings.TrimSpace(m[1])
	}
	bloodType := 0
	if m := bgmInfoboxBloodRe.FindStringSubmatch(infobox); m != nil {
		switch strings.ToUpper(m[1]) {
		case "A":
			bloodType = 1
		case "B":
			bloodType = 2
		case "AB":
			bloodType = 3
		case "O":
			bloodType = 4
		}
	}
	images := map[string]string{}
	if im, ok := d["images"].(map[string]any); ok {
		for _, k := range []string{"large", "medium", "grid", "small"} {
			images[k] = strOf(im[k])
		}
	}
	career := []string{}
	for _, c := range toAnyArr(d["career"]) {
		if s := strOf(c); s != "" {
			career = append(career, s)
		}
	}
	out := map[string]any{
		"bgmId": id, "name": nameCN, "originalName": originalName,
		"images": images, "career": career, "summary": strOf(d["summary"]),
		"birth": birth, "bloodType": bloodType, "works": []any{},
	}
	bgmMemCache.put(key, out)
	return out, nil
}

// handleBgmPersonWorks 人物作品（works 数组归一 + subject 嵌套兼容；TTL 7 天）。
func (b *Bridge) handleBgmPersonWorks(arg map[string]any) (any, error) {
	id := int64Of(arg["id"])
	if id <= 0 {
		return nil, errors.New("缺少人物 id")
	}
	key := fmt.Sprintf("json:bgm:person_works:%d", id)
	if c := bgmMemCache.get(key, 7*24*time.Hour); c != nil {
		return c, nil
	}
	raw, err := b.bgmCall(http.MethodGet, fmt.Sprintf("/v0/persons/%d/works", id), "", "")
	var works []map[string]any
	if err == nil {
		var v struct {
			Works []any `json:"works"`
		}
		if json.Unmarshal(raw, &v) == nil {
			for _, it := range v.Works {
				m, ok := it.(map[string]any)
				if !ok {
					continue
				}
				// subject 嵌套形态优先
				sub, _ := m["subject"].(map[string]any)
				if sub == nil {
					sub = m
				}
				bgmID := int64Of(sub["id"])
				if bgmID <= 0 {
					bgmID = int64Of(m["subject_id"])
				}
				if bgmID <= 0 {
					continue
				}
				images, _ := sub["images"].(map[string]any)
				poster := coverFallback(images, []string{"large", "common", "medium", "small", "grid"})
				if poster == "" {
					poster = strOf(m["subject_image"])
				}
				date := strOf(sub["date"])
				year := ""
				if len(date) >= 4 {
					year = date[:4]
				}
				typeNum := int64Of(sub["type"])
				mediaType := "other"
				if typeNum == 2 {
					mediaType = "anime"
				} else if typeNum == 6 {
					mediaType = "real"
				}
				rating, _ := sub["rating"].(map[string]any)
				works = append(works, map[string]any{
					"bgmId": bgmID, "mediaType": mediaType,
					"title":       strOr(sub["name_cn"], strOf(sub["name"])),
					"originalTitle": strOf(sub["name"]),
					"year":        year,
					"poster":      poster,
					"character":   strOf(m["character"]),
					"staff":       strOf(m["staff"]),
					"subjectType": typeNum,
					"rating":      rating["score"],
				})
			}
		}
	}
	if works == nil {
		// 失败退回人物详情自带 works
		if p, err2 := b.handleBgmPerson(arg); err2 == nil {
			if pm, ok := p.(map[string]any); ok {
				if pw, ok := pm["works"].([]any); ok {
					for _, w := range pw {
						if wm, ok := w.(map[string]any); ok {
							works = append(works, wm)
						}
					}
				}
			}
		}
	}
	out := map[string]any{"bgmId": id, "works": works}
	bgmMemCache.put(key, out)
	return out, nil
}
