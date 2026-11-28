/* 详情页「添加到追剧日历」状态与操作 Hook：
   · 查询当前本地日历订阅 ∪ Trakt 追踪概览，回显是否已加入追剧日历
   · 点击加入时：① 写本地追剧日历订阅 + Trakt（若已连） ② 同步标记 Bangumi「在看」(kind=3)
   · 派发 anibox-trakt-calendar-changed 与 anibox-bgm-collect-changed，保证日历与评分栏即时刷新 */
import { useCallback, useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { invalidatePersistPrefix } from "../../lib/discoverCache";
import { fetchTraktTracking, toggleTraktWatch } from "../../lib/trakt";

export type UseTraktWatchArgs = {
  tmdbId: number;
  mediaType: "tv" | "movie";
  title?: string;
  originalTitle?: string;
  year?: string;
  bgmSubjectId?: number | null;
  bgmCover?: string;
};

function currentWeekBounds(): { minYmd: string; maxYmd: string } {
  const now = new Date();
  const d = new Date(now.getFullYear(), now.getMonth(), now.getDate());
  const dow = d.getDay();
  const diff = dow === 0 ? -6 : 1 - dow;
  d.setDate(d.getDate() + diff);
  const end = new Date(d);
  end.setDate(end.getDate() + 6);
  const fmt = (x: Date) =>
    `${x.getFullYear()}-${String(x.getMonth() + 1).padStart(2, "0")}-${String(x.getDate()).padStart(2, "0")}`;
  return { minYmd: fmt(d), maxYmd: fmt(end) };
}

export function useTraktWatch({
  tmdbId,
  mediaType,
  title = "",
  originalTitle = "",
  year = "",
  bgmSubjectId = null,
  bgmCover = "",
}: UseTraktWatchArgs) {
  const [following, setFollowing] = useState(false);
  const [busy, setBusy] = useState(false);
  const [note, setNote] = useState("");

  const checkFollowing = useCallback(
    async (force = false) => {
      if (!tmdbId || tmdbId <= 0) {
        setFollowing(false);
        return;
      }
      try {
        const ov = await fetchTraktTracking(force);
        const hit =
          ov.watchlist?.some((w) => w.tmdbId === tmdbId && w.mediaType === mediaType) ||
          (mediaType === "tv" &&
            (ov.calendar?.some((c) => c.tmdbId === tmdbId) ||
              ov.upNext?.some((u) => u.tmdbId === tmdbId) ||
              ov.playback?.some((p) => p.tmdbId === tmdbId)));
        setFollowing(!!hit);
      } catch {
        /* 探测失败保持现状 */
      }
    },
    [tmdbId, mediaType],
  );

  useEffect(() => {
    void checkFollowing(false);
  }, [checkFollowing]);

  useEffect(() => {
    if (!note) return;
    const t = window.setTimeout(() => setNote(""), 3600);
    return () => window.clearTimeout(t);
  }, [note]);

  const resolveBgmId = useCallback(async (): Promise<{ id: number; name?: string; cover?: string } | null> => {
    if (bgmSubjectId && bgmSubjectId > 0) {
      return { id: bgmSubjectId, name: title || originalTitle, cover: bgmCover };
    }
    const q = (originalTitle || title).trim();
    if (!q) return null;
    try {
      const m = await invoke<{
        subject_id?: number;
        name_cn?: string;
        name?: string;
        images?: { common?: string; medium?: string };
      }>("bgm_match", {
        query: q,
        year: year || null,
        mediaType: mediaType === "movie" ? "Movie" : "TV",
        cacheKey: null,
      });
      const sid = Number(m?.subject_id ?? 0);
      if (sid > 0) {
        return {
          id: sid,
          name: m?.name_cn || m?.name || title,
          cover: m?.images?.common || m?.images?.medium || bgmCover,
        };
      }
    } catch {
      /* 非 Bangumi 收录作品（如真人美剧）静默跳过 */
    }
    return null;
  }, [bgmSubjectId, bgmCover, title, originalTitle, year, mediaType]);

  const toggle = useCallback(async () => {
    if (!tmdbId || tmdbId <= 0 || busy) return;
    const next = !following;
    setBusy(true);
    setNote("");
    try {
      const [res, bgmHit] = await Promise.all([
        toggleTraktWatch(mediaType, tmdbId, next),
        resolveBgmId(),
      ]);

      let bgmSynced = false;
      if (bgmHit && bgmHit.id > 0) {
        try {
          await invoke("bgm_collect_set", {
            subjectId: bgmHit.id,
            kind: next ? 3 : 0,
            name: bgmHit.name || title || null,
            cover: bgmHit.cover || null,
          });
          bgmSynced = true;
          window.dispatchEvent(
            new CustomEvent("anibox-bgm-collect-changed", {
              detail: { subjectId: bgmHit.id, kind: next ? 3 : 0 },
            }),
          );
        } catch {
          /* Bangumi 收藏异常不阻断追剧日历本身 */
        }
      }

      setFollowing(!!res.following);
      invalidatePersistPrefix("track.");
      window.dispatchEvent(new Event("anibox-trakt-calendar-changed"));

      if (res.following) {
        const bgmPart = bgmSynced ? "，并已同步 Bangumi「在看」" : "";
        const { minYmd, maxYmd } = currentWeekBounds();
        const nextD = (res.nextAirDate || "").trim();
        const lastD = (res.lastAirDate || "").trim();
        const relD = (res.releaseDate || "").trim();
        const hitThisWeek =
          (nextD >= minYmd && nextD <= maxYmd) ||
          (lastD >= minYmd && lastD <= maxYmd) ||
          (mediaType === "movie" && relD >= minYmd && relD <= maxYmd);

        if (hitThisWeek) {
          setNote(`已添加到追剧日历${bgmPart}（本周已入历）`);
        } else if (nextD) {
          setNote(`已添加到追剧日历${bgmPart}（下集 ${nextD} 更新）`);
        } else if (lastD) {
          setNote(`已添加到追剧日历${bgmPart}（最近更新 ${lastD}）`);
        } else {
          setNote(`已添加到追剧日历${bgmPart}`);
        }
      } else {
        setNote(bgmSynced ? "已移出追剧日历与 Bangumi 在看" : "已从追剧日历移除");
      }
    } catch (e) {
      setNote(String(e));
    } finally {
      setBusy(false);
    }
  }, [tmdbId, mediaType, title, busy, following, resolveBgmId]);

  return {
    following,
    busy,
    note,
    toggle,
  };
}
