/**
 * 放映厅首屏元信息条 —— 与新版影院详情页（`.pdt-meta`）统一视觉家族。
 *
 * 排版原则（去框去噪、突出主次）：
 *   - 评分：暖金星标 + 纯白粗体等宽数字（行内唯一高亮焦点）
 *   - 年份 / 斜杠分隔题材 / 集数：通透无框文字层级，视觉清爽不碎（使用 `/` 分隔多题材，严禁中点 `·`）
 *   - 状态：行内唯一一枚暗透磨砂圆胶囊（连载中为新详情页同款暗透绿 `#7ee0a8` + 微光点）
 */

import { Star } from "@/components/icons";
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

  const rating = chips.find((c) => c.role === "rating");
  const year = chips.find((c) => c.role === "year");
  const genres = chips.filter((c) => c.role === "genre").map((c) => c.text);
  const status = chips.find((c) => c.role === "status-live" || c.role === "status-done");
  const episodes = chips.find((c) => c.role === "episodes");

  return (
    <div className="sphot-meta" aria-label="影片信息">
      {rating && (
        <span className="sphot-meta-rating" title={`评分 ${rating.text}`}>
          <Star size={14} strokeWidth={2.2} className="sphot-star" aria-hidden="true" />
          <span className="sphot-score">{rating.text}</span>
        </span>
      )}
      {year && <span className="sphot-meta-item sphot-num">{year.text}</span>}
      {genres.length > 0 && <span className="sphot-meta-item">{genres.join(" / ")}</span>}
      {status && (
        <span className={`sphot-state ${status.role === "status-live" ? "is-live" : "is-done"}`}>
          <span className="sphot-status-dot" aria-hidden="true" />
          <span>{status.text}</span>
        </span>
      )}
      {episodes && <span className="sphot-meta-item sphot-num">{episodes.text}</span>}
    </div>
  );
}
