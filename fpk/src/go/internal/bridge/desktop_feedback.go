// desktop_feedback.go —— 网页端应用内反馈（工单制）服务端实现（对齐桌面 Rust feedback.rs）。
//
// 双通道完整对接官网后台与社区账号：
//   1. v1 官网后台工单（https://stats.690075.xyz）：
//      · feedback_submit  → POST /feedback        { message, contact?, log?, aid, v, os, arch, page? }
//      · feedback_list    → GET  /feedback/mine   本地多用户工单索引 ∪ 远端最新状态（失败优雅降级 unknown）
//      · feedback_thread  → GET  /feedback/ticket { ok, ticket, messages }
//      · feedback_reply   → POST /feedback/reply  { id, text }
//   2. v2 社区账号工单（https://inbox.690075.xyz，复用 communityRequest 鉴权与私有附图管线）：
//      · feedback_submit_v2 / feedback_mine_v2 / feedback_thread_v2 / feedback_reply_v2
//   3. 日志脱敏与诊断：
//      · feedback_log_info / feedback_read_log / feedback_diagnostics / usage_stats_get / usage_stats_set
//
// 多用户隔离：工单索引与匿名 aid 按飞牛统一网关 X-Trim-Userid（User.ScopeKey）分目录原子落盘。
package bridge

import (
	"bytes"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"strings"
	"sync"
	"time"

	"fntvplus/internal/gateway"
	"fntvplus/internal/mirror"
)

// feedbackAPIBase 默认指向冻结的官网后台反馈服务（var 以便单测替换 httptest.Server）。
var feedbackAPIBase = "https://stats.690075.xyz"

const (
	feedbackHTTPTimeout   = 15 * time.Second
	feedbackLogTailBytes  = 512 * 1024
	feedbackLogMaxBytes   = 2 * 1024 * 1024
	feedbackIndexMax      = 50
	feedbackMineBatchMax  = 20
)

type feedbackTicketMeta struct {
	ID    string `json:"id"`
	TS    int64  `json:"ts"`
	Title string `json:"title"`
}

var (
	feedbackStoreMu sync.Mutex
	feedbackClient  = &http.Client{Timeout: feedbackHTTPTimeout}

	// 脱敏规则（顺序与桌面 Rust feedback.rs 严格一致：Bearer 必须在 token 之前）
	reFbBearer   = regexp.MustCompile(`(?i)(bearer\s+)(\S+)`)
	reFbPassword = regexp.MustCompile(`(?i)(password|pwd|passwd)(['":\s]*['"]?)([^'",\s}]+)`)
	reFbToken    = regexp.MustCompile(`(?i)(token|authorization|access_token|refresh_token|api_key|apikey|secret)(['":\s*]*['"]?)([^'",\s}]+)`)
	reFbMcToken  = regexp.MustCompile(`(?i)(trim-mc-token(?:%3D|=))([^&\s"']+)`)
	reFbURLParam = regexp.MustCompile(`(?i)([?&](?:token|key|secret|password|pwd)=)([^&\s]+)`)
	reFbPhone    = regexp.MustCompile(`\b(1[3-9]\d{9})\b`)
	reFbEmail    = regexp.MustCompile(`\b([A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,})\b`)
	reFbWinPath  = regexp.MustCompile(`(?i)([A-Za-z]:[\\/]+Users[\\/]+)([^\\\/\r\n"']+)`)
	reFbNixPath  = regexp.MustCompile(`(/(?:home|Users)/)([^/\r\n"']+)`)
)

func feedbackMaskPartial(v string) string {
	rs := []rune(v)
	n := len(rs)
	if n <= 4 {
		return "****"
	}
	if n <= 8 {
		return string(rs[:2]) + "****" + string(rs[n-2:])
	}
	stars := n - 8
	if stars > 10 {
		stars = 10
	}
	return string(rs[:4]) + strings.Repeat("*", stars) + string(rs[n-4:])
}

