/* 社区「反馈建议 & 官方计划版（Roadmap）」视图：
   · 上方双栏看板：左半边「官方计划版（优化建议）」+ 右半边「反馈 Bug」，支持自定义添加与就地编辑；
   · 下方列表：全量用户反馈建议池，选择「优化建议 / 反馈Bug」创建后自动上对应订选榜。 */
import { useCallback, useEffect, useMemo, useState } from "react";
import { Bug as IcoBug, Edit3 as IcoEdit, Pin as IcoPin } from "@/components/icons";
import {
  PLAN_STATUS_META,
  deletePost,
  fetchFeed,
  fetchPlanBatch,
  fetchReactionBatch,
  type CommunityPost,
  type PlanStatus,
  type PostPlanMeta,
  type PostReactionItem,
} from "../../lib/community";
import { PostCard, splitFeedbackTitle } from "./PostCard";
import { PostComposer } from "./PostComposer";
import { RoadmapBoard, type BoardColumnDef } from "./RoadmapBoard";

const PLAN_COLS: BoardColumnDef[] = [
  { key: "planned", title: "已采纳 / 计划中" },
  { key: "in_progress", title: "正在开发" },
  { key: "completed", title: "已上线" },
];

const BUG_COLS: BoardColumnDef[] = [
  { key: "planned", title: "待处理 / 计划中" },
  { key: "in_progress", title: "修复中" },
  { key: "completed", title: "已修复" },
];

function isBugCategory(cat: string): boolean {
  return cat === "反馈Bug" || cat === "问题反馈";
}

function isAutoPinCategory(cat: string): boolean {
  return cat === "优化建议" || cat === "反馈Bug";
}

function emptyCols(): Record<PlanStatus, CommunityPost[]> {
  return { open: [], planned: [], in_progress: [], completed: [], declined: [] };
}

