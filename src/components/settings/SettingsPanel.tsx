/* 设置面板外壳：仅负责标签路由、头部版本展示、键盘导航与开关动画；
   各业务分栏拆分为独立 Tab 组件，按需挂载以消除打开面板时的全量 IPC 并发与跨 Tab 重渲染。 */
import { useCallback, useEffect, useRef, useState } from "react";
import { getVersion } from "@tauri-apps/api/app";
import { invoke } from "@tauri-apps/api/core";
import {
  KeyRound as IcoNas,
  Layers as IcoLayers,
  MessageSquare as IcoMsg,
  Play as IcoPlay,
  Settings2 as IcoSettings,
  ShieldCheck as IcoShield,
  Subtitles as IcoSubtitles,
  User as IcoUser,
  X as IcoXL,
} from "@/components/icons";
import { GeneralAppearanceTab } from "./GeneralAppearanceTab";
import { PlaybackQualityTab } from "./PlaybackQualityTab";
import { SourcesTab } from "./sources/SourcesTab";
import { DanmuSettingsTab } from "./DanmuSettingsTab";
import { SubtitlesTab } from "./SubtitlesTab";
import { NasServiceTab } from "./NasServiceTab";
import { AccountTab } from "./AccountTab";
import { AboutCacheUpdateTab } from "./AboutCacheUpdateTab";
import { DUR } from "../../lib/motion";
import { ALLOW_THIRD_PARTY_SOURCES } from "../../lib/storeEdition";
import type { AppInfo, AppSettings } from "../../types";

/** 设置面板的标签分类（对齐 Web 设置页 5 字结构与双组秩序，视觉等宽对齐）。 */
const ALL_SET_TABS = [
  { key: "general", label: "通用与外观", icon: IcoSettings, group: "primary" },
  { key: "playback", label: "播放与画质", icon: IcoPlay, group: "primary" },
  { key: "sources", label: "站源与资源", icon: IcoLayers, group: "primary" },
  { key: "danmu", label: "弹幕与屏蔽", icon: IcoMsg, group: "primary" },
  { key: "subtitles", label: "字幕与来源", icon: IcoSubtitles, group: "primary" },
  { key: "nas", label: "NAS 服务", icon: IcoNas, group: "system" },
  { key: "account", label: "账号与登录", icon: IcoUser, group: "system" },
  { key: "about", label: "缓存与关于", icon: IcoShield, group: "system" },
] as const;

export type SetTabKey = (typeof ALL_SET_TABS)[number]["key"];

const SET_TABS = ALLOW_THIRD_PARTY_SOURCES
  ? ALL_SET_TABS
  : ALL_SET_TABS.filter((t) => t.key !== "sources");
const PRIMARY_SET_TABS = SET_TABS.filter((t) => t.group === "primary");
const SYSTEM_SET_TABS = SET_TABS.filter((t) => t.group === "system");

