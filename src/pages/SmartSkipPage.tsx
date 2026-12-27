// pages/SmartSkipPage.tsx —— 桌面端「片头片尾」侧边栏独立管理页（协调器）。
// 各页签视图拆至 pages/smartSkip/{SmartSkipFilterBar,SmartSkipLocalTab,SmartSkipResultsTab,SmartSkipExcludedTab,SmartSkipSettingsTab}.tsx。
import "../styles/78-smart-skip.css";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  Check as IcoCheck,
  ChevronLeft as IcoBack,
  KeyRound as IcoKey,
  Play as IcoPlay,
  RefreshCw as IcoRefresh,
  SlidersHorizontal as IcoSliders,
  Sparkles as IcoSparkles,
} from "@/components/icons";
import {
  clearAllSmartSkipCache,
  deleteSmartSkipCache,
  fetchSmartSkipList,
  scanLocalSeriesForSkip,
  triggerAnalyzeSeason,
  updateSmartSkipConfig,
  type ExcludedSeriesItem,
  type LocalMediaLibraryItem,
  type LocalScanSummary,
  type LocalSeriesItem,
  type SmartSkipConfig,
  type SmartSkipListSnapshot,
  type SmartSkipTaskItem,
} from "../lib/smartSkipApi";
import { SmartSkipExcludedTab } from "./smartSkip/SmartSkipExcludedTab";
import { SmartSkipFilterBar } from "./smartSkip/SmartSkipFilterBar";
import { SmartSkipLocalTab } from "./smartSkip/SmartSkipLocalTab";
import { SmartSkipResultsTab } from "./smartSkip/SmartSkipResultsTab";
import { SmartSkipSettingsTab } from "./smartSkip/SmartSkipSettingsTab";
import {
  classifySeriesStatus,
  deriveLibraryOptions,
  filterAndSortLocalSeries,
  matchesKeyword,
  normalizeLibKey,
  type LocalSortMode,
  type LocalStatusFilter,
  type SegmentGroup,
  type SkipTab,
} from "./smartSkip/smartSkipShared";

