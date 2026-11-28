/* 详情页「添加到追剧日历」状态与操作 Hook：
   · 查询当前 Trakt 登录态与追踪概览（5 分钟磁盘缓存），回显是否已在追剧日历/待看清单
   · 已连接：直接切换 toggleTraktWatch 并广播 anibox-trakt-calendar-changed
   · 未连接：点击时由调用方弹出 TraktConnectModal，连接成功后自动补一次加入追剧 */
import { useCallback, useEffect, useState } from "react";
import {
  fetchTraktStatus,
  fetchTraktTracking,
  toggleTraktWatch,
  type TraktStatus,
} from "../../lib/trakt";

export function useTraktWatch(tmdbId: number, mediaType: "tv" | "movie") {
  const [status, setStatus] = useState<TraktStatus | null>(null);
  const [following, setFollowing] = useState(false);
  const [busy, setBusy] = useState(false);
  const [note, setNote] = useState("");
  const [connectOpen, setConnectOpen] = useState(false);

  const checkFollowing = useCallback(
    async (force = false) => {
      if (!tmdbId || tmdbId <= 0) {
        setFollowing(false);
        return;
      }
      try {
        const st = await fetchTraktStatus();
        setStatus(st);
        if (!st.connected) {
          setFollowing(false);
          return;
        }
        const ov = await fetchTraktTracking(force);
        const hit =
          ov.watchlist?.some((w) => w.tmdbId === tmdbId && w.mediaType === mediaType) ||
          (mediaType === "tv" &&
            (ov.calendar?.some((c) => c.tmdbId === tmdbId) ||
              ov.upNext?.some((u) => u.tmdbId === tmdbId) ||
              ov.playback?.some((p) => p.tmdbId === tmdbId)));
        setFollowing(!!hit);
      } catch {
        /* 状态探测失败保持现状 */
      }
    },
    [tmdbId, mediaType],
  );

  useEffect(() => {
    void checkFollowing(false);
  }, [checkFollowing]);

  useEffect(() => {
    if (!note) return;
    const t = window.setTimeout(() => setNote(""), 2600);
    return () => window.clearTimeout(t);
  }, [note]);

  const applyFollow = useCallback(
    async (next: boolean) => {
      if (!tmdbId || tmdbId <= 0 || busy) return;
      setBusy(true);
      setNote("");
      try {
        const res = await toggleTraktWatch(mediaType, tmdbId, next);
        setFollowing(!!res.following);
        setNote(res.following ? "已添加到追剧日历" : "已从追剧日历移除");
        window.dispatchEvent(new Event("anibox-trakt-calendar-changed"));
      } catch (e) {
        setNote(String(e));
      } finally {
        setBusy(false);
      }
    },
    [tmdbId, mediaType, busy],
  );

  const toggle = useCallback(async () => {
    if (!tmdbId || tmdbId <= 0 || busy) return;
    let st = status;
    if (!st) {
      st = await fetchTraktStatus().catch(() => null);
      if (st) setStatus(st);
    }
    if (!st?.connected) {
      setConnectOpen(true);
      return;
    }
    await applyFollow(!following);
  }, [tmdbId, busy, status, following, applyFollow]);

  const onConnected = useCallback(
    (next: TraktStatus) => {
      setStatus(next);
      setConnectOpen(false);
      if (next.connected) {
        void applyFollow(true);
      }
    },
    [applyFollow],
  );

  return {
    status,
    setStatus,
    following,
    busy,
    note,
    connectOpen,
    setConnectOpen,
    toggle,
    onConnected,
  };
}
