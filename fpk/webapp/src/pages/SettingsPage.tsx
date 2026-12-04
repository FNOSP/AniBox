// pages/SettingsPage.tsx —— 设置页容器（网页端适配版）。
// 桌面 SettingsPanel 含 mpv/窗口/更新器等桌面壳专属区块（§5.4 裁剪项不渲染）；
// 网页端第一版保留：外观（主题/轮播样式/轮播 Logo）、数据源（TMDB/Bangumi/Trakt/豆瓣）状态展示。
import { useEffect, useState } from "react";
import { invoke } from "../platform";
import type { GatewayIdentity } from "../components/shell/LoginGate";
import type { AppSettings } from "../types";

type TraktStatus = { connected?: boolean; clientSource?: string; expiresAt?: number };

export function SettingsPage({
  settings,
  patchSettings,
  gatewayUser,
  mediaUsername,
  onLogout,
}: {
  settings: AppSettings;
  patchSettings: (patch: Partial<AppSettings>) => Promise<void>;
  gatewayUser?: GatewayIdentity | null;
  mediaUsername?: string;
  onLogout?: () => void;
}) {
  const [trakt, setTrakt] = useState<TraktStatus | null>(null);
  const [serverInfo, setServerInfo] = useState<{ version?: string; upstream?: string; gateway?: GatewayIdentity }>({});

  useEffect(() => {
    invoke<TraktStatus>("trakt:get-status").then(setTrakt).catch(() => {});
    fetch("/app/fntvplus/api/status", { credentials: "include" })
      .then((r) => r.json())
      .then(setServerInfo)
      .catch(() => {});
  }, []);

  return (
    <div className="settings-page">
      {/* [lc-2564] 去掉页内「‹ 返回」：顶栏左侧的页名本身就是回首页入口，
          页面右上还有全局导航；同屏两个返回入口只会让层级看起来混乱。 */}
      <div className="settings-head">
        <h2>设置</h2>
      </div>

      <section className="settings-sec">
        <h3>外观</h3>
        {/* [lc-2568] 详情页版式（剧集与电影共用；照桌面 SettingsPanel 同项文案与语义）：
            original = 原版（剧集两栏、电影杂志风），polaris = 影院（全屏大图 + 玻璃控制台）。 */}
        <label className="settings-row">
          <span>详情页版式</span>
          <select
            value={settings.detailStyle ?? "polaris"}
            onChange={(e) => void patchSettings({ detailStyle: e.target.value as any })}
          >
            <option value="polaris">影院（默认）</option>
            <option value="original">原版</option>
          </select>
        </label>
        {/* 电影版式只对电影生效；详情页版式选了「影院」时由 polaris 接管，本项不生效。 */}
        <label className="settings-row">
          <span>电影详情页版式</span>
          <select
            value={settings.movieDetailStyle === "classic" ? "classic" : "editorial"}
            disabled={(settings.detailStyle ?? "polaris") === "polaris"}
            onChange={(e) => void patchSettings({ movieDetailStyle: e.target.value as any })}
          >
            <option value="editorial">杂志</option>
            <option value="classic">经典</option>
          </select>
        </label>
        {/* [lc-2569] 界面缩放：桌面尺寸在浏览器全屏下偏小（2K 屏 1736 CSS px 宽），
            用 CSS zoom 等比放大整站。100% 即桌面原始尺寸。 */}
        <label className="settings-row">
          <span>界面缩放</span>
          <select
            value={String(settings.uiScale ?? 1.2)}
            onChange={(e) => void patchSettings({ uiScale: Number(e.target.value) })}
          >
            <option value="1">100%</option>
            <option value="1.1">110%</option>
            <option value="1.15">115%</option>
            <option value="1.2">120%</option>
            <option value="1.25">125%</option>
            <option value="1.35">135%</option>
            <option value="1.5">150%</option>
          </select>
        </label>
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
            value={settings.carouselStyle ?? "spotlight"}
            onChange={(e) => void patchSettings({ carouselStyle: e.target.value as any })}
          >
            <option value="spotlight">放映厅（默认）</option>
            <option value="misty">横滑</option>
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
        <h3>账号与接入</h3>
        <div className="settings-row-static">
          <span>接入模式</span>
          <span className="muted">
            {(gatewayUser ?? serverInfo.gateway)?.viaGateway ? "飞牛统一网关" : "局域网直连"}
          </span>
        </div>
        {(gatewayUser ?? serverInfo.gateway)?.viaGateway && (
          <div className="settings-row-static">
            <span>飞牛系统账号</span>
            <span className="muted">
              {(gatewayUser ?? serverInfo.gateway)?.username || "已验证"}
              {(gatewayUser ?? serverInfo.gateway)?.isAdmin ? "（管理员）" : "（普通用户）"}
            </span>
          </div>
        )}
        <div className="settings-row-static">
          <span>飞牛影视账号</span>
          <span className="muted">{mediaUsername || "已授权"}</span>
        </div>
        {onLogout && (
          <div className="settings-row-static">
            <span>影视会话</span>
            <button
              type="button"
              className="settings-action-btn"
              onClick={() => onLogout()}
            >
              重新授权 / 退出
            </button>
          </div>
        )}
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
            {serverInfo.upstream ? `  上游 ${serverInfo.upstream}` : ""}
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
