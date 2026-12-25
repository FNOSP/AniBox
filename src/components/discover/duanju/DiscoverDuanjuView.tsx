// components/discover/duanju/DiscoverDuanjuView.tsx —— PC 桌面端发现页「短剧」主视图（折叠分类栏 + 继续观看 + 观看记录 + 经 ABK1_ 链路直连 NAS 红果引擎）。
import "../../../styles/80-discover-duanju.css";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import {
  ChevronDown as IcoChevronDown,
  Clock as IcoClock,
  Film as IcoFilm,
  Link2 as IcoLink,
  RefreshCw as IcoRefresh,
  Search as IcoSearch,
  Settings as IcoSettings,
  Star as IcoStar,
  X as IcoClose,
} from "@/components/icons";
import { useRefresh } from "../../../hooks/useRefresh";
import { showAppToast } from "../../../lib/metaApply";
import { DuanjuDetailModal } from "./DuanjuDetailModal";
import { DuanjuContinueRail, DuanjuHistoryView } from "./DuanjuHistorySection";
import { parseDuanjuFilterRows } from "./filters";
import {
  clearDuanjuRecents,
  loadDuanjuFavs,
  loadDuanjuRecents,
  pushDuanjuRecent,
  removeDuanjuRecent,
  saveDuanjuFavs,
  updateDuanjuRecentEpisode,
} from "./storage";
import {
  formatEpTitle,
  pickCover,
  pickEpisodeCount,
  type DuanjuFeedMode,
  type DuanjuGenre,
  type NasDuanjuDramaItem,
  type NasDuanjuEpisodeItem,
  type NasDuanjuEpisodesResp,
  type NasDuanjuFilterRow,
  type NasDuanjuStatusResp,
  type StoredNasDuanju,
} from "./types";

const FEED_TABS: { id: DuanjuFeedMode; label: string }[] = [
  { id: "recommend", label: "推荐" },
  { id: "hot", label: "热榜" },
  { id: "new", label: "新剧" },
  { id: "latest", label: "今日上新" },
  { id: "browse", label: "分类库" },
  { id: "recent", label: "观看记录" },
  { id: "fav", label: "收藏" },
];

const GENRES: { id: DuanjuGenre; label: string }[] = [
  { id: "short_play", label: "短剧" },
  { id: "comic_series", label: "漫剧" },
  { id: "ai_series", label: "AI 剧" },
];

