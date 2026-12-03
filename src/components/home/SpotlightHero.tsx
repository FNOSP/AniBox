/**
 * AniBox 首页「放映厅（Spotlight）」首屏主舞台 —— 与新版影院详情页（`.pdt`）深度统一。
 *
 * 原创「影院暗房悬浮画廊」架构（与老版横滑 `misty` 彻底拉开代差）：
 *   1. 银幕背景层：全幅双缓冲平滑淡入 + 新详情页同源 Ken Burns 极微呼吸 + 十段式柔和暗雾 + 动态环境光晕染；
 *   2. 前景悬浮暗透磨砂玻璃展台（`.sphot-stage-card`）：
 *      - 左侧立式 `2:3` 悬浮高清海报立卡（含玻璃高光切边与右下暖金评分标，点击直达详情）；
 *      - 右侧影片主视觉编排：透明 Logo / 新详情页同款渐变柔光大标题 + 去噪无框元信息行与 `pdt-state` 状态胶囊
 *        + 舒展简介 + 新详情页同源双行药丸主播放键（带集数/年份副标）+ 通透玻璃胶囊「查看详情」按钮；
 *   3. 右侧极简竖排点点导航（SpotlightDock）：默认贴边纤细进度点，悬停平直展开暗透磨砂玻璃片单浮板；
 *   4. 单源轮播时钟（spotlightTimer）+ `visibilitychange` 后台同步冻结，进度条 100% 走满再切下一部。
 */

import { useCallback, useEffect, useRef, useState, type CSSProperties } from "react";
import { ArrowUpRight } from "lucide-react";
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
const BG_FADE_MS = 860;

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
  const posterSrc = activeItem.poster ? imgUrl(activeItem.poster) : "";
  const reduced = prefersReducedMotion();

  // 双行药丸播放按钮副文案：优先集数（清理中点为空格），其次年份与类型，呼应新详情页 `.pdt-play-sub`
  const playSub = resolvedMeta.episodes
    ? resolvedMeta.episodes.replace(/\s*·\s*/g, " ")
    : [resolvedMeta.year, resolvedMeta.kind].filter(Boolean).join(" ");

  return (
    <div
      className={`sphot-hero${hasContinue ? " has-continue" : ""}${reduced ? " no-motion" : ""}`}
      style={HERO_STYLE_VARS}
    >
      {/* 1. 双缓冲电影银幕背景 + 新详情页同源 Ken Burns 微呼吸 */}
      {(["A", "B"] as const).map((slot) => (
        <div
          key={slot}
          className={`sphot-bg sphot-bg-${slot}${layerSrc[slot] ? "" : " is-empty"}`}
          style={layerSrc[slot] ? { backgroundImage: `url('${layerSrc[slot]}')` } : undefined}
          data-front={front === slot ? "1" : "0"}
          aria-hidden="true"
        />
      ))}

      {/* 2. 新详情页同源十段式暗雾 + 顶部保护与动态环境光晕染 */}
      <div className="sphot-scrim-top" aria-hidden="true" />
      <div className="sphot-scrim-cinema" aria-hidden="true" />
      <div className="sphot-ambient-glow" aria-hidden="true" />

      {/* 3. 原创悬浮暗透磨砂玻璃展台（2:3 海报立卡 + 影院主视觉信息） */}
      <div className="sphot-deck">
        <div
          className="sphot-info-shell"
          onMouseEnter={() => setInfoHover(true)}
          onMouseLeave={() => setInfoHover(false)}
        >
          <article className={`sphot-stage-card${posterSrc ? " has-poster" : ""}`} key={copyKey}>
            {posterSrc && (
              <button
                type="button"
                className="sphot-poster-card"
                title="查看详情"
                aria-label={`打开「${activeItem.title}」详情`}
                onClick={() => onDetail(activeItem)}
              >
                <img src={posterSrc} alt={activeItem.title} draggable={false} />
              </button>
            )}

            <div className="sphot-info">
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
                {/* 与新版影院详情页 `.pdt-play` 同源的双行圆角药丸播放键 */}
                <button
                  type="button"
                  className="sphot-play-pill"
                  onClick={() => onPlay({ guid: activeItem.guid, title: activeItem.title })}
                >
                  <span className="sphot-play-circle" aria-hidden="true">
                    <PlayGlyph size={16} />
                  </span>
                  <span className="sphot-play-stack">
                    <span className="sphot-play-title">播放</span>
                    {playSub && <span className="sphot-play-sub">{playSub}</span>}
                  </span>
                </button>

                <button
                  type="button"
                  className="sphot-detail-pill"
                  onClick={() => onDetail(activeItem)}
                >
                  <span>详情</span>
                  <ArrowUpRight size={16} strokeWidth={2.2} aria-hidden="true" />
                </button>
              </div>
            </div>
          </article>
        </div>
      </div>

      {/* 4. 右侧极简竖排进度点 + 悬停暗透磨砂玻璃片单浮板 */}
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
