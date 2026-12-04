// player/subtitles/TextSubtitleOverlay.tsx —— SRT / WebVTT 影院级字幕覆盖层。
// 支持字号缩放、底部位置微调、时间轴偏移，以及 OSD 展开时平滑抬升防遮挡。

import { useMemo } from "react";
import { findActiveCues, type SubtitleCue } from "./subtitleParser";

export function TextSubtitleOverlay({
  cues,
  positionSec,
  offsetSec,
  fontScale,
  bottomPct,
  osdVisible,
}: {
  cues: SubtitleCue[];
  positionSec: number;
  offsetSec: number;
  fontScale: number;
  bottomPct: number;
  osdVisible: boolean;
}) {
  const active = useMemo(
    () => findActiveCues(cues, positionSec, offsetSec),
    [cues, positionSec, offsetSec],
  );

  if (active.length === 0) return null;

  return (
    <div
      className={`emby-sub-overlay${osdVisible ? " osd-up" : ""}`}
      style={{
        bottom: `${Math.max(4, Math.min(35, bottomPct))}%`,
        fontSize: `${Math.round(24 * fontScale)}px`,
      }}
      aria-live="off"
    >
      {active.map((c, idx) => (
        <div key={`${c.start}-${idx}`} className="emby-sub-line">
          {c.text.split("\n").map((line, li) => (
            <div key={li}>{line}</div>
          ))}
        </div>
      ))}
    </div>
  );
}
