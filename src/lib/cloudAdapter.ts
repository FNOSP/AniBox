/** [lc-2577] 网盘媒体库：把 CloudTitle 适配成既有 `MediaItem`，复用海报卡与详情页。
 *
 *  设计取舍（对照 boxplayer `adapters/libraryData.ts` 的 `originalItem()`）：
 *    · 它做的是「catalog VideoItem → Emby MediaLibraryItem」的适配，让两种来源共用详情页；
 *    · 我们做同样的事，但方向相反且更轻：网盘索引 → `MediaItem`（飞牛那套形状），
 *      这样 `PosterCard`、`LibView` 的海报墙、`DetailView` 全部零改动复用。
 *
 *  关键约定：
 *    · `guid` 用 `cloud:<provider>:<encodeURIComponent(title)>`，前端路由据此判「这是网盘条目」；
 *    · `type` 用 `Movie` / `TV`（与飞牛同名），海报卡的播放/已看按钮逻辑即刻可用；
 *    · `poster` 存 TMDB 的 **file_path**（不是完整 URL）—— `imgUrl()` / `tmdbImg()`
 *      的消费口径就是这样，存完整 URL 会被再包一层变 404（见 lib/images.ts:45 注释）。
 */
import type { MediaItem } from "../types";
import type { CloudTitle } from "../lib/cloudLibrary";
import { tmdbImg } from "../lib/images";

/** 网盘条目的 guid 前缀。带 provider + 媒体根，避免不同库/盘的同名内容互相串。 */
export const CLOUD_GUID_PREFIX = "cloud:";

/** 已识别作品的 guid：`cloud:<provider>:<title>`（root 由 App 的 cloudLibTarget 提供） */
export function cloudGuid(provider: string, title: string): string {
  return `${CLOUD_GUID_PREFIX}${provider}:${encodeURIComponent(title)}`;
}

/** [lc-2585] 未识别文件夹的 guid：`cloudfolder:<provider>:<encodedPath>`。
 *  与作品区分开，点进去是文件列表而不是详情页。 */
export const CLOUD_FOLDER_PREFIX = "cloudfolder:";

export function cloudFolderGuid(provider: string, folderPath: string): string {
  return `${CLOUD_FOLDER_PREFIX}${provider}:${encodeURIComponent(folderPath)}`;
}

export function parseCloudFolderGuid(guid: string): { provider: string; folderPath: string } | null {
  if (!guid.startsWith(CLOUD_FOLDER_PREFIX)) return null;
  const rest = guid.slice(CLOUD_FOLDER_PREFIX.length);
  const idx = rest.indexOf(":");
  if (idx <= 0) return null;
  const provider = rest.slice(0, idx);
  const raw = rest.slice(idx + 1);
  try {
    return { provider, folderPath: decodeURIComponent(raw) };
  } catch {
    return { provider, folderPath: raw };
  }
}

/** 判 + 拆：`cloud:115:xxx` → `{ provider:'115', title:'xxx' }`；非网盘条目返回 null。 */
export function parseCloudGuid(guid: string): { provider: string; title: string } | null {
  if (!guid.startsWith(CLOUD_GUID_PREFIX)) return null;
  const rest = guid.slice(CLOUD_GUID_PREFIX.length);
  const idx = rest.indexOf(":");
  if (idx <= 0) return null;
  const provider = rest.slice(0, idx);
  const rawTitle = rest.slice(idx + 1);
  try {
    return { provider, title: decodeURIComponent(rawTitle) };
  } catch {
    return { provider, title: rawTitle };
  }
}

/** CloudTitle → MediaItem。字段缺失一律留空（不臆造），与飞牛条目的容错口径一致。 */
export function toMediaItem(card: CloudTitle): MediaItem {
  const meta = card.meta;
  const isTv = card.mediaType === "tv";
  const first = card.files[0];

  // [lc-2585] 未识别 → 当成「文件夹」条目（类型用飞牛的 Directory，
  // 这样 PosterCard 不会给它播放/已看按钮，点进去是文件列表）
  if (!card.recognized) {
    return {
      guid: cloudFolderGuid(card.provider, card.folderPath),
      title: card.title,
      type: "Directory",
      poster: "",
      vote_average: "",
      release_date: "",
      overview: "",
      local_number_of_episodes: card.files.length,
    } as MediaItem;
  }

  return {
    guid: cloudGuid(card.provider, card.title),
    title: card.title,
    // TV 条目带剧名，Episode 形态才有 tv_title；这里整部剧当一条，故留空
    type: isTv ? "TV" : "Movie",
    // poster 存 file_path，交给 imgUrl 包代理（见文件头注释）
    poster: meta?.poster || "",
    // 评分：飞牛是字符串，TMDB 是数字 —— 统一成字符串保持类型一致
    vote_average: meta?.rating ? String(meta.rating) : "",
    // 年份只通过 release_date 表达（MediaItem 没有 year 字段；卡片与详情页
    // 都从 release_date 前 4 位取，见 PosterCard 的 buildCardMeta）
    release_date: card.year ? `${card.year}-01-01` : "",
    overview: meta?.overview || "",
    // 季/集数：用实际入库口径（与飞牛 local_* 语义对齐，卡片显示「共 N 集」）
    local_number_of_seasons: isTv ? card.seasons.length || 1 : undefined,
    local_number_of_episodes: isTv ? card.episodeCount : undefined,
    number_of_seasons: isTv ? card.seasons.length || 1 : undefined,
    number_of_episodes: isTv ? card.episodeCount : undefined,
    tmdb_id: meta?.tmdbId || first?.tmdbId || undefined,
  } as MediaItem;
}

/** 批量适配。 */
export function toMediaItems(cards: CloudTitle[]): MediaItem[] {
  return cards.map(toMediaItem);
}

/** 取网盘条目的海报地址（要完整 URL 时用，比如详情页大图）。 */
export function cloudPosterUrl(card: CloudTitle, size: "w185" | "w342" | "w500" = "w342"): string {
  const p = card.meta?.poster;
  if (!p) return "";
  return tmdbImg(p, size);
}

/** 取网盘条目的横图地址。 */
export function cloudBackdropUrl(card: CloudTitle, size = "w780"): string {
  const p = card.meta?.backdrop;
  if (!p) return "";
  return tmdbImg(p, size);
}
