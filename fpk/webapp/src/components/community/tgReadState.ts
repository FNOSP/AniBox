/* Telegram 频道阅读位置与已读水位持久化（纯函数 + localStorage 存取）。
 *
 * 按社区账号 accountId 隔离存储：
 *   - lastReadPostId / lastReadTs：已读到的最新消息，用于判定「未读消息」分隔条与未读计数
 *   - anchorPostId / anchorBottomGap / atBottom：上次离开时的阅读位置，再次打开时无缝恢复
 */

export type TgReadState = {
  /** 已读到的最新消息 ID */
  lastReadPostId: string | null;
  /** 已读到的最新消息时间戳（ms） */
  lastReadTs: number;
  /** 上次停留视口底部可见的锚点消息 ID */
  anchorPostId: string | null;
  /** 锚点消息底边距离滚动容器底部的像素偏移（正数表示消息底边在容器底边下方） */
  anchorBottomGap: number;
  /** 上次离开时是否正停留在最底部 */
  atBottom: boolean;
  /** 最后更新时间（ms） */
  updatedAt: number;
};

export type TgMessageRef = {
  id: string;
  createdAt: number;
  mine?: boolean;
};

const STORAGE_PREFIX = "anibox.tg.readState.v1:";

export function tgReadStateKey(accountId: string): string {
  return `${STORAGE_PREFIX}${accountId || "default"}`;
}

export function loadTgReadState(accountId: string): TgReadState | null {
  if (typeof localStorage === "undefined") return null;
  try {
    const raw = localStorage.getItem(tgReadStateKey(accountId));
    if (!raw) return null;
    const obj = JSON.parse(raw) as Partial<TgReadState>;
    if (!obj || typeof obj !== "object") return null;
    const lastReadTs = typeof obj.lastReadTs === "number" && Number.isFinite(obj.lastReadTs) ? obj.lastReadTs : 0;
    const anchorBottomGap =
      typeof obj.anchorBottomGap === "number" && Number.isFinite(obj.anchorBottomGap) ? obj.anchorBottomGap : 0;
    return {
      lastReadPostId: typeof obj.lastReadPostId === "string" && obj.lastReadPostId ? obj.lastReadPostId : null,
      lastReadTs,
      anchorPostId: typeof obj.anchorPostId === "string" && obj.anchorPostId ? obj.anchorPostId : null,
      anchorBottomGap,
      atBottom: Boolean(obj.atBottom),
      updatedAt: typeof obj.updatedAt === "number" ? obj.updatedAt : 0,
    };
  } catch {
    return null;
  }
}

export function saveTgReadState(accountId: string, state: TgReadState): void {
  if (typeof localStorage === "undefined") return;
  try {
    localStorage.setItem(tgReadStateKey(accountId), JSON.stringify(state));
  } catch {
    // 忽略配额不足或隐私模式异常
  }
}

/** 找出正序消息列表中第一条未读消息（createdAt > lastReadTs 且非自己发送） */
export function findFirstUnreadPostId(
  chronological: readonly TgMessageRef[],
  lastReadTs: number,
): string | null {
  if (lastReadTs <= 0 || chronological.length === 0) return null;
  for (const item of chronological) {
    if (!item.mine && (item.createdAt || 0) > lastReadTs) {
      return item.id;
    }
  }
  return null;
}

/** 统计正序消息列表中未读消息条数（createdAt > lastReadTs 且非自己发送） */
export function countUnreadPosts(
  chronological: readonly TgMessageRef[],
  lastReadTs: number,
): number {
  if (lastReadTs <= 0 || chronological.length === 0) return 0;
  let count = 0;
  for (const item of chronological) {
    if (!item.mine && (item.createdAt || 0) > lastReadTs) {
      count += 1;
    }
  }
  return count;
}

/** 判断滚动容器是否处于贴底状态（默认 64px 容差，与 Telegram Web 一致） */
export function isCanvasAtBottom(
  scrollHeight: number,
  scrollTop: number,
  clientHeight: number,
  threshold = 64,
): boolean {
  return scrollHeight - scrollTop - clientHeight <= threshold;
}

/** 决定打开频道时的初始定位目标（完全仿照 Telegram 逻辑） */
export type TgInitialTarget =
  | { kind: "unread"; postId: string }
  | { kind: "anchor"; postId: string; bottomGap: number }
  | { kind: "bottom" };

export function resolveTgInitialTarget(
  chronological: readonly TgMessageRef[],
  saved: TgReadState | null,
): TgInitialTarget {
  if (chronological.length === 0) return { kind: "bottom" };
  if (!saved || saved.lastReadTs <= 0) {
    // 首次进入无历史阅读记录：直接定位到最新消息（底部）
    return { kind: "bottom" };
  }

  // 1. 若上次停在历史某条消息位置（非贴底）且该消息仍在列表中：优先回到上次看到的位置
  if (!saved.atBottom && saved.anchorPostId) {
    const exists = chronological.some((m) => m.id === saved.anchorPostId);
    if (exists) {
      return {
        kind: "anchor",
        postId: saved.anchorPostId,
        bottomGap: saved.anchorBottomGap,
      };
    }
  }

  // 2. 若上次在底部（或锚点已不在当前页）且存在未读新消息：定位到第一条未读消息上方分隔条
  const firstUnreadId = findFirstUnreadPostId(chronological, saved.lastReadTs);
  if (firstUnreadId) {
    return { kind: "unread", postId: firstUnreadId };
  }

  // 3. 其余情况：已读到最新，直接贴底
  return { kind: "bottom" };
}
