// components/discover/hongguo/HongguoDiscoverView.tsx —— Web 端发现页「短剧」主视图（直连内置红果短剧引擎）。
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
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
import { loadHongguoFavs, loadHongguoRecents, pushHongguoRecent, saveHongguoFavs } from "./storage";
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
  { id: "fav", label: "收藏" },
  { id: "recent", label: "最近看" },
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
  onOpenSettings?: () => void;
}) {
  const [status, setStatus] = useState<BuiltinDuanjuStatusInfo | null>(null);
  const [mode, setMode] = useState<HongguoFeedMode>("recommend");
  const [genre, setGenre] = useState<HongguoGenre>("short_play");
  const [filterRows, setFilterRows] = useState<HongguoFilterRow[]>([]);
  const [filters, setFilters] = useState<Record<string, string>>({});
  const [queryInput, setQueryInput] = useState("");
  const [submittedQuery, setSubmittedQuery] = useState("");
  const [items, setItems] = useState<HongguoDramaItem[]>([]);
  const [hasMore, setHasMore] = useState(false);
  const [nextOffset, setNextOffset] = useState(0);
  const [loading, setLoading] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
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

  useEffect(() => {
    if (!active) return;
    void loadList(false);
  }, [active, mode, genre, filters, submittedQuery]);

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

  // 引擎状态变更广播刷新
  useEffect(() => {
    const onChanged = () => {
      void loadList(false);
    };
    window.addEventListener("anibox:duanju-changed", onChanged);
    return () => window.removeEventListener("anibox:duanju-changed", onChanged);
  }, [loadList]);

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
  ) => {
    if (!episodes.length) return;
    const safeIdx = Math.max(0, Math.min(index, episodes.length - 1));
    const nextRecents = pushHongguoRecent({
      series_id: drama.series_id,
      title: metaTitle || drama.title,
      cover: pickDramaCover(drama),
      category: drama.category,
      episode_count: episodes.length,
      score: drama.score != null ? String(drama.score) : undefined,
      lastEpIndex: safeIdx,
    });
    setRecents(nextRecents);
    setActiveDrama(null);
    onPlaySession({
      seriesId: drama.series_id,
      seriesTitle: metaTitle || drama.title,
      initialIndex: safeIdx,
      episodes: episodes.map((ep, i) => ({
        guid: `duanju:${drama.series_id}:${ep.vid}`,
        vid: ep.vid,
        title: formatEpisodeLabel(ep, i),
        episodeNumber: ep.index > 0 ? ep.index : i + 1,
        streamUrl: hongguoStreamUrl(ep.vid),
        prewarmUrl: hongguoPrewarmUrl(ep.vid),
        duration: ep.duration,
      })),
    });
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

  const engineOffline = status !== null && (!status.enabled || !status.running);

  return (
    <div className="hg-root">
      <div className="hg-toolbar">
        <div className="hg-tabs" role="tablist" aria-label="短剧分类">
          {FEED_TABS.map((t) => {
            const on = !submittedQuery && mode === t.id;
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
                }}
              >
                {t.label}
              </button>
            );
          })}
        </div>

        <div className="hg-actions">
          <form
            className="hg-search"
            onSubmit={(e) => {
              e.preventDefault();
              setSubmittedQuery(queryInput.trim());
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
            className={`hg-tool-btn${shareOpen ? " on" : ""}`}
            onClick={() => setShareOpen((v) => !v)}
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

      <div className="hg-scroll">
        {engineOffline && mode !== "fav" && mode !== "recent" ? (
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
                <button type="button" className="hg-tool-btn" onClick={onOpenSettings}>
                  <IcoSettings size={14} />
                  <span>NAS 服务设置</span>
                </button>
              )}
            </div>
          </div>
        ) : loading && visibleItems.length === 0 ? (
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
          <div className="hg-state">{mode === "fav" ? "还没有收藏短剧" : mode === "recent" ? "暂无观看记录" : "暂无匹配内容"}</div>
        ) : (
          <>
            <div className="hg-grid">
              {visibleItems.map((it) => {
                const cover = hongguoImgUrl(pickDramaCover(it));
                const epCount = pickDramaEpisodesCount(it);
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
                      {epCount > 0 && <span className="hg-ep-pill">{epCount}集</span>}
                      {rec && typeof rec.lastEpIndex === "number" && (
                        <span className="hg-resume-pill">看至第{rec.lastEpIndex + 1}集</span>
                      )}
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
                    {(it.category || it.score) && (
                      <div className="hg-card-sub">
                        {it.category ? String(it.category) : ""}
                        {it.score ? ` ${it.score}分` : ""}
                      </div>
                    )}
                  </div>
                );
              })}
            </div>

            {mode !== "fav" && mode !== "recent" && hasMore && (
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
      </div>

      {activeDrama && (
        <HongguoDetailModal
          drama={activeDrama}
          isFav={favSet.has(activeDrama.series_id)}
          lastEpIndex={recentMap.get(activeDrama.series_id)?.lastEpIndex}
          onToggleFav={() => toggleFav(activeDrama)}
          onClose={() => setActiveDrama(null)}
          onSwitchDrama={(next) => setActiveDrama(next)}
          onPlayEpisode={(metaTitle, eps, idx) => handlePlayEpisode(activeDrama, metaTitle, eps, idx)}
        />
      )}
    </div>
  );
}
