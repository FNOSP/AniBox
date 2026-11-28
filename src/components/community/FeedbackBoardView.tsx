/* 社区「反馈建议 & 官方计划版（Roadmap）」视图：
   · 上方看板：集中展示管理员采纳并「订选到计划版（pinned）」的事项（分三列：已采纳/计划中、正在开发、已上线）
   · 下方列表：全量用户反馈建议池，支持按状态筛选、提交新建议、管理员内嵌实时更新状态/备注、全员跟帖讨论 */
import { useCallback, useEffect, useMemo, useState } from "react";
import {
  CheckCircle2 as IcoDone,
  Clock as IcoPlanned,
  Edit3 as IcoEdit,
  Hammer as IcoWip,
  Pin as IcoPin,
  RefreshCw as IcoRefresh,
} from "lucide-react";
import {
  PLAN_STATUS_META,
  deletePost,
  fetchFeed,
  fetchPlanBatch,
  type CommunityPost,
  type PlanStatus,
  type PostPlanMeta,
} from "../../lib/community";
import { PostCard, splitFeedbackTitle } from "./PostCard";
import { PostComposer } from "./PostComposer";

const BOARD_COLS: { key: PlanStatus; title: string }[] = [
  { key: "planned", title: "已采纳 / 计划中" },
  { key: "in_progress", title: "正在开发" },
  { key: "completed", title: "已上线" },
];

