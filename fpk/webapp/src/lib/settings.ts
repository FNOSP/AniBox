/* [lc-1535] 从 App.tsx 拆出（纯搬移，逻辑与注释未改动）。 */
import { AppSettings } from "../types";
import { DEFAULT_LIQUID_AUDIO_PREFS, loadLiquidAudioPrefs, saveLiquidAudioPrefs } from "../components/liquid-theme/prefs";

export const DEFAULT_SETTINGS: AppSettings = {
  exitMode: "ask",
  perfMode: false,
  carouselLogo: true,
  // [lc-2247/lc-2293] 电影详情页版式默认 editorial（杂志双栏；经典留作可选）
  movieDetailStyle: "editorial",
  // [lc-2372] 首页轮播样式默认 misty：原有横滑版式，行为一字未改。
  //   spotlight = 新增的 Polaris「放映厅」样式，由用户在设置里切换。
  carouselStyle: "misty",
  // [lc-2396] 详情页版式默认 original：原有版式（剧集两栏 / 电影 editorial|classic），
  //   polaris = 新增的 Polaris 全屏详情页，剧集与电影共用同一套，由用户切换。
  detailStyle: "original",
  // [lc-2569] 网页端界面缩放默认 1.2：桌面版尺寸是给 Tauri 窗口（物理像素 ×0.75）
  //   设计的，浏览器全屏在 2K/4K 屏下同一套 px 明显偏小（用户连续反馈「UI 太小」）。
  //   与 63-large-screen.css 的 ≥1600px 断点叠加后：正文 17px×1.2≈20px、卡片 172×1.2≈206px。
  uiScale: 1.2,
  launchPage: "home",
  autoLogin: false,
  // [lc-1561] 自建弹幕接口默认开启：地址留空即用随包内置源（本地 danmu_api）
  danmuApiEnabled: true,
  // [lc-1753] 在线资源搜索默认关闭：需在设置面板知悉「不存储不分发资源」声明后手动开启
  webrsPanelEnabled: false,
  danmuApiBases: [],
  danmuApiBase: "",
  // [lc-2190] 发现页 IPTV 直播源默认留空 = 用内置默认地址（自托管 iPTV 部署）
  iptvSources: [],
  // [lc-2166] danmuDdFallbackBelow（兜底阈值）已随「三源全拉」退役删除
  // 弹幕引擎默认 node = 与接入前行为完全一致（Rust 侧 `danmu_engine` 默认同为 "node"）
  danmuEngine: "node",
  // [lc-1909] 播放打开方式：默认软件内播放（与 Rust 侧 player_open_mode 默认同口径）
  playerOpenMode: "window",
  // [lc-2057] 播放时自动隐藏主窗：默认关闭（保持原行为）
  hideMainOnPlay: false,
  // [lc-2220] 默认透明悬浮（与 Rust 侧 default_player_skin 同口径）
  playerSkin: "clear",
  // [lc-2075] 玻璃模糊默认开（与 Rust 侧 player_glass_blur 同口径）
  playerGlassBlur: true,
  // 界面不透明度（百分比）：默认 85，范围 60–100（Rust 侧 set_settings 同口径 clamp）
  uiOpacity: 85,
  // [liquid-theme] 主题切换音效默认关闭（需求明确要求）；音量 45%
  themeSound: DEFAULT_LIQUID_AUDIO_PREFS.enabled,
  themeSoundVolume: DEFAULT_LIQUID_AUDIO_PREFS.volume,
};

/* [liquid-theme] 主题音效是**纯前端**偏好：Rust 的 set_settings 白名单里没有这两键，
   走 IPC 会被回滚成旧值。所以单独存 localStorage（模块 prefs.ts），
   并在 App 启动时用它覆盖镜像里的默认值。 */
export function readThemeSoundPrefs(): { themeSound: boolean; themeSoundVolume: number } {
  const p = loadLiquidAudioPrefs();
  return { themeSound: p.enabled, themeSoundVolume: p.volume };
}

export function writeThemeSoundPrefs(patch: { themeSound?: boolean; themeSoundVolume?: number }): void {
  const cur = loadLiquidAudioPrefs();
  saveLiquidAudioPrefs({
    enabled: patch.themeSound ?? cur.enabled,
    volume: patch.themeSoundVolume ?? cur.volume,
  });
}
/** 平均亮度阈值（0..255）：> 阈值 = 亮底 → 深色 chrome */
