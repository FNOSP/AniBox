// components/settings/SmartSkipSection.tsx —— 「片头与片尾」设置分组。
// 管理 NAS 本地智能跳过片头片尾策略、自动分析计划、音频指纹参数与分段缓存，并提供独立分析管理页入口。
import { useCallback, useEffect, useState } from "react";
import {
  ChevronRight as IcoChevronRight,
  RefreshCw as IcoRefresh,
  Trash2 as IcoTrash,
} from "@/components/icons";
import {
  clearAllSmartSkipCache,
  fetchSmartSkipList,
  updateSmartSkipConfig,
  type SmartSkipConfig,
  type SmartSkipListSnapshot,
} from "../../lib/smartSkipApi";
import { showAppToast } from "../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "./SettingsControls";

export function SmartSkipSection({
  canEditSources,
  refreshSeq = 0,
  onOpenSmartSkip,
}: {
  canEditSources: boolean;
  refreshSeq?: number;
  onOpenSmartSkip?: () => void;
}) {
  const [snap, setSnap] = useState<SmartSkipListSnapshot | null>(null);
  const [busy, setBusy] = useState(false);

  const reload = useCallback(async () => {
    try {
      const data = await fetchSmartSkipList();
      setSnap(data);
    } catch {
      /* ignore */
    }
  }, []);

  useEffect(() => {
    void reload();
  }, [reload, refreshSeq]);

  const handlePatch = async (patch: Partial<SmartSkipConfig>) => {
    if (!canEditSources || !snap || busy) return;
    const nextCfg: SmartSkipConfig = { ...snap.config, ...patch };
    setSnap({ ...snap, config: nextCfg });
    setBusy(true);
    try {
      const saved = await updateSmartSkipConfig(nextCfg);
      setSnap((prev) => (prev ? { ...prev, config: saved } : prev));
    } catch (e) {
      showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
      await reload();
    } finally {
      setBusy(false);
    }
  };

  const handleClear = async () => {
    if (!canEditSources || busy) return;
    setBusy(true);
    try {
      await clearAllSmartSkipCache();
      setSnap((prev) => (prev ? { ...prev, segments: [] } : prev));
      showAppToast("已清空片头片尾分析缓存");
    } catch (e) {
      showAppToast(`清空失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const segmentCount = snap?.segments.length ?? 0;

  return (
    <div className="spg-section">
      <SettingsGroup
        title="跳过策略与状态"
        action={
          <div className="spg-inline-group">
            <button
              type="button"
              className="spg-btn"
              disabled={busy}
              onClick={() => void reload()}
            >
              <IcoRefresh size={13} />
              <span>刷新</span>
            </button>
            {canEditSources && segmentCount > 0 && (
              <button
                type="button"
                className="spg-btn"
                disabled={busy}
                onClick={() => void handleClear()}
              >
                <IcoTrash size={13} />
                <span>清空缓存</span>
              </button>
            )}
            {onOpenSmartSkip && (
              <button
                type="button"
                className="spg-btn is-primary"
                onClick={onOpenSmartSkip}
              >
                <span>打开分析管理页</span>
                <IcoChevronRight size={14} />
              </button>
            )}
          </div>
        }
      >
        <SettingsRow
          label="启用本地分析结果"
          control={
            <SettingsSwitch
              checked={!!snap?.config.enabled}
              onChange={(v) => void handlePatch({ enabled: v })}
              ariaLabel="启用本地分析结果"
              disabled={!canEditSources || busy}
            />
          }
        />
        <SettingsRow
          label="跳过片头"
          control={
            <SettingsSwitch
              checked={!!snap?.config.skipIntro}
              onChange={(v) => void handlePatch({ skipIntro: v })}
              ariaLabel="跳过片头"
              disabled={!canEditSources || busy}
            />
          }
        />
        <SettingsRow
          label="跳过片尾"
          control={
            <SettingsSwitch
              checked={!!snap?.config.skipCredits}
              onChange={(v) => void handlePatch({ skipCredits: v })}
              ariaLabel="跳过片尾"
              disabled={!canEditSources || busy}
            />
          }
        />
        <SettingsRow
          label="自动跳过"
          control={
            <SettingsSwitch
              checked={!!snap?.config.autoSkip}
              onChange={(v) => void handlePatch({ autoSkip: v })}
              ariaLabel="自动跳过"
              disabled={!canEditSources || busy}
            />
          }
        />
        <SettingsRow
          label="本机分析引擎"
          control={
            <span className="spg-status-pill">
              <i className={`spg-dot${snap?.ffmpegReady ? " ok" : ""}`} />
              {snap?.ffmpegReady ? snap.ffmpegPath || "ffmpeg 已就绪" : "未检测到 ffmpeg"}
            </span>
          }
        />
        <SettingsRow
          label="已缓存剧集分段"
          control={<span className="spg-val-text">{segmentCount} 集</span>}
        />
      </SettingsGroup>

      <SettingsGroup title="分析计划">
        <SettingsRow
          label="定时扫描分析新增本地剧集"
          control={
            <SettingsSwitch
              checked={!!snap?.config.scheduleEnabled}
              onChange={(v) => void handlePatch({ scheduleEnabled: v })}
              ariaLabel="定时扫描分析新增本地剧集"
              disabled={!canEditSources || busy}
            />
          }
        />
        <SettingsRow
          label="定时执行周期"
          control={
            <select
              className="spg-select"
              value={snap?.config.scheduleIntervalHours ?? 24}
              disabled={!canEditSources || busy || !snap?.config.scheduleEnabled}
              onChange={(e) =>
                void handlePatch({ scheduleIntervalHours: Number(e.target.value) })
              }
            >
              <option value={6}>每 6 小时</option>
              <option value={12}>每 12 小时</option>
              <option value={24}>每天一次</option>
              <option value={72}>每 3 天</option>
            </select>
          }
        />
        <SettingsRow
          label="播放本地剧集时后台自动分析"
          control={
            <SettingsSwitch
              checked={!!snap?.config.autoAnalyzeOnPlay}
              onChange={(v) => void handlePatch({ autoAnalyzeOnPlay: v })}
              ariaLabel="播放本地剧集时后台自动分析"
              disabled={!canEditSources || busy}
            />
          }
        />
      </SettingsGroup>

      <SettingsGroup title="音频指纹参数">
        <SettingsRow
          label="片头最大扫描窗口"
          control={
            <select
              className="spg-select"
              value={snap?.config.introWindowSec ?? 360}
              disabled={!canEditSources || busy}
              onChange={(e) => void handlePatch({ introWindowSec: Number(e.target.value) })}
            >
              <option value={180}>前 3 分钟</option>
              <option value={300}>前 5 分钟</option>
              <option value={360}>前 6 分钟（默认）</option>
              <option value={480}>前 8 分钟</option>
              <option value={600}>前 10 分钟</option>
            </select>
          }
        />
        <SettingsRow
          label="片尾最大扫描窗口"
          control={
            <select
              className="spg-select"
              value={snap?.config.outroWindowSec ?? 300}
              disabled={!canEditSources || busy}
              onChange={(e) => void handlePatch({ outroWindowSec: Number(e.target.value) })}
            >
              <option value={180}>后 3 分钟</option>
              <option value={300}>后 5 分钟（默认）</option>
              <option value={420}>后 7 分钟</option>
              <option value={600}>后 10 分钟</option>
            </select>
          }
        />
        <SettingsRow
          label="最短有效 OP / ED 时长"
          control={
            <select
              className="spg-select"
              value={snap?.config.minSegmentSec ?? 25}
              disabled={!canEditSources || busy}
              onChange={(e) => void handlePatch({ minSegmentSec: Number(e.target.value) })}
            >
              <option value={15}>15 秒</option>
              <option value={25}>25 秒（默认）</option>
              <option value={35}>35 秒</option>
              <option value={45}>45 秒</option>
            </select>
          }
        />
        <SettingsRow
          label="最长有效 OP / ED 时长"
          control={
            <select
              className="spg-select"
              value={snap?.config.maxSegmentSec ?? 180}
              disabled={!canEditSources || busy}
              onChange={(e) => void handlePatch({ maxSegmentSec: Number(e.target.value) })}
            >
              <option value={120}>120 秒</option>
              <option value={150}>150 秒</option>
              <option value={180}>180 秒（默认）</option>
              <option value={240}>240 秒</option>
            </select>
          }
        />
        <SettingsRow
          label="匹配严格度"
          control={
            <select
              className="spg-select"
              value={snap?.config.corrThreshold ?? 0.78}
              disabled={!canEditSources || busy}
              onChange={(e) => void handlePatch({ corrThreshold: Number(e.target.value) })}
            >
              <option value={0.68}>宽松 (0.68)</option>
              <option value={0.78}>标准 (0.78)</option>
              <option value={0.85}>严格 (0.85)</option>
            </select>
          }
        />
        <SettingsRow
          label="单季最大分析集数"
          control={
            <select
              className="spg-select"
              value={snap?.config.maxEpisodesPerSeason ?? 0}
              disabled={!canEditSources || busy}
              onChange={(e) =>
                void handlePatch({ maxEpisodesPerSeason: Number(e.target.value) })
              }
            >
              <option value={0}>全部（默认不限）</option>
              <option value={24}>24 集</option>
              <option value={50}>50 集</option>
              <option value={100}>100 集</option>
              <option value={200}>200 集</option>
            </select>
          }
        />
      </SettingsGroup>
    </div>
  );
}
