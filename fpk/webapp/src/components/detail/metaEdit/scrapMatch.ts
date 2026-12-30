/* 手动匹配数据解析、封面路径归一化与 TMDB/BGM 镜像补全。
   职责：
   1. 兼容解析飞牛 /v/api/v1/scrap/search 返回的封面、日期、简介、评分等字段；
   2. 把 TMDB 外链 / 单段 poster_path / Bangumi 外链 / NAS 相对路径统一转成可稳定加载的代理地址；
   3. 当飞牛搜索结果缺失封面或简介时，复用后端已有的 tmdb_mini_batch 与 metadata_search
      （走自建镜像与本地磁盘缓存）按 ID 或「标题 + 年份 + 类型」严格匹配补全，避免无图难辨。 */
import { invoke } from "@/platform";
import { bgmImg, imgUrl, pickImgStr, pickLargestImg, tmdbImg } from "../../../lib/images";

/** 飞牛搜索源枚举（仅用于 scrap/search 入参）。 */
export type ScrapSource = "title" | "tmdb_id" | "imdb_id";

/** 飞牛 scrap/search 单条命中（保留原样字段，兼容可能返回的封面/简介/评分）。 */
export type ScrapHit = {
  title?: string;
  original_title?: string;
  source?: string;
  source_id?: string;
  type?: string;
  first_air_date?: string;
  last_air_date?: string;
  release_date?: string;
  year?: string | number;
  number_of_seasons?: number;
  number_of_episodes?: number;
  overview?: string;
  vote_average?: number | string;
  poster?: string;
  poster_path?: string;
  posters?: unknown;
  cover?: string;
  cover_url?: string;
  thumb?: string;
  image?: string;
  img?: string;
  still_path?: string;
  tmdb_id?: string | number;
  imdb_id?: string;
  trim_id?: string;
  [key: string]: unknown;
};

/** 展示层使用的封面与辅助信息补全结果（不污染发给飞牛 rescrap 的原始字段）。 */
export type HitDisplayMeta = {
  poster?: string;
  fallbackPoster?: string;
  originalTitle?: string;
  overview?: string;
  rating?: number;
  year?: string;
  /** 是否来自飞牛自身字段（true 时允许写入本地覆盖；false 仅用于辅助辨识展示） */
  posterFromHit?: boolean;
};

type MirrorCandidate = {
  source: "tmdb" | "bgm";
  id: string;
  title: string;
  originalTitle?: string;
  year?: string;
  date?: string;
  overview?: string;
  rating?: number;
  poster?: string;
  subtitle?: string;
};

type MirrorSearchResp = {
  tmdb?: MirrorCandidate[];
  bgm?: MirrorCandidate[];
};

type MiniMetaItem = {
  tmdbId?: number;
  title?: string;
  originalTitle?: string;
  year?: string;
  date?: string;
  poster?: string;
  overview?: string;
  rating?: number;
};

const TMDB_ABS_RE = /^https?:\/\/image\.tmdb\.org\/t\/p\/[^/]+(\/.+)$/i;
const TMDB_SINGLE_FILE_RE = /^\/[^/]+\.(?:jpg|jpeg|png|webp)$/i;
const SYS_IMG_PREFIX = "/v/api/v1/sys/img";
const DESKTOP_FNTVIMG_RE = /^(?:http:\/\/fntvimg\.localhost|fntvimg:\/\/localhost)(\/.+)$/i;

/** 提取条目的 4 位年份（兼容剧集 first_air_date、电影 release_date 与 year）。 */
export function hitYear(hit: ScrapHit): string {
  const rawDate = String(hit.first_air_date || hit.release_date || "").trim();
  if (/^\d{4}/.test(rawDate)) return rawDate.slice(0, 4);
  const y = String(hit.year ?? "").trim();
  return /^\d{4}/.test(y) ? y.slice(0, 4) : "";
}

/** 提取条目的完整首播/上映日期。 */
export function hitDate(hit: ScrapHit): string {
  return String(hit.first_air_date || hit.release_date || "").trim();
}

/** 提取条目的数值评分（0 表示无评分）。 */
export function hitRating(hit: ScrapHit): number {
  const n = Number(hit.vote_average ?? 0);
  return Number.isFinite(n) && n > 0 ? n : 0;
}

