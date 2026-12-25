// lib/builtinIptv/api.ts —— 内置 akiralereal/iptv 后端托管接口与安全管理代理 API 封装。
import type {
  AkiraAlertItem,
  AkiraEpgResponse,
  AkiraGroupRule,
  AkiraPlaylistConfig,
  AkiraPlaylistGroup,
  AkiraPlaylistProfile,
  AkiraProxyTestResult,
  AkiraSystemConfig,
  AkiraUserTokenItem,
  BuiltinIptvStatusInfo,
  ExternalSourceEntry,
  ExternalSourcesResponse,
  ExtractorsStateData,
  ProbeStatusResult,
} from "./types";

const BASE = "/app/anibox/api/bridge/iptv-builtin";
const ADMIN = `${BASE}/admin`;

async function reqJson<T>(url: string, init?: RequestInit): Promise<T> {
  const res = await fetch(url, { credentials: "include", ...init });
  const text = await res.text();
  let data: unknown = {};
  if (text) {
    try {
      data = JSON.parse(text);
    } catch {
      throw new Error(text.slice(0, 200));
    }
  }
  const obj = data as Record<string, unknown>;
  if (!res.ok || obj?.ok === false || obj?.success === false) {
    throw new Error(String(obj?.error || obj?.message || `HTTP ${res.status}`));
  }
  return data as T;
}

// ── 引擎生命周期托管 ──────────────────────────────────────────────────

export async function fetchBuiltinIptvStatus(): Promise<{
  status: BuiltinIptvStatusInfo;
  danmuProxyReady: boolean;
}> {
  const d = await reqJson<{ status: BuiltinIptvStatusInfo; danmuProxyReady?: boolean }>(
    `${BASE}/status`,
  );
  return {
    status: d.status,
    danmuProxyReady: !!d.danmuProxyReady,
  };
}

export async function toggleBuiltinIptv(
  enabled: boolean,
): Promise<{ ok: boolean; error?: string; status: BuiltinIptvStatusInfo }> {
  const res = await fetch(`${BASE}/toggle`, {
    method: "POST",
    credentials: "include",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ enabled }),
  });
  return (await res.json()) as { ok: boolean; error?: string; status: BuiltinIptvStatusInfo };
}

export async function restartBuiltinIptv(): Promise<{
  ok: boolean;
  error?: string;
  status: BuiltinIptvStatusInfo;
}> {
  const res = await fetch(`${BASE}/restart`, {
    method: "POST",
    credentials: "include",
  });
  return (await res.json()) as { ok: boolean; error?: string; status: BuiltinIptvStatusInfo };
}

export async function clearBuiltinIptvLogs(): Promise<void> {
  await reqJson(`${BASE}/logs/clear`, { method: "POST" });
}

export async function syncDanmuProxyToIptv(): Promise<void> {
  await reqJson(`${BASE}/sync-danmu-proxy`, { method: "POST" });
}

export async function triggerIptvRefreshAll(): Promise<string> {
  const d = await reqJson<{ message?: string }>(`${ADMIN}/api/refresh-all`, {
    method: "POST",
  });
  return d.message || "已在后台触发全量刷新";
}

// ── 抓取模块（/api/extractors）────────────────────────────────────────

export async function fetchIptvExtractors(): Promise<ExtractorsStateData> {
  const d = await reqJson<{ data: ExtractorsStateData }>(`${ADMIN}/api/extractors`);
  return d.data;
}

export async function postIptvExtractorsAction(
  body: Record<string, unknown>,
): Promise<ExtractorsStateData | Record<string, unknown>> {
  const d = await reqJson<{ data?: ExtractorsStateData } & Record<string, unknown>>(
    `${ADMIN}/api/extractors`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    },
  );
  return d.data ?? d;
}

// ── 外部自定义源与内置单源 ────────────────────────────────────────────

export async function fetchIptvExternalSources(): Promise<ExternalSourcesResponse> {
  return reqJson<ExternalSourcesResponse>(`${ADMIN}/api/external-sources`);
}

export async function fetchIptvBuiltInSources(): Promise<{
  sources: Array<{ id?: string; name: string; url?: string; group?: string; enabled?: boolean }>;
}> {
  const d = await reqJson<{
    data?: { sources?: Array<{ id?: string; name: string; url?: string; group?: string; enabled?: boolean }> };
  }>(`${ADMIN}/api/built-in-sources`);
  return { sources: d.data?.sources || [] };
}

export async function postIptvExternalSourcesAction(
  body: Record<string, unknown>,
): Promise<Record<string, unknown>> {
  return reqJson<Record<string, unknown>>(`${ADMIN}/api/external-sources`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });
}

export async function addIptvExternalSource(source: Partial<ExternalSourceEntry>): Promise<void> {
  await postIptvExternalSourcesAction({ action: "add", source });
}

export async function fetchIptvProbeStatus(): Promise<ProbeStatusResult> {
  const res = await fetch(`${ADMIN}/api/external-sources`, {
    method: "POST",
    credentials: "include",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ action: "probeStatus" }),
  });
  return (await res.json()) as ProbeStatusResult;
}

// ── 我的频道、多配置档与编排 ──────────────────────────────────────────

export async function fetchIptvMyPlaylist(profile = ""): Promise<{
  data: AkiraPlaylistGroup[];
  originalData: AkiraPlaylistGroup[];
}> {
  const qs = profile && profile !== "default" ? `?profile=${encodeURIComponent(profile)}` : "";
  const d = await reqJson<{ data?: AkiraPlaylistGroup[]; originalData?: AkiraPlaylistGroup[] }>(
    `${ADMIN}/api/my-playlist${qs}`,
  );
  return {
    data: Array.isArray(d.data) ? d.data : [],
    originalData: Array.isArray(d.originalData) ? d.originalData : [],
  };
}

