// platform/webappCmds.ts —— 飞牛影视媒体库命令族（/app/anibox/api/bridge/webapp/invoke）与账号登录/登出通道。

import { apiGet, apiPost } from "./http";

const BROWSE_TYPES = ["Movie", "TV", "Directory", "Video", "LiveChannel"];
const SORT_COLS = ["create_time", "release_date", "sort_title", "vote_average"];
const FILTER_KEYS = [
  "type", "genres", "resolution", "color_range", "audio_type", "locate",
  "decade", "recognition_status", "watched",
];

function mergeFilters(tags: Record<string, unknown>, filters: any): void {
  if (!filters || typeof filters !== "object") return;
  for (const k of FILTER_KEYS) {
    if (filters[k] != null) tags[k] = filters[k];
  }
}

export function buildItemListBody(mode: "lib" | "global" | "carousel", a: any): any {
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
  tmdb_search: (a) => a,
  tmdb_mini_batch: (a) => a,
  tmdb_polaris_shelf: (a) => a,
  tmdb_discover: (a) => a,
};

/** 处理飞牛账号登录/登出与核心媒体库命令族；未命中返回 handled: false。 */
export async function handleWebappCmd(cmd: string, args: any): Promise<{ handled: boolean; value?: any }> {
  if (cmd === "webapp_oauth_start") {
    const origin = typeof location !== "undefined" ? location.origin : "";
    const qs = origin ? `?origin=${encodeURIComponent(origin)}` : "";
    return { handled: true, value: await apiGet(`/app/anibox/api/bridge/webapp/oauth/start${qs}`) };
  }
  if (cmd === "webapp_logout") {
    return { handled: true, value: await apiPost("/app/anibox/api/bridge/webapp/logout", {}) };
  }
  if (cmd === "webapp_login") {
    const a = args ?? {};
    return {
      handled: true,
      value: await apiPost("/app/anibox/api/bridge/webapp/login", {
        username: a.username ?? "",
        password: a.password ?? "",
      }),
    };
  }
  if (!Object.prototype.hasOwnProperty.call(WEBAPP_CMDS, cmd)) {
    return { handled: false };
  }

  const xform = WEBAPP_CMDS[cmd];
  const payload: any = { cmd };
  const mapped = xform ? xform(args ?? {}) : args;
  if (mapped !== undefined) payload.args = mapped;
  const r = await apiPost("/app/anibox/api/bridge/webapp/invoke", payload);
  if (r && r.ok === false && r.error) throw new Error(String(r.error));
  // 仅解纯 fnOS {code, data} 包裹（无 ok 字段）
  if (r && typeof r === "object" && "code" in (r as any) && !("ok" in (r as any))) {
    const code = Number((r as any).code);
    if (Number.isFinite(code) && code !== 0) {
      throw new Error(String((r as any).msg ?? (r as any).message ?? `code=${code}`));
    }
    return { handled: true, value: (r as any).data ?? null };
  }
  return { handled: true, value: r };
}
