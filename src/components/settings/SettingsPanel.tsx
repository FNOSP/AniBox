/* [lc-1535] 从 App.tsx 拆出（纯搬移，逻辑与注释未改动）。 */
import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { getVersion } from "@tauri-apps/api/app";
import { invoke } from "@tauri-apps/api/core";
import { open as openFileDialog } from "@tauri-apps/plugin-dialog";
import { listen } from "@tauri-apps/api/event";
import { openUrl } from "@tauri-apps/plugin-opener";
import {
  Check as IcoCheck,
  ChevronDown as IcoChevron,
  Star as IcoStar,
  X as IcoXL,
  Settings2 as IcoSettings,
  Play as IcoPlay,
  Database as IcoDb,
  MessageSquare as IcoMsg,
  User as IcoUser,
  Info as IcoInfo,
} from "lucide-react";
import { DisclaimerModal } from "../disclaimer/DisclaimerModal";
// [lc-2009] 滤镜速查弹窗（折叠块版式，数据在 src/lib/shaderGuide.ts，可随新版 UI 同步搬走）
import { ShaderGuideModal } from "./ShaderGuideModal";
import {
  GAMEPAD_DEFAULTS,
  GAMEPAD_KEY_TABLE,
  GAMEPAD_RANGES,
  detectGamepad,
  fetchGamepadStatus,
  type GamepadStatusPayload,
} from "../../hooks/useGamepad";
import { fmtSize } from "../../lib/format";
// [lc-2217] 短剧 18+ 站源开关（默认关，开启需手动输入确认语）
import {
  ADULT_SOURCES_PHRASE,
  adultSourcesEnabled,
  setAdultSourcesEnabled,
} from "../../lib/adultSources";
import { DUR } from "../../lib/motion";
// [mesh-bg] 动态底色：预设色表（托盘选项/默认值来源）+ 设置页实时预览
import { MESH_DEFAULT_COLORS, MESH_DEFAULT_PRESET, MESH_PRESETS, resolveMeshPalette } from "../background/palette";
import { MeshPreview } from "../background/MeshPreview";
import {
  AppInfo,
  AppSettings,
  Config,
  PatchCheckResult,
  UpdateCheckResult,
  UpdateDownloadResult,
  UpdateProbeReport,
  UpdateProgress,
  Webview2Status,
} from "../../types";
import { formatSpeed, normalizeCheck } from "../../lib/update";
import { updateManager, type UpdateRuntimeState } from "../../lib/updateManager";
import {
  ALLOW_ADULT_MODULES,
  ALLOW_REGISTRY_AUTOSTART,
  ALLOW_SELF_UPDATE,
  ALLOW_THIRD_PARTY_SOURCES,
  STORE_UPDATE_URL,
} from "../../lib/storeEdition";
// [liquid-theme] 音效试听：只在用户点按钮时创建 AudioContext（Autoplay 政策要求手势内解锁）
import { auditionLiquidStage, createLiquidAudio, type LiquidAudio } from "../liquid-theme/audio";

/* [更新与维护] 「关于」区的占位文案。
   TODO: 等后端 `app_info()` 正式接入并返回稳定字段后，可删掉这两个常量，
         改由 app_info().description / repoUrl 直接提供（当前已做「有则优先」）。
   TODO: 项目地址换成正式仓库地址（仓库当前目录名 Fntv-Plus-Tauri2，产品名 AniBox）。 */
const SOFTWARE_DESC =
  "AniBox 是一款基于 Tauri + React 的影视与番剧聚合播放器：支持飞牛影视库、Bangumi 追番、" +
  "TMDB 元数据与自建弹幕源。";
const PROJECT_URL = "https://github.com/FNOSP/AniBox";
/** [lc-2196] 随包第三方组件声明（mpv / 脚本 / 着色器 / 字体等）的仓库地址。 */
const THIRD_PARTY_NOTICES_URL = `${PROJECT_URL}/blob/main/THIRD_PARTY_NOTICES.md`;

/** 用系统默认浏览器打开外链。
 *  Tauri/WebView2 会丢弃 target="_blank" 的新窗口请求，所以必须走 opener 插件；
 *  纯浏览器预览（vite dev）里插件不可用，再退回原生新标签页。
 *  （与 FeedbackPanel 的 openExternal 同一做法。） */
async function openExternal(url: string) {
  try {
    await openUrl(url);
  } catch {
    window.open(url, "_blank", "noopener,noreferrer");
  }
}

/** 面板关闭再打开时组件会重新挂载：把最近一次的检查/下载结果放到模块级，
 *  重开时恢复，避免「后台已经下载完了，面板里却还是空的」。 */
let lastCheck: UpdateCheckResult | null = null;
let lastDownload: UpdateDownloadResult | null = null;

/** 设置面板的标签分类。顺序即展示顺序；新增分类时同时补上对应面板内容，
 *  避免设置项「无处可去」或重复渲染。 */
/* [lc-2218] 设置分类重排为 6 个：同类合并（外观 → 通用/播放、AI 增强 → 播放与画质、
   存储与诊断 → 关于与维护），串门的项归位（IPTV/短剧/在线资源/字幕 → 内容源、手柄 → 通用）。 */
const SET_TABS = [
  { key: "general", label: "通用", icon: IcoSettings },
  { key: "playback", label: "播放与画质", icon: IcoPlay },
  { key: "sources", label: "内容源", icon: IcoDb },
  { key: "danmu", label: "弹幕", icon: IcoMsg },
  { key: "account", label: "账号", icon: IcoUser },
  { key: "about", label: "关于与维护", icon: IcoInfo },
] as const;
type SetTabKey = (typeof SET_TABS)[number]["key"];

/** [bili-account] B 站账号体检结果（Rust `bili_account_status` 返回）。 */
type BiliStatus = {
  loggedIn: boolean;
  /** missing | valid | expired | error | unknown | no_script_dir */
  status: string;
  uname?: string | null;
  reason?: string | null;
  cookiePresent: boolean;
};

/** [bili-qr] 扫码登录二维码（Rust `bili_qr_generate` 返回）。 */
type BiliQr = { url: string; qrcodeKey: string; image: string };

/** [bili-qr] 扫码轮询结果（Rust `bili_qr_poll` 返回）。 */
type BiliQrPoll = {
  /** 0=成功 / 86101=未扫码 / 86090=已扫码待确认 / 86038=已过期 */
  code: number;
  message: string;
  ok: boolean;
  uname?: string | null;
  cookieSaved?: boolean;
};

/** [bili-qr] 扫码登录的界面状态机。 */
type BiliQrPhase = "idle" | "loading" | "waiting" | "scanned" | "success" | "expired" | "error";

/** [bili-account] 本机 Node 检测结果（Rust `detect_node` 返回）。 */
type NodeInfo = { found: boolean; version: string; path: string; error?: string };

/** [danmaku-diagnose] 单项诊断结果（Rust `danmaku_diagnose` 返回）。 */
type DiagStatus = "ok" | "warn" | "fail";
type DiagCheck = {
  id: string;
  label: string;
  ok: boolean;
  status: DiagStatus;
  detail: string;
  timeMs: number;
};
type DiagResult = {
  keyword: string;
  /** custom（用户输入）/ playing（当前播放标题）/ builtin（内置测试词） */
  keywordSource: string;
  enabled: boolean;
  checks: DiagCheck[];
};

const DIAG_SOURCE_LABEL: Record<string, string> = {
  custom: "手动输入",
  playing: "当前播放标题",
  builtin: "内置测试词",
};

const diagIcon = (status: DiagStatus) =>
  status === "ok" ? "✅" : status === "warn" ? "⚠️" : "❌";


const asText = (v: unknown): string => {
  if (Array.isArray(v)) return v.map((x) => String(x)).join("\n");
  return v === null || v === undefined ? "" : String(v);
};

/** 设置面板专用下拉选择器（替换原生 <select>）。
 *
 *  为什么不用原生 select：Windows/WebView2 下它是系统控件，选项面板由 OS 绘制，
 *  无法跟随深浅主题与 --accent，且圆角/内边距与面板其它控件对不齐。
 *
 *  实现要点：
 *  - 触发器是按钮（role=combobox），弹层用 createPortal 挂到 body：
 *    `.ddet-body` 有 overflow-y:auto，绝对定位弹层会被裁切，必须脱离滚动容器。
 *  - 弹层 position:fixed，按触发器 rect 计算坐标；空间不足时向上翻转。
 *  - 交互：点击外部关闭、Esc 关闭（capture 阶段 stopPropagation，
 *    避免同一次 Esc 把整个设置面板也关掉）、↑/↓/Home/End 移动、Enter/Space 选中、
 *    Tab 关闭；focus-visible 有独立描边。 */
type SetSelectOption = { value: string; label: string };

function SetSelect({
  value,
  options,
  onChange,
  disabled,
  label,
}: {
  value: string;
  options: SetSelectOption[];
  onChange: (value: string) => void;
  disabled?: boolean;
  label: string;
}) {
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(0);
  const [pos, setPos] = useState<{
    left: number;
    top: number;
    width: number;
    maxHeight: number;
    up: boolean;
  } | null>(null);
  const btnRef = useRef<HTMLButtonElement | null>(null);
  const popRef = useRef<HTMLDivElement | null>(null);
  const listId = useId();
  const optionId = (i: number) => `${listId}-opt-${i}`;

  // 旧配置里的未知值（如历史 launch_page="continue"）兜底到第一项显示，不让 UI 空白
  const selectedIndex = Math.max(0, options.findIndex((o) => o.value === value));
  const current = options[selectedIndex] ?? options[0];

  const place = useCallback(() => {
    const el = btnRef.current;
    if (!el) return;
    const r = el.getBoundingClientRect();
    const gap = 6;
    const edge = 8;
    // 弹层至少与触发器同宽；着色器等长 label 需要 360px 下限，右对齐触发器右缘，不出视口
    const width = Math.min(
      Math.max(r.width, 360),
      Math.max(120, window.innerWidth - edge * 2),
    );
    const left = Math.min(
      Math.max(edge, r.right - width),
      Math.max(edge, window.innerWidth - width - edge),
    );
    const below = window.innerHeight - r.bottom - gap - edge;
    const above = r.top - gap - edge;
    const up = below < 140 && above > below;
    const maxHeight = Math.max(80, Math.min(280, up ? above : below));
    setPos({ left, top: up ? r.top - gap : r.bottom + gap, width, maxHeight, up });
  }, []);

  const closeMenu = useCallback((focusBtn = false) => {
    setOpen(false);
    if (focusBtn) btnRef.current?.focus();
  }, []);

  const openMenu = useCallback(() => {
    if (disabled) return;
    setActive(Math.max(0, options.findIndex((o) => o.value === value)));
    setOpen(true);
  }, [disabled, options, value]);

  const choose = useCallback(
    (next: string) => {
      onChange(next);
      closeMenu(true);
    },
    [onChange, closeMenu],
  );

  // 打开期间：定位 + 跟随滚动/窗口尺寸变化（设置面板内部滚动也要跟上）
  useLayoutEffect(() => {
    if (!open) return;
    place();
    const onScroll = () => place();
    const onResize = () => place();
    window.addEventListener("resize", onResize);
    document.addEventListener("scroll", onScroll, true);
    return () => {
      window.removeEventListener("resize", onResize);
      document.removeEventListener("scroll", onScroll, true);
    };
  }, [open, place]);

  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => {
      const t = e.target as Node | null;
      if (!t) return;
      if (popRef.current?.contains(t) || btnRef.current?.contains(t)) return;
      setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        // capture + stopPropagation：这一次 Esc 只关下拉，不关设置面板
        e.preventDefault();
        e.stopPropagation();
        closeMenu(true);
        return;
      }
      if (e.key === "ArrowDown" || e.key === "ArrowUp") {
        e.preventDefault();
        e.stopPropagation();
        const n = options.length;
        if (!n) return;
        setActive((i) =>
          e.key === "ArrowDown" ? (i + 1) % n : (i - 1 + n) % n,
        );
        return;
      }
      if (e.key === "Home" || e.key === "End") {
        e.preventDefault();
        e.stopPropagation();
        setActive(e.key === "Home" ? 0 : options.length - 1);
        return;
      }
      if (e.key === "Enter" || e.key === " " || e.key === "Spacebar") {
        e.preventDefault();
        e.stopPropagation();
        const opt = options[Math.max(0, Math.min(active, options.length - 1))];
        if (opt) choose(opt.value);
        return;
      }
      if (e.key === "Tab") setOpen(false);
    };
    document.addEventListener("mousedown", onDown, true);
    document.addEventListener("keydown", onKey, true);
    return () => {
      document.removeEventListener("mousedown", onDown, true);
      document.removeEventListener("keydown", onKey, true);
    };
  }, [open, options, active, choose, closeMenu]);

  return (
    <>
      <button
        ref={btnRef}
        type="button"
        className="set-dd"
        role="combobox"
        aria-haspopup="listbox"
        aria-expanded={open}
        aria-controls={open ? listId : undefined}
        aria-activedescendant={open ? optionId(active) : undefined}
        aria-label={label}
        disabled={disabled}
        onClick={() => (open ? closeMenu() : openMenu())}
        onKeyDown={(e) => {
          if (!open && (e.key === "ArrowDown" || e.key === "ArrowUp")) {
            e.preventDefault();
            openMenu();
          }
        }}
      >
        <span className="set-dd-val">{current?.label ?? ""}</span>
        <IcoChevron className="set-dd-chev" size={14} strokeWidth={2} aria-hidden />
      </button>
      {open &&
        pos &&
        createPortal(
          <div
            ref={popRef}
            id={listId}
            className="set-dd-pop"
            role="listbox"
            aria-label={label}
            style={{
              left: pos.left,
              top: pos.top,
              width: pos.width,
              maxHeight: pos.maxHeight,
              // 向上翻转时以触发器上缘为基准整体上移
              transform: pos.up ? "translateY(-100%)" : undefined,
            }}
          >
            {options.map((o, i) => (
              <div
                key={o.value}
                id={optionId(i)}
                role="option"
                aria-selected={o.value === value}
                tabIndex={-1}
                className={
                  "set-dd-opt" +
                  (i === active ? " active" : "") +
                  (o.value === value ? " selected" : "")
                }
                onMouseDown={(e) => e.preventDefault()}
                onMouseEnter={() => setActive(i)}
                onClick={() => choose(o.value)}
              >
                <span className="set-dd-opt-l">{o.label}</span>
                {o.value === value && (
                  <IcoCheck className="set-dd-opt-check" size={14} strokeWidth={2.4} aria-hidden />
                )}
              </div>
            ))}
          </div>,
          document.body,
        )}
    </>
  );
}

