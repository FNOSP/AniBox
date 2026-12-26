// webapp_invoke.go —— [fpk-webapp] 自建 SPA 的 fnOS 媒体库命令族转发。
//
// 桌面端的这组命令（get_items / get_item_detail / search_items / get_seasons /
// get_episodes / get_continue_watching / get_carousel_items / get_media_versions /
// 收藏 / 观看状态 / 元数据编辑 / 刮削）原本走 Tauri invoke → Rust fnapi 直连飞牛；
// 网页端没有 Rust 进程，由本文件在 Go 后端以「服务端 Authx 签名 + 浏览器 Cookie 转发」
// 提供同语义端点。命令清单与 Rust 侧逐条对齐（见各 case 注释的 lib.rs 行号）。
//
// 统一入口：POST /app/anibox/api/bridge/webapp/invoke   body {cmd, args}
// 返回：fnOS 原始 JSON（{code,data,...} 或 data 本体），错误统一 {ok:false,error}。
//
// Cookie：与 handleFnOS 同规——优先浏览器自动附带的全量 Cookie（含 httpOnly 门禁
// Cookie），缺失时回落 body.cookie（老 payload 兼容）。Host 保留浏览器原始值。
package bridge

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"

	"fntvplus/internal/gateway"
)

// webappInvokeBody 统一入口请求体。
type webappInvokeBody struct {
	Cmd    string          `json:"cmd"`
	Args   json.RawMessage `json:"args"`
	Cookie string          `json:"cookie"` // 可选：老 payload 兼容（一般用浏览器自动 Cookie）
}

// webappArgs 便于按字段取参的小工具：args 可能是对象或 null。
type webappArgs map[string]json.RawMessage

func (a webappArgs) str(key string) string {
	if raw, ok := a[key]; ok {
		var s string
		if err := json.Unmarshal(raw, &s); err == nil {
			return s
		}
		// 数字/其他标量退化成字符串（Tauri 参数都是强类型，这里宽容收）
		var v any
		if err := json.Unmarshal(raw, &v); err == nil {
			return fmt.Sprintf("%v", v)
		}
	}
	return ""
}

func (a webappArgs) boolean(key string, def bool) bool {
	if raw, ok := a[key]; ok {
		var b bool
		if err := json.Unmarshal(raw, &b); err == nil {
			return b
		}
	}
	return def
}

func (a webappArgs) integer(key string, def int) int {
	if raw, ok := a[key]; ok {
		var n int64
		if err := json.Unmarshal(raw, &n); err == nil {
			return int(n)
		}
		var f float64
		if err := json.Unmarshal(raw, &f); err == nil && f > 0 {
			return int(f)
		}
	}
	return def
}

func (a webappArgs) raw(key string) json.RawMessage {
	return a[key]
}

// MountWebapp 把 webapp 命令族挂到 bridge 路由（Mount 末尾调用）。
func (b *Bridge) MountWebapp(mux *http.ServeMux) {
	mux.HandleFunc("/app/anibox/api/bridge/webapp/invoke", b.webappInvoke)
	// 账号密码直连登录桥、FN ID 飞牛官方页授权跳转、飞牛快捷授权入口与注销接口
	mux.HandleFunc("/app/anibox/api/bridge/webapp/login", b.handleWebappLogin)
	mux.HandleFunc("/app/anibox/api/bridge/webapp/fnid-oauth-start", b.handleWebappFnIdOAuthStart)
	mux.HandleFunc("/app/anibox/api/bridge/webapp/logout", b.handleWebappLogout)
	mux.HandleFunc("/app/anibox/api/bridge/webapp/oauth/start", b.handleWebappOAuthStart)
	// 账号使用模式（单人直连 vs 多人独立浏览器）读写与切换
	mux.HandleFunc("/app/anibox/api/bridge/webapp/account-mode", b.handleWebappAccountMode)
	// Web 端（fpk）更新检测：腾讯 CNB 独立清单优先，官网其次，GitHub 兜底
	mux.HandleFunc("/app/anibox/api/bridge/webapp/update/check", b.handleWebappUpdateCheck)
	// [lc-2535] 社区 v2 命令族 + 图片管线（token 服务端持有），见 community_invoke.go
	b.MountCommunity(mux)
	// [lc-2540] 桌面命令族（trakt_/bgm_/iptv_ 等下划线命名 → 各 desktop_*.go）
	b.MountDesktop(mux)
	// NAS 增强服务端管理接口：外部客户端授权码、本地智能片头片尾分析、内置 danmu_api、akiralereal/iptv 与红果短剧引擎托管
	b.MountClientAuth(mux)
	b.MountSmartSkip(mux)
	b.MountBuiltinDanmu(mux)
	b.MountBuiltinIptv(mux)
	b.MountBuiltinDuanju(mux)
}

