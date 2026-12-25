/* Polaris 发现页主流程容器：
   整合顶部播报横幅 + Apple TV 式数字排行书架 + Bangumi 横向新番书架
   + 环境光地区精选卡 + 平台/片厂精选 + Trakt 实时风向标双栏榜。
   全部条目标注「已在库」并直通可播详情页，支持一键加入 Trakt 追剧模式。 */
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  POLARIS_AMBIENT_TABS,
  POLARIS_BRAND_TABS,
  POLARIS_MARQUEE_SHELF,
  POLARIS_RANK_TABS,
  fetchPolarisShelf,
  type PolarisShelfDef,
} from "../../../lib/polarisDiscover";
import { isMediaWatched, type BlindBoxTrendingCandidate } from "../../../lib/blindBoxDraw";
import { invalidatePersistPrefix, readPersist, writePersist } from "../../../lib/discoverCache";
import { fetchTraktDiscover, fetchTraktStatus, toggleTraktWatch } from "../../../lib/trakt";
import { loadWatchedOverrides } from "../../../lib/watched";
import { libHasTitle, resolveLibItem, useLibIndex } from "../../../hooks/useLibIndex";
import { useRefresh } from "../../../hooks/useRefresh";
import type { BgmCalendarItem, MediaItem, TmdbDiscoverItem } from "../../../types";
import { BlindBoxPackModal } from "../blindbox/BlindBoxPackModal";
import { BlindBoxPackTile } from "../blindbox/BlindBoxPackTile";
import { PACK_THEMES, type PackTheme } from "../blindbox/packThemes";
import { PolarisAmbientShelf } from "./PolarisAmbientShelf";
import { PolarisBgmShelf } from "./PolarisBgmShelf";
import { PolarisMarqueeBanner } from "./PolarisMarqueeBanner";
import { PolarisRankShelf } from "./PolarisRankShelf";
import { PolarisTraktCharts } from "./PolarisTraktCharts";

const RANK_KEY = "anibox.polaris.rank";
const AMB_KEY = "anibox.polaris.amb";
const BRAND_KEY = "anibox.polaris.brand";

function readPref(storageKey: string, valid: string[], def: string): string {
  try {
    const v = localStorage.getItem(storageKey);
    if (v && valid.includes(v)) return v;
  } catch {
    /* ignore */
  }
  return def;
}