// redactFeedbackLog 与桌面 Rust feedback::redact 同口径脱敏：
// 遮蔽 Bearer/密码/token/Trim-MC-token/URL 敏感参数/手机号/邮箱/用户名路径，保留域名与 NAS 地址。
func redactFeedbackLog(text string) string {
	if text == "" {
		return ""
	}
	out := reFbBearer.ReplaceAllStringFunc(text, func(m string) string {
		sub := reFbBearer.FindStringSubmatch(m)
		if len(sub) < 3 {
			return m
		}
		return sub[1] + feedbackMaskPartial(sub[2])
	})
	out = reFbPassword.ReplaceAllString(out, "${1}${2}********")
	out = reFbToken.ReplaceAllStringFunc(out, func(m string) string {
		sub := reFbToken.FindStringSubmatch(m)
		if len(sub) < 4 {
			return m
		}
		return sub[1] + sub[2] + feedbackMaskPartial(sub[3])
	})
	out = reFbMcToken.ReplaceAllStringFunc(out, func(m string) string {
		sub := reFbMcToken.FindStringSubmatch(m)
		if len(sub) < 3 {
			return m
		}
		return sub[1] + feedbackMaskPartial(sub[2])
	})
	out = reFbURLParam.ReplaceAllStringFunc(out, func(m string) string {
		sub := reFbURLParam.FindStringSubmatch(m)
		if len(sub) < 3 {
			return m
		}
		return sub[1] + feedbackMaskPartial(sub[2])
	})
	out = reFbPhone.ReplaceAllStringFunc(out, func(m string) string {
		if len(m) != 11 {
			return m
		}
		return m[:3] + "****" + m[7:]
	})
	out = reFbEmail.ReplaceAllStringFunc(out, func(m string) string {
		idx := strings.IndexByte(m, '@')
		if idx <= 0 {
			return m
		}
		local := []rune(m[:idx])
		domain := m[idx+1:]
		if len(local) <= 2 {
			return strings.Repeat("*", len(local)) + "@" + domain
		}
		return string(local[:2]) + "***@" + domain
	})
	out = reFbWinPath.ReplaceAllString(out, "${1}<USER>")
	out = reFbNixPath.ReplaceAllString(out, "${1}<USER>")
	return out
}

func feedbackMakeTitle(msg string) string {
	joined := strings.Join(strings.Fields(msg), " ")
	rs := []rune(joined)
	if len(rs) > 40 {
		return string(rs[:40])
	}
	return joined
}

func feedbackOSLabel() string {
	switch runtime.GOOS {
	case "linux":
		return "fnOS"
	case "windows":
		return "Windows"
	case "darwin":
		return "macOS"
	default:
		return runtime.GOOS
	}
}

func feedbackArchLabel() string {
	switch runtime.GOARCH {
	case "amd64":
		return "x64"
	case "arm64":
		return "arm64"
	default:
		return runtime.GOARCH
	}
}

func (b *Bridge) feedbackVersion() string {
	if b != nil && strings.TrimSpace(b.version) != "" {
		return strings.TrimSpace(b.version)
	}
	return "fpk"
}

func (b *Bridge) feedbackEnvBlock(page string) string {
	p := strings.TrimSpace(page)
	if p == "" {
		p = "-"
	}
	return fmt.Sprintf(
		"anibox-fpk %s · %s %s · %s · page=%s",
		b.feedbackVersion(),
		feedbackOSLabel(),
		feedbackArchLabel(),
		time.Now().In(time.Local).Format("2006-01-02 15:04"),
		p,
	)
}

func (b *Bridge) feedbackLogPath() string {
	if b == nil || strings.TrimSpace(b.varDir) == "" {
		return ""
	}
	return filepath.Join(b.varDir, "anibox.log")
}

func readFileTailSafe(p string, maxBytes int64) string {
	if p == "" {
		return ""
	}
	fi, err := os.Stat(p)
	if err != nil || fi.IsDir() || fi.Size() == 0 {
		return ""
	}
	if maxBytes <= 0 || maxBytes > feedbackLogMaxBytes {
		maxBytes = feedbackLogMaxBytes
	}
	start := int64(0)
	if fi.Size() > maxBytes {
		start = fi.Size() - maxBytes
	}
	f, err := os.Open(p)
	if err != nil {
		return ""
	}
	defer f.Close()
	if start > 0 {
		if _, err := f.Seek(start, io.SeekStart); err != nil {
			return ""
		}
	}
	buf, err := io.ReadAll(io.LimitReader(f, maxBytes+1024))
	if err != nil || len(buf) == 0 {
		return ""
	}
	if start > 0 {
		if idx := bytes.IndexByte(buf, '\n'); idx >= 0 && idx+1 < len(buf) {
			buf = buf[idx+1:]
		}
	}
	text := string(buf)
	if strings.TrimSpace(text) == "" {
		return ""
	}
	return text
}

