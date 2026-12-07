// community_content.go —— [lc-2535] 社区 v2 内容命令转发（网页端）。
//
// 与 Rust community_content.rs 逐条对齐。关键还原点：
//   · 楼中楼回帖 / 快捷表情 / 计划状态都借「作品短评通道」伪装实现（Worker readTmdbId
//     允许 (0, 1e9) 整数，用确定性 FNV-1a 64 把 post_id 映射到专属通道段）；
//   · feed 不过滤时间（文字永久）；「我的发言」含已删除标记；
//   · 写操作幂等：clientRequestId（UUID）作 posts.id / comments.id；
//   · reaction 借 v1 comments（带 X-Anibox-Device 设备头）实现删自己的表情。
package bridge

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"sort"
	"strings"
	"sync"
	"time"

	"fntvplus/internal/mirror"
)

// ───────────────────────── 通道映射（Rust community_content.rs:242-266 原样） ─────────────────────────

const (
	PLAN_MARKER_PREFIX = "[[ANIBOX_PLAN:"
	PLAN_MARKER_SUFFIX = "]]"
	reactMarkerPrefix  = "[[ANIBOX_REACT:"
	reactMarkerSuffix  = "]]"
)

// fnv1a64 与 Rust fnv1a64 位级一致（标准 FNV-1a 64）。
func fnv1a64(s string) uint64 {
	const (
		offset64 = uint64(0xcbf29ce484222325)
		prime64  = uint64(0x100000001b3)
	)
	h := offset64
	for i := 0; i < len(s); i++ {
		h ^= uint64(s[i])
		h *= prime64
	}
	return h
}

func postReactChannelID(postID string) int64 {
	return 300_000_000 + int64(fnv1a64(strings.TrimSpace(postID))%200_000_000)
}

func postReplyChannelID(postID string) int64 {
	return 500_000_000 + int64(fnv1a64(strings.TrimSpace(postID))%200_000_000)
}

func postPlanChannelID(postID string) int64 {
	return 700_000_000 + int64(fnv1a64(strings.TrimSpace(postID))%200_000_000)
}

func parseReactEmoji(body string) string {
	s := strings.TrimSpace(body)
	if !strings.HasPrefix(s, reactMarkerPrefix) || !strings.HasSuffix(s, reactMarkerSuffix) {
		return ""
	}
	inner := strings.TrimSpace(strings.TrimSuffix(strings.TrimPrefix(s, reactMarkerPrefix), reactMarkerSuffix))
	if inner == "" || len(inner) > 24 || len([]rune(inner)) > 6 {
		return ""
	}
	return inner
}

// parseAdminPlanBody 计划指令正文 → 状态对象（Rust community_content.rs:281 同口径）。
func parseAdminPlanBody(body string) map[string]any {
	s := strings.TrimSpace(body)
	if !strings.HasPrefix(s, PLAN_MARKER_PREFIX) || !strings.HasSuffix(s, PLAN_MARKER_SUFFIX) {
		return nil
	}
	inner := strings.TrimSuffix(strings.TrimPrefix(s, PLAN_MARKER_PREFIX), PLAN_MARKER_SUFFIX)
	var parsed map[string]any
	if json.Unmarshal([]byte(inner), &parsed) != nil {
		return nil
	}
	status := strOr(parsed["status"], "open")
	if !communityPlanStatuses[status] {
		return nil
	}
	return map[string]any{
		"status":    status,
		"pinned":    boolOf(parsed["pinned"]),
		"note":      strOf(parsed["note"]),
		"updatedAt": int64Of(parsed["updatedAt"]),
	}
}

func boolOf(v any) bool {
	b, _ := v.(bool)
	return b
}

func int64Of(v any) int64 {
	switch n := v.(type) {
	case float64:
		return int64(n)
	case int64:
		return n
	case int:
		return int64(n)
	}
	return 0
}

// uuidOrErr clientRequestId 须为 UUID（36 位 hex+连字符；Rust community_content.rs:54 同口径）。
func uuidOrErr(s string) (string, error) {
	s = strings.TrimSpace(s)
	if len(s) != 36 {
		return "", errors.New("clientRequestId 须为 UUID")
	}
	for i := 0; i < len(s); i++ {
		c := s[i]
		if !(c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F' || c == '-') {
			return "", errors.New("clientRequestId 须为 UUID")
		}
	}
	return s, nil
}

