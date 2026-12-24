// components/detail/NasSkipAnalyzeButton.tsx —— 剧集详情页「分析片头片尾」胶囊按钮。
// 点击后自动读取本季各集 NAS 本地路径并提交至 /app/anibox/api/bridge/smart-skip/analyze，
// 轮询任务进度直至完成，分析结果同步供 Web / 桌面 / 手机三端跳过片头片尾。
import { useEffect, useRef, useState } from "react";
import { RefreshCw as IcoRefresh } from "@/components/icons";
import { showAppToast } from "../../lib/metaApply";
import type { Episode } from "../../types";

interface TaskStatus {
  status: string;
  progress: number;
  message?: string;
}

export function NasSkipAnalyzeButton({
  seasonGuid,
  episodes,
}: {
  seasonGuid: string;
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
      // 最多取前 24 集解析本地路径（同季比对只需本季剧集即可覆盖）
      const sample = episodes.slice(0, 24);
      const resolved: {
        guid: string;
        filePath: string;
        episodeNumber: number;
        duration: number;
      }[] = [];

      for (const ep of sample) {
        if (!ep.guid) continue;
        try {
          const r = await fetch("/app/anibox/api/bridge/webapp/invoke", {
            method: "POST",
            credentials: "include",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ cmd: "get_media_versions", args: { guid: ep.guid } }),
          });
          const d = await r.json();
          const versions = Array.isArray(d?.versions) ? d.versions : [];
          const picked =
            versions.find((v: any) => v?.media_guid === d?.selected_media_guid) || versions[0];
          const fp = String(picked?.file_path || picked?.path || "").trim();
          if (fp) {
            resolved.push({
              guid: ep.guid,
              filePath: fp,
              episodeNumber: Number(ep.episode_number || 0),
              duration: Number(ep.duration || picked?.duration || 0),
            });
          }
        } catch {
          /* skip single episode failure */
        }
      }

      if (resolved.length < 2) {
        setBusy(false);
        setProgress(null);
        showAppToast("未能获取到至少 2 集的本机文件路径（网盘/STRM 暂不支持本机指纹分析）");
        return;
      }

      const submitRes = await fetch("/app/anibox/api/bridge/smart-skip/analyze", {
        method: "POST",
        credentials: "include",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          type: "SEASON",
          seasonGuid,
          episodes: resolved,
        }),
      });
      const submitData = await submitRes.json();
      if (!submitRes.ok || !submitData?.ok) {
        setBusy(false);
        setProgress(null);
        showAppToast(submitData?.error || "提交分析任务失败");
        return;
      }
      showAppToast(`已提交本季 ${resolved.length} 集片头片尾分析`);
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
      title="利用 NAS 本机 ffmpeg 分析本季片头片尾区间（结果三端共享）"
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
