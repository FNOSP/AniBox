/* 发现页「追剧模式」（Polaris 风格 UI 对齐）：
   · 顶部环境光总览横幅（采样首部追剧作品剧照 + 状态胶囊 + 同步/声波刷新）
   · 「接着看」Polaris 16:9.2 横向书架（集数进度条 + 在库可播直达 + 「不再继续」隐藏防复活）
   · 「未看完续播点」横向书架（已完成集自动剔除 + 单条清除）
   · 「Bangumi 正在追」Polaris .pdisc-pc 渐变海报书架
   · 「追剧放送日历」深色图表卡 + PolarisSegmented 分段切换（全部｜今日｜即将播出｜近期已播）
   · 「想看清单」Polaris 环境光书架 + PolarisSegmented（全部｜剧集｜电影） */
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  ChevronLeft as IcoLeft,
  ChevronRight as IcoRight,
  Film as IcoFilm,
  Link2 as IcoLink,
  RefreshCw as IcoRefresh,
  X as IcoX,
} from "lucide-react";
import { bgmImg, tmdbImg } from "../../../lib/images";
import {
  dismissTraktContinue,
  fetchTraktStatus,
  fetchTraktTracking,
  syncTraktHistory,
  toggleTraktWatch,
  type TraktStatus,
  type TraktTrackingOverview,
} from "../../../lib/trakt";
import { resolveLibItem, useLibIndex } from "../../../hooks/useLibIndex";
import { useRefresh } from "../../../hooks/useRefresh";
import type { BgmCalendarItem, MediaItem, TmdbDiscoverItem } from "../../../types";
import type { BgmWatchCover } from "../BgmAccountCard";
import { PolarisSegmented } from "../polaris/PolarisSegmented";
import { TraktConnectModal } from "./TraktConnectModal";

type CalFilter = "all" | "today" | "upcoming" | "recent";
type WlFilter = "all" | "tv" | "movie";

function epTag(season: number, episode: number): string {
  if (!season && !episode) return "";
  return `S${String(season).padStart(2, "0")}E${String(episode).padStart(2, "0")}`;
}

function fmtAirDay(iso: string): string {
  if (!iso) return "";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso.slice(0, 10);
  const wds = ["周日", "周一", "周二", "周三", "周四", "周五", "周六"];
  return `${d.getMonth() + 1}月${d.getDate()}日 ${wds[d.getDay()]}`;
}

