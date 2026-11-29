/* 媒体库盲盒抽卡纯函数模块：
   负责从用户媒体库（Movie / TV）中筛选未看条目、按评分/收藏评定稀有度、
   并做会话级防重复随机抽取 5 张盲盒卡。 */
import type { MediaItem } from "../types";

export type BlindBoxRarity = "common" | "rare" | "holo" | "ultra" | "secret";

export type BlindBoxFoilVariant = {
  key: "reverse" | "prism";
  label: string;
};

export type BlindBoxCardEntry = {
  item: MediaItem;
  rarity: BlindBoxRarity;
  rarityRank: number;
  rarityMark: string;
  rarityLabel: string;
  watched: boolean;
  mediaKind: "movie" | "tv";
  year: string;
  rating: number | null;
  metaLine: string;
  foilVariant: BlindBoxFoilVariant | null;
};

export type BlindBoxPackRoll = {
  entries: BlindBoxCardEntry[];
  isGodPack: boolean;
  maxRank: number;
  topRarity: BlindBoxRarity;
  unwatchedPoolSize: number;
  totalPoolSize: number;
};

export type BlindBoxFilterMode = "unwatched" | "all";

const FOIL_VARIANTS: BlindBoxFoilVariant[] = [
  { key: "reverse", label: "逆闪典藏" },
  { key: "prism", label: "棱镜星尘" },
];

export const RARITY_RANK_MAP: Record<
  BlindBoxRarity,
  { rank: number; mark: string; label: string; autoFlip: boolean }
> = {
  common: { rank: 1, mark: "◆", label: "COMMON", autoFlip: false },
  rare: { rank: 2, mark: "◆◆", label: "RARE", autoFlip: false },
  holo: { rank: 3, mark: "◆◆◆", label: "HOLO RARE", autoFlip: false },
  ultra: { rank: 4, mark: "★★★", label: "ULTRA RARE", autoFlip: false },
  secret: { rank: 5, mark: "✦✦✦", label: "SECRET RARE", autoFlip: false },
};

/** 判定条目是否已看（飞牛服务端 watched 字段 ∪ 本地降级标记） */
export function isMediaWatched(item: MediaItem, watchedOverrides: Set<string>): boolean {
  if (typeof item.watched === "number" && item.watched > 0) return true;
  if (item.guid && watchedOverrides.has(item.guid)) return true;
  return false;
}

/** 归一化媒体类型：区分剧集与电影 */
export function resolveMediaKind(item: MediaItem): "movie" | "tv" {
  const t = String(item.type || "").toLowerCase();
  if (t === "tv" || t === "series" || t === "season" || t === "episode") return "tv";
  if (item.local_number_of_episodes || item.number_of_episodes || item.tv_title) return "tv";
  return "movie";
}

/** 提取 4 位年份 */
export function extractYear(item: MediaItem): string {
  const raw = item.release_date || item.air_date || "";
  const m = String(raw).match(/\d{4}/);
  return m ? m[0] : "";
}

/** 解析数值评分 */
export function parseRating(item: MediaItem): number | null {
  const n = Number(item.vote_average ?? item.series_rating);
  if (!Number.isFinite(n) || n <= 0) return null;
  return Math.round(n * 10) / 10;
}

/** 根据评分与收藏状态映射稀有度 */
export function computeItemRarity(item: MediaItem, watched: boolean): BlindBoxRarity {
  const rating = parseRating(item);
  const fav = Boolean(item.is_favorite && item.is_favorite > 0);
  if (rating !== null) {
    if (rating >= 8.7 || (fav && rating >= 8.3)) return "secret";
    if (rating >= 8.1 || (fav && rating >= 7.6)) return "ultra";
    if (rating >= 7.4) return "holo";
    if (rating >= 6.6) return "rare";
    return "common";
  }
  if (fav) return "holo";
  return watched ? "common" : "rare";
}

/** 拼接副标题信息行（年份 + 类型/集数） */
function buildMetaLine(item: MediaItem, kind: "movie" | "tv", year: string): string {
  const parts: string[] = [];
  if (year) parts.push(year);
  if (kind === "tv") {
    const eps = item.local_number_of_episodes ?? item.number_of_episodes;
    const seasons = item.local_number_of_seasons ?? item.number_of_seasons;
    if (eps && eps > 0) {
      parts.push(seasons && seasons > 1 ? `${seasons} 季 ${eps} 集` : `${eps} 集`);
    } else {
      parts.push("剧集");
    }
  } else {
    parts.push("电影");
  }
  return parts.join(" · ");
}

function shuffleInPlace<T>(arr: T[]): T[] {
  for (let i = arr.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1));
    [arr[i], arr[j]] = [arr[j], arr[i]];
  }
  return arr;
}

