// components/discover/duanju/types.ts —— 桌面端 NAS 红果短剧数据模型与辅助函数。

export type DuanjuFeedMode = "recommend" | "hot" | "new" | "latest" | "browse" | "fav" | "recent";
export type DuanjuGenre = "short_play" | "comic_series" | "ai_series";

export interface NasDuanjuStatusResp {
  status: "unpaired" | "disabled" | "initializing" | "ready" | "error";
  message: string;
  nasUrl: string;
  version: string;
  updating: boolean;
  updatePhase: string;
  ffmpegAvailable: boolean;
}

export interface NasDuanjuDramaItem {
  series_id: string;
  title: string;
  cover?: string;
  thumb?: string;
  intro?: string;
  abstract?: string;
  category?: string;
  tags?: string[];
  score?: string | number;
  heat?: string | number;
  episode_count?: number;
  total_episodes?: number;
  status?: string;
  copyright?: string;
  [k: string]: unknown;
}

export interface NasDuanjuEpisodeItem {
  index: number;
  vid: string;
  title?: string;
  duration?: number;
  [k: string]: unknown;
}

export interface NasDuanjuEpisodesResp {
  series_id?: string;
  meta?: {
    series_id?: string;
    title?: string;
    cover?: string;
    intro?: string;
    abstract?: string;
    tags?: string[];
    category?: string;
    copyright?: string;
    episode_count?: number;
    score?: string | number;
    status?: string;
    [k: string]: unknown;
  };
  episodes?: NasDuanjuEpisodeItem[];
  [k: string]: unknown;
}

export interface NasDuanjuFilterRow {
  key: string;
  name: string;
  options: { value: string; label: string }[];
}

export interface NasDuanjuSeasonLink {
  series_id: string;
  title: string;
  cover?: string;
  episode_count?: number;
  copyright?: string;
}

export interface StoredNasDuanju {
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

export function pickCover(it: NasDuanjuDramaItem | StoredNasDuanju): string {
  return String(
    it.cover ||
      (it as NasDuanjuDramaItem).thumb ||
      (it as Record<string, unknown>).thumb_url ||
      (it as Record<string, unknown>).poster ||
      "",
  ).trim();
}

export function pickEpisodeCount(it: NasDuanjuDramaItem | StoredNasDuanju): number {
  const n = Number(
    it.episode_count ??
      (it as NasDuanjuDramaItem).total_episodes ??
      (it as Record<string, unknown>).serial_count ??
      0,
  );
  return Number.isFinite(n) && n > 0 ? Math.trunc(n) : 0;
}

export function pickIntro(it: NasDuanjuDramaItem): string {
  return String(it.intro || it.abstract || (it as Record<string, unknown>).desc || "").trim();
}

export function pickTags(it: NasDuanjuDramaItem): string[] {
  if (Array.isArray(it.tags)) {
    return it.tags.map((x) => String(x || "").trim()).filter(Boolean);
  }
  const cat = String(it.category || "").trim();
  return cat ? cat.split(/[,，/\s]+/).filter(Boolean) : [];
}

export function formatEpTitle(ep: NasDuanjuEpisodeItem, idx: number): string {
  const no = ep.index > 0 ? ep.index : idx + 1;
  const t = String(ep.title || "").trim();
  if (!t || /^第?\s*\d+\s*集?$/.test(t)) return `第 ${no} 集`;
  return t;
}
