/**
 * AniBox 首页「放映厅（Spotlight）」首屏主舞台。
 *
 * 原创非对称剧场布局：
 *   - 全幅电影背景（双缓冲柔和淡入 + 多维景深暗幕，保留中右上画面呼吸感）
 *   - 左下影片主视觉信息区：大气透明 Logo / 无衬线标题（直达详情）+ 分层微玻璃元信息条 + 简介 + 玻璃行动按钮
 *   - 右侧极简竖排点点导航（SpotlightDock）：默认贴边纤细进度点，悬停平直展开磨砂玻璃片单浮板
 *   - 单源轮播时钟（spotlightTimer）+ document.visibilitychange 联动暂停，确保右侧进度条 100% 走满再切下一部
 */

import { useCallback, useEffect, useRef, useState, type CSSProperties } from "react";
import { Info } from "lucide-react";
import { PlayGlyph } from "../common/PlayGlyph";
import { SpotlightDock } from "./SpotlightDock";
import { SpotlightMetaBar } from "./SpotlightMetaBar";
import { sampleChromeTone } from "../../lib/chrome";
import { heroMetaSegments, resolveHeroMeta, type HeroMeta } from "../../lib/heroMeta";
import { imgUrl } from "../../lib/images";
import { prefersReducedMotion } from "../../lib/motion";
import {
  createCycleClock,
  pauseCycleClock,
  startCycleClock,
  syncCycleClock,
} from "../../lib/spotlightTimer";
import type { ChromeTone, MediaItem, PlayTarget } from "../../types";

/** 自动轮播单张停留时长（ms），与 CSS --sphot-cycle 严格同源 */
const AUTO_MS = 7000;
/** 背景双层淡入时长（ms） */
const BG_FADE_MS = 820;

const HERO_STYLE_VARS = {
  "--sphot-bg-fade": `${BG_FADE_MS}ms`,
  "--sphot-cycle": `${AUTO_MS}ms`,
} as CSSProperties;

