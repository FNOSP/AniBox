import { useCallback, useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { openUrl } from "@tauri-apps/plugin-opener";
import { Globe as IcoGlobe, Star as IcoStar } from "@/components/icons";
import { DisclaimerModal } from "../disclaimer/DisclaimerModal";
import { SetSelect } from "./SetSelect";
import { fmtSize } from "../../lib/format";
import { formatSpeed, normalizeCheck } from "../../lib/update";
import { updateManager, type UpdateRuntimeState } from "../../lib/updateManager";
import { ALLOW_SELF_UPDATE, STORE_UPDATE_URL } from "../../lib/storeEdition";
import type {
  AppInfo,
  AppSettings,
  PatchCheckResult,
  UpdateCheckResult,
  UpdateDownloadResult,
  UpdateProbeReport,
  UpdateProgress,
  Webview2Status,
} from "../../types";

const SOFTWARE_DESC =
  "AniBox 是一款面向飞牛影视（fnOS）的开源桌面客户端（AGPL-3.0）：内置独立 mpv 一体播放窗口" +
  "（RTX 超分、Anime4K、多源弹幕与字幕），支持主流网盘/WebDAV/Emby、在线源与手柄遥控，" +
  "并可授权联动 Web 端 NAS 服务共享弹幕、IPTV 直播、短剧与片头片尾分析能力。";
const OFFICIAL_SITE_URL = "https://690075.xyz";
const PROJECT_URL = "https://github.com/FNOSP/AniBox";
/** [lc-2196] 随包第三方组件声明（mpv / 脚本 / 着色器 / 字体等）的仓库地址。 */
const THIRD_PARTY_NOTICES_URL = `${PROJECT_URL}/blob/main/THIRD_PARTY_NOTICES.md`;

const asText = (v: unknown): string => {
  if (Array.isArray(v)) return v.map((x) => String(x)).join("\n");
  return v === null || v === undefined ? "" : String(v);
};

/** 用系统默认浏览器打开外链。
 *  Tauri/WebView2 会丢弃 target="_blank" 的新窗口请求，所以必须走 opener 插件；
 *  纯浏览器预览（vite dev）里插件不可用，再退回原生新标签页。 */
async function openExternal(url: string) {
  try {
    await openUrl(url);
  } catch {
    window.open(url, "_blank", "noopener,noreferrer");
  }
}

/** 面板关闭再打开时组件会重新挂载：把最近一次的检查/下载结果放到模块级，
 *  重开时恢复，避免「后台已经下载完了，面板里却还是空的」。 */
let lastCheck: UpdateCheckResult | null = null;
let lastDownload: UpdateDownloadResult | null = null;

type CacheStats = { bytes: number; files: number; limitMb: number; dir: string };

export function AboutCacheUpdateTab({
  ver,
  appMeta,
  settings,
  onSubModalChange,
}: {
  ver: string;
  appMeta: AppInfo | null;
  settings: AppSettings;
  onSubModalChange?: (open: boolean) => void;
}) {
  const mountedRef = useRef(true);
  const probeCopyTimerRef = useRef<number | null>(null);
  const cancelRequested = useRef(false);

  const [stats, setStats] = useState<CacheStats | null>(null);
  const [busy, setBusy] = useState(false);
  const [note, setNote] = useState("");
  const [showDisclaimer, setShowDisclaimer] = useState(false);

  /* [webview2] Windows 运行时状态（按需在关于页加载） */
  const [wv2, setWv2] = useState<Webview2Status | null>(null);
  const [wv2Busy, setWv2Busy] = useState(false);
  const [wv2Err, setWv2Err] = useState("");

  /* ── [更新与维护] 状态 ── */
  const initMgr = updateManager.getState();
  const [upd, setUpd] = useState<UpdateCheckResult | null>(() => lastCheck ?? initMgr.checkInfo);
  const [updChecking, setUpdChecking] = useState(false);
  const [updError, setUpdError] = useState("");
  const [downloading, setDownloading] = useState(() => initMgr.phase === "downloading");
  const [downloaded, setDownloaded] = useState<UpdateDownloadResult | null>(() =>
    initMgr.downloaded
      ? { path: initMgr.downloaded.path, size: initMgr.downloaded.size }
      : lastDownload,
  );
  const [applying, setApplying] = useState(false);
  const [patchApplied, setPatchApplied] = useState(false);
  const [progress, setProgress] = useState<{ percent: number; message: string; speed: number } | null>(
    () => (initMgr.phase === "downloading" ? initMgr.progress : null),
  );
  const [showNotes, setShowNotes] = useState(false);

  const [probe, setProbe] = useState<UpdateProbeReport | null>(null);
  const [probeBusy, setProbeBusy] = useState(false);
  const [probeError, setProbeError] = useState("");
  const [probeCooldown, setProbeCooldown] = useState(0);
  const [probeCopied, setProbeCopied] = useState(false);

  const updBusy = updChecking || downloading || applying;

  useEffect(() => {
    onSubModalChange?.(showDisclaimer);
    return () => onSubModalChange?.(false);
  }, [showDisclaimer, onSubModalChange]);

  const checkWebview2 = useCallback(async () => {
    setWv2Busy(true);
    setWv2Err("");
    try {
      const res = await invoke<Webview2Status>("check_webview2");
      if (mountedRef.current) setWv2(res);
    } catch (e) {
      if (mountedRef.current) setWv2Err(String(e));
    } finally {
      if (mountedRef.current) setWv2Busy(false);
    }
  }, []);

  const refreshCache = useCallback(() => {
    invoke<CacheStats>("cache_stats")
      .then((s) => {
        if (mountedRef.current) setStats(s);
      })
      .catch((e) => {
        if (mountedRef.current) setNote(String(e));
      });
  }, []);

  // 按需初始化（仅挂载「缓存与关于」Tab 时扫缓存与检测 WebView2）
  useEffect(() => {
    mountedRef.current = true;
    refreshCache();
    void checkWebview2();
    return () => {
      mountedRef.current = false;
      if (probeCopyTimerRef.current !== null) {
        window.clearTimeout(probeCopyTimerRef.current);
        probeCopyTimerRef.current = null;
      }
    };
  }, [refreshCache, checkWebview2]);

  /* 同步全局更新调度器状态 + 监听热补丁 patch-progress */
  useEffect(() => {
    const syncMgr = (st: UpdateRuntimeState) => {
      if (st.checkInfo) {
        lastCheck = st.checkInfo;
        setUpd((prev) => prev ?? st.checkInfo);
      }
      if (st.phase === "downloading") {
        setDownloading(true);
        if (st.progress) setProgress(st.progress);
      } else {
        setDownloading(false);
        if (st.downloaded) {
          const dl = { path: st.downloaded.path, size: st.downloaded.size };
          lastDownload = dl;
          setDownloaded(dl);
          setProgress({ percent: 100, message: "安装包已就绪", speed: 0 });
        } else if (st.phase === "idle") {
          setDownloaded((cur) => {
            if (!cur) return cur;
            lastDownload = null;
            return null;
          });
        }
      }
    };
    syncMgr(updateManager.getState());
    const unsub = updateManager.subscribe(syncMgr);

    const onPatchProgress = (e: { payload: unknown }) => {
      const p = (e.payload ?? {}) as Partial<UpdateProgress> & Record<string, unknown>;
      let percent = Number(p.percent);
      if (!Number.isFinite(percent)) {
        const loaded = Number(p.loaded);
        const total = Number(p.total);
        percent = Number.isFinite(loaded) && Number.isFinite(total) && total > 0 ? (loaded / total) * 100 : 0;
      }
      percent = Math.max(0, Math.min(100, percent));
      const message = asText(p.message ?? p.phase);
      const speed = Number(p.speed);
      setProgress({
        percent,
        message,
        speed: Number.isFinite(speed) && speed > 0 ? speed : 0,
      });
    };
    let alive = true;
    let un2: (() => void) | undefined;
    listen("patch-progress", onPatchProgress)
      .then((f) => {
        if (alive) un2 = f;
        else f();
      })
      .catch(() => {});
    return () => {
      alive = false;
      unsub();
      un2?.();
    };
  }, []);

  useEffect(() => {
    if (probeCooldown <= 0) return;
    const t = window.setInterval(() => {
      setProbeCooldown((v) => (v > 0 ? v - 1 : 0));
    }, 1000);
    return () => window.clearInterval(t);
  }, [probeCooldown > 0]);

  const setLimit = async (mb: number) => {
    setBusy(true);
    setNote("");
    try {
      const r = await invoke<CacheStats>("cache_set_limit", { limitMb: mb });
      if (mountedRef.current) {
        setStats(r);
        setNote(mb === 0 ? "已设为不限制" : `上限已设为 ${fmtSize(mb * 1024 * 1024)}`);
      }
    } catch (e) {
      if (mountedRef.current) setNote(String(e));
    } finally {
      if (mountedRef.current) setBusy(false);
    }
  };

  const clearCache = async () => {
    setBusy(true);
    setNote("");
    try {
      const r = await invoke<CacheStats>("cache_clear");
      if (mountedRef.current) {
        setStats(r);
        setNote("缓存已清理（内存 + 磁盘）");
      }
    } catch (e) {
      if (mountedRef.current) setNote(String(e));
    } finally {
      if (mountedRef.current) setBusy(false);
    }
  };

  const openPath = async (kind: "log" | "cache" | "app") => {
    setNote("");
    try {
      await invoke("open_path", { kind });
    } catch (e) {
      if (mountedRef.current) setNote(String(e));
    }
  };

  const checkUpdate = useCallback(async () => {
    setUpdChecking(true);
    setUpdError("");
    setProgress(null);
    setDownloaded(null);
    lastDownload = null;
    setPatchApplied(false);
    setShowNotes(false);
    try {
      const raw = await invoke<unknown>("update_check");
      const r = normalizeCheck(raw);
      updateManager.syncFromCheck(r);
      lastCheck = r;
      if (mountedRef.current) setUpd(r);
      if (r.hasUpdate && r.updateType === "full" && r.cachedDownload?.path) {
        lastDownload = r.cachedDownload;
        if (mountedRef.current) setDownloaded(r.cachedDownload);
      }
      if (r.hasUpdate && r.updateType === "hotfix") {
        try {
          const p = await invoke<PatchCheckResult>("patch_check");
          if (p?.hasPatch && p.notes) {
            const merged = { ...r, notes: asText(p.notes), latestVersion: asText(p.version) || r.latestVersion };
            lastCheck = merged;
            if (mountedRef.current) setUpd(merged);
          }
        } catch {
          /* patch_check 可选：以 update_check 的 notes 为准 */
        }
      }
    } catch (e) {
      lastCheck = null;
      if (mountedRef.current) {
        setUpd(null);
        setUpdError(String(e));
      }
    } finally {
      if (mountedRef.current) setUpdChecking(false);
    }
  }, []);

  const downloadUpdate = useCallback(async () => {
    if (!upd) return;
    cancelRequested.current = false;
    setDownloading(true);
    setUpdError("");
    setProgress({ percent: 0, message: "准备下载…", speed: 0 });
    try {
      const r = await updateManager.startDownload(upd, { background: false });
      lastDownload = r;
      if (mountedRef.current) {
        setDownloaded(r);
        setProgress({ percent: 100, message: "下载完成", speed: 0 });
      }
    } catch (e) {
      if (!mountedRef.current) return;
      if (!cancelRequested.current) setUpdError(String(e));
      else setProgress(null);
    } finally {
      if (mountedRef.current) setDownloading(false);
    }
  }, [upd]);

  const cancelDownload = useCallback(async () => {
    cancelRequested.current = true;
    setProgress((p) => (p ? { ...p, message: "正在取消…" } : p));
    try {
      await updateManager.cancelDownload(upd?.latestVersion);
      if (mountedRef.current) {
        setDownloading(false);
        setProgress(null);
      }
    } catch (e) {
      if (mountedRef.current) setUpdError(String(e));
    }
  }, [upd?.latestVersion]);

  const applyPatch = useCallback(async () => {
    if (!upd) return;
    setApplying(true);
    setUpdError("");
    setProgress({ percent: 0, message: "正在应用补丁…", speed: 0 });
    try {
      const r = await invoke<{ applied: boolean }>("patch_apply", {
        version: upd.latestVersion,
      });
      if (!mountedRef.current) return;
      setPatchApplied(Boolean(r?.applied));
      if (!r?.applied) setUpdError("补丁未应用（后端返回 applied=false）");
      else setProgress(null);
    } catch (e) {
      if (mountedRef.current) setUpdError(String(e));
    } finally {
      if (mountedRef.current) setApplying(false);
    }
  }, [upd]);

  const rollbackPatch = useCallback(async () => {
    setUpdError("");
    try {
      await invoke("patch_rollback");
      if (mountedRef.current) setPatchApplied(false);
    } catch (e) {
      if (mountedRef.current) setUpdError(String(e));
    }
  }, []);

  const installUpdate = useCallback(async () => {
    if (!downloaded?.path) return;
    setApplying(true);
    setUpdError("");
    try {
      await invoke("update_install", { path: downloaded.path });
    } catch (e) {
      if (mountedRef.current) setUpdError(String(e));
    } finally {
      if (mountedRef.current) setApplying(false);
    }
  }, [downloaded]);

  const runProbe = useCallback(async () => {
    if (probeBusy || probeCooldown > 0) return;
    setProbeBusy(true);
    setProbeError("");
    setProbeCopied(false);
    try {
      const r = await invoke<UpdateProbeReport>("update_source_probe");
      if (!mountedRef.current) return;
      setProbe(r);
      setProbeCooldown(Math.max(30, r?.cooldownRemaining ?? 0));
    } catch (e) {
      if (mountedRef.current) setProbeError(String(e));
    } finally {
      if (mountedRef.current) setProbeBusy(false);
    }
  }, [probeBusy, probeCooldown]);

  const copyProbe = useCallback(async () => {
    if (!probe) return;
    const text = probe.items
      .map((i) =>
        i.skipped
          ? `${i.label}: 冷却中（剩余 ${i.cooldownRemaining}s）`
          : `${i.label}: ${i.ok ? "正常" : "失败"}${i.status ? ` HTTP ${i.status}` : ""} · ${i.elapsedMs}ms` +
            (i.version ? ` · 版本 ${i.version}` : "") +
            (i.error ? ` · ${i.error}` : ""),
      )
      .join("\n");
    try {
      await navigator.clipboard.writeText(text);
      setProbeCopied(true);
      if (probeCopyTimerRef.current !== null) window.clearTimeout(probeCopyTimerRef.current);
      probeCopyTimerRef.current = window.setTimeout(() => {
        probeCopyTimerRef.current = null;
        if (mountedRef.current) setProbeCopied(false);
      }, 1800);
    } catch (e) {
      setProbeError(`复制失败: ${String(e)}`);
    }
  }, [probe]);

  const limitMb = stats?.limitMb ?? 0;
  const known = [0, 1024, 2048, 5120, 10240];
  const extras = limitMb && !known.includes(limitMb) ? [limitMb] : [];

  const updStatus = (() => {
    if (updChecking) return { text: "检查中…", tone: "dim" as const };
    if (updError) return { text: "检查或操作失败", tone: "err" as const };
    if (!upd) return null;
    if (!upd.hasUpdate) return { text: "已是最新版本", tone: "ok" as const };
    if (upd.updateType === "hotfix")
      return { text: `发现热补丁 v${upd.latestVersion || "?"}`, tone: "warn" as const };
    return { text: `发现新版本 v${upd.latestVersion || "?"}`, tone: "warn" as const };
  })();
  const isHotfix = !!upd?.hasUpdate && upd.updateType === "hotfix";
  const isFull = !!upd?.hasUpdate && upd.updateType === "full";
  const showProgress = !!progress && (downloading || applying || !!downloaded);
  const projectUrl = appMeta?.repoUrl?.trim() || PROJECT_URL;
  const softwareDesc = appMeta?.description?.trim() || SOFTWARE_DESC;

  return (
    <>
      <div className="set-sec">缓存与诊断</div>
      <div className="set-row">
        <div>
          <span className="set-k">缓存上限</span>
          <div className="set-desc">
            本地图片与元数据缓存目录（{stats?.dir || "读取中"}），超上限按访问时间自动清理
          </div>
        </div>
        <SetSelect
          label="缓存上限"
          value={String(limitMb)}
          disabled={busy}
          options={[
            ...extras.map((mb) => ({
              value: String(mb),
              label: fmtSize(mb * 1024 * 1024),
            })),
            { value: "1024", label: "1 GB" },
            { value: "2048", label: "2 GB" },
            { value: "5120", label: "5 GB" },
            { value: "10240", label: "10 GB" },
            { value: "0", label: "不限制" },
          ]}
          onChange={(v) => void setLimit(Number(v))}
        />
      </div>
      <div className="set-row">
        <span className="set-k">当前占用</span>
        <span className="set-v">
          {stats ? `${fmtSize(stats.bytes)}（${stats.files} 个文件）` : "读取中…"}
        </span>
      </div>
      <div className="set-row">
        <span className="set-k">清理缓存</span>
        <button className="set-btn" onClick={() => void clearCache()} disabled={busy || !stats?.bytes}>
          立即清理
        </button>
      </div>
      <div className="set-row">
        <div>
          <span className="set-k">诊断与目录</span>
          <div className="set-desc">打开诊断日志（anibox.log）、本地缓存或软件数据目录</div>
        </div>
        <div style={{ display: "flex", gap: 8, flexWrap: "wrap", justifyContent: "flex-end" }}>
          <button className="set-btn" onClick={() => void openPath("log")}>
            诊断日志
          </button>
          <button className="set-btn" onClick={() => void openPath("cache")}>
            缓存目录
          </button>
          <button className="set-btn" onClick={() => void openPath("app")}>
            数据目录
          </button>
        </div>
      </div>
      {note && <div className="set-note">{note}</div>}

      <div className="set-sec">版本与更新</div>
      <div className="set-row">
        <span className="set-k">当前版本</span>
        <span className="set-v">v{ver}{ALLOW_SELF_UPDATE ? "" : " (Microsoft Store)"}</span>
      </div>
      {!ALLOW_SELF_UPDATE ? (
        <div className="set-row">
          <div>
            <span className="set-k">应用更新</span>
            <div className="set-desc">当前为 Microsoft Store 版本，更新由商店自动管理</div>
          </div>
          <button
            type="button"
            className="set-btn"
            onClick={() => void openExternal(STORE_UPDATE_URL)}
          >
            打开 Microsoft Store
          </button>
        </div>
      ) : (
        <>
          <div className="set-row">
            <div>
              <span className="set-k">检查更新</span>
              <div className="set-desc">
                {settings.updateRemindOff
                  ? "更新提醒已关闭（通用与外观页可重新打开），手动检查一并停用"
                  : "热补丁无需重装；全量更新后台下载，完成后提示安装"}
              </div>
            </div>
            <button
              type="button"
              className="set-btn"
              disabled={updBusy || settings.updateRemindOff === true}
              onClick={() => void checkUpdate()}
            >
              {updChecking ? "检查中…" : "检查更新"}
            </button>
          </div>

          <div className="set-row">
            <div>
              <span className="set-k">检测源</span>
              <div className="set-desc">
                依次探测 腾讯 CNB → 自建镜像 → 原生 GitHub（只读，每源 30 秒冷却）
              </div>
            </div>
            <button
              type="button"
              className="set-btn"
              disabled={probeBusy || probeCooldown > 0}
              onClick={() => void runProbe()}
            >
              {probeBusy ? "检测中…" : probeCooldown > 0 ? `冷却 ${probeCooldown}s` : "检测源"}
            </button>
          </div>

          {(probe || probeError) && (
            <div className="set-row set-row-col set-upd">
              <div className="set-upd-status">
                <span className="set-upd-status-text">源探测结果</span>
                {probe && (
                  <button type="button" className="set-btn" onClick={() => void copyProbe()}>
                    {probeCopied ? "已复制" : "复制结果"}
                  </button>
                )}
              </div>
              {probeError && <div className="set-upd-err"><span>{probeError}</span></div>}
              {probe?.items.map((it) => (
                <div key={it.id} className="set-row" style={{ padding: "4px 0" }}>
                  <div>
                    <span className="set-k">{it.label}</span>
                    <div className="set-desc">{it.url}</div>
                  </div>
                  <span className="set-v">
                    {it.skipped
                      ? `冷却中 ${it.cooldownRemaining}s`
                      : it.ok
                        ? `正常 ${it.elapsedMs}ms${it.version ? ` / v${it.version.replace(/^v/i, "")}` : ""}`
                        : `${it.status ? `HTTP ${it.status} / ` : ""}${it.elapsedMs}ms${it.error ? ` / ${it.error}` : ""}`}
                  </span>
                </div>
              ))}
            </div>
          )}

          {(updStatus || updError) && (
            <div className="set-row set-row-col set-upd">
              <div className="set-upd-status">
                {updStatus && <span className={`set-upd-dot ${updStatus.tone}`} />}
                <span className="set-upd-status-text">{updStatus?.text}</span>
                {upd?.publishedAt && <span className="set-upd-date">发布于 {upd.publishedAt}</span>}
                {upd?.source && <span className="set-upd-date">更新源 {upd.source}</span>}
                {!!upd?.fromCache && upd.cooldownRemaining ? (
                  <span className="set-upd-date">冷却缓存（{upd.cooldownRemaining}s）</span>
                ) : null}
              </div>

              {!!upd?.notes && (
                <div className="set-upd-notes-wrap">
                  <button
                    type="button"
                    className="set-btn set-upd-notes-toggle"
                    onClick={() => setShowNotes((v) => !v)}
                  >
                    {showNotes ? "收起更新说明" : "查看更新说明"}
                  </button>
                  {showNotes && <pre className="set-upd-notes">{upd?.notes}</pre>}
                </div>
              )}

              {showProgress && progress && (
                <div className="set-upd-progress">
                  <div className="set-upd-bar">
                    <i style={{ width: `${progress.percent}%` }} />
                  </div>
                  <div className="set-upd-progress-meta">
                    <span className="set-upd-pct">{Math.round(progress.percent)}%</span>
                    {progress.speed > 0 && <span className="set-upd-msg">{formatSpeed(progress.speed)}</span>}
                    {progress.message && <span className="set-upd-msg">{progress.message}</span>}
                  </div>
                </div>
              )}

              <div className="set-actions">
                {downloading && (
                  <button type="button" className="set-btn" onClick={() => void cancelDownload()}>
                    取消
                  </button>
                )}
                {isHotfix && !patchApplied && (
                  <button
                    type="button"
                    className="set-btn primary"
                    disabled={applying || downloading}
                    onClick={() => void applyPatch()}
                  >
                    {applying ? "应用中…" : "应用补丁"}
                  </button>
                )}
                {isHotfix && patchApplied && (
                  <>
                    <span className="set-upd-ok">补丁已应用</span>
                    <button type="button" className="set-btn" onClick={() => void rollbackPatch()}>
                      回滚补丁
                    </button>
                  </>
                )}
                {isFull && !downloaded && (
                  <button
                    type="button"
                    className="set-btn primary"
                    disabled={downloading}
                    onClick={() => void downloadUpdate()}
                  >
                    {downloading ? "下载中…" : "下载安装包"}
                  </button>
                )}
                {isFull && downloaded && (
                  <button
                    type="button"
                    className="set-btn primary"
                    disabled={applying}
                    onClick={() => void installUpdate()}
                  >
                    {applying ? "安装中…" : "立即安装"}
                  </button>
                )}
              </div>

              {updError && (
                <div className="set-upd-err">
                  <span>{updError}</span>
                  <button type="button" className="set-btn" disabled={updBusy} onClick={() => void checkUpdate()}>
                    重试
                  </button>
                </div>
              )}
            </div>
          )}
        </>
      )}

      <div className="set-sec">关于 AniBox</div>
      <div className="set-row set-row-col">
        <span className="set-k">软件说明</span>
        <div className="set-desc">{softwareDesc}</div>
      </div>
      {ALLOW_SELF_UPDATE && (
        <div className="set-row set-row-col">
          <span className="set-k">发版说明</span>
          <div className="set-desc">
            因更新较频繁且国内访问 GitHub 较慢，GitHub Releases 调整为每月集中发版；最新版本优先通过官网{" "}
            690075.xyz 与国内直连高速下载源同步推送。
          </div>
        </div>
      )}
      <div className="set-row">
        <div>
          <span className="set-k">WebView2 运行时</span>
          <div className="set-desc">
            {wv2Busy && !wv2
              ? "检测中…"
              : wv2
                ? !wv2.installed
                  ? "未检测到（应用可能无法正常显示界面）"
                  : wv2.outdated
                    ? `版本过低（v${wv2.version || "?"}，需要 ≥ v${wv2.minimumVersion}）`
                    : `已安装${wv2.version ? ` v${wv2.version}` : ""}`
                : wv2Err
                  ? `检测失败：${wv2Err}`
                  : "未检测"}
          </div>
        </div>
        <div className="set-actions">
          {wv2 && (!wv2.installed || wv2.outdated) && (
            <button
              type="button"
              className="set-btn primary"
              onClick={() => void openExternal(wv2.downloadUrl)}
            >
              下载安装
            </button>
          )}
          <button
            type="button"
            className="set-btn"
            disabled={wv2Busy}
            onClick={() => void checkWebview2()}
          >
            {wv2Busy ? "检测中…" : "重新检测"}
          </button>
        </div>
      </div>
      {wv2 && (!wv2.installed || wv2.outdated) && (
        <div className="set-row set-row-col">
          <div className="set-desc">
            下载安装包会自动打开微软官方页面（Evergreen Bootstrapper，约 1.8 MB）。
            无网络/内网环境可改用
            <a
              href={wv2.standaloneUrl}
              target="_blank"
              rel="noreferrer"
              style={{ marginLeft: 4 }}
              onClick={(e) => {
                e.preventDefault();
                void openExternal(wv2.standaloneUrl);
              }}
            >
              官方 x64 离线安装包
            </a>
            ；安装完成后点「重新检测」。
          </div>
        </div>
      )}
      <div className="set-row">
        <div>
          <span className="set-k">官方网站</span>
          <div className="set-desc">{OFFICIAL_SITE_URL}</div>
        </div>
        <button
          type="button"
          className="set-btn"
          onClick={() => void openExternal(OFFICIAL_SITE_URL)}
        >
          <IcoGlobe size={14} strokeWidth={1.8} style={{ marginRight: 6, verticalAlign: "-2px" }} />
          访问官网
        </button>
      </div>
      <div className="set-row">
        <div>
          <span className="set-k">项目地址</span>
          <div className="set-desc">{projectUrl}</div>
        </div>
        <div className="set-actions">
          <button
            type="button"
            className="set-btn"
            onClick={() => void openExternal(PROJECT_URL)}
            title="在 GitHub 上给 AniBox 点个星标"
          >
            <IcoStar size={14} strokeWidth={1.8} style={{ marginRight: 6, verticalAlign: "-2px" }} />
            点个星标
          </button>
          <button type="button" className="set-btn" onClick={() => void openExternal(projectUrl)}>
            打开
          </button>
        </div>
      </div>
      <div className="set-attrib">
        <span>This product uses the TMDB API but is not endorsed or certified by TMDB.</span>
        <span>
          <a
            href="https://www.themoviedb.org/"
            target="_blank"
            rel="noreferrer"
            onClick={(e) => {
              e.preventDefault();
              void openExternal("https://www.themoviedb.org/");
            }}
          >
            themoviedb.org
          </a>
        </span>
        <span>
          数据与部分内容来自{" "}
          <a
            href="https://bgm.tv/"
            target="_blank"
            rel="noreferrer"
            onClick={(e) => {
              e.preventDefault();
              void openExternal("https://bgm.tv/");
            }}
          >
            Bangumi 番组计划
          </a>
        </span>
      </div>
      <div className="set-row">
        <div>
          <span className="set-k">免责声明</span>
          <div className="set-desc">首次启动需阅读并同意的完整条款</div>
        </div>
        <button className="set-btn" onClick={() => setShowDisclaimer(true)}>
          查看
        </button>
      </div>
      <div className="set-row">
        <div>
          <span className="set-k">开源许可（AGPL-3.0）</span>
          <div className="set-desc">本项目基于 GNU AGPL-3.0 许可证开源发布（见仓库根目录 LICENSE）</div>
        </div>
        <a
          className="set-btn"
          href="https://www.gnu.org/licenses/agpl-3.0.html"
          target="_blank"
          rel="noreferrer"
          style={{ textDecoration: "none" }}
          onClick={(e) => {
            e.preventDefault();
            void openExternal("https://www.gnu.org/licenses/agpl-3.0.html");
          }}
        >
          许可证全文
        </a>
      </div>
      <div className="set-row">
        <div>
          <span className="set-k">第三方组件声明</span>
          <div className="set-desc">随包分发的 mpv、播放器脚本、字体等组件的来源与许可</div>
        </div>
        <div className="set-actions">
          <button
            type="button"
            className="set-btn"
            onClick={() => void openExternal(THIRD_PARTY_NOTICES_URL)}
            title="在浏览器中查看 THIRD_PARTY_NOTICES.md"
          >
            查看
          </button>
          <button
            type="button"
            className="set-btn"
            onClick={() => void openPath("app")}
            title="安装目录内随包附带 LICENSE 与 THIRD_PARTY_NOTICES.md"
          >
            安装目录
          </button>
        </div>
      </div>

      {/* [lc-1607] 免责声明只读态：portal 到 body，只有「关闭」 */}
      {showDisclaimer && (
        <DisclaimerModal variant="info" onClose={() => setShowDisclaimer(false)} />
      )}
    </>
  );
}
