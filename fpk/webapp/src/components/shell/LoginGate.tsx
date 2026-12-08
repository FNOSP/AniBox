// LoginGate —— 飞牛影视账号密码直登页（不依赖飞牛统一网关与 OAuth 授权跳转）。

import { useCallback, useMemo, useState } from "react";
import { invoke } from "@/platform";

export interface GatewayIdentity {
  uid: string;
  username: string;
  isAdmin: boolean;
  viaGateway: boolean;
}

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
  const [username, setUsername] = useState(gateway?.username ?? "");
  const [password, setPassword] = useState("");
  const [state, setState] = useState<LoginState>(initialError ? "err" : "idle");
  const [errMsg, setErrMsg] = useState(initialError ?? "");

  const submit = useCallback(
    async (e?: React.FormEvent) => {
      e?.preventDefault();
      if (state === "busy") return;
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
    [username, password, state, onSuccess],
  );

  const style = useMemo(
    () => ({
      wrap: {
        position: "fixed" as const,
        inset: 0,
        display: "flex",
        alignItems: "center",
        justifyContent: "center",
        background: "var(--bg-1, #101014)",
        zIndex: 1000,
        padding: 16,
      },
      card: {
        display: "flex",
        flexDirection: "column" as const,
        alignItems: "stretch",
        gap: 12,
        width: 360,
        maxWidth: "100%",
        padding: "28px 28px 24px",
        borderRadius: 16,
        background: "var(--bg-2, #17171c)",
        border: "1px solid var(--line, rgba(255,255,255,.1))",
        boxShadow: "0 24px 64px rgba(0, 0, 0, .42)",
      },
      title: {
        fontSize: 18,
        fontWeight: 600,
        color: "var(--text-strong, #fff)",
        textAlign: "center" as const,
        marginBottom: 4,
      },
      desc: {
        fontSize: 13,
        lineHeight: 1.5,
        color: "var(--text-2, rgba(255,255,255,.66))",
        textAlign: "center" as const,
      },
      field: {
        width: "100%",
        boxSizing: "border-box" as const,
        borderRadius: 10,
        border: "1px solid var(--line-strong, rgba(255,255,255,.14))",
        background: "var(--bg-3, rgba(255,255,255,.06))",
        color: "var(--text-strong, #fff)",
        fontSize: 13,
        padding: "10px 14px",
        outline: "none",
      },
      err: {
        fontSize: 12,
        lineHeight: 1.5,
        color: "#ff7a7a",
        width: "100%",
        padding: "8px 12px",
        borderRadius: 8,
        background: "rgba(255, 100, 100, .1)",
        boxSizing: "border-box" as const,
      },
      primary: {
        appearance: "none" as const,
        border: "none",
        borderRadius: 10,
        padding: "11px 16px",
        marginTop: 4,
        width: "100%",
        fontSize: 13,
        fontWeight: 600,
        cursor: state === "busy" ? "default" : "pointer",
        color: "#fff",
        background: "var(--accent-solid, #0071e3)",
        opacity: state === "busy" ? 0.6 : 1,
        transition: "opacity 150ms ease, filter 150ms ease",
      },
    }),
    [state],
  );

  return (
    <div style={style.wrap} role="dialog" aria-modal="true" aria-label="登录飞牛影视">
      <form style={style.card} onSubmit={submit}>
        <div style={style.title}>登录飞牛影视</div>
        {detail ? <div style={style.desc}>{detail}</div> : null}
        {state === "err" && errMsg ? <div style={style.err}>{errMsg}</div> : null}
        <input
          style={style.field}
          type="text"
          value={username}
          autoComplete="username"
          autoFocus
          placeholder="飞牛账号"
          onChange={(e) => setUsername(e.target.value)}
        />
        <input
          style={style.field}
          type="password"
          value={password}
          autoComplete="current-password"
          placeholder="密码"
          onChange={(e) => setPassword(e.target.value)}
        />
        <button type="submit" style={style.primary} disabled={state === "busy"}>
          {state === "busy" ? "登录中…" : "登录"}
        </button>
      </form>
    </div>
  );
}
