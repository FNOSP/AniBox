import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { setFavoriteCached, subscribeFavoriteChange } from "../../lib/favorites";
import { loadWatchedOverrides, setWatchedOverride } from "../../lib/watched";
import { pick } from "../../lib/format";
import { showAppToast } from "../../lib/metaApply";
import { useRefresh } from "../../hooks/useRefresh";
import {
  chooseMediaVersion,
  findEpisodeElement,
  resolveEpisodeLocateTarget,
  saveMediaVersion,
  versionLabels,
} from "./episodeUtils";
import type { VersionPickerState } from "./DetailModalsHost";
import type { Episode, MediaItem, MediaSpecs, MediaVersion, PlayItem, Season } from "../../types";

export interface TmdbAnchor {
  trimId: string;
  tmdbId: string;
  imdbId: string;
}

/**
 * 详情页飞牛媒体域 Hook：
 * 管理条目详情、季/集加载、多版本解析与缓存、单集已看/收藏、播放启动、选集自动定位与顶栏/播放结束刷新。
 */
export function useDetailMedia({
  base,
  continueList,
  onExternalRefresh,
}: {
  base: MediaItem;
  continueList: PlayItem[];
  onExternalRefresh: () => void;
}) {
  const isSeries = base.type === "TvSeries" || base.type === "TV";
  const noFnOS = /^discover-/.test(base.guid);
  const isMovie = !isSeries && !noFnOS;

  const [data, setData] = useState<Record<string, unknown> | null>(null);
  const [seasons, setSeasons] = useState<Season[]>([]);
  const [seasonIdx, setSeasonIdx] = useState(0);
  const [episodes, setEpisodes] = useState<Episode[]>([]);
  const [epsLoading, setEpsLoading] = useState(false);
  const [err, setErr] = useState("");

  /* 单集手动已看 + 本地 watched.json 降级集合 + 单集收藏覆盖 */
  const [epWatchedManual, setEpWatchedManual] = useState<Record<string, boolean>>({});
  const [localWatched, setLocalWatched] = useState<Set<string>>(() => new Set());
  const [epFavManual, setEpFavManual] = useState<Record<string, boolean>>({});

  useEffect(() => {
    let alive = true;
    void loadWatchedOverrides().then((s) => {
      if (alive) setLocalWatched(new Set(s));
    });
    return () => {
      alive = false;
    };
  }, []);

  useEffect(() => {
    return subscribeFavoriteChange((guid, favorited) => {
      setEpFavManual((prev) => ({ ...prev, [guid]: favorited }));
    });
  }, []);

  /* 多版本与技术规格 */
  const [mediaVersions, setMediaVersions] = useState<MediaVersion[]>([]);
  const [versionGuid, setVersionGuid] = useState("");
  const [selectedMediaGuid, setSelectedMediaGuid] = useState("");
  const [mediaSpecs, setMediaSpecs] = useState<MediaSpecs | null>(null);
  const [versionPicker, setVersionPicker] = useState<VersionPickerState | null>(null);
  const versionCacheRef = useRef<Map<string, { versions: MediaVersion[]; selected: string }>>(new Map());
  const versionReqRef = useRef(0);

  /* 播放状态 */
  const [playNote, setPlayNote] = useState("");
  const [playing, setPlaying] = useState(false);
  const [playingGuid, setPlayingGuid] = useState<string | null>(null);

  /* 刷新与切季/自动定位引用 */
  const [progTick, setProgTick] = useState(0);
  const forceSeasonRef = useRef(false);
  const forceEpsRef = useRef(false);
  const lastEpGuidRef = useRef("");
  const lastBaseGuidRef = useRef("");
  const seasonInitRef = useRef("");
  const epReqRef = useRef(0);
  const epListRef = useRef<HTMLDivElement | null>(null);
  const loadedSeasonGuidRef = useRef("");
  const autoLocateRef = useRef<{ guid: string; done: boolean; userTouched: boolean }>({
    guid: "",
    done: true,
    userTouched: false,
  });
  const autoLocateSkipRef = useRef(false);

  const onExternalRefreshRef = useRef(onExternalRefresh);
  onExternalRefreshRef.current = onExternalRefresh;

  const dataReady = !!data || noFnOS;

  const multiSeason = isSeries && seasons.length > 1;
  const seasonGuid = isSeries ? String(seasons[seasonIdx]?.guid ?? "") : "";
  const seasonNo = useMemo(() => {
    if (!isSeries) return 0;
    const raw = Number(seasons[seasonIdx]?.season_number);
    return Number.isFinite(raw) ? raw : seasonIdx + 1;
  }, [isSeries, seasons, seasonIdx]);
  const bgmSeasonKey = multiSeason ? seasonGuid || `idx${seasonIdx}` : "";

  const tmdbAnchor: TmdbAnchor = useMemo(() => {
    const d = data ?? {};
    const str = (v: unknown): string => (v == null ? "" : String(v).trim());
    const directTmdb = str(pick(d, ["tmdbId", "tmdb_id"]));
    const imdb = str(pick(d, ["imdb_id", "imdbId"]));
    const trim = str(pick(d, ["trim_id", "trimId"]));
    let tmdbId = /^\d+$/.test(directTmdb) ? directTmdb : "";
    if (!tmdbId) {
      const m = /^(?:tm)(\d+)$/i.exec(trim);
      if (m) tmdbId = m[1];
      else if (/^\d+$/.test(trim)) tmdbId = trim;
    }
    const imdbId = imdb || (/^tt\d+$/i.test(trim) ? trim.toLowerCase() : "");
    return { trimId: trim, tmdbId, imdbId };
  }, [data]);

  const refreshAll = useCallback(() => {
    forceSeasonRef.current = true;
    forceEpsRef.current = true;
    // 清空多版本内存缓存，避免删除/管理版本后旧版本列表卡死在页面上
    versionCacheRef.current.clear();
    setProgTick((n) => n + 1);
    onExternalRefreshRef.current();
  }, []);

  /* 顶栏 ⟳ 刷新联动 */
  const { tick: refreshTick, reportBusy } = useRefresh();
  const lastRefreshTick = useRef(refreshTick);
  const [extRefreshing, setExtRefreshing] = useState(false);
  const extSawPendingRef = useRef(false);
  useEffect(() => {
    if (refreshTick === lastRefreshTick.current) return;
    lastRefreshTick.current = refreshTick;
    extSawPendingRef.current = false;
    setExtRefreshing(true);
    refreshAll();
  }, [refreshTick, refreshAll]);
  useEffect(() => {
    if (!extRefreshing) return;
    reportBusy("detail", true);
    const t = window.setTimeout(() => setExtRefreshing(false), 1500);
    return () => {
      window.clearTimeout(t);
      reportBusy("detail", false);
    };
  }, [extRefreshing, reportBusy]);
  useEffect(() => {
    if (!extRefreshing) return;
    if (!dataReady) {
      extSawPendingRef.current = true;
      return;
    }
    if (extSawPendingRef.current) {
      extSawPendingRef.current = false;
      setExtRefreshing(false);
    }
  }, [extRefreshing, dataReady]);

  /* 监听播放结束事件 → 带 force 刷新观看进度与单集列表 */
  useEffect(() => {
    let alive = true;
    let un1: (() => void) | undefined;
    let un2: (() => void) | undefined;
    const bump = () => {
      if (alive) refreshAll();
    };
    listen<{ phase?: string }>("mpv-load", (e) => {
      if (e.payload?.phase === "ended") bump();
    })
      .then((f) => {
        if (alive) un1 = f;
        else f();
      })
      .catch(() => {});
    listen("mpv-end", bump)
      .then((f) => {
        if (alive) un2 = f;
        else f();
      })
      .catch(() => {});
    return () => {
      alive = false;
      un1?.();
      un2?.();
    };
  }, [refreshAll]);

  /* 条目详情 + 季列表 */
  useEffect(() => {
    const baseChanged = lastBaseGuidRef.current !== base.guid;
    if (baseChanged) {
      lastBaseGuidRef.current = base.guid;
      setData(null);
      setSeasons([]);
      setSeasonIdx(0);
      setEpisodes([]);
      setEpsLoading(false);
      setErr("");
      setPlayNote("");
      setPlayingGuid(null);
      setMediaSpecs(null);
      setVersionPicker(null);
      setEpWatchedManual({});
      setEpFavManual({});
      versionCacheRef.current.clear();
      lastEpGuidRef.current = "";
      epReqRef.current++;
    }
    if (noFnOS) {
      setErr("");
      return;
    }
    let alive = true;
    const forceItem = forceSeasonRef.current;
    forceSeasonRef.current = false;
    invoke<Record<string, unknown>>("get_item_detail", { guid: base.guid, force: forceItem })
      .then((d) => {
        if (alive) setData(d);
      })
      .catch((e) => {
        if (alive) setErr(String(e));
      });
    if (isSeries) {
      invoke<Season[]>("get_seasons", { guid: base.guid, force: forceItem })
        .then((ss) => {
          if (!alive) return;
          const list = (Array.isArray(ss) ? ss : []).slice();
          list.sort((a, b) => {
            const an = Number(a.season_number);
            const bn = Number(b.season_number);
            if (Number.isFinite(an) && Number.isFinite(bn)) return an - bn;
            return 0;
          });
          setSeasons(list);
        })
        .catch(() => {});
    }
    return () => {
      alive = false;
    };
  }, [base.guid, isSeries, noFnOS, progTick]);

  useEffect(() => {
    if (seasonIdx > 0 && seasonIdx >= seasons.length) setSeasonIdx(0);
  }, [seasons, seasonIdx]);

  useEffect(() => {
    if (!isSeries || seasons.length === 0) return;
    if (seasonInitRef.current === base.guid) return;
    seasonInitRef.current = base.guid;
    let idx = seasons.findIndex((s) => Number(s.season_number) === 1);
    if (idx < 0) idx = seasons.findIndex((s) => Number(s.season_number) > 0);
    if (idx < 0) idx = 0;
    setSeasonIdx(idx);
  }, [isSeries, seasons, base.guid]);

  /* 集列表（补齐 base.guid 依赖） */
  useEffect(() => {
    const s = seasons[seasonIdx];
    if (!s) return;
    const force = forceEpsRef.current;
    forceEpsRef.current = false;
    const seasonChanged = s.guid !== lastEpGuidRef.current;
    if (seasonChanged) {
      lastEpGuidRef.current = s.guid;
      setEpisodes([]);
      setEpsLoading(true);
    }
    const req = ++epReqRef.current;
    invoke<Episode[]>("get_episodes", { guid: s.guid, force, seriesGuid: base.guid })
      .then((eps) => {
        if (req !== epReqRef.current) return;
        loadedSeasonGuidRef.current = s.guid;
        setEpisodes(
          (Array.isArray(eps) ? eps : []).map((e) => ({
            ...e,
            quality:
              Array.isArray(e?.media_stream?.resolutions) && e.media_stream.resolutions[0]
                ? String(e.media_stream.resolutions[0]).replace(/p$/i, "")
                : undefined,
          })),
        );
        setEpsLoading(false);
      })
      .catch(() => {
        if (req === epReqRef.current) setEpsLoading(false);
      });
  }, [base.guid, seasons, seasonIdx, progTick]);

  /* 选集自动定位 */
  useEffect(() => {
    autoLocateRef.current = { guid: base.guid, done: false, userTouched: false };
    autoLocateSkipRef.current = true;
    loadedSeasonGuidRef.current = "";
  }, [base.guid]);

  useEffect(() => {
    if (!isSeries || noFnOS) return;
    if (autoLocateSkipRef.current) {
      autoLocateSkipRef.current = false;
      return;
    }
    const st = autoLocateRef.current;
    if (st.guid !== base.guid || st.done || st.userTouched) return;
    if (!seasons.length || !episodes.length) return;
    const curSeasonGuid = seasons[seasonIdx]?.guid ?? "";
    if (curSeasonGuid && loadedSeasonGuidRef.current !== curSeasonGuid) return;
    const list = epListRef.current;
    if (!list) return;

    const target = resolveEpisodeLocateTarget({ base, seasons, episodes, seasonIdx, continueList });
    if (!target) return;
    if (target.seasonIdx >= 0 && target.seasonIdx !== seasonIdx) {
      setSeasonIdx(target.seasonIdx);
      return;
    }
    const el = findEpisodeElement(list, target);
    if (!el) return;
    st.done = true;
    requestAnimationFrame(() => {
      if (autoLocateRef.current.userTouched) return;
      if (!el.isConnected || !list.isConnected) return;
      const lr = list.getBoundingClientRect();
      const rr = el.getBoundingClientRect();
      const top = list.scrollTop + (rr.top - lr.top) - (list.clientHeight - rr.height) / 2;
      list.scrollTo({ top: Math.max(0, top), behavior: "auto" });
    });
  }, [isSeries, noFnOS, base, seasons, seasonIdx, episodes, continueList]);

  /* 续播目标与百分比 */
  const resumeTarget = useMemo(() => {
    const candidates = episodes
      .map((e, i) => ({ e, num: e.episode_number ?? i + 1 }))
      .filter(({ e }) => (e.ts ?? 0) > 0 && !(e.duration && e.ts! >= e.duration));
    if (!candidates.length) return episodes[0] ?? null;
    return candidates.reduce((best, cur) => (cur.num > best.num ? cur : best)).e;
  }, [episodes]);

  const resumePct = useMemo(
    () =>
      resumeTarget && resumeTarget.ts && resumeTarget.duration && resumeTarget.duration > 0
        ? Math.min(100, Math.round((resumeTarget.ts / resumeTarget.duration) * 100))
        : 0,
    [resumeTarget],
  );

  /* 多版本拉取、选择与播放 */
  const fetchMediaVersions = useCallback(async (guid: string) => {
    const cached = versionCacheRef.current.get(guid);
    if (cached) return cached;
    const r = await invoke<{ versions?: MediaVersion[]; selected_media_guid?: string; specs?: MediaSpecs }>(
      "get_media_versions",
      { guid },
    );
    const versions = (r?.versions ?? []).filter((v) => v && v.media_guid);
    const selected = chooseMediaVersion(guid, versions, r?.selected_media_guid);
    if (r?.specs) setMediaSpecs(r.specs);
    const out = { versions, selected };
    versionCacheRef.current.set(guid, out);
    return out;
  }, []);

  const versionTargetGuid = isMovie
    ? noFnOS
      ? ""
      : base.guid
    : resumeTarget?.guid ?? episodes[0]?.guid ?? "";

  useEffect(() => {
    if (!dataReady || noFnOS || !versionTargetGuid) {
      setMediaVersions([]);
      setVersionGuid("");
      setSelectedMediaGuid("");
      return;
    }
    let alive = true;
    const req = ++versionReqRef.current;
    fetchMediaVersions(versionTargetGuid)
      .then(({ versions, selected }) => {
        if (!alive || req !== versionReqRef.current) return;
        setMediaVersions(versions);
        setVersionGuid(versionTargetGuid);
        setSelectedMediaGuid(selected);
      })
      .catch(() => {
        if (!alive || req !== versionReqRef.current) return;
        setMediaVersions([]);
        setVersionGuid(versionTargetGuid);
        setSelectedMediaGuid("");
      });
  }, [dataReady, noFnOS, versionTargetGuid, fetchMediaVersions, progTick]);

  const mediaVersionLabels = useMemo(
    () => (mediaVersions.length > 0 ? versionLabels(mediaVersions) : []),
    [mediaVersions],
  );

  const selectVersion = useCallback(
    (guid: string, mediaGuid: string) => {
      if (!guid || !mediaGuid) return;
      saveMediaVersion(guid, mediaGuid);
      const cached = versionCacheRef.current.get(guid);
      versionCacheRef.current.set(guid, {
        versions: cached?.versions ?? (versionGuid === guid ? mediaVersions : []),
        selected: mediaGuid,
      });
      if (versionGuid === guid) setSelectedMediaGuid(mediaGuid);
    },
    [versionGuid, mediaVersions],
  );

  const playWithVersion = useCallback((guid: string, mediaGuid?: string) => {
    setPlayingGuid(guid);
    invoke("play_item", { guid, mediaGuid: mediaGuid || undefined }).catch((e) => setErr(String(e)));
  }, []);

  const toggleEpWatched = useCallback(async (ep: Episode, current: boolean) => {
    const next = !current;
    setEpWatchedManual((m) => ({ ...m, [ep.guid]: next }));
    try {
      const r = await invoke<{ watched: boolean; local: boolean }>("set_item_watched", {
        guid: ep.guid,
        watched: next,
      });
      setEpWatchedManual((m) => ({ ...m, [ep.guid]: !!r.watched }));
      setWatchedOverride(ep.guid, !!r.local && !!r.watched);
      setLocalWatched((prev) => {
        const s = new Set(prev);
        if (r.local && r.watched) s.add(ep.guid);
        else s.delete(ep.guid);
        return s;
      });
    } catch {
      setEpWatchedManual((m) => {
        const c = { ...m };
        delete c[ep.guid];
        return c;
      });
    }
  }, []);

  const toggleEpFav = useCallback(
    (ep: Episode, num: number, showTitle: string, fallbackPoster: string) => {
      const prev = epFavManual[ep.guid] ?? Number(ep.is_favorite) === 1;
      const sNo =
        Number(ep.season_number ?? seasons[seasonIdx]?.season_number ?? seasonIdx + 1) || 1;
      setEpFavManual((m) => ({ ...m, [ep.guid]: !prev }));
      void invoke<{ favorited: boolean }>("favorite_toggle", {
        guid: ep.guid,
        was_favorited: prev,
        item: {
          guid: ep.guid,
          title: ep.title || `第 ${num} 集`,
          tvTitle: showTitle,
          poster: ep.poster || fallbackPoster || "",
          type: "Episode",
          seasonNumber: sNo,
          episodeNumber: ep.episode_number ?? num,
          is_favorite: prev ? 1 : 0,
        },
      })
        .then((res) => {
          const next = Boolean(res?.favorited);
          setEpFavManual((m) => ({ ...m, [ep.guid]: next }));
          setFavoriteCached(ep.guid, next);
          showAppToast(next ? "已添加到收藏" : "已取消收藏");
        })
        .catch((e) => {
          setEpFavManual((m) => ({ ...m, [ep.guid]: prev }));
          showAppToast(`收藏操作失败：${String(e)}`);
        });
    },
    [epFavManual, seasons, seasonIdx],
  );

  const playEpisode = useCallback(
    async (guid: string) => {
      autoLocateRef.current.userTouched = true;
      try {
        const { versions, selected } = await fetchMediaVersions(guid);
        if (versions.length > 1) {
          const ep = episodes.find((e) => e.guid === guid);
          const num = ep?.episode_number ?? (ep ? episodes.indexOf(ep) + 1 : 0);
          setVersionPicker({
            guid,
            label: ep ? `第 ${num} 集${ep.title ? ` · ${ep.title}` : ""}` : "本集",
            versions,
            selected,
          });
          return;
        }
        playWithVersion(guid, versions.length === 1 ? selected : undefined);
      } catch {
        playWithVersion(guid);
      }
    },
    [episodes, fetchMediaVersions, playWithVersion],
  );

  const playResume = useCallback(
    (target: Episode) => {
      const mg =
        versionGuid === target.guid
          ? selectedMediaGuid
          : versionCacheRef.current.get(target.guid)?.selected;
      playWithVersion(target.guid, mg || undefined);
    },
    [versionGuid, selectedMediaGuid, playWithVersion],
  );

  const startPlay = useCallback(async () => {
    const ep = episodes[0];
    const guid = isSeries && ep ? ep.guid : base.guid;
    setPlaying(true);
    setPlayNote("正在打开独立播放器…");
    try {
      let mediaGuid: string | undefined;
      try {
        const r = await fetchMediaVersions(guid);
        mediaGuid = r.selected || undefined;
      } catch {
        mediaGuid = undefined;
      }
      await invoke("play_item", { guid, mediaGuid });
      setPlayNote("已在独立播放器窗口播放（可回到本页继续浏览）");
    } catch (e) {
      const msg = String(e);
      setPlayNote(msg);
      showAppToast(`播放失败：${msg}`);
    } finally {
      setPlaying(false);
    }
  }, [episodes, isSeries, base.guid, fetchMediaVersions]);

  const markUserTouchedList = useCallback(() => {
    autoLocateRef.current.userTouched = true;
  }, []);

  const handleSeasonChange = useCallback((idx: number) => {
    autoLocateRef.current.userTouched = true;
    setSeasonIdx(idx);
  }, []);

  const specsLoading =
    !noFnOS &&
    ((isSeries && epsLoading && episodes.length === 0) ||
      (!!versionTargetGuid && versionGuid !== versionTargetGuid));

  return {
    isSeries,
    isMovie,
    noFnOS,
    data,
    dataReady,
    seasons,
    seasonIdx,
    setSeasonIdx,
    handleSeasonChange,
    multiSeason,
    seasonGuid,
    seasonNo,
    bgmSeasonKey,
    episodes,
    setEpisodes,
    epsLoading,
    err,
    tmdbAnchor,
    epWatchedManual,
    localWatched,
    epFavManual,
    mediaVersions,
    mediaVersionLabels,
    versionGuid,
    selectedMediaGuid,
    mediaSpecs,
    specsLoading,
    versionPicker,
    setVersionPicker,
    playNote,
    playing,
    playingGuid,
    resumeTarget,
    resumePct,
    epListRef,
    markUserTouchedList,
    selectVersion,
    playWithVersion,
    playEpisode,
    playResume,
    startPlay,
    toggleEpWatched,
    toggleEpFav,
    refreshAll,
  };
}
