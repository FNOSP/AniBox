/* 社区与个人数据中心：
   · 未登录（含游客态与未登录社区账号）可直接浏览交流讨论与反馈建议；
   · 发言、回帖、表态、提交反馈、查看我的动态与互动通知需登录或注册社区账号；
   · 顶部：已登录展示 PersonalDashboard，未登录展示紧凑访客登录/注册栏。 */import "../../styles/52-community.css";
import "../../styles/56-community.css";
import "../../styles/57-discover-hub.css";

import "../../styles/61-tg-channel.css";
import { Fragment, useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  ArrowDown as IcoArrowDown,
  Bell as IcoBell,
  Film as IcoFilm,
  Lightbulb as IcoIdea,
  Loader2 as IcoSpin,
  Lock as IcoLock,
  MessageCircle as IcoChat,
  MessageSquare as IcoMsg,
  Radio as IcoChannel,
  Search as IcoSearch,
  ShieldCheck as IcoShield,
  Sparkles as IcoNew,
  Tv as IcoTv,
  UserRound as IcoUser,
} from "@/components/icons";
import {
  communityTagOf,
  deletePost,
  fetchFeed,
  fetchMinePosts,
  fetchNotifications,
  fetchPlanBatch,
  fetchReactionBatch,
  fetchSession,
  fetchTmdbMiniBatch,
  logoutAccount,
  readNotifications,
  type CommunityNotification,
  type CommunityPost,
  type CommunitySession,
  type PostPlanMeta,
  type PostReactionItem,
  type TmdbMiniMeta,
} from "../../lib/community";
import { emitCommunitySession, onCommunitySessionChange } from "../../lib/communitySessionBus";
import { resolveLibItem, useLibIndex } from "../../hooks/useLibIndex";
import { useCommunityFeedSync } from "../../hooks/useCommunityFeedSync";
import { useTgChannelScroll } from "../../hooks/useTgChannelScroll";
import type { MediaItem, TmdbDiscoverItem } from "../../types";
import { PersonalDashboard } from "../discover/community/PersonalDashboard";
import { AdminPanel } from "./AdminPanel";
import { CommunityAuthModal, type CommunityAuthMode } from "./CommunityAuthModal";
import { FeedbackBoardView } from "./FeedbackBoardView";
import { PostCard } from "./PostCard";
import { PostDetail } from "./PostDetail";
import { TgChannelComposer, type TgComposeMode } from "./TgChannelComposer";
import { TgChannelPost } from "./TgChannelPost";
import { TgChannelSidebar } from "./TgChannelSidebar";
import { groupByTgDate } from "./tgDateGroup";

