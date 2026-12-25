/* [lc-1615/lc-1616] 观影记录主编排页：
   数据拉取、筛选/视图持久化及弹窗托管；
   统计热力图、三视图列表与作品评分详情已拆至独立模块以降低耦合与隔绝悬停重渲染。 */
import "../../styles/37-history.css";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  CalendarDays as IcoCalL,
  Clock as IcoClockL,
  LayoutGrid as IcoGridL,
  RefreshCw as IcoRefreshL,
  Rows3 as IcoRowsL,
  Sparkles as IcoSparklesL,
} from "@/components/icons";
import { useRefresh } from "../../hooks/useRefresh";
import { ALLOW_THIRD_PARTY_SOURCES } from "../../lib/storeEdition";
import { MediaItem } from "../../types";
import { HistoryDetailModal } from "./HistoryDetailModal";
import { HistoryItemsViews } from "./HistoryItemsViews";
import { HistoryStatsAndHeat } from "./HistoryStatsAndHeat";
import { WatchReport } from "./WatchReport";
import {
  FILTERS,
  TOGGLE_PERSONAL_KEY,
  TOGGLE_WBRS_KEY,
  VIEW_KEY,
  catOf,
  readToggle,
  readView,
  type Filter,
  type HistoryHeatDay,
  type HistoryItem,
  type HistoryResp,
  type HistorySession,
  type ViewMode,
} from "./historyShared";

export type { HistoryHeatDay, HistoryItem, HistorySession };

