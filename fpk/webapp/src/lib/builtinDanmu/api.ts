// lib/builtinDanmu/api.ts —— 内置多平台弹幕引擎统一数据访问层（通过 Go 后端安全代管 ADMIN_TOKEN）。
import type {
  BiliCookieStatusResult,
  BiliQrCheckResult,
  BiliQrGenerateResult,
  BuiltinDanmuStatusInfo,
  CacheClearItemKey,
  CacheClearResult,
  DanmuAnimeItem,
  DanmuEngineConfigResponse,
  DanmuEpisodeItem,
  DanmuMatchItem,
  EngineProxyConfig,
  EngineProxyProbeItem,
  FavoriteListResponse,
  FavoriteSchedule,
  InterfaceTraceDetail,
  LocalDanmuListResponse,
  RequestRecordsResponse,
  StreamMatchBatchEvent,
  StreamMatchDoneEvent,
  StreamMatchParsedEvent,
  StreamSearchBatchEvent,
  StreamSearchDoneEvent,
  StreamSearchStartEvent,
} from "./types";

const BASE = "/app/anibox/api/bridge/danmu-builtin";
const ADMIN = `${BASE}/admin`;

export function isAbortError(err: unknown): boolean {
  return err instanceof Error && err.name === "AbortError";
}

async function fetchWithTimeout(
  url: string,
  init?: RequestInit,
  timeoutMs: number = 45000,
): Promise<Response> {
  const controller = new AbortController();
  let timedOut = false;
  const externalSignal = init?.signal;
  const onExternalAbort = () => controller.abort();
  if (externalSignal) {
    if (externalSignal.aborted) {
      const err = new Error("已取消请求");
      err.name = "AbortError";
      throw err;
    }
    externalSignal.addEventListener("abort", onExternalAbort, { once: true });
  }
  const timer =
    timeoutMs > 0
      ? window.setTimeout(() => {
          timedOut = true;
          controller.abort();
        }, timeoutMs)
      : null;

  try {
    return await fetch(url, {
      credentials: "include",
      ...init,
      signal: controller.signal,
    });
  } catch (e) {
    if (timedOut) {
      throw new Error(
        `请求超时（超过 ${Math.round(timeoutMs / 1000)} 秒），请检查是否启用了巴哈姆特等海外数据源且未配置代理`,
      );
    }
    if (externalSignal?.aborted) {
      const err = new Error("已取消请求");
      err.name = "AbortError";
      throw err;
    }
    throw e;
  } finally {
    if (timer !== null) window.clearTimeout(timer);
    if (externalSignal) externalSignal.removeEventListener("abort", onExternalAbort);
  }
}

async function requestJson<T>(
  url: string,
  init?: RequestInit,
  timeoutMs: number = 45000,
): Promise<T> {
  const res = await fetchWithTimeout(url, init, timeoutMs);
  const text = await res.text();
  let data: Record<string, unknown> | null = null;
  try {
    data = text ? (JSON.parse(text) as Record<string, unknown>) : null;
  } catch {
    data = null;
  }
  if (!res.ok) {
    const msg =
      (data && (data.error || data.errorMessage || data.message)) ||
      text.slice(0, 160) ||
      `HTTP ${res.status}`;
    throw new Error(String(msg));
  }
  return (data ?? {}) as T;
}

function postJson<T>(
  url: string,
  body?: unknown,
  opts?: { signal?: AbortSignal; timeoutMs?: number },
): Promise<T> {
  return requestJson<T>(
    url,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body ?? {}),
      signal: opts?.signal,
    },
    opts?.timeoutMs ?? 45000,
  );
}

// ── 1. 引擎生命周期与持久化 .env ──────────────────────────────────

