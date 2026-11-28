/* 发现页「追剧」页签：合并 Trakt 追剧进度（接着看 / 未看完续播点 / 我的放送日历 / 想看清单）
   与 Bangumi 正在追。未连接 Trakt 时仍展示 Bangumi 正在追，并提供一键设备码授权。 */
import { useCallback, useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  Bookmark as IcoBookmark,
  CalendarDays as IcoCalendar,
  Film as IcoFilm,
  Link2 as IcoLink,
  PlayCircle as IcoPlay,
  RefreshCw as IcoRefresh,
  Tv as IcoTv,
} from "lucide-react";
import { bgmImg, tmdbImg } from "../../../lib/images";
import {
  fetchTraktStatus,
  fetchTraktTracking,
  syncTraktHistory,
  type TraktStatus,
  type TraktTrackingOverview,
} from "../../../lib/trakt";
import { useRefresh } from "../../../hooks/useRefresh";
import type { BgmCalendarItem, TmdbDiscoverItem } from "../../../types";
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

export function TrackingPane({
  active,
  onOpenDetail,
  onOpenBgm,
}: {
  active: boolean;
  onOpenDetail: (it: TmdbDiscoverItem, mediaType: "tv" | "movie") => void;
  onOpenBgm: (it: BgmCalendarItem) => void;
}) {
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

  const openTmdb = (tmdbId: number, title: string, mediaType: "tv" | "movie", year = "", poster = "") => {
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
        backdropPath: "",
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

  return (
    <div className="dhub-scroll">
      <div className="dhub-track-wrap">
        <header className="dhub-track-bar">
          <div className="dhub-track-status">
            <span className={`dhub-dot${status?.connected ? " on" : ""}`} />
            <span className="dhub-track-label">
              {status?.connected
                ? `Trakt 已连接（${status.username || "已授权"}）`
                : "Trakt 未连接"}
            </span>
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

        {/* Trakt 区块 */}
        {status?.connected && (
          <>
            {busy && !data ? (
              <div className="empty">正在拉取 Trakt 追剧数据…</div>
            ) : data ? (
              <>
                {/* 接着看 Up Next */}
                <section className="dhub-sec">
                  <div className="dhub-sec-hd">
                    <IcoPlay size={15} />
                    <h3>接着看</h3>
                    <span className="dhub-sec-cnt">{data.upNext.length}</span>
                  </div>
                  {data.upNext.length === 0 ? (
                    <div className="dhub-empty">暂无待追剧集</div>
                  ) : (
                    <div className="dhub-poster-row">
                      {data.upNext.map((u) => (
                        <button
                          key={`${u.tmdbId}-${u.season}-${u.episode}`}
                          type="button"
                          className="dhub-pcard"
                          onClick={() => openTmdb(u.tmdbId, u.title, "tv", u.year, u.poster)}
                        >
                          <div className="dhub-pcard-img">
                            {u.poster ? (
                              <img src={tmdbImg(u.poster, "w342")} alt="" loading="lazy" draggable={false} />
                            ) : (
                              <IcoFilm size={20} />
                            )}
                            {epTag(u.season, u.episode) && (
                              <span className="dhub-pcard-tag">{epTag(u.season, u.episode)}</span>
                            )}
                          </div>
                          <div className="dhub-pcard-t">{u.title}</div>
                          <div className="dhub-pcard-sub">
                            {u.episodeTitle || (u.aired > 0 ? `已看 ${u.completed}/${u.aired} 集` : `已看 ${u.completed} 次`)}
                          </div>
                        </button>
                      ))}
                    </div>
                  )}
                </section>

                {/* 未看完续播点 Playback */}
                {data.playback.length > 0 && (
                  <section className="dhub-sec">
                    <div className="dhub-sec-hd">
                      <IcoPlay size={15} />
                      <h3>未看完续播点</h3>
                      <span className="dhub-sec-cnt">{data.playback.length}</span>
                    </div>
                    <div className="dhub-pb-grid">
                      {data.playback.map((p) => (
                        <button
                          key={p.id}
                          type="button"
                          className="dhub-pb-card"
                          onClick={() => openTmdb(p.tmdbId, p.title, p.mediaType, "", p.poster)}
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
                        </button>
                      ))}
                    </div>
                  </section>
                )}

                {/* 我的 7 日放送日历 */}
                <section className="dhub-sec">
                  <div className="dhub-sec-hd">
                    <IcoCalendar size={15} />
                    <h3>近期更新日历</h3>
                    <span className="dhub-sec-cnt">{data.calendar.length}</span>
                  </div>
                  {data.calendar.length === 0 ? (
                    <div className="dhub-empty">未来 7 天暂无追更集数</div>
                  ) : (
                    <div className="dhub-cal-list">
                      {data.calendar.map((c, idx) => (
                        <button
                          key={`${c.tmdbId}-${c.season}-${c.episode}-${idx}`}
                          type="button"
                          className="dhub-cal-row"
                          onClick={() => openTmdb(c.tmdbId, c.title, "tv", "", c.poster)}
                        >
                          <span className="dhub-cal-date">{fmtAirDay(c.firstAired)}</span>
                          <span className="dhub-cal-title">{c.title}</span>
                          <span className="dhub-cal-ep">{epTag(c.season, c.episode)}</span>
                          {c.episodeTitle && <span className="dhub-cal-epname">{c.episodeTitle}</span>}
                        </button>
                      ))}
                    </div>
                  )}
                </section>

                {/* 想看清单 Watchlist */}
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
                        <button
                          key={`${w.mediaType}-${w.tmdbId}`}
                          type="button"
                          className="dhub-pcard"
                          onClick={() => openTmdb(w.tmdbId, w.title, w.mediaType, w.year, w.poster)}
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
                      ))}
                    </div>
                  )}
                </section>
              </>
            ) : null}
          </>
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