// webappInvoke 统一命令分发。每个 case 对齐 Rust 侧命令注释里的飞牛端点。
func (b *Bridge) webappInvoke(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var body webappInvokeBody
	if err := json.NewDecoder(io.LimitReader(r.Body, 4*1024*1024)).Decode(&body); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json: "+err.Error())
		return
	}
	cmd := strings.TrimSpace(body.Cmd)
	if cmd == "" {
		writeErr(w, http.StatusBadRequest, "缺少 cmd")
		return
	}
	var args webappArgs
	if len(body.Args) > 0 && string(body.Args) != "null" {
		if err := json.Unmarshal(body.Args, &args); err != nil {
			writeErr(w, http.StatusBadRequest, "bad args: "+err.Error())
			return
		}
	}
	// 优先复用浏览器已有 Trim-MC-token Cookie，其次使用服务端持久化保存的 token。
	call, hasStoredToken := b.authedFnOSCall(r)

	// 除会话探针与纯外部 TMDB 公开接口外，其余全部命令均访问飞牛影视资源，未登录返回 401。
	switch cmd {
	case "probe_session", "tmdb_search", "tmdb_mini_batch", "tmdb_polaris_shelf", "tmdb_discover":
		// 放行（probe_session 内部自行校验并自动同步凭据；tmdb_* 仅访问外部 TMDB 不碰飞牛）
	default:
		if !hasStoredToken {
			writeErr(w, http.StatusUnauthorized, "尚未登录飞牛影视，请先登录")
			return
		}
	}

	// fnOS GET / POST / DELETE 调用的薄壳：端点白名单内的路径 + 服务端 Authx 签名。
	fnGet := func(path string) (map[string]any, error) {
		return b.callFnOSJSON(http.MethodGet, path, nil, call)
	}
	fnPost := func(path string, payload any) (map[string]any, error) {
		raw, _ := json.Marshal(payload)
		return b.callFnOSJSON(http.MethodPost, path, json.RawMessage(raw), call)
	}
	fnPut := func(path string, payload any) (map[string]any, error) {
		raw, _ := json.Marshal(payload)
		return b.callFnOSJSON(http.MethodPut, path, json.RawMessage(raw), call)
	}
	fnDeleteJSON := func(path string, payload any) (map[string]any, error) {
		raw, _ := json.Marshal(payload)
		return b.callFnOSJSON(http.MethodDelete, path, json.RawMessage(raw), call)
	}

	switch cmd {
	/* ── 媒体库列表/详情/搜索（lib.rs:684/736/1513/1633/1675/1850）── */
	case "get_media_libs": // GET /v/api/v1/mediadb/list
		b.webappCallFn(w, func() (map[string]any, error) { return fnGet("/v/api/v1/mediadb/list") })
	case "get_items", "get_items_global", "get_carousel_items":
		// POST /v/api/v1/item/list。body 构造在 Rust 侧有过滤白名单/排序收敛/分页逻辑；
		// 网页端把这些留在前端 api 层做（同口径函数），Go 侧只透传已构造好的 body。
		var payload any
		if len(args.raw("body")) > 0 {
			if err := json.Unmarshal(args.raw("body"), &payload); err != nil {
				writeErr(w, http.StatusBadRequest, "bad body: "+err.Error())
				return
			}
		}
		if payload == nil {
			writeErr(w, http.StatusBadRequest, "缺少 body（item/list 请求体）")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnPost("/v/api/v1/item/list", payload) })
	case "get_item_detail": // GET /v/api/v1/item/{guid}（缓存/元数据覆盖在前端 api 层）
		guid := strings.TrimSpace(args.str("guid"))
		if !gateway.SafePathToken(guid) {
			writeErr(w, http.StatusBadRequest, "缺少或非法 guid")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnGet("/v/api/v1/item/" + url.PathEscape(guid)) })
	case "get_seasons": // GET /v/api/v1/season/list/{剧guid}
		guid := strings.TrimSpace(args.str("guid"))
		if !gateway.SafePathToken(guid) {
			writeErr(w, http.StatusBadRequest, "缺少或非法 guid")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnGet("/v/api/v1/season/list/" + url.PathEscape(guid)) })
	case "get_episodes": // GET /v/api/v1/episode/list/{季guid}
		guid := strings.TrimSpace(args.str("guid"))
		if !gateway.SafePathToken(guid) {
			writeErr(w, http.StatusBadRequest, "缺少或非法 guid")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnGet("/v/api/v1/episode/list/" + url.PathEscape(guid)) })
	case "search_items": // GET /v/api/v1/search/list?q=（个别版本仅收 POST，降级重试并按桌面端 search_item_view 归一化，对齐 Rust lib.rs:2121）
		q := strings.TrimSpace(args.str("query"))
		cat := args.str("category")
		pageNum := args.integer("page", 1)
		if q == "" {
			writeJSON(w, http.StatusOK, map[string]any{
				"list":     []any{},
				"total":    0,
				"query":    "",
				"category": cat,
				"page":     pageNum,
			})
			return
		}
		// GET+query 的签名口径照 Rust build_query：URL 带编码值，签名数据 = 原始 k=v 串
		v, err := b.callFnOSGetQuery("/v/api/v1/search/list", [][2]string{{"q", q}}, call)
		if err != nil || !fnRespOK(v) {
			if v2, err2 := fnPost("/v/api/v1/search/list", map[string]any{"q": q}); err2 == nil && fnRespOK(v2) {
				v, err = v2, nil
			}
		}
		if err != nil {
			writeErr(w, http.StatusBadGateway, err.Error())
			return
		}
		if !fnRespOK(v) {
			writeErr(w, http.StatusBadGateway, fmt.Sprintf("搜索接口返回错误: %v", v["msg"]))
			return
		}
		rawList := extractSearchRawList(v)
		out := make([]map[string]any, 0, len(rawList))
		seen := make(map[string]struct{}, len(rawList))
		for _, item := range rawList {
			m, ok := item.(map[string]any)
			if !ok {
				continue
			}
			view := normalizeSearchItemView(m)
			guid, _ := view["guid"].(string)
			if guid != "" {
				if _, dup := seen[guid]; dup {
					continue
				}
				seen[guid] = struct{}{}
			}
			out = append(out, view)
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"list":     out,
			"total":    len(out),
			"query":    q,
			"category": cat,
			"page":     pageNum,
		})
	case "get_continue_watching": // GET /v/api/v1/play/list → 剧级改写（见 continue_watching.go）
		b.webappCallFn(w, func() (map[string]any, error) { return b.handleContinueWatching(fnGet) })
	case "get_watch_history": // 飞牛 play/list ∪ 服务端多用户台账 → 季/剧富化与作品级聚合（见 watch_history.go）
		writeJSON(w, http.StatusOK, b.handleWatchHistory(r, args, fnGet))
	case "get_watch_report": // 年度观影报告数据源（服务端多用户台账 + 日级热力图台账，不触网）
		writeJSON(w, http.StatusOK, b.handleGetWatchReport(r, args))
	case "record_watch_session": // 播放结束回填真实观看时长/进度/完成态
		writeJSON(w, http.StatusOK, b.handleRecordWatchSession(r, args))
	case "get_my_rating": // 读取当前用户对作品的个人评分与评语
		writeJSON(w, http.StatusOK, b.handleGetMyRating(r, args))
	case "set_my_rating": // 持久化当前用户对作品的个人评分与评语
		writeJSON(w, http.StatusOK, b.handleSetMyRating(r, args))

	/* ── 播放元信息 / 版本（对齐桌面 lib.rs::get_media_versions，补齐 versions + specs + selected_media_guid）── */
	case "get_media_versions":
		guid := strings.TrimSpace(args.str("guid"))
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) {
			return b.handleGetMediaVersions(guid, fnGet, fnPost)
		})
	case "get_stream_list": // GET /v/api/v1/stream/list/{guid}（mediainfo 全量字段原样透传）
		guid := strings.TrimSpace(args.str("guid"))
		if !gateway.SafePathToken(guid) {
			writeErr(w, http.StatusBadRequest, "缺少或非法 guid")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnGet("/v/api/v1/stream/list/" + url.PathEscape(guid)) })
	case "play_info": // POST /v/api/v1/play/info {item_guid}（+ 可选 media_guid 定版本）
		payload := map[string]any{"item_guid": args.str("guid")}
		if mg := strings.TrimSpace(args.str("mediaGuid")); mg != "" {
			payload["media_guid"] = mg
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnPost("/v/api/v1/play/info", payload) })
	case "fnos_subtitle_search": // 飞牛原生在线字幕搜索：POST /v/api/v1/subtitle/search {lan, media_guid}
		mg := strings.TrimSpace(args.str("mediaGuid"))
		if mg == "" {
			writeErr(w, http.StatusBadRequest, "缺少 mediaGuid")
			return
		}
		lan := strings.TrimSpace(args.str("lan"))
		if lan == "" {
			lan = "zh-CN"
		}
		b.webappCallFn(w, func() (map[string]any, error) {
			return fnPost("/v/api/v1/subtitle/search", map[string]any{
				"lan":        lan,
				"media_guid": mg,
			})
		})
	case "fnos_subtitle_download": // 飞牛原生在线字幕下载到 NAS：POST /v/api/v1/subtitle/download
		mg := strings.TrimSpace(args.str("mediaGuid"))
		trimID := strings.TrimSpace(args.str("trimId"))
		if mg == "" || trimID == "" {
			writeErr(w, http.StatusBadRequest, "缺少 mediaGuid 或 trimId")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) {
			return fnPost("/v/api/v1/subtitle/download", map[string]any{
				"media_guid":    mg,
				"trim_id":       trimID,
				"sync_download": 1,
			})
		})

	/* ── 收藏 / 观看状态 ── */
	case "get_favorites": // POST /v/api/v1/item/list {tags:{type:[...]}} 由前端构造（同 item/list 通道）
		var payload any
		if len(args.raw("body")) > 0 {
			if err := json.Unmarshal(args.raw("body"), &payload); err != nil {
				writeErr(w, http.StatusBadRequest, "bad body: "+err.Error())
				return
			}
		}
		if payload == nil {
			writeErr(w, http.StatusBadRequest, "缺少 body")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnPost("/v/api/v1/item/list", payload) })
	case "favorite_get": // GET /v/api/v1/favorite/{guid}
		guid := strings.TrimSpace(args.str("guid"))
		if !gateway.SafePathToken(guid) {
			writeErr(w, http.StatusBadRequest, "缺少或非法 guid")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnGet("/v/api/v1/favorite/" + url.PathEscape(guid)) })
	case "favorite_toggle": // PUT / DELETE /v/api/v1/item/favorite {item_guid}（对齐飞牛实测协议）
		p := extractPayloadMap(args)
		itemMap, _ := p["item"].(map[string]any)
		guid := strings.TrimSpace(firstNonEmpty(
			strOf(p["guid"]),
			strOf(p["item_guid"]),
			strOf(p["itemGuid"]),
			func() string {
				if itemMap != nil {
					return strOf(itemMap["guid"])
				}
				return ""
			}(),
		))
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		wasFav := false
		if itemMap != nil {
			if n, ok := itemMap["is_favorite"].(float64); ok && n == 1 {
				wasFav = true
			}
			if bFav, ok := itemMap["is_favorite"].(bool); ok && bFav {
				wasFav = true
			}
		}
		if bFav, ok := p["was_favorited"].(bool); ok {
			wasFav = bFav
		}
		if bFav, ok := p["wasFavorited"].(bool); ok {
			wasFav = bFav
		}
		nextFav := !wasFav
		var resp map[string]any
		var err error
		if nextFav {
			resp, err = fnPut("/v/api/v1/item/favorite", map[string]any{"item_guid": guid})
		} else {
			resp, err = fnDeleteJSON("/v/api/v1/item/favorite", map[string]any{"item_guid": guid})
		}
		if err != nil {
			writeErr(w, http.StatusBadGateway, err.Error())
			return
		}
		if resp != nil {
			if code, ok := resp["code"].(float64); ok && code != 0 {
				msg := strOf(resp["msg"])
				if msg == "" {
					msg = fmt.Sprintf("飞牛收藏接口返回错误 code=%d", int(code))
				}
				writeErr(w, http.StatusBadGateway, msg)
				return
			}
		}
		writeJSON(w, http.StatusOK, map[string]any{"favorited": nextFav})
	case "set_item_watched": // POST / DELETE /v/api/v1/item/watched {item_guid}（对齐飞牛实测协议）
		guid := strings.TrimSpace(args.str("guid"))
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		wantWatched := true
		if raw, ok := args["watched"]; ok {
			var bVal bool
			if err := json.Unmarshal(raw, &bVal); err == nil {
				wantWatched = bVal
			} else if nVal := args.integer("watched", 1); nVal == 0 {
				wantWatched = false
			}
		}
		var err error
		if wantWatched {
			_, err = fnPost("/v/api/v1/item/watched", map[string]any{"item_guid": guid})
		} else {
			_, err = fnDeleteJSON("/v/api/v1/item/watched", map[string]any{"item_guid": guid})
		}
		if err != nil {
			writeErr(w, http.StatusBadGateway, err.Error())
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"watched": wantWatched, "local": false})
	case "delete_play_record": // DELETE /v/api/v1/play/record {item_guid}（从「继续观看」移除）
		p := extractPayloadMap(args)
		guid := strings.TrimSpace(firstNonEmpty(strOf(p["guid"]), strOf(p["item_guid"]), strOf(p["itemGuid"])))
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) {
			return fnDeleteJSON("/v/api/v1/play/record", map[string]any{"item_guid": guid})
		})
	case "get_item_files": // GET /v/api/v1/media/itemfile/{guid}（删除二次确认关联文件列表）
		p := extractPayloadMap(args)
		guid := strings.TrimSpace(firstNonEmpty(strOf(p["guid"]), strOf(p["item_guid"]), strOf(p["itemGuid"])))
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) {
			return fnGet("/v/api/v1/media/itemfile/" + url.PathEscape(guid))
		})
	case "delete_media_item": // DELETE /v/api/v1/item/{guid} {delete_file, media_guids}
		p := extractPayloadMap(args)
		guid := strings.TrimSpace(firstNonEmpty(strOf(p["guid"]), strOf(p["item_guid"]), strOf(p["itemGuid"])))
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		delFile := 0
		if bv, ok := p["deleteFile"].(bool); ok && bv {
			delFile = 1
		} else if bv, ok := p["delete_file"].(bool); ok && bv {
			delFile = 1
		} else if nv, ok := p["delete_file"].(float64); ok && nv != 0 {
			delFile = 1
		}
		mediaGuids := []string{}
		if rawArr, ok := p["mediaGuids"].([]any); ok {
			for _, v := range rawArr {
				if s := strings.TrimSpace(strOf(v)); s != "" {
					mediaGuids = append(mediaGuids, s)
				}
			}
		} else if rawArr, ok := p["media_guids"].([]any); ok {
			for _, v := range rawArr {
				if s := strings.TrimSpace(strOf(v)); s != "" {
					mediaGuids = append(mediaGuids, s)
				}
			}
		}
		b.webappCallFn(w, func() (map[string]any, error) {
			return fnDeleteJSON("/v/api/v1/item/"+url.PathEscape(guid), map[string]any{
				"delete_file": delFile,
				"media_guids": mediaGuids,
			})
		})

	/* ── 进度上报（fnos_progress.rs report → POST play/record；lib.rs:956）── */
	case "report_watch_progress":
		var payload map[string]any
		if len(args.raw("payload")) > 0 {
			if err := json.Unmarshal(args.raw("payload"), &payload); err != nil {
				writeErr(w, http.StatusBadRequest, "bad payload: "+err.Error())
				return
			}
		}
		if payload == nil {
			writeErr(w, http.StatusBadRequest, "缺少 payload（play/record 请求体）")
			return
		}
		var meta map[string]any
		if len(args.raw("meta")) > 0 {
			_ = json.Unmarshal(args.raw("meta"), &meta)
		}
		// 同步落盘本用户服务端观影台账与日级热力图（不把 meta 发往飞牛，仅透传飞牛要求的 payload）
		b.recordWatchProgressFromReport(r, payload, meta)
		b.webappCallFn(w, func() (map[string]any, error) { return fnPost("/v/api/v1/play/record", payload) })

	/* ── 元数据编辑 / 刮削（lib.rs:1077 起的写接口组）── */
	case "get_edit_detail": // POST /v/api/v1/item/getEditDetail {item_guid}
		guid := strings.TrimSpace(args.str("guid"))
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnPost("/v/api/v1/item/getEditDetail", map[string]any{"item_guid": guid}) })
	case "save_edit_detail":
		var payload map[string]any
		if len(args.raw("payload")) > 0 {
			if err := json.Unmarshal(args.raw("payload"), &payload); err != nil {
				writeErr(w, http.StatusBadRequest, "bad payload: "+err.Error())
				return
			}
		}
		if payload == nil {
			writeErr(w, http.StatusBadRequest, "缺少 payload")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnPost("/v/api/v1/item/saveEditDetail", payload) })
	case "refresh_item": // POST /v/api/v1/item/refresh {item_guid, refresh_mode}（对齐 src-tauri/src/lib.rs:1357）
		p := extractPayloadMap(args)
		guid := strings.TrimSpace(firstNonEmpty(strOf(p["guid"]), strOf(p["itemGuid"]), strOf(p["item_guid"])))
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		refreshMode := parseRefreshMode(p["mode"], p["refresh_mode"])
		b.webappCallFn(w, func() (map[string]any, error) {
			return fnPost("/v/api/v1/item/refresh", map[string]any{
				"item_guid":    guid,
				"refresh_mode": refreshMode,
			})
		})
	case "scrap_search": // POST /v/api/v1/scrap/search {source, source_keyword, lan, item_guid?}（对齐 lib.rs:1390）
		p := extractPayloadMap(args)
		source := strings.TrimSpace(strOf(p["source"]))
		keyword := strings.TrimSpace(firstNonEmpty(strOf(p["keyword"]), strOf(p["source_keyword"])))
		if source == "" || keyword == "" {
			writeErr(w, http.StatusBadRequest, "缺少 source 或 keyword")
			return
		}
		lan := strings.TrimSpace(strOf(p["lan"]))
		if lan == "" {
			lan = "zh-CN"
		}
		reqBody := map[string]any{
			"source":         source,
			"source_keyword": keyword,
			"lan":            lan,
		}
		if ig := strings.TrimSpace(firstNonEmpty(strOf(p["itemGuid"]), strOf(p["item_guid"]))); ig != "" {
			reqBody["item_guid"] = ig
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnPost("/v/api/v1/scrap/search", reqBody) })
	case "scrap_rescrap": // POST /v/api/v1/scrap/rescrap（对齐 lib.rs:1420）
		p := extractPayloadMap(args)
		itemGuid := strings.TrimSpace(firstNonEmpty(strOf(p["itemGuid"]), strOf(p["item_guid"])))
		sourceID := strings.TrimSpace(firstNonEmpty(strOf(p["sourceId"]), strOf(p["source_id"])))
		source := strings.TrimSpace(strOf(p["source"]))
		typ := strings.TrimSpace(strOf(p["type"]))
		if itemGuid == "" || sourceID == "" || source == "" || typ == "" {
			writeErr(w, http.StatusBadRequest, "缺少 itemGuid / sourceId / source / type")
			return
		}
		mediaGuids := extractStringSlice(p["mediaGuids"], p["media_guids"])
		reqBody := map[string]any{
			"item_guid":   itemGuid,
			"source_id":   sourceID,
			"source":      source,
			"type":        typ,
			"media_guids": mediaGuids,
		}
		if typ == "TV" || typ == "Season" || typ == "Episode" {
			seasonNum, hasSeason := extractOptInt64(p["seasonNumber"], p["season_number"])
			if !hasSeason {
				seasonNum = -1
			}
			epNum, hasEp := extractOptInt64(p["episodeNumber"], p["episode_number"])
			if !hasEp {
				epNum = -1
			}
			tvType := strings.TrimSpace(firstNonEmpty(strOf(p["scrapTvType"]), strOf(p["scrap_tv_type"])))
			if tvType == "" {
				if seasonNum == -1 && epNum != -1 {
					tvType = "MultiEpisode"
				} else {
					tvType = "SingleEpisode"
				}
			}
			reqBody["season_number"] = seasonNum
			reqBody["episode_number"] = epNum
			reqBody["scrap_tv_type"] = tvType
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnPost("/v/api/v1/scrap/rescrap", reqBody) })
	case "scrap_unscrap": // DELETE /v/api/v1/scrap/{guid}（对齐 lib.rs）
		p := extractPayloadMap(args)
		guid := strings.TrimSpace(firstNonEmpty(strOf(p["guid"]), strOf(p["itemGuid"]), strOf(p["item_guid"])))
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		mediaGuids := extractStringSlice(p["mediaGuids"], p["media_guids"])
		b.webappCallFn(w, func() (map[string]any, error) {
			return fnDeleteJSON("/v/api/v1/scrap/"+url.PathEscape(guid), map[string]any{"media_guids": mediaGuids})
		})

	/* ── 会话探针（依次探测浏览器 Cookie 与服务端持久化 token，有效即自动双向同步）── */
	case "probe_session":
		u := gateway.FromContext(r.Context())
		installID := ""
		if b.cfg != nil {
			installID = b.cfg.InstallID()
		}
		cookieHeader := r.Header.Get("Cookie")
		aniboxTok := extractAniboxCookieToken(cookieHeader)
		nativeTok := extractNativeCookieToken(cookieHeader)
		migrated := hasLegacyCookieMigrated(cookieHeader)
		multiMode := b.IsMultiAccountMode()
		storedTok := ""
		if !multiMode {
			storedTok = b.storedFnToken()
		}
		var candidates []string
		addCand := func(tok string) {
			if tok == "" {
				return
			}
			for _, exist := range candidates {
				if exist == tok {
					return
				}
			}
			candidates = append(candidates, tok)
		}
		addCand(aniboxTok)
		if !multiMode {
			addCand(nativeTok)
			addCand(storedTok)
		}
		if len(candidates) == 0 {
			if !migrated {
				markLegacyCookieMigrated(w, r)
			}
			writeJSON(w, http.StatusOK, map[string]any{
				"ok":            true,
				"code":          0,
				"mediaAuthed":   false,
				"needMediaAuth": true,
				"installId":     installID,
				"gateway":       u,
				"data":          nil,
				"mediaError":    "",
			})
			return
		}

		var (
			lastErr          error
			mediaErr         string
			nativeAuthFailed bool
		)
		for _, cand := range candidates {
			c := buildFnOSCallWithToken(r, cand)
			v, err := b.callFnOSJSON(http.MethodGet, "/v/api/v1/user/info", nil, c)
			if err != nil {
				lastErr = err
				continue
			}
			codeVal, hasCode := v["code"].(float64)
			dataObj, _ := v["data"].(map[string]any)
			if (!hasCode || codeVal == 0) && dataObj != nil &&
				(dataObj["username"] != nil || dataObj["guid"] != nil || dataObj["user"] != nil) {
				// 缓存飞牛用户身份，供多人模式派生隔离作用域
				g, uname := extractFnUserIdentityFromMap(dataObj)
				b.cacheTokenIdentity(cand, g, uname)
				// 同步写入 AniBox 专属 anibox_fn_token（单人模式同步落盘服务端，多人模式仅写当前浏览器 Cookie）
				if (!multiMode && cand != storedTok) || cand != aniboxTok {
					b.saveFnTokenFor(w, r, cand)
				}
				// 方案二：每个浏览器首次访问且已转存有效会话后，一次性清除旧版遗留的根路径 HttpOnly Trim-MC-token 并打标；
				// 方案一兜底：若已迁移但原生 Trim-MC-token 刚刚被明确判为鉴权失效，则顺手清掉该失效 Cookie。
				if !migrated {
					if nativeTok != "" {
						expireLegacyNativeCookie(w, r)
					}
					markLegacyCookieMigrated(w, r)
				} else if nativeAuthFailed {
					expireLegacyNativeCookie(w, r)
				}
				writeJSON(w, http.StatusOK, map[string]any{
					"ok":          true,
					"code":        0,
					"mediaAuthed": true,
					"installId":   installID,
					"gateway":     u,
					"data":        dataObj,
				})
				return
			}
			if nativeTok != "" && cand == nativeTok && (!hasCode || codeVal < 500 || codeVal >= 600) {
				nativeAuthFailed = true
			}
			if msg, ok := v["msg"].(string); ok && msg != "" {
				mediaErr = msg
			} else if msg, ok := v["message"].(string); ok && msg != "" {
				mediaErr = msg
			}
		}
		if lastErr != nil && mediaErr == "" {
			writeErr(w, http.StatusBadGateway, "无法连接飞牛影视服务："+lastErr.Error())
			return
		}
		// 全部候选凭据均失效：清理 AniBox 专属 token 与服务端旧 token；
		// 仅在首次一次性迁移（带旧 Cookie）或原生 Trim-MC-token 明确鉴权失效时清除旧版根路径 Trim-MC-token。
		b.clearFnTokenFor(w, r)
		if !migrated {
			if nativeTok != "" {
				expireLegacyNativeCookie(w, r)
			}
			markLegacyCookieMigrated(w, r)
		} else if nativeAuthFailed {
			expireLegacyNativeCookie(w, r)
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":            true,
			"code":          0,
			"mediaAuthed":   false,
			"needMediaAuth": true,
			"installId":     installID,
			"gateway":       u,
			"data":          nil,
			"mediaError":    mediaErr,
		})
	case "get_media_sum": // GET /v/api/v1/mediadb/sum（lib.rs:1262，侧栏分类计数）
		b.webappCallFn(w, func() (map[string]any, error) { return fnGet("/v/api/v1/mediadb/sum") })
	case "get_favorites_list": // POST /v/api/v1/favorite/list {page}（lib.rs get_favorites 的飞牛半边）
		page := args.integer("page", 1)
		b.webappCallFn(w, func() (map[string]any, error) {
			return fnPost("/v/api/v1/favorite/list", map[string]any{"page": page, "page_size": 60})
		})

	/* ── 标签维度（lib.rs mdb_tags_get：tags 维度来自 item/list 响应，前端已够用；预留）── */
	case "mdb_tags_get":
		b.webappCallFn(w, func() (map[string]any, error) { return fnPost("/v/api/v1/tags/list", map[string]any{}) })

	/* ── [lc-2535] TMDB 检索（桌面 tmdb.rs::tmdb_search / tmdb_mini_batch 网页版）── */
	case "tmdb_search":
		var arg map[string]any
		if raw := args.raw("arg"); len(raw) > 0 && string(raw) != "null" {
			if err := json.Unmarshal(raw, &arg); err != nil {
				writeErr(w, http.StatusBadRequest, "bad arg: "+err.Error())
				return
			}
		} else if len(args) > 0 {
			// 兼容无 arg 包裹的传参（PostComposer/SourcePane 传 { arg: {...} }，照桌面 Tauri 形状）
			arg = map[string]any{}
			for k, v := range args {
				var tmp any
				if json.Unmarshal(v, &tmp) == nil {
					arg[k] = tmp
				}
			}
		}
		out, err := b.handleTmdbSearch(arg)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, out)
	case "tmdb_mini_batch":
		var items []any
		if raw := args.raw("items"); len(raw) > 0 && string(raw) != "null" {
			// 前端传 { items: [...] }（无 arg 包裹）
			if err := json.Unmarshal(raw, &items); err != nil {
				writeErr(w, http.StatusBadRequest, "bad items: "+err.Error())
				return
			}
		}
		out, err := b.handleTmdbMiniBatch(items)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, out)

	/* ── [lc-2540] 桌面 TMDB 命令族（Polaris 书架 / 五模式发现流）── */
	case "tmdb_polaris_shelf", "tmdb_discover":
		var arg map[string]any
		if raw := args.raw("arg"); len(raw) > 0 && string(raw) != "null" {
			if err := json.Unmarshal(raw, &arg); err != nil {
				writeErr(w, http.StatusBadRequest, "bad arg: "+err.Error())
				return
			}
		} else if len(args) > 0 {
			arg = map[string]any{}
			for k, v := range args {
				var tmp any
				if json.Unmarshal(v, &tmp) == nil {
					arg[k] = tmp
				}
			}
		}
		var out any
		var err error
		if cmd == "tmdb_polaris_shelf" {
			out, err = b.handleTmdbPolarisShelf(arg)
		} else {
			out, err = b.handleTmdbDiscover(arg)
		}
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, out)

	default:
		writeErr(w, http.StatusBadRequest, "未知 webapp 命令: "+cmd)
	}
}

