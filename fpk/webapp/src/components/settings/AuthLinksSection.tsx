// components/settings/AuthLinksSection.tsx —— 「授权与链接」设置分组。
// 管理外部客户端授权码（供桌面端/手机端连接接入）、当前服务地址复制与已授权设备管理。
import { useCallback, useEffect, useState } from "react";
import {
  Copy as IcoCopy,
  Eye as IcoEye,
  EyeOff as IcoEyeOff,
  RefreshCw as IcoRefresh,
  Trash2 as IcoTrash,
} from "@/components/icons";
import { copyTextWithToast } from "../../lib/builtinDanmu/logParser";
import {
  fetchClientAuthStatus,
  regenerateClientAuthCode,
  revokeClientInstance,
  toggleClientAuth,
  type ClientAuthSnapshot,
} from "../../lib/nasServicesApi";
import { showAppToast } from "../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "./SettingsControls";

function maskAuthCode(code: string): string {
  if (!code) return "未生成";
  if (code.length <= 14) return "••••••••••••";
  return `${code.slice(0, 9)}••••••••••••${code.slice(-6)}`;
}

export function AuthLinksSection({
  canEditSources,
  refreshSeq = 0,
}: {
  canEditSources: boolean;
  refreshSeq?: number;
}) {
  const [authSnap, setAuthSnap] = useState<ClientAuthSnapshot | null>(null);
  const [showCode, setShowCode] = useState(false);
  const [authBusy, setAuthBusy] = useState(false);

  const reloadAuth = useCallback(async () => {
    try {
      const a = await fetchClientAuthStatus();
      setAuthSnap(a);
    } catch {
      /* ignore */
    }
  }, []);

  useEffect(() => {
    void reloadAuth();
  }, [reloadAuth, refreshSeq]);

  const origin = typeof window !== "undefined" ? window.location.origin : "";

  const handleToggleAuth = async (next: boolean) => {
    if (!canEditSources || authBusy) return;
    setAuthBusy(true);
    try {
      const enabled = await toggleClientAuth(next);
      setAuthSnap((prev) => (prev ? { ...prev, enabled } : prev));
      showAppToast(enabled ? "已开启外部客户端授权服务" : "已关闭外部客户端授权服务");
    } finally {
      setAuthBusy(false);
    }
  };

  const handleRegenCode = async () => {
    if (!canEditSources || authBusy) return;
    setAuthBusy(true);
    try {
      const code = await regenerateClientAuthCode();
      setAuthSnap((prev) => (prev ? { ...prev, authCode: code, instances: [] } : prev));
      setShowCode(true);
      showAppToast("已重置授权码，旧设备需重新激活");
    } finally {
      setAuthBusy(false);
    }
  };

  const handleRevoke = async (instanceId: string) => {
    if (!canEditSources) return;
    await revokeClientInstance(instanceId, true);
    setAuthSnap((prev) =>
      prev ? { ...prev, instances: prev.instances.filter((x) => x.instanceId !== instanceId) } : prev,
    );
    showAppToast("已移除设备授权");
  };

  return (
    <div className="spg-section">
      <SettingsGroup title="外部客户端授权与连接">
        <SettingsRow
          label="启用外部客户端授权"
          control={
            <SettingsSwitch
              checked={!!authSnap?.enabled}
              onChange={(v) => void handleToggleAuth(v)}
              ariaLabel="启用外部客户端授权"
              disabled={!canEditSources || authBusy}
            />
          }
        />
        <SettingsRow
          label="服务地址"
          stack
          control={
            <div className="spg-inline-group">
              <span className="spg-val-mono dme-endpoint-mono">{origin || "当前地址"}</span>
              <button
                type="button"
                className="spg-btn"
                onClick={() => void copyTextWithToast(origin, "服务地址")}
              >
                <IcoCopy size={13} />
                <span>复制</span>
              </button>
            </div>
          }
        />
        <SettingsRow
          label="授权码"
          value={showCode ? authSnap?.authCode || "未生成" : maskAuthCode(authSnap?.authCode || "")}
          stack
          control={
            <div className="spg-inline-group">
              <button
                type="button"
                className="spg-btn"
                onClick={() => setShowCode((v) => !v)}
                aria-label={showCode ? "隐藏授权码" : "显示授权码"}
              >
                {showCode ? <IcoEyeOff size={13} /> : <IcoEye size={13} />}
                <span>{showCode ? "隐藏" : "显示"}</span>
              </button>
              <button
                type="button"
                className="spg-btn"
                disabled={!authSnap?.authCode}
                onClick={() => void copyTextWithToast(authSnap?.authCode || "", "授权码")}
              >
                <IcoCopy size={13} />
                <span>复制</span>
              </button>
              <button
                type="button"
                className="spg-btn"
                disabled={!canEditSources || authBusy}
                onClick={() => void handleRegenCode()}
              >
                <IcoRefresh size={13} />
                <span>重置</span>
              </button>
            </div>
          }
        />
      </SettingsGroup>

      {authSnap && authSnap.instances.length > 0 && (
        <SettingsGroup title={`已授权设备 (${authSnap.instances.length})`}>
          {authSnap.instances.map((inst) => (
            <SettingsRow
              key={inst.instanceId}
              label={inst.instanceLabel || inst.instanceId}
              value={[inst.platform, inst.clientVersion, inst.lastIp].filter(Boolean).join(" / ")}
              control={
                canEditSources ? (
                  <button
                    type="button"
                    className="spg-btn"
                    onClick={() => void handleRevoke(inst.instanceId)}
                    aria-label="移除设备"
                  >
                    <IcoTrash size={13} />
                    <span>移除</span>
                  </button>
                ) : undefined
              }
            />
          ))}
        </SettingsGroup>
      )}
    </div>
  );
}
