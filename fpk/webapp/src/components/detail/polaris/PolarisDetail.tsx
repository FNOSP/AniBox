/* [lc-2396] Polaris 详情页主容器（+ 底部玻璃控制台）
 *
 * 逐条对照 `Polaris Player 5.2.8 / web/index.html:1570-1920` 与 `web/styles/main.css`：
 *
 *  覆盖层（5046）
 *   · `.pw-detail-overlay`  position absolute inset 0、background #000、overflow hidden
 *   · `.active`             pwPageEnter 1.31s cb(.32,.72,0,1)（只淡入）
 *  背景（5076）
 *   · `.pw-detail-backdrop-fixed` inset 0、z-index 0、pointer-events none、contain layout paint style
 *   · `.pw-detail-backdrop-img`   object-fit cover、初始 scale(1.1) + opacity 0；
 *                                 `.is-loaded` → opacity .82 + saturate(1.08) contrast(1.03)
 *                                 + ken-burns 40s ease-in-out infinite alternate
 *   · ken-burns 关键帧           scale 1.10→1.12、translate 0→(-1.5%, -1%)
 *   · 滚动时暂停                 `.is-detail-scrolling .pw-detail-backdrop-img { animation-play-state: paused }`
 *   · `.pw-detail-backdrop-gradient` **十段**渐变（40% 前全透明，50%→100% 八档到 #0a0a0e 实色）—— 5110
 *  返回（5130）
 *   · `.pw-detail-close`  44~54 × 40、radius 999、bg rgba(0,0,0,.16) + blur(20px) saturate(110%)；
 *                         hover 整体反白、图标 svg 20px stroke 4、translateX(-3.5%) 光学居中
 *  滚动容器（5187）
 *   · `.pw-detail-scroll-container` inset 0、overflow-y auto、scroll-behavior smooth、
 *                                   padding-bottom 100px、滚动条 display:none
 *  控制台（6395）
 *   · `.pw-detail-console-section`  padding 40px 80px
 *   · `::before`  底色 rgba(10,10,14,.55) + feTurbulence 噪点(alpha .015, 128×128) +
 *                 blur(24px) saturate(180%) brightness(.85) + **19 段** mask 渐入
 *   · `stair1` 100px blur(2px)  / `stair2` 140px blur(5px) / `::after` 180px blur(10px)
 *                 —— 三级渐进模糊（不做一次大模糊）
 *   · `.pw-detail-console-inner` 入场 pwDetailFadeUp 1.2s cb(.19,1,.22,1) **延迟 .6s**
 *
 * 与 AniBox 外壳的适配（本版必须处理，Polaris 没有这些前提）：
 *   AniBox 有 40px 悬浮标题栏 + 侧栏浮层，所以 overlay 用 absolute 铺满 .view-pane，
 *   返回键 top 让开标题栏（54px）；其余数值一律照抄。
 */
import { useCallback, useEffect, useRef, useState } from "react";
import { PolarisHero } from "./PolarisHero";
import { PolarisEpisodes } from "./PolarisEpisodes";
import { PolarisVersions } from "./PolarisVersions";
import { PolarisSpecs } from "./PolarisSpecs";
import { PolarisCast, PolarisRecommendations } from "./PolarisRails";
import { PolarisArtwork } from "./PolarisArtwork";
import { PolarisBgmPanel } from "./PolarisBgmPanel";
import { useDanmakuSummary } from "./useDanmakuSummary";
import type { PolarisModel } from "./model";