export async function fetchEngineStatus(): Promise<BuiltinDanmuStatusInfo> {
  const d = await requestJson<{ status?: BuiltinDanmuStatusInfo }>(`${BASE}/status`);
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

export async function toggleEngine(
  enabled: boolean,
): Promise<{ ok: boolean; error?: string; status: BuiltinDanmuStatusInfo }> {
  const d = await postJson<{ ok?: boolean; error?: string; status: BuiltinDanmuStatusInfo }>(
    `${BASE}/toggle`,
    { enabled },
  );
  return { ok: !!d.ok, error: d.error, status: d.status };
}

export async function restartEngine(): Promise<{
  ok: boolean;
  error?: string;
  status: BuiltinDanmuStatusInfo;
}> {
  const d = await postJson<{ ok?: boolean; error?: string; status: BuiltinDanmuStatusInfo }>(
    `${BASE}/restart`,
  );
  return { ok: !!d.ok, error: d.error, status: d.status };
}

export async function fetchEngineEnvFile(): Promise<Record<string, string>> {
  const d = await requestJson<{ values?: Record<string, string> }>(`${BASE}/env`);
  return d.values ?? {};
}

export async function saveEngineEnvBatch(payload: {
  set?: Record<string, string>;
  delete?: string[];
}): Promise<Record<string, string>> {
  const d = await postJson<{ values?: Record<string, string> }>(`${BASE}/env`, payload);
  return d.values ?? {};
}

// ── 1b. 网络代理配置与连通性测试 ────────────────────────────────────

export async function fetchEngineProxyConfig(): Promise<EngineProxyConfig> {
  const d = await requestJson<{ config?: EngineProxyConfig }>(`${BASE}/proxy`);
  return (
    d.config ?? {
      enabled: false,
      mode: "overseas",
      server: "",
      extraNoProxy: "",
      reverseProxy: "",
    }
  );
}

export async function saveEngineProxyConfig(
  cfg: EngineProxyConfig,
): Promise<EngineProxyConfig> {
  const d = await postJson<{ config?: EngineProxyConfig }>(`${BASE}/proxy`, cfg);
  return d.config ?? cfg;
}

export async function testEngineProxy(
  server?: string,
): Promise<{ ok: boolean; results: EngineProxyProbeItem[] }> {
  const d = await postJson<{ ok?: boolean; results?: EngineProxyProbeItem[] }>(
    `${BASE}/proxy-test`,
    { server: server ?? "" },
    { timeoutMs: 20000 },
  );
  return { ok: !!d.ok, results: Array.isArray(d.results) ? d.results : [] };
}

// ── 1c. SSE 渐进流式多源搜索与自动匹配聚合 ───────────────────────────

async function consumeSseStream(
  url: string,
  init: RequestInit,
  onEvent: (eventName: string, data: unknown) => void,
): Promise<void> {
  const res = await fetch(url, {
    credentials: "include",
    ...init,
    headers: {
      Accept: "text/event-stream",
      ...(init.headers || {}),
    },
  });
  if (!res.ok) {
    const txt = await res.text().catch(() => "");
    let msg = txt.slice(0, 160) || `HTTP ${res.status}`;
    try {
      const parsed = JSON.parse(txt) as Record<string, unknown>;
      msg = String(parsed.error || parsed.errorMessage || parsed.message || msg);
    } catch {
      /* ignore */
    }
    throw new Error(msg);
  }
  if (!res.body) {
    throw new Error("当前浏览器不支持流式响应读取");
  }
  const reader = res.body.getReader();
  const decoder = new TextDecoder("utf-8");
  let buffer = "";

  const flushBlock = (block: string) => {
    const trimmed = block.trim();
    if (!trimmed) return;
    let eventName = "message";
    const dataLines: string[] = [];
    for (const rawLine of trimmed.split(/\r?\n/)) {
      if (rawLine.startsWith(":")) continue;
      if (rawLine.startsWith("event:")) {
        eventName = rawLine.slice(6).trim();
      } else if (rawLine.startsWith("data:")) {
        dataLines.push(rawLine.slice(5).trim());
      }
    }
    if (dataLines.length === 0) return;
    const rawData = dataLines.join("\n");
    try {
      onEvent(eventName, JSON.parse(rawData));
    } catch {
      onEvent(eventName, rawData);
    }
  };

  try {
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      const parts = buffer.split(/\r?\n\r?\n/);
      buffer = parts.pop() ?? "";
      for (const block of parts) {
        flushBlock(block);
      }
    }
    buffer += decoder.decode();
    if (buffer.trim()) flushBlock(buffer);
  } finally {
    reader.releaseLock();
  }
}

