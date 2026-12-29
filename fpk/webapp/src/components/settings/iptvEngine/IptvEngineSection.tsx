// components/settings/iptvEngine/IptvEngineSection.tsx —— 内置 akiralereal/iptv 直播源引擎设置总控台。
// 与「弹幕引擎」完全一致的 Apple 设置工作台结构：彻底去除原生后台，在一个界面内完整管理
// 139 个内置抓取模块、社区推荐多源与自定义订阅、800+ 频道多档编排、EPG 与规则、系统与代理及实时日志。
import { useCallback, useEffect, useState } from "react";
import {
  CalendarDays as IcoRules,
  Copy as IcoCopy,
  FileText as IcoLogs,
  Globe as IcoSystem,
  Layers as IcoModules,
  Link2 as IcoCustom,
  RefreshCw as IcoRefresh,
  Tv as IcoChannels,
} from "@/components/icons";
import { copyTextWithToast, formatUptime } from "../../../lib/builtinDanmu/logParser";
import {
  fetchBuiltinIptvStatus,
  fetchIptvExtractors,
  restartBuiltinIptv,
  toggleBuiltinIptv,
  triggerIptvRefreshAll,
} from "../../../lib/builtinIptv/api";
import type { BuiltinIptvStatusInfo } from "../../../lib/builtinIptv/types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../SettingsControls";
import { useSourceEnableConfirm } from "../SourceDisclaimerModal";
import { IptvChannelsTab } from "./IptvChannelsTab";
import { IptvCustomSourcesTab } from "./IptvCustomSourcesTab";
import { IptvLogsTab } from "./IptvLogsTab";
import { IptvModulesTab } from "./IptvModulesTab";
import { IptvRulesEpgTab } from "./IptvRulesEpgTab";
import { IptvSystemProxyTab } from "./IptvSystemProxyTab";

type IptvSubTab = "modules" | "custom" | "channels" | "rules" | "system" | "logs";

const SUB_TABS: { key: IptvSubTab; label: string; icon: typeof IcoModules }[] = [
  { key: "modules", label: "源管理", icon: IcoModules },
  { key: "custom", label: "自定义与多源", icon: IcoCustom },
  { key: "channels", label: "我的频道", icon: IcoChannels },
  { key: "rules", label: "EPG 与规则", icon: IcoRules },
  { key: "system", label: "系统与代理", icon: IcoSystem },
  { key: "logs", label: "运行日志", icon: IcoLogs },
];

