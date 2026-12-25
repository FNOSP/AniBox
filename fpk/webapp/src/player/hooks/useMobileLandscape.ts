// player/hooks/useMobileLandscape.ts —— 手机端三层渐进式「真全屏 + 横屏」引擎。
//
// 双层全屏壳设计（解决飞牛 App flutter_inappwebview 锁死 MainActivity 竖屏的真机根因）：
//   · 外层容器 fsHostRef（.mpv-fs-host）负责调用标准 Fullscreen API 进入系统原生真全屏
//     （Android WebView onShowCustomView 隐藏飞牛白色标题栏、系统状态栏与导航栏）；
//   · 内层容器 rootRef（.mpv-player）在原生全屏成功但系统锁死竖屏时，于外层 :fullscreen 内部
//     独立挂载 CSS 90° 旋转，彻底规避 :fullscreen UA !important 尺寸冲突，同时保留真正的物理全屏！
//
// 行为分层（仅 enabled=true 手机端生效；桌面网页端只走 toggleDesktopFullscreen）：
//   第 1 层（真全屏 + 真横屏 · 优先）：
//     点击手势栈内对 fsHostRef 执行 requestFullscreen() → screen.orientation.lock("landscape")；
//   第 2 层（真全屏 + 内层 90° 旋转自愈 · 飞牛 App WebView / 系统锁竖屏核心路径）：
//     若 requestFullscreen() 成功（白栏与状态栏已隐藏）而 orientation.lock 失败或 300ms 复核仍为竖屏，
//     绝不退出原生全屏！记忆 sessionOrientationLockFailed 并立即在内层启用 CSS 90° 旋转，
//     由 ResizeObserver 实时追踪 fsHost 实际物理尺寸驱动 --mpv-rot-w / --mpv-rot-h 满屏铺开；
//   第 3 层（无 Fullscreen API 兜底 · iOS Safari）：
//     仅当 requestFullscreen() 本身被拒时记忆 sessionNativeFsFailed，降级为页面内 fixed 90° 伪横屏；
//   退出闭环：
//     退出按钮、顶栏返回、Android 系统返回键触发 fullscreenchange 退出原生全屏、或组件卸载时，
//     全部自动同步解除伪横屏、释放方向锁与页面滚动锁；物理自动旋转成横屏时自动解除伪横屏防二次旋转。

import { useCallback, useEffect, useRef, useState } from "react";

const HTML_LOCK_CLASS = "mpv-pseudo-landscape-lock";
const VERIFY_LANDSCAPE_DELAY_MS = 300;

// 拆分为两个独立的会话级环境记忆：
//   · sessionNativeFsFailed：容器本身无法进入原生全屏（如 iOS Safari）
//   · sessionOrientationLockFailed：能进原生真全屏隐藏顶栏/状态栏，但宿主锁死竖屏无法 orientation.lock（如飞牛 App WebView）
let sessionNativeFsFailed = false;
let sessionOrientationLockFailed = false;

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

/** 根据全屏宿主实际像素宽高计算顺时针 90° 内层容器尺寸（逻辑宽=长边、逻辑高=短边）。 */
export function computeRotatedHostDims(
  hostW: number,
  hostH: number,
): { w: number; h: number } | null {
  if (!Number.isFinite(hostW) || !Number.isFinite(hostH) || hostW < 100 || hostH < 100) {
    return null;
  }
  return {
    w: Math.round(Math.max(hostW, hostH)),
    h: Math.round(Math.min(hostW, hostH)),
  };
}

