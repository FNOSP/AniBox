// platform/index.ts —— [fpk-webapp] Tauri invoke 的网页端实现（计划书 §4.1）。
//
// 与 Tauri 同签名：invoke<T>(cmd, args)。桌面组件拷贝后唯一改动是把
// `import { invoke } from "@/platform"` 换成 `import { invoke } from "@/platform"`。
//
// 路由规则：
//   1. webapp 命令族（媒体库/详情/搜索/收藏/观看状态/进度/元数据编辑）→
//      POST /app/anibox/api/bridge/webapp/invoke {cmd, args}（Go 侧服务端签名 + Cookie 转发，
//      见 fpk/src/go/internal/bridge/webapp_invoke.go）；
//   2. bridge 已有通道（trakt/tmdb/bangumi/douban/danmaku/bili/skip/person/...）→
//      各自的 HTTP 端点（映射表照 shim/electron.js）；
//   3. 设置类 → /app/anibox/api/settings（服务端持久化，localStorage 镜像兜底）；
//   4. 本地状态（我的评分 / 观看进度本地台账）→ localStorage；
//   5. 桌面壳专属（mpv/窗口/更新器/云盘/JavHub/社区 v2）→ 明确的 no-op 或报错，绝不静默假完成。
//
// 【对照清单】命令语义与 Rust 侧逐条对齐，见 webapp_invoke.go 各 case 注释的 lib.rs 行号。

import { emitLocal, onLocal } from "./events";

/* ───────────────────────── 基础 fetch 工具 ───────────────────────── */

async function apiGet(path: string): Promise<any> {
  const r = await fetch(path, { credentials: "include" });
  if (!r.ok) throw new Error(`HTTP ${r.status}`);
  return r.json();
}

async function apiPost(path: string, body: unknown): Promise<any> {
  const r = await fetch(path, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body ?? {}),
    credentials: "include",
  });
  if (!r.ok) {
    let detail = "";
    try {
      const j = await r.json();
      detail = j && (j.error || j.message) ? String(j.error || j.message) : "";
    } catch {
      /* 非 JSON 错误体 */
    }
    throw new Error(detail || `HTTP ${r.status}`);
  }
  return r.json();
}

/* ───────────────────────── webapp 命令族 ───────────────────────── */

// 走 Go webappInvoke 统一入口的命令。值是「入参变换器」：
//   undefined = args 原样转发；函数 = 换算成 Go 侧期望的形状。
// Tauri 命令的参数是 camelCase（Tauri 自动转 snake_case 给 Rust）；Go 侧 args.str("guid")
// 等读取的是 Rust 形参名的 snake_case 形态，这里统一做一次转换。
const WEBAPP_CMDS: Record<string, (args: any) => any> = {
  get_media_libs: () => undefined,
  get_items: (a) => ({ body: buildItemListBody("lib", a) }),
  get_items_global: (a) => ({ body: buildItemListBody("global", a) }),
  get_carousel_items: () => ({ body: buildItemListBody("carousel", {}) }),
  get_item_detail: (a) => ({ guid: a?.guid }),
  get_seasons: (a) => ({ guid: a?.guid }),
  get_episodes: (a) => ({ guid: a?.guid }),
  search_items: (a) => ({ query: a?.query, category: a?.category, page: a?.page }),
  get_continue_watching: () => undefined,
  get_media_versions: (a) => ({ guid: a?.guid }),
  get_stream_list: (a) => ({ guid: a?.guid }),
  play_info: (a) => ({ guid: a?.guid ?? a?.itemGuid, mediaGuid: a?.mediaGuid }),
  fnos_subtitle_search: (a) => ({ mediaGuid: a?.mediaGuid, lan: a?.lan ?? "zh-CN" }),
  fnos_subtitle_download: (a) => ({ mediaGuid: a?.mediaGuid, trimId: a?.trimId }),
  get_favorites: (a) => ({ body: a?.body }),
  favorite_get: (a) => ({ guid: a?.guid }),
  favorite_toggle: (a) => ({ payload: a?.payload ?? a }),
  set_item_watched: (a) => ({ guid: a?.guid ?? a?.itemGuid, watched: a?.watched ?? 1 }),
  report_watch_progress: (a) => ({ payload: a?.payload ?? a, meta: a?.meta }),
  get_edit_detail: (a) => ({ guid: a?.guid ?? a?.itemGuid }),
  save_edit_detail: (a) => ({ payload: a?.payload ?? a }),
  refresh_item: (a) => ({ payload: a?.payload ?? a }),
  scrap_search: (a) => ({ payload: a?.payload ?? a }),
  scrap_rescrap: (a) => ({ payload: a?.payload ?? a }),
  scrap_unscrap: (a) => ({ payload: a?.payload ?? a }),
  delete_play_record: (a) => ({ payload: a?.payload ?? a }),
  get_item_files: (a) => ({ payload: a?.payload ?? a }),
  delete_media_item: (a) => ({ payload: a?.payload ?? a }),
  probe_session: () => undefined,
  get_media_sum: () => undefined,
  get_favorites_list: (a) => ({ page: a?.page ?? 1 }),
  mdb_tags_get: () => undefined,
  // [lc-2535] TMDB 检索（桌面 tmdb.rs::tmdb_search / tmdb_mini_batch 网页版走 Go 镜像取数）。
  // tmdb_search 传 { arg: {...} } 照桌面 Tauri 形状原样转发；tmdb_mini_batch 传 { items }。
  tmdb_search: (a) => a,
  tmdb_mini_batch: (a) => a,
  // [lc-2542] 桌面 TMDB 命令族（Polaris 书架 / 五模式发现流）：Go webappInvoke 有同名 case。
  tmdb_polaris_shelf: (a) => a,
  tmdb_discover: (a) => a,
};

