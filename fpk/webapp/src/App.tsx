// App.tsx —— fpk 网页端应用壳。
//
// 与桌面 App.tsx（2085 行集中 state）的差异（计划书阶段 2：集中 state 按页面域重组）：
//   · 壳只保留「跨页共享」的全局态：视图路由 / 主题 / 设置镜像 / 媒体库列表 / 错误提示；
//   · 页面数据（轮播 / 库横排 / 详情 / 搜索结果）下放到各页面容器（src/pages/*）；
//   · 登录复用 fpk 代理现有机制（Cookie 落 IP + 访问密码门禁，计划书 §4.3）：
//     启动 probe_session 探活，失败时跳现有飞牛登录页（SPA 不做登录页）；
//   · 桌面壳专属（TitleBar/NavCapsule/更新器/关闭询问）不进网页端。
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { invoke } from "./platform";
import { listen } from "./platform/events";
import { DetailView } from "./components/detail/DetailView";
import { DiscoverView } from "./components/discover/DiscoverView";
import { WatchHistoryView } from "./components/history/WatchHistoryView";
import { PersonPage } from "./components/person/PersonPage";
import { DisclaimerModal } from "./components/disclaimer/DisclaimerModal";
import { DISCLAIMER_ACK_KEY } from "./components/disclaimer/DisclaimerText";
import { PlayerPage } from "./player/PlayerPage";
import { HomePage } from "./pages/HomePage";
import { LibraryPage } from "./pages/LibraryPage";
import { SearchPage } from "./pages/SearchPage";
import { SettingsPage } from "./pages/SettingsPage";
import { AppToastHost } from "./components/common/AppToastHost";
import { showAppToast } from "./lib/metaApply";
import { useDelayedUnmount } from "./hooks/useDelayedUnmount";
import { classifyError, isAuthExpired, userFacingError } from "./lib/errors";
import { computeUiAlpha } from "./lib/uiOpacity";
import { applyThemeToDocument, readStoredTheme, THEME_STORAGE_KEY } from "./lib/theme";
import { DEFAULT_SETTINGS } from "./lib/settings";
import { prefersReducedMotion } from "./lib/motion";
import type { AppSettings, Lib, MediaItem, PersonTarget, PlayTarget } from "./types";
import "./styles/index.css";

// [lc-1615 同构] 网页端视图路由：+ player（网页播放器）；- login（SPA 不做登录页，未登录跳飞牛原生登录）
export type WebView =
  | "home" | "discover" | "lib" | "detail" | "history" | "person" | "player" | "settings" | "search";

// detail 进来源（返回键目标），与桌面 detailFrom 同语义
export type DetailFrom = "lib" | "discover" | "home" | "history" | "person";

