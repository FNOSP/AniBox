/* 平台连接卡：Trakt 账号状态/设备流连接/历史同步 + Bangumi 账号状态展示。 */
import { useState } from "react";
import { Link2 as IcoLink, LogOut as IcoLogout, RefreshCw as IcoRefresh } from "lucide-react";
import {
  disconnectTrakt,
  syncTraktHistory,
  type TraktStatus,
  type TraktUserStats,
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
    </section>
  );
}
