// pages/SettingsPage.tsx —— 网页端设置中心（Apple macOS 分组双栏风格）。
// 职责：管理分类导航、响应顶栏刷新、拉取服务端运行状态，组合五个独立设置分区组件。
import { useCallback, useEffect, useRef, useState } from "react";
import {
  HardDrive as IcoCache,
  KeyRound as IcoNas,
  Layers as IcoEngine,
  MessageSquare as IcoDanmaku,
  Palette as IcoPalette,
  PlayCircle as IcoPlay,
  Tv as IcoTv,
  UserCheck as IcoUser,
  X as IcoClose,
} from "@/components/icons";
import type { GatewayIdentity } from "../components/shell/LoginGate";
import type { AppSettings } from "../types";
import { useRefresh } from "../hooks/useRefresh";
import { AppearanceSection } from "../components/settings/AppearanceSection";
import { PlaybackSection } from "../components/settings/PlaybackSection";
import { DanmakuSection } from "../components/settings/DanmakuSection";
import { DanmuEngineSection } from "../components/settings/danmuEngine/DanmuEngineSection";
import { IptvEngineSection } from "../components/settings/iptvEngine/IptvEngineSection";
import { AccountSourcesSection } from "../components/settings/AccountSourcesSection";
import { NasServicesSection } from "../components/settings/NasServicesSection";
import { SystemAboutSection, type ServerStatusInfo } from "../components/settings/SystemAboutSection";

type SettingsTabKey =
  | "appearance"
  | "playback"
  | "danmaku"
  | "danmu-engine"
  | "iptv-engine"
  | "nas"
  | "account"
  | "system";

type SettingsTabItem = {
  key: SettingsTabKey;
  label: string;
  icon: typeof IcoPalette;
};

const PRIMARY_TABS: SettingsTabItem[] = [
  { key: "appearance", label: "外观与布局", icon: IcoPalette },
  { key: "playback", label: "播放与字幕", icon: IcoPlay },
  { key: "danmaku", label: "弹幕与配置", icon: IcoDanmaku },
  { key: "account", label: "账号与数据", icon: IcoUser },
  { key: "system", label: "缓存与关于", icon: IcoCache },
];

const NAS_TABS: SettingsTabItem[] = [
  { key: "nas", label: "NAS 服务", icon: IcoNas },
  { key: "danmu-engine", label: "弹幕源引擎", icon: IcoEngine },
  { key: "iptv-engine", label: "直播源引擎", icon: IcoTv },
];

const TABS: SettingsTabItem[] = [...PRIMARY_TABS, ...NAS_TABS];

const TAB_STORE_KEY = "anibox.web.settings.tab";

function readInitialTab(): SettingsTabKey {
  try {
    const v = sessionStorage.getItem(TAB_STORE_KEY);
    if (
      v === "appearance" ||
      v === "playback" ||
      v === "danmaku" ||
      v === "danmu-engine" ||
      v === "iptv-engine" ||
      v === "nas" ||
      v === "account" ||
      v === "system"
    )
      return v;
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
  onOpenSmartSkip,
  closing = false,
}: {
  theme: "light" | "dark";
  onChangeTheme: (next: "light" | "dark") => void;
  settings: AppSettings;
  patchSettings: (patch: Partial<AppSettings>) => Promise<void>;
  gatewayUser?: GatewayIdentity | null;
  mediaUsername?: string;
  onLogout?: () => void;
  onBack?: () => void;
  onOpenSmartSkip?: () => void;
  closing?: boolean;
}) {
  const [tab, setTab] = useState<SettingsTabKey>(readInitialTab);
  const [serverInfo, setServerInfo] = useState<ServerStatusInfo & { gateway?: GatewayIdentity }>({});
  const [refreshSeq, setRefreshSeq] = useState(0);

  const loadStatus = useCallback(async () => {
    try {
      const r = await fetch("/app/anibox/api/status", { credentials: "include" });
      const d = await r.json();
      if (d && typeof d === "object") setServerInfo(d);
    } catch {
      /* ignore */
    }
  }, []);

  useEffect(() => {
    void loadStatus();
  }, [loadStatus]);

  const { tick: refreshTick, reportBusy } = useRefresh();
  const lastRefreshTick = useRef(refreshTick);
  useEffect(() => {
    if (refreshTick === lastRefreshTick.current) return;
    lastRefreshTick.current = refreshTick;
    setRefreshSeq((n) => n + 1);
    reportBusy("settings", true);
    void loadStatus().finally(() => reportBusy("settings", false));
  }, [refreshTick, loadStatus, reportBusy]);

  const switchTab = (next: SettingsTabKey) => {
    setTab(next);
    try {
      sessionStorage.setItem(TAB_STORE_KEY, next);
    } catch {
      /* ignore */
    }
  };

  const effectiveGateway = gatewayUser ?? serverInfo.gateway ?? null;
  const isAdmin = !effectiveGateway?.viaGateway || !!effectiveGateway?.isAdmin;
  const canEditSources = isAdmin;

  const activeTabLabel = TABS.find((t) => t.key === tab)?.label ?? "设置";

  return (
    <div
      className={`spg-modal-mask${closing ? " is-closing" : ""}`}
      role="dialog"
      aria-modal="true"
      aria-label="设置"
      onMouseDown={(e) => {
        if (e.target === e.currentTarget) onBack?.();
      }}
    >
      <div className={`spg-modal-dialog${closing ? " is-closing" : ""}`}>
        {/* 左侧固定导航栏 */}
        <aside className="spg-nav" aria-label="设置分类">
          <div className="spg-modal-brand">设置</div>
          <nav className="spg-nav-list" role="tablist" aria-orientation="vertical">
            {PRIMARY_TABS.map((item) => {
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
            <div className="spg-nav-divider" role="separator" aria-hidden="true" />
            {NAS_TABS.map((item) => {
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

        {/* 右侧主体：固定标题头 + 独立滚动内容区 */}
        <div className="spg-modal-content">
          <header className="spg-modal-head">
            <h2 className="spg-modal-title">{activeTabLabel}</h2>
            {onBack && (
              <button
                type="button"
                className="spg-close-btn"
                onClick={onBack}
                title="关闭 (Esc)"
                aria-label="关闭设置"
              >
                <IcoClose size={16} strokeWidth={2} aria-hidden="true" />
              </button>
            )}
          </header>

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
            {tab === "danmaku" && (
              <DanmakuSection canEditSources={canEditSources} refreshSeq={refreshSeq} />
            )}
            {tab === "danmu-engine" && (
              <DanmuEngineSection canEditSources={canEditSources} refreshSeq={refreshSeq} />
            )}
            {tab === "iptv-engine" && (
              <IptvEngineSection canEditSources={canEditSources} refreshSeq={refreshSeq} />
            )}
            {tab === "nas" && (
              <NasServicesSection
                canEditSources={canEditSources}
                refreshSeq={refreshSeq}
                onOpenSmartSkip={onOpenSmartSkip}
                onOpenDanmuEngine={() => switchTab("danmu-engine")}
                onOpenIptvEngine={() => switchTab("iptv-engine")}
              />
            )}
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
    </div>
  );
}
