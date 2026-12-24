/* Trakt Web 同款 7 列周日历视图（对照 app.trakt.tv/calendar）：
   · 顶部：月份标题 + 本周项目数 + 视图切换（周网格 / 紧凑列表）+ 上一周/今天/下一周
   · 周网格：7 列（周一至周日），列头显示星期与日期数字；当天实心高亮圆圈 + 整列淡底突出 + 「接下来」指示线
   · 列内卡片：大圆角 2:3 竖版海报 + 左上「已在库」标签 + 底部磨砂时刻标签 + 图下两行（中文剧名 + 第X季 第Y集） */
import { useEffect, useState } from "react";
import { Film as IcoFilm } from "@/components/icons";
import { bgmImg, tmdbImg } from "../../../lib/images";

function SafePosterImg({ src, fallbackSrc }: { src: string; fallbackSrc?: string }) {
  const [cur, setCur] = useState(src);
  const [failed, setFailed] = useState(!src);

  useEffect(() => {
    setCur(src);
    setFailed(!src);
  }, [src]);

  if (failed || !cur) {
    return <span className="pdisc-ph"><IcoFilm size={20} /></span>;
  }
  return (
    <img
      src={cur}
      alt=""
      loading="lazy"
      draggable={false}
      onError={() => {
        if (fallbackSrc && cur !== fallbackSrc) {
          setCur(fallbackSrc);
        } else {
          setFailed(true);
        }
      }}
    />
  );
}

export type WeekCalendarEntry = {
  key: string;
  source: "library" | "trakt" | "bgm";
  tmdbId?: number;
  bgmId?: number;
  title: string;
  poster: string;
  backdropPath?: string;
  airIso: string;
  dayYmd: string;
  timeLabel: string;
  epLabel: string;
  episodeTitle: string;
  inLib: boolean;
  raw?: unknown;
};

function resolveEntryPoster(it: WeekCalendarEntry): { img: string; fb: string } {
  const p = (it.poster || "").trim();
  if (!p) return { img: "", fb: "" };
  if (it.source === "bgm" || /^https?:\/\//i.test(p)) {
    return { img: bgmImg(p), fb: "" };
  }
  return { img: tmdbImg(p, "w500"), fb: tmdbImg(p, "w342") };
}

const WD_NAMES = ["周日", "周一", "周二", "周三", "周四", "周五", "周六"];
const CN_MONTHS = ["一月", "二月", "三月", "四月", "五月", "六月", "七月", "八月", "九月", "十月", "十一月", "十二月"];

