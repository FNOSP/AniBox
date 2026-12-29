/* 首页媒体库、轮播视觉/偏好与快照持久化 Hook（从 App.tsx 抽离并修复并发竞态与缓存膨胀）。 */
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { rememberTmdbId, setCachedTmdb } from "../components/detail/detailVisualCache";
import { fetchLibPage } from "../lib/api";
import { CLOUD_LIB_CHANGED } from "../lib/cloudLibrary";
import {
  fetchContinueWatchingWithRetry,
  readCachedContinueFallback,
  unwrapContinueList,
} from "../lib/continueWatching";
import {
  extractTmdbId,
  isSeriesMediaType,
  readDetailArtworkBatch,
  type ArtworkPicks,
} from "../lib/detailArtwork";
import { pick } from "../lib/format";
import { MAX_GENRES, tmdbHeroMeta, type HeroMeta } from "../lib/heroMeta";
import {
  clearCarouselVisualCache,
  composeCarouselMedia,
  hydrateCarouselFromCache,
  patchHomeArtPicksFromEvent,
  resolveCarouselOwner,
  saveCarouselVisualEntries,
  type ArtworkPrefChangedPayload,
  type CarouselVisualEntry,
} from "../lib/homeCarouselCache";
import {
  imgUrl,
  NAS_HERO_IMG_WIDTH,
  pickImgStr,
  pickLandscapeLogo,
  pickLargestImg,
  syncTmdbBackdropQuality,
  tmdbBackdropSize,
  tmdbImg,
} from "../lib/images";
import type { Lib, MediaItem, PlayItem, TmdbDiscoverItem } from "../types";

export type LibRow = { lib: Lib; items: MediaItem[]; total: number };

const HOME_CACHE_KEY = "fntv-home-cache";
/** 每个库快照只保留首屏可见的前 16 张卡片（避免数百条完整 MediaItem 阻塞主线程 JSON.stringify） */
const SNAPSHOT_MAX_ITEMS_PER_LIB = 16;

function slimMediaForSnapshot(it: MediaItem): MediaItem {
  return {
    guid: it.guid,
    title: it.title,
    tv_title: it.tv_title,
    type: it.type,
    poster: it.poster,
    release_date: it.release_date,
    air_date: it.air_date,
    vote_average: it.vote_average,
    overview: it.overview,
    tmdb_id: it.tmdb_id,
    trim_id: it.trim_id,
    series_guid: it.series_guid,
    season_number: it.season_number,
    episode_number: it.episode_number,
    number_of_seasons: it.number_of_seasons,
    number_of_episodes: it.number_of_episodes,
    local_number_of_seasons: it.local_number_of_seasons,
    local_number_of_episodes: it.local_number_of_episodes,
    create_time: it.create_time,
    ts: it.ts,
    duration: it.duration,
    watched: it.watched,
    is_favorite: it.is_favorite,
  };
}

