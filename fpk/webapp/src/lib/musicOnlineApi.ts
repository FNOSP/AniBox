// lib/musicOnlineApi.ts —— 服务端在线音乐源配置、连通性测试与检索 API 封装。

export interface MusicOnlineConfigInfo {
  enabled: boolean;
  provider: "gdstudio" | "meting";
  source: string;
  customApi: string;
  quality: "128" | "192" | "320" | "740" | "999";
}

export interface MusicOnlineStatusResponse {
  ok: boolean;
  config: MusicOnlineConfigInfo;
  endpoint: string;
}

export interface MusicOnlineTestResult {
  ok: boolean;
  count?: number;
  latency?: number;
  error?: string;
}

const DEFAULT_CONFIG: MusicOnlineConfigInfo = {
  enabled: true,
  provider: "gdstudio",
  source: "netease",
  customApi: "",
  quality: "320",
};

export async function fetchMusicOnlineStatus(): Promise<MusicOnlineStatusResponse> {
  const res = await fetch("/app/anibox/api/bridge/music-online/status", {
    credentials: "include",
  });
  const data = (await res.json()) as Partial<MusicOnlineStatusResponse>;
  return {
    ok: !!data.ok,
    config: { ...DEFAULT_CONFIG, ...(data.config || {}) },
    endpoint: data.endpoint || "/api/v1/music-online",
  };
}

export async function saveMusicOnlineConfig(
  cfg: MusicOnlineConfigInfo,
): Promise<MusicOnlineConfigInfo> {
  const res = await fetch("/app/anibox/api/bridge/music-online/config", {
    method: "POST",
    credentials: "include",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(cfg),
  });
  const data = (await res.json()) as { ok?: boolean; config?: MusicOnlineConfigInfo; error?: string };
  if (!data.ok || !data.config) {
    throw new Error(data.error || "保存失败");
  }
  return data.config;
}

export async function testMusicOnlineSource(query = "晴天"): Promise<MusicOnlineTestResult> {
  const res = await fetch(
    `/app/anibox/api/bridge/music-online/test?q=${encodeURIComponent(query)}`,
    {
      method: "POST",
      credentials: "include",
    },
  );
  return (await res.json()) as MusicOnlineTestResult;
}
