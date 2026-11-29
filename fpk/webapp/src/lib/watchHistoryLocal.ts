// lib/watchHistoryLocal.ts —— 网页端本机观看台账（桌面 history.rs 的 localStorage 等价）。
// 桌面把本机播放历史落 app_data_dir/history.json；网页端没有本地文件，落 localStorage。
// 形状与桌面 history.rs 的记录对齐（guid/title/poster/type/positionMs/updatedAt），供
// WatchHistoryView 与年度报告（watchStats）在前端合并飞牛 play/list 后使用。

const LS_KEY = "fntv:webapp-history";
const MAX_ITEMS = 500;

export interface LocalHistoryEntry {
  guid: string;
  seriesGuid?: string;
  title: string;
  tvTitle?: string;
  type: string;
  poster?: string;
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
  store[guid] = {
    guid,
    title: patch.title ?? prev?.title ?? "",
    tvTitle: patch.tvTitle ?? prev?.tvTitle,
    type: patch.type ?? prev?.type ?? "",
    poster: patch.poster ?? prev?.poster,
    seriesGuid: patch.seriesGuid ?? prev?.seriesGuid,
    positionMs: patch.positionMs ?? prev?.positionMs ?? 0,
    durationMs: patch.durationMs ?? prev?.durationMs ?? 0,
    finished: patch.finished ?? prev?.finished,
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
