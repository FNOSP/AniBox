// player/hooks/usePlayerHotkeys.ts —— Emby 影院网页播放器全局快捷键。
//
// 键位表（对齐 Emby Web / 现代网页播放器肌肉记忆）：
//   Space / K       播放 / 暂停
//   ArrowLeft / J   快退 10 秒（Shift+← 微调 5 秒）
//   ArrowRight / L  快进 30 秒（Shift+→ 微调 5 秒）
//   ArrowUp / Down  音量 +5% / -5%
//   M               静音切换
//   F               全屏切换
//   C               打开 / 关闭字幕菜单
//   D               弹幕显示开关
//   I               媒体统计信息（Stats for Nerds）开关
//   N / P           下一集 / 上一集
//   0-9             按 0%–90% 跳转进度
//   Escape          依次关闭弹层 / 退出全屏 / 返回详情页

import { useEffect } from "react";

export interface PlayerHotkeyActions {
  onTogglePlay: () => void;
  onSeekRelative: (deltaSec: number) => void;
  onSeekPercent: (ratio: number) => void;
  onVolumeDelta: (delta: number) => void;
  onToggleMute: () => void;
  onToggleFullscreen: () => void;
  onToggleSubtitleMenu: () => void;
  onToggleDanmaku: () => void;
  onToggleStats: () => void;
  onNextEpisode?: () => void;
  onPrevEpisode?: () => void;
  onEscape: () => void;
}

export function usePlayerHotkeys(actions: PlayerHotkeyActions) {
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement | null;
      if (
        target &&
        (target.tagName === "INPUT" ||
          target.tagName === "TEXTAREA" ||
          target.tagName === "SELECT" ||
          target.isContentEditable)
      ) {
        return;
      }
      if (e.ctrlKey || e.metaKey || e.altKey) return;

      const key = e.key;
      if (key === "Escape") {
        e.preventDefault();
        e.stopPropagation();
        actions.onEscape();
        return;
      }
      if (key === " " || key === "k" || key === "K") {
        e.preventDefault();
        actions.onTogglePlay();
        return;
      }
      if (key === "ArrowLeft" || key === "j" || key === "J") {
        e.preventDefault();
        actions.onSeekRelative(e.shiftKey ? -5 : -10);
        return;
      }
      if (key === "ArrowRight" || key === "l" || key === "L") {
        e.preventDefault();
        actions.onSeekRelative(e.shiftKey ? 5 : 30);
        return;
      }
      if (key === "ArrowUp") {
        e.preventDefault();
        actions.onVolumeDelta(0.05);
        return;
      }
      if (key === "ArrowDown") {
        e.preventDefault();
        actions.onVolumeDelta(-0.05);
        return;
      }
      if (key === "m" || key === "M") {
        e.preventDefault();
        actions.onToggleMute();
        return;
      }
      if (key === "f" || key === "F") {
        e.preventDefault();
        actions.onToggleFullscreen();
        return;
      }
      if (key === "c" || key === "C") {
        e.preventDefault();
        actions.onToggleSubtitleMenu();
        return;
      }
      if (key === "d" || key === "D") {
        e.preventDefault();
        actions.onToggleDanmaku();
        return;
      }
      if (key === "i" || key === "I") {
        e.preventDefault();
        actions.onToggleStats();
        return;
      }
      if ((key === "n" || key === "N") && actions.onNextEpisode) {
        e.preventDefault();
        actions.onNextEpisode();
        return;
      }
      if ((key === "p" || key === "P") && actions.onPrevEpisode) {
        e.preventDefault();
        actions.onPrevEpisode();
        return;
      }
      if (key >= "0" && key <= "9") {
        e.preventDefault();
        actions.onSeekPercent(Number(key) / 10);
      }
    };
    window.addEventListener("keydown", onKeyDown, true);
    return () => window.removeEventListener("keydown", onKeyDown, true);
  }, [actions]);
}
