// lib/builtinDanmu/catalog.ts —— 内置多平台弹幕引擎的平台源、配置项目录、中文名称与诊断字典。
import type { CacheClearItemKey, EnvCategoryKey, EnvVarMeta } from "./types";

/** 仅用于原生独立控制台皮肤或云平台部署的环境变量，不在 AniBox 设置页中暴露。 */
export const HIDDEN_ENV_KEYS = new Set<string>([
  "UI_THEME",
  "ADMIN_TOKEN",
  "DEPLOY_PLATFROM_ACCOUNT",
  "DEPLOY_PLATFROM_PROJECT",
  "DEPLOY_PLATFROM_TOKEN",
  "deployPlatform",
  "ANIBOX_PROXY_ENABLED",
  "ANIBOX_PROXY_MODE",
  "ANIBOX_PROXY_SERVER",
  "ANIBOX_PROXY_EXTRA_NO_PROXY",
  "NODE_USE_ENV_PROXY",
  "HTTP_PROXY",
  "HTTPS_PROXY",
  "NO_PROXY",
]);

export const ENV_CATEGORY_ORDER: EnvCategoryKey[] = [
  "source",
  "match",
  "danmu",
  "api",
  "cache",
  "system",
];

export const ENV_CATEGORY_META: Record<
  EnvCategoryKey,
  { label: string; summary: string }
> = {
  source: { label: "平台源与凭证", summary: "查询顺序、多源合并、VOD 与平台 Cookie" },
  match: { label: "匹配与 AI", summary: "平台优选、标题映射、过滤规则与 AI 匹配" },
  danmu: { label: "弹幕处理", summary: "屏蔽去重、色彩繁简、水印、偏移与 ASS 输出" },
  api: { label: "接口与权限", summary: "访问令牌、权限控制与请求限流" },
  cache: { label: "缓存与存储", summary: "本地文件缓存、有效期与 Redis 持久化" },
  system: { label: "网络与安全", summary: "日志级别、代理反代、TMDB、IP 黑名单与 SSRF" },
};

