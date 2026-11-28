/* 发现页「追剧模式」（Trakt 闭环 + Bangumi 正在追）：
   · 接着看（per-show progress 下一集 + 在库可播直达 + 「不再继续」联动 hidden/progress_watched）
   · 未看完续播点（已完成集剔除 + 单条移除）
   · 14 日追剧日历（今日 / 即将播出 / 近期已播分组）
   · 想看清单（支持一键取消追剧）
   · Bangumi 正在追封面条 */
import { useCallback, useEffect, useMemo, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  Bookmark as IcoBookmark,
  CalendarDays as IcoCalendar,
  Film as IcoFilm,
  Link2 as IcoLink,
  PlayCircle as IcoPlay,
  RefreshCw as IcoRefresh,
  Tv as IcoTv,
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
import { TraktConnectModal } from "./TraktConnectModal";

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
      setSyncNote(`已同步电影 ${r.addedMovies} 部，剧集 ${r.addedEpisodes} 集`);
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

  const calGroups = useMemo(() => {
    const todayStr = localYmd(new Date());
    const list = data?.calendar ?? [];
    const todayList = list.filter((c) => c.firstAired.slice(0, 10) === todayStr);
    const upcomingList = list.filter((c) => c.firstAired.slice(0, 10) > todayStr);
    const recentList = list.filter((c) => c.firstAired.slice(0, 10) < todayStr);
    return [
      { key: "today", label: "今日更新", items: todayList },
      { key: "upcoming", label: "即将播出", items: upcomingList },
      { key: "recent", label: "近期已播", items: recentList },
    ].filter((g) => g.items.length > 0);
  }, [data?.calendar]);

  return (
    <div className="dhub-scroll">
      <div className="dhub-track-wrap">
        <header className="dhub-track-bar">
          <div className="dhub-track-status">
            <span className={`dhub-dot${status?.connected ? " on" : ""}`} />
            <span className="dhub-track-label">
              {status?.connected
                ? `Trakt 追剧模式已开启（${status.username || "已授权"}）`
                : "Trakt 未连接"}
            </span>
            {status?.connected && (
              <span className="dhub-muted">播放进度自动打点（≥92% 标记已看）</span>
            )}
            {syncNote && <span className="dhub-track-note">{syncNote}</span>}
          </div>
          <div className="dhub-track-acts">
            {status?.connected ? (
              <>
                <button
                  type="button"
                  className="dhub-btn-ghost"
                  disabled={syncBusy || busy}
                  onClick={() => void runHistorySync()}
                >
                  同步库内记录
                </button>
                <button
                  type="button"
                  className="dhub-btn-ghost"
                  disabled={busy}
                  onClick={() => void loadAll(true)}
                >
                  <IcoRefresh size={13} className={busy ? "hist-sync-spin" : ""} />
                  刷新
                </button>
              </>
            ) : (
              <button
                type="button"
                className="pl-solid pl-h-sm"
                onClick={() => setConnectOpen(true)}
              >
                <IcoLink size={13} />
                连接 Trakt
              </button>
            )}
          </div>
        </header>

        {err && <div className="set-warn cv2-warn">{err}</div>}

        {/* Trakt 追剧主区 */}
        {status?.connected && (
          <>
            {busy && !data ? (
              <div className="empty">正在同步 Trakt 追剧进度…</div>
            ) : data ? (
              <>
                {/* 接着看（Polaris 16:9 横卡样式 + 进度条 + 在库标 + 不再继续） */}
                <section className="dhub-sec">
                  <div className="dhub-sec-hd">
                    <IcoPlay size={15} />
                    <h3>接着看</h3>
                    <span className="dhub-sec-cnt">{data.upNext.length}</span>
                  </div>
                  {data.upNext.length === 0 ? (
                    <div className="dhub-empty">暂无待追剧集</div>
                  ) : (
                    <div className="dhub-up-grid">
                      {data.upNext.map((u) => {
                        const img = tmdbImg(u.backdropPath || u.poster, "w780");
                        const inLib = !!resolveLibItem(lib.byTitle, u.title);
                        const pct = u.aired > 0 ? Math.min(100, Math.round((u.completed / u.aired) * 100)) : 0;
                        return (
                          <div
                            key={`${u.tmdbId}-${u.season}-${u.episode}`}
                            className="dhub-up-card"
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
                            <div className="dhub-up-art">
                              {img ? (
                                <img src={img} alt="" loading="lazy" draggable={false} />
                              ) : (
                                <IcoFilm size={22} />
                              )}
                              {epTag(u.season, u.episode) && (
                                <span className="dhub-up-ep">{epTag(u.season, u.episode)}</span>
                              )}
                              {inLib && <span className="pdisc-lib-tag">已在库</span>}
                              <button
                                type="button"
                                className="dhub-up-dismiss"
                                title="不再继续（从继续追剧隐藏）"
                                aria-label="不再继续"
                                onClick={(e) => {
                                  e.stopPropagation();
                                  void dismissUpNext(u.tmdbId);
                                }}
                              >
                                <IcoX size={13} />
                              </button>
                              <div className="dhub-up-info">
                                <div className="dhub-up-title">{u.title}</div>
                                <div className="dhub-up-sub">
                                  {u.episodeTitle ||
                                    (u.aired > 0 ? `已看 ${u.completed}/${u.aired} 集` : `已看 ${u.completed} 次`)}
                                </div>
                              </div>
                              {u.aired > 0 && (
                                <div className="dhub-up-prog">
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

                {/* 未看完续播点 */}
                {data.playback.length > 0 && (
                  <section className="dhub-sec">
                    <div className="dhub-sec-hd">
                      <IcoPlay size={15} />
                      <h3>未看完续播点</h3>
                      <span className="dhub-sec-cnt">{data.playback.length}</span>
                    </div>
                    <div className="dhub-pb-grid">
                      {data.playback.map((p) => (
                        <div
                          key={p.id}
                          className="dhub-pb-card"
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
                          <div className="dhub-pb-poster">
                            {p.poster ? (
                              <img src={tmdbImg(p.poster, "w185")} alt="" loading="lazy" draggable={false} />
                            ) : (
                              <IcoFilm size={18} />
                            )}
                          </div>
                          <div className="dhub-pb-info">
                            <div className="dhub-pb-title">{p.title}</div>
                            <div className="dhub-pb-sub">
                              {p.mediaType === "tv" ? epTag(p.season, p.episode) : "电影"}
                              {p.episodeTitle ? ` ${p.episodeTitle}` : ""}
                            </div>
                            <div className="dhub-pb-bar">
                              <span style={{ width: `${Math.min(100, Math.max(2, Math.round(p.progress)))}%` }} />
                            </div>
                          </div>
                          <span className="dhub-pb-pct">{Math.round(p.progress)}%</span>
                          <button
                            type="button"
                            className="dhub-icon-btn"
                            title="移除续播点"
                            aria-label="移除续播点"
                            onClick={(e) => {
                              e.stopPropagation();
                              void dismissPlayback(p.id);
                            }}
                          >
                            <IcoX size={13} />
                          </button>
                        </div>
                      ))}
                    </div>
                  </section>
                )}

                {/* 14 日追剧日历 */}
                <section className="dhub-sec">
                  <div className="dhub-sec-hd">
                    <IcoCalendar size={15} />
                    <h3>追剧放送日历</h3>
                    <span className="dhub-sec-cnt">{data.calendar.length}</span>
                  </div>
                  {calGroups.length === 0 ? (
                    <div className="dhub-empty">近 14 天暂无追更集数</div>
                  ) : (
                    <div className="dhub-cal-groups">
                      {calGroups.map((grp) => (
                        <div key={grp.key} className="dhub-cal-grp">
                          <div className="dhub-cal-grphd">{grp.label}</div>
                          <div className="dhub-cal-list">
                            {grp.items.map((c, idx) => (
                              <button
                                key={`${c.tmdbId}-${c.season}-${c.episode}-${idx}`}
                                type="button"
                                className="dhub-cal-row"
                                onClick={() =>
                                  openEntry(c.tmdbId, c.title, "tv", "", c.poster, c.backdropPath || "")
                                }
                              >
                                <span className="dhub-cal-date">{fmtAirDay(c.firstAired)}</span>
                                <span className="dhub-cal-title">{c.title}</span>
                                <span className="dhub-cal-ep">{epTag(c.season, c.episode)}</span>
                                {c.episodeTitle && <span className="dhub-cal-epname">{c.episodeTitle}</span>}
                              </button>
                            ))}
                          </div>
                        </div>
                      ))}
                    </div>
                  )}
                </section>

                {/* 想看清单 */}
                <section className="dhub-sec">
                  <div className="dhub-sec-hd">
                    <IcoBookmark size={15} />
                    <h3>想看清单</h3>
                    <span className="dhub-sec-cnt">{data.watchlist.length}</span>
                  </div>
                  {data.watchlist.length === 0 ? (
                    <div className="dhub-empty">清单为空</div>
                  ) : (
                    <div className="dhub-poster-row">
                      {data.watchlist.map((w) => (
                        <div key={`${w.mediaType}-${w.tmdbId}`} className="dhub-pcard-wrap">
                          <button
                            type="button"
                            className="dhub-pcard"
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
                          >
                            <div className="dhub-pcard-img">
                              {w.poster ? (
                                <img src={tmdbImg(w.poster, "w342")} alt="" loading="lazy" draggable={false} />
                              ) : (
                                <IcoFilm size={20} />
                              )}
                              <span className="dhub-pcard-tag">{w.mediaType === "movie" ? "电影" : "剧集"}</span>
                            </div>
                            <div className="dhub-pcard-t">{w.title}</div>
                            {w.year && <div className="dhub-pcard-sub">{w.year}</div>}
                          </button>
                          <button
                            type="button"
                            className="dhub-wl-rm"
                            title="移出想看清单"
                            aria-label="移出想看清单"
                            onClick={() => void removeWatchlist(w.mediaType, w.tmdbId)}
                          >
                            <IcoX size={12} />
                          </button>
                        </div>
                      ))}
                    </div>
                  )}
                </section>
              </>
            ) : null}
          </>
        )}

        {/* Bangumi 正在追 */}
        {bgmWatch.length > 0 && (
          <section className="dhub-sec">
            <div className="dhub-sec-hd">
              <IcoTv size={15} />
              <h3>Bangumi 正在追</h3>
              <span className="dhub-sec-cnt">{bgmWatch.length}</span>
            </div>
            <div className="dhub-poster-row">
              {bgmWatch.map((w) => (
                <button
                  key={w.id}
                  type="button"
                  className="dhub-pcard"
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
                >
                  <div className="dhub-pcard-img">
                    {w.cover ? (
                      <img src={bgmImg(w.cover)} alt="" loading="lazy" draggable={false} />
                    ) : (
                      <IcoFilm size={20} />
                    )}
                  </div>
                  <div className="dhub-pcard-t">{w.name}</div>
                </button>
              ))}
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