/** 条目类型转中文展示标签。 */
export function hitTypeLabel(type?: string): string {
  const t = String(type ?? "").trim().toLowerCase();
  if (t === "tv" || t === "season" || t === "episode") return "剧集";
  if (t === "movie" || t === "film") return "电影";
  return type ? String(type) : "";
}

/** 把任意原始封面地址归一化为主地址 + 可选回退地址（适配 FPK 网页端代理轨）。 */
export function normalizePosterUrl(raw?: string | null): { primary: string; fallback?: string } {
  const s = String(raw ?? "").trim();
  if (!s) return { primary: "" };

  if (s.startsWith("/app/anibox/img")) {
    return { primary: s };
  }
  if (s.startsWith("https://tmdb.690075.xyz/img/")) {
    return { primary: imgUrl(s) };
  }

  // 兼容桌面自定义协议格式（转回 FPK 网页端代理轨，避免浏览器裂图）
  const desktopMatch = s.match(DESKTOP_FNTVIMG_RE);
  if (desktopMatch) {
    return { primary: imgUrl(desktopMatch[1]) };
  }

  const tmdbAbs = s.match(TMDB_ABS_RE);
  if (tmdbAbs) {
    return { primary: tmdbImg(tmdbAbs[1], "w342") };
  }

  if (s.includes("lain.bgm.tv")) {
    return { primary: bgmImg(s) };
  }

  if (s.startsWith(SYS_IMG_PREFIX)) {
    return { primary: imgUrl(s.slice(SYS_IMG_PREFIX.length)) };
  }

  if (s.startsWith("http://") || s.startsWith("https://")) {
    return { primary: s };
  }

  // 单段图片文件名（如 /abc123.jpg）大概率是 TMDB poster_path，也可能来自飞牛图片代理：主走镜像、失败回退 NAS。
  if (TMDB_SINGLE_FILE_RE.test(s)) {
    return {
      primary: tmdbImg(s, "w342"),
      fallback: imgUrl(s),
    };
  }

  return { primary: imgUrl(s) };
}

/** 直接从飞牛单条搜索结果中提取初始展示信息（同步、零网络）。 */
export function extractInitialDisplayMeta(hit: ScrapHit): HitDisplayMeta {
  const rawPoster =
    pickImgStr(hit as Record<string, unknown>, [
      "poster",
      "poster_path",
      "cover",
      "cover_url",
      "thumb",
      "image",
      "img",
      "still_path",
      "posters",
    ]) || pickLargestImg(hit.posters);
  const { primary, fallback } = normalizePosterUrl(rawPoster);
  const overview = String(hit.overview ?? "").trim();
  const originalTitle = String(hit.original_title ?? "").trim();
  const rating = hitRating(hit);
  const year = hitYear(hit);
  return {
    poster: primary || undefined,
    fallbackPoster: fallback,
    originalTitle: originalTitle || undefined,
    overview: overview || undefined,
    rating: rating > 0 ? rating : undefined,
    year: year || undefined,
    posterFromHit: Boolean(primary),
  };
}

/** 提取明确的数字 TMDB ID（绝不把飞牛 tt* / tm* 内部 trim_id 误判为 TMDB ID）。 */
export function extractTmdbId(hit: ScrapHit): number {
  const direct = String(hit.tmdb_id ?? "").trim();
  if (/^\d+$/.test(direct)) return Number(direct);

  const sid = String(hit.source_id ?? "").trim();
  if (String(hit.source ?? "").trim().toLowerCase() === "tmdb_id" && /^\d+$/.test(sid)) {
    return Number(sid);
  }
  return 0;
}

