/* [lc-1535] 从 App.tsx 拆出（纯搬移，逻辑与注释未改动）。 */

// [mesh-bg] 配色预设 id：类型放在组件模块里（含预设色表），这里只做引用，避免两处定义漂移
import type { MeshPresetId } from "./components/background/palette";


export type Config = {
  server: string;
  username: string;
  token: string;
  password: string;
  /** [访问码] fnOS 网关「应用访问码」：留空表示服务器未开启门禁 */
  access_code?: string;
  auto_login: boolean;
  mpv_path: string;
  proxy_path: string;
  nas_proxy_enabled: boolean;
  /** [lc-128] 图片/演员表落盘缓存上限（MB；0 = 不限）。设置面板「缓存」一栏读写。 */
  cache_limit_mb: number;
  /** [lc-1630] Bangumi 访问令牌（敏感，仅用于本地恢复；不展示） */
  bgm_token?: string;
  /** [lc-1630] 上次绑定成功的 Bangumi 账号名（缓存展示用） */
  bgm_username?: string;
  /** [lc-1630] 记住上次账号：下次启动自动恢复 */
  bgm_remember?: boolean;
  /** 弹幕引擎：固定 `"rust"`（已全面移除 Node.js 运行时）。与 Rust 侧 `danmu_engine` 同名 */
  danmu_engine?: string;
};

/**
 * [lc-1630] Bangumi 账号状态（`bgm_account_status` / `bgm_account_bind` /
 * `bgm_account_set_remember` 的统一返回结构）。
 *
 * 关键：`bound` 是"是否已绑定"的唯一依据；`verified` 只表示"本次网络校验是否成功"。
 * 网络/镜像失败时可能是 `bound=true, verified=false`，**不得**据此显示为未连接。
 */
export type BgmAccountState = {
  bound: boolean;
  /** 本次网络校验是否成功（缺省视为 true，兼容旧后端） */
  verified?: boolean;
  /** 本次校验拿到的账号名（可能为空，展示时回退缓存） */
  username?: string;
  /** 校验失败时的错误说明（仅提示用） */
  error?: string;
  /** 是否记住此账号（下次启动自动恢复） */
  remember?: boolean;
};


export type Lib = {
  guid: string;
  title: string;
  category: string;
  posters?: string[];
  /** [library-cover] 库自带的横图（部分 fnOS 版本 mediadb/list 会返回；形态可能是字符串或数组） */
  backdrops?: unknown;
};

/** item/list（分页查询）返回的条目，snake_case */

export type MediaItem = {
  guid: string;
  title: string;
  tv_title?: string;
  type?: string;
  poster?: string;
  poster_width?: number;
  poster_height?: number;
  is_favorite?: number;
  watched?: number;
  vote_average?: string;
  release_date?: string;
  overview?: string;
  season_number?: number;
  episode_number?: number;
  ts?: number;
  duration?: number;
  air_date?: string;
  /** [lc-1713] item/list 的剧集/季元数据（媒体库卡片聚合展示用；部分条目缺省）
   *  [lc-1726] 展示只认实际入库口径：优先 local_*，缺失才回退 number_*。 */
  number_of_episodes?: number;
  number_of_seasons?: number;
  local_number_of_episodes?: number;
  local_number_of_seasons?: number;
  /** [lc-2390] 飞牛自带的制作状态（实测「Returning Series / Ended / Released」，
   *  与 TMDB 同名同值）。首页 hero 标签行用它判「连载中 / 已完结」——
   *  **比 TMDB 那份更新**：实测某番 TMDB 只到 S1E2，飞牛库里已有 7 集。 */
  status?: string;
  /** [lc-1713] 入库时间（秒级时间戳或日期串），媒体库卡片「最近更新」用 */
  create_time?: number | string;
  media_stream?: unknown;
  /** [lc-1444] 发现页条目自带的 TMDB id（无飞牛 guid 时用它直连 TMDB 定位） */
  tmdb_id?: number;
  /** [lc-1444] 已知的 Bangumi subject id（发现页右栏新番表条目自带）：详情页直连，免标题匹配 */
  bgm_id?: number;
  /** [lc-1720] 本地元数据覆盖用的剧 guid（部分接口把剧 guid 放在这些字段里） */
  series_guid?: string;
  parent_guid?: string;
  /** [lc-1720] 后端覆盖后给集/季条目补的剧级字段（前端可选使用） */
  series_poster?: string;
  series_rating?: number;
  /** 飞牛已匹配刮削标识（非空表示已匹配，决定是否显示「解除匹配影片」） */
  trim_id?: string;
};

