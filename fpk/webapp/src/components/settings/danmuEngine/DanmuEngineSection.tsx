// components/settings/danmuEngine/DanmuEngineSection.tsx —— 内置多平台弹幕引擎设置总控台。
// 完整替代原生控制台，在一个统一、优雅的 Apple 风格设置分区内提供：
//   运行状态与接口总览 / 全量参数配置 / 匹配与接口调试 / 本地弹幕管理 / 弹幕推送 / 请求流水线诊断 / 运行日志。
import { useCallback, useEffect, useState } from "react";
import {
  Activity as IcoRecords,
  Copy as IcoCopy,
  FileText as IcoLogs,
  FlaskConical as IcoTest,
  FolderOpen as IcoLocal,
  Globe as IcoProxy,
  RefreshCw as IcoRefresh,
  Send as IcoPush,
  SlidersHorizontal as IcoConfig,
} from "@/components/icons";
import {
  fetchEngineConfig,
  fetchEngineEnvFile,
  fetchEngineProxyConfig,
  fetchEngineStatus,
  restartEngine,
  toggleEngine,
} from "../../../lib/builtinDanmu/api";
import { copyTextWithToast, formatUptime } from "../../../lib/builtinDanmu/logParser";
import type {
  BuiltinDanmuStatusInfo,
  DanmuEngineConfigResponse,
  EngineProxyConfig,
} from "../../../lib/builtinDanmu/types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../SettingsControls";
import { useSourceEnableConfirm } from "../SourceDisclaimerModal";
import { EngineConfigTab } from "./EngineConfigTab";
import { EngineLocalDanmuTab } from "./EngineLocalDanmuTab";
import { EngineLogsTab } from "./EngineLogsTab";
import { EngineProxyTab } from "./EngineProxyTab";
import { EnginePushTab } from "./EnginePushTab";
import { EngineRecordsTab } from "./EngineRecordsTab";
import { EngineTestTab } from "./EngineTestTab";

type EngineSubTab = "config" | "test" | "local" | "push" | "proxy" | "records" | "logs";

const SUB_TABS: { key: EngineSubTab; label: string; icon: typeof IcoConfig }[] = [
  { key: "config", label: "参数配置", icon: IcoConfig },
  { key: "test", label: "匹配与调试", icon: IcoTest },
  { key: "local", label: "本地弹幕", icon: IcoLocal },
  { key: "push", label: "弹幕推送", icon: IcoPush },
  { key: "proxy", label: "网络代理", icon: IcoProxy },
  { key: "records", label: "请求记录", icon: IcoRecords },
  { key: "logs", label: "运行日志", icon: IcoLogs },
];

