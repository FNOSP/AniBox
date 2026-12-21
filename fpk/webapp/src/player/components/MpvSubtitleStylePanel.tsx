// player/components/MpvSubtitleStylePanel.tsx —— 播放器同屏字幕样式与时间偏移直控面板。
// 对齐 MpvDanmakuStylePanel 交互体系：一屏直调字号、底距、延迟、颜色、描边、背景底框、透明度、加粗与 ASS 渲染方式，
// 点击实时生效并持久化，窗口尺寸恒定零跳动。

import { memo } from "react";
import {
  SUBTITLE_COLOR_PRESETS,
  type SubtitleAssMode,
  type SubtitleStyle,
} from "../subtitles/subtitleStyle";

export interface MpvSubtitleStylePanelProps {
  style: SubtitleStyle;
  offsetSec: number;
  burnInActive: boolean;
  onPatchStyle: (patch: Partial<SubtitleStyle>) => void;
  onResetStyle: () => void;
  onStepOffset: (delta: number | null) => void;
  onPickLocalSub: () => void;
  onPinMenu: () => void;
  onToast: (msg: string) => void;
}

const SCALE_PRESETS = [
  { value: 0.8, label: "小" },
  { value: 1.0, label: "标准" },
  { value: 1.25, label: "大" },
  { value: 1.5, label: "较大" },
  { value: 1.8, label: "特大" },
];

const OUTLINE_PRESETS = [
  { value: 0, label: "无" },
  { value: 1, label: "细" },
  { value: 2, label: "中" },
  { value: 3, label: "粗" },
];

const BG_PRESETS = [
  { value: 0, label: "无" },
  { value: 0.35, label: "轻" },
  { value: 0.6, label: "中" },
  { value: 0.82, label: "深" },
];

const OPACITY_PRESETS = [
  { value: 0.6, label: "60%" },
  { value: 0.8, label: "80%" },
  { value: 0.9, label: "90%" },
  { value: 1.0, label: "100%" },
];

const ASS_MODE_PRESETS: Array<{ value: SubtitleAssMode; label: string }> = [
  { value: "styled", label: "自定义样式" },
  { value: "native", label: "ASS 特效" },
];

function nearestIndex(values: number[], cur: number): number {
  let bestIdx = 0;
  let bestDiff = Infinity;
  for (let i = 0; i < values.length; i++) {
    const d = Math.abs(values[i] - cur);
    if (d < bestDiff) {
      bestDiff = d;
      bestIdx = i;
    }
  }
  return bestIdx;
}