/** [lc-1725] 全局聚合搜索：后端 search_items 归一后的单条结果。
 *  `item` 是飞牛原始条目（MediaItem），进详情页直接复用；其余字段供下拉列表展示。 */
export type SearchResultItem = {
  guid: string;
  title: string;
  /** 飞牛类型：Movie / TV / LiveChannel / Person / Video / Episode / Season … */
  type: string;
  poster: string;
  /** 从 release_date/first_air_date 提取的 4 位年份；缺失为空串 */
  year: string;
  /** vote_average 原值（字符串，如 "8.5"）；缺失为空串 */
  rating: string;
  episodes: number | null;
  seasons: number | null;
  /** 人物结果的作品数（number_of_item）；非人物为 null */
  works: number | null;
  overview: string;
  item: MediaItem;
};

export type SearchResponse = {
  list: SearchResultItem[];
  total: number;
  query: string;
  category?: string | null;
  page?: number;
};

/** play/list（继续观看）返回的条目，camelCase 为主，读取时做双格式兼容 */

export type PlayItem = Record<string, unknown>;

/** episode/list 返回的剧集，PlayListItem 形状（snake_case） */

export type Episode = {
  guid: string;
  title: string;
  episode_number?: number;
  season_number?: number;
  poster?: string;
  ts?: number;
  duration?: number;
  air_date?: string;
  watched?: number;
  is_favorite?: number;
  trim_id?: string;
  /** item/{guid} 详情回填（原版剧集行有单集简介） */
  overview?: string;
  /** media_stream.resolutions[0] 去 p 尾（如 1080），原版标题旁的清晰度小徽标 */
  quality?: string;
  media_stream?: { resolutions?: string[] } | null;
};

/**
 * [版本] 同一剧/集的多版本（多文件）—— 对应飞牛 `GET /v/api/v1/stream/list/{guid}`
 * 的 `video_streams[]`（照抄 FlyNarwhal `VideoStream`）。
 *
 * 飞牛服务端把「同一剧集的两个版本」归到同一个 item 下，每个媒体文件一条视频流，
 * `media_guid` 不同；客户端以 `video_streams.length > 1` 判定多版本。
 */
export type MediaVersion = {
  media_guid: string;
  /** [版本文案] 上游 `files[].file_name`（按 media_guid 匹配）；含分辨率/编码/集号/来源，
   *  是云端 / STRM 条目唯一可区分的文案来源。仅文件名，不含 NAS 路径。 */
  file_name?: string;
  title?: string;
  /** 分辨率（如 1080 / 2160；展示时 toUpperCase） */
  resolution_type?: string;
  /** 色域（如 SDR / HDR / DolbyVision；DolbyVision 显示「杜比视界」） */
  color_range_type?: string;
  codec_name?: string;
  codec_type?: string;
  width?: number;
  height?: number;
  bit_depth?: number;
  dv_profile?: number;
  bps?: number;
  duration?: number;
  is_bluray?: boolean;
  /** 占位视频流（STRM 等，ext1 == -1） */
  is_not_exist?: boolean;
  /** [lc-2246] 文件体积（字节；0 = 上游没给）。版本卡显示「大小」用。 */
  file_size?: number;
  /** [lc-2273] 文件完整路径（上游没给就是空串）。editorial 详情页「文件位置」行用。 */
  file_path?: string;
  /* ── [lc-2396] Polaris 详情页「技术规格」区（纯追加；上游没给就是空/0，前端显示「—」）── */
  /** 视频编码 profile（如 High / Main 10） */
  profile?: string;
  /** 基色（如 bt709 / bt2020） */
  color_primaries?: string;
  /** 色彩空间（如 bt709 / bt2020nc） */
  color_space?: string;
  /** 转移特性（如 smpte2084 / arib-std-b67） */
  color_transfer?: string;
  /** 色彩范围（如 tv / pc） */
  color_range?: string;
  /** 帧率（已折算成数字；0 = 上游没给） */
  frame_rate?: number;
};

