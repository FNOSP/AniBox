// components/discover/hongguo/HongguoHistorySection.tsx —— Web 端短剧「继续观看」横滑轨与完整观看记录分组视图。
import { useMemo } from "react";
import {
  ChevronRight as IcoRight,
  Clock as IcoClock,
  Film as IcoFilm,
  Play as IcoPlay,
  Trash2 as IcoTrash,
  X as IcoClose,
} from "@/components/icons";
import { hongguoImgUrl } from "../../../lib/builtinDuanjuApi";
import {
  duanjuDayBucket,
  formatDuanjuAgo,
  formatDuanjuClock,
  pickDramaCover,
  type StoredHongguoDrama,
} from "./types";

export function HongguoContinueRail({
  recents,
  resumingId,
  onResume,
  onOpenDetail,
  onOpenAllHistory,
}: {
  recents: StoredHongguoDrama[];
  resumingId: string | null;
  onResume: (it: StoredHongguoDrama) => void;
  onOpenDetail: (it: StoredHongguoDrama) => void;
  onOpenAllHistory: () => void;
}) {
  if (recents.length === 0) return null;

  return (
    <section className="hg-cw-sec" aria-label="继续观看">
      <div className="hg-cw-head">
        <div className="hg-cw-title">
          <IcoClock size={15} />
          <span>继续观看</span>
        </div>
        <button type="button" className="hg-cw-all" onClick={onOpenAllHistory}>
          <span>全部 {recents.length}</span>
          <IcoRight size={14} />
        </button>
      </div>
      <div className="hg-cw-track">
        {recents.slice(0, 12).map((it) => {
          const cover = hongguoImgUrl(pickDramaCover(it));
          const epLabel = it.lastEpTitle || `第 ${(it.lastEpIndex ?? 0) + 1} 集`;
          const clock = (it.lastPositionSec ?? 0) > 3 ? formatDuanjuClock(it.lastPositionSec) : "";
          const ago = formatDuanjuAgo(it.updatedAt);
          const pct =
            (it.lastDurationSec ?? 0) > 1 && (it.lastPositionSec ?? 0) > 0
              ? Math.max(2, Math.min(100, Math.round(((it.lastPositionSec ?? 0) / (it.lastDurationSec ?? 1)) * 100)))
              : 0;
          const busy = resumingId === it.series_id;

          return (
            <div
              key={it.series_id}
              className={`hg-cw-card${busy ? " is-busy" : ""}`}
              onClick={() => onResume(it)}
              role="button"
              tabIndex={0}
              onKeyDown={(e) => {
                if (e.key === "Enter" || e.key === " ") {
                  e.preventDefault();
                  onResume(it);
                }
              }}
            >
              <div
                className="hg-cw-poster"
                onClick={(e) => {
                  e.stopPropagation();
                  onOpenDetail(it);
                }}
                title="查看选集"
              >
                {cover ? (
                  <img src={cover} alt="" loading="lazy" decoding="async" draggable={false} />
                ) : (
                  <IcoFilm size={18} strokeWidth={1.6} />
                )}
                {pct > 0 && (
                  <div className="hg-cw-pbar">
                    <span style={{ width: `${pct}%` }} />
                  </div>
                )}
              </div>
              <div className="hg-cw-meta">
                <div className="hg-cw-name" title={it.title}>
                  {it.title || "未命名短剧"}
                </div>
                <div className="hg-cw-ep">
                  {epLabel}
                  {clock ? ` ${clock}` : ""}
                </div>
                {ago && <div className="hg-cw-ago">{ago}</div>}
              </div>
              <span className="hg-cw-play" aria-hidden="true">
                <IcoPlay size={13} />
              </span>
            </div>
          );
        })}
      </div>
    </section>
  );
}

