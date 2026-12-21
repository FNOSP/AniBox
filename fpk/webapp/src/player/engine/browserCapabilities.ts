// player/engine/browserCapabilities.ts —— 1:1 对齐飞牛官方原生网页 /v/ 的浏览器解码与容器直连能力探测。
//
// 职责：
//   1. 探测浏览器原生支持直连的容器（mp4 / m4v / mov / mkv / webm）、视频编码与 Profile（H.264 / HEVC / AV1 / VP9 / VP8）
//      及音频编码（AAC / MP3 / FLAC / Opus / Vorbis / PCM / AC3 / EAC3）；
//   2. 对齐飞牛官方 k2 / xfe / Sfe / Va 决策：
//      · 支持的组合直接走 /v/api/v1/media/range/{mediaGuid} 原画无损直连（零转码、零画质损失）；
//      · 需转码时按浏览器真实能力选择 video_encoder（hevc / h264）、声道数（2 / 6）与 HDR→SDR 映射。

export interface BrowserEnv {
  isSafari: boolean;
  isIOS: boolean;
  isEdge: boolean;
  isFirefox: boolean;
  isChromium: boolean;
  isMobile: boolean;
}

export interface BrowserMediaCapabilities {
  env: BrowserEnv;
  containers: {
    mp4: boolean;
    mov: boolean;
    mkv: boolean;
    webm: boolean;
  };
  video: {
    h264: boolean;
    h264High10: boolean;
    hevc: boolean;
    hevcMain10: boolean;
    av1: boolean;
    av1Main10: boolean;
    vp9: boolean;
    vp8: boolean;
  };
  audio: {
    aac: boolean;
    mp3: boolean;
    flac: boolean;
    opus: boolean;
    vorbis: boolean;
    pcm: boolean;
    ac3: boolean;
    eac3: boolean;
    maxChannels: number;
  };
  hdrDisplay: boolean;
}

export type HdrKind = "none" | "dv" | "hdr10plus" | "hdr10" | "hlg" | "hdr";

export type HdrColorMode = "auto" | "force_sdr" | "direct_hdr";

const LS_HDR_MODE_KEY = "fntv:player-hdr-mode";

export function readHdrColorMode(): HdrColorMode {
  try {
    const raw = localStorage.getItem(LS_HDR_MODE_KEY);
    if (raw === "force_sdr" || raw === "direct_hdr" || raw === "auto") return raw;
  } catch {
    /* ignore */
  }
  return "auto";
}

export function saveHdrColorMode(mode: HdrColorMode): void {
  try {
    localStorage.setItem(LS_HDR_MODE_KEY, mode);
  } catch {
    /* ignore */
  }
}

export interface HdrVideoMeta {
  colorTransfer?: string;
  colorPrimaries?: string;
  colorRangeType?: string;
  videoProfile?: string;
  bitDepth?: number;
  dvProfile?: number;
  fileName?: string;
  directLinkUrl?: string;
}

export interface DirectPlayProbeInput {
  /** 飞牛 video_stream.wrapper（可能为 ffmpeg format_name 如 "matroska,webm" 或 "mov,mp4,m4a,3gp,3g2,mj2"） */
  wrapper?: string;
  /** 文件名扩展名（如 "mkv" / "mp4" / "mov" / "webm" / "strm"） */
  container?: string;
  videoCodec: string;
  videoProfile?: string;
  audioCodec?: string;
  /** 选中的音轨是否为文件默认音轨；非默认音轨浏览器 <video> 无法直接选轨，需走转码切轨 */
  isDefaultAudio?: boolean;
  /** 是否为 STRM（cloud_storage_type=9001 或 .strm 文件）或拥有云盘直链 */
  isStrm?: boolean;
  /** 是否具备直接可播的云盘/STRM 直链 URL */
  hasDirectLink?: boolean;
  /** 片源色彩/HDR 元数据（用于判断 HDR10 / 杜比视界直连兼容性与色调映射） */
  hdrMeta?: HdrVideoMeta;
  /** 用户选择的 HDR 色彩模式（默认 auto） */
  hdrMode?: HdrColorMode;
}

let cachedCaps: BrowserMediaCapabilities | null = null;

function canPlay(el: HTMLMediaElement | null, mime: string): boolean {
  if (!el || typeof el.canPlayType !== "function") return false;
  try {
    const res = el.canPlayType(mime);
    return res === "probably" || res === "maybe";
  } catch {
    return false;
  }
}

