/* [perf] 本地收藏 guid 集合的进程内单例缓存（与 src/lib/watched.ts 同构）。
 *
 * 根因：首页/媒体库一次渲染 80~300 张 PosterCard，旧实现每张卡片挂载时单独调一次
 * `invoke("favorite_get", { guid })`，且 Rust 侧每次都重新读盘解析整个 favorites.json，
 * 造成首屏上百次并发 IPC + 磁盘 I/O 风暴。
 * 这里整页只拉一次 `favorites_guids`，全部卡片共享同一个 Set，切换收藏时同步更新。
 */
import { invoke } from "@tauri-apps/api/core";

let cache: Set<string> | null = null;
let inflight: Promise<Set<string>> | null = null;
let internalMutation = false;

type FavListener = (guid: string, favorited: boolean) => void;
const listeners = new Set<FavListener>();

if (typeof window !== "undefined") {
  // 详情页（MovieHero / RatingWidget / useFavorite）等其他入口切换收藏后会派发此事件；
  // 收到外部变更时清空前端缓存，确保下次卡片挂载拿到最新收藏集。
  window.addEventListener("anibox-favorites-changed", (ev: Event) => {
    if (internalMutation) return;
    const detail = (ev as CustomEvent<{ guid?: string; favorited?: boolean }>).detail;
    if (detail?.guid && typeof detail.favorited === "boolean") {
      if (cache) {
        if (detail.favorited) cache.add(detail.guid);
        else cache.delete(detail.guid);
      }
      listeners.forEach((fn) => fn(detail.guid!, detail.favorited!));
      return;
    }
    cache = null;
    inflight = null;
  });
}

/** 订阅跨页面/跨卡片的收藏状态实时同步（如收藏页取消收藏 → 首页卡片即时熄灭红心） */
export function subscribeFavoriteChange(fn: FavListener): () => void {
  listeners.add(fn);
  return () => {
    listeners.delete(fn);
  };
}

/** 拉取（并缓存）本地已收藏 guid 集合 */
export function loadFavoriteGuids(): Promise<Set<string>> {
  if (cache) return Promise.resolve(cache);
  if (!inflight) {
    inflight = invoke<string[]>("favorites_guids")
      .then((list) => {
        const set = new Set(Array.isArray(list) ? list : []);
        cache = set;
        return set;
      })
      .catch(() => new Set<string>())
      .finally(() => {
        inflight = null;
      });
  }
  return inflight;
}

/** 收藏切换后同步更新前端缓存并广播给所有已挂载卡片与侧栏计数 */
export function setFavoriteCached(guid: string, favorited: boolean) {
  if (!guid) return;
  if (cache) {
    if (favorited) cache.add(guid);
    else cache.delete(guid);
  }
  listeners.forEach((fn) => fn(guid, favorited));
  internalMutation = true;
  if (typeof window !== "undefined") {
    window.dispatchEvent(
      new CustomEvent("anibox-favorites-changed", { detail: { guid, favorited } }),
    );
  }
  queueMicrotask(() => {
    internalMutation = false;
  });
}

/** 强制失效（登录切换账号/外部清空收藏时调用） */
export function invalidateFavoritesCache() {
  cache = null;
  inflight = null;
}
