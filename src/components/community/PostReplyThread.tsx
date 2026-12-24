/* 动态与反馈建议共用的内联楼中楼回帖交流区：
   · 直接在动态卡片下方展开，无需跳走页面即可回帖或 @回复他人
   · 支持二级回复、本人删除、用户举报与管理员撤回 */
import { useCallback, useEffect, useState } from "react";
import { CornerDownRight as IcoReply, Flag as IcoFlag, Lock as IcoLock, Send as IcoSend, Trash2 as IcoTrash, X as IcoX } from "@/components/icons";
import {
  adminRetractComment,
  communityTagOf,
  deletePostReply,
  fetchPostReplies,
  sendPostReply,
  type PostReplyNode,
} from "../../lib/community";
import { CommunityAvatar } from "./CommunityAvatar";
import { ReportDialog } from "./ReportDialog";
import { RichEmojiText } from "./RichEmojiText";
import { UserProfilePopover, type UserCardSeed } from "./UserProfilePopover";

function fmtRelTime(ms: number): string {
  const diff = Date.now() - ms;
  if (diff < 60_000) return "刚刚";
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)} 分钟前`;
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)} 小时前`;
  if (diff < 30 * 86_400_000) return `${Math.floor(diff / 86_400_000)} 天前`;
  const d = new Date(ms);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

export function avatarColor(seed: string): string {
  let h = 0;
  for (let i = 0; i < seed.length; i++) h = (h * 31 + seed.charCodeAt(i)) % 360;
  return `hsl(${h} 48% 46%)`;
}