export async function streamSearchAnime(
  keyword: string,
  handlers: {
    onStart?: (ev: StreamSearchStartEvent) => void;
    onBatch?: (ev: StreamSearchBatchEvent) => void;
    onDone?: (ev: StreamSearchDoneEvent) => void;
  },
  signal?: AbortSignal,
): Promise<void> {
  await consumeSseStream(
    `${ADMIN}/api/stream/search?keyword=${encodeURIComponent(keyword)}`,
    { method: "GET", signal },
    (eventName, data) => {
      if (eventName === "start") handlers.onStart?.(data as StreamSearchStartEvent);
      else if (eventName === "batch") handlers.onBatch?.(data as StreamSearchBatchEvent);
      else if (eventName === "done") handlers.onDone?.(data as StreamSearchDoneEvent);
    },
  );
}

export async function streamMatchAnime(
  fileName: string,
  handlers: {
    onParsed?: (ev: StreamMatchParsedEvent) => void;
    onMatch?: (ev: StreamMatchBatchEvent) => void;
    onDone?: (ev: StreamMatchDoneEvent) => void;
  },
  signal?: AbortSignal,
): Promise<void> {
  await consumeSseStream(
    `${ADMIN}/api/stream/match`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ fileName }),
      signal,
    },
    (eventName, data) => {
      if (eventName === "parsed") handlers.onParsed?.(data as StreamMatchParsedEvent);
      else if (eventName === "match") handlers.onMatch?.(data as StreamMatchBatchEvent);
      else if (eventName === "done") handlers.onDone?.(data as StreamMatchDoneEvent);
    },
  );
}

// ── 2. 引擎实时配置、连通测试与缓存管理 ─────────────────────────────

export function fetchEngineConfig(): Promise<DanmuEngineConfigResponse> {
  return requestJson<DanmuEngineConfigResponse>(`${ADMIN}/api/config`);
}

export function clearEngineCache(items: CacheClearItemKey[]): Promise<CacheClearResult> {
  return postJson<CacheClearResult>(`${ADMIN}/api/cache/clear`, { items });
}

export async function fetchEngineBiliCookieStatus(): Promise<BiliCookieStatusResult> {
  const d = await requestJson<{ success?: boolean; data?: BiliCookieStatusResult; message?: string }>(
    `${ADMIN}/api/cookie/status`,
  );
  return d.data ?? { isValid: false, error: d.message || "未配置 Cookie" };
}

export async function verifyEngineBiliCookie(cookie: string): Promise<BiliCookieStatusResult> {
  const d = await postJson<{ success?: boolean; data?: BiliCookieStatusResult; message?: string }>(
    `${ADMIN}/api/cookie/verify`,
    { cookie },
  );
  return d.data ?? { isValid: false, error: d.message || "检测失败" };
}

export async function generateEngineBiliQr(): Promise<BiliQrGenerateResult> {
  const d = await postJson<{ success?: boolean; data?: BiliQrGenerateResult; message?: string }>(
    `${ADMIN}/api/cookie/qr/generate`,
  );
  if (!d.success || !d.data?.url || !d.data?.qrcode_key) {
    throw new Error(d.message || "生成二维码失败");
  }
  return d.data;
}

export async function checkEngineBiliQr(qrcodeKey: string): Promise<BiliQrCheckResult> {
  const d = await postJson<{ success?: boolean; data?: BiliQrCheckResult; message?: string }>(
    `${ADMIN}/api/cookie/qr/check`,
    { qrcodeKey },
  );
  if (!d.success || !d.data) {
    throw new Error(d.message || "查询扫码状态失败");
  }
  return d.data;
}

export async function saveEngineBiliCookie(
  cookie: string,
): Promise<{ uname?: string; message?: string }> {
  const d = await postJson<{ success?: boolean; data?: { uname?: string }; message?: string }>(
    `${ADMIN}/api/cookie/save`,
    { cookie },
  );
  if (!d.success) throw new Error(d.message || "保存 B 站 Cookie 失败");
  return { uname: d.data?.uname, message: d.message };
}

