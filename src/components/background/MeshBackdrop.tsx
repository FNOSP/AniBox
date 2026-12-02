/* [mesh-bg] Mesh Gradient 动态底色组件。
 *
 * 层级：挂在 `.app-shell` 里 .main-row **之前**，z-index 0 —— 内容区（z-index 1）与
 * 侧栏都压在它上面。上面再铺一层随主题变化的薄纱（.mesh-bg-veil），
 * 保证任何浓度下正文对比度都不会掉到不可读（浓度滑杆只改薄纱的 alpha）。
 *
 * 性能：仅当「开关开 && 非性能模式」才创建 WebGL 上下文；speed=0 与
 * prefers-reduced-motion 时官方运行时会让 rAF 完全停下（不烧 GPU）。
 */

import { useEffect, useRef, useState, type CSSProperties } from "react";
import { mountMeshGradient, type MeshMountHandle } from "./mount";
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

/** 系统「减少动效」：比性能模式更强制 —— 只冻结动画，仍保留静态配色。 */
function prefersReducedMotion(): boolean {
  return (
    typeof window !== "undefined" &&
    window.matchMedia("(prefers-reduced-motion: reduce)").matches
  );
}

export function MeshBackdrop({
  enabled,
  preset,
  customColors,
  speed,
  opacity,
  theme,
  disabled = false,
}: MeshBackdropProps) {
  const hostRef = useRef<HTMLDivElement | null>(null);
  const handleRef = useRef<MeshMountHandle | null>(null);
  /** WebGL 不可用时置 true：层保留（留出薄纱+纯色底），但不再重试挂载 */
  const [unsupported, setUnsupported] = useState(false);

  const active = enabled && !disabled && !unsupported;
  const palette = resolveMeshPalette(preset, theme, customColors);
  const effSpeed = prefersReducedMotion() ? 0 : speed;

  // 调色板 / 形变变化：增量 update（不重建上下文）
  const colorKey = palette.colors.join(",");
  useEffect(() => {
    if (!active) return;
    handleRef.current?.update({
      colors: palette.colors,
      distortion: palette.distortion,
      swirl: palette.swirl,
    });
    // palette 每次渲染都是新对象，用 colorKey 做身份
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active, colorKey, palette.distortion, palette.swirl]);

  // 速度变化：只动 rAF 开关
  useEffect(() => {
    if (!active) return;
    handleRef.current?.setSpeed(effSpeed);
  }, [active, effSpeed]);

  // 挂载 / 卸载：只在 active 翻转时建销 WebGL 上下文
  useEffect(() => {
    if (!active) return;
    const host = hostRef.current;
    if (!host) return;
    const r = mountMeshGradient(host, {
      colors: palette.colors,
      distortion: palette.distortion,
      swirl: palette.swirl,
      speed: effSpeed,
    });
    if (!r.ok) {
      setUnsupported(true);
      return;
    }
    handleRef.current = r.handle;
    return () => {
      r.handle.dispose();
      handleRef.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active]);

  if (!enabled || disabled) return null;

  return (
    <div
      className="mesh-bg"
      data-paper-shader-host=""
      aria-hidden="true"
      style={{ "--mesh-strength": String(opacity / 100) } as CSSProperties}
    >
      <div className="mesh-bg-canvas" ref={hostRef} />
      <div className="mesh-bg-veil" />
    </div>
  );
}
