/* [discover-hub] 发现页：
   · 顶层五页签：发现 | IPTV | 短剧 | 追剧 | 社区
   · 每个页签首次激活才按需懒加载与拉取数据，并记住上次选中的页签与发现模式。 */
import { Suspense, lazy, useState } from "react";
import { LayoutGrid as IcoClassic, Sparkles as IcoSparkles } from "@/components/icons";
import { DiscoverTabs, type DiscoverTabKey } from "./DiscoverTabs";
import { PolarisDiscoverFlow } from "./polaris/PolarisDiscoverFlow";
import type { WebDirectPlaySession } from "./hongguo/types";
import { BgmCalendarItem, MediaItem, TmdbDiscoverItem } from "../../types";
import type { SettingsTabKey } from "../../pages/SettingsPage";

const BgmPane = lazy(() => import("./BgmPane").then((m) => ({ default: m.BgmPane })));
const IptvPane = lazy(() => import("./IptvPane").then((m) => ({ default: m.IptvPane })));
const SourcePane = lazy(() => import("./SourcePane").then((m) => ({ default: m.SourcePane })));
const HongguoDiscoverView = lazy(() =>
  import("./hongguo/HongguoDiscoverView").then((m) => ({ default: m.HongguoDiscoverView })),
);
const TrackingPane = lazy(() =>
  import("./tracking/TrackingPane").then((m) => ({ default: m.TrackingPane })),
);
const CommunityPage = lazy(() =>
  import("../community/CommunityPage").then((m) => ({ default: m.CommunityPage })),
);

const TAB_STORAGE_KEY = "anibox.discover.tab";
const MODE_STORAGE_KEY = "anibox.discover.mode";

type DiscoverMode = "polaris" | "classic";

function readInitialTab(): DiscoverTabKey {
  try {
    const v = localStorage.getItem(TAB_STORAGE_KEY);
    if (v === "discover" || v === "iptv" || v === "duanju" || v === "tracking" || v === "community") return v;
  } catch {
    /* ignore */
  }
  return "discover";
}

function readInitialMode(): DiscoverMode {
  try {
    const v = localStorage.getItem(MODE_STORAGE_KEY);
    if (v === "classic" || v === "polaris") return v;
  } catch {
    /* ignore */
  }
  return "polaris";
}

export function DiscoverView({
  active,
  guest,
  communityUnread = 0,
  onOpenDetail,
  onOpenBgm,
  onOpenLib,
  onRequireLogin,
  onPlayDuanju,
  onOpenSettings,
}: {
  active: boolean;
  guest: boolean;
  communityUnread?: number;
  onOpenDetail: (it: TmdbDiscoverItem, mediaType: "tv" | "movie") => void;
  onOpenBgm: (it: BgmCalendarItem) => void;
  onOpenLib: (item: MediaItem) => void;
  onRequireLogin: () => void;
  onPlayDuanju?: (session: WebDirectPlaySession) => void;
  onOpenSettings?: (tab?: SettingsTabKey) => void;
}) {
  const [tab, setTab] = useState<DiscoverTabKey>(readInitialTab);
  const [mode, setMode] = useState<DiscoverMode>(readInitialMode);
  const [visited, setVisited] = useState<Record<DiscoverTabKey, boolean>>(() => ({
    discover: true,
    iptv: tab === "iptv",
    duanju: tab === "duanju",
    tracking: tab === "tracking",
    community: tab === "community",
  }));

  const switchTab = (next: DiscoverTabKey) => {
    setTab(next);
    setVisited((prev) => (prev[next] ? prev : { ...prev, [next]: true }));
    try {
      localStorage.setItem(TAB_STORAGE_KEY, next);
    } catch {
      /* ignore */
    }
  };

  const switchMode = (next: DiscoverMode) => {
    setMode(next);
    try {
      localStorage.setItem(MODE_STORAGE_KEY, next);
    } catch {
      /* ignore */
    }
  };

  return (
    <div className="dhub-root">
      <div className="dhub-topbar">
        <DiscoverTabs tab={tab} onChange={switchTab} communityUnread={communityUnread} />
        {tab === "discover" && (
          <div className="dhub-mode-sw" role="group" aria-label="发现页视图模式">
            <button
              type="button"
              className={`dhub-mode-btn${mode === "polaris" ? " on" : ""}`}
              onClick={() => switchMode("polaris")}
              title="Polaris 沉浸发现流"
            >
              <IcoSparkles size={13} />
              精选流
            </button>
            <button
              type="button"
              className={`dhub-mode-btn${mode === "classic" ? " on" : ""}`}
              onClick={() => switchMode("classic")}
              title="高级检索与新番索引"
            >
              <IcoClassic size={13} />
              高级检索
            </button>
          </div>
        )}
      </div>

      <div className="dhub-body">
        <Suspense fallback={<div className="dhub-loading">加载中…</div>}>
          <div className={`dhub-pane${tab === "discover" ? " on" : ""}`}>
            {mode === "polaris" ? (
              <div className="dhub-scroll pdisc-scroll">
                <PolarisDiscoverFlow
                  active={active && tab === "discover" && mode === "polaris"}
                  onOpenDetail={onOpenDetail}
                  onOpenBgm={onOpenBgm}
                  onOpenLib={onOpenLib}
                />
              </div>
            ) : (
              <div className="discover">
                <SourcePane
                  active={active && tab === "discover" && mode === "classic"}
                  onOpenDetail={onOpenDetail}
                />
                <BgmPane
                  active={active && tab === "discover" && mode === "classic"}
                  onOpen={onOpenBgm}
                  onOpenLib={onOpenLib}
                />
              </div>
            )}
          </div>

          {visited.iptv && (
            <div className={`dhub-pane${tab === "iptv" ? " on" : ""}`}>
              <IptvPane active={active && tab === "iptv"} />
            </div>
          )}

          {visited.duanju && (
            <div className={`dhub-pane${tab === "duanju" ? " on" : ""}`}>
              <HongguoDiscoverView
                active={active && tab === "duanju"}
                onPlaySession={(sess) => onPlayDuanju?.(sess)}
                onOpenSettings={onOpenSettings}
              />
            </div>
          )}

          {visited.tracking && (
            <div className={`dhub-pane${tab === "tracking" ? " on" : ""}`}>
              <TrackingPane
                active={active && tab === "tracking"}
                onOpenDetail={onOpenDetail}
                onOpenBgm={onOpenBgm}
                onOpenLib={onOpenLib}
              />
            </div>
          )}

          {visited.community && (
            <div className={`dhub-pane${tab === "community" ? " on" : ""}`}>
              <CommunityPage
                embedded
                active={active && tab === "community"}
                guest={guest}
                onOpenDetail={onOpenDetail}
                onOpenLib={onOpenLib}
                onRequireLogin={onRequireLogin}
              />
            </div>
          )}
        </Suspense>
      </div>
    </div>
  );
}
