/* 新版影院演职人员页 · 作品海报卡：
 * 暗透玻璃影院规格，2:3 竖版海报 + 年份角标 + 库内标识 + 底部角色浮层 + 标题/类型/评分。 */
import { useState } from "react";
import { bgmImg, imgUrl, tmdbImg } from "../../lib/images";
import type { PersonWork } from "../../types";

const TYPE_LABEL: Record<PersonWork["mediaType"], string> = {
  movie: "电影",
  tv: "剧集",
  anime: "动画",
  real: "影视",
  other: "作品",
};

function yearOf(w: PersonWork): string {
  const raw = String(w.year ?? "").trim();
  const m = /^(\d{4})/.exec(raw);
  return m ? m[1] : "";
}

function posterOf(w: PersonWork): string {
  const p = String(w.poster ?? "").trim();
  if (p) {
    if (p.startsWith("http") || p.startsWith("fntvimg://") || p.startsWith("artwork://") || p.startsWith("/app/")) return p;
    if (w.tmdbId) return tmdbImg(p, "w342");
    return bgmImg(p);
  }
  const libPoster = String(w.libraryItem?.poster ?? "").trim();
  return libPoster ? imgUrl(libPoster) : "";
}

export function PersonWorkCard({
  work,
  index = 0,
  owned = false,
  onOpen,
}: {
  work: PersonWork;
  index?: number;
  owned?: boolean;
  onOpen?: (w: PersonWork) => void;
}) {
  const [imgFailed, setImgFailed] = useState(false);
  const canOpen = !!onOpen && !!(work.libraryGuid || work.tmdbId || work.bgmId);
  const poster = posterOf(work);
  const year = yearOf(work);
  const roleText = String(work.character || work.job || work.staff || "").trim();
  const typeLabel = TYPE_LABEL[work.mediaType] || "";
  const score = work.rating != null && Number(work.rating) > 0 ? Number(work.rating).toFixed(1) : "";
  const eps =
    work.episodeCount != null && Number(work.episodeCount) > 0 ? `${work.episodeCount} 集` : "";

  return (
    <div
      className={`pw-card${canOpen ? " clickable" : ""}${owned ? " is-owned" : ""}`}
      style={{ ["--pw-i" as string]: Math.min(index, 18) }}
      role={canOpen ? "button" : undefined}
      tabIndex={canOpen ? 0 : undefined}
      title={roleText ? `${work.title} / ${roleText}` : work.title}
      onClick={canOpen ? () => onOpen?.(work) : undefined}
      onKeyDown={
        canOpen
          ? (e) => {
              if (e.key === "Enter" || e.key === " ") {
                e.preventDefault();
                onOpen?.(work);
              }
            }
          : undefined
      }
    >
      <div className="pw-cv">
        {poster && !imgFailed ? (
          <img
            src={poster}
            alt=""
            loading="lazy"
            decoding="async"
            draggable={false}
            onError={() => setImgFailed(true)}
          />
        ) : (
          <div className="pw-cv-empty" aria-hidden="true">
            {String(work.title || "").slice(0, 1)}
          </div>
        )}
        {year && <span className="pw-year">{year}</span>}
        {owned && <span className="pw-stock">库内</span>}
        {roleText && (
          <span className="pw-role" title={roleText}>
            {roleText}
          </span>
        )}
      </div>
      <div className="pw-nm">{work.title || "无标题"}</div>
      <div className="pw-meta">
        {typeLabel && <span className="pw-type">{typeLabel}</span>}
        {score && <span className="pw-score">{score}</span>}
        {eps && <span className="pw-eps">{eps}</span>}
      </div>
    </div>
  );
}
