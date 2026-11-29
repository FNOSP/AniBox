/* 作品详情页「评分与社区讨论」面板：
   · 顶部双栏：左卡「我的评分与评价」（1–5 星交互评分 + 标题/正文 + 一键发布到社区交流板块 + 同步保存本机评分），
     右卡「AniBox 社区综合评分」（均分 + 打分人数 + 1–5 星比例柱图）
   · 中部：本作品社区评价动态（支持直接展开楼中楼回帖交流）与作品级历史讨论
   · 底部：保留只读 Bangumi 吐槽区 */
import { useCallback, useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  Check as IcoCheck,
  MessageSquare as IcoMsgL,
  Send as IcoSendL,
  Star as IcoStar,
  Trash2 as IcoTrashL,
  UserRound as IcoUserL,
} from "lucide-react";
import {
  communityTagOf,
  createPost,
  deletePost,
  fetchSession,
  fetchWorkAgg,
  type CommunityPost,
  type CommunitySession,
  type CommunityWorkAgg,
} from "../../../lib/community";
import type { BgmComment } from "../../../types";
import { TgChannelPost } from "../../community/TgChannelPost";
import { CommentsTab } from "./CommentsTab";

type Reply = {
  id: string;
  parentId: string | null;
  rootId: string | null;
  nick: string;
  body: string | null;
  deleted: boolean;
  createdAt: number;
  mine: boolean;
  replies?: Reply[];
};

type Page = { items: Reply[]; nextCursor: number | null; total: number };

type Props = {
  mediaType: "movie" | "tv" | null;
  tmdbId: number | null;
  title: string;
  itemGuid?: string;
  bgmComments?: BgmComment[] | null;
  bgmCommentsBusy?: boolean;
  bgmCommentsDone?: boolean;
  bgmCommentsErr?: string;
  bgmCommentsMoreBusy?: boolean;
  onBgmMore?: () => void;
  onBgmRetry?: () => void;
};

const SCORE_HINTS: Record<number, string> = {
  1: "1 星 很差",
  2: "2 星 较差",
  3: "3 星 还行",
  4: "4 星 推荐",
  5: "5 星 力荐",
};

function avatarHue(nick: string): number {
  let h = 0;
  for (let i = 0; i < nick.length; i++) h = (h * 31 + nick.charCodeAt(i)) % 360;
  return h;
}

function fmtTime(ms: number): string {
  const d = new Date(ms);
  const diff = Date.now() - ms;
  if (diff < 60_000) return "刚刚";
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)} 分钟前`;
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)} 小时前`;
  if (diff < 7 * 86_400_000) return `${Math.floor(diff / 86_400_000)} 天前`;
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

