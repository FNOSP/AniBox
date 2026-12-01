/** [lc-2576] 网盘媒体库的前端服务层。
 *
 *  职责：只负责「跟 Rust 说话」，不写任何渲染逻辑。视图层（CloudLibraryView /
 *  LibView）拿这里的数据结构直接渲染。
 *
 *  为什么单独成文件（而不是塞进 CloudPanel.tsx）：
 *    · CloudPanel 已有 1098 行，再往里加会把「文件浏览」和「媒体库」两件事糊在一起；
 *    · 媒体库视图要在「媒体库页」和「首页横排」两处复用，逻辑必须能共享。
 *
 *  数据来源全部是既有/新增的 Tauri 命令：
 *    · cloud_library_overview  —— 每盘总览（封面/条目数/时间戳）
 *    · cloud_library_items     —— 某盘全部条目 + 全局元数据表
 *    · cloud_library_title     —— 按剧取详情（文件 + 季集元数据）
 *    · cloud_library_scrape    —— 增量刮削
 *    · cloud_library_health    —— 到期判定
 *    · cloud_library_auto_scan_tick —— 后台重扫
 */
import { invoke } from "@tauri-apps/api/core";
import { tmdbImg } from "./images";

/** [lc-2596] 网盘库内容变了（刮削/入库/移除）时广播的 window 事件名。
 *
 *  为什么需要：首页的 `cloudLibs` 只在 `loadHome` 里拉一次。用户点
 *  「选中项目刮削成库」成功后不会自动回到首页重载，于是首页一直显示
 *  「没有网盘库」—— 用户报障「显示刮削了，怎么没有在媒体库这里显示」。
 *  这里把「库变了」这件事做成事件：任何改变库的地方广播一次，App 收到就重拉。
 *  定义放在服务层（而不是 api.ts），避免 App 为了一个常量去依赖 features/。 */
export const CLOUD_LIB_CHANGED = "anibox:cloud-lib-changed";

/** 广播「网盘库变了」（任何改变入库结果的地方都应调用）。 */
export function notifyLibraryChanged(): void {
  try {
    window.dispatchEvent(new CustomEvent(CLOUD_LIB_CHANGED));
  } catch {
    /* 非浏览器环境忽略 */
  }
}

/** 每条索引条目（对应 Rust `CloudItem`） */
export type CloudLibItem = {
  fileId: string;
  parent: string;
  name: string;
  size: number;
  kind: "movie" | "episode";
  title: string;
  epTitle: string;
  year: number;
  season: number;
  episode: number;
  /** 父目录显示路径（`剧名/Season 1`），新索引才有 */
  folderPath?: string;
  /** 刮削回写的 TMDB id；0 = 未命中 */
  tmdbId?: number;
};

/** TMDB 一集 */
export type CloudEpisode = {
  episodeNumber: number;
  name: string;
  overview: string;
  still: string;
  airDate: string;
  runtime: number;
};

/** TMDB 一季 */
export type CloudSeason = {
  seasonNumber: number;
  name: string;
  poster: string;
  overview: string;
  episodes: CloudEpisode[];
};

/** 单部作品的刮削结果（对应 Rust `CloudMeta`） */
export type CloudMeta = {
  tmdbId: number;
  mediaType: string;
  title: string;
  poster: string;
  year: number;
  backdrop?: string;
  overview?: string;
  rating?: number;
  seasons?: CloudSeason[];
  seasonsAtMs?: number;
};

/** 总览里的一项 = **一个网盘库**（[lc-2595] 改为按网盘聚合，名字用厂商名）。
 *  同一网盘勾选的多个目录合并统计，`rootNames` 列出全部来源目录。 */
export type CloudLibOverview = {
  provider: string;
  /** 库名 = 网盘厂商名（「夸克网盘」），与飞牛库标题同级 */
  label: string;
  /** 厂商名（115 / 夸克…），卡片副标题用 */
  providerLabel: string;
  /** 第一个媒体根目录名（打开时定位用） */
  rootName: string;
  /** [lc-2595] 该库包含的全部媒体根目录名 */
  rootNames?: string[];
  /** 媒体根 fid（打开库时精确定位） */
  fid: string;
  count: number;
  titles: number;
  episodes: number;
  films: number;
  poster: string;
  scannedAtMs: number;
  scrapedAtMs: number;
};

