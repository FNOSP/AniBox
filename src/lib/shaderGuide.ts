/* [lc-2009] 着色器速查弹窗数据 —— 内容照抄用户提供的折叠块（mpv.config 滤镜指南）。
   一级 4 项：动漫 / 真人 / 滤镜系列速查 / 单个着色器开关。
   组合行的 chips = 可点击应用的预设 key（与 fntv_shader.lua PRESETS 一致）；
   单开关行点击 = 叠加/移除（toggle）。供 ShaderGuideModal 与后续新版 UI 共用。 */

export type GuideChip = { key: string; label: string };
export type GuideRow = {
  scene: string; // 「片源 → 输出」或「菜单名称」
  chips?: GuideChip[]; // 可点击应用的组合
  note?: string; // 推荐组合的纯文字说明（如「无需超分」）
  func?: string; // 功能列（速查表）
  perf: string; // 性能列：低/中/高/极高/—
};
export type GuideGroup = {
  id: string;
  title: string;
  summary: string; // 折叠块 summary 行的小注
  rows: GuideRow[];
};

/** 性能等级 → 颜色（Radix Colors 语义色，见弹窗组件映射） */
export const PERF_LEVELS = ["低", "中", "高", "极高"] as const;

/* [lc-2341] 实测每帧 GPU 耗时（tests/measure_mpv_shaders.py 在本机跑出来的
   src/data/shader-timings.json）。作用：把「开销：高」这类主观标签换成真实 ms，
   用户选档位时第一次有自己机器上的数字依据。

   注意三条口径（与测量脚本一致，别让 UI 说得比数据多）：
   · 数值 = 该预设每帧 GPU 渲染耗时 **减去不加着色器的基线**，不是绝对耗时；
   · 只有放大场景（1066×600 → 1920×1080 窗口）与缩小场景（4K 源）两种画面，
     换分辨率/换片源数字会变，它是「同一台机器上横向比较」用的；
   · 数据针对测量那台机器的显卡，别的卡不通用 —— 所以 panel 里带上 device 名。 */
export type ShaderTimings = {
  device: string;
  measured_at: string;
  baseline_ms: Record<string, number>;
  baseline_first_ms?: Record<string, number>;
  results: Record<string, number | null>;
  compile_ms?: Record<string, number | null>;
};

/** 取某个预设的实测耗时（ms）；没测到返回 null，UI 回落显示档位标签。 */
export function timingOf(timings: ShaderTimings | null, key: string): number | null {
  if (!timings) return null;
  const v = timings.results[key];
  return typeof v === "number" && v >= 0 ? v : null;
}

/** 首次编译/初始化的额外卡顿（ms）；null = 未测到。
 *
 * 这个数与 timingOf 回答的是两个不同问题，不能合并：
 *   timingOf  → 稳态每帧开销，决定「播起来会不会掉帧」；
 *   compileOf → 切换/起播时着色器编译的一次性卡顿，决定「点下去要等多久」。
 * 实测 ArtCNN 系列每帧只多 0.9ms，但首帧要多等 14 秒 —— 只看前一个数会
 * 让人误以为它跟 CuNNy 一样轻。 */
export function compileOf(timings: ShaderTimings | null, key: string): number | null {
  if (!timings?.compile_ms) return null;
  const v = timings.compile_ms[key];
  return typeof v === "number" && v > 0 ? v : null;
}

/** 一行说明：`1.16 ms/帧`（无数据时给空串，调用方不显示） */
export function timingNote(timings: ShaderTimings | null, key: string): string {
  const ms = timingOf(timings, key);
  if (ms === null) return "";
  return `${ms < 10 ? ms.toFixed(2) : ms.toFixed(1)} ms/帧`;
}

