/* 发现页顶层分页切换：发现 | 追剧 | 社区（强绑定个人数据面板）
   沿用星期胶囊 .dwseg 的滑动指示器语言 + 无彩中性玻璃底。
   [lc-2641] 玻璃底换成通用「环境融合胶囊」（.ctab + useCapsuleLens）：
   与首页浮层胶囊同一套透色折射玻璃，能融入当前环境底色，
   不再是压在灰底上的不透明白色药丸。 */
import { useRef } from "react";
import { Compass as IcoCompass, Radio as IcoRadio, Tv as IcoTv, Users as IcoUsers } from "@/components/icons";
import { useCapsuleLens } from "../../lib/liquid/useCapsuleLens";

export type DiscoverTabKey = "discover" | "iptv" | "tracking" | "community";

const TABS: { key: DiscoverTabKey; label: string; icon: typeof IcoCompass }[] = [
  { key: "discover", label: "发现", icon: IcoCompass },
  { key: "iptv", label: "直播 IPTV", icon: IcoRadio },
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
  const segRef = useRef<HTMLDivElement | null>(null);
  const lens = useCapsuleLens(segRef);
  return (
    <div className="dhub-bar">
      <div
        ref={segRef}
        className={`dhub-seg ${lens.cls}`}
        style={lens.style}
        role="tablist"
        aria-label="发现页分区"
      >
        <span
          className="dhub-ind ctab-ind"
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
              className={`dhub-tab ctab-tab${active ? " on" : ""}`}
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
