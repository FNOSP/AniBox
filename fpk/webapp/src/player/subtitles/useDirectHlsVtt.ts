// player/subtitles/useDirectHlsVtt.ts —— 绕过 hls.js SubtitleStreamController 的直拉 WebVTT 分片字幕引擎。
//
// 背景：
//   飞牛转码流在切入内嵌字幕后，hls.js@1.5.20 的 SubtitleStreamController 频繁将首个 .vtt 分片
//   （如 00053.vtt / 00246.vtt）ERR_ABORTED 并停拉 15~40s，导致「已选中但画面长期无字幕」。
//
// 方案：
//   直接消费 hls.js SUBTITLE_TRACK_LOADED 解析出的全量 VOD fragments（已过 Go 代理重写、带 sid=），
//   按 video.currentTime 精准拉取 [curIdx, curIdx+1, curIdx+2]，失败分片独立退避重试、绝不卡死后续分片。

import { useEffect, useRef, useState } from "react";
import { parseTextSubtitles, type SubtitleCue } from "./subtitleParser";

export interface HlsVttFragment {
  url: string;
  start: number;
  end: number;
  duration: number;
}

const MAX_IN_FLIGHT = 2;
const RETRY_DELAYS_MS = [500, 1000, 2000, 3000, 4000, 5000];
const MAX_CACHED_FRAGS = 200;
const SESSION_REFRESH_COOLDOWN_MS = 8000;

function findFragmentIndex(fragments: HlsVttFragment[], timeSec: number): number {
  if (fragments.length === 0) return -1;
  let lo = 0;
  let hi = fragments.length - 1;
  let ans = 0;
  while (lo <= hi) {
    const mid = (lo + hi) >> 1;
    const f = fragments[mid];
    if (f.start <= timeSec) {
      ans = mid;
      lo = mid + 1;
    } else {
      hi = mid - 1;
    }
  }
  return ans;
}

function normalizeFragCues(rawText: string, frag: HlsVttFragment): SubtitleCue[] {
  const cues = parseTextSubtitles(rawText);
  if (cues.length === 0) return cues;
  // 若为相对分片时间戳（frag.start 明显大于单分片长度且所有 cue 都落在 [0, frag.duration + 10] 内），补齐 frag.start 偏移
  const isRelative =
    frag.start > Math.max(frag.duration, 4) + 8 &&
    cues.every((c) => c.end <= Math.max(frag.duration, 2) + 10);
  if (!isRelative) return cues;
  return cues.map((c) => ({
    ...c,
    start: c.start + frag.start,
    end: c.end + frag.start,
  }));
}

function cuesArrayEqual(a: SubtitleCue[], b: SubtitleCue[]): boolean {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) {
    if (a[i].start !== b[i].start || a[i].end !== b[i].end || a[i].text !== b[i].text) {
      return false;
    }
  }
  return true;
}

