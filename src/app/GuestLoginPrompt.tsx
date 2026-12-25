/* 游客登录引导弹窗（从 App.tsx 抽离，补充卸载定时器清理防止内存泄漏）。 */
import { useCallback, useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { Lock as IcoLock } from "@/components/icons";
import { DUR } from "../lib/motion";

export function GuestLoginPrompt({
  onClose,
  onGoLogin,
}: {
  onClose: () => void;
  onGoLogin: () => void;
}) {
  const [closing, setClosing] = useState(false);
  const timerRef = useRef<number | null>(null);

  useEffect(() => {
    return () => {
      if (timerRef.current !== null) window.clearTimeout(timerRef.current);
    };
  }, []);

  const requestClose = useCallback(() => {
    if (closing) return;
    setClosing(true);
    timerRef.current = window.setTimeout(onClose, DUR.tap);
  }, [closing, onClose]);

  const goLogin = useCallback(() => {
    if (closing) return;
    setClosing(true);
    timerRef.current = window.setTimeout(onGoLogin, DUR.tap);
  }, [closing, onGoLogin]);

  useEffect(() => {
    const h = (e: KeyboardEvent) => {
      if (e.key === "Escape") requestClose();
    };
    window.addEventListener("keydown", h);
    return () => window.removeEventListener("keydown", h);
  }, [requestClose]);

  return createPortal(
    <div className={`ddet-mask${closing ? " gst-mask-closing" : ""}`} onClick={requestClose}>
      <div className="ddet gst-modal" onClick={(e) => e.stopPropagation()}>
        <div className="gst-badge">
          <IcoLock size={24} strokeWidth={2} />
        </div>
        <h3 className="gst-hd">登录后即可查看详情、播放与管理媒体库</h3>
        <p className="gst-sub">在设置里填入飞牛服务器地址与账号即可登录</p>
        <div className="gst-acts">
          <button className="gst-btn ghost" onClick={requestClose}>
            再看看
          </button>
          <button className="gst-btn primary" onClick={goLogin}>
            去登录
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}
