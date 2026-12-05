/* 演职人员页数据模型与请求层：
 * 负责 TMDB / Bangumi 人物资料拉取与归一化、媒体库入库批量比对、
 * 作品按「库内已有 / 更多参演（库内无）」分区与背景图挑选。 */
import { invoke } from "@/platform";
import { bgmImg, tmdbImg } from "../../lib/images";
import type { MediaItem, PersonInfo, PersonSource, PersonTarget, PersonWork } from "../../types";

export type WorkMediaFilter = "all" | "series" | "movie";

export type LibraryMatchEntry = {
  guid: string;
  item?: MediaItem;
};

export type StockMatchState = {
  state: "idle" | "loading" | "ok" | "fail";
  matches: Map<string, LibraryMatchEntry>;
};

export const DEPARTMENT_CN: Record<string, string> = {
  Acting: "演员",
  Directing: "导演",
  Writing: "编剧",
  Production: "制片",
  Camera: "摄影",
  Editing: "剪辑",
  Art: "美术",
  Sound: "音效",
  "Costume & Make-Up": "服装化妆",
  "Visual Effects": "特效",
  Lighting: "灯光",
  Crew: "制作",
};

export const GENDER_CN: Record<number, string> = {
  1: "女",
  2: "男",
  3: "非二元",
};

/** 作品稳定键：与去重口径一致，用于把后端入库匹配结果映射回卡片。 */
export function workKey(w: PersonWork): string {
  return w.tmdbId ? `t${w.tmdbId}` : w.bgmId ? `b${w.bgmId}` : `${w.title}|${w.year ?? ""}`;
}

/** 作品媒体类型归桶（电影 / 剧集 / 其他）。 */
export function bucketOf(w: PersonWork): WorkMediaFilter {
  if (w.mediaType === "movie") return "movie";
  if (w.mediaType === "tv" || w.mediaType === "anime") return "series";
  if (w.mediaType === "real") {
    const t = String(w.title || "");
    const hasEpisodeInfo = /第\s*\d+\s*[集话話期]|S\d+\s*E\d+|\bEP?\s*\d+|\b\d+\s*集/i.test(t);
    return Number(w.subjectType) === 6 && !hasEpisodeInfo ? "movie" : "series";
  }
  return "all";
}

/** 解析演职人员头像 URL（支持 TMDB 相对路径、完整 URL、Bangumi 相对路径）。 */
export function profileUrl(source: PersonSource, p?: string): string {
  const s = String(p ?? "").trim();
  if (!s) return "";
  if (s.startsWith("http") || s.startsWith("fntvimg://") || s.startsWith("artwork://") || s.startsWith("/app/")) return s;
  if (source === "tmdb") return tmdbImg(s, "w500");
  return bgmImg(s);
}

/** 作品去重（TMDB 同一 id / BGM 同一 id 只保留一次；无 id 时用标题+年份兜底）。 */
export function dedupeWorks(works: PersonWork[]): PersonWork[] {
  const seen = new Set<string>();
  const out: PersonWork[] = [];
  for (const w of works) {
    const key = workKey(w);
    if (seen.has(key)) continue;
    seen.add(key);
    out.push(w);
  }
  return out;
}

/** 按出生/逝世日期计算年龄文案（格式不合法则返回空串）。 */
export function formatLifespan(birthday?: string, deathday?: string): string {
  const b = String(birthday ?? "").trim();
  const d = String(deathday ?? "").trim();
  if (!b) return "";
  const bm = /^(\d{4})-(\d{1,2})-(\d{1,2})/.exec(b);
  if (!bm) return d ? `${b} — ${d}` : b;
  const by = Number(bm[1]);
  const bmo = Number(bm[2]);
  const bd = Number(bm[3]);
  if (d) {
    const dm = /^(\d{4})-(\d{1,2})-(\d{1,2})/.exec(d);
    if (dm) {
      let age = Number(dm[1]) - by;
      if (Number(dm[2]) < bmo || (Number(dm[2]) === bmo && Number(dm[3]) < bd)) age -= 1;
      return age > 0 && age < 130 ? `${b} — ${d}（享年 ${age} 岁）` : `${b} — ${d}`;
    }
    return `${b} — ${d}`;
  }
  const now = new Date();
  let age = now.getFullYear() - by;
  const curM = now.getMonth() + 1;
  const curD = now.getDate();
  if (curM < bmo || (curM === bmo && curD < bd)) age -= 1;
  return age > 0 && age < 130 ? `${b}（${age} 岁）` : b;
}

/** 挑选首屏氛围背景图：优先取代表作的横图剧照（w1280），无则降级到头像柔焦背景。 */
export function pickHeroBackdrop(info: PersonInfo | null, fallbackAvatar: string): {
  src: string;
  isAvatarFallback: boolean;
} {
  if (info) {
    for (const w of info.works) {
      const bd = String(w.backdrop ?? "").trim();
      if (bd) {
        return {
          src: bd.startsWith("http") ? bd : tmdbImg(bd, "w1280"),
          isAvatarFallback: false,
        };
      }
    }
    if (info.profile) {
      return { src: info.profile, isAvatarFallback: true };
    }
  }
  if (fallbackAvatar) {
    return { src: fallbackAvatar, isAvatarFallback: true };
  }
  return { src: "", isAvatarFallback: false };
}

