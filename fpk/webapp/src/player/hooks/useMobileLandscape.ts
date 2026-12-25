// player/hooks/useMobileLandscape.ts —— 手机端三层渐进式横屏全屏引擎。
//
// 行为分层（仅 enabled=true 手机端生效；桌面网页端只走标准 toggleDesktopFullscreen）：
//   第 1 层（原生真横屏全屏 · 优先）：
//     点击手势栈内执行 requestFullscreen() → screen.orientation.lock("landscape")，
//     在 Android Chrome / Edge / PWA 等环境实现与原生 APP 同款的真横屏沉浸观看；
//   第 2 层（400ms 运行时自愈降级 → CSS 90° 伪横屏）：
//     若 requestFullscreen / orientation.lock 不可用、抛出 NotSupportedError/SecurityError、
//     或 400ms 后视口仍为竖屏（iOS Safari / 飞牛与微信内嵌 WebView / 系统锁竖屏），
//     记忆当前环境能力并立即切换为页面内 CSS 90° 伪横屏（同时锁定 html 滚动），后续点击毫秒直达；
//     若视频本身为竖屏（如 9:16 红果短剧，videoHeight > videoWidth * 1.05），保持竖屏铺满不强转 90°；
//   第 3 层（完整退出闭环）：
//     退出按钮、物理返回或组件卸载时同步 unlock 屏幕方向、退出原生全屏、移除伪横屏与页面滚动锁；
//     在伪横屏态下若设备开启自动旋转并真正转入物理横屏，自动释放伪横屏避免二次旋转。

import { useCallback, useEffect, useRef, useState } from "react";

const HTML_LOCK_CLASS = "mpv-pseudo-landscape-lock";
const VERIFY_LANDSCAPE_DELAY_MS = 400;

// 会话级环境能力记忆：一旦确认当前浏览器/WebView 无法通过原生 API 旋横，后续点击跳过 400ms 等待直接进伪横屏
let sessionNativeLandscapeFailed = false;

type FullscreenDoc = Document & {
  webkitFullscreenElement?: Element | null;
  webkitExitFullscreen?: () => Promise<void> | void;
};

type FullscreenEl = HTMLElement & {
  webkitRequestFullscreen?: () => Promise<void> | void;
};

type OrientationLockApi = ScreenOrientation & {
  lock?: (orientation: "landscape" | "portrait" | "any" | "natural") => Promise<void>;
  unlock?: () => void;
};

function getFullscreenElement(): Element | null {
  if (typeof document === "undefined") return null;
  const doc = document as FullscreenDoc;
  return doc.fullscreenElement ?? doc.webkitFullscreenElement ?? null;
}

function requestElementFullscreen(el: HTMLElement): Promise<void> {
  const target = el as FullscreenEl;
  if (typeof target.requestFullscreen === "function") {
    return Promise.resolve(target.requestFullscreen());
  }
  if (typeof target.webkitRequestFullscreen === "function") {
    return Promise.resolve(target.webkitRequestFullscreen());
  }
  return Promise.reject(new Error("Fullscreen API unavailable"));
}

function exitDocumentFullscreen(): Promise<void> {
  if (typeof document === "undefined") return Promise.resolve();
  const doc = document as FullscreenDoc;
  if (!getFullscreenElement()) return Promise.resolve();
  if (typeof doc.exitFullscreen === "function") {
    return Promise.resolve(doc.exitFullscreen());
  }
  if (typeof doc.webkitExitFullscreen === "function") {
    return Promise.resolve(doc.webkitExitFullscreen());
  }
  return Promise.resolve();
}

function getOrientationApi(): OrientationLockApi | null {
  if (typeof screen === "undefined" || !screen.orientation) return null;
  return screen.orientation as OrientationLockApi;
}

function safeUnlockOrientation(): void {
  try {
    getOrientationApi()?.unlock?.();
  } catch {
    /* ignore */
  }
}

export function isPortraitVideoElement(video: HTMLVideoElement | null): boolean {
  if (!video) return false;
  const vw = video.videoWidth || 0;
  const vh = video.videoHeight || 0;
  return vw > 0 && vh > 0 && vh > vw * 1.05;
}

