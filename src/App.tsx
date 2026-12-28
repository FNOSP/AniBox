/* 桌面端前端主壳层（经分层解耦，仅保留顶层装配、路由呈现与异步懒加载视图编排）。 */
import {
  lazy,
  Suspense,
  type ReactNode,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from "react";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { invoke } from "@tauri-apps/api/core";
import { AppBackdropLayer } from "./app/AppBackdropLayer";
import { CardActionModalsHost, useCardActionModals } from "./app/CardActionModalsHost";
import { GuestLoginPrompt } from "./app/GuestLoginPrompt";
import { IntegratedCurtainHost } from "./app/IntegratedCurtainHost";
import { useAutoUpdateCheck, useCloseAsk, usePlaybackBridge } from "./app/useAppLifecycle";
import { useAppNavigation } from "./app/useAppNavigation";
import { useAppSettings } from "./app/useAppSettings";
import { useHomeData } from "./app/useHomeData";
import { AppErrorBoundary } from "./components/common/AppErrorBoundary";
import { AppToastHost } from "./components/common/AppToastHost";
import { DISCLAIMER_ACK_KEY } from "./components/disclaimer/DisclaimerText";
import { HomeSkeleton } from "./components/home/HomeSkeleton";
import { HomeView } from "./components/home/HomeView";
import { NavCapsule } from "./components/shell/NavCapsule";
import { TitleBar } from "./components/shell/TitleBar";
import { Sidebar } from "./components/sidebar/Sidebar";
import { useCommunityUnread } from "./hooks/useCommunityUnread";
import { useFeedbackUnread } from "./hooks/useFeedbackUnread";
import { useGamepad } from "./hooks/useGamepad";
import { invalidateLibIndexCache } from "./hooks/useLibIndex";
import { usePlaybackProgress } from "./hooks/usePlaybackProgress";
import { RefreshContext } from "./hooks/useRefresh";
import { applyAmbientTintToDocument, sampleAmbientRgb } from "./lib/ambientTint";
import { autoScanTick } from "./lib/cloudLibrary";
import {
  AUTH_EXPIRED_TEXT,
  classifyError,
  isAuthExpired,
  notifyAuthExpired,
  setAuthExpiredHandler,
  userFacingError,
} from "./lib/errors";
import { invalidateFavoritesCache } from "./lib/favorites";
import { focusNav } from "./lib/focusNav";
import { ALLOW_JAVHUB, ALLOW_SELF_UPDATE, ALLOW_THIRD_PARTY_SOURCES } from "./lib/storeEdition";
import { updateManager } from "./lib/updateManager";
import { invalidateWatchedCache } from "./lib/watched";
import type { Config } from "./types";
import "./styles/index.css";

// ── 非首屏重型页面与浮层全部按需懒加载，显著缩减首屏 JS 解析与冷启动内存 ──
const LoginPage = lazy(() =>
  import("./components/login/LoginPage").then((m) => ({ default: m.LoginPage })),
);
let discoverModulePromise: Promise<typeof import("./components/discover/DiscoverView")> | null =
  null;
function preloadDiscoverView(): Promise<typeof import("./components/discover/DiscoverView")> {
  if (!discoverModulePromise) {
    discoverModulePromise = import("./components/discover/DiscoverView").catch((err) => {
      discoverModulePromise = null;
      throw err;
    });
  }
  return discoverModulePromise;
}
const DiscoverView = lazy(() =>
  preloadDiscoverView().then((m) => ({ default: m.DiscoverView })),
);
const LibView = lazy(() =>
  import("./components/library/LibView").then((m) => ({ default: m.LibView })),
);
const DetailView = lazy(() =>
  import("./components/detail/DetailView").then((m) => ({ default: m.DetailView })),
);
const WatchHistoryView = lazy(() =>
  import("./components/history/WatchHistoryView").then((m) => ({ default: m.WatchHistoryView })),
);
const SmartSkipPage = lazy(() =>
  import("./pages/SmartSkipPage").then((m) => ({ default: m.SmartSkipPage })),
);
const PersonPage = lazy(() =>
  import("./components/person/PersonPage").then((m) => ({ default: m.PersonPage })),
);
const NetdiskPage = lazy(() =>
  import("./features/netdisk/NetdiskPage").then((m) => ({ default: m.NetdiskPage })),
);
const ResourcePage = lazy(() =>
  import("./features/resource/ResourcePage").then((m) => ({ default: m.ResourcePage })),
);
const JavHubPage = lazy(() =>
  import("./components/javhub/JavHubPage").then((m) => ({ default: m.JavHubPage })),
);
const SettingsPanel = lazy(() =>
  import("./components/settings/SettingsPanel").then((m) => ({ default: m.SettingsPanel })),
);
const FeedbackPanel = lazy(() =>
  import("./components/feedback/FeedbackPanel").then((m) => ({ default: m.FeedbackPanel })),
);
const DisclaimerModal = lazy(() =>
  import("./components/disclaimer/DisclaimerModal").then((m) => ({ default: m.DisclaimerModal })),
);
const UpdatePrompt = lazy(() =>
  import("./components/update/UpdatePrompt").then((m) => ({ default: m.UpdatePrompt })),
);
const ChangelogPrompt = lazy(() => import("./components/update/ChangelogPrompt"));
const SponsorModal = lazy(() =>
  import("./components/sponsor/SponsorModal").then((m) => ({ default: m.SponsorModal })),
);

const RESIZE_HANDLES = [
  ["North", "rsz rsz-n"],
  ["South", "rsz rsz-s"],
  ["West", "rsz rsz-w"],
  ["East", "rsz rsz-e"],
  ["NorthWest", "rsz rsz-nw"],
  ["SouthWest", "rsz rsz-sw"],
  ["SouthEast", "rsz rsz-se"],
] as const;

/** 冷启动 `check_session` 在途去重句柄：避免 React.StrictMode 双重挂载并发发出两轮登录校验与首页拉取 */
let inFlightBootSessionCheck: Promise<unknown> | null = null;
function checkSessionBootDeduped(): Promise<unknown> {
  if (!inFlightBootSessionCheck) {
    inFlightBootSessionCheck = invoke("check_session").finally(() => {
      inFlightBootSessionCheck = null;
    });
  }
  return inFlightBootSessionCheck;
}

function App() {
  const [err, setErr] = useState("");
  const [loginNotice, setLoginNotice] = useState("");
  const [booting, setBooting] = useState(true);
  const [username, setUserName] = useState("");
  const [server, setServer] = useState("");
  const [guest, setGuest] = useState(() => localStorage.getItem("anibox-guest") === "1");
  const [guestAsk, setGuestAsk] = useState(false);

  const [disclaimerOpen, setDisclaimerOpen] = useState(() => {
    try {
      return localStorage.getItem(DISCLAIMER_ACK_KEY) !== "1";
    } catch {
      return true;
    }
  });
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [settingsTab, setSettingsTab] = useState<"general" | "account" | "nas">("general");
  const [feedbackOpen, setFeedbackOpen] = useState(false);
  const [sponsorOpen, setSponsorOpen] = useState(false);

  // 侧栏展开态（启动一律收起）
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const closeSidebar = useCallback(() => setSidebarOpen(false), []);
  const sidebarRef = useRef<HTMLElement | null>(null);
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

  // 设置与导航：因 settings 需要 view/page，先建临时 ref 给导航，再接通
  const settingsRefProxy = useRef(
    null as unknown as ReturnType<typeof useAppSettings>["settings"],
  );
  const openGuestAsk = useCallback(() => setGuestAsk(true), []);
  const nav = useAppNavigation({
    settingsRef: settingsRefProxy,
    guest,
    onRequireGuestLogin: openGuestAsk,
  });

  const { theme, settings, settingsRef, patchSettings, toggleTheme } = useAppSettings(
    nav.view,
    nav.page,
  );
  settingsRefProxy.current = settings;

  // 统一错误出口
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

  // 首页与轮播数据域
  const home = useHomeData({
    view: nav.view,
    viewRef: nav.viewRef,
    navSeqRef: nav.navSeqRef,
    guest,
    setGuest,
    setErr,
    setPage: nav.setPage,
    setView: nav.setView,
    reportErr,
    hdStills4k: settings.hdStills4k,
  });

  // 顶栏刷新通道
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
  const onRefresh = useCallback(() => {
    if (nav.viewRef.current === "home") {
      if (guest) void home.loadGuestHome();
      else void home.loadHome();
      return;
    }
    setRefreshTick((n) => n + 1);
  }, [guest, home.loadGuestHome, home.loadHome, nav.viewRef]);

  // 动态海报环境光采样（命令式 ref + 直接写 CSS 变量，切轮播图不再引发顶层 App 重渲染！）
  const homeHeroSrcRef = useRef<string | null>(null);
  const detailHeroSrcRef = useRef<string | null>(null);
  const ambientSeqRef = useRef(0);
  const syncAmbientTint = useCallback(
    (targetView: string, detailStyle: string | undefined, perfMode: boolean) => {
      const seq = ++ambientSeqRef.current;
      const enabled = (detailStyle ?? "polaris") === "polaris" && !perfMode;
      if (!enabled) {
        applyAmbientTintToDocument(null);
        return;
      }
      const targetSrc =
        targetView === "detail"
          ? detailHeroSrcRef.current
          : targetView === "home"
            ? homeHeroSrcRef.current
            : null;
      if (!targetSrc) {
        applyAmbientTintToDocument(null);
        return;
      }
      void sampleAmbientRgb(targetSrc).then((rgb) => {
        if (ambientSeqRef.current === seq) applyAmbientTintToDocument(rgb);
      });
    },
    [],
  );
  const onHomeHeroSrc = useCallback(
    (src: string | null) => {
      if (homeHeroSrcRef.current === src) return;
      homeHeroSrcRef.current = src;
      if (nav.viewRef.current === "home") {
        syncAmbientTint("home", settingsRef.current.detailStyle, settingsRef.current.perfMode);
      }
    },
    [nav.viewRef, settingsRef, syncAmbientTint],
  );
  const onDetailAmbientSrc = useCallback(
    (src: string | null) => {
      if (detailHeroSrcRef.current === src) return;
      detailHeroSrcRef.current = src;
      if (nav.viewRef.current === "detail") {
        syncAmbientTint("detail", settingsRef.current.detailStyle, settingsRef.current.perfMode);
      }
    },
    [nav.viewRef, settingsRef, syncAmbientTint],
  );
  useEffect(() => {
    syncAmbientTint(nav.view, settings.detailStyle, settings.perfMode);
  }, [nav.view, settings.detailStyle, settings.perfMode, syncAmbientTint]);

  // 播放桥接、全局更新检查与关闭询问
  const { playMsg, play } = usePlaybackBridge(guest, openGuestAsk);
  const { updatePrompt, setUpdatePrompt } = useAutoUpdateCheck({
    booting,
    view: nav.view,
    disclaimerOpen,
    updateRemindOff: settings.updateRemindOff,
  });
  const close = useCloseAsk();
  const cardModals = useCardActionModals();

  // 全局进度上报、工单/社区角标与手柄
  usePlaybackProgress();
  const fb = useFeedbackUnread(feedbackOpen);
  const cUnread = useCommunityUnread();
  useEffect(() => {
    if (feedbackOpen) fb.ackPanel();
  }, [feedbackOpen, fb.items, fb.ackPanel]);

  const goHome = useCallback(() => {
    nav.navSeqRef.current += 1;
    const wasHome = nav.viewRef.current === "home";
    nav.viewRef.current = "home";
    nav.setPage("home");
    nav.setView("home");
    if (wasHome || home.carousel.length > 0) return;
    if (guest) void home.loadGuestHome();
    else void home.loadHome();
  }, [guest, home.carousel.length, home.loadGuestHome, home.loadHome, nav]);

  const onPreloadDiscover = useCallback(() => {
    void preloadDiscoverView().catch(() => {});
  }, []);

  // 首页首屏渲染完成后在空闲期静默预热发现页分包（只预取 JS/CSS，不挂载组件不发数据请求），
  // 确保首次点击发现页 0ms 命中模块，消除懒加载等待导致的首次切换卡顿/空帧。
  useEffect(() => {
    if (booting || nav.view !== "home") return;
    const win = window as Window & {
      requestIdleCallback?: (cb: () => void, opts?: { timeout: number }) => number;
      cancelIdleCallback?: (id: number) => void;
    };
    if (typeof win.requestIdleCallback === "function") {
      const id = win.requestIdleCallback(
        () => {
          void preloadDiscoverView().catch(() => {});
        },
        { timeout: 1800 },
      );
      return () => win.cancelIdleCallback?.(id);
    }
    const timer = window.setTimeout(() => {
      void preloadDiscoverView().catch(() => {});
    }, 1200);
    return () => window.clearTimeout(timer);
  }, [booting, nav.view]);

  const onNav = useCallback(
    (p: "home" | "discover") => {
      if (p === nav.page && nav.viewRef.current === p) return;
      nav.startPaneTransition(p);
      if (p === "discover") nav.goDiscover();
      else goHome();
    },
    [goHome, nav],
  );

  useGamepad({
    onStart: () => {
      if (nav.viewRef.current === "login") return;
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

  // 用户名 / 服务器地址读取
  useEffect(() => {
    invoke<Config>("get_config")
      .then((c) => {
        setUserName(c.username);
        setServer(c.server);
      })
      .catch(() => {});
  }, []);

  // 会话过期统一处理链
  const silentReloadUsed = useRef(false);
  useEffect(() => {
    return setAuthExpiredHandler(async () => {
      try {
        await invoke("probe_session");
        if (!silentReloadUsed.current) {
          silentReloadUsed.current = true;
          void invoke("lat_trace", {
            msg: "[lc-1993] 动作=探活通过 → 静默重拉首页（一次性）",
          }).catch(() => {});
          setErr("");
          await home.loadHome();
          return;
        }
        void invoke("lat_trace", {
          msg: "[lc-2625] 动作=探活通过但已用过静默重拉 → 判定会话实际不可用，转登录页",
        }).catch(() => {});
      } catch {
        /* 探活失败 = 会话确实失效 */
      }
      if (nav.viewRef.current === "login") return;
      void invoke("lat_trace", {
        msg: "[lc-1993] 动作=跳登录页（登录页会先尝试自动重登）",
      }).catch(() => {});
      setErr("");
      setLoginNotice(AUTH_EXPIRED_TEXT);
      nav.setView("login");
    });
  }, [home.loadHome, nav]);

  useEffect(() => {
    if (err && isAuthExpired(err)) {
      setErr("");
      notifyAuthExpired();
    }
  }, [err]);

  // 网盘库后台自动重扫（每 10 分钟，不依赖普通视图切换频繁重建定时器）
  const isAutoScanReady = !guest && nav.view !== "login";
  useEffect(() => {
    if (!isAutoScanReady) return;
    let stopped = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const tick = async () => {
      if (stopped) return;
      try {
        await autoScanTick();
      } catch {
        /* 后台失败静默 */
      }
      if (!stopped) timer = setTimeout(tick, 10 * 60 * 1000);
    };
    timer = setTimeout(tick, 60 * 1000);
    return () => {
      stopped = true;
      if (timer) clearTimeout(timer);
    };
  }, [isAutoScanReady]);

  const enterGuest = useCallback(() => {
    setGuest(true);
    try {
      localStorage.setItem("anibox-guest", "1");
    } catch {
      /* ignore */
    }
    setLoginNotice("");
    nav.setPage("home");
    nav.setView("home");
    if (!home.carousel.length) {
      const s0 = nav.navSeqRef.current;
      void home.loadGuestHome().then(() => nav.applyLaunchPage(s0));
    } else {
      nav.applyLaunchPage();
    }
  }, [home, nav]);

  // 启动会话检查与首页落点（带 StrictMode 卸载清理与 check_session 在途去重，避免双发并发轰炸 NAS）
  useEffect(() => {
    let disposed = false;
    if (localStorage.getItem("anibox-guest") === "1") {
      setGuest(true);
      nav.viewRef.current = "home";
      nav.setPage("home");
      nav.setView("home");
      setBooting(false);
      const s0 = nav.navSeqRef.current;
      void home.loadGuestHome().then(() => {
        if (!disposed) nav.applyLaunchPage(s0);
      });
      return () => {
        disposed = true;
      };
    }
    checkSessionBootDeduped()
      .then(() => {
        if (disposed) return;
        const restored = home.restoreHomeSnapshot();
        if (!restored) {
          // 会话已通过校验，立即切离 "login" 展示首页骨架屏：
          // 避免 setBooting(false) 后短暂挂载 LoginPage 并触发并发自动登录，
          // 防止迟到的 LoginPage onDone 回调在用户首次切到发现页后把页面强行拉回首页。
          nav.viewRef.current = "home";
          nav.setPage("home");
          nav.setView("home");
          const s0 = nav.navSeqRef.current;
          void home.loadHome().then(() => {
            if (!disposed) nav.applyLaunchPage(s0);
          });
        } else {
          nav.applyLaunchPage();
        }
        setBooting(false);
      })
      .catch(() => {
        if (disposed) return;
        invoke<Config>("get_config")
          .catch(() => null)
          .then((c) => {
            if (disposed) return;
            const autoArmed = !!(c?.auto_login && c?.password && c?.username && c?.server);
            const needsAccessCode = !!c?.access_code;
            const staleToken = !c?.auto_login && !!c?.token;
            if (autoArmed || needsAccessCode || staleToken) {
              nav.setView("login");
            } else {
              setGuest(true);
              try {
                localStorage.setItem("anibox-guest", "1");
              } catch {
                /* ignore */
              }
              nav.viewRef.current = "home";
              nav.setPage("home");
              nav.setView("home");
              const s0 = nav.navSeqRef.current;
              void home.loadGuestHome().then(() => {
                if (!disposed) nav.applyLaunchPage(s0);
              });
            }
          })
          .catch(() => {
            if (!disposed) nav.setView("login");
          })
          .finally(() => {
            if (!disposed) setBooting(false);
          });
      });
    return () => {
      disposed = true;
    };
    // 启动初始化仅执行一次
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // 稳定的侧栏导航回调（配合 Sidebar React.memo 避免无关重渲染）
  const onSidebarOpenFav = useCallback(() => {
    closeSidebar();
    nav.openFav();
  }, [closeSidebar, nav]);
  const onSidebarOpenCat = useCallback(
    (cat: { key: string; types: string[] }) => {
      closeSidebar();
      nav.openCat(cat);
    },
    [closeSidebar, nav],
  );
  const onSidebarHome = useCallback(() => {
    closeSidebar();
    goHome();
  }, [closeSidebar, goHome]);
  const onSidebarSettings = useCallback(() => {
    closeSidebar();
    setSettingsTab("general");
    setSettingsOpen(true);
  }, [closeSidebar]);
  const onSidebarSponsor = useCallback(() => {
    closeSidebar();
    setSponsorOpen(true);
  }, [closeSidebar]);
  const onSidebarFeedback = useCallback(() => {
    closeSidebar();
    setFeedbackOpen(true);
  }, [closeSidebar]);
  const onSidebarHistory = useCallback(() => {
    closeSidebar();
    nav.openHistory();
  }, [closeSidebar, nav]);
  const onSidebarSmartSkip = useCallback(() => {
    closeSidebar();
    nav.setView("smart-skip");
  }, [closeSidebar, nav]);
  const onSidebarJavHub = useCallback(() => {
    closeSidebar();
    nav.setView("javhub");
  }, [closeSidebar, nav]);
  const onSidebarCloud115 = useCallback(() => {
    closeSidebar();
    nav.setView("cloud115");
  }, [closeSidebar, nav]);
  const onSidebarResource = useCallback(() => {
    closeSidebar();
    nav.setView("resource");
  }, [closeSidebar, nav]);
  const onSidebarGallery = useCallback(() => {
    closeSidebar();
    nav.setView("gallery");
  }, [closeSidebar, nav]);

  const onToggleSidebar = useCallback(() => setSidebarOpen((v) => !v), []);
  const onOpenNasSettings = useCallback(() => {
    setSettingsTab("nas");
    setSettingsOpen(true);
  }, []);
  const onRequireLogin = useCallback(() => nav.setView("login"), [nav]);

  // 登出：先等待后端清空飞牛会话/凭据落盘，再同步清空前端状态、快照与单例缓存，杜绝并发覆盖 config.json 或跨账号残留
  const handleLogout = useCallback(() => {
    setSettingsOpen(false);
    for (const k of ["fntv-home-cache", "anibox-fnid", "anibox-guest"]) {
      try {
        localStorage.removeItem(k);
      } catch {
        /* ignore */
      }
    }
    silentReloadUsed.current = false;
    invalidateFavoritesCache();
    invalidateWatchedCache();
    invalidateLibIndexCache();
    home.clearHomeState();
    setUserName("");
    setGuest(false);
    void invoke("logout")
      .catch(() => {})
      .finally(() => {
        void patchSettings({ autoLogin: false });
        nav.setPage("home");
        nav.setView("login");
      });
  }, [home, nav, patchSettings]);

  let body: ReactNode;
  if (booting) {
    body = null;
  } else if (nav.view === "login") {
    body = (
      <Suspense fallback={null}>
        <LoginPage
          notice={loginNotice}
          onDone={() => {
            // 双重守卫：仅当仍处于登录视图时才接管落点，绝不覆盖已切换至发现页/其他页的会话
            if (nav.viewRef.current !== "login") return;
            setLoginNotice("");
            silentReloadUsed.current = false;
            invalidateFavoritesCache();
            invalidateWatchedCache();
            invalidateLibIndexCache();
            const s0 = nav.navSeqRef.current;
            void home.loadHome().then(() => nav.applyLaunchPage(s0));
          }}
          onGuest={enterGuest}
        />
      </Suspense>
    );
  } else {
    const homeReady = home.carousel.length > 0;
    // 修复 Bug：补齐 smart-skip 侧栏高亮映射 "_smart_skip"
    const activeSidebarGuid =
      nav.view === "home"
        ? null
        : nav.view === "history"
          ? "_history"
          : nav.view === "smart-skip"
            ? "_smart_skip"
            : nav.view === "javhub"
              ? "_javhub"
              : nav.view === "cloud115"
                ? "_cloud115"
                : nav.view === "resource"
                  ? "_resource"
                  : nav.view === "gallery"
                    ? "_gallery"
                    : nav.activeLib?.guid ?? null;

    body = (
      <div className="main-row">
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
          activeGuid={activeSidebarGuid}
          collapsed={!sidebarOpen}
          username={guest ? "" : username}
          server={server}
          sum={home.sum}
          favTotal={home.favTotal}
          feedbackUnread={fb.badge}
          onOpenFav={onSidebarOpenFav}
          onOpenCat={onSidebarOpenCat}
          onHome={onSidebarHome}
          onOpenSettings={onSidebarSettings}
          onOpenSponsor={onSidebarSponsor}
          onOpenFeedback={onSidebarFeedback}
          onOpenHistory={onSidebarHistory}
          onOpenSmartSkip={onSidebarSmartSkip}
          onOpenJavHub={onSidebarJavHub}
          onOpenCloud115={onSidebarCloud115}
          onOpenResource={onSidebarResource}
          onOpenGallery={onSidebarGallery}
        />
        <div className="view-stack">
          {(nav.view === "home" || nav.view === "discover") && (
            <div className="navbar">
              <NavCapsule
                page={nav.page}
                onNav={onNav}
                onPreloadDiscover={onPreloadDiscover}
              />
            </div>
          )}
          <div
            className={nav.paneCls("home")}
            aria-hidden={nav.view !== "home" || undefined}
            onAnimationEnd={(e) => {
              if (e.target !== e.currentTarget) return;
              // 仅在进入页的主空间位移动画收官时清场，避免退场（150ms）或进入淡入（225ms）提前截断转场
              if (nav.view === "home" && e.animationName === "paneSlideFromLeft") {
                nav.clearPaneAnim();
              }
            }}
          >
            {homeReady ? (
              <HomeView
                libs={home.libs}
                continueList={home.continueList}
                carousel={home.carousel}
                carouselBds={home.carouselBdsWithPrefs}
                carouselPosters={home.carouselPostersWithPrefs}
                carouselLogos={home.carouselLogosWithPrefs}
                carouselMeta={home.carouselMeta}
                carouselVisualReady={home.carouselVisualReady}
                homeActive={nav.view === "home"}
                carouselLogoOn={settings.carouselLogo}
                carouselStyle={settings.carouselStyle ?? "spotlight"}
                launchPage="home"
                libRows={home.libRows}
                hiddenLibs={home.hiddenLibs}
                onToggleHiddenLib={home.toggleHiddenLib}
                onOpenLib={nav.openLib}
                onOpenFolder={nav.openLibFolder}
                onPlay={play}
                onOpenItem={nav.openItem}
                onHeroSrc={onHomeHeroSrc}
                onMatchMeta={cardModals.handlers.onMatchMeta}
                onUnscrapMeta={cardModals.handlers.onUnscrapMeta}
                onEditMeta={cardModals.handlers.onEditMeta}
                onRefreshMeta={cardModals.handlers.onRefreshMeta}
                onDeleteMedia={cardModals.handlers.onDeleteMedia}
                onRemoveContinue={home.handleRemoveContinue}
              />
            ) : home.homeLoading ? (
              <HomeSkeleton />
            ) : null}
          </div>
          <div
            className={nav.paneCls("discover")}
            aria-hidden={nav.view !== "discover" || undefined}
            onAnimationEnd={(e) => {
              if (e.target !== e.currentTarget) return;
              if (nav.view === "discover" && e.animationName === "paneSlideFromRight") {
                nav.clearPaneAnim();
              }
            }}
          >
            {/* 首次激活前不触发懒加载 chunk 下载，进入发现页后常驻挂载 */}
            <DiscoverMountGate active={nav.view === "discover"}>
              <Suspense fallback={null}>
                <DiscoverView
                  active={nav.view === "discover"}
                  guest={guest}
                  communityUnread={cUnread}
                  onOpenDetail={nav.openDiscoverDetail}
                  onOpenBgm={nav.openDiscoverBgm}
                  onOpenLib={nav.openDiscoverLib}
                  onRequireLogin={onRequireLogin}
                  onOpenNasSettings={onOpenNasSettings}
                />
              </Suspense>
            </DiscoverMountGate>
          </div>
          {(nav.view === "lib" || nav.libMounted) && nav.activeLib && (
            <div
              className={`view-pane active${nav.libClosing || nav.view !== "lib" ? " view-out pane-exit" : nav.libEnterAnim ? " view-in" : ""}`}
              onAnimationEnd={(e) => {
                if (e.target !== e.currentTarget) return;
                nav.setLibEnterAnim(false);
              }}
            >
              <Suspense fallback={null}>
                <LibView
                  key={`${nav.activeLib.guid}:${nav.libFolder?.guid ?? ""}`}
                  lib={nav.activeLib}
                  initialFolder={nav.libFolder}
                  onBackHome={goHome}
                  onOpenItem={nav.openItem}
                  onMatchMeta={cardModals.handlers.onMatchMeta}
                  onUnscrapMeta={cardModals.handlers.onUnscrapMeta}
                  onEditMeta={cardModals.handlers.onEditMeta}
                  onRefreshMeta={cardModals.handlers.onRefreshMeta}
                  onDeleteMedia={cardModals.handlers.onDeleteMedia}
                />
              </Suspense>
            </div>
          )}
          {(nav.view === "history" || nav.historyMounted) && (
            <div
              className={`view-pane active${nav.historyClosing || nav.view !== "history" ? " view-out pane-exit" : " view-in"}`}
            >
              <Suspense fallback={null}>
                <WatchHistoryView onBack={goHome} onOpenItem={nav.openHistoryItem} />
              </Suspense>
            </div>
          )}
          {(nav.view === "smart-skip" || nav.smartSkipMounted) && (
            <div
              className={`view-pane active${nav.smartSkipClosing || nav.view !== "smart-skip" ? " view-out pane-exit" : " view-in"}`}
            >
              <Suspense fallback={null}>
                <SmartSkipPage onBack={goHome} onOpenNasSettings={onOpenNasSettings} />
              </Suspense>
            </div>
          )}
          {ALLOW_JAVHUB && nav.view === "javhub" && (
            <div className="view-pane active view-in">
              <Suspense fallback={null}>
                <JavHubPage onBack={goHome} />
              </Suspense>
            </div>
          )}
          {nav.view === "cloud115" && (
            <div className="view-pane active view-in">
              <Suspense fallback={null}>
                <NetdiskPage onBack={goHome} />
              </Suspense>
            </div>
          )}
          {ALLOW_THIRD_PARTY_SOURCES && nav.view === "resource" && (
            <div className="view-pane active view-in">
              <Suspense fallback={null}>
                <ResourcePage onBack={goHome} />
              </Suspense>
            </div>
          )}
          {(nav.view === "detail" || nav.detailMounted) && nav.detailItem && (
            <div
              className={`view-pane active${nav.detailClosing || nav.view !== "detail" ? " view-out pane-exit" : " view-in"}`}
            >
              <Suspense fallback={null}>
                <DetailView
                  key={nav.detailItem.guid}
                  base={nav.detailItem}
                  continueList={home.continueList}
                  webrsOn={ALLOW_THIRD_PARTY_SOURCES && !!settings.webrsPanelEnabled}
                  movieDetailStyle={settings.movieDetailStyle ?? "editorial"}
                  detailStyle={settings.detailStyle ?? "polaris"}
                  onAmbientSrc={onDetailAmbientSrc}
                  onOpenTmdb={nav.openTmdbRecommendation}
                  onOpenPerson={nav.openPerson}
                  onBack={nav.backFromDetail}
                />
              </Suspense>
            </div>
          )}
          {(nav.view === "person" || nav.personMounted) && nav.personTarget && (
            <div
              className={`view-pane active${nav.personClosing || nav.view !== "person" ? " view-out pane-exit" : " view-in"}`}
            >
              <Suspense fallback={null}>
                <PersonPage
                  target={nav.personTarget}
                  onBack={nav.closePerson}
                  onOpenWork={nav.openPersonWork}
                />
              </Suspense>
            </div>
          )}
        </div>
      </div>
    );
  }

  return (
    <div className={`app-shell${close.appExiting ? " app-exit" : ""}`}>
      <AppBackdropLayer settings={settings} theme={theme} view={nav.view} />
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
      {RESIZE_HANDLES.map(([dir, cls]) => (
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
      <TitleBar
        title="AniBox"
        nav={nav.view !== "login"}
        page={nav.page}
        sidebarOpen={sidebarOpen}
        onToggleSidebar={onToggleSidebar}
        onRefresh={onRefresh}
        refreshing={home.homeLoading || pageRefreshing}
        onToggleTheme={toggleTheme}
        onHome={goHome}
        onSearchOpenItem={nav.openSearchItem}
        searchDisabled={nav.view === "login" || guest}
      />
      {err && !isAuthExpired(err) && nav.view !== "login" && (
        <div className="err global-err">{err}</div>
      )}
      {settingsOpen && (
        <Suspense fallback={null}>
          <SettingsPanel
            onClose={() => setSettingsOpen(false)}
            initialTab={settingsTab}
            settings={settings}
            onSettings={patchSettings}
            onOpenSmartSkip={() => nav.setView("smart-skip")}
            theme={theme}
            loggedIn={!guest}
            onLogin={() => {
              setSettingsOpen(false);
              nav.setView("login");
            }}
            onLogout={handleLogout}
          />
        </Suspense>
      )}
      {feedbackOpen && (
        <Suspense fallback={null}>
          <FeedbackPanel
            page={nav.view}
            onClose={() => setFeedbackOpen(false)}
            items={fb.items}
            listErr={fb.listErr}
            refreshList={fb.refresh}
            unread={fb.unread}
            onTicketRead={fb.markTicketRead}
          />
        </Suspense>
      )}
      {fb.toast && !feedbackOpen && (
        <div className="side-toast fb-toast" role="status">
          {fb.toast}
        </div>
      )}
      {guestAsk && (
        <GuestLoginPrompt
          onClose={() => setGuestAsk(false)}
          onGoLogin={() => {
            setGuestAsk(false);
            nav.setView("login");
          }}
        />
      )}
      {close.closeAsk && (
        <div className="close-ask" onClick={() => close.setCloseAsk(false)}>
          <div className="close-ask-box" onClick={(e) => e.stopPropagation()}>
            <h3>关闭窗口</h3>
            <p>要退出程序，还是最小化到系统托盘继续在后台运行？</p>
            <label className="close-ask-remember">
              <input
                type="checkbox"
                checked={close.rememberClose}
                onChange={(e) => close.setRememberClose(e.target.checked)}
              />
              <span>记住我的选择，下次不再询问</span>
            </label>
            <div className="close-ask-acts">
              <button className="set-btn" onClick={() => close.setCloseAsk(false)}>
                取消
              </button>
              <button
                className="set-btn"
                onClick={() => {
                  close.setCloseAsk(false);
                  if (close.rememberClose) void patchSettings({ exitMode: "tray" });
                  invoke("resolve_close", { action: "hide" }).catch(() => {});
                }}
              >
                最小化到托盘
              </button>
              <button
                className="set-btn danger"
                onClick={() => {
                  close.setCloseAsk(false);
                  if (close.rememberClose) void patchSettings({ exitMode: "exit" });
                  close.exitWithFade();
                }}
              >
                退出程序
              </button>
            </div>
          </div>
        </div>
      )}
      <RefreshContext.Provider value={refreshCtx}>{body}</RefreshContext.Provider>
      <CardActionModalsHost
        state={cardModals.state}
        onRefresh={onRefresh}
        onRemoveContinue={home.handleRemoveContinue}
      />
      <AppToastHost />
      {disclaimerOpen && (
        <Suspense fallback={null}>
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
            onExit={close.exitWithFade}
            onClose={() => setDisclaimerOpen(false)}
          />
        </Suspense>
      )}
      {ALLOW_SELF_UPDATE && updatePrompt && (
        <Suspense fallback={null}>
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
        </Suspense>
      )}
      <Suspense fallback={null}>
        <ChangelogPrompt />
      </Suspense>
      {sponsorOpen && (
        <Suspense fallback={null}>
          <SponsorModal onClose={() => setSponsorOpen(false)} />
        </Suspense>
      )}
      <IntegratedCurtainHost />
    </div>
  );
}

/** 延迟激活闸门：发现页在首次切入前不挂载（免加载发现流与社区 DOM/API），一旦激活首帧即同步挂载并常驻保活。 */
function DiscoverMountGate({ active, children }: { active: boolean; children: ReactNode }) {
  const everActiveRef = useRef(active);
  if (active) everActiveRef.current = true;
  if (!everActiveRef.current) return null;
  return <>{children}</>;
}

export default App;

export function Root() {
  return (
    <AppErrorBoundary>
      <App />
    </AppErrorBoundary>
  );
}
