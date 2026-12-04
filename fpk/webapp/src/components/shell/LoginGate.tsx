// LoginGate —— 统一网关飞牛影视授权页 + 备选影视账号密码登录。
//
// 接入形态：
//   · 飞牛统一网关模式：已由 fnOS 校验 NAS 登录会话（展示当前 NAS 账号与身份），
//     点击「飞牛授权登录」跳同域 /signin 一键授权，回调由服务端换票并按 X-Trim-Userid 隔离保存；
//   · 局域网直连模式：支持飞牛 OAuth 授权或影视账号密码直接登录。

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
  const [showPwdForm, setShowPwdForm] = useState(!gateway?.viaGateway);
  const [state, setState] = useState<LoginState>(initialError ? "err" : "idle");
  const [errMsg, setErrMsg] = useState(initialError ?? "");

  const startOAuth = useCallback(async () => {
    setState("busy");
    setErrMsg("");
    try {
      const r = await invoke<{ signin_url?: string }>("webapp_oauth_start");
      if (r?.signin_url) {
        location.href = r.signin_url;
        return;
      }
      setState("err");
      setErrMsg("未获取到飞牛授权页地址");
    } catch (ex) {
      setState("err");
      setErrMsg(String(ex));
    }
  }, []);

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
        const r = await invoke<{ code?: number; error?: string; message?: string }>("webapp_login", {
          username: u,
          password,
        });
        if (r && typeof r.code === "number" && r.code !== 0) {
          setState("err");
          setErrMsg(String(r.error || r.message || `登录失败（code=${r.code}）`));
          return;
        }
        onSuccess();
      } catch (ex) {
        setState("err");
        setErrMsg(String(ex));
      } finally {
        setState("idle");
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
        alignItems: "center",
        gap: 14,
        width: 380,
        maxWidth: "100%",
        padding: "32px 32px 28px",
        borderRadius: 16,
        background: "var(--bg-2, #17171c)",
        border: "1px solid var(--line, rgba(255,255,255,.1))",
        boxShadow: "0 24px 64px rgba(0, 0, 0, .42)",
      },
      badge: {
        display: "inline-flex",
        alignItems: "center",
        gap: 6,
        padding: "4px 12px",
        borderRadius: 999,
        fontSize: 12,
        fontWeight: 500,
        color: "var(--accent, #4c7dff)",
        background: "rgb(var(--accent-rgb, 76 125 255) / 0.14)",
      },
      title: { fontSize: 18, fontWeight: 600, color: "var(--text-strong, #fff)" },
      desc: {
        fontSize: 13,
        lineHeight: 1.6,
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
      row: { display: "flex", gap: 10, width: "100%", marginTop: 2 },
      primary: {
        appearance: "none" as const,
        border: "none",
        borderRadius: 10,
        padding: "11px 16px",
        flex: 1,
        fontSize: 13,
        fontWeight: 600,
        cursor: "pointer",
        color: "#fff",
        background: "var(--accent-solid, #0071e3)",
        opacity: state === "busy" ? 0.6 : 1,
      },
      ghost: {
        appearance: "none" as const,
        border: "1px solid var(--line-strong, rgba(255,255,255,.14))",
        borderRadius: 10,
        padding: "10px 16px",
        fontSize: 13,
        cursor: "pointer",
        color: "var(--text-1, rgba(255,255,255,.85))",
        background: "transparent",
      },
      toggleLink: {
        appearance: "none" as const,
        border: "none",
        background: "transparent",
        color: "var(--text-2, rgba(255,255,255,.58))",
        fontSize: 12,
        cursor: "pointer",
        padding: "4px 8px",
      },
    }),
    [state],
  );

  const isGateway = !!gateway?.viaGateway;

  return (
    <div style={style.wrap} role="alertdialog" aria-label="授权登录飞牛影视">
      <form style={style.card} onSubmit={submit}>
        {isGateway && (
          <div style={style.badge}>
            <span>飞牛统一网关</span>
            {gateway?.username ? <span>{gateway.username}</span> : null}
            {gateway?.isAdmin ? <span>管理员</span> : null}
          </div>
        )}
        <div style={style.title}>{isGateway ? "授权访问飞牛影视" : "登录飞牛影视"}</div>
        <div style={style.desc}>
          {detail ||
            (isGateway
              ? "已验证飞牛系统会话，完成一次飞牛影视授权即可载入媒体库。"
              : "推荐使用飞牛账号一键授权，也可使用影视账号密码登录。")}
        </div>
        {state === "err" && errMsg ? <div style={style.err}>{errMsg}</div> : null}
        <button
          type="button"
          style={{ ...style.primary, width: "100%" }}
          onClick={() => void startOAuth()}
          disabled={state === "busy"}
        >
          {state === "busy" ? "跳转授权中…" : "飞牛授权登录"}
        </button>

        {!showPwdForm ? (
          <button type="button" style={style.toggleLink} onClick={() => setShowPwdForm(true)}>
            改用影视账号密码登录
          </button>
        ) : (
          <>
            <input
              style={style.field}
              type="text"
              value={username}
              autoComplete="username"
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
            <div style={style.row}>
              <button type="submit" style={style.primary} disabled={state === "busy"}>
                {state === "busy" ? "登录中…" : "账号登录"}
              </button>
              <button type="button" style={style.ghost} onClick={() => onSuccess()}>
                重试
              </button>
            </div>
          </>
        )}
      </form>
    </div>
  );
}
