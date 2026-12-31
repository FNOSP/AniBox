// player/PlayerPage.tsx —— 1:1 复刻桌面端 mpv (ModernZ skin=clear 透明悬浮) 网页播放器。
//
// 分层解耦架构：
//   · 底层引擎：HlsEngine + PlaybackManager
//   · 分集/多季：usePlayerEpisodes
//   · 字幕全链路：usePlayerSubtitles（外挂 / 本机抽轨 / HLS VTT / JASSUB / 本地 / 在线）
//   · 片头片尾跳过：usePlayerSkip
//   · 媒体键联动：useMediaSession
//   · 交互/手势/全屏：useOsdVisibility / useHoverMenu / usePlayerHotkeys / useMobilePlayerMode / useMobileLandscape / useMobileGestures

import { Suspense, lazy, useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "../platform";
import type { HdrColorMode } from "./engine/MediaEngine";
import { PlaybackManager, type PlaybackSnapshot } from "./PlaybackManager";
import { formatResolutionLabel, type QualityTier } from "./quality";
import { DanmakuLayer, type DanmakuController } from "./danmaku/DanmakuLayer";
import { DanmakuService } from "./danmaku/DanmakuService";
import type { JassubHandle } from "./subtitles/JassubSubtitle";
import { normalizeSubtitleStyle } from "./subtitles/subtitleStyle";
import { TextSubtitleOverlay } from "./subtitles/TextSubtitleOverlay";
import type { HlsVttFragment } from "./subtitles/useDirectHlsVtt";
import { padEp, type EpisodeItem } from "./episodeTypes";
import { MpvTopBar } from "./components/MpvTopBar";
import { MpvBottomBar } from "./components/MpvBottomBar";
import { MobileBottomBar } from "./components/MobileBottomBar";
import { MobileScreenLock } from "./components/MobileScreenLock";
import { MpvMenuPopup } from "./components/MpvMenuPopup";
import { buildMpvMenu } from "./components/MpvMenusContent";
import { MpvOverlays, deriveFormatBadges, type SeekFeedbackState } from "./components/MpvOverlays";
import {
  DEFAULT_VIDEO_VISUAL,
  buildVideoCssFilter,
  buildVideoCssTransform,
  type AspectOverride,
  type VideoVisualState,
} from "./components/VideoFilterStyle";
import { useOsdVisibility } from "./hooks/useOsdVisibility";
import { useHoverMenu, type MpvMenuButtonId } from "./hooks/useHoverMenu";
import { usePlayerHotkeys } from "./hooks/usePlayerHotkeys";
import { useMobilePlayerMode } from "./hooks/useMobilePlayerMode";
import { isPortraitVideoElement, useMobileLandscape } from "./hooks/useMobileLandscape";
import { useMobileGestures } from "./hooks/useMobileGestures";
import { useMediaSession } from "./hooks/useMediaSession";
import { usePlayerEpisodes } from "./hooks/usePlayerEpisodes";
import { usePlayerSkip } from "./hooks/usePlayerSkip";
import { usePlayerSubtitles } from "./hooks/usePlayerSubtitles";
import { formatShortTs } from "./formatTime";
import {
  PLAYER_PREF_KEYS,
  readPrefBool as readBool,
  writePref as writeLS,
} from "../lib/playerPrefs";
import {
  updateHongguoRecentEpisode,
  updateHongguoRecentProgress,
} from "../components/discover/hongguo/storage";
import type { PlayTarget } from "../types";
import type { WebDirectPlaySession } from "../components/discover/hongguo/types";

const SubtitlePickerModal = lazy(() =>
  import("../components/common/SubtitlePickerModal").then((m) => ({ default: m.SubtitlePickerModal })),
);

const LS_AUTO_NEXT = PLAYER_PREF_KEYS.autoNext;
const LS_FORMAT_BADGE = PLAYER_PREF_KEYS.formatBadge;

export function PlayerPage({
  target: initialTarget,
  liveUrl,
  directPlaylist,
  onBack,
  reportErr,
}: {
  target: PlayTarget;
  liveUrl?: string;
  directPlaylist?: WebDirectPlaySession;
  onBack: () => void;
  reportErr: (e: unknown, ctx?: string) => void;
  onOpenItem?: (it: any) => void;
}) {
  const [activeTarget, setActiveTarget] = useState<PlayTarget>(initialTarget);
  const [directEpIdx, setDirectEpIdx] = useState<number>(directPlaylist?.initialIndex ?? 0);
  useEffect(() => {
    setActiveTarget(initialTarget);
  }, [initialTarget.guid, initialTarget.title, initialTarget.tvTitle]);
  useEffect(() => {
    if (directPlaylist) {
      setDirectEpIdx(Math.max(0, Math.min(directPlaylist.initialIndex, directPlaylist.episodes.length - 1)));
    }
  }, [directPlaylist?.seriesId, directPlaylist?.initialIndex]);

  const isDirectMode = Boolean(directPlaylist && directPlaylist.episodes.length > 0);
  const isWebrsDirect = isDirectMode && directPlaylist?.sourceKind === "webrs";
  const isHongguoDirect = isDirectMode && !isWebrsDirect;
  const activeDirectEp = isDirectMode ? directPlaylist!.episodes[directEpIdx] ?? directPlaylist!.episodes[0] : null;
  const [resolvedDirectMap, setResolvedDirectMap] = useState<
    Record<string, { url: string; kind: "hls" | "direct" }>
  >({});
  useEffect(() => {
    setResolvedDirectMap({});
  }, [directPlaylist?.seriesId]);
  const directLastSaveRef = useRef<number>(0);
  const directInitialStartUsedRef = useRef<string>("");

  const fsHostRef = useRef<HTMLDivElement | null>(null);
  const rootRef = useRef<HTMLDivElement | null>(null);
  const stageRef = useRef<HTMLDivElement | null>(null);
  const localSubInputRef = useRef<HTMLInputElement | null>(null);
  const mgrRef = useRef<PlaybackManager | null>(null);
  const jassubRef = useRef<JassubHandle | null>(null);

  // 容器尺寸（供 MpvMenuPopup 精确锚定与防越界）
  const [boxSize, setBoxSize] = useState<{ w: number; h: number }>({ w: 1280, h: 720 });
  useEffect(() => {
    const el = rootRef.current;
    if (!el) return;
    const sync = () => setBoxSize({ w: el.clientWidth || 1280, h: el.clientHeight || 720 });
    sync();
    if (typeof ResizeObserver === "undefined") return;
    const ro = new ResizeObserver(sync);
    ro.observe(el);
    return () => ro.disconnect();
  }, []);

  // 播放实时状态 + 高频 ref 镜像（消除每秒 4 次 setPos 重建动作回调）
  const [snap, setSnap] = useState<PlaybackSnapshot | null>(null);
  const [videoEl, setVideoEl] = useState<HTMLVideoElement | null>(null);
  const [playing, setPlaying] = useState(false);
  const [eofReached, setEofReached] = useState(false);
  const [buffering, setBuffering] = useState(true);
  const [booting, setBooting] = useState(true);
  const [stalled, setStalled] = useState(false);
  const [error, setError] = useState("");
  const [retryKey, setRetryKey] = useState(0);
  const [pos, setPos] = useState(0);
  const [duration, setDuration] = useState(0);
  const [bufferedEnd, setBufferedEnd] = useState(0);
  const [volume, setVolume] = useState(1);
  const [muted, setMuted] = useState(false);
  const [rate, setRate] = useState(1);
  const [autoplayMuted, setAutoplayMuted] = useState(false);

  const posRef = useRef(0);
  posRef.current = pos;
  const durationRef = useRef(0);
  durationRef.current = duration;

  // 循环 & AB 循环 & 画面滤镜/变换
  const [fileLoop, setFileLoop] = useState(false);
  const [playlistLoop, setPlaylistLoop] = useState(() => readBool(LS_AUTO_NEXT, true));
  const [abLoopA, setAbLoopA] = useState<number | null>(null);
  const [abLoopB, setAbLoopB] = useState<number | null>(null);
  const [visual, setVisual] = useState<VideoVisualState>(DEFAULT_VIDEO_VISUAL);
  const [audioSwitching, setAudioSwitching] = useState(false);
  const [showNextHint, setShowNextHint] = useState(false);

  // 辅助反馈（seek-feedback / evafast / show-text / fntv_format_badge）
  const [seekFeedback, setSeekFeedback] = useState<SeekFeedbackState | null>(null);
  const seekFbAccRef = useRef(0);
  const seekFbLastAtRef = useRef(0);
  const seekFbTimerRef = useRef<number | null>(null);
  const [fastForwardRate, setFastForwardRate] = useState<number | null>(null);
  const preEvafastRateRef = useRef(1);
  const [osdMessage, setOsdMessage] = useState<string | null>(null);
  const osdMsgTimerRef = useRef<number | null>(null);
  const [formatBadgeEnabled, setFormatBadgeEnabled] = useState(() => readBool(LS_FORMAT_BADGE, true));
  const [formatBadgeVisible, setFormatBadgeVisible] = useState(false);
  const formatBadgeTimerRef = useRef<number | null>(null);
  const clickTimerRef = useRef<number | null>(null);

  const showOsdText = useCallback((text: string, durationMs = 1600) => {
    if (osdMsgTimerRef.current !== null) window.clearTimeout(osdMsgTimerRef.current);
    setOsdMessage(text);
    osdMsgTimerRef.current = window.setTimeout(() => {
      osdMsgTimerRef.current = null;
      setOsdMessage(null);
    }, durationMs);
  }, []);

  // 手机端专属模式与横屏全屏引擎
  const detectedMobile = useMobilePlayerMode(false);
  const landscape = useMobileLandscape({
    fsHostRef,
    videoEl,
    enabled: detectedMobile,
    onFeedback: showOsdText,
  });
  const isMobilePlayer = detectedMobile || landscape.isPseudoLandscape;
  const fullscreen = landscape.isFullscreen;
  const isNativeFullscreen = landscape.isNativeFullscreen;
  const isPseudoLandscape = landscape.isPseudoLandscape;
  const rotatedDims = landscape.rotatedDims;
  const dmLayoutKey = `${isPseudoLandscape ? 1 : 0}:${isNativeFullscreen ? 1 : 0}:${rotatedDims?.w ?? 0}x${rotatedDims?.h ?? 0}`;

  // 手机端右侧防误触锁屏状态
  const [screenLocked, setScreenLocked] = useState(false);
  const [lockHintVisible, setLockHintVisible] = useState(false);
  const lockHintTimerRef = useRef<number | null>(null);

  const pulseLockHint = useCallback(() => {
    setLockHintVisible(true);
    if (lockHintTimerRef.current !== null) window.clearTimeout(lockHintTimerRef.current);
    lockHintTimerRef.current = window.setTimeout(() => {
      lockHintTimerRef.current = null;
      setLockHintVisible(false);
    }, 3000);
  }, []);

  useEffect(() => {
    if (!isMobilePlayer && screenLocked) {
      setScreenLocked(false);
      setLockHintVisible(false);
    }
  }, [isMobilePlayer, screenLocked]);

  useEffect(() => {
    const syncSize = () => {
      const el = rootRef.current;
      if (el) setBoxSize({ w: el.clientWidth || 1280, h: el.clientHeight || 720 });
      jassubRef.current?.resize();
    };
    const raf = window.requestAnimationFrame(syncSize);
    const t = window.setTimeout(syncSize, 160);
    return () => {
      window.cancelAnimationFrame(raf);
      window.clearTimeout(t);
    };
  }, [isPseudoLandscape, isNativeFullscreen, rotatedDims?.w, rotatedDims?.h]);

  // 悬停弹窗与 OSD 可见性
  const hoverMenu = useHoverMenu(rootRef, { rotated: isPseudoLandscape });
  const [scrubbing, setScrubbing] = useState(false);
  const [hoverChrome, setHoverChrome] = useState(false);
  const pinned = hoverMenu.menu !== null || scrubbing || (!isMobilePlayer && hoverChrome) || !!error;
  const { osdVisible, cursorHidden, wakeOsd, toggleOsd } = useOsdVisibility({
    playing,
    pinned,
    hideDelayMs: isMobilePlayer ? 3200 : undefined,
  });

  // 弹幕
  const [dmOn, setDmOn] = useState(() => DanmakuService.loadEnabled());
  const [danmakuCtrl, setDanmakuCtrl] = useState<DanmakuController | null>(null);

  // 1) 字幕全链路 Hook
  const sub = usePlayerSubtitles({
    activeGuid: activeTarget.guid,
    activeMediaGuid: activeTarget.mediaGuid,
    retryKey,
    booting,
    videoEl,
    snap,
    mgrRef,
    jassubRef,
    showOsdText,
  });

  // 2) 多季/分集/个人文件夹播放列表 Hook
  const {
    seasons,
    activeSeasonGuid,
    episodes,
    seasonTitle,
    currentEpGuid,
    epMeta,
    prevEp,
    nextEp,
    epIndex,
    handleSelectSeason,
  } = usePlayerEpisodes({
    activeTarget,
    liveUrl,
    isDirectMode,
    directPlaylist,
    activeDirectEp,
    playlistLoop,
  });

  const nextEpRef = useRef<EpisodeItem | null>(null);
  const playlistLoopRef = useRef(playlistLoop);
  const fileLoopRef = useRef(fileLoop);
  nextEpRef.current = nextEp;
  playlistLoopRef.current = playlistLoop;
  fileLoopRef.current = fileLoop;

  // 偏好持久化
  useEffect(() => writeLS(LS_AUTO_NEXT, playlistLoop ? "1" : "0"), [playlistLoop]);
  useEffect(() => writeLS(LS_FORMAT_BADGE, formatBadgeEnabled ? "1" : "0"), [formatBadgeEnabled]);

  const flashSeekFeedback = useCallback((deltaSec: number, newPos: number, dur: number) => {
    const now = performance.now();
    if (now - seekFbLastAtRef.current <= 650 && seekFbAccRef.current * deltaSec > 0) {
      seekFbAccRef.current += deltaSec;
    } else {
      seekFbAccRef.current = deltaSec;
    }
    seekFbLastAtRef.current = now;
    setSeekFeedback({ accumulated: seekFbAccRef.current, position: newPos, duration: dur });
    if (seekFbTimerRef.current !== null) window.clearTimeout(seekFbTimerRef.current);
    seekFbTimerRef.current = window.setTimeout(() => {
      seekFbTimerRef.current = null;
      seekFbAccRef.current = 0;
      setSeekFeedback(null);
    }, 1650);
  }, []);

  const flashFormatBadge = useCallback(() => {
    if (!formatBadgeEnabled) return;
    if (formatBadgeTimerRef.current !== null) window.clearTimeout(formatBadgeTimerRef.current);
    setFormatBadgeVisible(true);
    formatBadgeTimerRef.current = window.setTimeout(() => {
      formatBadgeTimerRef.current = null;
      setFormatBadgeVisible(false);
    }, 4500);
  }, [formatBadgeEnabled]);

  useEffect(
    () => () => {
      if (seekFbTimerRef.current !== null) window.clearTimeout(seekFbTimerRef.current);
      if (osdMsgTimerRef.current !== null) window.clearTimeout(osdMsgTimerRef.current);
      if (formatBadgeTimerRef.current !== null) window.clearTimeout(formatBadgeTimerRef.current);
      if (lockHintTimerRef.current !== null) window.clearTimeout(lockHintTimerRef.current);
      if (clickTimerRef.current !== null) window.clearTimeout(clickTimerRef.current);
    },
    [],
  );

  // 同步 <video loop> 与画面滤镜/变换/比例
  useEffect(() => {
    const v = mgrRef.current?.engineRef?.videoElement;
    if (v) v.loop = fileLoop;
  }, [fileLoop, snap]);

  useEffect(() => {
    const v = mgrRef.current?.engineRef?.videoElement;
    if (!v) return;
    v.style.filter = buildVideoCssFilter(visual);
    v.style.transform = buildVideoCssTransform(visual);
    v.dataset.aspect = visual.aspect;
    v.dataset.panscan = visual.panscan ? "1" : "0";
  }, [visual, snap]);

  // 退出播放页前先等待最终进度落库（读 ref 避免随 pos 每秒重建回调）
  const exitingRef = useRef(false);
  const handleBack = useCallback(() => {
    if (exitingRef.current) return;
    exitingRef.current = true;
    landscape.exitAllFullscreen();
    const mgr = mgrRef.current;
    const curP = mgr?.engineRef?.position ?? posRef.current;
    const curD = mgr?.engineRef?.duration ?? durationRef.current;
    if (isHongguoDirect && directPlaylist && activeDirectEp) {
      updateHongguoRecentProgress(directPlaylist.seriesId, directEpIdx, activeDirectEp.title, curP, curD);
    } else if (isWebrsDirect && directPlaylist && activeDirectEp) {
      void invoke("record_watch_session", {
        guid: activeDirectEp.guid,
        watchedMs: Math.round(Math.max(0, curP) * 1000),
        durationMs: Math.round(Math.max(0, curD) * 1000),
        meta: {
          title: directPlaylist.seriesTitle,
          episode: activeDirectEp.title,
          source: "webrs",
          sourceName: directPlaylist.ruleName || "",
          poster: directPlaylist.poster || "",
          type: "webrs",
        },
      }).catch(() => {});
    }
    if (mgr && !liveUrl && !isDirectMode) {
      void mgr.stop().finally(() => {
        exitingRef.current = false;
        onBack();
      });
    } else {
      exitingRef.current = false;
      onBack();
    }
  }, [landscape, isHongguoDirect, isWebrsDirect, liveUrl, isDirectMode, directPlaylist, activeDirectEp, directEpIdx, onBack]);

  // 刷新/后台/关标签页 keepalive 抢救上报
  useEffect(() => {
    if (liveUrl || isDirectMode) return;
    const onFlush = () => mgrRef.current?.flushKeepalive();
    const onVis = () => {
      if (document.visibilityState === "hidden") onFlush();
    };
    window.addEventListener("pagehide", onFlush);
    document.addEventListener("visibilitychange", onVis);
    return () => {
      window.removeEventListener("pagehide", onFlush);
      document.removeEventListener("visibilitychange", onVis);
    };
  }, [liveUrl, isDirectMode]);

  const resetSkipRef = useRef<() => void>(() => {});

  // 切集执行（补齐红果/在线源依赖，修复切集存错旧集下标 Bug；读 posRef/durationRef 稳定引用）
  const switchToEpisode = useCallback(
    async (ep: EpisodeItem, overridePosSec?: number) => {
      hoverMenu.closeMenu();
      setEofReached(false);
      setShowNextHint(false);
      resetSkipRef.current();
      if (isDirectMode && directPlaylist) {
        const idx = directPlaylist.episodes.findIndex((x) => x.guid === ep.guid);
        if (idx >= 0) {
          if (isHongguoDirect && activeDirectEp && idx !== directEpIdx) {
            const curP = mgrRef.current?.engineRef?.position ?? posRef.current;
            const curD = mgrRef.current?.engineRef?.duration ?? durationRef.current;
            updateHongguoRecentProgress(directPlaylist.seriesId, directEpIdx, activeDirectEp.title, curP, curD);
          }
          setDirectEpIdx(idx);
          const next = directPlaylist.episodes[idx];
          if (isHongguoDirect) {
            updateHongguoRecentEpisode(directPlaylist.seriesId, idx, next.title);
          } else if (isWebrsDirect) {
            void invoke("record_watch_session", {
              guid: next.guid,
              watchedMs: 0,
              durationMs: 0,
              meta: {
                title: directPlaylist.seriesTitle,
                episode: next.title,
                source: "webrs",
                sourceName: directPlaylist.ruleName || "",
                poster: directPlaylist.poster || "",
                type: "webrs",
              },
            }).catch(() => {});
          }
          setActiveTarget({
            guid: next.guid,
            title: next.title,
            tvTitle: directPlaylist.seriesTitle,
          });
          return;
        }
      }
      await mgrRef.current?.stop(overridePosSec);
      setActiveTarget({
        guid: ep.guid,
        title: ep.title || `第 ${ep.episode_number ?? ""} 集`,
        tvTitle: epMeta.showTitle || activeTarget.tvTitle || activeTarget.title,
      });
    },
    [
      hoverMenu,
      isDirectMode,
      isHongguoDirect,
      isWebrsDirect,
      directPlaylist,
      activeDirectEp,
      directEpIdx,
      epMeta.showTitle,
      activeTarget.tvTitle,
      activeTarget.title,
    ],
  );

  // 3) 片头片尾跳过 Hook
  const skip = usePlayerSkip({
    guid: activeTarget.guid,
    liveUrl,
    isDirectMode,
    pos,
    duration,
    posRef,
    durationRef,
    nextEp,
    playlistLoop,
    mgrRef,
    showOsdText,
    onSwitchEpisode: switchToEpisode,
  });
  resetSkipRef.current = skip.resetAutoSkipFlags;

  // 4) MediaSession 媒体键联动 Hook
  useMediaSession({
    mgrRef,
    title: activeTarget.title || epMeta.showTitle || "AniBox",
    artist: epMeta.showTitle || activeTarget.tvTitle || "AniBox",
    playing,
  });

  // 起播超时保护
  useEffect(() => {
    if (!booting) {
      setStalled(false);
      return;
    }
    const t = window.setTimeout(() => setStalled(true), 10000);
    return () => window.clearTimeout(t);
  }, [booting]);

  // 浏览器因手势过期被迫静音起播时，下一次交互自动恢复有声
  useEffect(() => {
    if (!autoplayMuted) return;
    const unlockAudio = () => {
      mgrRef.current?.setMuted(false);
      setAutoplayMuted(false);
    };
    window.addEventListener("pointerdown", unlockAudio, { capture: true, once: true });
    window.addEventListener("keydown", unlockAudio, { capture: true, once: true });
    return () => {
      window.removeEventListener("pointerdown", unlockAudio, { capture: true });
      window.removeEventListener("keydown", unlockAudio, { capture: true });
    };
  }, [autoplayMuted]);

  // 主起播生命周期
  useEffect(() => {
    let dead = false;
    setBooting(true);
    setBuffering(true);
    setVideoEl(null);
    setStalled(false);
    setEofReached(false);
    setShowNextHint(false);
    setError("");
    setPos(0);
    setDuration(0);
    setBufferedEnd(0);
    setAutoplayMuted(false);
    setSnap(null);
    sub.resetForSession();
    setAbLoopA(null);
    setAbLoopB(null);
    skip.resetAutoSkipFlags();

    const stage = stageRef.current;
    if (!stage) return;

    const mgr = new PlaybackManager(activeTarget.guid, {
      onSnapshot: (s) => {
        if (!dead) setSnap(s);
      },
      onEngineReady: () => {
        if (dead) return;
        setError("");
        setBooting(false);
        const eng = mgr.engineRef as {
          setSubtitleFragmentsListener?: (cb: ((frags: HlsVttFragment[]) => void) | null) => void;
        } | null;
        eng?.setSubtitleFragmentsListener?.((frags) => {
          if (!dead) sub.setHlsVttFrags(frags);
        });
        const v = mgr.engineRef?.videoElement ?? null;
        setVideoEl(v);
        if (v) v.loop = fileLoopRef.current;
        flashFormatBadge();
      },
      onError: (e) => {
        if (dead) return;
        setBooting(false);
        setBuffering(false);
        setError(String(e.message ?? e));
        reportErr(e, "播放失败");
      },
    });
    mgrRef.current = mgr;

    const engineEvents = {
      onTimeUpdate: (p: number, d: number) => {
        if (dead) return;
        setPos(p);
        setDuration(d);
        if (p < d - 0.5) setEofReached(false);
        if (isHongguoDirect && directPlaylist && activeDirectEp) {
          const now = Date.now();
          if (p > 1 && now - directLastSaveRef.current >= 4000) {
            directLastSaveRef.current = now;
            updateHongguoRecentProgress(directPlaylist.seriesId, directEpIdx, activeDirectEp.title, p, d);
          }
        } else if (!isDirectMode) {
          mgr.setCurrent(p, d);
        }
      },
      onProgress: (endSec: number) => {
        if (!dead) setBufferedEnd(endSec);
      },
      onPlaying: () => {
        if (dead) return;
        setPlaying(true);
        setEofReached(false);
        setShowNextHint(false);
        setBuffering(false);
        setBooting(false);
      },
      onPause: () => {
        if (!dead) setPlaying(false);
      },
      onWaiting: () => {
        if (!dead) setBuffering(true);
      },
      onCanPlay: () => {
        if (!dead) setBuffering(false);
      },
      onVolumeChange: (v: number, m: boolean) => {
        if (dead) return;
        setVolume(v);
        setMuted(m);
        if (!m && v > 0) setAutoplayMuted(false);
      },
      onRateChange: (r: number) => {
        if (!dead) setRate(r);
      },
      onAutoplayMuted: () => {
        if (!dead) setAutoplayMuted(true);
      },
      onEnded: () => {
        if (dead) return;
        if (fileLoopRef.current) return;
        setPlaying(false);
        setBuffering(false);
        setEofReached(true);
        const fullDur = mgr.engineRef?.duration || 0;
        if (nextEpRef.current && playlistLoopRef.current) {
          void switchToEpisode(nextEpRef.current, fullDur > 0 ? fullDur : undefined);
        } else {
          if (nextEpRef.current) setShowNextHint(true);
          void mgr.stop(fullDur > 0 ? fullDur : undefined);
        }
      },
      onError: (e: Error) => {
        if (dead) return;
        setBooting(false);
        setBuffering(false);
        setError(String(e.message ?? e));
      },
    };

    if (liveUrl) {
      void mgr.startLive(liveUrl, stage, engineEvents, `iptv:${liveUrl}`).catch((e) => {
        if (!dead) {
          setBooting(false);
          setBuffering(false);
          setError(String(e?.message ?? e));
        }
      });
    } else if (activeDirectEp && directPlaylist) {
      const nextPrewarm = directPlaylist.episodes[directEpIdx + 1]?.prewarmUrl;
      if (nextPrewarm) {
        void fetch(nextPrewarm, { credentials: "include" }).catch(() => {});
      }
      const startKey = `${directPlaylist.seriesId}:${directPlaylist.initialIndex}`;
      const resumeSec =
        directEpIdx === directPlaylist.initialIndex &&
        directInitialStartUsedRef.current !== startKey &&
        (directPlaylist.startPositionSec ?? 0) > 3
          ? Number(directPlaylist.startPositionSec)
          : 0;
      if (resumeSec > 0) directInitialStartUsedRef.current = startKey;

      const startDirectOrResolve = async () => {
        const cached = resolvedDirectMap[activeDirectEp.guid];
        let playUrl = cached?.url || activeDirectEp.streamUrl;
        let playKind: "hls" | "direct" | undefined = cached?.kind ?? activeDirectEp.streamKind;
        if (!playUrl && activeDirectEp.webrsRuleName && activeDirectEp.webrsEpisodeUrl) {
          const r = await invoke<{ url: string; proxyUrl?: string; streamKind?: "hls" | "direct" }>("webrs_resolve", {
            ruleName: activeDirectEp.webrsRuleName,
            url: activeDirectEp.webrsEpisodeUrl,
          });
          if (dead) return;
          playUrl = r?.proxyUrl || r?.url || "";
          playKind =
            r?.streamKind === "hls" || r?.streamKind === "direct"
              ? r.streamKind
              : playUrl.toLowerCase().includes("m3u8")
                ? "hls"
                : "direct";
          if (!playUrl) throw new Error("未解析到可用视频地址");
          setResolvedDirectMap((prev) => ({
            ...prev,
            [activeDirectEp.guid]: { url: playUrl, kind: playKind ?? "hls" },
          }));
        }
        if (!playUrl) throw new Error("播放地址为空");
        await mgr.startDirectMedia(
          playUrl,
          stage,
          engineEvents,
          activeDirectEp.guid,
          `${directPlaylist.seriesTitle} ${activeDirectEp.title}`.trim(),
          resumeSec,
          playKind,
        );
      };

      void startDirectOrResolve().catch((e) => {
        if (!dead) {
          setBooting(false);
          setBuffering(false);
          setError(String(e?.message ?? e));
        }
      });
    } else {
      void mgr.start(activeTarget, stage, engineEvents).catch((e) => {
        if (!dead) {
          setBooting(false);
          setBuffering(false);
          setError(String(e?.message ?? e));
        }
      });
    }

    return () => {
      dead = true;
      jassubRef.current?.detach();
      jassubRef.current = null;
      if (!isDirectMode) void mgr.stop();
      mgr.destroy();
      mgrRef.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeTarget.guid, liveUrl, activeDirectEp?.streamUrl, retryKey]);

  // AB 循环时间监控
  useEffect(() => {
    if (abLoopA === null || abLoopB === null) return;
    const lo = Math.min(abLoopA, abLoopB);
    const hi = Math.max(abLoopA, abLoopB);
    if (hi - lo > 0.2 && pos >= hi) {
      mgrRef.current?.engineRef?.seek(lo);
    }
  }, [pos, abLoopA, abLoopB]);

  const toggleFullscreen = useCallback(() => {
    if (isMobilePlayer) {
      hoverMenu.closeMenu();
      landscape.toggleMobileLandscape();
      wakeOsd();
      return;
    }
    landscape.toggleDesktopFullscreen();
  }, [isMobilePlayer, hoverMenu, landscape, wakeOsd]);

  const handleTopBack = useCallback(() => {
    if (isMobilePlayer && landscape.isFullscreen) {
      hoverMenu.closeMenu();
      landscape.exitAllFullscreen();
      wakeOsd();
      return;
    }
    handleBack();
  }, [isMobilePlayer, landscape, hoverMenu, wakeOsd, handleBack]);

  const handleToggleScreenLock = useCallback(() => {
    setScreenLocked((prev) => {
      const next = !prev;
      if (next) {
        hoverMenu.closeMenu();
        pulseLockHint();
        showOsdText("屏幕已锁定");
      } else {
        setLockHintVisible(false);
        wakeOsd();
        showOsdText("屏幕已解锁");
      }
      return next;
    });
  }, [hoverMenu, pulseLockHint, showOsdText, wakeOsd]);

  const togglePip = useCallback(() => {
    const v = mgrRef.current?.engineRef?.videoElement;
    if (!v || !document.pictureInPictureEnabled) return;
    if (document.pictureInPictureElement) {
      void document.exitPictureInPicture().catch(() => {});
    } else {
      void v.requestPictureInPicture().catch(() => {});
    }
  }, []);

  const handleTogglePlay = useCallback(() => {
    const mgr = mgrRef.current;
    if (!mgr) return;
    mgr.togglePlay();
    wakeOsd();
  }, [wakeOsd]);

  const handleReplay = useCallback(() => {
    if (eofReached && nextEp && showNextHint) {
      void switchToEpisode(nextEp);
      return;
    }
    setEofReached(false);
    setShowNextHint(false);
    mgrRef.current?.engineRef?.seek(0);
    mgrRef.current?.engineRef?.play();
    wakeOsd();
  }, [eofReached, nextEp, showNextHint, switchToEpisode, wakeOsd]);

  const handleSeek = useCallback(
    (sec: number) => {
      void mgrRef.current?.seekAndReport(sec);
      wakeOsd();
    },
    [wakeOsd],
  );

  const handleSeekRelative = useCallback(
    (delta: number) => {
      const cur = mgrRef.current?.engineRef?.position ?? posRef.current;
      const dur = mgrRef.current?.engineRef?.duration ?? durationRef.current;
      const targetSec = dur > 0 ? Math.max(0, Math.min(dur, cur + delta)) : Math.max(0, cur + delta);
      void mgrRef.current?.seekAndReport(targetSec);
      flashSeekFeedback(delta, targetSec, dur);
    },
    [flashSeekFeedback],
  );

  const handleFrameStep = useCallback(
    (dir: -1 | 1) => {
      const eng = mgrRef.current?.engineRef;
      if (!eng) return;
      eng.pause();
      const fps = snap?.sourceMeta.videoFps || 24;
      const next = Math.max(0, eng.position + dir * (1 / fps));
      eng.seek(next);
      showOsdText(dir > 0 ? "下一帧" : "上一帧");
    },
    [snap?.sourceMeta.videoFps, showOsdText],
  );

  const handleVolumeChange = useCallback(
    (v: number) => {
      const clamped = Math.max(0, Math.min(1, v));
      mgrRef.current?.setVolume(clamped);
      showOsdText(`音量：${Math.round(clamped * 100)}%`);
    },
    [showOsdText],
  );

  const handleToggleMute = useCallback(() => {
    const next = !muted;
    mgrRef.current?.setMuted(next);
    showOsdText(next ? "静音" : `音量：${Math.round(volume * 100)}%`);
  }, [muted, volume, showOsdText]);

  const handleSetRate = useCallback(
    (nextRate: number) => {
      const clamped = Math.max(0.1, Math.min(10, Math.round(nextRate * 10) / 10));
      mgrRef.current?.setRate(clamped);
      showOsdText(`倍速 ${clamped % 1 === 0 ? clamped.toFixed(1) : clamped}×`);
    },
    [showOsdText],
  );

  const handleToggleDanmaku = useCallback(() => {
    setDmOn((v) => {
      const next = !v;
      DanmakuService.saveEnabled(next);
      hoverMenu.closeMenu();
      showOsdText(next ? "弹幕：开" : "弹幕：关");
      return next;
    });
  }, [hoverMenu, showOsdText]);

  const handleSelectAudio = useCallback(
    (audioGuid: string) => {
      if (audioSwitching || audioGuid === snap?.currentAudioGuid) return;
      setAudioSwitching(true);
      const picked = snap?.audioTracks.find((a) => a.guid === audioGuid);
      showOsdText(`切换音轨：${picked?.title || picked?.language || "默认"}`);
      void mgrRef.current
        ?.switchAudioTrack(audioGuid)
        .then(() => flashFormatBadge())
        .catch((e) => showOsdText(`音轨切换失败：${e?.message ?? e}`))
        .finally(() => setAudioSwitching(false));
    },
    [audioSwitching, snap?.currentAudioGuid, snap?.audioTracks, showOsdText, flashFormatBadge],
  );

  const handleCycleAudio = useCallback(
    (dir: 1 | -1) => {
      const tracks = snap?.audioTracks ?? [];
      if (tracks.length <= 1) {
        showOsdText(tracks.length === 0 ? "无音轨" : "仅有一条音轨");
        return;
      }
      const curIdx = tracks.findIndex((t) => t.guid === snap?.currentAudioGuid);
      const next = tracks[(Math.max(0, curIdx) + dir + tracks.length) % tracks.length];
      if (next) handleSelectAudio(next.guid);
    },
    [snap?.audioTracks, snap?.currentAudioGuid, handleSelectAudio, showOsdText],
  );

  const handleSelectQuality = useCallback(
    (target: number | QualityTier) => {
      hoverMenu.lockQualityMenu(1500);
      const label =
        typeof target === "number"
          ? target === 0
            ? "原画"
            : `${target}p`
          : target.isRemux
            ? `原画 ${formatResolutionLabel(target.resolution, target.height)}`
            : formatResolutionLabel(target.resolution, target.height);
      showOsdText(`切换清晰度：${label}`);
      void mgrRef.current
        ?.switchTo(target)
        .then(() => showOsdText(`清晰度：${label}`))
        .catch((e) => showOsdText(`切换清晰度失败：${e?.message ?? e}`));
    },
    [hoverMenu, showOsdText],
  );

  const handleSelectHdrMode = useCallback(
    (mode: HdrColorMode) => {
      hoverMenu.lockQualityMenu(1500);
      const label =
        mode === "force_sdr" ? "HDR 转 SDR 映射" : mode === "direct_hdr" ? "原片 HDR 直出" : "HDR 色彩自动";
      showOsdText(`切换色彩模式：${label}`);
      void mgrRef.current
        ?.setHdrColorMode(mode)
        .then(() => showOsdText(`色彩模式：${label}`))
        .catch((e) => showOsdText(`切换色彩模式失败：${e?.message ?? e}`));
    },
    [hoverMenu, showOsdText],
  );

  const handleToggleFileLoop = useCallback(() => {
    setFileLoop((v) => {
      const next = !v;
      showOsdText(next ? "文件循环开启" : "文件循环关闭");
      return next;
    });
  }, [showOsdText]);

  const handleTogglePlaylistLoop = useCallback(() => {
    setPlaylistLoop((v) => {
      const next = !v;
      showOsdText(next ? "播放列表循环开启" : "播放列表循环关闭");
      return next;
    });
  }, [showOsdText]);

  const handleToggleAbLoop = useCallback(() => {
    const cur = mgrRef.current?.engineRef?.position ?? posRef.current;
    if (abLoopA === null) {
      setAbLoopA(cur);
      setAbLoopB(null);
      showOsdText(`AB 循环：A 点 ${formatShortTs(cur)}`);
    } else if (abLoopB === null) {
      setAbLoopB(cur);
      showOsdText(`AB 循环：${formatShortTs(Math.min(abLoopA, cur))} ~ ${formatShortTs(Math.max(abLoopA, cur))}`);
    } else {
      setAbLoopA(null);
      setAbLoopB(null);
      showOsdText("AB 循环：已清除");
    }
  }, [abLoopA, abLoopB, showOsdText]);

  const handleScreenshot = useCallback(() => {
    const video = mgrRef.current?.engineRef?.videoElement;
    if (!video || video.videoWidth <= 0 || video.videoHeight <= 0) {
      showOsdText("当前无可截取的画面");
      return;
    }
    try {
      const canvas = document.createElement("canvas");
      canvas.width = video.videoWidth;
      canvas.height = video.videoHeight;
      const ctx = canvas.getContext("2d");
      if (!ctx) throw new Error("canvas unavailable");
      ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
      const url = canvas.toDataURL("image/png");
      const a = document.createElement("a");
      a.href = url;
      a.download = `${(activeTarget.title || "screenshot").replace(/[\\/:*?"<>|]/g, "_")}_${Math.floor(posRef.current)}s.png`;
      a.click();
      showOsdText("截图已保存");
    } catch {
      showOsdText("跨域流媒体限制无法直接导出截图");
    }
  }, [activeTarget.title, showOsdText]);

  const handleUnmute = useCallback(() => {
    mgrRef.current?.setMuted(false);
    setAutoplayMuted(false);
  }, []);

  const handleRetry = useCallback(() => {
    setError("");
    setRetryKey((k) => k + 1);
  }, []);

  const handleManualTranscode = useCallback(() => {
    const mgr = mgrRef.current;
    if (!mgr?.canManualTranscode) return;
    setError("");
    setBooting(true);
    setBuffering(true);
    void mgr.triggerManualTranscode().catch((e) => {
      setBooting(false);
      setBuffering(false);
      setError(String(e?.message ?? e ?? "服务端转码失败"));
    });
  }, []);

  // 快捷键与 evafast 接线
  usePlayerHotkeys(
    {
      togglePlay: handleTogglePlay,
      seekRelative: handleSeekRelative,
      seekPercent: (pct) => {
        if (durationRef.current > 0) handleSeek(durationRef.current * pct);
      },
      frameStep: handleFrameStep,
      adjustVolume: (delta) => handleVolumeChange(volume + delta),
      toggleMute: handleToggleMute,
      stepSpeed: (delta) => handleSetRate(rate + delta),
      resetSpeed: () => handleSetRate(1),
      startEvafast: () => {
        preEvafastRateRef.current = rate;
        mgrRef.current?.setRate(2.0);
        setFastForwardRate(2.0);
      },
      stopEvafast: () => {
        mgrRef.current?.setRate(preEvafastRateRef.current || 1);
        setFastForwardRate(null);
      },
      manualSkip: () => handleSeekRelative(skip.skipState.manualSkipDurSec),
      toggleAbLoop: handleToggleAbLoop,
      toggleFileLoop: handleToggleFileLoop,
      toggleFullscreen,
      exitFullscreenOrClose: () => {
        if (hoverMenu.menu) {
          hoverMenu.closeMenu();
          return;
        }
        if (landscape.isFullscreen) {
          landscape.exitAllFullscreen();
          return;
        }
        handleBack();
      },
      cycleAudio: () => handleCycleAudio(1),
      cycleSub: () => sub.handleCycleSub(1),
      stepSubOffset: (delta) => sub.applyStepSubOffset(delta),
      stepSubScale: (delta) =>
        sub.setSubStyle((cur) => {
          const next = Math.max(0.6, Math.min(2.0, Math.round((cur.fontScale + delta) * 100) / 100));
          showOsdText(`字幕字号：${Math.round(next * 100)}%`);
          return normalizeSubtitleStyle({ ...cur, fontScale: next });
        }),
      stepSubBottom: (delta) =>
        sub.setSubStyle((cur) => {
          const next = Math.max(3, Math.min(35, cur.bottomPct + delta));
          showOsdText(`字幕底距：${next}%`);
          return normalizeSubtitleStyle({ ...cur, bottomPct: next });
        }),
      toggleDanmaku: handleToggleDanmaku,
      toggleDetail: () => {
        const btn = rootRef.current?.querySelector<HTMLElement>('[data-mpv-btn="detail"]') ?? null;
        hoverMenu.openForButton("detail", btn, { toggle: true });
        wakeOsd();
      },
      togglePlaylist: () => {
        const btn = rootRef.current?.querySelector<HTMLElement>('[data-mpv-btn="playlist"]') ?? null;
        hoverMenu.openForButton("playlist", btn, { toggle: true });
        wakeOsd();
      },
      prevEp: () => {
        if (prevEp) void switchToEpisode(prevEp);
      },
      nextEp: () => {
        if (nextEp) void switchToEpisode(nextEp);
      },
      adjustEqualizer: (key, delta) => {
        setVisual((v) => {
          const lo = key === "hue" ? -180 : -50;
          const hi = key === "hue" ? 180 : 50;
          const val = Math.max(lo, Math.min(hi, v[key] + delta));
          const names = { contrast: "对比度", brightness: "亮度", gamma: "伽马", saturation: "饱和度", hue: "色相" };
          showOsdText(`${names[key]}：${val > 0 ? "+" : ""}${val}`);
          return { ...v, [key]: val };
        });
      },
      resetEqualizer: () => {
        setVisual((v) => ({ ...v, contrast: 0, brightness: 0, gamma: 0, saturation: 0, hue: 0 }));
        showOsdText("视频均衡器已重置");
      },
      togglePanscan: () => {
        setVisual((v) => {
          const next = !v.panscan;
          showOsdText(next ? "裁切填充：开" : "裁切填充：关");
          return { ...v, panscan: next };
        });
      },
      cycleAspect: () => {
        const order: AspectOverride[] = ["16:9", "4:3", "2.35:1", "auto"];
        setVisual((v) => {
          const idx = order.indexOf(v.aspect);
          const next = order[(idx + 1) % order.length];
          showOsdText(`宽高比：${next === "auto" ? "自动" : next}`);
          return { ...v, aspect: next };
        });
      },
      stepZoom: (delta) => {
        setVisual((v) => {
          const next = Math.max(-0.5, Math.min(2, Math.round((v.zoom + delta) * 10) / 10));
          showOsdText(`画面缩放：${Math.round(Math.pow(2, next) * 100)}%`);
          return { ...v, zoom: next };
        });
      },
      resetTransform: () => {
        setVisual((v) => ({ ...v, zoom: 0, panscan: false, rotate: 0, hflip: false, vflip: false, aspect: "auto" }));
      },
      screenshot: handleScreenshot,
      toggleFormatBadge: () => {
        setFormatBadgeEnabled((v) => {
          const next = !v;
          showOsdText(next ? "起播格式标签：开启" : "起播格式标签：关闭");
          return next;
        });
      },
    },
    true,
  );

  // 舞台单击播放暂停 / 双击全屏
  const handleStageClick = () => {
    if (hoverMenu.menu) {
      hoverMenu.closeMenu();
      return;
    }
    if (clickTimerRef.current !== null) {
      window.clearTimeout(clickTimerRef.current);
      clickTimerRef.current = null;
      return;
    }
    clickTimerRef.current = window.setTimeout(() => {
      clickTimerRef.current = null;
      handleTogglePlay();
    }, 200);
  };
  const handleStageDoubleClick = () => {
    if (clickTimerRef.current !== null) {
      window.clearTimeout(clickTimerRef.current);
      clickTimerRef.current = null;
    }
    toggleFullscreen();
  };

  const topTitle = useMemo(() => {
    const show = epMeta.showTitle || activeTarget.tvTitle || "";
    const epT = epMeta.epTitle || activeTarget.title || "";
    if (epMeta.epNo) {
      const tag = epMeta.seasonNo ? `S${epMeta.seasonNo}E${padEp(epMeta.epNo)}` : `第${padEp(epMeta.epNo)}集`;
      return [show, tag, epT && epT !== show ? epT : ""].filter(Boolean).join(" ");
    }
    return epT || show || "正在播放";
  }, [epMeta, activeTarget]);

  const formatBadges = useMemo(() => deriveFormatBadges(snap?.sourceMeta), [snap?.sourceMeta]);

  const danmakuMediaMeta = useMemo(
    () => ({
      title: epMeta.showTitle || activeTarget.tvTitle || activeTarget.title || "",
      ep: epMeta.epNo || 0,
      season: epMeta.seasonNo || 0,
      isMovie: !epMeta.epNo && episodes.length === 0,
    }),
    [epMeta.showTitle, epMeta.epNo, epMeta.seasonNo, activeTarget.tvTitle, activeTarget.title, episodes.length],
  );

  const videoDisplayW = videoEl?.clientWidth ?? 0;
  const videoDisplayH = videoEl?.clientHeight ?? 0;

  // 仅当打开的弹窗依赖实时进度/缓冲（detail/skip/context）时才随 pos 重建菜单，消除其余弹窗每秒 4 次全量重建
  const menuNeedsLiveTime =
    hoverMenu.menu?.kind === "detail" ||
    hoverMenu.menu?.kind === "skip" ||
    hoverMenu.menu?.kind === "context";
  const menuPosTick = menuNeedsLiveTime ? Math.floor(pos) : 0;
  const menuBufTick = menuNeedsLiveTime ? Math.floor(bufferedEnd) : 0;

  const menuData = useMemo(() => {
    if (!hoverMenu.menu) return null;
    return buildMpvMenu({
      kind: hoverMenu.menu.kind,
      arg: hoverMenu.menu.arg,
      title: topTitle,
      snap,
      playing,
      eofReached,
      pos: menuNeedsLiveTime ? posRef.current : 0,
      duration,
      bufferedEnd: menuNeedsLiveTime ? bufferedEnd : 0,
      volume,
      muted,
      rate,
      videoDisplayW,
      videoDisplayH,
      fileLoop,
      fullscreen,
      pipSupported: typeof document !== "undefined" && !!document.pictureInPictureEnabled,
      danmakuOn: dmOn,
      danmakuCtrl,
      activeSubGuid: sub.activeSubGuid,
      subLoadingGuid: sub.subLoadingGuid,
      embeddedSubLocked: sub.embeddedSubLocked,
      subOffsetSec: sub.subOffsetSec,
      subFontScale: sub.subStyle.fontScale,
      subBottomPct: sub.subStyle.bottomPct,
      localSubName: sub.localSubName,
      chapters: [],
      episodes,
      seasons,
      activeSeasonGuid,
      seasonTitle,
      currentEpGuid,
      skipState: skip.skipState,
      onTogglePlay: handleTogglePlay,
      onReplay: handleReplay,
      onToggleDanmaku: handleToggleDanmaku,
      onSelectSub: (guid) => void sub.loadSubtitleTrack(guid),
      onOpenSubSearch: () => sub.setSubSearchOpen(true),
      onPickLocalSub: () => localSubInputRef.current?.click(),
      onStepSubOffset: sub.applyStepSubOffset,
      onStepSubScale: (delta) =>
        sub.setSubStyle((cur) => {
          const next = delta === null ? 1 : Math.max(0.6, Math.min(2.0, Math.round((cur.fontScale + delta) * 100) / 100));
          showOsdText(`字幕字号：${Math.round(next * 100)}%`);
          return normalizeSubtitleStyle({ ...cur, fontScale: next });
        }),
      onStepSubBottom: (delta) =>
        sub.setSubStyle((cur) => {
          const next = delta === null ? 7 : Math.max(3, Math.min(35, cur.bottomPct + delta));
          showOsdText(`字幕底距：${next}%`);
          return normalizeSubtitleStyle({ ...cur, bottomPct: next });
        }),
      onSelectAudio: handleSelectAudio,
      onSetRate: handleSetRate,
      onSelectQuality: handleSelectQuality,
      onSelectHdrMode: handleSelectHdrMode,
      onSeek: handleSeek,
      onSelectEpisode: (ep) => void switchToEpisode(ep),
      onSelectSeason: (sg) => void handleSelectSeason(sg),
      onToggleFileLoop: handleToggleFileLoop,
      onToggleFullscreen: toggleFullscreen,
      onScreenshot: handleScreenshot,
      onTogglePip: togglePip,
      onExit: handleBack,
      onSkipAction: skip.handleSkipAction,
      onToast: showOsdText,
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [
    hoverMenu.menu,
    topTitle,
    snap,
    playing,
    eofReached,
    menuNeedsLiveTime,
    menuPosTick,
    menuBufTick,
    duration,
    volume,
    muted,
    rate,
    videoDisplayW,
    videoDisplayH,
    fileLoop,
    fullscreen,
    dmOn,
    danmakuCtrl,
    sub.activeSubGuid,
    sub.subLoadingGuid,
    sub.embeddedSubLocked,
    sub.subOffsetSec,
    sub.subStyle,
    sub.localSubName,
    episodes,
    seasons,
    activeSeasonGuid,
    seasonTitle,
    currentEpGuid,
    skip.skipState,
    handleTogglePlay,
    handleReplay,
    handleToggleDanmaku,
    sub.loadSubtitleTrack,
    sub.applyStepSubOffset,
    handleSelectAudio,
    handleSetRate,
    handleSelectQuality,
    handleSelectHdrMode,
    handleSeek,
    switchToEpisode,
    handleSelectSeason,
    handleToggleFileLoop,
    toggleFullscreen,
    handleScreenshot,
    togglePip,
    handleBack,
    skip.handleSkipAction,
    showOsdText,
  ]);

  const openMenuForButton = hoverMenu.openForButton;
  const handleMenuButtonEnter = useCallback(
    (btnId: MpvMenuButtonId, el: HTMLElement | null) => openMenuForButton(btnId, el),
    [openMenuForButton],
  );
  const handleMenuButtonClick = useCallback(
    (btnId: MpvMenuButtonId, el: HTMLElement | null) => openMenuForButton(btnId, el, { toggle: true }),
    [openMenuForButton],
  );

  const curSubTrack = snap?.subtitleTracks.find((t) => t.guid === sub.activeSubGuid);
  const curAudioTrack = snap?.audioTracks.find((a) => a.guid === snap?.currentAudioGuid);

  const mobileGestures = useMobileGestures({
    enabled: isMobilePlayer,
    screenLocked,
    menuOpen: hoverMenu.menu !== null,
    isLive: !!liveUrl || !!snap?.isLive,
    playing,
    eofReached,
    onToggleOsd: toggleOsd,
    onCloseMenu: hoverMenu.closeMenu,
    onPulseLockHint: pulseLockHint,
    onTogglePlay: handleTogglePlay,
    onReplay: handleReplay,
    onStartFastForward: () => {
      preEvafastRateRef.current = rate;
      mgrRef.current?.setRate(2.0);
      setFastForwardRate(2.0);
    },
    onStopFastForward: () => {
      mgrRef.current?.setRate(preEvafastRateRef.current || 1);
      setFastForwardRate(null);
    },
  });

  const effectiveOsdVisible = isMobilePlayer && screenLocked ? false : osdVisible;
  const portraitVideo = isPortraitVideoElement(videoEl);
  const fsHostStyle: React.CSSProperties | undefined =
    isPseudoLandscape && rotatedDims
      ? ({ "--mpv-rot-w": `${rotatedDims.w}px`, "--mpv-rot-h": `${rotatedDims.h}px` } as React.CSSProperties)
      : undefined;

  return (
    <div
      ref={fsHostRef}
      className={[
        "mpv-fs-host",
        isMobilePlayer ? "is-mobile-fs-host" : "",
        isPseudoLandscape ? "is-pseudo-landscape-host" : "",
        isPseudoLandscape && isNativeFullscreen ? "is-native-fs-rotated" : "",
        isPseudoLandscape && !isNativeFullscreen ? "is-page-pseudo-host" : "",
      ]
        .filter(Boolean)
        .join(" ")}
      style={fsHostStyle}
    >
      <div
        ref={rootRef}
        className={[
          "mpv-player",
          !isMobilePlayer && cursorHidden ? "cursor-hidden" : "",
          fullscreen ? "is-fullscreen" : "",
          isMobilePlayer ? "is-mobile-player" : "",
          isPseudoLandscape ? "is-pseudo-landscape" : "",
          isMobilePlayer && screenLocked ? "is-screen-locked" : "",
        ]
          .filter(Boolean)
          .join(" ")}
        onMouseMove={isMobilePlayer ? undefined : wakeOsd}
        onTouchStart={isMobilePlayer ? undefined : wakeOsd}
        onClick={isMobilePlayer ? undefined : handleStageClick}
        onDoubleClick={isMobilePlayer ? undefined : handleStageDoubleClick}
        onPointerDown={isMobilePlayer ? mobileGestures.onStagePointerDown : undefined}
        onPointerMove={isMobilePlayer ? mobileGestures.onStagePointerMove : undefined}
        onPointerUp={isMobilePlayer ? mobileGestures.onStagePointerUp : undefined}
        onPointerCancel={isMobilePlayer ? mobileGestures.onStagePointerCancel : undefined}
        onContextMenu={(e) => {
          e.preventDefault();
          if (isMobilePlayer) return;
          wakeOsd();
          hoverMenu.openContextAt(e.clientX, e.clientY);
        }}
        onWheel={(e) => {
          if (isMobilePlayer) return;
          if (hoverMenu.menu) return;
          const target = e.target as HTMLElement | null;
          if (target?.closest(".mpv-bottom-wrap, .mpv-top-bar, .mpv-menu-popup")) return;
          handleVolumeChange(volume + (e.deltaY < 0 ? 0.01 : -0.01));
        }}
      >
        <div className="mpv-stage" ref={stageRef} />

        <input
          ref={localSubInputRef}
          type="file"
          accept=".ass,.ssa,.srt,.vtt,.txt"
          style={{ display: "none" }}
          onChange={(e) => {
            const file = e.target.files?.[0];
            e.target.value = "";
            if (file) void sub.handleLocalSubtitleFile(file);
          }}
        />

        {/* 有真实 videoEl 时字幕层走 rVFC 同步，传常量 0 避免每秒 4 次随 pos 重渲染 */}
        <TextSubtitleOverlay
          cues={sub.effectiveCues}
          liveLines={sub.hlsVttLines}
          currentSec={videoEl ? 0 : pos}
          video={videoEl}
          offsetSec={sub.subOffsetSec}
          style={sub.subStyle}
          osdRaised={effectiveOsdVisible}
        />

        {!liveUrl && (
          <DanmakuLayer
            stageRef={stageRef}
            guid={activeTarget.guid}
            enabled={dmOn}
            layoutKey={dmLayoutKey}
            mediaMeta={danmakuMediaMeta}
            onControllerChange={setDanmakuCtrl}
          />
        )}

        <MpvOverlays
          seekFeedback={seekFeedback}
          fastForwardRate={fastForwardRate}
          osdMessage={osdMessage}
          formatBadges={formatBadges}
          showFormatBadges={formatBadgeVisible}
          skipPrompt={isMobilePlayer && screenLocked ? null : skip.skipPrompt}
          onTriggerSkip={skip.handleTriggerSkip}
          showNextHint={isMobilePlayer && screenLocked ? false : showNextHint}
          nextEpLabel={
            nextEp
              ? nextEp.episode_number
                ? `第 ${padEp(nextEp.episode_number)} 集`
                : nextEp.title
              : undefined
          }
          buffering={buffering}
          booting={booting}
          stalled={stalled}
          autoplayMuted={autoplayMuted}
          error={error}
          onUnmute={handleUnmute}
          onRetry={handleRetry}
          onManualTranscode={!liveUrl && !isDirectMode && mgrRef.current?.canManualTranscode ? handleManualTranscode : undefined}
          onBack={handleBack}
        />

        <MpvTopBar
          visible={effectiveOsdVisible}
          title={topTitle}
          onBack={handleTopBack}
          onHoverChange={isMobilePlayer ? undefined : setHoverChrome}
        />

        {isMobilePlayer && !error && !hoverMenu.menu && (
          <MobileScreenLock
            locked={screenLocked}
            visible={screenLocked ? lockHintVisible : effectiveOsdVisible}
            onToggleLock={handleToggleScreenLock}
          />
        )}

        {hoverMenu.menu && menuData && (
          <MpvMenuPopup
            menu={hoverMenu.menu}
            data={menuData}
            containerW={boxSize.w}
            containerH={boxSize.h}
            currentSpeed={rate}
            isMobilePlayer={isMobilePlayer}
            rotated={isPseudoLandscape}
            danmakuCtrl={danmakuCtrl}
            subStyle={sub.subStyle}
            subOffsetSec={sub.subOffsetSec}
            subBurnInActive={snap?.currentServerSubMode === "burnin"}
            onPatchSubStyle={sub.patchSubStyle}
            onResetSubStyle={sub.resetSubStyle}
            onStepSubOffset={sub.applyStepSubOffset}
            onPickLocalSub={() => localSubInputRef.current?.click()}
            skipPanelProps={{
              skipState: skip.skipState,
              currentPos: pos,
              duration,
              hasServerSkip: !!(skip.serverSkip && (skip.serverSkip.skipStart > 0 || skip.serverSkip.skipEnd > 0)),
              onToggleEnabled: () => skip.handleSkipAction("toggle_enabled"),
              onToggleAuto: () => skip.handleSkipAction("toggle_auto"),
              onUpdateRange: skip.handleUpdateSkipRange,
              onSetLeadSec: skip.handleSetSkipLead,
              onSetManualSkipDurSec: skip.handleSetSkipManualDur,
              onTestIntroEnd: () => skip.handleSkipAction("test_intro_end"),
              onTestOutroStart: () => skip.handleSkipAction("test_outro_start"),
              onBackPreSeek: () => skip.handleSkipAction("back_pre_seek"),
              onClearMarks: () => skip.handleSkipAction("clear_marks"),
            }}
            searchDefaultText={
              danmakuCtrl?.state.meta?.searchTitle ||
              epMeta.showTitle ||
              activeTarget.tvTitle ||
              activeTarget.title ||
              ""
            }
            onChangeSpeed={handleSetRate}
            onSearchDanmaku={(kw) => void danmakuCtrl?.actions.search(kw)}
            onPushSubmenu={hoverMenu.pushSubmenu}
            onPopSubmenu={hoverMenu.popSubmenu}
            onPinMenu={hoverMenu.pinMenu}
            onToast={showOsdText}
            onClose={hoverMenu.closeMenu}
            onMouseEnter={hoverMenu.cancelClose}
            onMouseLeave={hoverMenu.scheduleClose}
            onDraggingChange={hoverMenu.setDragging}
          />
        )}

        {isMobilePlayer ? (
          <MobileBottomBar
            visible={effectiveOsdVisible}
            playing={playing}
            eofReached={eofReached}
            isLive={!!liveUrl || !!snap?.isLive}
            currentSec={pos}
            durationSec={duration}
            bufferedSec={bufferedEnd}
            rate={rate}
            danmakuOn={dmOn}
            fullscreen={fullscreen}
            isLandscapeView={landscape.isLandscapeView}
            isPseudoLandscape={isPseudoLandscape}
            isPortraitVideo={portraitVideo}
            hasPlaylist={episodes.length > 1}
            hasNext={!!nextEp}
            hasAudioTracks={(snap?.audioTracks.length ?? 0) > 0}
            hasMultiQuality={(snap?.tiers.length ?? 0) > 0}
            currentQualityLabel={snap?.currentTierLabel}
            currentQualityHeight={snap?.currentHeight ?? 0}
            chapters={[]}
            abLoopA={abLoopA}
            abLoopB={abLoopB}
            introRange={skip.effectiveIntro}
            outroRange={skip.effectiveOutro}
            activeMenuAnchor={hoverMenu.menu?.anchor ?? null}
            onSeek={handleSeek}
            onSeekRelative={handleSeekRelative}
            onPauseForSeek={() => mgrRef.current?.engineRef?.pause()}
            onResumeAfterSeek={() => mgrRef.current?.engineRef?.play()}
            onScrubChange={setScrubbing}
            onTogglePlay={handleTogglePlay}
            onReplay={handleReplay}
            onNextEp={() => {
              if (nextEp) void switchToEpisode(nextEp);
            }}
            onToggleLandscape={toggleFullscreen}
            onMenuButtonClick={handleMenuButtonClick}
          />
        ) : (
          <MpvBottomBar
            visible={osdVisible}
            playing={playing}
            eofReached={eofReached}
            isLive={!!liveUrl || !!snap?.isLive}
            currentSec={pos}
            durationSec={duration}
            bufferedSec={bufferedEnd}
            volume={volume}
            muted={muted}
            rate={rate}
            danmakuOn={dmOn}
            fileLoop={fileLoop}
            playlistLoop={playlistLoop}
            fullscreen={fullscreen}
            hasPlaylist={episodes.length > 1}
            hasPrev={!!prevEp}
            hasNext={!!nextEp}
            hasChapters={false}
            chapters={[]}
            hasMultiQuality={(snap?.tiers.length ?? 0) > 0}
            currentQualityHeight={snap?.currentHeight ?? 0}
            currentQualityLabel={snap?.currentTierLabel}
            subLabel={curSubTrack?.title || curSubTrack?.language || sub.localSubName || "关闭"}
            audioLabel={curAudioTrack?.title || curAudioTrack?.language || "默认"}
            playlistPosText={epIndex >= 0 ? `[${epIndex + 1}/${episodes.length}]` : ""}
            abLoopA={abLoopA}
            abLoopB={abLoopB}
            introRange={skip.effectiveIntro}
            outroRange={skip.effectiveOutro}
            menuOpen={hoverMenu.menu !== null}
            activeMenuAnchor={hoverMenu.menu?.anchor ?? null}
            onSeek={handleSeek}
            onSeekRelative={handleSeekRelative}
            onPauseForSeek={() => mgrRef.current?.engineRef?.pause()}
            onResumeAfterSeek={() => mgrRef.current?.engineRef?.play()}
            onScrubChange={setScrubbing}
            onTogglePlay={handleTogglePlay}
            onReplay={handleReplay}
            onPrevEp={() => {
              if (prevEp) void switchToEpisode(prevEp);
            }}
            onNextEp={() => {
              if (nextEp) void switchToEpisode(nextEp);
            }}
            onFrameStep={handleFrameStep}
            onToggleMute={handleToggleMute}
            onVolumeChange={handleVolumeChange}
            onToggleDanmaku={handleToggleDanmaku}
            onResetSpeed={() => handleSetRate(1)}
            onStepSpeed={(d) => handleSetRate(rate + d)}
            onCycleSub={sub.handleCycleSub}
            onCycleAudio={handleCycleAudio}
            onToggleFileLoop={handleToggleFileLoop}
            onTogglePlaylistLoop={handleTogglePlaylistLoop}
            onToggleFullscreen={toggleFullscreen}
            onMenuButtonEnter={handleMenuButtonEnter}
            onMenuButtonLeave={hoverMenu.scheduleClose}
            onMenuButtonClick={handleMenuButtonClick}
            onHoverChange={setHoverChrome}
          />
        )}

        {sub.subSearchOpen && (
          <Suspense fallback={null}>
            <SubtitlePickerModal
              defaultQuery={activeTarget.tvTitle || activeTarget.title || ""}
              mediaGuid={snap?.mediaGuid || activeTarget.mediaGuid || ""}
              portalContainer={rootRef.current}
              onNasSubtitleDownloaded={sub.handleNasSubtitleDownloaded}
              onSubtitleBytesDownloaded={(s) => void sub.handleBytesSubtitleDownloaded(s)}
              onClose={() => sub.setSubSearchOpen(false)}
            />
          </Suspense>
        )}
      </div>
    </div>
  );
}
