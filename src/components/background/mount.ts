/* [mesh-bg] ShaderMount 的**生命周期适配层**（纯 DOM/WebGL，不含 React 之外的业务逻辑）。
 *
 * 为什么不直接用 `@paper-design/shaders-react` 的组件：
 *   它每次重渲染都会 `processUniforms()` 走一遍 Promise 链，切换配色/速度时会出现
 *   「旧帧 → 空帧 → 新帧」的闪烁；我们的底色是全屏常驻元素，闪烁会非常明显。
 *   这里直接持有 vanilla `ShaderMount`，用 `setUniforms / setSpeed` 做**增量更新**，
 *   只有挂载/卸载才建销资源。
 *
 * 另外三件事必须由我们兜住（官方包不管）：
 *   1. WebGL2 不可用（老显卡/远程桌面/被关掉的 GPU 黑名单）→ 静默降级成纯主题底色，
 *      **不能**抛错把整个 App 打崩；
 *   2. 页面隐藏 / 滚出视口时官方会自动停 rAF，但 `prefers-reduced-motion` 与性能模式
 *      必须由我们主动刹车（speed=0）；
 *   3. 卸载必须 `dispose()`：它内部持有 ResizeObserver / IntersectionObserver 与 WebGL 上下文，
 *      StrictMode 双挂载下不 dispose 会残留一整个 GL 上下文。
 */

import {
  ShaderMount,
  meshGradientFragmentShader,
  type ShaderMountUniforms,
} from "@paper-design/shaders";

export type MeshMountParams = {
  colors: string[];
  distortion: number;
  swirl: number;
  /** 动画速度：0 = 完全静止（rAF 停止，零持续开销） */
  speed: number;
};

export type MeshMountHandle = {
  /** 增量更新参数（不重建上下文） */
  update: (next: Pick<MeshMountParams, "colors" | "distortion" | "swirl">) => void;
  /** 单独更新速度（0 会让 rAF 停下） */
  setSpeed: (speed: number) => void;
  /** 释放 WebGL 上下文与两个 observer */
  dispose: () => void;
};

const HEX_RE = /^#([0-9a-f]{6})$/i;

/** #RRGGBB → [r,g,b,a]（0..1）。只接受 6 位十六进制，其余给白色，避免把 NaN 喂进 GL。 */
export function hexToRgba(hex: string): [number, number, number, number] {
  if (!HEX_RE.test(hex)) return [1, 1, 1, 1];
  const n = parseInt(hex.slice(1), 16);
  return [((n >> 16) & 255) / 255, ((n >> 8) & 255) / 255, (n & 255) / 255, 1];
}

/**
 * 组装着色器 uniform。
 * ⚠ `u_colors` 必须是**固定 10 项**的 vec4 数组：GLSL 里 `uniform vec4 u_colors[10]`
 *   用 `uniform4fv` 一次上传时长度不足会在部分驱动上报 INVALID_OPERATION。
 *   官方 React 包只传实际数量的颜色 —— 它在多数机器上能跑，但我们直接传满，
 *   彻底避开这类驱动差异（多余的项被 `u_colorsCount` 截断，不参与计算）。
 */
export function buildMeshUniforms(p: MeshMountParams): ShaderMountUniforms {
  const slots = 10;
  const colors: number[][] = [];
  for (let i = 0; i < slots; i += 1) {
    const c = p.colors[i];
    colors.push(c ? hexToRgba(c) : [0, 0, 0, 0]);
  }
  return {
    u_colors: colors,
    u_colorsCount: Math.min(p.colors.length, slots),
    u_distortion: p.distortion,
    u_swirl: p.swirl,
    u_grainMixer: 0,
    u_grainOverlay: 0,
    // 尺寸：世界尺寸给 0 = 跟随画布；fit=cover 让色斑铺满任意窗口比例
    u_fit: 2,
    u_rotation: 0,
    u_scale: 1,
    u_offsetX: 0,
    u_offsetY: 0,
    u_originX: 0.5,
    u_originY: 0.5,
    u_worldWidth: 0,
    u_worldHeight: 0,
  };
}

export type MountMeshResult =
  | { ok: true; handle: MeshMountHandle }
  | { ok: false; reason: string };

/**
 * 把 mesh gradient 挂到 `host`（会往 host 里 prepend 一个 canvas）。
 * 失败时返回 `{ ok:false }`，调用方据此保持纯主题底色，不抛异常。
 */
export function mountMeshGradient(host: HTMLElement, params: MeshMountParams): MountMeshResult {
  // 先探一次 WebGL2：官方 ShaderMount 在拿不到上下文时直接 throw，
  // 这里提前判断能把「设备不支持」变成可预期的降级路径。
  try {
    const probe = document.createElement("canvas");
    if (!probe.getContext("webgl2")) return { ok: false, reason: "WebGL2 不可用" };
    // 探测用的上下文立刻释放，避免占用上下文配额（Win 上默认上限 16 个）
    probe.getContext("webgl2")?.getExtension("WEBGL_lose_context")?.loseContext();
  } catch {
    return { ok: false, reason: "WebGL2 探测失败" };
  }

  let mount: ShaderMount;
  try {
    mount = new ShaderMount(
      host,
      meshGradientFragmentShader,
      buildMeshUniforms(params),
      // 底色只需要铺满，不需要抗锯齿/深度/模板 —— 省显存也省带宽
      { antialias: false, depth: false, stencil: false, alpha: true },
      params.speed,
      0,
      // 底色是柔和渐变，1x 渲染足够（默认的 2x 会让 4K 屏每帧多写 4 倍像素）
      1,
      // 上限 ≈ 1440x900 的物理像素：再高在这个模糊度下没有可见收益
      1440 * 900,
    );
  } catch (e) {
    return { ok: false, reason: e instanceof Error ? e.message : String(e) };
  }

  return {
    ok: true,
    handle: {
      update(next) {
        mount.setUniforms(buildMeshUniforms({ ...next, speed: params.speed }));
        params = { ...next, speed: params.speed };
      },
      setSpeed(speed) {
        mount.setSpeed(speed);
      },
      dispose() {
        try {
          mount.dispose();
        } catch {
          /* 上下文已被驱动丢弃时 dispose 可能再抛，忽略 */
        }
      },
    },
  };
}