// webappCallFn 统一回包：执行 fnOS 调用闭包，成功透传 JSON；失败 502 + {ok:false,error}。
func (b *Bridge) webappCallFn(w http.ResponseWriter, fn func() (map[string]any, error)) {
	v, err := fn()
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	if v == nil {
		v = map[string]any{}
	}
	writeJSON(w, http.StatusOK, v)
}

// callFnOSGetQuery GET+query 的 fnOS 调用。签名口径照桌面 fnapi.build_query：
// URL 带编码后的值；Authx 签名数据 = 原始 k=v 串（未编码，按 key 排序）。
func (b *Bridge) callFnOSGetQuery(path string, query [][2]string, call fnOSCall) (map[string]any, error) {
	u := b.effectiveUpstream() + path
	signParts := make([]string, 0, len(query))
	urlParts := make([]string, 0, len(query))
	for _, kv := range query {
		signParts = append(signParts, kv[0]+"="+kv[1])
		urlParts = append(urlParts, kv[0]+"="+url.QueryEscape(kv[1]))
	}
	full := u
	if len(urlParts) > 0 {
		full += "?" + strings.Join(urlParts, "&")
	}
	hdr := make(http.Header)
	if authx := genAuthx(path, strings.Join(signParts, "&")); authx != "" {
		hdr.Set("Authx", authx)
	}
	if call.Authorization != "" {
		// [lc-2513] 桌面 fnapi.rs 同款头（同 callFnOSJSON）
		hdr.Set("Authorization", call.Authorization)
		hdr.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
	}
	if call.Cookie != "" {
		hdr.Set("Cookie", call.Cookie)
	}
	resp, err := b.doFnOSRequest(nil, b.fnClient, http.MethodGet, full, nil, hdr, call.Host)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	var out map[string]any
	_ = json.NewDecoder(io.LimitReader(resp.Body, 8*1024*1024)).Decode(&out)
	return out, nil
}

