/* 详情页选集样式、多版本解析与自动定位纯函数工具（从 DetailView.tsx 拆出）。 */
import type { Episode, MediaItem, MediaVersion, PlayItem, Season } from "../../types";

export type EpLabelMode = "num" | "ep";
export const EP_LABEL_KEY = "fntv-ep-label-mode";
export const EP_LABEL_MODES: { key: EpLabelMode; label: string; hint: string }[] = [
  { key: "num", label: "1 2 3", hint: "纯数字集号（1 2 3）" },
  { key: "ep", label: "第N集", hint: "第 N 集" },
];

export function readEpLabelMode(): EpLabelMode {
  try {
    const v = localStorage.getItem(EP_LABEL_KEY);
    if (v === "num" || v === "ep") return v;
    if (v === "sxe") return "ep";
  } catch {
    /* ignore */
  }
  return "ep";
}

export type EpViewMode = "list" | "grid";
export const EP_VIEW_KEY = "fntv-ep-view-mode";
export const STILL_RETRY_COOLDOWN_MS = 60_000;

export function readEpViewMode(): EpViewMode {
  try {
    return localStorage.getItem(EP_VIEW_KEY) === "grid" ? "grid" : "list";
  } catch {
    return "list";
  }
}

const MEDIA_VERSION_KEY_PREFIX = "fntv-media-version:";

export function readMediaVersion(guid: string): string {
  try {
    return localStorage.getItem(MEDIA_VERSION_KEY_PREFIX + guid)?.trim() ?? "";
  } catch {
    return "";
  }
}

export function saveMediaVersion(guid: string, mediaGuid: string) {
  try {
    if (guid && mediaGuid) localStorage.setItem(MEDIA_VERSION_KEY_PREFIX + guid, mediaGuid);
  } catch {
    /* ignore */
  }
}

export function stripExt(name: string): string {
  const base = String(name ?? "").trim().split(/[\\/]/).pop() ?? "";
  return base.replace(/\.[A-Za-z0-9]{1,5}$/, "").trim();
}

export function versionLabel(v: MediaVersion): string {
  const res = String(v.resolution_type ?? "").trim().toUpperCase();
  const colorRaw = String(v.color_range_type ?? "").trim();
  const color = colorRaw === "DolbyVision" ? "杜比视界" : colorRaw;
  const primary = [res, color].filter(Boolean).join(" ").trim();
  if (primary) return primary;

  const h = Number(v.height ?? 0);
  const spec = [
    h > 0 ? `${h}P` : "",
    String(v.codec_name ?? "").trim(),
    Number(v.bit_depth ?? 0) > 0 ? `${v.bit_depth}bit` : "",
  ]
    .filter(Boolean)
    .join(" ");
  if (spec) return spec;

  const title = String(v.title ?? "").trim();
  if (title) return title;

  const file = stripExt(String(v.file_name ?? ""));
  return file || "默认版本";
}

export function versionLabels(versions: MediaVersion[]): string[] {
  const base = versions.map((v) => versionLabel(v));
  const count = new Map<string, number>();
  for (const b of base) count.set(b, (count.get(b) ?? 0) + 1);

  const withFile = base.map((b, i) => {
    if ((count.get(b) ?? 0) <= 1) return b;
    const file = stripExt(String(versions[i]?.file_name ?? ""));
    return file ? `${b} · ${file}` : b;
  });
  const count2 = new Map<string, number>();
  for (const b of withFile) count2.set(b, (count2.get(b) ?? 0) + 1);
  return withFile.map((b, i) => ((count2.get(b) ?? 0) > 1 ? `${b} · ${i + 1}` : b));
}

export function versionMeta(v: MediaVersion): string {
  const codec = String(v.codec_name ?? "").trim();
  const depth = Number(v.bit_depth ?? 0);
  const rawSize = Number(v.file_size ?? 0);
  const bps = Number(v.bps ?? 0);
  const dur = Number(v.duration ?? 0);
  const bytes = rawSize > 0 ? rawSize : bps > 0 && dur > 0 ? (bps * dur) / 8 : 0;
  const size =
    bytes >= 1024 ** 3
      ? `${(bytes / 1024 ** 3).toFixed(1)} GB`
      : bytes >= 1024 ** 2
        ? `${Math.round(bytes / 1024 ** 2)} MB`
        : "";
  return [size, codec, depth > 0 ? `${depth}bit` : ""].filter(Boolean).join(" · ");
}

export function chooseMediaVersion(
  guid: string,
  versions: MediaVersion[],
  serverSelected?: string,
): string {
  const remembered = readMediaVersion(guid);
  if (remembered && versions.some((v) => v.media_guid === remembered)) return remembered;
  if (serverSelected && versions.some((v) => v.media_guid === serverSelected)) return serverSelected;
  return versions[0]?.media_guid ?? "";
}

export type EpisodeLocateTarget = {
  seasonIdx: number;
  guid?: string;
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
    if (sIdx < 0 && seasonNo != null && seasonIdxByNo.has(seasonNo))
      sIdx = seasonIdxByNo.get(seasonNo)!;
    const target: EpisodeLocateTarget = {
      seasonIdx: sIdx,
      guid: guid || undefined,
      num: epNo ?? undefined,
    };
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

export function findEpisodeElement(
  list: HTMLElement,
  t: EpisodeLocateTarget,
): HTMLElement | null {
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
  if (s.includes(`${n}nd season`) || s.includes(`${n}rd season`) || s.includes(`${n}th season`))
    return true;
  return false;
}
