// player/components/MpvDanmakuStylePanel.tsx —— 播放器同屏弹幕样式直控面板。
// 告别三级嵌套子菜单导致的弹窗骤缩：字号、透明度、显示范围、速度、描边、阴影与开关一屏直选，
// 窗口尺寸恒定零跳动，点击即实时生效并持久化。

import { memo } from "react";
import { DEFAULT_DANMAKU_STYLE, type DanmakuStyle } from "../danmaku/DanmakuEngine";
import type { DanmakuController } from "../danmaku/DanmakuLayer";
import type { OpenMenuState } from "../hooks/useHoverMenu";
import { MpvIcon } from "../icons/mpvIcons";

export interface MpvDanmakuStylePanelProps {
  ctrl: DanmakuController | null;
  onPushSubmenu: (kind: OpenMenuState["kind"], arg?: string) => void;
  onPinMenu: () => void;
  onToast: (msg: string) => void;
}

const FONT_PRESETS = [
  { px: 18, label: "18" },
  { px: 22, label: "22" },
  { px: 26, label: "26" },
  { px: 30, label: "30" },
  { px: 34, label: "34" },
  { px: 38, label: "38" },
  { px: 44, label: "44" },
  { px: 50, label: "50" },
];

const OPACITY_PRESETS = [
  { value: 0.4, label: "40%" },
  { value: 0.7, label: "70%" },
  { value: 0.9, label: "90%" },
  { value: 1.0, label: "100%" },
];

const AREA_PRESETS = [
  { value: 0.25, label: "1/4" },
  { value: 0.5, label: "半屏" },
  { value: 0.85, label: "3/4" },
  { value: 1.0, label: "全屏" },
];

const SPEED_PRESETS = [
  { value: 6, label: "快" },
  { value: 8, label: "标准" },
  { value: 12, label: "慢" },
  { value: 16, label: "极慢" },
];

const OUTLINE_PRESETS = [
  { value: 0, label: "无" },
  { value: 1.0, label: "细" },
  { value: 1.5, label: "中" },
  { value: 2.0, label: "粗" },
];

const SHADOW_PRESETS = [
  { value: 0, label: "无" },
  { value: 1, label: "柔" },
  { value: 2, label: "强" },
];

function fontPxFromScale(scale: number): number {
  return Math.round((scale / DEFAULT_DANMAKU_STYLE.fontScale) * 30);
}

function scaleFromFontPx(px: number): number {
  return Number((DEFAULT_DANMAKU_STYLE.fontScale * (px / 30)).toFixed(4));
}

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

