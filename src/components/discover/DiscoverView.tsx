/* [discover-hub] 发现页重构：发现（TMDB/Trakt/IPTV/短剧 + Bangumi 新番）| 追剧 | 社区（强绑定个人数据面板）。
   每个页签首次打开才触发取数（active && tab === ...），并记住上次选中的页签。 */
import { useState } from "react";
import { BgmPane } from "./BgmPane";
import { DiscoverTabs, type DiscoverTabKey } from "./DiscoverTabs";
import { SourcePane } from "./SourcePane";
import { TrackingPane } from "./tracking/TrackingPane";
import { CommunityPage } from "../community/CommunityPage";
import { BgmCalendarItem, MediaItem, TmdbDiscoverItem } from "../../types";

const TAB_STORAGE_KEY = "anibox.discover.tab";

function readInitialTab(): DiscoverTabKey {
  try {
    const v = localStorage.getItem(TAB_STORAGE_KEY);
    if (v === "discover" || v === "tracking" || v === "community") return v;
  } catch {
    /* ignore */
  }
  return "discover";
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
  /** 左栏 TMDB/Trakt 条目 → 主详情页 */
  onOpenDetail: (it: TmdbDiscoverItem, mediaType: "tv" | "movie") => void;
  /** 右栏新番表 / BGM 正在追条目 → 主详情页 */
  onOpenBgm: (it: BgmCalendarItem) => void;
  /** 右栏「已在库」条目 → 库内条目 */
  onOpenLib: (item: MediaItem) => void;
  /** 游客在社区页签点击登录飞牛账号 */
  onRequireLogin: () => void;
}) {
  const [tab, setTab] = useState<DiscoverTabKey>(readInitialTab);
  // 懒挂载标记：只有访问过的页签才保留 DOM 与状态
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

  return (
    <div className="dhub-root">
      <DiscoverTabs tab={tab} onChange={switchTab} communityUnread={guest ? 0 : communityUnread} />

      <div className="dhub-body">
        <div className={`dhub-pane${tab === "discover" ? " on" : ""}`}>
          <div className="discover">
            <SourcePane active={active && tab === "discover"} onOpenDetail={onOpenDetail} />
            <BgmPane active={active && tab === "discover"} onOpen={onOpenBgm} onOpenLib={onOpenLib} />
          </div>
        </div>

        {visited.tracking && (
          <div className={`dhub-pane${tab === "tracking" ? " on" : ""}`}>
            <TrackingPane
              active={active && tab === "tracking"}
              onOpenDetail={onOpenDetail}
              onOpenBgm={onOpenBgm}
            />
          </div>
        )}

        {visited.community && (
          <div className={`dhub-pane${tab === "community" ? " on" : ""}`}>
            <CommunityPage
              embedded
              guest={guest}
              onRequireLogin={onRequireLogin}
            />
          </div>
        )}
      </div>
    </div>
  );
}
