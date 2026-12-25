import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type Dispatch,
  type MutableRefObject,
  type SetStateAction,
} from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  detectIsAnime,
  extractBgmAnchorId,
  extractOriginalTitle,
  parseBgmDetailMeta,
} from "./bgmMeta";
import { BGM_PAGE, bgmList, fnosCast, pickGenres } from "./helpers";
import { pick } from "../../lib/format";
import { imgUrl } from "../../lib/images";
import { showAppToast } from "../../lib/metaApply";
import {
  clearCachedTmdb,
  getCachedTmdb,
  getCachedTmdbId,
  rememberTmdbId,
  setCachedTmdb,
} from "./detailVisualCache";
import { looksLikeSeason, seasonLabelOf, STILL_RETRY_COOLDOWN_MS } from "./episodeUtils";
import type { TmdbAnchor } from "./useDetailMedia";
import type { TmdbRecommendation } from "./tabs/RelatedTab";
import type {
  BgmCharacter,
  BgmComment,
  BgmEpisodeRow,
  BgmMatch,
  BgmPerson,
  BgmRelated,
  BgmReview,
  Episode,
  MediaItem,
  Season,
  TmdbCreditPerson,
  TmdbCredits,
} from "../../types";

/**
 * 详情页外部元数据 Hook（TMDB + Bangumi + 跨站桥接 + 季度剧照 + 单集简介回填 + 4 个懒加载分栏）。
 * 含 bgmEpochRef 竞态保护，防止快切条目/切季时翻页慢包串写新条目列表。
 */
