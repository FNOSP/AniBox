// player/hooks/usePlayerEpisodes.ts —— 播放列表（多季 / 分集 / 个人文件夹 / 直链短剧）编排 Hook。

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "../../platform";
import { getEpisodesData, getSeasonsData } from "../../api/detailData";
import type { EpisodeItem, SeasonOption } from "../episodeTypes";
import type { PlayTarget } from "../../types";
import type { WebDirectPlaySession } from "../../components/discover/hongguo/types";

export interface EpisodeMetaInfo {
  epNo?: number;
  seasonNo?: number;
  epTitle?: string;
  showTitle?: string;
}

function normalizeEpisodes(raw: any[]): EpisodeItem[] {
  if (!Array.isArray(raw)) return [];
  return raw
    .filter((e) => e && typeof e.guid === "string" && e.guid)
    .map((e) => ({
      guid: String(e.guid),
      title: String(e.title ?? ""),
      episode_number: Number(e.episode_number ?? 0) || undefined,
      season_number: Number(e.season_number ?? 0) || undefined,
      duration: Number(e.duration ?? e.runtime ?? 0) || undefined,
      poster: typeof e.poster === "string" && e.poster ? e.poster : undefined,
      watched: Number(e.watched ?? 0) || undefined,
      ts: Number(e.ts ?? 0) || undefined,
      overview: typeof e.overview === "string" ? e.overview : undefined,
    }))
    .sort((a, b) => (a.episode_number ?? 0) - (b.episode_number ?? 0));
}

