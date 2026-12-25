/* 飞牛「管理版本」弹窗（对齐网页端 Sq / xq / TK / wK / _q / fq）：
 * - 拉取 GET /v/api/v1/media/itemfile/:guid 展示单集或电影关联的所有版本文件；
 * - 支持多选版本，底部可执行：删除所选版本 / 解除与当前影片的匹配 / 匹配为其他影片；
 * - 复用 .me-mask / .me-modal / .cam-dialog 材质与 Apple Spring 动效。 */
import "../../styles/72-meta-edit.css";
import { useCallback, useEffect, useMemo, useState } from "react";
import { createPortal } from "react-dom";
import { invoke } from "@tauri-apps/api/core";
import {
  Check as IcoCheckL,
  FileVideo as IcoFileL,
  Layers as IcoLayersL,
  Link2Off as IcoUnlinkL,
  Loader2 as IcoLoaderL,
  Search as IcoSearchL,
  Trash2 as IcoTrashL,
  X as IcoXL,
} from "@/components/icons";
import { DeleteMediaModal, type DeleteMediaTarget } from "./DeleteMediaModal";
import { UnscrapConfirmModal } from "./CardActionModals";
import type { MediaItem } from "../../types";

export type ManageVersionsTarget = {
  /** 单集或电影的 item_guid */
  guid: string;
  /** 展示标题（如 《佐佐木与文鸟小哔》 第 2 季 第 1 集） */
  title: string;
  /** 纯作品标题（用于删除/解绑子弹窗拼接） */
  baseTitle: string;
  /** 副标题（如 第 2 季 第 1 集） */
  subtitle?: string;
  /** 类型 */
  type: "Movie" | "TV";
  isEpisode?: boolean;
  seriesGuid?: string;
  seriesTitle?: string;
  seasonNumber?: number;
  episodeNumber?: number;
  isAnime?: boolean;
};

type VersionFileItem = {
  mediaGuid: string;
  filename: string;
  filePath: string;
  durationSec: number;
  createTimeMs: number;
  badges: string[];
};

function fmtDuration(sec: number): string {
  if (!Number.isFinite(sec) || sec <= 0) return "";
  const total = Math.round(sec);
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  if (h > 0) return `${h} 小时 ${m} 分钟`;
  if (m > 0) return s > 0 ? `${m} 分钟 ${s} 秒` : `${m} 分钟`;
  return `${s} 秒`;
}

function fmtDate(ms: number): string {
  if (!Number.isFinite(ms) || ms <= 0) return "";
  const ts = ms < 1e12 ? ms * 1000 : ms;
  const d = new Date(ts);
  if (Number.isNaN(d.getTime())) return "";
  const y = d.getFullYear();
  const m = String(d.getMonth() + 1).padStart(2, "0");
  const day = String(d.getDate()).padStart(2, "0");
  return `${y}-${m}-${day}`;
}

function parseVersionFiles(raw: unknown): VersionFileItem[] {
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
  const out: VersionFileItem[] = [];
  for (const it of arr) {
    if (!it || typeof it !== "object") continue;
    const r = it as Record<string, unknown>;
    const mediaGuid = String(r.media_guid ?? r.mediaGuid ?? "").trim();
    const filePath = String(r.file_path ?? r.filePath ?? r.path ?? "").trim();
    const filename =
      String(r.filename ?? r.file_name ?? r.fileName ?? r.name ?? "").trim() ||
      filePath.split(/[\\/]/).pop() ||
      "未知文件";
    const durationSec = Number(r.duration ?? 0) || 0;
    const createTimeMs = Number(r.create_time ?? r.createTime ?? 0) || 0;
    const stream =
      r.media_stream && typeof r.media_stream === "object"
        ? (r.media_stream as Record<string, unknown>)
        : null;
    const badges: string[] = [];
    const pickTags = (v: unknown) => {
      if (!Array.isArray(v)) return;
      for (const s of v) {
        const t = String(s ?? "").trim();
        if (t && !badges.includes(t)) badges.push(t);
      }
    };
    if (stream) {
      pickTags(stream.resolutions);
      pickTags(stream.color_range_type);
      pickTags(stream.audio_type);
    }
    out.push({
      mediaGuid,
      filename,
      filePath: filePath || filename,
      durationSec,
      createTimeMs,
      badges,
    });
  }
  return out;
}

