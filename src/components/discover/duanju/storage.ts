// components/discover/duanju/storage.ts —— 桌面端 NAS 短剧本地收藏与观看历史持久化。
import type { StoredNasDuanju } from "./types";

const FAV_KEY = "anibox.desktop.nas.duanju.favs.v1";
const RECENT_KEY = "anibox.desktop.nas.duanju.recents.v1";
const MAX_RECENTS = 60;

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

function writeRecents(list: StoredNasDuanju[]): StoredNasDuanju[] {
  const trimmed = list.slice(0, MAX_RECENTS);
  try {
    localStorage.setItem(RECENT_KEY, JSON.stringify(trimmed));
  } catch {
    /* ignore */
  }
  return trimmed;
}

export function pushDuanjuRecent(item: StoredNasDuanju): StoredNasDuanju[] {
  const prev = loadDuanjuRecents();
  const existing = prev.find((x) => x.series_id === item.series_id);
  const sameEp = existing?.lastEpIndex === item.lastEpIndex;
  const merged: StoredNasDuanju = {
    ...existing,
    ...item,
    cover: item.cover || existing?.cover,
    lastEpTitle: item.lastEpTitle || (typeof item.lastEpIndex === "number" ? `第 ${item.lastEpIndex + 1} 集` : existing?.lastEpTitle),
    lastPositionSec:
      typeof item.lastPositionSec === "number" && item.lastPositionSec > 1
        ? item.lastPositionSec
        : sameEp
          ? existing?.lastPositionSec
          : 0,
    lastDurationSec:
      typeof item.lastDurationSec === "number" && item.lastDurationSec > 1
        ? item.lastDurationSec
        : sameEp
          ? existing?.lastDurationSec
          : 0,
    updatedAt: Date.now(),
  };
  return writeRecents([merged, ...prev.filter((x) => x.series_id !== item.series_id)]);
}

export function updateDuanjuRecentEpisode(
  seriesId: string,
  epIndex: number,
  epTitle?: string,
): StoredNasDuanju[] {
  const prev = loadDuanjuRecents();
  const hit = prev.find((x) => x.series_id === seriesId);
  if (!hit) return prev;
  const updated: StoredNasDuanju = {
    ...hit,
    lastEpIndex: epIndex,
    lastEpTitle: epTitle || `第 ${epIndex + 1} 集`,
    lastPositionSec: 0,
    lastDurationSec: 0,
    updatedAt: Date.now(),
  };
  return writeRecents([updated, ...prev.filter((x) => x.series_id !== seriesId)]);
}

export function removeDuanjuRecent(seriesId: string): StoredNasDuanju[] {
  return writeRecents(loadDuanjuRecents().filter((x) => x.series_id !== seriesId));
}

export function clearDuanjuRecents(): StoredNasDuanju[] {
  return writeRecents([]);
}