// item/list 请求体构造（照 Rust get_items lib.rs:736 / get_items_global :1513 /
// get_carousel_items :1850 的口径：白名单类型集 + 过滤维度透传 + 排序收敛 + 分页）。
const BROWSE_TYPES = ["Movie", "TV", "Directory", "Video", "LiveChannel"];
const SORT_COLS = ["create_time", "release_date", "sort_title", "vote_average"];
const FILTER_KEYS = [
  "type", "genres", "resolution", "color_range", "audio_type", "locate",
  "decade", "recognition_status", "watched",
];

function buildItemListBody(
  mode: "lib" | "global" | "carousel",
  a: any,
): any {
  if (mode === "carousel") {
    return {
      tags: { type: ["Movie", "TV"] },
      sort_type: "DESC",
      sort_column: "create_time",
      exclude_grouped_video: 1,
      page: 1,
      page_size: 24,
    };
  }
  if (mode === "global") {
    const tags: Record<string, unknown> = { type: a?.typeFilter ?? [] };
    mergeFilters(tags, a?.filters);
    return {
      tags,
      sort_type: a?.sortType ?? "DESC",
      sort_column: a?.sortColumn ?? "create_time",
      exclude_grouped_video: 1,
      page: a?.page ?? 1,
      page_size: a?.pageSize ?? 60,
    };
  }
  // lib：库根浏览只传 ancestor_guid；钻取只传 parent_guid（Rust 口径，实测 parent_guid
  // 传库 guid 服务端返回 0 条）
  const pageSize = Math.max(1, Math.min(200, Number(a?.pageSize) > 0 ? Number(a?.pageSize) : 60));
  if (a?.parentGuid != null) {
    const body: Record<string, unknown> = {
      parent_guid: a.parentGuid,
      exclude_grouped_video: 0,
      sort_type: "ASC",
      sort_column: "sort_title",
      page_size: pageSize,
      page: a?.page ?? 1,
    };
    if (!a?.noTypeFilter) {
      body.tags = { type: BROWSE_TYPES };
    }
    return body;
  }
  const tags: Record<string, unknown> = a?.noTypeFilter ? {} : { type: BROWSE_TYPES };
  mergeFilters(tags, a?.filters);
  const sortColumn = SORT_COLS.includes(a?.sortColumn) ? a.sortColumn : "create_time";
  const body: Record<string, unknown> = {
    ancestor_guid: a?.ancestorGuid ?? a?.parentGuid ?? null,
    exclude_grouped_video: a?.noTypeFilter ? 0 : 1,
    sort_type: a?.sortType === "ASC" ? "ASC" : "DESC",
    sort_column: sortColumn,
    page_size: pageSize,
    page: a?.page ?? 1,
  };
  if (Object.keys(tags).length > 0) {
    body.tags = tags;
  }
  return body;
}

function mergeFilters(tags: Record<string, unknown>, filters: any): void {
  if (!filters || typeof filters !== "object") return;
  for (const k of FILTER_KEYS) {
    if (filters[k] != null) tags[k] = filters[k];
  }
}

/* ───────────────────────── 设置（服务端 + localStorage 镜像） ───────────────────────── */

const LS_SETTINGS_KEY = "fntv:webapp-settings";

// settings:set-<后缀> → 服务端 config 键名（照 shim/electron.js SETTINGS_KEY_MAP）
const SETTINGS_KEY_MAP: Record<string, string> = {
  "bangumi-token": "bangumiToken",
  "bangumi-sync-enabled": "bangumiSyncEnabled",
  "bangumi-sync-threshold": "bangumiSyncThreshold",
  "tmdb-key": "tmdbApiKey",
  "tmdb-direct": "tmdbDirect",
  "custom-proxy": "customProxy",
  "wheel-hscroll": "wheelHScroll",
  "hide-play": "hideOriginalPlayButton",
  "carousel-logo": "carouselLogoEnabled",
  "detail-boxless": "detailBoxless",
  "nas-proxy": "nasProxyEnabled",
  "download-proxy": "downloadProxyEnabled",
  "system-page-url": "systemPageUrl",
  "smart-skip-enabled": "smartSkipEnabled",
  "dandanplay-credentials": "dandanplayCredentials",
  "dandanplay-enabled": "dandanplayEnabled",
  "exit-mode": "exitMode",
  "custom-version": "customVersion",
  "debug-enabled": "debugEnabled",
  "debug-components": "debugComponents",
  "danmu-api": "danmuApi",
  "hot-source": "hotSource",
};

function settingKey(suffix: string): string {
  return SETTINGS_KEY_MAP[suffix] || suffix.replace(/-([a-z])/g, (_, c) => c.toUpperCase());
}

function loadLocalSettings(): Record<string, unknown> {
  try {
    return JSON.parse(localStorage.getItem(LS_SETTINGS_KEY) || "{}");
  } catch {
    return {};
  }
}

function saveLocalSettings(s: Record<string, unknown>): void {
  try {
    localStorage.setItem(LS_SETTINGS_KEY, JSON.stringify(s));
  } catch {
    /* 隐私模式忽略 */
  }
}

async function getSettings(): Promise<any> {
  return apiGet("/app/anibox/api/settings").catch(() => loadLocalSettings());
}

/* ───────────────────────── bridge 已有通道映射（照 shim/electron.js） ───────────────────────── */

const BRIDGE_GET: Record<string, string> = {
  "trakt:get-status": "/app/anibox/api/bridge/trakt/status",
  "trakt:get-credentials": "/app/anibox/api/bridge/trakt/credentials",
  "bangumi:probe": "/app/anibox/api/bridge/bangumi/probe",
  "bangumi:sync-status": "/app/anibox/api/bridge/bangumi/sync-status",
  "bili:cookie-status": "/app/anibox/api/bridge/bili/status",
  "dandanplay:status": "/app/anibox/api/bridge/dandanplay/status",
  "settings:test-danmu-api-diag": "/app/anibox/api/bridge/danmu/diag",
};

