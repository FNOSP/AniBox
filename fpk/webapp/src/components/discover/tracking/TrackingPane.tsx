/* 发现页「追剧」：Trakt Web 同款 7 列追剧周日历 + 右侧迷你月历：
   · 左侧主区：月份头栏 + 本周条目数 + < 今天 > 切周 + 周视图/列表切换 + 7 列海报网格（当天高亮列 + 接下来分割线）
   · 右侧栏：迷你月历（当前选中周整行框选、今天实心圆点、点击任意日期跳转）+ 数据源筛选（全部/Trakt/Bangumi）+ 同步
   · 融合数据：Trakt 我的日历 + Bangumi 正在追番剧（严格过滤，仅显示正在追）；下方保留想看清单（非空时） */
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@/platform";
import {
  CalendarDays as IcoCal,
  ChevronLeft as IcoLeft,
  ChevronRight as IcoRight,
  Film as IcoFilm,
  LayoutGrid as IcoGrid,
  LayoutList as IcoList,
  Link2 as IcoLink,
  X as IcoX,
} from "@/components/icons";
import { tmdbImg } from "../../../lib/images";
import { invalidatePersistPrefix, readPersist, writePersist } from "../../../lib/discoverCache";
import {
  fetchTraktCalendarWeek,
  fetchTraktStatus,
  fetchTraktTracking,
  fetchTraktUserStats,
  toggleTraktWatch,
  type TraktCalendarItem,
  type TraktStatus,
  type TraktUserStats,
  type TraktWatchlistItem,
} from "../../../lib/trakt";
import { libHasTitle, normTitle, resolveLibItem, useLibIndex } from "../../../hooks/useLibIndex";
import { useRefresh } from "../../../hooks/useRefresh";
import type { BgmAccountState, BgmCalendarDay, BgmCalendarItem, MediaItem, TmdbDiscoverItem } from "../../../types";
import type { BgmCollectStats } from "../BgmAccountCard";
import { localDay } from "../shared";
import { MiniMonthCalendar, mondayOf, type CalSourceFilter } from "./MiniMonthCalendar";
import { PlatformSyncPanel } from "./PlatformSyncPanel";
import { TraktConnectModal } from "./TraktConnectModal";
import { TraktWeekCalendar, formatWeekHeader, type WeekCalendarEntry } from "./TraktWeekCalendar";

