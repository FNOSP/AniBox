/* 全屏片库盲盒拆包弹窗：
   通过 Portal 挂载到 document.body，承载 BlindBoxStageEngine 三维拆包舞台，
   支持「优先未看 / 全部片库」切换、摇包验包、一键翻开、再来一包、
   以及点击放大后的卡牌直达片库详情页播放。 */
import { useCallback, useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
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
} from "../../../lib/blindBoxDraw";
import { createBlindBoxSound, type BlindBoxSoundController } from "../../../lib/blindBoxSound";
import type { MediaItem } from "../../../types";
import { BlindBoxStageEngine, type StageUiSnapshot } from "./BlindBoxStageEngine";
import { PACK_COPY, PACK_THEMES, type PackTheme } from "./packThemes";

export function BlindBoxPackModal({
  open,
  items,
  watchedOverrides,
  initialTheme,
  onClose,
  onOpenLib,
  onThemeChange,
}: {
  open: boolean;
  items: MediaItem[];
  watchedOverrides: Set<string>;
  initialTheme: PackTheme;
  onClose: () => void;
  onOpenLib: (item: MediaItem) => void;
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
  const recentGuidsRef = useRef<Set<string>>(new Set());

  const [mode, setMode] = useState<BlindBoxFilterMode>("unwatched");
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

  const hasItems = items.length > 0;

  const dealNextPack = useCallback(
    (targetMode: BlindBoxFilterMode, forcedTheme?: PackTheme) => {
      const eng = engineRef.current;
      if (!eng || items.length === 0) return;

      // 当最近抽过的数量超过池子 70% 时清空防重集合，开启新一轮
      if (recentGuidsRef.current.size >= Math.max(5, Math.floor(items.length * 0.7))) {
        recentGuidsRef.current.clear();
      }
      const roll = drawBlindBoxPack(items, watchedOverrides, {
        mode: targetMode,
        recentGuids: recentGuidsRef.current,
        packSize: 5,
      });
      for (const e of roll.entries) {
        recentGuidsRef.current.add(e.item.guid);
      }
      eng.startFreshPack(roll, forcedTheme);
    },
    [items, watchedOverrides],
  );

  useEffect(() => {
    if (!open || !hasItems) return;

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

    dealNextPack(mode, initialTheme);

    return () => {
      eng.destroy();
      engineRef.current = null;
      sound.destroy();
      soundRef.current = null;
    };
    // 仅在 open/hasItems 切换时重建舞台引擎
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, hasItems]);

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
    onOpenLib(entry.item);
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
          >
            优先未看
          </button>
          <button
            type="button"
            className={`bbox-top-btn${mode === "all" ? " on" : ""}`}
            onClick={() => handleModeSwitch("all")}
          >
            全部片库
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

      {!hasItems ? (
        <div className="bbox-empty-box">
          <h3 className="bbox-empty-title">片库暂无可抽取的影视</h3>
          <p className="bbox-empty-sub">
            登录后同步飞牛媒体库中的电影与剧集，即可拆开盲盒随机发掘未看作品。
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
                      随机抽取片库电影与剧集
                      <br />
                      发掘尘封未看的宝藏作品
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
                  aria-label="片库盲盒补充包。按住顶部封口横向拖动撕开，或直接点击拆包。"
                />
              </div>
            </div>

            <canvas className="bbox-confetti-canvas" ref={canvasRef} aria-hidden="true" />
          </main>

          <div className="bbox-bottom-chrome">
            <p className="bbox-hint">
              {ui.zoomedEntry
                ? `${ui.zoomedEntry.item.title} · ${ui.zoomedEntry.metaLine}`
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