const BRIDGE_POST: Record<string, string> = {
  "trakt:save-credentials": "/app/anibox/api/bridge/trakt/credentials",
  "trakt:device-start": "/app/anibox/api/bridge/trakt/device/start",
  "trakt:device-cancel": "/app/anibox/api/bridge/trakt/device/cancel",
  "trakt:disconnect": "/app/anibox/api/bridge/trakt/disconnect",
  "trakt:clear-credentials": "/app/anibox/api/bridge/trakt/credentials/clear",
  "trakt:scrobble": "/app/anibox/api/bridge/trakt/scrobble",
  "trakt:sync-watched": "/app/anibox/api/bridge/trakt/sync-watched",
  "tmdb:logo": "/app/anibox/api/bridge/tmdb/logo",
  "tmdb:show": "/app/anibox/api/bridge/tmdb/show",
  "tmdb:season-episodes": "/app/anibox/api/bridge/tmdb/season-episodes",
  "tmdb:discover": "/app/anibox/api/bridge/tmdb/discover",
  "tmdb:update-ip": "/app/anibox/api/bridge/tmdb/update-ip",
  "fanart:logos": "/app/anibox/api/bridge/fanart/logos",
  "tvmaze:show": "/app/anibox/api/bridge/tvmaze/show",
  "omdb:rating": "/app/anibox/api/bridge/omdb/rating",
  "jav:lookup": "/app/anibox/api/bridge/jav/lookup",
  "douban:discover": "/app/anibox/api/bridge/douban/discover",
  "douban:enrich": "/app/anibox/api/bridge/douban/enrich",
  "douban:status": "/app/anibox/api/bridge/douban/status",
  "bangumi:sync-progress": "/app/anibox/api/bridge/bangumi/sync-progress",
  "douban:sync-progress": "/app/anibox/api/bridge/douban/sync-progress",
  "douban:sync-watched": "/app/anibox/api/bridge/douban/sync-watched",
  "danmaku:prepare": "/app/anibox/api/bridge/danmaku/prepare",
  "danmaku:candidates": "/app/anibox/api/bridge/danmaku/candidates",
  "danmaku:pick": "/app/anibox/api/bridge/danmaku/pick",
  "danmaku:clear": "/app/anibox/api/bridge/danmaku/clear",
  "bili:qr-poll": "/app/anibox/api/bridge/bili/qr-poll",
  "bili:manual-cookie": "/app/anibox/api/bridge/bili/manual",
  "bili:clear": "/app/anibox/api/bridge/bili/clear",
  "skip:external": "/app/anibox/api/bridge/skip/external",
  "person:tmdb-brief": "/app/anibox/api/bridge/person/brief",
  "person:tmdb-credits": "/app/anibox/api/bridge/person/credits",
  "dandanplay:test": "/app/anibox/api/bridge/dandanplay/test",
  "settings:test-custom-proxy": "/app/anibox/api/bridge/proxy/test",
  "settings:diag-danmu-api": "/app/anibox/api/bridge/danmu/diag",
  "settings:test-danmu-api": "/app/anibox/api/bridge/danmu/test",
};

/* ───────────────────────── invoke 主入口 ───────────────────────── */