function toYmd(d: Date): string {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

function fmtTime12(iso: string): string {
  // 纯日期（YYYY-MM-DD，来自 TMDB 排期补全）没有具体播出时钟，不编造假时间
  if (!iso || iso.trim().length <= 10) return "";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return "";
  const h = d.getHours();
  const m = String(d.getMinutes()).padStart(2, "0");
  const period = h >= 12 ? "下午" : "上午";
  const h12 = h % 12 || 12;
  return `${period} ${h12}:${m}`;
}

function localYmdOf(isoOrYmd: string): string {
  const s = (isoOrYmd || "").trim();
  if (!s) return "";
  if (s.length <= 10) return s.slice(0, 10);
  const d = new Date(s);
  return Number.isNaN(d.getTime()) ? s.slice(0, 10) : toYmd(d);
}

function epLabelCN(season: number, episode: number): string {
  if (season > 0 && episode > 0) return `第${season}季 第${episode}集`;
  if (season === 0 && episode > 0) return `番外 第${episode}集`;
  if (episode > 0) return `第${episode}集`;
  if (season > 0) return `第${season}季`;
  return "";
}

// 详情页增删追剧日历后标记为脏，切回追剧页时绕过持久化缓存立即刷新
const TRACK_PREFIX = "track.v2.";
let traktCalDirty = false;
if (typeof window !== "undefined") {
  window.addEventListener("anibox-trakt-calendar-changed", () => {
    traktCalDirty = true;
    invalidatePersistPrefix(TRACK_PREFIX);
  });
}

function addDaysToYmd(ymd: string, delta: number): string {
  const dt = new Date(`${ymd}T00:00:00`);
  if (Number.isNaN(dt.getTime())) return ymd;
  dt.setDate(dt.getDate() + delta);
  return toYmd(dt);
}

/** 前端双重防线：严格剔除已完结剧集与已上映旧电影，避免历史老剧出现在「追踪中」 */
function isOngoingTrackItem(w: TraktWatchlistItem, todayYmd: string): boolean {
  const status = (w.status || "").trim().toLowerCase();
  const nextAir = (w.nextAirDate || "").trim().slice(0, 10);
  const lastAir = (w.lastAirDate || "").trim().slice(0, 10);
  const rd = (w.releaseDate || "").trim().slice(0, 10);

  if (w.mediaType === "movie") {
    if (rd && rd >= todayYmd) return true;
    return status === "planned" || status === "in production" || status === "post production" || status === "rumored";
  }

  if (nextAir && nextAir >= todayYmd) return true;
  if (status === "ended" || status === "canceled" || status === "cancelled") return false;
  if (w.inProduction) return true;
  if (status === "returning series" || status === "in production" || status === "planned" || status === "pilot") {
    return true;
  }
  if (rd && rd >= todayYmd) return true;
  if (lastAir && lastAir >= addDaysToYmd(todayYmd, -90)) return true;
  return false;
}

type TrackBasePersist = {
  status: TraktStatus | null;
  traktStats: TraktUserStats | null;
  bgmAcct: BgmAccountState;
  bgmStats: BgmCollectStats;
  watchlist: TraktWatchlistItem[];
};

export function TrackingPane({
  active,
  onOpenDetail,
  onOpenBgm,
  onOpenLib,
}: {
  active: boolean;
  onOpenDetail: (it: TmdbDiscoverItem, mediaType: "tv" | "movie") => void;
  onOpenBgm: (it: BgmCalendarItem) => void;
  onOpenLib: (item: MediaItem) => void;
}) {
  const lib = useLibIndex(active);
  const initWeek = useMemo(() => mondayOf(new Date()), []);
  const initWeekStr = toYmd(initWeek);
  const initBase = useMemo(() => readPersist<TrackBasePersist>(`${TRACK_PREFIX}base`).data, []);

  const [status, setStatus] = useState<TraktStatus | null>(() => initBase?.status ?? null);
  const [traktStats, setTraktStats] = useState<TraktUserStats | null>(() => initBase?.traktStats ?? null);
  const [bgmAcct, setBgmAcct] = useState<BgmAccountState>(() => initBase?.bgmAcct ?? { bound: false });
  const [bgmStats, setBgmStats] = useState<BgmCollectStats>(
    () => initBase?.bgmStats ?? { total: 0, byType: {} },
  );
  const [weekStart, setWeekStart] = useState<Date>(initWeek);
  const [viewMode, setViewMode] = useState<"week" | "list">("week");
  const [sourceFilter, setSourceFilter] = useState<CalSourceFilter>("all");
  const [traktItems, setTraktItems] = useState<TraktCalendarItem[]>(
    () => readPersist<TraktCalendarItem[]>(`${TRACK_PREFIX}week.${initWeekStr}`).data ?? [],
  );
  const [bgmDays, setBgmDays] = useState<BgmCalendarDay[]>(
    () => readPersist<BgmCalendarDay[]>("bgm.calendar").data ?? [],
  );
  const [bgmWatching, setBgmWatching] = useState<{ id: string; kind: number; name: string }[]>(() =>
    Array.isArray(initBase?.bgmStats?.list)
      ? initBase.bgmStats.list.filter((e) => e.kind === 3)
      : [],
  );
  const [airMap, setAirMap] = useState<Record<string, { ep: number; at: number; titles: string[] }>>(
    () =>
      readPersist<Record<string, { ep: number; at: number; titles: string[] }>>(`${TRACK_PREFIX}air.${initWeekStr}`)
        .data ?? {},
  );
  const [watchlist, setWatchlist] = useState<TraktWatchlistItem[]>(() => initBase?.watchlist ?? []);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [connectOpen, setConnectOpen] = useState(false);

  const wlShelfRef = useRef<HTMLDivElement | null>(null);
  const { tick: refreshTick, reportBusy } = useRefresh();
  const [lastTick, setLastTick] = useState(refreshTick);

  const weekStartStr = toYmd(weekStart);

  const loadBase = useCallback(async (force = false) => {
    if (!force) {
      const baseSnap = readPersist<TrackBasePersist>(`${TRACK_PREFIX}base`);
      const calSnap = readPersist<BgmCalendarDay[]>("bgm.calendar");
      if (baseSnap.fresh && baseSnap.data && calSnap.fresh && calSnap.data?.length) {
        return;
      }
    }
    try {
      const calSnap = !force ? readPersist<BgmCalendarDay[]>("bgm.calendar") : { data: null, fresh: false };
      const [st, bgmCal, bgmA, bgmS, ov] = await Promise.all([
        fetchTraktStatus().catch(() => null),
        calSnap.fresh && calSnap.data?.length
          ? Promise.resolve({ days: calSnap.data })
          : invoke<{ days?: BgmCalendarDay[] }>("bgm_calendar", { force, noEtag: false, day: localDay() }).catch(() => ({ days: [] })),
        invoke<BgmAccountState>("bgm_account_status").catch((): BgmAccountState => ({ bound: false })),
        invoke<BgmCollectStats>("bgm_collect_stats").catch((): BgmCollectStats => ({ total: 0, byType: {}, list: [] })),
        fetchTraktTracking(force).catch(() => null),
      ]);
      const nextDays = Array.isArray(bgmCal?.days) ? bgmCal.days : [];
      if (nextDays.length > 0 && !calSnap.fresh) {
        writePersist("bgm.calendar", nextDays);
      }
      setBgmDays(nextDays);
      setBgmAcct(bgmA);
      setBgmStats(bgmS);
      setBgmWatching(Array.isArray(bgmS?.list) ? bgmS.list.filter((e) => e.kind === 3) : []);
      const nextWl = Array.isArray(ov?.watchlist) ? ov.watchlist : [];
      setWatchlist(nextWl);
      let nextTs: TraktUserStats | null = null;
      if (st) {
        setStatus(st);
        if (st.connected) {
          nextTs = await fetchTraktUserStats(force).catch(() => null);
          setTraktStats(nextTs);
        } else {
          setTraktStats(null);
        }
      }
      writePersist<TrackBasePersist>(`${TRACK_PREFIX}base`, {
        status: st ?? null,
        traktStats: nextTs,
        bgmAcct: bgmA,
        bgmStats: bgmS,
        watchlist: nextWl,
      });
    } catch {
      /* ignore */
    }
  }, []);

  const weekSeqRef = useRef(0);
  const loadWeek = useCallback(async (startStr: string, force = false) => {
    const mySeq = ++weekSeqRef.current;
    const wkKey = `${TRACK_PREFIX}week.${startStr}`;
    if (!force) {
      const snap = readPersist<TraktCalendarItem[]>(wkKey);
      if (snap.fresh && snap.data && snap.data.length > 0) {
        if (weekSeqRef.current === mySeq) setTraktItems(snap.data);
        return;
      }
    }
    setBusy(true);
    setErr("");
    try {
      // 提前 1 天拉 9 天再按本地日期过滤，合并 Trakt + 本地订阅 + 飞牛媒体库在更剧集的真实 TMDB 排期
      const d = new Date(`${startStr}T00:00:00`);
      d.setDate(d.getDate() - 1);
      const queryStart = toYmd(d);
      const res = await fetchTraktCalendarWeek(queryStart, 9, force);
      if (weekSeqRef.current !== mySeq) return;
      const nextItems = Array.isArray(res?.items) ? res.items : [];
      if (nextItems.length > 0) {
        writePersist(wkKey, nextItems);
      }
      setTraktItems(nextItems);
    } catch (e) {
      if (weekSeqRef.current === mySeq) setErr(String(e));
    } finally {
      if (weekSeqRef.current === mySeq) setBusy(false);
    }
  }, []);

  useEffect(() => {
    if (!active) return;
    const force = traktCalDirty;
    traktCalDirty = false;
    void loadBase(force);
    void loadWeek(weekStartStr, force);
  }, [active, weekStartStr, loadBase, loadWeek]);

  useEffect(() => {
    const onChanged = () => {
      if (!active) return;
      traktCalDirty = false;
      void Promise.all([loadBase(true), loadWeek(weekStartStr, true)]);
    };
    window.addEventListener("anibox-trakt-calendar-changed", onChanged);
    return () => window.removeEventListener("anibox-trakt-calendar-changed", onChanged);
  }, [active, weekStartStr, loadBase, loadWeek]);

  useEffect(() => {
    if (!active || refreshTick === lastTick) return;
    setLastTick(refreshTick);
    reportBusy("tracking", true);
    void Promise.all([loadBase(true), loadWeek(weekStartStr, true)]).finally(() =>
      reportBusy("tracking", false),
    );
  }, [active, refreshTick, lastTick, weekStartStr, loadBase, loadWeek, reportBusy]);

  // 为追剧日历里的 Bangumi 正在追番剧 + 飞牛媒体库已命中当季新番补全 AniList 精确放送时刻
  useEffect(() => {
    if (!active || sourceFilter === "trakt" || !bgmDays.length) return;
    const hasBgmWatch = bgmWatching.length > 0;
    const hasLib = lib.byTitle.size > 0;
    if (!hasBgmWatch && !hasLib) return;

    const airKey = `${TRACK_PREFIX}air.${weekStartStr}`;
    const snap = readPersist<Record<string, { ep: number; at: number; titles: string[] }>>(airKey);
    if (snap.fresh && snap.data) {
      setAirMap(snap.data);
      return;
    }
    const subIds = new Set(bgmWatching.map((e) => e.id));
    const subNames = new Set(bgmWatching.map((e) => normTitle(e.name)).filter(Boolean));
    const matchedDays: { offset: number; items: BgmCalendarItem[] }[] = [];
    for (const dayGroup of bgmDays) {
      const offset = dayGroup.id - 1;
      if (offset < 0 || offset > 6) continue;
      const followed = (dayGroup.items ?? []).filter((it) => {
        const title = it.name_cn || it.name;
        const inLib = !!resolveLibItem(lib.byTitle, title) || (!!it.name && !!resolveLibItem(lib.byTitle, it.name));
        const inBgm =
          hasBgmWatch &&
          (subIds.has(String(it.id)) ||
            libHasTitle(subNames, title) ||
            (!!it.name && libHasTitle(subNames, it.name)));
        return inLib || inBgm;
      });
      if (followed.length > 0) matchedDays.push({ offset, items: followed });
    }
    if (!matchedDays.length) return;

    let alive = true;
    void Promise.all(
      matchedDays.map(async ({ offset, items }) => {
        const d = new Date(weekStart);
        d.setDate(d.getDate() + offset);
        d.setHours(0, 0, 0, 0);
        const start = Math.floor(d.getTime() / 1000);
        try {
          const res = await invoke<{ items?: { episode: number; airingAt: number; titles: string[] }[] }>(
            "anilist_day_schedule",
            { start, end: start + 86400 },
          );
          const idx = new Map<string, { ep: number; at: number; titles: string[] }>();
          for (const s of res?.items ?? []) {
            const titles = s.titles ?? [];
            for (const t of titles) {
              const n = normTitle(t);
              if (n.length >= 2 && !idx.has(n)) {
                idx.set(n, { ep: s.episode, at: s.airingAt, titles });
              }
            }
          }
          const out: Record<string, { ep: number; at: number; titles: string[] }> = {};
          for (const it of items) {
            const keys = [normTitle(it.name_cn || it.name), normTitle(it.name)].filter((k) => k.length >= 2);
            let hit = keys.map((k) => idx.get(k)).find(Boolean);
            if (!hit) {
              const kk = keys.filter((k) => k.length >= 3);
              for (const [t, v] of idx) {
                if (t.length >= 3 && kk.some((k) => t.startsWith(k) || k.startsWith(t))) {
                  hit = v;
                  break;
                }
              }
            }
            if (hit) out[String(it.id)] = hit;
          }
          return out;
        } catch {
          return {};
        }
      }),
    ).then((parts) => {
      if (!alive) return;
      const merged: Record<string, { ep: number; at: number; titles: string[] }> = {};
      for (const p of parts) Object.assign(merged, p);
      writePersist(airKey, merged);
      setAirMap(merged);
    });
    return () => {
      alive = false;
    };
  }, [active, sourceFilter, weekStart, weekStartStr, bgmDays, bgmWatching, lib.byTitle]);

  // 合并本周追剧日历：飞牛媒体库在更自动识别（零绑定生效） ∪ Trakt 我的日历 ∪ Bangumi 正在追，跨源自动去重
  const weekEntries = useMemo<WeekCalendarEntry[]>(() => {
    const start = new Date(weekStart);
    const end = new Date(weekStart);
    end.setDate(end.getDate() + 6);
    const minYmd = toYmd(start);
    const maxYmd = toYmd(end);

    const out: WeekCalendarEntry[] = [];
    const coveredTitlesThisWeek = new Set<string>();
    const byShowDay = new Map<string, WeekCalendarEntry>();

    if (sourceFilter !== "bgm") {
      const inRange = traktItems.filter((c) => {
        const dayYmd = localYmdOf(c.firstAired);
        if (dayYmd < minYmd || dayYmd > maxYmd) return false;
        const inLib = !!c.fromLibrary || !!resolveLibItem(lib.byTitle, c.title);
        if (sourceFilter === "trakt" && c.fromLibrary) return false;
        if (sourceFilter === "library" && !inLib) return false;
        return true;
      });
      // 本周已有正片（season > 0）的剧集：剔除同剧附加的 S00 迷你短片/番外
      const showsWithRegular = new Set<string>();
      for (const c of inRange) {
        for (const raw of [c.title, c.originalTitle, c.rawTitle]) {
          const n = normTitle(raw);
          if (n) coveredTitlesThisWeek.add(n);
        }
        if (c.season > 0) {
          showsWithRegular.add(c.tmdbId > 0 ? `id:${c.tmdbId}` : `t:${normTitle(c.title)}`);
        }
      }

      for (const c of inRange) {
        const norm = normTitle(c.title);
        const showKey = c.tmdbId > 0 ? `id:${c.tmdbId}` : `t:${norm}`;
        if (c.season === 0 && showsWithRegular.has(showKey)) continue;

        const dayYmd = localYmdOf(c.firstAired);
        const airIso = c.firstAired.trim().length <= 10 ? `${dayYmd}T12:00:00` : c.firstAired;
        const inLib = !!c.fromLibrary || !!resolveLibItem(lib.byTitle, c.title);
        const entrySource: WeekCalendarEntry["source"] = c.fromLibrary ? "library" : "trakt";

        // 同一部剧同一天有多条（如双集连播）：合并为一张卡片
        const key = `${dayYmd}|${c.tmdbId || norm}`;
        const existing = byShowDay.get(key);
        const epText = epLabelCN(c.season, c.episode);
        if (existing) {
          if (c.season > 0 && epText && !existing.epLabel.includes(epText)) {
            existing.epLabel = existing.epLabel ? `${existing.epLabel} / ${epText}` : epText;
          }
          continue;
        }

        const entry: WeekCalendarEntry = {
          key: `${entrySource}-${c.tmdbId}-${c.season}-${c.episode}-${dayYmd}`,
          source: entrySource,
          tmdbId: c.tmdbId,
          title: c.title,
          poster: c.poster,
          backdropPath: c.backdropPath,
          airIso,
          dayYmd,
          timeLabel: fmtTime12(c.firstAired),
          epLabel: epText,
          episodeTitle: c.episodeTitle,
          inLib,
        };
        byShowDay.set(key, entry);
        out.push(entry);
      }
    }

    // 当季 Bangumi 公开放送表：
    // ① 命中飞牛媒体库的在更番剧 → 无需绑定 Trakt/Bangumi 即可自动上日历（作为媒体库兜底补齐）
    // ② 已绑定 Bangumi 的正在追番剧 → 正常展示
    if (sourceFilter !== "trakt" && bgmDays.length > 0) {
      const subIds = new Set(bgmWatching.map((e) => e.id));
      const subNames = new Set(bgmWatching.map((e) => normTitle(e.name)).filter(Boolean));
      const seenBgmIds = new Set<number>();
      const nowMonday = mondayOf(new Date());
      if (toYmd(nowMonday) === minYmd || sourceFilter === "bgm") {
        for (const dayGroup of bgmDays) {
          const offset = dayGroup.id - 1;
          if (offset < 0 || offset > 6) continue;
          const d = new Date(weekStart);
          d.setDate(d.getDate() + offset);
          const fallbackDayYmd = toYmd(d);
          for (const it of dayGroup.items ?? []) {
            if (seenBgmIds.has(it.id)) continue;
            const title = it.name_cn || it.name;
            const inLib =
              !!resolveLibItem(lib.byTitle, title) ||
              (!!it.name && !!resolveLibItem(lib.byTitle, it.name));
            const isBgmFollowing =
              bgmWatching.length > 0 &&
              (subIds.has(String(it.id)) ||
                libHasTitle(subNames, title) ||
                (!!it.name && libHasTitle(subNames, it.name)));

            if (sourceFilter === "bgm" && !isBgmFollowing) continue;
            if (sourceFilter === "library" && !inLib) continue;
            if (sourceFilter === "all" && !inLib && !isBgmFollowing) continue;

            const air = airMap[String(it.id)];
            // 跨源去重：中译名、日文原名与 AniList 别名共同比对本周已上日历标题
            const bgmCandidates = [title, it.name, ...(air?.titles ?? [])].filter(Boolean);
            if (
              coveredTitlesThisWeek.size > 0 &&
              bgmCandidates.some((cand) => libHasTitle(coveredTitlesThisWeek, cand))
            ) {
              continue;
            }
            const airDateObj = air ? new Date(air.at * 1000) : null;
            const realDayYmd =
              airDateObj && !Number.isNaN(airDateObj.getTime())
                ? toYmd(airDateObj)
                : fallbackDayYmd;
            const dayYmd = realDayYmd >= minYmd && realDayYmd <= maxYmd ? realDayYmd : fallbackDayYmd;
            const airIso = airDateObj ? airDateObj.toISOString() : `${dayYmd}T12:00:00`;
            const timeLabel = airDateObj ? fmtTime12(airIso) : "";
            const epLabel = air && air.ep > 0 ? `第${air.ep}集` : "新番更新";

            seenBgmIds.add(it.id);
            for (const cand of bgmCandidates) {
              const n = normTitle(cand);
              if (n) coveredTitlesThisWeek.add(n);
            }
            out.push({
              key: `bgm-${it.id}-${dayYmd}`,
              source: inLib && !isBgmFollowing ? "library" : "bgm",
              bgmId: it.id,
              title,
              poster: it.coverLarge || it.cover || "",
              airIso,
              dayYmd,
              timeLabel,
              epLabel,
              episodeTitle: "",
              inLib,
              raw: it,
            });
          }
        }
      }
    }

    return out;
  }, [weekStart, sourceFilter, traktItems, bgmDays, bgmWatching, airMap, lib.byTitle]);

  // 已经在当前周日历里呈现的剧集不再重复展示，同时严格过滤已完结老剧
  const pendingWatchlist = useMemo(() => {
    const todayYmd = toYmd(new Date());
    const shownTmdbIds = new Set(weekEntries.map((e) => e.tmdbId).filter((id): id is number => !!id && id > 0));
    const shownTitles = new Set(weekEntries.map((e) => normTitle(e.title)).filter(Boolean));
    return watchlist.filter((w) => {
      if (!isOngoingTrackItem(w, todayYmd)) return false;
      if (w.tmdbId > 0 && shownTmdbIds.has(w.tmdbId)) return false;
      const n = normTitle(w.title);
      if (n && libHasTitle(shownTitles, w.title)) return false;
      return true;
    });
  }, [watchlist, weekEntries]);

  const openCalendarEntry = (entry: WeekCalendarEntry) => {
    const hit = resolveLibItem(lib.byTitle, entry.title);
    if (hit) {
      onOpenLib(hit);
      return;
    }
    if (entry.source === "bgm" && entry.raw) {
      onOpenBgm(entry.raw as BgmCalendarItem);
      return;
    }
    if (entry.tmdbId) {
      onOpenDetail(
        {
          tmdbId: entry.tmdbId,
          title: entry.title,
          originalTitle: "",
          year: "",
          date: entry.dayYmd,
          state: "airing",
          rating: 0,
          votes: 0,
          popularity: 0,
          poster: entry.poster,
          backdropPath: entry.backdropPath || "",
          genres: [],
          overview: "",
        },
        "tv",
      );
    }
  };

  const shiftWeek = (deltaWeeks: number) => {
    setWeekStart((prev) => {
      const next = new Date(prev);
      next.setDate(next.getDate() + deltaWeeks * 7);
      return next;
    });
  };

  const removeWatchlist = async (mediaType: "tv" | "movie", tmdbId: number) => {
    setWatchlist((prev) => prev.filter((w) => !(w.mediaType === mediaType && w.tmdbId === tmdbId)));
    invalidatePersistPrefix(TRACK_PREFIX);
    try {
      await toggleTraktWatch(mediaType, tmdbId, false);
      await loadWeek(weekStartStr, true);
    } catch (e) {
      setErr(String(e));
    }
  };

  const { monthLabel, year } = formatWeekHeader(weekStart);

  return (
    <div className="dhub-scroll pdisc-scroll">
      <div className="pdisc-flow tcal-page">
        {/* 主区 + 右侧迷你月历双栏（对齐 Trakt Web 日历） */}
        <div className="tcal-layout">
          <div className="tcal-main">
            <header className="tcal-head">
              <div className="tcal-head-l">
                <h2 className="tcal-month">
                  {monthLabel} <span>{year}</span>
                </h2>
                <span className="tcal-count">本周 {weekEntries.length} 个项目</span>
              </div>

              <div className="tcal-head-r">
                {!status?.connected && (
                  <button
                    type="button"
                    className="pl-solid pl-h-sm"
                    onClick={() => setConnectOpen(true)}
                  >
                    <IcoLink size={13} />
                    连接 Trakt
                  </button>
                )}

                <div className="tcal-week-nav">
                  <button
                    type="button"
                    className="tcal-mini-btn"
                    onClick={() => shiftWeek(-1)}
                    aria-label="上一周"
                  >
                    <IcoLeft size={14} />
                  </button>
                  <button
                    type="button"
                    className="tcal-today-btn"
                    onClick={() => setWeekStart(mondayOf(new Date()))}
                  >
                    本周
                  </button>
                  <button
                    type="button"
                    className="tcal-mini-btn"
                    onClick={() => shiftWeek(1)}
                    aria-label="下一周"
                  >
                    <IcoRight size={14} />
                  </button>
                </div>

                <div className="tcal-view-sw" role="group" aria-label="日历视图">
                  <button
                    type="button"
                    className={viewMode === "week" ? "on" : ""}
                    onClick={() => setViewMode("week")}
                    title="周网格"
                  >
                    <IcoGrid size={14} />
                  </button>
                  <button
                    type="button"
                    className={viewMode === "list" ? "on" : ""}
                    onClick={() => setViewMode("list")}
                    title="列表"
                  >
                    <IcoList size={14} />
                  </button>
                </div>
              </div>
            </header>

            {err && <div className="set-warn cv2-warn">{err}</div>}

            {!status?.connected && sourceFilter === "trakt" ? (
              <div className="dhub-empty tcal-need-trakt">
                <IcoCal size={18} />
                <span>连接 Trakt 账号后即可查看你的个人追剧周日历</span>
                <button type="button" className="pl-solid pl-h-sm" onClick={() => setConnectOpen(true)}>
                  立即连接
                </button>
              </div>
            ) : (
              <TraktWeekCalendar
                weekStart={weekStart}
                items={weekEntries}
                loading={busy}
                viewMode={viewMode}
                onOpenEntry={openCalendarEntry}
              />
            )}
          </div>

          <aside className="tcal-side">
            <MiniMonthCalendar
              weekStart={weekStart}
              onPickDate={(d) => setWeekStart(mondayOf(d))}
              onJumpToday={() => setWeekStart(mondayOf(new Date()))}
              sourceFilter={sourceFilter}
              onSourceChange={setSourceFilter}
              refreshBusy={busy}
              onRefresh={() => {
                invalidatePersistPrefix(TRACK_PREFIX);
                void Promise.all([loadBase(true), loadWeek(weekStartStr, true)]);
              }}
            />
            <PlatformSyncPanel
              traktStatus={status}
              traktStats={traktStats}
              bgmAcct={bgmAcct}
              bgmStats={bgmStats}
              onOpenTraktConnect={() => setConnectOpen(true)}
              onTraktChanged={(next) => {
                invalidatePersistPrefix(TRACK_PREFIX);
                setStatus(next);
                if (!next.connected) {
                  setTraktStats(null);
                }
                void loadBase(true);
                void loadWeek(weekStartStr, true);
              }}
              onBgmChanged={(next) => {
                invalidatePersistPrefix(TRACK_PREFIX);
                setBgmAcct(next);
                void loadBase(true);
              }}
              onAfterSync={async () => {
                invalidatePersistPrefix(TRACK_PREFIX);
                await Promise.all([loadBase(true), loadWeek(weekStartStr, true)]);
              }}
            />
          </aside>
        </div>

        {/* 本周未上历的追踪剧集（已有更新的数据直接呈现在上方周历中，不重复占位） */}
        {pendingWatchlist.length > 0 && (
          <section className="pdisc-mod">
            <div className="pdisc-head">
              <h3 className="pdisc-title">追踪中（本周暂无更新）</h3>
              <span className="dhub-sec-cnt">{pendingWatchlist.length} 部</span>
              <span className="pdisc-head-sp" />
              <div className="pdisc-arrows">
                <button
                  type="button"
                  className="pdisc-arrow"
                  onClick={() => {
                    const el = wlShelfRef.current;
                    if (!el) return;
                    el.scrollBy({ left: -Math.max(320, Math.round(el.clientWidth * 0.78)), behavior: "smooth" });
                  }}
                  aria-label="向左滚动"
                >
                  <IcoLeft size={16} />
                </button>
                <button
                  type="button"
                  className="pdisc-arrow"
                  onClick={() => {
                    const el = wlShelfRef.current;
                    if (!el) return;
                    el.scrollBy({ left: Math.max(320, Math.round(el.clientWidth * 0.78)), behavior: "smooth" });
                  }}
                  aria-label="向右滚动"
                >
                  <IcoRight size={16} />
                </button>
              </div>
            </div>
            <div ref={wlShelfRef} className="pdisc-shelf is-swap">
              {pendingWatchlist.map((w, i) => {
                const poster = tmdbImg(w.poster, "w500");
                const hit = resolveLibItem(lib.byTitle, w.title);
                const jumpDate = w.nextAirDate || w.lastAirDate || w.releaseDate || "";
                const jumpLabel = w.nextAirDate
                  ? `下集 ${w.nextAirDate}`
                  : w.lastAirDate
                    ? `最近更新 ${w.lastAirDate}`
                    : w.releaseDate && w.mediaType === "movie"
                      ? `上映 ${w.releaseDate}`
                      : w.year
                        ? `${w.year} 年`
                        : w.mediaType === "movie"
                          ? "电影"
                          : "剧集";
                return (
                  <div
                    key={`${w.mediaType}-${w.tmdbId}`}
                    className="pdisc-pc ptrack-wl-card"
                    style={{ ["--i" as string]: i }}
                    role="button"
                    tabIndex={0}
                    onClick={() => {
                      if (hit) {
                        onOpenLib(hit);
                        return;
                      }
                      onOpenDetail(
                        {
                          tmdbId: w.tmdbId,
                          title: w.title,
                          originalTitle: "",
                          year: w.year,
                          date: "",
                          state: "airing",
                          rating: 0,
                          votes: 0,
                          popularity: 0,
                          poster: w.poster,
                          backdropPath: w.backdropPath || "",
                          genres: [],
                          overview: "",
                        },
                        w.mediaType,
                      );
                    }}
                    onKeyDown={(e) => {
                      if (e.key === "Enter" || e.key === " ") {
                        e.preventDefault();
                        (e.currentTarget as HTMLElement).click();
                      }
                    }}
                  >
                    <div className="pdisc-pc-art">
                      {poster ? (
                        <img src={poster} alt="" loading="lazy" draggable={false} />
                      ) : (
                        <span className="pdisc-ph"><IcoFilm size={22} /></span>
                      )}
                      {(hit || w.fromLibrary) && <span className="pdisc-lib-tag">已在库</span>}
                      {(!w.fromLibrary || (w.traktId && w.traktId > 0)) && (
                        <button
                          type="button"
                          className="ptrack-dismiss"
                          title="移出追剧清单"
                          aria-label="移出追剧清单"
                          onClick={(e) => {
                            e.stopPropagation();
                            void removeWatchlist(w.mediaType, w.tmdbId);
                          }}
                        >
                          <IcoX size={13} />
                        </button>
                      )}
                    </div>
                    <div className="pdisc-mini-info">
                      <div className="pdisc-mini-title">{w.title}</div>
                      {jumpDate ? (
                        <button
                          type="button"
                          className="tcal-jump-meta"
                          title="点击跳转到该更新所在周日历"
                          onClick={(e) => {
                            e.stopPropagation();
                            const dt = new Date(`${jumpDate.slice(0, 10)}T00:00:00`);
                            if (!Number.isNaN(dt.getTime())) setWeekStart(mondayOf(dt));
                          }}
                        >
                          {jumpLabel}
                        </button>
                      ) : (
                        <div className="pdisc-mini-meta">{jumpLabel}</div>
                      )}
                    </div>
                  </div>
                );
              })}
            </div>
          </section>
        )}
      </div>

      {connectOpen && (
        <TraktConnectModal
          status={status}
          onStatusChanged={setStatus}
          onConnected={(next) => {
            setStatus(next);
            void loadBase(true);
          }}
          onClose={() => setConnectOpen(false)}
        />
      )}
    </div>
  );
}