export function WebApp() {
  const [view, setView] = useState<WebView>("home");
  const [page, setPage] = useState<"home" | "discover">("home");
  const [libs, setLibs] = useState<Lib[]>([]);
  const [detailItem, setDetailItem] = useState<MediaItem | null>(null);
  const [detailFrom, setDetailFrom] = useState<DetailFrom>("home");
  const [personTarget, setPersonTarget] = useState<PersonTarget | null>(null);
  const [playTarget, setPlayTarget] = useState<PlayTarget | null>(null);
  const [err, setErr] = useState("");
  const [booting, setBooting] = useState(true);
  const [sessionOk, setSessionOk] = useState(false);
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
  // UI 不透明度（桌面锁死 85：侧栏 +4%）
  useLayoutEffect(() => {
    const { surface, sidebar } = computeUiAlpha();
    const root = document.documentElement;
    root.style.setProperty("--ui-surface-alpha", `${surface}%`);
    root.style.setProperty("--ui-sidebar-alpha", `${sidebar}%`);
  }, []);

  // 设置镜像（页面域重组：壳只留 theme 相关 + 首页轮播样式 + 启动页；其余归 SettingsPage）
  const [settings, setSettings] = useState<AppSettings>(() => {
    let cached: Partial<AppSettings> = {};
    try {
      const raw = localStorage.getItem("fntv-settings");
      if (raw) cached = JSON.parse(raw) as Partial<AppSettings>;
    } catch {
      /* ignore */
    }
    return { ...DEFAULT_SETTINGS, ...cached };
  });
  useEffect(() => {
    invoke<AppSettings>("get_settings")
      .then((s) => {
        if (!s) return;
        const next = { ...s, launchPage: s.launchPage === "discover" ? "discover" : "home" } as AppSettings;
        setSettings((prev) => ({ ...prev, ...next }));
        try {
          localStorage.setItem("fntv-settings", JSON.stringify(next));
        } catch {
          /* ignore */
        }
      })
      .catch(() => {});
  }, []);
  const patchSettings = useCallback(async (patch: Partial<AppSettings>) => {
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

  // 免责声明闸门（与桌面同键）
  const [disclaimerOpen, setDisclaimerOpen] = useState(() => {
    try {
      return localStorage.getItem(DISCLAIMER_ACK_KEY) !== "1";
    } catch {
      return true;
    }
  });

  /* ── 会话探测（§4.3：SPA 不做登录页）──
     probe_session（user/info 轻探）成功 → 正常进应用；失败 → 跳飞牛原生登录页
     （/v/ 旧注入版承载，登录完成后浏览器 Cookie 已落，回来刷新即入）。 */
  useEffect(() => {
    invoke<any>("probe_session")
      .then((v) => {
        const data = v?.data ?? v;
        if (data && (data.username || data.guid || data.user)) {
          setSessionOk(true);
        } else {
          // 会话无效：跳飞牛登录页（带回来跳转）
          location.href = "/v/index.html?redirect=" + encodeURIComponent("/app/fntvplus/web/");
        }
      })
      .catch(() => {
        // bridge 不可达（老版本后端 / 网络故障）：留在页面给错误提示
        setErr("无法连接 fpk 服务（bridge 端点不可用），请检查 AniBox fpk 版本");
      })
      .finally(() => setBooting(false));
  }, []);

  /* ── 错误归类（对齐桌面 reportErr：会话失效静默处理，网络类翻人话）── */
  const reportErr = useCallback((raw: unknown, context?: string) => {
    const kind = classifyError(raw);
    if (kind === "auth-expired") {
      setErr("");
      // 会话失效：探活 → 通过则继续；失败跳飞牛登录页
      invoke<any>("probe_session")
        .then((v) => {
          const data = v?.data ?? v;
          if (!(data && (data.username || data.guid || data.user))) {
            location.href = "/v/index.html?redirect=" + encodeURIComponent("/app/fntvplus/web/");
          }
        })
        .catch(() => {
          location.href = "/v/index.html?redirect=" + encodeURIComponent("/app/fntvplus/web/");
        });
      return;
    }
    const msg = userFacingError(raw);
    setErr(context ? `${context}：${msg}` : msg);
    showAppToast(context ? `${context}：${msg}` : msg);
  }, []);

  // 媒体库列表（壳级：首页/库页/侧栏共用；页面域重组后仍是全局数据）
  const loadLibs = useCallback(async (): Promise<Lib[]> => {
    const data = await invoke<any>("get_media_libs");
    const arr = Array.isArray(data) ? data : (data?.data ?? []);
    const list = Array.isArray(arr) ? arr : [];
    setLibs(list);
    return list;
  }, []);

  useEffect(() => {
    if (!sessionOk) return;
    loadLibs().catch((e) => reportErr(e, "加载媒体库失败"));
  }, [sessionOk, loadLibs, reportErr]);

  /* ── 视图导航 ── */
  const openItem = useCallback(
    (item: MediaItem | any, from?: DetailFrom) => {
      setDetailItem(item);
      setDetailFrom(from ?? page === "discover" ? "discover" : "home");
      setView("detail");
    },
    [page],
  );
  const openLib = useCallback((lib: Lib) => {
    setPage("home");
    setView("lib");
    // 目标库 guid 经 URL hash 传给库页（页面域自持 state）
    location.hash = `#lib/${lib.guid}`;
  }, []);
  const openPerson = useCallback((t: PersonTarget) => {
    setPersonTarget(t);
    setView("person");
  }, []);
  const openPlayer = useCallback((t: PlayTarget) => {
    setPlayTarget(t);
    setView("player");
  }, []);
  const closePlayer = useCallback(() => {
    setPlayTarget(null);
    setView("detail");
  }, []);

  // 侧栏（网页端复用桌面 Sidebar 组件的页面导航部分；桌面壳按钮裁剪）
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const closeSidebar = () => setSidebarOpen(false);

  // 键盘导航：Escape 返回上一视图（网页端简化；桌面 focusNav 面向手柄/焦点环，网页端不引）
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== "Escape") return;
      if (view === "person") setView("detail");
      else if (view === "detail") setView(detailFrom === "discover" ? "discover" : detailFrom === "lib" ? "lib" : detailFrom === "history" ? "history" : "home");
      else if (view === "player") setView("detail");
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [view, detailFrom]);

  // 全局 toast 宿主（best-effort 提醒）
  const toastOpen = useDelayedUnmount(err !== "");
  useEffect(() => {
    if (!err) return;
    const t = window.setTimeout(() => setErr(""), 6000);
    return () => window.clearTimeout(t);
  }, [err]);

  // 桌面 play_item 命令的网页端承接（platform 层改派）：导航到网页播放器。
  // 标题取当前详情条目（DetailView 的播放按钮都在详情页内）。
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
        ...(it ? {} : {}),
      } as PlayTarget);
      setView("player");
    });
    return () => {
      un.then((f) => f()).catch(() => {});
    };
  }, []);

  // 「继续观看」刷新信号（播放器上报后 emit，壳级转发给 HomePage 通过事件总线）
  useEffect(() => {
    const un = listen("watch-progress", () => {
      emitPageEvent("watch-progress");
    });
    return () => {
      un.then((f) => f()).catch(() => {});
    };
  }, []);

  const refreshTick = useMemo(() => ({ bump: () => emitPageEvent("refresh") }), []);

  const navTo = useCallback((v: "home" | "discover") => {
    setPage(v);
    setView(v);
    if (v === "discover") location.hash = "#discover";
  }, []);

  return (
    <div className={`app-shell${prefersReducedMotion() ? "" : ""}`}>
      {booting ? (
        <div className="boot-splash">AniBox</div>
      ) : (
        <>
          <WebTopbar
            view={view}
            page={page}
            onNav={navTo}
            onToggleSidebar={() => setSidebarOpen((v) => !v)}
            onOpenSearch={() => setView("search")}
            onOpenSettings={() => setView("settings")}
            theme={theme}
            onToggleTheme={() => setTheme((t) => (t === "dark" ? "light" : "dark"))}
          />
          <SidebarNav
            open={sidebarOpen}
            onClose={closeSidebar}
            view={view}
            page={page}
            libs={libs}
            onNav={(v) => {
              navTo(v === "home" ? "home" : v === "discover" ? "discover" : (v as any));
              closeSidebar();
            }}
            onOpenLib={(lib) => {
              openLib(lib);
              closeSidebar();
            }}
            onOpenHistory={() => {
              setView("history");
              closeSidebar();
            }}
            onOpenSettings={() => {
              setView("settings");
              closeSidebar();
            }}
          />
          <main className="web-content">
            {view === "home" && (
              <HomePage
                libs={libs}
                settings={settings}
                reportErr={reportErr}
                onOpenItem={openItem}
                onOpenLib={openLib}
                onPlay={openPlayer}
                onOpenPerson={openPerson}
                onOpenSettings={() => setView("settings")}
                onLoadLibs={loadLibs}
              />
            )}
            {view === "lib" && (
              <LibraryPage
                libs={libs}
                reportErr={reportErr}
                onOpenItem={(it) => openItem(it, "lib")}
                onPlay={openPlayer}
                onOpenPerson={openPerson}
              />
            )}
            {view === "detail" && detailItem && (
              <DetailViewLite
                item={detailItem}
                from={detailFrom}
                reportErr={reportErr}
                onBack={() => {
                  setView(detailFrom === "discover" ? "discover" : detailFrom === "lib" ? "lib" : detailFrom === "history" ? "history" : "home");
                }}
                onOpenPerson={openPerson}
                onPlay={openPlayer}
                onOpenItem={(it) => openItem(it, detailFrom)}
                onOpenSettings={() => setView("settings")}
              />
            )}
            {view === "discover" && (
              <DiscoverPage
                reportErr={reportErr}
                onOpenItem={(it) => openItem(it, "discover")}
                onPlay={openPlayer}
                onOpenPerson={openPerson}
                onOpenSettings={() => setView("settings")}
              />
            )}
            {view === "history" && (
              <HistoryPage
                reportErr={reportErr}
                onOpenItem={(it) => openItem(it, "history")}
                onPlay={openPlayer}
              />
            )}
            {view === "search" && (
              <SearchPage
                reportErr={reportErr}
                onOpenItem={(it) => openItem(it, page === "discover" ? "discover" : "home")}
                onClose={() => setView(page)}
              />
            )}
            {view === "settings" && (
              <SettingsPage settings={settings} patchSettings={patchSettings} onClose={() => setView(page)} />
            )}
            {view === "person" && personTarget && (
              <PersonPage
                target={personTarget}
                onBack={() => setView("detail")}
                onOpenWork={(work: any) => openItem(work, "person")}
              />
            )}
            {view === "player" && playTarget && (
              <PlayerPage
                target={playTarget}
                onBack={closePlayer}
                reportErr={reportErr}
                onOpenItem={(it) => openItem(it, detailFrom)}
              />
            )}
          </main>
          <AppToastHost />
          {disclaimerOpen && <DisclaimerModal variant="first" onAgree={() => setDisclaimerOpen(false)} onClose={() => setDisclaimerOpen(false)} />}
        </>
      )}
    </div>
  );
}

