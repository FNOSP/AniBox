import { useCallback, useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { openUrl } from "@tauri-apps/plugin-opener";
import { Check, Copy, ExternalLink, Heart, Maximize2, X, Zap } from "lucide-react";
import wechatRewardQr from "../../assets/wechat-reward-qr.jpg";
import {
  AFDIAN_ACTION_LABEL,
  AFDIAN_HOST_DISPLAY,
  AFDIAN_TITLE,
  AFDIAN_URL,
  SPONSOR_CLOSE_MS,
  SPONSOR_LIST,
  SPONSOR_LIST_TITLE,
  SPONSOR_TITLE,
  WECHAT_HINT,
  WECHAT_TITLE,
} from "./sponsorConfig";

/** 桌面端外链统一走 Tauri opener 插件，浏览器调试态降级 window.open */
async function openSponsorExternal(url: string): Promise<void> {
  try {
    await openUrl(url);
  } catch {
    window.open(url, "_blank", "noopener,noreferrer");
  }
}

/** 写入剪贴板（优先 Clipboard API，降级 execCommand） */
async function copyText(text: string): Promise<boolean> {
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text);
      return true;
    }
  } catch {
    /* 降级执行 */
  }
  try {
    const ta = document.createElement("textarea");
    ta.value = text;
    ta.setAttribute("readonly", "");
    ta.style.position = "fixed";
    ta.style.opacity = "0";
    document.body.appendChild(ta);
    ta.select();
    const ok = document.execCommand("copy");
    document.body.removeChild(ta);
    return ok;
  } catch {
    return false;
  }
}

/** 微信会话气泡极简图标 */
function WechatGlyph() {
  return (
    <svg width="15" height="15" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
      <path d="M9.5 4C5.36 4 2 6.84 2 10.35c0 2.02 1.11 3.82 2.84 4.98l-.72 2.18 2.52-1.26c.9.26 1.86.4 2.86.4.34 0 .67-.02 1-.05-.21-.59-.33-1.22-.33-1.88 0-3.36 3.1-6.08 6.93-6.08.34 0 .68.02 1.01.07C17.27 5.99 13.73 4 9.5 4zm-2.65 5.3a1.05 1.05 0 1 1 0-2.1 1.05 1.05 0 0 1 0 2.1zm5.3 0a1.05 1.05 0 1 1 0-2.1 1.05 1.05 0 0 1 0 2.1z" />
      <path d="M17.1 9.7c-3.26 0-5.9 2.24-5.9 5s2.64 5 5.9 5c.79 0 1.54-.13 2.23-.37l1.97.99-.56-1.71C22.1 17.68 23 16.28 23 14.7c0-2.76-2.64-5-5.9-5zm-2 4.15a.9.9 0 1 1 0-1.8.9.9 0 0 1 0 1.8zm4 0a.9.9 0 1 1 0-1.8.9.9 0 0 1 0 1.8z" />
    </svg>
  );
}

