/* 全屏片库盲盒拆包弹窗：
   通过 Portal 挂载到 document.body，承载 BlindBoxStageEngine 三维拆包舞台，
   支持「片库未看 / 热门新剧 / 混合盲盒」三档抽取模式、打开时自动实时补拉片库、
   摇包验包、一键翻开、再来一包，以及点击放大卡直达片库或 TMDB 详情页。 */
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { invoke } from "@tauri-apps/api/core";
import {
  ExternalLink as IcoOpen,
  RotateCw as IcoAgain,
  Sparkles as IcoFlip,
  Volume2 as IcoVolOn,
  VolumeX as IcoVolOff,
  X as IcoClose,
} from "lucide-react";
import {
  drawBlindBoxPack,
  type BlindBoxFilterMode,
  type BlindBoxTrendingCandidate,
} from "../../../lib/blindBoxDraw";
import { createBlindBoxSound, type BlindBoxSoundController } from "../../../lib/blindBoxSound";
import type { MediaItem, TmdbDiscoverItem } from "../../../types";
import { BlindBoxStageEngine, type StageUiSnapshot } from "./BlindBoxStageEngine";
import { PACK_COPY, PACK_THEMES, type PackTheme } from "./packThemes";

export function BlindBoxPackModal({
  open,
  items,
  trendingItems,
  libLoading,
  watchedOverrides,
  initialTheme,
  onClose,
  onOpenLib,
  onOpenDetail,
  onThemeChange,
}: {
  open: boolean;
  items: MediaItem[];
  trendingItems: BlindBoxTrendingCandidate[];
  libLoading: boolean;
  watchedOverrides: Set<string>;
  initialTheme: PackTheme;
  onClose: () => void;
  onOpenLib: (item: MediaItem) => void;
  onOpenDetail: (item: TmdbDiscoverItem, mediaType: "tv" | "movie") => void;
  onThemeChange?: (theme: PackTheme) => void;
}) {
  const stageRef = useRef<HTMLDivElement | null>(null);
  const sceneRef = useRef<HTMLDivElement | null>(null);
  const packRef = useRef<HTMLDivElement | null>(null);
  const auraRef = useRef<HTMLElement | null>(null);
  const tearFlapRef = useRef<HTMLDivElement | null>(null);
  const grabZoneRef = useRef<HTMLButtonElement | null>(null);
  const shadowRef = useRef<HTMLElement | null>(null);
  const lightJetRef = useRef<SVGSVGElement | null>(null);
  const jetAnchorRef = useRef<HTMLDivElement | null>(null);
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const bodyLipRef = useRef<HTMLElement | null>(null);
  const editionTagRef = useRef<HTMLSpanElement | null>(null);

  const engineRef = useRef<BlindBoxStageEngine | null>(null);
  const soundRef = useRef<BlindBoxSoundController | null>(null);
  const recentKeysRef = useRef<Set<string>>(new Set());

  // 兜底实时补拉的片库列表（解决登录态就绪晚于 useLibIndex 首次拉取导致的空库误报）
  const [fallbackLib, setFallbackLib] = useState<MediaItem[]>([]);
  const [fetchingFallback, setFetchingFallback] = useState(false);

  const effectiveLib = useMemo(() => {
    if (items.length > 0) return items;
    return fallbackLib;
  }, [items, fallbackLib]);

  const [mode, setMode] = useState<BlindBoxFilterMode>("mixed");
  const [muted, setMuted] = useState(false);
  const [ui, setUi] = useState<StageUiSnapshot>({
    phase: "enter",
    unrevealedCount: 5,
    totalCount: 5,
    hint: "按住顶部封口横向拖动撕开，或直接点击拆包",
    banner: null,
    zoomedEntry: null,
    theme: initialTheme,
  });

  // 打开弹窗时若片库为空，主动实时拉取前两页片库条目兜底
  useEffect(() => {
    if (!open || items.length > 0 || fallbackLib.length > 0) return;
    let alive = true;
    setFetchingFallback(true);
    (async () => {
      try {
        const collected: MediaItem[] = [];
        for (const page of [1, 2]) {
          const res = await invoke<{ list?: MediaItem[]; data?: { list?: MediaItem[] } }>(
            "get_items_global",
            { typeFilter: ["Movie", "TV"], page },
          );
          const list = Array.isArray(res?.list)
            ? res.list
            : Array.isArray(res?.data?.list)
              ? res.data!.list!
              : [];
          collected.push(...list);
          if (list.length < 60) break;
        }
        if (alive && collected.length > 0) {
          setFallbackLib(collected);
        }
      } catch {
        /* 游客态或未登录时忽略，自动使用热门榜单 */
      } finally {
        if (alive) setFetchingFallback(false);
      }
    })();
    return () => {
      alive = false;
    };
  }, [open, items.length, fallbackLib.length]);

  const hasAnyPool = effectiveLib.length > 0 || trendingItems.length > 0;
  const isWaitingInit = !hasAnyPool && (libLoading || fetchingFallback);

  const dealNextPack = useCallback(
    (
      targetMode: BlindBoxFilterMode,
      forcedTheme?: PackTheme,
      libOverride?: MediaItem[],
    ) => {
      const eng = engineRef.current;
      const useLib = libOverride ?? effectiveLib;
      if (!eng || (useLib.length === 0 && trendingItems.length === 0)) return;

      const totalCap = Math.max(useLib.length + trendingItems.length, 1);
      if (recentKeysRef.current.size >= Math.max(5, Math.floor(totalCap * 0.7))) {
        recentKeysRef.current.clear();
      }
      const roll = drawBlindBoxPack(useLib, trendingItems, watchedOverrides, {
        mode: targetMode,
        recentKeys: recentKeysRef.current,
        packSize: 5,
      });
      for (const e of roll.entries) {
        recentKeysRef.current.add(e.key);
      }
      eng.startFreshPack(roll, forcedTheme);
    },
    [effectiveLib, trendingItems, watchedOverrides],
  );

  useEffect(() => {
    if (!open || !hasAnyPool) return;

    const sound = createBlindBoxSound();
    soundRef.current = sound;
    setMuted(sound.isMuted);

    const eng = new BlindBoxStageEngine(
      {
        stageEl: stageRef.current!,
        sceneEl: sceneRef.current!,
        packEl: packRef.current!,
        packAuraEl: auraRef.current!,
        tearFlapEl: tearFlapRef.current!,
        grabZoneEl: grabZoneRef.current!,
        groundShadowEl: shadowRef.current!,
        lightJetEl: lightJetRef.current!,
        jetAnchorEl: jetAnchorRef.current!,
        confettiCanvas: canvasRef.current!,
        bodyLipEl: bodyLipRef.current!,
        editionTagEl: editionTagRef.current!,
      },
      sound,
      (snap) => {
        setUi(snap);
        onThemeChange?.(snap.theme);
      },
      initialTheme,
    );
    engineRef.current = eng;

    // 默认优先抽片库未看（若片库为空则自动抽不在库热门新剧）
    const startMode: BlindBoxFilterMode =
      effectiveLib.length > 0 ? mode : trendingItems.length > 0 ? "trending" : mode;
    if (startMode !== mode) setMode(startMode);
    dealNextPack(startMode, initialTheme);

    return () => {
      eng.destroy();
      engineRef.current = null;
      sound.destroy();
      soundRef.current = null;
    };
    // 仅在 open / hasAnyPool 切换时初始化舞台引擎
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, hasAnyPool]);

  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        if (ui.zoomedEntry) {
          engineRef.current?.clearZoom();
        } else {
          onClose();
        }
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [open, ui.zoomedEntry, onClose]);

  if (!open) return null;

  const handleToggleMute = () => {
    const next = soundRef.current?.toggleMute() ?? !muted;
    setMuted(next);
  };

  const handleModeSwitch = (nextMode: BlindBoxFilterMode) => {
    if (nextMode === mode) return;
    setMode(nextMode);
    soundRef.current?.call("click");
    dealNextPack(nextMode);
  };

  const handleAgain = () => {
    soundRef.current?.call("click");
    const candidates = PACK_THEMES.filter((t) => t !== ui.theme);
    const nextTheme = candidates[Math.floor(Math.random() * candidates.length)] ?? PACK_THEMES[0];
    dealNextPack(mode, nextTheme);
  };

  const handleOpenDetail = () => {
    const entry = ui.zoomedEntry;
    if (!entry) return;
    soundRef.current?.call("click");
    onClose();
    if (entry.source === "library" && entry.libraryItem) {
      onOpenLib(entry.libraryItem);
    } else if (entry.discoverItem) {
      onOpenDetail(entry.discoverItem, entry.mediaKind);
    }
  };

  return createPortal(
    <div
      className="bbox-modal"
      role="dialog"
      aria-modal="true"
      aria-label="片库盲盒拆包舞台"
    >
      {/* 顶部工具条 */}
      <header className="bbox-topbar">
        <div className="bbox-top-pill" role="group" aria-label="盲盒抽取范围">
          <button
            type="button"
            className={`bbox-top-btn${mode === "unwatched" ? " on" : ""}`}
            onClick={() => handleModeSwitch("unwatched")}
            disabled={effectiveLib.length === 0}
            title={effectiveLib.length === 0 ? "当前片库未加载或为空" : "优先抽取片库中未看过的电影与剧集"}
          >
            片库未看
          </button>
          <button
            type="button"
            className={`bbox-top-btn${mode === "mixed" ? " on" : ""}`}
            onClick={() => handleModeSwitch("mixed")}
            title="片库未看作品 + 不在库的热门榜单剧集混合抽取"
          >
            混合盲盒
          </button>
          <button
            type="button"
            className={`bbox-top-btn${mode === "trending" ? " on" : ""}`}
            onClick={() => handleModeSwitch("trending")}
            disabled={trendingItems.length === 0}
            title="仅抽取当前媒体库里还没有的热门榜单剧集与电影"
          >
            热门新剧
          </button>
        </div>

        <div className="bbox-top-tools">
          <button
            type="button"
            className="bbox-top-btn icon-only"
            onClick={handleToggleMute}
            aria-label={muted ? "取消静音" : "静音"}
            title={muted ? "取消静音" : "静音"}
          >
            {muted ? <IcoVolOff size={15} /> : <IcoVolOn size={15} />}
          </button>
          <button
            type="button"
            className="bbox-top-btn icon-only"
            onClick={onClose}
            aria-label="关闭拆包舞台"
            title="关闭 (Esc)"
          >
            <IcoClose size={16} />
          </button>
        </div>
      </header>

      {isWaitingInit ? (
        <div className="bbox-empty-box">
          <h3 className="bbox-empty-title">正在准备盲盒卡包…</h3>
          <p className="bbox-empty-sub">正在同步媒体库与热门榜单，请稍候。</p>
        </div>
      ) : !hasAnyPool ? (
        <div className="bbox-empty-box">
          <h3 className="bbox-empty-title">暂无可抽取的影视内容</h3>
          <p className="bbox-empty-sub">
            未检测到片库条目且发现页榜单尚未加载完成，请稍后刷新重试。
          </p>
          <button type="button" className="bbox-dock-btn primary" onClick={onClose}>
            知道了
          </button>
        </div>
      ) : (
        <>
          {ui.banner && (
            <div className="bbox-pull-banner" aria-live="polite">
              <span className="bbox-banner-kicker">{ui.banner.kicker}</span>
              <strong className="bbox-banner-title">{ui.banner.title}</strong>
            </div>
          )}

          <main className="bbox-stage" ref={stageRef}>
            <i className="bbox-pack-aura" ref={auraRef} aria-hidden="true" />
            <i className="bbox-ground-shadow" ref={shadowRef} aria-hidden="true" />

            <div className="bbox-scene" ref={sceneRef}>
              <div className="bbox-jet-anchor" ref={jetAnchorRef} aria-hidden="true">
                <svg className="bbox-light-jet" ref={lightJetRef} viewBox="0 0 100 76" />
              </div>

              <div className="bbox-pack" ref={packRef}>
                <div className="bbox-pouch-face front" aria-hidden="true">
                  <span className="bbox-tear-label">{PACK_COPY.tearHint}</span>
                  <i className="bbox-tear-guide" />
                  <span className="bbox-lip-shadow">
                    <i className="bbox-foil-lip" ref={bodyLipRef} />
                  </span>

                  <div className="bbox-pouch-foil-frame">
                    <div className="bbox-pouch-header">
                      <b className="bbox-brand-mark">{PACK_COPY.logo}</b>
                      <span className="bbox-edition-tag" ref={editionTagRef}>
                        {initialTheme.name} · {initialTheme.code}
                      </span>
                    </div>
                    <i className="bbox-pouch-halo-ring" />
                    <div className="bbox-pouch-emblem">
                      <svg viewBox="0 0 80 80" fill="none" aria-hidden="true">
                        <circle
                          cx="40"
                          cy="40"
                          r="30"
                          stroke="currentColor"
                          strokeOpacity="0.28"
                          strokeWidth="1.2"
                          strokeDasharray="3 3"
                        />
                        <path
                          d="M40 12 L46.5 33.5 L68 40 L46.5 46.5 L40 68 L33.5 46.5 L12 40 L33.5 33.5 Z"
                          fill="currentColor"
                          fillOpacity="0.2"
                          stroke="currentColor"
                          strokeWidth="1.8"
                          strokeLinejoin="round"
                        />
                        <circle cx="40" cy="40" r="7" fill="currentColor" fillOpacity="0.92" />
                      </svg>
                    </div>
                  </div>

                  <div className="bbox-pouch-footer">
                    <div className="bbox-pouch-foot-row">
                      <span className="bbox-pack-foot">{PACK_COPY.footerLeft}</span>
                      <span className="bbox-pack-foot">{PACK_COPY.footerRight}</span>
                    </div>
                    <span className="bbox-pack-micro-spec">{PACK_COPY.microSpec}</span>
                  </div>
                </div>

                <div className="bbox-pouch-face back" aria-hidden="true">
                  <i className="bbox-back-fin" />
                  <div className="bbox-back-print-box">
                    <b className="bbox-brand-mark">{PACK_COPY.logo}</b>
                    <p className="bbox-back-blurb">
                      随机抽取片库未看与热门新剧
                      <br />
                      发掘下一部想看的好作品
                    </p>
                    <span className="bbox-back-spec">{PACK_COPY.backSpec}</span>
                  </div>
                  <i className="bbox-back-barcode" />
                </div>

                <div className="bbox-tear-flap" ref={tearFlapRef} aria-hidden="true" />

                <button
                  className="bbox-grab-zone"
                  ref={grabZoneRef}
                  type="button"
                  aria-label="盲盒补充包。按住顶部封口横向拖动撕开，或直接点击拆包。"
                />
              </div>
            </div>

            <canvas className="bbox-confetti-canvas" ref={canvasRef} aria-hidden="true" />
          </main>

          <div className="bbox-bottom-chrome">
            <p className="bbox-hint">
              {ui.zoomedEntry
                ? `${ui.zoomedEntry.title} · ${ui.zoomedEntry.metaLine}`
                : ui.hint}
            </p>

            <footer className="bbox-dock">
              {ui.zoomedEntry ? (
                <>
                  <button
                    type="button"
                    className="bbox-dock-btn primary"
                    onClick={handleOpenDetail}
                  >
                    <IcoOpen size={14} />
                    查看详情
                  </button>
                  <button
                    type="button"
                    className="bbox-dock-btn secondary"
                    onClick={() => engineRef.current?.clearZoom()}
                  >
                    返回卡组
                  </button>
                </>
              ) : ui.phase === "enter" || ui.phase === "idle" ? (
                <button
                  type="button"
                  className="bbox-dock-btn secondary"
                  onClick={() => engineRef.current?.shakePackPeek()}
                >
                  摇包验包
                </button>
              ) : ui.phase === "spread" ? (
                <>
                  {ui.unrevealedCount > 0 && (
                    <button
                      type="button"
                      className="bbox-dock-btn primary"
                      onClick={() => engineRef.current?.flipAllRemaining()}
                    >
                      <IcoFlip size={14} />
                      一键翻开 ({ui.unrevealedCount})
                    </button>
                  )}
                  <button
                    type="button"
                    className={`bbox-dock-btn ${ui.unrevealedCount === 0 ? "primary" : "secondary"}`}
                    onClick={handleAgain}
                  >
                    <IcoAgain size={14} />
                    再来一包
                  </button>
                </>
              ) : null}
            </footer>
          </div>
        </>
      )}
    </div>,
    document.body,
  );
}