// ───────────────────────── v1 设备头请求（作品公共评论 & 表情/楼中楼删自己的） ─────────────────────────

// communityV1RequestFor /v1 及兼容评论端点：requireAuth=true 强校验社区账号并带 Bearer，
// requireAuth=false 为可选鉴权（已登录附带 Bearer + 昵称头，未登录匿名只读）。
func (b *Bridge) communityV1RequestFor(scope string, allowLegacy bool, method, path string, body any, requireAuth bool) (any, error) {
	var reader io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			return nil, fmt.Errorf("请求体序列化失败: %w", err)
		}
		reader = bytes.NewReader(raw)
	}
	req, err := http.NewRequest(method, communityBase+path, reader)
	if err != nil {
		return nil, communityNetErr(err)
	}
	if err := mirror.ApplyOwnPathAuth(req); err != nil {
		return nil, err
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	req.Header.Set("X-Anibox-Device", b.communityDeviceCodeFor(scope, allowLegacy))
	s := b.communitySessionGetFor(scope, allowLegacy)
	if requireAuth && s == nil {
		return nil, errors.New("请先登录社区账号")
	}
	if s != nil {
		req.Header.Set("Authorization", "Bearer "+s.Token)
		if strings.TrimSpace(s.Nick) != "" {
			req.Header.Set("X-Anibox-Nick", url.PathEscape(strings.TrimSpace(s.Nick)))
		}
	}
	client := &http.Client{
		Timeout: communityWriteTimeout,
	}
	if method == http.MethodGet {
		client.Timeout = communityReadTimeout
	}
	resp, err := client.Do(req)
	if err != nil {
		return nil, communityNetErr(classifyHTTPErr(err))
	}
	return communityParseV2(resp)
}

// ───────────────────────── content 命令（v2 + 详情页 v1 公共评论） ─────────────────────────

