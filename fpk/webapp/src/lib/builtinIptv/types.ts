// lib/builtinIptv/types.ts —— 内置 akiralereal/iptv 直播源引擎全量前端类型定义。

export interface BuiltinIptvStatusInfo {
  enabled: boolean;
  running: boolean;
  available: boolean;
  version?: string;
  nodePath: string;
  nodeVersion: string;
  entryPath: string;
  dataDir: string;
  port: number;
  pid: number;
  pass?: string;
  hasPass?: boolean;
  lastError?: string;
  startedAt?: number;
  recentLogs?: string[];
}

export interface ExtractorConfigField {
  key: string;
  label: string;
  type?: "text" | "string" | "password" | "secret" | "number" | "boolean" | "select" | "textarea" | string;
  secret?: boolean;
  hidden?: boolean;
  placeholder?: string;
  description?: string;
  default?: unknown;
  min?: number;
  max?: number;
  options?: Array<string | { value: string | number; label: string }>;
}

export interface ExtractorModuleHealth {
  status: "idle" | "ok" | "empty" | "failed" | "risk" | string;
  lastAttemptAt?: number | null;
  lastSuccessAt?: number | null;
  lastError?: string;
  consecutiveFailures?: number;
  channelCount?: number;
  skippedCount?: number;
  warnings?: string[];
  credentialRejected?: string;
}

export interface ExtractorModuleItem {
  id: string;
  name: string;
  description: string;
  category: string;
  region: string;
  regionIsArea?: boolean;
  county?: boolean;
  helper?: string;
  enabled: boolean;
  enabledProxied?: boolean;
  enabledEnv?: string;
  enableNotice?: string;
  outbound?: string; // "proxy" 时走网络代理
  configSchema: ExtractorConfigField[];
  config: Record<string, unknown>;
  secretsSet?: Record<string, boolean>;
  secretHints?: Record<string, string>;
  envProvided?: Record<string, string>;
  refreshMinutes: number;
  defaultRefreshMinutes: number;
  minRefreshMinutes: number;
  maxRefreshMinutes: number;
  refreshConfigurable: boolean;
  health: ExtractorModuleHealth;
  sourceId: string;
}

export interface ExtractorsStateData {
  corrupt?: boolean;
  modules: ExtractorModuleItem[];
  contentFlags: {
    enableBuiltInSources: boolean;
    enableBuiltInSubscriptions: boolean;
  };
}

export interface ExternalSourceEntry {
  id?: string;
  name: string;
  mode: "subscription" | "direct" | "web" | string;
  enabled?: boolean;
  subscriptionUrl?: string;
  m3u8Url?: string;
  webUrl?: string;
  group?: string;
  userAgent?: string;
  referer?: string;
  useProxy?: boolean;
  ignoreSourceGroups?: boolean;
  refreshInterval?: number;
  parsedChannels?: Array<{ name: string; url: string; group?: string }>;
  lastUpdated?: string | number | null;
}

export interface ExternalSourcesResponse {
  success: boolean;
  data?: {
    updateOnStartup?: boolean;
    sources?: ExternalSourceEntry[];
  };
  fetchStatus?: Record<string, { ok?: boolean; error?: string; at?: number }>;
  proxy?: string;
  message?: string;
}

export interface ProbeStatusResult {
  success?: boolean;
  running?: boolean;
  done?: number;
  total?: number;
  alive?: number;
  dead?: number;
  sourceName?: string;
  results?: Array<{ name: string; url: string; ok: boolean; status?: number; ms?: number; error?: string }>;
  message?: string;
}

export interface AkiraPlaylistChannel {
  id?: string;
  name: string;
  originalName?: string;
  url: string;
  logo?: string;
  group?: string;
  source?: string;
  tvgId?: string;
  radio?: boolean;
  hidden?: boolean;
}

export interface AkiraPlaylistGroup {
  name: string;
  originalName?: string;
  channels: AkiraPlaylistChannel[];
}

export interface AkiraPlaylistProfile {
  id: string;
  name: string;
}

export interface AkiraPlaylistConfig {
  hiddenChannels?: string[];
  deletedGroups?: string[];
  groupOrder?: string[];
  groupRenameMap?: Record<string, string>;
  disabledSources?: string[];
  [key: string]: unknown;
}

export interface AkiraEpgSourceItem {
  name: string;
  url: string;
  enabled: boolean;
  format?: string;
  priority?: number;
  overrideOfficial?: boolean;
  lastUpdated?: string | number | null;
  lastStatus?: string | null;
  channelCount?: number;
  matchedCount?: number;
}

export interface AkiraEpgResponse {
  success: boolean;
  data?: {
    enabled: boolean;
    officialModules?: string[];
    sources: AkiraEpgSourceItem[];
  };
  officialModules?: Array<{ id: string; name: string }>;
  message?: string;
}

export interface AkiraGroupRule {
  group: string;
  keywords: string[];
  groupKeywords?: string[];
  sortByKeywords?: boolean;
  enabled?: boolean;
}

export interface AkiraUserTokenItem {
  id: string;
  name: string;
  token: string;
  enabled: boolean;
  profile?: string;
  expiresAt?: string | null;
  note?: string;
}

export interface AkiraSystemConfig {
  port?: number;
  host?: string;
  rateType?: number;
  pass?: string;
  enableHDR?: boolean;
  enableH265?: boolean;
  programInfoUpdateInterval?: string | number;
  refreshToken?: boolean;
  adminPath?: string;
  enableMigu?: boolean;
  enableBuiltInSources?: boolean;
  enableBuiltInSubscriptions?: boolean;
  enableExtractors?: boolean;
  enableDisplayNameUnify?: boolean;
  enableTvgNormalize?: boolean;
  enableClientDispatch?: boolean;
  cctvLogoStyle?: "dark" | "light" | "blue" | string;
  proxy?: string;
  proxyEnvFallback?: boolean;
  proxyModules?: Array<{ id: string; name: string; hosts?: string[] }>;
  envOverrides?: Record<string, boolean>;
}

export interface AkiraProxyTestResult {
  success: boolean;
  ok?: boolean;
  message?: string;
  results?: Array<{
    name: string;
    ok: boolean;
    status?: number;
    ms?: number;
    latencyMs?: number;
    error?: string;
  }>;
}

export interface AkiraAlertItem {
  id?: string;
  level?: "error" | "warn" | "info" | string;
  title?: string;
  message?: string;
  source?: string;
  at?: number;
}

export interface IptvCommunityPreset {
  key: string;
  name: string;
  category: "china" | "radio" | "global" | "docker";
  url: string;
  group: string;
  useProxy: boolean;
  description: string;
}
