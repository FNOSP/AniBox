/** [lc-2417] 详情页「艺术图」偏好存储（同步桌面 detailArtwork.ts 完整口径 + 网页端同源/镜像 URL 适配）。
 *
 * 相比桌面端（Tauri `http://artwork.localhost/<64hex>/<role>` 自定义协议），网页端浏览器无法访问
 * 自定义协议，因此：
 *   1. 持久化真源由 Go 后端 `read_detail_artwork` / `read_detail_artwork_batch` / `set_detail_artwork`
 *      落盘在 NAS `<configDir>/detail-artwork/prefs.json`（跨设备共享、重启不丢）；
 *   2. 后端存/返规范前缀 `tmdb-pref:/<file_path>`（既能与候选池原始 `/file_path` 严格区分，又能被
 *      `artworkUrl()` 直接转换成对应清晰度的 `tmdbImg()` 镜像 URL，全程零裂图、零 CORS 污染）；
 *   3. 内存缓存 + localStorage 持久化镜像保持与桌面端 100% 相同的 0ms 首帧注水与防闪切行为。 */
import { invoke } from "@/platform";
import { tmdbBackdropSize, tmdbImg } from "./images";

export type ArtworkRole = "poster" | "backdrop" | "logo";

export const ARTWORK_ROLES: ArtworkRole[] = ["poster", "backdrop", "logo"];

export const ROLE_LABEL: Record<ArtworkRole, string> = {
  poster: "海报",
  backdrop: "剧照",
  logo: "Logo",
};

export type ArtworkPicks = Partial<Record<ArtworkRole, string>>;

/** 规范化后的 TMDB 源路径映射（仅用于艺术图列表去重，避免用户设为偏好后同一张图在列表里出现两次） */
export type ArtworkSources = Partial<Record<ArtworkRole, string>>;

/** 网页端服务端保存的偏好值前缀（与原始 TMDB `/abc.jpg` 区分开，保证 `PolarisArtwork` 的 `isLocal` 与 `isTmdbPath` 语义严丝合缝） */
const WEB_PREF_PREFIX = "tmdb-pref:";

const SOURCES_KEY_PREFIX = "anibox:artwork-src:";
/** 跨重启持久化镜像：供首帧 0ms 同步还原已选艺术图，杜绝重启后闪现旧图。 */
const PICKS_MIRROR_KEY = "anibox:artwork-picks-mirror:v1";
const MAX_MIRROR_OWNERS = 160;

type PicksMirrorEntry = {
  picks: ArtworkPicks;
  updatedAt: number;
};

/** 内存缓存：按 owner 记住已读取过的艺术图偏好，避免切页/重进详情页出现「先闪旧图再换偏好图」 */
const picksCache = new Map<string, ArtworkPicks>();
/** 单条路径的缓存穿透版本号（网页端保留同签名导出供事件与单测共用） */
const artworkRevMap = new Map<string, number>();

/** 延迟初始化的跨重启镜像（仅进程启动首读一次 localStorage，之后走内存 O(1)） */
let mirrorLoaded = false;
let picksMirror: Record<string, PicksMirrorEntry> = {};

function ensureMirrorLoaded(): Record<string, PicksMirrorEntry> {
  if (mirrorLoaded) return picksMirror;
  mirrorLoaded = true;
  try {
    const raw = localStorage.getItem(PICKS_MIRROR_KEY);
    if (!raw) return picksMirror;
    const parsed = JSON.parse(raw) as unknown;
    if (!parsed || typeof parsed !== "object") return picksMirror;
    const next: Record<string, PicksMirrorEntry> = {};
    for (const [owner, val] of Object.entries(parsed as Record<string, unknown>)) {
      if (!owner || !val || typeof val !== "object") continue;
      const rec = val as Record<string, unknown>;
      const rawPicks = (rec.picks && typeof rec.picks === "object" ? rec.picks : {}) as Record<string, unknown>;
      const picks: ArtworkPicks = {};
      for (const r of ARTWORK_ROLES) {
        if (typeof rawPicks[r] === "string" && rawPicks[r]) picks[r] = rawPicks[r] as string;
      }
      next[owner] = {
        picks,
        updatedAt: typeof rec.updatedAt === "number" ? rec.updatedAt : 0,
      };
    }
    picksMirror = next;
  } catch {
    picksMirror = {};
  }
  return picksMirror;
}

