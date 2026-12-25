/* 观影记录页顶部统计卡 + GitHub 风格 53 周观影热力图
   独立 memo 组件隔离热力图 tooltip 悬停状态，避免鼠标划过 371 个方格时触发下方海报墙重渲染。 */
import { memo, useEffect, useMemo, useRef, useState } from "react";
import { buildHeat, fmtDay, heatLevel, type HistoryHeatDay } from "../../lib/watchStats";
import type { HistoryItem } from "./historyShared";

const WEEKDAY_LABELS = ["日", "一", "二", "三", "四", "五", "六"];

export const HistoryStatsAndHeat = memo(function HistoryStatsAndHeat({
  items,
  heatDays,
}: {
  items: HistoryItem[];
  heatDays: HistoryHeatDay[] | undefined;
}) {
  const heatWrapRef = useRef<HTMLDivElement | null>(null);
  const heatScrollRef = useRef<HTMLDivElement | null>(null);
  const [tip, setTip] = useState<{ x: number; y: number; text: string } | null>(null);

  const stats = useMemo(() => {
    const now = new Date();
    const monthStart = new Date(now.getFullYear(), now.getMonth(), 1).getTime();
    const dayMs = 86400000;
    const thirtyAgo = now.getTime() - 30 * dayMs;
    const activeDays = new Set<string>();
    for (const b of heatDays ?? []) {
      const d = new Date(b.y, b.m0, b.d);
      if (d.getTime() >= thirtyAgo) activeDays.add(`${b.y}-${b.m0}-${b.d}`);
    }
    let monthCount = 0;
    for (const it of items) {
      const ts = it.playedAt ?? 0;
      if (ts > 0 && ts >= monthStart) monthCount++;
    }
    const total = items.length;
    const doneN = items.filter((it) => (it.progress ?? 0) >= 1).length;
    return {
      activeDays: activeDays.size,
      monthCount,
      total,
      doneRate: total ? Math.round((doneN / total) * 100) : 0,
      doneN,
      watchingN: total - doneN,
    };
  }, [items, heatDays]);

  const heat = useMemo(() => buildHeat(heatDays ?? []), [heatDays]);

  // 热力图默认滚到最右（最近日期）
  useEffect(() => {
    const el = heatScrollRef.current;
    if (!el) return;
    const id = requestAnimationFrame(() => {
      el.scrollLeft = el.scrollWidth;
    });
    return () => cancelAnimationFrame(id);
  }, [heat]);

  return (
    <section className="hist-chart-split">
      <div className="hist-stats">
        <div className="hist-stats-title">观影活跃度</div>
        <div className="hist-stats-sub">
          共 {stats.total} 部 · 已看完 {stats.doneN} · 在看 {stats.watchingN} · {stats.activeDays} 天/30天活跃
        </div>
        <div className="hist-stat-row">
          <div>
            <div className="n">
              <b>{stats.activeDays}</b>
              <i>天</i>
            </div>
            <span>近30天</span>
          </div>
          <div>
            <div className="n">
              <b>{stats.monthCount}</b>
              <i>部</i>
            </div>
            <span>本月</span>
          </div>
          <div>
            <div className="n">
              <b>{stats.total}</b>
              <i>部</i>
            </div>
            <span>累计</span>
          </div>
          <div>
            <div className="n">
              <b>{stats.doneRate}</b>
              <i>%</i>
            </div>
            <span>看完率</span>
          </div>
        </div>
      </div>

      <div className="hist-heat">
        <div className="hist-heat-head">
          <div className="hist-heat-title-wrap">
            <div className="hist-heat-title">观影活动热力图</div>
            <div className="hist-heat-range">过去一年 · {heat.activeDays} 天有观看</div>
          </div>
          <div className="hist-heat-legend">
            少
            <span className="hist-hcell l1" />
            <span className="hist-hcell l2" />
            <span className="hist-hcell l3" />
            <span className="hist-hcell l4" />
            多
          </div>
        </div>
        <div className="hist-heat-body" ref={heatWrapRef}>
          <div className="hist-heat-days">
            {WEEKDAY_LABELS.map((d, i) => (
              <span key={d} className={i === 1 || i === 3 || i === 5 ? "show" : ""}>
                {d}
              </span>
            ))}
          </div>
          <div className="hist-heat-scroll" ref={heatScrollRef}>
            <div className="hist-heat-inner">
              <div className="hist-heat-months">
                {heat.months.map((m) => (
                  <span key={m.left} style={{ left: m.left }}>
                    {m.text}
                  </span>
                ))}
              </div>
              <div className="hist-heat-cols">
                {heat.weeks.map((wk, wi) => (
                  <div className="hist-heat-week" key={wi}>
                    {wk.map((cell) => {
                      const lv = cell.future ? -1 : heatLevel(cell.count);
                      const dayText = fmtDay(cell.date);
                      return (
                        <div
                          key={dayText}
                          className={`hist-hcell${cell.future ? " future" : lv > 0 ? ` l${lv}` : ""}`}
                          data-cnt={cell.count}
                          onMouseEnter={(e) => {
                            const wrap = heatWrapRef.current;
                            if (!wrap) return;
                            const r = (e.currentTarget as HTMLElement).getBoundingClientRect();
                            const wr = wrap.getBoundingClientRect();
                            setTip({
                              x: r.left - wr.left + r.width / 2,
                              y: r.top - wr.top - 6,
                              text: `${dayText} · ${cell.count > 0 ? `${cell.count} 部作品` : "未观看"}`,
                            });
                          }}
                          onMouseLeave={() => setTip(null)}
                        />
                      );
                    })}
                  </div>
                ))}
              </div>
            </div>
          </div>
          {tip && (
            <div className="hist-heat-tip show" style={{ left: tip.x, top: tip.y }}>
              {tip.text}
            </div>
          )}
        </div>
      </div>
    </section>
  );
});
