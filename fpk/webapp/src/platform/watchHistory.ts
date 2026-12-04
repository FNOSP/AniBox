// platform/watchHistory.ts —— 网页端观影记录、年度报告与个人评分通道。
//
// 优先直连 Go 服务端（POST /app/fntvplus/api/bridge/webapp/invoke）：
//   · get_watch_history：实时拉取飞牛 /v/api/v1/play/list + 服务端多用户隔离台账合并 +
//     季/剧竖版海报与剧级 guid 富化 + 作品级聚合 + 手动元数据覆盖 + 个人评分/热力图；
//   · get_watch_report / record_watch_session / get_my_rating / set_my_rating：服务端持久化，
//     并自动携带迁入浏览器旧 localStorage 数据；仅当服务端请求失败时降级本地兜底。
import { listLocalHistory, updateLocalProgress, type LocalHistoryEntry } from "../lib/watchHistoryLocal";
import { MIN_VALID_TS } from "../lib/watchStats";

const LS_RATINGS_KEY = "fntv:webapp-ratings";

export type LocalRatingRecord = { score: number; review: string; updatedAt: number };

export type LocalHistoryItem = {
  guid: string;
  title: string;
  episode?: string;
  episodeCount?: number;
  poster?: string;
  tmdbId?: string;
  bgmId?: string;
  type?: string;
  playedAt?: number;
  source?: string;
  sourceName?: string;
  seriesGuid?: string;
  progress?: number;
  durationMs?: number;
  finished?: boolean;
  sessions?: { playedAt: number; progress: number; durationMs?: number; finished?: boolean; episode?: string }[];
  myRating?: number;
  myReview?: string;
};

export type WatchHistoryResp = {
  items: LocalHistoryItem[];
  fnosOk: boolean;
  fnosError: string;
  heat: { y: number; m0: number; d: number; count: number }[];
};

export type WatchReportResp = {
  years: number[];
  events: {
    ts: number;
    guid: string;
    title: string;
    type: string;
    source: string;
    ms: number;
    durationMs: number;
    progress: number;
    finished: boolean;
  }[];
  days: { y: number; m0: number; d: number; count: number }[];
};

function loadLocalRatings(): Record<string, LocalRatingRecord> {
  try {
    return JSON.parse(localStorage.getItem(LS_RATINGS_KEY) || "{}");
  } catch {
    return {};
  }
}

function saveLocalRatings(store: Record<string, LocalRatingRecord>): void {
  try {
    localStorage.setItem(LS_RATINGS_KEY, JSON.stringify(store));
  } catch {
    /* ignore */
  }
}

async function invokeWebappBridge<T>(cmd: string, args?: Record<string, unknown>): Promise<T> {
  const r = await fetch("/app/fntvplus/api/bridge/webapp/invoke", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    credentials: "include",
    body: JSON.stringify({ cmd, args: args ?? {} }),
  });
  if (!r.ok) {
    let detail = "";
    try {
      const j = await r.json();
      detail = j && (j.error || j.message) ? String(j.error || j.message) : "";
    } catch {
      /* ignore */
    }
    throw new Error(detail || `HTTP ${r.status}`);
  }
  const data = await r.json();
  if (data && data.ok === false && data.error) {
    throw new Error(String(data.error));
  }
  return data as T;
}

