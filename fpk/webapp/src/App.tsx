// App.tsx —— fpk 网页端应用壳（1.5.4 UI 对齐桌面端：TitleBar + Sidebar + view-stack + NavCapsule 浮层）。
//
// 与桌面 App.tsx（2085 行集中 state）的差异（计划书阶段 2：集中 state 按页面域重组）：
//   · 壳只保留「跨页共享」的全局态：视图路由 / 主题 / 设置镜像 / 媒体库列表 / 分类计数 / 错误提示；
//   · 页面数据下放到各页面容器（src/pages/*）；
//   · 登录复用 fpk 代理现有机制（Cookie 落 IP + 访问密码门禁，§4.3）；
//   · 桌面壳专属（窗口控制键/拖拽热区）经 platform/window shim 自动 no-op。
import { useCommunityUnread } from "./hooks/useCommunityUnread";
import { useFeedbackUnread } from "./hooks/useFeedbackUnread";
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { invoke } from "./platform";
import { getLiveVersion } from "./platform/api-app";
import { setHdStills4kEnabled } from "./lib/images";
import { listen } from "./platform/events";
import { TitleBar } from "./components/shell/TitleBar";
import { NavCapsule } from "./components/shell/NavCapsule";
import { LoginGate, type GatewayIdentity } from "./components/shell/LoginGate";
import { Sidebar } from "./components/sidebar/Sidebar";
import { SponsorModal } from "./components/sponsor/SponsorModal";
import { DetailView } from "./components/detail/DetailView";
import { DiscoverView } from "./components/discover/DiscoverView";
import type { WebDirectPlaySession } from "./components/discover/hongguo/types";
import { WatchHistoryView } from "./components/history/WatchHistoryView";
import { PersonPage } from "./components/person/PersonPage";
import { DisclaimerModal } from "./components/disclaimer/DisclaimerModal";
import { WebUpdateModal } from "./components/update/WebUpdateModal";
import { FeedbackPanel } from "./components/feedback/FeedbackPanel";
import {
  checkWebUpdate,
  isWebVersionIgnored,
  type WebUpdateResult,
} from "./lib/webUpdate";
import {
  readAckedDisclaimerVersion,
  shouldShowDisclaimerForVersion,
  writeAckedDisclaimerVersion,
} from "./components/disclaimer/disclaimerAck";
import { PlayerPage } from "./player/PlayerPage";
import { HomePage } from "./pages/HomePage";
import { LibraryPage } from "./pages/LibraryPage";
import { LibView } from "./components/library/LibView";
import { SearchPage } from "./pages/SearchPage";
import { SettingsPage, type SettingsTabKey } from "./pages/SettingsPage";
import { SmartSkipPage } from "./pages/SmartSkipPage";
import { FavPage } from "./pages/BrowsePage";
import { AppToastHost } from "./components/common/AppToastHost";
import { MetaEditModal, type MetaTarget } from "./components/detail/MetaEditModal";
import { DeleteMediaModal, type DeleteMediaTarget } from "./components/common/DeleteMediaModal";
import { RefreshMetaModal, UnscrapConfirmModal } from "./components/common/CardActionModals";
import { detectIsAnime } from "./components/detail/bgmMeta";
import { showAppToast } from "./lib/metaApply";
import { useDelayedUnmount } from "./hooks/useDelayedUnmount";
import { RefreshContext, type RefreshBusyReporter } from "./hooks/useRefresh";
import { classifyError, isAuthExpired, userFacingError } from "./lib/errors";
import { computeUiAlpha } from "./lib/uiOpacity";
import { applyThemeToDocument, readStoredTheme, THEME_STORAGE_KEY } from "./lib/theme";
import { applyAmbientTintToDocument, sampleAmbientRgb } from "./lib/ambientTint";
import { bgmImg } from "./lib/images";
import { syncServerInstallId } from "./lib/installReset";
import { DEFAULT_SETTINGS } from "./lib/settings";
import type {
  AppSettings,
  BgmCalendarItem,
  Lib,
  MediaItem,
  PersonTarget,
  PlayTarget,
  TmdbDiscoverItem,
} from "./types";
import "./styles/index.css";

// [lc-1615 同构] 网页端视图路由：+ player（网页播放器）+ fav/cat（侧栏收藏/分类浏览）
export type WebView =
  | "home" | "discover" | "lib" | "detail" | "history" | "person" | "player" | "settings" | "search"
  | "fav" | "cat" | "smart-skip";

export type DetailFrom = "lib" | "discover" | "home" | "history" | "person" | "fav" | "cat";

/* [lc-2569] uiScale 迁移：这一项是后加的，老缓存/服务端 config 里可能没有或为 1。
   没有「用户显式选过」的标记时，缺失或 1 一律升到默认 1.2（桌面尺寸在浏览器全屏下偏小
   是普遍情况）；用户真在设置里改过就打标记，之后不再迁移。 */
const UI_SCALE_PICKED_KEY = "fntv-ui-scale-picked";
function migrateUiScale(s: Partial<AppSettings>): Partial<AppSettings> {
  let picked = false;
  try {
    picked = localStorage.getItem(UI_SCALE_PICKED_KEY) === "1";
  } catch {
    /* ignore */
  }
  if (!picked && (s.uiScale === undefined || Number(s.uiScale) === 1)) {
    return { ...s, uiScale: DEFAULT_SETTINGS.uiScale };
  }
  return s;
}


