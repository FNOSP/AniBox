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
import { bgmList } from "./helpers";
import { pick } from "../../lib/format";
import { showAppToast } from "../../lib/metaApply";
import { rememberTmdbId, setCachedTmdb } from "./detailVisualCache";
import { looksLikeSeason, seasonLabelOf } from "./episodeUtils";
import { useDetailBgmTabs } from "./useDetailBgmTabs";
import { useDetailTmdbMeta } from "./useDetailTmdbMeta";
import type { TmdbAnchor } from "./useDetailMedia";
import type { BgmEpisodeRow, BgmMatch, BgmRelated, Episode, MediaItem, Season } from "../../types";

/**
 * 详情页外部元数据主协调 Hook（编排 TMDB + Bangumi 匹配 + 跨站桥接 + 单集简介回填 + 4 个懒加载分栏）。
 * TMDB 详情/演职员/剧照已拆至 useDetailTmdbMeta.ts；BGM 分栏与翻页已拆至 useDetailBgmTabs.ts。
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

  /* Bangumi 匹配与主体状态 */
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

  const markBgmProbed = useCallback(() => setBgmProbed(true), []);

  /* TMDB 领域子 Hook */
  const tmdbState = useDetailTmdbMeta({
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
    tab,
    bgmSub,
  });
  const { tmdb, setTmdb, tmdbDone } = tmdbState;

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
          const seriesTitle =
            String(pick(d, ["tvTitle", "title"]) ?? base.title).trim() || base.title;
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
            Number(
              currentSeason?.number_of_episodes ?? currentSeason?.local_number_of_episodes ?? 0,
            ) ||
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
                  const rels = bgmList<BgmRelated>(
                    await invoke<BgmRelated[]>("bgm_related", { id: curId }),
                  );
                  const sequels = rels.filter(
                    (r) => String(r.relation ?? "").includes("续集") && Number(r.id) > 0,
                  );
                  if (!sequels.length) {
                    stepHit = null;
                    break;
                  }
                  const pickedRel =
                    (step === seasonNo &&
                      sequels.find((r) =>
                        looksLikeSeason(`${r.name ?? ""} ${r.name_cn ?? ""}`, seasonNo),
                      )) ||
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
                    distinctFromSeries ||
                    r.matched_by === "manual" ||
                    looksLikeSeason(nm, seasonNo);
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
    [
      base,
      data,
      tmdb,
      multiSeason,
      seasonIdx,
      seasons,
      seasonGuid,
      seasonNo,
      episodes.length,
      bgmSeasonKey,
    ],
  );

  /* Bangumi 4 个懒加载分栏子 Hook */
  const bgmTabs = useDetailBgmTabs({
    tab,
    guid: base.guid,
    bgmSeasonKey,
    mountedRef,
    bgmRef,
    bgmEpochRef,
    resolveBgm,
    onBgmProbed: markBgmProbed,
  });
  const { resetAllTabs } = bgmTabs;

  /* 切条目重置 BGM / 分栏状态 */
  useEffect(() => {
    bgmEpochRef.current += 1;
    bgmRef.current = null;
    bgmInflightRef.current = null;
    bgmSeasonMatchedRef.current = false;
    setBgm(null);
    setBgmProbed(false);
    setBgmEps([]);
    setBgmSub(null);
    setBgmMatchErr("");
    setAnimeBanner("");
    resetAllTabs();
  }, [base.guid, resetAllTabs]);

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
    resetAllTabs();
  }, [bgmSeasonKey, multiSeason, resetAllTabs]);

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
    const mainTitle =
      String(pick(data ?? {}, ["tvTitle", "title"]) ?? base.title).trim() || base.title;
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
  }, [
    tmdbDone,
    tmdb,
    setTmdb,
    bgmSub,
    bgm?.subject_id,
    base.guid,
    base.bgm_id,
    base.title,
    base.release_date,
  ]);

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
      resetAllTabs();
      if (action === "override" && next?.subject_id) {
        showAppToast(
          `已切换 Bangumi 条目为「${next.name_cn || next.name || `#${next.subject_id}`}」`,
        );
        setBgmReloadNonce((n) => n + 1);
      } else if (action === "clear") {
        showAppToast("已恢复自动匹配，正在重新识别 Bangumi 条目");
        setBgmReloadNonce((n) => n + 1);
      } else if (action === "disable") {
        showAppToast("已解除当前条目的 Bangumi 关联");
      }
    },
    [multiSeason, seasonNo, resetAllTabs],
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
              prev.map((x) =>
                x.guid === ep.guid && !x.overview ? { ...x, overview: String(ov) } : x,
              ),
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

  /* 播放结束后同步 BGM 分集「看过」 */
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

  const ratingSubjectId = bgm?.subject_id ?? base.bgm_id ?? null;
  const bgmMeta = useMemo(
    () => parseBgmDetailMeta(bgmSub, ratingSubjectId),
    [bgmSub, ratingSubjectId],
  );

  return {
    tmdb: tmdbState.tmdb,
    tmdbDone: tmdbState.tmdbDone,
    tmdbIdStr: tmdbState.tmdbIdStr,
    tmdbGenres: tmdbState.tmdbGenres,
    genres: tmdbState.genres,
    tmdbHist: tmdbState.tmdbHist,
    fetchTmdbHist: tmdbState.fetchTmdbHist,
    tmdbRecs: tmdbState.tmdbRecs,
    credits: tmdbState.credits,
    creditsErr: tmdbState.creditsErr,
    creditsBusy: tmdbState.creditsBusy,
    creditsCast: tmdbState.creditsCast,
    showCast: tmdbState.showCast,
    crew: tmdbState.crew,
    castFrom: tmdbState.castFrom,
    fbCast: tmdbState.fbCast,
    castResolved: tmdbState.castResolved,
    retryCredits: tmdbState.retryCredits,
    bgm,
    bgmSub,
    bgmMeta,
    bgmMatchBusy,
    bgmMatchErr,
    bgmEpByNum,
    animeBanner,
    currentStillMap: tmdbState.currentStillMap,
    comments: bgmTabs.comments,
    commentsErr: bgmTabs.commentsErr,
    commentsBusy: bgmTabs.commentsBusy,
    commentsMoreBusy: bgmTabs.commentsMoreBusy,
    commentsDone: bgmTabs.commentsDone,
    loadMoreComments: bgmTabs.loadMoreComments,
    retryComments: bgmTabs.retryComments,
    reviews: bgmTabs.reviews,
    reviewsErr: bgmTabs.reviewsErr,
    reviewsBusy: bgmTabs.reviewsBusy,
    reviewsMoreBusy: bgmTabs.reviewsMoreBusy,
    reviewsDone: bgmTabs.reviewsDone,
    loadMoreReviews: bgmTabs.loadMoreReviews,
    retryReviews: bgmTabs.retryReviews,
    chars: bgmTabs.chars,
    persons: bgmTabs.persons,
    moreErr: bgmTabs.moreErr,
    moreBusy: bgmTabs.moreBusy,
    moreProbed: bgmTabs.moreProbed,
    retryMore: bgmTabs.retryMore,
    related: bgmTabs.related,
    relatedGroups: bgmTabs.relatedGroups,
    relatedErr: bgmTabs.relatedErr,
    relatedBusy: bgmTabs.relatedBusy,
    retryRelated: bgmTabs.retryRelated,
    retryBgm,
    applyManualBgm,
    forceRefreshTmdbAndCredits: tmdbState.forceRefreshTmdbAndCredits,
  };
}
