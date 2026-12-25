// pages/SmartSkipPage.tsx —— 桌面端「片头片尾」侧边栏独立管理页（1:1 同步 Web 端全宽风格）。
// 通过已激活的 ABK1_ 授权码与 NAS AniBox FPK 通信，集中管理 NAS 本地剧集筛选、分析任务、
// 左封面折叠结果明细与单集/整季手动微调、跳过策略/分析计划/音频指纹参数设置。
import "../styles/78-smart-skip.css";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  Check as IcoCheck,
  ChevronDown as IcoChevronDown,
  ChevronLeft as IcoBack,
  ChevronRight as IcoChevronRight,
  FilePenLine as IcoEdit,
  Film as IcoFilm,
  KeyRound as IcoKey,
  Play as IcoPlay,
  RefreshCw as IcoRefresh,
  Search as IcoSearch,
  SlidersHorizontal as IcoSliders,
  Sparkles as IcoSparkles,
  Trash2 as IcoTrash,
} from "@/components/icons";
import { imgUrl } from "../lib/images";
import {
  clearAllSmartSkipCache,
  deleteSmartSkipCache,
  fetchSmartSkipList,
  formatSkipRange,
  formatSkipTime,
  parseSkipTimeInput,
  scanLocalSeriesForSkip,
  triggerAnalyzeSeason,
  updateSmartSkipConfig,
  updateSmartSkipSegment,
  type ExcludedSeriesItem,
  type LocalSeriesItem,
  type SmartSkipConfig,
  type SmartSkipListSnapshot,
  type SmartSkipSegmentItem,
  type SmartSkipTaskItem,
} from "../lib/smartSkipApi";

