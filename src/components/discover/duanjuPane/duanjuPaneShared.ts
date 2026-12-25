export type DuanjuDrama = {
  id: string;
  source?: string;
  sourceId?: string;
  title: string;
  description?: string;
  cover?: string;
  episodes?: number;
  category?: string;
  vip?: boolean | null;
  heat?: string;
  views?: string;
  score?: string;
  tags?: string[];
  releaseStatus?: string;
  badge?: string;
  [k: string]: unknown;
};

export type DuanjuChapter = {
  id: string;
  title?: string;
  videoUrl?: string;
  currentEpisode?: unknown;
  mediaSize?: number;
  [k: string]: unknown;
};

export type CatalogResp = {
  items?: DuanjuDrama[];
  hasMore?: boolean;
  page?: number;
  warning?: string;
  localSearch?: boolean;
  /** [lc-2234] 仅 `duanju_cached` 返回：缓存是否在 15 分钟有效期内 */
  fresh?: boolean;
};

export type DetailResp = { drama?: DuanjuDrama; chapters?: DuanjuChapter[]; warning?: string };

/** [lc-2299] 榜单定义（核心 `rankingBoards` 回传）。 */
export type DjBoard = { id: string; name: string; source?: string; description?: string };

/** [lc-2299] 榜单条目：rank 名次 + drama + metric。 */
export type DjRankItem = { rank: number; drama: DuanjuDrama; metric?: string };

/** [lc-2123] 短剧独立观看记录（存 app_data/duanju-history.json）。 */
export type DjHistory = {
  drama: { id: string; title: string; cover?: string; source?: string; episodes?: number };
  index: number;
  pos: number;
  dur: number;
  at: number;
};

/** [lc-2180] 站源能力（duanju_init 回传的 sources 列表）。 */
export type DjSource = {
  id: string;
  name: string;
  available?: boolean;
  adult?: boolean;
  [k: string]: unknown;
};

export type SrcHealth = Record<string, { fail: number; at: number }>;

export type SortMode = "default" | "score" | "heat" | "views" | "episodes";

export type FavDrama = {
  id: string;
  title: string;
  cover?: string;
  source?: string;
  episodes?: number;
  category?: string;
  vip?: boolean | null;
  score?: string;
  heat?: string;
  views?: string;
  releaseStatus?: string;
  tags?: string[];
};

export const EXCLUDED_DUANJU_IDS = new Set([
  "huangguoai",
  "yeguo",
  "heitao",
  "missav",
  "sorani",
]);

export const FALLBACK_SOURCES: DjSource[] = [
  { id: "hongguo", name: "红果", adult: false },
  { id: "beabox", name: "笔盒", adult: true },
  { id: "dsd", name: "帝果", adult: true },
  { id: "hanime1", name: "Hanime1", adult: true },
  { id: "huangguo-video", name: "黄果视频", adult: true },
  { id: "huangju", name: "剧果", adult: true },
  { id: "jinguoduanju", name: "禁果短剧", adult: true },
];

export const SRC_CACHE_KEY = "anibox-dj-sources-v1";
export const SRC_HEALTH_KEY = "anibox-dj-src-health-v1";
export const FAV_KEY = "anibox.duanju.favs";
export const HEALTH_TTL = 30 * 60 * 1000;
export const EP_GROUP = 30;
export const PAGE_SIZE = 50;

export const SORTS: { id: SortMode; label: string }[] = [
  { id: "default", label: "默认" },
  { id: "score", label: "评分" },
  { id: "heat", label: "热度" },
  { id: "views", label: "播放量" },
  { id: "episodes", label: "集数" },
];

export function readSrcCache(): DjSource[] | null {
  try {
    const v = JSON.parse(localStorage.getItem(SRC_CACHE_KEY) || "null");
    if (!Array.isArray(v)) return null;
    const list = (v as DjSource[]).filter(
      (s) => s && typeof s.id === "string" && !EXCLUDED_DUANJU_IDS.has(s.id),
    );
    return list.length ? list : null;
  } catch {
    return null;
  }
}

export function readHealth(): SrcHealth {
  try {
    const v = JSON.parse(localStorage.getItem(SRC_HEALTH_KEY) || "{}");
    return v && typeof v === "object" ? (v as SrcHealth) : {};
  } catch {
    return {};
  }
}

export function writeHealth(h: SrcHealth) {
  try {
    localStorage.setItem(SRC_HEALTH_KEY, JSON.stringify(h));
  } catch {
    /* 隐私模式：本次会话内仍生效 */
  }
}

export function isHidden(h: SrcHealth, id: string): boolean {
  return (h[id]?.fail || 0) > 0;
}

export function numOf(v: unknown): number {
  const n = Number(String(v ?? "").replace(/[^\d.]/g, ""));
  return Number.isFinite(n) ? n : 0;
}

export function compactNum(v: unknown): string {
  const n = numOf(v);
  if (n >= 1e8) return `${(n / 1e8).toFixed(1)}亿`;
  if (n >= 1e4) return `${(n / 1e4).toFixed(1)}万`;
  return n > 0 ? String(n) : "";
}

export function fmtTime(secs: number): string {
  const s = Math.max(0, Math.floor(secs));
  const m = Math.floor(s / 60);
  return `${m}:${String(s % 60).padStart(2, "0")}`;
}

export function sortItems(list: DuanjuDrama[], mode: SortMode): DuanjuDrama[] {
  if (mode === "default") return list;
  const key = (d: DuanjuDrama): number => {
    switch (mode) {
      case "score":
        return numOf(d.score);
      case "heat":
        return numOf(d.heat);
      case "views":
        return numOf(d.views);
      case "episodes":
        return numOf(d.episodes);
      default:
        return 0;
    }
  };
  return list
    .map((d, i) => ({ d, i, k: key(d) }))
    .sort((a, b) => b.k - a.k || a.i - b.i)
    .map((x) => x.d);
}

export function readFavs(): FavDrama[] {
  try {
    const v = JSON.parse(localStorage.getItem(FAV_KEY) || "[]");
    return Array.isArray(v) ? v.filter((x) => x && typeof x.id === "string") : [];
  } catch {
    return [];
  }
}
