import { Folder as IcoFolder, RotateCcw as IcoReset, Search as IcoSearch, X as IcoX } from "@/components/icons";
import type { LocalMediaLibraryItem } from "../../lib/smartSkipApi";
import type { LocalSortMode, LocalStatusFilter, SkipTab } from "./smartSkipShared";

const STATUS_OPTIONS: Array<{ value: LocalStatusFilter; label: string }> = [
  { value: "all", label: "全部状态" },
  { value: "unanalyzed", label: "未分析" },
  { value: "partial", label: "部分识别" },
  { value: "done", label: "已完成" },
  { value: "failed", label: "失败" },
];

export function SmartSkipFilterBar({
  tab,
  libraries,
  selectedLib,
  onSelectLib,
  keyword,
  onKeywordChange,
  statusFilter,
  onStatusFilterChange,
  sortMode,
  onSortModeChange,
  matchedCount,
  totalCount,
  failedSeriesCount,
  onReset,
}: {
  tab: SkipTab;
  libraries: LocalMediaLibraryItem[];
  selectedLib: string;
  onSelectLib: (libGuid: string) => void;
  keyword: string;
  onKeywordChange: (val: string) => void;
  statusFilter: LocalStatusFilter;
  onStatusFilterChange: (val: LocalStatusFilter) => void;
  sortMode: LocalSortMode;
  onSortModeChange: (val: LocalSortMode) => void;
  matchedCount: number;
  totalCount: number;
  failedSeriesCount: number;
  onReset: () => void;
}) {
  if (tab === "settings") return null;

  const hasActiveFilter =
    selectedLib !== "all" ||
    keyword.trim().length > 0 ||
    (tab === "local" && (statusFilter !== "all" || sortMode !== "default"));

  const libCountForTab = (lib: LocalMediaLibraryItem): number => {
    if (tab === "excluded") return lib.excludedCount;
    return lib.localCount;
  };

  return (
    <div className="sskip-filter-panel">
      {/* 上行：媒体库筛选胶囊（按媒体库名称精准过滤） */}
      {libraries.length > 0 && (
        <div className="sskip-lib-row" role="group" aria-label="按媒体库筛选">
          <span className="sskip-lib-label">
            <IcoFolder size={13} />
            <span>媒体库</span>
          </span>
          <div className="sskip-lib-pills">
            <button
              type="button"
              className={`sskip-lib-pill${selectedLib === "all" ? " active" : ""}`}
              onClick={() => onSelectLib("all")}
            >
              <span>全部媒体库</span>
              <span className="sskip-pill-num">{totalCount}</span>
            </button>
            {libraries.map((lib) => {
              const cnt = libCountForTab(lib);
              return (
                <button
                  key={lib.guid}
                  type="button"
                  className={`sskip-lib-pill${selectedLib === lib.guid ? " active" : ""}`}
                  onClick={() => onSelectLib(lib.guid)}
                >
                  <span>{lib.name}</span>
                  <span className="sskip-pill-num">{cnt}</span>
                </button>
              );
            })}
          </div>
        </div>
      )}

      {/* 下行：名称即时搜索 + 分析状态筛选 + 排序 + 重置 */}
      <div className="sskip-search-row">
        <div className="sskip-search-box">
          <IcoSearch size={14} className="sskip-search-ico" />
          <input
            type="text"
            className="sskip-search-input"
            value={keyword}
            placeholder={
              tab === "results"
                ? "搜索剧集名称、季名或媒体库…"
                : tab === "excluded"
                  ? "搜索已排除剧集名称或原因…"
                  : "搜索剧集名称、季名、年份或媒体库…"
            }
            aria-label="搜索剧集名称"
            onChange={(e) => onKeywordChange(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Escape" && keyword) {
                onKeywordChange("");
              }
            }}
          />
          {keyword && (
            <button
              type="button"
              className="sskip-search-clear"
              aria-label="清空搜索"
              onClick={() => onKeywordChange("")}
            >
              <IcoX size={13} />
            </button>
          )}
        </div>

        {tab === "local" && (
          <div className="sskip-status-filters" role="group" aria-label="按分析状态筛选">
            {STATUS_OPTIONS.map((opt) => {
              if (opt.value === "failed" && failedSeriesCount === 0 && statusFilter !== "failed") {
                return null;
              }
              return (
                <button
                  key={opt.value}
                  type="button"
                  className={`sskip-chip-filter${statusFilter === opt.value ? " active" : ""}${
                    opt.value === "failed" ? " is-danger" : ""
                  }`}
                  onClick={() => onStatusFilterChange(opt.value)}
                >
                  <span>{opt.label}</span>
                  {opt.value === "failed" && failedSeriesCount > 0 && (
                    <span className="sskip-pill-num">{failedSeriesCount}</span>
                  )}
                </button>
              );
            })}
          </div>
        )}

        <div className="sskip-search-right">
          {tab === "local" && (
            <select
              className="sskip-select sskip-sort-select"
              aria-label="排序方式"
              value={sortMode}
              onChange={(e) => onSortModeChange(e.target.value as LocalSortMode)}
            >
              <option value="default">默认排序</option>
              <option value="name">名称排序</option>
              <option value="episodes">集数最多</option>
              <option value="unanalyzed">未分析优先</option>
            </select>
          )}

          {hasActiveFilter && (
            <button type="button" className="sskip-reset-btn" onClick={onReset}>
              <IcoReset size={12} />
              <span>重置 ({matchedCount}/{totalCount})</span>
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
