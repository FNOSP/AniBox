/* [lc-1535] 从 App.tsx 拆出（纯搬移，逻辑与注释未改动）。 */
import { useEffect, useState } from "react";
import { DUR, prefersReducedMotion } from "../lib/motion";

/* [lc-2135] 默认时长跟随 --dur-move（页窗退场 viewOut 也用这一档），并额外留 30ms 余量：
   CSS 退场动画已带 animation-fill-mode: both（结束即停在 opacity: 0），多留 30ms 可避免
   主线程微抖时 JS 定时器早于 CSS 动画结束强行卸载节点导致末帧硬闪。 */
export function useDelayedUnmount(active: boolean, ms = DUR.move + 30) {
  const [mounted, setMounted] = useState(active);
  const [closing, setClosing] = useState(false);
  useEffect(() => {
    if (active) {
      setMounted(true);
      setClosing(false);
      return;
    }
    if (!mounted) return;
    if (prefersReducedMotion()) {
      setMounted(false);
      setClosing(false);
      return;
    }
    setClosing(true);
    const t = window.setTimeout(() => {
      setMounted(false);
      setClosing(false);
    }, ms);
    return () => window.clearTimeout(t);
  }, [active, mounted, ms]);
  return [mounted, closing] as const;
}
