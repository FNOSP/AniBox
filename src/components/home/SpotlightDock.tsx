/**
 * 放映厅右侧竖排进度点 + 悬停玻璃片单浮板（SpotlightDock）。
 *
 * 设计要点：
 *   - 默认态：贴靠首屏右侧可视画幅中线的纤细竖排圆点（20px 隐形热区，7px 视觉点芯），
 *     激活项拉长为竖向胶囊并内嵌平滑线性自动轮播进度填充，几乎零画幅遮挡；
 *   - 悬停态：圆点柔和淡出，原位平直展开暗透磨砂玻璃片单浮板（同心圆圆角 + 等宽序号
 *     + 上下微切键 + 16:9 剧照微卡），移出经 220ms 宽限平稳收回；
 *   - 悬停点点或浮板期间通过 onPauseChange 同步暂停自动轮播。
 */

import { useCallback, useEffect, useRef, useState } from "react";
import { ChevronDown, ChevronUp, Film } from "@/components/icons";
import { tmdbThumbUrl } from "../../lib/images";
import type { MediaItem } from "../../types";

/** 鼠标离开圆点或浮板后的收起宽限（ms），便于平滑移入浮板不闪烁 */
const CLOSE_GRACE_MS = 220;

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
  const [open, setOpen] = useState(false);
  const closeTimer = useRef<number | null>(null);
  const listRef = useRef<HTMLDivElement | null>(null);
  const n = items.length;

  const clearTimer = useCallback(() => {
    if (closeTimer.current != null) {
      window.clearTimeout(closeTimer.current);
      closeTimer.current = null;
    }
  }, []);

  const openPanel = useCallback(() => {
    clearTimer();
    if (n > 1) {
      setOpen(true);
      onPauseChange(true);
    }
  }, [clearTimer, n, onPauseChange]);

  const scheduleClose = useCallback(() => {
    clearTimer();
    closeTimer.current = window.setTimeout(() => {
      setOpen(false);
      onPauseChange(false);
    }, CLOSE_GRACE_MS);
  }, [clearTimer, onPauseChange]);

  useEffect(() => clearTimer, [clearTimer]);

  // 浮板展开或激活项切换时，只在列表容器内部柔和滚入居中，不动外层页面
  useEffect(() => {
    if (!open) return;
    const list = listRef.current;
    if (!list) return;
    const card = list.children[activeIdx] as HTMLElement | undefined;
    if (!card) return;
    const targetTop = card.offsetTop - (list.clientHeight - card.clientHeight) / 2;
    const maxScroll = Math.max(0, list.scrollHeight - list.clientHeight);
    const clamped = Math.max(0, Math.min(maxScroll, targetTop));
    list.scrollTo({ top: clamped, behavior: "smooth" });
  }, [open, activeIdx, n]);

  if (n <= 1) return null;

  const pad2 = (v: number) => String(v).padStart(2, "0");

  return (
    <aside
      className={`sphot-rail-zone${open ? " is-open" : ""}${paused ? " is-paused" : ""}`}
      aria-label="精选片单切换"
      onKeyDown={(e) => {
        if (e.key === "Escape" && open) {
          clearTimer();
          setOpen(false);
          onPauseChange(false);
        }
      }}
    >
      {/* 默认态：右侧竖排点点进度指示 */}
      <div
        className={`sphot-dots${open ? " is-hidden" : ""}`}
        onMouseEnter={openPanel}
        onMouseLeave={scheduleClose}
        role="tablist"
        aria-orientation="vertical"
        aria-label="轮播进度点"
      >
        {items.map((item, i) => {
          const active = i === activeIdx;
          return (
            <button
              key={`${item.guid}#dot-${i}`}
              type="button"
              role="tab"
              aria-selected={active}
              aria-label={`第 ${i + 1} 部：${item.title}`}
              className={`sphot-dot${active ? " is-active" : ""}`}
              onClick={() => onSelect(i)}
            >
              <span className="sphot-dot-core" aria-hidden="true">
                {active && <span key={cycleKey} className="sphot-dot-fill" />}
              </span>
            </button>
          );
        })}
      </div>

      {/* 悬停态：暗透磨砂玻璃竖排片单浮板（平直入场，无 3D 歪斜） */}
      <div
        className={`sphot-popover${open ? " is-open" : ""}`}
        onMouseEnter={openPanel}
        onMouseLeave={scheduleClose}
        aria-hidden={!open}
      >
        <div className="sphot-pop-head">
          <span className="sphot-pop-counter" aria-live="polite">
            <span className="sphot-pop-cur">{pad2(activeIdx + 1)}</span>
            <span className="sphot-pop-sep" aria-hidden="true">/</span>
            <span className="sphot-pop-total">{pad2(n)}</span>
          </span>
          <div className="sphot-pop-nav">
            <button
              type="button"
              className="sphot-pop-arrow"
              title="上一部"
              aria-label="上一部"
              tabIndex={open ? 0 : -1}
              onClick={() => onStep(-1)}
            >
              <ChevronUp size={14} strokeWidth={2.2} aria-hidden="true" />
            </button>
            <button
              type="button"
              className="sphot-pop-arrow"
              title="下一部"
              aria-label="下一部"
              tabIndex={open ? 0 : -1}
              onClick={() => onStep(1)}
            >
              <ChevronDown size={14} strokeWidth={2.2} aria-hidden="true" />
            </button>
          </div>
        </div>

        <div className="sphot-pop-list" ref={listRef}>
          {items.map((item, i) => {
            const active = i === activeIdx;
            // [perf-mem] 浮板宽仅 ~160px：仅在浮板打开时渲染缩略图，且 TMDB 图降档 w300，
            // 避免首页默认关闭态提前把 10~20 张大图全解码钉死在 GPU/渲染进程内存里。
            const rawThumb = open ? backdropOf(item) : "";
            const thumb = rawThumb ? tmdbThumbUrl(rawThumb, "w300") : "";
            return (
              <button
                key={`${item.guid}#pop-${i}`}
                type="button"
                tabIndex={open ? 0 : -1}
                aria-current={active ? "true" : undefined}
                aria-label={`切换到 ${item.title}`}
                className={`sphot-thumb${active ? " is-active" : ""}`}
                onClick={() => {
                  onSelect(i);
                  scheduleClose();
                }}
              >
                <span className="sphot-thumb-media">
                  {thumb ? (
                    <img src={thumb} alt="" loading="lazy" decoding="async" draggable={false} />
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
      </div>
    </aside>
  );
}
