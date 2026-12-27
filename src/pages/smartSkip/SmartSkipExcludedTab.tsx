import { Folder as IcoFolder, RotateCcw as IcoReset } from "@/components/icons";
import type { ExcludedSeriesItem } from "../../lib/smartSkipApi";

export function SmartSkipExcludedTab({
  excludedSeries,
  totalExcludedCount,
  hasActiveFilter,
  onResetFilters,
}: {
  excludedSeries: ExcludedSeriesItem[];
  totalExcludedCount: number;
  hasActiveFilter: boolean;
  onResetFilters: () => void;
}) {
  if (totalExcludedCount === 0) {
    return <div className="sskip-empty-panel">当前没有被排除的网盘或远程挂载剧集</div>;
  }
  if (excludedSeries.length === 0) {
    return (
      <div className="sskip-empty-panel sskip-empty-with-action">
        <span>当前筛选条件下没有匹配的已排除剧集</span>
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
    <div className="sskip-excluded-grid">
      {excludedSeries.map((ex) => (
        <div key={ex.seriesGuid} className="sskip-excluded-card">
          <div className="sskip-excluded-main">
            <span className="sskip-card-title" title={ex.title}>
              {ex.title}
            </span>
            {ex.libraryName && (
              <span className="sskip-lib-tag">
                <IcoFolder size={11} />
                <span>{ex.libraryName}</span>
              </span>
            )}
          </div>
          <span className="sskip-excluded-reason">{ex.reason}</span>
        </div>
      ))}
    </div>
  );
}
