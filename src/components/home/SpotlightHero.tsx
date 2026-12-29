/**
 * AniBox 首页「放映厅（Spotlight）」首屏主舞台 —— 无框柔糊浅底 + 物理弹簧非线性轮播。
 *
 * 视觉与动效体系：
 *   1. 银幕背景层：二阶欠阻尼物理弹簧（linear() Spring）视差推镜，新银幕整幅带方向弹性推入
 *      并轻微过冲回弹停稳，旧银幕同步反向视差退缩压暗；双槽独立 gen 键控确保快速连切零闪烁，
 *      外层滑轨与内层 Ken Burns 呼吸完全解耦；
 *   2. 无框柔糊浅底主舞台：去掉硬边框与圆角卡片壳，采用与 mpv 透明悬浮上下控件（clear 皮肤）
 *      同款的大半径高斯柔糊无边浅底衬托：
 *      - 全屏沉浸态：上方通栏独立承载大气透明 Logo / 渐变大标题，下方为 2:3 悬浮海报立卡
 *        + 右侧无框元信息、4~5 行舒展剧集简介与双行药丸播放键；
 *      - 下滚展开「继续观看」态：隐藏剧集简介，整体收拢为与封面顶底对齐的紧凑左右两栏——
 *        左为 2:3 封面立卡，右自上而下依次为 Logo、紧邻剧集数据与左右各占一半的双操作按钮；
 *   3. 物理弹簧前景交接：旧前景顺切换方向干脆抽离（幽灵快照层 760ms 自动回收），
 *      上方/右侧标题 Logo、左侧海报立卡与右侧信息以透明度独立快显 + 欠阻尼弹簧位移/缩放错峰弹入落位；
 *   4. 右侧极简竖排进度点（SpotlightDock）+ 单源轮播时钟（spotlightTimer），进度走满精准切换。
 */

import { useCallback, useEffect, useLayoutEffect, useRef, useState, type CSSProperties } from "react";
import { ArrowUpRight } from "@/components/icons";
import { PlayGlyph } from "../common/PlayGlyph";
import { HeroRippleBackdrop, prefetchRippleImage } from "./HeroRippleBackdrop";
import { SpotlightDock } from "./SpotlightDock";
import { SpotlightMetaBar } from "./SpotlightMetaBar";
import { sampleChromeTone } from "../../lib/chrome";
import {
  heroMetaSegments,
  resolveHeroMeta,
  type HeroMeta,
  type HeroMetaSegment,
} from "../../lib/heroMeta";
import {
  buildHeroPlayTarget,
  formatHeroPlayButton,
  type HeroResumeInfo,
} from "../../lib/heroResume";
import { imgUrl, NAS_HERO_IMG_WIDTH } from "../../lib/images";
import { getBlurredHeroUrl, peekBlurredHeroUrl } from "../../lib/heroBlurCache";
import { prefersReducedMotion } from "../../lib/motion";
import {
  computeSpotlightDockGeometry,
  DEFAULT_DOCK_VARS,
  dockVarsToCss,
  type LayoutBox,
  type SpotlightDockVars,
} from "../../lib/spotlightDockGeometry";
import {
  createCycleClock,
  pauseCycleClock,
  resolveSlideDir,
  startCycleClock,
  syncCycleClock,
} from "../../lib/spotlightTimer";
import type { ChromeTone, MediaItem, PlayTarget } from "../../types";

/** 自动轮播单张停留时长（ms），与 CSS --sphot-cycle 严格同源 */
const AUTO_MS = 7000;
/** 水波纹幕布转场时长（ms） */
const BG_SPRING_MS = 960;
/** 旧前景幽灵退场回收时长（ms，覆盖水波扫过左侧竖屏封面 480ms 延迟 + 220ms 退场） */
const EXIT_GHOST_MS = 760;

