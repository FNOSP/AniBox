/* Trakt OAuth 设备授权弹窗：申请设备码 → 引导打开激活页输码 → 自动轮询绑定。
   支持折叠填写自定义 Client ID / Secret（新策略下 Secret 可选，默认走内置 Production 应用）。 */
import { useEffect, useRef, useState } from "react";
import { openUrl } from "@tauri-apps/plugin-opener";
import { Check as IcoCheck, Copy as IcoCopy, ExternalLink as IcoExternal, Settings2 as IcoSettings, X as IcoX } from "@/components/icons";
import {
  clearTraktCredentials,
  pollTraktDevice,
  setTraktCredentials,
  startTraktDevice,
  type TraktDeviceCode,
  type TraktStatus,
} from "../../../lib/trakt";

async function openExternal(url: string) {
  try {
    await openUrl(url);
  } catch {
    window.open(url, "_blank", "noopener,noreferrer");
  }
}

export function TraktConnectModal({
  status,
  onConnected,
  onStatusChanged,
  onClose,
}: {
  status: TraktStatus | null;
  onConnected: (next: TraktStatus) => void;
  onStatusChanged: (next: TraktStatus) => void;
  onClose: () => void;
}) {
  const [codeData, setCodeData] = useState<TraktDeviceCode | null>(null);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [copied, setCopied] = useState(false);
  const [remain, setRemain] = useState(0);
  const [customOpen, setCustomOpen] = useState(false);
  const [cid, setCid] = useState(status?.customClientId ?? "");
  const [csec, setCsec] = useState("");
  const [credBusy, setCredBusy] = useState(false);
  const pollTimer = useRef<number | null>(null);
  const intervalRef = useRef(5);

  const stopPoll = () => {
    if (pollTimer.current !== null) {
      window.clearTimeout(pollTimer.current);
      pollTimer.current = null;
    }
  };

  useEffect(() => () => stopPoll(), []);

  // 倒计时
  useEffect(() => {
    if (!codeData || remain <= 0) return;
    const t = window.setInterval(() => setRemain((r) => (r > 0 ? r - 1 : 0)), 1000);
    return () => window.clearInterval(t);
  }, [codeData, remain > 0]);

  const startFlow = async () => {
    stopPoll();
    setBusy(true);
    setErr("");
    try {
      const dc = await startTraktDevice();
      setCodeData(dc);
      setRemain(dc.expires_in || 600);
      intervalRef.current = Math.max(3, dc.interval || 5);
      schedulePoll(dc.device_code);
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  const schedulePoll = (deviceCode: string) => {
    stopPoll();
    pollTimer.current = window.setTimeout(async () => {
      try {
        const res = await pollTraktDevice(deviceCode);
        if (res.status === "ok" && res.session) {
          stopPoll();
          onConnected(res.session);
          onClose();
          return;
        }
        if (res.status === "expired") {
          setErr("授权码已过期，请重新获取");
          setCodeData(null);
          return;
        }
        if (res.status === "denied") {
          setErr("授权请求已被拒绝");
          setCodeData(null);
          return;
        }
        if (res.status === "slow_down") {
          intervalRef.current = Math.min(30, intervalRef.current + 3);
        }
        schedulePoll(deviceCode);
      } catch (e) {
        setErr(String(e));
      }
    }, intervalRef.current * 1000);
  };

  useEffect(() => {
    void startFlow();
  }, []);

  const copyCode = async () => {
    if (!codeData?.user_code) return;
    try {
      await navigator.clipboard.writeText(codeData.user_code);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1800);
    } catch {
      /* ignore */
    }
  };

  const saveCustomCreds = async () => {
    if (!cid.trim()) return;
    setCredBusy(true);
    setErr("");
    try {
      const next = await setTraktCredentials(cid.trim(), csec.trim() || undefined);
      onStatusChanged(next);
      setCustomOpen(false);
      await startFlow();
    } catch (e) {
      setErr(String(e));
    } finally {
      setCredBusy(false);
    }
  };

  const resetBuiltin = async () => {
    setCredBusy(true);
    setErr("");
    try {
      const next = await clearTraktCredentials();
      setCid("");
      setCsec("");
      onStatusChanged(next);
      setCustomOpen(false);
      await startFlow();
    } catch (e) {
      setErr(String(e));
    } finally {
      setCredBusy(false);
    }
  };

  return (
    <div className="dhub-modal-mask" onClick={(e) => e.target === e.currentTarget && onClose()}>
      <div className="dhub-modal" role="dialog" aria-modal="true" aria-label="连接 Trakt 账号">
        <div className="dhub-modal-hd">
          <h3>连接 Trakt</h3>
          <button type="button" className="dhub-icon-btn" onClick={onClose} aria-label="关闭">
            <IcoX size={16} strokeWidth={2} />
          </button>
        </div>

        <div className="dhub-modal-body">
          {err && <div className="set-warn cv2-warn">{err}</div>}

          {busy && !codeData ? (
            <div className="dhub-trakt-loading">正在生成授权码…</div>
          ) : codeData ? (
            <div className="dhub-trakt-flow">
              <div className="dhub-trakt-codebox">
                <span className="dhub-trakt-code">{codeData.user_code}</span>
                <button type="button" className="dhub-btn-ghost" onClick={() => void copyCode()}>
                  {copied ? <IcoCheck size={14} /> : <IcoCopy size={14} />}
                  {copied ? "已复制" : "复制"}
                </button>
              </div>
              <div className="dhub-trakt-actions">
                <button
                  type="button"
                  className="pl-solid pl-h-sm"
                  onClick={() => void openExternal(codeData.verification_url || "https://trakt.tv/activate")}
                >
                  <IcoExternal size={14} />
                  打开授权页面
                </button>
                <span className="dhub-trakt-timer">
                  剩余 {Math.floor(remain / 60)}:{String(remain % 60).padStart(2, "0")}
                </span>
              </div>
            </div>
          ) : (
            <div className="dhub-trakt-actions">
              <button type="button" className="pl-solid pl-h-sm" onClick={() => void startFlow()}>
                重新获取授权码
              </button>
            </div>
          )}

          <div className="dhub-trakt-adv">
            <button
              type="button"
              className="cmlink dhub-trakt-advbtn"
              onClick={() => setCustomOpen((v) => !v)}
            >
              <IcoSettings size={13} />
              {status?.clientSource === "custom" ? "自定义应用凭证（已启用）" : "使用自定义应用凭证"}
            </button>
            {customOpen && (
              <div className="dhub-trakt-cred">
                <input
                  className="cv2-input"
                  placeholder="Trakt Client ID（必填）"
                  value={cid}
                  onChange={(e) => setCid(e.target.value)}
                />
                <input
                  className="cv2-input"
                  type="password"
                  placeholder="Client Secret（可选，新应用无需填写）"
                  value={csec}
                  onChange={(e) => setCsec(e.target.value)}
                />
                <div className="dhub-trakt-cred-btns">
                  <button
                    type="button"
                    className="pl-solid pl-h-sm"
                    disabled={credBusy || !cid.trim()}
                    onClick={() => void saveCustomCreds()}
                  >
                    保存并重连
                  </button>
                  {status?.clientSource === "custom" && (
                    <button
                      type="button"
                      className="dhub-btn-ghost"
                      disabled={credBusy}
                      onClick={() => void resetBuiltin()}
                    >
                      恢复内置应用
                    </button>
                  )}
                </div>
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