/** [lc-2396] `get_media_versions` 的附加规格信息（与 versions 同一次 stream/list 响应，
 *  不额外发请求）：Polaris 详情页「技术规格」4 列网格 + 展开区用它。 */
export type MediaSpecs = {
  audio_streams?: {
    guid?: string;
    codec_name?: string;
    language?: string;
    title?: string;
    /** 声道数（上游 channels） */
    channels?: number;
    /** 码率（bps） */
    bit_rate?: number;
    /** 采样率（Hz） */
    sample_rate?: number;
    is_default?: number;
  }[];
  /** play/info 记住的音频轨 guid（前端优先选它，其次第一条） */
  selected_audio_guid?: string;
  /** 字幕流条数 */
  subtitle_count?: number;
  /** 容器格式（如 MKV / MP4；取不到为空串） */
  container?: string;
};

/** 详情页技术规格区：单条弹幕源摘要（自建源 / B站 / 弹弹play）。 */
export type DanmakuSourceSummary = {
  id: "danmu_api" | "bilibili" | "dandanplay" | string;
  label: string;
  status: "hit" | "mapped" | "ready" | "miss" | "disabled" | "error" | string;
  count: number | null;
  detail: string;
};

/** 详情页技术规格区：当前分集弹幕三源数据摘要。 */
export type DanmakuSummary = {
  totalCount: number;
  hitSources: number;
  readySources: number;
  episodeLabel: string;
  sources: DanmakuSourceSummary[];
  extraCount: number;
  biliLoggedIn?: boolean | null;
};


export type Season = {
  guid: string;
  title: string;
  season_number?: number;
  number_of_episodes?: number;
  /** [lc-1727] 飞牛 `season/list` 返回的季级元数据：详情页切季时用于刷新头部
   *  （简介 / 封面 / 评分 / 首播日期）。`number_of_episodes` 常为 0，
   *  实际入库集数看 `local_number_of_episodes`。 */
  tv_title?: string;
  overview?: string;
  poster?: string;
  vote_average?: string | number;
  release_date?: string;
  air_date?: string;
  local_number_of_episodes?: number;
  local_number_of_seasons?: number;
  trim_id?: string;
  imdb_id?: string;
};

/** [lc-119] Bangumi 匹配结果（src-tauri/src/bgm.rs::bgm_match；全线走自建镜像） */

export type BgmMatch = {
  subject_id: number;
  name?: string;
  name_cn?: string;
  date?: string;
  score?: number | null;
  rank?: number | null;
  images?: Record<string, string> | null;
  matched_by?: string;
};

/** [lc-1412] Bangumi 评论（长影评）：/p1/subjects/{id}/reviews。
 *  与「吐槽」是两套数据：吐槽是短评（/comments），评论是长影评（/reviews）。
 *  封面在 entry.icon（**多数是 no_photo.png 占位图**，前端碰到要退成图标，不显示灰块）；
 *  entry.summary 是上游已截断的摘要；entry.replies 是回复数。 */

export type BgmReview = {
  id: number | string;
  user?: {
    id?: number;
    username?: string;
    nickname?: string;
    avatar?: { small?: string; grid?: string; medium?: string; large?: string };
  };
  entry?: {
    id?: number;
    title?: string;
    icon?: string;
    summary?: string;
    replies?: number;
    createdAt?: number;
    updatedAt?: number;
  };
};

/** [lc-119] Bangumi 吐槽（/p1/subjects/{id}/comments）；分页 limit/offset */

export type BgmComment = {
  id: number | string;
  user?: {
    id?: number;
    username?: string;
    nickname?: string;
    avatar?: { small?: string; grid?: string; large?: string };
  };
  rate?: number;
  comment?: string;
  /** 上游是 **Unix 秒**（数字）；类型放宽到 number|string —— 老代码里当字符串 slice 过，
   *  实际值是数字，所以展示前一律走 fmtBgmTime() 归一。 */
  updatedAt?: number | string;
  /** [lc-1412] 「喜欢」：上游形状 `[{users:[{...}], value:0}]`。
   *  **只有少数条目带这个字段**（实测 50 条里 4 条），且 users 是点赞者列表 ——
   *  计数 = 各 value 组的 users 长度之和。 */
  reactions?: { users?: { id?: number; username?: string; nickname?: string }[]; value?: number }[];
};


export type PlayTarget = { guid: string; title: string; tvTitle?: string; fromStart?: boolean };

