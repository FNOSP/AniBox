// player/hooks/usePlayerSubtitles.ts —— 字幕全生命周期管理 Hook（外挂文本 / 本机抽轨 / HLS VTT / JASSUB ASS / 本地文件 / 在线搜索 / 自动选轨 / 12s 看门狗）。

import { useCallback, useEffect, useRef, useState, type RefObject } from "react";
import type { PlaybackManager, PlaybackSnapshot } from "../PlaybackManager";
import {
  attachJassub,
  isBitmapSubtitleCodec,
  subtitleExtractUrl,
  subtitleProxyUrl,
  type JassubHandle,
} from "../subtitles/JassubSubtitle";
import {
  decodeSubtitleBytes,
  detectSubtitleFormat,
  parseAnySubtitles,
  type SubtitleCue,
} from "../subtitles/subtitleParser";
import {
  DEFAULT_SUBTITLE_STYLE,
  loadSubtitleStyle,
  normalizeSubtitleStyle,
  saveSubtitleStyle,
  type SubtitleAssMode,
  type SubtitleStyle,
} from "../subtitles/subtitleStyle";
import { isTrackExternalText, pickPreferredSubtitle } from "../subtitles/pickPreferredSubtitle";
import { loadSubtitleOffset, saveSubtitleOffset } from "../subtitles/subtitleOffsetStore";
import { useHlsVttSubtitle } from "../subtitles/useHlsVttSubtitle";
import { useDirectHlsVtt, type HlsVttFragment } from "../subtitles/useDirectHlsVtt";
import type { BytesDownloadedSubtitle, NasDownloadedSubtitle } from "../../components/common/SubtitlePickerModal";

export const EMBEDDED_SUB_LOCKED_TIP = "由于浏览器限制，无法使用内嵌字幕";
const EMBEDDED_SUB_TIMEOUT_MS = 12000;

