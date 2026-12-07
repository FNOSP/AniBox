// player/subtitles/subtitleStyle.ts —— 网页播放器字幕自定义样式状态与持久化单源。
// 字号（subScale）与底距（subBottom）直接复用 playerPrefs 既有键名，保证设置页与播放页双向互通。

import { PLAYER_PREF_KEYS, readPrefNum, writePref } from "../../lib/playerPrefs";

export type SubtitleAssMode = "styled" | "native";

export interface SubtitleStyle {
  /** 字号缩放倍率（0.6 ~ 2.0，默认 1.0） */
  fontScale: number;
  /** 底部边距百分比（3 ~ 35，默认 7） */
  bottomPct: number;
  /** 字体颜色（十六进制） */
  color: string;
  /** 描边粗细档位：0 无 / 1 细 / 2 中 / 3 粗 */
  outline: number;
  /** 背景底框不透明度：0 无 / 0.35 轻 / 0.6 中 / 0.82 深 */
  bgOpacity: number;
  /** 字幕整体不透明度：0.6 ~ 1.0 */
  opacity: number;
  /** 是否加粗 */
  bold: boolean;
  /** ASS 渲染方式：styled=清晰文本（自定义样式全生效、100%中文字体），native=JASSUB 原生特效 */
  assMode: SubtitleAssMode;
}

export const SUBTITLE_COLOR_PRESETS: Array<{ value: string; label: string }> = [
  { value: "#FFFFFF", label: "纯白" },
  { value: "#FFE066", label: "暖黄" },
  { value: "#7CE8FF", label: "柔青" },
  { value: "#A7F3A0", label: "淡绿" },
  { value: "#FFB8D0", label: "浅粉" },
  { value: "#D8DCE6", label: "浅灰" },
];

export const DEFAULT_SUBTITLE_STYLE: SubtitleStyle = {
  fontScale: 1,
  bottomPct: 7,
  color: "#FFFFFF",
  outline: 2,
  bgOpacity: 0,
  opacity: 1,
  bold: false,
  assMode: "styled",
};

const LS_SUB_STYLE_KEY = "fntv:player-sub-style-v1";

function clamp(v: number, lo: number, hi: number): number {
  return Math.max(lo, Math.min(hi, v));
}

export function normalizeSubtitleStyle(partial?: Partial<SubtitleStyle>): SubtitleStyle {
  const s = partial ?? {};
  const fontScale = Number.isFinite(s.fontScale)
    ? Math.round(clamp(Number(s.fontScale), 0.6, 2.0) * 100) / 100
    : DEFAULT_SUBTITLE_STYLE.fontScale;
  const bottomPct = Number.isFinite(s.bottomPct)
    ? Math.round(clamp(Number(s.bottomPct), 3, 35))
    : DEFAULT_SUBTITLE_STYLE.bottomPct;
  const color =
    typeof s.color === "string" && /^#[0-9a-f]{6}$/i.test(s.color.trim())
      ? s.color.trim().toUpperCase()
      : DEFAULT_SUBTITLE_STYLE.color;
  const outline = Number.isFinite(s.outline)
    ? Math.round(clamp(Number(s.outline), 0, 3))
    : DEFAULT_SUBTITLE_STYLE.outline;
  const bgOpacity = Number.isFinite(s.bgOpacity)
    ? Math.round(clamp(Number(s.bgOpacity), 0, 0.9) * 100) / 100
    : DEFAULT_SUBTITLE_STYLE.bgOpacity;
  const opacity = Number.isFinite(s.opacity)
    ? Math.round(clamp(Number(s.opacity), 0.4, 1) * 100) / 100
    : DEFAULT_SUBTITLE_STYLE.opacity;
  const bold = typeof s.bold === "boolean" ? s.bold : DEFAULT_SUBTITLE_STYLE.bold;
  const assMode: SubtitleAssMode = s.assMode === "native" ? "native" : "styled";
  return { fontScale, bottomPct, color, outline, bgOpacity, opacity, bold, assMode };
}

export function loadSubtitleStyle(): SubtitleStyle {
  const baseScale = readPrefNum(PLAYER_PREF_KEYS.subScale, DEFAULT_SUBTITLE_STYLE.fontScale, 0.6, 2.0);
  const baseBottom = readPrefNum(PLAYER_PREF_KEYS.subBottom, DEFAULT_SUBTITLE_STYLE.bottomPct, 3, 35);
  try {
    const raw = localStorage.getItem(LS_SUB_STYLE_KEY);
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<SubtitleStyle>;
      return normalizeSubtitleStyle({
        ...parsed,
        // 兼容设置页独立调整过的 subScale / subBottom
        fontScale: baseScale,
        bottomPct: baseBottom,
      });
    }
  } catch {
    /* ignore */
  }
  return normalizeSubtitleStyle({ fontScale: baseScale, bottomPct: baseBottom });
}

export function saveSubtitleStyle(style: SubtitleStyle): void {
  const clean = normalizeSubtitleStyle(style);
  writePref(PLAYER_PREF_KEYS.subScale, String(clean.fontScale));
  writePref(PLAYER_PREF_KEYS.subBottom, String(clean.bottomPct));
  try {
    localStorage.setItem(LS_SUB_STYLE_KEY, JSON.stringify(clean));
  } catch {
    /* ignore */
  }
}

export function buildSubtitleTextShadow(outline: number): string {
  switch (outline) {
    case 0:
      return "none";
    case 1:
      return "0 1px 2px rgba(0, 0, 0, 0.88), 0 0 3px rgba(0, 0, 0, 0.72)";
    case 3:
      return [
        "0 2px 3px rgba(0, 0, 0, 0.96)",
        "0 0 8px rgba(0, 0, 0, 0.9)",
        "1.5px 0 2px rgba(0, 0, 0, 0.95)",
        "-1.5px 0 2px rgba(0, 0, 0, 0.95)",
        "0 1.5px 2px rgba(0, 0, 0, 0.95)",
        "0 -1.5px 2px rgba(0, 0, 0, 0.95)",
      ].join(", ");
    default:
      return [
        "0 1px 2px rgba(0, 0, 0, 0.92)",
        "0 0 6px rgba(0, 0, 0, 0.78)",
        "1px 0 2px rgba(0, 0, 0, 0.85)",
        "-1px 0 2px rgba(0, 0, 0, 0.85)",
      ].join(", ");
  }
}