export function PolarisDetail({
  m,
}: {
  m: PolarisModel;
}) {
  /** 背景图无缝加载与预解码切换：
   *    · 首图进入：保持 `opacity: 0` 直到解码完成，再加 `.is-loaded` 淡入（避免未就绪闪烁，
   *      并用 ref 回调检查 `el.complete` 兜住磁盘缓存极快命中的竞态）；
   *    · 换图（慢网兜底后升级或用户手动切换艺术图偏好）：已显示的 `shownSrc` 留在底层垫底，
   *      新图 `m.backdrop` 在上层静默预解码完成后再原子接棒，全程零闪黑。 */
  const [shownEntry, setShownEntry] = useState<{ guid: string; src: string }>({
    guid: m.base.guid,
    src: "",
  });
  const shownSrc = shownEntry.guid === m.base.guid ? shownEntry.src : "";
  const visibleSrc = m.backdrop ? shownSrc : "";
  const bgLoaded = !!m.backdrop && shownSrc === m.backdrop;
  const incomingSrc = m.backdrop && m.backdrop !== shownSrc ? m.backdrop : "";
  const incomingRefCb = useCallback(
    (el: HTMLImageElement | null) => {
      if (!el || !incomingSrc) return;
      if (el.complete && el.naturalWidth > 0) {
        setShownEntry({ guid: m.base.guid, src: incomingSrc });
      }
    },
    [incomingSrc, m.base.guid],
  );

  /** 滚动时暂停 Ken Burns（Polaris `.is-detail-scrolling`）：省 GPU，也避免 transform 与滚动合成打架 */
  const [scrolling, setScrolling] = useState(false);
  const scrollTimer = useRef<number | null>(null);
  const onScroll = () => {
    setScrolling(true);
    if (scrollTimer.current) window.clearTimeout(scrollTimer.current);
    scrollTimer.current = window.setTimeout(() => setScrolling(false), 160);
  };
  useEffect(
    () => () => {
      if (scrollTimer.current) window.clearTimeout(scrollTimer.current);
    },
    [],
  );

  /** 首屏让位常量：Polaris 是裁 180px（min-height: calc(100vh - 180px)），
   *  它没有顶栏。我们顶部有 40px 悬浮标题栏，所以换成 var(--pdt-hero-offset) 由 CSS 叠加。 */
  const selectedVersion =
    m.versions.find((v) => v.media_guid === m.selectedMediaGuid) ?? m.versions[0] ?? null;

  const danmaku = useDanmakuSummary(m, !!selectedVersion);

  return (
    <div
      className={`pdt${scrolling ? " is-scrolling" : ""}`}
      /* [lc-2396] 诊断用：背景大图有三种状态，截图/日志一眼能分清是哪一种，
         不必再猜「到底是没数据还是没加载」：
           no-src = backdrop 为空串（TMDB 与飞牛都没有横图）
           loading = 有 src 但还没 onLoad
           loaded  = 已加 .is-loaded（opacity .82 可见） */
      data-bg={!m.backdrop ? "no-src" : bgLoaded ? "loaded" : "loading"}
    >
      {/* ── 背景层：固定不滚（inset 0 + position absolute），Ken Burns 呼吸 —— */}
      <div className="pdt-backdrop" aria-hidden="true">
        {visibleSrc && (
          <img
            key={visibleSrc}
            className="pdt-backdrop-img is-loaded"
            src={visibleSrc}
            alt=""
            decoding="async"
            draggable={false}
          />
        )}
        {incomingSrc && (
          <img
            key={incomingSrc}
            className="pdt-backdrop-img"
            ref={incomingRefCb}
            src={incomingSrc}
            alt=""
            decoding="async"
            onLoad={() => setShownEntry({ guid: m.base.guid, src: incomingSrc })}
            onError={() => {
              if (!shownSrc) setShownEntry({ guid: m.base.guid, src: "" });
            }}
            draggable={false}
          />
        )}
        <div className="pdt-backdrop-gradient" />
      </div>

      {/* ── 返回胶囊：Polaris 的 .pw-detail-close（‹ + hover 反白） ── */}
      <button className="pdt-close" onClick={m.onBack} title="返回上一页" aria-label="返回上一页">
        <svg viewBox="0 0 24 24" aria-hidden="true">
          <polyline points="15 6 9 12 15 18" fill="none" stroke="currentColor" strokeWidth="4" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      </button>

      {/* ── 滚动容器：隐藏滚动条、底部 100px 气口 ── */}
      <div className="pdt-scroll" onScroll={onScroll}>
        <PolarisHero m={m} />

        {/* ── 玻璃控制台：三级渐进模糊 + 噪点 + 19 段遮罩（全部在 CSS 里照抄） ── */}
        <section className="pdt-console">
          <div className="pdt-glass-stair1" aria-hidden="true" />
          <div className="pdt-glass-stair2" aria-hidden="true" />

          <div className="pdt-console-inner">
            {/* 在线源面板（无本地资源的发现页条目自动展示；库内条目通过首屏在线源按钮切换） */}
            {(m.onlineMode || m.noFnOS) && m.onlineSlot ? (
              m.onlineSlot
            ) : m.noFnOS && !m.webrsOn ? (
              <div className="pdt-ol">
                <div className="pdt-ol-alert auth">
                  <span>当前作品未入库，可在「设置 → 在线源引擎」开启在线资源搜索</span>
                  {m.onOpenWebrsSettings && (
                    <button
                      type="button"
                      className="pdt-ol-cta"
                      onClick={m.onOpenWebrsSettings}
                    >
                      前往开启
                    </button>
                  )}
                </div>
              </div>
            ) : (
              <>
                {/* 版本条（原 Polaris 的「版本选择」+ 资源卡横排；这里放 video_streams）
                    [lc-2408] 不再传 filePath —— 选集上方那条路径已删（下方资源详情已有） */}
                <PolarisVersions
                  versions={m.versions}
                  selected={m.selectedMediaGuid}
                  onSelect={(mg) => m.onVersionChange(mg)}
                />

                {/* 剧集横排（剧集限定） */}
                <PolarisEpisodes m={m} />

                {/* [lc-2406] 技术规格网格（4 项媒体信息 + 弹幕三源卡片）+ 下方资源详情行 */}
                <PolarisSpecs
                  version={selectedVersion}
                  specs={m.specs}
                  filePath={m.filePath}
                  danmaku={danmaku}
                  loading={Boolean(m.specsLoading)}
                />
              </>
            )}

            {/* 剧照横排 */}
            {/* [lc-2417] 剧照横排升级为「艺术图」选择器（照 WWPlayer 1.3.20）：
                三段分类（海报/剧照/Logo）+ 横排 + 点图全屏 + 设为默认/恢复默认 */}
            <PolarisArtwork
              pools={m.imagePools}
              picks={m.artworkPicks}
              pickedSources={m.artworkSources}
              defaults={m.artworkDefaults}
              onSave={m.onSaveArtwork}
              onApplied={m.onArtworkApplied}
              loading={m.tmdbDone === false}
            />

            {/* 主演横排 */}
            <PolarisCast
              cast={m.cast}
              loading={m.tmdbDone === false}
              onOpenPerson={
                m.onOpenPerson
                  ? (c) =>
                      m.onOpenPerson?.({
                        source: "tmdb",
                        id: Number(c.id ?? 0),
                        name: String(c.name ?? ""),
                        profile: c.profile ? String(c.profile) : undefined,
                      })
                  : undefined
              }
            />

            {/* Bangumi 扩展资料（有 BGM 收录时完整呈现；动画未命中时提供轻量重试/手动匹配入口） */}
            <PolarisBgmPanel
              meta={m.bgmMeta ?? null}
              ratingCounts={m.bgmCounts ?? null}
              tags={m.tags}
              isAnime={m.bgmIsAnime}
              busy={m.bgmMatchBusy}
              error={m.bgmMatchErr}
              onRetry={m.onRetryBgm}
              onRematch={m.onRematchBgm}
            />

            {/* 详情标签页（角色/评论/吐槽/关联/讨论）—— 新版暗色玻璃适配，无内容时不占空壳 */}
            {(m.tabsNav || m.tabsBody) && (
              <section className="pdt-tabs">
                {m.tabsNav}
                {m.tabsBody}
              </section>
            )}

            {/* 相关推荐（Polaris 的 .pw-detail-more-content 区 → 这里用 TMDB 推荐） */}
            <PolarisRecommendations
              items={m.recommendations}
              loading={m.tmdbDone === false}
              onOpen={
                m.onOpenTmdb
                  ? (r) => m.onOpenTmdb?.(r.tmdbId, r.title, r.year, m.isSeries ? "tv" : "movie")
                  : undefined
              }
            />
          </div>
        </section>
      </div>
    </div>
  );
}
