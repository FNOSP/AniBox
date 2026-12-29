// lib/danmakuConfigApi.ts —— 网页端设置页「弹幕」配置数据服务层。
// 职责：集中封装与 Go 后端弹幕源（danmu_api / 弹弹play / B站扫码与 Cookie）及
// 用户屏蔽偏好的全部接口交互，保持 UI 组件纯渲染。
import { DanmakuService, type FilterConfig } from "../player/danmaku/DanmakuService";

export type DanmakuBlockKey = "scroll" | "top" | "bottom" | "color" | "reverse" | "advanced";

export const DANMAKU_BLOCK_OPTIONS: { key: DanmakuBlockKey; label: string }[] = [
  { key: "scroll", label: "滚动" },
  { key: "top", label: "顶部" },
  { key: "bottom", label: "底部" },
  { key: "color", label: "彩色" },
  { key: "reverse", label: "逆向" },
  { key: "advanced", label: "高级" },
];

export interface DandanplayStatusInfo {
  enabled: boolean;
  configured: boolean;
  credential: "builtin" | "custom" | "none" | string;
  secretCount?: number;
  appId?: string;
}

export interface BiliCookieStatusInfo {
  exists: boolean;
  uid?: string;
}

export interface DanmuDiagStep {
  id: string;
  label: string;
  state: "ok" | "warn" | "fail" | "skip" | string;
  ms: number;
  detail: string;
  hint?: string;
}

export interface DanmuDiagReport {
  ok: boolean;
  maskedBase?: string;
  summary?: string;
  steps: DanmuDiagStep[];
}

export interface DanmakuServerSnapshot {
  danmuApiEnabled: boolean;
  danmuApiBase: string;
  dandanplayEnabled: boolean;
  dandanplayAppId: string;
  dandanplayAppSecretSet: boolean;
  dandanplayStatus: DandanplayStatusInfo | null;
  biliStatus: BiliCookieStatusInfo | null;
  blockKeys: DanmakuBlockKey[];
  blacklistText: string;
}

async function reqJson<T>(url: string, init?: RequestInit): Promise<T> {
  const r = await fetch(url, { credentials: "include", ...init });
  const j = await r.json().catch(() => null);
  if (!r.ok) {
    const msg = j && (j.error || j.message) ? String(j.error || j.message) : `HTTP ${r.status}`;
    throw new Error(msg);
  }
  return j as T;
}

function postJson<T>(url: string, body: unknown): Promise<T> {
  return reqJson<T>(url, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body ?? {}),
  });
}

/** 将后端 biliDanmakuBlockTypes（数组或逗号串）归一化为界面屏蔽键集合。 */
export function parseServerBlockKeys(raw: unknown): DanmakuBlockKey[] {
  const out = new Set<DanmakuBlockKey>();
  const feedToken = (tok: unknown) => {
    const s = String(tok ?? "").trim().toLowerCase();
    if (!s) return;
    if (s === "scroll" || s === "1" || s === "2" || s === "3") out.add("scroll");
    else if (s === "bottom" || s === "4") out.add("bottom");
    else if (s === "top" || s === "5") out.add("top");
    else if (s === "reverse" || s === "6") out.add("reverse");
    else if (s === "advanced" || s === "7" || s === "8") out.add("advanced");
    else if (s === "color") out.add("color");
  };
  if (Array.isArray(raw)) {
    raw.forEach(feedToken);
  } else if (typeof raw === "string") {
    const trimmed = raw.trim();
    if (trimmed.startsWith("[")) {
      try {
        const arr = JSON.parse(trimmed);
        if (Array.isArray(arr)) {
          arr.forEach(feedToken);
          return [...out];
        }
      } catch {
        /* 退回逗号拆分 */
      }
    }
    trimmed.split(",").forEach(feedToken);
  }
  return [...out];
}

