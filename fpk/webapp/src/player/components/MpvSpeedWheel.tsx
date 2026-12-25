// player/components/MpvSpeedWheel.tsx —— 1:1 复刻 modernz.lua:4121-4136, 5140-5271 螺旋测微器式竖向倍速轮盘。
// 真源规格：
//   · 28 档：0.1~2.0 步进 0.1（20 档），3~10 整档（8 档）；
//   · 可见 9 行（MENU.row_h = 32px），当前档居中放大高亮（26px 粗体），远离渐次缩小（20 - d*2.5, 下限 13px）并变淡；
//   · 左侧刻度线：当前档 44px、主档 30px、次档 20px，高 3px 圆角 1.5px；
//   · 右侧数值列固定左对齐；
//   · 交互（lc-2055）：滚轮下滚加速（idx + 1）、上滚减速（idx - 1）；按住左键上下拖动调档（松手不误触单击）；单击选档；
//   · 底部一行提示：「滚轮或上下拖动调节」（12px）。

import { useMemo, useRef, useState } from "react";

export interface SpeedWheelItem {
  label: string;
  speed: number;
  major: boolean;
}

export const MPV_SPEED_ITEMS: SpeedWheelItem[] = (() => {
  const list: SpeedWheelItem[] = [];
  for (let i = 1; i <= 20; i++) {
    const val = i / 10;
    list.push({
      label: val.toFixed(1),
      speed: val,
      major: val >= 1 && Math.abs(val - Math.round(val)) < 0.001,
    });
  }
  for (let i = 3; i <= 10; i++) {
    list.push({ label: String(i), speed: i, major: true });
  }
  return list;
})();

export function speedToIndex(v: number): number {
  const safe = Number.isFinite(v) && v > 0 ? v : 1;
  if (safe <= 2.0001) {
    return Math.max(0, Math.min(19, Math.round(safe * 10) - 1));
  }
  return Math.max(20, Math.min(27, 20 + Math.round(safe) - 3));
}

const VISIBLE_ROWS = 9;
const ROW_H = 38;

export function MpvSpeedWheel({
  currentSpeed,
  rotated = false,
  onChangeSpeed,
  onDraggingChange,
}: {
  currentSpeed: number;
  rotated?: boolean;
  onChangeSpeed: (speed: number) => void;
  onDraggingChange?: (dragging: boolean) => void;
}) {
  const activeIdx = speedToIndex(currentSpeed);
  const [hoverIdx, setHoverIdx] = useState<number | null>(null);
  const dragRef = useRef<{
    startX: number;
    startY: number;
    startIdx: number;
    curIdx: number;
    tappedIdx: number | null;
    moved: boolean;
  } | null>(null);

  const centerRow = Math.ceil(VISIBLE_ROWS / 2) - 1; // 4 (0-based)
  const scroll = Math.max(0, Math.min(MPV_SPEED_ITEMS.length - VISIBLE_ROWS, activeIdx - centerRow));

  const visibleItems = useMemo(() => {
    const out: Array<{ item: SpeedWheelItem; idx: number; row: number }> = [];
    for (let r = 0; r < VISIBLE_ROWS; r++) {
      const idx = scroll + r;
      const item = MPV_SPEED_ITEMS[idx];
      if (item) out.push({ item, idx, row: r });
    }
    return out;
  }, [scroll]);

  const focusRow = Math.max(
    0,
    visibleItems.findIndex((x) => x.idx === activeIdx),
  );

  const applyIdx = (nextIdx: number) => {
    const clamped = Math.max(0, Math.min(MPV_SPEED_ITEMS.length - 1, nextIdx));
    onChangeSpeed(MPV_SPEED_ITEMS[clamped].speed);
  };

  return (
    <div
      className="mpv-speed-wheel"
      onWheel={(e) => {
        e.preventDefault();
        e.stopPropagation();
        // 对齐 modernz.lua:5250-5257 (lc-2055)：下滚加速(+1)，上滚减速(-1)
        applyIdx(activeIdx + (e.deltaY > 0 ? 1 : -1));
      }}
      onPointerDown={(e) => {
        if (e.button !== 0) return;
        e.preventDefault();
        e.stopPropagation();
        e.currentTarget.setPointerCapture(e.pointerId);
        const rowEl = (e.target as HTMLElement | null)?.closest<HTMLElement>("[data-speed-idx]");
        const tappedIdx = rowEl ? Number(rowEl.dataset.speedIdx) : null;
        dragRef.current = {
          startX: e.clientX,
          startY: e.clientY,
          startIdx: activeIdx,
          curIdx: activeIdx,
          tappedIdx: tappedIdx !== null && Number.isFinite(tappedIdx) ? tappedIdx : null,
          moved: false,
        };
        onDraggingChange?.(true);
      }}
      onPointerMove={(e) => {
        const d = dragRef.current;
        if (!d) return;
        // CSS 90° 顺时针伪横屏时，局部向上拖对应屏幕向右拖（clientX 增大）
        const deltaAlongWheel = rotated ? e.clientX - d.startX : d.startY - e.clientY;
        if (Math.abs(deltaAlongWheel) >= 3) d.moved = true;
        const nextIdx = Math.max(
          0,
          Math.min(MPV_SPEED_ITEMS.length - 1, d.startIdx + Math.round(deltaAlongWheel / ROW_H)),
        );
        if (nextIdx !== d.curIdx) {
          d.curIdx = nextIdx;
          applyIdx(nextIdx);
        }
      }}
      onPointerUp={(e) => {
        if (e.currentTarget.hasPointerCapture(e.pointerId)) {
          e.currentTarget.releasePointerCapture(e.pointerId);
        }
        const d = dragRef.current;
        dragRef.current = null;
        onDraggingChange?.(false);
        const targetIdx = d?.tappedIdx ?? hoverIdx;
        if (d && !d.moved && targetIdx !== null) {
          applyIdx(targetIdx);
        }
      }}
      onPointerCancel={() => {
        dragRef.current = null;
        onDraggingChange?.(false);
      }}
    >
      <div className="mpv-menu-header">
        <span className="mpv-menu-title">播放速度</span>
      </div>
      <div className="mpv-speed-wheel-list">
        {visibleItems.map(({ item, idx, row }) => {
          const dist = Math.abs(row - focusRow);
          const isCenter = dist === 0;
          const fs = isCenter ? 28 : Math.max(14, Math.floor(21 - dist * 2.4));
          const textOpacity = isCenter ? 1 : Math.max(0.22, 1 - (0x46 + dist * 0x34) / 255);
          const tickOpacity = isCenter ? 1 : Math.max(0.32, 1 - (0x30 + dist * 0x2e) / 255);
          const tickW = isCenter ? 52 : item.major ? 34 : 22;
          return (
            <div
              key={item.label}
              data-speed-idx={idx}
              className={`mpv-speed-row${isCenter ? " is-focus" : ""}${hoverIdx === idx ? " is-hover" : ""}`}
              onMouseEnter={() => setHoverIdx(idx)}
              onMouseLeave={() => setHoverIdx((cur) => (cur === idx ? null : cur))}
            >
              <span
                className="mpv-speed-tick"
                style={{ width: `${tickW}px`, opacity: tickOpacity }}
              />
              <span
                className="mpv-speed-val"
                style={{
                  fontSize: `${fs}px`,
                  fontWeight: isCenter ? 700 : 400,
                  opacity: textOpacity,
                }}
              >
                {item.label}
              </span>
            </div>
          );
        })}
      </div>
      <div className="mpv-speed-hint">滚轮或上下拖动调节</div>
    </div>
  );
}
