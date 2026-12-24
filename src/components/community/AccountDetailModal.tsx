/* 个人详情弹窗：展示云 ID、注册时间、绑定邮箱、账号状态与统计，
   并补全改昵称、修改密码、登录设备入口与注销账号等完整账号管理功能。 */
import { useEffect, useState } from "react";
import {
  Calendar as IcoCalendar,
  Camera as IcoCamera,
  Check as IcoCheck,
  Copy as IcoCopy,
  KeyRound as IcoKey,
  Mail as IcoMail,
  Monitor as IcoMonitor,
  ShieldCheck as IcoShield,
  Trash2 as IcoTrash,
  UserRound as IcoUser,
  X as IcoX,
} from "@/components/icons";
import {
  COMMUNITY_NICK_MAX,
  changeNick,
  changePassword,
  communityTagOf,
  deleteAccount,
  fetchMe,
  type CommunityMe,
  type CommunitySession,
} from "../../lib/community";
import { CommunityAvatar } from "./CommunityAvatar";

type DetailTab = "profile" | "security";

function fmtDateTime(ms?: number): string {
  if (!ms || ms <= 0) return "—";
  const d = new Date(ms);
  const p = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
}

function fmtJoinedDays(ms?: number): string {
  if (!ms || ms <= 0) return "";
  const days = Math.max(1, Math.floor((Date.now() - ms) / 86_400_000) + 1);
  return `第 ${days} 天`;
}

function fmtNickCooldown(untilMs: number): string {
  const left = untilMs - Date.now();
  if (left <= 0) return "";
  const hours = Math.ceil(left / 3_600_000);
  if (hours >= 24) return `${Math.ceil(left / 86_400_000)} 天后可改`;
  return `${Math.max(1, hours)} 小时后可改`;
}

function statusLabel(me: CommunityMe | null): { text: string; tone: "ok" | "warn" | "danger" } {
  if (!me) return { text: "正常", tone: "ok" };
  if (me.status === "banned" || me.banned) return { text: "已封禁", tone: "danger" };
  if (me.status === "deleted") return { text: "已注销", tone: "danger" };
  if (me.muteUntil && me.muteUntil > Date.now()) {
    return { text: `禁言至 ${fmtDateTime(me.muteUntil)}`, tone: "warn" };
  }
  return { text: "正常", tone: "ok" };
}

