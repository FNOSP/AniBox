/** [bili-account] B 站账号体检结果（Rust `bili_account_status` 返回）。 */
export type BiliStatus = {
  loggedIn: boolean;
  /** missing | valid | expired | error | unknown | no_script_dir */
  status: string;
  uname?: string | null;
  reason?: string | null;
  cookiePresent: boolean;
};

/** [bili-qr] 扫码登录二维码（Rust `bili_qr_generate` 返回）。 */
export type BiliQr = { url: string; qrcodeKey: string; image: string };

/** [bili-qr] 扫码轮询结果（Rust `bili_qr_poll` 返回）。 */
export type BiliQrPoll = {
  /** 0=成功 / 86101=未扫码 / 86090=已扫码待确认 / 86038=已过期 */
  code: number;
  message: string;
  ok: boolean;
  uname?: string | null;
  cookieSaved?: boolean;
};

/** [bili-qr] 扫码登录的界面状态机。 */
export type BiliQrPhase = "idle" | "loading" | "waiting" | "scanned" | "success" | "expired" | "error";

/** [danmaku-diagnose] 单项诊断结果（Rust `danmaku_diagnose` 返回）。 */
export type DiagStatus = "ok" | "warn" | "fail";
export type DiagCheck = {
  id: string;
  label: string;
  ok: boolean;
  status: DiagStatus;
  detail: string;
  timeMs: number;
};
export type DiagResult = {
  keyword: string;
  /** custom（用户输入）/ playing（当前播放标题）/ builtin（内置测试词） */
  keywordSource: string;
  enabled: boolean;
  checks: DiagCheck[];
};

export type DdSource = { name: string; baseUrl: string; enabled: boolean };
/** 带稳定本地渲染 key 的弹弹play 源，防止编辑 baseUrl 输入框时重建节点导致丢焦点。 */
export type DdSourceItem = DdSource & { _uid: number };

export type FilterState = {
  blockTypes: string[];
  availableTypes: string[];
  blacklist: string[];
};

export const DIAG_SOURCE_LABEL: Record<string, string> = {
  custom: "手动输入",
  playing: "当前播放标题",
  builtin: "内置测试词",
};

export const MULTI_AGG_PLATFORMS: ReadonlyArray<{ key: string; label: string }> = [
  { key: "bilibili", label: "哔哩哔哩" },
  { key: "tencent", label: "腾讯视频" },
  { key: "youku", label: "优酷" },
  { key: "iqiyi", label: "爱奇艺" },
  { key: "mango", label: "芒果TV" },
  { key: "migu", label: "咪咕视频" },
  { key: "renren", label: "人人视频" },
];

export const ALL_MULTI_AGG_KEYS = MULTI_AGG_PLATFORMS.map((p) => p.key);

export const BLOCK_TYPE_LABELS: Record<string, string> = {
  scroll: "滚动弹幕",
  top: "顶部弹幕",
  bottom: "底部弹幕",
  reverse: "逆向弹幕",
  advanced: "高级弹幕",
  color: "彩色弹幕",
};

export const parseBases = (text: string) =>
  text
    .split(/[\n;；]/)
    .map((s) => s.trim().replace(/\/+$/, ""))
    .filter(Boolean)
    .slice(0, 4);

export const stripDdUid = (list: DdSourceItem[]): DdSource[] =>
  list.map(({ name, baseUrl, enabled }) => ({ name, baseUrl, enabled }));
