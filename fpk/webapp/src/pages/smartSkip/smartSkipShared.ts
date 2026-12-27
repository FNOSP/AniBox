import type {
  ExcludedSeriesItem,
  LocalMediaLibraryItem,
  LocalSeriesItem,
  SmartSkipSegmentItem,
  SmartSkipTaskItem,
} from "../../lib/smartSkipApi";

export type SkipTab = "local" | "results" | "excluded" | "settings";
export type LocalStatusFilter = "all" | "unanalyzed" | "partial" | "done" | "failed";
export type LocalSortMode = "default" | "name" | "episodes" | "unanalyzed";
export type TaskStatusFilter = "all" | "active" | "completed" | "failed";

export interface SegmentGroup {
  key: string;
  seasonGuid: string;
  seriesTitle: string;
  seasonTitle: string;
  title: string;
  poster: string;
  libraryGuid: string;
  libraryName: string;
  items: SmartSkipSegmentItem[];
}

export interface EditSegForm {
  seasonGuid: string;
  introStart: string;
  introEnd: string;
  creditsStart: string;
  creditsEnd: string;
  applyToSeason: boolean;
}

export function taskStatusLabel(status: string): string {
  switch (status) {
    case "PENDING":
      return "排队中";
    case "RUNNING":
      return "分析中";
    case "COMPLETED":
      return "已完成";
    case "FAILED":
      return "失败";
    default:
      return status || "空闲";
  }
}

export function normalizeLibKey(libGuid?: string): string {
  return libGuid && libGuid.trim() ? libGuid.trim() : "_unassigned";
}

/** 支持空格分隔多关键词、大小写不敏感模糊匹配 */
export function matchesKeyword(keyword: string, ...fields: Array<string | undefined | null>): boolean {
  const q = keyword.trim().toLowerCase();
  if (!q) return true;
  const tokens = q.split(/\s+/).filter(Boolean);
  if (tokens.length === 0) return true;
  const hay = fields
    .filter((f): f is string => typeof f === "string" && f.length > 0)
    .join(" ")
    .toLowerCase();
  return tokens.every((tk) => hay.includes(tk));
}

export function deriveLibraryOptions(
  serverLibs: LocalMediaLibraryItem[],
  localSeries: LocalSeriesItem[],
  excludedSeries: ExcludedSeriesItem[],
): LocalMediaLibraryItem[] {
  if (serverLibs.length > 0) return serverLibs;
  const map = new Map<string, LocalMediaLibraryItem>();
  const ensure = (guid?: string, name?: string): LocalMediaLibraryItem => {
    const k = normalizeLibKey(guid);
    let item = map.get(k);
    if (!item) {
      item = {
        guid: k,
        name: name?.trim() || (k === "_unassigned" ? "未分类" : k),
        localCount: 0,
        excludedCount: 0,
        totalCount: 0,
        seasonCount: 0,
        episodeCount: 0,
      };
      map.set(k, item);
    }
    return item;
  };
  for (const s of localSeries) {
    if (!s.libraryGuid && !s.libraryName) continue;
    const item = ensure(s.libraryGuid, s.libraryName);
    item.localCount += 1;
    item.totalCount += 1;
    item.seasonCount += s.seasons.length;
    item.episodeCount += s.seasons.reduce((acc, sea) => acc + sea.episodeCount, 0);
  }
  for (const ex of excludedSeries) {
    if (!ex.libraryGuid && !ex.libraryName) continue;
    const item = ensure(ex.libraryGuid, ex.libraryName);
    item.excludedCount += 1;
    item.totalCount += 1;
  }
  return Array.from(map.values());
}

export function classifySeriesStatus(
  series: LocalSeriesItem,
  taskBySeason: Map<string, SmartSkipTaskItem>,
): { hasFailed: boolean; totalEps: number; analyzedEps: number; unanalyzedSeasons: number } {
  let hasFailed = false;
  let totalEps = 0;
  let analyzedEps = 0;
  let unanalyzedSeasons = 0;
  for (const sea of series.seasons) {
    totalEps += sea.episodeCount;
    analyzedEps += Math.min(sea.analyzedCount, sea.episodeCount);
    if (sea.analyzedCount === 0) unanalyzedSeasons += 1;
    if (taskBySeason.get(sea.seasonGuid)?.status === "FAILED") hasFailed = true;
  }
  return { hasFailed, totalEps, analyzedEps, unanalyzedSeasons };
}

export function filterAndSortLocalSeries(
  seriesList: LocalSeriesItem[],
  opts: {
    selectedLib: string;
    keyword: string;
    statusFilter: LocalStatusFilter;
    sortMode: LocalSortMode;
    taskBySeason: Map<string, SmartSkipTaskItem>;
  },
): LocalSeriesItem[] {
  const { selectedLib, keyword, statusFilter, sortMode, taskBySeason } = opts;
  const filtered = seriesList.filter((s) => {
    if (selectedLib !== "all" && normalizeLibKey(s.libraryGuid) !== selectedLib) {
      return false;
    }
    const seasonNames = s.seasons.map((sea) => sea.title).join(" ");
    if (!matchesKeyword(keyword, s.title, s.year, s.libraryName, seasonNames)) {
      return false;
    }
    if (statusFilter === "all") return true;
    const st = classifySeriesStatus(s, taskBySeason);
    switch (statusFilter) {
      case "unanalyzed":
        return st.analyzedEps === 0;
      case "partial":
        return st.analyzedEps > 0 && st.analyzedEps < st.totalEps;
      case "done":
        return st.totalEps > 0 && st.analyzedEps >= st.totalEps;
      case "failed":
        return st.hasFailed;
      default:
        return true;
    }
  });

  if (sortMode === "default") return filtered;
  const sorted = [...filtered];
  sorted.sort((a, b) => {
    if (sortMode === "name") {
      return a.title.localeCompare(b.title, "zh-CN");
    }
    const sa = classifySeriesStatus(a, taskBySeason);
    const sb = classifySeriesStatus(b, taskBySeason);
    if (sortMode === "episodes") {
      return sb.totalEps - sa.totalEps || a.title.localeCompare(b.title, "zh-CN");
    }
    if (sortMode === "unanalyzed") {
      const ra = sa.totalEps > 0 ? sa.analyzedEps / sa.totalEps : 1;
      const rb = sb.totalEps > 0 ? sb.analyzedEps / sb.totalEps : 1;
      if (ra !== rb) return ra - rb;
      return sb.totalEps - sa.totalEps;
    }
    return 0;
  });
  return sorted;
}