export const ANIME_GUIDE: GuideGroup = {
  id: "anime",
  title: "动漫",
  summary: "4K 片源无需超分；Anime4K 针对动漫优化",
  rows: [
    { scene: "720p → 4K（推荐）", chips: [{ key: "aq_hq_a", label: "Mode A (HQ)" }, { key: "aq_hq_b", label: "Mode B (HQ)" }], perf: "高" },
    { scene: "720p → 4K（性能有限）", chips: [{ key: "aq_ft_a", label: "Mode A (Fast)" }, { key: "aq_ft_b", label: "Mode B (Fast)" }, { key: "aq_ft_c", label: "Mode C (Fast)" }], perf: "中" },
    { scene: "1080p → 4K（推荐）", chips: [{ key: "aq_hq_a", label: "Mode A (HQ)" }, { key: "aq_hq_b", label: "Mode B (HQ)" }], perf: "高 / 中" },
    { scene: "1080p → 4K（性能有限）", chips: [{ key: "aq_ft_a", label: "Mode A (Fast)" }, { key: "aq_ft_b", label: "Mode B (Fast)" }, { key: "aq_ft_c", label: "Mode C (Fast)" }], perf: "中" },
    { scene: "1080p → 4K（效率）", chips: [{ key: "cunny_2x12", label: "CuNNy/2x12" }, { key: "cunny_fast", label: "CuNNy/fast" }], perf: "低" },
    { scene: "1080p → 4K（高开销）", chips: [{ key: "cunny_4x32", label: "CuNNy/4x32" }, { key: "cunny_8x32", label: "CuNNy/8x32" }], perf: "高~极高" },
    { scene: "4K 片源", note: "无需超分", perf: "—" },
  ],
};

export const LIVE_GUIDE: GuideGroup = {
  id: "live",
  title: "真人",
  summary: "4K 片源无需超分；不推荐 Anime4K，易油画感、皮肤纹理丢失",
  rows: [
    { scene: "720p → 4K", chips: [{ key: "fsrcnnx_16", label: "FSRCNNX/2x16+SSim+Krig" }], perf: "高" },
    { scene: "720p → 4K（均衡）", chips: [{ key: "fsrcnnx_8", label: "FSRCNNX/2x8+Krig" }], perf: "中" },
    { scene: "720p → 4K（性能优先）", chips: [{ key: "fsrcnnx_2", label: "FSRCNNX/2x2+Krig" }], perf: "低" },
    { scene: "1080p → 4K", chips: [{ key: "fsrcnnx_8", label: "FSRCNNX/2x8+Krig" }, { key: "fsrcnnx_16", label: "FSRCNNX/2x16+SSim+Krig" }], perf: "中 / 高" },
    { scene: "1080p → 4K（追求质感）", chips: [{ key: "artcnn_32_ravu4", label: "ArtCNN/32+RAVU-LITE-R4" }], perf: "高" },
    { scene: "1080p → 4K（效率）", chips: [{ key: "fsrcnnx_2", label: "FSRCNNX/2x2+Krig" }, { key: "cunny_4x12", label: "CuNNy/4x12" }], perf: "低~中" },
    { scene: "4K 片源", note: "无需超分；不推荐 Anime4K", perf: "—" },
  ],
};

export type SeriesGroup = {
  id: string;
  title: string;
  summary: string;
  rows: GuideRow[];
};

