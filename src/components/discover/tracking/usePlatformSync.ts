/* 平台同步共用 Hook：
   · 监听后端 `trakt:sync-progress` 实时汇报（扫描媒体库 -> 分批上传 -> 完成统计）
   · 管理 Bangumi 同步冲突策略（local / bangumi / time）与同步/记住/退出操作 */
import { useCallback, useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { syncTraktHistory, type TraktSyncProgress } from "../../../lib/trakt";
import type { BgmAccountState } from "../../../types";

export type BgmSyncPriority = "local" | "bangumi" | "time";

const PRIORITY_KEY = "anibox.bgm.syncPriority";

export function readBgmPriority(): BgmSyncPriority {
  try {
    const v = localStorage.getItem(PRIORITY_KEY);
    if (v === "local" || v === "bangumi" || v === "time") return v;
  } catch {
    /* ignore */
  }
  return "local";
}

export function saveBgmPriority(next: BgmSyncPriority) {
  try {
    localStorage.setItem(PRIORITY_KEY, next);
  } catch {
    /* ignore */
  }
}

export function useTraktHistorySync(onSynced?: () => void | Promise<void>) {
  const [busy, setBusy] = useState(false);
  const [progress, setProgress] = useState<TraktSyncProgress | null>(null);
  const [note, setNote] = useState("");

  useEffect(() => {
    let alive = true;
    let unlisten: (() => void) | undefined;
    void listen<TraktSyncProgress>("trakt:sync-progress", (ev) => {
      if (!alive || !ev.payload) return;
      setProgress(ev.payload);
    }).then((fn) => {
      if (!alive) {
        fn();
      } else {
        unlisten = fn;
      }
    });
    return () => {
      alive = false;
      unlisten?.();
    };
  }, []);

  const runSync = useCallback(async () => {
    setBusy(true);
    setNote("");
    setProgress({ stage: "scanning", message: "准备扫描媒体库…", percent: 2 });
    try {
      const r = await syncTraktHistory();
      const summary =
        r.message ||
        `已同步电影 ${r.addedMovies} 部 / 剧集 ${r.addedEpisodes} 集${r.notFound ? `（未匹配 ${r.notFound}）` : ""}`;
      setNote(summary);
      setProgress((prev) => ({
        ...(prev ?? { stage: "done", message: summary, percent: 100 }),
        stage: "done",
        message: summary,
        percent: 100,
        addedMovies: r.addedMovies,
        addedEpisodes: r.addedEpisodes,
        notFound: r.notFound,
        skipped: r.skipped,
      }));
      await onSynced?.();
    } catch (e) {
      const errMsg = String(e);
      setNote(errMsg);
      setProgress({ stage: "error", message: errMsg, percent: 0 });
    } finally {
      setBusy(false);
    }
  }, [onSynced]);

  return { busy, progress, note, runSync };
}

export function useBgmSyncActions(onRefresh?: () => void | Promise<void>) {
  const [priority, setPriorityState] = useState<BgmSyncPriority>(() => readBgmPriority());
  const [syncBusy, setSyncBusy] = useState(false);
  const [note, setNote] = useState("");
  const [err, setErr] = useState("");

  const setPriority = useCallback((next: BgmSyncPriority) => {
    setPriorityState(next);
    saveBgmPriority(next);
  }, []);

  const runBgmSync = useCallback(
    async (overridePriority?: BgmSyncPriority) => {
      setSyncBusy(true);
      setErr("");
      setNote("正在同步 Bangumi 追番记录…");
      try {
        const r = await invoke<{
          uploaded: number;
          downloaded: number;
          remoteTotal: number;
          localTotal?: number;
        }>("bgm_sync_now", { priority: overridePriority ?? priority });
        setNote(`远端 ${r.remoteTotal} 部 / 下载 ${r.downloaded} / 上传 ${r.uploaded}`);
        await onRefresh?.();
      } catch (e) {
        setErr(String(e));
        setNote("");
      } finally {
        setSyncBusy(false);
      }
    },
    [priority, onRefresh],
  );

  const unbindBgm = useCallback(
    async (username?: string): Promise<BgmAccountState | null> => {
      const shown = (username || "").trim();
      if (!window.confirm(`退出 Bangumi 账号${shown ? `「${shown}」` : ""}？本地追番状态会保留。`)) {
        return null;
      }
      setErr("");
      setNote("");
      try {
        await invoke("bgm_account_unbind");
        const next: BgmAccountState = { bound: false, verified: true, username: "" };
        setNote("已退出 Bangumi");
        await onRefresh?.();
        return next;
      } catch (e) {
        setErr(String(e));
        return null;
      }
    },
    [onRefresh],
  );

  return {
    priority,
    setPriority,
    syncBusy,
    note,
    err,
    setNote,
    setErr,
    runBgmSync,
    unbindBgm,
  };
}
