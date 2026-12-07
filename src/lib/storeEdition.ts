/**
 * Microsoft Store 商店纯净版前端能力开关（单一真源）。
 *
 * 构建商店版时通过环境变量 `VITE_STORE_EDITION=1` 开启：
 * - 屏蔽应用内自更新与热补丁（Store 政策 10.2.5）
 * - 移除成人模块（JavHub / 短剧 18+，Store 政策 11.7）
 * - 移除内置第三方资源源（资源页 / 在线资源搜索 webrs / 短剧 / IPTV / TVBox，Store 政策 11.2 / 11.8）
 * - 完整保留网盘功能（115 / 夸克 / 百度 / 阿里 / 123 / 光鸭 / WebDAV / Emby）
 */

export const IS_STORE_EDITION = import.meta.env.VITE_STORE_EDITION === "1";

/** 是否允许应用内自更新（含检查更新、下载安装与前端热补丁） */
export const ALLOW_SELF_UPDATE = !IS_STORE_EDITION;

/** 是否允许成人相关模块（JavHub 番号库、短剧 18+ 站源等） */
export const ALLOW_ADULT_MODULES = !IS_STORE_EDITION;

/** 是否允许内置第三方影视/直播资源源（资源页、在线资源搜索、IPTV、短剧、TVBox） */
export const ALLOW_THIRD_PARTY_SOURCES = !IS_STORE_EDITION;

/** 网盘能力：商店纯净版明确保留 */
export const ALLOW_NETDISK = true;

/** 是否允许通过裸写 HKCU Run 注册表控制开机自启（MSIX 下改由 Windows 设置 StartupTask 管理） */
export const ALLOW_REGISTRY_AUTOSTART = !IS_STORE_EDITION;

/** 商店版展示名（与 Partner Center 预约名称对齐） */
export const STORE_APP_DISPLAY_NAME = IS_STORE_EDITION ? "AniBox Player" : "AniBox";

/** 可选的微软商店商品 ID（可在打包前通过 VITE_STORE_PRODUCT_ID 注入，留空则打开微软商店应用） */
const STORE_PRODUCT_ID = (import.meta.env.VITE_STORE_PRODUCT_ID || "").trim();

export const STORE_UPDATE_URL = STORE_PRODUCT_ID
  ? `ms-windows-store://pdp/?ProductId=${encodeURIComponent(STORE_PRODUCT_ID)}`
  : "ms-windows-store://downloadsandupdates";