export const ENV_GROUP_DEFS: Record<EnvCategoryKey, { name: string; keys: string[] }[]> = {
  api: [
    {
      name: "访问认证与权限",
      keys: ["TOKEN", "FAVORITE_REQUIRE_ADMIN", "LOCAL_DANMU_NOT_REQUIRE_ADMIN"],
    },
    { name: "请求频率控制", keys: ["RATE_LIMIT_MAX_REQUESTS"] },
  ],
  source: [
    { name: "数据源与合并策略", keys: ["SOURCE_ORDER", "MERGE_SOURCE_PAIRS", "CUSTOM_MERGE_RULES"] },
    {
      name: "平台凭证与并发",
      keys: [
        "BILIBILI_COOKIE",
        "DOUBAN_COOKIE",
        "YOUKU_CONCURRENCY",
        "TENCENT_CONCURRENCY",
        "IQIYI_CONCURRENCY",
      ],
    },
    {
      name: "NipaPlay 中转弹弹play",
      keys: ["DANDANPLAY_ACCOUNT", "DANDANPLAY_PASSWORD"],
    },
    {
      name: "第三方与 VOD 采集站",
      keys: [
        "OTHER_SERVER",
        "CUSTOM_SOURCE_API_URL",
        "VOD_SERVERS",
        "VOD_RETURN_MODE",
        "VOD_REQUEST_TIMEOUT",
      ],
    },
  ],
  match: [
    { name: "平台优先级", keys: ["PLATFORM_ORDER", "TITLE_PLATFORM_MAP"] },
    {
      name: "剧名清洗与映射",
      keys: [
        "ANIME_TITLE_SIMPLIFIED",
        "TITLE_TO_CHINESE",
        "TITLE_NOISE_FILTER",
        "TITLE_MAPPING_TABLE",
        "TITLE_MAPPING_TABLE_URL",
        "AUTO_MATCH_MAPPING_TABLE",
        "AUTO_MATCH_MAPPING_TABLE_URL",
      ],
    },
    {
      name: "结果过滤与严格度",
      keys: [
        "STRICT_TITLE_MATCH",
        "ENABLE_ANIME_EPISODE_FILTER",
        "ANIME_TITLE_FILTER",
        "EPISODE_TITLE_FILTER",
      ],
    },
    {
      name: "AI 辅助匹配",
      keys: ["AI_BASE_URL", "AI_MODEL", "AI_API_KEY", "AI_MATCH_PROMPT"],
    },
    { name: "动画元数据", keys: ["USE_BANGUMI_DATA"] },
  ],
  danmu: [
    { name: "过滤与数量控制", keys: ["BLOCKED_WORDS", "GROUP_MINUTE", "DANMU_LIMIT"] },
    {
      name: "文字与色彩转换",
      keys: [
        "DANMU_SIMPLIFIED_TRADITIONAL",
        "CONVERT_TOP_BOTTOM_TO_SCROLL",
        "CONVERT_COLOR",
        "COLOR_POOL",
        "GRADIENT_CHANCE",
        "GRADIENT_COLORS",
        "LIKE_SWITCH",
      ],
    },
    { name: "时间偏移与来源适配", keys: ["DANMU_OFFSET", "HONGGUO_MERGE_ALL_EPISODES"] },
    {
      name: "解析引擎 dan-any",
      keys: [
        "DAN_ANY_MODE",
        "DAN_ANY_BACKEND",
        "DAN_ANY_NATIVE_DOWNGRADE",
        "DAN_ANY_EXPORT_EMBED",
      ],
    },
    {
      name: "输出格式与 ASS 样式",
      keys: [
        "DANMU_OUTPUT_FORMAT",
        "ASS_FONT_NAME",
        "ASS_FONT_SIZE",
        "ASS_BOLD",
        "ASS_RESOLUTION",
        "ASS_OUTLINE",
        "ASS_LINE_GAP",
        "ASS_SIDE_MARGIN",
        "ASS_OPACITY",
        "ASS_DISPLAY_AREA",
        "ASS_SCROLL_DURATION",
        "ASS_STATIC_DURATION",
        "DANMU_PUSH_URL",
      ],
    },
    {
      name: "弹幕水印与溯源",
      keys: ["DANMU_WATERMARK_TEXT", "DANMU_WATERMARK_SECRET", "DANMU_WATERMARK_INTERVAL"],
    },
  ],
  cache: [
    {
      name: "缓存时效与持久化",
      keys: [
        "LOCAL_CACHE_ENABLED",
        "SEARCH_CACHE_MINUTES",
        "COMMENT_CACHE_MINUTES",
        "COMMENT_CACHE_MIN_COUNT",
        "COMMENT_CACHE_PERSIST",
        "BANGUMI_DATA_CACHE_DAYS",
      ],
    },
    {
      name: "偏好记忆与容量",
      keys: ["REMEMBER_LAST_SELECT", "MAX_LAST_SELECT_MAP", "MAX_ANIMES"],
    },
    {
      name: "Redis 服务",
      keys: ["LOCAL_REDIS_URL", "UPSTASH_REDIS_REST_URL", "UPSTASH_REDIS_REST_TOKEN"],
    },
  ],
  system: [
    { name: "运行日志", keys: ["LOG_LEVEL"] },
    { name: "代理与外部 API", keys: ["PROXY_URL", "TMDB_API_KEY"] },
    {
      name: "安全策略",
      keys: [
        "NODE_TLS_REJECT_UNAUTHORIZED",
        "IP_BLACKLIST",
        "SSRF_CHECK_MODE",
        "SSRF_ALLOW_CIDRS",
      ],
    },
  ],
};

