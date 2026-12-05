// desktop_subtitle_bbs.go —— [lc-2551] subhd / acgrip 字幕源（subtitle_sources.rs 照抄）。
//
// 两源都涉及登录态（cookie 落 config：subhd_login/acgrip_login，base64 cookie jar）：
//   · subhd.me：搜索免登录（/search/{enc} 抓 /d/\d+）；下载需登录（POST /set/login →
//     GET /d/{did} 抓 data-sid → POST /api/sub/prepare-download → GET /down/<t>）；
//   · bbs.acgrip.com（Discuz）：搜索/下载均需登录（search.php?mod=forum&adv=yes 抓 tid →
//     viewthread 抓附件 aid → mod=attachment&aid= 直链）。
// 搜索失败/无凭据 → 该源静默空数组（桌面同口径）；下载失败如实报错。
package bridge

import (
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"time"
)

const subhdHost = "https://subhd.me"
const acgripHost = "https://bbs.acgrip.com"

var (
	reSubhdDownload = regexp.MustCompile(`/d/(\d+)`)
	reSubhdSid      = regexp.MustCompile(`data-sid="(\d+)"`)
	reAcgTid        = regexp.MustCompile(`thread-(\d+)-`)
	reAcgAid        = regexp.MustCompile(`aid=(\d+)`)
	reAcgAttachExt  = regexp.MustCompile(`(?i)\.(ass|srt|ssa|vtt)`)
)

func (b *Bridge) subhdCookie() string { return getSetting(b.cfg, "subhd_login") }
func (b *Bridge) acgCookie() string   { return getSetting(b.cfg, "acgrip_login") }

func subJarCookie(name, val string) string {
	return base64.StdEncoding.EncodeToString([]byte(name + "\x00" + val))
}

func subJarUncookie(v string) (name, val string, ok bool) {
	raw, err := base64.StdEncoding.DecodeString(v)
	if err != nil {
		return "", "", false
	}
	parts := strings.SplitN(string(raw), "\x00", 2)
	if len(parts) != 2 {
		return "", "", false
	}
	return parts[0], parts[1], true
}

// subSearchSubhd 搜索（免登录）：GET /search/{enc} 抓 /d/\d+。
func (b *Bridge) subSearchSubhd(query string) []map[string]any {
	raw, st, err := subGet(subhdHost+"/search/"+url.PathEscape(query), nil)
	if err != nil || st >= 400 {
		return []map[string]any{}
	}
	matches := reSubhdDownload.FindAllSubmatch(raw, 8)
	items := []map[string]any{}
	seen := map[string]bool{}
	for _, m := range matches {
		id := string(m[1])
		if seen[id] {
			continue
		}
		seen[id] = true
		items = append(items, map[string]any{
			"kind": "subhd", "id": id,
			"title": "SubHD 字幕 #" + id,
			"hint":  "SubHD·条目",
		})
	}
	return items
}

// subSearchAcgrip 搜索（需登录）：search.php?mod=forum&adv=yes&srchtxt= 抓 thread-<tid>-。
func (b *Bridge) subSearchAcgrip(query string) []map[string]any {
	cookie := b.acgCookie()
	if cookie == "" {
		return []map[string]any{} // 未登录静默空（桌面同口径）
	}
	raw, st, err := subGet(acgripHost+"/search.php?mod=forum&adv=yes&srchtxt="+url.QueryEscape(query),
		map[string]string{"Cookie": cookie})
	if err != nil || st >= 400 {
		return []map[string]any{}
	}
	matches := reAcgTid.FindAllSubmatch(raw, 8)
	items := []map[string]any{}
	seen := map[string]bool{}
	for _, m := range matches {
		id := string(m[1])
		if seen[id] {
			continue
		}
		seen[id] = true
		items = append(items, map[string]any{
			"kind": "acgrip", "id": id,
			"title": "ACG论坛帖子 #" + id,
			"hint":  "ACG论坛·帖子",
		})
	}
	return items
}

// handleSubtitleSearchV2 六源完整版（w04 四源 + subhd/acgrip）。前端 subtitle_search 直达这里。
func (b *Bridge) handleSubtitleSearchV2(arg map[string]any) (any, error) {
	query := strings.TrimSpace(strOf(arg["query"]))
	if query == "" {
		return nil, errors.New("搜索关键词为空")
	}
	// 四纯 API 源（并发）+ 两论坛源（串行，带登录）
	type rT struct{ items []map[string]any }
	ch := make(chan rT, 2)
	go func() { ch <- rT{b.subSearchSubhd(query)} }()
	go func() { ch <- rT{b.subSearchAcgrip(query)} }()
	base, _ := b.handleSubtitleSearch(arg) // xunlei/assrt/osub/guangya 并发
	items := []map[string]any{}
	if m, ok := base.(map[string]any); ok {
		if arr, ok := m["items"].([]map[string]any); ok {
			items = append(items, arr...)
		}
	}
	for i := 0; i < 2; i++ {
		items = append(items, (<-ch).items...)
	}
	return map[string]any{"query": query, "items": items}, nil
}

