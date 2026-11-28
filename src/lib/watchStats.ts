/**
 * 观影统计、GitHub 风格热力图、年度报告纯函数计算与评分分布聚合。
 * 由 WatchHistoryView、WatchReport 及发现页个人数据面板共同复用，避免重复实现。
 */

/** [lc-1668] 热力图的一天（count = 当天去重作品数；同一部剧一天只算一次） */
export type HistoryHeatDay = { y: number; m0: number; d: number; count: number };

export type HeatCell = { date: Date; count: number; future: boolean };

export const HEAT_CELL = 12; // 与 37-history.css 的 --hist-hcell 同步
export const HEAT_GAP = 4;
export const HEAT_WEEKS = 53;

export function localKey(d: Date): string {
  return `${d.getFullYear()}-${d.getMonth()}-${d.getDate()}`;
}

const pad2 = (n: number) => (n < 10 ? `0${n}` : `${n}`);
export const fmtDay = (d: Date) => `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`;

/** 颜色档位（0=空 1=1部 2=2~3 3=4~5 4=6+） */
export const heatLevel = (c: number) => (c <= 0 ? 0 : c === 1 ? 1 : c <= 3 ? 2 : c <= 5 ? 3 : 4);

export function buildHeat(days: HistoryHeatDay[]) {
  const counts = new Map<string, number>();
  for (const b of days) {
    if (b.count > 0) counts.set(`${b.y}-${b.m0}-${b.d}`, b.count);
  }
  const today = new Date();
  today.setHours(0, 0, 0, 0);
  const end = new Date(today);
  end.setDate(end.getDate() + (6 - end.getDay())); // 对齐到周六（本周尾）
  const start = new Date(end);
  start.setDate(start.getDate() - (HEAT_WEEKS * 7 - 1)); // 起点 = 周日
  const weeks: HeatCell[][] = [];
  const cursor = new Date(start);
  for (let w = 0; w < HEAT_WEEKS; w++) {
    const col: HeatCell[] = [];
    for (let dow = 0; dow < 7; dow++) {
      const future = cursor > today;
      col.push({ date: new Date(cursor), count: future ? 0 : counts.get(localKey(cursor)) ?? 0, future });
      cursor.setDate(cursor.getDate() + 1);
    }
    weeks.push(col);
  }
  const months: { left: number; text: string }[] = [];
  let lastMonth = -1;
  let skip = 0;
  weeks.forEach((wk, wi) => {
    const m = wk[0].date.getMonth();
    if (m !== lastMonth) {
      if (skip % 2 === 0) months.push({ left: wi * (HEAT_CELL + HEAT_GAP), text: `${m + 1}月` });
      lastMonth = m;
      skip++;
    }
  });
  const total = [...counts.values()].reduce((s, n) => s + n, 0);
  return { weeks, months, total, activeDays: counts.size };
}

/** 作品级最小输入（与 WatchHistoryView HistoryItem 结构兼容） */
export type StatsMediaFactInput = {
  guid: string;
  title: string;
  type?: string;
  progress?: number;
  durationMs?: number;
  finished?: boolean;
  myRating?: number;
};

/** 本机播放事件（Rust report_data.events） */
export type ReportEvent = {
  ts: number;
  guid: string;
  title: string;
  type?: string;
  source?: string;
  ms?: number;
  durationMs?: number;
  progress?: number;
  finished?: boolean;
};

/** 日级台账桶（月份 0 基） */
export type ReportDay = { y: number; m0: number; d: number; count: number };
export type ReportResp = { years?: number[]; events?: ReportEvent[]; days?: ReportDay[] };

export type ReportItem = { name: string; ms: number; prog: number; rating: number; type: string; finished: boolean };

export type YearReport = {
  year: number;
  totalMs: number;
  titles: number;
  finished: number;
  rated: number;
  monthMs: number[];
  hourMs: number[];
  activeDays: number;
  maxStreak: number;
  nightRatio: number;
  top: ReportItem[];
  source: "events" | "ledger";
  estimated: number;
};

export const MIN_VALID_TS = 946_684_800_000; // 2000-01-01，脏时间戳阈值
const FALLBACK_SESSION_MS = 30 * 60000;

function dayKey(ts: number): string {
  const d = new Date(ts);
  return `${d.getFullYear()}-${d.getMonth()}-${d.getDate()}`;
}

export function maxStreakOf(dayKeys: string[]): number {
  const days = Array.from(new Set(dayKeys)).sort();
  let maxStreak = 0;
  let run = 0;
  let prev = "";
  for (const dk of days) {
    if (prev) {
      const [py, pm, pd] = prev.split("-").map(Number);
      const [cy, cm, cd] = dk.split("-").map(Number);
      const gap = Math.round((new Date(cy, cm, cd).getTime() - new Date(py, pm, pd).getTime()) / 86400000);
      run = gap === 1 ? run + 1 : 1;
    } else run = 1;
    if (run > maxStreak) maxStreak = run;
    prev = dk;
  }
  return maxStreak;
}

function avgSessionMs(events: ReportEvent[]): number {
  let sum = 0;
  let n = 0;
  for (const e of events) if (e.ms && e.ms > 0) { sum += e.ms; n++; }
  return n > 0 ? sum / n : FALLBACK_SESSION_MS;
}

