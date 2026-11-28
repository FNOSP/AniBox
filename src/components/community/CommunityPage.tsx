/* [lc-2402→discover-hub] 社区 + 个人数据面板（强绑定）：
 *   · 游客态（guest）严禁打开社区：拦截并引导登录飞牛账号；
 *   · 未登录社区账号：仅渲染 AuthPanel（注册/登录），不可浏览信息流也不可看个人数据面板；
 *   · 已登录社区账号：顶部渲染 PersonalDashboard（观影概览/热力图/追番/评分/Trakt/账号管理），
 *     下方紧接社区内容区（交流讨论｜反馈建议｜我的发言｜通知｜管理台）。 */
import { useCallback, useEffect, useState } from "react";
import { Bell as IcoBell, Edit3 as IcoEdit, Lock as IcoLock, MessageSquare as IcoMsg, ShieldCheck as IcoShield } from "lucide-react";
import {
  communityTagOf,
  deletePost,
  fetchFeed,
  fetchMinePosts,
  fetchNotifications,
  fetchSession,
  logoutAccount,
  readNotifications,
  type CommunityNotification,
  type CommunityPost,
  type CommunitySession,
} from "../../lib/community";
import { AdminPanel } from "./AdminPanel";
import { AuthPanel } from "./AuthPanel";
import { PostCard } from "./PostCard";
import { PostComposer } from "./PostComposer";
import { PostDetail } from "./PostDetail";
import { PersonalDashboard } from "../discover/community/PersonalDashboard";

type Tab = "talk" | "feedback" | "mine" | "notifications" | "admin";
type LoadState = "loading" | CommunitySession | null;

function fmtRel(ms: number): string {
  const diff = Date.now() - ms;
  if (diff < 60_000) return "刚刚";
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)} 分钟前`;
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)} 小时前`;
  const d = new Date(ms);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