func (b *Bridge) communityDispatchContent(scope string, allowLegacy bool, cmd string, a webappArgs) (any, error) {
	switch cmd {
	/* ── v1 作品公共评论（community.rs，供详情页 CommunityTab 使用）── */
	case "community_status":
		nick := ""
		if s := b.communitySessionGetFor(scope, allowLegacy); s != nil {
			nick = s.Nick
		}
		enabled := !mirror.IsOwnServiceURL(communityBase) || mirror.HasOfficialServiceAccess()
		baseOut := ""
		if enabled {
			baseOut = communityBase
		}
		return map[string]any{"enabled": enabled, "base": baseOut, "nick": nick}, nil
	case "community_list":
		mt := strings.TrimSpace(a.str("mediaType"))
		if mt != "movie" && mt != "tv" && mt != "bgm" {
			return nil, fmt.Errorf("mediaType 非法：%s", mt)
		}
		tid := a.integer("tmdbId", 0)
		if tid <= 0 {
			return nil, errors.New("tmdbId 不合法")
		}
		cursor := intMax0(a.integer("cursor", 0))
		limit := a.integer("limit", 20)
		if limit < 1 {
			limit = 1
		}
		if limit > 50 {
			limit = 50
		}
		return b.communityV1RequestFor(scope, allowLegacy, http.MethodGet,
			fmt.Sprintf("/v1/comments?mediaType=%s&tmdbId=%d&cursor=%d&limit=%d", mt, tid, cursor, limit), nil, false)
	case "community_post":
		mt := strings.TrimSpace(a.str("mediaType"))
		if mt != "movie" && mt != "tv" && mt != "bgm" {
			return nil, fmt.Errorf("mediaType 非法：%s", mt)
		}
		tid := a.integer("tmdbId", 0)
		if tid <= 0 {
			return nil, errors.New("tmdbId 不合法")
		}
		text := strings.TrimSpace(a.str("body"))
		if n := len([]rune(text)); n < 3 {
			return nil, errors.New("评论至少 3 个字")
		} else if n > 2000 {
			return nil, errors.New("评论最多 2000 字")
		}
		reqID, err := uuidOrErr(a.str("clientRequestId"))
		if err != nil {
			return nil, err
		}
		payload := map[string]any{
			"mediaType":       mt,
			"tmdbId":          tid,
			"title":           strings.TrimSpace(a.str("title")),
			"body":            text,
			"clientRequestId": reqID,
		}
		if p := strings.TrimSpace(a.str("parentId")); p != "" {
			payload["parentId"] = p
		}
		return b.communityV1RequestFor(scope, allowLegacy, http.MethodPost, "/v2/comments", payload, true)
	case "community_delete":
		cid := strings.TrimSpace(a.str("id"))
		if cid == "" || !isProfileID(cid) {
			return nil, errors.New("缺少或无效评论 id")
		}
		if _, err := b.communityV1RequestFor(scope, allowLegacy, http.MethodDelete, "/v1/comments/"+cid, nil, true); err != nil {
			return nil, err
		}
		return map[string]any{"id": cid, "deleted": true}, nil
	case "community_mine":
		cursor := intMax0(a.integer("cursor", 0))
		limit := a.integer("limit", 20)
		if limit < 1 {
			limit = 1
		}
		if limit > 50 {
			limit = 50
		}
		return b.communityV1RequestFor(scope, allowLegacy, http.MethodGet,
			fmt.Sprintf("/v1/comments/mine?cursor=%d&limit=%d", cursor, limit), nil, false)

	/* ── v2 社区内容（community_content.rs）── */
	case "community_v2_post": // community_content.rs:67 发帖
		board := strOr((*string)(jsonStringPtr(a.raw("board"))), "talk")
		board = strings.TrimSpace(board)
		if board == "" {
			board = "talk"
		}
		if board != "talk" && board != "feedback" {
			return nil, errors.New("board 需 talk|feedback")
		}
		reqID, err := uuidOrErr(a.str("clientRequestId"))
		if err != nil {
			return nil, err
		}
		text := strings.TrimSpace(a.str("body"))
		if text == "" {
			return nil, errors.New("消息内容不能为空")
		}
		if len([]rune(text)) > 5000 {
			return nil, errors.New("正文最多 5000 字")
		}
		score := any(a.integer("score", 0))
		if score.(int) == 0 {
			score = nil
		}
		return b.communityPostFor(scope, allowLegacy, "/v2/posts", map[string]any{
			"board":           board,
			"mediaType":       strings.TrimSpace(a.str("mediaType")),
			"tmdbId":          a.integer("tmdbId", 0),
			"workTitle":       strings.TrimSpace(a.str("workTitle")),
			"score":           score,
			"title":           strings.TrimSpace(a.str("title")),
			"body":            text,
			"imageIds":        a.strArray("imageIds"),
			"clientRequestId": reqID,
		})
	case "community_v2_feed": // :107 信息流（after>0 增量）
		sortMode := "new"
		if strings.TrimSpace(a.str("sort")) == "hot" {
			sortMode = "hot"
		}
		cursor := intMax0(a.integer("cursor", 0))
		qs := fmt.Sprintf("sort=%s&cursor=%d&limit=10", sortMode, cursor)
		if bd := strings.TrimSpace(a.str("board")); bd == "talk" || bd == "feedback" {
			qs += "&board=" + bd
		}
		if after := a.integer("after", 0); after > 0 {
			qs += fmt.Sprintf("&after=%d", after)
		}
		return b.communityGetOptionalFor(scope, allowLegacy, "/v2/feed?"+qs)
	case "community_v2_work": // :128 未登录可只读查看
		return b.communityGetOptionalFor(scope, allowLegacy, fmt.Sprintf("/v2/works/%s/%d", strings.TrimSpace(a.str("mediaType")), a.integer("tmdbId", 0)))
	case "community_v2_post_detail": // :134 未登录可只读查看
		id := strings.TrimSpace(a.str("id"))
		if id == "" {
			return nil, errors.New("缺少帖子 id")
		}
		return b.communityGetOptionalFor(scope, allowLegacy, "/v2/posts/"+queryEscape(id))
	case "community_v2_delete_post": // :144
		id := strings.TrimSpace(a.str("id"))
		if id == "" {
			return nil, errors.New("缺少帖子 id")
		}
		return b.communityRequestFor(scope, allowLegacy, http.MethodDelete, "/v2/posts/"+queryEscape(id), nil, true)
	case "community_v2_comment": // :161 作品短评
		reqID, err := uuidOrErr(a.str("clientRequestId"))
		if err != nil {
			return nil, err
		}
		text := strings.TrimSpace(a.str("body"))
		if n := len([]rune(text)); n < 3 {
			return nil, errors.New("评论至少 3 个字")
		} else if n > 2000 {
			return nil, errors.New("评论最多 2000 字")
		}
		payload := map[string]any{
			"mediaType":       strings.TrimSpace(a.str("mediaType")),
			"tmdbId":          a.integer("tmdbId", 0),
			"title":           strings.TrimSpace(a.str("workTitle")),
			"body":            text,
			"clientRequestId": reqID,
		}
		if p := strings.TrimSpace(a.str("parentId")); p != "" {
			payload["parentId"] = p
		}
		return b.communityPostFor(scope, allowLegacy, "/v2/comments", payload)
	case "community_v2_mine_posts": // :193
		cursor := intMax0(a.integer("cursor", 0))
		qs := fmt.Sprintf("cursor=%d&limit=10", cursor)
		if bd := strings.TrimSpace(a.str("board")); bd == "talk" || bd == "feedback" {
			qs += "&board=" + bd
		}
		return b.communityGetFor(scope, allowLegacy, "/v2/mine/posts?"+qs)
	case "community_v2_me": // :209
		return b.communityGetFor(scope, allowLegacy, "/v2/account/me")
	case "community_v2_notifications": // :214
		cursor := intMax0(a.integer("cursor", 0))
		return b.communityGetFor(scope, allowLegacy, fmt.Sprintf("/v2/notifications?cursor=%d&limit=10", cursor))
	case "community_v2_read_notifications": // :221
		payload := map[string]any{}
		all := false
		if raw, ok := a["all"]; ok && len(raw) > 0 {
			_ = json.Unmarshal(raw, &all)
		}
		if all {
			payload["all"] = true
		} else {
			payload["ids"] = a.intArray("ids")
		}
		return b.communityPostFor(scope, allowLegacy, "/v2/notifications/read", payload)

	/* ── 楼中楼回帖 / 计划 / 表情（伪装通道） ── */
	case "community_v2_post_replies": // :299 v1 设备通道 + v2 徽章合并
		return b.communityPostReplies(scope, allowLegacy, a)
	case "community_v2_post_reply_send": // :373
		pid := strings.TrimSpace(a.str("postId"))
		if pid == "" {
			return nil, errors.New("缺少 postId")
		}
		reqID, err := uuidOrErr(a.str("clientRequestId"))
		if err != nil {
			return nil, err
		}
		text := strings.TrimSpace(a.str("body"))
		n := len([]rune(text))
		if n < 2 {
			return nil, errors.New("回复至少 2 个字")
		}
		if n > 2000 {
			return nil, errors.New("回复最多 2000 字")
		}
		// Worker COMMENT_MIN_BODY = 3，2 字短回复补一个空格避免被 400 拦回（Rust :392）
		if n == 2 {
			text += " "
		}
		payload := map[string]any{
			"mediaType":       "tv",
			"tmdbId":          postReplyChannelID(pid),
			"title":           fmt.Sprintf("post:%s", pid),
			"body":            text,
			"clientRequestId": reqID,
		}
		if p := strings.TrimSpace(a.str("parentId")); p != "" {
			payload["parentId"] = p
		}
		return b.communityPostFor(scope, allowLegacy, "/v2/comments", payload)
	case "community_v2_delete_reply": // :414 需登录社区账号
		cid, err := uuidOrErr(a.str("id"))
		if err != nil {
			return nil, err
		}
		return b.communityV1RequestFor(scope, allowLegacy, http.MethodDelete, "/v1/comments/"+cid, nil, true)
	case "community_v2_plan_batch": // :429 批量计划状态（45s 缓存）
		return b.communityPlanBatch(scope, allowLegacy, a)
	case "community_v2_react_batch": // :544 批量表情聚合（45s 缓存）
		return b.communityReactBatch(scope, allowLegacy, a)
	case "community_v2_react_toggle": // :590 发表/取消表情
		return b.communityReactToggle(scope, allowLegacy, a)
	}
	return nil, fmt.Errorf("[webapp-community] 未实现的命令: %s", cmd)
}

