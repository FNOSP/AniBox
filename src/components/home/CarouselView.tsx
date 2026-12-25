/* [lc-1535] 从 App.tsx 拆出（纯搬移，逻辑与注释未改动）。 */
import { useCallback, useEffect, useRef, useState } from "react";
import { sampleChromeTone } from "../../lib/chrome";
import { buildHeroPlayTarget, type HeroResumeInfo } from "../../lib/heroResume";
import { imgUrl, NAS_HERO_IMG_WIDTH } from "../../lib/images";
import { DUR } from "../../lib/motion";
import { ChromeTone, MediaItem, PlayTarget } from "../../types";
import { PlayGlyph } from "../common/PlayGlyph";


export function CarouselView({
  items,
  bds,
  logos,
  resumeMap,
  playingGuid,
  visualReady = true,
  active = true,
  onPlay,
  onPlayHero,
  onActiveItem,
  onDetail,
  onTone,
  onActiveSrc,
}: {
  items: MediaItem[];
  bds: Record<string, string>;
  logos: Record<string, string>;
  /** 续播解析表（guid → 上次播放记录 / 下一集 / 首集） */
  resumeMap?: Record<string, HeroResumeInfo>;
  /** 正在解析并起播的轮播条目 guid（防连点） */
  playingGuid?: string | null;
  /** 首屏视觉资源是否已就绪（未就绪前不拿竖版 poster 提前撑满横屏背景造成切图） */
  visualReady?: boolean;
  /** 是否正处于首页视图（切进详情页时暂停自动轮播） */
  active?: boolean;
  onPlay: (t: PlayTarget) => void;
  /** 统一续播起播入口（优先上次播放记录，未看过剧集自动播第 1 集而非最新集） */
  onPlayHero?: (item: MediaItem) => void;
  /** 当前展示条目变化回调 */
  onActiveItem?: (item: MediaItem | null) => void;
  onDetail: (item: MediaItem) => void;
  /** [lc-123-rev4] 上报"当前这张 hero 图的顶栏 chrome 色"（App 透传给 TitleBar；仅首页用） */
  onTone?: (t: ChromeTone) => void;
  /** [ambient-tint] 上报当前轮播大图地址，供影院模式动态海报环境光采样 */
  onActiveSrc?: (src: string | null) => void;
}) {
  // [lc-1523] 真无限轮播：轨道 = [最后一张克隆, ...items, 第一张克隆]，
  //   pos 是**轨道下标**（1..n 为真实位；0 / n+1 为首尾克隆位）。
  //   跨接时先滑到克隆位（动画连续），transitionend 后再无动画瞬移回真实位。
  const [pos, setPos] = useState(1);
  const [armed, setArmed] = useState(false);
  // [lc-2138] 是否已经发生过切换。用于区分两种进场语义：
  //   · 首次加载：海报本来就在原位、没有任何横移 ⇒ 文字应立即出现，不能干等
  //     「海报就位」（根本没有滑动，等 611ms 只会看到一片空白）
  //   · 切换：海报要滑 650ms ⇒ 文字等它到位再浮起（用户明确要求"不要一起动"）
  // 只在真正切页时置真，首次渲染与数据刷新都不算。
  const [hasSlid, setHasSlid] = useState(false);
  // [lc-116] 鼠标靠近哪一侧："" | "prev" | "next"（用来淡入对应箭头）
  const [near, setNear] = useState<"" | "prev" | "next">("");
  // [lc-117] 首尾跨接的那一帧临时关掉 .mist-body 的 1.5s 横向过渡
  const [noAnim, setNoAnim] = useState(false);
  const n = items.length;
  const itemsSig = items.map((it) => it.guid).join(",");
  const rafPairRef = useRef<[number, number]>([0, 0]);
  const cancelRafPair = useCallback(() => {
    if (rafPairRef.current[0]) cancelAnimationFrame(rafPairRef.current[0]);
    if (rafPairRef.current[1]) cancelAnimationFrame(rafPairRef.current[1]);
    rafPairRef.current = [0, 0];
  }, []);
  useEffect(() => cancelRafPair, [cancelRafPair]);

  const moveRafRef = useRef(0);
  const onBannerMove = (e: React.MouseEvent<HTMLDivElement>) => {
    const box = e.currentTarget;
    const clientX = e.clientX;
    if (moveRafRef.current) return;
    moveRafRef.current = requestAnimationFrame(() => {
      moveRafRef.current = 0;
      const w = box.clientWidth || 1;
      const x = clientX - box.getBoundingClientRect().left;
      const zone = Math.min(260, w * 0.22);
      const next = x <= zone ? "prev" : x >= w - zone ? "next" : "";
      setNear((prev) => (prev === next ? prev : next));
    });
  };
  useEffect(
    () => () => {
      if (moveRafRef.current) cancelAnimationFrame(moveRafRef.current);
    },
    [],
  );

  /**
   * [lc-1523] 统一走这里切页，delta = -1 / +1。克隆轨道上直接 ±1：
   * 最后一张( pos=n )再 +1 → 滑到第一张克隆( n+1 )，动画连续；transitionend
   * 后 onTransEnd 无动画瞬移回真实第一张( 1 )。第一张( 1 )再 -1 同理走 last 克隆( 0 )。
   *
   * [lc-1630] 修「切到最后一张再点下一个没反应」：
   *   克隆位（pos===0 / n+1）在轨道上没有"更远"的下标，原来的 `target > n+1` 越界判断
   *   会直接 return —— 点击被吞掉。用户停在克隆位再点、或在过渡进行中（pos 已置为克隆位、
   *   但 transitionend 还没触发）就点，都会命中这条路径。
   *   做法：先把点击"映射回真实位"（克隆位与真实位是同一张图，复位瞬间无可见跳动），
   *   下一帧再走这一步。real+delta 仍落在合法轨道范围（n≥2 时 ∈ {0,1,2,n-1,n,n+1}），
   *   所以复位后照常走原有跨接逻辑，绝不会"点了没反应"。
   */
  const go = useCallback(
    (delta: number) => {
      if (n < 2) return;
      if (pos === n + 1 || pos === 0) {
        const real = pos === n + 1 ? 1 : n;
        setHasSlid(true); // [lc-2138] 真在切页 ⇒ 文案要等海报就位
        setNoAnim(true);
        setPos(real);
        cancelRafPair();
        rafPairRef.current[0] = requestAnimationFrame(() => {
          rafPairRef.current[0] = 0;
          rafPairRef.current[1] = requestAnimationFrame(() => {
            rafPairRef.current[1] = 0;
            setNoAnim(false);
            setPos(real + delta);
          });
        });
        return;
      }
      const target = pos + delta;
      if (target < 0 || target > n + 1) return;
      setHasSlid(true); // [lc-2138] 同上
      setPos(target);
    },
    [pos, n]
  );

  /** [lc-1523] 滑到克隆位后的瞬间重置：关过渡 → 瞬移回真实位 → 恢复过渡。 */
  const onTransEnd = useCallback((e: React.TransitionEvent) => {
    // 只认容器自身 transform 的过渡结束：子元素（图/遮罩/文字）的 transition 冒泡上来不理会
    if (e.target !== e.currentTarget || e.propertyName !== "transform") return;
    if (n < 2) return;
    if (pos === n + 1 || pos === 0) {
      setNoAnim(true);
      setPos(pos === n + 1 ? 1 : n);
      cancelRafPair();
      rafPairRef.current[0] = requestAnimationFrame(() => {
        rafPairRef.current[0] = 0;
        rafPairRef.current[1] = requestAnimationFrame(() => {
          rafPairRef.current[1] = 0;
          setNoAnim(false);
        });
      });
    }
  }, [pos, n, cancelRafPair]);

  useEffect(() => {
    if (n < 2) return;
    if (pos !== 0 && pos !== n + 1) return;
    const t = setTimeout(() => {
      setNoAnim(true);
      setPos(pos === n + 1 ? 1 : n);
      cancelRafPair();
      rafPairRef.current[0] = requestAnimationFrame(() => {
        rafPairRef.current[0] = 0;
        rafPairRef.current[1] = requestAnimationFrame(() => {
          rafPairRef.current[1] = 0;
          setNoAnim(false);
        });
      });
    }, DUR.hero + 140);
    return () => clearTimeout(t);
  }, [pos, n, cancelRafPair]);

  // 列表条目变化（刷新/换库/换账号）时把轨道拉回真实首位，避免 pos 越界或沿用旧索引
  useEffect(() => {
    setPos(1);
  }, [itemsSig]);

  // 入场动画闸门：挂载后瞬间补 active，让首帧信息走 misty 同款上浮入场
  useEffect(() => {
    const t = setTimeout(() => setArmed(true), 80);
    return () => clearTimeout(t);
  }, []);

  // 8s 自动轮播（emby-crx 同款节奏；页面隐藏或切离首页时不切，避免回前台跳帧）
  // [lc-117] 依赖当前片（pos）而不是常驻 interval：手动点箭头后重新起算 8s，
  // 否则刚点过去就被自动轮播顶走，看着像「点了没反应」。
  useEffect(() => {
    if (n < 2 || !active) return;
    const t = setTimeout(() => {
      if (!document.hidden && active) go(1);
    }, 8000);
    return () => clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [n, pos, active]);

  // [lc-123-rev4] 顶栏自适应反色：把**当前这一张** hero 图的 URL 采样成 chrome 色上报。
  // 换片（pos 变）才重采；同一张图有 URL 级缓存（sampleChromeTone 内部）。采样失败 → "fallback"。
  const seq = n >= 2 ? [items[n - 1], ...items, items[0]] : items;
  const activeItem = seq[Math.min(pos, seq.length - 1)];
  const activeSrc = activeItem
    ? bds[activeItem.guid]
      ? imgUrl(bds[activeItem.guid], NAS_HERO_IMG_WIDTH)
      : visualReady && activeItem.poster
        ? imgUrl(activeItem.poster, NAS_HERO_IMG_WIDTH)
        : null
    : null;
  useEffect(() => {
    onActiveSrc?.(activeSrc);
  }, [activeSrc, onActiveSrc]);

  useEffect(() => {
    onActiveItem?.(activeItem ?? null);
  }, [activeItem, onActiveItem]);

  useEffect(() => {
    if (!onTone) return;
    if (!activeSrc) {
      onTone("auto"); // 这一张没有图（垫底色块）→ 交回默认色
      return;
    }
    let alive = true;
    sampleChromeTone(activeSrc).then((t) => {
      if (alive) onTone(t ?? "fallback");
    });
    return () => {
      alive = false;
    };
  }, [activeSrc, onTone]);

  if (n === 0) return null;
  const yearOf = (it: MediaItem) => String(it.release_date || it.air_date || "").slice(0, 4);

  return (
    <div
      className="mist-banner"
      onMouseMove={onBannerMove}
      onMouseLeave={() => setNear("")}
    >
      <div
        className={`mist-body${noAnim ? " no-anim" : ""}`}
        style={{ transform: `translateX(-${pos * 100}%)` }}
        onTransitionEnd={onTransEnd}
      >
        {seq.map((it, i) => {
          const bd = bds[it.guid];
          const meta = [
            yearOf(it),
            (it.type || "").toLowerCase() === "movie" ? "电影" : "剧集",
            it.vote_average && it.vote_average !== "0" ? `${it.vote_average}` : "",
          ]
            .filter(Boolean)
            .join(" · ");
          return (
            <div
              key={`${it.guid}#${i}`}
              // [lc-2138] `settled` = 已经切换过。CSS 用它把文案的起始延迟从 0
              // 切到「等海报就位」：首次加载没有横移，文字必须立刻出现。
              className={`mist-item ${i === pos && armed ? "active" : ""}${hasSlid ? " settled" : ""}`}
            >
              {bd ? (
                <img
                  className="mist-cover"
                  src={imgUrl(bd, NAS_HERO_IMG_WIDTH)}
                  alt={it.title}
                  draggable={false}
                  loading={i <= 1 ? "eager" : "lazy"}
                />
              ) : (
                <div
                  className="mist-cover mist-cover-fallback"
                  style={
                    visualReady && it.poster
                      ? { backgroundImage: `url(${imgUrl(it.poster, NAS_HERO_IMG_WIDTH)})` }
                      : undefined
                  }
                />
              )}
              <div className="mist-veil" />
              <div className="mist-info">
                <div className="mist-meta">{meta}</div>
                {logos[it.guid] ? (
                  <img
                    className="mist-logo"
                    src={imgUrl(logos[it.guid])}
                    alt={it.title}
                    draggable={false}
                    loading="lazy"
                  />
                ) : (
                  <h1>{it.title}</h1>
                )}
                <div>
                  <p>{it.overview || ""}</p>
                </div>
                <div className="mist-actions">
                  <button
                    className="mist-play"
                    disabled={playingGuid === it.guid}
                    onClick={() => {
                      if (onPlayHero) {
                        onPlayHero(it);
                      } else {
                        onPlay(buildHeroPlayTarget(it, resumeMap?.[it.guid]));
                      }
                    }}
                  >
                    <PlayGlyph size={15} />{" "}
                    {playingGuid === it.guid
                      ? "打开中…"
                      : resumeMap?.[it.guid]?.fromHistory
                        ? "继续播放"
                        : "开始播放"}
                  </button>
                  <button className="mist-more" onClick={() => onDetail(it)}>
                    MORE
                  </button>
                </div>
              </div>
            </div>
          );
        })}
      </div>
      {/* [lc-116] 左右切换箭头：默认完全透明；鼠标移到对应侧的"附近区域"
          （左右各约 22% 宽，最多 260px）才淡入 —— 用 mousemove 判断靠近哪一侧，
          而不是 hover 整个 banner（hero 占满一屏，那样等于一直显示）。
          [lc-117] 三个坑：
          1) onMouseDown 里 preventDefault —— 原生 button 按下会抢焦点，浏览器把焦点元素
             滚进视口会让整页上下窜一下（第二个「跳动」来源）。
          2) 事件用 go(-1)/go(+1)，取模实现首尾反向回绕（第一张往左 = 最后一张）。
          3) 不再用 pointer-events:none 门控可点性 —— 鼠标静止时 mousemove 不刷新 near，
             按钮可能停在「看得见但点不动」的状态；透明时点到也只是切页，无副作用。 */}
      {n > 1 && (
        <>
          <button
            type="button"
            className={`mist-nav mist-nav-prev${near === "prev" ? " is-on" : ""}`}
            title="上一张"
            aria-label="上一张"
            onMouseEnter={() => setNear("prev")}
            onMouseDown={(e) => e.preventDefault()}
            onClick={() => go(-1)}
          >
            ‹
          </button>
          <button
            type="button"
            className={`mist-nav mist-nav-next${near === "next" ? " is-on" : ""}`}
            title="下一张"
            aria-label="下一张"
            onMouseEnter={() => setNear("next")}
            onMouseDown={(e) => e.preventDefault()}
            onClick={() => go(1)}
          >
            ›
          </button>
        </>
      )}
    </div>
  );
}

/* ────────────────────────── 海报卡 ────────────────────────── */
