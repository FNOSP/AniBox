/* 发现页「追剧」：已按用户要求去掉「接着看 / 续播点」，改为 Trakt Web 同款 7 列追剧周日历 + 右侧迷你月历：
   · 左侧主区：月份头栏 + 本周条目数 + < 今天 > 切周 + 周视图/列表切换 + 7 列海报网格（当天高亮列 + 接下来分割线）
   · 右侧栏：迷你月历（当前选中周整行框选、今天实心圆点、点击任意日期跳转）+ 数据源筛选（全部/Trakt/Bangumi）+ 同步
   · 融合数据：Trakt 按周日历 + Bangumi 每日新番；未连 Trakt 时可一键连接并仍可用 Bangumi 日历
   · 下方：想看清单（若非空）+ Bangumi 正在追书架 */
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  CalendarDays as IcoCal,
  ChevronLeft as IcoLeft,
  ChevronRight as IcoRight,
  Film as IcoFilm,
  LayoutGrid as IcoGrid,
  LayoutList as IcoList,
  Link2 as IcoLink,
  X as IcoX,
} from "lucide-react";
import { bgmImg, tmdbImg } from "../../../lib/images";
import {
  fetchTraktCalendarWeek,
  fetchTraktStatus,
  fetchTraktTracking,
  syncTraktHistory,
  toggleTraktWatch,
  type TraktCalendarItem,
  type TraktStatus,
  type TraktWatchlistItem,
} from "../../../lib/trakt";
import { libHasTitle, normTitle, resolveLibItem, useLibIndex } from "../../../hooks/useLibIndex";
import { useRefresh } from "../../../hooks/useRefresh";
import type { BgmCalendarDay, BgmCalendarItem, MediaItem, TmdbDiscoverItem } from "../../../types";
import type { BgmWatchCover } from "../BgmAccountCard";
import { localDay } from "../shared";
import { MiniMonthCalendar, mondayOf, type CalSourceFilter } from "./MiniMonthCalendar";
import { TraktConnectModal } from "./TraktConnectModal";
import { TraktWeekCalendar, formatWeekHeader, type WeekCalendarEntry } from "./TraktWeekCalendar";

