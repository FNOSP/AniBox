/* [perf] 窗口前台活跃态感知：
 * - 监听 document.visibilitychange 与 window focus/blur；
 * - 窗口切到后台（例如 mpv/PotPlayer 全屏播片、切去其它应用、隐藏到托盘）时，
 *   经 150ms 宽限后切为 inactive，并在 <html> 上挂 `data-win-inactive="1"`，
 *   供 CSS 与 WebGL 背景自动暂停装饰性无限动画；
 * - 窗口重新获焦瞬间立即恢复，前台动效 100% 原样保留。 */

import { useEffect, useState } from "react";

const BLUR_GRACE_MS = 150;

function readInitialActive(): boolean {
  if (typeof document === "undefined") return true;
  if (document.hidden) return false;
  return typeof document.hasFocus === "function" ? document.hasFocus() : true;
}

export function useWindowActive(forcedInactive = false): boolean {
  const [active, setActive] = useState<boolean>(readInitialActive);

  useEffect(() => {
    if (typeof document === "undefined" || typeof window === "undefined") return;

    let blurTimer = 0;

    const apply = (next: boolean) => {
      setActive((prev) => (prev === next ? prev : next));
    };

    const clearBlur = () => {
      if (blurTimer) {
        window.clearTimeout(blurTimer);
        blurTimer = 0;
      }
    };

    const onFocus = () => {
      clearBlur();
      if (!document.hidden) apply(true);
    };

    const onUserInteract = () => {
      clearBlur();
      if (!document.hidden) apply(true);
    };

    const onBlur = () => {
      clearBlur();
      blurTimer = window.setTimeout(() => {
        blurTimer = 0;
        if (document.hidden || (typeof document.hasFocus === "function" && !document.hasFocus())) {
          apply(false);
        }
      }, BLUR_GRACE_MS);
    };

    const onVisibility = () => {
      clearBlur();
      if (document.hidden) {
        apply(false);
      } else {
        apply(typeof document.hasFocus === "function" ? document.hasFocus() : true);
      }
    };

    apply(readInitialActive());
    window.addEventListener("focus", onFocus);
    window.addEventListener("blur", onBlur);
    window.addEventListener("pointerdown", onUserInteract, { capture: true, passive: true });
    window.addEventListener("keydown", onUserInteract, { capture: true, passive: true });
    document.addEventListener("visibilitychange", onVisibility);

    return () => {
      clearBlur();
      window.removeEventListener("focus", onFocus);
      window.removeEventListener("blur", onBlur);
      window.removeEventListener("pointerdown", onUserInteract, { capture: true });
      window.removeEventListener("keydown", onUserInteract, { capture: true });
      document.removeEventListener("visibilitychange", onVisibility);
    };
  }, []);

  const effectiveActive = !forcedInactive && active;

  useEffect(() => {
    if (typeof document === "undefined") return;
    const root = document.documentElement;
    if (effectiveActive) {
      delete root.dataset.winInactive;
    } else {
      root.dataset.winInactive = "1";
    }
    return () => {
      delete root.dataset.winInactive;
    };
  }, [effectiveActive]);

  return effectiveActive;
}
