/** [lc-2588] 网盘模块的 Tauri 调用层。
 *
 *  职责边界：**只说话，不渲染、不存状态**。视图层拿这里返回的纯数据直接渲染。
 *
 *  命令来源：
 *    · `cloud_browse`      —— [lc-2588] 新增的统一列目录（带 mtimeMs）
 *    · `cloud_providers`   —— 各家登录态
 *    · `cloud_qr_start` / `cloud_qr_poll` —— 扫码登录（既有，逻辑在 useCloudQrLogin）
 *    · `cloud_logout`
 *    · `webdav_accounts` / `webdav_add` / `webdav_remove` —— WebDAV 账号
 *    · `emby_accounts` 等 —— 媒体服务器（既有）
 *    · `cloud_library_favorite_folder` —— 收藏即入库
 *    · `cloud_play` —— 播放
 */
import { invoke } from "@tauri-apps/api/core";
import type { NetdiskEntry, NetdiskPage } from "./types";

/** 统一列目录。 */
export async function browse(
  sourceId: string,
  parent: string,
  cursor?: string,
): Promise<NetdiskPage> {
  const r = await invoke<{ items: NetdiskEntry[]; nextCursor?: string }>("cloud_browse", {
    sourceId,
    parent: parent || null,
    cursor: cursor || null,
  });
  return { items: r.items ?? [], nextCursor: r.nextCursor ?? "" };
}

/** 一次拉完整层（自动跟游标）。文件管理器要显示「共 N 项」和一次排序，
 *  分页加载会让排序只能排当前页 —— 这是截图里那种「共 4 个」列表的必要前提。 */
export async function browseAll(sourceId: string, parent: string): Promise<NetdiskEntry[]> {
  const out: NetdiskEntry[] = [];
  let cursor = "";
  const seen = new Set<string>();
  for (let guard = 0; guard < 200; guard++) {
    const page = await browse(sourceId, parent, cursor);
    out.push(...page.items);
    if (!page.nextCursor || seen.has(page.nextCursor)) break;
    seen.add(page.nextCursor);
    cursor = page.nextCursor;
  }
  return out;
}

export type ProviderInfo = { id: string; label: string; logged: boolean; userName: string };

export async function listProviders(): Promise<ProviderInfo[]> {
  const r = await invoke<ProviderInfo[]>("cloud_providers");
  return Array.isArray(r) ? r : [];
}

export async function logout(provider: string): Promise<void> {
  await invoke("cloud_logout", { provider });
}

export async function play(sourceId: string, fileId: string, name: string, mode?: string): Promise<void> {
  // WebDAV 走自家命令（参数是 accountId + 完整 URL，不是 fid）
  if (sourceId.startsWith("webdav:")) {
    const accountId = sourceId.slice("webdav:".length);
    await invoke("webdav_play", { accountId, url: fileId, name });
    return;
  }
  // 媒体服务器走 media_server_play（后端参数名是 id + item_id）
  if (sourceId.startsWith("emby:") || sourceId.startsWith("jellyfin:")) {
    const idx = sourceId.indexOf(":");
    const accountId = sourceId.slice(idx + 1);
    await invoke("media_server_play", { id: accountId, itemId: fileId, name });
    return;
  }
  await invoke("cloud_play", { provider: sourceId, fileId, name, mode: mode || null });
}

/** 收藏目录 = 加入媒体库 + 立刻扫描 + 增量刮削。 */
export async function favoriteFolder(
  provider: string,
  fid: string,
  name: string,
): Promise<{ ok: boolean; favorited: boolean; scan?: unknown }> {
  return invoke("cloud_library_favorite_folder", { provider, fid, name, favorite: true });
}

/** [lc-2596] 勾选若干目录一次性刮削入库（网盘页「选中项目刮削成库」用）。 */
export async function scrapePaths(
  provider: string,
  folders: { fid: string; name: string }[],
): Promise<{
  ok: boolean;
  rootsAdded: number;
  rootsTotal: number;
  scan?: { count?: number; movies?: number; episodes?: number };
  scrape?: { matched?: number; unmatched?: string[]; seasonsFetched?: number } | null;
}> {
  return invoke("cloud_library_scrape_paths", { provider, folders });
}

// [lc-2596] 事件名与广播函数定义在服务层（lib/cloudLibrary.ts），这里只转出，
// 让网盘模块的调用点不必跨目录 import。
export { CLOUD_LIB_CHANGED, notifyLibraryChanged } from "../../lib/cloudLibrary";

export async function listFavorites(): Promise<{ provider: string; fid: string; name: string }[]> {
  const r = await invoke<{ provider: string; fid: string; name: string }[]>("cloud_library_favorites");
  return Array.isArray(r) ? r : [];
}

export async function removeFavorite(provider: string, fid: string): Promise<void> {
  await invoke("cloud_library_favorite_folder", { provider, fid, name: "", favorite: false });
}

/** WebDAV 账号（既有的 webdav_accounts 命令）。 */
export type WebdavAccount = { id: string; name: string; url: string; username: string };

export async function listWebdavAccounts(): Promise<WebdavAccount[]> {
  const r = await invoke<WebdavAccount[]>("webdav_accounts");
  return Array.isArray(r) ? r : [];
}

export async function addWebdavAccount(form: {
  name: string;
  url: string;
  username: string;
  password: string;
}): Promise<WebdavAccount> {
  return invoke("webdav_account_add", form);
}

export async function removeWebdavAccount(id: string): Promise<void> {
  await invoke("webdav_account_del", { id });
}

/** 媒体服务器账号（Emby / Jellyfin）。 */
export type MediaServerAccount = {
  id: string;
  kind: "emby" | "jellyfin";
  label: string;
  name: string;
  url: string;
  username: string;
  insecure?: boolean;
};

export async function listMediaServerAccounts(): Promise<MediaServerAccount[]> {
  const r = await invoke<MediaServerAccount[]>("media_server_accounts");
  return Array.isArray(r) ? r : [];
}

/** 当前目录是否已在媒体库里（用于按钮画 ★）。 */
export async function isFavorited(provider: string, fid: string): Promise<boolean> {
  const rows = await listFavorites();
  return rows.some((r) => r.provider === provider && r.fid === fid);
}
