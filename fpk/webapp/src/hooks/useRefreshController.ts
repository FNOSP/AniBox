// hooks/useRefreshController.ts —— 顶栏刷新脉冲、子页忙态汇总与防卡死看门狗。

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { RefreshBusyReporter } from "./useRefresh";
import type { WebView } from "../App";

export function useRefreshController({
  view,
  onTriggerRefresh,
}: {
  view: WebView;
  onTriggerRefresh?: () => void;
}) {
  const [refreshTick, setRefreshTick] = useState(0);
  const [refreshing, setRefreshing] = useState(false);
  const refreshBusyIds = useRef<Set<string>>(new Set());
  const refreshPulseTimer = useRef<number | null>(null);
  const refreshGuardTimer = useRef<number | null>(null);
  const refreshPulseOn = useRef(false);
  const onTriggerRef = useRef(onTriggerRefresh);
  onTriggerRef.current = onTriggerRefresh;

  const syncRefreshingState = useCallback(() => {
    setRefreshing(refreshBusyIds.current.size > 0 || refreshPulseOn.current);
  }, []);

  const reportRefreshBusy = useCallback<RefreshBusyReporter>(
    (id, busy) => {
      if (busy) refreshBusyIds.current.add(id);
      else refreshBusyIds.current.delete(id);
      syncRefreshingState();
    },
    [syncRefreshingState],
  );

  useEffect(() => {
    refreshBusyIds.current.clear();
    syncRefreshingState();
  }, [view, syncRefreshingState]);

  useEffect(
    () => () => {
      if (refreshPulseTimer.current) window.clearTimeout(refreshPulseTimer.current);
      if (refreshGuardTimer.current) window.clearTimeout(refreshGuardTimer.current);
    },
    [],
  );

  const refreshCtx = useMemo(
    () => ({ tick: refreshTick, reportBusy: reportRefreshBusy }),
    [refreshTick, reportRefreshBusy],
  );

  const bumpRefreshTick = useCallback(() => {
    setRefreshTick((t) => t + 1);
  }, []);

  const onRefresh = useCallback(() => {
    setRefreshTick((t) => t + 1);
    refreshPulseOn.current = true;
    syncRefreshingState();
    if (refreshPulseTimer.current) window.clearTimeout(refreshPulseTimer.current);
    refreshPulseTimer.current = window.setTimeout(() => {
      refreshPulseOn.current = false;
      syncRefreshingState();
    }, 360);
    if (refreshGuardTimer.current) window.clearTimeout(refreshGuardTimer.current);
    refreshGuardTimer.current = window.setTimeout(() => {
      refreshBusyIds.current.clear();
      refreshPulseOn.current = false;
      setRefreshing(false);
    }, 12000);
    onTriggerRef.current?.();
    try {
      window.dispatchEvent(new CustomEvent("anibox-page-refresh"));
    } catch {
      /* ignore */
    }
  }, [syncRefreshingState]);

  return { refreshTick, refreshing, refreshCtx, onRefresh, bumpRefreshTick };
}
