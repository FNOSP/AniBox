// player/hooks/useMediaSession.ts —— 浏览器 MediaSession API 媒体键联动。

import { useEffect, type RefObject } from "react";
import type { PlaybackManager } from "../PlaybackManager";

export function useMediaSession({
  mgrRef,
  title,
  artist,
  playing,
}: {
  mgrRef: RefObject<PlaybackManager | null>;
  title: string;
  artist: string;
  playing: boolean;
}) {
  useEffect(() => {
    const ms = typeof navigator !== "undefined" ? navigator.mediaSession : undefined;
    if (!ms) return;
    try {
      if (typeof MediaMetadata !== "undefined") {
        ms.metadata = new MediaMetadata({
          title: title || "AniBox",
          artist: artist || "AniBox",
        });
      }
      ms.playbackState = playing ? "playing" : "paused";
      ms.setActionHandler("play", () => void mgrRef.current?.resume());
      ms.setActionHandler("pause", () => void mgrRef.current?.pause());
      ms.setActionHandler("seekbackward", (d) => {
        const step = d.seekOffset && d.seekOffset > 0 ? d.seekOffset : 10;
        const cur = mgrRef.current?.engineRef?.position ?? 0;
        void mgrRef.current?.seekAndReport(Math.max(0, cur - step));
      });
      ms.setActionHandler("seekforward", (d) => {
        const step = d.seekOffset && d.seekOffset > 0 ? d.seekOffset : 10;
        const cur = mgrRef.current?.engineRef?.position ?? 0;
        void mgrRef.current?.seekAndReport(cur + step);
      });
      ms.setActionHandler("seekto", (d) => {
        if (typeof d.seekTime === "number") {
          void mgrRef.current?.seekAndReport(d.seekTime);
        }
      });
    } catch {
      /* 部分浏览器未实现全部 MediaSession 动作，静默降级 */
    }
    return () => {
      try {
        ms.setActionHandler("play", null);
        ms.setActionHandler("pause", null);
        ms.setActionHandler("seekbackward", null);
        ms.setActionHandler("seekforward", null);
        ms.setActionHandler("seekto", null);
      } catch {
        /* ignore */
      }
    };
  }, [mgrRef, title, artist, playing]);
}