function flushMirror(): void {
  try {
    const keys = Object.keys(picksMirror);
    if (keys.length > MAX_MIRROR_OWNERS) {
      keys.sort((a, b) => (picksMirror[b]?.updatedAt ?? 0) - (picksMirror[a]?.updatedAt ?? 0));
      for (const k of keys.slice(MAX_MIRROR_OWNERS)) delete picksMirror[k];
    }
    localStorage.setItem(PICKS_MIRROR_KEY, JSON.stringify(picksMirror));
  } catch {
    /* 忽略容量限制 */
  }
}

function writeMirror(owner: string, picks: ArtworkPicks): void {
  if (!owner) return;
  const map = ensureMirrorLoaded();
  const prev = map[owner]?.picks;
  if (
    prev &&
    (prev.poster ?? "") === (picks.poster ?? "") &&
    (prev.backdrop ?? "") === (picks.backdrop ?? "") &&
    (prev.logo ?? "") === (picks.logo ?? "")
  ) {
    return;
  }
  map[owner] = { picks: { ...picks }, updatedAt: Date.now() };
  flushMirror();
}

function clonePicks(p: ArtworkPicks): ArtworkPicks {
  return { ...p };
}

function bumpRev(storedPath: string | null | undefined, explicitRev?: number): void {
  if (!storedPath) return;
  if (typeof explicitRev === "number" && Number.isFinite(explicitRev) && explicitRev > 0) {
    artworkRevMap.set(storedPath, explicitRev);
    return;
  }
  artworkRevMap.set(storedPath, Date.now());
}

/** 查询当前存储值的修订号（用于事件载荷与外部同步）。 */
export function getArtworkRev(storedPath: string | null | undefined): number {
  if (!storedPath) return 0;
  return artworkRevMap.get(storedPath) ?? 0;
}

/** 同步读取本会话已与服务端核对过的艺术图偏好；未命中返回 `undefined`。 */
export function getCachedDetailArtwork(owner: string): ArtworkPicks | undefined {
  if (!owner) return undefined;
  const hit = picksCache.get(owner);
  return hit ? clonePicks(hit) : undefined;
}

/** 同步读取跨重启持久化的艺术图偏好镜像（先查会话内存缓存，再查 localStorage 镜像）；
 *  未记录过返回 `undefined`。供首页与详情页在挂载第 0ms 同步渲染最终图，消除冷启闪切。 */
export function getPersistedDetailArtwork(owner: string): ArtworkPicks | undefined {
  if (!owner) return undefined;
  const mem = picksCache.get(owner);
  if (mem) return clonePicks(mem);
  const mirror = ensureMirrorLoaded()[owner];
  return mirror ? clonePicks(mirror.picks) : undefined;
}

/** 强制刷新时清理指定 owner 或全部内存缓存，以便下一次重新向服务端核对。 */
export function invalidateDetailArtworkCache(owner?: string): void {
  if (owner) {
    picksCache.delete(owner);
  } else {
    picksCache.clear();
  }
}

/** 跨视图同步入口：收到 `artwork://prefs-changed` 事件时原地更新内存缓存、跨重启镜像与版本号，
 *  无需等待异步往返即可在首页 0ms 替换新图或恢复默认。 */
