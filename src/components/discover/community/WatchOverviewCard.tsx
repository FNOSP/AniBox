/* 观影记录与统计中心（对标 WWPlayer 多周期统计仪表 + Trakt 最近观看时间流）：
   · 左栏：周期切换（近 30 天 / 本年度 / 全部）+ 核心 KPI + 53 周热力图 + 24 小时观影活跃时段柱图
   · 右栏：Trakt 风格最近观看记录流（海报 + 剧名与集号/完播进度 + 相对时间 + 星级徽标） */
import { useEffect, useMemo, useRef, useState } from "react";
import { Clock as IcoClock, Film as IcoFilm, Sparkles as IcoSparkles, Star as IcoStar } from "lucide-react";
import { imgUrl } from "../../../lib/images";
import {
  buildHeat,
  computePeriodStats,
  fmtDay,
  fmtHours,
  heatLevel,
  type HistoryHeatDay,
  type ReportResp,
  type WatchPeriodKey,
} from "../../../lib/watchStats";
import type { HistoryItem } from "../../history/WatchHistoryView";

const PERIODS: { key: WatchPeriodKey; label: string }[] = [
  { key: "30d", label: "近 30 天" },
  { key: "year", label: "本年度" },
  { key: "all", label: "全部" },
];

function fmtAgoShort(ts?: number): string {
  if (!ts || ts <= 0) return "已记录";
  const mins = Math.floor((Date.now() - ts) / 60_000);
  if (mins < 1) return "刚刚";
  if (mins < 60) return `${mins} 分钟前`;
  const hrs = Math.floor(mins / 60);
  if (hrs < 24) return `${hrs} 小时前`;
  const days = Math.floor(hrs / 24);
  if (days < 30) return `${days} 天前`;
  const d = new Date(ts);
  return `${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

export function WatchOverviewCard({
  rawReport,
  historyItems,
  heatDays,
  onOpenReport,
}: {
  rawReport: ReportResp | null;
  historyItems: HistoryItem[];
  heatDays: HistoryHeatDay[];
  onOpenReport: () => void;
}) {
  const [period, setPeriod] = useState<WatchPeriodKey>("year");
  const heatScrollRef = useRef<HTMLDivElement | null>(null);
  const heat = useMemo(() => buildHeat(heatDays), [heatDays]);

  const stats = useMemo(
    () =>
      computePeriodStats(
        rawReport?.events ?? [],
        rawReport?.days ?? [],
        historyItems,
        period,
      ),
    [rawReport, historyItems, period],
  );

  const recentStream = useMemo(() => {
    const copy = [...historyItems];
    copy.sort((a, b) => (b.playedAt ?? 0) - (a.playedAt ?? 0));
    return copy.slice(0, 6);
  }, [historyItems]);

  useEffect(() => {
    const el = heatScrollRef.current;
    if (!el) return;
    const id = requestAnimationFrame(() => {
      el.scrollLeft = el.scrollWidth;
    });
    return () => cancelAnimationFrame(id);
  }, [heat]);

  const maxHour = Math.max(...stats.hourBins, 1);
  const hasHourData = stats.hourBins.some((v) => v > 0);

  return (
    <section className="dhub-card dhub-card-wide dhub-watch-hub">
      <div className="dhub-card-hd dhub-watch-hd">
        <div className="dhub-watch-titlegrp">
          <h4>观影记录</h4>
          {stats.favorite && (
            <span className="dhub-fav-pill" title={`最常观看：${stats.favorite.title}`}>
              最常看：{stats.favorite.title}
            </span>
          )}
        </div>
        <div className="dhub-watch-ctls">
          <div className="dhub-mini-sw" role="tablist" aria-label="统计周期">
            {PERIODS.map((p) => (
              <button
                key={p.key}
                type="button"
                role="tab"
                aria-selected={period === p.key}
                className={period === p.key ? "on" : ""}
                onClick={() => setPeriod(p.key)}
              >
                {p.label}
              </button>
            ))}
          </div>
          <button type="button" className="dhub-btn-ghost" onClick={onOpenReport}>
            <IcoSparkles size={13} />
            年度报告
          </button>
        </div>
      </div>

      <div className="dhub-watch-split">
        {/* 左栏：KPI 指标 + 53 周热力图 + 24 小时时段分布 */}
        <div className="dhub-watch-left">
          <div className="dhub-kpis dhub-kpis-4">
            <div className="dhub-kpi">
              <b>{fmtHours(stats.totalMs)}</b>
              <span>观看小时</span>
            </div>
            <div className="dhub-kpi">
              <b>{stats.titles}</b>
              <span>剧集 {stats.shows} / 电影 {stats.movies}</span>
            </div>
            <div className="dhub-kpi">
              <b>{stats.activeDays}</b>
              <span>活跃天（连看 {stats.maxStreak} 天）</span>
            </div>
            <div className="dhub-kpi">
              <b>{stats.finishedRate}%</b>
              <span>看完率（{stats.finished} 部）</span>
            </div>
          </div>

          <div className="dhub-heat-wrap" ref={heatScrollRef}>
            <div className="dhub-heat-months">
              {heat.months.map((m) => (
                <span key={`${m.left}-${m.text}`} style={{ left: `${m.left}px` }}>
                  {m.text}
                </span>
              ))}
            </div>
            <div className="dhub-heat-grid">
              {heat.weeks.map((wk, wi) => (
                <div key={wi} className="dhub-heat-col">
                  {wk.map((cell, di) => (
                    <span
                      key={di}
                      className={`dhub-heat-cell lv${cell.future ? 0 : heatLevel(cell.count)}${cell.future ? " future" : ""}`}
                      title={cell.future ? "" : `${fmtDay(cell.date)}：观看 ${cell.count} 部`}
                    />
                  ))}
                </div>
              ))}
            </div>
          </div>

          <div className="dhub-hours-box">
            <div className="dhub-hours-hd">
              <span>24 小时活跃时段</span>
              <span>{hasHourData ? "按真实播放时段聚合" : "暂无时段样本"}</span>
            </div>
            <div className="dhub-hours-bars" aria-hidden="true">
              {stats.hourBins.map((val, h) => {
                const hPct = hasHourData ? Math.max(8, Math.round((val / maxHour) * 100)) : 12;
                return (
                  <div
                    key={h}
                    className={`dhub-hour-bar${val > 0 ? " on" : ""}`}
                    title={`${String(h).padStart(2, "0")}:00 时段`}
                  >
                    <i style={{ height: `${hPct}%` }} />
                  </div>
                );
              })}
            </div>
            <div className="dhub-hours-axis">
              <span>00:00</span>
              <span>06:00</span>
              <span>12:00</span>
              <span>18:00</span>
              <span>23:00</span>
            </div>
          </div>
        </div>

        {/* 右栏：Trakt 风格最近观看时间流 */}
        <div className="dhub-watch-right">
          <div className="dhub-stream-hd">
            <span>
              <IcoClock size={13} /> 最近观看动态
            </span>
            <span className="dhub-muted">共 {historyItems.length} 部记录</span>
          </div>

          {recentStream.length === 0 ? (
            <div className="dhub-stream-empty">
              播放任意剧集或电影后，这里将按时间线记录你的观影足迹
            </div>
          ) : (
            <div className="dhub-stream-list">
              {recentStream.map((it) => {
                const pct = Math.round(Math.min(1, Math.max(0, it.progress ?? 0)) * 100);
                const isDone = it.finished || pct >= 92;
                const epInfo =
                  it.episode ||
                  (it.episodeCount && it.episodeCount > 0 ? `已看 ${it.episodeCount} 集` : it.type === "Movie" ? "电影" : "剧集");
                return (
                  <div key={it.guid} className="dhub-stream-row">
                    <div className="dhub-stream-poster">
                      {it.poster ? (
                        <img src={imgUrl(it.poster)} alt="" loading="lazy" draggable={false} />
                      ) : (
                        <IcoFilm size={15} />
                      )}
                    </div>
                    <div className="dhub-stream-body">
                      <div className="dhub-stream-title">{it.title || "未知作品"}</div>
                      <div className="dhub-stream-sub">
                        <span>{epInfo}</span>
                        <span className={`dhub-stream-state${isDone ? " done" : ""}`}>
                          {isDone ? "已看完" : pct > 0 ? `${pct}%` : "在看"}
                        </span>
                      </div>
                      {pct > 0 && pct < 100 && (
                        <div className="dhub-stream-prog">
                          <i style={{ width: `${pct}%` }} />
                        </div>
                      )}
                    </div>
                    <div className="dhub-stream-side">
                      {it.myRating && it.myRating > 0 ? (
                        <span className="dhub-stream-star">
                          <IcoStar size={11} /> {it.myRating}
                        </span>
                      ) : null}
                      <span className="dhub-stream-time">{fmtAgoShort(it.playedAt)}</span>
                    </div>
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