export function detectBrowserEnv(): BrowserEnv {
  const ua = typeof navigator !== "undefined" ? navigator.userAgent || "" : "";
  const platform = typeof navigator !== "undefined" ? navigator.platform || "" : "";
  const maxTouch = typeof navigator !== "undefined" ? navigator.maxTouchPoints || 0 : 0;
  const isIOS = /iPad|iPhone|iPod/.test(ua) || (platform === "MacIntel" && maxTouch > 1);
  const isEdge = /Edg\//i.test(ua) || /Edge\//i.test(ua);
  const isFirefox = /Firefox\//i.test(ua);
  const isChromium = /Chrome\/|Chromium\/|Edg\/|OPR\//i.test(ua) && !isIOS;
  const isSafari = /Safari\//i.test(ua) && !/Chrome\/|Chromium\/|Edg\/|OPR\/|Firefox\//i.test(ua);
  const isMobile = isIOS || /Android|Mobile/i.test(ua);
  return { isSafari, isIOS, isEdge, isFirefox, isChromium, isMobile };
}

/** 探测当前浏览器完整媒体能力（结果按会话缓存，零重复 DOM 创建）。 */
export function detectBrowserCapabilities(): BrowserMediaCapabilities {
  if (cachedCaps) return cachedCaps;
  const env = detectBrowserEnv();
  const v = typeof document !== "undefined" ? document.createElement("video") : null;
  const a = typeof document !== "undefined" ? document.createElement("audio") : null;

  const mp4 = canPlay(v, "video/mp4");
  const mov = canPlay(v, "video/quicktime") || mp4;
  const webm = canPlay(v, "video/webm");
  // Chrome/Edge 桌面与 Android 原生支持 Matroska(MKV) 封装直连；Safari/iOS/Firefox 不原生支持 MKV
  const mkv =
    !env.isSafari &&
    !env.isIOS &&
    !env.isFirefox &&
    (canPlay(v, "video/x-matroska") || canPlay(v, 'video/x-matroska; codecs="avc1.640028"') || env.isChromium);

  const h264 =
    canPlay(v, 'video/mp4; codecs="avc1.640028"') ||
    canPlay(v, 'video/mp4; codecs="avc1.4D401E"') ||
    canPlay(v, 'video/mp4; codecs="avc1.42E01E"');
  // 对齐飞牛 fnos_helpers.txt:13：仅桌面非 Safari/Edge/iOS 探测 H.264 High 10
  const h264High10 =
    !env.isSafari &&
    !env.isIOS &&
    !env.isEdge &&
    !env.isMobile &&
    canPlay(v, 'video/mp4; codecs="avc1.6e0033"');

  const hevc =
    canPlay(v, 'video/mp4; codecs="hvc1.1.6.L120.90"') ||
    canPlay(v, 'video/mp4; codecs="hev1.1.6.L120.90"') ||
    canPlay(v, 'video/mp4; codecs="hvc1.1.4.L123"') ||
    canPlay(v, 'video/mp4; codecs="hev1.1.4.L123"') ||
    canPlay(v, 'video/mp4; codecs="hvc1.1.L120"') ||
    canPlay(v, 'video/mp4; codecs="hev1.1.L120"');
  const hevcMain10 =
    hevc &&
    (canPlay(v, 'video/mp4; codecs="hvc1.2.4.L120.B0"') ||
      canPlay(v, 'video/mp4; codecs="hev1.2.4.L120.B0"') ||
      canPlay(v, 'video/mp4; codecs="hvc1.2.4.L150.B0"') ||
      canPlay(v, 'video/mp4; codecs="hev1.2.4.L150.B0"') ||
      canPlay(v, 'video/mp4; codecs="hvc1.2.4.L123"') ||
      canPlay(v, 'video/mp4; codecs="hev1.2.4.L123"') ||
      canPlay(v, 'video/mp4; codecs="hvc1.2.4.L153"') ||
      canPlay(v, 'video/mp4; codecs="hev1.2.4.L153"') ||
      canPlay(v, 'video/mp4; codecs="hvc1.2.4.L183"') ||
      canPlay(v, 'video/mp4; codecs="hev1.2.4.L183"'));

  const av1 =
    canPlay(v, 'video/mp4; codecs="av01.0.08M.08"') ||
    canPlay(v, 'video/mp4; codecs="av01.0.15M.08"');
  const av1Main10 =
    av1 &&
    (canPlay(v, 'video/mp4; codecs="av01.0.08M.10"') ||
      canPlay(v, 'video/mp4; codecs="av01.0.15M.10"'));

  const vp9 =
    canPlay(v, 'video/webm; codecs="vp9"') ||
    canPlay(v, 'video/mp4; codecs="vp09.00.10.08"');
  const vp8 = canPlay(v, 'video/webm; codecs="vp8"');

  const aac = canPlay(a, 'audio/mp4; codecs="mp4a.40.2"') || canPlay(v, 'video/mp4; codecs="mp4a.40.2"');
  const mp3 = canPlay(a, "audio/mpeg");
  const flac = canPlay(a, "audio/flac") || canPlay(a, 'audio/mp4; codecs="flac"');
  const opus =
    canPlay(a, 'audio/ogg; codecs="opus"') ||
    canPlay(a, 'audio/webm; codecs="opus"') ||
    (env.isSafari && canPlay(a, 'audio/x-caf; codecs="opus"'));
  const vorbis = canPlay(a, 'audio/ogg; codecs="vorbis"') || canPlay(a, 'audio/webm; codecs="vorbis"');
  const pcm = canPlay(a, "audio/wav");
  const ac3 = canPlay(a, 'audio/mp4; codecs="ac-3"') || canPlay(v, 'video/mp4; codecs="ac-3"');
  const eac3 = canPlay(a, 'audio/mp4; codecs="ec-3"') || canPlay(v, 'video/mp4; codecs="ec-3"');

  let maxChannels = 2;
  if (ac3 || eac3) {
    maxChannels = 6;
  } else if (typeof window !== "undefined") {
    try {
      const AC = (window as any).AudioContext || (window as any).webkitAudioContext;
      if (typeof AC === "function") {
        // 避免无用户交互时创建过多 AudioContext，仅探测属性或轻量判断
        maxChannels = env.isChromium && !env.isMobile ? 2 : 2;
      }
    } catch {
      /* ignore */
    }
  }

  let hdrDisplay = false;
  try {
    if (typeof window !== "undefined" && typeof window.matchMedia === "function") {
      hdrDisplay = window.matchMedia("(dynamic-range: high)").matches;
    }
  } catch {
    /* ignore */
  }

  cachedCaps = {
    env,
    containers: { mp4, mov, mkv, webm },
    video: { h264, h264High10, hevc, hevcMain10, av1, av1Main10, vp9, vp8 },
    audio: { aac, mp3, flac, opus, vorbis, pcm, ac3, eac3, maxChannels },
    hdrDisplay,
  };
  return cachedCaps;
}