/** Bangumi 角色（/v0/subjects/{id}/characters，裸数组）：relation=主角/配角/客串；type=分类；
 *  actors=声优列表（取首位展示）；images 与吐槽头像同形（large/grid/medium/small，可相对路径）。 */

export type BgmCharacter = {
  id?: number;
  name?: string;
  relation?: string;
  type?: number;
  images?: Record<string, string> | null;
  actors?: { id?: number; name?: string; images?: Record<string, string> | null }[];
};

/** Bangumi 制作人员（/v0/subjects/{id}/persons，裸数组）：relation=职位（导演/脚本/原作…）；
 *  career 是职业列表（无 relation 时兜底）。 */

export type BgmPerson = {
  id?: number;
  name?: string;
  relation?: string;
  career?: string[];
  images?: Record<string, string> | null;
};

/** [lc-123] TMDB 发现页条目（src-tauri/src/tmdb.rs::tmdb_discover 归一化后的 items[]）。
 *  state 只有三态：airing（首播日已到）/ upcoming（首播日未到）/ unknown（缺日期）——
 *  discover 端点**不返回 status**，所以这里刻意没有「连载中/已完结」。
 */

export type TmdbDiscoverItem = {
  tmdbId: number;
  title: string;
  originalTitle: string;
  year: string;
  date: string;
  state: "airing" | "upcoming" | "unknown";
  rating: number;
  votes: number;
  popularity: number;
  poster: string;
  backdropPath: string;
  overview: string;
  /** [lc-1577] TMDB 中文题材名（列表端点只有 genre_ids，Rust 侧用官方表映射；未知 id 丢弃 ⇒ 可能空数组） */
  genres: string[];
};

/** [lc-123] Bangumi 每日新番表条目（src-tauri/src/bgm.rs::bgm_calendar 归一化后）。 */

export type BgmCalendarItem = {
  id: number;
  type: number;
  name: string;
  name_cn: string;
  air_date: string;
  air_weekday?: number | null;
  score?: number | null;
  votes: number;
  doing: number;
  cover: string;
  /** 日历大图（large → common → medium，取自上游真实字段） */
  coverLarge?: string;
};

/** 星期分组（/calendar 的顶层元素：上游是**裸数组**，不是 /v0 的 {data,total}） */

export type BgmCalendarDay = { id: number; cn: string; en: string; ja: string; count: number; items: BgmCalendarItem[] };

/** Bangumi 剧集行（/v0/episodes 的 data[]；只取渲染需要的字段） */

export type BgmEpisodeRow = {
  id?: number;
  sort?: number;
  ep?: number;
  name?: string;
  name_cn?: string;
  airdate?: string;
  duration?: string;
  /** 单集简介（bgm_episodes 自带；详情页右栏选集每集小标题下的那段） */
  desc?: string;
};

/** [lc-1401] Bangumi 关联条目（/v0/subjects/{id}/subjects，**裸数组**）。
 *  relation 是上游中文关系词（片头曲/片尾曲/原声集/游戏/画集/广播剧/番外篇/前传…），
 *  type 是条目类型码（1 书籍 / 2 动画 / 3 音乐 / 4 游戏 / 6 三次元），images 可能是空对象。 */

export type BgmRelated = {
  id?: number;
  type?: number;
  name?: string;
  name_cn?: string;
  relation?: string;
  images?: Record<string, string> | null;
};

/** [lc-1401] Bangumi 标签（/v0/subjects/{id} 的 tags[]）：count = 该标签被标次数（热度序） */

export type BgmTag = { name?: string; count?: number };

/** [lc-128] TMDB 演员 / 制作人员（src-tauri/src/tmdb.rs::tmdb_credits 归一化后）。
 *  剧集带 roles[].episodes（aggregate_credits 的"演了几集"）；crew 带 job/jobLabel（中文职务）。 */

export type TmdbCreditPerson = {
  id?: number;
  name?: string;
  character?: string;
  roles?: { character?: string; episodes?: number }[];
  episodes?: number;
  job?: string;
  jobLabel?: string;
  department?: string;
  profile?: string;
  order?: number;
};

/** [lc-128] TMDB 演员表响应（tmdb_credits）：matchedBy = 定位方式（trim_id/imdb/搜索相似度） */