/** 仅在服务端不可达时使用的本地降级聚合（与服务端同口径：按 seriesGuid || guid 聚合）。 */
function aggregateFallback(entries: LocalHistoryEntry[], ratings: Record<string, LocalRatingRecord>): LocalHistoryItem[] {
  const byKey = new Map<string, LocalHistoryItem>();
  for (const e of entries) {
    if (!e.guid) continue;
    if (!e.title && !e.tvTitle && !e.poster) continue;
    const key = e.seriesGuid || e.guid;
    const progress = e.finished ? 1 : (e.durationMs > 0 ? Math.min(1, Math.max(0, e.positionMs / e.durationMs)) : 0);
    const ep = e.episode || (e.title !== e.tvTitle && e.tvTitle ? e.title : undefined);
    const session = {
      playedAt: e.updatedAt,
      progress,
      durationMs: e.durationMs,
      finished: e.finished,
      episode: ep,
    };
    const prev = byKey.get(key);
    if (!prev) {
      byKey.set(key, {
        guid: key,
        seriesGuid: e.seriesGuid,
        title: e.tvTitle || e.title,
        episode: ep,
        poster: e.poster,
        tmdbId: e.tmdbId,
        bgmId: e.bgmId,
        type: e.type,
        playedAt: e.updatedAt,
        source: e.source || (e.guid.startsWith("webrs:") ? "webrs" : "fnos"),
        progress,
        durationMs: e.durationMs,
        finished: e.finished,
        sessions: [session],
      });
    } else {
      if (e.updatedAt > (prev.playedAt ?? 0)) {
        prev.playedAt = e.updatedAt;
        prev.poster = e.poster || prev.poster;
        prev.progress = progress;
        prev.durationMs = Math.max(prev.durationMs ?? 0, e.durationMs);
        prev.episode = ep || prev.episode;
      }
      prev.finished = !!(prev.finished || e.finished);
      prev.sessions!.push(session);
    }
  }
  const out: LocalHistoryItem[] = [];
  for (const it of byKey.values()) {
    it.sessions!.sort((a, b) => b.playedAt - a.playedAt);
    const isMovie = String(it.type ?? "").toLowerCase() === "movie";
    it.episodeCount = isMovie ? 0 : new Set(it.sessions!.map((s) => s.episode).filter(Boolean)).size;
    const mr = ratings[it.guid];
    if (mr) {
      it.myRating = mr.score;
      it.myReview = mr.review;
    }
    out.push(it);
  }
  out.sort((a, b) => (b.playedAt ?? 0) - (a.playedAt ?? 0));
  return out;
}

function heatFromEntries(entries: LocalHistoryEntry[]): { y: number; m0: number; d: number; count: number }[] {
  const dayWorks = new Map<string, Set<string>>();
  for (const e of entries) {
    if (e.updatedAt < MIN_VALID_TS) continue;
    const d = new Date(e.updatedAt);
    const key = `${d.getFullYear()}-${d.getMonth()}-${d.getDate()}`;
    const set = dayWorks.get(key) ?? new Set<string>();
    set.add(e.seriesGuid || e.guid);
    dayWorks.set(key, set);
  }
  const out: { y: number; m0: number; d: number; count: number }[] = [];
  for (const [key, set] of dayWorks) {
    const [ys, m0s, ds] = key.split("-");
    const y = Number(ys);
    if (y < 2000) continue;
    out.push({ y, m0: Number(m0s), d: Number(ds), count: set.size });
  }
  return out;
}

/** 观影记录主拉取：直连 Go 服务端获取飞牛 play/list + 多用户台账 + 海报富化 + 作品级聚合。 */
export async function fetchWatchHistory(): Promise<WatchHistoryResp> {
  const localEntries = listLocalHistory();
  const localRatings = loadLocalRatings();
  try {
    const resp = await invokeWebappBridge<WatchHistoryResp>("get_watch_history", {
      localEntries,
      localRatings,
    });
    if (resp && Array.isArray(resp.items)) {
      return {
        items: resp.items,
        fnosOk: !!resp.fnosOk,
        fnosError: String(resp.fnosError ?? ""),
        heat: Array.isArray(resp.heat) ? resp.heat : [],
      };
    }
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e);
    return {
      items: aggregateFallback(localEntries, localRatings),
      fnosOk: false,
      fnosError: msg || "服务端暂不可用",
      heat: heatFromEntries(localEntries),
    };
  }
  return {
    items: aggregateFallback(localEntries, localRatings),
    fnosOk: false,
    fnosError: "返回数据格式异常",
    heat: heatFromEntries(localEntries),
  };
}

