/* 社区账号登录 / 注册弹窗：
 * 供未登录态在社区页发言、反馈、回帖或详情页讨论时就地呼出，完成后通过会话总线全局同步。 */
import { useEffect } from "react";
import { createPortal } from "react-dom";
import { X as IcoX } from "@/components/icons";
import type { CommunitySession } from "../../lib/community";
import { emitCommunitySession } from "../../lib/communitySessionBus";
import { AuthPanel } from "./AuthPanel";

export type CommunityAuthMode = "login" | "register";

export function CommunityAuthModal({
  mode = "login",
  reason,
  onSuccess,
  onClose,
}: {
  mode?: CommunityAuthMode;
  reason?: string;
  onSuccess?: (session: CommunitySession) => void;
  onClose: () => void;
}) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  const title = reason || (mode === "register" ? "注册社区账号" : "登录社区账号");

  return createPortal(
    <div
      className="dhub-modal-mask cv2-auth-mask"
      onClick={(e) => e.target === e.currentTarget && onClose()}
    >
      <div
        className="dhub-modal cv2-auth-modal"
        role="dialog"
        aria-modal="true"
        aria-label={title}
      >
        <div className="dhub-modal-hd">
          <h3>{title}</h3>
          <button
            type="button"
            className="dhub-icon-btn"
            onClick={onClose}
            aria-label="关闭"
          >
            <IcoX size={16} />
          </button>
        </div>
        <div className="cv2-auth-modal-body">
          <AuthPanel
            initialMode={mode}
            onDone={(sess) => {
              emitCommunitySession(sess);
              onSuccess?.(sess);
              onClose();
            }}
          />
        </div>
      </div>
    </div>,
    document.body,
  );
}