export const ENV_FIELD_LABELS: Record<string, string> = {
  TOKEN: "API 访问令牌",
  FAVORITE_REQUIRE_ADMIN: "收藏写入仅限管理员",
  LOCAL_DANMU_NOT_REQUIRE_ADMIN: "允许普通令牌管理本地弹幕",
  RATE_LIMIT_MAX_REQUESTS: "每分钟限流次数",

  SOURCE_ORDER: "数据源与查询顺序",
  MERGE_SOURCE_PAIRS: "多源合并分组",
  CUSTOM_MERGE_RULES: "自定义合并与阻断映射",
  OTHER_SERVER: "第三方弹幕服务器",
  CUSTOM_SOURCE_API_URL: "自定义弹幕源地址",
  VOD_SERVERS: "VOD 采集站点",
  VOD_RETURN_MODE: "VOD 返回模式",
  VOD_REQUEST_TIMEOUT: "单源请求超时（毫秒）",
  BILIBILI_COOKIE: "B 站 Cookie",
  DOUBAN_COOKIE: "豆瓣 Cookie",
  YOUKU_CONCURRENCY: "优酷分片并发数",
  TENCENT_CONCURRENCY: "腾讯分片并发数",
  IQIYI_CONCURRENCY: "爱奇艺分片并发数",
  DANDANPLAY_ACCOUNT: "弹弹play 账号",
  DANDANPLAY_PASSWORD: "弹弹play 密码",

  PLATFORM_ORDER: "自动匹配优选平台顺序",
  TITLE_PLATFORM_MAP: "按剧名指定优选平台",
  TITLE_NOISE_FILTER: "剧名杂音清理正则",
  ANIME_TITLE_SIMPLIFIED: "搜索剧名繁转简",
  TITLE_TO_CHINESE: "外语标题自动转中文",
  TITLE_MAPPING_TABLE: "本机剧名映射表",
  TITLE_MAPPING_TABLE_URL: "远程剧名映射表地址",
  AUTO_MATCH_MAPPING_TABLE: "自动匹配季集映射表",
  AUTO_MATCH_MAPPING_TABLE_URL: "远程季集映射表地址",
  ANIME_TITLE_FILTER: "剧名过滤正则",
  EPISODE_TITLE_FILTER: "分集标题过滤正则",
  ENABLE_ANIME_EPISODE_FILTER: "手动搜索启用标题过滤",
  STRICT_TITLE_MATCH: "严格标题匹配",
  AI_BASE_URL: "AI 接口基础地址",
  AI_MODEL: "AI 模型名称",
  AI_API_KEY: "AI API 密钥",
  AI_MATCH_PROMPT: "AI 匹配提示词模板",
  USE_BANGUMI_DATA: "启用 Bangumi Data 辅助",

  BLOCKED_WORDS: "弹幕屏蔽词列表",
  GROUP_MINUTE: "合并去重窗口（分钟）",
  DANMU_LIMIT: "弹幕总数采样上限（千条）",
  DANMU_SIMPLIFIED_TRADITIONAL: "弹幕简繁体转换",
  CONVERT_TOP_BOTTOM_TO_SCROLL: "顶底弹幕转滚动弹幕",
  CONVERT_COLOR: "弹幕色彩转换策略",
  COLOR_POOL: "自定义随机颜色池",
  GRADIENT_CHANCE: "渐变色弹幕概率（%）",
  GRADIENT_COLORS: "渐变色带预设或色值",
  LIKE_SWITCH: "显示高赞弹幕点赞数",
  DANMU_WATERMARK_TEXT: "弹幕关键词水印",
  DANMU_WATERMARK_SECRET: "水印溯源签名密钥",
  DANMU_WATERMARK_INTERVAL: "水印注入间隔（秒）",
  DANMU_OFFSET: "弹幕时间偏移规则",
  HONGGUO_MERGE_ALL_EPISODES: "红果短剧合并全集弹幕",
  DAN_ANY_MODE: "dan-any 解析模式",
  DAN_ANY_BACKEND: "dan-any 计算后端",
  DAN_ANY_NATIVE_DOWNGRADE: "高级弹幕降级策略",
  DAN_ANY_EXPORT_EMBED: "导出元数据嵌入模式",
  DANMU_OUTPUT_FORMAT: "默认输出格式",
  ASS_FONT_NAME: "ASS 字体名称",
  ASS_FONT_SIZE: "ASS 字号",
  ASS_BOLD: "ASS 字体加粗",
  ASS_RESOLUTION: "ASS 画布分辨率",
  ASS_OUTLINE: "ASS 描边宽度",
  ASS_LINE_GAP: "ASS 轨道行距",
  ASS_SIDE_MARGIN: "ASS 左右留白",
  ASS_OPACITY: "ASS 不透明度（%）",
  ASS_DISPLAY_AREA: "ASS 滚动区域高度（%）",
  ASS_SCROLL_DURATION: "ASS 滚动时长（秒）",
  ASS_STATIC_DURATION: "ASS 顶底停留时长（秒）",
  DANMU_PUSH_URL: "默认弹幕推送地址",

  LOCAL_CACHE_ENABLED: "启用本地文件缓存",
  SEARCH_CACHE_MINUTES: "搜索缓存时长（分钟）",
  COMMENT_CACHE_MINUTES: "弹幕缓存时长（分钟）",
  COMMENT_CACHE_MIN_COUNT: "弹幕缓存最低条数阈值",
  COMMENT_CACHE_PERSIST: "弹幕二级持久化缓存",
  BANGUMI_DATA_CACHE_DAYS: "Bangumi Data 缓存天数",
  REMEMBER_LAST_SELECT: "记住手动选择偏好",
  MAX_LAST_SELECT_MAP: "偏好记忆容量上限",
  MAX_ANIMES: "剧集列表缓存上限",
  UPSTASH_REDIS_REST_URL: "Upstash Redis REST 地址",
  UPSTASH_REDIS_REST_TOKEN: "Upstash Redis 令牌",
  LOCAL_REDIS_URL: "本地 Redis 连接地址",

  LOG_LEVEL: "运行日志级别",
  PROXY_URL: "网络代理与反代地址",
  TMDB_API_KEY: "TMDB API 密钥",
  NODE_TLS_REJECT_UNAUTHORIZED: "校验证书（0 忽略 / 1 校验）",
  IP_BLACKLIST: "IP 访问黑名单",
  SSRF_CHECK_MODE: "SSRF 出站校验模式",
  SSRF_ALLOW_CIDRS: "SSRF 额外放行网段",
};

