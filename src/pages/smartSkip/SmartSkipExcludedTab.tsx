import type { ExcludedSeriesItem } from "../../lib/smartSkipApi";

export function SmartSkipExcludedTab({
  excludedSeries,
}: {
  excludedSeries: ExcludedSeriesItem[];
}) {
  if (excludedSeries.length === 0) {
    return <div className="empty">当前没有被排除的网盘或远程挂载剧集</div>;
  }
  return (
    <div className="sskip-excluded-grid">
      {excludedSeries.map((ex) => (
        <div key={ex.seriesGuid} className="sskip-excluded-card">
          <span className="sskip-card-title" title={ex.title}>
            {ex.title}
          </span>
          <span className="sskip-excluded-reason">{ex.reason}</span>
        </div>
      ))}
    </div>
  );
}
