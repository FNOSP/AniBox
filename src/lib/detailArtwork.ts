/** [lc-2417] 详情页「图片偏好」—— 照 WWPlayer 1.3.20 的
 *  `dist/assets/detailArtwork-CnbqF2uh.js` 复刻。
 *
 * 源实现（逐条对照）：
 * ```js
 * let h = ["poster", "backdrop", "logo"];            // 三个角色，顺序固定
 * function u(e) {                                     // owner 串
 *   let t = e.mediaType === "episode" && e.seriesId;
 *   return JSON.stringify([e.sourceServerId || "metadata",
 *     e.localLibraryId || e.moduleRef?.moduleId || "",
 *     t ? "tv" : e.mediaType,
 *     t || e.embyId || e.id]);
 * }
 * function d(e, t = [], n = e.artwork) { ... }        // 候选池归一化+去重
 * function f(e, t) {                                  // 偏好覆盖
 *   return { poster: t.poster || e.detailPoster || e.poster, ... };
 * }
 * ```
 *
 * 与源实现的差异（本项目没有 sourceServerId / emby / moduleRef 这些概念）：
 *   · owner 串改成 `["tmdb", mediaType, tmdbId]` —— 稳定、可复现、跨季不串。
 *   · 候选池直接取自 `tmdb_show_details` 的 `imagePools`（后端已按面积降序排好）。
 */
import { invoke } from "@tauri-apps/api/core";

/** 三个角色 —— 与后端 `detail_artwork::ROLES` 及源实现的 `["poster","backdrop","logo"]` 逐字一致。
 *  ⚠ 不含 "art"：「艺术图」是区块标题（源 i18n `detail.artwork`），不是分类。 */
export const ARTWORK_ROLES = ["poster", "backdrop", "logo"] as const;
export type ArtworkRole = (typeof ARTWORK_ROLES)[number];

/** 角色 → 界面标签。取自源 i18n：
 *  `detail.art.poster` = 海报 / `detail.art.backdrop` = 剧照 / `detail.art.logo` = Logo */
export const ROLE_LABEL: Record<ArtworkRole, string> = {
  poster: "海报",
  backdrop: "剧照",
  logo: "Logo",
};

/** owner 串：本项目用 TMDB 身份（源实现用 sourceServerId/libraryId/embyId 组合）。
 *  形如 `["tmdb","tv",206630]` —— 同一部剧的所有集共用同一个 owner（源实现里
 *  剧集也用 seriesId 而不是单集 id，语义相同）。 */
export function artworkOwner(tmdbId: number | string, mediaType: "tv" | "movie"): string {
  return JSON.stringify(["tmdb", mediaType, String(tmdbId ?? "")]);
}

/** 已存偏好：role → 本地文件绝对路径（后端给的是路径，这里拼成协议 URL）。 */
export type ArtworkPicks = Partial<Record<ArtworkRole, string>>;

/** 已存偏好的 TMDB 源路径映射：role → TMDB file_path（用于列表去重与状态识别）。 */
export type ArtworkSources = Partial<Record<ArtworkRole, string>>;

const ARTWORK_SRC_STORAGE_KEY = "anibox-artwork-src-map";
const ARTWORK_PICKS_STORAGE_KEY = "anibox-artwork-picks-v1";
const ARTWORK_REV_STORAGE_KEY = "anibox-artwork-rev-v1";
const MAX_SRC_OWNERS = 300;
const MAX_PERSISTED_REVS = 400;

/** 内存版本表：同名 <role>.webp 覆盖写入后递增版本，避免 WebView2/浏览器命中旧图缓存。 */
const artworkRevMap = new Map<string, number>();

/** 进程级 LRU 偏好路径缓存：owner → ArtworkPicks（含空对象 `{}` 表示本会话已确认磁盘无偏好）。
 *  首页批量读（readDetailArtworkBatch）与详情页单读/保存共用同一缓存，进详情页 0ms 同步命中。 */