export function SettingsPanel({
  onClose,
  onLogout,
  onLogin,
  loggedIn = true,
  settings,
  onSettings,
  initialTab,
  theme,
}: {
  onClose: () => void;
  /** [lc-1886] 打开时默认选中的标签（如从侧栏用户行点进来直接落在「账号」）。 */
  initialTab?: SetTabKey;
  /** 退出登录：由 App 负责清会话与切页（面板只发意图，不自己改全局状态） */
  onLogout: () => void;
  /** [lc-1623] 去飞牛登录页：飞牛未登录（游客态）时面板给「登录飞牛」入口。
   *  BGM 与飞牛已解耦，此入口只影响飞牛侧。 */
  onLogin?: () => void;
  /** [lc-1623] 飞牛是否已登录（游客态 = false）：账号区据此显示「登录飞牛」而非「退出登录」。 */
  loggedIn?: boolean;
  /** 设置项（App 持有：轮播 Logo / 性能模式都要在面板外生效） */
  settings: AppSettings;
  onSettings: (patch: Partial<AppSettings>) => void | Promise<void>;
  /** [mesh-bg] 当前主题：动态底色预览要按主题选色板（与主背景同源，不能各算一套） */
  theme?: "light" | "dark";
}) {
  /* [mesh-bg] 预览用的配色：与主背景共用 resolveMeshPalette（同源，避免预览与实际不一致）。
     theme 缺省时回落到 DOM 上的真实主题 —— 面板可能被独立渲染（如测试/未来复用到别处）。 */
  const meshTheme: "light" | "dark" =
    theme ?? (typeof document !== "undefined" && document.documentElement.getAttribute("data-theme") === "dark" ? "dark" : "light");
  const previewPalette = resolveMeshPalette(
    settings.meshBgPreset ?? MESH_DEFAULT_PRESET,
    meshTheme,
    settings.meshBgColors ?? MESH_DEFAULT_COLORS,
  );
  type Stats = { bytes: number; files: number; limitMb: number; dir: string };
  const [stats, setStats] = useState<Stats | null>(null);
  const [busy, setBusy] = useState(false);
  const [note, setNote] = useState("");
  const [ver, setVer] = useState("4.0.0");
  const [user, setUser] = useState("");
  const [server, setServer] = useState("");
  const [confirmLogout, setConfirmLogout] = useState(false);
  // [lc-2091] 关闭更新提醒的二次确认浮层（玻璃 .close-ask，替代原生 window.confirm）
  const [confirmUpdateOff, setConfirmUpdateOff] = useState(false);
  // [lc-2217] 短剧 18+ 站源：默认关；开启要过二次确认浮层并手动输入确认语
  const [adultOn, setAdultOn] = useState(adultSourcesEnabled);
  const [adultAsk, setAdultAsk] = useState(false);
  const [adultText, setAdultText] = useState("");
  const adultOk = adultText.trim() === ADULT_SOURCES_PHRASE;
  const enableAdult = () => {
    if (!adultOk) return;
    setAdultSourcesEnabled(true);
    setAdultOn(true);
    setAdultAsk(false);
    setAdultText("");
  };
  // [lc-1607] 设置 → 关于 → 免责声明：打开只读态弹窗（只有「关闭」）
  const [showDisclaimer, setShowDisclaimer] = useState(false);
  // 关闭动画：先挂 class 让遮罩淡出 + 卡片缩下沉，动画走完再真正卸载
  const [closing, setClosing] = useState(false);
  const requestClose = useCallback(() => {
    if (closing) return;
    setClosing(true);
    window.setTimeout(onClose, DUR.tap); // 与 .set-mask-closing 的动画时长对齐
  }, [closing, onClose]);
  const [autostart, setAutostart] = useState(
    () => localStorage.getItem("fntv-autostart") === "1",
  );

  /* [liquid-theme] 主题切换音效试听：实例**懒创建**（首次点试听时，处于用户手势内），
     用完保留复用，卸载时 dispose。音量跟随当前设置实时同步。 */
  const auditionRef = useRef<LiquidAudio | null>(null);
  const audition = (stage: "pour" | "impact" | "rise" | "settle", direction: "darken" | "lighten") => {
    if (!auditionRef.current) {
      auditionRef.current = createLiquidAudio({ volume: settings.themeSoundVolume ?? 0.45 });
    }
    const a = auditionRef.current;
    a.setVolume(settings.themeSoundVolume ?? 0.45);
    a.setMuted(false);
    auditionLiquidStage(a, stage, direction);
  };
  useEffect(
    () => () => {
      auditionRef.current?.dispose();
      auditionRef.current = null;
    },
    [],
  );

  /* ── 标签分类 ──
     只做布局状态，不参与任何设置真值；切换标签不会触发任何 invoke。
     桌面宽窗为左侧竖向标签，窄窗由 CSS 改为顶部横向可滚动标签（同一套 DOM）。 */
  const [tab, setTab] = useState<SetTabKey>(initialTab ?? "general");
  const tabsRef = useRef<HTMLDivElement | null>(null);
  const paneRef = useRef<HTMLDivElement | null>(null);

  // 切标签后内容区回到顶部：否则从长页面（手柄/更新）切到短页面会停在半空
  useEffect(() => {
    paneRef.current?.scrollTo({ top: 0 });
  }, [tab]);

  /** 标签栏键盘导航（WAI-ARIA tabs 模式）：←/→/↑/↓ 循环、Home/End 跳首尾。
   *  竖向与横向布局共用同一套按键，避免窗口变窄后键盘失效。 */
  const onTabKeyDown = (e: React.KeyboardEvent<HTMLDivElement>) => {
    const idx = SET_TABS.findIndex((t) => t.key === tab);
    let next = -1;
    if (e.key === "ArrowRight" || e.key === "ArrowDown") next = (idx + 1) % SET_TABS.length;
    else if (e.key === "ArrowLeft" || e.key === "ArrowUp")
      next = (idx - 1 + SET_TABS.length) % SET_TABS.length;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = SET_TABS.length - 1;
    if (next < 0) return;
    e.preventDefault();
    e.stopPropagation();
    setTab(SET_TABS[next].key);
    const btns = tabsRef.current?.querySelectorAll<HTMLButtonElement>(".set-tab");
    btns?.[next]?.focus();
  };

  /* ── 手柄 ──
     配置真值在 Rust（get_settings / set_settings 的 gamepad* 字段），
     死区/阈值/长按连跳也由 Rust 侧消费；前端只负责编辑与显示。
     连接状态由 `gamepad-status` 事件刷新，初始化调 `gamepad_status`。 */
  const padEnabled = settings.gamepadEnabled ?? GAMEPAD_DEFAULTS.enabled;
  const padValues = {
    stickDeadzone: settings.gamepadDeadzone ?? GAMEPAD_DEFAULTS.stickDeadzone,
    directionThreshold:
      settings.gamepadDirectionThreshold ?? GAMEPAD_DEFAULTS.directionThreshold,
    repeatDelay: settings.gamepadRepeatDelay ?? GAMEPAD_DEFAULTS.repeatDelay,
    repeatInterval: settings.gamepadRepeatInterval ?? GAMEPAD_DEFAULTS.repeatInterval,
  } as const;
  const PAD_SETTING_FIELD = {
    stickDeadzone: "gamepadDeadzone",
    directionThreshold: "gamepadDirectionThreshold",
    repeatDelay: "gamepadRepeatDelay",
    repeatInterval: "gamepadRepeatInterval",
  } as const;

  const [padConn, setPadConn] = useState<{ connected: boolean; name: string }>({
    connected: false,
    name: "",
  });

  useEffect(() => {
    let un: (() => void) | undefined;
    void fetchGamepadStatus().then(setPadConn);
    listen<GamepadStatusPayload>("gamepad-status", (e) => {
      setPadConn({
        connected: !!e.payload?.connected,
        name: String(e.payload?.name ?? ""),
      });
    })
      .then((f) => {
        un = f;
      })
      .catch(() => {});
    return () => un?.();
  }, []);

  const detectPad = async () => {
    setPadConn(await detectGamepad());
  };

  const setPadNum = (
    key: keyof typeof PAD_SETTING_FIELD,
    value: number,
  ) => {
    onSettings({ [PAD_SETTING_FIELD[key]]: value } as Partial<AppSettings>);
  };

  /* ── [player] 播放器选择 ──
     playerKind: 真值在 settings（App 持有、set_settings 落盘）；默认 mpv（随包自带）。
     potPath   : 路径输入框的本地草稿；settings 回来/保存成功后再同步（输入过程中不回写）。
     potStatus : 探测/校验结果提示（已找到 / 路径无效 / 未安装）。
     留空是合法状态 —— 后端在起播时自动探测常见安装路径。 */
  const playerKind = settings.playerKind ?? "mpv";
  const [potPath, setPotPath] = useState(() => settings.potplayerPath ?? "");
  const [potStatus, setPotStatus] = useState<{
    tone: "ok" | "err" | "dim";
    text: string;
  } | null>(null);
  const [potBusy, setPotBusy] = useState(false);
  /** [lc-1799] 浏览按钮统一实现：系统文件选择器选 .exe，取消返回 null。 */
  const browseExe = async (): Promise<string | null> => {
    const picked = await openFileDialog({
      multiple: false,
      title: "选择可执行文件",
      filters: [{ name: "可执行文件", extensions: ["exe"] }],
    });
    if (typeof picked === "string" && picked.trim()) return picked.trim();
    return null;
  };
  /* [lc-1798] 本机 mpv 路径（与 PotPlayer 同款：留空自动探测 + 探测/校验按钮 + 状态行）。 */
  const [mpvLocalPath, setMpvLocalPath] = useState(() => settings.mpvPath ?? "");
  const [mpvStatus, setMpvStatus] = useState<{ tone: "ok" | "err" | "dim"; text: string } | null>(null);
  const [mpvBusy, setMpvBusy] = useState(false);
  /* [lc-1802] 着色器（与播放器菜单同预设；默认空=不着色器；播放中设置实时生效）。 */
  const [shaderPreset, setShaderPreset] = useState("");
  const [shaderCustom, setShaderCustom] = useState(false);
  const [shaderNote, setShaderNote] = useState("");
  const [shaderChain, setShaderChain] = useState("");
  const [guideOpen, setGuideOpen] = useState(false);
  const shaderLoaded = useRef(false);
  useEffect(() => {
    if (shaderLoaded.current) return;
    shaderLoaded.current = true;
    invoke<{ preset?: string; custom?: boolean; raw?: string }>("shader_settings_get")
      .then((r) => {
        setShaderPreset(r?.preset ?? "");
        setShaderCustom(!!r?.custom);
        setShaderChain(r?.raw ?? "");
      })
      .catch(() => {});
  }, []);

  const setShader = async (preset: string) => {
    setShaderPreset(preset);
    setShaderCustom(false);
    try {
      const r = await invoke<{ applied: boolean; chain?: string }>("shader_settings_set", { preset });
      if (typeof r?.chain === "string") setShaderChain(r.chain);
      setShaderNote(
        preset === ""
          ? "已关闭着色器（恢复默认）" + (r?.applied ? "，本次播放已生效" : "")
          : "着色器已保存" + (r?.applied ? "，本次播放已生效" : "（下次播放生效）"),
      );
    } catch (e) {
      setShaderNote(String(e));
    }
  };
  // [lc-2014/2015] 画面预设入口已在设置页与播放器菜单两处全部移除；
  // 着色器/超分/补帧各走自己的入口（面板下拉 / 播放器菜单 AI增强）。
  useEffect(() => {
    setMpvLocalPath(settings.mpvPath ?? "");
  }, [settings.mpvPath]);

  const detectMpvLocal = async () => {
    setMpvBusy(true);
    setMpvStatus(null);
    try {
      const r = await invoke<{ path?: string }>("detect_mpv_local");
      const p = (r?.path ?? "").trim();
      if (!p) {
        setMpvStatus({ tone: "err", text: "未探测到本机 mpv（可手动填写 mpv.exe 完整路径）" });
        return;
      }
      setMpvLocalPath(p);
      onSettings({ mpvPath: p });
      setMpvStatus({ tone: "ok", text: `已定位：${p}` });
    } catch (e) {
      setMpvStatus({ tone: "err", text: String(e) });
    } finally {
      setMpvBusy(false);
    }
  };

  const validateMpvLocal = async () => {
    setMpvBusy(true);
    setMpvStatus(null);
    try {
      const t = mpvLocalPath.trim();
      if (!t) {
        onSettings({ mpvPath: "" });
        setMpvStatus({ tone: "dim", text: "已保存：留空 = 起播时自动探测常见安装路径" });
        return;
      }
      const r = await invoke<{ valid: boolean; resolved: string }>("validate_mpv_local_path", { path: t });
      if (r?.valid && r.resolved) {
        setMpvLocalPath(r.resolved);
        onSettings({ mpvPath: r.resolved });
        setMpvStatus({ tone: "ok", text: `路径有效：${r.resolved}` });
      } else {
        setMpvStatus({ tone: "err", text: `无效路径：${t}（需为已存在的 mpv.exe）` });
      }
    } catch (e) {
      setMpvStatus({ tone: "err", text: String(e) });
    } finally {
      setMpvBusy(false);
    }
  };

  useEffect(() => {
    setPotPath(settings.potplayerPath ?? "");
  }, [settings.potplayerPath]);

  /** 切换播放器：立即落盘（与面板其它设置同一条 set_settings 流程）。
   * [lc-1794] 三选：mpv（随包）/ mpv-local（本机安装，自动检测，兼容问题不修）/ potplayer。 */
  const choosePlayer = (v: string) => {
    const kind = v === "potplayer" ? "potplayer" : v === "mpv-local" ? "mpv-local" : "mpv";
    setPotStatus(null);
    onSettings({ playerKind: kind });
  };

  /** 自动探测本机 PotPlayer：命中则回填并保存，未命中提示「未安装」。 */
  const detectPot = async () => {
    setPotBusy(true);
    setPotStatus(null);
    try {
      const r = await invoke<{ path?: string }>("detect_potplayer");
      const p = (r?.path ?? "").trim();
      if (p) {
        setPotPath(p);
        setPotStatus({ tone: "ok", text: `已找到：${p}` });
        onSettings({ playerKind: "potplayer", potplayerPath: p });
      } else {
        setPotStatus({
          tone: "err",
          text: "未安装（未在常见安装路径找到 PotPlayer）",
        });
      }
    } catch (e) {
      setPotStatus({ tone: "err", text: String(e) });
    } finally {
      setPotBusy(false);
    }
  };

  /** 校验路径：save=true 时通过后落盘（用于失焦保存）。空路径不校验，按「自动探测」处理。 */
  const validatePot = async (save: boolean, overridePath?: string) => {
    const p = (overridePath ?? potPath).trim();
    if (!p) {
      setPotStatus({
        tone: "dim",
        text: "路径为空：播放时将自动探测常见安装路径",
      });
      if (save && (settings.potplayerPath ?? "")) onSettings({ potplayerPath: "" });
      return;
    }
    setPotBusy(true);
    setPotStatus(null);
    try {
      const r = await invoke<{ valid?: boolean; resolved?: string }>(
        "validate_potplayer_path",
        { path: p },
      );
      if (r?.valid) {
        const resolved = (r.resolved || p).trim();
        setPotPath(resolved);
        setPotStatus({ tone: "ok", text: `已找到：${resolved}` });
        if (save && resolved !== (settings.potplayerPath ?? "")) {
          onSettings({ potplayerPath: resolved });
        }
      } else {
        setPotStatus({
          tone: "err",
          text: "路径无效（必须指向已存在的 .exe 文件）",
        });
      }
    } catch (e) {
      setPotStatus({ tone: "err", text: String(e) });
    } finally {
      setPotBusy(false);
    }
  };

  /* ── [更新与维护] 状态 ──
     upd        : 最近一次 update_check 结果（模块级缓存，重开面板可恢复）
     downloaded : 全量安装包下载完成后的 { path, size }
     progress   : update-progress / patch-progress 事件的最新进度
     phase      : 当前操作阶段，用来决定按钮/禁用态 */
  const [appMeta, setAppMeta] = useState<AppInfo | null>(null);
  /* [webview2] Windows 运行时状态：应用能启动但运行时缺失/过旧时，「关于」页给下载入口。
     注意：运行时**完全缺失**时应用通常根本起不来，那时只能靠根目录的
     `安装WebView2.cmd`（tools/ensure-webview2.ps1）兜底，见 README。 */
  const [wv2, setWv2] = useState<Webview2Status | null>(null);
  const [wv2Busy, setWv2Busy] = useState(false);
  const [wv2Err, setWv2Err] = useState("");
  const checkWebview2 = useCallback(async () => {
    setWv2Busy(true);
    setWv2Err("");
    try {
      setWv2(await invoke<Webview2Status>("check_webview2"));
    } catch (e) {
      setWv2Err(String(e));
    } finally {
      setWv2Busy(false);
    }
  }, []);
  const initMgr = updateManager.getState();
  const [upd, setUpd] = useState<UpdateCheckResult | null>(() => lastCheck ?? initMgr.checkInfo);
  const [updChecking, setUpdChecking] = useState(false);
  const [updError, setUpdError] = useState("");
  const [downloading, setDownloading] = useState(() => initMgr.phase === "downloading");
  const [downloaded, setDownloaded] = useState<UpdateDownloadResult | null>(() =>
    initMgr.downloaded
      ? { path: initMgr.downloaded.path, size: initMgr.downloaded.size }
      : lastDownload,
  );
  const [applying, setApplying] = useState(false);
  const [patchApplied, setPatchApplied] = useState(false);
  const [progress, setProgress] = useState<{ percent: number; message: string; speed: number } | null>(
    () => (initMgr.phase === "downloading" ? initMgr.progress : null),
  );
  const [showNotes, setShowNotes] = useState(false);
  // 「检测源」探测结果与冷却
  const [probe, setProbe] = useState<UpdateProbeReport | null>(null);
  const [probeBusy, setProbeBusy] = useState(false);
  const [probeError, setProbeError] = useState("");
  const [probeCooldown, setProbeCooldown] = useState(0);
  const [probeCopied, setProbeCopied] = useState(false);
  // 「取消」是用户主动发起的：此后 update_download 的 reject 不再当成错误展示
  const cancelRequested = useRef(false);

  const updBusy = updChecking || downloading || applying;

  const checkUpdate = useCallback(async () => {
    setUpdChecking(true);
    setUpdError("");
    setProgress(null);
    setDownloaded(null);
    lastDownload = null;
    setPatchApplied(false);
    setShowNotes(false);
    try {
      const raw = await invoke<unknown>("update_check");
      const r = normalizeCheck(raw);
      updateManager.syncFromCheck(r);
      lastCheck = r;
      setUpd(r);
      if (r.hasUpdate && r.updateType === "full" && r.cachedDownload?.path) {
        lastDownload = r.cachedDownload;
        setDownloaded(r.cachedDownload);
      }
      // 命中热补丁时再取一次 patch_check 的权威说明（失败不影响主流程）
      if (r.hasUpdate && r.updateType === "hotfix") {
        try {
          const p = await invoke<PatchCheckResult>("patch_check");
          if (p?.hasPatch && p.notes) {
            const merged = { ...r, notes: asText(p.notes), latestVersion: asText(p.version) || r.latestVersion };
            lastCheck = merged;
            setUpd(merged);
          }
        } catch {
          /* patch_check 可选：以 update_check 的 notes 为准 */
        }
      }
    } catch (e) {
      lastCheck = null;
      setUpd(null);
      setUpdError(String(e));
    } finally {
      setUpdChecking(false);
    }
  }, []);

  const downloadUpdate = useCallback(async () => {
    if (!upd) return;
    cancelRequested.current = false;
    setDownloading(true);
    setUpdError("");
    setProgress({ percent: 0, message: "准备下载…", speed: 0 });
    try {
      const r = await updateManager.startDownload(upd, { background: false });
      lastDownload = r;
      setDownloaded(r);
      setProgress({ percent: 100, message: "下载完成", speed: 0 });
    } catch (e) {
      if (!cancelRequested.current) setUpdError(String(e));
      else setProgress(null);
    } finally {
      setDownloading(false);
    }
  }, [upd]);

  const cancelDownload = useCallback(async () => {
    cancelRequested.current = true;
    setProgress((p) => (p ? { ...p, message: "正在取消…" } : p));
    try {
      await updateManager.cancelDownload(upd?.latestVersion);
      setDownloading(false);
      setProgress(null);
    } catch (e) {
      setUpdError(String(e));
    }
  }, [upd?.latestVersion]);

  const applyPatch = useCallback(async () => {
    if (!upd) return;
    setApplying(true);
    setUpdError("");
    setProgress({ percent: 0, message: "正在应用补丁…", speed: 0 });
    try {
      const r = await invoke<{ applied: boolean }>("patch_apply", {
        version: upd.latestVersion,
      });
      setPatchApplied(Boolean(r?.applied));
      if (!r?.applied) setUpdError("补丁未应用（后端返回 applied=false）");
      else setProgress(null);
    } catch (e) {
      setUpdError(String(e));
    } finally {
      setApplying(false);
    }
  }, [upd]);

  const rollbackPatch = useCallback(async () => {
    setUpdError("");
    try {
      await invoke("patch_rollback");
      setPatchApplied(false);
    } catch (e) {
      setUpdError(String(e));
    }
  }, []);

  const installUpdate = useCallback(async () => {
    if (!downloaded?.path) return;
    setApplying(true);
    setUpdError("");
    try {
      await invoke("update_install", { path: downloaded.path });
    } catch (e) {
      setUpdError(String(e));
    } finally {
      setApplying(false);
    }
  }, [downloaded]);

  /* [更新与维护] 检测源：只做探测（不改更新状态），每源 30s 冷却由后端保证。 */
  const runProbe = useCallback(async () => {
    if (probeBusy || probeCooldown > 0) return;
    setProbeBusy(true);
    setProbeError("");
    setProbeCopied(false);
    try {
      const r = await invoke<UpdateProbeReport>("update_source_probe");
      setProbe(r);
      setProbeCooldown(Math.max(30, r?.cooldownRemaining ?? 0));
    } catch (e) {
      setProbeError(String(e));
    } finally {
      setProbeBusy(false);
    }
  }, [probeBusy, probeCooldown]);

  useEffect(() => {
    if (probeCooldown <= 0) return;
    const t = window.setInterval(() => {
      setProbeCooldown((v) => (v > 0 ? v - 1 : 0));
    }, 1000);
    return () => window.clearInterval(t);
  }, [probeCooldown > 0]);

  const copyProbe = useCallback(async () => {
    if (!probe) return;
    const text = probe.items
      .map((i) =>
        i.skipped
          ? `${i.label}: 冷却中（剩余 ${i.cooldownRemaining}s）`
          : `${i.label}: ${i.ok ? "正常" : "失败"}${i.status ? ` HTTP ${i.status}` : ""} · ${i.elapsedMs}ms` +
            (i.version ? ` · 版本 ${i.version}` : "") +
            (i.error ? ` · ${i.error}` : ""),
      )
      .join("\n");
    try {
      await navigator.clipboard.writeText(text);
      setProbeCopied(true);
      window.setTimeout(() => setProbeCopied(false), 1800);
    } catch (e) {
      setProbeError(`复制失败: ${String(e)}`);
    }
  }, [probe]);

  const refresh = useCallback(() => {
    invoke<Stats>("cache_stats")
      .then(setStats)
      .catch((e) => setNote(String(e)));
  }, []);

  useEffect(() => {
    refresh();
    getVersion().then(setVer).catch(() => {});
    invoke<Config>("get_config")
      .then((c) => {
        setUser(c.username);
        setServer(c.server);
      })
      .catch(() => {});
    // [更新与维护] app_info：拿到就用（description/repoUrl 为空时回退占位常量）
    invoke<AppInfo>("app_info")
      .then((info) => {
        setAppMeta(info);
        if (info?.version) setVer(info.version);
      })
      .catch(() => {});
    // [webview2] 只读检测（注册表/目录），开销可忽略；缺失时「关于」页显示下载入口
    void checkWebview2();
    const h = (e: KeyboardEvent) => {
      // [lc-1607] 免责声明弹窗打开时，Esc 归它（只关弹窗，不连设置面板一起关）
      if (e.key === "Escape" && !showDisclaimer) requestClose();
    };
    window.addEventListener("keydown", h);
    return () => window.removeEventListener("keydown", h);
  }, [requestClose, refresh, showDisclaimer, checkWebview2]);

  /* [更新与维护] 同步全局更新调度器状态（含后台下载进度与就绪包）+ 监听热补丁 patch-progress。 */
  useEffect(() => {
    const syncMgr = (st: UpdateRuntimeState) => {
      if (st.checkInfo) {
        lastCheck = st.checkInfo;
        setUpd((prev) => prev ?? st.checkInfo);
      }
      if (st.phase === "downloading") {
        setDownloading(true);
        if (st.progress) setProgress(st.progress);
      } else {
        setDownloading(false);
        if (st.downloaded) {
          const dl = { path: st.downloaded.path, size: st.downloaded.size };
          lastDownload = dl;
          setDownloaded(dl);
          setProgress({ percent: 100, message: "安装包已就绪", speed: 0 });
        } else if (st.phase === "idle") {
          setDownloaded((cur) => {
            if (!cur) return cur;
            lastDownload = null;
            return null;
          });
        }
      }
    };
    syncMgr(updateManager.getState());
    const unsub = updateManager.subscribe(syncMgr);

    const onPatchProgress = (e: { payload: unknown }) => {
      const p = (e.payload ?? {}) as Partial<UpdateProgress> & Record<string, unknown>;
      let percent = Number(p.percent);
      if (!Number.isFinite(percent)) {
        const loaded = Number(p.loaded);
        const total = Number(p.total);
        percent = Number.isFinite(loaded) && Number.isFinite(total) && total > 0 ? (loaded / total) * 100 : 0;
      }
      percent = Math.max(0, Math.min(100, percent));
      const message = asText(p.message ?? p.phase);
      const speed = Number(p.speed);
      setProgress({
        percent,
        message,
        speed: Number.isFinite(speed) && speed > 0 ? speed : 0,
      });
    };
    const u2 = listen("patch-progress", onPatchProgress);
    return () => {
      unsub();
      u2.then((f) => f()).catch(() => {});
    };
  }, []);

  const setLimit = async (mb: number) => {
    setBusy(true);
    setNote("");
    try {
      const r = await invoke<Stats>("cache_set_limit", { limitMb: mb });
      setStats(r);
      setNote(mb === 0 ? "已设为不限制" : `上限已设为 ${fmtSize(mb * 1024 * 1024)}`);
    } catch (e) {
      setNote(String(e));
    } finally {
      setBusy(false);
    }
  };

  const clearCache = async () => {
    setBusy(true);
    setNote("");
    try {
      const r = await invoke<Stats>("cache_clear");
      setStats(r);
      setNote("缓存已清理（内存 + 磁盘）");
    } catch (e) {
      setNote(String(e));
    } finally {
      setBusy(false);
    }
  };

  /* [lc-1561] 自建弹幕接口（danmu_api）：地址多行输入 + 连通测试。
     保存走 onSettings → Rust 侧落盘后**立即**桥给 Node 客户端并同步 Lua 闸门，
     所以改完不必重启应用重启 mpv。地址非敏感，明文回填（对齐主仓库：地址不写进 conf）。 */
  const [dmBases, setDmBases] = useState(
    () => (settings.danmuApiBases || []).join("\n"),
  );
  const [dmNote, setDmNote] = useState("");
  /* [lc-2358] Pixiv 登录凭据（每用户自带 cookie；留空则只用无需登录的功能） */
  const [pixivCookie, setPixivCookie] = useState(() => settings.pixivCookie ?? "");
  const [pixivNote, setPixivNote] = useState("");
  /* [lc-2362] Pixiv 专用代理（只影响 pixiv 请求） */
  const [pixivProxy, setPixivProxy] = useState(() => settings.pixivProxy ?? "");
  const [pixivTestBusy, setPixivTestBusy] = useState(false);
  const [pixivTestResult, setPixivTestResult] = useState<{
    ok: boolean; ms: number; items?: number; error?: string; via: string; proxy: string;
  } | null>(null);
  const [dmTesting, setDmTesting] = useState(false);

  /* [lc-1780] 弹弹play 兼容源（外置 danmaku-api-sources.json）：mpv 侧 dandanplay.lua
     同读这份文件（首个启用的为默认源，失败轮换）。全量读写走 danmaku_sources_get/set，
     每次变更即时保存；mpv 会话缓存列表，重启播放器后生效。 */
  type DdSource = { name: string; baseUrl: string; enabled: boolean };
  const [ddSources, setDdSources] = useState<DdSource[]>([]);
  const [ddNewName, setDdNewName] = useState("");
  const [ddNewUrl, setDdNewUrl] = useState("");
  const [ddCredId, setDdCredId] = useState("");
  const [ddCredSecret, setDdCredSecret] = useState("");
  // [lc-2166] ddFallbackBelow（兜底阈值）已随「三源全拉」退役删除
  /* [lc-1789] 字幕源添加区 + 自定义密钥输入（值不回填，仅 Set 状态回显） */
  const [subKeyId, setSubKeyId] = useState("");
  const [subKeyOsub, setSubKeyOsub] = useState("");
  // [lc-1792] 固定五行布局：按 kind 取启停（缺省 true），开关写回 JSON 全量
  const subEnabled = (kind: string) => subSources.find((x) => x.kind === kind)?.enabled ?? true;
  const toggleSub = (kind: string) => {
    const FIXED: SubSource[] = [
      { kind: "xunlei", name: "迅雷", token: "", useBuiltin: false, enabled: true },
      { kind: "assrt", name: "assrt.net", token: "", useBuiltin: true, enabled: true },
      { kind: "opensubtitles", name: "OpenSubtitles", token: "", useBuiltin: true, enabled: true },
      { kind: "acgrip", name: "ACG 论坛", token: "", useBuiltin: false, enabled: true },
      { kind: "subhd", name: "SubHD", token: "", useBuiltin: false, enabled: true },
      // [lc-2230] 光鸭匿名源（无需账号，按番号匹配）
      { kind: "guangya", name: "光鸭（匿名）", token: "", useBuiltin: false, enabled: true },
    ];
    const cur = new Map(subSources.map((x) => [x.kind, x]));
    const next = FIXED.map((f) => {
      const c = cur.get(f.kind);
      return c ? { ...c, enabled: f.kind === kind ? !c.enabled : c.enabled } : { ...f, enabled: f.kind === kind ? false : true };
    });
    setSubSources(next);
    void saveSubSources(next);
  };
  const [acgUser, setAcgUser] = useState("");
  const [acgPass, setAcgPass] = useState("");
  const [sbEmail, setSbEmail] = useState("");
  const [sbPass, setSbPass] = useState("");
  // [lc-1793] 行右侧凭证按钮的展开态（同一时间只展开一行）
  const [credOpen, setCredOpen] = useState<"assrt" | "osub" | "acg" | "subhd" | null>(null);
  const [ddNote, setDdNote] = useState("");
  const ddLoaded = useRef(false);

  const saveDdSources = async (list: DdSource[]) => {
    try {
      await invoke("danmaku_sources_set", { sources: list });
      setDdNote(`已保存 ${list.length} 条（重启播放器生效）`);
    } catch (e) {
      setDdNote(String(e));
    }
  };

  const addDdSource = async () => {
    const url = ddNewUrl.trim().replace(/\/+$/, "");
    if (!url) return;
    if (!/^https?:\/\//.test(url)) {
      setDdNote("地址必须以 http(s):// 开头");
      return;
    }
    if (ddSources.some((s) => s.baseUrl === url)) {
      setDdNote("该地址已在列表中");
      return;
    }
    if (ddSources.length >= 12) {
      setDdNote("最多 12 条");
      return;
    }
    const next = [...ddSources, { name: ddNewName.trim() || url, baseUrl: url, enabled: true }];
    setDdSources(next);
    setDdNewName("");
    setDdNewUrl("");
    await saveDdSources(next);
  };

  useEffect(() => {
    if (ddLoaded.current) return;
    ddLoaded.current = true;
    invoke<{ sources: DdSource[] }>("danmaku_sources_get")
      .then((r) => {
        if (Array.isArray(r?.sources)) setDdSources(r.sources);
      })
      .catch((e) => setDdNote(String(e)));
  }, []);

  // [lc-2166] 兜底阈值回填 effect 已随「三源全拉」退役删除

  /* [lc-1781] 字幕源（subtitle-sources.json）：kind ∈ xunlei/assrt/opensubtitles。
     mpv 侧 sub-assrt.lua 同读这份文件扇出搜索；迅雷无需 token。 */
  type SubSource = { kind: string; name: string; token: string; useBuiltin: boolean; enabled: boolean };
  const [subSources, setSubSources] = useState<SubSource[]>([]);
  const [subNote, setSubNote] = useState("");
  const subLoaded = useRef(false);

  const saveSubSources = async (list: SubSource[]) => {
    try {
      await invoke("subtitle_sources_set", { sources: list });
      setSubNote(`已保存 ${list.length} 条`);
    } catch (e) {
      setSubNote(String(e));
    }
  };

  useEffect(() => {
    if (subLoaded.current) return;
    subLoaded.current = true;
    invoke<{ sources: SubSource[] }>("subtitle_sources_get")
      .then((r) => {
        if (Array.isArray(r?.sources)) setSubSources(r.sources);
      })
      .catch((e) => setSubNote(String(e)));
  }, []);

  /* [danmaku-diagnose] 手动诊断：一次后端调用返回全部检查项，前端只展示。
     关键词留空 = 后端优先用当前播放标题，取不到再用内置测试词。 */
  const [diagKeyword, setDiagKeyword] = useState("");
  const [diagRunning, setDiagRunning] = useState(false);
  const [diagResult, setDiagResult] = useState<DiagResult | null>(null);
  const [diagError, setDiagError] = useState("");
  const [diagCopied, setDiagCopied] = useState(false);

  /* [lc-2348] 弹幕屏蔽：类型（top/bottom/scroll/reverse/advanced/color）+ 屏蔽词。
     真源是 uosc_danmaku 目录下的两个文件（MPV 侧 parse.lua 直接读，Ctrl+K 快捷键菜单
     写的是同一个 danmaku_block_types.json），这里不另立配置项，只做文件的读写入口。
     注意屏蔽词是 **Lua pattern** 不是正则：`%d` 而非 `\d`，不支持 `\b`/`(?=)`/`{n,m}`。 */
  type FilterState = {
    blockTypes: string[];
    availableTypes: string[];
    blacklist: string[];
  };
  const BLOCK_TYPE_LABELS: Record<string, string> = {
    scroll: "滚动弹幕",
    top: "顶部弹幕",
    bottom: "底部弹幕",
    reverse: "逆向弹幕",
    advanced: "高级弹幕",
    color: "彩色弹幕",
  };
  const [filterState, setFilterState] = useState<FilterState | null>(null);
  const [filterText, setFilterText] = useState("");
  const [filterNote, setFilterNote] = useState("");
  const [filterBusy, setFilterBusy] = useState(false);

  const loadFilter = async () => {
    try {
      const r = await invoke<FilterState & { ok: boolean }>("danmaku_filter_get");
      setFilterState({
        blockTypes: r.blockTypes ?? [],
        availableTypes: r.availableTypes ?? [],
        blacklist: r.blacklist ?? [],
      });
      setFilterText((r.blacklist ?? []).join("\n"));
    } catch (e) {
      setFilterNote(`读取失败：${String(e)}`);
    }
  };

  const saveFilter = async (patch: { blockTypes?: string[]; blacklist?: string }) => {
    setFilterBusy(true);
    setFilterNote("");
    try {
      const r = await invoke<{ ok: boolean; blockTypes: string[]; blacklist: string[] }>(
        "danmaku_filter_set",
        patch,
      );
      setFilterState((prev) =>
        prev
          ? { ...prev, blockTypes: r.blockTypes ?? [], blacklist: r.blacklist ?? [] }
          : prev,
      );
      setFilterNote("已保存，下次加载弹幕时生效");
    } catch (e) {
      setFilterNote(`保存失败：${String(e)}`);
    } finally {
      setFilterBusy(false);
    }
  };

  const toggleBlockType = (key: string) => {
    if (!filterState) return;
    const has = filterState.blockTypes.includes(key);
    const next = has
      ? filterState.blockTypes.filter((k) => k !== key)
      : [...filterState.blockTypes, key];
    void saveFilter({ blockTypes: next });
  };

  const parseBases = (text: string) =>
    text
      .split(/[\n;；]/)
      .map((s) => s.trim().replace(/\/+$/, ""))
      .filter(Boolean)
      .slice(0, 4);

  // [lc-2348] 弹幕屏蔽只在「弹幕」页签可见，进该页时按需加载（不必应用启动就读文件）
  const filterLoaded = useRef(false);
  useEffect(() => {
    if (tab !== "danmu" || filterLoaded.current) return;
    filterLoaded.current = true;
    void loadFilter();
  }, [tab]);

  /** 统一提交弹幕相关设置（开关/地址/引擎都走这一条路径，不新增独立保存按钮）。
   *  engine 缺省 = 保留当前值（旧缓存可能没有该字段 → 回退 "node"）。 */
  const saveDanmu = (enabled: boolean, text: string, engine?: "node" | "rust") => {
    onSettings({
      danmuApiEnabled: enabled,
      danmuApiBases: parseBases(text),
      danmuEngine: engine ?? settings.danmuEngine ?? "node",
    });
  };

  /* [lc-2190] 发现页 IPTV 直播源（自托管 iPTV）：多行地址 + 连通测试。
     留空 = 内置默认；保存由 Rust 侧归一化（补协议 / 补 /interface.m3u / /txt 换 m3u）后落盘，
     后端缓存键按源集合哈希，回到发现页即取新源。 */
  const [iptvText, setIptvText] = useState(() => (settings.iptvSources || []).join("\n"));
  const [iptvNote, setIptvNote] = useState("");
  const [iptvTesting, setIptvTesting] = useState(false);

  const parseIptvLines = () =>
    iptvText
      .split(/[\n;；]/)
      .map((s) => s.trim())
      .filter(Boolean)
      .slice(0, 4);

  const saveIptv = async () => {
    const list = parseIptvLines();
    // 等配置真正落盘后再通知发现页重拉（否则后端可能读到的还是旧源，命中旧缓存）
    await onSettings({ iptvSources: list });
    setIptvNote(list.length ? `已保存 ${list.length} 条` : "已恢复内置默认源");
    // 通知发现页 IPTV 栏重拉（浮层不改变 active，否则会停在旧源的频道表）
    window.dispatchEvent(new Event("anibox:iptv-changed"));
  };

  const testIptv = async () => {
    setIptvTesting(true);
    setIptvNote("");
    try {
      setIptvNote(await invoke<string>("iptv_sources_test", { sources: parseIptvLines() }));
    } catch (e) {
      setIptvNote(String(e));
    } finally {
      setIptvTesting(false);
    }
  };

  const testDanmu = async () => {
    setDmTesting(true);
    setDmNote("");
    try {
      const list = parseBases(dmBases);
      if (!list.length) {
        // 留空 = 测试内置源
        setDmNote(await invoke<string>("test_danmu_api", { url: "" }));
        return;
      }
      const out: string[] = [];
      for (const b of list) {
        out.push(await invoke<string>("test_danmu_api", { url: b }));
      }
      setDmNote(out.join("　"));
    } catch (e) {
      setDmNote(String(e));
    } finally {
      setDmTesting(false);
    }
  };

  /* [danmaku-diagnose] 运行诊断：失败只记录错误，不影响面板其它内容。 */
  const runDiagnose = async () => {
    setDiagRunning(true);
    setDiagError("");
    setDiagCopied(false);
    try {
      const kw = diagKeyword.trim();
      const r = await invoke<DiagResult>("danmaku_diagnose", {
        keyword: kw || null,
      });
      setDiagResult(r);
    } catch (e) {
      setDiagError(String(e));
    } finally {
      setDiagRunning(false);
    }
  };

  /** 诊断结果转纯文本（便于贴给开发者排查）。 */
  const diagPlainText = (r: DiagResult): string => {
    const src = DIAG_SOURCE_LABEL[r.keywordSource] ?? r.keywordSource;
    const lines = [
      `AniBox 弹幕诊断 · 关键词：${r.keyword}（${src}）`,
      `自建接口：${r.enabled ? "已启用" : "未启用"}`,
      ...r.checks.map(
        (c) => `${diagIcon(c.status)} ${c.label}（${c.timeMs}ms）：${c.detail}`,
      ),
    ];
    return lines.join("\n");
  };

  const copyDiag = async () => {
    if (!diagResult) return;
    const text = diagPlainText(diagResult);
    try {
      await navigator.clipboard.writeText(text);
      setDiagCopied(true);
    } catch {
      // WebView 剪贴板不可用时退回 textarea + execCommand
      const ta = document.createElement("textarea");
      ta.value = text;
      ta.style.position = "fixed";
      ta.style.opacity = "0";
      document.body.appendChild(ta);
      ta.select();
      try {
        document.execCommand("copy");
        setDiagCopied(true);
      } finally {
        document.body.removeChild(ta);
      }
    }
  };

  /* [bili-account] B 站账号 + Node 环境（弹幕分类）。
     Cookie 真值沿用现有存储：mpv 脚本目录下的 bili_cookie.txt（bili_danmaku.js 直接读它），
     不复制进 config.json；后端命令只做读写与体检，不写日志。 */
  const [bili, setBili] = useState<BiliStatus | null>(null);
  const [biliCookie, setBiliCookie] = useState("");
  const [biliBusy, setBiliBusy] = useState(false);
  const [biliNote, setBiliNote] = useState("");
  const [node, setNode] = useState<NodeInfo | null>(null);
  const [nodeBusy, setNodeBusy] = useState(false);
  const [setupNote, setSetupNote] = useState("");

  /* [bili-qr] 扫码登录：二维码由后端生成（SVG data URI），前端每 2s 轮询一次。
     qrSeq 用于让「切换分区 / 关闭弹层 / 重新生成」后仍在飞的旧轮询失效，
     避免旧请求把新状态覆盖掉。 */
  const [biliQr, setBiliQr] = useState<BiliQr | null>(null);
  const [biliQrPhase, setBiliQrPhase] = useState<BiliQrPhase>("idle");
  const [biliQrNote, setBiliQrNote] = useState("");
  const qrTimer = useRef<number | null>(null);
  const qrSeq = useRef(0);

  const refreshBili = async () => {
    setBiliBusy(true);
    setBiliNote("");
    try {
      setBili(await invoke<BiliStatus>("bili_account_status"));
    } catch (e) {
      setBiliNote(String(e));
    } finally {
      setBiliBusy(false);
    }
  };

  const saveBili = async () => {
    const c = biliCookie.trim();
    if (!c) {
      setBiliNote("请先粘贴 Cookie");
      return;
    }
    setBiliBusy(true);
    setBiliNote("");
    try {
      const s = await invoke<BiliStatus>("bili_set_cookie", { cookie: c });
      setBili(s);
      setBiliCookie("");
      setBiliNote(
        s.loggedIn
          ? `已登录${s.uname ? `：${s.uname}` : ""}`
          : `Cookie 已保存，但校验未通过：${s.reason || s.status}`,
      );
    } catch (e) {
      setBiliNote(String(e));
    } finally {
      setBiliBusy(false);
    }
  };

  const clearBili = async () => {
    setBiliBusy(true);
    setBiliNote("");
    try {
      setBili(await invoke<BiliStatus>("bili_clear_cookie"));
      setBiliNote("已清除 B 站 Cookie（退出登录）");
    } catch (e) {
      setBiliNote(String(e));
    } finally {
      setBiliBusy(false);
    }
  };

  /** [bili-qr] 停止轮询（幂等）。 */
  const stopQrPoll = () => {
    if (qrTimer.current !== null) {
      window.clearInterval(qrTimer.current);
      qrTimer.current = null;
    }
  };

  /** [bili-qr] 关闭扫码层并让所有在飞请求失效。 */
  const cancelQrLogin = () => {
    qrSeq.current += 1;
    stopQrPoll();
    setBiliQr(null);
    setBiliQrPhase("idle");
    setBiliQrNote("");
  };

  /** [bili-qr] 轮询一次；seq 不匹配说明已被取消/重建，直接丢弃结果。 */
  const pollQr = async (qrcodeKey: string, seq: number) => {
    if (seq !== qrSeq.current) return;
    try {
      const p = await invoke<BiliQrPoll>("bili_qr_poll", { qrcodeKey });
      if (seq !== qrSeq.current) return;
      if (p.ok && p.code === 0) {
        stopQrPoll();
        setBiliQrPhase("success");
        setBiliQrNote(
          p.cookieSaved === false
            ? p.message
            : `登录成功${p.uname ? `：${p.uname}` : ""}`,
        );
        setBiliQr(null);
        await refreshBili();
      } else if (p.code === 86090) {
        setBiliQrPhase("scanned");
        setBiliQrNote("已扫码，请在手机上确认登录");
      } else if (p.code === 86038) {
        stopQrPoll();
        setBiliQrPhase("expired");
        setBiliQrNote("二维码已过期，请刷新");
      } else if (p.code === 86101) {
        setBiliQrPhase("waiting");
        setBiliQrNote("等待扫码…");
      } else {
        // 其他业务码（含 Cookie 提取失败）：不停止轮询，把原因显示出来
        setBiliQrNote(p.message || "登录状态异常");
      }
    } catch (e) {
      // 网络抖动不终止轮询，下一次继续尝试
      if (seq === qrSeq.current) setBiliQrNote(String(e));
    }
  };

  /** [bili-qr] 生成二维码并开始轮询。 */
  const startQrLogin = async () => {
    stopQrPoll();
    const seq = ++qrSeq.current;
    setBiliQr(null);
    setBiliQrPhase("loading");
    setBiliQrNote("正在获取二维码…");
    try {
      const r = await invoke<BiliQr>("bili_qr_generate");
      if (seq !== qrSeq.current) return;
      setBiliQr(r);
      setBiliQrPhase("waiting");
      setBiliQrNote("请使用 B 站手机客户端扫码");
      qrTimer.current = window.setInterval(() => {
        void pollQr(r.qrcodeKey, seq);
      }, 2000);
    } catch (e) {
      if (seq === qrSeq.current) {
        setBiliQrPhase("error");
        setBiliQrNote(String(e));
      }
    }
  };

  const refreshNode = async () => {
    try {
      setNode(await invoke<NodeInfo>("detect_node"));
    } catch (e) {
      setNode({ found: false, version: "", path: "", error: String(e) });
    }
  };

  /** 一键免配置自建弹幕源：后端启用自建接口 → 启动内置源 → 启动/复用弹幕 shim。 */
  const setupBuiltin = async () => {
    setNodeBusy(true);
    setSetupNote("");
    try {
      const r = await invoke<{
        ok: boolean;
        nodeVersion: string;
        base: string;
        usingBuiltin: boolean;
      }>("setup_builtin_danmaku");
      setSetupNote(
        `已就绪：Node ${r.nodeVersion} · ${r.usingBuiltin ? "内置源" : "自定义地址"} ${r.base}`,
      );
      // 后端已落盘；同步前端设置快照（避免面板仍显示「未启用」）
      onSettings({
        danmuApiEnabled: true,
        danmuApiBases: settings.danmuApiBases ?? [],
        danmuEngine: settings.danmuEngine ?? "node",
      });
      await refreshNode();
    } catch (e) {
      setSetupNote(String(e));
    } finally {
      setNodeBusy(false);
    }
  };

  // 面板打开即检测（命令只读，不启动任何进程）
  useEffect(() => {
    void refreshBili();
    void refreshNode();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  /* [bili-qr] 轮询清理：切换分区 / 关闭面板 / 组件卸载时停止定时器并让在飞请求失效。 */
  useEffect(() => {
    if (tab !== "danmu") cancelQrLogin();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [tab]);
  useEffect(
    () => () => {
      qrSeq.current += 1;
      stopQrPoll();
    },
    [],
  );

  /** [lc-1437] 自启开关：真值在系统注册表里，前端只在 localStorage 记一份 UI 状态。   *  写入失败（权限/杀软拦截）时**回滚开关**并把错误显示出来 —— 不能出现
   *  "界面显示已开启、实际没写进注册表"这种静默不一致。 */
  const toggleAutostart = async () => {
    const next = !autostart;
    setBusy(true);
    setNote("");
    try {
      await invoke("set_autostart", { enabled: next });
      setAutostart(next);
      localStorage.setItem("fntv-autostart", next ? "1" : "0");
      setNote(next ? "已设为开机自启" : "已取消开机自启");
    } catch (e) {
      setNote(String(e));
    } finally {
      setBusy(false);
    }
  };

  const openPath = async (kind: "log" | "cache" | "app") => {
    setNote("");
    try {
      await invoke("open_path", { kind });
    } catch (e) {
      setNote(String(e));
    }
  };

  const limitMb = stats?.limitMb ?? 0;
  // 下拉里没有的当前值（手改过 config.json）也要显示出来，别让 UI 与真实配置不一致
  const known = [0, 1024, 2048, 5120, 10240];
  const extras = limitMb && !known.includes(limitMb) ? [limitMb] : [];

  /* [更新与维护] 状态行文案（检查中 / 失败 / 已是最新 / 热补丁 / 新版本） */
  const updStatus = (() => {
    if (updChecking) return { text: "检查中…", tone: "dim" as const };
    if (updError) return { text: "检查或操作失败", tone: "err" as const };
    if (!upd) return null;
    if (!upd.hasUpdate) return { text: "已是最新版本", tone: "ok" as const };
    if (upd.updateType === "hotfix")
      return { text: `发现热补丁 v${upd.latestVersion || "?"}`, tone: "warn" as const };
    return { text: `发现新版本 v${upd.latestVersion || "?"}`, tone: "warn" as const };
  })();
  const isHotfix = !!upd?.hasUpdate && upd.updateType === "hotfix";
  const isFull = !!upd?.hasUpdate && upd.updateType === "full";
  const showProgress = !!progress && (downloading || applying || !!downloaded);
  const projectUrl = appMeta?.repoUrl?.trim() || PROJECT_URL;
  const softwareDesc = appMeta?.description?.trim() || SOFTWARE_DESC;
  /* [lc-2635] 构建时间（版本号后括号浅字斜体）。空串 = 后端未注入，不显示。 */
  const buildTime = (appMeta?.buildTime ?? "").trim();

  return (
    <div className={`ddet-mask${closing ? " set-mask-closing" : ""}`} onClick={requestClose}>
      <div className="ddet set-card" onClick={(e) => e.stopPropagation()}>
        <button className="ddet-close" title="关闭（Esc）" onClick={requestClose}>
          <IcoXL size={15} strokeWidth={1.8} />
        </button>
        <header className="ddet-hd">
          <div className="ddet-hdm">
            <h2>设置</h2>
            <div className="ddet-meta">
              <span className="ddet-chip dim">v{ver}</span>
              {/* [lc-2635] 构建时间：版本号后括号浅字斜体。
                  空串（后端未注入）时不渲染 —— 不显示「()」这样的空壳。 */}
              {buildTime && <span className="ddet-build-time">（{buildTime}）</span>}
            </div>
          </div>
        </header>
        <div className="set-layout">
          <div
            ref={tabsRef}
            className="set-tabs"
            role="tablist"
            aria-label="设置分类"
            onKeyDown={onTabKeyDown}
          >
            {SET_TABS.map((t) => {
              const TabIcon = t.icon;
              return (
                <button
                  key={t.key}
                  type="button"
                  role="tab"
                  id={`set-tab-${t.key}`}
                  aria-selected={tab === t.key}
                  aria-controls={tab === t.key ? `set-panel-${t.key}` : undefined}
                  tabIndex={tab === t.key ? 0 : -1}
                  className={`set-tab${tab === t.key ? " on" : ""}`}
                  onClick={() => setTab(t.key)}
                >
                  <TabIcon size={15} strokeWidth={1.9} className="set-tab-ico" />
                  {t.label}
                </button>
              );
            })}
          </div>
          <div
            ref={paneRef}
            className="ddet-body set-body"
            role="tabpanel"
            id={`set-panel-${tab}`}
            aria-labelledby={`set-tab-${tab}`}
            tabIndex={0}
          >
            {/* key=tab：切换标签时整块重挂载，触发 CSS 入场动画（淡入 + 轻微上移） */}
            <div className="set-tabpane" key={tab}>
              {/* ── 通用 ── */}
              {tab === "general" && (
                <>
                  <div className="set-sec">启动与窗口</div>
                  <div className="set-row">
                    <div>
                      <span className="set-k">启动页</span>
                      <div className="set-desc">登录成功后进入的页面</div>
                    </div>
                    <SetSelect
                      label="启动页"
                      value={settings.launchPage}
                      disabled={busy}
                      options={[
                        { value: "home", label: "首页" },
                        { value: "discover", label: "发现页" },
                      ]}
                      onChange={(v) => onSettings({ launchPage: v as AppSettings["launchPage"] })}
                    />
                  </div>
                  <div className="set-row">
                    <div>
                      <span className="set-k">开机自启</span>
                      <div className="set-desc">
                        {ALLOW_REGISTRY_AUTOSTART
                          ? "登录系统后自动启动本程序"
                          : "Microsoft Store 版本请在系统启动应用设置中管理开机自启"}
                      </div>
                    </div>
                    {ALLOW_REGISTRY_AUTOSTART ? (
                      <button
                        type="button"
                        className={`set-sw${autostart ? " on" : ""}`}
                        disabled={busy}
                        aria-pressed={autostart}
                        aria-label="开机自启"
                        onClick={toggleAutostart}
                      />
                    ) : (
                      <button
                        type="button"
                        className="set-btn"
                        onClick={() => void openUrl("ms-settings:startupapps").catch(() => {})}
                      >
                        打开系统设置
                      </button>
                    )}
                  </div>
                  {/* [lc-2090] 更新提醒开关：关闭 = 完全停止检测更新，需二次确认；商店版由 Microsoft Store 自动管理 */}
                  {ALLOW_SELF_UPDATE && (
                    <div className="set-row">
                      <div>
                        <span className="set-k">更新提醒</span>
                        <div className="set-desc">新版本发布时弹窗提醒（启动自动检查加定时复查）</div>
                      </div>
                      <button
                        type="button"
                        className={`set-sw${!settings.updateRemindOff ? " on" : ""}`}
                        disabled={busy}
                        aria-pressed={!settings.updateRemindOff}
                        aria-label="更新提醒"
                        onClick={() => {
                          if (settings.updateRemindOff) {
                            onSettings({ updateRemindOff: false });
                            return;
                          }
                          // 关闭走玻璃二次确认浮层（confirmUpdateOff），不再用原生 window.confirm
                          setConfirmUpdateOff(true);
                        }}
                      />
                    </div>
                  )}
                  <div className="set-row">
                    <div>
                      <span className="set-k">关闭按钮</span>
                      <div className="set-desc">点窗口右上角关闭时的行为</div>
                    </div>
                    <SetSelect
                      label="关闭按钮行为"
                      value={settings.exitMode}
                      disabled={busy}
                      options={[
                        { value: "ask", label: "每次询问" },
                        { value: "tray", label: "最小化到托盘" },
                        { value: "exit", label: "直接退出" },
                      ]}
                      onChange={(v) => onSettings({ exitMode: v as AppSettings["exitMode"] })}
                    />
                  </div>
                  {/* [lc-2057] 播放时自动隐藏主窗：调起播放器后把软件窗口收起来，
                      播放器关闭时再显示回来。从托盘点一下也能随时叫出来。 */}
                  <div className="set-row">
                    <div>
                      <span className="set-k">播放时隐藏主窗口</span>
                      <div className="set-desc">
                        调起播放器后自动隐藏软件窗口，关闭播放器再显示回来。
                      </div>
                    </div>
                    <button
                      type="button"
                      className={`set-sw${settings.hideMainOnPlay ? " on" : ""}`}
                      aria-pressed={!!settings.hideMainOnPlay}
                      aria-label="播放时隐藏主窗口"
                      disabled={busy}
                      onClick={() => onSettings({ hideMainOnPlay: !settings.hideMainOnPlay })}
                    />
                  </div>
                  {note && <div className="set-note">{note}</div>}

                </>
              )}

              {/* ── 播放器 ── */}
              {tab === "playback" && (
                <>
                  <div className="set-sec">播放器</div>
                  <div className="set-row">
                    <div>
                      <span className="set-k">播放器选择</span>
                      <div className="set-desc">
                        默认随包自带 mpv；也可改用本机安装的 mpv（自动检测常见安装路径）或 PotPlayer。
                        本机 mpv 出现兼容问题时请自行处理，应用不对其做适配修复。
                      </div>
                    </div>
                    <SetSelect
                      label="播放器选择"
                      value={playerKind}
                      disabled={busy}
                      options={[
                        { value: "mpv", label: "自带 mpv（推荐）" },
                        { value: "mpv-local", label: "本机 mpv（兼容自负）" },
                        { value: "potplayer", label: "本机 PotPlayer" },
                      ]}
                      onChange={choosePlayer}
                    />
                  </div>
                  {/* 软件内一体播放（仅自带 mpv 非短剧生效，默认开启；独立窗口留作可选） */}
                  {playerKind === "mpv" && (
                    <div className="set-row">
                      <div>
                        <span className="set-k">播放窗口模式</span>
                        <div className="set-desc">
                          软件内一体在主窗口原位无缝切换至播放界面，完整保留 mpv 功能与控件，点右上角关闭返回主界面（短剧仍保持独立竖屏窗口）。
                        </div>
                      </div>
                      <SetSelect
                        label="播放窗口模式"
                        value={(settings.playerIntegrated ?? true) ? "integrated" : "window"}
                        disabled={busy}
                        options={[
                          { value: "integrated", label: "软件内一体（默认）" },
                          { value: "window", label: "独立窗口" },
                        ]}
                        onChange={(v) => onSettings({ playerIntegrated: v === "integrated" })}
                      />
                    </div>
                  )}
                  {/* 播放器皮肤已统一强制锁定为「透明悬浮（clear）」，原三选一下拉（uosc/glass/clear）已隐藏 */}
                  {/* [lc-2075/lc-2182] 玻璃模糊：个别显卡/驱动上该 shader 的输出中间 pass 会把画面整体染偏
                      （用户反馈「画面发蓝」）。透明悬浮的弹窗菜单仍是玻璃，同样受此开关控制。 */}
                  <div className="set-sec">画面</div>
                  {playerKind === "mpv" && (
                    <div className="set-row">
                      <div>
                        <span className="set-k">渲染画质</span>
                        <div className="set-desc">
                          {(() => {
                            const tierLabel: Record<string, string> = {
                              low: "流畅兼容",
                              balanced: "均衡",
                              quality: "高画质",
                            };
                            const hw = settings.mpvHardware;
                            const eff = tierLabel[hw?.effectiveTier ?? ""] ?? "自动";
                            if (hw?.primaryGpu) {
                              return `显卡：${hw.primaryGpu}，当前生效：${eff}`;
                            }
                            return `当前生效：${eff}`;
                          })()}
                        </div>
                      </div>
                      <SetSelect
                        label="渲染画质"
                        value={settings.mpvRenderProfile ?? "auto"}
                        disabled={busy}
                        options={[
                          { value: "auto", label: "自动（按硬件自适应）" },
                          { value: "low", label: "流畅兼容（老核显/低配）" },
                          { value: "balanced", label: "均衡" },
                          { value: "quality", label: "高画质（中高端独显）" },
                        ]}
                        onChange={(v) =>
                          onSettings({
                            mpvRenderProfile: v as "auto" | "low" | "balanced" | "quality",
                          })
                        }
                      />
                    </div>
                  )}
                  {playerKind === "mpv" && (
                    <div className="set-row">
                      <div>
                        <span className="set-k">玻璃模糊</span>
                        <div className="set-desc">
                          玻璃面板后面的画面磨砂效果。若播放画面整体偏色（如发蓝），
                          关闭后即可恢复。
                        </div>
                      </div>
                      <button
                        type="button"
                        className={`set-sw${settings.playerGlassBlur ?? true ? " on" : ""}`}
                        aria-pressed={settings.playerGlassBlur ?? true}
                        aria-label="玻璃模糊"
                        disabled={busy}
                        onClick={() =>
                          onSettings({ playerGlassBlur: !(settings.playerGlassBlur ?? true) })
                        }
                      />
                    </div>
                  )}
                  {/* [lc-1802] 着色器：默认空（不着色器）；预设与播放器内 Ctrl+1~6 一致，两边互相同步 */}
                  <div className="set-row">
                    <div>
                      <span className="set-k">着色器</span>
                      <div className="set-desc">
                        默认为空（不着色器）。选择后立即保存并同步到播放器；与播放器内
                        「着色器」菜单是同一份配置。
                        {shaderCustom && " （当前为播放器侧设置的自定义链，选择预设将覆盖）"}
                        {"　"}
                        <button
                          type="button"
                          className="sg-chip"
                          onClick={() => setGuideOpen(true)}
                          title="按片源与性能选滤镜的组合速查表"
                        >
                          滤镜速查
                        </button>
                      </div>
                    </div>
                    <SetSelect
                      label="着色器"
                      value={shaderPreset}
                      disabled={busy}
                      options={[
                        { value: "", label: shaderCustom ? "自定义（见说明）" : "默认（不着色器）" },
                        { value: "aq_hq_a", label: "动漫 A4K HQ：Mode A（线条重建+放大）" },
                        { value: "aq_hq_b", label: "动漫 A4K HQ：Mode B（柔和重建+放大）" },
                        { value: "aq_hq_c", label: "动漫 A4K HQ：Mode C（降噪放大·噪点多）" },
                        { value: "aq_hq_aa", label: "动漫 A4K HQ：Mode A+A（二次重建·极追求线条）" },
                        { value: "aq_hq_bb", label: "动漫 A4K HQ：Mode B+B（二次柔和重建）" },
                        { value: "aq_hq_ca", label: "动漫 A4K HQ：Mode C+A（降噪+重建）" },
                        { value: "aq_ft_a", label: "动漫 A4K Fast：Mode A（轻量线条重建+放大）" },
                        { value: "aq_ft_b", label: "动漫 A4K Fast：Mode B（轻量柔和重建）" },
                        { value: "aq_ft_c", label: "动漫 A4K Fast：Mode C（降噪放大）" },
                        { value: "aq_ft_aa", label: "动漫 A4K Fast：Mode A+A（二次轻量重建）" },
                        { value: "aq_ft_bb", label: "动漫 A4K Fast：Mode B+B（二次轻量柔和重建）" },
                        { value: "aq_ft_ca", label: "动漫 A4K Fast：Mode C+A（降噪+轻量重建）" },
                        { value: "aq_dtdd", label: "动漫 A4K：A4K-DTDD（去噪·去模糊·细化·加深）" },
                        { value: "fsrcnnx_2", label: "真人 FSRCNNX：2x2+Krig（轻量·弱显卡）" },
                        { value: "fsrcnnx_8", label: "真人 FSRCNNX：2x8+Krig（均衡·推荐）" },
                        { value: "fsrcnnx_16", label: "真人 FSRCNNX：2x16+SSim+Krig（高质量）" },
                        { value: "fsrcnnx_56", label: "真人 FSRCNNX：2x56+SSim+Krig（极致·高配置）" },
                        { value: "artcnn_16", label: "ArtCNN：/16（中等）" },
                        { value: "artcnn_16ds", label: "ArtCNN：/16DS（降噪+锐化）" },
                        { value: "artcnn_16dn", label: "ArtCNN：/16DN（强降噪）" },
                        { value: "artcnn_32", label: "ArtCNN：/32（高质量）" },
                        { value: "artcnn_32_ravu4", label: "ArtCNN：/32+RAVU-LITE-R4" },
                        { value: "artcnn_32ds", label: "ArtCNN：/32DS（降噪+锐化）" },
                        { value: "artcnn_32dn", label: "ArtCNN：/32DN（强降噪）" },
                        { value: "artcnn_48", label: "ArtCNN：/48（极高质量·高配置）" },
                        { value: "artcnn_48ds", label: "ArtCNN：/48DS（极高质量+降噪）" },
                        { value: "artcnn_48ds_cmp", label: "ArtCNN：/48DS_CMP（+压缩伪影修复）" },
                        { value: "cunny_faster", label: "动漫 CuNNy：faster（极轻量）" },
                        { value: "cunny_fast", label: "动漫 CuNNy：fast（轻量）" },
                        { value: "cunny_2x12", label: "动漫 CuNNy：2x12（入门）" },
                        { value: "cunny_3x12", label: "动漫 CuNNy：3x12（低端）" },
                        { value: "cunny_4x12", label: "动漫 CuNNy：4x12（中低端）" },
                        { value: "cunny_4x16", label: "动漫 CuNNy：4x16（均衡）" },
                        { value: "cunny_4x24", label: "动漫 CuNNy：4x24（中高端）" },
                        { value: "cunny_4x32", label: "动漫 CuNNy：4x32（高端）" },
                        { value: "cunny_8x32", label: "动漫 CuNNy：8x32（极致·极高开销）" },
                        { value: "sw_nnedi3_x4", label: "单开关：LUMA NNEDI3/x4" },
                        { value: "sw_nnedi3_x6", label: "单开关：LUMA NNEDI3/x6" },
                        { value: "sw_fsrcnnx_16", label: "单开关：LUMA FSRCNNX/2x16" },
                        { value: "sw_ravu_r2", label: "单开关：LUMA RAVU-ZOOM-R2" },
                        { value: "sw_ravu_r3", label: "单开关：LUMA RAVU-ZOOM-R3" },
                        { value: "sw_ravu_r4", label: "单开关：LUMA RAVU-LITE-R4" },
                        { value: "sw_ssim_sr", label: "单开关：SSimSuperRes（放大后修正）" },
                        { value: "sw_ssim_ds", label: "单开关：SSimDownscaler（高→低下采样）" },
                        { value: "sw_cfl", label: "单开关：CHROMA CFL（色度放大）" },
                        { value: "sw_krig", label: "单开关：CHROMA Krig（色度放大）" },
                        { value: "sw_fsr_easu", label: "单开关：AMD FSR_EASU（放大）" },
                        { value: "sw_fsr_rgb", label: "单开关：AMD FSR_RGB（放大）" },
                        { value: "sw_aq_restore", label: "单开关：Anime4K 重建" },
                        { value: "sw_aq_gan", label: "单开关：Anime4K 放大（GAN）" },
                        { value: "sw_sharpen", label: "单开关：自适应锐化" },
                        { value: "sw_fakehdr", label: "单开关：伪HDR（SDR 提亮观感）" },
                      ]}
                      onChange={(v) => void setShader(v)}
                    />
                  </div>
                  {shaderNote && <span className="set-note">{shaderNote}</span>}
                  {/* [lc-2014] 设置页「画面预设」区块已移除：滑块式编排与着色器/超分/
                      补帧各行的独立选择重复，且不跨会话回显容易误导。播放器右键菜单
                      「画面预设」仍保留（那里才是快捷编排的正确入口）。 */}
                  {playerKind === "potplayer" && (
                    <>
                  <div className="set-sec">外部播放器路径</div>
                      <div className="set-row set-row-col">
                        <span className="set-k">PotPlayer 路径</span>
                        <input
                          className="set-input"
                          type="text"
                          spellCheck={false}
                          placeholder="留空将自动探测常见安装路径，或填写 PotPlayerMini64.exe 的完整路径"
                          value={potPath}
                          disabled={busy || potBusy}
                          onChange={(e) => setPotPath(e.target.value)}
                          onBlur={() => {
                            if (potPath.trim() !== (settings.potplayerPath ?? "")) {
                              void validatePot(true);
                            }
                          }}
                          onKeyDown={(e) => {
                            if (e.key === "Enter") {
                              e.preventDefault();
                              void validatePot(true);
                            }
                          }}
                        />
                        <div className="set-actions">
                          <button
                            type="button"
                            className="set-btn"
                            disabled={busy || potBusy}
                            onClick={async () => {
                              const p = await browseExe();
                              if (!p) return;
                              setPotPath(p);
                              await validatePot(true, p);
                            }}
                          >
                            浏览…
                          </button>
                          <button
                            type="button"
                            className="set-btn"
                            disabled={busy || potBusy}
                            onClick={detectPot}
                          >
                            自动探测
                          </button>
                          <button
                            type="button"
                            className="set-btn"
                            disabled={busy || potBusy}
                            onClick={() => validatePot(false)}
                          >
                            校验
                          </button>
                          {potStatus && (
                            <span className={`set-pot-status ${potStatus.tone}`}>
                              {potStatus.text}
                            </span>
                          )}
                        </div>
                        <div className="set-desc">
                          路径为空时，将在起播时自动探测常见安装路径；填写后需指向已存在的 .exe。
                        </div>
                      </div>
                      <div className="set-warn">
                        PotPlayer 模式不支持内置弹幕、uosc 底栏与精确暂停/跳转/倍速控制；
                        需要 Referer/UA 的 HLS 源会提示切回 mpv。
                      </div>
                </>
              )}
                  {playerKind === "mpv-local" && (
                    <>
                  <div className="set-sec">外部播放器路径</div>
                      <div className="set-row set-row-col">
                        <span className="set-k">本机 mpv 路径</span>
                        <input
                          className="set-input"
                          type="text"
                          spellCheck={false}
                          placeholder="留空将自动探测常见安装路径，或填写 mpv.exe 的完整路径"
                          value={mpvLocalPath}
                          disabled={busy || mpvBusy}
                          onChange={(e) => setMpvLocalPath(e.target.value)}
                          onBlur={() => {
                            if (mpvLocalPath.trim() !== (settings.mpvPath ?? "")) void validateMpvLocal();
                          }}
                          onKeyDown={(e) => {
                            if (e.key === "Enter") {
                              e.preventDefault();
                              void validateMpvLocal();
                            }
                          }}
                        />
                        <div className="set-actions">
                          <button
                            type="button"
                            className="set-btn"
                            disabled={busy || mpvBusy}
                            onClick={async () => {
                              const p = await browseExe();
                              if (!p) return;
                              setMpvLocalPath(p);
                              await validateMpvLocal();
                            }}
                          >
                            浏览…
                          </button>
                          <button
                            type="button"
                            className="set-btn"
                            disabled={busy || mpvBusy}
                            onClick={detectMpvLocal}
                          >
                            自动探测
                          </button>
                          <button
                            type="button"
                            className="set-btn"
                            disabled={busy || mpvBusy}
                            onClick={() => void validateMpvLocal()}
                          >
                            校验
                          </button>
                          {mpvStatus && (
                            <span className={`set-pot-status ${mpvStatus.tone}`}>{mpvStatus.text}</span>
                          )}
                        </div>
                        <div className="set-desc">
                          路径为空时，将在起播时自动探测常见安装路径（Program Files / winget / PATH）；填写后需指向已存在的 mpv.exe。
                        </div>
                      </div>
                      <div className="set-warn">
                        本机 mpv 不包含应用自带播放器的配套能力（uosc 底栏、内置弹幕、字幕搜索/挂载、
                        快进快捷键等脚本均不加载）；出现兼容问题请自行处理，应用不做适配修复。
                      </div>
                    </>
                  )}


                </>
              )}

              {/* ── AI 增强（[lc-2218] 并入「播放与画质」）：组件 / AI 超分 / TRT / 插帧引擎 ── */}
              {tab === "playback" && (
                <>
                  <div className="set-sec">AI 补帧与超分</div>
                  <AiEnhanceRow />
                </>
              )}

              {/* ── 界面与音效（[lc-2218] 原「外观」并入「通用」） ── */}
              {tab === "general" && (
                <>
                  <div className="set-sec">界面</div>
                  {/* ── [mesh-bg] 动态底色（shaders.paper.design/mesh-gradient）──
                      四项：开关 / 配色 / 速度 / 浓度。默认关闭 = 老用户画面零变化。
                      「自定义颜色」选中后才出现 4 个色块，避免常驻占位。 */}
                  <div className="set-row">
                    <div>
                      <span className="set-k">动态底色</span>
                      <div className="set-desc">
                        可流动的网点渐变作为软件背景，配色跟随深浅主题
                      </div>
                    </div>
                    <button
                      type="button"
                      className={`set-sw${settings.meshBgEnabled ? " on" : ""}`}
                      aria-pressed={!!settings.meshBgEnabled}
                      aria-label="动态底色"
                      onClick={() => onSettings({ meshBgEnabled: !settings.meshBgEnabled })}
                    />
                  </div>
                  {settings.meshBgEnabled && (
                    <>
                      {/* [mesh-bg] 实时预览：用户还没开开关也能先看效果；改配色/速度/浓度即时反映。
                          刻意不跟「动态底色」开关联动 —— 预览的意义就是帮用户决定要不要开。 */}
                      <div className="set-row set-row-col">
                        <span className="set-k">预览</span>
                        <MeshPreview
                          colors={previewPalette.colors}
                          distortion={previewPalette.distortion}
                          swirl={previewPalette.swirl}
                          speed={(settings.meshBgSpeed ?? 0.6) === 0 ? 0 : Math.max(0.35, settings.meshBgSpeed ?? 0.6)}
                          opacity={settings.meshBgOpacity ?? 35}
                          theme={meshTheme}
                          disabled={settings.perfMode}
                        />
                        <div className="set-desc">
                          预览按缩略尺寸渲染，实际背景铺满整个窗口，色斑位置会不同
                        </div>
                      </div>
                      <div className="set-row">
                        <div>
                          <span className="set-k">配色</span>
                          <div className="set-desc">切换底色色板；深浅主题各有一套配比</div>
                        </div>
                        <SetSelect
                          label="底色配色"
                          value={settings.meshBgPreset ?? MESH_DEFAULT_PRESET}
                          disabled={busy}
                          options={MESH_PRESETS.map((p) => ({ value: p.id, label: p.label }))}
                          onChange={(v) =>
                            onSettings({ meshBgPreset: v as AppSettings["meshBgPreset"] })
                          }
                        />
                      </div>
                      {(settings.meshBgPreset ?? MESH_DEFAULT_PRESET) === "custom" && (
                        <div className="set-row set-row-col">
                          <span className="set-k">自定义颜色</span>
                          <div className="mesh-swatches">
                            {(settings.meshBgColors ?? MESH_DEFAULT_COLORS).map((c, i) => (
                              <label className="mesh-swatch" key={i}>
                                <input
                                  type="color"
                                  value={c}
                                  aria-label={`第 ${i + 1} 个色斑颜色`}
                                  onChange={(e) => {
                                    const next = [...(settings.meshBgColors ?? MESH_DEFAULT_COLORS)];
                                    next[i] = e.target.value;
                                    onSettings({ meshBgColors: next });
                                  }}
                                />
                                <span style={{ background: c }} />
                              </label>
                            ))}
                          </div>
                          <div className="set-desc">色斑随动画缓慢流动；四种颜色按各自轨迹漂移</div>
                        </div>
                      )}
                      <div className={`set-row set-slider-row${settings.perfMode ? " set-row-dim" : ""}`}>
                        <div>
                          <span className="set-k">流动速度</span>
                          <div className="set-desc">
                            {settings.perfMode ? "性能模式下动态底色不渲染" : "0 为静止"}
                          </div>
                        </div>
                        <div className="set-range-wrap">
                          <input
                            type="range"
                            className="set-range"
                            min={0}
                            max={2}
                            step={0.1}
                            value={settings.meshBgSpeed ?? 0.6}
                            disabled={busy || settings.perfMode}
                            aria-label="流动速度"
                            onChange={(e) => onSettings({ meshBgSpeed: Number(e.target.value) })}
                          />
                          <span className="set-range-val">
                            {(settings.meshBgSpeed ?? 0.6) === 0
                              ? "静止"
                              : `${(settings.meshBgSpeed ?? 0.6).toFixed(1)}×`}
                          </span>
                        </div>
                      </div>
                      <div className="set-row set-slider-row">
                        <div>
                          <span className="set-k">可见度</span>
                          <div className="set-desc">越高色斑越明显；过高会让文字对比度下降</div>
                        </div>
                        <div className="set-range-wrap">
                          <input
                            type="range"
                            className="set-range"
                            min={5}
                            max={100}
                            step={5}
                            value={settings.meshBgOpacity ?? 35}
                            disabled={busy}
                            aria-label="底色可见度"
                            onChange={(e) => onSettings({ meshBgOpacity: Number(e.target.value) })}
                          />
                          <span className="set-range-val">{settings.meshBgOpacity ?? 35}%</span>
                        </div>
                      </div>
                    </>
                  )}
                  {/* [lc-2396] 详情页版式（剧集与电影共用）：original = 原有版式（默认，行为不变），
                      polaris = 复刻 Polaris Player 5.2.8 全屏详情页。 */}
                  <div className="set-row">
                    <div>
                      <span className="set-k">详情页版式</span>
                      <div className="set-desc">
                        影院：全屏背景大图配玻璃控制台，并同步启用动态海报环境光。原版：原有剧集两栏与电影杂志风。
                      </div>
                    </div>
                    <SetSelect
                      label="详情页版式"
                      value={settings.detailStyle ?? "polaris"}
                      disabled={busy}
                      options={[
                        { value: "polaris", label: "影院（默认）" },
                        { value: "original", label: "原版" },
                      ]}
                      onChange={(v) => onSettings({ detailStyle: v as AppSettings["detailStyle"] })}
                    />
                  </div>
                  {/* [lc-2247] 电影详情页版式：目前只对电影生效（剧集详情页继续用原版式）。
                      [lc-2396] 详情页版式选了「影院」时本项不生效（polaris 接管整个详情页）。 */}
                  <div className="set-row">
                    <div>
                      <span className="set-k">电影详情页版式</span>
                      <div className="set-desc">
                        {(settings.detailStyle ?? "polaris") === "polaris"
                          ? "当前由「详情页版式 · 影院」接管，本项不生效。"
                          : "杂志：左标题右海报双栏，标题为艺术字。经典：满幅头图铺满首屏。"}
                      </div>
                    </div>
                    <SetSelect
                      label="电影详情页版式"
                      value={settings.movieDetailStyle ?? "editorial"}
                      disabled={busy || (settings.detailStyle ?? "polaris") === "polaris"}
                      options={[
                        { value: "editorial", label: "杂志（双栏，默认）" },
                        { value: "classic", label: "经典（满幅头图）" },
                      ]}
                      onChange={(v) =>
                        onSettings({ movieDetailStyle: v as AppSettings["movieDetailStyle"] })
                      }
                    />
                  </div>
                  <div className="set-row">
                    <div>
                      <span className="set-k">首页轮播样式</span>
                      <div className="set-desc">
                        放映厅：无框柔糊浅底画廊（海报立卡与双行药丸播放）搭配非线性弹簧视差切换与右侧进度点，与影院详情页统一。横滑：整屏海报左右滑动。
                      </div>
                    </div>
                    <SetSelect
                      label="首页轮播样式"
                      value={settings.carouselStyle ?? "spotlight"}
                      disabled={busy}
                      options={[
                        { value: "spotlight", label: "放映厅（默认）" },
                        { value: "misty", label: "横滑" },
                      ]}
                      onChange={(v) =>
                        onSettings({ carouselStyle: v as AppSettings["carouselStyle"] })
                      }
                    />
                  </div>
                  <div className="set-row">
                    <div>
                      <span className="set-k">轮播透明标题</span>
                      <div className="set-desc">首页轮播用影片透明 Logo 代替文字标题（无 Logo 时自动用文字）</div>
                    </div>
                    <button
                      type="button"
                      className={`set-sw${settings.carouselLogo ? " on" : ""}`}
                      aria-pressed={settings.carouselLogo}
                      aria-label="轮播透明标题"
                      onClick={() => onSettings({ carouselLogo: !settings.carouselLogo })}
                    />
                  </div>

                  {/* ── [liquid-theme] 主题切换音效 ──
                      默认关闭；音量与开关存 localStorage（纯前端偏好）。
                      四个试听按钮对应液体动画的四个真实阶段，方便用户先听再决定。 */}
                  <div className="set-row">
                    <div>
                      <span className="set-k">主题切换音效</span>
                      <div className="set-desc">
                        深浅切换时配合液体动画的水声（本地合成，不联网）。浅色转深色偏低沉，深色转浅色偏清亮。
                      </div>
                    </div>
                    <button
                      type="button"
                      className={`set-sw${settings.themeSound ? " on" : ""}`}
                      aria-pressed={!!settings.themeSound}
                      aria-label="主题切换音效"
                      onClick={() => onSettings({ themeSound: !settings.themeSound })}
                    />
                  </div>
                  <div className={`set-row set-slider-row${settings.themeSound ? "" : " set-row-dim"}`}>
                    <div>
                      <span className="set-k">音效音量</span>
                      <div className="set-desc">仅影响主题切换音效</div>
                    </div>
                    <div className="set-range-wrap">
                      <input
                        type="range"
                        className="set-range"
                        min={0}
                        max={100}
                        step={5}
                        value={Math.round((settings.themeSoundVolume ?? 0.45) * 100)}
                        disabled={!settings.themeSound}
                        aria-label="主题切换音效音量"
                        onChange={(e) => onSettings({ themeSoundVolume: Number(e.target.value) / 100 })}
                      />
                      <span className="set-range-val">
                        {Math.round((settings.themeSoundVolume ?? 0.45) * 100)}%
                      </span>
                    </div>
                  </div>
                  <div className="set-row set-row-col">
                    <span className="set-k">试听</span>
                    <div className="set-actions">
                      <button type="button" className="set-btn" onClick={() => audition("pour", "darken")}>
                        流出
                      </button>
                      <button type="button" className="set-btn" onClick={() => audition("impact", "darken")}>
                        落底
                      </button>
                      <button type="button" className="set-btn" onClick={() => audition("rise", "lighten")}>
                        上涨
                      </button>
                      <button type="button" className="set-btn" onClick={() => audition("settle", "lighten")}>
                        完成
                      </button>
                    </div>
                  </div>

                </>
              )}

              {/* ── 内容源（[lc-2218] 归位：发现页数据源 + 在线资源 + 字幕源） ── */}
              {tab === "sources" && (
                <>
                  {ALLOW_THIRD_PARTY_SOURCES && (
                    <>
                      <div className="set-sec">发现页数据源</div>
                      {/* [lc-2194] IPTV 直播源：放在「通用」页顶部，用户直接可见（原来在最底部被漏看） */}
                      <div className="set-row set-row-col">
                        <span className="set-k">IPTV 直播源</span>
                        <textarea
                          className="set-ta"
                          rows={2}
                          placeholder={
                            settings.iptvDefaultSources?.length
                              ? `留空使用内置公共聚合源（${settings.iptvDefaultSources.length} 个）；也可填自己的部署地址`
                              : "留空使用内置公共聚合源；也可填自己的部署地址"
                          }
                          value={iptvText}
                          disabled={busy}
                          onChange={(e) => setIptvText(e.target.value)}
                        />
                        <div className="set-actions">
                          <button
                            className="set-btn"
                            disabled={iptvTesting}
                            onClick={() => void testIptv()}
                          >
                            {iptvTesting ? "测试中…" : "测试连接"}
                          </button>
                          <button className="set-btn" disabled={busy} onClick={() => void saveIptv()}>
                            保存
                          </button>
                          <span className="set-note">{iptvNote}</span>
                        </div>
                        <div className="set-desc">
                          发现页 IPTV 栏的数据源。每行一条、最多 4 条；可填部署根地址（自动补
                          /interface.m3u）或完整 M3U 地址（支持 ?relay=1/2、?profile=xxx 与密码路径）；
                          留空使用内置公共聚合源。
                        </div>
                      </div>
                      {ALLOW_ADULT_MODULES && (
                        /* [lc-2217] 短剧 18+ 站源：默认只显示红果；开启需二次确认 + 手动输入确认语 */
                        <div className="set-row">
                          <div>
                            <span className="set-k">短剧 18+ 站源</span>
                            <div className="set-desc">
                              默认只显示红果（公开短剧内容）。开启后才会出现剧果、野果、黑桃等成人站源，
                              仅限年满 18 周岁用户；开启时需手动输入确认语。
                            </div>
                          </div>
                          <button
                            type="button"
                            className={`set-sw${adultOn ? " on" : ""}`}
                            aria-pressed={adultOn}
                            aria-label="短剧 18+ 站源"
                            title="仅限年满 18 周岁用户；开启后出现成人站源"
                            onClick={() => {
                              if (adultOn) {
                                setAdultSourcesEnabled(false);
                                setAdultOn(false);
                                return;
                              }
                              setAdultText("");
                              setAdultAsk(true);
                            }}
                          />
                        </div>
                      )}
                    </>
                  )}
                  <div className="set-sec">{ALLOW_THIRD_PARTY_SOURCES ? "在线资源与字幕" : "字幕源"}</div>
                  {/* [lc-1753] 在线资源搜索：默认关闭；声明「不存储不分发」后手动开启；商店版移除 */}
                  {ALLOW_THIRD_PARTY_SOURCES && (
                    <div className="set-row">
                      <div>
                        <span className="set-k">在线资源搜索</span>
                        <div className="set-desc">
                          本软件不存储、不分发任何影视资源；搜索与播放的内容均由第三方采集接口/规则站点
                          提供（内置少量公共采集接口模板，可自行增删）。 开启即表示你已知悉并同意遵守
                          当地法律法规。 开启后，没有资源的剧集/动漫详情页会显示在线资源搜索面板。
                        </div>
                      </div>
                      <button
                        type="button"
                        className={`set-sw${settings.webrsPanelEnabled ? " on" : ""}`}
                        aria-pressed={!!settings.webrsPanelEnabled}
                        aria-label="在线资源搜索"
                        title="本软件不存储、不分发任何影视资源；内容来自你自行添加的第三方源"
                        onClick={() =>
                          onSettings({ webrsPanelEnabled: !settings.webrsPanelEnabled })
                        }
                      />
                    </div>
                  )}

                  {/* [lc-1781] 字幕源外置管理（subtitle-sources.json）：迅雷哈希/assrt/OpenSubtitles。
                      播放器字幕菜单（uosc「下载字幕」）按列表扇出搜索；哈希匹配仅本地文件可用。 */}
                  <div className="set-row set-row-col">
                    <span className="set-k">字幕源</span>
                    <div className="set-desc">
                      每行固定一个源：开关=启停；右侧按钮点击展开填写**自己的凭证**（留空保存=用
                      应用内置共享凭证，填写即直接顶掉内置，优先级最高）。五路并行搜索，失败自动跳过。
                    </div>
                    {/* 迅雷：免账号，只有开关 */}
                    <div className="set-row">
                      <button
                        type="button"
                        className={`set-sw${subEnabled("xunlei") ? " on" : ""}`}
                        aria-pressed={subEnabled("xunlei")}
                        aria-label="迅雷源启停"
                        onClick={() => toggleSub("xunlei")}
                      />
                      <span className="sp-badge sp-xunlei" style={{ flex: "0 0 96px", textAlign: "center" }}>迅雷</span>
                      <span className="set-desc" style={{ flex: 1 }}>官方接口 · 按文件哈希精确匹配 · 免账号</span>
                    </div>
                    {/* assrt */}
                    <div className="set-row set-row-col" style={{ gap: 6 }}>
                      <div className="set-row" style={{ flex: 1, gap: 10 }}>
                        <button
                          type="button"
                          className={`set-sw${subEnabled("assrt") ? " on" : ""}`}
                          aria-pressed={subEnabled("assrt")}
                          aria-label="assrt 源启停"
                          onClick={() => toggleSub("assrt")}
                        />
                        <span className="sp-badge sp-assrt" style={{ flex: "0 0 96px", textAlign: "center" }}>assrt</span>
                        <span className="set-desc" style={{ flex: 1 }}>中文字幕库</span>
                        <button
                          type="button"
                          className={`sub-cred-btn${settings.subAssrtTokenSet ? " on" : ""}`}
                          onClick={() => setCredOpen(credOpen === "assrt" ? null : "assrt")}
                        >
                          {settings.subAssrtTokenSet ? "自定义密钥已保存 · 点击修改" : "默认内置 · 点击使用自定义密钥"}
                        </button>
                      </div>
                      {credOpen === "assrt" && (
                        <div className="set-row" style={{ gap: 8, paddingLeft: 40 }}>
                          <input
                            className="set-input"
                            style={{ flex: 1 }}
                            autoFocus
                            placeholder="assrt 自定义 token"
                            value={subKeyId}
                            onChange={(e) => setSubKeyId(e.target.value)}
                          />
                          <button
                            className="set-btn"
                            onClick={() => {
                              onSettings({ subAssrtToken: subKeyId.trim() });
                              setSubKeyId("");
                              setCredOpen(null);
                              setSubNote(subKeyId.trim() ? "assrt：自定义密钥已启用（优先于内置）" : "assrt：已恢复内置共享");
                            }}
                          >
                            保存
                          </button>
                        </div>
                      )}
                    </div>
                    {/* OpenSubtitles */}
                    <div className="set-row set-row-col" style={{ gap: 6 }}>
                      <div className="set-row" style={{ flex: 1, gap: 10 }}>
                        <button
                          type="button"
                          className={`set-sw${subEnabled("opensubtitles") ? " on" : ""}`}
                          aria-pressed={subEnabled("opensubtitles")}
                          aria-label="OpenSubtitles 源启停"
                          onClick={() => toggleSub("opensubtitles")}
                        />
                        <span className="sp-badge sp-osub" style={{ flex: "0 0 96px", textAlign: "center" }}>OpenSubs</span>
                        <span className="set-desc" style={{ flex: 1 }}>国际库 · 哈希精确</span>
                        <button
                          type="button"
                          className={`sub-cred-btn${settings.subOsubKeySet ? " on" : ""}`}
                          onClick={() => setCredOpen(credOpen === "osub" ? null : "osub")}
                        >
                          {settings.subOsubKeySet ? "自定义密钥已保存 · 点击修改" : "默认内置 · 点击使用自定义密钥"}
                        </button>
                      </div>
                      {credOpen === "osub" && (
                        <div className="set-row" style={{ gap: 8, paddingLeft: 40 }}>
                          <input
                            className="set-input"
                            style={{ flex: 1 }}
                            autoFocus
                            placeholder="OpenSubtitles 自定义 Api-Key"
                            value={subKeyOsub}
                            onChange={(e) => setSubKeyOsub(e.target.value)}
                          />
                          <button
                            className="set-btn"
                            onClick={() => {
                              onSettings({ subOsubKey: subKeyOsub.trim() });
                              setSubKeyOsub("");
                              setCredOpen(null);
                              setSubNote(subKeyOsub.trim() ? "OpenSubtitles：自定义密钥已启用" : "OpenSubtitles：已恢复内置共享");
                            }}
                          >
                            保存
                          </button>
                        </div>
                      )}
                    </div>
                    {/* ACG 论坛 */}
                    <div className="set-row set-row-col" style={{ gap: 6 }}>
                      <div className="set-row" style={{ flex: 1, gap: 10 }}>
                        <button
                          type="button"
                          className={`set-sw${subEnabled("acgrip") ? " on" : ""}`}
                          aria-pressed={subEnabled("acgrip")}
                          aria-label="ACG 论坛源启停"
                          onClick={() => toggleSub("acgrip")}
                        />
                        <span className="sp-badge sp-assrt" style={{ flex: "0 0 96px", textAlign: "center" }}>ACG</span>
                        <span className="set-desc" style={{ flex: 1 }}>bbs.acgrip.com · 附件下载需账号</span>
                        <button
                          type="button"
                          className={`sub-cred-btn${settings.acgUserSet ? " on" : ""}`}
                          onClick={() => setCredOpen(credOpen === "acg" ? null : "acg")}
                        >
                          {settings.acgUserSet ? "账号已保存 · 点击修改" : "点击填写账号（游客可搜索）"}
                        </button>
                      </div>
                      {credOpen === "acg" && (
                        <div className="set-row" style={{ gap: 8, paddingLeft: 40 }}>
                          <input
                            className="set-input"
                            style={{ flex: 1 }}
                            autoFocus
                            placeholder="论坛用户名"
                            value={acgUser}
                            onChange={(e) => setAcgUser(e.target.value)}
                          />
                          <input
                            className="set-input"
                            style={{ flex: 1 }}
                            type="password"
                            placeholder="论坛密码"
                            value={acgPass}
                            onChange={(e) => setAcgPass(e.target.value)}
                          />
                          <button
                            className="set-btn"
                            onClick={() => {
                              if (acgUser.trim() !== "" && acgPass.trim() === "") {
                                setSubNote("ACG：密码不能为空");
                                return;
                              }
                              onSettings({ acgUser: acgUser.trim(), acgPass: acgPass.trim() });
                              setAcgUser("");
                              setAcgPass("");
                              setCredOpen(null);
                              setSubNote(acgUser.trim() ? "ACG：账号已保存（下载时自动登录）" : "ACG：已登出（游客模式）");
                            }}
                          >
                            保存
                          </button>
                        </div>
                      )}
                    </div>
                    {/* SubHD */}
                    <div className="set-row set-row-col" style={{ gap: 6 }}>
                      <div className="set-row" style={{ flex: 1, gap: 10 }}>
                        <button
                          type="button"
                          className={`set-sw${subEnabled("subhd") ? " on" : ""}`}
                          aria-pressed={subEnabled("subhd")}
                          aria-label="SubHD 源启停"
                          onClick={() => toggleSub("subhd")}
                        />
                        <span className="sp-badge sp-assrt" style={{ flex: "0 0 96px", textAlign: "center" }}>SubHD</span>
                        <span className="set-desc" style={{ flex: 1 }}>subhd.me · 下载需账号</span>
                        <button
                          type="button"
                          className={`sub-cred-btn${settings.subhdEmailSet ? " on" : ""}`}
                          onClick={() => setCredOpen(credOpen === "subhd" ? null : "subhd")}
                        >
                          {settings.subhdEmailSet ? "账号已保存 · 点击修改" : "点击填写账号（游客可搜索）"}
                        </button>
                      </div>
                      {credOpen === "subhd" && (
                        <div className="set-row" style={{ gap: 8, paddingLeft: 40 }}>
                          <input
                            className="set-input"
                            style={{ flex: 1 }}
                            autoFocus
                            placeholder="SubHD 邮箱"
                            value={sbEmail}
                            onChange={(e) => setSbEmail(e.target.value)}
                          />
                          <input
                            className="set-input"
                            style={{ flex: 1 }}
                            type="password"
                            placeholder="SubHD 密码"
                            value={sbPass}
                            onChange={(e) => setSbPass(e.target.value)}
                          />
                          <button
                            className="set-btn"
                            onClick={() => {
                              if (sbEmail.trim() !== "" && sbPass.trim() === "") {
                                setSubNote("SubHD：密码不能为空");
                                return;
                              }
                              onSettings({ subhdEmail: sbEmail.trim(), subhdPass: sbPass.trim() });
                              setSbEmail("");
                              setSbPass("");
                              setCredOpen(null);
                              setSubNote(sbEmail.trim() ? "SubHD：账号已保存（下载时自动登录）" : "SubHD：已清空账号（仅游客搜索）");
                            }}
                          >
                            保存
                          </button>
                        </div>
                      )}
                    </div>
                    {/* [lc-2230] 光鸭匿名源：无需账号，只有启停 */}
                    <div className="set-row" style={{ gap: 10 }}>
                      <button
                        type="button"
                        className={`set-sw${subEnabled("guangya") ? " on" : ""}`}
                        aria-pressed={subEnabled("guangya")}
                        aria-label="光鸭字幕源启停"
                        onClick={() => toggleSub("guangya")}
                      />
                      <span className="sp-badge sp-guangya" style={{ flex: "0 0 96px", textAlign: "center" }}>光鸭</span>
                      <span className="set-desc" style={{ flex: 1 }}>匿名接口 · 按番号匹配</span>
                    </div>
                    {subNote && <span className="set-note">{subNote}</span>}
                  </div>
                </>
              )}

              {/* [lc-2218] 性能（从「外观」并入播放与画质） */}
              {tab === "playback" && (
                <>
                  <div className="set-sec">性能</div>
                  <div className="set-row">
                    <div>
                      <span className="set-k">性能模式</span>
                      <div className="set-desc">关闭动画与磨砂效果，低配机更流畅</div>
                    </div>
                    <button
                      type="button"
                      className={`set-sw${settings.perfMode ? " on" : ""}`}
                      aria-pressed={settings.perfMode}
                      aria-label="性能模式"
                      onClick={() => onSettings({ perfMode: !settings.perfMode })}
                    />
                  </div>
                </>
              )}

              {/* ── 弹幕 ── */}
              {tab === "danmu" && (
                <>
                  {/* ── B 站账号 ── */}
                  <div className="set-sec">B 站弹幕</div>
                  <div className="set-row">
                    <span className="set-k">B 站账号</span>
                    <span className="set-v">
                      {bili === null
                        ? "检测中…"
                        : bili.loggedIn
                          ? `已登录${bili.uname ? ` · ${bili.uname}` : ""}`
                          : bili.cookiePresent
                            ? `未登录（Cookie ${bili.status === "expired" ? "已过期" : "无效"}）`
                            : "未登录"}
                    </span>
                  </div>
                  <div className="set-row set-row-col">
                    <span className="set-k">Cookie / SESSDATA</span>
                    <textarea
                      className="set-ta"
                      rows={2}
                      placeholder="粘贴完整 Cookie（含 SESSDATA=…），或只粘贴 SESSDATA 的值"
                      value={biliCookie}
                      disabled={biliBusy}
                      onChange={(e) => setBiliCookie(e.target.value)}
                    />
                    <div className="set-actions">
                      <button
                        className="set-btn"
                        disabled={biliBusy || !biliCookie.trim()}
                        onClick={saveBili}
                      >
                        {biliBusy ? "处理中…" : "保存并验证"}
                      </button>
                      <button className="set-btn" disabled={biliBusy} onClick={refreshBili}>
                        刷新状态
                      </button>
                      <button
                        className="set-btn primary"
                        disabled={biliQrPhase === "loading"}
                        onClick={startQrLogin}
                      >
                        {biliQrPhase === "loading" ? "获取二维码…" : "扫码登录"}
                      </button>
                      {bili?.cookiePresent && (
                        <button className="set-btn danger" disabled={biliBusy} onClick={clearBili}>
                          退出登录
                        </button>
                      )}
                      {biliNote && <span className="set-note">{biliNote}</span>}
                    </div>
                    {/* [bili-qr] 扫码登录层：二维码由后端渲染成 SVG data URI */}
                    {biliQrPhase !== "idle" && (
                      <div className="set-qr">
                        {(biliQrPhase === "waiting" || biliQrPhase === "scanned") && biliQr ? (
                          <>
                            <img
                              className="set-qr-img"
                              src={biliQr.image}
                              alt="B 站登录二维码"
                            />
                            <div className={`set-qr-tip${biliQrPhase === "scanned" ? " ok" : ""}`}>
                              {biliQrNote}
                            </div>
                            <button className="set-btn" onClick={cancelQrLogin}>
                              取消
                            </button>
                          </>
                        ) : biliQrPhase === "expired" || biliQrPhase === "error" ? (
                          <>
                            <div className="set-qr-tip err">{biliQrNote}</div>
                            <div className="set-qr-actions">
                              <button className="set-btn primary" onClick={startQrLogin}>
                                刷新二维码
                              </button>
                              <button className="set-btn" onClick={cancelQrLogin}>
                                关闭
                              </button>
                            </div>
                          </>
                        ) : biliQrPhase === "success" ? (
                          <>
                            <div className="set-qr-tip ok">{biliQrNote}</div>
                            <button className="set-btn" onClick={cancelQrLogin}>
                              完成
                            </button>
                          </>
                        ) : (
                          <div className="set-qr-tip">{biliQrNote}</div>
                        )}
                      </div>
                    )}
                    <div className="set-desc">
                      登录态可绕过 B 站匿名风控、提升弹幕获取成功率。浏览器登录 bilibili.com 后，
                      在开发者工具 → Application → Cookies 复制 SESSDATA（或整段 Cookie）。
                      Cookie 仅保存在本机 mpv 脚本目录（bili_cookie.txt），不会写入日志。
                    </div>
                  </div>

                  {/* ── Node 环境 / 一键自建源 ── */}
                  <div className="set-sec">接口与引擎</div>
                  <div className="set-row">
                    <div>
                      <span className="set-k">Node.js 环境</span>
                      <div className="set-desc">
                        {node === null
                          ? "检测中…"
                          : node.found
                            ? `已检测到 ${node.version}（${node.path}）`
                            : "未检测到 Node.js。自建弹幕源与弹幕服务需要本机安装 Node.js（建议 LTS 版本）。"}
                      </div>
                    </div>
                    <div style={{ display: "flex", gap: 8, flexWrap: "wrap", justifyContent: "flex-end" }}>
                      <button className="set-btn" onClick={() => void refreshNode()}>
                        重新检测
                      </button>
                      {node?.found && (
                        <button className="set-btn" disabled={nodeBusy} onClick={() => void setupBuiltin()}>
                          {nodeBusy ? "配置中…" : "一键配置自建弹幕源"}
                        </button>
                      )}
                      {node && !node.found && (
                        <button
                          className="set-btn"
                          onClick={() => void openExternal("https://nodejs.org/zh-cn/download")}
                        >
                          安装指引
                        </button>
                      )}
                    </div>
                  </div>
                  {setupNote && <div className="set-note">{setupNote}</div>}

                  <div className="set-row">
                    <div>
                      <span className="set-k">自建弹幕接口</span>
                      <div className="set-desc">
                        内置 danmu_api 本地独立运行（零配置），聚合多平台弹幕；未命中自动降级内置 B站。
                        也可填写自部署地址覆盖内置源。
                      </div>
                    </div>
                    <button
                      type="button"
                      className={`set-sw${settings.danmuApiEnabled ? " on" : ""}`}
                      aria-pressed={settings.danmuApiEnabled}
                      aria-label="自建弹幕接口"
                      onClick={() => saveDanmu(!settings.danmuApiEnabled, dmBases)}
                    />
                  </div>

                  {/* [lc-1780] 弹弹play 兼容源（外置 danmaku-api-sources.json）：
                      增删/启停/排序；首个启用的为默认源，传输层失败按序自动切换。
                      mpv 侧脚本加载时读一次，改动需重启播放器生效。 */}
                  <div className="set-row set-row-col">
                    <span className="set-k">弹弹play 兼容源</span>
                    <div className="set-desc">
                      弹弹play 弹幕库来源（弹弹play API 兼容端点），与自建弹幕接口、B 站三源叠加。
                      自上而下为优先级，请求失败自动切下一个；自定义源需兼容 dandanplay 开放 API。
                      修改后需重启播放器（mpv）生效。列表存本机 danmaku-api-sources.json。
                    </div>
                    {ddSources.map((s, i) => (
                      <div className="set-row" key={`${i}-${s.baseUrl}`}>
                        <button
                          type="button"
                          className={`set-sw${s.enabled ? " on" : ""}`}
                          aria-pressed={s.enabled}
                          aria-label={`${s.name} 启停`}
                          onClick={() => {
                            const next = ddSources.map((x, j) => (j === i ? { ...x, enabled: !x.enabled } : x));
                            setDdSources(next);
                            void saveDdSources(next);
                          }}
                        />
                        <input
                          className="set-input"
                          style={{ flex: "0 0 150px" }}
                          value={s.name}
                          placeholder="名称"
                          onChange={(e) => {
                            const next = ddSources.map((x, j) => (j === i ? { ...x, name: e.target.value } : x));
                            setDdSources(next);
                          }}
                          onBlur={() => void saveDdSources(ddSources)}
                        />
                        <input
                          className="set-input"
                          style={{ flex: 1 }}
                          value={s.baseUrl}
                          placeholder="https://…（dandanplay 兼容 API）"
                          onChange={(e) => {
                            const next = ddSources.map((x, j) => (j === i ? { ...x, baseUrl: e.target.value } : x));
                            setDdSources(next);
                          }}
                          onBlur={() => void saveDdSources(ddSources)}
                        />
                        <button
                          className="set-btn"
                          title="上移（提高优先级）"
                          disabled={i === 0}
                          onClick={() => {
                            const next = ddSources.slice();
                            [next[i - 1], next[i]] = [next[i], next[i - 1]];
                            setDdSources(next);
                            void saveDdSources(next);
                          }}
                        >
                          ↑
                        </button>
                        <button
                          className="set-btn"
                          title="删除此源"
                          onClick={() => {
                            const next = ddSources.filter((_, j) => j !== i);
                            setDdSources(next);
                            void saveDdSources(next);
                          }}
                        >
                          ✕
                        </button>
                      </div>
                    ))}
                    <div className="set-actions">
                      <input
                        className="set-input"
                        style={{ flex: "0 0 150px" }}
                        placeholder="新源名称"
                        value={ddNewName}
                        onChange={(e) => setDdNewName(e.target.value)}
                      />
                      <input
                        className="set-input"
                        style={{ flex: 1 }}
                        placeholder="https://…（dandanplay 兼容 API 根地址）"
                        value={ddNewUrl}
                        onChange={(e) => setDdNewUrl(e.target.value)}
                        onKeyDown={(e) => {
                          if (e.key === "Enter") void addDdSource();
                        }}
                      />
                      <button
                        className="set-btn"
                        disabled={!ddNewUrl.trim()}
                        onClick={() => void addDdSource()}
                      >
                        添加
                      </button>
                      <span className="set-note">{ddNote}</span>
                    </div>
                    {/* [lc-1788] 弹弹play 自定义凭证：填写即**优先于内置**（直接顶掉内置共享凭证，
                        lua dd_custom_credentials 覆盖链）；留空保存=恢复内置。只存本机 config.json。 */}
                    <div className="set-row" style={{ flexWrap: "wrap" }}>
                      <span className="set-k" style={{ flex: "0 0 100%" }}>
                        弹弹play 自定义凭证
                      </span>
                      <input
                        className="set-input"
                        style={{ flex: 1 }}
                        placeholder={
                          settings.danmuDdAppIdSet
                            ? "AppId 已设置（清空两个框并保存 = 恢复内置）"
                            : "AppId（留空 = 使用内置共享凭证）"
                        }
                        onChange={(e) => setDdCredId(e.target.value)}
                      />
                      <input
                        className="set-input"
                        style={{ flex: 1 }}
                        placeholder={settings.danmuDdSecretSet ? "Secret 已设置" : "Secret（留空 = 内置）"}
                        onChange={(e) => setDdCredSecret(e.target.value)}
                      />
                      <button
                        className="set-btn"
                        onClick={() => {
                          onSettings({ danmuDdAppId: ddCredId.trim(), danmuDdSecret: ddCredSecret.trim() });
                          setDdCredId("");
                          setDdCredSecret("");
                          setDdNote(
                            ddCredId.trim() && ddCredSecret.trim()
                              ? "已启用自定义凭证（优先于内置，重启播放器生效）"
                              : ddCredId.trim() || ddCredSecret.trim()
                                ? "AppId 与 Secret 需成对填写；本次未保存"
                                : "已清空自定义凭证，恢复内置共享（重启播放器生效）",
                          );
                        }}
                      >
                        保存凭证
                      </button>
                    </div>
                    {/* [lc-2166] 兜底阈值行已随「三源全拉」退役删除：三个弹幕源恒拉叠加，不再有阈值判定 */}
                  </div>
                  <div className="set-row set-row-col">
                    <span className="set-k">服务地址</span>
                    <textarea
                      className="set-ta"
                      rows={2}
                      placeholder={"留空即用内置源（本机自动启动）\n如需覆盖：http://192.168.31.170:9321/你的TOKEN"}
                      value={dmBases}
                      disabled={busy}
                      onChange={(e) => setDmBases(e.target.value)}
                      onBlur={() => saveDanmu(settings.danmuApiEnabled, dmBases)}
                    />
                    <div className="set-actions">
                      <input
                        className="set-input set-diag-kw"
                        placeholder="测试关键词（留空=当前播放标题/内置词）"
                        value={diagKeyword}
                        disabled={diagRunning}
                        onChange={(e) => setDiagKeyword(e.target.value)}
                        onKeyDown={(e) => {
                          if (e.key === "Enter" && !diagRunning) void runDiagnose();
                        }}
                      />
                      <button
                        className="set-btn"
                        disabled={diagRunning}
                        onClick={() => void runDiagnose()}
                      >
                        {diagRunning ? "诊断中…" : "诊断"}
                      </button>
                      <button
                        className="set-btn"
                        disabled={dmTesting}
                        onClick={testDanmu}
                      >
                        {dmTesting ? "测试中…" : "测试连接"}
                      </button>
                      <button
                        className="set-btn"
                        disabled={busy}
                        onClick={() => saveDanmu(settings.danmuApiEnabled, dmBases)}
                      >
                        保存
                      </button>
                      <span className="set-note">{dmNote}</span>
                    </div>
                    <div className="set-desc">
                      每行一条（最多 4 条，故障转移）。地址只存本机，不写入 mpv 配置。
                      内置弹幕源需要本机安装 Node.js；未安装时会自动降级为内置 B 站弹幕。
                    </div>
                    {/* [danmaku-diagnose] 诊断结果面板：逐项 ✅/⚠️/❌ + 说明 + 耗时 */}
                    {(diagRunning || diagResult || diagError) && (
                      <div className="set-diag">
                        <div className="set-diag-head">
                          <span className="set-k">诊断结果</span>
                          {diagResult && (
                            <span className="set-diag-src">
                              关键词：{diagResult.keyword}（
                              {DIAG_SOURCE_LABEL[diagResult.keywordSource] ??
                                diagResult.keywordSource}
                              ）
                            </span>
                          )}
                          <button
                            className="set-btn"
                            disabled={!diagResult}
                            onClick={() => void copyDiag()}
                          >
                            {diagCopied ? "已复制" : "复制诊断信息"}
                          </button>
                        </div>
                        {diagError && <div className="set-diag-err">诊断失败：{diagError}</div>}
                        {diagResult && (
                          <ul className="set-diag-list">
                            {diagResult.checks.map((c) => (
                              <li key={c.id} className={`set-diag-item ${c.status}`}>
                                <span className="set-diag-ico">{diagIcon(c.status)}</span>
                                <span className="set-diag-label">{c.label}</span>
                                <span className="set-diag-time">{c.timeMs}ms</span>
                                <span className="set-diag-detail">{c.detail}</span>
                              </li>
                            ))}
                          </ul>
                        )}
                        {diagRunning && (
                          <div className="set-diag-run">正在检查…（每项最长 5s）</div>
                        )}
                      </div>
                    )}
                  </div>
                  <div className="set-row">
                    <div>
                      <span className="set-k">弹幕引擎</span>
                      <div className="set-desc">
                        Rust 为测试版：自建源（danmu_api）走 Rust，B 站等其余端点仍由 Node 承担。
                        {!settings.danmuApiEnabled && "（需先启用「自建弹幕接口」）"}
                      </div>
                    </div>
                    <SetSelect
                      label="弹幕引擎"
                      value={settings.danmuEngine ?? "node"}
                      disabled={busy || !settings.danmuApiEnabled}
                      options={[
                        { value: "node", label: "Node（默认/稳定）" },
                        { value: "rust", label: "Rust（测试版）" },
                      ]}
                      onChange={(v) =>
                        saveDanmu(settings.danmuApiEnabled, dmBases, v as "node" | "rust")
                      }
                    />
                  </div>

                  {/* ── [lc-2364] Pixiv 相关设置**已随图库页一起搁置隐藏**。
                      保留代码：去掉下面这行的 `false &&` 即可恢复（注意要包一层表达式容器）。 ── */}
                  <div style={{ display: "none" }}>
                  {/* ── [lc-2358] Pixiv 登录（可选）──
                      排行/搜索/详情**无需登录**即可用；这里只解锁「关注新作」。
                      凭据形态是浏览器 cookie（不是 OAuth），用户从 F12 复制即可。
                      **只存本机 config.json，绝不入库、绝不回显**。 */}
                  <div className="set-sec">Pixiv 登录（可选）</div>
                  <div className="set-row set-row-col">
                    <span className="set-k">登录凭据</span>
                    <div className="set-desc">
                      排行、搜索、详情无需登录即可浏览。关注新作需要你自己的 Pixiv 登录状态。
                      在浏览器登录 pixiv 后，从开发者工具 → Application → Cookies 复制整段
                      Cookie 粘到下面。仅保存在本机，不会上传也不会写进日志。
                    </div>
                    <input
                      className="set-input"
                      type="password"
                      placeholder="粘贴 Cookies（含 PHPSESSID=… 的整段）"
                      value={pixivCookie}
                      disabled={busy}
                      onChange={(e) => setPixivCookie(e.target.value)}
                      onBlur={() => {
                        const v = pixivCookie.trim();
                        if (v !== (settings.pixivCookie ?? "")) {
                          onSettings({ pixivCookie: v });
                        }
                      }}
                    />
                    <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
                      <button
                        className="set-btn"
                        onClick={async () => {
                          try {
                            const r = await invoke<{ ok: boolean; hint: string }>("pixiv_login_window");
                            setPixivNote(r.hint || "已打开登录窗口");
                          } catch (e) {
                            setPixivNote(String(e));
                          }
                        }}
                      >
                        一键登录（推荐）
                      </button>
                      <button
                        className="set-btn"
                        disabled={!settings.pixivCookie}
                        onClick={() => {
                          void invoke("pixiv_logout").then(() => {
                            setPixivCookie("");
                            onSettings({ pixivCookie: "" });
                            setPixivNote("已退出");
                          });
                        }}
                      >
                        退出
                      </button>
                    </div>
                    {pixivNote && <div className="set-note">{pixivNote}</div>}
                  </div>

                  <div className="set-row set-row-col">
                    <span className="set-k">访问代理</span>
                    <div className="set-desc">
                      本机到 pixiv 的连接可能在 TLS 握手阶段被中断，此时需要代理才能加载排行与搜索。
                      图片不需要代理（走自建镜像）。格式：http://127.0.0.1:端口 或 socks5://…
                      留空则不启用。
                    </div>
                    <input
                      className="set-input"
                      placeholder="http://127.0.0.1:7890"
                      value={pixivProxy}
                      disabled={busy}
                      onChange={(e) => setPixivProxy(e.target.value)}
                      onBlur={() => {
                        const v = pixivProxy.trim();
                        if (v !== (settings.pixivProxy ?? "")) {
                          onSettings({ pixivProxy: v });
                        }
                      }}
                    />
                    <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
                      <button
                        className="set-btn"
                        disabled={pixivTestBusy}
                        onClick={async () => {
                          setPixivTestBusy(true);
                          setPixivTestResult(null);
                          try {
                            const r = await invoke<{
                              ok: boolean; ms: number; items?: number; error?: string; via: string; proxy: string;
                            }>("pixiv_test", { proxyOverride: pixivProxy.trim() || null });
                            setPixivTestResult(r);
                          } catch (e) {
                            setPixivTestResult({
                              ok: false, ms: 0, error: String(e), via: "未知", proxy: "",
                            });
                          } finally {
                            setPixivTestBusy(false);
                          }
                        }}
                      >
                        {pixivTestBusy ? "测试中…" : "测试连通性"}
                      </button>
                      {pixivTestResult && (
                        <span
                          className="set-desc"
                          style={{ color: pixivTestResult.ok ? "var(--accent)" : "var(--danger)" }}
                        >
                          {pixivTestResult.ok
                            ? `✅ 通（${pixivTestResult.via}，${pixivTestResult.ms}ms，${pixivTestResult.items ?? 0} 条）`
                            : `❌ 不通（${pixivTestResult.via}，${pixivTestResult.ms}ms）`}
                        </span>
                      )}
                    </div>
                    {pixivTestResult && !pixivTestResult.ok && pixivTestResult.error && (
                      <div className="set-desc" style={{ color: "var(--muted)", wordBreak: "break-all" }}>
                        {pixivTestResult.error}
                      </div>
                    )}
                  </div>

                  </div>
                  {/* ── [lc-2353] 外部平台弹幕源 ── */}
                  <div className="set-sec">外部平台弹幕源</div>
                  <div className="set-row set-row-col">
                    <span className="set-k">腾讯视频</span>
                    <div className="set-desc">
                      经 360kan 检索腾讯播放页取 vid，再拉取该集弹幕。与自建源、B 站、
                      弹弹play 并行叠加，按条目去重合并。
                    </div>
                    <button
                      type="button"
                      className={`set-sw${settings.danmuTencentEnabled !== false ? " on" : ""}`}
                      aria-pressed={settings.danmuTencentEnabled !== false}
                      aria-label="腾讯视频弹幕源"
                      onClick={() =>
                        onSettings({ danmuTencentEnabled: settings.danmuTencentEnabled === false })
                      }
                    />
                  </div>
                  <div className="set-row set-row-col">
                    <span className="set-k">爱奇艺</span>
                    <div className="set-desc">
                      按集检索爱奇艺并拉取该集弹幕。覆盖 B 站没有的国产剧与独播番。
                    </div>
                    <button
                      type="button"
                      className={`set-sw${settings.danmuIqiyiEnabled !== false ? " on" : ""}`}
                      aria-pressed={settings.danmuIqiyiEnabled !== false}
                      aria-label="爱奇艺弹幕源"
                      onClick={() =>
                        onSettings({ danmuIqiyiEnabled: settings.danmuIqiyiEnabled === false })
                      }
                    />
                  </div>
                  <div className="set-row set-row-col">
                    <span className="set-k">优酷</span>
                    <div className="set-desc">
                      优酷没有可用的检索接口，只能按视频 id 拉取，自动播放链路拿不到 id。
                      开启后仅在手动指定视频时才生效。
                    </div>
                    <button
                      type="button"
                      className={`set-sw${settings.danmuYoukuEnabled === true ? " on" : ""}`}
                      aria-pressed={settings.danmuYoukuEnabled === true}
                      aria-label="优酷弹幕源"
                      onClick={() =>
                        onSettings({ danmuYoukuEnabled: settings.danmuYoukuEnabled !== true })
                      }
                    />
                  </div>

                  {/* ── [lc-2348] 弹幕屏蔽 ── */}
                  <div className="set-sec">弹幕屏蔽</div>
                  <div className="set-row set-row-col">
                    <span className="set-k">屏蔽类型</span>
                    <div className="set-desc">
                      勾选的类型在加载时整类丢弃。与 MPV 侧 Ctrl+K 快捷键菜单写同一份文件。
                    </div>
                    <div className="set-chips">
                      {(filterState?.availableTypes ?? []).map((key) => {
                        const on = (filterState?.blockTypes ?? []).includes(key);
                        return (
                          <button
                            key={key}
                            type="button"
                            className={`set-chip${on ? " on" : ""}`}
                            aria-pressed={on}
                            disabled={filterBusy || !filterState}
                            onClick={() => toggleBlockType(key)}
                          >
                            {BLOCK_TYPE_LABELS[key] ?? key}
                          </button>
                        );
                      })}
                    </div>
                  </div>
                  <div className="set-row set-row-col">
                    <span className="set-k">屏蔽词</span>
                    <textarea
                      className="set-ta"
                      rows={5}
                      placeholder={"每行一条，按 Lua pattern 匹配\n例如：\n广告\n%d+集\n%s*第%s*%d+%s*集"}
                      value={filterText}
                      disabled={filterBusy || !filterState}
                      onChange={(e) => setFilterText(e.target.value)}
                      onBlur={() => {
                        const next = filterText.trim();
                        const cur = (filterState?.blacklist ?? []).join("\n");
                        if (next !== cur) void saveFilter({ blacklist: filterText });
                      }}
                    />
                    <div className="set-desc">
                      用 Lua pattern 而非正则：数字写 <code>%d</code>、空白写 <code>%s</code>、
                      任意字符写 <code>.</code>、重复写 <code>+</code> / <code>*</code>。
                      不支持 <code>\b</code>、<code>(?=)</code>、<code>{"{n,m}"}</code>。
                      失去焦点时自动保存，下次加载弹幕生效。
                    </div>
                  </div>
                  {filterNote && (
                    <div className="set-row">
                      <span className="set-desc">{filterNote}</span>
                    </div>
                  )}

                </>
              )}

              {/* ── 账号 ── */}
              {tab === "account" && (
                <>
                  <div className="set-row">
                    <span className="set-k">当前账号</span>
                    <span className="set-v">{loggedIn ? user || "—" : "未登录"}</span>
                  </div>
                  <div className="set-row">
                    <span className="set-k">服务器</span>
                    <span className="set-v">{server || "—"}</span>
                  </div>
                  {/* [lc-1623] 飞牛未登录（游客态）→ 给「登录飞牛」入口；已登录 → 仍是「退出登录」。
                      BGM 追番与飞牛已解耦，未登录飞牛不影响 BGM。 */}
                  {loggedIn ? (
                    <div className="set-row">
                      <span className="set-k">退出登录</span>
                      {confirmLogout ? (
                        <div className="set-confirm">
                          <span className="set-confirm-q">退出后需重新登录，确定？</span>
                          <button className="set-btn" disabled={busy} onClick={() => setConfirmLogout(false)}>
                            取消
                          </button>
                          <button
                            className="set-btn danger"
                            disabled={busy}
                            onClick={() => {
                              setConfirmLogout(false);
                              onLogout();
                            }}
                          >
                            确定退出
                          </button>
                        </div>
                      ) : (
                        <button className="set-btn danger" onClick={() => setConfirmLogout(true)}>
                          退出登录
                        </button>
                      )}
                    </div>
                  ) : (
                    <div className="set-row">
                      <div>
                        <span className="set-k">飞牛登录</span>
                        <div className="set-desc">未登录飞牛时，Bangumi 追番等功能仍照常可用</div>
                      </div>
                      <button className="set-btn" onClick={() => onLogin?.()}>
                        登录飞牛
                      </button>
                    </div>
              )}

                </>
              )}

              {/* ── 缓存 ── */}
              {tab === "general" && (
                <>
                  <div className="set-sec">手柄</div>
                  <div className="set-row">
                    <div>
                      <span className="set-k">手柄操作</span>
                      <div className="set-desc">用 Xbox 布局手柄浏览界面、控制播放</div>
                    </div>
                    <button
                      type="button"
                      className={`set-sw${padEnabled ? " on" : ""}`}
                      aria-pressed={padEnabled}
                      aria-label="手柄操作"
                      onClick={() => onSettings({ gamepadEnabled: !padEnabled })}
                    />
                  </div>
                  <div className="set-row">
                    <div>
                      <span className="set-k">连接状态</span>
                      <div className="set-desc">浏览器需先按一下手柄才会识别设备</div>
                    </div>
                    <div className="set-pad-status">
                      <span className={`set-pad-dot${padConn.connected ? " on" : " off"}`} />
                      <span className="set-pad-name" title={padConn.name}>
                        {padConn.connected ? padConn.name || "已连接" : "未检测到"}
                      </span>
                      <button
                        type="button"
                        className="set-btn"
                        onClick={() => void detectPad()}
                      >
                        检测
                      </button>
                    </div>
                  </div>
                  {(
                    [
                      {
                        key: "stickDeadzone",
                        label: "摇杆死区",
                        desc: "低于此值视为没有推杆（0.10–0.50）",
                        fmt: (v: number) => v.toFixed(2),
                      },
                      {
                        key: "directionThreshold",
                        label: "方向阈值",
                        desc: "推杆超过此值才触发方向（0.20–0.80）",
                        fmt: (v: number) => v.toFixed(2),
                      },
                      {
                        key: "repeatDelay",
                        label: "长按延迟",
                        desc: "按住多久开始连续移动（100–800ms）",
                        fmt: (v: number) => `${Math.round(v)}ms`,
                      },
                      {
                        key: "repeatInterval",
                        label: "连跳间隔",
                        desc: "连续移动的间隔（50–400ms）",
                        fmt: (v: number) => `${Math.round(v)}ms`,
                      },
                    ] as const
                  ).map((s) => {
                    const range = GAMEPAD_RANGES[s.key];
                    return (
                      <div className="set-row set-pad-slider" key={s.key}>
                        <div>
                          <span className="set-k">{s.label}</span>
                          <div className="set-desc">{s.desc}</div>
                        </div>
                        <div className="set-range-wrap">
                          <input
                            type="range"
                            className="set-range"
                            min={range.min}
                            max={range.max}
                            step={range.step}
                            value={padValues[s.key]}
                            disabled={!padEnabled}
                            aria-label={s.label}
                            onChange={(e) => setPadNum(s.key, Number(e.target.value))}
                          />
                          <span className="set-range-val">{s.fmt(padValues[s.key])}</span>
                        </div>
                      </div>
                    );
                  })}
                  <div className="set-pad-keys" aria-label="手柄按键说明">
                    {GAMEPAD_KEY_TABLE.map((k) => (
                      <div className="set-pad-key" key={k.btn}>
                        <span className="set-pad-btn">{k.label}</span>
                        <span className="set-pad-act">{k.action}</span>
                      </div>
                    ))}
                  </div>
                  <div className="set-hint">
                    播放时 A 暂停、LB/RB 快退/快进 5 秒、LT/RT 调倍速、B 停止；界面中方向键移动白色焦点框，
                    A 确认。窗口失去焦点时浏览器会暂停 Gamepad API，重新点回窗口即可恢复。
                  </div>

                </>
              )}

              {tab === "about" && (
                <>
                  <div className="set-sec">存储与诊断</div>
                  <div className="set-row">
                    <span className="set-k">占用上限</span>
                    <select
                      className="set-select"
                      value={limitMb}
                      disabled={busy}
                      onChange={(e) => setLimit(Number(e.target.value))}
                    >
                      {extras.map((mb) => (
                        <option key={mb} value={mb}>
                          {fmtSize(mb * 1024 * 1024)}
                        </option>
                      ))}
                      <option value={1024}>1 GB</option>
                      <option value={2048}>2 GB</option>
                      <option value={5120}>5 GB</option>
                      <option value={10240}>10 GB</option>
                      <option value={0}>不限制</option>
                    </select>
                  </div>
                  <div className="set-row">
                    <span className="set-k">当前占用</span>
                    <span className="set-v">
                      {stats ? `${fmtSize(stats.bytes)} · ${stats.files} 个文件` : "读取中…"}
                    </span>
                  </div>
                  <div className="set-row">
                    <span className="set-k">清理缓存</span>
                    <button className="set-btn" onClick={clearCache} disabled={busy || !stats?.bytes}>
                      立即清理
                    </button>
                  </div>
                  <div className="set-hint">
                    图片与演员表缓存在软件数据目录（{stats?.dir || "…"}）：命中本地就不再请求，超上限按最后访问
                    时间自动淘汰；清理会同时清掉内存与磁盘。
                  </div>
                  {note && <div className="set-note">{note}</div>}

                </>
              )}

              {/* ── 诊断 ── */}
              {tab === "about" && (
                <>
                  <div className="set-row">
                    <span className="set-k">打开目录</span>
                    <div style={{ display: "flex", gap: 8, flexWrap: "wrap", justifyContent: "flex-end" }}>
                      <button className="set-btn" onClick={() => openPath("log")}>
                        诊断日志
                      </button>
                      <button className="set-btn" onClick={() => openPath("cache")}>
                        缓存目录
                      </button>
                      <button className="set-btn" onClick={() => openPath("app")}>
                        数据目录
                      </button>
                    </div>
                  </div>
                  <div className="set-hint">
                    诊断日志在系统临时目录（anibox.log），记录了镜像请求、图片缓存命中与播放链路；
                    反馈问题时把最后一段贴出来即可。
                  </div>
                  {note && <div className="set-note">{note}</div>}

                </>
              )}

              {/* ── 更新与维护 ── */}
              {tab === "about" && (
                <>
                  <div className="set-sec">版本与更新</div>
                  <div className="set-row">
                    <span className="set-k">当前版本</span>
                    <span className="set-v">v{ver}{ALLOW_SELF_UPDATE ? "" : " (Microsoft Store)"}</span>
                  </div>
                  {!ALLOW_SELF_UPDATE ? (
                    <div className="set-row">
                      <div>
                        <span className="set-k">应用更新</span>
                        <div className="set-desc">当前为 Microsoft Store 版本，更新由商店自动管理</div>
                      </div>
                      <button
                        type="button"
                        className="set-btn"
                        onClick={() => void openUrl(STORE_UPDATE_URL).catch(() => {})}
                      >
                        打开 Microsoft Store
                      </button>
                    </div>
                  ) : (
                    <>
                      <div className="set-row">
                        <div>
                          <span className="set-k">检查更新</span>
                          <div className="set-desc">
                            {settings.updateRemindOff
                              ? "更新提醒已关闭（通用页可重新打开），手动检查一并停用"
                              : "热补丁无需重装；全量更新后台下载，完成后提示安装"}
                          </div>
                        </div>
                        <button
                          type="button"
                          className="set-btn"
                          disabled={updBusy || settings.updateRemindOff === true}
                          onClick={checkUpdate}
                        >
                          {updChecking ? "检查中…" : "检查更新"}
                        </button>
                      </div>

                      <div className="set-row">
                        <div>
                          <span className="set-k">检测源</span>
                          <div className="set-desc">
                            依次探测 自建镜像 → Gitee → 原生 GitHub（只读，不改变更新状态；每源 30 秒冷却）
                          </div>
                        </div>
                        <button
                          type="button"
                          className="set-btn"
                          disabled={probeBusy || probeCooldown > 0}
                          onClick={() => void runProbe()}
                        >
                          {probeBusy ? "检测中…" : probeCooldown > 0 ? `冷却 ${probeCooldown}s` : "检测源"}
                        </button>
                      </div>

                      {(probe || probeError) && (
                        <div className="set-row set-row-col set-upd">
                          <div className="set-upd-status">
                            <span className="set-upd-status-text">源探测结果</span>
                            {probe && (
                              <button type="button" className="set-btn" onClick={() => void copyProbe()}>
                                {probeCopied ? "已复制" : "复制结果"}
                              </button>
                            )}
                          </div>
                          {probeError && <div className="set-upd-err"><span>{probeError}</span></div>}
                          {probe?.items.map((it) => (
                            <div key={it.id} className="set-row" style={{ padding: "4px 0" }}>
                              <div>
                                <span className="set-k">{it.label}</span>
                                <div className="set-desc">{it.url}</div>
                              </div>
                              <span className="set-v">
                                {it.skipped
                                  ? `冷却中 ${it.cooldownRemaining}s`
                                  : it.ok
                                    ? `正常 · ${it.elapsedMs}ms${it.version ? ` · v${it.version.replace(/^v/i, "")}` : ""}`
                                    : `${it.status ? `HTTP ${it.status} · ` : ""}${it.elapsedMs}ms${it.error ? ` · ${it.error}` : ""}`}
                              </span>
                            </div>
                          ))}
                        </div>
                      )}

                      {(updStatus || updError) && (
                        <div className="set-row set-row-col set-upd">
                          <div className="set-upd-status">
                            {updStatus && <span className={`set-upd-dot ${updStatus.tone}`} />}
                            <span className="set-upd-status-text">{updStatus?.text}</span>
                            {upd?.publishedAt && <span className="set-upd-date">发布于 {upd.publishedAt}</span>}
                            {upd?.source && <span className="set-upd-date">更新源 {upd.source}</span>}
                            {!!upd?.fromCache && upd.cooldownRemaining ? (
                              <span className="set-upd-date">冷却缓存（{upd.cooldownRemaining}s）</span>
                            ) : null}
                          </div>

                          {!!upd?.notes && (
                            <div className="set-upd-notes-wrap">
                              <button
                                type="button"
                                className="set-btn set-upd-notes-toggle"
                                onClick={() => setShowNotes((v) => !v)}
                              >
                                {showNotes ? "收起更新说明" : "查看更新说明"}
                              </button>
                              {/* 纯文本渲染：React 默认转义，不解析/执行 HTML */}
                              {showNotes && <pre className="set-upd-notes">{upd?.notes}</pre>}
                            </div>
                          )}

                          {showProgress && progress && (
                            <div className="set-upd-progress">
                              <div className="set-upd-bar">
                                <i style={{ width: `${progress.percent}%` }} />
                              </div>
                              <div className="set-upd-progress-meta">
                                <span className="set-upd-pct">{Math.round(progress.percent)}%</span>
                                {progress.speed > 0 && <span className="set-upd-msg">{formatSpeed(progress.speed)}</span>}
                                {progress.message && <span className="set-upd-msg">{progress.message}</span>}
                              </div>
                            </div>
                          )}

                          <div className="set-actions">
                            {downloading && (
                              <button type="button" className="set-btn" onClick={cancelDownload}>
                                取消
                              </button>
                            )}
                            {isHotfix && !patchApplied && (
                              <button
                                type="button"
                                className="set-btn primary"
                                disabled={applying || downloading}
                                onClick={applyPatch}
                              >
                                {applying ? "应用中…" : "应用补丁"}
                              </button>
                            )}
                            {isHotfix && patchApplied && (
                              <>
                                <span className="set-upd-ok">补丁已应用</span>
                                <button type="button" className="set-btn" onClick={rollbackPatch}>
                                  回滚补丁
                                </button>
                              </>
                            )}
                            {isFull && !downloaded && (
                              <button
                                type="button"
                                className="set-btn primary"
                                disabled={downloading}
                                onClick={downloadUpdate}
                              >
                                {downloading ? "下载中…" : "下载安装包"}
                              </button>
                            )}
                            {isFull && downloaded && (
                              <button
                                type="button"
                                className="set-btn primary"
                                disabled={applying}
                                onClick={installUpdate}
                              >
                                {applying ? "安装中…" : "立即安装"}
                              </button>
                            )}
                          </div>

                          {updError && (
                            <div className="set-upd-err">
                              <span>{updError}</span>
                              <button type="button" className="set-btn" disabled={updBusy} onClick={checkUpdate}>
                                重试
                              </button>
                            </div>
                          )}
                        </div>
                      )}
                    </>
                  )}

                </>
              )}

              {/* ── 关于 ── */}
              {tab === "about" && (
                <>
                  <div className="set-sec">关于</div>
                  <div className="set-row set-row-col">
                    <span className="set-k">软件说明</span>
                    <div className="set-desc">{softwareDesc}</div>
                  </div>
                  {/* [webview2] 运行时状态：缺失/版本过低 → 官方 Bootstrapper 下载入口。
                      运行时完全缺失时本应用通常无法启动，此时请用根目录「安装WebView2.cmd」。 */}
                  <div className="set-row">
                    <div>
                      <span className="set-k">WebView2 运行时</span>
                      <div className="set-desc">
                        {wv2Busy && !wv2
                          ? "检测中…"
                          : wv2
                            ? !wv2.installed
                              ? "未检测到（应用可能无法正常显示界面）"
                              : wv2.outdated
                                ? `版本过低（v${wv2.version || "?"}，需要 ≥ v${wv2.minimumVersion}）`
                                : `已安装${wv2.version ? ` · v${wv2.version}` : ""}`
                            : wv2Err
                              ? `检测失败：${wv2Err}`
                              : "未检测"}
                      </div>
                    </div>
                    <div className="set-actions">
                      {wv2 && (!wv2.installed || wv2.outdated) && (
                        <button
                          type="button"
                          className="set-btn primary"
                          onClick={() => void openExternal(wv2.downloadUrl)}
                        >
                          下载安装
                        </button>
                      )}
                      <button
                        type="button"
                        className="set-btn"
                        disabled={wv2Busy}
                        onClick={() => void checkWebview2()}
                      >
                        {wv2Busy ? "检测中…" : "重新检测"}
                      </button>
                    </div>
                  </div>
                  {wv2 && (!wv2.installed || wv2.outdated) && (
                    <div className="set-row set-row-col">
                      <div className="set-desc">
                        下载安装包会自动打开微软官方页面（Evergreen Bootstrapper，约 1.8 MB）。
                        无网络/内网环境可改用
                        <a
                          href={wv2.standaloneUrl}
                          target="_blank"
                          rel="noreferrer"
                          style={{ marginLeft: 4 }}
                          onClick={(e) => {
                            // WebView2 会丢弃 target="_blank"：统一走 opener 插件
                            e.preventDefault();
                            void openExternal(wv2.standaloneUrl);
                          }}
                        >
                          官方 x64 离线安装包
                        </a>
                        ；安装完成后点「重新检测」。
                      </div>
                    </div>
                  )}
                  <div className="set-row">
                    <div>
                      <span className="set-k">项目地址</span>
                      <div className="set-desc">{projectUrl}</div>
                    </div>
                    <div className="set-actions">
                      <button
                        type="button"
                        className="set-btn"
                        onClick={() => openExternal(PROJECT_URL)}
                        title="在 GitHub 上给 AniBox 点个星标"
                      >
                        <IcoStar size={14} strokeWidth={1.8} style={{ marginRight: 6, verticalAlign: "-2px" }} />
                        点个星标
                      </button>
                      <button type="button" className="set-btn" onClick={() => openExternal(projectUrl)}>
                        打开
                      </button>
                    </div>
                  </div>
                  <div className="set-attrib">
                    <span>This product uses the TMDB API but is not endorsed or certified by TMDB.</span>
                    <span>
                      <a href="https://www.themoviedb.org/" target="_blank" rel="noreferrer">
                        themoviedb.org
                      </a>
                    </span>
                    <span>
                      数据与部分内容来自{" "}
                      <a href="https://bgm.tv/" target="_blank" rel="noreferrer">
                        Bangumi 番组计划
                      </a>
                    </span>
                  </div>
                  {/* [lc-1607] 版权 / 资源纠纷风险规避入口：免责声明（只读弹窗）+ 开源许可 */}
                  <div className="set-row">
                    <div>
                      <span className="set-k">免责声明</span>
                      <div className="set-desc">首次启动需阅读并同意的完整条款</div>
                    </div>
                    <button className="set-btn" onClick={() => setShowDisclaimer(true)}>
                      查看
                    </button>
                  </div>
                  <div className="set-row">
                    <div>
                      <span className="set-k">开源许可（AGPL-3.0）</span>
                      <div className="set-desc">本项目基于 GNU AGPL-3.0 许可证开源发布（见仓库根目录 LICENSE）</div>
                    </div>
                    <a
                      className="set-btn"
                      href="https://www.gnu.org/licenses/agpl-3.0.html"
                      target="_blank"
                      rel="noreferrer"
                      style={{ textDecoration: "none" }}
                    >
                      许可证全文
                    </a>
                  </div>
                  {/* [lc-2196] 随包第三方组件归属：mpv 及其脚本/着色器/字体、短剧核心等
                      各自遵循其自身许可（GPL/LGPL/MPL/OFL/Apache-2.0），必须可查。 */}
                  <div className="set-row">
                    <div>
                      <span className="set-k">第三方组件声明</span>
                      <div className="set-desc">随包分发的 mpv、播放器脚本、字体等组件的来源与许可</div>
                    </div>
                    <div className="set-actions">
                      <button
                        type="button"
                        className="set-btn"
                        onClick={() => openExternal(THIRD_PARTY_NOTICES_URL)}
                        title="在浏览器中查看 THIRD_PARTY_NOTICES.md"
                      >
                        查看
                      </button>
                      <button
                        type="button"
                        className="set-btn"
                        onClick={() => openPath("app")}
                        title="安装目录内随包附带 LICENSE 与 THIRD_PARTY_NOTICES.md"
                      >
                        安装目录
                      </button>
                    </div>
                  </div>
                </>
              )}
            </div>
          </div>
        </div>
      </div>
      {/* [lc-1607] 免责声明只读态：portal 到 body，只有「关闭」 */}
      {showDisclaimer && (
        <DisclaimerModal variant="info" onClose={() => setShowDisclaimer(false)} />
      )}
      {/* [lc-2009] 滤镜速查弹窗：折叠块版式（动漫/真人场景推荐 + 系列速查 + 单开关叠加） */}
      <ShaderGuideModal
        open={guideOpen}
        onClose={() => setGuideOpen(false)}
        onApply={setShader}
        chain={shaderChain}
        onChainChange={(nextChain) => {
          setShaderChain(nextChain);
          invoke<{ preset?: string; custom?: boolean; raw?: string }>("shader_settings_get")
            .then((r) => {
              setShaderPreset(r?.preset ?? "");
              setShaderCustom(!!r?.custom);
              setShaderChain(r?.raw ?? nextChain);
            })
            .catch(() => {});
        }}
      />
      {/* [lc-2217] 短剧 18+ 站源：二次确认浮层 + 手动输入确认语（输入一字不差才允许开启） */}
      {ALLOW_THIRD_PARTY_SOURCES && ALLOW_ADULT_MODULES && adultAsk && (
        <div className="close-ask" onClick={() => setAdultAsk(false)}>
          <div className="close-ask-box" onClick={(e) => e.stopPropagation()}>
            <h3>开启短剧 18+ 站源</h3>
            <p>
              开启后站源列表会出现含成人内容的站点，仅限年满 18 周岁的用户访问，且需遵守你所在
              地区的法律法规。请在下方输入 <b>{ADULT_SOURCES_PHRASE}</b> 以确认。
            </p>
            <input
              className="close-ask-in"
              value={adultText}
              autoFocus
              placeholder={ADULT_SOURCES_PHRASE}
              aria-label={`输入 ${ADULT_SOURCES_PHRASE} 以开启`}
              onChange={(e) => setAdultText(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") enableAdult();
              }}
            />
            <div className="close-ask-acts">
              <button type="button" className="set-btn" onClick={() => setAdultAsk(false)}>
                取消
              </button>
              <button type="button" className="set-btn danger" disabled={!adultOk} onClick={enableAdult}>
                确认开启
              </button>
            </div>
          </div>
        </div>
      )}
      {/* [lc-2091] 关闭更新提醒的二次确认（玻璃浮层，复用 .close-ask 同套样式 —— 原生
          window.confirm 是系统白框，与整体视觉不符）。确定才真正写配置。 */}
      {ALLOW_SELF_UPDATE && confirmUpdateOff && (
        <div className="close-ask" onClick={() => setConfirmUpdateOff(false)}>
          <div className="close-ask-box" onClick={(e) => e.stopPropagation()}>
            <h3>关闭更新提醒</h3>
            <p>关闭后将完全停止检测更新：不再弹出新版本提醒，旧版本的问题将不予处理。</p>
            <div className="close-ask-acts">
              <button type="button" className="set-btn" onClick={() => setConfirmUpdateOff(false)}>
                取消
              </button>
              <button
                type="button"
                className="set-btn danger"
                onClick={() => {
                  setConfirmUpdateOff(false);
                  onSettings({ updateRemindOff: true });
                }}
              >
                关闭更新提醒
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

/* ────────────────────────── 根组件 ────────────────────────── */


/* ── [lc-1820] AI 增强（可选组件）：补帧与超分运行时 ──────────────────────
   运行时（Python+VapourSynth R79+ncnn RIFE v4.6+MVTools+AnimeJaNai 超分，约 46MB）
   不进安装包，软件内下载到 %APPDATA%/com.anibox.app/ai-enhance（卸载不残留安装目录）。
   就绪后：插帧引擎 RIFE（仅 720P 及以下源实时）与 MVTools（全显卡）、AI 超分 DML
   档可用；倍速/HDR/超4K 片源自动让路（安全契约）。
   [lc-2004] nvidia/rife_dml 引擎档与 quality_tier 运动平滑基线已删除。
   [lc-2546] TensorRT 扩展大包（引擎档/下载/状态）已整体下线。 */
function AiEnhanceRow() {
  const [status, setStatus] = useState<{
    installed: boolean;
    ready: boolean;
    version: string;
    installedAt: string;
    engine: string;
    defaultOn: boolean;
    superresDmlReady: boolean;
    mvtoolsReady: boolean;
    svpReady: boolean;
    superresEngine: string;
    tscale: string;
    gpu?: string;
  } | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [err, setErr] = useState("");
  /** [lc-2065] 下载进度：保留一位小数（整数百分比在 120KB/s 下几秒才动一格，看着像卡死）。
   *  speed 是最近一次采样算出的 B/s（-1 = 还没采样出来），用于显示速度与剩余时间。 */
  const [pct, setPct] = useState(-1);
  const [dlSpeed, setDlSpeed] = useState(-1);
  /** 剩余秒数（-1 = 还没算出来）。由「剩余字节 ÷ 当前速度」得出。 */
  const [dlRemain, setDlRemain] = useState(-1);
  // [lc-2013] 组件版本更新检测（远端 manifest 比对；旧版缺 SVP 等新能力要有提示）
  const [upd, setUpd] = useState<{
    local: string;
    remote: string;
    hasUpdate: boolean;
    notes?: string;
    missingSvp?: boolean;
  } | null>(null);

  const refresh = useCallback(() => {
    invoke<{
      installed: boolean;
      ready: boolean;
      version: string;
      installedAt: string;
      engine: string;
      defaultOn: boolean;
      superresDmlReady: boolean;
      mvtoolsReady: boolean;
      svpReady: boolean;
      superresEngine: string;
      tscale: string;
      gpu?: string;
    }>("ai_enhance_status")
      .then(setStatus)
      .catch(() => setStatus(null));
    // 独立并发（8s 超时、失败静默），不拖慢面板首屏
    invoke<{ local: string; remote: string; hasUpdate: boolean; notes?: string; missingSvp?: boolean }>(
      "ai_enhance_check_update",
    )
      .then(setUpd)
      .catch(() => setUpd(null));
  }, []);

  // [lc-1822] 引擎档写入（下次播放生效；当前会话用播放器插帧按钮切）
  const pickEngine = async (engine: string) => {
    if (engine === (status?.engine ?? "auto")) return;
    setErr("");
    try {
      await invoke("ai_enhance_set_engine", { engine, defaultOn: null });
      refresh();
    } catch (e) {
      setErr(String(e));
    }
  };
  const toggleDefaultOn = async () => {
    setErr("");
    try {
      await invoke("ai_enhance_set_engine", { engine: status?.engine ?? "auto", defaultOn: !(status?.defaultOn ?? false) });
      refresh();
    } catch (e) {
      setErr(String(e));
    }
  };
  // [lc-2012] 内置平滑三档（电影/动漫/丝滑，照抄 mpv.config n 键循环）；仅 builtin 引擎显示
  const pickTscale = async (t: string) => {
    if (t === (status?.tscale ?? "sphinx")) return;
    setErr("");
    try {
      await invoke("ai_enhance_set_tscale", { tscale: t });
      refresh();
    } catch (e) {
      setErr(String(e));
    }
  };

  useEffect(() => {
    refresh();
    // [lc-2065] 进度改为一位小数 + 速度采样：R2 回源常常只有 100~200KB/s，
    // 整数百分比要好几秒才动一格，用户会以为下载卡住（实测反馈「停在 0%」）。
    let lastBytes = -1;
    let lastAt = 0;
    const un = listen<{ downloaded: number; total: number }>("ai-enhance-progress", (e) => {
      const { downloaded, total } = e.payload;
      setPct(total > 0 ? Math.min(100, (downloaded / total) * 100) : 0);
      const now = Date.now();
      if (lastBytes >= 0 && now - lastAt >= 400) {
        const bps = ((downloaded - lastBytes) * 1000) / (now - lastAt);
        if (bps > 0) {
          setDlSpeed(bps);
          // 剩余秒数：剩余字节 ÷ 当前速度（total 已知时才算，否则 -1）
          if (total > downloaded) setDlRemain((total - downloaded) / bps);
          else setDlRemain(-1);
        }
        lastBytes = downloaded;
        lastAt = now;
      } else if (lastBytes < 0) {
        lastBytes = downloaded;
        lastAt = now;
      }
    });
    return () => {
      un.then((f) => f());
    };
  }, [refresh]);

  const download = async () => {
    setErr("");
    setBusy("base");
    setPct(0);
    setDlSpeed(-1);
    setDlRemain(-1);
    try {
      await invoke("ai_enhance_download");
      refresh();
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(null);
      setPct(-1);
      setDlSpeed(-1);
      setDlRemain(-1);
    }
  };
  const pickSuperres = async (engine: string) => {
    if (engine === (status?.superresEngine ?? "off")) return;
    setErr("");
    try {
      await invoke("ai_enhance_set_superres", { engine });
      refresh();
    } catch (e) {
      setErr(String(e));
    }
  };

  const remove = async () => {
    setErr("");
    setBusy("base");
    try {
      await invoke("ai_enhance_delete");
      refresh();
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(null);
    }
  };

  return (
    <div className="set-row set-row-col" style={{ gap: 8 }}>
      <div className="set-row" style={{ flex: 1, gap: 10 }}>
        <span className="set-k">AI 增强 · 补帧与超分组件</span>
        <span className="set-desc" style={{ flex: 1 }}>
          {status === null
            ? "检测中…"
            : status.ready
              ? `已就绪（${status.version}${status.installedAt ? " · " + status.installedAt : ""}）`
              : status.installed
                ? `已安装 ${status.version}，但组件文件不完整——重新下载可修复`
                : "未安装 · 运行时约 47MB，下载到用户目录（不占安装盘）"}
        </span>
        {status?.ready ? (
          <button type="button" className="sub-cred-btn" onClick={() => void remove()} disabled={!!busy}>
            删除组件
          </button>
        ) : (
          <button
            type="button"
            className="sub-cred-btn on"
            onClick={() => void download()}
            disabled={!!busy}
          >
            {busy === "base"
              ? "下载中…"
              : upd?.hasUpdate
                ? `更新到 ${upd.remote}`
                : status?.installed
                  ? "重新下载"
                  : "下载并启用"}
          </button>
        )}
      </div>
      {/* [lc-2013] 组件有更新 / 旧版缺新能力：明确提示（旧版有缺陷也不再无声无息） */}
      {upd?.hasUpdate ? (
        <div className="set-warn" style={{ paddingLeft: 4 }}>
          组件有新版本 {upd.local || "?"} → <b>{upd.remote}</b>：修复缺陷并新增能力
          （1.3.1 起 SVP 补帧按显示器刷新率自适应取档——160Hz 屏补到 160，不再固定 60FPS）。
          点右上「更新到 {upd.remote}」即可，约 47MB。
        </div>
      ) : upd?.missingSvp && status?.ready ? (
        <div className="set-warn" style={{ paddingLeft: 4 }}>
          当前组件缺少 SVP 补帧文件（实测最强真实补帧）——建议更新组件获得
          SVP 补帧档（按显示器刷新率自适应）。
        </div>
      ) : null}
      {/* [lc-1856] 显卡名动态展示：RIFE/超分硬性要求让用户对号入座 */}
      {status?.gpu ? (
        <div className="set-row" style={{ paddingLeft: 4 }}>
          <span className="set-desc">
            当前显卡：<b style={{ color: "var(--text-strong)" }}>{status.gpu}</b>
            　·　RIFE 补帧仅 720P 及以下源可实时（需 RTX4060/RX6600 级以上；
            1080P 源实测 RTX5070 都跟不上，会自动降级 MVTools）
          </span>
        </div>
      ) : null}
      <div className="set-row set-row-col" style={{ paddingLeft: 4 }}>
        <div className="set-btn-row">
        <span className="set-k" style={{ flex: "none" }}>插帧引擎</span>
        {(
          [
            ["builtin", "内置平滑"],
            ["rife", "RIFE AI 2×"],
            ["svp", "SVP 补帧"],
            ["mvtools", "MVTools 2×"],
          ] as const
        ).map(([val, label]) => {
          const cur = status?.engine ?? "auto";
          const on = cur === val || (cur === "auto" && val === "builtin");
          const rifeLocked = val === "rife" && !status?.ready;
          const svpLocked = val === "svp" && !status?.svpReady;
          const mvtoolsLocked = val === "mvtools" && !status?.mvtoolsReady;
          return (
            <button
              key={val}
              type="button"
              className={`sub-cred-btn${on ? " on" : ""}`}
              style={{ opacity: rifeLocked || svpLocked || mvtoolsLocked ? 0.4 : 1 }}
              title={
                rifeLocked
                  ? "RIFE：AI 在帧间补新帧，效果最好——需先下载 AI 增强组件"
                  : val === "rife"
                    ? "RIFE：AI 在帧间补新帧，效果最好（ncnn Vulkan，仅 720P 及以下源实时）。跟不上实时会自动降级 MVTools 60FPS"
                    : svpLocked
                      ? "SVP：open-svpflow 按显示器刷新率自适应补帧，OpenCL GPU 加速——需更新 AI 增强组件到 1.3.1+"
                      : val === "svp"
                        ? "SVP：open-svpflow 按显示器刷新率补帧（160Hz 屏补到 160，OpenCL GPU 加速，实测 5070 上 1080P 5.8× 实时，性能最好的真实补帧）。跟不上会自动降级 MVTools"
                        : mvtoolsLocked
                      ? "MVTools：真实运动补偿补帧，廉价全显卡——需先下载 AI 增强组件（含 mvtools.dll）"
                      : val === "mvtools"
                        ? "MVTools：运动补偿补帧到 2×（24→48/30→60），代价低、全显卡；RIFE 跟不上时的兜底档"
                        : "内置平滑：MPV 自带时间插值，零开销（60Hz 屏适用；高刷屏会自动改用音频同步）"
              }
              onClick={() =>
                rifeLocked
                  ? setErr("RIFE 档需先下载 AI 增强组件")
                  : svpLocked
                    ? setErr("SVP 档需更新 AI 增强组件到 1.3.1+")
                    : mvtoolsLocked
                      ? setErr("MVTools 档需先下载 AI 增强组件")
                      : void pickEngine(val)
              }
            >
              {label}
            </button>
          );
        })}
        <button
          type="button"
          className={`sub-cred-btn${status?.defaultOn ? " on" : ""}`}
          title="开启后每次播放自动挂所选引擎（倍速/HDR 自动让路）"
          onClick={() => void toggleDefaultOn()}
        >
          {status?.defaultOn ? "播放时自动开 ✓" : "播放时自动开"}
        </button>
        </div>
        {/* [lc-2012] 内置平滑三档（照抄 mpv.config：电影/动漫/极致丝滑），仅 builtin 引擎显示 */}
        {(status?.engine ?? "auto") === "builtin" || (status?.engine ?? "auto") === "auto" ? (
          <div className="set-btn-row" style={{ marginTop: 6 }}>
            <span className="set-k" style={{ flex: "none" }}>内置平滑档位</span>
            {(
              [
                ["oversample", "电影", "去抖动，零模糊——oversample"],
                ["sphinx", "动漫", "sphinx + 0.65 模糊度：既丝滑又能收紧二次元线条，不发糊"],
                ["bicubic", "极致丝滑", "bicubic 默认稍糊，param -0.40 稍锐化，压制过度黏糊感"],
              ] as const
            ).map(([val, label, tip]) => {
              const cur = status?.tscale ?? "sphinx";
              return (
                <button
                  key={val}
                  type="button"
                  className={`sub-cred-btn${cur === val ? " on" : ""}`}
                  title={tip}
                  onClick={() => void pickTscale(val)}
                >
                  {label}
                </button>
              );
            })}
          </div>
        ) : null}
        <span className="set-desc">
          插帧 = 动起来更顺滑（不提高清晰度）。引擎切换下次播放生效；
          正在播放时用播放器右键「AI增强 › 插帧 开/关」实时切。
        </span>
      </div>
      {busy && pct >= 0 && (
        <div style={{ display: "flex", alignItems: "center", gap: 8, paddingLeft: 4 }}>
          <div
            style={{
              flex: 1,
              height: 6,
              borderRadius: 999,
              background: "var(--line)",
              overflow: "hidden",
            }}
          >
            <div
              style={{
                width: `${pct}%`,
                height: "100%",
                borderRadius: 999,
                background: "var(--accent-solid)",
                transition: "width 0.2s ease",
              }}
            />
          </div>
          <span className="set-desc" style={{ flex: "none", minWidth: 176, textAlign: "right" }}>
            {/* [lc-2065] 一位小数 + 速度 + 剩余时间：R2 回源常只有 100~200KB/s，
                不显示这些，用户只会看到进度几秒不动、以为卡死 */}
            {pct < 100 ? pct.toFixed(1) : "100"}%
            {dlSpeed > 0 && pct < 100 && (
              <>
                {" · "}
                {dlSpeed >= 1024 * 1024
                  ? `${(dlSpeed / 1024 / 1024).toFixed(1)} MB/s`
                  : `${Math.round(dlSpeed / 1024)} KB/s`}
                {dlRemain > 0 && (
                  <>
                    {" · 剩 "}
                    {dlRemain >= 60
                      ? `${Math.ceil(dlRemain / 60)} 分钟`
                      : `${Math.ceil(dlRemain)} 秒`}
                  </>
                )}
              </>
            )}
          </span>
        </div>
      )}
      <div className="set-row set-row-col" style={{ paddingLeft: 4 }}>
        <div className="set-btn-row">
        <span className="set-k" style={{ flex: "none" }}>AI 超分引擎</span>
        {(
          [
            ["off", "关闭"],
            ["dml", "AnimeJaNai · DML"],
          ] as const
        ).map(([val, label]) => {
          const cur = status?.superresEngine ?? "off";
          const on = cur === val;
          const locked = val === "dml" && !status?.superresDmlReady;
          return (
            <button
              key={val}
              type="button"
              className={`sub-cred-btn${on ? " on" : ""}`}
              style={{ opacity: locked ? 0.4 : 1 }}
              title={
                val === "dml"
                  ? "AnimeJaNai V2 L1 x2 · DirectML · 全显卡（需基础组件）"
                  : "不挂 AI 超分（GLSL 着色器链不受影响）"
              }
              onClick={() =>
                locked
                  ? setErr("需先下载基础组件")
                  : void pickSuperres(val)
              }
            >
              {label}
            </button>
          );
        })}
        </div>
        <span className="set-desc">
          AI 超分限 SDR 且源 ≤1920x1200，超限自动跳过回退 GLSL 链。
        </span>
      </div>

      <div className="set-desc">
        MVTools 光流补偿补帧（全显卡）+ RIFE AI 补帧（仅 720P 及以下源实时）+ AnimeJaNai AI 超分（可选）。
        补帧：倍速 / HDR / 超 4K 自动让路；超分：SDR 且 ≤1920x1200（DML 1080P 源可能跟不上实时，自动跳过）。
        引擎切换下次播放生效，播放中用播放器的「插帧」按钮实时切。
      </div>
      {err && <div className="set-warn">{err}</div>}
      {/* [lc-2320] RTX 视频增强：显卡驱动直接做，不需要下载组件 */}
      <RtxVideoRow />
    </div>
  );
}

/* ── [lc-2320] NVIDIA RTX 视频增强：超分辨率（VSR）/ SDR→HDR ──────────────
   与上面那套「AI 增强组件」是两条独立链路：
     · 上面的 RIFE/MVTools/AnimeJaNai 跑在 VapourSynth 里，需要下载组件；
     · 这里由显卡驱动在 mpv 的 d3d11vpp 滤镜里完成，零下载、零额外依赖。
   两者可以同时开（RTX 滤镜永远排在链尾，由 Lua 侧保证）。 */
function RtxVideoRow() {
  type RtxStatus = {
    vsr: boolean;
    hdr: boolean;
    gpuOk: boolean;
    gpuNote: string;
    systemHdr: boolean;
    supported: boolean;
  };
  const [status, setStatus] = useState<RtxStatus | null>(null);
  const [err, setErr] = useState("");
  const [busy, setBusy] = useState(false);

  const refresh = () => {
    invoke<RtxStatus>("rtx_video_status")
      .then(setStatus)
      .catch((e) => setErr(String(e)));
  };
  useEffect(refresh, []);

  const pick = async (vsr: boolean, hdr: boolean) => {
    setErr("");
    setBusy(true);
    try {
      await invoke("rtx_video_set", { vsr, hdr });
      refresh();
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  const gpuOk = status?.gpuOk ?? false;
  const hdrUsable = gpuOk && (status?.systemHdr ?? false);

  const switchBtn = (on: boolean, enabled: boolean, title: string, onClick: () => void) => (
    <button
      type="button"
      className={`set-sw${on ? " on" : ""}`}
      aria-pressed={on}
      disabled={busy || !enabled}
      style={{ opacity: enabled ? 1 : 0.4 }}
      title={title}
      onClick={onClick}
    />
  );

  return (
    <div className="set-row set-row-col" style={{ paddingLeft: 4, gap: 8 }}>
      <div className="set-btn-row" style={{ alignItems: "baseline" }}>
        <span className="set-k" style={{ flex: "none" }}>RTX 视频增强</span>
        <span className="set-desc" style={{ flex: 1 }}>
          由显卡驱动直接处理，不用下载组件（RTX 20 系及以上）
        </span>
      </div>

      <div className="set-btn-row" style={{ gap: 8 }}>
        {switchBtn(
          status?.vsr ?? false,
          gpuOk,
          gpuOk
            ? "由显卡把画面放大到屏幕分辨率（最多 4 倍）；源不比屏幕小时不生效"
            : status?.gpuNote || "需要 NVIDIA RTX 显卡",
          () => void pick(!status?.vsr, status?.hdr ?? false)
        )}
        <span className="set-desc" style={{ flex: 1 }}>
          超分辨率：把低清画面重画到屏幕分辨率
        </span>
      </div>

      <div className="set-btn-row" style={{ gap: 8 }}>
        {switchBtn(
          status?.hdr ?? false,
          hdrUsable,
          !gpuOk
            ? status?.gpuNote || "需要 NVIDIA RTX 显卡"
            : !status?.systemHdr
              ? "先在 Windows「设置 → 系统 → 显示 → HDR」打开 HDR"
              : "把 SDR 片源转换成 HDR 输出；HDR 片源不受影响",
          () => void pick(status?.vsr ?? false, !status?.hdr)
        )}
        <span className="set-desc" style={{ flex: 1 }}>
          HDR 转换：SDR 片源转成 HDR 输出，需要屏幕已开着 HDR
        </span>
      </div>

      <div className="set-desc">
        还要在 NVIDIA App 的「系统 → 视频 → RTX 视频增强」里打开超分辨率 / HDR，否则画面不会有变化。
        正在播放时切换立即生效，可以和上面的 AI 超分、补帧同时开。
      </div>
      {status && !status.gpuOk && <div className="set-desc">{status.gpuNote}</div>}
      {err && <div className="set-warn">{err}</div>}
    </div>
  );
}
