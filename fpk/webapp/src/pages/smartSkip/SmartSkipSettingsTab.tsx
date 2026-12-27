import { Trash2 as IcoTrash } from "@/components/icons";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../../components/settings/SettingsControls";
import type { SmartSkipConfig, SmartSkipListSnapshot } from "../../lib/smartSkipApi";

export function SmartSkipSettingsTab({
  snap,
  cfgBusy,
  onPatchConfig,
  onClearAll,
}: {
  snap: SmartSkipListSnapshot | null;
  cfgBusy: boolean;
  onPatchConfig: (patch: Partial<SmartSkipConfig>) => void | Promise<void>;
  onClearAll: () => void | Promise<void>;
}) {
  return (
    <div className="sskip-settings-grid">
      <div className="sskip-settings-col">
        <SettingsGroup
          title="播放器跳过行为"
          action={
            (snap?.segments.length ?? 0) > 0 ? (
              <button type="button" className="spg-btn" onClick={() => void onClearAll()}>
                <IcoTrash size={13} />
                <span>清空全部缓存</span>
              </button>
            ) : undefined
          }
        >
          <SettingsRow
            label="启用 NAS 本地分析结果"
            control={
              <SettingsSwitch
                checked={!!snap?.config.enabled}
                onChange={(v) => void onPatchConfig({ enabled: v })}
                ariaLabel="启用 NAS 本地分析结果"
                disabled={cfgBusy}
              />
            }
          />
          <SettingsRow
            label="跳过片头"
            control={
              <SettingsSwitch
                checked={!!snap?.config.skipIntro}
                onChange={(v) => void onPatchConfig({ skipIntro: v })}
                ariaLabel="跳过片头"
                disabled={cfgBusy}
              />
            }
          />
          <SettingsRow
            label="跳过片尾"
            control={
              <SettingsSwitch
                checked={!!snap?.config.skipCredits}
                onChange={(v) => void onPatchConfig({ skipCredits: v })}
                ariaLabel="跳过片尾"
                disabled={cfgBusy}
              />
            }
          />
          <SettingsRow
            label="自动跳过"
            control={
              <SettingsSwitch
                checked={!!snap?.config.autoSkip}
                onChange={(v) => void onPatchConfig({ autoSkip: v })}
                ariaLabel="自动跳过"
                disabled={cfgBusy}
              />
            }
          />
          <SettingsRow
            label="本机分析引擎"
            value={snap?.ffmpegReady ? snap.ffmpegPath || "ffmpeg 已就绪" : "未检测到 ffmpeg"}
          />
          <SettingsRow label="已缓存剧集分段" value={`${snap?.segments.length ?? 0} 集`} />
        </SettingsGroup>

        <SettingsGroup title="分析计划">
          <SettingsRow
            label="定时扫描分析新增本地剧集"
            control={
              <SettingsSwitch
                checked={!!snap?.config.scheduleEnabled}
                onChange={(v) => void onPatchConfig({ scheduleEnabled: v })}
                ariaLabel="定时扫描分析新增本地剧集"
                disabled={cfgBusy}
              />
            }
          />
          <SettingsRow
            label="定时执行周期"
            control={
              <select
                className="sskip-select"
                value={snap?.config.scheduleIntervalHours ?? 24}
                disabled={cfgBusy || !snap?.config.scheduleEnabled}
                onChange={(e) =>
                  void onPatchConfig({ scheduleIntervalHours: Number(e.target.value) })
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
                onChange={(v) => void onPatchConfig({ autoAnalyzeOnPlay: v })}
                ariaLabel="播放本地剧集时后台自动分析"
                disabled={cfgBusy}
              />
            }
          />
        </SettingsGroup>
      </div>

      <div className="sskip-settings-col">
        <SettingsGroup title="音频指纹分析参数">
          <SettingsRow
            label="片头最大扫描窗口"
            control={
              <select
                className="sskip-select"
                value={snap?.config.introWindowSec ?? 360}
                disabled={cfgBusy}
                onChange={(e) => void onPatchConfig({ introWindowSec: Number(e.target.value) })}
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
                className="sskip-select"
                value={snap?.config.outroWindowSec ?? 300}
                disabled={cfgBusy}
                onChange={(e) => void onPatchConfig({ outroWindowSec: Number(e.target.value) })}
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
                className="sskip-select"
                value={snap?.config.minSegmentSec ?? 25}
                disabled={cfgBusy}
                onChange={(e) => void onPatchConfig({ minSegmentSec: Number(e.target.value) })}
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
                className="sskip-select"
                value={snap?.config.maxSegmentSec ?? 180}
                disabled={cfgBusy}
                onChange={(e) => void onPatchConfig({ maxSegmentSec: Number(e.target.value) })}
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
                className="sskip-select"
                value={snap?.config.corrThreshold ?? 0.78}
                disabled={cfgBusy}
                onChange={(e) => void onPatchConfig({ corrThreshold: Number(e.target.value) })}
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
                className="sskip-select"
                value={snap?.config.maxEpisodesPerSeason ?? 0}
                disabled={cfgBusy}
                onChange={(e) =>
                  void onPatchConfig({ maxEpisodesPerSeason: Number(e.target.value) })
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
    </div>
  );
}
