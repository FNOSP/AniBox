/* [community-sync] 社区消息增量同步 Hook（自适应退避 + 可见性暂停 + 聚焦即同步）。
 *
 * 目标：尽可能压低 Worker / D1 请求频率，同时保证聊天室消息传递的同步性：
 *   1. 仅在 `enabled = true`（用户正停留在社区讨论页）且窗口前台可见时运行；
 *      切走页面或最小化窗口立即暂停（0 请求）。
 *   2. 退避阶梯：15s → 30s → 60s → 120s。
 *      - 有新消息到达或自己刚发言（调用 bumpActive）→ 重置回 15s 活跃档；
 *      - 连续无新消息 → 逐级拉长到 120s 闲置档。
 *   3. 窗口从后台切回前台（visibilitychange / focus）或重新激活社区页：
 *      若距上次同步已超过 MIN_REFOCUS_GAP_MS（5s），立即做一次增量拉取并重置回活跃档。
 */
import { useCallback, useEffect, useRef } from "react";

export const SYNC_BACKOFF_MS = [15_000, 30_000, 60_000, 120_000] as const;
const MIN_REFOCUS_GAP_MS = 5_000;

export function nextBackoffStep(step: number, hasNew: boolean): number {
  if (hasNew) return 0;
  return Math.min(SYNC_BACKOFF_MS.length - 1, step + 1);
}

export function useCommunityFeedSync({
  enabled,
  onSync,
}: {
  /** 是否允许同步（仅当社区页可见 + 在交流讨论 tab + 已登录 + 已有首屏数据时为 true） */
  enabled: boolean;
  /** 执行一次增量拉取；返回 true 表示拉到了新消息（将重置回活跃频率） */
  onSync: () => Promise<boolean>;
}): { bumpActive: () => void } {
  const onSyncRef = useRef(onSync);
  onSyncRef.current = onSync;
  const enabledRef = useRef(enabled);
  enabledRef.current = enabled;
  const mountedRef = useRef(true);

  const stepRef = useRef(0);
  const timerRef = useRef<number | null>(null);
  const inFlightRef = useRef(false);
  const lastSyncAtRef = useRef(0);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const clearTimer = useCallback(() => {
    if (timerRef.current !== null) {
      window.clearTimeout(timerRef.current);
      timerRef.current = null;
    }
  }, []);

  const scheduleNext = useCallback(() => {
    clearTimer();
    if (!mountedRef.current || !enabledRef.current) return;
    if (typeof document !== "undefined" && document.visibilityState !== "visible") return;
    const delay = SYNC_BACKOFF_MS[stepRef.current] ?? SYNC_BACKOFF_MS[SYNC_BACKOFF_MS.length - 1];
    timerRef.current = window.setTimeout(() => {
      void runOnce(false);
    }, delay);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [clearTimer]);

  const runOnce = useCallback(
    async (resetOnRun: boolean) => {
      if (inFlightRef.current || !mountedRef.current || !enabledRef.current) return;
      if (typeof document !== "undefined" && document.visibilityState !== "visible") return;
      inFlightRef.current = true;
      clearTimer();
      try {
        lastSyncAtRef.current = Date.now();
        const hasNew = await onSyncRef.current();
        stepRef.current = resetOnRun || hasNew ? 0 : nextBackoffStep(stepRef.current, false);
      } catch {
        // 弱网/短暂失败：顺延退避，避免重试风暴
        stepRef.current = nextBackoffStep(stepRef.current, false);
      } finally {
        inFlightRef.current = false;
        if (mountedRef.current && enabledRef.current) {
          scheduleNext();
        }
      }
    },
    [clearTimer, scheduleNext],
  );

  useEffect(() => {
    if (!enabled) {
      clearTimer();
      return;
    }
    // 重新进入讨论页：若距上次同步已超过 5 秒，立刻增量补拉一次
    if (Date.now() - lastSyncAtRef.current >= MIN_REFOCUS_GAP_MS) {
      void runOnce(true);
    } else {
      scheduleNext();
    }

    const onFocusOrVisible = () => {
      if (document.visibilityState !== "visible") {
        clearTimer();
        return;
      }
      if (Date.now() - lastSyncAtRef.current >= MIN_REFOCUS_GAP_MS) {
        void runOnce(true);
      } else {
        scheduleNext();
      }
    };

    document.addEventListener("visibilitychange", onFocusOrVisible);
    window.addEventListener("focus", onFocusOrVisible);
    return () => {
      clearTimer();
      document.removeEventListener("visibilitychange", onFocusOrVisible);
      window.removeEventListener("focus", onFocusOrVisible);
    };
  }, [enabled, clearTimer, runOnce, scheduleNext]);

  /** 自己刚发言后调用：重置为活跃频率（15s），以便尽快同步他人回复。 */
  const bumpActive = useCallback(() => {
    stepRef.current = 0;
    lastSyncAtRef.current = Date.now();
    if (enabled) scheduleNext();
  }, [enabled, scheduleNext]);

  return { bumpActive };
}
