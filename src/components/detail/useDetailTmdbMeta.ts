import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { fnosCast, pickGenres } from "./helpers";
import { pick } from "../../lib/format";
import { imgUrl } from "../../lib/images";
import {
  clearCachedTmdb,
  getCachedTmdb,
  getCachedTmdbId,
  rememberTmdbId,
  setCachedTmdb,
} from "./detailVisualCache";
import { STILL_RETRY_COOLDOWN_MS } from "./episodeUtils";
import type { TmdbAnchor } from "./useDetailMedia";
import type { TmdbRecommendation } from "./tabs/RelatedTab";
import type { Episode, MediaItem, Season, TmdbCreditPerson, TmdbCredits } from "../../types";

/**
 * 详情页 TMDB 领域 Hook：
 * - TMDB 完整详情（首搜 → BGM 日文名 → BGM 中文名 三段兜底）
 * - 单集封面季度剧照回填
 * - TMDB 演职员表懒加载与缓存强制刷新
 * - TMDB 评分直方图按需查询与派生 genres/cast/crew/recs
 */
export function useDetailTmdbMeta({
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
  tab: string;
  bgmSub: Record<string, unknown> | null;
}) {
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

  const [seasonStills, setSeasonStills] = useState<Record<string, Record<number, string>>>({});
  const stillReqRef = useRef<Map<string, { sig: string; at: number }>>(new Map());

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

  const resetCredits = useCallback(() => {
    creditsLoadedRef.current = false;
    setCredits(null);
    setCreditsErr("");
    setCreditsBusy(false);
  }, []);

  /* 切条目清理季度剧照与演职员表 */
  useEffect(() => {
    setSeasonStills({});
    stillReqRef.current.clear();
    resetCredits();
  }, [base.guid, resetCredits]);

  /* 切季清理演职员表 */
  useEffect(() => {
    if (!multiSeason) return;
    resetCredits();
  }, [bgmSeasonKey, multiSeason, resetCredits]);

  /* 单集封面兜底：TMDB 季度剧照 */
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

  const retryCredits = useCallback(() => setCreditsNonce((n) => n + 1), []);

  const tmdbGenres = useMemo(
    () => (Array.isArray(tmdb?.genres) ? (tmdb?.genres as unknown[]).map((x) => String(x)) : []),
    [tmdb],
  );
  const genres = useMemo(
    () =>
      Array.from(new Set((tmdbGenres.length ? tmdbGenres : pickGenres(data)).filter(Boolean))).slice(
        0,
        6,
      ),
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

  const tmdbIdStr = String((tmdb as Record<string, unknown> | null)?.tmdbId ?? "").trim();

  const histGuidRef = useRef("");
  const bgmCounts = (
    ((bgmSub as Record<string, unknown> | null)?.rating ?? {}) as Record<string, unknown>
  ).count as Record<string, number> | null | undefined;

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
    setTmdb,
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
    currentStillMap,
    retryCredits,
    forceRefreshTmdbAndCredits,
  };
}