export function applyArtworkPrefChange(
  owner: string,
  role: ArtworkRole,
  storedPath: string | null,
  rev?: number,
): ArtworkPicks {
  if (!owner) return {};
  const base = picksCache.get(owner) ?? ensureMirrorLoaded()[owner]?.picks ?? {};
  const next: ArtworkPicks = { ...base };
  if (storedPath) {
    next[role] = storedPath;
    bumpRev(storedPath, rev);
  } else {
    delete next[role];
  }
  picksCache.set(owner, next);
  writeMirror(owner, next);
  return clonePicks(next);
}

/** owner 串：与桌面端 1:1 同口径，形如 `["tmdb","tv","206630"]`。 */
export function artworkOwner(tmdbId: number | string | null | undefined, mediaType: "movie" | "tv"): string {
  const id = String(tmdbId ?? "").trim();
  if (!/^\d+$/.test(id)) return "";
  return JSON.stringify(["tmdb", mediaType, id]);
}

/** 统一媒体类型判定（大小写不敏感）："Movie" / "movie" → false，其余视为剧集 true。 */
export function isSeriesMediaType(type?: string | null): boolean {
  return String(type ?? "").trim().toLowerCase() !== "movie";
}

/** 从条目中提取纯数字 TMDB id（支持 `tmdb_id` / `tmdbId` 与 `trim_id` 的 `tm12345` / 纯数字形式）。 */
export function extractTmdbId(item: {
  tmdb_id?: string | number | null;
  tmdbId?: string | number | null;
  trim_id?: string | null;
  trimId?: string | null;
}): string {
  const direct = String(item.tmdb_id ?? item.tmdbId ?? "").trim();
  if (/^\d+$/.test(direct) && Number(direct) > 0) return direct;
  const trim = String(item.trim_id ?? item.trimId ?? "").trim();
  const m = /^tm(\d+)$/i.exec(trim);
  if (m && Number(m[1]) > 0) return m[1];
  if (/^\d+$/.test(trim) && Number(trim) > 0) return trim;
  return "";
}

