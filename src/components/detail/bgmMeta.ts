/* Bangumi 详情数据解析与匹配辅助工具（纯函数，无副作用）。 */
import { pick } from "../../lib/format";
import { pickGenres } from "./helpers";
import type { MediaItem } from "../../types";

export type BgmInfoRow = {
  label: string;
  value: string;
};

export type BgmCollectionStats = {
  doing: number;
  wish: number;
  collect: number;
  onHold: number;
  dropped: number;
  total: number;
};

export type BgmDetailMeta = {
  subjectId: number;
  name: string;
  nameCn: string;
  platform: string;
  date: string;
  eps: number;
  score: number | null;
  rank: number | null;
  votes: number;
  staffRows: BgmInfoRow[];
  aliases: string[];
  officialSite: string;
  bgmUrl: string;
  collection: BgmCollectionStats;
};

type RawInfoboxItem = {
  key?: unknown;
  value?: unknown;
};

function infoboxValueToList(val: unknown): string[] {
  if (typeof val === "string") {
    const s = val.trim();
    return s ? [s] : [];
  }
  if (Array.isArray(val)) {
    const out: string[] = [];
    for (const item of val) {
      if (typeof item === "string") {
        const s = item.trim();
        if (s) out.push(s);
      } else if (item && typeof item === "object") {
        const v = String((item as { v?: unknown }).v ?? "").trim();
        if (v) out.push(v);
      }
    }
    return out;
  }
  return [];
}

/** 按优先级提取的 infobox 展示项（标签名 -> 匹配的 Bangumi key 列表）。 */
const STAFF_SPEC: { label: string; keys: string[] }[] = [
  { label: "动画制作", keys: ["动画制作", "制作", "制作公司"] },
  { label: "导演", keys: ["导演", "总导演", "监督", "总监督"] },
  { label: "原作", keys: ["原作"] },
  { label: "系列构成", keys: ["系列构成", "脚本"] },
  { label: "人物设定", keys: ["人物设定", "角色设计"] },
  { label: "音乐", keys: ["音乐"] },
  { label: "放送星期", keys: ["放送星期"] },
  { label: "放送开始", keys: ["放送开始", "上映年度", "发售日"] },
  { label: "放送结束", keys: ["放送结束"] },
];

