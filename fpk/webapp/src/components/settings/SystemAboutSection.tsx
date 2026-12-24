// components/settings/SystemAboutSection.tsx —— 「缓存与关于」设置分组。
// 提供浏览器本地缓存实时统计与安全清理、服务运行状态以及复用 DisclaimerModal 查看免责声明。
import { useState } from "react";
import { FileText as IcoFile, RefreshCw as IcoRefresh, Trash2 as IcoTrash } from "@/components/icons";
import {
  clearDiscoverLocalCache,
  clearVisualLocalCache,
  formatCacheBytes,
  inspectLocalCaches,
  type LocalCacheSummary,
} from "../../lib/localCacheStats";
import { checkWebUpdate, type WebUpdateResult } from "../../lib/webUpdate";
import { DisclaimerModal } from "../disclaimer/DisclaimerModal";
import { WebUpdateModal } from "../update/WebUpdateModal";
import { showAppToast } from "../../lib/metaApply";
import { SettingsGroup, SettingsRow } from "./SettingsControls";

export type ServerStatusInfo = {
  version?: string;
  upstream?: string;
  upstream_ok?: boolean;
};

export function SystemAboutSection({
  serverInfo,
  isAdmin,
}: {
  serverInfo: ServerStatusInfo;
  isAdmin: boolean;
}) {
  const [cache, setCache] = useState<LocalCacheSummary>(inspectLocalCaches);
  const [disclaimerOpen, setDisclaimerOpen] = useState(false);
  const [checkingUpdate, setCheckingUpdate] = useState(false);
  const [updateInfo, setUpdateInfo] = useState<WebUpdateResult | null>(null);

  const handleCheckUpdate = async () => {
    if (checkingUpdate) return;
    setCheckingUpdate(true);
    try {
      const res = await checkWebUpdate(true, serverInfo.version);
      if (res.hasUpdate && res.downloadUrl) {
        setUpdateInfo(res);
      } else {
        const ver = res.currentVersion || serverInfo.version || "";
        showAppToast(ver ? `当前已是最新版本 (v${ver})` : "当前已是最新版本");
      }
    } catch (e) {
      const msg = e instanceof Error ? e.message : "检查更新失败，请稍后重试";
      showAppToast(msg);
    } finally {
      setCheckingUpdate(false);
    }
  };

  const handleClearDiscover = () => {
    clearDiscoverLocalCache();
    setCache(inspectLocalCaches());
    showAppToast("已清理发现与追剧本地缓存");
  };

  const handleClearVisual = () => {
    clearVisualLocalCache();
    setCache(inspectLocalCaches());
    showAppToast("已清理首页视觉与艺术图镜像缓存");
  };

  const upstreamState =
    serverInfo.upstream_ok === true
      ? "正常"
      : serverInfo.upstream_ok === false
        ? "未连通"
        : "检测中";

  return (
    <div className="spg-section">
      <SettingsGroup title="浏览器缓存">
        <SettingsRow
          label="发现与追剧缓存"
          control={
            <div className="spg-inline-group">
              <span className="spg-val-text">
                {cache.discoverCount} 项（{formatCacheBytes(cache.discoverBytes)}）
              </span>
              <button
                type="button"
                className="spg-btn"
                disabled={cache.discoverCount === 0}
                onClick={handleClearDiscover}
              >
                <IcoTrash size={13} />
                清理
              </button>
            </div>
          }
        />
        <SettingsRow
          label="首页与艺术图缓存"
          control={
            <div className="spg-inline-group">
              <span className="spg-val-text">
                {cache.visualCount} 项（{formatCacheBytes(cache.visualBytes)}）
              </span>
              <button
                type="button"
                className="spg-btn"
                disabled={cache.visualCount === 0}
                onClick={handleClearVisual}
              >
                <IcoTrash size={13} />
                清理
              </button>
            </div>
          }
        />
      </SettingsGroup>

      <SettingsGroup title="服务与关于">
        <SettingsRow
          label="当前版本"
          control={
            <div className="spg-inline-group">
              <span className="spg-val-text">
                {serverInfo.version ? `AniBox ${serverInfo.version}` : "—"}
              </span>
              <button
                type="button"
                className="spg-btn"
                disabled={checkingUpdate}
                onClick={handleCheckUpdate}
              >
                <IcoRefresh size={13} />
                {checkingUpdate ? "检查中…" : "检查更新"}
              </button>
            </div>
          }
        />
        <SettingsRow
          label="上游服务"
          control={
            <span className="spg-status-pill">
              <i
                className={`spg-dot${
                  serverInfo.upstream_ok === true
                    ? " ok"
                    : serverInfo.upstream_ok === false
                      ? " err"
                      : ""
                }`}
              />
              {upstreamState}
            </span>
          }
        />
        {isAdmin && serverInfo.upstream && (
          <SettingsRow
            label="上游地址"
            control={<span className="spg-val-mono">{serverInfo.upstream}</span>}
          />
        )}
        <SettingsRow
          label="免责声明"
          control={
            <button type="button" className="spg-btn" onClick={() => setDisclaimerOpen(true)}>
              <IcoFile size={13} />
              查看声明
            </button>
          }
        />
      </SettingsGroup>

      {disclaimerOpen && (
        <DisclaimerModal variant="info" onClose={() => setDisclaimerOpen(false)} />
      )}
      {updateInfo && (
        <WebUpdateModal info={updateInfo} onClose={() => setUpdateInfo(null)} />
      )}
    </div>
  );
}
