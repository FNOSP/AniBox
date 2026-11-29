/* 媒体库 + 热门榜单盲盒抽卡纯函数模块：
   支持三种抽取模式：
   - unwatched（片库未看）：优先从用户媒体库未看电影/剧集抽取，不足时用已看或热门榜单补齐
   - trending（热门新剧）：从发现页热门榜单中随机抽取「不在库」的剧集/电影
   - mixed（混合盲盒）：用户片库未看 + 不在库热门榜单混搭抽取 */
import { imgUrl, tmdbImg } from "./images";
import type { MediaItem, TmdbDiscoverItem } from "../types";

export type BlindBoxRarity = "common" | "rare" | "holo" | "ultra" | "secret";

export type BlindBoxFoilVariant = {
  key: "reverse" | "prism";
  label: string;
};

export type BlindBoxSource = "library" | "trending";

export type BlindBoxTrendingCandidate = {
  item: TmdbDiscoverItem;
  mediaType: "tv" | "movie";
};

export type BlindBoxCardEntry = {
  /** 全局唯一键（lib:<guid> 或 tmdb:<mt>:<id>），用于防重复 */
  key: string;
  source: BlindBoxSource;
  title: string;
  posterUrl: string;
  libraryItem?: MediaItem;
  discoverItem?: TmdbDiscoverItem;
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
  totalLibrarySize: number;
  trendingPoolSize: number;
};

export type BlindBoxFilterMode = "unwatched" | "trending" | "mixed";

const FOIL_VARIANTS: BlindBoxFoilVariant[] = [
  { key: "reverse", label: "逆闪典藏" },
  { key: "prism", label: "棱镜星尘" },
];

export const RARITY_RANK_MAP: Record<
  BlindBoxRarity,
  { rank: number; mark: string; label: string }
> = {
  common: { rank: 1, mark: "◆", label: "COMMON" },
  rare: { rank: 2, mark: "◆◆", label: "RARE" },
  holo: { rank: 3, mark: "◆◆◆", label: "HOLO RARE" },
  ultra: { rank: 4, mark: "★★★", label: "ULTRA RARE" },
  secret: { rank: 5, mark: "✦✦✦", label: "SECRET RARE" },
};

/** 判定库内条目是否已看（飞牛服务端 watched 字段 ∪ 本地降级标记） */
export function isMediaWatched(item: MediaItem, watchedOverrides: Set<string>): boolean {
  if (typeof item.watched === "number" && item.watched > 0) return true;
  if (item.guid && watchedOverrides.has(item.guid)) return true;
  return false;
}

export function resolveMediaKind(item: MediaItem): "movie" | "tv" {
  const t = String(item.type || "").toLowerCase();
  if (t === "tv" || t === "series" || t === "season" || t === "episode") return "tv";
  if (item.local_number_of_episodes || item.number_of_episodes || item.tv_title) return "tv";
  return "movie";
}

export function extractYear(item: MediaItem): string {
  const raw = item.release_date || item.air_date || "";
  const m = String(raw).match(/\d{4}/);
  return m ? m[0] : "";
}

export function parseRating(item: MediaItem): number | null {
  const n = Number(item.vote_average ?? item.series_rating);
  if (!Number.isFinite(n) || n <= 0) return null;
  return Math.round(n * 10) / 10;
}

function ratingToRarity(rating: number | null, fav: boolean, unwatchedBonus: boolean): BlindBoxRarity {
  if (rating !== null) {
    if (rating >= 8.6 || (fav && rating >= 8.2)) return "secret";
    if (rating >= 8.0 || (fav && rating >= 7.5)) return "ultra";
    if (rating >= 7.3) return "holo";
    if (rating >= 6.5) return "rare";
    return "common";
  }
  if (fav) return "holo";
  return unwatchedBonus ? "rare" : "common";
}

