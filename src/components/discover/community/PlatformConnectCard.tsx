/* 平台连接卡：Trakt 账号状态/设备流连接/历史同步 + Trakt 观看历史时长排行弹窗 + Bangumi 账号状态。 */
import { useState } from "react";
import { Clock as IcoClock, Link2 as IcoLink, LogOut as IcoLogout, RefreshCw as IcoRefresh, X as IcoX } from "lucide-react";
import {
  disconnectTrakt,
  fetchTraktWatchHistory,
  syncTraktHistory,
  type TraktStatus,
  type TraktUserStats,
  type TraktWatchHistorySummary,
} from "../../../lib/trakt";
import type { BgmAccountState } from "../../../types";

export function PlatformConnectCard({
  traktStatus,
  traktStats,
  bgmAcct,
  onOpenTraktConnect,
  onTraktChanged,
}: {
  traktStatus: TraktStatus | null;
  traktStats: TraktUserStats | null;
  bgmAcct: BgmAccountState;
  onOpenTraktConnect: () => void;
  onTraktChanged: (next: TraktStatus) => void;
}) {
  const [syncBusy, setSyncBusy] = useState(false);
  const [note, setNote] = useState("");
  const [histOpen, setHistOpen] = useState(false);
  const [histBusy, setHistBusy] = useState(false);
  const [histData, setHistData] = useState<TraktWatchHistorySummary | null>(null);
  const [histErr, setHistErr] = useState("");

  const syncHistory = async () => {
    setSyncBusy(true);
    setNote("");
    try {
      const r = await syncTraktHistory();
      setNote(`已同步电影 ${r.addedMovies} 部，剧集 ${r.addedEpisodes} 集`);
    } catch (e) {
      setNote(String(e));
    } finally {
      setSyncBusy(false);
    }
  };

  const disconnect = async () => {
    setNote("");
    try {
      const next = await disconnectTrakt();
      onTraktChanged(next);
    } catch (e) {
      setNote(String(e));
    }
  };

  const openTraktHistory = async () => {
    setHistOpen(true);
    setHistBusy(true);
    setHistErr("");
    try {
      setHistData(await fetchTraktWatchHistory(false));
    } catch (e) {
      setHistErr(String(e));
    } finally {
      setHistBusy(false);
    }
  };

  return (
    <section className="dhub-card">
      <div className="dhub-card-hd">
        <h4>平台连接</h4>
      </div>

      <div className="dhub-conn-list">
        <div className="dhub-conn-row">
          <div className="dhub-conn-info">
            <div className="dhub-conn-name">
              <span className={`dhub-dot${traktStatus?.connected ? " on" : ""}`} />
              <b>Trakt</b>
              {traktStatus?.connected && (
                <span className="dhub-conn-user">{traktStatus.username || "已授权"}</span>
              )}
            </div>
            {traktStatus?.connected && traktStats && (
              <div className="dhub-conn-meta">
                已看电影 {traktStats.watchedMovies} / 剧集 {traktStats.watchedShows} / 播放 {traktStats.totalPlays} 次
              </div>
            )}
          </div>
          <div className="dhub-conn-acts">
            {traktStatus?.connected ? (
              <>
                <button
                  type="button"
                  className="dhub-btn-ghost"
                  onClick={() => void openTraktHistory()}
                  title="查看 Trakt 观看历史与时长排行"
                >
                  <IcoClock size={13} />
                  历史
                </button>
                <button
                  type="button"
                  className="dhub-btn-ghost"
                  disabled={syncBusy}
                  onClick={() => void syncHistory()}
                  title="同步媒体库已识别作品到 Trakt"
                >
                  <IcoRefresh size={13} className={syncBusy ? "hist-sync-spin" : ""} />
                  同步
                </button>
                <button
                  type="button"
                  className="dhub-btn-ghost"
                  onClick={() => void disconnect()}
                  title="断开 Trakt"
                >
                  <IcoLogout size={13} />
                </button>
              </>
            ) : (
              <button
                type="button"
                className="pl-solid pl-h-sm"
                onClick={onOpenTraktConnect}
              >
                <IcoLink size={13} />
                连接
              </button>
            )}
          </div>
        </div>

        <div className="dhub-conn-row">
          <div className="dhub-conn-info">
            <div className="dhub-conn-name">
              <span className={`dhub-dot${bgmAcct.bound ? " on" : ""}`} />
              <b>Bangumi</b>
              <span className="dhub-conn-user">
                {bgmAcct.bound ? bgmAcct.username || "已连接" : "未连接"}
              </span>
            </div>
          </div>
        </div>
      </div>

      {note && <div className="dhub-track-note">{note}</div>}

      {histOpen && (
        <div className="dhub-modal-mask" onClick={(e) => e.target === e.currentTarget && setHistOpen(false)}>
          <div className="dhub-modal dhub-modal-wide" role="dialog" aria-modal="true" aria-label="Trakt 观看历史">
            <div className="dhub-modal-hd">
              <h3>Trakt 观看历史统计</h3>
              <button type="button" className="dhub-icon-btn" onClick={() => setHistOpen(false)} aria-label="关闭">
                <IcoX size={16} />
              </button>
            </div>
            <div className="dhub-modal-body">
              {histBusy && !histData && <div className="empty">正在统计观看记录…</div>}
              {histErr && <div className="set-warn cv2-warn">{histErr}</div>}
              {histData && (
                <>
                  <div className="dhub-kpis dhub-kpis-4">
                    <div className="dhub-kpi">
                      <b>{(histData.totalMinutes / 60).toFixed(1)}</b>
                      <span>估算小时</span>
                    </div>
                    <div className="dhub-kpi">
                      <b>{histData.movies}</b>
                      <span>电影次数</span>
                    </div>
                    <div className="dhub-kpi">
                      <b>{histData.episodes}</b>
                      <span>剧集集数</span>
                    </div>
                    <div className="dhub-kpi">
                      <b>{histData.activeDays}</b>
                      <span>活跃天数</span>
                    </div>
                  </div>
                  <div className="dhub-trakt-toplist">
                    {histData.topTitles.map((t, idx) => (
                      <div key={`${t.title}-${idx}`} className="dhub-trakt-toprow">
                        <span className="dhub-trakt-toprk">{idx + 1}</span>
                        <span className="dhub-trakt-topt">{t.title}</span>
                        <span className="dhub-trakt-topm">
                          {t.plays} 次 {t.minutes > 0 ? `${Math.round(t.minutes / 60)} 小时` : ""}
                        </span>
                      </div>
                    ))}
                    {histData.topTitles.length === 0 && <div className="empty">暂无观看记录</div>}
                  </div>
                </>
              )}
            </div>
          </div>
        </div>
      )}
    </section>
  );
}
