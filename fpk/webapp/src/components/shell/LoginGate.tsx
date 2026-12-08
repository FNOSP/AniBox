// LoginGate —— 飞牛影视登录页：飞牛一键快捷授权 + 账号密码直登同屏并存，永不卡死。

import { useCallback, useEffect, useMemo, useState } from "react";
import { invoke } from "@/platform";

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
        marginTop: 2,
        width: "100%",
        fontSize: 13,
        fontWeight: 600,
        cursor: busy ? "default" : "pointer",
        color: "#fff",
        background: "var(--accent-solid, #0071e3)",
        opacity: busy ? 0.6 : 1,
        transition: "opacity 150ms ease, filter 150ms ease",
      },
      divider: {
        display: "flex",
        alignItems: "center",
        gap: 10,
        margin: "2px 0",
        color: "var(--text-muted, var(--text-2, #8e8e93))",
        fontSize: 12,
      },
      dividerLine: {
        flex: 1,
        height: 1,
        background: "var(--line, rgba(128,128,128,.22))",
      },
      upstreamLink: {
        appearance: "none" as const,
        border: "none",
        background: "transparent",
        padding: 0,
        marginTop: 6,
        fontSize: 12,
        color: "var(--accent-solid, #0071e3)",
        cursor: "pointer",
        textDecoration: "underline",
      },
      upstreamRow: {
        display: "flex",
        gap: 8,
        marginTop: 8,
      },
      upstreamSave: {
        appearance: "none" as const,
        border: "none",
        borderRadius: 8,
        padding: "0 12px",
        fontSize: 12,
        fontWeight: 600,
        cursor: upstreamBusy ? "default" : "pointer",
        color: "#fff",
        background: "var(--accent-solid, #0071e3)",
        whiteSpace: "nowrap" as const,
        opacity: upstreamBusy ? 0.6 : 1,
      },
      upstreamNote: {
        fontSize: 12,
        color: "var(--text-2, #8e8e93)",
        marginTop: 6,
      },
      secondary: {
        appearance: "none" as const,
        border: "1px solid var(--line-strong, rgba(255,255,255,.16))",
        borderRadius: 10,
        padding: "10px 16px",
        width: "100%",
        fontSize: 13,
        fontWeight: 500,
        cursor: busy ? "default" : "pointer",
        color: "var(--text-strong, #fff)",
        background: "var(--bg-3, rgba(255,255,255,.05))",
        opacity: busy ? 0.6 : 1,
        transition: "opacity 150ms ease, background 150ms ease",
      },
    }),
    [busy, upstreamBusy],
  );

  return (
    <div style={style.wrap} role="dialog" aria-modal="true" aria-label="登录飞牛影视">
      <form style={style.card} onSubmit={submit}>
        <div style={style.title}>登录飞牛影视</div>
        {detail ? <div style={style.desc}>{detail}</div> : null}
        {state === "err" && errMsg ? (
          <div style={style.err}>
            <div>{errMsg}</div>
            {isConnError ? (
              <button type="button" style={style.upstreamLink} onClick={() => void openUpstreamBox()}>
                {showUpstreamBox ? "收起飞牛服务地址设置" : "修改飞牛影视服务地址"}
              </button>
            ) : null}
          </div>
        ) : null}
        {showUpstreamBox ? (
          <div>
            <div style={style.upstreamRow}>
              <input
                style={style.field}
                type="text"
                value={upstreamVal}
                placeholder="如 http://127.0.0.1:5666 或留空自动探测"
                onChange={(e) => setUpstreamVal(e.target.value)}
              />
              <button type="button" style={style.upstreamSave} onClick={() => void saveUpstream()} disabled={upstreamBusy}>
                保存
              </button>
            </div>
            {upstreamSaved ? <div style={style.upstreamNote}>{upstreamSaved}</div> : null}
          </div>
        ) : null}
        <button
          type="button"
          style={style.primary}
          onClick={() => void startQuickAuth()}
          disabled={busy}
        >
          {state === "oauth" ? "跳转授权中…" : "飞牛一键授权登录"}
        </button>
        <div style={style.divider} aria-hidden="true">
          <span style={style.dividerLine} />
          <span>或使用账号密码</span>
          <span style={style.dividerLine} />
        </div>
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
        <button type="submit" style={style.secondary} disabled={busy}>
          {state === "busy" ? "登录中…" : "账号密码登录"}
        </button>
      </form>
    </div>
  );
}
