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

/** 判断当前条目是否属于动画类型：返回 true/false，类型信息缺失时返回 undefined。 */
export function detectIsAnime(
  data: Record<string, unknown> | null | undefined,
  tmdbGenres: string[],
): boolean | undefined {
  const all = [...tmdbGenres, ...pickGenres(data ?? null)].map((s) => s.trim().toLowerCase()).filter(Boolean);
  if (all.length === 0) return undefined;
  return all.some(
    (g) => g.includes("动画") || g.includes("动漫") || g.includes("番剧") || g === "animation" || g === "anime",
  );
}