export const ENV_OPTION_LABELS: Record<string, Record<string, string>> = {
  VOD_RETURN_MODE: { fastest: "最快响应", all: "全部站点" },
  DANMU_SIMPLIFIED_TRADITIONAL: {
    default: "保持原样",
    simplified: "繁转简",
    traditional: "简转繁",
  },
  CONVERT_COLOR: { default: "保持原色", white: "统一白色", color: "彩色随机" },
  DAN_ANY_MODE: { auto: "自动", dual: "双擎热切", lite: "轻量", full: "全量" },
  DAN_ANY_BACKEND: { auto: "自动", wasm: "WASM 优先", js: "纯 JS" },
  DAN_ANY_NATIVE_DOWNGRADE: { raw_text: "保留正文", drop: "丢弃", off: "关闭" },
  DAN_ANY_EXPORT_EMBED: { default: "默认", embed: "无损嵌入", lossy: "仅扩展", none: "纯净" },
  LOG_LEVEL: { debug: "调试", info: "常规", warn: "警告", error: "错误" },
  SSRF_CHECK_MODE: { auto: "自动", strict: "严格", "host-only": "仅校验主机" },
};

export interface SourceCatalogItem {
  id: string;
  label: string;
  mergeable?: boolean;
}

export const SOURCE_CATALOG: SourceCatalogItem[] = [
  { id: "tencent", label: "腾讯视频", mergeable: true },
  { id: "youku", label: "优酷", mergeable: true },
  { id: "iqiyi", label: "爱奇艺", mergeable: true },
  { id: "imgo", label: "芒果TV", mergeable: true },
  { id: "bilibili", label: "B站", mergeable: true },
  { id: "migu", label: "咪咕视频", mergeable: true },
  { id: "renren", label: "人人视频", mergeable: true },
  { id: "hanjutv", label: "韩剧TV", mergeable: true },
  { id: "douban", label: "豆瓣索引" },
  { id: "360", label: "360 影视" },
  { id: "dandan", label: "弹弹play", mergeable: true },
  { id: "bahamut", label: "巴哈姆特", mergeable: true },
  { id: "animeko", label: "Animeko", mergeable: true },
  { id: "sohu", label: "搜狐视频", mergeable: true },
  { id: "leshi", label: "乐视视频", mergeable: true },
  { id: "xigua", label: "西瓜视频", mergeable: true },
  { id: "maiduidui", label: "埋堆堆", mergeable: true },
  { id: "aiyifan", label: "爱壹帆", mergeable: true },
  { id: "hongguo", label: "红果短剧", mergeable: true },
  { id: "lanerc", label: "Lanerc", mergeable: true },
  { id: "5dm", label: "5dm", mergeable: true },
  { id: "tmdb", label: "TMDB 索引" },
  { id: "vod", label: "VOD 采集站" },
  { id: "custom", label: "自定义源" },
  { id: "local", label: "本地弹幕" },
];

