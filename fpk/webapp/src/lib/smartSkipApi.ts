// lib/smartSkipApi.ts —— NAS 本地片头片尾分析独立页面 API 封装与格式化工具。

export interface SmartSkipConfig {
  enabled: boolean;
  skipIntro: boolean;
  skipCredits: boolean;
  autoSkip: boolean;
  autoAnalyzeOnPlay: boolean;
  scheduleEnabled: boolean;
  scheduleIntervalHours: number;
  introWindowSec: number;
  outroWindowSec: number;
  minSegmentSec: number;
  maxSegmentSec: number;
  corrThreshold: number;
  maxEpisodesPerSeason: number;
  scanRecap: boolean;
  scanPreview: boolean;
  fallbackWeb: boolean;
}

export interface SmartSkipSegmentItem {
  episodeGuid: string;
  seasonGuid?: string;
  seriesTitle?: string;
  seasonTitle?: string;
  episodeNumber?: number;
  introStart: number;
  introEnd: number;
  creditsStart: number;
  creditsEnd: number;
  duration: number;
  confidence: number;
  source: string;
  updatedAt: number;
}

export interface SmartSkipTaskItem {
  guid: string;
  type: string;
  title?: string;
  status: "IDLE" | "PENDING" | "RUNNING" | "COMPLETED" | "FAILED" | string;
  progress: number;
  total: number;
  completed: number;
  message?: string;
  updatedAt: number;
}

export interface SmartSkipListSnapshot {
  ok: boolean;
  ffmpegPath: string;
  ffmpegReady: boolean;
  config: SmartSkipConfig;
  segments: SmartSkipSegmentItem[];
  tasks: SmartSkipTaskItem[];
}

export interface LocalSeasonItem {
  seasonGuid: string;
  seasonNumber: number;
  title: string;
  episodeCount: number;
  analyzedCount: number;
  fsType: string;
  accessMode?: "direct" | "loopback" | string;
}

export interface LocalSeriesItem {
  seriesGuid: string;
  title: string;
  poster?: string;
  year?: string;
  fsType: string;
  libraryGuid?: string;
  libraryName?: string;
  seasons: LocalSeasonItem[];
}

export interface ExcludedSeriesItem {
  seriesGuid: string;
  title: string;
  reason: string;
  libraryGuid?: string;
  libraryName?: string;
}

export interface LocalMediaLibraryItem {
  guid: string;
  name: string;
  localCount: number;
  excludedCount: number;
  totalCount: number;
  seasonCount: number;
  episodeCount: number;
}

export interface LocalScanSummary {
  mediaLibCount: number;
  totalSeries: number;
  totalSeasons: number;
  totalEpisodes: number;
  localSeriesCount: number;
  localSeasonCount: number;
  localEpisodeCount: number;
  excludedSeriesCount: number;
  skippedSingleCount: number;
  permissionFallbackSeasons: number;
}

export interface LocalScanResult {
  ok: boolean;
  localSeries: LocalSeriesItem[];
  excludedSeries: ExcludedSeriesItem[];
  libraries?: LocalMediaLibraryItem[];
  localCount: number;
  excludedCount: number;
  summary?: LocalScanSummary;
}

async function reqJson<T>(url: string, init?: RequestInit): Promise<T> {
  const res = await fetch(url, {
    credentials: "include",
    ...init,
    headers: {
      "Content-Type": "application/json",
      ...(init?.headers ?? {}),
    },
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) {
    throw new Error(String((data as any)?.error || `请求失败 (${res.status})`));
  }
  return data as T;
}

export function fetchSmartSkipList(): Promise<SmartSkipListSnapshot> {
  return reqJson<SmartSkipListSnapshot>("/app/anibox/api/bridge/smart-skip/list");
}

export function scanLocalSeriesForSkip(force = false): Promise<LocalScanResult> {
  return reqJson<LocalScanResult>("/app/anibox/api/bridge/smart-skip/scan-local", {
    method: "POST",
    body: JSON.stringify({ force }),
  });
}

export function triggerAnalyzeSeason(params: {
  seasonGuid: string;
  seriesTitle?: string;
  seasonTitle?: string;
  force?: boolean;
}): Promise<{
  ok: boolean;
  task: SmartSkipTaskItem;
  localEpisodes: number;
  excludedCount: number;
  totalEpisodes?: number;
}> {
  return reqJson("/app/anibox/api/bridge/smart-skip/analyze-season", {
    method: "POST",
    body: JSON.stringify(params),
  });
}

export async function updateSmartSkipConfig(cfg: SmartSkipConfig): Promise<SmartSkipConfig> {
  const res = await reqJson<{ ok: boolean; config: SmartSkipConfig }>(
    "/app/anibox/api/bridge/smart-skip/config",
    {
      method: "POST",
      body: JSON.stringify(cfg),
    },
  );
  return res.config;
}

export function deleteSmartSkipCache(params: {
  episodeGuid?: string;
  seasonGuid?: string;
}): Promise<{ ok: boolean; removed: number }> {
  return reqJson("/app/anibox/api/bridge/smart-skip/delete", {
    method: "POST",
    body: JSON.stringify(params),
  });
}

export function clearAllSmartSkipCache(): Promise<{ ok: boolean }> {
  return reqJson("/app/anibox/api/bridge/smart-skip/clear", {
    method: "POST",
    body: "{}",
  });
}

export function updateSmartSkipSegment(params: {
  episodeGuid: string;
  seasonGuid?: string;
  introStart: number;
  introEnd: number;
  creditsStart: number;
  creditsEnd: number;
  applyToSeason?: boolean;
}): Promise<{ ok: boolean; updated: number }> {
  return reqJson("/app/anibox/api/bridge/smart-skip/segment/update", {
    method: "POST",
    body: JSON.stringify(params),
  });
}

export function parseSkipTimeInput(raw: string): number {
  const s = raw.trim();
  if (!s || s === "--:--") return 0;
  if (s.includes(":")) {
    const parts = s.split(":").map((x) => Number(x.trim()));
    if (parts.some((n) => !Number.isFinite(n) || n < 0)) return NaN;
    if (parts.length === 2) return parts[0] * 60 + parts[1];
    if (parts.length === 3) return parts[0] * 3600 + parts[1] * 60 + parts[2];
    return NaN;
  }
  const v = Number(s);
  return Number.isFinite(v) && v >= 0 ? v : NaN;
}

export function formatSkipTime(sec: number): string {
  if (!Number.isFinite(sec) || sec <= 0) return "--:--";
  const total = Math.round(sec);
  const m = Math.floor(total / 60);
  const s = total % 60;
  return `${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
}

export function formatSkipRange(start: number, end: number): string {
  if (!(end > start)) return "未检出";
  return `${formatSkipTime(start)} - ${formatSkipTime(end)}`;
}
