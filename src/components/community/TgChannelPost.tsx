/* Telegram 频道消息气泡卡片（复刻 Telegram Web A 频道消息样式）：
   · 左侧贴底圆形头像 + 15px 圆角气泡 + 原版 9×20 SVG 左下角小尾巴
   · 顶栏：彩色作者昵称 / 认证标 / 右侧星级评分
   · 内嵌作品预览：复刻 Telegram WebPage Preview（左 3px 强调色竖条 + 淡色底 + 右侧缩略图）
   · 底栏：Telegram 胶囊 Reactions + 右下角 HH:mm 时间 + 全宽 CommentButton 评论分隔条
   · 外侧悬浮圆钮：举报 / 撤回 / 删除，点击评论条就地展开楼中楼讨论串 */
import { useState } from "react";
import {
  ChevronRight as IcoChevronRight,
  EyeOff as IcoRetract,
  Film as IcoFilm,
  Flag as IcoFlag,
  MessageCircle as IcoComment,
  RotateCcw as IcoRestore,
  ShieldCheck as IcoShield,
  Star as IcoStar,
  Trash2 as IcoTrash,
} from "@/components/icons";
import {
  adminDeletePost,
  adminRetractPost,
  adminUnretractPost,
  communityTagOf,
  type CommunityPost,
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
import { formatTgFullDateTime, formatTgTime } from "./tgDateGroup";

const SCORE_TEXT: Record<number, string> = {
  1: "很差",
  2: "较差",
  3: "还行",
  4: "推荐",
  5: "力荐",
};

/** Telegram 频道气泡小尾巴（telegram-tt MessageAppendix 原版路径：他人左下 / 本人右下） */
function TgBubbleAppendix({ isOwn }: { isOwn: boolean }) {
  const d = isOwn
    ? "M6 17H0V0c.193 2.84.876 5.767 2.05 8.782.904 2.325 2.446 4.485 4.625 6.48A1 1 0 016 17z"
    : "M3 17h6V0c-.193 2.84-.876 5.767-2.05 8.782-.904 2.325-2.446 4.485-4.625 6.48A1 1 0 003 17z";
  return (
    <svg
      className={`tg-appendix${isOwn ? " own" : ""}`}
      width="9"
      height="20"
      viewBox="0 0 9 20"
      aria-hidden="true"
    >
      <path className="tg-appendix-fill" d={d} />
    </svg>
  );
}

export function TgChannelPost({
  post,
  workMeta,
  reactions,
  defaultExpandReplies = false,
  canWrite = true,
  onDelete,
  canReport = false,
  isAdmin = false,
  onChanged,
  onReactionsChange,
  onOpenWork,
  onRequireAuth,
}: {
  post: CommunityPost;
  workMeta?: TmdbMiniMeta | null;
  reactions?: PostReactionItem[];
  defaultExpandReplies?: boolean;
  canWrite?: boolean;
  onDelete?: (p: CommunityPost) => void;
  canReport?: boolean;
  isAdmin?: boolean;
  onChanged?: (p: CommunityPost) => void;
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

  const senderBg = avatarColor(post.nick || "U");
  const posterSrc = workMeta?.poster ? tmdbImg(workMeta.poster, "w185") : "";
  const authorTag = communityTagOf({
    nick: post.nick,
    nickSuffix: post.nickSuffix,
    badge: post.badge,
  });

  const canOpenWork = Boolean(
    onOpenWork && (post.mediaType === "movie" || post.mediaType === "tv") && post.tmdbId > 0 && post.workTitle,
  );

  const handleOpenWork = () => {
    if (!canOpenWork || !onOpenWork) return;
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
    );
  };

  const showAdminDelete = isAdmin && !(post.mine && onDelete);
  const showSideOps =
    !post.deleted &&
    ((canReport && !post.retracted && !post.mine) || isAdmin || (post.mine && Boolean(onDelete)));

  const commentLabel = repliesOpen
    ? "收起评论"
    : replyCount !== null && replyCount > 0
      ? `${replyCount} 条评论`
      : canWrite
        ? "发表评论"
        : "查看评论";

  return (
    <article
      className={`tg-msg${post.mine ? " own" : ""}${post.deleted ? " deleted" : ""}`}
      data-tg-post-id={post.id}
    >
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
            className="tg-msg-ava"
            style={{ background: senderBg }}
          />
        </button>
      ) : (
        <CommunityAvatar
          nick={post.nick}
          badge={post.badge}
          avatarKey={post.avatarKey}
          className="tg-msg-ava"
          style={{ background: senderBg }}
        />
      )}

      <div className="tg-msg-col">
        <div className="tg-msg-row">
          <div className={`tg-bubble${post.deleted ? " no-comments" : ""}`}>
            <TgBubbleAppendix isOwn={Boolean(post.mine)} />

            {/* 发送者名 + 认证徽章 + 星级评分 */}
            <div className="tg-bubble-hd">
              <div className="tg-sender-wrap">
                {post.accountId ? (
                  <button
                    type="button"
                    className="tg-sender-name cv2-nick-trigger"
                    style={{ color: senderBg }}
                    onClick={(e) => {
                      e.stopPropagation();
                      openAuthorCard(e.currentTarget);
                    }}
                    title={`查看 ${authorTag} 的资料`}
                  >
                    {authorTag}
                  </button>
                ) : (
                  <span className="tg-sender-name" style={{ color: senderBg }}>
                    {authorTag}
                  </span>
                )}
                {post.badge === "admin" && (
                  <span className="tg-badge-admin">
                    <IcoShield size={11} /> 认证
                  </span>
                )}
                {post.mine && <span className="tg-flag me">我</span>}
                {post.deleted && <span className="tg-flag">已删除</span>}
                {post.retracted && !post.deleted && <span className="tg-flag">已撤回</span>}
              </div>

              {post.score && post.score > 0 ? (
                <span className="tg-score-tag" title={`评分：${post.score} / 5 星`}>
                  <span className="tg-score-stars" aria-hidden="true">
                    {[1, 2, 3, 4, 5].map((i) => (
                      <IcoStar
                        key={i}
                        size={11}
                        className={i <= post.score! ? "is-filled" : "is-empty"}
                      />
                    ))}
                  </span>
                  <span>{SCORE_TEXT[post.score] || `${post.score}星`}</span>
                </span>
              ) : null}
            </div>

            {/* 内嵌影视作品预览（Telegram WebPage Preview 样式；可点击直达作品详情页） */}
            {post.workTitle &&
              (canOpenWork ? (
                <button
                  type="button"
                  className="tg-webpage clickable"
                  onClick={handleOpenWork}
                  title={`查看《${workMeta?.title || post.workTitle}》详情`}
                >
                  <div className="tg-webpage-text">
                    <span className="tg-webpage-site">
                      <span>
                        {post.mediaType === "movie" ? "电影" : "剧集"}
                        {workMeta?.year ? ` ${workMeta.year}` : ""}
                      </span>
                      <span className="tg-webpage-linkhint">
                        查看详情 <IcoChevronRight size={12} />
                      </span>
                    </span>
                    <span className="tg-webpage-title">{workMeta?.title || post.workTitle}</span>
                    {workMeta?.originalTitle &&
                      workMeta.originalTitle !== (workMeta.title || post.workTitle) && (
                        <span className="tg-webpage-desc">{workMeta.originalTitle}</span>
                      )}
                  </div>
                  <div className="tg-webpage-thumb">
                    {posterSrc ? (
                      <img src={posterSrc} alt="" loading="lazy" draggable={false} />
                    ) : (
                      <IcoFilm size={16} />
                    )}
                  </div>
                </button>
              ) : (
                <div className="tg-webpage">
                  <div className="tg-webpage-text">
                    <span className="tg-webpage-site">
                      {post.mediaType === "movie" ? "电影" : "剧集"}
                      {workMeta?.year ? ` ${workMeta.year}` : ""}
                    </span>
                    <span className="tg-webpage-title">{workMeta?.title || post.workTitle}</span>
                    {workMeta?.originalTitle &&
                      workMeta.originalTitle !== (workMeta.title || post.workTitle) && (
                        <span className="tg-webpage-desc">{workMeta.originalTitle}</span>
                      )}
                  </div>
                  <div className="tg-webpage-thumb">
                    {posterSrc ? (
                      <img src={posterSrc} alt="" loading="lazy" draggable={false} />
                    ) : (
                      <IcoFilm size={16} />
                    )}
                  </div>
                </div>
              ))}

            {/* 标题与正文 */}
            {post.title && <h4 className="tg-post-title">{post.title}</h4>}
            {post.body ? (
              <p className="tg-post-body">
                <RichEmojiText text={post.body} />
              </p>
            ) : post.retracted && !post.deleted ? (
              <p className="tg-post-retracted">正文已被管理员撤回（可点击气泡旁「恢复显示」还原）</p>
            ) : null}

            {/* Reactions + 右下角时间 Meta */}
            <div className="tg-footer-meta">
              {!post.deleted && !post.retracted && (
                <ReactionBar
                  postId={post.id}
                  reactions={reactions ?? []}
                  canWrite={canWrite}
                  onChange={(next) => onReactionsChange?.(post.id, next)}
                  onRequireAuth={onRequireAuth}
                />
              )}
              <span
                className="tg-meta-right"
                title={formatTgFullDateTime(post.createdAt)}
              >
                <span className="tg-meta-time">{formatTgTime(post.createdAt)}</span>
              </span>
            </div>

            {/* Telegram 频道底部全宽 CommentButton 评论栏 */}
            {!post.deleted && (
              <button
                type="button"
                className={`tg-comment-btn${repliesOpen ? " open" : ""}`}
                onClick={() => setRepliesOpen((v) => !v)}
                aria-expanded={repliesOpen}
              >
                <span className="tg-comment-btn-ico" aria-hidden="true">
                  <IcoComment size={16} strokeWidth={2} />
                </span>
                <span className="tg-comment-btn-label">{commentLabel}</span>
                <span className="tg-comment-btn-chevron" aria-hidden="true">
                  <IcoChevronRight size={16} strokeWidth={2} />
                </span>
              </button>
            )}
          </div>

          {/* 气泡外侧悬浮圆钮（举报 / 撤回 / 删除） */}
          {showSideOps && (
            <div className="tg-side-ops" onClick={(e) => e.stopPropagation()}>
              {canReport && !post.retracted && !post.mine && (
                <button
                  type="button"
                  className="tg-side-btn"
                  onClick={() => setReporting(true)}
                  title="举报内容"
                  aria-label="举报内容"
                >
                  <IcoFlag size={13} />
                </button>
              )}
              {isAdmin && (
                <>
                  <button
                    type="button"
                    className="tg-side-btn"
                    disabled={busyAdmin}
                    onClick={() => void actRetract()}
                    title={post.retracted ? "恢复显示" : "撤回"}
                    aria-label={post.retracted ? "恢复显示" : "撤回"}
                  >
                    {post.retracted ? <IcoRestore size={13} /> : <IcoRetract size={13} />}
                  </button>
                  {showAdminDelete && (
                    <button
                      type="button"
                      className="tg-side-btn danger"
                      disabled={busyAdmin}
                      onClick={() => void actDelete()}
                      title="管理员删除"
                      aria-label="管理员删除"
                    >
                      <IcoTrash size={13} />
                    </button>
                  )}
                </>
              )}
              {post.mine && onDelete && (
                <button
                  type="button"
                  className="tg-side-btn danger"
                  onClick={() => onDelete(post)}
                  title="删除这条动态"
                  aria-label="删除这条动态"
                >
                  <IcoTrash size={13} />
                </button>
              )}
            </div>
          )}
        </div>

        {adminErr && <div className="set-warn cv2-warn">{adminErr}</div>}

        {/* 点击底部评论栏后展开的讨论串 */}
        {repliesOpen && !post.deleted && (
          <div className="tg-thread-wrap">
            <PostReplyThread
              postId={post.id}
              isAdmin={isAdmin}
              canWrite={canWrite}
              onCountChange={setReplyCount}
              onRequireAuth={onRequireAuth}
            />
          </div>
        )}
      </div>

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
