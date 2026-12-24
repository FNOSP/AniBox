/* 单帖详情页：完整动态卡片 + 默认展开全部楼中楼回帖交流 */
import { useCallback, useEffect, useState } from "react";
import { ArrowLeft as IcoBack, Star as IcoStar } from "@/components/icons";
import {
  fetchPlanBatch,
  fetchPostDetail,
  fetchSession,
  fetchTmdbMiniBatch,
  type CommunityPostDetail,
  type CommunitySession,
  type PostPlanMeta,
  type TmdbMiniMeta,
} from "../../lib/community";
import { onCommunitySessionChange } from "../../lib/communitySessionBus";
import type { TmdbDiscoverItem } from "../../types";
import { PostCard } from "./PostCard";
import { TgChannelPost } from "./TgChannelPost";

export function PostDetail({
  postId,
  onBack,
  onOpenWork,
  onRequireAuth,
}: {
  postId: string;
  onBack: () => void;
  onOpenWork?: (it: TmdbDiscoverItem, mediaType: "tv" | "movie") => void;
  onRequireAuth?: () => void;
}) {
  const [data, setData] = useState<CommunityPostDetail | null>(null);
  const [workMeta, setWorkMeta] = useState<TmdbMiniMeta | null>(null);
  const [plan, setPlan] = useState<PostPlanMeta | undefined>(undefined);
  const [loading, setLoading] = useState(true);
  const [err, setErr] = useState("");
  const [session, setSession] = useState<CommunitySession | null>(null);

  useEffect(() => {
    let alive = true;
    void fetchSession().then((v) => {
      if (alive) setSession(v);
    });
    const off = onCommunitySessionChange((next) => {
      if (alive) setSession(next);
    });
    return () => {
      alive = false;
      off();
    };
  }, []);

  const isAdmin = session?.role === "admin" || session?.badge === "admin";
  const banned = !!(session && "banned" in session && (session as CommunitySession & { banned?: boolean }).banned);

  const load = useCallback(async () => {
    setLoading(true);
    setErr("");
    try {
      const det = await fetchPostDetail(postId);
      setData(det);
      if (
        det.post.board === "talk" &&
        (det.post.mediaType === "movie" || det.post.mediaType === "tv") &&
        det.post.tmdbId > 0
      ) {
        const metaMap = await fetchTmdbMiniBatch([
          { mediaType: det.post.mediaType, tmdbId: det.post.tmdbId },
        ]).catch((): Record<string, TmdbMiniMeta> => ({}));
        setWorkMeta(metaMap[`${det.post.mediaType}:${det.post.tmdbId}`] ?? null);
      } else if (det.post.board === "feedback") {
        const pm = await fetchPlanBatch([det.post.id], false).catch((): Record<string, PostPlanMeta> => ({}));
        setPlan(pm[det.post.id]);
      }
    } catch (e) {
      setErr(String(e));
    } finally {
      setLoading(false);
    }
  }, [postId]);

  useEffect(() => {
    void load();
  }, [load]);

  return (
    <div className="cv2-detail">
      <div className="cv2-detail-hd">
        <button type="button" className="cv2-btn-ghost" onClick={onBack}>
          <IcoBack size={13} strokeWidth={2} /> 返回列表
        </button>
        {data?.workScore && data.workScore.count > 0 && (
          <span className="cv2-detail-score" title="AniBox 社区综合评分">
            <IcoStar size={12} strokeWidth={2} aria-hidden="true" />
            社区均分 {data.workScore.avg.toFixed(1)}（{data.workScore.count} 人）
          </span>
        )}
      </div>

      {loading && <div className="empty">加载中…</div>}
      {err && <div className="set-warn cv2-warn">{err}</div>}

      {data &&
        (data.post.board === "talk" ? (
          <div className="tg-channel-canvas compact">
            <div className="tg-channel-stream">
              <TgChannelPost
                post={data.post}
                workMeta={workMeta}
                defaultExpandReplies
                canWrite={!!session && !banned}
                canReport={!!session && !banned && !data.post.mine}
                isAdmin={!!isAdmin}
                onChanged={() => void load()}
                onOpenWork={onOpenWork}
                onRequireAuth={!session ? onRequireAuth : undefined}
              />
            </div>
          </div>
        ) : (
          <PostCard
            post={data.post}
            workMeta={workMeta}
            plan={plan}
            defaultExpandReplies
            canWrite={!!session && !banned}
            canReport={!!session && !banned && !data.post.mine}
            isAdmin={!!isAdmin}
            onChanged={() => void load()}
            onPlanChanged={(_, next) => setPlan(next)}
            onRequireAuth={!session ? onRequireAuth : undefined}
          />
        ))}
    </div>
  );
}
