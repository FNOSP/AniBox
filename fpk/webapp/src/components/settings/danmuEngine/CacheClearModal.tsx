// components/settings/danmuEngine/CacheClearModal.tsx —— 内置弹幕引擎精细化缓存清理弹窗。
import { useState } from "react";
import { Check as IcoCheck, Trash2 as IcoTrash, X as IcoClose } from "@/components/icons";
import { clearEngineCache } from "../../../lib/builtinDanmu/api";
import { CACHE_CLEAR_ITEMS } from "../../../lib/builtinDanmu/catalog";
import type { CacheClearItemKey } from "../../../lib/builtinDanmu/types";
import { showAppToast } from "../../../lib/metaApply";

export function CacheClearModal({
  open,
  onClose,
  onCleared,
}: {
  open: boolean;
  onClose: () => void;
  onCleared?: () => void;
}) {
  const [selected, setSelected] = useState<CacheClearItemKey[]>(() =>
    CACHE_CLEAR_ITEMS.map((i) => i.key),
  );
  const [busy, setBusy] = useState(false);

  if (!open) return null;

  const toggle = (key: CacheClearItemKey) => {
    setSelected((prev) =>
      prev.includes(key) ? prev.filter((k) => k !== key) : [...prev, key],
    );
  };

  const handleConfirm = async () => {
    if (selected.length === 0 || busy) return;
    setBusy(true);
    try {
      const res = await clearEngineCache(selected);
      if (res.success) {
        showAppToast(
          res.restartRequired
            ? res.message
            : `已清理 ${selected.length} 项弹幕引擎缓存`,
        );
        onCleared?.();
        onClose();
      } else {
        showAppToast(res.message || "清理缓存失败");
      }
    } catch (e) {
      showAppToast(`清理失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div
      className="dme-submodal-mask"
      role="dialog"
      aria-modal="true"
      aria-label="清理引擎缓存"
      onMouseDown={(e) => {
        if (e.target === e.currentTarget && !busy) onClose();
      }}
    >
      <div className="dme-submodal">
        <div className="dme-submodal-head">
          <h3 className="dme-submodal-title">清理引擎缓存</h3>
          <button
            type="button"
            className="spg-close-btn"
            onClick={onClose}
            disabled={busy}
            aria-label="关闭"
          >
            <IcoClose size={15} />
          </button>
        </div>

        <div className="dme-submodal-body">
          <div className="dme-order-toolbar">
            <span className="dme-sub-label">
              已选 {selected.length} / {CACHE_CLEAR_ITEMS.length} 项
            </span>
            <div className="spg-inline-group">
              <button
                type="button"
                className="spg-btn"
                disabled={busy}
                onClick={() => setSelected(CACHE_CLEAR_ITEMS.map((i) => i.key))}
              >
                全选
              </button>
              <button
                type="button"
                className="spg-btn"
                disabled={busy}
                onClick={() => setSelected([])}
              >
                全不选
              </button>
            </div>
          </div>

          <div className="dme-cache-grid">
            {CACHE_CLEAR_ITEMS.map((item) => {
              const checked = selected.includes(item.key);
              return (
                <button
                  key={item.key}
                  type="button"
                  disabled={busy}
                  aria-pressed={checked}
                  className={`dme-cache-card${checked ? " on" : ""}`}
                  onClick={() => toggle(item.key)}
                >
                  <span className={`dme-check-box${checked ? " on" : ""}`}>
                    {checked && <IcoCheck size={12} strokeWidth={2.6} />}
                  </span>
                  <span className="dme-cache-name">{item.label}</span>
                </button>
              );
            })}
          </div>
        </div>

        <div className="dme-submodal-foot">
          <button type="button" className="spg-btn" disabled={busy} onClick={onClose}>
            取消
          </button>
          <button
            type="button"
            className="spg-btn is-danger"
            disabled={busy || selected.length === 0}
            onClick={() => void handleConfirm()}
          >
            <IcoTrash size={14} />
            <span>{busy ? "清理中…" : "确认清理"}</span>
          </button>
        </div>
      </div>
    </div>
  );
}