export const MpvDanmakuStylePanel = memo(function MpvDanmakuStylePanel({
  ctrl,
  onPushSubmenu,
  onPinMenu,
  onToast,
}: MpvDanmakuStylePanelProps) {
  const st: DanmakuStyle = ctrl?.state.style ?? DEFAULT_DANMAKU_STYLE;
  const patch = (p: Partial<DanmakuStyle>) => {
    onPinMenu();
    ctrl?.actions.patchStyle(p);
  };

  const fontIdx = nearestIndex(
    FONT_PRESETS.map((x) => x.px),
    fontPxFromScale(st.fontScale),
  );
  const opacityIdx = nearestIndex(
    OPACITY_PRESETS.map((x) => x.value),
    st.opacity,
  );
  const areaIdx = nearestIndex(
    AREA_PRESETS.map((x) => x.value),
    st.displayArea,
  );
  const speedIdx = nearestIndex(
    SPEED_PRESETS.map((x) => x.value),
    st.scrollDuration,
  );
  const outlineIdx = nearestIndex(
    OUTLINE_PRESETS.map((x) => x.value),
    st.outline,
  );
  const shadowIdx = nearestIndex(
    SHADOW_PRESETS.map((x) => x.value),
    st.shadow,
  );

  return (
    <div className="mpv-dm-style-panel">
      <div className="mpv-dm-style-group">
        <div className="mpv-dm-style-head">
          <span className="mpv-dm-style-label">字号</span>
          <span className="mpv-dm-style-val">{fontPxFromScale(st.fontScale)}px</span>
        </div>
        <div className="mpv-dm-seg is-grid4">
          {FONT_PRESETS.map((opt, idx) => (
            <button
              key={opt.px}
              type="button"
              className={`mpv-dm-seg-btn${fontIdx === idx ? " is-active" : ""}`}
              onClick={() => patch({ fontScale: scaleFromFontPx(opt.px) })}
            >
              {opt.label}
            </button>
          ))}
        </div>
      </div>

      <div className="mpv-dm-style-group">
        <div className="mpv-dm-style-head">
          <span className="mpv-dm-style-label">不透明度</span>
          <span className="mpv-dm-style-val">{Math.round(st.opacity * 100)}%</span>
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

      <div className="mpv-dm-style-group">
        <div className="mpv-dm-style-head">
          <span className="mpv-dm-style-label">显示范围</span>
          <span className="mpv-dm-style-val">{AREA_PRESETS[areaIdx].label}</span>
        </div>
        <div className="mpv-dm-seg">
          {AREA_PRESETS.map((opt, idx) => (
            <button
              key={opt.value}
              type="button"
              className={`mpv-dm-seg-btn${areaIdx === idx ? " is-active" : ""}`}
              onClick={() => patch({ displayArea: opt.value })}
            >
              {opt.label}
            </button>
          ))}
        </div>
      </div>

      <div className="mpv-dm-style-group">
        <div className="mpv-dm-style-head">
          <span className="mpv-dm-style-label">滚动速度</span>
          <span className="mpv-dm-style-val">{st.scrollDuration}s</span>
        </div>
        <div className="mpv-dm-seg">
          {SPEED_PRESETS.map((opt, idx) => (
            <button
              key={opt.value}
              type="button"
              className={`mpv-dm-seg-btn${speedIdx === idx ? " is-active" : ""}`}
              onClick={() => patch({ scrollDuration: opt.value })}
            >
              {opt.label}
            </button>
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
            <span className="mpv-dm-style-label">阴影</span>
          </div>
          <div className="mpv-dm-seg">
            {SHADOW_PRESETS.map((opt, idx) => (
              <button
                key={opt.value}
                type="button"
                className={`mpv-dm-seg-btn${shadowIdx === idx ? " is-active" : ""}`}
                onClick={() => patch({ shadow: opt.value })}
              >
                {opt.label}
              </button>
            ))}
          </div>
        </div>
      </div>

      <div className="mpv-dm-toggle-row">
        <button
          type="button"
          className={`mpv-dm-chip${st.bold ? " is-active" : ""}`}
          onClick={() => patch({ bold: !st.bold })}
        >
          <span>粗体</span>
          <span className="mpv-dm-chip-state">{st.bold ? "开" : "关"}</span>
        </button>
        <button
          type="button"
          className={`mpv-dm-chip${st.autoScale ? " is-active" : ""}`}
          onClick={() => patch({ autoScale: !st.autoScale })}
        >
          <span>密度自适应</span>
          <span className="mpv-dm-chip-state">{st.autoScale ? "开" : "关"}</span>
        </button>
      </div>

      <div className="mpv-menu-sep" />

      <div className="mpv-dm-foot-actions">
        <button
          type="button"
          className="mpv-menu-row"
          onClick={() => onPushSubmenu("danmaku-block")}
        >
          <span className="mpv-menu-label">按类型屏蔽</span>
          <span className="mpv-menu-chevron">
            <MpvIcon name="chevron" size={13} />
          </span>
        </button>
        <button
          type="button"
          className="mpv-menu-row"
          onClick={() => {
            onPinMenu();
            ctrl?.actions.resetStyle();
            onToast("弹幕样式已恢复默认");
          }}
        >
          <span className="mpv-menu-label">恢复默认样式</span>
        </button>
      </div>
    </div>
  );
});
