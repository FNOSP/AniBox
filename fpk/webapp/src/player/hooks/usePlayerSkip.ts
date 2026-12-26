// player/hooks/usePlayerSkip.ts —— 片头片尾跳过状态机、三源读取/写回与自动跳过控制。

import { useCallback, useEffect, useMemo, useRef, useState, type RefObject } from "react";
import { invoke } from "../../platform";
import type { PlaybackManager } from "../PlaybackManager";
import type { SkipManualState, buildMpvMenu } from "../components/MpvMenusContent";
import type { EpisodeItem } from "../episodeTypes";
import { formatShortTs } from "../formatTime";
import {
  PLAYER_PREF_KEYS,
  readPrefBool as readBool,
  readPrefNum as readNum,
  writePref as writeLS,
} from "../../lib/playerPrefs";

const LS_SKIP_ENABLED = PLAYER_PREF_KEYS.skipEnabled;
const LS_AUTO_SKIP = PLAYER_PREF_KEYS.autoSkip;
const LS_SKIP_LEAD = PLAYER_PREF_KEYS.skipLead;
const LS_SKIP_MANUAL_DUR = PLAYER_PREF_KEYS.skipManualDur;

export type SkipOp = Parameters<typeof buildMpvMenu>[0]["onSkipAction"] extends (a: infer A, ...rest: any[]) => any
  ? A
  : never;

