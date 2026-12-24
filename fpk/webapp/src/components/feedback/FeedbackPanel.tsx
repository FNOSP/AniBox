// components/feedback/FeedbackPanel.tsx —— 网页端应用内反馈（工单制）面板。
// 对接官网后台 v1 工单（https://stats.690075.xyz）与社区账号 v2 附图工单（https://inbox.690075.xyz），
// 复用全站 33-feedback.css（.fbx-* / .fb2imgs*）与 App 层 useFeedbackUnread 全局轮询。
import { useCallback, useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { invoke } from "../../platform";
import { openUrl } from "../../platform/plugin-opener";
import {
  Activity as IcoActivity,
  ArrowLeft as IcoBack,
  Copy as IcoCopy,
  ExternalLink as IcoExt,
  FileText as IcoFile,
  Inbox as IcoInbox,
  LifeBuoy as IcoLifeBuoy,
  MessageSquarePlus as IcoNewFb,
  RefreshCw as IcoRefresh,
  ScrollText as IcoDiag,
  Send as IcoSend,
  X as IcoXL,
} from "@/components/icons";
import { fmtSize } from "../../lib/format";
import { DUR } from "../../lib/motion";
import type { FbListItem, FbUnreadInfo } from "../../lib/feedbackUnread";
import {
  fetchSession,
  feedbackImageData,
  uploadImage,
  type CommunitySession,
  type Fb2Item,
  type PreparedImage,
} from "../../lib/community";
import { FeedbackImages } from "./FeedbackImages";

type FbTicket = {
  id: string;
  ts: number;
  status: string;
  updated: number;
  message: string;
  has_log: boolean;
  ver: string;
  os: string;
  arch: string;
};

type FbMsg = { ts: number; role: string; text: string; imageIds?: string[] };
type FbThread = { ok: boolean; ticket: FbTicket; messages: FbMsg[] };

type LogInfo = {
  path: string;
  size: number;
  exists: boolean;
  maxBytes: number;
  canRead?: boolean;
};

const STATUS_TEXT: Record<string, string> = {
  open: "待处理",
  confirmed: "已确认",
  progress: "已跟进",
  resolved: "已解决",
  closed: "已关闭",
  unknown: "未同步",
};

const KNOWN_STATUS = ["open", "confirmed", "progress", "resolved", "closed"];
const QQ_GROUP_URL = "https://qm.qq.com/q/dUnIQVvoIw";
const CLOSE_ANIM_MS = DUR.tap;

async function openExternal(url: string) {
  try {
    await openUrl(url);
  } catch {
    window.open(url, "_blank", "noopener,noreferrer");
  }
}

const badgeCls = (s: string) => (KNOWN_STATUS.includes(s) ? `fbx-st-${s}` : "fbx-st-unknown");
const statusText = (s: string) => STATUS_TEXT[s] ?? "未同步";

function fmtTs(ts: number | null | undefined): string {
  if (!ts || !Number.isFinite(ts)) return "";
  const ms = ts > 1e11 ? ts : ts * 1000;
  const d = new Date(ms);
  if (Number.isNaN(d.getTime())) return "";
  const p = (n: number) => String(n).padStart(2, "0");
  const base = `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
  return d.getFullYear() === new Date().getFullYear() ? base : `${d.getFullYear()}-${base}`;
}

function prefersReducedMotion(): boolean {
  return (
    typeof window !== "undefined" &&
    typeof window.matchMedia === "function" &&
    window.matchMedia("(prefers-reduced-motion: reduce)").matches
  );
}

function TicketMsgImages({ ids }: { ids: string[] }) {
  const [urls, setUrls] = useState<Record<string, string>>({});
  useEffect(() => {
    let alive = true;
    for (const id of ids) {
      if (urls[id] !== undefined) continue;
      feedbackImageData(id)
        .then((r) => {
          if (alive) setUrls((prev) => ({ ...prev, [id]: r.dataUrl }));
        })
        .catch(() => {
          if (alive) setUrls((prev) => ({ ...prev, [id]: "" }));
        });
    }
    return () => {
      alive = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [ids.join(",")]);
  if (ids.length === 0) return null;
  return (
    <div className="fbx-msg-imgs">
      {ids.map((id) =>
        urls[id] ? (
          <img key={id} className="fbx-msg-img" src={urls[id]} alt="附图" />
        ) : urls[id] === "" ? (
          <span key={id} className="fbx-msg-img lost">
            图已过期
          </span>
        ) : (
          <span key={id} className="fbx-msg-img ph" aria-hidden="true" />
        ),
      )}
    </div>
  );
}

function MsgBubble({ role, ts, text, imageIds }: { role: string; ts: number; text: string; imageIds?: string[] }) {
  const admin = role === "admin";
  return (
    <div className={`fbx-msg ${admin ? "admin" : "user"}`}>
      <span className="fbx-msg-ava" aria-hidden="true">
        {admin ? "官" : "我"}
      </span>
      <div className="fbx-msg-body">
        <div className="fbx-msg-head">
          <span className="fbx-msg-role">{admin ? "官方" : "我"}</span>
          <span className="fbx-msg-time">{fmtTs(ts)}</span>
        </div>
        <div className="fbx-msg-txt">{text}</div>
        {imageIds && imageIds.length > 0 && <TicketMsgImages ids={imageIds} />}
      </div>
    </div>
  );
}

export function FeedbackPanel({
  onClose,
  page,
  items,
  listErr,
  refreshList,
  unread,
  onTicketRead,
}: {
  onClose: () => void;
  page?: string;
  items: FbListItem[] | null;
  listErr: string;
  refreshList: () => Promise<void>;
  unread: Record<string, FbUnreadInfo>;
  onTicketRead: (t: { id: string; status: string; lastTs: number | null }) => void;
}) {
  const [closing, setClosing] = useState(false);
  const closingRef = useRef(false);
  const closeTimer = useRef<number | null>(null);

  const requestClose = useCallback(() => {
    if (closingRef.current) return;
    closingRef.current = true;
    if (prefersReducedMotion()) {
      onClose();
      return;
    }
    setClosing(true);
    closeTimer.current = window.setTimeout(onClose, CLOSE_ANIM_MS);
  }, [onClose]);

  useEffect(
    () => () => {
      if (closeTimer.current !== null) window.clearTimeout(closeTimer.current);
    },
    [],
  );

  const [section, setSection] = useState<"feedback" | "diag">("feedback");
  const [fbTab, setFbTab] = useState<"tickets" | "new">("tickets");

  // 新建表单
  const [msg, setMsg] = useState("");
  const [contact, setContact] = useState("");
  const [includeLog, setIncludeLog] = useState(true);
  const [submitting, setSubmitting] = useState(false);
  const [submitErr, setSubmitErr] = useState("");

  // 社区账号 v2 工单与附图
  const [cSession, setCSession] = useState<CommunitySession | null | "loading">("loading");
  const [attached, setAttached] = useState<PreparedImage[]>([]);
  const [v2Items, setV2Items] = useState<Fb2Item[] | null>(null);
  const [v2Err, setV2Err] = useState("");

  // 工单详情对话
  const [threadOpen, setThreadOpen] = useState(false);
  const [threadId, setThreadId] = useState("");
  const [thread, setThread] = useState<FbThread | null>(null);
  const [threadErr, setThreadErr] = useState("");
  const [reply, setReply] = useState("");
  const [sending, setSending] = useState(false);
  const [copyNote, setCopyNote] = useState("");

  // 日志与诊断
  const [logInfo, setLogInfo] = useState<LogInfo | null>(null);
  const [diagText, setDiagText] = useState("");
  const [diagLoading, setDiagLoading] = useState(false);
  const [toolNote, setToolNote] = useState("");
  const [toolErr, setToolErr] = useState("");
  const [statsEnabled, setStatsEnabled] = useState<boolean | null>(null);
  const [statsAvailable, setStatsAvailable] = useState<boolean | null>(null);
  const [savingStats, setSavingStats] = useState(false);
  const [statsErr, setStatsErr] = useState("");

  const loadLogInfo = useCallback(async () => {
    try {
      setLogInfo(await invoke<LogInfo>("feedback_log_info"));
    } catch {
      /* 展示项失败不影响主流程 */
    }
  }, []);

  const loadDiag = useCallback(async () => {
    setDiagLoading(true);
    setToolErr("");
    try {
      const r = await invoke<{ text: string }>("feedback_diagnostics");
      setDiagText(r?.text || "");
    } catch (e) {
      setToolErr(e instanceof Error ? e.message : String(e));
    } finally {
      setDiagLoading(false);
    }
  }, []);

  const loadUsageStats = useCallback(async () => {
    setStatsErr("");
    try {
      const r = await invoke<{ enabled: boolean }>("usage_stats_get");
      setStatsEnabled(!!r?.enabled);
      setStatsAvailable(true);
    } catch {
      setStatsAvailable(false);
    }
  }, []);

  const saveStats = async (enabled: boolean) => {
    if (savingStats || statsEnabled === null) return;
    const prev = statsEnabled;
    setStatsEnabled(enabled);
    setSavingStats(true);
    setStatsErr("");
    try {
      const r = await invoke<{ enabled: boolean }>("usage_stats_set", { enabled });
      if (typeof r?.enabled === "boolean") setStatsEnabled(r.enabled);
    } catch (e) {
      setStatsEnabled(prev);
      setStatsErr(e instanceof Error ? e.message : String(e));
    } finally {
      setSavingStats(false);
    }
  };

  useEffect(() => {
    if (section === "feedback" && fbTab === "tickets" && !threadOpen && items === null) {
      void refreshList();
    }
  }, [section, fbTab, threadOpen, items, refreshList]);

  const loadV2Items = useCallback(async () => {
    try {
      const r = await invoke<{ items: Fb2Item[] }>("feedback_mine_v2");
      setV2Items(Array.isArray(r?.items) ? r.items : []);
      setV2Err("");
    } catch (e) {
      setV2Err(e instanceof Error ? e.message : String(e));
      setV2Items(null);
    }
  }, []);

  useEffect(() => {
    let alive = true;
    void fetchSession().then((s) => {
      if (!alive) return;
      setCSession(s);
      if (s) void loadV2Items();
    });
    return () => {
      alive = false;
    };
  }, [loadV2Items]);

  useEffect(() => {
    void loadLogInfo();
  }, [loadLogInfo]);

  useEffect(() => {
    if (section === "diag") {
      setToolNote("");
      void loadLogInfo();
      void loadDiag();
      void loadUsageStats();
    }
  }, [section, loadLogInfo, loadDiag, loadUsageStats]);

  const loadThread = useCallback(
    async (id: string) => {
      try {
        const t = await (id.startsWith("fb_")
          ? invoke<FbThread>("feedback_thread_v2", { id })
          : invoke<FbThread>("feedback_thread", { id }));
        setThread(t);
        setThreadErr("");
        const lastTs = Math.max(
          Number(t?.ticket?.ts) || 0,
          Number(t?.ticket?.updated) || 0,
          ...(Array.isArray(t?.messages) ? t.messages.map((m) => Number(m.ts) || 0) : []),
        );
        onTicketRead({ id, status: t?.ticket?.status || "unknown", lastTs: lastTs || null });
      } catch (e) {
        setThreadErr(e instanceof Error ? e.message : String(e));
      }
    },
    [onTicketRead],
  );

  useEffect(() => {
    if (section !== "feedback" || !threadOpen || !threadId) return;
    void loadThread(threadId);
    const t = window.setInterval(() => void loadThread(threadId), 20000);
    return () => window.clearInterval(t);
  }, [section, threadOpen, threadId, loadThread]);

  useEffect(() => {
    const h = (e: KeyboardEvent) => {
      if (e.key === "Escape" && !e.isComposing) requestClose();
    };
    window.addEventListener("keydown", h);
    return () => window.removeEventListener("keydown", h);
  }, [requestClose]);

  const openThread = (id: string) => {
    setThreadId(id);
    setThread(null);
    setThreadErr("");
    setReply("");
    setSection("feedback");
    setThreadOpen(true);
  };

  const backToTickets = () => {
    setThreadOpen(false);
    setFbTab("tickets");
  };

  const submit = async () => {
    const text = msg.trim();
    if (text.length < 5 || submitting) return;
    setSubmitting(true);
    setSubmitErr("");
    try {
      if (cSession && cSession !== "loading") {
        const imageIds: string[] = [];
        for (const img of attached) {
          const up = await uploadImage(img.preparedId, "feedback");
          imageIds.push(up.id);
        }
        const r = await invoke<{ id: string }>("feedback_submit_v2", {
          message: text,
          contact: contact.trim() || undefined,
          includeLog,
          page: page || undefined,
          imageIds: imageIds.length > 0 ? imageIds : undefined,
        });
        setMsg("");
        setContact("");
        setAttached([]);
        void loadV2Items();
        openThread(r.id);
        return;
      }
      const r = await invoke<{ id: string }>("feedback_submit", {
        message: text,
        contact: contact.trim() || undefined,
        includeLog,
        page: page || undefined,
      });
      setMsg("");
      setContact("");
      void refreshList();
      openThread(r.id);
    } catch (e) {
      setSubmitErr(e instanceof Error ? e.message : String(e));
    } finally {
      setSubmitting(false);
    }
  };

  const sendReply = async () => {
    const text = reply.trim();
    if (!text || sending || !threadId) return;
    setSending(true);
    setThreadErr("");
    try {
      if (threadId.startsWith("fb_")) {
        await invoke("feedback_reply_v2", { id: threadId, text });
      } else {
        await invoke("feedback_reply", { id: threadId, text });
      }
      setReply("");
      setThread((prev) =>
        prev
          ? {
              ...prev,
              messages: [...prev.messages, { ts: Math.floor(Date.now() / 1000), role: "user", text }],
            }
          : prev,
      );
      await loadThread(threadId);
      void refreshList();
    } catch (e) {
      setThreadErr(e instanceof Error ? e.message : String(e));
    } finally {
      setSending(false);
    }
  };

  const copyId = async () => {
    try {
      await navigator.clipboard.writeText(threadId);
      setCopyNote("已复制");
    } catch {
      setCopyNote("复制失败");
    }
    window.setTimeout(() => setCopyNote(""), 1500);
  };

  const copyLog = async () => {
    setToolErr("");
    setToolNote("");
    try {
      const r = await invoke<{ text: string; bytes: number }>("feedback_read_log", {});
      if (!r?.text) {
        setToolNote("日志为空或尚未生成");
        return;
      }
      await navigator.clipboard.writeText(r.text);
      setToolNote(`已复制脱敏日志（${fmtSize(r.bytes)}）`);
    } catch (e) {
      setToolErr(e instanceof Error ? e.message : String(e));
    }
  };

  const copyDiag = async () => {
    if (!diagText) return;
    try {
      await navigator.clipboard.writeText(diagText);
      setToolNote("诊断信息已复制");
    } catch {
      setToolErr("复制失败");
    }
  };

  const refreshDiag = () => {
    void loadLogInfo();
    void loadDiag();
    void loadUsageStats();
  };

  const ticketStatus = thread?.ticket?.status ?? "";
  const origMsg = thread?.ticket?.message ?? "";
  const msgs = thread
    ? thread.messages.filter((m, i) => !(i === 0 && m.role === "user" && m.text === origMsg))
    : [];
  const canSubmit = msg.trim().length >= 5 && !submitting;

  return createPortal(
    <div className={`ddet-mask${closing ? " fbx-closing" : ""}`} onClick={requestClose}>
      <div className="ddet fbx-card" role="dialog" aria-modal="true" aria-label="反馈与诊断" onClick={(e) => e.stopPropagation()}>
        <button className="ddet-close fbx-close" title="关闭（Esc）" aria-label="关闭反馈面板" onClick={requestClose}>
          <IcoXL size={15} strokeWidth={1.8} />
        </button>

        <header className="fbx-hd">
          <span className="fbx-brand-ico" aria-hidden="true">
            <IcoLifeBuoy size={19} strokeWidth={1.9} />
          </span>
          <div className="fbx-hd-txt">
            <h2 className="fbx-title">反馈与诊断</h2>
            <p className="fbx-subtitle">提交问题、跟踪工单进展，或复制脱敏日志协助排查</p>
          </div>
        </header>

        <nav className="fbx-nav" role="group" aria-label="反馈面板分区">
          <button
            type="button"
            className={`fbx-nav-btn${section === "feedback" ? " is-active" : ""}`}
            aria-pressed={section === "feedback"}
            onClick={() => setSection("feedback")}
          >
            <IcoNewFb size={17} strokeWidth={1.9} aria-hidden="true" />
            <span className="fbx-nav-txt">
              <b>反馈</b>
              <small>提交问题与工单进度</small>
            </span>
          </button>
          <button
            type="button"
            className={`fbx-nav-btn${section === "diag" ? " is-active" : ""}`}
            aria-pressed={section === "diag"}
            onClick={() => setSection("diag")}
          >
            <IcoActivity size={17} strokeWidth={1.9} aria-hidden="true" />
            <span className="fbx-nav-txt">
              <b>日志与诊断</b>
              <small>匿名统计与运行信息</small>
            </span>
          </button>
        </nav>

        <div className="ddet-body fbx-body">
          {section === "feedback" && !threadOpen && (
            <div className="fbx-fb">
              <div className="fbx-subbar">
                <div className="fbx-tabs" role="group" aria-label="反馈视图">
                  <button
                    type="button"
                    className={`fbx-tab${fbTab === "tickets" ? " is-active" : ""}`}
                    aria-pressed={fbTab === "tickets"}
                    onClick={() => setFbTab("tickets")}
                  >
                    我的工单{items ? ` (${items.length})` : ""}
                  </button>
                  <button
                    type="button"
                    className={`fbx-tab${fbTab === "new" ? " is-active" : ""}`}
                    aria-pressed={fbTab === "new"}
                    onClick={() => {
                      setSubmitErr("");
                      setFbTab("new");
                    }}
                  >
                    新建反馈
                  </button>
                </div>
                <div className="fbx-subbar-actions">
                  <a
                    className="fbx-btn subtle"
                    href={QQ_GROUP_URL}
                    target="_blank"
                    rel="noreferrer"
                    title="加入 QQ 交流群"
                    onClick={(e) => {
                      e.preventDefault();
                      void openExternal(QQ_GROUP_URL);
                    }}
                  >
                    <IcoExt size={13} aria-hidden="true" />
                    加入 Q 群
                  </a>
                  {fbTab === "tickets" && (
                    <button
                      type="button"
                      className="fbx-btn subtle"
                      onClick={() => {
                        void refreshList();
                        if (cSession && cSession !== "loading") void loadV2Items();
                      }}
                      disabled={items === null}
                      title="刷新工单"
                    >
                      <IcoRefresh size={13} aria-hidden="true" />
                      刷新
                    </button>
                  )}
                </div>
              </div>

              {fbTab === "tickets" ? (
                <>
                  {cSession && cSession !== "loading" && (
                    <div className="fbx-v2wrap">
                      <div className="fbx-v2head">
                        <span className="fbx-chip">社区账号工单</span>
                        <button type="button" className="fbx-linkbtn" onClick={() => void loadV2Items()}>
                          刷新
                        </button>
                      </div>
                      {v2Err && (
                        <div className="fbx-note err" role="alert">
                          <span>{v2Err}</span>
                          <button type="button" className="fbx-linkbtn" onClick={() => void loadV2Items()}>
                            重试
                          </button>
                        </div>
                      )}
                      {v2Items && v2Items.length === 0 && (
                        <p className="fbx-v2empty">登录后提交的工单会显示在这里（支持附图）</p>
                      )}
                      {v2Items && v2Items.length > 0 && (
                        <div className="fbx-list">
                          {v2Items.map((it) => (
                            <button
                              type="button"
                              key={it.id}
                              className="fbx-row"
                              onClick={() => openThread(it.id)}
                              aria-label={it.title || "无标题工单"}
                            >
                              <span className="fbx-row-main">
                                <span className="fbx-row-title">{it.title || "（无标题）"}</span>
                                <span className="fbx-row-metatext">
                                  提交 {fmtTs(it.createdAt)}
                                  {it.updatedAt > it.createdAt ? `  更新 ${fmtTs(it.updatedAt)}` : ""}
                                  {it.imageCount > 0 ? `  ${it.imageCount} 张附图` : ""}
                                </span>
                              </span>
                              <span className={`fbx-badge ${badgeCls(it.status)}`}>
                                {statusText(it.status)}
                              </span>
                            </button>
                          ))}
                        </div>
                      )}
                    </div>
                  )}

                  {listErr && items && items.length > 0 && (
                    <div className="fbx-note err" role="alert">
                      <span>{listErr}</span>
                      <button type="button" className="fbx-linkbtn" onClick={() => void refreshList()}>
                        重试
                      </button>
                    </div>
                  )}

                  <div className="fbx-list">
                    {items === null ? (
                      <div className="fbx-state">
                        <span className="fbx-spinner" aria-hidden="true" />
                        <p className="fbx-state-title">正在加载工单…</p>
                      </div>
                    ) : items.length === 0 ? (
                      listErr ? (
                        <div className="fbx-state">
                          <span className="fbx-state-ico" aria-hidden="true">
                            <IcoInbox size={22} strokeWidth={1.6} />
                          </span>
                          <p className="fbx-state-title">工单列表加载失败</p>
                          <p className="fbx-state-txt">{listErr}</p>
                          <button type="button" className="fbx-btn" onClick={() => void refreshList()}>
                            <IcoRefresh size={14} aria-hidden="true" />
                            重试
                          </button>
                        </div>
                      ) : (
                        <div className="fbx-state">
                          <span className="fbx-state-ico" aria-hidden="true">
                            <IcoInbox size={22} strokeWidth={1.6} />
                          </span>
                          <p className="fbx-state-title">还没有反馈记录</p>
                          <p className="fbx-state-txt">
                            提交后会生成可追踪工单并同步至官网后台，官方回复会在这里显示。
                          </p>
                          <button
                            type="button"
                            className="fbx-btn primary"
                            onClick={() => {
                              setSubmitErr("");
                              setFbTab("new");
                            }}
                          >
                            <IcoNewFb size={14} aria-hidden="true" />
                            写第一条反馈
                          </button>
                        </div>
                      )
                    ) : (
                      items.map((it) => {
                        const u = unread[it.id];
                        return (
                          <button
                            type="button"
                            key={it.id}
                            className={`fbx-row${u ? " is-unread" : ""}`}
                            onClick={() => openThread(it.id)}
                            aria-label={`${it.title || "无标题工单"}${u ? "（有更新）" : ""}`}
                          >
                            <span className="fbx-row-main">
                              <span className="fbx-row-title">{it.title || "（无标题）"}</span>
                              <span className="fbx-row-meta">
                                <span className="fbx-row-metatext">
                                  提交 {fmtTs(it.ts)}
                                  {it.lastTs ? `  最后回复 ${fmtTs(it.lastTs)}` : ""}
                                </span>
                                <span className={`fbx-badge ${badgeCls(it.status)}`}>
                                  {statusText(it.status)}
                                </span>
                              </span>
                            </span>
                            <span className="fbx-row-side">
                              {u?.newReply && <span className="fbx-tag new">有新回复</span>}
                              {u?.statusChanged && <span className="fbx-tag status">状态已更新</span>}
                            </span>
                          </button>
                        );
                      })
                    )}
                  </div>
                </>
              ) : (
                <div className="fbx-form">
                  <div className="fbx-form-scroll">
                    <section className="fbx-pane">
                      <div className="fbx-pane-hd">
                        <h3 className="fbx-pane-h">提交新反馈</h3>
                        <span className="fbx-chip">
                          {cSession && cSession !== "loading" ? "社区账号工单" : "匿名工单"}
                        </span>
                      </div>

                      <label className="fbx-k" htmlFor="fbx-msg">
                        问题描述
                        <span className="fbx-req">至少 5 字</span>
                      </label>
                      <textarea
                        id="fbx-msg"
                        className="fbx-ta"
                        rows={5}
                        autoFocus
                        value={msg}
                        onChange={(e) => setMsg(e.target.value)}
                        placeholder="描述你遇到的问题或建议（越具体越好）…"
                      />
                      <div className="fbx-count">{msg.trim().length} 字</div>

                      {cSession && cSession !== "loading" && (
                        <FeedbackImages images={attached} onChange={setAttached} />
                      )}

                      <label className="fbx-k" htmlFor="fbx-contact">
                        联系方式
                        <span className="fbx-req">可选</span>
                      </label>
                      <input
                        id="fbx-contact"
                        className="fbx-input"
                        value={contact}
                        onChange={(e) => setContact(e.target.value)}
                        placeholder="邮箱 / QQ / 其他，便于回复跟进"
                      />

                      <label className="fbx-toggle-row">
                        <input
                          type="checkbox"
                          checked={includeLog}
                          onChange={(e) => setIncludeLog(e.target.checked)}
                        />
                        <span className="fbx-toggle-txt">
                          <b>附带最近服务端日志</b>
                          <small>自动脱敏后随工单提交</small>
                        </span>
                      </label>

                      <p className="fbx-hint">
                        {logInfo
                          ? `当前日志：${logInfo.exists ? fmtSize(logInfo.size) : "暂无"}（最多附带 ${fmtSize(Math.min(logInfo.maxBytes, 512 * 1024))}）`
                          : "正在读取日志信息…"}
                      </p>

                      {submitErr && (
                        <div className="fbx-note err" role="alert">
                          {submitErr}
                        </div>
                      )}
                    </section>
                  </div>
                  <div className="fbx-form-ft">
                    <button
                      type="button"
                      className="fbx-btn subtle"
                      onClick={() => setFbTab("tickets")}
                      disabled={submitting}
                    >
                      取消
                    </button>
                    <button
                      type="button"
                      className="fbx-btn primary"
                      onClick={() => void submit()}
                      disabled={!canSubmit}
                    >
                      {submitting ? (
                        <>
                          <span className="fbx-spinner sm" aria-hidden="true" />
                          提交中…
                        </>
                      ) : (
                        "提交反馈"
                      )}
                    </button>
                  </div>
                </div>
              )}
            </div>
          )}

          {section === "feedback" && threadOpen && (
            <div className="fbx-thread">
              <div className="fbx-thread-hd">
                <button type="button" className="fbx-btn subtle" onClick={backToTickets}>
                  <IcoBack size={14} aria-hidden="true" />
                  我的工单
                </button>
                <span className={`fbx-badge ${badgeCls(ticketStatus)}`}>
                  {thread ? statusText(ticketStatus) : "…"}
                </span>
                {unread[threadId]?.newReply && <span className="fbx-tag new">有新回复</span>}
                {unread[threadId]?.statusChanged && <span className="fbx-tag status">状态已更新</span>}
                {thread?.ticket?.has_log && <span className="fbx-chip">含日志</span>}
                <span className="fbx-tidwrap">
                  <button type="button" className="fbx-tid" title="点击复制工单号" onClick={() => void copyId()}>
                    {threadId}
                  </button>
                  {copyNote && <span className="fbx-copy">{copyNote}</span>}
                </span>
              </div>

              {threadErr && (
                <div className="fbx-note err" role="alert">
                  {threadErr}
                </div>
              )}

              <div className="fbx-msgs">
                {thread === null ? (
                  <div className="fbx-state">
                    {threadErr ? null : <span className="fbx-spinner" aria-hidden="true" />}
                    <p className="fbx-state-title">{threadErr ? "加载失败" : "正在加载会话…"}</p>
                    {threadErr && <p className="fbx-state-txt">每 20 秒自动重试，也可返回列表重进。</p>}
                  </div>
                ) : (
                  <>
                    <MsgBubble role="user" ts={thread.ticket.ts} text={thread.ticket.message} />
                    {msgs.map((m, i) => (
                      <MsgBubble key={`${m.ts}-${i}`} role={m.role} ts={m.ts} text={m.text} imageIds={m.imageIds} />
                    ))}
                    {msgs.length === 0 && (
                      <p className="fbx-thread-empty">暂无更多回复，处理进展会每 20 秒自动同步。</p>
                    )}
                  </>
                )}
              </div>

              <div className="fbx-reply">
                <textarea
                  className="fbx-ta fbx-reply-ta"
                  rows={2}
                  value={reply}
                  onChange={(e) => setReply(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter" && !e.shiftKey && !e.nativeEvent.isComposing) {
                      e.preventDefault();
                      void sendReply();
                    }
                  }}
                  placeholder="补充说明或回复…（Enter 发送，Shift+Enter 换行）"
                  disabled={sending}
                />
                <button
                  type="button"
                  className="fbx-btn primary fbx-send"
                  onClick={() => void sendReply()}
                  disabled={sending || !reply.trim()}
                >
                  <IcoSend size={14} aria-hidden="true" />
                  {sending ? "发送中…" : "发送"}
                </button>
              </div>
            </div>
          )}

          {section === "diag" && (
            <div className="fbx-diag-wrap">
              <div className="fbx-diag-toolbar">
                <div className="fbx-diag-heading">
                  <h3 className="fbx-pane-h">日志与诊断</h3>
                </div>
                <div className="fbx-diag-actions">
                  <button type="button" className="fbx-btn subtle" onClick={refreshDiag} disabled={diagLoading}>
                    <IcoRefresh size={13} aria-hidden="true" />
                    {diagLoading ? "刷新中…" : "刷新"}
                  </button>
                </div>
              </div>

              {toolErr && (
                <div className="fbx-note err" role="alert">
                  {toolErr}
                </div>
              )}
              {toolNote && (
                <div className="fbx-note" role="status">
                  {toolNote}
                </div>
              )}

              <div className="fbx-diag">
                <div className="fbx-diag-grid">
                  <section className="fbx-sec fbx-span2 fbx-stats-sec" aria-labelledby="fbx-stats-h">
                    <div className="fbx-sec-hd">
                      <h4 className="fbx-sec-h" id="fbx-stats-h">
                        <IcoActivity size={14} aria-hidden="true" />
                        匿名统计
                      </h4>
                      <div className="fbx-stats-side">
                        {statsAvailable && statsEnabled !== null && (
                          <span className={`fbx-chip ${statsEnabled ? "on" : "off"}`}>
                            {statsEnabled ? "已开启" : "已关闭"}
                          </span>
                        )}
                      </div>
                    </div>
                    {statsErr && (
                      <div className="fbx-note err" role="alert">
                        {statsErr}
                      </div>
                    )}
                    {statsAvailable === null ? (
                      <p className="fbx-hint">读取中…</p>
                    ) : statsAvailable ? (
                      <div className="fbx-stats-body">
                        <label className="fbx-check">
                          <input
                            type="checkbox"
                            checked={!!statsEnabled}
                            disabled={savingStats}
                            onChange={(e) => void saveStats(e.target.checked)}
                          />
                          <span>参与匿名统计</span>
                        </label>
                        <p className="fbx-hint">仅上报匿名 ID、版本号与系统类型，不含账号或媒体内容。</p>
                      </div>
                    ) : (
                      <p className="fbx-hint">当前服务暂不支持匿名统计开关。</p>
                    )}
                  </section>

                  <section className="fbx-sec fbx-span2">
                    <div className="fbx-sec-hd">
                      <h4 className="fbx-sec-h">
                        <IcoFile size={14} aria-hidden="true" />
                        服务端日志
                      </h4>
                      {logInfo?.canRead && (
                        <button
                          type="button"
                          className="fbx-btn subtle"
                          onClick={() => void copyLog()}
                          disabled={!logInfo?.exists}
                        >
                          <IcoCopy size={13} aria-hidden="true" />
                          复制脱敏日志
                        </button>
                      )}
                    </div>
                    <div className="fbx-kv">
                      <span>日志文件</span>
                      <code title={logInfo?.path || ""}>{logInfo?.path || "读取中…"}</code>
                    </div>
                    <div className="fbx-kv">
                      <span>大小</span>
                      <span>{logInfo ? (logInfo.exists ? fmtSize(logInfo.size) : "尚未生成") : "…"}</span>
                    </div>
                  </section>

                  <section className="fbx-sec fbx-span2">
                    <div className="fbx-sec-hd">
                      <h4 className="fbx-sec-h">
                        <IcoDiag size={14} aria-hidden="true" />
                        运行诊断信息
                      </h4>
                      <div className="fbx-btnrow fbx-btnrow-inline">
                        <button type="button" className="fbx-btn subtle" onClick={() => void copyDiag()} disabled={!diagText}>
                          <IcoCopy size={13} aria-hidden="true" />
                          复制
                        </button>
                      </div>
                    </div>
                    <pre className="fbx-pre">{diagText || (diagLoading ? "加载中…" : "（无诊断信息）")}</pre>
                  </section>
                </div>
              </div>
            </div>
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
}
