/* [discover-hub] 发现页：
   · 顶层五页签：发现（默认 Polaris 发现流，支持一键切回经典高级检索双栏）| IPTV（绑定 NAS 自动同步）| 短剧（绑定 NAS 红果短剧引擎）| 追剧（Trakt 追剧模式 + BGM）| 社区（强绑定个人数据面板）
   · 每个页签首次激活才拉取数据，并记住上次选中的页签与发现模式。 */
import "../../styles/19-discover.css";
import "../../styles/56-community.css";
import "../../styles/57-discover-hub.css";
import "../../styles/58-polaris-discover.css";
import "../../styles/59-polaris-tracking.css";
import { memo, useRef, useState } from "react";
import { LayoutGrid as IcoClassic, Sparkles as IcoSparkles } from "@/components/icons";
import { useCapsuleLens } from "../../lib/liquid/useCapsuleLens";
import { BgmPane } from "./BgmPane";
import { DiscoverTabs, type DiscoverTabKey } from "./DiscoverTabs";
import { SourcePane } from "./SourcePane";
import { PolarisDiscoverFlow } from "./polaris/PolarisDiscoverFlow";
import { DiscoverIptvView } from "./iptv/DiscoverIptvView";
import { DiscoverDuanjuView } from "./duanju/DiscoverDuanjuView";
import { TrackingPane } from "./tracking/TrackingPane";
import { CommunityPage } from "../community/CommunityPage";
import { BgmCalendarItem, MediaItem, TmdbDiscoverItem } from "../../types";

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

export const DiscoverView = memo(function DiscoverView({
  active,
  guest,
  communityUnread = 0,
  onOpenDetail,
  onOpenBgm,
  onOpenLib,
  onRequireLogin,
  onOpenNasSettings,
}: {
  active: boolean;
  guest: boolean;
  communityUnread?: number;
  onOpenDetail: (it: TmdbDiscoverItem, mediaType: "tv" | "movie") => void;
  onOpenBgm: (it: BgmCalendarItem) => void;
  onOpenLib: (item: MediaItem) => void;
  onRequireLogin: () => void;
  onOpenNasSettings: () => void;
}) {
  const [tab, setTab] = useState<DiscoverTabKey>(readInitialTab);
  const [mode, setMode] = useState<DiscoverMode>(readInitialMode);
  // 首次激活才挂载 IPTV / 短剧重型页签，避免用户停留在精选流时后台提前挂载和拉取数据
  const [mountedTabs, setMountedTabs] = useState<Record<string, boolean>>(() => ({
    [readInitialTab()]: true,
  }));
  /* [lc-2641] 视图模式切换胶囊的玻璃透镜（按自身尺寸注册，见 useCapsuleLens） */
  const modeSwRef = useRef<HTMLDivElement | null>(null);
  const modeLens = useCapsuleLens(modeSwRef);

  const switchTab = (next: DiscoverTabKey) => {
    setTab(next);
    setMountedTabs((prev) => (prev[next] ? prev : { ...prev, [next]: true }));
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
          /* [lc-2641] 视图模式切换也用「环境融合胶囊」玻璃（与 TopTab 同一套）。
             它没有滑动指示器，选中块直接落在按钮上（.ctab-on）。 */
          <div
            ref={modeSwRef}
            className={`dhub-mode-sw ${modeLens.cls}`}
            style={modeLens.style}
            role="group"
            aria-label="发现页视图模式"
          >
            <button
              type="button"
              className={`dhub-mode-btn ctab-btn${mode === "polaris" ? " on ctab-on" : ""}`}
              onClick={() => switchMode("polaris")}
              title="Polaris 沉浸发现流"
            >
              <IcoSparkles size={13} />
              精选流
            </button>
            <button
              type="button"
              className={`dhub-mode-btn ctab-btn${mode === "classic" ? " on ctab-on" : ""}`}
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

        {(mountedTabs.iptv || tab === "iptv") && (
          <div className={`dhub-pane${tab === "iptv" ? " on" : ""}`}>
            <DiscoverIptvView
              active={active && tab === "iptv"}
              onOpenNasSettings={onOpenNasSettings}
            />
          </div>
        )}

        {(mountedTabs.duanju || tab === "duanju") && (
          <div className={`dhub-pane${tab === "duanju" ? " on" : ""}`}>
            <DiscoverDuanjuView
              active={active && tab === "duanju"}
              onOpenNasSettings={onOpenNasSettings}
            />
          </div>
        )}

        {tab === "tracking" && (
          <div className="dhub-pane on">
            <TrackingPane
              active={active && tab === "tracking"}
              onOpenDetail={onOpenDetail}
              onOpenBgm={onOpenBgm}
              onOpenLib={onOpenLib}
            />
          </div>
        )}

        {tab === "community" && (
          <div className="dhub-pane on">
            <CommunityPage
              embedded
              active={active && tab === "community"}
              guest={guest}
              onRequireLogin={onRequireLogin}
              onOpenDetail={onOpenDetail}
              onOpenLib={onOpenLib}
            />
          </div>
        )}
      </div>
    </div>
  );
});