export function WebApp() {
  const [view, setView] = useState<WebView>("home");
  const [page, setPage] = useState<"home" | "discover">("home");
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [settingsInitialTab, setSettingsInitialTab] = useState<SettingsTabKey | undefined>(undefined);
  const [libs, setLibs] = useState<Lib[]>([]);
  const [selectedLib, setSelectedLib] = useState<Lib | null>(null);
  const [libFolder, setLibFolder] = useState<MediaItem | null>(null);
  const [detailItem, setDetailItem] = useState<MediaItem | null>(null);
  const [detailFrom, setDetailFrom] = useState<DetailFrom>("home");
  const [personTarget, setPersonTarget] = useState<PersonTarget | null>(null);
  const [playTarget, setPlayTarget] = useState<PlayTarget | null>(null);
  const [livePlay, setLivePlay] = useState<{ title: string; url: string } | null>(null); // [lc-2540] IPTV 直播（platform iptv_play 改派）
  const [duanjuPlay, setDuanjuPlay] = useState<WebDirectPlaySession | null>(null);
  const [webUpdateInfo, setWebUpdateInfo] = useState<WebUpdateResult | null>(null);
  const webUpdateCheckedRef = useRef(false);
  const [err, setErr] = useState("");
  const [booting, setBooting] = useState(true);
  const bootMsg = "加载中…";
  const cUnread = useCommunityUnread(); // [lc-2535] 社区通知未读角标（未登录社区时 hook 内部自会回落 0）
  const [feedbackOpen, setFeedbackOpen] = useState(false);
  const [sponsorOpen, setSponsorOpen] = useState(false);
  const fbUnread = useFeedbackUnread(feedbackOpen);
  useEffect(() => {
    if (fbUnread.toast) showAppToast(fbUnread.toast);
  }, [fbUnread.toast]);
  const [sessionOk, setSessionOk] = useState(false);
  const [needLogin, setNeedLogin] = useState(false);
  const [gatewayUser, setGatewayUser] = useState<GatewayIdentity | null>(null);
  const [loginErr, setLoginErr] = useState("");
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const closeSidebar = () => setSidebarOpen(false);
  // 侧栏数据（桌面同款：分类计数 / 收藏总数 / 用户行 / 服务器行）
  const [username, setUsername] = useState("");
  const [server, setServer] = useState("");
  const [sum, setSum] = useState<Record<string, number>>({});
  const [favTotal, setFavTotal] = useState<number | null>(null);
  const [catTarget, setCatTarget] = useState<{ key: string; types: string[] } | null>(null);

  // 主题：作用域写在 <html data-theme>（[liquid-theme] 语义与桌面一致）
  const [theme, setTheme] = useState<"light" | "dark">(readStoredTheme);
  useEffect(() => {
    applyThemeToDocument(theme);
    try {
      localStorage.setItem(THEME_STORAGE_KEY, theme);
    } catch {
      /* ignore */
    }
  }, [theme]);
  useLayoutEffect(() => {
    const { surface, sidebar } = computeUiAlpha();
    const root = document.documentElement;
    root.style.setProperty("--ui-surface-alpha", `${surface}%`);
    root.style.setProperty("--ui-sidebar-alpha", `${sidebar}%`);
  }, []);


  const [settings, setSettings] = useState<AppSettings>(() => {
    let cached: Partial<AppSettings> = {};
    try {
      const raw = localStorage.getItem("fntv-settings");
      if (raw) cached = JSON.parse(raw) as Partial<AppSettings>;
    } catch {
      /* ignore */
    }
    /* [lc-2569] 一次性迁移：uiScale 这项是后加的，早期缓存里没有（或被我测试时写成 1）。
       没有「用户显式选过」的标记可依，所以按值判断 —— 缺失或 1 一律升到默认 1.2
       （桌面尺寸在浏览器全屏下偏小是普遍情况）；用户真选了 100% 也能在设置里改回，
       改回后 persisted 值仍是 1，下次启动会被再升一次，故用独立标记键记住用户的显式选择。 */
    return { ...DEFAULT_SETTINGS, ...migrateUiScale(cached) };
  });
  // [ambient-tint] 动态海报环境光：对齐桌面 App.tsx:499-522（影院版式且非性能模式时生效）
  const [homeHeroSrc, setHomeHeroSrc] = useState<string | null>(null);
  const [detailHeroSrc, setDetailHeroSrc] = useState<string | null>(null);
  const onHomeHeroSrc = useCallback((src: string | null) => setHomeHeroSrc(src), []);
  const onDetailAmbientSrc = useCallback((src: string | null) => setDetailHeroSrc(src), []);
  useEffect(() => {
    setHdStills4kEnabled(!!settings.hdStills4k);
  }, [settings.hdStills4k]);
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
  useEffect(() => {
    if (!sessionOk) return;
    invoke<AppSettings>("get_settings")
      .then((s) => {
        if (!s) return;
        const next = migrateUiScale({
          ...s,
          launchPage: s.launchPage === "discover" ? "discover" : "home",
        }) as AppSettings;
        setSettings((prev) => ({ ...prev, ...next }));
        try {
          localStorage.setItem("fntv-settings", JSON.stringify(next));
        } catch {
          /* ignore */
        }
        /* [lc-2569] 迁移结果回写服务端：否则下次拉 get_settings 又是旧值 1，
           迁移每轮都白做（服务端 config 是权威源，本地只是镜像）。 */
        if (next.uiScale !== s.uiScale) {
          invoke("set_settings", { arg: { uiScale: next.uiScale } }).catch(() => {});
        }
      })
      .catch(() => {});
  }, [sessionOk]);
  /* [lc-2569] 网页端整体界面缩放：播放页与手机/窄屏视口（≤768px）恢复 1:1 原生视口，
     保证全屏/弹幕/字幕坐标零漂移，且避免手机端 390px 屏幕被桌面 1.2x 缩放挤爆。 */
  const uiScale = settings.uiScale;
  const inPlayer = view === "player" && !!(playTarget || livePlay || duanjuPlay);
  const [isCompactViewport, setIsCompactViewport] = useState<boolean>(() =>
    typeof window !== "undefined" ? window.innerWidth <= 768 : false,
  );
  useEffect(() => {
    const syncViewport = () => setIsCompactViewport(window.innerWidth <= 768);
    syncViewport();
    const mq = window.matchMedia?.("(max-width: 768px)");
    window.addEventListener("resize", syncViewport);
    mq?.addEventListener?.("change", syncViewport);
    return () => {
      window.removeEventListener("resize", syncViewport);
      mq?.removeEventListener?.("change", syncViewport);
    };
  }, []);
  useLayoutEffect(() => {
    const root = document.documentElement;
    const z = inPlayer || isCompactViewport ? 1 : Number(uiScale);
    if (Number.isFinite(z) && z > 1 && z <= 1.5) {
      root.style.zoom = String(z);
      root.style.setProperty("--ui-zoom", String(z));
    } else {
      root.style.removeProperty("zoom");
      root.style.setProperty("--ui-zoom", "1");
    }
  }, [uiScale, inPlayer, isCompactViewport]);
  const patchSettings = useCallback(async (patch: Partial<AppSettings>) => {
    // [lc-2569] 用户显式选过缩放：记下来，之后不再被默认值迁移覆盖
    if (patch.uiScale !== undefined) {
      try {
        localStorage.setItem("fntv-ui-scale-picked", "1");
      } catch {
        /* ignore */
      }
    }
    setSettings((prev) => ({ ...prev, ...patch }));
    try {
      const saved = await invoke<AppSettings>("set_settings", { arg: patch });
      setSettings((prev) => ({ ...prev, ...saved }));
      try {
        localStorage.setItem("fntv-settings", JSON.stringify(saved));
      } catch {
        /* ignore */
      }
    } catch {
      invoke<AppSettings>("get_settings")
        .then((s) => s && setSettings((prev) => ({ ...prev, ...s })))
        .catch(() => {});
    }
  }, []);

  // 免责声明：绝不在未完成飞牛授权前弹出；仅在 sessionOk 就绪后按「首次安装 / 版本更新」判定
  const [disclaimerOpen, setDisclaimerOpen] = useState(false);
  const disclaimerVerRef = useRef("");

  const disclaimerScopeKey = gatewayUser?.uid || username || "default";

  useEffect(() => {
    if (!sessionOk) {
      setDisclaimerOpen(false);
      return;
    }
    let alive = true;
    void getLiveVersion().then((ver) => {
      if (!alive || !ver) return;
      const acked = readAckedDisclaimerVersion(disclaimerScopeKey);
      if (shouldShowDisclaimerForVersion(ver, acked)) {
        disclaimerVerRef.current = ver;
        setDisclaimerOpen(true);
      } else {
        setDisclaimerOpen(false);
      }
    });
    return () => {
      alive = false;
    };
  }, [sessionOk, disclaimerScopeKey]);

  const handleDisclaimerAgree = useCallback(() => {
    if (disclaimerVerRef.current) {
      writeAckedDisclaimerVersion(disclaimerVerRef.current, disclaimerScopeKey);
    }
    setDisclaimerOpen(false);
  }, [disclaimerScopeKey]);

  const handleDisclaimerExit = useCallback(() => {
    setDisclaimerOpen(false);
    try {
      window.close();
    } catch {
      /* ignore */
    }
    location.replace("/");
  }, []);

  /* ── 会话探测（自动复用有效 Cookie 或服务端已保存凭据；无有效会话时展示直登表单）── */
  const probeInFlightRef = useRef<Promise<boolean> | null>(null);
  const probeSession = useCallback(async () => {
    if (probeInFlightRef.current) return probeInFlightRef.current;
    const run = (async () => {
    try {
      const v = await invoke<any>("probe_session");
      const gw: GatewayIdentity | null = v?.gateway && typeof v.gateway === "object" ? v.gateway : null;
      if (gw) {
        setGatewayUser(gw);
        if (gw.username) setUsername((prev) => prev || String(gw.username));
      }
      const data = v?.data ?? (v && !("mediaAuthed" in v) ? v : null);
      const mediaAuthed =
        typeof v?.mediaAuthed === "boolean"
          ? v.mediaAuthed
          : !!(data && (data.username || data.guid || data.user));

      // 服务端 installId 变更（卸载选删除数据后重装）：精准清空本应用浏览器 localStorage 残留并重置内存态
      if (syncServerInstallId(v?.installId, mediaAuthed)) {
        setSettings({ ...DEFAULT_SETTINGS });
        setTheme("light");
      }

      if (mediaAuthed) {
        setSessionOk(true);
        setUsername(String(data?.username ?? gw?.username ?? ""));
        setNeedLogin(false);
        setLoginErr("");
        setBooting(false);
        return true;
      }

      setSessionOk(false);
      setLibs([]);
      setNeedLogin(true);
      setBooting(false);
      return false;
    } catch (ex) {
      const raw = ex instanceof Error ? ex.message : String(ex ?? "");
      const isNetErr = !raw || /failed to fetch|networkerror|load failed|network request failed/i.test(raw);
      const msg = isNetErr ? "无法连接 AniBox 服务，请检查网络或应用运行状态" : raw;
      setErr(msg);
      setLoginErr(msg);
      showAppToast(isNetErr ? "无法连接 AniBox 服务" : msg);
      setSessionOk(false);
      setNeedLogin(true);
      setBooting(false);
      return false;
    }
    })();
    probeInFlightRef.current = run;
    try {
      return await run;
    } finally {
      probeInFlightRef.current = null;
    }
  }, []);
  useEffect(() => {
    const sp = new URLSearchParams(location.search);
    const errParam = sp.get("oauth_err");
    if (errParam) {
      setLoginErr(errParam);
      try {
        history.replaceState(null, "", location.pathname);
      } catch {
        /* ignore */
      }
    }
    void probeSession();
  }, [probeSession]);

  const handleLogout = useCallback(async () => {
    try {
      await invoke("webapp_logout");
    } catch {
      /* ignore */
    }
    setSessionOk(false);
    setLibs([]);
    setLoginErr("");
    setNeedLogin(true);
  }, []);

  const reportErr = useCallback((raw: unknown, context?: string) => {
    const kind = classifyError(raw);
    if (kind === "auth-expired") {
      setErr("");
      void probeSession().then((ok) => {
        if (!ok) setNeedLogin(true);
      });
      return;
    }
    const msg = userFacingError(raw);
    setErr(context ? `${context}：${msg}` : msg);
    showAppToast(context ? `${context}：${msg}` : msg);
  }, [probeSession]);

  const loadLibs = useCallback(async (): Promise<Lib[]> => {
    const data = await invoke<any>("get_media_libs");
    const arr = Array.isArray(data) ? data : (data?.data ?? []);
    const list = Array.isArray(arr) ? arr : [];
    setLibs(list);
    return list;
  }, []);

  // 侧栏计数（桌面同款）：分类 sum + 收藏总数 + 服务器行
  useEffect(() => {
    if (!sessionOk) return;
    loadLibs().catch((e) => reportErr(e, "加载媒体库失败"));
    invoke<Record<string, number>>("get_media_sum")
      .then((v) => {
        const d = v?.data ?? v;
        setSum(d && typeof d === "object" ? d : {});
      })
      .catch(() => {});
    invoke<any>("get_favorites_list", { page: 1 })
      .then((v) => {
        const d = v?.data ?? v;
        setFavTotal(typeof d?.total === "number" ? d.total : 0);
      })
      .catch(() => {});
    fetch("/app/anibox/api/status", { credentials: "include" })
      .then((r) => r.json())
      .then((j) => {
        const up = String(j?.upstream ?? "");
        if (up) setServer(up.replace(/^https?:\/\//, "").replace(/\/$/, ""));
      })
      .catch(() => {});
  }, [sessionOk, loadLibs, reportErr]);

  // Web 端启动静默检查更新（CNB 独立清单优先 → 官网 → GitHub 兜底，6 小时本地缓存）
  useEffect(() => {
    if (!sessionOk || webUpdateCheckedRef.current) return;
    webUpdateCheckedRef.current = true;
    let alive = true;
    const timer = window.setTimeout(() => {
      void getLiveVersion()
        .then((ver) => checkWebUpdate(false, ver))
        .then((res) => {
          if (!alive) return;
          if (res.hasUpdate && res.downloadUrl && !isWebVersionIgnored(res.latestVersion)) {
            setWebUpdateInfo(res);
          }
        })
        .catch(() => {});
    }, 2500);
    return () => {
      alive = false;
      window.clearTimeout(timer);
    };
  }, [sessionOk]);

  const refreshFavTotal = useCallback(() => {
    invoke<any>("get_favorites_list", { page: 1 })
      .then((v) => {
        const d = v?.data ?? v;
        setFavTotal(typeof d?.total === "number" ? d.total : 0);
      })
      .catch(() => {});
  }, []);
  useEffect(() => {
    const onFav = () => refreshFavTotal();
    window.addEventListener("anibox-favorites-changed", onFav);
    return () => window.removeEventListener("anibox-favorites-changed", onFav);
  }, [refreshFavTotal]);

  /* ── 视图导航 ── */
  const openLib = useCallback((lib: Lib) => {
    setSelectedLib(lib);
    setLibFolder(null);
    setPage("home");
    setView("lib");
    location.hash = `#lib/${lib.guid}`;
  }, []);
  const openLibFolder = useCallback((lib: Lib, folder: MediaItem) => {
    setSelectedLib(lib);
    setLibFolder(folder);
    setPage("home");
    setView("lib");
    location.hash = `#lib/${lib.guid}`;
  }, []);
  const openItem = useCallback(
    (item: MediaItem | any, from?: DetailFrom) => {
      // 个人视频/未识别文件夹（Directory / Folder）绝不误进 DetailView：统一转入 LibView 逐层钻取
      const t = String(item?.type ?? "").trim().toLowerCase();
      if (t === "directory" || t === "folder") {
        const parentGuid = String(item?.parent_guid ?? item?.parentGuid ?? "").trim();
        const matchedLib =
          libs.find((l) => l.guid === parentGuid) ??
          selectedLib ??
          ({
            guid: parentGuid || String(item?.guid ?? ""),
            title: String(item?.title ?? "个人视频"),
            category: "Others",
          } as Lib);
        openLibFolder(matchedLib, item as MediaItem);
        return;
      }
      setDetailItem(item);
      setDetailFrom(from ?? (page === "discover" ? "discover" : "home"));
      setView("detail");
    },
    [page, libs, selectedLib, openLibFolder],
  );
  // 与桌面端对齐：发现页 TMDB 卡片合成 discover-<tmdbId> 占位 MediaItem，避免 DetailView 误请求飞牛 get_item_detail
  const openDiscoverDetail = useCallback(
    (it: TmdbDiscoverItem, mediaType: "tv" | "movie") => {
      openItem(
        {
          guid: `discover-${it.tmdbId}`,
          title: it.title,
          overview: it.overview,
          release_date: it.date || (it.year ? `${it.year}-01-01` : ""),
          tmdb_id: it.tmdbId,
          type: mediaType === "movie" ? "Movie" : "TV",
        } as MediaItem,
        "discover",
      );
    },
    [openItem],
  );
  // 发现页 Bangumi 新番卡片合成 discover-bgm-<id> 占位 MediaItem
  const openDiscoverBgm = useCallback(
    (it: BgmCalendarItem) => {
      openItem(
        {
          guid: `discover-bgm-${it.id}`,
          title: it.name_cn || it.name,
          release_date: it.air_date,
          poster: bgmImg(it.cover),
          bgm_id: it.id,
          type: "TV",
        } as MediaItem,
        "discover",
      );
    },
    [openItem],
  );
  // 发现页已在库条目直接使用真实 guid 进入库内详情
  const openDiscoverLib = useCallback(
    (item: MediaItem) => {
      openItem(item, "discover");
    },
    [openItem],
  );
  // 详情页「关联」TMDB 推荐卡片同样使用 discover-<tmdbId> 占位条目
  const openTmdbRecommendation = useCallback(
    (tmdbId: number, title: string, year: string, mediaType: "tv" | "movie") => {
      openItem(
        {
          guid: `discover-${tmdbId}`,
          title,
          release_date: year ? `${year}-01-01` : "",
          tmdb_id: tmdbId,
          type: mediaType === "movie" ? "Movie" : "TV",
        } as MediaItem,
        detailFrom,
      );
    },
    [openItem, detailFrom],
  );
  const openCat = useCallback((cat: { key: string; types: string[] }) => {
    setCatTarget(cat);
    setView("cat");
  }, []);
  const openFav = useCallback(() => setView("fav"), []);
  const personOriginRef = useRef<{ item: MediaItem | null; from: DetailFrom } | null>(null);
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
  const openPersonWork = useCallback(
    (w: any) => {
      const libGuid = String(w?.libraryGuid || w?.libraryItem?.guid || "").trim();
      if (libGuid) {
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
        openItem(baseItem, "person");
        return;
      }
      if (w?.tmdbId) {
        openItem(
          {
            guid: `discover-${w.tmdbId}`,
            title: w.title,
            release_date: w.year ? `${String(w.year).slice(0, 4)}-01-01` : "",
            tmdb_id: w.tmdbId,
            type: w.mediaType === "movie" ? "Movie" : "TV",
          },
          "person",
        );
        return;
      }
      if (w?.bgmId) {
        openItem(
          {
            guid: `discover-bgm-${w.bgmId}`,
            title: w.title,
            release_date: w.year ? String(w.year) : "",
            bgm_id: w.bgmId,
            type: "TV",
          },
          "person",
        );
      }
    },
    [openItem],
  );
  const [playerExiting, setPlayerExiting] = useState(false);
  const playerExitTimerRef = useRef<number | null>(null);
  useEffect(
    () => () => {
      if (playerExitTimerRef.current !== null) window.clearTimeout(playerExitTimerRef.current);
    },
    [],
  );
  const openPlayer = useCallback((t: PlayTarget) => {
    if (playerExitTimerRef.current !== null) {
      window.clearTimeout(playerExitTimerRef.current);
      playerExitTimerRef.current = null;
    }
    setPlayerExiting(false);
    setPlayTarget(t);
    setView("player");
  }, []);
  const closePlayer = useCallback(() => {
    const returnToDetail = duanjuPlay?.returnView === "detail";
    const wasDiscoverPlay = Boolean(livePlay || (duanjuPlay && !returnToDetail));
    if (playerExitTimerRef.current !== null) {
      window.clearTimeout(playerExitTimerRef.current);
    }
    setPlayerExiting(true);
    playerExitTimerRef.current = window.setTimeout(() => {
      playerExitTimerRef.current = null;
      setPlayerExiting(false);
      setPlayTarget(null);
      /* [lc-2585] livePlay / duanjuPlay 也必须清 —— 点过一次直播或短剧/在线源后避免滞留 */
      setLivePlay(null);
      setDuanjuPlay(null);
      setView(wasDiscoverPlay ? "discover" : detailItem ? "detail" : "home");
    }, 185);
  }, [detailItem, livePlay, duanjuPlay]);
  const navTo = useCallback((v: "home" | "discover") => {
    setPage(v);
    setView(v);
    if (v === "discover") location.hash = "#discover";
  }, []);
  const openSettings = useCallback((tab?: SettingsTabKey) => {
    setSettingsInitialTab(typeof tab === "string" ? tab : undefined);
    setSettingsOpen(true);
  }, []);
  const closeSettings = useCallback(() => {
    setSettingsOpen(false);
  }, []);

  // 桌面 play_item 命令的网页端承接（platform 层改派）：导航到网页播放器
  const detailItemRef = useRef<MediaItem | null>(null);
  useEffect(() => {
    detailItemRef.current = detailItem;
  }, [detailItem]);
  useEffect(() => {
    const un = listen<{ guid: string; mediaGuid?: string }>("webapp-play", (e) => {
      const it = detailItemRef.current;
      const title = String(it?.title ?? "").trim();
      const tvTitle = String(it?.tv_title ?? "").trim();
      setPlayTarget({
        guid: e.payload?.guid ?? "",
        title: tvTitle || title || "播放",
        tvTitle: tvTitle || undefined,
        mediaGuid: e.payload?.mediaGuid || undefined,
      } as PlayTarget);
      setView("player");
    });
    const un2 = listen<{ title: string; url: string }>("webapp-play-live", (e) => {
      // [lc-2540] IPTV 直播：PlaybackManager.startLive 直播 HLS（不经飞牛会话）
      setPlayTarget(null);
      setDuanjuPlay(null);
      setLivePlay({ title: String(e.payload?.title ?? "直播"), url: String(e.payload?.url ?? "") });
      setView("player");
    });
    const un3 = listen<WebDirectPlaySession>("webapp-play-webrs", (e) => {
      const sess = e.payload;
      if (!sess || !Array.isArray(sess.episodes) || sess.episodes.length === 0) return;
      if (playerExitTimerRef.current !== null) {
        window.clearTimeout(playerExitTimerRef.current);
        playerExitTimerRef.current = null;
      }
      setPlayerExiting(false);
      setPlayTarget(null);
      setLivePlay(null);
      setDuanjuPlay(sess);
      setView("player");
    });
    return () => {
      un.then((f) => f()).catch(() => {});
      un2.then((f) => f()).catch(() => {});
      un3.then((f) => f()).catch(() => {});
    };
  }, []);

  // Escape 返回（player 视图交由播放器内部 usePlayerHotkeys 分层处理：关菜单 → 退全屏 → 返回）
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== "Escape" || view === "player") return;
      if (settingsOpen) {
        // 弹窗内部若有 Trakt / Bangumi / 免责声明 等二级模态遮罩打开，交由二级弹窗优先处理 Escape
        if (document.querySelector('.ddet-mask, .dhub-modal-mask')) return;
        closeSettings();
        return;
      }
      if (view === "smart-skip") {
        navTo(page);
        return;
      }
      if (view === "person") closePerson();
      else if (view === "detail") {
        setView(detailFrom === "discover" ? "discover" : detailFrom === "lib" ? "lib" : detailFrom === "history" ? "history" : detailFrom === "fav" ? "fav" : detailFrom === "cat" ? "cat" : detailFrom === "person" ? "person" : "home");
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [view, detailFrom, sidebarOpen, settingsOpen, closeSettings, closePerson]);

  const toastShown = useDelayedUnmount(err !== "");
  const [detailMounted, detailClosing] = useDelayedUnmount(view === "detail" && !!detailItem);
  const [libMounted, libClosing] = useDelayedUnmount(view === "lib");
  const [favMounted, favClosing] = useDelayedUnmount(view === "fav");
  const [catMounted, catClosing] = useDelayedUnmount(view === "cat" && !!catTarget);
  const [discoverMounted, discoverClosing] = useDelayedUnmount(view === "discover");
  const [historyMounted, historyClosing] = useDelayedUnmount(view === "history");
  const [searchMounted, searchClosing] = useDelayedUnmount(view === "search");
  const [settingsMounted, settingsClosing] = useDelayedUnmount(settingsOpen);
  const [smartSkipMounted, smartSkipClosing] = useDelayedUnmount(view === "smart-skip");
  const [personMounted, personClosing] = useDelayedUnmount(view === "person" && !!personTarget);
  const catVirtualLib = useMemo<Lib | null>(
    () =>
      catTarget
        ? {
            guid: `_cat:${catTarget.types.join(",")}`,
            title: catTarget.key,
            category: "Others",
          }
        : null,
    [catTarget],
  );
  useEffect(() => {
    if (!err) return;
    const t = window.setTimeout(() => setErr(""), 6000);
    return () => window.clearTimeout(t);
  }, [err]);

  // 「继续观看」刷新信号转发（播放器上报后页面域自取）
  useEffect(() => {
    const un = listen("watch-progress", () => {
      try {
        window.dispatchEvent(new CustomEvent("anibox-page-watch-progress"));
      } catch {
        /* ignore */
      }
    });
    return () => {
      un.then((f) => f()).catch(() => {});
    };
  }, []);

  // 侧栏 activeGuid（对齐桌面语义）
  const activeLib = useMemo(
    () => selectedLib ?? libs.find((l) => location.hash.startsWith(`#lib/${l.guid}`)) ?? null,
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [selectedLib, libs, location.hash],
  );
  const sidebarActive = useMemo(() => {
    if (view === "home") return null;
    if (view === "history") return "_history";
    if (view === "fav") return "_fav";
    if (view === "cat") return "_cat";
    if (view === "smart-skip") return "_smart_skip";
    if (view === "lib") return activeLib?.guid ?? null;
    return null;
  }, [view, activeLib]);

  // 顶栏刷新（桌面 ⟳ 语义：通过 RefreshContext 驱动当前页强制刷新 + 汇总 spinning 旋转态）
  const [refreshTick, setRefreshTick] = useState(0);
  const [posterMetaTarget, setPosterMetaTarget] = useState<MetaTarget | null>(null);
  const [refreshMetaItem, setRefreshMetaItem] = useState<MediaItem | null>(null);
  const [unscrapTarget, setUnscrapTarget] = useState<MediaItem | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<DeleteMediaTarget | null>(null);

  const posterMatchMeta = useCallback((item: MediaItem) => {
    const isAnime = detectIsAnime(item as Record<string, unknown>, []);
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
    const isAnime = detectIsAnime(item as Record<string, unknown>, []);
    setPosterMetaTarget({
      guid: item.guid,
      title: item.title,
      type: item.type === "Movie" ? "Movie" : "TV",
      seriesGuid: String(item.series_guid || item.guid || "").trim(),
      initialTab: "edit",
      isAnime,
    });
  }, []);
  const posterRefreshMeta = useCallback((item: MediaItem) => {
    setRefreshMetaItem(item);
  }, []);
  const posterUnscrapMeta = useCallback((item: MediaItem) => {
    setUnscrapTarget(item);
  }, []);
  const [refreshing, setRefreshing] = useState(false);
  const refreshBusyIds = useRef<Set<string>>(new Set());
  const refreshPulseTimer = useRef<number | null>(null);
  const refreshGuardTimer = useRef<number | null>(null);
  const refreshPulseOn = useRef(false);

  const syncRefreshingState = useCallback(() => {
    setRefreshing(refreshBusyIds.current.size > 0 || refreshPulseOn.current);
  }, []);

  const reportRefreshBusy = useCallback<RefreshBusyReporter>(
    (id, busy) => {
      if (busy) refreshBusyIds.current.add(id);
      else refreshBusyIds.current.delete(id);
      syncRefreshingState();
    },
    [syncRefreshingState],
  );

  // 切换主视图时清空旧视图可能残留的 busy 标记，避免切页后顶栏按钮卡死在旋转态
  useEffect(() => {
    refreshBusyIds.current.clear();
    syncRefreshingState();
  }, [view, syncRefreshingState]);

  useEffect(
    () => () => {
      if (refreshPulseTimer.current) window.clearTimeout(refreshPulseTimer.current);
      if (refreshGuardTimer.current) window.clearTimeout(refreshGuardTimer.current);
    },
    [],
  );

  const refreshCtx = useMemo(
    () => ({ tick: refreshTick, reportBusy: reportRefreshBusy }),
    [refreshTick, reportRefreshBusy],
  );

  const onRefresh = useCallback(() => {
    setRefreshTick((t) => t + 1);
    // 短暂脉冲保证秒返页面也有清晰旋转反馈（≥360ms），并设 12s 兜底防止异常滞留
    refreshPulseOn.current = true;
    syncRefreshingState();
    if (refreshPulseTimer.current) window.clearTimeout(refreshPulseTimer.current);
    refreshPulseTimer.current = window.setTimeout(() => {
      refreshPulseOn.current = false;
      syncRefreshingState();
    }, 360);
    if (refreshGuardTimer.current) window.clearTimeout(refreshGuardTimer.current);
    refreshGuardTimer.current = window.setTimeout(() => {
      refreshBusyIds.current.clear();
      refreshPulseOn.current = false;
      setRefreshing(false);
    }, 12000);
    // 同步刷新侧边栏计数（分类总数 + 收藏总数）
    if (sessionOk) {
      invoke<any>("get_media_sum")
        .then((v) => {
          const d = v?.data ?? v;
          if (d && typeof d === "object") setSum(d);
        })
        .catch(() => {});
      refreshFavTotal();
    }
    try {
      window.dispatchEvent(new CustomEvent("anibox-page-refresh"));
    } catch {
      /* ignore */
    }
  }, [sessionOk, refreshFavTotal, syncRefreshingState]);

  const detailItemNonNull = detailItem as MediaItem | null;

  // 未登录飞牛影视：渲染账号密码直登表单
  if (needLogin) {
    return (
      <LoginGate
        gateway={gatewayUser}
        initialError={loginErr}
        onSuccess={() => void probeSession()}
      />
    );
  }

  /* [lc-2585] 启动期与未完成飞牛授权兜底：probe_session 未通过前绝不渲染主界面与免责声明。 */
  if (booting || !sessionOk) {
    return (
      <div className="app-shell app-booting">
        <div className="boot-splash">{bootMsg}</div>
      </div>
    );
  }

  /* [lc-2584] 播放页整屏接管：**不放** TitleBar / Sidebar / NavCapsule。
     用户反馈「进入播放页面，怎么首页的那些组件还显示」—— 原来播放页只是
     .view-stack 里的一块，顶栏（40px 浮层）和侧栏照旧渲染，于是播放器上方
     挂着首页的导航、左上角压着汉堡键。飞牛原生播放页是整页只有 video
     （实测 1749×980 = 视口、body 无其他可见节点），这里对齐同一形态。
     退出播放靠播放器内顶部条的返回键。 */
  if (view === "player" && (playTarget || livePlay || duanjuPlay)) {
    const curDjEp = duanjuPlay ? duanjuPlay.episodes[duanjuPlay.initialIndex] ?? duanjuPlay.episodes[0] : null;
    const effectiveTarget =
      playTarget ??
      (duanjuPlay && curDjEp
        ? ({
            guid: curDjEp.guid,
            title: curDjEp.title,
            tvTitle: duanjuPlay.seriesTitle,
          } as PlayTarget)
        : ({ guid: "__iptv__", title: livePlay?.title ?? "直播" } as PlayTarget));
    return (
      <div className={`app-shell app-shell-player${playerExiting ? " is-exiting" : ""}`}>
        <PlayerPage
          target={effectiveTarget}
          liveUrl={livePlay?.url}
          directPlaylist={duanjuPlay ?? undefined}
          onBack={closePlayer}
          reportErr={reportErr}
          onOpenItem={(it) => openItem(it, detailFrom)}
        />
        {disclaimerOpen && (
          <DisclaimerModal
            variant="first"
            onAgree={handleDisclaimerAgree}
            onExit={handleDisclaimerExit}
            onClose={handleDisclaimerAgree}
          />
        )}
        <AppToastHost />
      </div>
    );
  }

  return (
    <RefreshContext.Provider value={refreshCtx}>
    <div className="app-shell">
      <AppToastHost />
      <TitleBar
        title="AniBox"
        nav
        page={page}
        sidebarOpen={sidebarOpen}
        onToggleSidebar={() => setSidebarOpen((v) => !v)}
        onRefresh={onRefresh}
        refreshing={refreshing}
        onToggleTheme={() => setTheme((t) => (t === "dark" ? "light" : "dark"))}
        onHome={() => navTo("home")}
        onSearchOpenItem={(item: MediaItem) => openItem(item, page === "discover" ? "discover" : "home")}
        searchDisabled={false}
      />
      {/* [lc-2564] 补上桌面端的 .main-row 层：侧栏是 position:absolute 浮层，
          定位祖先必须是「顶栏之下、占满剩余高度」的这一层（桌面 App.tsx:1570 同构）。
          少了它，侧栏的 top:0/bottom:0 会贴到 .app-shell 上（含顶栏那 40px），
          侧栏头部被顶栏压住。 */}
      <div className="main-row">
      {sidebarOpen && (
        <div className="sidebar-scrim" aria-hidden="true" onClick={() => setSidebarOpen(false)} />
      )}
      <Sidebar
        rootRef={null}
        activeGuid={sidebarActive as string | null}
        collapsed={!sidebarOpen}
        username={username}
        server={server}
        sum={sum}
        favTotal={favTotal}
        feedbackUnread={fbUnread.badge}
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
          navTo("home");
        }}
        onOpenSettings={() => {
          closeSidebar();
          openSettings();
        }}
        onOpenSponsor={() => {
          closeSidebar();
          setSponsorOpen(true);
        }}
        onOpenFeedback={() => {
          closeSidebar();
          setFeedbackOpen(true);
          fbUnread.ackPanel();
        }}
        onOpenHistory={() => {
          closeSidebar();
          setView("history");
        }}
        onOpenSmartSkip={() => {
          closeSidebar();
          setView("smart-skip");
        }}
        // 裁剪项（§5.4）：JavHub / 115 云盘 / Pixiv 图库的网页端入口提示桌面专属
        onOpenJavHub={() => {
          closeSidebar();
          showAppToast("JavHub 为桌面端专属功能");
        }}
        onOpenCloud115={() => {
          closeSidebar();
          showAppToast("云盘播放为桌面端专属功能");
        }}
        onOpenGallery={() => {
          closeSidebar();
          showAppToast("Pixiv 图库为桌面端专属功能");
        }}
      />
      <div className="view-stack">
        {(view === "home" || view === "discover") && (
          <div className="navbar">
            <NavCapsule page={page} onNav={navTo} />
          </div>
        )}
        {sessionOk && (
          <div className={`view-pane${view === "home" ? " active" : ""}`} aria-hidden={view !== "home" || undefined}>
            <HomePage
              active={view === "home"}
              libs={libs}
              settings={settings}
              reportErr={reportErr}
              onOpenItem={openItem}
              onOpenLib={openLib}
              onOpenFolder={openLibFolder}
              onPlay={openPlayer}
              onOpenPerson={openPerson}
              onOpenSettings={openSettings}
              onLoadLibs={loadLibs}
              onHeroSrc={onHomeHeroSrc}
              onMatchMeta={posterMatchMeta}
              onUnscrapMeta={posterUnscrapMeta}
              onEditMeta={posterEditMeta}
              onRefreshMeta={posterRefreshMeta}
              onDeleteMedia={setDeleteTarget}
            />
          </div>
        )}
        {(view === "lib" || libMounted) && (
          <div className={`view-pane active${libClosing || view !== "lib" ? " view-out pane-exit" : " view-in"}`}>
            <LibraryPage
              libs={libs}
              activeLib={activeLib}
              initialFolder={libFolder}
              onBackHome={() => {
                setLibFolder(null);
                navTo("home");
              }}
              reportErr={reportErr}
              onOpenItem={(it) => openItem(it, "lib")}
              onPlay={openPlayer}
              onOpenPerson={openPerson}
              onMatchMeta={posterMatchMeta}
              onUnscrapMeta={posterUnscrapMeta}
              onEditMeta={posterEditMeta}
              onRefreshMeta={posterRefreshMeta}
              onDeleteMedia={setDeleteTarget}
            />
          </div>
        )}
        {(view === "fav" || favMounted) && (
          <div className={`view-pane active${favClosing || view !== "fav" ? " view-out pane-exit" : " view-in"}`}>
            <FavPage
              reportErr={reportErr}
              onOpenItem={(it) => openItem(it, "fav")}
              onBack={() => navTo("home")}
            />
          </div>
        )}
        {(view === "cat" || catMounted) && catVirtualLib && (
          <div className={`view-pane active${catClosing || view !== "cat" ? " view-out pane-exit" : " view-in"}`}>
            <LibView
              key={catVirtualLib.guid}
              lib={catVirtualLib}
              onBackHome={() => navTo("home")}
              onOpenItem={(it) => openItem(it, "cat")}
              onMatchMeta={posterMatchMeta}
              onUnscrapMeta={posterUnscrapMeta}
              onEditMeta={posterEditMeta}
              onRefreshMeta={posterRefreshMeta}
              onDeleteMedia={setDeleteTarget}
            />
          </div>
        )}
        {(view === "detail" || detailMounted) && detailItemNonNull && (
          <div className={`view-pane active${detailClosing || view !== "detail" ? " view-out pane-exit" : " view-in"}`}>
            <DetailView
              key={detailItemNonNull.guid}
              base={detailItemNonNull as any}
              detailStyle={settings.detailStyle ?? "polaris"}
              movieDetailStyle={settings.movieDetailStyle === "classic" ? "classic" : "editorial"}
              webrsOn={!!settings.webrsPanelEnabled}
              onOpenWebrsSettings={() => openSettings("webrs-engine")}
              onAmbientSrc={onDetailAmbientSrc}
              onBack={() => {
                setView(
                  detailFrom === "discover"
                    ? "discover"
                    : detailFrom === "lib"
                      ? "lib"
                      : detailFrom === "history"
                        ? "history"
                        : detailFrom === "fav"
                          ? "fav"
                          : detailFrom === "cat"
                            ? "cat"
                            : detailFrom === "person"
                              ? "person"
                              : "home",
                );
              }}
              onOpenPerson={openPerson}
              onOpenTmdb={openTmdbRecommendation}
            />
          </div>
        )}
        {(view === "discover" || discoverMounted) && (
          <div className={`view-pane active${discoverClosing || view !== "discover" ? " view-out pane-exit" : " view-in"}`}>
            <DiscoverView
              active={view === "discover"}
              guest={false}
              communityUnread={cUnread}
              onOpenDetail={openDiscoverDetail}
              onOpenBgm={openDiscoverBgm}
              onOpenLib={openDiscoverLib}
              onRequireLogin={() => {}}
              onPlayDuanju={(sess) => {
                if (playerExitTimerRef.current !== null) {
                  window.clearTimeout(playerExitTimerRef.current);
                  playerExitTimerRef.current = null;
                }
                setPlayerExiting(false);
                setPlayTarget(null);
                setLivePlay(null);
                setDuanjuPlay(sess);
                setView("player");
              }}
              onOpenSettings={openSettings}
            />
          </div>
        )}
        {(view === "history" || historyMounted) && (
          <div className={`view-pane active${historyClosing || view !== "history" ? " view-out pane-exit" : " view-in"}`}>
            <WatchHistoryView onBack={() => navTo("home")} onOpenItem={(it) => openItem(it as any, "history")} />
          </div>
        )}
        {(view === "search" || searchMounted) && (
          <div className={`view-pane active${searchClosing || view !== "search" ? " view-out pane-exit" : " view-in"}`}>
            <SearchPage
              reportErr={reportErr}
              onOpenItem={(it) => openItem(it, page === "discover" ? "discover" : "home")}
              onClose={() => navTo(page)}
            />
          </div>
        )}
        {(view === "smart-skip" || smartSkipMounted) && (
          <div className={`view-pane active${smartSkipClosing || view !== "smart-skip" ? " view-out pane-exit" : " view-in"}`}>
            <SmartSkipPage onBack={() => navTo(page)} refreshSeq={refreshTick} />
          </div>
        )}
        {(view === "person" || personMounted) && personTarget && (
          <div className={`view-pane active${personClosing || view !== "person" ? " view-out pane-exit" : " view-in"}`}>
            <PersonPage
              target={personTarget}
              onBack={closePerson}
              onOpenWork={openPersonWork}
            />
          </div>
        )}
      </div>
      </div>
      {toastShown && <AppToastHost />}
      {(settingsOpen || settingsMounted) && (
        <SettingsPage
          theme={theme}
          onChangeTheme={setTheme}
          settings={settings}
          patchSettings={patchSettings}
          gatewayUser={gatewayUser}
          mediaUsername={username}
          onLogout={handleLogout}
          onBack={closeSettings}
          initialTab={settingsInitialTab}
          closing={settingsClosing || !settingsOpen}
          onOpenSmartSkip={() => {
            closeSettings();
            setView("smart-skip");
          }}
        />
      )}
      {disclaimerOpen && (
        <DisclaimerModal
          variant="first"
          onAgree={handleDisclaimerAgree}
          onExit={handleDisclaimerExit}
          onClose={handleDisclaimerAgree}
        />
      )}
      {!disclaimerOpen && webUpdateInfo && (
        <WebUpdateModal info={webUpdateInfo} onClose={() => setWebUpdateInfo(null)} />
      )}
      {feedbackOpen && (
        <FeedbackPanel
          onClose={() => setFeedbackOpen(false)}
          page={view}
          items={fbUnread.items}
          listErr={fbUnread.listErr}
          refreshList={fbUnread.refresh}
          unread={fbUnread.unread}
          onTicketRead={fbUnread.markTicketRead}
        />
      )}
      {sponsorOpen && <SponsorModal onClose={() => setSponsorOpen(false)} />}
      {posterMetaTarget && (
        <MetaEditModal
          target={posterMetaTarget}
          onClose={() => setPosterMetaTarget(null)}
          onDone={() => {
            setPosterMetaTarget(null);
            setRefreshTick((t) => t + 1);
          }}
        />
      )}
      {refreshMetaItem && (
        <RefreshMetaModal
          item={refreshMetaItem}
          onClose={() => setRefreshMetaItem(null)}
          onDone={() => {
            setRefreshMetaItem(null);
            setRefreshTick((t) => t + 1);
          }}
        />
      )}
      {unscrapTarget && (
        <UnscrapConfirmModal
          item={unscrapTarget}
          onClose={() => setUnscrapTarget(null)}
          onDone={() => {
            setUnscrapTarget(null);
            setRefreshTick((t) => t + 1);
          }}
        />
      )}
      {deleteTarget && (
        <DeleteMediaModal
          target={deleteTarget}
          onClose={() => setDeleteTarget(null)}
          onDeleted={() => {
            setDeleteTarget(null);
            setRefreshTick((t) => t + 1);
          }}
        />
      )}
    </div>
    </RefreshContext.Provider>
  );
}
