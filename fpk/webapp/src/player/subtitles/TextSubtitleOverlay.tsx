// player/subtitles/TextSubtitleOverlay.tsx —— SRT / WebVTT 字幕覆盖层。
// 对齐 mpv sub_margins=yes / dynamic_margins=yes（modernz.conf:114-118）：底栏展开时平滑抬升防遮挡。

import { useMemo } from "react";
import { findActiveCues, type SubtitleCue } from "./subtitleParser";

export function TextSubtitleOverlay({
  cues,
  currentSec,
  offsetSec,
  fontScale,
  bottomPct,
  osdRaised,
}: {
  cues: SubtitleCue[];
  currentSec: number;
  offsetSec: number;
  fontScale: number;
  bottomPct: number;
  osdRaised: boolean;
}) {
  const active = useMemo(
    () => findActiveCues(cues, currentSec, offsetSec),
    [cues, currentSec, offsetSec],
  );

  if (active.length === 0) return null;

  return (
    <div
      className={`mpv-sub-overlay${osdRaised ? " osd-up" : ""}`}
      style={{
        bottom: `${Math.max(3, Math.min(35, bottomPct))}%`,
        fontSize: `${Math.round(24 * fontScale)}px`,
      }}
      aria-live="off"
    >
      {active.map((c, idx) => (
        <div key={`${c.start}-${idx}`} className="mpv-sub-line">
          {c.text.split("\n").map((line, li) => (
            <div key={li}>{line}</div>
          ))}
        </div>
      ))}
    </div>
  );
}
