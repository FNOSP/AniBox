// components/settings/iptvEngine/IptvLogsTab.tsx —— 内置 akiralereal/iptv 运行日志与健康提醒。
import { useCallback, useEffect, useMemo, useState } from "react";
import { RefreshCw as IcoRefresh, Search as IcoSearch, Trash2 as IcoTrash } from "@/components/icons";
import { clearBuiltinIptvLogs, fetchIptvAlerts } from "../../../lib/builtinIptv/api";
import type { AkiraAlertItem } from "../../../lib/builtinIptv/types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup } from "../SettingsControls";

export function IptvLogsTab({
  canEdit,
  running,
  logs,
  onReload,
}: {
  canEdit: boolean;
  running: boolean;
  logs: string[];
  onReload: () => Promise<void>;
}) {
  const [query, setQuery] = useState("");
  const [alerts, setAlerts] = useState<AkiraAlertItem[]>([]);
  const [busy, setBusy] = useState(false);

  const loadAlerts = useCallback(async () => {
    if (!running) {
      setAlerts([]);
      return;
    }
    const list = await fetchIptvAlerts();
    setAlerts(list);
  }, [running]);

  useEffect(() => {
    void loadAlerts();
  }, [loadAlerts, logs.length]);

  const filtered = useMemo(() => {
    const kw = query.trim().toLowerCase();
    return [...logs].reverse().filter((l) => !kw || l.toLowerCase().includes(kw));
  }, [logs, query]);

  const handleRefresh = async () => {
    setBusy(true);
    try {
      await Promise.all([onReload(), loadAlerts()]);
    } finally {
      setBusy(false);
    }
  };

  const handleClear = async () => {
    if (!canEdit) return;
    try {
      await clearBuiltinIptvLogs();
      await onReload();
      showAppToast("已清空直播源引擎运行日志");
    } catch (e) {
      showAppToast(`清空失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  return (
    <div className="dme-tab-pane">
      {alerts.length > 0 && (
        <SettingsGroup title={`健康提醒（${alerts.length} 条）`}>
          <div className="spg-row is-block">
            <div style={{ display: "flex", flexDirection: "column", gap: 6 }}>
              {alerts.map((a, idx) => (
                <div
                  key={a.id || idx}
                  className={`iptv-test-banner ${a.level === "error" ? "is-err" : "is-ok"}`}
                >
                  <span>{a.title || a.source || "系统提醒"}</span>
                  <span>{a.message || ""}</span>
                </div>
              ))}
            </div>
          </div>
        </SettingsGroup>
      )}

      <SettingsGroup
        title={`引擎实时输出日志（${filtered.length} / ${logs.length} 条）`}
        action={
          <div className="spg-inline-group">
            <button
              type="button"
              className="spg-btn"
              disabled={busy}
              onClick={() => void handleRefresh()}
            >
              <IcoRefresh size={13} />
              <span>刷新</span>
            </button>
            {canEdit && (
              <button
                type="button"
                className="spg-btn"
                disabled={logs.length === 0}
                onClick={() => void handleClear()}
              >
                <IcoTrash size={13} />
                <span>清空</span>
              </button>
            )}
          </div>
        }
      >
        <div className="spg-row is-block">
          <div className="dme-toolbar" style={{ marginBottom: 10 }}>
            <div className="dme-search-box">
              <IcoSearch size={14} className="dme-search-ico" />
              <input
                className="dme-search-input"
                placeholder="搜索日志关键字、模块名称或错误信息"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
              />
            </div>
          </div>
          <pre className="dme-log-box">
            {filtered.length > 0 ? filtered.join("\n") : "暂无运行日志"}
          </pre>
        </div>
      </SettingsGroup>
    </div>
  );
}