export function fmtHours(ms: number): string {
  const h = Math.round(ms / 3600000);
  return h >= 10000 ? (ms / 3600000 / 10000).toFixed(1) + " 万" : String(h);
}

function itemFacts(items: StatsMediaFactInput[]): ReportItem[] {
  return items.map((it) => {
    const dur = it.durationMs ?? 0;
    const watched = Math.min(1, Math.max(0, it.progress ?? 0));
    const ms = dur > 0 ? Math.round(dur * (watched > 0 ? watched : 0.05)) : 0;
    return {
      name: it.title || it.guid,
      ms,
      prog: it.progress ?? 0,
      rating: it.myRating ?? 0,
      type: it.type || "",
      finished: (it.finished ?? false) || (it.progress ?? 0) >= 1,
    };
  });
}

/** 由「事件台账 + 日级台账 + 作品级事实」算出某年的报告。 */
export function computeReport(
  events: ReportEvent[],
  days: ReportDay[],
  items: StatsMediaFactInput[],
  year: number,
): YearReport {
  const monthMs = new Array(12).fill(0) as number[];
  const hourMs = new Array(24).fill(0) as number[];
  const dayKeys: string[] = [];
  let totalMs = 0;
  let nightMs = 0;
  let estimated = 0;
  const fallback = avgSessionMs(events);
  const byKey = new Map<string, { name: string; ms: number; prog: number; finished: boolean }>();

  for (const e of events) {
    if (!e.ts || e.ts < MIN_VALID_TS) continue;
    const d = new Date(e.ts);
    if (d.getFullYear() !== year) continue;
    let ms = typeof e.ms === "number" && e.ms > 0 ? e.ms : 0;
    if (!ms) {
      ms = fallback;
      estimated++;
    }
    totalMs += ms;
    monthMs[d.getMonth()] += ms;
    hourMs[d.getHours()] += ms;
    if (d.getHours() < 5) nightMs += ms;
    dayKeys.push(dayKey(e.ts));
    const gk = e.guid || e.title || "unknown";
    const cur = byKey.get(gk);
    if (cur) {
      cur.ms += ms;
      cur.prog = Math.max(cur.prog, e.progress ?? 0);
      cur.finished = cur.finished || !!e.finished;
    } else {
      byKey.set(gk, { name: e.title || "未知作品", ms, prog: e.progress ?? 0, finished: !!e.finished });
    }
  }

  const metaByName = new Map(items.map((it) => [it.title || it.guid, it]));
  const facts = itemFacts(items);
  const factByName = new Map(facts.map((f) => [f.name, f]));

  if (totalMs > 0) {
    const top: ReportItem[] = [];
    byKey.forEach((v) => {
      const m = metaByName.get(v.name);
      const f = factByName.get(v.name);
      top.push({
        name: v.name,
        ms: v.ms,
        prog: v.prog || (m?.progress ?? 0),
        rating: m?.myRating ?? 0,
        type: m?.type || "",
        finished: v.finished || f?.finished || (m?.progress ?? 0) >= 1,
      });
    });
    top.sort((a, b) => b.ms - a.ms);
    return {
      year,
      totalMs,
      titles: top.length,
      finished: top.filter((t) => t.finished || t.prog >= 1).length,
      rated: top.filter((t) => t.rating > 0).length,
      monthMs,
      hourMs,
      activeDays: new Set(dayKeys).size,
      maxStreak: maxStreakOf(dayKeys),
      nightRatio: totalMs > 0 ? nightMs / totalMs : 0,
      top: top.slice(0, 5),
      source: "events",
      estimated,
    };
  }

  const ledMonth = new Array(12).fill(0) as number[];
  const ledDays = new Set<string>();
  let ledTotal = 0;
  for (const b of days) {
    if (b.y !== year) continue;
    const ms = Math.round(b.count * fallback);
    ledTotal += ms;
    ledMonth[b.m0] += ms;
    ledDays.add(`${b.y}-${b.m0}-${b.d}`);
  }
  const top = facts
    .filter((f) => f.ms > 0 || f.prog > 0)
    .sort((a, b) => b.ms - a.ms || b.prog - a.prog || b.rating - a.rating);
  return {
    year,
    totalMs: ledTotal,
    titles: top.length,
    finished: top.filter((t) => t.finished || t.prog >= 1).length,
    rated: top.filter((t) => t.rating > 0).length,
    monthMs: ledMonth,
    hourMs,
    activeDays: ledDays.size,
    maxStreak: maxStreakOf(Array.from(ledDays)),
    nightRatio: 0,
    top: top.slice(0, 5),
    source: "ledger",
    estimated: ledTotal > 0 ? ledDays.size : 0,
  };
}

/** 1–5 星评分分布桶（下标 0..4 对应 1..5 星）。 */
export function computeRatingBins(items: StatsMediaFactInput[]): number[] {
  const bins = [0, 0, 0, 0, 0];
  for (const it of items) {
    const r = Math.round(it.myRating ?? 0);
    if (r >= 1 && r <= 5) bins[r - 1]++;
  }
  return bins;
}
