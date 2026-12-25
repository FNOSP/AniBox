// components/settings/iptvEngine/IptvEngineSection.tsx —— 内置 IPTV 直播源聚合与测速引擎总控台。
// 与「弹幕引擎」保持完全一致的 Apple 设置工作台结构：
//   顶部引擎状态 + 每日定时动态更新控制 + 统一对外订阅出口 + 5 个二级功能页签。
import { useCallback, useEffect, useRef, useState } from "react";
import {
  Clock as IcoSchedule,
  Copy as IcoCopy,
  FileText as IcoLogs,
  Globe as IcoProxy,
  Link2 as IcoSources,
  RefreshCw as IcoRefresh,
  Tv as IcoChannels,
  X as IcoStop,
  Zap as IcoFast,
} from "@/components/icons";
import { copyTextWithToast } from "../../../lib/builtinDanmu/logParser";
import {
  fetchIptvEngineConfig,
  fetchIptvEngineStatus,
  formatIptvTime,
  saveIptvEngineConfig,
  toggleIptvEngine,
  triggerIptvSync,
} from "../../../lib/iptvEngine/api";
import type {
  IptvEngineConfig,
  IptvEngineStatus,
  IptvPresetTemplate,
} from "../../../lib/iptvEngine/types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../SettingsControls";
import { IptvChannelsTab } from "./IptvChannelsTab";
import { IptvLogsTab } from "./IptvLogsTab";
import { IptvProxyTab } from "./IptvProxyTab";
import { IptvScheduleTab } from "./IptvScheduleTab";
import { IptvSourcesTab } from "./IptvSourcesTab";

type IptvSubTab = "sources" | "schedule" | "channels" | "proxy" | "logs";

const SUB_TABS: { key: IptvSubTab; label: string; icon: typeof IcoSources }[] = [
  { key: "sources", label: "订阅源", icon: IcoSources },
  { key: "schedule", label: "更新与策略", icon: IcoSchedule },
  { key: "channels", label: "频道预览", icon: IcoChannels },
  { key: "proxy", label: "代理与 EPG", icon: IcoProxy },
  { key: "logs", label: "运行日志", icon: IcoLogs },
];

