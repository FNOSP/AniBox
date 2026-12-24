// pages/SmartSkipPage.tsx —— NAS 本地片头片尾分析独立管理页。
// 严格仅针对 NAS 本机真实硬盘文件（自动排除网盘/STRM/FUSE/远程挂载），
// 集中提供：本地剧集筛选与一键分析、任务队列与分段明细查看、跳过策略设置。
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  ArrowLeft as IcoBack,
  Check as IcoCheck,
  ChevronDown as IcoChevronDown,
  ChevronRight as IcoChevronRight,
  Play as IcoPlay,
  RefreshCw as IcoRefresh,
  Search as IcoSearch,
  SlidersHorizontal as IcoSliders,
  Sparkles as IcoSparkles,
  Trash2 as IcoTrash,
} from "@/components/icons";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../components/settings/SettingsControls";
import { showAppToast } from "../lib/metaApply";
import {
  clearAllSmartSkipCache,
  deleteSmartSkipCache,
  fetchSmartSkipList,
  formatSkipRange,
  scanLocalSeriesForSkip,
  triggerAnalyzeSeason,
  updateSmartSkipConfig,
  type ExcludedSeriesItem,
  type LocalSeriesItem,
  type SmartSkipConfig,
  type SmartSkipListSnapshot,
  type SmartSkipSegmentItem,
  type SmartSkipTaskItem,
} from "../lib/smartSkipApi";

type SkipTab = "local" | "results" | "settings";

function taskStatusLabel(status: string): string {
  switch (status) {
    case "PENDING":
      return "排队中";
    case "RUNNING":
      return "分析中";
    case "COMPLETED":
      return "已完成";
    case "FAILED":
      return "失败";
    default:
      return status || "空闲";
  }
}

