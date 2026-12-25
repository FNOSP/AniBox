/* 海报卡轻量操作弹窗集合：
 * 1. UnscrapConfirmModal —— 「解除匹配影片」二次确认（调用 DELETE /v/api/v1/scrap/:guid）；
 * 2. RefreshMetaModal    —— 「刷新元数据」模式选择（替换所有=0 / 仅补充缺失=1 → POST /v/api/v1/item/refresh），
 *                           同时保留项目既有的「本地手动获取（TMDB / Bangumi 镜像）」快捷入口。 */
import "../../styles/72-meta-edit.css";
import { useCallback, useEffect, useState } from "react";
import { createPortal } from "react-dom";
import { invoke } from "@tauri-apps/api/core";
import {
  Link2Off as IcoUnlinkL,
  Loader2 as IcoLoaderL,
  RefreshCw as IcoRefreshL,
  Sparkles as IcoSparklesL,
  X as IcoXL,
} from "@/components/icons";
import { showAppToast } from "../../lib/metaApply";
import type { MediaItem } from "../../types";

export function UnscrapConfirmModal({
  item,
  mediaGuids,
  subtitle,
  onClose,
  onDone,
}: {
  item: MediaItem;
  mediaGuids?: string[];
  subtitle?: string;
  onClose: () => void;
  onDone: () => void;
}) {
  const [closing, setClosing] = useState(false);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");

  const requestClose = useCallback(() => {
    if (closing || busy) return;
    setClosing(true);
    window.setTimeout(() => onClose(), 180);
  }, [closing, busy, onClose]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") requestClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [requestClose]);

  const confirm = async () => {
    if (busy) return;
    setBusy(true);
    setErr("");
    try {
      await invoke("scrap_unscrap", {
        guid: item.guid,
        mediaGuids: mediaGuids && mediaGuids.length > 0 ? mediaGuids : [],
      });
      showAppToast(
        mediaGuids && mediaGuids.length > 0
          ? `已解除 ${mediaGuids.length} 个版本的匹配`
          : "已解除影片匹配",
      );
      onDone();
      onClose();
    } catch (e) {
      setErr(`解除匹配失败：${String(e)}`);
      setBusy(false);
    }
  };

  return createPortal(
    <div
      className={`me-mask${closing ? " is-closing" : ""}`}
      onClick={(e) => {
        if (e.target === e.currentTarget) requestClose();
      }}
    >
      <div
        className={`me-modal cam-dialog${closing ? " is-closing" : ""}`}
        role="dialog"
        aria-modal="true"
        aria-label="解除影片匹配"
      >
        <div className="cam-dialog-head">
          <div className="cam-dialog-title">
            <span className="cam-dialog-badge">
              <IcoUnlinkL size={16} strokeWidth={2} />
            </span>
            <span>解除影片匹配</span>
          </div>
          <button
            type="button"
            className="cam-dialog-close"
            onClick={requestClose}
            disabled={busy}
            aria-label="关闭"
          >
            <IcoXL size={16} strokeWidth={2} />
          </button>
        </div>

        <div className="cam-dialog-body">
          <p className="cam-dialog-desc">
            解除 <strong>《{item.title}》{subtitle ? ` ${subtitle}` : ""}</strong> 的匹配后，视频将以文件形式展示并归入“其他”分类，不再自动匹配，后续可随时手动重新匹配。
          </p>
          {err && <div className="cam-dialog-err">{err}</div>}
        </div>

        <div className="cam-dialog-foot">
          <button type="button" className="cam-btn" onClick={requestClose} disabled={busy}>
            取消
          </button>
          <button
            type="button"
            className="cam-btn is-primary"
            onClick={() => void confirm()}
            disabled={busy}
          >
            {busy ? <IcoLoaderL size={14} className="cam-spin" /> : null}
            确认解除
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}

export function RefreshMetaModal({
  item,
  onClose,
  onDone,
  onOpenLocalPicker,
}: {
  item: MediaItem;
  onClose: () => void;
  onDone: () => void;
  /** 保留既有 TMDB / Bangumi 本地镜像手动覆盖能力 */
  onOpenLocalPicker?: (item: MediaItem) => void;
}) {
  const [mode, setMode] = useState<0 | 1>(0);
  const [closing, setClosing] = useState(false);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");

  const requestClose = useCallback(() => {
    if (closing || busy) return;
    setClosing(true);
    window.setTimeout(() => onClose(), 180);
  }, [closing, busy, onClose]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") requestClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [requestClose]);

  const submit = async () => {
    if (busy) return;
    setBusy(true);
    setErr("");
    try {
      await invoke("refresh_item", { guid: item.guid, mode });
      showAppToast("正在刷新元数据，请稍后查看");
      onDone();
      onClose();
    } catch (e) {
      setErr(`刷新元数据失败：${String(e)}`);
      setBusy(false);
    }
  };

  return createPortal(
    <div
      className={`me-mask${closing ? " is-closing" : ""}`}
      onClick={(e) => {
        if (e.target === e.currentTarget) requestClose();
      }}
    >
      <div
        className={`me-modal cam-dialog${closing ? " is-closing" : ""}`}
        role="dialog"
        aria-modal="true"
        aria-label="刷新元数据"
      >
        <div className="cam-dialog-head">
          <div className="cam-dialog-title">
            <span className="cam-dialog-badge">
              <IcoRefreshL size={16} strokeWidth={2} />
            </span>
            <span>刷新元数据</span>
          </div>
          <button
            type="button"
            className="cam-dialog-close"
            onClick={requestClose}
            disabled={busy}
            aria-label="关闭"
          >
            <IcoXL size={16} strokeWidth={2} />
          </button>
        </div>

        <div className="cam-dialog-body">
          <p className="cam-dialog-desc">
            更新 <strong>《{item.title}》</strong> 的影片信息、海报与字幕，同项内容 10 分钟内仅执行一次。
          </p>
          <div className="cam-radio-group" role="radiogroup" aria-label="刷新方式">
            <label className={`cam-radio-opt${mode === 0 ? " is-active" : ""}`}>
              <input
                type="radio"
                name="refresh-mode"
                checked={mode === 0}
                onChange={() => setMode(0)}
              />
              <span>替换所有元数据</span>
            </label>
            <label className={`cam-radio-opt${mode === 1 ? " is-active" : ""}`}>
              <input
                type="radio"
                name="refresh-mode"
                checked={mode === 1}
                onChange={() => setMode(1)}
              />
              <span>仅补充缺失的元数据</span>
            </label>
          </div>
          {err && <div className="cam-dialog-err">{err}</div>}
        </div>

        <div className="cam-dialog-foot">
          {onOpenLocalPicker && (
            <button
              type="button"
              className="cam-btn cam-btn-ghost cam-btn-left"
              onClick={() => {
                onClose();
                onOpenLocalPicker(item);
              }}
              disabled={busy}
            >
              <IcoSparklesL size={14} strokeWidth={1.9} />
              镜像手动补全
            </button>
          )}
          <button type="button" className="cam-btn" onClick={requestClose} disabled={busy}>
            取消
          </button>
          <button
            type="button"
            className="cam-btn is-primary"
            onClick={() => void submit()}
            disabled={busy}
          >
            {busy ? <IcoLoaderL size={14} className="cam-spin" /> : null}
            开始刷新
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}