/** 将飞牛 wrapper（如 "matroska,webm" / "mov,mp4,m4a,3gp,3g2,mj2"）与文件扩展名归一为标准容器名。
 *  注意：.strm 是指向远程流媒体的虚拟文本文件而非视频封装，必须回落解析真实 wrapper！ */
export function normalizeContainerName(wrapper?: string, container?: string): string {
  const ext = (container || "").toLowerCase().trim().replace(/^\./, "");
  if (ext === "mp4" || ext === "m4v") return "mp4";
  if (ext === "mov") return "mov";
  if (ext === "mkv") return "mkv";
  if (ext === "webm") return "webm";

  const w = (wrapper || "").toLowerCase().trim();
  if (w) {
    const tokens = w.split(",").map((s) => s.trim()).filter(Boolean);
    if (tokens.includes("mp4") || tokens.includes("m4v")) return "mp4";
    if (tokens.includes("matroska") || tokens.includes("mkv")) return "mkv";
    if (tokens.includes("webm")) return "webm";
    if (tokens.includes("mov") || tokens.includes("quicktime")) return "mov";
    if (tokens[0]) return tokens[0];
  }

  if (ext && ext !== "strm") return ext;
  return "";
}

export function normalizeVideoCodec(codec: string): string {
  const c = (codec || "").toLowerCase().trim();
  if (c === "h264" || c === "h.264" || c === "avc" || c === "avc1") return "h264";
  if (c === "hevc" || c === "h265" || c === "h.265" || c === "hvc1" || c === "hev1") return "hevc";
  if (c === "av1" || c === "av01") return "av1";
  if (c === "vp9" || c === "vp09") return "vp9";
  if (c === "vp8" || c === "vp08") return "vp8";
  return c;
}

