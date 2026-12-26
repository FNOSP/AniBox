// pages/HomePage.tsx —— 首页容器（页面域数据编排，同步桌面端 App.tsx 最新双轮播链路）。
// 编排内容：媒体库 / 继续观看 / 轮播 0ms 缓存注水与 600ms 防闪切闸门 /
// 飞牛详情兜底 + TMDB 首张高清图（横图/竖版海报/Logo/标签行）聚合 /
// 艺术图偏好批量校对与 artwork://prefs-changed 实时同步 / 动态海报环境光上报。
import { memo, useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useRefresh } from "../hooks/useRefresh";
import { invoke } from "../platform";
import { listen } from "../platform/events";
import { HomeView } from "../components/home/HomeView";
import type { DeleteMediaTarget } from "../components/common/DeleteMediaModal";
import { HomeSkeleton } from "../components/home/HomeSkeleton";
import { rememberTmdbId, setCachedTmdb } from "../components/detail/detailVisualCache";
import { fetchLibPage } from "../lib/api";
import { pickImgStr, pickLargestImg, syncTmdbBackdropQuality, tmdbBackdropSize, tmdbImg } from "../lib/images";
import { pick } from "../lib/format";
import { tmdbHeroMeta, type HeroMeta } from "../lib/heroMeta";
import {
  extractTmdbId,
  isSeriesMediaType,
  readDetailArtworkBatch,
  type ArtworkPicks,
} from "../lib/detailArtwork";
import {
  composeCarouselMedia,
  hydrateCarouselFromCache,
  patchHomeArtPicksFromEvent,
  resolveCarouselOwner,
  saveCarouselVisualEntries,
  type ArtworkPrefChangedPayload,
  type CarouselVisualEntry,
} from "../lib/homeCarouselCache";
import type { AppSettings, ChromeTone, Lib, MediaItem, PersonTarget, PlayTarget } from "../types";

