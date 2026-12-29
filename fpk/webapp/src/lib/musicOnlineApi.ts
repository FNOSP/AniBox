// lib/musicOnlineApi.ts —— Web 端「音乐源引擎」服务端全量 API 封装。

export interface MusicOnlineConfigInfo {
  enabled: boolean;
  provider: "auto" | "gdstudio" | "meting";
  source: string;
  customApi: string;
  quality: "128" | "192" | "320" | "740" | "999";
  losslessFallback: boolean;
  localFirst: boolean;
  saveOnPlay: boolean;
  saveDir: string;
  saveCover: boolean;
  saveLyric: boolean;
}

export interface NeteaseAccountInfo {
  loggedIn: boolean;
  uid?: number;
  nickname?: string;
  avatarUrl?: string;
  vipType?: number;
  updatedAt?: number;
}

export interface MusicOnlineStatusResponse {
  ok: boolean;
  config: MusicOnlineConfigInfo;
  endpoint: string;
  nodeReady: boolean;
  nodeVersion?: string;
  pluginCount: number;
  enabledPluginCount: number;
  neteaseAccount: NeteaseAccountInfo;
  playlistCount: number;
  savedCount: number;
  savedBytes: number;
  effectiveSaveDir: string;
}

export interface MusicOnlineTrackInfo {
  id: string;
  title: string;
  artist: string;
  artists?: string[];
  album: string;
  source: string;
  pluginId?: string;
  picId?: string;
  urlId?: string;
  lyricId?: string;
  coverUrl?: string;
  durationMs?: number;
}

export interface MusicPluginInfo {
  id: string;
  name: string;
  protocol: "lx" | "musicfree";
  version?: string;
  author?: string;
  description?: string;
  sourceUrl?: string;
  subscription?: string;
  presetId?: string;
  enabled: boolean;
  priority: number;
  platforms?: string[];
  qualities?: Record<string, string[]>;
  capabilities?: string[];
  updatedAt: number;
  lastTestOk?: boolean;
  lastTestMs?: number;
  lastTestErr?: string;
}

export interface MusicCommunityPresetInfo {
  id: string;
  name: string;
  repo: string;
  kind: "lx" | "musicfree-sub" | "builtin";
  description: string;
  url: string;
  tags: string[];
  installed: boolean;
}

export interface ImportedPlaylistInfo {
  id: string;
  platform: string;
  title: string;
  creator?: string;
  coverUrl?: string;
  sourceUrl?: string;
  trackCount: number;
  tracks: MusicOnlineTrackInfo[];
  importedAt: number;
}

export interface SavedMusicRecordInfo {
  key: string;
  id: string;
  source: string;
  title: string;
  artist: string;
  album?: string;
  quality?: string;
  audioPath: string;
  lyricPath?: string;
  coverPath?: string;
  sizeBytes: number;
  savedAt: number;
}

export interface MusicOnlineTestResult {
  ok: boolean;
  count?: number;
  latency?: number;
  error?: string;
  sample?: MusicOnlineTrackInfo[];
}

export const DEFAULT_MUSIC_CONFIG: MusicOnlineConfigInfo = {
  enabled: false,
  provider: "auto",
  source: "all",
  customApi: "",
  quality: "320",
  losslessFallback: true,
  localFirst: true,
  saveOnPlay: false,
  saveDir: "",
  saveCover: true,
  saveLyric: true,
};

