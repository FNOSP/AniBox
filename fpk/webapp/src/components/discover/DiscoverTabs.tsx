/* 发现页顶层分页切换：发现 | IPTV | 短剧 | 追剧 | 社区
   沿用星期胶囊 .dwseg 的滑动指示器语言 + 无彩中性玻璃底。 */
import {
  Clapperboard as IcoDuanju,
  Compass as IcoCompass,
  Radio as IcoRadio,
  Tv as IcoTv,
  Users as IcoUsers,
} from "@/components/icons";

export type DiscoverTabKey = "discover" | "iptv" | "duanju" | "tracking" | "community";

const TABS: { key: DiscoverTabKey; label: string; icon: typeof IcoCompass }[] = [
  { key: "discover", label: "发现", icon: IcoCompass },
  { key: "iptv", label: "IPTV", icon: IcoRadio },
  { key: "duanju", label: "短剧", icon: IcoDuanju },
  { key: "tracking", label: "追剧", icon: IcoTv },
  { key: "community", label: "社区", icon: IcoUsers },
];

export function DiscoverTabs({
  tab,
  onChange,
  communityUnread = 0,
}: {
  tab: DiscoverTabKey;
  onChange: (t: DiscoverTabKey) => void;
  communityUnread?: number;
}) {
  const idx = Math.max(0, TABS.findIndex((t) => t.key === tab));
  return (
    <div className="dhub-bar">
      <div className="dhub-seg" role="tablist" aria-label="发现页分区">
        <span
          className="dhub-ind"
          aria-hidden="true"
          style={{ transform: `translateX(${idx * 100}%)` }}
        >
          <i key={idx} />
        </span>
        {TABS.map((t) => {
          const Icon = t.icon;
          const active = tab === t.key;
          return (
            <button
              key={t.key}
              type="button"
              role="tab"
              aria-selected={active}
              className={`dhub-tab${active ? " on" : ""}`}
              onClick={() => onChange(t.key)}
            >
              <Icon size={14} strokeWidth={2} />
              <span>{t.label}</span>
              {t.key === "community" && communityUnread > 0 && (
                <span className="dhub-badge" aria-label={`${communityUnread} 条未读通知`}>
                  {communityUnread > 99 ? "99+" : communityUnread}
                </span>
              )}
            </button>
          );
        })}
      </div>
    </div>
  );
}
