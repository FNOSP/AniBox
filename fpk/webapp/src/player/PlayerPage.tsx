// player/PlayerPage.tsx —— Emby 风格全屏影院网页播放器。
//
// 架构（高内聚模块化编排）：
//   · 底层引擎：HlsEngine (原生 <video> + hls.js) + PlaybackManager，彻底脱离第三方 UI 劫持；
//   · 顶部/底部 OSD：PlayerTopBar + PlayerBottomBar + PlayerSeekBar（3s 无操作自动隐藏 + 隐藏指针）；
//   · 统一弹层：PlayerMenus（音轨 / 字幕+样式 / Emby 多级设置）+ DanmakuLayer + EpisodePanel（支持切季）；
//   · 贴心增强：Stats for Nerds 统计浮窗、预计结束时间、跳过片头、UpNext 下一集倒计时卡片、全套快捷键。

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "../platform";
import { getEpisodesData, getSeasonsData } from "../api/detailData";
import { PlaybackManager, type PlaybackSnapshot } from "./PlaybackManager";
import { DanmakuLayer } from "./danmaku/DanmakuLayer";
import { DanmakuService } from "./danmaku/DanmakuService";
import { attachJassub, subtitleProxyUrl, type JassubHandle } from "./subtitles/JassubSubtitle";
import { isAssSubtitle, parseTextSubtitles, type SubtitleCue } from "./subtitles/subtitleParser";
import { TextSubtitleOverlay } from "./subtitles/TextSubtitleOverlay";
import { EpisodePanel, padEp, type EpisodeItem, type EpisodeView, type SeasonOption } from "./EpisodePanel";
import { PlayerTopBar } from "./components/PlayerTopBar";
import { PlayerBottomBar, type ActiveMenu } from "./components/PlayerBottomBar";
import { AudioTrackMenu, SettingsMenu, SubtitleMenu, type AspectMode } from "./components/PlayerMenus";
import { PlayerStatsOverlay } from "./components/PlayerStatsOverlay";
import { PlayerOsdHud, type HudToast } from "./components/PlayerOsdHud";
import { SkipIntroPill, UpNextCard } from "./components/UpNextCard";
import { useOsdVisibility } from "./hooks/useOsdVisibility";
import { usePlayerHotkeys } from "./hooks/usePlayerHotkeys";
import type { PlayTarget } from "../types";

const LS_AUTO_NEXT = "fntv:player-auto-next";
const LS_AUTO_SKIP = "fntv:player-auto-skip";
const LS_SUB_SCALE = "fntv:player-sub-scale";
const LS_SUB_BOTTOM = "fntv:player-sub-bottom";

function readBool(key: string, def: boolean): boolean {
  try {
    const v = localStorage.getItem(key);
    if (v === "1") return true;
    if (v === "0") return false;
  } catch {
    /* ignore */
  }
  return def;
}

