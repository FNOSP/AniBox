// player/subtitles/subtitleOffsetStore.ts —— 外置/单轨字幕时间偏移的轻量持久化（按条目与字幕轨精确隔离，不串集）。

const LS_SUB_OFFSETS_KEY = "fntv:player-sub-offsets-v1";
const MAX_OFFSET_ENTRIES = 60;

type OffsetRecord = {
  offset: number;
  at: number;
};

type OffsetMap = Record<string, OffsetRecord>;

function readMap(): OffsetMap {
  try {
    const raw = localStorage.getItem(LS_SUB_OFFSETS_KEY);
    if (!raw) return {};
    const parsed = JSON.parse(raw);
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      return parsed as OffsetMap;
    }
  } catch {
    /* ignore */
  }
  return {};
}

function writeMap(map: OffsetMap): void {
  try {
    const entries = Object.entries(map);
    if (entries.length > MAX_OFFSET_ENTRIES) {
      entries.sort((a, b) => (b[1]?.at ?? 0) - (a[1]?.at ?? 0));
      const trimmed: OffsetMap = {};
      for (const [k, v] of entries.slice(0, MAX_OFFSET_ENTRIES)) {
        trimmed[k] = v;
      }
      localStorage.setItem(LS_SUB_OFFSETS_KEY, JSON.stringify(trimmed));
      return;
    }
    localStorage.setItem(LS_SUB_OFFSETS_KEY, JSON.stringify(map));
  } catch {
    /* ignore */
  }
}

export function buildSubtitleOffsetKey(itemGuid: string, trackKey: string): string {
  const g = String(itemGuid || "").trim();
  const t = String(trackKey || "").trim();
  if (!g || !t) return "";
  return `${g}::${t}`;
}

export function loadSubtitleOffset(itemGuid: string, trackKey: string): number {
  const key = buildSubtitleOffsetKey(itemGuid, trackKey);
  if (!key) return 0;
  const map = readMap();
  const val = Number(map[key]?.offset);
  if (!Number.isFinite(val) || Math.abs(val) < 0.05) return 0;
  return Math.round(Math.max(-300, Math.min(300, val)) * 10) / 10;
}

export function saveSubtitleOffset(itemGuid: string, trackKey: string, offsetSec: number): void {
  const key = buildSubtitleOffsetKey(itemGuid, trackKey);
  if (!key) return;
  const map = readMap();
  const clean = Number.isFinite(offsetSec)
    ? Math.round(Math.max(-300, Math.min(300, offsetSec)) * 10) / 10
    : 0;
  if (Math.abs(clean) < 0.05) {
    if (key in map) {
      delete map[key];
      writeMap(map);
    }
    return;
  }
  map[key] = { offset: clean, at: Date.now() };
  writeMap(map);
}