function newRequestId(): string {
  const b = new Uint8Array(16);
  crypto.getRandomValues(b);
  b[6] = (b[6] & 0x0f) | 0x40;
  b[8] = (b[8] & 0x3f) | 0x80;
  const h = [...b].map((x) => x.toString(16).padStart(2, "0")).join("");
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

function CommentRow({
  c,
  onReply,
  onDelete,
  busy,
  depth = 0,
}: {
  c: Reply;
  onReply?: (c: Reply) => void;
  onDelete: (c: Reply) => void;
  busy: boolean;
  depth?: number;
}) {
  return (
    <div className={`cmitem${depth > 0 ? " cmreply" : ""}`}>
      <div className="cmava" style={{ background: `hsl(${avatarHue(c.nick)} 42% 42%)` }} aria-hidden>
        <IcoUserL size={16} strokeWidth={2} />
      </div>
      <div className="cmbody">
        <div className="cmhead">
          <span className="cmnick">{c.nick}</span>
          <span className="cmtime">{fmtTime(c.createdAt)}</span>
          {c.mine && <span className="cmmine">我</span>}
        </div>
        <p className="cmtext">
          {c.deleted ? <span className="cmdeleted">该评论已删除</span> : c.body}
        </p>
        {!c.deleted && (
          <div className="cmops">
            {onReply && depth === 0 && (
              <button type="button" onClick={() => onReply(c)} disabled={busy}>
                回复
              </button>
            )}
            {c.mine && (
              <button type="button" onClick={() => onDelete(c)} disabled={busy} className="cmdel">
                <IcoTrashL size={12} strokeWidth={2} />
                删除
              </button>
            )}
          </div>
        )}
        {c.replies && c.replies.length > 0 && (
          <div className="cmreplies">
            {c.replies.map((r) => (
              <CommentRow key={r.id} c={r} onDelete={onDelete} busy={busy} depth={depth + 1} />
            ))}
          </div>
        )}
      </div>
    </div>
  );
}

export function CommunityTab({
  mediaType,
  tmdbId,
  title,
  itemGuid,
  bgmComments,
  bgmCommentsBusy,
  bgmCommentsDone,
  bgmCommentsErr,
  bgmCommentsMoreBusy,
  onBgmMore,
  onBgmRetry,
}: Props) {
  const [cSession, setCSession] = useState<CommunitySession | null>(null);
  const [workAgg, setWorkAgg] = useState<CommunityWorkAgg | null>(null);

  // 我的评分与评价草稿
  const [myScore, setMyScore] = useState<number>(0);
  const [hoverScore, setHoverScore] = useState<number | null>(null);
  const [postTitle, setPostTitle] = useState("");
  const [reviewBody, setReviewBody] = useState("");
  const [pubBusy, setPubBusy] = useState(false);
  const [localBusy, setLocalBusy] = useState(false);
  const [pubNote, setPubNote] = useState("");
  const [pubErr, setPubErr] = useState("");

  // 兼容旧版作品短评列表
  const [page, setPage] = useState<Page>({ items: [], nextCursor: null, total: 0 });
  const [busy, setBusy] = useState(false);
  const [loading, setLoading] = useState(false);
  const [err, setErr] = useState("");
  const [draft, setDraft] = useState("");
  const [replyTo, setReplyTo] = useState<Reply | null>(null);
  const requestIdRef = useRef<string | null>(null);
  const textRef = useRef<HTMLTextAreaElement | null>(null);

  const enabled = !!mediaType && !!tmdbId && tmdbId > 0;

  useEffect(() => {
    let alive = true;
    void fetchSession().then((s) => {
      if (alive) setCSession(s);
    });
    return () => {
      alive = false;
    };
  }, []);

  // 读取本机已存评分（若有）
  useEffect(() => {
    const key = (itemGuid || "").trim();
    if (!key) return;
    let alive = true;
    invoke<{ score?: number; review?: string }>("get_my_rating", { key })
      .then((r) => {
        if (!alive || !r) return;
        if (typeof r.score === "number" && r.score > 0) setMyScore(r.score);
        if (r.review && !reviewBody) setReviewBody(r.review);
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [itemGuid]);

  const loadWorkAgg = useCallback(async () => {
    if (!enabled || !cSession || !mediaType || !tmdbId) return;
    try {
      const agg = await fetchWorkAgg(mediaType, tmdbId);
      setWorkAgg(agg);
    } catch {
      /* 未登录或网络波动时不打断详情页 */
    }
  }, [enabled, cSession, mediaType, tmdbId]);

  const loadLegacyComments = useCallback(
    async (cursor: number) => {
      if (!enabled) return;
      setLoading(true);
      setErr("");
      try {
        const p = await invoke<Page>("community_list", {
          mediaType,
          tmdbId,
          cursor,
          limit: 20,
        });
        setPage((prev) =>
          cursor === 0
            ? p
            : { items: [...prev.items, ...p.items], nextCursor: p.nextCursor, total: p.total },
        );
      } catch (e) {
        setErr(String(e));
      } finally {
        setLoading(false);
      }
    },
    [enabled, mediaType, tmdbId],
  );

  useEffect(() => {
    if (!enabled) return;
    setPage({ items: [], nextCursor: null, total: 0 });
    setWorkAgg(null);
    setPubNote("");
    setPubErr("");
    void loadLegacyComments(0);
    void loadWorkAgg();
  }, [enabled, loadLegacyComments, loadWorkAgg]);

  const saveLocalOnly = async () => {
    const key = (itemGuid || `discover-${tmdbId}`).trim();
    if (!key || localBusy) return;
    setLocalBusy(true);
    setPubErr("");
    setPubNote("");
    try {
      await invoke("set_my_rating", {
        key,
        score: myScore,
        review: reviewBody.trim(),
      });
      setPubNote("已保存到本机观影评价");
    } catch (e) {
      setPubErr(String(e));
    } finally {
      setLocalBusy(false);
    }
  };

  const publishToCommunity = async () => {
    if (!enabled || !mediaType || !tmdbId || pubBusy) return;
    if (!cSession) {
      setPubErr("请先在「发现 -> 社区」登录社区账号后再发布动态");
      return;
    }
    const text =
      reviewBody.trim() ||
      (myScore > 0 ? `给《${title || "这部作品"}》打了 ${myScore} 星` : "");
    if (text.length < 3) {
      setPubErr("请填写至少 3 个字的评价，或先选择星级评分");
      return;
    }

    setPubBusy(true);
    setPubErr("");
    setPubNote("");
    try {
      const key = (itemGuid || `discover-${tmdbId}`).trim();
      if (key && (myScore > 0 || reviewBody.trim())) {
        await invoke("set_my_rating", {
          key,
          score: myScore,
          review: reviewBody.trim(),
        }).catch(() => {});
      }

      const r = await createPost({
        board: "talk",
        mediaType,
        tmdbId,
        workTitle: title,
        score: myScore > 0 ? myScore : null,
        title: postTitle.trim(),
        body: text,
        imageIds: [],
      });
      setPostTitle("");
      setReviewBody("");
      setPubNote("已发布到社区「交流讨论」板块");
      setWorkAgg((prev) =>
        prev
          ? { ...prev, posts: [r.post, ...prev.posts.filter((x) => x.id !== r.post.id)] }
          : { score: null, posts: [r.post], comments: [] },
      );
      void loadWorkAgg();
    } catch (e) {
      setPubErr(String(e));
    } finally {
      setPubBusy(false);
    }
  };

  const handleDeletePost = async (p: CommunityPost) => {
    try {
      await deletePost(p.id);
      setWorkAgg((prev) =>
        prev ? { ...prev, posts: prev.posts.filter((x) => x.id !== p.id) } : prev,
      );
    } catch (e) {
      setPubErr(String(e));
    }
  };

  const submitLegacyReply = async () => {
    const text = draft.trim();
    if (!text || busy || !enabled) return;
    if (text.length < 3) {
      setErr("评论至少 3 个字");
      return;
    }
    setBusy(true);
    setErr("");
    if (!requestIdRef.current) requestIdRef.current = newRequestId();
    try {
      await invoke("community_post", {
        mediaType,
        tmdbId,
        title,
        body: text,
        clientRequestId: requestIdRef.current,
        parentId: replyTo?.id ?? null,
      });
      requestIdRef.current = null;
      setDraft("");
      setReplyTo(null);
      await loadLegacyComments(0);
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  const removeLegacy = async (c: Reply) => {
    setBusy(true);
    setErr("");
    try {
      await invoke("community_delete", { id: c.id });
      await loadLegacyComments(0);
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  if (!enabled) {
    return (
      <div className="dpanel cmpanel">
        <div className="empty">这部作品缺少 TMDB 编号，暂无法关联社区评分与讨论</div>
      </div>
    );
  }

  const shownStar = hoverScore ?? myScore;
  const isAdmin = cSession?.role === "admin" || cSession?.badge === "admin";
  const banned = !!(cSession && "banned" in cSession && (cSession as CommunitySession & { banned?: boolean }).banned);
  const aggScore = workAgg?.score ?? null;
  const maxDist = aggScore
    ? Math.max(1, ...[1, 2, 3, 4, 5].map((k) => Number(aggScore.dist?.[String(k)] ?? 0)))
    : 1;
  const hasBgm = bgmComments !== null && bgmComments !== undefined;

  return (
    <div className="dpanel cmpanel cv2-work-panel">
      {/* ── 顶部：我的评分与评价 + 社区评分概览 ── */}
      <div className="cv2-work-topgrid">
        <section className="cv2-rate-box">
          <div className="cv2-rate-boxhd">
            <h3>评分与评价</h3>
            {cSession ? (
              <span className="cv2-post-time">当前身份：{communityTagOf(cSession)}</span>
            ) : (
              <span className="cv2-post-time">登录社区账号后可一键同步至交流区</span>
            )}
          </div>

          <div className="cv2-composer-ratebar">
            <span className="cv2-rate-label">点亮星级</span>
            <div className="cv2-composer-stars" onMouseLeave={() => setHoverScore(null)}>
              {[1, 2, 3, 4, 5].map((i) => (
                <button
                  key={i}
                  type="button"
                  className={`cv2-star${i <= shownStar ? " on" : ""}`}
                  onMouseEnter={() => setHoverScore(i)}
                  onClick={() => setMyScore(myScore === i ? 0 : i)}
                  title={`${i} 星`}
                >
                  <IcoStar size={18} strokeWidth={2} aria-hidden="true" />
                </button>
              ))}
              <span className="cv2-composer-starh">
                {shownStar > 0 ? SCORE_HINTS[shownStar] : "点击星星打分"}
              </span>
            </div>
          </div>

          <input
            className="cv2-input"
            value={postTitle}
            maxLength={80}
            onChange={(e) => setPostTitle(e.target.value)}
            placeholder="可选短评标题（一句话总结观感）"
          />

          <textarea
            className="cv2-input cv2-ta"
            rows={3}
            value={reviewBody}
            maxLength={5000}
            onChange={(e) => setReviewBody(e.target.value)}
            placeholder="写下你的看剧评价与槽点，一键发布到社区交流板块与大家互动…"
            onKeyDown={(e) => {
              if ((e.ctrlKey || e.metaKey) && e.key === "Enter") {
                e.preventDefault();
                void publishToCommunity();
              }
            }}
          />

          <div className="cv2-rate-actions">
            <button
              type="button"
              className="cv2-btn-ghost"
              disabled={localBusy || (myScore === 0 && !reviewBody.trim())}
              onClick={() => void saveLocalOnly()}
            >
              {localBusy ? "保存中…" : "仅存本机"}
            </button>
            <button
              type="button"
              className="pl-solid pl-h-sm"
              disabled={pubBusy || banned}
              onClick={() => void publishToCommunity()}
            >
              <IcoSendL size={13} strokeWidth={2} />
              {pubBusy ? "发布中…" : "一键发布到社区"}
            </button>
          </div>

          {pubNote && (
            <div className="cv2-pub-ok">
              <IcoCheck size={13} /> {pubNote}
            </div>
          )}
          {pubErr && <div className="set-warn cv2-warn">{pubErr}</div>}
        </section>

        <section className="cv2-agg-box">
          <h4>社区评分聚合</h4>
          {aggScore && aggScore.count > 0 ? (
            <div className="cv2-agg-body">
              <div className="cv2-agg-big">
                <b>{aggScore.avg.toFixed(1)}</b>
                <span>{aggScore.count} 人评价</span>
              </div>
              <div className="dhub-bars">
                {[5, 4, 3, 2, 1].map((star) => {
                  const n = Number(aggScore.dist?.[String(star)] ?? 0);
                  const pct = Math.round((n / maxDist) * 100);
                  return (
                    <div key={star} className="dhub-bar-row">
                      <span className="dhub-bar-star">{star}★</span>
                      <div className="dhub-bar-track">
                        <span style={{ width: n > 0 ? `${Math.max(8, pct)}%` : "0%", opacity: n > 0 ? 1 : 0 }} />
                      </div>
                      <b className="dhub-bar-cnt">{n}</b>
                    </div>
                  );
                })}
              </div>
            </div>
          ) : (
            <div className="cv2-agg-empty">
              {cSession
                ? "暂未产生社区星级统计，发布第一条带分评价即可点亮"
                : "登录社区账号后可查看并参与本站评分统计"}
            </div>
          )}
        </section>
      </div>

      {/* ── 中部：本作品社区交流动态（可直接回帖互动） ── */}
      {cSession && (workAgg?.posts?.length ?? 0) > 0 && (
        <section className="cmsec">
          <h3 className="cmsec-t">
            社区影评动态
            <span className="cmsec-hint">点击「回帖交流」可直接与作者互动</span>
          </h3>
          <div className="tg-channel-canvas compact">
            <div className="tg-channel-stream">
              {(workAgg?.posts ?? []).map((p) => (
                <TgChannelPost
                  key={p.id}
                  post={p}
                  canWrite={!banned}
                  canReport={!p.mine}
                  isAdmin={!!isAdmin}
                  onDelete={p.mine ? (x) => void handleDeletePost(x) : undefined}
                  onChanged={() => void loadWorkAgg()}
                />
              ))}
            </div>
          </div>
        </section>
      )}

      {/* ── 本站快捷留言区（兼容既有评论流） ── */}
      <section className="cmsec">
        <h3 className="cmsec-t">
          快捷短评
          <span className="cmsec-hint">针对本片的即时讨论</span>
        </h3>

        {page.total > 0 && (
          <div className="cmcount">
            <IcoMsgL size={13} strokeWidth={2} />
            {page.total} 条短评
          </div>
        )}

        {page.items.length > 0 && (
          <div className="cmlist">
            {page.items.map((c) => (
              <CommentRow
                key={c.id}
                c={c}
                onReply={(target) => {
                  setReplyTo(target);
                  textRef.current?.focus();
                }}
                onDelete={removeLegacy}
                busy={busy}
              />
            ))}
          </div>
        )}
        {loading && page.items.length === 0 && <div className="empty">加载中…</div>}
        {!loading && !err && page.items.length === 0 && (
          <div className="empty">还没有短评，来留下第一句观感吧</div>
        )}

        {page.nextCursor !== null && (
          <button
            type="button"
            className="cmmore"
            disabled={loading}
            onClick={() => void loadLegacyComments(page.nextCursor ?? 0)}
          >
            {loading ? "加载中…" : "加载更多"}
          </button>
        )}

        <div className="cmcompose">
          {replyTo && (
            <div className="cmreplyto">
              回复 <b>{replyTo.nick}</b>
              <button type="button" onClick={() => setReplyTo(null)}>
                取消
              </button>
            </div>
          )}
          <textarea
            ref={textRef}
            className="cminput"
            value={draft}
            placeholder="发一条简短留言…（3–2000 字，Ctrl+Enter 发送）"
            maxLength={2000}
            rows={2}
            onChange={(e) => setDraft(e.target.value)}
            onKeyDown={(e) => {
              if ((e.ctrlKey || e.metaKey) && e.key === "Enter") {
                e.preventDefault();
                void submitLegacyReply();
              }
            }}
          />
          <div className="cmcomposerow">
            <span className="cmcounter">{draft.trim().length} / 2000</span>
            <button
              type="button"
              className="pl-solid pl-h-sm"
              disabled={busy || draft.trim().length < 3}
              onClick={() => void submitLegacyReply()}
            >
              <IcoSendL size={13} strokeWidth={2} />
              {busy ? "发送中…" : "发送短评"}
            </button>
          </div>
        </div>
        {err && <div className="set-warn cmwarn">{err}</div>}
      </section>

      {/* ── Bangumi 吐槽（只读） ── */}
      {hasBgm && (
        <section className="cmsec">
          <h3 className="cmsec-t">
            Bangumi 吐槽
            <span className="cmsec-hint">来自 Bangumi，只读</span>
          </h3>
          <CommentsTab
            comments={bgmComments ?? []}
            commentsBusy={!!bgmCommentsBusy}
            commentsDone={!!bgmCommentsDone}
            commentsErr={bgmCommentsErr ?? ""}
            commentsMoreBusy={!!bgmCommentsMoreBusy}
            retryComments={onBgmRetry ?? (() => {})}
          />
          {!bgmCommentsDone && !bgmCommentsBusy && (bgmComments?.length ?? 0) > 0 && onBgmMore && (
            <button type="button" className="cmmore" onClick={onBgmMore}>
              加载更多吐槽
            </button>
          )}
        </section>
      )}
    </div>
  );
}
