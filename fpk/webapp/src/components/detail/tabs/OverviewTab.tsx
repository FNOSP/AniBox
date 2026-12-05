/* [lc-1536] 从 DetailView 拆出的标签页（纯搬移，逻辑与注释未改动）。
   [lc-1567] 标签/简介从首屏移入本页（用户要求）：版面 = 标签 → 简介 → 剧照，
   同一容器（.dpanel-single）、节间浅横线分隔。 */
import { TmdbExtra } from "../TmdbExtra";
import { BgmDetailSection } from "../BgmDetailSection";
import { PolarisArtwork, type ImagePools } from "../polaris/PolarisArtwork";
import type { ArtworkRole } from "../../../lib/detailArtwork";
import type { BgmDetailMeta } from "../bgmMeta";
import { BgmTag } from "../../../types";

export type ClassicArtworkConfig = {
  pools: ImagePools;
  picks: Partial<Record<ArtworkRole, string>>;
  pickedSources?: Partial<Record<ArtworkRole, string>>;
  defaults: Partial<Record<ArtworkRole, string>>;
  onSave: (role: ArtworkRole, src: string | null) => Promise<string>;
  onApplied?: (role: ArtworkRole, localPath: string | null) => void;
};

type Props = {
  bgmTags: BgmTag[];
  bgmMeta?: BgmDetailMeta | null;
  bgmCounts?: Record<string, number> | null;
  showBgmHistogram?: boolean;
  bgmIsAnime?: boolean;
  bgmMatchBusy?: boolean;
  bgmMatchErr?: string;
  onRetryBgm?: () => void;
  onRematchBgm?: () => void;
  overview: string;
  setZoom: (u: string) => void;
  tmdb: Record<string, unknown> | null;
  tmdbDone: boolean;
  /** [lc-1655] 是否渲染剧照块（TmdbExtra / 骨架 / 空态）。电影页传 false（剧照改全屏轮播），默认 true。 */
  showStills?: boolean;
  /** 旧版详情页艺术图模块配置：传入时渲染艺术图选择器（海报/剧照/Logo + 设为默认），替代单一剧照横排 */
  artwork?: ClassicArtworkConfig;
};
export function OverviewTab({
  bgmTags,
  bgmMeta = null,
  bgmCounts = null,
  showBgmHistogram = false,
  bgmIsAnime = false,
  bgmMatchBusy = false,
  bgmMatchErr = "",
  onRetryBgm,
  onRematchBgm,
  overview,
  setZoom,
  tmdb,
  tmdbDone,
  showStills = true,
  artwork,
}: Props) {
  return (
    <>
      {/* [lc-1420] `.dpanel-single`：本页所有节包进**一个**容器、节间用浅横线分隔（用户要求）。 */}
      <div className="dpanel dpanel-single">
        {/* [lc-1567] 标签（Bangumi tags 优先 / TMDB genres 兜底）：原「首屏标签框」原样移入 */}
        {bgmTags.length > 0 && (
          <div className="tmdb-sec">
            <div className="tmdb-sec-t">标签</div>
            <div className="dv2-itags">
              {bgmTags.slice(0, 14).map((t, i) => (
                <span key={`${t.name}-${i}`} className="dtag" title={t.count ? `${t.count} 人标记` : ""}>
                  <span>{t.name}</span>
                  {Number(t.count ?? 0) > 0 && (
                    <span className="dtag-cnt">{Number(t.count).toLocaleString("zh-CN")}</span>
                  )}
                </span>
              ))}
            </div>
          </div>
        )}
        {/* [lc-2127] 简介**默认完全展示**，不再截断/不再有「展开」按钮（用户要求去掉收起）。
            长简介直接把这一节撑开即可 —— 标签页内容区（.dv2-body）本来就是滚动视口，
            内容变高只是多滚一点，不会顶坏版式。故 longIntro / introFull / onExpand 三个
            props 与「展开」弹窗一并移除（DetailView 侧同步清理）。 */}
        {overview && (
          <div className="tmdb-sec">
            <div className="tmdb-sec-t">简介</div>
            <div className="dv2-isum">
              <p className="dfold">{overview}</p>
            </div>
          </div>
        )}
        {/* 检测到有效的 Bangumi 详情数据时展开制作班底/原名别名/收藏统计；动画暂未命中时提供重试与手动匹配 */}
        <BgmDetailSection
          meta={bgmMeta}
          ratingCounts={bgmCounts}
          showHistogram={showBgmHistogram}
          isAnime={bgmIsAnime}
          busy={bgmMatchBusy}
          error={bgmMatchErr}
          onRetry={onRetryBgm}
          onRematch={onRematchBgm}
        />
        {/* 旧版详情页接入艺术图模块（海报/剧照/Logo 切换、全屏预览与设为默认）。
            传入 artwork 时优先使用艺术图模块；未传入时保留原有剧照横排兼容。 */}
        {artwork ? (
          <div className="tmdb-sec">
            <PolarisArtwork
              pools={artwork.pools}
              picks={artwork.picks}
              pickedSources={artwork.pickedSources}
              defaults={artwork.defaults}
              onSave={artwork.onSave}
              onApplied={artwork.onApplied}
              loading={!tmdbDone}
              variant="classic"
            />
          </div>
        ) : (
          <>
            {showStills && !tmdb && !tmdbDone && (
              <div className="tmdb-sec">
                <div className="dsk dsk-sec-t" />
                <div className="dsk-still-row">
                  {[0, 1, 2, 3].map((i) => (
                    <div key={i} className="dsk dsk-dstill" />
                  ))}
                </div>
              </div>
            )}
            {showStills && tmdb && <TmdbExtra tmdb={tmdb} onZoom={setZoom} />}
            {showStills && !tmdb && tmdbDone && <div className="empty">暂无剧照</div>}
          </>
        )}
      </div>
    </>
  );
}