export function useMobileLandscape(opts: {
  fsHostRef: React.RefObject<HTMLElement | null>;
  videoEl: HTMLVideoElement | null;
  enabled: boolean;
  onFeedback?: (msg: string) => void;
}) {
  const { fsHostRef, videoEl, enabled, onFeedback } = opts;

  const [isNativeFullscreen, setIsNativeFullscreen] = useState<boolean>(() => Boolean(getFullscreenElement()));
  const [isPseudoLandscape, setIsPseudoLandscape] = useState(false);
  const [isPhysicalLandscape, setIsPhysicalLandscape] = useState<boolean>(() =>
    typeof window !== "undefined" ? window.innerWidth > window.innerHeight : true,
  );
  const [rotatedDims, setRotatedDims] = useState<{ w: number; h: number } | null>(null);

  const verifyTimerRef = useRef<number | null>(null);
  const pseudoRef = useRef(false);
  const wasNativeFsRef = useRef(Boolean(getFullscreenElement()));
  pseudoRef.current = isPseudoLandscape;

  const clearVerifyTimer = useCallback(() => {
    if (verifyTimerRef.current !== null) {
      window.clearTimeout(verifyTimerRef.current);
      verifyTimerRef.current = null;
    }
  }, []);

  const measureHostDims = useCallback(() => {
    const host = fsHostRef.current;
    const hw = host?.clientWidth || (typeof window !== "undefined" ? window.innerWidth : 0);
    const hh = host?.clientHeight || (typeof window !== "undefined" ? window.innerHeight : 0);
    setRotatedDims(computeRotatedHostDims(hw, hh));
  }, [fsHostRef]);

  const enterPseudo = useCallback(() => {
    clearVerifyTimer();
    try {
      document.documentElement.classList.add(HTML_LOCK_CLASS);
    } catch {
      /* ignore */
    }
    const nativeNow = Boolean(getFullscreenElement());
    wasNativeFsRef.current = nativeNow;
    setIsNativeFullscreen(nativeNow);
    pseudoRef.current = true;
    setIsPseudoLandscape(true);
    measureHostDims();
  }, [clearVerifyTimer, measureHostDims]);

  const exitPseudo = useCallback(() => {
    clearVerifyTimer();
    try {
      document.documentElement.classList.remove(HTML_LOCK_CLASS);
    } catch {
      /* ignore */
    }
    pseudoRef.current = false;
    setIsPseudoLandscape(false);
    setRotatedDims(null);
  }, [clearVerifyTimer]);

  // 监听原生全屏状态变化：当用户按系统返回键退出原生全屏时，同步解除内层伪横屏与方向锁
  useEffect(() => {
    if (typeof document === "undefined") return;
    const onFsChange = () => {
      const active = Boolean(getFullscreenElement());
      const prevActive = wasNativeFsRef.current;
      wasNativeFsRef.current = active;
      setIsNativeFullscreen(active);
      if (active) {
        if (pseudoRef.current) {
          window.requestAnimationFrame(measureHostDims);
        }
      } else {
        clearVerifyTimer();
        safeUnlockOrientation();
        // 从原生全屏退出（例如手机系统 Back 键退出飞牛 WebView CustomView），连同内层旋转一起恢复竖屏
        if (prevActive && pseudoRef.current) {
          exitPseudo();
        }
      }
    };
    document.addEventListener("fullscreenchange", onFsChange);
    document.addEventListener("webkitfullscreenchange", onFsChange);
    return () => {
      document.removeEventListener("fullscreenchange", onFsChange);
      document.removeEventListener("webkitfullscreenchange", onFsChange);
    };
  }, [clearVerifyTimer, exitPseudo, measureHostDims]);

  // 伪横屏激活期间持续追踪外层 fsHost 实际像素宽高（覆盖原生全屏隐藏顶栏/状态栏后的动态增高）
  useEffect(() => {
    if (!isPseudoLandscape) return;
    measureHostDims();
    const host = fsHostRef.current;
    let ro: ResizeObserver | null = null;
    if (host && typeof ResizeObserver !== "undefined") {
      ro = new ResizeObserver(() => measureHostDims());
      ro.observe(host);
    }
    const onResize = () => measureHostDims();
    window.addEventListener("resize", onResize);
    window.visualViewport?.addEventListener?.("resize", onResize);
    return () => {
      ro?.disconnect();
      window.removeEventListener("resize", onResize);
      window.visualViewport?.removeEventListener?.("resize", onResize);
    };
  }, [isPseudoLandscape, fsHostRef, measureHostDims]);

  // 监听视口方向：若设备开启自动旋转并真正转入物理横屏，立即平滑解除内层伪横屏防二次旋转
  useEffect(() => {
    if (typeof window === "undefined") return;
    const syncOrientation = () => {
      const host = fsHostRef.current;
      const w = host?.clientWidth || window.innerWidth;
      const h = host?.clientHeight || window.innerHeight;
      const land = w > h;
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
  }, [fsHostRef, exitPseudo]);

  // 组件卸载清场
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
    const el = fsHostRef.current;
    if (!el) return;
    if (getFullscreenElement()) {
      void exitDocumentFullscreen().catch(() => {});
    } else {
      void requestElementFullscreen(el).catch(() => {});
    }
  }, [fsHostRef]);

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
    // 已处于全屏或伪横屏：完整退出还原
    if (pseudoRef.current || getFullscreenElement()) {
      exitAllFullscreen();
      return;
    }

    if (!enabled) {
      toggleDesktopFullscreen();
      return;
    }
    const host = fsHostRef.current;
    if (!host) return;

    // 竖屏视频（如 9:16 红果短剧）：不强行横转 90°，仅尝试原生全屏隐藏顶栏铺满
    if (isPortraitVideoElement(videoEl)) {
      void requestElementFullscreen(host).catch(() => {
        onFeedback?.("竖屏视频已全幅展示");
      });
      return;
    }

    const currentlyLandscape =
      (host.clientWidth || window.innerWidth) > (host.clientHeight || window.innerHeight);
    // 设备已处于物理横屏：直接尝试原生沉浸全屏
    if (currentlyLandscape) {
      void requestElementFullscreen(host).catch(() => {
        onFeedback?.("当前浏览器不支持隐藏状态栏全屏");
      });
      return;
    }

    // 检查是否支持容器原生 Fullscreen API（飞牛 App WebView / Android Chrome 均支持！）
    const hasFsApi = Boolean(
      (host as FullscreenEl).requestFullscreen || (host as FullscreenEl).webkitRequestFullscreen,
    );
    if (sessionNativeFsFailed || !hasFsApi) {
      sessionNativeFsFailed = true;
      enterPseudo();
      return;
    }

    const orientApi = getOrientationApi();

    // 在原生真全屏内叠加内层 90° 旋转（绝不退出原生全屏，持续保持飞牛白栏和状态栏隐藏！）
    const activateInnerPseudoKeepingNativeFs = () => {
      sessionOrientationLockFailed = true;
      clearVerifyTimer();
      const curHost = fsHostRef.current;
      const w = curHost?.clientWidth || window.innerWidth;
      const h = curHost?.clientHeight || window.innerHeight;
      if (w <= h) {
        enterPseudo();
      }
    };

    // 第 1 层：同步手势栈内对外层 fsHost 发起原生真全屏（隐藏飞牛白色顶栏 + 系统状态栏/导航栏）
    void requestElementFullscreen(host)
      .then(() => {
        // 如果之前已确认当前宿主锁死竖屏（如飞牛 App MainActivity），0ms 立即在真全屏内旋转内层！
        if (sessionOrientationLockFailed || typeof orientApi?.lock !== "function") {
          activateInnerPseudoKeepingNativeFs();
          return;
        }
        const lockPromise = orientApi.lock("landscape");
        if (!lockPromise || typeof lockPromise.then !== "function") {
          activateInnerPseudoKeepingNativeFs();
          return;
        }
        return lockPromise
          .then(() => {
            // 300ms 复核：若硬件未真转横屏，保持原生真全屏并在内层旋转 90°
            clearVerifyTimer();
            verifyTimerRef.current = window.setTimeout(() => {
              verifyTimerRef.current = null;
              const curHost = fsHostRef.current;
              const w = curHost?.clientWidth || window.innerWidth;
              const h = curHost?.clientHeight || window.innerHeight;
              if (w <= h) {
                activateInnerPseudoKeepingNativeFs();
              }
            }, VERIFY_LANDSCAPE_DELAY_MS);
          })
          .catch(() => {
            activateInnerPseudoKeepingNativeFs();
          });
      })
      .catch(() => {
        // 第 3 层：仅当原生 requestFullscreen 本身不可用/被拒（如 iOS Safari）时，退回页面内伪横屏
        sessionNativeFsFailed = true;
        enterPseudo();
      });
  }, [enabled, fsHostRef, videoEl, exitAllFullscreen, toggleDesktopFullscreen, enterPseudo, clearVerifyTimer, onFeedback]);

  const isFullscreen = isNativeFullscreen || isPseudoLandscape;
  const isLandscapeView = isPseudoLandscape || isPhysicalLandscape;

  return {
    isNativeFullscreen,
    isPseudoLandscape,
    isFullscreen,
    isLandscapeView,
    rotatedDims,
    toggleMobileLandscape,
    toggleDesktopFullscreen,
    exitAllFullscreen,
  };
}
