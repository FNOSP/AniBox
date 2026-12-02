/* [mesh-bg] Mesh Gradient 动态底色组件。
 *
 * 层级：挂在 `.app-shell` 里 .main-row **之前**，z-index 0 —— 内容区（z-index 1）与
 * 侧栏都压在它上面。上面再铺一层随主题变化的薄纱（.mesh-bg-veil），
 * 保证任何浓度下正文对比度都不会掉到不可读（浓度滑杆只改薄纱的 alpha）。
 *
 * 性能：仅当「开关开 && 非性能模式」才创建 WebGL 上下文；speed=0 与
 * prefers-reduced-motion 时官方运行时会让 rAF 完全停下（不烧 GPU）。
 * 生命周期统一走 useMeshLayer（与设置页预览共用）。
 */

import type { CSSProperties } from "react";
import { useMeshLayer } from "./useMeshLayer";
import { resolveMeshPalette, type MeshPresetId } from "./palette";

export type MeshBackdropProps = {
  enabled: boolean;
  preset: MeshPresetId;
  customColors: string[];
  /** 0..2（0 = 静止） */
  speed: number;
  /** 5..100：色斑可见度 */
  opacity: number;
  theme: "light" | "dark";
  /** 性能模式：与其它动效同一口径，直接不渲染 */
  disabled?: boolean;
};

export function MeshBackdrop({
  enabled,
  preset,
  customColors,
  speed,
  opacity,
  theme,
  disabled = false,
}: MeshBackdropProps) {
  const palette = resolveMeshPalette(preset, theme, customColors);
  const active = enabled && !disabled;
  const { hostRef } = useMeshLayer({
    active,
    colors: palette.colors,
    distortion: palette.distortion,
    swirl: palette.swirl,
    speed,
  });

  if (!enabled || disabled) return null;

  return (
    <div
      className="mesh-bg"
      aria-hidden="true"
      style={{ "--mesh-strength": String(opacity / 100) } as CSSProperties}
    >
      {/* 兼容官方 data-paper-shader 选择器（canvas 的定位规则挂在它上面） */}
      <div className="mesh-bg-canvas" data-paper-shader-host="" ref={hostRef} />
      <div className="mesh-bg-veil" />
    </div>
  );
}
