/**
 * 首页轮播视觉状态解析、角色合成与跨重启持久化缓存模块。
 *
 * 设计目标：
 *   1. 首帧即终图（零多阶段切图）：按 `guid` 持久化轮播条目的最终 TMDB 首图（backdrop / poster / logo）、
 *      解析出的 `tmdbId` 与标签行 `meta`，配合 `detailArtwork` 持久化偏好镜像，
 *      重启或刷新后第 0ms 同步命中用户自选偏好图或 TMDB 首张图片，不再经历
 *      「飞牛竖图 → 飞牛模糊横图 → TMDB 图 → 偏好图」四连跳；
 *   2. 严格角色对齐（绝不混用）：
 *      · `backdrop` 偏好仅替换横屏背景；
 *      · `poster`   偏好仅替换放映厅 2:3 悬浮海报立卡；
 *      · `logo`     偏好仅替换透明标题 Logo；
 *   3. 实时联动详情页：详情页保存/恢复默认艺术图时，通过 owner 精准同步更新首页轮播状态与持久化缓存。
 */

import {
  applyArtworkPrefChange,
  artworkUrl,
  getPersistedDetailArtwork,
  isSeriesMediaType,
  ownerFromMedia,
  type ArtworkPicks,
  type ArtworkRole,
} from "./detailArtwork";
import type { HeroMeta } from "./heroMeta";
import { imgUrl, NAS_HERO_IMG_WIDTH } from "./images";
import { getCachedTmdbId, rememberTmdbId } from "../components/detail/detailVisualCache";
import type { MediaItem } from "../types";

const CAROUSEL_VISUAL_STORAGE_KEY = "anibox-carousel-visual-v1";
/** 与后端 TMDB 落盘缓存对齐（30 天） */
const CAROUSEL_VISUAL_TTL_MS = 30 * 24 * 3600 * 1000;
const MAX_VISUAL_ENTRIES = 200;

export interface CarouselVisualEntry {
  tmdbId?: number;
  mediaType?: "tv" | "movie";
  backdrop?: string;
  poster?: string;
  logo?: string;
  meta?: HeroMeta;
  updatedAt: number;
}

export interface ArtworkPrefChangedPayload {
  owner?: string;
  role?: ArtworkRole;
  path?: string | null;
  rev?: number;
  guid?: string;
  tmdbId?: number;
  mediaType?: "tv" | "movie";
}

const visualMap = new Map<string, CarouselVisualEntry>();
let loaded = false;

function hasStorage(): boolean {
  try {
    return typeof localStorage !== "undefined";
  } catch {
    return false;
  }
}

function ensureLoaded(): void {
  if (loaded) return;
  loaded = true;
  if (!hasStorage()) return;
  try {
    const raw = localStorage.getItem(CAROUSEL_VISUAL_STORAGE_KEY);
    if (!raw) return;
    const parsed = JSON.parse(raw) as Record<string, CarouselVisualEntry>;
    if (!parsed || typeof parsed !== "object") return;
    const now = Date.now();
    for (const [guid, entry] of Object.entries(parsed)) {
      if (!guid || !entry || typeof entry !== "object") continue;
      if (typeof entry.updatedAt === "number" && now - entry.updatedAt > CAROUSEL_VISUAL_TTL_MS) {
        continue;
      }
      visualMap.set(guid, entry);
    }
  } catch {
    /* 忽略损坏快照 */
  }
}

function flushVisualMap(): void {
  if (!hasStorage()) return;
  try {
    const out: Record<string, CarouselVisualEntry> = {};
    for (const [k, v] of visualMap.entries()) out[k] = v;
    localStorage.setItem(CAROUSEL_VISUAL_STORAGE_KEY, JSON.stringify(out));
  } catch {
    /* 配额不足等静默忽略 */
  }
}

export function getCarouselVisualEntry(guid: string): CarouselVisualEntry | null {
  if (!guid) return null;
  ensureLoaded();
  const hit = visualMap.get(guid);
  if (!hit) return null;
  if (Date.now() - hit.updatedAt > CAROUSEL_VISUAL_TTL_MS) {
    visualMap.delete(guid);
    return null;
  }
  return hit;
}

