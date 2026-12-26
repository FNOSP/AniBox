// components/discover/hongguo/HongguoDiscoverView.tsx —— Web 端发现页「短剧」主视图（折叠分类栏 + 继续观看 + 观看记录 + 直连内置红果引擎）。
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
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
import {
  fetchBuiltinDuanjuStatus,
  fetchHongguoBrowse,
  fetchHongguoEpisodes,
  fetchHongguoFilters,
  fetchHongguoLatest,
  fetchHongguoRank,
  fetchHongguoSearch,
  hongguoImgUrl,
  hongguoPrewarmUrl,
  hongguoStreamUrl,
  resolveHongguoShare,
  toggleBuiltinDuanju,
  type BuiltinDuanjuStatusInfo,
  type HongguoDramaItem,
  type HongguoEpisodeItem,
  type HongguoFilterRow,
} from "../../../lib/builtinDuanjuApi";
import { showAppToast } from "../../../lib/metaApply";
import { HongguoDetailModal } from "./HongguoDetailModal";
import { HongguoContinueRail, HongguoHistoryView } from "./HongguoHistorySection";
import type { SettingsTabKey } from "../../../pages/SettingsPage";
import {
  clearHongguoRecents,
  loadHongguoFavs,
  loadHongguoRecents,
  pushHongguoRecent,
  removeHongguoRecent,
  saveHongguoFavs,
} from "./storage";
import {
  formatEpisodeLabel,
  pickDramaCover,
  pickDramaEpisodesCount,
  type HongguoFeedMode,
  type HongguoGenre,
  type StoredHongguoDrama,
  type WebDirectPlaySession,
} from "./types";

const FEED_TABS: { id: HongguoFeedMode; label: string }[] = [
  { id: "recommend", label: "推荐" },
  { id: "hot", label: "热榜" },
  { id: "new", label: "新剧" },
  { id: "latest", label: "今日上新" },
  { id: "browse", label: "分类库" },
  { id: "recent", label: "观看记录" },
  { id: "fav", label: "收藏" },
];

const GENRES: { id: HongguoGenre; label: string }[] = [
  { id: "short_play", label: "短剧" },
  { id: "comic_series", label: "漫剧" },
  { id: "ai_series", label: "AI 剧" },
];

