/* [lc-2078] 发现页短剧栏（主协调器）—— 数据来自 guoapp「红果鉴」Go 核心（duanju_core.dll）。
   类型/纯函数、列表视图与详情浮层已拆至 duanjuPane/{duanjuPaneShared,DuanjuDramaGrid,DuanjuDetailModal}。 */

import { useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { Star as IcoStar, TrendingUp as IcoRank } from "@/components/icons";
import { adultSourcesEnabled, isAdultSource, onAdultSourcesChange } from "../../lib/adultSources";
import { DuanjuLoading } from "./DuanjuLoading";
import { DState } from "./shared";
import { DuanjuDetailModal } from "./duanjuPane/DuanjuDetailModal";
import {
  DuanjuCatalogGrid,
  DuanjuFavoritesView,
  DuanjuRankingView,
} from "./duanjuPane/DuanjuDramaGrid";
import {
  EP_GROUP,
  EXCLUDED_DUANJU_IDS,
  FALLBACK_SOURCES,
  FAV_KEY,
  HEALTH_TTL,
  isHidden,
  PAGE_SIZE,
  readFavs,
  readHealth,
  readSrcCache,
  sortItems,
  SORTS,
  SRC_CACHE_KEY,
  writeHealth,
  type CatalogResp,
  type DetailResp,
  type DjBoard,
  type DjHistory,
  type DjRankItem,
  type DjSource,
  type DuanjuChapter,
  type DuanjuDrama,
  type FavDrama,
  type SortMode,
  type SrcHealth,
} from "./duanjuPane/duanjuPaneShared";

export function DuanjuPane() {
  const [source, setSource] = useState("hongguo");
  const [sources, setSources] = useState<DjSource[] | null>(readSrcCache);
  const [health, setHealth] = useState<SrcHealth>(readHealth);
  const lastPlay = useRef<{ idx: number; chapter: DuanjuChapter; name: string } | null>(null);
  const userBusyRef = useRef(false);
  const lastDetailRef = useRef<DuanjuDrama | null>(null);
  const [favs, setFavs] = useState<FavDrama[]>(readFavs);
  const [favOpen, setFavOpen] = useState(false);
  const [sort, setSort] = useState<SortMode>("default");
  const [adultOn, setAdultOn] = useState(adultSourcesEnabled);

  useEffect(() => onAdultSourcesChange(() => setAdultOn(adultSourcesEnabled())), []);
  useEffect(() => {
    const onChanged = () => {
      setHealth(readHealth());
      setAdultOn(adultSourcesEnabled());
    };
    window.addEventListener("anibox:duanju-changed", onChanged);
    return () => window.removeEventListener("anibox:duanju-changed", onChanged);
  }, []);

  useEffect(() => {
    if (!adultOn && isAdultSource(source)) setSource("hongguo");
  }, [adultOn, source]);

  useEffect(() => {
    if (!adultOn) return;
    const list = (sources || []).filter((x) => x.available !== false);
    if (list.length) void probeSources(list);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [adultOn]);

  const [cats, setCats] = useState<{ id: string; name: string }[]>([]);
  const [cat, setCat] = useState("");
  const [query, setQuery] = useState("");
  const [term, setTerm] = useState("");
  const [items, setItems] = useState<DuanjuDrama[]>([]);
  const [page, setPage] = useState(1);
  const [hasMore, setHasMore] = useState(false);
  const [busy, setBusy] = useState(false);
  const [moreBusy, setMoreBusy] = useState(false);
  const [boot, setBoot] = useState<{ on: boolean; pct: number; label: string }>({
    on: true,
    pct: 15,
    label: "正在连接短剧核心…",
  });
  const bootTo = (pct: number, label: string) => setBoot({ on: true, pct, label });
  const bootDone = () => setBoot((b) => (b.on ? { ...b, on: false } : b));
  const [visibleCount, setVisibleCount] = useState(PAGE_SIZE);
  const sentinelRef = useRef<HTMLDivElement | null>(null);
  const [err, setErr] = useState("");
  const [nonce, setNonce] = useState(0);

  // 详情浮层
  const [detail, setDetail] = useState<DetailResp | null>(null);
  const [dBusy, setDBusy] = useState(false);
  const [dErr, setDErr] = useState("");
  const [epGroup, setEpGroup] = useState(0);
  const [playingIdx, setPlayingIdx] = useState(-1);
  const [hist, setHist] = useState<DjHistory | null>(null);
  const [playErr, setPlayErr] = useState("");

  // 榜单
  const [rankBoards, setRankBoards] = useState<DjBoard[] | null>(null);
  const [rankBoard, setRankBoard] = useState("");
  const [rankItems, setRankItems] = useState<DjRankItem[]>([]);
  const [rankPage, setRankPage] = useState(1);
  const [rankHasMore, setRankHasMore] = useState(false);
  const [rankUpdated, setRankUpdated] = useState("");
  const [rankBusy, setRankBusy] = useState(false);
  const [rankErr, setRankErr] = useState("");

  async function probeSources(list: DjSource[]) {
    const h = { ...readHealth() };
    const now = Date.now();
    const todo = list
      .filter(
        (s) =>
          (adultSourcesEnabled() || !isAdultSource(s.id)) &&
          s.available !== false &&
          !(h[s.id] && now - h[s.id].at < HEALTH_TTL),
      )
      .sort((a, b) => Number(b.id === source) - Number(a.id === source));
    if (!todo.length) {
      setHealth(h);
      return;
    }
    const queue = [...todo];
    const worker = async () => {
      for (;;) {
        while (userBusyRef.current) await new Promise((r) => window.setTimeout(r, 400));
        const s = queue.shift();
        if (!s) return;
        try {
          await invoke("duanju_catalog", { source: s.id, category: "", page: 1, query: "" });
          h[s.id] = { fail: 0, at: Date.now() };
        } catch {
          h[s.id] = { fail: (h[s.id]?.fail || 0) + 1, at: Date.now() };
        }
        writeHealth(h);
        setHealth({ ...h });
      }
    };
    await Promise.all(Array.from({ length: Math.min(1, todo.length) }, worker));
  }

  useEffect(() => {
    let alive = true;
    invoke<{ sources?: DjSource[] | null }>("duanju_init")
      .then((d) => {
        if (!alive) return;
        const list = Array.isArray(d?.sources)
          ? d.sources!.filter(
              (s) =>
                s &&
                typeof s.id === "string" &&
                typeof s.name === "string" &&
                !EXCLUDED_DUANJU_IDS.has(s.id),
            )
          : null;
        if (list && list.length) {
          setSources(list);
          try {
            localStorage.setItem(SRC_CACHE_KEY, JSON.stringify(list));
          } catch {
            /* ignore */
          }
          void probeSources(list);
        } else if (!readSrcCache()) {
          setSources(FALLBACK_SOURCES);
        }
      })
      .catch(() => {
        if (!readSrcCache()) setSources(FALLBACK_SOURCES);
      });
    return () => {
      alive = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    let alive = true;
    setCats([]);
    setCat("");
    invoke<{ items?: { id: string; name: string }[] } | { id: string; name: string }[]>(
      "duanju_categories",
      { source },
    )
      .then((d) => {
        if (!alive) return;
        const list = Array.isArray(d) ? d : d?.items;
        if (Array.isArray(list)) setCats(list);
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, [source]);

  useEffect(() => {
    let alive = true;
    invoke<{ items?: DjBoard[] }>("duanju_ranking_boards")
      .then((d) => {
        if (!alive) return;
        const list = Array.isArray(d?.items) ? d.items : [];
        setRankBoards(list.filter((b) => b && typeof b.id === "string"));
      })
      .catch(() => {
        if (alive) setRankBoards([]);
      });
    return () => {
      alive = false;
    };
  }, []);

  async function loadRanking(id: string, more = false) {
    const nextPage = more ? rankPage + 1 : 1;
    setRankBusy(true);
    if (!more) {
      setRankErr("");
      setRankItems([]);
      setRankUpdated("");
    }
    try {
      const d = await invoke<{
        items?: DjRankItem[];
        page?: number;
        hasMore?: boolean;
        updatedText?: string;
        warning?: string;
      }>("duanju_rankings", { board: id, page: nextPage, force: false });
      const fresh = Array.isArray(d?.items) ? d.items : [];
      setRankItems((prev) => {
        if (!more) return fresh;
        const seen = new Set(prev.map((x) => x.drama?.id));
        return [...prev, ...fresh.filter((x) => !seen.has(x.drama?.id))];
      });
      setRankPage(d?.page || nextPage);
      setRankHasMore(d?.hasMore === true);
      if (d?.updatedText) setRankUpdated(d.updatedText);
    } catch (e) {
      setRankErr(String(e));
    } finally {
      setRankBusy(false);
    }
  }

  function openBoard(id: string) {
    if (rankBoard === id) {
      setRankBoard("");
      return;
    }
    setRankBoard(id);
    setFavOpen(false);
    setTerm("");
    setQuery("");
    setRankPage(1);
    void loadRanking(id);
  }

  useEffect(() => {
    if (!boot.on) return;
    const id = window.setInterval(() => {
      setBoot((b) => (b.on && b.pct < 88 ? { ...b, pct: Math.min(88, b.pct + 1) } : b));
    }, 700);
    return () => window.clearInterval(id);
  }, [boot.on]);

  useEffect(() => {
    if (!source) return;
    let alive = true;
    setErr("");
    setItems([]);
    setPage(1);
    setHasMore(false);
    setVisibleCount(PAGE_SIZE);
    bootTo(30, "正在读取目录…");
    const netTimeout = () => {
      if (!alive) return 0;
      return window.setTimeout(() => {
        if (!alive) return;
        setErr("目录加载超时，该站源可能暂时不可用");
        setBusy(false);
        bootDone();
      }, 20000);
    };
    const onNetError = (e: unknown) => {
      if (!alive) return;
      setErr(String(e));
      if (!term && !cat) {
        const h = readHealth();
        h[source] = { fail: (h[source]?.fail || 0) + 1, at: Date.now() };
        writeHealth(h);
        setHealth({ ...h });
      }
    };
    const forceNet = !!term || !!cat || nonce > 0;
    let tid = 0;
    if (forceNet) {
      setBusy(true);
      bootTo(60, term ? "正在搜索…" : "正在从站源加载…");
      tid = netTimeout();
      invoke<CatalogResp>("duanju_catalog", { source, category: cat, page: 1, query: term })
        .then((d) => {
          if (!alive) return;
          setItems(Array.isArray(d?.items) ? d.items : []);
          setHasMore(d?.hasMore === true);
          setPage(d?.page || 1);
          bootDone();
        })
        .catch((e) => {
          onNetError(e);
          bootDone();
        })
        .finally(() => {
          window.clearTimeout(tid);
          if (alive) setBusy(false);
        });
    } else {
      invoke<CatalogResp>("duanju_cached", { source, category: cat })
        .then((c) => {
          if (!alive) return;
          const hit = Array.isArray(c?.items) && c.items.length > 0;
          if (hit) {
            setItems(c.items!);
            setHasMore(c.hasMore === true);
            setPage(c.page || 1);
            bootDone();
            if (c.fresh === true) return;
          } else {
            setBusy(true);
            bootTo(60, "正在从站源加载…");
          }
          tid = netTimeout();
          invoke<CatalogResp>("duanju_catalog", { source, category: cat, page: 1, query: "" })
            .then((d) => {
              if (!alive) return;
              setItems(Array.isArray(d?.items) ? d.items : []);
              setHasMore(d?.hasMore === true);
              setPage(d?.page || 1);
              setErr("");
              bootDone();
            })
            .catch((e) => {
              bootDone();
              if (hit) return;
              onNetError(e);
            })
            .finally(() => {
              window.clearTimeout(tid);
              if (alive) setBusy(false);
            });
        })
        .catch(() => {
          if (!alive) return;
          setBusy(true);
          bootTo(60, "正在从站源加载…");
          tid = netTimeout();
          invoke<CatalogResp>("duanju_catalog", { source, category: cat, page: 1, query: "" })
            .then((d) => {
              if (!alive) return;
              setItems(Array.isArray(d?.items) ? d.items : []);
              setHasMore(d?.hasMore === true);
              setPage(d?.page || 1);
              bootDone();
            })
            .catch((e) => {
              onNetError(e);
              bootDone();
            })
            .finally(() => {
              window.clearTimeout(tid);
              if (alive) setBusy(false);
            });
        });
    }
    return () => {
      alive = false;
      window.clearTimeout(tid);
    };
  }, [source, cat, term, nonce]);

  async function loadMore() {
    if (moreBusy) return;
    if (items.length > visibleCount) {
      setVisibleCount((n) => n + PAGE_SIZE);
      return;
    }
    if (!hasMore) return;
    setMoreBusy(true);
    try {
      const merged: DuanjuDrama[] = [];
      const seen = new Set(items.map((x) => x.id));
      let next: number = page + 1;
      let more: boolean = hasMore;
      for (let round = 0; round < 6 && merged.length < PAGE_SIZE && more; round++) {
        const d = await invoke<CatalogResp>("duanju_catalog", {
          source,
          category: cat,
          page: next,
          query: term,
        });
        const fresh = Array.isArray(d?.items) ? d.items : [];
        for (const x of fresh) {
          if (!seen.has(x.id)) {
            seen.add(x.id);
            merged.push(x);
          }
        }
        more = d?.hasMore === true;
        const got = d?.page || next;
        if (got <= next && fresh.length === 0) break;
        next = got + 1;
      }
      if (merged.length) {
        setItems((prev) => [...prev, ...merged]);
        setVisibleCount((n) => n + PAGE_SIZE);
      }
      setHasMore(more);
      setPage(next - 1);
    } catch (e) {
      setErr(String(e));
    } finally {
      setMoreBusy(false);
    }
  }

  useEffect(() => {
    if (favOpen || busy) return;
    const exhausted = items.length <= visibleCount && !hasMore;
    if (exhausted) return;
    const target = sentinelRef.current;
    if (!target || typeof IntersectionObserver === "undefined") return;
    const root = target.closest(".content") as HTMLElement | null;
    const io = new IntersectionObserver(
      (entries) => {
        if (entries.some((en) => en.isIntersecting)) void loadMore();
      },
      { root, rootMargin: "800px 0px" },
    );
    io.observe(target);
    return () => io.disconnect();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [favOpen, busy, items.length, visibleCount, moreBusy, hasMore, source, cat, term]);

  useEffect(() => {
    let alive = true;
    const un = listen("duanju-eof", () => {
      if (!alive) return;
      invoke<boolean>("duanju_auto_next")
        .then((played) => {
          if (played && alive) {
            setHist((prev) => (prev ? { ...prev, index: prev.index + 1 } : prev));
          }
        })
        .catch(() => {});
    });
    return () => {
      alive = false;
      un.then((f) => f()).catch(() => {});
    };
  }, []);

  const detailEpoch = useRef(0);

  function closeDetail() {
    detailEpoch.current += 1;
    setDetail(null);
    setDErr("");
    setDBusy(false);
    lastDetailRef.current = null;
    userBusyRef.current = false;
  }

  async function openDetail(d: DuanjuDrama) {
    const epoch = ++detailEpoch.current;
    setDetail(null);
    setDErr("");
    setEpGroup(0);
    setPlayErr("");
    setPlayingIdx(-1);
    lastDetailRef.current = d;
    const src = String(d.source || (d.id.includes(":") ? d.id.split(":")[0] : ""));
    const list0 = sources || [];
    const known = list0.find((s) => s.id === src);
    const srcLabel = known?.name || src;
    if (src && (!known || known.available === false)) {
      setDErr(`该剧来自已不可用的站源（${srcLabel}），无法打开详情`);
      return;
    }
    if (src && isHidden(health, src)) {
      setDErr(`站源「${srcLabel}」当前不可用，请点站源行的「重试」后再试`);
      return;
    }
    setDBusy(true);
    userBusyRef.current = true;
    const tid = window.setTimeout(() => {
      if (epoch !== detailEpoch.current) return;
      setDErr("详情加载超时，请点「重试」或换个站源");
      setDBusy(false);
      userBusyRef.current = false;
    }, 12000);
    try {
      const resp = await invoke<DetailResp>("duanju_detail", { drama: d });
      if (epoch !== detailEpoch.current) return;
      setDetail({ drama: resp?.drama || d, chapters: resp?.chapters || [] });
      invoke<DjHistory | null>("duanju_history_one", { id: d.id })
        .then((h) => setHist(h))
        .catch(() => setHist(null));
    } catch (e) {
      if (epoch !== detailEpoch.current) return;
      setDErr(String(e));
    } finally {
      window.clearTimeout(tid);
      if (epoch === detailEpoch.current) {
        setDBusy(false);
        userBusyRef.current = false;
      }
    }
  }

  const chapters = detail?.chapters || [];
  const epGroups = useMemo(() => {
    const out: DuanjuChapter[][] = [];
    for (let i = 0; i < chapters.length; i += EP_GROUP) out.push(chapters.slice(i, i + EP_GROUP));
    return out;
  }, [chapters]);

  async function play(idx: number, chapter: DuanjuChapter, name: string) {
    if (playingIdx >= 0 || !detail?.drama) return;
    setPlayErr("");
    setPlayingIdx(idx);
    userBusyRef.current = true;
    lastPlay.current = { idx, chapter, name };
    try {
      await invoke("duanju_play", {
        drama: detail.drama,
        chapter,
        index: idx,
        quality: null,
        title: `${detail.drama.title || name} ${chapter.title || `第${idx + 1}集`}`,
        chapters,
      });
      setHist((prev) => ({
        drama: {
          id: detail.drama!.id,
          title: detail.drama!.title,
          cover: detail.drama!.cover,
          source: detail.drama!.source,
          episodes: detail.drama!.episodes,
        },
        index: idx,
        pos: 0,
        dur: prev?.dur || 0,
        at: Date.now(),
      }));
    } catch (e) {
      setPlayErr(String(e));
    } finally {
      setPlayingIdx(-1);
      userBusyRef.current = false;
    }
  }

  const needLogin = /登录/.test(playErr);

  const srcList = sources || [];
  const visibleSources = srcList.filter(
    (s) => s.available !== false && (adultOn || !isAdultSource(s.id)) && !isHidden(health, s.id),
  );
  const hiddenCount = srcList.filter(
    (s) => s.available !== false && (adultOn || !isAdultSource(s.id)) && isHidden(health, s.id),
  ).length;

  function retryHiddenSources() {
    const h = { ...health };
    for (const s of srcList) if ((h[s.id]?.fail || 0) > 0) delete h[s.id];
    writeHealth(h);
    setHealth(h);
    void probeSources(srcList.filter((s) => s.available !== false));
  }

  useEffect(() => {
    const id0 = detail?.drama?.id;
    if (!id0) return;
    const pull = () => {
      invoke<DjHistory | null>("duanju_history_one", { id: id0 })
        .then((h) => h && setHist(h))
        .catch(() => {});
    };
    const id = window.setInterval(() => {
      if (document.hidden) return;
      pull();
    }, 5000);
    const onVis = () => {
      if (!document.hidden) pull();
    };
    document.addEventListener("visibilitychange", onVis);
    return () => {
      window.clearInterval(id);
      document.removeEventListener("visibilitychange", onVis);
    };
  }, [detail?.drama?.id]);

  const favIds = useMemo(() => new Set(favs.map((f) => f.id)), [favs]);

  function toggleFav(d: DuanjuDrama | FavDrama) {
    setFavs((prev) => {
      const next = prev.some((f) => f.id === d.id)
        ? prev.filter((f) => f.id !== d.id)
        : [
            {
              id: d.id,
              title: d.title,
              cover: (d as DuanjuDrama).cover,
              source: (d as DuanjuDrama).source,
              episodes: (d as DuanjuDrama).episodes,
              category: (d as DuanjuDrama).category,
              vip: (d as DuanjuDrama).vip,
              score: (d as DuanjuDrama).score,
              heat: (d as DuanjuDrama).heat,
              views: (d as DuanjuDrama).views,
              releaseStatus: (d as DuanjuDrama).releaseStatus,
              tags: (d as DuanjuDrama).tags,
            },
            ...prev,
          ];
      try {
        localStorage.setItem(FAV_KEY, JSON.stringify(next));
      } catch {
        /* ignore */
      }
      return next;
    });
  }

  const allShown = useMemo(() => sortItems(items, sort), [items, sort]);
  const shownItems = useMemo(() => allShown.slice(0, visibleCount), [allShown, visibleCount]);
  const shownFavs = useMemo(
    () => sortItems(favs as DuanjuDrama[], sort),
    [favs, sort],
  ) as FavDrama[];

  return (
    <div className="dj">
      <div className="dj-sources">
        <button
          type="button"
          className={`dj-chip dj-favtab${favOpen ? " on" : ""}`}
          onClick={() => {
            setRankBoard("");
            setFavOpen(true);
            setTerm("");
            setQuery("");
          }}
        >
          <IcoStar size={12} strokeWidth={2} className="rating-ico" />
          收藏
          {favs.length > 0 && <span className="dj-favcount">{favs.length}</span>}
        </button>
        {(rankBoards || []).map((b) => (
          <button
            key={b.id}
            type="button"
            className={`dj-chip dj-boardtab${rankBoard === b.id ? " on" : ""}`}
            title={b.description || b.name}
            onClick={() => openBoard(b.id)}
          >
            <IcoRank size={12} strokeWidth={2} className="rating-ico" />
            {b.name}
          </button>
        ))}
        {sources === null && (
          <button type="button" className="dj-chip" disabled>
            加载站源…
          </button>
        )}
        {visibleSources.map((s) => (
          <button
            key={s.id}
            type="button"
            className={`dj-chip${!rankBoard && !favOpen && source === s.id ? " on" : ""}`}
            onClick={() => {
              setFavOpen(false);
              setRankBoard("");
              setSource(s.id);
              setTerm("");
              setQuery("");
            }}
          >
            {s.name}
          </button>
        ))}
        {hiddenCount > 0 && (
          <button
            type="button"
            className="dj-chip dj-src-retry"
            title="重新检测加载失败的站源"
            onClick={retryHiddenSources}
          >
            重试 {hiddenCount}
          </button>
        )}
      </div>

      <div className="dj-row">
        <div className="dj-chips dj-cats">
          <button
            type="button"
            className={`dj-chip sm${cat === "" ? " on" : ""}`}
            onClick={() => setCat("")}
          >
            全部
          </button>
          <span className="dj-divider" aria-hidden="true" />
          {SORTS.map((s) => (
            <button
              key={`sort-${s.id}`}
              type="button"
              className={`dj-chip sm dj-sortchip${sort === s.id ? " on" : ""}`}
              onClick={() => setSort(s.id)}
              title={`按${s.label}排序`}
            >
              {s.label}
            </button>
          ))}
          <span className="dj-divider" aria-hidden="true" />
          {cats.map((c) => (
            <button
              key={c.id}
              type="button"
              className={`dj-chip sm${cat === c.id ? " on" : ""}`}
              onClick={() => setCat(c.id)}
            >
              {c.name}
            </button>
          ))}
        </div>
        <input
          className="dj-search"
          placeholder="搜索短剧"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter") setTerm(query.trim());
          }}
        />
      </div>

      {rankBoard ? (
        <DuanjuRankingView
          rankErr={rankErr}
          rankBusy={rankBusy}
          rankItems={rankItems}
          rankUpdated={rankUpdated}
          rankHasMore={rankHasMore}
          favIds={favIds}
          onRetry={() => void loadRanking(rankBoard)}
          onLoadMore={() => void loadRanking(rankBoard, true)}
          onOpenDetail={(d) => void openDetail(d)}
          onToggleFav={toggleFav}
        />
      ) : favOpen ? (
        <DuanjuFavoritesView
          favs={favs}
          shownFavs={shownFavs}
          onOpenDetail={(d) => void openDetail(d)}
          onToggleFav={toggleFav}
        />
      ) : boot.on ? (
        <DuanjuLoading progress={boot.pct} label={boot.label} />
      ) : busy ? (
        <div className="dlib-stub">
          <div className="dlib-stub-t">加载中…</div>
        </div>
      ) : err ? (
        <DState err={err} emptyText="" onRetry={() => setNonce((n) => n + 1)} />
      ) : items.length === 0 ? (
        <DState
          err=""
          emptyText={
            term
              ? `未找到与「${term}」相关的短剧`
              : cat
                ? `「${cats.find((c) => c.id === cat)?.name || cat}」分类暂无内容`
                : `${sources?.find((s) => s.id === source)?.name || source} 暂无内容`
          }
          onRetry={() => setNonce((n) => n + 1)}
        />
      ) : (
        <>
          <DuanjuCatalogGrid
            shownItems={shownItems}
            sort={sort}
            favIds={favIds}
            onOpenDetail={(d) => void openDetail(d)}
            onToggleFav={toggleFav}
          />
          <div ref={sentinelRef} className="dj-sentinel" aria-hidden="true">
            {moreBusy && <span className="dj-more-hint">加载中…</span>}
          </div>
          {items.length > 0 && items.length <= visibleCount && !hasMore && (
            <div className="dj-more-hint">已经到底了</div>
          )}
        </>
      )}

      <DuanjuDetailModal
        dBusy={dBusy}
        detail={detail}
        dErr={dErr}
        hist={hist}
        epGroups={epGroups}
        epGroup={epGroup}
        setEpGroup={setEpGroup}
        chapters={chapters}
        playingIdx={playingIdx}
        playErr={playErr}
        needLogin={needLogin}
        favIds={favIds}
        onClose={closeDetail}
        onRetry={() => {
          const target = detail?.drama || lastDetailRef.current;
          if (target) void openDetail(target);
        }}
        onToggleFav={toggleFav}
        onPlay={(idx, ch, name) => void play(idx, ch, name)}
      />
    </div>
  );
}
