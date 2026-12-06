/**
 * 首页轮播图「上次播放记录 / 续播解析」纯逻辑模块。
 *
 * 解决的问题：
 *   首页轮播条目（get_carousel_items）是作品级（TV / Movie）guid；
 *   若直接把剧级 guid 交给后端 play_item，飞牛 play/info 会直接解析最新一集而非上次播放记录，
 *   且按钮副标题原写死为「更新至 N 集」未反映真实观看进度。
 *
 * 决策优先级（与 DetailView.tsx 的 resumeEp 同口径）：
 *   1. 优先命中首页 `continueList`（飞牛 play/list，已由后端将剧级 guid 归一化到 `guid`、
 *      上次播放具体集存到 `playGuid`）→ 零额外请求，直接播上次播放记录的那一集；
 *   2. 若不在 continueList 中且为剧集，按需经 `get_seasons` + `get_episodes` 解析：
 *      a) 有未看完进度（ts > 0 && !watched && ts < duration）→ 选最近在看（季号/集号最大）的那一集；
 *      b) 无未看完进度但有已看完记录 → 选紧随其后的下一集（全看完则回第 1 集）；
 *      c) 完全未看过 → 选第一正片季的第 1 集，绝不直接播放最新一集；
 *   3. 电影条目有进度则显示「继续播放 + 进度」，无进度直接播电影本身。
 */

import type { HeroMeta } from "./heroMeta";
import type { Episode, MediaItem, PlayItem, PlayTarget } from "../types";

const pick = (o: Record<string, unknown>, keys: string[]): unknown => {
  for (const k of keys) {
    if (o[k] !== undefined && o[k] !== null && o[k] !== "") return o[k];
  }
  return undefined;
};

export type SeasonLike = {
  guid: string;
  season_number?: number;
  seasonNumber?: number;
};

export type HeroResumeInfo = {
  /** 传给 onPlay 的真实可播 guid（具体单集 guid，或电影自身 guid） */
  playGuid: string;
  /** 播放展示标题 */
  title: string;
  /** 所属剧名（剧集续播时供标题/弹幕归属） */
  tvTitle?: string;
  /** 是否处于未看完的续播进度中（用于展示进度条与百分比） */
  hasProgress: boolean;
  /** 是否源自真实播放历史（含半截进度与刚看完推进的下一集；决定按钮主文案是否为「继续播放」） */
  fromHistory: boolean;
  /** 季号（0 表示未知/单季/电影） */
  seasonNumber: number;
  /** 集号（0 表示未知/电影） */
  episodeNumber: number;
  /** 当前集已看百分比 0..99（0 表示无进度） */
  progressPct: number;
  /** 剩余分钟数（0 表示未知） */
  remainMin: number;
  /** 已看分钟数（总时长未知时的兜底展示） */
  watchedMin: number;
};

export type HeroPlayButtonView = {
  title: string;
  sub: string;
  progressPct: number;
};

const toNum = (v: unknown): number => {
  const n = Number(v);
  return Number.isFinite(n) ? n : 0;
};

const toStr = (v: unknown): string => (v == null ? "" : String(v).trim());

const normTitle = (s: string): string => s.trim().toLowerCase().replace(/\s+/g, " ");

/** 判断轮播条目是否为剧集（与 heroMeta.ts 同口径） */
export function isSeriesMediaItem(item: MediaItem): boolean {
  const t = toStr(item.type).toLowerCase();
  if (t === "movie" || t === "video" || t === "livechannel") return false;
  if (t === "tv" || t === "tvseries" || t === "season" || t === "episode" || t.includes("电视剧")) {
    return true;
  }
  return (
    toNum(item.local_number_of_episodes) > 0 ||
    toNum(item.number_of_episodes) > 0 ||
    toNum(item.local_number_of_seasons) > 0 ||
    toNum(item.number_of_seasons) > 0
  );
}