export function normalizeAudioCodec(codec: string): string {
  const c = (codec || "").toLowerCase().trim();
  if (!c) return "";
  if (c.includes("aac") || c.startsWith("mp4a")) return "aac";
  if (c === "mp3" || c === "mpeg") return "mp3";
  if (c === "flac") return "flac";
  if (c === "opus") return "opus";
  if (c === "vorbis") return "vorbis";
  if (c === "eac3" || c === "e-ac-3" || c === "ec-3" || c === "ec3") return "eac3";
  if (c === "ac3" || c === "ac-3") return "ac3";
  if (c.startsWith("pcm")) return "pcm";
  return c;
}

function isHevcRext(profile?: string): boolean {
  return (profile || "").toLowerCase().trim() === "rext";
}

function isH264High10(profile?: string): boolean {
  const p = (profile || "").toLowerCase().trim();
  return p === "high 10" || p === "high-10" || p === "high10";
}

function isHevcMain10(profile?: string): boolean {
  const p = (profile || "").toLowerCase().trim();
  return p === "main 10" || p === "main-10" || p === "main10";
}

/** 实时检测当前屏幕/浏览器窗口是否处于 HDR 高动态范围输出模式（不永久缓存，兼容切换显示器/开关系统 HDR）。 */
export function isHdrDisplayActive(): boolean {
  try {
    if (typeof window !== "undefined" && typeof window.matchMedia === "function") {
      return window.matchMedia("(dynamic-range: high)").matches;
    }
  } catch {
    /* ignore */
  }
  return false;
}

function safeDecodeHint(raw?: string): string {
  if (!raw) return "";
  try {
    return decodeURIComponent(raw);
  } catch {
    return raw;
  }
}

/** 识别片源 HDR/杜比视界类型：
 *  优先读 mediainfo 色彩字段与 dv_profile；若 STRM 片源尚未探测完整，则回退匹配文件名/直链路径中的 DV/HDR 标记。 */
export function detectHdrKind(meta?: HdrVideoMeta): HdrKind {
  if (!meta) return "none";
  if (typeof meta.dvProfile === "number" && meta.dvProfile > 0) return "dv";

  const strict = `${meta.colorTransfer || ""} ${meta.colorRangeType || ""} ${meta.videoProfile || ""}`.toLowerCase();
  if (strict.includes("dovi") || strict.includes("dolby") || /\bdv\b/.test(strict)) {
    return "dv";
  }
  if (strict.includes("hdr10+") || strict.includes("hdr10p") || strict.includes("hdr10plus")) {
    return "hdr10plus";
  }
  if (strict.includes("arib-std-b67") || /\bhlg\b/.test(strict)) {
    return "hlg";
  }
  if (strict.includes("smpte2084") || /\bpq\b/.test(strict) || strict.includes("hdr10")) {
    return "hdr10";
  }
  if (strict.includes("hdr")) {
    return "hdr";
  }

  // 部分压制/封装缺失 color_transfer，仅带 bt2020 + 10bit
  const prim = (meta.colorPrimaries || "").toLowerCase();
  const bitDepth = Number(meta.bitDepth) || 0;
  if (prim.includes("2020") && (bitDepth >= 10 || isHevcMain10(meta.videoProfile))) {
    return "hdr10";
  }

  // STRM 等远程文件在未完整刮削 mediainfo 时，兜底识别文件名与解码后的直链 URL
  const nameHint = `${safeDecodeHint(meta.fileName)} ${safeDecodeHint(meta.directLinkUrl)}`.toLowerCase();
  if (nameHint.trim()) {
    if (
      /杜比视界|dolby[\s._-]*vision|\bdovi\b|(?<![a-z0-9])dv(?![a-z0-9])/i.test(nameHint) ||
      /(?:^|[\s._\-\/\[])dv(?=[\u4e00-\u9fff]|[\s._\-\/\]]|$)/i.test(nameHint)
    ) {
      return "dv";
    }
    if (/hdr10\+|hdr10plus|hdr10p/i.test(nameHint)) {
      return "hdr10plus";
    }
    if (/(?<![a-z0-9])hlg(?![a-z0-9])/i.test(nameHint)) {
      return "hlg";
    }
    if (/hdr10|(?<![a-z0-9])hdr(?![a-z0-9])/i.test(nameHint)) {
      return "hdr10";
    }
  }

  return "none";
}