export const MpvSubtitleStylePanel = memo(function MpvSubtitleStylePanel({
  style,
  offsetSec,
  burnInActive,
  onPatchStyle,
  onResetStyle,
  onStepOffset,
  onPickLocalSub,
  onPinMenu,
  onToast,
}: MpvSubtitleStylePanelProps) {
  const patch = (p: Partial<SubtitleStyle>) => {
    onPinMenu();
    onPatchStyle(p);
  };

  const scaleIdx = nearestIndex(
    SCALE_PRESETS.map((x) => x.value),
    style.fontScale,
  );
  const outlineIdx = nearestIndex(
    OUTLINE_PRESETS.map((x) => x.value),
    style.outline,
  );
  const bgIdx = nearestIndex(
    BG_PRESETS.map((x) => x.value),
    style.bgOpacity,
  );
  const opacityIdx = nearestIndex(
    OPACITY_PRESETS.map((x) => x.value),
    style.opacity,
  );

  const offsetText =
    Math.abs(offsetSec) < 0.05
      ? "0.0s"
      : offsetSec > 0
        ? `+${offsetSec.toFixed(1)}s 延后`
        : `${offsetSec.toFixed(1)}s 提前`;

  return (
    <div className="mpv-dm-style-panel mpv-sub-style-panel">
      {burnInActive && (
        <div className="mpv-sub-burnin-tip">当前为转码烧录字幕，样式调整仅对前端渲染字幕生效</div>
      )}

      <div className="mpv-dm-style-group">
        <div className="mpv-dm-style-head">
          <span className="mpv-dm-style-label">字号</span>
          <div className="mpv-sub-stepper">
            <button
              type="button"
              className="mpv-sub-step-btn"
              onClick={() => patch({ fontScale: Math.max(0.6, Math.round((style.fontScale - 0.05) * 100) / 100) })}
            >
              -
            </button>
            <span className="mpv-dm-style-val">{Math.round(style.fontScale * 100)}%</span>
            <button
              type="button"
              className="mpv-sub-step-btn"
              onClick={() => patch({ fontScale: Math.min(2.0, Math.round((style.fontScale + 0.05) * 100) / 100) })}
            >
              +
            </button>
          </div>
        </div>
        <div className="mpv-dm-seg">
          {SCALE_PRESETS.map((opt, idx) => (
            <button
              key={opt.value}
              type="button"
              className={`mpv-dm-seg-btn${scaleIdx === idx ? " is-active" : ""}`}
              onClick={() => patch({ fontScale: opt.value })}
            >
              {opt.label}
            </button>
          ))}
        </div>
      </div>

      <div className="mpv-dm-style-group">
        <div className="mpv-dm-style-head">
          <span className="mpv-dm-style-label">底部位置</span>
          <span className="mpv-dm-style-val">{style.bottomPct}%</span>
        </div>
        <div className="mpv-sub-range-wrap">
          <input
            type="range"
            className="mpv-sub-range"
            min={3}
            max={35}
            step={1}
            value={style.bottomPct}
            aria-label="字幕底部位置"
            onChange={(e) => patch({ bottomPct: Number(e.target.value) })}
          />
        </div>
      </div>

      <div className="mpv-dm-style-group">
        <div className="mpv-dm-style-head">
          <span className="mpv-dm-style-label">时间偏移</span>
          <span className="mpv-dm-style-val">{offsetText}</span>
        </div>
        <div className="mpv-dm-seg">
          {[
            { d: -1, label: "-1s" },
            { d: -0.5, label: "-0.5s" },
            { d: -0.1, label: "-0.1s" },
            { d: null, label: "归零" },
            { d: 0.1, label: "+0.1s" },
            { d: 0.5, label: "+0.5s" },
            { d: 1, label: "+1s" },
          ].map((opt) => (
            <button
              key={opt.label}
              type="button"
              className={`mpv-dm-seg-btn${opt.d === null && Math.abs(offsetSec) < 0.05 ? " is-active" : ""}`}
              onClick={() => {
                onPinMenu();
                onStepOffset(opt.d);
              }}
            >
              {opt.label}
            </button>
          ))}
        </div>
      </div>

      <div className="mpv-dm-style-group">
        <div className="mpv-dm-style-head">
          <span className="mpv-dm-style-label">文字颜色</span>
          <span className="mpv-dm-style-val">
            {SUBTITLE_COLOR_PRESETS.find((c) => c.value === style.color)?.label ?? style.color}
          </span>
        </div>
        <div className="mpv-sub-color-row">
          {SUBTITLE_COLOR_PRESETS.map((c) => (
            <button
              key={c.value}
              type="button"
              title={c.label}
              aria-label={c.label}
              className={`mpv-sub-color-dot${style.color === c.value ? " is-active" : ""}`}
              style={{ backgroundColor: c.value }}
              onClick={() => patch({ color: c.value })}
            />
          ))}
        </div>
      </div>

      <div className="mpv-dm-style-row-2col">
        <div className="mpv-dm-style-group">
          <div className="mpv-dm-style-head">
            <span className="mpv-dm-style-label">描边</span>
          </div>
          <div className="mpv-dm-seg">
            {OUTLINE_PRESETS.map((opt, idx) => (
              <button
                key={opt.value}
                type="button"
                className={`mpv-dm-seg-btn${outlineIdx === idx ? " is-active" : ""}`}
                onClick={() => patch({ outline: opt.value })}
              >
                {opt.label}
              </button>
            ))}
          </div>
        </div>

        <div className="mpv-dm-style-group">
          <div className="mpv-dm-style-head">
            <span className="mpv-dm-style-label">背景底框</span>
          </div>
          <div className="mpv-dm-seg">
            {BG_PRESETS.map((opt, idx) => (
              <button
                key={opt.value}
                type="button"
                className={`mpv-dm-seg-btn${bgIdx === idx ? " is-active" : ""}`}
                onClick={() => patch({ bgOpacity: opt.value })}
              >
                {opt.label}
              </button>
            ))}
          </div>
        </div>
      </div>

      <div className="mpv-dm-style-group">
        <div className="mpv-dm-style-head">
          <span className="mpv-dm-style-label">不透明度</span>
          <span className="mpv-dm-style-val">{Math.round(style.opacity * 100)}%</span>
        </div>
        <div className="mpv-dm-seg">
          {OPACITY_PRESETS.map((opt, idx) => (
            <button
              key={opt.value}
              type="button"
              className={`mpv-dm-seg-btn${opacityIdx === idx ? " is-active" : ""}`}
              onClick={() => patch({ opacity: opt.value })}
            >
              {opt.label}
            </button>
          ))}
        </div>
      </div>

      <div className="mpv-dm-toggle-row">
        <button
          type="button"
          className={`mpv-dm-chip${style.bold ? " is-active" : ""}`}
          onClick={() => patch({ bold: !style.bold })}
        >
          <span>粗体</span>
          <span className="mpv-dm-chip-state">{style.bold ? "开" : "关"}</span>
        </button>
        <div className="mpv-dm-seg">
          {ASS_MODE_PRESETS.map((opt) => (
            <button
              key={opt.value}
              type="button"
              className={`mpv-dm-seg-btn${style.assMode === opt.value ? " is-active" : ""}`}
              onClick={() => patch({ assMode: opt.value })}
            >
              {opt.label}
            </button>
          ))}
        </div>
      </div>

      <div className="mpv-menu-sep" />

      <div className="mpv-dm-foot-actions">
        <button
          type="button"
          className="mpv-menu-row"
          onClick={() => {
            onPinMenu();
            onPickLocalSub();
          }}
        >
          <span className="mpv-menu-label">加载本地字幕文件…</span>
        </button>
        <button
          type="button"
          className="mpv-menu-row"
          onClick={() => {
            onPinMenu();
            onResetStyle();
            onToast("字幕样式已恢复默认");
          }}
        >
          <span className="mpv-menu-label">恢复默认样式</span>
        </button>
      </div>
    </div>
  );
});
