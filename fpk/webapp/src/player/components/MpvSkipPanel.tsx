// player/components/MpvSkipPanel.tsx —— 同屏精简版「跳过片头片尾」直控面板。
// 替代原有三级嵌套菜单（skip → skip-marks → skip-timing）：
//   1. 启用 / 自动跳过 两个胶囊开关；
//   2. 片头、片尾区间支持手动输入（m:ss / h:mm:ss / 秒数）与一键填入当前播放时间；
//   3. 按钮提前出现秒数（leadSec）与快捷键 Backspace 快速跳过时长精简直调；
//   4. 保留试跳校准、返回原位、清除全部标记。

import { memo, useEffect, useState } from "react";
import type { SkipManualState } from "./MpvMenusContent";
import { formatShortTs, parseTimeInput } from "../formatTime";

export interface MpvSkipPanelProps {
  skipState: SkipManualState;
  currentPos: number;
  duration: number;
  hasServerSkip?: boolean;
  onToggleEnabled: () => void;
  onToggleAuto: () => void;
  onUpdateRange: (patch: {
    introStart?: number;
    introEnd?: number;
    outroStart?: number;
    outroEnd?: number;
  }) => void;
  onSetLeadSec: (sec: number) => void;
  onSetManualSkipDurSec: (sec: number) => void;
  onTestIntroEnd: () => void;
  onTestOutroStart: () => void;
  onBackPreSeek: () => void;
  onClearMarks: () => void;
  onPinMenu: () => void;
  onToast: (msg: string) => void;
}

const LEAD_PRESETS = [0, 3, 5, 10, 15];
const MANUAL_DUR_PRESETS = [30, 60, 85, 90, 120];

function toInputText(sec: number): string {
  if (!Number.isFinite(sec) || sec <= 0) return "";
  return formatShortTs(sec);
}

interface TimeFieldProps {
  label: string;
  valueSec: number;
  placeholder: string;
  onCommit: (sec: number) => void;
  onUseCurrent: () => void;
  onPinMenu: () => void;
  onToast: (msg: string) => void;
}

function TimeField({
  label,
  valueSec,
  placeholder,
  onCommit,
  onUseCurrent,
  onPinMenu,
  onToast,
}: TimeFieldProps) {
  const [text, setText] = useState(() => toInputText(valueSec));
  const [focused, setFocused] = useState(false);

  useEffect(() => {
    if (!focused) setText(toInputText(valueSec));
  }, [valueSec, focused]);

  const commit = () => {
    const trimmed = text.trim();
    if (!trimmed) {
      if (valueSec !== 0) onCommit(0);
      return;
    }
    const parsed = parseTimeInput(trimmed);
    if (parsed === null) {
      onToast("时间格式无效，请输入如 1:30 或 90");
      setText(toInputText(valueSec));
      return;
    }
    if (parsed !== valueSec) {
      onCommit(parsed);
    } else {
      setText(toInputText(parsed));
    }
  };

  return (
    <div className="mpv-skip-field">
      <span className="mpv-skip-field-label">{label}</span>
      <input
        type="text"
        className="mpv-skip-input"
        inputMode="text"
        placeholder={placeholder}
        value={text}
        onFocus={() => {
          setFocused(true);
          onPinMenu();
        }}
        onChange={(e) => setText(e.target.value)}
        onBlur={() => {
          setFocused(false);
          commit();
        }}
        onKeyDown={(e) => {
          if (e.key === "Enter") {
            e.preventDefault();
            (e.currentTarget as HTMLInputElement).blur();
          } else if (e.key === "Escape") {
            setText(toInputText(valueSec));
            (e.currentTarget as HTMLInputElement).blur();
          }
        }}
      />
      <button
        type="button"
        className="mpv-skip-now-btn"
        title="填入当前播放时间"
        onMouseDown={(e) => e.preventDefault()}
        onClick={() => {
          onPinMenu();
          onUseCurrent();
        }}
      >
        当前
      </button>
    </div>
  );
}

