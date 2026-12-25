// components/discover/hongguo/storage.ts —— 红果短剧本地收藏与观看记录持久化。
import type { StoredHongguoDrama } from "./types";

const FAV_KEY = "anibox.web.hongguo.favs.v1";
const RECENT_KEY = "anibox.web.hongguo.recents.v1";
const MAX_RECENTS = 40;

export function loadHongguoFavs(): StoredHongguoDrama[] {
  try {
    const arr = JSON.parse(localStorage.getItem(FAV_KEY) || "[]");
    return Array.isArray(arr) ? arr.filter((x) => x && typeof x.series_id === "string") : [];
  } catch {
    return [];
  }
}

export function saveHongguoFavs(list: StoredHongguoDrama[]): void {
  try {
    localStorage.setItem(FAV_KEY, JSON.stringify(list));
  } catch {
    /* ignore */
  }
}

export function loadHongguoRecents(): StoredHongguoDrama[] {
  try {
    const arr = JSON.parse(localStorage.getItem(RECENT_KEY) || "[]");
    return Array.isArray(arr) ? arr.filter((x) => x && typeof x.series_id === "string") : [];
  } catch {
    return [];
  }
}

export function pushHongguoRecent(item: StoredHongguoDrama): StoredHongguoDrama[] {
  const prev = loadHongguoRecents();
  const next: StoredHongguoDrama[] = [
    { ...item, updatedAt: Date.now() },
    ...prev.filter((x) => x.series_id !== item.series_id),
  ].slice(0, MAX_RECENTS);
  try {
    localStorage.setItem(RECENT_KEY, JSON.stringify(next));
  } catch {
    /* ignore */
  }
  return next;
}