export const PLATFORM_CATALOG: { id: string; label: string }[] = [
  { id: "qq", label: "腾讯视频" },
  { id: "qiyi", label: "爱奇艺" },
  { id: "youku", label: "优酷" },
  { id: "imgo", label: "芒果TV" },
  { id: "bilibili1", label: "B站" },
  { id: "migu", label: "咪咕" },
  { id: "dandan", label: "弹弹play" },
  { id: "bahamut", label: "巴哈姆特" },
  { id: "animeko", label: "Animeko" },
  { id: "renren", label: "人人视频" },
  { id: "hanjutv", label: "韩剧TV" },
  { id: "sohu", label: "搜狐" },
  { id: "leshi", label: "乐视" },
  { id: "xigua", label: "西瓜" },
  { id: "maiduidui", label: "埋堆堆" },
  { id: "aiyifan", label: "爱壹帆" },
  { id: "hongguo", label: "红果短剧" },
  { id: "lanerc", label: "Lanerc" },
  { id: "5dm", label: "5dm" },
  { id: "custom", label: "自定义源" },
];

export const DEFAULT_MAIN_SOURCES = [
  "douban",
  "360",
  "tencent",
  "youku",
  "iqiyi",
  "imgo",
  "bilibili",
  "migu",
];

/** 在无代理的国内网络下容易长时间超时或重连拖慢整次查询的海外/特殊数据源 */
export const SLOW_OR_OVERSEAS_SOURCES = new Set<string>([
  "bahamut",
  "dandan",
  "animeko",
  "tmdb",
  "lanerc",
  "5dm",
  "aiyifan",
]);

export const SOURCE_LABEL_MAP: Record<string, string> = Object.fromEntries(
  SOURCE_CATALOG.map((s) => [s.id, s.label]),
);

export const PLATFORM_LABEL_MAP: Record<string, string> = Object.fromEntries(
  PLATFORM_CATALOG.map((p) => [p.id, p.label]),
);

export const CACHE_CLEAR_ITEMS: { key: CacheClearItemKey; label: string }[] = [
  { key: "searchCache", label: "搜索结果缓存" },
  { key: "commentCache", label: "弹幕内容缓存" },
  { key: "requestHistory", label: "请求记录与接口详情" },
  { key: "animes", label: "动漫条目缓存" },
  { key: "bangumiData", label: "Bangumi Data 元数据缓存" },
  { key: "episodeIds", label: "分集 ID 缓存" },
  { key: "episodeNum", label: "分集编号索引" },
  { key: "lastSelectMap", label: "手动选择偏好记忆" },
];

export const GRADIENT_PRESETS = [
  { id: "bilibili", label: "B站粉蓝" },
  { id: "sweet", label: "甜美粉紫" },
  { id: "cyber", label: "电竞荧光" },
  { id: "sunset", label: "日落金橙" },
  { id: "ocean", label: "深海浅蓝" },
  { id: "mint", label: "清新薄荷" },
  { id: "rainbow", label: "彩虹七色" },
];

export const ASS_FONT_PRESETS = [
  "Microsoft YaHei",
  "SimHei",
  "SimSun",
  "PingFang SC",
  "Noto Sans CJK SC",
  "Source Han Sans SC",
  "WenQuanYi Micro Hei",
  "Arial",
];

export const MULTILINE_ENV_KEYS = new Set<string>([
  "AI_MATCH_PROMPT",
  "BLOCKED_WORDS",
  "CUSTOM_MERGE_RULES",
  "TITLE_MAPPING_TABLE",
  "AUTO_MATCH_MAPPING_TABLE",
  "TITLE_PLATFORM_MAP",
  "ANIME_TITLE_FILTER",
  "EPISODE_TITLE_FILTER",
  "TITLE_NOISE_FILTER",
  "DANMU_OFFSET",
  "VOD_SERVERS",
  "IP_BLACKLIST",
  "SSRF_ALLOW_CIDRS",
]);

