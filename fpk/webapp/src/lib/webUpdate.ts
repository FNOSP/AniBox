// lib/webUpdate.ts —— Web 端（fpk）更新检测、本地缓存（6 小时）与浏览器直链下载工具。
// 后端路由：GET /app/anibox/api/bridge/webapp/update/check（CNB 独立清单优先 → 官网 → GitHub 兜底）

export interface WebUpdateResult {
  ok: boolean;
  hasRelease: boolean;
  hasUpdate: boolean;
  currentVersion: string;
  latestVersion: string;
  latestTag: string;
  publishedAt: string;
  file: string;
  size: number;
  sha256?: string;
  notes: string;
  downloadUrl: string;
  fallbackUrls: string[];
  sourceLabel: string;
  htmlUrl: string;
}

const CACHE_KEY = "anibox.web.update.cache.v1";
const IGNORED_KEY = "anibox.web.update.ignored.v1";
const CACHE_TTL_MS = 6 * 60 * 60 * 1000;

interface CachedEntry {
  checkedAt: number;
  appVersion: string;
  result: WebUpdateResult;
}

export function compareWebVersion(a: string, b: string): number {
  const pa = String(a || "").replace(/^v/i, "").split(".").map((s) => parseInt(s, 10) || 0);
  const pb = String(b || "").replace(/^v/i, "").split(".").map((s) => parseInt(s, 10) || 0);
  const len = Math.max(pa.length, pb.length);
  for (let i = 0; i < len; i++) {
    const x = pa[i] || 0;
    const y = pb[i] || 0;
    if (x !== y) return x > y ? 1 : -1;
  }
  return 0;
}

export function isWebVersionIgnored(version: string): boolean {
  const target = String(version || "").trim();
  if (!target) return false;
  try {
    const ignored = (localStorage.getItem(IGNORED_KEY) || "").trim();
    return Boolean(ignored) && compareWebVersion(ignored, target) >= 0;
  } catch {
    return false;
  }
}

export function ignoreWebVersion(version: string): void {
  const target = String(version || "").trim();
  if (!target) return;
  try {
    localStorage.setItem(IGNORED_KEY, target);
  } catch {
    /* ignore */
  }
}

function loadCachedEntry(currentVersion?: string): CachedEntry | null {
  try {
    const raw = localStorage.getItem(CACHE_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as CachedEntry;
    if (!parsed || typeof parsed !== "object" || !parsed.result) return null;
    if (Date.now() - Number(parsed.checkedAt || 0) > CACHE_TTL_MS) return null;
    const cur = String(currentVersion || "").replace(/^v/i, "").trim();
    if (cur && parsed.appVersion && parsed.appVersion !== cur) return null;
    return parsed;
  } catch {
    return null;
  }
}

function loadCached(currentVersion?: string): WebUpdateResult | null {
  return loadCachedEntry(currentVersion)?.result ?? null;
}

/** 读取未过期的本地检查缓存（不触发网络请求），用于关于页回显最近检测状态。 */
export function peekCachedWebUpdate(
  currentVersion?: string,
): { checkedAt: number; result: WebUpdateResult } | null {
  const entry = loadCachedEntry(currentVersion);
  if (!entry) return null;
  return { checkedAt: Number(entry.checkedAt || 0), result: entry.result };
}

function saveCache(result: WebUpdateResult): void {
  try {
    const entry: CachedEntry = {
      checkedAt: Date.now(),
      appVersion: String(result.currentVersion || "").replace(/^v/i, "").trim(),
      result,
    };
    localStorage.setItem(CACHE_KEY, JSON.stringify(entry));
  } catch {
    /* ignore */
  }
}

export async function checkWebUpdate(
  force = false,
  currentVersion?: string,
): Promise<WebUpdateResult> {
  if (!force) {
    const cached = loadCached(currentVersion);
    if (cached) return cached;
  }

  const url = force
    ? "/app/anibox/api/bridge/webapp/update/check?force=1"
    : "/app/anibox/api/bridge/webapp/update/check";

  const resp = await fetch(url, {
    method: "GET",
    credentials: "include",
    cache: force ? "no-store" : "default",
  });
  const data = await resp.json().catch(() => null);
  if (!resp.ok || !data || data.ok === false) {
    throw new Error(String(data?.error || `检查更新失败 (${resp.status})`));
  }

  const res: WebUpdateResult = {
    ok: true,
    hasRelease: Boolean(data.hasRelease),
    hasUpdate: Boolean(data.hasUpdate),
    currentVersion: String(data.currentVersion || currentVersion || "").trim(),
    latestVersion: String(data.latestVersion || "").trim(),
    latestTag: String(data.latestTag || "").trim(),
    publishedAt: String(data.publishedAt || "").trim(),
    file: String(data.file || "").trim(),
    size: Number(data.size) || 0,
    sha256: data.sha256 ? String(data.sha256) : undefined,
    notes: String(data.notes || "").trim(),
    downloadUrl: String(data.downloadUrl || "").trim(),
    fallbackUrls: Array.isArray(data.fallbackUrls)
      ? data.fallbackUrls.map((u: unknown) => String(u || "").trim()).filter(Boolean)
      : [],
    sourceLabel: String(data.sourceLabel || "腾讯 CNB").trim(),
    htmlUrl: String(data.htmlUrl || "https://690075.xyz").trim(),
  };

  saveCache(res);
  return res;
}

export function formatPackageSize(bytes: number): string {
  if (!bytes || bytes <= 0) return "";
  const mb = bytes / (1024 * 1024);
  if (mb >= 1) return `${mb.toFixed(1)} MB`;
  const kb = bytes / 1024;
  return `${Math.max(1, Math.round(kb))} KB`;
}

/** 触发浏览器直接下载 .fpk 安装包，不离开当前页面。 */
export function triggerBrowserDownload(url: string, fileName?: string): void {
  const target = String(url || "").trim();
  if (!target) return;
  const a = document.createElement("a");
  a.href = target;
  a.target = "_blank";
  a.rel = "noopener noreferrer";
  if (fileName) a.download = fileName;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
}