type Tab = "talk" | "feedback" | "mine" | "notifications" | "admin";
type TalkFilter = "all" | "chat" | "tv" | "movie";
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
  active = true,
  guest = false,
  onBack,
  onOpenDetail,
  onOpenLib,
}: {
  embedded?: boolean;
  /** 是否处于当前可见视图（DiscoverView 常驻挂载，切走时传 false 以停止增量同步） */
  active?: boolean;
  guest?: boolean;
  onBack?: () => void;
  onRequireLogin?: () => void;
  onOpenDetail?: (it: TmdbDiscoverItem, mediaType: "tv" | "movie") => void;
  onOpenLib?: (item: MediaItem) => void;
}) {
  const lib = useLibIndex(!guest);

  const openWorkItem = useCallback(
    (it: TmdbDiscoverItem, mt: "tv" | "movie") => {
      let hit: MediaItem | null =
        resolveLibItem(lib.byTitle, it.title) ||
        (it.originalTitle ? resolveLibItem(lib.byTitle, it.originalTitle) : null);
      if (!hit && it.tmdbId > 0) {
        for (const item of lib.byTitle.values()) {
          if (item.tmdb_id === it.tmdbId) {
            hit = item;
            break;
          }
        }
      }
      if (hit && onOpenLib) {
        onOpenLib(hit);
      } else {
        onOpenDetail?.(it, mt);
      }
    },
    [lib.byTitle, onOpenDetail, onOpenLib],
  );

  const canOpenWork = Boolean(onOpenDetail || onOpenLib);
  const [session, setSession] = useState<LoadState>("loading");
  const [tab, setTab] = useState<Tab>("talk");
  const [talkFilter, setTalkFilter] = useState<TalkFilter>("all");
  const [talkQuery, setTalkQuery] = useState("");
  const [composeMode, setComposeMode] = useState<TgComposeMode>("chat");

  const [posts, setPosts] = useState<CommunityPost[] | null>(null);
  const [workMetaMap, setWorkMetaMap] = useState<Record<string, TmdbMiniMeta>>({});
  const [minePlanMap, setMinePlanMap] = useState<Record<string, PostPlanMeta>>({});
  const [reactionMap, setReactionMap] = useState<Record<string, PostReactionItem[]>>({});
  const [feedErr, setFeedErr] = useState("");
  const [nextCursor, setNextCursor] = useState<number | null>(null);
  const [loadingMore, setLoadingMore] = useState(false);
  const [detailId, setDetailId] = useState("");
  const [notifs, setNotifs] = useState<CommunityNotification[] | null>(null);
  const [notifUnread, setNotifUnread] = useState(0);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [authModal, setAuthModal] = useState<{ mode: CommunityAuthMode; reason?: string } | null>(null);
  // [community-sync] 缓存交流讨论已拉取列表与最新时间戳：切 Tab 回来秒显并仅做 after 增量拉取
  const talkCacheRef = useRef<{ items: CommunityPost[]; nextCursor: number | null } | null>(null);
  const latestTalkTsRef = useRef<number>(0);
  const lastAccountKeyRef = useRef<string | null>(null);

  const openAuth = useCallback((mode: CommunityAuthMode = "login", reason?: string) => {
    setAuthModal({ mode, reason });
  }, []);

  useEffect(() => {
    let alive = true;
    const applySession = (v: CommunitySession | null) => {
      if (!alive) return;
      setSession(v);
      if (v) {
        void fetchNotifications(0)
          .then((r) => {
            if (!alive) return;
            setNotifUnread(r.unread ?? 0);
          })
          .catch(() => {});
      } else {
        setNotifUnread(0);
        setNotifs(null);
      }
    };
    void fetchSession().then(applySession);
    const off = onCommunitySessionChange(applySession);
    return () => {
      alive = false;
      off();
    };
  }, []);

  const hydrateListMeta = useCallback(async (items: CommunityPost[]) => {
    const talkPairs = items
      .filter((p): p is CommunityPost & { mediaType: "movie" | "tv" } =>
        p.board === "talk" && (p.mediaType === "movie" || p.mediaType === "tv") && p.tmdbId > 0 && !p.deleted,
      )
      .map((p) => ({ mediaType: p.mediaType, tmdbId: p.tmdbId }));
    const fbIds = items.filter((p) => p.board === "feedback" && !p.deleted).map((p) => p.id);

    if (talkPairs.length > 0) {
      fetchTmdbMiniBatch(talkPairs)
        .then((res) => setWorkMetaMap((prev) => ({ ...prev, ...res })))
        .catch(() => {});
    }
    if (fbIds.length > 0) {
      fetchPlanBatch(fbIds, false)
        .then((res) => setMinePlanMap((prev) => ({ ...prev, ...res })))
        .catch(() => {});
    }
    const allIds = items.filter((p) => !p.deleted && !p.retracted).map((p) => p.id);
    if (allIds.length > 0) {
      fetchReactionBatch(allIds, false)
        .then((res) => setReactionMap((prev) => ({ ...prev, ...res })))
        .catch(() => {});
    }
  }, []);

  const loadList = useCallback(
    async (cursor: number) => {
      if (session === "loading") return;
      if (tab !== "talk" && tab !== "mine") return;
      if (tab === "mine" && !session) {
        setPosts(null);
        setNextCursor(null);
        return;
      }
      setFeedErr("");
      if (cursor === 0) setPosts(null);
      try {
        const r =
          tab === "talk"
            ? await fetchFeed("new", "talk", cursor)
            : await fetchMinePosts(null, cursor);
        setPosts((prev) => {
          const merged = cursor === 0 || !prev ? r.items : [...prev, ...r.items];
          if (tab === "talk") {
            talkCacheRef.current = { items: merged, nextCursor: r.nextCursor };
            latestTalkTsRef.current = merged.reduce((mx, x) => Math.max(mx, x.createdAt || 0), 0);
          }
          return merged;
        });
        setNextCursor(r.nextCursor);
        void hydrateListMeta(r.items);
      } catch (e) {
        setFeedErr(String(e));
        if (cursor === 0) setPosts([]);
      }
    },
    [tab, session, hydrateListMeta],
  );

  // [community-sync] 仅拉 created_at > latestTalkTs 的新增消息，按 id 去重合并到顶部
  const syncTalkIncremental = useCallback(async (): Promise<boolean> => {
    if (session === "loading" || tab !== "talk") return false;
    const after = latestTalkTsRef.current;
    if (after <= 0) return false;
    const r = await fetchFeed("new", "talk", 0, after);
    if (!r.items || r.items.length === 0) return false;
    let added: CommunityPost[] = [];
    setPosts((prev) => {
      const base = prev ?? talkCacheRef.current?.items ?? [];
      const seen = new Set(base.map((x) => x.id));
      added = r.items.filter((x) => !seen.has(x.id));
      if (added.length === 0) return base;
      const merged = [...added, ...base].sort((a, b) => (b.createdAt || 0) - (a.createdAt || 0));
      latestTalkTsRef.current = merged.reduce((mx, x) => Math.max(mx, x.createdAt || 0), after);
      talkCacheRef.current = {
        items: merged,
        nextCursor: talkCacheRef.current?.nextCursor ?? null,
      };
      return merged;
    });
    if (added.length > 0) {
      void hydrateListMeta(added);
      return true;
    }
    return false;
  }, [session, tab, hydrateListMeta]);

  const { bumpActive } = useCommunityFeedSync({
    enabled:
      active &&
      session !== "loading" &&
      tab === "talk" &&
      posts !== null,
    onSync: syncTalkIncremental,
  });

  const accountKey = session && session !== "loading" ? session.accountId : "";

  useEffect(() => {
    if (session === "loading") return;
    if (lastAccountKeyRef.current !== null && lastAccountKeyRef.current !== accountKey) {
      talkCacheRef.current = null;
      latestTalkTsRef.current = 0;
      setReactionMap({});
      if (!session && tab === "admin") {
        setTab("talk");
      }
    }
    lastAccountKeyRef.current = accountKey;

    if (tab === "admin" || tab === "feedback") return;
    if (tab === "notifications") {
      if (!session) {
        setNotifs(null);
        setNextCursor(null);
        return;
      }
      void fetchNotifications(0)
        .then((r) => {
          setNotifs(r.items);
          setNotifUnread(r.unread ?? 0);
          setNextCursor(r.nextCursor);
        })
        .catch((e) => setFeedErr(String(e)));
      return;
    }
    if (tab === "mine" && !session) {
      setPosts(null);
      setNextCursor(null);
      return;
    }
    // 切回交流讨论时直接复用缓存，交给 useCommunityFeedSync 做一次轻量 after 增量补拉
    if (tab === "talk" && talkCacheRef.current) {
      setPosts(talkCacheRef.current.items);
      setNextCursor(talkCacheRef.current.nextCursor);
      return;
    }
    void loadList(0);
  }, [tab, session, accountKey, loadList]);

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
      talkCacheRef.current = null;
      latestTalkTsRef.current = 0;
      setReactionMap({});
      setDetailId("");
      setSession(null);
      emitCommunitySession(null);
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  const filteredTalkPosts = useMemo(() => {
    if (!posts) return null;
    if (tab !== "talk") return posts;
    const q = talkQuery.trim().toLowerCase();
    return posts.filter((p) => {
      if (p.deleted) return false;
      const isChat = !p.tmdbId || p.tmdbId <= 0 || p.mediaType === "chat";
      if (talkFilter === "chat" && !isChat) return false;
      if (talkFilter === "tv" && (isChat || p.mediaType !== "tv")) return false;
      if (talkFilter === "movie" && (isChat || p.mediaType !== "movie")) return false;
      if (q) {
        const hay = `${p.workTitle} ${p.title} ${p.body ?? ""} ${p.nick}`.toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });
  }, [posts, tab, talkFilter, talkQuery]);

  // 交流讨论为 Telegram 聊天流视图：按时间正序展示（旧消息在上，新消息在下）
  const chronologicalTalkPosts = useMemo(() => {
    if (!filteredTalkPosts) return null;
    if (tab !== "talk") return filteredTalkPosts;
    return [...filteredTalkPosts].sort((a, b) => (a.createdAt || 0) - (b.createdAt || 0));
  }, [filteredTalkPosts, tab]);

  const tgAccountId = session && session !== "loading" ? session.accountId : "__guest__";
  const tgScroll = useTgChannelScroll({
    accountId: tgAccountId,
    active: active && session !== "loading" && tab === "talk" && !detailId,
    posts: tab === "talk" ? chronologicalTalkPosts : null,
    isUnfiltered: talkFilter === "all" && talkQuery.trim() === "",
    viewKey: `${talkFilter}:${talkQuery.trim()}`,
    hasMoreOlder: nextCursor !== null,
    loadingMore,
    onLoadOlder: loadMore,
  });

  const wrapCls = embedded ? "dhub-scroll dhub-cm-wrap" : "content lib-root cv2-page";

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

  const sess = session ? (session as CommunitySession & { banned?: boolean }) : null;
  const banned = Boolean(sess?.banned);
  const isLoggedIn = Boolean(sess);
  const canWrite = Boolean(sess && !banned);
  const isAdmin = Boolean(sess && (sess.role === "admin" || sess.badge === "admin"));
  const mainCls = tab === "talk" && !detailId ? `${wrapCls} is-tg-talk` : wrapCls;

  return (
    <main className={mainCls}>
      {!embedded && (
        <div className="page-head">
          <button className="back" onClick={onBack}>‹</button>
          <h3>社区</h3>
          {sess ? (
            <>
              <span className="muted">{communityTagOf(sess)}</span>
              {isAdmin && (
                <span className="cv2-admin-tag" title="认证账号">
                  <IcoShield size={12} strokeWidth={2} /> 认证
                </span>
              )}
            </>
          ) : (
            <span className="muted">游客浏览</span>
          )}
        </div>
      )}

      {banned && <div className="set-warn cv2-warn">账号已被封禁，仅可浏览</div>}

      {sess ? (
        <PersonalDashboard
          session={sess}
          onSessionUpdated={(patch) =>
            setSession((prev) => {
              if (!prev || prev === "loading") return prev;
              const next = { ...prev, ...patch };
              emitCommunitySession(next);
              return next;
            })
          }
          onLogout={() => void doLogout()}
          logoutBusy={busy}
        />
      ) : (
        <div className="dhub-me dhub-guest-bar">
          <div className="dhub-me-bar">
            <div className="cv2-avatar cv2-guest-ava" aria-hidden="true">
              <IcoUser size={18} strokeWidth={2} />
            </div>
            <div className="dhub-me-id">
              <div className="dhub-me-name">
                <span>游客浏览</span>
              </div>
              <div className="dhub-me-meta">
                <span>登录后可发言、回帖与管理个人动态</span>
              </div>
            </div>
            <div className="dhub-me-acts">
              <button
                type="button"
                className="dhub-btn-ghost"
                onClick={() => openAuth("login")}
              >
                登录
              </button>
              <button
                type="button"
                className="pl-solid pl-h-sm"
                onClick={() => openAuth("register")}
              >
                注册账号
              </button>
            </div>
          </div>
        </div>
      )}

      {detailId ? (
        <PostDetail
          postId={detailId}
          onBack={() => setDetailId("")}
          onOpenWork={canOpenWork ? openWorkItem : undefined}
          onRequireAuth={!isLoggedIn ? () => openAuth("login") : undefined}
        />
      ) : (
        <div className="dhub-cm-feed">
          {/* 主分区标签栏 */}
          <div className="cv2-nav-bar">
            <div className="cv2-tabs">
              <button
                type="button"
                className={tab === "talk" ? "on" : ""}
                onClick={() => {
                  setTab("talk");
                  setComposeMode("chat");
                }}
              >
                <IcoMsg size={13} strokeWidth={2} aria-hidden="true" /> 交流讨论
              </button>
              <button
                type="button"
                className={tab === "feedback" ? "on" : ""}
                onClick={() => {
                  setTab("feedback");
                  setComposeMode("chat");
                }}
              >
                <IcoIdea size={13} strokeWidth={2} aria-hidden="true" /> 反馈建议
              </button>
              <button
                type="button"
                className={tab === "mine" ? "on" : ""}
                onClick={() => {
                  setTab("mine");
                  setComposeMode("chat");
                }}
              >
                我的动态
              </button>
              <button
                type="button"
                className={tab === "notifications" ? "on" : ""}
                onClick={() => {
                  setTab("notifications");
                  setComposeMode("chat");
                }}
              >
                <IcoBell size={13} strokeWidth={2} aria-hidden="true" /> 互动通知
                {notifUnread > 0 && (
                  <span className="cv2-tab-badge">{notifUnread > 99 ? "99+" : notifUnread}</span>
                )}
              </button>
              {isAdmin && (
                <button
                  type="button"
                  className={tab === "admin" ? "on" : ""}
                  onClick={() => {
                    setTab("admin");
                    setComposeMode("chat");
                  }}
                >
                  <IcoShield size={13} strokeWidth={2} aria-hidden="true" /> 管理台
                </button>
              )}
            </div>
          </div>

          {err && <div className="set-warn cv2-warn">{err}</div>}

          {tab === "feedback" ? (
            <FeedbackBoardView
              isAdmin={isAdmin}
              canWrite={canWrite}
              isLoggedIn={isLoggedIn}
              accountKey={accountKey}
              onRequireAuth={!isLoggedIn ? () => openAuth("login", "登录社区账号以提交反馈建议") : undefined}
            />
          ) : tab === "admin" && isAdmin ? (
            <AdminPanel />
          ) : tab === "notifications" ? (
            !isLoggedIn ? (
              <div className="cv2-tab-gate">
                <span className="dhub-gate-ico" aria-hidden="true">
                  <IcoLock size={20} />
                </span>
                <h3>登录后查看互动通知</h3>
                <div className="cv2-tab-gate-acts">
                  <button type="button" className="dhub-btn-ghost" onClick={() => openAuth("login")}>
                    登录
                  </button>
                  <button type="button" className="pl-solid pl-h-sm" onClick={() => openAuth("register")}>
                    注册账号
                  </button>
                </div>
              </div>
            ) : (
            <div className="cv2-notif">
              {(notifs ?? []).length > 0 && notifUnread > 0 && (
                <button type="button" className="cmlink cv2-notif-readall" onClick={() => void readAll()}>
                  全部标为已读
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
                      {n.kind === "reply" ? "回复了你的发言" : n.kind}
                    </span>
                    <span className="cv2-notif-ex">{n.excerpt}</span>
                    <span className="cv2-post-time">{fmtRel(n.createdAt)}</span>
                  </button>
                ))}
                {(notifs ?? []).length === 0 && <div className="empty">暂无新的互动通知</div>}
              </div>
              {nextCursor !== null && (
                <button type="button" className="cv2-more" onClick={() => void loadMore()} disabled={loadingMore}>
                  {loadingMore ? "加载中…" : "加载更多"}
                </button>
              )}
            </div>
            )
          ) : (
            /* 交流讨论（Telegram 双栏频道窗口） / 我的动态 */
            <div className="cv2-talk-wrap">
              {feedErr && <div className="set-warn cv2-warn">{feedErr}</div>}

              {tab === "talk" ? (
                <div className="tg-shell">
                  <div className="tg-chan-main">
                    {/* Telegram 频道顶栏 */}
                    <div className="tg-chan-head">
                      <div className="tg-chan-head-top">
                        <div className="tg-chan-id">
                          <span className="tg-chan-avatar" aria-hidden="true">
                            <IcoChannel size={18} strokeWidth={2} />
                          </span>
                          <div className="tg-chan-titles">
                            <span className="tg-chan-name">AniBox 交流频道</span>
                            <span className="tg-chan-sub">
                              {filteredTalkPosts === null
                                ? "同步消息中…"
                                : `${filteredTalkPosts.length} 条频道消息`}
                            </span>
                          </div>
                        </div>

                        <div className="tg-chan-head-acts">
                          <div className="tg-search-box">
                            <IcoSearch size={13} />
                            <input
                              value={talkQuery}
                              onChange={(e) => setTalkQuery(e.target.value)}
                              placeholder="搜索消息或作品…"
                            />
                          </div>
                        </div>
                      </div>

                      <div className="tg-chan-filters" role="tablist" aria-label="频道分区">
                        <button
                          type="button"
                          role="tab"
                          aria-selected={talkFilter === "all"}
                          className={`tg-ftab${talkFilter === "all" ? " on" : ""}`}
                          onClick={() => setTalkFilter("all")}
                        >
                          <IcoNew size={12} /> 最新动态
                        </button>
                        <button
                          type="button"
                          role="tab"
                          aria-selected={talkFilter === "chat"}
                          className={`tg-ftab${talkFilter === "chat" ? " on" : ""}`}
                          onClick={() => setTalkFilter("chat")}
                        >
                          <IcoChat size={12} /> 讨论区
                        </button>
                        <button
                          type="button"
                          role="tab"
                          aria-selected={talkFilter === "tv"}
                          className={`tg-ftab${talkFilter === "tv" ? " on" : ""}`}
                          onClick={() => setTalkFilter("tv")}
                        >
                          <IcoTv size={12} /> 剧集
                        </button>
                        <button
                          type="button"
                          role="tab"
                          aria-selected={talkFilter === "movie"}
                          className={`tg-ftab${talkFilter === "movie" ? " on" : ""}`}
                          onClick={() => setTalkFilter("movie")}
                        >
                          <IcoFilm size={12} /> 电影
                        </button>
                      </div>
                    </div>

                    {/* 频道消息流画布（含右下角 Telegram 回到底部悬浮按钮） */}
                    <div className="tg-canvas-stage">
                      <div
                        ref={tgScroll.canvasRef}
                        className="tg-channel-canvas in-shell"
                        onScroll={tgScroll.handleScroll}
                      >
                        <div ref={tgScroll.streamRef} className="tg-channel-stream">
                          {nextCursor !== null && (
                            <div className="tg-load-older-row">
                              <button
                                type="button"
                                className="tg-load-older-btn"
                                onClick={() => tgScroll.requestLoadOlder()}
                                disabled={loadingMore}
                              >
                                {loadingMore && <IcoSpin size={13} className="tg-spin" aria-hidden="true" />}
                                {loadingMore ? "加载更早消息…" : "加载更早消息"}
                              </button>
                            </div>
                          )}
                          {chronologicalTalkPosts !== null &&
                            groupByTgDate(chronologicalTalkPosts).map((grp) => (
                              <div key={grp.dayKey} className="tg-channel-group">
                                <div className="tg-date-row">
                                  <span className="tg-date-pill">{grp.label}</span>
                                </div>
                                {grp.items.map((p) => (
                                  <Fragment key={p.id}>
                                    {tgScroll.unreadDividerPostId === p.id && (
                                      <div className="tg-unread-divider" data-tg-unread-divider="1" role="separator">
                                        <span>未读消息</span>
                                      </div>
                                    )}
                                    <TgChannelPost
                                      post={p}
                                      workMeta={workMetaMap[`${p.mediaType}:${p.tmdbId}`]}
                                      reactions={reactionMap[p.id]}
                                      canWrite={canWrite}
                                      onDelete={p.mine && isLoggedIn ? (x) => void remove(x) : undefined}
                                      canReport={canWrite && !p.mine}
                                      isAdmin={isAdmin}
                                      onChanged={(updated) =>
                                        setPosts((prev) => prev?.map((x) => (x.id === updated.id ? updated : x)) ?? prev)
                                      }
                                      onReactionsChange={(postId, next) =>
                                        setReactionMap((prev) => ({ ...prev, [postId]: next }))
                                      }
                                      onOpenWork={canOpenWork ? openWorkItem : undefined}
                                      onRequireAuth={!isLoggedIn ? () => openAuth("login") : undefined}
                                    />
                                  </Fragment>
                                ))}
                              </div>
                            ))}
                          {chronologicalTalkPosts === null && !feedErr && <div className="empty">加载动态中…</div>}
                          {chronologicalTalkPosts !== null && chronologicalTalkPosts.length === 0 && !feedErr && (
                            <div className="empty">当前筛选下暂无动态，来发布第一条影评吧</div>
                          )}
                        </div>
                      </div>

                      <button
                        type="button"
                        className={`tg-scroll-down-btn${tgScroll.showScrollDown ? " visible" : ""}`}
                        onClick={() => tgScroll.scrollToBottom("smooth")}
                        title={
                          tgScroll.unreadBelowCount > 0
                            ? `${tgScroll.unreadBelowCount} 条未读消息，跳到底部`
                            : "回到最新消息"
                        }
                        aria-label={
                          tgScroll.unreadBelowCount > 0
                            ? `${tgScroll.unreadBelowCount} 条未读消息，跳到底部`
                            : "回到最新消息"
                        }
                        tabIndex={tgScroll.showScrollDown ? 0 : -1}
                      >
                        {tgScroll.unreadBelowCount > 0 && (
                          <span className="tg-scroll-down-badge">
                            {tgScroll.unreadBelowCount > 99 ? "99+" : tgScroll.unreadBelowCount}
                          </span>
                        )}
                        <IcoArrowDown size={20} strokeWidth={2.2} aria-hidden="true" />
                      </button>
                    </div>

                    {/* Telegram 频道底部发送栏（已登录且未封禁可发言；未登录展示登录/注册引导条） */}
                    {canWrite ? (
                      <TgChannelComposer
                        mode={composeMode}
                        onModeChange={setComposeMode}
                        onPosted={(p) => {
                          tgScroll.notifySelfPosted(p.id);
                          setPosts((prev) => {
                            const next = [p, ...(prev ?? []).filter((x) => x.id !== p.id)];
                            talkCacheRef.current = {
                              items: next,
                              nextCursor: talkCacheRef.current?.nextCursor ?? nextCursor,
                            };
                            latestTalkTsRef.current = Math.max(latestTalkTsRef.current, p.createdAt || 0);
                            return next;
                          });
                          void hydrateListMeta([p]);
                          bumpActive();
                        }}
                      />
                    ) : !isLoggedIn ? (
                      <div className="tg-chan-foot is-guest-gate">
                        <div className="tg-guest-bar">
                          <span className="tg-guest-txt">
                            <IcoLock size={14} strokeWidth={2} aria-hidden="true" />
                            登录后可发言与发布剧集动态
                          </span>
                          <div className="tg-guest-acts">
                            <button
                              type="button"
                              className="dhub-btn-ghost"
                              onClick={() => openAuth("login")}
                            >
                              登录
                            </button>
                            <button
                              type="button"
                              className="pl-solid pl-h-sm"
                              onClick={() => openAuth("register")}
                            >
                              注册账号
                            </button>
                          </div>
                        </div>
                      </div>
                    ) : null}
                  </div>

                  {/* 右侧频道信息与热议作品栏 */}
                  <TgChannelSidebar
                    posts={posts ?? []}
                    workMetaMap={workMetaMap}
                    onOpenWork={canOpenWork ? openWorkItem : undefined}
                  />
                </div>
              ) : !isLoggedIn ? (
                <div className="cv2-tab-gate">
                  <span className="dhub-gate-ico" aria-hidden="true">
                    <IcoLock size={20} />
                  </span>
                  <h3>登录后查看我的动态</h3>
                  <div className="cv2-tab-gate-acts">
                    <button type="button" className="dhub-btn-ghost" onClick={() => openAuth("login")}>
                      登录
                    </button>
                    <button type="button" className="pl-solid pl-h-sm" onClick={() => openAuth("register")}>
                      注册账号
                    </button>
                  </div>
                </div>
              ) : (
                <>
                  <div className="cv2-post-list">
                    {(filteredTalkPosts ?? []).map((p) => (
                      <PostCard
                        key={p.id}
                        post={p}
                        workMeta={p.board === "talk" ? workMetaMap[`${p.mediaType}:${p.tmdbId}`] : null}
                        plan={p.board === "feedback" ? minePlanMap[p.id] : undefined}
                        reactions={reactionMap[p.id]}
                        canWrite={canWrite}
                        onDelete={p.mine ? (x) => void remove(x) : undefined}
                        canReport={false}
                        isAdmin={isAdmin}
                        onChanged={(updated) =>
                          setPosts((prev) => prev?.map((x) => (x.id === updated.id ? updated : x)) ?? prev)
                        }
                        onPlanChanged={(postId, next) =>
                          setMinePlanMap((prev) => ({ ...prev, [postId]: next }))
                        }
                        onReactionsChange={(postId, next) =>
                          setReactionMap((prev) => ({ ...prev, [postId]: next }))
                        }
                        onOpenWork={canOpenWork ? openWorkItem : undefined}
                      />
                    ))}
                    {filteredTalkPosts === null && !feedErr && <div className="empty">加载动态中…</div>}
                    {filteredTalkPosts !== null && filteredTalkPosts.length === 0 && !feedErr && (
                      <div className="empty">还没有发布过动态</div>
                    )}
                  </div>

                  {nextCursor !== null && (
                    <button type="button" className="cv2-more" onClick={() => void loadMore()} disabled={loadingMore}>
                      {loadingMore ? "加载中…" : "加载更多动态"}
                    </button>
                  )}
                </>
              )}
            </div>
          )}
        </div>
      )}

      {authModal && (
        <CommunityAuthModal
          mode={authModal.mode}
          reason={authModal.reason}
          onSuccess={(next) => setSession(next)}
          onClose={() => setAuthModal(null)}
        />
      )}
    </main>
  );
}
