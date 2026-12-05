// lib/installReset.ts —— 服务端 installId 变更检测与本应用浏览器本地存储精准清理。
//
// 目的：卸载应用（选择删除数据）并重新安装时，服务端卸载脚本无法直接清除浏览器同域
// localStorage；服务端在新建 config.json 时生成全新 installId 并随 probe_session 下发，
// 前端检测到 installId 变更或首次重装未授权时，仅精准清理 AniBox 自有键前缀，绝不触碰
// 飞牛 NAS 原生站点自己的任何 localStorage 数据。

export const SERVER_INSTALL_ID_KEY = "anibox-server-install-id";

const APP_KEY_PREFIXES = [
  "anibox",
  "fntv-",
  "fntv:",
  "fntv_",
  "fntv.",
  "fntvplus",
];

/** 判断一个 localStorage 键是否属于 AniBox 应用自身（严禁误删 fnOS 原生站点键）。 */
export function isAppLocalStorageKey(key: string): boolean {
  const low = String(key || "").toLowerCase();
  return APP_KEY_PREFIXES.some((p) => low.startsWith(p));
}

/** 清空浏览器中属于 AniBox 的全部 localStorage 与 sessionStorage 残留键。 */
export function clearAppBrowserStorage(): number {
  let removed = 0;
  try {
    const toDelete: string[] = [];
    for (let i = 0; i < localStorage.length; i++) {
      const k = localStorage.key(i);
      if (k && isAppLocalStorageKey(k)) {
        toDelete.push(k);
      }
    }
    for (const k of toDelete) {
      localStorage.removeItem(k);
      removed++;
    }
  } catch {
    /* ignore */
  }
  try {
    const sessDelete: string[] = [];
    for (let i = 0; i < sessionStorage.length; i++) {
      const k = sessionStorage.key(i);
      if (k && isAppLocalStorageKey(k)) {
        sessDelete.push(k);
      }
    }
    for (const k of sessDelete) {
      sessionStorage.removeItem(k);
    }
  } catch {
    /* ignore */
  }
  return removed;
}

/**
 * 同步服务端 installId。
 * - 若服务端给出了新 installId 且与本地记录不一致（说明卸载清数据后重装），
 *   或本地尚无 installId 且当前为全新未授权状态（老版本卸载清数据后首次装新版），
 *   则精准清空本应用全部浏览器本地缓存并写入新 installId，返回 true。
 * - 同一次安装实例重复打开时返回 false，保留用户偏好与免责声明同意记录。
 */
export function syncServerInstallId(serverInstallId: string | undefined, mediaAuthed: boolean): boolean {
  const nextId = String(serverInstallId ?? "").trim();
  if (!nextId) return false;
  try {
    const prevId = String(localStorage.getItem(SERVER_INSTALL_ID_KEY) ?? "").trim();
    if (prevId === nextId) {
      return false;
    }
    const shouldReset = prevId !== "" || !mediaAuthed;
    if (shouldReset) {
      clearAppBrowserStorage();
    }
    localStorage.setItem(SERVER_INSTALL_ID_KEY, nextId);
    return shouldReset;
  } catch {
    return false;
  }
}