const MAX_PICKS_CACHE = 300;
const artworkPicksCache = new Map<string, ArtworkPicks>();
/** 持久化镜像（跨重启复用）：启动第 0ms 即可同步命中上次落盘的偏好图，随后后台与磁盘静默校对。 */
const persistedPicksMap = new Map<string, ArtworkPicks>();
let persistedLoaded = false;

function hasStorage(): boolean {
  try {
    return typeof localStorage !== "undefined";
  } catch {
    return false;
  }
}

function normLocalPath(localPath: string): string {
  return String(localPath ?? "").trim().replace(/\\/g, "/").toLowerCase();
}

function sanitizePicks(raw: unknown): ArtworkPicks {
  const out: ArtworkPicks = {};
  if (!raw || typeof raw !== "object") return out;
  const obj = raw as Record<string, unknown>;
  for (const role of ARTWORK_ROLES) {
    const p = String(obj[role] ?? "").trim();
    if (p) out[role] = p;
  }
  return out;
}

function ensurePersistedLoaded(): void {
  if (persistedLoaded) return;
  persistedLoaded = true;
  if (!hasStorage()) return;
  try {
    const rawPicks = localStorage.getItem(ARTWORK_PICKS_STORAGE_KEY);
    if (rawPicks) {
      const parsed = JSON.parse(rawPicks) as Record<string, unknown>;
      if (parsed && typeof parsed === "object") {
        for (const [owner, val] of Object.entries(parsed)) {
          if (!owner) continue;
          persistedPicksMap.set(owner, sanitizePicks(val));
        }
      }
    }
  } catch {
    /* 忽略损坏快照 */
  }
  try {
    const rawRev = localStorage.getItem(ARTWORK_REV_STORAGE_KEY);
    if (rawRev) {
      const parsed = JSON.parse(rawRev) as Record<string, unknown>;
      if (parsed && typeof parsed === "object") {
        for (const [k, v] of Object.entries(parsed)) {
          const n = Number(v);
          if (k && Number.isFinite(n) && n > 0) artworkRevMap.set(k, n);
        }
      }
    }
  } catch {
    /* 忽略损坏快照 */
  }
}

function flushPersistedPicks(): void {
  if (!hasStorage()) return;
  try {
    const out: Record<string, ArtworkPicks> = {};
    for (const [k, v] of persistedPicksMap.entries()) out[k] = v;
    localStorage.setItem(ARTWORK_PICKS_STORAGE_KEY, JSON.stringify(out));
  } catch {
    /* 配额不足等静默忽略 */
  }
}

function flushPersistedRevs(): void {
  if (!hasStorage()) return;
  try {
    const out: Record<string, number> = {};
    for (const [k, v] of artworkRevMap.entries()) out[k] = v;
    localStorage.setItem(ARTWORK_REV_STORAGE_KEY, JSON.stringify(out));
  } catch {
    /* 配额不足等静默忽略 */
  }
}

function picksEqual(a?: ArtworkPicks, b?: ArtworkPicks): boolean {
  if (!a || !b) return false;
  return ARTWORK_ROLES.every((r) => (a[r] ?? "") === (b[r] ?? ""));
}

function setPersistedPicks(owner: string, picks: ArtworkPicks): void {
  if (!owner) return;
  ensurePersistedLoaded();
  const clean = sanitizePicks(picks);
  const prev = persistedPicksMap.get(owner);
  if (prev && picksEqual(prev, clean)) return;
  persistedPicksMap.delete(owner);
  persistedPicksMap.set(owner, clean);
  while (persistedPicksMap.size > MAX_PICKS_CACHE) {
    const oldest = persistedPicksMap.keys().next().value;
    if (oldest === undefined) break;
    persistedPicksMap.delete(oldest);
  }
  flushPersistedPicks();
}

function setArtworkPicksCache(owner: string, picks: ArtworkPicks): void {
  if (!owner) return;
  const clean = sanitizePicks(picks);
  artworkPicksCache.delete(owner);
  artworkPicksCache.set(owner, clean);
  if (artworkPicksCache.size > MAX_PICKS_CACHE) {
    const oldest = artworkPicksCache.keys().next().value;
    if (oldest !== undefined) artworkPicksCache.delete(oldest);
  }
  setPersistedPicks(owner, clean);
}