/** 引擎离线时的回退配置元信息（在线时由服务端 envVarConfig 实时覆盖）。 */
export const FALLBACK_ENV_META: Record<string, EnvVarMeta> = {
  TOKEN: { category: "api", type: "text", sensitive: true, description: "API 访问令牌，默认 87654321" },
  FAVORITE_REQUIRE_ADMIN: { category: "api", type: "boolean", description: "收藏写入与管理是否必须使用管理员权限" },
  LOCAL_DANMU_NOT_REQUIRE_ADMIN: { category: "api", type: "boolean", description: "允许普通令牌上传和删除本地弹幕" },
  RATE_LIMIT_MAX_REQUESTS: { category: "api", type: "number", min: 0, max: 600, description: "同一 IP 每分钟最大请求次数，0 为不限流" },
  SOURCE_ORDER: { category: "source", type: "multi-select", options: SOURCE_CATALOG.map((s) => s.id), description: "数据源查询顺序" },
  MERGE_SOURCE_PAIRS: { category: "source", type: "multi-select", options: SOURCE_CATALOG.filter((s) => s.mergeable).map((s) => s.id), description: "多源合并分组配置" },
  CUSTOM_MERGE_RULES: { category: "source", type: "text", description: "自定义合并与阻断规则" },
  OTHER_SERVER: { category: "source", type: "text", sensitive: true, description: "第三方弹幕服务器地址" },
  CUSTOM_SOURCE_API_URL: { category: "source", type: "text", sensitive: true, description: "自定义弹幕源 API 地址" },
  VOD_SERVERS: { category: "source", type: "text", sensitive: true, description: "VOD 站点配置，格式 名称@URL" },
  VOD_RETURN_MODE: { category: "source", type: "select", options: ["fastest", "all"], description: "VOD 站点返回模式" },
  VOD_REQUEST_TIMEOUT: { category: "source", type: "number", min: 5000, max: 30000, description: "VOD 单站超时时间（毫秒）" },
  BILIBILI_COOKIE: { category: "source", type: "text", sensitive: true, description: "B 站登录 Cookie" },
  DOUBAN_COOKIE: { category: "source", type: "text", sensitive: true, description: "豆瓣登录 Cookie，降低风控" },
  YOUKU_CONCURRENCY: { category: "source", type: "number", min: 1, max: 16, description: "优酷分片并发数" },
  TENCENT_CONCURRENCY: { category: "source", type: "number", min: 1, max: 200, description: "腾讯分片并发数" },
  IQIYI_CONCURRENCY: { category: "source", type: "number", min: 1, max: 200, description: "爱奇艺分片并发数" },
  DANDANPLAY_ACCOUNT: { category: "source", type: "text", sensitive: true, description: "NipaPlay 中转弹弹play 账号" },
  DANDANPLAY_PASSWORD: { category: "source", type: "text", sensitive: true, description: "NipaPlay 中转弹弹play 密码" },
  PLATFORM_ORDER: { category: "match", type: "multi-select", options: PLATFORM_CATALOG.map((p) => p.id), description: "自动匹配优选平台顺序" },
  TITLE_PLATFORM_MAP: { category: "match", type: "map", description: "按剧名优选来源：剧名->平台" },
  ANIME_TITLE_SIMPLIFIED: { category: "match", type: "boolean", description: "搜索时将繁体剧名自动转为简体" },
  TITLE_TO_CHINESE: { category: "match", type: "boolean", description: "自动匹配时将外语标题转为中文（需 TMDB Key）" },
  STRICT_TITLE_MATCH: { category: "match", type: "boolean", description: "仅匹配开头一致或完全相等的剧名" },
  ENABLE_ANIME_EPISODE_FILTER: { category: "match", type: "boolean", description: "手动搜索时过滤预告、花絮等非正片" },
  USE_BANGUMI_DATA: { category: "match", type: "boolean", description: "启用 Bangumi Data 动画元数据辅助" },
  AI_BASE_URL: { category: "match", type: "text", description: "OpenAI 兼容接口地址" },
  AI_MODEL: { category: "match", type: "text", description: "模型名称" },
  AI_API_KEY: { category: "match", type: "text", sensitive: true, description: "AI API 密钥" },
  AI_MATCH_PROMPT: { category: "match", type: "text", description: "AI 匹配自定义提示词" },
  BLOCKED_WORDS: { category: "danmu", type: "text", description: "屏蔽词列表" },
  GROUP_MINUTE: { category: "danmu", type: "number", min: 0, max: 30, description: "分钟内合并去重，0 表示不按分钟合并" },
  DANMU_LIMIT: { category: "danmu", type: "number", min: 0, max: 100, description: "限制弹幕总数（单位：千条，0 不限制）" },
  DANMU_SIMPLIFIED_TRADITIONAL: { category: "danmu", type: "select", options: ["default", "simplified", "traditional"], description: "弹幕文字简繁转换" },
  CONVERT_TOP_BOTTOM_TO_SCROLL: { category: "danmu", type: "boolean", description: "将顶部与底部弹幕转为滚动弹幕" },
  CONVERT_COLOR: { category: "danmu", type: "select", options: ["default", "white", "color"], description: "弹幕色彩转换策略" },
  LIKE_SWITCH: { category: "danmu", type: "boolean", description: "在弹幕后附加高赞数标记" },
  DANMU_OFFSET: { category: "danmu", type: "text", description: "弹幕时间偏移配置" },
  HONGGUO_MERGE_ALL_EPISODES: { category: "danmu", type: "boolean", description: "红果短剧合并全集弹幕" },
  DANMU_OUTPUT_FORMAT: { category: "danmu", type: "select", options: ["json", "xml", "ass"], description: "默认弹幕输出格式" },
  DANMU_PUSH_URL: { category: "danmu", type: "text", sensitive: true, description: "默认推送至外部播放器的地址前缀" },
  LOCAL_CACHE_ENABLED: { category: "cache", type: "boolean", description: "本地文件缓存开关" },
  SEARCH_CACHE_MINUTES: { category: "cache", type: "number", min: 0, max: 120, description: "搜索结果缓存时间（分钟）" },
  COMMENT_CACHE_MINUTES: { category: "cache", type: "number", min: 0, max: 120, description: "弹幕内容缓存时间（分钟）" },
  COMMENT_CACHE_MIN_COUNT: { category: "cache", type: "number", min: 0, max: 10000, description: "低于此条数时忽略缓存重拉" },
  COMMENT_CACHE_PERSIST: { category: "cache", type: "boolean", description: "开启二级压缩持久化缓存" },
  BANGUMI_DATA_CACHE_DAYS: { category: "cache", type: "number", min: 0, max: 30, description: "Bangumi Data 缓存天数" },
  REMEMBER_LAST_SELECT: { category: "cache", type: "boolean", description: "自动匹配时优先沿用上次手动选择" },
  MAX_LAST_SELECT_MAP: { category: "cache", type: "number", min: 10, max: 1000, description: "偏好记忆条数上限" },
  MAX_ANIMES: { category: "cache", type: "number", min: 100, max: 1000, description: "动漫缓存上限" },
  LOCAL_REDIS_URL: { category: "cache", type: "text", sensitive: true, description: "本地 Redis 连接地址" },
  UPSTASH_REDIS_REST_URL: { category: "cache", type: "text", sensitive: true, description: "Upstash Redis REST URL" },
  UPSTASH_REDIS_REST_TOKEN: { category: "cache", type: "text", sensitive: true, description: "Upstash Redis Token" },
  LOG_LEVEL: { category: "system", type: "select", options: ["debug", "info", "warn", "error"], description: "引擎运行日志级别" },
  PROXY_URL: { category: "system", type: "text", sensitive: true, description: "代理或反代服务器地址" },
  TMDB_API_KEY: { category: "system", type: "text", sensitive: true, description: "TMDB API 密钥（用于巴哈日文译名与外语转中文）" },
  NODE_TLS_REJECT_UNAUTHORIZED: { category: "system", type: "number", min: 0, max: 1, description: "HTTPS 证书校验开关（1 校验 / 0 忽略）" },
  IP_BLACKLIST: { category: "system", type: "text", sensitive: true, description: "IP 访问黑名单（支持 CIDR 与正则）" },
  SSRF_CHECK_MODE: { category: "system", type: "select", options: ["auto", "strict", "host-only"], description: "SSRF 出站校验模式" },
  SSRF_ALLOW_CIDRS: { category: "system", type: "text", description: "SSRF 额外放行网段" },
};

