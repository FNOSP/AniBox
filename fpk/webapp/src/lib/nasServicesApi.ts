// lib/nasServicesApi.ts —— NAS 增强服务（授权码 / 内置 danmu_api / 智能片头片尾）API 封装。

export interface ClientInstanceInfo {
  instanceId: string;
  instanceLabel: string;
  clientVersion: string;
  platform: string;
  firstSeenAt: number;
  lastSeenAt: number;
  lastIp: string;
  revoked: boolean;
}

export interface ClientAuthSnapshot {
  enabled: boolean;
  authCode: string;
  protocol: string;
  instances: ClientInstanceInfo[];
}

export interface BuiltinDanmuStatusInfo {
  enabled: boolean;
  running: boolean;
  available: boolean;
  nodePath: string;
  nodeVersion: string;
  entryPath: string;
  port: number;
  pid: number;
  lastError?: string;
  startedAt?: number;
  recentLogs?: string[];
}

export interface SmartSkipConfigInfo {
  enabled: boolean;
  skipIntro: boolean;
  skipCredits: boolean;
  autoSkip: boolean;
  scanRecap: boolean;
  scanPreview: boolean;
  fallbackWeb: boolean;
}

export interface SmartSkipSummaryInfo {
  ffmpegPath: string;
  ffmpegReady: boolean;
  segmentCount: number;
  config: SmartSkipConfigInfo;
}

async function fetchJson<T>(url: string, init?: RequestInit): Promise<T> {
  const res = await fetch(url, { credentials: "include", ...init });
  const data = await res.json();
  return data as T;
}

export async function fetchClientAuthStatus(): Promise<ClientAuthSnapshot> {
  const d = await fetchJson<ClientAuthSnapshot & { ok?: boolean }>(
    "/app/anibox/api/bridge/client-auth/status",
  );
  return {
    enabled: !!d.enabled,
    authCode: d.authCode || "",
    protocol: d.protocol || "ABK1",
    instances: Array.isArray(d.instances) ? d.instances : [],
  };
}

export async function toggleClientAuth(enabled: boolean): Promise<boolean> {
  const d = await fetchJson<{ ok?: boolean; enabled?: boolean }>(
    "/app/anibox/api/bridge/client-auth/toggle",
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ enabled }),
    },
  );
  return !!d.enabled;
}

export async function regenerateClientAuthCode(): Promise<string> {
  const d = await fetchJson<{ ok?: boolean; authCode?: string }>(
    "/app/anibox/api/bridge/client-auth/regenerate",
    { method: "POST" },
  );
  return d.authCode || "";
}

export async function revokeClientInstance(instanceId: string, del = true): Promise<void> {
  await fetchJson("/app/anibox/api/bridge/client-auth/revoke-instance", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ instanceId, delete: del }),
  });
}

export async function fetchBuiltinDanmuStatus(): Promise<BuiltinDanmuStatusInfo> {
  const d = await fetchJson<{ status?: BuiltinDanmuStatusInfo }>(
    "/app/anibox/api/bridge/danmu-builtin/status",
  );
  return (
    d.status ?? {
      enabled: false,
      running: false,
      available: false,
      nodePath: "",
      nodeVersion: "",
      entryPath: "",
      port: 0,
      pid: 0,
    }
  );
}

export async function toggleBuiltinDanmu(
  enabled: boolean,
): Promise<{ ok: boolean; error?: string; status: BuiltinDanmuStatusInfo }> {
  const d = await fetchJson<{ ok?: boolean; error?: string; status: BuiltinDanmuStatusInfo }>(
    "/app/anibox/api/bridge/danmu-builtin/toggle",
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ enabled }),
    },
  );
  return { ok: !!d.ok, error: d.error, status: d.status };
}

export async function restartBuiltinDanmu(): Promise<{
  ok: boolean;
  error?: string;
  status: BuiltinDanmuStatusInfo;
}> {
  const d = await fetchJson<{ ok?: boolean; error?: string; status: BuiltinDanmuStatusInfo }>(
    "/app/anibox/api/bridge/danmu-builtin/restart",
    { method: "POST" },
  );
  return { ok: !!d.ok, error: d.error, status: d.status };
}

export interface BuiltinDanmuConfigInfo {
  sources: string[];
  mergeSourcePairs: string;
  token: string;
  adminTokenSet?: boolean;
  rateLimit: number;
  otherServer: string;
  animeTitleSimplified: boolean;
  bilibiliCookieSet: boolean;
  doubanCookieSet: boolean;
}

export interface BuiltinDanmuConfigSavePayload {
  sources?: string[];
  mergeSourcePairs?: string;
  token?: string;
  rateLimit?: number;
  otherServer?: string;
  animeTitleSimplified?: boolean;
  bilibiliCookie?: string;
  doubanCookie?: string;
}

export async function fetchBuiltinDanmuConfig(): Promise<BuiltinDanmuConfigInfo> {
  const d = await fetchJson<{ config?: BuiltinDanmuConfigInfo }>(
    "/app/anibox/api/bridge/danmu-builtin/config",
  );
  return (
    d.config ?? {
      sources: [
        "douban",
        "360",
        "tencent",
        "youku",
        "iqiyi",
        "imgo",
        "bilibili",
        "migu",
        "renren",
        "hanjutv",
      ],
      mergeSourcePairs: "",
      token: "87654321",
      adminTokenSet: true,
      rateLimit: 0,
      otherServer: "",
      animeTitleSimplified: true,
      bilibiliCookieSet: false,
      doubanCookieSet: false,
    }
  );
}

export async function saveBuiltinDanmuConfig(
  payload: BuiltinDanmuConfigSavePayload,
): Promise<BuiltinDanmuConfigInfo> {
  const d = await fetchJson<{ config?: BuiltinDanmuConfigInfo }>(
    "/app/anibox/api/bridge/danmu-builtin/config",
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload),
    },
  );
  return d.config!;
}

export async function fetchSmartSkipSummary(): Promise<SmartSkipSummaryInfo> {
  const d = await fetchJson<SmartSkipSummaryInfo>(
    "/app/anibox/api/bridge/smart-skip/summary",
  );
  return {
    ffmpegPath: d.ffmpegPath || "",
    ffmpegReady: !!d.ffmpegReady,
    segmentCount: Number(d.segmentCount || 0),
    config: d.config ?? {
      enabled: true,
      skipIntro: true,
      skipCredits: true,
      autoSkip: false,
      scanRecap: false,
      scanPreview: false,
      fallbackWeb: true,
    },
  };
}

export async function saveSmartSkipConfig(
  cfg: SmartSkipConfigInfo,
): Promise<SmartSkipConfigInfo> {
  const d = await fetchJson<{ config?: SmartSkipConfigInfo }>(
    "/app/anibox/api/bridge/smart-skip/config",
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(cfg),
    },
  );
  return d.config ?? cfg;
}

export async function clearSmartSkipSegments(): Promise<void> {
  await fetchJson("/app/anibox/api/bridge/smart-skip/clear", { method: "POST" });
}