/** 同步读取本会话已与磁盘核对过的偏好缓存（未核对过返回 `undefined`，已核对无偏好返回 `{}`）。 */
export function getCachedDetailArtwork(owner: string): ArtworkPicks | undefined {
  if (!owner) return undefined;
  const hit = artworkPicksCache.get(owner);
  if (!hit) return undefined;
  artworkPicksCache.delete(owner);
  artworkPicksCache.set(owner, hit);
  return { ...hit };
}

/** 0ms 同步读取持久化艺术图偏好（优先本会话缓存，其次跨重启持久化镜像）。
 *  用于首页轮播和详情页冷启动首帧直接落位最终偏好图，避免先画默认图再切回偏好图。 */
export function getPersistedDetailArtwork(owner: string): ArtworkPicks | undefined {
  if (!owner) return undefined;
  const mem = getCachedDetailArtwork(owner);
  if (mem !== undefined) return mem;
  ensurePersistedLoaded();
  const hit = persistedPicksMap.get(owner);
  return hit ? { ...hit } : undefined;
}

/** 同步将单次偏好变更写入进程缓存与持久化镜像（供事件监听侧 0ms 同步生效）。 */
export function applyArtworkPrefChange(
  owner: string,
  role: ArtworkRole,
  localPath: string | null,
  rev?: number,
): ArtworkPicks {
  if (!owner) return {};
  ensurePersistedLoaded();
  const base = artworkPicksCache.get(owner) ?? persistedPicksMap.get(owner) ?? {};
  const next: ArtworkPicks = { ...base };
  const cleanPath = String(localPath ?? "").trim();
  if (cleanPath) {
    next[role] = cleanPath;
    if (typeof rev === "number" && Number.isFinite(rev) && rev > 0) {
      const key = normLocalPath(cleanPath);
      if (key) {
        artworkRevMap.delete(key);
        artworkRevMap.set(key, rev);
        while (artworkRevMap.size > MAX_PERSISTED_REVS) {
          const oldest = artworkRevMap.keys().next().value;
          if (oldest === undefined) break;
          artworkRevMap.delete(oldest);
        }
        flushPersistedRevs();
      }
    }
  } else {
    delete next[role];
  }
  setArtworkPicksCache(owner, next);
  return next;
}

/** 强制刷新时清理指定 owner（或全部）的本会话偏好缓存（保留持久化镜像待磁盘校对覆盖）。 */
export function invalidateDetailArtworkCache(owner?: string): void {
  if (owner) artworkPicksCache.delete(owner);
  else artworkPicksCache.clear();
}

/** 递增指定本地偏好图的缓存版本号（保存成功后自动调用，并持久化以保持重启前后一致）。 */
export function bumpArtworkRev(localPath: string): number {
  ensurePersistedLoaded();
  const key = normLocalPath(localPath);
  if (!key) return 0;
  const next = Math.max(Date.now(), (artworkRevMap.get(key) ?? 0) + 1);
  artworkRevMap.delete(key);
  artworkRevMap.set(key, next);
  while (artworkRevMap.size > MAX_PERSISTED_REVS) {
    const oldest = artworkRevMap.keys().next().value;
    if (oldest === undefined) break;
    artworkRevMap.delete(oldest);
  }
  flushPersistedRevs();
  return next;
}

/** 查询指定本地偏好图的当前版本号（无记录返回 0）。 */
export function getArtworkRev(localPath: string): number {
  ensurePersistedLoaded();
  const key = normLocalPath(localPath);
  return key ? artworkRevMap.get(key) ?? 0 : 0;
}

/** 读取某个 owner 记录的偏好源路径（TMDB file_path），读取失败时静默返回空对象。 */
export function readArtworkSources(owner: string): ArtworkSources {
  if (!owner) return {};
  try {
    const raw = localStorage.getItem(ARTWORK_SRC_STORAGE_KEY);
    if (!raw) return {};
    const all = JSON.parse(raw) as Record<string, ArtworkSources>;
    const entry = all?.[owner];
    if (!entry || typeof entry !== "object") return {};
    const out: ArtworkSources = {};
    for (const role of ARTWORK_ROLES) {
      const p = String(entry[role] ?? "").trim();
      if (p) out[role] = p;
    }
    return out;
  } catch {
    return {};
  }
}

