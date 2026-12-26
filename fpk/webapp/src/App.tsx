// App.tsx —— fpk 网页端应用壳（高内聚分层装配 + 路由级 React.lazy 按需分包）。
//
// 分层职责：
//   · useAppSession        认证探测、登出、媒体库/侧栏计数、免责声明、静默更新检测
//   · useAppSettings       主题、设置持久化、html.perf 性能模式、大屏缩放、命令式动态海报环境光
//   · useAppNavigation     视图路由、详情/演员/分类/播放器跳转、Escape 返回
//   · useRefreshController 顶栏刷新脉冲与子页忙态汇总
//   · AppModalsHost        全部全局弹层（设置/反馈/赞助/元数据编辑/删除等）懒加载隔离

import { Suspense, lazy, useCallback, useEffect, useState } from "react";
import { useCommunityUnread } from "./hooks/useCommunityUnread";
import { useFeedbackUnread } from "./hooks/useFeedbackUnread";
import { useAppSession } from "./hooks/useAppSession";
import { useAppSettings } from "./hooks/useAppSettings";
import { useAppNavigation } from "./hooks/useAppNavigation";
import { useRefreshController } from "./hooks/useRefreshController";
import { useDelayedUnmount } from "./hooks/useDelayedUnmount";
import { RefreshContext } from "./hooks/useRefresh";
import { listen } from "./platform/events";
import { TitleBar } from "./components/shell/TitleBar";
import { NavCapsule } from "./components/shell/NavCapsule";
import { LoginGate } from "./components/shell/LoginGate";
import { AppModalsHost } from "./components/shell/AppModalsHost";
import { Sidebar } from "./components/sidebar/Sidebar";
import { HomePage } from "./pages/HomePage";
import { AppToastHost } from "./components/common/AppToastHost";
import type { MetaTarget } from "./components/detail/MetaEditModal";
import type { DeleteMediaTarget } from "./components/common/DeleteMediaModal";
import type { SettingsTabKey } from "./pages/SettingsPage";
import { detectIsAnime } from "./components/detail/bgmMeta";
import { showAppToast } from "./lib/metaApply";
import type { MediaItem, PlayTarget } from "./types";

// 路由级按需分包：首屏仅加载壳 + 首页，播放器/详情/发现/设置/历史等重型视图全部懒加载
const PlayerPage = lazy(() =>
  import("./player/PlayerPage").then((m) => ({ default: m.PlayerPage })),
);
const DetailView = lazy(() =>
  import("./components/detail/DetailView").then((m) => ({ default: m.DetailView })),
);
const DiscoverView = lazy(() =>
  import("./components/discover/DiscoverView").then((m) => ({ default: m.DiscoverView })),
);
const WatchHistoryView = lazy(() =>
  import("./components/history/WatchHistoryView").then((m) => ({ default: m.WatchHistoryView })),
);
const PersonPage = lazy(() =>
  import("./components/person/PersonPage").then((m) => ({ default: m.PersonPage })),
);
const LibraryPage = lazy(() =>
  import("./pages/LibraryPage").then((m) => ({ default: m.LibraryPage })),
);
const LibView = lazy(() =>
  import("./components/library/LibView").then((m) => ({ default: m.LibView })),
);
const SearchPage = lazy(() =>
  import("./pages/SearchPage").then((m) => ({ default: m.SearchPage })),
);
const SmartSkipPage = lazy(() =>
  import("./pages/SmartSkipPage").then((m) => ({ default: m.SmartSkipPage })),
);
const FavPage = lazy(() =>
  import("./pages/BrowsePage").then((m) => ({ default: m.FavPage })),
);
const DisclaimerModal = lazy(() =>
  import("./components/disclaimer/DisclaimerModal").then((m) => ({ default: m.DisclaimerModal })),
);

export type WebView =
  | "home" | "discover" | "lib" | "detail" | "history" | "person" | "player" | "settings" | "search"
  | "fav" | "cat" | "smart-skip";

export type DetailFrom = "lib" | "discover" | "home" | "history" | "person" | "fav" | "cat";

