// components/discover/hongguo/types.ts —— 红果短剧发现页共用类型与辅助函数。
import type { HongguoDramaItem, HongguoEpisodeItem } from "../../../lib/builtinDuanjuApi";

export type HongguoFeedMode = "recommend" | "hot" | "new" | "latest" | "browse" | "fav" | "recent";
export type HongguoGenre = "short_play" | "comic_series" | "ai_series";

export interface StoredHongguoDrama {
  series_id: string;
  title: string;
  cover?: string;
  category?: string;
  episode_count?: number;
  score?: string;
  lastEpIndex?: number;
  updatedAt?: number;
  [k: string]: unknown;
}

export interface WebDirectPlayEpisode {
  guid: string;
  vid: string;
  title: string;
  episodeNumber: number;
  streamUrl: string;
  prewarmUrl?: string;
  duration?: number;
}

export interface WebDirectPlaySession {
  seriesId: string;
  seriesTitle: string;
  episodes: WebDirectPlayEpisode[];
  initialIndex: number;
}

export function pickDramaCover(it: HongguoDramaItem | StoredHongguoDrama): string {
  const raw =
    (it as HongguoDramaItem).cover ||
    (it as HongguoDramaItem).thumb ||
    String((it as Record<string, unknown>).thumb_url || "") ||
    String((it as Record<string, unknown>).poster || "");
  return raw.trim();
}

export function pickDramaEpisodesCount(it: HongguoDramaItem | StoredHongguoDrama): number {
  const n = Number(
    (it as HongguoDramaItem).episode_count ??
      (it as HongguoDramaItem).total_episodes ??
      (it as Record<string, unknown>).serial_count ??
      0,
  );
  return Number.isFinite(n) && n > 0 ? Math.trunc(n) : 0;
}

export function pickDramaIntro(it: HongguoDramaItem): string {
  return String(it.intro || it.abstract || (it as Record<string, unknown>).desc || "").trim();
}

export function pickDramaTags(it: HongguoDramaItem): string[] {
  const raw = it.tags;
  if (Array.isArray(raw)) {
    return raw.map((x) => String(x || "").trim()).filter(Boolean);
  }
  const cat = String(it.category || "").trim();
  return cat ? cat.split(/[,，/\s]+/).filter(Boolean) : [];
}

export function formatEpisodeLabel(ep: HongguoEpisodeItem, idx: number): string {
  const epNo = ep.index > 0 ? ep.index : idx + 1;
  const t = String(ep.title || "").trim();
  if (!t || /^第?\s*\d+\s*集?$/.test(t)) return `第 ${epNo} 集`;
  return t;
}
