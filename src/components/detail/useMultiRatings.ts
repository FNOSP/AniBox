import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";

export type MultiRatingSource = "tmdb" | "imdb" | "tomatoes" | "letterboxd" | "trakt";

export type MultiRatingItem = {
  source: MultiRatingSource;
  value: number;
  score?: number;
  votes: number;
  url?: string;
};

type MdblistResp = {
  ok?: boolean;
  configured?: boolean;
  ratings?: Array<{
    source?: string;
    value?: number;
    score?: number;
    votes?: number;
    url?: string;
  }>;
};

const SOURCE_ORDER: MultiRatingSource[] = ["tmdb", "imdb", "tomatoes", "letterboxd", "trakt"];
const SOURCE_SET = new Set<string>(SOURCE_ORDER);

/** 会话级内存缓存：同一条目往返切页零延迟，不重复走 IPC。 */
const memCache = new Map<string, MultiRatingItem[]>();

function normalizeItems(raw?: MdblistResp["ratings"]): MultiRatingItem[] {
  if (!Array.isArray(raw)) return [];
  const bySource = new Map<MultiRatingSource, MultiRatingItem>();
  for (const item of raw) {
    const src = String(item?.source ?? "").trim().toLowerCase();
    if (!SOURCE_SET.has(src)) continue;
    const val = Number(item?.value ?? 0);
    if (!Number.isFinite(val) || val <= 0) continue;
    const source = src as MultiRatingSource;
    if (bySource.has(source)) continue;
    bySource.set(source, {
      source,
      value: val,
      score: Number.isFinite(Number(item?.score)) ? Number(item?.score) : undefined,
      votes: Number.isFinite(Number(item?.votes)) ? Math.max(0, Math.round(Number(item?.votes))) : 0,
      url: typeof item?.url === "string" ? item.url : undefined,
    });
  }
  return SOURCE_ORDER.map((s) => bySource.get(s)).filter((x): x is MultiRatingItem => Boolean(x));
}

export function useMultiRatings(tmdbId: number | undefined, mediaType: "movie" | "tv") {
  const id = Number(tmdbId || 0);
  const key = id > 0 ? `${mediaType}:${id}` : "";
  const [ratings, setRatings] = useState<MultiRatingItem[]>(() => (key ? memCache.get(key) ?? [] : []));

  useEffect(() => {
    if (!key) {
      setRatings([]);
      return;
    }
    const cached = memCache.get(key);
    if (cached) {
      setRatings(cached);
      return;
    }

    let alive = true;
    setRatings([]);
    invoke<MdblistResp>("mdblist_ratings", { tmdbId: id, mediaType })
      .then((res) => {
        if (!alive) return;
        const list = normalizeItems(res?.ratings);
        // 仅在服务已响应（ok=true）时写入内存缓存；未配置或网络临时失败不锁死空结果
        if (res?.ok) {
          memCache.set(key, list);
        }
        setRatings(list);
      })
      .catch(() => {
        if (alive) setRatings([]);
      });

    return () => {
      alive = false;
    };
  }, [key, id, mediaType]);

  return ratings;
}
