import { Trash2 as IcoTrash } from "@/components/icons";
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
        <div className="set-group">
          <div className="set-row">
            <div>
              <div className="set-label">启用 NAS 本地分析结果</div>
            </div>
            <button
              type="button"
              className={`set-sw${snap?.config.enabled ? " on" : ""}`}
              disabled={cfgBusy}
              onClick={() => void onPatchConfig({ enabled: !snap?.config.enabled })}
            />
          </div>
          <div className="set-row">
            <div>
              <div className="set-label">跳过片头</div>
            </div>
            <button
              type="button"
              className={`set-sw${snap?.config.skipIntro ? " on" : ""}`}
              disabled={cfgBusy}
              onClick={() => void onPatchConfig({ skipIntro: !snap?.config.skipIntro })}
            />
          </div>
          <div className="set-row">
            <div>
              <div className="set-label">跳过片尾</div>
            </div>
            <button
              type="button"
              className={`set-sw${snap?.config.skipCredits ? " on" : ""}`}
              disabled={cfgBusy}
              onClick={() => void onPatchConfig({ skipCredits: !snap?.config.skipCredits })}
            />
          </div>
          <div className="set-row">
            <div>
              <div className="set-label">自动跳过</div>
            </div>
            <button
              type="button"
              className={`set-sw${snap?.config.autoSkip ? " on" : ""}`}
              disabled={cfgBusy}
              onClick={() => void onPatchConfig({ autoSkip: !snap?.config.autoSkip })}
            />
          </div>
          <div className="set-row">
            <div>
              <div className="set-label">已缓存剧集分段</div>
              <div className="set-desc">
                {snap?.segments.length ?? 0} 集（引擎：
                {snap?.ffmpegReady ? "ffmpeg 已就绪" : "未检测到 ffmpeg"}）
              </div>
            </div>
            {(snap?.segments.length ?? 0) > 0 && (
              <button type="button" className="sskip-mini-btn" onClick={() => void onClearAll()}>
                <IcoTrash size={12} />
                <span>清空缓存</span>
              </button>
            )}
          </div>
        </div>

        <div className="set-group">
          <div className="set-row">
            <div className="set-label">定时扫描分析新增本地剧集</div>
            <button
              type="button"
              className={`set-sw${snap?.config.scheduleEnabled ? " on" : ""}`}
              disabled={cfgBusy}
              onClick={() => void onPatchConfig({ scheduleEnabled: !snap?.config.scheduleEnabled })}
            />
          </div>
          <div className="set-row">
            <div className="set-label">定时执行周期</div>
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
          </div>
          <div className="set-row">
            <div className="set-label">播放本地剧集时后台自动分析</div>
            <button
              type="button"
              className={`set-sw${snap?.config.autoAnalyzeOnPlay ? " on" : ""}`}
              disabled={cfgBusy}
              onClick={() =>
                void onPatchConfig({ autoAnalyzeOnPlay: !snap?.config.autoAnalyzeOnPlay })
              }
            />
          </div>
        </div>
      </div>

      <div className="sskip-settings-col">
        <div className="set-group">
          <div className="set-row">
            <div className="set-label">片头最大扫描窗口</div>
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
          </div>
          <div className="set-row">
            <div className="set-label">片尾最大扫描窗口</div>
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
          </div>
          <div className="set-row">
            <div className="set-label">最短有效 OP / ED 时长</div>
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
          </div>
          <div className="set-row">
            <div className="set-label">最长有效 OP / ED 时长</div>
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
          </div>
          <div className="set-row">
            <div className="set-label">匹配严格度</div>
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
          </div>
          <div className="set-row">
            <div className="set-label">单季最大分析集数</div>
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
          </div>
        </div>
      </div>
    </div>
  );
}