export type TmdbCredits = {
  tmdbId?: number;
  mediaType?: string;
  matchedBy?: string;
  cached?: boolean;
  cast?: TmdbCreditPerson[];
  crew?: TmdbCreditPerson[];
};

/* ────────────────── [lc-1700] 演员页（TMDB / Bangumi 人物） ────────────────── */

/** 人物数据来源：TMDB = 全球影视库；bgm = Bangumi（动画/三次元） */
export type PersonSource = "tmdb" | "bgm";

/** 从详情页点进演员页的目标（只带最少字段，详情由演员页自己拉） */
export type PersonTarget = {
  source: PersonSource;
  id: number;
  name: string;
  /** 头像：TMDB 为 file_path（/xxx.jpg），BGM 为 images.grid 之类的相对/完整路径 */
  profile?: string;
};

/** 演员页的一部作品（兼容 TMDB / Bangumi 两种返回；缺失字段按 source 解释） */
export type PersonWork = {
  /** TMDB 作品 id（source = tmdb） */
  tmdbId?: number;
  /** Bangumi 条目 id（source = bgm） */
  bgmId?: number;
  mediaType: "movie" | "tv" | "anime" | "real" | "other";
  title: string;
  originalTitle?: string;
  year?: string | number;
  poster?: string;
  /** TMDB 横图 file_path（BGM 无） */
  backdrop?: string;
  /** TMDB：饰演角色 */
  character?: string;
  /** TMDB：职务（导演/编剧…） */
  job?: string;
  /** BGM：职位 */
  staff?: string;
  rating?: number | null;
  votes?: number;
  /** TMDB 剧集：出演集数 */
  episodeCount?: number;
  /** BGM 条目类型码（2 动画 / 6 三次元 …） */
  subjectType?: number;
  /** 本地/飞牛媒体库匹配命中的条目 guid（用于直达库内可播详情页） */
  libraryGuid?: string;
  /** 本地/飞牛媒体库匹配命中的条目摘要 */
  libraryItem?: MediaItem;
};

/** 演员页的人物资料（TMDB / Bangumi 归一后的统一形状） */
export type PersonInfo = {
  source: PersonSource;
  /** tmdbId / bgmId 归一后的 id */
  id: number;
  name: string;
  originalName?: string;
  /** 已解析为可直接使用的图片 URL */
  profile?: string;
  /** TMDB 传记 */
  biography?: string;
  /** Bangumi 简介 */
  summary?: string;
  birthday?: string;
  deathday?: string;
  placeOfBirth?: string;
  /** TMDB：known_for_department */
  knownFor?: string;
  /** TMDB：性别（1 女 / 2 男 / 3 非二元 / 0 未知） */
  gender?: number;
  /** TMDB：别名列表 */
  alsoKnownAs?: string[];
  /** Bangumi：职业列表 */
  career?: string[];
  bloodType?: string;
  works: PersonWork[];
};

/** [更新与维护] 后端 `app_info()`：软件名 / 版本 / 仓库地址 / 简介。
 *  前端优先用它填「关于」，字段为空时回退到占位常量。 */
export type AppInfo = {
  name: string;
  version: string;
  repoUrl: string;
  description: string;
  /** [lc-2635] 本安装包构建时间 `YYYY-MM-DD HH:MM`（本地时区）。
   *  空串/缺省 = 后端未注入（例如非标准构建通道），此时不显示。 */
  buildTime?: string;
};

/** [webview2] 后端 `check_webview2()` 的返回（camelCase）。
 *  Windows 缺失/版本过低时前端给官方下载入口；其它平台 installed=true、source=not-required。 */
export type Webview2Status = {
  installed: boolean;
  outdated: boolean;
  version: string;
  minimumVersion: string;
  path: string;
  downloadUrl: string;
  standaloneUrl: string;
  docsUrl: string;
  /** registry | directory | none | not-required */
  source: string;
  platform: string;
};

/** [更新与维护] 更新类型：hotfix = 热补丁（无需重装）；full = 全量安装包 */
export type UpdateType = "hotfix" | "full";

/** [更新与维护] 后端 `update_check()` 的返回。字段按固定契约（camelCase）；
 *  前端在读取时兼容 snake_case（见 SettingsPanel 的归一化函数）。 */