/** 按剧聚合出来的卡片（详情页与海报墙都用它） */
export type CloudTitle = {
  /** 稳定的分组键：已识别=`media|tmdb:<id>`，未识别=`folder|<path>` */
  key: string;
  provider: string;
  title: string;
  year: number;
  mediaType: "movie" | "tv";
  meta?: CloudMeta;
  files: CloudLibItem[];
  /** 总集数（tv）或文件数（未识别文件夹） */
  episodeCount: number;
  /** 已出现的季号（tv） */
  seasons: number[];
  /** [lc-2585] 是否刮削到了 TMDB。false = 按目录展示的「文件夹」。 */
  recognized: boolean;
  /** 未识别文件夹的路径 */
  folderPath: string;
};

/** 与 Rust `normalize_title_key` 同口径：去掉分隔符 + 小写。
 *  前端需要它自己分组（一次拿整盘条目，本地聚合，避免每部剧一个请求）。 */
export function normalizeTitleKey(s: string): string {
  return s
    .replace(/[ ._\-～~·　]/g, "")
    .toLowerCase();
}

export function metaKey(title: string, media: "movie" | "tv"): string {
  return `${media}|${normalizeTitleKey(title)}`;
}

/** 把某盘的条目 + 元数据表聚合成「按作品分组」的卡片列表。
 *
 *  [lc-2585] 两类结果分开（用户要求「能识别就成剧，否则按目录」）：
 *    · 已识别（刮削到了 TMDB）→ 按作品聚合，每部一张卡；
 *    · 未识别（没刮到）→ 按**所在目录**聚合成「文件夹」卡，点进去看文件列表，
 *      而不是把杂项文件一张张铺在墙上。
 */
export function groupTitles(
  provider: string,
  items: CloudLibItem[],
  meta: Record<string, CloudMeta>,
): CloudTitle[] {
  const map = new Map<string, CloudTitle>();
  for (const it of items) {
    if (!it.title?.trim()) continue;
    const media: "movie" | "tv" = it.kind === "movie" ? "movie" : "tv";
    const m = meta[metaKey(it.title, media)];
    // 只有刮到 TMDB id 才算「识别成功」
    const recognized = !!(m && m.tmdbId > 0) || (it.tmdbId ?? 0) > 0;

    const key = recognized
      ? `${media}|tmdb:${m?.tmdbId || it.tmdbId}`
      : // 未识别 → 按目录归组，用户看到的是「文件夹」
        `folder|${it.folderPath || ""}`;
    let card = map.get(key);
    if (!card) {
      card = {
        key,
        provider,
        title: recognized ? it.title : folderLabel(it.folderPath, it.title),
        year: it.year,
        mediaType: media,
        meta: m,
        files: [],
        episodeCount: 0,
        seasons: [],
        recognized,
        folderPath: it.folderPath || "",
      };
      map.set(key, card);
    }
    card.files.push(it);
    if (it.kind === "episode") {
      card.episodeCount += 1;
      const sn = it.season || 1;
      if (!card.seasons.includes(sn)) card.seasons.push(sn);
    }
  }
  for (const card of map.values()) {
    card.seasons.sort((a, b) => a - b);
    if (card.mediaType === "movie" && card.recognized) card.episodeCount = 1;
    if (!card.recognized) card.episodeCount = card.files.length;
    // 用元数据里的正式标题/年份覆盖文件名解析结果（刮削过就以 TMDB 为准）
    if (card.meta?.title) card.title = card.meta.title;
    if (card.meta?.year) card.year = card.meta.year;
    card.files.sort(
      (a, b) =>
        (a.season || 0) - (b.season || 0) ||
        (a.episode || 0) - (b.episode || 0) ||
        a.name.localeCompare(b.name),
    );
  }
  const out = [...map.values()];
  // 已识别的作品排在前面（用户先看到能看的），文件夹垫后
  out.sort((a, b) => {
    if (a.recognized !== b.recognized) return a.recognized ? -1 : 1;
    return a.title.localeCompare(b.title, "zh");
  });
  return out;
}

