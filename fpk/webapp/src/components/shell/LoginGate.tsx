// LoginGate —— 飞牛影视登录页：全屏背景图 + 透明 PNG Logo + 液态玻璃窗口 + 账号/FN ID 双模式登录。

import { useCallback, useEffect, useMemo, useState } from "react";
import { Cloud, ExternalLink, Eye, EyeOff, User } from "@/components/icons";
import { invoke } from "@/platform";
import "./LoginGate.css";

export interface GatewayIdentity {
  uid: string;
  username: string;
  isAdmin: boolean;
  viaGateway: boolean;
}

type LoginTab = "account" | "fnid";
type LoginState = "idle" | "busy" | "err";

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
  const [tab, setTab] = useState<LoginTab>("account");
  const [fnId, setFnId] = useState("");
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

  const busy = state === "busy";

  const submit = useCallback(
    async (e?: React.FormEvent) => {
      e?.preventDefault();
      if (busy) return;
      if (tab === "fnid") {
        const fid = fnId.trim();
        if (!fid) {
          setState("err");
          setErrMsg("请填写 FN ID");
          return;
        }
        setState("busy");
        setErrMsg("");
        try {
          const res = await fetch("/app/anibox/api/bridge/webapp/fnid-oauth-start", {
            method: "POST",
            credentials: "include",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ fnId: fid, origin: location.origin }),
          });
          const data = (await res.json().catch(() => null)) as
            | { ok?: boolean; signin_url?: string; error?: string; message?: string }
            | null;
          if (!res.ok || !data?.signin_url) {
            setState("err");
            setErrMsg(String(data?.error || data?.message || `获取飞牛登录页失败（HTTP ${res.status}）`));
            return;
          }
          location.href = data.signin_url;
          return;
        } catch (ex) {
          setState("err");
          setErrMsg(String(ex instanceof Error ? ex.message : ex));
        } finally {
          setState((prev) => (prev === "busy" ? "idle" : prev));
        }
        return;
      }

      const u = username.trim();
      if (!u || !password) {
        setState("err");
        setErrMsg("请填写飞牛账号与密码");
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
    [tab, fnId, username, password, busy, onSuccess],
  );

  return (
    <div className="lg-wrap" role="dialog" aria-modal="true" aria-label="登录飞牛影视">
      <form className="lg-card" onSubmit={submit}>
        <div className="lg-brand">
          <img
            className="lg-logo"
            src="/app/anibox/web/anibox-logo-256.png"
            alt="AniBox"
            width={64}
            height={64}
          />
          <h1 className="lg-title">登录 AniBox</h1>
          {detail ? <p className="lg-desc">{detail}</p> : null}
        </div>

        <div className="lg-tabs" role="tablist" aria-label="登录方式">
          <span className={`lg-tab-thumb${tab === "fnid" ? " is-fnid" : ""}`} aria-hidden="true" />
          <button
            type="button"
            role="tab"
            aria-selected={tab === "account"}
            className={`lg-tab${tab === "account" ? " on" : ""}`}
            onClick={() => {
              setTab("account");
              setErrMsg("");
              if (state === "err") setState("idle");
            }}
          >
            <User size={14} strokeWidth={2} aria-hidden="true" />
            <span>账号登录</span>
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={tab === "fnid"}
            className={`lg-tab${tab === "fnid" ? " on" : ""}`}
            onClick={() => {
              setTab("fnid");
              setErrMsg("");
              if (state === "err") setState("idle");
            }}
          >
            <Cloud size={14} strokeWidth={2} aria-hidden="true" />
            <span>FN ID</span>
          </button>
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

        <div className="lg-fields">
          {tab === "fnid" ? (
            <input
              className="lg-field"
              type="text"
              value={fnId}
              autoComplete="off"
              placeholder="输入 FN ID"
              onChange={(e) => setFnId(e.target.value)}
            />
          ) : (
            <>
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
            </>
          )}
        </div>

        <button type="submit" className="lg-primary" disabled={busy}>
          {tab === "fnid" ? (
            <>
              <span>{state === "busy" ? "正在跳转飞牛登录…" : "前往飞牛登录"}</span>
              {state !== "busy" ? <ExternalLink size={14} strokeWidth={2.1} aria-hidden="true" /> : null}
            </>
          ) : (
            <span>{state === "busy" ? "登录中…" : "登录"}</span>
          )}
        </button>
      </form>
    </div>
  );
}