export function PolarisDiscoverFlow({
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
  const [libNonce, setLibNonce] = useState(0);
  const lib = useLibIndex(active, libNonce);

  const [rankKey, setRankKey] = useState(() =>
    readPref(RANK_KEY, POLARIS_RANK_TABS.map((t) => t.key), POLARIS_RANK_TABS[0].key),
  );
  const [ambKey, setAmbKey] = useState(() =>
    readPref(AMB_KEY, POLARIS_AMBIENT_TABS.map((t) => t.key), POLARIS_AMBIENT_TABS[0].key),
  );
  const [brandKey, setBrandKey] = useState(() =>
    readPref(BRAND_KEY, POLARIS_BRAND_TABS.map((t) => t.key), POLARIS_BRAND_TABS[0].key),
  );

  const [marqueeItems, setMarqueeItems] = useState<TmdbDiscoverItem[]>(
    () => readPersist<TmdbDiscoverItem[]>("disc.marquee").data ?? [],
  );
  const [shelves, setShelves] = useState<Record<string, TmdbDiscoverItem[]>>(() => {
    const init: Record<string, TmdbDiscoverItem[]> = {};
    for (const def of [...POLARIS_RANK_TABS, ...POLARIS_AMBIENT_TABS, ...POLARIS_BRAND_TABS]) {
      const snap = readPersist<TmdbDiscoverItem[]>(`disc.shelf.${def.key}`);
      if (snap.data && snap.data.length > 0) init[def.key] = snap.data;
    }
    return init;
  });
  const [loadingMap, setLoadingMap] = useState<Record<string, boolean>>({});
  const [traktShows, setTraktShows] = useState<TmdbDiscoverItem[]>(
    () => readPersist<TmdbDiscoverItem[]>("disc.trakt.tv").data ?? [],
  );
  const [traktMovies, setTraktMovies] = useState<TmdbDiscoverItem[]>(
    () => readPersist<TmdbDiscoverItem[]>("disc.trakt.movie").data ?? [],
  );
  const [traktBusy, setTraktBusy] = useState(false);
  const [traktConnected, setTraktConnected] = useState(false);
  const [followedIds, setFollowedIds] = useState<Set<number>>(() => new Set());
  const [toast, setToast] = useState("");
  const [packOpen, setPackOpen] = useState(false);
  const [packTheme, setPackTheme] = useState<PackTheme>(() => PACK_THEMES[0]);
  const [watchedOverrides, setWatchedOverrides] = useState<Set<string>>(() => new Set());

  useEffect(() => {
    if (!active) return;
    let alive = true;
    loadWatchedOverrides().then((s) => {
      if (alive) setWatchedOverrides(new Set(s));
    });
    return () => {
      alive = false;
    };
  }, [active, libNonce]);

  const libItems = useMemo(() => {
    const uniq = new Map<string, MediaItem>();
    for (const it of lib.byTitle.values()) {
      if (it?.guid && !uniq.has(it.guid)) uniq.set(it.guid, it);
    }
    return [...uniq.values()];
  }, [lib.byTitle]);

  const unwatchedCount = useMemo(
    () => libItems.filter((it) => !isMediaWatched(it, watchedOverrides)).length,
    [libItems, watchedOverrides],
  );

  // 收集发现页热门榜单中「不在库」的剧集与电影，供盲盒抽取（优先剧集）
  const trendingNotInLib = useMemo(() => {
    const map = new Map<string, BlindBoxTrendingCandidate>();
    const add = (list: TmdbDiscoverItem[] | undefined, mediaType: "tv" | "movie") => {
      if (!Array.isArray(list)) return;
      for (const it of list) {
        if (!it?.tmdbId || !it?.title) continue;
        if (
          (lib.state === "ok" || lib.state === "partial") &&
          (libHasTitle(lib.titles, it.title) ||
            (!!it.originalTitle && libHasTitle(lib.titles, it.originalTitle)))
        ) {
          continue;
        }
        const key = `${mediaType}:${it.tmdbId}`;
        if (!map.has(key)) map.set(key, { item: it, mediaType });
      }
    };

    // 优先收集剧集榜单
    add(marqueeItems, "tv");
    add(traktShows, "tv");
    for (const def of [...POLARIS_RANK_TABS, ...POLARIS_AMBIENT_TABS, ...POLARIS_BRAND_TABS]) {
      if (def.mediaType === "tv") add(shelves[def.key], "tv");
    }
    // 其次补充电影榜单
    add(traktMovies, "movie");
    for (const def of [...POLARIS_RANK_TABS, ...POLARIS_AMBIENT_TABS, ...POLARIS_BRAND_TABS]) {
      if (def.mediaType === "movie") add(shelves[def.key], "movie");
    }
    return [...map.values()];
  }, [lib.state, lib.titles, marqueeItems, shelves, traktShows, traktMovies]);

  const { tick: refreshTick, reportBusy } = useRefresh();
  const lastTickRef = useRef(refreshTick);
  const attemptedShelvesRef = useRef<Set<string>>(new Set());
  const toastTimerRef = useRef<number | null>(null);
  const showToast = useCallback((msg: string, ms = 2400) => {
    setToast(msg);
    if (toastTimerRef.current !== null) window.clearTimeout(toastTimerRef.current);
    toastTimerRef.current = window.setTimeout(() => {
      toastTimerRef.current = null;
      setToast("");
    }, ms);
  }, []);
  useEffect(
    () => () => {
      if (toastTimerRef.current !== null) {
        window.clearTimeout(toastTimerRef.current);
        toastTimerRef.current = null;
      }
    },
    [],
  );

  const loadShelf = useCallback(async (def: PolarisShelfDef, force = false) => {
    attemptedShelvesRef.current.add(def.key);
    const cacheKey = `disc.shelf.${def.key}`;
    if (!force) {
      const snap = readPersist<TmdbDiscoverItem[]>(cacheKey);
      if (snap.fresh && snap.data && snap.data.length > 0) {
        setShelves((p) => (p[def.key] ? p : { ...p, [def.key]: snap.data! }));
        return;
      }
    }
    setLoadingMap((p) => ({ ...p, [def.key]: true }));
    try {
      const res = await fetchPolarisShelf(def, force);
      if (Array.isArray(res?.items) && res.items.length > 0) {
        writePersist(cacheKey, res.items);
        setShelves((p) => ({ ...p, [def.key]: res.items! }));
      }
    } catch {
      /* 单块失败不影响全局 */
    } finally {
      setLoadingMap((p) => ({ ...p, [def.key]: false }));
    }
  }, []);

  const loadAll = useCallback(
    async (force = false) => {
      const rankDef = POLARIS_RANK_TABS.find((t) => t.key === rankKey) ?? POLARIS_RANK_TABS[0];
      const ambDef = POLARIS_AMBIENT_TABS.find((t) => t.key === ambKey) ?? POLARIS_AMBIENT_TABS[0];
      const brandDef = POLARIS_BRAND_TABS.find((t) => t.key === brandKey) ?? POLARIS_BRAND_TABS[0];

      const mqSnap = readPersist<TmdbDiscoverItem[]>("disc.marquee");
      const tvSnap = readPersist<TmdbDiscoverItem[]>("disc.trakt.tv");
      const mvSnap = readPersist<TmdbDiscoverItem[]>("disc.trakt.movie");

      const tasks: Promise<unknown>[] = [
        loadShelf(rankDef, force),
        loadShelf(ambDef, force),
        loadShelf(brandDef, force),
        fetchTraktStatus()
          .then((st) => setTraktConnected(!!st?.connected))
          .catch(() => {}),
      ];

      if (force || !mqSnap.fresh || !mqSnap.data?.length) {
        tasks.push(
          fetchPolarisShelf(POLARIS_MARQUEE_SHELF, force)
            .then((r) => {
              if (Array.isArray(r?.items) && r.items.length > 0) {
                writePersist("disc.marquee", r.items);
                setMarqueeItems(r.items);
              }
            })
            .catch(() => {}),
        );
      }

      const needTraktFetch = force || !tvSnap.fresh || !tvSnap.data?.length || !mvSnap.fresh || !mvSnap.data?.length;
      if (needTraktFetch) {
        setTraktBusy(true);
        if (force || !tvSnap.fresh || !tvSnap.data?.length) {
          tasks.push(
            fetchTraktDiscover({ mediaType: "tv", mode: "trending", page: 1, force })
              .then((r) => {
                if (Array.isArray(r?.items) && r.items.length > 0) {
                  writePersist("disc.trakt.tv", r.items);
                  setTraktShows(r.items);
                }
              })
              .catch(() => {}),
          );
        }
        if (force || !mvSnap.fresh || !mvSnap.data?.length) {
          tasks.push(
            fetchTraktDiscover({ mediaType: "movie", mode: "trending", page: 1, force })
              .then((r) => {
                if (Array.isArray(r?.items) && r.items.length > 0) {
                  writePersist("disc.trakt.movie", r.items);
                  setTraktMovies(r.items);
                }
              })
              .catch(() => {}),
          );
        }
      }

      await Promise.all(tasks);
      if (needTraktFetch) setTraktBusy(false);
    },
    [rankKey, ambKey, brandKey, loadShelf],
  );

  // 首次激活拉全套
  const initedRef = useRef(false);
  useEffect(() => {
    if (!active || initedRef.current) return;
    initedRef.current = true;
    void loadAll(false);
  }, [active, loadAll]);

  // 顶栏刷新
  useEffect(() => {
    if (!active || refreshTick === lastTickRef.current) return;
    lastTickRef.current = refreshTick;
    attemptedShelvesRef.current.clear();
    reportBusy("polaris-discover", true);
    setLibNonce((n) => n + 1);
    void loadAll(true).finally(() => reportBusy("polaris-discover", false));
  }, [active, refreshTick, loadAll, reportBusy]);

  // 分段切换时若该段未加载且未尝试过则触发加载（不依赖 shelves，防止单个榜单失败后因其他榜单更新反复重试）
  useEffect(() => {
    if (!active || !initedRef.current) return;
    const def = POLARIS_RANK_TABS.find((t) => t.key === rankKey);
    if (def && !attemptedShelvesRef.current.has(def.key)) void loadShelf(def, false);
  }, [active, rankKey, loadShelf]);

  useEffect(() => {
    if (!active || !initedRef.current) return;
    const def = POLARIS_AMBIENT_TABS.find((t) => t.key === ambKey);
    if (def && !attemptedShelvesRef.current.has(def.key)) void loadShelf(def, false);
  }, [active, ambKey, loadShelf]);

  useEffect(() => {
    if (!active || !initedRef.current) return;
    const def = POLARIS_BRAND_TABS.find((t) => t.key === brandKey);
    if (def && !attemptedShelvesRef.current.has(def.key)) void loadShelf(def, false);
  }, [active, brandKey, loadShelf]);

  const isItemInLib = useCallback(
    (it: TmdbDiscoverItem) => {
      if (lib.state !== "ok" && lib.state !== "partial") return false;
      return (
        libHasTitle(lib.titles, it.title) ||
        (!!it.originalTitle && libHasTitle(lib.titles, it.originalTitle))
      );
    },
    [lib],
  );

  const openItem = useCallback(
    (it: TmdbDiscoverItem, mt: "tv" | "movie") => {
      const hit =
        resolveLibItem(lib.byTitle, it.title) ||
        (it.originalTitle ? resolveLibItem(lib.byTitle, it.originalTitle) : null);
      if (hit) onOpenLib(hit);
      else onOpenDetail(it, mt);
    },
    [lib.byTitle, onOpenDetail, onOpenLib],
  );

  const handleFollow = useCallback(async (it: TmdbDiscoverItem) => {
    const next = !followedIds.has(it.tmdbId);
    try {
      await toggleTraktWatch("tv", it.tmdbId, next);
      invalidatePersistPrefix("track.");
      window.dispatchEvent(new Event("anibox-trakt-calendar-changed"));
      setFollowedIds((prev) => {
        const s = new Set(prev);
        if (next) s.add(it.tmdbId);
        else s.delete(it.tmdbId);
        return s;
      });
      showToast(next ? `已将「${it.title}」加入追剧` : `已取消追剧「${it.title}」`, 2400);
    } catch (e) {
      showToast(String(e), 2800);
    }
  }, [followedIds, showToast]);

  const activeRankDef = POLARIS_RANK_TABS.find((t) => t.key === rankKey) ?? POLARIS_RANK_TABS[0];
  const activeAmbDef = POLARIS_AMBIENT_TABS.find((t) => t.key === ambKey) ?? POLARIS_AMBIENT_TABS[0];
  const activeBrandDef = POLARIS_BRAND_TABS.find((t) => t.key === brandKey) ?? POLARIS_BRAND_TABS[0];

  return (
    <div className="pdisc-flow">
      {toast && <div className="pdisc-toast">{toast}</div>}

      <div className="pdisc-hero-row">
        <PolarisMarqueeBanner
          active={active}
          items={marqueeItems}
          libChecker={isItemInLib}
          followedIds={followedIds}
          onOpen={(it) => openItem(it, "tv")}
          onFollow={traktConnected ? handleFollow : undefined}
        />

        <BlindBoxPackTile
          active={active}
          theme={packTheme}
          unwatchedCount={unwatchedCount}
          totalCount={libItems.length}
          loading={lib.state === "loading"}
          onOpen={() => {
            if (lib.state === "none") setLibNonce((n) => n + 1);
            setPackOpen(true);
          }}
        />
      </div>

      <BlindBoxPackModal
        open={packOpen}
        items={libItems}
        trendingItems={trendingNotInLib}
        libLoading={lib.state === "loading"}
        watchedOverrides={watchedOverrides}
        initialTheme={packTheme}
        onClose={() => setPackOpen(false)}
        onOpenLib={onOpenLib}
        onOpenDetail={onOpenDetail}
        onThemeChange={setPackTheme}
      />

      <PolarisRankShelf
        title="热门排行"
        tabs={POLARIS_RANK_TABS.map((t) => ({ key: t.key, label: t.label }))}
        activeTab={rankKey}
        onTabChange={(k) => {
          setRankKey(k);
          try { localStorage.setItem(RANK_KEY, k); } catch { /* ignore */ }
        }}
        items={shelves[activeRankDef.key] ?? []}
        loading={!!loadingMap[activeRankDef.key]}
        swapKey={activeRankDef.key}
        libChecker={isItemInLib}
        onRefresh={() => void loadShelf(activeRankDef, true)}
        onOpen={(it) => openItem(it, activeRankDef.mediaType)}
      />

      <PolarisBgmShelf
        active={active}
        lib={lib}
        onOpenBgm={onOpenBgm}
        onOpenLib={onOpenLib}
      />

      <PolarisAmbientShelf
        title="地区与高分精选"
        tabs={POLARIS_AMBIENT_TABS.map((t) => ({ key: t.key, label: t.label }))}
        activeTab={ambKey}
        onTabChange={(k) => {
          setAmbKey(k);
          try { localStorage.setItem(AMB_KEY, k); } catch { /* ignore */ }
        }}
        items={shelves[activeAmbDef.key] ?? []}
        loading={!!loadingMap[activeAmbDef.key]}
        swapKey={activeAmbDef.key}
        libChecker={isItemInLib}
        onRefresh={() => void loadShelf(activeAmbDef, true)}
        onOpen={(it) => openItem(it, activeAmbDef.mediaType)}
      />

      <PolarisAmbientShelf
        title="流媒体平台与片厂"
        tabs={POLARIS_BRAND_TABS.map((t) => ({ key: t.key, label: t.label }))}
        activeTab={brandKey}
        onTabChange={(k) => {
          setBrandKey(k);
          try { localStorage.setItem(BRAND_KEY, k); } catch { /* ignore */ }
        }}
        items={shelves[activeBrandDef.key] ?? []}
        loading={!!loadingMap[activeBrandDef.key]}
        swapKey={activeBrandDef.key}
        libChecker={isItemInLib}
        onRefresh={() => void loadShelf(activeBrandDef, true)}
        onOpen={(it) => openItem(it, activeBrandDef.mediaType)}
      />

      <PolarisTraktCharts
        shows={traktShows}
        movies={traktMovies}
        loading={traktBusy}
        libChecker={isItemInLib}
        onOpenShow={(it) => openItem(it, "tv")}
        onOpenMovie={(it) => openItem(it, "movie")}
      />
    </div>
  );
}
