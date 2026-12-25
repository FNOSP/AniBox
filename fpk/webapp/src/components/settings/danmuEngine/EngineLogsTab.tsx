// components/settings/danmuEngine/EngineLogsTab.tsx —— 内置弹幕引擎实时日志与启动日志监控。
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { RefreshCw as IcoRefresh, Search as IcoSearch, Trash2 as IcoTrash } from "@/components/icons";
import { clearEngineLogs, fetchEngineLogs } from "../../../lib/builtinDanmu/api";
import { parseEngineLogLines, sortLogCategories } from "../../../lib/builtinDanmu/logParser";
import type { ParsedEngineLog } from "../../../lib/builtinDanmu/types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup } from "../SettingsControls";

export function EngineLogsTab({
  canEdit,
  running,
  processLogs,
  onRefreshStatus,
}: {
  canEdit: boolean;
  running: boolean;
  processLogs: string[];
  onRefreshStatus: () => Promise<void>;
}) {
  const [entries, setEntries] = useState<ParsedEngineLog[]>([]);
  const [loading, setLoading] = useState(false);
  const [activeCategory, setActiveCategory] = useState("ALL");
  const [query, setQuery] = useState("");
  const terminalRef = useRef<HTMLDivElement | null>(null);

  const loadLogs = useCallback(async () => {
    if (!running) {
      setEntries([]);
      return;
    }
    setLoading(true);
    try {
      const raw = await fetchEngineLogs();
      setEntries(parseEngineLogLines(raw));
    } catch (e) {
      showAppToast(`加载日志失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setLoading(false);
    }
  }, [running]);

  useEffect(() => {
    void loadLogs();
  }, [loadLogs]);

  const categories = useMemo(
    () => sortLogCategories(entries.map((e) => e.category)),
    [entries],
  );

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    return entries.filter((e) => {
      if (activeCategory !== "ALL" && e.category !== activeCategory) return false;
      if (q && !`${e.timestamp} ${e.level} ${e.message}`.toLowerCase().includes(q)) return false;
      return true;
    });
  }, [entries, activeCategory, query]);

  useEffect(() => {
    const el = terminalRef.current;
    if (el) el.scrollTop = el.scrollHeight;
  }, [filtered.length]);

  const handleClear = async () => {
    if (!canEdit || !running) return;
    try {
      await clearEngineLogs();
      setEntries([]);
      showAppToast("已清空运行日志");
    } catch (e) {
      showAppToast(`清空失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  return (
    <div className="dme-tab-pane">
      {running && (
        <SettingsGroup
          title={`引擎运行日志（${filtered.length} / ${entries.length} 条）`}
          action={
            <div className="spg-inline-group">
              <button
                type="button"
                className="spg-btn"
                disabled={loading}
                onClick={() => void loadLogs()}
              >
                <IcoRefresh size={13} />
                <span>{loading ? "刷新中…" : "刷新"}</span>
              </button>
              {canEdit && (
                <button
                  type="button"
                  className="spg-btn is-danger"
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
            <div className="dme-search-box">
              <IcoSearch size={14} className="dme-search-ico" />
              <input
                type="text"
                className="dme-search-input"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="搜索日志关键字、源名称或错误信息"
              />
            </div>

            {categories.length > 0 && (
              <div className="dme-source-pool">
                <button
                  type="button"
                  className={`spg-chip${activeCategory === "ALL" ? " on" : ""}`}
                  onClick={() => setActiveCategory("ALL")}
                >
                  全部
                </button>
                {categories.map((cat) => (
                  <button
                    key={cat}
                    type="button"
                    className={`spg-chip${activeCategory === cat ? " on" : ""}`}
                    onClick={() => setActiveCategory(cat)}
                  >
                    {cat}
                  </button>
                ))}
              </div>
            )}

            <div className="dme-log-terminal" ref={terminalRef}>
              {filtered.length === 0 ? (
                <div className="dme-log-empty">{loading ? "正在加载日志…" : "暂无日志输出"}</div>
              ) : (
                filtered.map((item) => (
                  <div className={`dme-log-line is-${item.level}`} key={item.id}>
                    {item.timestamp && <span className="dme-log-ts">[{item.timestamp}]</span>}
                    <span className="dme-log-cat">[{item.category}]</span>
                    <span className="dme-log-msg">{item.message}</span>
                  </div>
                ))
              )}
            </div>
          </div>
        </SettingsGroup>
      )}

      <SettingsGroup
        title={`子进程托管日志（${processLogs.length} 条）`}
        action={
          <button
            type="button"
            className="spg-btn"
            onClick={() => void onRefreshStatus()}
          >
            <IcoRefresh size={13} />
            <span>刷新</span>
          </button>
        }
      >
        <div className="spg-row is-block">
          <div className="dme-log-terminal is-compact">
            {processLogs.length === 0 ? (
              <div className="dme-log-empty">暂无子进程输出</div>
            ) : (
              processLogs.map((line, i) => (
                <div className="dme-log-line" key={i}>
                  <span className="dme-log-msg">{line}</span>
                </div>
              ))
            )}
          </div>
        </div>
      </SettingsGroup>
    </div>
  );
}
