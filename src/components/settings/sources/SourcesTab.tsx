import { useState } from "react";
import { AppSettings } from "../../../types";
import { WebrsSourcesSection } from "./WebrsSourcesSection";
import { IptvSourcesSection } from "./IptvSourcesSection";
import { DuanjuSourcesSection } from "./DuanjuSourcesSection";
import { ResourceSitesSection } from "./ResourceSitesSection";

type SourceSubTab = "vod" | "iptv" | "duanju" | "sites";

const SUB_TABS: { key: SourceSubTab; label: string }[] = [
  { key: "vod", label: "点播源" },
  { key: "iptv", label: "IPTV 直播" },
  { key: "duanju", label: "短剧" },
  { key: "sites", label: "资源站" },
];

export function SourcesTab({
  settings,
  busy,
  onSettings,
}: {
  settings: AppSettings;
  busy: boolean;
  onSettings: (patch: Partial<AppSettings>) => void | Promise<void>;
}) {
  const [sub, setSub] = useState<SourceSubTab>("vod");

  return (
    <div className="src-hub">
      <div className="src-seg" role="tablist" aria-label="源分类">
        {SUB_TABS.map((t) => (
          <button
            key={t.key}
            type="button"
            role="tab"
            aria-selected={sub === t.key}
            className={`src-seg-btn${sub === t.key ? " on" : ""}`}
            onClick={() => setSub(t.key)}
          >
            {t.label}
          </button>
        ))}
      </div>

      <div className="src-hub-pane" key={sub}>
        {sub === "vod" && (
          <WebrsSourcesSection settings={settings} busy={busy} onSettings={onSettings} />
        )}
        {sub === "iptv" && (
          <IptvSourcesSection settings={settings} busy={busy} onSettings={onSettings} />
        )}
        {sub === "duanju" && <DuanjuSourcesSection />}
        {sub === "sites" && <ResourceSitesSection />}
      </div>
    </div>
  );
}
