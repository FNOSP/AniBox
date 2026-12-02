/* [mesh-bg] Mesh Gradient 动态背景的**纯逻辑**部分（无 DOM / 无 WebGL，可直接单测）。
 *
 * 设计来源：https://shaders.paper.design/mesh-gradient （Paper Shaders 的 MeshGradient，
 * Apache-2.0）。着色器与运行时直接复用 `@paper-design/shaders`，不自己重写 GLSL ——
 * 这样上游修 bug / 调参我们跟着升级即可。
 *
 * 这里只负责三件事：
 *   1. 预设配色表（每个预设给浅色/深色两套，浅色下必须足够淡，否则文字读不清）；
 *   2. 把来自 localStorage / Rust config 的**任意脏值**归一成合法参数
 *      （旧版本没有这些键、用户手改 config 都可能给出非法值）；
 *   3. 解析出最终要交给着色器的颜色数组与形变参数。
 */

export type MeshPresetId = "aurora" | "dusk" | "ocean" | "moss" | "ember" | "mono" | "custom";
export type MeshTheme = "light" | "dark";

export type MeshPreset = {
  id: MeshPresetId;
  label: string;
  light: readonly string[];
  dark: readonly string[];
  /** 覆盖官方默认值（0.8 / 0.1）；不填用默认 */
  distortion?: number;
  swirl?: number;
};

/** 自定义配色固定 4 个色斑：再多界面会花、设置项也不再「简单」。 */
export const MESH_CUSTOM_COLOR_COUNT = 4;

/** 官方默认形变参数（demo 同款）。 */
export const MESH_DISTORTION = 0.8;
export const MESH_SWIRL = 0.1;

/* [mesh-bg] 浅色色板取值依据（不是随手调）：
   底色要经过 .mesh-bg-veil 的白纱（默认浓度 35 → 26% 权重）才显示，所以「看起来的色」
   ≈ 0.26×色板 + 0.74×#eef0f5。初版色板（#cfe4ff 一类）叠完只剩 2~3 级通道差，
   实测等于看不见流动；这版统一加深约 20 级，叠完相邻色斑差 4.7~14.2（约 2 倍），
   而正文最差对比度仍有 13.1:1（AAA）。改色板时请按这两个指标复算，
   别只凭肉眼在深色下验收。 */
export const MESH_PRESETS: readonly MeshPreset[] = [
  {
    id: "aurora",
    label: "极光",
    light: ["#a8c8f5", "#bcb2f0", "#a2daf7", "#d8b0f2"],
    dark: ["#0a84ff", "#5e5ce6", "#64d2ff", "#bf5af2"],
  },
  {
    id: "dusk",
    label: "暮色",
    light: ["#f7cfa4", "#f7bdcd", "#dcc0f5", "#b8d2f7"],
    dark: ["#ff9f0a", "#ff375f", "#bf5af2", "#0a84ff"],
  },
  {
    id: "ocean",
    label: "海雾",
    light: ["#8ecfe0", "#8fbfe8", "#a3c2ee", "#8ecfc4"],
    dark: ["#64d2ff", "#0a84ff", "#5ac8fa", "#30b0c7"],
  },
  {
    id: "moss",
    label: "林隙",
    light: ["#93d9a6", "#b7dd8a", "#8ecdbd", "#a6d9a0"],
    dark: ["#30d158", "#34c759", "#a3e635", "#0d9488"],
  },
  {
    id: "ember",
    label: "暖砂",
    light: ["#e8a85c", "#e88070", "#e8cd5e", "#e89a8f"],
    dark: ["#ff9f0a", "#ff6b35", "#ffd60a", "#c2410c"],
    distortion: 0.9,
  },
  {
    // 最克制的一套：不引入任何色相，只让中性灰有缓慢的明暗流动
    id: "mono",
    label: "石墨",
    light: ["#aab0bb", "#d8dce4", "#939ba9", "#c6ccd8"],
    dark: ["#3a3a3c", "#5a5a5e", "#2c2c2e", "#48484a"],
    swirl: 0.05,
  },
  {
    id: "custom",
    label: "自定义颜色",
    light: ["#a8c8f5", "#bcb2f0", "#a2daf7", "#d8b0f2"],
    dark: ["#0a84ff", "#5e5ce6", "#64d2ff", "#bf5af2"],
  },
];

export const MESH_DEFAULT_PRESET: MeshPresetId = "aurora";
/** 默认色板（与极光深色一致）：用户切到「自定义颜色」时色板上已经有可用的色。 */
export const MESH_DEFAULT_COLORS: readonly string[] = MESH_PRESETS[0].dark;

const HEX_RE = /^#[0-9a-f]{6}$/i;
const PRESET_IDS = new Set<string>(MESH_PRESETS.map((p) => p.id));

/** 任意值 → 合法预设 id（非法回退默认）。 */
export function normalizeMeshPreset(v: unknown): MeshPresetId {
  return typeof v === "string" && PRESET_IDS.has(v) ? (v as MeshPresetId) : MESH_DEFAULT_PRESET;
}

/** 单个颜色归一：#RRGGBB（大小写随意）；非法返回 null。 */
export function normalizeHexColor(v: unknown): string | null {
  if (typeof v !== "string") return null;
  const s = v.trim();
  return HEX_RE.test(s) ? s.toLowerCase() : null;
}

/**
 * 自定义色板归一：**补齐到 4 个**（多截少补），非法位逐个回退到默认色板同一位。
 * 为什么不整体回退：用户改第 3 个色时把第 4 个写坏了，不该丢掉前两个已改好的色。
 */
export function normalizeMeshColors(v: unknown): string[] {
  const arr = Array.isArray(v) ? v : [];
  const out: string[] = [];
  for (let i = 0; i < MESH_CUSTOM_COLOR_COUNT; i += 1) {
    const hex = normalizeHexColor(arr[i]);
    out.push(hex ?? (MESH_DEFAULT_COLORS[i] as string));
  }
  return out;
}

/** 速度：0..=2（0 = 静止，rAF 完全停止）。非法回默认 0.6。 */
export function normalizeMeshSpeed(v: unknown): number {
  const n = Number(v);
  if (v === null || v === undefined || v === "" || !Number.isFinite(n)) return 0.6;
  return Math.min(2, Math.max(0, Math.round(n * 100) / 100));
}

/** 色斑可见度百分比（5..100，默认 35）：越高底纱越薄、色斑越明显。 */
export function normalizeMeshOpacity(v: unknown): number {
  const n = Number(v);
  if (v === null || v === undefined || v === "" || !Number.isFinite(n)) return 35;
  return Math.min(100, Math.max(5, Math.round(n)));
}

export type ResolvedMeshPalette = {
  colors: string[];
  distortion: number;
  swirl: number;
};

/** 解析出交给着色器的最终参数：预设 × 主题（custom 用用户色板，深浅通用）。 */
export function resolveMeshPalette(
  preset: unknown,
  theme: MeshTheme,
  customColors: unknown,
): ResolvedMeshPalette {
  const id = normalizeMeshPreset(preset);
  if (id === "custom") {
    return { colors: normalizeMeshColors(customColors), distortion: MESH_DISTORTION, swirl: MESH_SWIRL };
  }
  const def = MESH_PRESETS.find((p) => p.id === id) ?? MESH_PRESETS[0];
  return {
    colors: [...(theme === "dark" ? def.dark : def.light)],
    distortion: def.distortion ?? MESH_DISTORTION,
    swirl: def.swirl ?? MESH_SWIRL,
  };
}
