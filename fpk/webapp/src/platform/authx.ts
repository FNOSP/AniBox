// platform/authx.ts —— 网页端 fnOS 请求签名（照 shim/electron.js genAuthxAsync 的
// oracle 优先口径）：服务端 bridge/fnos/authx 按请求方送来的 dataJson 原文计算 Authx，
// 材料不出服务端。SPA 与 bridge 同源，浏览器 fetch 自动带会话 Cookie。
//
// 注：SPA 直连 /v/api/ 的场景（skipinfo 读写等）已由 webapp invoke / 专用端点覆盖，
// 本模块只服务少量「必须前端直连」的遗留通道。

export async function genAuthxWeb(path: string, data?: unknown): Promise<string> {
  let dataJson = "";
  if (data !== undefined && data !== null) {
    try {
      dataJson = typeof data === "string" ? data : JSON.stringify(data);
    } catch {
      dataJson = "";
    }
  }
  try {
    const r = await fetch("/app/fntvplus/api/bridge/fnos/authx", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      credentials: "include",
      body: JSON.stringify({ path, dataJson }),
    }).then((x) => x.json());
    if (r && r.ok && r.authx) return r.authx;
  } catch {
    /* oracle 不可用 → 空签名（上层按未签名请求处理） */
  }
  return "";
}
