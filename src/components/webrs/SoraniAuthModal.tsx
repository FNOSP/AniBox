/* 青空次元（sorani）登录 / 注册弹窗（在线源共用）。
   支持：
     · 登录：账号/邮箱 + 密码 →（按需）滑块拼图验证（scene=login）→ 保存凭据；
     · 注册：动态读取 /auth/register/config（开放状态、allowedEmailDomains、
       requireEmailVerification、requireCaptcha、forceInvite），支持应用内
       发送邮箱验证码（滑块 scene=register）+ 注册提交；
     · 注册完自动登录：注册成功后立即使用刚填写的邮箱与密码发起登录
       （若 login/config 要求滑块，自动进入登录滑块步，滑完即获取并保存凭据）。 */
import "../../styles/19-discover.css";

import { useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { invoke } from "@tauri-apps/api/core";
import { ChevronRight as IcoRight, RotateCw as IcoReload } from "@/components/icons";
import { DUR } from "../../lib/motion";

export type SoraniAuthResult = {
  loggedIn: boolean;
  name: string;
  email: string;
};

type SoraniCaptcha = {
  id: string;
  backgroundImage: string;
  templateImage: string;
  backgroundWidth: number;
  backgroundHeight: number;
  templateWidth: number;
  templateHeight: number;
};

type RegisterConfig = {
  enabled?: boolean;
  requireCaptcha?: boolean;
  requireEmailVerification?: boolean;
  forceInvite?: boolean;
  allowedEmailDomains?: string[];
};

type LoginConfig = {
  requireCaptcha?: boolean;
};

type CaptchaPoint = { x: number; y: number; type: string; t: number };
type CaptchaPurpose = "login" | "send-code" | "register" | "auto-login";

const CAP_WIDTH = 300;
const MAX_POINTS = 4000;
const PWD_RULE = /^(?=.*[A-Za-z])(?=.*\d).{6,128}$/;

function buildTrack(
  captcha: SoraniCaptcha,
  scale: number,
  limit: number,
  points: CaptchaPoint[],
  startTime: number,
): Record<string, unknown> {
  return {
    bgImageWidth: Math.round(CAP_WIDTH),
    bgImageHeight: Math.round(captcha.backgroundHeight * scale),
    templateImageWidth: Math.round(captcha.templateWidth * scale),
    templateImageHeight: Math.round(captcha.templateHeight * scale),
    startTime,
    stopTime: Date.now(),
    trackList: points.map((p) => ({
      x: Math.round(Math.max(0, Math.min(limit, p.x))),
      y: Math.round(p.y),
      type: p.type,
      t: p.t,
    })),
  };
}

function normalizeEmail(raw: string, domain: string, allowed: string[]): string {
  const s = raw.trim();
  if (!s) return "";
  if (s.includes("@") || allowed.length === 0) return s;
  const pick = allowed.includes(domain) ? domain : allowed[0];
  return `${s}@${pick}`;
}

export function notifySoraniAuthChanged() {
  window.dispatchEvent(new Event("anibox:sorani-auth-changed"));
}

export function SoraniAuthModal({
  initialMode = "login",
  onDone,
  onClose,
}: {
  initialMode?: "login" | "register";
  onDone: (acct: SoraniAuthResult) => void;
  onClose: () => void;
}) {
  const [mode, setMode] = useState<"login" | "register">(initialMode);
  const [captchaPurpose, setCaptchaPurpose] = useState<CaptchaPurpose | null>(null);
  const [captcha, setCaptcha] = useState<SoraniCaptcha | null>(null);
  const [offset, setOffset] = useState(0);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [tip, setTip] = useState("");

  // 登录表单
  const [identifier, setIdentifier] = useState("");
  const [password, setPassword] = useState("");

  // 注册表单
  const [regCfg, setRegCfg] = useState<RegisterConfig | null>(null);
  const [loginCfg, setLoginCfg] = useState<LoginConfig | null>(null);
  const [regUsername, setRegUsername] = useState("");
  const [regNickname, setRegNickname] = useState("");
  const [regEmail, setRegEmail] = useState("");
  const [regDomain, setRegDomain] = useState("qq.com");
  const [regCode, setRegCode] = useState("");
  const [regPassword, setRegPassword] = useState("");
  const [regConfirm, setRegConfirm] = useState("");
  const [regInvite, setRegInvite] = useState("");
  const [cooldown, setCooldown] = useState(0);

  // 注册完自动登录用暂存凭证
  const pendingAutoLoginRef = useRef<{ identifier: string; password: string } | null>(null);

  // 拖动状态
  const originRef = useRef<number | null>(null);
  const originYRef = useRef(0);
  const pointsRef = useRef<CaptchaPoint[]>([]);
  const startedRef = useRef(0);

  const [closing, setClosing] = useState(false);
  const run = (fn: () => void) => {
    if (closing) return;
    setClosing(true);
    window.setTimeout(fn, DUR.tap);
  };

  useEffect(() => {
    if (cooldown <= 0) return;
    const t = window.setTimeout(() => setCooldown((c) => Math.max(0, c - 1)), 1000);
    return () => window.clearTimeout(t);
  }, [cooldown]);

  useEffect(() => {
    let alive = true;
    invoke<LoginConfig>("sorani_login_config")
      .then((c) => {
        if (alive) setLoginCfg(c ?? { requireCaptcha: true });
      })
      .catch(() => {
        if (alive) setLoginCfg({ requireCaptcha: true });
      });
    invoke<RegisterConfig>("sorani_register_config")
      .then((c) => {
        if (!alive) return;
        setRegCfg(c ?? {});
        const domains = c?.allowedEmailDomains ?? [];
        if (domains.length > 0 && !domains.includes(regDomain)) {
          setRegDomain(domains[0]);
        }
      })
      .catch(() => {
        if (alive) setRegCfg({ enabled: true, requireCaptcha: true, requireEmailVerification: true });
      });
    return () => {
      alive = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const allowedDomains = regCfg?.allowedEmailDomains ?? [];
  const requireEmailCode = regCfg?.requireEmailVerification !== false;
  const requireRegCaptcha = regCfg?.requireCaptcha !== false;
  const beforeEmailCode = requireRegCaptcha && requireEmailCode;
  const beforeRegister = requireRegCaptcha && !requireEmailCode;
  const forceInvite = !!regCfg?.forceInvite;

  async function loadCaptcha(purpose: CaptchaPurpose) {
    setError("");
    setCaptcha(null);
    setOffset(0);
    originRef.current = null;
    pointsRef.current = [];
    const scene = purpose === "login" || purpose === "auto-login" ? "login" : "register";
    try {
      const c = await invoke<SoraniCaptcha>("sorani_captcha", { scene });
      if (c?.id) setCaptcha(c);
      else setError("验证码获取失败");
    } catch (e) {
      setError(String(e));
    }
  }

  function finishAuth(r: Partial<SoraniAuthResult> | null | undefined, fallbackName: string) {
    const acct: SoraniAuthResult = {
      loggedIn: true,
      name: r?.name || fallbackName || "青空账号",
      email: r?.email || "",
    };
    notifySoraniAuthChanged();
    run(() => onDone(acct));
  }

  async function doLogin(
    id: string,
    pwd: string,
    captchaId?: string,
    track?: Record<string, unknown>,
  ) {
    const r = await invoke<SoraniAuthResult>("sorani_login", {
      identifier: id.trim(),
      password: pwd,
      captchaId,
      track,
    });
    finishAuth(r, id.trim());
  }

  async function startLogin() {
    if (busy) return;
    if (!identifier.trim() || !password) {
      setError("请输入用户名或邮箱和密码");
      return;
    }
    setError("");
    setTip("");
    const needCap = loginCfg ? loginCfg.requireCaptcha !== false : true;
    if (!needCap) {
      setBusy(true);
      try {
        await doLogin(identifier, password);
      } catch (e) {
        setError(String(e));
      } finally {
        setBusy(false);
      }
      return;
    }
    setCaptchaPurpose("login");
    await loadCaptcha("login");
  }

  async function doSendCode(captchaId?: string, track?: Record<string, unknown>) {
    const fullEmail = normalizeEmail(regEmail, regDomain, allowedDomains);
    await invoke("sorani_send_code", {
      email: fullEmail,
      captchaId,
      track,
    });
    setCooldown(60);
    setTip(`验证码已发送至 ${fullEmail}，请查收邮箱`);
    setError("");
    setCaptchaPurpose(null);
    setCaptcha(null);
  }

  async function handleSendCode() {
    if (busy || cooldown > 0) return;
    const fullEmail = normalizeEmail(regEmail, regDomain, allowedDomains);
    if (!fullEmail || !fullEmail.includes("@")) {
      setError("请先输入有效邮箱地址");
      return;
    }
    if (allowedDomains.length > 0) {
      const dom = fullEmail.split("@")[1]?.toLowerCase() ?? "";
      if (!allowedDomains.map((d) => d.toLowerCase()).includes(dom)) {
        setError(`仅支持 ${allowedDomains.join(" / ")} 邮箱`);
        return;
      }
    }
    setError("");
    setTip("");
    if (beforeEmailCode) {
      setCaptchaPurpose("send-code");
      await loadCaptcha("send-code");
      return;
    }
    setBusy(true);
    try {
      await doSendCode();
    } catch (e) {
      setError(String(e));
    } finally {
      setBusy(false);
    }
  }

  async function afterRegisterAutoLogin(email: string, pwd: string) {
    pendingAutoLoginRef.current = { identifier: email, password: pwd };
    setIdentifier(email);
    setPassword(pwd);
    // 重新查一次登录配置，避免缓存过时
    let needCap = true;
    try {
      const lc = await invoke<LoginConfig>("sorani_login_config");
      needCap = lc?.requireCaptcha !== false;
      setLoginCfg(lc ?? { requireCaptcha: needCap });
    } catch {
      needCap = loginCfg ? loginCfg.requireCaptcha !== false : true;
    }
    if (!needCap) {
      await doLogin(email, pwd);
      return;
    }
    setTip("注册成功，拖动滑块完成自动登录");
    setError("");
    setCaptchaPurpose("auto-login");
    await loadCaptcha("auto-login");
  }

  async function doRegister(captchaId?: string, track?: Record<string, unknown>) {
    const fullEmail = normalizeEmail(regEmail, regDomain, allowedDomains);
    await invoke("sorani_register", {
      username: regUsername.trim(),
      nickname: regNickname.trim() || undefined,
      email: fullEmail,
      password: regPassword,
      confirmPassword: regConfirm,
      emailVerificationCode: requireEmailCode ? regCode.trim() : undefined,
      invitationCode: regInvite.trim() || undefined,
      captchaId,
      track,
    });
    await afterRegisterAutoLogin(fullEmail, regPassword);
  }

  async function startRegister() {
    if (busy) return;
    if (regCfg?.enabled === false) {
      setError("青空次元当前已关闭注册");
      return;
    }
    const u = regUsername.trim();
    const nick = regNickname.trim();
    const fullEmail = normalizeEmail(regEmail, regDomain, allowedDomains);
    if (!u || !fullEmail || !regPassword || !regConfirm) {
      setError("请完整填写用户名、邮箱、密码与确认密码");
      return;
    }
    if (nick && (nick.length < 2 || nick.length > 15)) {
      setError("昵称长度需在 2–15 个字符之间");
      return;
    }
    if (allowedDomains.length > 0) {
      const dom = fullEmail.split("@")[1]?.toLowerCase() ?? "";
      if (!allowedDomains.map((d) => d.toLowerCase()).includes(dom)) {
        setError(`仅支持 ${allowedDomains.join(" / ")} 邮箱`);
        return;
      }
    }
    if (!PWD_RULE.test(regPassword)) {
      setError("密码至少 6 位，且需同时包含字母和数字");
      return;
    }
    if (regPassword !== regConfirm) {
      setError("两次输入的密码不一致");
      return;
    }
    if (requireEmailCode && !regCode.trim()) {
      setError("请输入邮箱验证码");
      return;
    }
    if (forceInvite && !regInvite.trim()) {
      setError("请输入邀请码");
      return;
    }
    setError("");
    setTip("");
    if (beforeRegister) {
      setCaptchaPurpose("register");
      await loadCaptcha("register");
      return;
    }
    setBusy(true);
    try {
      await doRegister();
    } catch (e) {
      setError(String(e));
    } finally {
      setBusy(false);
    }
  }

  async function submitTrack(
    purpose: CaptchaPurpose,
    captcha0: SoraniCaptcha,
    scale: number,
    limit: number,
    points: CaptchaPoint[],
    startTime: number,
  ) {
    setBusy(true);
    setError("");
    try {
      const track = buildTrack(captcha0, scale, limit, points, startTime);
      if (purpose === "login") {
        await doLogin(identifier, password, captcha0.id, track);
      } else if (purpose === "auto-login") {
        const creds = pendingAutoLoginRef.current ?? { identifier, password };
        await doLogin(creds.identifier, creds.password, captcha0.id, track);
      } else if (purpose === "send-code") {
        await doSendCode(captcha0.id, track);
      } else if (purpose === "register") {
        await doRegister(captcha0.id, track);
      }
    } catch (e) {
      const msg = String(e);
      setError(msg);
      if (msg.includes("安全验证")) {
        await loadCaptcha(purpose);
      } else if (purpose === "auto-login") {
        // 注册已经成功，登录报错时切回登录页并保留刚注册的邮箱和密码
        setMode("login");
        setCaptchaPurpose(null);
        setCaptcha(null);
      } else {
        setCaptchaPurpose(null);
        setCaptcha(null);
      }
    } finally {
      setBusy(false);
    }
  }

  // 滑块拖动
  function down(e: React.PointerEvent<HTMLDivElement>) {
    if (busy || originRef.current !== null) return;
    e.currentTarget.setPointerCapture(e.pointerId);
    originRef.current = e.clientX;
    originYRef.current = e.clientY;
    startedRef.current = Date.now();
    pointsRef.current = [{ x: 0, y: 0, type: "down", t: 0 }];
  }

  function move(e: React.PointerEvent<HTMLDivElement>, limit: number) {
    const origin = originRef.current;
    if (origin === null || busy) return;
    const x = Math.max(0, Math.min(limit, e.clientX - origin));
    setOffset(x);
    const pts = pointsRef.current;
    if (pts.length < MAX_POINTS) {
      pts.push({
        x,
        y: Math.round(e.clientY - originYRef.current),
        type: "move",
        t: Date.now() - startedRef.current,
      });
    }
  }

  function up(
    e: React.PointerEvent<HTMLDivElement>,
    purpose: CaptchaPurpose,
    captcha0: SoraniCaptcha,
    scale: number,
    limit: number,
  ) {
    const origin = originRef.current;
    if (origin === null || busy) return;
    const x = Math.max(0, Math.min(limit, e.clientX - origin));
    pointsRef.current.push({ x, y: 0, type: "up", t: Date.now() - startedRef.current });
    originRef.current = null;
    setOffset(x);
    const pts = pointsRef.current;
    if (x < 2 || pts.length < 2) {
      setOffset(0);
      pointsRef.current = [];
      return;
    }
    void submitTrack(purpose, captcha0, scale, limit, pts, startedRef.current);
  }

  const verifying = captchaPurpose !== null;
  const scale = captcha ? CAP_WIDTH / captcha.backgroundWidth : 1;
  const tplW = captcha ? captcha.templateWidth * scale : 0;
  const tplH = captcha ? captcha.templateHeight * scale : 0;
  const limit = CAP_WIDTH - tplW;

  const heading = verifying
    ? captchaPurpose === "auto-login"
      ? "完成验证自动登录"
      : "安全验证"
    : mode === "login"
      ? "登录青空"
      : "注册青空";

  return createPortal(
    <div className={`ddet-mask${closing ? " dsc-mask-closing" : ""}`}>
      <div className="ddet dsc-modal" onClick={(e) => e.stopPropagation()}>
        <header className="ddet-hd">
          <div className="ddet-hdm">
            <h2>{heading}</h2>
          </div>
          {!verifying && (
            <div className="sor-tabs">
              <button
                type="button"
                className={`sor-tab${mode === "login" ? " on" : ""}`}
                onClick={() => {
                  setMode("login");
                  setError("");
                  setTip("");
                }}
              >
                登录
              </button>
              <button
                type="button"
                className={`sor-tab${mode === "register" ? " on" : ""}`}
                onClick={() => {
                  setMode("register");
                  setError("");
                  setTip("");
                }}
              >
                注册
              </button>
            </div>
          )}
        </header>

        <div className="dsc-body sor-login">
          {verifying && captchaPurpose ? (
            <>
              <div className="sor-cap-tip">
                {tip || "拖动下方滑块，让拼图块与缺口重合"}
              </div>
              {captcha && (
                <div
                  className="sor-cap-img"
                  style={{ width: CAP_WIDTH, height: captcha.backgroundHeight * scale }}
                >
                  <img src={captcha.backgroundImage} alt="" draggable={false} />
                  <img
                    src={captcha.templateImage}
                    alt=""
                    draggable={false}
                    style={{ left: offset, width: tplW, height: tplH }}
                  />
                  {busy && <div className="sor-cap-busy" />}
                </div>
              )}
              {captcha && (
                <div className="sor-slider" style={{ width: CAP_WIDTH }}>
                  <div className="sor-slider-fill" style={{ width: offset + tplW }} />
                  <div
                    className="sor-slider-handle"
                    style={{ left: offset, width: tplW }}
                    onPointerDown={down}
                    onPointerMove={(e) => move(e, limit)}
                    onPointerUp={(e) => up(e, captchaPurpose, captcha, scale, limit)}
                  >
                    <IcoRight size={16} strokeWidth={2.4} />
                  </div>
                </div>
              )}
              {!captcha && !error && <div className="sor-cap-loading">加载验证码…</div>}
              {error && <div className="sor-error">{error}</div>}
            </>
          ) : mode === "login" ? (
            <>
              <input
                className="sor-input"
                placeholder="用户名或邮箱"
                maxLength={128}
                autoFocus
                value={identifier}
                onChange={(e) => setIdentifier(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === "Enter") void startLogin();
                }}
              />
              <input
                className="sor-input"
                placeholder="密码"
                type="password"
                maxLength={128}
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === "Enter") void startLogin();
                }}
              />
              {tip && <div className="sor-tip">{tip}</div>}
              {error && <div className="sor-error">{error}</div>}
            </>
          ) : (
            <>
              <input
                className="sor-input"
                placeholder="用户名"
                maxLength={64}
                autoFocus
                value={regUsername}
                onChange={(e) => setRegUsername(e.target.value)}
              />
              <input
                className="sor-input"
                placeholder="昵称（可选，2–15 字符）"
                maxLength={15}
                value={regNickname}
                onChange={(e) => setRegNickname(e.target.value)}
              />
              <div className="sor-email-row">
                <input
                  className="sor-input"
                  placeholder={allowedDomains.length > 0 ? "邮箱前缀或完整邮箱" : "邮箱地址"}
                  maxLength={128}
                  value={regEmail}
                  onChange={(e) => setRegEmail(e.target.value)}
                />
                {allowedDomains.length > 0 && !regEmail.includes("@") && (
                  <select
                    className="sor-input sor-domain"
                    value={regDomain}
                    onChange={(e) => setRegDomain(e.target.value)}
                  >
                    {allowedDomains.map((d) => (
                      <option key={d} value={d}>
                        @{d}
                      </option>
                    ))}
                  </select>
                )}
              </div>
              {requireEmailCode && (
                <div className="sor-code-row">
                  <input
                    className="sor-input"
                    placeholder="邮箱验证码"
                    maxLength={16}
                    value={regCode}
                    onChange={(e) => setRegCode(e.target.value)}
                  />
                  <button
                    type="button"
                    className="dsc-btn ghost sor-send-btn"
                    disabled={busy || cooldown > 0}
                    onClick={() => void handleSendCode()}
                  >
                    {cooldown > 0 ? `${cooldown}s` : "发送验证码"}
                  </button>
                </div>
              )}
              <input
                className="sor-input"
                placeholder="密码（至少 6 位，含字母与数字）"
                type="password"
                maxLength={128}
                value={regPassword}
                onChange={(e) => setRegPassword(e.target.value)}
              />
              <input
                className="sor-input"
                placeholder="确认密码"
                type="password"
                maxLength={128}
                value={regConfirm}
                onChange={(e) => setRegConfirm(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === "Enter") void startRegister();
                }}
              />
              <input
                className="sor-input"
                placeholder={forceInvite ? "邀请码（必填）" : "邀请码（可选）"}
                maxLength={64}
                value={regInvite}
                onChange={(e) => setRegInvite(e.target.value)}
              />
              {tip && <div className="sor-tip">{tip}</div>}
              {error && <div className="sor-error">{error}</div>}
            </>
          )}
        </div>

        <div className="dsc-acts">
          <button
            className="dsc-btn ghost"
            disabled={busy}
            onClick={() => {
              if (verifying) {
                if (captchaPurpose === "auto-login") {
                  setMode("login");
                }
                setCaptchaPurpose(null);
                setError("");
                setCaptcha(null);
              } else {
                run(onClose);
              }
            }}
          >
            {verifying ? "返回" : "取消"}
          </button>
          {verifying && captchaPurpose ? (
            <button
              className="dsc-btn ghost"
              disabled={busy}
              onClick={() => void loadCaptcha(captchaPurpose)}
            >
              <IcoReload size={14} strokeWidth={2.2} />
              换一张
            </button>
          ) : mode === "login" ? (
            <button
              className="dsc-btn primary"
              disabled={busy}
              onClick={() => void startLogin()}
            >
              {busy ? "登录中…" : loginCfg?.requireCaptcha === false ? "登录" : "下一步"}
            </button>
          ) : (
            <button
              className="dsc-btn primary"
              disabled={busy || regCfg?.enabled === false}
              onClick={() => void startRegister()}
            >
              {busy ? "注册中…" : "注册并登录"}
            </button>
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
}
