/* [lc-1535] 从 App.tsx 拆出（纯搬移，逻辑与注释未改动）。 */
import { memo, useCallback, useEffect, useMemo, useRef, useState, type ChangeEvent } from "react";
import { invoke } from "@tauri-apps/api/core";
import { Clapperboard as IcoClapL, ImagePlus as IcoImagePlusL, RotateCcw as IcoRotateL, Settings as IcoGearL, X as IcoXL } from "@/components/icons";
import { PosterCard } from "../common/PosterCard";
import type { DeleteMediaTarget } from "../common/DeleteMediaModal";
import { ScrollRow } from "../common/ScrollRow";
import { CarouselView } from "./CarouselView";
import { ContinueCard } from "./ContinueCard";
import { SpotlightHero } from "./SpotlightHero";
import { useHeroImmersiveWheel } from "./useHeroImmersiveWheel";
import { pick } from "../../lib/format";
import type { HeroMeta } from "../../lib/heroMeta";
import {
  buildContinueResumeMap,
  buildHeroPlayTarget,
  isSeriesMediaItem,
  resolveHeroSeriesResume,
  type HeroResumeInfo,
} from "../../lib/heroResume";
import { imgUrl, pickLargestImg } from "../../lib/images";
import { loadCustomCovers, resetLibraryCover, resolveDefaultCover, uploadLibraryCover } from "../../lib/libCovers";
import { ChromeTone, Lib, MediaItem, PlayItem, PlayTarget } from "../../types";

