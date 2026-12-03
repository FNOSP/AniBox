/** 详情页首屏视觉状态缓存与防闪切裁决
 *
 *  根治「每次进入详情页都先显示飞牛旧海报，过一会再切 TMDB / 用户偏好图」：
 *    1. 进程内 LRU 缓存 `guid -> tmdb 详情` 与 `guid -> tmdbId`：
 *       二次进入任意看过的条目时，第 0ms 同步命中最终高清图与偏好 owner，零切换；
 *    2. `resolveStableBackdrop` / `resolveStablePoster` 纯函数就绪闸门：
 *       首次进入且命中磁盘缓存的 10~40ms 窗口内，暂不放行注定被替换的飞牛旧图，
 *       避免首屏在「飞牛旧图 → TMDB 大图 → 偏好图」之间连跳闪黑；
 *       超过兜底超时窗口（450ms）仍未就绪才放行飞牛旧图兜底，绝不阻塞慢网首屏。 */

const MAX_CACHE_ENTRIES = 120;

const tmdbCache = new Map<string, Record<string, unknown>>();
const tmdbIdCache = new Map<string, number>();

function touchSet<K, V>(map: Map<K, V>, key: K, val: V): void {
  map.delete(key);
  map.set(key, val);
  if (map.size > MAX_CACHE_ENTRIES) {
    const oldest = map.keys().next().value;
    if (oldest !== undefined) map.delete(oldest);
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
  touchSet(tmdbCache, guid, data);
  const id = Number(data.tmdbId ?? 0) || 0;
  if (id > 0) touchSet(tmdbIdCache, guid, id);
}

export function getCachedTmdbId(guid: string): number {
  if (!guid) return 0;
  return tmdbIdCache.get(guid) ?? 0;
}

export function rememberTmdbId(guid: string, tmdbId: number): void {
  if (!guid || !Number.isFinite(tmdbId) || tmdbId <= 0) return;
  touchSet(tmdbIdCache, guid, tmdbId);
}

export function clearCachedTmdb(guid: string): void {
  if (!guid) return;
  tmdbCache.delete(guid);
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
