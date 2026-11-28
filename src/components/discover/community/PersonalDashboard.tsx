/* 社区页强绑定的个人数据面板：
   · 仅在社区账号已登录时展示（与社区身份强绑定）；
   · 合并账号身份卡（改昵称 / 设备管理弹窗 / 退出）+ 观影概览热力图 + 追番评分分布 + Trakt/BGM 连接；
   · 支持收起为紧凑身份条，给下方社区信息流留出更多空间。 */
import { useCallback, useEffect, useMemo, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { ChevronUp as IcoChevron, LogOut as IcoLogout, Monitor as IcoMonitor, ShieldCheck as IcoShield, X as IcoX } from "lucide-react";
import {
  changeNick,
  communityTagOf,
  fetchMe,
  fetchMinePosts,
  type CommunityMe,
  type CommunityPost,
  type CommunitySession,
} from "../../../lib/community";
import {
  fetchTraktStatus,
  fetchTraktUserStats,
  type TraktStatus,
  type TraktUserStats,
} from "../../../lib/trakt";
import {
  computeRatingBins,
  type HistoryHeatDay,
  type ReportResp,
} from "../../../lib/watchStats";
import type { BgmAccountState } from "../../../types";
import type { BgmCollectStats } from "../BgmAccountCard";
import { DeviceManager } from "../../community/DeviceManager";
import type { HistoryItem } from "../../history/WatchHistoryView";
import { WatchReport } from "../../history/WatchReport";
import { TraktConnectModal } from "../tracking/TraktConnectModal";
import { WatchOverviewCard } from "./WatchOverviewCard";
import { RatingsAndBgmCard } from "./RatingsAndBgmCard";
import { PlatformConnectCard } from "./PlatformConnectCard";

type HistoryResp = {
  items?: HistoryItem[];
  heat?: HistoryHeatDay[];
};

export function PersonalDashboard({
  session,
  onSessionUpdated,
  onLogout,
  logoutBusy,
}: {
  session: CommunitySession;
  onSessionUpdated: (patch: Partial<CommunitySession>) => void;
  onLogout: () => void;
  logoutBusy: boolean;
}) {
  const [me, setMe] = useState<CommunityMe | null>(null);
  const [collapsed, setCollapsed] = useState(() => {
    try {
      return localStorage.getItem("anibox.dhub.me.collapsed") === "1";
    } catch {
      return false;
    }
  });
  const [nickEditing, setNickEditing] = useState(false);
  const [nickDraft, setNickDraft] = useState("");
  const [nickBusy, setNickBusy] = useState(false);
  const [nickErr, setNickErr] = useState("");
  const [devOpen, setDevOpen] = useState(false);
  const [reportOpen, setReportOpen] = useState(false);
  const [traktConnectOpen, setTraktConnectOpen] = useState(false);

  const [historyItems, setHistoryItems] = useState<HistoryItem[]>([]);
  const [heatDays, setHeatDays] = useState<HistoryHeatDay[]>([]);
  const [rawReport, setRawReport] = useState<ReportResp | null>(null);
  const [bgmAcct, setBgmAcct] = useState<BgmAccountState>({ bound: false });
  const [bgmStats, setBgmStats] = useState<BgmCollectStats>({ total: 0, byType: {} });
  const [traktStatus, setTraktStatus] = useState<TraktStatus | null>(null);
  const [traktStats, setTraktStats] = useState<TraktUserStats | null>(null);
  const [mineTalkPosts, setMineTalkPosts] = useState<CommunityPost[]>([]);

  const loadPersonal = useCallback(async () => {
    const [m, hist, rep, bgmA, bgmS, trSt, mineP] = await Promise.all([
      fetchMe().catch(() => null),
      invoke<HistoryResp>("get_watch_history").catch(() => null),
      invoke<ReportResp>("get_watch_report").catch(() => null),
      invoke<BgmAccountState>("bgm_account_status").catch((): BgmAccountState => ({ bound: false })),
      invoke<BgmCollectStats>("bgm_collect_stats").catch((): BgmCollectStats => ({ total: 0, byType: {} })),
      fetchTraktStatus().catch(() => null),
      fetchMinePosts("talk", 0).catch(() => null),
    ]);
    if (m) setMe(m);
    if (hist) {
      setHistoryItems(Array.isArray(hist.items) ? hist.items : []);
      setHeatDays(Array.isArray(hist.heat) ? hist.heat : []);
    }
    if (rep) setRawReport(rep);
    if (mineP?.items) setMineTalkPosts(mineP.items);
    setBgmAcct(bgmA);
    setBgmStats(bgmS);
    if (trSt) {
      setTraktStatus(trSt);
      if (trSt.connected) {
        fetchTraktUserStats(false)
          .then((ts) => setTraktStats(ts))
          .catch(() => {});
      } else {
        setTraktStats(null);
      }
    }
  }, []);

  useEffect(() => {
    void loadPersonal();
  }, [loadPersonal]);

  const toggleFold = () => {
    setCollapsed((v) => {
      const next = !v;
      try {
        localStorage.setItem("anibox.dhub.me.collapsed", next ? "1" : "0");
      } catch {
        /* ignore */
      }
      return next;
    });
  };

  const localRatingBins = useMemo(() => {
    const bins = computeRatingBins(historyItems);
    const ratedTitles = new Set(
      historyItems.filter((it) => (it.myRating ?? 0) >= 1).map((it) => it.title),
    );
    // 合并本人在社区发布的影评打分（同作品不重复计）
    for (const p of mineTalkPosts) {
      if (p.deleted || !p.score || p.score < 1 || p.score > 5) continue;
      if (p.workTitle && ratedTitles.has(p.workTitle)) continue;
      if (p.workTitle) ratedTitles.add(p.workTitle);
      bins[Math.round(p.score) - 1]++;
    }
    return bins;
  }, [historyItems, mineTalkPosts]);

  const shownNick = me ? communityTagOf(me) : communityTagOf(session);
  const isAdminBadge = session.badge === "admin" || me?.badge === "admin";

  const saveNick = async () => {
    const next = nickDraft.trim();
    if (!next) return;
    setNickBusy(true);
    setNickErr("");
    try {
      await changeNick(next);
      const m = await fetchMe();
      setMe(m);
      onSessionUpdated({ nick: m.nick });
      setNickEditing(false);
    } catch (e) {
      setNickErr(String(e));
    } finally {
      setNickBusy(false);
    }
  };

  return (
    <div className={`dhub-me${collapsed ? " fold" : ""}`}>
      {/* 账号身份头（常驻可见） */}
      <div className="dhub-me-bar">
        <span className="cv2-avatar" aria-hidden="true">
          {(me?.nick || session.nick).slice(0, 1).toUpperCase() || "?"}
        </span>
        <div className="dhub-me-id">
          <div className="dhub-me-name">
            <span>{shownNick}</span>
            {isAdminBadge && (
              <span className="cv2-admin-tag" title="认证账号">
                <IcoShield size={12} strokeWidth={2} /> 认证
              </span>
            )}
          </div>
          <div className="dhub-me-meta">
            <span>{me?.email || session.email}</span>
            {me && (
              <span>
                发帖 {me.stats.posts} / 短评 {me.stats.comments}
              </span>
            )}
          </div>
        </div>

        <div className="dhub-me-acts">
          {!nickEditing && (
            <button
              type="button"
              className="dhub-btn-ghost"
              onClick={() => {
                setNickEditing(true);
                setNickDraft(me?.nick || session.nick);
              }}
            >
              改昵称
            </button>
          )}
          <button type="button" className="dhub-btn-ghost" onClick={() => setDevOpen(true)}>
            <IcoMonitor size={13} />
            设备
          </button>
          <button type="button" className="dhub-btn-ghost" onClick={onLogout} disabled={logoutBusy}>
            <IcoLogout size={13} />
            退出
          </button>
          <button
            type="button"
            className="dhub-fold-btn"
            onClick={toggleFold}
            title={collapsed ? "展开个人数据面板" : "收起个人数据面板"}
            aria-expanded={!collapsed}
          >
            <IcoChevron size={15} />
          </button>
        </div>
      </div>

      {nickEditing && (
        <div className="cv2-card cv2-nickedit">
          <input
            className="cv2-input"
            value={nickDraft}
            maxLength={24}
            onChange={(e) => setNickDraft(e.target.value)}
            placeholder="新昵称（1–24 字）"
          />
          <button
            type="button"
            className="pl-solid pl-h-sm"
            disabled={nickBusy || nickDraft.trim().length < 1}
            onClick={() => void saveNick()}
          >
            {nickBusy ? "保存中…" : "保存"}
          </button>
          <button type="button" className="cv2-btn-ghost" onClick={() => setNickEditing(false)}>
            取消
          </button>
          {nickErr && <span className="dhub-err-inline">{nickErr}</span>}
        </div>
      )}

      {/* 个人数据面板网格（可折叠） */}
      {!collapsed && (
        <div className="dhub-dash-grid">
          <WatchOverviewCard
            rawReport={rawReport}
            historyItems={historyItems}
            heatDays={heatDays}
            onOpenReport={() => setReportOpen(true)}
          />
          <RatingsAndBgmCard
            bgmBound={bgmAcct.bound}
            bgmStats={bgmStats}
            localRatingBins={localRatingBins}
            traktStats={traktStats}
          />
          <PlatformConnectCard
            traktStatus={traktStatus}
            traktStats={traktStats}
            bgmAcct={bgmAcct}
            bgmStats={bgmStats}
            onOpenTraktConnect={() => setTraktConnectOpen(true)}
            onTraktChanged={(next) => {
              setTraktStatus(next);
              if (!next.connected) setTraktStats(null);
            }}
            onBgmChanged={(next) => setBgmAcct(next)}
            onAfterSync={() => loadPersonal()}
          />
        </div>
      )}

      {devOpen && (
        <div className="dhub-modal-mask" onClick={(e) => e.target === e.currentTarget && setDevOpen(false)}>
          <div className="dhub-modal dhub-modal-wide" role="dialog" aria-modal="true" aria-label="设备管理">
            <div className="dhub-modal-hd">
              <h3>社区登录设备</h3>
              <button type="button" className="dhub-icon-btn" onClick={() => setDevOpen(false)} aria-label="关闭">
                <IcoX size={16} />
              </button>
            </div>
            <div className="dhub-modal-body">
              <DeviceManager />
            </div>
          </div>
        </div>
      )}

      {reportOpen && <WatchReport items={historyItems} onClose={() => setReportOpen(false)} />}

      {traktConnectOpen && (
        <TraktConnectModal
          status={traktStatus}
          onStatusChanged={setTraktStatus}
          onConnected={(next) => {
            setTraktStatus(next);
            fetchTraktUserStats(true)
              .then((ts) => setTraktStats(ts))
              .catch(() => {});
          }}
          onClose={() => setTraktConnectOpen(false)}
        />
      )}
    </div>
  );
}