export type UpdateCheckResult = {
  hasUpdate: boolean;
  currentVersion: string;
  latestVersion: string;
  updateType: UpdateType;
  notes: string;
  publishedAt: string;
  downloadUrl: string;
  patchUrl: string;
  htmlUrl: string;
  /** 本机平台标识（win / mac / linux）；后端按当前平台校验下载地址 */
  platform?: string;
  /** 本机架构标识（x64 / arm64） */
  arch?: string;
  /** 实际命中的更新源（自建镜像 / Gitee / 原生 GitHub） */
  source?: string;
  /** >0 表示命中 30s 冷却缓存，未真正请求 */
  cooldownRemaining?: number;
  fromCache?: boolean;
  /** 本地已下载校验就绪的最新版安装包（命中可直接弹出安装更新，无需重复下载） */
  cachedDownload?: UpdateDownloadResult | null;
};

/** [更新与维护] `update_source_probe` 的单源探测结果 */
export type UpdateProbeItem = {
  id: string;
  label: string;
  url: string;
  ok: boolean;
  status?: number | null;
  elapsedMs: number;
  version: string;
  error: string;
  cooldownRemaining: number;
  skipped: boolean;
};

export type UpdateProbeReport = {
  items: UpdateProbeItem[];
  cooldownRemaining: number;
};

/** [更新与维护] 后端 `update_download()` 的返回：落盘路径与字节数 */
export type UpdateDownloadResult = { path: string; size: number };

/** [更新与维护] 后端 `patch_check()` 的返回 */
export type PatchCheckResult = { hasPatch: boolean; version: string; notes: string };

/** [更新与维护] `update-progress` / `patch-progress` 事件 payload。
 *  percent 可能缺省（旧后端），此时前端用 loaded/total 现算。 */
export type UpdateProgress = {
  phase: string;
  loaded: number;
  total: number;
  percent: number;
  /** 瞬时速度（字节/秒）；非下载阶段为 0 */
  speed?: number;
  message: string;
};

/** [player] 播放器类型：mpv = 随包自带（默认）；potplayer = 本机安装的 PotPlayer */
export type PlayerKind = "mpv" | "mpv-local" | "potplayer";

/** mpv 渲染画质档位：auto = 按显卡/内存/CPU 自动降级，low = 流畅兼容，balanced = 均衡，quality = 高画质 */
export type MpvRenderProfile = "auto" | "low" | "balanced" | "quality";

export type MpvHardwareInfo = {
  primaryGpu: string;
  memoryMb: number;
  cpuCores: number;
  recommendedTier: "low" | "balanced" | "quality";
  effectiveTier: "low" | "balanced" | "quality";
};

export type ChromeTone = "auto" | "dark" | "light" | "fallback";
/** [lc-1437] 设置面板的项（Rust 侧 `get_settings`/`set_settings` 的白名单子集）。
 *  放在 App 顶层持有：性能模式（html.perf 类）与轮播 Logo（CarouselView 入参）
 *  都要在面板之外生效，面板只是它们的编辑界面。 */

