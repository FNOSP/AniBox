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

/** [lc-2636] 预热上游源列表（`/health`，实测 0.8–1.3s）。
 *
 *  为什么要它：源列表拿不到就发不出搜索请求，所以它**无法与搜索本身并发**，
 *  只能串在前面 —— 用户看到的就是「点了搜索还要多等一秒」。
 *  资源页一挂载就调这个，把这段挪到用户还在读热搜/打字的时候。
 *  故意吞掉异常：预热失败等价于没预热，搜索路径上有现取兜底。 */
export async function prewarmSources(): Promise<void> {
  try {
    await invoke("resource_prewarm_sources");
  } catch {
    /* 失败无所谓 */
  }
}

/** 从上游重新拉站点表（失败保留现有表，错误信息交给调用方展示）。 */
export async function refreshSites(): Promise<ResourceSitesPayload> {
  return invoke<ResourceSitesPayload>("resource_sites_refresh");
}

/** [lc-2630] 在独立窗口打开站点（旧行为，保留作降级路径）。 */
export async function openSite(url: string, title: string): Promise<void> {
  await invoke("resource_open_site", { url, title });
}

// ── [lc-2631] 软件内嵌站点（用户明确要求「不要开新窗口」）──
//
// 契约：Rust 侧在主窗里 `add_child` 一个原生子 webview（单例），位置/尺寸由
// **前端算好逻辑像素矩形**传下去。前端只负责给一个占位盒子（`.rss-view-slot`），
// 把它的 `getBoundingClientRect()` 交出去 —— 子 webview 由 OS 绘制在 WebView2 之上，
// 所以占位盒子上不能有任何需要显示的内容（我们画的内容会被盖住）。

/** 打开（或复用）内嵌站点视图并定位。`rect` 是相对窗口客户区的逻辑像素。 */
export async function openSiteInline(
  url: string,
  rect: { x: number; y: number; width: number; height: number },
): Promise<void> {
  await invoke("resource_site_open", {
    url,
    x: Math.round(rect.x),
    y: Math.round(rect.y),
    width: Math.round(rect.width),
    height: Math.round(rect.height),
  });
}

/** 只同步位置/尺寸（窗口 resize / 布局变化时调）。 */
export async function syncSiteBounds(rect: {
  x: number;
  y: number;
  width: number;
  height: number;
}): Promise<void> {
  await invoke("resource_site_bounds", {
    x: Math.round(rect.x),
    y: Math.round(rect.y),
    width: Math.round(rect.width),
    height: Math.round(rect.height),
  });
}

/** 关闭内嵌站点视图。 */
export async function closeSiteInline(): Promise<void> {
  await invoke("resource_site_close");
}

/** 内嵌站点的后退 / 前进 / 刷新。 */
export async function siteNav(action: "back" | "forward" | "reload"): Promise<void> {
  await invoke("resource_site_nav", { action });
}
