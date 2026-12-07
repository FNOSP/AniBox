// player/subtitles/TextSubtitleOverlay.tsx —— SRT / WebVTT / ASS 清晰文本字幕覆盖层。
// 支持顶部/底部双区对齐、自定义字号、底距、颜色、描边、背景底框、透明度、加粗与底栏动态抬升。

import { useMemo } from "react";
import { findActiveCues, type SubtitleCue } from "./subtitleParser";
import { buildSubtitleTextShadow, type SubtitleStyle } from "./subtitleStyle";

export function TextSubtitleOverlay({
  cues,
  liveLines = [],
  currentSec,
  offsetSec,
  style,
  osdRaised,
}: {
  cues: SubtitleCue[];
  /** 来自 HLS WebVTT 分片内嵌字幕的实时文本行（与 cues 共用全部自定义样式） */
  liveLines?: string[];
  currentSec: number;
  offsetSec: number;
  style: SubtitleStyle;
  osdRaised: boolean;
}) {
  const active = useMemo(
    () => findActiveCues(cues, currentSec, offsetSec),
    [cues, currentSec, offsetSec],
  );

  const hasLive = liveLines.length > 0;
  if (active.length === 0 && !hasLive) return null;

  const topCues = active.filter((c) => c.align === "top");
  const bottomCues = active.filter((c) => c.align !== "top");

  const lineStyle: React.CSSProperties = {
    color: style.color,
    fontWeight: style.bold ? 700 : 500,
    textShadow: buildSubtitleTextShadow(style.outline),
    backgroundColor: style.bgOpacity > 0 ? `rgba(0, 0, 0, ${style.bgOpacity})` : "transparent",
    padding: style.bgOpacity > 0 ? "3px 12px" : "2px 10px",
  };

  const fontSizePx = `${Math.round(24 * style.fontScale)}px`;

  return (
    <>
      {topCues.length > 0 && (
        <div
          className="mpv-sub-overlay is-top"
          style={{
            top: `${Math.max(4, Math.min(20, Math.round(style.bottomPct * 0.75)))}%`,
            fontSize: fontSizePx,
            opacity: style.opacity,
          }}
          aria-live="off"
        >
          {topCues.map((c, idx) => (
            <div key={`t-${c.start}-${idx}`} className="mpv-sub-line" style={lineStyle}>
              {c.text.split("\n").map((line, li) => (
                <div key={li}>{line}</div>
              ))}
            </div>
          ))}
        </div>
      )}
      {(bottomCues.length > 0 || hasLive) && (
        <div
          className={`mpv-sub-overlay${osdRaised ? " osd-up" : ""}`}
          style={{
            bottom: `${Math.max(3, Math.min(35, style.bottomPct))}%`,
            fontSize: fontSizePx,
            opacity: style.opacity,
          }}
          aria-live="off"
        >
          {bottomCues.map((c, idx) => (
            <div key={`b-${c.start}-${idx}`} className="mpv-sub-line" style={lineStyle}>
              {c.text.split("\n").map((line, li) => (
                <div key={li}>{line}</div>
              ))}
            </div>
          ))}
          {hasLive && (
            <div className="mpv-sub-line" style={lineStyle}>
              {liveLines.map((line, li) => (
                <div key={`live-${li}`}>{line}</div>
              ))}
            </div>
          )}
        </div>
      )}
    </>
  );
}
