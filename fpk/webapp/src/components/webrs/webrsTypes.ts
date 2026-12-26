/* Web 端在线源共享类型定义与 localStorage 勾选读写工具（与桌面端同口径同键名）。 */

export type WebrsSearchItem = { name: string; url: string };

export type WebrsRoad = { name: string; index: number; episodes: WebrsSearchItem[] };

export type WebrsGroup = {
  name: string;
  status: "ok" | "empty" | "error" | "captcha";
  error: string;
  items: WebrsSearchItem[];
  via?: string;
};

export type WebrsRuleInfo = {
  name: string;
  version?: string;
  mode?: string;
  kind?: "kazumi" | "maccms";
};

export type WebrsCatalogItem = {
  name: string;
  version: string;
  author?: string;
  useNativePlayer?: boolean;
  lastUpdate?: number;
};

export type WebrsUpdateItem = {
  name: string;
  localVersion: string;
  remoteVersion: string;
};

export type MaccmsCatItem = {
  name: string;
  version: string;
  api: string;
  installed: boolean;
  localVersion: string;
  updatable: boolean;
};

export const WEBRS_ENABLED_KEY = "anibox.webrs.enabledSources";
export const WEBRS_MACCMS_KEY = "anibox.webrs.maccmsEnabled";

/** 读取指定 localStorage 勾选名单（null = 从未改过 → 视为全启用）。 */
export function readEnabledKey(key: string): string[] | null {
  try {
    const raw = localStorage.getItem(key);
    if (raw == null) return null;
    const v = JSON.parse(raw);
    return Array.isArray(v) ? v.filter((x) => typeof x === "string") : [];
  } catch {
    return null;
  }
}

export function loadEnabled(): string[] | null {
  return readEnabledKey(WEBRS_ENABLED_KEY);
}

export function agoOf(ts?: number): string {
  if (!ts || ts <= 0) return "";
  const mins = Math.floor((Date.now() - ts) / 60000);
  if (mins < 1) return "刚刚";
  if (mins < 60) return `${mins}分钟前`;
  const hrs = Math.floor(mins / 60);
  if (hrs < 24) return `${hrs}小时前`;
  const days = Math.floor(hrs / 24);
  return days < 30 ? `${days}天前` : `${Math.floor(days / 30)}个月前`;
}
