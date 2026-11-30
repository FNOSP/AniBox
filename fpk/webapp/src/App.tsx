// App.tsx —— fpk 网页端应用壳（1.5.4 UI 对齐桌面端：TitleBar + Sidebar + view-stack + NavCapsule 浮层）。
//
// 与桌面 App.tsx（2085 行集中 state）的差异（计划书阶段 2：集中 state 按页面域重组）：
//   · 壳只保留「跨页共享」的全局态：视图路由 / 主题 / 设置镜像 / 媒体库列表 / 分类计数 / 错误提示；
//   · 页面数据下放到各页面容器（src/pages/*）；
//   · 登录复用 fpk 代理现有机制（Cookie 落 IP + 访问密码门禁，§4.3）；
//   · 桌面壳专属（窗口控制键/拖拽热区）经 platform/window shim 自动 no-op。
import { useCommunityUnread } from "./hooks/useCommunityUnread";
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { invoke } from "./platform";
import { listen } from "./platform/events";
import { TitleBar } from "./components/shell/TitleBar";
import { NavCapsule } from "./components/shell/NavCapsule";
import { LoginGate } from "./components/shell/LoginGate";
import { Sidebar } from "./components/sidebar/Sidebar";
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
import { FavPage, CatPage } from "./pages/BrowsePage";
import { AppToastHost } from "./components/common/AppToastHost";
import { showAppToast } from "./lib/metaApply";
import { useDelayedUnmount } from "./hooks/useDelayedUnmount";
import { classifyError, isAuthExpired, userFacingError } from "./lib/errors";
import { computeUiAlpha } from "./lib/uiOpacity";
import { applyThemeToDocument, readStoredTheme, THEME_STORAGE_KEY } from "./lib/theme";
import { DEFAULT_SETTINGS } from "./lib/settings";
import type { AppSettings, Lib, MediaItem, PersonTarget, PlayTarget } from "./types";
import "./styles/index.css";

// [lc-1615 同构] 网页端视图路由：+ player（网页播放器）+ fav/cat（侧栏收藏/分类浏览）
export type WebView =
  | "home" | "discover" | "lib" | "detail" | "history" | "person" | "player" | "settings" | "search"
  | "fav" | "cat";

export type DetailFrom = "lib" | "discover" | "home" | "history" | "person" | "fav" | "cat";

