/* 详情页弹幕三源摘要 Hook（自建源 / B站 / 弹弹play）。
 *
 * 与技术规格区前 4 张卡片（文件信息 / 视频流 / 音频流 / 封装）对齐同一目标集
 * （versionsGuid → resumeTarget → 首集），异步调用后端 `danmaku_detail_summary`，
 * 不阻塞首屏渲染；切季/换条目自动取消过期请求。 */
import { useCallback, useEffect, useState } from "react";
import { invoke } from "@/platform";
import type { DanmakuSummary } from "../../../types";
import type { PolarisModel } from "./model";

export type DanmakuSummaryState = {
  summary: DanmakuSummary | null;
  loading: boolean;
  error: string;
  episodeLabel: string;
  refresh: () => void;
};

function resolveTargetSeasonEp(m: PolarisModel): { season: number; episode: number; label: string } {
  if (!m.isSeries) {
    return { season: 0, episode: 0, label: "" };
  }
  const targetEp =
    m.episodes.find((e) => e.guid && e.guid === m.versionsGuid) ??
    m.resumeTarget ??
    m.episodes[0] ??
    null;
  const epIdx = targetEp ? m.episodes.indexOf(targetEp) : -1;
  const epNum = Number(targetEp?.episode_number ?? 0) || (epIdx >= 0 ? epIdx + 1 : 0);
  const seasonFromEp = Number(targetEp?.season_number ?? 0);
  const seasonFromList = Number(m.seasons[m.seasonIdx]?.season_number ?? 0);
  const seasonNum = seasonFromEp || seasonFromList || (m.seasons.length > 0 ? m.seasonIdx + 1 : 1);
  const label = seasonNum > 0 && epNum > 0 ? `S${seasonNum}E${epNum}` : epNum > 0 ? `第 ${epNum} 集` : "";
  return { season: seasonNum, episode: epNum, label };
}

export function useDanmakuSummary(m: PolarisModel, enabled: boolean): DanmakuSummaryState {
  const [summary, setSummary] = useState<DanmakuSummary | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const [nonce, setNonce] = useState(0);

  const title = (m.title || "").trim();
  const altTitle = (m.originalTitle || "").trim();
  const parentGuid = (m.base?.guid || "").trim();
  const { season, episode, label } = resolveTargetSeasonEp(m);
  const canQuery = enabled && !m.noFnOS && !!title && (!m.isSeries || episode > 0);

  const refresh = useCallback(() => {
    setNonce((n) => n + 1);
  }, []);

  useEffect(() => {
    if (!canQuery) {
      setSummary(null);
      setLoading(false);
      setError("");
      return;
    }
    let cancelled = false;
    setLoading(true);
    setError("");

    /* [lc-2568] Go 侧（bridge/danmaku_summary.go）读 title/season/episode/isMovie；
       altTitle/parentGuid 桌面 shim 用，Go 忽略不影响。isMovie 决定集号文案与是否按影片维度取缓存键。 */
    invoke<DanmakuSummary>("danmaku_detail_summary", {
      title,
      altTitle: altTitle || null,
      season,
      episode,
      isMovie: !m.isSeries,
      parentGuid: parentGuid || null,
      force: nonce > 0,
    })
      .then((res) => {
        if (cancelled) return;
        setSummary(res);
      })
      .catch((e) => {
        if (cancelled) return;
        setSummary(null);
        setError(String(e ?? "弹幕查询失败"));
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });

    return () => {
      cancelled = true;
    };
  }, [canQuery, title, altTitle, season, episode, parentGuid, nonce]);

  return {
    summary,
    loading,
    error,
    episodeLabel: summary?.episodeLabel || label,
    refresh,
  };
}