/** 将本地 FilterConfig 转为屏蔽键集合（无服务端数据时作初始值）。 */
export function filterToBlockKeys(f: FilterConfig): DanmakuBlockKey[] {
  const out = new Set<DanmakuBlockKey>();
  const nums = new Set(f.blockTypes ?? []);
  if (nums.has(1) || nums.has(2) || nums.has(3)) out.add("scroll");
  if (nums.has(4)) out.add("bottom");
  if (nums.has(5)) out.add("top");
  if (nums.has(6)) out.add("reverse");
  if (nums.has(7) || nums.has(8)) out.add("advanced");
  if (f.blockColor) out.add("color");
  return [...out];
}

/** 将屏蔽键与多行黑名单转为 DanmakuService 消费的 FilterConfig。 */
export function blockKeysToFilter(keys: DanmakuBlockKey[], blacklistText: string): FilterConfig {
  const blockTypes: number[] = [];
  if (keys.includes("scroll")) blockTypes.push(1, 2, 3);
  if (keys.includes("bottom")) blockTypes.push(4);
  if (keys.includes("top")) blockTypes.push(5);
  if (keys.includes("reverse")) blockTypes.push(6);
  if (keys.includes("advanced")) blockTypes.push(7, 8);
  const blacklist = blacklistText
    .split(/\r?\n/)
    .map((s) => s.trim())
    .filter(Boolean);
  return {
    blacklist,
    blockTypes,
    blockColor: keys.includes("color"),
  };
}

/** 并行读取设置页弹幕分类所需的全部服务端状态与个人屏蔽偏好。 */
export async function fetchDanmakuServerSnapshot(): Promise<DanmakuServerSnapshot> {
  const [settings, ddp, bili] = await Promise.all([
    reqJson<Record<string, any>>("/app/anibox/api/settings").catch(() => ({} as Record<string, any>)),
    reqJson<DandanplayStatusInfo>("/app/anibox/api/bridge/dandanplay/status").catch(() => null),
    reqJson<BiliCookieStatusInfo>("/app/anibox/api/bridge/bili/status").catch(() => null),
  ]);
  const localFilter = DanmakuService.loadFilter();
  const hasServerTypes = settings && settings.biliDanmakuBlockTypes !== undefined;
  const hasServerList = settings && typeof settings.biliDanmakuBlacklist === "string";

  const blockKeys = hasServerTypes
    ? parseServerBlockKeys(settings.biliDanmakuBlockTypes)
    : filterToBlockKeys(localFilter);
  const blacklistText = hasServerList
    ? String(settings.biliDanmakuBlacklist)
    : localFilter.blacklist.join("\n");

  // 同步回本地镜像，保证进入播放页立即按最新规则生效
  DanmakuService.saveFilter(blockKeysToFilter(blockKeys, blacklistText));

  return {
    danmuApiEnabled: !!settings?.danmuApiEnabled,
    danmuApiBase: typeof settings?.danmuApiBase === "string" ? settings.danmuApiBase : "",
    dandanplayEnabled: settings?.dandanplayEnabled === true || settings?.dandanplayEnabled === "1" || settings?.dandanplayEnabled === "true" || !!ddp?.enabled,
    dandanplayAppId: typeof settings?.dandanplayAppId === "string" ? settings.dandanplayAppId : "",
    dandanplayAppSecretSet: !!settings?.dandanplayAppSecretSet || ddp?.credential === "custom",
    dandanplayStatus: ddp,
    biliStatus: bili,
    blockKeys,
    blacklistText,
  };
}

/** 保存用户级弹幕屏蔽规则（在后端 userPrefSettingKeys 白名单内，普通用户与管理员均可写入）。 */
export async function saveDanmakuFilterSettings(
  keys: DanmakuBlockKey[],
  blacklistText: string,
): Promise<void> {
  DanmakuService.saveFilter(blockKeysToFilter(keys, blacklistText));
  await postJson("/app/anibox/api/settings", {
    biliDanmakuBlockTypes: keys,
    biliDanmakuBlacklist: blacklistText,
  });
}

