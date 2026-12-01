// player/PlayerPage.tsx —— 网页播放器页面（1.5.4 用户要求「播放器换掉」）：
// ArtPlayer 专业控件壳（全屏/mini 进度条/画中画/设置/倍速/热键）+ 业务按钮挂 art.controls。
//
// 集成面：四态徽标（原生直连/转码/软解/直播 + 原因）、清晰度菜单（resetQuality 三分支）、
// 弹幕开关（DanmakuLayer 挂 ArtPlayer 容器）、skip（skip:fetch-and-fill）、
// 下一集（episode/list 连播）、进度双向同步（10s 自动 + 事件即时 + 停止显式）、JASSUB 字幕。
import { useCallback, useEffect, useRef, useState } from "react";
import type Artplayer from "artplayer";
import { invoke } from "../platform";
import { PlaybackManager, type PlaybackSnapshot } from "./PlaybackManager";
import { DanmakuLayer } from "./danmaku/DanmakuLayer";
import { DanmakuService } from "./danmaku/DanmakuService";
import { attachJassub, type JassubHandle } from "./subtitles/JassubSubtitle";
import { getEpisodesData } from "../api/detailData";
import { emitLocal } from "../platform/events";
import type { PlayTarget } from "../types";

export function PlayerPage({
  target,
  liveUrl,
  onBack,
  reportErr,
  onOpenItem,
}: {
  target: PlayTarget;
  /** [lc-2540] IPTV 直播直链（platform iptv_play 改派）：非空时走 startLive 不走飞牛会话 */
  liveUrl?: string;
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
  const [dmOn, setDmOn] = useState(() => DanmakuService.loadEnabled());
  const [skip, setSkip] = useState<{ skipStart: number; skipEnd: number; source: string } | null>(null);
  const [nextEp, setNextEp] = useState<any | null>(null);
  const [error, setError] = useState("");
  const nextEpRef = useRef<any>(null);
  useEffect(() => {
    nextEpRef.current = nextEp;
  }, [nextEp]);

  // 弹幕开关（PlayerPage 持源，层内跟随 prop；持久化在此处）
  const toggleDm = useCallback(() => {
    setDmOn((v) => {
      const next = !v;
      DanmakuService.saveEnabled(next);
      return next;
    });
  }, []);

  // snapshot 引用（ArtPlayer 控件回调里取最新值）
  const snapRef = useRef<PlaybackSnapshot | null>(null);
  useEffect(() => {
    snapRef.current = snap;
  }, [snap]);

  // 起播（引擎挂载在 stage div；PlaybackManager 负责全部决策与会话）
  useEffect(() => {
    let dead = false;
    const stage = stageRef.current;
    if (!stage) return;
    const mgr = new PlaybackManager(target.guid, {
      onSnapshot: (s) => !dead && setSnap(s),
      /* [lc-2579] 引擎真正就绪（含 wasm→转码回退成功）时清掉之前的探测期错误。
         WasmEngine 未实现时会先 onError 再抛，回退转码成功后那条错误若不清，
         画面在播、底下却常驻「NOT IMPLEMENTED：libmedia 直连软解…」。 */
      onEngineReady: () => {
        if (!dead) setError("");
      },
      onError: (e) => {
        if (dead) return;
        setError(String(e.message ?? e));
        reportErr(e, "播放失败");
      },
    });
    mgrRef.current = mgr;
    if (liveUrl) {
      // [lc-2540] IPTV 直播（hls.js；不经飞牛会话、不记进度）
      void mgr
        .startLive(liveUrl, stage, {
          onTimeUpdate: (p, d) => {
            if (dead) return;
            setPos(p);
            setDuration(d);
            mgr.setCurrent(p, d);
          },
          onPlaying: () => !dead && setPlaying(true),
          onPause: () => !dead && setPlaying(false),
          onEnded: () => {
            if (dead) return;
            setPlaying(false);
          },
          onError: (e) => {
            if (dead) return;
            setError(String(e.message ?? e));
          },
        }, `iptv:${liveUrl}`)
        .catch((e) => {
          if (!dead) reportErr(e, "直播起播失败");
        });
    } else {
    void mgr
      .start(target, stage, {
        onTimeUpdate: (p, d) => {
          if (dead) return;
          setPos(p);
          setDuration(d);
          mgr.setCurrent(p, d);
        },
        onPlaying: () => !dead && setPlaying(true),
        onPause: () => !dead && setPlaying(false),
        onEnded: () => {
          if (dead) return;
          setPlaying(false);
          void mgr.stop();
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
    }

    return () => {
      dead = true;
      void mgr.stop();
      mgr.destroy();
      mgrRef.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [target.guid]);

  // ArtPlayer 业务控件：清晰度菜单（引擎就绪后挂）
  useEffect(() => {
    const eng = mgrRef.current?.engineRef as any;
    const art = eng?.artRef;
    if (!art) return;
    let qMenu: HTMLElement | null = null;
    const closeMenu = (e: Event) => {
      if (qMenu && !(e.target as HTMLElement)?.closest?.(".art-quality-menu")) {
        qMenu.remove();
        qMenu = null;
      }
    };
    document.addEventListener("click", closeMenu, true);
    // 挂钮（重挂时先清）
    try {
      art.controls.remove("quality");
    } catch {
      /* 首次无该控件 */
    }
    let qBtn: HTMLElement | null = null;
    art.controls.add({
      name: "quality",
      index: 5,
      position: "right",
      html: "清晰度",
      click: () => {},
      mounted: (el: HTMLElement) => {
        qBtn = el;
        el.classList.add("art-quality-btn");
        el.onclick = (e) => {
          e.stopPropagation();
          if (qMenu) {
            qMenu.remove();
            qMenu = null;
            return;
          }
          const s = snapRef.current;
          const menu = document.createElement("div");
          menu.className = "art-quality-menu";
          const mk = (label: string, h: number, on: boolean) => {
            const b = document.createElement("div");
            b.className = "art-quality-item" + (on ? " on" : "");
            b.textContent = label;
            b.onclick = (ev) => {
              ev.stopPropagation();
              void mgrRef.current?.switchTo(h).catch((err) => reportErr(err, "切换清晰度失败"));
              menu.remove();
              qMenu = null;
            };
            return b;
          };
          menu.appendChild(mk("原画", 0, (s?.currentHeight ?? 0) === 0));
          for (const t of s?.tiers ?? []) {
            menu.appendChild(mk(t.resolution, t.height, s?.currentHeight === t.height));
          }
          el.appendChild(menu);
          qMenu = menu;
        };
      },
    });
    // 按钮文案随当前档位刷新
    const syncLabel = () => {
      const s = snapRef.current;
      if (!s || s.tiers.length <= 1 || !qBtn) return;
      const cur = s.tiers.find((t) => t.height === s.currentHeight) ?? s.tiers[0];
      if (cur) qBtn.textContent = cur.resolution;
    };
    syncLabel();
    const iv = window.setInterval(syncLabel, 1500);
    return () => {
      window.clearInterval(iv);
      document.removeEventListener("click", closeMenu, true);
      qMenu?.remove();
    };
  }, [snap?.tiers.length, playing]); // eslint-disable-line react-hooks/exhaustive-deps

  // skip 数据 + 下一集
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

  // JASSUB 外挂字幕（NOT IMPLEMENTED：NAS 字体目录自动发现）
  useEffect(() => {
    const video = (mgrRef.current?.engineRef as any)?.videoElement as HTMLVideoElement | null;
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

  const badgeText =
    snap?.badge.state === "native"
      ? "原画直连"
      : snap?.badge.state === "transcode"
        ? `转码${snap.badge.reason ? `（${snap.badge.reason}）` : ""}`
        : snap?.badge.state === "wasm"
          ? `直连软解${snap.badge.reason ? `（${snap.badge.reason}）` : ""}`
          : "直播";

  return (
    <div className="player-page">
      <div className="player-stage-wrap">
        <div className="player-stage" ref={stageRef}>
          {/* ArtPlayer 在这里创建 video 与全部控件。
              [lc-2579] ⚠ 弹幕层**不能**放在这里：ArtPlayer 构造时会把 container
              的 innerHTML 清空（它要自己接管 DOM），React 渲染的 .dm-canvas 会被
              直接删掉 —— 实测 stage.children 只剩 art-video-player，canvas 消失、
              弹幕层根本不挂载（danmaku 面板也无法打开）。
              弹幕层因此移到下一层 .player-dm-layer（与 .player-stage 平级）。 */}
        </div>
        {/* 弹幕覆盖层：独立于 ArtPlayer 的 DOM，按 video 的实际 rect 定位。
            [lc-2579] 常挂载、用 enabled 控制画面显隐。原实现 {dmOn && ...} 会在
            关掉弹幕时把整个组件（含设置面板）卸载 —— 用户点了「关」之后面板也
            跟着消失，再也没有入口把它开回来（实测开关一点，.dm-canvas 和
            .dm-panel 同时从 DOM 消失）。canvas 显隐交给 DanmakuLayer 内部。 */}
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

        {error && <div className="player-error">{error}</div>}

        <button type="button" className="wp-back" onClick={onBack} title="返回">
          ‹
        </button>

        {skip && skip.skipStart > 0 && pos > 3 && pos < skip.skipStart + 15 && (
          <button
            type="button"
            className="wp-skip-btn"
            onClick={() => void mgrRef.current?.seekAndReport((skip?.skipStart ?? 0) + 0.5)}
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
      </div>

      <div className="player-side">
        <h3>{target.tvTitle || target.title || "播放"}</h3>
        <div className="player-meta">
          {badgeText}
          {snap?.audioTracks?.length ? ` · ${snap.audioTracks.length} 音轨` : ""}
          {snap?.subtitleTracks?.length ? ` · ${snap.subtitleTracks.length} 字幕` : ""}
          {pos > 0 ? ` · ${Math.round((pos / Math.max(1, duration)) * 100)}%` : ""}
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