export function saveCarouselVisualEntries(
  entries: Record<string, Partial<Omit<CarouselVisualEntry, "updatedAt">>>,
): void {
  const keys = Object.keys(entries);
  if (keys.length === 0) return;
  ensureLoaded();
  const now = Date.now();
  let dirty = false;
  for (const guid of keys) {
    const patch = entries[guid];
    if (!guid || !patch) continue;
    const prev = visualMap.get(guid);
    const next: CarouselVisualEntry = {
      tmdbId: patch.tmdbId ?? prev?.tmdbId,
      mediaType: patch.mediaType ?? prev?.mediaType,
      backdrop: patch.backdrop !== undefined ? patch.backdrop : prev?.backdrop,
      poster: patch.poster !== undefined ? patch.poster : prev?.poster,
      logo: patch.logo !== undefined ? patch.logo : prev?.logo,
      meta: patch.meta !== undefined ? patch.meta : prev?.meta,
      updatedAt: now,
    };
    if (next.tmdbId && next.tmdbId > 0) {
      rememberTmdbId(guid, next.tmdbId);
    }
    visualMap.delete(guid);
    visualMap.set(guid, next);
    dirty = true;
  }
  while (visualMap.size > MAX_VISUAL_ENTRIES) {
    const oldest = visualMap.keys().next().value;
    if (oldest === undefined) break;
    visualMap.delete(oldest);
  }
  if (dirty) flushVisualMap();
}

export function clearCarouselVisualCache(): void {
  visualMap.clear();
  loaded = true;
  if (!hasStorage()) return;
  try {
    localStorage.removeItem(CAROUSEL_VISUAL_STORAGE_KEY);
  } catch {
    /* 忽略 */
  }
}

/** 计算首页条目与详情页同源的艺术图 owner（补足持久化 tmdbId 映射与大小写不敏感类型判断）。 */
export function resolveCarouselOwner(item: MediaItem): string {
  const cachedVis = getCarouselVisualEntry(item.guid);
  const tmdbId = item.tmdb_id || cachedVis?.tmdbId || getCachedTmdbId(item.guid) || undefined;
  const isSeries = cachedVis?.mediaType
    ? cachedVis.mediaType === "tv"
    : isSeriesMediaType(item.type);
  return ownerFromMedia(
    {
      tmdb_id: tmdbId,
      trim_id: (item as Record<string, unknown>).trim_id as string | undefined,
      type: item.type,
    },
    isSeries,
  );
}

/** 0ms 同步注水：利用跨重启持久化视觉缓存与艺术图偏好镜像，一次性填好首屏可用视觉状态。 */
export function hydrateCarouselFromCache(
  items: MediaItem[],
  seed?: {
    bds?: Record<string, string>;
    posters?: Record<string, string>;
    logos?: Record<string, string>;
    meta?: Record<string, HeroMeta>;
    artPicks?: Record<string, ArtworkPicks>;
  },
): {
  items: MediaItem[];
  bds: Record<string, string>;
  posters: Record<string, string>;
  logos: Record<string, string>;
  meta: Record<string, HeroMeta>;
  artPicks: Record<string, ArtworkPicks>;
  hydratedGuids: Set<string>;
} {
  ensureLoaded();
  const bds: Record<string, string> = {};
  for (const [guid, u] of Object.entries(seed?.bds ?? {})) {
    if (u) bds[guid] = imgUrl(u, NAS_HERO_IMG_WIDTH);
  }
  const posters: Record<string, string> = { ...(seed?.posters ?? {}) };
  const logos: Record<string, string> = { ...(seed?.logos ?? {}) };
  const meta: Record<string, HeroMeta> = { ...(seed?.meta ?? {}) };
  const artPicks: Record<string, ArtworkPicks> = { ...(seed?.artPicks ?? {}) };
  const hydratedGuids = new Set<string>();

  const enrichedItems = items.map((it) => {
    const cached = getCarouselVisualEntry(it.guid);
    const knownTmdbId = it.tmdb_id || cached?.tmdbId || getCachedTmdbId(it.guid) || 0;
    const nextItem: MediaItem =
      knownTmdbId > 0 && !it.tmdb_id ? { ...it, tmdb_id: knownTmdbId } : it;

    if (cached) {
      // 老版本缓存若存的是飞牛相对路径，经 imgUrl(..., NAS_HERO_IMG_WIDTH) 首帧即升级为高清档；
      // TMDB / BGM / artwork 等完整协议 URL 幂等直通不受影响。
      if (cached.backdrop && !bds[it.guid]) {
        bds[it.guid] = imgUrl(cached.backdrop, NAS_HERO_IMG_WIDTH);
      }
      if (cached.poster && !posters[it.guid]) posters[it.guid] = cached.poster;
      if (cached.logo && !logos[it.guid]) logos[it.guid] = cached.logo;
      if (cached.meta && Object.keys(cached.meta).length > 0 && !meta[it.guid]) {
        meta[it.guid] = cached.meta;
      }
      if (cached.backdrop || cached.poster) hydratedGuids.add(it.guid);
    } else if (bds[it.guid]) {
      hydratedGuids.add(it.guid);
    }

    const owner = resolveCarouselOwner(nextItem);
    if (owner) {
      // 优先以最新持久化偏好镜像覆盖旧快照，避免重启时先画旧图再切回新偏好
      const persisted = getPersistedDetailArtwork(owner);
      if (persisted !== undefined) {
        if (Object.keys(persisted).length > 0) {
          artPicks[it.guid] = persisted;
        } else {
          delete artPicks[it.guid];
        }
      }
    }

    return nextItem;
  });

  return {
    items: enrichedItems,
    bds,
    posters,
    logos,
    meta,
    artPicks,
    hydratedGuids,
  };
}