export function FeedbackBoardView({
  isAdmin,
  canWrite,
}: {
  isAdmin: boolean;
  canWrite: boolean;
}) {
  const [posts, setPosts] = useState<CommunityPost[] | null>(null);
  const [planMap, setPlanMap] = useState<Record<string, PostPlanMeta>>({});
  const [nextCursor, setNextCursor] = useState<number | null>(null);
  const [loadingMore, setLoadingMore] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [statusFilter, setStatusFilter] = useState<"all" | PlanStatus>("all");
  const [composing, setComposing] = useState(false);
  const [focusPostId, setFocusPostId] = useState("");
  const [err, setErr] = useState("");

  const hydratePlans = useCallback(async (list: CommunityPost[], force = false) => {
    const ids = list.filter((p) => !p.deleted).map((p) => p.id);
    if (ids.length === 0) return;
    try {
      const batch = await fetchPlanBatch(ids, force);
      setPlanMap((prev) => ({ ...prev, ...batch }));
    } catch {
      /* ignore */
    }
  }, []);

  const loadFeedback = useCallback(
    async (cursor: number, force = false) => {
      setErr("");
      if (cursor === 0 && !force) setPosts(null);
      if (force) setRefreshing(true);
      try {
        const r = await fetchFeed("hot", "feedback", cursor);
        setPosts((prev) => (cursor === 0 || !prev ? r.items : [...prev, ...r.items]));
        setNextCursor(r.nextCursor);
        await hydratePlans(r.items, force);
      } catch (e) {
        setErr(String(e));
        if (cursor === 0) setPosts([]);
      } finally {
        if (force) setRefreshing(false);
      }
    },
    [hydratePlans],
  );

  useEffect(() => {
    void loadFeedback(0, false);
  }, [loadFeedback]);

  const loadMore = async () => {
    if (loadingMore || nextCursor === null) return;
    setLoadingMore(true);
    await loadFeedback(nextCursor, false);
    setLoadingMore(false);
  };

  const handleDelete = async (p: CommunityPost) => {
    setErr("");
    try {
      await deletePost(p.id);
      setPosts((prev) => prev?.map((x) => (x.id === p.id ? { ...x, deleted: true, body: null } : x)) ?? prev);
    } catch (e) {
      setErr(String(e));
    }
  };

  // 官方计划版订选条目（pinned = true）
  const pinnedRoadmap = useMemo(() => {
    const out: Record<PlanStatus, CommunityPost[]> = {
      open: [],
      planned: [],
      in_progress: [],
      completed: [],
      declined: [],
    };
    for (const p of posts ?? []) {
      if (p.deleted || p.retracted) continue;
      const pl = planMap[p.id];
      if (!pl || !pl.pinned) continue;
      const colKey: PlanStatus =
        pl.status === "in_progress" || pl.status === "completed" ? pl.status : "planned";
      out[colKey].push(p);
    }
    return out;
  }, [posts, planMap]);

  const hasPinnedAny =
    pinnedRoadmap.planned.length + pinnedRoadmap.in_progress.length + pinnedRoadmap.completed.length > 0;

  const statusCounts = useMemo(() => {
    const c: Record<"all" | PlanStatus, number> = {
      all: 0,
      open: 0,
      planned: 0,
      in_progress: 0,
      completed: 0,
      declined: 0,
    };
    for (const p of posts ?? []) {
      if (p.deleted) continue;
      c.all++;
      const st = planMap[p.id]?.status ?? "open";
      c[st] = (c[st] ?? 0) + 1;
    }
    return c;
  }, [posts, planMap]);

  const filteredPosts = useMemo(() => {
    const list = (posts ?? []).filter((p) => !p.deleted);
    if (statusFilter === "all") return list;
    return list.filter((p) => (planMap[p.id]?.status ?? "open") === statusFilter);
  }, [posts, planMap, statusFilter]);

  const jumpToPost = (id: string) => {
    setStatusFilter("all");
    setFocusPostId(id);
    window.requestAnimationFrame(() => {
      const el = document.getElementById(`fb-post-${id}`);
      el?.scrollIntoView({ behavior: "smooth", block: "center" });
    });
  };

  return (
    <div className="cv2-fb-view">
      {/* 顶部：官方计划版订选看板（Roadmap） */}
      <section className="cv2-roadmap-box">
        <div className="cv2-roadmap-hd">
          <div className="cv2-roadmap-title">
            <IcoPin size={15} />
            <h3>官方计划版</h3>
            <span className="dhub-muted">管理员采纳订选的开发计划与实时进度</span>
          </div>
          <button
            type="button"
            className="dhub-btn-ghost"
            disabled={refreshing}
            onClick={() => void loadFeedback(0, true)}
          >
            <IcoRefresh size={13} className={refreshing ? "hist-sync-spin" : ""} />
            刷新状态
          </button>
        </div>

        {!hasPinnedAny ? (
          <div className="cv2-roadmap-empty">
            {isAdmin
              ? "当前暂无订选计划项：在下方任意反馈卡片点击「已采纳」或「订选到计划版」，即可实时呈现在此路线图看板中"
              : "管理员正在收集与评估大家的建议，采纳后的开发计划将实时展示在这里"}
          </div>
        ) : (
          <div className="cv2-roadmap-cols">
            {BOARD_COLS.map((col) => {
              const colItems = pinnedRoadmap[col.key];
              return (
                <div key={col.key} className={`cv2-rm-col col-${col.key}`}>
                  <div className="cv2-rm-colhd">
                    <span className="cv2-rm-colico">
                      {col.key === "planned" ? (
                        <IcoPlanned size={13} />
                      ) : col.key === "in_progress" ? (
                        <IcoWip size={13} />
                      ) : (
                        <IcoDone size={13} />
                      )}
                    </span>
                    <b>{col.title}</b>
                    <span className="cv2-rm-cnt">{colItems.length}</span>
                  </div>
                  <div className="cv2-rm-cards">
                    {colItems.length === 0 ? (
                      <div className="cv2-rm-colempty">暂无项目</div>
                    ) : (
                      colItems.map((item) => {
                        const { category, cleanTitle } = splitFeedbackTitle(item.title);
                        const pl = planMap[item.id];
                        return (
                          <button
                            key={item.id}
                            type="button"
                            className="cv2-rm-card"
                            onClick={() => jumpToPost(item.id)}
                          >
                            <div className="cv2-rm-cardtop">
                              <span className="cv2-work-chip cv2-work-chip-fb">{category}</span>
                              <span className="cv2-post-time">@{item.nick}</span>
                            </div>
                            <div className="cv2-rm-cardtitle">
                              {cleanTitle || (item.body ?? "").slice(0, 42)}
                            </div>
                            {pl?.note && <div className="cv2-rm-cardnote">{pl.note}</div>}
                          </button>
                        );
                      })
                    )}
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </section>

      {/* 工具条：状态筛选 + 发布新建议按钮 */}
      <div className="cv2-toolbar">
        <div className="cv2-filter-row" role="tablist" aria-label="反馈状态筛选">
          <button
            type="button"
            className={`cv2-fpill${statusFilter === "all" ? " on" : ""}`}
            onClick={() => setStatusFilter("all")}
          >
            全部 ({statusCounts.all})
          </button>
          {PLAN_STATUS_META.map((st) => (
            <button
              key={st.key}
              type="button"
              className={`cv2-fpill${statusFilter === st.key ? " on" : ""}`}
              onClick={() => setStatusFilter(st.key)}
            >
              {st.label} ({statusCounts[st.key] ?? 0})
            </button>
          ))}
        </div>

        {canWrite && !composing && (
          <button
            type="button"
            className="pl-solid pl-h-sm"
            onClick={() => setComposing(true)}
          >
            <IcoEdit size={13} />
            提交反馈建议
          </button>
        )}
      </div>

      {composing && canWrite && (
        <div className="cv2-card">
          <PostComposer
            board="feedback"
            onPosted={(p) => {
              setComposing(false);
              setPosts((prev) => [p, ...(prev ?? [])]);
              setPlanMap((prev) => ({
                ...prev,
                [p.id]: { status: "open", pinned: false, note: "", updatedAt: Date.now() },
              }));
            }}
            onCancel={() => setComposing(false)}
          />
        </div>
      )}

      {err && <div className="set-warn cv2-warn">{err}</div>}

      {/* 反馈列表 */}
      <div className="cv2-post-list">
        {posts === null && !err && <div className="empty">正在加载反馈建议…</div>}
        {posts !== null && filteredPosts.length === 0 && !err && (
          <div className="empty">当前筛选下暂无反馈建议</div>
        )}
        {filteredPosts.map((p) => (
          <div key={p.id} id={`fb-post-${p.id}`} className={focusPostId === p.id ? "cv2-focus-ring" : ""}>
            <PostCard
              post={p}
              plan={planMap[p.id]}
              defaultExpandReplies={focusPostId === p.id}
              canWrite={canWrite}
              canReport={!p.mine}
              isAdmin={isAdmin}
              onDelete={p.mine ? (x) => void handleDelete(x) : undefined}
              onChanged={(updated) =>
                setPosts((prev) => prev?.map((x) => (x.id === updated.id ? updated : x)) ?? prev)
              }
              onPlanChanged={(postId, next) =>
                setPlanMap((prev) => ({ ...prev, [postId]: next }))
              }
            />
          </div>
        ))}
      </div>

      {nextCursor !== null && (
        <button type="button" className="cv2-more" onClick={() => void loadMore()} disabled={loadingMore}>
          {loadingMore ? "加载中…" : "加载更多建议"}
        </button>
      )}
    </div>
  );
}