function localYmd(d: Date): string {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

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
  const [status, setStatus] = useState<TraktStatus | null>(null);
  const [data, setData] = useState<TraktTrackingOverview | null>(null);
  const [bgmWatch, setBgmWatch] = useState<BgmWatchCover[]>([]);
  const [busy, setBusy] = useState(false);
  const [syncBusy, setSyncBusy] = useState(false);
  const [syncNote, setSyncNote] = useState("");
  const [err, setErr] = useState("");
  const [connectOpen, setConnectOpen] = useState(false);
  const [calFilter, setCalFilter] = useState<CalFilter>("all");
  const [wlFilter, setWlFilter] = useState<WlFilter>("all");

  const upShelfRef = useRef<HTMLDivElement | null>(null);
  const pbShelfRef = useRef<HTMLDivElement | null>(null);
  const bgmShelfRef = useRef<HTMLDivElement | null>(null);
  const wlShelfRef = useRef<HTMLDivElement | null>(null);

  const { tick: refreshTick, reportBusy } = useRefresh();
  const [lastTick, setLastTick] = useState(refreshTick);

  const loadAll = useCallback(async (force = false) => {
    setBusy(true);
    setErr("");
    try {
      const [st, bgm] = await Promise.all([
        fetchTraktStatus().catch(() => null),
        invoke<{ items?: BgmWatchCover[] }>("bgm_watching_covers", { limit: 18 }).catch(() => ({ items: [] })),
      ]);
      setBgmWatch(Array.isArray(bgm?.items) ? bgm.items : []);
      if (st) {
        setStatus(st);
        if (st.connected) {
          const ov = await fetchTraktTracking(force);
          setData(ov);
        } else {
          setData(null);
        }
      }
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  }, []);

  useEffect(() => {
    if (!active) return;
    void loadAll(false);
  }, [active, loadAll]);

  useEffect(() => {
    if (!active || refreshTick === lastTick) return;
    setLastTick(refreshTick);
    reportBusy("tracking", true);
    void loadAll(true).finally(() => reportBusy("tracking", false));
  }, [active, refreshTick, lastTick, loadAll, reportBusy]);

  const openEntry = (
    tmdbId: number,
    title: string,
    mediaType: "tv" | "movie",
    year = "",
    poster = "",
    backdropPath = "",
  ) => {
    const hit = resolveLibItem(lib.byTitle, title);
    if (hit) {
      onOpenLib(hit);
      return;
    }
    if (!tmdbId) return;
    onOpenDetail(
      {
        tmdbId,
        title,
        originalTitle: "",
        year,
        date: "",
        state: "airing",
        rating: 0,
        votes: 0,
        popularity: 0,
        poster,
        backdropPath,
        genres: [],
        overview: "",
      },
      mediaType,
    );
  };

  const runHistorySync = async () => {
    setSyncBusy(true);
    setSyncNote("");
    try {
      const r = await syncTraktHistory();
      setSyncNote(`已同步电影 ${r.addedMovies} 部 剧集 ${r.addedEpisodes} 集`);
      await loadAll(true);
    } catch (e) {
      setSyncNote(String(e));
    } finally {
      setSyncBusy(false);
    }
  };

  const dismissUpNext = async (tmdbId: number) => {
    if (!data) return;
    const pbIds = data.playback.filter((p) => p.tmdbId === tmdbId).map((p) => p.id);
    setData({
      ...data,
      upNext: data.upNext.filter((u) => u.tmdbId !== tmdbId),
      playback: data.playback.filter((p) => p.tmdbId !== tmdbId),
    });
    try {
      await dismissTraktContinue(pbIds, tmdbId);
    } catch (e) {
      setErr(String(e));
    }
  };

  const dismissPlayback = async (playbackId: number) => {
    if (!data) return;
    setData({
      ...data,
      playback: data.playback.filter((p) => p.id !== playbackId),
    });
    try {
      await dismissTraktContinue([playbackId]);
    } catch (e) {
      setErr(String(e));
    }
  };

  const removeWatchlist = async (mediaType: "tv" | "movie", tmdbId: number) => {
    if (!data) return;
    setData({
      ...data,
      watchlist: data.watchlist.filter((w) => !(w.mediaType === mediaType && w.tmdbId === tmdbId)),
    });
    try {
      await toggleTraktWatch(mediaType, tmdbId, false);
    } catch (e) {
      setErr(String(e));
    }
  };

  const filteredCalendar = useMemo(() => {
    const todayStr = localYmd(new Date());
    const list = data?.calendar ?? [];
    if (calFilter === "today") return list.filter((c) => c.firstAired.slice(0, 10) === todayStr);
    if (calFilter === "upcoming") return list.filter((c) => c.firstAired.slice(0, 10) > todayStr);
    if (calFilter === "recent") return list.filter((c) => c.firstAired.slice(0, 10) < todayStr);
    return list;
  }, [data?.calendar, calFilter]);

  const filteredWatchlist = useMemo(() => {
    const list = data?.watchlist ?? [];
    if (wlFilter === "all") return list;
    return list.filter((w) => w.mediaType === wlFilter);
  }, [data?.watchlist, wlFilter]);

  // 顶部环境光横幅主视觉图：优先首部接着看剧照 → 首部续播点 → 想看清单 → BGM 封面
  const heroArt = useMemo(() => {
    const up = data?.upNext.find((x) => x.backdropPath || x.poster);
    if (up) return tmdbImg(up.backdropPath || up.poster, "w1280");
    const pb = data?.playback.find((x) => x.backdropPath || x.poster);
    if (pb) return tmdbImg(pb.backdropPath || pb.poster, "w1280");
    const wl = data?.watchlist.find((x) => x.backdropPath || x.poster);
    if (wl) return tmdbImg(wl.backdropPath || wl.poster, "w1280");
    const bg = bgmWatch.find((x) => x.cover);
    return bg ? bgmImg(bg.cover) : "";
  }, [data, bgmWatch]);

  const wlBgArt = useMemo(() => {
    const first = filteredWatchlist.find((x) => x.backdropPath || x.poster);
    return first ? tmdbImg(first.backdropPath || first.poster, "w780") : "";
  }, [filteredWatchlist]);

  return (
    <div className="dhub-scroll pdisc-scroll">
      <div className="pdisc-flow ptrack-flow">
        {/* Polaris 环境光追剧模式总览横幅 */}
        <header className="ptrack-hero">
          {heroArt && (
            <div
              className="ptrack-hero-bg"
              style={{ backgroundImage: `url('${heroArt}')` }}
              aria-hidden="true"
            />
          )}
          <div className="ptrack-hero-body">
            <div className="ptrack-hero-left">
              <div className="ptrack-hero-kicker">
                <span className={`dhub-dot${status?.connected ? " on" : ""}`} />
                <span>
                  {status?.connected
                    ? `Trakt 追剧模式 ${status.username || "已授权"}`
                    : "Trakt 追剧模式未连接"}
                </span>
              </div>
              <h2 className="ptrack-hero-title">我的追剧进度</h2>
              <div className="ptrack-hero-stats">
                {status?.connected && data ? (
                  <>
                    <span className="ptrack-stat-pill">
                      <b>{data.upNext.length}</b> 部待追
                    </span>
                    <span className="ptrack-stat-pill">
                      <b>{data.playback.length}</b> 个续播点
                    </span>
                    <span className="ptrack-stat-pill">
                      <b>{data.calendar.length}</b> 集近期更新
                    </span>
                    <span className="ptrack-stat-pill">
                      <b>{data.watchlist.length}</b> 部想看
                    </span>
                  </>
                ) : (
                  <span className="ptrack-stat-pill">
                    播放进度自动同步（≥92% 标记已看）
                  </span>
                )}
                {bgmWatch.length > 0 && (
                  <span className="ptrack-stat-pill">
                    Bangumi 在追 <b>{bgmWatch.length}</b> 部
                  </span>
                )}
              </div>
              {syncNote && <div className="ptrack-hero-note">{syncNote}</div>}
            </div>

            <div className="ptrack-hero-acts">
              {status?.connected ? (
                <>
                  <button
                    type="button"
                    className="pdisc-mq-btn-ghost"
                    disabled={syncBusy || busy}
                    onClick={() => void runHistorySync()}
                  >
                    <IcoRefresh size={14} className={syncBusy ? "hist-sync-spin" : ""} />
                    同步库内记录
                  </button>
                  <button
                    type="button"
                    className={`pdisc-refresh-btn ptrk-light-wave${busy ? " loading" : ""}`}
                    title="刷新追剧数据"
                    aria-label="刷新追剧数据"
                    onClick={() => void loadAll(true)}
                  >
                    <i className="wave-bar" />
                    <i className="wave-bar" />
                    <i className="wave-bar" />
                    <i className="wave-bar" />
                  </button>
                </>
              ) : (
                <button
                  type="button"
                  className="pdisc-mq-btn"
                  onClick={() => setConnectOpen(true)}
                >
                  <IcoLink size={15} />
                  连接 Trakt
                </button>
              )}
            </div>
          </div>
        </header>

        {err && <div className="set-warn cv2-warn">{err}</div>}

        {/* Trakt 追剧主体 */}
        {status?.connected && (
          <>
            {busy && !data ? (
              <section className="pdisc-mod">
                <div className="pdisc-head">
                  <h3 className="pdisc-title">接着看</h3>
                </div>
                <div className="pdisc-shelf">
                  {Array.from({ length: 4 }).map((_, i) => (
                    <div key={i} className="ptrack-up-card ptrack-skel" aria-hidden="true" />
                  ))}
                </div>
              </section>
            ) : data ? (
              <>
                {/* 1. 接着看 Polaris 横向书架 */}
                <section className="pdisc-mod">
                  <div className="pdisc-head">
                    <h3 className="pdisc-title">接着看</h3>
                    <span className="dhub-sec-cnt">{data.upNext.length} 部</span>
                    <span className="pdisc-head-sp" />
                    <div className="pdisc-arrows">
                      <button
                        type="button"
                        className="pdisc-arrow"
                        onClick={() => upShelfRef.current?.scrollBy({ left: -600, behavior: "smooth" })}
                        aria-label="向左滚动"
                      >
                        <IcoLeft size={16} />
                      </button>
                      <button
                        type="button"
                        className="pdisc-arrow"
                        onClick={() => upShelfRef.current?.scrollBy({ left: 600, behavior: "smooth" })}
                        aria-label="向右滚动"
                      >
                        <IcoRight size={16} />
                      </button>
                    </div>
                  </div>
                  {data.upNext.length === 0 ? (
                    <div className="dhub-empty">暂无待追剧集</div>
                  ) : (
                    <div ref={upShelfRef} className="pdisc-shelf is-swap">
                      {data.upNext.map((u, i) => {
                        const img = tmdbImg(u.backdropPath || u.poster, "w780");
                        const inLib = !!resolveLibItem(lib.byTitle, u.title);
                        const pct = u.aired > 0 ? Math.min(100, Math.round((u.completed / u.aired) * 100)) : 0;
                        return (
                          <div
                            key={`${u.tmdbId}-${u.season}-${u.episode}`}
                            className="ptrack-up-card"
                            style={{ ["--i" as string]: i }}
                            role="button"
                            tabIndex={0}
                            onClick={() =>
                              openEntry(u.tmdbId, u.title, "tv", u.year, u.poster, u.backdropPath || "")
                            }
                            onKeyDown={(e) => {
                              if (e.key === "Enter" || e.key === " ") {
                                e.preventDefault();
                                openEntry(u.tmdbId, u.title, "tv", u.year, u.poster, u.backdropPath || "");
                              }
                            }}
                          >
                            <div className="ptrack-up-art">
                              {img ? (
                                <img src={img} alt="" loading="lazy" draggable={false} />
                              ) : (
                                <span className="pdisc-ph"><IcoFilm size={22} /></span>
                              )}
                              {epTag(u.season, u.episode) && (
                                <span className="ptrack-ep-tag">{epTag(u.season, u.episode)}</span>
                              )}
                              {inLib && <span className="pdisc-lib-tag">已在库</span>}
                              <button
                                type="button"
                                className="ptrack-dismiss"
                                title="不再继续"
                                aria-label="不再继续"
                                onClick={(e) => {
                                  e.stopPropagation();
                                  void dismissUpNext(u.tmdbId);
                                }}
                              >
                                <IcoX size={13} />
                              </button>
                              <div className="ptrack-up-info">
                                <div className="ptrack-up-title">{u.title}</div>
                                <div className="ptrack-up-sub">
                                  {u.episodeTitle ||
                                    (u.aired > 0 ? `已看 ${u.completed}/${u.aired} 集` : `已看 ${u.completed} 次`)}
                                </div>
                              </div>
                              {u.aired > 0 && (
                                <div className="ptrack-prog">
                                  <span style={{ width: `${pct}%` }} />
                                </div>
                              )}
                            </div>
                          </div>
                        );
                      })}
                    </div>
                  )}
                </section>

                {/* 2. 未看完续播点 */}
                {data.playback.length > 0 && (
                  <section className="pdisc-mod">
                    <div className="pdisc-head">
                      <h3 className="pdisc-title">未看完续播点</h3>
                      <span className="dhub-sec-cnt">{data.playback.length} 项</span>
                      <span className="pdisc-head-sp" />
                      <div className="pdisc-arrows">
                        <button
                          type="button"
                          className="pdisc-arrow"
                          onClick={() => pbShelfRef.current?.scrollBy({ left: -540, behavior: "smooth" })}
                          aria-label="向左滚动"
                        >
                          <IcoLeft size={16} />
                        </button>
                        <button
                          type="button"
                          className="pdisc-arrow"
                          onClick={() => pbShelfRef.current?.scrollBy({ left: 540, behavior: "smooth" })}
                          aria-label="向右滚动"
                        >
                          <IcoRight size={16} />
                        </button>
                      </div>
                    </div>
                    <div ref={pbShelfRef} className="pdisc-shelf is-swap">
                      {data.playback.map((p, i) => {
                        const img = tmdbImg(p.backdropPath || p.poster, "w780");
                        const pct = Math.min(100, Math.max(2, Math.round(p.progress)));
                        return (
                          <div
                            key={p.id}
                            className="ptrack-up-card"
                            style={{ ["--i" as string]: i }}
                            role="button"
                            tabIndex={0}
                            onClick={() =>
                              openEntry(p.tmdbId, p.title, p.mediaType, "", p.poster, p.backdropPath || "")
                            }
                            onKeyDown={(e) => {
                              if (e.key === "Enter" || e.key === " ") {
                                e.preventDefault();
                                openEntry(p.tmdbId, p.title, p.mediaType, "", p.poster, p.backdropPath || "");
                              }
                            }}
                          >
                            <div className="ptrack-up-art">
                              {img ? (
                                <img src={img} alt="" loading="lazy" draggable={false} />
                              ) : (
                                <span className="pdisc-ph"><IcoFilm size={22} /></span>
                              )}
                              <span className="ptrack-ep-tag">{pct}%</span>
                              <button
                                type="button"
                                className="ptrack-dismiss"
                                title="移除续播点"
                                aria-label="移除续播点"
                                onClick={(e) => {
                                  e.stopPropagation();
                                  void dismissPlayback(p.id);
                                }}
                              >
                                <IcoX size={13} />
                              </button>
                              <div className="ptrack-up-info">
                                <div className="ptrack-up-title">{p.title}</div>
                                <div className="ptrack-up-sub">
                                  {p.mediaType === "tv" ? epTag(p.season, p.episode) : "电影"}
                                  {p.episodeTitle ? ` ${p.episodeTitle}` : ""}
                                </div>
                              </div>
                              <div className="ptrack-prog">
                                <span style={{ width: `${pct}%` }} />
                              </div>
                            </div>
                          </div>
                        );
                      })}
                    </div>
                  </section>
                )}

                {/* 3. 14 日追剧日历（Polaris 深色图表卡 + 分段切换） */}
                <section className="ptrack-cal-card">
                  <div className="pdisc-head ptrk-cal-head">
                    <h3 className="pdisc-title">追剧放送日历</h3>
                    <PolarisSegmented<CalFilter>
                      options={[
                        { key: "all", label: "全部" },
                        { key: "today", label: "今日" },
                        { key: "upcoming", label: "即将播出" },
                        { key: "recent", label: "近期已播" },
                      ]}
                      value={calFilter}
                      onChange={setCalFilter}
                      ariaLabel="日历筛选"
                    />
                    <span className="pdisc-head-sp" />
                    <span className="ptrack-cal-cnt">{filteredCalendar.length} 集</span>
                  </div>

                  {filteredCalendar.length === 0 ? (
                    <div className="pdisc-chart-empty">当前筛选暂无更新剧集</div>
                  ) : (
                    <div key={calFilter} className="ptrack-cal-grid is-swap">
                      {filteredCalendar.map((c, idx) => {
                        const p = tmdbImg(c.poster, "w185");
                        return (
                          <div
                            key={`${c.tmdbId}-${c.season}-${c.episode}-${idx}`}
                            className="pdisc-cr ptrack-cr"
                            role="button"
                            tabIndex={0}
                            onClick={() =>
                              openEntry(c.tmdbId, c.title, "tv", "", c.poster, c.backdropPath || "")
                            }
                            onKeyDown={(e) => {
                              if (e.key === "Enter" || e.key === " ") {
                                e.preventDefault();
                                openEntry(c.tmdbId, c.title, "tv", "", c.poster, c.backdropPath || "");
                              }
                            }}
                          >
                            <span className="pdisc-cr-p">
                              {p ? <img src={p} alt="" loading="lazy" draggable={false} /> : <IcoFilm size={14} />}
                            </span>
                            <div className="pdisc-cr-t">
                              <b>{c.title}</b>
                              <small>
                                {fmtAirDay(c.firstAired)}
                                {c.episodeTitle ? ` ${c.episodeTitle}` : ""}
                              </small>
                            </div>
                            <span className="ptrack-cr-ep">{epTag(c.season, c.episode)}</span>
                          </div>
                        );
                      })}
                    </div>
                  )}
                </section>

                {/* 4. 想看清单（Polaris 环境光书架 + 类型分段） */}
                <section className="pdisc-amb">
                  {wlBgArt && (
                    <div
                      key={wlBgArt}
                      className="pdisc-amb-bg is-on"
                      style={{ backgroundImage: `url('${wlBgArt}')` }}
                      aria-hidden="true"
                    />
                  )}
                  <div className="pdisc-head">
                    <h3 className="pdisc-title">想看清单</h3>
                    <PolarisSegmented<WlFilter>
                      options={[
                        { key: "all", label: "全部" },
                        { key: "tv", label: "剧集" },
                        { key: "movie", label: "电影" },
                      ]}
                      value={wlFilter}
                      onChange={setWlFilter}
                      ariaLabel="想看清单类型"
                    />
                    <span className="pdisc-head-sp" />
                    <div className="pdisc-arrows">
                      <button
                        type="button"
                        className="pdisc-arrow"
                        onClick={() => wlShelfRef.current?.scrollBy({ left: -600, behavior: "smooth" })}
                        aria-label="向左滚动"
                      >
                        <IcoLeft size={16} />
                      </button>
                      <button
                        type="button"
                        className="pdisc-arrow"
                        onClick={() => wlShelfRef.current?.scrollBy({ left: 600, behavior: "smooth" })}
                        aria-label="向右滚动"
                      >
                        <IcoRight size={16} />
                      </button>
                    </div>
                  </div>
                  {filteredWatchlist.length === 0 ? (
                    <div className="pdisc-chart-empty">当前清单为空</div>
                  ) : (
                    <div ref={wlShelfRef} key={wlFilter} className="pdisc-shelf pdisc-shelf--poster is-swap">
                      {filteredWatchlist.map((w, i) => {
                        const poster = tmdbImg(w.poster, "w342");
                        const inLib = !!resolveLibItem(lib.byTitle, w.title);
                        return (
                          <div
                            key={`${w.mediaType}-${w.tmdbId}`}
                            className="pdisc-pc ptrack-wl-card"
                            style={{ ["--i" as string]: i }}
                            role="button"
                            tabIndex={0}
                            onClick={() =>
                              openEntry(
                                w.tmdbId,
                                w.title,
                                w.mediaType,
                                w.year,
                                w.poster,
                                w.backdropPath || "",
                              )
                            }
                            onKeyDown={(e) => {
                              if (e.key === "Enter" || e.key === " ") {
                                e.preventDefault();
                                openEntry(
                                  w.tmdbId,
                                  w.title,
                                  w.mediaType,
                                  w.year,
                                  w.poster,
                                  w.backdropPath || "",
                                );
                              }
                            }}
                          >
                            <div className="pdisc-pc-art">
                              {poster ? (
                                <img src={poster} alt="" loading="lazy" draggable={false} />
                              ) : (
                                <span className="pdisc-ph"><IcoFilm size={22} /></span>
                              )}
                              {inLib && <span className="pdisc-lib-tag">已在库</span>}
                              <button
                                type="button"
                                className="ptrack-dismiss"
                                title="移出想看清单"
                                aria-label="移出想看清单"
                                onClick={(e) => {
                                  e.stopPropagation();
                                  void removeWatchlist(w.mediaType, w.tmdbId);
                                }}
                              >
                                <IcoX size={13} />
                              </button>
                              <div className="pdisc-pc-info">
                                <b>{w.title}</b>
                                <small>{w.year ? `${w.year} 年` : w.mediaType === "movie" ? "电影" : "剧集"}</small>
                              </div>
                            </div>
                          </div>
                        );
                      })}
                    </div>
                  )}
                </section>
              </>
            ) : null}
          </>
        )}

        {/* Bangumi 正在追（Polaris 渐变海报书架） */}
        {bgmWatch.length > 0 && (
          <section className="pdisc-mod">
            <div className="pdisc-head">
              <h3 className="pdisc-title">Bangumi 正在追</h3>
              <span className="dhub-sec-cnt">{bgmWatch.length} 部</span>
              <span className="pdisc-head-sp" />
              <div className="pdisc-arrows">
                <button
                  type="button"
                  className="pdisc-arrow"
                  onClick={() => bgmShelfRef.current?.scrollBy({ left: -600, behavior: "smooth" })}
                  aria-label="向左滚动"
                >
                  <IcoLeft size={16} />
                </button>
                <button
                  type="button"
                  className="pdisc-arrow"
                  onClick={() => bgmShelfRef.current?.scrollBy({ left: 600, behavior: "smooth" })}
                  aria-label="向右滚动"
                >
                  <IcoRight size={16} />
                </button>
              </div>
            </div>
            <div ref={bgmShelfRef} className="pdisc-shelf is-swap">
              {bgmWatch.map((w, i) => {
                const inLib = !!resolveLibItem(lib.byTitle, w.name);
                return (
                  <div
                    key={w.id}
                    className="pdisc-pc"
                    style={{ ["--i" as string]: i }}
                    role="button"
                    tabIndex={0}
                    onClick={() =>
                      onOpenBgm({
                        id: w.id,
                        type: 2,
                        name: w.name,
                        name_cn: w.name,
                        air_date: "",
                        votes: 0,
                        doing: 0,
                        cover: w.cover,
                      })
                    }
                    onKeyDown={(e) => {
                      if (e.key === "Enter" || e.key === " ") {
                        e.preventDefault();
                        onOpenBgm({
                          id: w.id,
                          type: 2,
                          name: w.name,
                          name_cn: w.name,
                          air_date: "",
                          votes: 0,
                          doing: 0,
                          cover: w.cover,
                        });
                      }
                    }}
                  >
                    <div className="pdisc-pc-art">
                      {w.cover ? (
                        <img src={bgmImg(w.cover)} alt="" loading="lazy" draggable={false} />
                      ) : (
                        <span className="pdisc-ph"><IcoFilm size={22} /></span>
                      )}
                      {inLib && <span className="pdisc-lib-tag">已在库</span>}
                      <div className="pdisc-pc-info">
                        <b>{w.name}</b>
                        <small>正在追番</small>
                      </div>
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
            void loadAll(true);
          }}
          onClose={() => setConnectOpen(false)}
        />
      )}
    </div>
  );
}