export async function verifyEngineAi(params?: {
  aiBaseUrl?: string;
  aiModel?: string;
  aiApiKey?: string;
}): Promise<{ ok: boolean; message: string }> {
  const d = await postJson<{ ok?: boolean; success?: boolean; message?: string }>(
    `${ADMIN}/api/ai/verify`,
    params ?? {},
  );
  return { ok: !!(d.ok ?? d.success), message: d.message || (d.ok ? "AI 服务连通正常" : "连通失败") };
}

export async function verifyEngineNipaplay(params?: {
  dandanplayAccount?: string;
  dandanplayPassword?: string;
}): Promise<{ ok: boolean; message: string }> {
  const d = await postJson<{ ok?: boolean; success?: boolean; message?: string }>(
    `${ADMIN}/api/nipaplay/verify`,
    params ?? {},
  );
  return {
    ok: !!(d.ok ?? d.success),
    message: d.message || (d.ok ? "弹弹play 账号连通正常" : "验证失败"),
  };
}

export async function refreshEngineTitleMapping(): Promise<{ ok: boolean; message: string }> {
  const d = await postJson<{ success?: boolean; message?: string; count?: number }>(
    `${ADMIN}/api/title-mapping/refresh`,
  );
  return {
    ok: d.success !== false,
    message: d.message || (typeof d.count === "number" ? `已刷新 ${d.count} 条映射规则` : "远程剧名映射已刷新"),
  };
}

export async function refreshEngineAutoMatchMapping(): Promise<{ ok: boolean; message: string }> {
  const d = await postJson<{ success?: boolean; message?: string; count?: number }>(
    `${ADMIN}/api/auto-match-mapping/refresh`,
  );
  return {
    ok: d.success !== false,
    message: d.message || (typeof d.count === "number" ? `已刷新 ${d.count} 条季集规则` : "远程季集映射已刷新"),
  };
}

// ── 3. 匹配测试、原始接口调试与收藏管理 ─────────────────────────────

export async function testMatchAnime(
  fileName: string,
  signal?: AbortSignal,
): Promise<{
  isMatched: boolean;
  matches: DanmuMatchItem[];
  raw: unknown;
}> {
  const d = await postJson<{ isMatched?: boolean; matches?: DanmuMatchItem[] }>(
    `${ADMIN}/api/v2/match`,
    { fileName },
    { signal, timeoutMs: 45000 },
  );
  return {
    isMatched: !!d.isMatched,
    matches: Array.isArray(d.matches) ? d.matches : [],
    raw: d,
  };
}

export async function testSearchAnime(
  keyword: string,
  signal?: AbortSignal,
): Promise<{
  animes: DanmuAnimeItem[];
  raw: unknown;
}> {
  const d = await requestJson<{ animes?: DanmuAnimeItem[] }>(
    `${ADMIN}/api/v2/search/anime?keyword=${encodeURIComponent(keyword)}`,
    { signal },
    45000,
  );
  return { animes: Array.isArray(d.animes) ? d.animes : [], raw: d };
}

export async function testGetBangumi(
  animeId: number,
  signal?: AbortSignal,
): Promise<{
  animeTitle: string;
  episodes: DanmuEpisodeItem[];
  raw: unknown;
}> {
  const d = await requestJson<{
    bangumi?: { animeTitle?: string; episodes?: DanmuEpisodeItem[] };
  }>(`${ADMIN}/api/v2/bangumi/${encodeURIComponent(String(animeId))}`, { signal }, 45000);
  return {
    animeTitle: d.bangumi?.animeTitle || "",
    episodes: Array.isArray(d.bangumi?.episodes) ? d.bangumi.episodes : [],
    raw: d,
  };
}

