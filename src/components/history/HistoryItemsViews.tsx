/* 观影记录三种视图容器（海报网格 / 紧凑列表 / 时间线）与单条卡片/行组件 */
import { memo, useMemo } from "react";
import { CalendarDays as IcoCalL } from "@/components/icons";
import { imgUrl } from "../../lib/images";
import {
  BUCKET_ORDER,
  Stars,
  artForName,
  bucketOf,
  fmtAgo,
  type Filter,
  type HistoryItem,
  type TimeBucket,
  type ViewMode,
} from "./historyShared";

const HistoryCard = memo(function HistoryCard({
  it,
  rating,
  onOpen,
  delay = 0,
}: {
  it: HistoryItem;
  rating: number;
  onOpen: (it: HistoryItem) => void;
  delay?: number;
}) {
  const pct = Math.round(Math.min(1, Math.max(0, it.progress ?? 0)) * 100);
  const epPart =
    it.episode || (it.episodeCount && it.episodeCount > 0 ? `看过 ${it.episodeCount} 集` : "");
  const sub = [epPart, pct > 0 && pct < 100 ? `${pct}%` : "", fmtAgo(it.playedAt)]
    .filter(Boolean)
    .join(" · ");
  const isWebrs = it.source === "webrs";
  return (
    <div
      className="hist-card"
      onClick={() => onOpen(it)}
      title={isWebrs && it.sourceName ? `在线源：${it.sourceName}` : it.title}
      style={{ animationDelay: `${Math.min(delay, 11) * 0.03}s` }}
    >
      <div
        className="hist-art"
        style={
          it.poster
            ? { backgroundImage: `url(${imgUrl(it.poster)})` }
            : { background: artForName(it.title || it.guid) }
        }
      />
      <div className="hist-scrim" />
      <span className={`hist-badge${isWebrs ? " webrs" : ""}`}>{isWebrs ? "在线源" : "飞牛"}</span>
      {pct > 0 && pct < 100 && (
        <div className="hist-pbar">
          <div className="hist-pfill" style={{ width: `${pct}%` }} />
        </div>
      )}
      <div className="hist-meta">
        {rating > 0 && <Stars value={rating} />}
        <div className="hist-name">{it.title || "未知作品"}</div>
        <div className="hist-sub">{sub}</div>
      </div>
    </div>
  );
});

const HistoryRow = memo(function HistoryRow({
  it,
  rating,
  onOpen,
  delay = 0,
}: {
  it: HistoryItem;
  rating: number;
  onOpen: (it: HistoryItem) => void;
  delay?: number;
}) {
  const pct = Math.round(Math.min(1, Math.max(0, it.progress ?? 0)) * 100);
  const epPart =
    it.episode || (it.episodeCount && it.episodeCount > 0 ? `看过 ${it.episodeCount} 集` : "");
  const sub = [epPart, pct > 0 ? `${pct}%` : ""].filter(Boolean).join(" · ") || "暂无进度";
  const isWebrs = it.source === "webrs";
  return (
    <div
      className="hist-lrow"
      onClick={() => onOpen(it)}
      title={isWebrs && it.sourceName ? `在线源：${it.sourceName}` : it.title}
      style={{ animationDelay: `${Math.min(delay, 9) * 0.035}s` }}
    >
      <div
        className="hist-lposter"
        style={
          it.poster
            ? { backgroundImage: `url(${imgUrl(it.poster)})` }
            : { background: artForName(it.title || it.guid) }
        }
      />
      <div className="hist-linfo">
        <div className="hist-lhead">
          <span className="hist-ltitle">{it.title || "未知作品"}</span>
          <span className={`hist-lbadge${isWebrs ? " webrs" : ""}`}>
            {isWebrs ? "在线源" : "飞牛"}
          </span>
        </div>
        <div className="hist-lsub">{sub}</div>
      </div>
      <div className="hist-lright">
        {rating > 0 ? <Stars value={rating} size={12} /> : <span className="hist-lnone">未评</span>}
        <span className="hist-ltime">{fmtAgo(it.playedAt)}</span>
      </div>
    </div>
  );
});

export const HistoryItemsViews = memo(function HistoryItemsViews({
  filtered,
  filter,
  view,
  myRatings,
  onOpen,
}: {
  filtered: HistoryItem[];
  filter: Filter;
  view: ViewMode;
  myRatings: Record<string, { score: number; review: string }>;
  onOpen: (it: HistoryItem) => void;
}) {
  const { doneCount, watchingCount } = useMemo(() => {
    let d = 0;
    for (const it of filtered) {
      if ((it.progress ?? 0) >= 1) d++;
    }
    return { doneCount: d, watchingCount: filtered.length - d };
  }, [filtered]);

  const groups = useMemo(() => {
    if (view !== "timeline") return [];
    const map: Record<TimeBucket, HistoryItem[]> = { 今天: [], 昨天: [], 本周: [], 更早: [] };
    for (const it of filtered) map[bucketOf(it.playedAt)].push(it);
    return BUCKET_ORDER.map((k) => ({ key: k, rows: map[k] })).filter((g) => g.rows.length > 0);
  }, [filtered, view]);

  return (
    <section className="hist-section">
      <div className="hist-section-head">
        <div className="hist-section-title">影视清单</div>
        <div className="hist-section-hint">
          {doneCount} 部已看完 · {watchingCount} 部在看 · 点击查看详情并评分
        </div>
      </div>

      {filtered.length === 0 ? (
        <div className="hist-col-empty">该分类下暂无作品</div>
      ) : (
        <div className="hist-content" key={`${filter}|${view}`}>
          {view === "grid" ? (
            <div className="hist-grid">
              {filtered.map((it, i) => (
                <HistoryCard
                  key={it.guid}
                  it={it}
                  rating={myRatings[it.guid]?.score ?? 0}
                  onOpen={onOpen}
                  delay={i}
                />
              ))}
            </div>
          ) : view === "list" ? (
            <div className="hist-lv">
              {filtered.map((it, i) => (
                <HistoryRow
                  key={it.guid}
                  it={it}
                  rating={myRatings[it.guid]?.score ?? 0}
                  onOpen={onOpen}
                  delay={i}
                />
              ))}
            </div>
          ) : (
            <div className="hist-tl">
              {groups.map((g, gi) => (
                <div
                  className="hist-grp"
                  key={g.key}
                  style={{ animationDelay: `${Math.min(gi, 6) * 0.04}s` }}
                >
                  <div className="hist-ghd">
                    <span className="hist-gpill">
                      <IcoCalL size={13} strokeWidth={2.2} />
                      {g.key}
                    </span>
                    <span className="hist-gcnt">{g.rows.length} 部作品</span>
                  </div>
                  <div className="hist-rows">
                    {g.rows.map((it, i) => (
                      <HistoryRow
                        key={it.guid}
                        it={it}
                        rating={myRatings[it.guid]?.score ?? 0}
                        onOpen={onOpen}
                        delay={i}
                      />
                    ))}
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>
      )}
    </section>
  );
});