/** 飞牛原生网页同源判定：当前片源是否可走原画无损直连（含 STRM / 网盘直链优先策略）。 */
export function canDirectPlayNative(
  input: DirectPlayProbeInput,
  caps: BrowserMediaCapabilities = detectBrowserCapabilities(),
): { supported: boolean; reason: string } {
  const container = normalizeContainerName(input.wrapper, input.container);
  const vCodec = normalizeVideoCodec(input.videoCodec);
  const aCodec = normalizeAudioCodec(input.audioCodec ?? "");
  const profile = (input.videoProfile || "").trim();
  const hdrMode: HdrColorMode = input.hdrMode ?? "auto";
  const hdrKind = detectHdrKind(input.hdrMeta);
  const hdrScreen = isHdrDisplayActive();

  // 0) 音频轨道检查：切换非默认音轨时浏览器 <video> 无法直接选轨，必须转码切轨
  if (input.isDefaultAudio === false) {
    return { supported: false, reason: "切换非默认音轨" };
  }

  // 0a) HDR / 杜比视界色彩兼容性检查（覆盖本地文件与 STRM）：
  //     · 用户手动指定 force_sdr：一律走服务端色调映射；
  //     · auto 模式下：
  //       - 杜比视界（DV）：桌面 Chromium/Firefox 无原生 DV 解码，Profile 5 会发紫发绿、Profile 7/8 MKV 易丢元数据发灰，
  //         仅 Safari/iOS 在 HDR 屏幕且 MP4/MOV 容器下放行直连，其余走服务端映射；
  //       - HDR10 / HDR10+ / HLG：非 HDR 屏幕直连会发灰泛白；Chromium 对 MKV 封装的 HDR10 色彩元数据透传亦不稳定，
  //         默认走服务端 HDR→SDR 映射保证色彩准确（用户可在菜单手动切“原片 HDR 直出”覆盖）。
  if (hdrKind !== "none") {
    if (hdrMode === "force_sdr") {
      return { supported: false, reason: "HDR→SDR 映射" };
    }
    if (hdrMode === "auto") {
      if (hdrKind === "dv") {
        const safariNativeDv =
          (caps.env.isSafari || caps.env.isIOS) && hdrScreen && (container === "mp4" || container === "mov");
        if (!safariNativeDv) {
          return { supported: false, reason: "杜比视界映射" };
        }
      } else {
        if (!hdrScreen) {
          return { supported: false, reason: "HDR→SDR 映射" };
        }
        const effectiveContainer = container || inferContainerFromUrl(input.hdrMeta?.directLinkUrl || input.hdrMeta?.fileName);
        if (caps.env.isChromium && (effectiveContainer === "mkv" || (input.isStrm && !effectiveContainer))) {
          return { supported: false, reason: "MKV HDR 色彩映射" };
        }
      }
    }
  } else if (hdrMode === "force_sdr") {
    // 用户显式强制 SDR 映射时（例如片源未标注 HDR 元数据但肉眼发灰），强制走服务端转码映射
    return { supported: false, reason: "强制 SDR 映射" };
  }

  // 0b) 网盘直连 / STRM 优先放行（对齐飞牛官方「网盘直连播放（推荐）」与桌面端逻辑）：
  //     涵盖飞牛挂载的夸克网盘（cloud_storage_type=4）、115、阿里云盘、百度网盘及 STRM（9001）；
  //     除明确不可直连的致命组合（RExt、不支持的音频/容器、需色调映射的 HDR/DV）外，一律优先走网盘直连，
  //     避免落入 NAS 单线程中转/转码导致黑屏几十秒或触发网盘限速（起播失败仍有看门狗自动无感回退转码）。
  if (input.isStrm || input.hasDirectLink) {
    if (isHevcRext(profile)) return { supported: false, reason: "RExt 色度采样需转码" };
    if (container === "mkv" && !caps.containers.mkv) {
      return { supported: false, reason: "浏览器不支持 MKV 原生直连" };
    }
    if (vCodec === "hevc" && container === "mov" && caps.env.isSafari) {
      return { supported: false, reason: "Safari 不支持 MOV 封装 HEVC 直连" };
    }
    // 浏览器不支持的音频编码（如 DTS / TrueHD / MLP / 浏览器不支持的 AC3/EAC3）不可盲目直连，避免黑屏死等转圈
    if (aCodec) {
      const audioOk =
        (aCodec === "aac" && caps.audio.aac) ||
        (aCodec === "mp3" && caps.audio.mp3) ||
        (aCodec === "flac" && caps.audio.flac) ||
        (aCodec === "opus" && caps.audio.opus) ||
        (aCodec === "vorbis" && caps.audio.vorbis) ||
        (aCodec === "pcm" && caps.audio.pcm) ||
        (aCodec === "ac3" && caps.audio.ac3) ||
        (aCodec === "eac3" && caps.audio.eac3);
      if (!audioOk) {
        return { supported: false, reason: `音频编码 ${aCodec.toUpperCase()} 需转码` };
      }
    }
    if (!container && !vCodec && input.hasDirectLink) {
      return { supported: true, reason: "" };
    }
    if (container && ["mp4", "mov", "mkv", "webm"].includes(container)) {
      if (!vCodec || vCodec === "h264" || (vCodec === "hevc" && caps.video.hevc) || (vCodec === "av1" && caps.video.av1) || (vCodec === "vp9" && caps.video.vp9) || (vCodec === "vp8" && caps.video.vp8)) {
        return { supported: true, reason: "" };
      }
    }
    if (!container && input.hasDirectLink) {
      return { supported: true, reason: "" };
    }
  }

  // 1) 容器检查
  if (container === "mp4") {
    if (!caps.containers.mp4) return { supported: false, reason: "不支持 MP4 容器" };
  } else if (container === "mov") {
    if (!caps.containers.mov) return { supported: false, reason: "不支持 MOV 容器" };
  } else if (container === "mkv") {
    if (!caps.containers.mkv) return { supported: false, reason: "浏览器不支持 MKV 原生直连" };
  } else if (container === "webm") {
    if (!caps.containers.webm) return { supported: false, reason: "不支持 WebM 容器" };
  } else {
    return { supported: false, reason: container ? `容器 ${container.toUpperCase()} 需转码` : "未知容器" };
  }

  // 2) 视频编码 + Profile 检查（对齐飞牛 k2.isVideoStreamSupported）
  if (isHevcRext(profile)) {
    return { supported: false, reason: "RExt 色度采样需转码" };
  }
  if (vCodec === "hevc" && container === "mov" && caps.env.isSafari) {
    return { supported: false, reason: "Safari 不支持 MOV 封装 HEVC 直连" };
  }
  if (vCodec === "h264") {
    if (!caps.video.h264) return { supported: false, reason: "不支持 H.264" };
    if (isH264High10(profile) && !caps.video.h264High10) {
      return { supported: false, reason: "H.264 10bit 需转码" };
    }
  } else if (vCodec === "hevc") {
    if (!caps.video.hevc) return { supported: false, reason: "浏览器不支持 HEVC 硬解" };
    if (isHevcMain10(profile) && !caps.video.hevcMain10) {
      return { supported: false, reason: "HEVC Main 10 需转码" };
    }
  } else if (vCodec === "av1") {
    if (!caps.video.av1) return { supported: false, reason: "浏览器不支持 AV1" };
  } else if (vCodec === "vp9") {
    if (!caps.video.vp9) return { supported: false, reason: "浏览器不支持 VP9" };
  } else if (vCodec === "vp8") {
    if (!caps.video.vp8) return { supported: false, reason: "浏览器不支持 VP8" };
  } else {
    return { supported: false, reason: `视频编码 ${vCodec || "未知"} 需转码` };
  }

  // 3) 音频轨道与编码检查（对齐飞牛 k2.isAudioStreamSupported）
  if (aCodec) {
    const okAudio =
      (aCodec === "aac" && caps.audio.aac) ||
      (aCodec === "mp3" && caps.audio.mp3) ||
      (aCodec === "flac" && caps.audio.flac) ||
      (aCodec === "opus" && caps.audio.opus) ||
      (aCodec === "vorbis" && caps.audio.vorbis) ||
      (aCodec === "pcm" && caps.audio.pcm) ||
      (aCodec === "ac3" && caps.audio.ac3) ||
      (aCodec === "eac3" && caps.audio.eac3);
    if (!okAudio) {
      return { supported: false, reason: `音频 ${aCodec.toUpperCase()} 需转码` };
    }
  }

  return { supported: true, reason: "" };
}