type SkipTab = "local" | "results" | "excluded" | "settings";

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
  const [submittingSeason, setSubmittingSeason] = useState<Record<string, boolean>>({});
  const [batchBusy, setBatchBusy] = useState(false);
  const [cfgBusy, setCfgBusy] = useState(false);

  const [expandedGroups, setExpandedGroups] = useState<Record<string, boolean>>({});
  const [editingEp, setEditingEp] = useState<string | null>(null);
  const [editForm, setEditForm] = useState({
    seasonGuid: "",
    introStart: "00:00",
    introEnd: "00:00",
    creditsStart: "00:00",
    creditsEnd: "00:00",
    applyToSeason: false,
  });
  const [editSaving, setEditSaving] = useState(false);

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
      const msg = String(e);
      if (!silent) setConnectErr(msg);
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
        setScannedOnce(true);
        setConnectErr(null);
        if (!silent) {
          showToast(
            `筛选完成：NAS 本地 ${res.localCount} 部，自动排除网盘/远程 ${res.excludedCount} 部`,
          );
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

  const groupedSegments = useMemo(() => {
    const map = new Map<
      string,
      {
        key: string;
        seasonGuid: string;
        seriesTitle: string;
        seasonTitle: string;
        title: string;
        poster: string;
        items: SmartSkipSegmentItem[];
      }
    >();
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
      showToast(`已加入分析队列：${seriesTitle} ${seasonTitle}（本地 ${res.localEpisodes} 集）`);
      await loadList(true);
    } catch (e) {
      showToast(String(e));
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
      showToast("所有 NAS 本地剧集均已分析或在队列中");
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
          /* skip */
        }
      }
      showToast(`已提交 ${okCount} 个本地剧集季进入分析队列`);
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

  const openManualEdit = (seg: SmartSkipSegmentItem) => {
    if (editingEp === seg.episodeGuid) {
      setEditingEp(null);
      return;
    }
    setEditingEp(seg.episodeGuid);
    setEditForm({
      seasonGuid: seg.seasonGuid || "",
      introStart: seg.introStart > 0 ? formatSkipTime(seg.introStart) : "00:00",
      introEnd: seg.introEnd > 0 ? formatSkipTime(seg.introEnd) : "00:00",
      creditsStart: seg.creditsStart > 0 ? formatSkipTime(seg.creditsStart) : "00:00",
      creditsEnd: seg.creditsEnd > 0 ? formatSkipTime(seg.creditsEnd) : "00:00",
      applyToSeason: false,
    });
  };

  const handleSaveManualEdit = async (episodeGuid: string) => {
    const introStart = parseSkipTimeInput(editForm.introStart);
    const introEnd = parseSkipTimeInput(editForm.introEnd);
    const creditsStart = parseSkipTimeInput(editForm.creditsStart);
    const creditsEnd = parseSkipTimeInput(editForm.creditsEnd);
    if (
      Number.isNaN(introStart) ||
      Number.isNaN(introEnd) ||
      Number.isNaN(creditsStart) ||
      Number.isNaN(creditsEnd)
    ) {
      showToast("时间格式无效，请使用 分:秒（如 01:30）或秒数");
      return;
    }
    setEditSaving(true);
    try {
      const res = await updateSmartSkipSegment({
        episodeGuid,
        seasonGuid: editForm.seasonGuid || undefined,
        introStart,
        introEnd,
        creditsStart,
        creditsEnd,
        applyToSeason: editForm.applyToSeason,
      });
      setEditingEp(null);
      showToast(
        res.updated > 1
          ? `已保存并同步应用到本季 ${res.updated} 集`
          : "已保存该集手动微调结果",
      );
      await loadList(true);
    } catch (e) {
      showToast(String(e));
    } finally {
      setEditSaving(false);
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
    <main className="content sskip-full-page">
      {toast && <div className="sskip-toast">{toast}</div>}

      <div className="page-head sskip-page-head">
        <button type="button" className="back sskip-circle-back" onClick={onBack} aria-label="返回">
          <IcoBack size={16} strokeWidth={2} />
        </button>
        <h3>片头片尾</h3>
        <span className="muted">
          {connectErr
            ? "未连接 NAS 增强服务"
            : scannedOnce
              ? `${localSeries.length} 部本地剧集`
              : "扫描中…"}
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
            <>
              {scanning && !scannedOnce ? (
                <div className="empty">正在筛选 NAS 本地硬盘剧集…</div>
              ) : localSeries.length === 0 ? (
                <div className="empty">未发现可分析的 NAS 本地多集剧集（网盘 / STRM 已自动排除）</div>
              ) : (
                <div className="sskip-card-grid">
                  {localSeries.map((series) => {
                    const posterSrc = series.poster ? imgUrl(series.poster) : "";
                    return (
                      <article key={series.seriesGuid} className="sskip-media-card">
                        <div className="sskip-poster-wrap">
                          {posterSrc ? (
                            <img src={posterSrc} alt={series.title} loading="lazy" />
                          ) : (
                            <div className="sskip-poster-empty">
                              <IcoFilm size={20} strokeWidth={1.6} />
                            </div>
                          )}
                          <span className="sskip-fs-badge">{series.fsType || "local"}</span>
                        </div>
                        <div className="sskip-card-body">
                          <div className="sskip-card-top">
                            <div className="sskip-card-title" title={series.title}>
                              {series.title}
                            </div>
                            {series.year && <span className="sskip-year">{series.year}</span>}
                          </div>
                          <div className="sskip-card-seasons">
                            {series.seasons.map((sea) => {
                              const task = taskBySeason.get(sea.seasonGuid);
                              const running = task?.status === "PENDING" || task?.status === "RUNNING";
                              const busy = !!submittingSeason[sea.seasonGuid] || running;
                              const done = sea.analyzedCount > 0;
                              return (
                                <div key={sea.seasonGuid} className="sskip-card-season-row">
                                  <div className="sskip-card-season-meta">
                                    <span className="sskip-card-season-name">{sea.title}</span>
                                    <span className="sskip-card-season-cnt">
                                      {sea.analyzedCount}/{sea.episodeCount} 集
                                    </span>
                                    {running && (
                                      <span className="sskip-inline-prog">
                                        {taskStatusLabel(task.status)} {task.progress}%
                                      </span>
                                    )}
                                    {task?.status === "FAILED" && task.message && (
                                      <span className="sskip-inline-err" title={task.message}>
                                        失败
                                      </span>
                                    )}
                                  </div>
                                  <button
                                    type="button"
                                    className={`sskip-mini-btn${done ? "" : " is-accent"}`}
                                    disabled={busy || !snap?.ffmpegReady}
                                    onClick={() =>
                                      void handleAnalyzeSeason(
                                        sea.seasonGuid,
                                        series.title,
                                        sea.title,
                                        done,
                                      )
                                    }
                                  >
                                    <IcoRefresh size={12} />
                                    <span>
                                      {running ? `${task?.progress ?? 0}%` : done ? "重扫" : "分析"}
                                    </span>
                                  </button>
                                </div>
                              );
                            })}
                          </div>
                        </div>
                      </article>
                    );
                  })}
                </div>
              )}
            </>
          )}

          {tab === "results" && (
            <div className="sskip-results-wrap">
              <div className="sskip-subhead">
                <span>最近分析任务</span>
                <button
                  type="button"
                  className="sskip-mini-btn"
                  disabled={loading}
                  onClick={() => void loadList(false)}
                >
                  <IcoRefresh size={12} />
                  <span>刷新</span>
                </button>
              </div>
              {(snap?.tasks.length ?? 0) === 0 ? (
                <div className="sskip-empty-panel">暂无分析任务</div>
              ) : (
                <div className="sskip-task-grid">
                  {(snap?.tasks || []).map((t) => (
                    <div key={`${t.type}:${t.guid}`} className="sskip-task-card">
                      <div className="sskip-task-head">
                        <span className="sskip-card-title">{t.title || t.guid}</span>
                        <span className={`sskip-status-chip is-${t.status.toLowerCase()}`}>
                          {taskStatusLabel(t.status)}
                        </span>
                      </div>
                      {t.message && <div className="sskip-task-msg">{t.message}</div>}
                      <div className="sskip-prog-row">
                        <div className="sskip-prog-track">
                          <div className="sskip-prog-bar" style={{ width: `${t.progress}%` }} />
                        </div>
                        <span className="sskip-mono">{t.progress}%</span>
                      </div>
                    </div>
                  ))}
                </div>
              )}

              <div className="sskip-subhead" style={{ marginTop: 24 }}>
                <span>已分析分段明细（{snap?.segments.length ?? 0} 集）</span>
              </div>
              {groupedSegments.length === 0 ? (
                <div className="sskip-empty-panel">暂无已缓存的片头片尾分段</div>
              ) : (
                <div className="sskip-seg-cards">
                  {groupedSegments.map((grp) => {
                    const expanded = !!expandedGroups[grp.key];
                    const posterSrc = grp.poster ? imgUrl(grp.poster) : "";
                    const introHit = grp.items.filter((x) => x.introEnd > x.introStart);
                    const outroHit = grp.items.filter((x) => x.creditsEnd > x.creditsStart);
                    const confList = grp.items.filter((x) => x.confidence > 0).map((x) => x.confidence);
                    const avgConf =
                      confList.length > 0
                        ? Math.round((confList.reduce((a, b) => a + b, 0) / confList.length) * 100)
                        : 0;
                    const manualCount = grp.items.filter((x) => x.source === "manual").length;
                    const sampleIntro = introHit[0];
                    const sampleOutro = outroHit[0];

                    return (
                      <div key={grp.key} className={`sskip-seg-card${expanded ? " is-expanded" : ""}`}>
                        <div className="sskip-seg-summary">
                          <div className="sskip-seg-poster">
                            {posterSrc ? (
                              <img src={posterSrc} alt={grp.title} loading="lazy" />
                            ) : (
                              <div className="sskip-poster-empty">
                                <IcoFilm size={20} strokeWidth={1.6} />
                              </div>
                            )}
                          </div>
                          <div className="sskip-seg-summary-body">
                            <div className="sskip-seg-summary-top">
                              <div className="sskip-card-title" title={grp.title}>
                                {grp.seriesTitle || grp.title}
                              </div>
                              {grp.seasonTitle && (
                                <span className="sskip-status-chip">{grp.seasonTitle}</span>
                              )}
                            </div>
                            <div className="sskip-seg-metrics">
                              <span>已分析 {grp.items.length} 集</span>
                              <span>片头 {introHit.length}/{grp.items.length}</span>
                              <span>片尾 {outroHit.length}/{grp.items.length}</span>
                              {avgConf > 0 && <span>均置信度 {avgConf}%</span>}
                              {manualCount > 0 && <span className="is-manual">含 {manualCount} 集手动</span>}
                            </div>
                            <div className="sskip-seg-preview">
                              <span>
                                片头示例{" "}
                                <strong className="sskip-mono">
                                  {sampleIntro
                                    ? formatSkipRange(sampleIntro.introStart, sampleIntro.introEnd)
                                    : "未检出"}
                                </strong>
                              </span>
                              <span>
                                片尾示例{" "}
                                <strong className="sskip-mono">
                                  {sampleOutro
                                    ? formatSkipRange(sampleOutro.creditsStart, sampleOutro.creditsEnd)
                                    : "未检出"}
                                </strong>
                              </span>
                            </div>
                            <div className="sskip-seg-summary-actions">
                              <button
                                type="button"
                                className={`sskip-mini-btn${expanded ? "" : " is-accent"}`}
                                onClick={() =>
                                  setExpandedGroups((prev) => ({
                                    ...prev,
                                    [grp.key]: !prev[grp.key],
                                  }))
                                }
                              >
                                {expanded ? <IcoChevronDown size={13} /> : <IcoChevronRight size={13} />}
                                <span>{expanded ? "收起明细" : "展开查看 / 编辑"}</span>
                              </button>
                              {grp.seasonGuid && (
                                <button
                                  type="button"
                                  className="sskip-mini-btn"
                                  onClick={() => void handleDeleteSegment({ seasonGuid: grp.seasonGuid })}
                                >
                                  <IcoTrash size={12} />
                                  <span>清除本季</span>
                                </button>
                              )}
                            </div>
                          </div>
                        </div>

                        {expanded && (
                          <div className="sskip-seg-detail">
                            <div className="sskip-seg-grid is-head">
                              <span>集数</span>
                              <span>片头区间</span>
                              <span>片尾区间</span>
                              <span>来源 / 置信</span>
                              <span>操作</span>
                            </div>
                            {grp.items.map((seg) => {
                              const isEditing = editingEp === seg.episodeGuid;
                              return (
                                <div key={seg.episodeGuid} className="sskip-seg-item-wrap">
                                  <div className="sskip-seg-grid">
                                    <span>
                                      {seg.episodeNumber
                                        ? `第 ${seg.episodeNumber} 集`
                                        : seg.episodeGuid.slice(0, 8)}
                                    </span>
                                    <span className="sskip-mono">
                                      {formatSkipRange(seg.introStart, seg.introEnd)}
                                    </span>
                                    <span className="sskip-mono">
                                      {formatSkipRange(seg.creditsStart, seg.creditsEnd)}
                                    </span>
                                    <span className="sskip-mono">
                                      {seg.source === "manual"
                                        ? "手动"
                                        : seg.confidence > 0
                                          ? `${Math.round(seg.confidence * 100)}%`
                                          : "—"}
                                    </span>
                                    <div className="sskip-seg-ops">
                                      <button
                                        type="button"
                                        className="sskip-del-icon"
                                        title="手动微调片头片尾"
                                        onClick={() => openManualEdit(seg)}
                                      >
                                        <IcoEdit size={13} />
                                      </button>
                                      <button
                                        type="button"
                                        className="sskip-del-icon"
                                        title="删除该集缓存"
                                        onClick={() =>
                                          void handleDeleteSegment({ episodeGuid: seg.episodeGuid })
                                        }
                                      >
                                        <IcoTrash size={13} />
                                      </button>
                                    </div>
                                  </div>
                                  {isEditing && (
                                    <div className="sskip-edit-drawer">
                                      <div className="sskip-edit-fields">
                                        <label className="sskip-edit-field">
                                          <span>片头开始</span>
                                          <input
                                            type="text"
                                            value={editForm.introStart}
                                            placeholder="00:00"
                                            onChange={(e) =>
                                              setEditForm((f) => ({ ...f, introStart: e.target.value }))
                                            }
                                          />
                                        </label>
                                        <label className="sskip-edit-field">
                                          <span>片头结束</span>
                                          <input
                                            type="text"
                                            value={editForm.introEnd}
                                            placeholder="01:30"
                                            onChange={(e) =>
                                              setEditForm((f) => ({ ...f, introEnd: e.target.value }))
                                            }
                                          />
                                        </label>
                                        <label className="sskip-edit-field">
                                          <span>片尾开始</span>
                                          <input
                                            type="text"
                                            value={editForm.creditsStart}
                                            placeholder="21:30"
                                            onChange={(e) =>
                                              setEditForm((f) => ({ ...f, creditsStart: e.target.value }))
                                            }
                                          />
                                        </label>
                                        <label className="sskip-edit-field">
                                          <span>片尾结束</span>
                                          <input
                                            type="text"
                                            value={editForm.creditsEnd}
                                            placeholder="23:00"
                                            onChange={(e) =>
                                              setEditForm((f) => ({ ...f, creditsEnd: e.target.value }))
                                            }
                                          />
                                        </label>
                                      </div>
                                      <div className="sskip-edit-foot">
                                        <label className="sskip-edit-check">
                                          <input
                                            type="checkbox"
                                            checked={editForm.applyToSeason}
                                            onChange={(e) =>
                                              setEditForm((f) => ({
                                                ...f,
                                                applyToSeason: e.target.checked,
                                              }))
                                            }
                                          />
                                          <span>同步应用到本季全部已分析集数</span>
                                        </label>
                                        <div className="sskip-edit-btns">
                                          <button
                                            type="button"
                                            className="sskip-mini-btn"
                                            onClick={() => setEditingEp(null)}
                                          >
                                            取消
                                          </button>
                                          <button
                                            type="button"
                                            className="sskip-mini-btn is-accent"
                                            disabled={editSaving}
                                            onClick={() => void handleSaveManualEdit(seg.episodeGuid)}
                                          >
                                            {editSaving ? "保存中…" : "保存微调"}
                                          </button>
                                        </div>
                                      </div>
                                    </div>
                                  )}
                                </div>
                              );
                            })}
                          </div>
                        )}
                      </div>
                    );
                  })}
                </div>
              )}
            </div>
          )}

          {tab === "excluded" && (
            <>
              {excludedSeries.length === 0 ? (
                <div className="empty">当前没有被排除的网盘或远程挂载剧集</div>
              ) : (
                <div className="sskip-excluded-grid">
                  {excludedSeries.map((ex) => (
                    <div key={ex.seriesGuid} className="sskip-excluded-card">
                      <span className="sskip-card-title" title={ex.title}>
                        {ex.title}
                      </span>
                      <span className="sskip-excluded-reason">{ex.reason}</span>
                    </div>
                  ))}
                </div>
              )}
            </>
          )}

          {tab === "settings" && (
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
                      onClick={() => void handlePatchConfig({ enabled: !snap?.config.enabled })}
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
                      onClick={() => void handlePatchConfig({ skipIntro: !snap?.config.skipIntro })}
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
                      onClick={() =>
                        void handlePatchConfig({ skipCredits: !snap?.config.skipCredits })
                      }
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
                      onClick={() => void handlePatchConfig({ autoSkip: !snap?.config.autoSkip })}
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
                      <button type="button" className="sskip-mini-btn" onClick={() => void handleClearAll()}>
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
                      onClick={() =>
                        void handlePatchConfig({ scheduleEnabled: !snap?.config.scheduleEnabled })
                      }
                    />
                  </div>
                  <div className="set-row">
                    <div className="set-label">定时执行周期</div>
                    <select
                      className="sskip-select"
                      value={snap?.config.scheduleIntervalHours ?? 24}
                      disabled={cfgBusy || !snap?.config.scheduleEnabled}
                      onChange={(e) =>
                        void handlePatchConfig({ scheduleIntervalHours: Number(e.target.value) })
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
                        void handlePatchConfig({
                          autoAnalyzeOnPlay: !snap?.config.autoAnalyzeOnPlay,
                        })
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
                      onChange={(e) =>
                        void handlePatchConfig({ introWindowSec: Number(e.target.value) })
                      }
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
                      onChange={(e) =>
                        void handlePatchConfig({ outroWindowSec: Number(e.target.value) })
                      }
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
                      onChange={(e) =>
                        void handlePatchConfig({ minSegmentSec: Number(e.target.value) })
                      }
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
                      onChange={(e) =>
                        void handlePatchConfig({ maxSegmentSec: Number(e.target.value) })
                      }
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
                      onChange={(e) =>
                        void handlePatchConfig({ corrThreshold: Number(e.target.value) })
                      }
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
                      value={snap?.config.maxEpisodesPerSeason ?? 24}
                      disabled={cfgBusy}
                      onChange={(e) =>
                        void handlePatchConfig({ maxEpisodesPerSeason: Number(e.target.value) })
                      }
                    >
                      <option value={12}>12 集</option>
                      <option value={24}>24 集（默认）</option>
                      <option value={50}>50 集</option>
                      <option value={100}>100 集</option>
                    </select>
                  </div>
                </div>
              </div>
            </div>
          )}
        </>
      )}
    </main>
  );
}