export function FeedbackBoardView({
  isAdmin,
  canWrite,
  isLoggedIn = true,
  accountKey = "",
  onRequireAuth,
}: {
  isAdmin: boolean;
  canWrite: boolean;
  isLoggedIn?: boolean;
  accountKey?: string;
  onRequireAuth?: () => void;
}) {
  const [posts, setPosts] = useState<CommunityPost[] | null>(null);
  const [planMap, setPlanMap] = useState<Record<string, PostPlanMeta>>({});
  const [reactionMap, setReactionMap] = useState<Record<string, PostReactionItem[]>>({});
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
      const [batch, reacts] = await Promise.all([
        fetchPlanBatch(ids, force).catch(() => ({})),
        fetchReactionBatch(ids, force).catch(() => ({})),
      ]);
      setPlanMap((prev) => ({ ...prev, ...batch }));
      setReactionMap((prev) => ({ ...prev, ...reacts }));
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
  }, [loadFeedback, accountKey]);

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

  // 有效计划状态：有服务端人工记录以服务端为准；否则「优化建议 / 反馈Bug」新帖自动上对应订选榜
  const effectivePlanMap = useMemo(() => {
    const out: Record<string, PostPlanMeta> = {};
    for (const p of posts ?? []) {
      const raw = planMap[p.id];
      if (raw && raw.updatedAt > 0) {
        out[p.id] = raw;
        continue;
      }
      const { category } = splitFeedbackTitle(p.title);
      if (isAutoPinCategory(category)) {
        out[p.id] = { status: "planned", pinned: true, note: raw?.note ?? "", updatedAt: 0 };
      } else if (raw) {
        out[p.id] = raw;
      }
    }
    return out;
  }, [posts, planMap]);

  // 双栏订选看板分组（左：官方计划版 / 优化建议，右：反馈 Bug）
  const { planCols, bugCols } = useMemo(() => {
    const planOut = emptyCols();
    const bugOut = emptyCols();
    for (const p of posts ?? []) {
      if (p.deleted || p.retracted) continue;
      const pl = effectivePlanMap[p.id];
      if (!pl || !pl.pinned) continue;
      const colKey: PlanStatus =
        pl.status === "in_progress" || pl.status === "completed" ? pl.status : "planned";
      const { category } = splitFeedbackTitle(p.title);
      if (isBugCategory(category)) {
        bugOut[colKey].push(p);
      } else {
        planOut[colKey].push(p);
      }
    }
    const sortNewestFirst = (a: CommunityPost, b: CommunityPost) => (b.createdAt ?? 0) - (a.createdAt ?? 0);
    for (const k of ["planned", "in_progress", "completed"] as PlanStatus[]) {
      planOut[k].sort(sortNewestFirst);
      bugOut[k].sort(sortNewestFirst);
    }
    return { planCols: planOut, bugCols: bugOut };
  }, [posts, effectivePlanMap]);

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
      const st = effectivePlanMap[p.id]?.status ?? "open";
      c[st] = (c[st] ?? 0) + 1;
    }
    return c;
  }, [posts, effectivePlanMap]);

  const filteredPosts = useMemo(() => {
    const list = (posts ?? []).filter((p) => !p.deleted);
    if (statusFilter === "all") return list;
    return list.filter((p) => (effectivePlanMap[p.id]?.status ?? "open") === statusFilter);
  }, [posts, effectivePlanMap, statusFilter]);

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
      {/* 顶部双栏看板：左半边「官方计划版（优化建议）」 + 右半边「反馈 Bug」 */}
      <div className="cv2-dual-roadmap">
        <RoadmapBoard
          title="官方计划版"
          icon={<IcoPin size={15} />}
          category="优化建议"
          columns={PLAN_COLS}
          itemsByCol={planCols}
          planMap={effectivePlanMap}
          isAdmin={isAdmin}
          refreshing={refreshing}
          emptyHint={
            isAdmin
              ? "暂无优化建议计划项，可点击右上角「添加」或下方提交优化建议自动上榜"
              : "暂无优化建议计划项，提交「优化建议」后将自动展示在此"
          }
          onRefresh={() => void loadFeedback(0, true)}
          onJumpToPost={jumpToPost}
          onCustomCreated={(post, plan) => {
            setPosts((prev) => [post, ...(prev ?? [])]);
            setPlanMap((prev) => ({ ...prev, [post.id]: plan }));
          }}
          onPlanUpdated={(postId, next) =>
            setPlanMap((prev) => ({ ...prev, [postId]: next }))
          }
        />

        <RoadmapBoard
          title="反馈 Bug"
          icon={<IcoBug size={15} />}
          category="反馈Bug"
          columns={BUG_COLS}
          itemsByCol={bugCols}
          planMap={effectivePlanMap}
          isAdmin={isAdmin}
          refreshing={refreshing}
          emptyHint={
            isAdmin
              ? "暂无反馈 Bug 记录，可点击右上角「添加」或下方提交反馈 Bug 自动上榜"
              : "暂无反馈 Bug 记录，提交「反馈Bug」后将自动展示在此"
          }
          onRefresh={() => void loadFeedback(0, true)}
          onJumpToPost={jumpToPost}
          onCustomCreated={(post, plan) => {
            setPosts((prev) => [post, ...(prev ?? [])]);
            setPlanMap((prev) => ({ ...prev, [post.id]: plan }));
          }}
          onPlanUpdated={(postId, next) =>
            setPlanMap((prev) => ({ ...prev, [postId]: next }))
          }
        />
      </div>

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

        {(canWrite || (!isLoggedIn && onRequireAuth)) && !composing && (
          <button
            type="button"
            className="pl-solid pl-h-sm"
            onClick={() => {
              if (!isLoggedIn) {
                onRequireAuth?.();
                return;
              }
              setComposing(true);
            }}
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
                [p.id]: { status: "planned", pinned: true, note: "", updatedAt: 0 },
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
              plan={effectivePlanMap[p.id]}
              reactions={reactionMap[p.id]}
              defaultExpandReplies={focusPostId === p.id}
              canWrite={canWrite}
              canReport={isLoggedIn && canWrite && !p.mine}
              isAdmin={isAdmin}
              onRequireAuth={!isLoggedIn ? onRequireAuth : undefined}
              onDelete={p.mine ? (x) => void handleDelete(x) : undefined}
              onChanged={(updated) =>
                setPosts((prev) => prev?.map((x) => (x.id === updated.id ? updated : x)) ?? prev)
              }
              onPlanChanged={(postId, next) =>
                setPlanMap((prev) => ({ ...prev, [postId]: next }))
              }
              onReactionsChange={(postId, next) =>
                setReactionMap((prev) => ({ ...prev, [postId]: next }))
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
