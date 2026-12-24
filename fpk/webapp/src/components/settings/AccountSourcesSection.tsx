// components/settings/AccountSourcesSection.tsx —— 「账号与数据源」设置分组。
// 复用现有 TraktConnectModal / BgmSettingsModal / useBgmSyncActions，支持一站式连接与管理。
import { useCallback, useEffect, useState } from "react";
import { ExternalLink as IcoExternal, LogOut as IcoLogout, Shield as IcoShield } from "@/components/icons";
import { invoke } from "@/platform";
import type { GatewayIdentity } from "../shell/LoginGate";
import type { BgmAccountState } from "../../types";
import type { BgmCollectStats } from "../discover/BgmAccountCard";
import { disconnectTrakt, fetchTraktStatus, type TraktStatus } from "../../lib/trakt";
import { TraktConnectModal } from "../discover/tracking/TraktConnectModal";
import { BgmSettingsModal } from "../discover/tracking/BgmSettingsModal";
import { useBgmSyncActions } from "../discover/tracking/usePlatformSync";
import { showAppToast } from "../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSegmented } from "./SettingsControls";

type AccountMode = "single" | "multi";

const ACCOUNT_MODE_OPTIONS: { value: AccountMode; label: string }[] = [
  { value: "multi", label: "多人使用" },
  { value: "single", label: "单人直连" },
];

