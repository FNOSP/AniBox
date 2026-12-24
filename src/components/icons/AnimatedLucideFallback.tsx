import { motion } from "motion/react";
import { forwardRef } from "react";
import type { ComponentType, HTMLAttributes } from "react";
import type { LucideProps } from "lucide-react";
import { cn } from "./cn";

export type FallbackMotionPreset = "pop" | "tilt" | "nudge" | "pulse";

export interface AnimatedIconHandle {
  startAnimation?: () => void;
  stopAnimation?: () => void;
}

export interface AnimatedIconProps extends HTMLAttributes<HTMLDivElement> {
  size?: number | string;
  strokeWidth?: number | string;
  fill?: string;
  color?: string;
  absoluteStrokeWidth?: boolean;
}

const PRESET_HOVER: Record<FallbackMotionPreset, Record<string, number | number[]>> = {
  pop: { scale: 1.1 },
  tilt: { rotate: -10, scale: 1.06 },
  nudge: { y: -1.5, scale: 1.05 },
  pulse: { scale: [1, 1.12, 1] },
};

const SPRING_TRANSITION = {
  type: "spring" as const,
  stiffness: 420,
  damping: 22,
  mass: 0.6,
};

/**
 * 为 pqoqubbw/icons 尚未收录的 Lucide 图标统一包裹轻微弹簧微动效，
 * 不手编自定义 SVG 路径，保持与 pqoqubbw/icons 视觉、Props 和动效一致。
 */
export function withAnimatedIcon(
  Icon: ComponentType<LucideProps>,
  preset: FallbackMotionPreset = "pop",
  displayName?: string
) {
  const AnimatedFallbackIcon = forwardRef<AnimatedIconHandle, AnimatedIconProps>(
    ({ className, size = 24, strokeWidth = 2, fill = "none", color, absoluteStrokeWidth, style, ...divProps }, _ref) => (
      <motion.div
        className={cn("pqo-icon", className)}
        style={style}
        whileHover={PRESET_HOVER[preset]}
        whileTap={{ scale: 0.94 }}
        transition={SPRING_TRANSITION}
        {...(divProps as Record<string, unknown>)}
      >
        <Icon
          size={size}
          strokeWidth={strokeWidth}
          fill={fill}
          color={color}
          absoluteStrokeWidth={absoluteStrokeWidth}
        />
      </motion.div>
    )
  );
  AnimatedFallbackIcon.displayName =
    displayName || `Animated(${Icon.displayName || Icon.name || "Icon"})`;
  return AnimatedFallbackIcon;
}
