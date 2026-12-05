/* 免责声明版本化同意状态存储：
   规则：首次安装（本地无同意记录）或应用版本更新（当前版本 !== 已同意版本）时弹出；
   同一版本点击「我已阅读并同意」后持久化当前版本号，再次打开不再重复弹出。 */

import { DISCLAIMER_ACK_KEY } from "./DisclaimerText";

/** 按版本号记录已同意免责声明的 localStorage 键前缀。 */
export const DISCLAIMER_VERSION_KEY = "anibox-disclaimer-ack-version";

/** 规范化版本号（去首尾空白与前缀 v/V）。 */
export function normalizeDisclaimerVersion(raw: string | null | undefined): string {
  const s = String(raw ?? "").trim().replace(/^[vV]/, "");
  return s;
}

function storageKeyFor(scopeKey?: string): string {
  const scope = String(scopeKey ?? "").trim();
  return scope && scope !== "default"
    ? `${DISCLAIMER_VERSION_KEY}:${scope}`
    : DISCLAIMER_VERSION_KEY;
}

/** 读取当前用户已同意的免责声明版本号（未同意过返回空串）。 */
export function readAckedDisclaimerVersion(scopeKey?: string): string {
  try {
    const scoped = normalizeDisclaimerVersion(localStorage.getItem(storageKeyFor(scopeKey)));
    if (scoped) return scoped;
    if (scopeKey && scopeKey !== "default") {
      return normalizeDisclaimerVersion(localStorage.getItem(DISCLAIMER_VERSION_KEY));
    }
    return "";
  } catch {
    return "";
  }
}

/** 记录当前用户已同意指定版本的免责声明。 */
export function writeAckedDisclaimerVersion(version: string, scopeKey?: string): void {
  const ver = normalizeDisclaimerVersion(version);
  if (!ver) return;
  try {
    localStorage.setItem(storageKeyFor(scopeKey), ver);
    localStorage.setItem(DISCLAIMER_VERSION_KEY, ver);
    localStorage.setItem(DISCLAIMER_ACK_KEY, "1");
  } catch {
    /* ignore */
  }
}

/** 判定当前版本是否需要弹出免责声明（首次安装或版本变更时为 true）。 */
export function shouldShowDisclaimerForVersion(
  currentVersion: string,
  ackedVersion: string,
): boolean {
  const cur = normalizeDisclaimerVersion(currentVersion);
  if (!cur) return false;
  const ack = normalizeDisclaimerVersion(ackedVersion);
  return !ack || ack !== cur;
}
