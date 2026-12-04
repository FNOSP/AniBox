// player/EpisodePanel.tsx —— Emby 风格右侧滑出选集抽屉。
//
// 能力：
//   · 从右侧平滑滑出的深色毛玻璃抽屉，带点击外部遮罩收起；
//   · 支持多季切换胶囊条（单季时自动隐藏）；
//   · 列表视图（16:9 缩略图 + 观看进度条 + 已看勾标 + 集名与时长）与网格视图切换；
//   · 打开时自动滚动定位当前正在播放的分集。

import { useEffect, useRef } from "react";
import { Check, LayoutGrid, List, Play, X } from "lucide-react";
import { imgUrl } from "../lib/images";

export interface EpisodeItem {
  guid: string;
  title?: string;
  episode_number?: number;
  season_number?: number;
  duration?: number;
  poster?: string;
  watched?: number;
  ts?: number;
  overview?: string;
}

export interface SeasonOption {
  guid: string;
  title: string;
  seasonNumber?: number;
}

export type EpisodeView = "list" | "grid";

export function formatDuration(sec: number | undefined): string {
  const total = Math.max(0, Math.floor(Number(sec) || 0));
  if (total <= 0) return "";
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  const parts: string[] = [];
  if (h > 0) parts.push(`${h} 小时`);
  if (m > 0) parts.push(`${m} 分钟`);
  if (s > 0 && h === 0) parts.push(`${s} 秒`);
  return parts.join(" ");
}

export function padEp(no: number | undefined): string {
  const n = Number(no) || 0;
  return n < 10 ? `0${n}` : String(n);
}

export function EpisodePanel({
  title,
  seasons,
  activeSeasonGuid,
  episodes,
  loadingSeason,
  currentGuid,
  view,
  onViewChange,
  onSelectSeason,
  onPick,
  onClose,
}: {
  title: string;
  seasons?: SeasonOption[];
  activeSeasonGuid?: string;
  episodes: EpisodeItem[];
  loadingSeason?: boolean;
  currentGuid: string;
  view: EpisodeView;
  onViewChange: (v: EpisodeView) => void;
  onSelectSeason?: (seasonGuid: string) => void;
  onPick: (ep: EpisodeItem) => void;
  onClose: () => void;
}) {
  const activeItemRef = useRef<HTMLButtonElement | null>(null);

  useEffect(() => {
    const el = activeItemRef.current;
    if (el) {
      el.scrollIntoView({ block: "center", behavior: "auto" });
    }
  }, [currentGuid, view, activeSeasonGuid]);

  return (
    <aside
      className="emby-ep-drawer"
      role="dialog"
      aria-label="选集列表"
      onClick={(e) => e.stopPropagation()}
    >
      <div className="emby-ep-head">
        <div className="emby-ep-title" title={title}>
          {title}
        </div>
        <div className="emby-ep-actions">
          <button
            type="button"
            className={`emby-ep-tool${view === "list" ? " on" : ""}`}
            aria-label="列表视图"
            aria-pressed={view === "list"}
            onClick={() => onViewChange("list")}
          >
            <List size={16} />
          </button>
          <button
            type="button"
            className={`emby-ep-tool${view === "grid" ? " on" : ""}`}
            aria-label="网格视图"
            aria-pressed={view === "grid"}
            onClick={() => onViewChange("grid")}
          >
            <LayoutGrid size={16} />
          </button>
          <button
            type="button"
            className="emby-ep-tool"
            aria-label="关闭选集"
            onClick={onClose}
          >
            <X size={17} />
          </button>
        </div>
      </div>

      {seasons && seasons.length > 1 && onSelectSeason && (
        <div className="emby-season-bar" role="tablist" aria-label="选择季">
          {seasons.map((s) => (
            <button
              key={s.guid}
              type="button"
              role="tab"
              aria-selected={s.guid === activeSeasonGuid}
              className={`emby-season-pill${s.guid === activeSeasonGuid ? " on" : ""}`}
              onClick={() => onSelectSeason(s.guid)}
            >
              {s.title}
            </button>
          ))}
        </div>
      )}

      <div className={`emby-ep-body emby-ep-${view}`}>
        {loadingSeason ? (
          <div className="emby-ep-empty">正在加载分集…</div>
        ) : episodes.length === 0 ? (
          <div className="emby-ep-empty">暂无分集</div>
        ) : view === "list" ? (
          episodes.map((ep) => {
            const on = ep.guid === currentGuid;
            const dur = formatDuration(ep.duration);
            const pct =
              ep.duration && ep.ts && ep.ts > 0 ? Math.min(100, (ep.ts / ep.duration) * 100) : 0;
            const watched = ep.watched === 1;
            return (
              <button
                key={ep.guid}
                ref={on ? activeItemRef : undefined}
                type="button"
                className={`emby-ep-row${on ? " on" : ""}`}
                onClick={() => onPick(ep)}
              >
                <span className="emby-ep-thumb">
                  {ep.poster ? (
                    <img src={imgUrl(ep.poster)} alt="" loading="lazy" decoding="async" />
                  ) : null}
                  {on && (
                    <span className="emby-ep-playing-mask">
                      <Play size={16} fill="currentColor" />
                    </span>
                  )}
                  {watched && !on && (
                    <span className="emby-ep-watched" title="已观看">
                      <Check size={12} strokeWidth={2.5} />
                    </span>
                  )}
                  {pct > 0 && (
                    <span className="emby-ep-progress">
                      <span style={{ width: `${pct}%` }} />
                    </span>
                  )}
                </span>
                <span className="emby-ep-info">
                  <span className="emby-ep-name">
                    {ep.episode_number ? `${padEp(ep.episode_number)} ` : ""}
                    {ep.title || `第 ${ep.episode_number ?? ""} 集`}
                  </span>
                  {dur ? <span className="emby-ep-dur">{dur}</span> : null}
                </span>
              </button>
            );
          })
        ) : (
          episodes.map((ep) => {
            const on = ep.guid === currentGuid;
            const watched = ep.watched === 1;
            return (
              <button
                key={ep.guid}
                ref={on ? activeItemRef : undefined}
                type="button"
                className={`emby-ep-cell${on ? " on" : ""}`}
                onClick={() => onPick(ep)}
                title={ep.title || `第 ${ep.episode_number ?? ""} 集`}
              >
                <span className="emby-ep-cell-no">{padEp(ep.episode_number)}</span>
                {watched && !on && (
                  <span className="emby-ep-cell-dot" aria-label="已看" />
                )}
              </button>
            );
          })
        )}
      </div>
    </aside>
  );
}