export function HongguoDiscoverView({
  active,
  onPlaySession,
  onOpenSettings,
}: {
  active: boolean;
  onPlaySession: (session: WebDirectPlaySession) => void;
  onOpenSettings?: (tab?: SettingsTabKey) => void;
}) {
  const [status, setStatus] = useState<BuiltinDuanjuStatusInfo | null>(null);
  const [mode, setMode] = useState<HongguoFeedMode>("recommend");
  const [genre, setGenre] = useState<HongguoGenre>("short_play");
  const [filterRows, setFilterRows] = useState<HongguoFilterRow[]>([]);
  const [filters, setFilters] = useState<Record<string, string>>({});
  const [queryInput, setQueryInput] = useState("");
  const [submittedQuery, setSubmittedQuery] = useState("");
  const [tabsOpen, setTabsOpen] = useState(false);
  const [items, setItems] = useState<HongguoDramaItem[]>([]);
  const [hasMore, setHasMore] = useState(false);
  const [nextOffset, setNextOffset] = useState(0);
  const [loading, setLoading] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [resumingId, setResumingId] = useState<string | null>(null);
  const [err, setErr] = useState("");
  const [shareOpen, setShareOpen] = useState(false);
  const [shareText, setShareText] = useState("");
  const [shareBusy, setShareBusy] = useState(false);

  const [favs, setFavs] = useState<StoredHongguoDrama[]>(loadHongguoFavs);
  const [recents, setRecents] = useState<StoredHongguoDrama[]>(loadHongguoRecents);
  const [activeDrama, setActiveDrama] = useState<HongguoDramaItem | null>(null);
  const reqSeqRef = useRef(0);

  const favSet = useMemo(() => new Set(favs.map((f) => f.series_id)), [favs]);
  const recentMap = useMemo(() => {
    const m = new Map<string, StoredHongguoDrama>();
    for (const r of recents) m.set(r.series_id, r);
    return m;
  }, [recents]);

  const activeFilterCount = useMemo(
    () => Object.values(filters).filter((v) => Boolean(v && v.trim())).length,
    [filters],
  );

  // 播放器更新历史记录后同步刷新列表
  useEffect(() => {
    const sync = () => setRecents(loadHongguoRecents());
    window.addEventListener("anibox:hongguo-history-changed", sync);
    return () => window.removeEventListener("anibox:hongguo-history-changed", sync);
  }, []);

  const checkStatus = useCallback(async () => {
    try {
      const st = await fetchBuiltinDuanjuStatus();
      setStatus(st);
      return st;
    } catch {
      return null;
    }
  }, []);

  const loadList = useCallback(
    async (append: boolean) => {
      if (mode === "fav" || mode === "recent") return;
      const seq = ++reqSeqRef.current;
      if (append) setLoadingMore(true);
      else {
        setLoading(true);
        setErr("");
      }
      try {
        const st = await checkStatus();
        if (seq !== reqSeqRef.current) return;
        if (st && (!st.enabled || !st.running)) {
          setItems([]);
          setHasMore(false);
          return;
        }
        const offset = append ? nextOffset : 0;
        let res: { items: HongguoDramaItem[]; has_more?: boolean; next_offset?: number };
        if (submittedQuery.trim()) {
          res = await fetchHongguoSearch(submittedQuery.trim(), offset, 30);
        } else if (mode === "recommend" || mode === "hot" || mode === "new") {
          res = await fetchHongguoRank(mode, 36, offset);
        } else if (mode === "latest") {
          res = await fetchHongguoLatest(genre, true, 36, offset);
        } else {
          res = await fetchHongguoBrowse(genre, filters, 36, offset);
        }
        if (seq !== reqSeqRef.current) return;
        setItems((prev) => {
          if (!append) return res.items;
          const seen = new Set(prev.map((x) => x.series_id));
          return [...prev, ...res.items.filter((x) => !seen.has(x.series_id))];
        });
        setHasMore(!!res.has_more);
        setNextOffset(res.next_offset || 0);
      } catch (e) {
        if (seq === reqSeqRef.current) {
          setErr(e instanceof Error ? e.message : String(e));
        }
      } finally {
        if (seq === reqSeqRef.current) {
          setLoading(false);
          setLoadingMore(false);
        }
      }
    },
    [mode, genre, filters, submittedQuery, nextOffset, checkStatus],
  );

  const loadListRef = useRef(loadList);
  loadListRef.current = loadList;
  const activeRef = useRef(active);
  activeRef.current = active;
  const loadedFilterSigRef = useRef("");

  useEffect(() => {
    if (!active) return;
    const sig = `${mode}|${genre}|${JSON.stringify(filters)}|${submittedQuery}`;
    if (loadedFilterSigRef.current === sig && items.length > 0) return;
    loadedFilterSigRef.current = sig;
    void loadListRef.current(false);
  }, [active, mode, genre, filters, submittedQuery, items.length]);

  // 分类库筛选项按 genre 加载
  useEffect(() => {
    if (!active || mode !== "browse" || !status?.running) return;
    let alive = true;
    fetchHongguoFilters(genre)
      .then((rows) => {
        if (alive) setFilterRows(rows);
      })
      .catch(() => {
        if (alive) setFilterRows([]);
      });
    return () => {
      alive = false;
    };
  }, [active, mode, genre, status?.running]);

  // 引擎状态变更广播刷新（通过 ref 读取最新 loadList，不随翻页反复解绑重绑）
  useEffect(() => {
    const onChanged = () => {
      loadedFilterSigRef.current = "";
      if (activeRef.current) void loadListRef.current(false);
    };
    window.addEventListener("anibox:duanju-changed", onChanged);
    return () => window.removeEventListener("anibox:duanju-changed", onChanged);
  }, []);

  const toggleFav = (it: HongguoDramaItem) => {
    setFavs((prev) => {
      const exists = prev.some((x) => x.series_id === it.series_id);
      const next = exists
        ? prev.filter((x) => x.series_id !== it.series_id)
        : [
            {
              series_id: it.series_id,
              title: it.title,
              cover: pickDramaCover(it),
              category: it.category,
              episode_count: pickDramaEpisodesCount(it),
              score: it.score != null ? String(it.score) : undefined,
              updatedAt: Date.now(),
            },
            ...prev,
          ];
      saveHongguoFavs(next);
      return next;
    });
  };

  const handlePlayEpisode = (
    drama: HongguoDramaItem,
    metaTitle: string,
    episodes: HongguoEpisodeItem[],
    index: number,
    startSec = 0,
  ) => {
    if (!episodes.length) return;
    const safeIdx = Math.max(0, Math.min(index, episodes.length - 1));
    const ep = episodes[safeIdx];
    const epLabel = formatEpisodeLabel(ep, safeIdx);
    const prevRec = recentMap.get(drama.series_id);
    const nextRecents = pushHongguoRecent({
      series_id: drama.series_id,
      title: metaTitle || drama.title,
      cover: pickDramaCover(drama),
      category: drama.category,
      episode_count: episodes.length,
      score: drama.score != null ? String(drama.score) : undefined,
      lastEpIndex: safeIdx,
      lastEpTitle: epLabel,
      lastPositionSec: startSec > 3 ? startSec : 0,
      lastDurationSec: prevRec?.lastEpIndex === safeIdx ? prevRec.lastDurationSec : 0,
    });
    setRecents(nextRecents);
    setActiveDrama(null);
    onPlaySession({
      seriesId: drama.series_id,
      seriesTitle: metaTitle || drama.title,
      initialIndex: safeIdx,
      startPositionSec: startSec > 3 ? startSec : 0,
      episodes: episodes.map((item, i) => ({
        guid: `duanju:${drama.series_id}:${item.vid}`,
        vid: item.vid,
        title: formatEpisodeLabel(item, i),
        episodeNumber: item.index > 0 ? item.index : i + 1,
        streamUrl: hongguoStreamUrl(item.vid),
        prewarmUrl: hongguoPrewarmUrl(item.vid),
        duration: item.duration,
      })),
    });
  };

  const handleResumeRecent = async (rec: StoredHongguoDrama) => {
    if (resumingId) return;
    setResumingId(rec.series_id);
    try {
      const res = await fetchHongguoEpisodes(rec.series_id);
      const eps = Array.isArray(res.episodes) ? res.episodes : [];
      if (!eps.length) {
        showAppToast("暂无可播放剧集");
        return;
      }
      const idx = Math.max(0, Math.min(rec.lastEpIndex ?? 0, eps.length - 1));
      const startSec =
        (rec.lastPositionSec ?? 0) > 3 && (!rec.lastDurationSec || (rec.lastPositionSec ?? 0) < rec.lastDurationSec - 5)
          ? Number(rec.lastPositionSec)
          : 0;
      handlePlayEpisode(rec, String(res.meta?.title || rec.title), eps, idx, startSec);
    } catch (e) {
      showAppToast(e instanceof Error ? e.message : String(e));
    } finally {
      setResumingId(null);
    }
  };

  const handleResolveShare = async () => {
    const raw = shareText.trim();
    if (!raw || shareBusy) return;
    setShareBusy(true);
    try {
      const res = await resolveHongguoShare(raw);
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
      showAppToast(e instanceof Error ? e.message : String(e));
    } finally {
      setShareBusy(false);
    }
  };

  const handleQuickEnable = async () => {
    try {
      const res = await toggleBuiltinDuanju(true);
      setStatus(res.status);
      window.dispatchEvent(new Event("anibox:duanju-changed"));
      if (res.ok) {
        showAppToast("红果短剧引擎已启动");
        window.setTimeout(() => void loadList(false), 1200);
      } else if (res.error) {
        showAppToast(res.error);
      }
    } catch (e) {
      showAppToast(e instanceof Error ? e.message : String(e));
    }
  };

  const visibleItems: HongguoDramaItem[] = useMemo(() => {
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

  const engineOffline = status !== null && (!status.enabled || !status.running);
  const activeRec = activeDrama ? recentMap.get(activeDrama.series_id) : undefined;

  return (
    <div className="hg-root">
      {/* 单行紧凑折叠工具栏：当前标签折叠胶囊 + 搜索 + 观看记录 + 链接 + 刷新 */}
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

      {/* 可折叠分组标签与分类库筛选抽屉 */}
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

          {!submittedQuery && (mode === "latest" || mode === "browse") && (
            <div className="hg-subbar">
              <div className="hg-sub-row">
                {GENRES.map((g) => (
                  <button
                    key={g.id}
                    type="button"
                    className={`hg-chip is-sm${genre === g.id ? " on" : ""}`}
                    onClick={() => {
                      setGenre(g.id);
                      setFilters({});
                    }}
                  >
                    {g.label}
                  </button>
                ))}
                {activeFilterCount > 0 && (
                  <button
                    type="button"
                    className="hg-reset-btn"
                    onClick={() => setFilters({})}
                  >
                    重置筛选
                  </button>
                )}
              </div>
              {mode === "browse" &&
                filterRows.slice(0, 3).map((row) => (
                  <div key={row.key} className="hg-sub-row">
                    <span className="hg-filter-name">{row.name}</span>
                    <button
                      type="button"
                      className={`hg-chip is-sm${!filters[row.key] ? " on" : ""}`}
                      onClick={() => setFilters((prev) => ({ ...prev, [row.key]: "" }))}
                    >
                      全部
                    </button>
                    {row.options.slice(0, 18).map((opt) => (
                      <button
                        key={opt.value}
                        type="button"
                        className={`hg-chip is-sm${filters[row.key] === opt.value ? " on" : ""}`}
                        onClick={() => setFilters((prev) => ({ ...prev, [row.key]: opt.value }))}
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
          <button type="button" className="hg-play-btn is-sm" disabled={shareBusy} onClick={() => void handleResolveShare()}>
            {shareBusy ? "解析中…" : "打开"}
          </button>
        </div>
      )}

      <div className="hg-scroll">
        {mode === "recent" && !submittedQuery ? (
          <HongguoHistoryView
            recents={recents}
            resumingId={resumingId}
            onResume={(it) => void handleResumeRecent(it)}
            onOpenDetail={(it) => setActiveDrama(it)}
            onRemove={(sid) => setRecents(removeHongguoRecent(sid))}
            onClearAll={() => setRecents(clearHongguoRecents())}
          />
        ) : engineOffline && mode !== "fav" ? (
          <div className="hg-guide">
            <IcoFilm size={32} strokeWidth={1.6} />
            <h3>{status?.updating ? "内核更新中" : status?.enabled ? "红果引擎启动中" : "内置红果短剧引擎未开启"}</h3>
            <p>
              {status?.updating
                ? status.updatePhase || "正在自动拉取上游内核并校验"
                : status?.lastError || (status?.enabled ? "请稍候片刻后刷新" : "开启后即可直接播放并共享给桌面端与手机端")}
            </p>
            <div className="hg-guide-actions">
              {!status?.enabled && (
                <button type="button" className="hg-play-btn" onClick={() => void handleQuickEnable()}>
                  立即启用引擎
                </button>
              )}
              <button type="button" className="hg-tool-btn" onClick={() => void loadList(false)}>
                <IcoRefresh size={14} />
                <span>刷新状态</span>
              </button>
              {onOpenSettings && (
                <button
                  type="button"
                  className="hg-tool-btn"
                  onClick={() => onOpenSettings("duanju-engine")}
                >
                  <IcoSettings size={14} />
                  <span>短剧源引擎设置</span>
                </button>
              )}
            </div>
          </div>
        ) : (
          <>
            {!submittedQuery && mode !== "fav" && recents.length > 0 && (
              <HongguoContinueRail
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
                    const cover = hongguoImgUrl(pickDramaCover(it));
                    const epCount = pickDramaEpisodesCount(it);
                    const rec = recentMap.get(it.series_id);
                    const favored = favSet.has(it.series_id);
                    const pct =
                      rec && (rec.lastDurationSec ?? 0) > 1 && (rec.lastPositionSec ?? 0) > 0
                        ? Math.max(2, Math.min(100, Math.round(((rec.lastPositionSec ?? 0) / (rec.lastDurationSec ?? 1)) * 100)))
                        : 0;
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
                          {pct > 0 && (
                            <div className="hg-cw-pbar">
                              <span style={{ width: `${pct}%` }} />
                            </div>
                          )}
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
        <HongguoDetailModal
          drama={activeDrama}
          isFav={favSet.has(activeDrama.series_id)}
          lastEpIndex={activeRec?.lastEpIndex}
          lastPositionSec={activeRec?.lastPositionSec}
          lastDurationSec={activeRec?.lastDurationSec}
          onToggleFav={() => toggleFav(activeDrama)}
          onClose={() => setActiveDrama(null)}
          onSwitchDrama={(next) => setActiveDrama(next)}
          onPlayEpisode={(metaTitle, eps, idx, startSec) => handlePlayEpisode(activeDrama, metaTitle, eps, idx, startSec)}
        />
      )}
    </div>
  );
}