/** 未识别条目的文件夹名：取 folderPath 的最后一段；没有就用「未识别」。 */
function folderLabel(folderPath: string | undefined, fallback: string): string {
  const p = (folderPath ?? "").replace(/\/+$/, "");
  const segs = p.split("/").filter(Boolean);
  return segs[segs.length - 1] || fallback || "未识别";
}

/** 拉某盘的条目 + 元数据，前端本地聚合。
 *  `rootName` 传了就只取该媒体根下的条目（一个 root = 一个库）。 */
export async function fetchLibrary(
  provider: string,
  rootName?: string,
): Promise<{
  items: CloudLibItem[];
  meta: Record<string, CloudMeta>;
  scannedAtMs: number;
  scrapedAtMs: number;
  roots: { fid: string; name: string }[];
}> {
  const r = await invoke<{
    items: CloudLibItem[];
    meta: Record<string, CloudMeta>;
    scannedAtMs: number;
    scrapedAtMs: number;
    roots: { fid: string; name: string }[];
  }>("cloud_library_items", { provider, rootName: rootName ?? null });
  return {
    items: r.items ?? [],
    meta: r.meta ?? {},
    scannedAtMs: r.scannedAtMs ?? 0,
    scrapedAtMs: r.scrapedAtMs ?? 0,
    roots: r.roots ?? [],
  };
}

/** 每盘总览（媒体库页的虚拟库列表）。 */
export async function fetchOverview(labels: Record<string, string> = {}): Promise<CloudLibOverview[]> {
  const r = await invoke<CloudLibOverview[]>("cloud_library_overview", {
    providerLabels: labels,
  });
  return Array.isArray(r) ? r : [];
}

/** 按剧取详情（文件 + 季集元数据）。 */
export async function fetchTitle(
  provider: string,
  title: string,
  tmdbId?: number,
  rootName?: string,
): Promise<{
  meta: CloudMeta | null;
  mediaType: "movie" | "tv";
  files: CloudLibItem[];
}> {
  const r = await invoke<{
    meta: CloudMeta | null;
    mediaType: string;
    files: CloudLibItem[];
  }>("cloud_library_title", {
    provider,
    title,
    tmdbId: tmdbId ?? null,
    rootName: rootName ?? null,
  });
  return {
    meta: r.meta ?? null,
    mediaType: (r.mediaType === "movie" ? "movie" : "tv") as "movie" | "tv",
    files: r.files ?? [],
  };
}

/** 增量刮削。返回匹配统计。 */
export async function scrapeLibrary(
  provider: string,
  force = false,
): Promise<{ matched: number; skipped: number; unmatched: string[]; seasonsFetched: number }> {
  return invoke("cloud_library_scrape", { provider, force });
}

/** 库健康状态（到期判定用）。 */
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

/** 播放一个网盘文件（复用既有 cloud_play，三档画质决策不变）。 */
export async function playCloudFile(
  provider: string,
  fileId: string,
  name: string,
  mode?: string,
): Promise<void> {
  await invoke("cloud_play", { provider, fileId, name, mode: mode || null });
}

/** 取 TMDB 图片地址。
 *
 *  [lc-2576] **不要**在这里自造 CDN 直链 —— 项目统一走 `tmdbImg()`
 *  （fntvimg 代理 + Rust 落盘缓存，见 lib/images.ts:56 的注释）。
 *  这个薄封装只是把 `size` 收窄到我们实际用到的三档，避免调用点写错。 */
export function posterUrl(path: string, size: "w185" | "w342" | "w500" = "w342"): string {
  if (!path) return "";
  return tmdbImg(path, size);
}
