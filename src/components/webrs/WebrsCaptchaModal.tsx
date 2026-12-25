/* [lc-1606 / lc-1747] 在线源反爬验证弹窗（type1 图片验证码 + 可见窗手动验证兜底按钮） */
import { useEffect } from "react";
import { createPortal } from "react-dom";

/** 「打开网页手动验证」入口：可见窗手动过验（webrs_captcha_visible）。
 *  无可用 URL（前端拿不到该源任何绝对地址）时禁用，悬浮提示原因。 */
export function ManualVerifyButton({
  rule,
  urlFor,
  onOpen,
}: {
  rule: string;
  urlFor: (rule: string) => string | null;
  onOpen: (rule: string) => void;
}) {
  const url = urlFor(rule);
  return (
    <button
      className="webrs-manual"
      disabled={!url}
      title={
        url
          ? `在可见窗口打开该源页面手动完成验证：${url}`
          : "暂无该源可用页面地址 —— 先播放/嗅探一次后再试"
      }
      onClick={() => onOpen(rule)}
    >
      打开网页手动验证
    </button>
  );
}

export function WebrsCaptchaModal({
  captcha,
  code,
  onCodeChange,
  onSubmit,
  onCancel,
  manualVerifyUrl,
  onOpenManualVerify,
}: {
  captcha: { rule: string; image: string };
  code: string;
  onCodeChange: (v: string) => void;
  onSubmit: () => void;
  onCancel: () => void;
  manualVerifyUrl: string | null;
  onOpenManualVerify: (rule: string) => void;
}) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape" && !e.isComposing) onCancel();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onCancel]);

  return createPortal(
    <div className="ddet-mask">
      <div className="sum-modal webrs-captcha-modal" onClick={(e) => e.stopPropagation()}>
        <div className="sum-modal-h">
          <h3>
            人机验证 <span className="webrs-mgr-count">{captcha.rule}</span>
          </h3>
          <button className="ddet-close sum-modal-x" onClick={onCancel}>
            ×
          </button>
        </div>
        <div className="webrs-captcha-body">
          <div className="webrs-captcha-tip">该来源需要验证，请输入下图中的字符以继续检索。</div>
          <div className="webrs-captcha-imgwrap">
            <img className="webrs-captcha-img" src={captcha.image} alt="验证码" />
          </div>
          <input
            className="webrs-captcha-input"
            value={code}
            autoFocus
            spellCheck={false}
            autoComplete="off"
            placeholder="输入图片中的字符"
            onChange={(e) => onCodeChange(e.target.value)}
            onKeyDown={(e) => e.key === "Enter" && onSubmit()}
          />
          <div className="webrs-captcha-acts">
            <button className="webrs-captcha-cancel" onClick={onCancel}>
              取消
            </button>
            {manualVerifyUrl && (
              <button
                className="webrs-captcha-cancel webrs-captcha-manual"
                onClick={() => onOpenManualVerify(captcha.rule)}
                title="在可见窗口打开该源页面，手动完成网站验证"
              >
                打开网页手动验证
              </button>
            )}
            <button className="webrs-go" disabled={!code.trim()} onClick={onSubmit}>
              验证
            </button>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}
