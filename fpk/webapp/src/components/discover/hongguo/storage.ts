// components/discover/hongguo/storage.ts —— 红果短剧本地收藏与观看历史持久化（含精确集数与断点时间）。
import type { StoredHongguoDrama } from "./types";

const FAV_KEY = "anibox.web.hongguo.favs.v1";
const RECENT_KEY = "anibox.web.hongguo.recents.v1";
const MAX_RECENTS = 60;

function emitChanged(): void {
  try {
    window.dispatchEvent(new Event("anibox:hongguo-history-changed"));
  } catch {
    /* ignore */
  }
}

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

function writeRecents(list: StoredHongguoDrama[]): StoredHongguoDrama[] {
  const trimmed = list.slice(0, MAX_RECENTS);
  try {
    localStorage.setItem(RECENT_KEY, JSON.stringify(trimmed));
  } catch {
    /* ignore */
  }
  emitChanged();
  return trimmed;
}

export function pushHongguoRecent(item: StoredHongguoDrama): StoredHongguoDrama[] {
  const prev = loadHongguoRecents();
  const existing = prev.find((x) => x.series_id === item.series_id);
  const sameEp = existing?.lastEpIndex === item.lastEpIndex;
  const merged: StoredHongguoDrama = {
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

export function updateHongguoRecentEpisode(
  seriesId: string,
  epIndex: number,
  epTitle?: string,
): StoredHongguoDrama[] {
  const prev = loadHongguoRecents();
  const hit = prev.find((x) => x.series_id === seriesId);
  if (!hit) return prev;
  const updated: StoredHongguoDrama = {
    ...hit,
    lastEpIndex: epIndex,
    lastEpTitle: epTitle || `第 ${epIndex + 1} 集`,
    lastPositionSec: 0,
    lastDurationSec: 0,
    updatedAt: Date.now(),
  };
  return writeRecents([updated, ...prev.filter((x) => x.series_id !== seriesId)]);
}

export function updateHongguoRecentProgress(
  seriesId: string,
  epIndex: number,
  epTitle: string,
  positionSec: number,
  durationSec: number,
): StoredHongguoDrama[] {
  const prev = loadHongguoRecents();
  const hit = prev.find((x) => x.series_id === seriesId);
  if (!hit) return prev;
  const updated: StoredHongguoDrama = {
    ...hit,
    lastEpIndex: epIndex,
    lastEpTitle: epTitle || hit.lastEpTitle || `第 ${epIndex + 1} 集`,
    lastPositionSec: Number.isFinite(positionSec) && positionSec >= 0 ? positionSec : hit.lastPositionSec ?? 0,
    lastDurationSec: Number.isFinite(durationSec) && durationSec > 0 ? durationSec : hit.lastDurationSec ?? 0,
    updatedAt: Date.now(),
  };
  return writeRecents([updated, ...prev.filter((x) => x.series_id !== seriesId)]);
}

export function removeHongguoRecent(seriesId: string): StoredHongguoDrama[] {
  return writeRecents(loadHongguoRecents().filter((x) => x.series_id !== seriesId));
}

export function clearHongguoRecents(): StoredHongguoDrama[] {
  return writeRecents([]);
}
