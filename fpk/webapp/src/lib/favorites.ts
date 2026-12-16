/* Web 端跨页面/跨卡片收藏状态实时同步（与桌面端 src/lib/favorites.ts 同构）。 */

type FavListener = (guid: string, favorited: boolean) => void;
const listeners = new Set<FavListener>();
let internalMutation = false;

if (typeof window !== "undefined") {
  window.addEventListener("anibox-favorites-changed", (ev: Event) => {
    if (internalMutation) return;
    const detail = (ev as CustomEvent<{ guid?: string; favorited?: boolean }>).detail;
    if (detail?.guid && typeof detail.favorited === "boolean") {
      listeners.forEach((fn) => fn(detail.guid!, detail.favorited!));
    }
  });
}

export function subscribeFavoriteChange(fn: FavListener): () => void {
  listeners.add(fn);
  return () => {
    listeners.delete(fn);
  };
}

export function setFavoriteCached(guid: string, favorited: boolean) {
  if (!guid) return;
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