export function useMobileLandscape(opts: {
  rootRef: React.RefObject<HTMLElement | null>;
  videoEl: HTMLVideoElement | null;
  enabled: boolean;
  onFeedback?: (msg: string) => void;
}) {
  const { rootRef, videoEl, enabled, onFeedback } = opts;

  const [isNativeFullscreen, setIsNativeFullscreen] = useState<boolean>(() => Boolean(getFullscreenElement()));
  const [isPseudoLandscape, setIsPseudoLandscape] = useState(false);
  const [isPhysicalLandscape, setIsPhysicalLandscape] = useState<boolean>(() =>
    typeof window !== "undefined" ? window.innerWidth > window.innerHeight : true,
  );

  const verifyTimerRef = useRef<number | null>(null);
  const pseudoRef = useRef(false);
  pseudoRef.current = isPseudoLandscape;

  const clearVerifyTimer = useCallback(() => {
    if (verifyTimerRef.current !== null) {
      window.clearTimeout(verifyTimerRef.current);
      verifyTimerRef.current = null;
    }
  }, []);

  const enterPseudo = useCallback(() => {
    clearVerifyTimer();
    try {
      document.documentElement.classList.add(HTML_LOCK_CLASS);
    } catch {
      /* ignore */
    }
    pseudoRef.current = true;
    setIsPseudoLandscape(true);
  }, [clearVerifyTimer]);

  const exitPseudo = useCallback(() => {
    clearVerifyTimer();
    try {
      document.documentElement.classList.remove(HTML_LOCK_CLASS);
    } catch {
      /* ignore */
    }
    pseudoRef.current = false;
    setIsPseudoLandscape(false);
  }, [clearVerifyTimer]);

  // 监听原生全屏状态变化（退出原生全屏时释放方向锁）
  useEffect(() => {
    if (typeof document === "undefined") return;
    const onFsChange = () => {
      const active = Boolean(getFullscreenElement());
      setIsNativeFullscreen(active);
      if (!active) {
        clearVerifyTimer();
        safeUnlockOrientation();
      }
    };
    document.addEventListener("fullscreenchange", onFsChange);
    document.addEventListener("webkitfullscreenchange", onFsChange);
    return () => {
      document.removeEventListener("fullscreenchange", onFsChange);
      document.removeEventListener("webkitfullscreenchange", onFsChange);
    };
  }, [clearVerifyTimer]);

  // 监听视口方向：若在伪横屏态下用户把手机物理横过来了（系统自动旋转生效），立刻平滑解除伪横屏防二次旋转
  useEffect(() => {
    if (typeof window === "undefined") return;
    const syncOrientation = () => {
      const land = window.innerWidth > window.innerHeight;
      setIsPhysicalLandscape(land);
      if (land && pseudoRef.current) {
        exitPseudo();
      }
    };
    syncOrientation();
    window.addEventListener("resize", syncOrientation);
    window.addEventListener("orientationchange", syncOrientation);
    return () => {
      window.removeEventListener("resize", syncOrientation);
      window.removeEventListener("orientationchange", syncOrientation);
    };
  }, [exitPseudo]);

  // 组件卸载清场（必释放方向锁、页面滚动锁与全屏态）
  useEffect(() => {
    return () => {
      clearVerifyTimer();
      try {
        document.documentElement.classList.remove(HTML_LOCK_CLASS);
      } catch {
        /* ignore */
      }
      safeUnlockOrientation();
    };
  }, [clearVerifyTimer]);

  // 桌面端原生全屏切换（100% 保留原有行为）
  const toggleDesktopFullscreen = useCallback(() => {
    const el = rootRef.current;
    if (!el) return;
    if (getFullscreenElement()) {
      void exitDocumentFullscreen().catch(() => {});
    } else {
      void requestElementFullscreen(el).catch(() => {});
    }
  }, [rootRef]);

  // 退出全部全屏/伪横屏态
  const exitAllFullscreen = useCallback(() => {
    clearVerifyTimer();
    if (pseudoRef.current) {
      exitPseudo();
    }
    safeUnlockOrientation();
    if (getFullscreenElement()) {
      void exitDocumentFullscreen().catch(() => {});
    }
  }, [clearVerifyTimer, exitPseudo]);

  // 移动端横屏/全屏切换主入口
  const toggleMobileLandscape = useCallback(() => {
    // 无论窗口尺寸是否变化，只要当前处于伪横屏，优先完整退出并还原
    if (pseudoRef.current) {
      exitPseudo();
      safeUnlockOrientation();
      if (getFullscreenElement()) {
        void exitDocumentFullscreen().catch(() => {});
      }
      return;
    }

    if (!enabled) {
      toggleDesktopFullscreen();
      return;
    }
    const el = rootRef.current;
    if (!el) return;

    // 已在原生全屏：退出并释放方向锁给系统传感器
    if (getFullscreenElement()) {
      clearVerifyTimer();
      safeUnlockOrientation();
      void exitDocumentFullscreen().catch(() => {});
      return;
    }

    // 竖屏视频（如 9:16 红果短剧）：不强行横转 90°，仅尝试原生全屏铺满
    if (isPortraitVideoElement(videoEl)) {
      void requestElementFullscreen(el).catch(() => {
        onFeedback?.("竖屏视频已全幅展示");
      });
      return;
    }

    const currentlyLandscape = typeof window !== "undefined" && window.innerWidth > window.innerHeight;
    // 设备已处于物理横屏：直接尝试原生沉浸全屏
    if (currentlyLandscape) {
      void requestElementFullscreen(el).catch(() => {
        onFeedback?.("当前浏览器不支持隐藏地址栏全屏");
      });
      return;
    }

    // 设备处于竖屏：优先检测是否可直接跳过原生探测（已知不支持或无 Fullscreen / orientation.lock）
    const orientApi = getOrientationApi();
    const canTryNative =
      !sessionNativeLandscapeFailed &&
      Boolean((el as FullscreenEl).requestFullscreen || (el as FullscreenEl).webkitRequestFullscreen) &&
      typeof orientApi?.lock === "function";

    if (!canTryNative) {
      sessionNativeLandscapeFailed = true;
      enterPseudo();
      return;
    }

    // 第 1 层：同步点击手势栈内发起原生全屏 + 锁定横屏
    const fallbackToPseudo = () => {
      sessionNativeLandscapeFailed = true;
      clearVerifyTimer();
      if (getFullscreenElement()) {
        // 先退出“竖屏假全屏”，避免 :fullscreen UA !important 与旋转样式冲突
        void exitDocumentFullscreen()
          .catch(() => {})
          .finally(() => {
            if (typeof window === "undefined" || window.innerWidth <= window.innerHeight) {
              enterPseudo();
            }
          });
      } else {
        enterPseudo();
      }
    };

    void requestElementFullscreen(el)
      .then(() => {
        const lockPromise = orientApi?.lock?.("landscape");
        if (!lockPromise || typeof lockPromise.then !== "function") {
          fallbackToPseudo();
          return;
        }
        return lockPromise
          .then(() => {
            // 第 2 层：400ms 运行时复核，防范 WebView 静默吞掉 lock 仍停在竖屏
            clearVerifyTimer();
            verifyTimerRef.current = window.setTimeout(() => {
              verifyTimerRef.current = null;
              if (typeof window !== "undefined" && window.innerWidth <= window.innerHeight) {
                fallbackToPseudo();
              }
            }, VERIFY_LANDSCAPE_DELAY_MS);
          })
          .catch(() => {
            fallbackToPseudo();
          });
      })
      .catch(() => {
        fallbackToPseudo();
      });
  }, [enabled, rootRef, videoEl, toggleDesktopFullscreen, exitPseudo, clearVerifyTimer, enterPseudo, onFeedback]);

  const isFullscreen = isNativeFullscreen || isPseudoLandscape;
  const isLandscapeView = isPseudoLandscape || isPhysicalLandscape;

  return {
    isNativeFullscreen,
    isPseudoLandscape,
    isFullscreen,
    isLandscapeView,
    toggleMobileLandscape,
    toggleDesktopFullscreen,
    exitAllFullscreen,
  };
}
