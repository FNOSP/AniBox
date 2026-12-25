// player/components/MpvSeekBar.tsx —— 1:1 复刻 modernz.lua:5839-5890, 2571-2825, 7779-7953 + modernz.conf:223-231, 296-315。
// 真源规格：
//   · 行结构：[time_pos (#FFFFFF, 15px)] — 12px — [seekbar 热区 18px / 轨道 6px / 圆角 3px] — 12px — [time_end (#EBF0F5, 15px)]
//   · 轨道颜色（skin=clear + modernz.conf）：
//       底轨 rgba(255,255,255,0.35) (L2736/2740)
//       缓存 #EEEEEE @ 41% (modernz.conf:223, 306)
//       已播 #F7E1E2 (modernz.conf:225)
//       AB 循环 #2596be (modernz.conf:257)
//       把手 14.4px（seek_handle_size=0.8×18），外环 #76AC32（常态占半径 0.42，悬停 0.31），内芯 #2E741B (modernz.conf:229-231, 296-300)
//   · 交互：
//       左键点击/拖动定位 + mouse_seek_pause=yes（拖时暂停、松手恢复原状态，L7803-7840）
//       滚轮 ±10s（modernz.conf:413-414）
//       右侧时间左键切换「总时长 / 剩余时间 -MM:SS」，左右时间右键切换毫秒显示（L7925-7952）
//       悬停显示 clear 纱底胶囊时间 tooltip（#C9CDD3 60%，13px）

import { useCallback, useRef, useState } from "react";
import { formatRemaining, formatTime } from "../formatTime";

export interface ChapterMark {
  title: string;
  time: number;
}

export interface MpvSeekBarProps {
  currentSec: number;
  durationSec: number;
  bufferedSec: number;
  isLive?: boolean;
  playing: boolean;
  abLoopA?: number | null;
  abLoopB?: number | null;
  chapters?: ChapterMark[];
  introRange?: { start: number; end: number } | null;
  outroRange?: { start: number; end: number } | null;
  /** CSS 90° 顺时针伪横屏时为 true：进度条沿屏幕 Y 轴映射拖拽坐标（仅手机端） */
  rotated?: boolean;
  /** 仅渲染裸进度条轨道（供手机端独立组合时间与右侧横屏键使用；桌面端不传保持原布局） */
  trackOnly?: boolean;
  onSeek: (sec: number) => void;
  onSeekRelative: (delta: number) => void;
  onPauseForSeek?: () => void;
  onResumeAfterSeek?: () => void;
  onScrubChange?: (scrubbing: boolean) => void;
}

/** 计算指针在进度条上的比例与秒数（兼容 CSS 90° 顺时针伪横屏）。 */
export function calcSeekPosition(
  clientX: number,
  clientY: number,
  rect: { left: number; top: number; width: number; height: number },
  durationSec: number,
  rotated: boolean,
): { pct: number; sec: number } {
  if (durationSec <= 0 || !Number.isFinite(durationSec)) return { pct: 0, sec: 0 };
  const ratio = rotated
    ? rect.height > 0
      ? Math.max(0, Math.min(1, (clientY - rect.top) / rect.height))
      : 0
    : rect.width > 0
      ? Math.max(0, Math.min(1, (clientX - rect.left) / rect.width))
      : 0;
  return { pct: ratio * 100, sec: ratio * durationSec };
}

