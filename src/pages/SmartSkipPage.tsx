// pages/SmartSkipPage.tsx —— 桌面端「片头片尾」侧边栏独立管理页（协调器）。
// 各页签视图拆至 pages/smartSkip/{SmartSkipLocalTab,SmartSkipResultsTab,SmartSkipExcludedTab,SmartSkipSettingsTab}.tsx。
import "../styles/78-smart-skip.css";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  Check as IcoCheck,
  ChevronLeft as IcoBack,
  KeyRound as IcoKey,
  Play as IcoPlay,
  Search as IcoSearch,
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
  type LocalScanSummary,
  type LocalSeriesItem,
  type SmartSkipConfig,
  type SmartSkipListSnapshot,
  type SmartSkipTaskItem,
} from "../lib/smartSkipApi";
import { SmartSkipExcludedTab } from "./smartSkip/SmartSkipExcludedTab";
import { SmartSkipLocalTab } from "./smartSkip/SmartSkipLocalTab";
import { SmartSkipResultsTab } from "./smartSkip/SmartSkipResultsTab";
import { SmartSkipSettingsTab } from "./smartSkip/SmartSkipSettingsTab";
import type { SegmentGroup, SkipTab } from "./smartSkip/smartSkipShared";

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
  const [scanSummary, setScanSummary] = useState<LocalScanSummary | null>(null);
  const [submittingSeason, setSubmittingSeason] = useState<Record<string, boolean>>({});
  const [batchBusy, setBatchBusy] = useState(false);
  const [cfgBusy, setCfgBusy] = useState(false);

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

  const posterBySeasonOrTitle = useMemo(() => {
    const bySeason = new Map<string, string>();
    const byTitle = new Map<string, string>();
    for (const s of localSeries) {
      if (!s.poster) continue;
      if (s.title) byTitle.set(s.title, s.poster);
      for (const sea of s.seasons) {
        if (sea.seasonGuid) bySeason.set(sea.seasonGuid, s.poster);
      }
    }
    return { bySeason, byTitle };
  }, [localSeries]);

  const groupedSegments = useMemo<SegmentGroup[]>(() => {
    const map = new Map<string, SegmentGroup>();
    for (const seg of snap?.segments || []) {
      const key = seg.seasonGuid || seg.seriesTitle || seg.episodeGuid;
      let group = map.get(key);
      if (!group) {
        const sTitle = seg.seriesTitle || "";
        const seaTitle = seg.seasonTitle || "";
        const labelParts = [sTitle, seaTitle].filter(Boolean);
        const poster =
          (seg.seasonGuid ? posterBySeasonOrTitle.bySeason.get(seg.seasonGuid) : "") ||
          (sTitle ? posterBySeasonOrTitle.byTitle.get(sTitle) : "") ||
          "";
        group = {
          key,
          seasonGuid: seg.seasonGuid || "",
          seriesTitle: sTitle,
          seasonTitle: seaTitle,
          title: labelParts.length > 0 ? labelParts.join(" / ") : `剧集分组 ${key.slice(0, 8)}`,
          poster,
          items: [],
        };
        map.set(key, group);
      }
      group.items.push(seg);
    }
    return Array.from(map.values());
  }, [snap?.segments, posterBySeasonOrTitle]);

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

  const handleAnalyzeAllUnanalyzed = async () => {
    if (batchBusy) return;
    const targets: { seasonGuid: string; seriesTitle: string; seasonTitle: string }[] = [];
    for (const s of effectiveLocalSeries) {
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
      showToast("所有 NAS 本地剧集均已分析或在队列中");
      return;
    }
    setBatchBusy(true);
    let okCount = 0;
    let failCount = 0;
    let firstErr = "";
    try {
      for (const item of targets) {
        try {
          await triggerAnalyzeSeason(item);
          okCount++;
        } catch (e) {
          failCount++;
          if (!firstErr) {
            firstErr = e instanceof Error ? e.message : String(e);
          }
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

  const unanalyzedSeasonCount = useMemo(() => {
    let cnt = 0;
    for (const s of effectiveLocalSeries) {
      for (const sea of s.seasons) {
        if (sea.analyzedCount === 0) cnt++;
      }
    }
    return cnt;
  }, [effectiveLocalSeries]);

  const headSummaryText = useMemo(() => {
    if (connectErr) return "未连接 NAS 增强服务";
    if (!scannedOnce) return "扫描中…";
    if (!scanSummary) return `${effectiveLocalSeries.length} 部本地剧集`;
    const base =
      scanSummary.totalSeries > effectiveLocalSeries.length
        ? `${effectiveLocalSeries.length}/${scanSummary.totalSeries} 部本地剧集`
        : `${effectiveLocalSeries.length} 部本地剧集`;
    return `${base}（${scanSummary.localSeasonCount} 季 / ${scanSummary.localEpisodeCount} 集）`;
  }, [connectErr, scannedOnce, scanSummary, effectiveLocalSeries.length]);

  const headSummaryTitle = useMemo(() => {
    if (!scanSummary) return undefined;
    const parts = [
      `媒体库共 ${scanSummary.totalSeries} 部剧集（${scanSummary.totalSeasons} 季 / ${scanSummary.totalEpisodes} 集）`,
      `可分析 NAS 本地 ${scanSummary.localSeriesCount} 部（${scanSummary.localSeasonCount} 季 / ${scanSummary.localEpisodeCount} 集）`,
      `已排除网盘或不可用 ${scanSummary.excludedSeriesCount} 部`,
    ];
    if (scanSummary.skippedSingleCount > 0) {
      parts.push(`单集或空季跳过 ${scanSummary.skippedSingleCount} 部`);
    }
    if (scanSummary.permissionFallbackSeasons > 0) {
      parts.push(`其中 ${scanSummary.permissionFallbackSeasons} 季启用本机回环读取`);
    }
    return parts.join("；");
  }, [scanSummary]);

  return (
    <main className="content sskip-full-page">
      {toast && <div className="sskip-toast">{toast}</div>}

      <div className="page-head sskip-page-head">
        <button type="button" className="back sskip-circle-back" onClick={onBack} aria-label="返回">
          <IcoBack size={16} strokeWidth={2} />
        </button>
        <h3>片头片尾</h3>
        <span className="muted" title={headSummaryTitle}>
          {headSummaryText}
        </span>
        <div className="sskip-head-right">
          {!connectErr && unanalyzedSeasonCount > 0 && (
            <button
              type="button"
              className="sskip-pill-btn is-primary"
              disabled={batchBusy || !snap?.ffmpegReady}
              onClick={() => void handleAnalyzeAllUnanalyzed()}
            >
              <IcoPlay size={13} />
              <span>{batchBusy ? "提交中…" : `分析全部 (${unanalyzedSeasonCount} 季)`}</span>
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
            <IcoSearch size={13} />
            <span>{scanning ? "筛选中…" : "重新扫描"}</span>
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
          <div className="sskip-bar">
            <div className="sskip-filter-pills" role="tablist">
              <button
                type="button"
                role="tab"
                aria-selected={tab === "local"}
                className={`sskip-filter-pill${tab === "local" ? " active" : ""}`}
                onClick={() => setTab("local")}
              >
                <IcoSparkles size={14} />
                <span>本地剧集</span>
                {scannedOnce && <span className="sskip-pill-num">{localSeries.length}</span>}
              </button>
              <button
                type="button"
                role="tab"
                aria-selected={tab === "results"}
                className={`sskip-filter-pill${tab === "results" ? " active" : ""}`}
                onClick={() => setTab("results")}
              >
                <IcoCheck size={14} />
                <span>任务与结果</span>
                <span className="sskip-pill-num">{snap?.segments.length ?? 0}</span>
              </button>
              <button
                type="button"
                role="tab"
                aria-selected={tab === "excluded"}
                className={`sskip-filter-pill${tab === "excluded" ? " active" : ""}`}
                onClick={() => setTab("excluded")}
              >
                <span>已排除网盘</span>
                {scannedOnce && <span className="sskip-pill-num">{excludedSeries.length}</span>}
              </button>
              <button
                type="button"
                role="tab"
                aria-selected={tab === "settings"}
                className={`sskip-filter-pill${tab === "settings" ? " active" : ""}`}
                onClick={() => setTab("settings")}
              >
                <IcoSliders size={14} />
                <span>跳过设置</span>
              </button>
            </div>
            <div className="sskip-bar-status">
              <span className={`sskip-status-chip ${snap?.ffmpegReady ? "is-ok" : "is-warn"}`}>
                {snap?.ffmpegReady ? "NAS ffmpeg 已就绪" : "NAS 未检测到 ffmpeg"}
              </span>
            </div>
          </div>

          {tab === "local" && (
            <SmartSkipLocalTab
              scanning={scanning}
              scannedOnce={scannedOnce}
              localSeries={effectiveLocalSeries}
              taskBySeason={taskBySeason}
              submittingSeason={submittingSeason}
              ffmpegReady={!!snap?.ffmpegReady}
              onAnalyzeSeason={handleAnalyzeSeason}
            />
          )}

          {tab === "results" && (
            <SmartSkipResultsTab
              tasks={snap?.tasks || []}
              totalSegments={snap?.segments.length ?? 0}
              groupedSegments={groupedSegments}
              loading={loading}
              onRefresh={loadList}
              onDeleteSegment={handleDeleteSegment}
              onToast={showToast}
            />
          )}

          {tab === "excluded" && <SmartSkipExcludedTab excludedSeries={excludedSeries} />}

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
