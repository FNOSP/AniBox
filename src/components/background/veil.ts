/* [mesh-bg] 薄纱参数（主背景 CSS 与设置页预览 JS）的**单一事实来源**。
 *
 * 为什么要有这个文件：薄纱公式同时存在于两处 ——
 *   · 主背景：66-mesh-bg.css 里的 `calc(1 - k * var(--mesh-strength))`（CSS 计算，随窗口走）
 *   · 预览：  MeshPreview.tsx 里的同式 JS 计算（尺寸小、需要实时跟随滑杆）
 * 两处若各写一份常数，改一处就会让「预览看到的」和「实际生效的」不一致 ——
 * 那比没有预览更糟（用户会按错的预览去调）。所以常数只写在这里，
 * CSS 侧用同名注释标明出处，测试里断言两边一致。
 */

/** 浅色薄纱：alpha = 1 - k·s（s = opacity/100） */
export const VEIL_K_LIGHT = 0.75;
/** 深色薄纱：深色色斑更亮，需要更厚一层压住 */
export const VEIL_K_DARK = 0.85;

/** 薄纱基色（必须与 01-tokens.css / 62-ambient-surface.css 的主题底色一致） */
export const VEIL_BASE_LIGHT = "238 240 245";
export const VEIL_BASE_DARK = "18 20 26";