export async function testGetCommentRaw(
  episodeId: number | string,
  format: string = "json",
  extra?: { duration?: string; segmentflag?: string; signal?: AbortSignal },
): Promise<{ text: string; contentType: string; json?: unknown }> {
  const qs = new URLSearchParams();
  if (format) qs.set("format", format);
  if (extra?.duration) qs.set("duration", extra.duration);
  if (extra?.segmentflag) qs.set("segmentflag", extra.segmentflag);
  const query = qs.toString();
  const url = `${ADMIN}/api/v2/comment/${encodeURIComponent(String(episodeId))}${query ? `?${query}` : ""}`;
  const res = await fetchWithTimeout(url, { signal: extra?.signal }, 60000);
  const text = await res.text();
  if (!res.ok) throw new Error(text.slice(0, 160) || `HTTP ${res.status}`);
  const ct = res.headers.get("content-type") || "";
  if (ct.includes("json")) {
    try {
      return { text, contentType: ct, json: JSON.parse(text) };
    } catch {
      /* ignore */
    }
  }
  return { text, contentType: ct };
}

export async function invokeRawDebugApi(
  method: "GET" | "POST",
  pathWithQuery: string,
  body?: unknown,
  signal?: AbortSignal,
): Promise<{ status: number; costMs: number; contentType: string; bodyText: string }> {
  const started = performance.now();
  const init: RequestInit = { credentials: "include", method, signal };
  if (method === "POST") {
    init.headers = { "Content-Type": "application/json" };
    init.body = typeof body === "string" ? body : JSON.stringify(body ?? {});
  }
  const res = await fetchWithTimeout(`${ADMIN}${pathWithQuery}`, init, 45000);
  const bodyText = await res.text();
  return {
    status: res.status,
    costMs: Math.round(performance.now() - started),
    contentType: res.headers.get("content-type") || "",
    bodyText,
  };
}

export function fetchFavorites(): Promise<FavoriteListResponse> {
  return requestJson<FavoriteListResponse>(`${ADMIN}/api/v2/favorite/list`);
}

export function addFavorite(payload: {
  keyword?: string;
  fileName?: string;
}): Promise<{ success: boolean; message?: string }> {
  return postJson(`${ADMIN}/api/v2/favorite/add`, payload);
}

export function refreshFavorite(keyword: string): Promise<{ success: boolean; message?: string }> {
  return postJson(`${ADMIN}/api/v2/favorite/refresh`, { keyword });
}

export function updateFavoriteSchedule(payload: {
  keyword: string;
  enabled: boolean;
  frequency?: "daily" | "weekly";
  weekday?: number;
  time?: string;
}): Promise<{ success: boolean; message?: string; schedule?: FavoriteSchedule | null }> {
  return postJson(`${ADMIN}/api/v2/favorite/schedule`, payload);
}

export function removeFavorite(keyword: string): Promise<{ success: boolean; message?: string }> {
  return postJson(`${ADMIN}/api/v2/favorite/remove`, { keyword });
}

// ── 4. 本地弹幕管理 ─────────────────────────────────────────────────

export function fetchLocalDanmuList(): Promise<LocalDanmuListResponse> {
  return requestJson<LocalDanmuListResponse>(`${ADMIN}/api/local-danmu/list`);
}

export async function uploadLocalDanmuFile(params: {
  file: File;
  title: string;
  year: string;
  type: string;
  season?: string;
  episode?: string;
}): Promise<{ success: boolean; resource?: unknown; errorMessage?: string }> {
  const fd = new FormData();
  fd.append("file", params.file);
  fd.append("title", params.title);
  fd.append("year", params.year);
  fd.append("type", params.type);
  if (params.season !== undefined && params.season !== "") fd.append("season", params.season);
  if (params.episode !== undefined && params.episode !== "") fd.append("episode", params.episode);
  const res = await fetch(`${ADMIN}/api/local-danmu/upload`, {
    method: "POST",
    credentials: "include",
    body: fd,
  });
  const data = (await res.json().catch(() => ({}))) as {
    success?: boolean;
    resource?: unknown;
    errorMessage?: string;
  };
  if (!res.ok || !data.success) {
    throw new Error(data.errorMessage || `HTTP ${res.status}`);
  }
  return { success: true, resource: data.resource };
}

