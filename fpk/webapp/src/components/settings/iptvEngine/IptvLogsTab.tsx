// components/settings/iptvEngine/IptvLogsTab.tsx —— 内置 IPTV 引擎抓取、测活与定时调度运行日志查看器。
import { useCallback, useEffect, useMemo, useState } from "react";
import { RefreshCw as IcoRefresh, Search as IcoSearch, Trash2 as IcoTrash } from "@/components/icons";
import { clearIptvEngineLogs, fetchIptvEngineLogs } from "../../../lib/iptvEngine/api";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup } from "../SettingsControls";

export function IptvLogsTab({
  canEdit,
  refreshTick,
}: {
  canEdit: boolean;
  refreshTick: number;
}) {
  const [logs, setLogs] = useState<string[]>([]);
  const [loading, setLoading] = useState(false);
  const [query, setQuery] = useState("");
  const [level, setLevel] = useState<"ALL" | "INFO" | "WARN" | "ERROR">("ALL");

  const loadLogs = useCallback(async () => {
    setLoading(true);
    try {
      const list = await fetchIptvEngineLogs();
      setLogs(list);
    } catch {
      /* ignore */
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadLogs();
  }, [loadLogs, refreshTick]);

  const handleClear = async () => {
    if (!canEdit) return;
    try {
      await clearIptvEngineLogs();
      setLogs([]);
      showAppToast("已清空直播源引擎日志");
    } catch (e) {
      showAppToast(`清空失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const filtered = useMemo(() => {
    const kw = query.trim().toLowerCase();
    return [...logs].reverse().filter((line) => {
      if (level !== "ALL" && !line.includes(`[${level}]`)) return false;
      if (kw && !line.toLowerCase().includes(kw)) return false;
      return true;
    });
  }, [logs, query, level]);

  return (
    <div className="dme-tab-pane">
      <SettingsGroup
        title={`引擎运行日志（${filtered.length} / ${logs.length} 条）`}
        action={
          <div className="spg-inline-group">
            <button
              type="button"
              className="spg-btn"
              disabled={loading}
              onClick={() => void loadLogs()}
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
                placeholder="搜索日志关键字、源名称或错误信息"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
              />
            </div>
            <div className="dme-cat-bar">
              {(["ALL", "INFO", "WARN", "ERROR"] as const).map((lv) => (
                <button
                  key={lv}
                  type="button"
                  className={`dme-subtab-btn${level === lv ? " on" : ""}`}
                  onClick={() => setLevel(lv)}
                >
                  {lv === "ALL" ? "全部" : lv}
                </button>
              ))}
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
