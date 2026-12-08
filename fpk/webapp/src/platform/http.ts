// platform/http.ts —— bridge HTTP 薄壳（platform 内部与 skip/danmaku 模块共用）。

export async function apiGet(path: string): Promise<any> {
  const r = await fetch(path, { credentials: "include" });
  if (!r.ok) {
    let detail = "";
    try {
      const j = await r.json();
      detail = j && (j.error || j.message) ? String(j.error || j.message) : "";
    } catch {
      /* 非 JSON 错误体 */
    }
    throw new Error(detail || `HTTP ${r.status}`);
  }
  return r.json();
}

export async function apiPost(path: string, body: unknown): Promise<any> {
  const r = await fetch(path, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body ?? {}),
    credentials: "include",
  });
  if (!r.ok) {
    let detail = "";
    try {
      const j = await r.json();
      detail = j && (j.error || j.message) ? String(j.error || j.message) : "";
    } catch {
      /* 非 JSON 错误体 */
    }
    throw new Error(detail || `HTTP ${r.status}`);
  }
  return r.json();
}
