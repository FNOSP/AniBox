/* WebrsPanel 共享类型定义与 localStorage 勾选读写工具 */

export type WebrsSearchItem = { name: string; url: string };

export type WebrsRoad = { name: string; index: number; episodes: WebrsSearchItem[] };

// [lc-1606] 新增 captcha 状态：该源返回了反爬验证挑战页，需要人机验证
// [lc-1747] via:"harvest"（可选）：结果来自验证通过后的收割页缓存（无需网络），Rust 侧按需附加
export type WebrsGroup = {
  name: string;
  status: "ok" | "empty" | "error" | "captcha";
  error: string;
  items: WebrsSearchItem[];
  via?: string;
};

// [lc-1747] 嗅探进度事件（webrs-sniff-status，Rust 契约：字段名恒定、message 恒存在无话为空串）。
export type SniffStatus = {
  rule: string;
  url: string;
  status: "loading" | "hooked" | "hit" | "timeout" | "failed";
  message: string;
};

export type WebrsRuleInfo = {
  name: string;
  version?: string;
  mode?: string;
  kind?: "kazumi" | "maccms";
};

// [lc-1608] 在线规则目录条目（对应 Rust CatalogItem）+ 可更新项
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

// [lc-1757] 在线采集源目录条目（Rust MaccmsCatalogItem + 安装态）
export type MaccmsCatItem = {
  name: string;
  version: string;
  api: string;
  installed: boolean;
  localVersion: string;
  updatable: boolean;
};

export const WEBRS_ENABLED_KEY = "anibox.webrs.enabledSources";
// [lc-1755] 采集源（TMDB 剧集侧）独立勾选存储 —— 与 Kazumi 规则源完全分家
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

/** 已勾选源名单（localStorage 持久化）。null = 从未改过 → 视为全启用。 */
export function loadEnabled(): string[] | null {
  return readEnabledKey(WEBRS_ENABLED_KEY);
}

/** [lc-1775] 相对时间（最近观看 chips 用；无时间戳 → 空串不渲染） */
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
