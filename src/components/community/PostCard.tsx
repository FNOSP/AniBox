/* 社区动态卡片（无图片纯净版，支持交流讨论与反馈建议双形态）：
   · talk 动态：作者头像昵称 + 作品小海报锚点横卡 + 星级评价 + 标题正文 + 就地展开楼中楼回帖交流
   · feedback 建议：分类胶囊 + 实时计划状态徽标 + 官方进度答复 + 管理员内嵌实时状态/计划版订选控制台 + 跟帖交流 */
import { useState } from "react";
import {
  Check as IcoCheck,
  Film as IcoFilm,
  Flag as IcoFlag,
  MessageSquare as IcoMsg,
  Pin as IcoPin,
  ShieldCheck as IcoShield,
  Star as IcoStar,
  Trash2 as IcoTrash,
} from "@/components/icons";
import {
  PLAN_STATUS_META,
  adminDeletePost,
  adminRetractPost,
  adminSetPostPlan,
  adminUnretractPost,
  communityTagOf,
  type CommunityPost,
  type PlanStatus,
  type PostPlanMeta,
  type PostReactionItem,
  type TmdbMiniMeta,
} from "../../lib/community";
import { tmdbImg } from "../../lib/images";
import type { TmdbDiscoverItem } from "../../types";
import { CommunityAvatar } from "./CommunityAvatar";
import { PostReplyThread, avatarColor } from "./PostReplyThread";
import { ReactionBar } from "./ReactionBar";
import { ReportDialog } from "./ReportDialog";
import { RichEmojiText } from "./RichEmojiText";
import { UserProfilePopover, type UserCardSeed } from "./UserProfilePopover";
import "../../styles/56-community.css";

function fmtTime(ms: number): string {
  const diff = Date.now() - ms;
  if (diff < 60_000) return "刚刚";
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)} 分钟前`;
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)} 小时前`;
  if (diff < 30 * 86_400_000) return `${Math.floor(diff / 86_400_000)} 天前`;
  const d = new Date(ms);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

/** 拆解反馈标题里的 `[分类] 标题` 前缀 */
export function splitFeedbackTitle(raw: string): { category: string; cleanTitle: string } {
  const m = /^\[([^\]]{1,12})\]\s*(.*)$/.exec((raw || "").trim());
  if (m) {
    return { category: m[1], cleanTitle: m[2] || raw };
  }
  return { category: "反馈建议", cleanTitle: raw };
}

const SCORE_TEXT: Record<number, string> = {
  1: "很差",
  2: "较差",
  3: "还行",
  4: "推荐",
  5: "力荐",
};