// extractSearchRawList 解包飞牛 /v/api/v1/search/list 的响应（data 为数组或 {list:[...]}，或顶层 list）。
func extractSearchRawList(v map[string]any) []any {
	if v == nil {
		return nil
	}
	if d, ok := v["data"]; ok {
		if arr, ok := d.([]any); ok {
			return arr
		}
		if dm, ok := d.(map[string]any); ok {
			if arr, ok := dm["list"].([]any); ok {
				return arr
			}
		}
	}
	if arr, ok := v["list"].([]any); ok {
		return arr
	}
	return nil
}

func searchPickStr(o map[string]any, keys ...string) string {
	for _, k := range keys {
		val, ok := o[k]
		if !ok || val == nil {
			continue
		}
		switch t := val.(type) {
		case string:
			if s := strings.TrimSpace(t); s != "" {
				return s
			}
		case float64:
			if t == float64(int64(t)) {
				return fmt.Sprintf("%d", int64(t))
			}
			return fmt.Sprintf("%g", t)
		case int64:
			return fmt.Sprintf("%d", t)
		case int:
			return fmt.Sprintf("%d", t)
		}
	}
	return ""
}

func searchPickNum(o map[string]any, keys ...string) (int64, bool) {
	for _, k := range keys {
		val, ok := o[k]
		if !ok || val == nil {
			continue
		}
		switch t := val.(type) {
		case float64:
			return int64(t), true
		case int64:
			return t, true
		case int:
			return int64(t), true
		case string:
			if n := atoiSafe(t); n > 0 || strings.TrimSpace(t) == "0" {
				return int64(n), true
			}
		}
	}
	return 0, false
}