/** 转码视频编码器选择：
 *  飞牛转码默认产出 MPEG-TS (.ts) 分片；标准 hls.js 的 TS demuxer 仅支持 H.264/AVC，
 *  收到 HEVC TS 分片会直接报 MEDIA_ERROR / fragParsingError！
 *  因此仅 Safari / iOS 原生 HLS 且支持 HEVC 时使用 hevc，其余浏览器统一走 h264 保证 100% 可解。 */
export function pickTranscodeVideoEncoder(
  videoCodec: string,
  videoProfile?: string,
  caps: BrowserMediaCapabilities = detectBrowserCapabilities(),
): "hevc" | "h264" {
  if (isHevcRext(videoProfile)) return "h264";
  const nativeHlsHevc = (caps.env.isSafari || caps.env.isIOS) && caps.video.hevc;
  if (!nativeHlsHevc) return "h264";
  const c = normalizeVideoCodec(videoCodec);
  if (c === "hevc" || c === "av1" || c === "vp8" || c === "vp9") {
    return "hevc";
  }
  return "h264";
}

/** 对齐飞牛官方 Sfe：源声道 >= 6 且浏览器支持多声道时输出 6 声道，否则 2 声道。 */
export function pickTranscodeChannels(
  srcChannels?: number,
  caps: BrowserMediaCapabilities = detectBrowserCapabilities(),
): 2 | 6 {
  if (typeof srcChannels === "number" && srcChannels >= 6 && caps.audio.maxChannels >= 6) {
    return 6;
  }
  return 2;
}