/** 标题归一化：统一全角/大小写并去掉常见标点与空白，用于精准消歧。 */
export function normalizeTitleForMatch(input: string): string {
  return input
    .normalize("NFKC")
    .toLowerCase()
    .replace(/[\s\-_.:：·•・,，。!！?？'"“”‘’()（）\[\]【】《》<>~/\\]+/g, "");
}

function bigramDice(a: string, b: string): number {
  if (!a || !b) return 0;
  if (a === b) return 1;
  if (a.length < 2 || b.length < 2) {
    return a.includes(b) || b.includes(a) ? 0.6 : 0;
  }
  const counts = new Map<string, number>();
  for (let i = 0; i < a.length - 1; i++) {
    const g = a.slice(i, i + 2);
    counts.set(g, (counts.get(g) ?? 0) + 1);
  }
  let overlap = 0;
  for (let i = 0; i < b.length - 1; i++) {
    const g = b.slice(i, i + 2);
    const c = counts.get(g) ?? 0;
    if (c > 0) {
      overlap += 1;
      counts.set(g, c - 1);
    }
  }
  return (2 * overlap) / (a.length - 1 + (b.length - 1));
}

function hitIsMovie(hit: ScrapHit, fallbackType?: "Movie" | "TV"): boolean {
  const t = String(hit.type || fallbackType || "").trim().toLowerCase();
  return t === "movie" || t === "film";
}

function candIsMovie(cand: MirrorCandidate): boolean | null {
  const sub = String(cand.subtitle ?? "").trim().toLowerCase();
  if (sub.includes("电影") || sub.includes("剧场版") || sub === "movie") return true;
  if (sub.includes("剧集") || sub === "tv" || sub === "web" || sub === "ova") return false;
  return null;
}

function hitLooksAnime(hit: ScrapHit): boolean | undefined {
  const trim = String(hit.trim_id ?? "").trim();
  if (/^(?:bg|bgm)\d+$/i.test(trim)) return true;
  const src = String(hit.source ?? "").trim().toLowerCase();
  if (src === "bgm" || src === "bangumi") return true;
  const rawGenres = (hit as Record<string, unknown>).genres;
  const genres: string[] = Array.isArray(rawGenres)
    ? rawGenres
        .map((g) => String(typeof g === "string" ? g : (g as { name?: unknown })?.name ?? ""))
        .filter(Boolean)
    : [];
  if (genres.length > 0) {
    return genres.some((g) => {
      const s = g.trim().toLowerCase();
      return s.includes("动画") || s.includes("动漫") || s.includes("番剧") || s === "animation" || s === "anime";
    });
  }
  return undefined;
}

/**
 * 计算一条飞牛结果与镜像候选的匹配度（低于 60 不采纳，宁缺毋滥）。
 * - `preferBgm === true`（动漫区 / 命中动漫动画标签）：优先 BGM（+12）；
 * - `preferBgm === false`（其余剧集 / 电影）：优先 TMDB（+8）；
 * - `preferBgm === undefined`：先从 hit 自身标签探测，仍未知时温和偏向 TMDB（+2）。
 */
export function scoreMirrorCandidate(
  hit: ScrapHit,
  cand: MirrorCandidate,
  fallbackType?: "Movie" | "TV",
  preferBgm?: boolean,
): number {
  const hTitles = [hit.title, hit.original_title]
    .map((s) => normalizeTitleForMatch(String(s ?? "")))
    .filter(Boolean);
  const cTitles = [cand.title, cand.originalTitle]
    .map((s) => normalizeTitleForMatch(String(s ?? "")))
    .filter(Boolean);
  if (!hTitles.length || !cTitles.length) return 0;

  let titleScore = 0;
  for (const ht of hTitles) {
    for (const ct of cTitles) {
      if (ht === ct) {
        titleScore = Math.max(titleScore, 100);
        continue;
      }
      const minLen = Math.min(ht.length, ct.length);
      const maxLen = Math.max(ht.length, ct.length);
      if (minLen >= 2 && (ht.includes(ct) || ct.includes(ht)) && minLen / maxLen >= 0.45) {
        titleScore = Math.max(titleScore, 68);
        continue;
      }
      const dice = bigramDice(ht, ct);
      if (dice >= 0.55) {
        titleScore = Math.max(titleScore, Math.round(dice * 78));
      }
    }
  }
  if (titleScore < 45) return 0;

  let total = titleScore;

  // 年份一致加分，跨度过大显著扣分（避免同名老版/新版互贴封面）
  const hy = Number(hitYear(hit));
  const cy = Number((cand.year || (cand.date ?? "").slice(0, 4) || "").trim());
  if (hy >= 1900 && cy >= 1900) {
    const diff = Math.abs(hy - cy);
    if (diff === 0) total += 25;
    else if (diff === 1) total += 10;
    else if (diff >= 3) total -= 30;
  }

  // 类型（剧集 / 电影）一致性
  const cm = candIsMovie(cand);
  if (cm !== null) {
    const hm = hitIsMovie(hit, fallbackType);
    total += hm === cm ? 12 : -15;
  }

  if (cand.poster) total += 4;
  const wantBgm = preferBgm !== undefined ? preferBgm : hitLooksAnime(hit);
  if (wantBgm === true) {
    if (cand.source === "bgm") total += 12;
  } else if (wantBgm === false) {
    if (cand.source === "tmdb") total += 8;
  } else if (cand.source === "tmdb") {
    total += 2;
  }
  return total;
}

function mergeCandidate(base: HitDisplayMeta, cand: MirrorCandidate): HitDisplayMeta {
  const poster = base.poster || (cand.poster ? normalizePosterUrl(cand.poster).primary : undefined);
  return {
    ...base,
    poster,
    originalTitle: base.originalTitle || (cand.originalTitle || undefined),
    overview: base.overview || (cand.overview?.trim() || undefined),
    rating: base.rating || (typeof cand.rating === "number" && cand.rating > 0 ? cand.rating : undefined),
    year: base.year || (cand.year || (cand.date ?? "").slice(0, 4) || undefined),
  };
}

function pickBestCandidate(
  hit: ScrapHit,
  candidates: MirrorCandidate[],
  fallbackType?: "Movie" | "TV",
  preferBgm?: boolean,
): MirrorCandidate | null {
  let best: MirrorCandidate | null = null;
  let bestScore = 59; // 阈值 >= 60
  for (const cand of candidates) {
    const sc = scoreMirrorCandidate(hit, cand, fallbackType, preferBgm);
    if (sc > bestScore) {
      bestScore = sc;
      best = cand;
    }
  }
  return best;
}

function withTimeout<T>(p: Promise<T>, ms: number, fallback: T): Promise<T> {
  return new Promise<T>((resolve) => {
    const timer = window.setTimeout(() => resolve(fallback), ms);
    p.then(
      (v) => {
        window.clearTimeout(timer);
        resolve(v);
      },
      () => {
        window.clearTimeout(timer);
        resolve(fallback);
      },
    );
  });
}

async function fetchMirrorCandidates(
  query: string,
  mediaType?: "tv" | "movie" | null,
): Promise<MirrorCandidate[]> {
  const q = query.trim();
  if (!q) return [];
  const resp = await withTimeout(
    invoke<MirrorSearchResp>("metadata_search", {
      query: q,
      mediaType: mediaType ?? null,
    }),
    8000,
    {} as MirrorSearchResp,
  );
  const tmdb = Array.isArray(resp?.tmdb) ? resp.tmdb : [];
  const bgm = Array.isArray(resp?.bgm) ? resp.bgm : [];
  return [...tmdb, ...bgm];
}

/**
 * 为飞牛 scrap/search 命中列表异步补全缺失的封面、原名、评分与简介。
 * 优先级：① 精确 TMDB ID → tmdb_mini_batch；② 关键词 → metadata_search；③ 独立标题兜底（最多 4 个）。
 * 每完成一轮立即通过 onProgress 增量回调，避免前端干等「补全封面中」。
 */
export async function enrichScrapHits(
  hits: ScrapHit[],
  initial: HitDisplayMeta[],
  opts: {
    keyword: string;
    source: ScrapSource;
    targetType: "Movie" | "TV";
    preferBgm?: boolean;
    isStale: () => boolean;
    onProgress?: (partial: HitDisplayMeta[]) => void;
  },
): Promise<HitDisplayMeta[]> {
  const out = initial.map((m) => ({ ...m }));
  if (!hits.length) return out;

  const emitProgress = () => {
    if (!opts.isStale() && opts.onProgress) {
      opts.onProgress(out.map((m) => ({ ...m })));
    }
  };

  // ① 精确 TMDB ID 批量补全（复用 30 天磁盘缓存；不再误把 tm* trim_id 送去查）
  const tmdbBatchItems: { mediaType: "tv" | "movie"; tmdbId: number }[] = [];
  const tmdbIndexMap = new Map<number, string>();
  const kwNum = opts.source === "tmdb_id" && /^\d+$/.test(opts.keyword.trim()) ? Number(opts.keyword.trim()) : 0;

  hits.forEach((h, idx) => {
    if (out[idx].poster && out[idx].overview) return;
    let tid = extractTmdbId(h);
    if (!tid && kwNum > 0 && hits.length === 1) tid = kwNum;
    if (tid > 0) {
      const mt: "tv" | "movie" = hitIsMovie(h, opts.targetType) ? "movie" : "tv";
      tmdbBatchItems.push({ mediaType: mt, tmdbId: tid });
      tmdbIndexMap.set(idx, `${mt}:${tid}`);
    }
  });

  if (tmdbBatchItems.length > 0 && !opts.isStale()) {
    const batch = await withTimeout(
      invoke<Record<string, MiniMetaItem>>("tmdb_mini_batch", {
        items: tmdbBatchItems,
      }),
      8000,
      {} as Record<string, MiniMetaItem>,
    );
    if (opts.isStale()) return out;
    let changed = false;
    tmdbIndexMap.forEach((key, idx) => {
      const meta = batch?.[key];
      if (!meta) return;
      const poster = meta.poster ? tmdbImg(meta.poster, "w342") : undefined;
      out[idx] = {
        ...out[idx],
        poster: out[idx].poster || poster,
        originalTitle: out[idx].originalTitle || meta.originalTitle || undefined,
        overview: out[idx].overview || meta.overview?.trim() || undefined,
        rating: out[idx].rating || (typeof meta.rating === "number" && meta.rating > 0 ? meta.rating : undefined),
        year: out[idx].year || meta.year || undefined,
      };
      changed = true;
    });
    if (changed) emitProgress();
  }

  // 判断哪些条目还需要镜像补全（缺封面）
  const needsEnrich = (idx: number) => !out[idx].poster;
  if (!hits.some((_, i) => needsEnrich(i)) || opts.isStale()) return out;

  // ② 关键词走自建 TMDB + Bangumi 镜像搜索一轮批量匹配
  const kw = opts.keyword.trim();
  if (opts.source === "title" && kw) {
    const candidates = await fetchMirrorCandidates(kw, null);
    if (opts.isStale()) return out;
    if (candidates.length > 0) {
      let changed = false;
      hits.forEach((h, idx) => {
        if (!needsEnrich(idx)) return;
        const best = pickBestCandidate(h, candidates, opts.targetType, opts.preferBgm);
        if (best) {
          out[idx] = mergeCandidate(out[idx], best);
          changed = true;
        }
      });
      if (changed) emitProgress();
    }
  }

  // ③ 前 8 条里若仍有缺失封面且标题与原关键词不同，最多补查 4 个独立标题，边回边渲染
  if (opts.isStale()) return out;
  const normKw = normalizeTitleForMatch(kw);
  const extraQueries: string[] = [];
  const seenNorm = new Set<string>(opts.source === "title" && normKw ? [normKw] : []);

  for (let i = 0; i < Math.min(hits.length, 8); i++) {
    if (!needsEnrich(i)) continue;
    const t = String(hits[i].title ?? "").trim();
    const nt = normalizeTitleForMatch(t);
    if (!t || !nt || seenNorm.has(nt)) continue;
    seenNorm.add(nt);
    extraQueries.push(t);
    if (extraQueries.length >= 4) break;
  }

  if (extraQueries.length > 0 && !opts.isStale()) {
    await Promise.all(
      extraQueries.map(async (q) => {
        const cands = await fetchMirrorCandidates(q, null);
        if (opts.isStale() || !cands.length) return;
        let changed = false;
        hits.forEach((h, idx) => {
          if (!needsEnrich(idx)) return;
          const best = pickBestCandidate(h, cands, opts.targetType, opts.preferBgm);
          if (best) {
            out[idx] = mergeCandidate(out[idx], best);
            changed = true;
          }
        });
        if (changed) emitProgress();
      }),
    );
  }

  return out;
}
