// player/hooks/useOsdVisibility.ts —— mpv ModernZ 风格 OSD 显隐与指针自动隐藏状态机。
// 真源对齐：modernz.conf:33-50 (hidetimeout=1500, keep_with_cursor=yes, fadeduration=200, osc_on_start=both)。

import { useCallback, useEffect, useRef, useState } from "react";

export const MPV_HIDE_TIMEOUT_MS = 1500; // modernz.conf:33 hidetimeout=1500

export function useOsdVisibility(opts: {
  playing: boolean;
  pinned: boolean;
  hideDelayMs?: number;
}) {
  const { playing, pinned, hideDelayMs = MPV_HIDE_TIMEOUT_MS } = opts;
  const [osdVisible, setOsdVisible] = useState(true);
  const timerRef = useRef<number | null>(null);

  const clearTimer = useCallback(() => {
    if (timerRef.current !== null) {
      window.clearTimeout(timerRef.current);
      timerRef.current = null;
    }
  }, []);

  const scheduleHide = useCallback(() => {
    clearTimer();
    if (pinned) return;
    timerRef.current = window.setTimeout(() => {
      setOsdVisible(false);
    }, hideDelayMs);
  }, [clearTimer, pinned, hideDelayMs]);

  const wakeOsd = useCallback(() => {
    setOsdVisible(true);
    scheduleHide();
  }, [scheduleHide]);

  const hideOsdSoon = useCallback(
    (delayMs = 260) => {
      clearTimer();
      if (pinned) return;
      timerRef.current = window.setTimeout(() => {
        setOsdVisible(false);
      }, delayMs);
    },
    [clearTimer, pinned],
  );

  useEffect(() => {
    if (pinned) {
      clearTimer();
      setOsdVisible(true);
      return;
    }
    if (osdVisible) {
      scheduleHide();
    }
    return clearTimer;
  }, [playing, pinned, osdVisible, clearTimer, scheduleHide]);

  const cursorHidden = !osdVisible && !pinned;
  return { osdVisible, cursorHidden, wakeOsd, hideOsdSoon };
}
