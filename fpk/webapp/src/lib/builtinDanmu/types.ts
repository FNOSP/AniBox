// lib/builtinDanmu/types.ts —— 内置多平台弹幕引擎全量类型定义。

export interface BuiltinDanmuStatusInfo {
  enabled: boolean;
  running: boolean;
  available: boolean;
  nodePath: string;
  nodeVersion: string;
  entryPath: string;
  port: number;
  pid: number;
  token?: string;
  lastError?: string;
  startedAt?: number;
  recentLogs?: string[];
}

export type EnvCategoryKey = "api" | "source" | "match" | "danmu" | "cache" | "system";

export type EnvFieldType =
  | "text"
  | "number"
  | "boolean"
  | "select"
  | "multi-select"
  | "map"
  | "combo";

export interface EnvVarMeta {
  category: EnvCategoryKey;
  type: EnvFieldType;
  description?: string;
  options?: string[];
  sources?: string[];
  min?: number;
  max?: number;
  sensitive?: boolean;
  accessor?: string;
}

export interface CategorizedEnvItem {
  key: string;
  value: unknown;
  type: EnvFieldType;
  description: string;
  options?: string[];
}

export interface DanmuEngineConfigResponse {
  message?: string;
  version?: string;
  envs: Record<string, unknown>;
  categorizedEnvVars: Record<string, CategorizedEnvItem[]>;
  envVarConfig: Record<string, EnvVarMeta>;
  originalEnvVars: Record<string, string>;
  hasAdminToken?: boolean;
}

export type CacheClearItemKey =
  | "searchCache"
  | "commentCache"
  | "requestHistory"
  | "animes"
  | "bangumiData"
  | "episodeIds"
  | "episodeNum"
  | "lastSelectMap";

export interface CacheClearResult {
  success: boolean;
  message: string;
  clearedItems?: Record<string, number>;
  failedBackends?: string[];
  restartRequired?: boolean;
}

export interface BiliCookieStatusResult {
  isValid: boolean;
  uname?: string;
  expiresAt?: number;
  checked?: string;
  error?: string;
}

export interface BiliQrGenerateResult {
  url: string;
  qrcode_key: string;
}

export interface BiliQrCheckResult {
  code: number;
  message: string;
  cookie?: string;
}

export interface DanmuAnimeItem {
  animeId: number;
  animeTitle: string;
  imageUrl?: string;
  type?: string;
  typeDescription?: string;
  episodeCount?: number;
  startDate?: string;
  source?: string;
}

export interface DanmuEpisodeItem {
  episodeId: number;
  episodeNumber?: string | number;
  episodeTitle?: string;
}

export interface DanmuMatchItem {
  episodeId: number;
  animeId: number;
  animeTitle: string;
  episodeTitle?: string;
  type?: string;
  typeDescription?: string;
  shift?: number;
}

export interface ParsedDanmuComment {
  time: number;
  mode: number;
  color: string;
  text: string;
}

export interface FavoriteSchedule {
  enabled?: boolean;
  frequency: "daily" | "weekly";
  weekday?: number;
  time: string;
}

export interface FavoriteItem {
  keyword: string;
  animeTitle?: string;
  imageUrl?: string;
  animeCount?: number;
  sources?: string[];
  updatedAt?: string;
  createdAt?: string;
  schedule?: FavoriteSchedule | null;
}

export interface FavoriteListResponse {
  success: boolean;
  favorites: FavoriteItem[];
  favoriteSupported?: boolean;
  scheduledRefreshSupported?: boolean;
  favoriteSupportMessage?: string;
}

export interface LocalDanmuResource {
  resourceKey: string;
  videoId?: string;
  title: string;
  year?: number | null;
  type: "tv" | "movie" | "ova" | "special" | string;
  season: number | null;
  episode: number | null;
  filename: string;
  size: number;
  format?: string;
  status: "ready" | "failed" | "pending" | string;
  count: number;
  updatedAt?: string;
}

export interface LocalDanmuGroup {
  groupKey: string;
  title: string;
  year?: number | null;
  type: string;
  season: number | null;
  episodeCount: number;
  count: number;
  episodes: LocalDanmuResource[];
}

