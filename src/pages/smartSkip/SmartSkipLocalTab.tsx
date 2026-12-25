import { Film as IcoFilm, RefreshCw as IcoRefresh } from "@/components/icons";
import { imgUrl } from "../../lib/images";
import type { LocalSeriesItem, SmartSkipTaskItem } from "../../lib/smartSkipApi";
import { taskStatusLabel } from "./smartSkipShared";

export function SmartSkipLocalTab({
  scanning,
  scannedOnce,
  localSeries,
  taskBySeason,
  submittingSeason,
  ffmpegReady,
  onAnalyzeSeason,
}: {
  scanning: boolean;
  scannedOnce: boolean;
  localSeries: LocalSeriesItem[];
  taskBySeason: Map<string, SmartSkipTaskItem>;
  submittingSeason: Record<string, boolean>;
  ffmpegReady: boolean;
  onAnalyzeSeason: (
    seasonGuid: string,
    seriesTitle: string,
    seasonTitle: string,
    force?: boolean,
  ) => void | Promise<void>;
}) {
  if (scanning && !scannedOnce) {
    return <div className="empty">正在筛选 NAS 本地硬盘剧集…</div>;
  }
  if (localSeries.length === 0) {
    return <div className="empty">未发现可分析的 NAS 本地多集剧集（网盘 / STRM 已自动排除）</div>;
  }

  return (
    <div className="sskip-card-grid">
      {localSeries.map((series) => {
        const posterSrc = series.poster ? imgUrl(series.poster) : "";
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
              <div className="sskip-card-top">
                <div className="sskip-card-title" title={series.title}>
                  {series.title}
                </div>
                {series.year && <span className="sskip-year">{series.year}</span>}
              </div>
              <div className="sskip-card-seasons">
                {series.seasons.map((sea) => {
                  const task = taskBySeason.get(sea.seasonGuid);
                  const running = task?.status === "PENDING" || task?.status === "RUNNING";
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
                        {task?.status === "FAILED" && task.message && (
                          <span className="sskip-inline-err" title={task.message}>
                            失败
                          </span>
                        )}
                      </div>
                      <button
                        type="button"
                        className={`sskip-mini-btn${done ? "" : " is-accent"}`}
                        disabled={busy || !ffmpegReady}
                        onClick={() =>
                          void onAnalyzeSeason(sea.seasonGuid, series.title, sea.title, done)
                        }
                      >
                        <IcoRefresh size={12} />
                        <span>{running ? `${task?.progress ?? 0}%` : done ? "重扫" : "分析"}</span>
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