export const HomeView = memo(function HomeView({
  libs,
  hiddenLibs,
  onToggleHiddenLib,
  continueList,
  carousel,
  carouselBds,
  carouselPosters,
  carouselLogos,
  carouselMeta,
  carouselVisualReady = true,
  homeActive = true,
  carouselLogoOn,
  carouselStyle,
  launchPage,
  libRows,
  onOpenLib,
  onOpenFolder,
  onPlay,
  onOpenItem,
  onHeroTone,
  onHeroSrc,
  onMatchMeta,
  onUnscrapMeta,
  onEditMeta,
  onRefreshMeta,
  onDeleteMedia,
  onRemoveContinue,
}: {
  libs: Lib[];
  hiddenLibs: string[];
  onToggleHiddenLib: (guid: string) => void;
  continueList: PlayItem[];
  carousel: MediaItem[];
  carouselBds: Record<string, string>;
  /** 首页轮播竖版海报（用户偏好海报 → TMDB 首张海报 → 条目海报兜底） */
  carouselPosters?: Record<string, string>;
  carouselLogos: Record<string, string>;
  /** [lc-2390] hero 标签行的 TMDB 补充数据（guid → 题材/状态/集数/评分）。
   *  缺项 = 该项不显示；飞牛条目本体的年份/评分始终兜底。 */
  carouselMeta: Record<string, HeroMeta>;
  /** 轮播首屏视觉是否已就绪（防冷启动未缓存瞬间先拿竖版兜底图填满背景） */
  carouselVisualReady?: boolean;
  /** 首页当前是否处于前台激活态（切进详情页时暂停自动轮播，返回后停在原位） */
  homeActive?: boolean;
  /** [lc-1438] 「轮播透明标题」开关：关时传空表让 CarouselView 走文字标题。
   *  不在这里过滤数据（数据留着，下次打开开关无需重拉）。 */
  carouselLogoOn: boolean;
  /** 首页轮播样式："misty"（横滑，原有）| "spotlight"（放映厅） */
  carouselStyle: "misty" | "spotlight";
  /** [lc-1439] 启动页设置：`"continue"` = 首页加载后自动滚到「继续观看」 */
  launchPage: "home" | "continue";
  libRows: { lib: Lib; items: MediaItem[]; total: number }[];
  onOpenLib: (lib: Lib) => void;
  /** [lc-1647] 首页横排里点到「未识别文件夹」→ 直接开库并钻到该层（个人视频/网盘库的根层就是文件夹） */
  onOpenFolder: (lib: Lib, folder: MediaItem) => void;
  onPlay: (t: PlayTarget) => void;
  onOpenItem: (item: MediaItem) => void;
  /** [lc-123-rev4] hero 图亮度采样结果上报（App → TitleBar 自适应反色） */
  onHeroTone?: (t: ChromeTone) => void;
  /** [ambient-tint] 当前轮播主图地址上报（影院模式同步动态海报环境光） */
  onHeroSrc?: (src: string | null) => void;
  /** [lc-1654] 海报卡元数据与管理操作由 App 注入（弹窗不在卡片内部） */
  onMatchMeta?: (item: MediaItem) => void;
  onUnscrapMeta?: (item: MediaItem) => void;
  onEditMeta?: (item: MediaItem) => void;
  onRefreshMeta?: (item: MediaItem) => void;
  onDeleteMedia?: (target: DeleteMediaTarget) => void;
  /** 「继续观看」卡片移除或标记已看后即时从列表移除 */
  onRemoveContinue?: (guid: string, playGuid: string) => void;
}) {
  const [manageOpen, setManageOpen] = useState(false);
  // [library-cover] 自定义封面（libGuid → /__cover/<file>）与默认横图封面（libGuid → 图片地址）
  const [customCovers, setCustomCovers] = useState<Record<string, string>>({});
  const [defaultCovers, setDefaultCovers] = useState<Record<string, string>>({});
  const [coverBusy, setCoverBusy] = useState<string | null>(null);
  const coverInputRef = useRef<HTMLInputElement | null>(null);
  const coverTargetLib = useRef<string | null>(null);
  const shownLibs = libs.filter((l) => !hiddenLibs.includes(l.guid));
  /* [lc-2628] 媒体库条的边缘渐隐改由 `ScrollRow` 的 `data-fade` 负责
     （它按真实滚动位置算四态），原来的 `useHorizontalFade` 在这里已无消费者。 */
  // [lc-2047] 只有全屏 hero 的「裸首页」（游客态 / 一个库都没接）：没有下方任何横排时
  // 不该再留尾部空白、也不该能滚动 —— hero 本身就是 100vh，多出的 padding 会撑出
  // 一截可滚动的空白（用户反馈：未登录时首页还能滚，底部一片空）。
  // [lc-2597] 网盘库现在**就是飞牛库**（后端 get_media_libs 直接并进同一份列表），
  // 不再需要单独判断 cloudLibs —— libs 非空就说明有内容。
  const bareHome =
    libs.length === 0 &&
    continueList.length === 0 &&
    !libRows.some((r) => r.items.length > 0);
  // [lc-1439] 启动页 = 继续观看：等「继续观看」区块渲染出来后把它滚到视口顶部。
  //   用 ref + scrollIntoView 而不是算像素：hero 是 100vh，偏移量随窗口高度变，
  //   算像素就得维护"hero 高度 + 媒体库条高度"这套常量（改版式必忘）。
  //   只在**首次**挂载后执行一次（ref 清空），否则用户手动滚回顶部又会被拽下去。
  const homeRef = useRef<HTMLElement | null>(null);
  const heroStageRef = useRef<HTMLDivElement | null>(null);
  const heroContRef = useRef<HTMLElement | null>(null);
  const launchScrolled = useRef(false);

  // 首页处于顶部且全屏不透明 Hero 铺满视口时通知 AppBackdropLayer 暂停底层 MeshBackdrop WebGL 空转；
  // 向下滚动露出媒体库行（scrollTop > 32）后立即恢复动态底色渲染。
  useEffect(() => {
    const box = homeRef.current;
    if (!homeActive || carousel.length === 0) {
      window.dispatchEvent(new CustomEvent("anibox:home-hero-cover", { detail: false }));
      return;
    }
    let lastCovered: boolean | null = null;
    const syncCover = () => {
      const covered = (box?.scrollTop ?? 0) <= 32;
      if (covered === lastCovered) return;
      lastCovered = covered;
      window.dispatchEvent(new CustomEvent("anibox:home-hero-cover", { detail: covered }));
    };
    syncCover();
    if (!box) return;
    box.addEventListener("scroll", syncCover, { passive: true });
    return () => {
      box.removeEventListener("scroll", syncCover);
    };
  }, [homeActive, carousel.length]);
  const validContinue = useMemo(
    () => continueList.filter((raw) => String(pick(raw, ["type"]) ?? "") !== "LiveChannel"),
    [continueList],
  );
  const hasContinue = validContinue.length > 0;
  const heroImmersive = useHeroImmersiveWheel({
    isSpotlight: carouselStyle === "spotlight",
    canDock: carouselStyle === "spotlight" && carousel.length > 0 && hasContinue,
    active: homeActive,
    scrollRef: homeRef,
    stageRef: heroStageRef,
  });

  // 轮播续播映射：
  // 1) 优先零请求匹配首页 continueList（飞牛 play/list 已含上次播放的剧级 guid + 具体集 playGuid）；
  // 2) 对未命中 continueList 的剧集，在当前展示或点击播放时按需经 get_seasons + get_episodes
  //    解析上次播放记录（未看过则回落第 1 集），彻底杜绝传剧级 guid 导致飞牛直接播最新一集。
  const continueResumeMap = useMemo(
    () => buildContinueResumeMap(carousel, validContinue),
    [carousel, validContinue],
  );
  const [seriesResumeCache, setSeriesResumeCache] = useState<
    Record<string, HeroResumeInfo | null>
  >({});
  const pendingSeriesRef = useRef<Set<string>>(new Set());
  const [activeHeroItem, setActiveHeroItem] = useState<MediaItem | null>(null);
  const [heroPlayingGuid, setHeroPlayingGuid] = useState<string | null>(null);

  // 继续观看列表刷新（如刚播完退出回首页）时清掉按需探测缓存，确保下次读取最新进度
  useEffect(() => {
    setSeriesResumeCache({});
    pendingSeriesRef.current.clear();
  }, [validContinue]);

  const heroResumeMap = useMemo(() => {
    const merged: Record<string, HeroResumeInfo> = {};
    for (const [k, v] of Object.entries(seriesResumeCache)) {
      if (v) merged[k] = v;
    }
    return { ...merged, ...continueResumeMap };
  }, [seriesResumeCache, continueResumeMap]);

  const fetchHeroSeriesResume = useCallback(async (item: MediaItem) => {
    return resolveHeroSeriesResume(
      item,
      (tvGuid) => invoke("get_seasons", { guid: tvGuid }),
      (seasonGuid, tvGuid) => invoke("get_episodes", { guid: seasonGuid, seriesGuid: tvGuid }),
    );
  }, []);

  // 前台停留在某张未命中 continueList 的轮播剧集时，按需静默探测一次（每部剧仅查一次）
  useEffect(() => {
    if (!homeActive || !activeHeroItem?.guid) return;
    const guid = activeHeroItem.guid;
    if (!isSeriesMediaItem(activeHeroItem)) return;
    if (continueResumeMap[guid]) return;
    if (Object.prototype.hasOwnProperty.call(seriesResumeCache, guid)) return;
    if (pendingSeriesRef.current.has(guid)) return;

    let alive = true;
    pendingSeriesRef.current.add(guid);
    void fetchHeroSeriesResume(activeHeroItem)
      .then((res) => {
        if (!alive) return;
        setSeriesResumeCache((prev) =>
          Object.prototype.hasOwnProperty.call(prev, guid) ? prev : { ...prev, [guid]: res },
        );
      })
      .finally(() => {
        pendingSeriesRef.current.delete(guid);
      });
    return () => {
      alive = false;
    };
  }, [homeActive, activeHeroItem, continueResumeMap, seriesResumeCache, fetchHeroSeriesResume]);

  const handleHeroPlay = useCallback(
    async (item: MediaItem) => {
      if (!item?.guid) return;
      const direct = heroResumeMap[item.guid];
      if (direct) {
        onPlay(buildHeroPlayTarget(item, direct));
        return;
      }
      if (
        !isSeriesMediaItem(item) ||
        item.guid.startsWith("guest-") ||
        item.guid.startsWith("discover-")
      ) {
        onPlay({ guid: item.guid, title: item.title });
        return;
      }
      if (heroPlayingGuid === item.guid) return;
      setHeroPlayingGuid(item.guid);
      try {
        const resolved = await fetchHeroSeriesResume(item);
        setSeriesResumeCache((prev) => ({ ...prev, [item.guid]: resolved }));
        onPlay(buildHeroPlayTarget(item, resolved));
      } finally {
        setHeroPlayingGuid((cur) => (cur === item.guid ? null : cur));
      }
    },
    [heroResumeMap, heroPlayingGuid, fetchHeroSeriesResume, onPlay],
  );

  // 放映厅模式：实测首屏底部「继续观看」高度写入 --sphot-cont-h，并精确计算：
  // 1) --sphot-dock-scale：下滚展开态右上角小图缩放比（确保清晰图物理左缘与底缘 100% 藏在柔糊开窗层不透明区之下，绝不露硬边）；
  // 2) --sphot-deck-drop：全屏沉浸态时主信息区下沉至原版底部黄金位的精确像素差（零重排纯 GPU 位移）。
  useEffect(() => {
    const stage = heroStageRef.current;
    const cont = heroContRef.current;
    if (carouselStyle !== "spotlight" || !stage || !cont || !hasContinue) {
      stage?.style.removeProperty("--sphot-cont-h");
      stage?.style.removeProperty("--sphot-dock-scale");
      stage?.style.removeProperty("--sphot-deck-drop");
      return;
    }
    const syncHeight = () => {
      const h = Math.round(cont.offsetHeight);
      if (h > 0) stage.style.setProperty("--sphot-cont-h", `${h}px`);
      const vh = homeRef.current?.clientHeight || window.innerHeight || 900;
      // 物理底缘落在 >= 74% 屏高（继续观看上缘下方），物理左缘落在 <= 26% 屏宽，
      // 严丝合缝藏入上层椭圆柔糊开窗层的 100% 不透明保护区，绝不露任何硬边界
      const dockScale = Math.max(0.74, Math.min(0.78, (vh - h + 84) / vh));
      stage.style.setProperty("--sphot-dock-scale", dockScale.toFixed(4));
      const normalDeckBottom = h + Math.min(24, Math.max(14, vh * 0.018));
      const fullDeckBottom = Math.min(74, Math.max(44, vh * 0.062));
      const dropPx = Math.max(0, Math.round(normalDeckBottom - fullDeckBottom));
      stage.style.setProperty("--sphot-deck-drop", `${dropPx}px`);
    };
    syncHeight();
    let ro: ResizeObserver | null = null;
    if (typeof ResizeObserver !== "undefined") {
      ro = new ResizeObserver(syncHeight);
      ro.observe(cont);
      if (homeRef.current) ro.observe(homeRef.current);
    }
    window.addEventListener("resize", syncHeight);
    return () => {
      ro?.disconnect();
      window.removeEventListener("resize", syncHeight);
    };
  }, [carouselStyle, hasContinue, validContinue.length]);
  useEffect(() => {
    if (launchScrolled.current || launchPage !== "continue") return;
    if (!continueList.length) return; // 没有观看记录就没得滚（保持首页顶部）
    launchScrolled.current = true;
    // 下一帧再滚：等这一轮 DOM 提交完（区块可能刚随 continueList 出现）
    const t = window.setTimeout(() => {
      const box = homeRef.current;
      const sec = box?.querySelector<HTMLElement>(".home-sec");
      if (box && sec) box.scrollTo({ top: sec.offsetTop, behavior: "auto" });
    }, 60);
    return () => window.clearTimeout(t);
  }, [launchPage, continueList.length]);

  // [lc-1431] **首页左缘对齐自检**（仅 dev）：启动后量四个关键元素的实际左边缘，
  //   写进诊断日志（dev_log → libmpv::trace）。
  //   为什么加这个：本轮我按 CSS 规范推演左缘，前后翻了两次结论（把 .content/.home-full
  //   当成父子、又漏算负边距），最后靠重新读 DOM 才定案 —— 推演不可靠，实测才可靠。
  //   这段代码在**真实渲染**后取值，日志里直接给出差值，以后改布局不必再猜。
  useEffect(() => {
    if (!import.meta.env.DEV) return;
    const t = window.setTimeout(() => {
      const leftOf = (sel: string): number | null => {
        const el = document.querySelector(sel);
        return el ? Math.round(el.getBoundingClientRect().left) : null;
      };
      const rows: [string, number | null][] = [
        ["轮播标题", leftOf(".mist-info h1")],
        ["轮播简介", leftOf(".mist-info p")],
        ["开始播放", leftOf(".mist-play")],
        ["媒体库条卡", leftOf(".lib-strip-card")],
        ["区块标题", leftOf(".home-sec .section-head h3")],
        ["横排首卡", leftOf(".hscroll .card")],
      ];
      const vals = rows.map(([, v]) => v).filter((v): v is number => v != null);
      const spread = vals.length ? Math.max(...vals) - Math.min(...vals) : -1;
      const detail = rows.map(([k, v]) => `${k}=${v ?? "-"}`).join(" ");
      invoke("dev_log", {
        msg: `[align] ${detail} | 极差=${spread}px${spread === 0 ? " ✅对齐" : " ⚠️不齐"}`,
      }).catch(() => {});
    }, 1500);
    return () => window.clearTimeout(t);
  }, []);

  // [library-cover] 启动时读回已保存的自定义封面映射（重启后仍生效）。
  useEffect(() => {
    let dead = false;
    loadCustomCovers()
      .then((map) => {
        if (!dead) setCustomCovers(map);
      })
      .catch(() => {});
    return () => {
      dead = true;
    };
  }, []);

  // [library-cover] 默认封面：只对未计算过的库推导一次，避免 libRows 每次回填都重跑全量遍历
  const defaultCoverTriedRef = useRef<Set<string>>(new Set());
  useEffect(() => {
    let dead = false;
    for (const { lib, items } of libRows) {
      if (!items.length || defaultCoverTriedRef.current.has(lib.guid)) continue;
      defaultCoverTriedRef.current.add(lib.guid);
      resolveDefaultCover(lib.guid, items)
        .then((url) => {
          if (dead || !url) return;
          setDefaultCovers((prev) => (prev[lib.guid] === url ? prev : { ...prev, [lib.guid]: url }));
        })
        .catch(() => {
          defaultCoverTriedRef.current.delete(lib.guid);
        });
    }
    return () => {
      dead = true;
    };
  }, [libRows]);

  const pickCover = (libGuid: string) => {
    coverTargetLib.current = libGuid;
    coverInputRef.current?.click();
  };

  const onCoverFile = async (e: ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = ""; // 允许连续选同一文件
    const libGuid = coverTargetLib.current;
    coverTargetLib.current = null;
    if (!file || !libGuid) return;
    if (!file.type.startsWith("image/")) {
      window.alert("请选择图片文件（JPG / PNG / WebP / GIF 等）");
      return;
    }
    if (file.size > 10 * 1024 * 1024) {
      window.alert("封面图片不能超过 10MB");
      return;
    }
    setCoverBusy(libGuid);
    try {
      const url = await uploadLibraryCover(libGuid, file);
      setCustomCovers((prev) => ({ ...prev, [libGuid]: url }));
    } catch (err) {
      window.alert(`更换封面失败：${String(err)}`);
    } finally {
      setCoverBusy(null);
    }
  };

  const restoreDefaultCover = async (libGuid: string) => {
    try {
      await resetLibraryCover(libGuid);
      setCustomCovers((prev) => {
        const next = { ...prev };
        delete next[libGuid];
        return next;
      });
    } catch (err) {
      window.alert(`恢复默认封面失败：${String(err)}`);
    }
  };

  /** 「继续观看」区块。两种轮播样式位置不同：
   *  · heroMode = true  —— 融合在放映厅首屏下缘（玻璃剧场卡 + 内嵌胶囊进度槽），
   *    通过 ResizeObserver 上报实测高度给 .hero-stage 供主舞台避让；
   *  · heroMode = false —— 常规流式区块，紧跟 hero 之后（原有横滑模式，行为不变）。
   */
  const continueSection = (heroMode: boolean) => {
    if (!hasContinue) return null;
    return (
      <section
        ref={heroMode ? heroContRef : undefined}
        className={`home-sec${heroMode ? " home-sec-hero" : ""}`}
      >
          <div className="section-head">
            <h3>继续观看</h3>
            {heroMode && <span className="sphot-sec-count">{validContinue.length}</span>}
          </div>
          <ScrollRow>
            {validContinue.map((raw) => {
              const guid = String(pick(raw, ["guid"]) ?? "");
              const playGuid = String(pick(raw, ["playGuid", "play_guid"]) ?? "") || guid;
              return (
                <ContinueCard
                  key={`${guid}:${playGuid}`}
                  raw={raw}
                  heroMode={heroMode}
                  onPlay={onPlay}
                  onOpenItem={onOpenItem}
                  onRemoved={onRemoveContinue}
                  onDeleteMedia={onDeleteMedia}
                />
              );
            })}
          </ScrollRow>
      </section>
    );
  };

    /** [lc-2386] 首页媒体库条。
   *  · floating=true  —— 浮在 hero 底部（老样式 Emby 布局，行为不变）
   *  · floating=false —— **第二屏的第一个区块**（新样式）：外层包一屏高，
   *    带「媒体库」区块标题，并作为 scroll-snap 的吸附点。
   */
  const libStrip = (floating = true) => {
    if (libs.length === 0) return null;
    /* [lc-2628] 媒体库条改用 ScrollRow 包裹 —— 用户报「媒体库缺少右滑按钮」。
       原来 `.lib-strip` 是裸的 `overflow-x: auto`，而本项目全局隐藏了滚动条
       （`* { scrollbar-width: none }`）、滚轮又只滚纵向 ⇒ **库一多，右边那几个
       库根本点不到**（实测用户有 8 个库：番剧 / 百度云 / OnlyFans / Tv /
       夸克网盘 / 百度网盘 / 番剧 / 管理）。
       复用 `ScrollRow`（首页继续观看、媒体库海报横排、剧照行都用它）：
       自带左右雪佛龙、到端自动淡出、Hover 才显形，不重复造轮子。
       · `imgSel=".lsc-bg"`：箭头按**封面高度**垂直居中（默认找 `.poster-box`，
         媒体库卡片没有那个类）。
       · `inSec`：这条在大区块里，箭头内收到 14px 不压卡片边框。
       · **不要**传 `center`：筛选条应当从左边开始排，居中会在库少时把
         「管理」按钮推到屏幕中间。 */
    const stripBody = (
      <>
            {shownLibs.map((lib) => {
              /* [library-cover] 封面优先级：自定义 → 库自带横图 → 库海报 → 条目推导。
                 [lc-2600] 把「库自带」提到「条目推导(defaultCovers)」**之前**：
                 · 库自带封面来自 `mediadb/list`，是**服务端权威值**（网盘库由后端
                   `cloud_as_fn::libs_as_json` 直接给完整 TMDB 代理 URL）；
                 · `defaultCovers` 是前端按「最新一条条目」自己猜的，还会被 6 小时
                   localStorage 缓存固化 —— 一旦早期算出空/坏值就会长期盖住好值，
                   表现为「首页媒体库那个还是没有封面」（用户报障）。
                 自定义封面始终最高优先（用户手动换的不能被覆盖）。 */
              const cover =
                customCovers[lib.guid] ||
                pickLargestImg(lib.backdrops) ||
                (lib.posters && lib.posters[0]) ||
                defaultCovers[lib.guid] ||
                "";
              return (
                <div key={lib.guid} className="lib-strip-card" onClick={() => onOpenLib(lib)}>
                  <div className="lsc-bg">
                    {cover ? (
                      <img src={imgUrl(cover)} loading="lazy" alt={lib.title} />
                    ) : (
                      <div className="poster-empty"><IcoClapL size={22} strokeWidth={1.8} /></div>
                    )}
                  </div>
                  <div className="lsc-shade" />
                  <div className="lsc-title">{lib.title}</div>
                  <div className="lsc-cat">{lib.category}</div>
                  <button
                    type="button"
                    className="lsc-cover"
                    title={coverBusy === lib.guid ? "上传中…" : "更换封面"}
                    disabled={coverBusy === lib.guid}
                    onClick={(e) => {
                      e.stopPropagation();
                      pickCover(lib.guid);
                    }}
                  >
                    <IcoImagePlusL size={13} strokeWidth={1.8} />
                  </button>
                  {customCovers[lib.guid] && (
                    <button
                      type="button"
                      className="lsc-cover lsc-cover-reset"
                      title="恢复默认封面"
                      onClick={(e) => {
                        e.stopPropagation();
                        void restoreDefaultCover(lib.guid);
                      }}
                    >
                      <IcoRotateL size={13} strokeWidth={1.8} />
                    </button>
                  )}
                  <button
                    type="button"
                    className="lsc-hide"
                    title="首页不展示该库"
                    onClick={(e) => {
                      e.stopPropagation();
                      onToggleHiddenLib(lib.guid);
                    }}
                  >
                    <IcoXL size={13} strokeWidth={1.8} />
                  </button>
                </div>
              );
            })}
            <div
              className={`lsc-manage ${shownLibs.length === 0 ? "always" : ""}`}
              title="管理首页媒体库展示"
              onClick={() => setManageOpen((v) => !v)}
            >
              <IcoGearL size={15} strokeWidth={1.8} /> 管理
            </div>
      </>
    );
    /* ScrollRow 的 `.hscroll` 承载横向滚动，所以内层不再需要 `.lib-strip` 的
       `overflow-x`；但**保留 `.lib-strip` 这个类名**，因为卡片样式
       （`.lib-strip-card` 等）与 Polaris 覆盖都挂在它下面。 */
    const strip = (
      <div className={`lib-strip${floating ? "" : " lib-strip-block"}`}>
        <ScrollRow imgSel=".lsc-bg" inSec boxClass="lib-strip-row">
          {stripBody}
        </ScrollRow>
      </div>
    );
    // [lc-2387] 新样式：外面只包一层薄壳（带「媒体库」标题 + 吸附点），
    // **不再独占一屏** —— 它插在第一个库横排的标题之前，高度由内容决定。
    if (floating) return strip;
    return (
      <section className="lib-screen">
        <div className="section-head">
          <h3>媒体库</h3>
        </div>
        {strip}
      </section>
    );
  };

  return (
    <main
      className={`content home-full${bareHome ? " home-bare" : ""}${
        carouselStyle === "spotlight" ? " home-spotlight" : ""
      }${heroImmersive ? " is-hero-immersive" : ""}`}
      ref={homeRef}
    >
      {/* 全屏 hero 轮播 + 底部媒体库条（Emby 布局） */}
      <div className="hero-zone">
        {/* 两套轮播样式二选一：misty = 原有横滑（默认，行为不变），
            spotlight = 原创放映厅样式（左下影片信息 + 右侧竖排进度点与玻璃浮板 + 首屏底部继续观看）。 */}
        {carouselStyle === "spotlight" ? (
          <div className="hero-stage" ref={heroStageRef}>
            <SpotlightHero
              items={carousel}
              bds={carouselBds}
              posters={carouselPosters}
              logos={carouselLogos}
              meta={carouselMeta}
              resumeMap={heroResumeMap}
              playingGuid={heroPlayingGuid}
              visualReady={carouselVisualReady}
              active={homeActive}
              hasContinue={hasContinue}
              immersive={heroImmersive}
              onPlay={onPlay}
              onPlayHero={handleHeroPlay}
              onActiveItem={setActiveHeroItem}
              onDetail={onOpenItem}
              onTone={onHeroTone}
              onActiveSrc={onHeroSrc}
            />
            {continueSection(true)}
          </div>
        ) : (
          <CarouselView
            items={carousel}
            bds={carouselBds}
            logos={carouselLogoOn ? carouselLogos : {}}
            resumeMap={heroResumeMap}
            playingGuid={heroPlayingGuid}
            visualReady={carouselVisualReady}
            active={homeActive}
            onPlay={onPlay}
            onPlayHero={handleHeroPlay}
            onActiveItem={setActiveHeroItem}
            onDetail={onOpenItem}
            onTone={onHeroTone}
            onActiveSrc={onHeroSrc}
          />
        )}
        {/* [lc-2047] 一个库都没有（游客态）时整条不渲染：否则会浮着一个孤零零的
            「管理」胶囊压在 hero 上；有库但全被隐藏时仍然渲染（要靠它把库勾回来）。
            [lc-2383] 只在老样式（misty）下渲染 —— 新样式（spotlight）不显示媒体库条
            （用户明确要求），所以这里是条件调用，而不是给 libStrip 加参数。 */}
        {carouselStyle !== "spotlight" && libStrip()}
        {/* [library-cover] 隐藏的文件选择器：卡片上的「更换封面」按钮触发 */}
        <input
          ref={coverInputRef}
          type="file"
          accept="image/*"
          style={{ display: "none" }}
          onChange={onCoverFile}
        />
        {manageOpen && (
          <>
            <div className="lsc-pop-mask" onClick={() => setManageOpen(false)} />
            <div className="lsc-pop">
              <div className="lsc-pop-head">首页媒体库展示</div>
              {libs.map((lib) => (
                <label key={lib.guid} className="lsc-pop-row">
                  <input
                    type="checkbox"
                    checked={!hiddenLibs.includes(lib.guid)}
                    onChange={() => onToggleHiddenLib(lib.guid)}
                  />
                  <span>{lib.title}</span>
                  <span className="lsc-pop-cat">{lib.category}</span>
                </label>
              ))}
            </div>
          </>
        )}
      </div>

      {/* [lc-2382] 老样式：继续观看紧跟 hero 之后（与加入新样式前位置一致）。
          新样式的那一份已叠进首屏（上面 spotlight 分支里的 continueSection(true)，
          对应 Polaris `.pw-content-area` 绝对定位在首屏下缘）。 */}
      {carouselStyle !== "spotlight" && continueSection(false)}

      {/* [lc-2387] 新样式的媒体库条**不再单独占一块**：它被渲染进第一个
          媒体库横排（下方 libRows 的第一项）的 section 内部、紧接在库标题之前
          （用户要求「直接加到第一个具体媒体库前」）。
          上一版给它包了一屏高，而媒体库往往只有两三张卡 ⇒ 一大片纯黑。 */}

      {/* 按库顺序的剧集横排（隐藏的库不展示） */}
      {libRows
        .filter(({ lib }) => !hiddenLibs.includes(lib.guid))
        .map(({ lib, items, total }, rowIdx) =>
          items.length > 0 ? (
            <HomeLibRowSection
              key={lib.guid}
              lib={lib}
              items={items}
              total={total}
              headerSlot={carouselStyle === "spotlight" && rowIdx === 0 ? libStrip(false) : null}
              onOpenLib={onOpenLib}
              onOpenFolder={onOpenFolder}
              onOpenItem={onOpenItem}
              onMatchMeta={onMatchMeta}
              onUnscrapMeta={onUnscrapMeta}
              onEditMeta={onEditMeta}
              onRefreshMeta={onRefreshMeta}
              onDeleteMedia={onDeleteMedia}
            />
          ) : null,
        )}
    </main>
  );
});

