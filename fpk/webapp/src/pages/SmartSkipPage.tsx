// pages/SmartSkipPage.tsx —— NAS 本地片头片尾分析独立管理页。
// 1:1 对齐网页端设置中心（spg-scroll + spg-shell + spg-nav + spg-main）Apple macOS 分组双栏风格，
// 严格仅针对 NAS 本机真实硬盘文件（自动排除网盘/STRM/FUSE/远程挂载）。
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  Check as IcoCheck,
  ChevronDown as IcoChevronDown,
  ChevronLeft as IcoBack,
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

const SKIP_TABS: { key: SkipTab; label: string; icon: typeof IcoSparkles }[] = [
  { key: "local", label: "本地剧集", icon: IcoSparkles },
  { key: "results", label: "任务与结果", icon: IcoCheck },
  { key: "settings", label: "跳过设置", icon: IcoSliders },
];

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

  const runScanLocal = useCallback(async (force = false, silent = false) => {
    setScanning(true);
    try {
      const res = await scanLocalSeriesForSkip(force);
      setLocalSeries(res.localSeries || []);
      setExcludedSeries(res.excludedSeries || []);
      setScannedOnce(true);
      if (!silent) {
        showAppToast(
          `筛选完成：NAS 本地 ${res.localCount} 部，自动排除网盘/远程 ${res.excludedCount} 部`,
        );
      }
    } catch (e) {
      if (!silent) showAppToast(String(e));
    } finally {
      setScanning(false);
    }
  }, []);

  useEffect(() => {
    void loadList(false);
    void runScanLocal(false, true);
  }, [loadList, runScanLocal, refreshSeq]);

  const hasActiveTask = useMemo(
    () => (snap?.tasks || []).some((t) => t.status === "PENDING" || t.status === "RUNNING"),
    [snap?.tasks],
  );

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
    <div className="spg-scroll">
      <div className="settings-page spg-shell">
        {/* 左侧导航栏：1:1 对齐 SettingsPage */}
        <aside className="spg-nav" aria-label="片头片尾导航">
          <div className="spg-nav-head">
            <button type="button" className="spg-back-btn" onClick={onBack} aria-label="返回上一页">
              <IcoBack size={16} strokeWidth={2} />
              <span>返回</span>
            </button>
            <h1 className="spg-page-title">片头片尾</h1>
          </div>
          <nav className="spg-nav-list">
            {SKIP_TABS.map((t) => {
              const Icon = t.icon;
              const active = tab === t.key;
              return (
                <button
                  key={t.key}
                  type="button"
                  className={`spg-nav-item${active ? " is-active" : ""}`}
                  aria-current={active ? "page" : undefined}
                  onClick={() => setTab(t.key)}
                >
                  <Icon size={16} strokeWidth={1.85} />
                  <span>{t.label}</span>
                </button>
              );
            })}
          </nav>

          {/* 左侧概览状态卡 */}
          <div className="sskip-side-summary">
            <div className="sskip-side-row">
              <span>分析引擎</span>
              <span className={`sskip-dot-tag ${snap?.ffmpegReady ? "is-ok" : "is-warn"}`}>
                {snap?.ffmpegReady ? "ffmpeg 就绪" : "未就绪"}
              </span>
            </div>
            <div className="sskip-side-row">
              <span>NAS 本地剧集</span>
              <strong>{scannedOnce ? localSeries.length : "—"}</strong>
            </div>
            <div className="sskip-side-row">
              <span>已分析分集</span>
              <strong>{snap?.segments.length ?? 0}</strong>
            </div>
            <div className="sskip-side-row">
              <span>已排除网盘</span>
              <strong>{scannedOnce ? excludedSeries.length : "—"}</strong>
            </div>
          </div>
        </aside>

        {/* 右侧内容区 */}
        <main className="spg-main">
          {tab === "local" && (
            <div className="spg-section">
              <SettingsGroup
                title="NAS 本地剧集"
                action={
                  <div className="sskip-action-row">
                    {unanalyzedSeasonCount > 0 && (
                      <button
                        type="button"
                        className="spg-btn spg-btn-primary"
                        disabled={batchBusy || !snap?.ffmpegReady}
                        onClick={() => void handleAnalyzeAllUnanalyzed()}
                      >
                        <IcoPlay size={13} />
                        <span>{batchBusy ? "提交中…" : `分析全部 (${unanalyzedSeasonCount} 季)`}</span>
                      </button>
                    )}
                    <button
                      type="button"
                      className="spg-btn"
                      disabled={scanning}
                      onClick={() => void runScanLocal(true, false)}
                    >
                      <IcoSearch size={13} />
                      <span>{scanning ? "筛选中…" : "重新扫描"}</span>
                    </button>
                  </div>
                }
              >
                {scanning && !scannedOnce ? (
                  <div className="sskip-empty-row">正在筛选 NAS 本机硬盘剧集…</div>
                ) : localSeries.length === 0 ? (
                  <div className="sskip-empty-row">
                    未发现可分析的 NAS 本地多集剧集（网盘 / STRM / 远程挂载已自动排除）
                  </div>
                ) : (
                  localSeries.map((series) => (
                    <div key={series.seriesGuid} className="sskip-series-block">
                      <div className="sskip-series-bar">
                        <span className="sskip-series-name">{series.title}</span>
                        <div className="sskip-series-tags">
                          {series.year && <span className="sskip-tag">{series.year}</span>}
                          <span className="sskip-tag is-local">{series.fsType || "local"}</span>
                        </div>
                      </div>
                      {series.seasons.map((sea) => {
                        const task = taskBySeason.get(sea.seasonGuid);
                        const running = task?.status === "PENDING" || task?.status === "RUNNING";
                        const busy = !!submittingSeason[sea.seasonGuid] || running;
                        return (
                          <div key={sea.seasonGuid} className="sskip-season-line">
                            <div className="sskip-season-meta-col">
                              <span className="sskip-season-title">{sea.title}</span>
                              <span className="sskip-season-sub">
                                共 {sea.episodeCount} 集，已分析 {sea.analyzedCount} 集
                              </span>
                              {running && (
                                <span className="sskip-status-blue">
                                  {taskStatusLabel(task.status)} {task.progress}%
                                </span>
                              )}
                              {task?.status === "FAILED" && task.message && (
                                <span className="sskip-status-err">{task.message}</span>
                              )}
                            </div>
                            <button
                              type="button"
                              className={`spg-btn${sea.analyzedCount === 0 ? " spg-btn-primary" : ""}`}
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
                                  ? `${task?.progress ?? 0}%`
                                  : sea.analyzedCount > 0
                                    ? "重新分析"
                                    : "分析本季"}
                              </span>
                            </button>
                          </div>
                        );
                      })}
                    </div>
                  ))
                )}
              </SettingsGroup>

              {excludedSeries.length > 0 && (
                <SettingsGroup
                  title={`已排除的非本地剧集 (${excludedSeries.length})`}
                  action={
                    <button
                      type="button"
                      className="spg-btn"
                      onClick={() => setShowExcluded((v) => !v)}
                    >
                      {showExcluded ? <IcoChevronDown size={13} /> : <IcoChevronRight size={13} />}
                      <span>{showExcluded ? "收起" : "查看清单"}</span>
                    </button>
                  }
                >
                  {showExcluded ? (
                    excludedSeries.map((ex) => (
                      <div key={ex.seriesGuid} className="sskip-excluded-line">
                        <span className="sskip-excluded-title">{ex.title}</span>
                        <span className="sskip-excluded-tag">{ex.reason}</span>
                      </div>
                    ))
                  ) : (
                    <div className="sskip-empty-row">
                      已自动过滤网盘 / STRM / FUSE 远程挂载剧集，不会对其执行本机分析
                    </div>
                  )}
                </SettingsGroup>
              )}
            </div>
          )}

          {tab === "results" && (
            <div className="spg-section">
              <SettingsGroup
                title="分析任务"
                action={
                  <button
                    type="button"
                    className="spg-btn"
                    disabled={loading}
                    onClick={() => void loadList(false)}
                  >
                    <IcoRefresh size={13} />
                    <span>刷新</span>
                  </button>
                }
              >
                {(snap?.tasks.length ?? 0) === 0 ? (
                  <div className="sskip-empty-row">暂无运行中的分析任务</div>
                ) : (
                  (snap?.tasks || []).map((t) => (
                    <div key={`${t.type}:${t.guid}`} className="sskip-task-line">
                      <div className="sskip-task-info">
                        <div className="sskip-task-title-row">
                          <span className="sskip-series-name">{t.title || t.guid}</span>
                          <span className={`sskip-dot-tag is-${t.status.toLowerCase()}`}>
                            {taskStatusLabel(t.status)}
                          </span>
                        </div>
                        {t.message && <div className="sskip-season-sub">{t.message}</div>}
                      </div>
                      <div className="sskip-prog-wrap">
                        <div className="sskip-prog-track">
                          <div className="sskip-prog-bar" style={{ width: `${t.progress}%` }} />
                        </div>
                        <span className="sskip-mono">{t.progress}%</span>
                      </div>
                    </div>
                  ))
                )}
              </SettingsGroup>

              {groupedSegments.length === 0 ? (
                <SettingsGroup title="已分析分段明细">
                  <div className="sskip-empty-row">暂无已缓存的片头片尾分段</div>
                </SettingsGroup>
              ) : (
                groupedSegments.map((grp) => (
                  <SettingsGroup
                    key={grp.key}
                    title={grp.title}
                    action={
                      grp.seasonGuid ? (
                        <button
                          type="button"
                          className="spg-btn"
                          onClick={() => void handleDeleteSegment({ seasonGuid: grp.seasonGuid })}
                        >
                          <IcoTrash size={13} />
                          <span>清除本季</span>
                        </button>
                      ) : undefined
                    }
                  >
                    <div className="sskip-seg-grid is-head">
                      <span>集数</span>
                      <span>片头区间</span>
                      <span>片尾区间</span>
                      <span>置信度</span>
                      <span />
                    </div>
                    {grp.items.map((seg) => (
                      <div key={seg.episodeGuid} className="sskip-seg-grid">
                        <span>
                          {seg.episodeNumber ? `第 ${seg.episodeNumber} 集` : seg.episodeGuid.slice(0, 8)}
                        </span>
                        <span className="sskip-mono">{formatSkipRange(seg.introStart, seg.introEnd)}</span>
                        <span className="sskip-mono">
                          {formatSkipRange(seg.creditsStart, seg.creditsEnd)}
                        </span>
                        <span className="sskip-mono">
                          {seg.confidence > 0 ? `${Math.round(seg.confidence * 100)}%` : "—"}
                        </span>
                        <button
                          type="button"
                          className="sskip-del-icon"
                          title="删除该集缓存"
                          onClick={() => void handleDeleteSegment({ episodeGuid: seg.episodeGuid })}
                        >
                          <IcoTrash size={13} />
                        </button>
                      </div>
                    ))}
                  </SettingsGroup>
                ))
              )}
            </div>
          )}

          {tab === "settings" && (
            <div className="spg-section">
              <SettingsGroup
                title="跳过策略"
                action={
                  (snap?.segments.length ?? 0) > 0 ? (
                    <button type="button" className="spg-btn" onClick={() => void handleClearAll()}>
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
                  label="已缓存剧集分段"
                  value={`${snap?.segments.length ?? 0} 集`}
                />
              </SettingsGroup>
            </div>
          )}
        </main>
      </div>
    </div>
  );
}
