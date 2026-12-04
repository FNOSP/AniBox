// pages/SettingsPage.tsx —— 网页端设置中心（Apple macOS 分组双栏风格）。
// 职责：管理分类导航、拉取服务端运行状态，组合四个独立设置分区组件。
import { useEffect, useState } from "react";
import {
  ChevronLeft as IcoBack,
  HardDrive as IcoCache,
  Palette as IcoPalette,
  PlayCircle as IcoPlay,
  UserCheck as IcoUser,
} from "lucide-react";
import type { GatewayIdentity } from "../components/shell/LoginGate";
import type { AppSettings } from "../types";
import { AppearanceSection } from "../components/settings/AppearanceSection";
import { PlaybackSection } from "../components/settings/PlaybackSection";
import { AccountSourcesSection } from "../components/settings/AccountSourcesSection";
import { SystemAboutSection, type ServerStatusInfo } from "../components/settings/SystemAboutSection";

type SettingsTabKey = "appearance" | "playback" | "account" | "system";

const TABS: { key: SettingsTabKey; label: string; icon: typeof IcoPalette }[] = [
  { key: "appearance", label: "外观与布局", icon: IcoPalette },
  { key: "playback", label: "播放与字幕", icon: IcoPlay },
  { key: "account", label: "账号与数据源", icon: IcoUser },
  { key: "system", label: "缓存与关于", icon: IcoCache },
];

const TAB_STORE_KEY = "anibox.web.settings.tab";

function readInitialTab(): SettingsTabKey {
  try {
    const v = sessionStorage.getItem(TAB_STORE_KEY);
    if (v === "appearance" || v === "playback" || v === "account" || v === "system") return v;
  } catch {
    /* ignore */
  }
  return "appearance";
}

export function SettingsPage({
  theme,
  onChangeTheme,
  settings,
  patchSettings,
  gatewayUser,
  mediaUsername,
  onLogout,
  onBack,
}: {
  theme: "light" | "dark";
  onChangeTheme: (next: "light" | "dark") => void;
  settings: AppSettings;
  patchSettings: (patch: Partial<AppSettings>) => Promise<void>;
  gatewayUser?: GatewayIdentity | null;
  mediaUsername?: string;
  onLogout?: () => void;
  onBack?: () => void;
}) {
  const [tab, setTab] = useState<SettingsTabKey>(readInitialTab);
  const [serverInfo, setServerInfo] = useState<ServerStatusInfo & { gateway?: GatewayIdentity }>({});

  useEffect(() => {
    let alive = true;
    fetch("/app/fntvplus/api/status", { credentials: "include" })
      .then((r) => r.json())
      .then((d) => {
        if (alive && d && typeof d === "object") setServerInfo(d);
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, []);

  const switchTab = (next: SettingsTabKey) => {
    setTab(next);
    try {
      sessionStorage.setItem(TAB_STORE_KEY, next);
    } catch {
      /* ignore */
    }
  };

  const effectiveGateway = gatewayUser ?? serverInfo.gateway ?? null;
  const isAdmin = !!effectiveGateway?.isAdmin;

  return (
    <div className="spg-scroll">
      <div className="settings-page spg-shell">
        <aside className="spg-nav" aria-label="设置分类">
          <div className="spg-nav-head">
            {onBack && (
              <button
                type="button"
                className="spg-back-btn"
                onClick={onBack}
                title="返回上一页 (Esc)"
                aria-label="返回上一页"
              >
                <IcoBack size={16} strokeWidth={2.2} aria-hidden="true" />
                <span>返回</span>
              </button>
            )}
            <h2 className="spg-page-title">设置</h2>
          </div>
          <nav className="spg-nav-list" role="tablist" aria-orientation="vertical">
            {TABS.map((item) => {
              const Icon = item.icon;
              const active = tab === item.key;
              return (
                <button
                  key={item.key}
                  type="button"
                  role="tab"
                  aria-selected={active}
                  className={`spg-nav-item${active ? " on" : ""}`}
                  onClick={() => switchTab(item.key)}
                >
                  <Icon size={16} strokeWidth={1.9} className="spg-nav-ico" />
                  <span>{item.label}</span>
                </button>
              );
            })}
          </nav>
        </aside>

        <main className="spg-main" key={tab} role="tabpanel">
          {tab === "appearance" && (
            <AppearanceSection
              theme={theme}
              onChangeTheme={onChangeTheme}
              settings={settings}
              patchSettings={patchSettings}
            />
          )}
          {tab === "playback" && <PlaybackSection />}
          {tab === "account" && (
            <AccountSourcesSection
              gateway={effectiveGateway}
              mediaUsername={mediaUsername}
              onLogout={onLogout}
            />
          )}
          {tab === "system" && (
            <SystemAboutSection serverInfo={serverInfo} isAdmin={isAdmin} />
          )}
        </main>
      </div>
    </div>
  );
}