export function useDirectHlsVtt(opts: {
  video: HTMLVideoElement | null;
  fragments: HlsVttFragment[];
  enabled: boolean;
  offsetSec?: number;
  revision?: string;
  onSessionExpired?: () => void;
}): SubtitleCue[] {
  const { video, fragments, enabled, offsetSec = 0, revision = "", onSessionExpired } = opts;
  const [cues, setCues] = useState<SubtitleCue[]>([]);
  const fragsRef = useRef<HlsVttFragment[]>(fragments);
  const offsetRef = useRef<number>(offsetSec);
  const onSessionExpiredRef = useRef(onSessionExpired);
  fragsRef.current = fragments;
  offsetRef.current = offsetSec;
  onSessionExpiredRef.current = onSessionExpired;

  useEffect(() => {
    if (!video || !enabled || fragments.length === 0) {
      setCues((prev) => (prev.length === 0 ? prev : []));
      return;
    }

    let disposed = false;
    let lastSessionRefreshAt = 0;
    const cache = new Map<number, SubtitleCue[]>();
    const retryState = new Map<number, { count: number; nextAt: number }>();
    const inFlight = new Set<number>();
    const controllers = new Map<number, AbortController>();

    const effectiveTime = () => Math.max(0, (Number.isFinite(video.currentTime) ? video.currentTime : 0) - offsetRef.current);

    const rebuildVisibleCues = (curIdx: number) => {
      if (disposed) return;
      const merged: SubtitleCue[] = [];
      const seen = new Set<string>();
      for (const idx of [curIdx - 1, curIdx, curIdx + 1]) {
        const list = cache.get(idx);
        if (!list) continue;
        for (const c of list) {
          const k = `${c.start.toFixed(2)}|${c.end.toFixed(2)}|${c.text}`;
          if (seen.has(k)) continue;
          seen.add(k);
          merged.push(c);
        }
      }
      merged.sort((a, b) => a.start - b.start || a.end - b.end);
      setCues((prev) => (cuesArrayEqual(prev, merged) ? prev : merged));
    };

    const trimCache = (curIdx: number) => {
      if (cache.size <= MAX_CACHED_FRAGS) return;
      for (const k of cache.keys()) {
        if (Math.abs(k - curIdx) > MAX_CACHED_FRAGS / 2) {
          cache.delete(k);
        }
        if (cache.size <= MAX_CACHED_FRAGS) break;
      }
    };

    const fetchFrag = (idx: number, curIdx: number) => {
      if (disposed || idx < 0 || idx >= fragments.length) return;
      if (cache.has(idx) || inFlight.has(idx)) return;
      if (inFlight.size >= MAX_IN_FLIGHT) return;

      const rs = retryState.get(idx);
      const now = Date.now();
      // 不永久放弃分片：网盘冷启动或刚 seek 后 .vtt 可能晚到十余秒，退避封顶 5s 持续温和重试
      if (rs && now < rs.nextAt) return;

      const frag = fragments[idx];
      if (!frag.url) {
        cache.set(idx, []);
        return;
      }

      const ac = new AbortController();
      controllers.set(idx, ac);
      inFlight.add(idx);

      fetch(frag.url, { credentials: "include", signal: ac.signal })
        .then(async (res) => {
          if (res.status === 410) {
            const errBody = await res.text().catch(() => "");
            if (/session expired/i.test(errBody)) {
              const tNow = Date.now();
              if (tNow - lastSessionRefreshAt > SESSION_REFRESH_COOLDOWN_MS) {
                lastSessionRefreshAt = tNow;
                onSessionExpiredRef.current?.();
              }
            }
            throw new Error("HTTP 410");
          }
          if (!res.ok) {
            throw new Error(`HTTP ${res.status}`);
          }
          const ct = (res.headers.get("content-type") || "").toLowerCase();
          if (ct.includes("application/json") || ct.includes("text/html")) {
            throw new Error(`Unexpected content-type: ${ct}`);
          }
          const text = await res.text();
          if (disposed) return;
          const trimmed = text.trimStart();
          if (trimmed.startsWith("{") || trimmed.startsWith("<html") || trimmed.startsWith("<!doctype")) {
            throw new Error("Unexpected non-VTT payload");
          }
          const parsed = normalizeFragCues(text, frag);
          cache.set(idx, parsed);
          retryState.delete(idx);
          trimCache(curIdx);
          const nowIdx = findFragmentIndex(fragments, effectiveTime());
          if (Math.abs(idx - nowIdx) <= 1) {
            rebuildVisibleCues(nowIdx);
          }
        })
        .catch(() => {
          if (disposed || ac.signal.aborted) return;
          const prevCount = retryState.get(idx)?.count ?? 0;
          const delay = RETRY_DELAYS_MS[Math.min(prevCount, RETRY_DELAYS_MS.length - 1)];
          retryState.set(idx, { count: prevCount + 1, nextAt: Date.now() + delay });
        })
        .finally(() => {
          if (controllers.get(idx) === ac) {
            inFlight.delete(idx);
            controllers.delete(idx);
          }
        });
    };

    const tick = () => {
      if (disposed) return;
      const t = video.currentTime;
      if (!Number.isFinite(t)) return;
      const curIdx = findFragmentIndex(fragments, effectiveTime());
      if (curIdx < 0) return;

      // 优先拉取当前分片，其次预取后 2 片与前 1 片（覆盖跨片字幕）
      for (const idx of [curIdx, curIdx + 1, curIdx + 2, curIdx - 1]) {
        fetchFrag(idx, curIdx);
      }
      rebuildVisibleCues(curIdx);
    };

    const onSeeked = () => {
      const curIdx = findFragmentIndex(fragments, effectiveTime());
      // 取消距离新位置过远的在飞请求，并立即释放并发槽位让新位置字幕 0ms 发出
      for (const [idx, ac] of Array.from(controllers.entries())) {
        if (Math.abs(idx - curIdx) > 3) {
          ac.abort();
          inFlight.delete(idx);
          controllers.delete(idx);
        }
      }
      // Seek 到新区域时清除新位置的退避冷却，立即发起拉取
      for (const idx of [curIdx, curIdx + 1, curIdx - 1]) {
        retryState.delete(idx);
      }
      tick();
    };

    video.addEventListener("timeupdate", tick);
    video.addEventListener("seeked", onSeeked);
    video.addEventListener("playing", tick);
    const pollId = window.setInterval(tick, 300);

    tick();

    return () => {
      disposed = true;
      window.clearInterval(pollId);
      video.removeEventListener("timeupdate", tick);
      video.removeEventListener("seeked", onSeeked);
      video.removeEventListener("playing", tick);
      for (const ac of controllers.values()) {
        ac.abort();
      }
      controllers.clear();
      setCues((prev) => (prev.length === 0 ? prev : []));
    };
  }, [video, fragments, enabled, revision]);

  return cues;
}