function buildLibraryMetaLine(item: MediaItem, kind: "movie" | "tv", year: string): string {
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

function buildTrendingMetaLine(it: TmdbDiscoverItem, kind: "movie" | "tv"): string {
  const parts: string[] = [];
  if (it.year) parts.push(String(it.year));
  if (Array.isArray(it.genres) && it.genres.length > 0) {
    parts.push(it.genres.slice(0, 2).join(" / "));
  } else {
    parts.push(kind === "tv" ? "热门剧集" : "热门电影");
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

function makeLibraryEntry(item: MediaItem, watchedOverrides: Set<string>): BlindBoxCardEntry {
  const watched = isMediaWatched(item, watchedOverrides);
  const mediaKind = resolveMediaKind(item);
  const year = extractYear(item);
  const rating = parseRating(item);
  const fav = Boolean(item.is_favorite && item.is_favorite > 0);
  const rarity = ratingToRarity(rating, fav, !watched);
  const meta = RARITY_RANK_MAP[rarity];
  const foilChance = rarity === "secret" || rarity === "ultra" ? 0.55 : 0.22;
  const foilVariant =
    Math.random() < foilChance
      ? FOIL_VARIANTS[Math.floor(Math.random() * FOIL_VARIANTS.length)]
      : null;

  return {
    key: `lib:${item.guid}`,
    source: "library",
    title: item.title,
    posterUrl: imgUrl(item.poster || item.series_poster || ""),
    libraryItem: item,
    rarity,
    rarityRank: meta.rank,
    rarityMark: meta.mark,
    rarityLabel: meta.label,
    watched,
    mediaKind,
    year,
    rating,
    metaLine: buildLibraryMetaLine(item, mediaKind, year),
    foilVariant,
  };
}

function makeTrendingEntry(cand: BlindBoxTrendingCandidate): BlindBoxCardEntry {
  const { item, mediaType } = cand;
  const rating =
    typeof item.rating === "number" && Number.isFinite(item.rating) && item.rating > 0
      ? Math.round(item.rating * 10) / 10
      : null;
  const rarity = ratingToRarity(rating, false, true);
  const meta = RARITY_RANK_MAP[rarity];
  const foilChance = rarity === "secret" || rarity === "ultra" ? 0.55 : 0.26;
  const foilVariant =
    Math.random() < foilChance
      ? FOIL_VARIANTS[Math.floor(Math.random() * FOIL_VARIANTS.length)]
      : null;

  const posterPath = item.poster || item.backdropPath || "";
  const posterUrl = posterPath ? tmdbImg(posterPath, "w500") : "";

  return {
    key: `tmdb:${mediaType}:${item.tmdbId}`,
    source: "trending",
    title: item.title,
    posterUrl,
    discoverItem: item,
    rarity,
    rarityRank: meta.rank,
    rarityMark: meta.mark,
    rarityLabel: meta.label,
    watched: false,
    mediaKind: mediaType,
    year: item.year ? String(item.year) : "",
    rating,
    metaLine: buildTrendingMetaLine(item, mediaType),
    foilVariant,
  };
}

function pickFromLibraryPool(
  candidates: MediaItem[],
  need: number,
  pickedKeys: Set<string>,
  recentKeys: Set<string>,
): MediaItem[] {
  if (need <= 0 || candidates.length === 0) return [];
  const takeBalanced = (src: MediaItem[], limit: number, out: MediaItem[]) => {
    const avail = src.filter((x) => !pickedKeys.has(`lib:${x.guid}`));
    if (avail.length === 0) return;
    const tvs = shuffleInPlace(avail.filter((x) => resolveMediaKind(x) === "tv"));
    const movies = shuffleInPlace(avail.filter((x) => resolveMediaKind(x) === "movie"));
    tvs.sort((a, b) => (b.poster ? 1 : 0) - (a.poster ? 1 : 0));
    movies.sort((a, b) => (b.poster ? 1 : 0) - (a.poster ? 1 : 0));

    const takeOne = (bucket: MediaItem[]): MediaItem | undefined => {
      if (bucket.length === 0) return undefined;
      const noPosterIdx = bucket.findIndex((x) => !x.poster);
      const win = noPosterIdx === -1 ? bucket.length : Math.max(1, noPosterIdx);
      return bucket.splice(Math.floor(Math.random() * win), 1)[0];
    };

    let preferTv = true;
    while (out.length < limit && (tvs.length > 0 || movies.length > 0)) {
      const next = preferTv ? (takeOne(tvs) ?? takeOne(movies)) : (takeOne(movies) ?? takeOne(tvs));
      if (!next) break;
      pickedKeys.add(`lib:${next.guid}`);
      out.push(next);
      preferTv = !preferTv;
    }
  };

  const out: MediaItem[] = [];
  const fresh = candidates.filter((x) => !recentKeys.has(`lib:${x.guid}`));
  const used = candidates.filter((x) => recentKeys.has(`lib:${x.guid}`));
  takeBalanced(fresh, need, out);
  if (out.length < need) takeBalanced(used, need, out);
  return out;
}

function pickFromTrendingPool(
  candidates: BlindBoxTrendingCandidate[],
  need: number,
  pickedKeys: Set<string>,
  recentKeys: Set<string>,
): BlindBoxTrendingCandidate[] {
  if (need <= 0 || candidates.length === 0) return [];
  const take = (src: BlindBoxTrendingCandidate[], limit: number, out: BlindBoxTrendingCandidate[]) => {
    const avail = src.filter((c) => !pickedKeys.has(`tmdb:${c.mediaType}:${c.item.tmdbId}`));
    if (avail.length === 0) return;
    // 优先抽取热门剧集（其次热门电影）
    const tvs = shuffleInPlace(avail.filter((c) => c.mediaType === "tv"));
    const movies = shuffleInPlace(avail.filter((c) => c.mediaType === "movie"));
    const ordered = [...tvs, ...movies];
    for (const c of ordered) {
      if (out.length >= limit) break;
      pickedKeys.add(`tmdb:${c.mediaType}:${c.item.tmdbId}`);
      out.push(c);
    }
  };

  const out: BlindBoxTrendingCandidate[] = [];
  const fresh = candidates.filter((c) => !recentKeys.has(`tmdb:${c.mediaType}:${c.item.tmdbId}`));
  const used = candidates.filter((c) => recentKeys.has(`tmdb:${c.mediaType}:${c.item.tmdbId}`));
  take(fresh, need, out);
  if (out.length < need) take(used, need, out);
  return out;
}

/** 从片库与不在库热门榜单中随机抽取一包（最多 5 张）盲盒卡 */
export function drawBlindBoxPack(
  allLibraryItems: MediaItem[],
  trendingItems: BlindBoxTrendingCandidate[],
  watchedOverrides: Set<string>,
  options: {
    mode?: BlindBoxFilterMode;
    recentKeys?: Set<string>;
    packSize?: number;
  } = {},
): BlindBoxPackRoll {
  const mode = options.mode ?? "unwatched";
  const packSize = options.packSize ?? 5;
  const recentKeys = options.recentKeys ?? new Set<string>();

  const libDedup = new Map<string, MediaItem>();
  for (const it of allLibraryItems) {
    if (!it?.guid || !it?.title) continue;
    if (!libDedup.has(it.guid)) libDedup.set(it.guid, it);
  }
  const libPool = [...libDedup.values()];
  const unwatchedPool = libPool.filter((it) => !isMediaWatched(it, watchedOverrides));
  const watchedPool = libPool.filter((it) => isMediaWatched(it, watchedOverrides));

  const trendDedup = new Map<string, BlindBoxTrendingCandidate>();
  for (const c of trendingItems) {
    if (!c?.item?.tmdbId || !c?.item?.title) continue;
    const k = `${c.mediaType}:${c.item.tmdbId}`;
    if (!trendDedup.has(k)) trendDedup.set(k, c);
  }
  const trendPool = [...trendDedup.values()];

  const pickedKeys = new Set<string>();
  const rawEntries: BlindBoxCardEntry[] = [];

  if (mode === "trending") {
    const pickedT = pickFromTrendingPool(trendPool, packSize, pickedKeys, recentKeys);
    rawEntries.push(...pickedT.map(makeTrendingEntry));
    if (rawEntries.length < packSize) {
      const fill = pickFromLibraryPool(unwatchedPool, packSize - rawEntries.length, pickedKeys, recentKeys);
      rawEntries.push(...fill.map((x) => makeLibraryEntry(x, watchedOverrides)));
    }
  } else if (mode === "mixed") {
    // 混合盲盒：优先 3 张片库未看 + 2 张不在库热门榜单剧集，不足互补
    const libTarget = trendPool.length > 0 ? Math.min(3, packSize) : packSize;
    const pickedL = pickFromLibraryPool(unwatchedPool, libTarget, pickedKeys, recentKeys);
    rawEntries.push(...pickedL.map((x) => makeLibraryEntry(x, watchedOverrides)));

    const pickedT = pickFromTrendingPool(trendPool, packSize - rawEntries.length, pickedKeys, recentKeys);
    rawEntries.push(...pickedT.map(makeTrendingEntry));

    if (rawEntries.length < packSize) {
      const fillL = pickFromLibraryPool(libPool, packSize - rawEntries.length, pickedKeys, recentKeys);
      rawEntries.push(...fillL.map((x) => makeLibraryEntry(x, watchedOverrides)));
    }
  } else {
    // unwatched（默认）：优先片库未看 → 片库已看补齐 → 若片库为空则自动用热门榜单补齐
    const pickedUnwatched = pickFromLibraryPool(unwatchedPool, packSize, pickedKeys, recentKeys);
    rawEntries.push(...pickedUnwatched.map((x) => makeLibraryEntry(x, watchedOverrides)));

    if (rawEntries.length < packSize && watchedPool.length > 0) {
      const fillWatched = pickFromLibraryPool(watchedPool, packSize - rawEntries.length, pickedKeys, recentKeys);
      rawEntries.push(...fillWatched.map((x) => makeLibraryEntry(x, watchedOverrides)));
    }
    if (rawEntries.length < packSize && trendPool.length > 0) {
      const fillTrend = pickFromTrendingPool(trendPool, packSize - rawEntries.length, pickedKeys, recentKeys);
      rawEntries.push(...fillTrend.map(makeTrendingEntry));
    }
  }

  if (rawEntries.length === 0) {
    return {
      entries: [],
      isGodPack: false,
      maxRank: 1,
      topRarity: "common",
      unwatchedPoolSize: unwatchedPool.length,
      totalLibrarySize: libPool.length,
      trendingPoolSize: trendPool.length,
    };
  }

  // 让最高稀有度偏向中间位置（第 2~4 槽）
  const sorted = [...rawEntries].sort((a, b) => a.rarityRank - b.rarityRank);
  const topCard = sorted.pop();
  shuffleInPlace(sorted);
  if (topCard) {
    const centerIdx =
      sorted.length >= 2 ? 1 + Math.floor(Math.random() * Math.min(3, sorted.length - 1)) : 0;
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
    totalLibrarySize: libPool.length,
    trendingPoolSize: trendPool.length,
  };
}