export const SERIES_GROUPS: SeriesGroup[] = [
  {
    id: "anime4k",
    title: "3.1 Anime4K 系列",
    summary: "真人易涂抹/塑料感，不建议用于真人",
    rows: [
      { scene: "Mode A (HQ)", chips: [{ key: "aq_hq_a", label: "应用" }], func: "Clamp_Highlights + Restore_CNN_VL + Upscale_CNN_x2_VL + AutoDownscalePre_x2/x4 + Upscale_CNN_x2_M", perf: "高" },
      { scene: "Mode B (HQ)", chips: [{ key: "aq_hq_b", label: "应用" }], func: "同上，Restore_CNN_Soft_VL", perf: "高" },
      { scene: "Mode C (HQ)", chips: [{ key: "aq_hq_c", label: "应用" }], func: "Clamp_Highlights + Upscale_Denoise_CNN_x2_VL + AutoDownscalePre_x2/x4 + Upscale_CNN_x2_M", perf: "高" },
      { scene: "Mode A+A (HQ)", chips: [{ key: "aq_hq_aa", label: "应用" }], func: "在 Mode A 基础上多一层 Restore_CNN_M（二次重建）", perf: "极高" },
      { scene: "Mode B+B (HQ)", chips: [{ key: "aq_hq_bb", label: "应用" }], func: "在 Mode B 基础上多一层 Restore_CNN_Soft_M（二次柔和重建）", perf: "极高" },
      { scene: "Mode C+A (HQ)", chips: [{ key: "aq_hq_ca", label: "应用" }], func: "降噪放大 + 额外重建", perf: "极高" },
      { scene: "Mode A (Fast)", chips: [{ key: "aq_ft_a", label: "应用" }], func: "Clamp_Highlights + Restore_CNN_M + Upscale_CNN_x2_M + AutoDownscalePre_x2/x4 + Upscale_CNN_x2_S", perf: "中" },
      { scene: "Mode B (Fast)", chips: [{ key: "aq_ft_b", label: "应用" }], func: "同上，Restore_CNN_Soft_M", perf: "中" },
      { scene: "Mode C (Fast)", chips: [{ key: "aq_ft_c", label: "应用" }], func: "Clamp_Highlights + Upscale_Denoise_CNN_x2_M + AutoDownscalePre_x2/x4 + Upscale_CNN_x2_S", perf: "中" },
      { scene: "Mode A+A (Fast)", chips: [{ key: "aq_ft_aa", label: "应用" }], func: "Clamp_Highlights + Restore_CNN_M + Upscale_CNN_x2_M + Restore_CNN_S + AutoDownscalePre_x2/x4 + Upscale_CNN_x2_S", perf: "中" },
      { scene: "Mode B+B (Fast)", chips: [{ key: "aq_ft_bb", label: "应用" }], func: "Clamp_Highlights + Restore_CNN_Soft_M + Upscale_CNN_x2_M + AutoDownscalePre_x2/x4 + Restore_CNN_Soft_S + Upscale_CNN_x2_S", perf: "中" },
      { scene: "Mode C+A (Fast)", chips: [{ key: "aq_ft_ca", label: "应用" }], func: "Clamp_Highlights + Upscale_Denoise_CNN_x2_M + AutoDownscalePre_x2/x4 + Restore_CNN_S + Upscale_CNN_x2_S", perf: "中" },
      { scene: "A4K-DTDD", chips: [{ key: "aq_dtdd", label: "应用" }], func: "Denoise_Bilateral_Mode + Deblur_DoG + Thin_HQ + Darken_HQ（去噪、去模糊、细化、加深）", perf: "中" },
    ],
  },
  {
    id: "fsrcnnx",
    title: "3.2 FSRCNNX 系列",
    summary: "通用型 CNN，真人首选，自带 Krig 色度放大",
    rows: [
      { scene: "FSRCNNX/2x2+Krig", chips: [{ key: "fsrcnnx_2", label: "应用" }], func: "FSRCNNX_x2_2_12_0_4_1_v1_fastv2 + KrigBilateral（轻量亮度 + 色度）", perf: "低" },
      { scene: "FSRCNNX/2x8+Krig", chips: [{ key: "fsrcnnx_8", label: "应用" }], func: "FSRCNNX_x2_8_0_4_1 + KrigBilateral（中等亮度 + 色度）", perf: "中" },
      { scene: "FSRCNNX/2x16+SSim+Krig", chips: [{ key: "fsrcnnx_16", label: "应用" }], func: "FSRCNNX_x2_16_0_4_1 + SSimSuperRes_RT + KrigBilateral（高质量 + 后处理修正 + 色度）", perf: "高" },
      { scene: "FSRCNNX/2x56+SSim+Krig", chips: [{ key: "fsrcnnx_56", label: "应用" }], func: "FSRCNNX_x2_56_16_4_1 + SSimSuperRes_RT + KrigBilateral（极致质量，高配置）", perf: "极高" },
    ],
  },
  {
    id: "artcnn",
    title: "3.3 ArtCNN 系列",
    summary: "新版不含 CfL，需手动开 CHROMA；_DS 降噪锐化、_DN 强降噪；C4F8 质量最好但开销极高，C4F16/C4F32 为常用",
    rows: [
      { scene: "ArtCNN/16", chips: [{ key: "artcnn_16", label: "应用" }], func: "ArtCNN_C4F16（中等质量亮度放大）", perf: "中" },
      { scene: "ArtCNN/16DS", chips: [{ key: "artcnn_16ds", label: "应用" }], func: "ArtCNN_C4F16_DS（降噪 + 中等）", perf: "中" },
      { scene: "ArtCNN/16DN", chips: [{ key: "artcnn_16dn", label: "应用" }], func: "ArtCNN_C4F16_DN（强降噪 + 中等）", perf: "中" },
      { scene: "ArtCNN/32", chips: [{ key: "artcnn_32", label: "应用" }], func: "ArtCNN_C4F32（高质量亮度放大）", perf: "高" },
      { scene: "ArtCNN/32DS", chips: [{ key: "artcnn_32ds", label: "应用" }], func: "ArtCNN_C4F32_DS（降噪 + 高质量）", perf: "高" },
      { scene: "ArtCNN/32DN", chips: [{ key: "artcnn_32dn", label: "应用" }], func: "ArtCNN_C4F32_DN（强降噪 + 高质量）", perf: "高" },
      { scene: "ArtCNN/48", chips: [{ key: "artcnn_48", label: "应用" }], func: "ArtCNN_v0_C4F8（极高质量·更大模型）", perf: "极高" },
      { scene: "ArtCNN/48DS", chips: [{ key: "artcnn_48ds", label: "应用" }], func: "ArtCNN_v0_C4F8_DS（降噪 + 极高质量）", perf: "极高" },
      { scene: "ArtCNN/48DS_CMP", chips: [{ key: "artcnn_48ds_cmp", label: "应用" }], func: "ArtCNN_v0_C4F8_DS_CMP（+压缩伪影修复）", perf: "极高" },
    ],
  },
  {
    id: "cunny",
    title: "3.4 CuNNy 系列",
    summary: "新版不含 CfL，需手动配色度；主要针对动漫/视觉小说，真人可能不如 FSRCNNX/ArtCNN；dp4a 需 Vulkan + dp4a 硬件",
    rows: [
      { scene: "CuNNy/faster", chips: [{ key: "cunny_faster", label: "应用" }], func: "CuNNy-faster-DS（极轻量放大）", perf: "低" },
      { scene: "CuNNy/fast", chips: [{ key: "cunny_fast", label: "应用" }], func: "CuNNy-fast-DS（轻量放大）", perf: "低" },
      { scene: "CuNNy/2x12", chips: [{ key: "cunny_2x12", label: "应用" }], func: "CuNNy-2x12-DS（入门放大）", perf: "低" },
      { scene: "CuNNy/3x12", chips: [{ key: "cunny_3x12", label: "应用" }], func: "CuNNy-3x12-DS（低端放大）", perf: "中" },
      { scene: "CuNNy/4x12", chips: [{ key: "cunny_4x12", label: "应用" }], func: "CuNNy-4x12-DS（中低端放大）", perf: "中" },
      { scene: "CuNNy/4x16", chips: [{ key: "cunny_4x16", label: "应用" }], func: "CuNNy-4x16-DS（均衡放大）", perf: "中" },
      { scene: "CuNNy/4x24", chips: [{ key: "cunny_4x24", label: "应用" }], func: "CuNNy-4x24-DS（中高端放大）", perf: "高" },
      { scene: "CuNNy/4x32", chips: [{ key: "cunny_4x32", label: "应用" }], func: "CuNNy-4x32-DS（高端放大）", perf: "高" },
      { scene: "CuNNy/8x32", chips: [{ key: "cunny_8x32", label: "应用" }], func: "CuNNy-8x32-DS（极致放大）", perf: "极高" },
      { scene: "dp4a 版本", note: "同规格文件名带 -Q，Vulkan 加速，需 mpv.conf 设 vo=gpu-next + gpu-api=vulkan", perf: "比同规格低一档" },
    ],
  },
];

