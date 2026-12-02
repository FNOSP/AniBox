/** [lc-2629] 资源模块的 Tauri 调用层（只说话：不渲染、不存状态）。 */
import { invoke } from "@tauri-apps/api/core";
import type {
  HotSearch,
  ResourceSearchResult,
  ResourceSitesPayload,
} from "./types";

/** 全网资源搜索（后端并发打 PanHub 插件源 + TG 频道源，合并去重后返回）。
 *
 *  耗时实测量级：6–7s（上游要扇出到 71 插件 + 111 频道）。
 *  后端不做超时兜底以外的重试 —— 上游抖动时宁可如实报错，让用户重按一次。
 */
export async function searchResources(keyword: string): Promise<ResourceSearchResult> {
  const r = await invoke<ResourceSearchResult>("resource_search", { keyword });
  return {
    total: Number(r?.total ?? 0) || 0,
    platforms: r?.platforms ?? {},
  };
}

/** 搜索热度（上游热搜标签云）。失败时返回空数组，不阻塞页面。 */
export async function hotSearches(limit = 25): Promise<HotSearch[]> {
  try {
    const r = await invoke<{ items?: HotSearch[] }>("resource_hot_searches", { limit });
    return Array.isArray(r?.items) ? r.items : [];
  } catch {
    return [];
  }
}

/** 资源站点表（内置快照，或上次手动刷新后的落盘表）。 */
export async function loadSites(): Promise<ResourceSitesPayload> {
  const r = await invoke<ResourceSitesPayload>("resource_sites");
  return { groups: r?.groups ?? [], sites: r?.sites ?? [] };
}

/** 从上游重新拉站点表（失败保留现有表，错误信息交给调用方展示）。 */
export async function refreshSites(): Promise<ResourceSitesPayload> {
  return invoke<ResourceSitesPayload>("resource_sites_refresh");
}

/** 打开一个资源站（走既有内置浏览器窗口，同 label 单例复用）。 */
export async function openSite(url: string, title: string): Promise<void> {
  await invoke("resource_open_site", { url, title });
}
