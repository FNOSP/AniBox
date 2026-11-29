// platform/watchHistory.ts —— [lc-2535] get_watch_history / get_watch_report 网页端本地版。
//
// 桌面这两个命令由 Rust history.rs 出数据（本机台账 ∪ 飞牛 play/list → 按作品聚合）；
// 网页端没有 Rust 进程，从 watchHistoryLocal（localStorage 本机播放台账）构造同形状返回：
//   · items：按 guid 聚合（同一 guid 只出一条，playedAt 取最新），字段对齐 HistoryItem；
//   · heat：日级聚合（播放过就算；同一作品同一天只算一次，桌面 heat_days 口径）；
//   · fnosOk=false / fnosError 告知页面「仅本机记录」；
//   · report：events（事件级）+ days（日级），ReportResp 形状（watchStats.ts）。
import { listLocalHistory, type LocalHistoryEntry } from "../lib/watchHistoryLocal";
import { MIN_VALID_TS } from "../lib/watchStats";

export type LocalHistoryItem = {
  guid: string;
  title: string;
  episode?: string;
  episodeCount?: number;
  poster?: string;
  type?: string;
  playedAt?: number;
  source?: string;
  seriesGuid?: string;
  progress?: number;
  durationMs?: number;
  finished?: boolean;
  sessions?: { playedAt: number; progress: number; durationMs?: number; finished?: boolean; episode?: string }[];
  myRating?: number;
  myReview?: string;
};

/** 本机台账 → 按作品聚合（同一 guid 一条；sessions 时间倒序）。 */
function aggregateItems(entries: LocalHistoryEntry[]): LocalHistoryItem[] {
  const byGuid = new Map<string, LocalHistoryItem>();
  for (const e of entries) {
    if (!e.guid) continue;
    const progress = e.durationMs > 0 ? Math.min(1, Math.max(0, e.positionMs / e.durationMs)) : 0;
    const session = {
      playedAt: e.updatedAt,
      progress,
      durationMs: e.durationMs,
      finished: e.finished,
      episode: e.title !== e.tvTitle && e.tvTitle ? e.title : undefined,
    };
    const prev = byGuid.get(e.guid);
    if (!prev) {
      byGuid.set(e.guid, {
        guid: e.guid,
        title: e.tvTitle || e.title,
        episode: session.episode,
        poster: e.poster,
        type: e.type,
        playedAt: e.updatedAt,
        source: "local",
        seriesGuid: e.seriesGuid,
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
        prev.finished = e.finished;
        prev.durationMs = e.durationMs;
        prev.episode = session.episode;
      }
      prev.sessions!.push(session);
    }
  }
  const out: LocalHistoryItem[] = [];
  for (const it of byGuid.values()) {
    it.sessions!.sort((a, b) => b.playedAt - a.playedAt);
    // 剧集：episodeCount = 不同集号数（title 不同的会话数）
    if (it.type && it.type.toLowerCase() !== "movie") {
      it.episodeCount = new Set(it.sessions!.map((s) => s.episode ?? "")).size;
    } else {
      it.episodeCount = 0;
    }
    out.push(it);
  }
  out.sort((a, b) => (b.playedAt ?? 0) - (a.playedAt ?? 0));
  return out;
}

/** 日级聚合（heat_days 口径：播放过就算；同一作品同一天只算一次）。 */
function heatFromEntries(entries: LocalHistoryEntry[]): { y: number; m0: number; d: number; count: number }[] {
  const dayWorks = new Map<string, Set<string>>();
  for (const e of entries) {
    if (e.updatedAt < MIN_VALID_TS) continue;
    const d = new Date(e.updatedAt);
    const key = `${d.getFullYear()}-${d.getMonth()}-${d.getDate()}`;
    const set = dayWorks.get(key) ?? new Set<string>();
    set.add(e.guid);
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

export async function localHistoryItems(): Promise<{
  items: LocalHistoryItem[];
  fnosOk: boolean;
  fnosError: string;
  heat: { y: number; m0: number; d: number; count: number }[];
}> {
  const entries = listLocalHistory();
  return {
    items: aggregateItems(entries),
    fnosOk: false,
    fnosError: "网页端仅显示本机观看记录",
    heat: heatFromEntries(entries),
  };
}

export async function localWatchReport(): Promise<{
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
}> {
  const entries = listLocalHistory();
  const years = new Set<number>();
  const now = new Date();
  years.add(now.getFullYear()); // 当前年份即便没看过也进下拉（桌面 report_data 同口径）
  const events = entries
    .filter((e) => e.updatedAt >= MIN_VALID_TS)
    .map((e) => {
      years.add(new Date(e.updatedAt).getFullYear());
      return {
        ts: e.updatedAt,
        guid: e.guid,
        title: e.tvTitle || e.title,
        type: e.type,
        source: "local",
        ms: e.positionMs,
        durationMs: e.durationMs,
        progress: e.durationMs > 0 ? Math.min(1, Math.max(0, e.positionMs / e.durationMs)) : 0,
        finished: !!e.finished,
      };
    });
  return { years: [...years], events, days: heatFromEntries(entries) };
}