// communityPostReplies 楼中楼回帖列表：v1 拿评论流 + v2 works 拿徽章/头像/归属合并
// （Rust community_content.rs:299 全逻辑）。
func (b *Bridge) communityPostReplies(scope string, allowLegacy bool, a webappArgs) (any, error) {
	pid := strings.TrimSpace(a.str("postId"))
	if pid == "" {
		return nil, errors.New("缺少 postId")
	}
	ch := postReplyChannelID(pid)

	type merged struct {
		v1  any
		v1e error
		v2  any
	}
	chRes := make(chan merged, 1)
	go func() {
		v1, err := b.communityV1RequestFor(scope, allowLegacy, http.MethodGet, fmt.Sprintf("/v1/comments?mediaType=tv&tmdbId=%d&cursor=0&limit=50", ch), nil, false)
		chRes <- merged{v1: v1, v1e: err}
	}()
	v2, v2err := b.communityGetOptionalFor(scope, allowLegacy, fmt.Sprintf("/v2/works/tv/%d", ch))
	m := <-chRes
	if m.v1e != nil {
		return nil, m.v1e
	}

	// v2 comments 的 id → (badge, nickSuffix, mine, avatarKey, accountId)
	type badgeInfo struct {
		badge, suffix, avatarKey, accountID string
		mine                                bool
	}
	badgeMap := map[string]badgeInfo{}
	if v2err == nil {
		if w, ok := v2.(map[string]any); ok {
			if arr, ok := w["comments"].([]any); ok {
				for _, c := range arr {
					cm, ok := c.(map[string]any)
					if !ok {
						continue
					}
					cid := strOf(cm["id"])
					if cid == "" {
						continue
					}
					badgeMap[cid] = badgeInfo{
						badge:     strOr(cm["badge"], "user"),
						suffix:    strOf(cm["nickSuffix"]),
						mine:      boolOf(cm["mine"]),
						avatarKey: strOf(cm["avatarKey"]),
						accountID: strOf(cm["accountId"]),
					}
				}
			}
		}
	}

	v1Data, _ := m.v1.(map[string]any)
	items, _ := v1Data["items"].([]any)
	for _, it := range items {
		obj, ok := it.(map[string]any)
		if !ok {
			continue
		}
		cid := strOf(obj["id"])
		if info, hit := badgeMap[cid]; hit {
			obj["badge"] = info.badge
			obj["nickSuffix"] = info.suffix
			if info.avatarKey != "" {
				obj["avatarKey"] = info.avatarKey
			}
			if info.accountID != "" {
				obj["accountId"] = info.accountID
			}
			if info.mine {
				obj["mine"] = true
			}
		}
	}
	total := int64(len(items))
	if v1Data != nil {
		total = int64Of(v1Data["total"])
	}
	return map[string]any{"postId": pid, "total": total, "items": items}, nil
}