export function WatchHistoryView({
  onBack,
  onOpenItem,
}: {
  onBack: () => void;
  onOpenItem: (item: MediaItem) => void;
}) {
  const [data, setData] = useState<{
    items: HistoryItem[];
    fnosOk: boolean;
    fnosError: string;
    heat: HistoryHeatDay[];
  } | null>(null);
  const [err, setErr] = useState("");
  const [busy, setBusy] = useState(false);
  const [filter, setFilter] = useState<Filter>("全部");
  const [view, setView] = useState<ViewMode>(readView);
  const [showWebrs, setShowWebrs] = useState(
    () => ALLOW_THIRD_PARTY_SOURCES && readToggle(TOGGLE_WBRS_KEY),
  );
  const [showPersonal, setShowPersonal] = useState(() => readToggle(TOGGLE_PERSONAL_KEY));
  const [note, setNote] = useState("");
  const [myRatings, setMyRatings] = useState<Record<string, { score: number; review: string }>>({});
  const [detail, setDetail] = useState<HistoryItem | null>(null);
  const [reportOpen, setReportOpen] = useState(false);

  const noteTimer = useRef<number | null>(null);
  const mountedRef = useRef(true);

  const showNote = useCallback((msg: string) => {
    setNote(msg);
    if (noteTimer.current) window.clearTimeout(noteTimer.current);
    noteTimer.current = window.setTimeout(() => {
      noteTimer.current = null;
      if (mountedRef.current) setNote("");
    }, 2600);
  }, []);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      if (noteTimer.current) window.clearTimeout(noteTimer.current);
    };
  }, []);

  const load = useCallback(
    async (isRefresh = false) => {
      if (isRefresh) setBusy(true);
      setErr("");
      try {
        const r = await invoke<HistoryResp>("get_watch_history");
        if (!mountedRef.current) return;
        const list = Array.isArray(r?.items) ? r.items : [];
        setData({
          items: list,
          fnosOk: !!r?.fnosOk,
          fnosError: String(r?.fnosError ?? ""),
          heat: Array.isArray(r?.heat) ? r.heat : [],
        });
        const map: Record<string, { score: number; review: string }> = {};
        for (const it of list) {
          if (it.guid && (it.myRating || it.myReview)) {
            map[it.guid] = { score: it.myRating ?? 0, review: it.myReview ?? "" };
          }
        }
        setMyRatings(map);
        if (isRefresh) showNote(`已刷新：共 ${list.length} 部作品`);
      } catch (e) {
        if (mountedRef.current) setErr(String(e));
      } finally {
        if (isRefresh && mountedRef.current) setBusy(false);
      }
    },
    [showNote],
  );

  useEffect(() => {
    void load();
  }, [load]);

  const { tick: refreshTick, reportBusy } = useRefresh();
  const lastRefreshTick = useRef(refreshTick);
  useEffect(() => {
    if (refreshTick === lastRefreshTick.current) return;
    lastRefreshTick.current = refreshTick;
    reportBusy("history", true);
    void load(true).finally(() => reportBusy("history", false));
  }, [refreshTick, load, reportBusy]);

  const items = data?.items ?? [];
  const heatDays = data?.heat;

  const counts = useMemo(() => {
    const c: Record<Filter, number> = { 全部: items.length, 电影: 0, 剧集: 0, 在线源: 0 };
    for (const it of items) c[catOf(it)]++;
    return c;
  }, [items]);

  const filtered = useMemo(() => {
    let out = filter === "全部" ? items : items.filter((it) => catOf(it) === filter);
    if (!showWebrs) out = out.filter((it) => it.source !== "webrs");
    if (!showPersonal) out = out.filter((it) => it.type !== "Video" && it.type !== "Directory");
    return out;
  }, [items, filter, showWebrs, showPersonal]);

  const pickView = useCallback((v: ViewMode) => {
    setView(v);
    try {
      localStorage.setItem(VIEW_KEY, v);
    } catch {
      /* 忽略写入失败 */
    }
  }, []);

  const handleOpen = useCallback((it: HistoryItem) => setDetail(it), []);

  const handleViewDetail = useCallback(
    (it: HistoryItem) => {
      if (it.source === "webrs") {
        showNote("在线源条目暂无可打开的详情页 —— 可在对应作品的「在线资源」面板中继续播放");
        return;
      }
      setDetail(null);
      onOpenItem({
        guid: it.seriesGuid || it.guid,
        title: it.title,
        poster: it.poster || undefined,
        type: it.type === "Movie" ? "Movie" : it.seriesGuid ? "TV" : "Episode",
      });
    },
    [onOpenItem, showNote],
  );

  const loading = data === null && !err;

  return (
    <main className="content lib-root hist-full">
      <div className="page-head hist-head">
        <button className="back" onClick={onBack} title="返回首页">
          ‹
        </button>
        <h3 className="hist-title">观影记录</h3>
        <span className="muted">{data ? `${items.length} 部` : ""}</span>
        <button
          className="hist-report-btn"
          onClick={() => setReportOpen(true)}
          title="生成本年度观影报告"
        >
          <IcoSparklesL size={14} strokeWidth={2.2} />
          年度报告
        </button>
        <button className="hist-sync" onClick={() => void load(true)} disabled={busy || loading}>
          <IcoRefreshL size={13} strokeWidth={2.2} className={busy ? "hist-sync-spin" : ""} />
          {busy ? "同步中…" : "立即同步"}
        </button>
      </div>

      {err && (
        <div className="err">
          加载失败：{err}
          <button className="hist-retry" onClick={() => void load()}>
            重试
          </button>
        </div>
      )}

      {loading && (
        <>
          <div className="hist-skel-stats" />
          <div className="hist-grid hist-skel-grid">
            {Array.from({ length: 10 }).map((_, i) => (
              <div className="hist-skel" key={i} />
            ))}
          </div>
        </>
      )}

      {!loading && data && (
        <>
          <div className="hist-pills">
            {FILTERS.map((f) => (
              <button
                key={f}
                className={`hist-pill${filter === f ? " active" : ""}`}
                onClick={() => setFilter(f)}
              >
                {f} ({counts[f]})
              </button>
            ))}
            {ALLOW_THIRD_PARTY_SOURCES && (
              <button
                className={`hist-pill hist-toggle${showWebrs ? "" : " off"}`}
                aria-pressed={showWebrs}
                title="点击切换：观影记录里是否展示在线源（第三方源）播放的条目"
                onClick={() => {
                  const v = !showWebrs;
                  setShowWebrs(v);
                  try {
                    localStorage.setItem(TOGGLE_WBRS_KEY, v ? "1" : "0");
                  } catch {
                    /* ignore */
                  }
                }}
              >
                在线源
              </button>
            )}
            <button
              className={`hist-pill hist-toggle${showPersonal ? "" : " off"}`}
              aria-pressed={showPersonal}
              title="点击切换：观影记录里是否展示个人视频（本地 Video/目录条目）"
              onClick={() => {
                const v = !showPersonal;
                setShowPersonal(v);
                try {
                  localStorage.setItem(TOGGLE_PERSONAL_KEY, v ? "1" : "0");
                } catch {
                  /* ignore */
                }
              }}
            >
              个人视频
            </button>
            <div className="hist-views" role="group" aria-label="展示方式">
              <button
                className={`hist-vbtn${view === "grid" ? " on" : ""}`}
                title="海报网格"
                onClick={() => pickView("grid")}
              >
                <IcoGridL size={16} strokeWidth={2} />
              </button>
              <button
                className={`hist-vbtn${view === "list" ? " on" : ""}`}
                title="紧凑列表"
                onClick={() => pickView("list")}
              >
                <IcoRowsL size={16} strokeWidth={2} />
              </button>
              <button
                className={`hist-vbtn${view === "timeline" ? " on" : ""}`}
                title="时间线"
                onClick={() => pickView("timeline")}
              >
                <IcoCalL size={16} strokeWidth={2} />
              </button>
            </div>
          </div>

          {!data.fnosOk && (
            <div className="hist-warn">
              飞牛记录暂不可用{data.fnosError ? `（${data.fnosError}）` : ""} —— 当前仅显示本机播放记录
            </div>
          )}

          {items.length === 0 && (heatDays?.length ?? 0) === 0 ? (
            <div className="hist-empty">
              <IcoClockL size={26} strokeWidth={1.6} />
              <div className="hist-empty-t">暂无观影记录</div>
              <div className="hist-empty-s">
                {data.fnosOk
                  ? "播放过的内容会自动记录在这里（库内 + 在线源）"
                  : "登录后还会并入飞牛影视的观看记录"}
              </div>
            </div>
          ) : (
            <>
              <HistoryStatsAndHeat items={items} heatDays={heatDays} />
              <HistoryItemsViews
                filtered={filtered}
                filter={filter}
                view={view}
                myRatings={myRatings}
                onOpen={handleOpen}
              />
            </>
          )}
        </>
      )}

      {detail && (
        <HistoryDetailModal
          it={detail}
          rating={myRatings[detail.guid] ?? { score: 0, review: "" }}
          onClose={() => setDetail(null)}
          onViewDetail={() => handleViewDetail(detail)}
          onSaved={(v) => {
            setMyRatings((m) => ({ ...m, [detail.guid]: v }));
            setData((d) =>
              d
                ? {
                    ...d,
                    items: d.items.map((x) =>
                      x.guid === detail.guid
                        ? { ...x, myRating: v.score, myReview: v.review }
                        : x,
                    ),
                  }
                : d,
            );
          }}
          onNote={showNote}
        />
      )}

      {reportOpen && <WatchReport items={items} onClose={() => setReportOpen(false)} />}

      {note && <div className="hist-toast show">{note}</div>}

      <svg width="0" height="0" style={{ position: "absolute" }} aria-hidden="true">
        <defs>
          <linearGradient id="hist-gold" x1="0" y1="0" x2="1" y2="1">
            <stop offset="0" stopColor="#ffe27a" />
            <stop offset="1" stopColor="#ffb300" />
          </linearGradient>
        </defs>
      </svg>
    </main>
  );
}
