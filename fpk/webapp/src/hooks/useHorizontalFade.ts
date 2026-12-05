/* [hfade] 通用横向滚动卡片容器的四态边缘渐隐判定 Hook。
 *
 * 与 Polaris 详情页 RailArrows.tsx 同口径：
 *   · none  = 两侧都到头（含内容不足一屏）→ 完全不淡出
 *   · end   = 在最左端、右侧还有内容 → 仅右侧淡出
 *   · start = 在最右端、左侧还有内容 → 仅左侧淡出
 *   · both  = 两侧都还有内容 → 两侧同时淡出
 *
 * 配合 62-ambient-surface.css 中的 `[data-hfade="..."]` 使用。
 */
import { useCallback, useEffect, useState, type RefObject } from "react";

export type HorizontalFade = "none" | "start" | "end" | "both";

const EDGE_TOLERANCE = 2;

export function useHorizontalFade(
  ref: RefObject<HTMLElement | null>,
  deps: readonly unknown[] = [],
): HorizontalFade {
  const [fade, setFade] = useState<HorizontalFade>("none");

  const measure = useCallback(() => {
    const el = ref.current;
    if (!el) return;
    const max = el.scrollWidth - el.clientWidth;
    const atStart = el.scrollLeft <= EDGE_TOLERANCE;
    const atEnd = max <= EDGE_TOLERANCE || el.scrollLeft >= max - EDGE_TOLERANCE;
    const next: HorizontalFade =
      atStart && atEnd ? "none" : atStart ? "end" : atEnd ? "start" : "both";
    setFade((prev) => (prev === next ? prev : next));
  }, [ref]);

  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    measure();
    el.addEventListener("scroll", measure, { passive: true });
    let ro: ResizeObserver | null = null;
    if (typeof ResizeObserver !== "undefined") {
      ro = new ResizeObserver(measure);
      ro.observe(el);
    }
    let mo: MutationObserver | null = null;
    if (typeof MutationObserver !== "undefined") {
      mo = new MutationObserver(measure);
      mo.observe(el, { childList: true });
    }
    window.addEventListener("resize", measure);
    return () => {
      el.removeEventListener("scroll", measure);
      ro?.disconnect();
      mo?.disconnect();
      window.removeEventListener("resize", measure);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [measure, ...deps]);

  return fade;
}