export type AppSettings = {
  exitMode: "exit" | "tray" | "ask";
  perfMode: boolean;
  carouselLogo: boolean;
  /** 是否开启 TMDB 4K 高清剧照（original 原图；关闭时使用 w1280 节省内存）。 */
  hdStills4k?: boolean;
  /** [lc-2247/lc-2293] 电影详情页版式："editorial"（双栏杂志风，默认）| "classic"（满幅头图旧版）。
   *  只对电影生效，剧集详情页不受影响。 */
  movieDetailStyle?: "classic" | "editorial";
  /** 首页轮播样式："spotlight"（放映厅，默认：无框柔糊浅底画廊 + 2:3 海报立卡 + 双行药丸播放 + 物理弹簧切换与右侧进度点）
   *  | "misty"（横滑满屏海报，原有版式）。 */
  carouselStyle?: "misty" | "spotlight";
  /** [lc-2396] 详情页版式（**剧集与电影共用**）："polaris"（影院版式，默认：全屏背景 + 玻璃控制台 + 动态海报环境光）
   *  | "original"（原有版式）。
   *  与 movieDetailStyle 的关系：polaris 生效时它接管整个详情页（电影/剧集都走同一套），
   *  movieDetailStyle 只在 original 下决定电影用 classic 还是 editorial。 */
  detailStyle?: "original" | "polaris";
  launchPage: "home" | "discover";
  autoLogin: boolean;
  /** [player] 播放器选择（默认 mpv = 随包自带）。后端始终返回，旧缓存可能缺省。 */
  playerKind?: PlayerKind;
  /** [lc-1798] 本机 mpv 显式路径（仅 mpv-local 模式；空=自动探测） */
  mpvPath?: string;
  /** [lc-1909] 播放打开方式："app" = 软件内播放（内嵌播放页，mpv 窗口钉到视频容器），
   *  "window" = 独立 mpv 窗口（既有路径）。后端白名单校验，非法值报错；默认 "app"。 */
  playerOpenMode?: "app" | "window";
  /** [lc-2057] 调起播放器后自动隐藏主窗口，播放器关闭后再显示。默认关闭。 */
  hideMainOnPlay?: boolean;
  /** 软件内一体播放：在主窗口原位无缝切换至完整 mpv 播放，右上角关闭返回主界面（仅自带 mpv 非短剧生效）。默认开启。 */
  playerIntegrated?: boolean;
  /** 播放器皮肤：已强制锁定为 clear（透明悬浮），另两套（uosc / glass）隐藏且老配置自动迁移。 */
  playerSkin?: "uosc" | "glass" | "clear";
  /** [lc-2075] 玻璃模糊：玻璃面板后面视频的磨砂模糊（glass_blur）。个别显卡/驱动上
   *  该 shader 的输出中间 pass 会整体偏色（画面发蓝），关掉即恢复与原生皮肤相同的渲染路径。 */
  playerGlassBlur?: boolean;
  /** 是否在 mpv 播放器左下角显示「跳过片头 / 跳过片尾」悬浮按钮（默认 true；关闭后仅隐藏按钮，仍保留进度条高亮与自动跳过）。 */
  mpvShowSkipButton?: boolean;
  /** mpv 渲染画质档位（默认 auto：按本机显卡与硬件能力自适应降级） */
  mpvRenderProfile?: MpvRenderProfile;
  /** 后端探测到的本机硬件信息与当前生效渲染档位（只读展示） */
  mpvHardware?: MpvHardwareInfo;
  /** [player] PotPlayer 可执行文件路径；空串 = 播放时自动探测常见安装路径 */
  potplayerPath?: string;
  /** [lc-1561] 自建弹幕接口（danmu_api）开关 —— 对齐主仓库同名设置 */
  danmuApiEnabled: boolean;
  /** 自建弹幕源多元聚合开关（默认开启）：并发拉取同作品多个平台官方条目并去重合并 */
  danmuMultiAggregate?: boolean;
  /** 多元聚合允许的平台键列表（空 = 全部平台） */
  danmuMultiPlatforms?: string[];
  /** 单集多元聚合最高条数上限（0 = 不限，默认 50000） */
  danmuMultiMaxCount?: number;
  /** [lc-2353] 腾讯视频弹幕源（360kan 取 vid → dm.video.qq.com）。默认开。
   *  与自建源/B站/弹弹play 并行叠加，命中即按条目去重合并。 */
  danmuTencentEnabled?: boolean;
  /** [lc-2353] 爱奇艺弹幕源（零签名：search.video.iqiyi.com → cmts.iqiyi.com）。默认开。 */
  danmuIqiyiEnabled?: boolean;
  /** [lc-2353] 优酷弹幕源（mtop 签名）。默认关：本源只能按 vid 拉，
   *  自动链路拿不到 vid，开着只会白耗两次握手请求。 */
  danmuYoukuEnabled?: boolean;
  /** [lc-2356/2358] Pixiv 登录凭据（**每用户自带**的浏览器 cookie 串）。
   *  留空 = 排行/搜索/详情照常可用（无需登录）；填写 = 额外解锁「关注新作」。
   *  **只存本机，绝不入库、绝不回显**。 */
  pixivCookie?: string;
  /** [lc-2362] Pixiv 访问代理（只给 pixiv 用，不影响其它请求）。
   *  格式 `http://127.0.0.1:端口` 或 `socks5://...`。留空 = 不启用。 */
  pixivProxy?: string;
  /** [lc-2090] 更新提醒关闭：true = 完全停止检测更新（启动自动检查 / 12h 复查 / 手动
   *  检查更新全部停用）。关闭动作有二次确认（旧版本问题不予处理）；默认 false。 */
  updateRemindOff?: boolean;
  /** [lc-2190] 发现页 IPTV 直播源（自托管 iPTV）：每行一条、最多 4 条；
   *  空数组 = 使用内置公共聚合源（iptvDefaultSources）。 */
  iptvSources?: string[];
  /** [lc-2190] 内置默认直播源列表（后端回显，仅供设置面板占位提示） */
  iptvDefaultSources?: string[];
  /** IPTV 直播源自定义 User-Agent 映射（归一化后的源 URL -> UA） */
  iptvSourceUas?: Record<string, string>;
  /** [lc-1753] 在线资源搜索开关（默认关闭）：开启后无资源的剧集/动漫详情页显示在线
   *  资源搜索面板；内容全部来自用户自行添加的第三方源，本软件不存储、不分发资源。 */
  webrsPanelEnabled?: boolean;
  /** 多地址列表（故障转移，≤4 条；danmuApiBase 恒等于第一条） */
  danmuApiBases: string[];
  /** [lc-1788] 弹弹play 自定义凭证（留空=内置共享；填写优先于内置）。回显仅 Set 布尔，值不回填 */
  danmuDdAppIdSet?: boolean;
  danmuDdSecretSet?: boolean;
  // [lc-2166] danmuDdFallbackBelow（兜底阈值）已随「三源全拉」退役删除
  /** [lc-1788] 写入口（设置面板「保存凭证」提交；回显走上面的 *Set 布尔） */
  danmuDdAppId?: string;
  danmuDdSecret?: string;
  /** [lc-1789] 字幕源自定义密钥（写入口+Set 回显；空=内置） */
  subAssrtTokenSet?: boolean;
  subOsubKeySet?: boolean;
  subAssrtToken?: string;
  subOsubKey?: string;
  /** [lc-1790] ACG 论坛账号（回显仅 Set；写入口成对提交，空=登出） */
  acgUserSet?: boolean;
  /** [lc-1791] SubHD 账号（回显仅 Set） */
  subhdEmailSet?: boolean;
  subhdEmail?: string;
  subhdPass?: string;
  acgUser?: string;
  acgPass?: string;
  danmuApiBase: string;
  /** 弹幕引擎（camelCase 映射 Rust `danmu_engine`）：已全面转为纯 Rust 原生引擎。 */
  danmuEngine?: "node" | "rust";
  /** 界面不透明度百分比（60–100，默认 85）：外壳底色与侧栏玻璃面板的透明程度。
   *  旧缓存/旧 config 缺失时前端回退 85。 */
  uiOpacity?: number;
  /** 手柄：开关与高级参数（真值与处理均在 Rust；前端只做编辑与显示） */
  gamepadEnabled?: boolean;
  gamepadDeadzone?: number;
  gamepadDirectionThreshold?: number;
  gamepadRepeatDelay?: number;
  gamepadRepeatInterval?: number;
  /** [liquid-theme] 主题切换音效开关（默认关闭）。与音量一起存 localStorage
   *  （纯前端偏好，不入 Rust config：它不影响后端任何行为）。 */
  themeSound?: boolean;
  /** [liquid-theme] 主题切换音效音量 0..1，默认 0.45 */
  themeSoundVolume?: number;
  /* ── [mesh-bg] Mesh Gradient 动态底色（shaders.paper.design/mesh-gradient）──
     与 themeSound 同口径：**纯前端外观偏好**，不入 Rust config（后端不消费它，
     白名单也没有这些键，走 IPC 会被回滚）。持久化在 localStorage（lib/meshBackground.ts）。
     参数刻意做少：开关 / 配色 / 速度 / 浓度，够用且不把设置面板变成调试台。 */
  /** 动态底色开关（默认关闭：不改变任何老用户画面，也不额外开 WebGL 上下文） */
  meshBgEnabled?: boolean;
  /** 配色预设 id（表见 components/background/palette.ts 的 MESH_PRESETS） */
  meshBgPreset?: MeshPresetId;
  /** 「自定义颜色」的 4 个色斑（#rrggbb）；预设模式下不参与渲染 */
  meshBgColors?: string[];
  /** 流动速度 0..2（0 = 静止；默认 0.6） */
  meshBgSpeed?: number;
  /** 色斑可见度百分比 5..100（默认 35） */
  meshBgOpacity?: number;
};