export function PostReplyThread({
  postId,
  isAdmin = false,
  canWrite = true,
  onCountChange,
  onRequireAuth,
}: {
  postId: string;
  isAdmin?: boolean;
  canWrite?: boolean;
  onCountChange?: (total: number) => void;
  onRequireAuth?: () => void;
}) {
  const [items, setItems] = useState<PostReplyNode[] | null>(null);
  const [loading, setLoading] = useState(true);
  const [draft, setDraft] = useState("");
  const [replyTo, setReplyTo] = useState<PostReplyNode | null>(null);
  const [busy, setBusy] = useState(false);
  const [actBusyId, setActBusyId] = useState("");
  const [err, setErr] = useState("");
  const [reportTargetId, setReportTargetId] = useState("");
  const [profilePop, setProfilePop] = useState<{ seed: UserCardSeed; rect: DOMRect } | null>(null);

  const openUserCard = (c: PostReplyNode, el: HTMLElement) => {
    if (!c.accountId) return;
    setProfilePop({
      seed: {
        accountId: c.accountId,
        nick: c.nick,
        nickSuffix: c.nickSuffix,
        badge: c.badge,
        avatarKey: c.avatarKey,
        mine: c.mine,
      },
      rect: el.getBoundingClientRect(),
    });
  };

  const load = useCallback(async () => {
    setLoading(true);
    setErr("");
    try {
      const r = await fetchPostReplies(postId);
      setItems(r.items ?? []);
      onCountChange?.(r.total ?? r.items.length);
    } catch (e) {
      setErr(String(e));
      setItems([]);
    } finally {
      setLoading(false);
    }
  }, [postId, onCountChange]);

  useEffect(() => {
    void load();
  }, [load]);

  const submit = async () => {
    const text = draft.trim();
    if (!canWrite || busy || text.length < 2) return;
    setBusy(true);
    setErr("");
    try {
      const finalBody =
        replyTo && replyTo.parentId
          ? `回复 @${replyTo.nick}：${text}`
          : text;
      const parentId = replyTo ? (replyTo.parentId || replyTo.id) : null;
      await sendPostReply({
        postId,
        parentId,
        body: finalBody,
      });
      setDraft("");
      setReplyTo(null);
      await load();
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  const handleDelete = async (id: string) => {
    setActBusyId(id);
    setErr("");
    try {
      await deletePostReply(id);
      await load();
    } catch (e) {
      setErr(String(e));
    } finally {
      setActBusyId("");
    }
  };

  const handleAdminRetract = async (id: string) => {
    setActBusyId(id);
    setErr("");
    try {
      await adminRetractComment(id, "管理员撤回");
      await load();
    } catch (e) {
      setErr(String(e));
    } finally {
      setActBusyId("");
    }
  };

  const renderNode = (c: PostReplyNode, isSub = false) => {
    const tag = communityTagOf({ nick: c.nick, nickSuffix: c.nickSuffix, badge: c.badge });
    return (
      <div key={c.id} className={`cv2-rnode${isSub ? " is-sub" : ""}`}>
        {c.accountId ? (
          <button
            type="button"
            className="cv2-ava-trigger"
            onClick={(e) => {
              e.stopPropagation();
              openUserCard(c, e.currentTarget);
            }}
            title={`查看 ${tag} 的资料`}
            aria-label={`查看 ${tag} 的资料`}
          >
            <CommunityAvatar
              nick={c.nick}
              badge={c.badge}
              avatarKey={c.avatarKey}
              className="cv2-rava"
              style={{ background: avatarColor(c.nick || "U") }}
            />
          </button>
        ) : (
          <CommunityAvatar
            nick={c.nick}
            badge={c.badge}
            avatarKey={c.avatarKey}
            className="cv2-rava"
            style={{ background: avatarColor(c.nick || "U") }}
          />
        )}
        <div className="cv2-rmain">
          <div className="cv2-rhead">
            {c.accountId ? (
              <button
                type="button"
                className="cv2-rnick cv2-nick-trigger"
                onClick={(e) => {
                  e.stopPropagation();
                  openUserCard(c, e.currentTarget);
                }}
                title={`查看 ${tag} 的资料`}
              >
                {tag}
              </button>
            ) : (
              <span className="cv2-rnick">{tag}</span>
            )}
            {c.badge === "admin" && <span className="cv2-badge-admin">认证</span>}
            {c.mine && <span className="cv2-post-flag me">我</span>}
            <span className="cv2-post-time">{fmtRelTime(c.createdAt)}</span>
            <span className="cv2-rhead-sp" />
            {!c.deleted && canWrite && (
              <button
                type="button"
                className="cv2-ract"
                onClick={() => setReplyTo(c)}
              >
                <IcoReply size={12} /> 回复
              </button>
            )}
            {!c.deleted && c.mine && (
              <button
                type="button"
                className="cv2-ract danger"
                disabled={actBusyId === c.id}
                onClick={() => void handleDelete(c.id)}
                title="删除回复"
              >
                <IcoTrash size={12} />
              </button>
            )}
            {!c.deleted && canWrite && !c.mine && (
              <button
                type="button"
                className="cv2-ract"
                onClick={() => setReportTargetId(c.id)}
                title="举报回复"
              >
                <IcoFlag size={12} />
              </button>
            )}
            {isAdmin && !c.deleted && (
              <button
                type="button"
                className="cv2-ract danger"
                disabled={actBusyId === c.id}
                onClick={() => void handleAdminRetract(c.id)}
              >
                撤回
              </button>
            )}
          </div>
          <div className="cv2-rbody">
            {c.deleted ? (
              <span className="cv2-cm-deleted">该条回复已删除</span>
            ) : (
              <RichEmojiText text={c.body ?? ""} allowSticker={false} />
            )}
          </div>
          {!isSub && c.replies && c.replies.length > 0 && (
            <div className="cv2-rsubs">
              {c.replies.map((sub) => renderNode(sub, true))}
            </div>
          )}
        </div>
      </div>
    );
  };

  return (
    <div className="cv2-thread" onClick={(e) => e.stopPropagation()}>
      {canWrite ? (
        <div className="cv2-thread-compose">
          {replyTo && (
            <div className="cv2-reply-banner">
              <span>回复 @{replyTo.nick}</span>
              <button type="button" onClick={() => setReplyTo(null)} aria-label="取消指定回复">
                <IcoX size={13} />
              </button>
            </div>
          )}
          <div className="cv2-thread-inputrow">
            <input
              className="cv2-input"
              value={draft}
              maxLength={1000}
              onChange={(e) => setDraft(e.target.value)}
              placeholder={replyTo ? `回复 @${replyTo.nick}…` : "写下你的看法参与交流…（Enter 发送）"}
              onKeyDown={(e) => {
                if (e.key === "Enter" && !e.shiftKey) {
                  e.preventDefault();
                  void submit();
                }
              }}
            />
            <button
              type="button"
              className="pl-solid pl-h-sm"
              disabled={busy || draft.trim().length < 2}
              onClick={() => void submit()}
            >
              <IcoSend size={13} />
              {busy ? "发送中" : "回帖"}
            </button>
          </div>
        </div>
      ) : onRequireAuth ? (
        <div className="cv2-thread-auth">
          <span className="cv2-thread-auth-txt">
            <IcoLock size={13} aria-hidden="true" />
            登录后可参与回帖
          </span>
          <button type="button" className="pl-solid pl-h-sm" onClick={onRequireAuth}>
            登录 / 注册
          </button>
        </div>
      ) : null}

      {err && <div className="set-warn cv2-warn">{err}</div>}
      {loading && items === null && <div className="cv2-thread-empty">加载讨论中…</div>}
      {!loading && items && items.length === 0 && (
        <div className="cv2-thread-empty">还没有人回帖，来抢沙发交流吧</div>
      )}

      {items && items.length > 0 && (
        <div className="cv2-rlist">{items.map((c) => renderNode(c, false))}</div>
      )}

      {reportTargetId && (
        <ReportDialog kind="comment" refId={reportTargetId} onClose={() => setReportTargetId("")} />
      )}
      {profilePop && (
        <UserProfilePopover
          seed={profilePop.seed}
          anchorRect={profilePop.rect}
          onClose={() => setProfilePop(null)}
        />
      )}
    </div>
  );
}
