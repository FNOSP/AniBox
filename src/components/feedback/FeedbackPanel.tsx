/* [lc-1599] 应用内反馈与诊断面板主外壳：
   负责 Portal 遮罩、关闭退场动画、Esc 快捷键与双分区导航，
   具体业务按需挂载至 FeedbackTicketsTab / FeedbackThreadView / FeedbackDiagTab。 */
import "../../styles/33-feedback.css";
import { useCallback, useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { invoke } from "@tauri-apps/api/core";
import {
  Activity as IcoActivity,
  LifeBuoy as IcoLifeBuoy,
  MessageSquarePlus as IcoNewFb,
  X as IcoXL,
} from "@/components/icons";
import type { FbListItem, FbUnreadInfo } from "../../lib/feedbackUnread";
import { fetchSession, type CommunitySession, type Fb2Item } from "../../lib/community";
import { FeedbackDiagTab } from "./FeedbackDiagTab";
import { FeedbackThreadView } from "./FeedbackThreadView";
import { FeedbackTicketsTab } from "./FeedbackTicketsTab";
import { CLOSE_ANIM_MS, prefersReducedMotion } from "./feedbackShared";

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
  const mountedRef = useRef(true);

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

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      if (closeTimer.current !== null) window.clearTimeout(closeTimer.current);
    };
  }, []);

  useEffect(() => {
    const h = (e: KeyboardEvent) => {
      if (e.key === "Escape" && !e.isComposing) requestClose();
    };
    window.addEventListener("keydown", h);
    return () => window.removeEventListener("keydown", h);
  }, [requestClose]);

  const [section, setSection] = useState<"feedback" | "diag">("feedback");
  const [fbTab, setFbTab] = useState<"tickets" | "new">("tickets");
  const [threadOpen, setThreadOpen] = useState(false);
  const [threadId, setThreadId] = useState("");

  // 社区账号登录态与 v2 工单列表（跨标签页保留）
  const [cSession, setCSession] = useState<CommunitySession | null | "loading">("loading");
  const [v2Items, setV2Items] = useState<Fb2Item[] | null>(null);
  const [v2Err, setV2Err] = useState("");

  const loadV2Items = useCallback(async () => {
    try {
      const r = await invoke<{ items: Fb2Item[] }>("feedback_mine_v2");
      if (!mountedRef.current) return;
      setV2Items(r?.items ?? []);
      setV2Err("");
    } catch (e) {
      if (!mountedRef.current) return;
      setV2Err(String(e));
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

  const openThread = useCallback((id: string) => {
    setThreadId(id);
    setSection("feedback");
    setThreadOpen(true);
  }, []);

  const backToTickets = useCallback(() => {
    setThreadOpen(false);
    setFbTab("tickets");
  }, []);

  return createPortal(
    <div className={`ddet-mask${closing ? " fbx-closing" : ""}`} onClick={requestClose}>
      <div className="ddet fbx-card" onClick={(e) => e.stopPropagation()}>
        <button
          className="ddet-close fbx-close"
          title="关闭（Esc）"
          aria-label="关闭反馈面板"
          onClick={requestClose}
        >
          <IcoXL size={15} strokeWidth={1.8} />
        </button>

        <header className="fbx-hd">
          <span className="fbx-brand-ico" aria-hidden="true">
            <IcoLifeBuoy size={19} strokeWidth={1.9} />
          </span>
          <div className="fbx-hd-txt">
            <h2 className="fbx-title">反馈与诊断</h2>
            <p className="fbx-subtitle">提交问题、跟踪工单，或导出脱敏日志协助排查</p>
          </div>
        </header>

        <nav className="fbx-nav" role="group" aria-label="反馈面板分区">
          <button
            className={`fbx-nav-btn${section === "feedback" ? " is-active" : ""}`}
            aria-pressed={section === "feedback"}
            onClick={() => setSection("feedback")}
          >
            <IcoNewFb size={17} strokeWidth={1.9} aria-hidden="true" />
            <span className="fbx-nav-txt">
              <b>反馈</b>
              <small>提交问题 · 我的工单</small>
            </span>
          </button>
          <button
            className={`fbx-nav-btn${section === "diag" ? " is-active" : ""}`}
            aria-pressed={section === "diag"}
            onClick={() => setSection("diag")}
          >
            <IcoActivity size={17} strokeWidth={1.9} aria-hidden="true" />
            <span className="fbx-nav-txt">
              <b>日志与诊断</b>
              <small>匿名统计 · 日志文件 · 调试开关</small>
            </span>
          </button>
        </nav>

        <div className="ddet-body fbx-body">
          {section === "feedback" && !threadOpen && (
            <FeedbackTicketsTab
              fbTab={fbTab}
              onChangeTab={setFbTab}
              page={page}
              items={items}
              listErr={listErr}
              refreshList={refreshList}
              unread={unread}
              cSession={cSession}
              v2Items={v2Items}
              v2Err={v2Err}
              loadV2Items={loadV2Items}
              onOpenThread={openThread}
            />
          )}

          {section === "feedback" && threadOpen && (
            <FeedbackThreadView
              threadId={threadId}
              unreadInfo={unread[threadId]}
              onBack={backToTickets}
              onTicketRead={onTicketRead}
              refreshList={refreshList}
            />
          )}

          {section === "diag" && <FeedbackDiagTab />}
        </div>
      </div>
    </div>,
    document.body,
  );
}