export async function invoke<T = unknown>(cmd: string, args?: any, ...rest: any[]): Promise<T> {
  /* 0) 桌面设置主通道（lib.rs get_settings/set_settings 白名单子集 + config 全量） */
  if (cmd === "get_settings") return (await getSettings()) as T;
  if (cmd === "set_settings") {
    // { arg: patch } —— 服务端 settings API 是全量键值合并（POST 任意键值对）
    const patch = args?.arg ?? args ?? {};
    const r = await apiPost("/app/anibox/api/settings", patch);
    const s = loadLocalSettings();
    saveLocalSettings(Object.assign(s, patch));
    return r as T;
  }
  if (cmd === "save_config") {
    const patch = args?.arg ?? args?.cfg ?? args ?? {};
    const r = await apiPost("/app/anibox/api/settings", patch);
    return r as T;
  }

  /* 0.45) 飞牛快捷授权登录（免输账号密码，兼容独立端口与反代） */
  if (cmd === "webapp_oauth_start") {
    const origin = typeof location !== "undefined" ? location.origin : "";
    const qs = origin ? `?origin=${encodeURIComponent(origin)}` : "";
    return (await apiGet(`/app/anibox/api/bridge/webapp/oauth/start${qs}`)) as T;
  }

  /* 0.48) 退出飞牛影视登录（清除服务端持久化 token 与同源 Cookie） */
  if (cmd === "webapp_logout") {
    return (await apiPost("/app/anibox/api/bridge/webapp/logout", {})) as T;
  }

  /* 0.5) 飞牛账号密码直连登录桥 */
  if (cmd === "webapp_login") {
    const a = args ?? {};
    return (await apiPost("/app/anibox/api/bridge/webapp/login", {
      username: a.username ?? "",
      password: a.password ?? "",
    })) as T;
  }

  /* 1) webapp 媒体库命令族 */
  if (Object.prototype.hasOwnProperty.call(WEBAPP_CMDS, cmd)) {
    const xform = WEBAPP_CMDS[cmd];
    const payload: any = { cmd };
    const mapped = xform ? xform(args ?? {}) : args;
    if (mapped !== undefined) payload.args = mapped;
    const r = await apiPost("/app/anibox/api/bridge/webapp/invoke", payload);
    if (r && r.ok === false && r.error) throw new Error(String(r.error));
    /* [lc-2568] fnOS 原生响应是 {code,data,...} 包裹（get_seasons / get_episodes /
       get_item_detail / get_items 等直接透传上游），而组件按桌面 Rust 命令的形状消费
       （已解包的数组/对象）—— 等价于桌面 Rust 各命令末尾的 `resp["data"].take()`。
       不解包会让 `Array.isArray(ss)` 恒为 false：详情页「已入库 0 集」+ 骨架屏永不消失。
       只解「纯 fnOS 包裹」（有 code、没有 ok）——bridge 自建的归一结构原样透传。 */
    if (r && typeof r === "object" && "code" in (r as any) && !("ok" in (r as any))) {
      const code = Number((r as any).code);
      if (Number.isFinite(code) && code !== 0) {
        throw new Error(String((r as any).msg ?? (r as any).message ?? `code=${code}`));
      }
      return (((r as any).data ?? null) as T);
    }
    return r as T;
  }

  /* 2) 设置类 */
  if (cmd === "settings:get") return (await getSettings()) as T;
  if (cmd === "get-config" || cmd === "get-play-button-config") {
    return (await getSettings().catch(() => ({}))) as T;
  }
  if (typeof cmd === "string" && cmd.startsWith("settings:set-")) {
    const suffix = cmd.replace("settings:set-", "");
    // 调用形态兼容：桌面 Tauri 是 invoke(cmd, value) 单值；fpk shim 插件是 invoke(channel, ...args) 变长
    const argv = rest.length > 0 ? [args, ...rest] : Array.isArray(args) ? args : [args];
    if (cmd === "settings:set-custom-proxy") {
      return apiPost("/app/anibox/api/settings", {
        customProxyEnabled: !!argv[0],
        customProxy: typeof argv[1] === "string" ? argv[1].trim() : "",
      }) as Promise<T>;
    }
    if (cmd === "settings:set-tmdb-direct") {
      const a = argv[0] ?? {};
      return apiPost("/app/anibox/api/settings", {
        tmdbDirectConnect: !!a.enabled,
        tmdbDirectIp: a.ip || null,
      }) as Promise<T>;
    }
    if (cmd === "settings:set-dandanplay-credentials") {
      const a = argv[0] ?? {};
      return apiPost("/app/anibox/api/settings", {
        dandanplayAppId: String(a.appId ?? "").trim(),
        dandanplayAppSecret: String(a.appSecret ?? "").trim(),
      }) as Promise<T>;
    }
    if (cmd === "settings:set-bili-danmaku-style") {
      const a = argv[0] ?? {};
      return apiPost("/app/anibox/api/settings", {
        biliDanmakuBlockTypes: Array.isArray(a.blockTypes) ? a.blockTypes : [],
        biliDanmakuBlacklist: typeof a.blacklist === "string" ? a.blacklist : "",
      }) as Promise<T>;
    }
    if (cmd === "settings:set-danmu-api") {
      const a = argv[0] ?? {};
      const base = String(a.base ?? "").trim().replace(/\/+$/, "");
      return apiPost("/app/anibox/api/settings", {
        danmuApiEnabled: !!a.enabled,
        danmuApiBase: base,
      }).then((v: any) => {
        if (a.enabled && base && !/^https?:\/\/.+/i.test(base)) {
          return { ok: false, error: "地址格式应为 http://IP:端口（如 http://192.168.1.10:9321）" };
        }
        return v;
      }) as Promise<T>;
    }
    const key = settingKey(suffix);
    const value = argv[0];
    const p = apiPost("/app/anibox/api/settings", { [key]: value });
    p.then(() => {
      const s = loadLocalSettings();
      s[key] = value;
      saveLocalSettings(s);
    }).catch(() => {});
    return p as Promise<T>;
  }
  if (typeof cmd === "string" && cmd.startsWith("settings:get-")) {
    if (cmd === "settings:get-custom-proxy") {
      return apiGet("/app/anibox/api/settings").then((s: any) => {
        const raw = s ? s.customProxy : undefined;
        const u = typeof raw === "string" ? raw.trim() : "";
        return {
          enabled: !!(s && s.customProxyEnabled) && !!u,
          proxyUrl: u,
          dirty: raw != null && typeof raw !== "string",
        };
      }) as Promise<T>;
    }
    if (cmd === "settings:get-bili-danmaku-blocktypes-file") {
      return apiGet("/app/anibox/api/settings").then((s: any) => ({
        blockTypes: Array.isArray(s && s.biliDanmakuBlockTypes) ? s.biliDanmakuBlockTypes : [],
      })) as Promise<T>;
    }
    const key = settingKey(cmd.replace("settings:get-", ""));
    return apiGet("/app/anibox/api/settings")
      .then((s: any) => (s && s[key] !== undefined ? s[key] : loadLocalSettings()[key]))
      .catch(() => loadLocalSettings()[key]) as Promise<T>;
  }

  /* 3) 我的评分（Go 服务端按用户隔离持久化 + localStorage 镜像兜底） */
  if (cmd === "get_my_rating") {
    const { fetchMyRating } = await import("./watchHistory");
    return (await fetchMyRating(String(args?.key ?? ""))) as T;
  }
  if (cmd === "set_my_rating") {
    const { saveMyRatingRemote } = await import("./watchHistory");
    const key = String(args?.key ?? "");
    const score = Math.max(0, Math.min(5, Number(args?.score) || 0));
    const review = String(args?.review ?? "");
    const res = await saveMyRatingRemote(key, score, review);
    emitLocal("my-rating-updated", { key });
    return res as T;
  }

  /* 4) bridge 已有通道 */
  if (BRIDGE_GET[cmd]) return (await apiGet(BRIDGE_GET[cmd])) as T;
  if (BRIDGE_POST[cmd]) {
    const body = buildBridgePostBody(cmd, args);
    return (await apiPost(BRIDGE_POST[cmd], body)) as T;
  }

  /* 5) 其它带特殊形状的通道 */
  if (cmd === "tmdb:image" || cmd === "tmdb:img") {
    const a0 = Array.isArray(args) ? args[0] : args;
    return fetch("/app/anibox/api/bridge/tmdb/img?url=" + encodeURIComponent(String(a0 ?? "")))
      .then((r) => r.json())
      .catch(() => ({ ok: false })) as Promise<T>;
  }
  if (cmd === "jav:image") {
    const a0 = Array.isArray(args) ? args[0] : args;
    return fetch("/app/anibox/api/bridge/jav/image?url=" + encodeURIComponent(String(a0?.url ?? "")))
      .then((r) => r.json())
      .catch(() => ({ ok: false })) as Promise<T>;
  }
  if (cmd === "douban:image") {
    const a0 = Array.isArray(args) ? args[0] : args;
    return fetch("/app/anibox/api/bridge/douban/image?url=" + encodeURIComponent(String(a0 ?? "")))
      .then((r) => r.json())
      .catch(() => ({ ok: false })) as Promise<T>;
  }
  if (cmd === "bangumi:calendar") {
    return fetch("/app/anibox/api/bridge/bangumi/calendar")
      .then((r) => r.json())
      .catch(() => ({ ok: false, error: "网络错误：无法连接后端" })) as Promise<T>;
  }
  if (cmd === "bili:qr-generate") return apiPost("/app/anibox/api/bridge/bili/qr-generate", {}) as Promise<T>;
  if (cmd === "bili:qr-lib") {
    return fetch("/app/anibox/api/bridge/bili/qr-lib").then((r) => r.text()) as Promise<T>;
  }
  if (cmd === "trakt:device-token-poll") {
    return apiPost("/app/anibox/api/bridge/trakt/device/token", { device_code: args?.deviceCode ?? args?.[0] }) as Promise<T>;
  }
  if (cmd === "trakt:token-save") {
    return apiPost("/app/anibox/api/bridge/trakt/token", {
      access_token: args?.accessToken, refresh_token: args?.refreshToken, expires_in: args?.expiresIn,
    }) as Promise<T>;
  }
  if (cmd === "trakt:set-scrobble-enabled") {
    return apiPost("/app/anibox/api/settings", { traktScrobbleEnabled: Array.isArray(args) ? args[0] : args }) as Promise<T>;
  }
  if (cmd === "trakt:get-scrobble-enabled") {
    return apiGet("/app/anibox/api/settings").then((s: any) => !!s.traktScrobbleEnabled) as Promise<T>;
  }
  if (cmd === "danmaku:prepare-web") {
    // 网页端弹幕数据链：先直连 play/info 解析元数据，再 bridge danmaku/prepare（对齐 shim）
    const a0 = Array.isArray(args) ? args[0] : args;
    // DanmakuService.load 调 invoke("danmaku:prepare-web", [guid]) 传字符串数组 → a0 是字符串本体
    const guid = String(typeof a0 === "string" ? a0 : (a0?.guid ?? ""));
    if (!guid) return { ok: false, error: "缺少 guid" } as T;
    /* [lc-2579] play_info 走上面的 WEBAPP_CMDS 分支时已经**解包过 {code,data}**
       （platform/index.ts 的「纯 fnOS 包裹」判断），返回的就是 data 本体：
       `{ audio_guid, item: {...}, ... }`。
       原代码写的是 `info.data.item`，解包后 info.data 恒为 undefined
       ⇒ 弹幕链路每次都卡在「获取播放信息失败」（实测 dmDebug 就是这个错误，
       弹幕一条都拉不到）。这里兼容两种形状，避免再次错位。 */
    const info: any = await invoke<any>("play_info", { guid }).catch(() => null);
    const item = info?.item ?? info?.data?.item;
    if (!item) return { ok: false, error: "获取播放信息失败" } as T;
    const infoData = info?.data ?? info;
    const type = String((infoData.type || item.type || "")).toLowerCase();
    const isMovie = type === "movie";
    const title = String(item.tv_title || item.title || "").trim();
    if (!title) return { ok: false, error: "无法解析标题（tv_title 为空）" } as T;
    const r = await apiPost("/app/anibox/api/bridge/danmaku/prepare", {
      title,
      ep: isMovie ? 0 : Number(item.episode_number) || 0,
      season: isMovie ? 0 : Number(item.season_number) || 0,
      isMovie,
      biliSearch: true,
    });
    return Object.assign({ maxScreen: 0 }, r) as T;
  }
  if (cmd === "skip:fetch-and-fill" || cmd === "skip-manual:effective" ||
      cmd === "skip-manual:set" || cmd === "skip-manual:clear" || cmd === "skip-manual:get-config") {
    const { skipChannels } = await import("./skip");
    return skipChannels(cmd, Array.isArray(args) ? args : [args, ...rest]) as Promise<T>;
  }
  if (cmd === "media:season-guid") {
    // 直连 item/list 查「季」guid（照 shim/electron.js 同名通道）
    const parentGuid = String(Array.isArray(args) ? args[0] : args ?? "");
    if (!parentGuid) return { ok: false, error: "empty parentGuid" } as T;
    try {
      const r = await invoke<any>("get_items", {
        parentGuid,
        page: 1,
        pageSize: 200,
      });
      // [lc-2568] 解包后形状是 {list,total}；保留旧形状兜底
      const list = (r && Array.isArray(r.list)) ? r.list : ((r && r.data && Array.isArray(r.data.list)) ? r.data.list : []);
      const season = list.find((c: any) => String(c?.type ?? "").toLowerCase() === "season" && !!c.guid)
        || list.find((c: any) => {
          const t = String(c?.type ?? "").toLowerCase();
          return !!t && t !== "episode" && t !== "movie" && !!c.guid;
        });
      return { ok: true, guid: season?.guid ?? "" } as T;
    } catch (e: any) {
      return { ok: false, error: String(e?.message ?? e) } as T;
    }
  }

  /* 5.6) [lc-2535] 社区 v2 命令族：Go 服务端持 token 直连 inbox Worker
     （桌面是 Rust 侧持 token；网页端由 fpk bridge/community_invoke.go 扮演同一角色）。
     注意 community_prepare_image / community_upload_image / community_v2_set_avatar
     在下方有浏览器端实现（压缩在 canvas，暂存在内存），不走 Go invoke 通道。 */
  if (cmd === "community_prepare_image") {
    const { communityPrepareUpload, communityStageUpload } = await import("./communityImage");
    const file: File | undefined = args?.file ?? args?.path;
    if (!(file instanceof File)) {
      throw new Error("网页端请直接传 File 对象（localStorage 无文件系统路径）");
    }
    const p = await communityPrepareUpload(file);
    const preparedId = communityStageUpload(p);
    return {
      preparedId,
      originalBytes: file.size,
      finalBytes: p.full.length,
      w: p.w,
      h: p.h,
      fmt: p.fmt,
      preview: p.preview,
    } as T;
  }
  if (cmd === "community_upload_image") {
    const { communityTakeUpload, communitySendUpload } = await import("./communityImage");
    const p = communityTakeUpload(String(args?.preparedId ?? ""));
    if (!p) throw new Error("暂存已失效，请重新选图");
    return (await communitySendUpload(args?.scope === "feedback" ? "feedback" : "post", p)) as T;
  }
  if (cmd === "community_v2_set_avatar") {
    const { communityTakeUpload, communitySendUpload } = await import("./communityImage");
    const p = communityTakeUpload(String(args?.preparedId ?? ""));
    if (!p) throw new Error("暂存已失效，请重新选图");
    return (await communitySendUpload("avatar", p)) as T;
  }
  if (cmd === "community_discard_prepared") {
    const { communityDiscardUpload } = await import("./communityImage");
    communityDiscardUpload(String(args?.preparedId ?? ""));
    return undefined as T;
  }
  if (cmd === "community_feedback_image_data") {
    const r = await fetch(
      "/app/anibox/api/bridge/webapp/community/image-data?id=" + encodeURIComponent(String(args?.id ?? args ?? "")),
      { credentials: "include" },
    );
    const j = await r.json().catch(() => null);
    if (j && j.ok === false && j.error) throw new Error(String(j.error));
    return j as T;
  }

  /* 5.62) [lc-2540/2548] 桌面命令族（trakt_/bgm_/iptv_/tmdb_credits/metadata_/subtitle_/
     feedback_list 等 Rust 下划线命名）：拷自桌面的组件调用点零改动，统一转发
     Go bridge/webapp/desktop/invoke。iptv_play 例外：Go 探速择优后改派本地事件
     （网页播放器 startLive 直播 HLS）。 */
  const DESKTOP_CMDS = [
    "iptv_channels_get", "iptv_sources_test",
    // 应用内反馈（官网后台 v1 stats.690075.xyz + 社区 v2 inbox.690075.xyz + 日志/诊断/匿名统计）
    "feedback_submit", "feedback_list", "feedback_thread", "feedback_reply",
    "feedback_submit_v2", "feedback_mine_v2", "feedback_thread_v2", "feedback_reply_v2",
    "feedback_log_info", "feedback_read_log", "feedback_diagnostics",
    "usage_stats_get", "usage_stats_set",
    "tmdb_credits", "tmdb_person", "match_library_works", "tmdb_season_stills", "tmdb_rating_details",
    "metadata_search", "metadata_get_override", "metadata_set_override", "metadata_clear_override",
    "subtitle_search", "subtitle_download",
    // [lc-2568] 影院版式详情页的弹幕三源摘要卡片（Go bridge/danmaku_summary.go）
    "danmaku_detail_summary",
    // [lc-2568] Bangumi 手动纠正匹配（详情页「纠正匹配」弹窗）
    "bgm_search", "bgm_match_override", "bgm_match_clear",
    // [lc-2681] 详情页与首页轮播艺术图偏好服务端持久化（Go bridge/desktop_artwork.go）
    "read_detail_artwork", "read_detail_artwork_batch", "set_detail_artwork",
    // 在线源引擎（TVBox 单链接导入）
    "tvbox_import",
  ];
  const DESKTOP_ARG_WRAP = ["tmdb_credits", "tmdb_person", "match_library_works", "bgm_person", "bgm_person_works"]; // 桌面 Tauri { arg: {...} } 包裹族
  if (
    typeof cmd === "string" &&
    (cmd.startsWith("trakt_") ||
      cmd.startsWith("bgm_") ||
      cmd.startsWith("webrs_") ||
      cmd.startsWith("sorani_") ||
      DESKTOP_CMDS.includes(cmd))
  ) {
    if (cmd === "webrs_play") {
      // 桌面端此处拉起 mpv；网页端改派本地事件交由 Web 内置播放器播放
      const epUrl = String(args?.episodeUrl ?? args?.url ?? "");
      const streamUrl = String(args?.proxyUrl ?? args?.url ?? "");
      const title = String(args?.title ?? "在线播放");
      const epName = String(args?.episode ?? "正片");
      const ruleName = String(args?.ruleName ?? "在线源");
      const kind = streamUrl.toLowerCase().includes("m3u8") ? "hls" : "direct";
      emitLocal("webapp-play-webrs", {
        seriesId: `webrs:${ruleName}:${title}`,
        seriesTitle: title,
        episodes: [
          {
            guid: `webrs:${epUrl || streamUrl}`,
            vid: epUrl || streamUrl,
            title: epName,
            episodeNumber: 1,
            streamUrl,
            streamKind: kind,
            webrsRuleName: ruleName,
            webrsEpisodeUrl: epUrl,
          },
        ],
        initialIndex: 0,
        sourceKind: "webrs",
        ruleName,
        poster: typeof args?.poster === "string" ? args.poster : undefined,
        returnView: "detail",
      });
      return undefined as T;
    }
    let payload = (args ?? {}) as Record<string, unknown>;
    if (DESKTOP_ARG_WRAP.includes(cmd) && payload.arg && typeof payload.arg === "object") {
      payload = payload.arg as Record<string, unknown>;
    }
    const r = await apiPost("/app/anibox/api/bridge/webapp/desktop/invoke", { cmd, args: payload });
    if (r && r.ok === false && r.error) throw new Error(String(r.error));
    return r as T;
  }
  if (cmd === "iptv_play") {
    const r = await apiPost("/app/anibox/api/bridge/webapp/desktop/invoke", {
      cmd: "iptv_play_probe",
      args: args ?? {},
    });
    if (r && r.ok === false && r.error) throw new Error(String(r.error));
    const picked = String((r as any)?.picked ?? args?.url ?? "");
    if (!picked) throw new Error("频道地址为空");
    // 桌面版此处拉起 mpv；网页端改派本地事件（PlaybackManager.startLive 直播 HLS）
    emitLocal("webapp-play-live", { title: String(args?.title ?? "直播"), url: picked });
    return undefined as T;
  }
  const COMMUNITY_V1_CMDS = [
    "community_status",
    "community_list",
    "community_post",
    "community_delete",
    "community_mine",
  ];
  if (
    typeof cmd === "string" &&
    (cmd.startsWith("community_v2_") || cmd.startsWith("community_admin_") || COMMUNITY_V1_CMDS.includes(cmd))
  ) {
    const r = await apiPost("/app/anibox/api/bridge/webapp/community/invoke", { cmd, args: args ?? {} });
    if (r && r.ok === false && r.error) throw new Error(String(r.error));
    return r as T;
  }

  /* 5.65) 观影历史与年度报告（直连 Go 服务端拉取飞牛 play/list + 季/剧海报富化 + 多用户台账） */
  if (cmd === "get_watch_history") {
    const { fetchWatchHistory } = await import("./watchHistory");
    return (await fetchWatchHistory()) as T;
  }
  if (cmd === "get_watch_report") {
    const { fetchWatchReport } = await import("./watchHistory");
    return (await fetchWatchReport()) as T;
  }

  /* 5.68) 播放结束回填台账（双写服务端多用户台账 + 本地镜像） */
  if (cmd === "record_watch_session") {
    const { recordWatchSessionRemote } = await import("./watchHistory");
    await recordWatchSessionRemote({
      guid: String(args?.guid ?? ""),
      watchedMs: Number(args?.watchedMs ?? 0),
      durationMs: Number(args?.durationMs ?? 0),
      progress: typeof args?.progress === "number" ? args.progress : undefined,
      finished: typeof args?.finished === "boolean" ? args.finished : undefined,
      meta: args?.meta && typeof args.meta === "object" ? args.meta : undefined,
    });
    return undefined as T;
  }
  if (cmd === "watched_get_all") {
    // 飞牛可用的卡片走 set_item_watched 回读；本地标记第一版空集（不会误标）
    return { items: [] as string[] } as T;
  }
  if (cmd === "subtitle_download") {
    let payload = (args ?? {}) as Record<string, unknown>;
    const r = await apiPost("/app/anibox/api/bridge/webapp/desktop/invoke", { cmd, args: payload });
    if (r && r.ok === false && r.error) throw new Error(String(r.error));
    const resp = r as { mounted?: boolean; title?: string; data?: string };
    // 网页端无本地缓存目录：base64 留 localStorage 备忘，同时原样返回 data 给调用方供播放器即时挂载
    if (resp?.data) {
      try {
        localStorage.setItem(`fntv:subtitle:${resp.title ?? "sub"}`, resp.data);
      } catch {
        /* 容量超限：仍返回原始响应 */
      }
      return { mounted: false, title: resp.title, data: resp.data } as T;
    }
    return r as T;
  }
  if (cmd === "tmdb_show_details") {
    const arg = args?.arg && typeof args.arg === "object" ? args.arg : (args ?? {});
    const r = (await apiPost("/app/anibox/api/bridge/tmdb/show", {
      tmdbId: arg.tmdbId,
      /* [lc-2575] 补 trimId / imdbId 两个锚点。DetailView 的 tmdbAnchor 已经
         算好这两项并作为 invoke 参数传下来，这里却只透传了 tmdbId —— 而飞牛
         条目通常只有 trim_id（tm63578 / tt43691408 / bg456080）与 imdb_id，
         没有 tmdb_id 字段 ⇒ 锚点全丢、只剩标题搜索。
         后果：TMDB 里没有中文名的日番（如「转生哥布林有问题吗？」）搜索无果
         ⇒ resolvedCommunityTmdbId=0 ⇒ hasTmdb=false ⇒ **「讨论」页签消失**
         （用户反馈「少了讨论」）。
         Go 侧 anchorToTmdbID（tmdbshow.go）用 imdbId 走 /3/find 反查，
         所以这里只是漏传，补上即可。 */
      trimId: arg.trimId,
      imdbId: arg.imdbId,
      title: arg.title,
      year: arg.year,
      mediaType: arg.mediaType,
      seasonNumber: arg.seasonNumber,
      force: !!arg.force,
    })) as any;
    /* [lc-2575] 解包 {ok,data} —— 与桌面 Rust `tmdb_show_details` 同形状。
       桌面侧该命令直接返回 normalize_show 的结果（`tmdbId` / `title` / `cast`
       都在顶层），DetailView 因此写的是 `d.tmdbId`。
       网页端 Go handler 返回的是 `{ok:true, data:{...}}`，不解包就变成
       `d.data.tmdbId` ⇒ `resolvedCommunityTmdbId` 恒 0 ⇒ hasTmdb=false
       ⇒「讨论」页签不出现，且详情页 TMDB 侧（剧照/推荐/演员）全部空。
       失败时（`ok:false`）把 error 提到顶层，让调用方沿用 `!r.error` 判据。 */
    if (r && typeof r === "object" && "ok" in r) {
      if (r.ok === false) return { error: String(r.error ?? "TMDB 请求失败") } as T;
      return ((r.data ?? null) as T);
    }
    return r as T;
  }

  /* 5.5) 播放命令：桌面 play_item = 解析 guid → 起 mpv 窗口（Rust 链）；
     网页端改派本地事件，App 壳监听后导航到 PlayerPage（组件调用点零改动） */
  if (cmd === "play_item" || cmd === "external-play") {
    emitLocal("webapp-play", {
      guid: String(args?.guid ?? ""),
      mediaGuid: String(args?.mediaGuid ?? ""),
    });
    return undefined as T;
  }

  /* 6) 杂项 / 会话 */
  if (cmd === "get-version") return { version: "webapp" } as T;
  if (cmd === "version-info") {
    apiGet("/app/anibox/api/status").then((st: any) => {
      const v = st?.version ?? "";
      const disp = /^\d+\.\d+(\.\d+)*$/.test(v) ? v + "-web" : v;
      emitLocal("version-info", { version: disp });
    }).catch(() => {});
    return undefined as T;
  }
  if (cmd === "settings:list-changelogs") return [] as T;
  if (cmd === "settings:read-changelog") return { content: "" } as T;
  if (cmd === "settings:check-update") return { ok: false, message: "网页端更新走飞牛应用中心" } as T;
  if (cmd === "library-index:read") {
    try {
      const v = localStorage.getItem("fntv:webapp-library-index");
      return (v ? { ok: true, items: JSON.parse(v) } : { ok: false }) as T;
    } catch {
      return { ok: false } as T;
    }
  }
  if (cmd === "library-index:write") {
    try {
      localStorage.setItem("fntv:webapp-library-index", JSON.stringify((Array.isArray(args) ? args[0] : args) ?? []));
      return { ok: true } as T;
    } catch {
      return { ok: false } as T;
    }
  }
  if (cmd === "log-message" || cmd === "dev_log") return undefined as T;
  if (cmd === "settings:open-external" || cmd === "app:open-external") {
    try {
      window.open(String(Array.isArray(args) ? args[0] : args ?? ""), "_blank", "noopener");
    } catch {
      /* ignore */
    }
    return undefined as T;
  }
  if (cmd === "app:qr-image") {
    return fetch("/app/anibox/qrcode.png")
      .then((r) => (r.ok ? r.blob() : Promise.reject(new Error("http " + r.status))))
      .then((blob) => new Promise<any>((resolve) => {
        const fr = new FileReader();
        fr.onload = () => resolve({ ok: true, dataUri: fr.result });
        fr.onerror = () => resolve({ ok: false });
        fr.readAsDataURL(blob);
      }))
      .catch(() => ({ ok: false })) as Promise<T>;
  }

  /* 7) 桌面壳专属：网页端明确不支持（计划书 §5.4 裁剪项），绝不静默假完成 */
  const NOT_SUPPORTED = [
    "set_acrylic_tint", "play-movie", "external-play", "pause", "media:control",
    "mpv_input", "detect_mpv_local", "validate_mpv_local_path", "detect_potplayer",
    "validate_potplayer_path", "shader_settings_get", "shader_settings_set",
    "shader_switch_toggle", "open_path", "set_autostart", "resolve_close",
    "settings:pick-login-bg", "settings:pick-mpv-path", "settings:pick-pot-path",
    "settings:verify-unlock-code", "settings:check-patch", "settings:apply-patch",
    "settings:apply-test-patch", "settings:rollback-patch", "settings:list-test-patches",
    "gamepad_status", "gamepad_detect", "update_check", "update_download",
    "update_install", "patch_check", "patch_apply", "patch_rollback",
  ];
  if (NOT_SUPPORTED.includes(cmd)) {
    return undefined as T;
  }

  // 未识别命令：明确报错（不静默 no-op，避免「点了没反应」式假完成）
  throw new Error(`[webapp] 未实现的命令: ${cmd}`);
}

