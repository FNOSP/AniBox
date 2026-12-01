/** [lc-2576] 网盘媒体库的前端服务层。
 *
 *  ## [lc-2597] 这个文件的定位变了
 *
 *  原来这里还带着一整套「前端聚合」逻辑（`groupTitles` / `fetchLibrary` / `fetchTitle`
 *  / `posterUrl`），服务于自建的 `CloudLibraryView` / `CloudTitleDetail`。
 *  那套东西已经删掉了 —— 用户要求「媒体库显示和卡片样式全部和飞牛那样、详情页走现有两套、
 *  播放和现有保持一致」，做法是让后端 `cloud_as_fn` 把网盘库映射成飞牛形状，
 *  前端**完全复用** `LibView` / `DetailView` / `play_item`。
 *
 *  所以这里现在只剩三件事：
 *    · `CLOUD_LIB_CHANGED` 事件（刮削完通知首页重拉，App 监听）；
 *    · `autoScanTick`（后台 6 小时自动重扫触发器，后端再判到期）；
 *    · `fetchHealth`（媒体库管理页显示上次扫描/刮削时间）。
 *
 *  聚合逻辑归属已明确：**后端负责把索引变成飞牛形状**（`cloud_as_fn.rs`），
 *  前端不再做第二套分组，避免两边口径漂移。
 */
import { invoke } from "@tauri-apps/api/core";

/** 网盘库内容变了（刮削/入库/移除）时广播的 window 事件名。
 *
 *  为什么需要：首页的库列表只在 `loadHome` 里拉。用户点「选中项目刮削成库」成功后
 *  不会自动回首页重载，于是首页一直显示旧库列表 —— 用户报障
 *  「显示刮削了，怎么没有在媒体库这里显示」。
 *  定义在服务层（而不是 features/）是为了让 App 能直接 import 而不依赖 features/。 */
export const CLOUD_LIB_CHANGED = "anibox:cloud-lib-changed";

/** 广播「网盘库变了」（任何改变入库结果的地方都应调用）。 */
export function notifyLibraryChanged(): void {
  try {
    window.dispatchEvent(new CustomEvent(CLOUD_LIB_CHANGED));
  } catch {
    /* 非浏览器环境忽略 */
  }
}

/** 库健康状态（媒体库管理页用：上次扫描/刮削时间、未刮削条数、是否该重扫）。 */
export async function fetchHealth(): Promise<{
  intervalMs: number;
  libraries: {
    provider: string;
    roots: number;
    items: number;
    unscraped: number;
    dueForScan: boolean;
    dueForScrape: boolean;
  }[];
}> {
  return invoke("cloud_library_health");
}

/** 后台自动重扫一次（后端再判到期，前端定时器只是触发器）。 */
export async function autoScanTick(): Promise<{ scanned: unknown[] }> {
  return invoke("cloud_library_auto_scan_tick");
}
