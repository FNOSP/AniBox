// player/components/MpvMenusContent.ts —— 1:1 复刻 modernz.lua:3762-4478 与 smart_skip/menu.lua:426-521 全部菜单数据构建器。

import type { MpvIconName } from "../icons/mpvIcons";
import type { MpvMenuKind } from "../hooks/useHoverMenu";
import type { PlaybackSnapshot } from "../PlaybackManager";
import type { EpisodeItem, SeasonOption } from "../episodeTypes";
import type { DanmakuController } from "../danmaku/DanmakuLayer";
import type { ChapterMark } from "./MpvSeekBar";
import {
  DEFAULT_VIDEO_VISUAL,
  VIDEO_PRESETS,
  describeVideoPreset,
  type AspectOverride,
  type VideoVisualState,
} from "./VideoFilterStyle";
import { formatBitrate, formatChannels, formatShortTs, formatTime } from "../formatTime";
import { formatResolutionLabel, tierKey, type QualityTier } from "../quality";
import { padEp } from "../episodeTypes";
import { imgUrl } from "../../lib/images";
import { DEFAULT_DANMAKU_STYLE } from "../danmaku/DanmakuEngine";

export interface MpvMenuItem {
  id: string;
  label: string;
  meta?: string;
  active?: boolean;
  icon?: MpvIconName;
  cover?: string;
  submenu?: MpvMenuKind;
  submenuArg?: string;
  sep?: boolean;
  keepOpen?: boolean;
  disabled?: boolean;
  action?: () => void;
}

export interface MpvMenuData {
  title?: string;
  headerLink?: { label: string; submenu: MpvMenuKind; arg?: string };
  items: MpvMenuItem[];
  iconsMode?: boolean;
  coversMode?: boolean;
  isDetail?: boolean;
  isContext?: boolean;
  unlimitedRows?: boolean;
}

export interface SkipManualState {
  enabled: boolean;
  autoSkip: boolean;
  introStart: number;
  introEnd: number;
  outroStart: number;
  outroEnd: number;
  leadSec: number;
  introWindowSec: number;
  outroWindowSec: number;
  manualSkipDurSec: number;
  preSeekPos: number | null;
}

export interface MenuBuildContext {
  kind: MpvMenuKind;
  arg?: string;
  title: string;
  snap: PlaybackSnapshot | null;
  playing: boolean;
  eofReached: boolean;
  pos: number;
  duration: number;
  bufferedEnd: number;
  volume: number;
  muted: boolean;
  rate: number;
  videoDisplayW: number;
  videoDisplayH: number;
  fileLoop: boolean;
  fullscreen: boolean;
  pipSupported: boolean;
  danmakuOn: boolean;
  danmakuCtrl: DanmakuController | null;
  activeSubGuid: string | null;
  subOffsetSec: number;
  subFontScale: number;
  subBottomPct: number;
  localSubName: string;
  visual: VideoVisualState;
  chapters: ChapterMark[];
  episodes: EpisodeItem[];
  seasons: SeasonOption[];
  activeSeasonGuid: string;
  seasonTitle: string;
  currentEpGuid: string;
  skipState: SkipManualState;
  // 回调动作
  onTogglePlay: () => void;
  onReplay: () => void;
  onToggleDanmaku: () => void;
  onSelectSub: (guid: string | null) => void;
  onPickLocalSub: () => void;
  onStepSubOffset: (delta: number | null) => void;
  onStepSubScale: (delta: number | null) => void;
  onStepSubBottom: (delta: number | null) => void;
  onSelectAudio: (guid: string) => void;
  onPatchVisual: (patch: Partial<VideoVisualState>) => void;
  onResetVisual: () => void;
  onResetEqualizer: () => void;
  onResetTransform: () => void;
  onSetRate: (rate: number) => void;
  onSelectQuality: (target: number | QualityTier) => void;
  onSeek: (sec: number) => void;
  onSelectEpisode: (ep: EpisodeItem) => void;
  onSelectSeason: (seasonGuid: string) => void;
  onToggleFileLoop: () => void;
  onToggleFullscreen: () => void;
  onScreenshot: () => void;
  onTogglePip: () => void;
  onExit: () => void;
  onSkipAction: (
    op:
      | "toggle_enabled"
      | "toggle_auto"
      | "mark_intro_start"
      | "mark_intro_end"
      | "mark_outro_start"
      | "mark_outro_end"
      | "test_intro_end"
      | "test_outro_start"
      | "back_pre_seek"
      | "clear_marks"
      | "step_lead"
      | "step_intro_window"
      | "step_outro_window"
      | "step_manual_dur",
    delta?: number,
  ) => void;
  onToast: (msg: string) => void;
}

const LANG_NAMES: Record<string, string> = {
  en: "English", eng: "English",
  ja: "Japanese", jpn: "Japanese",
  zh: "Chinese", chi: "Chinese", zho: "Chinese", chs: "简中", cht: "繁中",
  ko: "Korean", kor: "Korean",
  fr: "French", fre: "French",
  de: "German", ger: "German",
  es: "Spanish", spa: "Spanish",
  ru: "Russian", rus: "Russian",
};

const CODEC_NAMES: Record<string, string> = {
  eac3: "E-AC-3", ac3: "AC-3", aac: "AAC", opus: "Opus", flac: "FLAC",
  truehd: "TrueHD", dts: "DTS", mp3: "MP3", vorbis: "Vorbis", alac: "ALAC",
  ass: "ASS", ssa: "SSA", subrip: "SRT", srt: "SRT",
  hdmv_pgs_subtitle: "PGS", pgssub: "PGS", webvtt: "WebVTT", vtt: "WebVTT",
};

function langName(code?: string): string {
  if (!code) return "";
  const low = code.toLowerCase();
  return LANG_NAMES[low] ?? code.toUpperCase();
}

function codecName(code?: string): string {
  if (!code) return "";
  const low = code.toLowerCase();
  return CODEC_NAMES[low] ?? code.toUpperCase();
}

function speedLabel(v: number): string {
  if (Math.abs(v - 1) < 0.001) return "正常";
  return `${Number(v.toFixed(2))}×`;
}