/** 从首页 `continueList` 中查找与指定轮播条目匹配的上次播放记录（零网络请求） */
export function findContinueMatch(
  item: MediaItem,
  continueList: PlayItem[],
): HeroResumeInfo | null {
  if (!item?.guid || !Array.isArray(continueList) || continueList.length === 0) return null;

  const isSeries = isSeriesMediaItem(item);
  const itemGuid = item.guid;
  const itemNorm = normTitle(item.title || item.tv_title || "");

  let hit: PlayItem | undefined;

  // 1. 精确 guid / seriesGuid 匹配（后端 get_continue_watching 已将剧集 guid 归一为剧级）
  for (const raw of continueList) {
    const rawType = toStr(pick(raw, ["type"]));
    if (rawType === "LiveChannel") continue;
    const g = toStr(pick(raw, ["guid"]));
    const sg = toStr(pick(raw, ["seriesGuid", "series_guid"]));
    if (g === itemGuid || (sg && sg === itemGuid)) {
      hit = raw;
      break;
    }
  }

  // 2. 兜底按规范化剧名/片名匹配（应对后端未能富化出 seriesGuid 的极少数条目）
  if (!hit && itemNorm) {
    for (const raw of continueList) {
      const rawType = toStr(pick(raw, ["type"]));
      if (rawType === "LiveChannel") continue;
      const rawIsMovie = rawType.toLowerCase() === "movie" || rawType.toLowerCase() === "video";
      if (isSeries && rawIsMovie) continue;
      if (!isSeries && !rawIsMovie) continue;
      const rawName = normTitle(
        toStr(pick(raw, ["tv_title", "tvTitle"])) || toStr(pick(raw, ["title"])),
      );
      if (rawName && rawName === itemNorm) {
        hit = raw;
        break;
      }
    }
  }

  if (!hit) return null;

  const playGuid = toStr(pick(hit, ["playGuid", "play_guid"])) || toStr(pick(hit, ["guid"])) || itemGuid;
  const tvTitle = toStr(pick(hit, ["tv_title", "tvTitle"])) || (isSeries ? item.title : "");
  const epTitle = toStr(pick(hit, ["title"])) || item.title;
  const sn = Math.max(0, toNum(pick(hit, ["season_number", "seasonNumber"])));
  const en = Math.max(0, toNum(pick(hit, ["episode_number", "episodeNumber"])));
  const ts = Math.max(0, toNum(pick(hit, ["ts"])));
  const duration = Math.max(0, toNum(pick(hit, ["duration"])));
  const watched = toNum(pick(hit, ["watched"])) === 1 || (duration > 0 && ts >= duration);
  const hasProgress = !watched && ts > 0;
  const progressPct =
    hasProgress && duration > 0 ? Math.min(99, Math.max(1, Math.round((ts / duration) * 100))) : 0;
  const remainMin =
    hasProgress && duration > ts ? Math.max(1, Math.round((duration - ts) / 60)) : 0;
  const watchedMin = hasProgress && duration === 0 ? Math.max(1, Math.round(ts / 60)) : 0;

  return {
    playGuid,
    title: epTitle || tvTitle || item.title,
    tvTitle: tvTitle || undefined,
    hasProgress,
    fromHistory: true,
    seasonNumber: sn,
    episodeNumber: en,
    progressPct,
    remainMin,
    watchedMin,
  };
}

/** 批量构建首页轮播条目的 continueList 续播映射 */
export function buildContinueResumeMap(
  items: MediaItem[],
  continueList: PlayItem[],
): Record<string, HeroResumeInfo> {
  const map: Record<string, HeroResumeInfo> = {};
  if (!Array.isArray(items) || !Array.isArray(continueList) || continueList.length === 0) {
    return map;
  }
  for (const it of items) {
    if (!it?.guid || map[it.guid]) continue;
    const hit = findContinueMatch(it, continueList);
    if (hit) map[it.guid] = hit;
  }
  return map;
}

