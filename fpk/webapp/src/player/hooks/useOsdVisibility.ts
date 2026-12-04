// player/hooks/useOsdVisibility.ts —— Emby 风格 OSD 自动显隐与指针隐藏状态机。
//
// 行为约定：
//   · 暂停、有任意菜单/抽屉打开、拖拽进度条或指针停留在底栏/顶栏控件区时，OSD 常显；
//   · 正常播放且无上述锁定条件时，静止 3000ms 后平滑淡出 OSD 并隐藏鼠标指针；
//   · 鼠标移动、点击、触摸或触发快捷键时立即唤出并重新计时。

import { useCallback, useEffect, useRef, useState } from "react";

const IDLE_HIDE_MS = 3000;

export function useOsdVisibility({
  playing,
  pinned,
}: {
  playing: boolean;
  /** 存在打开的弹窗/抽屉、正在拖拽进度条或悬停在控制栏上时置 true。 */
  pinned: boolean;
}) {
  const [visible, setVisible] = useState(true);
  const timerRef = useRef<number | null>(null);

  const clearTimer = useCallback(() => {
    if (timerRef.current !== null) {
      window.clearTimeout(timerRef.current);
      timerRef.current = null;
    }
  }, []);

  const scheduleHide = useCallback(() => {
    clearTimer();
    if (!playing || pinned) return;
    timerRef.current = window.setTimeout(() => {
      setVisible(false);
    }, IDLE_HIDE_MS);
  }, [clearTimer, playing, pinned]);

  const wake = useCallback(() => {
    setVisible(true);
    scheduleHide();
  }, [scheduleHide]);

  const hideNow = useCallback(() => {
    clearTimer();
    if (playing && !pinned) setVisible(false);
  }, [clearTimer, playing, pinned]);

  useEffect(() => {
    if (!playing || pinned) {
      clearTimer();
      setVisible(true);
      return;
    }
    scheduleHide();
    return clearTimer;
  }, [playing, pinned, scheduleHide, clearTimer]);

  return {
    osdVisible: visible || !playing || pinned,
    cursorHidden: !visible && playing && !pinned,
    wakeOsd: wake,
    hideOsd: hideNow,
  };
}