export function useHomeData({
  view,
  viewRef,
  navSeqRef,
  guest,
  setGuest,
  setErr,
  setPage,
  setView,
  reportErr,
  hdStills4k,
}: {
  view: string;
  viewRef: React.RefObject<string>;
  navSeqRef: React.MutableRefObject<number>;
  guest: boolean;
  setGuest: (v: boolean) => void;
  setErr: (v: string) => void;
  setPage: (p: "home" | "discover") => void;
  setView: (v: "login" | "home" | "discover" | "lib" | "detail" | "history" | "person" | "javhub" | "cloud115" | "gallery" | "resource" | "smart-skip") => void;
  reportErr: (raw: unknown, context?: string) => void;
  hdStills4k?: boolean;
}) {
  const [libs, setLibs] = useState<Lib[]>([]);
  const [continueList, setContinueList] = useState<PlayItem[]>([]);
  const [carousel, setCarousel] = useState<MediaItem[]>([]);
  const carouselRef = useRef(carousel);
  carouselRef.current = carousel;
  const homeLoadSeqRef = useRef(0);
  const continueRetryTimerRef = useRef<number | null>(null);
  const continueDegradedRef = useRef(false);
  const [carouselBds, setCarouselBds] = useState<Record<string, string>>({});
  const [carouselPosters, setCarouselPosters] = useState<Record<string, string>>({});
  const [carouselLogos, setCarouselLogos] = useState<Record<string, string>>({});
  const [carouselVisualReady, setCarouselVisualReady] = useState(true);
  const [artPrefsTick, setArtPrefsTick] = useState(0);
  const [homeArtPicks, setHomeArtPicks] = useState<Record<string, ArtworkPicks>>({});
  const [carouselMeta, setCarouselMeta] = useState<Record<string, HeroMeta>>({});
  const [libRows, setLibRows] = useState<LibRow[]>([]);
  const [homeLoading, setHomeLoading] = useState(false);
  const [sum, setSum] = useState<Record<string, number>>({});
  const [favTotal, setFavTotal] = useState<number | null>(null);

  const [hiddenLibs, setHiddenLibs] = useState<string[]>(() => {
    try {
      const v = JSON.parse(localStorage.getItem("fntv-hidden-libs") || "[]");
      return Array.isArray(v) ? v.filter((x) => typeof x === "string") : [];
    } catch {
      return [];
    }
  });

  const toggleHiddenLib = useCallback((guid: string) => {
    setHiddenLibs((prev) => {
      const next = prev.includes(guid) ? prev.filter((g) => g !== guid) : [...prev, guid];
      try {
        localStorage.setItem("fntv-hidden-libs", JSON.stringify(next));
      } catch {
        /* ignore */
      }
      return next;
    });
  }, []);

  const refreshFavTotal = useCallback(async () => {
    try {
      const r = await invoke<{ total: number }>("get_favorites", { page: 1 });
      setFavTotal(typeof r?.total === "number" ? r.total : 0);
    } catch {
      /* 失败保持旧值 */
    }
  }, []);

  useEffect(() => {
    const onFavChanged = () => {
      void refreshFavTotal();
    };
    window.addEventListener("anibox-favorites-changed", onFavChanged);
    return () => window.removeEventListener("anibox-favorites-changed", onFavChanged);
  }, [refreshFavTotal]);

  useEffect(() => {
    if (view === "home") void refreshFavTotal();
  }, [view, refreshFavTotal]);

  // 播放进度回传后防抖刷新「继续观看」（带 StrictMode listen 竞态防护）
  useEffect(() => {
    if (guest) return;
    let timer: number | undefined;
    let disposed = false;
    let un1: (() => void) | undefined;
    let un2: (() => void) | undefined;
    const schedule = () => {
      if (disposed) return;
      window.clearTimeout(timer);
      timer = window.setTimeout(() => {
        void fetchContinueWatchingWithRetry(
          () => invoke<PlayItem[]>("get_continue_watching"),
          { retryDelaysMs: [500], isCancelled: () => disposed },
        ).then((res) => {
          if (!disposed && res.ok) {
            continueDegradedRef.current = false;
            setContinueList(res.items);
          }
        });
      }, 1200);
    };
    listen("watch-progress", schedule)
      .then((f) => {
        if (disposed) f();
        else un1 = f;
      })
      .catch(() => {});
    listen<{ phase?: string }>("mpv-load", (e) => {
      if (e.payload?.phase === "ended") schedule();
    })
      .then((f) => {
        if (disposed) f();
        else un2 = f;
      })
      .catch(() => {});
    return () => {
      disposed = true;
      window.clearTimeout(timer);
      un1?.();
      un2?.();
    };
  }, [guest]);

  // 卸载时清理后台补拉定时器
  useEffect(
    () => () => {
      if (continueRetryTimerRef.current !== null) {
        window.clearTimeout(continueRetryTimerRef.current);
        continueRetryTimerRef.current = null;
      }
    },
    [],
  );

  /** 单独静默刷新「继续观看」（用于快照恢复后校验新鲜度，或冷启动失败后的延迟补拉；失败绝不清空已有列表） */
  const refreshContinueWatching = useCallback((expectedSeq?: number) => {
    const targetSeq = expectedSeq ?? homeLoadSeqRef.current;
    void fetchContinueWatchingWithRetry(
      () => invoke<PlayItem[]>("get_continue_watching"),
      {
        retryDelaysMs: [500, 1200],
        isCancelled: () => homeLoadSeqRef.current !== targetSeq,
      },
    ).then((res) => {
      if (homeLoadSeqRef.current !== targetSeq) return;
      if (res.ok) {
        continueDegradedRef.current = false;
        setContinueList(res.items);
      } else if (res.error !== "cancelled") {
        void invoke("lat_trace", {
          msg: `[continue] 后台补拉继续观看失败（保留现有数据）: ${res.error}`,
        }).catch(() => {});
      }
    });
  }, []);

  const handleRemoveContinue = useCallback((guid: string, playGuid: string) => {
    setContinueList((prev) =>
      prev.filter((raw) => {
        const g = String(pick(raw, ["guid"]) ?? "");
        const pg = String(pick(raw, ["playGuid", "play_guid"]) ?? "") || g;
        return g !== guid && pg !== playGuid;
      }),
    );
  }, []);

  /** 按库分批并发加载第 1 页（并发上限 4，并严格校验 loadSeq 与 lib.guid 防竞态覆盖） */
  const fetchLibRowsBatched = useCallback(
    (
      libsArr: Lib[],
      loadSeq: number,
      onError?: (lib: Lib, err: unknown) => void,
    ) => {
      const CONCURRENCY = 4;
      let cursor = 0;
      const runNext = async () => {
        while (cursor < libsArr.length) {
          if (homeLoadSeqRef.current !== loadSeq) return;
          const idx = cursor++;
          const lib = libsArr[idx];
          try {
            const { list, total } = await fetchLibPage(lib.guid, null, 1);
            if (homeLoadSeqRef.current !== loadSeq) return;
            setLibRows((rows) => {
              if (!rows[idx] || rows[idx].lib.guid !== lib.guid) return rows;
              const next = [...rows];
              next[idx] = { lib, items: list, total };
              return next;
            });
          } catch (e) {
            if (homeLoadSeqRef.current === loadSeq) onError?.(lib, e);
          }
        }
      };
      const workers = Math.min(CONCURRENCY, libsArr.length);
      for (let w = 0; w < workers; w++) {
        void runNext();
      }
    },
    [],
  );

  const loadHome = useCallback(async () => {
    try {
      localStorage.removeItem("anibox-guest");
    } catch {
      /* ignore */
    }
    setGuest(false);
    setErr("");
    setHomeLoading(true);
    const seq0 = navSeqRef.current;
    const loadSeq = ++homeLoadSeqRef.current;
    if (continueRetryTimerRef.current !== null) {
      window.clearTimeout(continueRetryTimerRef.current);
      continueRetryTimerRef.current = null;
    }
    try {
      const [libData, contRes, car, sumData, favData] = await Promise.all([
        invoke<Lib[]>("get_media_libs"),
        fetchContinueWatchingWithRetry(
          () => invoke<PlayItem[]>("get_continue_watching"),
          {
            retryDelaysMs: [450, 1200],
            isCancelled: () => homeLoadSeqRef.current !== loadSeq,
          },
        ),
        invoke<{ list: MediaItem[]; total: number }>("get_carousel_items").catch(() => ({
          list: [],
          total: 0,
        })),
        invoke<Record<string, number>>("get_media_sum").catch(() => ({})),
        invoke<{ total: number }>("get_favorites", { page: 1 }).catch(() => ({ total: 0 })),
      ]);
      if (homeLoadSeqRef.current !== loadSeq) return;

      setSum(sumData ?? {});
      setFavTotal(typeof favData?.total === "number" ? favData.total : 0);
      const libsArr = (() => {
        const raw = libData as unknown;
        if (Array.isArray(raw)) return raw as Lib[];
        if (raw && typeof raw === "object") {
          const o = raw as { data?: unknown; list?: unknown };
          if (Array.isArray(o.data)) return o.data as Lib[];
          if (Array.isArray(o.list)) return o.list as Lib[];
        }
        return [] as Lib[];
      })();
      const carList = (car?.list ?? []).filter((it) => it && it.guid && it.title).slice(0, 8);

      const hydrated = hydrateCarouselFromCache(carList);
      const allHydrated =
        hydrated.items.length === 0 ||
        hydrated.items.every((it) => hydrated.hydratedGuids.has(it.guid));
      setLibs(libsArr);
      if (contRes.ok) {
        continueDegradedRef.current = false;
        setContinueList(contRes.items);
      } else {
        // 拉取失败绝不把已有/缓存的「继续观看」覆写为空数组：优先保旧值，并安排 3 秒后静默补拉
        continueDegradedRef.current = true;
        const fallback = readCachedContinueFallback(HOME_CACHE_KEY);
        setContinueList((prev) => (prev.length > 0 ? prev : fallback));
        if (contRes.error !== "cancelled") {
          void invoke("lat_trace", {
            msg: `[continue] 首页拉取继续观看失败（保留兜底并 3s 后补拉）: ${contRes.error}`,
          }).catch(() => {});
        }
        continueRetryTimerRef.current = window.setTimeout(() => {
          continueRetryTimerRef.current = null;
          if (homeLoadSeqRef.current === loadSeq) {
            refreshContinueWatching(loadSeq);
          }
        }, 3000);
      }
      setCarousel(hydrated.items);
      setCarouselBds(hydrated.bds);
      setCarouselPosters(hydrated.posters);
      setCarouselLogos(hydrated.logos);
      setCarouselMeta(hydrated.meta);
      setHomeArtPicks(hydrated.artPicks);
      setCarouselVisualReady(allHydrated);
      setLibRows(libsArr.map((l) => ({ lib: l, items: [], total: 0 })));

      if (navSeqRef.current === seq0 && (viewRef.current === "login" || viewRef.current === "home")) {
        setPage("home");
        setView("home");
      }

      const fallbackGate = allHydrated
        ? null
        : window.setTimeout(() => {
            if (homeLoadSeqRef.current === loadSeq) {
              setCarouselVisualReady(true);
            }
          }, 600);

      void (async () => {
        try {
          const rs = await Promise.allSettled(
            carList.map((it) => invoke<Record<string, unknown>>("get_item_detail", { guid: it.guid })),
          );
          if (homeLoadSeqRef.current !== loadSeq) return;

          const fnBds: Record<string, string> = {};
          const fnPosters: Record<string, string> = {};
          const fnLogos: Record<string, string> = {};
          const enrich: Record<string, Partial<MediaItem>> = {};
          const fb: { guid: string; it: MediaItem; arg: Record<string, unknown>; mediaType: "tv" | "movie" }[] = [];
          const str = (v: unknown): string => (v == null ? "" : String(v).trim());

          rs.forEach((r, i) => {
            const it = carList[i];
            const mediaType: "tv" | "movie" = isSeriesMediaType(it.type) ? "tv" : "movie";
            if (r.status === "fulfilled") {
              const d = r.value;
              const bd = pickLargestImg(d.backdrops) || pickImgStr(d, ["backdrops", "backdrop"]);
              if (bd) fnBds[it.guid] = imgUrl(bd, NAS_HERO_IMG_WIDTH);
              const ps = pickLargestImg(d.posters) || pickImgStr(d, ["posters", "poster"]);
              if (ps) fnPosters[it.guid] = ps;
              const lg = pickLandscapeLogo(d.logos) || pickImgStr(d, ["logos", "logo"]);
              if (lg) fnLogos[it.guid] = lg;

              const trim = str(pick(d, ["trim_id", "trimId"]));
              const tmdbId = extractTmdbId({
                tmdb_id: pick(d, ["tmdb_id", "tmdbId"]) as string | number | undefined,
                trim_id: trim,
              });
              const imdbId =
                str(pick(d, ["imdb_id", "imdbId"])) || (/^tt\d+$/i.test(trim) ? trim.toLowerCase() : "");

              fb.push({
                guid: it.guid,
                it,
                mediaType,
                arg: {
                  title: String(pick(d, ["tvTitle", "title"]) ?? it.title),
                  year: String(it.release_date || it.air_date || "").slice(0, 4),
                  mediaType,
                  trimId: trim || undefined,
                  tmdbId: tmdbId || undefined,
                  imdbId: imdbId || undefined,
                },
              });

              const ov = pick(d, ["overview"]);
              const va = pick(d, ["vote_average"]);
              const rd = pick(d, ["release_date", "air_date"]);
              const patch: Partial<MediaItem> = {};
              if (tmdbId) {
                const nId = Number(tmdbId);
                if (nId > 0) {
                  patch.tmdb_id = nId;
                  rememberTmdbId(it.guid, nId);
                }
              }
              if (ov && !it.overview) patch.overview = String(ov);
              if (va && (!it.vote_average || it.vote_average === "0")) patch.vote_average = String(va);
              if (rd && !it.release_date) patch.release_date = String(rd);
              if (Object.keys(patch).length) enrich[it.guid] = patch;
            } else {
              fb.push({
                guid: it.guid,
                it,
                mediaType,
                arg: {
                  title: it.title,
                  year: String(it.release_date || it.air_date || "").slice(0, 4),
                  mediaType,
                  tmdbId: it.tmdb_id ? String(it.tmdb_id) : undefined,
                },
              });
            }
          });

          const trs = await Promise.allSettled(
            fb.map(({ guid, arg, mediaType }) =>
              invoke<Record<string, unknown>>("tmdb_show_details", { arg }).then((d) => {
                if (d && !d.error) setCachedTmdb(guid, d);
                return {
                  guid,
                  mediaType,
                  tmdbId: Number(d?.tmdbId ?? 0) || 0,
                  backdrop: String(d?.heroBackdrop ?? "").trim(),
                  poster: String(d?.heroPoster ?? "").trim(),
                  logo: String(d?.titleLogo ?? "").trim(),
                  logoAlt: String(d?.titleLogoAlt ?? "").trim(),
                  meta: tmdbHeroMeta(d),
                };
              }),
            ),
          );
          if (homeLoadSeqRef.current !== loadSeq) return;

          const finalBds: Record<string, string> = { ...hydrated.bds };
          const finalPosters: Record<string, string> = { ...hydrated.posters };
          const finalLogos: Record<string, string> = { ...hydrated.logos };
          const finalMetas: Record<string, HeroMeta> = { ...hydrated.meta };
          const visualPatch: Record<string, Partial<Omit<CarouselVisualEntry, "updatedAt">>> = {};

          for (const it of carList) {
            if (!finalBds[it.guid] && fnBds[it.guid]) finalBds[it.guid] = fnBds[it.guid];
            if (!finalPosters[it.guid] && fnPosters[it.guid]) finalPosters[it.guid] = fnPosters[it.guid];
            if (!finalLogos[it.guid] && fnLogos[it.guid]) finalLogos[it.guid] = fnLogos[it.guid];
          }

          for (const t of trs) {
            if (t.status !== "fulfilled") continue;
            const v = t.value;
            const entry: Partial<Omit<CarouselVisualEntry, "updatedAt">> = {
              mediaType: v.mediaType,
            };
            if (v.tmdbId > 0) {
              entry.tmdbId = v.tmdbId;
              rememberTmdbId(v.guid, v.tmdbId);
              enrich[v.guid] = { ...(enrich[v.guid] ?? {}), tmdb_id: v.tmdbId };
            }
            if (v.backdrop) {
              const u = tmdbImg(v.backdrop, tmdbBackdropSize());
              finalBds[v.guid] = u;
              entry.backdrop = u;
            } else if (fnBds[v.guid]) {
              entry.backdrop = fnBds[v.guid];
            }
            if (v.poster) {
              const u = tmdbImg(v.poster, "w780");
              finalPosters[v.guid] = u;
              entry.poster = u;
            } else if (fnPosters[v.guid]) {
              entry.poster = fnPosters[v.guid];
            }
            const lg = v.logo || v.logoAlt;
            if (lg) {
              const u = tmdbImg(lg, "w500");
              finalLogos[v.guid] = u;
              entry.logo = u;
            } else if (fnLogos[v.guid]) {
              entry.logo = fnLogos[v.guid];
            }
            if (Object.keys(v.meta).length) {
              finalMetas[v.guid] = v.meta;
              entry.meta = v.meta;
            }
            visualPatch[v.guid] = entry;
          }

          saveCarouselVisualEntries(visualPatch);

          const finalItems = hydrated.items.map((it) =>
            enrich[it.guid] ? { ...it, ...enrich[it.guid] } : it,
          );

          const ownerPairs: { guid: string; owner: string }[] = [];
          for (const it of finalItems) {
            const owner = resolveCarouselOwner(it);
            if (owner) ownerPairs.push({ guid: it.guid, owner });
          }
          let diskPicks: Record<string, ArtworkPicks> = { ...hydrated.artPicks };
          if (ownerPairs.length > 0) {
            try {
              const byOwner = await readDetailArtworkBatch(ownerPairs.map((p) => p.owner));
              if (homeLoadSeqRef.current !== loadSeq) return;
              const nextPicks: Record<string, ArtworkPicks> = {};
              for (const { guid, owner } of ownerPairs) {
                const p = byOwner[owner];
                if (p && Object.keys(p).length > 0) nextPicks[guid] = p;
              }
              diskPicks = nextPicks;
            } catch {
              /* 磁盘读取失败保留已注水偏好 */
            }
          }

          if (homeLoadSeqRef.current !== loadSeq) return;
          if (fallbackGate != null) window.clearTimeout(fallbackGate);

          setCarousel((prev) =>
            prev.map((it) => (enrich[it.guid] ? { ...it, ...enrich[it.guid] } : it)),
          );
          setCarouselBds(finalBds);
          setCarouselPosters(finalPosters);
          setCarouselLogos(finalLogos);
          setCarouselMeta(finalMetas);
          setHomeArtPicks(diskPicks);
          setCarouselVisualReady(true);
        } finally {
          if (fallbackGate != null) window.clearTimeout(fallbackGate);
        }
      })();

      fetchLibRowsBatched(libsArr, loadSeq, (lib, e) =>
        reportErr(e, `加载媒体库「${lib.title}」失败`),
      );
    } catch (e) {
      if (homeLoadSeqRef.current === loadSeq) {
        reportErr(e);
        if (viewRef.current === "login" || viewRef.current === "home") setView("home");
      }
    } finally {
      if (homeLoadSeqRef.current === loadSeq) setHomeLoading(false);
    }
  }, [
    fetchLibRowsBatched,
    navSeqRef,
    refreshContinueWatching,
    reportErr,
    setErr,
    setGuest,
    setPage,
    setView,
    viewRef,
  ]);

  const loadGuestHome = useCallback(async () => {
    setErr("");
    setHomeLoading(true);
    const seq0 = navSeqRef.current;
    // 修复竞态：游客加载同样参与 homeLoadSeqRef，防止慢返回的游客结果覆盖已登录首页
    const loadSeq = ++homeLoadSeqRef.current;
    try {
      const mediaLibsP = invoke<Lib[]>("get_media_libs").catch(() => [] as Lib[]);
      const [animeRes, tvRes] = await Promise.allSettled([
        invoke<{ items?: TmdbDiscoverItem[] }>("tmdb_discover", {
          arg: { mode: "anime", mediaType: "tv", page: 1 },
        }),
        invoke<{ items?: TmdbDiscoverItem[] }>("tmdb_discover", {
          arg: { mode: "trending", mediaType: "tv", page: 1 },
        }),
      ]);
      if (homeLoadSeqRef.current !== loadSeq) return;

      const items: MediaItem[] = [];
      const bds: Record<string, string> = {};
      const posters: Record<string, string> = {};
      const guestMeta: Record<string, HeroMeta> = {};
      const visualPatch: Record<string, Partial<Omit<CarouselVisualEntry, "updatedAt">>> = {};
      const used = new Set<number>();

      const appendBatch = (res: PromiseSettledResult<{ items?: TmdbDiscoverItem[] }>) => {
        if (res.status !== "fulfilled") return;
        for (const it of (res.value?.items ?? []).slice(0, 3)) {
          const id = Number(it.tmdbId) || 0;
          const title = String(it.title || it.originalTitle || "").trim();
          if (!id || !title || used.has(id)) continue;
          used.add(id);
          const guid = `guest-tmdb-${id}`;
          const posterUrl = it.poster ? tmdbImg(it.poster, "w500") : undefined;
          const bdUrl = it.backdropPath ? tmdbImg(it.backdropPath, tmdbBackdropSize()) : undefined;
          items.push({
            guid,
            title,
            type: "TV",
            tmdb_id: id,
            poster: posterUrl,
            overview: it.overview || "",
            vote_average: it.rating ? String(it.rating) : "",
            release_date: it.date || (it.year ? `${it.year}-01-01` : ""),
          });
          if (bdUrl) bds[guid] = bdUrl;
          if (posterUrl) posters[guid] = posterUrl;
          if (it.genres?.length) guestMeta[guid] = { genres: it.genres.slice(0, MAX_GENRES) };
          visualPatch[guid] = {
            tmdbId: id,
            mediaType: "tv",
            backdrop: bdUrl,
            poster: posterUrl,
            meta: guestMeta[guid],
          };
        }
      };

      appendBatch(animeRes);
      appendBatch(tvRes);

      saveCarouselVisualEntries(visualPatch);
      const hydrated = hydrateCarouselFromCache(items, {
        bds,
        posters,
        logos: {},
        meta: guestMeta,
      });

      setLibs([]);
      setContinueList([]);
      setCarousel(hydrated.items);
      setCarouselBds(hydrated.bds);
      setCarouselPosters(hydrated.posters);
      setCarouselLogos(hydrated.logos);
      setCarouselMeta(hydrated.meta);
      setHomeArtPicks(hydrated.artPicks);
      setCarouselVisualReady(true);
      setLibRows([]);
      setSum({});

      const guestLibs = await mediaLibsP;
      if (homeLoadSeqRef.current !== loadSeq) return;
      const guestLibArr = Array.isArray(guestLibs) ? guestLibs : [];
      setLibs(guestLibArr);
      setLibRows(guestLibArr.map((l) => ({ lib: l, items: [], total: 0 })));
      fetchLibRowsBatched(guestLibArr, loadSeq);

      if (navSeqRef.current === seq0 && (viewRef.current === "login" || viewRef.current === "home")) {
        setPage("home");
        setView("home");
      }
    } catch {
      /* 游客态异常静默降级 */
    } finally {
      if (homeLoadSeqRef.current === loadSeq) setHomeLoading(false);
    }
  }, [fetchLibRowsBatched, navSeqRef, setErr, setPage, setView, viewRef]);

  // 启动快照恢复
  const restoreHomeSnapshot = useCallback((): boolean => {
    try {
      const raw = localStorage.getItem(HOME_CACHE_KEY);
      const c = raw ? JSON.parse(raw) : null;
      if (
        !c ||
        c.v !== 2 ||
        typeof c.t !== "number" ||
        Date.now() - c.t > 30 * 60 * 1000 ||
        !Array.isArray(c.carousel) ||
        !c.carousel.length ||
        !Array.isArray(c.libs)
      ) {
        return false;
      }
      const loadSeq = ++homeLoadSeqRef.current;
      continueDegradedRef.current = false;
      setLibs(c.libs);
      setContinueList(unwrapContinueList(c.continueList));
      const hydrated = hydrateCarouselFromCache(c.carousel, {
        bds: c.carouselBds ?? {},
        posters: c.carouselPosters ?? {},
        logos: c.carouselLogos ?? {},
        meta: c.carouselMeta && typeof c.carouselMeta === "object" ? c.carouselMeta : {},
        artPicks: c.homeArtPicks && typeof c.homeArtPicks === "object" ? c.homeArtPicks : {},
      });
      setCarousel(hydrated.items);
      setCarouselBds(hydrated.bds);
      setCarouselPosters(hydrated.posters);
      setCarouselLogos(hydrated.logos);
      setCarouselMeta(hydrated.meta);
      setHomeArtPicks(hydrated.artPicks);
      setCarouselVisualReady(true);
      setSum(c.sum ?? {});
      setFavTotal(typeof c.favTotal === "number" ? c.favTotal : 0);
      void refreshFavTotal();
      // 快照恢复后静默校对一次「继续观看」，防止跨端新进度或历史空快照滞留长达 30 分钟
      refreshContinueWatching(loadSeq);
      const rows0: LibRow[] =
        Array.isArray(c.libRows) && c.libRows.length
          ? c.libRows
          : c.libs.map((l: Lib) => ({ lib: l, items: [], total: 0 }));
      setLibRows(rows0);
      const emptyLibs = rows0.filter((r) => !r.items.length).map((r) => r.lib);
      if (emptyLibs.length) {
        emptyLibs.forEach((lib) => {
          const idx = rows0.findIndex((r) => r.lib.guid === lib.guid);
          if (idx < 0) return;
          fetchLibPage(lib.guid, null, 1)
            .then((pg) => {
              if (homeLoadSeqRef.current !== loadSeq) return;
              setLibRows((prev) => {
                if (!prev[idx] || prev[idx].lib.guid !== lib.guid) return prev;
                const next = [...prev];
                next[idx] = { lib: next[idx].lib, items: pg.list, total: pg.total };
                return next;
              });
            })
            .catch((e) => {
              if (homeLoadSeqRef.current === loadSeq) reportErr(e, `加载媒体库「${lib.title}」失败`);
            });
        });
      }
      setPage("home");
      setView("home");
      return true;
    } catch {
      return false;
    }
  }, [refreshContinueWatching, refreshFavTotal, reportErr, setPage, setView]);

  // 磁盘艺术图偏好静默校对
  useEffect(() => {
    if (carousel.length === 0) {
      setHomeArtPicks((prev) => (Object.keys(prev).length === 0 ? prev : {}));
      return;
    }
    const pairs: { guid: string; owner: string }[] = [];
    for (const it of carousel) {
      const owner = resolveCarouselOwner(it);
      if (owner) pairs.push({ guid: it.guid, owner });
    }
    if (pairs.length === 0) return;
    let alive = true;
    readDetailArtworkBatch(pairs.map((p) => p.owner))
      .then((byOwner) => {
        if (!alive) return;
        const next: Record<string, ArtworkPicks> = {};
        for (const { guid, owner } of pairs) {
          const picks = byOwner[owner];
          if (picks && Object.keys(picks).length > 0) next[guid] = picks;
        }
        setHomeArtPicks((prev) => {
          const prevKeys = Object.keys(prev);
          const nextKeys = Object.keys(next);
          if (
            prevKeys.length === nextKeys.length &&
            nextKeys.every((k) => {
              const a = prev[k];
              const b = next[k];
              return (
                a &&
                b &&
                (a.backdrop ?? "") === (b.backdrop ?? "") &&
                (a.poster ?? "") === (b.poster ?? "") &&
                (a.logo ?? "") === (b.logo ?? "")
              );
            })
          ) {
            return prev;
          }
          return next;
        });
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, [carousel, artPrefsTick]);

  // 详情页艺术图偏好变更广播（修复 StrictMode listen 竞态与缺少 catch）
  useEffect(() => {
    let alive = true;
    let un: (() => void) | undefined;
    listen<ArtworkPrefChangedPayload>("artwork://prefs-changed", (e) => {
      if (!alive) return;
      setHomeArtPicks((prev) => patchHomeArtPicksFromEvent(carouselRef.current, prev, e.payload));
      setArtPrefsTick((n) => n + 1);
    })
      .then((f) => {
        if (alive) un = f;
        else f();
      })
      .catch(() => {});
    return () => {
      alive = false;
      un?.();
    };
  }, []);

  // 网盘 / Emby 媒体库增删或退出登录时立刻清掉首页快照并按当前身份重拉首页
  const guestRef = useRef(guest);
  guestRef.current = guest;
  useEffect(() => {
    const reload = () => {
      try {
        localStorage.removeItem(HOME_CACHE_KEY);
      } catch {
        /* ignore */
      }
      if (guestRef.current) {
        void loadGuestHome().catch(() => {});
      } else {
        void loadHome().catch(() => {});
      }
    };
    window.addEventListener(CLOUD_LIB_CHANGED, reload);
    return () => window.removeEventListener(CLOUD_LIB_CHANGED, reload);
  }, [loadGuestHome, loadHome]);

  // 首页快照轻量化落盘（防抖 1200ms + 每库截断至首屏 16 条，避免主线程卡顿）
  useEffect(() => {
    if (guest || !carousel.length) return;
    if (view !== "home" && view !== "detail") return;
    const t = window.setTimeout(() => {
      try {
        const slimRows = libRows.map((row) => ({
          lib: row.lib,
          total: row.total,
          items: row.items.slice(0, SNAPSHOT_MAX_ITEMS_PER_LIB).map(slimMediaForSnapshot),
        }));
        // 若本次「继续观看」拉取降级失败且内存中为空，保留磁盘里原有非空继续观看，避免坏空值覆写快照
        const persistedContinue =
          continueList.length > 0 || !continueDegradedRef.current
            ? continueList
            : readCachedContinueFallback(HOME_CACHE_KEY);
        localStorage.setItem(
          HOME_CACHE_KEY,
          JSON.stringify({
            v: 2,
            t: Date.now(),
            libs,
            continueList: persistedContinue,
            carousel: carousel.map(slimMediaForSnapshot),
            carouselBds,
            carouselPosters,
            carouselLogos,
            carouselMeta,
            homeArtPicks,
            sum,
            favTotal,
            libRows: slimRows,
          }),
        );
      } catch {
        /* 配额满忽略 */
      }
    }, 1200);
    return () => window.clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [
    view,
    libs,
    continueList,
    carousel,
    carouselBds,
    carouselPosters,
    carouselLogos,
    carouselMeta,
    homeArtPicks,
    sum,
    favTotal,
    libRows,
  ]);

  // 使用 useMemo 缓存派生轮播视觉对象，消除每次 App 重渲染生成新对象引发下游 effect 抖动
  const composedCarousel = useMemo(() => {
    const composed = composeCarouselMedia(
      carousel,
      carouselBds,
      carouselPosters,
      carouselLogos,
      homeArtPicks,
    );
    const bds: Record<string, string> = {};
    for (const [k, v] of Object.entries(composed.bds)) {
      bds[k] = syncTmdbBackdropQuality(v);
    }
    return {
      bds,
      posters: composed.posters,
      logos: composed.logos,
    };
    // hdStills4k 变化时重算 syncTmdbBackdropQuality
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [carousel, carouselBds, carouselPosters, carouselLogos, homeArtPicks, hdStills4k]);

  const clearHomeState = useCallback(() => {
    homeLoadSeqRef.current += 1;
    continueDegradedRef.current = false;
    if (continueRetryTimerRef.current !== null) {
      window.clearTimeout(continueRetryTimerRef.current);
      continueRetryTimerRef.current = null;
    }
    clearCarouselVisualCache();
    setCarousel([]);
    setCarouselBds({});
    setCarouselPosters({});
    setCarouselLogos({});
    setCarouselMeta({});
    setHomeArtPicks({});
    setCarouselVisualReady(true);
    setLibRows([]);
    setLibs([]);
    setContinueList([]);
    setSum({});
    setFavTotal(null);
  }, []);

  return {
    libs,
    continueList,
    carousel,
    carouselBdsWithPrefs: composedCarousel.bds,
    carouselPostersWithPrefs: composedCarousel.posters,
    carouselLogosWithPrefs: composedCarousel.logos,
    carouselMeta,
    carouselVisualReady,
    libRows,
    hiddenLibs,
    toggleHiddenLib,
    homeLoading,
    sum,
    favTotal,
    loadHome,
    loadGuestHome,
    restoreHomeSnapshot,
    refreshContinueWatching,
    handleRemoveContinue,
    clearHomeState,
  };
}
