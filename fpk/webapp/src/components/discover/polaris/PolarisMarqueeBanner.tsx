/* Polaris 顶部播报横幅（.pw-disc-mq）：
   16:9 横图交叉淡入 + 左侧信息 + 右下角 5 张竖版缩略图切换器（7s 线性进度条，hover 暂停）。 */
import { useEffect, useState } from "react";
import { BookmarkPlus as IcoBookmark, Check as IcoCheck, Info as IcoInfo } from "@/components/icons";
import { tmdbImg } from "../../../lib/images";
import type { TmdbDiscoverItem } from "../../../types";

const CYCLE_MS = 7000;

export function PolarisMarqueeBanner({
  active = true,
  items,
  libChecker,
  followedIds,
  onOpen,
  onFollow,
}: {
  active?: boolean;
  items: TmdbDiscoverItem[];
  libChecker: (it: TmdbDiscoverItem) => boolean;
  followedIds: Set<number>;
  onOpen: (it: TmdbDiscoverItem) => void;
  onFollow?: (it: TmdbDiscoverItem) => void;
}) {
  const list = items.filter((x) => x.backdropPath || x.poster).slice(0, 5);
  const [idx, setIdx] = useState(0);
  const [hovering, setHovering] = useState(false);
  const [docHidden, setDocHidden] = useState(() => typeof document !== "undefined" && document.hidden);

  useEffect(() => {
    if (typeof document === "undefined") return;
    const onVis = () => setDocHidden(document.hidden);
    document.addEventListener("visibilitychange", onVis);
    return () => document.removeEventListener("visibilitychange", onVis);
  }, []);

  useEffect(() => {
    setIdx(0);
  }, [list.length]);

  useEffect(() => {
    if (!active || docHidden || list.length < 2 || hovering) return;
    const t = window.setTimeout(() => {
      setIdx((i) => (i + 1) % list.length);
    }, CYCLE_MS);
    return () => window.clearTimeout(t);
  }, [active, docHidden, idx, list.length, hovering]);

  if (!list.length) {
    return <div className="pdisc-mq pdisc-mq-skel" aria-hidden="true" />;
  }

  const cur = list[idx] ?? list[0];
  const bg = tmdbImg(cur.backdropPath || cur.poster, "w1280");
  const inLib = libChecker(cur);
  const followed = followedIds.has(cur.tmdbId);

  return (
    <section
      className={`pdisc-mq${list.length > 1 ? " is-live" : ""}`}
      onMouseEnter={() => setHovering(true)}
      onMouseLeave={() => setHovering(false)}
      onClick={() => onOpen(cur)}
    >
      {bg && (
        <div
          key={cur.tmdbId}
          className="pdisc-mq-bg is-on"
          style={{ backgroundImage: `url('${bg}')` }}
        />
      )}

      <div className="pdisc-mq-text is-swap" key={`txt-${cur.tmdbId}`}>
        <div className="pdisc-mq-k">
          今日焦点趋势 {idx + 1} / {list.length}
          {inLib ? " · 已在库" : ""}
        </div>
        <h2 className="pdisc-mq-title">{cur.title}</h2>
        <div className="pdisc-mq-meta">
          {[cur.year ? `${cur.year} 年` : "", cur.rating > 0 ? `★ ${cur.rating.toFixed(1)}` : "", ...(cur.genres || []).slice(0, 3)]
            .filter(Boolean)
            .join(" / ")}
        </div>
        {cur.overview && <p className="pdisc-mq-ov">{cur.overview}</p>}
        <div className="pdisc-mq-act" onClick={(e) => e.stopPropagation()}>
          <button type="button" className="pdisc-mq-btn" onClick={() => onOpen(cur)}>
            <IcoInfo size={15} />
            {inLib ? "立即查看" : "查看详情"}
          </button>
          {onFollow && (
            <button
              type="button"
              className={`pdisc-mq-btn-ghost${followed ? " on" : ""}`}
              onClick={() => onFollow(cur)}
            >
              {followed ? <IcoCheck size={15} /> : <IcoBookmark size={15} />}
              {followed ? "已加入追剧" : "追剧"}
            </button>
          )}
        </div>
      </div>

      {list.length > 1 && (
        <div className="pdisc-mq-thumbs" onClick={(e) => e.stopPropagation()}>
          {list.map((it, i) => {
            const on = i === idx;
            const thumb = tmdbImg(it.poster || it.backdropPath, "w185");
            return (
              <button
                key={it.tmdbId}
                type="button"
                className={`pdisc-mq-th${on ? " is-on" : ""}`}
                title={it.title}
                onClick={() => setIdx(i)}
              >
                {thumb && <img src={thumb} alt="" draggable={false} />}
                <span className="pdisc-mq-bar">
                  <b key={on ? `bar-${idx}` : "idle"} />
                </span>
              </button>
            );
          })}
        </div>
      )}
    </section>
  );
}
