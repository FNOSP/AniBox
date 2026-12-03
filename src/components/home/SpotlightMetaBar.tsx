/**
 * 放映厅首屏元信息条（年份 / 题材 / 状态 / 集数 / 评分）。
 */

import { Star } from "lucide-react";
import type { HeroMeta, HeroMetaSegment } from "../../lib/heroMeta";
import { buildMetaChips } from "../../lib/spotlightMeta";

export function SpotlightMetaBar({
  meta,
  segments,
}: {
  meta: HeroMeta;
  segments: HeroMetaSegment[];
}) {
  const chips = buildMetaChips(meta, segments);
  if (chips.length === 0) return null;

  return (
    <div className="sphot-meta" aria-label="影片信息">
      {chips.map((chip) => {
        if (chip.role === "rating") {
          return (
            <span key={chip.key} className="sphot-chip sphot-chip-rating" title={`评分 ${chip.text}`}>
              <Star size={13} strokeWidth={2.2} className="sphot-star" aria-hidden="true" />
              <span className="sphot-num">{chip.text}</span>
            </span>
          );
        }
        if (chip.role === "status-live" || chip.role === "status-done") {
          return (
            <span key={chip.key} className={`sphot-chip sphot-chip-${chip.role}`}>
              <span className="sphot-status-dot" aria-hidden="true" />
              <span>{chip.text}</span>
            </span>
          );
        }
        return (
          <span key={chip.key} className={`sphot-chip sphot-chip-${chip.role}`}>
            {chip.text}
          </span>
        );
      })}
    </div>
  );
}
