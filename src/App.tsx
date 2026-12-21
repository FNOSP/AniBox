/* [lc-1535] 从 App.tsx 拆出（纯搬移，逻辑与注释未改动）。 */
// [lc-123-rev8] 图标统一用 Lucide（ISC 许可，https://lucide.dev）：stroke=currentColor、24 viewBox，
// 按需导入 tree-shake；仓库内不再保留手拷贝的 SVG path。
import { type ReactNode, useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { Lock as IcoLock } from "lucide-react";
import { DetailView } from "./components/detail/DetailView";
import {
  IntegratedCurtain,
  type IntegratedCurtainPhase,
} from "./components/player/IntegratedCurtain";
// [lc-1654] 海报卡「⋯ → 编辑元数据」复用详情页同一套弹层
import { MetaEditModal, type MetaTarget } from "./components/detail/MetaEditModal";
import { DeleteMediaModal, type DeleteMediaTarget } from "./components/common/DeleteMediaModal";
import { RefreshMetaModal, UnscrapConfirmModal } from "./components/common/CardActionModals";
// [lc-1720] 海报卡「⋯ → 刷新元数据」改为手动获取（TMDB/BGM 镜像搜索 + 本地覆盖）
import { MetadataPickerModal, type MetadataPickTarget } from "./components/common/MetadataPickerModal";
import { detectIsAnime } from "./components/detail/bgmMeta";
// [lc-1728] 全局轻提示宿主：best-effort 回填飞牛失败等非阻塞提醒
import { AppToastHost } from "./components/common/AppToastHost";
import { DiscoverView } from "./components/discover/DiscoverView";
// [lc-1615] 观影记录页（侧栏快捷操作卡入口；飞牛 play/list ∪ 本机播放历史）
import { WatchHistoryView } from "./components/history/WatchHistoryView";
import { HomeSkeleton } from "./components/home/HomeSkeleton";
import { HomeView } from "./components/home/HomeView";
import { LibView } from "./components/library/LibView";
import { LoginPage } from "./components/login/LoginPage";
// [lc-1700] 演员页（详情页演职人员点击进入）
import { PersonPage } from "./components/person/PersonPage";
// [lc-1810] 多云盘资源库面板（7 家网盘：扫码登录 + 文件浏览 + 直链播放；115 含服务端转码）
// [lc-2588] 网盘页整体重做：文件管理器形态（左账号侧栏 + 工具栏 + 行式列表 + 登录弹窗），
// 对齐用户给的参考截图。旧 CloudPanel 保留文件不删（它的转码档位/播放三档逻辑仍被
// cloud_play 复用），但页面入口换成新实现。
import { NetdiskPage } from "./features/netdisk/NetdiskPage";
// [lc-2629] 资源页：PanHub 聚合搜索 + 资源站点导航（合并自 BoxPlayer 的「搜索全网」与「资源网站」）
import { ResourcePage } from "./features/resource/ResourcePage";
/* [lc-2597] 网盘库不再是前端的一等公民：`fncloud:` guid 在后端就映射成飞牛形状，
   首页库条 / LibView 海报墙 / DetailView 两套版式 / play_item 全部既有链路复用。
   原先的三个自建组件（CloudLibraryView / CloudTitleDetail / CloudFolderView）
   与 guid 判定 `parseCloudGuid` 一并下线。 */
import { autoScanTick, CLOUD_LIB_CHANGED } from "./lib/cloudLibrary";
import { JavHubPage } from "./components/javhub/JavHubPage";
import { GalleryPage } from "./components/gallery/GalleryPage";
import { FeedbackPanel } from "./components/feedback/FeedbackPanel";
import { DisclaimerModal } from "./components/disclaimer/DisclaimerModal";
import { DISCLAIMER_ACK_KEY } from "./components/disclaimer/DisclaimerText";
import { SettingsPanel } from "./components/settings/SettingsPanel";
import { UpdatePrompt } from "./components/update/UpdatePrompt";
import ChangelogPrompt from "./components/update/ChangelogPrompt";
import { NavCapsule } from "./components/shell/NavCapsule";
import { TitleBar } from "./components/shell/TitleBar";
import { Sidebar } from "./components/sidebar/Sidebar";
import { SponsorModal } from "./components/sponsor/SponsorModal";
import { useDelayedUnmount } from "./hooks/useDelayedUnmount";
import {
  extractTmdbId,
  isSeriesMediaType,
  readDetailArtworkBatch,
  type ArtworkPicks,
} from "./lib/detailArtwork";
import {
  clearCarouselVisualCache,
  composeCarouselMedia,
  hydrateCarouselFromCache,
  patchHomeArtPicksFromEvent,
  resolveCarouselOwner,
  saveCarouselVisualEntries,
  type ArtworkPrefChangedPayload,
  type CarouselVisualEntry,
} from "./lib/homeCarouselCache";
import { rememberTmdbId, setCachedTmdb } from "./components/detail/detailVisualCache";
import { useGamepad } from "./hooks/useGamepad";
import { useFeedbackUnread } from "./hooks/useFeedbackUnread";
import { useCommunityUnread } from "./hooks/useCommunityUnread";
import { usePlaybackProgress } from "./hooks/usePlaybackProgress";
import { RefreshContext } from "./hooks/useRefresh";
import { useWindowActive } from "./hooks/useWindowActive";
import { focusNav } from "./lib/focusNav";
import { fetchLibPage } from "./lib/api";
// [lc-1993] 错误归类：会话失效不展示内部报文，网络类翻成人话，其它原样保留
import {
  AUTH_EXPIRED_TEXT,
  classifyError,
  isAuthExpired,
  notifyAuthExpired,
  setAuthExpiredHandler,
  userFacingError,
} from "./lib/errors";
import { pick } from "./lib/format";
import { tmdbHeroMeta, MAX_GENRES, type HeroMeta } from "./lib/heroMeta";
import {
  bgmImg,
  imgUrl,
  NAS_HERO_IMG_WIDTH,
  pickImgStr,
  pickLargestImg,
  setHdStills4kEnabled,
  syncTmdbBackdropQuality,
  tmdbBackdropSize,
  tmdbImg,
} from "./lib/images";
import { DUR, prefersReducedMotion } from "./lib/motion";
import { DEFAULT_SETTINGS, readThemeSoundPrefs, writeThemeSoundPrefs } from "./lib/settings";
// [mesh-bg] Mesh Gradient 动态底色：纯前端外观偏好（存 localStorage，不进 Rust config）
import {
  MeshBackdrop,
  MESH_DEFAULT_PRESET,
  MESH_DEFAULT_COLORS,
} from "./components/background";
import {
  loadMeshBgPrefs,
  mergeMeshBgPrefs,
  prefsToSettingsPatch,
  saveMeshBgPrefs,
  stripMeshBgKeys,
  isMeshBgPatch,
} from "./lib/meshBackground";
import { applyThemeToDocument, readStoredTheme, THEME_STORAGE_KEY } from "./lib/theme";
import { applyAmbientTintToDocument, sampleAmbientRgb } from "./lib/ambientTint";
// [liquid-theme] 液体主题切换：揭示层内是新主题作用域的视觉快照，液体经过处即换主题
import { useLiquidThemeReveal } from "./components/liquid-theme";
import { computeUiAlpha } from "./lib/uiOpacity";
import { normalizeCheck } from "./lib/update";
import { updateManager } from "./lib/updateManager";
import {
  ALLOW_JAVHUB,
  ALLOW_SELF_UPDATE,
  ALLOW_THIRD_PARTY_SOURCES,
} from "./lib/storeEdition";
import { AppSettings, BgmCalendarItem, ChromeTone, Config, Lib, MediaItem, PersonTarget, PersonWork, PlayItem, PlayTarget, TmdbDiscoverItem, UpdateCheckResult, UpdateDownloadResult } from "./types";
import "./styles/index.css";

/** 启动页取值归一：历史配置里的 "continue"（已移除）及任何未知值一律回落到首页。 */
function normalizeLaunchPage(v: unknown): AppSettings["launchPage"] {
  return v === "discover" ? "discover" : "home";
}

function App() {
  // [lc-1615] 新增 "history"（观影记录页；侧栏快捷操作卡入口）
  /* [lc-2597] 删除 "cloudlib"：网盘库现在**就是飞牛库**（后端 get_media_libs 合并、
     get_items/get_item_detail/get_seasons/get_episodes 按 guid 前缀分流），
     首页媒体库条 → LibView 海报墙 → DetailView 两套版式 → play_item 全部走既有链路，
     不再有「网盘专属媒体库页」这个中间层。 */
  const [view, setView] = useState<"login" | "home" | "discover" | "lib" | "detail" | "history" | "person" | "javhub" | "cloud115" | "gallery" | "resource">("login");
  // [lc-123] 「页」= 顶栏胶囊的两个面（首页/发现）。与 view 分开：在库里/详情页时胶囊仍要
  // 记住用户是从哪一页进去的（发现页点条目进 Bangumi 详情，左上角应仍显示「发现」）。
  const [page, setPage] = useState<"home" | "discover">("home");
  /* [lc-2637] view 的实时镜像：首页取数是异步的（loadHome / loadGuestHome / 启动落点），
     回来时要判断「用户现在停在哪一页」才决定要不要把页面落到 home。
     state 在回调闭包里拿到的是旧值，所以用 ref 读最新值（与 toastRef 同一套用法，
     render 期直接赋值，无额外渲染）。 */
  const viewRef = useRef(view);
  viewRef.current = view;
  const [libs, setLibs] = useState<Lib[]>([]);
  const [continueList, setContinueList] = useState<PlayItem[]>([]);
  const [carousel, setCarousel] = useState<MediaItem[]>([]);
  const carouselRef = useRef(carousel);
  carouselRef.current = carousel;
  const homeLoadSeqRef = useRef(0);
  const [carouselBds, setCarouselBds] = useState<Record<string, string>>({});
  const [carouselPosters, setCarouselPosters] = useState<Record<string, string>>({});
  const [carouselLogos, setCarouselLogos] = useState<Record<string, string>>({});
  /** 首屏轮播视觉是否就绪（已命中持久化缓存时恒为 true；全新未缓存条目等待短暂聚合窗口后再放行兜底，避免多阶段切图） */
  const [carouselVisualReady, setCarouselVisualReady] = useState(true);
  /* [lc-2420] 首页图片偏好：用户在详情页「设为偏好」选的图，首页轮播也要同步替换。
     这里按 owner 批量读并结合跨重启持久化镜像，渲染前按角色严格叠加到 bds/posters/logos 上。
     ⚠ 不能改 carouselBds 本身：那里面是 TMDB 首张/飞牛兜底的默认图，偏好一旦取消要能回退。 */
  /** [lc-2420] 偏好变更计数：详情页保存后 bump，触发后台与磁盘静默校对 */
  const [artPrefsTick, setArtPrefsTick] = useState(0);
  const [homeArtPicks, setHomeArtPicks] = useState<Record<string, ArtworkPicks>>({});
  // [lc-2390] 首页 hero 标签行的补充数据（guid → 年份/题材/状态/集数/评分）。
  //   TMDB 拉到后填，取不到就空着 —— 组件此时只用飞牛条目本体（年份 + 评分）。
  const [carouselMeta, setCarouselMeta] = useState<Record<string, HeroMeta>>({});
  const [libRows, setLibRows] = useState<{ lib: Lib; items: MediaItem[]; total: number }[]>([]);
  // 首页不展示的媒体库（仅影响首页媒体库条与按库横排；localStorage 持久化）
  const [hiddenLibs, setHiddenLibs] = useState<string[]>(() => {
    try {
      const v = JSON.parse(localStorage.getItem("fntv-hidden-libs") || "[]");
      return Array.isArray(v) ? v.filter((x) => typeof x === "string") : [];
    } catch {
      return [];
    }
  });
  const toggleHiddenLib = useCallback((guid: string) => {
    setHiddenLibs((prev) => {
      const next = prev.includes(guid) ? prev.filter((g) => g !== guid) : [...prev, guid];
      try {
        localStorage.setItem("fntv-hidden-libs", JSON.stringify(next));
      } catch {
        /* ignore */
      }
      return next;
    });
  }, []);
  const [activeLib, setActiveLib] = useState<Lib | null>(null);
  // [lc-1647] 从首页横排直接点进「未识别文件夹」时的起始层（个人视频/网盘类库根层即文件夹）
  const [libFolder, setLibFolder] = useState<MediaItem | null>(null);
  const [detailItem, setDetailItem] = useState<MediaItem | null>(null);
  // [lc-1654] 海报卡「⋯ → 编辑元数据 / 手动匹配」的目标（弹层挂在 App 根部，不塞进卡片）
  const [posterMetaTarget, setPosterMetaTarget] = useState<MetaTarget | null>(null);
  // [lc-1720] 本地镜像手动获取元数据弹窗
  const [posterPickTarget, setPosterPickTarget] = useState<MetadataPickTarget | null>(null);
  // 卡片「刷新元数据 / 解除匹配 / 删除」弹窗目标
  const [refreshMetaItem, setRefreshMetaItem] = useState<MediaItem | null>(null);
  const [unscrapTarget, setUnscrapTarget] = useState<MediaItem | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<DeleteMediaTarget | null>(null);
  // [lc-1444] 进详情的来源（返回键的目标）：lib = 库里进，discover = 发现页进，home = 首页进。
  // 不用 view 现查 —— 用户从发现页进详情后 view 已是 "detail"，现查只能靠猜。
  // [lc-1615] 增加 history = 观影记录页进。
  const [detailFrom, setDetailFrom] = useState<"lib" | "discover" | "home" | "history" | "person">("home");
  // [lc-1700] 演员页目标（从详情页演职人员点进来）：只存最少字段，资料由 PersonPage 自己拉
  const [personTarget, setPersonTarget] = useState<PersonTarget | null>(null);
  // 记录进入演职人员页前的详情页快照：防止 作品A → 演员X → 作品B → 返回演员X → 返回时误落到作品B
  const personOriginRef = useRef<{
    item: MediaItem | null;
    from: "lib" | "discover" | "home" | "history" | "person";
  } | null>(null);
  const [err, setErr] = useState("");
  // [lc-1993] 会话失效后跳登录页时的一次性提示（「登录已过期，请重新登录」）
  const [loginNotice, setLoginNotice] = useState("");
  // [lc-1607] 首次启动的免责声明同意闸门：localStorage 未置位 → 弹；同意后置位，不再弹。
  const [disclaimerOpen, setDisclaimerOpen] = useState(() => {
    try {
      return localStorage.getItem(DISCLAIMER_ACK_KEY) !== "1";
    } catch {
      return true;
    }
  });
  // 播放器进出双向过渡幕状态（由 Rust 侧 mpv-integrated-phase 事件驱动）
  const [integratedCurtain, setIntegratedCurtain] = useState<{
    phase: IntegratedCurtainPhase;
    title: string;
  }>({
    phase: "idle",
    title: "",
  });
  // [perf] 窗口前台活跃态：切到后台 / mpv 播片隐藏主窗 / 最小化时自动休眠装饰动画与 WebGL 底色
  const winActive = useWindowActive(integratedCurtain.phase === "playing");
  // [lc-1653] 侧栏启动一律收起：不再读取 localStorage 决定初始展开态，
  // 避免上次的展开状态影响下一次启动（用户反馈：打开软件侧栏不应默认展开）。
  const [sidebarOpen, setSidebarOpen] = useState(false);
  // [lc-1653] 侧栏里任一导航/面板入口触发后自动收起侧栏。
  const closeSidebar = () => setSidebarOpen(false);
  // [lc-1708] 侧栏根节点：用于「点击侧栏外部自动收起」的命中判断。
  const sidebarRef = useRef<HTMLElement | null>(null);
  /* [lc-1708] 侧栏展开时，点击**侧栏以外的任意位置**自动收起。
     · 用 `pointerdown`（捕获阶段）同时覆盖鼠标 / 触摸 / 触控笔，且比 click 早，
       点空白后不会把这次点击再传给底下的内容；
     · 命中判断：目标在侧栏容器内 → 忽略；是顶栏汉堡键（data-sidebar-toggle）→ 忽略，
       否则 `pointerdown` 先收起、随后 click 又切回展开，会表现为"点按钮没反应"；
     · 展开瞬间不会误关：打开动作的 pointerdown 发生在 effect 绑定监听之前，
       之后的 click 不会触发 pointerdown，无需 setTimeout 兜底；
     · 只在展开时绑定一次，收起/卸载时立即解绑，不会重复注册。
     侧栏原有的 `.sidebar-scrim` 点击收起仍保留（覆盖内容区，作为兜底）。 */
  useEffect(() => {
    if (!sidebarOpen) return;
    const onPointerDown = (e: PointerEvent) => {
      const target = e.target;
      if (!(target instanceof Node)) return;
      if (sidebarRef.current?.contains(target)) return;
      if (target instanceof Element && target.closest("[data-sidebar-toggle]")) return;
      setSidebarOpen(false);
    };
    document.addEventListener("pointerdown", onPointerDown, true);
    return () => document.removeEventListener("pointerdown", onPointerDown, true);
  }, [sidebarOpen]);
  // 深浅主题：默认浅色。作用域写在 <html data-theme>（[liquid-theme] 把原来的
  // html.dark class 换成了属性，这样同一屏能同时挂两套主题：底层旧 + 液体揭示层新）。
  // 首帧前 main.tsx 已按存储值预置，避免刷新闪错主题。
  const [theme, setTheme] = useState<"light" | "dark">(readStoredTheme);
  useEffect(() => {
    applyThemeToDocument(theme);
    try {
      localStorage.setItem(THEME_STORAGE_KEY, theme);
    } catch {
      /* 隐私模式：忽略 */
    }
    // SWCA 模糊染色随主题切换（浅色近白/深色近黑）
    invoke("set_acrylic_tint", { light: theme === "light" }).catch(() => {});
  }, [theme]);

  /* ── [lc-1437] 设置项（性能模式 / 轮播 Logo / 退出行为 / 启动页）──
     状态放 App 顶层：前两项要在面板之外生效（html.perf 类、CarouselView 入参），
     后两项是"下一次动作"才生效的（关闭按钮、登录后落点）。
     真值在 Rust 的 config.json，这里只是它的镜像 + 一份 localStorage 兜底：
     **启动瞬间就用本地值**（不等 IPC 回来，避免性能模式用户先看到一帧动画），
     IPC 回来后再以配置为准校正一次。 */
  const [settings, setSettings] = useState<AppSettings>(() => {
    let cached: Partial<AppSettings> = {};
    try {
      const raw = localStorage.getItem("fntv-settings");
      if (raw) cached = JSON.parse(raw) as Partial<AppSettings>;
    } catch {
      /* 损坏就当没有 */
    }
    return {
      ...DEFAULT_SETTINGS,
      ...cached,
      // 老缓存里可能是 "continue"：统一归一，避免选择器显示空值
      launchPage: normalizeLaunchPage(cached.launchPage),
      // 播放器皮肤已强制锁定为 clear（透明悬浮），忽略老缓存中的 uosc / glass
      playerSkin: "clear",
      // [liquid-theme] 主题音效偏好单独存 localStorage（Rust 白名单没有这两键）
      ...readThemeSoundPrefs(),
      // [mesh-bg] 动态底色偏好同样只存 localStorage（纯前端外观项）
      ...prefsToSettingsPatch(loadMeshBgPrefs()),
    };
  });
  // applyLaunchPage 在异步加载回调里读取最新值（不能闭包捕获旧 settings）
  const settingsRef = useRef(settings);
  useEffect(() => {
    settingsRef.current = settings;
  }, [settings]);
  /* [lc-2637] 「用户显式切页」单调序号：只在用户真的动了导航（点胶囊 / 手柄 LB·RB）时自增。
     为什么需要：首页取数是异步的（loadHome / loadGuestHome），它在完成时会无条件
     `setPage("home") + setView("home")` 把页面拉回首页。软件刚打开时数据还在飞，
     用户这期间点「发现」→ 页面先切过去、几十~几百毫秒后被取数回调**拉回首页**，
     体感就是「第一次点没反应，得再点一次」，而且第二次点（数据已就绪）才稳定生效。
     loadHome/loadGuestHome 在**开始**时记下当时的序号，回来时若序号已变 = 用户已经自己
     切走了 → 不再抢落点。启动页落点（applyLaunchPage）同理，见其 seq0 参数。 */
  const navSeqRef = useRef(0);
  /** 按「启动页」设置落点：登录成功/启动会话恢复/游客进首页后调用。
   *  注意必须等首页数据加载完成后再调（loadHome/loadGuestHome 内部已按同样条件决定是否落页）。
   *  [lc-2637] seq0：调用方把「取数开始时的 navSeqRef」传进来；若期间用户自己切过页
   *  （序号变了），就放弃这次启动落点 —— 否则会把用户刚切到的发现页又拽回启动页。
   *  同理，用户已经进到库里/详情页（不是主页两个面）时也不覆盖。 */
  const applyLaunchPage = useCallback((seq0?: number) => {
    if (seq0 !== undefined && navSeqRef.current !== seq0) return;
    if (viewRef.current !== "home" && viewRef.current !== "discover" && viewRef.current !== "login")
      return;
    const target = normalizeLaunchPage(settingsRef.current.launchPage);
    setPage(target);
    setView(target);
  }, []);
  // 性能模式：html.perf 类驱动全局降级（CSS 见 App.css [lc-1437]）
  useEffect(() => {
    document.documentElement.classList.toggle("perf", settings.perfMode);
    setHdStills4kEnabled(!!settings.hdStills4k);
  }, [settings.perfMode, settings.hdStills4k]);
  // 界面透明度：把百分比写到根元素 CSS 变量，.app-shell / .sidebar 的 rgb(... / alpha) 直接读取。
  // 用 useLayoutEffect：首帧就用固定值，避免"先 90% 再跳变"。
  // **产品要求：锁死 85**（侧栏 +4% → 89%），不受设置滑块影响，见 lib/uiOpacity.ts。
  useLayoutEffect(() => {
    const { surface, sidebar } = computeUiAlpha();
    const root = document.documentElement;
    root.style.setProperty("--ui-surface-alpha", `${surface}%`);
    // 侧栏玻璃比外壳略实一点（+4%），保证导航文字可读
    root.style.setProperty("--ui-sidebar-alpha", `${sidebar}%`);
  }, []);
  // 跨设备视觉能力自适配（Win10 / Win11 21H2 / 无亚克力设备）：
  // · 无 DWM 硬件圆角（systemRoundCorner=false）→ 挂 data-sys-round="0"，CSS 自动回退 10px 抗锯齿圆角；
  // · 无 DWM 亚克力模糊底板（systemBackdrop=false）→ 外壳与侧栏自动切 100% 实色，避免桌面壁纸无模糊锐利透出。
  useEffect(() => {
    let alive = true;
    invoke<{ systemRoundCorner?: boolean; systemBackdrop?: boolean }>("get_window_visual_caps")
      .then((caps) => {
        if (!alive || !caps) return;
        const root = document.documentElement;
        const hasRound = !!caps.systemRoundCorner;
        const hasBackdrop = !!caps.systemBackdrop;
        root.dataset.sysRound = hasRound ? "1" : "0";
        root.dataset.sysBackdrop = hasBackdrop ? "1" : "0";
        if (!hasBackdrop) {
          root.style.setProperty("--ui-surface-alpha", "100%");
          root.style.setProperty("--ui-sidebar-alpha", "100%");
        }
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, []);
  useEffect(() => {
    let alive = true;
    let un: (() => void) | undefined;
    listen<{ phase?: string; title?: string }>("mpv-integrated-phase", (ev) => {
      if (!alive) return;
      const phase = ev.payload?.phase;
      if (phase === "entering") {
        setIntegratedCurtain({ phase: "entering", title: String(ev.payload?.title ?? "") });
      } else if (phase === "playing") {
        setIntegratedCurtain({ phase: "playing", title: "" });
      } else if (phase === "exiting") {
        setIntegratedCurtain({ phase: "exiting", title: "" });
      } else if (phase === "returned") {
        setIntegratedCurtain((prev) =>
          prev.phase === "idle" ? prev : { phase: "returned", title: "" },
        );
      } else {
        setIntegratedCurtain({ phase: "idle", title: "" });
      }
    })
      .then((f) => {
        if (alive) un = f;
        else f();
      })
      .catch(() => {});
    return () => {
      alive = false;
      un?.();
    };
  }, []);
  const cancelIntegratedEnter = useCallback(() => {
    setIntegratedCurtain((prev) =>
      prev.phase === "idle" ? prev : { phase: "returned", title: "" },
    );
    invoke("mpv_integrated_cancel").catch(() => {});
  }, []);
  const finishIntegratedReturn = useCallback(() => {
    setIntegratedCurtain((prev) =>
      prev.phase === "returned" ? { phase: "idle", title: "" } : prev,
    );
  }, []);
  // 启动时拉一次真实配置（校正本地镜像；失败就继续用本地值）
  useEffect(() => {
    invoke<AppSettings>("get_settings")
      .then((s) => {
        if (!s) return;
        // 后端可能仍返回旧配置里的 "continue"：归一后再进状态与本地缓存
        const next = { ...s, launchPage: normalizeLaunchPage(s.launchPage) };
        setSettings((prev) => ({ ...prev, ...next }));
        try {
          localStorage.setItem("fntv-settings", JSON.stringify(next));
        } catch {
          /* ignore */
        }
      })
      .catch(() => {});
  }, []);
  /** 改设置：**先本地生效**（开关点下去立刻有反应），再落盘；落盘失败则重拉真实配置覆盖回来。 */
  const patchSettings = useCallback(async (patch: Partial<AppSettings>) => {
    setSettings((prev) => ({ ...prev, ...patch }));
    // [liquid-theme] 主题音效偏好是纯前端项：写 localStorage，不进 Rust 白名单
    // （否则 set_settings 会把它丢掉，回来再覆盖成旧值 = 开关点了没反应）
    if (patch.themeSound !== undefined || patch.themeSoundVolume !== undefined) {
      writeThemeSoundPrefs(patch);
      const rest = { ...patch };
      delete rest.themeSound;
      delete rest.themeSoundVolume;
      if (!Object.keys(rest).length) return;
      patch = rest;
    }
    // [mesh-bg] 动态底色同理：只写 localStorage，剩下的键照常发给 Rust
    if (isMeshBgPatch(patch)) {
      saveMeshBgPrefs(mergeMeshBgPrefs(loadMeshBgPrefs(), patch));
      const rest = stripMeshBgKeys(patch);
      if (!Object.keys(rest).length) return;
      patch = rest;
    }
    try {
      const saved = await invoke<AppSettings>("set_settings", { arg: patch });
      const next = { ...saved, launchPage: normalizeLaunchPage(saved.launchPage) };
      // 后端不返回音效两键 → 保留当前值，别被 next 冲掉
      setSettings((prev) => ({ ...prev, ...next, themeSound: prev.themeSound, themeSoundVolume: prev.themeSoundVolume }));
      try {
        localStorage.setItem("fntv-settings", JSON.stringify(next));
      } catch {
        /* ignore */
      }
    } catch {
      // 回滚：不能让界面停在一个"没写进配置"的值上。重拉最稳
      // （逐个键反推"改之前"容易出错，且 Rust 侧可能只拒了其中一个键）
      invoke<AppSettings>("get_settings")
        .then((s) => s && setSettings((prev) => ({ ...prev, ...s, themeSound: prev.themeSound, themeSoundVolume: prev.themeSoundVolume })))
        .catch(() => {});
    }
  }, []);

  /** [lc-1439] 关闭询问：原生关闭按钮被 Rust 拦下后 emit close-ask，这里弹框。
   *  仅桌面端有该事件（Web 预览下 listen 不可用 → 静默跳过）。 */
  const [closeAsk, setCloseAsk] = useState(false);
  // [lc-1514] 「记住我的选择」勾选态：每次弹问重置（不把上次的勾选带给下一次）
  const [rememberClose, setRememberClose] = useState(false);
  useEffect(() => {
    if (closeAsk) setRememberClose(false);
  }, [closeAsk]);
  useEffect(() => {
    let un: (() => void) | undefined;
    listen("close-ask", () => setCloseAsk(true))
      .then((f) => {
        un = f;
      })
      .catch(() => {
        /* 非 Tauri 环境（如 vite preview）：没有该事件 */
      });
    return () => un?.();
  }, []);

  /* [lc-2059] 退出过渡：真正 app.exit 之前先让外壳淡出。
     [lc-2135] 等待时长与 CSS 的 appOut（120ms）对齐 —— 原写 160ms，动画早就结束，
     窗口还多挂 40ms 才关，这也是"关得拖沓"的一部分。
     窗口级透明度不可用（Tauri/tao 在 Windows 上没有 set_opacity），所以做在页面层：
     .app-shell 加 .app-exit → opacity 0 + 轻微缩小，播完再调 resolve_close。
     prefers-reduced-motion 时跳过等待（CSS 里动画本身也被关掉）。 */
  const [appExiting, setAppExiting] = useState(false);
  const exitWithFade = useCallback(() => {
    const done = () => invoke("resolve_close", { action: "exit" }).catch(() => {});
    if (prefersReducedMotion()) {
      done();
      return;
    }
    setAppExiting(true);
    window.setTimeout(done, DUR.tap); // 与 .app-exit 的 appOut 对齐
  }, []);
  const [homeLoading, setHomeLoading] = useState(false);
  /* ── [lc-1640] 顶栏 ⟳ =「按当前页强制刷新该页数据」──
     tick：每点一次自增；discover/lib/history/detail 各自的视图监听它触发自己的 force 刷新
       （经 RefreshContext 下发，见 src/hooks/useRefresh.ts）。home 不走 tick —— App 直接调
       loadHome/loadGuestHome（飞牛各命令本身无 Rust 缓存，就是强制重拉）。
     pageRefreshing：各视图用 reportBusy 上报"正在刷新"，这里汇总成顶栏 ⟳ 的 spinning 态
       （home 的 homeLoading 一并算进去，见下方 refreshing 的计算）。 */
  const [refreshTick, setRefreshTick] = useState(0);
  const [pageRefreshing, setPageRefreshing] = useState(false);
  const busySourcesRef = useRef<Set<string>>(new Set());
  const reportRefreshBusy = useCallback((id: string, busy: boolean) => {
    const s = busySourcesRef.current;
    if (busy) s.add(id);
    else s.delete(id);
    setPageRefreshing(s.size > 0);
  }, []);
  const refreshCtx = useMemo(
    () => ({ tick: refreshTick, reportBusy: reportRefreshBusy }),
    [refreshTick, reportRefreshBusy],
  );
  // [lc-123-rev4] 顶栏 chrome 色（首页 hero 亮度采样结果；CarouselView 上报）。
  // 只在首页生效：发现/库/详情页顶栏底下是应用底色 → 交回 "auto"（跟随主题）。
  const [heroTone, setHeroTone] = useState<ChromeTone>("auto");
  const onHeroTone = useCallback((t: ChromeTone) => setHeroTone(t), []);
  // [ambient-tint] 动态海报环境光：仅在设置中详情页版式切为 "polaris"（影院）且非性能模式时生效。
  const [homeHeroSrc, setHomeHeroSrc] = useState<string | null>(null);
  const [detailHeroSrc, setDetailHeroSrc] = useState<string | null>(null);
  const onHomeHeroSrc = useCallback((src: string | null) => setHomeHeroSrc(src), []);
  const onDetailAmbientSrc = useCallback((src: string | null) => setDetailHeroSrc(src), []);
  useEffect(() => {
    const enabled = (settings.detailStyle ?? "polaris") === "polaris" && !settings.perfMode;
    if (!enabled) {
      applyAmbientTintToDocument(null);
      return;
    }
    const targetSrc = view === "detail" ? detailHeroSrc : view === "home" ? homeHeroSrc : null;
    if (!targetSrc) {
      applyAmbientTintToDocument(null);
      return;
    }
    let alive = true;
    void sampleAmbientRgb(targetSrc).then((rgb) => {
      if (alive) applyAmbientTintToDocument(rgb);
    });
    return () => {
      alive = false;
    };
  }, [settings.detailStyle, settings.perfMode, view, homeHeroSrc, detailHeroSrc]);
  // 启动会话检查期：不渲染任何视图，避免带有效会话时闪登录页
  const [booting, setBooting] = useState(true);
  const [username, setUserName] = useState("");
  const [server, setServer] = useState("");
  // [lc-128] 设置面板（缓存 + 关于）开关；入口在侧栏快捷操作卡（设置）
  const [settingsOpen, setSettingsOpen] = useState(false);
  // [lc-1886] 打开设置面板时默认选中的标签：点侧栏底部用户行 → "account"，齿轮 → "general"
  const [settingsTab, setSettingsTab] = useState<"general" | "account">("general");
  // [lc-1599] 反馈面板（工单制）开关；入口在侧栏快捷操作卡（反馈）
  const [feedbackOpen, setFeedbackOpen] = useState(false);
  // 赞助支持弹窗开关；入口在侧栏底部卡片（原账号跳转改赞助支持）
  const [sponsorOpen, setSponsorOpen] = useState(false);
  // [lc-1600] 游客模式（未登录也能用）：true = 本会话按游客态走 —— 首页取数走
  // 「AniList 当季 + TMDB 周热门」兜底链；查看详情/播放改为弹登录引导。
  // 初始值从启动标记推导（LoginPage 写入）；登录成功（loadHome）时清掉标记并置回 false。
  const [guest, setGuest] = useState(() => localStorage.getItem("anibox-guest") === "1");
  // [lc-1600] 「查看详情 / 播放需要登录」引导弹窗
  const [guestAsk, setGuestAsk] = useState(false);
  // [lc-1710] 启动更新提示弹窗：发现新版本或后台下载就绪后自动弹出
  const [updatePrompt, setUpdatePrompt] = useState<{
    info: UpdateCheckResult;
    downloaded?: UpdateDownloadResult | null;
  } | null>(null);
  // 启动自动检查只做一次；同一版本本次运行只弹一次（「稍后提醒」会转后台下载，下完再弹一次安装页）
  const autoUpdateTimer = useRef<number | null>(null);
  // [lc-1787] 12 小时定时复查句柄（卸载时清理）
  const autoUpdateInterval = useRef<number | null>(null);
  const autoUpdateDone = useRef(false);
  const promptedVersions = useRef<Set<string>>(new Set());
  /** 本次运行已弹出过「安装包就绪/立即安装」页的版本，避免点「稍后安装」后重复打扰 */
  const readyPromptedVersions = useRef<Set<string>>(new Set());
  const [sum, setSum] = useState<Record<string, number>>({});
  const [favTotal, setFavTotal] = useState<number | null>(null);

  // [lc-1660] 刷新侧栏「收藏」计数：收藏动作散落在 PosterCard / RatingWidget / MovieHero，
  // 它们成功后派发 anibox-favorites-changed（轻量跨组件通道），这里统一回源拿真实总数。
  // 失败静默 —— 保持旧值，避免一次网络抖动把计数清零。
  const refreshFavTotal = useCallback(async () => {
    try {
      const r = await invoke<{ total: number }>("get_favorites", { page: 1 });
      setFavTotal(typeof r?.total === "number" ? r.total : 0);
    } catch {
      /* 失败保持旧值 */
    }
  }, []);

  // [lc-1660] 收藏/取消收藏后立即刷新计数
  useEffect(() => {
    const onFavChanged = () => {
      void refreshFavTotal();
    };
    window.addEventListener("anibox-favorites-changed", onFavChanged);
    return () => window.removeEventListener("anibox-favorites-changed", onFavChanged);
  }, [refreshFavTotal]);

  // [lc-1660] 兜底：切回首页时也刷新一次（成本低）
  useEffect(() => {
    if (view === "home") void refreshFavTotal();
  }, [view, refreshFavTotal]);

  /* ── [lc-1710] 启动自动检查更新 + [lc-1787] 常驻 12 小时定时复查 ──
     进入主界面（非登录页、启动会话检查完成、免责声明已处理）后延迟 5 秒请求一次
     `update_check`，避开首屏加载抢资源；之后**每 12 小时复查一次**（应用挂后台/长驻
     不重启的用户也能在发新版当天收到提醒）。无更新/请求失败一律静默；
     同一版本本次运行只弹一次（promptedVersions 在弹出时即记账，「稍后」后 12 小时
     后的复查也不会再弹同版本；出了更新的版本号才再弹）。 */
  useEffect(() => {
    if (!ALLOW_SELF_UPDATE) return;
    if (booting || view === "login" || disclaimerOpen) return;
    // [lc-2090] 用户关闭更新提醒：**立即停掉一切**（未触发的 5s 定时器、12h 复查 interval
    // 一并清掉），本 effect 直接退出；重新打开开关时 deps 变化会重新走下面的调度。
    if (settings.updateRemindOff === true) {
      if (autoUpdateTimer.current !== null) {
        window.clearTimeout(autoUpdateTimer.current);
        autoUpdateTimer.current = null;
      }
      if (autoUpdateInterval.current !== null) {
        window.clearInterval(autoUpdateInterval.current);
        autoUpdateInterval.current = null;
      }
      return;
    }
    if (autoUpdateDone.current || autoUpdateTimer.current !== null) return;
    const runCheck = () =>
      invoke<unknown>("update_check")
        .then((raw) => {
          const r = normalizeCheck(raw);
          // 同步给全局调度器：若新一版发布会自动淘汰旧版状态/取消旧版下载；若本地已有新版安装包则直接就绪
          updateManager.syncFromCheck(r);
          if (!r.hasUpdate || !r.latestVersion) return;
          if (promptedVersions.current.has(r.latestVersion)) return;
          promptedVersions.current.add(r.latestVersion);
          if (r.updateType === "full" && r.cachedDownload?.path) {
            readyPromptedVersions.current.add(r.latestVersion);
            setUpdatePrompt({ info: r, downloaded: r.cachedDownload });
          } else {
            setUpdatePrompt({ info: r });
          }
        })
        .catch(() => {
          /* 静默：更新检查失败不打扰用户 */
        });
    autoUpdateTimer.current = window.setTimeout(() => {
      autoUpdateTimer.current = null;
      autoUpdateDone.current = true;
      void runCheck();
      // [lc-1787] 12h 定时复查（update_check 后端自带 30s 结果缓存，长间隔下无请求浪费）
      autoUpdateInterval.current = window.setInterval(() => void runCheck(), 12 * 3600 * 1000);
    }, 5000);
    return () => {
      if (autoUpdateInterval.current !== null) {
        window.clearInterval(autoUpdateInterval.current);
        autoUpdateInterval.current = null;
      }
    };
  }, [booting, view, disclaimerOpen, settings.updateRemindOff]);

  // 后台静默下载完成回调：自动弹出「新版本已就绪 / 立即安装」更新页面
  useEffect(() => {
    if (!ALLOW_SELF_UPDATE) return;
    return updateManager.onBackgroundReady((info, downloaded) => {
      if (settings.updateRemindOff === true) return;
      const ver = info.latestVersion;
      if (!ver || readyPromptedVersions.current.has(ver)) return;
      readyPromptedVersions.current.add(ver);
      promptedVersions.current.add(ver);
      setUpdatePrompt({ info, downloaded });
    });
  }, [settings.updateRemindOff]);

  // 卸载时清掉还没触发的定时器（组件卸载 = 应用关闭，正常不会发生）
  useEffect(
    () => () => {
      if (autoUpdateTimer.current !== null) window.clearTimeout(autoUpdateTimer.current);
    },
    [],
  );

  /* ── dev 调试：真实更新弹窗 ──
     控制台调用 `__aniboxRealUpdate("4.5.0")` 打开可点击的更新弹窗，
     按钮会真正调用 update_download / update_install（点「稍后提醒」将转后台下载并在完成后自动弹出安装更新页）。 */
  useEffect(() => {
    if (!import.meta.env.DEV || !ALLOW_SELF_UPDATE) return;
    const openRealUpdate = (version = "4.5.0", type: "full" | "hotfix" = "full") => {
      const info: UpdateCheckResult = {
        hasUpdate: true,
        currentVersion: "4.6.0",
        latestVersion: version,
        updateType: type,
        notes:
          "## 模拟更新推送测试\n\n" +
          "- 点击「**稍后提醒**」后，应用将在后台自动静默下载真实安装包；\n" +
          "- 后台下载完成后，将自动弹出「**新版本已就绪**」安装更新页面；\n" +
          "- 下载新版本或升级重启后，旧版本安装包会自动清理。",
        publishedAt: "2026-11-28",
        downloadUrl: "",
        patchUrl: "",
        htmlUrl: "https://github.com/FNOSP/AniBox/releases",
        source: "自建镜像（模拟触发）",
      };
      readyPromptedVersions.current.delete(version);
      updateManager.syncFromCheck(info);
      setUpdatePrompt({ info });
    };
    window.__aniboxRealUpdate = openRealUpdate;
    return () => {
      if (window.__aniboxRealUpdate === openRealUpdate) delete window.__aniboxRealUpdate;
    };
  }, []);

  /* [progress] 首页「继续观看」刷新：后端把进度回传飞牛 `play/record` 成功后广播
     `watch-progress`，这里防抖 1.2s 再拉 `get_continue_watching`（飞牛 play/list）。
     起播后第一条进度即触发 → 继续观看卡片马上出现；播放结束再兜底刷一次。 */
  useEffect(() => {
    if (guest) return;
    let timer: number | undefined;
    let disposed = false;
    const schedule = () => {
      if (disposed) return;
      window.clearTimeout(timer);
      timer = window.setTimeout(() => {
        invoke<PlayItem[]>("get_continue_watching")
          .then((c) => {
            if (!disposed) setContinueList(Array.isArray(c) ? c : []);
          })
          .catch(() => {});
      }, 1200);
    };
    const un1 = listen("watch-progress", schedule);
    const un2 = listen<{ phase?: string }>("mpv-load", (e) => {
      if (e.payload?.phase === "ended") schedule();
    });
    return () => {
      disposed = true;
      window.clearTimeout(timer);
      un1.then((f) => f()).catch(() => {});
      un2.then((f) => f()).catch(() => {});
    };
  }, [guest]);

  /* [lc-2307] 普通剧集切清晰度：mpv 底栏菜单点了某档 → Rust emit →
   * 这里调命令执行（建转码会话 / 原地换档）。
   *
   * **独立成一个 effect 且不依赖 guest**：之前挂在"继续观看刷新"那个
   * `if (guest) return` 的 effect 里，游客态/未登录恢复期间监听器根本不注册；
   * 而清晰度是播放器功能，与登录态无关。
   * 注册失败要在 console 留痕，否则用户点菜单没反应时无从排查。 */
  useEffect(() => {
    let alive = true;
    const un = listen<{ height?: number }>("anibox-quality-switch", (e) => {
      if (!alive) return;
      const h = typeof e.payload?.height === "number" ? e.payload.height : 0;
      console.info("[quality] 收到切换请求 height=" + h);
      invoke("apply_quality_switch", { height: h }).catch((err) => {
        console.error("[quality] 切换清晰度失败:", err);
      });
    });
    un.catch((e) => console.error("[quality] 监听注册失败:", e));
    return () => {
      alive = false;
      un.then((f) => f()).catch(() => {});
    };
  }, []);

  /* 播放器底栏切版本：mpv 底栏版本菜单点了某个版本 → Rust emit → 调命令原位续播切换 */
  useEffect(() => {
    let alive = true;
    const un = listen<{ media_guid?: string }>("anibox-version-switch", (e) => {
      if (!alive) return;
      const mg = typeof e.payload?.media_guid === "string" ? e.payload.media_guid.trim() : "";
      if (!mg) return;
      console.info("[version] 收到切换版本请求 media_guid=" + mg);
      invoke("apply_version_switch", { mediaGuid: mg }).catch((err) => {
        console.error("[version] 切换版本失败:", err);
      });
    });
    un.catch((e) => console.error("[version] 监听注册失败:", e));
    return () => {
      alive = false;
      un.then((f) => f()).catch(() => {});
    };
  }, []);

  useEffect(() => {
    // 用户名 / 服务器地址：侧栏底部卡片展示用
    invoke<Config>("get_config")
      .then((c) => {
        setUserName(c.username);
        setServer(c.server);
      })
      .catch(() => {});
  }, []);

  /* [lc-1993] 错误出口统一收敛：会话失效 → 不展示原文、触发重登/跳登录；
     网络类 → 翻成人话；其它 → 原样展示（细节对用户有用，不吞）。
     埋点记录「错误归类 → 处理动作」，内部 code 只进日志。 */
  const reportErr = useCallback((raw: unknown, context?: string) => {
    const kind = classifyError(raw);
    if (kind === "auth-expired") {
      setErr("");
      const fired = notifyAuthExpired();
      void invoke("lat_trace", {
        msg: `[lc-1993] 归类=会话失效 动作=${fired ? "触发重登/跳登录" : "并发去重(已处理)"}`,
      }).catch(() => {});
      return;
    }
    const msg = userFacingError(raw);
    setErr(context ? `${context}：${msg}` : msg);
    void invoke("lat_trace", {
      msg: `[lc-1993] 归类=${kind} 动作=展示${context ? ` 上下文=${context}` : ""} msg=${msg}`,
    }).catch(() => {});
  }, []);

  // 首页数据完整加载（启动无缓存/手动刷新/登录后）：拉全量并回填
  const loadHome = useCallback(async () => {
    // [lc-1600] 走到这里 = 登录成功（或已有有效会话）：游客标记完成使命，清掉
    try {
      localStorage.removeItem("anibox-guest");
    } catch {
      /* ignore */
    }
    setGuest(false);
    setErr("");
    setHomeLoading(true);
    /* [lc-2637] 记下取数开始时的用户导航序号（见 navSeqRef 的说明）：
       回来时序号变了 = 用户等不及已经自己切到别的页，这里就只回填数据、不抢页面。 */
    const seq0 = navSeqRef.current;
    try {
      const [libData, cont, car, sumData, favData] = await Promise.all([
        invoke<Lib[]>("get_media_libs"),
        invoke<PlayItem[]>("get_continue_watching").catch(() => [] as PlayItem[]),
        invoke<{ list: MediaItem[]; total: number }>("get_carousel_items").catch(() => ({
          list: [],
          total: 0,
        })),
        invoke<Record<string, number>>("get_media_sum").catch(() => ({})),
        invoke<{ total: number }>("get_favorites", { page: 1 }).catch(() => ({ total: 0 })),
      ]);
      setSum(sumData ?? {});
      setFavTotal(typeof favData?.total === "number" ? favData.total : 0);
      /* [lc-2615] `get_media_libs` 的**真实返回形态不止一种**（后端 `merge_libs` 就为
         `Null` / `{data:[]}` / `{list:[]}` / 裸数组四种都做了兼容）。
         前端这里原来只认裸数组，形状一变就整体 `[]` —— 表现就是「后台明明算出了库，
         首页却一张都没有」，而且日志里毫无痕迹（后端是成功的）。
         现在按后端同一套口径取：裸数组 → `data` → `list`，都没有才空。 */
      const libsArr = (() => {
        const raw = libData as unknown;
        if (Array.isArray(raw)) return raw as Lib[];
        if (raw && typeof raw === "object") {
          const o = raw as { data?: unknown; list?: unknown };
          if (Array.isArray(o.data)) return o.data as Lib[];
          if (Array.isArray(o.list)) return o.list as Lib[];
        }
        return [] as Lib[];
      })();
      const carList = (car?.list ?? []).filter((it) => it && it.guid && it.title).slice(0, 8);
      const contArr = Array.isArray(cont) ? cont : [];
      const loadSeq = ++homeLoadSeqRef.current;
      // 0ms 同步注水：已缓存过的轮播条目首帧即落位 TMDB 首张图 / 用户偏好图，零闪烁切图
      const hydrated = hydrateCarouselFromCache(carList);
      const allHydrated =
        hydrated.items.length === 0 ||
        hydrated.items.every((it) => hydrated.hydratedGuids.has(it.guid));
      setLibs(libsArr);
      setContinueList(contArr);
      setCarousel(hydrated.items);
      setCarouselBds(hydrated.bds);
      setCarouselPosters(hydrated.posters);
      setCarouselLogos(hydrated.logos);
      setCarouselMeta(hydrated.meta);
      setHomeArtPicks(hydrated.artPicks);
      setCarouselVisualReady(allHydrated);
      setLibRows(libsArr.map((l) => ({ lib: l, items: [], total: 0 })));
      /* [lc-2637] 只在「落点场景」改页面：用户还在登录页（启动/登录后的首次取数）或本就在
         首页，才把他落到首页。用户已经在发现页 / 库里 / 详情页时**只回填数据** ——
         此前这里无条件 setPage("home")+setView("home")，把异步回来时的当前页强行拽回首页，
         正是「首次点击切页要点两次」的根因；后台重载（网盘刮削广播、自动扫描）也会这样
         把用户从发现页拽走。 */
      if (navSeqRef.current === seq0 && (viewRef.current === "login" || viewRef.current === "home")) {
        setPage("home");
        setView("home");
      }

      // 全新未缓存条目的慢网兜底闸门：600ms 内等待本地磁盘缓存/TMDB 首图聚合，超时再放行飞牛兜底
      const fallbackGate = allHydrated
        ? null
        : window.setTimeout(() => {
            if (homeLoadSeqRef.current === loadSeq) {
              setCarouselVisualReady(true);
            }
          }, 600);

      // 轮播条目聚合解析链：飞牛详情（锚点 + 兜底）→ TMDB 首张图（原图落盘）→ 磁盘偏好真源，
      // 全部收敛后再一次性原子提交，彻底杜绝「飞牛竖图 → 飞牛糊图 → TMDB 图 → 偏好图」连环切图。
      void (async () => {
        try {
          const rs = await Promise.allSettled(
            carList.map((it) => invoke<Record<string, unknown>>("get_item_detail", { guid: it.guid })),
          );
          if (homeLoadSeqRef.current !== loadSeq) return;

          const fnBds: Record<string, string> = {};
          const fnPosters: Record<string, string> = {};
          const fnLogos: Record<string, string> = {};
          const enrich: Record<string, Partial<MediaItem>> = {};
          const fb: { guid: string; it: MediaItem; arg: Record<string, unknown>; mediaType: "tv" | "movie" }[] = [];
          const str = (v: unknown): string => (v == null ? "" : String(v).trim());

          rs.forEach((r, i) => {
            const it = carList[i];
            const mediaType: "tv" | "movie" = isSeriesMediaType(it.type) ? "tv" : "movie";
            if (r.status === "fulfilled") {
              const d = r.value;
              const bd = pickLargestImg(d.backdrops) || pickImgStr(d, ["backdrops", "backdrop"]);
              // 飞牛兜底横图按满屏档位（1920）拉取，避免代理默认 w=500 在 hero 拉伸发糊；
              // imgUrl 对完整协议 URL 幂等直通，下游再调用也无害。
              if (bd) fnBds[it.guid] = imgUrl(bd, NAS_HERO_IMG_WIDTH);
              const ps = pickLargestImg(d.posters) || pickImgStr(d, ["posters", "poster"]);
              if (ps) fnPosters[it.guid] = ps;
              const lg = pickImgStr(d, ["logos", "logo"]);
              if (lg) fnLogos[it.guid] = lg;

              const trim = str(pick(d, ["trim_id", "trimId"]));
              const tmdbId = extractTmdbId({
                tmdb_id: pick(d, ["tmdb_id", "tmdbId"]) as string | number | undefined,
                trim_id: trim,
              });
              const imdbId =
                str(pick(d, ["imdb_id", "imdbId"])) || (/^tt\d+$/i.test(trim) ? trim.toLowerCase() : "");

              fb.push({
                guid: it.guid,
                it,
                mediaType,
                arg: {
                  title: String(pick(d, ["tvTitle", "title"]) ?? it.title),
                  year: String(it.release_date || it.air_date || "").slice(0, 4),
                  mediaType,
                  trimId: trim || undefined,
                  tmdbId: tmdbId || undefined,
                  imdbId: imdbId || undefined,
                },
              });

              const ov = pick(d, ["overview"]);
              const va = pick(d, ["vote_average"]);
              const rd = pick(d, ["release_date", "air_date"]);
              const patch: Partial<MediaItem> = {};
              if (tmdbId) {
                const nId = Number(tmdbId);
                if (nId > 0) {
                  patch.tmdb_id = nId;
                  rememberTmdbId(it.guid, nId);
                }
              }
              if (ov && !it.overview) patch.overview = String(ov);
              if (va && (!it.vote_average || it.vote_average === "0")) patch.vote_average = String(va);
              if (rd && !it.release_date) patch.release_date = String(rd);
              if (Object.keys(patch).length) enrich[it.guid] = patch;
            } else {
              fb.push({
                guid: it.guid,
                it,
                mediaType,
                arg: {
                  title: it.title,
                  year: String(it.release_date || it.air_date || "").slice(0, 4),
                  mediaType,
                  tmdbId: it.tmdb_id ? String(it.tmdb_id) : undefined,
                },
              });
            }
          });

          // 拉取 TMDB 详情（命中 30 天本地磁盘缓存，默认返回 TMDB 首张图片）
          const trs = await Promise.allSettled(
            fb.map(({ guid, arg, mediaType }) =>
              invoke<Record<string, unknown>>("tmdb_show_details", { arg }).then((d) => {
                if (d && !d.error) setCachedTmdb(guid, d);
                return {
                  guid,
                  mediaType,
                  tmdbId: Number(d?.tmdbId ?? 0) || 0,
                  backdrop: String(d?.heroBackdrop ?? "").trim(),
                  poster: String(d?.heroPoster ?? "").trim(),
                  logo: String(d?.titleLogo ?? "").trim(),
                  logoAlt: String(d?.titleLogoAlt ?? "").trim(),
                  meta: tmdbHeroMeta(d),
                };
              }),
            ),
          );
          if (homeLoadSeqRef.current !== loadSeq) return;

          const finalBds: Record<string, string> = { ...hydrated.bds };
          const finalPosters: Record<string, string> = { ...hydrated.posters };
          const finalLogos: Record<string, string> = { ...hydrated.logos };
          const finalMetas: Record<string, HeroMeta> = { ...hydrated.meta };
          const visualPatch: Record<string, Partial<Omit<CarouselVisualEntry, "updatedAt">>> = {};

          // 先放飞牛兜底（仅填补空缺，绝不拿飞牛糊图覆盖已存在的 TMDB 首图）
          for (const it of carList) {
            if (!finalBds[it.guid] && fnBds[it.guid]) finalBds[it.guid] = fnBds[it.guid];
            if (!finalPosters[it.guid] && fnPosters[it.guid]) finalPosters[it.guid] = fnPosters[it.guid];
            if (!finalLogos[it.guid] && fnLogos[it.guid]) finalLogos[it.guid] = fnLogos[it.guid];
          }

          // 再以 TMDB 首张图片为权威默认图覆盖
          for (const t of trs) {
            if (t.status !== "fulfilled") continue;
            const v = t.value;
            const entry: Partial<Omit<CarouselVisualEntry, "updatedAt">> = {
              mediaType: v.mediaType,
            };
            if (v.tmdbId > 0) {
              entry.tmdbId = v.tmdbId;
              rememberTmdbId(v.guid, v.tmdbId);
              enrich[v.guid] = { ...(enrich[v.guid] ?? {}), tmdb_id: v.tmdbId };
            }
            if (v.backdrop) {
              const u = tmdbImg(v.backdrop, tmdbBackdropSize());
              finalBds[v.guid] = u;
              entry.backdrop = u;
            } else if (fnBds[v.guid]) {
              entry.backdrop = fnBds[v.guid];
            }
            if (v.poster) {
              const u = tmdbImg(v.poster, "w780");
              finalPosters[v.guid] = u;
              entry.poster = u;
            } else if (fnPosters[v.guid]) {
              entry.poster = fnPosters[v.guid];
            }
            const lg = v.logo || v.logoAlt;
            if (lg) {
              const u = tmdbImg(lg, "w500");
              finalLogos[v.guid] = u;
              entry.logo = u;
            } else if (fnLogos[v.guid]) {
              entry.logo = fnLogos[v.guid];
            }
            if (Object.keys(v.meta).length) {
              finalMetas[v.guid] = v.meta;
              entry.meta = v.meta;
            }
            visualPatch[v.guid] = entry;
          }

          saveCarouselVisualEntries(visualPatch);

          const finalItems = hydrated.items.map((it) =>
            enrich[it.guid] ? { ...it, ...enrich[it.guid] } : it,
          );

          // 同步批量校对本地磁盘上的用户艺术图偏好，与 TMDB 首图同帧提交
          const ownerPairs: { guid: string; owner: string }[] = [];
          for (const it of finalItems) {
            const owner = resolveCarouselOwner(it);
            if (owner) ownerPairs.push({ guid: it.guid, owner });
          }
          let diskPicks: Record<string, ArtworkPicks> = { ...hydrated.artPicks };
          if (ownerPairs.length > 0) {
            try {
              const byOwner = await readDetailArtworkBatch(ownerPairs.map((p) => p.owner));
              if (homeLoadSeqRef.current !== loadSeq) return;
              const nextPicks: Record<string, ArtworkPicks> = {};
              for (const { guid, owner } of ownerPairs) {
                const p = byOwner[owner];
                if (p && Object.keys(p).length > 0) nextPicks[guid] = p;
              }
              diskPicks = nextPicks;
            } catch {
              /* 磁盘读取失败保留已注水偏好 */
            }
          }

          if (homeLoadSeqRef.current !== loadSeq) return;
          if (fallbackGate != null) window.clearTimeout(fallbackGate);

          setCarousel((prev) =>
            prev.map((it) => (enrich[it.guid] ? { ...it, ...enrich[it.guid] } : it)),
          );
          setCarouselBds(finalBds);
          setCarouselPosters(finalPosters);
          setCarouselLogos(finalLogos);
          setCarouselMeta(finalMetas);
          setHomeArtPicks(diskPicks);
          setCarouselVisualReady(true);
        } finally {
          if (fallbackGate != null) window.clearTimeout(fallbackGate);
        }
      })();

      // 每个库的第一页剧集（并行，按库顺序填回）
      // [lc-112] 原来只有 .then() 没有 .catch()：任何一个库取数失败都会被静默吞掉，
      // 该库 items 永远为空 ⇒ 整排不渲染（首页看起来"少了几个库"），且没有任何报错提示。
      libsArr.forEach((lib, idx) => {
        fetchLibPage(lib.guid, null, 1)
          .then(({ list, total }) => {
            setLibRows((rows) => {
              const next = [...rows];
              if (next[idx]) next[idx] = { lib, items: list, total };
              return next;
            });
          })
          .catch((e) => reportErr(e, `加载媒体库「${lib.title}」失败`));
      });
    } catch (e) {
      reportErr(e);
      // [lc-2637] 失败兜底也只在「用户还在登录页/首页」时才落 home ——
      // 后台重载失败不该把人从发现页/库里拽回来。
      if (viewRef.current === "login" || viewRef.current === "home") setView("home");
    } finally {
      setHomeLoading(false);
    }
  }, [reportErr]);

  /* [lc-1993] 会话失效处理链：先静默探活（单接口/网络偶发抖动 → 重拉首页）；
     确实失效才跳登录页（登录页会按记住的密码再静默重登一次）。
     并发去重由 `notifyAuthExpired` 保证：同时过期的多个请求只走这一条。

     [lc-2625] **必须限次，否则会打爆栈**：`probe_session` 成功但首页的其它请求
     持续报「会话失效」时（例如服务端某些接口已失效而 user/info 还能通），
     本处理器会 `loadHome()` → 再次失败 → `reportErr` → `notifyAuthExpired`
     → 又进这里，形成 10ms 量级的自激循环。实测几十万轮后
     `0xc00000fd`（栈溢出）直接崩掉进程。
     去重器有 `authCooldownMs`，但 `await loadHome()` 本身要跨多个 tick，
     每个 tick 都可能重新触发，冷却挡不住。
     所以：**探活成功后的「静默重拉」只允许一次**，第二次仍失败就按会话真失效处理。 */
  const silentReloadUsed = useRef(false);
  useEffect(() => {
    return setAuthExpiredHandler(async () => {
      try {
        await invoke("probe_session");
        if (!silentReloadUsed.current) {
          silentReloadUsed.current = true;
          void invoke("lat_trace", { msg: "[lc-1993] 动作=探活通过 → 静默重拉首页（一次性）" }).catch(() => {});
          setErr("");
          await loadHome();
          return;
        }
        void invoke("lat_trace", {
          msg: "[lc-2625] 动作=探活通过但已用过静默重拉 → 判定会话实际不可用，转登录页",
        }).catch(() => {});
      } catch {
        /* 探活失败 = 会话确实失效 */
      }
      if (view === "login") return;
      void invoke("lat_trace", {
        msg: "[lc-1993] 动作=跳登录页（登录页会先尝试自动重登）",
      }).catch(() => {});
      setErr("");
      setLoginNotice(AUTH_EXPIRED_TEXT);
      setView("login");
    });
  }, [loadHome, view]);

  /* [lc-1993] 兜底：任何路径把会话失效原文塞进 `err`（如某组件自己的 catch），
     这里立即清掉并交给统一处理链，保证首页不展示内部报文。 */
  useEffect(() => {
    if (err && isAuthExpired(err)) {
      setErr("");
      notifyAuthExpired();
    }
  }, [err]);

  /* ── [lc-1600] 游客首页取数：未登录 → 飞牛接口不可用，改用公开数据源合成 6 条伪 MediaItem ──
     [lc-1604] 两半都来自 TMDB（中文名/中文简介 + 官方横图 backdrop + 官方海报，同一套来源）：
     3 条「热门番剧」（mode=anime）+ 3 条 TMDB 周热门剧集（mode=trending），
     顺序：番剧在前、剧集在后。任一来源失败只丢那一半（Promise.allSettled）——
     能拿几条算几条，两条链都空就是空首页，**绝不进错误态**（游客仍可去发现页）。 */
  const loadGuestHome = useCallback(async () => {
    setErr("");
    setHomeLoading(true);
    /* [lc-2637] 同 loadHome：记下开始时的导航序号，回来时用户已自己切走就不抢页面。 */
    const seq0 = navSeqRef.current;
    try {
      /* [lc-2614] 游客态也要拉媒体库：网盘库与**媒体服务器库**都不依赖飞牛会话
         （后端 `get_media_libs` 在飞牛失败时会单独返回它们，见 lib.rs 的降级分支）。
         只用 Emby、没登录飞牛的用户，首页必须能看到自己的媒体库 —— 这正是用户报障
         「登录了 emby 但没有变成媒体库在首页展示」的那一半。
         飞牛侧未登录时 `get_media_libs` 可能整体 reject（一个来源都没有），
         所以这里 catch 成空数组，不影响下方的 TMDB 游客轮播。 */
      const mediaLibsP = invoke<Lib[]>("get_media_libs").catch(() => [] as Lib[]);
      const [animeRes, tvRes] = await Promise.allSettled([
        invoke<{ items?: TmdbDiscoverItem[] }>("tmdb_discover", {
          arg: { mode: "anime", mediaType: "tv", page: 1 },
        }),
        invoke<{ items?: TmdbDiscoverItem[] }>("tmdb_discover", {
          arg: { mode: "trending", mediaType: "tv", page: 1 },
        }),
      ]);

      const items: MediaItem[] = [];
      const bds: Record<string, string> = {};
      const posters: Record<string, string> = {};
      // [lc-2390] 游客首页的标签行数据：discover 只给题材（genres），没有状态/集数
      const guestMeta: Record<string, HeroMeta> = {};
      const visualPatch: Record<string, Partial<Omit<CarouselVisualEntry, "updatedAt">>> = {};
      // [lc-1604] 两半共用 `guest-tmdb-{id}` 作 guid：同一部动画也可能同时进周热门，
      // 用 Set 记已用 id，只保留先出现的（番剧半边在前）。
      const used = new Set<number>();

      // ① 番剧：TMDB 热门番剧前 3（[lc-1604] 与剧集半边同一套映射：中文名/简介 + 官方横图/海报）
      if (animeRes.status === "fulfilled") {
        for (const it of (animeRes.value?.items ?? []).slice(0, 3)) {
          const id = Number(it.tmdbId) || 0;
          const title = String(it.title || it.originalTitle || "").trim();
          if (!id || !title || used.has(id)) continue;
          used.add(id);
          const guid = `guest-tmdb-${id}`;
          const posterUrl = it.poster ? tmdbImg(it.poster, "w500") : undefined;
          const bdUrl = it.backdropPath ? tmdbImg(it.backdropPath, tmdbBackdropSize()) : undefined;
          items.push({
            guid,
            title,
            type: "TV",
            tmdb_id: id,
            poster: posterUrl,
            overview: it.overview || "",
            vote_average: it.rating ? String(it.rating) : "",
            release_date: it.date || (it.year ? `${it.year}-01-01` : ""),
          });
          if (bdUrl) bds[guid] = bdUrl;
          if (posterUrl) posters[guid] = posterUrl;
          if (it.genres?.length) guestMeta[guid] = { genres: it.genres.slice(0, MAX_GENRES) };
          visualPatch[guid] = {
            tmdbId: id,
            mediaType: "tv",
            backdrop: bdUrl,
            poster: posterUrl,
            meta: guestMeta[guid],
          };
        }
      }

      // ② 剧集：TMDB 周热门前 3（海报/横图都走 fntvimg 代理；横图取 original 档，与登录态 hero 同规格）
      if (tvRes.status === "fulfilled") {
        for (const it of (tvRes.value?.items ?? []).slice(0, 3)) {
          const id = Number(it.tmdbId) || 0;
          const title = String(it.title || it.originalTitle || "").trim();
          if (!id || !title || used.has(id)) continue;
          used.add(id);
          const guid = `guest-tmdb-${id}`;
          const posterUrl = it.poster ? tmdbImg(it.poster, "w500") : undefined;
          const bdUrl = it.backdropPath ? tmdbImg(it.backdropPath, tmdbBackdropSize()) : undefined;
          items.push({
            guid,
            title,
            type: "TV",
            tmdb_id: id,
            poster: posterUrl,
            overview: it.overview || "",
            vote_average: it.rating ? String(it.rating) : "",
            release_date: it.date || (it.year ? `${it.year}-01-01` : ""),
          });
          if (bdUrl) bds[guid] = bdUrl;
          if (posterUrl) posters[guid] = posterUrl;
          if (it.genres?.length) guestMeta[guid] = { genres: it.genres.slice(0, MAX_GENRES) };
          visualPatch[guid] = {
            tmdbId: id,
            mediaType: "tv",
            backdrop: bdUrl,
            poster: posterUrl,
            meta: guestMeta[guid],
          };
        }
      }

      saveCarouselVisualEntries(visualPatch);
      const hydrated = hydrateCarouselFromCache(items, {
        bds,
        posters,
        logos: {},
        meta: guestMeta,
      });

      setLibs([]);
      setContinueList([]);
      setCarousel(hydrated.items);
      setCarouselBds(hydrated.bds);
      setCarouselPosters(hydrated.posters);
      setCarouselLogos(hydrated.logos);
      // [lc-2390] 游客只填题材：discover 端点**不带 status / last_episode_to_air**
      //   （见 types.ts 的 TmdbDiscoverItem 注释），拿不到就不编 —— 状态与集数两项
      //   在游客首页不出现，标签行退成「年份 · 题材 · 评分」，这比编一个「连载中」诚实。
      setCarouselMeta(hydrated.meta);
      setHomeArtPicks(hydrated.artPicks);
      setCarouselVisualReady(true);
      setLibRows([]);
      setSum({});
      // [lc-2614] 媒体库（网盘/媒体服务器）：与登录态同一套渲染 —— 卡片墙 + 横排。
      // 轮播仍是 TMDB 发现数据（游客没有飞牛库可做轮播），两者互不干扰。
      const guestLibs = await mediaLibsP;
      const guestLibArr = Array.isArray(guestLibs) ? guestLibs : [];
      setLibs(guestLibArr);
      setLibRows(guestLibArr.map((l) => ({ lib: l, items: [], total: 0 })));
      guestLibArr.forEach((lib, idx) => {
        fetchLibPage(lib.guid, null, 1)
          .then(({ list, total }) => {
            setLibRows((rows) => {
              const next = [...rows];
              if (next[idx]) next[idx] = { lib, items: list, total };
              return next;
            });
          })
          .catch(() => {
            /* 单个库失败不影响整页（与登录态一样静默降级成空横排） */
          });
      });
      // [lc-2637] 同 loadHome：用户取数期间已自己切走（或本来就在别的页）就不抢页面
      if (navSeqRef.current === seq0 && (viewRef.current === "login" || viewRef.current === "home")) {
        setPage("home");
        setView("home");
      }
    } catch {
      /* 兜底：取数异常也绝不把游客首页打成错误态 */
    } finally {
      setHomeLoading(false);
    }
  }, []);

  /* [lc-2420] 首页图片偏好后台与磁盘静默校对：
     首屏已经通过 `hydrateCarouselFromCache` 0ms 同步命中持久化偏好镜像，
     这里按 `resolveCarouselOwner`（支持飞牛详情补全的 tmdb_id + 大小写不敏感 movie/tv）
     向磁盘校对一次；结果完全一致时保留原 state 引用，零重绘零闪烁。 */
  useEffect(() => {
    if (carousel.length === 0) {
      setHomeArtPicks((prev) => (Object.keys(prev).length === 0 ? prev : {}));
      return;
    }
    const pairs: { guid: string; owner: string }[] = [];
    for (const it of carousel) {
      const owner = resolveCarouselOwner(it);
      if (owner) pairs.push({ guid: it.guid, owner });
    }
    if (pairs.length === 0) return;
    let alive = true;
    readDetailArtworkBatch(pairs.map((p) => p.owner))
      .then((byOwner) => {
        if (!alive) return;
        const next: Record<string, ArtworkPicks> = {};
        for (const { guid, owner } of pairs) {
          const picks = byOwner[owner];
          if (picks && Object.keys(picks).length > 0) {
            next[guid] = picks;
          }
        }
        setHomeArtPicks((prev) => {
          const prevKeys = Object.keys(prev);
          const nextKeys = Object.keys(next);
          if (
            prevKeys.length === nextKeys.length &&
            nextKeys.every((k) => {
              const a = prev[k];
              const b = next[k];
              return (
                a &&
                b &&
                (a.backdrop ?? "") === (b.backdrop ?? "") &&
                (a.poster ?? "") === (b.poster ?? "") &&
                (a.logo ?? "") === (b.logo ?? "")
              );
            })
          ) {
            return prev;
          }
          return next;
        });
      })
      .catch(() => {
        /* 磁盘读取失败保留既有偏好状态，避免误清空 */
      });
    return () => {
      alive = false;
    };
  }, [carousel, artPrefsTick]);

  /* [lc-2420] 详情页改完偏好 → 0ms 同步原地替换首页轮播，再触发一次后台磁盘校对。 */
  useEffect(() => {
    let un: (() => void) | undefined;
    void listen<ArtworkPrefChangedPayload>("artwork://prefs-changed", (e) => {
      setHomeArtPicks((prev) => patchHomeArtPicksFromEvent(carouselRef.current, prev, e.payload));
      setArtPrefsTick((n) => n + 1);
    }).then((f) => {
      un = f;
    });
    return () => un?.();
  }, []);

  // [lc-1640] 顶栏 ⟳：按**当前视图**强制刷新该页数据（原先写死只重拉首页）。
  //   · home：loadHome / loadGuestHome 本身就是强制重拉（get_media_libs 等命令无 Rust 缓存，
  //     每次都直连飞牛；游客链走 tmdb_discover，同样无本地 TTL 命中问题）——直接调用。
  //   · discover/lib/history/detail：bump tick，由对应视图消费后触发它自己的 force 刷新
  //     （TmdbPane/BgmPane 的 force、DetailView.refreshAll、LibView 重载、HistoryView load(true)）。
  //   · login：nav=false ⇒ 顶栏根本不渲染刷新键（无数据可刷，见 TitleBar），这里不必处理。
  const onRefresh = useCallback(() => {
    if (view === "home") {
      if (guest) void loadGuestHome();
      else void loadHome();
      return;
    }
    setRefreshTick((n) => n + 1);
  }, [view, guest, loadHome, loadGuestHome]);

  // [lc-1654] 海报卡「⋯」元数据与管理操作：弹窗目标与动作都由 App 统一持有。
  const posterMatchMeta = useCallback((item: MediaItem) => {
    const isAnime = detectIsAnime(item as Record<string, unknown>, [], item);
    setPosterMetaTarget({
      guid: item.guid,
      title: item.title,
      type: item.type === "Movie" ? "Movie" : "TV",
      seriesGuid: String(item.series_guid || item.guid || "").trim(),
      initialTab: "match",
      isAnime,
    });
  }, []);
  const posterEditMeta = useCallback((item: MediaItem) => {
    const isAnime = detectIsAnime(item as Record<string, unknown>, [], item);
    setPosterMetaTarget({
      guid: item.guid,
      title: item.title,
      type: item.type === "Movie" ? "Movie" : "TV",
      // [lc-1728] 本地覆盖键 = 剧 guid（海报卡条目本身就是剧/电影根，两者一致；集卡兜底用 series_guid）
      seriesGuid: String(item.series_guid || item.guid || "").trim(),
      initialTab: "edit",
      isAnime,
    });
  }, []);
  const posterOpenLocalPicker = useCallback((item: MediaItem) => {
    const seriesGuid = String(item.series_guid || item.guid || "").trim();
    if (!seriesGuid) return;
    const isAnime = detectIsAnime(item as Record<string, unknown>, [], item) === true;
    setPosterPickTarget({
      seriesGuid,
      title: String(item.title || item.tv_title || "").trim(),
      mediaType: item.type === "Movie" ? "movie" : "tv",
      isAnime,
    });
  }, []);
  const posterRefreshMeta = useCallback((item: MediaItem) => {
    setRefreshMetaItem(item);
  }, []);
  const posterUnscrapMeta = useCallback((item: MediaItem) => {
    setUnscrapTarget(item);
  }, []);
  const handleRemoveContinue = useCallback((guid: string, playGuid: string) => {
    setContinueList((prev) =>
      prev.filter((raw) => {
        const g = String(pick(raw, ["guid"]) ?? "");
        const pg = String(pick(raw, ["playGuid", "play_guid"]) ?? "") || g;
        return g !== guid && pg !== playGuid;
      }),
    );
  }, []);

  // [lc-1600] 从登录页进入游客模式：切态 + 切首页；
  // 内存里已有数据（引导弹窗折返回登录页又点「游客模式」）就直接复用，不重拉。
  // [lc-2045] 游客标记在这里写（lc-2042 删掉 LoginPage 的写入后没人写了，
  // 否则每次重启都要重新走 check_session 才发现没登录）。
  const enterGuest = useCallback(() => {
    setGuest(true);
    try { localStorage.setItem("anibox-guest", "1"); } catch { /* ignore */ }
    setLoginNotice("");
    setPage("home");
    setView("home");
    // 启动页设置对游客同样生效：等游客首页数据就绪后再落点（loadGuestHome 会 setPage("home")）
    // [lc-2637] 带上取数开始时的导航序号：用户在等待期间自己切到发现页就不再被拽回启动页
    if (!carousel.length) {
      const s0 = navSeqRef.current;
      void loadGuestHome().then(() => applyLaunchPage(s0));
    } else applyLaunchPage();
  }, [carousel.length, loadGuestHome, applyLaunchPage]);

  // [lc-1513] 子页（库/详情）转场：进出都播动画；返回时目标常驻页补一次轻归位（view-back，不闪透明）
  const [pageAnim, setPageAnim] = useState<string | null>(null);
  const pageAnimTimer = useRef<number | null>(null);
  const clearPageAnim = useCallback(() => {
    if (pageAnimTimer.current) {
      window.clearTimeout(pageAnimTimer.current);
      pageAnimTimer.current = null;
    }
    setPageAnim(null);
  }, []);
  const triggerPageBack = useCallback(() => {
    if (prefersReducedMotion()) {
      clearPageAnim();
      return;
    }
    if (pageAnimTimer.current) window.clearTimeout(pageAnimTimer.current);
    setPageAnim("view-back");
    pageAnimTimer.current = window.setTimeout(() => {
      pageAnimTimer.current = null;
      setPageAnim(null);
    }, DUR.move + 80);
  }, [clearPageAnim]);

  // 回首页：数据还在内存就直接切视图（进详情/库再回来不重拉），否则完整加载
  const goHome = useCallback(() => {
    // [lc-2637] 用户显式点「首页」= 导航意图：序号自增（正在飞的取数回来后不得再抢落点）
    navSeqRef.current += 1;
    const prevView = viewRef.current;
    const wasHome = prevView === "home";
    if (!wasHome && prevView !== "discover" && prevView !== "login") {
      triggerPageBack();
    }
    setPage("home");
    // 切视图**立即**发生（有数据直接显示，没数据由 homeLoading 渲染骨架屏）——
    // 不再依赖 loadHome 在末尾 setView("home")：那条路径现在只在「登录页→首页」时才动视图，
    // 否则后台取数回来会把用户从发现页/库里拽走。
    setView("home");
    // 已经在首页就不用重拉（首次进首页的取数已经/正在跑，重复调用会并发两轮）
    if (wasHome || carousel.length > 0) return;
    if (guest) void loadGuestHome();
    else void loadHome();
  }, [carousel.length, loadHome, loadGuestHome, guest, triggerPageBack]);

  // [lc-123] 去发现页：**不预取**（DiscoverView 的首拉闸门是 active=view==="discover"），
  // 首页数据原样留在内存（切回来不重拉）
  const goDiscover = useCallback(() => {
    // [lc-2637] 用户显式切页 = 导航意图（同 goHome）
    navSeqRef.current += 1;
    setPage("discover");
    setView("discover");
  }, []);

  // 顶栏胶囊：首页走 goHome（有数据不重拉），发现走 goDiscover
  // [lc-123-rev6] 页面切换动效（首页 ↔ 发现）：两条视图都是常驻挂载，切换时给**进入/离开各一套**
  // 动画类（出去的 opacity→0 + 反方向位移，进来的反之）；进入侧 animationend 摘掉动画类
  // （另配兜底定时器：reduced-motion 下没有动画事件，不能留退场层盖在上面）。
  const [paneAnim, setPaneAnim] = useState<{
    dir: "to-discover" | "to-home";
    leaving: "home" | "discover";
  } | null>(null);
  const animTimer = useRef<number | null>(null);
  const [libEnterAnim, setLibEnterAnim] = useState(false);
  const [detailMounted, detailClosing] = useDelayedUnmount(view === "detail" && !!detailItem);
  // [lc-1700] 演员页：条件挂载 + 延迟卸载（与详情页同套转场）
  const [personMounted, personClosing] = useDelayedUnmount(view === "person" && !!personTarget);
  const [libMounted, libClosing] = useDelayedUnmount(view === "lib" && !!activeLib);
  // [lc-1615] 观影记录页：条件挂载 + 延迟卸载（与库页同套转场）
  const [historyMounted, historyClosing] = useDelayedUnmount(view === "history");
  const clearPaneAnim = useCallback(() => {
    if (animTimer.current) {
      window.clearTimeout(animTimer.current);
      animTimer.current = null;
    }
    setPaneAnim(null);
  }, []);
  const onNav = useCallback(
    (p: "home" | "discover") => {
      /* [lc-2637] 先判「是不是真的在切页」：点当前所在那一格（首页按钮点首页）什么也不做 ——
         不要自增序号、不要重播动画、不要重拉数据。旧代码里点「首页」时也会走 goHome，
         在首次加载中（carousel 还空）会再发一次 loadHome，两轮取数回来互相覆盖。
         导航序号的自增在 goHome / goDiscover 里（所有用户切页路径都经过它们，
         含顶栏页名、库页返回、手柄 LB/RB），这里不重复。 */
      if (p === page && viewRef.current === p) return;
      if (p !== page) {
        if (prefersReducedMotion()) {
          clearPaneAnim(); // 少动效：瞬时切换
        } else {
          setPaneAnim({ dir: p === "discover" ? "to-discover" : "to-home", leaving: page });
          if (animTimer.current) window.clearTimeout(animTimer.current);
          animTimer.current = window.setTimeout(() => setPaneAnim(null), DUR.page + 120);
        }
      }
      if (p === "discover") goDiscover();
      else goHome();
    },
    [page, goDiscover, goHome, clearPaneAnim],
  );

  /* [progress] 全局播放进度上报：必须在 App 顶层无条件挂载（不依赖任何页面）。
     详见 src/hooks/usePlaybackProgress.ts 头部注释。 */
  usePlaybackProgress();

  /* [lc-1701] 反馈工单未读：App 层常驻低频轮询（60s，页面隐藏时跳过），
     列表同时作为反馈面板的数据源，避免面板与角标各拉一次。
     打开面板即确认（侧栏角标清零），行内「有新回复」标记保留到点开该工单。 */
  const fb = useFeedbackUnread(feedbackOpen);
  // [lc-2445] 社区通知角标（180s 轮询；未登录/未部署静默为 0）
  const cUnread = useCommunityUnread();
  useEffect(() => {
    if (feedbackOpen) fb.ackPanel();
  }, [feedbackOpen, fb.items, fb.ackPanel]);

  /* 手柄：Start 开关设置面板；LB/RB 切「首页 ↔ 发现」；X 收藏当前焦点卡片。
     播放中的按键（暂停/seek/倍速/停止）由 useGamepad 内部直接调用 Tauri 命令。 */
  useGamepad({
    onStart: () => {
      if (view === "login") return;
      setSettingsOpen((v) => !v);
    },
    onSwitchPage: (dir) => onNav(dir > 0 ? "discover" : "home"),
    onFavorite: () => {
      const el = focusNav.getFocused();
      const heart = el?.querySelector<HTMLElement>(
        '[aria-label="收藏"], [aria-label="取消收藏"]',
      );
      heart?.click();
    },
  });

  /* [liquid-theme] 深浅切换：液体从按钮下方流出、落底飞溅、积聚成波浪液面、上涨盖满视口。
     实现说明（与旧 .theme-veil 的关键差别）：
       · 旧版只能铺一层**新主题纯底色**（圆内是色块，卡片/文字不变）—— 因为主题是全局 class。
       · 现在主题挂在 data-theme 属性上，所以揭示层里放的是**新主题作用域下的视觉快照**：
         液体经过哪里，那里的背景/卡片/文字/边框/图表就已经是新主题了。
       · 每帧只改 <path d> 与一条描边，不 setState（动画期间组件树零重渲染）。
       · 完成时先同步提交主题再拆层，同任务内完成 → 不闪帧。
     音效：默认关闭，开关与音量在设置面板「外观」；由动画的真实阶段与 flow 驱动。 */
  const liquid = useLiquidThemeReveal({
    theme,
    onChange: setTheme,
    applyDomTheme: applyThemeToDocument,
    backing: { light: "#eef0f5", dark: "#12141a" },
    // 性能模式 / 系统减少动效 → 直接切（不铺全屏重绘层）
    instant: settings.perfMode || prefersReducedMotion(),
    audioEnabled: settings.themeSound,
    audioVolume: settings.themeSoundVolume,
  });
  const toggleTheme = useCallback(
    (e: React.MouseEvent<HTMLButtonElement>) => {
      liquid.toggle(e);
    },
    [liquid],
  );

  // [liquid-theme] 切视图/页面时中断液体（它属于"切换主题这一瞬间"，不该跨视图残留）
  useEffect(() => {
    liquid.cancel();
    // 只依赖 view/page：liquid.cancel 是稳定引用，故意不进依赖
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [view, page]);

  /* [lc-2578] 网盘库后台自动重扫。
     · 每 10 分钟问一次后端「有没有到期的盘」（cloud_library_auto_scan_tick 内部
       再判一次 6 小时窗口 —— 前端定时器只是触发器，窗口判定以库文件里的时间戳为准，
       所以窗口切后台被节流、或应用重启，都不会漏扫/重复扫）；
     · 用户登录态且不在登录页时才跑（游客态没有网盘凭据，跑也扫不动）；
     · 组件卸载清理定时器。 */
  useEffect(() => {
    if (guest || view === "login") return;
    let stopped = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const tick = async () => {
      if (stopped) return;
      try {
        await autoScanTick();
      } catch {
        /* 后台任务失败不打扰用户：health 页会显示「上次扫描」时间，用户可手动重扫 */
      }
      if (!stopped) timer = setTimeout(tick, 10 * 60 * 1000);
    };
    // 启动后延迟 60 秒再跑第一次，避免与首屏加载抢网络
    timer = setTimeout(tick, 60 * 1000);
    return () => {
      stopped = true;
      if (timer) clearTimeout(timer);
    };
  }, [guest, view]);

  /* [lc-2597] 网盘库内容变化时重拉首页。
     · 触发源：网盘页「选中项目刮削成库」成功后广播 `CLOUD_LIB_CHANGED`；
     · 为什么需要：网盘库现在并进 `get_media_libs`，刮削完不重拉就一直显示旧库列表；
     · 回到首页时也会重拉（见上面 view→home 的 effect），双保险。 */
  useEffect(() => {
    const reload = () => {
      void loadHome().catch(() => {
        /* 拉失败保留旧列表，不要把用户的库清空 */
      });
    };
    window.addEventListener(CLOUD_LIB_CHANGED, reload);
    return () => window.removeEventListener(CLOUD_LIB_CHANGED, reload);
  }, [loadHome]);

    // 首页数据落盘（30 分钟 TTL）：重启/会话恢复时零请求直出；含轮播海报与偏好镜像，重启首帧不闪旧图
  useEffect(() => {
    // [lc-1600] 游客数据不写快照（快照是登录态恢复路径在用；游客条目混进去会在
    // 下次带会话启动时被恢复出来）。guest 只作守卫、不进依赖：若因它触发一次
    // "旧游客数据"的写入，反而会污染快照。
    if (guest || !carousel.length) return;
    if (view !== "home" && view !== "detail") return;
    const t = setTimeout(() => {
      try {
        localStorage.setItem(
          "fntv-home-cache",
          JSON.stringify({
            v: 2,
            t: Date.now(),
            libs,
            continueList,
            carousel,
            carouselBds,
            carouselPosters,
            carouselLogos,
            // [lc-2390] 标签行数据一并快照：否则 30 分钟内重启会先退成「年份 · 剧集」，
            //   再等 TMDB 回来才补上题材/状态/集数（视觉上闪一下）。
            carouselMeta,
            homeArtPicks,
            sum,
            favTotal,
            libRows,
          }),
        );
      } catch {
        /* 配额满等忽略 */
      }
    }, 800);
    return () => clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [
    view,
    libs,
    continueList,
    carousel,
    carouselBds,
    carouselPosters,
    carouselLogos,
    carouselMeta,
    homeArtPicks,
    sum,
    favTotal,
    libRows,
  ]);

  // [lc-118] 首页轮播的「开始播放」= **直接拉起独立 mpv 窗口**（与详情页同一个入口）。
  const [playMsg, setPlayMsg] = useState("");
  /* [lc-2614] 网盘 / 媒体服务器的条目**不依赖飞牛会话**（数据在后端本地索引或 Emby 服务端，
     取流走 cloud_play / emby::play_item_titled），所以游客态也能播。
     原来的 `if (guest) 弹登录` 只对 `guest-tmdb-*` 这类发现页占位条目成立
     （它们没有可播源）。这里按 guid 前缀区分：占位条目才拦。 */
  const needsFnSession = (guid: string) =>
    !guid.startsWith("fncloud:") && !guid.startsWith("fnemby:");
  const play = useCallback((t: PlayTarget) => {
    // [lc-1600] 游客：播放依赖飞牛会话（guest-* 伪条目也没有可播源）→ 弹登录引导，不出"播放失败"
    if (guest && needsFnSession(t.guid)) {
      setGuestAsk(true);
      return;
    }
    setPlayMsg("");
    invoke("play_item", { guid: t.guid, fromStart: t.fromStart ?? false })
      .then(() => {
        setPlayMsg(`已在独立播放器窗口打开${t.title ? `：${t.title}` : ""}`);
        window.setTimeout(() => setPlayMsg(""), 4000);
      })
      .catch((e) => {
        setPlayMsg(`播放失败：${String(e)}`);
        window.setTimeout(() => setPlayMsg(""), 6000);
      });
  }, [guest]);

  const openItem = useCallback(
    (item: MediaItem) => {
      /* [lc-2614] 游客态只拦「没有可播源、详情也取不到」的占位条目（`guest-tmdb-*` 之类）。
         网盘库（`fncloud:`）与媒体服务器库（`fnemby:`）的详情由后端现场产出，
         与飞牛会话无关 —— 只接了 Emby 没登录飞牛的用户点卡片必须能进详情页
         （否则「登录了 emby 但点卡片就弹登录」）。 */
      if (guest && !item.guid?.startsWith("fncloud:") && !item.guid?.startsWith("fnemby:")) {
        setGuestAsk(true);
        return;
      }
      // [lc-1774] 集/季条目 → 按剧名（tv_title）全局搜索导航（用户方案：卡片本来就
      // 带剧名，搜出来的剧条目天然是剧级 guid + TV 类型，绕开 parent_guid 季/剧层级
      // 的一切坑）。命中取第一条剧集类结果；搜不到回落原条目打开。
      //
      // [lc-2614] 网盘/媒体服务器的条目**不能走这条全局搜索**：那张搜索表只含飞牛库，
      // 我们的条目必然搜不到，会 fallback 回原条目（看似没事），但多一次无效请求、
      // 且一旦飞牛库里真有一部同名剧，就会把用户带到**别的条目**上。
      // 它们的 guid 本身已是作品级，直接进详情。
      if (item.guid?.startsWith("fncloud:") || item.guid?.startsWith("fnemby:")) {
        setDetailItem(item);
        setDetailFrom(view === "lib" ? "lib" : "home");
        setView("detail");
        return;
      }
      const t = String((item as Record<string, unknown>).type ?? "");
      if (t === "Episode" || t === "Season") {
        const q = String(
          (item as Record<string, unknown>).tv_title ??
            (item as Record<string, unknown>).tvTitle ??
            item.title ??
            "",
        ).trim();
        if (q) {
          invoke<{ list?: MediaItem[] | null }>("search_items", { query: q })
            .then((r) => {
              const list = Array.isArray(r?.list) ? r.list : [];
              const hit =
                list.find((x) => {
                  const xt = String((x as Record<string, unknown>).type ?? "");
                  return xt === "TV" || xt === "TvSeries" || xt.includes("电视剧");
                }) ?? list[0];
              setDetailItem(hit ?? item);
            })
            .catch(() => setDetailItem(item))
            .finally(() => {
              setDetailFrom(view === "lib" ? "lib" : "home");
              setView("detail");
            });
          return;
        }
      }
      setDetailItem(item);
      setDetailFrom(view === "lib" ? "lib" : "home");
      setView("detail");
    },
    [view, guest],
  );

  // [lc-1444] 发现页条目 → 主详情页：合成 MediaItem。guid 用 `discover-<tmdbId>` 占位标识
  // （DetailView 借此进入「无飞牛条目」形态：跳过飞牛请求、选集区占位、
  //  TMDB 定位直接用条目自带的 tmdb_id，不用等飞牛详情的锚点）。
  const openDiscoverDetail = useCallback(
    (it: TmdbDiscoverItem, mediaType: "tv" | "movie") => {
      setDetailItem({
        guid: `discover-${it.tmdbId}`,
        title: it.title,
        overview: it.overview,
        release_date: it.date || (it.year ? `${it.year}-01-01` : ""),
        tmdb_id: it.tmdbId,
        type: mediaType === "movie" ? "Movie" : "TV",
      });
      setDetailFrom("discover");
      setView("detail");
    },
    [],
  );

  // [lc-1658] 详情页「关联」标签的 TMDB 推荐卡片 → 主详情页。合成与 openDiscoverDetail
  //   完全一致的 `discover-<tmdbId>` 占位条目（同一条链路），因此从发现页 / 关联卡片进入
  //   的详情页形态、返回目标（discover）都一致。
  const openTmdbRecommendation = useCallback(
    (tmdbId: number, title: string, year: string, mediaType: "tv" | "movie") => {
      setDetailItem({
        guid: `discover-${tmdbId}`,
        title,
        release_date: year ? `${year}-01-01` : "",
        tmdb_id: tmdbId,
        type: mediaType === "movie" ? "Movie" : "TV",
      });
      setDetailFrom("discover");
      setView("detail");
    },
    [],
  );

  // [lc-1444] 发现页右栏（新番表）条目 → 主详情页：条目自带 Bangumi subject id，
  //   guid 用 `discover-bgm-<id>` 占位标识；封面直接带（代理 URL）；TMDB 侧没有 id，走标题搜索兜底。
  const openDiscoverBgm = useCallback((it: BgmCalendarItem) => {
    setDetailItem({
      guid: `discover-bgm-${it.id}`,
      title: it.name_cn || it.name,
      release_date: it.air_date,
      poster: bgmImg(it.cover),
      bgm_id: it.id,
      type: "TV",
    });
    setDetailFrom("discover");
    setView("detail");
  }, []);

  // [lc-1563] 发现页右栏「已在库」条目 → 直接开库内条目（真 guid）：此前一律走 discover-*
  //   占位详情，在库条目也会落成「无源 → 在线资源面板」；已在库的番应进库内详情（可播放）。
  const openDiscoverLib = useCallback((item: MediaItem) => {
    setDetailItem(item);
    setDetailFrom("discover");
    setView("detail");
  }, []);

  const openFav = useCallback(() => {
    setLibFolder(null);
    setActiveLib({ guid: "_fav", title: "收藏", category: "" });
    setPage("home");
    setView("lib");
  }, []);

  const openCat = useCallback((cat: { key: string; types: string[] }) => {
    setLibFolder(null);
    setActiveLib({ guid: `_cat:${cat.types.join(",")}`, title: cat.key, category: "" });
    setPage("home");
    setView("lib");
  }, []);

  // [lc-1647] 首页横排点「未识别文件夹」→ 开库并直接钻到该层（不再落到无意义的详情页）
  const openLibFolder = useCallback((lib: Lib, folder: MediaItem) => {
    setLibFolder(folder);
    setActiveLib(lib);
    setPage("home");
    setView("lib");
  }, []);

  // [lc-1615] 观影记录页：侧栏快捷操作卡入口 → 全页视图（与库/详情同套 view-pane 转场）
  const openHistory = useCallback(() => {
    setView("history");
  }, []);

  // [lc-1615] 观影记录页点库内条目 → 详情（返回目标 = history；与 openItem 同一条详情链路）
  const openHistoryItem = useCallback((item: MediaItem) => {
    setDetailItem(item);
    setDetailFrom("history");
    setView("detail");
  }, []);

  // [lc-1725] 顶栏全局搜索选中结果 → 复用现有详情链路。
  //   返回目标沿用当前页（库/观影记录/发现）；已在详情页时不改，保持原返回目标。
  const openSearchItem = useCallback(
    (item: MediaItem) => {
      // [lc-2614] 网盘/媒体服务器条目的详情不依赖飞牛会话（同 openItem 的说明）
      const ownSrc =
        item.guid?.startsWith("fncloud:") || item.guid?.startsWith("fnemby:");
      if (guest && !ownSrc) {
        setGuestAsk(true);
        return;
      }
      setDetailItem(item);
      if (view === "lib") setDetailFrom("lib");
      else if (view === "history") setDetailFrom("history");
      else if (view === "discover") setDetailFrom("discover");
      else if (view !== "detail") setDetailFrom("home");
      setView("detail");
    },
    [guest, view],
  );

  // [lc-1700] 详情页演职人员 → 演员页（target 只带 source/id/name/profile）
  const openPerson = useCallback(
    (t: PersonTarget) => {
      if (view === "detail" && detailItem) {
        personOriginRef.current = {
          item: detailItem,
          from: detailFrom === "person" ? (personOriginRef.current?.from ?? "home") : detailFrom,
        };
      }
      setPersonTarget(t);
      setView("person");
    },
    [view, detailItem, detailFrom],
  );

  const closePerson = useCallback(() => {
    const origin = personOriginRef.current;
    if (origin?.item) {
      setDetailItem(origin.item);
      setDetailFrom(origin.from);
      setView("detail");
      return;
    }
    setView(detailItem ? "detail" : page);
  }, [detailItem, page]);

  // [lc-1700] 演员页点作品：
  //   · 库内已有作品（携带 libraryGuid / libraryItem）：直达库内真实可播详情页
  //   · 库内无的作品：走 discover-* 占位条目详情页（TMDB / Bangumi 资料与在线搜索）
  const openPersonWork = useCallback(
    (w: PersonWork) => {
      const libGuid = String(w.libraryGuid || w.libraryItem?.guid || "").trim();
      if (libGuid) {
        const ownSrc = libGuid.startsWith("fncloud:") || libGuid.startsWith("fnemby:");
        if (guest && !ownSrc) {
          setGuestAsk(true);
          return;
        }
        const baseItem: MediaItem = w.libraryItem
          ? {
              ...w.libraryItem,
              guid: libGuid,
              title: w.libraryItem.title || w.title,
              tmdb_id: w.libraryItem.tmdb_id ?? w.tmdbId,
              bgm_id: w.libraryItem.bgm_id ?? w.bgmId,
            }
          : {
              guid: libGuid,
              title: w.title,
              release_date: w.year ? `${String(w.year).slice(0, 4)}-01-01` : "",
              tmdb_id: w.tmdbId,
              bgm_id: w.bgmId,
              type: w.mediaType === "movie" ? "Movie" : "TV",
            };
        setDetailItem(baseItem);
        setDetailFrom("person");
        setView("detail");
        return;
      }
      if (w.tmdbId) {
        setDetailItem({
          guid: `discover-${w.tmdbId}`,
          title: w.title,
          release_date: w.year ? `${String(w.year).slice(0, 4)}-01-01` : "",
          tmdb_id: w.tmdbId,
          type: w.mediaType === "movie" ? "Movie" : "TV",
        });
        setDetailFrom("person");
        setView("detail");
        return;
      }
      if (w.bgmId) {
        setDetailItem({
          guid: `discover-bgm-${w.bgmId}`,
          title: w.title,
          release_date: w.year ? String(w.year) : "",
          poster: w.poster ? bgmImg(w.poster) : undefined,
          bgm_id: w.bgmId,
          type: "TV",
        });
        setDetailFrom("person");
        setView("detail");
      }
    },
    [guest],
  );

  useEffect(() => {
    // [lc-1600] 启动先看游客标记：是游客 → **跳过登录/会话检查**，直接进首页（游客取数链）。
    // 先切视图再拉数据：homeLoading 一置起即渲染骨架屏（不闪登录页、不空白）。
    if (localStorage.getItem("anibox-guest") === "1") {
      setGuest(true);
      setPage("home");
      setView("home");
      setBooting(false);
      // [lc-2637] 带 seq0：等待期间用户自己切页成功，就不再被启动落点拽回来
      const s0 = navSeqRef.current;
      void loadGuestHome().then(() => applyLaunchPage(s0));
      return;
    }
    invoke("check_session")
      .then(() => {
        // 30 分钟内的落盘快照直接恢复（重启零请求直出）；否则完整加载（骨架屏）
        let restored = false;
        try {
          const raw = localStorage.getItem("fntv-home-cache");
          const c = raw ? JSON.parse(raw) : null;
          if (
            c &&
            c.v === 2 &&
            typeof c.t === "number" &&
            Date.now() - c.t <= 30 * 60 * 1000 &&
            Array.isArray(c.carousel) &&
            c.carousel.length &&
            Array.isArray(c.libs)
          ) {
            setLibs(c.libs);
            setContinueList(Array.isArray(c.continueList) ? c.continueList : []);
            const hydrated = hydrateCarouselFromCache(c.carousel, {
              bds: c.carouselBds ?? {},
              posters: c.carouselPosters ?? {},
              logos: c.carouselLogos ?? {},
              meta: c.carouselMeta && typeof c.carouselMeta === "object" ? c.carouselMeta : {},
              artPicks: c.homeArtPicks && typeof c.homeArtPicks === "object" ? c.homeArtPicks : {},
            });
            setCarousel(hydrated.items);
            setCarouselBds(hydrated.bds);
            setCarouselPosters(hydrated.posters);
            setCarouselLogos(hydrated.logos);
            // [lc-2390] 标签行数据：老快照没有这个键 → 空表，退回飞牛口径（年份 + 评分）
            setCarouselMeta(hydrated.meta);
            setHomeArtPicks(hydrated.artPicks);
            setCarouselVisualReady(true);
            setSum(c.sum ?? {});
            setFavTotal(typeof c.favTotal === "number" ? c.favTotal : 0);
            // [lc-1660] 快照里的 favTotal 可能是旧的（甚至 0）：恢复后立刻回源刷新，
            // 否则 30 分钟内计数会一直锁在快照值上。
            void refreshFavTotal();
            const rows0 =
              Array.isArray(c.libRows) && c.libRows.length
                ? c.libRows
                : c.libs.map((l: Lib) => ({ lib: l, items: [], total: 0 }));
            setLibRows(rows0);
            // [lc-112] 快照直出后**仍要把各库第一页补齐**：快照里 items 常是空的
            // （写快照那一刻往往还没填完），空 items ⇒ 整排不渲染；而 restored=true
            // 意味着不会再走完整加载 —— 结果就是"首页只剩继续观看"，且 30 分钟内反复出现。
            rows0.forEach(
              (row: { lib: Lib; items: MediaItem[]; total?: number }, idx: number) => {
                if (row.items.length) return;
                fetchLibPage(row.lib.guid, null, 1)
                  .then((pg: { list: MediaItem[]; total: number }) => {
                    setLibRows((prev) => {
                      const next = [...prev];
                      if (next[idx])
                        next[idx] = { lib: next[idx].lib, items: pg.list, total: pg.total };
                      return next;
                    });
                  })
                  .catch((e) => reportErr(e, `加载媒体库「${row.lib.title}」失败`));
              });
            setPage("home");
            setView("home");
            restored = true;
          }
        } catch {
          /* 缓存损坏 → 走完整加载 */
        }
        if (!restored) {
          const s0 = navSeqRef.current;
          void loadHome().then(() => applyLaunchPage(s0));
        } else applyLaunchPage();
        setBooting(false);
      })
      .catch(() => {
        // [lc-1623] 飞牛会话失效 / 未登录：**不再无条件停在登录页** —— 那会把 BGM 侧（BGM 账号卡、
        //   发现页 BGM 面板、追番同步）一起挡在门外，正是用户感知的「飞牛退出 BGM 也没了」。
        //   曾配置过飞牛（config.server 非空）→ 进游客态：App 照常可用，发现页/BGM 面板直接可达；
        //   首页/媒体库这类飞牛依赖区仍按游客态处理（播放/详情引导登录），不误伤。
        //   [lc-1623→lc-2042] 游客态是**默认落点**（含全新安装：首屏直接海报轮播，
        //   登录入口在设置面板「账号 → 登录飞牛」）；登录页只在它「有事做」时才出：
        //   ① 配了「自动登录」（记住的密码 + auto_login）—— 让登录页照旧静默重登；
        //   ② [访问码] 配了访问码 —— 必须回登录页重输，否则没有重建入口；
        //   ③ [lc-autologin] 关了「自动登录」但磁盘上还留着上次的 token（auto_login=false 且 token 非空）
        //   —— 此时后端 check_session 会直接拒绝恢复会话，前端**必须停在登录页重新输账号密码**，
        //   不能落到游客态（否则用户想重登却回不到登录页）。这是「关自动登录后重启仍自动登录」的收口。
        //   [lc-1889] 网盘优先：已接入任一**网盘 / WebDAV** 时会话失效同样不挡门（游客态已覆盖）。
        invoke<Config>("get_config").catch(() => null)
          .then((c) => {
            const autoArmed = !!(c?.auto_login && c?.password && c?.username && c?.server);
            // [访问码] 配了访问码 → 会话/网关重建失败必须回登录页重输，
            // 否则没有重建入口，后续 API 会被门禁持续拦成门户 HTML。
            const needsAccessCode = !!c?.access_code;
            // [lc-autologin] 有残留 token 但没开自动登录 → 必须回登录页（不回游客态）。
            const staleToken = !c?.auto_login && !!c?.token;
            // [lc-2042] 登录页只在「有事做」时才出（见上方注释）；其余一律游客态进首页
            if (autoArmed || needsAccessCode || staleToken) {
              setView("login");
            } else {
              setGuest(true);
              try { localStorage.setItem("anibox-guest", "1"); } catch { /* ignore */ }
              setPage("home");
              setView("home");
              const s0 = navSeqRef.current;
              void loadGuestHome().then(() => applyLaunchPage(s0));
            }
          })
          .catch(() => setView("login"))
          .finally(() => setBooting(false));
      });
  }, [loadHome, loadGuestHome, applyLaunchPage, reportErr]);

  // [lc-123-rev6] 常驻视图的动画类：进入侧挂 anim-*、退场侧额外加 leaving（退场层 position:absolute 叠在上面，
  // pointer-events:none —— 动画中照样能点，不锁交互）。动画类只在这 ~260ms 里存在，结束即摘。
  const paneCls = (which: "home" | "discover") => {
    const active = view === which;
    const entering = paneAnim && active && paneAnim.leaving !== which;
    const leaving = paneAnim && !active && paneAnim.leaving === which;
    return (
      `view-pane${active ? " active" : ""}` +
      (paneAnim && (entering || leaving) ? ` anim-${paneAnim.dir}` : "") +
      (leaving ? " leaving" : "") +
      // [lc-1513] 从子页返回：目标主页补一次轻归位（class 添加即触发，不闪透明）
      (pageAnim && active && !paneAnim ? ` ${pageAnim}` : "")
    );
  };

  let body: ReactNode;
  if (booting) {
    body = null; // 会话检查期不出任何视图
  } else if (view === "login") {
    body = (
      <LoginPage
        // [lc-1993] 会话失效后的一次性提示；登录成功/转游客时清掉，避免下次回登录页还挂着
        notice={loginNotice}
        onDone={() => {
          setLoginNotice("");
          // 登录成功后按「启动页」落点（首页/发现页）
          // [lc-2637] 带 seq0：登录取数期间用户自己切页成功就不再被拽回启动页
          const s0 = navSeqRef.current;
          void loadHome().then(() => applyLaunchPage(s0));
        }}
        onGuest={enterGuest}
      />
    );
  } else {
    // 首页常驻挂载：切到库/详情只隐藏不卸载（图片零重请求、滚动位置保留）
    const homeReady = carousel.length > 0;
    /* [lc-2420] 把图片偏好严格按角色叠加到首页轮播的图上：
       · backdrop 偏好 → 横屏轮播大背景（绝不用竖版 poster 覆盖横屏背景）
       · poster 偏好   → 放映厅 2:3 悬浮海报立卡
       · logo 偏好     → 标题 Logo
       只读派生、不改默认图 state：取消偏好（恢复默认）后自动回落到 TMDB 首张图。 */
    const {
      bds: rawCarouselBdsWithPrefs,
      posters: carouselPostersWithPrefs,
      logos: carouselLogosWithPrefs,
    } = composeCarouselMedia(carousel, carouselBds, carouselPosters, carouselLogos, homeArtPicks);
    const carouselBdsWithPrefs: Record<string, string> = {};
    for (const [k, v] of Object.entries(rawCarouselBdsWithPrefs)) {
      carouselBdsWithPrefs[k] = syncTmdbBackdropQuality(v);
    }
    body = (
      <div className="main-row">
        {/* [lc-1427] 侧栏改为覆盖式浮层后的配套交互：展开时铺一层**透明遮罩**，
            点击它收起侧栏（覆盖式侧栏的标准行为）。它必须：
              · 在侧栏之下（z-index 44 < 侧栏 45）→ 不挡侧栏自己的点击；
              · 在顶栏之下（< 50）→ 汉堡键仍可点（否则点不开/关不上）；
              · 完全透明（不加暗化）—— 用户要的是"覆盖上层"而不是"模态弹窗"，
                加暗化会让首页变暗、显得像对话框。 */}
        {sidebarOpen && (
          <div
            className="sidebar-scrim"
            aria-hidden="true"
            onClick={() => {
              setSidebarOpen(false);
              localStorage.setItem("fntv-sidebar-open", "0");
            }}
          />
        )}
        <Sidebar
          rootRef={sidebarRef}
          // [lc-1615] history 页没有任何侧栏项应高亮（"_history" 不匹配首页/收藏/分类）
          activeGuid={
            view === "home"
              ? null
              : view === "history"
                ? "_history"
                : view === "javhub"
                  ? "_javhub"
                  : view === "cloud115"
                    ? "_cloud115"
                    : view === "resource"
                      ? "_resource"
                      : view === "gallery"
                        ? "_gallery"
                        : activeLib?.guid ?? null
          }
          collapsed={!sidebarOpen}
          // [lc-1623] 游客态（飞牛未登录/已退出）不显示飞牛用户名 —— 底栏如实显示「未登录」，
          //   与首页/媒体库那类飞牛依赖区的提示口径一致（不误伤）。
          username={guest ? "" : username}
          server={server}
          sum={sum}
          favTotal={favTotal}
          // [lc-1701] 未读工单数 → 侧栏「反馈」按钮红点角标
          feedbackUnread={fb.badge}
          // [lc-1653] 每个入口先收起侧栏，再执行原回调（导航/开面板）。
          onOpenFav={() => {
            closeSidebar();
            openFav();
          }}
          onOpenCat={(cat) => {
            closeSidebar();
            openCat(cat);
          }}
          onHome={() => {
            closeSidebar();
            goHome();
          }}
          onOpenSettings={() => {
            closeSidebar();
            setSettingsTab("general");
            setSettingsOpen(true);
          }}
          // 点击侧栏底部卡片 → 弹出赞助支持界面（爱发电入口 + 微信赞赏码）
          onOpenSponsor={() => {
            closeSidebar();
            setSponsorOpen(true);
          }}
          onOpenFeedback={() => {
            closeSidebar();
            setFeedbackOpen(true);
          }}
          onOpenHistory={() => {
            closeSidebar();
            openHistory();
          }}
          onOpenJavHub={() => {
            closeSidebar();
            setView("javhub");
          }}
          onOpenCloud115={() => {
            closeSidebar();
            setView("cloud115");
          }}
          onOpenResource={() => {
            closeSidebar();
            setView("resource");
          }}
          onOpenGallery={() => {
            closeSidebar();
            setView("gallery");
          }}
        />
        <div className="view-stack">
          {/* [lc-123-rev2] 「首页 | 发现」胶囊是**浮层**（.navbar = absolute，不占布局高度）：
              浮在内容区（.view-stack，侧栏右侧）顶部居中、盖在海报上；首页 hero 保持满幅紧贴标题栏。
              只在两个"主页"上出现：库/详情是带返回入口的子页，且详情页的分段栏（.dseg，sticky top 40px）
              正好在胶囊的落点上，浮上去会压住中间的 tab（见 App.css 注释）。 */}
          {(view === "home" || view === "discover") && (
            <div className="navbar">
              <NavCapsule page={page} onNav={onNav} />
            </div>
          )}
          <div
            className={paneCls("home")}
            aria-hidden={view !== "home" || undefined}
            onAnimationEnd={(e) => {
              if (e.target !== e.currentTarget) return;
              clearPaneAnim();
              clearPageAnim();
            }}
          >
            {homeReady ? (
              <HomeView
                libs={libs}
                continueList={continueList}
                carousel={carousel}
                carouselBds={carouselBdsWithPrefs}
                carouselPosters={carouselPostersWithPrefs}
                carouselLogos={carouselLogosWithPrefs}
                // [lc-2390] 标签行的 TMDB 补充数据（guid → 题材/状态/集数/评分）
                carouselMeta={carouselMeta}
                carouselVisualReady={carouselVisualReady}
                homeActive={view === "home"}
                carouselLogoOn={settings.carouselLogo}
                // [lc-2372] 首页轮播样式：misty（原有横滑，默认）/ spotlight（Polaris 放映厅）
                carouselStyle={settings.carouselStyle ?? "spotlight"}
                // 旧 HomeView 的 launchPage 只用于「继续观看」自动滚动，该选项已移除；
                // 启动落点改由 App 的 applyLaunchPage 直接切页，这里固定 home 以不改 HomeView。
                launchPage="home"
                libRows={libRows}
                hiddenLibs={hiddenLibs}
                onToggleHiddenLib={toggleHiddenLib}
                onOpenLib={(l) => {
                  setLibFolder(null);
                  setActiveLib(l);
                  setView("lib");
                }}
                onOpenFolder={openLibFolder}
                onPlay={play}
                onOpenItem={openItem}
                onHeroTone={onHeroTone}
                onHeroSrc={onHomeHeroSrc}
                onMatchMeta={posterMatchMeta}
                onUnscrapMeta={posterUnscrapMeta}
                onEditMeta={posterEditMeta}
                onRefreshMeta={posterRefreshMeta}
                onDeleteMedia={setDeleteTarget}
                onRemoveContinue={handleRemoveContinue}
              />
            ) : homeLoading ? (
              <HomeSkeleton />
            ) : null}
          </div>
          {/* [lc-123] 发现页：与首页同款「常驻挂载」——两栏的滚动位置/已取数据在切页后保留；
              首次拉取的闸门是 active={view === "discover"}（不进这一页就不发任何请求） */}
          <div
            className={paneCls("discover")}
            aria-hidden={view !== "discover" || undefined}
            onAnimationEnd={(e) => {
              if (e.target !== e.currentTarget) return;
              clearPaneAnim();
              clearPageAnim();
            }}
          >
            <DiscoverView
              active={view === "discover"}
              guest={guest}
              communityUnread={cUnread}
              onOpenDetail={openDiscoverDetail}
              onOpenBgm={openDiscoverBgm}
              onOpenLib={openDiscoverLib}
              onRequireLogin={() => setView("login")}
            />
          </div>
          {(view === "lib" || libMounted) && activeLib && (
            <div
              className={`view-pane active${libClosing || view !== "lib" ? " view-out pane-exit" : libEnterAnim ? " view-back" : ""}`}
              onAnimationEnd={(e) => {
                if (e.target !== e.currentTarget) return;
                setLibEnterAnim(false);
              }}
            >
              {/* [lc-1727] key = 库 + 起始文件夹：切库/换入口时强制重挂载，
                  把层级栈与分页游标（page/total）一起重置，避免上一库的「已加载 120 条」
                  被带到新库里（表现为新库只显示半截或从第 2 页接着取）。 */}
              <LibView
                key={`${activeLib.guid}:${libFolder?.guid ?? ""}`}
                lib={activeLib}
                initialFolder={libFolder}
                onBackHome={goHome}
                onOpenItem={openItem}
                onMatchMeta={posterMatchMeta}
                onUnscrapMeta={posterUnscrapMeta}
                onEditMeta={posterEditMeta}
                onRefreshMeta={posterRefreshMeta}
                onDeleteMedia={setDeleteTarget}
              />
            </div>
          )}
          {/* [lc-1615] 观影记录页：条件挂载 + view-in/view-out 转场（与库/详情页同套）。
              从详情返回时本 pane 重新挂载（view-in 随挂载触发），无需额外补动画。 */}
          {(view === "history" || historyMounted) && (
            <div className={`view-pane active${historyClosing || view !== "history" ? " view-out pane-exit" : " view-in"}`}>
              <WatchHistoryView onBack={goHome} onOpenItem={openHistoryItem} />
            </div>
          )}
          {/* [lc-1907] JavHub 页：番号刮削条目（与网盘接入同款条件挂载），返回走 goHome。商店版完整保留。 */}
          {ALLOW_JAVHUB && view === "javhub" && (
            <div className="view-pane active view-in">
              <JavHubPage onBack={goHome} />
            </div>
          )}
          {/* [lc-2364] Pixiv 图库页**已搁置隐藏**（同 Sidebar 的入口）。
              保留挂载代码：把下面的 `false &&` 去掉即可恢复。 */}
          {false && view === "gallery" && (
            <div className="view-pane active view-in">
              <GalleryPage onBack={goHome} />
            </div>
          )}
          {/* [lc-1810] 网盘页：与观影记录同款条件挂载（view-in 转场），返回走 goHome。
              [lc-2588] 换成文件管理器形态（对照用户给的参考截图）：左账号侧栏 +
              工具栏 + 行式列表（大小/日期两列）+ 网格切换 + 扫码登录弹窗。 */}
          {view === "cloud115" && (
            <div className="view-pane active view-in">
              <NetdiskPage onBack={goHome} />
            </div>
          )}
          {/* [lc-2629] 资源页：PanHub 全网资源搜索 + 资源站点导航（两 tab 一页）。商店版移除。 */}
          {ALLOW_THIRD_PARTY_SOURCES && view === "resource" && (
            <div className="view-pane active view-in">
              <ResourcePage onBack={goHome} />
            </div>
          )}
          {/* [lc-1513] 详情/库页：进入播 view-in；返回时（view 切走）先播 view-out
              再延迟卸载；返回目标（home/discover/lib）同时补一次 view-in 淡入，
              不会出现「返回后旧视图瞬间闪回、新视图硬切」。 */}
          {(view === "detail" || detailMounted) && detailItem && (
            <div className={`view-pane active${detailClosing || view !== "detail" ? " view-out pane-exit" : " view-in"}`}>
              {/* [lc-2597] 网盘条目**不再有专属详情页**：后端 `cloud_as_fn` 让
                  `fncloud:` guid 在 get_item_detail / get_seasons / get_episodes 上返回
                  飞牛同形状的数据，这里统一走 DetailView（original / polaris 两套版式
                  都在它里面），播放也走同一个 play_item。用户要求「点击详情页全部走
                  我们现有的两套详情页展示」，落到代码就是这一段——没有任何 if 分支。 */}
              {/* [lc-2597] 网盘条目和飞牛条目走完全同一条链路（见上）。 */}
              <DetailView
                key={detailItem.guid}
                base={detailItem}
                continueList={continueList}
                webrsOn={ALLOW_THIRD_PARTY_SOURCES && !!settings.webrsPanelEnabled}
                movieDetailStyle={settings.movieDetailStyle ?? "editorial"}
                /* [lc-2396] 详情页版式（剧集/电影共用）：original（原有，默认）| polaris（Polaris 全屏详情页） */
                detailStyle={settings.detailStyle ?? "polaris"}
                onAmbientSrc={onDetailAmbientSrc}
                onOpenTmdb={openTmdbRecommendation}
                onOpenPerson={openPerson}
                onBack={() => {
                  // 返回动画：目标 pane 补一次轻归位（class 添加即触发，animationend + 兜底定时器清理）
                  if (detailFrom === "lib") setLibEnterAnim(true);
                  // [lc-1615] history 不补 pageAnim：本 pane 重新挂载时自带 view-in。
                  // [lc-1700] person 同理（演员页 pane 重新挂载自带 view-in）。
                  else if (detailFrom !== "history" && detailFrom !== "person") triggerPageBack();
                  setView(
                    detailFrom === "discover"
                      ? "discover"
                      : detailFrom === "lib"
                        ? "lib"
                        : detailFrom === "history"
                          ? "history"
                          : detailFrom === "person"
                            ? "person"
                            : "home",
                  );
                }}
              />
            </div>
          )}
          {/* [lc-1700] 演员页：条件挂载 + 延迟卸载（与详情页同套 view-in/view-out 转场）。
              返回 → setView("detail")，detailItem 原样保留（从哪部作品进来就回哪部）。 */}
          {(view === "person" || personMounted) && personTarget && (
            <div
              className={`view-pane active${personClosing || view !== "person" ? " view-out pane-exit" : " view-in"}`}
            >
              <PersonPage target={personTarget} onBack={closePerson} onOpenWork={openPersonWork} />
            </div>
          )}
        </div>
      </div>
    );
  }

  return (
    <div className={`app-shell${appExiting ? " app-exit" : ""}`}>
      {/* [mesh-bg] 动态底色层：铺在外壳微光之上、所有内容之下（z-index 0）。
          开关关闭/性能模式返回 null，不创建 WebGL 上下文；窗口后台或被全屏不透明详情页遮挡时暂停渲染。 */}
      <MeshBackdrop
        enabled={!!settings.meshBgEnabled}
        preset={settings.meshBgPreset ?? MESH_DEFAULT_PRESET}
        customColors={settings.meshBgColors ?? [...MESH_DEFAULT_COLORS]}
        speed={settings.meshBgSpeed ?? 0.6}
        opacity={settings.meshBgOpacity ?? 35}
        theme={theme}
        disabled={settings.perfMode}
        paused={
          !winActive ||
          view === "person" ||
          (view === "detail" && (settings.detailStyle ?? "polaris") === "polaris")
        }
      />
      {/* [lc-118] 播放反馈浮标：轮播/首页没有 err 区域，播放失败必须有可见反馈 */}
      {playMsg && (
        <div
          style={{
            position: "fixed",
            left: "50%",
            bottom: 28,
            transform: "translateX(-50%)",
            padding: "10px 18px",
            borderRadius: 12,
            zIndex: 9999,
            background: "rgba(20,22,28,.92)",
            color: "#fff",
            fontSize: "var(--fs-ctl)",
            boxShadow: "0 8px 28px rgba(0,0,0,.45)",
            pointerEvents: "none",
          }}
        >
          {playMsg}
        </div>
      )}
      {/* [lc-094] 无边框窗口的缩放热区：tao 自带热区只有窗口外侧 SM_CXFRAME（175% 缩放 ≈ 7 物理像素
          ≈ 4 CSS px），那几像素又常被 WebView2 子窗吃掉 → 手感"不灵敏、有时拖不动"。
          这里在四边/四角铺透明拖拽条，由 WebView 收指针后调 startResizeDragging，热区稳定。 */}
      {(
        [
          ["North", "rsz rsz-n"],
          ["South", "rsz rsz-s"],
          ["West", "rsz rsz-w"],
          ["East", "rsz rsz-e"],
          ["NorthWest", "rsz rsz-nw"],
          ["SouthWest", "rsz rsz-sw"],
          ["SouthEast", "rsz rsz-se"],
        ] as const
      ).map(([dir, cls]) => (
        <div
          key={dir}
          className={cls}
          onPointerDown={(e) => {
            e.preventDefault();
            getCurrentWindow()
              .startResizeDragging(dir)
              .catch(() => {});
          }}
        />
      ))}
      {/* [liquid-theme] 液体揭示层由 useLiquidThemeReveal 直接挂到 body（不经 React），
          这里不再需要旧版 .theme-veil 的圆形遮罩节点。 */}
      <TitleBar
        title="AniBox"
        nav={view !== "login"}
        page={page}
        sidebarOpen={sidebarOpen}
        // [lc-1653] 汉堡键保持开/关切换语义；展开态不再持久化（不影响下次启动）。
        onToggleSidebar={() => setSidebarOpen((v) => !v)}
        // [lc-1640] 顶栏 ⟳：按当前视图强制刷新该页数据（见 onRefresh）。
        onRefresh={onRefresh}
        // spinning 汇总：home 用 homeLoading，其余页面用各视图 reportBusy 的聚合（pageRefreshing）。
        refreshing={homeLoading || pageRefreshing}
        // [lc-123-rev3] 顶栏现在**一律全透明**（无底色/描边/渐变），可读性靠 text-shadow；
        // overlay/ghost 两个"底色模式"修饰类随之取消（App.css 里的 .titlebar.overlay/.ghost 已删）。
        // [lc-123-rev4] 首页 hero 是满幅图 → chrome 色按**图上条带亮度采样**自适应；
        // 其余页（发现/库/详情）顶栏底下是应用底色 → "auto" 跟随主题（浅色主题深字 / 深色主题浅字）。
        chrome={view === "home" ? heroTone : view === "person" ? "dark" : "auto"}
        onToggleTheme={toggleTheme}
        // [lc-1661] 顶栏左上角「首页/发现」可点击：快速回首页（goHome 有内存数据就不重拉）。
        onHome={goHome}
        // [lc-1725] 顶栏全局搜索：选中结果进详情；登录页/游客态不渲染入口。
        onSearchOpenItem={openSearchItem}
        searchDisabled={view === "login" || guest}
      />
      {/* [lc-1993] 会话失效的内部报文永不上首页：即使其它路径把原始串塞进 err，
          这里也过滤掉，并交给统一处理链（下方兜底 effect）。 */}
      {err && !isAuthExpired(err) && view !== "login" && <div className="err global-err">{err}</div>}
      {settingsOpen && (
        <SettingsPanel
          onClose={() => setSettingsOpen(false)}
          initialTab={settingsTab}
          settings={settings}
          onSettings={(patch) => patchSettings(patch)}
          // [mesh-bg] 动态底色预览要按当前主题选色板
          theme={theme}
          // [lc-1623] 飞牛未登录（游客态）时设置面板给「登录飞牛」入口 —— 退出/失效后进的是
          //   游客态而非登录页，这里是回到飞牛登录的唯一常规入口（BGM 与它无关，不受影响）。
          loggedIn={!guest}
          onLogin={() => {
            setSettingsOpen(false);
            setView("login");
          }}
          onLogout={() => {
            // [lc-1437] 退出登录：清会话 + 清首页快照（那是上一个账号的数据，
            // 留着会让下一个账号先看到别人的片单）。
            // [lc-autologin] 退出 = 清干净所有鉴权痕迹，然后**回登录页**重新输账号密码：
            //   · 后端 logout 清 token / password / auto_login（见 lib.rs）；
            //   · 前端清鉴权相关 localStorage：首页快照、FN ID 预填、游客标记；
            //     （BGM 的 anibox.bgmac.* 与飞牛无关，不动）
            //   · 设置镜像里的 autoLogin 同步置 false，避免面板回显成「开」。
            //   此前「退出只进游客态、不清密码」会让重启时被静默重登绕过开关，正是本 bug 的一半。
            setSettingsOpen(false);
            invoke("logout").catch(() => {});
            void patchSettings({ autoLogin: false });
            for (const k of ["fntv-home-cache", "anibox-fnid", "anibox-guest"]) {
              try {
                localStorage.removeItem(k);
              } catch {
                /* ignore */
              }
            }
            clearCarouselVisualCache();
            setCarousel([]);
            setCarouselBds({});
            setCarouselPosters({});
            setCarouselLogos({});
            setCarouselMeta({});
            setHomeArtPicks({});
            setCarouselVisualReady(true);
            setLibRows([]);
            setLibs([]);
            setContinueList([]);
            setGuest(false);
            setPage("home");
            setView("login");
          }}
        />
      )}
      {/* [lc-1599] 反馈面板（工单制）：入口在侧栏快捷操作卡（反馈）。
          page = 当前视图名，随工单一起上报（日志环境块的 page=xxx 同源）。 */}
      {feedbackOpen && (
        <FeedbackPanel
          page={view}
          onClose={() => setFeedbackOpen(false)}
          items={fb.items}
          listErr={fb.listErr}
          refreshList={fb.refresh}
          unread={fb.unread}
          onTicketRead={fb.markTicketRead}
        />
      )}
      {/* [lc-1701] 工单更新提醒：复用侧栏 toast 样式，出现在窗口底部居中 */}
      {fb.toast && !feedbackOpen && (
        <div className="side-toast fb-toast" role="status">
          {fb.toast}
        </div>
      )}
      {/* [lc-1600] 游客「查看详情 / 播放」引导弹窗（portal 到 body，与详情页弹窗同一套） */}
      {guestAsk && (
        <GuestLoginPrompt
          onClose={() => setGuestAsk(false)}
          onGoLogin={() => {
            setGuestAsk(false);
            setView("login");
          }}
        />
      )}
      {/* [lc-1439] 关闭询问框：原生关闭按钮被 Rust 拦下后弹（三选一）。
          用 fixed 浮层而非复用设置面板 —— 它必须在任何页面状态下都能弹出来。
          [lc-1514] 玻璃化（半透明 + 动态模糊）+「记住我的选择」：勾上则把
          exit_mode 写进 settings，之后 Rust 的 CloseRequested 直接按记忆执行，不再问。 */}
      {closeAsk && (
        <div className="close-ask" onClick={() => setCloseAsk(false)}>
          <div className="close-ask-box" onClick={(e) => e.stopPropagation()}>
            <h3>关闭窗口</h3>
            <p>要退出程序，还是最小化到系统托盘继续在后台运行？</p>
            <label className="close-ask-remember">
              <input
                type="checkbox"
                checked={rememberClose}
                onChange={(e) => setRememberClose(e.target.checked)}
              />
              <span>记住我的选择，下次不再询问</span>
            </label>
            <div className="close-ask-acts">
              <button className="set-btn" onClick={() => setCloseAsk(false)}>
                取消
              </button>
              <button
                className="set-btn"
                onClick={() => {
                  setCloseAsk(false);
                  if (rememberClose) patchSettings({ exitMode: "tray" });
                  invoke("resolve_close", { action: "hide" }).catch(() => {});
                }}
              >
                最小化到托盘
              </button>
              <button
                className="set-btn danger"
                onClick={() => {
                  setCloseAsk(false);
                  if (rememberClose) patchSettings({ exitMode: "exit" });
                  // [lc-2059] 先播退场再真正退出
                  exitWithFade();
                }}
              >
                退出程序
              </button>
            </div>
          </div>
        </div>
      )}
      {/* [lc-1640] 刷新通道下发：discover/lib/history/detail 视图经 useRefresh 消费 tick 触发自身 force 刷新。 */}
      <RefreshContext.Provider value={refreshCtx}>{body}</RefreshContext.Provider>
      {/* [lc-1654] 海报卡「⋯ → 编辑元数据」弹层：挂在 App 根部，完成/关闭后刷新当前视图。 */}
      {posterMetaTarget && (
        <MetaEditModal
          target={posterMetaTarget}
          onClose={() => setPosterMetaTarget(null)}
          onDone={() => {
            setPosterMetaTarget(null);
            onRefresh();
          }}
        />
      )}
      {/* [lc-1720] 本地镜像手动获取元数据弹层（保存后刷新当前视图） */}
      {posterPickTarget && (
        <MetadataPickerModal
          target={posterPickTarget}
          onClose={() => setPosterPickTarget(null)}
          onDone={() => {
            setPosterPickTarget(null);
            onRefresh();
          }}
        />
      )}
      {/* 卡片「刷新元数据」模式选择弹窗（同时保留本地镜像手动补全入口） */}
      {refreshMetaItem && (
        <RefreshMetaModal
          item={refreshMetaItem}
          onClose={() => setRefreshMetaItem(null)}
          onDone={() => {
            setRefreshMetaItem(null);
            onRefresh();
          }}
          onOpenLocalPicker={posterOpenLocalPicker}
        />
      )}
      {/* 卡片「解除匹配影片」二次确认弹窗 */}
      {unscrapTarget && (
        <UnscrapConfirmModal
          item={unscrapTarget}
          onClose={() => setUnscrapTarget(null)}
          onDone={() => {
            setUnscrapTarget(null);
            onRefresh();
          }}
        />
      )}
      {/* 卡片「删除视频 / 删除」两步确认弹窗 */}
      {deleteTarget && (
        <DeleteMediaModal
          target={deleteTarget}
          onClose={() => setDeleteTarget(null)}
          onDeleted={(deletedGuid) => {
            setDeleteTarget(null);
            handleRemoveContinue(deletedGuid, deletedGuid);
            onRefresh();
          }}
        />
      )}
      {/* [lc-1728] 全局轻提示：本地覆盖已生效 / 回填飞牛失败等非阻塞提醒（portal 到 body） */}
      <AppToastHost />
      {/* [lc-1607] 首次启动的免责声明同意闸门：未同意过则弹（登录页/主界面都覆盖，portal 到 body）。
          「我已阅读并同意」→ 置位 localStorage 并关闭；「不同意并退出」→ 走仓库既有退出链路
          （resolve_close("exit") = app.exit(0)，退场清理必然执行）。 */}
      {disclaimerOpen && (
        <DisclaimerModal
          variant="first"
          onAgree={() => {
            try {
              localStorage.setItem(DISCLAIMER_ACK_KEY, "1");
            } catch {
              /* ignore */
            }
            setDisclaimerOpen(false);
          }}
          onExit={() => exitWithFade()}
          onClose={() => setDisclaimerOpen(false)}
        />
      )}
      {/* [lc-1710] 启动更新提示弹窗：商店纯净版禁用应用内自更新 */}
      {ALLOW_SELF_UPDATE && updatePrompt && (
        <UpdatePrompt
          info={updatePrompt.info}
          initialDownloaded={updatePrompt.downloaded ?? null}
          onDefer={() => {
            if (settings.updateRemindOff === true) return;
            updateManager.deferAndBackgroundDownload(updatePrompt.info);
          }}
          onOpenSponsor={() => setSponsorOpen(true)}
          onClose={() => setUpdatePrompt(null)}
        />
      )}
      {/* [lc-2064] 版本更新说明：每个版本只弹一次（不依赖联网，热补丁/安装包都覆盖）。
          挂在最末 = 层级高于其它浮层；自身 portal 到 body。 */}
      <ChangelogPrompt />
      {/* 赞助支持弹窗（爱发电入口 + 微信赞赏码；portal 到 body） */}
      {sponsorOpen && <SponsorModal onClose={() => setSponsorOpen(false)} />}
      {/* 软件内一体播放起播过渡幕（仅进入播放期间显示，mpv 就绪接管后由后端撤幕） */}
      <IntegratedCurtain
        phase={integratedCurtain.phase}
        title={integratedCurtain.title}
        onCancel={cancelIntegratedEnter}
        onReturnComplete={finishIntegratedReturn}
      />
    </div>
  );
}

/* ────────────────────────── [lc-1600] 游客登录引导弹窗 ──────────────────────────
   游客态点「查看详情 / 开始播放」时弹出。外壳复用仓库弹层（.ddet-mask 遮罩 + .ddet 卡片，
   同 SettingsPanel / 详情页简介弹窗的用法），portal 到 body —— 不被 .app-shell 的
   圆角/溢出与视图转场动画上下文裁剪。Esc / 点遮罩关闭。 */
function GuestLoginPrompt({ onClose, onGoLogin }: { onClose: () => void; onGoLogin: () => void }) {
  // [lc-1603] 关闭动画：先挂 `.gst-mask-closing` 让遮罩淡出 + 卡片缩下沉，动画走完再真卸载
  // （照 SeasonArchive 的既有模式；条件挂载本身没有退场动画，必须延迟卸载）
  const [closing, setClosing] = useState(false);
  const requestClose = () => {
    if (closing) return;
    setClosing(true);
    window.setTimeout(onClose, DUR.tap); // 与 .gst-mask-closing 的动画时长对齐
  };
  // [lc-1603]「去登录」也先播退场动画再走
  const goLogin = () => {
    if (closing) return;
    setClosing(true);
    window.setTimeout(onGoLogin, DUR.tap);
  };
  useEffect(() => {
    const h = (e: KeyboardEvent) => {
      if (e.key === "Escape") requestClose();
    };
    window.addEventListener("keydown", h);
    return () => window.removeEventListener("keydown", h);
    // requestClose 每次渲染都是新函数，但只读 closing —— 依赖里放 closing 语义等价
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [closing]);
  return createPortal(
    <div className={`ddet-mask${closing ? " gst-mask-closing" : ""}`} onClick={requestClose}>
      <div className="ddet gst-modal" onClick={(e) => e.stopPropagation()}>
        <div className="gst-badge">
          <IcoLock size={24} strokeWidth={2} />
        </div>
        <h3 className="gst-hd">登录后即可查看详情、播放与管理媒体库</h3>
        <p className="gst-sub">在设置里填入飞牛服务器地址与账号即可登录</p>
        <div className="gst-acts">
          <button className="gst-btn ghost" onClick={requestClose}>
            再看看
          </button>
          <button className="gst-btn primary" onClick={goLogin}>
            去登录
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}

export default App;

// [lc-2001] 播放器回到 lc-1907 独立 mpv 窗口形态：只有主窗一个根，覆盖层窗口退役。
export function Root() {
  return <App />;
}
