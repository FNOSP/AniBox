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

/** 一条索引条目（对应 Rust `CloudItem`） */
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

/** 总览里的一项（对应 Rust `cloud_library_overview` 的一行） */
export type CloudLibOverview = {
  provider: string;
  label: string;
  roots: { fid: string; name: string }[];
  count: number;
  titles: number;
  episodes: number;
  poster: string;
  scannedAtMs: number;
  scrapedAtMs: number;
};

/** 按剧聚合出来的卡片（详情页与海报墙都用它） */
export type CloudTitle = {
  /** 稳定的分组键：`media|归一化标题`，与 Rust `meta_key` 同口径 */
  key: string;
  provider: string;
  title: string;
  year: number;
  mediaType: "movie" | "tv";
  meta?: CloudMeta;
  files: CloudLibItem[];
  /** 总集数（tv）或 1（movie） */
  episodeCount: number;
  /** 已出现的季号（tv） */
  seasons: number[];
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

/** 把某盘的条目 + 元数据表聚合成「按作品分组」的卡片列表。 */
export function groupTitles(
  provider: string,
  items: CloudLibItem[],
  meta: Record<string, CloudMeta>,
): CloudTitle[] {
  const map = new Map<string, CloudTitle>();
  for (const it of items) {
    if (!it.title?.trim()) continue;
    const media: "movie" | "tv" = it.kind === "movie" ? "movie" : "tv";
    // 有 tmdbId 时优先用它当键：同一部剧被解析出多个标题变体时不会被拆成两张卡
    const key =
      media === "tv" || media === "movie"
        ? it.tmdbId && it.tmdbId > 0
          ? `${media}|tmdb:${it.tmdbId}`
          : metaKey(it.title, media)
        : metaKey(it.title, media);
    let card = map.get(key);
    if (!card) {
      card = {
        key,
        provider,
        title: it.title,
        year: it.year,
        mediaType: media,
        meta: meta[metaKey(it.title, media)],
        files: [],
        episodeCount: 0,
        seasons: [],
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
    if (card.mediaType === "movie") card.episodeCount = 1;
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
  out.sort((a, b) => a.title.localeCompare(b.title, "zh"));
  return out;
}

/** 拉某盘的全部条目 + 元数据，前端本地聚合。 */
export async function fetchLibrary(provider: string): Promise<{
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
  }>("cloud_library_items", { provider });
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
): Promise<{
  meta: CloudMeta | null;
  mediaType: "movie" | "tv";
  files: CloudLibItem[];
}> {
  const r = await invoke<{
    meta: CloudMeta | null;
    mediaType: string;
    files: CloudLibItem[];
  }>("cloud_library_title", { provider, title, tmdbId: tmdbId ?? null });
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
