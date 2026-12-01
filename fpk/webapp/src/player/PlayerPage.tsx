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
import { formatTime } from "./formatTime";
import { EpisodePanel, type EpisodeItem, type EpisodeView } from "./EpisodePanel";
import { getEpisodesData } from "../api/detailData";
import { emitLocal } from "../platform/events";
import type { PlayTarget } from "../types";

/** [lc-2613] episode/list 的原始条目 → 选集面板需要的形状。
 *  只挑用得到的字段，避免把整坨 mediainfo 塞进 state。 */
function normalizeEpisodes(raw: any[]): EpisodeItem[] {
  if (!Array.isArray(raw)) return [];
  return raw
    .filter((e) => e && typeof e.guid === "string" && e.guid)
    .map((e) => ({
      guid: String(e.guid),
      title: String(e.title ?? ""),
      episode_number: Number(e.episode_number ?? 0) || undefined,
      duration: Number(e.duration ?? e.runtime ?? 0) || undefined,
      poster: typeof e.poster === "string" && e.poster ? e.poster : undefined,
      watched: Number(e.watched ?? 0) || undefined,
      ts: Number(e.ts ?? 0) || undefined,
    }))
    .sort((a, b) => (a.episode_number ?? 0) - (b.episode_number ?? 0));
}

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
  /* [lc-2580] 弹幕设置面板的开关提到页面级：底栏「弹幕」按钮控制它。
     之前面板挂在 DanmakuLayer 内部且默认展开，进播放页就压住小半个画面。 */
  const [dmPanelOpen, setDmPanelOpen] = useState(false);
  const [skip, setSkip] = useState<{ skipStart: number; skipEnd: number; source: string } | null>(null);
  const [nextEp, setNextEp] = useState<any | null>(null);
  /* [lc-2613] 选集面板（飞牛网页播放器有，我们也要有）。
     episodes 是整季的集列表，currentEpGuid 用来高亮当前集。 */
  const [episodes, setEpisodes] = useState<EpisodeItem[]>([]);
  const [seasonTitle, setSeasonTitle] = useState("");
  const [epPanelOpen, setEpPanelOpen] = useState(false);
  const [epView, setEpView] = useState<EpisodeView>(() => {
    try {
      return localStorage.getItem("fntv:ep-view") === "grid" ? "grid" : "list";
    } catch {
      return "list";
    }
  });
  const [currentEpGuid, setCurrentEpGuid] = useState("");
  useEffect(() => {
    try {
      localStorage.setItem("fntv:ep-view", epView);
    } catch {
      /* 隐私模式忽略 */
    }
  }, [epView]);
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

  /* [lc-2605] 起播阶段标识。
     [lc-2603] 建立了「能显示卡在哪」的机制，但当时壳还没建，覆盖层一铺满屏就
     连控件都盖掉了。lc-2605 把播放器壳提到起播之前，所以这里只做**不遮挡**提示。
     ready 由 onEngineReady 置真（那才是真正拿到播放源）；在那之前算起播中。 */
  const [booting, setBooting] = useState(true);
  const [stalled, setStalled] = useState(false);
  const [retryKey, setRetryKey] = useState(0);
  useEffect(() => {
    if (!booting) return;
    const t = window.setTimeout(() => setStalled(true), 10000);
    return () => window.clearTimeout(t);
  }, [booting]);
  // 起播（引擎挂载在 stage div；PlaybackManager 负责全部决策与会话）
  useEffect(() => {
    let dead = false;
    setBooting(true);
    setStalled(false);
    setError("");
    const stage = stageRef.current;
    if (!stage) return;
    const mgr = new PlaybackManager(target.guid, {
      onSnapshot: (s) => !dead && setSnap(s),
      /* [lc-2579] 引擎真正就绪（含 wasm→转码回退成功）时清掉之前的探测期错误。
         WasmEngine 未实现时会先 onError 再抛，回退转码成功后那条错误若不清，
         画面在播、底下却常驻「NOT IMPLEMENTED：libmedia 直连软解…」。 */
      onEngineReady: () => {
        if (dead) return;
        setError("");
        setBooting(false); // [lc-2605] 真正拿到播放源才算起播结束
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
  }, [target.guid, retryKey]);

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
          /* [lc-2609] 菜单必须挂到**播放器容器**，不能 appendChild 到按钮里。
             ArtPlayer 的控件是 36×36 / border-radius:50% 的图标按钮，
             把绝对定位的菜单塞进去会被压成内容尺寸（实测整个菜单只有 31×16），
             而且「原画」等条目完全没有内边距，看起来就是个错位的小方块。
             改挂到 .player-stage（position:relative 的定位上下文），
             按按钮的 rect 绝对定位到它正上方。 */
          const host = stageRef.current;
          if (!host) return;
          const br = el.getBoundingClientRect();
          const hr = host.getBoundingClientRect();
          menu.style.left = "auto";
          menu.style.right = `${Math.max(8, hr.right - br.right)}px`;
          menu.style.bottom = `${Math.round(hr.bottom - br.top) + 8}px`;
          host.appendChild(menu);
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
  }, [snap?.tiers.length, snap, playing]); // eslint-disable-line react-hooks/exhaustive-deps

  /* [lc-2586] 移除 ArtPlayer 内置的 time 控件。
     modernz 把时间码**分列在进度条两端**（当前时间纯白在左、总时长 muted 在右，
     modernz.lua:5778-5789），而 ArtPlayer 的 time 是左组里一个
     "当前 / 总长" 的元素 —— 结构对不上，只能自己画（见下方 .wp-time-* 覆盖层）。 */
  /* [lc-2605] 依赖从 `playing` 改成 `snap`。
     壳现在在起播**之前**就建好了（见 PlaybackManager.start 的 mountShell），
     而 PlaybackManager 建壳后立刻发一次 snapshot。若仍依赖 playing，
     起播卡住时 playing 永远为 false → 这个 effect 不跑 → 内置 time 控件残留，
     底栏会多出一个「当前 / 总长」元素，和下面的 .wp-time-* 两端时间码重复。 */
  useEffect(() => {
    const art = (mgrRef.current?.engineRef as any)?.art as Artplayer | undefined;
    if (!art) return;
    try {
      art.controls.remove("time");
    } catch {
      /* 首次无该控件 */
    }
  }, [snap, playing]);

  /* [lc-2580] 底栏「弹幕」按钮 —— 设置面板默认收起了（见 DanmakuLayer），
     需要一个入口能把它叫出来（B站 也是底栏一个「弹」字按钮）。 */
  useEffect(() => {
    const art = (mgrRef.current?.engineRef as any)?.art as Artplayer | undefined;
    if (!art) return;
    try {
      art.controls.remove("dm-settings");
    } catch {
      /* 首次无该控件 */
    }
    art.controls.add({
      name: "dm-settings",
      index: 4,
      position: "right",
      html: "弹幕",
      mounted: (el: HTMLElement) => {
        el.classList.add("art-dm-btn");
        el.onclick = (e) => {
          e.stopPropagation();
          setDmPanelOpen((v) => !v);
        };
      },
    });
  }, [snap, playing]); // eslint-disable-line react-hooks/exhaustive-deps

  /* [lc-2613] 底栏「选集」按钮（飞牛同款）。
     飞牛的底栏顺序是：倍速 / 选集 / 原画 / CC / ⚙ / 音量 / 全屏。
     我们没有倍速和原画的独立按钮（倍速在齿轮、清晰度是「清晰度」文字键），
     但「选集」必须是一等入口 —— 这是看剧最常用的动作。 */
  useEffect(() => {
    const art = (mgrRef.current?.engineRef as any)?.art as Artplayer | undefined;
    if (!art) return;
    try {
      art.controls.remove("episodes");
    } catch {
      /* 首次无该控件 */
    }
    art.controls.add({
      name: "episodes",
      index: 3,
      position: "right",
      html: "选集",
      mounted: (el: HTMLElement) => {
        el.classList.add("art-ep-btn");
        el.onclick = (e) => {
          e.stopPropagation();
          setEpPanelOpen((v) => !v);
        };
      },
    });
  }, [snap, playing]); // eslint-disable-line react-hooks/exhaustive-deps

  /* [lc-2613] 底栏「CC」按钮：切字幕轨。
     飞牛的 CC 是独立按钮。我们目前用顶栏的 .wp-sub-chip 选集字幕轨 ——
     两者并存会重复，所以这里把 CC 做成「有字幕轨时才显示」的开关：
     点一下在「关闭字幕」与「第 1 条字幕轨」之间切。 */
  useEffect(() => {
    const art = (mgrRef.current?.engineRef as any)?.art as Artplayer | undefined;
    if (!art) return;
    try {
      art.controls.remove("cc");
    } catch {
      /* 首次无该控件 */
    }
    if (!snap?.subtitleTracks?.length) return;
    art.controls.add({
      name: "cc",
      index: 4,
      position: "right",
      html: "CC",
      mounted: (el: HTMLElement) => {
        el.classList.add("art-cc-btn");
        el.onclick = (e) => {
          e.stopPropagation();
          const h = jassubRef.current;
          if (!h) return;
          const wasOn = el.classList.contains("on");
          if (wasOn) {
            /* 关字幕：喂一份空 ASS 覆盖当前轨（JassubHandle 没有「临时关闭」的
               接口，detach() 会整个卸载、再开得重新 attach，代价大）。
               空 ASS 是零事件文件，渲染开销可忽略。 */
            void h.setTrack("").catch(() => {});
            el.classList.remove("on");
          } else {
            const sub = snapRef.current?.subtitleTracks?.[0];
            if (sub) {
              void h
                .setTrack(`/v/api/v1/subtitle/${encodeURIComponent(sub.guid)}`)
                .then(() => el.classList.add("on"))
                .catch(() => {});
            }
          }
        };
      },
    });
  }, [snap?.subtitleTracks, playing]); // eslint-disable-line react-hooks/exhaustive-deps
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
        const infoData = info?.data ?? info;
        const item = infoData?.item ?? {};
        // [lc-2613] play/info 的 guid 字段可能在顶层（见 lc-2579 结论），两处都取
        const curGuid = String(item.guid ?? infoData?.item_guid ?? target.guid);
        setCurrentEpGuid(curGuid);
        const parentGuid = String(item.parent_guid ?? "");
        if (parentGuid) {
          const eps = await getEpisodesData(parentGuid);
          if (dead) return;
          setEpisodes(normalizeEpisodes(eps));
          /* 季标题：飞牛是「剧名 - 第 N 季」。集数据的 parent_title 就是季名，
             剧名用 target 的 tvTitle（列表页带过来的）。 */
          const seasonName = String(eps?.[0]?.parent_title ?? "").trim();
          const show = String(target.tvTitle || target.title || "").trim();
          setSeasonTitle(
            seasonName
              ? show && !seasonName.startsWith(show)
                ? `${show} - ${seasonName}`
                : seasonName
              : show,
          );
          const idx = eps.findIndex((e: any) => e?.guid === curGuid);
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

  /* [lc-2603] 徽标文案。
     [lc-2580] snap 还没到（首帧）时原来一路掉到默认值「直播」，
     实测用户看到播放页右上角写着「直播」而他明明在看番剧 —— 那是状态未就绪的
     占位文案。现在按起播阶段显示：起播中 → 「加载中」，超过 10s → 「响应慢」。
     [lc-2603] 注意「加载中」必须能自己结束 —— 见上面的超时保护。 */
  const badgeText = error
    ? "出错"
    : !snap
      ? stalled
        ? "响应慢…"
        : "加载中"
      : snap.badge.state === "native"
        ? "原画直连"
        : snap.badge.state === "transcode"
          ? `转码${snap.badge.reason ? `（${snap.badge.reason}）` : ""}`
          : snap.badge.state === "wasm"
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
          panelOpen={dmPanelOpen}
          onPanelClose={() => setDmPanelOpen(false)}
          getTime={() => {
            const e = mgrRef.current?.engineRef;
            return { position: e?.position ?? 0, duration: e?.duration ?? 0, paused: e?.paused ?? true };
          }}
          guid={target.guid}
          maxScreen={0}
        />

        {/* [lc-2603] 错误也要能重试 —— 原来只有一行红字，用户无处可点。 */}
        {error && (
          <div className="player-error">
            <div className="wp-err-text">{error}</div>
            <button
              type="button"
              className="wp-boot-retry"
              onClick={() => {
                setSnap(null);
                setError("");
                setRetryKey((k) => k + 1);
              }}
            >
              重试
            </button>
          </div>
        )}

        {/* [lc-2607] 起播提示 —— **去掉自己画的转圈**。
            lc-2606 把 ArtPlayer 壳提到起播之前创建后，ArtPlayer 自己就会显示
            居中的 loading 图标（.art-icon-loading，60×60）；我这边再叠一个
            .wp-boot-spinner 就变成屏幕上两个转圈（用户截图反馈）。
            这里只保留一行文字提示 + 慢速时的重试，转圈交给 ArtPlayer。
            文字放到底部控件上方，不遮挡任何控件。 */}
        {booting && !error && (
          <div className="wp-boot-overlay">
            <div className="wp-boot-text">{stalled ? "起播响应较慢，仍在等待…" : "正在起播…"}</div>
            {stalled && (
              <button
                type="button"
                className="wp-boot-retry"
                onClick={() => {
                  setSnap(null);
                  setRetryKey((k) => k + 1);
                }}
              >
                重新加载
              </button>
            )}
          </div>
        )}

        {/* [lc-2613] 选集面板（照飞牛网页播放器）：贴左侧的深色面板，
            带缩略图列表 / 网格两种视图，点击切集。 */}
        {epPanelOpen && episodes.length > 0 && (
          <EpisodePanel
            title={seasonTitle || "选集"}
            episodes={episodes}
            currentGuid={currentEpGuid}
            view={epView}
            onViewChange={setEpView}
            onPick={(ep) => {
              setEpPanelOpen(false);
              if (ep.guid === currentEpGuid) return;
              void (async () => {
                await mgrRef.current?.stop();
                onOpenItem?.({ guid: ep.guid, title: ep.title ?? "", type: "Episode" });
              })();
            }}
            onClose={() => setEpPanelOpen(false)}
          />
        )}

        {/* [lc-2586] 时间码分列进度条两端（modernz 口径，见 60-player.css 的
            .wp-time-pos/.wp-time-end）。ArtPlayer 的 time 控件已在上面的 effect 里移除。
            只在有 duration 时显示（modernz: has_time = duration > 0）。 */}
        {duration > 0 && (
          <>
            <span className="wp-time-pos">{formatTime(pos)}</span>
            <span className="wp-time-end">{formatTime(duration)}</span>
          </>
        )}

        {/* [lc-2583] 顶部一条：返回 + 标题 + 徽标。飞牛原生播放器是纯全屏播放器
            （实测整页只有 video，宽高 1749×980 铺满、无任何侧栏/页面文字），
            所以标题与状态也收进播放器内部，页面不再有播放器之外的装饰。 */}
        <div className="wp-top-bar">
          <button type="button" className="wp-back" onClick={onBack} title="返回">
            ‹
          </button>
          <span className="wp-top-title">{target.tvTitle || target.title || "播放"}</span>
          <span className="wp-top-badge">{badgeText}</span>
          {snap?.subtitleTracks?.length ? (
            <span className="wp-top-subs">
              {snap.subtitleTracks.map((t) => (
                <button
                  key={t.guid}
                  type="button"
                  className="wp-sub-chip"
                  onClick={() => void jassubRef.current?.setTrack(`/v/api/v1/subtitle/${encodeURIComponent(t.guid)}`).catch(() => {})}
                >
                  {t.title || t.language || t.guid.slice(0, 6)}
                </button>
              ))}
            </span>
          ) : null}
        </div>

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
    </div>
  );
}
