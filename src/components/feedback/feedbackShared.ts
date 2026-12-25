/* 反馈与诊断面板共享类型、常量与纯工具函数 */
import { openUrl } from "@tauri-apps/plugin-opener";
import { DUR } from "../../lib/motion";

/** feedback_thread 的 ticket 段（服务端冻结字段） */
export type FbTicket = {
  id: string;
  ts: number;
  status: string;
  updated: number;
  message: string;
  has_log: boolean;
  ver: string;
  os: string;
  arch: string;
};

export type FbMsg = { ts: number; role: string; text: string; imageIds?: string[] };
export type FbThread = { ok: boolean; ticket: FbTicket; messages: FbMsg[] };

/** feedback_log_info（Rust 侧返回的日志路径/大小；mpv 日志不存在时 mpvExists=false） */
export type LogInfo = {
  path: string;
  dir: string;
  size: number;
  exists: boolean;
  mpvPath: string;
  mpvSize: number;
  mpvExists: boolean;
  maxBytes: number;
};

/** 调试日志的组件级开关（键名与后端契约一致） */
export type LogModules = {
  mpv: boolean;
  bgm: boolean;
  mirror: boolean;
  feedback: boolean;
  history: boolean;
  webrs: boolean;
  other: boolean;
};

/** feedback_log_settings_get / _set 的统一返回结构 */
export type LogSettings = {
  debug: boolean;
  modules: LogModules;
  errorLogPath: string;
};

export const MODULE_LABELS: { key: keyof LogModules; label: string }[] = [
  { key: "mpv", label: "MPV" },
  { key: "bgm", label: "BGM" },
  { key: "mirror", label: "镜像缓存" },
  { key: "feedback", label: "反馈" },
  { key: "history", label: "观影记录" },
  { key: "webrs", label: "在线源" },
  { key: "other", label: "其他" },
];

export const STATUS_TEXT: Record<string, string> = {
  open: "待处理",
  confirmed: "已确认",
  progress: "已跟进",
  resolved: "已解决",
  closed: "已关闭",
  unknown: "未同步",
};

const KNOWN_STATUS = ["open", "confirmed", "progress", "resolved", "closed"];

export const QQ_GROUP_URL = "https://qm.qq.com/q/dUnIQVvoIw";

/** 关闭退场动画时长（与 33-feedback.css 的 fbxMaskOut / fbxCardOut 对齐，同 --dur-tap） */
export const CLOSE_ANIM_MS = DUR.tap;

/** 用系统默认浏览器打开外链（Tauri/WebView2 默认丢弃 target="_blank"）。 */
export async function openExternal(url: string) {
  try {
    await openUrl(url);
  } catch {
    window.open(url, "_blank", "noopener,noreferrer");
  }
}

/* 前缀化状态类名：避免与全局进度条 `.progress` 撞车 */
export const badgeCls = (s: string) =>
  KNOWN_STATUS.includes(s) ? `fbx-st-${s}` : "fbx-st-unknown";

export const statusText = (s: string) => STATUS_TEXT[s] ?? "未同步";

/** 时间戳格式化：秒/毫秒自适应；今年只显示 MM-DD HH:mm */
export function fmtTs(ts: number | null | undefined): string {
  if (!ts || !Number.isFinite(ts)) return "";
  const ms = ts > 1e11 ? ts : ts * 1000;
  const d = new Date(ms);
  if (Number.isNaN(d.getTime())) return "";
  const p = (n: number) => String(n).padStart(2, "0");
  const base = `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
  return d.getFullYear() === new Date().getFullYear() ? base : `${d.getFullYear()}-${base}`;
}

export function prefersReducedMotion(): boolean {
  return (
    typeof window !== "undefined" &&
    typeof window.matchMedia === "function" &&
    window.matchMedia("(prefers-reduced-motion: reduce)").matches
  );
}
