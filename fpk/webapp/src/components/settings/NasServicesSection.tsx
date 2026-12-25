// components/settings/NasServicesSection.tsx —— 「NAS 服务」设置分组。
// 管理：外部客户端授权码（供桌面端/手机端接入）、内置 danmu_api 弹幕引擎、NAS 智能片头片尾分析。
import { useCallback, useEffect, useState } from "react";
import {
  ChevronRight as IcoChevronRight,
  Copy as IcoCopy,
  Download as IcoDownload,
  Eye as IcoEye,
  EyeOff as IcoEyeOff,
  RefreshCw as IcoRefresh,
  RotateCcw as IcoRollback,
  Trash2 as IcoTrash,
} from "@/components/icons";
import {
  clearSmartSkipSegments,
  fetchBuiltinDanmuStatus,
  fetchClientAuthStatus,
  fetchSmartSkipSummary,
  regenerateClientAuthCode,
  restartBuiltinDanmu,
  revokeClientInstance,
  saveSmartSkipConfig,
  toggleBuiltinDanmu,
  toggleClientAuth,
  type BuiltinDanmuStatusInfo,
  type ClientAuthSnapshot,
  type SmartSkipConfigInfo,
  type SmartSkipSummaryInfo,
} from "../../lib/nasServicesApi";
import {
  fetchBuiltinIptvStatus,
  restartBuiltinIptv,
  toggleBuiltinIptv,
} from "../../lib/builtinIptv/api";
import type { BuiltinIptvStatusInfo } from "../../lib/builtinIptv/types";
import {
  checkBuiltinDuanjuUpdate,
  clearBuiltinDuanjuCache,
  fetchBuiltinDuanjuStatus,
  restartBuiltinDuanju,
  rollbackBuiltinDuanjuKernel,
  runBuiltinDuanjuUpdate,
  toggleBuiltinDuanju,
  toggleBuiltinDuanjuAutoUpdate,
  type BuiltinDuanjuStatusInfo,
} from "../../lib/builtinDuanjuApi";
import { showAppToast } from "../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "./SettingsControls";

function maskAuthCode(code: string): string {
  if (!code) return "未生成";
  if (code.length <= 14) return "••••••••••••";
  return `${code.slice(0, 9)}••••••••••••${code.slice(-6)}`;
}

async function copyText(text: string, label: string) {
  if (!text) {
    showAppToast(`${label}为空`);
    return;
  }
  // 1. 优先尝试现代 Clipboard API（HTTPS / localhost 安全上下文）
  if (typeof navigator !== "undefined" && navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
    try {
      await navigator.clipboard.writeText(text);
      showAppToast(`已复制${label}`);
      return;
    } catch {
      // 回落到 execCommand 降级方案
    }
  }
  // 2. HTTP 局域网降级兜底：隐藏 textarea + document.execCommand("copy")
  try {
    const ta = document.createElement("textarea");
    ta.value = text;
    ta.setAttribute("readonly", "");
    ta.style.position = "fixed";
    ta.style.top = "-9999px";
    ta.style.left = "-9999px";
    ta.style.opacity = "0";
    document.body.appendChild(ta);
    ta.focus();
    ta.select();
    ta.setSelectionRange(0, text.length);
    const ok = document.execCommand("copy");
    document.body.removeChild(ta);
    if (ok) {
      showAppToast(`已复制${label}`);
      return;
    }
  } catch {
    /* ignore */
  }
  showAppToast(`复制${label}失败，请手动复制`);
}

