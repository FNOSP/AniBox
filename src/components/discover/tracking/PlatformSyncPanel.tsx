/* 追剧页右侧栏「平台同步」卡片（位于迷你月历下方空白区）：
   · Trakt：连接 / 断开 / 观看历史弹窗 / 媒体库同步（带实时阶段进度条与百分比）
   · Bangumi：登录 / 退出 / 账号与策略设置弹窗 / 一键同步 / 在看·想看·看过数据状态 */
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
import { BgmSettingsModal } from "./BgmSettingsModal";
import { TraktHistoryModal } from "./TraktHistoryModal";
import { useBgmSyncActions, useTraktHistorySync } from "./usePlatformSync";

export function PlatformSyncPanel({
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
  onAfterSync: () => Promise<void> | void;
}) {
  const [histOpen, setHistOpen] = useState(false);
  const [bgmModalOpen, setBgmModalOpen] = useState(false);
  const [traktErr, setTraktErr] = useState("");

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

  const handleTraktDisconnect = async () => {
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

  const showProgress = traktSyncBusy || (traktProg !== null && traktProg.stage !== "error");

  return (
    <div className="tcal-side-card tcal-sync-card">
      <div className="tcal-side-hd">
        <span className="tcal-side-title">平台同步</span>
      </div>

      {/* Trakt 区块 */}
      <div className="tcal-plat-block">
        <div className="tcal-plat-top">
          <span className="tcal-plat-id">
            <span className={`dhub-dot${traktStatus?.connected ? " on" : ""}`} />
            <b>Trakt</b>
          </span>
          <span className="tcal-plat-user">
            {traktStatus?.connected ? traktStatus.username || "已授权" : "未连接"}
          </span>
        </div>

        {traktStatus?.connected && traktStats && (
          <div className="tcal-trakt-grid" aria-label="Trakt 所有时间统计">
            <div className="tcal-trakt-cell">
              <b>{(traktStats.watchedEpisodes ?? 0).toLocaleString()}</b>
              <span>集数</span>
            </div>
            <div className="tcal-trakt-cell">
              <b>{traktStats.watchedShows.toLocaleString()}</b>
              <span>剧集</span>
            </div>
            <div className="tcal-trakt-cell">
              <b>{traktStats.watchedMovies.toLocaleString()}</b>
              <span>电影</span>
            </div>
            <div className="tcal-trakt-cell">
              <b>{traktStats.totalPlays.toLocaleString()}</b>
              <span>播放次数</span>
            </div>
            <div className="tcal-trakt-cell">
              <b>{traktStats.ratingsCount.toLocaleString()}</b>
              <span>评分</span>
            </div>
            <div className="tcal-trakt-cell">
              <b>{(traktStats.commentsCount ?? 0).toLocaleString()}</b>
              <span>评论</span>
            </div>
          </div>
        )}

        <div className="tcal-plat-acts">
          {traktStatus?.connected ? (
            <>
              <button
                type="button"
                className="dhub-btn-ghost tcal-plat-mainbtn"
                disabled={traktSyncBusy}
                onClick={() => void runTraktSync()}
                title="扫描媒体库已识别作品并同步到 Trakt"
              >
                <IcoRefresh size={13} className={traktSyncBusy ? "hist-sync-spin" : ""} />
                {traktSyncBusy ? "同步中" : "同步"}
              </button>
              <button
                type="button"
                className="dhub-btn-ghost"
                onClick={() => setHistOpen(true)}
                title="查看 Trakt 观看历史统计"
              >
                <IcoClock size={13} />
                历史
              </button>
              <button
                type="button"
                className="dhub-btn-ghost"
                onClick={() => void handleTraktDisconnect()}
                title="退出 Trakt"
                aria-label="退出 Trakt"
              >
                <IcoLogout size={13} />
              </button>
            </>
          ) : (
            <button type="button" className="pl-solid pl-h-sm tcal-full-btn" onClick={onOpenTraktConnect}>
              <IcoLink size={13} />
              连接 Trakt
            </button>
          )}
        </div>

        {showProgress && traktProg && (
          <div className="tcal-prog-wrap" role="status" aria-live="polite">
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
        {(traktErr || traktProg?.stage === "error") && (
          <div className="tcal-plat-err">{traktErr || traktProg?.message}</div>
        )}
      </div>

      {/* Bangumi 区块 */}
      <div className="tcal-plat-block">
        <div className="tcal-plat-top">
          <span className="tcal-plat-id">
            <span className={`dhub-dot${bgmAcct.bound ? (bgmVerifyFailed ? " warn" : " on") : ""}`} />
            <b>Bangumi</b>
          </span>
          <span className="tcal-plat-user">
            {bgmAcct.bound ? bgmAcct.username || "已连接" : "未连接"}
          </span>
        </div>

        {bgmAcct.bound && (
          <div className="tcal-plat-stat">
            {bgmVerifyFailed
              ? "账号校验异常，请在设置中重试或更换令牌"
              : `在看 ${counts(3)} / 想看 ${counts(1)} / 看过 ${counts(2)}（共 ${bgmStats.total ?? 0} 部）`}
          </div>
        )}

        <div className="tcal-plat-acts">
          {bgmAcct.bound ? (
            <>
              <button
                type="button"
                className="dhub-btn-ghost tcal-plat-mainbtn"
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
                aria-label="Bangumi 设置"
              >
                <IcoSettings size={13} />
                设置
              </button>
              <button
                type="button"
                className="dhub-btn-ghost"
                onClick={() => void handleBgmUnbind()}
                title="退出 Bangumi"
                aria-label="退出 Bangumi"
              >
                <IcoLogout size={13} />
              </button>
            </>
          ) : (
            <button
              type="button"
              className="dhub-btn-ghost tcal-full-btn"
              onClick={() => setBgmModalOpen(true)}
            >
              <IcoLink size={13} />
              登录 Bangumi
            </button>
          )}
        </div>

        {bgmNote && !bgmErr && <div className="tcal-plat-note">{bgmNote}</div>}
        {bgmErr && <div className="tcal-plat-err">{bgmErr}</div>}
      </div>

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
            void onAfterSync();
          }}
          onClose={() => setBgmModalOpen(false)}
        />
      )}
    </div>
  );
}
