// LoginGate —— 飞牛影视登录页：飞牛一键快捷授权 + 账号密码直登同屏并存。

import { useCallback, useEffect, useMemo, useState } from "react";
import { Eye, EyeOff, KeyRound } from "lucide-react";
import { invoke } from "@/platform";
import "./LoginGate.css";

export interface GatewayIdentity {
  uid: string;
  username: string;
  isAdmin: boolean;
  viaGateway: boolean;
}

type LoginState = "idle" | "busy" | "oauth" | "err";

export function LoginGate({
  gateway,
  detail,
  initialError,
  onSuccess,
}: {
  gateway?: GatewayIdentity | null;
  detail?: string;
  initialError?: string;
  onSuccess: () => void;
}) {
  const [username, setUsername] = useState(gateway?.username ?? "");
  const [password, setPassword] = useState("");
  const [showPwd, setShowPwd] = useState(false);
  const [state, setState] = useState<LoginState>(initialError ? "err" : "idle");
  const [errMsg, setErrMsg] = useState(initialError ?? "");
  const [showUpstreamBox, setShowUpstreamBox] = useState(false);
  const [upstreamVal, setUpstreamVal] = useState("");
  const [upstreamBusy, setUpstreamBusy] = useState(false);
  const [upstreamSaved, setUpstreamSaved] = useState("");

  useEffect(() => {
    if (initialError) {
      setState("err");
      setErrMsg(initialError);
    }
  }, [initialError]);

  const isConnError = useMemo(
    () =>
      state === "err" &&
      /无法连接飞牛|connection refused|dial tcp|no such host|deadline exceeded/i.test(errMsg),
    [state, errMsg],
  );

  const openUpstreamBox = useCallback(async () => {
    const next = !showUpstreamBox;
    setShowUpstreamBox(next);
    setUpstreamSaved("");
    if (next && !upstreamVal) {
      try {
        const res = await fetch("/app/anibox/api/settings", { credentials: "same-origin" });
        if (res.ok) {
          const data = (await res.json()) as { upstream?: string };
          if (typeof data?.upstream === "string") setUpstreamVal(data.upstream);
        }
      } catch {
        // 忽略拉取失败，用户仍可直接手填
      }
    }
  }, [showUpstreamBox, upstreamVal]);

  const saveUpstream = useCallback(async () => {
    if (upstreamBusy) return;
    setUpstreamBusy(true);
    setUpstreamSaved("");
    try {
      const val = upstreamVal.trim().replace(/\/+$/, "");
      const res = await fetch("/app/anibox/api/settings", {
        method: "POST",
        credentials: "same-origin",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ upstream: val }),
      });
      if (!res.ok) {
        const t = await res.text().catch(() => "");
        setUpstreamSaved(t || `保存失败（HTTP ${res.status}）`);
        return;
      }
      setErrMsg("");
      setState("idle");
      setUpstreamSaved(val ? "已保存，请重新点击登录" : "已恢复自动探测，请重新点击登录");
    } catch (ex) {
      setUpstreamSaved(ex instanceof Error ? ex.message : String(ex));
    } finally {
      setUpstreamBusy(false);
    }
  }, [upstreamBusy, upstreamVal]);

  const busy = state === "busy" || state === "oauth";

  const startQuickAuth = useCallback(async () => {
    if (busy) return;
    setState("oauth");
    setErrMsg("");
    try {
      const r = await invoke<{ signin_url?: string; error?: string }>("webapp_oauth_start");
      if (r?.signin_url) {
        location.href = r.signin_url;
        return;
      }
      setState("err");
      setErrMsg(r?.error || "未获取到飞牛授权地址，请直接使用账号密码登录");
    } catch (ex) {
      setState("err");
      setErrMsg(ex instanceof Error ? ex.message : String(ex));
    }
  }, [busy]);

  const submit = useCallback(
    async (e?: React.FormEvent) => {
      e?.preventDefault();
      if (busy) return;
      const u = username.trim();
      if (!u || !password) {
        setState("err");
        setErrMsg("请填写账号与密码");
        return;
      }
      setState("busy");
      setErrMsg("");
      try {
        const r = await invoke<{ code?: number; msg?: string; error?: string; message?: string }>("webapp_login", {
          username: u,
          password,
        });
        if (r && typeof r.code === "number" && r.code !== 0) {
          setState("err");
          setErrMsg(String(r.error || r.msg || r.message || `登录失败（code=${r.code}）`));
          return;
        }
        onSuccess();
      } catch (ex) {
        setState("err");
        setErrMsg(String(ex instanceof Error ? ex.message : ex));
      } finally {
        setState((prev) => (prev === "busy" ? "idle" : prev));
      }
    },
    [username, password, busy, onSuccess],
  );

  return (
    <div className="lg-wrap" role="dialog" aria-modal="true" aria-label="登录飞牛影视">
      <form className="lg-card" onSubmit={submit}>
        <div className="lg-brand">
          <img
            className="lg-logo"
            src="/app/anibox/web/anibox-logo-128.png"
            alt="AniBox"
            width={52}
            height={52}
          />
          <h1 className="lg-title">登录 AniBox</h1>
          {detail ? <p className="lg-desc">{detail}</p> : null}
        </div>

        {state === "err" && errMsg ? (
          <div className="lg-err" role="alert">
            <div>{errMsg}</div>
            {isConnError ? (
              <button type="button" className="lg-upstream-link" onClick={() => void openUpstreamBox()}>
                {showUpstreamBox ? "收起飞牛服务地址设置" : "修改飞牛影视服务地址"}
              </button>
            ) : null}
          </div>
        ) : null}

        {showUpstreamBox ? (
          <div className="lg-upstream-box">
            <div className="lg-upstream-row">
              <input
                className="lg-field"
                type="text"
                value={upstreamVal}
                placeholder="如 http://127.0.0.1:5666 或留空自动探测"
                onChange={(e) => setUpstreamVal(e.target.value)}
              />
              <button
                type="button"
                className="lg-upstream-save"
                onClick={() => void saveUpstream()}
                disabled={upstreamBusy}
              >
                保存
              </button>
            </div>
            {upstreamSaved ? <div className="lg-upstream-note">{upstreamSaved}</div> : null}
          </div>
        ) : null}

        <button
          type="button"
          className="lg-primary"
          onClick={() => void startQuickAuth()}
          disabled={busy}
        >
          <KeyRound size={15} strokeWidth={2.1} aria-hidden="true" />
          <span>{state === "oauth" ? "跳转授权中…" : "飞牛一键授权登录"}</span>
        </button>

        <div className="lg-divider" aria-hidden="true">
          <span className="lg-divider-line" />
          <span>或使用账号密码</span>
          <span className="lg-divider-line" />
        </div>

        <div className="lg-fields">
          <input
            className="lg-field"
            type="text"
            value={username}
            autoComplete="username"
            placeholder="飞牛账号"
            onChange={(e) => setUsername(e.target.value)}
          />
          <div className="lg-input-wrap">
            <input
              className="lg-field has-toggle"
              type={showPwd ? "text" : "password"}
              value={password}
              autoComplete="current-password"
              placeholder="密码"
              onChange={(e) => setPassword(e.target.value)}
            />
            <button
              type="button"
              className="lg-pwd-toggle"
              aria-label={showPwd ? "隐藏密码" : "显示密码"}
              onClick={() => setShowPwd((v) => !v)}
            >
              {showPwd ? <EyeOff size={16} strokeWidth={1.8} /> : <Eye size={16} strokeWidth={1.8} />}
            </button>
          </div>
        </div>

        <button type="submit" className="lg-secondary" disabled={busy}>
          {state === "busy" ? "登录中…" : "账号密码登录"}
        </button>
      </form>
    </div>
  );
}
