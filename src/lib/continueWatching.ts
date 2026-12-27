/* 首页「继续观看」数据解包、容错退避重试与快照兜底纯逻辑模块。 */
import type { PlayItem } from "../types";

export type ContinueFetchResult =
  | { ok: true; items: PlayItem[] }
  | { ok: false; error: string };

/** 兼容数组 / `{ data: [...] }` / `{ list: [...] }` 形态，统一解包为 PlayItem[]。 */
export function unwrapContinueList(raw: unknown): PlayItem[] {
  if (Array.isArray(raw)) return raw as PlayItem[];
  if (raw && typeof raw === "object") {
    const obj = raw as { data?: unknown; list?: unknown };
    if (Array.isArray(obj.data)) return obj.data as PlayItem[];
    if (Array.isArray(obj.list)) return obj.list as PlayItem[];
  }
  return [];
}

/**
 * 拉取「继续观看」列表，失败时做有限次短退避重试，并显式区分「权威空列表」与「请求失败」：
 * - 成功（即使 0 条）返回 `{ ok: true, items }`；
 * - 全部重试仍失败返回 `{ ok: false, error }`，调用方据此保留已有数据并安排后台补拉，
 *   绝不把瞬时网关 502/超时静默伪装成「用户没有继续观看记录」。
 */
export async function fetchContinueWatchingWithRetry(
  fetcher: () => Promise<unknown>,
  opts?: {
    retryDelaysMs?: number[];
    sleep?: (ms: number) => Promise<void>;
    isCancelled?: () => boolean;
  },
): Promise<ContinueFetchResult> {
  const delays = opts?.retryDelaysMs ?? [450, 1200];
  const sleep =
    opts?.sleep ?? ((ms: number) => new Promise<void>((resolve) => window.setTimeout(resolve, ms)));
  const isCancelled = opts?.isCancelled ?? (() => false);

  let lastErr = "";
  for (let attempt = 0; attempt <= delays.length; attempt++) {
    if (attempt > 0) {
      await sleep(delays[attempt - 1]);
      if (isCancelled()) return { ok: false, error: "cancelled" };
    }
    try {
      const raw = await fetcher();
      return { ok: true, items: unwrapContinueList(raw) };
    } catch (e) {
      lastErr = String(e ?? "未知错误");
      if (isCancelled()) return { ok: false, error: "cancelled" };
      // 会话过期直接终止重试，交给全局重登链路
      if (lastErr.includes("登录已过期") || lastErr.includes("Auth Expired") || lastErr.includes("401")) {
        break;
      }
    }
  }
  return { ok: false, error: lastErr || "拉取继续观看失败" };
}

/** 从本地首页快照提取上次缓存的非空继续观看列表（仅在冷启动接口失败时作临时兜底展示）。 */
export function readCachedContinueFallback(storageKey: string): PlayItem[] {
  try {
    const raw = localStorage.getItem(storageKey);
    if (!raw) return [];
    const parsed = JSON.parse(raw) as { continueList?: unknown } | null;
    return unwrapContinueList(parsed?.continueList);
  } catch {
    return [];
  }
}
