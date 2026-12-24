/* Polaris 排行横排书架（.pw-disc-shelf--rank + .pw-disc-rk-n）：
   Apple TV Top-10 式大数字号码牌压在 16:9 横卡左缘后面，内置分段胶囊 + 声波刷新钮。 */
import { useRef } from "react";
import { ChevronLeft as IcoLeft, ChevronRight as IcoRight, Film as IcoFilm, Star as IcoStar } from "@/components/icons";
import { tmdbImg } from "../../../lib/images";
import { useHorizontalFade } from "../../../hooks/useHorizontalFade";
import type { TmdbDiscoverItem } from "../../../types";
import { PolarisSegmented } from "./PolarisSegmented";

export function PolarisRankShelf<T extends string>({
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
  const top10 = items.slice(0, 10);
  const fade = useHorizontalFade(shelfRef, [swapKey, top10.length, loading]);

  const scrollBy = (dir: number) => {
    const el = shelfRef.current;
    if (!el) return;
    const step = Math.max(360, Math.round(el.clientWidth * 0.78));
    el.scrollBy({ left: dir * step, behavior: "smooth" });
  };

  return (
    <section className="pdisc-mod">
      <div className="pdisc-head">
        <h3 className="pdisc-title">{title}</h3>
        <PolarisSegmented options={tabs} value={activeTab} onChange={onTabChange} ariaLabel={title} />
        <span className="pdisc-head-sp" />
        <button
          type="button"
          className={`pdisc-refresh-btn${loading ? " loading" : ""}`}
          title="刷新榜单"
          aria-label="刷新榜单"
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

      {loading && top10.length === 0 ? (
        <div className="pdisc-shelf pdisc-shelf--rank">
          {Array.from({ length: 5 }).map((_, i) => (
            <div key={i} className="pdisc-rk pdisc-skel-rk" aria-hidden="true">
              <span className="pdisc-rk-n">{i + 1}</span>
              <div className="pdisc-rk-c pdisc-skel-box" />
            </div>
          ))}
        </div>
      ) : (
        <div ref={shelfRef} key={swapKey} data-hfade={fade} className="pdisc-shelf pdisc-shelf--rank is-swap">
          {top10.map((it, i) => {
            const img = tmdbImg(it.backdropPath || it.poster, "w780");
            const inLib = libChecker(it);
            return (
              <div
                key={it.tmdbId}
                className="pdisc-rk"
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
                <span className="pdisc-rk-n" aria-hidden="true">{i + 1}</span>
                <div className="pdisc-rk-c">
                  <div className="pdisc-rk-card">
                    {img ? (
                      <img src={img} alt="" loading="lazy" draggable={false} />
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
                  </div>
                  <div className="pdisc-mini-info">
                    <div className="pdisc-mini-title">{it.title}</div>
                    <div className="pdisc-mini-meta">
                      {[it.year ? `${it.year} 年` : "", (it.genres || []).slice(0, 2).join(" / ")]
                        .filter(Boolean)
                        .join(" · ") || "—"}
                    </div>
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
