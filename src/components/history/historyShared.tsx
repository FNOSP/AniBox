/* 观影记录页共享类型、常量、格式化函数与星标组件 */
import { ALLOW_THIRD_PARTY_SOURCES } from "../../lib/storeEdition";
import type { HistoryHeatDay } from "../../lib/watchStats";

export type { HistoryHeatDay };

/** 一条作品播放记录（详情浮层「播放记录」用；Rust aggregate_by_series 产出） */
export type HistorySession = {
  playedAt?: number;
  episode?: string;
  progress?: number;
};

/** get_watch_history 返回的统一条目（camelCase；Rust history.rs 组装）—— [lc-1616] 作品级 */
export type HistoryItem = {
  guid: string;
  title: string;
  episode?: string;
  episodeCount?: number;
  poster?: string;
  tmdbId?: string;
  bgmId?: string;
  type?: string;
  playedAt?: number;
  source?: string;
  sourceName?: string;
  parentGuid?: string;
  seriesGuid?: string;
  progress?: number;
  durationMs?: number;
  finished?: boolean;
  sessions?: HistorySession[];
  myRating?: number;
  myReview?: string;
};

export type HistoryResp = {
  items?: HistoryItem[];
  fnosOk?: boolean;
  fnosError?: string;
  heat?: HistoryHeatDay[];
};

export type Filter = "全部" | "电影" | "剧集" | "在线源";

export const FILTERS: Filter[] = ALLOW_THIRD_PARTY_SOURCES
  ? ["全部", "电影", "剧集", "在线源"]
  : ["全部", "电影", "剧集"];

export type ViewMode = "grid" | "list" | "timeline";
export const VIEW_KEY = "fntv-history-view";
export const TOGGLE_WBRS_KEY = "fntv-history-show-webrs";
export const TOGGLE_PERSONAL_KEY = "fntv-history-show-personal";

export function readToggle(key: string, def = true): boolean {
  try {
    const v = localStorage.getItem(key);
    if (v === "0") return false;
    if (v === "1") return true;
  } catch {
    /* 隐私模式：回落默认 */
  }
  return def;
}

export function readView(): ViewMode {
  try {
    const v = localStorage.getItem(VIEW_KEY);
    if (v === "grid" || v === "list" || v === "timeline") return v;
  } catch {
    /* 静默回落 */
  }
  return "grid";
}

export type TimeBucket = "今天" | "昨天" | "本周" | "更早";
export const BUCKET_ORDER: TimeBucket[] = ["今天", "昨天", "本周", "更早"];

export function bucketOf(ts?: number): TimeBucket {
  if (!ts || ts <= 0) return "更早";
  const d = new Date(ts);
  d.setHours(0, 0, 0, 0);
  const today = new Date();
  today.setHours(0, 0, 0, 0);
  const days = Math.round((today.getTime() - d.getTime()) / 86400000);
  if (days <= 0) return "今天";
  if (days === 1) return "昨天";
  if (days < 7) return "本周";
  return "更早";
}

export function catOf(it: HistoryItem): Exclude<Filter, "全部"> {
  if (it.source === "webrs") return "在线源";
  return it.type === "Movie" ? "电影" : "剧集";
}

export function fmtAgo(ts?: number): string {
  if (!ts || ts <= 0) return "未记录时间";
  const mins = Math.floor((Date.now() - ts) / 60000);
  if (mins < 1) return "刚刚";
  if (mins < 60) return `${mins} 分钟前`;
  const hrs = Math.floor(mins / 60);
  if (hrs < 24) return `${hrs} 小时前`;
  const days = Math.floor(hrs / 24);
  if (days < 30) return `${days} 天前`;
  const months = Math.floor(days / 30);
  if (months < 12) return `${months} 个月前`;
  return `${Math.floor(months / 12)} 年前`;
}

export function fmtAbs(ts?: number): string {
  if (!ts || ts <= 0) return "未记录时间";
  const d = new Date(ts);
  const p = (n: number) => (n < 10 ? `0${n}` : `${n}`);
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
}

const ART_PALETTE = [
  "#3a2a1a,#120c08", "#3a1a2a,#140810", "#1a2a3a,#081018",
  "#2a1a3a,#100818", "#2a2a1a,#101008", "#10283a,#04101c",
  "#2a2410,#100c04", "#3a2010,#140a04", "#3a1010,#140404",
  "#1a2a2a,#080810", "#2a1a1a,#100808", "#102a2a,#04100c",
];

export function artForName(name: string): string {
  let h = 0;
  for (let i = 0; i < name.length; i++) h = ((h << 5) - h + name.charCodeAt(i)) | 0;
  const [a, b] = ART_PALETTE[Math.abs(h) % ART_PALETTE.length].split(",");
  return `linear-gradient(145deg, ${a}, ${b})`;
}

export const STAR_PATH =
  "M12 17.27L18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z";

export function Stars({ value, size = 13 }: { value: number; size?: number }) {
  return (
    <span className="hist-stars" style={{ ["--hist-star" as string]: `${size}px` }}>
      {[1, 2, 3, 4, 5].map((i) => (
        <svg key={i} viewBox="0 0 24 24" className={i <= value ? "on" : "off"}>
          <path d={STAR_PATH} />
        </svg>
      ))}
    </span>
  );
}
