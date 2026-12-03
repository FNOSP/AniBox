import { useEffect } from "react";
import { createPortal } from "react-dom";
import { X as IcoClose } from "lucide-react";

export type IntegratedCurtainProps = {
  visible: boolean;
  title: string;
  onCancel: () => void;
};

/**
 * 软件内一体播放起播过渡幕：
 * 在 mpv 启动或热复用加载首帧的极短窗口内，于主窗口原位平滑过渡至纯黑影院底，
 * 随后由 Rust 将已就绪的 mpv 窗口 1:1 盖稳并隐藏主窗，实现完整连贯的进播手感。
 */
export function IntegratedCurtain({ visible, title, onCancel }: IntegratedCurtainProps) {
  useEffect(() => {
    if (!visible) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        onCancel();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [visible, onCancel]);

  if (!visible) return null;

  return createPortal(
    <div className="intp-curtain" role="status" aria-live="polite" aria-busy="true">
      <div className="intp-topbar" data-tauri-drag-region>
        <button
          type="button"
          className="intp-close"
          aria-label="取消播放并返回"
          title="返回"
          onClick={onCancel}
        >
          <IcoClose size={15} strokeWidth={1.8} />
        </button>
      </div>
      <div className="intp-center" data-tauri-drag-region>
        <span className="intp-spinner" aria-hidden="true" />
        {title ? <div className="intp-title">{title}</div> : null}
      </div>
    </div>,
    document.body,
  );
}