/** 源片为 HDR/DV 或目标编码为 8-bit H.264 时，通知飞牛服务端开启 forced_sdr 色调映射防止画面发灰偏色。
 *  关键事实：8-bit H.264 无法承载 10-bit HDR10/DV；即使显示器本身支持 HDR，只要转码编码器是 h264，
 *  就必须传 forced_sdr=1，否则服务端直接把 PQ/BT.2020 压进 H.264 会导致画面惨白发灰。 */
export function shouldForceSdr(
  metaOrTransfer?: HdrVideoMeta | string,
  colorRangeTypeOrOpts?: string | { videoEncoder?: "hevc" | "h264"; hdrMode?: HdrColorMode },
  caps: BrowserMediaCapabilities = detectBrowserCapabilities(),
): boolean {
  let meta: HdrVideoMeta;
  let videoEncoder: "hevc" | "h264" | undefined;
  let hdrMode: HdrColorMode = "auto";

  if (metaOrTransfer && typeof metaOrTransfer === "object") {
    meta = metaOrTransfer;
    if (colorRangeTypeOrOpts && typeof colorRangeTypeOrOpts === "object") {
      videoEncoder = colorRangeTypeOrOpts.videoEncoder;
      if (colorRangeTypeOrOpts.hdrMode) hdrMode = colorRangeTypeOrOpts.hdrMode;
    }
  } else {
    meta = {
      colorTransfer: typeof metaOrTransfer === "string" ? metaOrTransfer : undefined,
      colorRangeType: typeof colorRangeTypeOrOpts === "string" ? colorRangeTypeOrOpts : undefined,
    };
  }

  if (hdrMode === "force_sdr") return true;
  const hdrKind = detectHdrKind(meta);
  if (hdrKind === "none") return false;

  // 8-bit H.264 永远无法正确承载 HDR10 / DV，必须由服务端做 Tone Mapping
  if (videoEncoder === "h264") return true;
  if (hdrMode === "direct_hdr") return false;

  // 仅 HEVC 转码 + HDR 屏幕且非 DV 时才保留 HDR 输出（Safari/iOS 原生 HLS HEVC）
  const hdrScreen = isHdrDisplayActive();
  if (hdrKind === "dv" && !(caps.env.isSafari || caps.env.isIOS)) {
    return true;
  }
  return !hdrScreen;
}

function inferContainerFromUrl(raw?: string): string {
  const s = safeDecodeHint(raw).toLowerCase();
  if (!s) return "";
  if (/\.mkv(?:[/?#]|$)/.test(s)) return "mkv";
  if (/\.mp4(?:[/?#]|$)|\.m4v(?:[/?#]|$)/.test(s)) return "mp4";
  if (/\.mov(?:[/?#]|$)/.test(s)) return "mov";
  if (/\.webm(?:[/?#]|$)/.test(s)) return "webm";
  return "";
}
