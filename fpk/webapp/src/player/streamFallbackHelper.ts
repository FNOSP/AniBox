// player/streamFallbackHelper.ts —— Web 端 STRM / 网盘统一 NAS 代理回退、HLS 嗅探与 32 字节头诊断辅助（对齐 Zerk-Play-2.0）。

export interface WebStreamDiagnoseResult {
  ok: boolean;
  transport: string;
  isHls: boolean;
  statusCode: number;
  contentType: string;
  diagnostic: string;
  cloudType?: number;
  chosenIndex?: number;
}

/** 构造强制走飞牛 NAS /v/api/v1/media/range（后端自动附带 direct_link_quality_index + X-Wp-Header）的直读地址。 */
export function buildNasProxyDirectUrl(guid: string, mediaGuid?: string, ext?: string): string {
  const params = new URLSearchParams();
  if (mediaGuid) params.set("mediaGuid", mediaGuid);
  const cleanExt = (ext || "").toLowerCase().trim();
  if (cleanExt && cleanExt !== "strm") params.set("ext", cleanExt);
  params.set("nasProxy", "1");
  return `/app/anibox/api/bridge/webapp/stream/direct/${encodeURIComponent(guid)}?${params.toString()}`;
}

/** 构造走飞牛 NAS media/range（含 direct_link_quality_index + X-Wp-Header）隐式 HLS 重写代理的地址。 */
export function buildNasProxyHlsUrl(guid: string, mediaGuid?: string): string {
  const params = new URLSearchParams();
  if (mediaGuid) params.set("mediaGuid", mediaGuid);
  params.set("nasProxy", "1");
  return `/app/anibox/api/bridge/webapp/stream/direct-hls/${encodeURIComponent(guid)}?${params.toString()}`;
}

/** 调用后端轻探接口（前 64 字节）：既用于检测 media/range 是否隐式返回 #EXTM3U，也用于在失败时采集诊断详情。 */
export async function probeWebStreamDiagnose(
  guid: string,
  mediaGuid: string,
  mode: "direct" | "nas",
  timeoutMs = 5000,
): Promise<WebStreamDiagnoseResult | null> {
  if (!guid || !mediaGuid) return null;
  const ctrl = new AbortController();
  const timer = window.setTimeout(() => ctrl.abort(), timeoutMs);
  try {
    const params = new URLSearchParams({ mediaGuid, mode });
    const resp = await fetch(
      `/app/anibox/api/bridge/webapp/stream/diagnose/${encodeURIComponent(guid)}?${params.toString()}`,
      { credentials: "include", signal: ctrl.signal },
    );
    if (!resp.ok) return null;
    const data = (await resp.json()) as Partial<WebStreamDiagnoseResult>;
    return {
      ok: !!data.ok,
      transport: String(data.transport || mode),
      isHls: !!data.isHls,
      statusCode: Number(data.statusCode || 0),
      contentType: String(data.contentType || ""),
      diagnostic: String(data.diagnostic || ""),
      cloudType: typeof data.cloudType === "number" ? data.cloudType : undefined,
      chosenIndex: typeof data.chosenIndex === "number" ? data.chosenIndex : undefined,
    };
  } catch {
    return null;
  } finally {
    window.clearTimeout(timer);
  }
}
