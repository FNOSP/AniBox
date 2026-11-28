// player/PlayerPage.tsx —— 网页播放器页面（计划书 §6.1 播放页 React UI，引擎无关）。
//
// 集成面：四态徽标（原生直连/转码/软解/直播 + 原因）、清晰度菜单（resetQuality 三分支）、
// 弹幕开关（DanmakuLayer）、skip（skip:fetch-and-fill）、下一集（episode/list 连播）、
// 进度双向同步（10s 自动 + 暂停/seek 即时 + 停止显式）、JASSUB 外挂字幕。
//
// 控件条为自研精简版（§7 简版控件语义；NOT IMPLEMENTED：ArtPlayer 壳替换自研条 ——
// 依赖已在 package.json，二期把本条换成 ArtPlayer UI，观感统一）。
import { useCallback, useEffect, useRef, useState } from "react";
import { invoke } from "../platform";
import { PlaybackManager, type PlaybackSnapshot } from "./PlaybackManager";
import { DanmakuLayer, DanmakuToggle } from "./danmaku/DanmakuLayer";
import { DanmakuService } from "./danmaku/DanmakuService";
import { attachJassub, type JassubHandle } from "./subtitles/JassubSubtitle";
import { getEpisodesData } from "../api/detailData";
import { emitLocal } from "../platform/events";
import type { PlayTarget } from "../types";

const RATES = [0.5, 0.75, 1, 1.25, 1.5, 2];