export const SWITCH_GROUP: GuideGroup = {
  id: "switch",
  title: "单个着色器开关",
  summary: "点击叠加到当前组合 / 再点移除；CHROMA: CFL / Krig 需手动开才有色度放大",
  rows: [
    { scene: "LUMA: NNEDI3/x4", chips: [{ key: "sw_nnedi3_x4", label: "叠加" }], func: "nnedi3_nns128_win8x4（边缘导向亮度放大）", perf: "中" },
    { scene: "LUMA: NNEDI3/x6", chips: [{ key: "sw_nnedi3_x6", label: "叠加" }], func: "nnedi3_nns128_win8x6（更高质量）", perf: "高" },
    { scene: "LUMA: FSRCNNX/2x16", chips: [{ key: "sw_fsrcnnx_16", label: "叠加" }], func: "FSRCNNX_x2_16_0_4_1（亮度放大）", perf: "高" },
    { scene: "LUMA: RAVU-ZOOM-R2", chips: [{ key: "sw_ravu_r2", label: "叠加" }], func: "ravu_zoom_r2（亮度缩放）", perf: "中" },
    { scene: "LUMA: RAVU-ZOOM-R3", chips: [{ key: "sw_ravu_r3", label: "叠加" }], func: "ravu-zoom-ar-r3.hook（更高质量）", perf: "中" },
    { scene: "LUMA: RAVU-LITE-R4", chips: [{ key: "sw_ravu_r4", label: "叠加" }], func: "ravu-lite-ar-r4.hook（轻量）", perf: "低" },
    { scene: "SSimSuperRes_RT", chips: [{ key: "sw_ssim_sr", label: "叠加" }], func: "SSimSuperRes_RT（后处理锐化修正）", perf: "中" },
    { scene: "SSimDownscaler_RT", chips: [{ key: "sw_ssim_ds", label: "叠加" }], func: "SSimDownscaler_RT（下采样，高→低）", perf: "中" },
    { scene: "CHROMA: CFL_RT", chips: [{ key: "sw_cfl", label: "叠加" }], func: "CfL_Prediction_RT（色度放大）", perf: "低" },
    { scene: "CHROMA: Krig", chips: [{ key: "sw_krig", label: "叠加" }], func: "KrigBilateral（色度放大）", perf: "低" },
    { scene: "AMD: FSR_EASU_RT", chips: [{ key: "sw_fsr_easu", label: "叠加" }], func: "AMD_FSR_EASU_rgb_RT（FSR 放大 EASU）", perf: "低" },
    { scene: "AMD: FSR_RGB_RT", chips: [{ key: "sw_fsr_rgb", label: "叠加" }], func: "AMD_FSR_rgb_RT（FSR 放大 RGB）", perf: "低" },
    { scene: "Anime4K: 重建", chips: [{ key: "sw_aq_restore", label: "叠加" }], func: "Anime4K_Restore_CNN_M（线条重建）", perf: "中" },
    { scene: "Anime4K: 放大", chips: [{ key: "sw_aq_gan", label: "叠加" }], func: "Anime4K_Upscale_GAN_x2_M（GAN 放大）", perf: "高" },
    { scene: "OUTPUT: 自适应锐化_RT", chips: [{ key: "sw_sharpen", label: "叠加" }], func: "adaptive_sharpen_RT（自适应锐化）", perf: "低" },
    { scene: "OUTPUT: 伪HDR", chips: [{ key: "sw_fakehdr", label: "叠加" }], func: "fake_hdr（igv faux-HDR：SDR 伪高动态提亮观感）", perf: "低" },
  ],
};