function normalizeTmdb(raw: Record<string, unknown>): PersonInfo {
  const works = Array.isArray(raw.works) ? (raw.works as PersonWork[]) : [];
  const genderNum = Number(raw.gender ?? 0);
  const aka = Array.isArray(raw.alsoKnownAs)
    ? (raw.alsoKnownAs as unknown[]).map((x) => String(x ?? "").trim()).filter(Boolean)
    : [];
  return {
    source: "tmdb",
    id: Number(raw.tmdbId ?? raw.id ?? 0) || 0,
    name: String(raw.name ?? ""),
    originalName: String(raw.originalName ?? ""),
    profile: profileUrl("tmdb", String(raw.profile ?? "")),
    biography: String(raw.biography ?? ""),
    birthday: String(raw.birthday ?? ""),
    deathday: String(raw.deathday ?? ""),
    placeOfBirth: String(raw.placeOfBirth ?? ""),
    knownFor: String(raw.knownFor ?? ""),
    gender: Number.isFinite(genderNum) ? genderNum : 0,
    alsoKnownAs: aka,
    works: dedupeWorks(works.filter((w) => w && w.title)),
  };
}

function normalizeBgm(
  raw: Record<string, unknown>,
  worksFromList: PersonWork[] | null,
): PersonInfo {
  const imgs = (raw.images ?? {}) as Record<string, string>;
  const rawWorks =
    worksFromList && worksFromList.length
      ? worksFromList
      : Array.isArray(raw.works)
        ? (raw.works as PersonWork[])
        : [];
  const rawBlood = raw.bloodType;
  const bloodText =
    typeof rawBlood === "string"
      ? rawBlood.trim()
      : typeof rawBlood === "number" && rawBlood > 0
        ? ({ 1: "A", 2: "B", 3: "AB", 4: "O" } as Record<number, string>)[rawBlood] || ""
        : "";
  return {
    source: "bgm",
    id: Number(raw.bgmId ?? raw.id ?? 0) || 0,
    name: String(raw.name ?? ""),
    originalName: String(raw.originalName ?? ""),
    profile: profileUrl("bgm", imgs.large || imgs.medium || imgs.grid || imgs.small),
    summary: String(raw.summary ?? ""),
    birthday: String(raw.birth ?? ""),
    bloodType: bloodText,
    career: Array.isArray(raw.career) ? (raw.career as string[]) : [],
    works: dedupeWorks(rawWorks.filter((w) => w && w.title)),
  };
}

/** 加载演职人员详情与全部参演作品（TMDB 支持无 id 时按姓名自动兜底检索）。 */
export async function loadPerson(target: PersonTarget): Promise<PersonInfo> {
  if (target.source === "tmdb") {
    const raw = await invoke<Record<string, unknown>>("tmdb_person", {
      arg: {
        id: target.id > 0 ? target.id : undefined,
        name: target.name,
      },
    });
    return normalizeTmdb(raw ?? {});
  }
  const [info, worksRes] = await Promise.all([
    invoke<Record<string, unknown>>("bgm_person", { arg: { id: target.id } }),
    invoke<Record<string, unknown>>("bgm_person_works", { arg: { id: target.id } }).catch(() => null),
  ]);
  const list = worksRes && Array.isArray(worksRes.works) ? (worksRes.works as PersonWork[]) : null;
  return normalizeBgm(info ?? {}, list);
}

/** 批量匹配媒体库内已有作品，返回 workKey → { guid, item } 映射。 */
export async function matchLibraryWorks(
  works: PersonWork[],
): Promise<Map<string, LibraryMatchEntry>> {
  const res = await invoke<{
    owned?: boolean[];
    guids?: (string | null)[];
    items?: (MediaItem | null)[];
  }>("match_library_works", {
    arg: {
      works: works.map((w) => ({
        tmdbId: w.tmdbId ?? null,
        bgmId: w.bgmId ?? null,
        title: w.title ?? "",
        originalTitle: w.originalTitle ?? "",
        year: w.year ?? null,
        mediaType: w.mediaType,
      })),
    },
  });
  const map = new Map<string, LibraryMatchEntry>();
  const flags = Array.isArray(res?.owned) ? res.owned : [];
  const guids = Array.isArray(res?.guids) ? res.guids : [];
  const items = Array.isArray(res?.items) ? res.items : [];
  works.forEach((w, i) => {
    if (!flags[i]) return;
    const guid = String(guids[i] ?? items[i]?.guid ?? "").trim();
    const item = items[i] && items[i]?.guid ? (items[i] as MediaItem) : undefined;
    map.set(workKey(w), { guid, item });
  });
  return map;
}

/** 将作品列表拆分为「库内已有的参演作品」与「库内无的更多参演作品」。 */
export function partitionWorks(
  works: PersonWork[],
  matches: Map<string, LibraryMatchEntry>,
): { inLibrary: PersonWork[]; moreWorks: PersonWork[] } {
  const inLibrary: PersonWork[] = [];
  const moreWorks: PersonWork[] = [];
  for (const w of works) {
    const hit = matches.get(workKey(w));
    if (hit) {
      inLibrary.push({
        ...w,
        libraryGuid: hit.guid || undefined,
        libraryItem: hit.item,
      });
    } else {
      moreWorks.push(w);
    }
  }
  return { inLibrary, moreWorks };
}
