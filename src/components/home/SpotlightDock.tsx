/**
 * 放映厅右下「玻璃剧目放映坞（SpotlightDock）」。
 *
 * 设计要点：
 *   - 暗透磨砂玻璃托盘 + 同心圆圆角微缩剧照卡（16:10）
 *   - 激活卡高光描边 + 底部内嵌平滑自动轮播进度细条（悬停自动暂停）
 *   - 顶栏仅放等宽序号（如 01 / 06）与左右微翻页键，无多余装饰文案
 *   - 切页时仅平滑滚动轨道内部容器，绝不触动外层主页面滚动
 */

import { useEffect, useRef } from "react";
import { ChevronLeft, ChevronRight, Film } from "lucide-react";
import type { MediaItem } from "../../types";

export function SpotlightDock({
  items,
  activeIdx,
  paused,
  cycleKey,
  backdropOf,
  onSelect,
  onStep,
  onPauseChange,
}: {
  items: MediaItem[];
  activeIdx: number;
  paused: boolean;
  cycleKey: number;
  backdropOf: (it?: MediaItem) => string;
  onSelect: (index: number) => void;
  onStep: (delta: -1 | 1) => void;
  onPauseChange: (paused: boolean) => void;
}) {
  const railRef = useRef<HTMLDivElement | null>(null);
  const n = items.length;

  // 当前激活卡变化时，在轨道内部柔和居中定位，不牵连外层容器滚动
  useEffect(() => {
    const rail = railRef.current;
    if (!rail) return;
    const card = rail.children[activeIdx] as HTMLElement | undefined;
    if (!card) return;
    const targetLeft = card.offsetLeft - (rail.clientWidth - card.clientWidth) / 2;
    const maxScroll = Math.max(0, rail.scrollWidth - rail.clientWidth);
    const clamped = Math.max(0, Math.min(maxScroll, targetLeft));
    rail.scrollTo({ left: clamped, behavior: "smooth" });
  }, [activeIdx, n]);

  if (n <= 1) return null;

  const pad2 = (v: number) => String(v).padStart(2, "0");

  return (
    <aside
      className={`sphot-dock${paused ? " is-paused" : ""}`}
      aria-label="精选片单切换"
      onMouseEnter={() => onPauseChange(true)}
      onMouseLeave={() => onPauseChange(false)}
      onFocus={() => onPauseChange(true)}
      onBlur={() => onPauseChange(false)}
    >
      <div className="sphot-dock-head">
        <span className="sphot-dock-counter" aria-live="polite">
          <span className="sphot-dock-cur">{pad2(activeIdx + 1)}</span>
          <span className="sphot-dock-sep" aria-hidden="true">/</span>
          <span className="sphot-dock-total">{pad2(n)}</span>
        </span>
        <div className="sphot-dock-nav">
          <button
            type="button"
            className="sphot-dock-arrow"
            title="上一部"
            aria-label="上一部"
            onClick={() => onStep(-1)}
          >
            <ChevronLeft size={14} strokeWidth={2.2} aria-hidden="true" />
          </button>
          <button
            type="button"
            className="sphot-dock-arrow"
            title="下一部"
            aria-label="下一部"
            onClick={() => onStep(1)}
          >
            <ChevronRight size={14} strokeWidth={2.2} aria-hidden="true" />
          </button>
        </div>
      </div>

      {/* 桌面端：横向玻璃缩略图胶片轨 */}
      <div className="sphot-dock-rail" ref={railRef} role="tablist" aria-label="片单缩略图">
        {items.map((item, i) => {
          const active = i === activeIdx;
          const thumb = backdropOf(item);
          return (
            <button
              key={`${item.guid}#dock-${i}`}
              type="button"
              role="tab"
              aria-selected={active}
              aria-label={`切换到 ${item.title}`}
              className={`sphot-thumb${active ? " is-active" : ""}`}
              onClick={() => onSelect(i)}
            >
              <span className="sphot-thumb-media">
                {thumb ? (
                  <img src={thumb} alt="" loading="lazy" draggable={false} />
                ) : (
                  <span className="sphot-thumb-empty">
                    <Film size={16} strokeWidth={1.7} aria-hidden="true" />
                  </span>
                )}
                <span className="sphot-thumb-scrim" aria-hidden="true" />
                <span className="sphot-thumb-title">{item.title}</span>
                {active && (
                  <span className="sphot-thumb-bar" aria-hidden="true">
                    <span key={cycleKey} className="sphot-thumb-fill" />
                  </span>
                )}
              </span>
            </button>
          );
        })}
      </div>

      {/* 窄窗口回退：紧凑进度条阵，避免与左侧影片信息争抢横向空间 */}
      <div className="sphot-dock-compact" aria-hidden="true">
        {items.map((item, i) => {
          const active = i === activeIdx;
          return (
            <button
              key={`${item.guid}#seg-${i}`}
              type="button"
              tabIndex={-1}
              className={`sphot-seg${active ? " is-active" : ""}`}
              aria-label={`切换到 ${item.title}`}
              onClick={() => onSelect(i)}
            >
              {active && <span key={cycleKey} className="sphot-seg-fill" />}
            </button>
          );
        })}
      </div>
    </aside>
  );
}