export function SettingsPanel({
  onClose,
  onLogout,
  onLogin,
  loggedIn = true,
  settings,
  onSettings,
  onOpenSmartSkip,
  initialTab,
  theme,
}: {
  onClose: () => void;
  /** [lc-1886] 打开时默认选中的标签（如从侧栏用户行点进来直接落在「账号」）。 */
  initialTab?: SetTabKey;
  /** 退出登录：由 App 负责清会话与切页（面板只发意图，不自己改全局状态） */
  onLogout: () => void;
  /** [lc-1623] 去飞牛登录页：飞牛未登录（游客态）时面板给「登录飞牛」入口。 */
  onLogin?: () => void;
  /** [lc-1623] 飞牛是否已登录（游客态 = false）：账号区据此显示「登录飞牛」而非「退出登录」。 */
  loggedIn?: boolean;
  /** 设置项（App 持有：轮播 Logo / 性能模式都要在面板外生效） */
  settings: AppSettings;
  onSettings: (patch: Partial<AppSettings>) => void | Promise<void>;
  /** 从「NAS 服务」直达侧边栏「片头片尾」管理页 */
  onOpenSmartSkip?: () => void;
  /** [mesh-bg] 当前主题：动态底色预览要按主题选色板（与主背景同源，不能各算一套） */
  theme?: "light" | "dark";
}) {
  const [ver, setVer] = useState("4.0.0");
  const [appMeta, setAppMeta] = useState<AppInfo | null>(null);
  const [closing, setClosing] = useState(false);
  const [subModalOpen, setSubModalOpen] = useState(false);
  const closeTimerRef = useRef<number | null>(null);

  const requestClose = useCallback(() => {
    if (closing) return;
    setClosing(true);
    closeTimerRef.current = window.setTimeout(() => {
      closeTimerRef.current = null;
      onClose();
    }, DUR.tap); // 与 .set-mask-closing 的动画时长对齐
  }, [closing, onClose]);

  useEffect(
    () => () => {
      if (closeTimerRef.current !== null) {
        window.clearTimeout(closeTimerRef.current);
        closeTimerRef.current = null;
      }
    },
    [],
  );

  // 头部版本与构建时间：仅挂载时获取一次，不随子弹窗开关重复调用
  useEffect(() => {
    let alive = true;
    getVersion()
      .then((v) => {
        if (alive) setVer(v);
      })
      .catch(() => {});
    invoke<AppInfo>("app_info")
      .then((info) => {
        if (!alive) return;
        setAppMeta(info);
        if (info?.version) setVer(info.version);
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, []);

  // Esc 监听独立成轻量 effect：子弹窗（免责声明/滤镜速查/关闭更新提醒确认）打开时让出 Esc
  useEffect(() => {
    const h = (e: KeyboardEvent) => {
      if (e.key === "Escape" && !subModalOpen) requestClose();
    };
    window.addEventListener("keydown", h);
    return () => window.removeEventListener("keydown", h);
  }, [requestClose, subModalOpen]);

  const [tab, setTab] = useState<SetTabKey>(initialTab ?? "general");
  const tabsRef = useRef<HTMLDivElement | null>(null);
  const paneRef = useRef<HTMLDivElement | null>(null);

  // 切标签后内容区回到顶部
  useEffect(() => {
    paneRef.current?.scrollTo({ top: 0 });
  }, [tab]);

  /** 标签栏键盘导航（WAI-ARIA tabs 模式）：←/→/↑/↓ 循环、Home/End 跳首尾。 */
  const onTabKeyDown = (e: React.KeyboardEvent<HTMLDivElement>) => {
    const idx = SET_TABS.findIndex((t) => t.key === tab);
    let next = -1;
    if (e.key === "ArrowRight" || e.key === "ArrowDown") next = (idx + 1) % SET_TABS.length;
    else if (e.key === "ArrowLeft" || e.key === "ArrowUp")
      next = (idx - 1 + SET_TABS.length) % SET_TABS.length;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = SET_TABS.length - 1;
    if (next < 0) return;
    e.preventDefault();
    e.stopPropagation();
    setTab(SET_TABS[next].key);
    const btns = tabsRef.current?.querySelectorAll<HTMLButtonElement>(".set-tab");
    btns?.[next]?.focus();
  };

  /* [lc-2635] 构建时间（版本号后括号浅字斜体）。空串 = 后端未注入，不显示。 */
  const buildTime = (appMeta?.buildTime ?? "").trim();

  return (
    <div className={`ddet-mask${closing ? " set-mask-closing" : ""}`} onClick={requestClose}>
      <div className="ddet set-card set-redesign" onClick={(e) => e.stopPropagation()}>
        <button className="ddet-close" title="关闭（Esc）" onClick={requestClose}>
          <IcoXL size={15} strokeWidth={1.8} />
        </button>
        <header className="ddet-hd">
          <div className="ddet-hdm">
            <h2>设置</h2>
            <div className="ddet-meta">
              <span className="ddet-chip dim">v{ver}</span>
              {buildTime && <span className="ddet-build-time">（{buildTime}）</span>}
            </div>
          </div>
        </header>
        <div className="set-layout">
          <div
            ref={tabsRef}
            className="set-tabs"
            role="tablist"
            aria-label="设置分类"
            onKeyDown={onTabKeyDown}
          >
            {PRIMARY_SET_TABS.map((t) => {
              const TabIcon = t.icon;
              return (
                <button
                  key={t.key}
                  type="button"
                  role="tab"
                  id={`set-tab-${t.key}`}
                  aria-selected={tab === t.key}
                  aria-controls={tab === t.key ? `set-panel-${t.key}` : undefined}
                  tabIndex={tab === t.key ? 0 : -1}
                  className={`set-tab${tab === t.key ? " on" : ""}`}
                  onClick={() => setTab(t.key)}
                >
                  <span className="set-tab-ico-wrap" aria-hidden="true">
                    <TabIcon size={15} strokeWidth={1.9} className="set-tab-ico" />
                  </span>
                  <span className="set-tab-label">{t.label}</span>
                </button>
              );
            })}
            <div className="set-tab-sep" role="separator" aria-hidden="true" />
            {SYSTEM_SET_TABS.map((t) => {
              const TabIcon = t.icon;
              return (
                <button
                  key={t.key}
                  type="button"
                  role="tab"
                  id={`set-tab-${t.key}`}
                  aria-selected={tab === t.key}
                  aria-controls={tab === t.key ? `set-panel-${t.key}` : undefined}
                  tabIndex={tab === t.key ? 0 : -1}
                  className={`set-tab${tab === t.key ? " on" : ""}`}
                  onClick={() => setTab(t.key)}
                >
                  <span className="set-tab-ico-wrap" aria-hidden="true">
                    <TabIcon size={15} strokeWidth={1.9} className="set-tab-ico" />
                  </span>
                  <span className="set-tab-label">{t.label}</span>
                </button>
              );
            })}
          </div>
          <div
            ref={paneRef}
            className="ddet-body set-body"
            role="tabpanel"
            id={`set-panel-${tab}`}
            aria-labelledby={`set-tab-${tab}`}
            tabIndex={0}
          >
            {/* key=tab：切换标签时整块重挂载，触发 CSS 入场动画并隔离各分栏生命周期 */}
            <div className="set-tabpane" key={tab}>
              <div className="set-pane-title">
                {SET_TABS.find((t) => t.key === tab)?.label ?? "设置"}
              </div>

              {tab === "general" && (
                <GeneralAppearanceTab
                  settings={settings}
                  onSettings={onSettings}
                  theme={theme}
                  onSubModalChange={setSubModalOpen}
                />
              )}

              {tab === "playback" && (
                <PlaybackQualityTab
                  settings={settings}
                  onSettings={onSettings}
                  onSubModalChange={setSubModalOpen}
                />
              )}

              {tab === "sources" && ALLOW_THIRD_PARTY_SOURCES && (
                <SourcesTab settings={settings} busy={false} onSettings={onSettings} />
              )}

              {tab === "danmu" && (
                <DanmuSettingsTab settings={settings} onSettings={onSettings} />
              )}

              {tab === "subtitles" && (
                <SubtitlesTab settings={settings} onSettings={onSettings} />
              )}

              {tab === "nas" && (
                <NasServiceTab
                  onOpenSmartSkip={
                    onOpenSmartSkip
                      ? () => {
                          requestClose();
                          onOpenSmartSkip();
                        }
                      : undefined
                  }
                />
              )}

              {tab === "account" && (
                <AccountTab loggedIn={loggedIn} onLogout={onLogout} onLogin={onLogin} />
              )}

              {tab === "about" && (
                <AboutCacheUpdateTab
                  ver={ver}
                  appMeta={appMeta}
                  settings={settings}
                  onSubModalChange={setSubModalOpen}
                />
              )}
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
