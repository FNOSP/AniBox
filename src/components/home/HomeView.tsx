/* [lc-1535] 从 App.tsx 拆出（纯搬移，逻辑与注释未改动）。 */
import { useCallback, useEffect, useMemo, useRef, useState, type ChangeEvent } from "react";
import { invoke } from "@tauri-apps/api/core";
import { Clapperboard as IcoClapL, Film as IcoFilmL, ImagePlus as IcoImagePlusL, RotateCcw as IcoRotateL, Settings as IcoGearL, X as IcoXL } from "lucide-react";
import { PosterCard } from "../common/PosterCard";
import { PlayGlyph } from "../common/PlayGlyph";
import { ScrollRow } from "../common/ScrollRow";
import { CarouselView } from "./CarouselView";
import { SpotlightHero } from "./SpotlightHero";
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

/** [lc-1646] 去掉标题里的装饰性音乐符号（飞牛单集标题里常见 ♪ ♫ 等），用户明确不要出现。 */
const stripDecor = (s: string) => s.replace(/[♪♫♬♩🎵🎶]/g, "").replace(/\s{2,}/g, " ").trim();


export function HomeView({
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
  onEditMeta,
  onRefreshMeta,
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
  /** [lc-1654] 海报卡「编辑元数据 / 刷新元数据」由 App 注入（弹窗不在卡片内部） */
  onEditMeta?: (item: MediaItem) => void;
  onRefreshMeta?: (item: MediaItem) => void;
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
  const validContinue = useMemo(
    () => continueList.filter((raw) => String(pick(raw, ["type"]) ?? "") !== "LiveChannel"),
    [continueList],
  );
  const hasContinue = validContinue.length > 0;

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

  // 放映厅模式：实测首屏底部「继续观看」高度写入 --sphot-cont-h，让主舞台精准避让不重叠
  useEffect(() => {
    const stage = heroStageRef.current;
    const cont = heroContRef.current;
    if (carouselStyle !== "spotlight" || !stage || !cont || !hasContinue) {
      stage?.style.removeProperty("--sphot-cont-h");
      return;
    }
    const syncHeight = () => {
      const h = Math.round(cont.offsetHeight);
      if (h > 0) stage.style.setProperty("--sphot-cont-h", `${h}px`);
    };
    syncHeight();
    let ro: ResizeObserver | null = null;
    if (typeof ResizeObserver !== "undefined") {
      ro = new ResizeObserver(syncHeight);
      ro.observe(cont);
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

  // [library-cover] 默认封面：复用首页已加载的库条目，取最新一条的横图（内部带 6h TTL 缓存）。
  //   每个库最多一次 get_item_detail（Rust 侧还有 120 天落盘缓存），不会随滚动重复请求。
  useEffect(() => {
    let dead = false;
    for (const { lib, items } of libRows) {
      if (!items.length) continue;
      resolveDefaultCover(lib.guid, items)
        .then((url) => {
          if (dead || !url) return;
          setDefaultCovers((prev) => (prev[lib.guid] === url ? prev : { ...prev, [lib.guid]: url }));
        })
        .catch(() => {});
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
              // [lc-2368] 播放按钮必须用**条目自己的集 guid**：后端为让卡片点进详情
              // 把条目改写成了剧级形态（guid=剧、type=TV），而 `play/info` 对 TV 会回
              // 「没有可播放的具体媒体」→ 点播放不是报错就是退回详情。
              // 后端改写时把原始 guid 留在 `playGuid`，这里优先用它；老数据没有该字段时
              // 退回 guid（电影条目本来就没被改写，两者相同）。
              const playGuid = String(pick(raw, ["playGuid", "play_guid"]) ?? "") || guid;
              const rawTitle = stripDecor(String(pick(raw, ["title"]) ?? ""));
              const tvTitle = stripDecor(String(pick(raw, ["tv_title", "tvTitle"]) ?? ""));
              const type = String(pick(raw, ["type"]) ?? "");
              const poster = pick(raw, ["poster"]) as string | undefined;
              const ts = Number(pick(raw, ["ts"]) ?? 0);
              const duration = Number(pick(raw, ["duration"]) ?? 0);
              const sn = Number(pick(raw, ["season_number", "seasonNumber"]) ?? 0);
              const en = Number(pick(raw, ["episode_number", "episodeNumber"]) ?? 0);
              const watched = Number(pick(raw, ["watched"]) ?? 0) === 1;
              const isEpisode = type === "Episode";
              // [lc-1645] 卡片主标题永远是「剧名」；单集名（title）单独放第二行。
              // 飞牛 play/list 的 title 三种情况都见过：空串、"第 N 集"、真正的单集标题 ——
              // 之前只在 tv_title 存在时才渲染第二行，空串的条目（如药屋 S3E3）就整行缺失。
              const mainTitle = tvTitle || rawTitle;
              const progress = duration > 0 ? Math.min(100, (ts / duration) * 100) : 0;
              // 第二行「完整数据」：集号 + 单集标题（与剧名/集号重复时丢弃）+ 剩余时长
              const epLabel = isEpisode && en > 0 ? `第 ${en} 集` : "";
              const epTitle =
                rawTitle && rawTitle !== mainTitle && rawTitle !== epLabel ? rawTitle : "";
              const remainLabel =
                watched || (duration > 0 && ts >= duration)
                  ? "已看完"
                  : duration > 0 && ts > 0
                    ? `剩余 ${Math.max(1, Math.round((duration - ts) / 60))} 分钟`
                    : duration === 0 && ts > 0
                      ? `已看 ${Math.max(1, Math.round(ts / 60))} 分钟`
                      : "";
              const epCombined =
                [epLabel, epTitle].filter(Boolean).join(" ") ||
                (type === "Movie" ? "电影" : "");
              const sub =
                [epLabel, epTitle, remainLabel].filter(Boolean).join(" · ") ||
                (type === "Movie" ? "电影" : "");
              return (
                <div
                  key={guid}
                  className="card continue-card"
                  onClick={() => {
                    onOpenItem({
                      guid,
                      title: mainTitle,
                      tv_title: tvTitle || undefined,
                      type,
                      poster,
                      season_number: sn,
                      episode_number: en,
                      ts,
                      duration,
                    });
                  }}
                >
                  <div className="poster-box wide">
                    {poster ? (
                      <img src={imgUrl(poster)} loading="lazy" alt={mainTitle} />
                    ) : (
                      <div className="poster-empty"><IcoFilmL size={22} strokeWidth={1.8} /></div>
                    )}
                    {/* 中间播放按钮：只负责直接续播，阻止冒泡避免触发卡片进详情 */}
                    <button
                      type="button"
                      className="continue-play pl-circle pl-sm"
                      title="直接播放"
                      aria-label="直接播放"
                      onClick={(e) => {
                        e.stopPropagation();
                        onPlay({ guid: playGuid, title: rawTitle || mainTitle, tvTitle });
                      }}
                    >
                      <PlayGlyph size={16} />
                    </button>
                    <div className="card-hover">
                      <span className="play-pill pl-pill">
                        <PlayGlyph size={13} />
                        续播
                      </span>
                    </div>
                    {!heroMode && progress > 0 && (
                      <div className="progress">
                        <div style={{ width: `${progress}%` }} />
                      </div>
                    )}
                    {isEpisode && en > 0 && (
                      <span className="ep-badge">
                        S{sn > 0 ? sn : 1}E{en}
                      </span>
                    )}
                  </div>
                  {heroMode ? (
                    <div className="sphot-cont-dock">
                      <div className="card-title">{mainTitle}</div>
                      {(epCombined || remainLabel) && (
                        <div className="sphot-cont-meta">
                          {epCombined && <span className="sphot-cont-ep">{epCombined}</span>}
                          {remainLabel && <span className="sphot-cont-rem">{remainLabel}</span>}
                        </div>
                      )}
                    </div>
                  ) : (
                    <>
                      <div className="card-title">{mainTitle}</div>
                      {sub && <div className="card-sub">{sub}</div>}
                    </>
                  )}
                </div>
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
      }`}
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
          <section className="home-sec" key={lib.guid}>
            {/* [lc-2387] 新样式：媒体库条插在**第一个**库横排的标题之前 */}
            {carouselStyle === "spotlight" && rowIdx === 0 && libStrip(false)}
            <div className="section-head">
              <h3>{lib.title}</h3>
              {/* [lc-1773] 库总数用服务端 total（分页后 items 恒为首页 60 条，
                  显示 items.length 会恒为 60）；total 缺失回落已加载数 */}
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
                  onEditMeta={onEditMeta}
                  onRefreshMeta={onRefreshMeta}
                  onOpen={(x) =>
                    x.type === "Directory" ? onOpenFolder(lib, x) : onOpenItem(x)
                  }
                />
              ))}
            </ScrollRow>
          </section>
        ) : null,
      )}
    </main>
  );
}

/* ────────────────────────── 媒体库浏览 ────────────────────────── */