export const HomePage = memo(function HomePage({
  active = true,
  libs,
  settings,
  reportErr,
  onOpenItem,
  onOpenLib,
  onOpenFolder,
  onPlay,
  onOpenPerson,
  onOpenSettings,
  onLoadLibs,
  onHeroTone,
  onHeroSrc,
  onMatchMeta,
  onUnscrapMeta,
  onEditMeta,
  onRefreshMeta,
  onDeleteMedia,
}: {
  active?: boolean;
  libs: Lib[];
  settings: AppSettings;
  reportErr: (e: unknown, ctx?: string) => void;
  onOpenItem: (item: MediaItem) => void;
  onOpenLib: (lib: Lib) => void;
  onOpenFolder?: (lib: Lib, folder: MediaItem) => void;
  onPlay: (t: PlayTarget) => void;
  onOpenPerson: (t: PersonTarget) => void;
  onOpenSettings: () => void;
  onLoadLibs: () => Promise<Lib[]>;
  onHeroTone?: (tone: ChromeTone) => void;
  onHeroSrc?: (src: string | null) => void;
  onMatchMeta?: (item: MediaItem) => void;
  onUnscrapMeta?: (item: MediaItem) => void;
  onEditMeta?: (item: MediaItem) => void;
  onRefreshMeta?: (item: MediaItem) => void;
  onDeleteMedia?: (target: DeleteMediaTarget) => void;
}) {
  const [continueList, setContinueList] = useState<any[]>([]);
  const [carousel, setCarousel] = useState<MediaItem[]>([]);
  const [carouselBds, setCarouselBds] = useState<Record<string, string>>({});
  const [carouselPosters, setCarouselPosters] = useState<Record<string, string>>({});
  const [carouselLogos, setCarouselLogos] = useState<Record<string, string>>({});
  const [carouselMeta, setCarouselMeta] = useState<Record<string, HeroMeta>>({});
  const [homeArtPicks, setHomeArtPicks] = useState<Record<string, ArtworkPicks>>({});
  const [carouselVisualReady, setCarouselVisualReady] = useState(true);
  const [artPrefsTick, setArtPrefsTick] = useState(0);
  const [libRows, setLibRows] = useState<{ lib: Lib; items: MediaItem[]; total: number }[]>([]);
  const [hiddenLibs, setHiddenLibs] = useState<string[]>(() => {
    try {
      const v = JSON.parse(localStorage.getItem("fntv-hidden-libs") || "[]");
      return Array.isArray(v) ? v.filter((x) => typeof x === "string") : [];
    } catch {
      return [];
    }
  });
  const [loaded, setLoaded] = useState(false);
  const loadedOnce = useRef(false);
  const homeLoadSeqRef = useRef(0);
  const carouselRef = useRef<MediaItem[]>([]);
  carouselRef.current = carousel;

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

  const loadHome = useCallback(async () => {
    if (!loadedOnce.current) {
      setLoaded(false);
    }
    try {
      const libData = await onLoadLibs();
      const libsArr = Array.isArray(libData) ? libData : [];
      const [cont, car] = await Promise.all([
        invoke<any>("get_continue_watching").catch(() => null),
        invoke<any>("get_carousel_items").catch(() => null),
      ]);
      const contArr = Array.isArray(cont?.data) ? cont.data : Array.isArray(cont) ? cont : [];
      const carList = ((car?.data?.list ?? car?.list ?? []) as MediaItem[])
        .filter((it: any) => it && it.guid && it.title)
        .slice(0, 8);
      const loadSeq = ++homeLoadSeqRef.current;

      // 0ms 同步注水：已缓存过的轮播条目首帧即落位 TMDB 首张图 / 用户偏好图，零闪烁切图
      const hydrated = hydrateCarouselFromCache(carList);
      const allHydrated =
        hydrated.items.length === 0 ||
        hydrated.items.every((it) => hydrated.hydratedGuids.has(it.guid));
      setContinueList(contArr);
      setCarousel(hydrated.items);
      setCarouselBds(hydrated.bds);
      setCarouselPosters(hydrated.posters);
      setCarouselLogos(hydrated.logos);
      setCarouselMeta(hydrated.meta);
      setHomeArtPicks(hydrated.artPicks);
      setCarouselVisualReady(allHydrated);
      // 刷新时保留已有媒体库行，原地平滑替换，避免整页闪成空白骨架
      setLibRows((prev) =>
        prev.length === libsArr.length && prev.every((r, idx) => r.lib.guid === libsArr[idx]?.guid)
          ? prev
          : libsArr.map((l) => ({
              lib: l,
              items: prev.find((p) => p.lib.guid === l.guid)?.items ?? [],
              total: prev.find((p) => p.lib.guid === l.guid)?.total ?? 0,
            })),
      );

      // 全新未缓存条目的慢网兜底闸门：600ms 内等待 TMDB 首图聚合，超时再放行飞牛兜底
      const fallbackGate = allHydrated
        ? null
        : window.setTimeout(() => {
            if (homeLoadSeqRef.current === loadSeq) {
              setCarouselVisualReady(true);
            }
          }, 600);

      // 轮播条目聚合解析链：飞牛详情（锚点 + 兜底）→ TMDB 首张图 → 服务端艺术图偏好，原子提交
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
            if (r.status === "fulfilled" && r.value) {
              const d = ((r.value as any)?.data ?? r.value) as Record<string, unknown>;
              const bd = pickLargestImg(d.backdrops) || pickImgStr(d, ["backdrops", "backdrop"]);
              if (bd) fnBds[it.guid] = bd;
              const ps = pickLargestImg(d.posters) || pickImgStr(d, ["posters", "poster"]);
              if (ps) fnPosters[it.guid] = ps;
              const lg = pickImgStr(d, ["logos", "logo"]);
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

          // 拉取 TMDB 详情（走 tmdb_show_details 已解包通道，对齐桌面首张图规则）
          const trs = await Promise.allSettled(
            fb.map(({ guid, arg, mediaType }) =>
              invoke<Record<string, unknown>>("tmdb_show_details", { arg }).then((d) => {
                if (d && !d.error) setCachedTmdb(guid, d);
                return {
                  guid,
                  mediaType,
                  tmdbId: Number(d?.tmdbId ?? 0) || 0,
                  backdrop: String(d?.heroBackdrop ?? d?.backdropPath ?? "").trim(),
                  poster: String(d?.heroPoster ?? d?.posterPath ?? "").trim(),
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

          // 先放飞牛兜底（仅填补空缺，绝不拿飞牛糊图覆盖已存在的 TMDB 首图）
          for (const it of carList) {
            if (!finalBds[it.guid] && fnBds[it.guid]) finalBds[it.guid] = fnBds[it.guid];
            if (!finalPosters[it.guid] && fnPosters[it.guid]) finalPosters[it.guid] = fnPosters[it.guid];
            if (!finalLogos[it.guid] && fnLogos[it.guid]) finalLogos[it.guid] = fnLogos[it.guid];
          }

          // 再以 TMDB 首张图片为权威默认图覆盖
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

          // 同步批量校对服务端保存的用户艺术图偏好，与 TMDB 首图同帧提交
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
              /* 服务端读取失败保留已注水偏好 */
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

      // 每个库的第一页（并行）；校验 loadSeq 防止刷新竞态覆盖，并按 lib.guid 定位更新
      libsArr.forEach((lib) => {
        fetchLibPage(lib.guid, null, 1)
          .then(async (res) => {
            if (homeLoadSeqRef.current !== loadSeq) return null;
            if (res.list.length === 0) {
              const relaxed = await fetchLibPage(lib.guid, null, 1, null, null, null, true).catch(() => null);
              if (homeLoadSeqRef.current !== loadSeq) return null;
              if (relaxed && relaxed.list.length > 0) return relaxed;
              const byParent = await fetchLibPage(lib.guid, lib.guid, 1, null, "sort_title", "ASC", true).catch(() => null);
              if (homeLoadSeqRef.current !== loadSeq) return null;
              if (byParent && byParent.list.length > 0) return byParent;
            }
            return res;
          })
          .then((res) => {
            if (!res || homeLoadSeqRef.current !== loadSeq) return;
            const { list, total } = res;
            setLibRows((rows) =>
              rows.map((row) => (row.lib.guid === lib.guid ? { lib, items: list, total } : row)),
            );
          })
          .catch((e) => {
            if (homeLoadSeqRef.current === loadSeq) {
              reportErr(e, `加载媒体库「${lib.title}」失败`);
            }
          });
      });
    } catch (e) {
      reportErr(e);
    } finally {
      setLoaded(true);
    }
  }, [onLoadLibs, reportErr]);

  useEffect(() => {
    if (loadedOnce.current) return;
    loadedOnce.current = true;
    void loadHome();
  }, [loadHome]);

  // 顶栏刷新通道（RefreshContext）：仅在首页处于激活态时强制重拉，并回报 busy 驱动顶栏旋转
  const { tick: refreshTick, reportBusy } = useRefresh();
  const lastRefreshTick = useRef(refreshTick);
  useEffect(() => {
    if (refreshTick === lastRefreshTick.current) return;
    lastRefreshTick.current = refreshTick;
    if (!active) return;
    reportBusy("home", true);
    void loadHome().finally(() => reportBusy("home", false));
  }, [refreshTick, active, loadHome, reportBusy]);

  // 首页图片偏好后台校对：仅在详情页发出 artwork://prefs-changed（artPrefsTick > 0）后触发，
  // 避免首次加载时与 loadHome 内部的 readDetailArtworkBatch 重复并发拉取 3 次
  useEffect(() => {
    if (artPrefsTick === 0) return;
    const list = carouselRef.current;
    if (list.length === 0) {
      setHomeArtPicks((prev) => (Object.keys(prev).length === 0 ? prev : {}));
      return;
    }
    const pairs: { guid: string; owner: string }[] = [];
    for (const it of list) {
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
          if (picks && Object.keys(picks).length > 0) {
            next[guid] = picks;
          }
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
      .catch(() => {
        /* 服务端读取失败保留既有偏好状态，避免误清空 */
      });
    return () => {
      alive = false;
    };
  }, [artPrefsTick]);

  // 详情页改完艺术图偏好 → 0ms 原地同步首页轮播，并触发一次后台校对（修复异步 listen 卸载泄漏）
  useEffect(() => {
    let disposed = false;
    let un: (() => void) | undefined;
    void listen<ArtworkPrefChangedPayload>("artwork://prefs-changed", (e) => {
      setHomeArtPicks((prev) => patchHomeArtPicksFromEvent(carouselRef.current, prev, e.payload));
      setArtPrefsTick((n) => n + 1);
    }).then((f) => {
      if (disposed) f();
      else un = f;
    });
    return () => {
      disposed = true;
      un?.();
    };
  }, []);

  // 「继续观看」刷新信号（仅监听 App 统一转发的单一通道，彻底消除双发请求 + 补齐防抖与卸载清理）
  useEffect(() => {
    let alive = true;
    let timer: number | null = null;
    const refreshContinue = () => {
      if (timer !== null) window.clearTimeout(timer);
      timer = window.setTimeout(() => {
        timer = null;
        if (!alive) return;
        invoke<any>("get_continue_watching")
          .then((c) => {
            if (!alive) return;
            const arr = Array.isArray(c?.data) ? c.data : Array.isArray(c) ? c : [];
            setContinueList(arr);
          })
          .catch(() => {});
      }, 1200);
    };
    window.addEventListener("anibox-page-watch-progress", refreshContinue);
    return () => {
      alive = false;
      if (timer !== null) window.clearTimeout(timer);
      window.removeEventListener("anibox-page-watch-progress", refreshContinue);
    };
  }, []);

  const [hdStillsTick, setHdStillsTick] = useState(0);
  useEffect(() => {
    const onChanged = () => setHdStillsTick((n) => n + 1);
    window.addEventListener("anibox:hd-stills-changed", onChanged);
    return () => window.removeEventListener("anibox:hd-stills-changed", onChanged);
  }, []);

  const {
    bds: carouselBdsWithPrefs,
    posters: carouselPostersWithPrefs,
    logos: carouselLogosWithPrefs,
  } = useMemo(() => {
    const composed = composeCarouselMedia(carousel, carouselBds, carouselPosters, carouselLogos, homeArtPicks);
    const bds: Record<string, string> = {};
    for (const [k, v] of Object.entries(composed.bds)) {
      bds[k] = syncTmdbBackdropQuality(v);
    }
    return { bds, posters: composed.posters, logos: composed.logos };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [carousel, carouselBds, carouselPosters, carouselLogos, homeArtPicks, hdStillsTick]);

  const handleOpenFolder = useCallback(
    (lib: Lib, folder: MediaItem) => (onOpenFolder ? onOpenFolder(lib, folder) : onOpenLib(lib)),
    [onOpenFolder, onOpenLib],
  );

  const handleRemoveContinue = useCallback((guid: string, playGuid: string) => {
    setContinueList((prev) =>
      prev.filter((raw) => {
        const g = String(pick(raw, ["guid"]) ?? "");
        const pg = String(pick(raw, ["playGuid", "play_guid"]) ?? "") || g;
        return g !== guid && pg !== playGuid;
      }),
    );
  }, []);

  if (!loaded && carousel.length === 0 && libRows.every((r) => r.items.length === 0)) {
    return <HomeSkeleton />;
  }

  return (
    <HomeView
      libs={libs}
      hiddenLibs={hiddenLibs}
      onToggleHiddenLib={toggleHiddenLib}
      continueList={continueList as any}
      carousel={carousel}
      carouselBds={carouselBdsWithPrefs}
      carouselPosters={carouselPostersWithPrefs}
      carouselLogos={carouselLogosWithPrefs}
      carouselMeta={carouselMeta}
      carouselVisualReady={carouselVisualReady}
      homeActive={active}
      carouselLogoOn={settings.carouselLogo !== false}
      carouselStyle={settings.carouselStyle ?? "spotlight"}
      launchPage={settings.launchPage === "discover" ? "home" : (settings.launchPage as any) ?? "home"}
      libRows={libRows}
      onOpenLib={onOpenLib}
      onOpenFolder={handleOpenFolder}
      onPlay={onPlay as any}
      onOpenItem={onOpenItem}
      onHeroTone={onHeroTone}
      onHeroSrc={onHeroSrc}
      onMatchMeta={onMatchMeta}
      onUnscrapMeta={onUnscrapMeta}
      onEditMeta={onEditMeta}
      onRefreshMeta={onRefreshMeta}
      onDeleteMedia={onDeleteMedia}
      onRemoveContinue={handleRemoveContinue}
    />
  );
});
