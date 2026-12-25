/* Telegram 频道消息流滚动、阅读位置记忆与新消息拉取交互 Hook：
 *   1. 打开 / 切回频道时：有未读定位到「未读消息」分隔条；上次停在历史位置则像素级恢复；否则直接贴底看最新。
 *   2. 浏览滚动时：实时推进已读水位与阅读锚点，持久化到 localStorage（按 accountId 隔离）。
 *   3. 增量新消息到达时：贴底浏览自动平滑跟随；翻看历史时保持原地不打断，右下角显示「回到底部 + 未读数」。
 *   4. 上滑接近顶部时：自动拉取更早历史，并通过 scrollHeight 差值锚定当前画面不跳动。
 */
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import {
  countUnreadPosts,
  isCanvasAtBottom,
  loadTgReadState,
  resolveTgInitialTarget,
  saveTgReadState,
  type TgMessageRef,
  type TgReadState,
} from "../components/community/tgReadState";

const BOTTOM_SNAP_PX = 64;
const SHOW_DOWN_BTN_PX = 120;
const AUTO_LOAD_OLDER_TOP_PX = 100;
const SAVE_DEBOUNCE_MS = 300;

export function useTgChannelScroll({
  accountId,
  active,
  posts,
  isUnfiltered,
  viewKey,
  hasMoreOlder,
  loadingMore,
  onLoadOlder,
}: {
  accountId: string;
  active: boolean;
  posts: readonly TgMessageRef[] | null;
  isUnfiltered: boolean;
  /** 筛选或搜索变化时的标识（例如 `${talkFilter}:${talkQuery.trim()}`） */
  viewKey: string;
  hasMoreOlder: boolean;
  loadingMore: boolean;
  onLoadOlder: () => Promise<void> | void;
}) {
  const canvasRef = useRef<HTMLDivElement | null>(null);
  const streamRef = useRef<HTMLDivElement | null>(null);

  const [unreadDividerPostId, setUnreadDividerPostId] = useState<string | null>(null);
  const [unreadBelowCount, setUnreadBelowCount] = useState(0);
  const [showScrollDown, setShowScrollDown] = useState(false);

  const readTsRef = useRef(0);
  const readPostIdRef = useRef<string | null>(null);
  const anchorPostIdRef = useRef<string | null>(null);
  const anchorBottomGapRef = useRef(0);
  const atBottomRef = useRef(true);

  const positionedRef = useRef(false);
  const lastActiveRef = useRef(active);
  const lastViewKeyRef = useRef(viewKey);
  const lastAccountIdRef = useRef(accountId);

  const pendingDividerScrollRef = useRef<string | null>(null);
  const prependSnapRef = useRef<{
    prevScrollHeight: number;
    prevScrollTop: number;
    oldestId: string;
  } | null>(null);
  const prevPostIdsRef = useRef<Set<string>>(new Set());
  const prevNewestTsRef = useRef(0);
  const selfPostedIdRef = useRef<string | null>(null);

  const rafScrollRef = useRef<number | null>(null);
  const saveTimerRef = useRef<number | null>(null);
  const postsRef = useRef(posts);
  postsRef.current = posts;
  // 缓存 postMap，避免每次滚动帧（rAF）都 O(N) 重建 Map
  const postMapMemo = useMemo(() => {
    const map = new Map<string, TgMessageRef>();
    if (posts) {
      for (const p of posts) map.set(p.id, p);
    }
    return map;
  }, [posts]);
  const postMapRef = useRef(postMapMemo);
  postMapRef.current = postMapMemo;
  const isUnfilteredRef = useRef(isUnfiltered);
  isUnfilteredRef.current = isUnfiltered;
  const hasMoreOlderRef = useRef(hasMoreOlder);
  hasMoreOlderRef.current = hasMoreOlder;
  const loadingMoreRef = useRef(loadingMore);
  loadingMoreRef.current = loadingMore;
  const onLoadOlderRef = useRef(onLoadOlder);
  onLoadOlderRef.current = onLoadOlder;

  const flushSave = useCallback(() => {
    if (saveTimerRef.current !== null) {
      window.clearTimeout(saveTimerRef.current);
      saveTimerRef.current = null;
    }
    if (!accountId || !isUnfilteredRef.current || !positionedRef.current) return;
    if (readTsRef.current <= 0 && !anchorPostIdRef.current) return;
    const state: TgReadState = {
      lastReadPostId: readPostIdRef.current,
      lastReadTs: readTsRef.current,
      anchorPostId: anchorPostIdRef.current,
      anchorBottomGap: Math.round(anchorBottomGapRef.current),
      atBottom: atBottomRef.current,
      updatedAt: Date.now(),
    };
    saveTgReadState(accountId, state);
  }, [accountId]);

  const scheduleSave = useCallback(() => {
    if (!accountId || !isUnfilteredRef.current) return;
    if (saveTimerRef.current !== null) {
      window.clearTimeout(saveTimerRef.current);
    }
    saveTimerRef.current = window.setTimeout(() => {
      saveTimerRef.current = null;
      flushSave();
    }, SAVE_DEBOUNCE_MS);
  }, [accountId, flushSave]);

  /** 采样当前视口：更新贴底状态、视口锚点、已读水位与右下角按钮状态 */
  const measureViewport = useCallback(
    (persist: boolean) => {
      const canvas = canvasRef.current;
      const list = postsRef.current;
      if (!canvas || !list || list.length === 0) {
        setShowScrollDown(false);
        setUnreadBelowCount(0);
        return;
      }

      const distToBottom = canvas.scrollHeight - canvas.scrollTop - canvas.clientHeight;
      const atBottom = isCanvasAtBottom(
        canvas.scrollHeight,
        canvas.scrollTop,
        canvas.clientHeight,
        BOTTOM_SNAP_PX,
      );
      atBottomRef.current = atBottom;

      if (isUnfilteredRef.current) {
        const postMap = postMapRef.current;

        if (atBottom) {
          const last = list[list.length - 1];
          anchorPostIdRef.current = last.id;
          anchorBottomGapRef.current = 0;
          if ((last.createdAt || 0) >= readTsRef.current) {
            readTsRef.current = last.createdAt || 0;
            readPostIdRef.current = last.id;
          }
        } else {
          const canvasRect = canvas.getBoundingClientRect();
          const nodes = canvas.querySelectorAll<HTMLElement>("[data-tg-post-id]");
          let bottomVisible: { id: string; bottomGap: number; createdAt: number } | null = null;
          let maxVisibleTs = readTsRef.current;
          let maxVisibleId = readPostIdRef.current;

          // 二分查找第一个底边进入视口（rect.bottom > canvasRect.top + 8）的消息节点，
          // 将长消息流滚动时的 getBoundingClientRect() 调用次数从 O(N) 降至 O(log N + 可见数)
          let lo = 0;
          let hi = nodes.length;
          while (lo < hi) {
            const mid = (lo + hi) >>> 1;
            const r = nodes[mid].getBoundingClientRect();
            if (r.bottom <= canvasRect.top + 8) lo = mid + 1;
            else hi = mid;
          }
          // 若视口上方存在已滑过消息，直接以紧邻视口上方那条（lo - 1）推进已读水位（消息按时间递增）
          if (lo > 0) {
            const prevPid = nodes[lo - 1].dataset.tgPostId;
            const prevItem = prevPid ? postMap.get(prevPid) : undefined;
            if (prevItem && (prevItem.createdAt || 0) >= maxVisibleTs) {
              maxVisibleTs = prevItem.createdAt || 0;
              maxVisibleId = prevItem.id;
            }
          }

          for (let i = lo; i < nodes.length; i += 1) {
            const el = nodes[i];
            const rect = el.getBoundingClientRect();
            // 尚未进入视口底部下方：停止往后扫
            if (rect.top >= canvasRect.bottom - 8) break;
            const pid = el.dataset.tgPostId;
            if (!pid) continue;
            const item = postMap.get(pid);
            if (!item) continue;

            if (rect.bottom <= canvasRect.bottom + 24 && (item.createdAt || 0) >= maxVisibleTs) {
              maxVisibleTs = item.createdAt || 0;
              maxVisibleId = item.id;
            }
            // 与视口相交的最后一条消息作为锚点
            if (rect.bottom > canvasRect.top + 8) {
              bottomVisible = {
                id: item.id,
                bottomGap: rect.bottom - canvasRect.bottom,
                createdAt: item.createdAt || 0,
              };
            }
          }

          if (bottomVisible) {
            anchorPostIdRef.current = bottomVisible.id;
            anchorBottomGapRef.current = bottomVisible.bottomGap;
          }
          if (maxVisibleTs > readTsRef.current) {
            readTsRef.current = maxVisibleTs;
            readPostIdRef.current = maxVisibleId;
          }
        }

        const unread = atBottom ? 0 : countUnreadPosts(list, readTsRef.current);
        setUnreadBelowCount(unread);
        setShowScrollDown(distToBottom > SHOW_DOWN_BTN_PX || unread > 0);
        if (persist) scheduleSave();
      } else {
        setUnreadBelowCount(0);
        setShowScrollDown(distToBottom > SHOW_DOWN_BTN_PX);
      }
    },
    [scheduleSave],
  );

  /** 带防跳动快照地拉取更早历史消息 */
  const requestLoadOlder = useCallback(() => {
    if (!hasMoreOlderRef.current || loadingMoreRef.current) return;
    const canvas = canvasRef.current;
    const list = postsRef.current;
    if (canvas && list && list.length > 0 && !prependSnapRef.current) {
      prependSnapRef.current = {
        prevScrollHeight: canvas.scrollHeight,
        prevScrollTop: canvas.scrollTop,
        oldestId: list[0].id,
      };
    }
    void onLoadOlderRef.current();
  }, []);

  /** 平滑滚动到底部并标记全部已读 */
  const scrollToBottom = useCallback(
    (behavior: ScrollBehavior = "smooth") => {
      const canvas = canvasRef.current;
      const list = postsRef.current;
      if (!canvas) return;
      canvas.scrollTo({ top: canvas.scrollHeight, behavior });
      atBottomRef.current = true;
      if (isUnfilteredRef.current && list && list.length > 0) {
        const last = list[list.length - 1];
        anchorPostIdRef.current = last.id;
        anchorBottomGapRef.current = 0;
        if ((last.createdAt || 0) >= readTsRef.current) {
          readTsRef.current = last.createdAt || 0;
          readPostIdRef.current = last.id;
        }
        setUnreadBelowCount(0);
        setShowScrollDown(false);
        flushSave();
      } else {
        setShowScrollDown(false);
      }
    },
    [flushSave],
  );

  /** 自己发送新消息后调用：确保平滑滚到底部 */
  const notifySelfPosted = useCallback((postId: string) => {
    selfPostedIdRef.current = postId;
  }, []);

  /** 绑定到 .tg-channel-canvas 的 onScroll */
  const handleScroll = useCallback(() => {
    if (!positionedRef.current) return;
    if (rafScrollRef.current !== null) return;
    rafScrollRef.current = window.requestAnimationFrame(() => {
      rafScrollRef.current = null;
      measureViewport(true);

      const canvas = canvasRef.current;
      if (
        canvas &&
        canvas.scrollTop <= AUTO_LOAD_OLDER_TOP_PX &&
        canvas.scrollHeight > canvas.clientHeight + 80 &&
        hasMoreOlderRef.current &&
        !loadingMoreRef.current
      ) {
        requestLoadOlder();
      }
    });
  }, [measureViewport, requestLoadOlder]);

  // 组件卸载或关闭窗口前立即落盘阅读位置
  useEffect(() => {
    const onBeforeUnload = () => flushSave();
    window.addEventListener("beforeunload", onBeforeUnload);
    return () => {
      window.removeEventListener("beforeunload", onBeforeUnload);
      if (rafScrollRef.current !== null) window.cancelAnimationFrame(rafScrollRef.current);
      flushSave();
    };
  }, [flushSave]);

  // 核心 DOM 同步：初始定位 / 切回恢复 / 更早历史防跳动补偿 / 增量新消息跟随或未读提示
  useLayoutEffect(() => {
    const accountChanged = lastAccountIdRef.current !== accountId;
    const viewChanged = lastViewKeyRef.current !== viewKey;
    const becameHidden = lastActiveRef.current && !active;
    const becameVisible = !lastActiveRef.current && active;

    if (becameHidden) {
      flushSave();
    }

    if (accountChanged || viewChanged || becameVisible) {
      positionedRef.current = false;
      pendingDividerScrollRef.current = null;
      prependSnapRef.current = null;
      if (accountChanged) {
        readTsRef.current = 0;
        readPostIdRef.current = null;
        anchorPostIdRef.current = null;
        anchorBottomGapRef.current = 0;
        setUnreadDividerPostId(null);
      }
      if (viewChanged && !isUnfiltered) {
        setUnreadDividerPostId(null);
      }
    }

    lastAccountIdRef.current = accountId;
    lastViewKeyRef.current = viewKey;
    lastActiveRef.current = active;

    const canvas = canvasRef.current;
    if (!active || !canvas) return;
    if (!posts || posts.length === 0) {
      prevPostIdsRef.current = new Set();
      prevNewestTsRef.current = 0;
      return;
    }

    // 1. 若刚刚设置了未读分隔条等待滚动：等分隔条 DOM 挂好后立刻定位
    if (pendingDividerScrollRef.current && unreadDividerPostId === pendingDividerScrollRef.current) {
      pendingDividerScrollRef.current = null;
      const dividerEl = canvas.querySelector<HTMLElement>("[data-tg-unread-divider]");
      const targetEl =
        dividerEl ??
        canvas.querySelector<HTMLElement>(`[data-tg-post-id="${CSS.escape(unreadDividerPostId)}"]`);
      if (targetEl) {
        const canvasRect = canvas.getBoundingClientRect();
        const targetRect = targetEl.getBoundingClientRect();
        canvas.scrollTop += targetRect.top - canvasRect.top - 16;
      } else {
        canvas.scrollTop = canvas.scrollHeight;
      }
      positionedRef.current = true;
      measureViewport(true);
      return;
    }

    // 2. 初始定位 / 切回视图恢复定位
    if (!positionedRef.current) {
      if (isUnfiltered) {
        const saved = loadTgReadState(accountId);
        if (saved && saved.lastReadTs > readTsRef.current) {
          readTsRef.current = saved.lastReadTs;
          readPostIdRef.current = saved.lastReadPostId;
        }
        const target = resolveTgInitialTarget(posts, saved);

        if (target.kind === "unread") {
          setUnreadDividerPostId(target.postId);
          pendingDividerScrollRef.current = target.postId;
          // 若分隔条恰好已存在（相同 postId），立即定位
          const existingDivider = canvas.querySelector<HTMLElement>("[data-tg-unread-divider]");
          if (existingDivider && unreadDividerPostId === target.postId) {
            pendingDividerScrollRef.current = null;
            const canvasRect = canvas.getBoundingClientRect();
            const targetRect = existingDivider.getBoundingClientRect();
            canvas.scrollTop += targetRect.top - canvasRect.top - 16;
            positionedRef.current = true;
            measureViewport(true);
          }
        } else if (target.kind === "anchor") {
          setUnreadDividerPostId(null);
          const anchorEl = canvas.querySelector<HTMLElement>(
            `[data-tg-post-id="${CSS.escape(target.postId)}"]`,
          );
          if (anchorEl) {
            const canvasRect = canvas.getBoundingClientRect();
            const anchorRect = anchorEl.getBoundingClientRect();
            canvas.scrollTop += anchorRect.bottom - canvasRect.bottom - target.bottomGap;
          } else {
            canvas.scrollTop = canvas.scrollHeight;
          }
          positionedRef.current = true;
          measureViewport(false);
        } else {
          setUnreadDividerPostId(null);
          canvas.scrollTop = canvas.scrollHeight;
          atBottomRef.current = true;
          positionedRef.current = true;
          measureViewport(true);
        }
      } else {
        canvas.scrollTop = canvas.scrollHeight;
        atBottomRef.current = true;
        positionedRef.current = true;
        measureViewport(false);
      }

      prevPostIdsRef.current = new Set(posts.map((p) => p.id));
      prevNewestTsRef.current = posts[posts.length - 1]?.createdAt || 0;
      return;
    }

    // 3. 顶部 prepend 更早历史消息：补偿 scrollHeight 差值保持画面纹丝不动
    const snap = prependSnapRef.current;
    if (snap && posts[0]?.id !== snap.oldestId) {
      const delta = canvas.scrollHeight - snap.prevScrollHeight;
      canvas.scrollTop = snap.prevScrollTop + Math.max(0, delta);
      prependSnapRef.current = null;
      prevPostIdsRef.current = new Set(posts.map((p) => p.id));
      return;
    }

    // 4. 检测尾部新增消息（自己刚发 / 增量同步拉到他人新消息）
    const prevIds = prevPostIdsRef.current;
    const prevNewestTs = prevNewestTsRef.current;
    const newlyArrived = posts.filter(
      (p) => !prevIds.has(p.id) && (p.createdAt || 0) >= prevNewestTs,
    );

    if (newlyArrived.length > 0) {
      const isSelfPosted =
        (selfPostedIdRef.current !== null &&
          newlyArrived.some((p) => p.id === selfPostedIdRef.current)) ||
        newlyArrived.every((p) => p.mine);

      if (isSelfPosted) {
        selfPostedIdRef.current = null;
        scrollToBottom("smooth");
      } else {
        const visibleNow =
          active && (typeof document === "undefined" || document.visibilityState === "visible");
        if (atBottomRef.current && visibleNow) {
          scrollToBottom("smooth");
        } else if (isUnfiltered) {
          const firstOther = newlyArrived.find((p) => !p.mine);
          if (firstOther) {
            setUnreadDividerPostId((cur) => cur ?? firstOther.id);
          }
          const unread = countUnreadPosts(posts, readTsRef.current);
          setUnreadBelowCount(unread);
          if (unread > 0) setShowScrollDown(true);
        }
      }
    }

    prevPostIdsRef.current = new Set(posts.map((p) => p.id));
    prevNewestTsRef.current = posts[posts.length - 1]?.createdAt || 0;
  }, [
    active,
    posts,
    isUnfiltered,
    accountId,
    viewKey,
    unreadDividerPostId,
    flushSave,
    measureViewport,
    scrollToBottom,
  ]);

  // 异步卡片/图片/表情反应渲染撑高内容时：若用户正贴底，自动保持贴底
  useEffect(() => {
    const stream = streamRef.current;
    const canvas = canvasRef.current;
    if (!active || !stream || !canvas || typeof ResizeObserver === "undefined") return;
    const ro = new ResizeObserver(() => {
      if (!positionedRef.current || prependSnapRef.current) return;
      if (atBottomRef.current) {
        canvas.scrollTop = canvas.scrollHeight;
      }
    });
    ro.observe(stream);
    return () => ro.disconnect();
  }, [active]);

  return {
    canvasRef,
    streamRef,
    unreadDividerPostId: isUnfiltered ? unreadDividerPostId : null,
    unreadBelowCount: isUnfiltered ? unreadBelowCount : 0,
    showScrollDown,
    handleScroll,
    requestLoadOlder,
    scrollToBottom,
    notifySelfPosted,
  };
}