export async function updateLocalDanmu(
  resourceKey: string,
  payload: Record<string, unknown>,
): Promise<void> {
  const res = await fetch(`${ADMIN}/api/local-danmu/${encodeURIComponent(resourceKey)}`, {
    method: "PATCH",
    credentials: "include",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(payload),
  });
  const data = (await res.json().catch(() => ({}))) as { success?: boolean; errorMessage?: string };
  if (!res.ok || !data.success) {
    throw new Error(data.errorMessage || `HTTP ${res.status}`);
  }
}

export async function deleteLocalDanmu(resourceKey: string): Promise<void> {
  const res = await fetch(`${ADMIN}/api/local-danmu/${encodeURIComponent(resourceKey)}`, {
    method: "DELETE",
    credentials: "include",
  });
  const data = (await res.json().catch(() => ({}))) as { success?: boolean; errorMessage?: string };
  if (!res.ok || !data.success) {
    throw new Error(data.errorMessage || `HTTP ${res.status}`);
  }
}

// ── 5. 请求记录、接口详情追踪与运行日志 ─────────────────────────────

export function fetchRequestRecords(): Promise<RequestRecordsResponse> {
  return requestJson<RequestRecordsResponse>(`${ADMIN}/api/reqrecords`);
}

export async function fetchInterfaceDetail(requestId: string): Promise<InterfaceTraceDetail> {
  const d = await requestJson<{ trace?: InterfaceTraceDetail }>(
    `${ADMIN}/api/interface-detail/${encodeURIComponent(requestId)}`,
  );
  if (!d.trace) throw new Error("未找到该请求的接口详情");
  return d.trace;
}

export async function fetchEngineLogs(): Promise<string> {
  const res = await fetch(`${ADMIN}/api/logs`, { credentials: "include" });
  const text = await res.text();
  if (!res.ok) throw new Error(text.slice(0, 160) || `HTTP ${res.status}`);
  return text;
}

export function clearEngineLogs(): Promise<{ success: boolean; message?: string }> {
  return postJson(`${ADMIN}/api/logs/clear`);
}

// ── 6. 配置导出与导入解析（100% 兼容原生 danmu-api-config JSON 格式） ──

export function buildExportConfigPayload(values: Record<string, string>) {
  const clean: Record<string, string> = {};
  for (const [k, v] of Object.entries(values)) {
    if (k === "ADMIN_TOKEN" || k === "UI_THEME") continue;
    clean[k] = v;
  }
  return {
    format: "danmu-api-config",
    version: 1,
    exportedAt: new Date().toISOString(),
    values: clean,
  };
}

export function parseImportConfigJson(rawText: string): {
  entries: Record<string, string>;
  skippedMasked: string[];
} {
  const parsed = JSON.parse(rawText) as Record<string, unknown>;
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    throw new Error("配置文件必须是 JSON 对象");
  }
  const source = (parsed.values || parsed.variables || parsed.env || parsed) as Record<
    string,
    unknown
  >;
  if (!source || typeof source !== "object" || Array.isArray(source)) {
    throw new Error("未在文件中找到有效的配置项");
  }
  const reserved = new Set(["format", "version", "exportedAt", "ADMIN_TOKEN", "UI_THEME"]);
  const entries: Record<string, string> = {};
  const skippedMasked: string[] = [];
  for (const [rawKey, rawVal] of Object.entries(source)) {
    const key = rawKey.trim();
    if (!key || reserved.has(key)) continue;
    if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(key)) {
      throw new Error(`包含无效环境变量名：${key}`);
    }
    if (rawVal !== null && typeof rawVal === "object") {
      throw new Error(`配置项 ${key} 的值必须是文本、数字或布尔值`);
    }
    const val = rawVal === null || rawVal === undefined ? "" : String(rawVal);
    if (/^\*+$/.test(val)) {
      skippedMasked.push(key);
      continue;
    }
    entries[key] = val;
  }
  if (Object.keys(entries).length === 0) {
    throw new Error(
      skippedMasked.length > 0 ? "文件中的配置项全部为脱敏星号，无法导入" : "没有可导入的配置项",
    );
  }
  return { entries, skippedMasked };
}