func searchPickPos(o map[string]any, keys ...string) any {
	for _, k := range keys {
		if n, ok := searchPickNum(o, k); ok && n > 0 {
			return n
		}
	}
	return nil
}

// normalizeSearchItemView 1:1 对齐桌面端 src-tauri/src/lib.rs::search_item_view。
func normalizeSearchItemView(o map[string]any) map[string]any {
	guid := searchPickStr(o, "guid", "id")
	title := searchPickStr(o, "title", "name", "tv_title")
	ty := searchPickStr(o, "type")
	poster := searchPickStr(o, "poster", "profile", "avatar", "image")
	if poster == "" {
		if pl, ok := o["poster_list"].([]any); ok && len(pl) > 0 {
			switch first := pl[0].(type) {
			case string:
				poster = strings.TrimSpace(first)
			case map[string]any:
				poster = searchPickStr(first, "path", "url")
			}
		}
	}
	date := searchPickStr(o, "release_date", "first_air_date", "air_date", "date")
	year := ""
	if len(date) >= 4 {
		head := date[:4]
		allDigit := true
		for i := 0; i < 4; i++ {
			if head[i] < '0' || head[i] > '9' {
				allDigit = false
				break
			}
		}
		if allDigit {
			year = head
		}
	}
	rating := searchPickStr(o, "vote_average", "rating")
	episodes := searchPickPos(o, "local_number_of_episodes", "number_of_episodes")
	seasons := searchPickPos(o, "local_number_of_seasons", "number_of_seasons")
	var works any
	if n, ok := searchPickNum(o, "number_of_item", "number_of_works"); ok {
		works = n
	}
	overview := searchPickStr(o, "overview", "description", "biography")
	return map[string]any{
		"guid":     guid,
		"title":    title,
		"type":     ty,
		"poster":   poster,
		"year":     year,
		"rating":   rating,
		"episodes": episodes,
		"seasons":  seasons,
		"works":    works,
		"overview": overview,
		"item":     o,
	}
}