/** 单开关 key → 对应 shader 文件名（用于根据真实 glsl-shaders 链精确判断激活态） */
export const SWITCH_SHADER_FILES: Record<string, string> = {
  sw_nnedi3_x4: "nnedi3_nns128_win8x4.glsl",
  sw_nnedi3_x6: "nnedi3_nns128_win8x6.glsl",
  sw_fsrcnnx_16: "FSRCNNX_x2_16-0-4-1.glsl",
  sw_ravu_r2: "ravu_zoom_r2.glsl",
  sw_ravu_r3: "ravu-zoom-ar-r3.hook",
  sw_ravu_r4: "ravu-lite-ar-r4.hook",
  sw_ssim_sr: "SSimSuperRes_RT.glsl",
  sw_ssim_ds: "SSimDownscaler_RT.glsl",
  sw_cfl: "CfL_Prediction_RT.glsl",
  sw_krig: "KrigBilateral.glsl",
  sw_fsr_easu: "AMD_FSR_EASU_rgb_RT.glsl",
  sw_fsr_rgb: "AMD_FSR_rgb_RT.glsl",
  sw_aq_restore: "Anime4K_Restore_CNN_M.glsl",
  sw_aq_gan: "Anime4K_Upscale_GAN_x2_M.glsl",
  sw_sharpen: "adaptive_sharpen_RT.glsl",
  sw_fakehdr: "fake_hdr.glsl",
};

/** 判断某个单开关（sw_*）对应的着色器文件是否已在当前 glsl-shaders 链中 */
export function isSwitchInChain(chainParts: string[], key: string): boolean {
  const file = SWITCH_SHADER_FILES[key];
  if (!file) return false;
  const target = file.toLowerCase();
  return chainParts.some((raw) => {
    const norm = raw.trim().replace(/\\/g, "/").toLowerCase();
    return norm === target || norm.endsWith("/" + target);
  });
}

/** 通用建议（弹窗底部固定提示，照抄 mpv.config「通用建议」要点） */
export const GUIDE_TIPS = [
  "色度放大优先：CfL 或 KrigBilateral 叠加在链首，提升色彩边缘。",
  "亮度放大只选一个：ArtCNN 与 RAVU 等亮度放大不要同时叠加。",
  "后处理放在放大之后：SSimSuperRes、自适应锐化用于修正放大后的伪影。",
  "下采样仅用于高→低：SSimDownscaler 适合 4K 片源在 1080p 屏播放。",
  "4K 片源通常无需超分；低码率噪点多的片源适合恢复/降噪路线而非强力超分。",
];
