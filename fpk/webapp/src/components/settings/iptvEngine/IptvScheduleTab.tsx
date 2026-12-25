// components/settings/iptvEngine/IptvScheduleTab.tsx —— 每日动态更新计划、测活过滤与分发策略设置。
import { useEffect, useState } from "react";
import { Check as IcoCheck } from "@/components/icons";
import type { IptvEngineConfig } from "../../../lib/iptvEngine/types";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../SettingsControls";

function joinComma(arr: string[]): string {
  return (arr || []).join(", ");
}

function splitComma(raw: string): string[] {
  return raw
    .split(/[,，\n]/)
    .map((s) => s.trim())
    .filter(Boolean);
}

export function IptvScheduleTab({
  canEdit,
  config,
  saving,
  onSaveConfig,
}: {
  canEdit: boolean;
  config: IptvEngineConfig;
  saving: boolean;
  onSaveConfig: (next: IptvEngineConfig, toastText: string) => Promise<void>;
}) {
  const [draft, setDraft] = useState<IptvEngineConfig>(config);
  const [pinnedText, setPinnedText] = useState(joinComma(config.pinnedGroups));
  const [hiddenText, setHiddenText] = useState(joinComma(config.hiddenGroups));
  const [incText, setIncText] = useState(joinComma(config.includeKeywords));
  const [excText, setExcText] = useState(joinComma(config.excludeKeywords));

  useEffect(() => {
    setDraft(config);
    setPinnedText(joinComma(config.pinnedGroups));
    setHiddenText(joinComma(config.hiddenGroups));
    setIncText(joinComma(config.includeKeywords));
    setExcText(joinComma(config.excludeKeywords));
  }, [config]);

  const handleSave = async () => {
    if (!canEdit || saving) return;
    await onSaveConfig(
      {
        ...draft,
        pinnedGroups: splitComma(pinnedText),
        hiddenGroups: splitComma(hiddenText),
        includeKeywords: splitComma(incText),
        excludeKeywords: splitComma(excText),
      },
      "已保存更新与清洗策略",
    );
  };

  return (
    <div className="dme-tab-pane">
      {/* ── 自动动态更新计划 ── */}
      <SettingsGroup
        title="每日动态更新"
        action={
          canEdit && (
            <button
              type="button"
              className="spg-btn is-primary"
              disabled={saving}
              onClick={() => void handleSave()}
            >
              <IcoCheck size={13} />
              <span>{saving ? "保存中…" : "保存策略"}</span>
            </button>
          )
        }
      >
        <SettingsRow
          label="启用自动定时更新"
          control={
            <SettingsSwitch
              ariaLabel="启用自动定时更新"
              checked={draft.scheduleEnabled}
              disabled={!canEdit}
              onChange={(v) => setDraft((p) => ({ ...p, scheduleEnabled: v }))}
            />
          }
        />

        <SettingsRow
          label="更新调度模式"
          control={
            <select
              className="spg-input"
              style={{ width: 180 }}
              disabled={!canEdit || !draft.scheduleEnabled}
              value={draft.updateMode}
              onChange={(e) =>
                setDraft((p) => ({
                  ...p,
                  updateMode: e.target.value === "interval" ? "interval" : "daily",
                }))
              }
            >
              <option value="daily">每天固定时间更新</option>
              <option value="interval">按固定小时间隔更新</option>
            </select>
          }
        />

        {draft.updateMode === "daily" ? (
          <SettingsRow
            label="每日自动更新时间"
            control={
              <div className="iptv-time-row">
                <input
                  type="number"
                  min={0}
                  max={23}
                  className="spg-input"
                  disabled={!canEdit || !draft.scheduleEnabled}
                  value={draft.dailyHour}
                  onChange={(e) =>
                    setDraft((p) => ({
                      ...p,
                      dailyHour: Math.max(0, Math.min(23, Number(e.target.value) || 0)),
                    }))
                  }
                />
                <span>:</span>
                <input
                  type="number"
                  min={0}
                  max={59}
                  className="spg-input"
                  disabled={!canEdit || !draft.scheduleEnabled}
                  value={draft.dailyMinute}
                  onChange={(e) =>
                    setDraft((p) => ({
                      ...p,
                      dailyMinute: Math.max(0, Math.min(59, Number(e.target.value) || 0)),
                    }))
                  }
                />
              </div>
            }
          />
        ) : (
          <SettingsRow
            label="更新间隔（小时）"
            control={
              <input
                type="number"
                min={1}
                max={168}
                className="spg-input"
                style={{ width: 110 }}
                disabled={!canEdit || !draft.scheduleEnabled}
                value={draft.intervalHours}
                onChange={(e) =>
                  setDraft((p) => ({
                    ...p,
                    intervalHours: Math.max(1, Math.min(168, Number(e.target.value) || 24)),
                  }))
                }
              />
            }
          />
        )}
      </SettingsGroup>

      {/* ── 并发测活、测速与网络偏好 ── */}
      <SettingsGroup title="测活淘汰与网络偏好">
        <SettingsRow
          label="拉取后自动并发测活与测速"
          control={
            <SettingsSwitch
              ariaLabel="拉取后自动并发测活与测速"
              checked={draft.probeEnabled}
              disabled={!canEdit}
              onChange={(v) => setDraft((p) => ({ ...p, probeEnabled: v }))}
            />
          }
        />
        <SettingsRow
          label="全线失效时保留首条兜底"
          control={
            <SettingsSwitch
              ariaLabel="全线失效时保留首条兜底"
              checked={draft.probeKeepUnchecked}
              disabled={!canEdit || !draft.probeEnabled}
              onChange={(v) => setDraft((p) => ({ ...p, probeKeepUnchecked: v }))}
            />
          }
        />
        <div className="spg-row is-block">
          <div className="dme-form-grid">
            <div className="dme-form-cell">
              <label className="dme-form-label">测活并发数（2 - 32）</label>
              <input
                type="number"
                min={2}
                max={32}
                className="spg-input"
                disabled={!canEdit || !draft.probeEnabled}
                value={draft.probeConcurrency}
                onChange={(e) =>
                  setDraft((p) => ({ ...p, probeConcurrency: Number(e.target.value) || 10 }))
                }
              />
            </div>
            <div className="dme-form-cell">
              <label className="dme-form-label">单线测活超时（秒）</label>
              <input
                type="number"
                min={2}
                max={15}
                className="spg-input"
                disabled={!canEdit || !draft.probeEnabled}
                value={draft.probeTimeoutSec}
                onChange={(e) =>
                  setDraft((p) => ({ ...p, probeTimeoutSec: Number(e.target.value) || 5 }))
                }
              />
            </div>
            <div className="dme-form-cell">
              <label className="dme-form-label">单频道最多保留线路数</label>
              <input
                type="number"
                min={1}
                max={10}
                className="spg-input"
                disabled={!canEdit}
                value={draft.maxLinesPerChannel}
                onChange={(e) =>
                  setDraft((p) => ({ ...p, maxLinesPerChannel: Number(e.target.value) || 4 }))
                }
              />
            </div>
            <div className="dme-form-cell">
              <label className="dme-form-label">IPv4 / IPv6 排序偏好</label>
              <select
                className="spg-input"
                disabled={!canEdit}
                value={draft.ipPreference}
                onChange={(e) =>
                  setDraft((p) => ({
                    ...p,
                    ipPreference: e.target.value as "auto" | "ipv4" | "ipv6",
                  }))
                }
              >
                <option value="ipv4">优先 IPv4</option>
                <option value="ipv6">优先 IPv6</option>
                <option value="auto">按测速结果排序</option>
              </select>
            </div>
          </div>
        </div>
        <SettingsRow
          label="剔除所有 IPv6 线路（家庭宽带无 IPv6 时推荐开启）"
          control={
            <SettingsSwitch
              ariaLabel="剔除所有 IPv6 线路"
              checked={draft.excludeIPv6}
              disabled={!canEdit}
              onChange={(v) => setDraft((p) => ({ ...p, excludeIPv6: v }))}
            />
          }
        />
        <SettingsRow
          label="剔除所有 IPv4 线路（仅看 IPv6 源）"
          control={
            <SettingsSwitch
              ariaLabel="剔除所有 IPv4 线路"
              checked={draft.excludeIPv4}
              disabled={!canEdit}
              onChange={(v) => setDraft((p) => ({ ...p, excludeIPv4: v }))}
            />
          }
        />
        <SettingsRow
          label="智能合并同名/别名频道（自动归一 CCTV-1 综合与 CCTV1）"
          control={
            <SettingsSwitch
              ariaLabel="智能合并同名频道"
              checked={draft.mergeSameChannel}
              disabled={!canEdit}
              onChange={(v) => setDraft((p) => ({ ...p, mergeSameChannel: v }))}
            />
          }
        />
      </SettingsGroup>

      {/* ── 输出分发与访问安全 ── */}
      <SettingsGroup title="对外分发与过滤编排">
        <SettingsRow
          label="播放流中转模式"
          control={
            <select
              className="spg-input"
              style={{ width: 220 }}
              disabled={!canEdit}
              value={draft.relayMode}
              onChange={(e) =>
                setDraft((p) => ({
                  ...p,
                  relayMode: e.target.value as "direct" | "web_only" | "all",
                }))
              }
            >
              <option value="web_only">仅 Web 端走 NAS 中转（推荐）</option>
              <option value="direct">全端直链播放</option>
              <option value="all">导出列表全走 NAS 代理中转</option>
            </select>
          }
        />
        <SettingsRow
          label="订阅访问令牌（可选）"
          stack
          control={
            <input
              className="spg-input"
              disabled={!canEdit}
              placeholder="留空免令牌直连，填写后外部订阅需携带令牌"
              value={draft.token}
              onChange={(e) => setDraft((p) => ({ ...p, token: e.target.value }))}
            />
          }
        />
        <div className="spg-row is-block">
          <div className="dme-form-grid">
            <div className="dme-form-cell">
              <label className="dme-form-label">置顶分组顺序（逗号分隔）</label>
              <input
                className="spg-input"
                disabled={!canEdit}
                placeholder="央视频道, 卫视频道, 体育频道, FM 广播电台"
                value={pinnedText}
                onChange={(e) => setPinnedText(e.target.value)}
              />
            </div>
            <div className="dme-form-cell">
              <label className="dme-form-label">隐藏分组（逗号分隔）</label>
              <input
                className="spg-input"
                disabled={!canEdit}
                placeholder="如：购物频道, 测试"
                value={hiddenText}
                onChange={(e) => setHiddenText(e.target.value)}
              />
            </div>
            <div className="dme-form-cell">
              <label className="dme-form-label">仅保留关键字（留空不过滤）</label>
              <input
                className="spg-input"
                disabled={!canEdit}
                placeholder="例如：CCTV, 卫视, 体育"
                value={incText}
                onChange={(e) => setIncText(e.target.value)}
              />
            </div>
            <div className="dme-form-cell">
              <label className="dme-form-label">屏蔽关键字（逗号分隔）</label>
              <input
                className="spg-input"
                disabled={!canEdit}
                placeholder="例如：购物, 广告, 试看"
                value={excText}
                onChange={(e) => setExcText(e.target.value)}
              />
            </div>
          </div>
        </div>
      </SettingsGroup>
    </div>
  );
}