/** 严格按角色叠加艺术图偏好，派生交付给首页轮播的最终映射（不修改原始默认图 state）。 */
export function composeCarouselMedia(
  items: MediaItem[],
  bds: Record<string, string>,
  posters: Record<string, string>,
  logos: Record<string, string>,
  artPicks: Record<string, ArtworkPicks>,
): {
  bds: Record<string, string>;
  posters: Record<string, string>;
  logos: Record<string, string>;
} {
  let bdsChanged = false;
  let postersChanged = false;
  let logosChanged = false;

  const outBds: Record<string, string> = { ...bds };
  const outPosters: Record<string, string> = { ...posters };
  const outLogos: Record<string, string> = { ...logos };

  for (const it of items) {
    const picks = artPicks[it.guid];
    if (!picks) continue;

    // 严格角色对齐：backdrop 只覆盖横屏背景，绝不用竖版 poster 拉伸填充横屏背景
    const prefBd = picks.backdrop ? artworkUrl(picks.backdrop) : "";
    if (prefBd && outBds[it.guid] !== prefBd) {
      outBds[it.guid] = prefBd;
      bdsChanged = true;
    }

    const prefPoster = picks.poster ? artworkUrl(picks.poster) : "";
    if (prefPoster && outPosters[it.guid] !== prefPoster) {
      outPosters[it.guid] = prefPoster;
      postersChanged = true;
    }

    const prefLogo = picks.logo ? artworkUrl(picks.logo) : "";
    if (prefLogo && outLogos[it.guid] !== prefLogo) {
      outLogos[it.guid] = prefLogo;
      logosChanged = true;
    }
  }

  return {
    bds: bdsChanged ? outBds : bds,
    posters: postersChanged ? outPosters : posters,
    logos: logosChanged ? outLogos : logos,
  };
}

/** 收到详情页艺术图偏好变更事件时，0ms 原地同步首页 `homeArtPicks` 映射。 */
export function patchHomeArtPicksFromEvent(
  items: MediaItem[],
  prev: Record<string, ArtworkPicks>,
  payload?: ArtworkPrefChangedPayload | null,
): Record<string, ArtworkPicks> {
  if (!payload?.owner || !payload.role) return prev;
  const updated = applyArtworkPrefChange(
    payload.owner,
    payload.role,
    payload.path ?? null,
    payload.rev,
  );
  let changed = false;
  const next: Record<string, ArtworkPicks> = { ...prev };
  for (const it of items) {
    const owner = resolveCarouselOwner(it);
    const guidHit = Boolean(payload.guid && it.guid === payload.guid);
    if (owner !== payload.owner && !guidHit) continue;
    if (Object.keys(updated).length > 0) {
      next[it.guid] = { ...updated };
    } else {
      delete next[it.guid];
    }
    changed = true;
  }
  return changed ? next : prev;
}
