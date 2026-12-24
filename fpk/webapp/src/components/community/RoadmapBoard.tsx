/* 社区双栏看板单侧面板（官方计划版 / 反馈 Bug 共用）：
   · 支持三列状态展示（计划中 / 进行中 / 已完成）、点击卡片跳转至下方对应反馈帖；
   · 管理员支持：头部「+ 添加」自定义新建该分类条目，以及对已有条目就地编辑状态/备注/订选。 */
import { useState, type ReactNode } from "react";
import {
  CheckCircle2 as IcoDone,
  Clock as IcoPlanned,
  Edit3 as IcoEdit,
  Hammer as IcoWip,
  Plus as IcoPlus,
  RefreshCw as IcoRefresh,
} from "@/components/icons";
import {
  PLAN_STATUS_META,
  adminSetPostPlan,
  createPost,
  type CommunityPost,
  type PlanStatus,
  type PostPlanMeta,
} from "../../lib/community";
import { splitFeedbackTitle } from "./PostCard";
import type { FeedbackCategory } from "./PostComposer";

export type BoardColumnDef = { key: PlanStatus; title: string };

export function RoadmapBoard({
  title,
  icon,
  category,
  columns,
  itemsByCol,
  planMap,
  isAdmin,
  refreshing,
  emptyHint,
  onRefresh,
  onJumpToPost,
  onCustomCreated,
  onPlanUpdated,
}: {
  title: string;
  icon: ReactNode;
  category: FeedbackCategory;
  columns: BoardColumnDef[];
  itemsByCol: Record<PlanStatus, CommunityPost[]>;
  planMap: Record<string, PostPlanMeta>;
  isAdmin: boolean;
  refreshing: boolean;
  emptyHint: string;
  onRefresh: () => void;
  onJumpToPost: (id: string) => void;
  onCustomCreated: (post: CommunityPost, plan: PostPlanMeta) => void;
  onPlanUpdated: (postId: string, next: PostPlanMeta) => void;
}) {
  const [adding, setAdding] = useState(false);
  const [addTitle, setAddTitle] = useState("");
  const [addBody, setAddBody] = useState("");
  const [addStatus, setAddStatus] = useState<PlanStatus>("planned");
  const [addNote, setAddNote] = useState("");
  const [addBusy, setAddBusy] = useState(false);
  const [addErr, setAddErr] = useState("");

  const [editingId, setEditingId] = useState("");
  const [editStatus, setEditStatus] = useState<PlanStatus>("planned");
  const [editNote, setEditNote] = useState("");
  const [editPinned, setEditPinned] = useState(true);
  const [editBusy, setEditBusy] = useState(false);
  const [editErr, setEditErr] = useState("");

  const totalCount = columns.reduce((acc, c) => acc + (itemsByCol[c.key]?.length ?? 0), 0);

  const handleCreateCustom = async () => {
    const cleanTitle = addTitle.trim();
    if (cleanTitle.length < 2) {
      setAddErr("标题至少 2 个字");
      return;
    }
    const cleanNote = addNote.trim();
    const cleanBody = addBody.trim().length >= 3 ? addBody.trim() : `${cleanTitle}${cleanNote ? `\n${cleanNote}` : "（计划版事项）"}`;
    setAddBusy(true);
    setAddErr("");
    try {
      const res = await createPost({
        board: "feedback",
        mediaType: "tv",
        tmdbId: 0,
        workTitle: "",
        score: null,
        title: `[${category}] ${cleanTitle}`,
        body: cleanBody,
        imageIds: [],
      });
      const initialPlan: PostPlanMeta = {
        status: "planned",
        pinned: true,
        note: "",
        updatedAt: 0,
      };
      onCustomCreated(res.post, initialPlan);

      // 若设定了非默认状态或备注，需避开服务端「两次发送间隔至少 3 秒」限流后再同步 plan 元数据
      if (addStatus !== "planned" || cleanNote) {
        await new Promise((r) => window.setTimeout(r, 3200));
        const savedPlan = await adminSetPostPlan({
          postId: res.post.id,
          status: addStatus,
          pinned: true,
          note: cleanNote,
        });
        onPlanUpdated(res.post.id, savedPlan);
      }

      setAddTitle("");
      setAddBody("");
      setAddNote("");
      setAddStatus("planned");
      setAdding(false);
    } catch (e) {
      setAddErr(String(e));
    } finally {
      setAddBusy(false);
    }
  };

  const openEdit = (item: CommunityPost, pl: PostPlanMeta) => {
    setEditingId(item.id);
    setEditStatus(pl.status === "open" ? "planned" : pl.status);
    setEditNote(pl.note ?? "");
    setEditPinned(pl.pinned);
    setEditErr("");
  };

  const saveEdit = async (postId: string) => {
    if (editBusy) return;
    setEditBusy(true);
    setEditErr("");
    try {
      const saved = await adminSetPostPlan({
        postId,
        status: editStatus,
        pinned: editPinned,
        note: editNote.trim(),
      });
      onPlanUpdated(postId, saved);
      setEditingId("");
    } catch (e) {
      setEditErr(String(e));
    } finally {
      setEditBusy(false);
    }
  };

  return (
    <section className={`cv2-roadmap-box${category === "反馈Bug" ? " is-bug" : ""}`}>
      <div className="cv2-roadmap-hd">
        <div className="cv2-roadmap-title">
          {icon}
          <h3>{title}</h3>
          <span className="cv2-rm-cnt">{totalCount}</span>
        </div>
        <div className="cv2-roadmap-acts">
          {isAdmin && (
            <button
              type="button"
              className="dhub-btn-ghost"
              onClick={() => {
                setAdding((v) => !v);
                setAddErr("");
              }}
            >
              <IcoPlus size={13} />
              添加
            </button>
          )}
          <button
            type="button"
            className="dhub-btn-ghost"
            disabled={refreshing}
            onClick={onRefresh}
            title="刷新状态"
          >
            <IcoRefresh size={13} className={refreshing ? "hist-sync-spin" : ""} />
          </button>
        </div>
      </div>

      {isAdmin && adding && (
        <div className="cv2-rm-addbox">
          <input
            className="cv2-input"
            value={addTitle}
            maxLength={80}
            onChange={(e) => setAddTitle(e.target.value)}
            placeholder={`自定义${category}标题（必填，2–80 字）`}
          />
          <input
            className="cv2-input"
            value={addBody}
            maxLength={500}
            onChange={(e) => setAddBody(e.target.value)}
            placeholder="补充说明（可选，留空自动使用标题）"
          />
          <div className="cv2-rm-addrow">
            <select
              className="cv2-select"
              value={addStatus}
              onChange={(e) => setAddStatus(e.target.value as PlanStatus)}
              aria-label="初始状态"
            >
              {columns.map((c) => (
                <option key={c.key} value={c.key}>
                  {c.title}
                </option>
              ))}
            </select>
            <input
              className="cv2-input"
              value={addNote}
              maxLength={120}
              onChange={(e) => setAddNote(e.target.value)}
              placeholder="进度备注（可选）"
            />
          </div>
          {addErr && <div className="set-warn cv2-warn">{addErr}</div>}
          <div className="cv2-rm-addacts">
            <button type="button" className="cv2-btn-ghost" onClick={() => setAdding(false)}>
              取消
            </button>
            <button
              type="button"
              className="pl-solid pl-h-sm"
              disabled={addBusy}
              onClick={() => void handleCreateCustom()}
            >
              {addBusy ? "添加中…" : "确认添加"}
            </button>
          </div>
        </div>
      )}

      {totalCount === 0 ? (
        <div className="cv2-roadmap-empty">{emptyHint}</div>
      ) : (
        <div className="cv2-roadmap-cols">
          {columns.map((col) => {
            const colItems = itemsByCol[col.key] ?? [];
            return (
              <div key={col.key} className={`cv2-rm-col col-${col.key}`}>
                <div className="cv2-rm-colhd">
                  <span className="cv2-rm-colico">
                    {col.key === "planned" ? (
                      <IcoPlanned size={13} />
                    ) : col.key === "in_progress" ? (
                      <IcoWip size={13} />
                    ) : (
                      <IcoDone size={13} />
                    )}
                  </span>
                  <b>{col.title}</b>
                  <span className="cv2-rm-cnt">{colItems.length}</span>
                </div>
                <div className="cv2-rm-cards">
                  {colItems.length === 0 ? (
                    <div className="cv2-rm-colempty">暂无</div>
                  ) : (
                    colItems.map((item) => {
                      const { cleanTitle } = splitFeedbackTitle(item.title);
                      const pl = planMap[item.id] ?? {
                        status: col.key,
                        pinned: true,
                        note: "",
                        updatedAt: 0,
                      };
                      const isEditing = editingId === item.id;
                      if (isEditing) {
                        return (
                          <div key={item.id} className="cv2-rm-editcard">
                            <div className="cv2-rm-cardtitle">
                              {cleanTitle || (item.body ?? "").slice(0, 42)}
                            </div>
                            <select
                              className="cv2-select"
                              value={editStatus}
                              onChange={(e) => setEditStatus(e.target.value as PlanStatus)}
                            >
                              {PLAN_STATUS_META.filter((s) => s.key !== "open").map((s) => (
                                <option key={s.key} value={s.key}>
                                  {s.label}
                                </option>
                              ))}
                            </select>
                            <input
                              className="cv2-input"
                              value={editNote}
                              maxLength={120}
                              onChange={(e) => setEditNote(e.target.value)}
                              placeholder="进度备注…"
                            />
                            <label className="cv2-rm-pinchk">
                              <input
                                type="checkbox"
                                checked={editPinned}
                                onChange={(e) => setEditPinned(e.target.checked)}
                              />
                              <span>保留在看板中</span>
                            </label>
                            {editErr && <div className="dhub-err-inline">{editErr}</div>}
                            <div className="cv2-rm-editacts">
                              <button
                                type="button"
                                className="cv2-btn-ghost"
                                onClick={() => setEditingId("")}
                              >
                                取消
                              </button>
                              <button
                                type="button"
                                className="pl-solid pl-h-sm"
                                disabled={editBusy}
                                onClick={() => void saveEdit(item.id)}
                              >
                                {editBusy ? "保存中" : "保存"}
                              </button>
                            </div>
                          </div>
                        );
                      }
                      return (
                        <div
                          key={item.id}
                          className="cv2-rm-card"
                          role="button"
                          tabIndex={0}
                          onClick={() => onJumpToPost(item.id)}
                          onKeyDown={(e) => {
                            if (e.key === "Enter" || e.key === " ") {
                              e.preventDefault();
                              onJumpToPost(item.id);
                            }
                          }}
                        >
                          <div className="cv2-rm-cardtop">
                            <span className="cv2-post-time">@{item.nick}</span>
                            {isAdmin && (
                              <button
                                type="button"
                                className="cv2-rm-editbtn"
                                title="编辑计划状态与备注"
                                onClick={(e) => {
                                  e.stopPropagation();
                                  openEdit(item, pl);
                                }}
                              >
                                <IcoEdit size={12} />
                              </button>
                            )}
                          </div>
                          <div className="cv2-rm-cardtitle">
                            {cleanTitle || (item.body ?? "").slice(0, 42)}
                          </div>
                          {pl.note && <div className="cv2-rm-cardnote">{pl.note}</div>}
                        </div>
                      );
                    })
                  )}
                </div>
              </div>
            );
          })}
        </div>
      )}
    </section>
  );
}
