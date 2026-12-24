// components/detail/NasSkipAnalyzeButton.tsx —— 剧集详情页「分析片头片尾」胶囊按钮。
// 点击后调用后端 /app/anibox/api/bridge/smart-skip/analyze-season，
// 由 NAS 后端严格鉴别本季本地磁盘文件（自动排除网盘/STRM/FUSE 远程挂载）并排队分析，
// 分析结果同步供 Web / 桌面 / 手机三端跳过片头片尾。
import { useEffect, useRef, useState } from "react";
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
  const pollRef = useRef<number | null>(null);

  const stopPoll = () => {
    if (pollRef.current !== null) {
      window.clearInterval(pollRef.current);
      pollRef.current = null;
    }
  };

  useEffect(() => () => stopPoll(), []);

  useEffect(() => {
    stopPoll();
    setBusy(false);
    setProgress(null);
  }, [seasonGuid]);

  if (!seasonGuid || episodes.length < 2) return null;

  const startPoll = () => {
    stopPoll();
    pollRef.current = window.setInterval(async () => {
      try {
        const res = await fetch(
          `/app/anibox/api/bridge/smart-skip/status?type=SEASON&guid=${encodeURIComponent(seasonGuid)}`,
          { credentials: "include" },
        );
        const data = await res.json();
        const task: TaskStatus | undefined = data?.task;
        if (!task) return;
        setProgress(task.progress ?? 0);
        if (task.status === "COMPLETED") {
          stopPoll();
          setBusy(false);
          setProgress(null);
          showAppToast(task.message || "本季片头片尾分析完成");
        } else if (task.status === "FAILED") {
          stopPoll();
          setBusy(false);
          setProgress(null);
          showAppToast(task.message || "片头片尾分析失败");
        }
      } catch {
        /* ignore transient */
      }
    }, 2000);
  };

  const handleAnalyze = async () => {
    if (busy) return;
    setBusy(true);
    setProgress(0);
    try {
      const res = await triggerAnalyzeSeason({
        seasonGuid,
        seriesTitle,
        seasonTitle,
      });
      showAppToast(
        res.excludedCount > 0
          ? `已提交本季 ${res.localEpisodes} 集本地分析（自动排除 ${res.excludedCount} 集网盘/非本地文件）`
          : `已提交本季 ${res.localEpisodes} 集片头片尾分析`,
      );
      startPoll();
    } catch (e) {
      setBusy(false);
      setProgress(null);
      showAppToast(String(e));
    }
  };

  return (
    <button
      type="button"
      className="ep-mode-btn"
      disabled={busy}
      onClick={() => void handleAnalyze()}
      title="仅对 NAS 本地硬盘文件执行片头片尾分析（网盘/STRM 自动排除）"
      style={{
        display: "inline-flex",
        alignItems: "center",
        gap: 5,
        height: 30,
        padding: "0 10px",
        borderRadius: 999,
      }}
    >
      <IcoRefresh size={13} />
      <span>{busy ? `分析中 ${progress ?? 0}%` : "分析片头片尾"}</span>
    </button>
  );
}