function ViewLoadingFallback() {
  return (
    <div className="app-booting" style={{ minHeight: "40vh" }}>
      <div className="boot-splash">加载中…</div>
    </div>
  );
}

export function WebApp() {
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [settingsInitialTab, setSettingsInitialTab] = useState<SettingsTabKey | undefined>(undefined);
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const [feedbackOpen, setFeedbackOpen] = useState(false);
  const [sponsorOpen, setSponsorOpen] = useState(false);
  const [posterMetaTarget, setPosterMetaTarget] = useState<MetaTarget | null>(null);
  const [refreshMetaItem, setRefreshMetaItem] = useState<MediaItem | null>(null);
  const [unscrapTarget, setUnscrapTarget] = useState<MediaItem | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<DeleteMediaTarget | null>(null);

  const closeSidebar = useCallback(() => setSidebarOpen(false), []);
  const toggleSidebar = useCallback(() => setSidebarOpen((v) => !v), []);
  const openSettings = useCallback((tab?: SettingsTabKey) => {
    setSettingsInitialTab(typeof tab === "string" ? tab : undefined);
    setSettingsOpen(true);
  }, []);
  const closeSettings = useCallback(() => setSettingsOpen(false), []);

  // 动态回调占位：resetLocalAppearance 在 useAppSettings 创建后通过 ref 接管
  const resetAppearanceRef = { current: () => {} };
  const session = useAppSession({
    onInstallReset: () => resetAppearanceRef.current(),
  });

  const nav = useAppNavigation({
    libs: session.libs,
    settingsOpen,
    closeSettings,
  });

  const inPlayer = nav.view === "player" && !!(nav.playTarget || nav.livePlay || nav.duanjuPlay);
  const appSettings = useAppSettings({
    sessionOk: session.sessionOk,
    view: nav.view,
    inPlayer,
  });
  resetAppearanceRef.current = appSettings.resetLocalAppearance;

  const refresh = useRefreshController({
    view: nav.view,
    onTriggerRefresh: session.refreshSidebarCounts,
  });

  const cUnread = useCommunityUnread();
  const fbUnread = useFeedbackUnread(feedbackOpen);
  useEffect(() => {
    if (fbUnread.toast) showAppToast(fbUnread.toast);
  }, [fbUnread.toast]);

  // 「继续观看」刷新信号统一转发（仅由 App 转发至 window 事件，页面侧统一监听单一通道避免双触发）
  useEffect(() => {
    let disposed = false;
    let un: (() => void) | undefined;
    void listen("watch-progress", () => {
      try {
        window.dispatchEvent(new CustomEvent("anibox-page-watch-progress"));
      } catch {
        /* ignore */
      }
    }).then((f) => {
      if (disposed) f();
      else un = f;
    });
    return () => {
      disposed = true;
      un?.();
    };
  }, []);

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
  const posterRefreshMeta = useCallback((item: MediaItem) => setRefreshMetaItem(item), []);
  const posterUnscrapMeta = useCallback((item: MediaItem) => setUnscrapTarget(item), []);

  const [detailMounted, detailClosing] = useDelayedUnmount(nav.view === "detail" && !!nav.detailItem);
  const [libMounted, libClosing] = useDelayedUnmount(nav.view === "lib");
  const [favMounted, favClosing] = useDelayedUnmount(nav.view === "fav");
  const [catMounted, catClosing] = useDelayedUnmount(nav.view === "cat" && !!nav.catTarget);
  const [discoverMounted, discoverClosing] = useDelayedUnmount(nav.view === "discover");
  const [historyMounted, historyClosing] = useDelayedUnmount(nav.view === "history");
  const [searchMounted, searchClosing] = useDelayedUnmount(nav.view === "search");
  const [settingsMounted, settingsClosing] = useDelayedUnmount(settingsOpen);
  const [smartSkipMounted, smartSkipClosing] = useDelayedUnmount(nav.view === "smart-skip");
  const [personMounted, personClosing] = useDelayedUnmount(nav.view === "person" && !!nav.personTarget);

  const handleHomeNav = useCallback(() => nav.navTo("home"), [nav.navTo]);
  const handleSearchOpenItem = useCallback(
    (item: MediaItem) => nav.openItem(item, nav.page === "discover" ? "discover" : "home"),
    [nav.openItem, nav.page],
  );
  const handleOpenLibItem = useCallback((it: MediaItem) => nav.openItem(it, "lib"), [nav.openItem]);
  const handleOpenFavItem = useCallback((it: MediaItem) => nav.openItem(it, "fav"), [nav.openItem]);
  const handleOpenCatItem = useCallback((it: MediaItem) => nav.openItem(it, "cat"), [nav.openItem]);
  const handleOpenHistoryItem = useCallback((it: any) => nav.openItem(it, "history"), [nav.openItem]);
  const handleBackFromLib = useCallback(() => {
    nav.setLibFolder(null);
    nav.navTo("home");
  }, [nav.setLibFolder, nav.navTo]);
  const handleOpenWebrsSettings = useCallback(() => openSettings("webrs-engine"), [openSettings]);
  const handleBackToPage = useCallback(() => nav.navTo(nav.page), [nav.navTo, nav.page]);

  if (session.needLogin) {
    return (
      <LoginGate
        gateway={session.gatewayUser}
        initialError={session.loginErr}
        onSuccess={() => void session.probeSession()}
      />
    );
  }

  if (session.booting || !session.sessionOk) {
    return (
      <div className="app-shell app-booting">
        <div className="boot-splash">加载中…</div>
      </div>
    );
  }

  if (inPlayer) {
    const curDjEp = nav.duanjuPlay
      ? nav.duanjuPlay.episodes[nav.duanjuPlay.initialIndex] ?? nav.duanjuPlay.episodes[0]
      : null;
    const effectiveTarget =
      nav.playTarget ??
      (nav.duanjuPlay && curDjEp
        ? ({
            guid: curDjEp.guid,
            title: curDjEp.title,
            tvTitle: nav.duanjuPlay.seriesTitle,
          } as PlayTarget)
        : ({ guid: "__iptv__", title: nav.livePlay?.title ?? "直播" } as PlayTarget));
    return (
      <div className={`app-shell app-shell-player${nav.playerExiting ? " is-exiting" : ""}`}>
        <Suspense fallback={<ViewLoadingFallback />}>
          <PlayerPage
            target={effectiveTarget}
            liveUrl={nav.livePlay?.url}
            directPlaylist={nav.duanjuPlay ?? undefined}
            onBack={nav.closePlayer}
            reportErr={session.reportErr}
            onOpenItem={(it) => nav.openItem(it, nav.detailFrom)}
          />
          {session.disclaimerOpen && (
            <DisclaimerModal
              variant="first"
              onAgree={session.handleDisclaimerAgree}
              onExit={session.handleDisclaimerExit}
              onClose={session.handleDisclaimerAgree}
            />
          )}
        </Suspense>
        <AppToastHost />
      </div>
    );
  }

  return (
    <RefreshContext.Provider value={refresh.refreshCtx}>
      <div className="app-shell">
        <AppToastHost />
        <TitleBar
          title="AniBox"
          nav
          page={nav.page}
          sidebarOpen={sidebarOpen}
          onToggleSidebar={toggleSidebar}
          onRefresh={refresh.onRefresh}
          refreshing={refresh.refreshing}
          onToggleTheme={appSettings.toggleTheme}
          onHome={handleHomeNav}
          onSearchOpenItem={handleSearchOpenItem}
          searchDisabled={false}
        />
        <div className="main-row">
          {sidebarOpen && (
            <div className="sidebar-scrim" aria-hidden="true" onClick={closeSidebar} />
          )}
          <Sidebar
            rootRef={null}
            activeGuid={nav.sidebarActive as string | null}
            collapsed={!sidebarOpen}
            username={session.username}
            server={session.server}
            sum={session.sum}
            favTotal={session.favTotal}
            feedbackUnread={fbUnread.badge}
            onOpenFav={() => {
              closeSidebar();
              nav.openFav();
            }}
            onOpenCat={(cat) => {
              closeSidebar();
              nav.openCat(cat);
            }}
            onHome={() => {
              closeSidebar();
              nav.navTo("home");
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
              nav.setView("history");
            }}
            onOpenSmartSkip={() => {
              closeSidebar();
              nav.setView("smart-skip");
            }}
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
            {(nav.view === "home" || nav.view === "discover") && (
              <div className="navbar">
                <NavCapsule page={nav.page} onNav={nav.navTo} />
              </div>
            )}
            {session.sessionOk && (
              <div
                className={`view-pane${nav.view === "home" ? " active" : ""}`}
                aria-hidden={nav.view !== "home" || undefined}
              >
                <HomePage
                  active={nav.view === "home"}
                  libs={session.libs}
                  settings={appSettings.settings}
                  reportErr={session.reportErr}
                  onOpenItem={nav.openItem}
                  onOpenLib={nav.openLib}
                  onOpenFolder={nav.openLibFolder}
                  onPlay={nav.openPlayer}
                  onOpenPerson={nav.openPerson}
                  onOpenSettings={openSettings}
                  onLoadLibs={session.loadLibs}
                  onHeroSrc={appSettings.onHomeHeroSrc}
                  onMatchMeta={posterMatchMeta}
                  onUnscrapMeta={posterUnscrapMeta}
                  onEditMeta={posterEditMeta}
                  onRefreshMeta={posterRefreshMeta}
                  onDeleteMedia={setDeleteTarget}
                />
              </div>
            )}
            <Suspense fallback={<ViewLoadingFallback />}>
              {(nav.view === "lib" || libMounted) && (
                <div className={`view-pane active${libClosing || nav.view !== "lib" ? " view-out pane-exit" : " view-in"}`}>
                  <LibraryPage
                    libs={session.libs}
                    activeLib={nav.activeLib}
                    initialFolder={nav.libFolder}
                    onBackHome={handleBackFromLib}
                    reportErr={session.reportErr}
                    onOpenItem={handleOpenLibItem}
                    onPlay={nav.openPlayer}
                    onOpenPerson={nav.openPerson}
                    onMatchMeta={posterMatchMeta}
                    onUnscrapMeta={posterUnscrapMeta}
                    onEditMeta={posterEditMeta}
                    onRefreshMeta={posterRefreshMeta}
                    onDeleteMedia={setDeleteTarget}
                  />
                </div>
              )}
              {(nav.view === "fav" || favMounted) && (
                <div className={`view-pane active${favClosing || nav.view !== "fav" ? " view-out pane-exit" : " view-in"}`}>
                  <FavPage
                    reportErr={session.reportErr}
                    onOpenItem={handleOpenFavItem}
                    onBack={handleHomeNav}
                  />
                </div>
              )}
              {(nav.view === "cat" || catMounted) && nav.catVirtualLib && (
                <div className={`view-pane active${catClosing || nav.view !== "cat" ? " view-out pane-exit" : " view-in"}`}>
                  <LibView
                    key={nav.catVirtualLib.guid}
                    lib={nav.catVirtualLib}
                    onBackHome={handleHomeNav}
                    onOpenItem={handleOpenCatItem}
                    onMatchMeta={posterMatchMeta}
                    onUnscrapMeta={posterUnscrapMeta}
                    onEditMeta={posterEditMeta}
                    onRefreshMeta={posterRefreshMeta}
                    onDeleteMedia={setDeleteTarget}
                  />
                </div>
              )}
              {(nav.view === "detail" || detailMounted) && nav.detailItem && (
                <div className={`view-pane active${detailClosing || nav.view !== "detail" ? " view-out pane-exit" : " view-in"}`}>
                  <DetailView
                    key={nav.detailItem.guid}
                    base={nav.detailItem as any}
                    detailStyle={appSettings.settings.detailStyle ?? "polaris"}
                    movieDetailStyle={appSettings.settings.movieDetailStyle === "classic" ? "classic" : "editorial"}
                    webrsOn={!!appSettings.settings.webrsPanelEnabled}
                    onOpenWebrsSettings={handleOpenWebrsSettings}
                    onAmbientSrc={appSettings.onDetailAmbientSrc}
                    onBack={nav.closeDetail}
                    onOpenPerson={nav.openPerson}
                    onOpenTmdb={nav.openTmdbRecommendation}
                  />
                </div>
              )}
              {(nav.view === "discover" || discoverMounted) && (
                <div className={`view-pane active${discoverClosing || nav.view !== "discover" ? " view-out pane-exit" : " view-in"}`}>
                  <DiscoverView
                    active={nav.view === "discover"}
                    guest={false}
                    communityUnread={cUnread}
                    onOpenDetail={nav.openDiscoverDetail}
                    onOpenBgm={nav.openDiscoverBgm}
                    onOpenLib={nav.openDiscoverLib}
                    onRequireLogin={() => {}}
                    onPlayDuanju={nav.openDuanjuPlayer}
                    onOpenSettings={openSettings}
                  />
                </div>
              )}
              {(nav.view === "history" || historyMounted) && (
                <div className={`view-pane active${historyClosing || nav.view !== "history" ? " view-out pane-exit" : " view-in"}`}>
                  <WatchHistoryView onBack={handleHomeNav} onOpenItem={handleOpenHistoryItem} />
                </div>
              )}
              {(nav.view === "search" || searchMounted) && (
                <div className={`view-pane active${searchClosing || nav.view !== "search" ? " view-out pane-exit" : " view-in"}`}>
                  <SearchPage
                    reportErr={session.reportErr}
                    onOpenItem={handleSearchOpenItem}
                    onClose={handleBackToPage}
                  />
                </div>
              )}
              {(nav.view === "smart-skip" || smartSkipMounted) && (
                <div className={`view-pane active${smartSkipClosing || nav.view !== "smart-skip" ? " view-out pane-exit" : " view-in"}`}>
                  <SmartSkipPage onBack={handleBackToPage} refreshSeq={refresh.refreshTick} />
                </div>
              )}
              {(nav.view === "person" || personMounted) && nav.personTarget && (
                <div className={`view-pane active${personClosing || nav.view !== "person" ? " view-out pane-exit" : " view-in"}`}>
                  <PersonPage
                    target={nav.personTarget}
                    onBack={nav.closePerson}
                    onOpenWork={nav.openPersonWork}
                  />
                </div>
              )}
            </Suspense>
          </div>
        </div>
        <AppModalsHost
          view={nav.view}
          theme={appSettings.theme}
          onChangeTheme={appSettings.setTheme}
          settings={appSettings.settings}
          patchSettings={appSettings.patchSettings}
          gatewayUser={session.gatewayUser}
          mediaUsername={session.username}
          onLogout={session.handleLogout}
          settingsOpen={settingsOpen}
          settingsMounted={settingsMounted}
          settingsClosing={settingsClosing}
          settingsInitialTab={settingsInitialTab}
          onCloseSettings={closeSettings}
          onOpenSmartSkip={() => {
            closeSettings();
            nav.setView("smart-skip");
          }}
          disclaimerOpen={session.disclaimerOpen}
          onDisclaimerAgree={session.handleDisclaimerAgree}
          onDisclaimerExit={session.handleDisclaimerExit}
          webUpdateInfo={session.webUpdateInfo}
          onCloseWebUpdate={() => session.setWebUpdateInfo(null)}
          feedbackOpen={feedbackOpen}
          onCloseFeedback={() => setFeedbackOpen(false)}
          fbUnread={fbUnread}
          sponsorOpen={sponsorOpen}
          onCloseSponsor={() => setSponsorOpen(false)}
          posterMetaTarget={posterMetaTarget}
          onClosePosterMeta={() => setPosterMetaTarget(null)}
          refreshMetaItem={refreshMetaItem}
          onCloseRefreshMeta={() => setRefreshMetaItem(null)}
          unscrapTarget={unscrapTarget}
          onCloseUnscrap={() => setUnscrapTarget(null)}
          deleteTarget={deleteTarget}
          onCloseDelete={() => setDeleteTarget(null)}
          onMutated={refresh.bumpRefreshTick}
        />
      </div>
    </RefreshContext.Provider>
  );
}
