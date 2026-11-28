/* Trakt 同款右侧迷你月历侧栏：
   · < / > 切换月份 + 今天快捷跳转
   · 6 行 × 7 列（周一至周日）月历网格，当前选中周整行用圆角边框胶囊高亮
   · 今天显示实心高亮圆点，点击任意日期跳转到对应那一周
   · 下方内置数据源筛选（全部 / Trakt 追剧 / Bangumi 新番）与同步刷新入口 */
import { useMemo, useState } from "react";
import { ChevronLeft as IcoLeft, ChevronRight as IcoRight, RefreshCw as IcoRefresh } from "lucide-react";

export type CalSourceFilter = "all" | "trakt" | "bgm";

const WD_HEADS = ["周一", "周二", "周三", "周四", "周五", "周六", "周日"];

function toYmd(d: Date): string {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

/** 取指定日期所在周的周一（本地时区） */
export function mondayOf(d: Date): Date {
  const out = new Date(d.getFullYear(), d.getMonth(), d.getDate());
  const dow = out.getDay(); // 0=周日 .. 6=周六
  const diff = dow === 0 ? -6 : 1 - dow;
  out.setDate(out.getDate() + diff);
  return out;
}

export function MiniMonthCalendar({
  weekStart,
  onPickDate,
  onJumpToday,
  sourceFilter,
  onSourceChange,
  traktConnected,
  syncBusy,
  refreshBusy,
  onSyncHistory,
  onRefresh,
}: {
  weekStart: Date;
  onPickDate: (d: Date) => void;
  onJumpToday: () => void;
  sourceFilter: CalSourceFilter;
  onSourceChange: (f: CalSourceFilter) => void;
  traktConnected: boolean;
  syncBusy: boolean;
  refreshBusy: boolean;
  onSyncHistory: () => void;
  onRefresh: () => void;
}) {
  const [cursorMonth, setCursorMonth] = useState(
    () => new Date(weekStart.getFullYear(), weekStart.getMonth(), 1),
  );

  const todayYmd = toYmd(new Date());
  const weekStartYmd = toYmd(weekStart);
  const weekEnd = new Date(weekStart);
  weekEnd.setDate(weekEnd.getDate() + 6);
  const weekEndYmd = toYmd(weekEnd);

  // 构建 6 周 × 7 天网格（周一对齐）
  const weeks = useMemo(() => {
    const firstOfMonth = new Date(cursorMonth.getFullYear(), cursorMonth.getMonth(), 1);
    const gridStart = mondayOf(firstOfMonth);
    const rows: {
      rowStartYmd: string;
      inSelectedWeek: boolean;
      cells: { date: Date; ymd: string; day: number; inMonth: boolean; isToday: boolean }[];
    }[] = [];

    const cur = new Date(gridStart);
    for (let w = 0; w < 6; w++) {
      const cells = [];
      for (let i = 0; i < 7; i++) {
        const ymd = toYmd(cur);
        cells.push({
          date: new Date(cur),
          ymd,
          day: cur.getDate(),
          inMonth: cur.getMonth() === cursorMonth.getMonth(),
          isToday: ymd === todayYmd,
        });
        cur.setDate(cur.getDate() + 1);
      }
      const rowContainsSelected = cells.some((c) => c.ymd >= weekStartYmd && c.ymd <= weekEndYmd);
      rows.push({
        rowStartYmd: cells[0].ymd,
        inSelectedWeek: rowContainsSelected,
        cells,
      });
    }
    return rows;
  }, [cursorMonth, todayYmd, weekStartYmd, weekEndYmd]);

  const shiftMonth = (delta: number) => {
    setCursorMonth((m) => new Date(m.getFullYear(), m.getMonth() + delta, 1));
  };

  const monthTitle = `${cursorMonth.getFullYear()}年${cursorMonth.getMonth() + 1}月`;

  return (
    <aside className="tcal-side">
      <div className="tcal-side-card">
        <div className="tcal-side-hd">
          <span className="tcal-side-title">{monthTitle}</span>
          <div className="tcal-side-nav">
            <button
              type="button"
              className="tcal-mini-btn"
              onClick={() => shiftMonth(-1)}
              aria-label="上一月"
            >
              <IcoLeft size={14} />
            </button>
            <button
              type="button"
              className="tcal-mini-btn"
              onClick={() => shiftMonth(1)}
              aria-label="下一月"
            >
              <IcoRight size={14} />
            </button>
            <button
              type="button"
              className="tcal-today-btn"
              onClick={() => {
                const now = new Date();
                setCursorMonth(new Date(now.getFullYear(), now.getMonth(), 1));
                onJumpToday();
              }}
            >
              今天
            </button>
          </div>
        </div>

        <div className="tcal-mini-wds">
          {WD_HEADS.map((w) => (
            <span key={w}>{w}</span>
          ))}
        </div>

        <div className="tcal-mini-grid">
          {weeks.map((wk) => (
            <div
              key={wk.rowStartYmd}
              className={`tcal-mini-row${wk.inSelectedWeek ? " is-week" : ""}`}
            >
              {wk.cells.map((c) => (
                <button
                  key={c.ymd}
                  type="button"
                  className={`tcal-mini-day${c.inMonth ? "" : " dim"}${c.isToday ? " today" : ""}`}
                  onClick={() => {
                    setCursorMonth(new Date(c.date.getFullYear(), c.date.getMonth(), 1));
                    onPickDate(c.date);
                  }}
                >
                  {c.day}
                </button>
              ))}
            </div>
          ))}
        </div>

        <div className="tcal-side-filter">
          <span className="tcal-side-label">日历筛选</span>
          <div className="tcal-filter-pills">
            {(
              [
                { key: "all", label: "全部" },
                { key: "trakt", label: "Trakt" },
                { key: "bgm", label: "Bangumi" },
              ] as const
            ).map((opt) => (
              <button
                key={opt.key}
                type="button"
                className={`tcal-fpill${sourceFilter === opt.key ? " on" : ""}`}
                onClick={() => onSourceChange(opt.key)}
              >
                {opt.label}
              </button>
            ))}
          </div>
        </div>

        {traktConnected && (
          <div className="tcal-side-acts">
            <button
              type="button"
              className="dhub-btn-ghost tcal-full-btn"
              disabled={syncBusy}
              onClick={onSyncHistory}
            >
              <IcoRefresh size={13} className={syncBusy ? "hist-sync-spin" : ""} />
              同步媒体库到 Trakt
            </button>
            <button
              type="button"
              className="dhub-btn-ghost"
              disabled={refreshBusy}
              onClick={onRefresh}
              title="刷新本周日历"
              aria-label="刷新本周日历"
            >
              <IcoRefresh size={13} className={refreshBusy ? "hist-sync-spin" : ""} />
            </button>
          </div>
        )}
      </div>
    </aside>
  );
}