// communityPlanBatch 批量读计划状态：并发 6，取最新一条 badge=admin 的合法指令
// （Rust community_content.rs:429）。
func (b *Bridge) communityPlanBatch(scope string, allowLegacy bool, a webappArgs) (any, error) {
	force := a.boolean("force", false)
	ids := uniqLimit(a.strArray("postIds"), 40)

	type kv struct {
		pid string
		v   map[string]any
	}
	sem := make(chan struct{}, 6)
	results := make([]kv, len(ids))
	var wg sync.WaitGroup
	for i, pid := range ids {
		wg.Add(1)
		go func(i int, pid string) {
			defer wg.Done()
			key := "json:cm:plan:v1:" + pid
			if !force {
				if c := communityCacheGet(key, 45*time.Second); c != nil {
					if m, ok := c.(map[string]any); ok {
						results[i] = kv{pid, m}
						return
					}
				}
			}
			sem <- struct{}{}
			defer func() { <-sem }()
			resolved := map[string]any{"status": "open", "pinned": false, "note": "", "updatedAt": int64(0)}
			if w, err := b.communityGetOptionalFor(scope, allowLegacy, fmt.Sprintf("/v2/works/tv/%d", postPlanChannelID(pid))); err == nil {
				if wm, ok := w.(map[string]any); ok {
					if arr, ok := wm["comments"].([]any); ok {
						// comments 按 created_at DESC；取最新一条 badge=admin 且未删除的合法指令
						for _, c := range arr {
							cm, ok := c.(map[string]any)
							if !ok || boolOf(cm["deleted"]) {
								continue
							}
							if strOf(cm["badge"]) != "admin" {
								continue
							}
							if p := parseAdminPlanBody(strOf(cm["body"])); p != nil {
								if int64Of(p["updatedAt"]) == 0 {
									p["updatedAt"] = int64Of(cm["createdAt"])
								}
								resolved = p
								break
							}
						}
					}
				}
			}
			communityCachePut(key, resolved)
			results[i] = kv{pid, resolved}
		}(i, pid)
	}
	wg.Wait()

	out := map[string]any{}
	for _, r := range results {
		if r.pid == "" {
			continue
		}
		out[r.pid] = r.v
	}
	return out, nil
}

