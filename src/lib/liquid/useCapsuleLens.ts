/* ═══════════════ [lc-2641] 通用「环境融合胶囊」玻璃 ═══════════════
   用户要求：把首页/发现页浮层胶囊（.nav-cap，见 18-nav-capsule.css）那套**透色玻璃**
   推广到全站所有胶囊分段控件，让它们能无缝融入当前环境底色，而不是一块不透明的白/灰药丸。

   首页/发现页胶囊之所以"融得进去"，靠三件事（这里原样复用，不重写一套）：
     1. **真折射**：`backdrop-filter: saturate() blur() url(#anibox-lens-panel)`，
        位移图由 src/lib/liquid/lensFilter.ts 用圆角矩形 SDF 生成（照抄 AGSL 着色器）；
     2. **中性透明底**：深色 rgba(18,18,18,.4) / 浅色 rgba(236,236,240,.34)，
        不是不透明白；
     3. **选中块 = 半透明白药丸 + 内高光/内描边**，不叠外投影（外投影会拖出长条暗带）。

   为什么抽成一层而不是每个控件各改一遍：
     透镜位移图的尺寸必须**等于元素尺寸**（否则位移被拉伸），所以每个胶囊都要按自己的
     rect 生成一张滤镜 → 需要一个按元素测量并注册的小逻辑。视觉则由本文件的 CSS 统一给出。

   用法（两步）：
     · 容器：把 `cls` 加到容器上，并把 `style` 一并铺开（滤镜 id 经 CSS 变量传进去）；
     · 选中块：`.ctab-ind`（绝对定位槽位）+ `.ctab-ind i`（药丸本体）；
       无滑块的分段控件给选中按钮加 `.ctab-on`。

   已接入见各控件处的 [lc-2641] 注释。
   ───────────────────────────────────────────────────────────────── */

import { useEffect, useMemo, useState, type RefObject } from "react";
import { upsertLensFilter, removeLensFilter, supportsBackdropFilterUrl } from "./lensRegistry";
import { PANEL_REFRACTION } from "./types";
import { prefersReducedMotion } from "../motion";

/** 每个胶囊要独立一块位移图（尺寸不同），id 用序号区分。 */
let lensSeq = 0;

export type CapsuleLens = {
  /** 挂到容器上的类名（`ctab` + `ctab-lens` / `ctab-plain`） */
  cls: string;
  /** 挂到容器上的内联样式（滤镜 id 经 CSS 变量传入） */
  style: Record<string, string>;
};

const PLAIN: CapsuleLens = { cls: "ctab ctab-plain", style: {} };

/**
 * 按元素的实测尺寸注册一块胶囊透镜。
 *
 * 为什么不共用 `.nav-cap` 那张滤镜：`filterUnits="userSpaceOnUse"` 的原点与尺寸
 * 都绑死在元素 border-box 上（见 lensRegistry 注释），尺寸不同的胶囊共用一张图
 * 会把折射**拉伸变形** —— 这也是为什么原实现按 barWidth 重建。
 */
export function useCapsuleLens(ref: RefObject<HTMLElement | null>): CapsuleLens {
  const [ready, setReady] = useState(false);
  const id = useMemo(() => `anibox-lens-ctab-${++lensSeq}`, []);
  const style = useMemo<Record<string, string>>(
    () => ({ "--ctab-lens": `url(#${id})` }),
    [id],
  );

  useEffect(() => {
    if (prefersReducedMotion() || !supportsBackdropFilterUrl()) return;
    const el = ref.current;
    if (!el) return;

    let width = 0;
    let height = 0;
    const build = () => {
      const r = el.getBoundingClientRect();
      const w = Math.round(r.width);
      const h = Math.round(r.height);
      if (w <= 0 || h <= 0) return;
      // 尺寸没变就不重建（位移图逐像素生成，别在 resize 里反复烧 CPU）
      if (w === width && h === height) return;
      width = w;
      height = h;
      const ok = upsertLensFilter({
        id,
        rect: { width: w, height: h, radius: h / 2 },
        /* 胶囊比首页栏更矮（28~44px）：作用带按高度取，太宽会整块都在折射、
           失去"边缘厚、中间平"的厚度感。原版 24dp 是给 40px 高栏的，
           这里按高度自适应并夹在 10~24。 */
        refractionHeight: Math.max(10, Math.min(PANEL_REFRACTION.height, Math.round(h * 0.6))),
        refractionAmount: Math.max(10, Math.min(PANEL_REFRACTION.amount, Math.round(h * 0.55))),
        depthEffect: PANEL_REFRACTION.depth,
      });
      setReady(ok);
    };

    build();
    let raf = 0;
    const onResize = () => {
      if (raf) return;
      raf = requestAnimationFrame(() => {
        raf = 0;
        build();
      });
    };
    // 尺寸变化 = 位移图必须重做（槽宽会跟着文字 / 栏宽变）
    const ro = typeof ResizeObserver !== "undefined" ? new ResizeObserver(onResize) : null;
    ro?.observe(el);
    window.addEventListener("resize", onResize);
    return () => {
      ro?.disconnect();
      window.removeEventListener("resize", onResize);
      if (raf) cancelAnimationFrame(raf);
      removeLensFilter(id);
    };
  }, [ref, id]);

  return useMemo(
    () => (ready ? { cls: "ctab ctab-lens", style } : PLAIN),
    [ready, style],
  );
}
