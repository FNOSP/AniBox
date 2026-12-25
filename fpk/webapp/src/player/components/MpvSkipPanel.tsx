// player/components/MpvSkipPanel.tsx —— 极简版「跳过片头片尾」直控面板。
// 只保留最核心操作，一眼看懂：
//   1. 跳过开关 / 自动跳过；
//   2. 片头、片尾（手动输入 m:ss 或秒数 + 一键「当前」）；
//   3. 按钮提前出现秒数（- / + 微调）+ 清除标记。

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

function toInputText(sec: number, showZero = false): string {
  if (!Number.isFinite(sec) || sec < 0) return "";
  if (sec === 0 && !showZero) return "";
  return formatShortTs(sec);
}

interface TimeFieldProps {
  label: string;
  valueSec: number;
  showZero?: boolean;
  placeholder: string;
  onCommit: (sec: number) => void;
  onUseCurrent: () => void;
  onPinMenu: () => void;
  onToast: (msg: string) => void;
}

function TimeField({
  label,
  valueSec,
  showZero = false,
  placeholder,
  onCommit,
  onUseCurrent,
  onPinMenu,
  onToast,
}: TimeFieldProps) {
  const [text, setText] = useState(() => toInputText(valueSec, showZero));
  const [focused, setFocused] = useState(false);

  useEffect(() => {
    if (!focused) setText(toInputText(valueSec, showZero));
  }, [valueSec, showZero, focused]);

  const commit = () => {
    const trimmed = text.trim();
    if (!trimmed) {
      if (valueSec !== 0) onCommit(0);
      return;
    }
    const parsed = parseTimeInput(trimmed);
    if (parsed === null) {
      onToast("请输入如 1:30 或 90");
      setText(toInputText(valueSec, showZero));
      return;
    }
    onCommit(parsed);
    setText(formatShortTs(parsed));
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
        title="填入当前时间"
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
  onClearMarks,
  onPinMenu,
  onToast,
}: MpvSkipPanelProps) {
  const [introStartTouched, setIntroStartTouched] = useState(false);
  const introMarked = skipState.introEnd > skipState.introStart;
  const outroMarked = skipState.outroEnd > skipState.outroStart;
  const curSec = Math.floor(Math.max(0, currentPos));
  const maxDur = duration > 0 ? Math.floor(duration) : 0;
  const clampSec = (sec: number) => (maxDur > 0 ? Math.min(sec, maxDur) : sec);

  const commitIntroStart = (sec: number) => {
    const val = clampSec(sec);
    setIntroStartTouched(true);
    const patch: { introStart: number; introEnd?: number } = { introStart: val };
    if (skipState.introEnd > 0 && val >= skipState.introEnd) patch.introEnd = clampSec(val + 1);
    onUpdateRange(patch);
    onToast(
      skipState.introEnd > 0
        ? `片头起点 ${formatShortTs(val)}`
        : `片头起点 ${formatShortTs(val)}（请继续设置片头终点）`,
    );
  };

  const commitIntroEnd = (sec: number) => {
    if (sec <= 0) {
      onUpdateRange({ introEnd: 0 });
      return;
    }
    const val = clampSec(Math.max(sec, skipState.introStart + 1));
    onUpdateRange({ introEnd: val });
    onToast(`片头终点 ${formatShortTs(val)}`);
  };

  const commitOutroStart = (sec: number) => {
    if (sec <= 0) {
      onUpdateRange({ outroStart: 0 });
      return;
    }
    const val = clampSec(sec);
    const nextEnd =
      skipState.outroEnd > val ? skipState.outroEnd : maxDur > val ? maxDur : val + 60;
    onUpdateRange({ outroStart: val, outroEnd: nextEnd });
    onToast(`片尾起点 ${formatShortTs(val)}`);
  };

  const commitOutroEnd = (sec: number) => {
    if (sec <= 0) {
      onUpdateRange({ outroEnd: 0 });
      return;
    }
    const val = clampSec(Math.max(sec, skipState.outroStart + 1));
    onUpdateRange({ outroEnd: val });
    onToast(`片尾终点 ${formatShortTs(val)}`);
  };

  return (
    <div className="mpv-dm-style-panel mpv-skip-panel">
      {/* 1. 两个核心开关 */}
      <div className="mpv-dm-toggle-row">
        <button
          type="button"
          className={`mpv-dm-chip${skipState.enabled ? " is-active" : ""}`}
          onClick={() => {
            onPinMenu();
            onToggleEnabled();
          }}
        >
          <span>跳过</span>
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

      {/* 2. 片头 */}
      <div className="mpv-skip-card">
        <div className="mpv-skip-card-head">
          <span className="mpv-dm-style-label">
            片头{introMarked ? ` ${Math.floor(skipState.introEnd - skipState.introStart)}s` : hasServerSkip ? " 自动" : ""}
          </span>
        </div>
        <div className="mpv-skip-field-grid">
          <TimeField
            label="起"
            valueSec={skipState.introStart}
            showZero={introMarked || introStartTouched}
            placeholder="0:00"
            onCommit={commitIntroStart}
            onUseCurrent={() => commitIntroStart(curSec)}
            onPinMenu={onPinMenu}
            onToast={onToast}
          />
          <TimeField
            label="止"
            valueSec={skipState.introEnd}
            placeholder="1:30"
            onCommit={commitIntroEnd}
            onUseCurrent={() => commitIntroEnd(curSec)}
            onPinMenu={onPinMenu}
            onToast={onToast}
          />
        </div>
      </div>

      {/* 3. 片尾 */}
      <div className="mpv-skip-card">
        <div className="mpv-skip-card-head">
          <span className="mpv-dm-style-label">
            片尾{outroMarked ? ` ${Math.floor(skipState.outroEnd - skipState.outroStart)}s` : ""}
          </span>
        </div>
        <div className="mpv-skip-field-grid">
          <TimeField
            label="起"
            valueSec={skipState.outroStart}
            placeholder={maxDur > 90 ? formatShortTs(maxDur - 90) : "20:00"}
            onCommit={commitOutroStart}
            onUseCurrent={() => commitOutroStart(curSec)}
            onPinMenu={onPinMenu}
            onToast={onToast}
          />
          <TimeField
            label="止"
            valueSec={skipState.outroEnd}
            placeholder={maxDur > 0 ? formatShortTs(maxDur) : "24:00"}
            onCommit={commitOutroEnd}
            onUseCurrent={() => commitOutroEnd(curSec)}
            onPinMenu={onPinMenu}
            onToast={onToast}
          />
        </div>
      </div>

      {/* 4. 提前出现 & 清除 */}
      <div className="mpv-skip-simple-foot">
        <div className="mpv-sub-stepper">
          <span className="mpv-dm-style-label">提前</span>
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
          <span className="mpv-dm-style-val">{skipState.leadSec}s</span>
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
        <button
          type="button"
          className="mpv-skip-clear-btn"
          onClick={() => {
            onPinMenu();
            setIntroStartTouched(false);
            onClearMarks();
          }}
        >
          清除
        </button>
      </div>
    </div>
  );
});