/* ── 页面间事件总线（壳 → 页面，轻量窗口事件）── */
function emitPageEvent(name: string): void {
  try {
    window.dispatchEvent(new CustomEvent(`anibox-page-${name}`));
  } catch {
    /* ignore */
  }
}

/* ── 顶栏（网页端自写：桌面 TitleBar 含窗口控制键，不拷贝）── */
function WebTopbar({
  view,
  page,
  onNav,
  onToggleSidebar,
  onOpenSearch,
  onOpenSettings,
  theme,
  onToggleTheme,
}: {
  view: WebView;
  page: "home" | "discover";
  onNav: (v: "home" | "discover") => void;
  onToggleSidebar: () => void;
  onOpenSearch: () => void;
  onOpenSettings: () => void;
  theme: "light" | "dark";
  onToggleTheme: () => void;
}) {
  return (
    <header className="web-topbar">
      <button type="button" className="tb-btn" data-sidebar-toggle title="导航" onClick={onToggleSidebar}>
        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round">
          <path d="M3 6h18M3 12h18M3 18h18" />
        </svg>
      </button>
      <div className="tb-page-capsule">
        <button
          type="button"
          className={`tb-capsule-face${page === "home" ? " on" : ""}`}
          onClick={() => onNav("home")}
        >
          首页
        </button>
        <button
          type="button"
          className={`tb-capsule-face${page === "discover" ? " on" : ""}`}
          onClick={() => onNav("discover")}
        >
          发现
        </button>
      </div>
      <div className="tb-spring" />
      {view !== "search" && (
        <button type="button" className="tb-btn" title="搜索" onClick={onOpenSearch}>
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round">
            <circle cx="11" cy="11" r="7" />
            <path d="m20 20-3.5-3.5" />
          </svg>
        </button>
      )}
      <button type="button" className="tb-btn" title="切换主题" onClick={onToggleTheme}>
        {theme === "dark" ? "☀" : "☾"}
      </button>
      <button type="button" className="tb-btn" title="设置" onClick={onOpenSettings}>
        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round">
          <circle cx="12" cy="12" r="3" />
          <path d="M19.4 15a1.7 1.7 0 0 0 .34 1.87l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.7 1.7 0 0 0-1.87-.34 1.7 1.7 0 0 0-1 1.55V21a2 2 0 1 1-4 0v-.09a1.7 1.7 0 0 0-1.11-1.55 1.7 1.7 0 0 0-1.87.34l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.7 1.7 0 0 0 .34-1.87 1.7 1.7 0 0 0-1.55-1H3a2 2 0 1 1 0-4h.09A1.7 1.7 0 0 0 4.64 8.9a1.7 1.7 0 0 0-.34-1.87l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.7 1.7 0 0 0 1.87.34h.08a1.7 1.7 0 0 0 1-1.55V3a2 2 0 1 1 4 0v.09a1.7 1.7 0 0 0 1 1.55 1.7 1.7 0 0 0 1.87-.34l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.7 1.7 0 0 0-.34 1.87v.08a1.7 1.7 0 0 0 1.55 1H21a2 2 0 1 1 0 4h-.09a1.7 1.7 0 0 0-1.51 1Z" />
        </svg>
      </button>
    </header>
  );
}

