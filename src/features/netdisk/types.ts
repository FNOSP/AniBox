/** [lc-2588] 网盘文件管理器的数据类型。
 *
 *  这一层只放「形状」，不放逻辑。所有来源（网盘 / WebDAV / 媒体服务器）
 *  在后端已被 `cloud_source::SourceEntry` 归一，前端只认这一套字段。
 */

/** 一个可浏览的来源 = 一条侧栏可点的账号/盘。
 *
 *  形态参照 boxplayer 的 `FileSidebarEntry`（`files/sidebar.ts:15`）：
 *  侧栏不只是「盘」，还有「收藏的目录」，两者都是可点的浏览入口。
 */
export type NetdiskSourceKind = "drive" | "favorite";

export type NetdiskSource = {
  /** `cloud_source` 用的来源 id：`115` / `quark` / `webdav:<id>` / `emby:<id>` */
  sourceId: string;
  /** 显示名：盘名或收藏目录名 */
  title: string;
  kind: NetdiskSourceKind;
  /** 厂商/协议标签（115 网盘 / 夸克 / WebDAV…），侧栏副标题与图标用 */
  providerLabel: string;
  /** 是否已登录/可用 */
  ready: boolean;
  /** 收藏目录的起始路径（kind=favorite 时有值） */
  path?: string;
  /** 收藏目录的 fid（网盘）或路径（WebDAV），kind=favorite 时与 path 同义 */
  fid?: string;
  /** 该来源下的条目数（收藏目录用，展示用；未知为 0） */
  count?: number;
};

/** 目录里的一条。字段与后端 `SourceEntry::to_json` 一一对应。 */
export type NetdiskEntry = {
  fileId: string;
  name: string;
  isDir: boolean;
  size: number;
  /** dir | video | audio | sub | other */
  kind: string;
  /** 修改时间（毫秒）。0 = 上游没给。 */
  mtimeMs?: number;
  /** [lc-2594] 创建时间（毫秒）。0 = 上游没给。 */
  ctimeMs?: number;
  /** [lc-2594] 文件夹内的项数（夸克 include_items）。0 = 未知。 */
  itemCount?: number;
  /** [lc-2594] 时长（秒），视频/音频用。0 = 未知。 */
  durationSec?: number;
  /** [lc-2594] 扩展名（小写，不含点） */
  ext?: string;
  /** 媒体服务器专有 */
  itemType?: string;
  episodeLabel?: string;
};

export type NetdiskPage = {
  items: NetdiskEntry[];
  nextCursor: string;
};

/** 列表 / 网格 */
export type BrowseMode = "list" | "grid";

/** 排序键。`native` = 不排序，完全按上游返回的顺序（网盘自己的目录顺序）。
 *  [lc-2590] 默认必须是 `native` —— 用户要的是「原始目录树」，不是我们重排过的。 */
export type SortKey = "native" | "name" | "mtime" | "size" | "kind";

export type SortState = {
  key: SortKey;
  /** true = 降序（native 下无意义） */
  desc: boolean;
};

/** 类型筛选。对齐截图右侧的类型过滤（全部 / 文件夹 / 视频 …）。 */
export type TypeFilter = "all" | "dir" | "video" | "audio" | "other";

/** 一格面包屑。 */
export type Crumb = { fid: string; name: string };
