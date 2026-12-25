// player/hooks/useOsdVisibility.ts —— mpv ModernZ 风格 OSD 显隐与指针自动隐藏状态机。
// 真源对齐：modernz.conf:33-50 (hidetimeout=1500, keep_with_cursor=yes, fadeduration=200, osc_on_start=both)。

import { useCallback, useEffect, useRef, useState } from "react";

export const MPV_HIDE_TIMEOUT_MS = 1500; // modernz.conf:33 hidetimeout=1500
const WAKE_THROTTLE_MS = 120;

export function useOsdVisibility(opts: {
  playing: boolean;
  pinned: boolean;
  hideDelayMs?: number;
}) {
  const { playing, pinned, hideDelayMs = MPV_HIDE_TIMEOUT_MS } = opts;
  const [osdVisible, setOsdVisible] = useState(true);
  const osdVisibleRef = useRef(true);
  osdVisibleRef.current = osdVisible;
  const pinnedRef = useRef(pinned);
  pinnedRef.current = pinned;
  const timerRef = useRef<number | null>(null);
  const lastWakeRef = useRef(0);

  const clearTimer = useCallback(() => {
    if (timerRef.current !== null) {
      window.clearTimeout(timerRef.current);
      timerRef.current = null;
    }
  }, []);

  const scheduleHide = useCallback(() => {
    clearTimer();
    if (pinnedRef.current) return;
    timerRef.current = window.setTimeout(() => {
      timerRef.current = null;
      setOsdVisible(false);
    }, hideDelayMs);
  }, [clearTimer, hideDelayMs]);

  const wakeOsd = useCallback(() => {
    // 已被固定（悬停在底栏/顶栏/弹窗上）且已可见时直接短路，避免 120Hz mousemove 空转
    if (pinnedRef.current && osdVisibleRef.current) return;
    const now = performance.now();
    if (osdVisibleRef.current && now - lastWakeRef.current < WAKE_THROTTLE_MS) return;
    lastWakeRef.current = now;
    if (!osdVisibleRef.current) {
      osdVisibleRef.current = true;
      setOsdVisible(true);
    }
    scheduleHide();
  }, [scheduleHide]);

  const hideOsdSoon = useCallback(
    (delayMs = 260) => {
      clearTimer();
      if (pinnedRef.current) return;
      timerRef.current = window.setTimeout(() => {
        timerRef.current = null;
        setOsdVisible(false);
      }, delayMs);
    },
    [clearTimer],
  );

  const toggleOsd = useCallback(() => {
    if (pinnedRef.current) return;
    clearTimer();
    if (osdVisibleRef.current) {
      osdVisibleRef.current = false;
      setOsdVisible(false);
    } else {
      osdVisibleRef.current = true;
      setOsdVisible(true);
      scheduleHide();
    }
  }, [clearTimer, scheduleHide]);

  useEffect(() => {
    if (pinned) {
      clearTimer();
      if (!osdVisibleRef.current) {
        osdVisibleRef.current = true;
        setOsdVisible(true);
      }
      return;
    }
    if (osdVisible) {
      scheduleHide();
    }
    return clearTimer;
  }, [playing, pinned, osdVisible, clearTimer, scheduleHide]);

  const cursorHidden = !osdVisible && !pinned;
  return { osdVisible, cursorHidden, wakeOsd, hideOsdSoon, toggleOsd };
}
