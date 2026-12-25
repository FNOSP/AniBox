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
/** 按 guid 索引的精准订阅表：O(1) 派发，替代原先遍历 600+ 张卡片的扁平 Set */
const listenersByGuid = new Map<string, Set<FavListener>>();
/** 全局订阅者（不指定 guid，如 DetailView 监听整季所有单集变化） */
const globalListeners = new Set<FavListener>();

function emitFavoriteListeners(guid: string, favorited: boolean) {
  const targeted = listenersByGuid.get(guid);
  if (targeted) {
    targeted.forEach((fn) => fn(guid, favorited));
  }
  globalListeners.forEach((fn) => fn(guid, favorited));
}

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
      emitFavoriteListeners(detail.guid, detail.favorited);
      return;
    }
    cache = null;
    inflight = null;
  });
}

/** 订阅跨页面/跨卡片的收藏状态实时同步。
 *  传 `guids`（单个或数组）时仅在目标 guid 变更时 O(1) 触发；省略则全局订阅。 */
export function subscribeFavoriteChange(
  fn: FavListener,
  guids?: string | string[],
): () => void {
  if (!guids) {
    globalListeners.add(fn);
    return () => {
      globalListeners.delete(fn);
    };
  }
  const list = (Array.isArray(guids) ? guids : [guids]).filter(Boolean);
  for (const g of list) {
    let set = listenersByGuid.get(g);
    if (!set) {
      set = new Set();
      listenersByGuid.set(g, set);
    }
    set.add(fn);
  }
  return () => {
    for (const g of list) {
      const set = listenersByGuid.get(g);
      if (!set) continue;
      set.delete(fn);
      if (set.size === 0) listenersByGuid.delete(g);
    }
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
  emitFavoriteListeners(guid, favorited);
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