export function SmartSkipPage({
  onBack,
  onOpenNasSettings,
}: {
  onBack: () => void;
  onOpenNasSettings: () => void;
}) {
  const [tab, setTab] = useState<SkipTab>("local");
  const [snap, setSnap] = useState<SmartSkipListSnapshot | null>(null);
  const [loading, setLoading] = useState(true);
  const [connectErr, setConnectErr] = useState<string | null>(null);
  const [toast, setToast] = useState<string | null>(null);

  const [scanning, setScanning] = useState(false);
  const [scannedOnce, setScannedOnce] = useState(false);
  const [localSeries, setLocalSeries] = useState<LocalSeriesItem[]>([]);
  const [excludedSeries, setExcludedSeries] = useState<ExcludedSeriesItem[]>([]);
  const [serverLibraries, setServerLibraries] = useState<LocalMediaLibraryItem[]>([]);
  const [scanSummary, setScanSummary] = useState<LocalScanSummary | null>(null);
  const [submittingSeason, setSubmittingSeason] = useState<Record<string, boolean>>({});
  const [batchBusy, setBatchBusy] = useState(false);
  const [retryingFailed, setRetryingFailed] = useState(false);
  const [cfgBusy, setCfgBusy] = useState(false);

  const [selectedLib, setSelectedLib] = useState<string>("all");
  const [keyword, setKeyword] = useState("");
  const [statusFilter, setStatusFilter] = useState<LocalStatusFilter>("all");
  const [sortMode, setSortMode] = useState<LocalSortMode>("default");

  const pollTimer = useRef<number | null>(null);
  const toastTimer = useRef<number | null>(null);

  const showToast = useCallback((msg: string) => {
    setToast(msg);
    if (toastTimer.current) window.clearTimeout(toastTimer.current);
    toastTimer.current = window.setTimeout(() => setToast(null), 3200);
  }, []);

  const loadList = useCallback(async (silent = false) => {
    if (!silent) setLoading(true);
    try {
      const data = await fetchSmartSkipList();
      setSnap(data);
      setConnectErr(null);
    } catch (e) {
      if (!silent) setConnectErr(String(e));
    } finally {
      if (!silent) setLoading(false);
    }
  }, []);

  const runScanLocal = useCallback(
    async (force = false, silent = false) => {
      setScanning(true);
      try {
        const res = await scanLocalSeriesForSkip(force);
        setLocalSeries(res.localSeries || []);
        setExcludedSeries(res.excludedSeries || []);
        setServerLibraries(res.libraries || []);
        setScanSummary(res.summary ?? null);
        setScannedOnce(true);
        setConnectErr(null);
        if (!silent) {
          const s = res.summary;
          const detail = s
            ? `共扫描 ${s.totalSeries} 部剧集（${s.totalEpisodes} 集），检出 NAS 本地 ${res.localCount} 部（${s.localSeasonCount} 季 / ${s.localEpisodeCount} 集），排除网盘 ${res.excludedCount} 部${s.skippedSingleCount > 0 ? `，单集跳过 ${s.skippedSingleCount} 部` : ""}`
            : `筛选完成：NAS 本地 ${res.localCount} 部，自动排除网盘/远程 ${res.excludedCount} 部`;
          showToast(detail);
        }
      } catch (e) {
        if (!silent) showToast(String(e));
      } finally {
        setScanning(false);
      }
    },
    [showToast],
  );

  useEffect(() => {
    void loadList(false);
    void runScanLocal(false, true);
    return () => {
      if (toastTimer.current) window.clearTimeout(toastTimer.current);
    };
  }, [loadList, runScanLocal]);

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
      if (document.hidden) return;
      void loadList(true);
    }, 2500);
    const onVis = () => {
      if (!document.hidden) void loadList(true);
    };
    document.addEventListener("visibilitychange", onVis);
    return () => {
      document.removeEventListener("visibilitychange", onVis);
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

  const liveAnalyzedBySeason = useMemo(() => {
    const map = new Map<string, number>();
    for (const seg of snap?.segments || []) {
      if (seg.seasonGuid) {
        map.set(seg.seasonGuid, (map.get(seg.seasonGuid) || 0) + 1);
      }
    }
    return map;
  }, [snap?.segments]);

  const effectiveLocalSeries = useMemo(() => {
    if (!snap) return localSeries;
    return localSeries.map((s) => ({
      ...s,
      seasons: s.seasons.map((sea) => ({
        ...sea,
        analyzedCount: liveAnalyzedBySeason.get(sea.seasonGuid) ?? 0,
      })),
    }));
  }, [localSeries, snap, liveAnalyzedBySeason]);

  const libraries = useMemo(
    () => deriveLibraryOptions(serverLibraries, effectiveLocalSeries, excludedSeries),
    [serverLibraries, effectiveLocalSeries, excludedSeries],
  );

  useEffect(() => {
    if (selectedLib !== "all" && !libraries.some((l) => l.guid === selectedLib)) {
      setSelectedLib("all");
    }
  }, [selectedLib, libraries]);

  const seasonMetaLookup = useMemo(() => {
    const bySeason = new Map<
      string,
      { poster: string; libraryGuid: string; libraryName: string; seriesTitle: string; seasonTitle: string }
    >();
    const byTitle = new Map<string, { poster: string; libraryGuid: string; libraryName: string }>();
    for (const s of effectiveLocalSeries) {
      const info = {
        poster: s.poster || "",
        libraryGuid: s.libraryGuid || "",
        libraryName: s.libraryName || "",
      };
      if (s.title) byTitle.set(s.title, info);
      for (const sea of s.seasons) {
        if (sea.seasonGuid) {
          bySeason.set(sea.seasonGuid, {
            ...info,
            seriesTitle: s.title,
            seasonTitle: sea.title,
          });
        }
      }
    }
    return { bySeason, byTitle };
  }, [effectiveLocalSeries]);

  const failedSeriesCount = useMemo(() => {
    let cnt = 0;
    for (const s of effectiveLocalSeries) {
      if (selectedLib !== "all" && normalizeLibKey(s.libraryGuid) !== selectedLib) continue;
      if (classifySeriesStatus(s, taskBySeason).hasFailed) cnt++;
    }
    return cnt;
  }, [effectiveLocalSeries, selectedLib, taskBySeason]);

  const filteredLocalSeries = useMemo(
    () =>
      filterAndSortLocalSeries(effectiveLocalSeries, {
        selectedLib,
        keyword,
        statusFilter,
        sortMode,
        taskBySeason,
      }),
    [effectiveLocalSeries, selectedLib, keyword, statusFilter, sortMode, taskBySeason],
  );

  const filteredExcludedSeries = useMemo(() => {
    return excludedSeries.filter((ex) => {
      if (selectedLib !== "all" && normalizeLibKey(ex.libraryGuid) !== selectedLib) {
        return false;
      }
      return matchesKeyword(keyword, ex.title, ex.reason, ex.libraryName);
    });
  }, [excludedSeries, selectedLib, keyword]);

  const filteredTasks = useMemo(() => {
    return (snap?.tasks || []).filter((t) => {
      const meta = t.guid ? seasonMetaLookup.bySeason.get(t.guid) : undefined;
      if (selectedLib !== "all") {
        if (!meta || normalizeLibKey(meta.libraryGuid) !== selectedLib) return false;
      }
      return matchesKeyword(
        keyword,
        t.title,
        t.message,
        meta?.seriesTitle,
        meta?.seasonTitle,
        meta?.libraryName,
      );
    });
  }, [snap?.tasks, selectedLib, keyword, seasonMetaLookup]);

  const groupedSegments = useMemo<SegmentGroup[]>(() => {
    const map = new Map<string, SegmentGroup>();
    for (const seg of snap?.segments || []) {
      const key = seg.seasonGuid || seg.seriesTitle || seg.episodeGuid;
      let group = map.get(key);
      if (!group) {
        const sTitle = seg.seriesTitle || "";
        const seaTitle = seg.seasonTitle || "";
        const labelParts = [sTitle, seaTitle].filter(Boolean);
        const bySea = seg.seasonGuid ? seasonMetaLookup.bySeason.get(seg.seasonGuid) : undefined;
        const byTit = sTitle ? seasonMetaLookup.byTitle.get(sTitle) : undefined;
        group = {
          key,
          seasonGuid: seg.seasonGuid || "",
          seriesTitle: sTitle,
          seasonTitle: seaTitle,
          title: labelParts.length > 0 ? labelParts.join(" / ") : `剧集分组 ${key.slice(0, 8)}`,
          poster: bySea?.poster || byTit?.poster || "",
          libraryGuid: bySea?.libraryGuid || byTit?.libraryGuid || "",
          libraryName: bySea?.libraryName || byTit?.libraryName || "",
          items: [],
        };
        map.set(key, group);
      }
      group.items.push(seg);
    }
    return Array.from(map.values()).filter((grp) => {
      if (selectedLib !== "all" && normalizeLibKey(grp.libraryGuid) !== selectedLib) {
        return false;
      }
      return matchesKeyword(keyword, grp.seriesTitle, grp.seasonTitle, grp.title, grp.libraryName);
    });
  }, [snap?.segments, seasonMetaLookup, selectedLib, keyword]);

  const filteredSegmentCount = useMemo(
    () => groupedSegments.reduce((acc, grp) => acc + grp.items.length, 0),
    [groupedSegments],
  );

  const hasFilterApplied =
    selectedLib !== "all" ||
    keyword.trim().length > 0 ||
    statusFilter !== "all" ||
    sortMode !== "default";

  const resetFilters = useCallback(() => {
    setSelectedLib("all");
    setKeyword("");
    setStatusFilter("all");
    setSortMode("default");
  }, []);

  const handleAnalyzeSeason = useCallback(
    async (seasonGuid: string, seriesTitle: string, seasonTitle: string, force = false) => {
      if (submittingSeason[seasonGuid]) return;
      setSubmittingSeason((prev) => ({ ...prev, [seasonGuid]: true }));
      try {
        const res = await triggerAnalyzeSeason({
          seasonGuid,
          seriesTitle,
          seasonTitle,
          force,
        });
        showToast(`已加入分析队列：${seriesTitle} ${seasonTitle}（本地 ${res.localEpisodes} 集）`);
        await loadList(true);
      } catch (e) {
        showToast(String(e));
      } finally {
        setSubmittingSeason((prev) => ({ ...prev, [seasonGuid]: false }));
      }
    },
    [submittingSeason, showToast, loadList],
  );

  const targetSeriesForBatch = hasFilterApplied ? filteredLocalSeries : effectiveLocalSeries;

  const unanalyzedSeasonTargets = useMemo(() => {
    const targets: { seasonGuid: string; seriesTitle: string; seasonTitle: string }[] = [];
    for (const s of targetSeriesForBatch) {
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
    return targets;
  }, [targetSeriesForBatch, taskBySeason]);

  const handleAnalyzeBatch = async () => {
    if (batchBusy) return;
    if (unanalyzedSeasonTargets.length === 0) {
      showToast(
        hasFilterApplied ? "当前筛选范围内的本地剧集均已分析或在队列中" : "所有 NAS 本地剧集均已分析或在队列中",
      );
      return;
    }
    setBatchBusy(true);
    let okCount = 0;
    let failCount = 0;
    let firstErr = "";
    try {
      for (const item of unanalyzedSeasonTargets) {
        try {
          await triggerAnalyzeSeason(item);
          okCount++;
        } catch (e) {
          failCount++;
          if (!firstErr) firstErr = e instanceof Error ? e.message : String(e);
        }
      }
      if (failCount > 0) {
        showToast(
          okCount > 0
            ? `已提交 ${okCount} 季进入分析队列，${failCount} 季提交失败（${firstErr}）`
            : `批量提交失败（${failCount} 季）：${firstErr}`,
        );
      } else {
        showToast(`已提交 ${okCount} 个本地剧集季进入分析队列`);
      }
      await loadList(true);
    } finally {
      setBatchBusy(false);
    }
  };

  const handleRetryTask = useCallback(
    async (task: SmartSkipTaskItem) => {
      const meta = seasonMetaLookup.bySeason.get(task.guid);
      await handleAnalyzeSeason(
        task.guid,
        meta?.seriesTitle || task.title || "",
        meta?.seasonTitle || "",
        true,
      );
    },
    [seasonMetaLookup, handleAnalyzeSeason],
  );

  const handleRetryAllFailed = useCallback(
    async (failedList: SmartSkipTaskItem[]) => {
      if (retryingFailed || failedList.length === 0) return;
      setRetryingFailed(true);
      let okCount = 0;
      let failCount = 0;
      let firstErr = "";
      try {
        for (const t of failedList) {
          const meta = seasonMetaLookup.bySeason.get(t.guid);
          try {
            await triggerAnalyzeSeason({
              seasonGuid: t.guid,
              seriesTitle: meta?.seriesTitle || t.title || "",
              seasonTitle: meta?.seasonTitle || "",
              force: true,
            });
            okCount++;
          } catch (e) {
            failCount++;
            if (!firstErr) firstErr = e instanceof Error ? e.message : String(e);
          }
        }
        showToast(
          failCount > 0
            ? `已重新提交 ${okCount} 季，${failCount} 季失败（${firstErr}）`
            : `已将 ${okCount} 个失败任务重新加入分析队列`,
        );
        await loadList(true);
      } finally {
        setRetryingFailed(false);
      }
    },
    [retryingFailed, seasonMetaLookup, showToast, loadList],
  );

  const handlePatchConfig = async (patch: Partial<SmartSkipConfig>) => {
    if (!snap?.config || cfgBusy) return;
    const next = { ...snap.config, ...patch };
    setSnap({ ...snap, config: next });
    setCfgBusy(true);
    try {
      const saved = await updateSmartSkipConfig(next);
      setSnap((prev) => (prev ? { ...prev, config: saved } : prev));
    } catch (e) {
      showToast(String(e));
      await loadList(true);
    } finally {
      setCfgBusy(false);
    }
  };

  const handleDeleteSegment = async (params: { episodeGuid?: string; seasonGuid?: string }) => {
    try {
      await deleteSmartSkipCache(params);
      showToast("已删除分析缓存");
      await loadList(true);
    } catch (e) {
      showToast(String(e));
    }
  };

  const handleClearAll = async () => {
    try {
      await clearAllSmartSkipCache();
      showToast("已清空全部片头片尾缓存");
      await loadList(true);
    } catch (e) {
      showToast(String(e));
    }
  };

  const metrics = useMemo(() => {
    const localSeasonCount =
      scanSummary?.localSeasonCount ??
      effectiveLocalSeries.reduce((acc, s) => acc + s.seasons.length, 0);
    const localEpisodeCount =
      scanSummary?.localEpisodeCount ??
      effectiveLocalSeries.reduce(
        (acc, s) => acc + s.seasons.reduce((a2, sea) => a2 + sea.episodeCount, 0),
        0,
      );
    const totalSeries = scanSummary?.totalSeries ?? effectiveLocalSeries.length + excludedSeries.length;
    const analyzedSegments = snap?.segments.length ?? 0;
    const coveragePct =
      localEpisodeCount > 0 ? Math.min(100, Math.round((analyzedSegments / localEpisodeCount) * 100)) : 0;
    return {
      totalSeries,
      localSeriesCount: effectiveLocalSeries.length,
      localSeasonCount,
      localEpisodeCount,
      analyzedSegments,
      coveragePct,
      libCount: libraries.length || scanSummary?.mediaLibCount || 0,
      skippedSingle: scanSummary?.skippedSingleCount ?? 0,
    };
  }, [scanSummary, effectiveLocalSeries, excludedSeries.length, snap?.segments.length, libraries.length]);

  const filterBarCounts = useMemo(() => {
    if (tab === "excluded") {
      return { matched: filteredExcludedSeries.length, total: excludedSeries.length };
    }
    if (tab === "results") {
      return {
        matched: groupedSegments.length,
        total: new Set((snap?.segments || []).map((s) => s.seasonGuid || s.episodeGuid)).size,
      };
    }
    return { matched: filteredLocalSeries.length, total: effectiveLocalSeries.length };
  }, [
    tab,
    filteredExcludedSeries.length,
    excludedSeries.length,
    groupedSegments.length,
    snap?.segments,
    filteredLocalSeries.length,
    effectiveLocalSeries.length,
  ]);

  return (
    <main className="content sskip-full-page">
      {toast && <div className="sskip-toast">{toast}</div>}

      <div className="page-head sskip-page-head">
        <button type="button" className="back sskip-circle-back" onClick={onBack} aria-label="返回">
          <IcoBack size={16} strokeWidth={2} />
        </button>
        <h3>片头片尾</h3>
        {connectErr && <span className="muted">未连接 NAS 增强服务</span>}
        <div className="sskip-head-right">
          {!connectErr && unanalyzedSeasonTargets.length > 0 && (
            <button
              type="button"
              className="sskip-pill-btn is-primary"
              disabled={batchBusy || !snap?.ffmpegReady}
              onClick={() => void handleAnalyzeBatch()}
            >
              <IcoPlay size={13} />
              <span>
                {batchBusy
                  ? "提交中…"
                  : hasFilterApplied
                    ? `分析当前筛选 (${unanalyzedSeasonTargets.length} 季)`
                    : `分析全部 (${unanalyzedSeasonTargets.length} 季)`}
              </span>
            </button>
          )}
          <button
            type="button"
            className="sskip-pill-btn"
            disabled={scanning}
            onClick={() => {
              void loadList(false);
              void runScanLocal(true, false);
            }}
          >
            <IcoRefresh size={13} />
            <span>{scanning ? "扫描中…" : "重新扫描"}</span>
          </button>
        </div>
      </div>

      {connectErr ? (
        <div className="sskip-connect-guide">
          <IcoKey size={26} />
          <div className="sskip-connect-title">尚未连接 AniBox NAS 增强服务</div>
          <div className="sskip-connect-desc">{connectErr}</div>
          <button type="button" className="sskip-pill-btn is-primary" onClick={onOpenNasSettings}>
            前往设置 → NAS 服务配置授权码
          </button>
        </div>
      ) : (
        <>
          <div className="sskip-metrics-strip">
            <div
              className="sskip-metric-card"
              title={
                metrics.skippedSingle > 0
                  ? `单集或空季已跳过 ${metrics.skippedSingle} 部`
                  : undefined
              }
            >
              <span className="sskip-metric-label">本地剧集覆盖</span>
              <div className="sskip-metric-val-row">
                <strong className="sskip-metric-val sskip-mono">
                  {scannedOnce ? metrics.localSeriesCount : "—"}
                  {scannedOnce && metrics.totalSeries > metrics.localSeriesCount && (
                    <span className="sskip-metric-sub">/{metrics.totalSeries}</span>
                  )}
                </strong>
                <span className="sskip-metric-tag">
                  {metrics.libCount > 0 ? `${metrics.libCount} 个媒体库` : "全库"}
                </span>
              </div>
            </div>

            <div className="sskip-metric-card">
              <span className="sskip-metric-label">可分析文件</span>
              <div className="sskip-metric-val-row">
                <strong className="sskip-metric-val sskip-mono">
                  {scannedOnce ? metrics.localEpisodeCount : "—"}
                  <span className="sskip-metric-unit">集</span>
                </strong>
                <span className="sskip-metric-tag sskip-mono">{metrics.localSeasonCount} 季</span>
              </div>
            </div>

            <div className="sskip-metric-card">
              <span className="sskip-metric-label">已识别分段</span>
              <div className="sskip-metric-val-row">
                <strong className="sskip-metric-val sskip-mono">
                  {metrics.analyzedSegments}
                  <span className="sskip-metric-unit">集</span>
                </strong>
                <span className="sskip-metric-tag sskip-mono">{metrics.coveragePct}%</span>
              </div>
              <div className="sskip-metric-bar" aria-hidden="true">
                <div
                  className="sskip-metric-bar-fill"
                  style={{ width: `${metrics.coveragePct}%` }}
                />
              </div>
            </div>

            <div className="sskip-metric-card">
              <span className="sskip-metric-label">分析引擎</span>
              <div className="sskip-metric-val-row">
                <span className={`sskip-engine-state ${snap?.ffmpegReady ? "is-ok" : "is-warn"}`}>
                  <i className="sskip-engine-dot" />
                  <span>{snap?.ffmpegReady ? "NAS ffmpeg 已就绪" : "NAS 未检测到 ffmpeg"}</span>
                </span>
              </div>
            </div>
          </div>

          <div className="sskip-bar">
            <div className="sskip-segmented" role="tablist">
              <button
                type="button"
                role="tab"
                aria-selected={tab === "local"}
                className={`sskip-seg-tab${tab === "local" ? " active" : ""}`}
                onClick={() => setTab("local")}
              >
                <IcoSparkles size={14} />
                <span>本地剧集</span>
                {scannedOnce && (
                  <span className="sskip-pill-num">
                    {hasFilterApplied
                      ? `${filteredLocalSeries.length}/${effectiveLocalSeries.length}`
                      : effectiveLocalSeries.length}
                  </span>
                )}
              </button>
              <button
                type="button"
                role="tab"
                aria-selected={tab === "results"}
                className={`sskip-seg-tab${tab === "results" ? " active" : ""}`}
                onClick={() => setTab("results")}
              >
                <IcoCheck size={14} />
                <span>任务与结果</span>
                <span className="sskip-pill-num">
                  {hasFilterApplied && (selectedLib !== "all" || keyword.trim())
                    ? `${filteredSegmentCount}/${snap?.segments.length ?? 0}`
                    : (snap?.segments.length ?? 0)}
                </span>
              </button>
              <button
                type="button"
                role="tab"
                aria-selected={tab === "excluded"}
                className={`sskip-seg-tab${tab === "excluded" ? " active" : ""}`}
                onClick={() => setTab("excluded")}
              >
                <span>已排除网盘</span>
                {scannedOnce && (
                  <span className="sskip-pill-num">
                    {hasFilterApplied && (selectedLib !== "all" || keyword.trim())
                      ? `${filteredExcludedSeries.length}/${excludedSeries.length}`
                      : excludedSeries.length}
                  </span>
                )}
              </button>
              <button
                type="button"
                role="tab"
                aria-selected={tab === "settings"}
                className={`sskip-seg-tab${tab === "settings" ? " active" : ""}`}
                onClick={() => setTab("settings")}
              >
                <IcoSliders size={14} />
                <span>跳过设置</span>
              </button>
            </div>
          </div>

          <SmartSkipFilterBar
            tab={tab}
            libraries={libraries}
            selectedLib={selectedLib}
            onSelectLib={setSelectedLib}
            keyword={keyword}
            onKeywordChange={setKeyword}
            statusFilter={statusFilter}
            onStatusFilterChange={setStatusFilter}
            sortMode={sortMode}
            onSortModeChange={setSortMode}
            matchedCount={filterBarCounts.matched}
            totalCount={filterBarCounts.total}
            failedSeriesCount={failedSeriesCount}
            onReset={resetFilters}
          />

          {tab === "local" && (
            <SmartSkipLocalTab
              scanning={scanning}
              scannedOnce={scannedOnce}
              localSeries={filteredLocalSeries}
              totalSeriesCount={effectiveLocalSeries.length}
              taskBySeason={taskBySeason}
              submittingSeason={submittingSeason}
              ffmpegReady={!!snap?.ffmpegReady}
              hasActiveFilter={hasFilterApplied}
              onResetFilters={resetFilters}
              onAnalyzeSeason={handleAnalyzeSeason}
            />
          )}

          {tab === "results" && (
            <SmartSkipResultsTab
              tasks={filteredTasks}
              totalSegments={filteredSegmentCount}
              groupedSegments={groupedSegments}
              loading={loading}
              ffmpegReady={!!snap?.ffmpegReady}
              retryingFailed={retryingFailed}
              onRefresh={loadList}
              onRetryTask={handleRetryTask}
              onRetryAllFailed={handleRetryAllFailed}
              onDeleteSegment={handleDeleteSegment}
              onToast={showToast}
            />
          )}

          {tab === "excluded" && (
            <SmartSkipExcludedTab
              excludedSeries={filteredExcludedSeries}
              totalExcludedCount={excludedSeries.length}
              hasActiveFilter={selectedLib !== "all" || keyword.trim().length > 0}
              onResetFilters={resetFilters}
            />
          )}

          {tab === "settings" && (
            <SmartSkipSettingsTab
              snap={snap}
              cfgBusy={cfgBusy}
              onPatchConfig={handlePatchConfig}
              onClearAll={handleClearAll}
            />
          )}
        </>
      )}
    </main>
  );
}
