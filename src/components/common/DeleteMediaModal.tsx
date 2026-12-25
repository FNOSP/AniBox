/* 飞牛媒体条目两步确认删除弹窗（对齐网页端 dV / uV / sV / jB 交互）：
 * - 一级弹窗：选「仅移除」（delete_file=0）直接执行；选「移除并删除文件」进入二级弹窗；
 * - 二级弹窗：拉取 GET /v/api/v1/media/itemfile/:guid 列出关联源文件，再点「彻底删除文件」才执行 delete_file=1；
 * - 视觉完全复用 72-meta-edit.css 的 .me-mask / .me-modal 材质与 Apple Spring 动效。 */
import "../../styles/72-meta-edit.css";
import { useCallback, useEffect, useState } from "react";
import { createPortal } from "react-dom";
import { invoke } from "@tauri-apps/api/core";
import { AlertTriangle as IcoWarnL, FileVideo as IcoFileL, Loader2 as IcoLoaderL, Trash2 as IcoTrashL, X as IcoXL } from "@/components/icons";
import { showAppToast } from "../../lib/metaApply";

export type DeleteMediaTarget = {
  /** 实际传给飞牛 DELETE /v/api/v1/item/:guid 的 guid（继续观看传 playGuid 单集 guid） */
  guid: string;
  /** 弹窗展示名称 */
  title: string;
  /** 可选副标题（如 第 1 季 · 第 3 集 或 的 2 个版本） */
  subtitle?: string;
  /** 可选：仅删除指定的版本 media_guid 列表（管理版本内勾选删除） */
  mediaGuids?: string[];
};

type ItemFileRow = {
  mediaGuid: string;
  path: string;
  name: string;
  size: number;
};

function fmtFileSize(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return "";
  const units = ["B", "KB", "MB", "GB", "TB"];
  let v = bytes;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024;
    i += 1;
  }
  return `${v >= 100 || i === 0 ? v.toFixed(0) : v.toFixed(1)} ${units[i]}`;
}

function parseItemFiles(raw: unknown): ItemFileRow[] {
  const obj = raw && typeof raw === "object" ? (raw as Record<string, unknown>) : null;
  const arr = Array.isArray(raw)
    ? raw
    : Array.isArray(obj?.data)
      ? obj.data
      : Array.isArray(obj?.list)
        ? obj.list
        : Array.isArray(obj?.files)
          ? obj.files
          : [];
  const rows: ItemFileRow[] = [];
  for (const it of arr) {
    if (typeof it === "string") {
      const name = it.split(/[\\/]/).pop() || it;
      rows.push({ mediaGuid: "", path: it, name, size: 0 });
      continue;
    }
    if (!it || typeof it !== "object") continue;
    const r = it as Record<string, unknown>;
    const mediaGuid = String(r.media_guid ?? r.mediaGuid ?? "").trim();
    const path = String(r.path ?? r.file_path ?? r.filePath ?? r.file ?? "").trim();
    const name =
      String(r.filename ?? r.name ?? r.file_name ?? r.fileName ?? r.title ?? "").trim() ||
      path.split(/[\\/]/).pop() ||
      "未知文件";
    const size = Number(r.size ?? r.file_size ?? r.fileSize ?? 0) || 0;
    rows.push({ mediaGuid, path: path || name, name, size });
  }
  return rows;
}