export function MpvSeekBar({
  currentSec,
  durationSec,
  bufferedSec,
  isLive = false,
  playing,
  abLoopA,
  abLoopB,
  chapters = [],
  introRange,
  outroRange,
  rotated = false,
  trackOnly = false,
  onSeek,
  onSeekRelative,
  onPauseForSeek,
  onResumeAfterSeek,
  onScrubChange,
}: MpvSeekBarProps) {
  const trackRef = useRef<HTMLDivElement | null>(null);
  const [dragging, setDragging] = useState(false);
  const [dragSec, setDragSec] = useState<number | null>(null);
  const [hover, setHover] = useState<{ pct: number; sec: number; chapter?: string } | null>(null);
  const [showRemaining, setShowRemaining] = useState(false); // modernz.conf:92 timecurrent=yes
  const [showMs, setShowMs] = useState(false); // modernz.conf:94 timems=no
  const wasPlayingBeforeDragRef = useRef(false);
  const movedDuringDragRef = useRef(false);

  const safeDur = durationSec > 0 && Number.isFinite(durationSec) ? durationSec : 0;
  const shownSec = dragging && dragSec !== null ? dragSec : currentSec;
  const playedPct = safeDur > 0 ? Math.max(0, Math.min(100, (shownSec / safeDur) * 100)) : 0;
  const bufferedPct = safeDur > 0 ? Math.max(0, Math.min(100, (bufferedSec / safeDur) * 100)) : 0;

  const findChapterAt = useCallback(
    (sec: number): string | undefined => {
      if (chapters.length === 0) return undefined;
      let cur: ChapterMark | undefined;
      for (const ch of chapters) {
        if (ch.time <= sec + 0.001) cur = ch;
        else break;
      }
      return cur?.title || undefined;
    },
    [chapters],
  );

  const calcFromPointer = useCallback(
    (clientX: number, clientY: number) => {
      const el = trackRef.current;
      if (!el || safeDur <= 0) return { pct: 0, sec: 0 };
      const r = el.getBoundingClientRect();
      return calcSeekPosition(clientX, clientY, r, safeDur, rotated);
    },
    [safeDur, rotated],
  );

  const handlePointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (isLive || safeDur <= 0) return;
    // 右键跳至最近章节（对齐 modernz.lua:7841-7856）
    if (e.button === 2 && chapters.length > 0) {
      e.preventDefault();
      e.stopPropagation();
      const { sec } = calcFromPointer(e.clientX, e.clientY);
      let nearest = chapters[0];
      let best = Infinity;
      for (const ch of chapters) {
        const d = Math.abs(ch.time - sec);
        if (d < best) {
          best = d;
          nearest = ch;
        }
      }
      if (nearest) onSeek(nearest.time);
      return;
    }
    if (e.button !== 0) return;
    e.preventDefault();
    e.stopPropagation();
    e.currentTarget.setPointerCapture(e.pointerId);
    const { pct, sec } = calcFromPointer(e.clientX, e.clientY);
    wasPlayingBeforeDragRef.current = playing;
    movedDuringDragRef.current = false;
    setDragging(true);
    setDragSec(sec);
    setHover({ pct, sec, chapter: findChapterAt(sec) });
    onScrubChange?.(true);
    onSeek(sec);
  };

  const handlePointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    if (isLive || safeDur <= 0) return;
    const { pct, sec } = calcFromPointer(e.clientX, e.clientY);
    setHover({ pct, sec, chapter: findChapterAt(sec) });
    if (dragging) {
      if (!movedDuringDragRef.current) {
        movedDuringDragRef.current = true;
        // modernz.lua:7806 mouse_seek_pause=yes：开始拖动时暂停
        if (wasPlayingBeforeDragRef.current) onPauseForSeek?.();
      }
      setDragSec(sec);
      onSeek(sec);
    }
  };

  const finishDrag = (clientX: number, clientY: number) => {
    if (!dragging) return;
    const { sec } = calcFromPointer(clientX, clientY);
    setDragging(false);
    setDragSec(null);
    onScrubChange?.(false);
    onSeek(sec);
    // modernz.lua:7835：仅当拖前正在播放且发生拖动时恢复播放
    if (movedDuringDragRef.current && wasPlayingBeforeDragRef.current) {
      onResumeAfterSeek?.();
    }
  };

  const handleWheel = (e: React.WheelEvent<HTMLDivElement>) => {
    if (isLive || safeDur <= 0) return;
    e.preventDefault();
    e.stopPropagation();
    // modernz.conf:413-414 seekbar_wheel_up=seek 10, seekbar_wheel_down=seek -10
    onSeekRelative(e.deltaY < 0 ? 10 : -10);
  };

  // AB 循环范围计算（modernz.lua:2701-2724）
  let abRange: { left: number; width: number } | null = null;
  if (safeDur > 0 && abLoopA != null) {
    let a = abLoopA;
    let b = abLoopB ?? safeDur;
    if (a > b) [a, b] = [b, a];
    const lp = Math.max(0, Math.min(100, (a / safeDur) * 100));
    const rp = Math.max(0, Math.min(100, (b / safeDur) * 100));
    if (rp > lp) abRange = { left: lp, width: rp - lp };
  }

  const introLeft = introRange && safeDur > 0 ? Math.max(0, Math.min(100, (introRange.start / safeDur) * 100)) : 0;
  const introWidth =
    introRange && safeDur > 0 && introRange.end > introRange.start
      ? Math.max(0, Math.min(100 - introLeft, ((introRange.end - introRange.start) / safeDur) * 100))
      : 0;
  const outroLeft = outroRange && safeDur > 0 ? Math.max(0, Math.min(100, (outroRange.start / safeDur) * 100)) : 0;
  const outroWidth =
    outroRange && safeDur > 0 && outroRange.end > outroRange.start
      ? Math.max(0, Math.min(100 - outroLeft, ((outroRange.end - outroRange.start) / safeDur) * 100))
      : 0;

  const isActive = dragging || hover !== null;

  const seekTrackNode = (
      <div
        ref={trackRef}
        className={`mpv-seekbar${isActive ? " active" : ""}${dragging ? " dragging" : ""}${isLive ? " is-live" : ""}`}
        role="slider"
        aria-label="播放进度"
        aria-valuemin={0}
        aria-valuemax={Math.round(safeDur)}
        aria-valuenow={Math.round(shownSec)}
        tabIndex={0}
        onPointerDown={handlePointerDown}
        onPointerMove={handlePointerMove}
        onPointerUp={(e) => {
          if (e.currentTarget.hasPointerCapture(e.pointerId)) {
            e.currentTarget.releasePointerCapture(e.pointerId);
          }
          finishDrag(e.clientX, e.clientY);
        }}
        onPointerCancel={(e) => finishDrag(e.clientX, e.clientY)}
        onPointerLeave={() => {
          if (!dragging) setHover(null);
        }}
        onWheel={handleWheel}
        onContextMenu={(e) => {
          if (chapters.length > 0) e.preventDefault();
        }}
      >
        {hover && safeDur > 0 && (
          <div
            className="mpv-seek-tooltip-wrap"
            style={{ left: `${Math.max(4, Math.min(96, hover.pct))}%` }}
          >
            {hover.chapter && <div className="mpv-tooltip mpv-seek-chapter-tip">{hover.chapter}</div>}
            <div className="mpv-tooltip">{formatTime(hover.sec, showMs)}</div>
          </div>
        )}

        <div className="mpv-seek-rail">
          {bufferedPct > 0 && (
            <div className="mpv-seek-cache" style={{ width: `${bufferedPct}%` }} />
          )}
          <div className="mpv-seek-fg" style={{ width: `${playedPct}%` }} />
          {abRange && (
            <div
              className="mpv-seek-ab"
              style={{ left: `${abRange.left}%`, width: `${abRange.width}%` }}
            />
          )}
          {introWidth > 0 && (
            <div
              className="mpv-seek-skip-mark"
              style={{ left: `${introLeft}%`, width: `${introWidth}%` }}
              title="片头区间"
            />
          )}
          {outroWidth > 0 && (
            <div
              className="mpv-seek-skip-mark"
              style={{ left: `${outroLeft}%`, width: `${outroWidth}%` }}
              title="片尾区间"
            />
          )}
          {chapters.map((ch, idx) => {
            if (idx === 0 && ch.time < 1) return null;
            if (safeDur <= 0 || ch.time <= 0 || ch.time >= safeDur) return null;
            return (
              <span
                key={`${idx}-${ch.time}`}
                className="mpv-seek-gap"
                style={{ left: `${(ch.time / safeDur) * 100}%` }}
              />
            );
          })}
        </div>

        {safeDur > 0 && (
          <div className="mpv-seek-handle" style={{ left: `${playedPct}%` }} />
        )}
      </div>
  );

  if (trackOnly) {
    return seekTrackNode;
  }

  return (
    <div className="mpv-seek-row">
      {!isLive && (
        <button
          type="button"
          className="mpv-time-pos"
          onContextMenu={(e) => {
            e.preventDefault();
            e.stopPropagation();
            setShowMs((v) => !v);
          }}
          title="右键切换毫秒显示"
        >
          {safeDur > 0 ? formatTime(shownSec, showMs) : "--:--"}
        </button>
      )}

      {seekTrackNode}

      {!isLive && (
        <button
          type="button"
          className="mpv-time-end"
          onClick={(e) => {
            e.stopPropagation();
            setShowRemaining((v) => !v);
          }}
          onContextMenu={(e) => {
            e.preventDefault();
            e.stopPropagation();
            setShowMs((v) => !v);
          }}
          title="左键切换总时长 / 剩余时间，右键切换毫秒"
        >
          {safeDur > 0
            ? showRemaining
              ? formatRemaining(safeDur - shownSec, showMs)
              : formatTime(safeDur, showMs)
            : "--:--"}
        </button>
      )}
    </div>
  );
}
