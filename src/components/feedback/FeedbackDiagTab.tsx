/* 日志与诊断分区（按需挂载）：匿名统计开关、日志文件操作、调试日志开关、诊断包导出 */
import { useCallback, useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  Activity as IcoActivity,
  Bug as IcoBug,
  Copy as IcoCopy,
  Download as IcoDownload,
  FileText as IcoFile,
  RefreshCw as IcoRefresh,
  ScrollText as IcoDiag,
} from "@/components/icons";
import { fmtSize } from "../../lib/format";
import { MODULE_LABELS, type LogInfo, type LogModules, type LogSettings } from "./feedbackShared";

export function FeedbackDiagTab() {
  const mountedRef = useRef(true);
  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const [logInfo, setLogInfo] = useState<LogInfo | null>(null);
  const [diagText, setDiagText] = useState("");
  const [diagLoading, setDiagLoading] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [toolNote, setToolNote] = useState("");
  const [toolErr, setToolErr] = useState("");
  const [logSettings, setLogSettings] = useState<LogSettings | null>(null);
  const [savingLogSettings, setSavingLogSettings] = useState(false);
  const [logSetErr, setLogSetErr] = useState("");
  const [statsEnabled, setStatsEnabled] = useState<boolean | null>(null);
  const [statsAvailable, setStatsAvailable] = useState<boolean | null>(null);
  const [savingStats, setSavingStats] = useState(false);
  const [statsErr, setStatsErr] = useState("");

  const loadLogInfo = useCallback(async () => {
    try {
      const r = await invoke<LogInfo>("feedback_log_info");
      if (mountedRef.current) setLogInfo(r);
    } catch {
      /* 日志信息只是展示项 */
    }
  }, []);

  const loadDiag = useCallback(async () => {
    setDiagLoading(true);
    setToolErr("");
    try {
      const r = await invoke<{ text: string }>("feedback_diagnostics");
      if (mountedRef.current) setDiagText(r.text || "");
    } catch (e) {
      if (mountedRef.current) setToolErr(String(e));
    } finally {
      if (mountedRef.current) setDiagLoading(false);
    }
  }, []);

  const loadLogSettings = useCallback(async () => {
    setLogSetErr("");
    try {
      const r = await invoke<LogSettings>("feedback_log_settings_get");
      if (mountedRef.current) setLogSettings(r);
    } catch (e) {
      if (mountedRef.current) setLogSetErr(String(e));
    }
  }, []);

  const loadUsageStats = useCallback(async () => {
    setStatsErr("");
    try {
      const r = await invoke<{ enabled: boolean }>("usage_stats_get");
      if (!mountedRef.current) return;
      setStatsEnabled(!!r?.enabled);
      setStatsAvailable(true);
    } catch {
      if (mountedRef.current) setStatsAvailable(false);
    }
  }, []);

  const refreshDiag = useCallback(() => {
    setToolNote("");
    void loadLogInfo();
    void loadDiag();
    void loadLogSettings();
    void loadUsageStats();
  }, [loadLogInfo, loadDiag, loadLogSettings, loadUsageStats]);

  useEffect(() => {
    refreshDiag();
  }, [refreshDiag]);

  const saveLogSettings = async (patch: { debug?: boolean; modules?: LogModules }) => {
    const prev = logSettings;
    if (!prev || savingLogSettings) return;
    const next = {
      debug: patch.debug ?? prev.debug,
      modules: patch.modules ?? prev.modules,
    };
    setLogSettings({ ...prev, ...next });
    setSavingLogSettings(true);
    setLogSetErr("");
    try {
      const r = await invoke<LogSettings>("feedback_log_settings_set", next);
      if (mountedRef.current) setLogSettings(r);
    } catch (e) {
      if (mountedRef.current) {
        setLogSettings(prev);
        setLogSetErr(`保存失败：${String(e)}`);
      }
    } finally {
      if (mountedRef.current) setSavingLogSettings(false);
    }
  };

  const toggleModule = (key: keyof LogModules, checked: boolean) => {
    if (!logSettings) return;
    void saveLogSettings({ modules: { ...logSettings.modules, [key]: checked } });
  };

  const saveStats = async (enabled: boolean) => {
    if (savingStats || statsEnabled === null) return;
    const prev = statsEnabled;
    setStatsEnabled(enabled);
    setSavingStats(true);
    setStatsErr("");
    try {
      const r = await invoke<{ enabled: boolean }>("usage_stats_set", { enabled });
      if (mountedRef.current && typeof r?.enabled === "boolean") setStatsEnabled(r.enabled);
    } catch (e) {
      if (mountedRef.current) {
        setStatsEnabled(prev);
        setStatsErr(`保存失败：${String(e)}`);
      }
    } finally {
      if (mountedRef.current) setSavingStats(false);
    }
  };

  const openLog = async (kind: "log" | "dir" | "mpv" | "diagnostics" | "error") => {
    setToolErr("");
    setToolNote("");
    try {
      await invoke("feedback_open_log", { kind });
    } catch (e) {
      if (mountedRef.current) setToolErr(String(e));
    }
  };

  const copyLog = async () => {
    setToolErr("");
    setToolNote("");
    try {
      const r = await invoke<{ text: string; bytes: number }>("feedback_read_log", {});
      if (!r.text) {
        if (mountedRef.current) setToolNote("日志为空或尚未生成");
        return;
      }
      await navigator.clipboard.writeText(r.text);
      if (mountedRef.current) setToolNote(`已复制日志（已脱敏，${fmtSize(r.bytes)}）`);
    } catch (e) {
      if (mountedRef.current) setToolErr(String(e));
    }
  };

  const copyDiag = async () => {
    if (!diagText) return;
    try {
      await navigator.clipboard.writeText(diagText);
      if (mountedRef.current) setToolNote("诊断信息已复制");
    } catch {
      if (mountedRef.current) setToolErr("复制失败");
    }
  };

  const exportDiag = async () => {
    if (exporting) return;
    setExporting(true);
    setToolErr("");
    setToolNote("正在导出诊断包…");
    try {
      const r = await invoke<{ path: string }>("feedback_export_diagnostics");
      if (mountedRef.current) setToolNote(`诊断包已导出：${r.path}`);
      await invoke("feedback_open_log", { kind: "diagnostics" }).catch(() => {});
    } catch (e) {
      if (mountedRef.current) {
        setToolNote("");
        setToolErr(String(e));
      }
    } finally {
      if (mountedRef.current) setExporting(false);
    }
  };

  return (
    <div className="fbx-diag-wrap">
      <div className="fbx-diag-toolbar">
        <div className="fbx-diag-heading">
          <h3 className="fbx-pane-h">日志与诊断</h3>
          <p className="fbx-hint">调整匿名统计、查看或导出脱敏日志与调试开关。</p>
        </div>
        <div className="fbx-diag-actions">
          <button className="fbx-btn subtle" onClick={refreshDiag} disabled={diagLoading}>
            <IcoRefresh size={13} aria-hidden="true" />
            {diagLoading ? "刷新中…" : "刷新全部"}
          </button>
          <button
            className="fbx-btn primary"
            onClick={() => void exportDiag()}
            disabled={exporting}
          >
            <IcoDownload size={14} aria-hidden="true" />
            {exporting ? "导出中…" : "导出诊断包"}
          </button>
        </div>
      </div>

      {toolErr && (
        <div className="fbx-note err" role="alert">
          {toolErr}
        </div>
      )}
      {toolNote && (
        <div className="fbx-note" role="status">
          {toolNote}
        </div>
      )}

      <div className="fbx-diag">
        <div className="fbx-diag-grid">
          <section className="fbx-sec fbx-span2 fbx-stats-sec" aria-labelledby="fbx-stats-h">
            <div className="fbx-sec-hd">
              <h4 className="fbx-sec-h" id="fbx-stats-h">
                <IcoActivity size={14} aria-hidden="true" />
                匿名统计
              </h4>
              <div className="fbx-stats-side">
                {statsAvailable && statsEnabled !== null && (
                  <span className={`fbx-chip ${statsEnabled ? "on" : "off"}`}>
                    {statsEnabled ? "已开启" : "已关闭"}
                  </span>
                )}
                {savingStats && <span className="fbx-hint">保存中…</span>}
              </div>
            </div>
            {statsErr && (
              <div className="fbx-note err" role="alert">
                {statsErr}
              </div>
            )}
            {statsAvailable === null ? (
              <p className="fbx-hint">读取中…</p>
            ) : statsAvailable ? (
              <div className="fbx-stats-body">
                <label className="fbx-check">
                  <input
                    type="checkbox"
                    checked={!!statsEnabled}
                    disabled={savingStats}
                    onChange={(e) => void saveStats(e.target.checked)}
                  />
                  <span>参与匿名统计</span>
                </label>
                <p className="fbx-hint">
                  仅上报匿名 ID、应用版本、系统类型与日期；不含账号、文件路径或任何内容，可随时关闭。
                </p>
              </div>
            ) : (
              <div className="fbx-stats-body">
                <p className="fbx-hint">当前版本暂不支持匿名统计设置。</p>
                <button className="fbx-btn subtle" onClick={() => void loadUsageStats()}>
                  <IcoRefresh size={13} aria-hidden="true" />
                  重试
                </button>
              </div>
            )}
          </section>

          <section className="fbx-sec">
            <div className="fbx-sec-hd">
              <h4 className="fbx-sec-h">
                <IcoFile size={14} aria-hidden="true" />
                日志文件
              </h4>
            </div>
            <div className="fbx-kv">
              <span>诊断日志</span>
              <code title={logInfo?.path || ""}>{logInfo?.path || "读取中…"}</code>
            </div>
            <div className="fbx-kv">
              <span>大小</span>
              <span>{logInfo ? fmtSize(logInfo.size) : "…"}</span>
            </div>
            <div className="fbx-kv">
              <span>MPV 日志</span>
              <code title={logInfo?.mpvPath || ""}>{logInfo?.mpvPath || "读取中…"}</code>
            </div>
            <div className="fbx-kv">
              <span>MPV 大小</span>
              <span>
                {logInfo ? (logInfo.mpvExists ? fmtSize(logInfo.mpvSize) : "尚未生成") : "…"}
              </span>
            </div>
            <div className="fbx-btnrow">
              <button
                className="fbx-btn"
                onClick={() => void openLog("log")}
                disabled={!logInfo?.exists}
              >
                打开日志
              </button>
              <button className="fbx-btn" onClick={() => void openLog("error")}>
                打开报错日志
              </button>
              <button className="fbx-btn" onClick={() => void openLog("dir")}>
                打开日志目录
              </button>
              <button className="fbx-btn" onClick={() => void copyLog()}>
                <IcoCopy size={13} aria-hidden="true" />
                复制日志（脱敏）
              </button>
              <button
                className="fbx-btn"
                onClick={() => void openLog("mpv")}
                disabled={!logInfo?.mpvExists}
              >
                MPV 日志
              </button>
            </div>
            <p className="fbx-hint">
              复制与导出的日志都会先按 feedback.rs 的同一套规则脱敏（token / 密码 / Bearer /
              手机号 / 邮箱 / 本机用户名），NAS 地址与域名保留用于排查网络。
            </p>
            <p className="fbx-hint">
              诊断包包含：诊断文本 + 日志设置 + anibox.log + anibox-error.log（均已脱敏）。
            </p>
          </section>

          <section className="fbx-sec">
            <div className="fbx-sec-hd">
              <h4 className="fbx-sec-h">
                <IcoBug size={14} aria-hidden="true" />
                调试日志
              </h4>
              {savingLogSettings && <span className="fbx-hint">保存中…</span>}
            </div>
            {logSetErr && (
              <div className="fbx-note err" role="alert">
                {logSetErr}
              </div>
            )}
            {logSettings === null ? (
              <p className="fbx-hint">{logSetErr ? "日志设置读取失败" : "读取中…"}</p>
            ) : (
              <>
                <label className="fbx-check">
                  <input
                    type="checkbox"
                    checked={logSettings.debug}
                    disabled={savingLogSettings}
                    onChange={(e) => void saveLogSettings({ debug: e.target.checked })}
                  />
                  <span>启用调试日志</span>
                </label>
                <div className="fbx-modgrid">
                  {MODULE_LABELS.map(({ key, label }) => (
                    <label key={key} className="fbx-check">
                      <input
                        type="checkbox"
                        checked={!!logSettings.modules[key]}
                        disabled={savingLogSettings || !logSettings.debug}
                        onChange={(e) => toggleModule(key, e.target.checked)}
                      />
                      <span>{label}</span>
                    </label>
                  ))}
                </div>
                <div className="fbx-kv">
                  <span>报错日志</span>
                  <code title={logSettings.errorLogPath || ""}>
                    {logSettings.errorLogPath || "—"}
                  </code>
                </div>
                <div className="fbx-btnrow">
                  <button className="fbx-btn" onClick={() => void openLog("error")}>
                    打开报错日志
                  </button>
                </div>
                <p className="fbx-hint">
                  按组件分别开启日志，便于定位问题；关闭总开关后不再写入调试日志。
                </p>
              </>
            )}
          </section>

          <section className="fbx-sec fbx-span2">
            <div className="fbx-sec-hd">
              <h4 className="fbx-sec-h">
                <IcoDiag size={14} aria-hidden="true" />
                诊断信息
              </h4>
              <div className="fbx-btnrow fbx-btnrow-inline">
                <button
                  className="fbx-btn subtle"
                  onClick={() => void loadDiag()}
                  disabled={diagLoading}
                >
                  <IcoRefresh size={13} aria-hidden="true" />
                  {diagLoading ? "刷新中…" : "刷新"}
                </button>
                <button
                  className="fbx-btn subtle"
                  onClick={() => void copyDiag()}
                  disabled={!diagText}
                >
                  <IcoCopy size={13} aria-hidden="true" />
                  复制
                </button>
              </div>
            </div>
            <pre className="fbx-pre">
              {diagText || (diagLoading ? "加载中…" : "（无诊断信息）")}
            </pre>
          </section>
        </div>
      </div>
    </div>
  );
}
