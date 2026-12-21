// player/subtitles/pickPreferredSubtitle.ts —— 字幕自动选轨纯函数（简体中文 > 繁体中文 > 通用中文）。
//
// 优先级口径：
//   1. 简体中文（chs / sc / zh-cn / zh-hans / 简体 / 简中 / 简日 / 简英 等）；
//   2. 繁体中文（cht / tc / zh-tw / zh-hk / zh-hant / 繁体 / 繁中 / 繁日 / 繁英 / 正体 等）；
//   3. 通用中文（zh / chi / zho / cmn / 中文 / 汉语 / 国语 / 中字）；
//   同语言层级内：外挂文本字幕（零转码秒开）> 内嵌文本字幕（WebVTT）> 内嵌位图字幕（PGS/SUP）。
//   若全部轨道均无中文，仅当存在 isDefault 的外挂文本字幕时才回退选中，避免误触发内嵌非中文字幕转码。

import type { TrackDesc } from "../engine/MediaEngine";
import { isBitmapSubtitleCodec } from "./JassubSubtitle";

const SIMPLIFIED_ZH_RE =
  /(?:^|[\s._\-[\]()（）/|,])(chs|sc|zh[-_]?cn|zh[-_]?sg|zh[-_]?hans|hans|gb|gbk)(?:$|[\s._\-[\]()（）/|,])|简体|简中|简日|简英|简繁|双语.*简|简.*双语/i;

const TRADITIONAL_ZH_RE =
  /(?:^|[\s._\-[\]()（）/|,])(cht|tc|zh[-_]?tw|zh[-_]?hk|zh[-_]?mo|zh[-_]?hant|hant|big5)(?:$|[\s._\-[\]()（）/|,])|繁体|繁體|繁中|繁日|繁英|正体|正體|雙語.*繁|繁.*雙語/i;

const GENERIC_ZH_RE =
  /(?:^|[\s._\-[\]()（）/|,])(zh|chi|zho|cmn|cn|chinese)(?:$|[\s._\-[\]()（）/|,])|中文|汉语|漢語|国语|國語|中字|中英|中日/i;

export function classifyChineseSubRank(track: TrackDesc): number {
  const hay = `${track.language || ""} ${track.title || ""}`.trim();
  if (!hay) return 0;
  if (SIMPLIFIED_ZH_RE.test(hay)) return 300;
  if (TRADITIONAL_ZH_RE.test(hay)) return 200;
  if (GENERIC_ZH_RE.test(hay)) return 100;
  return 0;
}

export function isTrackBitmap(track: TrackDesc): boolean {
  return !!track.isBitmap || isBitmapSubtitleCodec(track.format || track.codec || "");
}

export function isTrackExternalText(track: TrackDesc): boolean {
  return (!!track.isExternal || !!track.url) && !isTrackBitmap(track);
}

/** 从字幕列表中选出首选自动挂载字幕（简体中文 > 繁体中文 > 通用中文）。 */
export function pickPreferredSubtitle(tracks: TrackDesc[]): TrackDesc | null {
  if (!tracks || tracks.length === 0) return null;

  let best: TrackDesc | null = null;
  let bestScore = -1;

  for (const t of tracks) {
    const langRank = classifyChineseSubRank(t);
    if (langRank <= 0) continue;
    const isExtText = isTrackExternalText(t);
    const isBit = isTrackBitmap(t);
    const kindBonus = isExtText ? 40 : isBit ? 0 : 20;
    const defaultBonus = t.isDefault ? 5 : 0;
    const score = langRank + kindBonus + defaultBonus;
    if (score > bestScore) {
      bestScore = score;
      best = t;
    }
  }

  if (best) return best;

  // 无任何中文字幕时，仅回退默认外挂文本字幕（零转码、不误触非中文内嵌轨）
  const extText = tracks.filter(isTrackExternalText);
  return extText.find((t) => t.isDefault) ?? null;
}
