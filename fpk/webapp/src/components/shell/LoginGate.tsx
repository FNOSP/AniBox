// LoginGate —— [lc-2507] 未登录引导屏（替代旧行为「自动跳旧页登录链」）。
//
// 背景（刷新循环血案）：旧实现 SPA 探测未登录就 `location.href = "/v/index.html?redirect=…"`
// （旧页登录链），而 1.5.5 起旧页 HTML 一律 302 回 SPA → 未登录 → 再跳 → 无限刷新
// （用户报「安装后屏幕一直闪一直刷新」）。
// 现改为**引导屏**：不自动跳转，由用户点击「去登录」（带 redirect= 参数穿过 Go 侧
// 登录链放行闸 → 上游影视登录视图）或「重试」（probe 重新探测）。
// Go 侧配套：proxy.go 的 302 拦截放行带 redirect 参数的 /v/ HTML（登录链专用通道）。

import { useMemo } from "react";

const SPA_ENTRY = "/app/fntvplus/web/";

/** 登录链入口：redirect= 参数是穿过 Go 302 拦截的通行证（proxy.go 按它放行）。 */
export function loginChainUrl(): string {
  return "/v/index.html?redirect=" + encodeURIComponent(SPA_ENTRY);
}

export function LoginGate({ detail }: { detail?: string }) {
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
        gap: 14,
        maxWidth: 420,
        padding: "36px 44px",
        borderRadius: 20,
        background: "var(--bg-2, #17171c)",
        border: "1px solid var(--line-1, rgba(255,255,255,.08))",
        textAlign: "center" as const,
      },
      title: { fontSize: 17, fontWeight: 600, color: "var(--text-strong, #fff)" },
      desc: { fontSize: 13, lineHeight: 1.7, color: "var(--text-2, rgba(255,255,255,.62))" },
      row: { display: "flex", gap: 10, marginTop: 6 },
      primary: {
        appearance: "none" as const,
        border: "none",
        borderRadius: 999,
        padding: "9px 22px",
        fontSize: 13,
        fontWeight: 600,
        cursor: "pointer",
        color: "#fff",
        background: "var(--accent, #4c7dff)",
      },
      ghost: {
        appearance: "none" as const,
        border: "1px solid var(--line-1, rgba(255,255,255,.14))",
        borderRadius: 999,
        padding: "9px 22px",
        fontSize: 13,
        cursor: "pointer",
        color: "var(--text-1, rgba(255,255,255,.85))",
        background: "transparent",
      },
    }),
    [],
  );

  return (
    <div style={style.wrap} role="alertdialog" aria-label="需要登录">
      <div style={style.card}>
        <div style={style.title}>需要登录飞牛账号</div>
        <div style={style.desc}>
          {detail || "当前浏览器没有有效的登录会话。登录完成后回到本页即可正常使用。"}
        </div>
        <div style={style.row}>
          <button type="button" style={style.primary} onClick={() => (location.href = loginChainUrl())}>
            去登录
          </button>
          <button type="button" style={style.ghost} onClick={() => location.reload()}>
            重试
          </button>
        </div>
      </div>
    </div>
  );
}