func (b *Bridge) feedbackUserDir(scope string) string {
	if b == nil || b.cfg == nil {
		return ""
	}
	base := strings.TrimSpace(b.cfg.Dir())
	if base == "" {
		return ""
	}
	dir := filepath.Join(base, "feedback", sanitizeWatchScope(scope))
	_ = os.MkdirAll(dir, 0o755)
	return dir
}

func (b *Bridge) loadFeedbackIndexLocked(scope string) []feedbackTicketMeta {
	dir := b.feedbackUserDir(scope)
	if dir != "" {
		if raw, err := os.ReadFile(filepath.Join(dir, "index.json")); err == nil && len(raw) >= 2 {
			var list []feedbackTicketMeta
			if json.Unmarshal(raw, &list) == nil {
				return list
			}
		}
	}
	// 兼容旧版全局 config 键 feedback_index（仅管理员或 TCP 迁移读取，避免跨普通用户串号）
	if scope == "tcp" {
		if raw := getSetting(b.cfg, "feedback_index"); raw != "" {
			var list []feedbackTicketMeta
			if json.Unmarshal([]byte(raw), &list) == nil {
				return list
			}
		}
	}
	return nil
}

func (b *Bridge) saveFeedbackIndexLocked(scope string, list []feedbackTicketMeta) {
	if len(list) > feedbackIndexMax {
		list = list[:feedbackIndexMax]
	}
	dir := b.feedbackUserDir(scope)
	if dir == "" {
		return
	}
	_ = writeJSONAtomic(filepath.Join(dir, "index.json"), list)
}

func (b *Bridge) ensureFeedbackAID(scope string) string {
	feedbackStoreMu.Lock()
	defer feedbackStoreMu.Unlock()
	dir := b.feedbackUserDir(scope)
	if dir != "" {
		aidPath := filepath.Join(dir, "aid.txt")
		if raw, err := os.ReadFile(aidPath); err == nil {
			if s := strings.TrimSpace(string(raw)); len(s) == 32 {
				return s
			}
		}
		buf := make([]byte, 16)
		_, _ = rand.Read(buf)
		aid := hex.EncodeToString(buf)
		_ = os.WriteFile(aidPath, []byte(aid), 0o600)
		return aid
	}
	buf := make([]byte, 16)
	_, _ = rand.Read(buf)
	return hex.EncodeToString(buf)
}

func feedbackNetErr(err error) error {
	if err == nil {
		return nil
	}
	low := strings.ToLower(err.Error())
	if strings.Contains(low, "timeout") || strings.Contains(low, "deadline") {
		return errors.New("反馈服务响应超时，请稍后重试")
	}
	if strings.Contains(low, "connection refused") || strings.Contains(low, "no such host") || strings.Contains(low, "network is unreachable") {
		return errors.New("无法连接反馈服务，请检查网络")
	}
	return fmt.Errorf("反馈服务请求失败：%v", err)
}

func feedbackDoJSON(method, rawURL string, payload any) (map[string]any, error) {
	var bodyReader io.Reader
	if payload != nil {
		b, err := json.Marshal(payload)
		if err != nil {
			return nil, fmt.Errorf("请求体序列化失败：%w", err)
		}
		bodyReader = bytes.NewReader(b)
	}
	req, err := http.NewRequest(method, rawURL, bodyReader)
	if err != nil {
		return nil, feedbackNetErr(err)
	}
	if err := mirror.ApplyOwnPathAuth(req); err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "AniBox/0.1")
	if payload != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := feedbackClient.Do(req)
	if err != nil {
		return nil, feedbackNetErr(err)
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return nil, fmt.Errorf("读取反馈服务响应失败：%w", err)
	}
	var v map[string]any
	if json.Unmarshal(raw, &v) != nil {
		return nil, fmt.Errorf("反馈服务返回异常（HTTP %d）", resp.StatusCode)
	}
	if resp.StatusCode >= 400 {
		if msg := cwStr(v, "error", "message"); msg != "" {
			return nil, fmt.Errorf("反馈服务：%s", msg)
		}
		return nil, fmt.Errorf("反馈服务返回错误（HTTP %d）", resp.StatusCode)
	}
	if okVal, exists := v["ok"].(bool); exists && !okVal {
		msg := cwStr(v, "error", "message")
		if msg == "" {
			msg = "服务端拒绝了请求"
		}
		return nil, fmt.Errorf("反馈服务：%s", msg)
	}
	return v, nil
}

