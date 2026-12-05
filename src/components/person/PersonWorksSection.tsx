/* 新版影院演职人员页 · 双分区作品列表：
 * 区块 1：「参演作品」（库内已有的，点击直达库内真实条目详情页）
 * 区块 2：「更多参演作品」（库内无的，支持电影/剧集轻量筛选与分段展开） */
import { useMemo, useState } from "react";
import type { PersonSource, PersonWork } from "../../types";
import { bucketOf, type WorkMediaFilter } from "./personModel";
import { PersonWorkCard } from "./PersonWorkCard";

const PAGE_STEP = 24;

export function PersonWorksSection({
  source,
  inLibrary,
  moreWorks,
  stockState,
  onOpenWork,
}: {
  source: PersonSource;
  inLibrary: PersonWork[];
  moreWorks: PersonWork[];
  stockState: "idle" | "loading" | "ok" | "fail";
  onOpenWork?: (w: PersonWork) => void;
}) {
  const [moreFilter, setMoreFilter] = useState<WorkMediaFilter>("all");
  const [moreLimit, setMoreLimit] = useState(PAGE_STEP);

  const moreCounts = useMemo(() => {
    let series = 0;
    let movie = 0;
    for (const w of moreWorks) {
      const b = bucketOf(w);
      if (b === "series") series += 1;
      else if (b === "movie") movie += 1;
    }
    return { total: moreWorks.length, series, movie };
  }, [moreWorks]);

  const showMoreTabs = moreCounts.series > 0 && moreCounts.movie > 0;
  const activeFilter: WorkMediaFilter = showMoreTabs ? moreFilter : "all";

  const filteredMore = useMemo(() => {
    if (activeFilter === "all") return moreWorks;
    return moreWorks.filter((w) => bucketOf(w) === activeFilter);
  }, [moreWorks, activeFilter]);

  const visibleMore = filteredMore.slice(0, moreLimit);
  const remainingMore = Math.max(0, filteredMore.length - visibleMore.length);
  const totalWorks = inLibrary.length + moreWorks.length;

  if (totalWorks === 0) {
    return (
      <section className="pp-section">
        <div className="pp-empty-card">
          暂无收录作品（{source === "bgm" ? "Bangumi" : "TMDB"}）
        </div>
      </section>
    );
  }

  return (
    <div className="pp-sections">
      {/* ── 分区一：参演作品（库内已有的） ── */}
      <section className="pp-section" aria-label="参演作品（库内已有）">
        <div className="pp-section-head">
          <div className="pp-section-head-l">
            <h2 className="pdt-heading">参演作品</h2>
            <span className="pp-section-badge is-library">
              {stockState === "loading"
                ? "检索媒体库…"
                : stockState === "ok"
                  ? `库内已有 ${inLibrary.length} 部`
                  : "媒体库"}
            </span>
          </div>
        </div>

        {stockState === "loading" ? (
          <div className="pp-grid pp-grid-sk" aria-hidden="true">
            {Array.from({ length: 5 }, (_, i) => (
              <div className="pp-sk-card-wrap" key={i}>
                <div className="pdt-sk pp-sk-poster" />
                <div className="pdt-sk pp-sk-line" />
              </div>
            ))}
          </div>
        ) : inLibrary.length > 0 ? (
          <div className="pp-grid">
            {inLibrary.map((w, i) => (
              <PersonWorkCard
                key={`lib-${w.libraryGuid ?? w.tmdbId ?? w.bgmId ?? w.title}-${i}`}
                work={w}
                index={i}
                owned
                onOpen={onOpenWork}
              />
            ))}
          </div>
        ) : (
          <div className="pp-empty-bar">
            {stockState === "fail" ? "媒体库未连接，暂无法匹配库内作品" : "当前媒体库暂无收录作品"}
          </div>
        )}
      </section>

      {/* ── 分区二：更多参演作品（库内无的） ── */}
      {moreWorks.length > 0 && (
        <section className="pp-section" aria-label="更多参演作品">
          <div className="pp-section-head">
            <div className="pp-section-head-l">
              <h2 className="pdt-heading">更多参演作品</h2>
              <span className="pp-section-badge">
                {stockState === "ok" ? `库内未收录 ${moreWorks.length} 部` : `${moreWorks.length} 部`}
              </span>
            </div>

            {showMoreTabs && (
              <div className="pdt-tabs-seg pp-filter-seg" role="tablist" aria-label="作品类型筛选">
                {(
                  [
                    { key: "all", label: "全部", count: moreCounts.total },
                    { key: "series", label: "剧集", count: moreCounts.series },
                    { key: "movie", label: "电影", count: moreCounts.movie },
                  ] as const
                ).map((t) => (
                  <button
                    key={t.key}
                    type="button"
                    role="tab"
                    aria-selected={activeFilter === t.key}
                    className={`pdt-tabs-btn pp-filter-btn${activeFilter === t.key ? " active" : ""}`}
                    onClick={() => {
                      setMoreFilter(t.key);
                      setMoreLimit(PAGE_STEP);
                    }}
                  >
                    <span>{t.label}</span>
                    <span className="pp-filter-n">{t.count}</span>
                  </button>
                ))}
              </div>
            )}
          </div>

          <div className="pp-grid">
            {visibleMore.map((w, i) => (
              <PersonWorkCard
                key={`more-${w.tmdbId ?? w.bgmId ?? w.title}-${i}`}
                work={w}
                index={i}
                owned={false}
                onOpen={onOpenWork}
              />
            ))}
          </div>

          {remainingMore > 0 && (
            <div className="pp-more-wrap">
              <button
                type="button"
                className="pp-more-btn"
                onClick={() => setMoreLimit((n) => n + PAGE_STEP)}
              >
                展开更多（剩余 {remainingMore} 部）
              </button>
            </div>
          )}
        </section>
      )}
    </div>
  );
}
