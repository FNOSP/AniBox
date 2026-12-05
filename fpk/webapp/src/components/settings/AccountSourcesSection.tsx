// components/settings/AccountSourcesSection.tsx —— 「账号与数据源」设置分组。
// 复用现有 TraktConnectModal / BgmSettingsModal / useBgmSyncActions，支持一站式连接与管理。
import { useCallback, useEffect, useState } from "react";
import { ExternalLink as IcoExternal, LogOut as IcoLogout, Shield as IcoShield } from "lucide-react";
import { invoke } from "@/platform";
import type { GatewayIdentity } from "../shell/LoginGate";
import type { BgmAccountState } from "../../types";
import type { BgmCollectStats } from "../discover/BgmAccountCard";
import { disconnectTrakt, fetchTraktStatus, type TraktStatus } from "../../lib/trakt";
import { TraktConnectModal } from "../discover/tracking/TraktConnectModal";
import { BgmSettingsModal } from "../discover/tracking/BgmSettingsModal";
import { useBgmSyncActions } from "../discover/tracking/usePlatformSync";
import { showAppToast } from "../../lib/metaApply";
import { SettingsGroup, SettingsRow } from "./SettingsControls";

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
    void refreshSources();
  }, [refreshSources]);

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

  const viaGateway = !!gateway?.viaGateway;
  const isAdmin = !!gateway?.isAdmin;

  return (
    <div className="spg-section">
      <SettingsGroup title="飞牛接入与会话">
        <SettingsRow
          label="接入方式"
          control={
            <span className="spg-status-pill">
              <i className={`spg-dot${viaGateway ? " ok" : ""}`} />
              {viaGateway ? "飞牛统一网关" : "局域网直连"}
            </span>
          }
        />
        {viaGateway && (
          <SettingsRow
            label="系统账号"
            control={
              <span className="spg-inline-group">
                <span className="spg-val-text">{gateway?.username || "已验证"}</span>
                <span className={`spg-role-tag${isAdmin ? " is-admin" : ""}`}>
                  {isAdmin ? "管理员" : "普通用户"}
                </span>
              </span>
            }
          />
        )}
        <SettingsRow
          label="飞牛影视账号"
          control={<span className="spg-val-text">{mediaUsername || "已授权"}</span>}
        />
        {isAdmin && (
          <SettingsRow
            label="服务管理台"
            control={
              <a
                className="spg-btn"
                href="/app/fntvplus/admin/"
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
            label="影视会话"
            control={
              <button type="button" className="spg-btn is-danger" onClick={onLogout}>
                <IcoLogout size={13} />
                重新授权 / 退出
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
