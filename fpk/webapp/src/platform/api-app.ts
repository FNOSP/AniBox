// platform/app.ts —— @tauri-apps/api/app 的网页端替代：版本从 fpk 状态接口取。
export async function getVersion(): Promise<string> {
  try {
    const r = await fetch("/app/fntvplus/api/status", { credentials: "include" });
    const j = await r.json();
    return String(j?.version ?? "1.5.4-web");
  } catch {
    return "1.5.4-web";
  }
}
