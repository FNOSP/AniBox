import { useCallback, useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import type { BiliQr, BiliQrPhase, BiliQrPoll, BiliStatus } from "./danmuTypes";

export function DanmuBiliSection() {
  const mountedRef = useRef(true);
  const [bili, setBili] = useState<BiliStatus | null>(null);
  const [biliCookie, setBiliCookie] = useState("");
  const [biliBusy, setBiliBusy] = useState(false);
  const [biliNote, setBiliNote] = useState("");
  const [biliQr, setBiliQr] = useState<BiliQr | null>(null);
  const [biliQrPhase, setBiliQrPhase] = useState<BiliQrPhase>("idle");
  const [biliQrNote, setBiliQrNote] = useState("");
  const qrTimer = useRef<number | null>(null);
  const qrSeq = useRef(0);

  const stopQrPoll = useCallback(() => {
    if (qrTimer.current !== null) {
      window.clearTimeout(qrTimer.current);
      qrTimer.current = null;
    }
  }, []);

  const refreshBili = useCallback(async () => {
    setBiliBusy(true);
    setBiliNote("");
    try {
      const s = await invoke<BiliStatus>("bili_account_status");
      if (mountedRef.current) setBili(s);
    } catch (e) {
      if (mountedRef.current) setBiliNote(String(e));
    } finally {
      if (mountedRef.current) setBiliBusy(false);
    }
  }, []);

  useEffect(() => {
    mountedRef.current = true;
    void refreshBili();
    return () => {
      mountedRef.current = false;
      qrSeq.current += 1;
      stopQrPoll();
    };
  }, [refreshBili, stopQrPoll]);

  const saveBili = async () => {
    const c = biliCookie.trim();
    if (!c) {
      setBiliNote("请先粘贴 Cookie");
      return;
    }
    setBiliBusy(true);
    setBiliNote("");
    try {
      const s = await invoke<BiliStatus>("bili_set_cookie", { cookie: c });
      if (!mountedRef.current) return;
      setBili(s);
      setBiliCookie("");
      setBiliNote(
        s.loggedIn
          ? `已登录${s.uname ? `：${s.uname}` : ""}`
          : `Cookie 已保存，但校验未通过：${s.reason || s.status}`,
      );
    } catch (e) {
      if (mountedRef.current) setBiliNote(String(e));
    } finally {
      if (mountedRef.current) setBiliBusy(false);
    }
  };

  const clearBili = async () => {
    setBiliBusy(true);
    setBiliNote("");
    try {
      const s = await invoke<BiliStatus>("bili_clear_cookie");
      if (!mountedRef.current) return;
      setBili(s);
      setBiliNote("已清除 B 站 Cookie（退出登录）");
    } catch (e) {
      if (mountedRef.current) setBiliNote(String(e));
    } finally {
      if (mountedRef.current) setBiliBusy(false);
    }
  };

  const cancelQrLogin = () => {
    qrSeq.current += 1;
    stopQrPoll();
    setBiliQr(null);
    setBiliQrPhase("idle");
    setBiliQrNote("");
  };

  /** [bili-qr] 串行轮询：上一次请求结束后再隔 2s 发起下一次，避免弱网时与 setInterval 叠加并发。 */
  const scheduleNextQrPoll = (qrcodeKey: string, seq: number) => {
    stopQrPoll();
    if (seq !== qrSeq.current || !mountedRef.current) return;
    qrTimer.current = window.setTimeout(() => {
      qrTimer.current = null;
      void pollQr(qrcodeKey, seq);
    }, 2000);
  };

  const pollQr = async (qrcodeKey: string, seq: number) => {
    if (seq !== qrSeq.current || !mountedRef.current) return;
    let shouldContinue = true;
    try {
      const p = await invoke<BiliQrPoll>("bili_qr_poll", { qrcodeKey });
      if (seq !== qrSeq.current || !mountedRef.current) return;
      if (p.ok && p.code === 0) {
        shouldContinue = false;
        stopQrPoll();
        setBiliQrPhase("success");
        setBiliQrNote(
          p.cookieSaved === false ? p.message : `登录成功${p.uname ? `：${p.uname}` : ""}`,
        );
        setBiliQr(null);
        await refreshBili();
      } else if (p.code === 86090) {
        setBiliQrPhase("scanned");
        setBiliQrNote("已扫码，请在手机上确认登录");
      } else if (p.code === 86038) {
        shouldContinue = false;
        stopQrPoll();
        setBiliQrPhase("expired");
        setBiliQrNote("二维码已过期，请刷新");
      } else if (p.code === 86101) {
        setBiliQrPhase("waiting");
        setBiliQrNote("等待扫码…");
      } else {
        setBiliQrNote(p.message || "登录状态异常");
      }
    } catch (e) {
      if (seq === qrSeq.current && mountedRef.current) setBiliQrNote(String(e));
    }
    if (shouldContinue && seq === qrSeq.current && mountedRef.current) {
      scheduleNextQrPoll(qrcodeKey, seq);
    }
  };

  const startQrLogin = async () => {
    stopQrPoll();
    const seq = ++qrSeq.current;
    setBiliQr(null);
    setBiliQrPhase("loading");
    setBiliQrNote("正在获取二维码…");
    try {
      const r = await invoke<BiliQr>("bili_qr_generate");
      if (seq !== qrSeq.current || !mountedRef.current) return;
      setBiliQr(r);
      setBiliQrPhase("waiting");
      setBiliQrNote("请使用 B 站手机客户端扫码");
      scheduleNextQrPoll(r.qrcodeKey, seq);
    } catch (e) {
      if (seq === qrSeq.current && mountedRef.current) {
        setBiliQrPhase("error");
        setBiliQrNote(String(e));
      }
    }
  };

  return (
    <>
      <div className="set-sec">B 站弹幕</div>
      <div className="set-row">
        <span className="set-k">B 站账号</span>
        <span className="set-v">
          {bili === null
            ? "检测中…"
            : bili.loggedIn
              ? `已登录${bili.uname ? `（${bili.uname}）` : ""}`
              : bili.cookiePresent
                ? `未登录（Cookie ${bili.status === "expired" ? "已过期" : "无效"}）`
                : "未登录"}
        </span>
      </div>
      <div className="set-row set-row-col">
        <span className="set-k">Cookie / SESSDATA</span>
        <textarea
          className="set-ta"
          rows={2}
          placeholder="粘贴完整 Cookie（含 SESSDATA=…），或只粘贴 SESSDATA 的值"
          value={biliCookie}
          disabled={biliBusy}
          onChange={(e) => setBiliCookie(e.target.value)}
        />
        <div className="set-actions">
          <button
            className="set-btn"
            disabled={biliBusy || !biliCookie.trim()}
            onClick={() => void saveBili()}
          >
            {biliBusy ? "处理中…" : "保存并验证"}
          </button>
          <button className="set-btn" disabled={biliBusy} onClick={() => void refreshBili()}>
            刷新状态
          </button>
          <button
            className="set-btn primary"
            disabled={biliQrPhase === "loading"}
            onClick={() => void startQrLogin()}
          >
            {biliQrPhase === "loading" ? "获取二维码…" : "扫码登录"}
          </button>
          {bili?.cookiePresent && (
            <button className="set-btn danger" disabled={biliBusy} onClick={() => void clearBili()}>
              退出登录
            </button>
          )}
          {biliNote && <span className="set-note">{biliNote}</span>}
        </div>
        {biliQrPhase !== "idle" && (
          <div className="set-qr">
            {(biliQrPhase === "waiting" || biliQrPhase === "scanned") && biliQr ? (
              <>
                <img className="set-qr-img" src={biliQr.image} alt="B 站登录二维码" />
                <div className={`set-qr-tip${biliQrPhase === "scanned" ? " ok" : ""}`}>
                  {biliQrNote}
                </div>
                <button className="set-btn" onClick={cancelQrLogin}>
                  取消
                </button>
              </>
            ) : biliQrPhase === "expired" || biliQrPhase === "error" ? (
              <>
                <div className="set-qr-tip err">{biliQrNote}</div>
                <div className="set-qr-actions">
                  <button className="set-btn primary" onClick={() => void startQrLogin()}>
                    刷新二维码
                  </button>
                  <button className="set-btn" onClick={cancelQrLogin}>
                    关闭
                  </button>
                </div>
              </>
            ) : biliQrPhase === "success" ? (
              <>
                <div className="set-qr-tip ok">{biliQrNote}</div>
                <button className="set-btn" onClick={cancelQrLogin}>
                  完成
                </button>
              </>
            ) : (
              <div className="set-qr-tip">{biliQrNote}</div>
            )}
          </div>
        )}
        <div className="set-desc">
          登录态可绕过 B 站匿名风控、提升弹幕获取成功率。浏览器登录 bilibili.com 后，
          在开发者工具 → Application → Cookies 复制 SESSDATA（或整段 Cookie）。
          Cookie 仅保存在本机 mpv 脚本目录（bili_cookie.txt），不会写入日志。
        </div>
      </div>
    </>
  );
}