export const TRACE_STEP_STATUS_LABELS: Record<string, string> = {
  ok: "成功",
  empty: "无结果",
  hit: "命中",
  miss: "未命中",
  fail: "失败",
  skip: "跳过",
};

export const TRACE_FIELD_LABELS: Record<string, string> = {
  legacyRequestTitle: "清理前剧名",
  requestTitle: "翻译前剧名",
  q: "搜索词",
  keyword: "搜索词",
  season: "季",
  episode: "集",
  year: "年份",
  animeId: "剧集 ID",
  fileName: "文件名",
  sources: "检索源",
  rawCount: "原始候选",
  removedBy: "剔除项",
  filtersApplied: "启用的过滤",
  beforeCount: "过滤前数量",
  filteredCount: "过滤后数量",
  cachedCount: "缓存条数",
  hit: "命中",
  cacheKey: "缓存键",
  ttlMinutes: "有效期（分钟）",
  finalCount: "最终条数",
  searchCacheWritten: "写入搜索缓存",
  mergedCount: "合并后条数",
  crossSeasonApplied: "跨季扩展",
  mappingHit: "映射命中",
  candidate: "映射结果",
  mappingApplied: "应用映射",
  finalSubjectId: "最终剧集 ID",
  isMatched: "是否匹配",
  matchCount: "匹配条数",
  matchOrigin: "匹配来源",
  matched: "是否匹配",
  episodeId: "集 ID",
  title: "标题",
  matchedKey: "匹配键",
  origin: "规则来源",
  platform: "平台",
  rule: "命中规则",
  url: "地址",
  anime: "剧名",
  animeTitle: "剧名",
  episodeCount: "集数",
  commentId: "弹幕库 ID",
  episodeTitle: "集标题",
  format: "输出格式",
  duration: "视频时长",
  count: "数量",
  error: "错误",
  source: "源",
  removed: "已删除",
};

