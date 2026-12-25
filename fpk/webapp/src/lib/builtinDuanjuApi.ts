// lib/builtinDuanjuApi.ts —— Web 端内置红果短剧引擎管理与数据请求封装。

export interface BuiltinDuanjuStatusInfo {
  enabled: boolean;
  running: boolean;
  available: boolean;
  version?: string;
  bundledVersion?: string;
  source?: "updated" | "bundled" | "";
  nodePath: string;
  nodeVersion: string;
  entryPath: string;
  dataDir: string;
  runtimeDir: string;
  port: number;
  pid: number;
  ffmpegAvailable: boolean;
  cacheFiles: number;
  cacheBytes: number;
  autoUpdate: boolean;
  updating: boolean;
  updatePhase?: string;
  latestVersion?: string;
  hasUpdate: boolean;
  lastCheckAt?: number;
  lastUpdateAt?: number;
  lastUpdateError?: string;
  canRollback: boolean;
  lastError?: string;
  startedAt?: number;
  recentLogs?: string[];
}

export interface HongguoDramaItem {
  series_id: string;
  title: string;
  cover?: string;
  thumb?: string;
  intro?: string;
  abstract?: string;
  category?: string;
  tags?: string[];
  score?: string | number;
  heat?: string | number;
  read_count?: string | number;
  episode_count?: number;
  total_episodes?: number;
  status?: string;
  copyright?: string;
  vid?: string;
  [k: string]: unknown;
}

export interface HongguoEpisodeItem {
  index: number;
  vid: string;
  title?: string;
  duration?: number;
  [k: string]: unknown;
}

export interface HongguoEpisodesResp {
  series_id?: string;
  meta?: {
    series_id?: string;
    title?: string;
    cover?: string;
    intro?: string;
    abstract?: string;
    tags?: string[];
    category?: string;
    copyright?: string;
    episode_count?: number;
    score?: string | number;
    status?: string;
    [k: string]: unknown;
  };
  episodes?: HongguoEpisodeItem[];
  [k: string]: unknown;
}

export interface HongguoFilterRow {
  key: string;
  name: string;
  options: { value: string; label: string }[];
}

export interface HongguoSeasonLink {
  series_id: string;
  title: string;
  cover?: string;
  episode_count?: number;
  copyright?: string;
}

const BRIDGE_BASE = "/app/anibox/api/bridge/duanju-builtin";
const API_BASE = "/app/anibox/duanju-api";

async function fetchJson<T>(url: string, init?: RequestInit): Promise<T> {
  const res = await fetch(url, { credentials: "include", ...init });
  const text = await res.text();
  let data: any = null;
  try {
    data = text ? JSON.parse(text) : {};
  } catch {
    throw new Error(text.slice(0, 160) || `HTTP ${res.status}`);
  }
  if (!res.ok) {
    throw new Error(data?.error || data?.detail || data?.msg || `HTTP ${res.status}`);
  }
  return data as T;
}

// ───────────────────────── 引擎管理接口 ─────────────────────────

export async function fetchBuiltinDuanjuStatus(): Promise<BuiltinDuanjuStatusInfo> {
  const d = await fetchJson<{ status?: BuiltinDuanjuStatusInfo }>(`${BRIDGE_BASE}/status`);
  return (
    d.status ?? {
      enabled: false,
      running: false,
      available: false,
      nodePath: "",
      nodeVersion: "",
      entryPath: "",
      dataDir: "",
      runtimeDir: "",
      port: 0,
      pid: 0,
      ffmpegAvailable: false,
      cacheFiles: 0,
      cacheBytes: 0,
      autoUpdate: true,
      updating: false,
      hasUpdate: false,
      canRollback: false,
    }
  );
}

export async function toggleBuiltinDuanju(
  enabled: boolean,
): Promise<{ ok: boolean; error?: string; status: BuiltinDuanjuStatusInfo }> {
  return fetchJson(`${BRIDGE_BASE}/toggle`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ enabled }),
  });
}

export async function restartBuiltinDuanju(): Promise<{
  ok: boolean;
  error?: string;
  status: BuiltinDuanjuStatusInfo;
}> {
  return fetchJson(`${BRIDGE_BASE}/restart`, { method: "POST" });
}

export async function clearBuiltinDuanjuCache(): Promise<{
  ok: boolean;
  removed: number;
  freed: number;
  status: BuiltinDuanjuStatusInfo;
}> {
  return fetchJson(`${BRIDGE_BASE}/cache/clear`, { method: "POST" });
}

export async function checkBuiltinDuanjuUpdate(): Promise<{
  ok: boolean;
  error?: string;
  check?: {
    currentVersion: string;
    latestVersion: string;
    hasUpdate: boolean;
    tag: string;
  };
  status: BuiltinDuanjuStatusInfo;
}> {
  return fetchJson(`${BRIDGE_BASE}/update/check`);
}

export async function runBuiltinDuanjuUpdate(): Promise<{
  ok: boolean;
  message?: string;
  status: BuiltinDuanjuStatusInfo;
}> {
  return fetchJson(`${BRIDGE_BASE}/update/run`, { method: "POST" });
}

export async function toggleBuiltinDuanjuAutoUpdate(
  autoUpdate: boolean,
): Promise<{ ok: boolean; status: BuiltinDuanjuStatusInfo }> {
  return fetchJson(`${BRIDGE_BASE}/update/auto`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ autoUpdate }),
  });
}

export async function rollbackBuiltinDuanjuKernel(): Promise<{
  ok: boolean;
  message?: string;
  error?: string;
  status: BuiltinDuanjuStatusInfo;
}> {
  return fetchJson(`${BRIDGE_BASE}/update/rollback`, { method: "POST" });
}