export function DiscoverDuanjuView({
  active,
  onOpenNasSettings,
}: {
  active: boolean;
  onOpenNasSettings: () => void;
}) {
  const [nasStatus, setNasStatus] = useState<NasDuanjuStatusResp | null>(null);
  const [mode, setMode] = useState<DuanjuFeedMode>("recommend");
  const [genre, setGenre] = useState<DuanjuGenre>("short_play");
  const [filterRows, setFilterRows] = useState<NasDuanjuFilterRow[]>([]);
  const [filters, setFilters] = useState<Record<string, string>>({});
  const [queryInput, setQueryInput] = useState("");
  const [submittedQuery, setSubmittedQuery] = useState("");
  const [tabsOpen, setTabsOpen] = useState(false);
  const [items, setItems] = useState<NasDuanjuDramaItem[]>([]);
  const [hasMore, setHasMore] = useState(false);
  const nextOffsetRef = useRef(0);
  const [loading, setLoading] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [playingBusy, setPlayingBusy] = useState(false);
  const [resumingId, setResumingId] = useState<string | null>(null);
  const [err, setErr] = useState("");

  const [shareOpen, setShareOpen] = useState(false);
  const [shareText, setShareText] = useState("");
  const [shareBusy, setShareBusy] = useState(false);

  const [favs, setFavs] = useState<StoredNasDuanju[]>(loadDuanjuFavs);
  const [recents, setRecents] = useState<StoredNasDuanju[]>(loadDuanjuRecents);
  const [activeDrama, setActiveDrama] = useState<NasDuanjuDramaItem | null>(null);

  const reqSeqRef = useRef(0);
  const activeRef = useRef(active);
  activeRef.current = active;
  const dirtyRef = useRef(false);
  const { tick: refreshTick, reportBusy } = useRefresh();
  const lastRefreshTick = useRef(refreshTick);

  const favSet = useMemo(() => new Set(favs.map((f) => f.series_id)), [favs]);
  const recentMap = useMemo(() => {
    const m = new Map<string, StoredNasDuanju>();
    for (const r of recents) m.set(r.series_id, r);
    return m;
  }, [recents]);

  const activeFilterCount = useMemo(
    () => Object.values(filters).filter((v) => Boolean(v && v.trim())).length,
    [filters],
  );

  // 监听内置 mpv 播完事件，自动无缝连播下一集
  useEffect(() => {
    let disposed = false;
    const unEof = listen("nas-duanju-eof", () => {
      if (disposed) return;
      void invoke<boolean>("nas_duanju_auto_next").catch((e) => {
        showAppToast(`自动连播下一集失败：${String(e)}`);
      });
    });
    const unPlay = listen<{ seriesId?: string; index?: number; epNo?: number }>("nas-duanju-playing", (e) => {
      if (disposed) return;
      const sid = e.payload?.seriesId;
      const idx = e.payload?.index;
      if (sid && typeof idx === "number") {
        const epNo = e.payload?.epNo ?? idx + 1;
        setRecents(updateDuanjuRecentEpisode(sid, idx, `第 ${epNo} 集`));
      }
    });
    return () => {
      disposed = true;
      void unEof.then((f) => f());
      void unPlay.then((f) => f());
    };
  }, []);

  const loadList = useCallback(
    async (append: boolean, fromGlobalRefresh = false) => {
      const seq = ++reqSeqRef.current;
      if (append) setLoadingMore(true);
      else {
        setLoading(true);
        setErr("");
      }
      if (fromGlobalRefresh) reportBusy("duanju", true);

      try {
        const st = await invoke<NasDuanjuStatusResp>("nas_duanju_status");
        if (seq !== reqSeqRef.current) return;
        setNasStatus(st);
        if (st.status !== "ready" || mode === "fav" || mode === "recent") {
          if (st.status !== "ready") {
            setItems([]);
            setHasMore(false);
          }
          return;
        }

        const offset = append ? nextOffsetRef.current : 0;
        let path = "/rank";
        const query: Record<string, string> = { limit: "36" };
        if (offset > 0) query.offset = String(offset);

        if (submittedQuery.trim()) {
          path = "/search";
          query.q = submittedQuery.trim();
          query.limit = "30";
        } else if (mode === "recommend" || mode === "hot" || mode === "new") {
          path = "/rank";
          query.board = mode;
        } else if (mode === "latest") {
          path = "/latest";
          query.genre = genre;
          query.only_today = "true";
        } else {
          path = "/browse";
          query.genre = genre;
          for (const [k, v] of Object.entries(filters)) {
            if (v) query[k] = v;
          }
        }

        const res = await invoke<any>("nas_duanju_api", { path, query });
        if (seq !== reqSeqRef.current) return;
        const list: NasDuanjuDramaItem[] = Array.isArray(res?.results)
          ? res.results
          : Array.isArray(res?.items)
            ? res.items
            : [];
        setItems((prev) => {
          if (!append) return list;
          const seen = new Set(prev.map((x) => x.series_id));
          return [...prev, ...list.filter((x) => !seen.has(x.series_id))];
        });
        setHasMore(!!res?.has_more);
        nextOffsetRef.current = Number(res?.next_offset || 0);
      } catch (e) {
        if (seq === reqSeqRef.current) {
          setErr(String(e));
        }
      } finally {
        if (seq === reqSeqRef.current) {
          setLoading(false);
          setLoadingMore(false);
        }
        if (fromGlobalRefresh) reportBusy("duanju", false);
      }
    },
    [mode, genre, filters, submittedQuery, reportBusy],
  );

  useEffect(() => {
    if (!active) return;
    dirtyRef.current = false;
    void loadList(false);
  }, [active, loadList]);

  // 服务就绪后即拉取当前剧种的全量多维分类筛选（不限于 browse 态，点开折叠抽屉直接可用）
  useEffect(() => {
    if (!active || nasStatus?.status !== "ready") return;
    let alive = true;
    invoke<unknown>("nas_duanju_api", { path: "/filters", query: { genre } })
      .then((d) => {
        if (!alive) return;
        setFilterRows(parseDuanjuFilterRows(d));
      })
      .catch(() => {
        if (alive) setFilterRows(parseDuanjuFilterRows(null));
      });
    return () => {
      alive = false;
    };
  }, [active, genre, nasStatus?.status]);

  // NAS 配置变更时：激活态立即重刷，非激活态仅标记待刷新，避免后台空打请求
  useEffect(() => {
    const bump = () => {
      if (activeRef.current) {
        dirtyRef.current = false;
        void loadList(false);
      } else {
        dirtyRef.current = true;
      }
    };
    window.addEventListener("anibox:nas-service-changed", bump);
    window.addEventListener("anibox:duanju-changed", bump);
    return () => {
      window.removeEventListener("anibox:nas-service-changed", bump);
      window.removeEventListener("anibox:duanju-changed", bump);
    };
  }, [loadList]);

  // 响应顶栏全局刷新按钮
  useEffect(() => {
    if (!active || refreshTick === lastRefreshTick.current) return;
    lastRefreshTick.current = refreshTick;
    void loadList(false, true);
  }, [active, refreshTick, loadList]);

  // NAS 引擎冷启动/内核更新中自动每 5 秒轮询（窗口隐藏时暂停，切回立即补拉）
  useEffect(() => {
    if (!active || nasStatus?.status !== "initializing") return;
    const t = window.setInterval(() => {
      if (!document.hidden) void loadList(false);
    }, 5000);
    const onVis = () => {
      if (!document.hidden) void loadList(false);
    };
    document.addEventListener("visibilitychange", onVis);
    return () => {
      window.clearInterval(t);
      document.removeEventListener("visibilitychange", onVis);
    };
  }, [active, nasStatus?.status, loadList]);

  const toggleFav = (it: NasDuanjuDramaItem) => {
    setFavs((prev) => {
      const exists = prev.some((x) => x.series_id === it.series_id);
      const next = exists
        ? prev.filter((x) => x.series_id !== it.series_id)
        : [
            {
              series_id: it.series_id,
              title: it.title,
              cover: pickCover(it),
              category: it.category,
              episode_count: pickEpisodeCount(it),
              score: it.score != null ? String(it.score) : undefined,
              updatedAt: Date.now(),
            },
            ...prev,
          ];
      saveDuanjuFavs(next);
      return next;
    });
  };

  const handlePlayEpisode = async (
    drama: NasDuanjuDramaItem,
    metaTitle: string,
    episodes: NasDuanjuEpisodeItem[],
    index: number,
    startSecs = 0,
  ) => {
    if (!episodes.length || playingBusy) return;
    const safeIdx = Math.max(0, Math.min(index, episodes.length - 1));
    setPlayingBusy(true);
    try {
      const ep = episodes[safeIdx];
      const nextRecents = pushDuanjuRecent({
        series_id: drama.series_id,
        title: metaTitle || drama.title,
        cover: pickCover(drama),
        category: drama.category,
        episode_count: episodes.length,
        score: drama.score != null ? String(drama.score) : undefined,
        lastEpIndex: safeIdx,
        lastEpTitle: formatEpTitle(ep, safeIdx),
      });
      setRecents(nextRecents);

      await invoke("nas_duanju_play", {
        seriesId: drama.series_id,
        seriesTitle: metaTitle || drama.title,
        episodes: episodes.map((item, i) => ({
          index: item.index > 0 ? item.index : i + 1,
          vid: item.vid,
          title: formatEpTitle(item, i),
          duration: Number(item.duration || 0),
        })),
        index: safeIdx,
        startSecs: startSecs > 3 ? startSecs : undefined,
      });
      setActiveDrama(null);
    } catch (e) {
      showAppToast(`起播失败：${String(e)}`);
    } finally {
      setPlayingBusy(false);
    }
  };

  const handleResumeRecent = async (rec: StoredNasDuanju) => {
    if (resumingId || playingBusy) return;
    setResumingId(rec.series_id);
    try {
      const res = await invoke<NasDuanjuEpisodesResp>("nas_duanju_api", {
        path: "/episodes",
        query: { series_id: rec.series_id },
      });
      const eps = Array.isArray(res?.episodes) ? res.episodes : [];
      if (!eps.length) {
        showAppToast("暂无可播放剧集");
        return;
      }
      const idx = Math.max(0, Math.min(rec.lastEpIndex ?? 0, eps.length - 1));
      const startSec =
        (rec.lastPositionSec ?? 0) > 3 && (!rec.lastDurationSec || (rec.lastPositionSec ?? 0) < rec.lastDurationSec - 5)
          ? Number(rec.lastPositionSec)
          : 0;
      await handlePlayEpisode(rec, String(res?.meta?.title || rec.title), eps, idx, startSec);
    } catch (e) {
      showAppToast(String(e));
    } finally {
      setResumingId(null);
    }
  };

  const handleResolveShare = async () => {
    const raw = shareText.trim();
    if (!raw || shareBusy) return;
    setShareBusy(true);
    try {
      const res = await invoke<any>("nas_duanju_api", {
        path: "/share/resolve",
        method: "POST",
        body: { text: raw },
      });
      if (res?.series_id) {
        setShareOpen(false);
        setShareText("");
        setActiveDrama({
          series_id: String(res.series_id),
          title: String(res.title || "红果短剧"),
        });
      } else {
        showAppToast("未能从分享内容中解析到剧集");
      }
    } catch (e) {
      showAppToast(String(e));
    } finally {
      setShareBusy(false);
    }
  };

  const handleEnableLocalFlag = async () => {
    try {
      await invoke("nas_service_save_config", { input: { useDuanju: true } });
      window.dispatchEvent(new Event("anibox:nas-service-changed"));
    } catch (e) {
      showAppToast(String(e));
    }
  };

  const visibleItems: NasDuanjuDramaItem[] = useMemo(() => {
    if (mode === "fav") return favs;
    if (mode === "recent") return recents;
    return items;
  }, [mode, favs, recents, items]);

  const currentTabLabel = useMemo(() => {
    if (submittedQuery.trim()) return "搜索";
    const base = FEED_TABS.find((t) => t.id === mode)?.label ?? "推荐";
    if (mode === "browse" && activeFilterCount > 0) return `${base} ${activeFilterCount}`;
    return base;
  }, [mode, submittedQuery, activeFilterCount]);

  const showGuide = nasStatus !== null && nasStatus.status !== "ready" && mode !== "fav" && mode !== "recent";

  return (
    <div className="hg-root">
      <div className="hg-toolbar">
        <div className="hg-toolbar-left">
          <button
            type="button"
            className={`hg-fold-trigger${tabsOpen ? " on" : ""}`}
            aria-expanded={tabsOpen}
            onClick={() => {
              setTabsOpen((v) => !v);
              setShareOpen(false);
            }}
          >
            <span>{currentTabLabel}</span>
            <IcoChevronDown size={14} className={`hg-fold-chev${tabsOpen ? " open" : ""}`} />
          </button>
          {!submittedQuery && (mode === "latest" || mode === "browse") && !tabsOpen && (
            <span className="hg-active-pill">
              {GENRES.find((g) => g.id === genre)?.label}
            </span>
          )}
        </div>

        <div className="hg-actions">
          <form
            className="hg-search"
            onSubmit={(e) => {
              e.preventDefault();
              setSubmittedQuery(queryInput.trim());
              setTabsOpen(false);
            }}
          >
            <IcoSearch size={14} />
            <input
              type="text"
              value={queryInput}
              onChange={(e) => setQueryInput(e.target.value)}
              placeholder="搜索红果短剧"
              aria-label="搜索红果短剧"
            />
            {(queryInput || submittedQuery) && (
              <button
                type="button"
                className="hg-search-clear"
                onClick={() => {
                  setQueryInput("");
                  setSubmittedQuery("");
                }}
                aria-label="清空搜索"
              >
                <IcoClose size={13} />
              </button>
            )}
          </form>

          <button
            type="button"
            className={`hg-tool-btn${!submittedQuery && mode === "recent" ? " on" : ""}`}
            onClick={() => {
              setSubmittedQuery("");
              setTabsOpen(false);
              setShareOpen(false);
              setMode((cur) => (cur === "recent" ? "recommend" : "recent"));
            }}
            title="观看记录"
          >
            <IcoClock size={14} />
            <span>记录{recents.length > 0 ? ` ${recents.length}` : ""}</span>
          </button>

          <button
            type="button"
            className={`hg-tool-btn${shareOpen ? " on" : ""}`}
            onClick={() => {
              setShareOpen((v) => !v);
              setTabsOpen(false);
            }}
            title="解析红果分享链接"
          >
            <IcoLink size={14} />
            <span>链接</span>
          </button>

          <button
            type="button"
            className="hg-tool-btn"
            onClick={() => void loadList(false)}
            disabled={loading}
            title="刷新"
          >
            <IcoRefresh size={14} />
          </button>
        </div>
      </div>

      {tabsOpen && (
        <div className="hg-fold-drawer">
          <div className="hg-tabs" role="tablist" aria-label="短剧分类">
            {FEED_TABS.map((t) => {
              const on = !submittedQuery && mode === t.id;
              const suffix =
                t.id === "recent" && recents.length > 0
                  ? ` ${recents.length}`
                  : t.id === "fav" && favs.length > 0
                    ? ` ${favs.length}`
                    : "";
              return (
                <button
                  key={t.id}
                  type="button"
                  role="tab"
                  aria-selected={on}
                  className={`hg-chip${on ? " on" : ""}`}
                  onClick={() => {
                    setSubmittedQuery("");
                    setMode(t.id);
                    if (t.id !== "browse") setTabsOpen(false);
                  }}
                >
                  {t.label}
                  {suffix}
                </button>
              );
            })}
          </div>

          {nasStatus?.status === "ready" && (
            <div className="hg-subbar">
              <div className="hg-sub-row">
                <span className="hg-filter-name">剧种</span>
                {GENRES.map((g) => {
                  const genreActive = !submittedQuery && (mode === "latest" || mode === "browse") && genre === g.id;
                  return (
                    <button
                      key={g.id}
                      type="button"
                      className={`hg-chip is-sm${genreActive ? " on" : ""}`}
                      onClick={() => {
                        setSubmittedQuery("");
                        setGenre(g.id);
                        setFilters({});
                        if (mode !== "latest" && mode !== "browse") setMode("browse");
                      }}
                    >
                      {g.label}
                    </button>
                  );
                })}
                {activeFilterCount > 0 && (
                  <button
                    type="button"
                    className="hg-reset-btn"
                    onClick={() => {
                      setFilters({});
                    }}
                  >
                    重置筛选
                  </button>
                )}
              </div>
              {filterRows.map((row) => (
                <div key={row.key} className="hg-sub-row">
                  <span className="hg-filter-name">{row.name}</span>
                  <button
                    type="button"
                    className={`hg-chip is-sm${!submittedQuery && mode === "browse" && !filters[row.key] ? " on" : ""}`}
                    onClick={() => {
                      setSubmittedQuery("");
                      if (mode !== "browse") setMode("browse");
                      setFilters((prev) => ({ ...prev, [row.key]: "" }));
                    }}
                  >
                    全部
                  </button>
                  {row.options.map((opt) => (
                    <button
                      key={opt.value}
                      type="button"
                      className={`hg-chip is-sm${!submittedQuery && mode === "browse" && filters[row.key] === opt.value ? " on" : ""}`}
                      onClick={() => {
                        setSubmittedQuery("");
                        if (mode !== "browse") setMode("browse");
                        setFilters((prev) => ({ ...prev, [row.key]: opt.value }));
                      }}
                    >
                      {opt.label}
                    </button>
                  ))}
                </div>
              ))}
            </div>
          )}
        </div>
      )}

      {shareOpen && (
        <div className="hg-share-bar">
          <input
            type="text"
            value={shareText}
            onChange={(e) => setShareText(e.target.value)}
            placeholder="粘贴红果短剧分享文案或链接"
            onKeyDown={(e) => {
              if (e.key === "Enter") void handleResolveShare();
            }}
          />
          <button
            type="button"
            className="hg-play-btn is-sm"
            disabled={shareBusy}
            onClick={() => void handleResolveShare()}
          >
            {shareBusy ? "解析中…" : "打开"}
          </button>
        </div>
      )}

      <div className="hg-scroll">
        {mode === "recent" && !submittedQuery ? (
          <DuanjuHistoryView
            recents={recents}
            resumingId={resumingId}
            onResume={(it) => void handleResumeRecent(it)}
            onOpenDetail={(it) => setActiveDrama(it)}
            onRemove={(sid) => setRecents(removeDuanjuRecent(sid))}
            onClearAll={() => setRecents(clearDuanjuRecents())}
          />
        ) : showGuide ? (
          <div className="hg-guide">
            <IcoFilm size={32} strokeWidth={1.6} />
            <h3>
              {nasStatus.status === "unpaired"
                ? "连接 NAS 自动接入红果短剧"
                : nasStatus.status === "disabled"
                  ? "NAS 短剧接入已关闭"
                  : nasStatus.status === "initializing"
                    ? nasStatus.updating
                      ? "NAS 红果内核正在更新"
                      : "NAS 红果引擎启动中"
                    : "暂时无法连接 NAS 短剧服务"}
            </h3>
            <p>{nasStatus.message}</p>
            <div className="hg-guide-actions">
              {nasStatus.status === "disabled" && nasStatus.message.includes("NAS 服务设置") ? (
                <button type="button" className="hg-play-btn" onClick={() => void handleEnableLocalFlag()}>
                  一键启用接入
                </button>
              ) : (
                <button type="button" className="hg-play-btn" onClick={onOpenNasSettings}>
                  <IcoSettings size={14} />
                  <span>前往 NAS 服务设置</span>
                </button>
              )}
              <button type="button" className="hg-tool-btn" onClick={() => void loadList(false)}>
                <IcoRefresh size={14} />
                <span>重新检测</span>
              </button>
            </div>
          </div>
        ) : (
          <>
            {!submittedQuery && mode !== "fav" && recents.length > 0 && (
              <DuanjuContinueRail
                recents={recents}
                resumingId={resumingId}
                onResume={(it) => void handleResumeRecent(it)}
                onOpenDetail={(it) => setActiveDrama(it)}
                onOpenAllHistory={() => {
                  setSubmittedQuery("");
                  setTabsOpen(false);
                  setMode("recent");
                }}
              />
            )}

            {loading && visibleItems.length === 0 ? (
              <div className="hg-grid">
                {Array.from({ length: 12 }).map((_, i) => (
                  <div key={i} className="hg-card is-skeleton">
                    <div className="hg-poster" />
                    <div className="hg-card-title-sk" />
                  </div>
                ))}
              </div>
            ) : err && visibleItems.length === 0 ? (
              <div className="hg-state is-err">
                <span>{err}</span>
                <button type="button" className="hg-tool-btn" onClick={() => void loadList(false)}>
                  重试
                </button>
              </div>
            ) : visibleItems.length === 0 ? (
              <div className="hg-state">{mode === "fav" ? "还没有收藏短剧" : "暂无匹配内容"}</div>
            ) : (
              <>
                <div className="hg-grid">
                  {visibleItems.map((it) => {
                    const cover = pickCover(it);
                    const epCount = pickEpisodeCount(it);
                    const rec = recentMap.get(it.series_id);
                    const favored = favSet.has(it.series_id);
                    return (
                      <div
                        key={it.series_id}
                        className="hg-card"
                        onClick={() => setActiveDrama(it)}
                        role="button"
                        tabIndex={0}
                        onKeyDown={(e) => {
                          if (e.key === "Enter" || e.key === " ") {
                            e.preventDefault();
                            setActiveDrama(it);
                          }
                        }}
                      >
                        <div className="hg-poster">
                          {cover ? (
                            <img src={cover} alt="" loading="lazy" decoding="async" draggable={false} />
                          ) : (
                            <span className="hg-poster-ph">
                              <IcoFilm size={24} strokeWidth={1.6} />
                            </span>
                          )}
                          <div className="hg-poster-scrim" aria-hidden="true" />
                          {epCount > 0 && <span className="hg-ep-pill">{epCount}集</span>}
                          {rec && typeof rec.lastEpIndex === "number" ? (
                            <span className="hg-resume-pill">第{rec.lastEpIndex + 1}集</span>
                          ) : it.score ? (
                            <span className="hg-score-pill">{String(it.score)}分</span>
                          ) : null}
                          <button
                            type="button"
                            className={`hg-fav-btn${favored ? " on" : ""}`}
                            aria-label={favored ? "取消收藏" : "收藏"}
                            onClick={(e) => {
                              e.stopPropagation();
                              toggleFav(it);
                            }}
                          >
                            <IcoStar size={14} />
                          </button>
                        </div>
                        <div className="hg-card-title" title={it.title}>
                          {it.title}
                        </div>
                        {it.category && <div className="hg-card-sub">{String(it.category)}</div>}
                      </div>
                    );
                  })}
                </div>

                {mode !== "fav" && hasMore && (
                  <div className="hg-more-wrap">
                    <button
                      type="button"
                      className="hg-tool-btn"
                      disabled={loadingMore}
                      onClick={() => void loadList(true)}
                    >
                      {loadingMore ? "加载中…" : "加载更多"}
                    </button>
                  </div>
                )}
              </>
            )}
          </>
        )}
      </div>

      {activeDrama && (
        <DuanjuDetailModal
          drama={activeDrama}
          isFav={favSet.has(activeDrama.series_id)}
          lastEpIndex={recentMap.get(activeDrama.series_id)?.lastEpIndex}
          playingBusy={playingBusy}
          onToggleFav={() => toggleFav(activeDrama)}
          onClose={() => setActiveDrama(null)}
          onSwitchDrama={(next) => setActiveDrama(next)}
          onPlayEpisode={(metaTitle, eps, idx) => void handlePlayEpisode(activeDrama, metaTitle, eps, idx)}
        />
      )}
    </div>
  );
}