export interface ApiDebugSpec {
  id:
    | "searchAnime"
    | "searchEpisodes"
    | "matchAnime"
    | "getBangumi"
    | "getComment"
    | "getSegmentComment";
  name: string;
  method: "GET" | "POST";
  path: string;
  params: {
    name: string;
    label: string;
    required?: boolean;
    placeholder?: string;
    options?: string[];
  }[];
  hasBody?: boolean;
  bodyPlaceholder?: string;
}

export const API_DEBUG_SPECS: ApiDebugSpec[] = [
  {
    id: "searchAnime",
    name: "搜索动漫",
    method: "GET",
    path: "/api/v2/search/anime",
    params: [
      { name: "keyword", label: "关键词或播放链接", required: true, placeholder: "例如：葬送的芙莉莲" },
    ],
  },
  {
    id: "searchEpisodes",
    name: "搜索剧集",
    method: "GET",
    path: "/api/v2/search/episodes",
    params: [
      { name: "anime", label: "动漫名称", required: true, placeholder: "例如：葬送的芙莉莲" },
      { name: "episode", label: "集数（可选）", placeholder: "例如：1 或 movie" },
    ],
  },
  {
    id: "matchAnime",
    name: "自动匹配动漫",
    method: "POST",
    path: "/api/v2/match",
    params: [
      { name: "fileName", label: "文件名", required: true, placeholder: "例如：葬送的芙莉莲 S01E01" },
    ],
  },
  {
    id: "getBangumi",
    name: "获取番剧详情",
    method: "GET",
    path: "/api/v2/bangumi/:animeId",
    params: [{ name: "animeId", label: "动漫 ID", required: true, placeholder: "例如：236379" }],
  },
  {
    id: "getComment",
    name: "获取单集弹幕",
    method: "GET",
    path: "/api/v2/comment/:commentId",
    params: [
      { name: "commentId", label: "分集弹幕 ID", required: true, placeholder: "例如：10001" },
      { name: "format", label: "输出格式", options: ["json", "xml", "ass"] },
      { name: "duration", label: "附带时长", options: ["true", "false"] },
      { name: "segmentflag", label: "分片标志", options: ["true", "false"] },
    ],
  },
  {
    id: "getSegmentComment",
    name: "获取分片弹幕",
    method: "POST",
    path: "/api/v2/segmentcomment",
    params: [{ name: "format", label: "输出格式", options: ["json", "xml", "ass"] }],
    hasBody: true,
    bodyPlaceholder:
      '{"type":"qq","segment_start":0,"segment_end":30000,"url":"https://dm.video.qq.com/barrage/segment/..."}',
  },
];