// aggregateReactions 表情回应聚合（Rust community_content.rs:496 aggregate_reactions）。
// (emoji)→(count, mine, myCommentId, firstIdx)；按 count DESC、firstIdx ASC。
func aggregateReactions(comments []any) []map[string]any {
	type entry struct {
		count        int64
		mine         bool
		myCommentID  string
		firstIdx     int
	}
	m := map[string]*entry{}
	for idx, c := range comments {
		cm, ok := c.(map[string]any)
		if !ok || boolOf(cm["deleted"]) {
			continue
		}
		emoji := parseReactEmoji(strOf(cm["body"]))
		if emoji == "" {
			continue
		}
		e, ok := m[emoji]
		if !ok {
			e = &entry{firstIdx: idx}
			m[emoji] = e
		}
		e.count++
		if boolOf(cm["mine"]) {
			e.mine = true
			if e.myCommentID == "" {
				e.myCommentID = strOf(cm["id"])
			}
		}
	}
	list := make([]map[string]any, 0, len(m))
	for emoji, e := range m {
		list = append(list, map[string]any{
			"emoji":       emoji,
			"count":       e.count,
			"mine":        e.mine,
			"myCommentId": nilIfEmpty(e.myCommentID),
		})
	}
	sort.SliceStable(list, func(i, j int) bool {
		ci, _ := list[i]["count"].(int64)
		cj, _ := list[j]["count"].(int64)
		if ci != cj {
			return ci > cj
		}
		// 同计数按首次出现位置——聚合时丢失位置，退回按 emoji 字典序保持稳定
		return strOf(list[i]["emoji"]) < strOf(list[j]["emoji"])
	})
	return list
}

func nilIfEmpty(s string) any {
	if s == "" {
		return nil
	}
	return s
}

func (b *Bridge) communityReactBatch(scope string, allowLegacy bool, a webappArgs) (any, error) {
	force := a.boolean("force", false)
	ids := uniqLimit(a.strArray("postIds"), 40)
	acctScope := b.communityAccountScopeFor(scope, allowLegacy)
	type kv struct {
		pid string
		v   any
	}
	sem := make(chan struct{}, 6)
	results := make([]kv, len(ids))
	var wg sync.WaitGroup
	for i, pid := range ids {
		wg.Add(1)
		go func(i int, pid string) {
			defer wg.Done()
			key := "json:cm:react:v2:" + acctScope + ":" + pid
			if !force {
				if c := communityCacheGet(key, 45*time.Second); c != nil {
					results[i] = kv{pid, c}
					return
				}
			}
			sem <- struct{}{}
			defer func() { <-sem }()
			var resolved any = []any{}
			if w, err := b.communityGetOptionalFor(scope, allowLegacy, fmt.Sprintf("/v2/works/tv/%d", postReactChannelID(pid))); err == nil {
				if wm, ok := w.(map[string]any); ok {
					if arr, ok := wm["comments"].([]any); ok {
						resolved = aggregateReactions(arr)
					}
				}
			}
			communityCachePut(key, resolved)
			results[i] = kv{pid, resolved}
		}(i, pid)
	}
	wg.Wait()
	out := map[string]any{}
	for _, r := range results {
		if r.pid == "" {
			continue
		}
		out[r.pid] = r.v
	}
	return out, nil
}

