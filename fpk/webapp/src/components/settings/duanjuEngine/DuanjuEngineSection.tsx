// components/settings/duanjuEngine/DuanjuEngineSection.tsx —— 「短剧源引擎」设置总控台。
// 管理内置红果短剧引擎（sunnysky123/hongguo-web）启停、重启、上游内核热更新与回滚、解密流缓存、跨端接口与运行日志。
import { useCallback, useEffect, useState } from "react";
import {
  Copy as IcoCopy,
  Download as IcoDownload,
  RefreshCw as IcoRefresh,
  RotateCcw as IcoRollback,
  Trash2 as IcoTrash,
} from "@/components/icons";
import { copyTextWithToast, formatUptime } from "../../../lib/builtinDanmu/logParser";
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
} from "../../../lib/builtinDuanjuApi";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../SettingsControls";
import { useSourceEnableConfirm } from "../SourceDisclaimerModal";

export function DuanjuEngineSection({
  canEditSources,
  refreshSeq = 0,
}: {
  canEditSources: boolean;
  refreshSeq?: number;
}) {
  const [status, setStatus] = useState<BuiltinDuanjuStatusInfo | null>(null);
  const [busy, setBusy] = useState(false);
  const { askConfirmEnable, modal: confirmModal } = useSourceEnableConfirm();

  const reloadStatus = useCallback(async () => {
    try {
      const st = await fetchBuiltinDuanjuStatus();
      setStatus(st);
    } catch {
      /* ignore */
    }
  }, []);

  useEffect(() => {
    void reloadStatus();
  }, [reloadStatus, refreshSeq]);

  // 内核正在热更新时自动每 2.5 秒轮询进度
  useEffect(() => {
    if (!status?.updating) return;
    const t = window.setInterval(() => {
      void fetchBuiltinDuanjuStatus()
        .then((st) => {
          setStatus(st);
          if (!st.updating) {
            window.dispatchEvent(new Event("anibox:duanju-changed"));
          }
        })
        .catch(() => {});
    }, 2500);
    return () => window.clearInterval(t);
  }, [status?.updating]);

  const origin = typeof window !== "undefined" ? window.location.origin : "";
  const duanjuPublicUrl = `${origin}/api/v1/duanju`;

  const doToggle = async (next: boolean) => {
    if (!canEditSources || busy) return;
    setBusy(true);
    try {
      const res = await toggleBuiltinDuanju(next);
      setStatus(res.status);
      window.dispatchEvent(new Event("anibox:duanju-changed"));
      if (!res.ok && res.error) showAppToast(res.error);
      else showAppToast(next ? "内置红果短剧引擎已启动" : "内置红果短剧引擎已停止");
    } catch (e) {
      showAppToast(`操作失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleToggle = (next: boolean) => {
    if (!canEditSources || busy) return;
    if (next) {
      askConfirmEnable(
        "内置红果短剧引擎",
        () => doToggle(true),
        "开启后将启动第三方短剧检索与解析引擎，所有剧集内容均来自外部站点。",
      );
      return;
    }
    void doToggle(false);
  };

  const handleRestart = async () => {
    if (!canEditSources || busy) return;
    setBusy(true);
    try {
      const res = await restartBuiltinDuanju();
      setStatus(res.status);
      window.dispatchEvent(new Event("anibox:duanju-changed"));
      showAppToast(res.ok ? "内置红果短剧引擎已重启" : res.error || "重启失败");
    } catch (e) {
      showAppToast(`重启失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleCheckUpdate = async () => {
    if (busy) return;
    setBusy(true);
    try {
      const res = await checkBuiltinDuanjuUpdate();
      setStatus(res.status);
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
      setBusy(false);
    }
  };

  const handleRunUpdate = async () => {
    if (!canEditSources || busy) return;
    setBusy(true);
    try {
      const res = await runBuiltinDuanjuUpdate();
      setStatus(res.status);
      showAppToast(res.message || "已开始在后台检查并热更新内核");
    } catch (e) {
      showAppToast(`更新启动失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleToggleAutoUpdate = async (next: boolean) => {
    if (!canEditSources || busy) return;
    setBusy(true);
    try {
      const res = await toggleBuiltinDuanjuAutoUpdate(next);
      setStatus(res.status);
      showAppToast(next ? "已开启红果内核自动更新" : "已关闭红果内核自动更新");
    } catch (e) {
      showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleClearCache = async () => {
    if (!canEditSources || busy) return;
    setBusy(true);
    try {
      const res = await clearBuiltinDuanjuCache();
      setStatus(res.status);
      showAppToast(`已清理 ${res.removed} 个缓存文件（释放 ${(res.freed / 1048576).toFixed(1)} MB）`);
    } catch (e) {
      showAppToast(`清理失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleRollback = async () => {
    if (!canEditSources || busy) return;
    setBusy(true);
    try {
      const res = await rollbackBuiltinDuanjuKernel();
      setStatus(res.status);
      window.dispatchEvent(new Event("anibox:duanju-changed"));
      showAppToast(res.ok ? res.message || "已回滚内核版本" : res.error || "回滚失败");
    } catch (e) {
      showAppToast(`回滚失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const recentLogs = status?.recentLogs ?? [];

  return (
    <div className="spg-section dme-root">
      <SettingsGroup
        title="短剧源引擎状态"
        action={
          <div className="spg-inline-group">
            <button
              type="button"
              className="spg-btn"
              disabled={busy || !!status?.updating}
              onClick={() => void reloadStatus()}
            >
              <IcoRefresh size={13} />
              <span>刷新</span>
            </button>
            {canEditSources && (
              <button
                type="button"
                className="spg-btn"
                disabled={busy || !status?.enabled || !!status?.updating}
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
          label="启用内置红果短剧引擎"
          value={
            <span className="spg-status-pill">
              <i
                className={`spg-dot${
                  status?.running ? " ok" : status?.lastError ? " err" : ""
                }`}
              />
              {status?.updating
                ? status.updatePhase || "正在热更新上游内核…"
                : status?.running
                  ? `运行中（端口 ${status.port}）`
                  : status?.lastError || "未运行"}
            </span>
          }
          control={
            <SettingsSwitch
              checked={!!status?.enabled}
              onChange={(v) => void handleToggle(v)}
              ariaLabel="启用内置红果短剧引擎"
              disabled={!canEditSources || busy || !!status?.updating}
            />
          }
        />

        <SettingsRow
          label="跨端共享接口"
          stack
          control={
            <div className="spg-inline-group">
              <span className="spg-val-mono dme-endpoint-mono">{duanjuPublicUrl}</span>
              <button
                type="button"
                className="spg-btn"
                onClick={() => void copyTextWithToast(duanjuPublicUrl, "短剧服务地址")}
              >
                <IcoCopy size={13} />
                <span>复制</span>
              </button>
            </div>
          }
        />

        <div className="spg-row is-block">
          <div className="dme-meta-strip">
            {status?.version && (
              <span className={`dme-meta-chip${status.source === "updated" ? " is-ok" : ""}`}>
                内核 v{status.version}
                {status.source === "updated" ? " 热更新" : ""}
              </span>
            )}
            <span className="dme-meta-chip">
              Node {status?.nodeVersion || "未检测到 nodejs_v22"}
            </span>
            <span className={`dme-meta-chip${status?.ffmpegAvailable ? " is-ok" : ""}`}>
              ffmpeg {status?.ffmpegAvailable ? "已就绪" : "未检测到"}
            </span>
            {status?.running && status.pid > 0 && (
              <span className="dme-meta-chip">PID {status.pid}</span>
            )}
            {status?.running && status.startedAt && (
              <span className="dme-meta-chip">已运行 {formatUptime(status.startedAt)}</span>
            )}
          </div>
        </div>
      </SettingsGroup>

      <SettingsGroup
        title="内核更新与缓存"
        action={
          <div className="spg-inline-group">
            <button
              type="button"
              className="spg-btn"
              disabled={busy || !!status?.updating}
              onClick={() => void handleCheckUpdate()}
            >
              <IcoRefresh size={13} />
              <span>检查更新</span>
            </button>
            {canEditSources && (
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={busy || !!status?.updating}
                onClick={() => void handleRunUpdate()}
              >
                <IcoDownload size={13} />
                <span>
                  {status?.updating
                    ? "更新中…"
                    : status?.hasUpdate && status.latestVersion
                      ? `更新 v${status.latestVersion}`
                      : "热更新内核"}
                </span>
              </button>
            )}
            {canEditSources && status?.canRollback && (
              <button
                type="button"
                className="spg-btn"
                disabled={busy || !!status?.updating}
                onClick={() => void handleRollback()}
              >
                <IcoRollback size={13} />
                <span>回滚</span>
              </button>
            )}
          </div>
        }
      >
        <SettingsRow
          label="自动连接上游更新内核"
          control={
            <SettingsSwitch
              checked={status?.autoUpdate !== false}
              onChange={(v) => void handleToggleAutoUpdate(v)}
              ariaLabel="自动连接上游更新内核"
              disabled={!canEditSources || busy}
            />
          }
        />
        <SettingsRow
          label="上游内核版本"
          value={
            status?.lastUpdateError
              ? `当前 v${status.version || "?"}（${status.lastUpdateError}）`
              : status?.hasUpdate && status.latestVersion
                ? `当前 v${status.version || "?"} / 最新 v${status.latestVersion}`
                : `v${status?.version || "未就绪"}`
          }
        />
        <SettingsRow
          label="解密流缓存"
          value={`${status?.cacheFiles ?? 0} 个文件 (${((status?.cacheBytes ?? 0) / 1048576).toFixed(1)} MB)`}
          control={
            canEditSources && (status?.cacheFiles ?? 0) > 0 ? (
              <button
                type="button"
                className="spg-btn"
                disabled={busy}
                onClick={() => void handleClearCache()}
              >
                <IcoTrash size={13} />
                <span>清理缓存</span>
              </button>
            ) : undefined
          }
        />
      </SettingsGroup>

      {recentLogs.length > 0 && (
        <SettingsGroup
          title="运行日志"
          action={
            <button
              type="button"
              className="spg-btn"
              onClick={() => void copyTextWithToast(recentLogs.join("\n"), "短剧引擎日志")}
            >
              <IcoCopy size={13} />
              <span>复制日志</span>
            </button>
          }
        >
          <div className="spg-row is-block">
            <div className="dme-code-box">
              <pre className="dme-code-pre">{recentLogs.join("\n")}</pre>
            </div>
          </div>
        </SettingsGroup>
      )}
      {confirmModal}
    </div>
  );
}