/** 从媒体库中随机抽取一包（最多 5 张）盲盒卡 */
export function drawBlindBoxPack(
  allItems: MediaItem[],
  watchedOverrides: Set<string>,
  options: {
    mode?: BlindBoxFilterMode;
    recentGuids?: Set<string>;
    packSize?: number;
  } = {},
): BlindBoxPackRoll {
  const mode = options.mode ?? "unwatched";
  const packSize = options.packSize ?? 5;
  const recentGuids = options.recentGuids ?? new Set<string>();

  // 过滤有效条目（去重 guid，确保有标题）
  const dedup = new Map<string, MediaItem>();
  for (const it of allItems) {
    if (!it?.guid || !it?.title) continue;
    if (!dedup.has(it.guid)) dedup.set(it.guid, it);
  }
  const pool = [...dedup.values()];
  const unwatchedPool = pool.filter((it) => !isMediaWatched(it, watchedOverrides));
  const watchedPool = pool.filter((it) => isMediaWatched(it, watchedOverrides));

  if (pool.length === 0) {
    return {
      entries: [],
      isGodPack: false,
      maxRank: 1,
      topRarity: "common",
      unwatchedPoolSize: 0,
      totalPoolSize: 0,
    };
  }

  // 主池选择：unwatched 模式优先从未看库抽，不足再用已看库补齐
  const primaryPool = mode === "unwatched" && unwatchedPool.length > 0 ? unwatchedPool : pool;
  const fallbackPool = mode === "unwatched" ? watchedPool : [];

  const freshPrimary = primaryPool.filter((it) => !recentGuids.has(it.guid));
  const usedPrimary = primaryPool.filter((it) => recentGuids.has(it.guid));

  // 尽量让剧集和电影均衡出现，尤其把未看剧集拉出来
  const pickBalanced = (candidates: MediaItem[], need: number, picked: MediaItem[]) => {
    if (need <= 0 || candidates.length === 0) return;
    const pickedGuids = new Set(picked.map((x) => x.guid));
    const avail = candidates.filter((x) => !pickedGuids.has(x.guid));
    if (avail.length === 0) return;

    const tvs = shuffleInPlace(avail.filter((x) => resolveMediaKind(x) === "tv"));
    const movies = shuffleInPlace(avail.filter((x) => resolveMediaKind(x) === "movie"));

    // 优先保证有图条目靠前，无海报条目垫后
    tvs.sort((a, b) => (b.poster ? 1 : 0) - (a.poster ? 1 : 0));
    movies.sort((a, b) => (b.poster ? 1 : 0) - (a.poster ? 1 : 0));

    // 从前部窗口随机抽，既优先有封面又不丧失随机性
    const takeOne = (bucket: MediaItem[]): MediaItem | undefined => {
      if (bucket.length === 0) return undefined;
      const withPosterCount = bucket.findIndex((x) => !x.poster);
      const windowSize = withPosterCount === -1 ? bucket.length : Math.max(1, withPosterCount);
      const idx = Math.floor(Math.random() * windowSize);
      return bucket.splice(idx, 1)[0];
    };

    // 交替抽取剧集与电影（稍微偏向剧集，符合“把没看过的剧集拉出来”）
    let preferTv = true;
    while (picked.length < packSize && (tvs.length > 0 || movies.length > 0)) {
      const next = preferTv ? (takeOne(tvs) ?? takeOne(movies)) : (takeOne(movies) ?? takeOne(tvs));
      if (!next) break;
      picked.push(next);
      preferTv = !preferTv;
    }
  };

  const chosen: MediaItem[] = [];
  pickBalanced(freshPrimary, packSize - chosen.length, chosen);
  if (chosen.length < packSize) {
    pickBalanced(usedPrimary, packSize - chosen.length, chosen);
  }
  if (chosen.length < packSize && fallbackPool.length > 0) {
    pickBalanced(fallbackPool, packSize - chosen.length, chosen);
  }

  const rawEntries: BlindBoxCardEntry[] = chosen.map((item) => {
    const watched = isMediaWatched(item, watchedOverrides);
    const mediaKind = resolveMediaKind(item);
    const year = extractYear(item);
    const rating = parseRating(item);
    const rarity = computeItemRarity(item, watched);
    const meta = RARITY_RANK_MAP[rarity];
    const foilChance = rarity === "secret" || rarity === "ultra" ? 0.55 : 0.22;
    const foilVariant =
      Math.random() < foilChance
        ? FOIL_VARIANTS[Math.floor(Math.random() * FOIL_VARIANTS.length)]
        : null;
    return {
      item,
      rarity,
      rarityRank: meta.rank,
      rarityMark: meta.mark,
      rarityLabel: meta.label,
      watched,
      mediaKind,
      year,
      rating,
      metaLine: buildMetaLine(item, mediaKind, year),
      foilVariant,
    };
  });

  // 让最高稀有度偏向中间位置（第 2~4 槽）更有戏剧感
  const sorted = [...rawEntries].sort((a, b) => a.rarityRank - b.rarityRank);
  const topCard = sorted.pop();
  shuffleInPlace(sorted);
  if (topCard) {
    const centerIdx = sorted.length >= 2 ? 1 + Math.floor(Math.random() * Math.min(3, sorted.length - 1)) : 0;
    sorted.splice(centerIdx, 0, topCard);
  }

  let maxRank = 1;
  let topRarity: BlindBoxRarity = "common";
  let highCount = 0;
  for (const e of sorted) {
    if (e.rarityRank > maxRank) {
      maxRank = e.rarityRank;
      topRarity = e.rarity;
    }
    if (e.rarityRank >= 3) highCount += 1;
  }

  const isGodPack = sorted.length >= 5 && highCount >= 4 && maxRank >= 4;

  return {
    entries: sorted,
    isGodPack,
    maxRank,
    topRarity,
    unwatchedPoolSize: unwatchedPool.length,
    totalPoolSize: pool.length,
  };
}
