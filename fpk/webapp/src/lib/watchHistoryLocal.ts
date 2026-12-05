// lib/watchHistoryLocal.ts —— 网页端本机观看台账（作为 Go 服务端多用户台账的本地镜像与离线兜底）。
// 形状与桌面 history.rs / Go watch_history.go 对齐，同时兼容历史旧数据平滑迁入服务端。

const LS_KEY = "fntv:webapp-history";
const MAX_ITEMS = 500;

export interface LocalHistoryEntry {
  guid: string;
  parentGuid?: string;
  seriesGuid?: string;
  title: string;
  tvTitle?: string;
  episode?: string;
  type: string;
  poster?: string;
  tmdbId?: string;
  bgmId?: string;
  source?: string;
  positionMs: number;
  durationMs: number;
  finished?: boolean;
  updatedAt: number;
}

function load(): Record<string, LocalHistoryEntry> {
  try {
    return JSON.parse(localStorage.getItem(LS_KEY) || "{}");
  } catch {
    return {};
  }
}

function save(store: Record<string, LocalHistoryEntry>): void {
  try {
    // 容量上限：按 updatedAt 保留最近 MAX_ITEMS 条
    const entries = Object.values(store).sort((a, b) => b.updatedAt - a.updatedAt);
    const trimmed = entries.slice(0, MAX_ITEMS);
    const out: Record<string, LocalHistoryEntry> = {};
    for (const e of trimmed) out[e.guid] = e;
    localStorage.setItem(LS_KEY, JSON.stringify(out));
  } catch {
    /* 隐私模式忽略 */
  }
}

export function updateLocalProgress(guid: string, patch: Partial<LocalHistoryEntry>): void {
  if (!guid) return;
  const store = load();
  const prev = store[guid];
  const nextPos = patch.positionMs ?? prev?.positionMs ?? 0;
  const nextDur = (patch.durationMs && patch.durationMs > 0) ? patch.durationMs : (prev?.durationMs ?? 0);
  const nextFinished =
    patch.finished !== undefined
      ? patch.finished
      : (prev?.finished || (nextDur > 0 && nextPos >= nextDur * 0.92));

  store[guid] = {
    guid,
    parentGuid: patch.parentGuid || prev?.parentGuid,
    seriesGuid: patch.seriesGuid || prev?.seriesGuid,
    title: patch.title || prev?.title || "",
    tvTitle: patch.tvTitle || prev?.tvTitle,
    episode: patch.episode || prev?.episode,
    type: patch.type || prev?.type || "",
    poster: patch.poster || prev?.poster,
    tmdbId: patch.tmdbId || prev?.tmdbId,
    bgmId: patch.bgmId || prev?.bgmId,
    source: patch.source || prev?.source || (guid.startsWith("webrs:") ? "webrs" : "fnos"),
    positionMs: nextPos,
    durationMs: nextDur,
    finished: !!nextFinished,
    updatedAt: Date.now(),
  };
  save(store);
}

export function getLocalEntry(guid: string): LocalHistoryEntry | null {
  return load()[guid] ?? null;
}

export function listLocalHistory(): LocalHistoryEntry[] {
  return Object.values(load()).sort((a, b) => b.updatedAt - a.updatedAt);
}

export function clearLocalHistory(): void {
  try {
    localStorage.removeItem(LS_KEY);
  } catch {
    /* ignore */
  }
}
