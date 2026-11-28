// pages/SettingsPage.tsx —— 设置页容器（网页端适配版）。
// 桌面 SettingsPanel 含 mpv/窗口/更新器等桌面壳专属区块（§5.4 裁剪项不渲染）；
// 网页端第一版保留：外观（主题/轮播样式/轮播 Logo）、数据源（TMDB/Bangumi/Trakt/豆瓣）状态展示。
import { useEffect, useState } from "react";
import { invoke } from "../platform";
import type { AppSettings } from "../types";

type TraktStatus = { connected?: boolean; clientSource?: string; expiresAt?: number };

export function SettingsPage({
  settings,
  patchSettings,
  onClose,
}: {
  settings: AppSettings;
  patchSettings: (patch: Partial<AppSettings>) => Promise<void>;
  onClose: () => void;
}) {
  const [trakt, setTrakt] = useState<TraktStatus | null>(null);
  const [serverInfo, setServerInfo] = useState<{ version?: string; upstream?: string }>({});

  useEffect(() => {
    invoke<TraktStatus>("trakt:get-status").then(setTrakt).catch(() => {});
    fetch("/app/fntvplus/api/status", { credentials: "include" })
      .then((r) => r.json())
      .then(setServerInfo)
      .catch(() => {});
  }, []);

  return (
    <div className="settings-page">
      <div className="settings-head">
        <button type="button" className="settings-back" onClick={onClose}>
          ‹ 返回
        </button>
        <h2>设置</h2>
      </div>

      <section className="settings-sec">
        <h3>外观</h3>
        <label className="settings-row">
          <span>轮播透明标题</span>
          <input
            type="checkbox"
            checked={settings.carouselLogo !== false}
            onChange={(e) => void patchSettings({ carouselLogo: e.target.checked })}
          />
        </label>
        <label className="settings-row">
          <span>首页轮播样式</span>
          <select
            value={settings.carouselStyle === "spotlight" ? "spotlight" : "misty"}
            onChange={(e) => void patchSettings({ carouselStyle: e.target.value as any })}
          >
            <option value="misty">横滑</option>
            <option value="spotlight">放映厅</option>
          </select>
        </label>
        <label className="settings-row">
          <span>启动页</span>
          <select
            value={settings.launchPage === "discover" ? "discover" : "home"}
            onChange={(e) => void patchSettings({ launchPage: e.target.value as any })}
          >
            <option value="home">首页</option>
            <option value="discover">发现</option>
          </select>
        </label>
      </section>

      <section className="settings-sec">
        <h3>数据源</h3>
        <div className="settings-row-static">
          <span>Trakt</span>
          <span className="muted">
            {trakt?.connected ? `已连接（${trakt.clientSource === "builtin" ? "内置应用" : "自填凭证"}）` : "未连接（在桌面端或管理页连接后共享会话）"}
          </span>
        </div>
        <div className="settings-row-static">
          <span>服务端</span>
          <span className="muted">
            {serverInfo.version ? `AniBox fpk ${serverInfo.version}` : "…"}
            {serverInfo.upstream ? ` · 影视上游 ${serverInfo.upstream}` : ""}
          </span>
        </div>
      </section>

      <section className="settings-sec">
        <h3>关于</h3>
        <p className="muted settings-note">
          网页端为自建 SPA（React + Vite），与桌面端共用同一 fpk 服务的签名桥与数据源配置。
          播放器、弹幕、清晰度切换能力见播放页。
        </p>
      </section>
    </div>
  );
}
