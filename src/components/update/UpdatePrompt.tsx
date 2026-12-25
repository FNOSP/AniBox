/* [lc-1710] 启动更新提示弹窗。
   外壳复用仓库既有的 .ddet-mask / .ddet（与设置面板同款），内部样式全走 44-update.css 的 upx-*。
   portal 到 body：不被 .app-shell 的圆角/溢出与视图转场上下文裁剪。
   逻辑与设置面板「更新与维护」一致：update_check 的结果直接传入，下载/补丁复用
   update_download / patch_apply / update_install 与 update-progress / patch-progress 事件。 */
import "../../styles/44-update.css";
import { useCallback, useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { openUrl } from "@tauri-apps/plugin-opener";
import {
  CheckCircle2 as IcoCheck,
  ChevronRight as IcoChevronRight,
  Download as IcoDownload,
  ExternalLink as IcoExt,
  Heart as IcoHeart,
  PackageCheck as IcoReady,
  Sparkles as IcoSparkles,
  Star as IcoStar,
  X as IcoXL,
} from "@/components/icons";
import type { UpdateCheckResult, UpdateDownloadResult, UpdateProgress } from "../../types";
import { asText, formatBytes, formatSpeed, versionLabel } from "../../lib/update";
import { updateManager, type UpdateRuntimeState } from "../../lib/updateManager";

import { AFDIAN_URL } from "../sponsor/sponsorConfig";

const STAR_URL = "https://github.com/FNOSP/AniBox";

/** [lc-1776] 极简 markdown → HTML（更新日志渲染；不引入依赖）：
 *  支持标题/加粗/斜体/行内代码/有序与无序列表/引用（多行合并）/水平线/链接/表格；其余按段落文本。
 *  先整体转义，再做行内替换，杜绝日志内容注入 HTML。
 *  [lc-2073] 增强：连续 blockquote 行合并为一个引用块；有序列表；
 *  跳过首个 `# ` 文档级标题（与弹窗头部的「发现新版本」重复）。 */
function escHtml(s: string): string {
  return s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
}
function inlineMd(s: string): string {
  return escHtml(s)
    .replace(/`([^`]+)`/g, '<code class="upx-md-code">$1</code>')
    .replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>")
    // 斜体：*x* 与 _x_（在加粗之后处理，避免吃掉成对 **）；前后须为行首/空白/标点，防误伤 a*b*c
    .replace(/(^|[\s（(【「,，。；;：:])\*([^*\s][^*]*)\*(?=$|[\s）)】」,，。；;：:.!?？])/g, "$1<em>$2</em>")
    .replace(/(^|[\s（(【「,，。；;：:])_([^_\s][^_]*)_(?=$|[\s）)】」,，。；;：:.!?？])/g, "$1<em>$2</em>")
    .replace(/\[([^\]]+)\]\((https?:[^)\s]+)\)/g, '<a href="$2" target="_blank" rel="noopener noreferrer">$1</a>');
}
function mdToHtml(md: string): string {
  const lines = md.replace(/\r/g, "").split("\n");
  const out: string[] = [];
  let inList: "" | "ul" | "ol" = "";
  let tableRows: string[][] = [];
  let quoteBuf: string[] = [];
  let skippedDocTitle = false;
  const flushList = () => {
    if (inList === "ul") out.push("</ul>");
    else if (inList === "ol") out.push("</ol>");
    inList = "";
  };
  const flushQuote = () => {
    if (!quoteBuf.length) return;
    out.push(`<blockquote class="upx-md-quote">${quoteBuf.map(inlineMd).join("<br />")}</blockquote>`);
    quoteBuf = [];
  };
  const flushTable = () => {
    if (!tableRows.length) return;
    const rows = tableRows.filter((r) => !r.every((c) => /^-{2,}$/.test(c.trim().replace(/\|/g, "")) || c.trim() === ""));
    if (rows.length) {
      const th = rows[0].map((c) => `<th>${inlineMd(c.trim())}</th>`).join("");
      const trs = rows.slice(1).map((r) => `<tr>${r.map((c) => `<td>${inlineMd(c.trim())}</td>`).join("")}</tr>`).join("");
      out.push(`<div class="upx-md-twrap"><table class="upx-md-table"><thead><tr>${th}</tr></thead><tbody>${trs}</tbody></table></div>`);
    }
    tableRows = [];
  };
  for (const line of lines) {
    const t = line.trim();
    if (/^\|.*\|$/.test(t)) { flushList(); flushQuote(); tableRows.push(t.slice(1, -1).split("|")); continue; }
    flushTable();
    if (!t) { flushList(); flushQuote(); continue; }
    const h = /^(#{1,4})\s+(.*)$/.exec(t);
    if (h) {
      flushList(); flushQuote();
      // [lc-2073] 文档级 h1（「# AniBox 更新日志」）与弹窗头部标题重复 → 跳过首个
      if (h[1].length === 1 && !skippedDocTitle) { skippedDocTitle = true; continue; }
      const lv = Math.min(h[1].length + 1, 5);
      out.push(`<h${lv} class="upx-md-h upx-md-h${lv}">${inlineMd(h[2])}</h${lv}>`);
      continue;
    }
    if (/^(---+|\*\*\*+)$/.test(t)) { flushList(); flushQuote(); out.push('<hr class="upx-md-hr" />'); continue; }
    if (t.startsWith(">")) {
      flushList();
      // [lc-2073] 连续引用行合并为一个 blockquote（多段说明不再碎成一串小块）
      quoteBuf.push(t.replace(/^>\s?/, ""));
      continue;
    }
    flushQuote();
    const ol = /^(\d{1,2})[.)]\s+(.*)$/.exec(t);
    if (ol) {
      if (inList !== "ol") { flushList(); out.push('<ol class="upx-md-ol">'); inList = "ol"; }
      out.push(`<li>${inlineMd(ol[2])}</li>`);
      continue;
    }
    if (/^[-*+]\s+/.test(t)) {
      if (inList !== "ul") { flushList(); out.push('<ul class="upx-md-ul">'); inList = "ul"; }
      out.push(`<li>${inlineMd(t.replace(/^[-*+]\s+/, ""))}</li>`);
      continue;
    }
    flushList();
    out.push(`<p class="upx-md-p">${inlineMd(t)}</p>`);
  }
  flushList(); flushQuote(); flushTable();
  return out.join("\n");
}

/** 用系统默认浏览器打开外链（同 SettingsPanel / FeedbackPanel 的做法）。 */
async function openExternal(url: string) {
  try {
    await openUrl(url);
  } catch {
    window.open(url, "_blank", "noopener,noreferrer");
  }
}

type BusyPhase = "idle" | "downloading" | "applying" | "installing";

function normVer(v: string | undefined | null): string {
  return (v ?? "").trim().replace(/^v/i, "");
}

const UPDATE_CLOSE_MS = 200;

export function UpdatePrompt({
  info,
  initialDownloaded = null,
  onDefer,
  onOpenSponsor,
  onClose,
}: {
  info: UpdateCheckResult;
  /** 后台下载完成或命中本地缓存安装包时直接传入，弹窗将直接呈现「立即安装」态 */
  initialDownloaded?: UpdateDownloadResult | null;
  /** 用户在尚未安装就绪时点「稍后提醒」/ 关闭弹窗：交由外层转入后台自动下载 */
  onDefer?: () => void;
  /** 点击赞赏支持入口：直接打开赞助支持界面（未传入时兜底直达爱发电） */
  onOpenSponsor?: () => void;
  onClose: () => void;
}) {
  const targetVer = normVer(info.latestVersion);
  const pickReady = (st: UpdateRuntimeState): UpdateDownloadResult | null => {
    if (st.downloaded && normVer(st.downloaded.version) === targetVer) {
      return { path: st.downloaded.path, size: st.downloaded.size };
    }
    return initialDownloaded ?? info.cachedDownload ?? null;
  };
  const initSnap = updateManager.getState();
  const initReady = pickReady(initSnap);
  const initDownloading =
    !initReady && initSnap.phase === "downloading" && normVer(initSnap.downloadingVersion) === targetVer;

  const [closing, setClosing] = useState(false);
  const [busy, setBusy] = useState<BusyPhase>(initDownloading ? "downloading" : "idle");
  const [progress, setProgress] = useState<{ percent: number; message: string; speed: number } | null>(
    initDownloading ? initSnap.progress : null,
  );
  const [downloaded, setDownloaded] = useState<UpdateDownloadResult | null>(initReady);
  const [applied, setApplied] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  // 「取消」是用户主动发起的：此后 update_download 的 reject 不再当成错误展示，关窗也不再转后台
  const cancelRequested = useRef(false);

  const isHotfix = info.updateType === "hotfix";
  const latest = versionLabel(info.latestVersion);
  const current = versionLabel(info.currentVersion);

  const requestClose = useCallback(() => {
    if (closing || busy === "installing") return;
    if (!isHotfix && !downloaded && !cancelRequested.current) {
      onDefer?.();
    }
    setClosing(true);
    window.setTimeout(onClose, UPDATE_CLOSE_MS); // 与 .upx-mask.is-closing 200ms 退场动画对齐
  }, [closing, busy, isHotfix, downloaded, onDefer, onClose]);

  useEffect(() => {
    const h = (e: KeyboardEvent) => {
      if (e.key === "Escape") requestClose();
    };
    window.addEventListener("keydown", h);
    return () => window.removeEventListener("keydown", h);
  }, [requestClose]);

  /* 订阅全局更新调度器（统一接收全量下载进度与就绪态） + 保留热补丁 patch-progress 监听。 */
  useEffect(() => {
    const syncRuntime = (st: UpdateRuntimeState) => {
      const sameDl = normVer(st.downloadingVersion) === targetVer;
      const sameReady = st.downloaded && normVer(st.downloaded.version) === targetVer;
      if (sameReady && st.downloaded) {
        setDownloaded({ path: st.downloaded.path, size: st.downloaded.size });
        setProgress(null);
        setBusy((cur) => (cur === "downloading" ? "idle" : cur));
        return;
      }
      if (st.phase === "downloading" && sameDl) {
        setBusy((cur) => (cur === "installing" || cur === "applying" ? cur : "downloading"));
        if (st.progress) setProgress(st.progress);
      } else if (st.phase === "idle") {
        setBusy((cur) => (cur === "downloading" ? "idle" : cur));
      }
    };
    syncRuntime(updateManager.getState());
    const unsub = updateManager.subscribe(syncRuntime);

    const onPatchProgress = (e: { payload: unknown }) => {
      const p = (e.payload ?? {}) as Partial<UpdateProgress> & Record<string, unknown>;
      let percent = Number(p.percent);
      if (!Number.isFinite(percent)) {
        const loaded = Number(p.loaded);
        const total = Number(p.total);
        percent = Number.isFinite(loaded) && Number.isFinite(total) && total > 0 ? (loaded / total) * 100 : 0;
      }
      percent = Math.max(0, Math.min(100, percent));
      const speed = Number(p.speed);
      setProgress({
        percent,
        message: asText(p.message ?? p.phase),
        speed: Number.isFinite(speed) && speed > 0 ? speed : 0,
      });
    };
    let cancelled = false;
    let unlistenPatch: (() => void) | null = null;
    listen("patch-progress", onPatchProgress)
      .then((f) => {
        if (cancelled) {
          f();
        } else {
          unlistenPatch = f;
        }
      })
      .catch(() => {});
    return () => {
      cancelled = true;
      unsub();
      unlistenPatch?.();
    };
  }, [targetVer]);

  // 外层在弹窗已打开状态下切到就绪态（例如同版本后台下载完成）时即时同步
  useEffect(() => {
    if (initialDownloaded?.path) {
      setDownloaded(initialDownloaded);
      setProgress(null);
      setBusy((cur) => (cur === "downloading" ? "idle" : cur));
    }
  }, [initialDownloaded]);

  const download = useCallback(async () => {
    cancelRequested.current = false;
    setBusy("downloading");
    setError("");
    setNotice("");
    setProgress({ percent: 0, message: "准备下载…", speed: 0 });
    try {
      const r = await updateManager.startDownload(info, { background: false });
      setDownloaded(r);
      setProgress(null);
    } catch (e) {
      if (!cancelRequested.current) {
        setError(String(e));
        setProgress(null);
      } else {
        setProgress(null);
      }
    } finally {
      setBusy("idle");
    }
  }, [info]);

  const cancelDownload = useCallback(async () => {
    cancelRequested.current = true;
    setProgress((p) => (p ? { ...p, message: "正在取消…" } : p));
    try {
      await updateManager.cancelDownload(info.latestVersion);
      setProgress(null);
      setBusy("idle");
    } catch (e) {
      setError(String(e));
    }
  }, [info.latestVersion]);

  const install = useCallback(async () => {
    if (!downloaded?.path) return;
    setBusy("installing");
    setError("");
    try {
      // 成功后后端会拉起安装器并退出应用，Promise 可能不会返回
      await invoke("update_install", { path: downloaded.path });
    } catch (e) {
      setError(String(e));
      setBusy("idle");
    }
  }, [downloaded]);

  const applyPatch = useCallback(async () => {
    setBusy("applying");
    setError("");
    setNotice("");
    setProgress({ percent: 0, message: "正在应用补丁…", speed: 0 });
    try {
      const r = await invoke<{ applied: boolean }>("patch_apply", {
        version: info.latestVersion,
      });
      if (r?.applied) {
        setApplied(true);
        setProgress(null);
      } else {
        setError("补丁未应用（后端返回 applied=false）");
        setProgress(null);
      }
    } catch (e) {
      setError(String(e));
      setProgress(null);
    } finally {
      setBusy("idle");
    }
  }, [info.latestVersion]);

  const openDetails = useCallback(() => {
    const url = info.htmlUrl.trim();
    if (!url || url === "#") {
      setNotice("该版本未提供详情链接。");
      return;
    }
    void openExternal(url);
  }, [info.htmlUrl]);

  const downloading = busy === "downloading";
  const installing = busy === "installing";
  const applying = busy === "applying";
  const done = downloaded !== null;

  return createPortal(
    <div
      className={`upx-mask${closing ? " is-closing" : ""}`}
      role="dialog"
      aria-modal="true"
      aria-labelledby="upx-modal-title"
      onClick={requestClose}
    >
      <div
        className={`upx-modal${closing ? " is-closing" : ""}`}
        onClick={(e) => e.stopPropagation()}
      >
        <header className="upx-hd">
          <div
            className={`upx-badge${isHotfix ? " hot" : done ? " ready" : ""}`}
            aria-hidden="true"
          >
            {isHotfix ? (
              <IcoSparkles size={22} strokeWidth={2} />
            ) : done ? (
              <IcoReady size={22} strokeWidth={2} />
            ) : (
              <IcoDownload size={22} strokeWidth={2} />
            )}
          </div>
          <div className="upx-hdm">
            <div className="upx-title-row">
              <h2 id="upx-modal-title" className="upx-title">
                {!isHotfix && done ? `新版本已就绪 ${latest || "—"}` : `发现新版本 ${latest || "—"}`}
              </h2>
              <span className={`upx-chip${isHotfix ? " hot" : done ? " ready" : ""}`}>
                {isHotfix ? "热补丁" : done ? "已就绪" : "全量更新"}
              </span>
            </div>
            <div className="upx-meta">
              {current && latest && <span>{`${current} → ${latest}`}</span>}
              {!isHotfix && downloaded?.size ? <span>{formatBytes(downloaded.size)}</span> : null}
              {info.publishedAt && <span>{info.publishedAt}</span>}
              {info.source && <span className="upx-meta-src">{info.source}</span>}
            </div>
          </div>
          <button
            type="button"
            className="upx-close"
            title={done ? "稍后安装（Esc）" : "稍后提醒（Esc）"}
            aria-label="关闭"
            onClick={requestClose}
          >
            <IcoXL size={16} strokeWidth={1.9} />
          </button>
        </header>

        <div className="upx-body">
          <div
            className="upx-notes upx-md"
            dangerouslySetInnerHTML={{ __html: mdToHtml(info.notes.trim() || "本次更新暂无详细说明。") }}
          />

          {progress && (
            <div className="upx-progress">
              <div className="upx-progress-meta">
                <span className="upx-msg">{progress.message || "下载中…"}</span>
                <div className="upx-progress-nums">
                  {progress.speed > 0 && <span className="upx-speed">{formatSpeed(progress.speed)}</span>}
                  <span className="upx-pct">{Math.round(progress.percent)}%</span>
                </div>
              </div>
              <div className="upx-bar">
                <i style={{ width: `${progress.percent}%` }} />
              </div>
            </div>
          )}

          {installing && (
            <div className="upx-banner">正在启动安装程序，应用即将退出…</div>
          )}
          {!installing && done && (
            <div className="upx-banner ok">
              <IcoCheck size={15} strokeWidth={2.1} aria-hidden="true" />
              <span>最新版安装包已就绪，点击「立即安装」将启动安装程序并退出应用。</span>
            </div>
          )}
          {applied && (
            <div className="upx-banner ok">
              <IcoCheck size={15} strokeWidth={2.1} aria-hidden="true" />
              <span>补丁已应用，重启应用后生效。</span>
            </div>
          )}
          {notice && <div className="upx-banner">{notice}</div>}
          {error && (
            <div className="upx-err">
              <span>{error}</span>
              {!isHotfix && !done && (
                <button type="button" className="upx-btn-inline" disabled={busy !== "idle"} onClick={download}>
                  重试
                </button>
              )}
            </div>
          )}

          {/* 重点支持条：星标（视觉重点）+ 赞赏入口（点击直达） */}
          <div className="upx-support-row">
            <button
              type="button"
              className="upx-support-card is-star"
              disabled={installing}
              onClick={() => void openExternal(STAR_URL)}
              title="前往 GitHub 为 AniBox 点亮星标"
            >
              <span className="upx-support-ico is-star" aria-hidden="true">
                <IcoStar size={16} strokeWidth={2} fill="currentColor" />
              </span>
              <span className="upx-support-text">
                <span className="upx-support-title">给作者点个星标</span>
                <span className="upx-support-sub">GitHub Star</span>
              </span>
              <IcoExt className="upx-support-arrow" size={14} strokeWidth={2} aria-hidden="true" />
            </button>

            <button
              type="button"
              className="upx-support-card is-sponsor"
              disabled={installing}
              onClick={() => {
                if (onOpenSponsor) onOpenSponsor();
                else void openExternal(AFDIAN_URL);
              }}
              title="打开赞助支持（爱发电与微信赞赏码）"
            >
              <span className="upx-support-ico is-sponsor" aria-hidden="true">
                <IcoHeart size={15} strokeWidth={2} fill="currentColor" />
              </span>
              <span className="upx-support-text">
                <span className="upx-support-title">赞赏支持</span>
                <span className="upx-support-sub">爱发电与赞赏码</span>
              </span>
              <IcoChevronRight className="upx-support-arrow" size={15} strokeWidth={2} aria-hidden="true" />
            </button>
          </div>
        </div>

        <footer className="upx-acts">
          <div className="upx-acts-links">
            <button
              type="button"
              className="upx-link-btn"
              disabled={installing}
              onClick={openDetails}
            >
              <span>查看详情</span>
              <IcoExt size={13} strokeWidth={1.8} />
            </button>
          </div>

          <div className="upx-acts-main">
            {downloading && (
              <button type="button" className="upx-btn secondary" onClick={cancelDownload}>
                取消下载
              </button>
            )}
            <button type="button" className="upx-btn secondary" disabled={installing} onClick={requestClose}>
              {done ? "稍后安装" : "稍后提醒"}
            </button>
            {isHotfix ? (
              <button
                type="button"
                className="upx-btn primary"
                disabled={applied || busy !== "idle"}
                onClick={applyPatch}
              >
                {applied ? "补丁已应用" : applying ? "应用中…" : "应用补丁"}
              </button>
            ) : done ? (
              <button
                type="button"
                className="upx-btn primary"
                disabled={installing || busy !== "idle"}
                onClick={install}
              >
                {installing ? "安装中…" : "立即安装"}
              </button>
            ) : (
              <button
                type="button"
                className="upx-btn primary"
                disabled={downloading || busy !== "idle"}
                onClick={download}
              >
                {downloading ? "下载中…" : "下载安装包"}
              </button>
            )}
          </div>
        </footer>
      </div>
    </div>,
    document.body,
  );
}
