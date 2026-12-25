// lib/iptvEngine/api.ts —— 内置 IPTV 直播源引擎后端 API 封装。
import type {
  IptvChannelsPayload,
  IptvConfigPayload,
  IptvEngineConfig,
  IptvEngineStatus,
  IptvProxyProbeItem,
  IptvSourceItem,
  IptvSourceTestResult,
  IptvStreamLine,
} from "./types";

const BASE = "/app/anibox/api/bridge/iptv-engine";

async function reqJson<T>(url: string, init?: RequestInit): Promise<T> {
  const res = await fetch(url, { credentials: "include", ...init });
  const text = await res.text();
  let data: unknown = {};
  if (text) {
    try {
      data = JSON.parse(text);
    } catch {
      throw new Error(text.slice(0, 180));
    }
  }
  const obj = data as Record<string, unknown>;
  if (!res.ok || obj?.ok === false) {
    throw new Error(String(obj?.error || obj?.message || `HTTP ${res.status}`));
  }
  return data as T;
}

export async function fetchIptvEngineStatus(): Promise<IptvEngineStatus> {
  const d = await reqJson<{ status: IptvEngineStatus }>(`${BASE}/status`);
  return d.status;
}

export async function toggleIptvEngine(enabled: boolean): Promise<IptvEngineStatus> {
  const d = await reqJson<{ status: IptvEngineStatus }>(`${BASE}/toggle`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ enabled }),
  });
  return d.status;
}

export async function fetchIptvEngineConfig(): Promise<IptvConfigPayload> {
  const d = await reqJson<IptvConfigPayload & { ok?: boolean }>(`${BASE}/config`);
  return {
    config: d.config,
    presets: Array.isArray(d.presets) ? d.presets : [],
    danmuProxyReady: !!d.danmuProxyReady,
    danmuProxySummary: d.danmuProxySummary || "",
  };
}

export async function saveIptvEngineConfig(
  config: IptvEngineConfig,
): Promise<{ config: IptvEngineConfig; status: IptvEngineStatus }> {
  const d = await reqJson<{ config: IptvEngineConfig; status: IptvEngineStatus }>(
    `${BASE}/config`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ config }),
    },
  );
  return { config: d.config, status: d.status };
}

export async function triggerIptvSync(opts: {
  async?: boolean;
  skipProbe?: boolean;
  stop?: boolean;
}): Promise<{ started?: boolean; status: IptvEngineStatus }> {
  return reqJson<{ started?: boolean; status: IptvEngineStatus }>(`${BASE}/sync`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(opts),
  });
}

export async function testIptvSource(source: Partial<IptvSourceItem>): Promise<IptvSourceTestResult> {
  const res = await fetch(`${BASE}/source-test`, {
    method: "POST",
    credentials: "include",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ source }),
  });
  const data = (await res.json()) as IptvSourceTestResult;
  return data;
}

export async function fetchIptvChannels(params?: {
  group?: string;
  kind?: string;
  q?: string;
}): Promise<IptvChannelsPayload> {
  const sp = new URLSearchParams();
  if (params?.group) sp.set("group", params.group);
  if (params?.kind && params.kind !== "all") sp.set("kind", params.kind);
  if (params?.q) sp.set("q", params.q);
  const qs = sp.toString();
  return reqJson<IptvChannelsPayload>(`${BASE}/channels${qs ? `?${qs}` : ""}`);
}

export async function probeIptvChannelLines(channelId: string): Promise<IptvStreamLine[]> {
  const d = await reqJson<{ lines: IptvStreamLine[] }>(`${BASE}/channel-probe`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ channelId }),
  });
  return Array.isArray(d.lines) ? d.lines : [];
}

export async function testIptvProxy(params: {
  followDanmuProxy: boolean;
  server: string;
}): Promise<{ via: boolean; results: IptvProxyProbeItem[] }> {
  return reqJson<{ via: boolean; results: IptvProxyProbeItem[] }>(`${BASE}/proxy-test`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(params),
  });
}

export async function fetchIptvEngineLogs(): Promise<string[]> {
  const d = await reqJson<{ logs: string[] }>(`${BASE}/logs`);
  return Array.isArray(d.logs) ? d.logs : [];
}

export async function clearIptvEngineLogs(): Promise<void> {
  await reqJson(`${BASE}/logs`, { method: "POST" });
}

export function formatIptvTime(ts?: number): string {
  if (!ts) return "尚未执行";
  const d = new Date(ts);
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getMonth() + 1}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

export function formatSpeedKB(bps?: number): string {
  if (!bps || bps <= 0) return "";
  const kb = bps / 1024;
  if (kb >= 1024) return `${(kb / 1024).toFixed(1)} MB/s`;
  return `${Math.round(kb)} KB/s`;
}
