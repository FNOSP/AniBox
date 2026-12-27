// lib/smartSkipApi.ts —— 桌面端 NAS 本地片头片尾分析 API 封装（经 Rust ABK1_ 签名代理调用 NAS /api/v1/analysis/*）。
import { invoke } from "@tauri-apps/api/core";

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

function nasCall<T>(method: "GET" | "POST", path: string, body?: unknown): Promise<T> {
  return invoke<T>("nas_service_api_call", {
    method,
    path,
    body: body ?? null,
  });
}

export function fetchSmartSkipList(): Promise<SmartSkipListSnapshot> {
  return nasCall<SmartSkipListSnapshot>("GET", "/api/v1/analysis/list");
}

export function scanLocalSeriesForSkip(force = false): Promise<LocalScanResult> {
  return nasCall<LocalScanResult>("POST", "/api/v1/analysis/scan-local", { force });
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
  return nasCall("POST", "/api/v1/analysis/analyze-season", params);
}

export function updateSmartSkipConfig(cfg: SmartSkipConfig): Promise<SmartSkipConfig> {
  return nasCall<SmartSkipConfig>("POST", "/api/v1/analysis/smart-skip-config", cfg);
}

export function deleteSmartSkipCache(params: {
  episodeGuid?: string;
  seasonGuid?: string;
}): Promise<{ ok: boolean; removed: number }> {
  return nasCall("POST", "/api/v1/analysis/delete", params);
}

export function clearAllSmartSkipCache(): Promise<{ ok: boolean }> {
  return nasCall("POST", "/api/v1/analysis/clear", {});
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
  return nasCall("POST", "/api/v1/analysis/segment/update", params);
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
