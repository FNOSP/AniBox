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
  lastEpTitle?: string;
  lastPositionSec?: number;
  lastDurationSec?: number;
  updatedAt?: number;
  [k: string]: unknown;
}

export interface WebDirectPlayEpisode {
  guid: string;
  vid: string;
  title: string;
  episodeNumber: number;
  streamUrl: string;
  /** 明确区分 HLS (.m3u8) 与直链文件 (.mp4/.flv)；缺省时按 URL 后缀推断 */
  streamKind?: "hls" | "direct";
  prewarmUrl?: string;
  duration?: number;
  /** 在线源懒解析字段：切集时若 streamUrl 为空，自动调用 webrs_resolve 获取同源代理流 */
  webrsRuleName?: string;
  webrsEpisodeUrl?: string;
}

export interface WebDirectPlaySession {
  seriesId: string;
  seriesTitle: string;
  episodes: WebDirectPlayEpisode[];
  initialIndex: number;
  startPositionSec?: number;
  /** 区分红果短剧与在线源（webrs），避免互相写入历史记录 */
  sourceKind?: "hongguo" | "webrs";
  ruleName?: string;
  poster?: string;
  returnView?: "discover" | "detail";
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

export function formatDuanjuClock(sec?: number): string {
  if (!sec || !Number.isFinite(sec) || sec <= 0) return "";
  const total = Math.floor(sec);
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  const pad = (n: number) => (n < 10 ? `0${n}` : `${n}`);
  return h > 0 ? `${h}:${pad(m)}:${pad(s)}` : `${pad(m)}:${pad(s)}`;
}

export function formatDuanjuAgo(ts?: number): string {
  if (!ts || ts <= 0) return "";
  const diff = Math.max(0, Date.now() - ts);
  const mins = Math.floor(diff / 60000);
  if (mins < 1) return "刚刚";
  if (mins < 60) return `${mins}分钟前`;
  const hrs = Math.floor(mins / 60);
  if (hrs < 24) return `${hrs}小时前`;
  const days = Math.floor(hrs / 24);
  if (days === 1) return "昨天";
  if (days < 30) return `${days}天前`;
  return `${Math.floor(days / 30)}个月前`;
}

export function duanjuDayBucket(ts?: number): "今天" | "昨天" | "更早" {
  if (!ts || ts <= 0) return "更早";
  const d = new Date();
  d.setHours(0, 0, 0, 0);
  const today = d.getTime();
  if (ts >= today) return "今天";
  if (ts >= today - 86400000) return "昨天";
  return "更早";
}
