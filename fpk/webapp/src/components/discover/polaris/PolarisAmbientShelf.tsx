/* Polaris 环境光沉浸专题卡片（.pw-disc-amb）：
   背景取首张海报 blur(60px) 环境光晕，内置分段切换器 + 2:3 竖版海报书架 + 35ms 交错入场。 */
import { useRef } from "react";
import { ChevronLeft as IcoLeft, ChevronRight as IcoRight, Film as IcoFilm, Star as IcoStar } from "@/components/icons";
import { tmdbImg } from "../../../lib/images";
import { useHorizontalFade } from "../../../hooks/useHorizontalFade";
import type { TmdbDiscoverItem } from "../../../types";
import { PolarisSegmented } from "./PolarisSegmented";

export function PolarisAmbientShelf<T extends string>({
  title,
  tabs,
  activeTab,
  onTabChange,
  items,
  loading,
  swapKey,
  libChecker,
  onRefresh,
  onOpen,
}: {
  title: string;
  tabs: { key: T; label: string }[];
  activeTab: T;
  onTabChange: (t: T) => void;
  items: TmdbDiscoverItem[];
  loading: boolean;
  swapKey: string;
  libChecker: (it: TmdbDiscoverItem) => boolean;
  onRefresh: () => void;
  onOpen: (it: TmdbDiscoverItem) => void;
}) {
  const shelfRef = useRef<HTMLDivElement | null>(null);
  const fade = useHorizontalFade(shelfRef, [swapKey, items.length, loading]);
  const firstArt = items.find((x) => x.backdropPath || x.poster);
  const bgUrl = firstArt ? tmdbImg(firstArt.backdropPath || firstArt.poster, "w780") : "";

  const scrollBy = (dir: number) => {
    const el = shelfRef.current;
    if (!el) return;
    const step = Math.max(360, Math.round(el.clientWidth * 0.78));
    el.scrollBy({ left: dir * step, behavior: "smooth" });
  };

  return (
    <section className="pdisc-amb">
      {bgUrl && (
        <div
          key={bgUrl}
          className="pdisc-amb-bg is-on"
          style={{ backgroundImage: `url('${bgUrl}')` }}
          aria-hidden="true"
        />
      )}

      <div className="pdisc-head">
        <h3 className="pdisc-title">{title}</h3>
        <PolarisSegmented options={tabs} value={activeTab} onChange={onTabChange} ariaLabel={title} />
        <span className="pdisc-head-sp" />
        <button
          type="button"
          className={`pdisc-refresh-btn${loading ? " loading" : ""}`}
          title="刷新"
          aria-label="刷新"
          onClick={onRefresh}
        >
          <i className="wave-bar" />
          <i className="wave-bar" />
          <i className="wave-bar" />
          <i className="wave-bar" />
        </button>
        <div className="pdisc-arrows">
          <button type="button" className="pdisc-arrow" onClick={() => scrollBy(-1)} aria-label="向左滚动">
            <IcoLeft size={16} />
          </button>
          <button type="button" className="pdisc-arrow" onClick={() => scrollBy(1)} aria-label="向右滚动">
            <IcoRight size={16} />
          </button>
        </div>
      </div>

      {loading && items.length === 0 ? (
        <div className="pdisc-shelf pdisc-shelf--poster">
          {Array.from({ length: 6 }).map((_, i) => (
            <div key={i} className="pdisc-pc pdisc-skel-pc" aria-hidden="true" />
          ))}
        </div>
      ) : (
        <div ref={shelfRef} key={swapKey} data-hfade={fade} className="pdisc-shelf pdisc-shelf--poster is-swap">
          {items.slice(0, 18).map((it, i) => {
            const poster = tmdbImg(it.poster, "w500");
            const inLib = libChecker(it);
            return (
              <div
                key={it.tmdbId}
                className="pdisc-pc"
                style={{ ["--i" as string]: i }}
                onClick={() => onOpen(it)}
                role="button"
                tabIndex={0}
                onKeyDown={(e) => {
                  if (e.key === "Enter" || e.key === " ") {
                    e.preventDefault();
                    onOpen(it);
                  }
                }}
              >
                <div className="pdisc-pc-art">
                  {poster ? (
                    <img src={poster} alt="" loading="lazy" draggable={false} />
                  ) : (
                    <span className="pdisc-ph"><IcoFilm size={22} /></span>
                  )}
                  {inLib && <span className="pdisc-lib-tag">已在库</span>}
                  {it.rating > 0 && (
                    <span className="pdisc-score-pill">
                      <IcoStar size={10} className="fill" />
                      {it.rating.toFixed(1)}
                    </span>
                  )}
                  <div className="pdisc-pc-info">
                    <b>{it.title}</b>
                    <small>
                      {[it.year ? `${it.year} 年` : "", (it.genres || []).slice(0, 2).join(" / ")]
                        .filter(Boolean)
                        .join(" ") || "—"}
                    </small>
                  </div>
                </div>
              </div>
            );
          })}
        </div>
      )}
    </section>
  );
}
