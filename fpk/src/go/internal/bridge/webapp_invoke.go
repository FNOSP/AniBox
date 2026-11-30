// webapp_invoke.go —— [fpk-webapp] 自建 SPA 的 fnOS 媒体库命令族转发。
//
// 桌面端的这组命令（get_items / get_item_detail / search_items / get_seasons /
// get_episodes / get_continue_watching / get_carousel_items / get_media_versions /
// 收藏 / 观看状态 / 元数据编辑 / 刮削）原本走 Tauri invoke → Rust fnapi 直连飞牛；
// 网页端没有 Rust 进程，由本文件在 Go 后端以「服务端 Authx 签名 + 浏览器 Cookie 转发」
// 提供同语义端点。命令清单与 Rust 侧逐条对齐（见各 case 注释的 lib.rs 行号）。
//
// 统一入口：POST /app/fntvplus/api/bridge/webapp/invoke   body {cmd, args}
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
	"strings"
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
	mux.HandleFunc("/app/fntvplus/api/bridge/webapp/invoke", b.webappInvoke)
	// [lc-2509] 账号密码登录桥：SPA 内建登录（不跳出命名空间），见 webapp_login.go
	mux.HandleFunc("/app/fntvplus/api/bridge/webapp/login", b.handleWebappLogin)
	// [lc-2518] 飞牛 OAuth 授权登录第一步：取 app_id + 拼授权页 URL（用户拍板走飞牛授权登录）
	mux.HandleFunc("/app/fntvplus/api/bridge/webapp/oauth/start", b.handleWebappOAuthStart)
	// [lc-2535] 社区 v2 命令族 + 图片管线（token 服务端持有），见 community_invoke.go
	b.MountCommunity(mux)
	// [lc-2540] 桌面命令族（trakt_/bgm_/iptv_ 等下划线命名 → 各 desktop_*.go）
	b.MountDesktop(mux)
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
	call := browserFnOSCall(r, body.Cookie)
	// [lc-2513/2519] 服务端 token（Authorization）与浏览器 Cookie **双带**：
	//   · 网关模式：浏览器自带 fnOS 网关会话 Cookie（fnOS 已鉴权）→ 影视直接认
	//     → probe 通过，**零二次登录**（飞牛合规要求的「鉴权接入统一网关」形态）；
	//   · 端口直连：无 fnOS Cookie → Authorization（服务端 v1/OAuth token）生效。
	// Cookie 不能被 token 覆盖（此前实现丢掉了 fnOS 会话 = 网关模式白白多一步登录）。
	if tok := b.serverFnToken(); tok != "" {
		call.Authorization = tok
		call.Cookie = mergeCookie(call.Cookie, "Trim-MC-token="+tok)
	}

	// fnOS GET / POST 调用的两个薄壳：端点白名单内的路径 + 服务端 Authx 签名。
	fnGet := func(path string) (map[string]any, error) {
		return b.callFnOSJSON(http.MethodGet, path, nil, call)
	}
	fnPost := func(path string, payload any) (map[string]any, error) {
		raw, _ := json.Marshal(payload)
		return b.callFnOSJSON(http.MethodPost, path, json.RawMessage(raw), call)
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
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnGet("/v/api/v1/item/"+guid) })
	case "get_seasons": // GET /v/api/v1/season/list/{剧guid}
		guid := strings.TrimSpace(args.str("guid"))
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnGet("/v/api/v1/season/list/"+guid) })
	case "get_episodes": // GET /v/api/v1/episode/list/{季guid}
		guid := strings.TrimSpace(args.str("guid"))
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnGet("/v/api/v1/episode/list/"+guid) })
	case "search_items": // GET /v/api/v1/search/list?q=（个别版本仅收 POST，降级重试照 Rust lib.rs:1675）
		q := strings.TrimSpace(args.str("query"))
		if q == "" {
			writeJSON(w, http.StatusOK, map[string]any{"list": []any{}, "total": 0, "query": ""})
			return
		}
		// GET+query 的签名口径照 Rust build_query：URL 带编码值，签名数据 = 原始 k=v 串
		v, err := b.callFnOSGetQuery("/v/api/v1/search/list", [][2]string{{"q", q}}, call)
		if err != nil {
			v, err = fnPost("/v/api/v1/search/list", map[string]any{"q": q})
		}
		if err != nil {
			writeErr(w, http.StatusBadGateway, err.Error())
			return
		}
		writeJSON(w, http.StatusOK, v)
	case "get_continue_watching": // GET /v/api/v1/play/list → 剧级改写（见 continue_watching.go）
		b.webappCallFn(w, func() (map[string]any, error) { return b.handleContinueWatching(fnGet) })

	/* ── 播放元信息 / 版本（lib.rs:1889）── */
	case "get_media_versions", "get_stream_list": // GET /v/api/v1/stream/list/{guid}（mediainfo 全量字段：video_streams/audio_streams/subtitle_streams/files/file_stream 原样透传）
		guid := strings.TrimSpace(args.str("guid"))
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnGet("/v/api/v1/stream/list/"+guid) })
	case "play_info": // POST /v/api/v1/play/info {item_guid}（+ 可选 media_guid 定版本）
		payload := map[string]any{"item_guid": args.str("guid")}
		if mg := strings.TrimSpace(args.str("mediaGuid")); mg != "" {
			payload["media_guid"] = mg
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnPost("/v/api/v1/play/info", payload) })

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
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnGet("/v/api/v1/favorite/"+guid) })
	case "favorite_toggle": // POST /v/api/v1/favorite {guid, favorite}（favorites.rs 实际端点形状透传）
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
		b.webappCallFn(w, func() (map[string]any, error) { return fnPost("/v/api/v1/favorite", payload) })
	case "set_item_watched": // POST /v/api/v1/item/watched {item_guid, watched}
		guid := strings.TrimSpace(args.str("guid"))
		if guid == "" {
			writeErr(w, http.StatusBadRequest, "缺少 guid")
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) {
			return fnPost("/v/api/v1/item/watched", map[string]any{
				"item_guid": guid,
				"watched":   args.integer("watched", 1),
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
	case "refresh_item": // POST /v/api/v1/refresh（异步任务；payload 由前端按 fnos-metadata-scrap-api 实测口径构造）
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
		b.webappCallFn(w, func() (map[string]any, error) { return fnPost("/v/api/v1/refresh", payload) })
	case "scrap_search":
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
		b.webappCallFn(w, func() (map[string]any, error) { return fnPost("/v/api/v1/scrap/search", payload) })
	case "scrap_rescrap", "scrap_unscrap":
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
		b.webappCallFn(w, func() (map[string]any, error) { return fnPost("/v/api/v1/scrap/rescrap", payload) })

	/* ── 会话探针（lib.rs probe_session：play/list 或 user/info 轻探）── */
	case "probe_session":
		// [lc-2534] 统一网关模式（socket 入口，fnOS 已校验 NAS 登录态）：fnOS 转发的
		// X-Trim-Username 即可信身份（gateway-registration 官方协议）——直接视为已登录，
		// fnapi 走浏览器 fnOS 会话 Cookie（影视认）→ 网关模式零二次登录。
		if gwUser := strings.TrimSpace(r.Header.Get("X-Trim-Username")); gwUser != "" &&
			r.Header.Get("X-Anibox-Entry") == "gateway" {
			writeJSON(w, http.StatusOK, map[string]any{"code": 0, "data": map[string]any{"username": gwUser}})
			return
		}
		b.webappCallFn(w, func() (map[string]any, error) { return fnGet("/v/api/v1/user/info") })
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
	req, err := http.NewRequest(http.MethodGet, full, nil)
	if err != nil {
		return nil, err
	}
	if authx := genAuthx(path, strings.Join(signParts, "&")); authx != "" {
		req.Header.Set("Authx", authx)
	}
	if call.Authorization != "" {
		// [lc-2513] 桌面 fnapi.rs 同款头（同 callFnOSJSON）
		req.Header.Set("Authorization", call.Authorization)
		req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
	}
	if call.Cookie != "" {
		req.Header.Set("Cookie", call.Cookie)
	}
	if call.Host != "" {
		req.Host = call.Host
	}
	resp, err := b.client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	var out map[string]any
	_ = json.NewDecoder(io.LimitReader(resp.Body, 8*1024*1024)).Decode(&out)
	return out, nil
}