/** 写入或清除某个 owner + role 对应的 TMDB 源路径（src === null 时清除）。 */
export function writeArtworkSource(owner: string, role: ArtworkRole, src: string | null): void {
  if (!owner) return;
  try {
    const raw = localStorage.getItem(ARTWORK_SRC_STORAGE_KEY);
    const all: Record<string, ArtworkSources> = raw ? JSON.parse(raw) : {};
    const cur: ArtworkSources = { ...(all[owner] ?? {}) };
    if (src && src.trim()) {
      cur[role] = src.trim();
    } else {
      delete cur[role];
    }
    delete all[owner];
    if (Object.keys(cur).length > 0) {
      all[owner] = cur;
    }
    const keys = Object.keys(all);
    if (keys.length > MAX_SRC_OWNERS) {
      for (const k of keys.slice(0, keys.length - MAX_SRC_OWNERS)) {
        delete all[k];
      }
    }
    localStorage.setItem(ARTWORK_SRC_STORAGE_KEY, JSON.stringify(all));
  } catch {
    /* localStorage 不可用时静默忽略 */
  }
}

/** 本地偏好文件 → 可放进 <img src> 的 URL。
 *  协议：`artwork://preferred/<sha256(owner)>/<role>?v=<mtime>`
 *  与源实现的 `ww-image://preferred-artwork/<id>/<role>?v=mtimeNs` 同构。 */
export function artworkUrl(localPath: string, mtimeSec?: number): string {
  const raw = String(localPath ?? "").trim();
  if (!raw) return "";
  /* [lc-2419] 先把反斜杠统一成正斜杠再匹配。
     为什么不直接写 `[\\/]`：那个字符类在多层转义（TS 源码 → 打包 → 运行时
     → 测试脚本）里极易被吃成 `[\/]`（只剩斜杠），于是 **Windows 路径全部匹配失败**，
     函数返回空串、调用方回退成裸路径 → `<img src="C:\...">` 被当应用自身地址 → 裂图。
     这正是用户看到的「能打开显示，一下子又变成裂图」。
     统一分隔符后只用 `/` 匹配，与转义无关，行为确定。 */
  const p = raw.replace(/\\/g, "/");
  // 路径形如 .../detail-artwork/<64hex>/<role>.webp
  const m = /\/([a-f0-9]{64})\/(poster|backdrop|logo)\.webp$/i.exec(p);
  if (!m) return "";
  ensurePersistedLoaded();
  const v = mtimeSec ?? artworkRevMap.get(p.toLowerCase()) ?? 0;
  const path = `/${m[1].toLowerCase()}/${m[2].toLowerCase()}${v ? `?v=${v}` : ""}`;
  /* [lc-2421] 必须按平台分成两种形态 —— 与 `imgUrl()` / `imgproto.rs` 顶部注释同口径：
       · Windows：`http://artwork.localhost/<path>`
       · 其它：  `artwork://localhost/<path>`
     **不能写成 `artwork://preferred/...`**：Windows 上 WebView2 只认
     `http://<scheme>.localhost/` 这种形态，`scheme://host/` 不会路由到自定义协议处理器
     → 图片加载失败 → 用户看到的就是"设为偏好后变成裂图"
     （截图里首张空白框、后面几张正常，正是偏好图放首位但加载不到）。
     这跟 fntvimg 用 `http://fntvimg.localhost` 是同一个原因，不是我可选的风格。 */
  const isWin =
    typeof navigator !== "undefined" && navigator.userAgent.includes("Windows");
  return isWin ? `http://artwork.localhost${path}` : `artwork://localhost${path}`;
}

