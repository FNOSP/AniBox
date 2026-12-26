// platform/bridgeCmds.ts —— 外部数据源与服务桥通道（Trakt / TMDB / Bangumi / 豆瓣 / B站 / 弹幕 / 跳过）。

import { apiGet, apiPost } from "./http";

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

function buildBridgePostBody(cmd: string, args: any): any {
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
      return a && typeof a === "object"
        ? Object.assign({}, a, { cookie: document.cookie })
        : { guid: a, cookie: document.cookie };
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
      return a0 ?? {};
  }
}

export async function handleBridgeCmd(
  cmd: string,
  args: any,
  rest: any[],
  invokeFn: <T = unknown>(c: string, a?: any) => Promise<T>,
): Promise<{ handled: boolean; value?: any }> {
  if (BRIDGE_GET[cmd]) {
    return { handled: true, value: await apiGet(BRIDGE_GET[cmd]) };
  }
  if (BRIDGE_POST[cmd]) {
    return { handled: true, value: await apiPost(BRIDGE_POST[cmd], buildBridgePostBody(cmd, args)) };
  }
  if (cmd === "tmdb:image" || cmd === "tmdb:img") {
    const a0 = Array.isArray(args) ? args[0] : args;
    return {
      handled: true,
      value: await fetch("/app/anibox/api/bridge/tmdb/img?url=" + encodeURIComponent(String(a0 ?? "")))
        .then((r) => r.json())
        .catch(() => ({ ok: false })),
    };
  }
  if (cmd === "jav:image") {
    const a0 = Array.isArray(args) ? args[0] : args;
    return {
      handled: true,
      value: await fetch("/app/anibox/api/bridge/jav/image?url=" + encodeURIComponent(String(a0?.url ?? "")))
        .then((r) => r.json())
        .catch(() => ({ ok: false })),
    };
  }
  if (cmd === "douban:image") {
    const a0 = Array.isArray(args) ? args[0] : args;
    return {
      handled: true,
      value: await fetch("/app/anibox/api/bridge/douban/image?url=" + encodeURIComponent(String(a0 ?? "")))
        .then((r) => r.json())
        .catch(() => ({ ok: false })),
    };
  }
  if (cmd === "bangumi:calendar") {
    return {
      handled: true,
      value: await fetch("/app/anibox/api/bridge/bangumi/calendar")
        .then((r) => r.json())
        .catch(() => ({ ok: false, error: "网络错误：无法连接后端" })),
    };
  }
  if (cmd === "bili:qr-generate") {
    return { handled: true, value: await apiPost("/app/anibox/api/bridge/bili/qr-generate", {}) };
  }
  if (cmd === "bili:qr-lib") {
    return { handled: true, value: await fetch("/app/anibox/api/bridge/bili/qr-lib").then((r) => r.text()) };
  }
  if (cmd === "trakt:device-token-poll") {
    return {
      handled: true,
      value: await apiPost("/app/anibox/api/bridge/trakt/device/token", {
        device_code: args?.deviceCode ?? args?.[0],
      }),
    };
  }
  if (cmd === "trakt:token-save") {
    return {
      handled: true,
      value: await apiPost("/app/anibox/api/bridge/trakt/token", {
        access_token: args?.accessToken,
        refresh_token: args?.refreshToken,
        expires_in: args?.expiresIn,
      }),
    };
  }
  if (cmd === "danmaku:prepare-web") {
    const a0 = Array.isArray(args) ? args[0] : args;
    const guid = String(typeof a0 === "string" ? a0 : (a0?.guid ?? ""));
    if (!guid) return { handled: true, value: { ok: false, error: "缺少 guid" } };
    const info: any = await invokeFn<any>("play_info", { guid }).catch(() => null);
    const item = info?.item ?? info?.data?.item;
    if (!item) return { handled: true, value: { ok: false, error: "获取播放信息失败" } };
    const infoData = info?.data ?? info;
    const type = String(infoData.type || item.type || "").toLowerCase();
    const isMovie = type === "movie";
    const title = String(item.tv_title || item.title || "").trim();
    if (!title) return { handled: true, value: { ok: false, error: "无法解析标题（tv_title 为空）" } };
    const r = await apiPost("/app/anibox/api/bridge/danmaku/prepare", {
      title,
      ep: isMovie ? 0 : Number(item.episode_number) || 0,
      season: isMovie ? 0 : Number(item.season_number) || 0,
      isMovie,
      biliSearch: true,
    });
    return { handled: true, value: Object.assign({ maxScreen: 0 }, r) };
  }
  if (
    cmd === "skip:fetch-and-fill" ||
    cmd === "skip-manual:effective" ||
    cmd === "skip-manual:set" ||
    cmd === "skip-manual:clear" ||
    cmd === "skip-manual:get-config"
  ) {
    const { skipChannels } = await import("./skip");
    return {
      handled: true,
      value: await skipChannels(cmd, Array.isArray(args) ? args : [args, ...rest]),
    };
  }
  if (cmd === "media:season-guid") {
    const parentGuid = String(Array.isArray(args) ? args[0] : args ?? "");
    if (!parentGuid) return { handled: true, value: { ok: false, error: "empty parentGuid" } };
    try {
      const r = await invokeFn<any>("get_items", { parentGuid, page: 1, pageSize: 200 });
      const list = r && Array.isArray(r.list) ? r.list : r && r.data && Array.isArray(r.data.list) ? r.data.list : [];
      const season =
        list.find((c: any) => String(c?.type ?? "").toLowerCase() === "season" && !!c.guid) ||
        list.find((c: any) => {
          const t = String(c?.type ?? "").toLowerCase();
          return !!t && t !== "episode" && t !== "movie" && !!c.guid;
        });
      return { handled: true, value: { ok: true, guid: season?.guid ?? "" } };
    } catch (e: any) {
      return { handled: true, value: { ok: false, error: String(e?.message ?? e) } };
    }
  }
  return { handled: false };
}