function buildBridgePostBody(cmd: string, args: any): any {
  // 形态归一：Tauri 单值 / shim 变长数组 → 取首参
  const a0 = Array.isArray(args) ? args[0] : args;
  switch (cmd) {
    case "trakt:save-credentials":
      return { client_id: args?.[0], client_secret: args?.[1] };
    case "trakt:scrobble": {
      const sc = a0 && typeof a0 === "object" ? a0 : { action: args?.[0], guid: args?.[1], progress: args?.[2] };
      return { action: sc.action, guid: sc.guid, progress: sc.progress, cookie: document.cookie };
    }
    case "trakt:sync-watched":
      return { cookie: document.cookie };
    case "tmdb:update-ip":
      return { force: true };
    case "tmdb:discover":
    case "douban:discover":
      return { force: !!a0 };
    case "person:tmdb-brief":
    case "person:tmdb-credits": {
      const a = a0;
      const body = a && typeof a === "object"
        ? Object.assign({}, a, { cookie: document.cookie })
        : { guid: a, cookie: document.cookie };
      return body;
    }
    case "bangumi:sync-progress":
      return { guid: args?.[0], percentage: args?.[1], item: args?.[2] ?? null };
    case "douban:sync-progress":
      return { guid: args?.[0], percentage: args?.[1], item: args?.[2] ?? null, duration: args?.[3] ?? 0 };
    case "douban:sync-watched":
      return { guid: args?.[0], item: args?.[1] ?? null };
    case "douban:enrich":
      return { item: a0, cookie: document.cookie };
    case "dandanplay:test":
      return { keyword: (a0 && typeof a0 === "object" ? a0.keyword : a0) ?? "" };
    case "settings:diag-danmu-api":
      return a0 ?? {};
    case "settings:test-danmu-api":
      return { base: typeof a0 === "object" ? a0?.base : a0 };
    case "settings:test-custom-proxy":
      return { proxyUrl: args?.[1] };
    case "bili:qr-poll":
      return { key: typeof a0 === "object" ? a0?.key : a0 };
    case "bili:manual-cookie":
      return { raw: typeof a0 === "object" ? a0?.raw : a0 };
    default:
      // 对象参数直接透传
      return a0 ?? {};
  }
}

// 本地事件别名（组件里的 listen 从 events.ts 走）
export { emitLocal, onLocal } from "./events";

/* ───────────────────────── 网页端选图（桌面 plugin-dialog 的等价物） ───────────────────────── */

/** [lc-2535] 弹 <input type=file> 选一张图（PersonalDashboard 头像上传用）。
 *  桌面组件里 openDialog({...}) → file 路径字符串；网页端给 File 对象，prepareImage 消费。 */
export function pickImageFile(): Promise<File | null> {
  return new Promise((resolve) => {
    const input = document.createElement("input");
    input.type = "file";
    input.accept = "image/jpeg,image/png,image/gif,image/webp,image/bmp";
    input.style.display = "none";
    input.onchange = () => {
      resolve(input.files && input.files.length > 0 ? input.files[0] : null);
      input.remove();
    };
    input.oncancel = () => {
      resolve(null);
      input.remove();
    };
    document.body.appendChild(input);
    input.click();
  });
}
