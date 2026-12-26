// lib/webrsStream.ts —— 在线源 SSE 流式多源并发检索 + Web 播放器起播/切集桥接工具。
import { emitLocal, invoke } from "../platform";
import type { WebDirectPlayEpisode, WebDirectPlaySession } from "../components/discover/hongguo/types";
import type { WebrsGroup, WebrsSearchItem } from "../components/webrs/webrsTypes";

export type WebrsResolveResponse = {
  url: string;
  proxyUrl?: string;
  streamKind?: "hls" | "direct";
  referer?: string;
  ua?: string;
  via?: string;
};

/** 消费 Go 后端 SSE /app/anibox/api/bridge/webrs/search-stream，先搜出来的源立即回调推送。 */
export async function webrsSearchStream(opts: {
  keyword: string;
  rules: string[];
  signal?: AbortSignal;
  onChunk?: (ev: { group: WebrsGroup; done: number; total: number }) => void;
}): Promise<WebrsGroup[]> {
  const res = await fetch("/app/anibox/api/bridge/webrs/search-stream", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ keyword: opts.keyword, rules: opts.rules }),
    credentials: "include",
    signal: opts.signal,
  });
  if (!res.ok) {
    let msg = `HTTP ${res.status}`;
    try {
      const j = await res.json();
      if (j?.error) msg = String(j.error);
    } catch {
      /* ignore */
    }
    throw new Error(msg);
  }
  if (!res.body) {
    const fallback = await invoke<WebrsGroup[]>("webrs_search_multi", {
      keyword: opts.keyword,
      rules: opts.rules,
    });
    return Array.isArray(fallback) ? fallback : [];
  }

  const reader = res.body.getReader();
  const decoder = new TextDecoder("utf-8");
  let buf = "";
  let curEvent = "";
  let finalGroups: WebrsGroup[] | null = null;
  const collected: WebrsGroup[] = [];

  const flushBlock = (block: string) => {
    const lines = block.split(/\r?\n/);
    let evName = curEvent;
    const dataLines: string[] = [];
    for (const ln of lines) {
      if (ln.startsWith("event:")) {
        evName = ln.slice(6).trim();
      } else if (ln.startsWith("data:")) {
        dataLines.push(ln.slice(5).trim());
      }
    }
    curEvent = "";
    if (dataLines.length === 0) return;
    const raw = dataLines.join("\n");
    try {
      const parsed = JSON.parse(raw);
      if (evName === "chunk" && parsed?.group) {
        collected.push(parsed.group as WebrsGroup);
        opts.onChunk?.({
          group: parsed.group as WebrsGroup,
          done: Number(parsed.done ?? collected.length),
          total: Number(parsed.total ?? opts.rules.length),
        });
      } else if (evName === "done" && Array.isArray(parsed?.groups)) {
        finalGroups = parsed.groups as WebrsGroup[];
      }
    } catch {
      /* 忽略坏帧 */
    }
  };

  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      buf += decoder.decode(value, { stream: true });
      let sepIdx = buf.indexOf("\n\n");
      while (sepIdx >= 0) {
        const block = buf.slice(0, sepIdx);
        buf = buf.slice(sepIdx + 2);
        flushBlock(block);
        sepIdx = buf.indexOf("\n\n");
      }
    }
    if (buf.trim()) flushBlock(buf);
  } finally {
    reader.releaseLock();
  }

  return finalGroups ?? collected;
}

export function inferWebrsStreamKind(resolved: WebrsResolveResponse): "hls" | "direct" {
  if (resolved.streamKind === "hls" || resolved.streamKind === "direct") {
    return resolved.streamKind;
  }
  const u = (resolved.url || resolved.proxyUrl || "").toLowerCase();
  return u.includes(".m3u8") || u.includes("m3u8") ? "hls" : "direct";
}

function guessEpisodeNumber(name: string, fallbackIdx: number): number {
  const m = name.match(/第?\s*(\d{1,4})\s*[集话話回期]?/);
  if (m) {
    const n = Number(m[1]);
    if (Number.isFinite(n) && n > 0) return n;
  }
  return fallbackIdx + 1;
}

/** 构造在线源 Web 播放会话（含整条线路选集列表，支持播放器内无缝切上下集懒解析）并派发拉起播放器。 */
export function launchWebrsPlayer(opts: {
  seriesTitle: string;
  ruleName: string;
  episode: WebrsSearchItem;
  resolved: WebrsResolveResponse;
  roadEpisodes?: WebrsSearchItem[];
  poster?: string;
}): void {
  const playUrl = opts.resolved.proxyUrl || opts.resolved.url;
  const kind = inferWebrsStreamKind(opts.resolved);
  const roadList = opts.roadEpisodes && opts.roadEpisodes.length > 0 ? opts.roadEpisodes : [opts.episode];
  let initialIndex = roadList.findIndex((e) => e.url === opts.episode.url);
  if (initialIndex < 0) {
    initialIndex = 0;
  }

  const episodes: WebDirectPlayEpisode[] = roadList.map((ep, idx) => {
    const isInitial = idx === initialIndex;
    return {
      guid: `webrs:${ep.url}`,
      vid: ep.url,
      title: ep.name || `第 ${idx + 1} 集`,
      episodeNumber: guessEpisodeNumber(ep.name || "", idx),
      streamUrl: isInitial ? playUrl : "",
      streamKind: isInitial ? kind : undefined,
      webrsRuleName: opts.ruleName,
      webrsEpisodeUrl: ep.url,
    };
  });

  // 写入观影历史台账（与桌面 webrs_play 同口径，不回传飞牛）
  void invoke("record_watch_session", {
    guid: `webrs:${opts.episode.url}`,
    watchedMs: 0,
    durationMs: 0,
    meta: {
      title: opts.seriesTitle,
      episode: opts.episode.name,
      source: "webrs",
      sourceName: opts.ruleName,
      poster: opts.poster || "",
      type: "webrs",
    },
  }).catch(() => {});

  const session: WebDirectPlaySession = {
    seriesId: `webrs:${opts.ruleName}:${opts.seriesTitle}`,
    seriesTitle: opts.seriesTitle,
    episodes,
    initialIndex,
    sourceKind: "webrs",
    ruleName: opts.ruleName,
    poster: opts.poster,
    returnView: "detail",
  };
  emitLocal("webapp-play-webrs", session);
}