export function WebApp() {
  const [view, setView] = useState<WebView>("home");
  const [page, setPage] = useState<"home" | "discover">("home");
  const [libs, setLibs] = useState<Lib[]>([]);
  const [detailItem, setDetailItem] = useState<MediaItem | null>(null);
  const [detailFrom, setDetailFrom] = useState<DetailFrom>("home");
  const [personTarget, setPersonTarget] = useState<PersonTarget | null>(null);
  const [playTarget, setPlayTarget] = useState<PlayTarget | null>(null);
  const [livePlay, setLivePlay] = useState<{ title: string; url: string } | null>(null); // [lc-2540] IPTV 直播（platform iptv_play 改派）
  const [err, setErr] = useState("");
  const [booting, setBooting] = useState(true);
  const cUnread = useCommunityUnread(); // [lc-2535] 社区通知未读角标（未登录社区时 hook 内部自会回落 0）
  const [sessionOk, setSessionOk] = useState(false);
  // [lc-2507] 未登录引导屏（替代旧「自动跳旧页登录链」——那会被 Go 侧旧页 302 弹回形成刷新循环）
  const [needLogin, setNeedLogin] = useState(false);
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

  const [disclaimerOpen, setDisclaimerOpen] = useState(() => {
    try {
      return localStorage.getItem(DISCLAIMER_ACK_KEY) !== "1";
    } catch {
      return true;
    }
  });

  /* ── 会话探测（§4.3：SPA 不做登录页）──
     [lc-2507] 未登录不再自动跳旧页（旧页已 302 回 SPA，自动跳=刷新循环），
     改置 needLogin 渲染登录屏。
     [lc-2509] probe 抽成可复用回调：LoginGate 表单登录成功后重探，通过即整屏进应用。 */
  const probeSession = useCallback(() => {
    return invoke<any>("probe_session")
      .then((v) => {
        const data = v?.data ?? v;
        if (data && (data.username || data.guid || data.user)) {
          setSessionOk(true);
          setUsername(String(data.username ?? ""));
          setNeedLogin(false);
          return true;
        }
        // [lc-2531] 未登录：**直接拉起飞牛登录**（旧版「未登录自动跳系统登录页」体验恢复）——
        // 自动跳 fnOS /signin 授权页（登录 NAS 账号 + 点授权 → 回调换 token 免密码）；
        // oauth/start 拿不到授权页时才显示引导屏兜底。
        invoke<{ signin_url?: string }>("webapp_oauth_start")
          .then((r) => {
            if (r?.signin_url) {
              location.href = r.signin_url;
              return;
            }
            setNeedLogin(true);
          })
          .catch(() => setNeedLogin(true));
        return false;
      })
      .catch(() => {
        setErr("无法连接 fpk 服务（bridge 端点不可用），请检查 AniBox fpk 版本");
        showAppToast("无法连接 fpk 服务，请检查 AniBox fpk 版本");
        return false;
      })
      .finally(() => setBooting(false));
  }, []);
  useEffect(() => {
    // [lc-2518] OAuth 回调：/app/fntvplus/oauth/result 302 回来带 ?oauth_code= →
    // 换 token（服务端存）→ 清 URL 参数 → probe 进应用
    const code = new URLSearchParams(location.search).get("oauth_code");
    if (!code) {
      void probeSession();
      return;
    }
    invoke<{ code?: number }>("webapp_login", { oauth_code: code })
      .then((r) => {
        if (r && typeof r.code === "number" && r.code !== 0) {
          showAppToast("授权登录失败，请重试");
        }
      })
      .catch(() => showAppToast("授权登录失败，请重试"))
      .finally(() => {
        try {
          history.replaceState(null, "", location.pathname);
        } catch { /* ignore */ }
        void probeSession();
      });
  }, [probeSession]);

  const reportErr = useCallback((raw: unknown, context?: string) => {
    const kind = classifyError(raw);
    if (kind === "auth-expired") {
      setErr("");
      invoke<any>("probe_session")
        .then((v) => {
          const data = v?.data ?? v;
          if (!(data && (data.username || data.guid || data.user))) {
            setNeedLogin(true);
          }
        })
        .catch(() => {
          setNeedLogin(true);
        });
      return;
    }
    const msg = userFacingError(raw);
    setErr(context ? `${context}：${msg}` : msg);
    showAppToast(context ? `${context}：${msg}` : msg);
  }, []);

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
    fetch("/app/fntvplus/api/status", { credentials: "include" })
      .then((r) => r.json())
      .then((j) => {
        const up = String(j?.upstream ?? "");
        if (up) setServer(up.replace(/^https?:\/\//, "").replace(/\/$/, ""));
      })
      .catch(() => {});
  }, [sessionOk, loadLibs, reportErr]);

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
  const openItem = useCallback(
    (item: MediaItem | any, from?: DetailFrom) => {
      setDetailItem(item);
      setDetailFrom(from ?? (page === "discover" ? "discover" : "home"));
      setView("detail");
    },
    [page],
  );
  const openLib = useCallback((lib: Lib) => {
    setPage("home");
    setView("lib");
    location.hash = `#lib/${lib.guid}`;
  }, []);
  const openCat = useCallback((cat: { key: string; types: string[] }) => {
    setCatTarget(cat);
    setView("cat");
  }, []);
  const openFav = useCallback(() => setView("fav"), []);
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
    setView(detailItem ? "detail" : "home");
  }, [detailItem]);
  const navTo = useCallback((v: "home" | "discover") => {
    setPage(v);
    setView(v);
    if (v === "discover") location.hash = "#discover";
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
      } as PlayTarget);
      setView("player");
    });
    const un2 = listen<{ title: string; url: string }>("webapp-play-live", (e) => {
      // [lc-2540] IPTV 直播：PlaybackManager.startLive 直播 HLS（不经飞牛会话）
      setLivePlay({ title: String(e.payload?.title ?? "直播"), url: String(e.payload?.url ?? "") });
      setView("player");
    });
    return () => {
      un.then((f) => f()).catch(() => {});
      un2.then((f) => f()).catch(() => {});
    };
  }, []);

  // Escape 返回（网页端简化；桌面 focusNav 面向手柄/焦点环）
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== "Escape") return;
      if (view === "person") setView("detail");
      else if (view === "detail") {
        setView(detailFrom === "discover" ? "discover" : detailFrom === "lib" ? "lib" : detailFrom === "history" ? "history" : detailFrom === "fav" ? "fav" : detailFrom === "cat" ? "cat" : "home");
      } else if (view === "player") setView("detail");
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [view, detailFrom]);

  const toastShown = useDelayedUnmount(err !== "");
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
    () => libs.find((l) => location.hash.startsWith(`#lib/${l.guid}`)) ?? null,
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [libs, location.hash],
  );
  const sidebarActive = useMemo(() => {
    if (view === "home") return null;
    if (view === "history") return "_history";
    if (view === "fav") return "_fav";
    if (view === "cat") return "_cat";
    if (view === "lib") return activeLib?.guid ?? null;
    return null;
  }, [view, activeLib]);

  // 顶栏刷新（桌面 ⟳ 语义：页面域监听 anibox-page-refresh 自刷）
  const [refreshing] = useState(false);
  const onRefresh = useCallback(() => {
    try {
      window.dispatchEvent(new CustomEvent("anibox-page-refresh"));
    } catch {
      /* ignore */
    }
  }, []);

  const detailItemNonNull = detailItem as MediaItem | null;

  // [lc-2507/2509] 未登录：整屏替换为登录屏（内建账号密码表单，登录成功重探即进应用）
  if (needLogin) {
    return <LoginGate onSuccess={() => void probeSession()} />;
  }

  return (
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
        feedbackUnread={0}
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
          setView("settings");
        }}
        onOpenAccount={() => {
          closeSidebar();
          setView("settings");
        }}
        onOpenFeedback={() => {
          closeSidebar();
          showAppToast("反馈请到桌面端或 GitHub 仓库提交");
        }}
        onOpenHistory={() => {
          closeSidebar();
          setView("history");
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
        {view === "fav" && (
          <FavPage reportErr={reportErr} onOpenItem={(it) => openItem(it, "fav")} />
        )}
        {view === "cat" && catTarget && (
          <CatPage cat={catTarget} reportErr={reportErr} onOpenItem={(it) => openItem(it, "cat")} />
        )}
        {view === "detail" && detailItemNonNull && (
          <DetailView
            base={detailItemNonNull as any}
            onBack={() => {
              setView(detailFrom === "discover" ? "discover" : detailFrom === "lib" ? "lib" : detailFrom === "history" ? "history" : detailFrom === "fav" ? "fav" : detailFrom === "cat" ? "cat" : "home");
            }}
            onOpenPerson={openPerson}
            onOpenTmdb={(tmdbId: number, title: string, year: string, mediaType: "tv" | "movie") =>
              openItem({ guid: String(tmdbId), title, type: mediaType === "movie" ? "Movie" : "TV", tmdb_id: tmdbId } as any)
            }
          />
        )}
        {view === "discover" && (
          <DiscoverView
            active
            guest={false}
            communityUnread={cUnread}
            onOpenDetail={(it: any) => openItem(it as any, "discover")}
            onOpenBgm={(it: any) => openItem(it as any, "discover")}
            onOpenLib={(it: any) => openItem(it as any, "discover")}
            onRequireLogin={() => {}}
          />
        )}
        {view === "history" && (
          <WatchHistoryView onBack={() => navTo("home")} onOpenItem={(it) => openItem(it as any, "history")} />
        )}
        {view === "search" && (
          <SearchPage
            reportErr={reportErr}
            onOpenItem={(it) => openItem(it, page === "discover" ? "discover" : "home")}
            onClose={() => navTo(page)}
          />
        )}
        {view === "settings" && (
          <SettingsPage settings={settings} patchSettings={patchSettings} />
        )}
        {view === "person" && personTarget && (
          <PersonPage
            target={personTarget}
            onBack={() => setView("detail")}
            onOpenWork={(work: any) => openItem(work, "person")}
          />
        )}
        {view === "player" && (playTarget || livePlay) && (
          <PlayerPage
            target={playTarget ?? ({ guid: "__iptv__", title: livePlay?.title ?? "直播" } as PlayTarget)}
            liveUrl={livePlay?.url}
            onBack={closePlayer}
            reportErr={reportErr}
            onOpenItem={(it) => openItem(it, detailFrom)}
          />
        )}
      </div>
      </div>
      {toastShown && <AppToastHost />}
      {disclaimerOpen && (
        <DisclaimerModal
          variant="first"
          onAgree={() => setDisclaimerOpen(false)}
          onClose={() => setDisclaimerOpen(false)}
        />
      )}
    </div>
  );
}