/** 把首页条目映射成 owner 串（与详情页 `artworkOwner` 同一套口径；支持显式传 `isSeries`）。 */
export function ownerFromMedia(
  item: {
    tmdb_id?: string | number | null;
    tmdbId?: string | number | null;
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

function readSourcesMap(owner: string): ArtworkSources {
  if (!owner) return {};
  try {
    const raw = localStorage.getItem(SOURCES_KEY_PREFIX + owner);
    if (!raw) return {};
    const parsed = JSON.parse(raw) as unknown;
    if (!parsed || typeof parsed !== "object") return {};
    const out: ArtworkSources = {};
    for (const r of ARTWORK_ROLES) {
      const v = (parsed as Record<string, unknown>)[r];
      if (typeof v === "string" && v) out[r] = v;
    }
    return out;
  } catch {
    return {};
  }
}

function writeSourcesMap(owner: string, role: ArtworkRole, src: string | null): void {
  if (!owner) return;
  try {
    const cur = readSourcesMap(owner);
    if (src) cur[role] = src;
    else delete cur[role];
    if (Object.keys(cur).length === 0) localStorage.removeItem(SOURCES_KEY_PREFIX + owner);
    else localStorage.setItem(SOURCES_KEY_PREFIX + owner, JSON.stringify(cur));
  } catch {
    /* localStorage 不可用或配额满时静默降级 */
  }
}

/** 读取某个 owner 已保存的偏好对应的 TMDB 源路径映射（用于艺术图列表去重）。 */
export function readArtworkSources(owner: string): ArtworkSources {
  return readSourcesMap(owner);
}

/** 网页端把后端存的艺术图偏好值转换为可直接挂在 `<img src>` 的 URL。
 *
 *  支持格式：
 *    1. `tmdb-pref:/abc.jpg`（Go 后端 `set_detail_artwork` 规范返回值）→ 走 `tmdbImg()` 镜像代理；
 *    2. 裸 TMDB file_path `/abc.jpg` → 走 `tmdbImg()` 镜像代理；
 *    3. 完整 `http(s)://` 或同源 `/app/anibox/...` / `/v/api/...` → 原样返回；
 *    4. 其它非法值（含桌面旧本地盘路径 `C:\...`）→ 返回空串（前端自动回退默认图，绝不输出 `artwork.localhost` 裂图）。 */
export function artworkUrl(
  storedPath: string | null | undefined,
  role?: ArtworkRole,
): string {
  const raw = String(storedPath ?? "").trim();
  if (!raw) return "";
  const size = role === "backdrop" ? tmdbBackdropSize() : role === "logo" ? "w500" : "w780";
  if (raw.startsWith(WEB_PREF_PREFIX)) {
    const fp = raw.slice(WEB_PREF_PREFIX.length).trim();
    if (/^\/[^:]*\.(jpe?g|png|webp|avif)$/i.test(fp)) {
      return tmdbImg(fp, size);
    }
    return "";
  }
  if (/^https?:\/\//i.test(raw)) return raw;
  if (raw.startsWith("/app/anibox/") || raw.startsWith("/v/api/")) return raw;
  if (/^\/[^:]*\.(jpe?g|png|webp|avif)$/i.test(raw)) {
    return tmdbImg(raw, size);
  }
  return "";
}

/** 读取某部作品已存的图片偏好（返回 role → 存储标识，未设的 role 不出现）。 */
export async function readDetailArtwork(owner: string): Promise<ArtworkPicks> {
  if (!owner) return {};
  const raw = await invoke<Record<string, unknown>>("read_detail_artwork", { owner });
  const out: ArtworkPicks = {};
  if (raw && typeof raw === "object") {
    for (const r of ARTWORK_ROLES) {
      const v = raw[r];
      if (typeof v === "string" && v && artworkUrl(v, r)) out[r] = v;
    }
  }
  picksCache.set(owner, out);
  writeMirror(owner, out);
  return clonePicks(out);
}

/** 批量读取多部作品的图片偏好（首页轮播一次往返全拿到）。 */
export async function readDetailArtworkBatch(
  owners: string[],
): Promise<Record<string, ArtworkPicks>> {
  const clean = Array.from(new Set(owners.filter(Boolean)));
  if (!clean.length) return {};
  const raw = await invoke<Record<string, Record<string, unknown>>>("read_detail_artwork_batch", {
    owners: clean,
  });
  const out: Record<string, ArtworkPicks> = {};
  for (const owner of clean) {
    const rec = raw && typeof raw === "object" ? raw[owner] : undefined;
    const picks: ArtworkPicks = {};
    if (rec && typeof rec === "object") {
      for (const r of ARTWORK_ROLES) {
        const v = rec[r];
        if (typeof v === "string" && v && artworkUrl(v, r)) picks[r] = v;
      }
    }
    picksCache.set(owner, picks);
    writeMirror(owner, picks);
    if (Object.keys(picks).length) out[owner] = clonePicks(picks);
  }
  return out;
}

/** 设为默认 / 恢复默认。
 *  `src` 为 null 或空串 → 恢复默认（删除服务端该 role 记录），返回 `""`；
 *  `src` 为 TMDB file_path → 写入服务端持久化并返回规范前缀串 `tmdb-pref:/xxx.jpg`。 */
export async function setDetailArtwork(
  owner: string,
  role: ArtworkRole,
  src: string | null,
): Promise<string> {
  if (!owner) throw new Error("缺少作品标识，无法保存图片偏好");
  const saved = await invoke<string>("set_detail_artwork", {
    owner,
    role,
    src: src || null,
  });
  const savedStr = typeof saved === "string" ? saved : "";
  const cur = clonePicks(picksCache.get(owner) ?? {});
  if (savedStr) {
    cur[role] = savedStr;
    bumpRev(savedStr);
  } else {
    delete cur[role];
  }
  picksCache.set(owner, cur);
  writeMirror(owner, cur);
  writeSourcesMap(owner, role, savedStr ? src : null);
  return savedStr;
}
