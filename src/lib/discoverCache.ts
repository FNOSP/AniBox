/**
 * 发现页与追剧页本地持久化快照层（3 天刷新周期）：
 *   · 内存 Map + localStorage 双层存储，页面打开/切回第 0ms 同步直出上次保存的数据（零骨架屏、零重复请求）；
 *   · 未满 3 天（PERSIST_TTL_MS）直接视为新鲜，跳过自动拉取；
 *   · 满 3 天过期、用户手动点击「刷新 / 同步」或主动增删追剧时才更新快照。
 */

export const PERSIST_TTL_MS = 3 * 24 * 3600 * 1000; // 3 天

const KEY_PREFIX = "anibox.p3d.";

type Envelope<T> = {
  ts: number;
  data: T;
};

const MAX_MEM_ENTRIES = 32;
const memStore = new Map<string, Envelope<unknown>>();

function setMemBounded(key: string, val: Envelope<unknown>) {
  memStore.delete(key);
  memStore.set(key, val);
  while (memStore.size > MAX_MEM_ENTRIES) {
    const oldest = memStore.keys().next().value;
    if (oldest === undefined) break;
    memStore.delete(oldest);
  }
}

export function readPersist<T>(subKey: string): { data: T | null; fresh: boolean } {
  const fullKey = `${KEY_PREFIX}${subKey}`;
  const mem = memStore.get(fullKey) as Envelope<T> | undefined;
  if (mem && typeof mem.ts === "number") {
    return {
      data: mem.data,
      fresh: Date.now() - mem.ts < PERSIST_TTL_MS,
    };
  }
  try {
    const raw = localStorage.getItem(fullKey);
    if (!raw) return { data: null, fresh: false };
    const parsed = JSON.parse(raw) as Envelope<T>;
    if (!parsed || typeof parsed.ts !== "number" || parsed.data === undefined) {
      return { data: null, fresh: false };
    }
    setMemBounded(fullKey, parsed);
    return {
      data: parsed.data,
      fresh: Date.now() - parsed.ts < PERSIST_TTL_MS,
    };
  } catch {
    return { data: null, fresh: false };
  }
}

export function writePersist<T>(subKey: string, data: T): void {
  const fullKey = `${KEY_PREFIX}${subKey}`;
  const env: Envelope<T> = { ts: Date.now(), data };
  setMemBounded(fullKey, env);
  try {
    localStorage.setItem(fullKey, JSON.stringify(env));
  } catch {
    /* localStorage 配额满时仅保留内存层，不影响业务运行 */
  }
}

export function invalidatePersistPrefix(subPrefix: string): void {
  const fullPrefix = `${KEY_PREFIX}${subPrefix}`;
  for (const k of Array.from(memStore.keys())) {
    if (k.startsWith(fullPrefix)) memStore.delete(k);
  }
  try {
    const toRemove: string[] = [];
    for (let i = 0; i < localStorage.length; i++) {
      const k = localStorage.key(i);
      if (k && k.startsWith(fullPrefix)) toRemove.push(k);
    }
    for (const k of toRemove) localStorage.removeItem(k);
  } catch {
    /* ignore */
  }
}
