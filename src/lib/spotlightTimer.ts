/**
 * 放映厅轮播单源计时状态机（纯函数，无 UI 依赖）。
 *
 * 解决的问题：
 *   旧实现在 goTo() 里提前重置 remainingRef = AUTO_MS，但紧接着旧 useEffect 的
 *   cleanup 仍拿着上一张的 startedAt 扣减 remainingRef，把新页面剩余时长错误削成
 *   200ms 或半程，导致右侧进度条远未走满就提前切走。
 *
 * 契约：
 *   - 每次切换 cycleKey（新的一页或首屏就绪）无条件重置为完整 fullMs；
 *   - pauseCycle 严格校验 expectedKey === state.cycleKey，旧页面的 cleanup
 *     绝不允许扣减新页面的剩余时长；
 *   - 仅在同一页内暂停/恢复（悬停、窗口隐藏切回）时按真实经过时间累减，
 *     与 CSS animation-play-state: paused 保持精确同步。
 */

export type CycleClockState = {
  cycleKey: number;
  remainingMs: number;
  startedAt: number | null;
};

export function createCycleClock(cycleKey: number, fullMs: number): CycleClockState {
  return {
    cycleKey,
    remainingMs: fullMs,
    startedAt: null,
  };
}

/** 同步目标 cycleKey：若已切到新页，强制以满额 fullMs 全新起步。 */
export function syncCycleClock(
  state: CycleClockState,
  cycleKey: number,
  fullMs: number,
): CycleClockState {
  if (state.cycleKey === cycleKey) return state;
  return {
    cycleKey,
    remainingMs: fullMs,
    startedAt: null,
  };
}

/** 开始（或续跑）当前周期，返回本轮应等待的毫秒数。 */
export function startCycleClock(
  state: CycleClockState,
  now: number,
  minMs = 16,
): { next: CycleClockState; waitMs: number } {
  const waitMs = Math.max(minMs, Math.round(state.remainingMs));
  return {
    next: {
      ...state,
      startedAt: now,
    },
    waitMs,
  };
}

/**
 * 暂停（或清理）指定 expectedKey 的周期。
 * 若状态机已进入新的 cycleKey，则此清理来自旧页，直接忽略（绝不误扣新页时长）。
 */
export function pauseCycleClock(
  state: CycleClockState,
  expectedKey: number,
  now: number,
): CycleClockState {
  if (state.cycleKey !== expectedKey || state.startedAt === null) {
    return state;
  }
  const elapsed = Math.max(0, now - state.startedAt);
  return {
    cycleKey: state.cycleKey,
    remainingMs: Math.max(0, state.remainingMs - elapsed),
    startedAt: null,
  };
}
