import { useEffect } from "react";
import { createPortal } from "react-dom";
import { X as IcoClose } from "lucide-react";

/** 播放器进出过渡阶段：
 *  - idle:     常态无过渡幕
 *  - entering: 进入播放器（底层界面景深微缩柔暗 + 纯黑影院幕丝滑熄灯 + 中心加载弹入）
 *  - playing:  一体播放中主窗隐藏态（静止纯黑承接幕，零动画零开销，确保退播现身首帧零闪白）
 *  - exiting:  准备退回主窗（纯黑承接帧 + 主界面预置微缩蓄势）
 *  - returned: 已稳居前台（影院黑幕淡出揭幕 + 主界面物理弹簧舒展弹回，播完自动回落 idle） */
export type IntegratedCurtainPhase = "idle" | "entering" | "playing" | "exiting" | "returned";

/** 退出播放器回归动画完整时长（略大于 CSS 460ms 弹簧落位，避免提早卸载闪烁） */
const RETURN_FINISH_MS = 490;

export type IntegratedCurtainProps = {
  phase: IntegratedCurtainPhase;
  title: string;
  onCancel: () => void;
  onReturnComplete: () => void;
};

/**
 * 播放器进出双向电影级过渡幕：
 *   - 进入播放器：影院熄灯聚焦（主窗景深退让 + 纯黑影院幕淡入 + 标题微弹浮现）；
 *   - 退出播放器：先以纯黑幕无缝承接暗色播映画面，待主窗真前台盖稳后淡出揭幕并由物理弹簧舒展回归。
 */
export function IntegratedCurtain({
  phase,
  title,
  onCancel,
  onReturnComplete,
}: IntegratedCurtainProps) {
  // 同步阶段属性到 <html> 驱动 .app-shell 景深缩放过渡；一旦经历过过渡即标 settled 防止撤属性时重放启动 appIn
  useEffect(() => {
    const root = document.documentElement;
    if (phase === "idle") {
      delete root.dataset.intpPhase;
      return;
    }
    root.dataset.intpSettled = "1";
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

  // returned 揭幕动画播完后自动收尾回落 idle，释放全部过渡样式与 DOM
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
            <span className="intp-spinner" aria-hidden="true" />
            {title ? <div className="intp-title">{title}</div> : null}
          </div>
        </>
      )}
    </div>,
    document.body,
  );
}