export function IptvEngineSection({
  canEditSources,
  refreshSeq = 0,
}: {
  canEditSources: boolean;
  refreshSeq?: number;
}) {
  const [subTab, setSubTab] = useState<IptvSubTab>("sources");
  const [status, setStatus] = useState<IptvEngineStatus | null>(null);
  const [config, setConfig] = useState<IptvEngineConfig | null>(null);
  const [presets, setPresets] = useState<IptvPresetTemplate[]>([]);
  const [danmuProxyReady, setDanmuProxyReady] = useState(false);
  const [busy, setBusy] = useState(false);
  const [saving, setSaving] = useState(false);
  const [innerTick, setInnerTick] = useState(0);
  const wasRunningRef = useRef(false);

  const reloadAll = useCallback(async () => {
    try {
      const [st, cfgPayload] = await Promise.all([
        fetchIptvEngineStatus(),
        fetchIptvEngineConfig(),
      ]);
      setStatus(st);
      setConfig(cfgPayload.config);
      setPresets(cfgPayload.presets);
      setDanmuProxyReady(cfgPayload.danmuProxyReady);
    } catch {
      /* ignore */
    }
  }, []);

  useEffect(() => {
    void reloadAll();
  }, [reloadAll, refreshSeq]);

  // 同步运行中每 1.2 秒轮询进度，结束时自动刷新列表与广播发现页刷新
  useEffect(() => {
    const running = !!status?.progress?.running;
    if (wasRunningRef.current && !running) {
      void reloadAll();
      setInnerTick((n) => n + 1);
      window.dispatchEvent(new Event("anibox:iptv-changed"));
    }
    wasRunningRef.current = running;
    if (!running) return;
    const id = window.setInterval(() => {
      void fetchIptvEngineStatus()
        .then((st) => setStatus(st))
        .catch(() => {});
    }, 1200);
    return () => window.clearInterval(id);
  }, [status?.progress?.running, reloadAll]);

  const handleToggle = async (next: boolean) => {
    if (!canEditSources || busy) return;
    setBusy(true);
    try {
      const st = await toggleIptvEngine(next);
      setStatus(st);
      setConfig((prev) => (prev ? { ...prev, enabled: next } : prev));
      window.dispatchEvent(new Event("anibox:iptv-changed"));
      showAppToast(next ? "已开启内置直播源引擎" : "已关闭内置直播源引擎");
    } catch (e) {
      showAppToast(`切换失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleSaveConfig = async (next: IptvEngineConfig, toastText: string) => {
    if (!canEditSources || saving) return;
    setSaving(true);
    try {
      const res = await saveIptvEngineConfig(next);
      setConfig(res.config);
      setStatus(res.status);
      window.dispatchEvent(new Event("anibox:iptv-changed"));
      showAppToast(toastText);
    } catch (e) {
      showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setSaving(false);
    }
  };

  const handleSync = async (skipProbe: boolean) => {
    if (!canEditSources || busy) return;
    setBusy(true);
    try {
      const res = await triggerIptvSync({ async: true, skipProbe });
      setStatus(res.status);
      showAppToast(skipProbe ? "已启动快速抓取（跳过测活）" : "已启动全量抓取与测活测速");
    } catch (e) {
      showAppToast(`启动更新失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleStopSync = async () => {
    if (!canEditSources) return;
    try {
      const res = await triggerIptvSync({ stop: true });
      setStatus(res.status);
      showAppToast("已发送停止信号");
    } catch {
      /* ignore */
    }
  };

  const origin = typeof window !== "undefined" ? window.location.origin : "";
  const rawToken = (config?.token || "").trim();
  const tokenPrefix =
    rawToken && !/^\*+$/.test(rawToken) ? `/${encodeURIComponent(rawToken)}` : "";
  const m3uUrl = `${origin}/iptv${tokenPrefix}/playlist.m3u`;
  const txtUrl = `${origin}/iptv${tokenPrefix}/playlist.txt`;
  const epgUrl =
    rawToken && !/^\*+$/.test(rawToken)
      ? `${origin}/iptv/epg.xml?token=${encodeURIComponent(rawToken)}`
      : `${origin}/iptv/epg.xml`;

  const prog = status?.progress;
  const isSyncing = !!prog?.running;
  const pct = (() => {
    if (!prog || !prog.running) return 0;
    if (prog.phase === "fetching" && prog.sourcesTotal > 0) {
      return Math.round((prog.sourcesDone / prog.sourcesTotal) * 35);
    }
    if (prog.phase === "merging") return 40;
    if (prog.phase === "probing" && prog.linesTotal > 0) {
      return 40 + Math.round((prog.linesChecked / prog.linesTotal) * 55);
    }
    if (prog.phase === "saving") return 98;
    return 15;
  })();

  return (
    <div className="spg-section dme-root">
      {/* ── 引擎总览与核心控制卡 ── */}
      <SettingsGroup
        title="直播源引擎状态"
        action={
          <div className="spg-inline-group">
            {isSyncing ? (
              canEditSources && (
                <button
                  type="button"
                  className="spg-btn"
                  onClick={() => void handleStopSync()}
                >
                  <IcoStop size={13} />
                  <span>停止更新</span>
                </button>
              )
            ) : (
              canEditSources && (
                <>
                  <button
                    type="button"
                    className="spg-btn"
                    disabled={busy || !status?.enabled}
                    onClick={() => void handleSync(true)}
                  >
                    <IcoFast size={13} />
                    <span>快速抓取</span>
                  </button>
                  <button
                    type="button"
                    className="spg-btn is-primary"
                    disabled={busy || !status?.enabled}
                    onClick={() => void handleSync(false)}
                  >
                    <IcoRefresh size={13} />
                    <span>立即更新与测速</span>
                  </button>
                </>
              )
            )}
          </div>
        }
      >
        <SettingsRow
          label="启用内置动态 IPTV 直播源引擎"
          value={
            <span className="spg-status-pill">
              <i
                className={`spg-dot${
                  status?.enabled && status?.hasSnapshot
                    ? " ok"
                    : status?.lastError
                      ? " err"
                      : ""
                }`}
              />
              {!status?.enabled
                ? "未启用"
                : isSyncing
                  ? prog?.message || "正在更新…"
                  : status?.lastError
                    ? status.lastError
                    : status?.hasSnapshot
                      ? `${status.stats.channelsCount} 个频道已就绪（${status.scheduleText}）`
                      : `运行中（${status.scheduleText}）`}
            </span>
          }
          control={
            <SettingsSwitch
              ariaLabel="启用内置动态 IPTV 直播源引擎"
              checked={!!status?.enabled}
              disabled={!canEditSources || busy}
              onChange={(v) => void handleToggle(v)}
            />
          }
        />

        {isSyncing && prog && (
          <div className="spg-row is-block">
            <div className="iptv-progress-card">
              <div className="iptv-progress-head">
                <span className="iptv-progress-title">{prog.message || "正在处理…"}</span>
                <span className="iptv-tag is-accent">{pct}%</span>
              </div>
              <div className="iptv-progress-track">
                <div className="iptv-progress-fill" style={{ width: `${Math.max(4, pct)}%` }} />
              </div>
              <div className="dme-meta-strip">
                <span className="dme-meta-chip">
                  订阅源 {prog.sourcesDone} / {prog.sourcesTotal}
                </span>
                {prog.linesTotal > 0 && (
                  <>
                    <span className="dme-meta-chip">
                      线路测活 {prog.linesChecked} / {prog.linesTotal}
                    </span>
                    <span className="dme-meta-chip is-ok">可用 {prog.aliveLines}</span>
                    <span className="dme-meta-chip">剔除 {prog.deadLines}</span>
                  </>
                )}
              </div>
            </div>
          </div>
        )}

        <SettingsRow
          label="对外统一订阅出口"
          stack
          control={
            <div className="iptv-endpoint-grid">
              <div className="iptv-endpoint-row">
                <span className="iptv-endpoint-label">M3U 订阅</span>
                <span className="spg-val-mono dme-endpoint-mono">{m3uUrl}</span>
                <button
                  type="button"
                  className="spg-btn"
                  onClick={() => void copyTextWithToast(m3uUrl, "M3U 订阅地址")}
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
                  onClick={() => void copyTextWithToast(epgUrl, "EPG 地址")}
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
            <span className="dme-meta-chip">
              已启用源 {status?.enabledCount ?? 0} / {status?.sourcesCount ?? 0}
            </span>
            <span className={`dme-meta-chip${status?.hasSnapshot ? " is-ok" : ""}`}>
              频道 {status?.stats.channelsCount ?? 0}（电台 {status?.stats.radioCount ?? 0}）
            </span>
            <span className="dme-meta-chip">
              有效线路 {status?.stats.aliveLines ?? 0}
            </span>
            {(status?.stats.deadFiltered ?? 0) > 0 && (
              <span className="dme-meta-chip">
                已淘汰死链 {status?.stats.deadFiltered}
              </span>
            )}
            <span className="dme-meta-chip">
              上次更新 {formatIptvTime(status?.lastUpdatedAt)}
            </span>
            <span className="dme-meta-chip">
              下次计划 {formatIptvTime(status?.nextRunAt)}
            </span>
            <span className={`dme-meta-chip${status?.proxyActive ? " is-ok" : ""}`}>
              代理 {status?.proxyLabel || "直连"}
            </span>
          </div>
        </div>
      </SettingsGroup>

      {/* ── 二级分段功能导航 ── */}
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

      {/* ── 二级视图内容 ── */}
      <div className="dme-subtab-body" key={subTab}>
        {config && subTab === "sources" && (
          <IptvSourcesTab
            canEdit={canEditSources}
            config={config}
            presets={presets}
            saving={saving}
            onSaveConfig={handleSaveConfig}
          />
        )}
        {config && subTab === "schedule" && (
          <IptvScheduleTab
            canEdit={canEditSources}
            config={config}
            saving={saving}
            onSaveConfig={handleSaveConfig}
          />
        )}
        {subTab === "channels" && <IptvChannelsTab refreshTick={innerTick + refreshSeq} />}
        {config && subTab === "proxy" && (
          <IptvProxyTab
            canEdit={canEditSources}
            config={config}
            danmuProxyReady={danmuProxyReady}
            saving={saving}
            onSaveConfig={handleSaveConfig}
          />
        )}
        {subTab === "logs" && (
          <IptvLogsTab canEdit={canEditSources} refreshTick={innerTick + refreshSeq} />
        )}
      </div>
    </div>
  );
}
