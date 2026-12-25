/* 反馈分区：工单列表（社区 v2 + 匿名 v1）与新建反馈表单 */
import { useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  ExternalLink as IcoExt,
  Inbox as IcoInbox,
  MessageSquarePlus as IcoNewFb,
  RefreshCw as IcoRefresh,
} from "@/components/icons";
import { fmtSize } from "../../lib/format";
import type { FbListItem, FbUnreadInfo } from "../../lib/feedbackUnread";
import {
  uploadImage,
  type CommunitySession,
  type Fb2Item,
  type PreparedImage,
} from "../../lib/community";
import { FeedbackImages } from "./FeedbackImages";
import {
  QQ_GROUP_URL,
  badgeCls,
  fmtTs,
  openExternal,
  statusText,
  type LogInfo,
} from "./feedbackShared";

export function FeedbackTicketsTab({
  fbTab,
  onChangeTab,
  page,
  items,
  listErr,
  refreshList,
  unread,
  cSession,
  v2Items,
  v2Err,
  loadV2Items,
  onOpenThread,
}: {
  fbTab: "tickets" | "new";
  onChangeTab: (tab: "tickets" | "new") => void;
  page?: string;
  items: FbListItem[] | null;
  listErr: string;
  refreshList: () => Promise<void>;
  unread: Record<string, FbUnreadInfo>;
  cSession: CommunitySession | null | "loading";
  v2Items: Fb2Item[] | null;
  v2Err: string;
  loadV2Items: () => Promise<void>;
  onOpenThread: (id: string) => void;
}) {
  const mountedRef = useRef(true);
  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const [msg, setMsg] = useState("");
  const [contact, setContact] = useState("");
  const [includeLog, setIncludeLog] = useState(true);
  const [submitting, setSubmitting] = useState(false);
  const [submitErr, setSubmitErr] = useState("");
  const [attached, setAttached] = useState<PreparedImage[]>([]);
  const [logInfo, setLogInfo] = useState<LogInfo | null>(null);

  // 首次进入工单列表时补拉一次
  useEffect(() => {
    if (fbTab === "tickets" && items === null) {
      void refreshList();
    }
  }, [fbTab, items, refreshList]);

  // 切到新建反馈时才按需读取一次日志大小提示
  useEffect(() => {
    if (fbTab !== "new" || logInfo !== null) return;
    let alive = true;
    void invoke<LogInfo>("feedback_log_info")
      .then((r) => {
        if (alive) setLogInfo(r);
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, [fbTab, logInfo]);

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
        if (!mountedRef.current) return;
        setMsg("");
        setContact("");
        setAttached([]);
        void loadV2Items();
        onOpenThread(r.id);
        return;
      }
      const r = await invoke<{ id: string }>("feedback_submit", {
        message: text,
        contact: contact.trim() || undefined,
        includeLog,
        page: page || undefined,
      });
      if (!mountedRef.current) return;
      setMsg("");
      setContact("");
      void refreshList();
      onOpenThread(r.id);
    } catch (e) {
      if (mountedRef.current) setSubmitErr(String(e));
    } finally {
      if (mountedRef.current) setSubmitting(false);
    }
  };

  const canSubmit = msg.trim().length >= 5 && !submitting;

  return (
    <div className="fbx-fb">
      <div className="fbx-subbar">
        <div className="fbx-tabs" role="group" aria-label="反馈视图">
          <button
            className={`fbx-tab${fbTab === "tickets" ? " is-active" : ""}`}
            aria-pressed={fbTab === "tickets"}
            onClick={() => onChangeTab("tickets")}
          >
            我的工单{items ? ` (${items.length})` : ""}
          </button>
          <button
            className={`fbx-tab${fbTab === "new" ? " is-active" : ""}`}
            aria-pressed={fbTab === "new"}
            onClick={() => {
              setSubmitErr("");
              onChangeTab("new");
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
              className="fbx-btn subtle"
              onClick={() => void refreshList()}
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
                <button className="fbx-linkbtn" onClick={() => void loadV2Items()}>
                  刷新
                </button>
              </div>
              {v2Err && (
                <div className="fbx-note err" role="alert">
                  <span>{v2Err}</span>
                  <button className="fbx-linkbtn" onClick={() => void loadV2Items()}>
                    重试
                  </button>
                </div>
              )}
              {v2Items && v2Items.length === 0 && (
                <p className="fbx-v2empty">登录后提交的工单会显示在这里（可附图）</p>
              )}
              {v2Items && v2Items.length > 0 && (
                <div className="fbx-list">
                  {v2Items.map((it) => (
                    <button
                      key={it.id}
                      className="fbx-row"
                      onClick={() => onOpenThread(it.id)}
                      aria-label={it.title || "无标题工单"}
                    >
                      <span className="fbx-row-main">
                        <span className="fbx-row-title">{it.title || "（无标题）"}</span>
                        <span className="fbx-row-metatext">
                          提交 {fmtTs(it.createdAt)}
                          {it.updatedAt > it.createdAt
                            ? ` · 最后更新 ${fmtTs(it.updatedAt)}`
                            : ""}
                          {it.imageCount > 0 ? ` · ${it.imageCount} 张附图` : ""}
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
              <button className="fbx-linkbtn" onClick={() => void refreshList()}>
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
                  <button className="fbx-btn" onClick={() => void refreshList()}>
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
                    遇到问题或有建议？提交后会生成一个可追踪的工单，处理进展会在这里同步。
                  </p>
                  <button
                    className="fbx-btn primary"
                    onClick={() => {
                      setSubmitErr("");
                      onChangeTab("new");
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
                    key={it.id}
                    className={`fbx-row${u ? " is-unread" : ""}`}
                    onClick={() => onOpenThread(it.id)}
                    aria-label={`${it.title || "无标题工单"}${u ? "（有更新）" : ""}`}
                  >
                    <span className="fbx-row-main">
                      <span className="fbx-row-title">{it.title || "（无标题）"}</span>
                      <span className="fbx-row-meta">
                        <span className="fbx-row-metatext">
                          提交 {fmtTs(it.ts)}
                          {it.lastTs ? ` · 最后回复 ${fmtTs(it.lastTs)}` : ""}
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
                <span className="fbx-chip">匿名提交 · 可追踪</span>
              </div>

              <label className="fbx-k" htmlFor="fbx-msg">
                问题描述
                <span className="fbx-req">必填 · 至少 5 字</span>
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
                  <b>附带最近日志</b>
                  <small>自动脱敏后随工单提交</small>
                </span>
              </label>

              <p className="fbx-hint">
                日志会先脱敏（账号 / token / 密码 / 手机号 / 邮箱 / 本机用户名），保留 NAS
                地址与域名便于排查。
              </p>
              <p className="fbx-hint">
                {logInfo
                  ? `当前日志：${fmtSize(logInfo.size)}（最多附带最近 ${fmtSize(
                      Math.min(logInfo.maxBytes, 512 * 1024),
                    )}）`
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
              style={{
                display: "inline-flex",
                alignItems: "center",
                justifyContent: "center",
                alignSelf: "center",
                boxSizing: "border-box",
                height: 34,
                minHeight: 34,
                padding: "0 16px",
                margin: 0,
                lineHeight: 1,
                fontSize: "var(--fs-ctl)",
              }}
              onClick={() => onChangeTab("tickets")}
              disabled={submitting}
            >
              取消
            </button>
            <button
              type="button"
              className="fbx-btn primary"
              style={{
                display: "inline-flex",
                alignItems: "center",
                justifyContent: "center",
                alignSelf: "center",
                boxSizing: "border-box",
                height: 34,
                minHeight: 34,
                padding: "0 16px",
                margin: 0,
                lineHeight: 1,
                fontSize: "var(--fs-ctl)",
              }}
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
  );
}
