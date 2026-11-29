// api/detailData.ts —— 详情/季/集数据面（页面域数据层；对应桌面 Rust 命令的网页端形状）。
// fnOS 原始响应是 {code, data, ...} 包裹；桌面 Rust 命令已解包并归一（见 lib.rs 各命令注释）。
// 这里做同款归一，保持「组件拿到的形状与桌面一致」。

import { invoke } from "../platform";

/** fnOS 响应解包：{code,data} → data；data 为 null 时返回 null。 */
export function unwrap(v: any): any {
  if (v && typeof v === "object" && "code" in v) {
    if (Number(v.code) !== 0) {
      throw new Error(String(v.msg ?? v.message ?? `code=${v.code}`));
    }
    return v.data;
  }
  return v;
}

/** 条目详情（GET item/{guid}）——桌面 get_item_detail 同语义。 */
export async function getItemDetailData(guid: string, force = false): Promise<any> {
  const v = await invoke<any>("get_item_detail", { guid, force });
  return unwrap(v) ?? v;
}

/** 季列表（GET season/list/{剧guid}）——桌面 get_seasons 同语义。 */
export async function getSeasonsData(guid: string, force = false): Promise<any[]> {
  const v = await invoke<any>("get_seasons", { guid, force });
  const d = unwrap(v);
  return Array.isArray(d) ? d : (d?.list ?? []);
}

/** 集列表（GET episode/list/{季guid}）——桌面 get_episodes 同语义。 */
export async function getEpisodesData(guid: string, force = false): Promise<any[]> {
  const v = await invoke<any>("get_episodes", { guid, force });
  const d = unwrap(v);
  return Array.isArray(d) ? d : (d?.list ?? []);
}

/** 播放元信息（POST play/info {item_guid}）——网页播放器起播第一跳。 */
export async function fetchPlayInfo(guid: string, mediaGuid?: string): Promise<any> {
  const v = await invoke<any>("play_info", { guid, mediaGuid });
  return v?.data ?? v;
}

/** 清晰度档位 + mediainfo 全量（Go webapp stream/qualities）。 */
export async function fetchQualities(guid: string, sourceIndex = 0): Promise<any> {
  const r = await fetch(
    `/app/fntvplus/api/bridge/webapp/stream/qualities/${encodeURIComponent(guid)}?sourceIndex=${sourceIndex}`,
    { credentials: "include" },
  );
  if (!r.ok) {
    let msg = `HTTP ${r.status}`;
    try {
      const j = await r.json();
      if (j?.error) msg = String(j.error);
    } catch {
      /* ignore */
    }
    throw new Error(msg);
  }
  return r.json();
}

/** 建/换转码会话（Go webapp stream/transcode）。body 见 webapp_stream.go transcodeReq。 */
export async function requestTranscode(body: {
  itemGuid: string;
  mediaGuid?: string;
  fileGuid: string;
  videoGuid?: string;
  audioGuid?: string;
  subtitleGuid?: string;
  videoEncoder?: string;
  resolution: string;
  bitrate: number;
  startSeconds: number;
  oldPlayLink?: string;
}): Promise<{ playLink: string; inPlace: boolean; encoder?: string }> {
  const r = await fetch("/app/fntvplus/api/bridge/webapp/stream/transcode", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    credentials: "include",
    body: JSON.stringify(body),
  });
  const j = await r.json().catch(() => null);
  if (!r.ok || !j?.ok || !j?.playLink) {
    throw new Error(String(j?.error ?? `HTTP ${r.status}`));
  }
  return { playLink: j.playLink, inPlace: !!j.inPlace, encoder: j.encoder };
}

/** 显式停止（释放转码会话；§6.3 停止必须显式上报）。 */
export async function stopStream(playLink: string): Promise<void> {
  try {
    await fetch("/app/fntvplus/api/bridge/webapp/stream/stop", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      credentials: "include",
      body: JSON.stringify({ playLink }),
    });
  } catch {
    /* best-effort */
  }
}

/** 进度上报到飞牛（POST play/record；照 fnos_progress.rs report 的 body 形状）。 */
export async function reportProgressToFnos(body: {
  item_guid: string;
  media_guid?: string;
  video_guid?: string;
  audio_guid?: string;
  subtitle_guid?: string;
  play_link?: string;
  ts: number;
  duration: number;
}): Promise<void> {
  await invoke("report_watch_progress", { payload: body });
}