export function PostCard({
  post,
  workMeta,
  plan,
  reactions,
  defaultExpandReplies = false,
  canWrite = true,
  onDelete,
  canReport = false,
  isAdmin = false,
  onChanged,
  onPlanChanged,
  onReactionsChange,
  onOpenWork,
  onRequireAuth,
}: {
  post: CommunityPost;
  workMeta?: TmdbMiniMeta | null;
  plan?: PostPlanMeta;
  reactions?: PostReactionItem[];
  defaultExpandReplies?: boolean;
  canWrite?: boolean;
  onDelete?: (p: CommunityPost) => void;
  canReport?: boolean;
  isAdmin?: boolean;
  onChanged?: (p: CommunityPost) => void;
  onPlanChanged?: (postId: string, next: PostPlanMeta) => void;
  onReactionsChange?: (postId: string, next: PostReactionItem[]) => void;
  onOpenWork?: (it: TmdbDiscoverItem, mediaType: "tv" | "movie") => void;
  onRequireAuth?: () => void;
}) {
  const [repliesOpen, setRepliesOpen] = useState(defaultExpandReplies);
  const [replyCount, setReplyCount] = useState<number | null>(null);
  const [reporting, setReporting] = useState(false);
  const [busyAdmin, setBusyAdmin] = useState(false);
  const [adminErr, setAdminErr] = useState("");
  const [profilePop, setProfilePop] = useState<{ seed: UserCardSeed; rect: DOMRect } | null>(null);

  const openAuthorCard = (el: HTMLElement) => {
    if (!post.accountId) return;
    setProfilePop({
      seed: {
        accountId: post.accountId,
        nick: post.nick,
        nickSuffix: post.nickSuffix,
        badge: post.badge,
        avatarKey: post.avatarKey,
        mine: post.mine,
      },
      rect: el.getBoundingClientRect(),
    });
  };

  // 管理员反馈计划控制台草稿
  const curPlan: PostPlanMeta = plan ?? {
    status: "open",
    pinned: false,
    note: "",
    updatedAt: 0,
  };
  const [noteDraft, setNoteDraft] = useState(curPlan.note);
  const [planBusy, setPlanBusy] = useState(false);
  const [noteSaved, setNoteSaved] = useState(false);

  const adminAct = async (fn: () => Promise<CommunityPost>) => {
    if (!isAdmin || busyAdmin) return;
    setBusyAdmin(true);
    setAdminErr("");
    try {
      const updated = await fn();
      onChanged?.(updated);
    } catch (e) {
      setAdminErr(String(e));
    } finally {
      setBusyAdmin(false);
    }
  };

  const actRetract = () =>
    adminAct(async () => {
      if (post.retracted) {
        await adminUnretractPost(post.id);
        return { ...post, retracted: false, body: post.body ?? "（内容已恢复）" };
      }
      await adminRetractPost(post.id, "违规内容");
      return { ...post, retracted: true, body: null };
    });

  const actDelete = () =>
    adminAct(async () => {
      await adminDeletePost(post.id, "违规内容");
      return { ...post, deleted: true, body: null };
    });

  const applyPlanPatch = async (nextStatus: PlanStatus, nextPinned: boolean, nextNote: string) => {
    if (!isAdmin || planBusy) return;
    setPlanBusy(true);
    setAdminErr("");
    try {
      const saved = await adminSetPostPlan({
        postId: post.id,
        status: nextStatus,
        pinned: nextPinned,
        note: nextNote,
      });
      onPlanChanged?.(post.id, saved);
      setNoteSaved(true);
      window.setTimeout(() => setNoteSaved(false), 1800);
    } catch (e) {
      setAdminErr(String(e));
    } finally {
      setPlanBusy(false);
    }
  };

  const isFeedback = post.board === "feedback";
  const fbParsed = isFeedback ? splitFeedbackTitle(post.title) : null;
  const statusInfo = PLAN_STATUS_META.find((s) => s.key === curPlan.status) ?? PLAN_STATUS_META[0];
  const posterSrc = workMeta?.poster ? tmdbImg(workMeta.poster, "w185") : "";
  const authorTag = communityTagOf({
    nick: post.nick,
    nickSuffix: post.nickSuffix,
    badge: post.badge,
  });

  return (
    <article className={`cv2-feed-card${post.deleted ? " deleted" : ""}${curPlan.pinned && isFeedback ? " is-pinned" : ""}`}>
      {/* 作者与状态顶栏 */}
      <div className="cv2-fcard-hd">
        {post.accountId ? (
          <button
            type="button"
            className="cv2-ava-trigger"
            onClick={(e) => {
              e.stopPropagation();
              openAuthorCard(e.currentTarget);
            }}
            title={`查看 ${authorTag} 的资料`}
            aria-label={`查看 ${authorTag} 的资料`}
          >
            <CommunityAvatar
              nick={post.nick}
              badge={post.badge}
              avatarKey={post.avatarKey}
              className="cv2-fava"
              style={{ background: avatarColor(post.nick || "U") }}
            />
          </button>
        ) : (
          <CommunityAvatar
            nick={post.nick}
            badge={post.badge}
            avatarKey={post.avatarKey}
            className="cv2-fava"
            style={{ background: avatarColor(post.nick || "U") }}
          />
        )}
        <div className="cv2-fauthor">
          <div className="cv2-fauthor-row">
            {post.accountId ? (
              <button
                type="button"
                className="cv2-post-nick cv2-nick-trigger"
                onClick={(e) => {
                  e.stopPropagation();
                  openAuthorCard(e.currentTarget);
                }}
                title={`查看 ${authorTag} 的资料`}
              >
                {authorTag}
              </button>
            ) : (
              <span className="cv2-post-nick">{authorTag}</span>
            )}
            {post.badge === "admin" && (
              <span className="cv2-badge-admin">
                <IcoShield size={11} /> 认证
              </span>
            )}
            {post.mine && <span className="cv2-post-flag me">我</span>}
            {post.deleted && <span className="cv2-post-flag">已删除</span>}
            {post.retracted && !post.deleted && <span className="cv2-post-flag">已撤回</span>}
          </div>
          <span className="cv2-post-time">{fmtTime(post.createdAt)}</span>
        </div>

        <div className="cv2-fcard-badges">
          {isFeedback && (
            <>
              {curPlan.pinned && (
                <span className="cv2-plan-pinbadge" title="已订选至官方计划版">
                  <IcoPin size={11} /> 计划版
                </span>
              )}
              <span className={`cv2-plan-st st-${curPlan.status}`}>{statusInfo.label}</span>
            </>
          )}
          {!isFeedback && post.score && post.score > 0 ? (
            <span className="cv2-score-pill" title={`评分：${post.score} / 5 星`}>
              <span className="cv2-score-stars" aria-hidden="true">
                {[1, 2, 3, 4, 5].map((i) => (
                  <IcoStar
                    key={i}
                    size={12}
                    className={i <= post.score! ? "is-filled" : "is-empty"}
                  />
                ))}
              </span>
              <b>{SCORE_TEXT[post.score] || `${post.score}星`}</b>
            </span>
          ) : null}
        </div>
      </div>

      {/* 交流讨论：内嵌影视作品锚点小卡（支持点击直达详情页） */}
      {!isFeedback &&
        post.workTitle &&
        (onOpenWork && (post.mediaType === "movie" || post.mediaType === "tv") && post.tmdbId > 0 ? (
          <button
            type="button"
            className="cv2-work-anchor clickable"
            onClick={() =>
              onOpenWork(
                {
                  tmdbId: post.tmdbId,
                  title: workMeta?.title || post.workTitle,
                  originalTitle: workMeta?.originalTitle || "",
                  year: workMeta?.year || "",
                  date: workMeta?.year ? `${workMeta.year}-01-01` : "",
                  state: "unknown",
                  rating: workMeta?.rating ?? 0,
                  votes: 0,
                  popularity: 0,
                  poster: workMeta?.poster || "",
                  backdropPath: workMeta?.backdropPath || "",
                  overview: "",
                  genres: [],
                },
                post.mediaType === "movie" ? "movie" : "tv",
              )
            }
            title={`查看《${workMeta?.title || post.workTitle}》详情`}
          >
            <div className="cv2-work-thumb">
              {posterSrc ? (
                <img src={posterSrc} alt="" loading="lazy" draggable={false} />
              ) : (
                <IcoFilm size={16} />
              )}
            </div>
            <div className="cv2-work-meta">
              <div className="cv2-work-trow">
                <span className="cv2-work-chip">{post.mediaType === "movie" ? "电影" : "剧集"}</span>
                <b className="cv2-work-name">{workMeta?.title || post.workTitle}</b>
                {workMeta?.year && <span className="cv2-sr-year">{workMeta.year}</span>}
              </div>
              {workMeta?.originalTitle && workMeta.originalTitle !== (workMeta.title || post.workTitle) && (
                <div className="cv2-work-orig">{workMeta.originalTitle}</div>
              )}
            </div>
          </button>
        ) : (
          <div className="cv2-work-anchor">
            <div className="cv2-work-thumb">
              {posterSrc ? (
                <img src={posterSrc} alt="" loading="lazy" draggable={false} />
              ) : (
                <IcoFilm size={16} />
              )}
            </div>
            <div className="cv2-work-meta">
              <div className="cv2-work-trow">
                <span className="cv2-work-chip">{post.mediaType === "movie" ? "电影" : "剧集"}</span>
                <b className="cv2-work-name">{workMeta?.title || post.workTitle}</b>
                {workMeta?.year && <span className="cv2-sr-year">{workMeta.year}</span>}
              </div>
              {workMeta?.originalTitle && workMeta.originalTitle !== (workMeta.title || post.workTitle) && (
                <div className="cv2-work-orig">{workMeta.originalTitle}</div>
              )}
            </div>
          </div>
        ))}

      {/* 标题与正文 */}
      {isFeedback && fbParsed ? (
        <div className="cv2-fb-head">
          <span className="cv2-work-chip cv2-work-chip-fb">{fbParsed.category}</span>
          {fbParsed.cleanTitle && <h4 className="cv2-post-title">{fbParsed.cleanTitle}</h4>}
        </div>
      ) : (
        post.title && <h4 className="cv2-post-title">{post.title}</h4>
      )}

      {post.body && (
        <p className="cv2-post-body">
          <RichEmojiText text={post.body} />
        </p>
      )}

      {/* 反馈建议：官方采纳/进度备注展示条 */}
      {isFeedback && curPlan.note && (
        <div className="cv2-official-note">
          <span className="cv2-official-tag">
            <IcoShield size={12} /> 官方进展
          </span>
          <span>{curPlan.note}</span>
        </div>
      )}

      {/* 反馈建议：管理员专属内嵌实时状态与计划版订选控制台 */}
      {isFeedback && isAdmin && !post.deleted && (
        <div className="cv2-admin-planbar" onClick={(e) => e.stopPropagation()}>
          <div className="cv2-admin-plan-top">
            <span className="cv2-admin-plan-lbl">状态实时设定</span>
            <div className="cv2-admin-st-pills">
              {PLAN_STATUS_META.map((st) => (
                <button
                  key={st.key}
                  type="button"
                  disabled={planBusy}
                  className={`cv2-st-btn st-${st.key}${curPlan.status === st.key ? " on" : ""}`}
                  onClick={() => {
                    // 采纳或开发中默认顺手订选进计划版（若原本未订选且从 open 切入）
                    const autoPin =
                      curPlan.status === "open" && (st.key === "planned" || st.key === "in_progress")
                        ? true
                        : curPlan.pinned;
                    void applyPlanPatch(st.key, autoPin, noteDraft);
                  }}
                >
                  {st.label}
                </button>
              ))}
            </div>
            <button
              type="button"
              disabled={planBusy}
              className={`cv2-pin-toggle${curPlan.pinned ? " on" : ""}`}
              onClick={() => void applyPlanPatch(curPlan.status, !curPlan.pinned, noteDraft)}
              title="订选后将置顶展示在上方「官方计划版」看板中"
            >
              <IcoPin size={12} />
              {curPlan.pinned ? "已订选计划版" : "订选到计划版"}
            </button>
          </div>
          <div className="cv2-admin-note-row">
            <input
              className="cv2-input cv2-admin-note-in"
              value={noteDraft}
              maxLength={200}
              onChange={(e) => setNoteDraft(e.target.value)}
              placeholder="填写官方进度说明或目标版本（如：已排入 v4.6 开发计划）…"
              onKeyDown={(e) => {
                if (e.key === "Enter") {
                  e.preventDefault();
                  void applyPlanPatch(curPlan.status, curPlan.pinned, noteDraft);
                }
              }}
            />
            <button
              type="button"
              className="dhub-btn-ghost"
              disabled={planBusy}
              onClick={() => void applyPlanPatch(curPlan.status, curPlan.pinned, noteDraft)}
            >
              {noteSaved ? (
                <>
                  <IcoCheck size={12} /> 已更新
                </>
              ) : (
                "保存说明"
              )}
            </button>
          </div>
        </div>
      )}

      {/* 底部动作栏（展开回帖讨论 / 快捷表情回应 / 举报 / 删帖 / 管理） */}
      {!post.deleted && (
        <div className="cv2-fcard-ft" onClick={(e) => e.stopPropagation()}>
          <button
            type="button"
            className={`cv2-reply-toggle${repliesOpen ? " on" : ""}`}
            onClick={() => setRepliesOpen((v) => !v)}
          >
            <IcoMsg size={13} />
            <span>
              {repliesOpen
                ? "收起讨论"
                : replyCount !== null && replyCount > 0
                  ? `参与讨论 (${replyCount})`
                  : "回帖交流"}
            </span>
          </button>

          {!post.retracted && (
            <ReactionBar
              postId={post.id}
              reactions={reactions ?? []}
              canWrite={canWrite}
              onChange={(next) => onReactionsChange?.(post.id, next)}
              onRequireAuth={onRequireAuth}
            />
          )}

          <div className="cv2-fcard-ops">
            {canReport && !post.retracted && !post.mine && (
              <button
                type="button"
                className="cv2-op-btn"
                onClick={() => setReporting(true)}
                title="举报内容"
              >
                <IcoFlag size={12} /> 举报
              </button>
            )}
            {isAdmin && (
              <>
                <button
                  type="button"
                  className="cv2-op-btn"
                  disabled={busyAdmin}
                  onClick={() => void actRetract()}
                >
                  {post.retracted ? "恢复显示" : "撤回"}
                </button>
                <button
                  type="button"
                  className="cv2-op-btn danger"
                  disabled={busyAdmin}
                  onClick={() => void actDelete()}
                >
                  删除
                </button>
              </>
            )}
            {post.mine && onDelete && (
              <button
                type="button"
                className="cv2-op-btn danger"
                onClick={() => onDelete(post)}
                title="删除这条动态"
              >
                <IcoTrash size={12} /> 删除
              </button>
            )}
          </div>
        </div>
      )}

      {adminErr && <div className="set-warn cv2-warn">{adminErr}</div>}

      {/* 内联展开楼中楼回帖区 */}
      {repliesOpen && !post.deleted && (
        <PostReplyThread
          postId={post.id}
          isAdmin={isAdmin}
          canWrite={canWrite}
          onCountChange={setReplyCount}
          onRequireAuth={onRequireAuth}
        />
      )}

      {reporting && (
        <ReportDialog kind="post" refId={post.id} onClose={() => setReporting(false)} />
      )}
      {profilePop && (
        <UserProfilePopover
          seed={profilePop.seed}
          anchorRect={profilePop.rect}
          onClose={() => setProfilePop(null)}
        />
      )}
    </article>
  );
}
