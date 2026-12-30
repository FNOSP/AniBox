// components/update/WebUpdateModal.tsx —— Web 端（fpk）新版本提示与浏览器直链下载弹窗。
import { useEffect, useState } from "react";
import { createPortal } from "react-dom";
import { Download as IcoDownload, ExternalLink as IcoExt, X as IcoXL } from "@/components/icons";
import { DUR } from "../../lib/motion";
import {
  formatPackageSize,
  ignoreWebVersion,
  triggerBrowserDownload,
  type WebUpdateResult,
} from "../../lib/webUpdate";
import "./WebUpdateModal.css";

function renderInlineBold(text: string): (string | JSX.Element)[] {
  const parts = text.split(/(\*\*[^*]+\*\*|`[^`]+`)/g);
  return parts.map((p, idx) => {
    if (p.startsWith("**") && p.endsWith("**") && p.length > 4) {
      return <strong key={idx}>{p.slice(2, -2)}</strong>;
    }
    if (p.startsWith("`") && p.endsWith("`") && p.length > 2) {
      return <code key={idx} className="wum-code">{p.slice(1, -1)}</code>;
    }
    return p;
  });
}

function ReleaseNotesBlock({ notes }: { notes: string }) {
  const lines = notes.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
  if (!lines.length) {
    return <p className="wum-empty">包含最新功能优化与问题修复，建议下载更新。</p>;
  }
  return (
    <div className="wum-notes">
      {lines.map((line, idx) => {
        if (/^#{1,4}\s+/.test(line)) {
          return <h4 key={idx} className="wum-h">{line.replace(/^#{1,4}\s+/, "")}</h4>;
        }
        if (/^>\s*/.test(line)) {
          return <p key={idx} className="wum-quote">{renderInlineBold(line.replace(/^>\s*/, ""))}</p>;
        }
        if (/^[-*•]\s+/.test(line)) {
          return (
            <div key={idx} className="wum-li">
              <span className="wum-bullet" aria-hidden="true" />
              <span>{renderInlineBold(line.replace(/^[-*•]\s+/, ""))}</span>
            </div>
          );
        }
        if (line === "---") return null;
        return <p key={idx} className="wum-p">{renderInlineBold(line)}</p>;
      })}
    </div>
  );
}

export function WebUpdateModal({
  info,
  onClose,
}: {
  info: WebUpdateResult;
  onClose: () => void;
}) {
  const [closing, setClosing] = useState(false);

  const runClose = (after?: () => void) => {
    if (closing) return;
    setClosing(true);
    window.setTimeout(() => {
      after?.();
      onClose();
    }, DUR.tap);
  };

  useEffect(() => {
    const h = (e: KeyboardEvent) => {
      if (e.key === "Escape") runClose();
    };
    window.addEventListener("keydown", h);
    return () => window.removeEventListener("keydown", h);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [closing]);

  const sizeLabel = formatPackageSize(info.size);
  const fallbackUrl = info.fallbackUrls[0] || "";

  const handleDownloadPrimary = () => {
    triggerBrowserDownload(info.downloadUrl, info.file || undefined);
  };

  const handleIgnore = () => {
    runClose(() => ignoreWebVersion(info.latestVersion));
  };

  return createPortal(
    <div
      className={`ddet-mask wum-mask${closing ? " dsc-mask-closing" : ""}`}
      onClick={() => runClose()}
    >
      <div className="ddet dsc-modal wum-modal" onClick={(e) => e.stopPropagation()}>
        <button className="ddet-close" title="关闭（Esc）" onClick={() => runClose()}>
          <IcoXL size={15} strokeWidth={1.8} />
        </button>

        <header className="ddet-hd wum-hd">
          <div className="ddet-hdm">
            <div className="wum-title-row">
              <h2>发现新版本 v{info.latestVersion}</h2>
              {info.sourceLabel && <span className="wum-badge">{info.sourceLabel}</span>}
            </div>
            <div className="wum-meta">
              {info.currentVersion && <span>当前 v{info.currentVersion}</span>}
              {info.publishedAt && <span>发布于 {info.publishedAt}</span>}
              {sizeLabel && <span>{sizeLabel}</span>}
            </div>
          </div>
        </header>

        <div className="ddet-body dsc-body wum-body">
          <ReleaseNotesBlock notes={info.notes} />
        </div>

        <div className="wum-guide">
          下载后前往飞牛应用中心「手动安装」上传覆盖，个人配置与数据自动保留。
        </div>

        <div className="dsc-acts wum-acts">
          <div className="wum-acts-left">
            <button type="button" className="dsc-btn ghost" onClick={handleIgnore}>
              忽略此版
            </button>
            {fallbackUrl && (
              <a
                className="dsc-btn ghost wum-link-btn"
                href={fallbackUrl}
                target="_blank"
                rel="noopener noreferrer"
              >
                <IcoExt size={13} />
                备用线路
              </a>
            )}
          </div>
          <div className="wum-acts-right">
            <button type="button" className="dsc-btn ghost" onClick={() => runClose()}>
              稍后
            </button>
            <button
              type="button"
              className="dsc-btn primary wum-dl-btn"
              onClick={handleDownloadPrimary}
              disabled={!info.downloadUrl}
            >
              <IcoDownload size={14} strokeWidth={2.1} />
              下载安装包
            </button>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}
