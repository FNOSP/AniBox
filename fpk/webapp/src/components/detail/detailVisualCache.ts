/** 详情页首屏视觉状态缓存与防闪切裁决
 *
 *  根治「每次进入详情页或冷启动都先显示旧图，过一会再切 TMDB / 用户偏好图」：
 *    1. 进程内 LRU + localStorage 持久化摘要：`guid -> tmdbId` 与 `guid -> 首屏视觉摘要`
 *       跨重启保留，下次打开任意已访问条目第 0ms 同步命中最终高清图与偏好 owner，零切换；
 *    2. `resolveStableVisual` 纯函数就绪闸门：
 *       首次进入且命中磁盘缓存的短窗口内，暂不放行注定被替换的飞牛旧图，
 *       避免首屏在「飞牛旧图 → TMDB 大图 → 偏好图」之间连跳闪黑；
 *       超过兜底超时窗口（450ms）仍未就绪才放行飞牛旧图兜底，绝不阻塞慢网首屏。 */

const MAX_CACHE_ENTRIES = 120;
const MAX_TMDB_ID_ENTRIES = 400;
const MAX_VISUAL_SUMMARY_ENTRIES = 200;
const TMDB_ID_STORAGE_KEY = "anibox-guid-tmdb-v1";
const VISUAL_SUMMARY_STORAGE_KEY = "anibox-detail-visual-v1";
/** 与后端 TMDB 落盘 TTL 对齐（30 天） */
const VISUAL_SUMMARY_TTL_MS = 30 * 24 * 3600 * 1000;

export interface DetailVisualSummary {
  tmdbId?: number;
  mediaType?: "tv" | "movie";
  heroBackdrop?: string;
  heroPoster?: string;
  titleLogo?: string;
  titleLogoAlt?: string;
  updatedAt: number;
}

const tmdbCache = new Map<string, Record<string, unknown>>();
const tmdbIdCache = new Map<string, number>();
const visualSummaryCache = new Map<string, DetailVisualSummary>();
let persistedLoaded = false;

function hasStorage(): boolean {
  try {
    return typeof localStorage !== "undefined";
  } catch {
    return false;
  }
}

function touchSet<K, V>(map: Map<K, V>, key: K, val: V, limit = MAX_CACHE_ENTRIES): void {
  map.delete(key);
  map.set(key, val);
  while (map.size > limit) {
    const oldest = map.keys().next().value;
    if (oldest === undefined) break;
    map.delete(oldest);
  }
}

function ensurePersistedLoaded(): void {
  if (persistedLoaded) return;
  persistedLoaded = true;
  if (!hasStorage()) return;
  const now = Date.now();
  try {
    const rawIds = localStorage.getItem(TMDB_ID_STORAGE_KEY);
    if (rawIds) {
      const parsed = JSON.parse(rawIds) as Record<string, unknown>;
      if (parsed && typeof parsed === "object") {
        for (const [guid, v] of Object.entries(parsed)) {
          const id = Number(v);
          if (guid && Number.isFinite(id) && id > 0) {
            tmdbIdCache.set(guid, id);
          }
        }
      }
    }
  } catch {
    /* 忽略损坏快照 */
  }
  try {
    const rawVis = localStorage.getItem(VISUAL_SUMMARY_STORAGE_KEY);
    if (rawVis) {
      const parsed = JSON.parse(rawVis) as Record<string, DetailVisualSummary>;
      if (parsed && typeof parsed === "object") {
        for (const [guid, entry] of Object.entries(parsed)) {
          if (!guid || !entry || typeof entry !== "object") continue;
          if (typeof entry.updatedAt === "number" && now - entry.updatedAt > VISUAL_SUMMARY_TTL_MS) {
            continue;
          }
          visualSummaryCache.set(guid, entry);
          if (entry.tmdbId && entry.tmdbId > 0 && !tmdbIdCache.has(guid)) {
            tmdbIdCache.set(guid, entry.tmdbId);
          }
        }
      }
    }
  } catch {
    /* 忽略损坏快照 */
  }
}

function flushTmdbIds(): void {
  if (!hasStorage()) return;
  try {
    const out: Record<string, number> = {};
    for (const [k, v] of tmdbIdCache.entries()) out[k] = v;
    localStorage.setItem(TMDB_ID_STORAGE_KEY, JSON.stringify(out));
  } catch {
    /* 配额满等静默忽略 */
  }
}

function flushVisualSummaries(): void {
  if (!hasStorage()) return;
  try {
    const out: Record<string, DetailVisualSummary> = {};
    for (const [k, v] of visualSummaryCache.entries()) out[k] = v;
    localStorage.setItem(VISUAL_SUMMARY_STORAGE_KEY, JSON.stringify(out));
  } catch {
    /* 配额满等静默忽略 */
  }
}

export function getCachedTmdb(guid: string): Record<string, unknown> | null {
  if (!guid) return null;
  const hit = tmdbCache.get(guid);
  if (!hit) return null;
  touchSet(tmdbCache, guid, hit);
  return hit;
}