export function usePlayerSkip({
  guid,
  liveUrl,
  isDirectMode,
  pos,
  duration,
  posRef,
  durationRef,
  nextEp,
  playlistLoop,
  mgrRef,
  showOsdText,
  onSwitchEpisode,
}: {
  guid: string;
  liveUrl?: string;
  isDirectMode: boolean;
  pos: number;
  duration: number;
  posRef: RefObject<number>;
  durationRef: RefObject<number>;
  nextEp: EpisodeItem | null;
  playlistLoop: boolean;
  mgrRef: RefObject<PlaybackManager | null>;
  showOsdText: (text: string, durationMs?: number) => void;
  onSwitchEpisode: (ep: EpisodeItem) => Promise<void>;
}) {
  const [skipState, setSkipState] = useState<SkipManualState>(() => ({
    enabled: readBool(LS_SKIP_ENABLED, true),
    autoSkip: readBool(LS_AUTO_SKIP, false),
    introStart: 0,
    introEnd: 0,
    outroStart: 0,
    outroEnd: 0,
    leadSec: readNum(LS_SKIP_LEAD, 5, 0, 60),
    manualSkipDurSec: readNum(LS_SKIP_MANUAL_DUR, 85, 5, 300),
    preSeekPos: null,
  }));
  const [serverSkip, setServerSkip] = useState<{ skipStart: number; skipEnd: number } | null>(null);
  const autoSkippedIntroRef = useRef(false);
  const autoSkippedOutroRef = useRef(false);
  const skipStateRef = useRef(skipState);
  skipStateRef.current = skipState;

  useEffect(() => writeLS(LS_SKIP_ENABLED, skipState.enabled ? "1" : "0"), [skipState.enabled]);
  useEffect(() => writeLS(LS_AUTO_SKIP, skipState.autoSkip ? "1" : "0"), [skipState.autoSkip]);
  useEffect(() => writeLS(LS_SKIP_LEAD, String(skipState.leadSec)), [skipState.leadSec]);
  useEffect(() => writeLS(LS_SKIP_MANUAL_DUR, String(skipState.manualSkipDurSec)), [skipState.manualSkipDurSec]);

  const resetAutoSkipFlags = useCallback(() => {
    autoSkippedIntroRef.current = false;
    autoSkippedOutroRef.current = false;
  }, []);

  // 加载当前条目跳过区间（本地 4 值 vs 服务端/NAS 分析结果按时间戳择新）
  useEffect(() => {
    resetAutoSkipFlags();
    if (liveUrl || isDirectMode) return;
    let dead = false;
    setServerSkip(null);
    setSkipState((s) => ({
      ...s,
      introStart: 0,
      introEnd: 0,
      outroStart: 0,
      outroEnd: 0,
      preSeekPos: null,
    }));

    void (async () => {
      let manual: any = null;
      try {
        const eff = await invoke<any>("skip-manual:effective", [{ guid }]);
        if (dead) return;
        if (eff?.manual) manual = eff.manual;
      } catch {
        /* ignore */
      }

      let remote: any = null;
      try {
        const r = await invoke<any>("skip:fetch-and-fill", [{ guid }]);
        if (dead) return;
        if (r?.filled) remote = r;
      } catch {
        /* ignore */
      }

      const manualTs = Number(manual?.updatedAt) || 0;
      const rawRemoteTs = Number(remote?.updatedAt) || 0;
      const remoteTs = rawRemoteTs > 0 && rawRemoteTs < 1e12 ? rawRemoteTs * 1000 : rawRemoteTs;
      const useManual = !!manual && (!remote || (manualTs > 0 && remoteTs > 0 && manualTs >= remoteTs));

      if (useManual) {
        setSkipState((s) => ({
          ...s,
          introStart: Number(manual.introStart) || 0,
          introEnd: Number(manual.introEnd) || 0,
          outroStart: Number(manual.outroStart) || 0,
          outroEnd: Number(manual.outroEnd) || 0,
        }));
      } else if (remote) {
        const skipStart = Number(remote.skipStart) || 0;
        const skipEnd = Number(remote.skipEnd) || 0;
        setServerSkip({ skipStart, skipEnd });
        const introStart = Number(remote.introStart) || 0;
        const introEnd = Number(remote.introEnd) || skipStart;
        const outroStart = Number(remote.outroStart) || 0;
        const outroEnd = Number(remote.outroEnd) || 0;
        setSkipState((s) => ({
          ...s,
          introStart: introEnd > introStart ? introStart : s.introStart,
          introEnd: introEnd > introStart ? introEnd : s.introEnd,
          outroStart: outroEnd > outroStart ? outroStart : s.outroStart,
          outroEnd: outroEnd > outroStart ? outroEnd : s.outroEnd,
          autoSkip: typeof remote.autoSkip === "boolean" ? remote.autoSkip : s.autoSkip,
        }));
      }
    })();

    return () => {
      dead = true;
    };
  }, [guid, liveUrl, isDirectMode, resetAutoSkipFlags]);

  const effectiveIntro = useMemo(() => {
    if (skipState.introEnd > skipState.introStart) {
      return { start: skipState.introStart, end: skipState.introEnd };
    }
    if (serverSkip && serverSkip.skipStart > 0) {
      return { start: 0, end: serverSkip.skipStart };
    }
    return null;
  }, [skipState.introStart, skipState.introEnd, serverSkip]);

  const effectiveOutro = useMemo(() => {
    if (skipState.outroEnd > skipState.outroStart) {
      return { start: skipState.outroStart, end: skipState.outroEnd };
    }
    if (serverSkip && serverSkip.skipEnd > 0 && duration > serverSkip.skipEnd + 30) {
      return { start: duration - serverSkip.skipEnd, end: duration };
    }
    return null;
  }, [skipState.outroStart, skipState.outroEnd, serverSkip, duration]);

  // 自动跳过片头/片尾（每集一次）
  useEffect(() => {
    if (!skipState.enabled || !skipState.autoSkip || !duration || liveUrl) return;
    if (
      effectiveIntro &&
      !autoSkippedIntroRef.current &&
      pos >= Math.max(0.5, effectiveIntro.start) &&
      pos < effectiveIntro.end - 1
    ) {
      autoSkippedIntroRef.current = true;
      showOsdText(`已自动跳过片头至 ${formatShortTs(effectiveIntro.end)}`);
      void mgrRef.current?.seekAndReport(effectiveIntro.end);
    }
    if (
      effectiveOutro &&
      !autoSkippedOutroRef.current &&
      pos > 30 &&
      pos >= effectiveOutro.start &&
      pos < effectiveOutro.end - 1
    ) {
      autoSkippedOutroRef.current = true;
      if (nextEp && playlistLoop) {
        showOsdText("已自动跳过片尾，即将播放下一集");
        void onSwitchEpisode(nextEp);
      } else if (effectiveOutro.end < duration - 2) {
        showOsdText(`已自动跳过片尾至 ${formatShortTs(effectiveOutro.end)}`);
        void mgrRef.current?.seekAndReport(effectiveOutro.end);
      }
    }
  }, [
    pos,
    duration,
    liveUrl,
    skipState.enabled,
    skipState.autoSkip,
    effectiveIntro,
    effectiveOutro,
    nextEp,
    playlistLoop,
    mgrRef,
    showOsdText,
    onSwitchEpisode,
  ]);

  const skipPrompt = useMemo<{ kind: "intro" | "outro"; label: string } | null>(() => {
    if (!skipState.enabled || !duration || liveUrl) return null;
    if (effectiveIntro) {
      const showAt = Math.max(0, effectiveIntro.start - skipState.leadSec);
      if (pos >= showAt && pos < effectiveIntro.end - 1) {
        return { kind: "intro", label: `跳过片头 → ${formatShortTs(effectiveIntro.end)}` };
      }
    }
    if (effectiveOutro) {
      const showAt = Math.max(0, effectiveOutro.start - skipState.leadSec);
      if (pos >= showAt && pos < effectiveOutro.end - 1) {
        return {
          kind: "outro",
          label: nextEp ? "跳过片尾 下一集" : `跳过片尾 → ${formatShortTs(effectiveOutro.end)}`,
        };
      }
    }
    return null;
  }, [skipState.enabled, skipState.leadSec, duration, liveUrl, effectiveIntro, effectiveOutro, pos, nextEp]);

  const handleTriggerSkip = useCallback(() => {
    if (!skipPrompt) return;
    if (skipPrompt.kind === "intro" && effectiveIntro) {
      void mgrRef.current?.seekAndReport(effectiveIntro.end);
      showOsdText(`已跳过片头至 ${formatShortTs(effectiveIntro.end)}`);
    } else if (skipPrompt.kind === "outro" && effectiveOutro) {
      if (nextEp && effectiveOutro.end >= (durationRef.current ?? 0) - 3) {
        void onSwitchEpisode(nextEp);
      } else {
        void mgrRef.current?.seekAndReport(effectiveOutro.end);
        showOsdText(`已跳过片尾至 ${formatShortTs(effectiveOutro.end)}`);
      }
    }
  }, [skipPrompt, effectiveIntro, effectiveOutro, nextEp, durationRef, mgrRef, onSwitchEpisode, showOsdText]);

  const persistManualMarks = useCallback(
    (next: SkipManualState) => {
      if (!guid) return;
      if (next.introEnd <= next.introStart && next.outroEnd <= next.outroStart) return;
      void invoke("skip-manual:set", [
        {
          guid,
          introStart: next.introStart,
          introEnd: next.introEnd,
          outroStart: next.outroStart,
          outroEnd: next.outroEnd,
          totalDuration: durationRef.current ?? 0,
          scope: "episode",
        },
      ]).catch(() => {});
    },
    [guid, durationRef],
  );

  const handleUpdateSkipRange = useCallback(
    (patch: { introStart?: number; introEnd?: number; outroStart?: number; outroEnd?: number }) => {
      setSkipState((s) => {
        const next = { ...s, ...patch };
        persistManualMarks(next);
        return next;
      });
    },
    [persistManualMarks],
  );

  const handleSetSkipLead = useCallback((sec: number) => {
    setSkipState((s) => ({ ...s, leadSec: Math.max(0, Math.min(60, Math.round(sec))) }));
  }, []);

  const handleSetSkipManualDur = useCallback((sec: number) => {
    setSkipState((s) => ({ ...s, manualSkipDurSec: Math.max(5, Math.min(300, Math.round(sec))) }));
  }, []);

  // 读取 ref 避免每秒 4 次随 pos 重建回调
  const handleSkipAction = useCallback(
    (op: SkipOp) => {
      const curPos = mgrRef.current?.engineRef?.position ?? (posRef.current ?? 0);
      const st = skipStateRef.current;
      if (op === "toggle_enabled") {
        setSkipState((s) => {
          const next = !s.enabled;
          showOsdText(next ? "片头片尾跳过：开启" : "片头片尾跳过：关闭");
          return { ...s, enabled: next };
        });
      } else if (op === "toggle_auto") {
        setSkipState((s) => {
          const next = !s.autoSkip;
          showOsdText(next ? "自动跳过片头片尾：开启" : "自动跳过片头片尾：关闭");
          return { ...s, autoSkip: next };
        });
      } else if (op === "test_intro_end") {
        if (st.introEnd > 0) {
          setSkipState((s) => ({ ...s, preSeekPos: curPos }));
          void mgrRef.current?.seekAndReport(st.introEnd);
        }
      } else if (op === "test_outro_start") {
        if (st.outroStart > 0) {
          setSkipState((s) => ({ ...s, preSeekPos: curPos }));
          void mgrRef.current?.seekAndReport(st.outroStart);
        }
      } else if (op === "back_pre_seek") {
        if (st.preSeekPos !== null) {
          void mgrRef.current?.seekAndReport(st.preSeekPos);
          setSkipState((s) => ({ ...s, preSeekPos: null }));
        }
      } else if (op === "clear_marks") {
        setSkipState((s) => ({ ...s, introStart: 0, introEnd: 0, outroStart: 0, outroEnd: 0, preSeekPos: null }));
        setServerSkip(null);
        void invoke("skip-manual:clear", [{ guid }]).catch(() => {});
        showOsdText("已清除全部片头片尾标记");
      }
    },
    [guid, mgrRef, posRef, showOsdText],
  );

  return {
    skipState,
    serverSkip,
    effectiveIntro,
    effectiveOutro,
    skipPrompt,
    resetAutoSkipFlags,
    handleTriggerSkip,
    handleUpdateSkipRange,
    handleSetSkipLead,
    handleSetSkipManualDur,
    handleSkipAction,
  };
}
