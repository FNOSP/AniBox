/* [mesh-bg] WebGL 图层的**共享挂载逻辑**（主背景与设置页预览共用）。
 *
 * 为什么抽成 hook：主背景（MeshBackdrop）与设置页预览（MeshPreview）除了 DOM 结构与
 * 尺寸之外，生命周期完全一样 —— 建销上下文、增量更新 uniform、速度开关、系统减少动效。
 * 复制第二份必然漂移（改了一处忘另一处），所以统一走这里。
 *
 * 三条必须守住的约束（都是上一轮踩过的）：
 *   1. `active=false` 时必须**不建**上下文；翻转为 true 时才挂载。
 *   2. 颜色/形变只能走 `update()` 增量更新，**不能重建** —— 重建会闪一帧空白。
 *   3. 卸载必须 `dispose()`，否则严格模式双挂载会残留一整个 GL 上下文。
 */

import { useEffect, useRef, useState } from "react";
import { mountMeshGradient, type MeshMountHandle } from "./mount";

export type MeshLayerInput = {
  /** 调用方是否希望持有 WebGL 上下文（false 时不挂载、不占资源） */
  active: boolean;
  colors: string[];
  distortion: number;
  swirl: number;
  /** 0 = 静止（rAF 停止） */
  speed: number;
  /** 外部暂停（如窗口后台/被全屏不透明页遮挡） */
  paused?: boolean;
};

export type MeshLayerHandle = {
  /** 交给着色器宿主的 div ref */
  hostRef: React.RefObject<HTMLDivElement | null>;
  /** 设备不支持 WebGL2 / 挂载抛错 → true，调用方据此降级 */
  unsupported: boolean;
};

/** 系统「减少动效」：与其用一个静态值，不如订阅变化 —— 用户在系统设置里改完应当立刻生效。 */
function useReducedMotion(): boolean {
  const [reduced, setReduced] = useState<boolean>(() => {
    if (typeof window === "undefined") return false;
    return window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  });
  useEffect(() => {
    const mq = window.matchMedia("(prefers-reduced-motion: reduce)");
    const onChange = () => setReduced(mq.matches);
    mq.addEventListener("change", onChange);
    return () => mq.removeEventListener("change", onChange);
  }, []);
  return reduced;
}

export function useMeshLayer({
  active,
  colors,
  distortion,
  swirl,
  speed,
  paused = false,
}: MeshLayerInput): MeshLayerHandle {
  const hostRef = useRef<HTMLDivElement | null>(null);
  const handleRef = useRef<MeshMountHandle | null>(null);
  const [unsupported, setUnsupported] = useState(false);
  const reduced = useReducedMotion();
  const effSpeed = reduced ? 0 : speed;
  /** 颜色数组每次渲染都是新引用：用拼接串当身份，避免无意义的 uniform 重传 */
  const colorKey = colors.join(",");

  // 调色板 / 形变变化 → 增量更新（不重建上下文、不闪帧）
  useEffect(() => {
    if (!active) return;
    handleRef.current?.update({ colors, distortion, swirl });
    // colors 的身份由 colorKey 表达
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active, colorKey, distortion, swirl]);

  // 速度变化 → 只开/关 rAF
  useEffect(() => {
    if (!active) return;
    handleRef.current?.setSpeed(effSpeed);
  }, [active, effSpeed]);

  // 外部暂停（窗口失焦 / 被不透明全屏视图遮挡）→ 彻底停止 rAF
  useEffect(() => {
    if (!active) return;
    handleRef.current?.setPaused(paused);
  }, [active, paused]);

  // 挂载 / 卸载：只在 active 翻转时建销 GL 上下文。
  // 失败（WebGL2 不可用）后置 unsupported，不再重试 —— 调用方应降级成纯主题底色。
  useEffect(() => {
    if (!active) return;
    const host = hostRef.current;
    if (!host) return;
    const r = mountMeshGradient(host, { colors, distortion, swirl, speed: effSpeed, paused });
    if (!r.ok) {
      setUnsupported(true);
      return;
    }
    handleRef.current = r.handle;
    return () => {
      r.handle.dispose();
      handleRef.current = null;
    };
    // 挂载只依赖 active：颜色/速度由上面两个 effect 增量更新
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active]);

  return { hostRef, unsupported };
}