export function SpotlightHero({
  items,
  bds,
  logos,
  meta,
  hasContinue = false,
  onPlay,
  onDetail,
  onTone,
  onActiveSrc,
}: {
  items: MediaItem[];
  bds: Record<string, string>;
  logos: Record<string, string>;
  /** 标签行的 TMDB 补充数据（题材 / 状态 / 集数 / 评分） */
  meta?: Record<string, HeroMeta>;
  /** 首屏底部是否存在「继续观看」区块：无时主舞台自然下沉至黄金底缘 */
  hasContinue?: boolean;
  onPlay: (t: PlayTarget) => void;
  onDetail: (item: MediaItem) => void;
  /** 顶栏自适应反色采样回调 */
  onTone?: (t: ChromeTone) => void;
  /** 动态海报环境光主图上报 */
  onActiveSrc?: (src: string | null) => void;
}) {
  const n = items.length;
  const [idx, setIdx] = useState(0);
  const [front, setFront] = useState<"A" | "B">("A");
  const [layerSrc, setLayerSrc] = useState<{ A: string; B: string }>({ A: "", B: "" });
  const [copyKey, setCopyKey] = useState(0);
  const [infoHover, setInfoHover] = useState(false);
  const [dockHover, setDockHover] = useState(false);
  const [docHidden, setDocHidden] = useState(
    () => typeof document !== "undefined" && document.hidden,
  );

  // 窗口隐藏时与悬停一并暂停，避免后台 CSS 动画被节流而 JS 定时器先行触发导致进度条失步
  useEffect(() => {
    if (typeof document === "undefined") return;
    const onVis = () => setDocHidden(document.hidden);
    document.addEventListener("visibilitychange", onVis);
    return () => document.removeEventListener("visibilitychange", onVis);
  }, []);

  const paused = infoHover || dockHover || docHidden;

  // 单源轮播时钟状态（按 copyKey 隔离周期，彻底杜绝旧 cleanup 误扣新页时长）
  const clockRef = useRef(createCycleClock(0, AUTO_MS));

  const activeItem = items[idx];

  const backdropOf = useCallback(
    (it?: MediaItem) => (it ? imgUrl(bds[it.guid] || it.poster || "") : ""),
    [bds],
  );

  const goTo = useCallback(
    (next: number) => {
      if (n < 2) return;
      const target = ((next % n) + n) % n;
      if (target === idx) return;
      setIdx(target);
      const src = backdropOf(items[target]);
      const back = front === "A" ? "B" : "A";
      setLayerSrc((prev) => ({ ...prev, [back]: src }));
      setFront(back);
      setCopyKey((k) => k + 1);
    },
    [idx, n, front, items, backdropOf],
  );

  const step = useCallback((delta: -1 | 1) => goTo(idx + delta), [goTo, idx]);

  // 用 ref 持有最新步进函数，避免 bds/items 异步刷新引起自动轮播 effect 反复卸载重跑
  const advanceRef = useRef<() => void>(() => {});
  advanceRef.current = () => goTo(idx + 1);

  // 条目数变化（首次加载或列表刷新）重置回第一张，并同步递增 copyKey 让 CSS 进度条与时钟同帧起步
  useEffect(() => {
    setIdx(0);
    setFront("A");
    setLayerSrc({ A: backdropOf(items[0]), B: "" });
    setCopyKey((k) => k + 1);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [n]);

  // 当前项高清横图异步到达后，静默刷新前台背景层，避免停留在低清兜底图
  const activeSrc = activeItem ? backdropOf(activeItem) : "";
  useEffect(() => {
    if (!activeSrc) return;
    setLayerSrc((prev) => (prev[front] === activeSrc ? prev : { ...prev, [front]: activeSrc }));
  }, [activeSrc, front]);

  // 自动轮播：只依赖 (n, copyKey, paused)，完全与 CSS 进度条动画严丝合缝
  useEffect(() => {
    if (n < 2) return;
    clockRef.current = syncCycleClock(clockRef.current, copyKey, AUTO_MS);
    if (paused) return;

    const now = typeof performance !== "undefined" ? performance.now() : Date.now();
    const { next, waitMs } = startCycleClock(clockRef.current, now);
    clockRef.current = next;
    const myKey = copyKey;

    const timer = window.setTimeout(() => {
      if (clockRef.current.cycleKey === myKey) {
        advanceRef.current();
      }
    }, waitMs);

    return () => {
      window.clearTimeout(timer);
      const endNow = typeof performance !== "undefined" ? performance.now() : Date.now();
      clockRef.current = pauseCycleClock(clockRef.current, myKey, endNow);
    };
  }, [n, copyKey, paused]);

  // 上报环境光主图与顶栏亮度反色采样
  useEffect(() => {
    onActiveSrc?.(activeSrc || null);
  }, [activeSrc, onActiveSrc]);

  useEffect(() => {
    if (!onTone) return;
    if (!activeSrc) {
      onTone("auto");
      return;
    }
    let alive = true;
    sampleChromeTone(activeSrc).then((tone) => {
      if (alive) onTone(tone ?? "fallback");
    });
    return () => {
      alive = false;
    };
  }, [activeSrc, onTone]);

  if (n === 0 || !activeItem) return null;

  const resolvedMeta = resolveHeroMeta(activeItem, meta?.[activeItem.guid]);
  const segments = heroMetaSegments(resolvedMeta);
  const logoSrc = logos[activeItem.guid] ? imgUrl(logos[activeItem.guid]) : "";
  const reduced = prefersReducedMotion();

  return (
    <div
      className={`sphot-hero${hasContinue ? " has-continue" : ""}${reduced ? " no-motion" : ""}`}
      style={HERO_STYLE_VARS}
    >
      {/* 双缓冲电影背景层 */}
      {(["A", "B"] as const).map((slot) => (
        <div
          key={slot}
          className={`sphot-bg sphot-bg-${slot}${layerSrc[slot] ? "" : " is-empty"}`}
          style={layerSrc[slot] ? { backgroundImage: `url('${layerSrc[slot]}')` } : undefined}
          data-front={front === slot ? "1" : "0"}
          aria-hidden="true"
        />
      ))}

      {/* 分层景深暗幕：保护顶栏、左下影片文字与底部继续观看条的可读性，留出中右上通透画面 */}
      <div className="sphot-scrim-top" aria-hidden="true" />
      <div className="sphot-scrim-radial" aria-hidden="true" />
      <div className="sphot-scrim-bottom" aria-hidden="true" />

      {/* 左下影片主视觉信息区，左边缘与下方继续观看严格对齐 */}
      <div className="sphot-deck">
        <div
          className="sphot-info-shell"
          onMouseEnter={() => setInfoHover(true)}
          onMouseLeave={() => setInfoHover(false)}
        >
          <div className="sphot-info" key={copyKey}>
            <button
              type="button"
              className={`sphot-title-btn${logoSrc ? " has-logo" : ""}`}
              title="查看详情"
              aria-label={`查看「${activeItem.title}」详情`}
              onClick={() => onDetail(activeItem)}
            >
              {logoSrc ? (
                <img
                  className="sphot-logo"
                  src={logoSrc}
                  alt={activeItem.title}
                  draggable={false}
                />
              ) : (
                <h1 className="sphot-title">{activeItem.title}</h1>
              )}
            </button>

            <SpotlightMetaBar meta={resolvedMeta} segments={segments} />

            {activeItem.overview ? (
              <p className="sphot-overview">{activeItem.overview}</p>
            ) : null}

            <div className="sphot-actions">
              <button
                type="button"
                className="sphot-btn-play"
                onClick={() => onPlay({ guid: activeItem.guid, title: activeItem.title })}
              >
                <PlayGlyph size={17} />
                <span>播放</span>
              </button>
              <button
                type="button"
                className="sphot-btn-detail"
                onClick={() => onDetail(activeItem)}
              >
                <Info size={18} strokeWidth={2} aria-hidden="true" />
                <span>详情</span>
              </button>
            </div>
          </div>
        </div>
      </div>

      {/* 右侧极简竖排进度点 + 悬停磨砂玻璃片单浮板 */}
      <SpotlightDock
        items={items}
        activeIdx={idx}
        paused={paused}
        cycleKey={copyKey}
        backdropOf={backdropOf}
        onSelect={goTo}
        onStep={step}
        onPauseChange={setDockHover}
      />
    </div>
  );
}
