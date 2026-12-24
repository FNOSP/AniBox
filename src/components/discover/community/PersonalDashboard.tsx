/* 社区页强绑定的个人数据面板：
   · 仅在社区账号已登录时展示（与社区身份强绑定）；
   · 合并账号身份卡（改昵称 / 设备管理弹窗 / 退出）+ 观影记录与活跃时段；
   · 支持收起为紧凑身份条，给下方社区信息流留出更多空间。 */
import { useCallback, useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { open as openDialog } from "@tauri-apps/plugin-dialog";
import {
  Camera as IcoCamera,
  ChevronUp as IcoChevron,
  LogOut as IcoLogout,
  Monitor as IcoMonitor,
  ShieldCheck as IcoShield,
  UserRound as IcoUser,
  X as IcoX,
} from "@/components/icons";
import {
  COMMUNITY_NICK_MAX,
  changeNick,
  clearAdminAvatar,
  communityTagOf,
  discardPrepared,
  fetchMe,
  prepareImage,
  setAdminAvatar,
  setPresetAvatar,
  type CommunityMe,
  type CommunitySession,
} from "../../../lib/community";
import type { HistoryHeatDay, ReportResp } from "../../../lib/watchStats";
import { AccountDetailModal } from "../../community/AccountDetailModal";
import { AvatarPickerModal } from "../../community/AvatarPickerModal";
import { CommunityAvatar } from "../../community/CommunityAvatar";
import { DeviceManager } from "../../community/DeviceManager";
import type { HistoryItem } from "../../history/WatchHistoryView";
import { WatchReport } from "../../history/WatchReport";
import { WatchOverviewCard } from "./WatchOverviewCard";

type HistoryResp = {
  items?: HistoryItem[];
  heat?: HistoryHeatDay[];
};

function fmtNickCooldown(untilMs: number): string {
  const left = untilMs - Date.now();
  if (left <= 0) return "";
  const hours = Math.ceil(left / 3_600_000);
  if (hours >= 24) return `${Math.ceil(left / 86_400_000)} 天后可改`;
  return `${Math.max(1, hours)} 小时后可改`;
}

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
  const [avatarOpen, setAvatarOpen] = useState(false);
  const [avatarBusy, setAvatarBusy] = useState(false);
  const [avatarErr, setAvatarErr] = useState("");
  const [detailOpen, setDetailOpen] = useState(false);
  const [devOpen, setDevOpen] = useState(false);
  const [reportOpen, setReportOpen] = useState(false);

  const [historyItems, setHistoryItems] = useState<HistoryItem[]>([]);
  const [heatDays, setHeatDays] = useState<HistoryHeatDay[]>([]);
  const [rawReport, setRawReport] = useState<ReportResp | null>(null);

  const loadPersonal = useCallback(async () => {
    const [m, hist, rep] = await Promise.all([
      fetchMe().catch(() => null),
      invoke<HistoryResp>("get_watch_history").catch(() => null),
      invoke<ReportResp>("get_watch_report").catch(() => null),
    ]);
    if (m) {
      setMe(m);
      if ((m.avatarKey || "") !== (session.avatarKey || "")) {
        onSessionUpdated({ avatarKey: m.avatarKey || "" });
      }
    }
    if (hist) {
      setHistoryItems(Array.isArray(hist.items) ? hist.items : []);
      setHeatDays(Array.isArray(hist.heat) ? hist.heat : []);
    }
    if (rep) setRawReport(rep);
  }, [onSessionUpdated, session.avatarKey]);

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

  const shownNick = me ? communityTagOf(me) : communityTagOf(session);
  const currentNick = me?.nick || session.nick;
  const isAdminBadge = session.role === "admin" || session.badge === "admin" || me?.role === "admin" || me?.badge === "admin";
  const currentAvatarKey = me?.avatarKey ?? session.avatarKey ?? "";
  const cooldownUntil = me?.nickCooldownUntil ?? 0;
  const cooldownText = cooldownUntil > Date.now() ? fmtNickCooldown(cooldownUntil) : "";

  const saveNick = async () => {
    const next = nickDraft.trim();
    const len = [...next].length;
    if (len < 1 || len > COMMUNITY_NICK_MAX) {
      setNickErr(`昵称需 1–${COMMUNITY_NICK_MAX} 个字`);
      return;
    }
    if (next === currentNick) {
      setNickEditing(false);
      return;
    }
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

  const selectPresetAvatar = async (presetKey: string) => {
    if (avatarBusy) return;
    setAvatarBusy(true);
    setAvatarErr("");
    try {
      const updated = await setPresetAvatar(presetKey);
      const nextKey = updated.avatarKey || "";
      setMe((prev) => (prev ? { ...prev, avatarKey: nextKey } : prev));
      onSessionUpdated({ avatarKey: nextKey });
      setAvatarOpen(false);
    } catch (e) {
      setAvatarErr(String(e));
    } finally {
      setAvatarBusy(false);
    }
  };

  const pickAdminAvatar = async () => {
    if (!isAdminBadge || avatarBusy) return;
    setAvatarErr("");
    let preparedId = "";
    try {
      const path = await openDialog({
        multiple: false,
        filters: [
          {
            name: "图片",
            extensions: ["jpg", "jpeg", "png", "gif", "webp", "bmp", "tif", "tiff", "heic"],
          },
        ],
      });
      if (!path || typeof path !== "string") return;
      setAvatarBusy(true);
      const prepared = await prepareImage(path);
      preparedId = prepared.preparedId;
      const updated = await setAdminAvatar(preparedId);
      preparedId = "";
      const nextKey = updated.avatarKey || "";
      setMe((prev) => (prev ? { ...prev, avatarKey: nextKey } : prev));
      onSessionUpdated({ avatarKey: nextKey });
      setAvatarOpen(false);
    } catch (e) {
      if (preparedId) {
        void discardPrepared(preparedId).catch(() => {});
      }
      setAvatarErr(String(e));
    } finally {
      setAvatarBusy(false);
    }
  };

  const resetAvatar = async () => {
    if (avatarBusy || !currentAvatarKey) return;
    setAvatarBusy(true);
    setAvatarErr("");
    try {
      await clearAdminAvatar();
      setMe((prev) => (prev ? { ...prev, avatarKey: "" } : prev));
      onSessionUpdated({ avatarKey: "" });
      setAvatarOpen(false);
    } catch (e) {
      setAvatarErr(String(e));
    } finally {
      setAvatarBusy(false);
    }
  };

  const nickDraftLen = [...nickDraft.trim()].length;

  return (
    <div className={`dhub-me${collapsed ? " fold" : ""}`}>
      {/* 账号身份头（常驻可见） */}
      <div className="dhub-me-bar">
        <button
          type="button"
          className="cv2-avatar-btn"
          onClick={() => {
            setAvatarErr("");
            setAvatarOpen(true);
          }}
          disabled={avatarBusy}
          title="更换头像"
          aria-label="更换头像"
        >
          <CommunityAvatar
            nick={currentNick}
            badge={isAdminBadge ? "admin" : "user"}
            avatarKey={currentAvatarKey}
            className="cv2-avatar"
          />
          <span className="cv2-avatar-mask" aria-hidden="true">
            <IcoCamera size={14} strokeWidth={2} />
          </span>
        </button>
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
          <button
            type="button"
            className="dhub-btn-ghost"
            onClick={() => setDetailOpen(true)}
            title="查看个人详情、云 ID 与账号安全"
          >
            <IcoUser size={13} />
            详情
          </button>
          {!nickEditing && (
            <button
              type="button"
              className="dhub-btn-ghost"
              disabled={!!cooldownText}
              title={cooldownText ? `每 7 天仅可修改一次昵称（${cooldownText}）` : "修改昵称（限 7 字，每 7 天一次）"}
              onClick={() => {
                setNickErr("");
                setNickEditing(true);
                setNickDraft(currentNick.slice(0, COMMUNITY_NICK_MAX));
              }}
            >
              {cooldownText || "改昵称"}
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

      {avatarErr && <div className="set-warn cv2-warn">{avatarErr}</div>}

      {nickEditing && (
        <div className="cv2-card cv2-nickedit">
          <input
            className="cv2-input"
            value={nickDraft}
            maxLength={COMMUNITY_NICK_MAX}
            onChange={(e) => setNickDraft(e.target.value)}
            placeholder={`新昵称（1–${COMMUNITY_NICK_MAX} 字）`}
          />
          <button
            type="button"
            className="pl-solid pl-h-sm"
            disabled={nickBusy || nickDraftLen < 1 || nickDraftLen > COMMUNITY_NICK_MAX || nickDraft.trim() === currentNick}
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

      {avatarOpen && (
        <AvatarPickerModal
          currentAvatarKey={currentAvatarKey}
          isAdmin={isAdminBadge}
          busy={avatarBusy}
          error={avatarErr}
          onSelectPreset={(k) => void selectPresetAvatar(k)}
          onResetDefault={() => void resetAvatar()}
          onUploadCustom={isAdminBadge ? () => void pickAdminAvatar() : undefined}
          onClose={() => setAvatarOpen(false)}
        />
      )}

      {detailOpen && (
        <AccountDetailModal
          session={session}
          me={me}
          onMeChange={setMe}
          onSessionUpdated={onSessionUpdated}
          onOpenAvatar={() => {
            setAvatarErr("");
            setAvatarOpen(true);
          }}
          onOpenDevices={() => setDevOpen(true)}
          onAccountDeleted={onLogout}
          onClose={() => setDetailOpen(false)}
        />
      )}

      {reportOpen && <WatchReport items={historyItems} onClose={() => setReportOpen(false)} />}
    </div>
  );
}
