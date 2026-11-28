// platform/plugin-opener.ts —— @tauri-apps/plugin-opener 的网页端替代（新标签页打开）。
export async function openUrl(url: string): Promise<void> {
  try {
    window.open(url, "_blank", "noopener");
  } catch {
    /* ignore */
  }
}
export async function openPath(_p: string): Promise<void> {}
