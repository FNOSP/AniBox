/* 观影概览 & 53 周活动热力图卡片：复用 src/lib/watchStats.ts 计算函数，并支持直接打开 WatchReport 年度报告。 */
import { useEffect, useMemo, useRef } from "react";
import { Sparkles as IcoSparkles } from "lucide-react";
import {
  buildHeat,
  fmtDay,
  fmtHours,
  heatLevel,
  type HistoryHeatDay,
  type YearReport,
} from "../../../lib/watchStats";

export function WatchOverviewCard({
  report,
  heatDays,
  onOpenReport,
}: {
  report: YearReport | null;
  heatDays: HistoryHeatDay[];
  onOpenReport: () => void;
}) {
  const heatScrollRef = useRef<HTMLDivElement | null>(null);
  const heat = useMemo(() => buildHeat(heatDays), [heatDays]);

  useEffect(() => {
    const el = heatScrollRef.current;
    if (!el) return;
    const id = requestAnimationFrame(() => {
      el.scrollLeft = el.scrollWidth;
    });
    return () => cancelAnimationFrame(id);
  }, [heat]);

  const doneRate = report && report.titles > 0 ? Math.round((report.finished / report.titles) * 100) : 0;

  return (
    <section className="dhub-card dhub-card-wide">
      <div className="dhub-card-hd">
        <h4>观影概览</h4>
        <button type="button" className="dhub-btn-ghost" onClick={onOpenReport}>
          <IcoSparkles size={13} />
          年度报告
        </button>
      </div>

      <div className="dhub-kpis">
        <div className="dhub-kpi">
          <b>{report ? fmtHours(report.totalMs) : "0"}</b>
          <span>本年小时</span>
        </div>
        <div className="dhub-kpi">
          <b>{report?.titles ?? 0}</b>
          <span>观看部数</span>
        </div>
        <div className="dhub-kpi">
          <b>{report?.activeDays ?? 0}</b>
          <span>活跃天数</span>
        </div>
        <div className="dhub-kpi">
          <b>{report?.maxStreak ?? 0}</b>
          <span>最长连续天</span>
        </div>
        <div className="dhub-kpi">
          <b>{doneRate}%</b>
          <span>看完率</span>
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
                  title={
                    cell.future
                      ? ""
                      : `${fmtDay(cell.date)}：${cell.count} 部`
                  }
                />
              ))}
            </div>
          ))}
        </div>
      </div>
    </section>
  );
}