// ───────────────────────── v1 官网后台工单（stats.690075.xyz）─────────────────────────

func (b *Bridge) handleFeedbackSubmit(r *http.Request, a map[string]any) (any, error) {
	msg := strings.TrimSpace(strOf(a["message"]))
	if msg == "" {
		return nil, errors.New("反馈内容不能为空")
	}
	scope := b.watchScopeFromRequest(r)
	aid := b.ensureFeedbackAID(scope)
	page := strings.TrimSpace(strOf(a["page"]))
	contact := strings.TrimSpace(strOf(a["contact"]))
	includeLog := watchBool(a, "includeLog") || watchBool(a, "include_log")

	body := map[string]any{
		"message": msg,
		"aid":     aid,
		"v":       b.feedbackVersion(),
		"os":      feedbackOSLabel(),
		"arch":    feedbackArchLabel(),
	}
	if contact != "" {
		body["contact"] = contact
	}
	if page != "" {
		body["page"] = page
	}
	if includeLog {
		if tail := readFileTailSafe(b.feedbackLogPath(), feedbackLogTailBytes); tail != "" {
			body["log"] = b.feedbackEnvBlock(page) + "\n" + redactFeedbackLog(tail)
		}
	}

	v, err := feedbackDoJSON(http.MethodPost, feedbackAPIBase+"/feedback", body)
	if err != nil {
		return nil, err
	}
	id := strings.TrimSpace(cwStr(v, "id"))
	if id == "" {
		return nil, errors.New("反馈服务未返回工单号")
	}

	feedbackStoreMu.Lock()
	list := b.loadFeedbackIndexLocked(scope)
	next := make([]feedbackTicketMeta, 0, len(list)+1)
	next = append(next, feedbackTicketMeta{
		ID:    id,
		TS:    time.Now().Unix(),
		Title: feedbackMakeTitle(msg),
	})
	for _, it := range list {
		if it.ID != id {
			next = append(next, it)
		}
	}
	b.saveFeedbackIndexLocked(scope, next)
	feedbackStoreMu.Unlock()

	return map[string]any{"id": id}, nil
}

func (b *Bridge) handleFeedbackList(r *http.Request) (any, error) {
	scope := b.watchScopeFromRequest(r)
	feedbackStoreMu.Lock()
	local := b.loadFeedbackIndexLocked(scope)
	feedbackStoreMu.Unlock()

	if len(local) == 0 {
		return []any{}, nil
	}

	ids := make([]string, 0, feedbackMineBatchMax)
	for i, it := range local {
		if i >= feedbackMineBatchMax {
			break
		}
		if strings.TrimSpace(it.ID) != "" {
			ids = append(ids, url.QueryEscape(it.ID))
		}
	}
	remote := map[string]map[string]any{}
	if len(ids) > 0 {
		if v, err := feedbackDoJSON(http.MethodGet, feedbackAPIBase+"/feedback/mine?ids="+strings.Join(ids, ","), nil); err == nil {
			if items, ok := v["items"].([]any); ok {
				for _, raw := range items {
					if m, ok := raw.(map[string]any); ok {
						if id := cwStr(m, "id"); id != "" {
							remote[id] = m
						}
					}
				}
			}
		}
	}

	out := make([]map[string]any, 0, len(local))
	for i, it := range local {
		row := map[string]any{
			"id":       it.ID,
			"ts":       it.TS,
			"title":    it.Title,
			"status":   "unknown",
			"updated":  nil,
			"lastRole": nil,
			"lastTs":   nil,
		}
		if i < feedbackMineBatchMax {
			if rm, ok := remote[it.ID]; ok {
				if st := cwStr(rm, "status"); st != "" {
					row["status"] = st
				}
				row["updated"] = rm["updated"]
				row["lastRole"] = rm["lastRole"]
				row["lastTs"] = rm["lastTs"]
			}
		}
		out = append(out, row)
	}
	return out, nil
}

func (b *Bridge) handleFeedbackThread(a map[string]any) (any, error) {
	id := strings.TrimSpace(strOf(a["id"]))
	if id == "" {
		return nil, errors.New("缺少工单号")
	}
	return feedbackDoJSON(http.MethodGet, feedbackAPIBase+"/feedback/ticket?id="+url.QueryEscape(id), nil)
}

