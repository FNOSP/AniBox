import {
  Film as IcoFilm,
  Folder as IcoFolder,
  RefreshCw as IcoRefresh,
  RotateCcw as IcoReset,
} from "@/components/icons";
import { imgUrl } from "../../lib/images";
import type { LocalSeriesItem, SmartSkipTaskItem } from "../../lib/smartSkipApi";
import { classifySeriesStatus, taskStatusLabel } from "./smartSkipShared";

export function SmartSkipLocalTab({
  scanning,
  scannedOnce,
  localSeries,
  totalSeriesCount,
  taskBySeason,
  submittingSeason,
  ffmpegReady,
  hasActiveFilter,
  onResetFilters,
  onAnalyzeSeason,
}: {
  scanning: boolean;
  scannedOnce: boolean;
  localSeries: LocalSeriesItem[];
  totalSeriesCount: number;
  taskBySeason: Map<string, SmartSkipTaskItem>;
  submittingSeason: Record<string, boolean>;
  ffmpegReady: boolean;
  hasActiveFilter: boolean;
  onResetFilters: () => void;
  onAnalyzeSeason: (
    seasonGuid: string,
    seriesTitle: string,
    seasonTitle: string,
    force?: boolean,
  ) => void | Promise<void>;
}) {
  if (scanning && !scannedOnce) {
    return <div className="sskip-empty-panel">正在扫描媒体库并筛选 NAS 本地硬盘剧集…</div>;
  }
  if (totalSeriesCount === 0) {
    return (
      <div className="sskip-empty-panel">
        未发现可分析的 NAS 本地多集剧集（网盘 / STRM 已自动排除）
      </div>
    );
  }
  if (localSeries.length === 0) {
    return (
      <div className="sskip-empty-panel sskip-empty-with-action">
        <span>当前筛选条件下没有匹配的本地剧集</span>
        {hasActiveFilter && (
          <button type="button" className="sskip-mini-btn is-accent" onClick={onResetFilters}>
            <IcoReset size={12} />
            <span>清空筛选条件</span>
          </button>
        )}
      </div>
    );
  }

  return (
    <div className="sskip-card-grid">
      {localSeries.map((series) => {
        const posterSrc = series.poster ? imgUrl(series.poster) : "";
        const st = classifySeriesStatus(series, taskBySeason);
        const pct = st.totalEps > 0 ? Math.round((st.analyzedEps / st.totalEps) * 100) : 0;
        const isAllDone = st.totalEps > 0 && st.analyzedEps >= st.totalEps;

        return (
          <article key={series.seriesGuid} className="sskip-media-card">
            <div className="sskip-poster-wrap">
              {posterSrc ? (
                <img src={posterSrc} alt={series.title} loading="lazy" />
              ) : (
                <div className="sskip-poster-empty">
                  <IcoFilm size={20} strokeWidth={1.6} />
                </div>
              )}
              <span className="sskip-fs-badge">{series.fsType || "local"}</span>
            </div>

            <div className="sskip-card-body">
              <div className="sskip-card-header">
                <div className="sskip-card-top">
                  <div className="sskip-card-title" title={series.title}>
                    {series.title}
                  </div>
                  {series.year && <span className="sskip-year">{series.year}</span>}
                </div>
                <div className="sskip-card-meta-row">
                  {series.libraryName && (
                    <span className="sskip-lib-tag" title={`所属媒体库：${series.libraryName}`}>
                      <IcoFolder size={11} />
                      <span>{series.libraryName}</span>
                    </span>
                  )}
                  <span className={`sskip-cov-text${isAllDone ? " is-done" : ""}`}>
                    已识别 {st.analyzedEps}/{st.totalEps} 集
                  </span>
                </div>
                <div className="sskip-mini-prog" aria-hidden="true">
                  <div
                    className={`sskip-mini-prog-fill${isAllDone ? " is-done" : ""}`}
                    style={{ width: `${pct}%` }}
                  />
                </div>
              </div>

              <div className="sskip-card-seasons">
                {series.seasons.map((sea) => {
                  const task = taskBySeason.get(sea.seasonGuid);
                  const running = task?.status === "PENDING" || task?.status === "RUNNING";
                  const failed = task?.status === "FAILED";
                  const busy = !!submittingSeason[sea.seasonGuid] || running;
                  const done = sea.analyzedCount > 0;
                  return (
                    <div key={sea.seasonGuid} className="sskip-card-season-row">
                      <div className="sskip-card-season-meta">
                        <span className="sskip-card-season-name">{sea.title}</span>
                        <span className="sskip-card-season-cnt">
                          {sea.analyzedCount}/{sea.episodeCount} 集
                        </span>
                        {running && (
                          <span className="sskip-inline-prog">
                            {taskStatusLabel(task.status)} {task.progress}%
                          </span>
                        )}
                        {failed && (
                          <span
                            className="sskip-inline-err"
                            title={task?.message || "分析失败，点击重试"}
                          >
                            失败
                          </span>
                        )}
                      </div>
                      <button
                        type="button"
                        className={`sskip-mini-btn${failed ? " is-danger" : done ? "" : " is-accent"}`}
                        disabled={busy || !ffmpegReady}
                        onClick={() =>
                          void onAnalyzeSeason(
                            sea.seasonGuid,
                            series.title,
                            sea.title,
                            done || failed,
                          )
                        }
                      >
                        <IcoRefresh size={12} />
                        <span>
                          {running
                            ? `${task?.progress ?? 0}%`
                            : failed
                              ? "重试"
                              : done
                                ? "重扫"
                                : "分析"}
                        </span>
                      </button>
                    </div>
                  );
                })}
              </div>
            </div>
          </article>
        );
      })}
    </div>
  );
}
