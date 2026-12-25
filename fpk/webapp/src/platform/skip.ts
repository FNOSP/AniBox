// platform/skip.ts —— 跳过片头/片尾通道（照 shim/electron.js 同名分支的网页端实现，
// 数据通道改为 platform invoke + bridge HTTP；本地存储沿用 localStorage）。
//
// 手动标记 4 值（introStart/End + outroStart/End）→ 写回飞牛 2 值语义
// （skipStart=片头跳过秒数、skipEnd=片尾从结尾跳过秒数）。派生公式与桌面一致：
// fnSkipStart=introEnd；fnSkipEnd=totalDuration-outroStart。

import { invoke } from "./index";

const SM_LS_KEY = "fntv:webapp-skip-manual";

interface SmEntry {
  guid: string;
  scope: "episode" | "season";
  introStart: number;
  introEnd: number;
  outroStart: number;
  outroEnd: number;
  fnSkipStart: number;
  fnSkipEnd: number;
  totalDuration: number;
  updatedAt: number;
}

function smNum(v: any): number {
  return typeof v === "number" && isFinite(v) && v > 0 ? Math.round(v * 10) / 10 : 0;
}

function smReadStore(): { version: number; entries: Record<string, SmEntry> } {
  try {
    const d = JSON.parse(localStorage.getItem(SM_LS_KEY) || "{}");
    if (d && d.version === 1 && d.entries && typeof d.entries === "object") return d;
  } catch {
    /* 损坏 → 空库 */
  }
  return { version: 1, entries: {} };
}

function smWriteStore(s: { version: number; entries: Record<string, SmEntry> }): void {
  try {
    localStorage.setItem(SM_LS_KEY, JSON.stringify(s));
  } catch {
    /* ignore */
  }
}

// 飞牛 2 值服务端读写（签名直连，双前缀尝试照 shim）
async function smSignedFetch(method: string, path: string, payload?: unknown): Promise<any> {
  const { genAuthxWeb } = await import("./authx");
  const headers: Record<string, string> = { "Content-Type": "application/json" };
  headers.Authx = await genAuthxWeb(path, payload);
  const resp = await fetch(location.origin + path, {
    method,
    credentials: "include",
    headers,
    body: payload ? JSON.stringify(payload) : undefined,
  });
  if (!resp.ok) throw new Error("HTTP " + resp.status);
  return resp.json();
}

// 季 guid（10 分钟缓存，桌面 resolveSeasonGuid 同策略）
const smSeasonCache = new Map<string, { guid: string | null; at: number }>();

async function smPlayInfo(guid: string): Promise<any | null> {
  try {
    const j = await invoke<any>("play_info", { guid });
    // [lc-2568] platform 层已解包 fnOS 的 {code,data} 包裹，兼容已解包与未解包两种形态
    const data = j && j.data ? j.data : j;
    const item = data && data.item;
    return item ? { item, data } : null;
  } catch {
    return null;
  }
}

async function smSeasonGuid(guid: string): Promise<string | null> {
  const hit = smSeasonCache.get(guid);
  if (hit && Date.now() - hit.at < 10 * 60 * 1000) return hit.guid || null;
  const info = await smPlayInfo(guid);
  const item = info && info.item;
  const type = String(((item && item.type) || (info && info.data && info.data.type) || "")).toLowerCase();
  const sg = info && info.data ? (info.data.parent_guid || (item && item.parent_guid) || "") : "";
  const out = type === "episode" && sg ? String(sg) : null;
  smSeasonCache.set(guid, { guid: out, at: Date.now() });
  return out;
}

async function smReadServer(guid: string): Promise<{ skipStart: number; skipEnd: number } | null> {
  for (const p of ["/v/api/v1/skipinfo/" + guid, "/api/v1/skipinfo/" + guid]) {
    try {
      const j = await smSignedFetch("GET", p);
      if (j && j.code === 0 && j.data) {
        const skipStart = Number(j.data.skipStart) || 0;
        const skipEnd = Number(j.data.skipEnd) || 0;
        if (skipStart > 0 || skipEnd > 0) return { skipStart, skipEnd };
      }
    } catch {
      /* 试下一个前缀 */
    }
  }
  return null;
}

async function smWriteServer(guid: string, skipStart: number, skipEnd: number): Promise<{ ok: boolean; message?: string }> {
  for (const p of ["/v/api/v1/skipinfo", "/api/v1/skipinfo"]) {
    try {
      const j = await smSignedFetch("POST", p, { guid, skipStart, skipEnd });
      if (j && j.code === 0) return { ok: true };
    } catch {
      /* 试下一个前缀 */
    }
  }
  return { ok: false, message: "写回服务端失败" };
}