export function useDetailExternalMeta({
  base,
  data,
  dataReady,
  isSeries,
  noFnOS,
  tmdbAnchor,
  seasons,
  seasonIdx,
  multiSeason,
  seasonGuid,
  seasonNo,
  bgmSeasonKey,
  episodes,
  setEpisodes,
  tab,
  syncBgmRef,
}: {
  base: MediaItem;
  data: Record<string, unknown> | null;
  dataReady: boolean;
  isSeries: boolean;
  noFnOS: boolean;
  tmdbAnchor: TmdbAnchor;
  seasons: Season[];
  seasonIdx: number;
  multiSeason: boolean;
  seasonGuid: string;
  seasonNo: number;
  bgmSeasonKey: string;
  episodes: Episode[];
  setEpisodes: Dispatch<SetStateAction<Episode[]>>;
  tab: string;
  syncBgmRef: MutableRefObject<boolean>;
}) {
  const mountedRef = useRef(true);
  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  /* TMDB 状态 */
  const [tmdb, setTmdb] = useState<Record<string, unknown> | null>(() => getCachedTmdb(base.guid));
  const [tmdbDone, setTmdbDone] = useState<boolean>(() => Boolean(getCachedTmdb(base.guid)));
  const [tmdbHist, setTmdbHist] = useState<Record<string, number> | null>(null);
  const [credits, setCredits] = useState<TmdbCredits | null>(null);
  const [creditsErr, setCreditsErr] = useState("");
  const [creditsBusy, setCreditsBusy] = useState(false);
  const [creditsNonce, setCreditsNonce] = useState(0);
  const creditsLoadedRef = useRef(false);
  const creditsForceRef = useRef(false);
  const tmdbForceRef = useRef(false);
  const stillsForceRef = useRef(false);
  const [tmdbTick, setTmdbTick] = useState(0);

  /* 单集 TMDB 季度剧照映射 */
  const [seasonStills, setSeasonStills] = useState<Record<string, Record<number, string>>>({});
  const stillReqRef = useRef<Map<string, { sig: string; at: number }>>(new Map());

  /* Bangumi 匹配与 4 个分栏懒加载状态 */
  const [bgm, setBgm] = useState<BgmMatch | null>(null);
  const bgmRef = useRef<BgmMatch | null>(null);
  const bgmEpochRef = useRef(0);
  const bgmSeasonMatchedRef = useRef(false);
  const [, setBgmProbed] = useState(false);
  const [bgmSub, setBgmSub] = useState<Record<string, unknown> | null>(null);
  const [bgmEps, setBgmEps] = useState<BgmEpisodeRow[]>([]);
  const [bgmReloadNonce, setBgmReloadNonce] = useState(0);
  const [bgmMatchBusy, setBgmMatchBusy] = useState(false);
  const [bgmMatchErr, setBgmMatchErr] = useState("");
  const bgmTmdbRetryRef = useRef("");
  const [animeBanner, setAnimeBanner] = useState("");
  const animeBridgeGuidRef = useRef("");
  const bgmInflightRef = useRef<{ key: string; promise: Promise<BgmMatch | null> } | null>(null);

  const [comments, setComments] = useState<BgmComment[]>([]);
  const [commentsErr, setCommentsErr] = useState("");
  const [commentsBusy, setCommentsBusy] = useState(false);
  const [commentsMoreBusy, setCommentsMoreBusy] = useState(false);
  const [commentsDone, setCommentsDone] = useState(false);
  const [commentsNonce, setCommentsNonce] = useState(0);
  const commentsOffset = useRef(0);
  const commentsBusyRef = useRef(false);
  const commentsDoneRef = useRef(false);

  const [reviews, setReviews] = useState<BgmReview[]>([]);
  const [reviewsErr, setReviewsErr] = useState("");
  const [reviewsBusy, setReviewsBusy] = useState(false);
  const [reviewsMoreBusy, setReviewsMoreBusy] = useState(false);
  const [reviewsDone, setReviewsDone] = useState(false);
  const [reviewsNonce, setReviewsNonce] = useState(0);
  const reviewsOffset = useRef(0);
  const reviewsBusyRef = useRef(false);
  const reviewsDoneRef = useRef(false);

  const [chars, setChars] = useState<BgmCharacter[]>([]);
  const [persons, setPersons] = useState<BgmPerson[]>([]);
  const [moreErr, setMoreErr] = useState("");
  const [moreBusy, setMoreBusy] = useState(false);
  const [moreNonce, setMoreNonce] = useState(0);
  const [moreProbed, setMoreProbed] = useState(false);
  const moreLoadedRef = useRef(false);

  const [related, setRelated] = useState<BgmRelated[]>([]);
  const [relatedErr, setRelatedErr] = useState("");
  const [relatedBusy, setRelatedBusy] = useState(false);
  const [relatedNonce, setRelatedNonce] = useState(0);
  const relatedLoadedRef = useRef(false);

  const forceRefreshTmdbAndCredits = useCallback(() => {
    clearCachedTmdb(base.guid);
    creditsLoadedRef.current = false;
    creditsForceRef.current = true;
    tmdbForceRef.current = true;
    stillsForceRef.current = true;
    stillReqRef.current.clear();
    setCreditsNonce((n) => n + 1);
    setTmdbTick((n) => n + 1);
  }, [base.guid]);

  const bgmSeriesSubjectId = extractBgmAnchorId(data, base);
  const bgmCurrentSubjectId = Number(bgm?.subject_id ?? 0) || 0;
  const bgmMappingAllowed =
    !multiSeason ||
    seasonNo === 1 ||
    (bgmSeasonMatchedRef.current &&
      bgmCurrentSubjectId > 0 &&
      bgmCurrentSubjectId !== bgmSeriesSubjectId);

  /* 单飞去重的 Bangumi 定位 */
  const resolveBgm = useCallback(
    async (forceMatch = false): Promise<BgmMatch | null> => {
      const cached = bgmRef.current;
      if (cached && !forceMatch) return cached;
      const flightKey = `${base.guid}:${bgmSeasonKey}`;
      if (!forceMatch && bgmInflightRef.current?.key === flightKey) {
        return bgmInflightRef.current.promise;
      }
      const epoch = bgmEpochRef.current;
      const run = (async (): Promise<BgmMatch | null> => {
        setBgmMatchBusy(true);
        setBgmMatchErr("");
        try {
          const d = data ?? {};
          const seriesTitle = String(pick(d, ["tvTitle", "title"]) ?? base.title).trim() || base.title;
          const origTitle = extractOriginalTitle(d, tmdb, seriesTitle);
          const tmdbGenreList: string[] = Array.isArray(tmdb?.genres)
            ? (tmdb?.genres as unknown[]).map((x) => String(x))
            : [];
          const isAnime = detectIsAnime(d, tmdbGenreList, base);
          const anchorId = extractBgmAnchorId(d, base);
          if (isAnime === false && anchorId <= 0 && !forceMatch) {
            if (epoch === bgmEpochRef.current) {
              bgmSeasonMatchedRef.current = false;
              bgmRef.current = null;
              setBgm(null);
            }
            return null;
          }
          const currentSeason = seasons[seasonIdx];
          const seasonEpCount =
            Number(currentSeason?.number_of_episodes ?? currentSeason?.local_number_of_episodes ?? 0) ||
            episodes.length ||
            Number(base.number_of_episodes ?? base.local_number_of_episodes ?? 0) ||
            null;

          let m: BgmMatch | null = null;
          let seasonMatched = false;

          if (multiSeason && seasonNo > 1) {
            const sn = seasons[seasonIdx];
            const rawSeasonTitle = String(sn?.title ?? "").trim();
            const label = seasonLabelOf(sn, seasonIdx).no;
            const isGeneric =
              !rawSeasonTitle || /^第\s*\d+\s*季$/.test(rawSeasonTitle) || rawSeasonTitle === label;
            const query = isGeneric
              ? `${seriesTitle} ${label}`
              : rawSeasonTitle.includes(seriesTitle)
                ? rawSeasonTitle
                : `${seriesTitle} ${rawSeasonTitle}`;
            const year =
              String(sn?.release_date || sn?.air_date || "").slice(0, 4) ||
              String(base.release_date || "").slice(0, 4) ||
              null;

            if (anchorId > 0 && seasonNo <= 5 && !forceMatch) {
              try {
                let curId = anchorId;
                let stepHit: BgmRelated | null = null;
                for (let step = 2; step <= seasonNo; step++) {
                  const rels = bgmList<BgmRelated>(await invoke<BgmRelated[]>("bgm_related", { id: curId }));
                  const sequels = rels.filter(
                    (r) => String(r.relation ?? "").includes("续集") && Number(r.id) > 0,
                  );
                  if (!sequels.length) {
                    stepHit = null;
                    break;
                  }
                  const pickedRel =
                    (step === seasonNo &&
                      sequels.find((r) => looksLikeSeason(`${r.name ?? ""} ${r.name_cn ?? ""}`, seasonNo))) ||
                    sequels[0];
                  curId = Number(pickedRel.id);
                  stepHit = pickedRel;
                }
                if (stepHit && Number(stepHit.id) > 0) {
                  m = {
                    subject_id: Number(stepHit.id),
                    name: stepHit.name,
                    name_cn: stepHit.name_cn,
                    matched_by: "sequel-chain",
                  };
                  seasonMatched = true;
                }
              } catch {
                /* 续集链失败 → 回落关键字匹配 */
              }
            }

            if (!m) {
              const seasonOrig = origTitle ? `${origTitle} Season ${seasonNo}` : null;
              try {
                const r = await invoke<BgmMatch | null>("bgm_match", {
                  query,
                  year,
                  mediaType: base.type ?? null,
                  cacheKey: seasonGuid || `season-${seasonNo}`,
                  originalTitle: seasonOrig,
                  episodeCount: seasonEpCount,
                  isAnime: isAnime ?? null,
                  force: forceMatch || null,
                });
                if (r && r.subject_id) {
                  const nm = `${r.name ?? ""} ${r.name_cn ?? ""}`;
                  const distinctFromSeries = anchorId > 0 && r.subject_id !== anchorId;
                  seasonMatched =
                    distinctFromSeries || r.matched_by === "manual" || looksLikeSeason(nm, seasonNo);
                  m = r;
                }
              } catch {
                /* 季匹配失败 → 回落剧根匹配 */
              }
            }
          }

          if (!m) {
            if (anchorId > 0 && (!multiSeason || seasonNo <= 1)) {
              m = { subject_id: anchorId, matched_by: "anchor" };
            } else {
              const r = await invoke<BgmMatch | null>("bgm_match", {
                query: seriesTitle,
                year: String(base.release_date || "").slice(0, 4) || null,
                mediaType: base.type ?? null,
                cacheKey: base.guid,
                originalTitle: origTitle || null,
                episodeCount: seasonEpCount,
                isAnime: isAnime ?? null,
                force: forceMatch || null,
              });
              m = r && r.subject_id ? r : null;
            }
          }
          if (epoch === bgmEpochRef.current && mountedRef.current) {
            bgmSeasonMatchedRef.current = seasonMatched;
            bgmRef.current = m;
            setBgm(m);
          }
          return m;
        } catch (e) {
          if (epoch === bgmEpochRef.current && mountedRef.current) setBgmMatchErr(String(e));
          throw e;
        } finally {
          if (epoch === bgmEpochRef.current && mountedRef.current) setBgmMatchBusy(false);
          if (bgmInflightRef.current?.key === flightKey) bgmInflightRef.current = null;
        }
      })();

      bgmInflightRef.current = { key: flightKey, promise: run };
      return run;
    },
    [base, data, tmdb, multiSeason, seasonIdx, seasons, seasonGuid, seasonNo, episodes.length, bgmSeasonKey],
  );

  /* 单集封面兜底：TMDB 季度剧照（补 alive 保护与切条目清理） */
  useEffect(() => {
    setSeasonStills({});
    stillReqRef.current.clear();
  }, [base.guid]);

  useEffect(() => {
    if (!isSeries || noFnOS || episodes.length === 0) return;
    const missingNums = episodes
      .map((ep, i) => ({ ep, num: Number(ep.episode_number ?? i + 1) }))
      .filter(({ ep, num }) => !ep.poster && Number.isFinite(num) && num > 0)
      .map(({ num }) => num)
      .sort((a, b) => a - b);
    if (missingNums.length === 0) return;
    const tmdbId = Number(tmdbAnchor.tmdbId);
    if (!Number.isFinite(tmdbId) || tmdbId <= 0) return;
    const sNo = Number(seasons[seasonIdx]?.season_number ?? seasonIdx + 1) || 1;
    const cacheKey = `${tmdbId}:${sNo}`;
    const sig = `s${sNo}:${missingNums.join(",")}`;
    const prev = stillReqRef.current.get(cacheKey);
    const now = Date.now();
    const forceManual = stillsForceRef.current;
    stillsForceRef.current = false;
    if (prev && !forceManual) {
      if (prev.sig === sig) return;
      if (now - prev.at < STILL_RETRY_COOLDOWN_MS) return;
    }
    const shouldForce = forceManual || Boolean(prev && prev.sig !== sig);
    stillReqRef.current.set(cacheKey, { sig, at: now });
    let alive = true;
    invoke<{ episodes?: { episodeNumber?: number; still?: string }[] }>("tmdb_season_stills", {
      arg: { tmdbId, seasonNumber: sNo, force: shouldForce || undefined },
    })
      .then((r) => {
        if (!alive) return;
        const map: Record<number, string> = {};
        for (const e of r?.episodes ?? []) {
          const n = Number(e?.episodeNumber);
          const s = String(e?.still ?? "").trim();
          if (Number.isFinite(n) && s) map[n] = s;
        }
        setSeasonStills((prevMap) => ({ ...prevMap, [cacheKey]: map }));
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, [isSeries, noFnOS, episodes, tmdbAnchor.tmdbId, seasons, seasonIdx, tmdbTick]);

  /* 记住飞牛条目解析出的 TMDB id */
  useEffect(() => {
    const id = Number(tmdbAnchor.tmdbId || base.tmdb_id || 0) || 0;
    if (id > 0) rememberTmdbId(base.guid, id);
  }, [base.guid, base.tmdb_id, tmdbAnchor.tmdbId]);

  /* TMDB 完整详情（首搜 → BGM 日文名重搜 → BGM 中文名重搜） */
  const tmdbTitle = String(pick(data ?? {}, ["tvTitle", "title"]) ?? base.title);
  const bgmNameJp = String(pick(bgmSub ?? {}, ["name"]) ?? "").trim();
  const bgmNameCn = String(pick(bgmSub ?? {}, ["name_cn"]) ?? "").trim();

  const tmdbGuidRef = useRef(base.guid);
  useEffect(() => {
    if (tmdbGuidRef.current !== base.guid) {
      tmdbGuidRef.current = base.guid;
      const cached = getCachedTmdb(base.guid);
      setTmdb(cached);
      setTmdbDone(Boolean(cached));
    }
    const forceDetails = tmdbForceRef.current;
    const earlyTmdbId = Number(base.tmdb_id || 0) || getCachedTmdbId(base.guid) || 0;
    if ((!dataReady && earlyTmdbId <= 0) || !tmdbTitle) return;
    if (!forceDetails && getCachedTmdb(base.guid)) {
      setTmdbDone(true);
      return;
    }
    let alive = true;
    tmdbForceRef.current = false;
    const resolvedTmdbIdStr = noFnOS
      ? base.tmdb_id
        ? String(base.tmdb_id)
        : undefined
      : tmdbAnchor.tmdbId || (earlyTmdbId > 0 ? String(earlyTmdbId) : undefined);
    const fetchDetails = (t: string, y: string) =>
      invoke<Record<string, unknown>>("tmdb_show_details", {
        arg: {
          title: t,
          year: y,
          force: forceDetails || undefined,
          mediaType: base.type === "Movie" ? "movie" : "tv",
          trimId: tmdbAnchor.trimId || undefined,
          tmdbId: resolvedTmdbIdStr,
          imdbId: tmdbAnchor.imdbId || undefined,
        },
      });
    (async () => {
      let d: Record<string, unknown> | null = null;
      try {
        const r = await fetchDetails(tmdbTitle, String(base.release_date || "").slice(0, 4));
        if (r && !r.error) d = r;
      } catch {
        /* fallback */
      }
      if (!alive) return;
      if (!d && bgmNameJp && bgmNameJp !== tmdbTitle) {
        try {
          const r2 = await fetchDetails(bgmNameJp, "");
          if (r2 && !r2.error) d = r2;
        } catch {
          /* fallback */
        }
      }
      if (!alive) return;
      if (!d && bgmNameCn && bgmNameCn !== tmdbTitle && bgmNameCn !== bgmNameJp) {
        try {
          const r3 = await fetchDetails(bgmNameCn, "");
          if (r3 && !r3.error) d = r3;
        } catch {
          /* fallback */
        }
      }
      if (!alive) return;
      if (d) {
        setCachedTmdb(base.guid, d);
        setTmdb(d);
      }
      setTmdbDone(true);
    })();
    return () => {
      alive = false;
    };
  }, [
    base.guid,
    tmdbTitle,
    bgmNameJp,
    bgmNameCn,
    dataReady,
    noFnOS,
    base.tmdb_id,
    base.release_date,
    base.type,
    tmdbAnchor.trimId,
    tmdbAnchor.tmdbId,
    tmdbAnchor.imdbId,
    tmdbTick,
  ]);

  /* 切条目重置 BGM / 懒加载分栏状态 */
  useEffect(() => {
    bgmEpochRef.current += 1;
    bgmRef.current = null;
    bgmSeasonMatchedRef.current = false;
    commentsOffset.current = 0;
    commentsDoneRef.current = false;
    commentsBusyRef.current = false;
    setBgm(null);
    setBgmProbed(false);
    setComments([]);
    setCommentsErr("");
    setCommentsBusy(false);
    setCommentsMoreBusy(false);
    setCommentsDone(false);
    reviewsOffset.current = 0;
    reviewsDoneRef.current = false;
    reviewsBusyRef.current = false;
    setReviews([]);
    setReviewsErr("");
    setReviewsBusy(false);
    setReviewsMoreBusy(false);
    setReviewsDone(false);
    moreLoadedRef.current = false;
    setChars([]);
    setPersons([]);
    setMoreErr("");
    setMoreBusy(false);
    setMoreProbed(false);
    creditsLoadedRef.current = false;
    setCredits(null);
    setCreditsErr("");
    setCreditsBusy(false);
    relatedLoadedRef.current = false;
    setRelated([]);
    setRelatedErr("");
    setRelatedBusy(false);
    setBgmEps([]);
    setBgmSub(null);
    setBgmMatchErr("");
    setAnimeBanner("");
    bgmInflightRef.current = null;
  }, [base.guid]);

  /* 切季重置按季派生状态 */
  useEffect(() => {
    if (!multiSeason) return;
    bgmEpochRef.current += 1;
    bgmRef.current = null;
    bgmInflightRef.current = null;
    bgmSeasonMatchedRef.current = false;
    setBgm(null);
    setBgmProbed(false);
    setBgmSub(null);
    setBgmMatchErr("");
    setBgmEps([]);
    commentsOffset.current = 0;
    commentsDoneRef.current = false;
    commentsBusyRef.current = false;
    setComments([]);
    setCommentsErr("");
    setCommentsBusy(false);
    setCommentsMoreBusy(false);
    setCommentsDone(false);
    reviewsOffset.current = 0;
    reviewsDoneRef.current = false;
    reviewsBusyRef.current = false;
    setReviews([]);
    setReviewsErr("");
    setReviewsBusy(false);
    setReviewsMoreBusy(false);
    setReviewsDone(false);
    moreLoadedRef.current = false;
    setChars([]);
    setPersons([]);
    setMoreErr("");
    setMoreBusy(false);
    setMoreProbed(false);
    creditsLoadedRef.current = false;
    setCredits(null);
    setCreditsErr("");
    setCreditsBusy(false);
    relatedLoadedRef.current = false;
    setRelated([]);
    setRelatedErr("");
    setRelatedBusy(false);
  }, [bgmSeasonKey, multiSeason]);

  /* 条目进页拉取 bgm_subject */
  useEffect(() => {
    let alive = true;
    (async () => {
      try {
        let m = bgmRef.current;
        if (!m) {
          m = await resolveBgm(bgmReloadNonce > 0);
          if (!alive) return;
          setBgmProbed(true);
        }
        if (!m) {
          if (alive) setBgmSub(null);
          return;
        }
        const s = await invoke<Record<string, unknown>>("bgm_subject", { id: m.subject_id });
        if (alive && s && !(s as { error?: unknown }).error) setBgmSub(s);
      } catch {
        /* 静默 */
      }
    })();
    return () => {
      alive = false;
    };
  }, [base.guid, data, bgmSeasonKey, bgmReloadNonce, resolveBgm]);

  /* TMDB 晚到补搜 BGM */
  useEffect(() => {
    if (!tmdb || bgmRef.current) return;
    const retryKey = `${base.guid}:${bgmSeasonKey}`;
    if (bgmTmdbRetryRef.current === retryKey) return;
    const mainTitle = String(pick(data ?? {}, ["tvTitle", "title"]) ?? base.title).trim() || base.title;
    const orig = extractOriginalTitle(data, tmdb, mainTitle);
    const tmdbGenreList: string[] = Array.isArray(tmdb?.genres)
      ? (tmdb?.genres as unknown[]).map((x) => String(x))
      : [];
    const isAnime = detectIsAnime(data, tmdbGenreList, base);
    if (isAnime === false) return;
    if (!orig && isAnime !== true) return;
    bgmTmdbRetryRef.current = retryKey;
    let alive = true;
    (async () => {
      try {
        const m = await resolveBgm(false);
        if (!alive || !m) return;
        const s = await invoke<Record<string, unknown>>("bgm_subject", { id: m.subject_id });
        if (alive && s && !(s as { error?: unknown }).error) setBgmSub(s);
      } catch {
        /* 静默 */
      }
    })();
    return () => {
      alive = false;
    };
  }, [tmdb, base, bgmSeasonKey, data, resolveBgm]);

  /* TMDB 落空 + BGM 命中 → 跨站 ID 桥接（AniList + Fribb） */
  useEffect(() => {
    if (!tmdbDone || tmdb || !bgmSub) return;
    const bridgeKey = `${base.guid}:${Number(bgm?.subject_id ?? 0)}`;
    if (animeBridgeGuidRef.current === bridgeKey) return;
    const titles: string[] = [];
    const pushT = (s: unknown) => {
      const t = String(s ?? "").trim();
      if (t && !titles.includes(t)) titles.push(t);
    };
    pushT(pick(bgmSub, ["name"]));
    pushT(pick(bgmSub, ["name_cn"]));
    const parsedMeta = parseBgmDetailMeta(bgmSub, bgm?.subject_id ?? base.bgm_id ?? null);
    if (parsedMeta) {
      for (const a of parsedMeta.aliases.slice(0, 3)) pushT(a);
    }
    pushT(base.title);
    if (!titles.length) return;
    animeBridgeGuidRef.current = bridgeKey;

    const yearNum = Number(String(parsedMeta?.date || base.release_date || "").slice(0, 4)) || 0;
    let alive = true;
    (async () => {
      try {
        const br = await invoke<{
          found?: boolean;
          tmdbId?: number;
          mediaType?: string;
          bannerImage?: string;
        }>("anime_bridge_lookup", {
          titles,
          year: yearNum >= 1900 ? yearNum : null,
        });
        if (!alive || !br?.found) return;
        if (br.bannerImage) setAnimeBanner(br.bannerImage);
        if (br.tmdbId && br.tmdbId > 0) {
          const mt = br.mediaType === "movie" ? "movie" : "tv";
          const d = await invoke<Record<string, unknown>>("tmdb_show_details", {
            arg: {
              tmdbId: String(br.tmdbId),
              mediaType: mt,
              title: parsedMeta?.nameCn || parsedMeta?.name || base.title,
            },
          });
          if (alive && d && !d.error) {
            rememberTmdbId(base.guid, br.tmdbId);
            setCachedTmdb(base.guid, d);
            setTmdb(d);
          }
        }
      } catch {
        /* 静默 */
      }
    })();
    return () => {
      alive = false;
    };
  }, [tmdbDone, tmdb, bgmSub, bgm?.subject_id, base.guid, base.bgm_id, base.title, base.release_date]);

  /* 懒加载：评论（长影评） */
  useEffect(() => {
    if (tab !== "reviews") return;
    if (reviewsOffset.current > 0) return;
    let alive = true;
    (async () => {
      reviewsBusyRef.current = true;
      setReviewsBusy(true);
      setReviewsErr("");
      try {
        let m = bgmRef.current;
        if (!m) {
          m = await resolveBgm();
          if (!alive) return;
          setBgmProbed(true);
        }
        if (!m) throw new Error("未匹配到 Bangumi 条目");
        const r = await invoke<{ data?: BgmReview[] }>("bgm_reviews", {
          id: m.subject_id,
          offset: 0,
          limit: BGM_PAGE,
        });
        const list = Array.isArray(r?.data) ? r.data : [];
        if (!alive) return;
        reviewsOffset.current = list.length;
        setReviews(list);
        if (list.length === 0) {
          reviewsDoneRef.current = true;
          setReviewsDone(true);
        }
      } catch (e) {
        if (alive) {
          setBgmProbed(true);
          setReviewsErr(String(e));
        }
      } finally {
        reviewsBusyRef.current = false;
        if (alive) setReviewsBusy(false);
      }
    })();
    return () => {
      alive = false;
    };
  }, [tab, reviewsNonce, base.guid, bgmSeasonKey, resolveBgm]);

  /* 懒加载：吐槽（comments / community 页共用） */
  useEffect(() => {
    if (tab !== "comments" && tab !== "community") return;
    if (commentsOffset.current > 0) return;
    let alive = true;
    (async () => {
      commentsBusyRef.current = true;
      setCommentsBusy(true);
      setCommentsErr("");
      try {
        let m = bgmRef.current;
        if (!m) {
          m = await resolveBgm();
          if (!alive) return;
          setBgmProbed(true);
        }
        if (!m) throw new Error("未匹配到 Bangumi 条目");
        const r = await invoke<{ data?: BgmComment[] }>("bgm_comments", {
          id: m.subject_id,
          offset: 0,
          limit: BGM_PAGE,
        });
        const list = Array.isArray(r?.data) ? r.data : [];
        if (!alive) return;
        commentsOffset.current = list.length;
        setComments(list);
        if (list.length === 0) {
          commentsDoneRef.current = true;
          setCommentsDone(true);
        }
      } catch (e) {
        if (alive) {
          setBgmProbed(true);
          setCommentsErr(String(e));
        }
      } finally {
        commentsBusyRef.current = false;
        if (alive) setCommentsBusy(false);
      }
    })();
    return () => {
      alive = false;
    };
  }, [tab, commentsNonce, base.guid, bgmSeasonKey, resolveBgm]);

  /* 懒加载：更多（BGM 角色 + 制作人员） */
  useEffect(() => {
    if (tab !== "more") return;
    if (moreLoadedRef.current) return;
    let alive = true;
    (async () => {
      setMoreBusy(true);
      setMoreErr("");
      try {
        let m = bgmRef.current;
        if (!m) {
          m = await resolveBgm();
          if (!alive) return;
        }
        if (!m) throw new Error("未匹配到 Bangumi 条目");
        const [cr, pr] = await Promise.all([
          invoke<BgmCharacter[]>("bgm_characters", { id: m.subject_id }),
          invoke<BgmPerson[]>("bgm_persons", { id: m.subject_id }),
        ]);
        if (!alive) return;
        setChars(bgmList<BgmCharacter>(cr));
        setPersons(bgmList<BgmPerson>(pr));
        moreLoadedRef.current = true;
      } catch (e) {
        if (alive) setMoreErr(String(e));
      } finally {
        if (alive) {
          setMoreBusy(false);
          setMoreProbed(true);
        }
      }
    })();
    return () => {
      alive = false;
    };
  }, [tab, moreNonce, base.guid, bgmSeasonKey, resolveBgm]);

  /* 懒加载：关联条目 */
  useEffect(() => {
    if (tab !== "related") return;
    if (relatedLoadedRef.current) return;
    let alive = true;
    (async () => {
      setRelatedBusy(true);
      setRelatedErr("");
      try {
        let m = bgmRef.current;
        if (!m) {
          m = await resolveBgm();
          if (!alive) return;
        }
        if (!m) throw new Error("未匹配到 Bangumi 条目");
        const r = await invoke<BgmRelated[]>("bgm_related", { id: m.subject_id });
        if (!alive) return;
        setRelated(bgmList<BgmRelated>(r));
        relatedLoadedRef.current = true;
      } catch (e) {
        if (alive) setRelatedErr(String(e));
      } finally {
        if (alive) setRelatedBusy(false);
      }
    })();
    return () => {
      alive = false;
    };
  }, [tab, relatedNonce, base.guid, bgmSeasonKey, resolveBgm]);

  /* 懒加载：TMDB 演员表 */
  useEffect(() => {
    if (tab !== "more") return;
    if (creditsLoadedRef.current) return;
    let alive = true;
    (async () => {
      setCreditsBusy(true);
      setCreditsErr("");
      try {
        const title = String(pick(data ?? {}, ["tvTitle", "title"]) ?? base.title);
        const r = await invoke<TmdbCredits>("tmdb_credits", {
          arg: {
            title,
            year: String(base.release_date || "").slice(0, 4),
            mediaType: base.type === "Movie" ? "movie" : "tv",
            force: creditsForceRef.current,
            trimId: tmdbAnchor.trimId || undefined,
            tmdbId: noFnOS
              ? base.tmdb_id
                ? String(base.tmdb_id)
                : undefined
              : tmdbAnchor.tmdbId || undefined,
            imdbId: tmdbAnchor.imdbId || undefined,
            seasonNumber: multiSeason ? seasonNo : undefined,
            cacheKey: multiSeason ? seasonGuid || base.guid : base.guid,
          },
        });
        if (!alive) return;
        setCredits(r);
        creditsLoadedRef.current = true;
        creditsForceRef.current = false;
      } catch (e) {
        if (alive) setCreditsErr(String(e));
      } finally {
        if (alive) setCreditsBusy(false);
      }
    })();
    return () => {
      alive = false;
    };
  }, [
    tab,
    creditsNonce,
    base.guid,
    base.title,
    base.release_date,
    base.type,
    base.tmdb_id,
    noFnOS,
    data,
    multiSeason,
    seasonGuid,
    bgmSeasonKey,
    seasonNo,
    tmdbAnchor.trimId,
    tmdbAnchor.tmdbId,
    tmdbAnchor.imdbId,
  ]);

  /* 翻页：带 bgmEpochRef 竞态保护，切条目/切季后丢弃在途翻页结果 */
  const loadMoreReviews = useCallback(async () => {
    const m = bgmRef.current;
    if (!m || reviewsBusyRef.current || reviewsDoneRef.current) return;
    const epoch = bgmEpochRef.current;
    reviewsBusyRef.current = true;
    setReviewsMoreBusy(true);
    setReviewsErr("");
    try {
      const r = await invoke<{ data?: BgmReview[] }>("bgm_reviews", {
        id: m.subject_id,
        offset: reviewsOffset.current,
        limit: BGM_PAGE,
      });
      if (epoch !== bgmEpochRef.current || !mountedRef.current) return;
      const list = Array.isArray(r?.data) ? r.data : [];
      reviewsOffset.current += list.length;
      setReviews((prev) => [...prev, ...list]);
      if (list.length === 0) {
        reviewsDoneRef.current = true;
        setReviewsDone(true);
      }
    } catch (e) {
      if (epoch === bgmEpochRef.current && mountedRef.current) setReviewsErr(String(e));
    } finally {
      if (epoch === bgmEpochRef.current) {
        reviewsBusyRef.current = false;
        if (mountedRef.current) setReviewsMoreBusy(false);
      }
    }
  }, []);

  const loadMoreComments = useCallback(async () => {
    const m = bgmRef.current;
    if (!m || commentsBusyRef.current || commentsDoneRef.current) return;
    const epoch = bgmEpochRef.current;
    commentsBusyRef.current = true;
    setCommentsMoreBusy(true);
    setCommentsErr("");
    try {
      const r = await invoke<{ data?: BgmComment[] }>("bgm_comments", {
        id: m.subject_id,
        offset: commentsOffset.current,
        limit: BGM_PAGE,
      });
      if (epoch !== bgmEpochRef.current || !mountedRef.current) return;
      const list = Array.isArray(r?.data) ? r.data : [];
      commentsOffset.current += list.length;
      setComments((prev) => [...prev, ...list]);
      if (list.length === 0) {
        commentsDoneRef.current = true;
        setCommentsDone(true);
      }
    } catch (e) {
      if (epoch === bgmEpochRef.current && mountedRef.current) setCommentsErr(String(e));
    } finally {
      if (epoch === bgmEpochRef.current) {
        commentsBusyRef.current = false;
        if (mountedRef.current) setCommentsMoreBusy(false);
      }
    }
  }, []);

  const retryReviews = useCallback(() => {
    if (reviews.length > 0) {
      setReviewsErr("");
      void loadMoreReviews();
    } else {
      setReviewsNonce((n) => n + 1);
    }
  }, [reviews.length, loadMoreReviews]);

  const retryComments = useCallback(() => {
    if (comments.length > 0) {
      setCommentsErr("");
      void loadMoreComments();
    } else {
      setCommentsNonce((n) => n + 1);
    }
  }, [comments.length, loadMoreComments]);

  const retryMore = useCallback(() => setMoreNonce((n) => n + 1), []);
  const retryRelated = useCallback(() => setRelatedNonce((n) => n + 1), []);
  const retryCredits = useCallback(() => setCreditsNonce((n) => n + 1), []);

  const retryBgm = useCallback(() => {
    bgmRef.current = null;
    bgmInflightRef.current = null;
    setBgmReloadNonce((n) => n + 1);
  }, []);

  const applyManualBgm = useCallback(
    (next: BgmMatch | null, action: "override" | "clear" | "disable") => {
      bgmEpochRef.current += 1;
      bgmRef.current = next;
      bgmSeasonMatchedRef.current = Boolean(next && multiSeason && seasonNo > 1);
      setBgm(next);
      setBgmSub(null);
      setBgmEps([]);
      reviewsOffset.current = 0;
      reviewsDoneRef.current = false;
      reviewsBusyRef.current = false;
      setReviews([]);
      setReviewsDone(false);
      setReviewsErr("");
      commentsOffset.current = 0;
      commentsDoneRef.current = false;
      commentsBusyRef.current = false;
      setComments([]);
      setCommentsDone(false);
      setCommentsErr("");
      moreLoadedRef.current = false;
      setChars([]);
      setPersons([]);
      setMoreErr("");
      relatedLoadedRef.current = false;
      setRelated([]);
      setRelatedErr("");
      if (action === "override" && next?.subject_id) {
        showAppToast(`已切换 Bangumi 条目为「${next.name_cn || next.name || `#${next.subject_id}`}」`);
        setBgmReloadNonce((n) => n + 1);
      } else if (action === "clear") {
        showAppToast("已恢复自动匹配，正在重新识别 Bangumi 条目");
        setBgmReloadNonce((n) => n + 1);
      } else if (action === "disable") {
        showAppToast("已解除当前条目的 Bangumi 关联");
      }
    },
    [multiSeason, seasonNo],
  );

  /* 单集简介回填（BGM 命中当前季优先，否则 3 并发 worker 补齐） */
  useEffect(() => {
    if (!episodes.length) return;
    let alive = true;

    if (bgm?.subject_id && bgmMappingAllowed) {
      invoke<{ data?: BgmEpisodeRow[] }>("bgm_episodes", {
        id: bgm.subject_id,
        limit: 200,
      })
        .then((r) => {
          if (!alive) return;
          const rows = Array.isArray(r?.data) ? r.data : [];
          setBgmEps(rows);
          const byNum = new Map<number, string>();
          for (const e of rows) {
            const num = Number.isInteger(e?.sort)
              ? (e.sort as number)
              : Number.isInteger(e?.ep)
                ? (e.ep as number)
                : NaN;
            const desc = String(e?.desc ?? "").trim();
            if (Number.isFinite(num) && desc) byNum.set(num, desc);
          }
          if (!byNum.size) return;
          setEpisodes((prev) =>
            prev.map((ep) => {
              if (ep.overview || ep.episode_number == null) return ep;
              const d = byNum.get(ep.episode_number);
              return d ? { ...ep, overview: d } : ep;
            }),
          );
        })
        .catch(() => {});
      return () => {
        alive = false;
      };
    }

    setBgmEps([]);
    const missing = episodes.filter((ep) => !ep.overview);
    if (!missing.length) return;
    const queue = [...missing];
    const worker = async () => {
      while (alive && queue.length) {
        if (bgmRef.current && bgmSeasonMatchedRef.current) return;
        const ep = queue.shift()!;
        try {
          const d = await invoke<Record<string, unknown>>("get_item_detail", {
            guid: ep.guid,
            seriesGuid: base.guid,
          });
          const ov = pick(d, ["overview"]);
          if (alive && ov) {
            setEpisodes((prev) =>
              prev.map((x) => (x.guid === ep.guid && !x.overview ? { ...x, overview: String(ov) } : x)),
            );
          }
        } catch {
          /* 单集失败忽略 */
        }
      }
    };
    void Promise.all([worker(), worker(), worker()]);
    return () => {
      alive = false;
    };
  }, [episodes.length, bgm?.subject_id, bgmMappingAllowed, bgmSeasonKey, base.guid, setEpisodes]);

  const bgmEpByNum = useMemo(() => {
    const map = new Map<number, BgmEpisodeRow>();
    if (!bgmMappingAllowed) return map;
    for (const e of bgmEps) {
      const num = Number.isInteger(e?.sort)
        ? (e.sort as number)
        : Number.isInteger(e?.ep)
          ? (e.ep as number)
          : NaN;
      if (Number.isFinite(num) && !map.has(num)) map.set(num, e);
    }
    return map;
  }, [bgmEps, bgmMappingAllowed]);

  /* 播放结束后同步 BGM 分集「看过」：修复原未等 bgmEps 到达就提前消费标志导致漏标的 Bug */
  useEffect(() => {
    if (!syncBgmRef.current) return;
    const sid = Number((bgm as Record<string, unknown> | null)?.subject_id ?? 0);
    if (!sid || !episodes.length || !bgmMappingAllowed || bgmEpByNum.size === 0) return;
    syncBgmRef.current = false;
    for (const ep of episodes) {
      const progress =
        ep.ts && ep.duration && ep.duration > 0 ? Math.min(100, (ep.ts / ep.duration) * 100) : 0;
      if (!(Number(ep.watched) === 1 || progress >= 80)) continue;
      const num = Number(ep.episode_number ?? 0);
      const id = Number(num > 0 ? bgmEpByNum.get(num)?.id ?? 0 : 0);
      if (id > 0) invoke("bgm_episode_watched", { episodeId: id }).catch(() => {});
    }
  }, [episodes, bgm, bgmMappingAllowed, bgmEpByNum, syncBgmRef]);

  /* 重派生数据统一 memo 化，避免大选集或交互触发冗余遍历 */
  const tmdbGenres = useMemo(
    () => (Array.isArray(tmdb?.genres) ? (tmdb?.genres as unknown[]).map((x) => String(x)) : []),
    [tmdb],
  );
  const genres = useMemo(
    () => Array.from(new Set((tmdbGenres.length ? tmdbGenres : pickGenres(data)).filter(Boolean))).slice(0, 6),
    [tmdbGenres, data],
  );

  const creditsCast = useMemo(
    () => (Array.isArray(credits?.cast) ? (credits?.cast as TmdbCreditPerson[]) : []),
    [credits],
  );
  const creditsCrew = useMemo(
    () => (Array.isArray(credits?.crew) ? (credits?.crew as TmdbCreditPerson[]) : []),
    [credits],
  );
  const showCast = useMemo(
    () => (Array.isArray(tmdb?.cast) ? (tmdb?.cast as TmdbCreditPerson[]) : []),
    [tmdb],
  );
  const showCrew = useMemo(
    () => (Array.isArray(tmdb?.crew) ? (tmdb?.crew as TmdbCreditPerson[]) : []),
    [tmdb],
  );
  const cast = creditsCast.length ? creditsCast : showCast;
  const crew = creditsCrew.length ? creditsCrew : showCrew;
  const castFrom: "credits" | "details" | "none" = creditsCast.length
    ? "credits"
    : showCast.length
      ? "details"
      : "none";
  const fbCast = useMemo(() => fnosCast(data), [data]);

  const castResolved: TmdbCreditPerson[] = useMemo(() => {
    const fbAvatar = new Map(fbCast.filter((f) => f.avatar).map((f) => [f.name, f.avatar]));
    if (cast.length > 0) {
      return cast.map((c) => {
        const own = String(c.profile ?? "");
        if (own) return c;
        const fb = fbAvatar.get(String(c.name ?? ""));
        return fb ? { ...c, profile: imgUrl(fb) } : c;
      });
    }
    return fbCast.map((f, i) => ({
      id: 0,
      name: f.name,
      character: f.role,
      profile: f.avatar ? (f.avatar.startsWith("http") ? f.avatar : imgUrl(f.avatar)) : "",
      order: i,
    }));
  }, [cast, fbCast]);

  const relatedGroups = useMemo(() => {
    const map = new Map<string, BgmRelated[]>();
    for (const r of related) {
      const k = String(r.relation || "其它").trim() || "其它";
      const arr = map.get(k);
      if (arr) arr.push(r);
      else map.set(k, [r]);
    }
    return [...map.entries()].map(([relation, items]) => ({ relation, items }));
  }, [related]);

  const tmdbRecs: TmdbRecommendation[] = useMemo(() => {
    if (!Array.isArray(tmdb?.recommendations)) return [];
    return (tmdb!.recommendations as unknown[]).flatMap((r) => {
      if (!r || typeof r !== "object") return [];
      const o = r as Record<string, unknown>;
      const id = Number(o.tmdbId);
      if (!id) return [];
      return [
        {
          tmdbId: id,
          title: String(o.title ?? ""),
          year: String(o.year ?? ""),
          poster: String(o.poster ?? ""),
          backdrop: String(o.backdrop ?? ""),
          rating: Number(o.rating ?? 0) || 0,
        },
      ];
    });
  }, [tmdb]);

  const ratingSubjectId = bgm?.subject_id ?? base.bgm_id ?? null;
  const bgmMeta = useMemo(() => parseBgmDetailMeta(bgmSub, ratingSubjectId), [bgmSub, ratingSubjectId]);
  const tmdbIdStr = String((tmdb as Record<string, unknown> | null)?.tmdbId ?? "").trim();

  /* TMDB 评分直方图兜底 */
  const histGuidRef = useRef("");
  const bgmCounts = (((bgmSub as Record<string, unknown> | null)?.rating ?? {}) as Record<string, unknown>)
    .count as Record<string, number> | null | undefined;
  const fetchTmdbHist = useCallback(
    (ratingSource: "bgm" | "tmdb" | "override" | "none") => {
      if (histGuidRef.current !== base.guid) {
        histGuidRef.current = base.guid;
        setTmdbHist(null);
      }
      if (ratingSource === "bgm" && bgmCounts) return;
      if (!tmdbIdStr) return;
      let alive = true;
      invoke<{ histogram?: { key?: unknown; count?: unknown }[] }>("tmdb_rating_details", {
        id: Number(tmdbIdStr),
        mediaType: base.type === "Movie" ? "movie" : "tv",
      })
        .then((r) => {
          if (!alive) return;
          const hist = Array.isArray(r?.histogram) ? r.histogram : [];
          const m: Record<string, number> = {};
          for (const h of hist) {
            const k = Number(h?.key);
            const c = Number(h?.count);
            if (Number.isInteger(k) && k >= 1 && k <= 10 && Number.isFinite(c)) m[String(k)] = c;
          }
          if (Object.keys(m).length) setTmdbHist(m);
        })
        .catch(() => {});
      return () => {
        alive = false;
      };
    },
    [base.guid, base.type, bgmCounts, tmdbIdStr],
  );

  const currentStillMap =
    seasonStills[
      `${Number(tmdbAnchor.tmdbId) || 0}:${Number(seasons[seasonIdx]?.season_number ?? seasonIdx + 1) || 1}`
    ] ?? {};

  return {
    tmdb,
    tmdbDone,
    tmdbIdStr,
    tmdbGenres,
    genres,
    tmdbHist,
    fetchTmdbHist,
    tmdbRecs,
    credits,
    creditsErr,
    creditsBusy,
    creditsCast,
    showCast,
    crew,
    castFrom,
    fbCast,
    castResolved,
    retryCredits,
    bgm,
    bgmSub,
    bgmMeta,
    bgmMatchBusy,
    bgmMatchErr,
    bgmEpByNum,
    animeBanner,
    currentStillMap,
    comments,
    commentsErr,
    commentsBusy,
    commentsMoreBusy,
    commentsDone,
    loadMoreComments,
    retryComments,
    reviews,
    reviewsErr,
    reviewsBusy,
    reviewsMoreBusy,
    reviewsDone,
    loadMoreReviews,
    retryReviews,
    chars,
    persons,
    moreErr,
    moreBusy,
    moreProbed,
    retryMore,
    related,
    relatedGroups,
    relatedErr,
    relatedBusy,
    retryRelated,
    retryBgm,
    applyManualBgm,
    forceRefreshTmdbAndCredits,
  };
}
