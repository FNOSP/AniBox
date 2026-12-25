import { useState, type CSSProperties } from "react";
import { AppSettings } from "../../../types";
import { WebrsSourcesSection } from "./WebrsSourcesSection";
import { ResourceSitesSection } from "./ResourceSitesSection";

type SourceSubTab = "vod" | "sites";

const SUB_TABS: { key: SourceSubTab; label: string }[] = [
  { key: "vod", label: "点播源" },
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
  const segStyle: CSSProperties = { ["--src-cols" as string]: SUB_TABS.length };

  return (
    <div className="src-hub">
      <div className="src-seg" style={segStyle} role="tablist" aria-label="站源分类">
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
        {sub === "sites" && <ResourceSitesSection />}
      </div>
    </div>
  );
}