// subhdLogin 登录拿 cookie（email/password → config subhd_login）。
func (b *Bridge) subhdLogin(email, password string) (string, error) {
	form := url.Values{"email": {email}, "password": {password}}
	req, _ := http.NewRequest(http.MethodPost, subhdHost+"/set/login", strings.NewReader(form.Encode()))
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.Header.Set("User-Agent", "Mozilla/5.0 AniBox/4")
	client := &http.Client{Timeout: 20 * time.Second}
	resp, err := client.Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	_, _ = io.Copy(io.Discard, resp.Body)
	var jar []string
	for _, ck := range resp.Cookies() {
		jar = append(jar, ck.Name+"="+ck.Value)
	}
	if len(jar) == 0 {
		return "", errors.New("SubHD 登录失败（无会话 Cookie，请核对账号密码）")
	}
	return strings.Join(jar, "; "), nil
}

// handleSubtitleSourceLogin 字幕源登录（kind: subhd|acgrip；凭据落 config）。
func (b *Bridge) handleSubtitleSourceLogin(arg map[string]any) (any, error) {
	kind := strOf(arg["kind"])
	switch kind {
	case "subhd":
		email := strOf(arg["email"])
		password := strOf(arg["password"])
		if email == "" || password == "" {
			return nil, errors.New("请填写 SubHD 邮箱与密码")
		}
		jar, err := b.subhdLogin(email, password)
		if err != nil {
			return nil, err
		}
		_ = b.cfg.SetSetting("subhd_login", jar)
		return map[string]any{"ok": true, "kind": "subhd"}, nil
	case "acgrip":
		user := strOf(arg["user"])
		password := strOf(arg["password"])
		if user == "" || password == "" {
			return nil, errors.New("请填写 ACG 论坛账号密码")
		}
		// Discuz 登录（referer 表单）→ cookie jar
		form := url.Values{"username": {user}, "password": {password}, "fastloginfield": {"username"}, "quickforward": {"yes"}, "handlekey": {"ls"}}
		req, _ := http.NewRequest(http.MethodPost, acgripHost+"/member.php?mod=logging&action=login&loginsubmit=yes&infloat=yes&lssubmit=yes&inajax=1", strings.NewReader(form.Encode()))
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		req.Header.Set("User-Agent", "Mozilla/5.0 AniBox/4")
		req.Header.Set("Referer", acgripHost+"/member.php?mod=logging&action=login")
		client := &http.Client{Timeout: 20 * time.Second}
		resp, err := client.Do(req)
		if err != nil {
			return nil, err
		}
		defer resp.Body.Close()
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
		var jar []string
		for _, ck := range resp.Cookies() {
			jar = append(jar, ck.Name+"="+ck.Value)
		}
		if len(jar) == 0 || strings.Contains(string(body), "succeedhandle") == false && !strings.Contains(string(body), "succeedlocation") {
			// Discuz 登录失败时返回脚本提示；仍以 cookie 有无为准
			if len(jar) == 0 {
				return nil, errors.New("ACG 论坛登录失败（无会话 Cookie，请核对账号密码）")
			}
		}
		_ = b.cfg.SetSetting("acgrip_login", strings.Join(jar, "; "))
		return map[string]any{"ok": true, "kind": "acgrip"}, nil
	}
	return nil, errors.New("kind 需 subhd|acgrip")
}

