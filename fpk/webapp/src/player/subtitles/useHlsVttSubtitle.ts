// player/subtitles/useHlsVttSubtitle.ts —— 飞牛 HLS WebVTT 分片内嵌字幕桥接器。
//
// 背景（对齐飞牛官方网页 VttRenderer / enableVttSegmentation）：
//   飞牛后端在转码流（preset.m3u8）中对「内嵌文本字幕（ASS / SSA / SRT / VTT）」并非硬烧录，
//   而是通过 #EXT-X-MEDIA:TYPE=SUBTITLES 下发 WebVTT 分片字幕轨；hls.js 会将其解析并写入
//   video.textTracks（kind="subtitles"）。
//
// 职责：
//   1. 仅在 enabled=true（选中服务端内嵌文本字幕）时绑定 video.textTracks 中 kind="subtitles" 的轨；
//   2. 将该轨设为 mode="hidden"（隐藏浏览器原生样式，同时持续触发 cuechange/addcue）；
//   3. 实时清洗 activeCues 文本（去 HTML/ASS 标签、拆 \N 换行、双层去重），交由 TextSubtitleOverlay
//      用玩家自定义的字号/位置/颜色/描边/背景/透明度/粗体统一渲染；
//   4. 用 WeakMap 记录每条 VTTCue 原始时间，完整支持实时时间偏移（offsetSec）。

import { useEffect, useRef, useState } from "react";

function cleanVttCueText(raw: string): string[] {
  if (!raw) return [];
  const normalized = raw
    .replace(/\r\n?/g, "\n")
    .replace(/\\N|\\n/g, "\n")
    .replace(/\\h/g, " ")
    // 剥离偶发残留的 ASS override 标签（{\an8} 等）与 HTML/WebVTT 标签（<i>/<c.xxx>）
    .replace(/\{[^}]*\}/g, "")
    .replace(/<[^>]+>/g, "")
    .replace(/&nbsp;/gi, " ")
    .replace(/&amp;/gi, "&")
    .replace(/&lt;/gi, "<")
    .replace(/&gt;/gi, ">")
    .replace(/&quot;/gi, '"');
  return normalized
    .split("\n")
    .map((l) => l.trim())
    .filter(Boolean);
}

function extractActiveLines(track: TextTrack | null): string[] {
  if (!track || !track.activeCues || track.activeCues.length === 0) return [];
  const out: string[] = [];
  const seen = new Set<string>();
  for (let i = 0; i < track.activeCues.length; i++) {
    const cue = track.activeCues[i] as VTTCue | undefined;
    const text = cue && typeof cue.text === "string" ? cue.text : "";
    if (!text) continue;
    for (const line of cleanVttCueText(text)) {
      if (!seen.has(line)) {
        seen.add(line);
        out.push(line);
      }
    }
  }
  return out;
}

function linesEqual(a: string[], b: string[]): boolean {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) {
    if (a[i] !== b[i]) return false;
  }
  return true;
}

