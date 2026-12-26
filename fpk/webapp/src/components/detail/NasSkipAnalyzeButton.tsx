// components/detail/NasSkipAnalyzeButton.tsx —— 剧集详情页「分析片头片尾」胶囊按钮。
// 串行定时轮询 + AbortController + alive 守卫，彻底消除并发叠罗汉与卸载/切季泄漏。
import { useCallback, useEffect, useRef, useState } from "react";
import { RefreshCw as IcoRefresh } from "@/components/icons";
import { showAppToast } from "../../lib/metaApply";
import { triggerAnalyzeSeason } from "../../lib/smartSkipApi";
import type { Episode } from "../../types";

interface TaskStatus {
  status: string;
  progress: number;
  message?: string;
}

export function NasSkipAnalyzeButton({
  seasonGuid,
  seriesTitle,
  seasonTitle,
  episodes,
}: {
  seasonGuid: string;
  seriesTitle?: string;
  seasonTitle?: string;
  episodes: Episode[];
}) {
  const [busy, setBusy] = useState(false);
  const [progress, setProgress] = useState<number | null>(null);
  const pollTimerRef = useRef<number | null>(null);
  const abortRef = useRef<AbortController | null>(null);
  const pollSeqRef = useRef(0);
  const mountedRef = useRef(true);

  const stopPoll = useCallback(() => {
    pollSeqRef.current++;
    if (pollTimerRef.current !== null) {
      window.clearTimeout(pollTimerRef.current);
      pollTimerRef.current = null;
    }
    abortRef.current?.abort();
    abortRef.current = null;
  }, []);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      stopPoll();
    };
  }, [stopPoll]);

  useEffect(() => {
    stopPoll();
    setBusy(false);
    setProgress(null);
  }, [seasonGuid, stopPoll]);

  if (!seasonGuid || episodes.length < 2) return null;

  const startPoll = (targetSeasonGuid: string) => {
    stopPoll();
    const mySeq = pollSeqRef.current;

    const tick = async () => {
      if (!mountedRef.current || pollSeqRef.current !== mySeq) return;
      const ac = new AbortController();
      abortRef.current = ac;
      try {
        const res = await fetch(
          `/app/anibox/api/bridge/smart-skip/status?type=SEASON&guid=${encodeURIComponent(targetSeasonGuid)}`,
          { credentials: "include", signal: ac.signal },
        );
        const data = await res.json();
        if (!mountedRef.current || pollSeqRef.current !== mySeq) return;
        const task: TaskStatus | undefined = data?.task;
        if (task) {
          setProgress(task.progress ?? 0);
          if (task.status === "COMPLETED") {
            stopPoll();
            setBusy(false);
            setProgress(null);
            showAppToast(task.message || "本季片头片尾分析完成");
            return;
          }
          if (task.status === "FAILED") {
            stopPoll();
            setBusy(false);
            setProgress(null);
            showAppToast(task.message || "片头片尾分析失败");
            return;
          }
        }
      } catch {
        /* ignore abort / transient */
      } finally {
        if (abortRef.current === ac) abortRef.current = null;
      }
      if (mountedRef.current && pollSeqRef.current === mySeq) {
        pollTimerRef.current = window.setTimeout(() => void tick(), 2000);
      }
    };

    pollTimerRef.current = window.setTimeout(() => void tick(), 2000);
  };

  const handleAnalyze = async () => {
    if (busy) return;
    const targetGuid = seasonGuid;
    setBusy(true);
    setProgress(0);
    try {
      const res = await triggerAnalyzeSeason({
        seasonGuid: targetGuid,
        seriesTitle,
        seasonTitle,
      });
      if (!mountedRef.current || targetGuid !== seasonGuid) return;
      showAppToast(
        res.excludedCount > 0
          ? `已提交本季 ${res.localEpisodes} 集本地分析（自动排除 ${res.excludedCount} 集网盘/非本地文件）`
          : `已提交本季 ${res.localEpisodes} 集片头片尾分析`,
      );
      startPoll(targetGuid);
    } catch (e) {
      if (!mountedRef.current) return;
      setBusy(false);
      setProgress(null);
      showAppToast(String(e));
    }
  };

  return (
    <button
      type="button"
      className={`pdt-act-pill pdt-skip-analyze-btn${busy ? " is-busy" : ""}`}
      onClick={handleAnalyze}
      disabled={busy}
      title="使用 NAS 本地音频指纹自动分析本季片头片尾（仅限 NAS 本地硬盘文件）"
    >
      <IcoRefresh size={14} className={busy ? "spin" : undefined} />
      <span>{busy ? `分析中 ${progress ?? 0}%` : "分析片头片尾"}</span>
    </button>
  );
}
