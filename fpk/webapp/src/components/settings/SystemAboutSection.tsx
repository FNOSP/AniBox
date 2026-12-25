// components/settings/SystemAboutSection.tsx —— 「缓存与关于」设置分组。
// 组合关于与项目信息卡片、版本检查更新闭环、服务端状态与浏览器本地缓存管理。
import { useEffect, useState } from "react";
import { Trash2 as IcoTrash } from "@/components/icons";
import {
  clearDiscoverLocalCache,
  clearVisualLocalCache,
  formatCacheBytes,
  inspectLocalCaches,
  type LocalCacheSummary,
} from "../../lib/localCacheStats";
import { checkWebUpdate, peekCachedWebUpdate, type WebUpdateResult } from "../../lib/webUpdate";
import { DisclaimerModal } from "../disclaimer/DisclaimerModal";
import { WebUpdateModal } from "../update/WebUpdateModal";
import { showAppToast } from "../../lib/metaApply";
import { AboutProjectCard, type UpdateCheckFeedback } from "./AboutProjectCard";
import { SettingsGroup, SettingsRow } from "./SettingsControls";

export type ServerStatusInfo = {
  version?: string;
  version_notes?: string;
  build_time?: string;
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
  const [updateFeedback, setUpdateFeedback] = useState<UpdateCheckFeedback | null>(() => {
    const cached = peekCachedWebUpdate(serverInfo.version);
    return cached ? { checkedAt: cached.checkedAt, result: cached.result } : null;
  });

  useEffect(() => {
    if (!serverInfo.version || updateFeedback) return;
    const cached = peekCachedWebUpdate(serverInfo.version);
    if (cached) {
      setUpdateFeedback({ checkedAt: cached.checkedAt, result: cached.result });
    }
  }, [serverInfo.version, updateFeedback]);

  const handleCheckUpdate = async () => {
    if (checkingUpdate) return;
    setCheckingUpdate(true);
    try {
      const res = await checkWebUpdate(true, serverInfo.version);
      setUpdateFeedback({ checkedAt: Date.now(), result: res });
      if (res.hasUpdate && res.downloadUrl) {
        setUpdateInfo(res);
      } else {
        const ver = res.currentVersion || serverInfo.version || "";
        showAppToast(
          ver
            ? `当前已是最新版本 (v${ver})，来源 ${res.sourceLabel}`
            : `当前已是最新版本，来源 ${res.sourceLabel}`,
        );
      }
    } catch (e) {
      const msg = e instanceof Error ? e.message : "检查更新失败，请稍后重试";
      setUpdateFeedback({ checkedAt: Date.now(), error: msg });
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
      <AboutProjectCard
        version={serverInfo.version}
        versionNotes={serverInfo.version_notes}
        checkingUpdate={checkingUpdate}
        updateFeedback={updateFeedback}
        onCheckUpdate={() => void handleCheckUpdate()}
        onOpenUpdateModal={setUpdateInfo}
        onOpenDisclaimer={() => setDisclaimerOpen(true)}
      />

      <SettingsGroup title="运行状态">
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
      </SettingsGroup>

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

      {disclaimerOpen && (
        <DisclaimerModal variant="info" onClose={() => setDisclaimerOpen(false)} />
      )}
      {updateInfo && (
        <WebUpdateModal info={updateInfo} onClose={() => setUpdateInfo(null)} />
      )}
    </div>
  );
}