export function PlayerPage({
  target,
  onBack,
  reportErr,
  onOpenItem,
}: {
  target: PlayTarget;
  onBack: () => void;
  reportErr: (e: unknown, ctx?: string) => void;
  onOpenItem?: (it: any) => void;
}) {
  const stageRef = useRef<HTMLDivElement | null>(null);
  const mgrRef = useRef<PlaybackManager | null>(null);
  const jassubRef = useRef<JassubHandle | null>(null);
  const [snap, setSnap] = useState<PlaybackSnapshot | null>(null);
  const [playing, setPlaying] = useState(false);
  const [pos, setPos] = useState(0);
  const [duration, setDuration] = useState(0);
  const [volume, setVolume] = useState(1);
  const [rate, setRate] = useState(1);
  const [qualityMenu, setQualityMenu] = useState(false);
  const [rateMenu, setRateMenu] = useState(false);
  // 弹幕总开关：初始读 localStorage（DanmakuService 持久化）；点击即写（层内只跟随本 prop）
  const [dmOn, setDmOn] = useState(() => DanmakuService.loadEnabled());
  const toggleDm = () => {
    setDmOn((v) => {
      const next = !v;
      DanmakuService.saveEnabled(next);
      return next;
    });
  };
  const [skip, setSkip] = useState<{ skipStart: number; skipEnd: number; source: string } | null>(null);
  const [nextEp, setNextEp] = useState<any | null>(null);
  const [error, setError] = useState("");
  const [controlsVisible, setControlsVisible] = useState(true);
  const hideTimer = useRef<number | null>(null);

  // 起播（引擎挂载在 stage div；PlaybackManager 负责全部决策与会话）
  useEffect(() => {
    let dead = false;
    const stage = stageRef.current;
    if (!stage) return;
    const localKey = target.guid;
    const mgr = new PlaybackManager(localKey, {
      onSnapshot: (s) => !dead && setSnap(s),
      onError: (e) => {
        if (dead) return;
        setError(String(e.message ?? e));
        reportErr(e, "播放失败");
      },
    });
    mgrRef.current = mgr;
    void mgr
      .start(target, stage, {
        onTimeUpdate: (p, d) => {
          if (dead) return;
          setPos(p);
          setDuration(d);
          mgr.setCurrent(p, d);
          // skip 提示窗（起播段内显示）
        },
        onPlaying: () => !dead && setPlaying(true),
        onPause: () => !dead && setPlaying(false),
        onEnded: () => {
          if (dead) return;
          setPlaying(false);
          void mgr.stop();
          // 自动连播
          if (nextEpRef.current) {
            emitLocal("player-next-episode", { guid: nextEpRef.current.guid });
          }
        },
        onError: (e) => {
          if (dead) return;
          setError(String(e.message ?? e));
        },
      })
      .catch((e) => {
        if (!dead) reportErr(e, "起播失败");
      });

    // 换集进度记忆（桌面同语义：按剧集 key 存倍速/进度）
    return () => {
      dead = true;
      void mgr.stop();
      mgr.destroy();
      mgrRef.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [target.guid]);

  // skip 数据（skip:fetch-and-fill）
  useEffect(() => {
    let dead = false;
    invoke<any>("skip:fetch-and-fill", [{ guid: target.guid }])
      .then((r) => {
        if (dead) return;
        if (r?.filled) {
          setSkip({ skipStart: Number(r.skipStart) || 0, skipEnd: Number(r.skipEnd) || 0, source: String(r.source ?? "") });
        }
      })
      .catch(() => {});
    // 下一集（episode/list 同季下一集）
    void (async () => {
      try {
        const info = await invoke<any>("play_info", { guid: target.guid });
        const item = info?.data?.item ?? {};
        const parentGuid = String(item.parent_guid ?? "");
        if (parentGuid) {
          const eps = await getEpisodesData(parentGuid);
          const idx = eps.findIndex((e: any) => e?.guid === item.guid);
          const next = eps[idx + 1];
          if (next?.guid) setNextEp(next);
        }
      } catch {
        /* 连播数据拿不到就隐藏按钮 */
      }
    })();
    return () => {
      dead = true;
    };
  }, [target.guid]);

  const nextEpRef = useRef<any>(null);
  useEffect(() => {
    nextEpRef.current = nextEp;
  }, [nextEp]);

  // JASSUB 外挂字幕（选集/内嵌 ASS 时启用；NOT IMPLEMENTED：NAS 字体目录自动发现）
  useEffect(() => {
    const video = stageRef.current?.querySelector("video");
    if (!video || !snap?.subtitleTracks?.length) return;
    let dead = false;
    void attachJassub(video).then((h) => {
      if (dead || !h) return;
      jassubRef.current = h;
      const sub = snap.subtitleTracks.find((t) => t.isDefault) ?? snap.subtitleTracks[0];
      void h.setTrack(`/v/api/v1/subtitle/${encodeURIComponent(sub.guid)}`).catch(() => {});
    });
    return () => {
      dead = true;
      jassubRef.current?.detach();
      jassubRef.current = null;
    };
  }, [snap?.subtitleTracks]);

  // 控制条自动隐藏（2.5s）
  const bumpControls = useCallback(() => {
    setControlsVisible(true);
    if (hideTimer.current) window.clearTimeout(hideTimer.current);
    hideTimer.current = window.setTimeout(() => setControlsVisible(false), 2500);
  }, []);
  useEffect(() => {
    bumpControls();
    return () => {
      if (hideTimer.current) window.clearTimeout(hideTimer.current);
    };
  }, [bumpControls]);

  const engine = mgrRef.current?.engineRef ?? null;

  const togglePlay = () => {
    if (playing) void mgrRef.current?.pause();
    else void mgrRef.current?.resume();
    bumpControls();
  };

  const onSeek = (sec: number) => {
    void mgrRef.current?.seekAndReport(sec);
    bumpControls();
  };

  const setVol = (v: number) => {
    setVolume(v);
    engine?.setVolume(v);
  };

  const changeRate = (r: number) => {
    setRate(r);
    void mgrRef.current?.setRate(r);
    setRateMenu(false);
  };

  const changeQuality = (h: number) => {
    setQualityMenu(false);
    void mgrRef.current
      ?.switchTo(h)
      .catch((e) => reportErr(e, "切换清晰度失败"));
  };

  // skip：起播段内显示「跳过片头」按钮，点击 seek
  const skipIntroActive = !!skip && skip.skipStart > 0 && pos > 3 && pos < skip.skipStart + 15;
  // 片尾自动跳下一集
  useEffect(() => {
    if (!skip || !nextEp || !duration) return;
    if (skip.skipEnd > 0 && duration - pos <= skip.skipEnd + 2 && pos > 0) {
      void (async () => {
        await mgrRef.current?.stop();
        if (nextEp) onOpenItem?.({ guid: nextEp.guid, title: nextEp.title ?? "", type: "Episode" });
      })();
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [pos, duration]);

  const fmt = (s: number) => {
    if (!isFinite(s) || s <= 0) return "00:00";
    const m = Math.floor(s / 60);
    const sec = Math.floor(s % 60);
    return `${String(m).padStart(2, "0")}:${String(sec).padStart(2, "0")}`;
  };

  const badgeText =
    snap?.badge.state === "native"
      ? "原画直连"
      : snap?.badge.state === "transcode"
        ? `转码${snap.badge.reason ? `（${snap.badge.reason}）` : ""}`
        : snap?.badge.state === "wasm"
          ? `直连软解${snap.badge.reason ? `（${snap.badge.reason}）` : ""}`
          : "直播";

  return (
    <div className="player-page" onMouseMove={bumpControls} onClick={bumpControls}>
      <div className="player-stage-wrap">
        <div
          className="player-stage"
          ref={stageRef}
          onClick={() => {
            togglePlay();
            bumpControls();
          }}
        >
          {/* 引擎 video 元素由 PlaybackManager 挂进这里 */}
          {dmOn && (
            <DanmakuLayer
              stageRef={stageRef}
              enabled={dmOn}
              onToggleEnabled={toggleDm}
              getTime={() => {
                const e = mgrRef.current?.engineRef;
                return { position: e?.position ?? 0, duration: e?.duration ?? 0, paused: e?.paused ?? true };
              }}
              guid={target.guid}
              maxScreen={0}
            />
          )}
        </div>

        {error && <div className="player-error">{error}</div>}

        <button type="button" className="wp-back" onClick={onBack} title="返回">
          ‹
        </button>

        {skipIntroActive && (
          <button
            type="button"
            className="wp-skip-btn"
            onClick={() => onSeek((skip?.skipStart ?? 0) + 0.5)}
          >
            跳过片头
          </button>
        )}
        {nextEp && duration > 0 && duration - pos < 30 && duration - pos > 2 && (
          <button
            type="button"
            className="wp-skip-btn wp-next-btn"
            onClick={() => {
              void mgrRef.current?.stop();
              onOpenItem?.({ guid: nextEp.guid, title: nextEp.title ?? "", type: "Episode" });
            }}
          >
            下一集
          </button>
        )}

        <div className={`wp-controls${controlsVisible ? " visible" : ""}`}>
          <button type="button" className="wp-btn" onClick={togglePlay} title={playing ? "暂停" : "播放"}>
            {playing ? "❚❚" : "▶"}
          </button>
          <span className="wp-time">
            {fmt(pos)} / {fmt(duration)}
          </span>
          <input
            type="range"
            className="wp-seek"
            min={0}
            max={Math.max(1, duration)}
            step={0.5}
            value={pos}
            onChange={(e) => onSeek(Number(e.target.value))}
          />
          <span className="wp-badge">{badgeText}</span>

          <div className="wp-right">
            <button type="button" className="wp-btn" onClick={() => setRateMenu((v) => !v)} title="倍速">
              {rate}×
            </button>
            {rateMenu && (
              <div className="wp-menu">
                {RATES.map((r) => (
                  <button key={r} type="button" className={`wp-menu-item${rate === r ? " on" : ""}`} onClick={() => changeRate(r)}>
                    {r}×
                  </button>
                ))}
              </div>
            )}

            {(snap?.tiers.length ?? 0) > 1 && (
              <>
                <button type="button" className="wp-btn" onClick={() => setQualityMenu((v) => !v)} title="清晰度">
                  {(snap?.tiers.find((t) => t.height === snap?.currentHeight) ?? snap?.tiers[0])?.resolution ?? "原画"}
                </button>
                {qualityMenu && (
                  <div className="wp-menu">
                    <button
                      type="button"
                      className={`wp-menu-item${(snap?.currentHeight ?? 0) === 0 ? " on" : ""}`}
                      onClick={() => changeQuality(0)}
                    >
                      原画
                    </button>
                    {snap?.tiers.map((t) => (
                      <button
                        key={t.height}
                        type="button"
                        className={`wp-menu-item${snap?.currentHeight === t.height ? " on" : ""}`}
                        onClick={() => changeQuality(t.height)}
                      >
                        {t.resolution}
                      </button>
                    ))}
                  </div>
                )}
              </>
            )}

            <DanmakuToggle active={dmOn} onToggle={toggleDm} />

            <label className="wp-vol">
              <span>🔊</span>
              <input
                type="range"
                min={0}
                max={1}
                step={0.05}
                value={volume}
                onChange={(e) => setVol(Number(e.target.value))}
              />
            </label>
          </div>
        </div>
      </div>

      <div className="player-side">
        <h3>{target.tvTitle || target.title || "播放"}</h3>
        <div className="player-meta">
          {badgeText}
          {snap?.audioTracks?.length ? ` · ${snap.audioTracks.length} 音轨` : ""}
          {snap?.subtitleTracks?.length ? ` · ${snap.subtitleTracks.length} 字幕` : ""}
        </div>
        {snap?.subtitleTracks?.length ? (
          <div className="player-subs">
            {snap.subtitleTracks.map((t) => (
              <button
                key={t.guid}
                type="button"
                className="wp-menu-item"
                onClick={() => void jassubRef.current?.setTrack(`/v/api/v1/subtitle/${encodeURIComponent(t.guid)}`).catch(() => {})}
              >
                {t.title || t.language || t.guid.slice(0, 8)}
              </button>
            ))}
          </div>
        ) : null}
      </div>
    </div>
  );
}
