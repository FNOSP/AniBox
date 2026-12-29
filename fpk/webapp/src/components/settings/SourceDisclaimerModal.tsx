// components/settings/SourceDisclaimerModal.tsx —— FPK 全部第三方在线源开启前的逐项合规与版权免责确认闸门。
// 职责：所有在线源引擎（弹幕/直播/短剧/影视在线源/音乐）及单个子源默认全部关闭；
// 每次从关闭切换为开启时，均要求用户阅读免责与版权边界条款并手动勾选确认后才执行开启。
import { useCallback, useEffect, useState } from "react";
import { createPortal } from "react-dom";
import { ShieldAlert as IcoWarn, X as IcoClose } from "@/components/icons";
import { DUR } from "../../lib/motion";

export interface SourceConfirmRequest {
  /** 即将开启的具体在线源或引擎名称（如「音乐源引擎」「直播源引擎」「某某采集源」）。 */
  sourceName: string;
  /** 可选补充说明，例如所属引擎或来源类型。 */
  detail?: string;
  /** 用户阅读并勾选确认后执行的真实开启回调。 */
  onConfirm: () => void | Promise<void>;
}

export function SourceDisclaimerModal({
  request,
  onCancel,
}: {
  request: SourceConfirmRequest | null;
  onCancel: () => void;
}) {
  const [checked, setChecked] = useState(false);
  const [closing, setClosing] = useState(false);

  useEffect(() => {
    if (request) {
      setChecked(false);
      setClosing(false);
    }
  }, [request]);

  const closeWithAnim = useCallback(
    (after: () => void) => {
      if (closing) return;
      setClosing(true);
      window.setTimeout(() => {
        setClosing(false);
        after();
      }, DUR.tap);
    },
    [closing],
  );

  useEffect(() => {
    if (!request) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") closeWithAnim(onCancel);
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [request, closeWithAnim, onCancel]);

  if (!request) return null;

  return createPortal(
    <div
      className={`ddet-mask dsc-src-mask${closing ? " dsc-mask-closing" : ""}`}
      onClick={() => closeWithAnim(onCancel)}
    >
      <div className="ddet dsc-modal dsc-src-modal" onClick={(e) => e.stopPropagation()}>
        <button
          type="button"
          className="ddet-close"
          title="关闭"
          aria-label="关闭"
          onClick={() => closeWithAnim(onCancel)}
        >
          <IcoClose size={15} strokeWidth={1.8} />
        </button>

        <header className="ddet-hd">
          <div className="dsc-warn-head">
            <span className="dsc-warn-ico" aria-hidden="true">
              <IcoWarn size={18} strokeWidth={2} />
            </span>
            <div className="ddet-hdm">
              <h2>开启第三方在线源合规提醒</h2>
              <p className="dsc-sub">即将手动开启：{request.sourceName}</p>
            </div>
          </div>
        </header>

        <div className="ddet-body dsc-body">
          {request.detail && <div className="dsc-target-note">{request.detail}</div>}
          <ol className="dsc-clause-list">
            <li>
              <strong>不收集、不存储、不分发：</strong>
              AniBox 仅为本地媒体库管理工具，软件本身不收集、不存储、不托管、不分发任何第三方影视、直播、短剧、弹幕或音乐内容。
            </li>
            <li>
              <strong>第三方来源独立担责：</strong>
              您即将开启的「{request.sourceName}」所接入的外部接口、抓取规则或社区脚本均源自第三方站点，其版权归属、合法性、可用性及隐私风险均与本软件作者及贡献者无关。
            </li>
            <li>
              <strong>避免版权侵权与商业传播：</strong>
              请仅用于个人学习、技术研究或访问您已获得合法授权的资源，严禁用于侵犯著作权、非法转播或任何商业传播行为。
            </li>
            <li>
              <strong>默认关闭与手动确认：</strong>
              为避免侵权风险，本软件全部在线源默认保持关闭。本次开启系您知情后的独立手动操作，由此引发的一切版权与法律责任均由您本人自行承担，您可随时关闭停用。
            </li>
          </ol>

          <label className="dsc-check-row">
            <input
              type="checkbox"
              checked={checked}
              onChange={(e) => setChecked(e.target.checked)}
            />
            <span>
              我已完整阅读并知晓上述免责条款，确认 AniBox 不收集、不分发任何第三方内容，并自愿承担手动开启「
              {request.sourceName}」产生的全部版权与合规责任
            </span>
          </label>
        </div>

        <div className="dsc-acts">
          <button
            type="button"
            className="dsc-btn ghost"
            onClick={() => closeWithAnim(onCancel)}
          >
            暂不开启
          </button>
          <button
            type="button"
            className="dsc-btn primary"
            disabled={!checked}
            onClick={() => {
              if (!checked) return;
              const fn = request.onConfirm;
              closeWithAnim(() => {
                onCancel();
                void fn();
              });
            }}
          >
            确认并开启
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}

/**
 * 统一逐项开启确认 Hook：任意设置分区调用 `askConfirmEnable(...)` 即可弹出合规条款确认窗。
 */
export function useSourceEnableConfirm() {
  const [pending, setPending] = useState<SourceConfirmRequest | null>(null);

  const askConfirmEnable = useCallback(
    (sourceName: string, onConfirm: () => void | Promise<void>, detail?: string) => {
      setPending({ sourceName, detail, onConfirm });
    },
    [],
  );

  const clearPending = useCallback(() => setPending(null), []);

  const modal = <SourceDisclaimerModal request={pending} onCancel={clearPending} />;
  return { askConfirmEnable, modal };
}
