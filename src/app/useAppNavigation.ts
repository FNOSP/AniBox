/* 桌面端前端导航与路由状态机 Hook（从 App.tsx 抽离）。 */
import { useCallback, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { useDelayedUnmount } from "../hooks/useDelayedUnmount";
import { bgmImg } from "../lib/images";
import { DUR, prefersReducedMotion } from "../lib/motion";
import type {
  AppSettings,
  BgmCalendarItem,
  Lib,
  MediaItem,
  PersonTarget,
  PersonWork,
  TmdbDiscoverItem,
} from "../types";
import { normalizeLaunchPage } from "./useAppSettings";

export type AppView =
  | "login"
  | "home"
  | "discover"
  | "lib"
  | "detail"
  | "history"
  | "person"
  | "javhub"
  | "cloud115"
  | "gallery"
  | "resource"
  | "smart-skip";

export type DetailOrigin = "lib" | "discover" | "home" | "history" | "person";

export function useAppNavigation({
  settingsRef,
  guest,
  onRequireGuestLogin,
}: {
  settingsRef: React.RefObject<AppSettings>;
  guest: boolean;
  onRequireGuestLogin: () => void;
}) {
  const [view, setView] = useState<AppView>("login");
  const [page, setPage] = useState<"home" | "discover">("home");
  const viewRef = useRef<AppView>(view);
  viewRef.current = view;
  const navSeqRef = useRef(0);

  const [activeLib, setActiveLib] = useState<Lib | null>(null);
  const [libFolder, setLibFolder] = useState<MediaItem | null>(null);
  const [detailItem, setDetailItem] = useState<MediaItem | null>(null);
  const [detailFrom, setDetailFrom] = useState<DetailOrigin>("home");
  const [personTarget, setPersonTarget] = useState<PersonTarget | null>(null);
  const personOriginRef = useRef<{ item: MediaItem | null; from: DetailOrigin } | null>(null);

  const [paneAnim, setPaneAnim] = useState<{
    dir: "to-discover" | "to-home";
    leaving: "home" | "discover";
  } | null>(null);
  const animTimer = useRef<number | null>(null);
  const [libEnterAnim, setLibEnterAnim] = useState(false);

  const [detailMounted, detailClosing] = useDelayedUnmount(view === "detail" && !!detailItem);
  const [personMounted, personClosing] = useDelayedUnmount(view === "person" && !!personTarget);
  const [libMounted, libClosing] = useDelayedUnmount(view === "lib" && !!activeLib);
  const [historyMounted, historyClosing] = useDelayedUnmount(view === "history");
  const [smartSkipMounted, smartSkipClosing] = useDelayedUnmount(view === "smart-skip");

  const clearPaneAnim = useCallback(() => {
    if (animTimer.current) {
      window.clearTimeout(animTimer.current);
      animTimer.current = null;
    }
    setPaneAnim(null);
  }, []);

  const applyLaunchPage = useCallback(
    (seq0?: number) => {
      if (seq0 !== undefined && navSeqRef.current !== seq0) return;
      if (viewRef.current !== "home" && viewRef.current !== "discover" && viewRef.current !== "login")
        return;
      const target = normalizeLaunchPage(settingsRef.current.launchPage);
      viewRef.current = target;
      setPage(target);
      setView(target);
    },
    [settingsRef],
  );

  const goDiscover = useCallback(() => {
    navSeqRef.current += 1;
    viewRef.current = "discover";
    setPage("discover");
    setView("discover");
  }, []);

  const openItem = useCallback(
    (item: MediaItem) => {
      if (guest && !item.guid?.startsWith("fncloud:") && !item.guid?.startsWith("fnemby:")) {
        onRequireGuestLogin();
        return;
      }
      if (item.guid?.startsWith("fncloud:") || item.guid?.startsWith("fnemby:")) {
        setDetailItem(item);
        setDetailFrom(viewRef.current === "lib" ? "lib" : "home");
        setView("detail");
        return;
      }
      const t = String((item as Record<string, unknown>).type ?? "");
      if (t === "Episode" || t === "Season") {
        const q = String(
          (item as Record<string, unknown>).tv_title ??
            (item as Record<string, unknown>).tvTitle ??
            item.title ??
            "",
        ).trim();
        if (q) {
          invoke<{ list?: MediaItem[] | null }>("search_items", { query: q })
            .then((r) => {
              const list = Array.isArray(r?.list) ? r.list : [];
              const hit =
                list.find((x) => {
                  const xt = String((x as Record<string, unknown>).type ?? "");
                  return xt === "TV" || xt === "TvSeries" || xt.includes("电视剧");
                }) ?? list[0];
              setDetailItem(hit ?? item);
            })
            .catch(() => setDetailItem(item))
            .finally(() => {
              setDetailFrom(viewRef.current === "lib" ? "lib" : "home");
              setView("detail");
            });
          return;
        }
      }
      setDetailItem(item);
      setDetailFrom(viewRef.current === "lib" ? "lib" : "home");
      setView("detail");
    },
    [guest, onRequireGuestLogin],
  );

  const openDiscoverDetail = useCallback((it: TmdbDiscoverItem, mediaType: "tv" | "movie") => {
    setDetailItem({
      guid: `discover-${it.tmdbId}`,
      title: it.title,
      overview: it.overview,
      release_date: it.date || (it.year ? `${it.year}-01-01` : ""),
      tmdb_id: it.tmdbId,
      type: mediaType === "movie" ? "Movie" : "TV",
    });
    setDetailFrom("discover");
    setView("detail");
  }, []);

  const openTmdbRecommendation = useCallback(
    (tmdbId: number, title: string, year: string, mediaType: "tv" | "movie") => {
      setDetailItem({
        guid: `discover-${tmdbId}`,
        title,
        release_date: year ? `${year}-01-01` : "",
        tmdb_id: tmdbId,
        type: mediaType === "movie" ? "Movie" : "TV",
      });
      setDetailFrom("discover");
      setView("detail");
    },
    [],
  );

  const openDiscoverBgm = useCallback((it: BgmCalendarItem) => {
    setDetailItem({
      guid: `discover-bgm-${it.id}`,
      title: it.name_cn || it.name,
      release_date: it.air_date,
      poster: bgmImg(it.cover),
      bgm_id: it.id,
      type: "TV",
    });
    setDetailFrom("discover");
    setView("detail");
  }, []);

  const openDiscoverLib = useCallback((item: MediaItem) => {
    setDetailItem(item);
    setDetailFrom("discover");
    setView("detail");
  }, []);

  const openFav = useCallback(() => {
    setLibFolder(null);
    setActiveLib({ guid: "_fav", title: "收藏", category: "" });
    setPage("home");
    setView("lib");
  }, []);

  const openCat = useCallback((cat: { key: string; types: string[] }) => {
    setLibFolder(null);
    setActiveLib({ guid: `_cat:${cat.types.join(",")}`, title: cat.key, category: "" });
    setPage("home");
    setView("lib");
  }, []);

  const openLib = useCallback((l: Lib) => {
    setLibFolder(null);
    setActiveLib(l);
    setView("lib");
  }, []);

  const openLibFolder = useCallback((lib: Lib, folder: MediaItem) => {
    setLibFolder(folder);
    setActiveLib(lib);
    setPage("home");
    setView("lib");
  }, []);

  const openHistory = useCallback(() => {
    setView("history");
  }, []);

  const openHistoryItem = useCallback((item: MediaItem) => {
    setDetailItem(item);
    setDetailFrom("history");
    setView("detail");
  }, []);

  const openSearchItem = useCallback(
    (item: MediaItem) => {
      const ownSrc = item.guid?.startsWith("fncloud:") || item.guid?.startsWith("fnemby:");
      if (guest && !ownSrc) {
        onRequireGuestLogin();
        return;
      }
      setDetailItem(item);
      const curView = viewRef.current;
      if (curView === "lib") setDetailFrom("lib");
      else if (curView === "history") setDetailFrom("history");
      else if (curView === "discover") setDetailFrom("discover");
      else if (curView !== "detail") setDetailFrom("home");
      setView("detail");
    },
    [guest, onRequireGuestLogin],
  );

  const openPerson = useCallback(
    (t: PersonTarget) => {
      if (viewRef.current === "detail" && detailItem) {
        personOriginRef.current = {
          item: detailItem,
          from: detailFrom === "person" ? (personOriginRef.current?.from ?? "home") : detailFrom,
        };
      }
      setPersonTarget(t);
      setView("person");
    },
    [detailItem, detailFrom],
  );

  const closePerson = useCallback(() => {
    const origin = personOriginRef.current;
    if (origin?.item) {
      setDetailItem(origin.item);
      setDetailFrom(origin.from);
      setView("detail");
      return;
    }
    setView(detailItem ? "detail" : page);
  }, [detailItem, page]);

  const openPersonWork = useCallback(
    (w: PersonWork) => {
      const libGuid = String(w.libraryGuid || w.libraryItem?.guid || "").trim();
      if (libGuid) {
        const ownSrc = libGuid.startsWith("fncloud:") || libGuid.startsWith("fnemby:");
        if (guest && !ownSrc) {
          onRequireGuestLogin();
          return;
        }
        const baseItem: MediaItem = w.libraryItem
          ? {
              ...w.libraryItem,
              guid: libGuid,
              title: w.libraryItem.title || w.title,
              tmdb_id: w.libraryItem.tmdb_id ?? w.tmdbId,
              bgm_id: w.libraryItem.bgm_id ?? w.bgmId,
            }
          : {
              guid: libGuid,
              title: w.title,
              release_date: w.year ? `${String(w.year).slice(0, 4)}-01-01` : "",
              tmdb_id: w.tmdbId,
              bgm_id: w.bgmId,
              type: w.mediaType === "movie" ? "Movie" : "TV",
            };
        setDetailItem(baseItem);
        setDetailFrom("person");
        setView("detail");
        return;
      }
      if (w.tmdbId) {
        setDetailItem({
          guid: `discover-${w.tmdbId}`,
          title: w.title,
          release_date: w.year ? `${String(w.year).slice(0, 4)}-01-01` : "",
          tmdb_id: w.tmdbId,
          type: w.mediaType === "movie" ? "Movie" : "TV",
        });
        setDetailFrom("person");
        setView("detail");
        return;
      }
      if (w.bgmId) {
        setDetailItem({
          guid: `discover-bgm-${w.bgmId}`,
          title: w.title,
          release_date: w.year ? String(w.year) : "",
          poster: w.poster ? bgmImg(w.poster) : undefined,
          bgm_id: w.bgmId,
          type: "TV",
        });
        setDetailFrom("person");
        setView("detail");
      }
    },
    [guest, onRequireGuestLogin],
  );

  const backFromDetail = useCallback(() => {
    if (detailFrom === "lib") setLibEnterAnim(true);
    setView(
      detailFrom === "discover"
        ? "discover"
        : detailFrom === "lib"
          ? "lib"
          : detailFrom === "history"
            ? "history"
            : detailFrom === "person"
              ? "person"
              : "home",
    );
  }, [detailFrom]);

  const startPaneTransition = useCallback(
    (target: "home" | "discover") => {
      // 以当前真实激活视图为准判定退场侧（仅在 home ↔ discover 互切时播放双页转场）
      const from =
        viewRef.current === "discover"
          ? "discover"
          : viewRef.current === "home"
            ? "home"
            : null;
      if (!from || from === target) return;
      if (prefersReducedMotion()) {
        clearPaneAnim();
      } else {
        setPaneAnim({ dir: target === "discover" ? "to-discover" : "to-home", leaving: from });
        if (animTimer.current) window.clearTimeout(animTimer.current);
        // 转场总时长 = 45ms 错峰延迟 + 260ms 空间落位 = 305ms；兜底定时器留足余量防提前截断
        animTimer.current = window.setTimeout(() => {
          animTimer.current = null;
          setPaneAnim(null);
        }, DUR.page + 180);
      }
    },
    [clearPaneAnim],
  );

  const paneCls = (which: "home" | "discover") => {
    const active = view === which;
    const entering = paneAnim && active && paneAnim.leaving !== which;
    const leaving = paneAnim && !active && paneAnim.leaving === which;
    return (
      `view-pane${active ? " active" : ""}` +
      (paneAnim && (entering || leaving) ? ` anim-${paneAnim.dir}` : "") +
      (leaving ? " leaving" : "")
    );
  };

  return {
    view,
    setView,
    page,
    setPage,
    viewRef,
    navSeqRef,
    activeLib,
    libFolder,
    detailItem,
    personTarget,
    libEnterAnim,
    setLibEnterAnim,
    detailMounted,
    detailClosing,
    personMounted,
    personClosing,
    libMounted,
    libClosing,
    historyMounted,
    historyClosing,
    smartSkipMounted,
    smartSkipClosing,
    clearPaneAnim,
    startPaneTransition,
    paneCls,
    applyLaunchPage,
    goDiscover,
    openItem,
    openDiscoverDetail,
    openTmdbRecommendation,
    openDiscoverBgm,
    openDiscoverLib,
    openFav,
    openCat,
    openLib,
    openLibFolder,
    openHistory,
    openHistoryItem,
    openSearchItem,
    openPerson,
    closePerson,
    openPersonWork,
    backFromDetail,
  };
}