export function SmartSkipPage({
  onBack,
  refreshSeq = 0,
}: {
  onBack: () => void;
  refreshSeq?: number;
}) {
  const [tab, setTab] = useState<SkipTab>("local");
  const [snap, setSnap] = useState<SmartSkipListSnapshot | null>(null);
  const [loading, setLoading] = useState(true);

  const [scanning, setScanning] = useState(false);
  const [scannedOnce, setScannedOnce] = useState(false);
  const [localSeries, setLocalSeries] = useState<LocalSeriesItem[]>([]);
  const [excludedSeries, setExcludedSeries] = useState<ExcludedSeriesItem[]>([]);
  const [showExcluded, setShowExcluded] = useState(false);
  const [submittingSeason, setSubmittingSeason] = useState<Record<string, boolean>>({});
  const [batchBusy, setBatchBusy] = useState(false);
  const [cfgBusy, setCfgBusy] = useState(false);

  const pollTimer = useRef<number | null>(null);

  const loadList = useCallback(async (silent = false) => {
    if (!silent) setLoading(true);
    try {
      const data = await fetchSmartSkipList();
      setSnap(data);
    } catch (e) {
      if (!silent) showAppToast(String(e));
    } finally {
      if (!silent) setLoading(false);
    }
  }, []);

  const runScanLocal = useCallback(async (silent = false) => {
    setScanning(true);
    try {
      const res = await scanLocalSeriesForSkip();
      setLocalSeries(res.localSeries || []);
      setExcludedSeries(res.excludedSeries || []);
      setScannedOnce(true);
      if (!silent) {
        showAppToast(`已筛选出 ${res.localCount} 部 NAS 本地剧集，自动排除 ${res.excludedCount} 部网盘/远程剧集`);
      }
    } catch (e) {
      showAppToast(String(e));
    } finally {
      setScanning(false);
    }
  }, []);

  useEffect(() => {
    void loadList(false);
    void runScanLocal(true);
  }, [loadList, runScanLocal, refreshSeq]);

  const hasActiveTask = useMemo(
    () => (snap?.tasks || []).some((t) => t.status === "PENDING" || t.status === "RUNNING"),
    [snap?.tasks],
  );

  // 有进行中的分析任务时每 2.5 秒自动轮询刷新进度与结果
  useEffect(() => {
    if (pollTimer.current !== null) {
      window.clearInterval(pollTimer.current);
      pollTimer.current = null;
    }
    if (!hasActiveTask) return;
    pollTimer.current = window.setInterval(() => {
      void loadList(true);
    }, 2500);
    return () => {
      if (pollTimer.current !== null) {
        window.clearInterval(pollTimer.current);
        pollTimer.current = null;
      }
    };
  }, [hasActiveTask, loadList]);

  const taskBySeason = useMemo(() => {
    const map = new Map<string, SmartSkipTaskItem>();
    for (const t of snap?.tasks || []) {
      if (t.guid) map.set(t.guid, t);
    }
    return map;
  }, [snap?.tasks]);

  const groupedSegments = useMemo(() => {
    const map = new Map<
      string,
      {
        key: string;
        seasonGuid: string;
        title: string;
        items: SmartSkipSegmentItem[];
      }
    >();
    for (const seg of snap?.segments || []) {
      const key = seg.seasonGuid || seg.seriesTitle || seg.episodeGuid;
      let group = map.get(key);
      if (!group) {
        const labelParts = [seg.seriesTitle, seg.seasonTitle].filter(Boolean);
        group = {
          key,
          seasonGuid: seg.seasonGuid || "",
          title: labelParts.length > 0 ? labelParts.join(" / ") : `剧集分组 ${key.slice(0, 8)}`,
          items: [],
        };
        map.set(key, group);
      }
      group.items.push(seg);
    }
    return Array.from(map.values());
  }, [snap?.segments]);

  const handleAnalyzeSeason = async (
    seasonGuid: string,
    seriesTitle: string,
    seasonTitle: string,
    force = false,
  ) => {
    if (submittingSeason[seasonGuid]) return;
    setSubmittingSeason((prev) => ({ ...prev, [seasonGuid]: true }));
    try {
      const res = await triggerAnalyzeSeason({
        seasonGuid,
        seriesTitle,
        seasonTitle,
        force,
      });
      showAppToast(`已加入分析队列：${seriesTitle} ${seasonTitle}（本地 ${res.localEpisodes} 集）`);
      await loadList(true);
    } catch (e) {
      showAppToast(String(e));
    } finally {
      setSubmittingSeason((prev) => ({ ...prev, [seasonGuid]: false }));
    }
  };

  const handleAnalyzeAllUnanalyzed = async () => {
    if (batchBusy) return;
    const targets: { seasonGuid: string; seriesTitle: string; seasonTitle: string }[] = [];
    for (const s of localSeries) {
      for (const sea of s.seasons) {
        const t = taskBySeason.get(sea.seasonGuid);
        if (sea.analyzedCount === 0 && t?.status !== "PENDING" && t?.status !== "RUNNING") {
          targets.push({
            seasonGuid: sea.seasonGuid,
            seriesTitle: s.title,
            seasonTitle: sea.title,
          });
        }
      }
    }
    if (targets.length === 0) {
      showAppToast("所有 NAS 本地剧集均已分析或在队列中");
      return;
    }
    setBatchBusy(true);
    let okCount = 0;
    try {
      for (const item of targets) {
        try {
          await triggerAnalyzeSeason(item);
          okCount++;
        } catch {
          /* skip failed season */
        }
      }
      showAppToast(`已提交 ${okCount} 个本地剧集季进入分析队列`);
      await loadList(true);
    } finally {
      setBatchBusy(false);
    }
  };

  const handlePatchConfig = async (patch: Partial<SmartSkipConfig>) => {
    if (!snap?.config || cfgBusy) return;
    const next = { ...snap.config, ...patch };
    setSnap({ ...snap, config: next });
    setCfgBusy(true);
    try {
      const saved = await updateSmartSkipConfig(next);
      setSnap((prev) => (prev ? { ...prev, config: saved } : prev));
    } catch (e) {
      showAppToast(String(e));
      await loadList(true);
    } finally {
      setCfgBusy(false);
    }
  };

  const handleDeleteSegment = async (params: { episodeGuid?: string; seasonGuid?: string }) => {
    try {
      await deleteSmartSkipCache(params);
      showAppToast("已删除分析缓存");
      await loadList(true);
    } catch (e) {
      showAppToast(String(e));
    }
  };

  const handleClearAll = async () => {
    try {
      await clearAllSmartSkipCache();
      showAppToast("已清空全部片头片尾缓存");
      await loadList(true);
    } catch (e) {
      showAppToast(String(e));
    }
  };

  const unanalyzedSeasonCount = useMemo(() => {
    let cnt = 0;
    for (const s of localSeries) {
      for (const sea of s.seasons) {
        if (sea.analyzedCount === 0) cnt++;
      }
    }
    return cnt;
  }, [localSeries]);

  return (
    <div className="sskip-page">
      <div className="sskip-head">
        <div className="sskip-head-left">
          <button type="button" className="sskip-back-btn" onClick={onBack} aria-label="返回">
            <IcoBack size={16} />
          </button>
          <div className="sskip-title-wrap">
            <h1 className="sskip-title">片头片尾分析</h1>
            <span className={`sskip-pill ${snap?.ffmpegReady ? "is-ok" : "is-warn"}`}>
              {snap?.ffmpegReady ? "ffmpeg 已就绪" : "未检测到 ffmpeg"}
            </span>
          </div>
        </div>
        <div className="sskip-head-actions">
          <button
            type="button"
            className="sskip-btn"
            disabled={scanning}
            onClick={() => void runScanLocal(false)}
          >
            <IcoSearch size={14} />
            <span>{scanning ? "筛选中…" : "重新筛选本地剧集"}</span>
          </button>
          <button
            type="button"
            className="sskip-btn"
            disabled={loading}
            onClick={() => void loadList(false)}
          >
            <IcoRefresh size={14} />
            <span>刷新</span>
          </button>
        </div>
      </div>

      {/* 顶部三项概览 */}
      <div className="sskip-stats">
        <div className="sskip-stat-card">
          <div className="sskip-stat-label">NAS 本地剧集</div>
          <div className="sskip-stat-val">{scannedOnce ? localSeries.length : "—"}</div>
        </div>
        <div className="sskip-stat-card">
          <div className="sskip-stat-label">已分析分集</div>
          <div className="sskip-stat-val">{snap?.segments.length ?? 0}</div>
        </div>
        <div className="sskip-stat-card">
          <div className="sskip-stat-label">已排除网盘 / STRM</div>
          <div className="sskip-stat-val">{scannedOnce ? excludedSeries.length : "—"}</div>
        </div>
      </div>

      {/* 分页切换 */}
      <div className="sskip-tabs" role="tablist">
        <button
          type="button"
          role="tab"
          aria-selected={tab === "local"}
          className={`sskip-tab${tab === "local" ? " active" : ""}`}
          onClick={() => setTab("local")}
        >
          <IcoSparkles size={14} />
          <span>本地剧集</span>
          {localSeries.length > 0 && <span className="sskip-tab-cnt">{localSeries.length}</span>}
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={tab === "results"}
          className={`sskip-tab${tab === "results" ? " active" : ""}`}
          onClick={() => setTab("results")}
        >
          <IcoCheck size={14} />
          <span>任务与结果</span>
          {(snap?.segments.length ?? 0) > 0 && (
            <span className="sskip-tab-cnt">{snap?.segments.length}</span>
          )}
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={tab === "settings"}
          className={`sskip-tab${tab === "settings" ? " active" : ""}`}
          onClick={() => setTab("settings")}
        >
          <IcoSliders size={14} />
          <span>跳过设置</span>
        </button>
      </div>

      {/* Tab 1：本地剧集筛选与分析 */}
      {tab === "local" && (
        <div className="sskip-body">
          <div className="sskip-toolbar">
            <div className="sskip-toolbar-meta">
              仅列出 NAS 本地硬盘文件（自动过滤网盘 / STRM / FUSE 远程挂载）
            </div>
            {unanalyzedSeasonCount > 0 && (
              <button
                type="button"
                className="sskip-btn sskip-btn-primary"
                disabled={batchBusy || !snap?.ffmpegReady}
                onClick={() => void handleAnalyzeAllUnanalyzed()}
              >
                <IcoPlay size={13} />
                <span>{batchBusy ? "提交中…" : `分析全部未分析 (${unanalyzedSeasonCount} 季)`}</span>
              </button>
            )}
          </div>

          {scanning && !scannedOnce ? (
            <div className="sskip-empty">正在扫描飞牛媒体库并区分 NAS 本地文件与网盘文件…</div>
          ) : localSeries.length === 0 ? (
            <div className="sskip-empty">
              未检测到可分析的 NAS 本地多集剧集（单集电影及网盘/STRM 剧集已自动排除）
            </div>
          ) : (
            <div className="sskip-series-list">
              {localSeries.map((series) => (
                <div key={series.seriesGuid} className="sskip-card">
                  <div className="sskip-series-head">
                    <div className="sskip-series-title-row">
                      <span className="sskip-series-title">{series.title}</span>
                      {series.year && <span className="sskip-badge">{series.year}</span>}
                      <span className="sskip-badge is-local">{series.fsType || "local"}</span>
                    </div>
                  </div>
                  <div className="sskip-season-list">
                    {series.seasons.map((sea) => {
                      const task = taskBySeason.get(sea.seasonGuid);
                      const running = task?.status === "PENDING" || task?.status === "RUNNING";
                      const busy = !!submittingSeason[sea.seasonGuid] || running;
                      return (
                        <div key={sea.seasonGuid} className="sskip-season-row">
                          <div className="sskip-season-info">
                            <span className="sskip-season-name">{sea.title}</span>
                            <span className="sskip-season-meta">
                              共 {sea.episodeCount} 集，已分析 {sea.analyzedCount} 集
                            </span>
                            {running && (
                              <span className="sskip-task-inline">
                                {taskStatusLabel(task.status)} {task.progress}%
                              </span>
                            )}
                            {task?.status === "FAILED" && task.message && (
                              <span className="sskip-task-err">{task.message}</span>
                            )}
                          </div>
                          <button
                            type="button"
                            className={`sskip-btn${sea.analyzedCount === 0 ? " sskip-btn-primary" : ""}`}
                            disabled={busy || !snap?.ffmpegReady}
                            onClick={() =>
                              void handleAnalyzeSeason(
                                sea.seasonGuid,
                                series.title,
                                sea.title,
                                sea.analyzedCount > 0,
                              )
                            }
                          >
                            <IcoRefresh size={13} />
                            <span>
                              {running
                                ? `分析中 ${task?.progress ?? 0}%`
                                : sea.analyzedCount > 0
                                  ? "重新分析"
                                  : "分析本季"}
                            </span>
                          </button>
                        </div>
                      );
                    })}
                  </div>
                </div>
              ))}
            </div>
          )}

          {/* 已自动排除的网盘/STRM 折叠区 */}
          {excludedSeries.length > 0 && (
            <div className="sskip-excluded-wrap">
              <button
                type="button"
                className="sskip-excluded-toggle"
                onClick={() => setShowExcluded((v) => !v)}
              >
                {showExcluded ? <IcoChevronDown size={14} /> : <IcoChevronRight size={14} />}
                <span>已自动排除 {excludedSeries.length} 部非本地剧集（网盘 / STRM / 远程挂载）</span>
              </button>
              {showExcluded && (
                <div className="sskip-excluded-list">
                  {excludedSeries.map((ex) => (
                    <div key={ex.seriesGuid} className="sskip-excluded-row">
                      <span className="sskip-excluded-name">{ex.title}</span>
                      <span className="sskip-excluded-reason">{ex.reason}</span>
                    </div>
                  ))}
                </div>
              )}
            </div>
          )}
        </div>
      )}

      {/* Tab 2：分析任务队列与已识别分段明细 */}
      {tab === "results" && (
        <div className="sskip-body">
          {(snap?.tasks.length ?? 0) > 0 && (
            <div className="sskip-section-block">
              <div className="sskip-block-title">最近分析任务</div>
              <div className="sskip-card">
                {(snap?.tasks || []).map((t) => (
                  <div key={`${t.type}:${t.guid}`} className="sskip-task-row">
                    <div className="sskip-task-main">
                      <div className="sskip-task-top">
                        <span className="sskip-task-name">{t.title || t.guid}</span>
                        <span className={`sskip-pill is-${t.status.toLowerCase()}`}>
                          {taskStatusLabel(t.status)}
                        </span>
                      </div>
                      {t.message && <div className="sskip-task-msg">{t.message}</div>}
                    </div>
                    <div className="sskip-task-prog">
                      <div className="sskip-prog-bar">
                        <div className="sskip-prog-fill" style={{ width: `${t.progress}%` }} />
                      </div>
                      <span>{t.progress}%</span>
                    </div>
                  </div>
                ))}
              </div>
            </div>
          )}

          <div className="sskip-section-block">
            <div className="sskip-block-title">已分析剧集分段</div>
            {groupedSegments.length === 0 ? (
              <div className="sskip-empty">暂无已分析的片头片尾分段，请先在「本地剧集」发起分析</div>
            ) : (
              <div className="sskip-series-list">
                {groupedSegments.map((grp) => (
                  <div key={grp.key} className="sskip-card">
                    <div className="sskip-series-head">
                      <span className="sskip-series-title">{grp.title}</span>
                      {grp.seasonGuid && (
                        <button
                          type="button"
                          className="sskip-btn sskip-btn-danger"
                          onClick={() => void handleDeleteSegment({ seasonGuid: grp.seasonGuid })}
                        >
                          <IcoTrash size={13} />
                          <span>清除本季</span>
                        </button>
                      )}
                    </div>
                    <div className="sskip-seg-table">
                      <div className="sskip-seg-row is-head">
                        <span>集数</span>
                        <span>片头区间</span>
                        <span>片尾区间</span>
                        <span>置信度</span>
                        <span />
                      </div>
                      {grp.items.map((seg) => (
                        <div key={seg.episodeGuid} className="sskip-seg-row">
                          <span>{seg.episodeNumber ? `第 ${seg.episodeNumber} 集` : seg.episodeGuid.slice(0, 8)}</span>
                          <span className="sskip-mono">{formatSkipRange(seg.introStart, seg.introEnd)}</span>
                          <span className="sskip-mono">{formatSkipRange(seg.creditsStart, seg.creditsEnd)}</span>
                          <span className="sskip-mono">
                            {seg.confidence > 0 ? `${Math.round(seg.confidence * 100)}%` : "—"}
                          </span>
                          <button
                            type="button"
                            className="sskip-icon-btn"
                            title="删除该集缓存"
                            onClick={() => void handleDeleteSegment({ episodeGuid: seg.episodeGuid })}
                          >
                            <IcoTrash size={13} />
                          </button>
                        </div>
                      ))}
                    </div>
                  </div>
                ))}
              </div>
            )}
          </div>
        </div>
      )}

      {/* Tab 3：跳过策略设置 */}
      {tab === "settings" && (
        <div className="sskip-body sskip-settings-wrap">
          <SettingsGroup
            title="跳过策略"
            action={
              (snap?.segments.length ?? 0) > 0 ? (
                <button
                  type="button"
                  className="spg-btn"
                  onClick={() => void handleClearAll()}
                >
                  <IcoTrash size={14} />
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
                  onChange={(v) => void handlePatchConfig({ enabled: v })}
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
                  onChange={(v) => void handlePatchConfig({ skipIntro: v })}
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
                  onChange={(v) => void handlePatchConfig({ skipCredits: v })}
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
                  onChange={(v) => void handlePatchConfig({ autoSkip: v })}
                  ariaLabel="自动跳过"
                  disabled={cfgBusy}
                />
              }
            />
            <SettingsRow
              label="本机分析引擎"
              value={snap?.ffmpegReady ? snap.ffmpegPath || "ffmpeg 已就绪" : "未检测到 ffmpeg"}
            />
            <SettingsRow
              label="缓存文件"
              value={`已缓存 ${snap?.segments.length ?? 0} 集分段`}
            />
          </SettingsGroup>
        </div>
      )}
    </div>
  );
}