// 对齐 modernz.lua:3748-3760 弹幕样式预设
const DM_STYLE_FIELDS: Array<{
  key: "fontsize" | "outline" | "shadow" | "scrolltime" | "opacity" | "displayarea";
  label: string;
  presets: string[];
}> = [
  { key: "fontsize", label: "大小", presets: ["24", "30", "36", "42"] },
  { key: "outline", label: "描边", presets: ["0", "1.0", "1.2", "1.5", "2.0"] },
  { key: "shadow", label: "阴影", presets: ["0", "1", "2"] },
  { key: "scrolltime", label: "速度（停留时长）", presets: ["8", "12", "16", "20"] },
  { key: "opacity", label: "透明度", presets: ["0.4", "0.7", "1.0"] },
  { key: "displayarea", label: "显示范围", presets: ["0.35", "0.5", "0.75", "1.0"] },
];

function dmFontPxFromScale(scale: number): number {
  return Math.round((scale / DEFAULT_DANMAKU_STYLE.fontScale) * 30);
}

function dmScaleFromFontPx(px: number): number {
  return DEFAULT_DANMAKU_STYLE.fontScale * (px / 30);
}

export function buildMpvMenu(ctx: MenuBuildContext): MpvMenuData {
  const { kind, arg } = ctx;

  // ── 1. 字幕菜单（对齐 modernz.lua:3769-3808）──
  if (kind === "sub") {
    const items: MpvMenuItem[] = [
      {
        id: "sub-off",
        label: "关闭",
        active: ctx.activeSubGuid === null && !ctx.localSubName,
        action: () => ctx.onSelectSub(null),
      },
    ];
    if (ctx.localSubName) {
      items.push({
        id: "sub-local",
        label: ctx.localSubName,
        meta: "外部",
        active: ctx.activeSubGuid === "__local__",
        sep: true,
        keepOpen: true,
      });
    }
    const tracks = ctx.snap?.subtitleTracks ?? [];
    tracks.forEach((t, idx) => {
      const lang = langName(t.language);
      const label = t.title || lang || `轨道 ${idx + 1}`;
      const metaParts: string[] = [];
      if (t.title && lang && t.title !== lang) metaParts.push(lang);
      const c = codecName(t.format || t.codec);
      if (c) metaParts.push(c);
      if (t.isExternal) metaParts.push("外部");
      items.push({
        id: `sub-${t.guid}`,
        label,
        meta: metaParts.join(" · ") || undefined,
        active: ctx.activeSubGuid === t.guid,
        sep: idx === 0 && !ctx.localSubName,
        action: () => ctx.onSelectSub(t.guid),
      });
    });
    // 对齐 modernz.lua:3798-3807 字幕功能行
    items.push(
      {
        id: "sub-load-file",
        label: "加载字幕文件…",
        sep: true,
        action: () => ctx.onPickLocalSub(),
      },
      {
        id: "sub-delay-up",
        label: "字幕延迟 +1 秒",
        meta: ctx.subOffsetSec !== 0 ? `${ctx.subOffsetSec > 0 ? "+" : ""}${ctx.subOffsetSec.toFixed(1)}s` : undefined,
        keepOpen: true,
        action: () => ctx.onStepSubOffset(1),
      },
      {
        id: "sub-delay-down",
        label: "字幕延迟 -1 秒",
        keepOpen: true,
        action: () => ctx.onStepSubOffset(-1),
      },
      {
        id: "sub-delay-reset",
        label: "字幕延迟清零",
        keepOpen: true,
        action: () => ctx.onStepSubOffset(null),
      },
      {
        id: "sub-scale-up",
        label: "字幕字号 +10%",
        meta: `${Math.round(ctx.subFontScale * 100)}%`,
        sep: true,
        keepOpen: true,
        action: () => ctx.onStepSubScale(0.1),
      },
      {
        id: "sub-scale-down",
        label: "字幕字号 -10%",
        keepOpen: true,
        action: () => ctx.onStepSubScale(-0.1),
      },
      {
        id: "sub-pos-up",
        label: "字幕上移",
        meta: `底距 ${ctx.subBottomPct}%`,
        keepOpen: true,
        action: () => ctx.onStepSubBottom(2),
      },
      {
        id: "sub-pos-down",
        label: "字幕下移",
        keepOpen: true,
        action: () => ctx.onStepSubBottom(-2),
      },
    );
    return { title: "字幕", items };
  }

  // ── 2. 音轨菜单（对齐 modernz.lua:3769-3794）──
  if (kind === "audio") {
    const tracks = ctx.snap?.audioTracks ?? [];
    const items: MpvMenuItem[] =
      tracks.length === 0
        ? [{ id: "audio-none", label: "无音轨", disabled: true }]
        : tracks.map((t, idx) => {
            const lang = langName(t.language);
            const label = t.title || lang || `轨道 ${idx + 1}`;
            const metaParts: string[] = [];
            if (t.title && lang && t.title !== lang) metaParts.push(lang);
            const c = codecName(t.codec);
            if (c) metaParts.push(c);
            const ch = formatChannels(t.channels);
            if (ch) metaParts.push(ch);
            return {
              id: `audio-${t.guid}`,
              label,
              meta: metaParts.join(" · ") || undefined,
              active: ctx.snap?.currentAudioGuid === t.guid,
              action: () => ctx.onSelectAudio(t.guid),
            };
          });
    return { title: "音频", items };
  }

  // ── 3. 清晰度菜单（对齐飞牛原生清晰度档位 + modernz 布局）──
  if (kind === "quality") {
    const tiers = ctx.snap?.tiers ?? [];
    const curHeight = ctx.snap?.currentHeight ?? 0;
    const curKey = ctx.snap?.currentTierKey ?? "original";
    const canDirect = !!ctx.snap?.canDirectOriginal;
    const remuxTier = tiers.find((t) => t.isRemux) ?? tiers[0];
    const origRes = remuxTier
      ? formatResolutionLabel(remuxTier.resolution, remuxTier.height)
      : ctx.snap?.sourceMeta.sourceHeight
        ? formatResolutionLabel("", ctx.snap.sourceMeta.sourceHeight)
        : "";
    const origBitrate = remuxTier?.bitrate || ctx.snap?.sourceMeta.videoBitrate || 0;
    const origMetaParts = [canDirect ? "直连" : "原画转码", formatBitrate(origBitrate)].filter(Boolean);
    const transcodeTiers = tiers.filter((t) => t !== remuxTier);

    const items: MpvMenuItem[] = [
      {
        id: "q-orig",
        label: origRes ? `原画 ${origRes}` : "原画",
        meta: origMetaParts.join(" ") || undefined,
        active: curHeight === 0,
        action: () => ctx.onSelectQuality(0),
      },
      ...transcodeTiers.map((t, idx) => ({
        id: `q-${idx}-${tierKey(t)}`,
        label: formatResolutionLabel(t.resolution, t.height),
        meta: formatBitrate(t.bitrate) || undefined,
        active: curHeight !== 0 && curKey === tierKey(t),
        action: () => ctx.onSelectQuality(t),
      })),
    ];
    return { title: "清晰度", items };
  }

  // ── 4. 弹幕主菜单 + 子菜单（对齐 modernz.lua:4151-4178, 4304-4359）──
  if (kind === "danmaku") {
    const dm = ctx.danmakuCtrl?.state;
    const items: MpvMenuItem[] = [
      {
        id: "dm-toggle",
        label: `开启弹幕：${ctx.danmakuOn ? "开" : "关"}`,
        meta: dm && dm.count > 0 ? `${dm.count} 条` : dm?.loading ? "加载中…" : undefined,
        active: ctx.danmakuOn,
        action: () => ctx.onToggleDanmaku(),
      },
      {
        id: "dm-search",
        label: "搜索弹幕",
        meta: dm?.meta?.matchedTitle || (dm && dm.count > 0) ? "已匹配" : undefined,
        submenu: "danmaku-search",
      },
      {
        id: "dm-style",
        label: "弹幕样式",
        submenu: "danmaku-style",
      },
      {
        id: "dm-block",
        label: "按类型屏蔽",
        submenu: "danmaku-block",
      },
      {
        id: "dm-offset",
        label: "弹幕偏移",
        meta: dm && Math.abs(dm.offsetSec) > 0.01 ? `${dm.offsetSec > 0 ? "+" : ""}${dm.offsetSec.toFixed(1)}s` : undefined,
        submenu: "danmaku-offset",
      },
      {
        id: "dm-reload",
        label: "重新拉取弹幕",
        sep: true,
        keepOpen: true,
        action: () => {
          ctx.danmakuCtrl?.actions.reload();
          ctx.onToast("正在重新拉取弹幕…");
        },
      },
    ];
    return { title: "弹幕", items };
  }

  if (kind === "danmaku-search") {
    const dm = ctx.danmakuCtrl?.state;
    const cands = dm?.candidates ?? [];
    const items: MpvMenuItem[] = [];

    // 先展示当前已自动命中的弹幕来源，避免用户误以为未匹配
    const sources = dm?.meta?.sources ?? [];
    const hitSources = sources.filter((s) => s.used && s.count > 0);
    if (hitSources.length > 0) {
      hitSources.forEach((s, idx) => {
        const sub = [s.matchedTitle, s.episodeTitle].filter(Boolean).join(" ");
        items.push({
          id: `dm-hit-${idx}-${s.key}`,
          label: sub ? `当前已匹配 ${s.label} ${sub}` : `当前已匹配 ${s.label}`,
          meta: `${s.count} 条`,
          active: true,
          disabled: true,
        });
      });
    } else if (dm && dm.count > 0) {
      items.push({
        id: "dm-hit-summary",
        label: `当前已匹配 ${dm.meta?.matchedTitle || dm.meta?.source || "弹幕"}`,
        meta: `${dm.count} 条`,
        active: true,
        disabled: true,
      });
    }

    const needSep = items.length > 0;
    if (dm?.searching) {
      items.push({ id: "dm-searching", label: "正在搜索候选弹幕源…", sep: needSep, disabled: true });
    } else if (dm?.searchError) {
      items.push({ id: "dm-search-err", label: `搜索失败：${dm.searchError}`, sep: needSep, disabled: true });
    } else if (cands.length === 0) {
      items.push({
        id: "dm-empty-search",
        label: dm?.searchKeyword ? "未找到匹配的候选弹幕源" : "在上方输入剧名按回车搜索",
        sep: needSep,
        disabled: true,
      });
    } else {
      cands.forEach((c, idx) => {
        items.push({
          id: `dm-cand-${idx}-${c.bvid}`,
          label: c.title || c.bvid,
          meta: [c.source, c.duration].filter(Boolean).join(" ") || c.bvid,
          sep: idx === 0 && needSep,
          action: () => {
            void ctx.danmakuCtrl?.actions
              .pick(c.bvid)
              .then(() => ctx.onToast(`已加载弹幕源：${c.title || c.bvid}`))
              .catch((e: any) => ctx.onToast(`加载弹幕源失败：${e?.message ?? e}`));
          },
        });
      });
    }
    if (dm?.meta?.matchedTitle || (dm && dm.count > 0)) {
      items.push({
        id: "dm-clear-match",
        label: "清除当前弹幕匹配缓存",
        sep: true,
        action: () => {
          ctx.danmakuCtrl?.actions.clearMatch();
          ctx.onToast("已清除弹幕匹配缓存");
        },
      });
    }
    return { title: "搜索弹幕", items };
  }

  if (kind === "danmaku-style") {
    const st = ctx.danmakuCtrl?.state.style ?? DEFAULT_DANMAKU_STYLE;
    const currentVal = (k: (typeof DM_STYLE_FIELDS)[number]["key"]) => {
      switch (k) {
        case "fontsize": return String(dmFontPxFromScale(st.fontScale));
        case "outline": return st.outline.toFixed(1);
        case "shadow": return String(st.shadow);
        case "scrolltime": return String(st.scrollDuration);
        case "opacity": return st.opacity.toFixed(1);
        case "displayarea": return String(Number(st.displayArea.toFixed(2)));
      }
    };
    const items: MpvMenuItem[] = [
      {
        id: "dm-bold",
        label: `粗体：${st.bold ? "开" : "关"}`,
        active: st.bold,
        keepOpen: true,
        action: () => ctx.danmakuCtrl?.actions.patchStyle({ bold: !st.bold }),
      },
      ...DM_STYLE_FIELDS.map((f) => ({
        id: `dm-st-${f.key}`,
        label: `${f.label}：${currentVal(f.key)}`,
        submenu: "danmaku-style-field" as MpvMenuKind,
        submenuArg: f.key,
      })),
      {
        id: "dm-auto-scale",
        label: `密度自适应：${st.autoScale ? "开" : "关"}`,
        active: st.autoScale,
        keepOpen: true,
        action: () => ctx.danmakuCtrl?.actions.patchStyle({ autoScale: !st.autoScale }),
      },
      {
        id: "dm-to-block",
        label: "按类型屏蔽",
        submenu: "danmaku-block",
      },
      {
        id: "dm-style-reset",
        label: "恢复默认样式",
        sep: true,
        keepOpen: true,
        action: () => {
          ctx.danmakuCtrl?.actions.resetStyle();
          ctx.onToast("弹幕样式已恢复默认");
        },
      },
    ];
    return { title: "弹幕样式", items };
  }

  if (kind === "danmaku-style-field") {
    const st = ctx.danmakuCtrl?.state.style ?? DEFAULT_DANMAKU_STYLE;
    const field = DM_STYLE_FIELDS.find((f) => f.key === arg) ?? DM_STYLE_FIELDS[0];
    const items: MpvMenuItem[] = field.presets.map((v) => {
      const num = Number(v);
      let active = false;
      if (field.key === "fontsize") active = Math.abs(dmFontPxFromScale(st.fontScale) - num) <= 1;
      else if (field.key === "outline") active = Math.abs(st.outline - num) < 0.05;
      else if (field.key === "shadow") active = st.shadow === num;
      else if (field.key === "scrolltime") active = st.scrollDuration === num;
      else if (field.key === "opacity") active = Math.abs(st.opacity - num) < 0.05;
      else if (field.key === "displayarea") active = Math.abs(st.displayArea - num) < 0.04;
      return {
        id: `dm-val-${field.key}-${v}`,
        label: v,
        active,
        keepOpen: true,
        action: () => {
          if (field.key === "fontsize") ctx.danmakuCtrl?.actions.patchStyle({ fontScale: dmScaleFromFontPx(num) });
          else if (field.key === "outline") ctx.danmakuCtrl?.actions.patchStyle({ outline: num });
          else if (field.key === "shadow") ctx.danmakuCtrl?.actions.patchStyle({ shadow: num });
          else if (field.key === "scrolltime") ctx.danmakuCtrl?.actions.patchStyle({ scrollDuration: num });
          else if (field.key === "opacity") ctx.danmakuCtrl?.actions.patchStyle({ opacity: num });
          else if (field.key === "displayarea") ctx.danmakuCtrl?.actions.patchStyle({ displayArea: num });
        },
      };
    });
    return { title: field.label, items };
  }

  if (kind === "danmaku-block") {
    const f = ctx.danmakuCtrl?.state.filter ?? { blacklist: [], blockTypes: [], blockColor: false };
    const scrollBlocked = f.blockTypes.includes(1) || f.blockTypes.includes(2) || f.blockTypes.includes(3);
    const topBlocked = f.blockTypes.includes(5);
    const bottomBlocked = f.blockTypes.includes(4);
    const colorBlocked = !!f.blockColor;
    const defs: Array<{ key: "scroll" | "top" | "bottom" | "color"; label: string; blocked: boolean }> = [
      { key: "scroll", label: "滚动弹幕", blocked: scrollBlocked },
      { key: "top", label: "顶部弹幕", blocked: topBlocked },
      { key: "bottom", label: "底部弹幕", blocked: bottomBlocked },
      { key: "color", label: "彩色弹幕", blocked: colorBlocked },
    ];
    const items: MpvMenuItem[] = [
      ...defs.map((d) => ({
        id: `dm-blk-${d.key}`,
        label: `${d.blocked ? "已屏蔽：" : "显示中："}${d.label}`,
        active: !d.blocked,
        keepOpen: true,
        action: () => ctx.danmakuCtrl?.actions.toggleBlockKey(d.key),
      })),
      {
        id: "dm-blk-clear",
        label: "▶ 全部显示（清空屏蔽）",
        sep: true,
        keepOpen: true,
        action: () => ctx.danmakuCtrl?.actions.toggleBlockKey("clear"),
      },
    ];
    return { title: "按类型屏蔽", items };
  }

  if (kind === "danmaku-offset") {
    const off = ctx.danmakuCtrl?.state.offsetSec ?? 0;
    const fmt = (n: number) => (Math.abs(n) < 0.05 ? "弹幕偏移：已清零" : `弹幕偏移：${n > 0 ? "+" : ""}${n.toFixed(1)} 秒`);
    return {
      title: "弹幕偏移",
      items: [
        {
          id: "dm-off-cur",
          label: `当前偏移：${off > 0 ? "+" : ""}${off.toFixed(1)} 秒`,
          disabled: true,
        },
        {
          id: "dm-off-up",
          label: "偏移 +1 秒",
          keepOpen: true,
          action: () => ctx.onToast(fmt(ctx.danmakuCtrl?.actions.stepOffset(1) ?? 0)),
        },
        {
          id: "dm-off-down",
          label: "偏移 -1 秒",
          keepOpen: true,
          action: () => ctx.onToast(fmt(ctx.danmakuCtrl?.actions.stepOffset(-1) ?? 0)),
        },
        {
          id: "dm-off-clear",
          label: "清除偏移",
          keepOpen: true,
          action: () => ctx.onToast(fmt(ctx.danmakuCtrl?.actions.stepOffset(null) ?? 0)),
        },
      ],
    };
  }

  // ── 5. 着色器 / 画面增强菜单（对应 modernz.lua:4179-4303 + input.conf:72-83, 119-142）──
  if (kind === "shader") {
    const desc = describeVideoPreset(ctx.visual);
    const items: MpvMenuItem[] = [
      {
        id: "sh-off",
        label: "关闭画面增强",
        active: ctx.visual.preset === "off" && !desc,
        action: () => {
          ctx.onResetVisual();
          ctx.onToast("画面增强与滤镜已重置");
        },
      },
    ];
    if (desc) {
      items.push({ id: "sh-cur", label: `当前：${desc}`, disabled: true });
    }
    VIDEO_PRESETS.filter((p) => p.id !== "off").forEach((p, idx) => {
      items.push({
        id: `sh-preset-${p.id}`,
        label: p.label,
        active: ctx.visual.preset === p.id,
        sep: idx === 0,
        action: () => {
          ctx.onPatchVisual({ preset: p.id });
          ctx.onToast(`画面预设：${p.desc}`);
        },
      });
    });
    items.push(
      {
        id: "sh-eq",
        label: "视频均衡器（亮度/对比度/饱和度）",
        sep: true,
        submenu: "shader-eq",
      },
      {
        id: "sh-transform",
        label: "画面比例与变换（裁切/旋转/翻转）",
        submenu: "shader-transform",
      },
      {
        id: "sh-browser-note",
        label: "网页端不支持 mpv GLSL（Anime4K/FSRCNNX）",
        sep: true,
        disabled: true,
      },
    );
    return { title: "着色器 / 画面", items };
  }

  if (kind === "shader-eq") {
    const v = ctx.visual;
    const clamp = (n: number, lo: number, hi: number) => Math.max(lo, Math.min(hi, n));
    return {
      title: "视频均衡器",
      items: [
        {
          id: "eq-c-plus",
          label: "对比度 +5",
          meta: `${v.contrast >= 0 ? "+" : ""}${v.contrast}`,
          keepOpen: true,
          action: () => ctx.onPatchVisual({ contrast: clamp(v.contrast + 5, -50, 50) }),
        },
        {
          id: "eq-c-minus",
          label: "对比度 -5",
          keepOpen: true,
          action: () => ctx.onPatchVisual({ contrast: clamp(v.contrast - 5, -50, 50) }),
        },
        {
          id: "eq-b-plus",
          label: "亮度 +5",
          meta: `${v.brightness >= 0 ? "+" : ""}${v.brightness}`,
          sep: true,
          keepOpen: true,
          action: () => ctx.onPatchVisual({ brightness: clamp(v.brightness + 5, -50, 50) }),
        },
        {
          id: "eq-b-minus",
          label: "亮度 -5",
          keepOpen: true,
          action: () => ctx.onPatchVisual({ brightness: clamp(v.brightness - 5, -50, 50) }),
        },
        {
          id: "eq-s-plus",
          label: "饱和度 +5",
          meta: `${v.saturation >= 0 ? "+" : ""}${v.saturation}`,
          sep: true,
          keepOpen: true,
          action: () => ctx.onPatchVisual({ saturation: clamp(v.saturation + 5, -50, 50) }),
        },
        {
          id: "eq-s-minus",
          label: "饱和度 -5",
          keepOpen: true,
          action: () => ctx.onPatchVisual({ saturation: clamp(v.saturation - 5, -50, 50) }),
        },
        {
          id: "eq-reset",
          label: "均衡器重置",
          sep: true,
          keepOpen: true,
          action: () => {
            ctx.onResetEqualizer();
            ctx.onToast("视频均衡器已重置");
          },
        },
      ],
    };
  }

  if (kind === "shader-transform") {
    const v = ctx.visual;
    const aspects: Array<{ id: AspectOverride; label: string }> = [
      { id: "auto", label: "宽高比：自动（原始比例）" },
      { id: "16:9", label: "宽高比：16:9" },
      { id: "4:3", label: "宽高比：4:3" },
      { id: "2.35:1", label: "宽高比：2.35:1" },
    ];
    return {
      title: "画面比例与变换",
      items: [
        ...aspects.map((a) => ({
          id: `tf-asp-${a.id}`,
          label: a.label,
          active: v.aspect === a.id,
          keepOpen: true,
          action: () => ctx.onPatchVisual({ aspect: a.id }),
        })),
        {
          id: "tf-panscan",
          label: "裁切填充（铺满屏幕）",
          active: v.panscan,
          sep: true,
          keepOpen: true,
          action: () => ctx.onPatchVisual({ panscan: !v.panscan }),
        },
        {
          id: "tf-rot",
          label: "顺时针旋转 90°",
          meta: `${v.rotate}°`,
          keepOpen: true,
          action: () =>
            ctx.onPatchVisual({ rotate: (((v.rotate + 90) % 360) as 0 | 90 | 180 | 270) }),
        },
        {
          id: "tf-hflip",
          label: "水平翻转",
          active: v.hflip,
          keepOpen: true,
          action: () => ctx.onPatchVisual({ hflip: !v.hflip }),
        },
        {
          id: "tf-vflip",
          label: "垂直翻转",
          active: v.vflip,
          keepOpen: true,
          action: () => ctx.onPatchVisual({ vflip: !v.vflip }),
        },
        {
          id: "tf-reset",
          label: "重置画面变换",
          sep: true,
          keepOpen: true,
          action: () => {
            ctx.onResetTransform();
            ctx.onToast("画面变换已重置");
          },
        },
      ],
    };
  }

  // ── 6. 跳过片头片尾菜单（1:1 复刻 smart_skip/menu.lua:426-521）──
  if (kind === "skip") {
    const sk = ctx.skipState;
    const introMarked = sk.introEnd > sk.introStart;
    const outroMarked = sk.outroEnd > sk.outroStart;
    const marksHint =
      introMarked && outroMarked
        ? "片头+片尾已标"
        : introMarked
          ? "仅片头已标"
          : outroMarked
            ? "仅片尾已标"
            : "未标记";
    return {
      title: "跳过片头片尾",
      items: [
        {
          id: "sk-desc",
          label: sk.autoSkip
            ? "识别到片头/片尾后自动跳过（每集一次）"
            : "进入片头/片尾区间时出现按钮，点击跳过",
          disabled: true,
        },
        {
          id: "sk-enabled",
          label: sk.enabled ? "关闭片头片尾跳过" : "开启片头片尾跳过",
          meta: sk.enabled ? "已开启" : "已关闭",
          active: sk.enabled,
          keepOpen: true,
          action: () => ctx.onSkipAction("toggle_enabled"),
        },
        {
          id: "sk-auto",
          label: "识别到直接自动跳过",
          meta: sk.autoSkip ? "已开启" : "已关闭",
          active: sk.autoSkip,
          keepOpen: true,
          action: () => ctx.onSkipAction("toggle_auto"),
        },
        {
          id: "sk-marks",
          label: "标记片头片尾",
          meta: marksHint,
          submenu: "skip-marks",
        },
        {
          id: "sk-timing",
          label: "按钮显示时机",
          meta: `提前 ${sk.leadSec} 秒`,
          submenu: "skip-timing",
        },
        {
          id: "sk-dur-info",
          label: `快速跳过时长：${sk.manualSkipDurSec} 秒`,
          meta: "快捷键 Backspace",
          sep: true,
          disabled: true,
        },
        {
          id: "sk-dur-minus",
          label: "− 10 秒",
          keepOpen: true,
          action: () => ctx.onSkipAction("step_manual_dur", -10),
        },
        {
          id: "sk-dur-plus",
          label: "+ 10 秒",
          keepOpen: true,
          action: () => ctx.onSkipAction("step_manual_dur", 10),
        },
      ],
    };
  }

  if (kind === "skip-marks") {
    const sk = ctx.skipState;
    const introMarked = sk.introEnd > sk.introStart;
    const outroMarked = sk.outroEnd > sk.outroStart;
    const curStr = formatShortTs(ctx.pos);
    const items: MpvMenuItem[] = [
      {
        id: "skm-intro-status",
        label: introMarked
          ? `片头：${formatShortTs(sk.introStart)} ~ ${formatShortTs(sk.introEnd)}（${Math.floor(sk.introEnd - sk.introStart)} 秒）`
          : "片头：未标记",
        active: introMarked,
        disabled: true,
      },
      {
        id: "skm-outro-status",
        label: outroMarked
          ? `片尾：${formatShortTs(sk.outroStart)} ~ ${formatShortTs(sk.outroEnd)}（${Math.floor(sk.outroEnd - sk.outroStart)} 秒）`
          : "片尾：未标记",
        active: outroMarked,
        disabled: true,
      },
    ];
    if (introMarked) {
      items.push({
        id: "skm-test-intro",
        label: "试跳：跳到片头终点",
        meta: "校准打点",
        sep: true,
        keepOpen: true,
        action: () => ctx.onSkipAction("test_intro_end"),
      });
    } else {
      items.push(
        {
          id: "skm-intro-s",
          label: `片头起点 = 当前 ${curStr}`,
          sep: true,
          keepOpen: true,
          action: () => ctx.onSkipAction("mark_intro_start"),
        },
        {
          id: "skm-intro-e",
          label: `片头终点 = 当前 ${curStr}`,
          keepOpen: true,
          action: () => ctx.onSkipAction("mark_intro_end"),
        },
      );
    }
    if (outroMarked) {
      items.push({
        id: "skm-test-outro",
        label: "试跳：跳到片尾起点",
        meta: "校准打点",
        sep: true,
        keepOpen: true,
        action: () => ctx.onSkipAction("test_outro_start"),
      });
    } else {
      items.push(
        {
          id: "skm-outro-s",
          label: `片尾起点 = 当前 ${curStr}`,
          sep: true,
          keepOpen: true,
          action: () => ctx.onSkipAction("mark_outro_start"),
        },
        {
          id: "skm-outro-e",
          label: `片尾终点 = 当前 ${curStr}`,
          keepOpen: true,
          action: () => ctx.onSkipAction("mark_outro_end"),
        },
      );
    }
    if (sk.preSeekPos !== null) {
      items.push({
        id: "skm-back-pos",
        label: `回到原位（${formatShortTs(sk.preSeekPos)}）`,
        keepOpen: true,
        action: () => ctx.onSkipAction("back_pre_seek"),
      });
    }
    items.push({
      id: "skm-clear",
      label: "清除全部标记",
      meta: "恢复自动识别",
      sep: true,
      keepOpen: true,
      action: () => ctx.onSkipAction("clear_marks"),
    });
    return { title: "标记片头片尾", items };
  }

  if (kind === "skip-timing") {
    const sk = ctx.skipState;
    return {
      title: "按钮显示时机",
      items: [
        { id: "skt-lead-info", label: `按钮提前出现：${sk.leadSec} 秒`, disabled: true },
        { id: "skt-lead-m", label: "− 5 秒", keepOpen: true, action: () => ctx.onSkipAction("step_lead", -5) },
        { id: "skt-lead-p", label: "+ 5 秒", keepOpen: true, action: () => ctx.onSkipAction("step_lead", 5) },
        { id: "skt-iw-info", label: `片头显示窗口：${sk.introWindowSec} 秒`, sep: true, disabled: true },
        { id: "skt-iw-m", label: "− 30 秒", keepOpen: true, action: () => ctx.onSkipAction("step_intro_window", -30) },
        { id: "skt-iw-p", label: "+ 30 秒", keepOpen: true, action: () => ctx.onSkipAction("step_intro_window", 30) },
        { id: "skt-ow-info", label: `片尾显示窗口：${sk.outroWindowSec} 秒`, sep: true, disabled: true },
        { id: "skt-ow-m", label: "− 30 秒", keepOpen: true, action: () => ctx.onSkipAction("step_outro_window", -30) },
        { id: "skt-ow-p", label: "+ 30 秒", keepOpen: true, action: () => ctx.onSkipAction("step_outro_window", 30) },
      ],
    };
  }

  // ── 7. 视频详情弹窗（1:1 复刻 modernz.lua:3864-4040，无行数上限，长值折行同列左对齐）──
  if (kind === "detail") {
    const items: MpvMenuItem[] = [];
    const row = (id: string, label: string, value?: string | null) => {
      if (!value) return;
      items.push({ id: `dt-${id}`, label, meta: value, keepOpen: true });
    };
    const meta = ctx.snap?.sourceMeta;
    row("title", "标题", ctx.title);

    // 视频一行：编码 · 分辨率 · 帧率（modernz.lua:3891-3896）
    const vParts: string[] = [];
    if (meta?.videoCodec) vParts.push(meta.videoCodec);
    const sw = meta?.sourceWidth || ctx.videoDisplayW;
    const sh = meta?.sourceHeight || ctx.videoDisplayH;
    if (sw && sh) vParts.push(`${sw}×${sh}`);
    if (meta?.videoFps) vParts.push(`${meta.videoFps.toFixed(2)}fps`);
    row("video", "视频", vParts.join(" · "));

    // 播放通道 / 解码方式（清晰区分无损原画直连与飞牛 HLS 转码）
    const badge = ctx.snap?.badge;
    const modeDesc = !badge
      ? ""
      : badge.state === "native"
        ? "原画直连（零转码）"
        : badge.state === "direct-proxy"
          ? "直连 HLS"
          : `飞牛 HLS 转码${badge.reason ? `（${badge.reason}）` : ""}`;
    row("decode", "通道", modeDesc);

    // 输出尺寸（仅在放大时展示，对齐 modernz.lua:3926-3928 lc-2371）
    if (ctx.videoDisplayW && ctx.videoDisplayH && sw && ctx.videoDisplayW >= sw * 1.01 && ctx.videoDisplayW - sw >= 2) {
      row("output", "输出尺寸", `${ctx.videoDisplayW}×${ctx.videoDisplayH}（${(ctx.videoDisplayW / sw).toFixed(2)}×）`);
    }

    // 色彩（对齐 modernz.lua:3933-3951）
    const cParts: string[] = [];
    const tr = (meta?.colorTransfer || meta?.colorRangeType || "").toLowerCase();
    if (tr.includes("dovi") || tr.includes("dolby")) cParts.push("Dolby Vision");
    else if (tr.includes("pq") || tr.includes("smpte2084") || tr.includes("hdr10")) cParts.push("HDR10");
    else if (tr.includes("hlg") || tr.includes("arib")) cParts.push("HLG");
    else if (meta?.videoCodec) cParts.push("SDR");
    const prim = (meta?.colorPrimaries || "").toLowerCase();
    if (prim.includes("2020")) cParts.push("Rec.2020");
    else if (prim.includes("709")) cParts.push("Rec.709");
    if (meta?.bitDepth) cParts.push(`${meta.bitDepth} bit`);
    row("color", "色彩", cParts.join(" · "));

    // 码率（片源码率 + 当前播放通道码率）
    const bp: string[] = [];
    const activeBr = meta?.activeBitrate || 0;
    const srcBr = meta?.videoBitrate || 0;
    if (badge?.state === "transcode" && activeBr > 0 && srcBr > 0 && Math.abs(activeBr - srcBr) > 100_000) {
      bp.push(`当前 ${formatBitrate(activeBr)} / 片源 ${formatBitrate(srcBr)}`);
    } else if (activeBr > 0 || srcBr > 0) {
      bp.push(formatBitrate(activeBr || srcBr));
    }
    if (meta?.audioBitrate) bp.push(`音频 ${formatBitrate(meta.audioBitrate)}`);
    row("bitrate", "码率", bp.join("  "));

    // 音频（modernz.lua:3961-3967）
    const curAudio = ctx.snap?.audioTracks.find((a) => a.guid === ctx.snap?.currentAudioGuid);
    const ap: string[] = [];
    const ac = codecName(curAudio?.codec || meta?.audioCodec);
    if (ac) ap.push(ac);
    const ach = formatChannels(curAudio?.channels || meta?.audioChannels);
    if (ach) ap.push(ach);
    row("audio", "音频", ap.join(" · "));

    // 字幕（modernz.lua:3968-3970）
    const curSub = ctx.snap?.subtitleTracks.find((s) => s.guid === ctx.activeSubGuid);
    if (ctx.localSubName && ctx.activeSubGuid === "__local__") {
      row("sub", "字幕", `${ctx.localSubName}（本地）`);
    } else if (curSub) {
      row("sub", "字幕", curSub.title || langName(curSub.language) || "外挂字幕");
    }

    // 音量（modernz.lua:3972-3973）
    row("vol", "音量", `${Math.round(ctx.volume * 100)}${ctx.muted ? "%（静音）" : "%"}`);

    // 画面增强（替代着色器行）
    const vdesc = describeVideoPreset(ctx.visual);
    if (vdesc) row("visual", "画面滤镜", vdesc);

    // 处理顺序流（对齐 modernz.lua:4026-4028 lc-2341）
    if (sw && sh && meta?.videoCodec) {
      const pipe = [
        `${sw}×${sh} ${meta.videoCodec}${meta.videoFps ? ` ${meta.videoFps.toFixed(0)}fps` : ""}`,
        badge?.state === "native" ? "浏览器原生直连" : "飞牛 HLS 转码",
        vdesc || null,
      ]
        .filter(Boolean)
        .join(" → ");
      row("pipeline", "处理顺序", pipe);
    }

    // 缓冲（网页端可实测）
    if (ctx.duration > 0) {
      const ahead = Math.max(0, ctx.bufferedEnd - ctx.pos);
      row("buffer", "缓冲", `超前 ${ahead.toFixed(1)} 秒`);
    }

    // 弹幕数据与延迟（modernz.lua:4036-4040）
    const dm = ctx.danmakuCtrl?.state;
    const dmInfo =
      dm && dm.count > 0
        ? `${dm.meta?.source || "已加载"} · ${dm.count} 条`
        : dm?.error || "未加载";
    row("dm-info", "弹幕数据", dmInfo);
    if (dm && Math.abs(dm.offsetSec) > 0.001) {
      row("dm-delay", "弹幕延迟", `${dm.offsetSec > 0 ? "+" : ""}${dm.offsetSec.toFixed(1)} 秒`);
    }

    return { title: "视频详情", items, isDetail: true, unlimitedRows: true };
  }

  // ── 8. 章节菜单（对齐 modernz.lua:4105-4112）──
  if (kind === "chapters") {
    const items: MpvMenuItem[] =
      ctx.chapters.length === 0
        ? [{ id: "ch-none", label: "无章节信息", disabled: true }]
        : ctx.chapters.map((ch, idx) => {
            const nextT = ctx.chapters[idx + 1]?.time ?? Infinity;
            const active = ctx.pos >= ch.time - 0.5 && ctx.pos < nextT;
            return {
              id: `ch-${idx}`,
              label: ch.title || `章节 ${idx + 1}`,
              meta: formatTime(ch.time),
              active,
              action: () => ctx.onSeek(ch.time),
            };
          });
    return { title: "章节", items };
  }

  // ── 9. 播放列表 / 选集菜单（对齐 modernz.lua:4041-4068，支持 60×33.75 封面缩略图 + 切季）──
  if (kind === "playlist") {
    const hasCovers = ctx.episodes.some((e) => !!e.poster);
    const items: MpvMenuItem[] =
      ctx.episodes.length === 0
        ? [{ id: "pl-empty", label: "播放列表为空", disabled: true }]
        : ctx.episodes.map((ep, idx) => {
            const active = ep.guid === ctx.currentEpGuid;
            const epNo = ep.episode_number ? `第 ${padEp(ep.episode_number)} 集` : `${idx + 1}`;
            const label = ep.title ? `${epNo} ${ep.title}` : epNo;
            const cover = ep.poster ? imgUrl(ep.poster) : undefined;
            const meta = hasCovers
              ? active
                ? "正在播放"
                : ep.duration
                  ? formatTime(ep.duration)
                  : undefined
              : String(idx + 1);
            return {
              id: `pl-${ep.guid}`,
              label,
              meta,
              active,
              cover: hasCovers ? cover || "" : undefined,
              action: () => ctx.onSelectEpisode(ep),
            };
          });
    const headerLink =
      ctx.seasons.length > 1
        ? { label: "切换季", submenu: "playlist-seasons" as MpvMenuKind }
        : undefined;
    return {
      title: ctx.seasonTitle || "播放列表",
      headerLink,
      items,
      coversMode: hasCovers,
    };
  }

  if (kind === "playlist-seasons") {
    return {
      title: "选择季",
      items: ctx.seasons.map((s) => ({
        id: `season-${s.guid}`,
        label: s.title,
        active: s.guid === ctx.activeSeasonGuid,
        action: () => ctx.onSelectSeason(s.guid),
      })),
    };
  }

  // ── 10. 右键上下文菜单（对齐 modernz.lua:4401-4476）──
  if (kind === "context") {
    const items: MpvMenuItem[] = [];
    let group = false;
    const add = (item: MpvMenuItem) => {
      item.sep = group && items.length > 0;
      group = false;
      items.push(item);
    };

    const paused = !ctx.playing && !ctx.eofReached;
    add({
      id: "ctx-play",
      icon: ctx.eofReached ? "replay" : paused ? "play" : "pause",
      label: ctx.eofReached ? "重新播放" : paused ? "播放" : "暂停",
      action: () => (ctx.eofReached ? ctx.onReplay() : ctx.onTogglePlay()),
    });

    group = true;
    const audioTracks = ctx.snap?.audioTracks ?? [];
    if (audioTracks.length > 0) {
      const curA = audioTracks.find((a) => a.guid === ctx.snap?.currentAudioGuid);
      add({
        id: "ctx-audio",
        icon: "audio",
        label: "音频",
        meta: curA?.title || langName(curA?.language) || "默认",
        submenu: "audio",
      });
    }
    add({
      id: "ctx-sub",
      icon: "subtitle",
      label: "字幕",
      meta: ctx.activeSubGuid ? "已开启" : "关闭",
      submenu: "sub",
    });
    add({
      id: "ctx-speed",
      icon: "speed",
      label: "播放速度",
      meta: speedLabel(ctx.rate),
      submenu: "speed-slider",
    });
    if ((ctx.snap?.tiers.length ?? 0) > 0) {
      add({
        id: "ctx-quality",
        icon: "quality",
        label: "清晰度",
        meta: ctx.snap?.currentTierLabel || (ctx.snap?.currentHeight ? `${ctx.snap.currentHeight}p` : "原画"),
        submenu: "quality",
      });
    }
    if (ctx.chapters.length > 0) {
      add({
        id: "ctx-chapters",
        icon: "chapters",
        label: "章节",
        meta: `${ctx.chapters.length}`,
        submenu: "chapters",
      });
    }
    if (ctx.episodes.length > 0) {
      const curIdx = ctx.episodes.findIndex((e) => e.guid === ctx.currentEpGuid);
      add({
        id: "ctx-playlist",
        icon: "playlist",
        label: "播放列表",
        meta: curIdx >= 0 ? `${curIdx + 1} / ${ctx.episodes.length}` : undefined,
        submenu: "playlist",
      });
    }

    group = true;
    add({
      id: "ctx-danmaku",
      icon: "danmaku",
      label: "弹幕",
      meta: ctx.danmakuOn ? "开" : "关",
      submenu: "danmaku",
    });
    add({
      id: "ctx-shader",
      icon: "palette",
      label: "着色器 / 画面",
      meta: describeVideoPreset(ctx.visual) || "默认",
      submenu: "shader",
    });
    add({
      id: "ctx-skip",
      icon: "skip",
      label: "跳过片头片尾",
      submenu: "skip",
    });
    add({
      id: "ctx-detail",
      icon: "detail",
      label: "视频详情",
      submenu: "detail",
    });

    group = true;
    add({
      id: "ctx-loop",
      icon: "loop_on",
      label: "循环播放",
      active: ctx.fileLoop,
      action: () => ctx.onToggleFileLoop(),
    });
    if (ctx.pipSupported) {
      add({
        id: "ctx-pip",
        icon: "pip",
        label: "画中画",
        action: () => ctx.onTogglePip(),
      });
    }
    add({
      id: "ctx-fullscreen",
      icon: ctx.fullscreen ? "fullscreen_exit" : "fullscreen",
      label: "全屏",
      active: ctx.fullscreen,
      action: () => ctx.onToggleFullscreen(),
    });

    group = true;
    add({
      id: "ctx-screenshot",
      icon: "screenshot",
      label: "截图",
      action: () => ctx.onScreenshot(),
    });

    group = true;
    add({
      id: "ctx-exit",
      icon: "close",
      label: "退出播放",
      action: () => ctx.onExit(),
    });

    return { items, iconsMode: true, isContext: true, unlimitedRows: true };
  }

  return { items: [] };
}

export { DEFAULT_VIDEO_VISUAL };
