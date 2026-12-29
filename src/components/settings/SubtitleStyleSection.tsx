import { useCallback, useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { RotateCcw } from "../icons";
import { SetSelect } from "./SetSelect";

export type SecondarySubtitleLayout = "top" | "bottom" | "bottom_above";
export type SecondarySubtitleGap = "compact" | "normal" | "wide";

export interface SubtitleStyleConfig {
  schemaVersion: number;
  scale: number;
  pos: number;
  secondaryPos: number;
  secondaryLayout: SecondarySubtitleLayout;
  secondaryScale: number;
  secondaryGap: SecondarySubtitleGap;
  color: string;
  opacity: number;
  borderSize: number;
  shadowOffset: number;
  bgOpacity: number;
  bold: boolean;
  font: string;
  assOverride: "scale" | "no" | "force" | "strip" | "yes";
  useMargins: boolean;
  assForceMargins: boolean;
  stretchImageSubs: boolean;
  pgsNativeSharp: boolean;
}

const DEFAULT_CONFIG: SubtitleStyleConfig = {
  schemaVersion: 2,
  scale: 1.0,
  pos: 100,
  secondaryPos: 0,
  secondaryLayout: "top",
  secondaryScale: 0.85,
  secondaryGap: "normal",
  color: "#FFFFFF",
  opacity: 1.0,
  borderSize: 2.6,
  shadowOffset: 1.5,
  bgOpacity: 0.0,
  bold: false,
  font: "",
  assOverride: "scale",
  useMargins: true,
  assForceMargins: true,
  stretchImageSubs: true,
  pgsNativeSharp: true,
};

const SECONDARY_LAYOUT_OPTIONS: ReadonlyArray<{ value: SecondarySubtitleLayout; label: string }> = [
  { value: "top", label: "上下分置" },
  { value: "bottom", label: "底部对照（主上次下）" },
  { value: "bottom_above", label: "底部对照（次上主下）" },
];

const SECONDARY_GAP_OPTIONS: ReadonlyArray<{ value: SecondarySubtitleGap; label: string }> = [
  { value: "compact", label: "紧凑" },
  { value: "normal", label: "标准" },
  { value: "wide", label: "宽松" },
];

const SECONDARY_SCALE_PRESETS = [
  { value: 0.75, label: "75%" },
  { value: 0.85, label: "85%" },
  { value: 1.0, label: "100%" },
];

const COLOR_PRESETS = [
  { value: "#FFFFFF", label: "纯白" },
  { value: "#FFF3D6", label: "暖白" },
  { value: "#FFD54F", label: "金黄" },
  { value: "#FFF59D", label: "浅黄" },
  { value: "#80DEEA", label: "天青" },
  { value: "#F48FB1", label: "淡粉" },
  { value: "#A5D6A7", label: "薄荷绿" },
];

const ASS_MODE_OPTIONS = [
  { value: "scale", label: "智能缩放" },
  { value: "no", label: "原样特效" },
  { value: "force", label: "强制自定义" },
  { value: "strip", label: "纯文本剥离" },
] as const;

const FONT_OPTIONS = [
  { value: "", label: "默认字体（思源黑体）" },
  { value: "Microsoft YaHei", label: "微软雅黑" },
  { value: "Noto Sans CJK SC", label: "Noto Sans CJK SC" },
  { value: "SimHei", label: "黑体" },
  { value: "KaiTi", label: "楷体" },
  { value: "SimSun", label: "宋体" },
  { value: "FangSong", label: "仿宋" },
];

const BORDER_PRESETS = [
  { value: 0.0, label: "无" },
  { value: 1.5, label: "细" },
  { value: 2.6, label: "标准" },
  { value: 3.5, label: "较粗" },
  { value: 4.5, label: "粗" },
];

const SHADOW_PRESETS = [
  { value: 0.0, label: "无" },
  { value: 1.0, label: "轻" },
  { value: 1.5, label: "标准" },
  { value: 2.5, label: "重" },
];

const BG_PRESETS = [
  { value: 0.0, label: "无" },
  { value: 0.35, label: "轻" },
  { value: 0.6, label: "中" },
  { value: 0.82, label: "深" },
];

const OPACITY_PRESETS = [
  { value: 0.6, label: "60%" },
  { value: 0.7, label: "70%" },
  { value: 0.8, label: "80%" },
  { value: 0.9, label: "90%" },
  { value: 1.0, label: "100%" },
];

function nearestValue(options: ReadonlyArray<{ value: number }>, cur: number): number {
  let best = options[0].value;
  let minDiff = Infinity;
  for (const opt of options) {
    const d = Math.abs(opt.value - cur);
    if (d < minDiff) {
      minDiff = d;
      best = opt.value;
    }
  }
  return best;
}

function hexToRgba(hex: string, alpha: number): string {
  const clean = hex.replace("#", "");
  if (clean.length !== 6) return `rgba(255, 255, 255, ${alpha})`;
  const r = parseInt(clean.slice(0, 2), 16);
  const g = parseInt(clean.slice(2, 4), 16);
  const b = parseInt(clean.slice(4, 6), 16);
  return `rgba(${r}, ${g}, ${b}, ${alpha})`;
}

export function SubtitleStyleSection() {
  const [cfg, setCfg] = useState<SubtitleStyleConfig>(DEFAULT_CONFIG);
  const [status, setStatus] = useState<{ tone: "ok" | "err"; text: string } | null>(null);
  const saveTimerRef = useRef<number | null>(null);
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    invoke<SubtitleStyleConfig>("subtitle_settings_get")
      .then((res) => {
        if (mountedRef.current && res) {
          setCfg({ ...DEFAULT_CONFIG, ...res });
        }
      })
      .catch(() => {});
    return () => {
      mountedRef.current = false;
      if (saveTimerRef.current !== null) {
        window.clearTimeout(saveTimerRef.current);
      }
    };
  }, []);

  const persist = useCallback((next: SubtitleStyleConfig, immediate: boolean) => {
    const run = () => {
      invoke<{ config: SubtitleStyleConfig; applied: boolean }>("subtitle_settings_set", {
        config: next,
      })
        .then((res) => {
          if (!mountedRef.current) return;
          if (res?.config) setCfg(res.config);
          setStatus({
            tone: "ok",
            text: res?.applied ? "已保存并实时同步到播放器" : "已保存为播放器默认字幕配置",
          });
        })
        .catch((err) => {
          if (mountedRef.current) {
            setStatus({ tone: "err", text: String(err) });
          }
        });
    };
    if (saveTimerRef.current !== null) {
      window.clearTimeout(saveTimerRef.current);
      saveTimerRef.current = null;
    }
    if (immediate) {
      run();
    } else {
      saveTimerRef.current = window.setTimeout(run, 140);
    }
  }, []);

  const update = (patch: Partial<SubtitleStyleConfig>, immediate = true) => {
    setCfg((prev) => {
      const next = { ...prev, ...patch };
      persist(next, immediate);
      return next;
    });
  };

  const resetAll = () => {
    if (saveTimerRef.current !== null) {
      window.clearTimeout(saveTimerRef.current);
      saveTimerRef.current = null;
    }
    invoke<{ config: SubtitleStyleConfig; applied: boolean }>("subtitle_settings_reset")
      .then((res) => {
        if (!mountedRef.current) return;
        setCfg(res?.config ?? DEFAULT_CONFIG);
        setStatus({
          tone: "ok",
          text: res?.applied ? "已恢复默认并同步到播放器" : "已恢复默认字幕设置",
        });
      })
      .catch((err) => {
        if (mountedRef.current) {
          setStatus({ tone: "err", text: String(err) });
        }
      });
  };

  // 50%~250% 线性放大，250%~500% 在预览小窗内柔和收敛避免撑破布局（实际播放器按真实百分比渲染）
  const previewFontSize = Math.round(
    cfg.scale <= 2.5 ? 15 * cfg.scale : 37.5 + (cfg.scale - 2.5) * 5.5,
  );
  const clampedMainFont = Math.max(12, Math.min(48, previewFontSize));
  const clampedSecFont = Math.max(12, Math.min(36, Math.round(clampedMainFont * cfg.secondaryScale)));
  const useBlackBars = cfg.useMargins || cfg.assForceMargins || cfg.stretchImageSubs;
  const previewBottomPct = useBlackBars
    ? Math.max(2, Math.min(76, 100 - cfg.pos + 2))
    : Math.max(18, Math.min(76, 100 - cfg.pos + 18));
  const previewTopPct = useBlackBars
    ? Math.max(3, Math.min(62, cfg.secondaryPos + 3))
    : Math.max(19, Math.min(62, cfg.secondaryPos + 19));
  const outlinePx = Math.max(0, Math.min(3, cfg.borderSize * 0.6));
  const shadowPx = Math.max(0, Math.min(4, cfg.shadowOffset * 1.1));
  const previewTextShadow =
    cfg.bgOpacity > 0.01
      ? shadowPx > 0
        ? `0 ${shadowPx.toFixed(1)}px ${(shadowPx * 1.5).toFixed(1)}px rgba(0, 0, 0, 0.65)`
        : "none"
      : [
          outlinePx > 0
            ? `${outlinePx}px 0 0 rgba(0,0,0,0.92), -${outlinePx}px 0 0 rgba(0,0,0,0.92), 0 ${outlinePx}px 0 rgba(0,0,0,0.92), 0 -${outlinePx}px 0 rgba(0,0,0,0.92)`
            : "",
          shadowPx > 0 ? `0 ${shadowPx.toFixed(1)}px ${(shadowPx * 1.8).toFixed(1)}px rgba(0,0,0,0.85)` : "",
        ]
          .filter(Boolean)
          .join(", ") || "none";

  const activeBorder = nearestValue(BORDER_PRESETS, cfg.borderSize);
  const activeShadow = nearestValue(SHADOW_PRESETS, cfg.shadowOffset);
  const activeBg = nearestValue(BG_PRESETS, cfg.bgOpacity);
  const activeOpacity = nearestValue(OPACITY_PRESETS, cfg.opacity);
  const activeSecScale = nearestValue(SECONDARY_SCALE_PRESETS, cfg.secondaryScale);
  const isBottomBilingual = cfg.secondaryLayout === "bottom" || cfg.secondaryLayout === "bottom_above";

  const mainLineStyle = {
    fontSize: `${clampedMainFont}px`,
    color: hexToRgba(cfg.color, cfg.opacity),
    fontWeight: cfg.bold ? 700 : 500,
    fontFamily: cfg.font || undefined,
    textShadow: previewTextShadow,
    backgroundColor: cfg.bgOpacity > 0.01 ? `rgba(0, 0, 0, ${cfg.bgOpacity})` : "transparent",
    padding: cfg.bgOpacity > 0.01 ? "2px 10px" : "0 4px",
  };
  const secLineStyle = {
    fontSize: `${clampedSecFont}px`,
    fontFamily: cfg.font || undefined,
    textShadow: previewTextShadow,
  };

  return (
    <div className="sub-ctl-block">
      <div className="sub-ctl-head">
        <span className="set-sec sub-ctl-title">MPV 字幕调节</span>
        <button type="button" className="sub-reset-btn" onClick={resetAll}>
          <RotateCcw size={13} />
          <span>恢复默认</span>
        </button>
      </div>

      {/* 2.39:1 宽银幕黑边实时效果预览舞台 */}
      <div className="sub-preview-stage" aria-label="字幕实时效果预览">
        <div className="sub-preview-cinema" aria-hidden="true" />
        {!isBottomBilingual ? (
          <>
            <span
              className="sub-preview-secondary"
              style={{
                ...secLineStyle,
                top: `${previewTopPct}%`,
              }}
            >
              My advance team has secured the city.
            </span>
            <span
              className="sub-preview-main"
              style={{
                ...mainLineStyle,
                bottom: `${previewBottomPct}%`,
              }}
            >
              我的先遣部队已完成布防
            </span>
          </>
        ) : (
          <div
            className="sub-preview-bilingual"
            style={{
              bottom: `${previewBottomPct}%`,
              gap: cfg.secondaryGap === "compact" ? "0px" : cfg.secondaryGap === "wide" ? "7px" : "3px",
            }}
          >
            {cfg.secondaryLayout === "bottom_above" && (
              <span className="sub-preview-bilingual-sec" style={secLineStyle}>
                My advance team has secured the city.
              </span>
            )}
            <span className="sub-preview-bilingual-main" style={mainLineStyle}>
              我的先遣部队已完成布防
            </span>
            {cfg.secondaryLayout === "bottom" && (
              <span className="sub-preview-bilingual-sec" style={secLineStyle}>
                My advance team has secured the city.
              </span>
            )}
          </div>
        )}
      </div>

      <div className="set-group">
        {/* 字号缩放 */}
        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">字号缩放</span>
          </div>
          <div className="sub-ctl-slider-wrap">
            <input
              type="range"
              className="sub-ctl-range"
              min={0.5}
              max={5}
              step={0.05}
              value={cfg.scale}
              aria-label="字幕字号缩放"
              onChange={(e) => update({ scale: Number(e.target.value) }, false)}
            />
            <span className="sub-ctl-val">{Math.round(cfg.scale * 100)}%</span>
          </div>
        </div>

        {/* 主字幕垂直位置 */}
        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">主字幕垂直位置</span>
          </div>
          <div className="sub-ctl-slider-wrap">
            <input
              type="range"
              className="sub-ctl-range"
              min={0}
              max={100}
              step={1}
              value={cfg.pos}
              aria-label="主字幕垂直位置"
              onChange={(e) => update({ pos: Number(e.target.value) }, false)}
            />
            <span className="sub-ctl-val">{cfg.pos}</span>
          </div>
        </div>

        {/* 双语字幕布局 */}
        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">双语字幕布局</span>
          </div>
          <div className="sub-ctl-seg" role="radiogroup" aria-label="双语字幕布局">
            {SECONDARY_LAYOUT_OPTIONS.map((opt) => (
              <button
                key={opt.value}
                type="button"
                className={`sub-ctl-seg-btn${cfg.secondaryLayout === opt.value ? " on" : ""}`}
                aria-pressed={cfg.secondaryLayout === opt.value}
                onClick={() => update({ secondaryLayout: opt.value })}
              >
                {opt.label}
              </button>
            ))}
          </div>
        </div>

        {/* 底部双语行距（仅在底部对照布局时展示） */}
        {isBottomBilingual && (
          <div className="set-row">
            <div className="sub-ctl-label-col">
              <span className="sub-ctl-name">双语行距</span>
            </div>
            <div className="sub-ctl-seg" role="radiogroup" aria-label="双语行距">
              {SECONDARY_GAP_OPTIONS.map((opt) => (
                <button
                  key={opt.value}
                  type="button"
                  className={`sub-ctl-seg-btn${cfg.secondaryGap === opt.value ? " on" : ""}`}
                  aria-pressed={cfg.secondaryGap === opt.value}
                  onClick={() => update({ secondaryGap: opt.value })}
                >
                  {opt.label}
                </button>
              ))}
            </div>
          </div>
        )}

        {/* 次字幕大小比例 */}
        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">次字幕大小比例</span>
          </div>
          <div className="sub-ctl-seg" role="radiogroup" aria-label="次字幕大小比例">
            {SECONDARY_SCALE_PRESETS.map((opt) => (
              <button
                key={opt.value}
                type="button"
                className={`sub-ctl-seg-btn${activeSecScale === opt.value ? " on" : ""}`}
                aria-pressed={activeSecScale === opt.value}
                onClick={() => update({ secondaryScale: opt.value })}
              >
                {opt.label}
              </button>
            ))}
          </div>
        </div>

        {/* 次字幕顶部位置（仅在上下分置布局时展示） */}
        {!isBottomBilingual && (
          <div className="set-row">
            <div className="sub-ctl-label-col">
              <span className="sub-ctl-name">次字幕顶部位置</span>
            </div>
            <div className="sub-ctl-slider-wrap">
              <input
                type="range"
                className="sub-ctl-range"
                min={0}
                max={40}
                step={1}
                value={Math.min(40, cfg.secondaryPos)}
                aria-label="次字幕顶部位置"
                onChange={(e) => update({ secondaryPos: Number(e.target.value) }, false)}
              />
              <span className="sub-ctl-val">{cfg.secondaryPos}</span>
            </div>
          </div>
        )}

        {/* ASS 渲染模式 */}
        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">ASS 渲染模式</span>
          </div>
          <div className="sub-ctl-seg" role="radiogroup" aria-label="ASS 渲染模式">
            {ASS_MODE_OPTIONS.map((opt) => (
              <button
                key={opt.value}
                type="button"
                className={`sub-ctl-seg-btn${cfg.assOverride === opt.value ? " on" : ""}`}
                aria-pressed={cfg.assOverride === opt.value}
                onClick={() => update({ assOverride: opt.value })}
              >
                {opt.label}
              </button>
            ))}
          </div>
        </div>

        {/* 文字颜色 */}
        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">文字颜色</span>
          </div>
          <div className="sub-ctl-colors">
            {COLOR_PRESETS.map((c) => (
              <button
                key={c.value}
                type="button"
                title={c.label}
                aria-label={c.label}
                aria-pressed={cfg.color === c.value}
                className={`sub-ctl-swatch${cfg.color === c.value ? " on" : ""}`}
                style={{ backgroundColor: c.value }}
                onClick={() => update({ color: c.value })}
              />
            ))}
          </div>
        </div>

        {/* 不透明度 */}
        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">文字不透明度</span>
          </div>
          <div className="sub-ctl-seg">
            {OPACITY_PRESETS.map((opt) => (
              <button
                key={opt.value}
                type="button"
                className={`sub-ctl-seg-btn${activeOpacity === opt.value ? " on" : ""}`}
                aria-pressed={activeOpacity === opt.value}
                onClick={() => update({ opacity: opt.value })}
              >
                {opt.label}
              </button>
            ))}
          </div>
        </div>

        {/* 描边粗细 */}
        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">描边粗细</span>
          </div>
          <div className="sub-ctl-seg">
            {BORDER_PRESETS.map((opt) => (
              <button
                key={opt.value}
                type="button"
                className={`sub-ctl-seg-btn${activeBorder === opt.value ? " on" : ""}`}
                aria-pressed={activeBorder === opt.value}
                onClick={() => update({ borderSize: opt.value })}
              >
                {opt.label}
              </button>
            ))}
          </div>
        </div>

        {/* 阴影深度 */}
        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">阴影深度</span>
          </div>
          <div className="sub-ctl-seg">
            {SHADOW_PRESETS.map((opt) => (
              <button
                key={opt.value}
                type="button"
                className={`sub-ctl-seg-btn${activeShadow === opt.value ? " on" : ""}`}
                aria-pressed={activeShadow === opt.value}
                onClick={() => update({ shadowOffset: opt.value })}
              >
                {opt.label}
              </button>
            ))}
          </div>
        </div>

        {/* 背景底框 */}
        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">背景底框</span>
          </div>
          <div className="sub-ctl-seg">
            {BG_PRESETS.map((opt) => (
              <button
                key={opt.value}
                type="button"
                className={`sub-ctl-seg-btn${activeBg === opt.value ? " on" : ""}`}
                aria-pressed={activeBg === opt.value}
                onClick={() => update({ bgOpacity: opt.value })}
              >
                {opt.label}
              </button>
            ))}
          </div>
        </div>

        {/* 字体与加粗 */}
        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">字幕字体</span>
          </div>
          <SetSelect
            value={cfg.font}
            options={FONT_OPTIONS}
            label="字幕字体"
            onChange={(val) => update({ font: val })}
          />
        </div>

        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">字体加粗</span>
          </div>
          <button
            type="button"
            className={`set-sw${cfg.bold ? " on" : ""}`}
            aria-pressed={cfg.bold}
            aria-label="字体加粗"
            onClick={() => update({ bold: !cfg.bold })}
          />
        </div>

        {/* 黑边输出开关 */}
        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">SRT 字幕输出到黑边</span>
          </div>
          <button
            type="button"
            className={`set-sw${cfg.useMargins ? " on" : ""}`}
            aria-pressed={cfg.useMargins}
            aria-label="SRT 字幕输出到黑边"
            onClick={() => update({ useMargins: !cfg.useMargins })}
          />
        </div>

        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">ASS 字幕输出到黑边</span>
          </div>
          <button
            type="button"
            className={`set-sw${cfg.assForceMargins ? " on" : ""}`}
            aria-pressed={cfg.assForceMargins}
            aria-label="ASS 字幕输出到黑边"
            onClick={() => update({ assForceMargins: !cfg.assForceMargins })}
          />
        </div>

        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">PGS 图形字幕输出到黑边</span>
          </div>
          <button
            type="button"
            className={`set-sw${cfg.stretchImageSubs ? " on" : ""}`}
            aria-pressed={cfg.stretchImageSubs}
            aria-label="PGS 图形字幕输出到黑边"
            onClick={() => update({ stretchImageSubs: !cfg.stretchImageSubs })}
          />
        </div>

        <div className="set-row">
          <div className="sub-ctl-label-col">
            <span className="sub-ctl-name">PGS 4K 原像素锐利</span>
          </div>
          <button
            type="button"
            className={`set-sw${cfg.pgsNativeSharp ? " on" : ""}`}
            aria-pressed={cfg.pgsNativeSharp}
            aria-label="PGS 4K 原像素锐利"
            onClick={() => update({ pgsNativeSharp: !cfg.pgsNativeSharp })}
          />
        </div>
      </div>

      {status && <div className={`src-alert ${status.tone}`}>{status.text}</div>}
    </div>
  );
}