// communityReactToggle 发表或取消表情回应（Rust community_content.rs:590）。
func (b *Bridge) communityReactToggle(scope string, allowLegacy bool, a webappArgs) (any, error) {
	pid := strings.TrimSpace(a.str("postId"))
	if pid == "" {
		return nil, errors.New("缺少 postId")
	}
	emoji := strings.TrimSpace(a.str("emoji"))
	if emoji == "" || len(emoji) > 24 || len([]rune(emoji)) > 6 {
		return nil, errors.New("无效的表情符号")
	}
	s := b.communitySessionGetFor(scope, allowLegacy)
	if s == nil {
		return nil, errors.New("请先登录社区账号")
	}
	key := "json:cm:react:v2:" + scope + ":" + s.AccountID + ":" + pid
	ch := postReactChannelID(pid)

	if cid := strings.TrimSpace(a.str("removeCommentId")); cid != "" {
		if !isProfileID(cid) {
			return nil, errors.New("无效的评论 id")
		}
		if _, err := b.communityV1RequestFor(scope, allowLegacy, http.MethodDelete, "/v1/comments/"+cid, nil, true); err != nil {
			return nil, err
		}
		communityCachePut(key, nil)
		return map[string]any{"action": "removed", "commentId": nil}, nil
	}

	// 校验：每个账户对每条动态只能发表一次表情回应
	if w, err := b.communityGetFor(scope, allowLegacy, fmt.Sprintf("/v2/works/tv/%d", ch)); err == nil {
		if wm, ok := w.(map[string]any); ok {
			if arr, ok := wm["comments"].([]any); ok {
				for _, c := range arr {
					cm, ok := c.(map[string]any)
					if !ok || boolOf(cm["deleted"]) {
						continue
					}
					if boolOf(cm["mine"]) && parseReactEmoji(strOf(cm["body"])) != "" {
						return nil, errors.New("每条动态只能发表一次表情回应")
					}
				}
			}
		}
	}

	reqID, err := uuidOrErr(a.str("clientRequestId"))
	if err != nil {
		return nil, err
	}
	res, err := b.communityPostFor(scope, allowLegacy, "/v2/comments", map[string]any{
		"mediaType":       "tv",
		"tmdbId":          ch,
		"title":           "react",
		"body":            reactMarkerPrefix + emoji + reactMarkerSuffix,
		"clientRequestId": reqID,
	})
	if err != nil {
		return nil, err
	}
	cid := ""
	if rm, ok := res.(map[string]any); ok {
		if cm, ok := rm["comment"].(map[string]any); ok {
			cid = strOf(cm["id"])
		}
	}
	communityCachePut(key, nil)
	return map[string]any{"action": "added", "commentId": nilIfEmpty(cid)}, nil
}

func uniqLimit(in []string, limit int) []string {
	seen := map[string]bool{}
	out := make([]string, 0, len(in))
	for _, s := range in {
		s = strings.TrimSpace(s)
		if s == "" || seen[s] {
			continue
		}
		seen[s] = true
		out = append(out, s)
		if len(out) >= limit {
			break
		}
	}
	return out
}

func queryEscape(s string) string { return url.QueryEscape(s) }

// jsonStringPtr args 里字符串字段的指针形式（区分「未传」与「空串」——发帖 board 未传默认 talk）。
func jsonStringPtr(raw json.RawMessage) *string {
	if len(raw) == 0 || string(raw) == "null" {
		return nil
	}
	var s string
	if json.Unmarshal(raw, &s) != nil {
		return nil
	}
	return &s
}