export function HongguoHistoryView({
  recents,
  resumingId,
  onResume,
  onOpenDetail,
  onRemove,
  onClearAll,
}: {
  recents: StoredHongguoDrama[];
  resumingId: string | null;
  onResume: (it: StoredHongguoDrama) => void;
  onOpenDetail: (it: StoredHongguoDrama) => void;
  onRemove: (seriesId: string) => void;
  onClearAll: () => void;
}) {
  const groups = useMemo(() => {
    const map: Record<"今天" | "昨天" | "更早", StoredHongguoDrama[]> = {
      今天: [],
      昨天: [],
      更早: [],
    };
    for (const it of recents) {
      map[duanjuDayBucket(it.updatedAt)].push(it);
    }
    return (["今天", "昨天", "更早"] as const)
      .map((label) => ({ label, items: map[label] }))
      .filter((g) => g.items.length > 0);
  }, [recents]);

  if (recents.length === 0) {
    return (
      <div className="hg-state">
        <IcoClock size={26} strokeWidth={1.6} />
        <span>暂无短剧观看记录</span>
      </div>
    );
  }

  return (
    <div className="hg-hist-wrap">
      <div className="hg-hist-bar">
        <span className="hg-hist-cnt">共 {recents.length} 部短剧</span>
        <button type="button" className="hg-tool-btn is-sm" onClick={onClearAll}>
          <IcoTrash size={13} />
          <span>清空记录</span>
        </button>
      </div>

      {groups.map((g) => (
        <div key={g.label} className="hg-hist-group">
          <div className="hg-hist-day">{g.label}</div>
          <div className="hg-hist-list">
            {g.items.map((it) => {
              const cover = hongguoImgUrl(pickDramaCover(it));
              const epLabel = it.lastEpTitle || `第 ${(it.lastEpIndex ?? 0) + 1} 集`;
              const posStr = (it.lastPositionSec ?? 0) > 3 ? formatDuanjuClock(it.lastPositionSec) : "";
              const durStr = (it.lastDurationSec ?? 0) > 3 ? formatDuanjuClock(it.lastDurationSec) : "";
              const timeStr = posStr && durStr ? `${posStr} / ${durStr}` : posStr ? `已看 ${posStr}` : "";
              const ago = formatDuanjuAgo(it.updatedAt);
              const pct =
                (it.lastDurationSec ?? 0) > 1 && (it.lastPositionSec ?? 0) > 0
                  ? Math.max(2, Math.min(100, Math.round(((it.lastPositionSec ?? 0) / (it.lastDurationSec ?? 1)) * 100)))
                  : 0;
              const busy = resumingId === it.series_id;

              return (
                <div
                  key={it.series_id}
                  className="hg-hist-row"
                  onClick={() => onOpenDetail(it)}
                  role="button"
                  tabIndex={0}
                  onKeyDown={(e) => {
                    if (e.key === "Enter" || e.key === " ") {
                      e.preventDefault();
                      onOpenDetail(it);
                    }
                  }}
                >
                  <div className="hg-hist-poster">
                    {cover ? (
                      <img src={cover} alt="" loading="lazy" decoding="async" draggable={false} />
                    ) : (
                      <IcoFilm size={18} strokeWidth={1.6} />
                    )}
                    {pct > 0 && (
                      <div className="hg-cw-pbar">
                        <span style={{ width: `${pct}%` }} />
                      </div>
                    )}
                  </div>
                  <div className="hg-hist-info">
                    <div className="hg-hist-name">{it.title || "未命名短剧"}</div>
                    <div className="hg-hist-prog">
                      <span>{epLabel}</span>
                      {timeStr && <span>{timeStr}</span>}
                    </div>
                    <div className="hg-hist-sub">
                      {it.episode_count && it.episode_count > 0 ? <span>全 {it.episode_count} 集</span> : null}
                      {ago ? <span>{ago}</span> : null}
                    </div>
                  </div>
                  <div className="hg-hist-acts" onClick={(e) => e.stopPropagation()}>
                    <button
                      type="button"
                      className="hg-play-btn is-sm"
                      disabled={busy}
                      onClick={() => onResume(it)}
                    >
                      <IcoPlay size={13} />
                      <span>{busy ? "加载中…" : "续播"}</span>
                    </button>
                    <button
                      type="button"
                      className="hg-icon-btn"
                      aria-label="删除记录"
                      title="删除记录"
                      onClick={() => onRemove(it.series_id)}
                    >
                      <IcoClose size={14} />
                    </button>
                  </div>
                </div>
              );
            })}
          </div>
        </div>
      ))}
    </div>
  );
}