/** 年度报告数据源：优先读 Go 服务端多用户持久化台账，失败降级本地。 */
export async function fetchWatchReport(): Promise<WatchReportResp> {
  const localEntries = listLocalHistory();
  try {
    const resp = await invokeWebappBridge<WatchReportResp>("get_watch_report", { localEntries });
    if (resp && Array.isArray(resp.years)) {
      return {
        years: resp.years,
        events: Array.isArray(resp.events) ? resp.events : [],
        days: Array.isArray(resp.days) ? resp.days : [],
      };
    }
  } catch {
    /* 降级走本地镜像 */
  }
  const years = new Set<number>([new Date().getFullYear()]);
  const events = localEntries
    .filter((e) => e.updatedAt >= MIN_VALID_TS && (e.title || e.tvTitle || e.poster))
    .map((e) => {
      years.add(new Date(e.updatedAt).getFullYear());
      return {
        ts: e.updatedAt,
        guid: e.guid,
        title: e.tvTitle || e.title,
        type: e.type,
        source: e.source || "fnos",
        ms: e.positionMs,
        durationMs: e.durationMs,
        progress: e.durationMs > 0 ? Math.min(1, Math.max(0, e.positionMs / e.durationMs)) : 0,
        finished: !!e.finished,
      };
    });
  return { years: [...years].sort((a, b) => a - b), events, days: heatFromEntries(localEntries) };
}

/** 播放结束回填真实观看时长/进度/完成态（双写本地镜像 + Go 服务端）。 */
export async function recordWatchSessionRemote(args: {
  guid: string;
  watchedMs?: number;
  durationMs?: number;
  progress?: number;
  finished?: boolean;
  meta?: Record<string, unknown>;
}): Promise<void> {
  const guid = String(args?.guid ?? "");
  if (!guid) return;
  updateLocalProgress(guid, {
    positionMs: Number(args.watchedMs ?? 0) || undefined,
    durationMs: Number(args.durationMs ?? 0) || undefined,
    finished: args.finished,
    title: typeof args.meta?.title === "string" ? args.meta.title : undefined,
    tvTitle: typeof args.meta?.tvTitle === "string" ? args.meta.tvTitle : undefined,
    episode: typeof args.meta?.episode === "string" ? args.meta.episode : undefined,
    poster: typeof args.meta?.poster === "string" ? args.meta.poster : undefined,
    type: typeof args.meta?.type === "string" ? args.meta.type : undefined,
    parentGuid: typeof args.meta?.parentGuid === "string" ? args.meta.parentGuid : undefined,
    seriesGuid: typeof args.meta?.seriesGuid === "string" ? args.meta.seriesGuid : undefined,
  });
  try {
    await invokeWebappBridge("record_watch_session", args);
  } catch {
    /* 离线/网络异常不影响播放收尾 */
  }
}

/** 读取作品个人评分（优先 Go 服务端多用户持久化，回退本地镜像）。 */
export async function fetchMyRating(key: string): Promise<LocalRatingRecord | null> {
  const k = String(key ?? "").trim();
  if (!k) return null;
  try {
    const r = await invokeWebappBridge<LocalRatingRecord | null>("get_my_rating", { key: k });
    if (r && typeof r === "object" && ("score" in r || "review" in r)) {
      return r;
    }
  } catch {
    /* 回退本地 */
  }
  return loadLocalRatings()[k] ?? null;
}

/** 保存作品个人评分（双写本地镜像 + Go 服务端多用户持久化）。 */
export async function saveMyRatingRemote(
  key: string,
  score: number,
  review: string,
): Promise<{ ok: boolean }> {
  const k = String(key ?? "").trim();
  const clamped = Math.max(0, Math.min(5, Number(score) || 0));
  const text = String(review ?? "");
  const store = loadLocalRatings();
  if (clamped === 0 && !text) delete store[k];
  else store[k] = { score: clamped, review: text, updatedAt: Date.now() };
  saveLocalRatings(store);

  try {
    await invokeWebappBridge("set_my_rating", { key: k, score: clamped, review: text });
  } catch {
    /* 离线时本地镜像已写入 */
  }
  return { ok: true };
}
