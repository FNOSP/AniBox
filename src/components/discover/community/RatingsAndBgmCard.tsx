/* 追番状态环形图（Bangumi）与 1–5 星评分分布柱状图卡片（本机/社区评分 + Trakt 评分统计智能联动）。 */
import { useEffect, useState } from "react";
import { Star as IcoStar } from "@/components/icons";
import { BGAC_TYPES, type BgmCollectStats } from "../BgmAccountCard";
import type { TraktUserStats } from "../../../lib/trakt";

export function RatingsAndBgmCard({
  bgmBound,
  bgmStats,
  localRatingBins,
  traktStats,
}: {
  bgmBound: boolean;
  bgmStats: BgmCollectStats;
  localRatingBins: number[];
  traktStats: TraktUserStats | null;
}) {
  const localSum = localRatingBins.reduce((s, n) => s + n, 0);
  const traktSum = traktStats ? traktStats.ratingDist.reduce((s, n) => s + n, 0) : 0;
  const [source, setSource] = useState<"local" | "trakt">("local");

  // 若本机尚无评分而 Trakt 已有评分，自动切至有数据的一侧，避免默认展示一排 0
  useEffect(() => {
    if (localSum === 0 && traktSum > 0) {
      setSource("trakt");
    }
  }, [localSum, traktSum]);

  const bgmTotal = Math.max(0, Number(bgmStats.total ?? 0));
  let acc = 0;
  const rOut = 34;
  const rIn = 23;
  const cx = 40;
  const cy = 40;
  const pt = (r: number, deg: number) => {
    const rad = (deg * Math.PI) / 180;
    return [cx + r * Math.sin(rad), cy - r * Math.cos(rad)] as const;
  };
  const segs = BGAC_TYPES.map((t) => {
    const n = Number(bgmStats.byType?.[String(t.k)] ?? 0);
    const frac = bgmTotal > 0 ? n / bgmTotal : 0;
    const seg = { ...t, n, frac, a0: acc, a1: acc + frac };
    acc += frac;
    return seg;
  });

  const sectorPath = (a0: number, a1: number) => {
    if (a1 - a0 >= 0.999) a1 = a0 + 0.999;
    const d0 = -90 + a0 * 360;
    const d1 = -90 + a1 * 360;
    const [x0, y0] = pt(rOut, d0);
    const [x1, y1] = pt(rOut, d1);
    const [x2, y2] = pt(rIn, d1);
    const [x3, y3] = pt(rIn, d0);
    const large = d1 - d0 > 180 ? 1 : 0;
    return `M${x0.toFixed(2)},${y0.toFixed(2)}A${rOut},${rOut} 0 ${large} 1 ${x1.toFixed(2)},${y1.toFixed(2)}L${x2.toFixed(2)},${y2.toFixed(2)}A${rIn},${rIn} 0 ${large} 0 ${x3.toFixed(2)},${y3.toFixed(2)}Z`;
  };

  const bins = source === "trakt" && traktStats ? traktStats.ratingDist : localRatingBins;
  const maxBin = Math.max(...bins, 1);
  const ratingSum = bins.reduce((s, n) => s + n, 0);
  const avgScore =
    ratingSum > 0
      ? (bins.reduce((s, n, idx) => s + n * (idx + 1), 0) / ratingSum).toFixed(1)
      : "";

  return (
    <section className="dhub-card">
      <div className="dhub-split-stats">
        <div className="dhub-subcol">
          <div className="dhub-card-hd">
            <h4>追番状态</h4>
            <span className="dhub-muted">{bgmBound ? `${bgmTotal} 部` : "未连接"}</span>
          </div>
          <div className="dhub-donut-box">
            <svg viewBox="0 0 80 80" className="dhub-donut-svg" aria-hidden="true">
              <circle cx={cx} cy={cy} r={(rOut + rIn) / 2} fill="none" stroke="var(--line)" strokeWidth={rOut - rIn} />
              {bgmTotal > 0 &&
                segs.map(
                  (s) =>
                    s.frac > 0 && (
                      <path key={s.k} d={sectorPath(s.a0, s.a1)} fill={s.color} />
                    ),
                )}
              <text x={cx} y={cy + 1} textAnchor="middle" dominantBaseline="central" className="dhub-donut-num">
                {bgmTotal}
              </text>
            </svg>
            <div className="dhub-legend">
              {segs.map((s) => (
                <div key={s.k} className="dhub-legend-row">
                  <i style={{ background: s.color }} />
                  <span>{s.label}</span>
                  <b>{s.n}</b>
                </div>
              ))}
            </div>
          </div>
        </div>

        <div className="dhub-subcol">
          <div className="dhub-card-hd">
            <div className="dhub-watch-titlegrp">
              <h4>评分分布</h4>
              {avgScore && (
                <span className="dhub-avg-badge">
                  <IcoStar size={11} /> 均分 {avgScore}
                </span>
              )}
            </div>
            {traktStats && (
              <div className="dhub-mini-sw">
                <button
                  type="button"
                  className={source === "local" ? "on" : ""}
                  onClick={() => setSource("local")}
                >
                  我的
                </button>
                <button
                  type="button"
                  className={source === "trakt" ? "on" : ""}
                  onClick={() => setSource("trakt")}
                >
                  Trakt
                </button>
              </div>
            )}
          </div>

          {ratingSum === 0 ? (
            <div className="dhub-rating-empty">
              在作品详情页或社区动态中打分后，这里将汇总你的星级偏好
            </div>
          ) : (
            <div className="dhub-bars">
              {[4, 3, 2, 1, 0].map((idx) => {
                const n = bins[idx] ?? 0;
                const pct = Math.max(6, Math.round((n / maxBin) * 100));
                return (
                  <div key={idx} className="dhub-bar-row">
                    <span className="dhub-bar-star">{idx + 1}★</span>
                    <div className="dhub-bar-track">
                      <span style={{ width: n > 0 ? `${pct}%` : "0%", opacity: n > 0 ? 1 : 0 }} />
                    </div>
                    <b className="dhub-bar-cnt">{n}</b>
                  </div>
                );
              })}
            </div>
          )}
        </div>
      </div>
    </section>
  );
}
