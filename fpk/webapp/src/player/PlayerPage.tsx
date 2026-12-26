// player/PlayerPage.tsx —— 1:1 复刻桌面端 mpv (ModernZ skin=clear 透明悬浮) 网页播放器。
//
// 架构（高内聚低耦合）：
//   · 底层引擎：HlsEngine (原生 <video> + hls.js) + PlaybackManager，保留原有直连/转码/音轨/双轨字幕/弹幕全部底层能力；
//   · 顶栏与底栏：MpvTopBar + MpvBottomBar + MpvSeekBar（透明悬浮无底板 + 上下渐隐柔糊暗角 + 1.5s 自动隐藏）；
//   · 弹窗体系：useHoverMenu (悬停即弹 + 300ms 连接桥收起 + 1s 宽限) + MpvMenuPopup (#C9CDD3 60% 纱底 + #10141C 浅黑字)
//               + MpvSpeedWheel (螺旋测微器倍速轮盘) + MpvMenusContent (弹幕/字幕/音轨/着色器画面/清晰度/跳过/详情/播放列表/右键)；
//   · 辅助反馈：MpvOverlays (seek-feedback / evafast 2× / fntv_format_badge / show-text / 跳过浮标 / 播完提示)；
//   · 快捷键：usePlayerHotkeys（对照 input.conf + evafast 长按 → 2×）。

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "../platform";
import { getEpisodesData, getSeasonsData } from "../api/detailData";
import type { HdrColorMode } from "./engine/MediaEngine";
import { PlaybackManager, type PlaybackSnapshot } from "./PlaybackManager";
import { formatResolutionLabel, type QualityTier } from "./quality";
import { DanmakuLayer, type DanmakuController } from "./danmaku/DanmakuLayer";
import { DanmakuService } from "./danmaku/DanmakuService";
import {
  attachJassub,
  isBitmapSubtitleCodec,
  subtitleExtractUrl,
  subtitleProxyUrl,
  type JassubHandle,
} from "./subtitles/JassubSubtitle";
import {
  decodeSubtitleBytes,
  detectSubtitleFormat,
  parseAnySubtitles,
  type SubtitleCue,
} from "./subtitles/subtitleParser";
import {
  DEFAULT_SUBTITLE_STYLE,
  loadSubtitleStyle,
  normalizeSubtitleStyle,
  saveSubtitleStyle,
  type SubtitleAssMode,
  type SubtitleStyle,
} from "./subtitles/subtitleStyle";
import { TextSubtitleOverlay } from "./subtitles/TextSubtitleOverlay";
import { isTrackExternalText, pickPreferredSubtitle } from "./subtitles/pickPreferredSubtitle";
import { loadSubtitleOffset, saveSubtitleOffset } from "./subtitles/subtitleOffsetStore";
import { useHlsVttSubtitle } from "./subtitles/useHlsVttSubtitle";
import { useDirectHlsVtt, type HlsVttFragment } from "./subtitles/useDirectHlsVtt";
import {
  SubtitlePickerModal,
  type BytesDownloadedSubtitle,
  type NasDownloadedSubtitle,
} from "../components/common/SubtitlePickerModal";
import { padEp, type EpisodeItem, type SeasonOption } from "./episodeTypes";
import { MpvTopBar } from "./components/MpvTopBar";
import { MpvBottomBar } from "./components/MpvBottomBar";
import { MobileBottomBar } from "./components/MobileBottomBar";
import { MobileScreenLock } from "./components/MobileScreenLock";
import { MpvMenuPopup } from "./components/MpvMenuPopup";
import {
  buildMpvMenu,
  type SkipManualState,
} from "./components/MpvMenusContent";
import {
  MpvOverlays,
  deriveFormatBadges,
  type SeekFeedbackState,
} from "./components/MpvOverlays";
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
import { formatShortTs } from "./formatTime";
import {
  PLAYER_PREF_KEYS,
  readPrefBool as readBool,
  readPrefNum as readNum,
  writePref as writeLS,
} from "../lib/playerPrefs";
import {
  updateHongguoRecentEpisode,
  updateHongguoRecentProgress,
} from "../components/discover/hongguo/storage";
import type { PlayTarget } from "../types";
import type { WebDirectPlaySession } from "../components/discover/hongguo/types";

const LS_AUTO_NEXT = PLAYER_PREF_KEYS.autoNext;
const LS_SKIP_ENABLED = PLAYER_PREF_KEYS.skipEnabled;
const LS_AUTO_SKIP = PLAYER_PREF_KEYS.autoSkip;
const LS_SKIP_LEAD = PLAYER_PREF_KEYS.skipLead;
const LS_SKIP_MANUAL_DUR = PLAYER_PREF_KEYS.skipManualDur;
const LS_FORMAT_BADGE = PLAYER_PREF_KEYS.formatBadge;
const EMBEDDED_SUB_LOCKED_TIP = "由于浏览器限制，无法使用内嵌字幕";
const EMBEDDED_SUB_TIMEOUT_MS = 12000;