/** 从 Bangumi `/v0/subjects/{id}` 原始响应提取结构化展示数据；无效时返回 null。 */
export function parseBgmDetailMeta(
  bgmSub: Record<string, unknown> | null | undefined,
  fallbackId?: number | null,
): BgmDetailMeta | null {
  if (!bgmSub || typeof bgmSub !== "object") return null;
  const subjectId = Number(bgmSub.id ?? fallbackId ?? 0) || 0;
  if (subjectId <= 0) return null;

  const name = String(bgmSub.name ?? "").trim();
  const nameCn = String(bgmSub.name_cn ?? "").trim();
  const platform = String(bgmSub.platform ?? "").trim();
  const date = String(bgmSub.date ?? "").trim();
  const eps = Number(bgmSub.eps ?? bgmSub.total_episodes ?? 0) || 0;

  const ratingObj = (bgmSub.rating ?? {}) as Record<string, unknown>;
  const rawScore = Number(ratingObj.score ?? 0);
  const rawRank = Number(ratingObj.rank ?? 0);
  const votes = Number(ratingObj.total ?? 0) || 0;

  const collObj = (bgmSub.collection ?? {}) as Record<string, unknown>;
  const doing = Number(collObj.doing ?? 0) || 0;
  const wish = Number(collObj.wish ?? 0) || 0;
  const collect = Number(collObj.collect ?? 0) || 0;
  const onHold = Number(collObj.on_hold ?? 0) || 0;
  const dropped = Number(collObj.dropped ?? 0) || 0;
  const total = doing + wish + collect + onHold + dropped;

  const infobox = Array.isArray(bgmSub.infobox) ? (bgmSub.infobox as RawInfoboxItem[]) : [];
  const boxMap = new Map<string, string[]>();
  for (const row of infobox) {
    const k = String(row?.key ?? "").trim();
    if (!k) continue;
    const vals = infoboxValueToList(row?.value);
    if (!vals.length) continue;
    const prev = boxMap.get(k);
    if (prev) prev.push(...vals);
    else boxMap.set(k, [...vals]);
  }

  const staffRows: BgmInfoRow[] = [];
  for (const spec of STAFF_SPEC) {
    let picked: string[] = [];
    for (const k of spec.keys) {
      const vals = boxMap.get(k);
      if (vals && vals.length) {
        picked = vals;
        break;
      }
    }
    if (!picked.length) continue;
    const unique = Array.from(new Set(picked)).slice(0, 6);
    staffRows.push({ label: spec.label, value: unique.join(" / ") });
  }

  const aliases = Array.from(
    new Set([...(boxMap.get("别名") ?? []), ...(boxMap.get("中文名") ?? [])]),
  )
    .filter((s) => s && s !== name && s !== nameCn)
    .slice(0, 12);

  let officialSite = "";
  for (const k of ["官方网站", "官网"]) {
    const urls = boxMap.get(k) ?? [];
    const hit = urls.find((u) => /^https?:\/\//i.test(u));
    if (hit) {
      officialSite = hit;
      break;
    }
  }

  return {
    subjectId,
    name,
    nameCn,
    platform,
    date,
    eps,
    score: rawScore > 0 ? rawScore : null,
    rank: rawRank > 0 ? rawRank : null,
    votes,
    staffRows,
    aliases,
    officialSite,
    bgmUrl: `https://bgm.tv/subject/${subjectId}`,
    collection: { doing, wish, collect, onHold, dropped, total },
  };
}

/** 从 base.bgm_id 或飞牛 trim_id（如 bg456080）中提取精确的 Bangumi subject id。 */
export function extractBgmAnchorId(
  data: Record<string, unknown> | null | undefined,
  base: MediaItem,
): number {
  const direct = Number(base.bgm_id ?? 0);
  if (Number.isFinite(direct) && direct > 0) return direct;
  const d = data ?? {};
  const explicit = Number(pick(d, ["bgm_id", "bgmId"]) ?? 0);
  if (Number.isFinite(explicit) && explicit > 0) return explicit;
  const trim = String(pick(d, ["trim_id", "trimId"]) ?? "").trim();
  const m = /^(?:bg|bgm)(\d+)$/i.exec(trim);
  if (m) {
    const id = Number(m[1]);
    if (Number.isFinite(id) && id > 0) return id;
  }
  return 0;
}

/** 提取作品原名（用于 Bangumi 双标题匹配：优先 TMDB 原名，其次飞牛 original_title）。 */
export function extractOriginalTitle(
  data: Record<string, unknown> | null | undefined,
  tmdb: Record<string, unknown> | null | undefined,
  mainTitle: string,
): string {
  const tmdbOrig = String(pick(tmdb ?? {}, ["originalTitle", "original_title", "original_name"]) ?? "").trim();
  if (tmdbOrig && tmdbOrig !== mainTitle) return tmdbOrig;
  const fnosOrig = String(pick(data ?? {}, ["original_title", "originalTitle", "original_name"]) ?? "").trim();
  if (fnosOrig && fnosOrig !== mainTitle) return fnosOrig;
  return "";
}

/** 动漫区路径/分类关键词（ASCII 词按非字母数字分隔，避免误伤 Animal Planet 等）。 */
const ANIME_PATH_KEYWORDS = [
  "动漫",
  "动画",
  "番剧",
  "新番",
  "旧番",
  "追番",
  "国漫",
  "日漫",
  "美漫",
  "二次元",
  "anime",
  "animation",
  "bangumi",
  "donghua",
  "acg",
];

function isAsciiWord(s: string): boolean {
  return /^[\x20-\x7e]+$/.test(s);
}

/** 判断单个题材/标签字符串是否命中「动漫 / 动画」标签。 */
export function isAnimeGenreLabel(label: string): boolean {
  const s = label.trim().toLowerCase();
  if (!s) return false;
  return (
    s.includes("动画") ||
    s.includes("动漫") ||
    s.includes("番剧") ||
    s === "animation" ||
    s === "anime"
  );
}

/** 判断路径/目录/分类文本是否属于动漫区。 */
export function isAnimePathHint(raw: string): boolean {
  const text = raw.trim();
  if (!text) return false;
  for (const seg of text.split(/[/\\]/)) {
    const s = seg.trim().toLowerCase();
    if (!s) continue;
    for (const kw of ANIME_PATH_KEYWORDS) {
      if (isAsciiWord(kw)) {
        const tokens = s.split(/[^a-z0-9]+/).filter(Boolean);
        if (tokens.includes(kw)) return true;
      } else if (s.includes(kw)) {
        return true;
      }
    }
  }
  return false;
}

/**
 * 判断当前条目是否属于动漫区或命中动漫/动画标签：
 * - 返回 `true`：动漫区 / 命中动画标签 / 显式 BGM 锚点或 `_match_source === "bgm"` → BGM 权限最大；
 * - 返回 `false`：存在明确的题材标签且全部不含动画/动漫 → 其余普通剧集/电影，按 TMDB；
 * - 返回 `undefined`：尚未拿到足够信号。
 */
export function detectIsAnime(
  data: Record<string, unknown> | null | undefined,
  tmdbGenres: string[],
  base?: Partial<MediaItem> | Record<string, unknown> | null,
): boolean | undefined {
  const d = data ?? {};
  const b = (base ?? {}) as Record<string, unknown>;

  // 1. 显式 BGM 锚点或后端双源裁决主源为 BGM
  const bgmId = Number(b.bgm_id ?? pick(d, ["bgm_id", "bgmId"]) ?? 0);
  if (Number.isFinite(bgmId) && bgmId > 0) return true;
  const trimId = String(pick(d, ["trim_id", "trimId"]) ?? b.trim_id ?? "").trim();
  if (/^(?:bg|bgm)\d+$/i.test(trimId)) return true;
  const matchSource = String(pick(d, ["_match_source"]) ?? b._match_source ?? "").trim().toLowerCase();
  if (matchSource === "bgm") return true;

  // 2. 路径/目录/媒体库分类命中动漫区关键词
  const pathHints = [
    pick(d, ["folder_path", "folderPath", "parent", "category", "library_name", "libraryName", "path"]),
    b.folder_path,
    b.folderPath,
    b.parent,
    b.category,
  ];
  for (const h of pathHints) {
    if (typeof h === "string" && isAnimePathHint(h)) return true;
  }

  // 3. 题材/标签命中动漫或动画
  const baseGenres = Array.isArray(b.genres) ? b.genres.map((x) => String(x)) : [];
  const all = [...tmdbGenres, ...pickGenres(data ?? null), ...baseGenres]
    .map((s) => s.trim())
    .filter(Boolean);
  if (all.length === 0) return undefined;
  return all.some(isAnimeGenreLabel);
}

export type DetailPriorityTag = { name?: string; count?: number };

export type DetailSourcePriorityInput = {
  isAnime: boolean | undefined;
  bgmMatchedBy?: string | null;
  overrideActive?: boolean;
  overrideRating?: number;
  overrideDate?: string;
  bgmScore: number;
  bgmTotal: number;
  bgmDate: string;
  bgmTags: DetailPriorityTag[];
  bgmSummary: string;
  bgmCover: string;
  tmdbScore: number;
  tmdbVotes: number;
  tmdbDate: string;
  tmdbGenres: string[];
  multiSeason?: boolean;
  seasonVote?: number;
  seasonDate?: string;
  seasonOverview?: string;
  baseOverview: string;
  basePoster: string;
};

export type DetailSourcePriorityOutput = {
  /** 是否按 BGM 权限最大执行（动漫区 / 命中动漫动画标签 / 用户手动绑定 BGM） */
  bgmPrimary: boolean;
  ratingScore: number | null;
  ratingSource: "bgm" | "tmdb" | "none";
  ratingTotal: number;
  tags: DetailPriorityTag[];
  airDate: string;
  overview: string;
  poster: string;
};

/**
 * 详情页双源（BGM / TMDB）展示优先级裁决（纯函数）：
 * - 动漫区 / 命中动漫或动画标签 / 手动指定 BGM：`bgmPrimary = true`，BGM 权限最大；
 * - 其余剧集 / 电影：`bgmPrimary = false`，按 TMDB 的来，不被模糊匹配的 BGM 覆盖；
 * - TMDB 落空（无海报/无简介/无评分）时，允许按 BGM 完整兜底。
 */
export function resolveDetailSourcePriority(
  input: DetailSourcePriorityInput,
): DetailSourcePriorityOutput {
  const manualBgm = input.bgmMatchedBy === "manual";
  const bgmPrimary = input.isAnime === true || manualBgm;
  const allowBgmFallback = bgmPrimary || input.isAnime !== false;
  const tmdbTagObjs: DetailPriorityTag[] = input.tmdbGenres.map((g) => ({ name: g }));

  // 1. 评分
  let ratingScore: number | null = null;
  let ratingSource: "bgm" | "tmdb" | "none" = "none";
  let ratingTotal = 0;

  if (input.overrideActive && (input.overrideRating ?? 0) > 0) {
    ratingScore = input.overrideRating ?? 0;
    ratingSource = "tmdb";
    ratingTotal = input.tmdbVotes;
  } else if (bgmPrimary) {
    if (input.bgmScore > 0) {
      ratingScore = input.bgmScore;
      ratingSource = "bgm";
      ratingTotal = input.bgmTotal;
    } else if (input.multiSeason && (input.seasonVote ?? 0) > 0) {
      ratingScore = input.seasonVote ?? 0;
      ratingSource = "tmdb";
      ratingTotal = input.tmdbVotes;
    } else if (input.tmdbScore > 0) {
      ratingScore = input.tmdbScore;
      ratingSource = "tmdb";
      ratingTotal = input.tmdbVotes;
    }
  } else {
    // 其余剧集/电影：按 TMDB 的来
    if (input.multiSeason && (input.seasonVote ?? 0) > 0) {
      ratingScore = input.seasonVote ?? 0;
      ratingSource = "tmdb";
      ratingTotal = input.tmdbVotes;
    } else if (input.tmdbScore > 0) {
      ratingScore = input.tmdbScore;
      ratingSource = "tmdb";
      ratingTotal = input.tmdbVotes;
    } else if (allowBgmFallback && input.bgmScore > 0) {
      ratingScore = input.bgmScore;
      ratingSource = "bgm";
      ratingTotal = input.bgmTotal;
    }
  }

  // 2. 标签
  const tags: DetailPriorityTag[] = bgmPrimary
    ? input.bgmTags.length
      ? input.bgmTags
      : tmdbTagObjs
    : tmdbTagObjs.length
      ? tmdbTagObjs
      : allowBgmFallback
        ? input.bgmTags
        : [];

  // 3. 首播日期
  const airDate =
    (input.multiSeason && input.seasonDate ? input.seasonDate : "") ||
    (input.overrideActive && input.overrideDate ? input.overrideDate : "") ||
    (bgmPrimary
      ? input.bgmDate || input.tmdbDate
      : input.tmdbDate || (allowBgmFallback ? input.bgmDate : ""));

  // 4. 简介
  let overview = "";
  if (input.multiSeason && input.seasonOverview) {
    overview = input.seasonOverview;
  } else if (bgmPrimary && !input.overrideActive && input.bgmSummary) {
    overview = input.bgmSummary;
  } else if (input.baseOverview) {
    overview = input.baseOverview;
  } else if (allowBgmFallback && input.bgmSummary) {
    overview = input.bgmSummary;
  }

  // 5. 海报：已有 TMDB / 飞牛海报优先保留清晰度，TMDB 落空时由 BGM 封面无缝兜底
  const poster = input.basePoster || (allowBgmFallback ? input.bgmCover : "");

  return {
    bgmPrimary,
    ratingScore,
    ratingSource,
    ratingTotal,
    tags,
    airDate,
    overview,
    poster,
  };
}