async function jsonPost<T>(url: string, body?: unknown): Promise<T> {
  const res = await fetch(url, {
    method: "POST",
    credentials: "include",
    headers: { "Content-Type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const data = (await res.json()) as T & { ok?: boolean; error?: string };
  if (!res.ok && data?.error) throw new Error(data.error);
  return data;
}

export async function fetchMusicOnlineStatus(): Promise<MusicOnlineStatusResponse> {
  const res = await fetch("/app/anibox/api/bridge/music-online/status", { credentials: "include" });
  const data = (await res.json()) as Partial<MusicOnlineStatusResponse>;
  return {
    ok: !!data.ok,
    config: { ...DEFAULT_MUSIC_CONFIG, ...(data.config || {}) },
    endpoint: data.endpoint || "/api/v1/music-online",
    nodeReady: !!data.nodeReady,
    nodeVersion: data.nodeVersion || "",
    pluginCount: data.pluginCount ?? 0,
    enabledPluginCount: data.enabledPluginCount ?? 0,
    neteaseAccount: data.neteaseAccount || { loggedIn: false },
    playlistCount: data.playlistCount ?? 0,
    savedCount: data.savedCount ?? 0,
    savedBytes: data.savedBytes ?? 0,
    effectiveSaveDir: data.effectiveSaveDir || "",
  };
}

export async function saveMusicOnlineConfig(
  cfg: MusicOnlineConfigInfo,
): Promise<{ config: MusicOnlineConfigInfo; effectiveSaveDir: string }> {
  const data = await jsonPost<{
    ok?: boolean;
    config?: MusicOnlineConfigInfo;
    effectiveSaveDir?: string;
    error?: string;
  }>("/app/anibox/api/bridge/music-online/config", cfg);
  if (!data.ok || !data.config) throw new Error(data.error || "保存失败");
  return {
    config: { ...DEFAULT_MUSIC_CONFIG, ...data.config },
    effectiveSaveDir: data.effectiveSaveDir || "",
  };
}

export async function testMusicOnlineSource(query = "晴天"): Promise<MusicOnlineTestResult> {
  return jsonPost<MusicOnlineTestResult>(
    `/app/anibox/api/bridge/music-online/test?q=${encodeURIComponent(query)}`,
  );
}

export async function searchMusicOnline(
  query: string,
  source = "",
  count = 15,
): Promise<MusicOnlineTrackInfo[]> {
  const qs = new URLSearchParams({ q: query, count: String(count) });
  if (source) qs.set("source", source);
  const res = await fetch(`/app/anibox/api/bridge/music-online/search?${qs.toString()}`, {
    credentials: "include",
  });
  const data = (await res.json()) as { ok?: boolean; list?: MusicOnlineTrackInfo[]; error?: string };
  if (!data.ok) throw new Error(data.error || "搜索失败");
  return Array.isArray(data.list) ? data.list : [];
}

export function buildMusicWebStreamUrl(track: MusicOnlineTrackInfo, br?: string): string {
  const qs = new URLSearchParams({
    id: track.urlId || track.id,
    source: track.source || "netease",
    title: track.title || "",
    artist: track.artist || "",
    album: track.album || "",
    coverUrl: track.coverUrl || "",
  });
  if (br) qs.set("br", br);
  return `/app/anibox/api/bridge/music-online/stream?${qs.toString()}`;
}

export async function fetchMusicDailyTracks(): Promise<{
  loggedIn: boolean;
  list: MusicOnlineTrackInfo[];
}> {
  const res = await fetch("/app/anibox/api/bridge/music-online/daily", { credentials: "include" });
  const data = (await res.json()) as {
    ok?: boolean;
    loggedIn?: boolean;
    list?: MusicOnlineTrackInfo[];
    error?: string;
  };
  if (!data.ok) throw new Error(data.error || "获取推荐失败");
  return { loggedIn: !!data.loggedIn, list: Array.isArray(data.list) ? data.list : [] };
}

// ── LX / MusicFree 插件与社区预设 ──

export async function fetchMusicPluginsAndPresets(): Promise<{
  plugins: MusicPluginInfo[];
  presets: MusicCommunityPresetInfo[];
}> {
  const res = await fetch("/app/anibox/api/bridge/music-online/plugins", { credentials: "include" });
  const data = (await res.json()) as {
    plugins?: MusicPluginInfo[];
    presets?: MusicCommunityPresetInfo[];
  };
  return {
    plugins: Array.isArray(data.plugins) ? data.plugins : [],
    presets: Array.isArray(data.presets) ? data.presets : [],
  };
}

export async function importMusicPreset(presetId: string): Promise<{
  imported: MusicPluginInfo[];
  plugins: MusicPluginInfo[];
  presets: MusicCommunityPresetInfo[];
}> {
  const data = await jsonPost<{
    ok?: boolean;
    imported?: MusicPluginInfo[];
    plugins?: MusicPluginInfo[];
    presets?: MusicCommunityPresetInfo[];
    error?: string;
  }>("/app/anibox/api/bridge/music-online/plugins/import-preset", { presetId });
  if (!data.ok) throw new Error(data.error || "导入社区音源失败");
  return {
    imported: data.imported || [],
    plugins: data.plugins || [],
    presets: data.presets || [],
  };
}

export async function importMusicPluginUrl(
  url: string,
  protocol = "",
): Promise<{ imported: MusicPluginInfo[]; plugins: MusicPluginInfo[] }> {
  const data = await jsonPost<{
    ok?: boolean;
    imported?: MusicPluginInfo[];
    plugins?: MusicPluginInfo[];
    error?: string;
  }>("/app/anibox/api/bridge/music-online/plugins/import-url", { url, protocol });
  if (!data.ok) throw new Error(data.error || "导入链接失败");
  return { imported: data.imported || [], plugins: data.plugins || [] };
}

export async function importMusicPluginScript(
  script: string,
  protocol = "",
): Promise<{ plugin: MusicPluginInfo; plugins: MusicPluginInfo[] }> {
  const data = await jsonPost<{
    ok?: boolean;
    plugin?: MusicPluginInfo;
    plugins?: MusicPluginInfo[];
    error?: string;
  }>("/app/anibox/api/bridge/music-online/plugins/import-script", { script, protocol });
  if (!data.ok || !data.plugin) throw new Error(data.error || "导入脚本失败");
  return { plugin: data.plugin, plugins: data.plugins || [] };
}

export async function toggleMusicPlugin(id: string, enabled: boolean): Promise<MusicPluginInfo> {
  const data = await jsonPost<{ ok?: boolean; plugin?: MusicPluginInfo; error?: string }>(
    "/app/anibox/api/bridge/music-online/plugins/toggle",
    { id, enabled },
  );
  if (!data.ok || !data.plugin) throw new Error(data.error || "切换失败");
  return data.plugin;
}

export async function updateMusicPlugin(id: string): Promise<MusicPluginInfo[]> {
  const data = await jsonPost<{ ok?: boolean; plugins?: MusicPluginInfo[]; error?: string }>(
    "/app/anibox/api/bridge/music-online/plugins/update",
    { id },
  );
  if (!data.ok) throw new Error(data.error || "更新失败");
  return data.plugins || [];
}

export async function testMusicPlugin(id: string): Promise<{
  ok: boolean;
  latency: number;
  error?: string;
  plugins: MusicPluginInfo[];
}> {
  const data = await jsonPost<{
    ok?: boolean;
    latency?: number;
    error?: string;
    plugins?: MusicPluginInfo[];
  }>("/app/anibox/api/bridge/music-online/plugins/test", { id });
  return {
    ok: !!data.ok,
    latency: data.latency ?? 0,
    error: data.error,
    plugins: data.plugins || [],
  };
}

export async function deleteMusicPlugin(id: string): Promise<{
  plugins: MusicPluginInfo[];
  presets: MusicCommunityPresetInfo[];
}> {
  const data = await jsonPost<{
    ok?: boolean;
    plugins?: MusicPluginInfo[];
    presets?: MusicCommunityPresetInfo[];
    error?: string;
  }>("/app/anibox/api/bridge/music-online/plugins/delete", { id });
  if (!data.ok) throw new Error(data.error || "删除失败");
  return { plugins: data.plugins || [], presets: data.presets || [] };
}

// ── 网易云扫码登录 ──

export async function fetchNeteaseStatus(refresh = false): Promise<NeteaseAccountInfo> {
  const res = await fetch(
    `/app/anibox/api/bridge/music-online/netease/status${refresh ? "?refresh=1" : ""}`,
    { credentials: "include" },
  );
  const data = (await res.json()) as { account?: NeteaseAccountInfo };
  return data.account || { loggedIn: false };
}

export async function createNeteaseQr(): Promise<{ key: string; qrUrl: string }> {
  const data = await jsonPost<{ ok?: boolean; key?: string; qrUrl?: string; error?: string }>(
    "/app/anibox/api/bridge/music-online/netease/qr/create",
  );
  if (!data.ok || !data.key || !data.qrUrl) throw new Error(data.error || "生成二维码失败");
  return { key: data.key, qrUrl: data.qrUrl };
}

export async function checkNeteaseQr(key: string): Promise<{
  code: number;
  state: "waiting" | "scanned" | "success" | "expired";
  message: string;
  loggedIn: boolean;
  account?: NeteaseAccountInfo;
}> {
  const res = await fetch(
    `/app/anibox/api/bridge/music-online/netease/qr/check?key=${encodeURIComponent(key)}`,
    { credentials: "include" },
  );
  const data = (await res.json()) as {
    ok?: boolean;
    code?: number;
    state?: "waiting" | "scanned" | "success" | "expired";
    message?: string;
    loggedIn?: boolean;
    account?: NeteaseAccountInfo;
    error?: string;
  };
  if (!data.ok) throw new Error(data.error || "轮询失败");
  return {
    code: data.code ?? 0,
    state: data.state || "waiting",
    message: data.message || "",
    loggedIn: !!data.loggedIn,
    account: data.account,
  };
}

export async function logoutNeteaseAccount(): Promise<void> {
  await jsonPost("/app/anibox/api/bridge/music-online/netease/logout");
}

// ── 多平台歌单导入（playlistout + MusicFree） ──

export async function fetchImportedPlaylists(): Promise<ImportedPlaylistInfo[]> {
  const res = await fetch("/app/anibox/api/bridge/music-online/playlists", { credentials: "include" });
  const data = (await res.json()) as { playlists?: ImportedPlaylistInfo[] };
  return Array.isArray(data.playlists) ? data.playlists : [];
}

export async function importExternalPlaylist(
  input: string,
  platform = "auto",
): Promise<{ playlist: ImportedPlaylistInfo; playlists: ImportedPlaylistInfo[] }> {
  const data = await jsonPost<{
    ok?: boolean;
    playlist?: ImportedPlaylistInfo;
    playlists?: ImportedPlaylistInfo[];
    error?: string;
  }>("/app/anibox/api/bridge/music-online/playlists/import", { input, platform });
  if (!data.ok || !data.playlist) throw new Error(data.error || "解析歌单失败");
  return { playlist: data.playlist, playlists: data.playlists || [] };
}

export async function deleteImportedPlaylist(id: string): Promise<ImportedPlaylistInfo[]> {
  const data = await jsonPost<{ playlists?: ImportedPlaylistInfo[] }>(
    "/app/anibox/api/bridge/music-online/playlists/delete",
    { id },
  );
  return data.playlists || [];
}

// ── NAS 边听边存本地曲库 ──

export async function fetchSavedMusicList(): Promise<{
  saveDir: string;
  totalBytes: number;
  list: SavedMusicRecordInfo[];
}> {
  const res = await fetch("/app/anibox/api/bridge/music-online/saved", { credentials: "include" });
  const data = (await res.json()) as {
    saveDir?: string;
    totalBytes?: number;
    list?: SavedMusicRecordInfo[];
  };
  return {
    saveDir: data.saveDir || "",
    totalBytes: data.totalBytes ?? 0,
    list: Array.isArray(data.list) ? data.list : [],
  };
}

export async function saveMusicTrackToNas(
  track: MusicOnlineTrackInfo,
  quality?: string,
): Promise<{ record: SavedMusicRecordInfo; list: SavedMusicRecordInfo[]; totalBytes: number }> {
  const data = await jsonPost<{
    ok?: boolean;
    record?: SavedMusicRecordInfo;
    list?: SavedMusicRecordInfo[];
    totalBytes?: number;
    error?: string;
  }>("/app/anibox/api/bridge/music-online/saved/save", { track, quality });
  if (!data.ok || !data.record) throw new Error(data.error || "转存失败");
  return {
    record: data.record,
    list: data.list || [],
    totalBytes: data.totalBytes ?? 0,
  };
}

export async function deleteSavedMusicTrack(
  key: string,
): Promise<{ list: SavedMusicRecordInfo[]; totalBytes: number }> {
  const data = await jsonPost<{ list?: SavedMusicRecordInfo[]; totalBytes?: number }>(
    "/app/anibox/api/bridge/music-online/saved/delete",
    { key },
  );
  return { list: data.list || [], totalBytes: data.totalBytes ?? 0 };
}