function toYmd(d: Date): string {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

function fmtTime12(iso: string): string {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return "";
  const h = d.getHours();
  const m = String(d.getMinutes()).padStart(2, "0");
  const period = h >= 12 ? "下午" : "上午";
  const h12 = h % 12 || 12;
  return `${period} ${h12}:${m}`;
}

function epLabelCN(season: number, episode: number): string {
  if (!season && !episode) return "";
  if (season > 0 && episode > 0) return `第${season}季 第${episode}集`;
  if (episode > 0) return `第${episode}集`;
  return `第${season}季`;
}

export function TrackingPane({
  active,
  onOpenDetail,
  onOpenBgm,
  onOpenLib,
}: {
  active: boolean;
  onOpenDetail: (it: TmdbDiscoverItem, mediaType: "tv" | "movie") => void;
  onOpenBgm: (it: BgmCalendarItem) => void;
  onOpenLib: (item: MediaItem) => void;
}) {
  const lib = useLibIndex(active);
  const [status, setStatus] = useState<TraktStatus | null>(null);
  const [weekStart, setWeekStart] = useState<Date>(() => mondayOf(new Date()));
  const [viewMode, setViewMode] = useState<"week" | "list">("week");
  const [sourceFilter, setSourceFilter] = useState<CalSourceFilter>("all");
  const [traktItems, setTraktItems] = useState<TraktCalendarItem[]>([]);
  const [bgmDays, setBgmDays] = useState<BgmCalendarDay[]>([]);
  const [bgmWatching, setBgmWatching] = useState<{ id: string; kind: number; name: string }[]>([]);
  const [watchlist, setWatchlist] = useState<TraktWatchlistItem[]>([]);
  const [bgmWatch, setBgmWatch] = useState<BgmWatchCover[]>([]);
  const [busy, setBusy] = useState(false);
  const [syncBusy, setSyncBusy] = useState(false);
  const [syncNote, setSyncNote] = useState("");
  const [err, setErr] = useState("");
  const [connectOpen, setConnectOpen] = useState(false);

  const wlShelfRef = useRef<HTMLDivElement | null>(null);
  const bgmShelfRef = useRef<HTMLDivElement | null>(null);
  const { tick: refreshTick, reportBusy } = useRefresh();
  const [lastTick, setLastTick] = useState(refreshTick);

  const weekStartStr = toYmd(weekStart);

  const loadBase = useCallback(async (force = false) => {
    try {
      const [st, bgmW, bgmCal, bgmStats] = await Promise.all([
        fetchTraktStatus().catch(() => null),
        invoke<{ items?: BgmWatchCover[] }>("bgm_watching_covers", { limit: 18 }).catch(() => ({ items: [] })),
        invoke<{ days?: BgmCalendarDay[] }>("bgm_calendar", { force, noEtag: false, day: localDay() }).catch(() => ({ days: [] })),
        invoke<{ list?: { id: string; kind: number; name: string }[] }>("bgm_collect_stats").catch(() => ({ list: [] })),
      ]);
      setBgmWatch(Array.isArray(bgmW?.items) ? bgmW.items : []);
      setBgmDays(Array.isArray(bgmCal?.days) ? bgmCal.days : []);
      setBgmWatching(Array.isArray(bgmStats?.list) ? bgmStats.list.filter((e) => e.kind === 3) : []);
      if (st) {
        setStatus(st);
        if (st.connected) {
          fetchTraktTracking(force)
            .then((ov) => setWatchlist(ov.watchlist ?? []))
            .catch(() => {});
        } else {
          setWatchlist([]);
        }
      }
    } catch {
      /* ignore */
    }
  }, []);

  const loadWeek = useCallback(
    async (startStr: string, force = false) => {
      if (!status?.connected) {
        setTraktItems([]);
        return;
      }
      setBusy(true);
      setErr("");
      try {
        // Trakt API 接收 UTC 起始日；提前 1 天拉 9 天再按本地日期过滤，避免 UTC+8 边缘时区漏片
        const d = new Date(`${startStr}T00:00:00`);
        d.setDate(d.getDate() - 1);
        const queryStart = toYmd(d);
        const res = await fetchTraktCalendarWeek(queryStart, 9, force);
        setTraktItems(Array.isArray(res?.items) ? res.items : []);
      } catch (e) {
        setErr(String(e));
      } finally {
        setBusy(false);
      }
    },
    [status?.connected],
  );

  useEffect(() => {
    if (!active) return;
    void loadBase(false);
  }, [active, loadBase]);

  useEffect(() => {
    if (!active || !status) return;
    void loadWeek(weekStartStr, false);
  }, [active, status, weekStartStr, loadWeek]);

  useEffect(() => {
    if (!active || refreshTick === lastTick) return;
    setLastTick(refreshTick);
    reportBusy("tracking", true);
    void Promise.all([loadBase(true), loadWeek(weekStartStr, true)]).finally(() =>
      reportBusy("tracking", false),
    );
  }, [active, refreshTick, lastTick, weekStartStr, loadBase, loadWeek, reportBusy]);

  // 合并本周正在追的剧集（Trakt 我的日历 + Bangumi 正在追<kind=3>，绝不显示未追的公开全表）
  const weekEntries = useMemo<WeekCalendarEntry[]>(() => {
    const start = new Date(weekStart);
    const end = new Date(weekStart);
    end.setDate(end.getDate() + 6);
    const minYmd = toYmd(start);
    const maxYmd = toYmd(end);

    const out: WeekCalendarEntry[] = [];
    const seenPerDay = new Set<string>();

    if (sourceFilter !== "bgm" && status?.connected) {
      for (const c of traktItems) {
        const dt = new Date(c.firstAired);
        const dayYmd = Number.isNaN(dt.getTime()) ? c.firstAired.slice(0, 10) : toYmd(dt);
        if (dayYmd < minYmd || dayYmd > maxYmd) continue;
        const norm = normTitle(c.title);
        if (norm) seenPerDay.add(`${dayYmd}|${norm}`);
        out.push({
          key: `tr-${c.tmdbId}-${c.season}-${c.episode}-${dayYmd}`,
          source: "trakt",
          tmdbId: c.tmdbId,
          title: c.title,
          poster: c.poster,
          backdropPath: c.backdropPath,
          airIso: c.firstAired,
          dayYmd,
          timeLabel: fmtTime12(c.firstAired),
          epLabel: epLabelCN(c.season, c.episode),
          episodeTitle: c.episodeTitle,
          inLib: !!resolveLibItem(lib.byTitle, c.title),
        });
      }
    }

    if (sourceFilter !== "trakt" && bgmWatching.length > 0) {
      const subIds = new Set(bgmWatching.map((e) => e.id));
      const subNames = new Set(bgmWatching.map((e) => normTitle(e.name)).filter(Boolean));
      const nowMonday = mondayOf(new Date());
      if (toYmd(nowMonday) === minYmd || sourceFilter === "bgm") {
        for (const dayGroup of bgmDays) {
          const offset = dayGroup.id - 1;
          if (offset < 0 || offset > 6) continue;
          const d = new Date(weekStart);
          d.setDate(d.getDate() + offset);
          const dayYmd = toYmd(d);
          for (const it of dayGroup.items ?? []) {
            const title = it.name_cn || it.name;
            const isFollowing =
              subIds.has(String(it.id)) ||
              libHasTitle(subNames, title) ||
              (!!it.name && libHasTitle(subNames, it.name));
            if (!isFollowing) continue;
            const norm = normTitle(title);
            if (norm && seenPerDay.has(`${dayYmd}|${norm}`)) continue;
            if (norm) seenPerDay.add(`${dayYmd}|${norm}`);
            out.push({
              key: `bgm-${it.id}-${dayYmd}`,
              source: "bgm",
              bgmId: it.id,
              title,
              poster: it.cover || "",
              airIso: `${dayYmd}T12:00:00`,
              dayYmd,
              timeLabel: "",
              epLabel: "新番更新",
              episodeTitle: "",
              inLib:
                !!resolveLibItem(lib.byTitle, title) ||
                (!!it.name && !!resolveLibItem(lib.byTitle, it.name)),
              raw: it,
            });
          }
        }
      }
    }

    return out;
  }, [weekStart, sourceFilter, status?.connected, traktItems, bgmDays, bgmWatching, lib.byTitle]);

  const openCalendarEntry = (entry: WeekCalendarEntry) => {
    const hit = resolveLibItem(lib.byTitle, entry.title);
    if (hit) {
      onOpenLib(hit);
      return;
    }
    if (entry.source === "bgm" && entry.raw) {
      onOpenBgm(entry.raw as BgmCalendarItem);
      return;
    }
    if (entry.tmdbId) {
      onOpenDetail(
        {
          tmdbId: entry.tmdbId,
          title: entry.title,
          originalTitle: "",
          year: "",
          date: entry.dayYmd,
          state: "airing",
          rating: 0,
          votes: 0,
          popularity: 0,
          poster: entry.poster,
          backdropPath: entry.backdropPath || "",
          genres: [],
          overview: "",
        },
        "tv",
      );
    }
  };

  const shiftWeek = (deltaWeeks: number) => {
    setWeekStart((prev) => {
      const next = new Date(prev);
      next.setDate(next.getDate() + deltaWeeks * 7);
      return next;
    });
  };

  const runHistorySync = async () => {
    setSyncBusy(true);
    setSyncNote("");
    try {
      const r = await syncTraktHistory();
      setSyncNote(`已同步电影 ${r.addedMovies} 部 剧集 ${r.addedEpisodes} 集`);
      await loadWeek(weekStartStr, true);
    } catch (e) {
      setSyncNote(String(e));
    } finally {
      setSyncBusy(false);
    }
  };

  const removeWatchlist = async (mediaType: "tv" | "movie", tmdbId: number) => {
    setWatchlist((prev) => prev.filter((w) => !(w.mediaType === mediaType && w.tmdbId === tmdbId)));
    try {
      await toggleTraktWatch(mediaType, tmdbId, false);
    } catch (e) {
      setErr(String(e));
    }
  };

  const { monthLabel, year } = formatWeekHeader(weekStart);

  return (
    <div className="dhub-scroll pdisc-scroll">
      <div className="pdisc-flow tcal-page">
        {/* 主区 + 右侧迷你月历双栏（对齐 Trakt Web 日历） */}
        <div className="tcal-layout">
          <div className="tcal-main">
            <header className="tcal-head">
              <div className="tcal-head-l">
                <h2 className="tcal-month">
                  {monthLabel} <span>{year}</span>
                </h2>
                <span className="tcal-count">本周 {weekEntries.length} 个项目</span>
                {syncNote && <span className="ptrack-hero-note">{syncNote}</span>}
              </div>

              <div className="tcal-head-r">
                {!status?.connected && (
                  <button
                    type="button"
                    className="pl-solid pl-h-sm"
                    onClick={() => setConnectOpen(true)}
                  >
                    <IcoLink size={13} />
                    连接 Trakt
                  </button>
                )}

                <div className="tcal-week-nav">
                  <button
                    type="button"
                    className="tcal-mini-btn"
                    onClick={() => shiftWeek(-1)}
                    aria-label="上一周"
                  >
                    <IcoLeft size={14} />
                  </button>
                  <button
                    type="button"
                    className="tcal-today-btn"
                    onClick={() => setWeekStart(mondayOf(new Date()))}
                  >
                    本周
                  </button>
                  <button
                    type="button"
                    className="tcal-mini-btn"
                    onClick={() => shiftWeek(1)}
                    aria-label="下一周"
                  >
                    <IcoRight size={14} />
                  </button>
                </div>

                <div className="tcal-view-sw" role="group" aria-label="日历视图">
                  <button
                    type="button"
                    className={viewMode === "week" ? "on" : ""}
                    onClick={() => setViewMode("week")}
                    title="周网格"
                  >
                    <IcoGrid size={14} />
                  </button>
                  <button
                    type="button"
                    className={viewMode === "list" ? "on" : ""}
                    onClick={() => setViewMode("list")}
                    title="列表"
                  >
                    <IcoList size={14} />
                  </button>
                </div>
              </div>
            </header>

            {err && <div className="set-warn cv2-warn">{err}</div>}

            {!status?.connected && sourceFilter === "trakt" ? (
              <div className="dhub-empty tcal-need-trakt">
                <IcoCal size={18} />
                <span>连接 Trakt 账号后即可查看你的个人追剧周日历</span>
                <button type="button" className="pl-solid pl-h-sm" onClick={() => setConnectOpen(true)}>
                  立即连接
                </button>
              </div>
            ) : (
              <TraktWeekCalendar
                weekStart={weekStart}
                items={weekEntries}
                loading={busy}
                viewMode={viewMode}
                onOpenEntry={openCalendarEntry}
              />
            )}
          </div>

          <MiniMonthCalendar
            weekStart={weekStart}
            onPickDate={(d) => setWeekStart(mondayOf(d))}
            onJumpToday={() => setWeekStart(mondayOf(new Date()))}
            sourceFilter={sourceFilter}
            onSourceChange={setSourceFilter}
            traktConnected={!!status?.connected}
            syncBusy={syncBusy}
            refreshBusy={busy}
            onSyncHistory={() => void runHistorySync()}
            onRefresh={() => void loadWeek(weekStartStr, true)}
          />
        </div>

        {/* 想看清单 */}
        {watchlist.length > 0 && (
          <section className="pdisc-mod">
            <div className="pdisc-head">
              <h3 className="pdisc-title">想看清单</h3>
              <span className="dhub-sec-cnt">{watchlist.length} 部</span>
              <span className="pdisc-head-sp" />
              <div className="pdisc-arrows">
                <button
                  type="button"
                  className="pdisc-arrow"
                  onClick={() => wlShelfRef.current?.scrollBy({ left: -600, behavior: "smooth" })}
                  aria-label="向左滚动"
                >
                  <IcoLeft size={16} />
                </button>
                <button
                  type="button"
                  className="pdisc-arrow"
                  onClick={() => wlShelfRef.current?.scrollBy({ left: 600, behavior: "smooth" })}
                  aria-label="向右滚动"
                >
                  <IcoRight size={16} />
                </button>
              </div>
            </div>
            <div ref={wlShelfRef} className="pdisc-shelf is-swap">
              {watchlist.map((w, i) => {
                const poster = tmdbImg(w.poster, "w342");
                const hit = resolveLibItem(lib.byTitle, w.title);
                return (
                  <div
                    key={`${w.mediaType}-${w.tmdbId}`}
                    className="pdisc-pc ptrack-wl-card"
                    style={{ ["--i" as string]: i }}
                    role="button"
                    tabIndex={0}
                    onClick={() => {
                      if (hit) {
                        onOpenLib(hit);
                        return;
                      }
                      onOpenDetail(
                        {
                          tmdbId: w.tmdbId,
                          title: w.title,
                          originalTitle: "",
                          year: w.year,
                          date: "",
                          state: "airing",
                          rating: 0,
                          votes: 0,
                          popularity: 0,
                          poster: w.poster,
                          backdropPath: w.backdropPath || "",
                          genres: [],
                          overview: "",
                        },
                        w.mediaType,
                      );
                    }}
                    onKeyDown={(e) => {
                      if (e.key === "Enter" || e.key === " ") e.preventDefault();
                    }}
                  >
                    <div className="pdisc-pc-art">
                      {poster ? (
                        <img src={poster} alt="" loading="lazy" draggable={false} />
                      ) : (
                        <span className="pdisc-ph"><IcoFilm size={22} /></span>
                      )}
                      {hit && <span className="pdisc-lib-tag">已在库</span>}
                      <button
                        type="button"
                        className="ptrack-dismiss"
                        title="移出想看清单"
                        aria-label="移出想看清单"
                        onClick={(e) => {
                          e.stopPropagation();
                          void removeWatchlist(w.mediaType, w.tmdbId);
                        }}
                      >
                        <IcoX size={13} />
                      </button>
                    </div>
                    <div className="pdisc-mini-info">
                      <div className="pdisc-mini-title">{w.title}</div>
                      <div className="pdisc-mini-meta">
                        {w.year ? `${w.year} 年` : w.mediaType === "movie" ? "电影" : "剧集"}
                      </div>
                    </div>
                  </div>
                );
              })}
            </div>
          </section>
        )}

        {/* Bangumi 正在追 */}
        {bgmWatch.length > 0 && (
          <section className="pdisc-mod">
            <div className="pdisc-head">
              <h3 className="pdisc-title">Bangumi 正在追</h3>
              <span className="dhub-sec-cnt">{bgmWatch.length} 部</span>
              <span className="pdisc-head-sp" />
              <div className="pdisc-arrows">
                <button
                  type="button"
                  className="pdisc-arrow"
                  onClick={() => bgmShelfRef.current?.scrollBy({ left: -600, behavior: "smooth" })}
                  aria-label="向左滚动"
                >
                  <IcoLeft size={16} />
                </button>
                <button
                  type="button"
                  className="pdisc-arrow"
                  onClick={() => bgmShelfRef.current?.scrollBy({ left: 600, behavior: "smooth" })}
                  aria-label="向右滚动"
                >
                  <IcoRight size={16} />
                </button>
              </div>
            </div>
            <div ref={bgmShelfRef} className="pdisc-shelf is-swap">
              {bgmWatch.map((w, i) => {
                const hit = resolveLibItem(lib.byTitle, w.name);
                return (
                  <div
                    key={w.id}
                    className="pdisc-pc"
                    style={{ ["--i" as string]: i }}
                    role="button"
                    tabIndex={0}
                    onClick={() => {
                      if (hit) {
                        onOpenLib(hit);
                        return;
                      }
                      onOpenBgm({
                        id: w.id,
                        type: 2,
                        name: w.name,
                        name_cn: w.name,
                        air_date: "",
                        votes: 0,
                        doing: 0,
                        cover: w.cover,
                      });
                    }}
                    onKeyDown={(e) => {
                      if (e.key === "Enter" || e.key === " ") e.preventDefault();
                    }}
                  >
                    <div className="pdisc-pc-art">
                      {w.cover ? (
                        <img src={bgmImg(w.cover)} alt="" loading="lazy" draggable={false} />
                      ) : (
                        <span className="pdisc-ph"><IcoFilm size={22} /></span>
                      )}
                      {hit && <span className="pdisc-lib-tag">已在库</span>}
                    </div>
                    <div className="pdisc-mini-info">
                      <div className="pdisc-mini-title">{w.name}</div>
                      <div className="pdisc-mini-meta">正在追番</div>
                    </div>
                  </div>
                );
              })}
            </div>
          </section>
        )}
      </div>

      {connectOpen && (
        <TraktConnectModal
          status={status}
          onStatusChanged={setStatus}
          onConnected={(next) => {
            setStatus(next);
            void loadBase(true);
          }}
          onClose={() => setConnectOpen(false)}
        />
      )}
    </div>
  );
}