/** 保存自建弹幕源 danmu_api 开关与服务地址（管理员 / TCP 可写）。 */
export async function saveDanmuApiSettings(enabled: boolean, base: string): Promise<void> {
  const cleanBase = base.trim().replace(/\/+$/, "");
  await postJson("/app/anibox/api/settings", {
    danmuApiEnabled: enabled,
    danmuApiBase: cleanBase,
  });
}

export function testDanmuApiConnection(base: string): Promise<{ ok: boolean; message?: string }> {
  return postJson("/app/anibox/api/bridge/danmu/test", { base: base.trim().replace(/\/+$/, "") });
}

export function diagDanmuApiConnection(base: string): Promise<DanmuDiagReport> {
  return postJson("/app/anibox/api/bridge/danmu/diag", {
    base: base.trim().replace(/\/+$/, ""),
    timeoutMs: 8000,
    repeats: 1,
    keyword: "葬送的芙莉莲",
  });
}

export async function saveDandanplayEnabled(enabled: boolean): Promise<void> {
  await postJson("/app/anibox/api/settings", { dandanplayEnabled: enabled });
}

export async function saveDandanplayCredentials(appId: string, appSecret: string): Promise<void> {
  await postJson("/app/anibox/api/settings", {
    dandanplayAppId: appId.trim(),
    dandanplayAppSecret: appSecret.trim(),
  });
}

export function testDandanplayConnection(
  keyword = "葬送的芙莉莲",
): Promise<{ ok: boolean; credential?: string; costMs?: number; hits?: number; error?: string }> {
  return postJson("/app/anibox/api/bridge/dandanplay/test", { keyword });
}

export function fetchDandanplayStatus(): Promise<DandanplayStatusInfo> {
  return reqJson("/app/anibox/api/bridge/dandanplay/status");
}

export function fetchBiliStatus(): Promise<BiliCookieStatusInfo> {
  return reqJson("/app/anibox/api/bridge/bili/status");
}

export function generateBiliQr(): Promise<{ ok: boolean; key?: string; url?: string; error?: string }> {
  return postJson("/app/anibox/api/bridge/bili/qr-generate", {});
}

export function pollBiliQr(key: string): Promise<{ code: number; status?: string; expired?: boolean }> {
  return postJson("/app/anibox/api/bridge/bili/qr-poll", { key });
}

export function saveBiliManualCookie(raw: string): Promise<{ ok: boolean; uid?: string }> {
  return postJson("/app/anibox/api/bridge/bili/manual", { raw: raw.trim() });
}

export function clearBiliCookie(): Promise<{ ok: boolean }> {
  return postJson("/app/anibox/api/bridge/bili/clear", {});
}

let qrLibPromise: Promise<void> | null = null;

function ensureQrLib(): Promise<void> {
  if (typeof (window as any).qrcode === "function") return Promise.resolve();
  if (qrLibPromise) return qrLibPromise;
  qrLibPromise = new Promise<void>((resolve, reject) => {
    const s = document.createElement("script");
    s.src = "/app/anibox/api/bridge/bili/qr-lib";
    s.async = true;
    s.onload = () => resolve();
    s.onerror = () => {
      qrLibPromise = null;
      reject(new Error("二维码绘制脚本加载失败"));
    };
    document.head.appendChild(s);
  });
  return qrLibPromise;
}

/** 借助 Go 服务端内置 qrcode.min.js 在本地离线绘制二维码 DataURL，不依赖外网。 */
export async function buildQrDataUrl(text: string): Promise<string> {
  await ensureQrLib();
  const factory = (window as any).qrcode;
  if (typeof factory !== "function") throw new Error("二维码库不可用");
  const qr = factory(0, "M");
  qr.addData(text);
  qr.make();
  return qr.createDataURL(6, 3);
}