/** 单个首页媒体库横排（隔离 onOpen 稳定回调，让每张 PosterCard 的 React.memo 真正命中） */
const HomeLibRowSection = memo(function HomeLibRowSection({
  lib,
  items,
  total,
  headerSlot,
  onOpenLib,
  onOpenFolder,
  onOpenItem,
  onMatchMeta,
  onUnscrapMeta,
  onEditMeta,
  onRefreshMeta,
  onDeleteMedia,
}: {
  lib: Lib;
  items: MediaItem[];
  total: number;
  headerSlot?: React.ReactNode;
  onOpenLib: (lib: Lib) => void;
  onOpenFolder: (lib: Lib, folder: MediaItem) => void;
  onOpenItem: (item: MediaItem) => void;
  onMatchMeta?: (item: MediaItem) => void;
  onUnscrapMeta?: (item: MediaItem) => void;
  onEditMeta?: (item: MediaItem) => void;
  onRefreshMeta?: (item: MediaItem) => void;
  onDeleteMedia?: (target: DeleteMediaTarget) => void;
}) {
  const handleOpen = useCallback(
    (x: MediaItem) => {
      if (x.type === "Directory") onOpenFolder(lib, x);
      else onOpenItem(x);
    },
    [lib, onOpenFolder, onOpenItem],
  );

  return (
    <section className="home-sec">
      {headerSlot}
      <div className="section-head">
        <h3>{lib.title}</h3>
        <span className="muted">{total > 0 ? total : items.length} 项</span>
        <span className="row-more" onClick={() => onOpenLib(lib)}>
          全部 ›
        </span>
      </div>
      <ScrollRow center>
        {items.map((it) => (
          <PosterCard
            key={it.guid}
            item={it}
            showMeta
            onMatchMeta={onMatchMeta}
            onUnscrapMeta={onUnscrapMeta}
            onEditMeta={onEditMeta}
            onRefreshMeta={onRefreshMeta}
            onDeleteMedia={onDeleteMedia}
            onOpen={handleOpen}
          />
        ))}
      </ScrollRow>
    </section>
  );
});

/* ────────────────────────── 媒体库浏览 ────────────────────────── */