export function setCachedTmdb(guid: string, data: Record<string, unknown>): void {
  if (!guid || !data) return;
  ensurePersistedLoaded();
  touchSet(tmdbCache, guid, data);
  const id = Number(data.tmdbId ?? 0) || 0;
  if (id > 0) rememberTmdbId(guid, id);

  const mt = String(data.mediaType ?? "").trim() === "movie" ? "movie" : "tv";
  const heroBackdrop = String(data.heroBackdrop ?? "").trim() || undefined;
  const heroPoster = String(data.heroPoster ?? "").trim() || undefined;
  const titleLogo = String(data.titleLogo ?? "").trim() || undefined;
  const titleLogoAlt = String(data.titleLogoAlt ?? "").trim() || undefined;
  const prev = visualSummaryCache.get(guid);
  const changed =
    !prev ||
    prev.tmdbId !== (id > 0 ? id : undefined) ||
    prev.mediaType !== mt ||
    prev.heroBackdrop !== heroBackdrop ||
    prev.heroPoster !== heroPoster ||
    prev.titleLogo !== titleLogo ||
    prev.titleLogoAlt !== titleLogoAlt;
  touchSet(
    visualSummaryCache,
    guid,
    {
      tmdbId: id > 0 ? id : undefined,
      mediaType: mt,
      heroBackdrop,
      heroPoster,
      titleLogo,
      titleLogoAlt,
      updatedAt: Date.now(),
    },
    MAX_VISUAL_SUMMARY_ENTRIES,
  );
  if (changed) flushVisualSummaries();
}

export function getCachedVisualSummary(guid: string): DetailVisualSummary | null {
  if (!guid) return null;
  ensurePersistedLoaded();
  const hit = visualSummaryCache.get(guid);
  if (!hit) return null;
  if (Date.now() - hit.updatedAt > VISUAL_SUMMARY_TTL_MS) {
    visualSummaryCache.delete(guid);
    return null;
  }
  return hit;
}

export function getCachedTmdbId(guid: string): number {
  if (!guid) return 0;
  ensurePersistedLoaded();
  return tmdbIdCache.get(guid) ?? 0;
}

export function rememberTmdbId(guid: string, tmdbId: number): void {
  if (!guid || !Number.isFinite(tmdbId) || tmdbId <= 0) return;
  ensurePersistedLoaded();
  const prev = tmdbIdCache.get(guid);
  touchSet(tmdbIdCache, guid, tmdbId, MAX_TMDB_ID_ENTRIES);
  if (prev !== tmdbId) flushTmdbIds();
}

export function clearCachedTmdb(guid: string): void {
  if (!guid) return;
  tmdbCache.delete(guid);
  ensurePersistedLoaded();
  if (visualSummaryCache.delete(guid)) flushVisualSummaries();
}

export interface StableVisualInput {
  /** 用户本地偏好图（已确定时最高优先级，直接胜出，无需等 TMDB） */
  preferred: string;
  /** TMDB 高清主图（已加载到数据时即刻可用） */
  tmdbImage: string;
  /** 飞牛/列表兜底图（仅在无偏好且 TMDB 已 settle 或超时后放行，防先闪旧图再切新图） */
  fallbackImage: string;
  /** 本地偏好是否已完成读取（无 owner 时视为已就绪，或缓存命中时即刻就绪） */
  artworkSettled: boolean;
  /** TMDB 详情请求是否已结束（成败皆为 true） */
  tmdbDone: boolean;
  /** 极慢网络兜底窗口是否已到期（默认 450ms） */
  fallbackTimedOut: boolean;
  /** 是否存在无需等待 TMDB 的高优覆盖（例如多季剧集的飞牛单季专属封面） */
  priorityFallback?: string;
}

/** 裁决当前帧应交付渲染的稳定图片 URL（避免先画旧图再切新图）。 */
export function resolveStableVisual(inp: StableVisualInput): string {
  // 1. 用户手动指定的本地偏好图已就绪 → 直接锁定最终图
  if (inp.preferred) return inp.preferred;

  // 2. 仍在极速读本地磁盘偏好（通常 < 5ms）且未超时 → 先留空等偏好结果，防旧图闪一下
  if (!inp.artworkSettled && !inp.fallbackTimedOut) return "";

  // 3. 多季剧集切季场景：单季专属封面优先级高于剧级 TMDB 图，偏好确认无覆盖即可直出
  if (inp.priorityFallback) return inp.priorityFallback;

  // 4. TMDB 高清图已到位 → 直接交付最终图
  if (inp.tmdbImage) return inp.tmdbImage;

  // 5. TMDB 还在飞行中且未到兜底超时 → 不把注定要被替换的飞牛旧图提前塞进首屏
  if (!inp.tmdbDone && !inp.fallbackTimedOut) return "";

  // 6. TMDB 确认无图/失败，或网络极慢超过 450ms → 放行兜底图
  return inp.fallbackImage;
}
