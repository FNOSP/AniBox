// platform/app.ts —— @tauri-apps/api/app 的网页端替代：版本从 fpk 状态接口取。

/** 从服务端状态接口读取真实运行版本号；请求失败或缺失时返回空串，避免兜底值污染版本比对。 */
export async function getLiveVersion(): Promise<string> {
  try {
    const r = await fetch("/app/fntvplus/api/status", { credentials: "include" });
    if (!r.ok) return "";
    const j = await r.json();
    const v = String(j?.version ?? "").trim();
    return v;
  } catch {
    return "";
  }
}

export async function getVersion(): Promise<string> {
  const live = await getLiveVersion();
  return live || "1.5.4-web";
}
