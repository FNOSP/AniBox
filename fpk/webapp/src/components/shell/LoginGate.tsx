// LoginGate —— [lc-2509] 未登录引导屏 + 内建登录表单（同源登录桥，不再跳出命名空间）。
//
// 演进：v1 自动跳旧页登录链（被 Go 302 弹回 → 刷新循环，1.5.5 真机血案）；v2 引导屏 +
//「去登录」按钮（fnOS 微应用窗口把命名空间外的导航弹回应用首页——真机「一点就跳回来」）。
// v3（本版）：SPA 直接 POST 账号密码到 Go 登录桥 /app/fntvplus/api/bridge/webapp/login
// （服务端转发飞牛 v1 明文登录 + 会话 Cookie 剥 Secure/Domain 落同源）→ probe 通过进应用。
// 登录链（/v/index.html?redirect=…）保留为 Go 侧放行闸的既有能力，但不再是主路径。

import { useCallback, useMemo, useState } from "react";
import { invoke } from "@/platform";

const SPA_ENTRY = "/app/fntvplus/web/";

/** 登录链入口（保留：redirect= 参数是穿过 Go 302 拦截的通行证）。 */
export function loginChainUrl(): string {
  return "/v/index.html?redirect=" + encodeURIComponent(SPA_ENTRY);
}

type LoginState = "idle" | "busy" | "err";

export function LoginGate({ detail, onSuccess }: { detail?: string; onSuccess: () => void }) {
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [state, setState] = useState<LoginState>("idle");
  const [errMsg, setErrMsg] = useState("");
  // [lc-2518] 授权登录（主路径）：跳 fnOS /signin 授权页，授权完成回调 code 换 token
  const startOAuth = useCallback(async () => {
    setState("busy");
    setErrMsg("");
    try {
      const r = await invoke<{ signin_url?: string }>("webapp_oauth_start");
      if (r?.signin_url) {
        location.href = r.signin_url; // 同 origin 跳 fnOS 授权页，完成后 302 回 SPA 带 code
        return;
      }
      setState("err");
      setErrMsg("未获取到授权页地址");
    } catch (ex) {
      setState("err");
      setErrMsg(String(ex));
    }
  }, []);
  // OAuth 回调成功标志：刷新后 code 已在 URL，交给 App.tsx 处理（见 useOAuthCallback）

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
        // 桌面 lib.rs login 的网页端同语义桥（v1 明文 + 30s 失败冷却在 Go 侧）
        const r = await invoke<{ code?: number; error?: string; message?: string }>("webapp_login", {
          username: u,
          password,
        });
        if (r && typeof r.code === "number" && r.code !== 0) {
          // 飞牛错误码原样展示（-15=密码错/临时封禁提示由 Go 侧文案兜底）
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
      },
      card: {
        display: "flex",
        flexDirection: "column" as const,
        alignItems: "center",
        gap: 12,
        width: 360,
        padding: "32px 36px",
        borderRadius: 20,
        background: "var(--bg-2, #17171c)",
        border: "1px solid var(--line-1, rgba(255,255,255,.08))",
      },
      title: { fontSize: 17, fontWeight: 600, color: "var(--text-strong, #fff)" },
      desc: { fontSize: 12.5, lineHeight: 1.7, color: "var(--text-2, rgba(255,255,255,.62))", textAlign: "center" as const },
      field: {
        width: "100%",
        boxSizing: "border-box" as const,
        borderRadius: 10,
        border: "1px solid var(--line-1, rgba(255,255,255,.14))",
        background: "var(--bg-3, rgba(255,255,255,.05))",
        color: "var(--text-1, rgba(255,255,255,.9))",
        fontSize: 13.5,
        padding: "10px 14px",
        outline: "none",
      },
      err: { fontSize: 12.5, lineHeight: 1.6, color: "#ff7a7a", width: "100%" },
      row: { display: "flex", gap: 10, width: "100%", marginTop: 2 },
      primary: {
        appearance: "none" as const,
        border: "none",
        borderRadius: 999,
        padding: "10px 0",
        flex: 1,
        fontSize: 13.5,
        fontWeight: 600,
        cursor: "pointer",
        color: "#fff",
        background: "var(--accent, #4c7dff)",
        opacity: state === "busy" ? 0.6 : 1,
      },
      ghost: {
        appearance: "none" as const,
        border: "1px solid var(--line-1, rgba(255,255,255,.14))",
        borderRadius: 999,
        padding: "10px 20px",
        fontSize: 13,
        cursor: "pointer",
        color: "var(--text-1, rgba(255,255,255,.85))",
        background: "transparent",
      },
    }),
    [state],
  );

  return (
    <div style={style.wrap} role="alertdialog" aria-label="需要登录">
      <form style={style.card} onSubmit={submit}>
        <div style={style.title}>登录飞牛账号</div>
        <div style={style.desc}>
          {detail || "推荐使用飞牛授权登录（NAS 账号授权，无需输入密码）；也可使用影视账号密码登录。"}
        </div>
        <button type="button" style={{ ...style.primary, width: "100%" }} onClick={() => void startOAuth()} disabled={state === "busy"}>
          {state === "busy" ? "跳转中…" : "飞牛授权登录（推荐）"}
        </button>
        <div style={{ ...style.desc, fontSize: 11.5, opacity: 0.75 }}>
          —— 或使用影视账号密码 ——
        </div>
        <input
          style={style.field}
          type="text"
          value={username}
          autoComplete="username"
          placeholder="账号"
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
        {state === "err" && errMsg ? <div style={style.err}>{errMsg}</div> : null}
        <div style={style.row}>
          <button type="submit" style={style.primary} disabled={state === "busy"}>
            {state === "busy" ? "登录中…" : "登录"}
          </button>
          <button type="button" style={style.ghost} onClick={() => location.reload()}>
            重试
          </button>
        </div>
        <div style={{ ...style.desc, fontSize: 11.5, opacity: 0.75 }}>
          登录失败时请勿连续点击：飞牛会对连续密码错误临时封禁账号。
        </div>
      </form>
    </div>
  );
}