export function DanmuEngineSection({
  canEditSources,
  refreshSeq = 0,
}: {
  canEditSources: boolean;
  refreshSeq?: number;
}) {
  const [subTab, setSubTab] = useState<EngineSubTab>("config");
  const [status, setStatus] = useState<BuiltinDanmuStatusInfo | null>(null);
  const [liveConfig, setLiveConfig] = useState<DanmuEngineConfigResponse | null>(null);
  const [envFileValues, setEnvFileValues] = useState<Record<string, string>>({});
  const [proxyCfg, setProxyCfg] = useState<EngineProxyConfig | null>(null);
  const [busy, setBusy] = useState(false);
  const { askConfirmEnable, modal: confirmModal } = useSourceEnableConfirm();

  const reloadAll = useCallback(async () => {
    try {
      const [st, envVals, pCfg] = await Promise.all([
        fetchEngineStatus(),
        fetchEngineEnvFile().catch(() => ({})),
        fetchEngineProxyConfig().catch(() => null),
      ]);
      setStatus(st);
      setEnvFileValues(envVals);
      setProxyCfg(pCfg);
      if (st.running) {
        try {
          const cfg = await fetchEngineConfig();
          setLiveConfig(cfg);
        } catch {
          setLiveConfig(null);
        }
      } else {
        setLiveConfig(null);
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
      const res = await toggleEngine(next);
      setStatus(res.status);
      if (!res.ok && res.error) {
        showAppToast(res.error);
      } else {
        showAppToast(next ? "内置弹幕引擎已启动" : "内置弹幕引擎已停止");
      }
      if (next && res.status.running) {
        await new Promise((r) => window.setTimeout(r, 600));
      }
      await reloadAll();
    } finally {
      setBusy(false);
    }
  };

  const handleToggle = (next: boolean) => {
    if (!canEditSources || busy) return;
    if (next) {
      askConfirmEnable(
        "内置多平台弹幕源引擎",
        () => doToggle(true),
        "开启后将由本机启动第三方弹幕聚合服务并联网检索各平台弹幕。",
      );
      return;
    }
    void doToggle(false);
  };

  const handleRestart = async () => {
    if (!canEditSources || busy) return;
    setBusy(true);
    try {
      const res = await restartEngine();
      setStatus(res.status);
      if (!res.ok && res.error) {
        showAppToast(res.error);
      } else {
        showAppToast("内置弹幕引擎已重启");
      }
      await new Promise((r) => window.setTimeout(r, 600));
      await reloadAll();
    } finally {
      setBusy(false);
    }
  };

  const origin = typeof window !== "undefined" ? window.location.origin : "";
  const apiToken = (
    liveConfig?.originalEnvVars?.TOKEN ||
    envFileValues.TOKEN ||
    status?.token ||
    "87654321"
  ).trim();
  const publicApiBase =
    apiToken && apiToken !== "87654321" && !/^\*+$/.test(apiToken)
      ? `${origin}/danmu-api/${encodeURIComponent(apiToken)}`
      : `${origin}/danmu-api`;

  const runtimeFlags = liveConfig?.envs ?? {};
  const defaultPushUrl =
    liveConfig?.originalEnvVars?.DANMU_PUSH_URL || envFileValues.DANMU_PUSH_URL || "";
  const activeSources = String(
    liveConfig?.originalEnvVars?.SOURCE_ORDER || envFileValues.SOURCE_ORDER || "",
  )
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
  const hasProxy = Boolean(
    (proxyCfg?.enabled && proxyCfg.server) ||
      (liveConfig?.originalEnvVars?.PROXY_URL || envFileValues.PROXY_URL || "").trim(),
  );

  return (
    <div className="spg-section dme-root">
      {/* ── 引擎总览与核心控制卡 ── */}
      <SettingsGroup
        title="引擎状态"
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
          label="启用内置多平台弹幕源引擎"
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
              ariaLabel="启用内置多平台弹幕源引擎"
              checked={!!status?.enabled}
              disabled={!canEditSources || busy}
              onChange={(v) => void handleToggle(v)}
            />
          }
        />

        <SettingsRow
          label="对外弹幕接口"
          stack
          control={
            <div className="spg-inline-group">
              <span className="spg-val-mono dme-endpoint-mono">{publicApiBase}</span>
              <button
                type="button"
                className="spg-btn"
                onClick={() => void copyTextWithToast(publicApiBase, "弹幕接口地址")}
              >
                <IcoCopy size={13} />
                <span>复制</span>
              </button>
            </div>
          }
        />

        <div className="spg-row is-block">
          <div className="dme-meta-strip">
            {liveConfig?.version && (
              <span className="dme-meta-chip">引擎 v{liveConfig.version}</span>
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
            {status?.running && (
              <>
                <span
                  className={`dme-meta-chip${runtimeFlags.localCacheValid ? " is-ok" : ""}`}
                >
                  文件缓存 {runtimeFlags.localCacheValid ? "就绪" : "未启用"}
                </span>
                <span className={`dme-meta-chip${hasProxy ? " is-ok" : ""}`}>
                  代理{" "}
                  {proxyCfg?.enabled && proxyCfg.server
                    ? proxyCfg.mode === "all"
                      ? "全局"
                      : "仅海外"
                    : hasProxy
                      ? "反代"
                      : "直连"}
                </span>
                {Boolean(runtimeFlags.localRedisValid || runtimeFlags.redisValid) && (
                  <span className="dme-meta-chip is-ok">Redis 已连接</span>
                )}
                {Boolean(runtimeFlags.aiValid) && (
                  <span className="dme-meta-chip is-ok">AI 匹配可用</span>
                )}
              </>
            )}
          </div>
        </div>
      </SettingsGroup>

      {/* ── 二级功能视图切换栏 ── */}
      <nav className="dme-subtab-bar" role="tablist" aria-label="弹幕源引擎功能视图">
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
              <Icon size={14} strokeWidth={2} />
              <span>{item.label}</span>
            </button>
          );
        })}
      </nav>

      {/* ── 子视图主体 ── */}
      <div className="dme-subtab-body" key={subTab}>
        {subTab === "config" && (
          <EngineConfigTab
            canEdit={canEditSources}
            running={!!status?.running}
            liveConfig={liveConfig}
            envFileValues={envFileValues}
            onReload={reloadAll}
          />
        )}
        {subTab === "test" && (
          <EngineTestTab
            canEdit={canEditSources}
            running={!!status?.running}
            activeSources={activeSources}
            hasProxy={hasProxy}
            onOpenConfig={() => setSubTab("config")}
            onOpenProxy={() => setSubTab("proxy")}
          />
        )}
        {subTab === "local" && (
          <EngineLocalDanmuTab canEdit={canEditSources} running={!!status?.running} />
        )}
        {subTab === "push" && (
          <EnginePushTab
            canEdit={canEditSources}
            running={!!status?.running}
            defaultPushUrl={defaultPushUrl}
            publicApiBase={publicApiBase}
            activeSources={activeSources}
            hasProxy={hasProxy}
            onOpenConfig={() => setSubTab("config")}
            onOpenProxy={() => setSubTab("proxy")}
            onSavedDefaultUrl={reloadAll}
          />
        )}
        {subTab === "proxy" && (
          <EngineProxyTab
            canEdit={canEditSources}
            running={!!status?.running}
            onSaved={reloadAll}
          />
        )}
        {subTab === "records" && <EngineRecordsTab running={!!status?.running} />}
        {subTab === "logs" && (
          <EngineLogsTab
            canEdit={canEditSources}
            running={!!status?.running}
            processLogs={status?.recentLogs ?? []}
            onRefreshStatus={reloadAll}
          />
        )}
      </div>
      {confirmModal}
    </div>
  );
}
