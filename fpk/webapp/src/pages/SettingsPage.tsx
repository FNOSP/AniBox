// pages/SettingsPage.tsx —— 网页端设置中心（Apple macOS 分组双栏风格）。
// 职责：管理分类导航、响应顶栏刷新、拉取服务端运行状态与构建时间，按需懒加载各重型设置分区。
import { Suspense, lazy, useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  Clapperboard as IcoDuanju,
  Globe as IcoWebrs,
  HardDrive as IcoCache,
  KeyRound as IcoNas,
  Layers as IcoEngine,
  MessageSquare as IcoDanmaku,
  Music as IcoMusic,
  Palette as IcoPalette,
  PlayCircle as IcoPlay,
  Sparkles as IcoSmartSkip,
  Tv as IcoTv,
  UserCheck as IcoUser,
  X as IcoClose,
} from "@/components/icons";
import type { GatewayIdentity } from "../components/shell/LoginGate";
import type { AppSettings } from "../types";
import { useRefresh } from "../hooks/useRefresh";
import { AppearanceSection } from "../components/settings/AppearanceSection";
import type { ServerStatusInfo } from "../components/settings/SystemAboutSection";

const PlaybackSection = lazy(() =>
  import("../components/settings/PlaybackSection").then((m) => ({ default: m.PlaybackSection })),
);
const DanmakuSection = lazy(() =>
  import("../components/settings/DanmakuSection").then((m) => ({ default: m.DanmakuSection })),
);
const AuthLinksSection = lazy(() =>
  import("../components/settings/AuthLinksSection").then((m) => ({ default: m.AuthLinksSection })),
);
const SmartSkipSection = lazy(() =>
  import("../components/settings/SmartSkipSection").then((m) => ({ default: m.SmartSkipSection })),
);
const DanmuEngineSection = lazy(() =>
  import("../components/settings/danmuEngine/DanmuEngineSection").then((m) => ({ default: m.DanmuEngineSection })),
);
const IptvEngineSection = lazy(() =>
  import("../components/settings/iptvEngine/IptvEngineSection").then((m) => ({ default: m.IptvEngineSection })),
);
const DuanjuEngineSection = lazy(() =>
  import("../components/settings/duanjuEngine/DuanjuEngineSection").then((m) => ({ default: m.DuanjuEngineSection })),
);
const WebrsEngineSection = lazy(() =>
  import("../components/settings/webrsEngine/WebrsEngineSection").then((m) => ({ default: m.WebrsEngineSection })),
);
const MusicEngineSection = lazy(() =>
  import("../components/settings/musicEngine/MusicEngineSection").then((m) => ({ default: m.MusicEngineSection })),
);
const AccountSourcesSection = lazy(() =>
  import("../components/settings/AccountSourcesSection").then((m) => ({ default: m.AccountSourcesSection })),
);
const SystemAboutSection = lazy(() =>
  import("../components/settings/SystemAboutSection").then((m) => ({ default: m.SystemAboutSection })),
);

export type SettingsTabKey =
  | "appearance"
  | "playback"
  | "danmaku"
  | "account"
  | "system"
  | "nas"
  | "smart-skip"
  | "danmu-engine"
  | "iptv-engine"
  | "duanju-engine"
  | "webrs-engine"
  | "music-engine";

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
  { key: "nas", label: "授权与链接", icon: IcoNas },
  { key: "smart-skip", label: "片头与片尾", icon: IcoSmartSkip },
  { key: "danmu-engine", label: "弹幕源引擎", icon: IcoEngine },
  { key: "iptv-engine", label: "直播源引擎", icon: IcoTv },
  { key: "duanju-engine", label: "短剧源引擎", icon: IcoDuanju },
  { key: "webrs-engine", label: "在线源引擎", icon: IcoWebrs },
  { key: "music-engine", label: "音乐源引擎", icon: IcoMusic },
];

const TABS: SettingsTabItem[] = [...PRIMARY_TABS, ...NAS_TABS];

const TAB_STORE_KEY = "anibox.web.settings.tab";

function isValidTab(v: unknown): v is SettingsTabKey {
  return (
    v === "appearance" ||
    v === "playback" ||
    v === "danmaku" ||
    v === "account" ||
    v === "system" ||
    v === "nas" ||
    v === "smart-skip" ||
    v === "danmu-engine" ||
    v === "iptv-engine" ||
    v === "duanju-engine" ||
    v === "webrs-engine" ||
    v === "music-engine"
  );
}

function readInitialTab(explicit?: SettingsTabKey): SettingsTabKey {
  if (isValidTab(explicit)) return explicit;
  try {
    const v = sessionStorage.getItem(TAB_STORE_KEY);
    if (isValidTab(v)) return v;
  } catch {
    /* ignore */
  }
  return "appearance";
}