export const MpvSkipPanel = memo(function MpvSkipPanel({
  skipState,
  currentPos,
  duration,
  hasServerSkip = false,
  onToggleEnabled,
  onToggleAuto,
  onUpdateRange,
  onSetLeadSec,
  onSetManualSkipDurSec,
  onTestIntroEnd,
  onTestOutroStart,
  onBackPreSeek,
  onClearMarks,
  onPinMenu,
  onToast,
}: MpvSkipPanelProps) {
  const introMarked = skipState.introEnd > skipState.introStart;
  const outroMarked = skipState.outroEnd > skipState.outroStart;
  const curSec = Math.floor(Math.max(0, currentPos));
  const maxDur = duration > 0 ? Math.floor(duration) : 0;

  const clampSec = (sec: number) => (maxDur > 0 ? Math.min(sec, maxDur) : sec);

  const commitIntroStart = (sec: number) => {
    const val = clampSec(sec);
    const patch: { introStart: number; introEnd?: number } = { introStart: val };
    if (skipState.introEnd > 0 && val >= skipState.introEnd) {
      patch.introEnd = clampSec(val + 1);
    }
    onUpdateRange(patch);
    onToast(`片头起点已设为 ${formatShortTs(val)}`);
  };

  const commitIntroEnd = (sec: number) => {
    if (sec <= 0) {
      onUpdateRange({ introEnd: 0 });
      onToast("已清空片头终点");
      return;
    }
    const val = clampSec(Math.max(sec, skipState.introStart + 1));
    onUpdateRange({ introEnd: val });
    onToast(`片头终点已设为 ${formatShortTs(val)}`);
  };

  const commitOutroStart = (sec: number) => {
    if (sec <= 0) {
      onUpdateRange({ outroStart: 0 });
      onToast("已清空片尾起点");
      return;
    }
    const val = clampSec(sec);
    const nextEnd =
      skipState.outroEnd > val
        ? skipState.outroEnd
        : maxDur > val
          ? maxDur
          : val + 60;
    onUpdateRange({ outroStart: val, outroEnd: nextEnd });
    onToast(`片尾起点已设为 ${formatShortTs(val)}`);
  };

  const commitOutroEnd = (sec: number) => {
    if (sec <= 0) {
      onUpdateRange({ outroEnd: 0 });
      onToast("已清空片尾终点");
      return;
    }
    const val = clampSec(Math.max(sec, skipState.outroStart + 1));
    onUpdateRange({ outroEnd: val });
    onToast(`片尾终点已设为 ${formatShortTs(val)}`);
  };

  return (
    <div className="mpv-dm-style-panel mpv-skip-panel">
      {/* 顶部两个开关 */}
      <div className="mpv-dm-toggle-row">
        <button
          type="button"
          className={`mpv-dm-chip${skipState.enabled ? " is-active" : ""}`}
          onClick={() => {
            onPinMenu();
            onToggleEnabled();
          }}
        >
          <span>跳过功能</span>
          <span className="mpv-dm-chip-state">{skipState.enabled ? "开" : "关"}</span>
        </button>
        <button
          type="button"
          className={`mpv-dm-chip${skipState.autoSkip ? " is-active" : ""}`}
          onClick={() => {
            onPinMenu();
            onToggleAuto();
          }}
        >
          <span>自动跳过</span>
          <span className="mpv-dm-chip-state">{skipState.autoSkip ? "开" : "关"}</span>
        </button>
      </div>

      {/* 片头区间 */}
      <div className="mpv-skip-card">
        <div className="mpv-skip-card-head">
          <span className="mpv-dm-style-label">
            片头{introMarked ? ` (${Math.floor(skipState.introEnd - skipState.introStart)}s)` : hasServerSkip ? " (自动识别)" : ""}
          </span>
          <div className="mpv-skip-card-actions">
            {introMarked && (
              <button
                type="button"
                className="mpv-skip-link-btn"
                onClick={() => {
                  onPinMenu();
                  onTestIntroEnd();
                }}
              >
                试跳
              </button>
            )}
          </div>
        </div>
        <div className="mpv-skip-field-grid">
          <TimeField
            label="起点"
            valueSec={skipState.introStart}
            placeholder="0:00"
            onCommit={commitIntroStart}
            onUseCurrent={() => commitIntroStart(curSec)}
            onPinMenu={onPinMenu}
            onToast={onToast}
          />
          <TimeField
            label="终点"
            valueSec={skipState.introEnd}
            placeholder="1:30"
            onCommit={commitIntroEnd}
            onUseCurrent={() => commitIntroEnd(curSec)}
            onPinMenu={onPinMenu}
            onToast={onToast}
          />
        </div>
      </div>

      {/* 片尾区间 */}
      <div className="mpv-skip-card">
        <div className="mpv-skip-card-head">
          <span className="mpv-dm-style-label">
            片尾{outroMarked ? ` (${Math.floor(skipState.outroEnd - skipState.outroStart)}s)` : ""}
          </span>
          <div className="mpv-skip-card-actions">
            {outroMarked && (
              <button
                type="button"
                className="mpv-skip-link-btn"
                onClick={() => {
                  onPinMenu();
                  onTestOutroStart();
                }}
              >
                试跳
              </button>
            )}
          </div>
        </div>
        <div className="mpv-skip-field-grid">
          <TimeField
            label="起点"
            valueSec={skipState.outroStart}
            placeholder={maxDur > 90 ? formatShortTs(maxDur - 90) : "20:00"}
            onCommit={commitOutroStart}
            onUseCurrent={() => commitOutroStart(curSec)}
            onPinMenu={onPinMenu}
            onToast={onToast}
          />
          <TimeField
            label="终点"
            valueSec={skipState.outroEnd}
            placeholder={maxDur > 0 ? formatShortTs(maxDur) : "24:00"}
            onCommit={commitOutroEnd}
            onUseCurrent={() => commitOutroEnd(curSec)}
            onPinMenu={onPinMenu}
            onToast={onToast}
          />
        </div>
      </div>

      {/* 按钮提前出现 */}
      <div className="mpv-dm-style-group">
        <div className="mpv-dm-style-head">
          <span className="mpv-dm-style-label">按钮提前出现</span>
          <div className="mpv-sub-stepper">
            <button
              type="button"
              className="mpv-sub-step-btn"
              onClick={() => {
                onPinMenu();
                onSetLeadSec(Math.max(0, skipState.leadSec - 1));
              }}
            >
              -
            </button>
            <span className="mpv-dm-style-val">{skipState.leadSec} 秒</span>
            <button
              type="button"
              className="mpv-sub-step-btn"
              onClick={() => {
                onPinMenu();
                onSetLeadSec(Math.min(60, skipState.leadSec + 1));
              }}
            >
              +
            </button>
          </div>
        </div>
        <div className="mpv-dm-seg">
          {LEAD_PRESETS.map((sec) => (
            <button
              key={sec}
              type="button"
              className={`mpv-dm-seg-btn${skipState.leadSec === sec ? " is-active" : ""}`}
              onClick={() => {
                onPinMenu();
                onSetLeadSec(sec);
              }}
            >
              {sec}s
            </button>
          ))}
        </div>
      </div>

      {/* 快速跳过时长 */}
      <div className="mpv-dm-style-group">
        <div className="mpv-dm-style-head">
          <span className="mpv-dm-style-label">快跳时长 (Backspace)</span>
          <span className="mpv-dm-style-val">{skipState.manualSkipDurSec} 秒</span>
        </div>
        <div className="mpv-dm-seg">
          {MANUAL_DUR_PRESETS.map((sec) => (
            <button
              key={sec}
              type="button"
              className={`mpv-dm-seg-btn${skipState.manualSkipDurSec === sec ? " is-active" : ""}`}
              onClick={() => {
                onPinMenu();
                onSetManualSkipDurSec(sec);
              }}
            >
              {sec}s
            </button>
          ))}
        </div>
      </div>

      {/* 底部操作 */}
      <div className="mpv-skip-foot">
        {skipState.preSeekPos !== null && (
          <button
            type="button"
            className="mpv-skip-foot-btn"
            onClick={() => {
              onPinMenu();
              onBackPreSeek();
            }}
          >
            回到原位 ({formatShortTs(skipState.preSeekPos)})
          </button>
        )}
        <button
          type="button"
          className="mpv-skip-foot-btn is-danger"
          onClick={() => {
            onPinMenu();
            onClearMarks();
          }}
        >
          清除标记
        </button>
      </div>
    </div>
  );
});
