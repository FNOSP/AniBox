// player/components/PlayerSeekBar.tsx —— Emby 风格宽幅流畅进度条。
//
// 能力：
//   · Pointer Capture 拖拽不脱手，拖动期间实时预览目标时刻，松手提交 seek；
//   · 鼠标悬停显示精准时间预览气泡（自动边缘钳制防溢出）；
//   · 绘制已缓冲段、已播放进度、以及片头/片尾跳过区间高亮标记。

import { useCallback, useRef, useState } from "react";
import { formatTime } from "../formatTime";

export interface SkipMarkerRange {
  skipStart: number;
  skipEnd: number;
}

export function PlayerSeekBar({
  position,
  duration,
  bufferedEnd,
  skipRange,
  disabled,
  onSeek,
  onScrubbingChange,
}: {
  position: number;
  duration: number;
  bufferedEnd: number;
  skipRange?: SkipMarkerRange | null;
  disabled?: boolean;
  onSeek: (sec: number) => void;
  onScrubbingChange?: (scrubbing: boolean) => void;
}) {
  const trackRef = useRef<HTMLDivElement | null>(null);
  const [dragging, setDragging] = useState(false);
  const [dragRatio, setDragRatio] = useState(0);
  const [hoverRatio, setHoverRatio] = useState<number | null>(null);

  const ratioFromClientX = useCallback((clientX: number): number => {
    const el = trackRef.current;
    if (!el) return 0;
    const rect = el.getBoundingClientRect();
    if (rect.width <= 0) return 0;
    return Math.max(0, Math.min(1, (clientX - rect.left) / rect.width));
  }, []);

  const onPointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (disabled || duration <= 0) return;
    e.preventDefault();
    e.stopPropagation();
    const r = ratioFromClientX(e.clientX);
    setDragging(true);
    setDragRatio(r);
    onScrubbingChange?.(true);
    e.currentTarget.setPointerCapture(e.pointerId);
  };

  const onPointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    if (duration <= 0) return;
    const r = ratioFromClientX(e.clientX);
    setHoverRatio(r);
    if (dragging) {
      setDragRatio(r);
    }
  };

  const finishDrag = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!dragging) return;
    const r = ratioFromClientX(e.clientX);
    setDragging(false);
    onScrubbingChange?.(false);
    try {
      e.currentTarget.releasePointerCapture(e.pointerId);
    } catch {
      /* ignore */
    }
    if (duration > 0) {
      onSeek(r * duration);
    }
  };

  const playedRatio = duration > 0 ? Math.max(0, Math.min(1, dragging ? dragRatio : position / duration)) : 0;
  const bufferedRatio = duration > 0 ? Math.max(0, Math.min(1, bufferedEnd / duration)) : 0;
  const tipRatio = dragging ? dragRatio : hoverRatio;
  const tipTime = tipRatio != null && duration > 0 ? tipRatio * duration : null;

  // 片头 / 片尾区间位置计算
  const introEndPct =
    skipRange && skipRange.skipStart > 0 && duration > 0
      ? Math.min(40, (skipRange.skipStart / duration) * 100)
      : 0;
  const outroStartPct =
    skipRange && skipRange.skipEnd > 0 && duration > skipRange.skipEnd
      ? Math.max(60, ((duration - skipRange.skipEnd) / duration) * 100)
      : 0;

  return (
    <div
      ref={trackRef}
      className={`emby-seek${dragging ? " dragging" : ""}${disabled ? " disabled" : ""}`}
      role="slider"
      aria-label="播放进度"
      aria-valuemin={0}
      aria-valuemax={Math.floor(duration)}
      aria-valuenow={Math.floor(dragging ? dragRatio * duration : position)}
      tabIndex={0}
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={finishDrag}
      onPointerCancel={finishDrag}
      onPointerLeave={() => {
        if (!dragging) setHoverRatio(null);
      }}
    >
      {tipTime != null && tipRatio != null && (
        <div
          className="emby-seek-tip"
          style={{ left: `${Math.max(4, Math.min(96, tipRatio * 100))}%` }}
        >
          {formatTime(tipTime)}
        </div>
      )}
      <div className="emby-seek-rail">
        <div className="emby-seek-buffered" style={{ width: `${bufferedRatio * 100}%` }} />
        {introEndPct > 0 && (
          <div className="emby-seek-marker" style={{ left: "0%", width: `${introEndPct}%` }} />
        )}
        {outroStartPct > 0 && (
          <div
            className="emby-seek-marker"
            style={{ left: `${outroStartPct}%`, width: `${100 - outroStartPct}%` }}
          />
        )}
        <div className="emby-seek-played" style={{ width: `${playedRatio * 100}%` }} />
        <div className="emby-seek-thumb" style={{ left: `${playedRatio * 100}%` }} />
      </div>
    </div>
  );
}