function formatBuildTime(raw?: string): { short: string; full: string } | null {
  const text = (raw || "").trim();
  if (!text) return null;
  const d = new Date(text);
  if (Number.isNaN(d.getTime())) {
    const clean = text.replace("T", " ").slice(0, 16);
    return { short: clean, full: text };
  }
  const pad = (n: number) => String(n).padStart(2, "0");
  const datePart = `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
  const hmPart = `${pad(d.getHours())}:${pad(d.getMinutes())}`;
  const sPart = pad(d.getSeconds());
  return {
    short: `${datePart} ${hmPart}`,
    full: `${datePart} ${hmPart}:${sPart}`,
  };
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
  initialTab,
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
  initialTab?: SettingsTabKey;
  closing?: boolean;
}) {
  const [tab, setTab] = useState<SettingsTabKey>(() => readInitialTab(initialTab));
  const [serverInfo, setServerInfo] = useState<ServerStatusInfo & { gateway?: GatewayIdentity }>({});
  const [refreshSeq, setRefreshSeq] = useState(0);
  const navListRef = useRef<HTMLElement | null>(null);

  useEffect(() => {
    if (!isValidTab(initialTab)) return;
    setTab(initialTab);
    try {
      sessionStorage.setItem(TAB_STORE_KEY, initialTab);
    } catch {
      /* ignore */
    }
  }, [initialTab]);

  useEffect(() => {
    const el = navListRef.current?.querySelector<HTMLButtonElement>(".spg-nav-item.on");
    el?.scrollIntoView?.({ behavior: "smooth", inline: "nearest", block: "nearest" });
  }, [tab]);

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
  const cleanVersion = (serverInfo.version || "").replace(/^v/i, "").trim();
  const buildTimeInfo = useMemo(() => {
    const fallback = typeof __FPK_BUILD_TIME__ === "string" ? __FPK_BUILD_TIME__ : "";
    return formatBuildTime(serverInfo.build_time || fallback);
  }, [serverInfo.build_time]);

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
          <div className="spg-nav-top">
            <div className="spg-modal-brand">设置</div>
            {onBack && (
              <button
                type="button"
                className="spg-close-btn spg-mobile-close-btn"
                onClick={onBack}
                title="关闭 (Esc)"
                aria-label="关闭设置"
              >
                <IcoClose size={16} strokeWidth={2} aria-hidden="true" />
              </button>
            )}
          </div>
          <nav
            ref={navListRef}
            className="spg-nav-list"
            role="tablist"
            aria-orientation="vertical"
          >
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

          {(cleanVersion || buildTimeInfo) && (
            <footer
              className="spg-nav-foot"
              title={buildTimeInfo ? `构建时间 ${buildTimeInfo.full}` : undefined}
            >
              {cleanVersion && <div className="spg-nav-foot-ver">v{cleanVersion}</div>}
              {buildTimeInfo && (
                <div className="spg-nav-foot-time">构建 {buildTimeInfo.short}</div>
              )}
            </footer>
          )}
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
            <Suspense fallback={<div className="spg-loading">加载中…</div>}>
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
              {tab === "nas" && (
                <AuthLinksSection canEditSources={canEditSources} refreshSeq={refreshSeq} />
              )}
              {tab === "smart-skip" && (
                <SmartSkipSection
                  canEditSources={canEditSources}
                  refreshSeq={refreshSeq}
                  onOpenSmartSkip={onOpenSmartSkip}
                />
              )}
              {tab === "danmu-engine" && (
                <DanmuEngineSection canEditSources={canEditSources} refreshSeq={refreshSeq} />
              )}
              {tab === "iptv-engine" && (
                <IptvEngineSection canEditSources={canEditSources} refreshSeq={refreshSeq} />
              )}
              {tab === "duanju-engine" && (
                <DuanjuEngineSection canEditSources={canEditSources} refreshSeq={refreshSeq} />
              )}
              {tab === "webrs-engine" && (
                <WebrsEngineSection
                  settings={settings}
                  patchSettings={patchSettings}
                  canEditSources={canEditSources}
                  refreshSeq={refreshSeq}
                />
              )}
              {tab === "music-engine" && (
                <MusicEngineSection canEditSources={canEditSources} refreshSeq={refreshSeq} />
              )}
            </Suspense>
          </main>

          {(cleanVersion || buildTimeInfo) && (
            <footer
              className="spg-mobile-foot"
              title={buildTimeInfo ? `构建时间 ${buildTimeInfo.full}` : undefined}
            >
              {cleanVersion && <span className="spg-nav-foot-ver">v{cleanVersion}</span>}
              {buildTimeInfo && (
                <span className="spg-nav-foot-time">构建 {buildTimeInfo.short}</span>
              )}
            </footer>
          )}
        </div>
      </div>
    </div>
  );
}
