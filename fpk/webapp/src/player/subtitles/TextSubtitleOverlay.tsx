// player/subtitles/TextSubtitleOverlay.tsx —— SRT / WebVTT / ASS 清晰文本字幕覆盖层。
// 支持顶部/底部双区对齐、自定义字号、底距、颜色、描边、背景底框、透明度、加粗与底栏动态抬升；
// 优先采用 video.requestVideoFrameCallback(metadata.mediaTime) 与画面合成帧精确 0 帧差同步，
// 仅在当前命中的字幕内容真正发生变化时更新 React 状态，消除 timeupdate 倒拨与 30ms 死区滞后。

import { memo, useEffect, useRef, useState } from "react";
import { findActiveCues, type SubtitleCue } from "./subtitleParser";
import { buildSubtitleTextShadow, type SubtitleStyle } from "./subtitleStyle";

type VideoFrameCallbackMeta = {
  mediaTime: number;
};

type VideoWithRvfc = HTMLVideoElement & {
  requestVideoFrameCallback?: (cb: (now: DOMHighResTimeStamp, meta: VideoFrameCallbackMeta) => void) => number;
  cancelVideoFrameCallback?: (handle: number) => void;
};

function sameActiveCues(a: SubtitleCue[], b: SubtitleCue[]): boolean {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) {
    if (
      a[i].start !== b[i].start ||
      a[i].end !== b[i].end ||
      a[i].text !== b[i].text ||
      a[i].align !== b[i].align
    ) {
      return false;
    }
  }
  return true;
}

