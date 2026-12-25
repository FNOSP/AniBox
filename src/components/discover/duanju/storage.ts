// components/discover/duanju/storage.ts —— 桌面端 NAS 短剧本地收藏与观看历史持久化。
import type { StoredNasDuanju } from "./types";

const FAV_KEY = "anibox.desktop.nas.duanju.favs.v1";
const RECENT_KEY = "anibox.desktop.nas.duanju.recents.v1";
const MAX_RECENTS = 40;

export function loadDuanjuFavs(): StoredNasDuanju[] {
  try {
    const arr = JSON.parse(localStorage.getItem(FAV_KEY) || "[]");
    return Array.isArray(arr) ? arr.filter((x) => x && typeof x.series_id === "string") : [];
  } catch {
    return [];
  }
}

export function saveDuanjuFavs(list: StoredNasDuanju[]): void {
  try {
    localStorage.setItem(FAV_KEY, JSON.stringify(list));
  } catch {
    /* ignore */
  }
}

export function loadDuanjuRecents(): StoredNasDuanju[] {
  try {
    const arr = JSON.parse(localStorage.getItem(RECENT_KEY) || "[]");
    return Array.isArray(arr) ? arr.filter((x) => x && typeof x.series_id === "string") : [];
  } catch {
    return [];
  }
}

export function pushDuanjuRecent(item: StoredNasDuanju): StoredNasDuanju[] {
  const prev = loadDuanjuRecents();
  const next: StoredNasDuanju[] = [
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

export function updateDuanjuRecentEpisode(seriesId: string, epIndex: number): StoredNasDuanju[] {
  const prev = loadDuanjuRecents();
  const next = prev.map((it) =>
    it.series_id === seriesId ? { ...it, lastEpIndex: epIndex, updatedAt: Date.now() } : it,
  );
  try {
    localStorage.setItem(RECENT_KEY, JSON.stringify(next));
  } catch {
    /* ignore */
  }
  return next;
}