// subhdDownload 下载（登录态）：/d/{did} → data-sid → prepare-download → /down/<t>。
func (b *Bridge) subhdDownload(did, cookie string) ([]byte, string, error) {
	if cookie == "" {
		return nil, "", errors.New("SubHD 需登录后才能下载（设置面板配置账号）")
	}
	pageURL := subhdHost + "/d/" + did
	raw, st, err := subGet(pageURL, map[string]string{"Cookie": cookie})
	if err != nil || st >= 400 {
		return nil, "", errors.New("SubHD 条目页请求失败")
	}
	m := reSubhdSid.FindSubmatch(raw)
	if m == nil {
		return nil, "", errors.New("SubHD 条目无可用字幕（需登录或无附件）")
	}
	sid := string(m[1])
	prepare, st2, err2 := subPostJSON(subhdHost+"/api/sub/prepare-download",
		mustJSONCommunity(map[string]any{"sid": sid}),
		map[string]string{"Cookie": cookie, "Referer": pageURL, "X-Requested-With": "XMLHttpRequest"})
	if err2 != nil || st2 >= 400 {
		return nil, "", errors.New("SubHD prepare 请求失败")
	}
	var pv struct {
		Success bool   `json:"success"`
		URL     string `json:"url"`
	}
	if json.Unmarshal(prepare, &pv) != nil || !pv.Success || pv.URL == "" {
		return nil, "", errors.New("SubHD 下载准备失败")
	}
	dlURL := subhdHost + pv.URL
	if !strings.HasPrefix(pv.URL, "http") {
		dlURL = subhdHost + pv.URL
	}
	client := &http.Client{Timeout: 30 * time.Second}
	req, _ := http.NewRequest(http.MethodGet, dlURL, nil)
	req.Header.Set("User-Agent", "Mozilla/5.0 AniBox/4")
	req.Header.Set("Referer", pageURL)
	req.Header.Set("Cookie", cookie)
	resp, err := client.Do(req)
	if err != nil {
		return nil, "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 400 {
		return nil, "", errors.New("SubHD 下载失败（HTTP %d）")
	}
	raw2, _ := io.ReadAll(io.LimitReader(resp.Body, 64<<20))
	return raw2, "subhd_" + did, nil
}

// acgripDownload 下载（登录态）：viewthread → 附件 aid → attachment 直链。
func (b *Bridge) acgripDownload(tid, cookie string) ([]byte, string, error) {
	if cookie == "" {
		return nil, "", errors.New("ACG 论坛需登录后才能下载（设置面板配置账号）")
	}
	threadURL := fmt.Sprintf("%s/forum.php?mod=viewthread&tid=%s", acgripHost, tid)
	raw, st, err := subGet(threadURL, map[string]string{"Cookie": cookie})
	if err != nil || st >= 400 {
		return nil, "", errors.New("ACG 论坛帖子请求失败")
	}
	var aid string
	// 优先字幕扩展名的附件
	for _, m := range reAcgAid.FindAllSubmatch(raw, -1) {
		aid = string(m[1])
		// 找 aid 附近是否有字幕扩展名（简判）
		idx := strings.Index(string(raw), "aid="+aid)
		if idx > 0 {
			lo := idx - 200
			if lo < 0 {
				lo = 0
			}
			hi := idx + 200
			if hi > len(raw) {
				hi = len(raw)
			}
			if reAcgAttachExt.Match(raw[lo:hi]) {
				break
			}
		}
	}
	if aid == "" {
		return nil, "", errors.New("ACG 论坛帖子无附件")
	}
	dlURL := fmt.Sprintf("%s/forum.php?mod=attachment&aid=%s", acgripHost, aid)
	client := &http.Client{Timeout: 30 * time.Second}
	req, _ := http.NewRequest(http.MethodGet, dlURL, nil)
	req.Header.Set("User-Agent", "Mozilla/5.0 AniBox/4")
	req.Header.Set("Referer", threadURL)
	req.Header.Set("Cookie", cookie)
	resp, err := client.Do(req)
	if err != nil {
		return nil, "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 400 {
		return nil, "", errors.New("ACG 论坛附件下载失败")
	}
	raw2, _ := io.ReadAll(io.LimitReader(resp.Body, 64<<20))
	return raw2, "acgrip_" + tid, nil
}

// handleSubtitleDownloadV2 六源完整版（v1 四源 + subhd/acgrip）。
func (b *Bridge) handleSubtitleDownloadV2(arg map[string]any) (any, error) {
	kind := strings.TrimSpace(strOf(arg["kind"]))
	switch kind {
	case "subhd":
		raw, name, err := b.subhdDownload(strings.TrimSpace(strOf(arg["id"])), b.subhdCookie())
		if err != nil {
			return nil, err
		}
		return map[string]any{
			"mounted": false, "title": name,
			"data": base64.StdEncoding.EncodeToString(raw),
		}, nil
	case "acgrip":
		raw, name, err := b.acgripDownload(strings.TrimSpace(strOf(arg["id"])), b.acgCookie())
		if err != nil {
			return nil, err
		}
		return map[string]any{
			"mounted": false, "title": name,
			"data": base64.StdEncoding.EncodeToString(raw),
		}, nil
	}
	return b.handleSubtitleDownload(arg) // 四源走 v1
}



