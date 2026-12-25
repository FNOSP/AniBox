// player/hooks/useMobilePlayerMode.ts —— 精准判定是否以「手机端页面」打开播放器。
//
// 隔离原则（硬性）：
//   · 桌面网页打开（鼠标 pointer: fine、非移动 UA、常规窗口尺寸）始终返回 false，
//     保持原有桌面 mpv ModernZ 体验与样式 100% 零改动；
//   · 真实手机浏览器 / 飞牛 App WebView / 微信等（无论竖屏 390×844 或横屏 844×390）稳定返回 true；
//   · 桌面浏览器切手机竖屏预览（如 390×844）返回 true，并在进入 CSS 90° 伪横屏后维持 true 不抖动。

import { useEffect, useState } from "react";

const MOBILE_UA_RE = /Android|iPhone|iPod|Mobile|HarmonyOS|MicroMessenger/i;

export interface MobileEnvSnapshot {
  innerWidth: number;
  innerHeight: number;
  coarsePointer: boolean;
  maxTouchPoints: number;
  userAgent: string;
}

/** 纯函数判定（便于单元测试与 vm 双向验证）。 */
export function detectMobilePlayerEnv(env: MobileEnvSnapshot): boolean {
  const w = Math.max(0, env.innerWidth || 0);
  const h = Math.max(0, env.innerHeight || 0);
  if (w <= 0 || h <= 0) return false;

  const shortSide = Math.min(w, h);
  const isTouch = env.coarsePointer || env.maxTouchPoints > 0;
  const isMobileUa = MOBILE_UA_RE.test(env.userAgent || "");

  // 1. 真机触控手机（覆盖竖屏 360×800~440×956 与横屏 800×360~956×440；排除短边 ≥720 的触屏笔记本）
  if (isTouch && shortSide <= 600) {
    return true;
  }

  // 2. 移动 UA 兜底（防止部分 Android WebView pointer 媒体查询上报异常）
  if (isMobileUa && shortSide <= 640) {
    return true;
  }

  // 3. 桌面浏览器/DevTools 切手机竖屏预览（窄竖屏 ≤540px）
  if (w <= 540 && h >= w) {
    return true;
  }

  return false;
}

function readCurrentEnv(): MobileEnvSnapshot {
  if (typeof window === "undefined") {
    return {
      innerWidth: 1280,
      innerHeight: 720,
      coarsePointer: false,
      maxTouchPoints: 0,
      userAgent: "",
    };
  }
  const coarsePointer = Boolean(window.matchMedia?.("(pointer: coarse)").matches);
  return {
    innerWidth: window.innerWidth,
    innerHeight: window.innerHeight,
    coarsePointer,
    maxTouchPoints: typeof navigator !== "undefined" ? navigator.maxTouchPoints || 0 : 0,
    userAgent: typeof navigator !== "undefined" ? navigator.userAgent || "" : "",
  };
}

export function useMobilePlayerMode(keepActive = false): boolean {
  const [detected, setDetected] = useState<boolean>(() => detectMobilePlayerEnv(readCurrentEnv()));

  useEffect(() => {
    if (typeof window === "undefined") return;
    const sync = () => setDetected(detectMobilePlayerEnv(readCurrentEnv()));
    sync();
    const mqCoarse = window.matchMedia?.("(pointer: coarse)");
    window.addEventListener("resize", sync);
    window.addEventListener("orientationchange", sync);
    mqCoarse?.addEventListener?.("change", sync);
    return () => {
      window.removeEventListener("resize", sync);
      window.removeEventListener("orientationchange", sync);
      mqCoarse?.removeEventListener?.("change", sync);
    };
  }, []);

  return keepActive || detected;
}