export function CommunityPage({
  embedded = false,
  guest = false,
  onBack,
  onRequireLogin,
}: {
  embedded?: boolean;
  guest?: boolean;
  onBack?: () => void;
  onRequireLogin?: () => void;
}) {
  const [session, setSession] = useState<LoadState>("loading");
  const [tab, setTab] = useState<Tab>("talk");
  const [posts, setPosts] = useState<CommunityPost[] | null>(null);
  const [feedErr, setFeedErr] = useState("");
  const [nextCursor, setNextCursor] = useState<number | null>(null);
  const [loadingMore, setLoadingMore] = useState(false);
  const [detailId, setDetailId] = useState("");
  const [composing, setComposing] = useState(false);
  const [notifs, setNotifs] = useState<CommunityNotification[] | null>(null);
  const [notifUnread, setNotifUnread] = useState(0);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");

  // 游客态不请求任何社区会话与接口
  useEffect(() => {
    if (guest) {
      setSession(null);
      return;
    }
    let alive = true;
    void fetchSession().then((v) => {
      if (!alive) return;
      setSession(v);
      if (v) {
        void fetchNotifications(0)
          .then((r) => {
            if (!alive) return;
            setNotifUnread(r.unread ?? 0);
          })
          .catch(() => {});
      }
    });
    return () => {
      alive = false;
    };
  }, [guest]);

  const loadList = useCallback(
    async (cursor: number) => {
      if (guest || !session || session === "loading") return;
      if (tab === "admin" || tab === "notifications") return;
      setFeedErr("");
      if (cursor === 0) setPosts(null);
      try {
        const r =
          tab === "talk" || tab === "feedback"
            ? await fetchFeed("new", tab, cursor)
            : await fetchMinePosts(null, cursor);
        setPosts((prev) => (cursor === 0 || !prev ? r.items : [...prev, ...r.items]));
        setNextCursor(r.nextCursor);
      } catch (e) {
        setFeedErr(String(e));
        if (cursor === 0) setPosts([]);
      }
    },
    [guest, tab, session],
  );

  useEffect(() => {
    if (guest || !session || session === "loading") return;
    if (tab === "admin") return;
    if (tab === "notifications") {
      void fetchNotifications(0)
        .then((r) => {
          setNotifs(r.items);
          setNotifUnread(r.unread ?? 0);
          setNextCursor(r.nextCursor);
        })
        .catch((e) => setFeedErr(String(e)));
      return;
    }
    void loadList(0);
  }, [guest, tab, session, loadList]);

  const loadMore = async () => {
    if (loadingMore || nextCursor === null) return;
    setLoadingMore(true);
    if (tab === "notifications") {
      try {
        const r = await fetchNotifications(nextCursor);
        setNotifs((prev) => [...(prev ?? []), ...r.items]);
        setNextCursor(r.nextCursor);
      } catch (e) {
        setFeedErr(String(e));
      }
    } else {
      await loadList(nextCursor);
    }
    setLoadingMore(false);
  };

  const remove = async (p: CommunityPost) => {
    setErr("");
    try {
      await deletePost(p.id);
      setPosts((prev) => prev?.map((x) => (x.id === p.id ? { ...x, deleted: true, body: null } : x)) ?? prev);
    } catch (e) {
      setErr(String(e));
    }
  };

  const readAll = async () => {
    try {
      await readNotifications({ all: true });
      setNotifs((prev) => prev?.map((n) => ({ ...n, readAt: n.readAt ?? Date.now() })) ?? prev);
      setNotifUnread(0);
    } catch (e) {
      setErr(String(e));
    }
  };

  const readOne = async (n: CommunityNotification) => {
    if (n.readAt) return;
    try {
      await readNotifications({ ids: [n.id] });
      setNotifs((prev) => prev?.map((x) => (x.id === n.id ? { ...x, readAt: Date.now() } : x)) ?? prev);
      setNotifUnread((u) => Math.max(0, u - 1));
    } catch {
      /* ignore */
    }
  };

  const doLogout = async () => {
    setBusy(true);
    setErr("");
    try {
      await logoutAccount();
      setSession(null);
      setPosts(null);
      setDetailId("");
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  const wrapCls = embedded ? "dhub-scroll dhub-cm-wrap" : "content lib-root cv2-page";

  if (guest) {
    return (
      <main className={wrapCls}>
        <div className="cv2-center">
          <div className="dhub-gate">
            <span className="dhub-gate-ico" aria-hidden="true">
              <IcoLock size={22} />
            </span>
            <h3>社区与个人中心需登录后使用</h3>
            {onRequireLogin && (
              <button type="button" className="pl-solid pl-h-sm" onClick={onRequireLogin}>
                登录飞牛账号
              </button>
            )}
          </div>
        </div>
      </main>
    );
  }

  if (session === "loading") {
    return (
      <main className={wrapCls}>
        {!embedded && (
          <div className="page-head">
            <button className="back" onClick={onBack}>‹</button>
            <h3>社区</h3>
          </div>
        )}
        <div className="cv2-center"><div className="empty">加载中…</div></div>
      </main>
    );
  }

  if (session === null) {
    return (
      <main className={wrapCls}>
        {!embedded && (
          <div className="page-head">
            <button className="back" onClick={onBack}>‹</button>
            <h3>社区</h3>
          </div>
        )}
        <div className="cv2-center">
          <div className="dhub-auth-gate">
            <div className="dhub-auth-gate-hd">登录或注册社区账号以开启社区与个人数据面板</div>
            <AuthPanel onDone={(v) => setSession(v)} />
          </div>
        </div>
      </main>
    );
  }

  const banned = "banned" in session && (session as CommunitySession & { banned?: boolean }).banned;
  const sess = session as CommunitySession & { banned?: boolean };
  const isAdmin = sess.role === "admin" || sess.badge === "admin";
  const isBoard = tab === "talk" || tab === "feedback";

  return (
    <main className={wrapCls}>
      {!embedded && (
        <div className="page-head">
          <button className="back" onClick={onBack}>‹</button>
          <h3>社区</h3>
          <span className="muted">{communityTagOf(sess)}</span>
          {isAdmin && (
            <span className="cv2-admin-tag" title="认证账号">
              <IcoShield size={12} strokeWidth={2} /> 认证
            </span>
          )}
        </div>
      )}

      {banned && <div className="set-warn cv2-warn">账号已被封禁，仅可浏览</div>}

      {/* 强绑定个人数据面板（仅登录社区账号后渲染） */}
      <PersonalDashboard
        session={sess}
        onSessionUpdated={(patch) =>
          setSession((prev) => (prev && prev !== "loading" ? { ...prev, ...patch } : prev))
        }
        onLogout={() => void doLogout()}
        logoutBusy={busy}
      />

      {detailId ? (
        <PostDetail postId={detailId} onBack={() => setDetailId("")} />
      ) : (
        <div className="dhub-cm-feed">
          <div className="cv2-tabs">
            <button type="button" className={tab === "talk" ? "on" : ""} onClick={() => setTab("talk")}>
              交流讨论
            </button>
            <button type="button" className={tab === "feedback" ? "on" : ""} onClick={() => setTab("feedback")}>
              反馈建议
            </button>
            <button type="button" className={tab === "mine" ? "on" : ""} onClick={() => setTab("mine")}>
              <IcoMsg size={13} strokeWidth={2} aria-hidden="true" /> 我的发言
            </button>
            <button type="button" className={tab === "notifications" ? "on" : ""} onClick={() => setTab("notifications")}>
              <IcoBell size={13} strokeWidth={2} aria-hidden="true" /> 通知
              {notifUnread > 0 && <span className="cv2-tab-badge">{notifUnread > 99 ? "99+" : notifUnread}</span>}
            </button>
            {isAdmin && (
              <button type="button" className={tab === "admin" ? "on" : ""} onClick={() => setTab("admin")}>
                管理台
              </button>
            )}
          </div>

          {isBoard && !composing && !banned && (
            <button type="button" className="cv2-compose-open" onClick={() => setComposing(true)}>
              <IcoEdit size={13} strokeWidth={2} aria-hidden="true" />
              {tab === "talk" ? "分享一部作品…" : "提一条反馈建议…"}
            </button>
          )}
          {isBoard && composing && (
            <div className="cv2-card">
              <PostComposer
                board={tab === "feedback" ? "feedback" : "talk"}
                onPosted={(p) => {
                  setComposing(false);
                  setPosts((prev) => [p, ...(prev ?? [])]);
                  setTab(p.board);
                }}
                onCancel={() => setComposing(false)}
              />
            </div>
          )}

          {err && <div className="set-warn cv2-warn">{err}</div>}

          {tab === "admin" ? (
            <AdminPanel />
          ) : tab === "notifications" ? (
            <div className="cv2-notif">
              {(notifs ?? []).length > 0 && notifUnread > 0 && (
                <button type="button" className="cmlink cv2-notif-readall" onClick={() => void readAll()}>
                  全部已读
                </button>
              )}
              <div className="cv2-post-list">
                {(notifs ?? []).map((n) => (
                  <button
                    key={n.id}
                    type="button"
                    className={`cv2-notif-item${n.readAt ? "" : " unread"}`}
                    onClick={() => void readOne(n)}
                  >
                    <span className="cv2-notif-nick">{n.actorNick}</span>
                    <span className="cv2-notif-text">
                      {n.kind === "reply" ? "回复了你的评论" : n.kind}
                    </span>
                    <span className="cv2-notif-ex">{n.excerpt}</span>
                    <span className="cv2-post-time">{fmtRel(n.createdAt)}</span>
                  </button>
                ))}
                {(notifs ?? []).length === 0 && <div className="empty">没有通知</div>}
              </div>
            </div>
          ) : (
            <>
              {feedErr && <div className="set-warn cv2-warn">{feedErr}</div>}
              <div className="cv2-post-list">
                {(posts ?? []).map((p) => (
                  <div key={p.id} onClick={() => !p.deleted && setDetailId(p.id)} role="presentation">
                    <PostCard
                      post={p}
                      onDelete={tab === "mine" ? (x) => void remove(x) : undefined}
                      canReport={tab !== "mine" && !p.mine}
                      isAdmin={isAdmin}
                      onChanged={(updated) =>
                        setPosts((prev) => prev?.map((x) => (x.id === updated.id ? updated : x)) ?? prev)
                      }
                    />
                  </div>
                ))}
                {posts === null && !feedErr && <div className="empty">加载中…</div>}
                {posts !== null && posts.length === 0 && !feedErr && (
                  <div className="empty">{tab === "mine" ? "还没有发言" : "还没有帖子，发第一笔"}</div>
                )}
              </div>
              {nextCursor !== null && (
                <button type="button" className="cv2-more" onClick={() => void loadMore()} disabled={loadingMore}>
                  {loadingMore ? "加载中…" : "加载更多"}
                </button>
              )}
            </>
          )}
        </div>
      )}
    </main>
  );
}
