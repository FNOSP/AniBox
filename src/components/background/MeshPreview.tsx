/* [mesh-bg] 设置页里的动态底色预览（小尺寸实时预览）。
 *
 * 与主背景（MeshBackdrop）的关系：
 *   同一个 useMeshLayer 挂载逻辑、同一套薄纱公式（VEIL_K_*），只是宿主尺寸由设置页决定，
 *   且**不参与全局开关判断** —— 用户还没开「动态底色」时也能先看效果再决定。
 *
 * 一处刻意的差异：预览里「可见度」用当前滑杆值实时反映，不做任何额外衰减。
 * 用户在预览里看到的就是真实生效的浓度（同一个公式、同一批色板）。
 */

import { useMeshLayer } from "./useMeshLayer";
import { VEIL_K_DARK, VEIL_K_LIGHT, VEIL_BASE_DARK, VEIL_BASE_LIGHT } from "./veil";

export type MeshPreviewProps = {
  colors: string[];
  distortion: number;
  swirl: number;
  speed: number;
  /** 5..100：与主背景同口径 */
  opacity: number;
  theme: "light" | "dark";
  /** 性能模式：预览也停（不额外开一个 WebGL 上下文） */
  disabled?: boolean;
};

export function MeshPreview({
  colors,
  distortion,
  swirl,
  speed,
  opacity,
  theme,
  disabled = false,
}: MeshPreviewProps) {
  const active = !disabled;
  const { hostRef, unsupported } = useMeshLayer({ active, colors, distortion, swirl, speed });

  const isDark = theme === "dark";
  const k = isDark ? VEIL_K_DARK : VEIL_K_LIGHT;
  const base = isDark ? VEIL_BASE_DARK : VEIL_BASE_LIGHT;
  // 与 CSS 的 calc(1 - k * --mesh-strength) 完全同式，避免两处公式漂移
  const veilAlpha = Math.max(0, 1 - k * (opacity / 100));

  return (
    <div className="mesh-preview" aria-label="动态底色预览">
      <div className="mesh-preview-canvas" ref={hostRef} />
      {unsupported ? (
        <div className="mesh-preview-fallback">当前设备不支持 WebGL2，无法预览</div>
      ) : (
        <div
          className="mesh-preview-veil"
          style={{ background: `rgb(${base} / ${veilAlpha})` }}
        />
      )}
    </div>
  );
}
