/* 桌面端异常诊断格式化、安全平台动作与启动挂载守卫通知模块（与 UI 视图层解耦，便于独立单测）。 */
import { getCurrentWindow } from "@tauri-apps/api/window";

declare global {
  interface Window {
    __ANIBOX_BOOT_OK__?: () => void;
  }
}

/** 提取适合界面展示的单行异常摘要（纯函数）。 */
export function formatCrashSummary(error: unknown): string {
  if (error instanceof Error) {
    const msg = error.message.trim();
    if (msg) return msg;
    return error.name || "渲染阶段发生未知异常";
  }
  if (typeof error === "string" && error.trim()) {
    return error.trim();
  }
  if (error && typeof error === "object") {
    const maybeMsg = (error as { message?: unknown }).message;
    if (typeof maybeMsg === "string" && maybeMsg.trim()) {
      return maybeMsg.trim();
    }
  }
  return "渲染阶段发生未知异常";
}

/** 拼装用于诊断排查与剪贴板复制的结构化异常文本（纯函数）。 */
export function formatCrashDetail(
  error: unknown,
  componentStack?: string,
  timestamp: string = new Date().toISOString(),
): string {
  const lines: string[] = [`Time: ${timestamp}`, `Message: ${formatCrashSummary(error)}`];
  if (error instanceof Error) {
    if (error.name) lines.push(`Name: ${error.name}`);
    if (error.stack?.trim()) {
      lines.push("", "Stack:", error.stack.trim());
    }
  }
  if (componentStack?.trim()) {
    lines.push("", "Component Stack:", componentStack.trim());
  }
  return lines.join("\n");
}

/** 安全复制诊断文本到剪贴板，失败返回 false 而不二次抛错。 */
export async function copyCrashTextSafely(text: string): Promise<boolean> {
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text);
      return true;
    }
  } catch {
    /* 降级到传统选区复制 */
  }
  try {
    const ta = document.createElement("textarea");
    ta.value = text;
    ta.setAttribute("readonly", "");
    ta.style.position = "fixed";
    ta.style.opacity = "0";
    ta.style.pointerEvents = "none";
    document.body.appendChild(ta);
    ta.select();
    const ok = document.execCommand("copy");
    document.body.removeChild(ta);
    return ok;
  } catch {
    return false;
  }
}

/** 安全关闭当前应用窗口（兼容 Tauri 桌面端与普通浏览器环境）。 */
export async function closeCurrentWindowSafely(): Promise<void> {
  try {
    await getCurrentWindow().close();
    return;
  } catch {
    /* 非 Tauri 宿主或句柄不可用时回退标准关闭 */
  }
  try {
    window.close();
  } catch {
    /* 静默兜底 */
  }
}

/** 通知 index.html 首屏启动守卫：React 根已成功挂载，清除超时兜底。 */
export function markAppBootMounted(): void {
  try {
    window.__ANIBOX_BOOT_OK__?.();
  } catch {
    /* 守卫缺失时静默忽略 */
  }
}