export async function fetchIptvPlaylistConfig(profile = ""): Promise<AkiraPlaylistConfig> {
  const qs = profile && profile !== "default" ? `?profile=${encodeURIComponent(profile)}` : "";
  const d = await reqJson<{ data?: AkiraPlaylistConfig }>(`${ADMIN}/api/my-playlist-config${qs}`);
  return d.data || {};
}

export async function saveIptvPlaylistConfig(
  config: AkiraPlaylistConfig,
  profile = "",
): Promise<void> {
  const qs = profile && profile !== "default" ? `?profile=${encodeURIComponent(profile)}` : "";
  await reqJson(`${ADMIN}/api/my-playlist-config${qs}`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(config),
  });
}

export async function fetchIptvProfiles(): Promise<AkiraPlaylistProfile[]> {
  const d = await reqJson<{ data?: AkiraPlaylistProfile[] }>(`${ADMIN}/api/my-playlist-profiles`);
  return Array.isArray(d.data) ? d.data : [];
}

export async function postIptvProfileAction(body: Record<string, unknown>): Promise<void> {
  await reqJson(`${ADMIN}/api/my-playlist-profiles`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });
}

// ── EPG、别名、分组关键字、去后缀与用户令牌 ──────────────────────────

export async function fetchIptvEpgSources(): Promise<AkiraEpgResponse> {
  return reqJson<AkiraEpgResponse>(`${ADMIN}/api/epg-sources`);
}

export async function postIptvEpgAction(body: Record<string, unknown>): Promise<AkiraEpgResponse> {
  return reqJson<AkiraEpgResponse>(`${ADMIN}/api/epg-sources`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });
}

export async function fetchIptvAliases(): Promise<{
  data: Record<string, string[]>;
  disabled: string[];
}> {
  const d = await reqJson<{ data?: Record<string, string[]>; disabled?: string[] }>(
    `${ADMIN}/api/channel-aliases`,
  );
  return { data: d.data || {}, disabled: d.disabled || [] };
}

export async function postIptvAliasAction(body: Record<string, unknown>): Promise<{
  data: Record<string, string[]>;
  disabled: string[];
}> {
  const d = await reqJson<{ data?: Record<string, string[]>; disabled?: string[] }>(
    `${ADMIN}/api/channel-aliases`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    },
  );
  return { data: d.data || {}, disabled: d.disabled || [] };
}

export async function fetchIptvGroupRules(): Promise<AkiraGroupRule[]> {
  const d = await reqJson<{ data?: AkiraGroupRule[] }>(`${ADMIN}/api/group-keyword-rules`);
  return Array.isArray(d.data) ? d.data : [];
}

export async function postIptvGroupRuleAction(
  body: Record<string, unknown>,
): Promise<AkiraGroupRule[]> {
  const d = await reqJson<{ data?: AkiraGroupRule[] }>(`${ADMIN}/api/group-keyword-rules`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });
  return Array.isArray(d.data) ? d.data : [];
}

export async function fetchIptvNameSuffixes(): Promise<string[]> {
  const d = await reqJson<{ data?: string[] }>(`${ADMIN}/api/name-suffix-rules`);
  return Array.isArray(d.data) ? d.data : [];
}

export async function saveIptvNameSuffixes(suffixes: string[]): Promise<string[]> {
  const d = await reqJson<{ data?: string[] }>(`${ADMIN}/api/name-suffix-rules`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ action: "set", suffixes }),
  });
  return Array.isArray(d.data) ? d.data : [];
}

export async function fetchIptvUsers(): Promise<{
  users: AkiraUserTokenItem[];
  passSet: boolean;
}> {
  const d = await reqJson<{ data?: { users?: AkiraUserTokenItem[] }; passSet?: boolean }>(
    `${ADMIN}/api/users`,
  );
  return {
    users: Array.isArray(d.data?.users) ? d.data.users : [],
    passSet: !!d.passSet,
  };
}

export async function postIptvUserAction(body: Record<string, unknown>): Promise<void> {
  await reqJson(`${ADMIN}/api/users`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });
}

// ── 系统设置、网络代理、备份与健康提醒 ────────────────────────────────

export async function fetchIptvSystemConfig(): Promise<AkiraSystemConfig> {
  return reqJson<AkiraSystemConfig>(`${ADMIN}/api/system-config`);
}

export async function saveIptvSystemConfig(patch: Partial<AkiraSystemConfig>): Promise<void> {
  await reqJson(`${ADMIN}/api/system-config`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(patch),
  });
}

export async function testIptvUpstreamProxy(proxy: string): Promise<AkiraProxyTestResult> {
  const res = await fetch(`${ADMIN}/api/proxy-test`, {
    method: "POST",
    credentials: "include",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ proxy }),
  });
  return (await res.json()) as AkiraProxyTestResult;
}

export async function exportIptvConfigBackup(): Promise<unknown> {
  return reqJson<unknown>(`${ADMIN}/api/config-backup`);
}

export async function importIptvConfigBackup(payload: unknown): Promise<void> {
  await reqJson(`${ADMIN}/api/config-backup`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(payload),
  });
}

export async function fetchIptvAlerts(): Promise<AkiraAlertItem[]> {
  try {
    const d = await reqJson<{ data?: { alerts?: AkiraAlertItem[] } | AkiraAlertItem[] }>(
      `${ADMIN}/api/alerts`,
    );
    if (Array.isArray(d.data)) return d.data;
    if (d.data && Array.isArray(d.data.alerts)) return d.data.alerts;
    return [];
  } catch {
    return [];
  }
}