export function SponsorModal({ onClose }: { onClose: () => void }) {
  const [closing, setClosing] = useState(false);
  const [copied, setCopied] = useState(false);
  const [qrZoom, setQrZoom] = useState(false);
  const closeTimerRef = useRef<number | null>(null);
  const copyTimerRef = useRef<number | null>(null);

  const requestClose = useCallback(() => {
    if (closing) return;
    setQrZoom(false);
    setClosing(true);
    closeTimerRef.current = window.setTimeout(() => {
      onClose();
    }, SPONSOR_CLOSE_MS);
  }, [closing, onClose]);

  useEffect(() => {
    return () => {
      if (closeTimerRef.current != null) window.clearTimeout(closeTimerRef.current);
      if (copyTimerRef.current != null) window.clearTimeout(copyTimerRef.current);
    };
  }, []);

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key !== "Escape") return;
      e.preventDefault();
      if (qrZoom) {
        setQrZoom(false);
      } else {
        requestClose();
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [qrZoom, requestClose]);

  const handleCopyAfdian = async () => {
    const ok = await copyText(AFDIAN_URL);
    if (!ok) return;
    setCopied(true);
    if (copyTimerRef.current != null) window.clearTimeout(copyTimerRef.current);
    copyTimerRef.current = window.setTimeout(() => setCopied(false), 1800);
  };

  return createPortal(
    <div
      className={`spn-mask${closing ? " is-closing" : ""}`}
      role="dialog"
      aria-modal="true"
      aria-labelledby="spn-modal-title"
      onClick={requestClose}
    >
      <div
        className={`spn-modal${closing ? " is-closing" : ""}`}
        onClick={(e) => e.stopPropagation()}
      >
        <header className="spn-hd">
          <div className="spn-hd-brand">
            <img className="spn-hd-logo" src="/anibox-logo.png" alt="AniBox" />
            <h2 id="spn-modal-title" className="spn-title">
              {SPONSOR_TITLE}
            </h2>
          </div>
          <button
            type="button"
            className="spn-close"
            title="关闭（Esc）"
            aria-label="关闭"
            onClick={requestClose}
          >
            <X size={16} strokeWidth={1.9} />
          </button>
        </header>

        <div className="spn-grid">
          {/* 微信赞赏码 */}
          <section className="spn-card spn-card-wechat" aria-label={WECHAT_TITLE}>
            <div className="spn-card-hd">
              <span className="spn-badge spn-badge-wechat">
                <WechatGlyph />
              </span>
              <span className="spn-card-name">{WECHAT_TITLE}</span>
            </div>

            <button
              type="button"
              className="spn-qr-btn"
              title="点击放大赞赏码"
              aria-label="放大查看微信赞赏码"
              onClick={() => setQrZoom(true)}
            >
              <img className="spn-qr-img" src={wechatRewardQr} alt="彩奈的微信赞赏码" />
              <span className="spn-qr-zoom-ico" aria-hidden="true">
                <Maximize2 size={13} strokeWidth={2} />
              </span>
            </button>

            <div className="spn-card-foot">{WECHAT_HINT}</div>
          </section>

          {/* 爱发电入口 */}
          <section className="spn-card spn-card-afdian" aria-label={AFDIAN_TITLE}>
            <div className="spn-card-hd">
              <span className="spn-badge spn-badge-afdian">
                <Zap size={14} strokeWidth={2.2} fill="currentColor" />
              </span>
              <span className="spn-card-name">{AFDIAN_TITLE}</span>
            </div>

            <div className="spn-afdian-stage">
              <div className="spn-afdian-emblem" aria-hidden="true">
                <Zap size={28} strokeWidth={2} fill="currentColor" />
              </div>
              <div className="spn-afdian-host">{AFDIAN_HOST_DISPLAY}</div>
            </div>

            <div className="spn-afdian-actions">
              <button
                type="button"
                className="spn-btn spn-btn-primary"
                onClick={() => void openSponsorExternal(AFDIAN_URL)}
              >
                <span>{AFDIAN_ACTION_LABEL}</span>
                <ExternalLink size={14} strokeWidth={2} />
              </button>
              <button
                type="button"
                className={`spn-btn spn-btn-secondary${copied ? " is-copied" : ""}`}
                onClick={() => void handleCopyAfdian()}
              >
                {copied ? <Check size={14} strokeWidth={2.2} /> : <Copy size={14} strokeWidth={1.9} />}
                <span>{copied ? "已复制链接" : "复制链接"}</span>
              </button>
            </div>
          </section>
        </div>

        {/* 赞赏列表 */}
        {SPONSOR_LIST.length > 0 && (
          <section className="spn-list-card" aria-label={SPONSOR_LIST_TITLE}>
            <div className="spn-list-hd">
              <div className="spn-list-title-wrap">
                <span className="spn-badge spn-badge-list" aria-hidden="true">
                  <Heart size={13} strokeWidth={2.2} fill="currentColor" />
                </span>
                <span className="spn-card-name">{SPONSOR_LIST_TITLE}</span>
              </div>
              <span className="spn-list-count">{SPONSOR_LIST.length}</span>
            </div>
            <ul className="spn-list-chips">
              {SPONSOR_LIST.map((item) => {
                const initial = Array.from(item.name.trim())[0]?.toUpperCase() ?? "★";
                return (
                  <li key={item.name} className="spn-supporter">
                    <span className="spn-supporter-avatar" aria-hidden="true">
                      {initial}
                    </span>
                    <span className="spn-supporter-name">{item.name}</span>
                  </li>
                );
              })}
            </ul>
          </section>
        )}
      </div>

      {/* 微信赞赏码点击放大层 */}
      {qrZoom && (
        <div
          className="spn-zoom-mask"
          role="dialog"
          aria-modal="true"
          aria-label="放大查看微信赞赏码"
          onClick={(e) => {
            e.stopPropagation();
            setQrZoom(false);
          }}
        >
          <div className="spn-zoom-frame" onClick={(e) => e.stopPropagation()}>
            <img className="spn-zoom-img" src={wechatRewardQr} alt="彩奈的微信赞赏码" />
            <button
              type="button"
              className="spn-zoom-close"
              title="收起（Esc）"
              aria-label="收起放大"
              onClick={() => setQrZoom(false)}
            >
              <X size={16} strokeWidth={2} />
            </button>
          </div>
        </div>
      )}
    </div>,
    document.body,
  );
}