export function useHlsVttSubtitle(opts: {
  video: HTMLVideoElement | null;
  enabled: boolean;
  offsetSec: number;
  /** 切集 / 切轨版本号，强制重新探测最新 textTrack */
  revision?: string;
}): string[] {
  const { video, enabled, offsetSec, revision = "" } = opts;
  const [lines, setLines] = useState<string[]>([]);
  const offsetRef = useRef(offsetSec);
  const origTimesRef = useRef<WeakMap<TextTrackCue, { start: number; end: number }>>(new WeakMap());
  const boundTrackRef = useRef<TextTrack | null>(null);
  offsetRef.current = offsetSec;

  const applyOffsetToTrack = (track: TextTrack | null) => {
    if (!track || !track.cues) return;
    const off = offsetRef.current;
    const map = origTimesRef.current;
    for (let i = 0; i < track.cues.length; i++) {
      const cue = track.cues[i];
      let orig = map.get(cue);
      if (!orig) {
        orig = { start: cue.startTime, end: cue.endTime };
        map.set(cue, orig);
      }
      const nextStart = Math.max(0, orig.start + off);
      const nextEnd = Math.max(nextStart + 0.05, orig.end + off);
      if (Math.abs(cue.startTime - nextStart) > 0.01) cue.startTime = nextStart;
      if (Math.abs(cue.endTime - nextEnd) > 0.01) cue.endTime = nextEnd;
    }
  };

  useEffect(() => {
    if (!video || !enabled) {
      boundTrackRef.current = null;
      setLines((prev) => (prev.length === 0 ? prev : []));
      return;
    }

    let disposed = false;
    let activeTrack: TextTrack | null = null;

    const refresh = () => {
      if (disposed || !activeTrack) return;
      applyOffsetToTrack(activeTrack);
      const next = extractActiveLines(activeTrack);
      setLines((prev) => (linesEqual(prev, next) ? prev : next));
    };

    const unbindTrack = () => {
      if (!activeTrack) return;
      try {
        activeTrack.removeEventListener("cuechange", refresh);
      } catch {
        /* ignore */
      }
      activeTrack = null;
      boundTrackRef.current = null;
    };

    const pickAndBind = () => {
      if (disposed || !video.textTracks) return;
      const all = Array.from(video.textTracks).filter(
        (t) => t.kind === "subtitles" || t.kind === "captions",
      );
      if (all.length === 0) return;

      // 优先选择已加载 cues 的轨道；将其他原生轨保持 disabled 防止重复叠字
      const best = all.find((t) => t.cues && t.cues.length > 0) ?? all[all.length - 1];
      for (const t of all) {
        if (t !== best && t.mode !== "disabled") {
          try {
            t.mode = "disabled";
          } catch {
            /* ignore */
          }
        }
      }
      if (best.mode !== "hidden") {
        try {
          best.mode = "hidden";
        } catch {
          /* ignore */
        }
      }
      if (activeTrack !== best) {
        unbindTrack();
        activeTrack = best;
        boundTrackRef.current = best;
        try {
          best.addEventListener("cuechange", refresh);
        } catch {
          /* ignore */
        }
      }
      refresh();
    };

    const onTracksChanged = () => pickAndBind();
    const onVideoEvent = () => {
      pickAndBind();
      refresh();
    };

    try {
      video.textTracks.addEventListener("addtrack", onTracksChanged);
      video.textTracks.addEventListener("change", onTracksChanged);
    } catch {
      /* ignore */
    }
    video.addEventListener("loadedmetadata", onVideoEvent);
    video.addEventListener("seeked", onVideoEvent);
    video.addEventListener("timeupdate", refresh);

    // 轻轮询兜底：HLS 字幕分片异步到达时确保首个 cue 一到达就立刻显示（120ms 高响应）
    const pollId = window.setInterval(() => {
      pickAndBind();
    }, 120);

    pickAndBind();

    return () => {
      disposed = true;
      window.clearInterval(pollId);
      try {
        video.textTracks.removeEventListener("addtrack", onTracksChanged);
        video.textTracks.removeEventListener("change", onTracksChanged);
      } catch {
        /* ignore */
      }
      video.removeEventListener("loadedmetadata", onVideoEvent);
      video.removeEventListener("seeked", onVideoEvent);
      video.removeEventListener("timeupdate", refresh);
      unbindTrack();
      setLines((prev) => (prev.length === 0 ? prev : []));
    };
  }, [video, enabled, revision]);

  // 偏移量实时生效（无需重新绑定 track）
  useEffect(() => {
    if (!enabled || !boundTrackRef.current) return;
    applyOffsetToTrack(boundTrackRef.current);
    const next = extractActiveLines(boundTrackRef.current);
    setLines((prev) => (linesEqual(prev, next) ? prev : next));
  }, [enabled, offsetSec]);

  return lines;
}