// ───────────────────────── 红果内容与媒体接口 ─────────────────────────

export function hongguoImgUrl(raw?: string): string {
  const u = (raw || "").trim();
  if (!u) return "";
  if (u.startsWith("/app/anibox/duanju-api/")) return u;
  if (u.startsWith("/img?")) return `${API_BASE}${u}`;
  return `${API_BASE}/img?url=${encodeURIComponent(u)}`;
}

export function hongguoStreamUrl(vid: string, quality = "best"): string {
  return `${API_BASE}/stream?vid=${encodeURIComponent(vid)}&quality=${encodeURIComponent(quality)}`;
}

export function hongguoPrewarmUrl(vid: string, quality = "best"): string {
  return `${API_BASE}/prewarm?vid=${encodeURIComponent(vid)}&quality=${encodeURIComponent(quality)}`;
}

export function prewarmHongguoVid(vid: string): void {
  if (!vid) return;
  void fetch(hongguoPrewarmUrl(vid), { credentials: "include" }).catch(() => {});
}

export async function fetchHongguoRank(
  board: "recommend" | "hot" | "new" = "recommend",
  limit = 36,
  offset = 0,
): Promise<{ items: HongguoDramaItem[]; has_more?: boolean; next_offset?: number }> {
  const qs = new URLSearchParams({ board, limit: String(limit) });
  if (offset > 0) qs.set("offset", String(offset));
  const d = await fetchJson<any>(`${API_BASE}/rank?${qs}`);
  return {
    items: Array.isArray(d?.items) ? d.items : [],
    has_more: !!d?.has_more,
    next_offset: Number(d?.next_offset || 0),
  };
}

export async function fetchHongguoLatest(
  genre: "short_play" | "comic_series" | "ai_series" = "short_play",
  onlyToday = false,
  limit = 36,
  offset = 0,
): Promise<{ items: HongguoDramaItem[]; has_more?: boolean; next_offset?: number }> {
  const qs = new URLSearchParams({
    genre,
    only_today: String(onlyToday),
    limit: String(limit),
  });
  if (offset > 0) qs.set("offset", String(offset));
  const d = await fetchJson<any>(`${API_BASE}/latest?${qs}`);
  return {
    items: Array.isArray(d?.items) ? d.items : [],
    has_more: !!d?.has_more,
    next_offset: Number(d?.next_offset || 0),
  };
}

export async function fetchHongguoFilters(
  genre: "short_play" | "comic_series" | "ai_series" = "short_play",
): Promise<HongguoFilterRow[]> {
  const d = await fetchJson<any>(`${API_BASE}/filters?genre=${encodeURIComponent(genre)}`);
  const rows = Array.isArray(d?.rows) ? d.rows : [];
  return rows
    .map((r: any) => ({
      key: String(r?.key || r?.field || ""),
      name: String(r?.name || r?.label || ""),
      options: Array.isArray(r?.options)
        ? r.options.map((o: any) =>
            typeof o === "string"
              ? { value: o, label: o }
              : { value: String(o?.value ?? o?.name ?? ""), label: String(o?.label ?? o?.name ?? o?.value ?? "") },
          )
        : [],
    }))
    .filter((r: HongguoFilterRow) => r.key && r.options.length > 0);
}

export async function fetchHongguoBrowse(
  genre: "short_play" | "comic_series" | "ai_series",
  filters: Record<string, string>,
  limit = 36,
  offset = 0,
): Promise<{ items: HongguoDramaItem[]; has_more?: boolean; next_offset?: number }> {
  const qs = new URLSearchParams({ genre, limit: String(limit) });
  for (const [k, v] of Object.entries(filters)) {
    if (v) qs.set(k, v);
  }
  if (offset > 0) qs.set("offset", String(offset));
  const d = await fetchJson<any>(`${API_BASE}/browse?${qs}`);
  return {
    items: Array.isArray(d?.items) ? d.items : [],
    has_more: !!d?.has_more,
    next_offset: Number(d?.next_offset || 0),
  };
}

export async function fetchHongguoSearch(
  query: string,
  offset = 0,
  limit = 30,
): Promise<{ items: HongguoDramaItem[]; has_more?: boolean; next_offset?: number }> {
  const qs = new URLSearchParams({ q: query, limit: String(limit) });
  if (offset > 0) qs.set("offset", String(offset));
  const d = await fetchJson<any>(`${API_BASE}/search?${qs}`);
  const list = Array.isArray(d?.results) ? d.results : Array.isArray(d?.items) ? d.items : [];
  return {
    items: list,
    has_more: !!d?.has_more,
    next_offset: Number(d?.next_offset || 0),
  };
}

export async function fetchHongguoEpisodes(seriesId: string): Promise<HongguoEpisodesResp> {
  return fetchJson<HongguoEpisodesResp>(`${API_BASE}/episodes?series_id=${encodeURIComponent(seriesId)}`);
}

export async function fetchHongguoSeasons(
  seriesId: string,
  title?: string,
  copyright?: string,
): Promise<HongguoSeasonLink[]> {
  const qs = new URLSearchParams({ series_id: seriesId });
  if (title) qs.set("title", title);
  if (copyright) qs.set("copyright", copyright);
  const d = await fetchJson<any>(`${API_BASE}/seasons?${qs}`);
  return Array.isArray(d?.seasons) ? d.seasons : [];
}

export async function resolveHongguoShare(text: string): Promise<{ series_id?: string; title?: string; [k: string]: unknown }> {
  return fetchJson(`${API_BASE}/share/resolve`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ text }),
  });
}