export function AccountSourcesSection({
  gateway,
  mediaUsername,
  onLogout,
}: {
  gateway?: GatewayIdentity | null;
  mediaUsername?: string;
  onLogout?: () => void;
}) {
  const [trakt, setTrakt] = useState<TraktStatus | null>(null);
  const [traktModalOpen, setTraktModalOpen] = useState(false);
  const [traktBusy, setTraktBusy] = useState(false);

  const [bgmAcct, setBgmAcct] = useState<BgmAccountState>({ bound: false });
  const [bgmStats, setBgmStats] = useState<BgmCollectStats>({ total: 0, byType: {} });
  const [bgmModalOpen, setBgmModalOpen] = useState(false);

  const [accountMode, setAccountMode] = useState<AccountMode>("single");
  const [accountModeBusy, setAccountModeBusy] = useState(false);

  const loadAccountMode = useCallback(async () => {
    try {
      const r = await fetch("/app/anibox/api/bridge/webapp/account-mode", {
        method: "GET",
        credentials: "include",
      });
      const j = await r.json().catch(() => null);
      if (r.ok && j?.ok && (j.mode === "single" || j.mode === "multi")) {
        setAccountMode(j.mode);
      }
    } catch {
      /* ignore */
    }
  }, []);

  const refreshSources = useCallback(async () => {
    const [t, a, s] = await Promise.all([
      fetchTraktStatus().catch(() => null),
      invoke<BgmAccountState>("bgm_account_status").catch((): BgmAccountState => ({ bound: false })),
      invoke<BgmCollectStats>("bgm_collect_stats").catch((): BgmCollectStats => ({ total: 0, byType: {} })),
    ]);
    if (t) setTrakt(t);
    setBgmAcct(a);
    setBgmStats(s);
  }, []);

  useEffect(() => {
    void loadAccountMode();
    void refreshSources();
  }, [loadAccountMode, refreshSources]);

  const handleChangeAccountMode = async (next: AccountMode) => {
    if (accountModeBusy || next === accountMode) return;
    setAccountModeBusy(true);
    try {
      const r = await fetch("/app/anibox/api/bridge/webapp/account-mode", {
        method: "POST",
        credentials: "include",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ mode: next }),
      });
      const j = await r.json().catch(() => null);
      if (!r.ok || !j?.ok) {
        throw new Error(String(j?.error || `切换失败 (${r.status})`));
      }
      setAccountMode(next);
      showAppToast(
        next === "multi"
          ? "已切换为多人使用模式，账号与个人数据按浏览器隔离"
          : "已切换为单人直连模式，局域网新设备可复用当前会话",
      );
      void refreshSources();
    } catch (e) {
      showAppToast(e instanceof Error ? e.message : "切换账号模式失败");
    } finally {
      setAccountModeBusy(false);
    }
  };

  const bgmSync = useBgmSyncActions(refreshSources);

  const handleDisconnectTrakt = async () => {
    if (!window.confirm("断开 Trakt 账号连接？")) return;
    setTraktBusy(true);
    try {
      const next = await disconnectTrakt();
      setTrakt(next);
      showAppToast("已断开 Trakt 连接");
    } catch (e) {
      showAppToast(`断开失败：${String(e)}`);
    } finally {
      setTraktBusy(false);
    }
  };

  const isAdmin = !gateway?.viaGateway || !!gateway?.isAdmin;

  return (
    <div className="spg-section">
      <SettingsGroup title="飞牛影视账号">
        <SettingsRow
          label="连接方式"
          control={
            <span className="spg-status-pill">
              <i className="spg-dot ok" />
              独立端口直连
            </span>
          }
        />
        <SettingsRow
          label="当前账号"
          control={<span className="spg-val-text">{mediaUsername || "已登录"}</span>}
        />
        {isAdmin && (
          <SettingsRow
            label="使用模式"
            value={accountMode === "multi" ? "各浏览器独立账号与数据" : "服务端共享会话"}
            control={
              <SettingsSegmented
                options={ACCOUNT_MODE_OPTIONS}
                value={accountMode}
                onChange={(v) => void handleChangeAccountMode(v)}
                ariaLabel="账号使用模式"
                compact
              />
            }
          />
        )}
        {isAdmin && (
          <SettingsRow
            label="服务管理台"
            control={
              <a
                className="spg-btn"
                href="/app/anibox/admin/"
                target="_blank"
                rel="noopener noreferrer"
              >
                <IcoShield size={13} />
                打开后台
                <IcoExternal size={12} />
              </a>
            }
          />
        )}
        {onLogout && (
          <SettingsRow
            label="账号会话"
            control={
              <button type="button" className="spg-btn is-danger" onClick={onLogout}>
                <IcoLogout size={13} />
                切换账号 / 退出
              </button>
            }
          />
        )}
      </SettingsGroup>

      <SettingsGroup title="第三方账号与同步">
        <SettingsRow
          label="Trakt"
          control={
            <div className="spg-inline-group">
              <span className="spg-status-pill">
                <i className={`spg-dot${trakt?.connected ? " ok" : ""}`} />
                {trakt?.connected ? (trakt.username || "已连接") : "未连接"}
              </span>
              {trakt?.connected ? (
                <button
                  type="button"
                  className="spg-btn"
                  disabled={traktBusy}
                  onClick={() => void handleDisconnectTrakt()}
                >
                  断开
                </button>
              ) : (
                <button
                  type="button"
                  className="spg-btn is-primary"
                  onClick={() => setTraktModalOpen(true)}
                >
                  连接
                </button>
              )}
            </div>
          }
        />
        <SettingsRow
          label="Bangumi"
          control={
            <div className="spg-inline-group">
              <span className="spg-status-pill">
                <i className={`spg-dot${bgmAcct.bound ? " ok" : ""}`} />
                {bgmAcct.bound ? (bgmAcct.username || "已绑定") : "未绑定"}
              </span>
              <button
                type="button"
                className={`spg-btn${bgmAcct.bound ? "" : " is-primary"}`}
                onClick={() => setBgmModalOpen(true)}
              >
                {bgmAcct.bound ? "管理" : "绑定"}
              </button>
            </div>
          }
        />
      </SettingsGroup>

      {traktModalOpen && (
        <TraktConnectModal
          status={trakt}
          onStatusChanged={setTrakt}
          onConnected={(next) => {
            setTrakt(next);
            setTraktModalOpen(false);
            showAppToast("Trakt 连接成功");
          }}
          onClose={() => setTraktModalOpen(false)}
        />
      )}

      {bgmModalOpen && (
        <BgmSettingsModal
          acct={bgmAcct}
          stats={bgmStats}
          priority={bgmSync.priority}
          syncBusy={bgmSync.syncBusy}
          onPriorityChange={bgmSync.setPriority}
          onSyncNow={bgmSync.runBgmSync}
          onAccountChanged={(next) => {
            setBgmAcct(next);
            void refreshSources();
          }}
          onClose={() => setBgmModalOpen(false)}
        />
      )}
    </div>
  );
}
