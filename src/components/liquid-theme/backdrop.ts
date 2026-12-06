/* [liquid-theme] 全屏固定暗色画布（如首页放映厅/横滑轮播、影院详情首屏）探测与水幕曲线。
 *
 * 为什么需要本模块：
 *   液体主题切换通过「底层旧主题 + clipPath 裁剪出的新主题快照」呈现液体边界。
 *   在发现页、媒体库等普通页面上，新旧主题底色/卡片对比强烈，液体轮廓自然清晰；
 *   但首页「放映厅（.sphot-hero）」等 100vh 全屏暗色海报首屏不随深浅主题变色，
 *   导致新旧主题快照像素几乎重合（色差 ≈ 0），且原暗色湿边仅 0.22 透明度并在 40% 高度早退，
 *   用户在首屏点击切换深浅模式时会感觉「液体效果完全没有显示」。
 *
 * 做法（不破坏原首屏影院配色，也不影响发现页既有体验）：
 *   1. 仅当视口 ≥65% 面积被可见的全屏暗色海报首屏覆盖时激活；
 *   2. 在液体 clipPath 内部叠加一层轻透液态光泽水幕（.lt-wash）并增强湿边可见度，
 *      让液柱下落、落底飞溅与波浪上涨在电影海报上清晰可辨；
 *   3. 水幕在动画后段（0.76→0.96）通过 smoothstep 平滑淡出至 0，
 *      拆层瞬间像素与底层完全一致，零闪帧、零色偏残留。
 */

import { clamp01, smoothstep } from "./timeline.ts";

/** 全屏固定暗色海报首屏选择器（不随 data-theme 翻色的 100vh 影院画布） */
export const OPAQUE_BACKDROP_SELECTORS = [
  ".sphot-hero",
  ".mist-banner",
  ".pdt-backdrop",
] as const;

/** 视口覆盖率阈值：首屏滚走超过 35% 后下方主题内容已露出，无需再额外叠水幕 */
export const OPAQUE_BACKDROP_COVERAGE_THRESHOLD = 0.65;

export type RectLike = {
  left: number;
  top: number;
  right: number;
  bottom: number;
  width: number;
  height: number;
};

/** 计算矩形与视口 [0, w] × [0, h] 的相交面积占比（0..1，纯函数便于单测） */
export function viewportOverlapRatio(rect: RectLike, w: number, h: number): number {
  if (w <= 0 || h <= 0 || rect.width <= 0 || rect.height <= 0) return 0;
  const x0 = Math.max(0, rect.left);
  const y0 = Math.max(0, rect.top);
  const x1 = Math.min(w, rect.right);
  const y1 = Math.min(h, rect.bottom);
  const iw = Math.max(0, x1 - x0);
  const ih = Math.max(0, y1 - y0);
  return clamp01((iw * ih) / (w * h));
}

/** 探测当前视口是否被全屏固定暗色海报首屏主导（如首页放映厅未滚动时） */
export function detectOpaqueBackdrop(
  doc: Document,
  viewport: { w: number; h: number },
): boolean {
  const { w, h } = viewport;
  if (w <= 0 || h <= 0) return false;
  const win = doc.defaultView;
  const selector = OPAQUE_BACKDROP_SELECTORS.join(", ");
  let nodes: NodeListOf<Element>;
  try {
    nodes = doc.querySelectorAll(selector);
  } catch {
    return false;
  }
  for (let i = 0; i < nodes.length; i += 1) {
    const el = nodes[i];
    // 跳过隐藏页签（如停在发现页时，常驻挂载的首页 .view-pane 为 display:none）
    if (win) {
      const cs = win.getComputedStyle(el);
      if (cs.display === "none" || cs.visibility === "hidden" || Number(cs.opacity) === 0) {
        continue;
      }
    }
    const r = el.getBoundingClientRect();
    if (viewportOverlapRatio(r, w, h) >= OPAQUE_BACKDROP_COVERAGE_THRESHOLD) {
      return true;
    }
  }
  return false;
}

/** 全屏海报模式下的液态水幕不透明度曲线（0..1）：
 *  · [0, 0.04]    快速显形（液柱刚从按钮流出即可见）
 *  · [0.04, 0.74] 完整保持（落底飞溅 + 波浪持续上涨漫过全屏海报）
 *  · [0.74, 0.96] 平滑溶解到 0（液面即将漫满时自然散去，拆层零闪帧） */
export function computeBackdropWashAlpha(progress: number): number {
  const p = clamp01(progress);
  if (p <= 0 || p >= 0.96) return 0;
  const fadeIn = smoothstep(0, 0.04, p);
  const fadeOut = 1 - smoothstep(0.74, 0.96, p);
  return fadeIn * fadeOut;
}

/** 全屏海报模式下的湿边高光可见度：
 *  普通页面水面到 0.40h 时就开始淡出，防止白光扫过顶部浅色文字；
 *  暗色海报首屏上需要让液柱与波浪全程清晰，推迟到接近顶边（0.16h→0.02h）再柔和收掉。 */
export function computeBackdropSheenAlpha(h: number, surface: number): number {
  if (h <= 0) return 0;
  return smoothstep(h * 0.02, h * 0.16, surface);
}