export function usePlayerSubtitles({
  activeGuid,
  activeMediaGuid,
  retryKey,
  booting,
  videoEl,
  snap,
  mgrRef,
  jassubRef,
  showOsdText,
}: {
  activeGuid: string;
  activeMediaGuid?: string;
  retryKey: number;
  booting: boolean;
  videoEl: HTMLVideoElement | null;
  snap: PlaybackSnapshot | null;
  mgrRef: RefObject<PlaybackManager | null>;
  jassubRef: RefObject<JassubHandle | null>;
  showOsdText: (text: string, durationMs?: number) => void;
}) {
  const [activeSubGuid, setActiveSubGuid] = useState<string | null>(null);
  const [subLoadingGuid, setSubLoadingGuid] = useState<string | null>(null);
  const [localSubName, setLocalSubName] = useState("");
  const [subSearchOpen, setSubSearchOpen] = useState(false);
  const [textCues, setTextCues] = useState<SubtitleCue[]>([]);
  const [hlsVttFrags, setHlsVttFrags] = useState<HlsVttFragment[]>([]);
  const [subStyle, setSubStyle] = useState<SubtitleStyle>(() => loadSubtitleStyle());
  const [subOffsetSec, setSubOffsetSec] = useState(0);

  const subOffsetRef = useRef(0);
  subOffsetRef.current = subOffsetSec;
  const subOffsetTrackKeyRef = useRef("");
  const activeSubRawRef = useRef<{ text: string; formatHint: string } | null>(null);
  const embeddedSubWatchdogRef = useRef<number | null>(null);
  const embeddedSubPendingGuidRef = useRef<string | null>(null);
  const subLoadSeqRef = useRef(0);
  const subAbortRef = useRef<AbortController | null>(null);
  const subCacheRef = useRef<Map<string, string>>(new Map());
  const userTouchedSubRef = useRef(false);
  const autoSubMountedForRef = useRef("");
  const subAssModeRef = useRef<SubtitleAssMode>(subStyle.assMode);
  const subOpacityRef = useRef<number>(subStyle.opacity);
  subAssModeRef.current = subStyle.assMode;
  subOpacityRef.current = subStyle.opacity;

  const embeddedSubLocked = Boolean(snap?.isCloudMedia && snap?.badge.state !== "transcode");

  useEffect(() => saveSubtitleStyle(subStyle), [subStyle]);

  const clearEmbeddedSubWatchdog = useCallback(() => {
    if (embeddedSubWatchdogRef.current !== null) {
      window.clearTimeout(embeddedSubWatchdogRef.current);
      embeddedSubWatchdogRef.current = null;
    }
    embeddedSubPendingGuidRef.current = null;
  }, []);

  const resetForSession = useCallback(() => {
    setActiveSubGuid(null);
    setSubLoadingGuid(null);
    setLocalSubName("");
    setTextCues([]);
    setHlsVttFrags([]);
    activeSubRawRef.current = null;
    userTouchedSubRef.current = false;
    autoSubMountedForRef.current = "";
    clearEmbeddedSubWatchdog();
    subOffsetTrackKeyRef.current = "";
    subOffsetRef.current = 0;
    setSubOffsetSec(0);
  }, [clearEmbeddedSubWatchdog]);

  const restoreSubOffsetForTrack = useCallback(
    (trackKey: string) => {
      subOffsetTrackKeyRef.current = trackKey;
      const saved = trackKey ? loadSubtitleOffset(activeGuid, trackKey) : 0;
      subOffsetRef.current = saved;
      setSubOffsetSec(saved);
    },
    [activeGuid],
  );

  const patchSubStyle = useCallback((patch: Partial<SubtitleStyle>) => {
    setSubStyle((cur) => normalizeSubtitleStyle({ ...cur, ...patch }));
  }, []);

  const resetSubStyle = useCallback(() => {
    setSubStyle({ ...DEFAULT_SUBTITLE_STYLE });
  }, []);

  const applyStepSubOffset = useCallback(
    (delta: number | null) => {
      setSubOffsetSec((v) => {
        const next = delta === null ? 0 : Math.round((v + delta) * 10) / 10;
        subOffsetRef.current = next;
        if (subOffsetTrackKeyRef.current) {
          saveSubtitleOffset(activeGuid, subOffsetTrackKeyRef.current, next);
        }
        const label =
          Math.abs(next) < 0.05
            ? "字幕偏移：已清零"
            : `字幕偏移：${next > 0 ? `+${next.toFixed(1)} 秒（延后）` : `${next.toFixed(1)} 秒（提前）`}`;
        showOsdText(label);
        return next;
      });
    },
    [activeGuid, showOsdText],
  );

  useEffect(() => {
    return () => {
      clearEmbeddedSubWatchdog();
      subAbortRef.current?.abort();
      subAbortRef.current = null;
    };
  }, [clearEmbeddedSubWatchdog]);

  const disableNativeVideoTracks = useCallback(() => {
    const v = mgrRef.current?.engineRef?.videoElement;
    if (!v || !v.textTracks) return;
    try {
      for (let i = 0; i < v.textTracks.length; i++) {
        v.textTracks[i].mode = "disabled";
      }
    } catch {
      /* ignore */
    }
  }, [mgrRef]);

  const mountSubtitleContent = useCallback(
    async (
      text: string,
      formatHint?: string,
      expectedSeq?: number,
      assModeOverride?: SubtitleAssMode,
    ): Promise<{ ok: boolean; cueCount: number; engine: "jassub" | "text" }> => {
      const isStale = () => expectedSeq !== undefined && subLoadSeqRef.current !== expectedSeq;
      disableNativeVideoTracks();
      const fmt = detectSubtitleFormat(text, formatHint);
      const effectiveAssMode = assModeOverride ?? subAssModeRef.current;

      if (fmt === "ass" && effectiveAssMode === "native") {
        setTextCues([]);
        const video = mgrRef.current?.engineRef?.videoElement;
        if (video) {
          if (jassubRef.current && !jassubRef.current.isAttachedTo(video)) {
            jassubRef.current.detach();
            (jassubRef as { current: JassubHandle | null }).current = null;
          }
          if (!jassubRef.current) {
            const handle = await attachJassub(video);
            if (isStale()) {
              handle?.detach();
              return { ok: false, cueCount: 0, engine: "jassub" };
            }
            (jassubRef as { current: JassubHandle | null }).current = handle;
          }
          if (isStale()) return { ok: false, cueCount: 0, engine: "jassub" };
          if (jassubRef.current) {
            jassubRef.current.setContent(text);
            jassubRef.current.setTimeOffset(subOffsetRef.current);
            jassubRef.current.setOpacity(subOpacityRef.current);
            return { ok: true, cueCount: 1, engine: "jassub" };
          }
        }
      }

      if (isStale()) return { ok: false, cueCount: 0, engine: "text" };
      jassubRef.current?.clear();
      const { cues } = parseAnySubtitles(text, formatHint);
      setTextCues(cues);
      return { ok: cues.length > 0, cueCount: cues.length, engine: "text" };
    },
    [disableNativeVideoTracks, jassubRef, mgrRef],
  );

  const loadSubtitleTrack = useCallback(
    async (guid: string | null, opts?: { auto?: boolean; noTranscodeFallback?: boolean }) => {
      const seq = ++subLoadSeqRef.current;
      clearEmbeddedSubWatchdog();
      subAbortRef.current?.abort();
      subAbortRef.current = null;
      const isAuto = !!opts?.auto;
      const noTranscodeFallback = !!opts?.noTranscodeFallback;
      if (!isAuto) userTouchedSubRef.current = true;
      setLocalSubName("");

      if (!guid) {
        activeSubRawRef.current = null;
        restoreSubOffsetForTrack("");
        setActiveSubGuid(null);
        setSubLoadingGuid(null);
        jassubRef.current?.clear();
        setTextCues([]);
        disableNativeVideoTracks();
        if (mgrRef.current?.snapshot().currentBurnInSubGuid) {
          void mgrRef.current.switchBurnInSubtitle(null).catch(() => {});
        }
        if (!isAuto) showOsdText("字幕：关闭");
        return;
      }

      const track = snap?.subtitleTracks.find((t) => t.guid === guid);
      const trackLabel = track?.title || track?.language || "字幕";
      const codecHint = track?.format || track?.codec || "";
      const isBitmap = !!track?.isBitmap || isBitmapSubtitleCodec(codecHint);
      const isEmbedded = !!track && !track.isExternal && !track.url;

      if ((isEmbedded || isBitmap) && embeddedSubLocked) {
        if (!isAuto) showOsdText(EMBEDDED_SUB_LOCKED_TIP, 2800);
        return;
      }

      restoreSubOffsetForTrack(guid);

      const armEmbeddedFallbackWatchdog = (targetGuid: string) => {
        clearEmbeddedSubWatchdog();
        embeddedSubPendingGuidRef.current = targetGuid;
        embeddedSubWatchdogRef.current = window.setTimeout(() => {
          embeddedSubWatchdogRef.current = null;
          if (subLoadSeqRef.current !== seq || embeddedSubPendingGuidRef.current !== targetGuid) return;
          embeddedSubPendingGuidRef.current = null;
          const allTracks = mgrRef.current?.snapshot().subtitleTracks ?? snap?.subtitleTracks ?? [];
          const extTracks = allTracks.filter(isTrackExternalText);
          const pickedExt = pickPreferredSubtitle(extTracks) ?? extTracks[0] ?? null;
          if (pickedExt) {
            console.warn("[subtitle] 内嵌字幕超时未出字，自动切换外挂字幕:", pickedExt.title || pickedExt.guid);
            showOsdText("内嵌字幕加载超时，已自动切换外挂字幕", 3200);
            void loadSubtitleTrack(pickedExt.guid, { auto: true });
            return;
          }
          console.warn("[subtitle] 内嵌字幕超时未出字且无可用外挂字幕，已停止加载:", targetGuid);
          activeSubRawRef.current = null;
          setActiveSubGuid(null);
          setSubLoadingGuid(null);
          if (mgrRef.current?.snapshot().currentBurnInSubGuid) {
            void mgrRef.current.switchBurnInSubtitle(null).catch(() => {});
          }
          showOsdText("内嵌字幕加载超时，请搜索在线字幕或加载外挂字幕", 3400);
        }, EMBEDDED_SUB_TIMEOUT_MS);
      };

      const enableServerEmbeddedSub = async (mode: "vtt" | "burnin", hint: string) => {
        activeSubRawRef.current = null;
        jassubRef.current?.clear();
        setTextCues([]);
        setActiveSubGuid(guid);
        setSubLoadingGuid(guid);
        if (!isAuto) showOsdText(`${hint}：${trackLabel}…`, 3200);
        try {
          await mgrRef.current?.switchBurnInSubtitle(guid, {
            mode,
            subtitleIndex: track?.index,
          });
          if (subLoadSeqRef.current !== seq) return false;
          setSubLoadingGuid(null);
          if (mode === "vtt") {
            armEmbeddedFallbackWatchdog(guid);
          }
          if (!isAuto) {
            showOsdText(
              mode === "burnin" ? `位图字幕已启用：${trackLabel}` : `内嵌字幕已启用：${trackLabel}`,
            );
          }
          return true;
        } catch (subErr: any) {
          if (subLoadSeqRef.current !== seq) return false;
          console.warn("[subtitle] 服务端内嵌字幕加载失败:", subErr);
          clearEmbeddedSubWatchdog();
          const extTracks = (snap?.subtitleTracks ?? []).filter(isTrackExternalText);
          const pickedExt = pickPreferredSubtitle(extTracks) ?? extTracks[0] ?? null;
          if (pickedExt) {
            showOsdText("内嵌字幕不可用，已自动切换外挂字幕", 3000);
            void loadSubtitleTrack(pickedExt.guid, { auto: true });
            return false;
          }
          setActiveSubGuid(null);
          setSubLoadingGuid(null);
          if (!isAuto) showOsdText(`字幕加载失败：${subErr?.message ?? subErr}`, 3200);
          return false;
        }
      };

      if (isBitmap) {
        if (noTranscodeFallback) return;
        await enableServerEmbeddedSub("burnin", "正在加载位图字幕");
        return;
      }
      if (isEmbedded && (snap?.isCloudMedia || snap?.badge.state === "transcode")) {
        if (noTranscodeFallback) return;
        await enableServerEmbeddedSub("vtt", "正在加载内嵌字幕");
        return;
      }

      setActiveSubGuid(guid);
      setSubLoadingGuid(guid);
      if (!isAuto && !subCacheRef.current.has(guid)) {
        showOsdText(`正在加载字幕：${trackLabel}…`, 2500);
      }

      const ac = new AbortController();
      subAbortRef.current = ac;
      const fetchTimeoutMs = isEmbedded ? 15000 : isAuto ? 10000 : 30000;
      let timedOut = false;
      const timer = window.setTimeout(() => {
        timedOut = true;
        ac.abort();
      }, fetchTimeoutMs);

      try {
        let text = subCacheRef.current.get(guid);
        if (text === undefined) {
          let fetchUrl = subtitleProxyUrl(guid);
          if (isEmbedded) {
            const mediaGuid = snap?.mediaGuid || activeMediaGuid || "";
            if (!mediaGuid) throw new Error("缺少 mediaGuid");
            const embeddedTracks = (snap?.subtitleTracks ?? []).filter((t) => !t.isExternal && !t.url);
            const subOrder = Math.max(0, embeddedTracks.findIndex((t) => t.guid === guid));
            const startSec =
              mgrRef.current?.resolveResumeAwarePosition?.() ||
              mgrRef.current?.engineRef?.position ||
              mgrRef.current?.snapshot().positionSec ||
              0;
            fetchUrl = subtitleExtractUrl(guid, {
              mediaGuid,
              subIndex: typeof track?.index === "number" ? track.index : undefined,
              subOrder,
              codec: codecHint,
              startSec,
              localOnly: true,
            });
          }
          const res = await fetch(fetchUrl, { credentials: "include", signal: ac.signal });
          if (!res.ok) {
            let errDetail = `HTTP ${res.status}`;
            try {
              const j = await res.json();
              if (j?.error) errDetail = String(j.error);
            } catch {
              /* ignore */
            }
            throw new Error(errDetail);
          }
          const isStreamingExtract =
            isEmbedded && res.headers.get("X-Sub-Extract-Cache") === "STREAM" && !!res.body;
          if (isStreamingExtract && res.body) {
            window.clearTimeout(timer);
            let firstCueTimer: number | null = window.setTimeout(() => {
              timedOut = true;
              ac.abort();
            }, 15000);
            const clearFirstCueTimer = () => {
              if (firstCueTimer !== null) {
                window.clearTimeout(firstCueTimer);
                firstCueTimer = null;
              }
            };
            if (mgrRef.current?.snapshot().currentBurnInSubGuid) {
              void mgrRef.current.switchBurnInSubtitle(null).catch(() => {});
            }
            const reader = res.body.getReader();
            const decoder = new TextDecoder("utf-8");
            let acc = "";
            let lastFlushAt = 0;
            let firstShown = false;
            try {
              while (true) {
                const { done, value } = await reader.read();
                if (subLoadSeqRef.current !== seq) {
                  void reader.cancel();
                  return;
                }
                if (done) break;
                acc += decoder.decode(value, { stream: true });
                const now = performance.now();
                if (acc.length > 0 && (!firstShown || now - lastFlushAt >= 120)) {
                  const { cues } = parseAnySubtitles(acc, codecHint);
                  if (cues.length > 0) {
                    lastFlushAt = now;
                    activeSubRawRef.current = { text: acc, formatHint: codecHint };
                    setTextCues(cues);
                    if (!firstShown) {
                      firstShown = true;
                      clearFirstCueTimer();
                      setSubLoadingGuid(null);
                      if (!isAuto) showOsdText(`字幕：${trackLabel}`);
                    }
                  }
                }
              }
              acc += decoder.decode();
            } finally {
              clearFirstCueTimer();
              reader.releaseLock();
            }
            text = acc;
            if (!text.trim()) throw new Error("字幕内容为空");
            const finalParsed = parseAnySubtitles(text, codecHint);
            if (finalParsed.cues.length === 0) throw new Error("未抽取到有效字幕行");
            activeSubRawRef.current = { text, formatHint: codecHint };
            setTextCues(finalParsed.cues);
            setSubLoadingGuid(null);
            if (!firstShown && !isAuto) showOsdText(`字幕：${trackLabel}`);
            if (subCacheRef.current.size >= 16) {
              const oldestKey = subCacheRef.current.keys().next().value;
              if (oldestKey) subCacheRef.current.delete(oldestKey);
            }
            subCacheRef.current.set(guid, text);
            return;
          } else {
            const buf = await res.arrayBuffer();
            text = decodeSubtitleBytes(buf);
            if (!text.trim()) throw new Error("字幕内容为空");
          }
          const precheck = parseAnySubtitles(text, codecHint);
          if (precheck.cues.length > 0) {
            if (subCacheRef.current.size >= 16) {
              const oldestKey = subCacheRef.current.keys().next().value;
              if (oldestKey) subCacheRef.current.delete(oldestKey);
            }
            subCacheRef.current.set(guid, text);
          }
        }
        if (subLoadSeqRef.current !== seq) return;

        if (mgrRef.current?.snapshot().currentBurnInSubGuid) {
          void mgrRef.current.switchBurnInSubtitle(null).catch(() => {});
        }

        activeSubRawRef.current = { text, formatHint: codecHint };
        const mounted = await mountSubtitleContent(text, codecHint, seq);
        if (subLoadSeqRef.current !== seq) return;
        setSubLoadingGuid(null);

        if (!mounted.ok) {
          if (isEmbedded && !noTranscodeFallback) {
            window.clearTimeout(timer);
            await enableServerEmbeddedSub("vtt", "正在加载内嵌字幕");
            return;
          }
          activeSubRawRef.current = null;
          setActiveSubGuid(null);
          if (!isAuto) showOsdText("字幕内容格式异常，未能解析出字幕行", 2800);
          return;
        }
        if (!isAuto) showOsdText(`字幕：${trackLabel}`);
      } catch (e: any) {
        if (subLoadSeqRef.current !== seq) return;
        if (isEmbedded && !noTranscodeFallback) {
          window.clearTimeout(timer);
          if (subAbortRef.current === ac) subAbortRef.current = null;
          await enableServerEmbeddedSub("vtt", "正在加载内嵌字幕");
          return;
        }
        console.warn("[subtitle] 前端拉取外挂字幕失败:", e);
        activeSubRawRef.current = null;
        setSubLoadingGuid(null);
        setActiveSubGuid(null);
        if (!isAuto) {
          const reason = timedOut ? "请求超时" : String(e?.message || "加载失败");
          showOsdText(`字幕加载失败：${reason}`, 3200);
        }
      } finally {
        window.clearTimeout(timer);
        if (subAbortRef.current === ac) subAbortRef.current = null;
      }
    },
    [
      snap?.subtitleTracks,
      snap?.mediaGuid,
      snap?.isCloudMedia,
      snap?.badge.state,
      embeddedSubLocked,
      activeMediaGuid,
      jassubRef,
      mgrRef,
      mountSubtitleContent,
      disableNativeVideoTracks,
      clearEmbeddedSubWatchdog,
      restoreSubOffsetForTrack,
      showOsdText,
    ],
  );

  const handleNasSubtitleDownloaded = useCallback(
    (sub: NasDownloadedSubtitle) => {
      mgrRef.current?.appendExternalSubtitleTrack({
        guid: sub.guid,
        title: sub.title,
        language: sub.language,
        codec: sub.format,
        format: sub.format,
        isDefault: false,
        isExternal: true,
      });
      void loadSubtitleTrack(sub.guid);
    },
    [mgrRef, loadSubtitleTrack],
  );

  const handleBytesSubtitleDownloaded = useCallback(
    async (sub: BytesDownloadedSubtitle) => {
      const seq = ++subLoadSeqRef.current;
      try {
        const binStr = atob(sub.dataBase64);
        const bytes = new Uint8Array(binStr.length);
        for (let i = 0; i < binStr.length; i++) bytes[i] = binStr.charCodeAt(i);
        const text = decodeSubtitleBytes(bytes.buffer);
        if (subLoadSeqRef.current !== seq) return;
        if (mgrRef.current?.snapshot().currentBurnInSubGuid) {
          void mgrRef.current.switchBurnInSubtitle(null).catch(() => {});
        }
        clearEmbeddedSubWatchdog();
        setLocalSubName(sub.title);
        setActiveSubGuid("__local__");
        setSubLoadingGuid(null);
        restoreSubOffsetForTrack(`local:${sub.title}`);
        userTouchedSubRef.current = true;
        activeSubRawRef.current = { text, formatHint: sub.title };
        const mounted = await mountSubtitleContent(text, sub.title, seq);
        if (subLoadSeqRef.current !== seq) return;
        if (!mounted.ok) {
          showOsdText("字幕解析失败：未识别到有效字幕行", 2800);
          return;
        }
        showOsdText(`已加载字幕：${sub.title}`);
      } catch {
        if (subLoadSeqRef.current !== seq) return;
        showOsdText("字幕解码失败");
      }
    },
    [mgrRef, mountSubtitleContent, clearEmbeddedSubWatchdog, restoreSubOffsetForTrack, showOsdText],
  );

  const handleLocalSubtitleFile = useCallback(
    async (file: File) => {
      const seq = ++subLoadSeqRef.current;
      try {
        const buf = await file.arrayBuffer();
        const text = decodeSubtitleBytes(buf);
        if (subLoadSeqRef.current !== seq) return;
        if (mgrRef.current?.snapshot().currentBurnInSubGuid) {
          void mgrRef.current.switchBurnInSubtitle(null).catch(() => {});
        }
        clearEmbeddedSubWatchdog();
        setLocalSubName(file.name);
        setActiveSubGuid("__local__");
        setSubLoadingGuid(null);
        restoreSubOffsetForTrack(`local:${file.name}`);
        userTouchedSubRef.current = true;
        activeSubRawRef.current = { text, formatHint: file.name };
        const mounted = await mountSubtitleContent(text, file.name, seq);
        if (subLoadSeqRef.current !== seq) return;
        if (!mounted.ok) {
          showOsdText("本地字幕解析失败：未识别到有效字幕行", 2800);
          return;
        }
        showOsdText(`已加载字幕：${file.name}`);
      } catch {
        if (subLoadSeqRef.current !== seq) return;
        showOsdText("本地字幕解析失败");
      }
    },
    [mgrRef, mountSubtitleContent, clearEmbeddedSubWatchdog, restoreSubOffsetForTrack, showOsdText],
  );

  const handleCycleSub = useCallback(
    (dir: 1 | -1) => {
      const tracks = snap?.subtitleTracks ?? [];
      if (tracks.length === 0) {
        showOsdText("无字幕");
        return;
      }
      const usableTracks = embeddedSubLocked ? tracks.filter(isTrackExternalText) : tracks;
      if (usableTracks.length === 0) {
        showOsdText(EMBEDDED_SUB_LOCKED_TIP, 2800);
        return;
      }
      const ids: Array<string | null> = [null, ...usableTracks.map((t) => t.guid)];
      const curIdx = ids.indexOf(activeSubGuid);
      const nextIdx = (curIdx + dir + ids.length) % ids.length;
      void loadSubtitleTrack(ids[nextIdx]);
    },
    [snap?.subtitleTracks, embeddedSubLocked, activeSubGuid, loadSubtitleTrack, showOsdText],
  );

  // 自动挂载首选字幕
  useEffect(() => {
    if (booting || !videoEl || !snap) return;
    if (userTouchedSubRef.current) return;
    const tracks = snap.subtitleTracks ?? [];
    if (tracks.length === 0) return;
    const modeTag = snap.badge.state === "transcode" ? "tc" : "dr";
    const mountKey = `${activeGuid}#${retryKey}#${modeTag}`;
    if (autoSubMountedForRef.current === mountKey) return;
    autoSubMountedForRef.current = mountKey;

    if (activeSubGuid && activeSubRawRef.current) return;

    const extTracks = tracks.filter(isTrackExternalText);
    const pickedExt = pickPreferredSubtitle(extTracks);
    if (pickedExt) {
      void loadSubtitleTrack(pickedExt.guid, { auto: true });
      return;
    }
    if (embeddedSubLocked) return;

    const pickedAny = pickPreferredSubtitle(tracks);
    if (!pickedAny) return;
    if (snap.badge.state === "transcode") {
      void loadSubtitleTrack(pickedAny.guid, { auto: true });
    } else if (!pickedAny.isBitmap && !isBitmapSubtitleCodec(pickedAny.format || pickedAny.codec || "")) {
      void loadSubtitleTrack(pickedAny.guid, { auto: true });
    }
  }, [booting, videoEl, snap?.subtitleTracks, snap?.badge.state, embeddedSubLocked, activeGuid, retryKey, activeSubGuid, loadSubtitleTrack]);

  // 服务端降级关闭内嵌字幕时同步 UI 选中态
  useEffect(() => {
    if (!snap || !activeSubGuid || activeSubGuid === "__local__") return;
    if (activeSubRawRef.current) return;
    const cur = snap.subtitleTracks.find((t) => t.guid === activeSubGuid);
    if (!cur) return;
    const isEmbeddedOrBitmap =
      !!cur.isBitmap ||
      isBitmapSubtitleCodec(cur.format || cur.codec || "") ||
      (!cur.isExternal && !cur.url);
    if (isEmbeddedOrBitmap && !subLoadingGuid && snap.currentServerSubMode === "none" && !snap.currentBurnInSubGuid) {
      setActiveSubGuid(null);
    }
  }, [snap?.currentServerSubMode, snap?.currentBurnInSubGuid, snap?.subtitleTracks, activeSubGuid, subLoadingGuid]);

  // 切换 ASS 渲染方式时即时热重挂当前字幕
  useEffect(() => {
    const raw = activeSubRawRef.current;
    if (!raw) return;
    if (detectSubtitleFormat(raw.text, raw.formatHint) !== "ass") return;
    void mountSubtitleContent(raw.text, raw.formatHint, subLoadSeqRef.current, subStyle.assMode);
  }, [subStyle.assMode, mountSubtitleContent]);

  useEffect(() => {
    jassubRef.current?.setTimeOffset(subOffsetSec);
  }, [jassubRef, subOffsetSec]);

  useEffect(() => {
    jassubRef.current?.setOpacity(subStyle.opacity);
  }, [jassubRef, subStyle.opacity]);

  const hlsVttEnabled = snap?.currentServerSubMode === "vtt" && !!activeSubGuid && !localSubName;
  const handleHlsSubSessionExpired = useCallback(() => {
    mgrRef.current?.engineRef?.refreshHlsSubtitleTrack?.();
  }, [mgrRef]);
  const directHlsVttCues = useDirectHlsVtt({
    video: videoEl,
    fragments: hlsVttFrags,
    enabled: hlsVttEnabled,
    offsetSec: subOffsetSec,
    revision: `${activeGuid}:${activeSubGuid ?? ""}:${snap?.currentServerSubMode ?? "none"}`,
    onSessionExpired: handleHlsSubSessionExpired,
  });
  const hlsVttLines = useHlsVttSubtitle({
    video: videoEl,
    enabled: hlsVttEnabled && hlsVttFrags.length === 0,
    offsetSec: subOffsetSec,
    revision: `${activeGuid}:${activeSubGuid ?? ""}:${snap?.currentServerSubMode ?? "none"}`,
  });
  const effectiveCues = textCues.length > 0 ? textCues : directHlsVttCues;

  useEffect(() => {
    if (!embeddedSubPendingGuidRef.current) return;
    if (directHlsVttCues.length > 0 || hlsVttLines.length > 0 || textCues.length > 0) {
      clearEmbeddedSubWatchdog();
    }
  }, [directHlsVttCues.length, hlsVttLines.length, textCues.length, clearEmbeddedSubWatchdog]);

  return {
    activeSubGuid,
    subLoadingGuid,
    localSubName,
    subSearchOpen,
    setSubSearchOpen,
    subStyle,
    setSubStyle,
    subOffsetSec,
    embeddedSubLocked,
    effectiveCues,
    hlsVttLines,
    setHlsVttFrags,
    resetForSession,
    patchSubStyle,
    resetSubStyle,
    applyStepSubOffset,
    loadSubtitleTrack,
    handleCycleSub,
    handleNasSubtitleDownloaded,
    handleBytesSubtitleDownloaded,
    handleLocalSubtitleFile,
  };
}
