import { useEffect } from "react";
import { createPortal } from "react-dom";
import { X as IcoClose } from "@/components/icons";

/** 播放器进出过渡阶段（无黑屏毛玻璃景深方案）：
 *  - idle:     常态无过渡层
 *  - entering: 进入播放器（主视图景深推近柔焦 + 通透毛玻璃层 + 居中磨砂胶囊弹簧浮现）
 *  - playing:  一体播放中主窗隐藏态（静止轻柔虚化待命，零动画零开销，回到软件首帧即透出界面色彩）
 *  - exiting:  准备退回主窗（轻柔失焦预备帧，绝不盖死黑屏）
 *  - returned: 已稳居前台（轻玻璃纱散去 + 主视图清晰合焦并以物理弹簧回拉落稳，播完自动回落 idle） */
export type IntegratedCurtainPhase = "idle" | "entering" | "playing" | "exiting" | "returned";

/** 退出播放器回归动画完整时长（略大于 CSS 460ms 弹簧回拉，避免提早卸载闪烁） */
const RETURN_FINISH_MS = 490;

export type IntegratedCurtainProps = {
  phase: IntegratedCurtainPhase;
  title: string;
  onCancel: () => void;
  onReturnComplete: () => void;
};

/**
 * 播放器进出双向毛玻璃景深过渡层（不做黑屏转场）：
 *   - 进入播放器：保留原界面剧照与色彩透出，镜头微幅推近柔焦 + 悬浮磨砂玻璃加载胶囊；
 *   - 退出播放器：一回到软件即透见原界面色彩轮廓，随后柔焦锐利合焦并由物理弹簧回拉落位。
 */
export function IntegratedCurtain({
  phase,
  title,
  onCancel,
  onReturnComplete,
}: IntegratedCurtainProps) {
  // 同步阶段属性到 <html> 驱动 .app-shell > .main-row 景深推拉与合焦（不触碰 .app-shell 外壳圆角）
  useEffect(() => {
    const root = document.documentElement;
    if (phase === "idle") {
      delete root.dataset.intpPhase;
      return;
    }
    root.dataset.intpPhase = phase;
    return () => {
      delete root.dataset.intpPhase;
    };
  }, [phase]);

  // 仅在 entering 加载期允许按 Esc 取消起播并返回
  useEffect(() => {
    if (phase !== "entering") return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        onCancel();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [phase, onCancel]);

  // returned 回归动画播完后自动收尾回落 idle，释放全部过渡样式与 DOM
  useEffect(() => {
    if (phase !== "returned") return;
    const reduced =
      typeof window !== "undefined" &&
      window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
    const wait = reduced ? 0 : RETURN_FINISH_MS;
    const timer = window.setTimeout(onReturnComplete, wait);
    return () => window.clearTimeout(timer);
  }, [phase, onReturnComplete]);

  if (phase === "idle") return null;

  const isEntering = phase === "entering";

  return createPortal(
    <div
      className={`intp-curtain is-${phase}`}
      role={isEntering ? "status" : undefined}
      aria-live={isEntering ? "polite" : undefined}
      aria-busy={isEntering ? "true" : undefined}
      aria-hidden={!isEntering || undefined}
    >
      {isEntering && (
        <>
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
            <div className="intp-pill">
              <span className="intp-spinner" aria-hidden="true" />
              {title ? <div className="intp-title">{title}</div> : null}
            </div>
          </div>
        </>
      )}
    </div>,
    document.body,
  );
}