function toYmd(d: Date): string {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

export function TraktWeekCalendar({
  weekStart,
  items,
  loading,
  viewMode,
  onOpenEntry,
}: {
  weekStart: Date;
  items: WeekCalendarEntry[];
  loading: boolean;
  viewMode: "week" | "list";
  onOpenEntry: (entry: WeekCalendarEntry) => void;
}) {
  const today = new Date();
  const todayYmd = toYmd(today);
  const nowMs = today.getTime();

  const days = Array.from({ length: 7 }, (_, i) => {
    const d = new Date(weekStart);
    d.setDate(d.getDate() + i);
    const ymd = toYmd(d);
    const dayItems = items
      .filter((it) => it.dayYmd === ymd)
      .sort((a, b) => a.airIso.localeCompare(b.airIso));
    return {
      date: d,
      ymd,
      wd: WD_NAMES[d.getDay()],
      num: d.getDate(),
      isToday: ymd === todayYmd,
      items: dayItems,
    };
  });

  if (loading && items.length === 0) {
    return (
      <div className="tcal-grid">
        {days.map((d) => (
          <div key={d.ymd} className={`tcal-col${d.isToday ? " today" : ""}`}>
            <div className="tcal-col-hd">
              <span className="tcal-col-wd">{d.wd}</span>
              <span className="tcal-col-num">{d.num}</span>
            </div>
            <div className="tcal-skel-card" aria-hidden="true" />
            <div className="tcal-skel-card" aria-hidden="true" />
          </div>
        ))}
      </div>
    );
  }

  if (viewMode === "list") {
    const nonEmpty = days.filter((d) => d.items.length > 0);
    if (nonEmpty.length === 0) {
      return <div className="dhub-empty">本周暂无更新条目</div>;
    }
    return (
      <div className="tcal-list-view">
        {nonEmpty.map((d) => (
          <div key={d.ymd} className={`tcal-list-day${d.isToday ? " today" : ""}`}>
            <div className="tcal-list-dayhd">
              <span className="tcal-list-badge">{d.isToday ? "今天" : d.wd}</span>
              <b>
                {d.date.getMonth() + 1}月{d.num}日
              </b>
              <span className="dhub-sec-cnt">{d.items.length} 项</span>
            </div>
            <div className="ptrack-cal-grid">
              {d.items.map((it) => {
                const { img, fb } = resolveEntryPoster(it);
                return (
                  <div
                    key={it.key}
                    className="ptrack-cal-item"
                    role="button"
                    tabIndex={0}
                    onClick={() => onOpenEntry(it)}
                    onKeyDown={(e) => {
                      if (e.key === "Enter" || e.key === " ") {
                        e.preventDefault();
                        onOpenEntry(it);
                      }
                    }}
                  >
                    <span className="ptrack-cal-poster">
                      <SafePosterImg src={img} fallbackSrc={fb} />
                    </span>
                    <div className="ptrack-cal-info">
                      <b>{it.title}</b>
                      <small>
                        {it.timeLabel ? `${it.timeLabel} ` : ""}
                        {it.episodeTitle || it.epLabel}
                      </small>
                    </div>
                    {it.epLabel && <span className="ptrack-cr-ep">{it.epLabel}</span>}
                  </div>
                );
              })}
            </div>
          </div>
        ))}
      </div>
    );
  }

  return (
    <div className="tcal-grid">
      {days.map((d) => {
        // 判断今天里「接下来（未到点）」的插入位置
        let nextIdx = -1;
        if (d.isToday && d.items.length > 0) {
          nextIdx = d.items.findIndex((it) => {
            const t = Date.parse(it.airIso);
            return !Number.isNaN(t) && t >= nowMs;
          });
        }
        return (
          <div key={d.ymd} className={`tcal-col${d.isToday ? " today" : ""}`}>
            <div className="tcal-col-hd">
              <span className="tcal-col-wd">{d.wd}</span>
              <span className="tcal-col-num">{d.num}</span>
            </div>

            <div className="tcal-col-cards">
              {d.items.map((it, idx) => {
                const { img, fb } = resolveEntryPoster(it);
                return (
                  <div key={it.key} className="tcal-card-slot">
                    {d.isToday && idx === nextIdx && (
                      <div className="tcal-next-line" aria-label="接下来更新">
                        <i />
                        <span />
                        <b>接下来</b>
                      </div>
                    )}
                    <div
                      className="tcal-card"
                      role="button"
                      tabIndex={0}
                      onClick={() => onOpenEntry(it)}
                      onKeyDown={(e) => {
                        if (e.key === "Enter" || e.key === " ") {
                          e.preventDefault();
                          onOpenEntry(it);
                        }
                      }}
                    >
                      <div className="tcal-poster">
                        <SafePosterImg src={img} fallbackSrc={fb} />
                        {it.inLib && <span className="pdisc-lib-tag">已在库</span>}
                        {(it.timeLabel || it.source === "trakt" || it.source === "library") && (
                          <span className="tcal-time-pill">
                            <span>{it.timeLabel || "已更新"}</span>
                            <i className="tcal-pill-dot" aria-hidden="true" />
                            <em className="tcal-new-tag">新</em>
                          </span>
                        )}
                      </div>
                      <div className="tcal-meta">
                        <div className="tcal-title">{it.title}</div>
                        <div className="tcal-sub">{it.epLabel || it.episodeTitle || "新集"}</div>
                      </div>
                    </div>
                  </div>
                );
              })}
              {d.items.length === 0 && <div className="tcal-col-empty" />}
            </div>
          </div>
        );
      })}
    </div>
  );
}

export function formatWeekHeader(weekStart: Date): { monthLabel: string; year: string } {
  const mid = new Date(weekStart);
  mid.setDate(mid.getDate() + 3);
  return {
    monthLabel: CN_MONTHS[mid.getMonth()],
    year: String(mid.getFullYear()),
  };
}
