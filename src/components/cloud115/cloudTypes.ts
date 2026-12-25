export type ProviderInfo = { id: string; label: string; logged: boolean; userName: string };

export type Entry = {
  fileId: string;
  navId?: string;
  path?: string;
  name: string;
  isDir: boolean;
  size: number;
  kind: "dir" | "video" | "audio" | "other" | "sub";
};

export type ListResp = { items: Entry[]; nextCursor: string; count?: number };

// [lc-1892] 网盘媒体库视图（cloud_library_items 的索引 + 元数据）
export type CloudLibItem = {
  fileId: string;
  parent: string;
  name: string;
  size: number;
  kind: "movie" | "episode";
  title: string;
  epTitle: string;
  year: number;
  season: number;
  episode: number;
};

export type CloudMeta = {
  tmdbId: number;
  mediaType: string;
  title: string;
  poster: string;
  year: number;
};

export type LibResp = {
  provider: string;
  scannedAtMs: number;
  items: CloudLibItem[];
  meta: Record<string, CloudMeta>;
};

export type ScanResp = {
  ok: boolean;
  count: number;
  movies: number;
  episodes: number;
  jav: number;
  resumable: boolean;
};

export type LibGroup = {
  key: string;
  title: string;
  year: number;
  meta?: CloudMeta;
  files: CloudLibItem[];
};

export type Crumb = { fid: string; name: string };
export type WebdavAccount = { id: string; name: string; url: string; username: string };

/** [lc-2345] Emby / Jellyfin 媒体服务器账号（同一份后端实现，按 kind 区分） */
export type MediaServerAccount = {
  id: string;
  kind: "emby" | "jellyfin";
  label: string;
  name: string;
  url: string;
  username: string;
  /** [lc-2345] 跳过 HTTPS 证书校验（自建服务器常用自签证书） */
  insecure?: boolean;
};

/** [lc-2345] 媒体服务器条目：比网盘多两个字段 */
export type MediaEntry = Entry & { itemType?: string; episodeLabel?: string };

export type WebdavForm = { name: string; url: string; user: string; pass: string };
export type MediaServerForm = {
  kind: "emby" | "jellyfin";
  name: string;
  url: string;
  user: string;
  pass: string;
  insecure: boolean;
};

/** [lc-1811] 播放档能力矩阵（server=服务端转码；local=本地 ffmpeg）
    [lc-2230] 光鸭无服务端转码（只有签名直链），走直链/本地转码档 */
export const SERVER_HLS = new Set(["115", "quark", "aliyun"]);
export const RENAMEABLE = new Set(["115", "quark", "aliyun", "baidu", "123", "guangyapan"]);

export const fmtSize = (n: number) => {
  if (!n) return "";
  const u = ["B", "KB", "MB", "GB", "TB"];
  let i = 0;
  let v = n;
  while (v >= 1024 && i < u.length - 1) {
    v /= 1024;
    i++;
  }
  return `${v >= 100 || i === 0 ? Math.round(v) : v.toFixed(1)} ${u[i]}`;
};