/* ── 侧栏（桌面 Sidebar 的导航子集；社区/云盘/JavHub 入口为裁剪项不渲染）── */
function SidebarNav({
  open,
  onClose,
  libs,
  onNav,
  onOpenLib,
  onOpenHistory,
  onOpenSettings,
}: {
  open: boolean;
  onClose: () => void;
  view: WebView;
  page: "home" | "discover";
  libs: Lib[];
  onNav: (v: string) => void;
  onOpenLib: (lib: Lib) => void;
  onOpenHistory: () => void;
  onOpenSettings: () => void;
}) {
  // useDelayedUnmount 返回 [mounted, closing] 元组——此前误当布尔用导致 scrim 常驻
  // 盖住整个内容区（真手势点击全被拦，真机验收 round-10 命中测试实锤）。
  const [shown] = useDelayedUnmount(open);
  if (!shown) return null;
  return (
    <>
      <div className="sidebar-scrim" onClick={onClose} />
      <aside className={`sidebar${open ? " open" : ""}`}>
        <nav className="sidebar-nav">
          <button type="button" className="snav-row" onClick={() => onNav("home")}>首页</button>
          <button type="button" className="snav-row" onClick={() => onNav("discover")}>发现</button>
          <div className="snav-sep" />
          {libs.map((lib) => (
            <button key={lib.guid} type="button" className="snav-row snav-lib" onClick={() => onOpenLib(lib)}>
              {lib.title}
            </button>
          ))}
          <div className="snav-sep" />
          <button type="button" className="snav-row" onClick={onOpenHistory}>观影记录</button>
          <button type="button" className="snav-row" onClick={onOpenSettings}>设置</button>
        </nav>
      </aside>
    </>
  );
}

