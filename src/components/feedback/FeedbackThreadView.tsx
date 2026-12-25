/* 反馈分区详情层：工单会话消息流、私有附图懒加载、20s 轮询与回复输入框 */
import { useCallback, useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { ArrowLeft as IcoBack, Send as IcoSend } from "@/components/icons";
import type { FbUnreadInfo } from "../../lib/feedbackUnread";
import { feedbackImageData } from "../../lib/community";
import { badgeCls, fmtTs, statusText, type FbThread } from "./feedbackShared";

function TicketMsgImages({ ids }: { ids: string[] }) {
  const [urls, setUrls] = useState<Record<string, string>>({});
  const key = ids.join(",");
  useEffect(() => {
    let alive = true;
    for (const id of ids) {
      feedbackImageData(id)
        .then((r) => {
          if (alive) setUrls((prev) => (prev[id] === r.dataUrl ? prev : { ...prev, [id]: r.dataUrl }));
        })
        .catch(() => {
          if (alive) setUrls((prev) => (prev[id] === "" ? prev : { ...prev, [id]: "" }));
        });
    }
    return () => {
      alive = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key]);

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

function MsgBubble({
  role,
  ts,
  text,
  imageIds,
}: {
  role: string;
  ts: number;
  text: string;
  imageIds?: string[];
}) {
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

export function FeedbackThreadView({
  threadId,
  unreadInfo,
  onBack,
  onTicketRead,
  refreshList,
}: {
  threadId: string;
  unreadInfo?: FbUnreadInfo;
  onBack: () => void;
  onTicketRead: (t: { id: string; status: string; lastTs: number | null }) => void;
  refreshList: () => Promise<void>;
}) {
  const [thread, setThread] = useState<FbThread | null>(null);
  const [threadErr, setThreadErr] = useState("");
  const [reply, setReply] = useState("");
  const [sending, setSending] = useState(false);
  const [copyNote, setCopyNote] = useState("");

  const mountedRef = useRef(true);
  const activeIdRef = useRef(threadId);
  const copyTimer = useRef<number | null>(null);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      if (copyTimer.current !== null) window.clearTimeout(copyTimer.current);
    };
  }, []);

  // 切换工单时重置状态并更新世代引用，防止慢响应跨工单串写
  useEffect(() => {
    activeIdRef.current = threadId;
    setThread(null);
    setThreadErr("");
    setReply("");
  }, [threadId]);

  const loadThread = useCallback(
    async (id: string) => {
      try {
        const t = await (id.startsWith("fb_")
          ? invoke<FbThread>("feedback_thread_v2", { id })
          : invoke<FbThread>("feedback_thread", { id }));
        if (!mountedRef.current || activeIdRef.current !== id) return;
        setThread(t);
        setThreadErr("");
        const lastTs = Math.max(
          Number(t?.ticket?.ts) || 0,
          Number(t?.ticket?.updated) || 0,
          ...(Array.isArray(t?.messages) ? t.messages.map((m) => Number(m.ts) || 0) : []),
        );
        onTicketRead({ id, status: t?.ticket?.status || "unknown", lastTs: lastTs || null });
      } catch (e) {
        if (!mountedRef.current || activeIdRef.current !== id) return;
        setThreadErr(String(e));
      }
    },
    [onTicketRead],
  );

  // 打开期间每 20s 轮询（隐藏窗口自动暂停；切回可见立刻补拉一次）
  useEffect(() => {
    if (!threadId) return;
    void loadThread(threadId);
    const t = window.setInterval(() => {
      if (document.hidden) return;
      void loadThread(threadId);
    }, 20000);
    const onVis = () => {
      if (!document.hidden) void loadThread(threadId);
    };
    document.addEventListener("visibilitychange", onVis);
    return () => {
      window.clearInterval(t);
      document.removeEventListener("visibilitychange", onVis);
    };
  }, [threadId, loadThread]);

  const sendReply = async () => {
    const text = reply.trim();
    const targetId = threadId;
    if (!text || sending || !targetId) return;
    setSending(true);
    setThreadErr("");
    try {
      if (targetId.startsWith("fb_")) {
        await invoke("feedback_reply_v2", { id: targetId, text });
      } else {
        await invoke("feedback_reply", { id: targetId, text });
      }
      if (!mountedRef.current || activeIdRef.current !== targetId) return;
      setReply("");
      setThread((prev) =>
        prev
          ? {
              ...prev,
              messages: [
                ...prev.messages,
                { ts: Math.floor(Date.now() / 1000), role: "user", text },
              ],
            }
          : prev,
      );
      await loadThread(targetId);
      void refreshList();
    } catch (e) {
      if (mountedRef.current && activeIdRef.current === targetId) setThreadErr(String(e));
    } finally {
      if (mountedRef.current) setSending(false);
    }
  };

  const copyId = async () => {
    try {
      await navigator.clipboard.writeText(threadId);
      setCopyNote("已复制");
    } catch {
      setCopyNote("复制失败");
    }
    if (copyTimer.current !== null) window.clearTimeout(copyTimer.current);
    copyTimer.current = window.setTimeout(() => {
      copyTimer.current = null;
      if (mountedRef.current) setCopyNote("");
    }, 1500);
  };

  const ticketStatus = thread?.ticket?.status ?? "";
  const origMsg = thread?.ticket?.message ?? "";
  const msgs = thread
    ? thread.messages.filter((m, i) => !(i === 0 && m.role === "user" && m.text === origMsg))
    : [];

  return (
    <div className="fbx-thread">
      <div className="fbx-thread-hd">
        <button className="fbx-btn subtle" onClick={onBack}>
          <IcoBack size={14} aria-hidden="true" />
          我的工单
        </button>
        <span className={`fbx-badge ${badgeCls(ticketStatus)}`}>
          {thread ? statusText(ticketStatus) : "…"}
        </span>
        {unreadInfo?.newReply && <span className="fbx-tag new">有新回复</span>}
        {unreadInfo?.statusChanged && <span className="fbx-tag status">状态已更新</span>}
        {thread?.ticket?.has_log && <span className="fbx-chip">含日志</span>}
        <span className="fbx-tidwrap">
          <button className="fbx-tid" title="点击复制工单号" onClick={() => void copyId()}>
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
            {threadErr && (
              <p className="fbx-state-txt">每 20 秒自动重试，也可稍后返回列表重进。</p>
            )}
          </div>
        ) : (
          <>
            <MsgBubble role="user" ts={thread.ticket.ts} text={thread.ticket.message} />
            {msgs.map((m, i) => (
              <MsgBubble
                key={`${m.ts}-${i}`}
                role={m.role}
                ts={m.ts}
                text={m.text}
                imageIds={m.imageIds}
              />
            ))}
            {msgs.length === 0 && (
              <p className="fbx-thread-empty">
                暂无更多回复，处理进展会在这里同步（每 20 秒自动刷新）。
              </p>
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
          className="fbx-btn primary fbx-send"
          onClick={() => void sendReply()}
          disabled={sending || !reply.trim()}
        >
          <IcoSend size={14} aria-hidden="true" />
          {sending ? "发送中…" : "发送"}
        </button>
      </div>
    </div>
  );
}