export const TextSubtitleOverlay = memo(function TextSubtitleOverlay({
  cues,
  liveLines = [],
  currentSec,
  video,
  offsetSec,
  style,
  osdRaised,
}: {
  cues: SubtitleCue[];
  /** 来自 HLS WebVTT 分片内嵌字幕的实时文本行（与 cues 共用全部自定义样式） */
  liveLines?: string[];
  currentSec: number;
  /** 绑定真实 <video> 实例，使用 requestVideoFrameCallback / rAF 逐帧精确同步 */
  video?: HTMLVideoElement | null;
  offsetSec: number;
  style: SubtitleStyle;
  osdRaised: boolean;
}) {
  const [active, setActive] = useState<SubtitleCue[]>(() =>
    findActiveCues(cues, video && Number.isFinite(video.currentTime) ? video.currentTime : currentSec, offsetSec),
  );
  const cuesRef = useRef(cues);
  const offsetRef = useRef(offsetSec);
  const prevActiveRef = useRef<SubtitleCue[]>(active);
  cuesRef.current = cues;
  offsetRef.current = offsetSec;

  // 无绑定 video 时的兜底同步（例如测试或视频元素尚未挂载）
  useEffect(() => {
    if (video) return;
    const next = findActiveCues(cues, currentSec, offsetSec);
    if (!sameActiveCues(prevActiveRef.current, next)) {
      prevActiveRef.current = next;
      setActive(next);
    }
  }, [video, cues, currentSec, offsetSec]);

  // 字幕轨道切换或用户调整时间偏移时，立刻按当前最新播放时刻刷新（暂停态亦 0ms 生效）
  useEffect(() => {
    if (!video) return;
    const t = Number.isFinite(video.currentTime) ? video.currentTime : currentSec;
    const next = findActiveCues(cues, t, offsetSec);
    if (!sameActiveCues(prevActiveRef.current, next)) {
      prevActiveRef.current = next;
      setActive(next);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [video, cues, offsetSec]);

  // 绑定真实 <video>：优先用 requestVideoFrameCallback 锚定当前合成视频帧的 mediaTime，
  // 彻底避免被滞后的 React currentSec (timeupdate) 倒拨，并仅在台词变化时触发重渲染。
  const hasCues = cues.length > 0;
  useEffect(() => {
    if (!video || !hasCues) {
      if (prevActiveRef.current.length > 0) {
        prevActiveRef.current = [];
        setActive([]);
      }
      return;
    }

    const v = video as VideoWithRvfc;
    let disposed = false;
    let rvfcId = 0;
    let rafId = 0;

    const syncAt = (sec: number) => {
      if (disposed || !Number.isFinite(sec)) return;
      const next = findActiveCues(cuesRef.current, sec, offsetRef.current);
      if (!sameActiveCues(prevActiveRef.current, next)) {
        prevActiveRef.current = next;
        setActive(next);
      }
    };

    const syncFromVideo = () => syncAt(v.currentTime);

    const hasRvfc = typeof v.requestVideoFrameCallback === "function";
    const scheduleRvfc = () => {
      if (disposed || !v.requestVideoFrameCallback) return;
      rvfcId = v.requestVideoFrameCallback((_now, meta) => {
        const frameTime =
          meta && typeof meta.mediaTime === "number" && Number.isFinite(meta.mediaTime)
            ? meta.mediaTime
            : v.currentTime;
        syncAt(frameTime);
        scheduleRvfc();
      });
    };

    const scheduleRaf = () => {
      if (disposed) return;
      syncFromVideo();
      rafId = window.requestAnimationFrame(scheduleRaf);
    };

    if (hasRvfc) {
      scheduleRvfc();
    } else {
      rafId = window.requestAnimationFrame(scheduleRaf);
    }

    v.addEventListener("seeked", syncFromVideo);
    v.addEventListener("seeking", syncFromVideo);
    v.addEventListener("playing", syncFromVideo);
    v.addEventListener("pause", syncFromVideo);
    v.addEventListener("ratechange", syncFromVideo);
    v.addEventListener("loadedmetadata", syncFromVideo);
    // rVFC 仅在有新视频帧绘制时回调；补充 timeupdate 覆盖极低帧率或静止画面段落的台词边界
    v.addEventListener("timeupdate", syncFromVideo);
    syncFromVideo();

    return () => {
      disposed = true;
      if (rvfcId && typeof v.cancelVideoFrameCallback === "function") {
        try {
          v.cancelVideoFrameCallback(rvfcId);
        } catch {
          /* ignore */
        }
      }
      if (rafId) {
        window.cancelAnimationFrame(rafId);
      }
      v.removeEventListener("seeked", syncFromVideo);
      v.removeEventListener("seeking", syncFromVideo);
      v.removeEventListener("playing", syncFromVideo);
      v.removeEventListener("pause", syncFromVideo);
      v.removeEventListener("ratechange", syncFromVideo);
      v.removeEventListener("loadedmetadata", syncFromVideo);
      v.removeEventListener("timeupdate", syncFromVideo);
    };
  }, [video, hasCues]);

  const hasLive = liveLines.length > 0;
  if (active.length === 0 && !hasLive) return null;

  const topCues = active.filter((c) => c.align === "top");
  const bottomCues = active.filter((c) => c.align !== "top");

  const lineStyle: React.CSSProperties = {
    color: style.color,
    fontWeight: style.bold ? 700 : 500,
    textShadow: buildSubtitleTextShadow(style.outline),
    backgroundColor: style.bgOpacity > 0 ? `rgba(0, 0, 0, ${style.bgOpacity})` : "transparent",
    padding: style.bgOpacity > 0 ? "3px 12px" : "2px 10px",
  };

  const fontSizePx = `${Math.round(24 * style.fontScale)}px`;

  return (
    <>
      {topCues.length > 0 && (
        <div
          className="mpv-sub-overlay is-top"
          style={{
            top: `${Math.max(4, Math.min(20, Math.round(style.bottomPct * 0.75)))}%`,
            fontSize: fontSizePx,
            opacity: style.opacity,
          }}
          aria-live="off"
        >
          {topCues.map((c, idx) => (
            <div key={`t-${c.start}-${idx}`} className="mpv-sub-line" style={lineStyle}>
              {c.text.split("\n").map((line, li) => (
                <div key={li}>{line}</div>
              ))}
            </div>
          ))}
        </div>
      )}
      {(bottomCues.length > 0 || hasLive) && (
        <div
          className={`mpv-sub-overlay${osdRaised ? " osd-up" : ""}`}
          style={{
            bottom: `${Math.max(3, Math.min(35, style.bottomPct))}%`,
            fontSize: fontSizePx,
            opacity: style.opacity,
          }}
          aria-live="off"
        >
          {bottomCues.map((c, idx) => (
            <div key={`b-${c.start}-${idx}`} className="mpv-sub-line" style={lineStyle}>
              {c.text.split("\n").map((line, li) => (
                <div key={li}>{line}</div>
              ))}
            </div>
          ))}
          {hasLive && (
            <div className="mpv-sub-line" style={lineStyle}>
              {liveLines.map((line, li) => (
                <div key={`live-${li}`}>{line}</div>
              ))}
            </div>
          )}
        </div>
      )}
    </>
  );
});