export interface LocalDanmuListResponse {
  success: boolean;
  resources: LocalDanmuResource[];
  groups: LocalDanmuGroup[];
}

export interface RequestRecordItem {
  requestId?: string | null;
  interface: string;
  params?: Record<string, unknown> | null;
  timestamp?: string;
  method: string;
  clientIp?: string;
  statusCode?: number;
}

export interface RequestRecordsResponse {
  records: RequestRecordItem[];
  todayReqNum: number;
}

export interface TraceDiagnosisNode {
  name: string;
  count: number;
  rawCount?: number | null;
  zero?: boolean;
}

export interface TraceDiagnosis {
  conclusion: string;
  zeroStep?: string | null;
  chain?: TraceDiagnosisNode[];
}

export interface TraceTable {
  columns: string[];
  rows: unknown[][];
}

export interface TraceStepChange {
  label?: string;
  config?: string;
  context?: unknown;
  before?: unknown;
  after?: unknown;
  kept?: unknown;
  removed?: unknown;
  table?: TraceTable;
}

export interface TraceStep {
  name: string;
  status?: string;
  durationMs?: number;
  reason?: string;
  inputs?: Record<string, unknown>;
  outputs?: Record<string, unknown>;
  error?: unknown;
  table?: TraceTable;
  changes?: TraceStepChange[];
}

export interface TraceConfigCoverage {
  name: string;
  accessor?: string;
  category: string;
  description?: string;
  value: unknown;
  used: boolean;
  hit?: boolean;
  step?: string | null;
  effectStep?: string | null;
}

export interface InterfaceTraceDetail {
  id: string;
  method: string;
  statusCode?: number;
  path?: string;
  query?: string;
  timestamp?: string;
  clientIp?: string;
  totalMs?: number;
  prepareMs?: number;
  handlerMs?: number;
  diagnosis?: TraceDiagnosis | null;
  steps: TraceStep[];
  configs: TraceConfigCoverage[];
}

export interface ParsedEngineLog {
  id: number;
  timestamp: string;
  level: string;
  message: string;
  category: string;
}

export type EngineProxyMode = "overseas" | "all";

export interface EngineProxyConfig {
  enabled: boolean;
  mode: EngineProxyMode;
  server: string;
  extraNoProxy: string;
  reverseProxy: string;
  effectiveUrl?: string;
}

export interface EngineProxyProbeItem {
  name: string;
  target: string;
  ok: boolean;
  statusCode?: number;
  latencyMs: number;
  error?: string;
}

export interface StreamSourceProgress {
  source: string;
  label: string;
  status: "hit" | "empty" | "error";
  elapsedMs: number;
  addedCount: number;
  error?: string;
}

export interface StreamSearchStartEvent {
  query: string;
  sources: string[];
  totalCount: number;
  fromCache?: boolean;
}

export interface StreamSearchBatchEvent {
  source: string;
  label: string;
  status: "hit" | "empty" | "error";
  elapsedMs: number;
  addedCount: number;
  animes: DanmuAnimeItem[];
  doneCount: number;
  totalCount: number;
  pending: string[];
  error?: string;
  fromCache?: boolean;
}

export interface StreamSearchDoneEvent {
  totalAnimes: number;
  doneCount: number;
  totalCount: number;
  elapsedMs: number;
  fromCache?: boolean;
}

export interface StreamMatchParsedEvent {
  fileName: string;
  title: string;
  season: number | null;
  episode: number | null;
  year: number | null;
  sources: string[];
  totalCount: number;
}

export interface StreamMatchBatchEvent {
  source: string;
  label: string;
  status: "hit" | "empty" | "error";
  elapsedMs: number;
  matches: (DanmuMatchItem & { source?: string })[];
  doneCount: number;
  totalCount: number;
  pending: string[];
  error?: string;
  fromCache?: boolean;
}

export interface StreamMatchDoneEvent {
  totalMatches: number;
  doneCount: number;
  totalCount: number;
  elapsedMs: number;
  fromCache?: boolean;
}
