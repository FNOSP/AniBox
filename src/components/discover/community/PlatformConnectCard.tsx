/* 平台连接卡（个人数据面板）：
   · Trakt 状态 / 历史统计 / 实时进度同步 / 退出
   · Bangumi 状态 / 在看·想看·看过统计 / 登录 / 同步 / 设置 / 退出 */
import { useState } from "react";
import {
  Clock as IcoClock,
  Link2 as IcoLink,
  LogOut as IcoLogout,
  RefreshCw as IcoRefresh,
  Settings as IcoSettings,
} from "lucide-react";
import { disconnectTrakt, type TraktStatus, type TraktUserStats } from "../../../lib/trakt";
import type { BgmAccountState } from "../../../types";
import type { BgmCollectStats } from "../BgmAccountCard";
import { BgmSettingsModal } from "../tracking/BgmSettingsModal";
import { TraktHistoryModal } from "../tracking/TraktHistoryModal";
import { useBgmSyncActions, useTraktHistorySync } from "../tracking/usePlatformSync";

export function PlatformConnectCard({
  traktStatus,
  traktStats,
  bgmAcct,
  bgmStats,
  onOpenTraktConnect,
  onTraktChanged,
  onBgmChanged,
  onAfterSync,
}: {
  traktStatus: TraktStatus | null;
  traktStats: TraktUserStats | null;
  bgmAcct: BgmAccountState;
  bgmStats: BgmCollectStats;
  onOpenTraktConnect: () => void;
  onTraktChanged: (next: TraktStatus) => void;
  onBgmChanged: (next: BgmAccountState) => void;
  onAfterSync?: () => Promise<void> | void;
}) {
  const [traktErr, setTraktErr] = useState("");
  const [histOpen, setHistOpen] = useState(false);
  const [bgmModalOpen, setBgmModalOpen] = useState(false);

  const { busy: traktSyncBusy, progress: traktProg, runSync: runTraktSync } = useTraktHistorySync(onAfterSync);
  const {
    priority,
    setPriority,
    syncBusy: bgmSyncBusy,
    note: bgmNote,
    err: bgmErr,
    runBgmSync,
    unbindBgm,
  } = useBgmSyncActions(onAfterSync);

  const counts = (k: number) => Number(bgmStats.byType?.[String(k)] ?? 0);
  const bgmVerifyFailed = bgmAcct.bound && bgmAcct.verified === false;

  const disconnect = async () => {
    setTraktErr("");
    try {
      const next = await disconnectTrakt();
      onTraktChanged(next);
    } catch (e) {
      setTraktErr(String(e));
    }
  };

  const handleBgmUnbind = async () => {
    const next = await unbindBgm(bgmAcct.username);
    if (next) onBgmChanged(next);
  };

  const showTraktProg = traktSyncBusy || (traktProg !== null && traktProg.stage !== "error");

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
                剧集 {traktStats.watchedShows.toLocaleString()} / 集数{" "}
                {(traktStats.watchedEpisodes ?? 0).toLocaleString()} / 电影{" "}
                {traktStats.watchedMovies.toLocaleString()} / 播放{" "}
                {traktStats.totalPlays.toLocaleString()} 次 / 评分{" "}
                {traktStats.ratingsCount.toLocaleString()} / 评论{" "}
                {(traktStats.commentsCount ?? 0).toLocaleString()}
              </div>
            )}
          </div>
          <div className="dhub-conn-acts">
            {traktStatus?.connected ? (
              <>
                <button
                  type="button"
                  className="dhub-btn-ghost"
                  onClick={() => setHistOpen(true)}
                  title="查看 Trakt 观看历史与时长排行"
                >
                  <IcoClock size={13} />
                  历史
                </button>
                <button
                  type="button"
                  className="dhub-btn-ghost"
                  disabled={traktSyncBusy}
                  onClick={() => void runTraktSync()}
                  title="同步媒体库已识别作品到 Trakt"
                >
                  <IcoRefresh size={13} className={traktSyncBusy ? "hist-sync-spin" : ""} />
                  {traktSyncBusy ? "同步中" : "同步"}
                </button>
                <button
                  type="button"
                  className="dhub-btn-ghost"
                  onClick={() => void disconnect()}
                  title="退出 Trakt"
                >
                  <IcoLogout size={13} />
                </button>
              </>
            ) : (
              <button type="button" className="pl-solid pl-h-sm" onClick={onOpenTraktConnect}>
                <IcoLink size={13} />
                连接
              </button>
            )}
          </div>
        </div>

        {showTraktProg && traktProg && (
          <div className="tcal-prog-wrap dhub-prog-box" role="status" aria-live="polite">
            <div className="tcal-prog-bar">
              <div
                className={`tcal-prog-fill${traktProg.stage === "done" ? " is-done" : ""}`}
                style={{ width: `${Math.max(0, Math.min(100, traktProg.percent))}%` }}
              />
            </div>
            <div className="tcal-prog-meta">
              <span className="tcal-prog-msg">{traktProg.message}</span>
              <span className="tcal-prog-pct">{Math.round(traktProg.percent)}%</span>
            </div>
          </div>
        )}

        <div className="dhub-conn-row">
          <div className="dhub-conn-info">
            <div className="dhub-conn-name">
              <span className={`dhub-dot${bgmAcct.bound ? (bgmVerifyFailed ? " warn" : " on") : ""}`} />
              <b>Bangumi</b>
              <span className="dhub-conn-user">
                {bgmAcct.bound ? bgmAcct.username || "已连接" : "未连接"}
              </span>
            </div>
            {bgmAcct.bound && (
              <div className="dhub-conn-meta">
                {bgmVerifyFailed
                  ? "授权校验异常，请点击设置排查"
                  : `在看 ${counts(3)} / 想看 ${counts(1)} / 看过 ${counts(2)}（共 ${bgmStats.total ?? 0} 部）`}
              </div>
            )}
          </div>
          <div className="dhub-conn-acts">
            {bgmAcct.bound ? (
              <>
                <button
                  type="button"
                  className="dhub-btn-ghost"
                  disabled={bgmSyncBusy}
                  onClick={() => void runBgmSync()}
                  title="同步 Bangumi 追番收藏"
                >
                  <IcoRefresh size={13} className={bgmSyncBusy ? "hist-sync-spin" : ""} />
                  {bgmSyncBusy ? "同步中" : "同步"}
                </button>
                <button
                  type="button"
                  className="dhub-btn-ghost"
                  onClick={() => setBgmModalOpen(true)}
                  title="Bangumi 账号与同步设置"
                >
                  <IcoSettings size={13} />
                  设置
                </button>
                <button
                  type="button"
                  className="dhub-btn-ghost"
                  onClick={() => void handleBgmUnbind()}
                  title="退出 Bangumi"
                >
                  <IcoLogout size={13} />
                </button>
              </>
            ) : (
              <button type="button" className="pl-solid pl-h-sm" onClick={() => setBgmModalOpen(true)}>
                <IcoLink size={13} />
                登录
              </button>
            )}
          </div>
        </div>
      </div>

      {(traktErr || traktProg?.stage === "error" || bgmErr) && (
        <div className="tcal-plat-err">{traktErr || (traktProg?.stage === "error" ? traktProg.message : "") || bgmErr}</div>
      )}
      {bgmNote && !bgmErr && <div className="dhub-track-note">{bgmNote}</div>}

      {histOpen && <TraktHistoryModal onClose={() => setHistOpen(false)} />}

      {bgmModalOpen && (
        <BgmSettingsModal
          acct={bgmAcct}
          stats={bgmStats}
          priority={priority}
          syncBusy={bgmSyncBusy}
          onPriorityChange={setPriority}
          onSyncNow={runBgmSync}
          onAccountChanged={(next) => {
            onBgmChanged(next);
            void onAfterSync?.();
          }}
          onClose={() => setBgmModalOpen(false)}
        />
      )}
    </section>
  );
}
