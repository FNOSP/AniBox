/* [lc-2396] Polaris 详情页的入参模型（纯数据描述，不含任何请求）。
 *
 * 为什么要单独立一个 model：
 *   `DetailView.tsx` 里所有取数/状态都在顶层（季、集、版本、BGM、TMDB、进度…），
 *   Polaris 版式只是**换一套渲染**，绝不能自己再发一遍请求（会双倍打 NAS，
 *   也会出现「两个版式看到的进度不一样」）。所以这里只声明"要画什么"，
 *   由 DetailView 用已有派生值组装，组件本身保持无副作用。
 *
 * 与 `MovieHeroEditorial` 的分工完全一样（它也是纯展示）：
 *   切换版式不丢数据、不额外请求，只换 DOM 结构与类名。
 */
import type { ReactNode } from "react";
import type {
  BgmTag,
  Episode,
  MediaItem,
  MediaSpecs,
  MediaVersion,
  PersonTarget,
  Season,
  TmdbCreditPerson,
} from "../../../types";
import type { TmdbRecommendation } from "../tabs/RelatedTab";
import type { BgmDetailMeta } from "../bgmMeta";
import type { ImagePools } from "./PolarisArtwork";
import type { ArtworkRole } from "../../../lib/detailArtwork";

/** 一部作品在 Polaris 版式下需要的全部展示数据。 */
export type PolarisModel = {
  /* ── 条目基本信息 ── */
  base: MediaItem;
  /** 解析后的 TMDB ID（覆盖未入库占位与已入库 trim_id 匹配） */
  tmdbId?: number;
  /** 解析后的 Bangumi 条目 ID 与封面（详情页一键添加到追剧日历时同步 BGM「在看」） */
  bgmSubjectId?: number;
  bgmCover?: string;
  title: string;
  originalTitle: string;
  isSeries: boolean;
  isMovie: boolean;
  /** 发现页占位条目（无飞牛 guid）：没有本地资源，播放入口要让位给在线搜索 */
  noFnOS: boolean;

  /* ── 首屏视觉 ── */
  /** 满屏背景图（已是完整 URL；空则纯黑） */
  backdrop: string;
  /** 竖版海报（首屏不渲染海报卡 —— Polaris 5.2.8 的 poster-container-3d 是 display:none，
   *  只在剧集卡/相关推荐的图上用到） */
  poster: string;
  /** 标题 Logo（TMDB images.logos；空则用文字标题）。两版用于深浅主题。 */
  logoLight: string;
  logoDark: string;
  rating: number | null;
  ratingSource?: "bgm" | "tmdb" | "none";
  bgmRank?: number | null;
  bgmPlatform?: string;
  votes: number;
  year: string;
  runtimeMin: number;
  genres: string[];
  overview: string;
  /** 首播/上映日期（YYYY-MM-DD，可空） */
  releaseDate: string;

  /* ── 剧集（isSeries 时有效）── */
  seasons: Season[];
  seasonIdx: number;
  episodes: Episode[];
  epsLoading: boolean;
  /** 换季（Polaris 的季选择胶囊） */
  onSeasonChange: (idx: number) => void;
  /** 当前季的集数合计（「已入库 N / M 集」的 M） */
  seasonLibraryTotal: number;
  seriesFinished: boolean;
  lastAir: string;
  seasonEpInfo: { text: string; title: string } | null;

  /* ── 播放与选集 ── */
  playing: boolean;
  playingGuid: string | null;
  /** 首屏播放药丸（剧集=续播目标集 / 电影=条目本身） */
  onPlay: () => void;
  /** 点某一集（含多版本选择器链路） */
  onPlayEpisode: (guid: string) => void;
  /** 续播目标集（用于按钮副标题「第 3 集 12:34」与卡片「正在看」标） */
  resumeTarget: Episode | null;
  resumePct: number;
  /** 已看判定（含手动覆盖/localWatched，与经典版同一口径） */
  isEpSeen: (ep: Episode) => boolean;
  /** 手动切换某集「已看」 */
  onToggleEpWatched: (ep: Episode, current: boolean) => void;
  /** 单集是否已收藏 */
  isEpFav?: (ep: Episode) => boolean;
  /** 手动切换某集「收藏」 */
  onToggleEpFav?: (ep: Episode, num: number) => void;
  /** 单集缩略图（含 TMDB 剧照兜底链，DetailView 已算好） */
  epThumb: (ep: Episode, num: number) => string;
  /** 单集简介（飞牛 ep.overview → Bangumi 该集 desc 兜底，DetailView 已按集号对齐算好）。
   *  卡片图下方标题下面的那一段，空则整段不渲染。 */
  epDesc: (ep: Episode, num: number) => string;

  /* ── 版本 ── */
  versions: MediaVersion[];
  versionsGuid: string;
  selectedMediaGuid: string;
  onVersionChange: (mediaGuid: string) => void;
  /** 当前选中版本的完整路径（空则不渲染该行） */
  filePath: string;
  /** 当前版本的技术规格（音频流/字幕数/容器） */
  specs: MediaSpecs | null;
  /** 本地版本/技术规格是否正在加载中（用于展示规格区骨架屏） */
  specsLoading?: boolean;
  /** TMDB 扩展详情（艺术图/演职员/推荐）是否已完成加载 */
  tmdbDone?: boolean;

  /* ── 次级内容 ── */
  /** [lc-2417] 艺术图选择器的三套候选池（TMDB file_path，前端自己拼 size）。
   *  artPool = images.backdrops（「剧照」那一栏用）、posterPool = images.posters、
   *  logoPool = images.logos（带 lang）。三者都按面积降序，后端已排好。 */
  imagePools: ImagePools;
  /** [lc-2417] 已存图片偏好：role → 本地文件绝对路径（空 = 用默认） */
  artworkPicks: Partial<Record<ArtworkRole, string>>;
  /** 已存偏好对应的 TMDB 源路径：role → TMDB file_path（用于列表去重） */
  artworkSources?: Partial<Record<ArtworkRole, string>>;
  /** [lc-2417] 未设偏好时各角色"默认展示"的那张（用于高亮当前生效项） */
  artworkDefaults: Partial<Record<ArtworkRole, string>>;
  /** [lc-2417] 设为偏好 / 恢复默认。null → 恢复默认 */
  /** [lc-2419] 返回**保存后的本地文件路径**（恢复默认时为空串）。
      调用方必须用这个返回值去更新展示 —— 不能拿 src（那是 TMDB 路径，
      `/abc.jpg` 直接当 <img src> 会解析成应用自身地址 → 裂图）。 */
  onSaveArtwork: (role: ArtworkRole, src: string | null) => Promise<string>;
  /** [lc-2417] 偏好变化后通知父级（父级据此换背景 / 海报 / Logo） */
  onArtworkApplied?: (role: ArtworkRole, path: string | null) => void;
  cast: TmdbCreditPerson[];
  /** 主创（导演/编剧/音乐…） */
  crew: TmdbCreditPerson[];
  /** TMDB 相似推荐（关联区的卡片来源） */
  recommendations: TmdbRecommendation[];
  /** Bangumi 主题标签 */
  tags: BgmTag[];
  /** Bangumi 扩展资料（平台/话数/制作班底/别名/收藏统计/外链） */
  bgmMeta?: BgmDetailMeta | null;
  /** Bangumi 1–10 分评分分布 */
  bgmCounts?: Record<string, number> | null;
  /** 当前条目是否判定为动画（用于未命中时提供轻量级重试/手动匹配入口） */
  bgmIsAnime?: boolean;
  /** Bangumi 自动匹配进行中 */
  bgmMatchBusy?: boolean;
  /** Bangumi 自动匹配失败信息 */
  bgmMatchErr?: string;
  /** 重新发起 Bangumi 自动匹配 */
  onRetryBgm?: () => void;
  /** 手动纠正 Bangumi 匹配弹窗入口 */
  onRematchBgm?: () => void;

  /* ── 标签页（沿用 DetailView 的七个面板，不重写）── */
  tabsNav: ReactNode;
  tabsBody: ReactNode;
  activeTab: string;

  /* ── 回调 ── */
  onBack: () => void;
  onOpenPerson?: (t: PersonTarget) => void;
  onOpenTmdb?: (tmdbId: number, title: string, year: string, mediaType: "tv" | "movie") => void;
  /** 条目级元数据操作（编辑 / 手动匹配 / 解除匹配 / 刷新） */
  onMeta?: () => void;
  /** 单集元数据操作（支持指定打开手动匹配或编辑信息页签） */
  onEpMeta?: (ep: Episode, num: number, initialTab?: "match" | "edit") => void;
  /** 单集管理版本 */
  onEpManageVersions?: (ep: Episode, num: number) => void;
  /** 单集解除匹配影片 */
  onEpUnscrap?: (ep: Episode, num: number) => void;
  /** 单集刷新元数据 */
  onEpRefreshMeta?: (ep: Episode, num: number) => void;
  /** 单集删除 */
  onEpDelete?: (ep: Episode, num: number) => void;
  /** 下载字幕 */
  onSubtitle?: () => void;
  /** 在线资源搜索是否已开启（对应设置 → 在线源引擎开关） */
  webrsOn?: boolean;
  /** 当前是否处于在线源切换视图（库内条目点首屏地球图标切入） */
  onlineMode?: boolean;
  /** 切换「本地选集 ↔ 在线源搜索」 */
  onToggleOnline?: () => void;
  /** 直达设置 → 在线源引擎 */
  onOpenWebrsSettings?: () => void;
  /** 影院版式在线资源面板插槽（PolarisOnlinePanel） */
  onlineSlot?: ReactNode;
  /** 收藏按钮的条目信息 */
  favItem: Record<string, unknown> | null;
};