/* ── 详情页容器：桌面 DetailView 是重 props 组件，这里给最小 props 面 ── */
function DetailViewLite({
  item,
  from,
  reportErr,
  onBack,
  onOpenPerson,
  onPlay,
  onOpenItem,
  onOpenSettings,
}: {
  item: MediaItem;
  from: DetailFrom;
  reportErr: (e: unknown, ctx?: string) => void;
  onBack: () => void;
  onOpenPerson: (t: PersonTarget) => void;
  onPlay: (t: PlayTarget) => void;
  onOpenItem: (it: MediaItem) => void;
  onOpenSettings: () => void;
}) {
  return (
    <DetailHost
      item={item}
      from={from}
      reportErr={reportErr}
      onBack={onBack}
      onOpenPerson={onOpenPerson}
      onPlay={onPlay}
      onOpenItem={onOpenItem}
      onOpenSettings={onOpenSettings}
    />
  );
}

// DetailHost：详情页数据编排（页面域）。桌面 DetailView 的 props 契约见 components/detail/DetailView.tsx。
// 网页端第一版给 DetailView 传「核心可渲染面」的 props；未覆盖的桌面 props 用安全缺省。
import { getItemDetailData } from "./api/detailData";

function DetailHost({
  item,
  reportErr,
  onBack,
  onOpenPerson,
  onOpenItem,
}: {
  item: MediaItem;
  from: DetailFrom;
  reportErr: (e: unknown, ctx?: string) => void;
  onBack: () => void;
  onOpenPerson: (t: PersonTarget) => void;
  onPlay: (t: PlayTarget) => void;
  onOpenItem: (it: MediaItem) => void;
  onOpenSettings: () => void;
}) {
  const [detail, setDetail] = useState<any>(null);
  useEffect(() => {
    let dead = false;
    setDetail(null);
    getItemDetailData(item.guid)
      .then((d) => {
        if (!dead) setDetail(d);
      })
      .catch((e) => reportErr(e, "加载详情失败"));
    return () => {
      dead = true;
    };
  }, [item.guid, reportErr]);

  // 详情页数据面（detail = item/detail 响应）；DetailView 内部自己拉季/集。
  return (
    <DetailView
      base={(detail ?? item) as any}
      onBack={onBack}
      onOpenPerson={onOpenPerson}
      onOpenTmdb={(tmdbId: number, title: string, year: string, mediaType: "tv" | "movie") =>
        onOpenItem({ guid: String(tmdbId), title, type: mediaType === "movie" ? "Movie" : "TV", tmdb_id: tmdbId } as any)
      }
    />
  );
}

/* ── 发现页容器（页面域）── */
function DiscoverPage({
  reportErr,
  onOpenItem,
  onPlay,
  onOpenPerson,
  onOpenSettings,
}: {
  reportErr: (e: unknown, ctx?: string) => void;
  onOpenItem: (it: MediaItem) => void;
  onPlay: (t: PlayTarget) => void;
  onOpenPerson: (t: PersonTarget) => void;
  onOpenSettings: () => void;
}) {
  return (
    <DiscoverView
      active
      guest={false}
      communityUnread={0}
      onOpenDetail={(it: any) => onOpenItem(it as any)}
      onOpenBgm={(it: any) => onOpenItem(it as any)}
      onOpenLib={(it: any) => onOpenItem(it as any)}
      onRequireLogin={() => {}}
    />
  );
}

/* ── 观影记录容器 ── */
function HistoryPage({
  onOpenItem,
}: {
  reportErr: (e: unknown, ctx?: string) => void;
  onOpenItem: (it: MediaItem) => void;
  onPlay: (t: PlayTarget) => void;
}) {
  const setViewHome = () => (location.hash = "#home");
  return <WatchHistoryView onBack={() => setViewHome()} onOpenItem={onOpenItem as any} />;
}
