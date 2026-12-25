// 桌面端「直播 IPTV」本地状态持久化（收藏、最近观看、视图模式）
import type { FlatIptvChannel, IptvViewMode } from "./types";

const FAV_KEY = "anibox.iptv.favs.v2";
const LEGACY_FAV_KEY = "anibox.iptv.favs";
const RECENT_KEY = "anibox.iptv.recent.v1";
const VIEW_KEY = "anibox.iptv.view.v1";
const MAX_RECENT = 12;

export type StoredChannel = {
  name: string;
  group: string;
  logo: string;
  url: string;
  urls: string[];
  ua?: string;
  referer?: string;
  isRadio?: boolean;
};

function sanitizeStored(raw: unknown): StoredChannel[] {
  if (!Array.isArray(raw)) return [];
  const out: StoredChannel[] = [];
  const seen = new Set<string>();
  for (const item of raw) {
    if (!item || typeof item !== "object") continue;
    const obj = item as Record<string, unknown>;
    const name = typeof obj.name === "string" ? obj.name.trim() : "";
    const url = typeof obj.url === "string" ? obj.url.trim() : "";
    if (!name || !url || seen.has(name)) continue;
    seen.add(name);
    const urls = Array.isArray(obj.urls)
      ? obj.urls.filter((x): x is string => typeof x === "string" && x.trim().length > 0)
      : [url];
    out.push({
      name,
      group: typeof obj.group === "string" && obj.group.trim() ? obj.group.trim() : "收藏",
      logo: typeof obj.logo === "string" ? obj.logo : "",
      url,
      urls: urls.length ? urls : [url],
      ua: typeof obj.ua === "string" ? obj.ua : undefined,
      referer: typeof obj.referer === "string" ? obj.referer : undefined,
      isRadio: obj.isRadio === true,
    });
  }
  return out;
}

/** 读取收藏列表（平滑兼容旧版 anibox.iptv.favs 存储） */
export function loadFavorites(): StoredChannel[] {
  try {
    const rawV2 = localStorage.getItem(FAV_KEY);
    if (rawV2) return sanitizeStored(JSON.parse(rawV2));
    const legacy = localStorage.getItem(LEGACY_FAV_KEY);
    if (legacy) return sanitizeStored(JSON.parse(legacy));
  } catch {
    /* ignore */
  }
  return [];
}

export function saveFavorites(list: StoredChannel[]): void {
  try {
    localStorage.setItem(FAV_KEY, JSON.stringify(list));
  } catch {
    /* ignore */
  }
}

export function loadRecents(): StoredChannel[] {
  try {
    const raw = localStorage.getItem(RECENT_KEY);
    if (raw) return sanitizeStored(JSON.parse(raw)).slice(0, MAX_RECENT);
  } catch {
    /* ignore */
  }
  return [];
}

export function pushRecent(prev: StoredChannel[], ch: FlatIptvChannel): StoredChannel[] {
  const entry: StoredChannel = {
    name: ch.name,
    group: ch.group,
    logo: ch.logo,
    url: ch.url,
    urls: ch.urls.length ? ch.urls : [ch.url],
    ua: ch.ua,
    referer: ch.referer,
    isRadio: ch.isRadio,
  };
  const next = [entry, ...prev.filter((item) => item.name !== ch.name)].slice(0, MAX_RECENT);
  try {
    localStorage.setItem(RECENT_KEY, JSON.stringify(next));
  } catch {
    /* ignore */
  }
  return next;
}

export function loadViewMode(): IptvViewMode {
  try {
    const v = localStorage.getItem(VIEW_KEY);
    if (v === "list" || v === "grid") return v;
  } catch {
    /* ignore */
  }
  return "grid";
}

export function saveViewMode(mode: IptvViewMode): void {
  try {
    localStorage.setItem(VIEW_KEY, mode);
  } catch {
    /* ignore */
  }
}