const prefetchedDomImgs = new Set<string>();
function prefetchDomImage(url: string) {
  if (!url || typeof Image === "undefined" || prefetchedDomImgs.has(url)) return;
  if (prefetchedDomImgs.size >= 48) {
    const oldest = prefetchedDomImgs.values().next().value;
    if (oldest) prefetchedDomImgs.delete(oldest);
  }
  prefetchedDomImgs.add(url);
  const img = new Image();
  img.decoding = "async";
  img.src = url;
}

type StageSnapshot = {
  key: number;
  dir: 1 | -1;
  item: MediaItem;
  meta: HeroMeta;
  segments: HeroMetaSegment[];
  logoSrc: string;
  posterSrc: string;
  playTitle: string;
  playSub: string;
  playProgressPct: number;
  lockedHeight?: number;
  lockedWidth?: number;
  dockVars?: SpotlightDockVars;
};

/** 沿 offsetParent 链逐级累加至指定 ancestor，免疫任意中间节点 position: relative 与所有 CSS transform。 */
function readBoxRelativeTo(el: HTMLElement | null, ancestor: HTMLElement): LayoutBox | null {
  if (!el) return null;
  let left = 0;
  let top = 0;
  let cur: HTMLElement | null = el;
  while (cur && cur !== ancestor) {
    left += cur.offsetLeft;
    top += cur.offsetTop;
    cur = cur.offsetParent as HTMLElement | null;
  }
  if (cur !== ancestor) return null;
  return {
    left,
    top,
    width: el.offsetWidth,
    height: el.offsetHeight,
  };
}

function buildSnapshot(
  key: number,
  dir: 1 | -1,
  item: MediaItem,
  logos: Record<string, string>,
  posters?: Record<string, string>,
  metaMap?: Record<string, HeroMeta>,
  resumeMap?: Record<string, HeroResumeInfo>,
  visualReady = true,
): StageSnapshot {
  const resolvedMeta = resolveHeroMeta(item, metaMap?.[item.guid]);
  const segments = heroMetaSegments(resolvedMeta);
  const logoSrc = logos[item.guid] ? imgUrl(logos[item.guid]) : "";
  // 海报立卡优先使用用户偏好海报 / TMDB 首张海报；全新未缓存条目在等待首帧就绪窗口内
  // 不先塞飞牛旧海报以免闪烁，就绪后若仍无 TMDB 海报再回落飞牛海报。
  const rawPoster = posters?.[item.guid] || (visualReady ? item.poster || "" : "");
  const posterSrc = rawPoster ? imgUrl(rawPoster) : "";
  const playBtn = formatHeroPlayButton(item, resolvedMeta, resumeMap?.[item.guid]);
  return {
    key,
    dir,
    item,
    meta: resolvedMeta,
    segments,
    logoSrc,
    posterSrc,
    playTitle: playBtn.title,
    playSub: playBtn.sub,
    playProgressPct: playBtn.progressPct,
  };
}

