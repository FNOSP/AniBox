// player/hooks/useMobileGestures.ts —— 手机端播放器触控手势引擎（仅 isMobilePlayer=true 生效）。
//
// 手势约定（对齐飞牛官方 APP / 主流移动视频客户端）：
//   · 锁屏态（screenLocked=true）：屏蔽全部播放与倍速手势，单击舞台仅短暂唤醒右侧解锁键；
//   · 未锁屏且有弹窗打开：单击舞台空白区直接关闭弹窗，不误暂停；
//   · 未锁屏无弹窗：
//       - 单击：切换顶/底控制栏显隐（不再误暂停）；
//       - 双击（260ms 内、位移 <48px）：播放 / 暂停（播完态为重播）；
//       - 长按（≥380ms 且位移 <14px，非直播且播放中）：临时 2.0× 倍速快进，松手恢复原倍速；
//   · 桌面网页端（enabled=false）全部 handler 为空，零影响桌面单击暂停/双击全屏。

import { useCallback, useEffect, useRef } from "react";

const DOUBLE_TAP_WINDOW_MS = 260;
const DOUBLE_TAP_MAX_DIST = 48;
const LONG_PRESS_DELAY_MS = 380;
const TAP_MAX_MOVE = 14;

const INTERACTIVE_SELECTOR =
  ".mpv-bottom-wrap, .mpv-mobile-bottom, .mpv-top-bar, .mpv-menu-popup, .mpv-mobile-lock-btn, .mpv-skip-btn, .mpv-unmute-pill, .mpv-error-card, .mpv-stalled-box, button, input, a";

export interface UseMobileGesturesOptions {
  enabled: boolean;
  screenLocked: boolean;
  menuOpen: boolean;
  isLive: boolean;
  playing: boolean;
  eofReached: boolean;
  onToggleOsd: () => void;
  onCloseMenu: () => void;
  onPulseLockHint: () => void;
  onTogglePlay: () => void;
  onReplay: () => void;
  onStartFastForward: () => void;
  onStopFastForward: () => void;
}

export function useMobileGestures(opts: UseMobileGesturesOptions) {
  const optsRef = useRef(opts);
  optsRef.current = opts;

  const activePointerRef = useRef<{
    id: number;
    startX: number;
    startY: number;
    moved: boolean;
    longPressed: boolean;
  } | null>(null);

  const longPressTimerRef = useRef<number | null>(null);
  const singleTapTimerRef = useRef<number | null>(null);
  const lastTapRef = useRef<{ time: number; x: number; y: number } | null>(null);

  const clearLongPress = useCallback(() => {
    if (longPressTimerRef.current !== null) {
      window.clearTimeout(longPressTimerRef.current);
      longPressTimerRef.current = null;
    }
  }, []);

  const clearSingleTap = useCallback(() => {
    if (singleTapTimerRef.current !== null) {
      window.clearTimeout(singleTapTimerRef.current);
      singleTapTimerRef.current = null;
    }
  }, []);

  useEffect(() => {
    return () => {
      clearLongPress();
      clearSingleTap();
    };
  }, [clearLongPress, clearSingleTap]);

  const stopIfLongPressed = useCallback(() => {
    clearLongPress();
    const ptr = activePointerRef.current;
    if (ptr?.longPressed) {
      ptr.longPressed = false;
      optsRef.current.onStopFastForward();
    }
  }, [clearLongPress]);

  const onStagePointerDown = useCallback(
    (e: React.PointerEvent<HTMLElement>) => {
      const cur = optsRef.current;
      if (!cur.enabled) return;
      if (e.button !== 0 && e.pointerType === "mouse") return;
      const target = e.target as HTMLElement | null;
      if (target?.closest(INTERACTIVE_SELECTOR)) return;

      // 多指触控时取消单指手势，防止缩放手势误触
      if (activePointerRef.current && activePointerRef.current.id !== e.pointerId) {
        stopIfLongPressed();
        activePointerRef.current = null;
        return;
      }

      activePointerRef.current = {
        id: e.pointerId,
        startX: e.clientX,
        startY: e.clientY,
        moved: false,
        longPressed: false,
      };

      // 未锁屏、无弹窗、非直播、正在播放时允许长按 2× 倍速
      clearLongPress();
      if (!cur.screenLocked && !cur.menuOpen && !cur.isLive && cur.playing) {
        longPressTimerRef.current = window.setTimeout(() => {
          longPressTimerRef.current = null;
          const ptr = activePointerRef.current;
          if (!ptr || ptr.moved) return;
          ptr.longPressed = true;
          clearSingleTap();
          lastTapRef.current = null;
          optsRef.current.onStartFastForward();
        }, LONG_PRESS_DELAY_MS);
      }
    },
    [clearLongPress, clearSingleTap, stopIfLongPressed],
  );

  const onStagePointerMove = useCallback(
    (e: React.PointerEvent<HTMLElement>) => {
      const ptr = activePointerRef.current;
      if (!ptr || ptr.id !== e.pointerId) return;
      if (!ptr.moved) {
        const dx = e.clientX - ptr.startX;
        const dy = e.clientY - ptr.startY;
        if (Math.hypot(dx, dy) > TAP_MAX_MOVE) {
          ptr.moved = true;
          clearLongPress();
        }
      }
    },
    [clearLongPress],
  );

  const onStagePointerUp = useCallback(
    (e: React.PointerEvent<HTMLElement>) => {
      const ptr = activePointerRef.current;
      if (!ptr || ptr.id !== e.pointerId) return;
      clearLongPress();
      activePointerRef.current = null;

      if (ptr.longPressed) {
        optsRef.current.onStopFastForward();
        return;
      }
      if (ptr.moved) return;

      const cur = optsRef.current;
      if (!cur.enabled) return;

      // 锁屏态：仅唤醒解锁按钮
      if (cur.screenLocked) {
        cur.onPulseLockHint();
        return;
      }

      // 菜单展开态：点击空白处立即收起菜单
      if (cur.menuOpen) {
        clearSingleTap();
        lastTapRef.current = null;
        cur.onCloseMenu();
        return;
      }

      const now = performance.now();
      const prev = lastTapRef.current;
      if (
        prev &&
        now - prev.time <= DOUBLE_TAP_WINDOW_MS &&
        Math.hypot(e.clientX - prev.x, e.clientY - prev.y) <= DOUBLE_TAP_MAX_DIST
      ) {
        // 双击：暂停 / 播放
        clearSingleTap();
        lastTapRef.current = null;
        if (cur.eofReached) cur.onReplay();
        else cur.onTogglePlay();
        return;
      }

      // 暂存单击，等待双击窗口结束后切换 OSD 显隐
      lastTapRef.current = { time: now, x: e.clientX, y: e.clientY };
      clearSingleTap();
      singleTapTimerRef.current = window.setTimeout(() => {
        singleTapTimerRef.current = null;
        lastTapRef.current = null;
        optsRef.current.onToggleOsd();
      }, DOUBLE_TAP_WINDOW_MS);
    },
    [clearLongPress, clearSingleTap],
  );

  const onStagePointerCancel = useCallback(
    (e: React.PointerEvent<HTMLElement>) => {
      const ptr = activePointerRef.current;
      if (!ptr || ptr.id !== e.pointerId) return;
      stopIfLongPressed();
      activePointerRef.current = null;
    },
    [stopIfLongPressed],
  );

  return {
    onStagePointerDown,
    onStagePointerMove,
    onStagePointerUp,
    onStagePointerCancel,
  };
}
