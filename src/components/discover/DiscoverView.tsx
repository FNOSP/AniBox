/* [discover-hub] 发现页：
   · 顶层三页签：发现（默认 Polaris 发现流，支持一键切回经典检索双栏）| 追剧（Trakt 追剧模式 + BGM）| 社区（强绑定个人数据面板）
   · 每个页签首次激活才拉取数据，并记住上次选中的页签与发现模式。 */
import { useRef, useState } from "react";
import { LayoutGrid as IcoClassic, Sparkles as IcoSparkles } from "lucide-react";
import { useCapsuleLens } from "../../lib/liquid/useCapsuleLens";
import { BgmPane } from "./BgmPane";
import { DiscoverTabs, type DiscoverTabKey } from "./DiscoverTabs";
import { SourcePane } from "./SourcePane";
import { PolarisDiscoverFlow } from "./polaris/PolarisDiscoverFlow";
import { TrackingPane } from "./tracking/TrackingPane";
import { CommunityPage } from "../community/CommunityPage";
import { BgmCalendarItem, MediaItem, TmdbDiscoverItem } from "../../types";

const TAB_STORAGE_KEY = "anibox.discover.tab";
const MODE_STORAGE_KEY = "anibox.discover.mode";

type DiscoverMode = "polaris" | "classic";

function readInitialTab(): DiscoverTabKey {
  try {
    const v = localStorage.getItem(TAB_STORAGE_KEY);
    if (v === "discover" || v === "tracking" || v === "community") return v;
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
}: {
  active: boolean;
  guest: boolean;
  communityUnread?: number;
  onOpenDetail: (it: TmdbDiscoverItem, mediaType: "tv" | "movie") => void;
  onOpenBgm: (it: BgmCalendarItem) => void;
  onOpenLib: (item: MediaItem) => void;
  onRequireLogin: () => void;
}) {
  const [tab, setTab] = useState<DiscoverTabKey>(readInitialTab);
  const [mode, setMode] = useState<DiscoverMode>(readInitialMode);
  /* [lc-2641] 视图模式切换胶囊的玻璃透镜（按自身尺寸注册，见 useCapsuleLens） */
  const modeSwRef = useRef<HTMLDivElement | null>(null);
  const modeLens = useCapsuleLens(modeSwRef);
  const [visited, setVisited] = useState<Record<DiscoverTabKey, boolean>>(() => ({
    discover: true,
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
        <DiscoverTabs tab={tab} onChange={switchTab} communityUnread={guest ? 0 : communityUnread} />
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
              title="高级检索、IPTV 与短剧源"
            >
              <IcoClassic size={13} />
              检索与源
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
              onRequireLogin={onRequireLogin}
              onOpenDetail={onOpenDetail}
              onOpenLib={onOpenLib}
            />
          </div>
        )}
      </div>
    </div>
  );
}