// extractPayloadMap 兼容 { payload: {...} } 嵌套传参与直接平铺传参。
func extractPayloadMap(args webappArgs) map[string]any {
	out := map[string]any{}
	if len(args.raw("payload")) > 0 {
		var nested map[string]any
		if json.Unmarshal(args.raw("payload"), &nested) == nil && nested != nil {
			for k, v := range nested {
				out[k] = v
			}
		}
	}
	for k, raw := range args {
		if k == "payload" {
			continue
		}
		if _, exists := out[k]; exists {
			continue
		}
		var v any
		if json.Unmarshal(raw, &v) == nil {
			out[k] = v
		}
	}
	return out
}

// parseRefreshMode 对齐 lib.rs:1365：0=ReplaceAll（默认）、1=ComplementMissing。
func parseRefreshMode(vals ...any) int64 {
	for _, v := range vals {
		if v == nil {
			continue
		}
		switch t := v.(type) {
		case float64:
			if int64(t) == 1 {
				return 1
			}
			return 0
		case string:
			switch strings.TrimSpace(t) {
			case "complement", "missing", "ComplementMissing", "1":
				return 1
			default:
				return 0
			}
		}
	}
	return 0
}

func extractStringSlice(vals ...any) []string {
	for _, v := range vals {
		arr, ok := v.([]any)
		if !ok {
			continue
		}
		out := make([]string, 0, len(arr))
		for _, it := range arr {
			if s, ok := it.(string); ok {
				out = append(out, s)
			}
		}
		return out
	}
	return []string{}
}

func extractOptInt64(vals ...any) (int64, bool) {
	for _, v := range vals {
		if v == nil {
			continue
		}
		switch t := v.(type) {
		case float64:
			return int64(t), true
		case string:
			if n, err := strconv.ParseInt(strings.TrimSpace(t), 10, 64); err == nil {
				return n, true
			}
		}
	}
	return 0, false
}