export function NasServicesSection({
  canEditSources,
  refreshSeq = 0,
  onOpenSmartSkip,
  onOpenDanmuEngine,
  onOpenIptvEngine,
}: {
  canEditSources: boolean;
  refreshSeq?: number;
  onOpenSmartSkip?: () => void;
  onOpenDanmuEngine?: () => void;
  onOpenIptvEngine?: () => void;
}) {
  const [authSnap, setAuthSnap] = useState<ClientAuthSnapshot | null>(null);
  const [showCode, setShowCode] = useState(false);
  const [authBusy, setAuthBusy] = useState(false);

  const [danmuSt, setDanmuSt] = useState<BuiltinDanmuStatusInfo | null>(null);
  const [danmuBusy, setDanmuBusy] = useState(false);

  const [iptvSt, setIptvSt] = useState<BuiltinIptvStatusInfo | null>(null);
  const [iptvBusy, setIptvBusy] = useState(false);

  const [duanjuSt, setDuanjuSt] = useState<BuiltinDuanjuStatusInfo | null>(null);
  const [duanjuBusy, setDuanjuBusy] = useState(false);

  const [skipSum, setSkipSum] = useState<SmartSkipSummaryInfo | null>(null);
  const [skipBusy, setSkipBusy] = useState(false);

  const reloadAll = useCallback(async () => {
    try {
      const [a, d, s, ip, dj] = await Promise.all([
        fetchClientAuthStatus(),
        fetchBuiltinDanmuStatus(),
        fetchSmartSkipSummary(),
        fetchBuiltinIptvStatus()
          .then((r) => r.status)
          .catch(() => null),
        fetchBuiltinDuanjuStatus().catch(() => null),
      ]);
      setAuthSnap(a);
      setDanmuSt(d);
      setSkipSum(s);
      setIptvSt(ip);
      setDuanjuSt(dj);
    } catch {
      /* ignore */
    }
  }, []);

  useEffect(() => {
    void reloadAll();
  }, [reloadAll, refreshSeq]);

  // 内核正在热更新时自动每 2.5 秒轮询进度
  useEffect(() => {
    if (!duanjuSt?.updating) return;
    const t = window.setInterval(() => {
      void fetchBuiltinDuanjuStatus()
        .then((st) => {
          setDuanjuSt(st);
          if (!st.updating) {
            window.dispatchEvent(new Event("anibox:duanju-changed"));
          }
        })
        .catch(() => {});
    }, 2500);
    return () => window.clearInterval(t);
  }, [duanjuSt?.updating]);

  const origin = typeof window !== "undefined" ? window.location.origin : "";
  const danmuPublicUrl = `${origin}/danmu-api`;
  const iptvPublicUrl = `${origin}/iptv/interface.m3u`;
  const duanjuPublicUrl = `${origin}/api/v1/duanju`;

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

  const handleToggleDanmu = async (next: boolean) => {
    if (!canEditSources || danmuBusy) return;
    setDanmuBusy(true);
    try {
      const res = await toggleBuiltinDanmu(next);
      setDanmuSt(res.status);
      if (!res.ok && res.error) {
        showAppToast(res.error);
      } else {
        showAppToast(next ? "内置弹幕源引擎已启动" : "内置弹幕源引擎已停止");
      }
    } finally {
      setDanmuBusy(false);
    }
  };

  const handleRestartDanmu = async () => {
    if (!canEditSources || danmuBusy) return;
    setDanmuBusy(true);
    try {
      const res = await restartBuiltinDanmu();
      setDanmuSt(res.status);
      if (!res.ok && res.error) {
        showAppToast(res.error);
      } else {
        showAppToast("内置弹幕源引擎已重启");
      }
    } finally {
      setDanmuBusy(false);
    }
  };

  const handleToggleIptv = async (next: boolean) => {
    if (!canEditSources || iptvBusy) return;
    setIptvBusy(true);
    try {
      const res = await toggleBuiltinIptv(next);
      setIptvSt(res.status);
      window.dispatchEvent(new Event("anibox:iptv-changed"));
      if (!res.ok && res.error) {
        showAppToast(res.error);
      } else {
        showAppToast(next ? "内置直播源引擎已启动" : "内置直播源引擎已停止");
      }
    } catch (e) {
      showAppToast(`操作失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setIptvBusy(false);
    }
  };

  const handleRestartIptv = async () => {
    if (!canEditSources || iptvBusy) return;
    setIptvBusy(true);
    try {
      const res = await restartBuiltinIptv();
      setIptvSt(res.status);
      if (!res.ok && res.error) {
        showAppToast(res.error);
      } else {
        showAppToast("内置直播源引擎已重启");
      }
    } catch (e) {
      showAppToast(`重启失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setIptvBusy(false);
    }
  };

  const handleToggleDuanju = async (next: boolean) => {
    if (!canEditSources || duanjuBusy) return;
    setDuanjuBusy(true);
    try {
      const res = await toggleBuiltinDuanju(next);
      setDuanjuSt(res.status);
      window.dispatchEvent(new Event("anibox:duanju-changed"));
      if (!res.ok && res.error) showAppToast(res.error);
      else showAppToast(next ? "内置红果短剧引擎已启动" : "内置红果短剧引擎已停止");
    } catch (e) {
      showAppToast(`操作失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setDuanjuBusy(false);
    }
  };

  const handleRestartDuanju = async () => {
    if (!canEditSources || duanjuBusy) return;
    setDuanjuBusy(true);
    try {
      const res = await restartBuiltinDuanju();
      setDuanjuSt(res.status);
      window.dispatchEvent(new Event("anibox:duanju-changed"));
      showAppToast(res.ok ? "内置红果短剧引擎已重启" : res.error || "重启失败");
    } catch (e) {
      showAppToast(`重启失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setDuanjuBusy(false);
    }
  };

  const handleCheckDuanjuUpdate = async () => {
    if (duanjuBusy) return;
    setDuanjuBusy(true);
    try {
      const res = await checkBuiltinDuanjuUpdate();
      setDuanjuSt(res.status);
      if (!res.ok) {
        showAppToast(res.error || "检查更新失败");
      } else if (res.check?.hasUpdate) {
        showAppToast(`发现上游新内核 v${res.check.latestVersion}，可一键更新`);
      } else {
        showAppToast(`当前内核 v${res.check?.currentVersion || res.status.version || ""} 已是最新`);
      }
    } catch (e) {
      showAppToast(`检查更新失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setDuanjuBusy(false);
    }
  };

  const handleRunDuanjuUpdate = async () => {
    if (!canEditSources || duanjuBusy) return;
    setDuanjuBusy(true);
    try {
      const res = await runBuiltinDuanjuUpdate();
      setDuanjuSt(res.status);
      showAppToast(res.message || "已开始在后台检查并热更新内核");
    } catch (e) {
      showAppToast(`更新启动失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setDuanjuBusy(false);
    }
  };

  const handleToggleDuanjuAutoUpdate = async (next: boolean) => {
    if (!canEditSources || duanjuBusy) return;
    setDuanjuBusy(true);
    try {
      const res = await toggleBuiltinDuanjuAutoUpdate(next);
      setDuanjuSt(res.status);
      showAppToast(next ? "已开启红果内核自动更新" : "已关闭红果内核自动更新");
    } catch (e) {
      showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setDuanjuBusy(false);
    }
  };

  const handleClearDuanjuCache = async () => {
    if (!canEditSources || duanjuBusy) return;
    setDuanjuBusy(true);
    try {
      const res = await clearBuiltinDuanjuCache();
      setDuanjuSt(res.status);
      showAppToast(`已清理 ${res.removed} 个缓存文件（释放 ${(res.freed / 1048576).toFixed(1)} MB）`);
    } catch (e) {
      showAppToast(`清理失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setDuanjuBusy(false);
    }
  };

  const handleRollbackDuanju = async () => {
    if (!canEditSources || duanjuBusy) return;
    setDuanjuBusy(true);
    try {
      const res = await rollbackBuiltinDuanjuKernel();
      setDuanjuSt(res.status);
      window.dispatchEvent(new Event("anibox:duanju-changed"));
      showAppToast(res.ok ? res.message || "已回滚内核版本" : res.error || "回滚失败");
    } catch (e) {
      showAppToast(`回滚失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setDuanjuBusy(false);
    }
  };

  const handlePatchSkip = async (patch: Partial<SmartSkipConfigInfo>) => {
    if (!canEditSources || !skipSum || skipBusy) return;
    const nextCfg: SmartSkipConfigInfo = { ...skipSum.config, ...patch };
    setSkipSum({ ...skipSum, config: nextCfg });
    setSkipBusy(true);
    try {
      const saved = await saveSmartSkipConfig(nextCfg);
      setSkipSum((prev) => (prev ? { ...prev, config: saved } : prev));
    } finally {
      setSkipBusy(false);
    }
  };

  const handleClearSkip = async () => {
    if (!canEditSources || skipBusy) return;
    setSkipBusy(true);
    try {
      await clearSmartSkipSegments();
      setSkipSum((prev) => (prev ? { ...prev, segmentCount: 0 } : prev));
      showAppToast("已清空片头片尾分析缓存");
    } finally {
      setSkipBusy(false);
    }
  };

  return (
    <div className="spg-section">
      <SettingsGroup title="客户端授权码">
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
          value={origin || "当前地址"}
          control={
            <button
              type="button"
              className="spg-btn"
              onClick={() => void copyText(origin, "服务地址")}
            >
              <IcoCopy size={14} />
              <span>复制</span>
            </button>
          }
        />
        <SettingsRow
          label="授权码"
          value={showCode ? authSnap?.authCode || "未生成" : maskAuthCode(authSnap?.authCode || "")}
          stack
          control={
            <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
              <button
                type="button"
                className="spg-btn"
                onClick={() => setShowCode((v) => !v)}
                aria-label={showCode ? "隐藏授权码" : "显示授权码"}
              >
                {showCode ? <IcoEyeOff size={14} /> : <IcoEye size={14} />}
                <span>{showCode ? "隐藏" : "显示"}</span>
              </button>
              <button
                type="button"
                className="spg-btn"
                disabled={!authSnap?.authCode}
                onClick={() => void copyText(authSnap?.authCode || "", "授权码")}
              >
                <IcoCopy size={14} />
                <span>复制</span>
              </button>
              <button
                type="button"
                className="spg-btn"
                disabled={!canEditSources || authBusy}
                onClick={() => void handleRegenCode()}
              >
                <IcoRefresh size={14} />
                <span>重置</span>
              </button>
            </div>
          }
        />
        {authSnap && authSnap.instances.length > 0 && (
          <div style={{ padding: "8px 16px 12px", borderTop: "1px solid var(--border-subtle, rgba(128,128,128,0.14))" }}>
            {authSnap.instances.map((inst) => (
              <div
                key={inst.instanceId}
                style={{
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "space-between",
                  gap: 12,
                  padding: "6px 0",
                  fontSize: 13,
                }}
              >
                <div>
                  <div style={{ fontWeight: 500 }}>
                    {inst.instanceLabel || inst.instanceId}
                  </div>
                  <div style={{ fontSize: 12, opacity: 0.65 }}>
                    {[inst.platform, inst.clientVersion, inst.lastIp].filter(Boolean).join(" / ")}
                  </div>
                </div>
                {canEditSources && (
                  <button
                    type="button"
                    className="spg-btn"
                    onClick={() => void handleRevoke(inst.instanceId)}
                    aria-label="移除设备"
                  >
                    <IcoTrash size={14} />
                    <span>移除</span>
                  </button>
                )}
              </div>
            ))}
          </div>
        )}
      </SettingsGroup>

      <SettingsGroup
        title="内置多平台弹幕源引擎"
        action={
          <div className="spg-inline-group">
            {onOpenDanmuEngine && (
              <button
                type="button"
                className="spg-btn is-primary"
                onClick={onOpenDanmuEngine}
              >
                <span>打开引擎详情</span>
                <IcoChevronRight size={14} />
              </button>
            )}
            {canEditSources && (
              <button
                type="button"
                className="spg-btn"
                disabled={danmuBusy}
                onClick={() => void handleRestartDanmu()}
              >
                <IcoRefresh size={14} />
                <span>重启</span>
              </button>
            )}
          </div>
        }
      >
        <SettingsRow
          label="启用内置多平台弹幕源引擎"
          control={
            <SettingsSwitch
              checked={!!danmuSt?.enabled}
              onChange={(v) => void handleToggleDanmu(v)}
              ariaLabel="启用内置多平台弹幕源引擎"
              disabled={!canEditSources || danmuBusy}
            />
          }
        />
        <SettingsRow
          label="运行状态"
          value={
            <span className="spg-status-pill">
              <i
                className={`spg-dot${
                  danmuSt?.running ? " ok" : danmuSt?.lastError ? " err" : ""
                }`}
              />
              {danmuSt?.running
                ? `运行中 (127.0.0.1:${danmuSt.port})`
                : danmuSt?.lastError || "未运行"}
            </span>
          }
        />
        <SettingsRow
          label="Node.js 运行时"
          value={danmuSt?.nodeVersion ? `${danmuSt.nodeVersion}` : "未检测到 nodejs_v22"}
        />
        <SettingsRow
          label="统一弹幕接口"
          value={danmuPublicUrl}
          control={
            <button
              type="button"
              className="spg-btn"
              onClick={() => void copyText(danmuPublicUrl, "弹幕接口地址")}
            >
              <IcoCopy size={14} />
              <span>复制</span>
            </button>
          }
        />
      </SettingsGroup>

      <SettingsGroup
        title="内置动态 IPTV 直播源引擎"
        action={
          <div className="spg-inline-group">
            {onOpenIptvEngine && (
              <button
                type="button"
                className="spg-btn is-primary"
                onClick={onOpenIptvEngine}
              >
                <span>打开引擎详情</span>
                <IcoChevronRight size={14} />
              </button>
            )}
            {canEditSources && (
              <button
                type="button"
                className="spg-btn"
                disabled={iptvBusy || !iptvSt?.enabled}
                onClick={() => void handleRestartIptv()}
              >
                <IcoRefresh size={14} />
                <span>重启</span>
              </button>
            )}
          </div>
        }
      >
        <SettingsRow
          label="启用内置动态 IPTV 直播源引擎"
          control={
            <SettingsSwitch
              checked={!!iptvSt?.enabled}
              onChange={(v) => void handleToggleIptv(v)}
              ariaLabel="启用内置动态 IPTV 直播源引擎"
              disabled={!canEditSources || iptvBusy}
            />
          }
        />
        <SettingsRow
          label="运行状态"
          value={
            <span className="spg-status-pill">
              <i
                className={`spg-dot${
                  iptvSt?.running ? " ok" : iptvSt?.lastError ? " err" : ""
                }`}
              />
              {iptvSt?.running
                ? `运行中 (127.0.0.1:${iptvSt.port}${iptvSt.version ? ` v${iptvSt.version}` : ""})`
                : iptvSt?.lastError || "未运行"}
            </span>
          }
        />
        <SettingsRow
          label="统一 M3U 订阅接口"
          value={iptvPublicUrl}
          control={
            <button
              type="button"
              className="spg-btn"
              onClick={() => void copyText(iptvPublicUrl, "M3U 订阅地址")}
            >
              <IcoCopy size={14} />
              <span>复制</span>
            </button>
          }
        />
      </SettingsGroup>

      <SettingsGroup
        title="内置红果短剧引擎"
        action={
          <div className="spg-inline-group">
            <button
              type="button"
              className="spg-btn"
              disabled={duanjuBusy || !!duanjuSt?.updating}
              onClick={() => void handleCheckDuanjuUpdate()}
            >
              <IcoRefresh size={14} />
              <span>检查更新</span>
            </button>
            {canEditSources && (
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={duanjuBusy || !!duanjuSt?.updating}
                onClick={() => void handleRunDuanjuUpdate()}
              >
                <IcoDownload size={14} />
                <span>
                  {duanjuSt?.updating
                    ? "更新中…"
                    : duanjuSt?.hasUpdate && duanjuSt.latestVersion
                      ? `更新 v${duanjuSt.latestVersion}`
                      : "热更新内核"}
                </span>
              </button>
            )}
            {canEditSources && duanjuSt?.canRollback && (
              <button
                type="button"
                className="spg-btn"
                disabled={duanjuBusy || !!duanjuSt?.updating}
                onClick={() => void handleRollbackDuanju()}
              >
                <IcoRollback size={14} />
                <span>回滚</span>
              </button>
            )}
            {canEditSources && (
              <button
                type="button"
                className="spg-btn"
                disabled={duanjuBusy || !duanjuSt?.enabled || !!duanjuSt?.updating}
                onClick={() => void handleRestartDuanju()}
              >
                <IcoRefresh size={14} />
                <span>重启</span>
              </button>
            )}
          </div>
        }
      >
        <SettingsRow
          label="启用内置红果短剧引擎"
          control={
            <SettingsSwitch
              checked={!!duanjuSt?.enabled}
              onChange={(v) => void handleToggleDuanju(v)}
              ariaLabel="启用内置红果短剧引擎"
              disabled={!canEditSources || duanjuBusy || !!duanjuSt?.updating}
            />
          }
        />
        <SettingsRow
          label="自动连接上游更新内核"
          control={
            <SettingsSwitch
              checked={duanjuSt?.autoUpdate !== false}
              onChange={(v) => void handleToggleDuanjuAutoUpdate(v)}
              ariaLabel="自动连接上游更新内核"
              disabled={!canEditSources || duanjuBusy}
            />
          }
        />
        <SettingsRow
          label="运行状态"
          value={
            <span className="spg-status-pill">
              <i
                className={`spg-dot${
                  duanjuSt?.running ? " ok" : duanjuSt?.lastError ? " err" : ""
                }`}
              />
              {duanjuSt?.updating
                ? duanjuSt.updatePhase || "正在热更新上游内核…"
                : duanjuSt?.running
                  ? `运行中 (127.0.0.1:${duanjuSt.port}${duanjuSt.version ? ` v${duanjuSt.version}` : ""}${duanjuSt.source === "updated" ? " 热更新" : ""})`
                  : duanjuSt?.lastError || "未运行"}
            </span>
          }
        />
        <SettingsRow
          label="上游内核版本"
          value={
            duanjuSt?.lastUpdateError
              ? `当前 v${duanjuSt.version || "?"}（${duanjuSt.lastUpdateError}）`
              : duanjuSt?.hasUpdate && duanjuSt.latestVersion
                ? `当前 v${duanjuSt.version || "?"} / 最新 v${duanjuSt.latestVersion}`
                : `v${duanjuSt?.version || "未就绪"}`
          }
        />
        <SettingsRow
          label="解密流缓存"
          value={`${duanjuSt?.cacheFiles ?? 0} 个文件 (${((duanjuSt?.cacheBytes ?? 0) / 1048576).toFixed(1)} MB)`}
          control={
            canEditSources && (duanjuSt?.cacheFiles ?? 0) > 0 ? (
              <button
                type="button"
                className="spg-btn"
                disabled={duanjuBusy}
                onClick={() => void handleClearDuanjuCache()}
              >
                <IcoTrash size={14} />
                <span>清理缓存</span>
              </button>
            ) : undefined
          }
        />
        <SettingsRow
          label="跨端共享接口"
          value={duanjuPublicUrl}
          control={
            <button
              type="button"
              className="spg-btn"
              onClick={() => void copyText(duanjuPublicUrl, "短剧服务地址")}
            >
              <IcoCopy size={14} />
              <span>复制</span>
            </button>
          }
        />
      </SettingsGroup>

      <SettingsGroup
        title="NAS 智能跳过片头片尾"
        action={
          <div style={{ display: "flex", gap: 8 }}>
            {onOpenSmartSkip && (
              <button
                type="button"
                className="spg-btn"
                onClick={onOpenSmartSkip}
              >
                <span>打开分析管理页</span>
              </button>
            )}
            {canEditSources && (skipSum?.segmentCount ?? 0) > 0 && (
              <button
                type="button"
                className="spg-btn"
                disabled={skipBusy}
                onClick={() => void handleClearSkip()}
              >
                <IcoTrash size={14} />
                <span>清空缓存</span>
              </button>
            )}
          </div>
        }
      >
        <SettingsRow
          label="启用本地分析结果"
          control={
            <SettingsSwitch
              checked={!!skipSum?.config.enabled}
              onChange={(v) => void handlePatchSkip({ enabled: v })}
              ariaLabel="启用本地分析结果"
              disabled={!canEditSources || skipBusy}
            />
          }
        />
        <SettingsRow
          label="跳过片头"
          control={
            <SettingsSwitch
              checked={!!skipSum?.config.skipIntro}
              onChange={(v) => void handlePatchSkip({ skipIntro: v })}
              ariaLabel="跳过片头"
              disabled={!canEditSources || skipBusy}
            />
          }
        />
        <SettingsRow
          label="跳过片尾"
          control={
            <SettingsSwitch
              checked={!!skipSum?.config.skipCredits}
              onChange={(v) => void handlePatchSkip({ skipCredits: v })}
              ariaLabel="跳过片尾"
              disabled={!canEditSources || skipBusy}
            />
          }
        />
        <SettingsRow
          label="自动跳过"
          control={
            <SettingsSwitch
              checked={!!skipSum?.config.autoSkip}
              onChange={(v) => void handlePatchSkip({ autoSkip: v })}
              ariaLabel="自动跳过"
              disabled={!canEditSources || skipBusy}
            />
          }
        />
        <SettingsRow
          label="本机分析引擎"
          value={skipSum?.ffmpegReady ? "ffmpeg 已就绪" : "未检测到 ffmpeg"}
        />
        <SettingsRow
          label="已缓存剧集分段"
          value={`${skipSum?.segmentCount ?? 0} 集`}
        />
      </SettingsGroup>
    </div>
  );
}
