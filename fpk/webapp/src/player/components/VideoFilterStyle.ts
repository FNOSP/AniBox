// player/components/VideoFilterStyle.ts —— 网页端画面滤镜、均衡器与画面变换（对齐 input.conf:72-83, 119-142）。
// 浏览器 <video> 不支持 mpv 原生 GLSL 着色器管线，这里提供真实可用的画面增强预设、均衡器、缩放/裁切/比例/翻转/旋转。

export type VideoPresetId = "off" | "anime_crisp" | "cinema_contrast" | "vivid" | "warm_night";

export type AspectOverride = "auto" | "16:9" | "4:3" | "2.35:1";

export interface VideoVisualState {
  preset: VideoPresetId;
  contrast: number;   // -50 ~ +50 (步进 1，对应 input.conf:72-73)
  brightness: number; // -50 ~ +50 (步进 1，对应 input.conf:74-75)
  gamma: number;      // -50 ~ +50 (模拟亮度曲线，对应 input.conf:76-77)
  saturation: number; // -50 ~ +50 (步进 1，对应 input.conf:78-79)
  hue: number;        // -180 ~ +180 (对应 input.conf:80-81)
  zoom: number;       // -0.5 ~ +2.0 (对应 input.conf:119-120)
  panscan: boolean;   // 裁切填充 (p，对应 input.conf:121)
  rotate: 0 | 90 | 180 | 270;
  hflip: boolean;
  vflip: boolean;
  aspect: AspectOverride;
}

export const DEFAULT_VIDEO_VISUAL: VideoVisualState = {
  preset: "off",
  contrast: 0,
  brightness: 0,
  gamma: 0,
  saturation: 0,
  hue: 0,
  zoom: 0,
  panscan: false,
  rotate: 0,
  hflip: false,
  vflip: false,
  aspect: "auto",
};

export const VIDEO_PRESETS: Array<{
  id: VideoPresetId;
  label: string;
  desc: string;
  filter: string;
}> = [
  { id: "off", label: "关闭画面增强", desc: "原片直出", filter: "" },
  {
    id: "anime_crisp",
    label: "动漫鲜明（高反差 + 色彩增强）",
    desc: "动漫鲜明",
    filter: "contrast(1.07) saturate(1.16) brightness(1.02)",
  },
  {
    id: "cinema_contrast",
    label: "影院质感（暗部收紧 + 柔和过渡）",
    desc: "影院质感",
    filter: "contrast(1.12) saturate(1.04) brightness(0.98)",
  },
  {
    id: "vivid",
    label: "通透鲜艳（提亮 + 高饱和）",
    desc: "通透鲜艳",
    filter: "contrast(1.05) saturate(1.25) brightness(1.05)",
  },
  {
    id: "warm_night",
    label: "夜间护眼（柔和暖色调）",
    desc: "夜间护眼",
    filter: "brightness(0.92) contrast(0.98) sepia(0.14) saturate(0.95)",
  },
];

export function describeVideoPreset(v: VideoVisualState): string {
  const parts: string[] = [];
  const p = VIDEO_PRESETS.find((x) => x.id === v.preset);
  if (p && p.id !== "off") parts.push(p.desc);
  if (v.contrast || v.brightness || v.gamma || v.saturation || v.hue) parts.push("自定义均衡器");
  if (v.rotate !== 0) parts.push(`旋转 ${v.rotate}°`);
  if (v.hflip) parts.push("水平翻转");
  if (v.vflip) parts.push("垂直翻转");
  if (v.panscan) parts.push("裁切填充");
  if (v.aspect !== "auto") parts.push(v.aspect);
  if (Math.abs(v.zoom) > 0.001) parts.push(`缩放 ${Math.round(Math.pow(2, v.zoom) * 100)}%`);
  return parts.join(" · ");
}

export function buildVideoCssFilter(v: VideoVisualState): string {
  const tokens: string[] = [];
  const preset = VIDEO_PRESETS.find((x) => x.id === v.preset);
  if (preset?.filter) tokens.push(preset.filter);
  const b = 1 + (v.brightness + v.gamma * 0.6) / 100;
  const c = 1 + v.contrast / 100;
  const s = 1 + v.saturation / 100;
  if (Math.abs(b - 1) > 0.001) tokens.push(`brightness(${Math.max(0.2, b).toFixed(3)})`);
  if (Math.abs(c - 1) > 0.001) tokens.push(`contrast(${Math.max(0.2, c).toFixed(3)})`);
  if (Math.abs(s - 1) > 0.001) tokens.push(`saturate(${Math.max(0, s).toFixed(3)})`);
  if (v.hue !== 0) tokens.push(`hue-rotate(${v.hue}deg)`);
  return tokens.join(" ");
}

export function buildVideoCssTransform(v: VideoVisualState): string {
  const ops: string[] = [];
  const scale = Math.pow(2, v.zoom);
  const sx = (v.hflip ? -1 : 1) * scale;
  const sy = (v.vflip ? -1 : 1) * scale;
  if (Math.abs(sx - 1) > 0.001 || Math.abs(sy - 1) > 0.001) {
    ops.push(`scale(${sx.toFixed(3)}, ${sy.toFixed(3)})`);
  }
  if (v.rotate !== 0) {
    ops.push(`rotate(${v.rotate}deg)`);
  }
  return ops.join(" ");
}

export function hasActiveVisualFilter(v: VideoVisualState): boolean {
  return (
    v.preset !== "off" ||
    v.contrast !== 0 ||
    v.brightness !== 0 ||
    v.gamma !== 0 ||
    v.saturation !== 0 ||
    v.hue !== 0
  );
}