function normalizeEpisodes(raw: any[]): EpisodeItem[] {
  if (!Array.isArray(raw)) return [];
  return raw
    .filter((e) => e && typeof e.guid === "string" && e.guid)
    .map((e) => ({
      guid: String(e.guid),
      title: String(e.title ?? ""),
      episode_number: Number(e.episode_number ?? 0) || undefined,
      season_number: Number(e.season_number ?? 0) || undefined,
      duration: Number(e.duration ?? e.runtime ?? 0) || undefined,
      poster: typeof e.poster === "string" && e.poster ? e.poster : undefined,
      watched: Number(e.watched ?? 0) || undefined,
      ts: Number(e.ts ?? 0) || undefined,
      overview: typeof e.overview === "string" ? e.overview : undefined,
    }))
    .sort((a, b) => (a.episode_number ?? 0) - (b.episode_number ?? 0));
}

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

  // 播放实时状态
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

  // 循环 & AB 循环 & 画面滤镜/变换
  const [fileLoop, setFileLoop] = useState(false);
  const [playlistLoop, setPlaylistLoop] = useState(() => readBool(LS_AUTO_NEXT, true));
  const [abLoopA, setAbLoopA] = useState<number | null>(null);
  const [abLoopB, setAbLoopB] = useState<number | null>(null);
  const [visual, setVisual] = useState<VideoVisualState>(DEFAULT_VIDEO_VISUAL);
  const [audioSwitching, setAudioSwitching] = useState(false);

  // 手机端专属模式与横屏全屏引擎（桌面网页打开时 isMobilePlayer=false，严格零影响）
  const detectedMobile = useMobilePlayerMode(false);
  const showOsdTextRef = useRef<(text: string, durationMs?: number) => void>(() => {});
  const landscape = useMobileLandscape({
    fsHostRef,
    videoEl,
    enabled: detectedMobile,
    onFeedback: (msg) => showOsdTextRef.current(msg),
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

  // 伪横屏或原生全屏尺寸切换瞬间强制重算容器局部尺寸并同步 ASS 字幕画布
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

  // 弹幕
  const [dmOn, setDmOn] = useState(() => DanmakuService.loadEnabled());
  const [danmakuCtrl, setDanmakuCtrl] = useState<DanmakuController | null>(null);

  // 字幕状态（自定义样式 + 双引擎前端渲染 + 内嵌/位图服务端烧录兜底）
  const [activeSubGuid, setActiveSubGuid] = useState<string | null>(null);
  const [subLoadingGuid, setSubLoadingGuid] = useState<string | null>(null);
  const [localSubName, setLocalSubName] = useState("");
  const [subSearchOpen, setSubSearchOpen] = useState(false);
  const [textCues, setTextCues] = useState<SubtitleCue[]>([]);
  const [hlsVttFrags, setHlsVttFrags] = useState<HlsVttFragment[]>([]);
  const [subStyle, setSubStyle] = useState<SubtitleStyle>(() => loadSubtitleStyle());
  const [subOffsetSec, setSubOffsetSec] = useState(0);
  const subOffsetRef = useRef(0);
  subOffsetRef.current = subOffsetSec;
  const subOffsetTrackKeyRef = useRef("");
  const activeSubRawRef = useRef<{ text: string; formatHint: string } | null>(null);
  const embeddedSubWatchdogRef = useRef<number | null>(null);
  const embeddedSubPendingGuidRef = useRef<string | null>(null);
  // 对齐飞牛官方网盘直连策略：网盘 / STRM / 云存储处于直连态时锁定内嵌字幕，仅允许外挂/在线/本地字幕
  const embeddedSubLocked = Boolean(snap?.isCloudMedia && snap?.badge.state !== "transcode");

  const clearEmbeddedSubWatchdog = useCallback(() => {
    if (embeddedSubWatchdogRef.current !== null) {
      window.clearTimeout(embeddedSubWatchdogRef.current);
      embeddedSubWatchdogRef.current = null;
    }
    embeddedSubPendingGuidRef.current = null;
  }, []);

  const restoreSubOffsetForTrack = useCallback(
    (trackKey: string) => {
      subOffsetTrackKeyRef.current = trackKey;
      const saved = trackKey ? loadSubtitleOffset(activeTarget.guid, trackKey) : 0;
      subOffsetRef.current = saved;
      setSubOffsetSec(saved);
    },
    [activeTarget.guid],
  );

  // 选集 / 多季 / 上下集
  const [seasons, setSeasons] = useState<SeasonOption[]>([]);
  const [activeSeasonGuid, setActiveSeasonGuid] = useState("");
  const [episodes, setEpisodes] = useState<EpisodeItem[]>([]);
  const [seasonTitle, setSeasonTitle] = useState("");
  const [currentEpGuid, setCurrentEpGuid] = useState("");
  const [epMeta, setEpMeta] = useState<{ epNo?: number; seasonNo?: number; epTitle?: string; showTitle?: string }>({});

  // 跳过片头片尾（同屏直控面板）
  const [skipState, setSkipState] = useState<SkipManualState>(() => ({
    enabled: readBool(LS_SKIP_ENABLED, true),
    autoSkip: readBool(LS_AUTO_SKIP, false),
    introStart: 0,
    introEnd: 0,
    outroStart: 0,
    outroEnd: 0,
    leadSec: readNum(LS_SKIP_LEAD, 5, 0, 60),
    manualSkipDurSec: readNum(LS_SKIP_MANUAL_DUR, 85, 5, 300),
    preSeekPos: null,
  }));
  const [serverSkip, setServerSkip] = useState<{ skipStart: number; skipEnd: number } | null>(null);
  const autoSkippedIntroRef = useRef(false);
  const autoSkippedOutroRef = useRef(false);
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

  const showOsdText = useCallback((text: string, durationMs = 1600) => {
    if (osdMsgTimerRef.current !== null) window.clearTimeout(osdMsgTimerRef.current);
    setOsdMessage(text);
    osdMsgTimerRef.current = window.setTimeout(() => {
      osdMsgTimerRef.current = null;
      setOsdMessage(null);
    }, durationMs);
  }, []);
  showOsdTextRef.current = showOsdText;

  const applyStepSubOffset = useCallback(
    (delta: number | null) => {
      setSubOffsetSec((v) => {
        const next = delta === null ? 0 : Math.round((v + delta) * 10) / 10;
        subOffsetRef.current = next;
        if (subOffsetTrackKeyRef.current) {
          saveSubtitleOffset(activeTarget.guid, subOffsetTrackKeyRef.current, next);
        }
        const label =
          Math.abs(next) < 0.05
            ? "字幕偏移：已清零"
            : `字幕偏移：${next > 0 ? `+${next.toFixed(1)} 秒（延后）` : `${next.toFixed(1)} 秒（提前）`}`;
        showOsdText(label);
        return next;
      });
    },
    [activeTarget.guid, showOsdText],
  );

  const flashSeekFeedback = useCallback((deltaSec: number, newPos: number, dur: number) => {
    const now = performance.now();
    // 对齐 seek-feedback.lua:44, 181 (reset_window=0.65s, hide=1.65s)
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
    // 对齐 fntv_format_badge.lua:38 display_duration = 4.5s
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
    },
    [],
  );

  // 偏好持久化
  useEffect(() => writeLS(LS_AUTO_NEXT, playlistLoop ? "1" : "0"), [playlistLoop]);
  useEffect(() => writeLS(LS_SKIP_ENABLED, skipState.enabled ? "1" : "0"), [skipState.enabled]);
  useEffect(() => writeLS(LS_AUTO_SKIP, skipState.autoSkip ? "1" : "0"), [skipState.autoSkip]);
  useEffect(() => writeLS(LS_SKIP_LEAD, String(skipState.leadSec)), [skipState.leadSec]);
  useEffect(() => writeLS(LS_SKIP_MANUAL_DUR, String(skipState.manualSkipDurSec)), [skipState.manualSkipDurSec]);
  useEffect(() => saveSubtitleStyle(subStyle), [subStyle]);
  useEffect(() => writeLS(LS_FORMAT_BADGE, formatBadgeEnabled ? "1" : "0"), [formatBadgeEnabled]);

  const patchSubStyle = useCallback((patch: Partial<SubtitleStyle>) => {
    setSubStyle((cur) => normalizeSubtitleStyle({ ...cur, ...patch }));
  }, []);

  const resetSubStyle = useCallback(() => {
    setSubStyle({ ...DEFAULT_SUBTITLE_STYLE });
  }, []);

  // 上下集计算
  const { prevEp, nextEp, epIndex } = useMemo(() => {
    if (episodes.length === 0 || !currentEpGuid) {
      return { prevEp: null as EpisodeItem | null, nextEp: null as EpisodeItem | null, epIndex: -1 };
    }
    const idx = episodes.findIndex((e) => e.guid === currentEpGuid);
    if (idx < 0) return { prevEp: null, nextEp: null, epIndex: -1 };
    return {
      prevEp: idx > 0 ? episodes[idx - 1] : playlistLoop && episodes.length > 1 ? episodes[episodes.length - 1] : null,
      nextEp: idx + 1 < episodes.length ? episodes[idx + 1] : playlistLoop && episodes.length > 1 ? episodes[0] : null,
      epIndex: idx,
    };
  }, [episodes, currentEpGuid, playlistLoop]);

  const nextEpRef = useRef<EpisodeItem | null>(null);
  const playlistLoopRef = useRef(playlistLoop);
  const fileLoopRef = useRef(fileLoop);
  useEffect(() => { nextEpRef.current = nextEp; }, [nextEp]);
  useEffect(() => { playlistLoopRef.current = playlistLoop; }, [playlistLoop]);
  useEffect(() => { fileLoopRef.current = fileLoop; }, [fileLoop]);

  // 同步 <video loop>
  useEffect(() => {
    const v = mgrRef.current?.engineRef?.videoElement;
    if (v) v.loop = fileLoop;
  }, [fileLoop, snap]);

  // 同步画面滤镜 / 变换 / 比例到 <video>
  useEffect(() => {
    const v = mgrRef.current?.engineRef?.videoElement;
    if (!v) return;
    v.style.filter = buildVideoCssFilter(visual);
    v.style.transform = buildVideoCssTransform(visual);
    v.dataset.aspect = visual.aspect;
    v.dataset.panscan = visual.panscan ? "1" : "0";
  }, [visual, snap]);

  // 退出播放页前先等待最终播放进度与会话台账落库，避免返回首页/详情页时抢先拉到旧记录
  const exitingRef = useRef(false);
  const handleBack = useCallback(() => {
    if (exitingRef.current) return;
    exitingRef.current = true;
    landscape.exitAllFullscreen();
    const mgr = mgrRef.current;
    if (isHongguoDirect && directPlaylist && activeDirectEp) {
      const curP = mgr?.engineRef?.position ?? pos;
      const curD = mgr?.engineRef?.duration ?? duration;
      updateHongguoRecentProgress(directPlaylist.seriesId, directEpIdx, activeDirectEp.title, curP, curD);
    } else if (isWebrsDirect && directPlaylist && activeDirectEp) {
      const curP = mgr?.engineRef?.position ?? pos;
      const curD = mgr?.engineRef?.duration ?? duration;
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
  }, [liveUrl, isDirectMode, directPlaylist, activeDirectEp, directEpIdx, pos, duration, onBack]);

  // 刷新页面 / 切换后台 / 关闭标签页时通过 keepalive 抢救上报当前播放进度
  useEffect(() => {
    if (liveUrl || isDirectMode) return;
    const onFlush = () => {
      mgrRef.current?.flushKeepalive();
    };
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

  // 切集执行（播放器内无缝切换）
  const switchToEpisode = useCallback(
    async (ep: EpisodeItem, overridePosSec?: number) => {
      hoverMenu.closeMenu();
      setEofReached(false);
      setShowNextHint(false);
      autoSkippedIntroRef.current = false;
      autoSkippedOutroRef.current = false;
      if (isDirectMode && directPlaylist) {
        const idx = directPlaylist.episodes.findIndex((x) => x.guid === ep.guid);
        if (idx >= 0) {
          if (isHongguoDirect && activeDirectEp && idx !== directEpIdx) {
            const curP = mgrRef.current?.engineRef?.position ?? pos;
            const curD = mgrRef.current?.engineRef?.duration ?? duration;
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
    [hoverMenu, isDirectMode, directPlaylist, epMeta.showTitle, activeTarget.tvTitle, activeTarget.title],
  );

  // 起播超时保护
  useEffect(() => {
    if (!booting) {
      setStalled(false);
      return;
    }
    const t = window.setTimeout(() => setStalled(true), 10000);
    return () => window.clearTimeout(t);
  }, [booting]);

  // 浏览器因手势过期被迫静音起播时，在用户下一次任意点击/按键时自动恢复有声播放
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
    setActiveSubGuid(null);
    setSubLoadingGuid(null);
    setLocalSubName("");
    setTextCues([]);
    setHlsVttFrags([]);
    activeSubRawRef.current = null;
    userTouchedSubRef.current = false;
    autoSubMountedForRef.current = "";
    clearEmbeddedSubWatchdog();
    subOffsetTrackKeyRef.current = "";
    subOffsetRef.current = 0;
    setSubOffsetSec(0);
    setAbLoopA(null);
    setAbLoopB(null);
    autoSkippedIntroRef.current = false;
    autoSkippedOutroRef.current = false;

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
        const eng = mgr.engineRef as { setSubtitleFragmentsListener?: (cb: ((frags: HlsVttFragment[]) => void) | null) => void } | null;
        eng?.setSubtitleFragmentsListener?.((frags) => {
          if (!dead) setHlsVttFrags(frags);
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
          const r = await invoke<{
            url: string;
            proxyUrl?: string;
            streamKind?: "hls" | "direct";
          }>("webrs_resolve", {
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

  // 加载分集、多季、跳过片头片尾（优先读本地 4 值，其次服务端/外网）
  useEffect(() => {
    if (liveUrl) return;
    if (isDirectMode && directPlaylist && activeDirectEp) {
      setSeasons([]);
      setActiveSeasonGuid("");
      setSeasonTitle(directPlaylist.seriesTitle);
      setEpisodes(
        directPlaylist.episodes.map((ep) => ({
          guid: ep.guid,
          title: ep.title,
          episode_number: ep.episodeNumber,
          season_number: 1,
          duration: ep.duration,
        })),
      );
      setCurrentEpGuid(activeDirectEp.guid);
      setEpMeta({
        epNo: activeDirectEp.episodeNumber,
        seasonNo: 1,
        epTitle: activeDirectEp.title,
        showTitle: directPlaylist.seriesTitle,
      });
      return;
    }
    let dead = false;
    setServerSkip(null);
    setSkipState((s) => ({
      ...s,
      introStart: 0,
      introEnd: 0,
      outroStart: 0,
      outroEnd: 0,
      preSeekPos: null,
    }));

    void (async () => {
      let manual: any = null;
      try {
        const eff = await invoke<any>("skip-manual:effective", [{ guid: activeTarget.guid }]);
        if (dead) return;
        if (eff?.manual) manual = eff.manual;
      } catch { /* ignore */ }

      let remote: any = null;
      try {
        const r = await invoke<any>("skip:fetch-and-fill", [{ guid: activeTarget.guid }]);
        if (dead) return;
        if (r?.filled) remote = r;
      } catch { /* ignore */ }

      // 优先采用更新时间更新的一方（管理页重新分析或微调后立即覆盖浏览器旧 localStorage 缓存）
      const manualTs = Number(manual?.updatedAt) || 0;
      const rawRemoteTs = Number(remote?.updatedAt) || 0;
      const remoteTs = rawRemoteTs > 0 && rawRemoteTs < 1e12 ? rawRemoteTs * 1000 : rawRemoteTs;
      const useManual = !!manual && (!remote || (manualTs > 0 && remoteTs > 0 && manualTs >= remoteTs));

      if (useManual) {
        setSkipState((s) => ({
          ...s,
          introStart: Number(manual.introStart) || 0,
          introEnd: Number(manual.introEnd) || 0,
          outroStart: Number(manual.outroStart) || 0,
          outroEnd: Number(manual.outroEnd) || 0,
        }));
      } else if (remote) {
        const skipStart = Number(remote.skipStart) || 0;
        const skipEnd = Number(remote.skipEnd) || 0;
        setServerSkip({ skipStart, skipEnd });
        const introStart = Number(remote.introStart) || 0;
        const introEnd = Number(remote.introEnd) || skipStart;
        const outroStart = Number(remote.outroStart) || 0;
        const outroEnd = Number(remote.outroEnd) || 0;
        setSkipState((s) => ({
          ...s,
          introStart: introEnd > introStart ? introStart : s.introStart,
          introEnd: introEnd > introStart ? introEnd : s.introEnd,
          outroStart: outroEnd > outroStart ? outroStart : s.outroStart,
          outroEnd: outroEnd > outroStart ? outroEnd : s.outroEnd,
          autoSkip: typeof remote.autoSkip === "boolean" ? remote.autoSkip : s.autoSkip,
        }));
      }
    })();

    void (async () => {
      try {
        const info = await invoke<any>("play_info", { guid: activeTarget.guid });
        if (dead) return;
        const infoData = info?.data ?? info ?? {};
        const item = infoData?.item ?? {};
        const curGuid = String(item.guid ?? infoData?.item_guid ?? activeTarget.guid);
        setCurrentEpGuid(curGuid);

        const showTitle = String(item.tv_title || activeTarget.tvTitle || activeTarget.title || "").trim();
        const epTitle = String(item.title || activeTarget.title || "").trim();
        const epNo = Number(item.episode_number ?? 0) || undefined;
        const seasonNo = Number(item.season_number ?? 0) || undefined;
        setEpMeta({ epNo, seasonNo, epTitle, showTitle });

        const itemType = String(item.type ?? "");
        let parentGuid = String(infoData?.parent_guid ?? item.parent_guid ?? "");
        const seriesGuid = String(item.ancestor_guid ?? item.series_guid ?? "");

        if (seriesGuid && itemType !== "Video") {
          getSeasonsData(seriesGuid)
            .then((ss) => {
              if (dead || !Array.isArray(ss)) return;
              setSeasons(
                ss
                  .filter((s: any) => s?.guid)
                  .map((s: any, idx: number) => ({
                    guid: String(s.guid),
                    title: String(s.title || `第 ${s.season_number ?? idx + 1} 季`),
                    seasonNumber: Number(s.season_number ?? idx + 1) || undefined,
                  })),
              );
            })
            .catch(() => {});
        }

        let loadedEps: EpisodeItem[] = [];
        if (parentGuid && itemType !== "Video") {
          setActiveSeasonGuid(parentGuid);
          const eps = await getEpisodesData(parentGuid).catch(() => []);
          if (dead) return;
          loadedEps = normalizeEpisodes(eps);
          if (loadedEps.length > 0) {
            setEpisodes(loadedEps);
            const seasonName = String(eps?.[0]?.parent_title ?? "").trim();
            setSeasonTitle(
              seasonName
                ? showTitle && !seasonName.startsWith(showTitle)
                  ? `${showTitle} ${seasonName}`
                  : seasonName
                : showTitle || "播放列表",
            );
          }
        }

        // 个人视频 / 文件夹视频：自动把当前文件夹内的视频按自然序加入播放列表（对齐桌面端与手机端）
        if (loadedEps.length === 0 && (itemType === "Video" || !epNo)) {
          if (!parentGuid || parentGuid === curGuid) {
            const detail = await invoke<any>("get_item_detail", { guid: curGuid }).catch(() => null);
            if (dead) return;
            const d = detail?.data ?? detail ?? {};
            parentGuid = String(d?.parent_guid ?? parentGuid ?? "");
          }
          if (parentGuid && parentGuid !== curGuid) {
            const pickList = (resp: any): any[] => {
              const dirData = resp?.data ?? resp ?? {};
              return Array.isArray(dirData?.list)
                ? dirData.list
                : Array.isArray(dirData)
                  ? dirData
                  : [];
            };
            let rawList = pickList(
              await invoke<any>("get_items", {
                parentGuid,
                page: 1,
                pageSize: 200,
              }).catch(() => null),
            );
            if (dead) return;
            if (rawList.length === 0) {
              // 个人视频直放于媒体库根目录时，parent_guid 为库 guid 会返回空，兜底改走 ancestorGuid
              rawList = pickList(
                await invoke<any>("get_items", {
                  ancestorGuid: parentGuid,
                  page: 1,
                  pageSize: 200,
                  sortColumn: "sort_title",
                  sortType: "ASC",
                  noTypeFilter: true,
                }).catch(() => null),
              );
              if (dead) return;
            }
            const siblings = rawList
              .filter((x: any) => {
                const t = String(x?.type ?? "");
                return x?.guid && t !== "Directory" && t !== "Folder";
              })
              .sort((a: any, b: any) =>
                String(a?.title ?? a?.sort_title ?? "").localeCompare(
                  String(b?.title ?? b?.sort_title ?? ""),
                  undefined,
                  { numeric: true, sensitivity: "base" },
                ),
              );
            if (siblings.length > 0) {
              const folderEps: EpisodeItem[] = siblings.map((v: any, idx: number) => ({
                guid: String(v.guid),
                epNo: idx + 1,
                title: String(v.title ?? "").trim() || `视频 ${idx + 1}`,
                duration: Number(v.duration ?? 0) || 0,
                ts: Number(v.ts ?? 0) || 0,
                watched: Number(v.watched ?? 0) === 1 ? 1 : 0,
                still: String(v.poster ?? v.still_path ?? ""),
              }));
              setActiveSeasonGuid(parentGuid);
              setEpisodes(folderEps);
              setSeasonTitle(String(item.parent_title ?? "").trim() || "当前文件夹");
            }
          }
        }
      } catch { /* 电影无剧集列表 */ }
    })();

    return () => { dead = true; };
  }, [activeTarget.guid, activeTarget.title, activeTarget.tvTitle, liveUrl]);

  const handleSelectSeason = useCallback(async (seasonGuid: string) => {
    setActiveSeasonGuid(seasonGuid);
    try {
      const eps = await getEpisodesData(seasonGuid);
      setEpisodes(normalizeEpisodes(eps));
    } catch { /* ignore */ }
  }, []);

  // 字幕加载（NAS 签名字幕代理 + 编码自动识别 + 本地文件 + 内嵌/位图服务端烧录兜底）
  const subLoadSeqRef = useRef(0);
  const subAbortRef = useRef<AbortController | null>(null);
  const subCacheRef = useRef<Map<string, string>>(new Map());
  const userTouchedSubRef = useRef(false);
  const subAssModeRef = useRef<SubtitleAssMode>(subStyle.assMode);
  const subOpacityRef = useRef<number>(subStyle.opacity);
  subAssModeRef.current = subStyle.assMode;
  subOpacityRef.current = subStyle.opacity;

  // 组件卸载时中止尚未完成的字幕代理请求与内嵌超时看门狗，避免残留占用连接槽
  useEffect(() => {
    return () => {
      clearEmbeddedSubWatchdog();
      subAbortRef.current?.abort();
      subAbortRef.current = null;
    };
  }, [clearEmbeddedSubWatchdog]);

  const disableNativeVideoTracks = useCallback(() => {
    const v = mgrRef.current?.engineRef?.videoElement;
    if (!v || !v.textTracks) return;
    try {
      for (let i = 0; i < v.textTracks.length; i++) {
        v.textTracks[i].mode = "disabled";
      }
    } catch {
      /* ignore */
    }
  }, []);

  const mountSubtitleContent = useCallback(
    async (
      text: string,
      formatHint?: string,
      expectedSeq?: number,
      assModeOverride?: SubtitleAssMode,
    ): Promise<{ ok: boolean; cueCount: number; engine: "jassub" | "text" }> => {
      const isStale = () => expectedSeq !== undefined && subLoadSeqRef.current !== expectedSeq;
      disableNativeVideoTracks();
      const fmt = detectSubtitleFormat(text, formatHint);
      const effectiveAssMode = assModeOverride ?? subAssModeRef.current;

      if (fmt === "ass" && effectiveAssMode === "native") {
        setTextCues([]);
        const video = mgrRef.current?.engineRef?.videoElement;
        if (video) {
          if (jassubRef.current && !jassubRef.current.isAttachedTo(video)) {
            jassubRef.current.detach();
            jassubRef.current = null;
          }
          if (!jassubRef.current) {
            const handle = await attachJassub(video);
            if (isStale()) {
              handle?.detach();
              return { ok: false, cueCount: 0, engine: "jassub" };
            }
            jassubRef.current = handle;
          }
          if (isStale()) return { ok: false, cueCount: 0, engine: "jassub" };
          if (jassubRef.current) {
            jassubRef.current.setContent(text);
            jassubRef.current.setTimeOffset(subOffsetRef.current);
            jassubRef.current.setOpacity(subOpacityRef.current);
            return { ok: true, cueCount: 1, engine: "jassub" };
          }
        }
        // JASSUB 不可用或尚未就绪时无缝降级至文本引擎，确保 ASS 对白始终可见
      }

      if (isStale()) return { ok: false, cueCount: 0, engine: "text" };
      jassubRef.current?.clear();
      const { cues } = parseAnySubtitles(text, formatHint);
      setTextCues(cues);
      return { ok: cues.length > 0, cueCount: cues.length, engine: "text" };
    },
    [disableNativeVideoTracks],
  );

  const loadSubtitleTrack = useCallback(
    async (guid: string | null, opts?: { auto?: boolean; noTranscodeFallback?: boolean }) => {
      const seq = ++subLoadSeqRef.current;
      // 立即取消上一条仍在进行的字幕拉取与内嵌出字超时看门狗，避免连续切换占满浏览器连接池
      clearEmbeddedSubWatchdog();
      subAbortRef.current?.abort();
      subAbortRef.current = null;
      const isAuto = !!opts?.auto;
      const noTranscodeFallback = !!opts?.noTranscodeFallback;
      if (!isAuto) userTouchedSubRef.current = true;
      setLocalSubName("");

      if (!guid) {
        activeSubRawRef.current = null;
        restoreSubOffsetForTrack("");
        setActiveSubGuid(null);
        setSubLoadingGuid(null);
        jassubRef.current?.clear();
        setTextCues([]);
        disableNativeVideoTracks();
        if (mgrRef.current?.snapshot().currentBurnInSubGuid) {
          void mgrRef.current.switchBurnInSubtitle(null).catch(() => {});
        }
        if (!isAuto) showOsdText("字幕：关闭");
        return;
      }

      const track = snap?.subtitleTracks.find((t) => t.guid === guid);
      const trackLabel = track?.title || track?.language || "字幕";
      const codecHint = track?.format || track?.codec || "";
      const isBitmap = !!track?.isBitmap || isBitmapSubtitleCodec(codecHint);
      const isEmbedded = !!track && !track.isExternal && !track.url;

      // 对齐飞牛官方网盘直连规则：直连态直接锁定内嵌字幕，仅允许使用外挂/在线/本地字幕
      if ((isEmbedded || isBitmap) && embeddedSubLocked) {
        if (!isAuto) showOsdText(EMBEDDED_SUB_LOCKED_TIP, 2800);
        return;
      }

      restoreSubOffsetForTrack(guid);

      const armEmbeddedFallbackWatchdog = (targetGuid: string) => {
        clearEmbeddedSubWatchdog();
        embeddedSubPendingGuidRef.current = targetGuid;
        embeddedSubWatchdogRef.current = window.setTimeout(() => {
          embeddedSubWatchdogRef.current = null;
          if (subLoadSeqRef.current !== seq || embeddedSubPendingGuidRef.current !== targetGuid) return;
          embeddedSubPendingGuidRef.current = null;
          const allTracks = mgrRef.current?.snapshot().subtitleTracks ?? snap?.subtitleTracks ?? [];
          const extTracks = allTracks.filter(isTrackExternalText);
          const pickedExt = pickPreferredSubtitle(extTracks) ?? extTracks[0] ?? null;
          if (pickedExt) {
            console.warn("[subtitle] 内嵌字幕超时未出字，自动切换外挂字幕:", pickedExt.title || pickedExt.guid);
            showOsdText("内嵌字幕加载超时，已自动切换外挂字幕", 3200);
            void loadSubtitleTrack(pickedExt.guid, { auto: true });
            return;
          }
          console.warn("[subtitle] 内嵌字幕超时未出字且无可用外挂字幕，已停止加载:", targetGuid);
          activeSubRawRef.current = null;
          setActiveSubGuid(null);
          setSubLoadingGuid(null);
          if (mgrRef.current?.snapshot().currentBurnInSubGuid) {
            void mgrRef.current.switchBurnInSubtitle(null).catch(() => {});
          }
          showOsdText("内嵌字幕加载超时，请搜索在线字幕或加载外挂字幕", 3400);
        }, EMBEDDED_SUB_TIMEOUT_MS);
      };

      const enableServerEmbeddedSub = async (mode: "vtt" | "burnin", hint: string) => {
        activeSubRawRef.current = null;
        jassubRef.current?.clear();
        setTextCues([]);
        setActiveSubGuid(guid);
        setSubLoadingGuid(guid);
        if (!isAuto) showOsdText(`${hint}：${trackLabel}…`, 3200);
        try {
          await mgrRef.current?.switchBurnInSubtitle(guid, {
            mode,
            subtitleIndex: track?.index,
          });
          if (subLoadSeqRef.current !== seq) return false;
          setSubLoadingGuid(null);
          if (mode === "vtt") {
            // HLS WebVTT 分片轨道进入等待首句出字看门狗：若 12 秒内仍无任何字幕到达则自动切外挂或提示
            armEmbeddedFallbackWatchdog(guid);
          }
          if (!isAuto) {
            showOsdText(
              mode === "burnin" ? `位图字幕已启用：${trackLabel}` : `内嵌字幕已启用：${trackLabel}`,
            );
          }
          return true;
        } catch (subErr: any) {
          if (subLoadSeqRef.current !== seq) return false;
          console.warn("[subtitle] 服务端内嵌字幕加载失败:", subErr);
          clearEmbeddedSubWatchdog();
          const extTracks = (snap?.subtitleTracks ?? []).filter(isTrackExternalText);
          const pickedExt = pickPreferredSubtitle(extTracks) ?? extTracks[0] ?? null;
          if (pickedExt) {
            showOsdText("内嵌字幕不可用，已自动切换外挂字幕", 3000);
            void loadSubtitleTrack(pickedExt.guid, { auto: true });
            return false;
          }
          setActiveSubGuid(null);
          setSubLoadingGuid(null);
          if (!isAuto) showOsdText(`字幕加载失败：${subErr?.message ?? subErr}`, 3200);
          return false;
        }
      };

      // 字幕分流策略（对齐飞牛官方直连 + 本地/转码超时切外挂保护）：
      //   1. 网盘直连态内嵌字幕已在上方锁定提示「由于浏览器限制，无法使用内嵌字幕」；
      //   2. 外挂文本字幕（extra_file=1 / url）→ 直接拉 /subtitle/dl，全程保持原画/网盘直连零转码秒出；
      //   3. 非网盘直连（本地硬盘 / 转码态）内嵌位图字幕 → 服务端转码硬烧录；
      //   4. 非网盘直连内嵌文本字幕：转码态直走飞牛 HLS WebVTT；本机硬盘直连优先 localOnly 抽轨，失败回退 HLS VTT，
      //      且 12 秒超时未出字自动切换外挂字幕或提示在线搜索。
      if (isBitmap) {
        if (noTranscodeFallback) return;
        await enableServerEmbeddedSub("burnin", "正在加载位图字幕");
        return;
      }
      if (isEmbedded && (snap?.isCloudMedia || snap?.badge.state === "transcode")) {
        if (noTranscodeFallback) return;
        await enableServerEmbeddedSub("vtt", "正在加载内嵌字幕");
        return;
      }

      setActiveSubGuid(guid);
      setSubLoadingGuid(guid);
      if (!isAuto && !subCacheRef.current.has(guid)) {
        showOsdText(`正在加载字幕：${trackLabel}…`, 2500);
      }

      const ac = new AbortController();
      subAbortRef.current = ac;
      const fetchTimeoutMs = isEmbedded ? 15000 : isAuto ? 10000 : 30000;
      let timedOut = false;
      const timer = window.setTimeout(() => {
        timedOut = true;
        ac.abort();
      }, fetchTimeoutMs);

      try {
        let text = subCacheRef.current.get(guid);
        if (text === undefined) {
          let fetchUrl = subtitleProxyUrl(guid);
          if (isEmbedded) {
            const mediaGuid = snap?.mediaGuid || activeTarget.mediaGuid || "";
            if (!mediaGuid) {
              throw new Error("缺少 mediaGuid");
            }
            const embeddedTracks = (snap?.subtitleTracks ?? []).filter(
              (t) => !t.isExternal && !t.url,
            );
            const subOrder = Math.max(0, embeddedTracks.findIndex((t) => t.guid === guid));
            const startSec =
              mgrRef.current?.resolveResumeAwarePosition?.() ||
              mgrRef.current?.engineRef?.position ||
              mgrRef.current?.snapshot().positionSec ||
              0;
            fetchUrl = subtitleExtractUrl(guid, {
              mediaGuid,
              subIndex: typeof track?.index === "number" ? track.index : undefined,
              subOrder,
              codec: codecHint,
              startSec,
              localOnly: true,
            });
          }
          const res = await fetch(fetchUrl, {
            credentials: "include",
            signal: ac.signal,
          });
          if (!res.ok) {
            let errDetail = `HTTP ${res.status}`;
            try {
              const j = await res.json();
              if (j?.error) errDetail = String(j.error);
            } catch {
              /* ignore */
            }
            throw new Error(errDetail);
          }
          const isStreamingExtract =
            isEmbedded &&
            res.headers.get("X-Sub-Extract-Cache") === "STREAM" &&
            !!res.body;
          if (isStreamingExtract && res.body) {
            // 流式抽取（仅本机真实硬盘命中）：收到首批真实字幕立刻渲染，保留 15s 首句兜底超时防止死等
            window.clearTimeout(timer);
            let firstCueTimer: number | null = window.setTimeout(() => {
              timedOut = true;
              ac.abort();
            }, 15000);
            const clearFirstCueTimer = () => {
              if (firstCueTimer !== null) {
                window.clearTimeout(firstCueTimer);
                firstCueTimer = null;
              }
            };
            if (mgrRef.current?.snapshot().currentBurnInSubGuid) {
              void mgrRef.current.switchBurnInSubtitle(null).catch(() => {});
            }
            const reader = res.body.getReader();
            const decoder = new TextDecoder("utf-8");
            let acc = "";
            let lastFlushAt = 0;
            let firstShown = false;
            try {
              while (true) {
                const { done, value } = await reader.read();
                if (subLoadSeqRef.current !== seq) {
                  void reader.cancel();
                  return;
                }
                if (done) break;
                acc += decoder.decode(value, { stream: true });
                const now = performance.now();
                // 尚未出首句时不节流，彻底避免首块 WEBVTT 文件头吃掉 120ms 窗口把首批字幕憋在内存里
                if (acc.length > 0 && (!firstShown || now - lastFlushAt >= 120)) {
                  const { cues } = parseAnySubtitles(acc, codecHint);
                  if (cues.length > 0) {
                    lastFlushAt = now;
                    activeSubRawRef.current = { text: acc, formatHint: codecHint };
                    setTextCues(cues);
                    if (!firstShown) {
                      firstShown = true;
                      clearFirstCueTimer();
                      setSubLoadingGuid(null);
                      if (!isAuto) showOsdText(`字幕：${trackLabel}`);
                    }
                  }
                }
              }
              acc += decoder.decode();
            } finally {
              clearFirstCueTimer();
              reader.releaseLock();
            }
            text = acc;
            if (!text.trim()) {
              throw new Error("字幕内容为空");
            }
            const finalParsed = parseAnySubtitles(text, codecHint);
            if (finalParsed.cues.length === 0) {
              // 严禁把仅含 WEBVTT 文件头的空壳写入缓存，直接抛出交由 catch 走飞牛 HLS 兜底
              throw new Error("未抽取到有效字幕行");
            }
            activeSubRawRef.current = { text, formatHint: codecHint };
            setTextCues(finalParsed.cues);
            setSubLoadingGuid(null);
            if (!firstShown && !isAuto) showOsdText(`字幕：${trackLabel}`);
            if (subCacheRef.current.size >= 16) {
              const oldestKey = subCacheRef.current.keys().next().value;
              if (oldestKey) subCacheRef.current.delete(oldestKey);
            }
            subCacheRef.current.set(guid, text);
            return;
          } else {
            const buf = await res.arrayBuffer();
            text = decodeSubtitleBytes(buf);
            if (!text.trim()) {
              throw new Error("字幕内容为空");
            }
          }
          const precheck = parseAnySubtitles(text, codecHint);
          if (precheck.cues.length > 0) {
            if (subCacheRef.current.size >= 16) {
              const oldestKey = subCacheRef.current.keys().next().value;
              if (oldestKey) subCacheRef.current.delete(oldestKey);
            }
            subCacheRef.current.set(guid, text);
          }
        }
        if (subLoadSeqRef.current !== seq) return;

        // 切回前端独立渲染前，若此前启用了服务端内嵌字幕则自动退出（原画/STRM 可直连时恢复无损直连）
        if (mgrRef.current?.snapshot().currentBurnInSubGuid) {
          void mgrRef.current.switchBurnInSubtitle(null).catch(() => {});
        }

        activeSubRawRef.current = { text, formatHint: codecHint };
        const mounted = await mountSubtitleContent(text, codecHint, seq);
        if (subLoadSeqRef.current !== seq) return;
        setSubLoadingGuid(null);

        if (!mounted.ok) {
          if (isEmbedded && !noTranscodeFallback) {
            window.clearTimeout(timer);
            await enableServerEmbeddedSub("vtt", "正在加载内嵌字幕");
            return;
          }
          activeSubRawRef.current = null;
          setActiveSubGuid(null);
          if (!isAuto) showOsdText("字幕内容格式异常，未能解析出字幕行", 2800);
          return;
        }
        if (!isAuto) {
          showOsdText(`字幕：${trackLabel}`);
        }
      } catch (e: any) {
        if (subLoadSeqRef.current !== seq) return;
        if (isEmbedded && !noTranscodeFallback) {
          // 飞牛 /subtitle/dl 不支持直抽该内嵌字幕轨 → 自动降级走服务端转码 WebVTT（带 media.resetSubtitle 补调保证出字）
          window.clearTimeout(timer);
          if (subAbortRef.current === ac) subAbortRef.current = null;
          await enableServerEmbeddedSub("vtt", "正在加载内嵌字幕");
          return;
        }
        console.warn("[subtitle] 前端拉取外挂字幕失败:", e);
        activeSubRawRef.current = null;
        setSubLoadingGuid(null);
        setActiveSubGuid(null);
        if (!isAuto) {
          const reason = timedOut ? "请求超时" : String(e?.message || "加载失败");
          showOsdText(`字幕加载失败：${reason}`, 3200);
        }
      } finally {
        window.clearTimeout(timer);
        if (subAbortRef.current === ac) {
          subAbortRef.current = null;
        }
      }
    },
    [
      snap?.subtitleTracks,
      snap?.mediaGuid,
      snap?.isCloudMedia,
      snap?.badge.state,
      embeddedSubLocked,
      activeTarget.mediaGuid,
      mountSubtitleContent,
      disableNativeVideoTracks,
      clearEmbeddedSubWatchdog,
      restoreSubOffsetForTrack,
      showOsdText,
    ],
  );

  const handleNasSubtitleDownloaded = useCallback(
    (sub: NasDownloadedSubtitle) => {
      mgrRef.current?.appendExternalSubtitleTrack({
        guid: sub.guid,
        title: sub.title,
        language: sub.language,
        codec: sub.format,
        format: sub.format,
        isDefault: false,
        isExternal: true,
      });
      void loadSubtitleTrack(sub.guid);
    },
    [loadSubtitleTrack],
  );

  const handleBytesSubtitleDownloaded = useCallback(
    async (sub: BytesDownloadedSubtitle) => {
      const seq = ++subLoadSeqRef.current;
      try {
        const binStr = atob(sub.dataBase64);
        const bytes = new Uint8Array(binStr.length);
        for (let i = 0; i < binStr.length; i++) bytes[i] = binStr.charCodeAt(i);
        const text = decodeSubtitleBytes(bytes.buffer);
        if (subLoadSeqRef.current !== seq) return;
        if (mgrRef.current?.snapshot().currentBurnInSubGuid) {
          void mgrRef.current.switchBurnInSubtitle(null).catch(() => {});
        }
        clearEmbeddedSubWatchdog();
        setLocalSubName(sub.title);
        setActiveSubGuid("__local__");
        setSubLoadingGuid(null);
        restoreSubOffsetForTrack(`local:${sub.title}`);
        userTouchedSubRef.current = true;
        activeSubRawRef.current = { text, formatHint: sub.title };
        const mounted = await mountSubtitleContent(text, sub.title, seq);
        if (subLoadSeqRef.current !== seq) return;
        if (!mounted.ok) {
          showOsdText("字幕解析失败：未识别到有效字幕行", 2800);
          return;
        }
        showOsdText(`已加载字幕：${sub.title}`);
      } catch {
        if (subLoadSeqRef.current !== seq) return;
        showOsdText("字幕解码失败");
      }
    },
    [mountSubtitleContent, clearEmbeddedSubWatchdog, restoreSubOffsetForTrack, showOsdText],
  );

  const handleLocalSubtitleFile = useCallback(
    async (file: File) => {
      const seq = ++subLoadSeqRef.current;
      try {
        const buf = await file.arrayBuffer();
        const text = decodeSubtitleBytes(buf);
        if (subLoadSeqRef.current !== seq) return;
        if (mgrRef.current?.snapshot().currentBurnInSubGuid) {
          void mgrRef.current.switchBurnInSubtitle(null).catch(() => {});
        }
        clearEmbeddedSubWatchdog();
        setLocalSubName(file.name);
        setActiveSubGuid("__local__");
        setSubLoadingGuid(null);
        restoreSubOffsetForTrack(`local:${file.name}`);
        userTouchedSubRef.current = true;
        activeSubRawRef.current = { text, formatHint: file.name };
        const mounted = await mountSubtitleContent(text, file.name, seq);
        if (subLoadSeqRef.current !== seq) return;
        if (!mounted.ok) {
          showOsdText("本地字幕解析失败：未识别到有效字幕行", 2800);
          return;
        }
        showOsdText(`已加载字幕：${file.name}`);
      } catch {
        if (subLoadSeqRef.current !== seq) return;
        showOsdText("本地字幕解析失败");
      }
    },
    [mountSubtitleContent, clearEmbeddedSubWatchdog, restoreSubOffsetForTrack, showOsdText],
  );

  // 自动挂载首选字幕（简体中文 > 繁体中文 > 通用中文）：
  //   · 等待 videoEl 与起播完成（!booting）；
  //   · 外挂中文字幕（extra_file=1 / is_external=1 / url）：任何模式零转码秒开挂载；
  //   · 内嵌中文字幕：转码态直接走 media.resetSubtitle；直连态静默试探但不锁死，
  //     一旦回退或切换至转码态仍会自动补挂首选内嵌中文字幕。
  const autoSubMountedForRef = useRef("");
  useEffect(() => {
    if (booting || !videoEl || !snap) return;
    if (userTouchedSubRef.current) return;
    const tracks = snap.subtitleTracks ?? [];
    if (tracks.length === 0) return;
    const modeTag = snap.badge.state === "transcode" ? "tc" : "dr";
    const mountKey = `${activeTarget.guid}#${retryKey}#${modeTag}`;
    if (autoSubMountedForRef.current === mountKey) return;
    autoSubMountedForRef.current = mountKey;

    if (activeSubGuid && activeSubRawRef.current) return;

    const extTracks = tracks.filter(isTrackExternalText);
    const pickedExt = pickPreferredSubtitle(extTracks);
    if (pickedExt) {
      console.info("[subtitle] auto pick external:", pickedExt.title || pickedExt.language, pickedExt.guid);
      void loadSubtitleTrack(pickedExt.guid, { auto: true });
      return;
    }

    // 对齐飞牛官方网盘直连策略：直连态绝不自动挂载内嵌字幕（防止破坏直连流畅度或卡加载）
    if (embeddedSubLocked) return;

    const pickedAny = pickPreferredSubtitle(tracks);
    if (!pickedAny) return;
    if (snap.badge.state === "transcode") {
      console.info("[subtitle] auto pick embedded (transcode):", pickedAny.title || pickedAny.language, pickedAny.guid);
      void loadSubtitleTrack(pickedAny.guid, { auto: true });
    } else if (!pickedAny.isBitmap && !isBitmapSubtitleCodec(pickedAny.format || pickedAny.codec || "")) {
      console.info("[subtitle] auto pick embedded (direct->vtt):", pickedAny.title || pickedAny.language, pickedAny.guid);
      void loadSubtitleTrack(pickedAny.guid, { auto: true });
    }
  }, [booting, videoEl, snap?.subtitleTracks, snap?.badge.state, embeddedSubLocked, activeTarget.guid, retryKey, activeSubGuid, loadSubtitleTrack]);

  // 服务端降级关闭内嵌字幕时同步 UI 选中态（避免界面仍高亮失效字幕；前端已零转码直取渲染的不受影响）
  useEffect(() => {
    if (!snap || !activeSubGuid || activeSubGuid === "__local__") return;
    if (activeSubRawRef.current) return;
    const cur = snap.subtitleTracks.find((t) => t.guid === activeSubGuid);
    if (!cur) return;
    const isEmbeddedOrBitmap = !!cur.isBitmap || isBitmapSubtitleCodec(cur.format || cur.codec || "") || (!cur.isExternal && !cur.url);
    if (isEmbeddedOrBitmap && !subLoadingGuid && snap.currentServerSubMode === "none" && !snap.currentBurnInSubGuid) {
      setActiveSubGuid(null);
    }
  }, [snap?.currentServerSubMode, snap?.currentBurnInSubGuid, snap?.subtitleTracks, activeSubGuid, subLoadingGuid]);

  // 切换 ASS 渲染方式（自定义样式 vs ASS 原生特效）时即时热重挂当前字幕
  useEffect(() => {
    const raw = activeSubRawRef.current;
    if (!raw) return;
    if (detectSubtitleFormat(raw.text, raw.formatHint) !== "ass") return;
    void mountSubtitleContent(raw.text, raw.formatHint, subLoadSeqRef.current, subStyle.assMode);
  }, [subStyle.assMode, mountSubtitleContent]);

  useEffect(() => {
    jassubRef.current?.setTimeOffset(subOffsetSec);
  }, [subOffsetSec]);

  useEffect(() => {
    jassubRef.current?.setOpacity(subStyle.opacity);
  }, [subStyle.opacity]);

  // 接入浏览器 MediaSession API：支持键盘多媒体键、耳机暂停键与系统播放卡片联动
  useEffect(() => {
    const ms = typeof navigator !== "undefined" ? navigator.mediaSession : undefined;
    if (!ms) return;
    try {
      if (typeof MediaMetadata !== "undefined") {
        ms.metadata = new MediaMetadata({
          title: activeTarget.title || epMeta.showTitle || "AniBox",
          artist: epMeta.showTitle || activeTarget.tvTitle || "AniBox",
        });
      }
      ms.playbackState = playing ? "playing" : "paused";
      ms.setActionHandler("play", () => void mgrRef.current?.resume());
      ms.setActionHandler("pause", () => void mgrRef.current?.pause());
      ms.setActionHandler("seekbackward", (d) => {
        const step = d.seekOffset && d.seekOffset > 0 ? d.seekOffset : 10;
        const cur = mgrRef.current?.engineRef?.position ?? 0;
        void mgrRef.current?.seekAndReport(Math.max(0, cur - step));
      });
      ms.setActionHandler("seekforward", (d) => {
        const step = d.seekOffset && d.seekOffset > 0 ? d.seekOffset : 10;
        const cur = mgrRef.current?.engineRef?.position ?? 0;
        void mgrRef.current?.seekAndReport(cur + step);
      });
      ms.setActionHandler("seekto", (d) => {
        if (typeof d.seekTime === "number") {
          void mgrRef.current?.seekAndReport(d.seekTime);
        }
      });
    } catch {
      /* 部分浏览器未实现全部 MediaSession 动作，静默降级 */
    }
    return () => {
      try {
        ms.setActionHandler("play", null);
        ms.setActionHandler("pause", null);
        ms.setActionHandler("seekbackward", null);
        ms.setActionHandler("seekforward", null);
        ms.setActionHandler("seekto", null);
      } catch {
        /* ignore */
      }
    };
  }, [activeTarget.title, activeTarget.tvTitle, epMeta.showTitle, playing]);

  // 有效片头/片尾区间（手动 4 值优先于服务端 2 值）
  const effectiveIntro = useMemo(() => {
    if (skipState.introEnd > skipState.introStart) {
      return { start: skipState.introStart, end: skipState.introEnd };
    }
    if (serverSkip && serverSkip.skipStart > 0) {
      return { start: 0, end: serverSkip.skipStart };
    }
    return null;
  }, [skipState.introStart, skipState.introEnd, serverSkip]);

  const effectiveOutro = useMemo(() => {
    if (skipState.outroEnd > skipState.outroStart) {
      return { start: skipState.outroStart, end: skipState.outroEnd };
    }
    if (serverSkip && serverSkip.skipEnd > 0 && duration > serverSkip.skipEnd + 30) {
      return { start: duration - serverSkip.skipEnd, end: duration };
    }
    return null;
  }, [skipState.outroStart, skipState.outroEnd, serverSkip, duration]);

  // 自动跳过片头/片尾（每集一次）
  useEffect(() => {
    if (!skipState.enabled || !skipState.autoSkip || !duration || liveUrl) return;
    if (
      effectiveIntro &&
      !autoSkippedIntroRef.current &&
      pos >= Math.max(0.5, effectiveIntro.start) &&
      pos < effectiveIntro.end - 1
    ) {
      autoSkippedIntroRef.current = true;
      showOsdText(`已自动跳过片头至 ${formatShortTs(effectiveIntro.end)}`);
      void mgrRef.current?.seekAndReport(effectiveIntro.end);
    }
    if (
      effectiveOutro &&
      !autoSkippedOutroRef.current &&
      pos > 30 &&
      pos >= effectiveOutro.start &&
      pos < effectiveOutro.end - 1
    ) {
      autoSkippedOutroRef.current = true;
      if (nextEp && playlistLoop) {
        showOsdText("已自动跳过片尾，即将播放下一集");
        void switchToEpisode(nextEp);
      } else if (effectiveOutro.end < duration - 2) {
        showOsdText(`已自动跳过片尾至 ${formatShortTs(effectiveOutro.end)}`);
        void mgrRef.current?.seekAndReport(effectiveOutro.end);
      }
    }
  }, [pos, duration, liveUrl, skipState.enabled, skipState.autoSkip, effectiveIntro, effectiveOutro, nextEp, playlistLoop, showOsdText, switchToEpisode]);

  // 跳过浮标计算（严格按标记区间起点减去 leadSec 提前出现，移除旧窗口字段的误触发）
  const skipPrompt = useMemo<{ kind: "intro" | "outro"; label: string } | null>(() => {
    if (!skipState.enabled || !duration || liveUrl) return null;
    if (effectiveIntro) {
      const showAt = Math.max(0, effectiveIntro.start - skipState.leadSec);
      if (pos >= showAt && pos < effectiveIntro.end - 1) {
        return { kind: "intro", label: `跳过片头 → ${formatShortTs(effectiveIntro.end)}` };
      }
    }
    if (effectiveOutro) {
      const showAt = Math.max(0, effectiveOutro.start - skipState.leadSec);
      if (pos >= showAt && pos < effectiveOutro.end - 1) {
        return {
          kind: "outro",
          label: nextEp ? "跳过片尾 下一集" : `跳过片尾 → ${formatShortTs(effectiveOutro.end)}`,
        };
      }
    }
    return null;
  }, [skipState.enabled, skipState.leadSec, duration, liveUrl, effectiveIntro, effectiveOutro, pos, nextEp]);

  const handleTriggerSkip = useCallback(() => {
    if (!skipPrompt) return;
    if (skipPrompt.kind === "intro" && effectiveIntro) {
      void mgrRef.current?.seekAndReport(effectiveIntro.end);
      showOsdText(`已跳过片头至 ${formatShortTs(effectiveIntro.end)}`);
    } else if (skipPrompt.kind === "outro" && effectiveOutro) {
      if (nextEp && effectiveOutro.end >= duration - 3) {
        void switchToEpisode(nextEp);
      } else {
        void mgrRef.current?.seekAndReport(effectiveOutro.end);
        showOsdText(`已跳过片尾至 ${formatShortTs(effectiveOutro.end)}`);
      }
    }
  }, [skipPrompt, effectiveIntro, effectiveOutro, nextEp, duration, switchToEpisode, showOsdText]);

  // 跳过菜单动作（接入 platform/skip.ts 三源写回）
  const persistManualMarks = useCallback(
    (next: SkipManualState) => {
      if (!activeTarget.guid) return;
      if (next.introEnd <= next.introStart && next.outroEnd <= next.outroStart) return;
      void invoke("skip-manual:set", [
        {
          guid: activeTarget.guid,
          introStart: next.introStart,
          introEnd: next.introEnd,
          outroStart: next.outroStart,
          outroEnd: next.outroEnd,
          totalDuration: duration,
          scope: "episode",
        },
      ]).catch(() => {});
    },
    [activeTarget.guid, duration],
  );

  const handleUpdateSkipRange = useCallback(
    (patch: { introStart?: number; introEnd?: number; outroStart?: number; outroEnd?: number }) => {
      setSkipState((s) => {
        const next = { ...s, ...patch };
        persistManualMarks(next);
        return next;
      });
    },
    [persistManualMarks],
  );

  const handleSetSkipLead = useCallback((sec: number) => {
    setSkipState((s) => ({ ...s, leadSec: Math.max(0, Math.min(60, Math.round(sec))) }));
  }, []);

  const handleSetSkipManualDur = useCallback((sec: number) => {
    setSkipState((s) => ({ ...s, manualSkipDurSec: Math.max(5, Math.min(300, Math.round(sec))) }));
  }, []);

  const handleSkipAction = useCallback(
    (op: Parameters<typeof buildMpvMenu>[0]["onSkipAction"] extends (a: infer A, ...rest: any[]) => any ? A : never) => {
      const curPos = mgrRef.current?.engineRef?.position ?? pos;
      if (op === "toggle_enabled") {
        setSkipState((s) => {
          const next = !s.enabled;
          showOsdText(next ? "片头片尾跳过：开启" : "片头片尾跳过：关闭");
          return { ...s, enabled: next };
        });
      } else if (op === "toggle_auto") {
        setSkipState((s) => {
          const next = !s.autoSkip;
          showOsdText(next ? "自动跳过片头片尾：开启" : "自动跳过片头片尾：关闭");
          return { ...s, autoSkip: next };
        });
      } else if (op === "test_intro_end") {
        if (skipState.introEnd > 0) {
          setSkipState((s) => ({ ...s, preSeekPos: curPos }));
          void mgrRef.current?.seekAndReport(skipState.introEnd);
        }
      } else if (op === "test_outro_start") {
        if (skipState.outroStart > 0) {
          setSkipState((s) => ({ ...s, preSeekPos: curPos }));
          void mgrRef.current?.seekAndReport(skipState.outroStart);
        }
      } else if (op === "back_pre_seek") {
        if (skipState.preSeekPos !== null) {
          void mgrRef.current?.seekAndReport(skipState.preSeekPos);
          setSkipState((s) => ({ ...s, preSeekPos: null }));
        }
      } else if (op === "clear_marks") {
        setSkipState((s) => ({ ...s, introStart: 0, introEnd: 0, outroStart: 0, outroEnd: 0, preSeekPos: null }));
        setServerSkip(null);
        void invoke("skip-manual:clear", [{ guid: activeTarget.guid }]).catch(() => {});
        showOsdText("已清除全部片头片尾标记");
      }
    },
    [pos, skipState.introEnd, skipState.outroStart, skipState.preSeekPos, activeTarget.guid, showOsdText],
  );

  const toggleFullscreen = useCallback(() => {
    if (isMobilePlayer) {
      hoverMenu.closeMenu();
      landscape.toggleMobileLandscape();
      wakeOsd();
      return;
    }
    landscape.toggleDesktopFullscreen();
  }, [isMobilePlayer, hoverMenu, landscape, wakeOsd]);

  // 手机端横屏/全屏态点击顶栏返回：先退出横屏回竖屏，再次点击才离开播放页（桌面端仍直接返回）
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

  // 基础播控动作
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
      const cur = mgrRef.current?.engineRef?.position ?? pos;
      const dur = mgrRef.current?.engineRef?.duration ?? duration;
      const targetSec = dur > 0 ? Math.max(0, Math.min(dur, cur + delta)) : Math.max(0, cur + delta);
      void mgrRef.current?.seekAndReport(targetSec);
      flashSeekFeedback(delta, targetSec, dur);
    },
    [pos, duration, flashSeekFeedback],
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

  const handleCycleSub = useCallback(
    (dir: 1 | -1) => {
      const tracks = snap?.subtitleTracks ?? [];
      if (tracks.length === 0) {
        showOsdText("无字幕");
        return;
      }
      const usableTracks = embeddedSubLocked ? tracks.filter(isTrackExternalText) : tracks;
      if (usableTracks.length === 0) {
        showOsdText(EMBEDDED_SUB_LOCKED_TIP, 2800);
        return;
      }
      const ids: Array<string | null> = [null, ...usableTracks.map((t) => t.guid)];
      const curIdx = ids.indexOf(activeSubGuid);
      const nextIdx = (curIdx + dir + ids.length) % ids.length;
      void loadSubtitleTrack(ids[nextIdx]);
    },
    [snap?.subtitleTracks, embeddedSubLocked, activeSubGuid, loadSubtitleTrack, showOsdText],
  );

  const handleSelectAudio = useCallback(
    (audioGuid: string) => {
      if (audioSwitching || audioGuid === snap?.currentAudioGuid) return;
      setAudioSwitching(true);
      const picked = snap?.audioTracks.find((a) => a.guid === audioGuid);
      showOsdText(`切换音轨：${picked?.title || picked?.language || "默认"}`);
      void mgrRef.current
        ?.switchAudioTrack(audioGuid)
        .then(() => {
          flashFormatBadge();
        })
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
        mode === "force_sdr"
          ? "HDR 转 SDR 映射"
          : mode === "direct_hdr"
            ? "原片 HDR 直出"
            : "HDR 色彩自动";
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
    const cur = mgrRef.current?.engineRef?.position ?? pos;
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
  }, [abLoopA, abLoopB, pos, showOsdText]);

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
      a.download = `${(activeTarget.title || "screenshot").replace(/[\\/:*?"<>|]/g, "_")}_${Math.floor(pos)}s.png`;
      a.click();
      showOsdText("截图已保存");
    } catch {
      showOsdText("跨域流媒体限制无法直接导出截图");
    }
  }, [activeTarget.title, pos, showOsdText]);

  // 快捷键与 evafast 接线
  usePlayerHotkeys(
    {
      togglePlay: handleTogglePlay,
      seekRelative: handleSeekRelative,
      seekPercent: (pct) => {
        if (duration > 0) handleSeek(duration * pct);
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
      manualSkip: () => handleSeekRelative(skipState.manualSkipDurSec),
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
      cycleSub: () => handleCycleSub(1),
      stepSubOffset: (delta) => applyStepSubOffset(delta),
      stepSubScale: (delta) =>
        setSubStyle((cur) => {
          const next = Math.max(0.6, Math.min(2.0, Math.round((cur.fontScale + delta) * 100) / 100));
          showOsdText(`字幕字号：${Math.round(next * 100)}%`);
          return normalizeSubtitleStyle({ ...cur, fontScale: next });
        }),
      stepSubBottom: (delta) =>
        setSubStyle((cur) => {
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

  // 舞台单击播放暂停 / 双击全屏（防双击误切暂停）
  const clickTimerRef = useRef<number | null>(null);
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

  // 顶栏剧集标题（对齐 modernz.lua:5629-5633 media-title）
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

  const videoDisplayW = videoEl?.clientWidth ?? 0;
  const videoDisplayH = videoEl?.clientHeight ?? 0;

  // 飞牛内嵌文本字幕（HLS WebVTT 分片轨）：
  // 1) hls.js 模式优先走 useDirectHlsVtt 按需直拉 .vtt 分片（绕过 hls.js SubtitleStreamController ERR_ABORTED 卡死）；
  // 2) Safari 原生 HLS 无 SUBTITLE_TRACK_LOADED 时自动回退 useHlsVttSubtitle。
  const hlsVttEnabled = snap?.currentServerSubMode === "vtt" && !!activeSubGuid && !localSubName;
  const handleHlsSubSessionExpired = useCallback(() => {
    mgrRef.current?.engineRef?.refreshHlsSubtitleTrack?.();
  }, []);
  const directHlsVttCues = useDirectHlsVtt({
    video: videoEl,
    fragments: hlsVttFrags,
    enabled: hlsVttEnabled,
    offsetSec: subOffsetSec,
    revision: `${activeTarget.guid}:${activeSubGuid ?? ""}:${snap?.currentServerSubMode ?? "none"}`,
    onSessionExpired: handleHlsSubSessionExpired,
  });
  const hlsVttLines = useHlsVttSubtitle({
    video: videoEl,
    enabled: hlsVttEnabled && hlsVttFrags.length === 0,
    offsetSec: subOffsetSec,
    revision: `${activeTarget.guid}:${activeSubGuid ?? ""}:${snap?.currentServerSubMode ?? "none"}`,
  });
  const effectiveCues = textCues.length > 0 ? textCues : directHlsVttCues;

  // 内嵌 HLS VTT 一旦产出任何分片或真实字幕行，立刻解除 12 秒出字超时看门狗
  useEffect(() => {
    if (!embeddedSubPendingGuidRef.current) return;
    if (directHlsVttCues.length > 0 || hlsVttLines.length > 0 || textCues.length > 0) {
      clearEmbeddedSubWatchdog();
    }
  }, [directHlsVttCues.length, hlsVttLines.length, textCues.length, clearEmbeddedSubWatchdog]);

  // 当前菜单数据构建
  const menuData = useMemo(() => {
    if (!hoverMenu.menu) return null;
    return buildMpvMenu({
      kind: hoverMenu.menu.kind,
      arg: hoverMenu.menu.arg,
      title: topTitle,
      snap,
      playing,
      eofReached,
      pos,
      duration,
      bufferedEnd,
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
      activeSubGuid,
      subLoadingGuid,
      embeddedSubLocked,
      subOffsetSec,
      subFontScale: subStyle.fontScale,
      subBottomPct: subStyle.bottomPct,
      localSubName,
      chapters: [],
      episodes,
      seasons,
      activeSeasonGuid,
      seasonTitle,
      currentEpGuid,
      skipState,
      onTogglePlay: handleTogglePlay,
      onReplay: handleReplay,
      onToggleDanmaku: handleToggleDanmaku,
      onSelectSub: (guid) => void loadSubtitleTrack(guid),
      onOpenSubSearch: () => setSubSearchOpen(true),
      onPickLocalSub: () => localSubInputRef.current?.click(),
      onStepSubOffset: applyStepSubOffset,
      onStepSubScale: (delta) =>
        setSubStyle((cur) => {
          const next = delta === null ? 1 : Math.max(0.6, Math.min(2.0, Math.round((cur.fontScale + delta) * 100) / 100));
          showOsdText(`字幕字号：${Math.round(next * 100)}%`);
          return normalizeSubtitleStyle({ ...cur, fontScale: next });
        }),
      onStepSubBottom: (delta) =>
        setSubStyle((cur) => {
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
      onSkipAction: handleSkipAction,
      onToast: showOsdText,
    });
  }, [
    hoverMenu.menu,
    topTitle,
    snap,
    playing,
    eofReached,
    pos,
    duration,
    bufferedEnd,
    volume,
    muted,
    rate,
    videoDisplayW,
    videoDisplayH,
    fileLoop,
    fullscreen,
    dmOn,
    danmakuCtrl,
    activeSubGuid,
    subLoadingGuid,
    embeddedSubLocked,
    subOffsetSec,
    subStyle,
    localSubName,
    episodes,
    seasons,
    activeSeasonGuid,
    seasonTitle,
    currentEpGuid,
    skipState,
    handleTogglePlay,
    handleReplay,
    handleToggleDanmaku,
    loadSubtitleTrack,
    applyStepSubOffset,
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
    handleSkipAction,
    showOsdText,
  ]);

  const openMenuForButton = hoverMenu.openForButton;
  const handleMenuButtonEnter = useCallback(
    (btnId: MpvMenuButtonId, el: HTMLElement | null) => {
      openMenuForButton(btnId, el);
    },
    [openMenuForButton],
  );
  const handleMenuButtonClick = useCallback(
    (btnId: MpvMenuButtonId, el: HTMLElement | null) => {
      openMenuForButton(btnId, el, { toggle: true });
    },
    [openMenuForButton],
  );

  const curSubTrack = snap?.subtitleTracks.find((t) => t.guid === activeSubGuid);
  const curAudioTrack = snap?.audioTracks.find((a) => a.guid === snap?.currentAudioGuid);

  // 手机端专属触控手势（单击显隐 OSD、双击暂停/播放、长按 2× 倍速；桌面端 enabled=false 零介入）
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
      ? ({
          "--mpv-rot-w": `${rotatedDims.w}px`,
          "--mpv-rot-h": `${rotatedDims.h}px`,
        } as React.CSSProperties)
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
        // 视频空白区域滚轮调节音量 ±1%（对齐 input.conf:250-251）
        if (hoverMenu.menu) return;
        const target = e.target as HTMLElement | null;
        if (target?.closest(".mpv-bottom-wrap, .mpv-top-bar, .mpv-menu-popup")) return;
        handleVolumeChange(volume + (e.deltaY < 0 ? 0.01 : -0.01));
      }}
    >
      {/* 1. 纯净视频舞台 */}
      <div className="mpv-stage" ref={stageRef} />

      {/* 隐藏本地字幕文件选择器（字幕菜单「加载字幕文件…」） */}
      <input
        ref={localSubInputRef}
        type="file"
        accept=".ass,.ssa,.srt,.vtt,.txt"
        style={{ display: "none" }}
        onChange={(e) => {
          const file = e.target.files?.[0];
          e.target.value = "";
          if (file) void handleLocalSubtitleFile(file);
        }}
      />

      {/* 2. 文本/ASS/内嵌HLS分片 清晰字幕层（支持顶部/底部双区对齐、自定义样式与底栏动态抬升） */}
      <TextSubtitleOverlay
        cues={effectiveCues}
        liveLines={hlsVttLines}
        currentSec={pos}
        video={videoEl}
        offsetSec={subOffsetSec}
        style={subStyle}
        osdRaised={effectiveOsdVisible}
      />

      {/* 3. 弹幕画布层（设置面板统一走下方 MpvMenuPopup） */}
      {!liveUrl && (
        <DanmakuLayer
          stageRef={stageRef}
          guid={activeTarget.guid}
          enabled={dmOn}
          layoutKey={dmLayoutKey}
          mediaMeta={{
            title: epMeta.showTitle || activeTarget.tvTitle || activeTarget.title || "",
            ep: epMeta.epNo || 0,
            season: epMeta.seasonNo || 0,
            isMovie: !epMeta.epNo && episodes.length === 0,
          }}
          onControllerChange={setDanmakuCtrl}
        />
      )}

      {/* 4. mpv 辅助反馈层（seek-feedback / evafast / format_badge / show-text / 跳过 / 播完提示 / 加载与错误） */}
      <MpvOverlays
        seekFeedback={seekFeedback}
        fastForwardRate={fastForwardRate}
        osdMessage={osdMessage}
        formatBadges={formatBadges}
        showFormatBadges={formatBadgeVisible}
        skipPrompt={isMobilePlayer && screenLocked ? null : skipPrompt}
        onTriggerSkip={handleTriggerSkip}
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
        onUnmute={() => {
          mgrRef.current?.setMuted(false);
          setAutoplayMuted(false);
        }}
        onRetry={() => {
          setError("");
          setRetryKey((k) => k + 1);
        }}
        onBack={handleBack}
      />

      {/* 5. mpv 透明悬浮顶栏（glass_window_controls, skin=clear） */}
      <MpvTopBar
        visible={effectiveOsdVisible}
        title={topTitle}
        onBack={handleTopBack}
        onHoverChange={isMobilePlayer ? undefined : setHoverChrome}
      />

      {/* 5b. 手机端右侧防误触锁屏按钮（仅手机端渲染） */}
      {isMobilePlayer && !error && !hoverMenu.menu && (
        <MobileScreenLock
          locked={screenLocked}
          visible={screenLocked ? lockHintVisible : effectiveOsdVisible}
          onToggleLock={handleToggleScreenLock}
        />
      )}

      {/* 6. mpv 深色微透悬停/右键弹窗 */}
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
          subStyle={subStyle}
          subOffsetSec={subOffsetSec}
          subBurnInActive={snap?.currentServerSubMode === "burnin"}
          onPatchSubStyle={patchSubStyle}
          onResetSubStyle={resetSubStyle}
          onStepSubOffset={applyStepSubOffset}
          onPickLocalSub={() => localSubInputRef.current?.click()}
          skipPanelProps={{
            skipState,
            currentPos: pos,
            duration,
            hasServerSkip: !!(serverSkip && (serverSkip.skipStart > 0 || serverSkip.skipEnd > 0)),
            onToggleEnabled: () => handleSkipAction("toggle_enabled"),
            onToggleAuto: () => handleSkipAction("toggle_auto"),
            onUpdateRange: handleUpdateSkipRange,
            onSetLeadSec: handleSetSkipLead,
            onSetManualSkipDurSec: handleSetSkipManualDur,
            onTestIntroEnd: () => handleSkipAction("test_intro_end"),
            onTestOutroStart: () => handleSkipAction("test_outro_start"),
            onBackPreSeek: () => handleSkipAction("back_pre_seek"),
            onClearMarks: () => handleSkipAction("clear_marks"),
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

      {/* 7. 底栏（桌面端保持原 mpv 透明悬浮底栏，手机端切换专属紧凑底栏） */}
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
          introRange={effectiveIntro}
          outroRange={effectiveOutro}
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
          subLabel={curSubTrack?.title || curSubTrack?.language || (localSubName || "关闭")}
          audioLabel={curAudioTrack?.title || curAudioTrack?.language || "默认"}
          playlistPosText={epIndex >= 0 ? `[${epIndex + 1}/${episodes.length}]` : ""}
          abLoopA={abLoopA}
          abLoopB={abLoopB}
          introRange={effectiveIntro}
          outroRange={effectiveOutro}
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
          onCycleSub={handleCycleSub}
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
      {subSearchOpen && (
        <SubtitlePickerModal
          defaultQuery={activeTarget.tvTitle || activeTarget.title || ""}
          mediaGuid={snap?.mediaGuid || activeTarget.mediaGuid || ""}
          portalContainer={rootRef.current}
          onNasSubtitleDownloaded={handleNasSubtitleDownloaded}
          onSubtitleBytesDownloaded={(sub) => void handleBytesSubtitleDownloaded(sub)}
          onClose={() => setSubSearchOpen(false)}
        />
      )}
      </div>
    </div>
  );
}