export function ManageVersionsModal({
  target,
  onClose,
  onChanged,
  onRematchSelected,
}: {
  target: ManageVersionsTarget;
  onClose: () => void;
  /** 删除或解除匹配成功后刷新页面数据 */
  onChanged: () => void;
  /** 勾选版本后点击「匹配为其他影片」，交由父级打开 MetaEditModal 并携带 mediaGuids */
  onRematchSelected: (mediaGuids: string[]) => void;
}) {
  const [closing, setClosing] = useState(false);
  const [loading, setLoading] = useState(true);
  const [err, setErr] = useState("");
  const [files, setFiles] = useState<VersionFileItem[]>([]);
  const [selected, setSelected] = useState<string[]>([]);
  const [deleteTarget, setDeleteTarget] = useState<DeleteMediaTarget | null>(null);
  const [unscrapOpen, setUnscrapOpen] = useState(false);

  const loadFiles = useCallback(async () => {
    setLoading(true);
    setErr("");
    try {
      const res = await invoke<unknown>("get_item_files", { guid: target.guid });
      const list = parseVersionFiles(res);
      setFiles(list);
      setSelected((prev) => prev.filter((id) => list.some((f) => f.mediaGuid === id)));
    } catch (e) {
      setErr(`读取版本列表失败：${String(e)}`);
      setFiles([]);
    } finally {
      setLoading(false);
    }
  }, [target.guid]);

  useEffect(() => {
    void loadFiles();
  }, [loadFiles]);

  const requestClose = useCallback(() => {
    if (closing || deleteTarget || unscrapOpen) return;
    setClosing(true);
    window.setTimeout(() => onClose(), 180);
  }, [closing, deleteTarget, unscrapOpen, onClose]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") requestClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [requestClose]);

  const toggleSelect = (mediaGuid: string) => {
    if (!mediaGuid) return;
    setSelected((prev) =>
      prev.includes(mediaGuid) ? prev.filter((x) => x !== mediaGuid) : [...prev, mediaGuid],
    );
  };

  const selectedCount = selected.length;
  const allSelected = files.length > 0 && selectedCount === files.length;

  const toggleSelectAll = () => {
    if (allSelected) {
      setSelected([]);
    } else {
      setSelected(files.map((f) => f.mediaGuid).filter(Boolean));
    }
  };

  const unscrapItem: MediaItem = useMemo(
    () => ({
      guid: target.guid,
      title: target.baseTitle,
      type: target.isEpisode ? "Episode" : target.type,
    }),
    [target.guid, target.baseTitle, target.isEpisode],
  );

  const disabledHint = files.length === 0 ? "当前没有文件" : "请先勾选至少一个版本";

  return createPortal(
    <>
      <div
        className={`me-mask${closing ? " is-closing" : ""}`}
        onClick={(e) => {
          if (e.target === e.currentTarget) requestClose();
        }}
      >
        <div
          className={`me-modal cam-dialog cam-dialog-versions${closing ? " is-closing" : ""}`}
          role="dialog"
          aria-modal="true"
          aria-label="管理版本"
        >
          <div className="cam-dialog-head">
            <div className="cam-dialog-title">
              <span className="cam-dialog-badge">
                <IcoLayersL size={16} strokeWidth={2} />
              </span>
              <span>管理版本</span>
            </div>
            <button
              type="button"
              className="cam-dialog-close"
              onClick={requestClose}
              aria-label="关闭"
            >
              <IcoXL size={16} strokeWidth={2} />
            </button>
          </div>

          <div className="cam-ver-subbar">
            <span className="cam-ver-target" title={target.title}>
              {target.title}
            </span>
            <div className="cam-ver-subbar-right">
              {files.length > 1 && (
                <button
                  type="button"
                  className="cam-ver-selall"
                  onClick={toggleSelectAll}
                >
                  {allSelected ? "取消全选" : "全选"}
                </button>
              )}
              <span className="cam-ver-count">共 {files.length} 个版本</span>
            </div>
          </div>

          <div className="cam-dialog-body cam-ver-body">
            {loading ? (
              <div className="cam-file-empty">
                <IcoLoaderL size={16} className="cam-spin" />
                <span>正在加载版本列表…</span>
              </div>
            ) : err ? (
              <div className="cam-dialog-err">{err}</div>
            ) : files.length === 0 ? (
              <div className="cam-file-empty">未查询到关联视频文件</div>
            ) : (
              <ul className="cam-ver-list" role="listbox" aria-multiselectable="true">
                {files.map((f, idx) => {
                  const checked = Boolean(f.mediaGuid) && selected.includes(f.mediaGuid);
                  const dur = fmtDuration(f.durationSec);
                  const added = fmtDate(f.createTimeMs);
                  return (
                    <li
                      key={f.mediaGuid || `${f.filePath}-${idx}`}
                      role="option"
                      aria-selected={checked}
                      className={`cam-ver-row${checked ? " is-checked" : ""}`}
                      onClick={() => toggleSelect(f.mediaGuid)}
                    >
                      <span className="cam-ver-idx">{idx + 1}</span>
                      <div className="cam-ver-main">
                        <div className="cam-ver-name-line">
                          <IcoFileL size={14} strokeWidth={1.8} className="cam-ver-file-ico" />
                          <span className="cam-ver-name" title={f.filename}>
                            {f.filename}
                          </span>
                        </div>
                        <div className="cam-ver-meta">
                          {dur && <span>{dur}</span>}
                          {added && <span>添加于 {added}</span>}
                          {f.badges.map((b) => (
                            <span key={b} className="cam-ver-tag">
                              {b}
                            </span>
                          ))}
                        </div>
                        <div className="cam-ver-path" title={f.filePath}>
                          位置：{f.filePath}
                        </div>
                      </div>
                      <span className={`cam-ver-check${checked ? " is-checked" : ""}`} aria-hidden="true">
                        {checked && <IcoCheckL size={12} strokeWidth={3} />}
                      </span>
                    </li>
                  );
                })}
              </ul>
            )}
          </div>

          <div className="cam-dialog-foot cam-ver-foot">
            <button
              type="button"
              className="cam-btn is-danger-outline cam-btn-left"
              disabled={selectedCount === 0}
              title={selectedCount === 0 ? disabledHint : "删除所选版本"}
              onClick={() => {
                setDeleteTarget({
                  guid: target.guid,
                  title: target.baseTitle,
                  subtitle: `${target.subtitle ? `${target.subtitle} ` : ""}的 ${selectedCount} 个版本`,
                  mediaGuids: selected,
                });
              }}
            >
              <IcoTrashL size={14} strokeWidth={1.9} />
              删除
            </button>

            <button
              type="button"
              className="cam-btn"
              disabled={selectedCount === 0}
              title={selectedCount === 0 ? disabledHint : "将所选版本从当前影片拆散"}
              onClick={() => setUnscrapOpen(true)}
            >
              <IcoUnlinkL size={14} strokeWidth={1.9} />
              解除与当前影片的匹配
            </button>

            <button
              type="button"
              className="cam-btn is-primary"
              disabled={selectedCount === 0}
              title={selectedCount === 0 ? disabledHint : "将所选版本匹配到其他影片"}
              onClick={() => {
                const picked = [...selected];
                onClose();
                onRematchSelected(picked);
              }}
            >
              <IcoSearchL size={14} strokeWidth={1.9} />
              匹配为其他影片
            </button>
          </div>
        </div>
      </div>

      {deleteTarget && (
        <DeleteMediaModal
          target={deleteTarget}
          onClose={() => setDeleteTarget(null)}
          onDeleted={() => {
            setDeleteTarget(null);
            onChanged();
            onClose();
          }}
        />
      )}

      {unscrapOpen && (
        <UnscrapConfirmModal
          item={unscrapItem}
          mediaGuids={selected}
          subtitle={`${target.subtitle ? `${target.subtitle} ` : ""}的 ${selectedCount} 个版本`}
          onClose={() => setUnscrapOpen(false)}
          onDone={() => {
            setUnscrapOpen(false);
            onChanged();
            onClose();
          }}
        />
      )}
    </>,
    document.body,
  );
}