func (b *Bridge) handleFeedbackReply(a map[string]any) (any, error) {
	id := strings.TrimSpace(strOf(a["id"]))
	text := strings.TrimSpace(strOf(a["text"]))
	if id == "" {
		return nil, errors.New("缺少工单号")
	}
	if text == "" {
		return nil, errors.New("回复内容不能为空")
	}
	return feedbackDoJSON(http.MethodPost, feedbackAPIBase+"/feedback/reply", map[string]any{
		"id":   id,
		"text": text,
	})
}

// ───────────────────────── v2 社区账号工单（inbox.690075.xyz，支持附图）─────────────────────────

func isValidV2FeedbackID(id string) bool {
	if !strings.HasPrefix(id, "fb_") || len(id) < 6 || len(id) > 64 {
		return false
	}
	for i := 0; i < len(id); i++ {
		c := id[i]
		if !((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-') {
			return false
		}
	}
	return true
}

func (b *Bridge) handleFeedbackSubmitV2(r *http.Request, a map[string]any) (any, error) {
	msg := strings.TrimSpace(strOf(a["message"]))
	if msg == "" {
		return nil, errors.New("反馈内容不能为空")
	}
	page := strings.TrimSpace(strOf(a["page"]))
	contact := strings.TrimSpace(strOf(a["contact"]))
	includeLog := watchBool(a, "includeLog") || watchBool(a, "include_log")

	body := map[string]any{
		"message": msg,
		"v":       b.feedbackVersion(),
		"os":      feedbackOSLabel(),
		"arch":    feedbackArchLabel(),
	}
	if contact != "" {
		body["contact"] = contact
	}
	if page != "" {
		body["page"] = page
	}
	if includeLog {
		if tail := readFileTailSafe(b.feedbackLogPath(), feedbackLogTailBytes); tail != "" {
			body["log"] = b.feedbackEnvBlock(page) + "\n" + redactFeedbackLog(tail)
		}
	}
	if rawIds, ok := a["imageIds"].([]any); ok && len(rawIds) > 0 {
		ids := make([]string, 0, len(rawIds))
		for _, x := range rawIds {
			if s := strings.TrimSpace(strOf(x)); s != "" {
				ids = append(ids, s)
			}
		}
		if len(ids) > 0 {
			body["imageIds"] = ids
		}
	}
	return b.communityRequestWithReq(r, http.MethodPost, "/v2/feedback", body, true)
}

func (b *Bridge) handleFeedbackMineV2(r *http.Request) (any, error) {
	return b.communityRequestWithReq(r, http.MethodGet, "/v2/feedback/mine", nil, true)
}

func (b *Bridge) handleFeedbackThreadV2(r *http.Request, a map[string]any) (any, error) {
	id := strings.TrimSpace(strOf(a["id"]))
	if !isValidV2FeedbackID(id) {
		return nil, errors.New("工单号不合法")
	}
	return b.communityRequestWithReq(r, http.MethodGet, "/v2/feedback/"+id, nil, true)
}

func (b *Bridge) handleFeedbackReplyV2(r *http.Request, a map[string]any) (any, error) {
	id := strings.TrimSpace(strOf(a["id"]))
	if !isValidV2FeedbackID(id) {
		return nil, errors.New("工单号不合法")
	}
	text := strings.TrimSpace(strOf(a["text"]))
	if text == "" {
		return nil, errors.New("回复内容不能为空")
	}
	return b.communityRequestWithReq(r, http.MethodPost, "/v2/feedback/"+id+"/reply", map[string]any{"text": text}, true)
}

// ───────────────────────── 日志信息 / 脱敏读取 / 诊断文本 / 匿名统计 ─────────────────────────

func (b *Bridge) handleFeedbackLogInfo(r *http.Request) (any, error) {
	u := gateway.FromContext(r.Context())
	isAdmin := !u.ViaGateway || u.IsAdmin
	p := b.feedbackLogPath()
	var size int64
	exists := false
	if p != "" {
		if fi, err := os.Stat(p); err == nil && !fi.IsDir() {
			exists = true
			size = fi.Size()
		}
	}
	shownPath := "anibox.log"
	if isAdmin && p != "" {
		shownPath = p
	}
	return map[string]any{
		"path":      shownPath,
		"dir":       "",
		"size":      size,
		"exists":    exists,
		"mpvPath":   "",
		"mpvSize":   0,
		"mpvExists": false,
		"maxBytes":  feedbackLogMaxBytes,
		"canRead":   isAdmin,
	}, nil
}

func (b *Bridge) handleFeedbackReadLog(r *http.Request, a map[string]any) (any, error) {
	u := gateway.FromContext(r.Context())
	if u.ViaGateway && !u.IsAdmin {
		return nil, errors.New("仅 NAS 管理员可直接查看服务端完整日志（提交反馈时仍可勾选自动附带脱敏日志）")
	}
	want := watchInt64(a, "maxBytes", "max_bytes")
	if want <= 0 {
		want = feedbackLogTailBytes
	}
	p := b.feedbackLogPath()
	raw := readFileTailSafe(p, want)
	if raw == "" {
		return map[string]any{"text": "", "bytes": 0, "path": p}, nil
	}
	clean := redactFeedbackLog(raw)
	return map[string]any{
		"text":  clean,
		"bytes": len(clean),
		"path":  p,
	}, nil
}

func (b *Bridge) handleFeedbackDiagnostics(r *http.Request) (any, error) {
	u := gateway.FromContext(r.Context())
	isAdmin := !u.ViaGateway || u.IsAdmin
	yes := func(v bool) string {
		if v {
			return "开"
		}
		return "关"
	}
	p := b.feedbackLogPath()
	var logSize int64
	if p != "" {
		if fi, err := os.Stat(p); err == nil && !fi.IsDir() {
			logSize = fi.Size()
		}
	}
	mode := "统一网关 Unix Socket"
	if !u.ViaGateway {
		mode = "TCP 端口模式"
	}
	statsOn := true
	if b.cfg != nil {
		if m := b.cfg.GetMap(); m != nil {
			if v, ok := m["statsEnabled"].(bool); ok {
				statsOn = v
			}
		}
	}
	lines := []string{
		"== 基本信息 ==",
		"版本: " + b.feedbackVersion(),
		fmt.Sprintf("运行环境: %s %s (%s)", feedbackOSLabel(), feedbackArchLabel(), mode),
		"当前时间: " + time.Now().In(time.Local).Format("2006-01-02 15:04"),
		fmt.Sprintf("账号身份: %s (%s)", strOr(u.Username, "本地用户"), map[bool]string{true: "管理员", false: "普通用户"}[isAdmin]),
		"",
		"== 日志与统计 ==",
		fmt.Sprintf("服务端运行日志: %d 字节", logSize),
		"匿名使用统计: " + yes(statsOn),
		"",
		"== 弹幕与扩展源 ==",
		"弹弹play: " + yes(b.ddpEnabled()),
		"自建弹幕源: " + yes(strings.EqualFold(getSetting(b.cfg, "danmuApiEnabled"), "true") || b.cfgBool("danmuApiEnabled")),
		"B 站弹幕 Cookie: " + map[bool]string{true: "已配置", false: "未配置"}[b.biliCookie() != ""],
		"Trakt 连接: " + map[bool]string{true: "已连接", false: "未连接"}[b.traktConnectedFor(r)],
		"账号使用模式: " + b.AccountMode(),
	}
	return map[string]any{"text": strings.Join(lines, "\n")}, nil
}

func (b *Bridge) cfgBool(key string) bool {
	if b == nil || b.cfg == nil {
		return false
	}
	v, ok := b.cfg.GetMap()[key].(bool)
	return ok && v
}

func (b *Bridge) handleUsageStatsGet() (any, error) {
	enabled := true
	if b != nil && b.cfg != nil {
		if v, ok := b.cfg.GetMap()["statsEnabled"].(bool); ok {
			enabled = v
		}
	}
	return map[string]any{"enabled": enabled}, nil
}

func (b *Bridge) handleUsageStatsSet(r *http.Request, a map[string]any) (any, error) {
	u := gateway.FromContext(r.Context())
	if u.ViaGateway && !u.IsAdmin {
		return nil, errors.New("修改匿名统计开关需要 NAS 管理员权限")
	}
	enabled := watchBool(a, "enabled")
	if b != nil && b.cfg != nil {
		if err := b.cfg.Update(map[string]any{"statsEnabled": enabled}); err != nil {
			return nil, err
		}
	}
	return map[string]any{"enabled": enabled}, nil
}