export function usePlayerEpisodes({
  activeTarget,
  liveUrl,
  isDirectMode,
  directPlaylist,
  activeDirectEp,
  playlistLoop,
}: {
  activeTarget: PlayTarget;
  liveUrl?: string;
  isDirectMode: boolean;
  directPlaylist?: WebDirectPlaySession;
  activeDirectEp: WebDirectPlaySession["episodes"][number] | null;
  playlistLoop: boolean;
}) {
  const [seasons, setSeasons] = useState<SeasonOption[]>([]);
  const [activeSeasonGuid, setActiveSeasonGuid] = useState("");
  const [episodes, setEpisodes] = useState<EpisodeItem[]>([]);
  const [seasonTitle, setSeasonTitle] = useState("");
  const [currentEpGuid, setCurrentEpGuid] = useState("");
  const [epMeta, setEpMeta] = useState<EpisodeMetaInfo>({});
  const seasonReqSeqRef = useRef(0);

  useEffect(() => {
    if (liveUrl) return;
    if (isDirectMode && directPlaylist && activeDirectEp) {
      setSeasons([]);
      setActiveSeasonGuid("");
      setSeasonTitle(directPlaylist.seriesTitle);
      setEpisodes(
        directPlaylist.episodes.map((ep) => ({
          guid: ep.guid,
          title: ep.title,
          episode_number: ep.episodeNumber,
          season_number: 1,
          duration: ep.duration,
        })),
      );
      setCurrentEpGuid(activeDirectEp.guid);
      setEpMeta({
        epNo: activeDirectEp.episodeNumber,
        seasonNo: 1,
        epTitle: activeDirectEp.title,
        showTitle: directPlaylist.seriesTitle,
      });
      return;
    }

    let dead = false;
    void (async () => {
      try {
        const info = await invoke<any>("play_info", { guid: activeTarget.guid });
        if (dead) return;
        const infoData = info?.data ?? info ?? {};
        const item = infoData?.item ?? {};
        const curGuid = String(item.guid ?? infoData?.item_guid ?? activeTarget.guid);
        setCurrentEpGuid(curGuid);

        const showTitle = String(item.tv_title || activeTarget.tvTitle || activeTarget.title || "").trim();
        const epTitle = String(item.title || activeTarget.title || "").trim();
        const epNo = Number(item.episode_number ?? 0) || undefined;
        const seasonNo = Number(item.season_number ?? 0) || undefined;
        setEpMeta({ epNo, seasonNo, epTitle, showTitle });

        const itemType = String(item.type ?? "");
        let parentGuid = String(infoData?.parent_guid ?? item.parent_guid ?? "");
        const seriesGuid = String(item.ancestor_guid ?? item.series_guid ?? "");

        if (seriesGuid && itemType !== "Video") {
          getSeasonsData(seriesGuid)
            .then((ss) => {
              if (dead || !Array.isArray(ss)) return;
              setSeasons(
                ss
                  .filter((s: any) => s?.guid)
                  .map((s: any, idx: number) => ({
                    guid: String(s.guid),
                    title: String(s.title || `第 ${s.season_number ?? idx + 1} 季`),
                    seasonNumber: Number(s.season_number ?? idx + 1) || undefined,
                  })),
              );
            })
            .catch(() => {});
        }

        let loadedEps: EpisodeItem[] = [];
        if (parentGuid && itemType !== "Video") {
          setActiveSeasonGuid(parentGuid);
          const eps = await getEpisodesData(parentGuid).catch(() => []);
          if (dead) return;
          loadedEps = normalizeEpisodes(eps);
          if (loadedEps.length > 0) {
            setEpisodes(loadedEps);
            const seasonName = String(eps?.[0]?.parent_title ?? "").trim();
            setSeasonTitle(
              seasonName
                ? showTitle && !seasonName.startsWith(showTitle)
                  ? `${showTitle} ${seasonName}`
                  : seasonName
                : showTitle || "播放列表",
            );
          }
        }

        // 个人视频 / 文件夹视频：按自然序枚举当前文件夹内全部视频
        if (loadedEps.length === 0 && (itemType === "Video" || !epNo)) {
          if (!parentGuid || parentGuid === curGuid) {
            const detail = await invoke<any>("get_item_detail", { guid: curGuid }).catch(() => null);
            if (dead) return;
            const d = detail?.data ?? detail ?? {};
            parentGuid = String(d?.parent_guid ?? parentGuid ?? "");
          }
          if (parentGuid && parentGuid !== curGuid) {
            const pickList = (resp: any): any[] => {
              const dirData = resp?.data ?? resp ?? {};
              return Array.isArray(dirData?.list)
                ? dirData.list
                : Array.isArray(dirData)
                  ? dirData
                  : [];
            };
            let rawList = pickList(
              await invoke<any>("get_items", {
                parentGuid,
                page: 1,
                pageSize: 200,
              }).catch(() => null),
            );
            if (dead) return;
            if (rawList.length === 0) {
              rawList = pickList(
                await invoke<any>("get_items", {
                  ancestorGuid: parentGuid,
                  page: 1,
                  pageSize: 200,
                  sortColumn: "sort_title",
                  sortType: "ASC",
                  noTypeFilter: true,
                }).catch(() => null),
              );
              if (dead) return;
            }
            const siblings = rawList
              .filter((x: any) => {
                const t = String(x?.type ?? "");
                return x?.guid && t !== "Directory" && t !== "Folder";
              })
              .sort((a: any, b: any) =>
                String(a?.title ?? a?.sort_title ?? "").localeCompare(
                  String(b?.title ?? b?.sort_title ?? ""),
                  undefined,
                  { numeric: true, sensitivity: "base" },
                ),
              );
            if (siblings.length > 0) {
              const folderEps: EpisodeItem[] = siblings.map((v: any, idx: number) => ({
                guid: String(v.guid),
                epNo: idx + 1,
                title: String(v.title ?? "").trim() || `视频 ${idx + 1}`,
                duration: Number(v.duration ?? 0) || 0,
                ts: Number(v.ts ?? 0) || 0,
                watched: Number(v.watched ?? 0) === 1 ? 1 : 0,
                still: String(v.poster ?? v.still_path ?? ""),
              }));
              setActiveSeasonGuid(parentGuid);
              setEpisodes(folderEps);
              setSeasonTitle(String(item.parent_title ?? "").trim() || "当前文件夹");
            }
          }
        }
      } catch {
        /* 电影无剧集列表 */
      }
    })();

    return () => {
      dead = true;
    };
  }, [activeTarget.guid, activeTarget.title, activeTarget.tvTitle, liveUrl, isDirectMode, directPlaylist, activeDirectEp]);

  const handleSelectSeason = useCallback(async (seasonGuid: string) => {
    const seq = ++seasonReqSeqRef.current;
    setActiveSeasonGuid(seasonGuid);
    try {
      const eps = await getEpisodesData(seasonGuid);
      if (seasonReqSeqRef.current === seq) {
        setEpisodes(normalizeEpisodes(eps));
      }
    } catch {
      /* ignore */
    }
  }, []);

  const { prevEp, nextEp, epIndex } = useMemo(() => {
    if (episodes.length === 0 || !currentEpGuid) {
      return { prevEp: null as EpisodeItem | null, nextEp: null as EpisodeItem | null, epIndex: -1 };
    }
    const idx = episodes.findIndex((e) => e.guid === currentEpGuid);
    if (idx < 0) return { prevEp: null, nextEp: null, epIndex: -1 };
    return {
      prevEp: idx > 0 ? episodes[idx - 1] : playlistLoop && episodes.length > 1 ? episodes[episodes.length - 1] : null,
      nextEp: idx + 1 < episodes.length ? episodes[idx + 1] : playlistLoop && episodes.length > 1 ? episodes[0] : null,
      epIndex: idx,
    };
  }, [episodes, currentEpGuid, playlistLoop]);

  return {
    seasons,
    activeSeasonGuid,
    episodes,
    seasonTitle,
    currentEpGuid,
    epMeta,
    prevEp,
    nextEp,
    epIndex,
    handleSelectSeason,
  };
}
