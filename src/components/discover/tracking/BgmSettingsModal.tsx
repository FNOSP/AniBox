/* Bangumi 登录绑定与账号设置弹窗（个人数据面板与追剧日历侧栏共用） */
import { useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { LogOut as IcoLogout, RefreshCw as IcoRefresh, X as IcoX } from "@/components/icons";
import type { BgmAccountState } from "../../../types";
import type { BgmCollectStats } from "../BgmAccountCard";
import type { BgmSyncPriority } from "./usePlatformSync";

const PRIORITY_OPTIONS: { key: BgmSyncPriority; label: string }[] = [
  { key: "local", label: "本地优先" },
  { key: "bangumi", label: "Bangumi 优先" },
  { key: "time", label: "最新优先" },
];

export function BgmSettingsModal({
  acct,
  stats,
  priority,
  syncBusy,
  onPriorityChange,
  onSyncNow,
  onAccountChanged,
  onClose,
}: {
  acct: BgmAccountState;
  stats: BgmCollectStats;
  priority: BgmSyncPriority;
  syncBusy: boolean;
  onPriorityChange: (next: BgmSyncPriority) => void;
  onSyncNow: (overridePriority?: BgmSyncPriority) => Promise<void>;
  onAccountChanged: (next: BgmAccountState) => void;
  onClose: () => void;
}) {
  const [token, setToken] = useState("");
  const [rememberNew, setRememberNew] = useState(acct.remember ?? true);
  const [rebindMode, setRebindMode] = useState(false);
  const [busy, setBusy] = useState(false);
  const [rememberBusy, setRememberBusy] = useState(false);
  const [err, setErr] = useState("");
  const [note, setNote] = useState("");

  const counts = (k: number) => Number(stats.byType?.[String(k)] ?? 0);
  const showBindForm = !acct.bound || rebindMode;
  const verifyFailed = acct.bound && acct.verified === false;
  const authFailed = verifyFailed && /无效|过期|权限|拒绝|401/.test(acct.error || "");

  const bindToken = async () => {
    const t = token.trim();
    if (!t) return;
    setBusy(true);
    setErr("");
    setNote("");
    try {
      const next = await invoke<BgmAccountState>("bgm_account_bind", {
        token: t,
        remember: rememberNew,
      });
      onAccountChanged(next);
      setToken("");
      setRebindMode(false);
      setNote(next.username ? `已连接 Bangumi 账号「${next.username}」` : "已连接 Bangumi");
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  const toggleRemember = async (next: boolean) => {
    setRememberBusy(true);
    setErr("");
    try {
      const updated = await invoke<BgmAccountState>("bgm_account_set_remember", { remember: next });
      onAccountChanged(updated);
    } catch (e) {
      setErr(String(e));
    } finally {
      setRememberBusy(false);
    }
  };

  const retryVerify = async () => {
    setBusy(true);
    setErr("");
    try {
      const updated = await invoke<BgmAccountState>("bgm_account_status");
      onAccountChanged(updated);
      if (updated.verified !== false) setNote("账号校验已恢复");
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  const handleUnbind = async () => {
    const shown = (acct.username || "").trim();
    if (!window.confirm(`退出 Bangumi 账号${shown ? `「${shown}」` : ""}？本地追番状态会保留。`)) return;
    setBusy(true);
    setErr("");
    try {
      await invoke("bgm_account_unbind");
      onAccountChanged({ bound: false, verified: true, username: "", remember: acct.remember });
      onClose();
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="dhub-modal-mask" onClick={(e) => e.target === e.currentTarget && onClose()}>
      <div className="dhub-modal" role="dialog" aria-modal="true" aria-label="Bangumi 账号与同步设置">
        <div className="dhub-modal-hd">
          <h3>{acct.bound ? "Bangumi 同步设置" : "连接 Bangumi 账号"}</h3>
          <button type="button" className="dhub-icon-btn" onClick={onClose} aria-label="关闭">
            <IcoX size={16} />
          </button>
        </div>

        <div className="dhub-modal-body">
          {acct.bound && (
            <div className="dhub-bgm-card">
              <div className="dhub-conn-name">
                <span className={`dhub-dot${verifyFailed ? "" : " on"}`} />
                <b>{acct.username || "已连接"}</b>
                <span className="dhub-conn-user">共 {stats.total ?? 0} 部追番</span>
              </div>
              <div className="dhub-bgm-pills">
                <span>在看 {counts(3)}</span>
                <span>想看 {counts(1)}</span>
                <span>看过 {counts(2)}</span>
                <span>搁置 {counts(4)}</span>
                <span>放弃 {counts(5)}</span>
              </div>
            </div>
          )}

          {verifyFailed && (
            <div className="set-warn cv2-warn dhub-bgm-warn">
              <span>{authFailed ? "授权令牌已失效，请更换令牌" : "网络校验失败，请稍后重试"}</span>
              <div className="dhub-conn-acts">
                <button type="button" className="dhub-btn-ghost" disabled={busy} onClick={() => void retryVerify()}>
                  重试
                </button>
                <button type="button" className="dhub-btn-ghost" onClick={() => setRebindMode(true)}>
                  更换令牌
                </button>
              </div>
            </div>
          )}

          {showBindForm ? (
            <div className="dhub-bgm-form">
              <input
                className="cv2-input"
                type="password"
                value={token}
                onChange={(e) => setToken(e.target.value)}
                onKeyDown={(e) => e.key === "Enter" && !busy && void bindToken()}
                placeholder="粘贴 Bangumi Access Token"
                autoFocus
              />
              <label className="dhub-check-row">
                <input
                  type="checkbox"
                  checked={rememberNew}
                  disabled={busy}
                  onChange={(e) => setRememberNew(e.target.checked)}
                />
                <span>记住此账号（下次启动自动恢复）</span>
              </label>
              <div className="dhub-hint-txt">
                在 bangumi.tv 个人设置 -&gt; 访问令牌 生成，粘贴后即可自动同步追番状态。
              </div>
              <div className="dhub-modal-acts">
                {acct.bound && rebindMode && (
                  <button type="button" className="dhub-btn-ghost" onClick={() => setRebindMode(false)}>
                    取消
                  </button>
                )}
                <button
                  type="button"
                  className="pl-solid pl-h-sm"
                  disabled={busy || !token.trim()}
                  onClick={() => void bindToken()}
                >
                  {busy ? "验证连接中…" : acct.bound ? "更新令牌" : "连接 Bangumi"}
                </button>
              </div>
            </div>
          ) : (
            <>
              <div className="dhub-setting-row">
                <span className="dhub-setting-label">冲突同步策略</span>
                <div className="tcal-filter-pills">
                  {PRIORITY_OPTIONS.map((opt) => (
                    <button
                      key={opt.key}
                      type="button"
                      className={`tcal-fpill${priority === opt.key ? " on" : ""}`}
                      onClick={() => onPriorityChange(opt.key)}
                    >
                      {opt.label}
                    </button>
                  ))}
                </div>
              </div>

              <label className="dhub-check-row">
                <input
                  type="checkbox"
                  checked={acct.remember ?? true}
                  disabled={rememberBusy}
                  onChange={(e) => void toggleRemember(e.target.checked)}
                />
                <span>记住此账号（下次启动自动恢复）</span>
              </label>

              <div className="dhub-modal-acts">
                <button
                  type="button"
                  className="dhub-btn-ghost"
                  disabled={busy}
                  onClick={() => setRebindMode(true)}
                >
                  更换令牌
                </button>
                <button
                  type="button"
                  className="dhub-btn-ghost"
                  disabled={busy}
                  onClick={() => void handleUnbind()}
                >
                  <IcoLogout size={13} />
                  退出登录
                </button>
                <button
                  type="button"
                  className="pl-solid pl-h-sm"
                  disabled={syncBusy}
                  onClick={() => void onSyncNow(priority)}
                >
                  <IcoRefresh size={13} className={syncBusy ? "hist-sync-spin" : ""} />
                  {syncBusy ? "同步中…" : "立即同步"}
                </button>
              </div>
            </>
          )}

          {err && <div className="set-warn cv2-warn">{err}</div>}
          {note && !err && <div className="dhub-track-note">{note}</div>}
        </div>
      </div>
    </div>
  );
}