export function AccountDetailModal({
  session,
  me,
  onMeChange,
  onSessionUpdated,
  onOpenAvatar,
  onOpenDevices,
  onAccountDeleted,
  onClose,
}: {
  session: CommunitySession;
  me: CommunityMe | null;
  onMeChange: (next: CommunityMe) => void;
  onSessionUpdated: (patch: Partial<CommunitySession>) => void;
  onOpenAvatar: () => void;
  onOpenDevices: () => void;
  onAccountDeleted: () => void;
  onClose: () => void;
}) {
  const [tab, setTab] = useState<DetailTab>("profile");
  const [copiedId, setCopiedId] = useState(false);

  // 改昵称
  const [nickEditing, setNickEditing] = useState(false);
  const [nickDraft, setNickDraft] = useState("");
  const [nickBusy, setNickBusy] = useState(false);
  const [nickErr, setNickErr] = useState("");

  // 改密码
  const [curPwd, setCurPwd] = useState("");
  const [newPwd, setNewPwd] = useState("");
  const [confirmPwd, setConfirmPwd] = useState("");
  const [revokeOthers, setRevokeOthers] = useState(true);
  const [pwdBusy, setPwdBusy] = useState(false);
  const [pwdErr, setPwdErr] = useState("");
  const [pwdOk, setPwdOk] = useState("");

  // 注销账号
  const [delOpen, setDelOpen] = useState(false);
  const [delPwd, setDelPwd] = useState("");
  const [delConfirm, setDelConfirm] = useState(false);
  const [delBusy, setDelBusy] = useState(false);
  const [delErr, setDelErr] = useState("");

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  const cloudId = me?.id || session.accountId;
  const currentNick = me?.nick || session.nick;
  const shownNick = me ? communityTagOf(me) : communityTagOf(session);
  const isAdmin =
    session.role === "admin" || session.badge === "admin" || me?.role === "admin" || me?.badge === "admin";
  const currentAvatarKey = me?.avatarKey ?? session.avatarKey ?? "";
  const cooldownUntil = me?.nickCooldownUntil ?? 0;
  const cooldownText = cooldownUntil > Date.now() ? fmtNickCooldown(cooldownUntil) : "";
  const st = statusLabel(me);

  const copyCloudId = async () => {
    try {
      await navigator.clipboard.writeText(cloudId);
      setCopiedId(true);
      window.setTimeout(() => setCopiedId(false), 1600);
    } catch {
      /* ignore */
    }
  };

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
      const fresh = await fetchMe();
      onMeChange(fresh);
      onSessionUpdated({ nick: fresh.nick });
      setNickEditing(false);
    } catch (e) {
      setNickErr(String(e));
    } finally {
      setNickBusy(false);
    }
  };

  const submitPassword = async (e: React.FormEvent) => {
    e.preventDefault();
    if (pwdBusy) return;
    setPwdErr("");
    setPwdOk("");
    if (!curPwd) {
      setPwdErr("请输入当前密码");
      return;
    }
    if (newPwd.length < 8) {
      setPwdErr("新密码至少 8 位，需同时包含字母和数字");
      return;
    }
    if (newPwd !== confirmPwd) {
      setPwdErr("两次输入的新密码不一致");
      return;
    }
    setPwdBusy(true);
    try {
      await changePassword(curPwd, newPwd, revokeOthers);
      setCurPwd("");
      setNewPwd("");
      setConfirmPwd("");
      setPwdOk(revokeOthers ? "密码已更新，其他设备已下线" : "密码已更新");
    } catch (err) {
      setPwdErr(String(err));
    } finally {
      setPwdBusy(false);
    }
  };

  const submitDelete = async (e: React.FormEvent) => {
    e.preventDefault();
    if (delBusy || !delConfirm || !delPwd) return;
    setDelBusy(true);
    setDelErr("");
    try {
      await deleteAccount(delPwd);
      onAccountDeleted();
      onClose();
    } catch (err) {
      setDelErr(String(err));
    } finally {
      setDelBusy(false);
    }
  };

  return (
    <div className="dhub-modal-mask" onClick={(e) => e.target === e.currentTarget && onClose()}>
      <div className="dhub-modal cv2-acct-modal" role="dialog" aria-modal="true" aria-label="个人详情">
        <div className="dhub-modal-hd">
          <h3>个人详情</h3>
          <button type="button" className="dhub-icon-btn" onClick={onClose} aria-label="关闭">
            <IcoX size={16} />
          </button>
        </div>

        {/* 顶部身份概览 */}
        <div className="cv2-acct-hero">
          <button
            type="button"
            className="cv2-avatar-btn cv2-acct-ava"
            onClick={onOpenAvatar}
            title="更换头像"
            aria-label="更换头像"
          >
            <CommunityAvatar
              nick={currentNick}
              badge={isAdmin ? "admin" : "user"}
              avatarKey={currentAvatarKey}
              className="cv2-avatar"
            />
            <span className="cv2-avatar-mask" aria-hidden="true">
              <IcoCamera size={14} strokeWidth={2} />
            </span>
          </button>
          <div className="cv2-acct-hero-info">
            <div className="cv2-acct-name-row">
              <span className="cv2-acct-name">{shownNick}</span>
              {isAdmin && (
                <span className="cv2-admin-tag">
                  <IcoShield size={12} strokeWidth={2} /> 认证
                </span>
              )}
              <span className={`cv2-acct-st st-${st.tone}`}>{st.text}</span>
            </div>
            <div className="cv2-acct-id-row">
              <span className="cv2-acct-id-label">云 ID</span>
              <code className="cv2-acct-id-val" title={cloudId}>
                {cloudId}
              </code>
              <button
                type="button"
                className="cv2-acct-copy"
                onClick={() => void copyCloudId()}
                title="复制云 ID"
              >
                {copiedId ? <IcoCheck size={12} /> : <IcoCopy size={12} />}
                {copiedId ? "已复制" : "复制"}
              </button>
            </div>
          </div>
        </div>

        {/* 分段切换 */}
        <div className="cv2-acct-tabs" role="tablist">
          <button
            type="button"
            role="tab"
            aria-selected={tab === "profile"}
            className={tab === "profile" ? "on" : ""}
            onClick={() => setTab("profile")}
          >
            <IcoUser size={13} /> 基本资料
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={tab === "security"}
            className={tab === "security" ? "on" : ""}
            onClick={() => setTab("security")}
          >
            <IcoKey size={13} /> 密码与安全
          </button>
        </div>

        <div className="dhub-modal-body cv2-acct-body">
          {tab === "profile" && (
            <>
              <div className="cv2-acct-grid">
                <div className="cv2-acct-kv">
                  <span className="cv2-acct-k">
                    <IcoCalendar size={12} /> 注册时间
                  </span>
                  <span className="cv2-acct-v">
                    {fmtDateTime(me?.createdAt)}
                    {me?.createdAt ? <em className="cv2-acct-tag">{fmtJoinedDays(me.createdAt)}</em> : null}
                  </span>
                </div>
                <div className="cv2-acct-kv">
                  <span className="cv2-acct-k">
                    <IcoCalendar size={12} /> 最近登录
                  </span>
                  <span className="cv2-acct-v">{fmtDateTime(me?.lastLoginAt)}</span>
                </div>
                <div className="cv2-acct-kv">
                  <span className="cv2-acct-k">
                    <IcoMail size={12} /> 绑定邮箱
                  </span>
                  <span className="cv2-acct-v">{me?.email || session.email || "—"}</span>
                </div>
                <div className="cv2-acct-kv">
                  <span className="cv2-acct-k">社区互动</span>
                  <span className="cv2-acct-v">
                    发帖 {me?.stats.posts ?? 0} / 短评 {me?.stats.comments ?? 0}
                  </span>
                </div>
              </div>

              <div className="cv2-acct-sec">
                <div className="cv2-acct-sec-hd">
                  <span>昵称设置</span>
                  {!nickEditing && (
                    <button
                      type="button"
                      className="dhub-btn-ghost"
                      disabled={!!cooldownText}
                      onClick={() => {
                        setNickErr("");
                        setNickDraft(currentNick.slice(0, COMMUNITY_NICK_MAX));
                        setNickEditing(true);
                      }}
                    >
                      {cooldownText || "修改昵称"}
                    </button>
                  )}
                </div>
                {nickEditing && (
                  <div className="cv2-acct-inline">
                    <input
                      className="cv2-input"
                      value={nickDraft}
                      maxLength={COMMUNITY_NICK_MAX}
                      onChange={(e) => setNickDraft(e.target.value)}
                      placeholder={`1–${COMMUNITY_NICK_MAX} 个字`}
                    />
                    <button
                      type="button"
                      className="pl-solid pl-h-sm"
                      disabled={
                        nickBusy ||
                        [...nickDraft.trim()].length < 1 ||
                        [...nickDraft.trim()].length > COMMUNITY_NICK_MAX ||
                        nickDraft.trim() === currentNick
                      }
                      onClick={() => void saveNick()}
                    >
                      {nickBusy ? "保存中…" : "保存"}
                    </button>
                    <button type="button" className="cv2-btn-ghost" onClick={() => setNickEditing(false)}>
                      取消
                    </button>
                  </div>
                )}
                {nickErr && <div className="set-warn cv2-warn">{nickErr}</div>}
              </div>

              <div className="cv2-acct-sec">
                <div className="cv2-acct-sec-hd">
                  <span>登录设备</span>
                  <button
                    type="button"
                    className="dhub-btn-ghost"
                    onClick={() => {
                      onClose();
                      onOpenDevices();
                    }}
                  >
                    <IcoMonitor size={13} /> 管理设备
                  </button>
                </div>
              </div>
            </>
          )}

          {tab === "security" && (
            <>
              <form className="cv2-acct-sec cv2-acct-form" onSubmit={(e) => void submitPassword(e)}>
                <div className="cv2-acct-sec-hd">
                  <span>修改密码</span>
                </div>
                <label className="cv2-field">
                  <span className="cv2-field-label">当前密码</span>
                  <input
                    className="cv2-input"
                    type="password"
                    autoComplete="current-password"
                    value={curPwd}
                    onChange={(e) => setCurPwd(e.target.value)}
                    placeholder="输入当前使用的密码"
                  />
                </label>
                <label className="cv2-field">
                  <span className="cv2-field-label">新密码</span>
                  <input
                    className="cv2-input"
                    type="password"
                    autoComplete="new-password"
                    value={newPwd}
                    onChange={(e) => setNewPwd(e.target.value)}
                    placeholder="8–64 位，包含字母和数字"
                  />
                </label>
                <label className="cv2-field">
                  <span className="cv2-field-label">确认新密码</span>
                  <input
                    className="cv2-input"
                    type="password"
                    autoComplete="new-password"
                    value={confirmPwd}
                    onChange={(e) => setConfirmPwd(e.target.value)}
                    placeholder="再次输入新密码"
                  />
                </label>
                <label className="cv2-agree">
                  <input
                    type="checkbox"
                    checked={revokeOthers}
                    onChange={(e) => setRevokeOthers(e.target.checked)}
                  />
                  <span>修改后自动登出其他已登录设备</span>
                </label>
                {pwdErr && <div className="set-warn cv2-warn">{pwdErr}</div>}
                {pwdOk && <div className="cv2-acct-ok">{pwdOk}</div>}
                <div>
                  <button
                    type="submit"
                    className="pl-solid pl-h-sm"
                    disabled={pwdBusy || !curPwd || !newPwd || !confirmPwd}
                  >
                    {pwdBusy ? "提交中…" : "确认修改密码"}
                  </button>
                </div>
              </form>

              <div className="cv2-acct-sec cv2-acct-danger">
                <div className="cv2-acct-sec-hd">
                  <span>注销账号</span>
                  <button
                    type="button"
                    className="cv2-btn-danger-ghost"
                    onClick={() => {
                      setDelOpen((v) => !v);
                      setDelErr("");
                    }}
                  >
                    <IcoTrash size={13} /> {delOpen ? "收起" : "注销"}
                  </button>
                </div>
                {delOpen && (
                  <form className="cv2-acct-form" onSubmit={(e) => void submitDelete(e)}>
                    <label className="cv2-field">
                      <span className="cv2-field-label">输入当前密码确认注销</span>
                      <input
                        className="cv2-input"
                        type="password"
                        value={delPwd}
                        onChange={(e) => setDelPwd(e.target.value)}
                        placeholder="请输入当前密码"
                      />
                    </label>
                    <label className="cv2-agree">
                      <input
                        type="checkbox"
                        checked={delConfirm}
                        onChange={(e) => setDelConfirm(e.target.checked)}
                      />
                      <span>我已知晓注销后无法恢复登录，并立即清除全部设备会话</span>
                    </label>
                    {delErr && <div className="set-warn cv2-warn">{delErr}</div>}
                    <div>
                      <button
                        type="submit"
                        className="cv2-btn-danger"
                        disabled={delBusy || !delPwd || !delConfirm}
                      >
                        {delBusy ? "注销中…" : "永久注销账号"}
                      </button>
                    </div>
                  </form>
                )}
              </div>
            </>
          )}
        </div>
      </div>
    </div>
  );
}