export function DeleteMediaModal({
  target,
  onClose,
  onDeleted,
}: {
  target: DeleteMediaTarget;
  onClose: () => void;
  onDeleted: (guid: string) => void;
}) {
  const [step, setStep] = useState<"confirm" | "files">("confirm");
  const [closing, setClosing] = useState(false);
  const [busy, setBusy] = useState(false);
  const [loadingFiles, setLoadingFiles] = useState(false);
  const [files, setFiles] = useState<ItemFileRow[]>([]);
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

  const enterFileConfirm = async () => {
    setStep("files");
    setErr("");
    setLoadingFiles(true);
    try {
      const res = await invoke<unknown>("get_item_files", { guid: target.guid });
      const parsed = parseItemFiles(res);
      const selectedSet =
        target.mediaGuids && target.mediaGuids.length > 0 ? new Set(target.mediaGuids) : null;
      setFiles(
        selectedSet
          ? parsed.filter((f) => !f.mediaGuid || selectedSet.has(f.mediaGuid))
          : parsed,
      );
    } catch (e) {
      setErr(`获取关联文件失败：${String(e)}`);
      setFiles([]);
    } finally {
      setLoadingFiles(false);
    }
  };

  const executeDelete = async (deleteFile: boolean) => {
    if (busy) return;
    setBusy(true);
    setErr("");
    try {
      await invoke("delete_media_item", {
        guid: target.guid,
        deleteFile,
        mediaGuids: target.mediaGuids ?? [],
      });
      showAppToast(deleteFile ? "已移除并删除关联文件" : "已从媒体库移除");
      onDeleted(target.guid);
      onClose();
    } catch (e) {
      setErr(`删除失败：${String(e)}`);
      setBusy(false);
    }
  };

  const displayName = target.subtitle ? `《${target.title}》${target.subtitle}` : `《${target.title}》`;

  return createPortal(
    <div
      className={`me-mask${closing ? " is-closing" : ""}`}
      onClick={(e) => {
        if (e.target === e.currentTarget) requestClose();
      }}
    >
      <div
        className={`me-modal cam-dialog${step === "files" ? " cam-dialog-wide" : ""}${
          closing ? " is-closing" : ""
        }`}
        role="dialog"
        aria-modal="true"
        aria-label={step === "confirm" ? "删除视频" : "确认彻底删除文件"}
      >
        <div className="cam-dialog-head">
          <div className="cam-dialog-title">
            <span className="cam-dialog-badge is-danger">
              <IcoWarnL size={16} strokeWidth={2} />
            </span>
            <span>{step === "confirm" ? "删除视频" : "彻底删除关联文件"}</span>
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
          {step === "confirm" ? (
            <>
              <p className="cam-dialog-desc">
                即将从媒体库移除 <strong>{displayName}</strong>。移除后，所选视频文件将不再被自动扫描添加回当前媒体库。
              </p>
              <p className="cam-dialog-hint">请选择仅移除条目，或同时删除 NAS 中的关联视频文件。</p>
            </>
          ) : (
            <>
              <p className="cam-dialog-desc">
                彻底删除 <strong>{displayName}</strong> 的源文件后<strong>无法恢复</strong>。
                {!loadingFiles && files.length > 0 ? `共关联 ${files.length} 个视频文件：` : ""}
              </p>
              <div className="cam-file-box">
                {loadingFiles ? (
                  <div className="cam-file-empty">
                    <IcoLoaderL size={16} className="cam-spin" />
                    <span>正在读取关联文件列表…</span>
                  </div>
                ) : files.length > 0 ? (
                  <ul className="cam-file-list">
                    {files.map((f, idx) => (
                      <li key={`${f.path}-${idx}`} className="cam-file-row" title={f.path}>
                        <IcoFileL size={14} strokeWidth={1.8} className="cam-file-ico" />
                        <span className="cam-file-path">{f.path}</span>
                        {f.size > 0 && <span className="cam-file-size">{fmtFileSize(f.size)}</span>}
                      </li>
                    ))}
                  </ul>
                ) : (
                  <div className="cam-file-empty">未返回具体文件明细，仍可执行删除操作。</div>
                )}
              </div>
            </>
          )}
          {err && <div className="cam-dialog-err">{err}</div>}
        </div>

        <div className="cam-dialog-foot">
          {step === "confirm" ? (
            <>
              <button
                type="button"
                className="cam-btn"
                onClick={requestClose}
                disabled={busy}
              >
                取消
              </button>
              <button
                type="button"
                className="cam-btn is-danger-outline"
                onClick={() => void enterFileConfirm()}
                disabled={busy}
              >
                <IcoTrashL size={14} strokeWidth={1.9} />
                移除并删除文件
              </button>
              <button
                type="button"
                className="cam-btn is-primary"
                onClick={() => void executeDelete(false)}
                disabled={busy}
              >
                {busy ? <IcoLoaderL size={14} className="cam-spin" /> : null}
                仅移除
              </button>
            </>
          ) : (
            <>
              <button
                type="button"
                className="cam-btn"
                onClick={() => {
                  setStep("confirm");
                  setErr("");
                }}
                disabled={busy}
              >
                返回上一步
              </button>
              <button
                type="button"
                className="cam-btn is-danger"
                onClick={() => void executeDelete(true)}
                disabled={busy || loadingFiles}
              >
                {busy ? <IcoLoaderL size={14} className="cam-spin" /> : <IcoTrashL size={14} strokeWidth={1.9} />}
                彻底删除文件
              </button>
            </>
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
}