export function IptvEngineSection({
  canEditSources,
  refreshSeq = 0,
}: {
  canEditSources: boolean;
  refreshSeq?: number;
}) {
  const [subTab, setSubTab] = useState<IptvSubTab>("modules");
  const [status, setStatus] = useState<BuiltinIptvStatusInfo | null>(null);
  const [danmuProxyReady, setDanmuProxyReady] = useState(false);
  const [moduleStats, setModuleStats] = useState<{ enabled: number; total: number; channels: number }>({
    enabled: 0,
    total: 0,
    channels: 0,
  });
  const [busy, setBusy] = useState(false);
  const [innerTick, setInnerTick] = useState(0);
  const { askConfirmEnable, modal: confirmModal } = useSourceEnableConfirm();

  const reloadAll = useCallback(async () => {
    try {
      const { status: st, danmuProxyReady: dp } = await fetchBuiltinIptvStatus();
      setStatus(st);
      setDanmuProxyReady(dp);
      if (st.running) {
        const ex = await fetchIptvExtractors().catch(() => null);
        if (ex?.modules) {
          setModuleStats({
            enabled: ex.modules.filter((m) => m.enabled).length,
            total: ex.modules.length,
            channels: ex.modules.reduce((acc, m) => acc + (m.health?.channelCount || 0), 0),
          });
        }
      }
    } catch {
      /* ignore */
    }
  }, []);

  useEffect(() => {
    void reloadAll();
  }, [reloadAll, refreshSeq]);

  const doToggle = async (next: boolean) => {
    if (!canEditSources || busy) return;
    setBusy(true);
    try {
      const res = await toggleBuiltinIptv(next);
      setStatus(res.status);
      if (!res.ok && res.error) {
        showAppToast(res.error);
      } else {
        showAppToast(next ? "内置直播源引擎已启动" : "内置直播源引擎已停止");
      }
      if (next && res.status.running) {
        await new Promise((r) => window.setTimeout(r, 900));
      }
      await reloadAll();
      setInnerTick((n) => n + 1);
      window.dispatchEvent(new Event("anibox:iptv-changed"));
    } finally {
      setBusy(false);
    }
  };

  const handleToggle = (next: boolean) => {
    if (!canEditSources || busy) return;
    if (next) {
      askConfirmEnable(
        "内置直播源引擎（IPTV）",
        () => doToggle(true),
        "开启后将启动第三方直播源聚合引擎；启动后仍需在「源管理 / 自定义与多源」中逐项手动确认开启所需直播源。",
      );
      return;
    }
    void doToggle(false);
  };

  const handleRestart = async () => {
    if (!canEditSources || busy) return;
    setBusy(true);
    try {
      const res = await restartBuiltinIptv();
      setStatus(res.status);
      if (!res.ok && res.error) {
        showAppToast(res.error);
      } else {
        showAppToast("内置直播源引擎已重启");
      }
      await new Promise((r) => window.setTimeout(r, 900));
      await reloadAll();
      setInnerTick((n) => n + 1);
    } finally {
      setBusy(false);
    }
  };

  const handleRefreshAll = async () => {
    if (!canEditSources || busy || !status?.running) return;
    setBusy(true);
    try {
      const msg = await triggerIptvRefreshAll();
      showAppToast(msg);
      window.setTimeout(() => {
        void reloadAll();
        setInnerTick((n) => n + 1);
        window.dispatchEvent(new Event("anibox:iptv-changed"));
      }, 2500);
    } catch (e) {
      showAppToast(`触发更新失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const origin = typeof window !== "undefined" ? window.location.origin : "";
  const rawPass = (status?.pass || "").trim();
  const passPrefix = rawPass && !/^\*+$/.test(rawPass) ? `/${encodeURIComponent(rawPass)}` : "";
  const m3uStd = `${origin}/iptv${passPrefix}/interface.m3u`;
  const m3uCompat = `${origin}/iptv${passPrefix}/interface.m3u?relay=1`;
  const m3uProxy = `${origin}/iptv${passPrefix}/interface.m3u?relay=2`;
  const txtUrl = `${origin}/iptv${passPrefix}/txt`;
  const epgUrl = `${origin}/iptv${passPrefix}/playback.xml`;

  return (
    <div className="spg-section dme-root">
      {/* ── 引擎状态总控卡 ── */}
      <SettingsGroup
        title="直播源引擎状态"
        action={
          <div className="spg-inline-group">
            <button
              type="button"
              className="spg-btn"
              disabled={busy}
              onClick={() => void reloadAll()}
            >
              <IcoRefresh size={13} />
              <span>刷新</span>
            </button>
            {canEditSources && status?.running && (
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={busy}
                onClick={() => void handleRefreshAll()}
              >
                <IcoRefresh size={13} />
                <span>更新全部频道</span>
              </button>
            )}
            {canEditSources && (
              <button
                type="button"
                className="spg-btn"
                disabled={busy || !status?.enabled}
                onClick={() => void handleRestart()}
              >
                <IcoRefresh size={13} />
                <span>重启引擎</span>
              </button>
            )}
          </div>
        }
      >
        <SettingsRow
          label="启用内置动态直播源引擎（akiralereal/iptv）"
          value={
            <span className="spg-status-pill">
              <i
                className={`spg-dot${
                  status?.running ? " ok" : status?.lastError ? " err" : ""
                }`}
              />
              {status?.running
                ? `运行中（端口 ${status.port}）`
                : status?.lastError || "未运行"}
            </span>
          }
          control={
            <SettingsSwitch
              ariaLabel="启用内置动态直播源引擎"
              checked={!!status?.enabled}
              disabled={!canEditSources || busy}
              onChange={(v) => void handleToggle(v)}
            />
          }
        />

        <SettingsRow
          label="对外统一订阅出口"
          stack
          control={
            <div className="iptv-endpoint-grid">
              <div className="iptv-endpoint-row">
                <span className="iptv-endpoint-label">普通版 M3U</span>
                <span className="spg-val-mono dme-endpoint-mono">{m3uStd}</span>
                <button
                  type="button"
                  className="spg-btn"
                  onClick={() => void copyTextWithToast(m3uStd, "普通版 M3U 地址")}
                >
                  <IcoCopy size={13} />
                  <span>复制</span>
                </button>
              </div>
              <div className="iptv-endpoint-row">
                <span className="iptv-endpoint-label">兼容版 M3U</span>
                <span className="spg-val-mono dme-endpoint-mono">{m3uCompat}</span>
                <button
                  type="button"
                  className="spg-btn"
                  onClick={() => void copyTextWithToast(m3uCompat, "兼容版 M3U 地址")}
                >
                  <IcoCopy size={13} />
                  <span>复制</span>
                </button>
              </div>
              <div className="iptv-endpoint-row">
                <span className="iptv-endpoint-label">全代理 M3U</span>
                <span className="spg-val-mono dme-endpoint-mono">{m3uProxy}</span>
                <button
                  type="button"
                  className="spg-btn"
                  onClick={() => void copyTextWithToast(m3uProxy, "全代理版 M3U 地址")}
                >
                  <IcoCopy size={13} />
                  <span>复制</span>
                </button>
              </div>
              <div className="iptv-endpoint-row">
                <span className="iptv-endpoint-label">TXT 订阅</span>
                <span className="spg-val-mono dme-endpoint-mono">{txtUrl}</span>
                <button
                  type="button"
                  className="spg-btn"
                  onClick={() => void copyTextWithToast(txtUrl, "TXT 订阅地址")}
                >
                  <IcoCopy size={13} />
                  <span>复制</span>
                </button>
              </div>
              <div className="iptv-endpoint-row">
                <span className="iptv-endpoint-label">EPG 节目单</span>
                <span className="spg-val-mono dme-endpoint-mono">{epgUrl}</span>
                <button
                  type="button"
                  className="spg-btn"
                  onClick={() => void copyTextWithToast(epgUrl, "EPG 节目单地址")}
                >
                  <IcoCopy size={13} />
                  <span>复制</span>
                </button>
              </div>
            </div>
          }
        />

        <div className="spg-row is-block">
          <div className="dme-meta-strip">
            {status?.version && (
              <span className="dme-meta-chip">iPTV v{status.version}</span>
            )}
            <span className="dme-meta-chip">
              Node {status?.nodeVersion || "未检测到 nodejs_v22"}
            </span>
            {status?.running && status.pid > 0 && (
              <span className="dme-meta-chip">PID {status.pid}</span>
            )}
            {status?.running && status.startedAt && (
              <span className="dme-meta-chip">已运行 {formatUptime(status.startedAt)}</span>
            )}
            {moduleStats.total > 0 && (
              <span className="dme-meta-chip is-ok">
                抓取模块 {moduleStats.enabled} / {moduleStats.total}
              </span>
            )}
            {moduleStats.channels > 0 && (
              <span className="dme-meta-chip is-ok">
                模块频道 {moduleStats.channels}+
              </span>
            )}
            <span className={`dme-meta-chip${status?.hasPass ? " is-ok" : ""}`}>
              访问保护 {status?.hasPass ? "已设密码" : "局域网直连"}
            </span>
          </div>
        </div>
      </SettingsGroup>

      {/* ── 二级功能导航栏 ── */}
      <div className="dme-subtab-bar" role="tablist" aria-label="直播源引擎子视图">
        {SUB_TABS.map((item) => {
          const Icon = item.icon;
          const active = subTab === item.key;
          return (
            <button
              key={item.key}
              type="button"
              role="tab"
              aria-selected={active}
              className={`dme-subtab-btn${active ? " on" : ""}`}
              onClick={() => setSubTab(item.key)}
            >
              <Icon size={14} strokeWidth={1.9} />
              <span>{item.label}</span>
            </button>
          );
        })}
      </div>

      {/* ── 二级视图正文 ── */}
      <div className="dme-subtab-body" key={subTab}>
        {subTab === "modules" && (
          <IptvModulesTab
            canEdit={canEditSources}
            running={!!status?.running}
            refreshTick={innerTick + refreshSeq}
          />
        )}
        {subTab === "custom" && (
          <IptvCustomSourcesTab
            canEdit={canEditSources}
            running={!!status?.running}
            refreshTick={innerTick + refreshSeq}
          />
        )}
        {subTab === "channels" && (
          <IptvChannelsTab
            canEdit={canEditSources}
            running={!!status?.running}
            passPrefix={passPrefix}
            refreshTick={innerTick + refreshSeq}
          />
        )}
        {subTab === "rules" && (
          <IptvRulesEpgTab
            canEdit={canEditSources}
            running={!!status?.running}
            refreshTick={innerTick + refreshSeq}
          />
        )}
        {subTab === "system" && (
          <IptvSystemProxyTab
            canEdit={canEditSources}
            running={!!status?.running}
            danmuProxyReady={danmuProxyReady}
            refreshTick={innerTick + refreshSeq}
            onSaved={reloadAll}
          />
        )}
        {subTab === "logs" && (
          <IptvLogsTab
            canEdit={canEditSources}
            running={!!status?.running}
            logs={status?.recentLogs || []}
            onReload={reloadAll}
          />
        )}
      </div>
      {confirmModal}
    </div>
  );
}
