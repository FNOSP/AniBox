// player/hooks/usePlayerHotkeys.ts —— 1:1 复刻桌面端 mpv input.conf 快捷键 + evafast.lua 长按 → 临时 2× 加速。
// 真源对照：D:\GitHub\AniBox\third_party\fntv-mpv\portable_config\input.conf (L19-L254) + scripts/evafast.lua (L13-L52)。

import { useEffect, useRef } from "react";

export interface MpvHotkeyActions {
  togglePlay: () => void;
  seekRelative: (deltaSec: number) => void;
  seekPercent: (pct: number) => void;
  frameStep: (delta: -1 | 1) => void;
  adjustVolume: (delta: number) => void;
  toggleMute: () => void;
  stepSpeed: (delta: number) => void;
  resetSpeed: () => void;
  startEvafast: () => void;
  stopEvafast: () => void;
  manualSkip: () => void;
  toggleAbLoop: () => void;
  toggleFileLoop: () => void;
  toggleFullscreen: () => void;
  exitFullscreenOrClose: () => void;
  cycleAudio: () => void;
  cycleSub: () => void;
  stepSubOffset: (delta: number) => void;
  stepSubScale: (delta: number) => void;
  stepSubBottom: (delta: number) => void;
  toggleDanmaku: () => void;
  toggleDetail: () => void;
  togglePlaylist: () => void;
  prevEp: () => void;
  nextEp: () => void;
  adjustEqualizer: (key: "contrast" | "brightness" | "gamma" | "saturation" | "hue", delta: number) => void;
  resetEqualizer: () => void;
  togglePanscan: () => void;
  cycleAspect: () => void;
  stepZoom: (delta: number) => void;
  resetTransform: () => void;
  screenshot: () => void;
  toggleFormatBadge: () => void;
}