function readNum(key: string, def: number, min: number, max: number): number {
  try {
    const v = Number(localStorage.getItem(key));
    if (Number.isFinite(v) && v >= min && v <= max) return v;
  } catch {
    /* ignore */
  }
  return def;
}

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
  onBack,
  reportErr,
}: {
  target: PlayTarget;
  liveUrl?: string;
  onBack: () => void;
  reportErr: (e: unknown, ctx?: string) => void;
  onOpenItem?: (it: any) => void;
}) {
  // 播放器内无缝切集：本地持当前播放目标，切集不再退回详情页
  const [activeTarget, setActiveTarget] = useState<PlayTarget>(initialTarget);
  useEffect(() => {
    setActiveTarget(initialTarget);
  }, [initialTarget.guid, initialTarget.title, initialTarget.tvTitle]);

  const rootRef = useRef<HTMLDivElement | null>(null);
  const stageRef = useRef<HTMLDivElement | null>(null);
  const mgrRef = useRef<PlaybackManager | null>(null);
  const jassubRef = useRef<JassubHandle | null>(null);

  // 播放实时状态
  const [snap, setSnap] = useState<PlaybackSnapshot | null>(null);
  const [playing, setPlaying] = useState(false);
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

  // 画面与播放偏好
  const [aspect, setAspect] = useState<AspectMode>("contain");
  const [autoPlayNext, setAutoPlayNext] = useState(() => readBool(LS_AUTO_NEXT, true));
  const [autoSkip, setAutoSkip] = useState(() => readBool(LS_AUTO_SKIP, false));
  const [statsOpen, setStatsOpen] = useState(false);
  const [fullscreen, setFullscreen] = useState(false);
  const [isFavorite, setIsFavorite] = useState<boolean | null>(null);
  const [audioSwitching, setAudioSwitching] = useState(false);

  // OSD 与弹层状态
  const [activeMenu, setActiveMenu] = useState<ActiveMenu>(null);
  const [epPanelOpen, setEpPanelOpen] = useState(false);
  const [scrubbing, setScrubbing] = useState(false);
  const [hoverChrome, setHoverChrome] = useState(false);
  const [hud, setHud] = useState<HudToast | null>(null);
  const hudTimerRef = useRef<number | null>(null);

  const showHud = useCallback((icon: HudToast["icon"], text: string) => {
    if (hudTimerRef.current !== null) window.clearTimeout(hudTimerRef.current);
    setHud({ id: Date.now(), icon, text });
    hudTimerRef.current = window.setTimeout(() => setHud(null), 950);
  }, []);

  // 弹幕状态
  const [dmOn, setDmOn] = useState(() => DanmakuService.loadEnabled());
  const toggleDm = useCallback(() => {
    setDmOn((v) => {
      const next = !v;
      DanmakuService.saveEnabled(next);
      showHud("info", next ? "弹幕已开启" : "弹幕已关闭");
      return next;
    });
  }, [showHud]);

  // 字幕双轨状态（ASS/SSA → JASSUB；SRT/VTT → TextSubtitleOverlay）
  const [activeSubGuid, setActiveSubGuid] = useState<string | null>(null);
  const [subLoading, setSubLoading] = useState(false);
  const [textCues, setTextCues] = useState<SubtitleCue[]>([]);
  const [subFontScale, setSubFontScale] = useState(() => readNum(LS_SUB_SCALE, 1, 0.7, 1.6));
  const [subBottomPct, setSubBottomPct] = useState(() => readNum(LS_SUB_BOTTOM, 7, 4, 28));
  const [subOffsetSec, setSubOffsetSec] = useState(0);

  // 选集 / 多季 / 上下集 / 跳过片头片尾
  const [seasons, setSeasons] = useState<SeasonOption[]>([]);
  const [activeSeasonGuid, setActiveSeasonGuid] = useState("");
  const [episodes, setEpisodes] = useState<EpisodeItem[]>([]);
  const [loadingSeason, setLoadingSeason] = useState(false);
  const [seasonTitle, setSeasonTitle] = useState("");
  const [currentEpGuid, setCurrentEpGuid] = useState("");
  const [epMeta, setEpMeta] = useState<{ epNo?: number; seasonNo?: number; epTitle?: string; showTitle?: string }>({});
  const [epView, setEpView] = useState<EpisodeView>(() => {
    try {
      return localStorage.getItem("fntv:ep-view") === "grid" ? "grid" : "list";
    } catch {
      return "list";
    }
  });
  const [skip, setSkip] = useState<{ skipStart: number; skipEnd: number; source: string } | null>(null);
  const [upNextDismissed, setUpNextDismissed] = useState(false);
  const autoSkippedIntroRef = useRef(false);
  const autoJumpedNextRef = useRef(false);

  // OSD 3 秒静止自动隐藏状态机
  const pinned = activeMenu !== null || epPanelOpen || scrubbing || hoverChrome || !!error;
  const { osdVisible, cursorHidden, wakeOsd } = useOsdVisibility({ playing, pinned });

  // 持久化偏好
  useEffect(() => {
    try {
      localStorage.setItem(LS_AUTO_NEXT, autoPlayNext ? "1" : "0");
    } catch { /* ignore */ }
  }, [autoPlayNext]);
  useEffect(() => {
    try {
      localStorage.setItem(LS_AUTO_SKIP, autoSkip ? "1" : "0");
    } catch { /* ignore */ }
  }, [autoSkip]);
  useEffect(() => {
    try {
      localStorage.setItem(LS_SUB_SCALE, String(subFontScale));
      localStorage.setItem(LS_SUB_BOTTOM, String(subBottomPct));
    } catch { /* ignore */ }
  }, [subFontScale, subBottomPct]);
  useEffect(() => {
    try {
      localStorage.setItem("fntv:ep-view", epView);
    } catch { /* ignore */ }
  }, [epView]);

  // 上下集计算
  const { prevEp, nextEp } = useMemo(() => {
    if (episodes.length === 0 || !currentEpGuid) return { prevEp: null, nextEp: null };
    const idx = episodes.findIndex((e) => e.guid === currentEpGuid);
    if (idx < 0) return { prevEp: null, nextEp: null };
    return {
      prevEp: idx > 0 ? episodes[idx - 1] : null,
      nextEp: idx + 1 < episodes.length ? episodes[idx + 1] : null,
    };
  }, [episodes, currentEpGuid]);
  const nextEpRef = useRef<EpisodeItem | null>(null);
  const autoPlayNextRef = useRef(autoPlayNext);
  useEffect(() => {
    nextEpRef.current = nextEp;
  }, [nextEp]);
  useEffect(() => {
    autoPlayNextRef.current = autoPlayNext;
  }, [autoPlayNext]);

  // 切集执行函数（不离开播放器）
  const switchToEpisode = useCallback(
    async (ep: EpisodeItem) => {
      setEpPanelOpen(false);
      setActiveMenu(null);
      setUpNextDismissed(false);
      autoSkippedIntroRef.current = false;
      autoJumpedNextRef.current = false;
      await mgrRef.current?.stop();
      setActiveTarget({
        guid: ep.guid,
        title: ep.title || `第 ${ep.episode_number ?? ""} 集`,
        tvTitle: epMeta.showTitle || activeTarget.tvTitle || activeTarget.title,
      });
    },
    [epMeta.showTitle, activeTarget.tvTitle, activeTarget.title],
  );

  // 起播超时保护（10 秒后给出重试入口）
  useEffect(() => {
    if (!booting) {
      setStalled(false);
      return;
    }
    const t = window.setTimeout(() => setStalled(true), 10000);
    return () => window.clearTimeout(t);
  }, [booting]);

  // 主起播生命周期
  useEffect(() => {
    let dead = false;
    setBooting(true);
    setBuffering(true);
    setStalled(false);
    setError("");
    setPos(0);
    setDuration(0);
    setBufferedEnd(0);
    setAutoplayMuted(false);
    setActiveSubGuid(null);
    setTextCues([]);
    setSubOffsetSec(0);
    setUpNextDismissed(false);
    autoSkippedIntroRef.current = false;
    autoJumpedNextRef.current = false;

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
        mgr.setCurrent(p, d);
      },
      onProgress: (endSec: number) => {
        if (!dead) setBufferedEnd(endSec);
      },
      onPlaying: () => {
        if (dead) return;
        setPlaying(true);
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
        setPlaying(false);
        setBuffering(false);
        if (nextEpRef.current && autoPlayNextRef.current && !autoJumpedNextRef.current) {
          autoJumpedNextRef.current = true;
          void switchToEpisode(nextEpRef.current);
        } else {
          void mgr.stop();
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
      void mgr.stop();
      mgr.destroy();
      mgrRef.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeTarget.guid, liveUrl, retryKey]);

  // 加载分集、多季、跳过片头片尾、收藏状态
  useEffect(() => {
    if (liveUrl) return;
    let dead = false;
    setSkip(null);
    setIsFavorite(null);

    invoke<any>("skip:fetch-and-fill", [{ guid: activeTarget.guid }])
      .then((r) => {
        if (!dead && r?.filled) {
          setSkip({
            skipStart: Number(r.skipStart) || 0,
            skipEnd: Number(r.skipEnd) || 0,
            source: String(r.source ?? ""),
          });
        }
      })
      .catch(() => {});

    invoke<any>("favorite_get", { guid: activeTarget.guid })
      .then((r) => {
        if (dead) return;
        const val = r?.is_favorite ?? r?.favorite ?? r?.data?.is_favorite;
        if (val !== undefined) setIsFavorite(Number(val) === 1 || val === true);
      })
      .catch(() => {});

    void (async () => {
      try {
        const info = await invoke<any>("play_info", { guid: activeTarget.guid });
        if (dead) return;
        const infoData = info?.data ?? info ?? {};
        const item = infoData?.item ?? {};
        const curGuid = String(item.guid ?? infoData?.item_guid ?? activeTarget.guid);
        setCurrentEpGuid(curGuid);

        const showTitle = String(
          item.tv_title || activeTarget.tvTitle || activeTarget.title || "",
        ).trim();
        const epTitle = String(item.title || activeTarget.title || "").trim();
        const epNo = Number(item.episode_number ?? 0) || undefined;
        const seasonNo = Number(item.season_number ?? 0) || undefined;
        setEpMeta({ epNo, seasonNo, epTitle, showTitle });

        const parentGuid = String(item.parent_guid ?? "");
        const seriesGuid = String(item.ancestor_guid ?? item.series_guid ?? "");

        if (seriesGuid) {
          getSeasonsData(seriesGuid)
            .then((ss) => {
              if (dead || !Array.isArray(ss)) return;
              const opts: SeasonOption[] = ss
                .filter((s: any) => s?.guid)
                .map((s: any, idx: number) => ({
                  guid: String(s.guid),
                  title: String(s.title || `第 ${s.season_number ?? idx + 1} 季`),
                  seasonNumber: Number(s.season_number ?? idx + 1) || undefined,
                }));
              setSeasons(opts);
            })
            .catch(() => {});
        }

        if (parentGuid) {
          setActiveSeasonGuid(parentGuid);
          const eps = await getEpisodesData(parentGuid);
          if (dead) return;
          setEpisodes(normalizeEpisodes(eps));
          const seasonName = String(eps?.[0]?.parent_title ?? "").trim();
          setSeasonTitle(
            seasonName
              ? showTitle && !seasonName.startsWith(showTitle)
                ? `${showTitle} ${seasonName}`
                : seasonName
              : showTitle || "选集",
          );
        }
      } catch {
        /* 电影或独立视频无季/集列表 */
      }
    })();

    return () => {
      dead = true;
    };
  }, [activeTarget.guid, activeTarget.title, activeTarget.tvTitle, liveUrl]);

  // 切换季列表
  const handleSelectSeason = useCallback(async (seasonGuid: string) => {
    setActiveSeasonGuid(seasonGuid);
    setLoadingSeason(true);
    try {
      const eps = await getEpisodesData(seasonGuid);
      setEpisodes(normalizeEpisodes(eps));
    } catch {
      /* ignore */
    } finally {
      setLoadingSeason(false);
    }
  }, []);

  // 字幕加载（智能分流 ASS/SSA → JASSUB；SRT/VTT → TextSubtitleOverlay）
  const loadSubtitleTrack = useCallback(
    async (guid: string | null) => {
      setActiveSubGuid(guid);
      if (!guid) {
        jassubRef.current?.clear();
        setTextCues([]);
        return;
      }
      const track = snap?.subtitleTracks.find((t) => t.guid === guid);
      setSubLoading(true);
      try {
        const res = await fetch(subtitleProxyUrl(guid), { credentials: "include" });
        if (!res.ok) throw new Error(`HTTP ${res.status}`);
        const text = await res.text();
        if (isAssSubtitle(text, track?.format || track?.codec)) {
          setTextCues([]);
          const video = mgrRef.current?.engineRef?.videoElement;
          if (video) {
            if (!jassubRef.current) {
              jassubRef.current = await attachJassub(video);
            }
            jassubRef.current?.setContent(text);
            jassubRef.current?.setTimeOffset(subOffsetSec);
          }
        } else {
          jassubRef.current?.clear();
          setTextCues(parseTextSubtitles(text));
        }
      } catch (e) {
        console.warn("[subtitle] 加载字幕失败:", e);
        showHud("info", "字幕加载失败");
        setActiveSubGuid(null);
      } finally {
        setSubLoading(false);
      }
    },
    [snap?.subtitleTracks, subOffsetSec, showHud],
  );

  // 自动挂载默认/首选外挂中文字幕（仅首载触发一次）
  const autoSubMountedForRef = useRef("");
  useEffect(() => {
    const tracks = snap?.subtitleTracks ?? [];
    if (tracks.length === 0) return;
    if (autoSubMountedForRef.current === activeTarget.guid) return;
    autoSubMountedForRef.current = activeTarget.guid;
    const picked =
      tracks.find((t) => t.isDefault) ??
      tracks.find((t) => /zh|chi|chs|cht|中|简|繁/i.test(`${t.language} ${t.title}`)) ??
      tracks[0];
    if (picked) {
      void loadSubtitleTrack(picked.guid);
    }
  }, [snap?.subtitleTracks, activeTarget.guid, loadSubtitleTrack]);

  // 字幕时间轴偏移同步到 JASSUB
  useEffect(() => {
    jassubRef.current?.setTimeOffset(subOffsetSec);
  }, [subOffsetSec]);

  // 画面比例实时同步到 video 元素
  useEffect(() => {
    const video = mgrRef.current?.engineRef?.videoElement;
    if (!video) return;
    video.dataset.aspect = aspect;
  }, [aspect, snap]);

  // 全屏状态监听
  useEffect(() => {
    const onFs = () => setFullscreen(!!document.fullscreenElement);
    document.addEventListener("fullscreenchange", onFs);
    return () => document.removeEventListener("fullscreenchange", onFs);
  }, []);

  const toggleFullscreen = useCallback(() => {
    const el = rootRef.current;
    if (!el) return;
    if (document.fullscreenElement) {
      void document.exitFullscreen().catch(() => {});
    } else {
      void el.requestFullscreen().catch(() => {});
    }
  }, []);

  const togglePip = useCallback(() => {
    const v = mgrRef.current?.engineRef?.videoElement;
    if (!v || !document.pictureInPictureEnabled) return;
    if (document.pictureInPictureElement) {
      void document.exitPictureInPicture().catch(() => {});
    } else {
      void v.requestPictureInPicture().catch(() => {});
    }
  }, []);

  // 自动跳过片头 / 片尾连播处理
  useEffect(() => {
    if (!skip || !duration || liveUrl) return;
    if (
      autoSkip &&
      !autoSkippedIntroRef.current &&
      skip.skipStart > 0 &&
      pos >= 2 &&
      pos < skip.skipStart - 1
    ) {
      autoSkippedIntroRef.current = true;
      showHud("forward", "已自动跳过片头");
      void mgrRef.current?.seekAndReport(skip.skipStart + 0.5);
    }
    if (
      autoSkip &&
      autoPlayNext &&
      nextEp &&
      !upNextDismissed &&
      !autoJumpedNextRef.current &&
      skip.skipEnd > 0 &&
      pos > 30 &&
      duration - pos <= skip.skipEnd + 1
    ) {
      autoJumpedNextRef.current = true;
      void switchToEpisode(nextEp);
    }
  }, [pos, duration, skip, autoSkip, autoPlayNext, nextEp, upNextDismissed, liveUrl, showHud, switchToEpisode]);

  // 控制动作回调
  const handleTogglePlay = useCallback(() => {
    const mgr = mgrRef.current;
    if (!mgr) return;
    const willPlay = mgr.engineRef?.paused ?? true;
    mgr.togglePlay();
    showHud(willPlay ? "play" : "pause", willPlay ? "播放" : "暂停");
    wakeOsd();
  }, [showHud, wakeOsd]);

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
      showHud(delta < 0 ? "back" : "forward", delta < 0 ? `快退 ${Math.abs(delta)} 秒` : `快进 ${delta} 秒`);
      wakeOsd();
    },
    [pos, duration, showHud, wakeOsd],
  );

  const handleVolumeChange = useCallback(
    (v: number) => {
      const clamped = Math.max(0, Math.min(1, v));
      mgrRef.current?.setVolume(clamped);
      showHud(clamped <= 0.001 ? "mute" : "volume", `音量 ${Math.round(clamped * 100)}%`);
      wakeOsd();
    },
    [showHud, wakeOsd],
  );

  const handleToggleMute = useCallback(() => {
    const next = !muted;
    mgrRef.current?.setMuted(next);
    showHud(next ? "mute" : "volume", next ? "已静音" : `音量 ${Math.round(volume * 100)}%`);
    wakeOsd();
  }, [muted, volume, showHud, wakeOsd]);

  const handleSelectQuality = useCallback(
    (height: number) => {
      showHud("info", height === 0 ? "正在切换至原画" : `正在切换至 ${height}p`);
      void mgrRef.current
        ?.switchTo(height)
        .then(() => showHud("info", height === 0 ? "已切换至原画" : `已切换至 ${height}p`))
        .catch((e) => reportErr(e, "切换清晰度失败"));
    },
    [reportErr, showHud],
  );

  const handleSelectAudio = useCallback(
    (audioGuid: string) => {
      setAudioSwitching(true);
      setActiveMenu(null);
      showHud("info", "正在切换音轨…");
      void mgrRef.current
        ?.switchAudioTrack(audioGuid)
        .then(() => showHud("info", "音轨已切换"))
        .catch((e) => reportErr(e, "切换音轨失败"))
        .finally(() => setAudioSwitching(false));
    },
    [reportErr, showHud],
  );

  const handleSelectRate = useCallback(
    (r: number) => {
      void mgrRef.current?.setRate(r);
      showHud("info", r === 1 ? "正常速度" : `${r}x 倍速`);
    },
    [showHud],
  );

  const handleToggleFavorite = useCallback(async () => {
    if (isFavorite === null) return;
    const next = !isFavorite;
    setIsFavorite(next);
    try {
      await invoke("favorite_toggle", { guid: activeTarget.guid, favorite: next ? 1 : 0 });
      window.dispatchEvent(new CustomEvent("anibox-favorites-changed"));
      showHud("info", next ? "已加入收藏" : "已取消收藏");
    } catch {
      setIsFavorite(!next);
    }
  }, [isFavorite, activeTarget.guid, showHud]);

  const handleEscape = useCallback(() => {
    if (activeMenu !== null) {
      setActiveMenu(null);
      return;
    }
    if (epPanelOpen) {
      setEpPanelOpen(false);
      return;
    }
    if (statsOpen) {
      setStatsOpen(false);
      return;
    }
    if (document.fullscreenElement) {
      void document.exitFullscreen().catch(() => {});
      return;
    }
    onBack();
  }, [activeMenu, epPanelOpen, statsOpen, onBack]);

  // 快捷键绑定
  usePlayerHotkeys(
    useMemo(
      () => ({
        onTogglePlay: handleTogglePlay,
        onSeekRelative: handleSeekRelative,
        onSeekPercent: (ratio) => {
          if (duration > 0) handleSeek(ratio * duration);
        },
        onVolumeDelta: (d) => handleVolumeChange((muted ? 0 : volume) + d),
        onToggleMute: handleToggleMute,
        onToggleFullscreen: toggleFullscreen,
        onToggleSubtitleMenu: () => {
          setEpPanelOpen(false);
          setActiveMenu((m) => (m === "subtitle" ? null : "subtitle"));
        },
        onToggleDanmaku: toggleDm,
        onToggleStats: () => setStatsOpen((s) => !s),
        onNextEpisode: nextEp ? () => void switchToEpisode(nextEp) : undefined,
        onPrevEpisode: prevEp ? () => void switchToEpisode(prevEp) : undefined,
        onEscape: handleEscape,
      }),
      [
        handleTogglePlay,
        handleSeekRelative,
        handleSeek,
        duration,
        handleVolumeChange,
        muted,
        volume,
        handleToggleMute,
        toggleFullscreen,
        toggleDm,
        nextEp,
        prevEp,
        switchToEpisode,
        handleEscape,
      ],
    ),
  );

  // 单击画面播放/暂停，双击全屏（带 220ms 消抖防误触发）
  const clickTimerRef = useRef<number | null>(null);
  const handleStageClick = () => {
    wakeOsd();
    if (activeMenu !== null || epPanelOpen) {
      setActiveMenu(null);
      setEpPanelOpen(false);
      return;
    }
    if (clickTimerRef.current !== null) {
      window.clearTimeout(clickTimerRef.current);
      clickTimerRef.current = null;
      toggleFullscreen();
      return;
    }
    clickTimerRef.current = window.setTimeout(() => {
      clickTimerRef.current = null;
      handleTogglePlay();
    }, 220);
  };

  // 滚轮在画面上调节音量（无弹窗打开时）
  const handleStageWheel = (e: React.WheelEvent) => {
    if (activeMenu !== null || epPanelOpen) return;
    if (Math.abs(e.deltaY) < 4) return;
    const step = e.deltaY < 0 ? 0.05 : -0.05;
    handleVolumeChange((muted ? 0 : volume) + step);
  };

  // 顶栏标题组装（无中点分隔符）
  const primaryTitle = epMeta.showTitle || activeTarget.tvTitle || activeTarget.title || "播放";
  const secondaryTitle = useMemo(() => {
    if (liveUrl) return "直播频道";
    const parts: string[] = [];
    if (epMeta.seasonNo) parts.push(`第 ${epMeta.seasonNo} 季`);
    if (epMeta.epNo) parts.push(`第 ${padEp(epMeta.epNo)} 集`);
    if (epMeta.epTitle && epMeta.epTitle !== primaryTitle) parts.push(epMeta.epTitle);
    return parts.join("  ");
  }, [liveUrl, epMeta, primaryTitle]);

  const badgeText = error
    ? "播放异常"
    : !snap
      ? stalled
        ? "连接较慢"
        : "正在连接"
      : snap.badge.state === "native"
        ? "原画直连"
        : snap.badge.state === "transcode"
          ? snap.currentHeight > 0
            ? `转码 ${snap.currentHeight}p`
            : "转码播放"
          : snap.badge.state === "wasm"
            ? "软解直连"
            : "直播";

  const showSkipIntro =
    !liveUrl && !!skip && skip.skipStart > 0 && pos > 2 && pos < skip.skipStart + 12;

  const upNextThreshold = skip && skip.skipEnd > 5 ? skip.skipEnd : 25;
  const remainSec = duration > 0 ? Math.max(0, duration - pos) : 0;
  const showUpNext =
    !liveUrl &&
    !!nextEp &&
    !upNextDismissed &&
    duration > 60 &&
    pos > 20 &&
    remainSec > 0 &&
    remainSec <= upNextThreshold;

  const canPip =
    typeof document !== "undefined" && !!document.pictureInPictureEnabled && !liveUrl;

  const eng = mgrRef.current?.engineRef;
  const dropStats = eng?.getDroppedFrames?.() ?? { dropped: 0, total: 0 };

  return (
    <div
      ref={rootRef}
      className={`emby-player${cursorHidden ? " cursor-hidden" : ""}${fullscreen ? " is-fullscreen" : ""}`}
      onMouseMove={wakeOsd}
      onTouchStart={wakeOsd}
      onClick={handleStageClick}
      onWheel={handleStageWheel}
    >
      {/* 视频画布宿主 */}
      <div className="emby-stage" ref={stageRef} />

      {/* SRT / WebVTT 影院字幕层 */}
      <TextSubtitleOverlay
        cues={textCues}
        positionSec={pos}
        offsetSec={subOffsetSec}
        fontScale={subFontScale}
        bottomPct={subBottomPct}
        osdVisible={osdVisible}
      />

      {/* 弹幕画布与统一深色弹幕面板 */}
      {!liveUrl && (
        <DanmakuLayer
          stageRef={stageRef}
          enabled={dmOn}
          onToggleEnabled={toggleDm}
          panelOpen={activeMenu === "danmaku"}
          onPanelClose={() => setActiveMenu(null)}
          getTime={() => ({
            position: mgrRef.current?.engineRef?.position ?? 0,
            duration: mgrRef.current?.engineRef?.duration ?? 0,
            paused: mgrRef.current?.engineRef?.paused ?? true,
          })}
          guid={activeTarget.guid}
          maxScreen={0}
        />
      )}

      {/* Emby 媒体统计浮窗 */}
      {statsOpen && (
        <PlayerStatsOverlay
          snapshot={snap}
          renderWidth={eng?.videoWidth ?? 0}
          renderHeight={eng?.videoHeight ?? 0}
          bufferedAheadSec={Math.max(0, bufferedEnd - pos)}
          rate={rate}
          droppedFrames={dropStats.dropped}
          totalFrames={dropStats.total}
          onClose={() => setStatsOpen(false)}
        />
      )}

      {/* 中央状态反馈 / 加载环 / 静音解锁 / 错误重试 */}
      <PlayerOsdHud
        hud={hud}
        loading={booting || buffering}
        stalled={booting && stalled}
        error={error}
        autoplayMuted={autoplayMuted}
        onUnmuteAutoplay={() => {
          mgrRef.current?.setMuted(false);
          setAutoplayMuted(false);
          showHud("volume", "已恢复声音");
        }}
        onRetry={() => {
          setSnap(null);
          setError("");
          setRetryKey((k) => k + 1);
        }}
      />

      {/* 顶部 Emby OSD */}
      <PlayerTopBar
        visible={osdVisible}
        primaryTitle={primaryTitle}
        secondaryTitle={secondaryTitle}
        badgeText={badgeText}
        statsOpen={statsOpen}
        isFavorite={liveUrl ? null : isFavorite}
        hasEpisodes={episodes.length > 0}
        episodesOpen={epPanelOpen}
        onBack={() => {
          if (document.fullscreenElement) {
            void document.exitFullscreen().catch(() => {});
          }
          onBack();
        }}
        onToggleStats={() => setStatsOpen((v) => !v)}
        onToggleFavorite={liveUrl ? undefined : () => void handleToggleFavorite()}
        onToggleEpisodes={() => {
          setActiveMenu(null);
          setEpPanelOpen((v) => !v);
        }}
        onHoverChange={setHoverChrome}
      />

      {/* 跳过片头 / 下一集卡片 */}
      <SkipIntroPill
        visible={showSkipIntro}
        onSkip={() => {
          showHud("forward", "已跳过片头");
          void mgrRef.current?.seekAndReport((skip?.skipStart ?? 0) + 0.5);
        }}
      />
      {showUpNext && nextEp && (
        <UpNextCard
          nextEpisode={nextEp}
          countdownSec={autoPlayNext ? remainSec : 0}
          totalSec={upNextThreshold}
          onPlayNow={() => void switchToEpisode(nextEp)}
          onDismiss={() => setUpNextDismissed(true)}
        />
      )}

      {/* 音轨 / 字幕 / 设置弹出菜单 */}
      {activeMenu === "audio" && (
        <AudioTrackMenu
          tracks={snap?.audioTracks ?? []}
          currentGuid={snap?.currentAudioGuid ?? ""}
          switching={audioSwitching}
          onSelect={handleSelectAudio}
          onClose={() => setActiveMenu(null)}
        />
      )}
      {activeMenu === "subtitle" && (
        <SubtitleMenu
          tracks={snap?.subtitleTracks ?? []}
          activeGuid={activeSubGuid}
          loading={subLoading}
          fontScale={subFontScale}
          bottomPct={subBottomPct}
          offsetSec={subOffsetSec}
          onSelect={(g) => void loadSubtitleTrack(g)}
          onFontScaleChange={setSubFontScale}
          onBottomPctChange={setSubBottomPct}
          onOffsetChange={setSubOffsetSec}
          onClose={() => setActiveMenu(null)}
        />
      )}
      {activeMenu === "settings" && (
        <SettingsMenu
          tiers={snap?.tiers ?? []}
          currentHeight={snap?.currentHeight ?? 0}
          rate={rate}
          aspect={aspect}
          autoPlayNext={autoPlayNext}
          autoSkip={autoSkip}
          statsOpen={statsOpen}
          isLive={!!liveUrl || !!snap?.isLive}
          onSelectQuality={handleSelectQuality}
          onSelectRate={handleSelectRate}
          onSelectAspect={setAspect}
          onToggleAutoPlayNext={() => setAutoPlayNext((v) => !v)}
          onToggleAutoSkip={() => setAutoSkip((v) => !v)}
          onToggleStats={() => setStatsOpen((v) => !v)}
          onClose={() => setActiveMenu(null)}
        />
      )}

      {/* 右侧 Emby 选集抽屉 */}
      {epPanelOpen && episodes.length > 0 && (
        <EpisodePanel
          title={seasonTitle || primaryTitle}
          seasons={seasons}
          activeSeasonGuid={activeSeasonGuid}
          episodes={episodes}
          loadingSeason={loadingSeason}
          currentGuid={currentEpGuid}
          view={epView}
          onViewChange={setEpView}
          onSelectSeason={(g) => void handleSelectSeason(g)}
          onPick={(ep) => {
            if (ep.guid === currentEpGuid) {
              setEpPanelOpen(false);
              return;
            }
            void switchToEpisode(ep);
          }}
          onClose={() => setEpPanelOpen(false)}
        />
      )}

      {/* 底部 Emby OSD 控制台 */}
      <PlayerBottomBar
        visible={osdVisible}
        playing={playing}
        position={pos}
        duration={duration}
        bufferedEnd={bufferedEnd}
        volume={volume}
        muted={muted}
        rate={rate}
        isLive={!!liveUrl || !!snap?.isLive}
        fullscreen={fullscreen}
        canPip={canPip}
        hasPrev={!!prevEp}
        hasNext={!!nextEp}
        hasAudioMenu={(snap?.audioTracks?.length ?? 0) > 0}
        hasSubtitles={(snap?.subtitleTracks?.length ?? 0) > 0}
        subtitleActive={activeSubGuid !== null}
        danmakuOn={dmOn}
        hasEpisodes={episodes.length > 0}
        episodesOpen={epPanelOpen}
        activeMenu={activeMenu}
        skipRange={skip}
        onTogglePlay={handleTogglePlay}
        onSeek={handleSeek}
        onSeekRelative={handleSeekRelative}
        onPrevEpisode={prevEp ? () => void switchToEpisode(prevEp) : undefined}
        onNextEpisode={nextEp ? () => void switchToEpisode(nextEp) : undefined}
        onVolumeChange={handleVolumeChange}
        onToggleMute={handleToggleMute}
        onToggleMenu={(m) => {
          setEpPanelOpen(false);
          setActiveMenu((cur) => (cur === m ? null : m));
        }}
        onToggleEpisodes={() => {
          setActiveMenu(null);
          setEpPanelOpen((v) => !v);
        }}
        onTogglePip={togglePip}
        onToggleFullscreen={toggleFullscreen}
        onScrubbingChange={setScrubbing}
        onHoverChange={setHoverChrome}
      />
    </div>
  );
}