/** 从季列表与各季剧集列表中选出续播目标（有进度 → 续播该集；已看完 → 下一集；未看 → 第 1 集） */
export function pickResumeFromSeasons(
  item: MediaItem,
  seasons: SeasonLike[],
  episodesBySeason: Map<string, Episode[]>,
): HeroResumeInfo | null {
  type FlatEp = {
    seasonNo: number;
    epNo: number;
    ep: Episode;
    ts: number;
    duration: number;
    watched: boolean;
    inProgress: boolean;
  };

  // 正片季（season_number >= 1）按升序排在前面，特别篇（0）兜底排在最后
  const sortedSeasons = [...seasons].sort((a, b) => {
    const sa = toNum(a.season_number ?? a.seasonNumber);
    const sb = toNum(b.season_number ?? b.seasonNumber);
    if (sa === 0 && sb > 0) return 1;
    if (sb === 0 && sa > 0) return -1;
    return sa - sb;
  });

  const flat: FlatEp[] = [];
  for (const s of sortedSeasons) {
    const rawEps = episodesBySeason.get(s.guid);
    if (!rawEps || rawEps.length === 0) continue;
    const seasonNo = Math.max(0, toNum(s.season_number ?? s.seasonNumber));
    const ordered = rawEps
      .map((ep, idx) => ({
        ep,
        epNo: toNum(ep.episode_number) || idx + 1,
      }))
      .sort((a, b) => a.epNo - b.epNo);

    for (const { ep, epNo } of ordered) {
      if (!ep?.guid) continue;
      const ts = Math.max(0, toNum(ep.ts));
      const duration = Math.max(0, toNum(ep.duration));
      const watched = toNum(ep.watched) === 1 || (duration > 0 && ts >= duration);
      const inProgress = !watched && ts > 0;
      flat.push({ seasonNo, epNo, ep, ts, duration, watched, inProgress });
    }
  }

  if (flat.length === 0) return null;

  const toInfo = (row: FlatEp, fromHistory: boolean): HeroResumeInfo => {
    const progressPct =
      row.inProgress && row.duration > 0
        ? Math.min(99, Math.max(1, Math.round((row.ts / row.duration) * 100)))
        : 0;
    const remainMin =
      row.inProgress && row.duration > row.ts
        ? Math.max(1, Math.round((row.duration - row.ts) / 60))
        : 0;
    const watchedMin =
      row.inProgress && row.duration === 0 ? Math.max(1, Math.round(row.ts / 60)) : 0;
    return {
      playGuid: row.ep.guid,
      title: toStr(row.ep.title) || item.title,
      tvTitle: item.title || undefined,
      hasProgress: row.inProgress,
      fromHistory,
      seasonNumber: row.seasonNo,
      episodeNumber: row.epNo,
      progressPct,
      remainMin,
      watchedMin,
    };
  };

  // 1. 优先取「正在看且未看完」里最靠后（季号/集号最大）的那一集（与 DetailView 同口径）
  const inProgressRows = flat.filter((r) => r.inProgress);
  if (inProgressRows.length > 0) {
    return toInfo(inProgressRows[inProgressRows.length - 1], true);
  }

  // 2. 若无半截集但有已看完记录 → 推进到紧跟其后的下一集；全看完则回到第 1 集
  let lastWatchedIdx = -1;
  for (let i = flat.length - 1; i >= 0; i -= 1) {
    if (flat[i].watched) {
      lastWatchedIdx = i;
      break;
    }
  }
  if (lastWatchedIdx >= 0) {
    if (lastWatchedIdx + 1 < flat.length) {
      return toInfo(flat[lastWatchedIdx + 1], true);
    }
    return toInfo(flat[0], false);
  }

  // 3. 完全没看过 → 第一正片季第 1 集（绝不播最新一集）
  return toInfo(flat[0], false);
}

/** 兼容不同端点返回形态，统一解包数组 */
function unwrapArray<T>(raw: unknown): T[] {
  if (Array.isArray(raw)) return raw as T[];
  if (raw && typeof raw === "object") {
    const obj = raw as Record<string, unknown>;
    if (Array.isArray(obj.data)) return obj.data as T[];
    if (Array.isArray(obj.list)) return obj.list as T[];
    if (obj.data && typeof obj.data === "object") {
      const inner = obj.data as Record<string, unknown>;
      if (Array.isArray(inner.list)) return inner.list as T[];
    }
  }
  return [];
}