function isEditableTarget(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false;
  const tag = target.tagName;
  if (tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT") return true;
  return target.isContentEditable;
}

const EVAFAST_HOLD_MS = 260; // 长按 → 超过 260ms 进入临时 2.0× 倍速

export function usePlayerHotkeys(actions: MpvHotkeyActions, enabled = true) {
  const actionsRef = useRef(actions);
  actionsRef.current = actions;

  useEffect(() => {
    if (!enabled) return;

    let rightHoldTimer: number | null = null;
    let rightDown = false;
    let evafastActive = false;

    const clearRightHold = () => {
      if (rightHoldTimer !== null) {
        window.clearTimeout(rightHoldTimer);
        rightHoldTimer = null;
      }
    };

    const onKeyDown = (e: KeyboardEvent) => {
      if (isEditableTarget(e.target)) return;
      const a = actionsRef.current;

      // 长按 → 进入 evafast 2×，短按松手后触发 +5s（evafast.lua + input.conf:41）
      if (e.key === "ArrowRight" && !e.ctrlKey && !e.altKey && !e.metaKey && !e.shiftKey) {
        e.preventDefault();
        if (e.repeat) return;
        rightDown = true;
        evafastActive = false;
        clearRightHold();
        rightHoldTimer = window.setTimeout(() => {
          rightHoldTimer = null;
          if (rightDown) {
            evafastActive = true;
            a.startEvafast();
          }
        }, EVAFAST_HOLD_MS);
        return;
      }

      // Ctrl 组合键（input.conf:33, 108-109, 119-120, 124 + fntv_format_badge:63）
      if (e.ctrlKey && !e.altKey && !e.metaKey) {
        const k = e.key.toLowerCase();
        if (e.key === "Backspace") {
          e.preventDefault();
          a.resetSpeed();
          a.resetTransform();
          return;
        }
        if (k === "z") {
          e.preventDefault();
          a.stepSubBottom(2);
          return;
        }
        if (k === "x") {
          e.preventDefault();
          a.stepSubBottom(-2);
          return;
        }
        if (e.key === "-" || e.key === "_") {
          e.preventDefault();
          a.stepZoom(-0.1);
          return;
        }
        if (e.key === "=" || e.key === "+") {
          e.preventDefault();
          a.stepZoom(0.1);
          return;
        }
        if (k === "u") {
          e.preventDefault();
          a.toggleFormatBadge();
          return;
        }
        return;
      }

      if (e.metaKey || e.altKey) return;

      // Shift+Backspace：均衡器重置（input.conf:83）
      if (e.shiftKey && e.key === "Backspace") {
        e.preventDefault();
        a.resetEqualizer();
        return;
      }

      switch (e.key) {
        case " ":
        case "k":
        case "K":
          e.preventDefault();
          a.togglePlay();
          return;
        case "ArrowLeft":
          e.preventDefault();
          a.seekRelative(-5); // input.conf:40 LEFT seek -5 exact
          return;
        case "ArrowUp":
          e.preventDefault();
          a.adjustVolume(0.05); // input.conf:253 UP add volume 5
          return;
        case "ArrowDown":
          e.preventDefault();
          a.adjustVolume(-0.05); // input.conf:254 DOWN add volume -5
          return;
        case "-":
          e.preventDefault();
          a.adjustVolume(-0.01); // input.conf:86
          return;
        case "=":
          e.preventDefault();
          a.adjustVolume(0.01); // input.conf:87
          return;
        case "m":
        case "M":
          e.preventDefault();
          a.toggleMute(); // input.conf:88
          return;
        case "[":
          e.preventDefault();
          a.stepSpeed(-0.1); // input.conf:30
          return;
        case "]":
          e.preventDefault();
          a.stepSpeed(0.1); // input.conf:31
          return;
        case "Backspace":
          e.preventDefault();
          a.manualSkip(); // input.conf:32 BS smart_skip/manual-skip
          return;
        case "r":
          e.preventDefault();
          a.toggleAbLoop(); // input.conf:36 r ab-loop
          return;
        case "R":
          e.preventDefault();
          a.toggleFileLoop(); // input.conf:37 R cycle loop-file
          return;
        case ",":
          e.preventDefault();
          a.frameStep(-1); // input.conf:38 frame-back-step
          return;
        case ".":
          e.preventDefault();
          a.frameStep(1); // input.conf:39 frame-step
          return;
        case "<":
          e.preventDefault();
          a.prevEp(); // input.conf:45 playlist-prev
          return;
        case ">":
          e.preventDefault();
          a.nextEp(); // input.conf:46 playlist-next
          return;
        case "a":
          e.preventDefault();
          a.cycleAudio(); // input.conf:19
          return;
        case "l":
          e.preventDefault();
          a.cycleSub(); // input.conf:20
          return;
        case "z":
          e.preventDefault();
          a.stepSubOffset(-0.1); // input.conf:106
          return;
        case "x":
          e.preventDefault();
          a.stepSubOffset(0.1); // input.conf:107
          return;
        case "Z":
          e.preventDefault();
          a.stepSubScale(-0.1); // input.conf:110
          return;
        case "X":
          e.preventDefault();
          a.stepSubScale(0.1); // input.conf:111
          return;
        case "o":
          e.preventDefault();
          a.togglePlaylist(); // input.conf:14
          return;
        case "Tab":
        case "i":
        case "I":
          e.preventDefault();
          a.toggleDetail(); // input.conf:53
          return;
        case "s":
        case "S":
          e.preventDefault();
          a.screenshot(); // input.conf:61-62
          return;
        case "p":
          e.preventDefault();
          a.togglePanscan(); // input.conf:121
          return;
        case "g":
          e.preventDefault();
          a.cycleAspect(); // input.conf:126
          return;
        case "d":
        case "D":
          e.preventDefault();
          a.toggleDanmaku();
          return;
        case "Enter":
        case "f":
        case "F":
          e.preventDefault();
          a.toggleFullscreen(); // input.conf:118
          return;
        case "Escape":
          e.preventDefault();
          a.exitFullscreenOrClose(); // input.conf:252
          return;
        // 视频均衡器 1-0（input.conf:72-81）
        case "1":
          e.preventDefault();
          a.adjustEqualizer("contrast", -1);
          return;
        case "2":
          e.preventDefault();
          a.adjustEqualizer("contrast", 1);
          return;
        case "3":
          e.preventDefault();
          a.adjustEqualizer("brightness", -1);
          return;
        case "4":
          e.preventDefault();
          a.adjustEqualizer("brightness", 1);
          return;
        case "5":
          e.preventDefault();
          a.adjustEqualizer("gamma", -1);
          return;
        case "6":
          e.preventDefault();
          a.adjustEqualizer("gamma", 1);
          return;
        case "7":
          e.preventDefault();
          a.adjustEqualizer("saturation", -1);
          return;
        case "8":
          e.preventDefault();
          a.adjustEqualizer("saturation", 1);
          return;
        case "9":
          e.preventDefault();
          a.adjustEqualizer("hue", -1);
          return;
        case "0":
          e.preventDefault();
          a.adjustEqualizer("hue", 1);
          return;
      }
    };

    const onKeyUp = (e: KeyboardEvent) => {
      if (e.key === "ArrowRight" && rightDown) {
        rightDown = false;
        clearRightHold();
        const a = actionsRef.current;
        if (evafastActive) {
          evafastActive = false;
          a.stopEvafast();
        } else {
          a.seekRelative(5);
        }
      }
    };

    const onBlur = () => {
      if (rightDown || evafastActive) {
        rightDown = false;
        clearRightHold();
        if (evafastActive) {
          evafastActive = false;
          actionsRef.current.stopEvafast();
        }
      }
    };

    window.addEventListener("keydown", onKeyDown);
    window.addEventListener("keyup", onKeyUp);
    window.addEventListener("blur", onBlur);
    return () => {
      clearRightHold();
      window.removeEventListener("keydown", onKeyDown);
      window.removeEventListener("keyup", onKeyUp);
      window.removeEventListener("blur", onBlur);
    };
  }, [enabled]);
}