/** 读已存偏好（对应源 `window.wwPlayer.readDetailArtwork`）。 */
export async function readDetailArtwork(owner: string): Promise<ArtworkPicks> {
  const raw = await invoke<Record<string, string>>("read_detail_artwork", { owner });
  const out: ArtworkPicks = {};
  for (const role of ARTWORK_ROLES) {
    const p = raw?.[role];
    if (p) out[role] = p;
  }
  setArtworkPicksCache(owner, out);
  return out;
}

/** 设置 / 清除偏好（对应源 `window.wwPlayer.setDetailArtwork({owner,role,src})`）。
 *  `src === null` → 恢复默认（删本地文件），返回空串。 */
export async function setDetailArtwork(
  owner: string,
  role: ArtworkRole,
  src: string | null,
): Promise<string> {
  const localPath = await invoke<string>("set_detail_artwork", { owner, role, src });
  ensurePersistedLoaded();
  const base = artworkPicksCache.get(owner) ?? persistedPicksMap.get(owner) ?? {};
  const next: ArtworkPicks = { ...base };
  if (localPath) {
    bumpArtworkRev(localPath);
    writeArtworkSource(owner, role, src);
    next[role] = localPath;
  } else {
    writeArtworkSource(owner, role, null);
    delete next[role];
  }
  setArtworkPicksCache(owner, next);
  return localPath;
}

/** [lc-2420] 批量读偏好（首页轮播一次要显示 8+ 部片子，逐个 invoke 太慢）。
 *  返回 { owner: { role: 本地绝对路径 } }，没有偏好的 owner 不出现。
 *  对应后端 `read_detail_artwork_batch`。 */
export async function readDetailArtworkBatch(
  owners: string[],
): Promise<Record<string, Partial<Record<ArtworkRole, string>>>> {
  if (owners.length === 0) return {};
  const raw = await invoke<Record<string, Record<string, string>>>("read_detail_artwork_batch", {
    owners,
  });
  const out: Record<string, Partial<Record<ArtworkRole, string>>> = {};
  for (const [owner, roles] of Object.entries(raw ?? {})) {
    const m: Partial<Record<ArtworkRole, string>> = {};
    for (const role of ARTWORK_ROLES) {
      const p = roles?.[role];
      if (p) m[role] = p;
    }
    if (Object.keys(m).length > 0) out[owner] = m;
  }
  // 将本次批量查询涉及的全部 owner 同步入缓存（含无偏好项 `{}`），详情页 0ms 命中
  for (const owner of owners) {
    if (owner) setArtworkPicksCache(owner, out[owner] ?? {});
  }
  return out;
}

/** 统一媒体类型判定（大小写不敏感）："Movie" / "movie" → false，其余视为剧集 true。 */
export function isSeriesMediaType(type?: string | null): boolean {
  return String(type ?? "").trim().toLowerCase() !== "movie";
}

/** 从条目或飞牛详情对象提取数字 TMDB ID（支持 tmdb_id / tmdbId / trim_id=tm12345）。 */
export function extractTmdbId(item: {
  tmdb_id?: number | string | null;
  tmdbId?: number | string | null;
  trim_id?: string | null;
  trimId?: string | null;
}): string {
  const direct = String(item.tmdb_id ?? item.tmdbId ?? "").trim();
  if (/^\d+$/.test(direct)) return direct;
  const trim = String(item.trim_id ?? item.trimId ?? "").trim();
  const m = /^(?:tm)(\d+)$/i.exec(trim);
  if (m) return m[1];
  if (/^\d+$/.test(trim)) return trim;
  return "";
}

/** [lc-2420] 把首页条目映射成 owner 串（与详情页 `artworkOwner` 同一套口径）。
 *  支持显式传 `isSeries` 或按条目 `type`（大小写不敏感）自动推导。 */
export function ownerFromMedia(
  item: {
    tmdb_id?: number | string | null;
    tmdbId?: number | string | null;
    trim_id?: string | null;
    trimId?: string | null;
    type?: string | null;
  },
  isSeries?: boolean,
): string {
  const id = extractTmdbId(item);
  if (!id) return "";
  const series = typeof isSeries === "boolean" ? isSeries : isSeriesMediaType(item.type);
  return artworkOwner(id, series ? "tv" : "movie");
}
