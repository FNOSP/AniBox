// hooks/useAppNavigation.ts —— Web 端视图路由状态机、详情/演员/播放器跳转、事件总线接管与 Escape 返回。

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { listen } from "../platform/events";
import { bgmImg } from "../lib/images";
import type { WebDirectPlaySession } from "../components/discover/hongguo/types";
import type { BgmCalendarItem, Lib, MediaItem, PersonTarget, PlayTarget, TmdbDiscoverItem } from "../types";
import type { DetailFrom, WebView } from "../App";

export function useAppNavigation({
  libs,
  settingsOpen,
  closeSettings,
}: {
  libs: Lib[];
  settingsOpen: boolean;
  closeSettings: () => void;
}) {
  const [view, setView] = useState<WebView>("home");
  const [page, setPage] = useState<"home" | "discover">("home");
  const [selectedLib, setSelectedLib] = useState<Lib | null>(null);
  const [libFolder, setLibFolder] = useState<MediaItem | null>(null);
  const [detailItem, setDetailItem] = useState<MediaItem | null>(null);
  const [detailFrom, setDetailFrom] = useState<DetailFrom>("home");
  const [personTarget, setPersonTarget] = useState<PersonTarget | null>(null);
  const [playTarget, setPlayTarget] = useState<PlayTarget | null>(null);
  const [livePlay, setLivePlay] = useState<{ title: string; url: string } | null>(null);
  const [duanjuPlay, setDuanjuPlay] = useState<WebDirectPlaySession | null>(null);
  const [catTarget, setCatTarget] = useState<{ key: string; types: string[] } | null>(null);
  const [playerExiting, setPlayerExiting] = useState(false);

  const playerExitTimerRef = useRef<number | null>(null);
  const personOriginRef = useRef<{ item: MediaItem | null; from: DetailFrom } | null>(null);
  const detailItemRef = useRef<MediaItem | null>(null);
  detailItemRef.current = detailItem;

  useEffect(
    () => () => {
      if (playerExitTimerRef.current !== null) window.clearTimeout(playerExitTimerRef.current);
    },
    [],
  );

  const navTo = useCallback((v: "home" | "discover") => {
    setPage(v);
    setView(v);
    if (v === "discover") location.hash = "#discover";
  }, []);

  const openLib = useCallback((lib: Lib) => {
    setSelectedLib(lib);
    setLibFolder(null);
    setPage("home");
    setView("lib");
    location.hash = `#lib/${lib.guid}`;
  }, []);

  const openLibFolder = useCallback((lib: Lib, folder: MediaItem) => {
    setSelectedLib(lib);
    setLibFolder(folder);
    setPage("home");
    setView("lib");
    location.hash = `#lib/${lib.guid}`;
  }, []);

  const openItem = useCallback(
    (item: MediaItem | any, from?: DetailFrom) => {
      const t = String(item?.type ?? "").trim().toLowerCase();
      if (t === "directory" || t === "folder") {
        const parentGuid = String(item?.parent_guid ?? item?.parentGuid ?? "").trim();
        const matchedLib =
          libs.find((l) => l.guid === parentGuid) ??
          selectedLib ??
          ({
            guid: parentGuid || String(item?.guid ?? ""),
            title: String(item?.title ?? "个人视频"),
            category: "Others",
          } as Lib);
        openLibFolder(matchedLib, item as MediaItem);
        return;
      }
      setDetailItem(item);
      setDetailFrom(from ?? (page === "discover" ? "discover" : "home"));
      setView("detail");
    },
    [page, libs, selectedLib, openLibFolder],
  );

  const openDiscoverDetail = useCallback(
    (it: TmdbDiscoverItem, mediaType: "tv" | "movie") => {
      openItem(
        {
          guid: `discover-${it.tmdbId}`,
          title: it.title,
          overview: it.overview,
          release_date: it.date || (it.year ? `${it.year}-01-01` : ""),
          tmdb_id: it.tmdbId,
          type: mediaType === "movie" ? "Movie" : "TV",
        } as MediaItem,
        "discover",
      );
    },
    [openItem],
  );

  const openDiscoverBgm = useCallback(
    (it: BgmCalendarItem) => {
      openItem(
        {
          guid: `discover-bgm-${it.id}`,
          title: it.name_cn || it.name,
          release_date: it.air_date,
          poster: bgmImg(it.cover),
          bgm_id: it.id,
          type: "TV",
        } as MediaItem,
        "discover",
      );
    },
    [openItem],
  );

  const openDiscoverLib = useCallback((item: MediaItem) => openItem(item, "discover"), [openItem]);

  const openTmdbRecommendation = useCallback(
    (tmdbId: number, title: string, year: string, mediaType: "tv" | "movie") => {
      openItem(
        {
          guid: `discover-${tmdbId}`,
          title,
          release_date: year ? `${year}-01-01` : "",
          tmdb_id: tmdbId,
          type: mediaType === "movie" ? "Movie" : "TV",
        } as MediaItem,
        detailFrom,
      );
    },
    [openItem, detailFrom],
  );

  const openCat = useCallback((cat: { key: string; types: string[] }) => {
    setCatTarget(cat);
    setView("cat");
  }, []);

  const openFav = useCallback(() => setView("fav"), []);

  const openPerson = useCallback(
    (t: PersonTarget) => {
      if (view === "detail" && detailItem) {
        personOriginRef.current = {
          item: detailItem,
          from: detailFrom === "person" ? (personOriginRef.current?.from ?? "home") : detailFrom,
        };
      }
      setPersonTarget(t);
      setView("person");
    },
    [view, detailItem, detailFrom],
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
    (w: any) => {
      const libGuid = String(w?.libraryGuid || w?.libraryItem?.guid || "").trim();
      if (libGuid) {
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
        openItem(baseItem, "person");
        return;
      }
      if (w?.tmdbId) {
        openItem(
          {
            guid: `discover-${w.tmdbId}`,
            title: w.title,
            release_date: w.year ? `${String(w.year).slice(0, 4)}-01-01` : "",
            tmdb_id: w.tmdbId,
            type: w.mediaType === "movie" ? "Movie" : "TV",
          },
          "person",
        );
        return;
      }
      if (w?.bgmId) {
        openItem(
          {
            guid: `discover-bgm-${w.bgmId}`,
            title: w.title,
            release_date: w.year ? String(w.year) : "",
            bgm_id: w.bgmId,
            type: "TV",
          },
          "person",
        );
      }
    },
    [openItem],
  );

  const openPlayer = useCallback((t: PlayTarget) => {
    if (playerExitTimerRef.current !== null) {
      window.clearTimeout(playerExitTimerRef.current);
      playerExitTimerRef.current = null;
    }
    setPlayerExiting(false);
    setPlayTarget(t);
    setView("player");
  }, []);

  const openDuanjuPlayer = useCallback((sess: WebDirectPlaySession) => {
    if (playerExitTimerRef.current !== null) {
      window.clearTimeout(playerExitTimerRef.current);
      playerExitTimerRef.current = null;
    }
    setPlayerExiting(false);
    setPlayTarget(null);
    setLivePlay(null);
    setDuanjuPlay(sess);
    setView("player");
  }, []);

  const closePlayer = useCallback(() => {
    const returnToDetail = duanjuPlay?.returnView === "detail";
    const wasDiscoverPlay = Boolean(livePlay || (duanjuPlay && !returnToDetail));
    if (playerExitTimerRef.current !== null) {
      window.clearTimeout(playerExitTimerRef.current);
    }
    setPlayerExiting(true);
    playerExitTimerRef.current = window.setTimeout(() => {
      playerExitTimerRef.current = null;
      setPlayerExiting(false);
      setPlayTarget(null);
      setLivePlay(null);
      setDuanjuPlay(null);
      setView(wasDiscoverPlay ? "discover" : detailItem ? "detail" : "home");
    }, 185);
  }, [detailItem, livePlay, duanjuPlay]);

  const closeDetail = useCallback(() => {
    setView(
      detailFrom === "discover"
        ? "discover"
        : detailFrom === "lib"
          ? "lib"
          : detailFrom === "history"
            ? "history"
            : detailFrom === "fav"
              ? "fav"
              : detailFrom === "cat"
                ? "cat"
                : detailFrom === "person"
                  ? "person"
                  : "home",
    );
  }, [detailFrom]);

  // 播放器本地事件接管
  useEffect(() => {
    let disposed = false;
    const unsubs: Array<() => void> = [];
    const bind = (p: Promise<() => void>) => {
      void p.then((f) => {
        if (disposed) f();
        else unsubs.push(f);
      });
    };
    bind(
      listen<{ guid: string; mediaGuid?: string }>("webapp-play", (e) => {
        const it = detailItemRef.current;
        const title = String(it?.title ?? "").trim();
        const tvTitle = String(it?.tv_title ?? "").trim();
        setPlayTarget({
          guid: e.payload?.guid ?? "",
          title: tvTitle || title || "播放",
          tvTitle: tvTitle || undefined,
          mediaGuid: e.payload?.mediaGuid || undefined,
        } as PlayTarget);
        setView("player");
      }),
    );
    bind(
      listen<{ title: string; url: string }>("webapp-play-live", (e) => {
        setPlayTarget(null);
        setDuanjuPlay(null);
        setLivePlay({ title: String(e.payload?.title ?? "直播"), url: String(e.payload?.url ?? "") });
        setView("player");
      }),
    );
    bind(
      listen<WebDirectPlaySession>("webapp-play-webrs", (e) => {
        const sess = e.payload;
        if (!sess || !Array.isArray(sess.episodes) || sess.episodes.length === 0) return;
        if (playerExitTimerRef.current !== null) {
          window.clearTimeout(playerExitTimerRef.current);
          playerExitTimerRef.current = null;
        }
        setPlayerExiting(false);
        setPlayTarget(null);
        setLivePlay(null);
        setDuanjuPlay(sess);
        setView("player");
      }),
    );
    return () => {
      disposed = true;
      unsubs.forEach((f) => f());
    };
  }, []);

  // Escape 全局返回（补全 navTo / page / closeDetail 依赖，修复闭包陈旧值）
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== "Escape" || view === "player") return;
      if (settingsOpen) {
        if (document.querySelector(".ddet-mask, .dhub-modal-mask")) return;
        closeSettings();
        return;
      }
      if (view === "smart-skip") {
        navTo(page);
        return;
      }
      if (view === "person") closePerson();
      else if (view === "detail") closeDetail();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [view, page, settingsOpen, closeSettings, closePerson, closeDetail, navTo]);

  const activeLib = useMemo(
    () => selectedLib ?? libs.find((l) => location.hash.startsWith(`#lib/${l.guid}`)) ?? null,
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [selectedLib, libs, location.hash],
  );

  const sidebarActive = useMemo(() => {
    if (view === "home") return null;
    if (view === "history") return "_history";
    if (view === "fav") return "_fav";
    if (view === "cat") return "_cat";
    if (view === "smart-skip") return "_smart_skip";
    if (view === "lib") return activeLib?.guid ?? null;
    return null;
  }, [view, activeLib]);

  const catVirtualLib = useMemo<Lib | null>(
    () =>
      catTarget
        ? {
            guid: `_cat:${catTarget.types.join(",")}`,
            title: catTarget.key,
            category: "Others",
          }
        : null,
    [catTarget],
  );

  return {
    view,
    setView,
    page,
    selectedLib,
    libFolder,
    setLibFolder,
    detailItem,
    detailFrom,
    personTarget,
    playTarget,
    livePlay,
    duanjuPlay,
    catTarget,
    catVirtualLib,
    playerExiting,
    activeLib,
    sidebarActive,
    navTo,
    openLib,
    openLibFolder,
    openItem,
    openDiscoverDetail,
    openDiscoverBgm,
    openDiscoverLib,
    openTmdbRecommendation,
    openCat,
    openFav,
    openPerson,
    closePerson,
    openPersonWork,
    openPlayer,
    openDuanjuPlayer,
    closePlayer,
    closeDetail,
  };
}
