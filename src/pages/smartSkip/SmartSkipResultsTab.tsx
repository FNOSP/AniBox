import { useMemo, useState } from "react";
import {
  ChevronDown as IcoChevronDown,
  ChevronRight as IcoChevronRight,
  FilePenLine as IcoEdit,
  Film as IcoFilm,
  Folder as IcoFolder,
  RefreshCw as IcoRefresh,
  RotateCcw as IcoRetry,
  Trash2 as IcoTrash,
} from "@/components/icons";
import { imgUrl } from "../../lib/images";
import {
  formatSkipRange,
  formatSkipTime,
  parseSkipTimeInput,
  updateSmartSkipSegment,
  type SmartSkipSegmentItem,
  type SmartSkipTaskItem,
} from "../../lib/smartSkipApi";
import {
  taskStatusLabel,
  type EditSegForm,
  type SegmentGroup,
  type TaskStatusFilter,
} from "./smartSkipShared";

export function SmartSkipResultsTab({
  tasks,
  totalSegments,
  groupedSegments,
  loading,
  ffmpegReady,
  retryingFailed,
  onRefresh,
  onRetryTask,
  onRetryAllFailed,
  onDeleteSegment,
  onToast,
}: {
  tasks: SmartSkipTaskItem[];
  totalSegments: number;
  groupedSegments: SegmentGroup[];
  loading: boolean;
  ffmpegReady: boolean;
  retryingFailed: boolean;
  onRefresh: (silent?: boolean) => void | Promise<void>;
  onRetryTask: (task: SmartSkipTaskItem) => void | Promise<void>;
  onRetryAllFailed: (failedTasks: SmartSkipTaskItem[]) => void | Promise<void>;
  onDeleteSegment: (params: { episodeGuid?: string; seasonGuid?: string }) => void | Promise<void>;
  onToast: (msg: string) => void;
}) {
  const [taskFilter, setTaskFilter] = useState<TaskStatusFilter>("all");
  const [expandedGroups, setExpandedGroups] = useState<Record<string, boolean>>({});
  const [editingEp, setEditingEp] = useState<string | null>(null);
  const [editForm, setEditForm] = useState<EditSegForm>({
    seasonGuid: "",
    introStart: "00:00",
    introEnd: "00:00",
    creditsStart: "00:00",
    creditsEnd: "00:00",
    applyToSeason: false,
  });
  const [editSaving, setEditSaving] = useState(false);

  const taskCounts = useMemo(() => {
    let active = 0;
    let completed = 0;
    let failed = 0;
    for (const t of tasks) {
      if (t.status === "PENDING" || t.status === "RUNNING") active++;
      else if (t.status === "COMPLETED") completed++;
      else if (t.status === "FAILED") failed++;
    }
    return { all: tasks.length, active, completed, failed };
  }, [tasks]);

  const failedTasks = useMemo(
    () => tasks.filter((t) => t.status === "FAILED" && t.type === "SEASON" && t.guid),
    [tasks],
  );

  const visibleTasks = useMemo(() => {
    if (taskFilter === "all") return tasks;
    return tasks.filter((t) => {
      if (taskFilter === "active") return t.status === "PENDING" || t.status === "RUNNING";
      if (taskFilter === "completed") return t.status === "COMPLETED";
      if (taskFilter === "failed") return t.status === "FAILED";
      return true;
    });
  }, [tasks, taskFilter]);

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
      onToast("时间格式无效，请使用 分:秒（如 01:30）或秒数");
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
      onToast(
        res.updated > 1
          ? `已保存并同步应用到本季 ${res.updated} 集`
          : "已保存该集手动微调结果",
      );
      await onRefresh(true);
    } catch (e) {
      onToast(String(e));
    } finally {
      setEditSaving(false);
    }
  };

  return (
    <div className="sskip-results-wrap">
      <div className="sskip-subhead">
        <div className="sskip-subhead-left">
          <span>最近分析任务</span>
          {tasks.length > 0 && (
            <div className="sskip-task-filters" role="group" aria-label="筛选任务状态">
              <button
                type="button"
                className={`sskip-chip-filter${taskFilter === "all" ? " active" : ""}`}
                onClick={() => setTaskFilter("all")}
              >
                <span>全部</span>
                <span className="sskip-pill-num">{taskCounts.all}</span>
              </button>
              {taskCounts.active > 0 && (
                <button
                  type="button"
                  className={`sskip-chip-filter${taskFilter === "active" ? " active" : ""}`}
                  onClick={() => setTaskFilter("active")}
                >
                  <span>进行中</span>
                  <span className="sskip-pill-num">{taskCounts.active}</span>
                </button>
              )}
              <button
                type="button"
                className={`sskip-chip-filter${taskFilter === "completed" ? " active" : ""}`}
                onClick={() => setTaskFilter("completed")}
              >
                <span>已完成</span>
                <span className="sskip-pill-num">{taskCounts.completed}</span>
              </button>
              {taskCounts.failed > 0 && (
                <button
                  type="button"
                  className={`sskip-chip-filter is-danger${taskFilter === "failed" ? " active" : ""}`}
                  onClick={() => setTaskFilter("failed")}
                >
                  <span>失败</span>
                  <span className="sskip-pill-num">{taskCounts.failed}</span>
                </button>
              )}
            </div>
          )}
        </div>

        <div className="sskip-subhead-actions">
          {failedTasks.length > 0 && (
            <button
              type="button"
              className="sskip-mini-btn is-danger"
              disabled={retryingFailed || !ffmpegReady}
              onClick={() => void onRetryAllFailed(failedTasks)}
            >
              <IcoRetry size={12} />
              <span>{retryingFailed ? "重试中…" : `重试全部失败 (${failedTasks.length})`}</span>
            </button>
          )}
          <button
            type="button"
            className="sskip-mini-btn"
            disabled={loading}
            onClick={() => void onRefresh(false)}
          >
            <IcoRefresh size={12} />
            <span>刷新</span>
          </button>
        </div>
      </div>

      {visibleTasks.length === 0 ? (
        <div className="sskip-empty-panel">
          {tasks.length === 0 ? "暂无分析任务" : "当前筛选条件下暂无任务"}
        </div>
      ) : (
        <div className="sskip-task-grid">
          {visibleTasks.map((t) => {
            const stLow = t.status.toLowerCase();
            const isFailed = t.status === "FAILED";
            const isDone = t.status === "COMPLETED";
            return (
              <div key={`${t.type}:${t.guid}`} className={`sskip-task-card is-${stLow}`}>
                <div className="sskip-task-head">
                  <span className="sskip-card-title" title={t.title || t.guid}>
                    {t.title || t.guid}
                  </span>
                  <span className={`sskip-status-chip is-${stLow}`}>
                    {taskStatusLabel(t.status)}
                  </span>
                </div>
                {t.message && (
                  <div className="sskip-task-msg" title={t.message}>
                    {t.message}
                  </div>
                )}
                <div className="sskip-prog-row">
                  <div className="sskip-prog-track">
                    <div
                      className={`sskip-prog-bar${isFailed ? " is-failed" : isDone ? " is-completed" : ""}`}
                      style={{ width: `${t.progress}%` }}
                    />
                  </div>
                  <span className="sskip-mono">{t.progress}%</span>
                  {isFailed && t.type === "SEASON" && t.guid && (
                    <button
                      type="button"
                      className="sskip-mini-btn is-danger sskip-task-retry"
                      disabled={!ffmpegReady}
                      onClick={() => void onRetryTask(t)}
                    >
                      <IcoRetry size={11} />
                      <span>重试</span>
                    </button>
                  )}
                </div>
              </div>
            );
          })}
        </div>
      )}

      <div className="sskip-subhead" style={{ marginTop: 24 }}>
        <span>已分析分段明细（{totalSegments} 集）</span>
      </div>
      {groupedSegments.length === 0 ? (
        <div className="sskip-empty-panel">暂无匹配的片头片尾分段缓存</div>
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
                      {grp.libraryName && (
                        <span className="sskip-lib-tag">
                          <IcoFolder size={11} />
                          <span>{grp.libraryName}</span>
                        </span>
                      )}
                      <span>已分析 {grp.items.length} 集</span>
                      <span>
                        片头 {introHit.length}/{grp.items.length}
                      </span>
                      <span>
                        片尾 {outroHit.length}/{grp.items.length}
                      </span>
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
                          onClick={() => void onDeleteSegment({ seasonGuid: grp.seasonGuid })}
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
                                  void onDeleteSegment({ episodeGuid: seg.episodeGuid })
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
  );
}