export function SpotlightHero({
  items,
  bds,
  posters,
  logos,
  meta,
  resumeMap,
  playingGuid,
  visualReady = true,
  active = true,
  hasContinue = false,
  immersive = false,
  onPlay,
  onPlayHero,
  onActiveItem,
  onDetail,
  onTone,
  onActiveSrc,
}: {
  items: MediaItem[];
  bds: Record<string, string>;
  /** 竖版海报映射（用户偏好海报 → TMDB 首张海报 → 条目原海报兜底） */
  posters?: Record<string, string>;
  logos: Record<string, string>;
  /** 标签行的 TMDB 补充数据（题材 / 状态 / 集数 / 评分） */
  meta?: Record<string, HeroMeta>;
  /** 续播解析表（guid → 上次播放记录 / 下一集 / 首集） */
  resumeMap?: Record<string, HeroResumeInfo>;
  /** 正在解析并起播的轮播条目 guid（防连点） */
  playingGuid?: string | null;
  /** 首屏视觉资源（本地缓存 / TMDB / 偏好图）是否已就绪；未就绪前不拿竖版兜底图填满横屏背景 */
  visualReady?: boolean;
  /** 当前是否正处于首页视图：切进详情页/其它页时暂停自动轮播，返回后原位继续 */
  active?: boolean;
  /** 首屏底部是否存在「继续观看」区块：无时主舞台自然下沉至黄金底缘 */
  hasContinue?: boolean;
  /** 顶部滚轮上滚触发的全屏沉浸模式：隐藏底部继续观看，主舞台自然下沉至全屏底缘 */
  immersive?: boolean;
  onPlay: (t: PlayTarget) => void;
  /** 统一续播起播入口（优先使用上次播放记录，未看过剧集自动落到第 1 集而非最新集） */
  onPlayHero?: (item: MediaItem) => void;
  /** 当前展示条目变化回调（供父级按需预解析不在 continueList 中的剧集进度） */
  onActiveItem?: (item: MediaItem | null) => void;
  onDetail: (item: MediaItem) => void;
  /** 顶栏自适应反色采样回调 */
  onTone?: (t: ChromeTone) => void;
  /** 动态海报环境光主图上报 */
  onActiveSrc?: (src: string | null) => void;
}) {
  const n = items.length;
  const [idx, setIdx] = useState(0);
  const [copyKey, setCopyKey] = useState(0);
  // 区分「首次加载安静渐显」与「真正切页水波纹幕布揭开」，列表刷新重置后绝不误播转场
  const [hasSwapped, setHasSwapped] = useState(false);
  const [slideDir, setSlideDir] = useState<1 | -1>(1);
  // 切换瞬间保留一份旧前景快照，顺切换方向利落抽离与新前景弹簧入场形成无缝交接
  const [exiting, setExiting] = useState<StageSnapshot | null>(null);
  const exitTimerRef = useRef<number | null>(null);
  const lastSwapAtRef = useRef<number>(0);
  const infoShellRef = useRef<HTMLDivElement | null>(null);
  const curCardRef = useRef<HTMLElement | null>(null);
  const dockVarsRef = useRef<SpotlightDockVars>(DEFAULT_DOCK_VARS);
  const [infoHover, setInfoHover] = useState(false);
  const [dockHover, setDockHover] = useState(false);
  const [docHidden, setDocHidden] = useState(
    () => typeof document !== "undefined" && document.hidden,
  );

  const reduced = prefersReducedMotion();

  // 窗口隐藏时与悬停一并暂停，避免后台 CSS 动画被节流而 JS 定时器先行触发导致进度条失步
  useEffect(() => {
    if (typeof document === "undefined") return;
    const onVis = () => setDocHidden(document.hidden);
    document.addEventListener("visibilitychange", onVis);
    return () => document.removeEventListener("visibilitychange", onVis);
  }, []);

  useEffect(
    () => () => {
      if (exitTimerRef.current != null) window.clearTimeout(exitTimerRef.current);
    },
    [],
  );

  // 沿 offsetParent 链精确测量当前卡片基准布局盒（完全免疫 position: relative 嵌套与 CSS transform），
  // 将精确连续滑移与缩放目标写入自定义属性，实现全屏态 ⇄ 展开态 120fps 纯 GPU 零跳变衔接。
  const syncDockGeometry = useCallback(() => {
    const card = curCardRef.current;
    if (!card) return;
    const titleSlot = card.querySelector<HTMLElement>(".sphot-title-slot");
    const posterSlot = card.querySelector<HTMLElement>(".sphot-poster-slot");
    const infoEl = card.querySelector<HTMLElement>(".sphot-info");
    const metaSlot = card.querySelector<HTMLElement>(".sphot-meta-slot");
    const actionsSlot = card.querySelector<HTMLElement>(".sphot-actions-slot");
    const titleBox = readBoxRelativeTo(titleSlot, card);
    const infoBox = readBoxRelativeTo(infoEl, card);
    if (!titleBox || !infoBox || titleBox.height <= 0) return;

    const posterBox = readBoxRelativeTo(posterSlot, card);
    const hasVisiblePoster = Boolean(posterBox && posterBox.width > 0 && posterBox.height > 0);
    const isTextTitle = Boolean(card.querySelector(".sphot-title"));

    const vars = computeSpotlightDockGeometry({
      hasPoster: hasVisiblePoster,
      titleBox,
      posterBox,
      infoBox,
      metaBox: readBoxRelativeTo(metaSlot, card),
      actionsBox: readBoxRelativeTo(actionsSlot, card),
      isTextTitle,
    });
    dockVarsRef.current = vars;

    const cssVars = dockVarsToCss(vars);
    for (const [k, v] of Object.entries(cssVars)) {
      card.style.setProperty(k, v);
    }
    if (infoShellRef.current) {
      infoShellRef.current.style.setProperty("--sphot-scrim-shrink", String(vars.scrimShrink));
    }
  }, []);

  const paused = infoHover || dockHover || docHidden || !active;

  // 单源轮播时钟状态（按 copyKey 隔离周期，彻底杜绝旧 cleanup 误扣新页时长）
  const clockRef = useRef(createCycleClock(0, AUTO_MS));

  const activeItem = items[idx] ?? items[0];

  const backdropOf = useCallback(
    (it?: MediaItem) => {
      if (!it) return "";
      const bd = bds[it.guid];
      if (bd) return imgUrl(bd, NAS_HERO_IMG_WIDTH);
      // 尚未完成首屏视觉解析前不把竖版 poster 拉伸充当横屏背景，避免加载瞬间多次切图
      if (!visualReady) return "";
      return it.poster ? imgUrl(it.poster, NAS_HERO_IMG_WIDTH) : "";
    },
    [bds, visualReady],
  );

  const goTo = useCallback(
    (next: number, explicitDir?: 1 | -1) => {
      if (n < 2) return;
      const target = ((next % n) + n) % n;
      if (target === idx) return;

      const dir = explicitDir ?? resolveSlideDir(idx, target, n);
      setSlideDir(dir);
      setHasSwapped(true);

      // 非减弱动效模式下，生成旧前景幽灵层顺向抽离，并锁定切走瞬间的实测宽高（贴底锚定，0px 上下跳动）；
      // 若连续快切时上一张新片尚未显影（< 360ms），保留正在退场的可见快照避免把隐形新片闪出来。
      const now = typeof performance !== "undefined" ? performance.now() : Date.now();
      if (!reduced && items[idx]) {
        const keepCurrentGhost = exitTimerRef.current != null && now - lastSwapAtRef.current < 360;
        if (!keepCurrentGhost) {
          const ghost = buildSnapshot(copyKey, dir, items[idx], logos, posters, meta, resumeMap, visualReady);
          const curEl = curCardRef.current;
          if (curEl) {
            if (curEl.offsetHeight > 0) ghost.lockedHeight = curEl.offsetHeight;
            if (curEl.offsetWidth > 0) ghost.lockedWidth = curEl.offsetWidth;
          }
          ghost.dockVars = { ...dockVarsRef.current };
          setExiting(ghost);
        }
        if (exitTimerRef.current != null) window.clearTimeout(exitTimerRef.current);
        exitTimerRef.current = window.setTimeout(() => {
          setExiting(null);
          exitTimerRef.current = null;
        }, EXIT_GHOST_MS);
      } else {
        setExiting(null);
      }
      lastSwapAtRef.current = now;

      setIdx(target);
      setCopyKey((k) => k + 1);
    },
    [idx, n, items, logos, posters, meta, resumeMap, visualReady, copyKey, reduced],
  );

  const step = useCallback((delta: -1 | 1) => goTo(idx + delta, delta), [goTo, idx]);

  // 用 ref 持有最新步进函数，避免 bds/items 异步刷新引起自动轮播 effect 反复卸载重跑
  const advanceRef = useRef<() => void>(() => {});
  advanceRef.current = () => goTo(idx + 1, 1);

  const activeGuidRef = useRef<string>("");
  activeGuidRef.current = activeItem?.guid ?? "";

  // 条目列表身份签名变化时：若当前展示的影片仍在新列表中，仅更新下标原位保持稳定（不销毁重建前景导致闪隐）；
  // 仅当当前影片消失或列表彻底切换（如换账号）时才安全复位到第一张。
  const itemsSig = items.map((it) => it.guid).join(",");
  useEffect(() => {
    const curGuid = activeGuidRef.current;
    if (curGuid) {
      const keepIdx = items.findIndex((it) => it.guid === curGuid);
      if (keepIdx >= 0) {
        if (keepIdx !== idx) setIdx(keepIdx);
        return;
      }
    }
    setExiting(null);
    setHasSwapped(false);
    setSlideDir(1);
    setIdx(0);
    setCopyKey((k) => k + 1);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [itemsSig]);

  const activeSrc = activeItem ? backdropOf(activeItem) : "";

  // 底层同源柔糊氛围图双槽缓冲（参照 izuko-tv TvBackdropBlur + TvWallPadHero）：
  // 1) 优先使用 160×90 预模糊小图 dataURL（0% 实时 CSS blur 开销，根治 WebView2 离屏模糊频闪）；
  // 2) 用 ref 持有上一张 URL 与清理定时器，绝不把 front 放进依赖数组导致清理定时器被误杀残留双层 DOM。
  type BlurSlotState = { url: string; preblurred: boolean };
  const [blurFront, setBlurFront] = useState<BlurSlotState>(() => {
    if (!activeSrc) return { url: "", preblurred: false };
    const cached = peekBlurredHeroUrl(activeSrc);
    return cached ? { url: cached, preblurred: true } : { url: activeSrc, preblurred: false };
  });
  const [blurBack, setBlurBack] = useState<BlurSlotState | null>(null);
  const [blurGen, setBlurGen] = useState(0);
  const blurFrontRef = useRef<BlurSlotState>(blurFront);
  blurFrontRef.current = blurFront;
  const blurRawSrcRef = useRef<string>(activeSrc);
  const blurClearTimerRef = useRef<number | null>(null);

  useEffect(() => {
    if (blurClearTimerRef.current != null) {
      window.clearTimeout(blurClearTimerRef.current);
      blurClearTimerRef.current = null;
    }
    if (!activeSrc) {
      blurRawSrcRef.current = "";
      setBlurFront({ url: "", preblurred: false });
      setBlurBack(null);
      return;
    }
    let alive = true;
    const commit = (next: BlurSlotState) => {
      if (!alive) return;
      const prev = blurFrontRef.current;
      if (prev.url === next.url && prev.preblurred === next.preblurred) {
        blurRawSrcRef.current = activeSrc;
        return;
      }
      // 仅真正切换影片时做 600ms 双槽交叉淡入；同图异步完成预模糊小图升级时静默原地替换，零多余动画
      const isMovieSwap = Boolean(blurRawSrcRef.current && blurRawSrcRef.current !== activeSrc);
      const shouldFade = isMovieSwap && Boolean(prev.url && prev.url !== next.url);
      blurRawSrcRef.current = activeSrc;
      if (shouldFade) {
        setBlurBack(prev);
        setBlurGen((g) => g + 1);
      } else {
        setBlurBack(null);
      }
      blurFrontRef.current = next;
      setBlurFront(next);
      if (shouldFade) {
        if (blurClearTimerRef.current != null) window.clearTimeout(blurClearTimerRef.current);
        blurClearTimerRef.current = window.setTimeout(() => {
          setBlurBack(null);
          blurClearTimerRef.current = null;
        }, 640);
      }
    };

    const hit = peekBlurredHeroUrl(activeSrc);
    if (hit !== undefined) {
      commit(hit ? { url: hit, preblurred: true } : { url: activeSrc, preblurred: false });
      return () => {
        alive = false;
      };
    }

    // 未命中缓存时先异步生成 160×90 预模糊小图（约 15~30ms），生成完直接一次切换，避免同图先糊后换闪一次
    void getBlurredHeroUrl(activeSrc).then((blurred) => {
      commit(blurred ? { url: blurred, preblurred: true } : { url: activeSrc, preblurred: false });
    });
    return () => {
      alive = false;
    };
  }, [activeSrc]);

  useEffect(
    () => () => {
      if (blurClearTimerRef.current != null) {
        window.clearTimeout(blurClearTimerRef.current);
        blurClearTimerRef.current = null;
      }
    },
    [],
  );

  // 自动轮播：只依赖 (n, copyKey, paused)，完全与 CSS 进度条动画严丝合缝
  useEffect(() => {
    if (n < 2) return;
    clockRef.current = syncCycleClock(clockRef.current, copyKey, AUTO_MS);
    if (paused) return;

    const now = typeof performance !== "undefined" ? performance.now() : Date.now();
    const { next, waitMs } = startCycleClock(clockRef.current, now);
    clockRef.current = next;
    const myKey = copyKey;

    const timer = window.setTimeout(() => {
      if (clockRef.current.cycleKey === myKey) {
        advanceRef.current();
      }
    }, waitMs);

    return () => {
      window.clearTimeout(timer);
      const endNow = typeof performance !== "undefined" ? performance.now() : Date.now();
      clockRef.current = pauseCycleClock(clockRef.current, myKey, endNow);
    };
  }, [n, copyKey, paused]);

  // 上报环境光主图、当前条目（供按需续播解析）与顶栏亮度反色采样
  useEffect(() => {
    onActiveSrc?.(activeSrc || null);
  }, [activeSrc, onActiveSrc]);

  // 后台预热当前页前后相邻剧照、透明 Logo 与竖版海报，确保水波纹切页与前景入场 0ms 命中且不因解码撑高跳动
  useEffect(() => {
    if (n < 2) return;
    const neighbors = [items[(idx + 1) % n], items[(idx - 1 + n) % n]];
    for (const it of neighbors) {
      if (!it) continue;
      const bdUrl = backdropOf(it);
      if (bdUrl) {
        prefetchRippleImage(bdUrl);
        void getBlurredHeroUrl(bdUrl);
      }
      if (logos[it.guid]) prefetchDomImage(imgUrl(logos[it.guid]));
      const rawPoster = posters?.[it.guid] || (visualReady ? it.poster || "" : "");
      if (rawPoster) prefetchDomImage(imgUrl(rawPoster));
    }
  }, [idx, n, items, backdropOf, logos, posters, visualReady]);

  useEffect(() => {
    onActiveItem?.(activeItem ?? null);
  }, [activeItem, onActiveItem]);

  useEffect(() => {
    if (!onTone) return;
    if (!activeSrc) {
      onTone("auto");
      return;
    }
    let alive = true;
    sampleChromeTone(activeSrc).then((tone) => {
      if (alive) onTone(tone ?? "fallback");
    });
    return () => {
      alive = false;
    };
  }, [activeSrc, onTone]);

  // 首帧绘制前及窗口/Logo/海报尺寸变化时重算连续过渡目标，零 React 重渲染、零闪跳
  const activeGuid = activeItem?.guid ?? "";
  const activeLogoKey = activeGuid ? logos[activeGuid] ?? "" : "";
  const activePosterKey = activeGuid ? posters?.[activeGuid] ?? activeItem?.poster ?? "" : "";
  useLayoutEffect(() => {
    if (n === 0 || !activeGuid) return;
    syncDockGeometry();
    const card = curCardRef.current;
    if (!card || typeof ResizeObserver === "undefined") return;
    const ro = new ResizeObserver(() => syncDockGeometry());
    ro.observe(card);
    const titleSlot = card.querySelector<HTMLElement>(".sphot-title-slot");
    const posterSlot = card.querySelector<HTMLElement>(".sphot-poster-slot");
    const infoEl = card.querySelector<HTMLElement>(".sphot-info");
    if (titleSlot) ro.observe(titleSlot);
    if (posterSlot) ro.observe(posterSlot);
    if (infoEl) ro.observe(infoEl);
    window.addEventListener("resize", syncDockGeometry);
    return () => {
      ro.disconnect();
      window.removeEventListener("resize", syncDockGeometry);
    };
  }, [n, activeGuid, copyKey, activeLogoKey, activePosterKey, hasContinue, syncDockGeometry]);

  if (n === 0 || !activeItem) return null;

  const currentSnap = buildSnapshot(
    copyKey,
    slideDir,
    activeItem,
    logos,
    posters,
    meta,
    resumeMap,
    visualReady,
  );
  const heroVars = {
    "--sphot-bg-fade": `${BG_SPRING_MS}ms`,
    "--sphot-cycle": `${AUTO_MS}ms`,
    "--sphot-dir": slideDir,
  } as CSSProperties;

  const renderStageBody = (snap: StageSnapshot, isGhost: boolean) => (
    <article
      ref={isGhost ? undefined : curCardRef}
      key={`${isGhost ? "ghost" : "cur"}-${snap.key}`}
      className={`sphot-stage-card${snap.posterSrc ? " has-poster" : ""}${
        isGhost ? " is-exiting" : hasSwapped ? " is-entering" : " is-initial"
      }`}
      style={
        {
          "--sphot-dir": snap.dir,
          ...(isGhost && snap.dockVars ? dockVarsToCss(snap.dockVars) : null),
          ...(isGhost && snap.lockedHeight ? { height: `${snap.lockedHeight}px` } : null),
          ...(isGhost && snap.lockedWidth ? { width: `${snap.lockedWidth}px` } : null),
        } as CSSProperties
      }
      aria-hidden={isGhost || undefined}
    >
      <div className="sphot-title-slot">
        <button
          type="button"
          className={`sphot-title-btn${snap.logoSrc ? " has-logo" : ""}`}
          title={isGhost ? undefined : "查看详情"}
          aria-label={isGhost ? undefined : `查看「${snap.item.title}」详情`}
          tabIndex={isGhost ? -1 : 0}
          onClick={isGhost ? undefined : () => onDetail(snap.item)}
        >
          {snap.logoSrc ? (
            <img
              className="sphot-logo"
              src={snap.logoSrc}
              alt={isGhost ? "" : snap.item.title}
              draggable={false}
              onLoad={isGhost ? undefined : syncDockGeometry}
            />
          ) : (
            <h1 className="sphot-title">{snap.item.title}</h1>
          )}
        </button>
      </div>

      {snap.posterSrc && (
        <div className="sphot-poster-slot">
          <button
            type="button"
            className="sphot-poster-card"
            title={isGhost ? undefined : "查看详情"}
            aria-label={isGhost ? undefined : `打开「${snap.item.title}」详情`}
            tabIndex={isGhost ? -1 : 0}
            onClick={isGhost ? undefined : () => onDetail(snap.item)}
          >
            <img src={snap.posterSrc} alt={isGhost ? "" : snap.item.title} draggable={false} />
          </button>
        </div>
      )}

      <div className="sphot-info">
        <div className="sphot-meta-slot">
          <SpotlightMetaBar meta={snap.meta} segments={snap.segments} />
        </div>

        {snap.item.overview ? (
          <div className="sphot-overview-slot">
            <p className="sphot-overview">{snap.item.overview}</p>
          </div>
        ) : null}

        <div className="sphot-actions-slot">
          <div className="sphot-actions">
            <button
              type="button"
              className="sphot-play-pill"
              disabled={!isGhost && playingGuid === snap.item.guid}
              aria-label={snap.playTitle}
              tabIndex={isGhost ? -1 : 0}
              onClick={
                isGhost
                  ? undefined
                  : () => {
                      if (onPlayHero) {
                        onPlayHero(snap.item);
                      } else {
                        onPlay(buildHeroPlayTarget(snap.item, resumeMap?.[snap.item.guid]));
                      }
                    }
              }
            >
              <span className="sphot-play-circle" aria-hidden="true">
                <PlayGlyph size={16} />
              </span>
              <span className="sphot-play-stack">
                <span className="sphot-play-title">
                  {!isGhost && playingGuid === snap.item.guid ? "打开中…" : snap.playTitle}
                </span>
                {snap.playSub && <span className="sphot-play-sub">{snap.playSub}</span>}
              </span>
              {snap.playProgressPct > 0 && (
                <span className="sphot-play-progress" aria-hidden="true">
                  <i style={{ width: `${snap.playProgressPct}%` }} />
                </span>
              )}
            </button>

            <button
              type="button"
              className="sphot-detail-pill"
              tabIndex={isGhost ? -1 : 0}
              onClick={isGhost ? undefined : () => onDetail(snap.item)}
            >
              <span>详情</span>
              <ArrowUpRight size={16} strokeWidth={2.2} aria-hidden="true" />
            </button>
          </div>
        </div>
      </div>
    </article>
  );

  return (
    <div
      className={`sphot-hero${hasContinue ? " has-continue" : ""}${
        immersive ? " is-immersive" : ""
      }${reduced ? " no-motion" : ""}${!active || docHidden ? " is-inactive" : ""}`}
      data-dir={slideDir}
      style={heroVars}
    >
      {/* 0. 底层同源柔糊氛围底板（160×90 预模糊小图 GPU 双线性拉伸，0% 实时 blur 开销；
          上层清晰图经左/下双轴 Smoothstep 透明羽化后直接融进这层同源模糊底，全屏态隐身零蒙灰） */}
      <div className="sphot-blur-backdrop" aria-hidden="true">
        {blurBack?.url && (
          <div
            className={`sphot-blur-backdrop-img is-back${blurBack.preblurred ? "" : " is-css-blur"}`}
            style={{ backgroundImage: `url("${blurBack.url}")` }}
          />
        )}
        {blurFront.url && (
          <div
            key={blurGen}
            className={`sphot-blur-backdrop-img${blurBack?.url ? " is-entering" : ""}${
              blurFront.preblurred ? "" : " is-css-blur"
            }`}
            style={{ backgroundImage: `url("${blurFront.url}")` }}
          />
        )}
        <div className="sphot-blur-backdrop-tint" />
      </div>

      {/* 1. 顶层高清剧照容器：全屏态 100% 保留 WebGL 水波纹转场；
          下滚羽化停泊态自动切为纯 CSS 双槽 600ms 柔滑淡入，杜绝 WebGL 与 mask-composite 离屏合成冲突频闪 */}
      <div className="sphot-backdrop-shell" aria-hidden="true">
        <HeroRippleBackdrop
          activeSrc={activeSrc}
          direction={slideDir}
          hasSwapped={hasSwapped}
          transitionKey={copyKey}
          reduced={reduced}
          simpleFade={!immersive}
          durationMs={BG_SPRING_MS}
        />
      </div>

      {/* 2. mpv clear 同款柔糊渐隐暗角 + 动态环境光晕染 */}
      <div className="sphot-scrim-top" aria-hidden="true" />
      <div className="sphot-scrim-cinema" aria-hidden="true" />
      <div className="sphot-ambient-glow" aria-hidden="true" />

      {/* 3. 无框柔糊浅底主舞台：底层柔糊浅托纹丝不动，前景新旧作品物理弹簧错峰弹入交接 */}
      <div className="sphot-deck">
        <div
          ref={infoShellRef}
          className="sphot-info-shell"
          onMouseEnter={() => setInfoHover(true)}
          onMouseLeave={() => setInfoHover(false)}
        >
          <div className="sphot-stage-stack">
            {exiting && renderStageBody(exiting, true)}
            {renderStageBody(currentSnap, false)}
          </div>
        </div>
      </div>

      {/* 4. 右侧极简竖排进度点 + 悬停暗透磨砂玻璃片单浮板 */}
      <SpotlightDock
        items={items}
        activeIdx={idx}
        paused={paused}
        cycleKey={copyKey}
        backdropOf={backdropOf}
        onSelect={(targetIdx) => goTo(targetIdx)}
        onStep={step}
        onPauseChange={setDockHover}
      />
    </div>
  );
}