/** 异步解析剧集的续播目标（仅查正片最新季 + 第一季，最多 2 次 episode/list 请求） */
export async function resolveHeroSeriesResume(
  item: MediaItem,
  fetchSeasons: (tvGuid: string) => Promise<unknown>,
  fetchEpisodes: (seasonGuid: string, tvGuid: string) => Promise<unknown>,
): Promise<HeroResumeInfo | null> {
  if (!item?.guid || !isSeriesMediaItem(item)) return null;
  if (item.guid.startsWith("guest-") || item.guid.startsWith("discover-")) return null;

  let seasons: SeasonLike[];
  try {
    seasons = unwrapArray<SeasonLike>(await fetchSeasons(item.guid)).filter((s) => !!s?.guid);
  } catch {
    return null;
  }
  if (seasons.length === 0) return null;

  // 正片季优先；为避免多季长剧并发过多请求，最多拉取「第一季 + 最新季」两季即可覆盖
  // 新番续播与从未观看播 S1E1 的绝大多数场景。
  const regular = seasons
    .filter((s) => toNum(s.season_number ?? s.seasonNumber) > 0)
    .sort((a, b) => toNum(a.season_number ?? a.seasonNumber) - toNum(b.season_number ?? b.seasonNumber));
  const pool = regular.length > 0 ? regular : seasons;
  const pickList: SeasonLike[] =
    pool.length <= 2 ? pool : [pool[0], pool[pool.length - 1]];

  const episodesBySeason = new Map<string, Episode[]>();
  await Promise.all(
    pickList.map(async (s) => {
      try {
        const eps = unwrapArray<Episode>(await fetchEpisodes(s.guid, item.guid));
        if (eps.length > 0) episodesBySeason.set(s.guid, eps);
      } catch {
        /* 单季失败忽略，继续用已成功季 */
      }
    }),
  );

  return pickResumeFromSeasons(item, pickList, episodesBySeason);
}

/** 构造传给 onPlay 的播放载荷 */
export function buildHeroPlayTarget(
  item: MediaItem,
  resume: HeroResumeInfo | null | undefined,
): PlayTarget {
  if (resume && resume.playGuid) {
    return {
      guid: resume.playGuid,
      title: resume.title || item.title,
      tvTitle: resume.tvTitle,
    };
  }
  return { guid: item.guid, title: item.title };
}

/** 格式化首页轮播播放药丸按钮的主文案、副文案与底部进度条百分比（严守无中点分隔符规范） */
export function formatHeroPlayButton(
  item: MediaItem,
  meta: HeroMeta,
  resume: HeroResumeInfo | null | undefined,
): HeroPlayButtonView {
  const isSeries = isSeriesMediaItem(item);

  if (resume?.fromHistory) {
    const title = "继续播放";
    if (isSeries && resume.episodeNumber > 0) {
      const epTag =
        resume.seasonNumber > 1
          ? `S${resume.seasonNumber}E${resume.episodeNumber}`
          : `第 ${resume.episodeNumber} 集`;
      const tail =
        resume.progressPct > 0
          ? `${resume.progressPct}%`
          : resume.remainMin > 0
            ? `剩余 ${resume.remainMin} 分钟`
            : resume.watchedMin > 0
              ? `已看 ${resume.watchedMin} 分钟`
              : "";
      return {
        title,
        sub: tail ? `${epTag} ${tail}` : epTag,
        progressPct: resume.hasProgress ? resume.progressPct : 0,
      };
    }

    // 电影续播
    const movieSub =
      resume.progressPct > 0
        ? `已看 ${resume.progressPct}%`
        : resume.remainMin > 0
          ? `剩余 ${resume.remainMin} 分钟`
          : resume.watchedMin > 0
            ? `已看 ${resume.watchedMin} 分钟`
            : [meta.year, meta.kind].filter(Boolean).join(" ");
    return {
      title,
      sub: movieSub,
      progressPct: resume.hasProgress ? resume.progressPct : 0,
    };
  }

  // 无播放记录（或已全部看完从头起播）：剧集默认标示「第 1 集」，不再误显示「更新至 N 集」
  if (isSeries) {
    const epNo = resume && resume.episodeNumber > 0 ? resume.episodeNumber : 1;
    const epTag =
      resume && resume.seasonNumber > 1 ? `S${resume.seasonNumber}E${epNo}` : `第 ${epNo} 集`;
    return {
      title: "播放",
      sub: epTag,
      progressPct: 0,
    };
  }

  return {
    title: "播放",
    sub: [meta.year, meta.kind].filter(Boolean).join(" "),
    progressPct: 0,
  };
}
