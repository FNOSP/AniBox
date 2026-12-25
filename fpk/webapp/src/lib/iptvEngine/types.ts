// lib/iptvEngine/types.ts —— 内置 IPTV 直播源聚合与测速引擎全量前端类型定义。

export interface IptvSourceItem {
  id: string;
  name: string;
  url: string;
  enabled: boolean;
  format?: "auto" | "m3u" | "txt" | "json";
  ipType?: "all" | "ipv4" | "ipv6";
  kind?: "tv" | "radio" | "mixed";
  useProxy?: boolean;
  userAgent?: string;
  referer?: string;
  groupPrefix?: string;
  priority: number;
  builtinKey?: string;
  lastFetchAt?: number;
  lastStatus?: "ok" | "error" | "";
  lastCount?: number;
  lastError?: string;
  lastLatencyMs?: number;
}

export interface IptvProxyConfig {
  enabled: boolean;
  followDanmuProxy: boolean;
  server: string;
  mode: "selected" | "all";
}

export interface IptvEngineConfig {
  enabled: boolean;
  token: string;
  scheduleEnabled: boolean;
  updateMode: "daily" | "interval";
  dailyHour: number;
  dailyMinute: number;
  intervalHours: number;
  probeEnabled: boolean;
  probeConcurrency: number;
  probeTimeoutSec: number;
  probeKeepUnchecked: boolean;
  maxLinesPerChannel: number;
  ipPreference: "auto" | "ipv4" | "ipv6";
  excludeIPv6: boolean;
  excludeIPv4: boolean;
  mergeSameChannel: boolean;
  relayMode: "direct" | "web_only" | "all";
  epgUrls: string[];
  includeKeywords: string[];
  excludeKeywords: string[];
  hiddenGroups: string[];
  pinnedGroups: string[];
  proxy: IptvProxyConfig;
  sources: IptvSourceItem[];
}

export interface IptvStreamLine {
  url: string;
  sourceId?: string;
  sourceName?: string;
  userAgent?: string;
  referer?: string;
  ipv6?: boolean;
  alive: boolean;
  checked: boolean;
  latencyMs?: number;
  speedBps?: number;
  error?: string;
}

export interface IptvChannelEntry {
  id: string;
  name: string;
  normKey: string;
  group: string;
  kind: "tv" | "radio" | string;
  logo?: string;
  tvgId?: string;
  tvgName?: string;
  catchup?: string;
  lines: IptvStreamLine[];
}

export interface IptvGroupSnapshot {
  name: string;
  kind: "tv" | "radio" | string;
  channels: IptvChannelEntry[];
}

export interface IptvSnapshotStats {
  sourcesTotal: number;
  sourcesOk: number;
  groupsCount: number;
  channelsCount: number;
  radioCount: number;
  totalLines: number;
  aliveLines: number;
  deadFiltered: number;
  multiLineCount: number;
  durationMs: number;
}

export interface IptvSyncProgress {
  running: boolean;
  phase: "idle" | "fetching" | "merging" | "probing" | "saving" | string;
  trigger?: string;
  startedAt?: number;
  sourcesDone: number;
  sourcesTotal: number;
  linesChecked: number;
  linesTotal: number;
  aliveLines: number;
  deadLines: number;
  message?: string;
}

export interface IptvEngineStatus {
  enabled: boolean;
  hasToken: boolean;
  scheduleText: string;
  nextRunAt?: number;
  lastUpdatedAt?: number;
  lastTrigger?: string;
  lastError?: string;
  hasSnapshot: boolean;
  stats: IptvSnapshotStats;
  progress: IptvSyncProgress;
  sourcesCount: number;
  enabledCount: number;
  proxyActive: boolean;
  proxyLabel: string;
  ffmpegReady: boolean;
}

export interface IptvPresetTemplate {
  key: string;
  name: string;
  category: "china" | "radio" | "global" | "docker" | string;
  url: string;
  format: "auto" | "m3u" | "txt" | "json";
  ipType: "all" | "ipv4" | "ipv6";
  kind: "tv" | "radio" | "mixed";
  useProxy: boolean;
  description: string;
}

export interface IptvConfigPayload {
  config: IptvEngineConfig;
  presets: IptvPresetTemplate[];
  danmuProxyReady: boolean;
  danmuProxySummary?: string;
}

export interface IptvSourceTestResult {
  ok: boolean;
  format?: string;
  latencyMs?: number;
  channels?: number;
  groups?: number;
  ipv4Lines?: number;
  ipv6Lines?: number;
  radioCount?: number;
  epgCount?: number;
  samples?: string[];
  error?: string;
}

export interface IptvGroupMeta {
  name: string;
  kind: string;
  count: number;
}

export interface IptvChannelsPayload {
  updated: number;
  stats: IptvSnapshotStats;
  relayMode: string;
  groupMeta: IptvGroupMeta[];
  groups: IptvGroupSnapshot[];
}

export interface IptvProxyProbeItem {
  name: string;
  target: string;
  ok: boolean;
  statusCode?: number;
  latencyMs: number;
  error?: string;
}