async function smSeasonEpisodes(seasonGuid: string): Promise<string[]> {
  try {
    // [lc-2568] platform 层已解包 fnOS 的 {code,data} 包裹 → 这里直接拿 {list,total}
    const r = await invoke<any>("get_items", { parentGuid: seasonGuid, page: 1, pageSize: 200 });
    const list = (r && Array.isArray(r.list)) ? r.list : ((r && r.data && Array.isArray(r.data.list)) ? r.data.list : []);
    return list
      .filter((it: any) => String(it?.type ?? "").toLowerCase() === "episode" && it.guid)
      .map((it: any) => String(it.guid));
  } catch {
    return [];
  }
}

export async function skipChannels(cmd: string, args: any): Promise<any> {
  if (cmd === "skip-manual:get-config") {
    return { enabled: true, writeBack: true, defaultScope: "episode", leadSeconds: 5, introSoftLimit: 300 };
  }

  if (cmd === "skip:fetch-and-fill") {
    const guid = String(args?.[0]?.guid ?? args?.guid ?? "").trim();
    const empty = { filled: false, skipStart: 0, skipEnd: 0, source: "none", recapStart: 0, recapEnd: 0, message: "" };
    if (!guid) return Object.assign({}, empty, { message: "缺少 guid" });
    // ① play/info 元数据（即使暂时拿不到 item，也允许直接用 episodeGuid 查 NAS 本地分析缓存）
    const info = await smPlayInfo(guid);
    const item = info && info.item;
    const trimId = String(item?.trim_id ?? "");
    const season = Number(item?.season_number) || 0;
    const episode = Number(item?.episode_number) || 0;
    const duration = Number(item?.duration) || 0;
    let title = String(item?.parent_title || item?.title || "").trim();
    title = title.replace(/^第\s*\d+\s*[集话話期]\s*/, "").trim();
    // ② 优先查询 NAS 本地智能分析 / 手动微调精准 4 值结果（零外网延迟，覆盖旧的飞牛 2 值）
    const { apiPost } = await import("./http");
    const ext = await apiPost("/app/anibox/api/bridge/skip/external", {
      episodeGuid: guid, trimId, season, episode, duration, title,
    }).catch(() => null);
    if (ext && ext.ok && (Number(ext.skipStart) > 0 || Number(ext.skipEnd) > 0 || Number(ext.introEnd) > 0 || Number(ext.creditsStart) > 0)) {
      const skipStart = Number(ext.skipStart) || 0;
      const skipEnd = Number(ext.skipEnd) || 0;
      const introStart = Number(ext.introStart) || 0;
      const introEnd = Number(ext.introEnd) || skipStart;
      const outroStart = Number(ext.creditsStart) || (skipEnd > 0 && duration > skipEnd ? Math.max(0, duration - skipEnd) : 0);
      const outroEnd = Number(ext.creditsEnd) || (outroStart > 0 && duration > outroStart ? duration : 0);
      // 同步写回 fnOS skipinfo 供原生端共享
      if (skipStart > 0 || skipEnd > 0) {
        for (const p of ["/v/api/v1/skipinfo", "/api/v1/skipinfo"]) {
          try {
            const j = await smSignedFetch("POST", p, { guid, skipStart, skipEnd });
            if (j && j.code === 0) break;
          } catch {
            /* 试下一个前缀 */
          }
        }
      }
      return {
        filled: true,
        skipStart,
        skipEnd,
        introStart,
        introEnd,
        outroStart,
        outroEnd,
        updatedAt: Number(ext.updatedAt) || 0,
        autoSkip: typeof ext.autoSkip === "boolean" ? ext.autoSkip : undefined,
        source: ext.source,
        recapStart: Number(ext.recapStart) || 0,
        recapEnd: Number(ext.recapEnd) || 0,
      };
    }
    // ③ NAS 与外部库均未命中时，回落飞牛已有 skipinfo
    const existing = await smReadServer(guid);
    if (existing) {
      const outroStart = existing.skipEnd > 0 && duration > existing.skipEnd ? Math.max(0, duration - existing.skipEnd) : 0;
      const outroEnd = outroStart > 0 && duration > outroStart ? duration : 0;
      return {
        filled: true,
        skipStart: existing.skipStart,
        skipEnd: existing.skipEnd,
        introStart: 0,
        introEnd: existing.skipStart,
        outroStart,
        outroEnd,
        source: "fnos",
        recapStart: 0,
        recapEnd: 0,
      };
    }
    return Object.assign({}, empty, { message: (ext && ext.message) || "无可用跳过数据" });
  }

  if (cmd === "skip-manual:effective") {
    const guid = String(args?.[0]?.guid ?? args?.guid ?? "").trim();
    if (!guid) return { manual: null, server: null };
    const store = smReadStore();
    const direct = store.entries[guid] || null;
    if (direct) return { manual: direct, server: null };
    const seasonGuid = await smSeasonGuid(guid);
    const seasonEntry = seasonGuid ? (store.entries[seasonGuid] || null) : null;
    if (seasonEntry && seasonEntry.scope === "season") return { manual: seasonEntry, server: null };
    const server = await smReadServer(guid);
    return { manual: null, server };
  }

  if (cmd === "skip-manual:clear") {
    const guid = String(args?.[0]?.guid ?? args?.guid ?? "").trim();
    if (!guid) return { cleared: false, zeroed: false, message: "缺少 guid" };
    const store = smReadStore();
    let removed = false;
    if (store.entries[guid]) {
      delete store.entries[guid];
      removed = true;
    } else {
      const seasonGuid = await smSeasonGuid(guid);
      if (seasonGuid && store.entries[seasonGuid]) {
        delete store.entries[seasonGuid];
        removed = true;
      }
    }
    smWriteStore(store);
    const zero = await smWriteServer(guid, 0, 0);
    // 同步清理 NAS 侧本集缓存，避免清除后重新打开又被旧分析值盖回
    try {
      const { apiPost } = await import("./http");
      await apiPost("/app/anibox/api/bridge/smart-skip/delete", { episodeGuid: guid });
    } catch {
      /* ignore */
    }
    return { cleared: removed, zeroed: zero.ok, message: zero.ok ? undefined : (zero.message || "服务端清零失败") };
  }

  // skip-manual:set
  const p0 = args?.[0] ?? args ?? {};
  const guid = String(p0.guid ?? "").trim();
  if (!guid) {
    return { saved: false, writtenBack: false, written: 0, total: 0, message: "guid 非法" };
  }
  const introStart = smNum(p0.introStart);
  const introEnd = smNum(p0.introEnd);
  const outroStart = smNum(p0.outroStart);
  const outroEnd = smNum(p0.outroEnd);
  const totalDuration = smNum(p0.totalDuration);
  const wantSeason = !!(p0.scope === "season");
  const fail = (message: string) => ({ saved: false, writtenBack: false, written: 0, total: 0, message });
  if (introEnd > 0 && introEnd <= introStart) return fail("片头区间非法（终点需大于起点）");
  if (outroEnd > 0 && outroEnd <= outroStart) return fail("片尾区间非法（终点需大于起点）");
  if (introEnd === 0 && outroStart === 0) return fail("至少标记片头或片尾");
  const fnSkipStart = introEnd > 0 ? Math.round(introEnd) : 0;
  const fnSkipEnd = outroStart > 0 && totalDuration > 0 ? Math.max(0, Math.round(totalDuration - outroStart)) : 0;
  const store = smReadStore();
  let storeGuid = guid;
  let entryScope: "episode" | "season" = "episode";
  let seasonGuidForNas = "";
  if (wantSeason) {
    const seasonGuid = await smSeasonGuid(guid);
    if (seasonGuid) {
      storeGuid = seasonGuid;
      seasonGuidForNas = seasonGuid;
      entryScope = "season";
    }
  }
  store.entries[storeGuid] = {
    guid: storeGuid,
    scope: entryScope,
    introStart, introEnd, outroStart, outroEnd,
    fnSkipStart, fnSkipEnd, totalDuration,
    updatedAt: Date.now(),
  };
  smWriteStore(store);
  // 同步写回 NAS smart-skip 服务端，供片头片尾管理页 / 桌面端 / 手机端实时共享
  try {
    const { apiPost } = await import("./http");
    await apiPost("/app/anibox/api/bridge/smart-skip/segment/update", {
      episodeGuid: guid,
      seasonGuid: seasonGuidForNas || undefined,
      introStart,
      introEnd,
      creditsStart: outroStart,
      creditsEnd: outroEnd,
      applyToSeason: entryScope === "season",
    });
  } catch {
    /* ignore */
  }
  let writtenBack = false;
  let written = 0;
  let total = 0;
  let message = "";
  if (fnSkipStart > 0 || fnSkipEnd > 0) {
    if (entryScope === "season") {
      const eps = await smSeasonEpisodes(storeGuid);
      total = eps.length;
      for (const epGuid of eps) {
        const r = await smWriteServer(epGuid, fnSkipStart, fnSkipEnd);
        if (r.ok) written += 1;
        await new Promise((res) => setTimeout(res, 200));
      }
      writtenBack = written > 0;
      if (total > 0 && written < total) message = "整季写回 " + written + "/" + total + " 集";
    } else {
      const r = await smWriteServer(guid, fnSkipStart, fnSkipEnd);
      writtenBack = r.ok;
      total = 1;
      written = r.ok ? 1 : 0;
      if (!r.ok) message = "写回服务端失败：" + (r.message ?? "");
    }
  }
  if (introEnd > 300) {
    message = (message ? message + "；" : "") + "片头 " + Math.round(introEnd) + "s 超过合理上限 300s，请确认标记是否准确";
  }
  return { saved: true, writtenBack, written, total, message: message || undefined };
}
