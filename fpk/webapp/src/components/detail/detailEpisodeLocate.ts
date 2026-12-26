// components/detail/detailEpisodeLocate.ts —— 上次观看集定位算法与季/集文案纯函数。

import type { Episode, MediaItem, PlayItem, Season } from "../../types";
import type { EpLabelMode } from "./detailMediaVersion";

export type EpisodeLocateTarget = {
  /** 目标季下标；-1 = 未知（沿用当前季） */
  seasonIdx: number;
  /** 目标集 guid（最可靠） */
  guid?: string;
  /** 目标集号（guid 找不到时按集号兜底） */
  num?: number;
};

function locateStr(it: PlayItem, keys: string[]): string {
  for (const k of keys) {
    const v = it[k];
    if (typeof v === "string" && v.trim()) return v.trim();
    if (typeof v === "number" && Number.isFinite(v)) return String(v);
  }
  return "";
}

function locateNum(it: PlayItem, keys: string[]): number | null {
  for (const k of keys) {
    const v = it[k];
    const n = typeof v === "number" ? v : typeof v === "string" && v.trim() ? Number(v) : NaN;
    if (Number.isFinite(n)) return n;
  }
  return null;
}

function locateTitleKey(s: string): string {
  return s.trim().toLowerCase().replace(/[\s·:：\-—_]+/g, "");
}

export function resolveEpisodeLocateTarget(args: {
  base: MediaItem;
  seasons: Season[];
  episodes: Episode[];
  seasonIdx: number;
  continueList: PlayItem[];
}): EpisodeLocateTarget | null {
  const { base, seasons, episodes, seasonIdx, continueList } = args;
  const seasonIdxByGuid = new Map<string, number>();
  const seasonIdxByNo = new Map<number, number>();
  seasons.forEach((s, i) => {
    if (s.guid) seasonIdxByGuid.set(s.guid, i);
    const n = Number(s.season_number);
    if (Number.isFinite(n)) seasonIdxByNo.set(n, i);
  });
  const names = new Set(
    [locateTitleKey(base.title), locateTitleKey(base.tv_title ?? "")].filter(Boolean),
  );

  let best: { rank: number; at: number; order: number; target: EpisodeLocateTarget } | null = null;
  let titleOnly: EpisodeLocateTarget | null = null;

  for (let order = 0; order < continueList.length; order++) {
    const it = continueList[order];
    if (!it || typeof it !== "object") continue;
    const type = locateStr(it, ["type"]).toLowerCase();
    if (type.includes("movie")) continue;
    const guid = locateStr(it, ["guid"]);
    const parent = locateStr(it, ["parent_guid", "parentGuid"]);
    const series = locateStr(it, ["series_guid", "seriesGuid"]);
    const seasonNo = locateNum(it, ["season_number", "seasonNumber"]);
    const epNo = locateNum(it, ["episode_number", "episodeNumber"]);
    const name = locateStr(it, ["tv_title", "tvTitle"]) || locateStr(it, ["title"]);

    let rank = 0;
    let sIdx = -1;
    if (guid && episodes.some((e) => e.guid === guid)) {
      rank = 5;
      sIdx = seasonIdx;
    } else if (parent && seasonIdxByGuid.has(parent)) {
      rank = 4;
      sIdx = seasonIdxByGuid.get(parent)!;
    } else if (series && series === base.guid) {
      rank = 4;
    } else if (parent && parent === base.guid) {
      rank = 3;
    } else if (name && names.has(locateTitleKey(name)) && epNo != null && epNo > 0) {
      rank = 1;
    } else {
      continue;
    }
    if (sIdx < 0 && seasonNo != null && seasonIdxByNo.has(seasonNo)) sIdx = seasonIdxByNo.get(seasonNo)!;
    const target: EpisodeLocateTarget = { seasonIdx: sIdx, guid: guid || undefined, num: epNo ?? undefined };
    if (rank === 1) {
      if (!titleOnly) titleOnly = target;
      continue;
    }
    const at =
      locateNum(it, [
        "played_at",
        "playedAt",
        "last_played",
        "lastPlayed",
        "last_played_at",
        "lastPlayedAt",
        "watchedAt",
        "watched_at",
      ]) ?? 0;
    if (
      !best ||
      rank > best.rank ||
      (rank === best.rank && (at > best.at || (at === best.at && order < best.order)))
    ) {
      best = { rank, at, order, target };
    }
  }
  if (best) return best.target;

  const numbered = episodes
    .map((e, i) => ({ e, num: Number(e.episode_number ?? i + 1) }))
    .filter(({ num }) => Number.isFinite(num) && num > 0);
  const inProgress = numbered.filter(
    ({ e }) => (e.ts ?? 0) > 0 && !(e.duration && e.ts! >= e.duration),
  );
  const touched = numbered.filter(({ e }) => (e.ts ?? 0) > 0 || Number(e.watched) === 1);
  const pool = inProgress.length ? inProgress : touched;
  if (pool.length) {
    const picked = pool.reduce((b, c) => (c.num > b.num ? c : b));
    return { seasonIdx, guid: picked.e.guid, num: picked.num };
  }

  if (titleOnly) return titleOnly;

  const baseNum = Number(base.episode_number ?? 0);
  if (Number.isFinite(baseNum) && baseNum > 0) {
    const bSeason = Number(base.season_number ?? NaN);
    let sIdx = seasonIdx;
    if (Number.isFinite(bSeason)) {
      const i = seasons.findIndex((s) => Number(s.season_number) === bSeason);
      if (i >= 0) sIdx = i;
    }
    return { seasonIdx: sIdx, num: baseNum };
  }
  return null;
}

export function findEpisodeElement(list: HTMLElement, t: EpisodeLocateTarget): HTMLElement | null {
  const nodes = Array.from(list.querySelectorAll<HTMLElement>("[data-ep-guid], [data-ep-num]"));
  if (t.guid) {
    const byGuid = nodes.find((n) => n.dataset.epGuid === t.guid);
    if (byGuid) return byGuid;
  }
  if (t.num != null) {
    const byNum = nodes.find((n) => n.dataset.epNum === String(t.num));
    if (byNum) return byNum;
  }
  return null;
}

export function epLabelOf(num: number, _seasonNo: number, mode: EpLabelMode): string {
  if (mode === "num") return String(num);
  return `第 ${num} 集`;
}

export function seasonLabelOf(sn: Season, i: number): { no: string; name: string } {
  const rawNo = Number(sn.season_number);
  const n = Number.isFinite(rawNo) ? rawNo : i + 1;
  const no = n === 0 ? "特别篇" : `第 ${n} 季`;
  const raw = String(sn.title || "").trim();
  const name = raw && raw !== no && !new RegExp(`^第\\s*${n}\\s*季$`).test(raw) ? raw : "";
  return { no, name };
}

export function looksLikeSeason(name: string, n: number): boolean {
  const s = name.trim().toLowerCase();
  if (!s || n <= 0) return false;
  const zh = ["零", "一", "二", "三", "四", "五", "六", "七", "八", "九", "十"][n] ?? "";
  if (s.includes(`第${n}季`) || s.includes(`第${n}期`)) return true;
  if (zh && (s.includes(`第${zh}季`) || s.includes(`第${zh}期`))) return true;
  if (s.includes(`season ${n}`) || s.includes(`season${n}`)) return true;
  if (s.includes(`${n}nd season`) || s.includes(`${n}rd season`) || s.includes(`${n}th season`)) return true;
  return false;
}
