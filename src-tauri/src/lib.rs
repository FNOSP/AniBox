//! AniBox —— 自绘 UI + 直调飞牛 API + mpv 双层窗口内嵌。
//! 命令面向前端：配置 / 登录 / 媒体库 / 播放控制。

mod ai_title;
mod anilist;
mod anime_ids;
mod animeko_source;
mod access_code;
mod authx;
mod bgm;
mod bgm_account;
mod cloud115;
// [lc-1810] 多云盘资源库：夸克/百度/阿里/123/115 统一接入（LumiPlayer direct_cloud 口径）
mod cloud;
// [lc-2230] 厂商子系统按盘拆文件（cloud.rs 已过千行，新逻辑不再往里堆）：
//   cloud_123     —— 123 云盘的 K/V 签名 + 下载元数据缓存
//   cloud_guangya —— 光鸭（OAuth 设备码登录 + 列表 + 取链 + token 续期）
mod cloud_123;
mod cloud_guangya;
// [lc-2616] 阿里云盘桌面 OAuth + secp256k1 设备签名（网页扫码通道 2024 后已失效）
mod aliyun_oauth;
// [lc-2616] 网盘开放平台登录：115 设备码 + 百度/123 OAuth 授权码（构建期注入应用凭据）
mod cloud_oauth;
// [lc-1811] 云盘直链本地续签代理 + ffmpeg HLS 本地转码（播放中途换链）
mod cloud_proxy;
// [lc-2568] 网盘文件名解析器：多候选标题 + 文件夹兜底 + 技术标签剔除（思路借鉴 boxplayer
// mediaFileNormalizer，实现自写，见文件头）。从 cloud_library.rs 拆出以便单测独立跑。
mod cloud_parse;
// [lc-2574] 统一来源抽象：网盘 / WebDAV / 媒体服务器收敛成同一个 list 入口，
// 扫描器只认 SourceEntry，不再写死某一家（加新来源只补一个分派分支）。
mod cloud_source;
mod cloud_match;
mod cloud_library;
// [lc-2597] 网盘库冒充飞牛库：guid 分流 + 索引 → 飞牛形状（详见模块头注释）
mod cloud_as_fn;
// Microsoft Store 商店版编译开关 + MSIX 只读安装目录适配
mod store_edition;
mod jav_library;
mod jav_dict;
mod jav_settings;
// [lc-2078] 短剧车道（guoapp「红果鉴」Go 核心 duanju_core FFI 接入）
#[cfg(not(feature = "store"))]
mod duanju;
// [lc-2238] 短剧弹幕（核心 danmaku op → ASS 字幕文件，随集缓存）
#[cfg(not(feature = "store"))]
mod duanju_danmaku;
// [lc-1811] WebDAV 媒体源（多账号 + PROPFIND 浏览 + Basic Auth 播放 + 随片字幕）
mod webdav;
// [lc-2345] Emby / Jellyfin 媒体服务器（API 同源，一份实现两种服务）
mod emby;
// [lc-2614] 媒体服务器冒充飞牛库：Emby API 现场映射成飞牛形状（不落本地索引）。
// 与 cloud_as_fn 并列 —— 网盘靠「扫描 + 刮削」，媒体服务器靠「服务端元数据直读」。
mod emby_as_fn;
// [lc-1820] AI 增强可选组件（RIFE Vulkan 运行时：软件内下载/状态/删除）
mod enhance;
mod rtx;
// [lc-2332] 公共评论（作品级）：服务端 inbox.690075.xyz，协议见 docs/community-comments-api.md
mod community;
// [lc-2402] 社区 v2 账号（邮箱+密码 / 邮箱验证码 / 设备会话）：协议见 docs/community-v2-design.md
mod community_auth;
// [lc-2442] 社区图片管线（压缩/暂存/上传）：协议见 docs/community-v2-design.md §4.4/§6.5
mod community_images;
// [lc-2445] 社区 v2 内容（发帖/信息流/作品聚合/评论/通知）：协议见 §4.5
mod community_content;
// [lc-2446] 社区 v2 P4：举报 + 管理（仅 role=admin；服务端 requireAdmin 二次校验）
mod community_admin;
// [lc-2244] 组件包进程内解压：原先外调 pwsh Expand-Archive，而 pwsh 不是 Windows
// 自带组件 —— 干净机器上报「启动解压失败: program not found」，下载必然失败。
mod zip_extract;
// [lc-2244] 显卡名探测：原先同样外调 pwsh（查注册表显示适配器），改走 Win32
// EnumDisplayDevicesW，去掉最后一个运行期 pwsh 依赖。
mod gpu_info;
// mpv 硬件自适应渲染档位与低配自动降级
mod mpv_profile;
// 着色器持久化配置文件解析、治愈与格式化
mod shader_config;
// [bili-account] B 站账号（Cookie 读写/体检）+ Node 检测 + 一键自建弹幕源
mod bili_account;
// [bili-qr] B 站二维码扫码登录（generate/poll，Cookie 落盘复用 bili_account）
mod bili_qr;
mod config;
mod danmaku;
mod danmaku_shim;
mod danmaku_sources;
mod detail_artwork;
mod detail_artwork_cmd;
// [lc-2348] 弹幕屏蔽（类型 + 屏蔽词）读写：桌面端首个真实编辑入口，
// 写 danmaku_block_types.json / danmaku_blacklist.txt 并热通知 Lua 重载。
mod danmaku_filter;
// [lc-2354] 画廊：外网二次元图库（safebooru）+ 本地图片扫描。侧边栏「画廊」页的数据源。
mod gallery;
// [lc-2356] Pixiv 图库源：排行/搜索/详情**不需要登录**（实测 www.pixiv.net 的
// ranking.php 与 ajax/* 直连可用）；登录态功能由每用户自带 refresh_token 解锁。
mod pixiv;
pub mod subtitle_sources;
mod subtitle_memory;
mod disk_cache;
// [lc-1651] 本地收藏（侧边栏「收藏」写入端；飞牛 item/favorite 在本机 NAS 上未实现）
mod favorites;
// [lc-1599] 应用内反馈（工单制）：提交/列表/会话/回复（脱敏与本地索引见 feedback.rs 头部）
mod feedback;
mod fnapi;
mod nas_service;
mod nas_iptv;
mod nas_duanju;
// [progress] 把播放进度回传飞牛 `play/record`（「继续观看」的数据源；旧项目同名链路）
mod fnos_progress;
// [lc-1851] FN ID（飞牛 ID / FN Connect）远程登录：OAuth 窗口 + 伪导航信号（旧项目移植）
mod fnid;
// [lc-2004] nvidia_sm（N 卡 Smooth Motion NVAPI DRS 注册）已删除：SM 档实测与内核
// Vulkan 呈现上下文冲突（紫屏/黑屏）永不支持，模块无任何调用点。
// [gamepad] 全局手柄：原生 gilrs 后台轮询（mpv/PotPlayer 前台时同样可用）
mod gamepad;
// [lc-1615] 本地播放历史（观影记录页数据源之一）：history.json 落盘 + 与飞牛 play/list 合并
mod history;
// [lc-2190] 发现页 IPTV 栏：自托管 iPTV（akiralereal/iptv）播放列表（取+解析+播，地址可配置）
#[cfg(not(feature = "store"))]
mod iptv;
#[cfg(not(feature = "store"))]
mod iptv_parser;
mod libmpv;
// [library-cover] 首页媒体库卡片自定义封面：app_data_dir 落盘 + /__cover 协议读取
mod libcover;
// [lc-1701] 演员页「入库状态」：作品批量与飞牛媒体库比对（强标识 + 归一化标题/年份）
mod libmatch;
// [lc-2081] HEIC 封面解码（短剧车道，libde265 随包 DLL）
mod heic;
mod imgproto;
mod migrate;
// [lc-1720] 手动获取元数据：本地按剧 guid 覆盖飞牛返回（不写飞牛）
mod metadata_override;
mod mirror_sign;
mod mpv;
mod nas_subtitle;
// [lc-1900] 子进程探活/终止：纯 Win32 API，退出路径不再 spawn tasklist/taskkill
// （关机阶段 CreateProcess 会 0xc0000142 弹错误框 → 反噬成「ANIBOX 阻止关机」）
mod winproc;
// [lc-1900] Windows 会话结束（关机/重启/注销）兜底：收子进程 + 秒回 WM_QUERYENDSESSION
#[cfg(target_os = "windows")]
mod winshutdown;
// [lc-1907] mpv 窗口 owner 收编（原型 v1）：挂 owner + 跟随主窗口移动 + DWM 圆角
#[cfg(target_os = "windows")]
mod mpvwin;
// 软件内一体播放窗口引擎（路线 A：整窗 1:1 原位无缝交接 + 原生单窗拖动 + 热驻留）
mod mpv_integrated;
// [speed] 按剧集（item guid）持久化 mpv 播放速度（app_data_dir/playback-speed.json）
mod playback_speed;
// [player] 统一播放启动封装（mpv / 本机 PotPlayer）+ 本地 HTTP relay
mod player;
// PotPlayer 整季连播切集追踪（窗口标题 + 本地 HTTP relay 活跃流双通道 + 防串集护栏）
mod potplayer_track;
mod proxy;
mod tmdb;
// [mdblist] 多平台聚合评分（TMDB / IMDb / 烂番茄 / Letterboxd / Trakt，走自建中转统一缓存）
mod mdblist;
// [discover-hub] 桌面端 Trakt 接入（OAuth 设备流 + 加密落盘 + 公开发现 + 追剧/历史同步）
mod trakt;
mod trakt_sync;
// [update] 全量更新（自建下载器 + NSIS）+ 前端资源热补丁覆盖层（fntvweb 协议）
mod update;
mod update_cache;
// [lc-1663] 匿名使用统计（心跳上报，移植自旧项目 usageStats.ts）
mod usage_stats;
mod watched;
// [lc-2336] TVBox 配置导入：单链接 → 抽苹果CMS(JSON/XML) + T4 + drpy JS + 直播源
#[cfg(not(feature = "store"))]
mod tvbox;
#[cfg(not(feature = "store"))]
mod tvbox_drpy;
#[cfg(not(feature = "store"))]
mod tvbox_t4;
#[cfg(not(feature = "store"))]
mod tvbox_xml;
// [lc-2629] 资源搜索（PanHub 聚合）+ 资源站点导航，合并自 BoxPlayer 的「搜索全网」与「资源网站」
#[cfg(not(feature = "store"))]
mod resource_search;
#[cfg(not(feature = "store"))]
mod sorani;
#[cfg(not(feature = "store"))]
mod webrs;
// [lc-1747] webrs 常驻隐藏 WebView 单例服务（嗅探 / 反爬验证共用基建）
#[cfg(not(feature = "store"))]
mod webrs_webview;
// [webview2] Windows WebView2 Runtime 检测 + 应用内下载兜底（见模块头注释）
mod webview2;
// [title] 展示标题繁 → 简（仅 mpv/#EXTINF 等展示字段，匹配元数据保持原文）
mod zh;

/// 详情页条目的落盘 TTL：**30 天**（用户指定：点进剧集详情页拉取的元数据本地缓存 30 天，不重复拉取）。
/// 覆盖：飞牛条目详情（简介、剧照、演职员、集号等静态元数据）。
/// 过期也不清空 —— 命中逻辑同 disk_cache（TTL 内直出、过期则回源）。
/// 想立刻更新：点详情页顶栏 ⟳ 或设置面板「清理缓存」。
const DETAIL_TTL_SECS: u64 = 30 * 24 * 3600;
/// [lc-1578] **季/集列表**的落盘 TTL —— 与上面的 item 详情**刻意分开**：
///   · item 详情是重请求（简介/海报/演职/评分全在里面），值得 120 天长缓存；
///   · 季/集列表**随"新集入库"变化**，长缓存必然显示旧集数。事故：`detail:episodes` 沿用
///     120 天 TTL ⇒ 用户在飞牛里补了第 3 集，App 仍返回缓存里的 2 集（实测缓存 17:04 写入、
///     23:25 仍被命中返回），用户报「飞牛里三集、软件只显示两集」。
/// 用户定的节奏：**10 分钟一刷** —— 10 分钟内的来回切页仍走缓存（吸收 React 双挂载/反复进退），
/// 新集最多滞后 10 分钟。
const DETAIL_LIST_TTL_SECS: u64 = 10 * 60;

use config::Config;
use serde_json::{json, Value};
use std::sync::Arc;
use tauri::{AppHandle, Emitter, Manager, State};
use tokio::sync::{Mutex, RwLock};

pub struct AppState {
    pub config: RwLock<Config>,
    pub mpv: Mutex<Option<Arc<mpv::MpvSession>>>,
    pub proxy_child: Mutex<Option<std::process::Child>>,
    /// 弹幕服务兼容子进程槽位（已全面转为纯 Rust 监听 22347，仅保留退出清理兜底）
    pub danmaku_child: Mutex<Option<std::process::Child>>,
    /// [player] 当前由本应用拉起的 PotPlayer PID（用于新播放前/退出时清理）
    pub potplayer_pid: Mutex<Option<u32>>,
    /// 最近一次前端主题（player_stop 后恢复 SWCA 染色用）
    pub last_light: std::sync::Mutex<Option<bool>>,
    /// Windows DWM 系统圆角（DWMWA_WINDOW_CORNER_PREFERENCE）是否生效（Win10 等不支持时为 false，前端回退 CSS 圆角）
    pub win_system_round_corner: std::sync::atomic::AtomicBool,
    /// Windows DWM 系统亚克力底板（DWMWA_SYSTEMBACKDROP_TYPE）是否生效（Win10/Win11 21H2/FNTV_NO_ACRYLIC=1 时为 false，前端自动切实色避免壁纸锐利透出）
    pub win_system_backdrop: std::sync::atomic::AtomicBool,
}

impl Default for AppState {
    fn default() -> Self {
        AppState {
            config: RwLock::new(Config::default()),
            mpv: Mutex::new(None),
            proxy_child: Mutex::new(None),
            danmaku_child: Mutex::new(None),
            potplayer_pid: Mutex::new(None),
            last_light: std::sync::Mutex::new(None),
            win_system_round_corner: std::sync::atomic::AtomicBool::new(false),
            win_system_backdrop: std::sync::atomic::AtomicBool::new(false),
        }
    }
}

// ───────────────────────── 配置 ─────────────────────────

/// [lc-1785] 内置浏览器窗口（可见 WebView）：打开外部注册/管理页（首个使用方：
/// OpenSubtitles Api-Key 注册）。同 label 单例复用——已开则导航到新 URL 并前置。
/// · additionalBrowserArgs 与主窗完全一致（0x8007139F 对齐红线，见 webrs_webview.rs）；
/// · 外部页面不经 IPC，capability 无需放行；关闭由用户自理（随 App 退出销毁）。
#[tauri::command]
async fn open_browser_window(app: AppHandle, url: String, title: String) -> Result<(), String> {
    use tauri::Manager;
    const LABEL: &str = "app-browser";
    if let Some(w) = app.get_webview_window(LABEL) {
        // 已开：导航 + 前置（eval 异步发火即可，失败不致命——用户可手动刷新）
        let u = url.replace('\\', "\\\\").replace('\'', "\\'");
        let _ = w.eval(&format!("location.href='{u}'"));
        let _ = w.set_focus();
        return Ok(());
    }
    let mut b = tauri::webview::WebviewWindowBuilder::new(
        &app,
        LABEL,
        tauri::WebviewUrl::External(url.parse().map_err(|e| format!("URL 非法: {e}"))?),
    )
    .title(&title)
    .inner_size(980.0, 1040.0)
    .min_inner_size(640.0, 560.0)
    .center();
    if let Some(args) = crate::store_edition::main_window_browser_args(&app) {
        b = b.additional_browser_args(&args);
    }
    b.build().map(|_| ()).map_err(|e| format!("打开内置浏览器失败: {e}"))
}

#[tauri::command]
async fn get_config(state: State<'_, AppState>) -> Result<Config, String> {
    Ok(state.config.read().await.clone())
}

#[tauri::command]
async fn save_config(app: AppHandle, state: State<'_, AppState>, config: Config) -> Result<(), String> {
    // [lc-1623] 防误伤（BGM 与飞牛解耦）：这是**整份覆盖**配置的写入口（登录页在用）。
    // BGM 的账号三件套（token / 用户名 / 记忆开关）属于 BGM 自己的账号状态，
    // **只能**由 bgm_account_bind / unbind / set_remember 修改。飞牛登录、设置面板、
    // 登录页等任何 save_config 都一律保留当前值 —— 前端 Config 是挂载时的旧快照，
    // 允许它回写会把刚绑定的 token 冲掉（用户报「莫名退出账号」的根因之一）。
    let mut config = config;
    let old_engine = crate::danmaku::resolve_engine(&*state.config.read().await).to_string();
    {
        let cur = state.config.read().await;
        config.bgm_token = cur.bgm_token.clone();
        config.bgm_username = cur.bgm_username.clone();
        config.bgm_remember = cur.bgm_remember;
        // [访问码] 只能由 login / logout 流程维护；登录页整份快照回写不得冲掉当前值
        config.access_code = cur.access_code.clone();
        // [lc-1661] 日志设置只能由 feedback_log_settings_set 修改（前端 Config 快照不含/易过期）。
        config.log_debug = cur.log_debug;
        config.log_modules = cur.log_modules.clone();
        // [lc-1662] 匿名统计开关只能由 usage_stats_set 修改
        config.usage_stats_enabled = cur.usage_stats_enabled;
        // [lc-1663] 统计运行态（匿名 ID / 上次上报 / 欠报）同样只由统计模块维护
        config.usage_stats_anon_id = cur.usage_stats_anon_id.clone();
        config.usage_stats_last_ping_day = cur.usage_stats_last_ping_day.clone();
        config.usage_stats_last_ping_ok = cur.usage_stats_last_ping_ok;
        config.usage_stats_pending_days = cur.usage_stats_pending_days.clone();
        // [gamepad] 手柄设置只能由 set_settings 修改（登录页的整份 Config 快照不含/易过期）
        config.gamepad_enabled = cur.gamepad_enabled;
        config.gamepad_deadzone = cur.gamepad_deadzone;
        config.gamepad_direction_threshold = cur.gamepad_direction_threshold;
        config.gamepad_repeat_delay = cur.gamepad_repeat_delay;
        config.gamepad_repeat_interval = cur.gamepad_repeat_interval;
        // 弹幕引擎只能由 set_settings 修改（登录页快照缺该字段时会被 serde default
        // 静默写回 "node"，把用户设的 rust 重置掉）
        config.danmu_engine = cur.danmu_engine.clone();
        // 自建源开关/地址同样只由 set_settings 修改（避免登录页旧快照把用户配置冲掉）
        config.danmu_api_enabled = cur.danmu_api_enabled;
        config.danmu_api_base = cur.danmu_api_base.clone();
        config.danmu_api_bases = cur.danmu_api_bases.clone();
        // [lc-1800] 设置面板拥有的其余字段一律保留现值——登录页的 Config 是**挂载时刻的旧快照**，
        // 整份回写会把用户后来在设置面板里改的值静默翻回旧值（用户报「在线资源搜索总是自动关闭」
        // 的根因：开 true 后走一次重新登录，快照 false 写回）。登录页只准写登录语义字段
        // （server/username/password/access_code/auto_login/mpv_path/proxy_path）。
        config.webrs_panel_enabled = cur.webrs_panel_enabled;
        config.exit_mode = cur.exit_mode.clone();
        config.perf_mode = cur.perf_mode;
        config.carousel_logo = cur.carousel_logo;
        config.hd_stills_4k = cur.hd_stills_4k;
        // [lc-2293] 电影详情页版式同样只由 set_settings 修改（lc-2247 加入时漏了这条，
        // 登录页旧快照回写会把用户手选的 classic 冲回默认值）
        config.movie_detail_style = cur.movie_detail_style.clone();
        // [lc-2372] 首页轮播样式与详情页版式同样只由 set_settings 修改（防登录页旧快照冲掉手选值）
        config.carousel_style = cur.carousel_style.clone();
        config.detail_style = cur.detail_style.clone();
        config.launch_page = cur.launch_page.clone();
        config.player_kind = cur.player_kind.clone();
        config.potplayer_path = cur.potplayer_path.clone();
        // [lc-1907] mpv 窗口 owner 收编开关只由 set_settings 修改（登录页整份快照不含该键）
        config.mpv_window_owner = cur.mpv_window_owner;
        // [lc-1909] 播放打开方式只由 set_settings 修改（登录页整份快照不含该键）
        config.player_open_mode = cur.player_open_mode.clone();
        // 软件内一体播放开关同样只由 set_settings 修改（防登录页快照覆写）
        config.player_integrated = cur.player_integrated;
        // mpv_path：mpv-local 模式的自定义路径由设置面板维护；登录页高级项不再回写
        //（随包/自动探测路径在启动时由 resolve_bundled_paths 重算，保护现值无副作用）
        config.mpv_path = cur.mpv_path.clone();
        config.ui_opacity = cur.ui_opacity;
        // [lc-1788~1791] 弹弹play 自定义凭证 / 字幕源密钥 / ACG / SubHD 账号
        config.danmu_dd_app_id = cur.danmu_dd_app_id.clone();
        config.danmu_dd_app_secret = cur.danmu_dd_app_secret.clone();
        config.sub_assrt_token = cur.sub_assrt_token.clone();
        config.sub_osub_key = cur.sub_osub_key.clone();
        config.acg_user = cur.acg_user.clone();
        config.acg_pass = cur.acg_pass.clone();
        config.subhd_email = cur.subhd_email.clone();
        config.subhd_pass = cur.subhd_pass.clone();
    }
    config::save(&app, &config).await?;
    // [lc-1661] 日志设置随整份配置保存后同步到运行态（本函数保留旧值，实际不会变，稳妥起见仍同步）
    libmpv::apply_settings(config.log_debug, config.log_modules.clone());
    // [lc-1561] 自建弹幕接口配置桥给 Node 侧客户端（改完立即生效，见 write_danmu_config）
    danmaku_shim::write_danmu_config(&config)?;
    // [lc-1561] 同步 Lua 侧闸门（只写开关、绝不写地址，见 sync_lua_gate 注释）
    danmaku_shim::sync_lua_gate_for_app(
        &app,
        &config.mpv_path,
        config.danmu_api_enabled,
        &crate::danmaku::effective_base(&config),
    );
    *state.config.write().await = config;
    // 弹幕已全面转为纯 Rust：保留配置字段但不再触发旧引擎切换
    let _ = old_engine;
    Ok(())
}

/// [lc-1561] 测试某个自建弹幕接口地址是否可达（设置面板「测试连接」）。
///
/// 用与客户端相同的口径：请求 `/api/v2/search/anime?keyword=…` 只看**能否连通 + 是否返回
/// JSON**（不校验搜索结果，那是业务）。返回人话结论，对齐主仓库 testConnection 的提示风格。
#[tauri::command]
async fn test_danmu_api(_app: AppHandle, url: String) -> Result<String, String> {
    let base = url.trim().trim_end_matches('/');
    if base.is_empty() {
        return Err("已移除内置 Node.js danmu_api，请填写自建弹幕接口地址（留空时自动使用纯 Rust 的 B 站、腾讯、爱奇艺、弹弹play 弹幕）".into());
    }
    if !base.starts_with("http://") && !base.starts_with("https://") {
        return Err("地址需以 http:// 或 https:// 开头".into());
    }
    let api = format!("{base}/api/v2/search/anime?keyword=%E6%B5%8B%E8%AF%95");
    let client = match reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(12))
        .build()
    {
        Ok(c) => c,
        Err(e) => return Err(format!("构造请求失败: {e}")),
    };
    match client.get(&api).send().await {
        Ok(resp) => {
            let status = resp.status();
            let body = resp.text().await.unwrap_or_default();
            if !status.is_success() {
                return Ok(format!("❌ 服务返回 {status} —— 地址可达，但路径或 TOKEN 可能不对"));
            }
            if body.trim_start().starts_with('{') || body.trim_start().starts_with('[') {
                Ok("✅ 连接成功（服务返回了 JSON）".into())
            } else {
                Ok("⚠️ 地址可达，但返回的不是 JSON —— 确认填的是 danmu_api 服务地址（通常带 TOKEN 路径）".into())
            }
        }
        Err(e) => {
            let hint = if e.is_timeout() {
                "连接超时：服务未响应（确认容器在跑、端口正确）"
            } else if e.is_connect() {
                "连接被拒绝：服务未启动或端口不通"
            } else {
                "请求失败"
            };
            Ok(format!("❌ {hint} —— {e}"))
        }
    }
}

// ───────────────────────── 登录 / 会话 ─────────────────────────

/// [lc-2121] 登录失败冷却（按 `server|username` 记最近一次 -15 的时刻）。
/// 目的只有一个：**阻止客户端把账号试到封禁**。飞牛对连续密码错误会临时封禁账号，
/// 封禁期间即使密码正确也一律 -15 —— 用户看到的就是「更新后怎么都登不进去」。
///
/// 键 = `server|username`，值 = (失败时刻, 失败时用的密码指纹)。**指纹参与判定**：
/// 用户改了密码立刻放行（那正是我们要引导的动作），只有「同一份凭据连点」才被挡。
static LOGIN_FAIL_AT: std::sync::OnceLock<
    std::sync::Mutex<std::collections::HashMap<String, (std::time::Instant, u64)>>,
> = std::sync::OnceLock::new();
fn login_fail_map(
) -> &'static std::sync::Mutex<std::collections::HashMap<String, (std::time::Instant, u64)>> {
    LOGIN_FAIL_AT.get_or_init(|| std::sync::Mutex::new(std::collections::HashMap::new()))
}
/// 密码指纹：只需判断「是不是同一份凭据」，不用于安全用途。
fn pw_fingerprint(pw: &str) -> u64 {
    use std::hash::{Hash, Hasher};
    let mut h = std::collections::hash_map::DefaultHasher::new();
    pw.hash(&mut h);
    h.finish()
}
/// 冷却时长：30 秒足够让用户核对一次密码，又不至于像「2 分钟」那样劝退。
const LOGIN_COOLDOWN_SECS: u64 = 30;

/// 登录冷却键：统一按归一化服务器地址（全角冒号/首尾空白/去路径/补 http:// + 小写）
/// 与裁剪后的用户名构造，确保用户输入 `192.168.3.8:5666` 与端口探测/归一化后的
/// `http://192.168.3.8:5666` 在读写冷却表时始终命中同一个键。
fn login_cooldown_key(server: &str, username: &str) -> String {
    let norm = fnapi::normalize_server(server).to_ascii_lowercase();
    format!("{}|{}", norm.trim_end_matches('/'), username.trim())
}

/// 检查指定冷却键列表是否命中同凭据冷却；命中返回剩余等待秒数，过期或密码已改则自动清理。
fn check_login_cooldown(
    map: &mut std::collections::HashMap<String, (std::time::Instant, u64)>,
    keys: &[&str],
    fp: u64,
    now: std::time::Instant,
) -> Result<(), u64> {
    let mut blocked_remaining: Option<u64> = None;
    let mut stale_keys: Vec<String> = Vec::new();
    for &key in keys {
        if let Some((t, last_fp)) = map.get(key).copied() {
            let waited = now.saturating_duration_since(t).as_secs();
            if waited < LOGIN_COOLDOWN_SECS && last_fp == fp {
                let rem = LOGIN_COOLDOWN_SECS - waited;
                blocked_remaining = Some(blocked_remaining.map_or(rem, |prev| prev.max(rem)));
            } else {
                stale_keys.push(key.to_string());
            }
        }
    }
    for k in stale_keys {
        map.remove(&k);
    }
    match blocked_remaining {
        Some(rem) => Err(rem),
        None => Ok(()),
    }
}

/// 写入 `-15` 登录失败冷却（同时覆盖原始归一化键与探测/重定向后的最终键）。
fn record_login_cooldown(
    map: &mut std::collections::HashMap<String, (std::time::Instant, u64)>,
    keys: &[&str],
    fp: u64,
    now: std::time::Instant,
) {
    for &key in keys {
        if !key.is_empty() {
            map.insert(key.to_string(), (now, fp));
        }
    }
}

/// 登录成功后清空关联的失败冷却记录。
fn clear_login_cooldown(
    map: &mut std::collections::HashMap<String, (std::time::Instant, u64)>,
    keys: &[&str],
) {
    for &key in keys {
        map.remove(key);
    }
}

/// 当前配置是否具备可调用飞牛 API 的有效会话（server 与 token 均非空）。
fn has_fnos_session(server: &str, token: &str) -> bool {
    !server.trim().is_empty() && !token.trim().is_empty()
}

/// 把 `fnapi::call_inner` 透出的原始业务错误串（`HTTP 200 code=-15: Password Incorrect` 之类）
/// 翻译成用户能看懂的登录提示。飞牛错误码见 fnOS 影视接口：
///   -15 PasswordIncorrect / -6 账号不存在 / -1 参数非法 / 5000 invalid sign。
/// 未识别的码原样返回（保留排查信息，不吞细节）。
fn friendly_login_error(raw: &str) -> String {
    let has = |c: &str| raw.contains(c);
    if has("code=-15") {
        // 飞牛对 -15 只有一句 `Password Incorrect`，**它本身不区分「密码错」和「被节流锁定」**
        // （锁定态体现在 manager/user/list 的 is_banned/banned_until，我们并没有查询它）。
        //
        // [lc-2121] 旧文案是「密码错误，或账号因多次登录失败被临时锁定……请等待约 2 分钟后再试」，
        // 它把两种完全不同的原因混在一句里，且隐含「等一下就好」——实测最坏后果是：
        // 用户密码确实错了 → 被引导反复试 → 触发/延长飞牛按账号的失败节流 → 连正确的密码
        // 也开始报 -15（"更新后无法登录" 的多例都是这条链）。所以这里改为：
        //   · 明确首选动作是**核对密码**（多数情况就是密码问题，尤其刚改过 NAS 密码）；
        //   · 明确「不要连续重试」，并给出确定性的等待时长；
        //   · 附上原始错误码，便于用户反馈时定位。
        return format!(
            "登录被拒绝（{}）。请先核对密码是否正确（NAS 网页端改过密码时要填新密码）。\
如果密码确认无误，可能是短时间内失败次数过多触发了飞牛账号节流：请停止尝试，等待约 10 分钟后再试一次，不要连续点击登录。",
            raw
        );
    }
    if has("code=-6") {
        return "账号不存在或未找到，请检查用户名。".to_string();
    }
    if has("code=-1") {
        return "用户名或密码格式不正确，请检查后重试。".to_string();
    }
    if has("code=5000") {
        return "请求签名失效，请重试。".to_string();
    }
    if has("HTTP 502") || has("HTTP 503") || has("HTTP 504") || has("网关/代理不可达") {
        return "无法连接到飞牛影视服务（HTTP 502/503/504 网关错误），请检查 NAS 是否在线、端口是否正确，以及 Tailscale/局域网连通状态。".to_string();
    }
    // 访问码门禁：接口被网关拦成门户 HTML（不是 JSON）。
    if has("返回了网页") || has("返回非 JSON") {
        return "登录被访问码门禁拦截（服务器返回网页）。请在登录页填写「访问码」后重试。".to_string();
    }
    raw.to_string()
}

/// 发起登录，返回登录响应 JSON（含 token）。
///
/// 与飞牛官方客户端（FlyNarwhal `login_view_model.dart`）、Fntv-Plus、本项目 Go 代理
/// 完全一致：`POST /v/api/v1/login`，body `{ app_name:"trimemedia-web", username,
/// password: **明文** }`（非明文密码在后端做 hash，客户端发原文）。
///
/// [lc-1876] 回归 v1 明文。曾一度改成「≥0.9.5 走 /v/api/v2/user/loginByPassword +
/// SHA-256」，但实测：① 该 v2 接口对 sha256 一律回 `-15 Password Incorrect`（不是 -1，
/// 说明它把这串当成密码比对了，算法根本不匹配）；② 旧版 fallback 判定用
/// `e.contains("code=-1")`，而 `code=-15` 恰好包含子串 `code=-1`，于是每次点登录都会
/// 先发 v2 再误判回退发一次 v1 明文——一次点击打两次，短时间内触发飞牛「多次登录失败
/// 临时封禁」，封禁期内即使密码正确也一律 -15。这就是「网页/官方 App 能登、本客户端
/// 一直报密码错」的真正成因。官方客户端至今仍是 v1 明文，故回退到单次明文登录。
async fn request_login_token(
    client: &fnapi::FnClient,
    server: &str,
    username: &str,
    password: &str,
) -> Result<Value, String> {
    let res = client
        .call(
            server,
            "/v/api/v1/login",
            "POST",
            "",
            Some(json!({ "app_name": "trimemedia-web", "username": username, "password": password })),
        )
        .await;
    if let Err(ref e) = res {
        crate::libmpv::trace(&format!("[login] v1 明文登录失败 (server={server}): {e}"));
    }
    res
}

#[tauri::command]
async fn login(
    app: AppHandle,
    state: State<'_, AppState>,
    server: String,
    username: String,
    password: String,
    access_code: Option<String>,
) -> Result<Value, String> {
    let raw = server.trim().to_string();
    let username = username.trim().to_string();
    if raw.is_empty() || username.is_empty() || password.is_empty() {
        return Err("请提供完整的登录信息。".into());
    }

    // [lc-2121] 本地失败节流闸门：飞牛对同一账号的连续密码错误会**临时封禁**
    // （封禁期间即使密码正确也一律 -15），一旦撞上就是「更新后一直登不进去」的体验。
    // 因此把「连续失败」管在客户端这一侧：**同一份凭据**在 -15 之后 30 秒内不再放行，
    // 逼用户停下来核对密码，而不是点在同一个封禁窗口里反复重试。
    // 密码一改就立刻放行（这正是我们要引导的动作）；不同账号互不影响；成功即清零。
    // 冷却键统一经 `login_cooldown_key` 归一化，避免用户输入 `192.168.3.8:5666` 与
    // 写入时的 `http://192.168.3.8:5666` 键不一致导致冷却失效。
    let fp = pw_fingerprint(&password);
    let raw_key = login_cooldown_key(&raw, &username);
    {
        let mut map = login_fail_map().lock().unwrap_or_else(|e| e.into_inner());
        if let Err(rem) = check_login_cooldown(&mut map, &[raw_key.as_str()], fp, std::time::Instant::now()) {
            return Err(format!(
                "刚才用同一份密码登录失败过，请先核对密码再试。为避免触发飞牛账号临时封禁，若密码确认无误请等待 {} 秒后再试一次（不要连续点击）。",
                rem
            ));
        }
    }

    // [端口探测] 对齐旧项目 auth.ts：裸填私有 IP 且未带端口时，试 fnOS 常见端口。
    let mut server = match fnapi::detect_fn_os_port(&raw).await {
        Some(port) => {
            let stripped = raw.replace('：', ":");
            let stripped = stripped
                .trim_start_matches("http://")
                .trim_start_matches("https://");
            let host = stripped.split('/').next().unwrap_or("").split(':').next().unwrap_or("");
            format!("http://{host}:{port}")
        }
        None => fnapi::normalize_server(&raw),
    };

    // [访问码] 与旧项目一致：非空时先向 fnOS 网关 /access_code_verify 预验证并建立会话；
    // 网关授权 Cookie 由 fnapi 的进程内会话表携带到后续登录/API 请求。
    let access_code = access_code.unwrap_or_default().trim().to_string();
    if !access_code.is_empty() {
        match access_code::establish(&server, &access_code).await {
            Ok(resolved) if !resolved.is_empty() => server = resolved,
            Ok(_) => {}
            Err(access_code::AccessCodeError::Rejected) => {
                return Err("访问码错误，请检查后重试。".into());
            }
            Err(access_code::AccessCodeError::Network(e)) => {
                return Err(format!(
                    "无法连接到访问码验证服务，请检查地址、证书或网络连接。（{e}）"
                ));
            }
        }
    }

    // 端口探测或访问码重定向可能改写最终地址：若与初始归一化键不同，发登录请求前再复核一次。
    let final_key = login_cooldown_key(&server, &username);
    if final_key != raw_key {
        let mut map = login_fail_map().lock().unwrap_or_else(|e| e.into_inner());
        if let Err(rem) = check_login_cooldown(
            &mut map,
            &[raw_key.as_str(), final_key.as_str()],
            fp,
            std::time::Instant::now(),
        ) {
            return Err(format!(
                "刚才用同一份密码登录失败过，请先核对密码再试。为避免触发飞牛账号临时封禁，若密码确认无误请等待 {} 秒后再试一次（不要连续点击）。",
                rem
            ));
        }
    }

    let client = fnapi::new_client();
    let data = match request_login_token(&client, &server, &username, &password).await {
        Ok(d) => {
            // 成功：清掉失败记录（初始输入键与最终地址键一并清理）
            let mut map = login_fail_map().lock().unwrap_or_else(|e| e.into_inner());
            clear_login_cooldown(&mut map, &[raw_key.as_str(), final_key.as_str()]);
            d
        }
        // 业务错误码（-15 密码错/临时锁定 / -6 账号不存在 / 门禁 HTML 等）统一翻成用户可读提示，
        // 不再把 `HTTP 200 code=-15: Password Incorrect` 这种原始串直接抛给前端。
        Err(e) => {
            // [lc-2121] **只对 -15 计冷却**：那是密码相关（含飞牛节流）的码，最怕反复重试；
            // -6/-1/5000/网络类不涉及账号节流，不该拖住用户。
            if e.contains("code=-15") {
                let mut map = login_fail_map().lock().unwrap_or_else(|e| e.into_inner());
                record_login_cooldown(
                    &mut map,
                    &[raw_key.as_str(), final_key.as_str()],
                    fp,
                    std::time::Instant::now(),
                );
            }
            return Err(friendly_login_error(&e));
        }
    };
    let token = data
        .get("token")
        .and_then(|t| t.as_str())
        .ok_or_else(|| "登录响应缺少 token".to_string())?
        .to_string();

    // 固化真实基址：80 端口会把 API 302 到实际端口（如 :17777），图片/播放都依赖它
    let server = client.resolve_final_base(&server, &token).await;

    let mut cfg = state.config.read().await.clone();
    cfg.server = server;
    cfg.username = username;
    cfg.token = token;
    cfg.access_code = access_code;
    config::save(&app, &cfg).await?;
    *state.config.write().await = cfg.clone();
    Ok(json!({ "ok": true }))
}

#[tauri::command]
async fn logout(app: AppHandle, state: State<'_, AppState>) -> Result<(), String> {
    // [lc-1623] 退出登录 = **只清飞牛侧**（会话 token），绝不动 `bgm_token` 与任何 BGM 追番状态：
    //   BGM 的登录态是独立的（cfg.bgm_token，见 bgm_account.rs），它的绑定/解绑只由
    //   bgm_account_bind / bgm_account_unbind 触发 —— 飞牛退出不该牵连它。
    // [lc-autologin] 退出必须「清干净鉴权字段」，否则重启会被静默重登绕过开关：
    //   · token：会话凭据，清空；
    //   · password：记住的密码，清空（否则登录页会拿它静默重登，退出等于没退）；
    //   · auto_login：关掉（退出后本就不该自动登录）。
    //   仅保留 server / username 供重新登录预填与「曾配置过」路由信号；访问码 access_code
    //   属网关配置不参与自动登录，保留以免用户重登时还得再找一次访问码。
    let mut cfg = state.config.read().await.clone();
    cfg.token = String::new();
    cfg.password = String::new();
    cfg.auto_login = false;
    config::save(&app, &cfg).await?;
    *state.config.write().await = cfg;
    Ok(())
}

#[tauri::command]
async fn check_session(state: State<'_, AppState>, app: AppHandle) -> Result<Value, String> {
    let mut cfg = state.config.read().await.clone();
    if cfg.token.is_empty() || cfg.server.is_empty() {
        return Err("未登录".into());
    }
    // [lc-autologin] 「自动登录」关闭时，不跨重启恢复持久化会话：
    //   即使 config.json 里还留着上次登录的 token，启动也必须停在登录页重新输入账号密码。
    //   token 只代表「本次会话凭据」，是否跨重启复用由 auto_login 决定 ——
    //   原实现只看 token 是否存在，导致「关了自动登录仍然自动进首页」。
    if !cfg.auto_login {
        return Err("已关闭自动登录，请在登录页重新登录。".into());
    }
    // [访问码] 对齐旧项目 winctrl.setupCookieRestore：启动时用持久化访问码重建网关会话。
    // 进程内 Cookie 表随重启清空，不重建的话已开访问码的服务器会把 /user/info 拦成门户 HTML。
    // 被拒绝 → 会话不可用，回登录页；网络失败 → 同样回登录页（登录页会回填访问码，点一次登录即可）。
    if !cfg.access_code.is_empty() {
        match access_code::establish(&cfg.server, &cfg.access_code).await {
            Ok(base) if !base.is_empty() && base != cfg.server => {
                cfg.server = base;
                let _ = config::save(&app, &cfg).await;
                *state.config.write().await = cfg.clone();
            }
            Ok(_) => {}
            Err(access_code::AccessCodeError::Rejected) => {
                return Err("访问码错误，请检查后重试。".into());
            }
            Err(access_code::AccessCodeError::Network(e)) => {
                return Err(format!("访问码会话重建失败：{e}"));
            }
        }
    }
    let client = fnapi::new_client();
    let data = client
        .call(&cfg.server, "/v/api/v1/user/info", "GET", &cfg.token, None)
        .await?;
    // 会话有效时顺手把重定向后的真实基址固化（老配置可能还停在 80 端口）
    let final_base = client.resolve_final_base(&cfg.server, &cfg.token).await;
    if final_base != cfg.server {
        cfg.server = final_base;
        let _ = config::save(&app, &cfg);
        *state.config.write().await = cfg;
    }
    Ok(data)
}

/// [lc-1993] 运行期会话探针：**不走** `check_session` 的启动策略（auto_login 开关、
/// 访问码重建都对运行中的会话无意义），只做一次 `/user/info` 鉴权探测。
/// 首页收到「登录已过期」时先用它分流：
///   · 通过 → 刚才只是单接口/网络偶发抖动，静默重拉首页即可；
///   · 失败 → 会话确实失效，跳登录页（登录页仍会按记住的密码静默重登一次）。
#[tauri::command]
async fn probe_session(state: State<'_, AppState>) -> Result<(), String> {
    let cfg = state.config.read().await.clone();
    if cfg.token.is_empty() || cfg.server.is_empty() {
        return Err(fnapi::ERR_AUTH_EXPIRED.to_string());
    }
    let client = fnapi::new_client();
    client
        .call(&cfg.server, "/v/api/v1/user/info", "GET", &cfg.token, None)
        .await
        .map(|_| ())
}

// ───────────────────────── 媒体库 / 条目 ─────────────────────────

#[tauri::command]
async fn get_media_libs(state: State<'_, AppState>) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    let fnos = if !has_fnos_session(&cfg.server, &cfg.token) {
        // [lc-2614] 未登录飞牛但接了 Emby：仍要能列出媒体库，不能因为飞牛侧失败整条空掉。
        Err("未登录飞牛".to_string())
    } else {
        client
            .call(&cfg.server, "/v/api/v1/mediadb/list", "GET", &cfg.token, None)
            .await
    };
    /* [lc-2597] 网盘库追进同一份列表。
       用户要求「媒体库显示和下面具体的媒体库卡片样式全部都和飞牛那样的」——
       唯一能做到「卡片样式一模一样」的方式就是**真的放进同一个数组**：
       首页媒体库条、库页、库横排全部走既有渲染，零分支。
       失败/没有网盘时保持原样返回（不因为网盘侧异常把飞牛库一起拖垮）。 */
    let mut v = match fnos {
        Ok(v) => v,
        Err(e) => {
            /* [lc-2614] 飞牛侧不可用（未登录 / 会话失效 / NAS 不通）时：
               **只要还有媒体服务器（或网盘）能出库，就返回它们的库**，
               而不是把错误抛给前端把整个首页打成错误态。
               用户报障「登录了 emby 但没有变成媒体库在首页展示」里就有一半是这个：
               仅靠 Emby 时 get_media_libs 直接 reject，首页一个字都不显示。

               一个来源都没有 → 原样把飞牛的错误抛上去（这才是真的没内容可看）。 */
            let mut only: Vec<Value> = Vec::new();
            only.extend(emby_as_fn::libs_as_json().await);
            only.extend(cloud_as_fn::libs_as_json());
            if only.is_empty() {
                return Err(e);
            }
            crate::libmpv::trace(&format!(
                "[lc-2614] 飞牛 mediadb/list 失败（{e}），仅返回媒体服务器/网盘库 {} 个",
                only.len()
            ));
            Value::Array(only)
        }
    };
    append_cloud_libs(&mut v);
    // [lc-2614] Emby/Jellyfin 库（与网盘库一样并进同一数组，前端零分支）
    append_emby_libs(&mut v).await;
    Ok(v)
}

/// [lc-2614] 把媒体服务器库追加到同一份库数组里（与 `append_cloud_libs` 同形状、同兜错）。
async fn append_emby_libs(v: &mut Value) {
    let libs = emby_as_fn::libs_as_json().await;
    /* [lc-2615] 无条件留痕：这里为空就意味着首页媒体库条不会有媒体服务器卡，
       而线上排查只能看到「首页什么都没有」。日志里必须能区分三种情况 ——
       ① 没配账号；② 配了但连不上（libs_as_json 内部已单独打点）；③ 算出来了但没并进响应。 */
    crate::libmpv::trace(&format!(
        "[lc-2615] append_emby_libs: 算出 {} 个库；响应形状 {}",
        libs.len(),
        match v {
            Value::Array(_) => "数组",
            Value::Null => "null",
            _ => "对象",
        }
    ));
    if libs.is_empty() {
        return;
    }
    merge_libs(v, libs, "emby_as_fn");
}

/// 把一批库条目并进「库数组」形态的响应（含 `null` / `{data:[]}` / `{list:[]}` 三种兜底）。
///
/// [lc-2614] 从 `append_cloud_libs` 里抽出 —— 网盘与媒体服务器走**同一套**合并逻辑，
/// 形状判定只维护一处（上一版 `cloud_as_fn` 就因为形状判定漏了 `Null` 而静默丢失）。
fn merge_libs(v: &mut Value, libs: Vec<Value>, who: &str) {
    if libs.is_empty() {
        return;
    }
    if v.is_null() {
        *v = Value::Array(libs);
        return;
    }
    let target = if v.get("data").map(|d| d.is_array()).unwrap_or(false) {
        v.get_mut("data")
    } else if v.get("list").map(|d| d.is_array()).unwrap_or(false) {
        v.get_mut("list")
    } else if v.is_array() {
        Some(v)
    } else {
        None
    };
    match target.and_then(|t| t.as_array_mut()) {
        Some(arr) => arr.extend(libs),
        None => {
            crate::libmpv::trace(&format!(
                "[{who}] mediadb/list 响应形状意外，{} 个库未能并入",
                libs.len()
            ));
        }
    }
}

/// 把网盘库追加到飞牛 `mediadb/list` 的响应里。
///
/// `mediadb/list` 的 `data` 直接是库数组（`get_media_libs` 前端按 `Lib[]` 消费），
/// 但个别版本会包成 `{list:[...]}` —— 两种形态都处理（判定见 `merge_libs`）。
fn append_cloud_libs(v: &mut Value) {
    // [lc-2600] 形态判定要覆盖全部可能（`Null` / `{data}` / `{list}` / 数组本身）——
    // 上一版 `else { None }` 会让库静默丢失，表现就是「首页媒体库那一栏没有网盘库」。
    merge_libs(v, cloud_as_fn::libs_as_json(), "cloud_as_fn");
}

/// [lc-1727] item/list 单页条数：默认 60（历史值），上限 200。
/// 前端「滚动加载更多」逐页取；这里只做区间收敛，避免误传 0/负数/巨大值把 NAS 拖死。
const ITEM_LIST_PAGE_SIZE: i64 = 60;
const ITEM_LIST_PAGE_SIZE_MAX: i64 = 200;

/// [lc-1727] 单页条数收敛：缺省/非法 → 60；正数 → 夹到 [1, 200]。
fn item_list_page_size(raw: Option<i64>) -> i64 {
    match raw {
        Some(n) if n > 0 => n.min(ITEM_LIST_PAGE_SIZE_MAX),
        _ => ITEM_LIST_PAGE_SIZE,
    }
}

/// [lc-1727] 分页终止判定（纯函数，前端 `shouldLoadMore` 同口径）：
/// - `loaded`：已累计的条目数（含本页）
/// - `total`：服务端返回的总数（None/0 = 未知）
/// - `page_size`：每页条数
///
/// 返回 true = 还应继续翻页。规则：
/// 1. total 已知（>0）且 loaded 已达标 → 停；
/// 2. 本页不足一页（loaded 不是 page_size 的整数倍）→ 停（最后一页）；
/// 3. 其余继续。
/// 空页（本页 0 条）由调用方直接判停 —— loaded 不变时这里无法区分「空页」与「整页」。
fn should_load_more(loaded: usize, total: Option<i64>, page_size: usize) -> bool {
    if page_size == 0 {
        return false;
    }
    if let Some(t) = total {
        if t > 0 && loaded as i64 >= t {
            return false;
        }
    }
    loaded % page_size == 0
}

/// 条目分页查询（形状经测试 NAS 实测 + FlyNarwhal 源码互证）：
/// - 库根浏览：只传 ancestor_guid（parent_guid 传库 guid 服务端返回 0 条）；
///   实测同库白名单 151 条 vs 无过滤 2635 条剧集混排 —— Episode 全靠白名单滤掉，
///   tags.type 白名单不含 Season/Episode（对齐 FlyNarwhal libraryBrowseValues）。
/// - 文件夹钻取（未识别 Directory/fv_*）：只传 parent_guid，exclude_grouped_video=0
///   （FlyNarwhal 注释：钻取带 1 会让原始视频文件夹返回空），sort_title ASC 对齐网页。
/// - [lc-1727] 分页：`page`（1 起）+ `page_size`（默认 60，可传参，上限 200）。
///   响应里的 `total` 是**服务端总数**（不受本页条数限制），前端据此判断是否还有下一页。
#[tauri::command]
async fn get_items(
    app: AppHandle,
    state: State<'_, AppState>,
    ancestor_guid: Option<String>,
    parent_guid: Option<String>,
    page: Option<i64>,
    page_size: Option<i64>,
    filters: Option<Value>,
    sort_column: Option<String>,
    sort_type: Option<String>,
) -> Result<Value, String> {
    // [lc-1805c] 服务端排序白名单（真 NAS 实测四列全支持；钻取分支不受影响仍用 sort_title）
    const SORT_COLS: [&str; 4] = ["create_time", "release_date", "sort_title", "vote_average"];
    let sort_column = sort_column
        .and_then(|c| SORT_COLS.iter().find(|x| **x == c.as_str()).map(|x| x.to_string()))
        .unwrap_or_else(|| "create_time".to_string());
    let sort_type = if sort_type.as_deref() == Some("ASC") { "ASC" } else { "DESC" };
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    let browse_types = json!(["Movie", "TV", "Directory", "Video", "LiveChannel"]);
    let page = page.unwrap_or(1).max(1);
    let page_size = item_list_page_size(page_size);
    /* [lc-2597] 网盘库分流：`fncloud:lib:<provider>` 走本地索引，不请求 NAS。
       返回形状与飞牛 `item/list` 解包后的 `{list,total}` 完全一致 ——
       `LibView` / `fetchLibPage` 一行不用改。
       放在最前面：网盘库的 guid 不可能命中任何飞牛逻辑，早退也少一次无效请求。 */
    if let Some(ancestor) = ancestor_guid.as_deref() {
        if cloud_as_fn::is_lib_guid(ancestor) {
            return Ok(cloud_as_fn::items_as_json(ancestor, page, page_size)
                .unwrap_or_else(|| json!({ "list": [], "total": 0 })));
        }
        /* [lc-2614] 媒体服务器库同理：`fnemby:lib:<account>:<view>` 走 Emby API。
           返回形状与飞牛 `item/list` 解包后的 `{list,total}` 一致 —— LibView 零改动。 */
        if let Some(emby_as_fn::EmbyGuid::Lib { account, view_id }) = emby_as_fn::parse(ancestor) {
            return Ok(emby_as_fn::items_as_json(&account, &view_id, page, page_size)
                .await
                .unwrap_or_else(|| json!({ "list": [], "total": 0 })));
        }
    }
    /* [lc-2614] 防御闸门：网盘/媒体服务器的 guid 绝不能落到飞牛 `item/list`。
       当前 UI 只在 `type === "Directory"` 时下钻，而这两类来源给卡片的是 TV/Movie
       （不是 Directory），所以正常路径到不了这里。但一旦将来有人补了「按文件夹浏览」
       或外部入口直接把某个 `fn*:` guid 当 parent 传进来，飞牛会拿一个不存在的
       ancestor/parent 回一堆看不懂的错误 —— 不如在这里明确说清。
       （`fncloud:` 的 items_as_json 只接受库 guid，同理不支持目录下钻。） */
    if let Some(parent) = parent_guid.as_deref() {
        if cloud_as_fn::parse(parent).is_some() || emby_as_fn::parse(parent).is_some() {
            crate::libmpv::trace(&format!(
                "[lc-2614] 拒绝把网盘/媒体服务器 guid 当飞牛 parent 下钻: {parent}"
            ));
            return Ok(json!({ "list": [], "total": 0 }));
        }
    }
    // [lc-1805] 根层筛选维度透传（飞鲸口径；钻取分支不带）。
    // [lc-1805f] 白名单加 "type"：库页「影视类型」行选中即整体替换默认类型集
    // （飞鲸 _buildTags：types 默认全量，影视类型选中 → types=[value]）。
    let mut root_tags = json!({ "type": browse_types });
    if let Some(f) = &filters {
        if let (Some(dst), Some(src)) = (root_tags.as_object_mut(), f.as_object()) {
            for k in [
                "type", "genres", "resolution", "color_range", "audio_type", "locate",
                "decade", "recognition_status", "watched",
            ] {
                if let Some(v) = src.get(k) {
                    if !v.is_null() {
                        dst.insert(k.to_string(), v.clone());
                    }
                }
            }
        }
    }
    let body = if let Some(parent) = parent_guid {
        json!({
            "parent_guid": parent,
            "exclude_grouped_video": 0,
            "sort_type": "ASC",
            "sort_column": "sort_title",
            "page_size": page_size,
            "page": page,
            "tags": { "type": browse_types }
        })
    } else {
        json!({
            "ancestor_guid": ancestor_guid,
            "exclude_grouped_video": 1,
            "sort_type": sort_type,
            "sort_column": sort_column,
            "page_size": page_size,
            "page": page,
            "tags": root_tags
        })
    };
    let mut v = client
        .call(&cfg.server, "/v/api/v1/item/list", "POST", &cfg.token, Some(body))
        .await?;
    // [lc-1720] 本地手动元数据覆盖（只读叠加，不写飞牛）
    metadata_override::apply_response_list(&app, &mut v);
    Ok(v)
}

/// 继续观看：GET /v/api/v1/play/list（实测为 snake_case 字段，前端读取时双格式兼容）
#[tauri::command]
async fn get_continue_watching(state: State<'_, AppState>) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    if !has_fnos_session(&cfg.server, &cfg.token) {
        return Ok(json!([]));
    }
    let client = fnapi::new_client();
    let mut v = client
        .call(&cfg.server, "/v/api/v1/play/list", "GET", &cfg.token, None)
        .await?;
    // [lc-1774] 集条目的 parent_guid 是**季** guid，直接给详情页会整页渲染成
    // 「Season 1」。复用观影记录的 enrich_series（季 guid → item/detail →
    // 剧 guid），为每个集条目补 seriesGuid（剧级）；字段先归一到 camelCase。
    // play/list 的 data 直接就是条目数组（实测 {code,data:[...]}，无 list 包层）
    if let Some(list) = v.get_mut("data").and_then(|d| d.as_array_mut()) {
        for it in list.iter_mut() {
            let snake = it.get("parent_guid").and_then(|x| x.as_str()).unwrap_or("");
            let camel = it.get("parentGuid").and_then(|x| x.as_str()).unwrap_or("");
            if !snake.is_empty() && camel.is_empty() {
                it["parentGuid"] = json!(snake);
            }
        }
        crate::history::enrich_series(list, &cfg.server, &cfg.token).await;
        // [lc-1774] 富化出剧 guid 后**直接改写条目**为剧级形态（guid=剧、type=TV）：
        // 前端卡片原样透传即可，不再依赖它自己挑 guid 字段（挑错就是 Season 1 / 错剧）。
        // 保留 season/episode 号供详情页定位；电影条目（type=Movie/Video）不动。
        //
        // [lc-2368] **改写前先把原始条目 guid 存进 `playGuid`**：卡片中间的播放按钮
        // 必须用它续播，不能用剧级 guid —— `play/info` 对 TV/Season 会直接回
        // 「没有可播放的具体媒体」（lib.rs 的 resolve_play_guid），于是「点播放」要么
        // 报错、要么前端退回详情页，看起来就像"点播放进了详情"。
        // guid 仍改写成剧级（卡片点击进详情要用它），两个用途分开。
        for it in list.iter_mut() {
            let t = it.get("type").and_then(|x| x.as_str()).unwrap_or("");
            if t == "Episode" || t == "Season" {
                // 先把要用的字段全部读成 owned 值，再改 it（否则借用冲突）。
                let series = it
                    .get("seriesGuid")
                    .and_then(|x| x.as_str())
                    .unwrap_or("")
                    .to_string();
                if !series.is_empty() {
                    let original = it.get("guid").and_then(|x| x.as_str()).unwrap_or("").to_string();
                    if !original.is_empty() {
                        it["playGuid"] = json!(original);
                    }
                    it["guid"] = json!(series);
                    it["type"] = json!("TV");
                }
            }
        }
    }
    Ok(v)
}

/// [lc-1615] 观影记录：飞牛 play/list ∪ 本机播放历史（history.rs）。
/// 合并规则见 history::merge（同 guid 取更新的那条；飞牛条目无时间戳时以本机时间为准）；
/// 剧集条目再做「季→剧 guid + 竖版海报」富化（缓存优先、并发受限）。
/// 飞牛拉取失败不整体报错：本机记录照常返回，前端据 fnosOk/fnosError 给出提示。
#[tauri::command]
async fn get_watch_history(app: AppHandle, state: State<'_, AppState>) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let local = history::load(&app);
    // [lc-1669] 老用户迁移：把旧 history.json 的播放记录回填到日级台账（热力图数据源）。
    // 幂等：只补 `tracked=false` 的旧天，新口径天不会被覆盖。
    history::migrate_days_from_history(&app, &local);
    // [lc-1670] 旧 Electron 版 localStorage 里的热力图台账（fntv_wh_daycount_v1）也补进来
    history::migrate_legacy_electron_days(&app);
    let mut fnos: Option<Value> = None;
    let mut fnos_error = String::new();
    if cfg.token.is_empty() {
        fnos_error = "未登录".into();
    } else {
        let client = fnapi::new_client();
        match client
            .call(&cfg.server, "/v/api/v1/play/list", "GET", &cfg.token, None)
            .await
        {
            Ok(v) => fnos = Some(v),
            Err(e) => {
                libmpv::trace(&format!("[lc-1615] play/list 拉取失败（仅返回本机记录）: {e}"));
                fnos_error = e;
            }
        }
    }
    let mut items = history::merge(fnos.as_ref(), local);
    // [lc-1667] 观影记录口径：无封面的个人视频默认不计算；[lc-1747] 在线源（webrs）恢复，不再按 source 过滤。
    // 在「富化 / 聚合」之前过滤 —— 省掉这些条目无谓的网络富化。
    items.retain(|it| {
        let s = |k: &str| it.get(k).and_then(|x| x.as_str()).unwrap_or("");
        history::visible_in_history(s("type"), s("poster"))
    });
    history::enrich_series(&mut items, &cfg.server, &cfg.token).await;
    // [lc-1616] 富化（拿到剧 guid）之后再按**作品**聚合：同一部剧只出一张卡。
    let mut items = history::aggregate_by_series(&items);
    // [lc-1728] 本地手动元数据覆盖在观影记录「作品卡」上也生效（标题/海报/评分/年份）。
    // 此前只在 item/list、item/detail 等链路应用，观影记录行永远显示飞牛原始标题 ——
    // 用户在弹窗里选定的元数据"看起来没反应"。
    metadata_override::apply_to_items(&app, &mut items);
    // 把用户自己的评分/评语（ratings.json）贴到作品上，前端浮层可零额外往返直接显示。
    let ratings = history::load_ratings(&app);
    for it in items.iter_mut() {
        if let Some(k) = it.get("guid").and_then(|x| x.as_str()) {
            if let Some(r) = ratings.get(k) {
                it["myRating"] = json!(r.score);
                it["myReview"] = json!(r.review);
            }
        }
    }
    // [lc-1668] 热力图数据：来自**日级台账**（播放过就算，同一部剧一天只算一次），
    // 与「作品清单」的过滤口径解耦 —— 个人视频即便因无封面不进列表，播放活动仍计入日历。
    let heat = history::heat_days(&history::load_days(&app));
    Ok(json!({
        "items": items,
        "fnosOk": fnos.is_some(),
        "fnosError": fnos_error,
        "heat": heat,
    }))
}

/// [lc-1616] 取某作品「我的评分/评语」（键 = 作品 guid；无则 null）。
#[tauri::command]
fn get_my_rating(app: AppHandle, key: String) -> Option<history::MyRating> {
    history::get_rating(&app, &key)
}

/// [lc-1631] 年度报告数据源：本机播放记录（事件级）+ 日级台账，**不触网**（秒开）。
/// 前端据 years 渲染年份下拉；events 算月度节奏/观影时刻/连续天数/TOP；days 兜底活跃天数。
/// 飞牛侧的作品级事实（看过哪些、进度）由前端复用 get_watch_history 的 items，不在此重复拉取。
#[tauri::command]
fn get_watch_report(app: AppHandle) -> Value {
    history::report_data(&app)
}

/// [lc-1631] 播放结束回填真实观看时长/进度/看完状态到对应记录（guid 由 history-recorded
/// 事件告知前端）。起播时这些量不存在，只能事后补；拿不到（播放器崩溃等）就保持 0，
/// 报告侧按「进度 × 总时长」折算，绝不编造。
#[tauri::command]
fn record_watch_session(app: AppHandle, guid: String, watched_ms: u64, progress: f64, finished: bool) {
    history::backfill_session(&app, &guid, watched_ms, progress, finished);
}

/// [progress] 播放中的进度上报（前端每 10s 一次 + 起播/暂停/切集/退出时立即一次）。
///
/// 两条链路一起走：
///   ① 本地：只更新**已存在**的那条记录（起播时由 [`play_item`] 写入），按剧级去重，绝不新增；
///   ② 飞牛：`POST /v/api/v1/play/record` —— 首页「继续观看」读的是服务端 `play/list`，
///      不回传这里就永远不会有进度/卡片（旧项目 Fntv-Plus 同链路）。
///
/// `guid` = 本地历史记录键（`history-recorded` 给的那条，整季自动切集时保持不变）；
/// `item_guid` = **当前正在播的那一集**（前端从 mpv `filename` 解析，切集后会变）；
/// 在线源（`webrs:`）不回传飞牛。
#[tauri::command]
async fn report_watch_progress(
    app: AppHandle,
    state: State<'_, AppState>,
    guid: String,
    item_guid: Option<String>,
    position_ms: u64,
    duration_ms: u64,
) -> Result<bool, String> {
    let local = history::update_progress(&app, &guid, position_ms, duration_ms);

    let cfg = state.config.read().await.clone();
    let item = item_guid
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(guid.as_str())
        .to_string();
    if !item.starts_with("webrs:") && !cfg.token.is_empty() && position_ms > 0 && duration_ms > 0 {
        match fnos_progress::report(
            &cfg,
            &item,
            position_ms as f64 / 1000.0,
            duration_ms as f64 / 1000.0,
        )
        .await
        {
            Ok(()) => {
                // 首页「继续观看」刷新信号（前端防抖后重新拉 play/list）。
                let _ = app.emit(
                    "watch-progress",
                    json!({
                        "guid": guid,
                        "itemGuid": item,
                        "positionMs": position_ms,
                        "durationMs": duration_ms,
                        // [speed] 当前播放速度（本地跟踪器；仅用于前端展示/调试，
                        // 飞牛 play/record 无速率字段，不随远程回传）。
                        "speed": fnos_progress::current_speed(),
                    }),
                );
            }
            Err(e) => libmpv::trace(&format!("[progress] 飞牛 play/record 失败: {e}")),
        }
    }
    Ok(local)
}

/// [lc-1616] 写某作品「我的评分/评语」：score 夹到 0..=5；score=0 且评语空 = 清除。
/// 只落本机 `app_data_dir/ratings.json`，**不**触碰任何第三方（BGM 同步由前端按需另调）。
#[tauri::command]
fn set_my_rating(app: AppHandle, key: String, score: u8, review: String) -> Result<Value, String> {
    history::set_rating(&app, &key, score, review);
    Ok(json!({ "ok": true }))
}

/// 季列表：GET /v/api/v1/season/list/{剧guid}
/// 注意：episode/list 的入参是**季** guid —— 传剧 guid 实测返回 data:null。
/// [lc-1578] 缓存 TTL = DETAIL_LIST_TTL_SECS（10 分钟），**不是** item 详情那档 120 天。
/// [lc-1595] `force` = **跳过缓存读**（仍然写回）：播放结束/窗口回焦时前端用它拿最新状态。
#[tauri::command]
async fn get_seasons(
    state: State<'_, AppState>,
    guid: String,
    force: Option<bool>,
) -> Result<Value, String> {
    /* [lc-2597] 网盘条目分流：季列表由本地索引现场算（有哪些季取决于实际入库了哪些集）。
       不写 disk_cache —— 网盘库重扫/新集入库后，缓存的季列表会立刻过期。 */
    if let Some(cloud_as_fn::CloudGuid::Show { provider, title }) = cloud_as_fn::parse(&guid) {
        return cloud_as_fn::seasons_as_json(&provider, &title)
            .ok_or_else(|| format!("网盘库里找不到「{title}」"));
    }
    if let Some(cloud_as_fn::CloudGuid::Season { provider, title, .. }) = cloud_as_fn::parse(&guid) {
        // 季 guid 也能当入口（详情页拿到季 guid 时）。返回该剧的全部季，
        // 让详情页的季列表照常渲染。
        return cloud_as_fn::seasons_as_json(&provider, &title)
            .ok_or_else(|| format!("网盘库里找不到「{title}」"));
    }
    /* [lc-2614] 媒体服务器条目：季列表直接问 Emby（`Shows/{id}/Seasons`）。
       剧 guid 与季 guid 都接受 —— 详情页两种都可能传进来。 */
    match emby_as_fn::parse(&guid) {
        Some(emby_as_fn::EmbyGuid::Show { account, item_id })
        | Some(emby_as_fn::EmbyGuid::Season { account, item_id }) => {
            return emby_as_fn::seasons_as_json(&account, &item_id)
                .await
                .ok_or_else(|| "媒体服务器上找不到该作品的季".to_string());
        }
        _ => {}
    }
    let cfg = state.config.read().await.clone();
    let key = format!("detail:seasons:{}", guid);
    if !force.unwrap_or(false) {
        if let Some(v) = disk_cache::json_get(&key, DETAIL_LIST_TTL_SECS) {
            return Ok(v);
        }
    }
    let client = fnapi::new_client();
    let path = format!("/v/api/v1/season/list/{}", guid);
    let v = client.call(&cfg.server, &path, "GET", &cfg.token, None).await?;
    disk_cache::json_put(&key, &v);
    Ok(v)
}

/// 集列表：GET /v/api/v1/episode/list/{guid} —— guid 必须是季 guid（见 get_seasons 注释）
/// [lc-1578] 缓存 TTL = DETAIL_LIST_TTL_SECS（10 分钟）：**这是"集数不刷新"事故的正主**
/// （见该常量注释）—— 新集入库后最多 10 分钟就能看到。
/// [lc-1595] `force` = **跳过缓存读**（仍然写回）：观看进度（`ts`/`watched`）随每次播放变化，
/// 播放结束/窗口回焦时必须拿最新的一份，否则详情页停在旧进度（用户实测：看完第 3 集退出仍是旧状态）。
#[tauri::command]
async fn get_episodes(
    app: AppHandle,
    state: State<'_, AppState>,
    guid: String,
    force: Option<bool>,
    series_guid: Option<String>,
) -> Result<Value, String> {
    /* [lc-2597] 网盘条目分流：集列表 = 该季下实际入库的文件。
       入参 guid 是**季** guid（飞牛口径），所以从季 guid 里取 title/season。 */
    if let Some(cloud_as_fn::CloudGuid::Season { provider, title, season }) =
        cloud_as_fn::parse(&guid)
    {
        return cloud_as_fn::episodes_as_json(&provider, &title, season)
            .ok_or_else(|| format!("网盘库里找不到「{title}」第 {season} 季"));
    }
    // 剧 guid 进来（部分调用点直接拿剧 guid 当季用）：返回第一季，避免空列表
    if let Some(cloud_as_fn::CloudGuid::Show { provider, title }) = cloud_as_fn::parse(&guid) {
        let first = cloud_as_fn::first_season(&provider, &title).unwrap_or(1);
        return cloud_as_fn::episodes_as_json(&provider, &title, first)
            .ok_or_else(|| format!("网盘库里找不到「{title}」"));
    }
    /* [lc-2614] 媒体服务器：集列表 = 该季下的 Episode（`Items?ParentId=季id`）。
       剧 guid 进来时先取第一季（与网盘侧同口径，避免空列表）。 */
    match emby_as_fn::parse(&guid) {
        Some(emby_as_fn::EmbyGuid::Season { account, item_id }) => {
            return emby_as_fn::episodes_as_json(&account, &item_id)
                .await
                .ok_or_else(|| "媒体服务器上找不到该季的集".to_string());
        }
        Some(emby_as_fn::EmbyGuid::Show { account, item_id }) => {
            return match emby_as_fn::first_season_id(&account, &item_id).await {
                Some(sid) => Ok(emby_as_fn::episodes_as_json(&account, &sid)
                    .await
                    .unwrap_or_else(|| json!([]))),
                None => Ok(json!([])),
            };
        }
        _ => {}
    }
    let cfg = state.config.read().await.clone();
    let key = format!("detail:episodes:{}", guid);
    let mut v = if !force.unwrap_or(false) {
        match disk_cache::json_get(&key, DETAIL_LIST_TTL_SECS) {
            Some(v) => v,
            None => {
                let client = fnapi::new_client();
                let path = format!("/v/api/v1/episode/list/{}", guid);
                let v = client.call(&cfg.server, &path, "GET", &cfg.token, None).await?;
                disk_cache::json_put(&key, &v);
                v
            }
        }
    } else {
        let client = fnapi::new_client();
        let path = format!("/v/api/v1/episode/list/{}", guid);
        let v = client.call(&cfg.server, &path, "GET", &cfg.token, None).await?;
        disk_cache::json_put(&key, &v);
        v
    };
    // [lc-1720] 集列表：补剧级标题/封面/简介（不覆盖集标题与集号）
    if let Some(sg) = series_guid.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        if let Some(list) = v.as_array_mut() {
            metadata_override::apply_to_list(&app, list, sg);
        }
    }
    Ok(v)
}

/* ───────────────── [lc-1629] 飞牛「每集/条目自定义元数据」写接口 ─────────────────
   背景：飞牛有时把集数/条目识别错，用户在飞牛网页端可以「编辑元数据 / 手动匹配影片 /
   解除匹配影片 / 刷新元数据」，改完飞牛侧会重新匹配成正确元数据。本组命令把这几件事搬进
   App 详情页（只读的展示早已接入，这里补上**写**）。
   接口形状来自飞牛影视 Web 前端 bundle（`/v/assets/` 下的 JS 路由表）与 Fntv-Plus 参考实现，
   并用只读探针实测核对（getEditDetail / scrap.search 已实打确认；写命令未对用户库发起真实写入）：
     · 读   POST /item/getEditDetail  body {item_guid}         → 完整可编辑元数据（含 *_locked 字段）
     · 写   POST /item/saveEditDetail body = 上面那份全量对象（改哪些填哪些）+ 对应 `*_locked:true`
     · 刷新 POST /item/refresh        body {item_guid, refresh_mode}
     · 搜   POST /scrap/search        body {source, source_keyword, lan, item_guid?}
     · 匹配 POST /scrap/rescrap       body {item_guid, source_id, source, type, media_guids,
                                            season_number, episode_number, scrap_tv_type}
     · 解除 DELETE /scrap/:guid
   鉴权与其它接口一致（Authorization + Cookie + Authx 签名；nonce 由 fnapi 统一追加）。
   ⚠ 写命令只做「提交」，**不在此做任何批量/自动写**，全部由用户在前端点按钮触发。
   [lc-1632] rescrap 的请求体已由用户从飞牛网页端 F12 **实测抓包**逐字段确认（不再是推断）：
     source 实测为 "trim_id"、source_id 即 trim id（如 tt220542），两者均由前端把**选中的那条
     搜索结果原样透传**；media_guids 实测为 []；集级匹配带 season_number/episode_number（对话框
     输入）与 scrap_tv_type="SingleEpisode"。实测请求另带 `x-trim-client: web` /
     `x-trim-client-version` 两个头 —— 那是网页端客户端标识，**鉴权不依赖**它，故此处不加；
     仅在实测出现写入被拒时再补（见 fnapi 的请求头拼装）。 */

/// 读取条目/剧集的完整可编辑元数据（编辑元数据弹层的初始值来源）。
#[tauri::command]
async fn get_edit_detail(state: State<'_, AppState>, guid: String) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    client
        .call(
            &cfg.server,
            "/v/api/v1/item/getEditDetail",
            "POST",
            &cfg.token,
            Some(json!({ "item_guid": guid })),
        )
        .await
}

/// 保存条目/剧集元数据：`payload` = getEditDetail 返回的全量对象（前端只改 title/overview
/// 等目标字段并置 `xxx_locked:true`，其余原样回传，避免飞牛把没传的字段清空 —— 对齐参考实现）。
#[tauri::command]
async fn save_edit_detail(state: State<'_, AppState>, payload: Value) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    // nonce 由 fnapi::call 在最终 body 上追加（签名对最终字节计算）。
    client
        .call(
            &cfg.server,
            "/v/api/v1/item/saveEditDetail",
            "POST",
            &cfg.token,
            Some(payload),
        )
        .await
}

/// 刷新元数据：让飞牛按当前匹配重新刮削该条目。
/// [lc-1871] 实测（飞牛网页端抓包 + bundle 枚举 `Ol`）：`refresh_mode` 是**数字枚举**，
/// 0 = ReplaceAll（替换所有元数据）、1 = ComplementMissing（仅补充缺失）。
/// 真实请求 `POST /item/refresh {item_guid, refresh_mode:0}` 返回 code 0，页面提示
/// 「刷新元数据中，请稍后刷新页面」，随后轮询 `GET /task/running`。
/// 此前我们传字符串 "immediate" → 飞牛判为 Invalid Params，这就是点「刷新元数据」报错的原因。
#[tauri::command]
async fn refresh_item(
    state: State<'_, AppState>,
    guid: String,
    mode: Option<Value>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    // 兼容旧调用（字符串）与新调用（数字）；缺省 = 0 替换所有。
    let refresh_mode: i64 = match mode {
        Some(Value::Number(n)) => n.as_i64().unwrap_or(0),
        Some(Value::String(s)) => match s.trim() {
            "complement" | "missing" | "ComplementMissing" | "1" => 1,
            _ => 0,
        },
        _ => 0,
    };
    client
        .call(
            &cfg.server,
            "/v/api/v1/item/refresh",
            "POST",
            &cfg.token,
            Some(json!({
                "item_guid": guid,
                "refresh_mode": refresh_mode,
            })),
        )
        .await
}

/// 手动匹配影片 · 第一步：按标题/TMDB id/IMDB id 搜索刮削源。
/// `source` = "title"|"tmdb_id"|"imdb_id"（飞牛搜索源枚举），`keyword` 为搜索词。
#[tauri::command]
async fn scrap_search(
    state: State<'_, AppState>,
    source: String,
    keyword: String,
    lan: Option<String>,
    item_guid: Option<String>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    let mut body = json!({
        "source": source,
        "source_keyword": keyword,
        "lan": lan.unwrap_or_else(|| "zh-CN".into()),
    });
    if let Some(g) = item_guid {
        body["item_guid"] = json!(g);
    }
    client
        .call(&cfg.server, "/v/api/v1/scrap/search", "POST", &cfg.token, Some(body))
        .await
}

/// 手动匹配影片 · 第二步：把选中的搜索结果应用到条目（触发飞牛重新匹配）。
/// [lc-1632] 形参逐字段对齐飞牛网页端**实测**请求体（POST /scrap/rescrap）：
/// `item_guid` / `source_id` / `source` / `type` / `media_guids` / `season_number` /
/// `episode_number` / `scrap_tv_type` —— 字段名一律照实测，不改名、不省略。
/// 其中 `source`/`source_id`/`type` 由前端把**选中的那条搜索结果原样透传**（实测
/// source="trim_id"、source_id=trim id 如 tt220542、type="TV"），这里不做任何映射。
/// `item_guid` 是**被匹配条目自身**的 guid（不是搜索结果里的 id）。
#[tauri::command]
async fn scrap_rescrap(
    state: State<'_, AppState>,
    item_guid: String,
    source_id: String,
    source: String,
    r#type: String,
    media_guids: Vec<String>,
    season_number: Option<i64>,
    episode_number: Option<i64>,
    scrap_tv_type: Option<String>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    let mut body = json!({
        "item_guid": item_guid,
        "source_id": source_id,
        "source": source,
        "type": r#type,
        "media_guids": media_guids,
    });
    // [lc-1871] 对齐飞牛网页端 `kG()` 的语义：TV 类目标**始终**带 season_number /
    // episode_number（空值用 -1 哨兵，不是省略、也不是 0），并按季/集情况给 scrap_tv_type：
    //   季=-1 且 集=-1 → SingleEpisode（飞牛按文件名自行判断单集）
    //   季=-1 且 集为多集 → MultiEpisode
    //   其余 → MultiSeasonMultiEpisode
    let is_tv = matches!(r#type.as_str(), "TV" | "Season" | "Episode");
    if is_tv {
        let s = season_number.unwrap_or(-1);
        let e = episode_number.unwrap_or(-1);
        let tv_type = scrap_tv_type.unwrap_or_else(|| {
            if s == -1 && e != -1 {
                "MultiEpisode".into()
            } else if s == -1 && e == -1 {
                "SingleEpisode".into()
            } else {
                "SingleEpisode".into()
            }
        });
        body["season_number"] = json!(s);
        body["episode_number"] = json!(e);
        body["scrap_tv_type"] = json!(tv_type);
    }
    client
        .call(&cfg.server, "/v/api/v1/scrap/rescrap", "POST", &cfg.token, Some(body))
        .await
}

/// 解除匹配影片：删除该条目的刮削关联（`DELETE /scrap/:guid`）。
/// 支持可选 `media_guids`：为空时解除整个条目匹配，非空时仅解除指定版本的匹配（管理版本拆散）。
#[tauri::command]
async fn scrap_unscrap(
    state: State<'_, AppState>,
    guid: String,
    media_guids: Option<Vec<String>>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    let path = format!("/v/api/v1/scrap/{}", guid);
    client
        .call(
            &cfg.server,
            &path,
            "DELETE",
            &cfg.token,
            Some(json!({ "media_guids": media_guids.unwrap_or_default() })),
        )
        .await
}

/// 从「继续观看」中移除：删除服务端播放记录（`DELETE /v/api/v1/play/record`）。
#[tauri::command]
async fn delete_play_record(state: State<'_, AppState>, guid: String) -> Result<Value, String> {
    let guid = guid.trim().to_string();
    if guid.is_empty() {
        return Err("缺少 item_guid".into());
    }
    let cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录".into());
    }
    let client = fnapi::new_client();
    client
        .call(
            &cfg.server,
            "/v/api/v1/play/record",
            "DELETE",
            &cfg.token,
            Some(json!({ "item_guid": guid })),
        )
        .await
}

/// 查询条目关联的视频文件列表（`GET /v/api/v1/media/itemfile/:guid`），用于删除二次确认弹窗。
#[tauri::command]
async fn get_item_files(state: State<'_, AppState>, guid: String) -> Result<Value, String> {
    let guid = guid.trim().to_string();
    if guid.is_empty() {
        return Err("缺少 guid".into());
    }
    let cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录".into());
    }
    let client = fnapi::new_client();
    let path = format!("/v/api/v1/media/itemfile/{}", guid);
    client.call(&cfg.server, &path, "GET", &cfg.token, None).await
}

/// 删除媒体库条目（`DELETE /v/api/v1/item/:guid`）。
/// `delete_file = false` 仅从媒体库移除；`delete_file = true` 彻底删除关联源文件。
#[tauri::command]
async fn delete_media_item(
    state: State<'_, AppState>,
    guid: String,
    delete_file: bool,
    media_guids: Option<Vec<String>>,
) -> Result<Value, String> {
    let guid = guid.trim().to_string();
    if guid.is_empty() {
        return Err("缺少 guid".into());
    }
    let cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录".into());
    }
    let client = fnapi::new_client();
    let path = format!("/v/api/v1/item/{}", guid);
    let body = json!({
        "delete_file": if delete_file { 1 } else { 0 },
        "media_guids": media_guids.unwrap_or_default(),
    });
    client
        .call(&cfg.server, &path, "DELETE", &cfg.token, Some(body))
        .await
}

/// 媒体统计：GET /v/api/v1/mediadb/sum —— 一个接口给全所有计数
/// （库 guid→数量、favorite、movie/tv/live/video 分类数、total）
#[tauri::command]
async fn get_media_sum(state: State<'_, AppState>) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    if !has_fnos_session(&cfg.server, &cfg.token) {
        return Ok(json!({}));
    }
    let client = fnapi::new_client();
    client
        .call(&cfg.server, "/v/api/v1/mediadb/sum", "GET", &cfg.token, None)
        .await
}

/// 收藏列表：本地收藏 ∪ 飞牛 `POST /v/api/v1/favorite/list`（响应 {total,list} 同 item/list）。
/// [lc-1651] 本机 NAS 的 `item/favorite` 路由未实现（返回 Not Implemented），收藏由客户端
/// `favorites.rs` 落盘；这里把两边合并、本地在前（按加入时间倒序），飞牛哪天支持了自动带上。
#[tauri::command]
async fn get_favorites(
    app: AppHandle,
    state: State<'_, AppState>,
    page: Option<i64>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let remote = if !has_fnos_session(&cfg.server, &cfg.token) {
        None
    } else {
        let client = fnapi::new_client();
        client
            .call(
                &cfg.server,
                "/v/api/v1/favorite/list",
                "POST",
                &cfg.token,
                Some(json!({
                    "tags": { "type": [] },
                    "sort_type": "DESC",
                    "sort_column": "create_time",
                    "exclude_grouped_video": 1,
                    "page": page.unwrap_or(1),
                    "page_size": 60
                })),
            )
            .await
            .ok()
    };
    let local = favorites::list(&app);
    // 飞牛服务端 favorite/list 返回的是权威完整条目（含正确的竖版海报、评分、年份等）；
    // 同 guid 命中时优先用服务端条目覆盖本地简化快照（避免「继续观看」横图盖掉竖版海报），
    // 同时保留本地加入顺序。
    let mut remote_map: std::collections::HashMap<String, Value> = std::collections::HashMap::new();
    let mut remote_order: Vec<String> = Vec::new();
    if let Some(data) = remote {
        if let Some(arr) = data.get("list").and_then(|x| x.as_array()) {
            for it in arr {
                let g = it.get("guid").and_then(|x| x.as_str()).unwrap_or("").trim();
                if g.is_empty() {
                    continue;
                }
                if !remote_map.contains_key(g) {
                    remote_order.push(g.to_string());
                    remote_map.insert(g.to_string(), it.clone());
                }
            }
        }
    }
    let mut seen: std::collections::HashSet<String> = std::collections::HashSet::new();
    let mut list: Vec<Value> = Vec::new();
    for it in local {
        let g = it.get("guid").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
        if g.is_empty() || !seen.insert(g.clone()) {
            continue;
        }
        if let Some(auth_it) = remote_map.remove(&g) {
            list.push(auth_it);
        } else {
            list.push(it);
        }
    }
    for g in remote_order {
        if seen.insert(g.clone()) {
            if let Some(auth_it) = remote_map.remove(&g) {
                list.push(auth_it);
            }
        }
    }
    // [lc-1744] 收藏列表里的每一条**本来就是已收藏**：显式打上 `is_favorite: 1`。
    // 前端海报卡此前只靠逐卡 `favorite_get(guid)` 判定，收藏页一旦回查失败 / 键不一致，
    // 心形就会被刷成空心（用户报的「收藏页红心没点亮」）。列表标记作为权威信号，
    // 卡片据此直接点亮，不再依赖逐卡回查。
    for it in list.iter_mut() {
        if let Some(obj) = it.as_object_mut() {
            obj.insert("is_favorite".into(), json!(1));
        }
    }
    let mut out = json!({ "total": list.len(), "list": list });
    // [lc-1720] 收藏卡片同样吃本地元数据覆盖
    metadata_override::apply_response_list(&app, &mut out);
    Ok(out)
}

/// [lc-1805] 媒体库筛选维度（照抄飞鲸影视 tag 三接口，动态选项 + label 映射）：
///   GET /v/api/v1/tag/genres?lan=zh-CN      → [{id, value}]（类型，选中传 tags.genres = id）
///   GET /v/api/v1/tag/list?ancestor_guid=&is_favorite=0 → 各维度该范围内实际可用值
///   GET /v/api/v1/tag/iso3166?lan=zh-CN      → [{key, value}]（国家码 → 名）
/// audio/decade/recognition 的中文 label 在此映射好，前端直显；value 保原始串。
#[tauri::command]
async fn mdb_tags_get(
    state: State<'_, AppState>,
    ancestor_guid: Option<String>,
    tag_type: Option<String>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    let ag = ancestor_guid.filter(|s| !s.trim().is_empty()).unwrap_or_default();

    let q = [("lan", "zh-CN".to_string())];
    // [lc-1805f] tag/list 按库范围拉（飞鲸口径：ancestor_guid + is_favorite=0）——
    // 探针实测各库 genres 不同（TV 库含 90001/90002、Mix 库含 18），
    // 全局拉会把别的库的维度混进来。直播分类页无库 guid，飞鲸用 type=LiveChannel
    // 收窄维度（只出直播类型 chips）；call_get_query 的 query 参与排序签名，可任意带参。
    let mut lq = vec![("is_favorite", "0".to_string()), ("lan", "zh-CN".to_string())];
    if !ag.is_empty() {
        lq.push(("ancestor_guid", ag));
    }
    if let Some(t) = tag_type.filter(|s| !s.trim().is_empty()) {
        lq.push(("type", t));
    }
    let list_fut = client.call_get_query(&cfg.server, "/v/api/v1/tag/list", &cfg.token, &lq);
    let genres_fut = client.call_get_query(&cfg.server, "/v/api/v1/tag/genres", &cfg.token, &q);
    let iso_fut = client.call_get_query(&cfg.server, "/v/api/v1/tag/iso3166", &cfg.token, &q);
    let (list, genres, iso) = tokio::join!(list_fut, genres_fut, iso_fut);

    let audio_label = |v: &str| -> String {
        match v {
            "DolbySurround" => "杜比环绕".into(),
            "DolbyAtmos" => "杜比全景声".into(),
            "Stereo" => "立体声".into(),
            "Others" => "其他".into(),
            x => x.to_string(),
        }
    };
    let decade_label = |v: &str| -> String {
        match v {
            "Recent" => "今年".into(),
            "Others" => "其他".into(),
            x if x.ends_with('s') => format!("{}年代", &x[..x.len() - 1]),
            x => x.to_string(),
        }
    };
    let rec_label = |v: i64| -> String {
        match v {
            1 => "未匹配".into(),
            2 => "已匹配".into(),
            3 => "NFO匹配".into(),
            x => x.to_string(),
        }
    };

    let empty = serde_json::Map::new();
    let tl = list.as_ref().map(|v| v.as_object().unwrap_or(&empty)).map(|m| m.clone()).unwrap_or_default();
    let arr = |m: &serde_json::Map<String, Value>, k: &str| -> Vec<Value> {
        m.get(k).and_then(|x| x.as_array()).cloned().unwrap_or_default()
    };
    let mut audio: Vec<Value> = arr(&tl, "audio_type")
        .iter()
        .map(|v| {
            let raw = v.as_str().unwrap_or("");
            json!({ "label": audio_label(raw), "value": raw })
        })
        .collect();
    audio.insert(0, json!({ "label": "全部", "value": null }));
    let mut decades: Vec<Value> = arr(&tl, "decades")
        .iter()
        .map(|v| {
            let raw = v.as_str().unwrap_or("");
            json!({ "label": decade_label(raw), "value": raw })
        })
        .collect();
    decades.insert(0, json!({ "label": "全部", "value": null }));
    let mut rec: Vec<Value> = arr(&tl, "recognition_status")
        .iter()
        .map(|v| {
            let raw = v.as_i64().unwrap_or(0);
            json!({ "label": rec_label(raw), "value": raw.to_string() })
        })
        .collect();
    rec.insert(0, json!({ "label": "全部", "value": null }));

    // [lc-1805f] 类型行：按 tag/list.genres 的 **id 顺序**（= 飞牛原生 chips 顺序）取
    // tag/genres 中文表名。**同名不去重**（一比一飞鲸 `_buildFilterGroups`：同名多 id
    // 各自出 chip、各用各的 id 过滤）——探针实测服务端 genres 按 id 精确匹配、同名 id
    // 不互通（「科幻奇幻」id9 剧集 25 部 / id90001 剧集 72 部），此前「去重取首 id」
    // 在剧集页永远用电影侧 id（18 → 剧集 0 部），表现为剧集筛选漏结果/空结果。
    let genre_zh: std::collections::HashMap<i64, String> = genres
        .as_ref()
        .ok()
        .and_then(|v| v.as_array().cloned())
        .unwrap_or_default()
        .iter()
        .filter_map(|g| {
            let id = g.get("id").and_then(|x| x.as_i64())?;
            let name = g.get("value").and_then(|x| x.as_str())?.to_string();
            Some((id, name))
        })
        .collect();
    let list_genre_ids: Vec<i64> = tl
        .get("genres")
        .and_then(|x| x.as_array())
        .map(|a| a.iter().filter_map(|x| x.as_i64()).collect())
        .unwrap_or_default();
    let genres_out: Vec<Value> = list_genre_ids
        .iter()
        .filter_map(|id| {
            let name = genre_zh.get(id)?;
            Some(json!({ "label": name, "value": *id }))
        })
        .collect();
    let mut genres_out = genres_out;
    genres_out.insert(0, json!({ "label": "全部", "value": null }));

    let iso_map: std::collections::HashMap<String, String> = iso
        .as_ref()
        .ok()
        .and_then(|v| v.as_array().cloned())
        .unwrap_or_default()
        .iter()
        .filter_map(|e| {
            let k = e.get("key").and_then(|x| x.as_str())?.to_string();
            let v = e.get("value").and_then(|x| x.as_str()).unwrap_or("").to_string();
            Some((k, v))
        })
        .collect();
    let mut locate: Vec<Value> = arr(&tl, "locate")
        .iter()
        .map(|v| {
            let code = v.as_str().unwrap_or("");
            json!({ "label": iso_map.get(code).cloned().unwrap_or_else(|| code.to_string()), "value": code })
        })
        .collect();
    locate.insert(0, json!({ "label": "全部", "value": null }));

    let with_all = |mut xs: Vec<Value>| -> Vec<Value> {
        xs.insert(0, json!({ "label": "全部", "value": null }));
        xs
    };
    let str_opts = |xs: Vec<Value>| -> Vec<Value> {
        xs.iter()
            .map(|v| json!({ "label": v.as_str().unwrap_or(""), "value": v.as_str().unwrap_or("") }))
            .collect()
    };
    // [lc-1805f] 动态范围中文 label（飞鲸同款：仅 DolbyVision 有中文名，其余直出）
    let cr_label = |v: &str| -> String {
        match v {
            "DolbyVision" => "杜比视界".into(),
            x => x.to_string(),
        }
    };
    let color_range: Vec<Value> = arr(&tl, "color_range")
        .iter()
        .map(|v| {
            let raw = v.as_str().unwrap_or("");
            json!({ "label": cr_label(raw), "value": raw })
        })
        .collect();

    Ok(json!({
        "genres": genres_out,
        "resolutions": with_all(str_opts(arr(&tl, "resolutions"))),
        "colorRange": with_all(color_range),
        "audioType": audio,
        "locate": locate,
        "decades": decades,
        "recognition": rec,
    }))
}

/// 全局分类浏览：不带 ancestor/parent，按 tags.type 过滤（电影/电视节目/直播/其他）
/// [lc-1805] filters：飞鲸口径的筛选维度透传（服务端过滤，分页继续走服务端）。
#[tauri::command]
async fn get_items_global(
    app: AppHandle,
    state: State<'_, AppState>,
    type_filter: Option<Vec<String>>,
    page: Option<i64>,
    filters: Option<Value>,
    sort_column: Option<String>,
    sort_type: Option<String>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    // [lc-1805] 筛选维度透传（飞鲸口径：tags 除 type 外的九个键，全部服务端过滤）
    // [lc-1805f] "type" 同入白名单：与 get_items 一套合并规则（影视类型行整体替换 type）
    let mut tags = json!({ "type": type_filter.unwrap_or_default() });
    if let Some(f) = filters {
        if let (Some(dst), Some(src)) = (tags.as_object_mut(), f.as_object()) {
            for k in [
                "type", "genres", "resolution", "color_range", "audio_type", "locate",
                "decade", "recognition_status", "watched",
            ] {
                if let Some(v) = src.get(k) {
                    if !v.is_null() {
                        dst.insert(k.to_string(), v.clone());
                    }
                }
            }
        }
    }
    let mut v = client
        .call(
            &cfg.server,
            "/v/api/v1/item/list",
            "POST",
            &cfg.token,
            Some(json!({
                "tags": tags,
                "sort_type": sort_type.as_deref().unwrap_or("DESC"),
                "sort_column": sort_column.as_deref().unwrap_or("create_time"),
                "exclude_grouped_video": 1,
                "page": page.unwrap_or(1),
                "page_size": 60
            })),
        )
        .await?;
    metadata_override::apply_response_list(&app, &mut v);
    Ok(v)
}

/// [lc-1701] 演员页「入库状态」批量匹配。
/// 前端一次传入演员的全部作品（`works: [{ tmdbId?, bgmId?, title, originalTitle?, year?, mediaType }]`），
/// 后端分页拉取全局白名单（Movie/TV）媒体库后**本地一次性比对**，避免前端 N 次请求。
/// 返回 `{ owned: bool[], guids: (string|null)[], libraryCount }`，与入参下标一一对应。
/// 拉库失败直接返回 Err（前端据此隐藏徽章，不阻塞演员页）。
const LIB_MATCH_PAGE_SIZE: usize = 60;
const LIB_MATCH_MAX_PAGES: usize = 20; // 上限 1200 条（库内影视条目通常远低于此）

fn library_item_summary(it: &Value) -> Value {
    let s = |keys: &[&str]| -> String {
        for k in keys {
            if let Some(v) = it.get(*k).and_then(|x| x.as_str()) {
                let t = v.trim();
                if !t.is_empty() {
                    return t.to_string();
                }
            }
        }
        String::new()
    };
    let guid = s(&["guid", "Guid"]);
    let title = s(&["title", "name", "tv_title"]);
    let tv_title = s(&["tv_title", "tvTitle"]);
    let typ = s(&["type", "media_type"]);
    let poster = s(&["poster", "poster_path"]);
    let release_date = s(&["release_date", "air_date", "date"]);
    let vote_average = it
        .get("vote_average")
        .and_then(|v| {
            v.as_str()
                .map(|x| x.to_string())
                .or_else(|| v.as_f64().map(|n| format!("{n:.1}")))
        })
        .unwrap_or_default();
    let tmdb_id = it
        .get("tmdb_id")
        .or_else(|| it.get("tmdbId"))
        .and_then(|v| v.as_i64())
        .filter(|n| *n > 0);
    let mut obj = json!({
        "guid": guid,
        "title": title,
        "type": typ,
        "poster": poster,
        "release_date": release_date,
    });
    if !tv_title.is_empty() {
        obj["tv_title"] = json!(tv_title);
    }
    if !vote_average.is_empty() {
        obj["vote_average"] = json!(vote_average);
    }
    if let Some(tid) = tmdb_id {
        obj["tmdb_id"] = json!(tid);
    }
    obj
}

#[tauri::command]
async fn match_library_works(state: State<'_, AppState>, arg: Value) -> Result<Value, String> {
    let works = arg
        .get("works")
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();
    if works.is_empty() {
        return Ok(json!({ "owned": [], "guids": [], "items": [], "libraryCount": 0 }));
    }
    let cfg = state.config.read().await.clone();
    let mut items: Vec<Value> = Vec::new();
    let mut fn_err: Option<String> = None;
    if !cfg.server.trim().is_empty() && !cfg.token.trim().is_empty() {
        let client = fnapi::new_client();
        for page in 1..=LIB_MATCH_MAX_PAGES {
            match client
                .call(
                    &cfg.server,
                    "/v/api/v1/item/list",
                    "POST",
                    &cfg.token,
                    Some(json!({
                        "tags": { "type": ["Movie", "TV"] },
                        "sort_type": "DESC",
                        "sort_column": "create_time",
                        "exclude_grouped_video": 1,
                        "page": page,
                        "page_size": LIB_MATCH_PAGE_SIZE
                    })),
                )
                .await
            {
                Ok(v) => {
                    let list = v
                        .get("list")
                        .and_then(|x| x.as_array())
                        .cloned()
                        .unwrap_or_default();
                    let n = list.len();
                    items.extend(list);
                    // [lc-1727] 空页 / 本页不足一页 → 已到底（与前端 shouldLoadMore 同口径）
                    if n == 0 || !should_load_more(items.len(), None, LIB_MATCH_PAGE_SIZE) {
                        break;
                    }
                }
                Err(e) => {
                    fn_err = Some(e);
                    break;
                }
            }
        }
    }
    // 并入本地网盘媒体库作品（纯本地索引，零网络，支持未连飞牛时也能匹配网盘库）
    let cloud_items = cloud_as_fn::all_show_cards_json();
    items.extend(cloud_items);

    if items.is_empty() {
        if let Some(e) = fn_err {
            return Err(e);
        }
    }

    let mut by_guid: std::collections::HashMap<String, Value> =
        std::collections::HashMap::with_capacity(items.len());
    for it in &items {
        if let Some(g) = it
            .get("guid")
            .or_else(|| it.get("Guid"))
            .and_then(|x| x.as_str())
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
        {
            by_guid.entry(g.to_string()).or_insert_with(|| library_item_summary(it));
        }
    }

    let idx = libmatch::build_index(&items);
    let mut owned: Vec<bool> = Vec::with_capacity(works.len());
    let mut guids: Vec<Option<String>> = Vec::with_capacity(works.len());
    let mut matched_items: Vec<Option<Value>> = Vec::with_capacity(works.len());
    for w in &works {
        let key = libmatch::WorkKey::from_json(w);
        let g = libmatch::match_work(&idx, &key);
        let summary = g.as_ref().and_then(|guid| by_guid.get(guid).cloned());
        owned.push(g.is_some());
        guids.push(g);
        matched_items.push(summary);
    }
    Ok(json!({
        "owned": owned,
        "guids": guids,
        "items": matched_items,
        "libraryCount": items.len()
    }))
}

/// 条目详情：端点与响应字段对齐 FlyNarwhal（GET /v/api/v1/item/{guid}，camelCase 字段）
/// [lc-1417] **落盘缓存 120 天**：这是详情页最重的一次请求（简介/海报/演职员/评分全在里面），
/// 原来每次进页面都重拉 —— 用户反馈"每次打开是重新拉了一遍数据吗，要等一会才出现"。
/// [lc-1629] `force` = **跳过缓存读**（仍然写回）：编辑元数据/手动匹配/刷新元数据后，
/// 飞牛侧内容已变，详情页必须拿最新一份，否则标题/简介停在旧值（缓存 120 天，不 force 就看不到改动）。
#[tauri::command]
async fn get_item_detail(
    app: AppHandle,
    state: State<'_, AppState>,
    guid: String,
    force: Option<bool>,
    series_guid: Option<String>,
) -> Result<Value, String> {
    /* [lc-2597] 网盘条目分流：详情从本地索引 + TMDB 元数据现场拼，形状与飞牛
       `item/{guid}` 一致 —— `DetailView` 的两套版式（original / polaris）直接复用。
       **不写 disk_cache**：网盘元数据由 `cloud-metadata.json` 自己管 TTL（刮削/刷新
       会更新它），再叠一层 120 天缓存只会让「刷新元数据」看起来没反应。 */
    if let Some(g) = cloud_as_fn::parse(&guid) {
        use cloud_as_fn::CloudGuid;
        return match g {
            CloudGuid::Show { provider, title } => cloud_as_fn::show_detail_json(&provider, &title)
                .ok_or_else(|| format!("网盘库里找不到「{title}」")),
            // 集条目被直接打开（外部跳转/收藏）：返回所属剧的详情，详情页据 tv_title 定位
            CloudGuid::File { provider, file_id } => {
                cloud_as_fn::detail_of_file(&provider, &file_id)
                    .ok_or_else(|| format!("网盘库里找不到文件 {file_id}"))
            }
            other => Err(format!("该 guid 不是可打开的条目：{other:?}")),
        };
    }
    /* [lc-2614] 媒体服务器：详情直接从 Emby 取（`/Items/{id}`），
       形状与飞牛 `item/{guid}` 一致 —— `DetailView` 的两套版式（original / polaris）直接复用。
       集 guid 进来时升级成剧级详情（详情页本来就按剧展示，选集区自己定位当前集）。 */
    match emby_as_fn::parse(&guid) {
        Some(emby_as_fn::EmbyGuid::Show { account, item_id }) => {
            return emby_as_fn::show_detail_json(&account, &item_id)
                .await
                .ok_or_else(|| "媒体服务器上找不到该作品".to_string());
        }
        Some(emby_as_fn::EmbyGuid::File { account, item_id }) => {
            return emby_as_fn::detail_of_file(&account, &item_id)
                .await
                .ok_or_else(|| "媒体服务器上找不到该集".to_string());
        }
        Some(emby_as_fn::EmbyGuid::Season { account, item_id }) => {
            // 季 guid 当入口：返回季对象本身（前端会据 season_number 定位）
            return emby_as_fn::show_detail_json(&account, &item_id)
                .await
                .ok_or_else(|| "媒体服务器上找不到该季".to_string());
        }
        _ => {}
    }
    let cfg = state.config.read().await.clone();
    let key = format!("detail:item:{}", guid);
    let mut v = if !force.unwrap_or(false) {
        match disk_cache::json_get(&key, DETAIL_TTL_SECS) {
            Some(v) => v,
            None => {
                let client = fnapi::new_client();
                let path = format!("/v/api/v1/item/{}", guid);
                let v = client.call(&cfg.server, &path, "GET", &cfg.token, None).await?;
                disk_cache::json_put(&key, &v);
                v
            }
        }
    } else {
        let client = fnapi::new_client();
        let path = format!("/v/api/v1/item/{}", guid);
        let v = client.call(&cfg.server, &path, "GET", &cfg.token, None).await?;
        disk_cache::json_put(&key, &v);
        v
    };
    // [lc-1720] 本地手动元数据覆盖（剧根条目全字段；集条目仅补剧级信息）
    metadata_override::apply_to_item(&app, &mut v, series_guid.as_deref());
    Ok(v)
}

/// 全局聚合搜索（飞牛 `GET /v/api/v1/search/list?q=`，对齐 FlyNarwhal
/// `media_remote_data_source.dart:196` 的实际调用方式）。
///
/// 说明：
/// - 上游只接受 `q` 一个查询参数，**没有服务端分类过滤**；`category` 由前端在结果上过滤
///   （与 FlyNarwhal `capsule_search_box.dart:_filterItems` 一致）。这里仅透传回显，便于前端契约稳定。
/// - `page` 同理：该接口一次返回全部命中（`data` 是数组），不做分页；保留参数只为契约兼容。
/// - 返回统一视图：`guid/title/type/poster/year/rating/episodes/seasons/works/overview`，
///   并附 `item`（上游原始对象，供详情页直接复用）。缺失字段留空，不臆造。
#[tauri::command]
async fn search_items(
    app: AppHandle,
    state: State<'_, AppState>,
    query: String,
    category: Option<String>,
    page: Option<i64>,
) -> Result<Value, String> {
    let q = query.trim().to_string();
    if q.is_empty() {
        return Ok(json!({
            "list": [], "total": 0, "query": q,
            "category": category, "page": page.unwrap_or(1)
        }));
    }
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    let v = match client
        .call_get_query(
            &cfg.server,
            "/v/api/v1/search/list",
            &cfg.token,
            &[("q", q.clone())],
        )
        .await
    {
        Ok(v) => v,
        Err(e) => {
            // 兼容分支：个别 fnOS 版本的该路由只接受 POST body（历史网页实现）。
            // 仅在「路由未实现/方法不允许」时降级重试，网络/鉴权错误照常上报。
            let lower = e.to_ascii_lowercase();
            let method_rejected = lower.contains("not implemented")
                || lower.contains("method not allowed")
                || lower.contains("404")
                || lower.contains("405");
            if method_rejected {
                client
                    .call(
                        &cfg.server,
                        "/v/api/v1/search/list",
                        "POST",
                        &cfg.token,
                        Some(json!({ "q": q.clone() })),
                    )
                    .await?
            } else {
                return Err(e);
            }
        }
    };
    // 上游 data 直接是数组；兼容个别版本包成 { list: [...] } 的形态。
    let mut resp = if v.is_array() {
        json!({ "list": v })
    } else if v.get("list").is_some() {
        v
    } else {
        json!({ "list": [] })
    };
    // 本地手动元数据覆盖（只读叠加，与 get_items / get_items_global 同口径）
    metadata_override::apply_response_list(&app, &mut resp);
    let mut out: Vec<Value> = Vec::new();
    let mut seen = std::collections::HashSet::new();
    if let Some(list) = resp.get("list").and_then(|x| x.as_array()) {
        for raw in list {
            let view = search_item_view(raw);
            let guid = view.get("guid").and_then(|x| x.as_str()).unwrap_or("");
            // guid 缺失或重复：跳过（搜索接口偶发重复命中）
            if guid.is_empty() || seen.insert(guid.to_string()) {
                out.push(view);
            }
        }
    }
    let total = out.len();
    Ok(json!({
        "list": out,
        "total": total,
        "query": q,
        "category": category,
        "page": page.unwrap_or(1)
    }))
}

fn search_str(o: &serde_json::Map<String, Value>, keys: &[&str]) -> String {
    for k in keys {
        if let Some(v) = o.get(*k) {
            if let Some(s) = v.as_str() {
                let s = s.trim();
                if !s.is_empty() {
                    return s.to_string();
                }
            } else if let Some(n) = v.as_i64() {
                return n.to_string();
            } else if let Some(n) = v.as_f64() {
                return n.to_string();
            }
        }
    }
    String::new()
}

fn search_num(o: &serde_json::Map<String, Value>, keys: &[&str]) -> Option<i64> {
    for k in keys {
        if let Some(v) = o.get(*k) {
            if let Some(n) = v.as_i64() {
                return Some(n);
            }
            if let Some(s) = v.as_str() {
                if let Ok(n) = s.trim().parse::<i64>() {
                    return Some(n);
                }
            }
        }
    }
    None
}

/// [lc-1726] 取第一个**正数**字段（0/缺失继续找下一个）。
/// 季/集数用：`local_*`（实际入库）为 0 时仍能回退到 `number_*`。
fn search_num_pos(o: &serde_json::Map<String, Value>, keys: &[&str]) -> Option<i64> {
    keys.iter().find_map(|k| search_num(o, &[*k]).filter(|n| *n > 0))
}

/// 把上游条目归一为搜索下拉用的统一视图；`item` 保留原始对象。
fn search_item_view(raw: &Value) -> Value {
    let empty = serde_json::Map::new();
    let o = raw.as_object().unwrap_or(&empty);
    let guid = search_str(o, &["guid", "id"]);
    let title = search_str(o, &["title", "name", "tv_title"]);
    let ty = search_str(o, &["type"]);
    let mut poster = search_str(o, &["poster", "profile", "avatar", "image"]);
    if poster.is_empty() {
        if let Some(first) = o
            .get("poster_list")
            .and_then(|v| v.as_array())
            .and_then(|a| a.first())
        {
            if let Some(s) = first.as_str() {
                poster = s.to_string();
            } else if let Some(p) = first.get("path").and_then(|x| x.as_str()) {
                poster = p.to_string();
            }
        }
    }
    let date = search_str(o, &["release_date", "first_air_date", "air_date", "date"]);
    let year = {
        let head: String = date.chars().take(4).collect();
        if head.len() == 4 && head.chars().all(|c| c.is_ascii_digit()) {
            head
        } else {
            String::new()
        }
    };
    let rating = search_str(o, &["vote_average", "rating"]);
    // [lc-1726] 季/集数与海报卡同口径：优先 local_*（实际入库），再回退 number_*。
    let episodes = search_num_pos(o, &["local_number_of_episodes", "number_of_episodes"]);
    let seasons = search_num_pos(o, &["local_number_of_seasons", "number_of_seasons"]);
    let works = search_num(o, &["number_of_item", "number_of_works"]);
    let overview = search_str(o, &["overview", "description", "biography"]);
    json!({
        "guid": guid,
        "title": title,
        "type": ty,
        "poster": poster,
        "year": year,
        "rating": rating,
        "episodes": episodes,
        "seasons": seasons,
        "works": works,
        "overview": overview,
        "item": raw.clone()
    })
}

/// 轮播数据：全局白名单查询（对齐主仓库 itemListApi.ts —— type:['Movie','TV']、
/// 最近更新在前、排除未识别/直播/个人视频），不限定库。
#[tauri::command]
async fn get_carousel_items(app: AppHandle, state: State<'_, AppState>) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    if !has_fnos_session(&cfg.server, &cfg.token) {
        return Ok(json!({ "list": [], "total": 0 }));
    }
    let client = fnapi::new_client();
    let mut v = client
        .call(
            &cfg.server,
            "/v/api/v1/item/list",
            "POST",
            &cfg.token,
            Some(json!({
                "tags": { "type": ["Movie", "TV"] },
                "sort_type": "DESC",
                "sort_column": "create_time",
                "exclude_grouped_video": 1,
                "page": 1,
                "page_size": 24
            })),
        )
        .await?;
    metadata_override::apply_response_list(&app, &mut v);
    Ok(v)
}

/* ───────────────── [版本] 同一剧/集的多版本（多文件）─────────────────
   照抄 FlyNarwhal 的语义与展示方式（lib/ui/features/movie_detail/movie_detail_screen.dart
   的 `_MediaSourceBoxes` / `_initializeSelection` / `_onVideoStreamSelected`）：

   · **识别**：不是客户端按剧名/季集/文件名去猜，而是飞牛服务端已经把「同一剧集的两个版本」
     归到同一个 item 下；`GET /v/api/v1/stream/list/{guid}` 的 `video_streams[]` 会为每个
     媒体文件返回一条记录（各自的 `media_guid`）。客户端判定「多版本」= video_streams.len() > 1。
   · **展示**：详情页把每条视频流渲染成一个可点选的「版本盒子」，标签为
     `分辨率大写 + 色域`（`color_range_type == "DolbyVision"` 显示「杜比视界」）。
   · **默认版本**：`POST /v/api/v1/play/info {item_guid}` 返回的 `media_guid`
     （服务端记住的上次播放版本；无记录时是服务端默认版本）；没有则取第一条。
   · **播放**：把选中的 `media_guid` 回传给 `play/info`（见 resolve_play_guid），
     服务端据此返回该文件对应的拉流 guid / 音频字幕流。

   本命令只读，不写任何服务端状态。 */
#[tauri::command]
async fn get_media_versions(state: State<'_, AppState>, guid: String) -> Result<Value, String> {
    /* [lc-2597] 网盘条目分流：网盘侧没有「同一集多版本」这个模型（一个文件就是一条），
       返回空版本列表 —— `DetailView` 对空列表的处理就是「不显示版本盒子、直接播」，
       正是我们想要的。不返回错误，否则详情页会弹「版本加载失败」这种噪音。 */
    if cloud_as_fn::parse(&guid).is_some() {
        return Ok(json!({ "versions": [], "selected_media_guid": "" }));
    }
    /* [lc-2614] 媒体服务器同样没有「同一集多版本」模型（一个 Episode 就是一个文件），
       返回空版本列表 → `DetailView` 不显示版本盒子、直接播。 */
    if emby_as_fn::parse(&guid).is_some() {
        return Ok(json!({ "versions": [], "selected_media_guid": "" }));
    }
    let cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录".into());
    }
    let client = fnapi::new_client();
    let path = format!("/v/api/v1/stream/list/{}", guid);
    let raw = client
        .call(&cfg.server, &path, "GET", &cfg.token, None)
        .await?;
    // 兼容两种响应形态：{code,data:{...}} 或直接 {...}
    let data = raw.get("data").cloned().unwrap_or(raw);
    let streams = data
        .get("video_streams")
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();
    let str_of = |s: &Value, k: &str| {
        s.get(k)
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .to_string()
    };
    let num_of = |s: &Value, k: &str| {
        s.get(k)
            .and_then(|v| v.as_i64())
            .or_else(|| s.get(k).and_then(|v| v.as_f64()).map(|f| f as i64))
            .unwrap_or(0)
    };
    // [版本文案] 上游 `video_streams[].title` 实测恒为空、云端/STRM 条目分辨率与色域也空，
    // 唯一可区分信息在同响应的 `files[]`：`files[].guid === video_streams[].media_guid`。
    // [lc-2246] 同时取文件体积 `file_size`：详情页版本卡要显示「大小」这一项关键信息。
    // 上游字段名不确定（`file_size` / `size` / `bytes` 都见过），这里按顺序探测，
    // 数字与字符串两种形态都认。
    // [lc-2273] 同时取文件完整路径 `file_path`（editorial 详情页「文件位置」行展示）：
    // 上游字段名同样不确定，按序探测；取不到就是空串，前端整行不渲染。
    let file_meta: std::collections::HashMap<String, (String, i64, String)> = data
        .get("files")
        .and_then(|v| v.as_array())
        .map(|files| {
            files
                .iter()
                .filter_map(|f| {
                    let g = str_of(f, "guid");
                    if g.is_empty() {
                        return None;
                    }
                    let name = str_of(f, "file_name");
                    let size = ["file_size", "size", "bytes", "fsize", "fileSize"]
                        .iter()
                        .find_map(|k| {
                            f.get(*k).and_then(|v| {
                                v.as_i64().or_else(|| {
                                    v.as_str().and_then(|s| s.trim().parse::<i64>().ok())
                                })
                            })
                        })
                        .unwrap_or(0);
                    let path = ["path", "file_path", "filepath", "full_path", "dir_path", "dir"]
                        .iter()
                        .find_map(|k| {
                            f.get(*k)
                                .and_then(|v| v.as_str())
                                .map(|s| s.trim().to_string())
                                .filter(|s| !s.is_empty())
                        })
                        .unwrap_or_default();
                    Some((g, (name, size, path)))
                })
                .collect()
        })
        .unwrap_or_default();
    let versions: Vec<Value> = streams
        .iter()
        .map(|s| {
            let media_guid = str_of(s, "media_guid");
            let (file_name, file_size, file_path) = file_meta
                .get(&media_guid)
                .cloned()
                .unwrap_or_else(|| (String::new(), 0, String::new()));
            json!({
                "media_guid": media_guid,
                "file_name": file_name,
                // [lc-2246] 体积（字节；0 = 上游没给）。前端按 GB/MB 格式化展示。
                "file_size": file_size,
                // [lc-2273] 完整路径（上游没给就是空串，前端整行不渲染）。
                "file_path": file_path,
                "title": str_of(s, "title"),
                "resolution_type": str_of(s, "resolution_type"),
                "color_range_type": str_of(s, "color_range_type"),
                "codec_name": str_of(s, "codec_name"),
                "codec_type": str_of(s, "codec_type"),
                "width": num_of(s, "width"),
                "height": num_of(s, "height"),
                "bit_depth": num_of(s, "bit_depth"),
                "dv_profile": num_of(s, "dv_profile"),
                "bps": num_of(s, "bps"),
                "duration": num_of(s, "duration"),
                "is_bluray": s.get("is_bluray").and_then(|v| v.as_bool()).unwrap_or(false),
                // 与 FlyNarwhal `VideoStream.isNotExist` 同口径（ext1 == -1 为 STRM 等占位流）
                "is_not_exist": num_of(s, "ext1") == -1,
                // [lc-2396] Polaris 详情页「技术规格」区需要的额外字段（纯追加，老消费者不受影响）。
                // 上游 stream/list 的 video_streams 本身就带这些；字段名先按 fnOS web 前端实际
                // 读取的名字（codec_name / frame_rate / profile / color_* / channels），
                // 再补几个常见别名做探测 —— 取不到就是空/0，前端那一格显示「—」。
                "profile": str_of(s, "profile"),
                "color_primaries": str_of(s, "color_primaries"),
                "color_space": str_of(s, "color_space"),
                "color_transfer": str_of(s, "color_transfer"),
                "color_range": str_of(s, "color_range"),
                // 帧率：上游既可能是数字 "24" 也可能是 "23.976" 字符串，
                // 还可能是 {fps_num, fps_den} 对象，统一折算成 f64（取不到 = 0）。
                "frame_rate": s.get("frame_rate").and_then(|v| {
                    v.as_f64()
                        .or_else(|| v.as_str().and_then(|x| x.trim().parse::<f64>().ok()))
                        .or_else(|| {
                            let n = v.get("fps_num").and_then(|x| x.as_f64()).unwrap_or(0.0);
                            let d = v.get("fps_den").and_then(|x| x.as_f64()).unwrap_or(0.0);
                            if n > 0.0 && d > 0.0 { Some(n / d) } else { None }
                        })
                }).unwrap_or(0.0),
            })
        })
        .filter(|v| v.get("media_guid").and_then(|x| x.as_str()).map(|s| !s.is_empty()).unwrap_or(false))
        .collect();
    // 默认选中 = play/info 的 media_guid（服务端记住的上次播放版本）。
    // 失败不致命：前端回落到本地记忆 / 第一条。
    let selected_media_guid = client
        .call(
            &cfg.server,
            "/v/api/v1/play/info",
            "POST",
            &cfg.token,
            Some(json!({ "item_guid": guid })),
        )
        .await
        .ok()
        .and_then(|p| {
            p.get("media_guid")
                .and_then(|v| v.as_str())
                .map(|s| s.trim().to_string())
        })
        .unwrap_or_default();
    // [lc-2396] 技术规格区用的**当前版本附加信息**：音频流摘要 + 字幕流数量 + 容器格式。
    // 全部来自同一次 `stream/list` 响应的 `audio_streams` / `subtitle_streams` / `files[]`，
    // 不额外发请求。取不到的项留空，前端那一格显示「—」（不编数字）。
    let media_specs = {
        // 音频流：优先挑 play/info 记住的 audio_guid；没有就取第一条。
        let audio_arr = data
            .get("audio_streams")
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();
        let sub_count = data
            .get("subtitle_streams")
            .and_then(|v| v.as_array())
            .map(|a| a.len())
            .unwrap_or(0);
        // 容器格式：优先 files[].container / ext，其次从文件名后缀取。
        let container = data
            .get("files")
            .and_then(|v| v.as_array())
            .and_then(|files| {
                files.iter().find_map(|f| {
                    ["container", "format", "ext"]
                        .iter()
                        .find_map(|k| {
                            f.get(*k)
                                .and_then(|v| v.as_str())
                                .map(|s| s.trim().to_string())
                                .filter(|s| !s.is_empty())
                        })
                        .or_else(|| {
                            let name = str_of(f, "file_name");
                            name.rsplit_once('.')
                                .map(|(_, ext)| ext.trim().to_uppercase())
                                .filter(|e| !e.is_empty() && e.len() <= 5)
                        })
                })
            })
            .unwrap_or_default();
        let audio: Vec<Value> = audio_arr
            .iter()
            .map(|a| {
                json!({
                    "guid": str_of(a, "guid"),
                    "codec_name": str_of(a, "codec_name"),
                    "language": str_of(a, "language"),
                    "title": str_of(a, "title"),
                    // 声道数（上游 `channels`；fnOS web 前端也读这个名字）
                    "channels": num_of(a, "channels"),
                    "bit_rate": num_of(a, "bit_rate").max(num_of(a, "bps")),
                    "sample_rate": num_of(a, "sample_rate"),
                    "is_default": num_of(a, "is_default"),
                })
            })
            .filter(|v| {
                v.get("guid").and_then(|x| x.as_str()).map(|s| !s.is_empty()).unwrap_or(false)
                    || v.get("codec_name").and_then(|x| x.as_str()).map(|s| !s.is_empty()).unwrap_or(false)
            })
            .collect();
        // 记住的音频轨：play/info 的 audio_guid（失败不影响主流程，交给前端取第一条）。
        let selected_audio_guid = client
            .call(
                &cfg.server,
                "/v/api/v1/play/info",
                "POST",
                &cfg.token,
                Some(json!({ "item_guid": guid })),
            )
            .await
            .ok()
            .and_then(|p| {
                p.get("audio_guid")
                    .and_then(|v| v.as_str())
                    .map(|s| s.trim().to_string())
            })
            .unwrap_or_default();
        json!({
            "audio_streams": audio,
            "selected_audio_guid": selected_audio_guid,
            "subtitle_count": sub_count,
            "container": container,
        })
    };
    Ok(json!({
        "versions": versions,
        "selected_media_guid": selected_media_guid,
        // [lc-2396] Polaris 详情页技术规格区（纯追加字段；老调用方忽略即可）
        "specs": media_specs,
    }))
}

// ───────────────────────── 播放 / mpv 控制 ─────────────────────────

// [lc-106] 内嵌宿主窗 / WebView 挖洞 / 裁洞同步 已随「独立 mpv 窗口」模式整体移除。
// 需要回看请用 git 历史（lc-105 及之前）。

/// [lc-102] 静默重登 —— 等价于主仓库 Electron 版播放前的 `refreshSessionCookie`（media.ts:537）。
/// 差别只在凭据来源：它从 Electron 的 `persist:fntv` 会话里读 Cookie 塞进代理 URL；
/// 我们没有那个会话，但配置文件里存着账号密码（含「记住密码/自动登录」）⇒ 直接重登拿新 token，
/// 新 token 会写回配置并用于后续代理 URL 的 `cookie=Trim-MC-token=...` 参数。
async fn relogin(app: &AppHandle, cfg: &Config) -> Result<Config, String> {
    let client = fnapi::new_client();
    let server = fnapi::normalize_server(&cfg.server);
    let data = request_login_token(&client, &server, cfg.username.trim(), &cfg.password)
        .await
        .map_err(|e| friendly_login_error(&e))?;
    let token = data
        .get("token")
        .and_then(|t| t.as_str())
        .ok_or("重登响应缺少 token")?
        .to_string();
    let server = client.resolve_final_base(&server, &token).await;
    let mut c = cfg.clone();
    c.server = server;
    c.token = token;
    config::save(app, &c).await?;
    Ok(c)
}


/// [lc-1615] 播放解析结果。原先是 `(guid, type, title)` 三元组；观影记录要在「成功起播」
/// 那一刻落盘海报/锚点 id/季集号等元数据，而 play/info 的响应本就包含它们 —— 就地扩展，
/// 免得起播后再补一次网络请求。
struct PlayResolution {
    /// 拉流用 guid（Episode/Movie）
    play_guid: String,
    /// [progress] 该条目的媒体/流 guid（play/info 顶层字段）——回传飞牛 `play/record` 必需。
    /// 缺任何一个都只影响「继续观看」回传，不影响本地播放/本地历史。
    media_guid: String,
    video_guid: String,
    audio_guid: String,
    subtitle_guid: String,
    /// 类型（Movie / Episode / ...）
    kind: String,
    /// 展示标题（`剧名 - SxxEyy: 集名` 形态，供 mpv force-media-title）
    media_title: String,
    /// 剧名（电影为空）
    tv_title: String,
    /// 集名（item.title；电影 = 片名）
    ep_title: String,
    /// 海报（NAS 相对路径；可能为空）
    poster: String,
    /// trim_id 锚点解析出的 TMDB / Bangumi id（可能为空）
    tmdb_id: String,
    bgm_id: String,
    /// 季号 / 集号（0 = 无）
    season: i64,
    episode: i64,
    /// 所属季 guid（剧集 = play/info 的 parent_guid；电影为空）
    parent_guid: String,
    /// [speed] **剧级** guid（跨季也同一部剧）：play/info 顶层或 item 上的
    /// `series_guid`/`seriesGuid`。飞牛多数版本没有该字段 → 空串，倍速键回退到
    /// 「季 guid / 剧名」规则（与 `history::series_key_of` 一致）。
    series_guid: String,
    /// [lc-1631] 条目总时长（ms；0 = 未知）。play/info 的 item.duration（秒）折算，
    /// 年度报告按「进度 × 总时长」折算观看量时需要。
    duration_ms: u64,
    /// [lc-2365] 服务端续播点（`play/info` **顶层** `ts`，秒；0 = 无进度）。mpv 的
    /// watch-later 在 Windows 强杀退出时会丢，起播用它兜底（详情页进度条与实际起播同源）。
    ///
    /// 层级必须是**顶层**：飞牛 `play/info` 的进度字段叫 `ts`，在 `data` 顶层；
    /// `data.item` 里对应用途的字段叫 `watched_ts`（见参考实现
    /// `Fntv-Plus/src/modules/fn_api/types.ts` 的 `PlayInfo.ts` 与 `item.watched_ts`）。
    /// lc-1841 当年误读 `item.ts`（该字段不存在）→ 续播点恒为 0，只剩 watch-later 一层，
    /// 而 watch-later 会随后端直链 URL（含 token/签名）变化而失配 → 每次重装/换链都从头播。
    pos_secs: f64,
    /// [live] 电视直播直链（`play/info.live_channels[].path`）。
    ///
    /// 直播**不能**走 Go 代理 `playvideo`（该接口对直播返回 500，旧项目 Fntv-Plus
    /// `media.ts:926-941` 的 lc-631/lc-632 结论相同），必须把 path 原样交给播放器。
    /// `Some` 时 `play_guid`/`media_guid` 等进度字段均无意义。
    live_url: Option<String>,
}

/// [live] 从 `play/info` 响应里挑选直播线路，返回 `(path, 线路名)`。
///
/// 规则（照抄旧项目 Fntv-Plus `processSingleMedia`）：
///   1. 优先第一条 `can_play != 0`（缺省视为可播）且有非空 `path` 的线路；
///   2. 若没有可播标记，退回第一条有非空 `path` 的线路；
///   3. 完全没有 `live_channels` / 无可用 path → `None`（按普通媒体走代理）。
fn pick_live_channel(info: &Value) -> Option<(String, Option<String>)> {
    let arr = info.get("live_channels")?.as_array()?;
    let has_path = |c: &&Value| {
        c.get("path")
            .and_then(|p| p.as_str())
            .map(|s| !s.trim().is_empty())
            .unwrap_or(false)
    };
    let chan = arr
        .iter()
        .find(|c| {
            has_path(c)
                && c.get("can_play")
                    .and_then(|x| x.as_i64())
                    .map(|n| n != 0)
                    .unwrap_or(true)
        })
        .or_else(|| arr.iter().find(has_path))?;
    let path = chan.get("path")?.as_str()?.trim().to_string();
    if path.is_empty() {
        return None;
    }
    let name = chan
        .get("file_name")
        .and_then(|p| p.as_str())
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty());
    Some((path, name))
}

/// [lc-2365] 从 `play/info` 响应解析**服务端续播点**（秒）。
///
/// 字段层级由参考实现实测确定（`Fntv-Plus/src/modules/fn_api/types.ts`）：
///   · 进度字段是响应**顶层**的 `ts`（`PlayInfo.ts`，注释「播放进度时间戳（秒）」）；
///   · `data.item` 里同用途的字段叫 `watched_ts`（`PlayInfo.item.watched_ts`）——
///     **`item` 里没有 `ts`**。lc-1841 当年读的是 `item.ts`，所以续播点恒为 0，
///     只剩 mpv 本地 watch-later 一层；而 watch-later 的键含代理直链整条 URL
///     （token/端口/sourceIndex 都在 query 里），换机重装/换链后即失配 → 「每次从 0 开始」。
///
/// 取值顺序：顶层 `ts` → 顶层 `watched_ts` → `item.watched_ts`。
/// 兼容字符串数字（个别版本把秒数写成 `"1234"`）；负数/非法一律按 0（= 无进度）。
fn play_secs_from_play_info(info: &Value) -> f64 {
    fn num_at(v: Option<&Value>) -> i64 {
        let Some(v) = v else { return 0 };
        v.as_i64()
            .or_else(|| v.as_f64().map(|f| f as i64))
            .or_else(|| v.as_str().and_then(|s| s.trim().parse::<i64>().ok()))
            .unwrap_or(0)
    }
    let it = info.get("item");
    let p = num_at(info.get("ts"))
        .max(0)
        .max(num_at(info.get("watched_ts")))
        .max(num_at(it.and_then(|i| i.get("watched_ts"))));
    p as f64
}

/// [lc-105] 解析「真正要拉流的 guid」：`POST /v/api/v1/play/info {item_guid}` → 取回 `data.guid`
/// （Episode/Movie）。**mpv 路径与页面内 `<video>` 路径共用这一份**（lc-102/103 实测结论：
/// 代理只认具体媒体的 guid，给容器 guid 会 500）。会话失效时会用保存的密码静默重登一次。
async fn resolve_play_guid(
    app: &AppHandle,
    state: &AppState,
    cfg: &mut Config,
    guid: &str,
    media_guid: Option<&str>,
) -> Result<PlayResolution, String> {
    let client = fnapi::new_client();
    // [版本] 照抄 FlyNarwhal：选中某个版本时把它的 `media_guid` 一并交给 play/info，
    // 服务端返回该媒体文件对应的拉流 guid / 音频字幕流；不传则由服务端按
    // 「上次播放的版本」/ 默认版本决定（与飞鲸详情页的默认选中逻辑一致）。
    let media_guid = media_guid.map(|s| s.trim()).filter(|s| !s.is_empty());
    let body = || {
        let mut b = json!({ "item_guid": guid });
        if let Some(mg) = media_guid {
            b["media_guid"] = json!(mg);
        }
        b
    };
    let mut probe = client
        .call(&cfg.server, "/v/api/v1/play/info", "POST", &cfg.token, Some(body()))
        .await;
    if probe.is_err() && !cfg.password.is_empty() {
        libmpv::trace("[play/info] 失败，尝试用保存的密码静默重登后重试");
        match relogin(app, cfg).await {
            Ok(fresh) => {
                *state.config.write().await = fresh.clone();
                *cfg = fresh;
                probe = client
                    .call(&cfg.server, "/v/api/v1/play/info", "POST", &cfg.token, Some(body()))
                    .await;
            }
            Err(e) => libmpv::trace(&format!("[play/info] 重登失败: {e}")),
        }
    }
    match probe {
        Ok(info) => {
            let t = info.get("type").and_then(|x| x.as_str()).unwrap_or("");
            let mut g = guid.to_string();
            if let Some(x) = info.get("guid").and_then(|x| x.as_str()) {
                if !x.is_empty() {
                    g = x.to_string();
                }
            }
            // [lc-1556] 提取标题（供 mpv 的 force-media-title）：uosc_danmaku 靠
            // media-title 解析番名/集数来走「自建源 → B站 → 弹弹play」的加载链，
            // 没有标题时脚本会直接跳过自动匹配（用户看到的"变成兜底弹弹play"）。
            // 标题拼法对齐主仓库 mpv.ts getTitle()：`剧名 - S1E5: 集名`（电影只有集名）。
            let it = info.get("item").cloned().unwrap_or_else(|| json!({}));
            let get_s = |k: &str| {
                it.get(k)
                    .and_then(|v| v.as_str())
                    .map(|s| s.trim().to_string())
                    .filter(|s| !s.is_empty())
            };
            let get_n = |k: &str| {
                it.get(k)
                    .and_then(|v| v.as_i64())
                    .or_else(|| it.get(k).and_then(|v| v.as_f64()).map(|f| f as i64))
                    // 部分版本把集号/季号写成字符串（"3"），别因此退化成 0。
                    .or_else(|| {
                        it.get(k)
                            .and_then(|v| v.as_str())
                            .and_then(|s| s.trim().parse::<i64>().ok())
                    })
                    .unwrap_or(0)
            };
            // [progress] 飞牛 `play/record` 需要的流 guid（play/info 顶层，实测同旧项目）。
            let top_s = |k: &str| {
                info.get(k)
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .trim()
                    .to_string()
            };
            // [live] 电视直播：play/info 顶层 `live_channels[]` 才是可播地址
            // （如 `http://192.168.31.170:1905/{streamId}`，网关 302 → 外部 CDN HLS）。
            // 与旧项目 Fntv-Plus `src/main/handlers/plugins/media.ts:926-941` 一致。
            let live = pick_live_channel(&info);
            let live_url = live.as_ref().map(|(u, _)| u.clone());
            let live_name = live.as_ref().and_then(|(_, n)| n.clone());
            if let Some(u) = &live_url {
                libmpv::trace(&format!(
                    "[play/info] 直播线路: {} → {}",
                    live_name.as_deref().unwrap_or("线路"),
                    &u.chars().take(120).collect::<String>()
                ));
            }
            let ep_title = get_s("title")
                .or_else(|| get_s("name"))
                // 最后兜底：个别条目只有文件名（带扩展名，聊胜于无）。
                .or_else(|| get_s("file_name"))
                .or_else(|| {
                    let t = top_s("title");
                    (!t.is_empty()).then_some(t)
                })
                .or_else(|| {
                    let t = top_s("name");
                    (!t.is_empty()).then_some(t)
                })
                .or_else(|| live_name.clone())
                .unwrap_or_default();
            // [title] 剧名来源：`item.tv_title` 并非每集都有；飞牛 `play/info` 的条目上
            // 更常见的字段是 `item.parent_title`（旧项目 skip/douban 同步都用
            // `parent_title || title`）。只读 tv_title 会让剧集标题退化成「只剩集标题」，
            // 弹幕按番名匹配自然失败。这里按 tv_title → parent_title → 顶层同名字段逐级兜底。
            let tv_title = get_s("tv_title")
                .or_else(|| get_s("parent_title"))
                .or_else(|| {
                    let t = top_s("parent_title");
                    (!t.is_empty()).then_some(t)
                })
                .or_else(|| {
                    let t = top_s("tv_title");
                    (!t.is_empty()).then_some(t)
                });
            // 季/集号同样做 snake_case / camelCase 双格式兼容（飞牛各版本不一致）。
            let season = get_n("season_number").max(get_n("seasonNumber"));
            let episode = get_n("episode_number").max(get_n("episodeNumber"));
            // [lc-1561] 季/集号缺失时不拼 "S0E0"：那会在弹幕面板的番名里留下 "- : " 残渣
            // （fnOS 未提供 season/episode 时 season=episode=0 → "番名 - S0E0: 集名" →
            // uosc_danmaku 的 bili_fast_parse 剥掉 "S0E0" 后只剩 "番名 - : 集名"）。
            // 现在统一交给 `playlist_episode_title`：集号 > 0 才拼 SxxEyy（季号缺省记 0，
            // 特别篇也能看出集号），集名缺失时保留 SxxEyy 而不留裸冒号。
            // [lc-1615] tv_title 之后还要进历史记录，这里只借用不移动。
            let media_title = playlist_episode_title(
                tv_title.as_deref().unwrap_or(""),
                season,
                episode,
                &ep_title,
            );
            // [lc-1561] 自建源的「系列级匹配记忆」用季 guid 做键（同一部剧的各集共用，
            // 命中一次后续集免搜索）。主仓库要再发一次 play/info 才拿到（resolveSeriesKey），
            // 这里响应就在手上，直取省一次往返。字段名与主仓库同口径：
            // parent_guid 优先，其次 item.parent_guid；都没有则退回本集 guid。
            let parent_guid = info
                .get("parent_guid")
                .and_then(|x| x.as_str())
                .filter(|s| !s.is_empty())
                .map(|s| s.to_string())
                .or_else(|| {
                    it.get("parent_guid")
                        .and_then(|x| x.as_str())
                        .filter(|s| !s.is_empty())
                        .map(|s| s.to_string())
                })
                .unwrap_or_else(|| g.clone());
            // [speed] 剧级 guid（优先于季 guid，跨季也能同剧共享倍速）：
            // 飞牛多数版本的 play/info 不带这个字段 → 空串，调用方回退季 guid。
            let series_guid = info
                .get("series_guid")
                .and_then(|x| x.as_str())
                .or_else(|| info.get("seriesGuid").and_then(|x| x.as_str()))
                .or_else(|| it.get("series_guid").and_then(|x| x.as_str()))
                .or_else(|| it.get("seriesGuid").and_then(|x| x.as_str()))
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
                .unwrap_or_default();
            // [live] 直播无剧集概念，不写弹幕匹配元数据（避免 uosc_danmaku 空搜）。
            if live_url.is_none() {
                danmaku_shim::write_play_meta(&g, &parent_guid, &media_title, season, episode, t);
            }
            libmpv::trace(&format!(
                "[play/info] ok type={t} 原始={guid} → 拉流用={g} 标题={media_title:?} 系列键={parent_guid}"
            ));
            if matches!(t, "TV" | "Season" | "Collection" | "Directory" | "Folder") {
                return Err(format!(
                    "「{t}」没有可播放的具体媒体 —— 请在选集里点具体一集再播放"
                ));
            }
            // [lc-1615] 历史记录元数据（海报/锚点 id）就地取：play/info 响应里现成，不用二次请求。
            let poster = history::pick_img(it.get("posters"));
            let (tmdb_id, bgm_id) = history::parse_trim_ids(&get_s("trim_id").unwrap_or_default());
            // [lc-1631] 总时长（秒 → 毫秒）：年度报告折算观看量的依据。
            let dur_sec = get_n("duration");
            let duration_ms = if dur_sec > 0 { (dur_sec as u64) * 1000 } else { 0 };
            // [lc-2365] 服务端续播点（顶层 `ts`，秒）。层级见 `PlayResolution::pos_secs` 的注释。
            let pos_secs = play_secs_from_play_info(&info);
            let (media_guid, video_guid, audio_guid, subtitle_guid) = (
                top_s("media_guid"),
                top_s("video_guid"),
                top_s("audio_guid"),
                top_s("subtitle_guid"),
            );
            Ok(PlayResolution {
                play_guid: g,
                media_guid,
                video_guid,
                audio_guid,
                subtitle_guid,
                kind: if live_url.is_some() {
                    "LiveChannel".to_string()
                } else {
                    t.to_string()
                },
                media_title,
                tv_title: tv_title.unwrap_or_default(),
                ep_title,
                poster,
                tmdb_id,
                bgm_id,
                season,
                episode,
                parent_guid,
                series_guid,
                duration_ms,
                pos_secs,
                live_url,
            })
        }
        Err(e) => {
            libmpv::trace(&format!("[play/info] 失败: {e}"));
            Err(format!("获取播放信息失败：{e}"))
        }
    }
}

/// [playlist] 播放列表条目（整季连播用）。
#[derive(Clone)]
struct PlaylistEntry {
    guid: String,
    title: String,
    duration_secs: f64,
    /// [theintrodb] 该集的季/集号（0 = episode/list 未提供）：随 skip-metadata 下发给
    /// smart_skip，使整季连播时每一集都能按自己的集号查片头片尾，而不是沿用起播集。
    season: i64,
    episode: i64,
}

/// [playlist] 拼单集展示标题（`resolve_play_guid` 的 media_title 与整季 #EXTINF 共用）：
/// `剧名 - SxxEyy: 集名`；集名为空时保留 `剧名 - SxxEyy`（不留下裸的 `": "`）；
/// 季集号缺失时退化为 `剧名 - 集名` / `剧名` / 集名。
///
/// 判据是 **集号 > 0**（不是「季号 > 0 且集号 > 0」）：飞牛对部分剧集只给
/// `episode_number`、季号缺省为 0（特别篇/未分季），旧写法会把 `S0E3` 整个丢掉，
/// 弹幕脚本与 uosc 就看不出这是第几集。电影/个人视频的集号是 0，因此不会出现 `S0E0`。
///
/// [title] 拼装前先把剧名/集名转简体：本函数是 `media_title`、整季 `#EXTINF`、
/// `write_play_meta` 展示字段与 PotPlayer 标题的**共同源头**，在这里转换即可一次覆盖，
/// 且格式（`剧名 - S1E3: 集名`）不受影响。`PlayResolution` 里的原始 `tv_title`/
/// `ep_title` 保持繁体原样，继续供弹幕/跳过/历史匹配使用。
fn playlist_episode_title(tv: &str, season: i64, episode: i64, ep_title: &str) -> String {
    let tv = zh::to_simplified(tv.trim());
    let ep_title = zh::to_simplified(ep_title.trim());
    let tv = tv.as_str();
    let ep_title = ep_title.as_str();
    let has_ep = episode > 0;
    let se = if has_ep {
        format!("S{}E{}", season.max(0), episode)
    } else {
        String::new()
    };
    match (tv.is_empty(), has_ep, ep_title.is_empty()) {
        (false, true, false) => format!("{tv} - {se}: {ep_title}"),
        (false, true, true) => format!("{tv} - {se}"),
        (false, false, false) => format!("{tv} - {ep_title}"),
        (false, false, true) => tv.to_string(),
        (true, true, false) => format!("{se}: {ep_title}"),
        (true, true, true) => se,
        (true, false, _) => ep_title.to_string(),
    }
}

/// [playlist] 拉整季集列表（优先命中详情页同一份 10 分钟磁盘缓存，避免重复请求）。
async fn season_episode_values(cfg: &Config, season_guid: &str) -> Result<Vec<Value>, String> {
    let key = format!("detail:episodes:{}", season_guid);
    if let Some(v) = disk_cache::json_get(&key, DETAIL_LIST_TTL_SECS) {
        if let Some(arr) = v.as_array() {
            return Ok(arr.clone());
        }
    }
    let client = fnapi::new_client();
    let path = format!("/v/api/v1/episode/list/{}", season_guid);
    let v = client.call(&cfg.server, &path, "GET", &cfg.token, None).await?;
    disk_cache::json_put(&key, &v);
    Ok(v.as_array().cloned().unwrap_or_default())
}

/// [folder-playlist] 个人视频（type=Video）的**整文件夹连播**取数。
///
/// 背景：个人视频在飞牛侧没有季/集概念，`play/info` 只解析出**当前这一个**文件；
/// 旧实现因此只把它单条塞进播放器 —— 每次播放只能播一个，无法上下集切换。
/// 修复口径（对齐「整季连播」的既有形态）：定位当前文件所属文件夹（Directory），
/// 用 `item/list` 钻取同目录条目，只保留视频文件、按文件名自然排序，
/// 当前文件定位到正确索引，交给 mpv 的多条目 M3U / PotPlayer 面板追加复用。
///
/// 安全边界：父级**必须**是未识别文件夹（Directory/Folder）才枚举；库根/虚拟库的
/// 父 guid 不是文件夹，若照样枚举会把整个媒体库当播放列表 → 直接放弃，保持单条播放。
async fn video_folder_values(
    cfg: &Config,
    res: &PlayResolution,
    original_guid: &str,
) -> Result<Vec<Value>, String> {
    let client = fnapi::new_client();
    // ① 定位所属文件夹 guid：优先 play/info 的 parent_guid；缺失/等于自身时再查 item/detail 兜底。
    let mut folder_guid = res.parent_guid.trim().to_string();
    if folder_guid.is_empty() || folder_guid == res.play_guid || folder_guid == original_guid {
        let key = format!("detail:item:{}", original_guid);
        let detail = if let Some(v) = disk_cache::json_get(&key, DETAIL_LIST_TTL_SECS) {
            v
        } else {
            let v = client
                .call(
                    &cfg.server,
                    &format!("/v/api/v1/item/{}", original_guid),
                    "GET",
                    &cfg.token,
                    None,
                )
                .await?;
            disk_cache::json_put(&key, &v);
            v
        };
        let inner = detail.get("data").unwrap_or(&detail);
        folder_guid = inner
            .get("parent_guid")
            .and_then(|x| x.as_str())
            .or_else(|| inner.get("parentGuid").and_then(|x| x.as_str()))
            .unwrap_or("")
            .trim()
            .to_string();
    }
    if folder_guid.is_empty() {
        return Ok(Vec::new());
    }
    // ② 确认父级确实是文件夹：库根/虚拟库不枚举，避免把整库当播放列表。
    let key = format!("detail:item:{}", folder_guid);
    let parent_detail = if let Some(v) = disk_cache::json_get(&key, DETAIL_LIST_TTL_SECS) {
        v
    } else {
        match client
            .call(
                &cfg.server,
                &format!("/v/api/v1/item/{}", folder_guid),
                "GET",
                &cfg.token,
                None,
            )
            .await
        {
            Ok(v) => {
                disk_cache::json_put(&key, &v);
                v
            }
            Err(_) => return Ok(Vec::new()),
        }
    };
    let ptype = parent_detail
        .get("data")
        .unwrap_or(&parent_detail)
        .get("type")
        .and_then(|x| x.as_str())
        .unwrap_or("");
    if !(ptype == "Directory" || ptype == "Folder") {
        return Ok(Vec::new());
    }
    // ③ 钻取同目录条目（对齐 get_items 文件夹分支：parent_guid + exclude_grouped_video=0）。
    let body = json!({
        "parent_guid": folder_guid,
        "exclude_grouped_video": 0,
        "sort_type": "ASC",
        "sort_column": "sort_title",
        "page_size": 200,
        "page": 1,
        "tags": { "type": ["Movie", "Video"] }
    });
    let v = client
        .call(&cfg.server, "/v/api/v1/item/list", "POST", &cfg.token, Some(body))
        .await?;
    let mut list: Vec<Value> = v
        .get("list")
        .and_then(|x| x.as_array())
        .cloned()
        .unwrap_or_default();
    // 只保留视频文件（滤掉子文件夹/Directory 等）；按文件名自然序，保证集数顺序（2 在 10 前）。
    list.retain(|it| {
        let t = it.get("type").and_then(|x| x.as_str()).unwrap_or("");
        t == "Video" || t == "Movie"
    });
    list.sort_by(|a, b| natural_cmp(&video_sort_key(a), &video_sort_key(b)));
    Ok(list)
}

/// [folder-playlist] 个人视频排序键：文件名（含扩展名）优先，缺省回退 title/name。
/// 集数顺序通常体现在文件名（`01.mp4`、`第2话.mkv`），因此按原始文件名做自然序。
fn video_sort_key(v: &Value) -> String {
    ["file_name", "fileName", "title", "name"]
        .iter()
        .find_map(|k| {
            v.get(*k)
                .and_then(|x| x.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
        })
        .unwrap_or("")
        .to_string()
}

/// [folder-playlist] 去掉最后一个扩展名（仅用于播放列表展示标题）。
fn strip_ext(name: &str) -> String {
    match name.rfind('.') {
        Some(pos) if pos > 0 => name[..pos].to_string(),
        _ => name.to_string(),
    }
}

/// [folder-playlist] 自然序比较：连续数字段按数值大小比较（`ep2` < `ep10`），
/// 其余字符不区分 ASCII 大小写。用于把同目录视频按文件名排出正确集数顺序。
fn natural_cmp(a: &str, b: &str) -> std::cmp::Ordering {
    use std::cmp::Ordering;
    let av: Vec<char> = a.chars().collect();
    let bv: Vec<char> = b.chars().collect();
    let (mut i, mut j) = (0usize, 0usize);
    while i < av.len() && j < bv.len() {
        let (ca, cb) = (av[i], bv[j]);
        if ca.is_ascii_digit() && cb.is_ascii_digit() {
            let si = i;
            while i < av.len() && av[i].is_ascii_digit() {
                i += 1;
            }
            let sj = j;
            while j < bv.len() && bv[j].is_ascii_digit() {
                j += 1;
            }
            let na: String = av[si..i].iter().collect();
            let nb: String = bv[sj..j].iter().collect();
            let ta = na.trim_start_matches('0');
            let tb = nb.trim_start_matches('0');
            let ord = ta.len().cmp(&tb.len()).then_with(|| ta.cmp(tb));
            if ord != Ordering::Equal {
                return ord;
            }
        } else {
            let ord = ca.to_ascii_lowercase().cmp(&cb.to_ascii_lowercase());
            if ord != Ordering::Equal {
                return ord;
            }
            i += 1;
            j += 1;
        }
    }
    (av.len() - i).cmp(&(bv.len() - j))
}

/// [playlist] 构建多条目 M3U 播放列表：每条 = 本机 Go 代理 URL（含 token），
/// `#EXTINF` 标题用于 mpv/PotPlayer 的 media-title 与播放列表面板显示。
///
/// URL 时效说明：这里写入的是 `http://127.0.0.1:22346/api/v1/playvideo/<guid>` 形式的
/// **本机代理地址**，不是源站直链；真正的云盘/网盘直链由 Go 代理在 mpv 请求该条目时
/// 按需解析。因此一次性构建整季列表是安全的（不会提前消耗/过期任何直链），
/// 上下集切换也不需要后端再解析一次。token 失效时由既有 end-file error 链路提示。
fn build_playlist_m3u(cfg: &Config, entries: &[PlaylistEntry]) -> String {
    let mut s = String::from("#EXTM3U\n");
    for e in entries {
        let title = e.title.replace(['\r', '\n'], " ");
        let dur = if e.duration_secs > 0.0 {
            e.duration_secs.round() as i64
        } else {
            -1
        };
        s.push_str(&format!("#EXTINF:{dur},{title}\n"));
        s.push_str(&proxy::play_url(cfg, &e.guid));
        s.push('\n');
    }
    s
}

/// [theintrodb] 组装 smart_skip 的 `skip-metadata` 载荷（guid → 元数据）。
///
/// 键必须与 Lua 侧 `mutils.extract_id_and_query` 的解析结果一致：它从播放地址
/// `/api/v1/playvideo/<guid>?...` 里取 guid。整季播放列表每条都是本机代理 URL，
/// 所以键正好是 `PlaylistEntry::guid`；单条播放则用 `play/info` 返回的 `play_guid`。
///
/// 值：`{ tmdb, season?, episode? }`。tmdb 为空或非数字时返回**空对象** ——
/// 没有 TMDB 锚点就查不到 theintrodb，下发空表不会误触发（Lua 侧 `meta == nil` 时静默等待）。
fn build_skip_metadata(
    tmdb_id: &str,
    current_guid: &str,
    season: i64,
    episode: i64,
    entries: &[PlaylistEntry],
) -> Value {
    build_skip_metadata_with_mal(tmdb_id, 0, current_guid, season, episode, entries)
}

/// 组装 smart_skip 的 `skip-metadata` 载荷，同时支持 TMDB ID（TheIntroDB）与 MAL ID（AniSkip）：
/// 即使 TMDB 彻底落空（`tmdb_id == ""`），只要 `mal_id > 0` 仍可下发 `{ mal, season?, episode? }`
/// 让 mpv 的 `smart_skip` 走 AniSkip 精确跳过 OP/ED。
fn build_skip_metadata_with_mal(
    tmdb_id: &str,
    mal_id: i64,
    current_guid: &str,
    season: i64,
    episode: i64,
    entries: &[PlaylistEntry],
) -> Value {
    let tmdb = tmdb_id.trim();
    let has_tmdb = !tmdb.is_empty() && tmdb.bytes().all(|b| b.is_ascii_digit());
    let has_mal = mal_id > 0;
    let mut map = serde_json::Map::new();
    if !has_tmdb && !has_mal {
        return Value::Object(map);
    }
    let meta = |season: i64, episode: i64| {
        let mut m = serde_json::Map::new();
        if has_tmdb {
            m.insert("tmdb".to_string(), json!(tmdb));
        }
        if has_mal {
            m.insert("mal".to_string(), json!(mal_id));
        }
        // 0 = 未知：省略该键，Lua 侧按「无季集号」查询（电影/单集不拼 S0E0）。
        if season > 0 {
            m.insert("season".to_string(), json!(season));
        }
        if episode > 0 {
            m.insert("episode".to_string(), json!(episode));
        }
        Value::Object(m)
    };
    if entries.is_empty() {
        if !current_guid.is_empty() {
            map.insert(current_guid.to_string(), meta(season, episode));
        }
    } else {
        for e in entries {
            if !e.guid.is_empty() {
                map.insert(e.guid.clone(), meta(e.season, e.episode));
            }
        }
    }
    Value::Object(map)
}

/// [theintrodb] 把 skip 元数据推给 mpv 内的 smart_skip 脚本（fire-and-forget）。
///
/// 用 `script-message skip-metadata <json>` 而不是写配置/重启脚本：
///   · 脚本在 `file-loaded` 时按当前播放地址的 guid 查表，整季列表一次下发即可逐集命中；
///   · 失败（mpv 已退出/管道断开）只影响兜底，不影响播放；
///   · 空表不发，避免无意义的脚本消息。
async fn push_skip_metadata(state: &AppState, payload: Value) {
    // 空对象也要发：脚本侧 `skip_meta_map = meta` 是**整表替换**，
    // 发空表可清掉上一部片的残留，避免换片后仍按旧表查（换集/换片必须同步）。
    if !payload.is_object() {
        return;
    }
    // 先克隆 Arc 再释放锁：command_no_reply 内部可能等待写管道，不占着 state.mpv。
    let session = state.mpv.lock().await.clone();
    if let Some(m) = session {
        m.command_no_reply(json!([
            "script-message",
            "skip-metadata",
            payload.to_string()
        ]))
        .await;
    }
}

/// [lc-105] **页面内播放（B站/爱奇艺式真内嵌）**的直链 + 元信息。
/// 前端把返回的 url 直接喂给页面里的 `<video>` —— 视频成为 DOM 的一部分：
/// 随页面滚动/圆角/裁剪，HTML 控件随便盖，没有窗口套窗口、没有挖洞。
/// 代理吐的是标准 HTTP MP4 且支持 Range（lc-103 修好 guid 之后实测），浏览器可直接播。
/// 浏览器不支持的容器（MKV 等）由前端 onError 回退到 mpv 路径。
/// [lc-1943] 前端延迟采样落盘（`[lat]` 前缀）：会话失效探活等前端埋点写进 anibox.log。
#[tauri::command]
fn lat_trace(msg: String) {
    crate::libmpv::trace(&format!("[lat] {msg}"));
}

#[tauri::command]
async fn player_source(
    state: State<'_, AppState>,
    app: AppHandle,
    guid: String,
) -> Result<Value, String> {
    let mut cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录".into());
    }
    let res = resolve_play_guid(&app, &state, &mut cfg, &guid, None).await?;
    // [live] 直播直链不走 Go 代理（当前前端未使用本入口，仍保持一致语义）。
    let url = match res.live_url.clone() {
        Some(live) => live,
        None => {
            proxy::ensure(&cfg.proxy_path, &state.proxy_child).await?;
            proxy::play_url(&cfg, &res.play_guid)
        }
    };
    Ok(json!({
        "url": url,
        "guid": res.play_guid,
        "type": res.kind,
    }))
}

#[tauri::command]
async fn play_item(
    state: State<'_, AppState>,
    app: AppHandle,
    guid: String,
    media_guid: Option<String>,
    from_start: Option<bool>,
) -> Result<(), String> {
    /* [lc-2597] 网盘条目分流：**播放走既有 `cloud_play`**，用户要求
       「点击播放全部和现有的保持一致」—— 网盘播放本来就有三档画质决策
       （直链续签代理 / 本地 remux / 服务端转码）与续签重连，全部在 cloud_play 里，
       这里只把 guid 拆回 (provider, fileId) 转交。
       剧/季 guid 进来（用户在详情页点「播放」但拿的是剧级 guid）→ 取第一集转交；
       一集都没有则明确报错，不做静默失败。 */
    if let Some(parsed) = cloud_as_fn::parse(&guid) {
        use cloud_as_fn::CloudGuid;
        /* [lc-2601] 目标 = (provider, fileId)；同时带上**刮削好的展示标题**。
           用户报障「播放的标题变成源文件名」—— 原始文件名长这样：
             `[Nekomoe kissaten&LoliHouse] LIAR GAME - 01 [WebRip 1080p HEVC-10bit AAC ASSx2].mkv`
           要做的是把它换成「剧名 - S1E01: 集名」（与飞牛链路同口径）。 */
        let (provider, file_id, display) = match parsed {
            CloudGuid::File { provider, file_id } => {
                let d = cloud_as_fn::play_display_title(&provider, &file_id);
                (provider, file_id, d)
            }
            CloudGuid::Show { provider, title } | CloudGuid::Season { provider, title, .. } => {
                let (p, f) = cloud_as_fn::first_playable(&provider, &title)
                    .ok_or_else(|| format!("「{title}」在网盘里没有可播文件"))?;
                let d = cloud_as_fn::play_display_title(&p, &f);
                (p, f, d)
            }
            CloudGuid::Lib { .. } => return Err("这是媒体库，不是可播放条目".into()),
        };
        let name = cloud_as_fn::file_name(&provider, &file_id).unwrap_or_default();
        return crate::cloud::cloud_play(app, state, provider, file_id, name, None, display)
            .await
            .map(|_| ());
    }
    /* [lc-2614] 媒体服务器条目：走 `emby::play_item_titled`（与网盘页同一套取流实现，
       static 直连原文件 + X-Emby-Token 头 + 自签证书开关）。
       剧/季/电影 guid 进来时先取第一集；标题用「剧名 - S1E05: 集名」，
       不用 Emby 的 Episode.Name（实测常是原始文件名）。 */
    if let Some(parsed) = emby_as_fn::parse(&guid) {
        use emby_as_fn::EmbyGuid;
        let (account, file_id, display) = match parsed {
            EmbyGuid::File { account, item_id } => {
                let d = emby_as_fn::play_display_title(&account, &item_id).await;
                (account, item_id, d)
            }
            EmbyGuid::Show { account, item_id } | EmbyGuid::Season { account, item_id } => {
                let f = emby_as_fn::first_playable(&account, &item_id)
                    .await
                    .ok_or_else(|| "该作品在媒体服务器上没有可播文件".to_string())?;
                let d = emby_as_fn::play_display_title(&account, &f).await;
                (account, f, d)
            }
            EmbyGuid::Lib { .. } => return Err("这是媒体库，不是可播放条目".into()),
        };
        let name = emby_as_fn::file_name(&account, &file_id).await.unwrap_or_default();
        return crate::emby::play_item_titled(
            &app,
            &state,
            &account,
            &file_id,
            &name,
            display.as_deref(),
        )
        .await
        .map(|_| ());
    }
    let mut cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录".into());
    }

    // [lc-1551] 顺序重排：**mpv 先起来**，网络准备全部并行。
    //
    // 实测耗时（anibox.log）：launch 开始 → file-loaded 共 3.26s，而 mpv 自报的
    // 加载只用 292ms、spawn 只用 259ms ⇒ 约 3s 全花在「等网络」（resolve_play_guid
    // 要飞牛 API 往返解析出真正的 Episode guid；probe 要等 Go 代理给出可播流）。
    // 原实现把这些**串行放在启动 mpv 之前**，用户点击后要干等数秒才看到窗口。
    //
    // 现在：点击 → 立刻拉起 mpv 窗口（用户马上有反馈）→ 同时并行解析 guid /
    // 起代理 / 预检直链 → 全部就绪后 loadfile。失败则回滚（关掉刚起的空窗）。
    // 保留 lc-109 的原意：失败仍给明确错误，而不是"开个空窗干等着"。
    let _ = app.emit("mpv-load", json!({ "phase": "start" }));

    // [lc-1551] 阶段计时：每步都记一条，下次「还慢」时有数可查（不再靠猜）。
    let t_play = std::time::Instant::now();
    let stage = |name: &str| {
        libmpv::trace(&format!("[play/stage] {name} @ {}ms", t_play.elapsed().as_millis()));
    };

    // ① [lc-1559] **先解析，再启动 mpv（URL 直接放进命令行）**——起播零 IPC 依赖。
    //
    // 为什么不再"先起窗口再 loadfile"：实测（stage 日志）mpv 启动/加载头几秒内
    // 事件循环被脚本、滤镜、D3D 初始化占住，**任何经 IPC 发送的命令都会卡到秒级**
    // （loadfile/no-reply 写管道也会阻塞）——这是 mpv --input-ipc-server 的固有行为，
    // 不是我们锁的问题（换 spawn_blocking 也一样卡）。
    //
    // 原项目（主仓库 mpv.ts）本来就是**先拼好 M3U8 播放列表、再把文件路径交给 mpv
    // 启动参数**——mpv 一启动就开始播，全程不依赖 IPC。本仓库 lc-106 改独立窗口时
    // 引入了"先 idle 启动 + IPC loadfile"的形态，正是本次一系列起播卡顿的根源。
    //
    // 现在回归主仓库形态：
    //   解析 guid（飞牛 API）→ 写单条目 M3U8（#EXTINF 标题 → media-title → 弹幕链）
    //   → mpv 命令行直接带该 M3U8 ⇒ 窗口出现即开始加载，无 idle 空窗。
    let res = resolve_play_guid(&app, &state, &mut cfg, &guid, media_guid.as_deref()).await?;
    stage("guid-resolved");
    // [live] 直播直链：不经 Go 代理，也不回传进度（直播没有 media_guid/duration）。
    let is_live = res.live_url.is_some();
    if is_live {
        fnos_progress::begin("", "");
    } else {
        // [progress] 起播即记住这一集的流 guid：首帧进度回传时无需再发一次 play/info。
        fnos_progress::remember(fnos_progress::PlayMeta {
            item_guid: res.play_guid.clone(),
            media_guid: res.media_guid.clone(),
            video_guid: res.video_guid.clone(),
            audio_guid: res.audio_guid.clone(),
            subtitle_guid: res.subtitle_guid.clone(),
        });
        // 退出兜底跟踪器：series guid = 本地历史记录键（下面 history::record 用的同一个 guid）。
        //
        // [speed] 同时算一个**剧级倍速键**（与 history 去重键同一套规则）：
        // 同一部剧的所有集共用一个键 → 任意一集调的倍速，切到同剧其它集沿用；
        // 换剧则用该剧自己的记录（无记录回 1.0）。拿不到剧级标识（直播 / 本地文件 /
        // 在线源）时为空串 → playback_speed 不持久化，保持 1.0。
        //   · guid 用 play/info 解析出的实际条目 guid（电影 = 自身）；
        //   · title 只取「剧名」层级（tv_title → 顶层 media_title），绝不用集标题 ——
        //     否则同剧各集会被拆成不同键，又退回「按集」。
        let speed_key = if !res.series_guid.is_empty() {
            // 有剧级 guid（跨季同一部剧）→ 最精确的剧级键。
            format!("series:{}", res.series_guid)
        } else {
            history::series_key_from_parts(
                &res.play_guid,
                &res.parent_guid,
                &res.kind,
                &res.tmdb_id,
                &res.bgm_id,
                if !res.tv_title.is_empty() {
                    &res.tv_title
                } else {
                    &res.media_title
                },
            )
        };
        fnos_progress::begin_with_speed_key(&guid, &res.play_guid, &speed_key);
    }
    let direct_url = if let Some(live) = res.live_url.clone() {
        live
    } else {
        // 同步缓存最新 NAS 增强服务配置，供 127.0.0.1:22347 本地服务在 mpv 切集/加载时读取 NAS 片头片尾
        nas_service::cache_runtime_config(&cfg);
        // 起播前幂等确保纯 Rust 弹幕本地服务（127.0.0.1:22347）与最新配置已就绪，
        // 避免 mpv Lua 自动补源时连不上或读到过期配置。
        let _ = danmaku_shim::write_danmu_config(&cfg);
        let _ = danmaku_shim::ensure(&cfg.mpv_path, &state.danmaku_child, "rust").await;
        proxy::ensure(&cfg.proxy_path, &state.proxy_child).await?;
        stage("proxy-ready");
        proxy::play_url(&cfg, &res.play_guid)
    };

    let display_title: String = res
        .media_title
        .replace(['\u{300E}', '\u{300F}', '\u{300C}', '\u{300D}', '\u{3010}', '\u{3011}', '\u{3014}', '\u{3015}', '\u{300A}', '\u{300B}', '\u{3008}', '\u{3009}', '\u{201C}', '\u{201D}', '\u{0027}', '\u{2019}'], "")
        .trim()
        .to_string();

    // 播放列表：剧集 → 拉整季 `episode/list` 构建多条目列表；电影/单集/列表拉取失败 →
    // 回退单条目（行为与修复前一致，确保单集电影不受影响）。
    let (kind, _player_path) = player::resolve_player(&cfg)?;
    let mut entries: Vec<PlaylistEntry> = Vec::new();
    let mut start_index = 0usize;
    // [lc-1841/lc-2365] 起播集续播点，**优先级照参考实现**
    // （`Fntv-Plus/src/main/handlers/plugins/media.ts` 的「续播修复」段）：
    //   ① `play/info` 顶层 `ts` —— 被点击集的真实进度（服务端只在这里回填）；
    //   ② `episode/list` 每集的 `ts` —— 往往没回填（只有 watched 标记），仅作兜底；
    // 顺序反过来的话，列表里那条陈旧值会顶掉真实进度。
    let restart = from_start.unwrap_or(false);
    let mut resume_secs = 0.0f64;
    if !is_live {
        if restart {
            // 「从头开始播放」：先归零飞牛服务端播放进度（对齐网页端 POST /play/record ts=0），
            // 并强制本地起播位置为 0，避免后续 episode/list 旧进度顶回。
            let client = fnapi::new_client();
            let _ = client
                .call(
                    &cfg.server,
                    "/v/api/v1/play/record",
                    "POST",
                    &cfg.token,
                    Some(json!({
                        "media_guid": res.media_guid,
                        "item_guid": res.play_guid,
                        "ts": 0,
                    })),
                )
                .await;
            resume_secs = -1.0;
        } else {
            resume_secs = res.pos_secs;
            // 若已连接 AniBox NAS 增强服务并开启自动跳过片头，且当前为新集起播（进度 < 5s），
            // 快速拉取 NAS 本地片头分析结果并直接跳到片头结束点。
            if resume_secs < 5.0
                && res.kind == "Episode"
                && cfg.nas_service_enabled
                && cfg.nas_service_use_skip
                && cfg.nas_service_auto_skip_intro
            {
                if let Some(seg) = nas_service::fetch_segments_quick(&cfg, &res.play_guid).await {
                    if seg.intro_end > 5.0 && (seg.duration <= 0.0 || seg.intro_end < seg.duration * 0.5) {
                        libmpv::trace(&format!(
                            "[nas-skip] 命中 NAS 片头分段 [{:.1}s ~ {:.1}s]，自动从 {:.1}s 起播",
                            seg.intro_start, seg.intro_end, seg.intro_end
                        ));
                        resume_secs = seg.intro_end;
                    }
                }
            }
        }
    }
    if res.kind == "Episode" && !res.parent_guid.is_empty() {
        match season_episode_values(&cfg, &res.parent_guid).await {
            Ok(list) if list.len() > 1 => {
                for ep in &list {
                    let g = ep
                        .get("guid")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .trim()
                        .to_string();
                    if g.is_empty() {
                        continue;
                    }
                    // [lc-2365] 只在①取不到且非从头播放时才用列表里的 ts（见上方优先级说明）
                    if !restart && resume_secs <= 0.0 && (g == res.play_guid || g == guid) {
                        resume_secs = ep.get("ts").and_then(|v| v.as_f64()).unwrap_or(0.0);
                    }
                    // [title] 逐集字段兼容：飞牛 `episode/list` 各版本字段名不一致
                    // （snake_case / camelCase），集标题还可能只在 `name` / `file_name` 上。
                    // 取不到时按「缺省」处理：季号回落起播集的季号，集号/集名留空
                    // （宁可只显示剧名，也不要凭空造一个集号去喂 skip-metadata）。
                    let num_of = |keys: &[&str]| -> Option<i64> {
                        keys.iter().find_map(|k| {
                            ep.get(*k).and_then(|v| {
                                v.as_i64().or_else(|| {
                                    v.as_str().and_then(|s| s.trim().parse::<i64>().ok())
                                })
                            })
                        })
                    };
                    let se = num_of(&["season_number", "seasonNumber"]).unwrap_or(res.season);
                    let no = num_of(&["episode_number", "episodeNumber"]).unwrap_or(0);
                    let t = ["title", "name", "file_name", "fileName"]
                        .iter()
                        .find_map(|k| {
                            ep.get(*k)
                                .and_then(|v| v.as_str())
                                .map(str::trim)
                                .filter(|s| !s.is_empty())
                        })
                        .unwrap_or("")
                        .to_string();
                    let dur = ep
                        .get("duration")
                        .and_then(|v| v.as_f64())
                        .unwrap_or(0.0);
                    entries.push(PlaylistEntry {
                        guid: g,
                        title: playlist_episode_title(&res.tv_title, se, no, &t),
                        duration_secs: dur,
                        season: se,
                        episode: no,
                    });
                }
                // 定位被点击的那一集：play/info 返回的 guid 与 episode/list 的 guid 通常一致；
                // 两者任一命中即可。找不到就整季回退单集，避免"点了 A 却从第 1 集播"。
                match entries
                    .iter()
                    .position(|e| e.guid == res.play_guid)
                    .or_else(|| entries.iter().position(|e| e.guid == guid))
                {
                    Some(idx) => start_index = idx,
                    None => {
                        libmpv::trace("[playlist] 当前集不在 episode/list 中，回退单集播放");
                        entries.clear();
                    }
                }
            }
            Ok(_) => {}
            Err(e) => libmpv::trace(&format!("[playlist] 拉取整季集列表失败，回退单集: {e}")),
        }
    } else if res.kind == "Video" && !is_live {
        // [folder-playlist] 个人视频：把「当前文件所在文件夹」里的全部视频建成播放列表，
        // 当前文件定位到正确索引（可上下集切换）。修复前只把单个文件塞进播放器。
        match video_folder_values(&cfg, &res, &guid).await {
            Ok(list) if list.len() > 1 => {
                for it in &list {
                    let g = it
                        .get("guid")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .trim()
                        .to_string();
                    if g.is_empty() {
                        continue;
                    }
                    let t = strip_ext(&video_sort_key(it));
                    let dur = it.get("duration").and_then(|v| v.as_f64()).unwrap_or(0.0);
                    entries.push(PlaylistEntry {
                        guid: g,
                        // 个人视频没有季/集号：`playlist_episode_title("",0,0,名)` 只留文件名。
                        title: playlist_episode_title("", 0, 0, &t),
                        duration_secs: dur,
                        season: 0,
                        episode: 0,
                    });
                }
                match entries
                    .iter()
                    .position(|e| e.guid == res.play_guid)
                    .or_else(|| entries.iter().position(|e| e.guid == guid))
                {
                    Some(idx) => start_index = idx,
                    None => {
                        libmpv::trace("[playlist] 当前视频不在文件夹列表中，回退单集播放");
                        entries.clear();
                    }
                }
            }
            Ok(_) => {}
            Err(e) => libmpv::trace(&format!("[playlist] 拉取文件夹视频列表失败，回退单集: {e}")),
        }
    }
    let multi = entries.len() > 1;
    // [lc-2365] 走到这里说明整季列表没命中起播集（或本来就不是剧集）：resume_secs 已在
    // 上面用 `play/info` 顶层 ts 预置为本集进度，这里只兜「电影 / 单人视频」那条路径
    // ——它同样走 res.pos_secs，所以此处不再重复赋值，只保留一句可查的 trace。
    if !is_live && !restart && resume_secs <= 0.0 && res.pos_secs > 0.0 {
        resume_secs = res.pos_secs;
    }

    // 自带 mpv：多条目 M3U（自然顺序 + --playlist-start 定位），单条沿用原单条目 M3U8；
    // PotPlayer：一律播「点击集」的代理直链（relay 包可读名）。
    //
    // [lc-1751] 旧版在 PotPlayer 多集时把**本地 m3u 文件路径**交给 player::launch ——
    // launch_potplayer 会把它注册进本地 relay，relay 再拿 reqwest 去取 `C:\...\anibox-playlist.m3u`
    // 这种 Windows 路径 → reqwest URL 构建直接报错 → 每个请求都 502，PotPlayer 窗口报
    // 「服务已关闭或地址错误」（真机日志：19 连发 `转发失败 … builder error for url`）。
    // 对标原项目 Fntv-Plus potplayer.ts（lc-297）：PotPlayer 起播只带**单集** shim URL，
    // 其余集在窗口就绪后用 `/Current /add` 追加进面板（见下方 panel append），从不喂 m3u 文件。
    let mut playlist_start: Option<usize> = None;
    let url = if is_live {
        // [live] 直播：直链原样交给播放器（mpv 自己跟随 302 拉 HLS；
        // PotPlayer 由 player::launch 的 direct 分支跳过 relay）。
        direct_url.clone()
    } else if kind == "potplayer" {
        // [lc-1751] PotPlayer（单集/多集一致）：播「点击集」的代理直链（launch 内经 relay
        // 包可读名 URL）；整季面板其余集在起播后经 `/Current /add` 追加（见下方 panel append）。
        direct_url.clone()
    } else if multi {
        let path = std::env::temp_dir().join("anibox-playlist.m3u");
        let m3u = build_playlist_m3u(&cfg, &entries);
        std::fs::write(&path, m3u).map_err(|e| format!("写播放列表失败: {e}"))?;
        playlist_start = Some(start_index);
        path.to_string_lossy().to_string()
    } else {
        let m3u8_path = std::env::temp_dir().join("anibox-play.m3u8");
        let m3u8 = format!("#EXTM3U\n#EXTINF:-1,{}\n{}\n", display_title, direct_url);
        std::fs::write(&m3u8_path, m3u8).map_err(|e| format!("写播放列表失败: {e}"))?;
        m3u8_path.to_string_lossy().to_string()
    };
    stage(if multi { "playlist-prepared" } else { "url-prepared" });

    // ② 统一入口：mpv 内部复用会话/新建；PotPlayer 逐集拉起。
    let duration_secs = if res.duration_ms > 0 {
        res.duration_ms as f64 / 1000.0
    } else {
        0.0
    };
    // [lc-1751] PotPlayer 的 relay 可读名（PotPlayer 把 URL 末段当标题显示）：多集时用
    // 「剧名 - S01E03: 集标题」逐集形态（对标原项目 shim 名），其余沿用剧名。
    let player_title = if kind == "potplayer" && !is_live && multi {
        entries
            .get(start_index)
            .map(|e| e.title.clone())
            .unwrap_or_else(|| display_title.clone())
    } else {
        display_title.clone()
    };
    let launch_res = player::launch(
        &app,
        &state,
        &cfg,
        &url,
        &player_title,
        resume_secs,
        duration_secs,
        None,
        &[],
        playlist_start,
        is_live,
    )
    .await;
    stage("player-launched");

    // [lc-2304] 起播后异步查一次清晰度档位：多档才在 mpv 底栏显示切换按钮。
    // 放这里（launch 已返回）而不是起播前，避免多打一次网络往返拖慢起播；
    // 直播没有 quality 概念，跳过。
    if !is_live {
        player::spawn_push_qualities(&app, &cfg, &res.play_guid);
        player::spawn_push_versions(&app, &cfg, &res.play_guid, &res.media_guid);
    }

    // [lc-1615] 落一笔本机播放历史（观影记录页数据源）：走到这里 = 已解析出可播地址并
    // 交给播放器（URL 已在启动参数里，mpv 一启动即开始加载）。
    // [lc-1710] 先记录、后传播播放器错误：mpv 的 IPC 连接超时（mpv.rs）或 PotPlayer
    // 启动失败时，用户其实已经看到播放窗口/已起播，若因 `?` 提前返回就会丢记录 ——
    // 新规则要求「只要起播就必须有观影记录」，故此处不再受 launch 结果影响。
    history::record(
        &app,
        history::WatchRecord {
            // 条目 guid：仅用于回填对位/打开详情；去重由 history 内部按剧级 series_key 完成
            guid: guid.clone(),
            title: if !res.tv_title.is_empty() {
                res.tv_title.clone()
            } else if !res.ep_title.is_empty() {
                res.ep_title.clone()
            } else {
                res.media_title.clone()
            },
            episode: history::episode_label(res.season, res.episode),
            poster: res.poster.clone(),
            tmdb_id: res.tmdb_id.clone(),
            bgm_id: res.bgm_id.clone(),
            media_type: res.kind.clone(),
            played_at: history::now_ms(),
            source: "fnos".into(),
            source_name: String::new(),
            parent_guid: res.parent_guid.clone(),
            // [lc-1631] 起播时能拿到的真实字段：条目总时长。实际观看时长（watched_ms）
            // 要播完才知道 → 留 0，由前端会话计时在播放结束回填（record_watch_session）。
            duration_ms: res.duration_ms,
            watched_ms: 0,
            progress: 0.0,
            finished: false,
            ..Default::default()
        },
    );
    // 记录已落盘，再决定是否向调用方报播放器启动错误。
    launch_res?;

    // [lc-1751] PotPlayer 整季面板追加（对标 Fntv-Plus potplayer.ts populatePlaylistPanel，
    // lc-297）：起播只带点击集；窗口就绪后把其余集以可读名 relay URL 经 `/Current /add`
    // 追加进 PotPlayer 播放列表面板 —— 面板显示整季、本集播完由 PotPlayer 顺序连播。
    // 库内播放经 Go 代理自带鉴权（token 在 URL 里），relay 目标无需额外播放头。
    // 延时 + 代次号双保险：窗口未就绪时 /Current 会丢；用户已切下一部时追加必须放弃。
    if kind == "potplayer" && multi && !is_live {
        let pot_gen = player::potplayer_generation();
        if let Some(cur) = entries.get(start_index) {
            potplayer_track::update_initial_episode_meta(
                pot_gen,
                &cur.guid,
                &history::episode_label(cur.season, cur.episode),
                cur.duration_secs,
            );
        }
        let urls: Vec<String> = player::panel_append_order(entries.len(), start_index)
            .into_iter()
            .filter_map(|i| entries.get(i))
            .map(|e| {
                let upstream = proxy::play_url(&cfg, &e.guid);
                let id = player::relay_register(player::RelayTarget {
                    url: upstream.clone(),
                    headers: player::HttpHeaders::default(),
                });
                potplayer_track::register_episode(
                    pot_gen,
                    potplayer_track::PotEpisode {
                        relay_id: id.clone(),
                        upstream_url: upstream,
                        item_guid: e.guid.clone(),
                        display_stem: player::sanitize_display_name(&e.title),
                        episode_label: history::episode_label(e.season, e.episode),
                        duration_secs: e.duration_secs,
                    },
                );
                player::relay_url_named_ext(&id, &e.title, "mp4")
            })
            .collect();
        if !urls.is_empty() {
            crate::libmpv::trace(&format!(
                "[playlist] PotPlayer 面板追加安排：{} 集（点击集={}）",
                urls.len(),
                start_index
            ));
            player::schedule_potplayer_panel_append(
                _player_path.clone(),
                urls,
                pot_gen,
            );
        }
    }

    // [theintrodb] 真实接入：把「guid → TMDB/季/集」下发给 mpv 内的 smart_skip 脚本。
    //
    // 触发链：这里 `script-message skip-metadata` → `scripts/smart_skip/main.lua`
    // 的 `register_script_message('skip-metadata')` → 写入 `skip_meta_map` →
    // `file-loaded` 时 `load_server_config` 在飞牛无跳过数据的情况下调用
    // `try_theintrodb_fallback` → `api.get_theintrodb` 请求 v4 `/media?tmdb_id=...`。
    //
    // 整季播放列表一次下发全部集：mpv 自动切集时 `path` 变成下一条代理 URL，
    // Lua 按 guid 查表自然取到新一集的季集号，不会沿用上一集。
    // 失败安全：消息只是「尽力而为」，mpv 未就绪/已退出都只影响兜底，不影响播放。
    if kind == "mpv" && !is_live {
        let payload = build_skip_metadata(
            &res.tmdb_id,
            &res.play_guid,
            res.season,
            res.episode,
            &entries,
        );
        push_skip_metadata(&state, payload).await;

        // 后台异步补齐 AniSkip 所需的 MAL ID（以及无 TMDB 条目时顺带尝试桥接 TMDB ID），
        // 不阻塞起播；命中后再次推送 skip-metadata，唤醒 smart_skip 的 AniSkip/TheIntroDB 兜底。
        let app_skip = app.clone();
        let tmdb_orig = res.tmdb_id.clone();
        let bgm_orig = res.bgm_id.clone();
        let play_guid = res.play_guid.clone();
        let season_no = res.season;
        let ep_no = res.episode;
        let is_movie = res.kind == "Movie";
        let play_title = if !res.tv_title.is_empty() {
            res.tv_title.clone()
        } else {
            res.media_title.clone()
        };
        let entries_bg = entries.clone();
        tokio::spawn(async move {
            // 若已知 bgm_id，先取 BGM 日文原名提高 AniList/Fribb 桥接命中率
            let mut orig_title = String::new();
            if let Ok(bid) = bgm_orig.trim().parse::<i64>() {
                if bid > 0 {
                    if let Ok(sub) = crate::bgm::bgm_subject(bid).await {
                        orig_title = sub
                            .get("name")
                            .and_then(|x| x.as_str())
                            .unwrap_or("")
                            .trim()
                            .to_string();
                    }
                }
            }
            let (mal_id, resolved_tmdb) = crate::anime_ids::resolve_skip_ids_for_play(
                &tmdb_orig,
                season_no,
                is_movie,
                &play_title,
                &orig_title,
            )
            .await;
            if mal_id > 0 || (tmdb_orig.trim().is_empty() && !resolved_tmdb.is_empty()) {
                let next_payload = build_skip_metadata_with_mal(
                    &resolved_tmdb,
                    mal_id,
                    &play_guid,
                    season_no,
                    ep_no,
                    &entries_bg,
                );
                if next_payload.is_object() {
                    let st = app_skip.state::<AppState>();
                    let session = st.mpv.lock().await.clone();
                    if let Some(m) = session {
                        m.command_no_reply(json!([
                            "script-message",
                            "skip-metadata",
                            next_payload.to_string()
                        ]))
                        .await;
                    }
                }
            }
        });
    }

    // ③ [lc-1557] probe 只在后台跑，**不挡起播**。
    //
    // probe 会对代理直链发一次真实 GET —— NAS/网络慢时要等 20s（reqwest 超时上限），
    // 期间用户对着 idle 品牌页干等。现在 loadfile 的入口是**本地 m3u8 文件**（秒开），
    // mpv 打开内层直链失败时本就会走 end-file error → 我们已有的错误展示链路，
    // probe 的"提前报错"价值不再值得它挡路。
    //
    // 两条路谁先到都行：probe 若先于 mpv 发现代理 500，照样把代理给的明确文案 emit 给前端。
    // [live] 直播不预检：源是持续流/302 网关，GET 预检没有意义，还可能误报错误。
    if !is_live {
        let probe_url = direct_url.clone();
        let app2 = app.clone();
        tokio::spawn(async move {
            if let Err(e) = proxy::probe(&probe_url).await {
                libmpv::trace(&format!("[probe] 直链预检失败: {e}"));
                let _ = app2.emit(
                    "mpv-load",
                    json!({ "phase": "error", "error": format!("直链预检失败：{e}") }),
                );
            }
        });
    }
    stage("probe-spawned");

    // 在线源站点头的清理由 player::launch 的复用分支负责（fire-and-forget），这里不再直接操作会话。
    Ok(())
}

// [lc-100] 自绘浮层控制条（bar.html / playerbar 窗口）已**整体删除**。
// 它从 lc-090 起就默认关闭且架构上无法被唤起（视频区内鼠标归 mpv），属于纯死代码：
// 一个额外窗口 + 一个额外页面 + 一条懒创建路径，还曾经自己冒出来（lc-090 的 bug）。
// 底栏统一由 mpv 原生 uosc 提供；需要的话从 git 历史里取回（lc-099 之前的版本）。

/// [lc-2305] 切换清晰度（照抄 FlyNarwhal 的 switchURL 流程）。
///
/// 由前端收到 `anibox-quality-switch` 事件后调用 —— 必须走普通命令线程，
/// 不能在上面的 mpv IPC 读线程里做（要发多条 IPC 命令等回包，自己等自己会死锁）。
///
/// `height = 0` 或等于最高档 → 回原始文件直读（不触发转码）；
/// 其它档 → 建 HLS 转码会话，拿到 play_link 后 loadfile。
#[tauri::command]
async fn apply_quality_switch(
    app: AppHandle,
    state: State<'_, AppState>,
    height: i64,
) -> Result<(), String> {
    let cfg = state.config.read().await.clone();
    // [lc-2307] 诊断：确认命令真的被调用、以及 meta 查得怎样
    libmpv::trace(&format!("[quality] apply_quality_switch 被调用 height={height}"));
    // 当前正在播的条目 guid（切换后要重新打开同一条）
    let item_guid = match fnos_progress::current_meta() {
        Some(m) => {
            libmpv::trace(&format!(
                "[quality] current_meta 命中 item_guid={} media_guid={} video_guid={}",
                m.item_guid, m.media_guid, m.video_guid));
            m.item_guid
        }
        None => {
            libmpv::trace("[quality] current_meta 返回 None → 无法切换");
            return Err("当前没有可切换的播放会话".into());
        }
    };

    // 记住当前位置：切档要重新 loadfile，不能把进度丢掉。
    // 直接从 mpv 读（tracker 里的 pos 是异步回传的，可能滞后几百毫秒）。
    let (pos, dur) = {
        let sess = {
            let slot = state.mpv.lock().await;
            slot.as_ref().cloned()
        };
        match sess {
            Some(s) => {
                // [lc-2319] `command()` 回的是**整个响应对象**
                // `{"data":<值>,"error":"success","request_id":N}`，直接 `as_f64()`
                // 永远拿到 None → pos/dur 恒为 0 → 切档重新 loadfile 时
                // `resume=0 dur=0`（实测日志正是这个），用户看到「切完画质从头播」。
                // 必须取 `.data`（lc-2314 修 media-title 时踩过同一个坑）。
                let get_num = |v: Value| -> f64 {
                    v.get("data").and_then(|d| d.as_f64()).unwrap_or(0.0)
                };
                let pos = s
                    .command(json!(["get_property", "time-pos"]))
                    .await
                    .map(get_num)
                    .unwrap_or(0.0);
                let dur = s
                    .command(json!(["get_property", "duration"]))
                    .await
                    .map(get_num)
                    .unwrap_or(0.0);
                crate::libmpv::trace(&format!(
                    "[quality] 记住当前位置 pos={pos:.1}s dur={dur:.1}s（切档后 resume）"
                ));
                (pos, dur)
            }
            None => (0.0, 0.0),
        }
    };

    let (url, need_reload) =
        player::switch_quality(&app, &state, &cfg, &item_guid, height, pos).await?;

    if need_reload {
        // [lc-2313] 切档要**沿用当前标题**：传空串会把 force-media-title 设成
        // ""，mpv 随即退回用 URL 当标题 → 标题变成一长串
        // 「192.168.1.10:17777&cookie=Trim-MC-token=...」（实测就是这个乱码）。
        let cur_title = {
            let slot = state.mpv.lock().await;
            match slot.as_ref() {
                Some(sess) => sess
                    .command(json!(["get_property", "media-title"]))
                    .await
                    .ok()
                    // [lc-2314] command() 回的是整个响应对象
                    // {"data":"标题","error":"success","request_id":N}，
                    // 直接 as_str() 永远是 None → 标题被写成空串 → mpv 用 URL 当标题。
                    // 必须取 .data。
                    .and_then(|v| {
                        v.get("data")
                            .and_then(|d| d.as_str())
                            .map(str::to_string)
                    })
                    .unwrap_or_default(),
                None => String::new(),
            }
        };
        // 换流（直链 ↔ 转码）：必须重新 loadfile，resume 用当前位置。
        player::launch(
            &app,
            &state,
            &cfg,
            &url,
            &cur_title,
            pos,
            dur,
            None,
            &[],
            None,
            false,
        )
        .await?;
    } else {
        // [lc-2307] 原地换档（media.resetQuality）：同一个 m3u8，服务端已换参数。
        // 飞鲸也是只更新状态、不重开流 —— reload 反而会打断播放并丢缓冲。
        libmpv::trace("[quality] 原地换档完成（不重开流）");
    }

    // 切完把当前档位写回（底栏图标/tooltip 跟着变）
    let sess = {
        let slot = state.mpv.lock().await;
        slot.as_ref().cloned()
    };
    if let Some(sess) = sess {
        let _ = sess
            .command_no_reply(json!(["set", "user-data/anibox/quality", height.to_string()]))
            .await;
    }
    // [lc-2310] 日志必须反映**实际走的路径**，不能按 height 瞎猜 ——
    // 上一版这里写 height<=0 判"原画直读"，导致用户点 540 也打印
    // 「已切到 540p（HLS 转码）」，而真正执行的是原画分支，排查时被这条
    // 假日志带偏了一整轮。
    libmpv::trace(&format!(
        "[quality] 切换流程结束 height={height} reload={need_reload}（{}）",
        if need_reload { "已重新起播" } else { "原地生效" }
    ));
    Ok(())
}

/// 播放器底栏「切换版本」命令（由前端收到 `anibox-version-switch` 事件后调用）：
/// 按选中的 `media_guid` 重新调用飞牛 `play/info` 绑定新版本流，保留当前播放进度原位续播，
/// 并同步刷新清晰度档位与底栏选中态。
#[tauri::command]
async fn apply_version_switch(
    app: AppHandle,
    state: State<'_, AppState>,
    media_guid: String,
) -> Result<(), String> {
    let target_mg = media_guid.trim().to_string();
    if target_mg.is_empty() {
        return Err("缺少目标版本 media_guid".into());
    }
    let mut cfg = state.config.read().await.clone();
    let meta = fnos_progress::current_meta().ok_or_else(|| "当前没有可切换版本的播放会话".to_string())?;
    let item_guid = meta.item_guid.clone();
    if meta.media_guid == target_mg {
        libmpv::trace(&format!("[version] 目标版本与当前一致，跳过重复切换 media_guid={target_mg}"));
        return Ok(());
    }
    libmpv::trace(&format!(
        "[version] apply_version_switch item_guid={item_guid} {} -> {target_mg}",
        meta.media_guid
    ));

    // 读取当前播放进度与标题，切版本后无缝续播
    let (pos, dur, cur_title) = {
        let sess = {
            let slot = state.mpv.lock().await;
            slot.as_ref().cloned()
        };
        match sess {
            Some(s) => {
                let get_num = |v: Value| -> f64 {
                    v.get("data").and_then(|d| d.as_f64()).unwrap_or(0.0)
                };
                let pos = s
                    .command(json!(["get_property", "time-pos"]))
                    .await
                    .map(get_num)
                    .unwrap_or(0.0);
                let dur = s
                    .command(json!(["get_property", "duration"]))
                    .await
                    .map(get_num)
                    .unwrap_or(0.0);
                let title = s
                    .command(json!(["get_property", "media-title"]))
                    .await
                    .ok()
                    .and_then(|v| v.get("data").and_then(|d| d.as_str()).map(str::to_string))
                    .unwrap_or_default();
                let _ = s
                    .command_no_reply(json!(["show-text", "正在切换版本…", "2500"]))
                    .await;
                (pos, dur, title)
            }
            None => (0.0, 0.0, String::new()),
        }
    };

    // 绑定新版本 media_guid 到飞牛服务端 play/info
    let res = resolve_play_guid(&app, &state, &mut cfg, &item_guid, Some(&target_mg)).await?;
    fnos_progress::remember(fnos_progress::PlayMeta {
        item_guid: res.play_guid.clone(),
        media_guid: res.media_guid.clone(),
        video_guid: res.video_guid.clone(),
        audio_guid: res.audio_guid.clone(),
        subtitle_guid: res.subtitle_guid.clone(),
    });

    proxy::ensure(&cfg.proxy_path, &state.proxy_child).await?;
    let base_url = proxy::play_url(&cfg, &res.play_guid);
    let url = format!("{base_url}&ver={}", urlencoding::encode(&target_mg));
    let title = if !cur_title.is_empty() {
        cur_title
    } else {
        res.media_title.clone()
    };

    player::launch(
        &app,
        &state,
        &cfg,
        &url,
        &title,
        pos,
        dur,
        None,
        &[],
        None,
        false,
    )
    .await?;

    let sess = {
        let slot = state.mpv.lock().await;
        slot.as_ref().cloned()
    };
    if let Some(sess) = sess {
        let _ = sess
            .command_no_reply(json!(["set", "user-data/anibox/version", target_mg.clone()]))
            .await;
        let _ = sess
            .command_no_reply(json!(["set", "user-data/anibox/quality", "0"]))
            .await;
        let _ = sess
            .command_no_reply(json!(["show-text", "已切换版本", "2500"]))
            .await;
    }
    // 切换版本后刷新清晰度档位与版本选中状态
    player::spawn_push_qualities(&app, &cfg, &res.play_guid);
    player::spawn_push_versions(&app, &cfg, &res.play_guid, &res.media_guid);
    libmpv::trace(&format!(
        "[version] 切换完成 item_guid={} media_guid={} resume={pos:.1}s",
        res.play_guid, res.media_guid
    ));
    Ok(())
}

#[tauri::command]
async fn player_stop(app: AppHandle, state: State<'_, AppState>) -> Result<(), String> {
    // [lc-2123] 停止播放即清空短剧连播队列：否则用户关掉短剧后去看飞牛/云盘，
    // mpv 的 time-pos 观察回调仍会拿旧短剧的（剧, 集）把**别人的进度写进短剧历史**
    // （current_playing 会一直返回最后那部短剧）。必须在 stop 后立刻清。
    #[cfg(not(feature = "store"))]
    duanju::clear_auto_next();
    nas_duanju::clear_queue();
    // mpv：回 idle（实例保留）；PotPlayer：无 IPC，直接结束进程并补 ended 事件。
    player::stop_all(&app, &state, true).await;
    Ok(())
}

/// 软件内一体模式起播过渡幕点击右上角 ✕ 取消起播：中止交接、彻底关闭 mpv 进程并撤幕。
#[tauri::command]
async fn mpv_integrated_cancel(app: AppHandle, state: State<'_, AppState>) -> Result<(), String> {
    mpv_integrated::abort_enter(&app, None, "user-cancel");
    if let Some(m) = state.mpv.lock().await.take() {
        tauri::async_runtime::spawn(async move {
            m.shutdown().await;
        });
    }
    Ok(())
}

#[tauri::command]
async fn mpv_toggle_pause(state: State<'_, AppState>) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.command(json!(["cycle", "pause"])).await?;
    }
    Ok(())
}

/// [lc-093] App 形态（内嵌小窗 / 全页全屏）→ mpv 的 `fullscreen` 属性镜像。
/// uosc 用它当底栏双形态判据（小窗只留 播放暂停+上下一集 | 时间 | 全屏；全屏保持原样）。
#[tauri::command]
async fn mpv_set_ui_fullscreen(state: State<'_, AppState>, on: bool) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.set_ui_fullscreen(on).await?;
    }
    Ok(())
}

#[tauri::command]
async fn mpv_seek(state: State<'_, AppState>, seconds: f64, absolute: bool) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        let mode = if absolute { "absolute" } else { "relative" };
        m.command(json!(["seek", seconds, mode])).await?;
    }
    Ok(())
}

/// [lc-085] 输入转发：视频是原生子窗（浮在 WebView 之上）且 libmpv 内嵌模式下 mpv 不自行
/// 接收鼠标/键盘（它建的嵌入子窗是 disabled 的）——鼠标事件由页面代收后经此命令转成 mpv 的
/// `mouse` / `keypress` 命令。uosc 底栏出现、左键暂停、右键菜单、滚轮音量、双击全屏全靠这条通道。
/// 坐标语义：相对视频窗客户区的**设备像素**（前端已按 dpr 换算）。
/// 按钮编码同 mpv：0=左 1=中 2=右；负数=释放（-1 左 / -2 中 / -3 右）；滚轮 3=上 4=下。
#[tauri::command]
async fn mpv_input(
    state: State<'_, AppState>,
    kind: String,
    x: f64,
    y: f64,
    button: Option<i64>,
    key: Option<String>,
) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        let cmd = match kind.as_str() {
            "move" => json!(["mouse", x as i64, y as i64]),
            "button" | "wheel" => json!(["mouse", x as i64, y as i64, button.unwrap_or(0)]),
            "key" => json!(["keypress", key.unwrap_or_default()]),
            _ => return Ok(()),
        };
        if kind != "move" {
            libmpv::trace(&format!("input {} -> {:?}", kind, cmd)); // 低频事件留痕（move 太频繁不记）
        }
        // 鼠标位置偶发越界等返回非 success，属正常，不向页面冒错
        let _ = m.command(cmd).await;
    }
    Ok(())
}

#[tauri::command]
async fn mpv_set_volume(state: State<'_, AppState>, volume: f64) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.command(json!(["set_property", "volume", volume])).await?;
    }
    Ok(())
}

#[tauri::command]
async fn mpv_set_rate(state: State<'_, AppState>, rate: f64) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.command(json!(["set_property", "speed", rate])).await?;
    }
    Ok(())
}

/// [playlist] 下一集 / 上一集：直接操作 mpv 播放列表（uosc 底栏的「上一集/下一集」按钮
/// 走的就是 input.conf 里的 `playlist-prev`/`playlist-next`；这两个命令供手柄/页面调用）。
/// 单集场景下 mpv 的 playlist-next/prev 会返回 success 但不动作，属预期。
#[tauri::command]
async fn mpv_next_episode(state: State<'_, AppState>) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.command(json!(["playlist-next"])).await?;
    }
    Ok(())
}

#[tauri::command]
async fn mpv_prev_episode(state: State<'_, AppState>) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.command(json!(["playlist-prev"])).await?;
    }
    Ok(())
}

/// [playlist] 当前播放列表位置：`{ pos, count }`（pos 从 0 开始，-1 = 空闲）。
/// 前端/手柄可用于显示「第 N/M 集」或做边界判断。
#[tauri::command]
async fn mpv_playlist_info(state: State<'_, AppState>) -> Result<Value, String> {
    let slot = state.mpv.lock().await;
    let Some(m) = slot.as_ref() else {
        return Ok(json!({ "pos": -1, "count": 0 }));
    };
    let pos = m
        .command(json!(["get_property", "playlist-pos"]))
        .await
        .ok()
        .and_then(|v| v.get("data").and_then(|d| d.as_i64()))
        .unwrap_or(-1);
    let count = m
        .command(json!(["get_property", "playlist-count"]))
        .await
        .ok()
        .and_then(|v| v.get("data").and_then(|d| d.as_i64()))
        .unwrap_or(0);
    Ok(json!({ "pos": pos, "count": count }))
}

// ───────────────────────── 缓存（图片/数据落盘） ─────────────────────────

/// 缓存统计：占用字节 / 条目数 / 上限(MB) / 目录。设置面板「缓存」一栏的三个要素之二。
#[tauri::command]
async fn cache_stats() -> Result<Value, String> {
    let (bytes, files) = disk_cache::stats();
    Ok(json!({
        "bytes": bytes,
        "files": files,
        "limitMb": disk_cache::limit_mb(),
        "dir": disk_cache::root_display(),
    }))
}

/// 改上限（MB；0 = 不限）：写回 config.json + 立即按新上限淘汰一次（磁盘与内存同步）。
#[tauri::command]
async fn cache_set_limit(
    app: AppHandle,
    state: State<'_, AppState>,
    limit_mb: u64,
) -> Result<Value, String> {
    let mut cfg = state.config.read().await.clone();
    cfg.cache_limit_mb = limit_mb;
    config::save(&app, &cfg).await?;
    *state.config.write().await = cfg;
    disk_cache::set_limit_mb(limit_mb);
    let (bytes, files) = disk_cache::stats();
    Ok(json!({ "bytes": bytes, "files": files, "limitMb": disk_cache::limit_mb(), "dir": disk_cache::root_display() }))
}

/// 清理缓存：**内存层与磁盘层一起清**（清了盘内存还留着旧图 = 占用对不上、还看得到旧图）。
#[tauri::command]
async fn cache_clear() -> Result<Value, String> {
    disk_cache::clear()?;
    let (bytes, files) = disk_cache::stats();
    Ok(json!({ "bytes": bytes, "files": files, "limitMb": disk_cache::limit_mb(), "dir": disk_cache::root_display() }))
}

// ───────────────────────── [lc-1434] 设置面板（通用/外观/诊断） ─────────────────────────
// 背景：原 Electron 项目（Fntv-Plus）设置面板里有一批通用项，本软件缺。
// 这里只搬**对新客户端有意义**的：退出行为、启动页、性能模式、轮播 Logo；
// 那些给"注入进飞牛网页"用的设置（详情页美化/隐藏原生按钮/界面语言/轮播样式四选一）
// 在新架构（自有 React UI）下没有作用对象，不搬。
//
// 与 `get_config`/`save_config` 的分工：那对命令是**全量 Config**（登录页在用，含密码/token）；
// 这一对是**设置面板专用的白名单子集**——面板只该碰这几个键，不给它整份配置的读写面。

/// 设置面板读：只回面板关心的字段（**不含密码/token** —— 面板不需要，也不该拿到）。
#[tauri::command]
async fn get_settings(app: AppHandle, state: State<'_, AppState>) -> Result<Value, String> {
    #[allow(unused_mut)]
    let mut cfg = state.config.read().await.clone();
    if let Some(show) = config::read_smart_skip_show_button(&app) {
        cfg.mpv_show_skip_button = show;
    }
    #[cfg(feature = "store")]
    {
        cfg.webrs_panel_enabled = false;
        cfg.iptv_sources.clear();
        cfg.iptv_source_uas.clear();
    }
    #[cfg(not(feature = "store"))]
    let iptv_defaults = iptv::default_sources();
    #[cfg(feature = "store")]
    let iptv_defaults: Vec<String> = Vec::new();
    let hw = mpv_profile::detect_hardware();
    let effective_render_tier =
        mpv_profile::resolve_tier(&cfg.mpv_render_profile, &hw, cfg.perf_mode);
    let mpv_hw = json!({
        "primaryGpu": hw.primary_gpu,
        "memoryMb": hw.memory_mb,
        "cpuCores": hw.cpu_cores,
        "recommendedTier": hw.recommended_tier.as_str(),
        "effectiveTier": effective_render_tier.as_str(),
    });
    let mut out = json!({
        "exitMode": cfg.exit_mode,
        "perfMode": cfg.perf_mode,
        "carouselLogo": cfg.carousel_logo,
        "hdStills4k": cfg.hd_stills_4k,
        // [lc-2423] 首页轮播样式：misty（默认）/ spotlight（放映厅）
        //   ⚠ 之前 set_settings 的返回体有它、get_settings 漏了 → 启动时读不到，
        //   界面回落成 localStorage/默认的 misty（用户报「打开又变回原海报样式」）。
        "carouselStyle": cfg.carousel_style,
        "movieDetailStyle": cfg.movie_detail_style,
        // [lc-2396] 详情页版式：original（原有，默认）/ polaris（复刻 Polaris 全屏详情页，剧集电影共用）
        "detailStyle": cfg.detail_style,
        "launchPage": cfg.launch_page,
        "autoLogin": cfg.auto_login,
        // [player] 播放器选择（默认自带 mpv；potplayer 路径空 = 自动探测）
        "playerKind": cfg.player_kind,
        "potplayerPath": cfg.potplayer_path,
        // [lc-1798] 本机 mpv 显式路径（仅 mpv-local 模式回显；其它模式启动时被重置随包）
        "mpvPath": if cfg.player_kind.trim().eq_ignore_ascii_case("mpv-local") { cfg.mpv_path.clone() } else { String::new() },
        // [lc-1561] 自建弹幕接口（地址非敏感，明文回填；多地址逐行）
        "danmuApiEnabled": cfg.danmu_api_enabled,
        "danmuApiBases": cfg.danmu_api_bases,
        "danmuApiBase": cfg.danmu_api_base,
        // [lc-1788] 弹弹play 自定义凭证（回填仅判有无，值不回显到明文日志之外的面板外）
        "danmuDdAppIdSet": !cfg.danmu_dd_app_id.trim().is_empty(),
        "danmuDdSecretSet": !cfg.danmu_dd_app_secret.trim().is_empty(),
        // [lc-2166] danmuDdFallbackBelow（兜底阈值）已随「三源全拉」退役删除
        // [lc-1789] 字幕源自定义密钥（仅回显 Set 状态，值不回填）
        "subAssrtTokenSet": !cfg.sub_assrt_token.trim().is_empty(),
        "subOsubKeySet": !cfg.sub_osub_key.trim().is_empty(),
        "acgUserSet": !cfg.acg_user.trim().is_empty(),
        "subhdEmailSet": !cfg.subhd_email.trim().is_empty(),
        // [lc-1753] 在线资源搜索（默认关闭；开启前用户已知悉「不存储不分发资源」声明）
        "webrsPanelEnabled": cfg.webrs_panel_enabled,
        // 弹幕引擎（camelCase 映射 `danmu_engine`）
        "danmuEngine": cfg.danmu_engine,
        // [gamepad] 全局手柄（camelCase；范围 clamp 在 set_settings）
        "gamepadEnabled": cfg.gamepad_enabled,
        "gamepadDeadzone": cfg.gamepad_deadzone,
        "gamepadDirectionThreshold": cfg.gamepad_direction_threshold,
        "gamepadRepeatDelay": cfg.gamepad_repeat_delay,
        "gamepadRepeatInterval": cfg.gamepad_repeat_interval,
        // [ui-opacity] 界面透明度（百分比；clamp 在 set_settings）
        "uiOpacity": cfg.ui_opacity,
        // [lc-1907] mpv 窗口 owner 收编开关（默认 false；true 仅供实验）
        "mpvWindowOwner": cfg.mpv_window_owner,
        // [lc-1909] 播放打开方式：app=软件内播放（默认）/ window=独立 mpv 窗口
        "playerOpenMode": cfg.player_open_mode,
        "playerSkin": cfg.player_skin,
        // [lc-2075] 玻璃模糊开关（发蓝机器的自救：关掉后不挂载玻璃 shader）
        "playerGlassBlur": cfg.player_glass_blur,
        // 是否在 mpv 播放器左下角显示跳过片头片尾悬浮按钮（与 smart_skip.conf 双向同步）
        "mpvShowSkipButton": cfg.mpv_show_skip_button,
        // [lc-2057] 播放时自动隐藏主窗（播放器关闭后再显示）
        "hideMainOnPlay": cfg.hide_main_on_play,
        // 软件内一体播放开关（仅自带 mpv 非短剧生效，默认 true）
        "playerIntegrated": cfg.player_integrated,
        // [lc-2090] 更新提醒关闭（true = 完全停止检测更新；关闭动作前端有二次确认）
        "updateRemindOff": cfg.update_remind_off,
        // [lc-2190] 发现页 IPTV 直播源（空 = 内置公共聚合源；iptvDefaultSources 仅供占位提示）
        "iptvSources": cfg.iptv_sources,
        "iptvDefaultSources": iptv_defaults,
        "iptvSourceUas": cfg.iptv_source_uas,
    });
    if let Some(obj) = out.as_object_mut() {
        obj.insert(
            "mpvRenderProfile".into(),
            json!(mpv_profile::normalize_profile(&cfg.mpv_render_profile)),
        );
        obj.insert("mpvHardware".into(), mpv_hw);
        obj.insert("danmuMultiAggregate".into(), json!(cfg.danmu_multi_aggregate));
        obj.insert("danmuMultiPlatforms".into(), json!(cfg.danmu_multi_platforms));
        obj.insert("danmuMultiMaxCount".into(), json!(cfg.danmu_multi_max_count));
        obj.insert("danmuTencentEnabled".into(), json!(cfg.danmu_tencent_enabled));
        obj.insert("danmuIqiyiEnabled".into(), json!(cfg.danmu_iqiyi_enabled));
        obj.insert("danmuYoukuEnabled".into(), json!(cfg.danmu_youku_enabled));
    }
    Ok(out)
}

/// 设置面板写：接受上述键的**任意子集**（前端只发改动的那个），逐个白名单校验后落盘。
/// 非法值直接 Err（不静默改成默认值——静默会让 UI 与配置悄悄不一致，排查时极难发现）。
#[tauri::command]
async fn set_settings(
    app: AppHandle,
    state: State<'_, AppState>,
    arg: Value,
) -> Result<Value, String> {
    let old_engine = crate::danmaku::resolve_engine(&*state.config.read().await).to_string();
    let mut cfg = state.config.read().await.clone();
    let old_integrated = cfg.player_integrated;
    let old_skin = cfg.player_skin.clone();
    let old_glass_blur = cfg.player_glass_blur;
    let old_render_profile = cfg.mpv_render_profile.clone();
    let old_perf_mode = cfg.perf_mode;
    let mut skip_btn_changed = false;
    if let Some(v) = arg.get("exitMode") {
        let s = v.as_str().unwrap_or("");
        if !matches!(s, "exit" | "tray" | "ask") {
            return Err(format!("exitMode 非法：{s}（只允许 exit/tray/ask）"));
        }
        cfg.exit_mode = s.to_string();
    }
    if let Some(v) = arg.get("perfMode") {
        cfg.perf_mode = v.as_bool().ok_or("perfMode 必须是布尔值")?;
    }
    if let Some(v) = arg.get("carouselLogo") {
        cfg.carousel_logo = v.as_bool().ok_or("carouselLogo 必须是布尔值")?;
    }
    if let Some(v) = arg.get("hdStills4k") {
        cfg.hd_stills_4k = v.as_bool().ok_or("hdStills4k 必须是布尔值")?;
    }
    // [lc-2247] 电影详情页版式：classic（默认，满幅头图）| editorial（双栏杂志风）。
    // 非法值直接报错，不静默回落 —— 与其它设置项的校验口径一致。
    if let Some(v) = arg.get("movieDetailStyle") {
        let s = v.as_str().unwrap_or("");
        if !matches!(s, "classic" | "editorial") {
            return Err(format!("movieDetailStyle 非法：{s}（只允许 classic/editorial）"));
        }
        cfg.movie_detail_style = s.to_string();
    }
    // [lc-2372] 首页轮播样式：misty（横滑，默认）| spotlight（Polaris 放映厅）。
    // 同口径：非法值报错，不静默回落。
    if let Some(v) = arg.get("carouselStyle") {
        let s = v.as_str().unwrap_or("");
        if !matches!(s, "misty" | "spotlight") {
            return Err(format!("carouselStyle 非法：{s}（只允许 misty/spotlight）"));
        }
        cfg.carousel_style = s.to_string();
    }
    // [lc-2396] 详情页版式：original（原有，默认）| polaris（复刻 Polaris 全屏详情页）。
    // 同口径：非法值报错，不静默回落。
    if let Some(v) = arg.get("detailStyle") {
        let s = v.as_str().unwrap_or("");
        if !matches!(s, "original" | "polaris") {
            return Err(format!("detailStyle 非法：{s}（只允许 original/polaris）"));
        }
        cfg.detail_style = s.to_string();
    }
    if let Some(v) = arg.get("launchPage") {
        let s = v.as_str().unwrap_or("");
        // "continue" 为已移除的历史取值：老 config 仍可读取（前端归一为 home），但不再接受写入
        if !matches!(s, "home" | "discover") {
            return Err(format!("launchPage 非法：{s}（只允许 home/discover）"));
        }
        cfg.launch_page = s.to_string();
    }
    if let Some(v) = arg.get("autoLogin") {
        cfg.auto_login = v.as_bool().ok_or("autoLogin 必须是布尔值")?;
    }
    // [player] 播放器选择：mpv（随包，默认）/ mpv-local（本机，兼容自负）/ potplayer。
    if let Some(v) = arg.get("playerKind") {
        let s = v.as_str().unwrap_or("");
        if !matches!(s, "mpv" | "mpv-local" | "potplayer") {
            return Err(format!("playerKind 非法：{s}（只允许 mpv/mpv-local/potplayer）"));
        }
        cfg.player_kind = s.to_string();
    }
    // [lc-1798] 本机 mpv 显式路径：仅 mpv-local 模式接受（其它模式走随包，防旧残留通道复活）
    if let Some(v) = arg.get("mpvPath") {
        let s2 = v.as_str().ok_or("mpvPath 必须是字符串")?.trim().to_string();
        if cfg.player_kind.trim().eq_ignore_ascii_case("mpv-local") {
            if s2.is_empty() {
                cfg.mpv_path.clear();
            } else {
                cfg.mpv_path = player::validate_mpv_local_path(&s2)?;
            }
        }
    }
    if let Some(v) = arg.get("potplayerPath") {
        let s = v.as_str().ok_or("potplayerPath 必须是字符串")?.trim().to_string();
        if s.is_empty() {
            cfg.potplayer_path.clear();
        } else {
            // 非空路径必须真实存在且为 .exe（立即反馈，避免保存后才在起播时报错）
            cfg.potplayer_path = player::validate_potplayer_path(&s)?;
        }
    }
    // [lc-1561] 自建弹幕接口：多地址（逐行去空/去尾斜杠/去重，上限 4 条 —— 与原项目同口径）。
    // 改完**立即**桥给 Node 客户端并同步 Lua 闸门（不这样得等下次启动才生效）。
    let mut danmu_changed = false;
    // [lc-1753] 在线资源搜索开关：纯 UI 布尔，无联动副作用。商店纯净版强制关闭。
    if let Some(v) = arg.get("webrsPanelEnabled") {
        let on = v.as_bool().ok_or("webrsPanelEnabled 必须是布尔值")?;
        cfg.webrs_panel_enabled = if store_edition::IS_STORE_EDITION { false } else { on };
    }
    if let Some(v) = arg.get("danmuApiEnabled") {
        cfg.danmu_api_enabled = v.as_bool().ok_or("danmuApiEnabled 必须是布尔值")?;
        danmu_changed = true;
    }
    if let Some(v) = arg.get("danmuMultiAggregate") {
        cfg.danmu_multi_aggregate = v.as_bool().ok_or("danmuMultiAggregate 必须是布尔值")?;
        danmu_changed = true;
    }
    if let Some(v) = arg.get("danmuMultiPlatforms") {
        let arr = v.as_array().ok_or("danmuMultiPlatforms 必须是数组")?;
        let mut list: Vec<String> = arr
            .iter()
            .filter_map(|x| x.as_str())
            .map(|s| s.trim().to_ascii_lowercase())
            .filter(|s| !s.is_empty())
            .collect();
        list.dedup();
        cfg.danmu_multi_platforms = list;
        danmu_changed = true;
    }
    if let Some(v) = arg.get("danmuMultiMaxCount") {
        let n = v.as_u64().ok_or("danmuMultiMaxCount 必须是非负整数")?;
        cfg.danmu_multi_max_count = (n as usize).min(500_000);
        danmu_changed = true;
    }
    if let Some(v) = arg.get("danmuTencentEnabled") {
        cfg.danmu_tencent_enabled = v.as_bool().ok_or("danmuTencentEnabled 必须是布尔值")?;
        danmu_changed = true;
    }
    if let Some(v) = arg.get("danmuIqiyiEnabled") {
        cfg.danmu_iqiyi_enabled = v.as_bool().ok_or("danmuIqiyiEnabled 必须是布尔值")?;
        danmu_changed = true;
    }
    if let Some(v) = arg.get("danmuYoukuEnabled") {
        cfg.danmu_youku_enabled = v.as_bool().ok_or("danmuYoukuEnabled 必须是布尔值")?;
        danmu_changed = true;
    }
    // [lc-1788] 弹弹play 自定义凭证：填写即优先于内置（lua 侧覆盖链）；只存本机 config.json
    if let Some(v) = arg.get("danmuDdAppId") {
        cfg.danmu_dd_app_id = v.as_str().ok_or("danmuDdAppId 必须是字符串")?.trim().to_string();
    }
    if let Some(v) = arg.get("danmuDdSecret") {
        cfg.danmu_dd_app_secret = v.as_str().ok_or("danmuDdSecret 必须是字符串")?.trim().to_string();
    }
    // [lc-2166] danmuDdFallbackBelow（兜底阈值）已随「三源全拉」退役删除；
    // 旧前端若仍回传该键，这里静默忽略（不报错，兼容升级过渡）。
    // [lc-1789] 字幕源自定义密钥（空串=清除恢复内置）
    if let Some(v) = arg.get("subAssrtToken") {
        cfg.sub_assrt_token = v.as_str().ok_or("subAssrtToken 必须是字符串")?.trim().to_string();
    }
    if let Some(v) = arg.get("subOsubKey") {
        cfg.sub_osub_key = v.as_str().ok_or("subOsubKey 必须是字符串")?.trim().to_string();
    }
    // [lc-1790] ACG 论坛账号（空串=清除登出）
    if let Some(v) = arg.get("acgUser") {
        cfg.acg_user = v.as_str().ok_or("acgUser 必须是字符串")?.trim().to_string();
    }
    if let Some(v) = arg.get("acgPass") {
        cfg.acg_pass = v.as_str().ok_or("acgPass 必须是字符串")?.trim().to_string();
    }
    // [lc-1791] SubHD 账号
    if let Some(v) = arg.get("subhdEmail") {
        cfg.subhd_email = v.as_str().ok_or("subhdEmail 必须是字符串")?.trim().to_string();
    }
    if let Some(v) = arg.get("subhdPass") {
        cfg.subhd_pass = v.as_str().ok_or("subhdPass 必须是字符串")?.trim().to_string();
    }
    if let Some(v) = arg.get("danmuApiBases") {
        let arr = v.as_array().ok_or("danmuApiBases 必须是数组")?;
        let mut list: Vec<String> = arr
            .iter()
            .filter_map(|x| x.as_str())
            .map(|s| s.trim().trim_end_matches('/').to_string())
            .filter(|s| !s.is_empty())
            .collect();
        list.dedup();
        list.truncate(4);
        cfg.danmu_api_base = list.first().cloned().unwrap_or_default();
        cfg.danmu_api_bases = list;
        danmu_changed = true;
    }
    // 弹幕引擎：node（默认/稳定）| rust（测试版）。非法值直接报错，避免静默回落。
    if let Some(v) = arg.get("danmuEngine") {
        let s = v.as_str().unwrap_or("");
        if !matches!(s, "node" | "rust") {
            return Err(format!("danmuEngine 非法：{s}（只允许 node/rust）"));
        }
        cfg.danmu_engine = s.to_string();
    }
    // [gamepad] 数值型设置：类型必须正确，超出范围按契约 clamp（不报错——前端滑块可能
    // 因浮点步进给出 0.5000001，这种边界值静默夹住比让 UI 报错更合理）。
    if let Some(v) = arg.get("gamepadEnabled") {
        cfg.gamepad_enabled = v.as_bool().ok_or("gamepadEnabled 必须是布尔值")?;
    }
    if let Some(v) = arg.get("gamepadDeadzone") {
        let n = v.as_f64().ok_or("gamepadDeadzone 必须是数字")? as f32;
        cfg.gamepad_deadzone = n.clamp(
            config::GAMEPAD_DEADZONE_MIN,
            config::GAMEPAD_DEADZONE_MAX,
        );
    }
    if let Some(v) = arg.get("gamepadDirectionThreshold") {
        let n = v.as_f64().ok_or("gamepadDirectionThreshold 必须是数字")? as f32;
        cfg.gamepad_direction_threshold = n.clamp(
            config::GAMEPAD_DIRECTION_THRESHOLD_MIN,
            config::GAMEPAD_DIRECTION_THRESHOLD_MAX,
        );
    }
    if let Some(v) = arg.get("gamepadRepeatDelay") {
        let n = v.as_f64().ok_or("gamepadRepeatDelay 必须是数字")?;
        cfg.gamepad_repeat_delay =
            (n.round() as i64).clamp(
                config::GAMEPAD_REPEAT_DELAY_MIN as i64,
                config::GAMEPAD_REPEAT_DELAY_MAX as i64,
            ) as u32;
    }
    if let Some(v) = arg.get("gamepadRepeatInterval") {
        let n = v.as_f64().ok_or("gamepadRepeatInterval 必须是数字")?;
        cfg.gamepad_repeat_interval =
            (n.round() as i64).clamp(
                config::GAMEPAD_REPEAT_INTERVAL_MIN as i64,
                config::GAMEPAD_REPEAT_INTERVAL_MAX as i64,
            ) as u32;
    }
    // [ui-opacity] 界面/侧边栏透明度**锁死 85**（产品要求）：无论前端传什么，一律写 85。
    // 前端已移除滑块；此处兜底，避免旧客户端把持久化值改回 60/100。
    if arg.get("uiOpacity").is_some() {
        cfg.ui_opacity = config::UI_OPACITY_LOCKED;
    }
    // [lc-1907] mpv 窗口 owner 收编开关（设置面板 UI 另一轮接入；后端白名单先留口）
    if let Some(v) = arg.get("mpvWindowOwner") {
        cfg.mpv_window_owner = v.as_bool().ok_or("mpvWindowOwner 必须是布尔值")?;
    }
    // [lc-1909] 播放打开方式：app=软件内播放（前端走 player_embed_* 内嵌路径）/ window=独立 mpv 窗口
    if let Some(v) = arg.get("playerOpenMode") {
        let s = v.as_str().unwrap_or("");
        if !matches!(s, "app" | "window") {
            return Err(format!("playerOpenMode 非法：{s}（只允许 app/window）"));
        }
        cfg.player_open_mode = s.to_string();
    }
    // 播放器皮肤已强制锁定为 clear（透明悬浮），兼容老调用方传入但不允许切回 uosc/glass
    if arg.get("playerSkin").is_some() {
        cfg.player_skin = config::PLAYER_SKIN_LOCKED.to_string();
    }
    // [lc-2075] 玻璃模糊开关：默认 true；个别显卡/驱动上玻璃 shader 呈现偏色时可关
    if let Some(v) = arg.get("playerGlassBlur") {
        cfg.player_glass_blur = v.as_bool().ok_or("playerGlassBlur 必须是布尔值")?;
    }
    // 是否在 mpv 播放器左下角显示跳过片头片尾悬浮按钮（同步写 smart_skip.conf 并热通知在播会话）
    if let Some(v) = arg.get("mpvShowSkipButton") {
        cfg.mpv_show_skip_button = v.as_bool().ok_or("mpvShowSkipButton 必须是布尔值")?;
        skip_btn_changed = true;
    }
    // [lc-2057] 播放时自动隐藏主窗（下一次播放生效；正在播放的这次不改）。
    if let Some(v) = arg.get("hideMainOnPlay") {
        cfg.hide_main_on_play = v.as_bool().ok_or("hideMainOnPlay 必须是布尔值")?;
    }
    // 软件内一体播放开关（默认 true；切开关时清理后台热驻留会话使下次立生效）
    if let Some(v) = arg.get("playerIntegrated") {
        cfg.player_integrated = v.as_bool().ok_or("playerIntegrated 必须是布尔值")?;
    }
    // mpv 渲染画质档位：auto / low / balanced / quality
    if let Some(v) = arg.get("mpvRenderProfile") {
        let s = v.as_str().unwrap_or("").trim();
        if !mpv_profile::is_valid_profile(s) {
            return Err(format!(
                "mpvRenderProfile 非法：{s}（只允许 auto/low/balanced/quality）"
            ));
        }
        cfg.mpv_render_profile = s.to_string();
    }
    // [lc-2090] 更新提醒关闭（前端关闭动作自带二次确认；后端只存布尔）。
    if let Some(v) = arg.get("updateRemindOff") {
        cfg.update_remind_off = v.as_bool().ok_or("updateRemindOff 必须是布尔值")?;
    }
    // [lc-2190] 发现页 IPTV 直播源：逐行归一化（补 http:// / 补 /interface.m3u / /txt 换 m3u）、
    // 去重、最多 4 条；空数组 = 恢复内置默认。非法地址直接报错（不静默存坏值）。
    #[cfg(not(feature = "store"))]
    if let Some(v) = arg.get("iptvSources") {
        let arr = v.as_array().ok_or("iptvSources 必须是数组")?;
        let raw: Vec<String> = arr
            .iter()
            .filter_map(|x| x.as_str().map(str::to_string))
            .collect();
        cfg.iptv_sources = iptv::normalize_sources(&raw)?;
    }
    #[cfg(not(feature = "store"))]
    if let Some(v) = arg.get("iptvSourceUas") {
        let obj = v.as_object().ok_or("iptvSourceUas 必须是对象")?;
        let mut next = std::collections::HashMap::new();
        for (raw_url, ua_val) in obj {
            let ua = ua_val.as_str().unwrap_or("").trim();
            if ua.is_empty() {
                continue;
            }
            if let Ok(norm) = iptv::normalize_source(raw_url) {
                next.insert(norm, ua.to_string());
            }
        }
        cfg.iptv_source_uas = next;
    }
    #[cfg(feature = "store")]
    {
        cfg.webrs_panel_enabled = false;
        cfg.iptv_sources.clear();
        cfg.iptv_source_uas.clear();
    }
    config::save(&app, &cfg).await?;
    *state.config.write().await = cfg.clone();
    // [lc-1561] 弹幕接口副作用：只在所有校验通过、配置成功落盘后再同步
    // （否则同一次调用若后续校验失败返回 Err，临时配置/Lua 闸门已改而配置未改，UI 回滚后不一致）
    if danmu_changed {
        danmaku_shim::write_danmu_config(&cfg)?;
        danmaku_shim::sync_lua_gate_for_app(
            &app,
            &cfg.mpv_path,
            crate::danmaku::is_self_hosted_active(&cfg),
            &crate::danmaku::effective_base(&cfg),
        );
    }
    if skip_btn_changed {
        config::write_smart_skip_show_button(&app, cfg.mpv_show_skip_button);
        let mpv_sess = state.mpv.lock().await.clone();
        if let Some(m) = mpv_sess {
            if !m.is_dead().await {
                let flag = if cfg.mpv_show_skip_button { "yes" } else { "no" };
                m.command_no_reply(json!([
                    "script-message-to",
                    "smart_skip",
                    "set-show-button",
                    flag
                ]))
                .await;
            }
        }
    }
    let _ = old_engine;
    // [gamepad] 热更新后台轮询线程的阈值/开关（无需重启）
    gamepad::update_settings(&cfg);
    // 切换一体模式 / 皮肤 / 玻璃模糊 / 渲染档位 / 性能模式时，若后台存在停车的隐藏一体会话则顺手收掉，让下次起播立刻应用新参数
    let player_visual_changed = old_integrated != cfg.player_integrated
        || old_skin != cfg.player_skin
        || old_glass_blur != cfg.player_glass_blur
        || old_render_profile != cfg.mpv_render_profile
        || old_perf_mode != cfg.perf_mode;
    if player_visual_changed && !mpv_integrated::is_active() && mpv_integrated::has_session() {
        let mut slot = state.mpv.lock().await;
        if let Some(m) = slot.as_ref() {
            if m.is_integrated() {
                mpv_integrated::reset_and_stop_hook();
                m.shutdown().await;
                *slot = None;
            }
        }
    }
    #[cfg(not(feature = "store"))]
    let iptv_defaults = iptv::default_sources();
    #[cfg(feature = "store")]
    let iptv_defaults: Vec<String> = Vec::new();
    let hw = mpv_profile::detect_hardware();
    let effective_render_tier =
        mpv_profile::resolve_tier(&cfg.mpv_render_profile, &hw, cfg.perf_mode);
    let mpv_hw = json!({
        "primaryGpu": hw.primary_gpu,
        "memoryMb": hw.memory_mb,
        "cpuCores": hw.cpu_cores,
        "recommendedTier": hw.recommended_tier.as_str(),
        "effectiveTier": effective_render_tier.as_str(),
    });
    let mut out = json!({
        "exitMode": cfg.exit_mode,
        "perfMode": cfg.perf_mode,
        "carouselLogo": cfg.carousel_logo,
        "hdStills4k": cfg.hd_stills_4k,
        "movieDetailStyle": cfg.movie_detail_style,
        // [lc-2372] 首页轮播样式：misty（横滑，默认）/ spotlight（Polaris 放映厅）
        "carouselStyle": cfg.carousel_style,
        // [lc-2396] 详情页版式：original（原有，默认）/ polaris（Polaris 全屏详情页）
        "detailStyle": cfg.detail_style,
        "launchPage": cfg.launch_page,
        "autoLogin": cfg.auto_login,
        "playerKind": cfg.player_kind,
        "potplayerPath": cfg.potplayer_path,
        "danmuApiEnabled": cfg.danmu_api_enabled,
        "danmuApiBases": cfg.danmu_api_bases,
        "danmuApiBase": cfg.danmu_api_base,
        "webrsPanelEnabled": cfg.webrs_panel_enabled,
        "danmuEngine": cfg.danmu_engine,
        "gamepadEnabled": cfg.gamepad_enabled,
        "gamepadDeadzone": cfg.gamepad_deadzone,
        "gamepadDirectionThreshold": cfg.gamepad_direction_threshold,
        "gamepadRepeatDelay": cfg.gamepad_repeat_delay,
        "gamepadRepeatInterval": cfg.gamepad_repeat_interval,
        // [ui-opacity] 界面透明度（百分比；clamp 在 set_settings）
        "uiOpacity": cfg.ui_opacity,
        // [lc-1907] mpv 窗口 owner 收编开关
        "mpvWindowOwner": cfg.mpv_window_owner,
        // [lc-1909] 播放打开方式：app=软件内播放（默认）/ window=独立 mpv 窗口
        "playerOpenMode": cfg.player_open_mode,
        "playerSkin": cfg.player_skin,
        // [lc-2075] 玻璃模糊开关
        "playerGlassBlur": cfg.player_glass_blur,
        // 是否在 mpv 播放器左下角显示跳过片头片尾悬浮按钮
        "mpvShowSkipButton": cfg.mpv_show_skip_button,
        // [lc-2057] 播放时自动隐藏主窗（播放器关闭后再显示）
        "hideMainOnPlay": cfg.hide_main_on_play,
        // 软件内一体播放开关（仅自带 mpv 非短剧生效，默认 true）
        "playerIntegrated": cfg.player_integrated,
        // [lc-2090] 更新提醒关闭
        "updateRemindOff": cfg.update_remind_off,
        // [lc-2190] 发现页 IPTV 直播源
        "iptvSources": cfg.iptv_sources,
        "iptvDefaultSources": iptv_defaults,
        "iptvSourceUas": cfg.iptv_source_uas,
    });
    if let Some(obj) = out.as_object_mut() {
        obj.insert(
            "mpvRenderProfile".into(),
            json!(mpv_profile::normalize_profile(&cfg.mpv_render_profile)),
        );
        obj.insert("mpvHardware".into(), mpv_hw);
        obj.insert("danmuMultiAggregate".into(), json!(cfg.danmu_multi_aggregate));
        obj.insert("danmuMultiPlatforms".into(), json!(cfg.danmu_multi_platforms));
        obj.insert("danmuMultiMaxCount".into(), json!(cfg.danmu_multi_max_count));
        obj.insert("danmuTencentEnabled".into(), json!(cfg.danmu_tencent_enabled));
        obj.insert("danmuIqiyiEnabled".into(), json!(cfg.danmu_iqiyi_enabled));
        obj.insert("danmuYoukuEnabled".into(), json!(cfg.danmu_youku_enabled));
    }
    Ok(out)
}

/// [player] 自动探测本机 PotPlayer：返回 `{ path }`（未找到时 path 为空串）。
// ───────────────────────── [lc-1802] 着色器设置（应用面板直配）─────────────────────────
// 与 mpv 侧 fntv_shader.lua 同一份持久化文件（%APPDATA%\\\\com.anibox.app\\\\anibox-shaders.conf）
// 和同一组预设（PRESETS 键/链与 lua 严格同构）；写入后 mpv 在播则 IPC 实时生效，
// 下次启动由 lua 启动恢复逻辑接管。默认空（不着色器）。

/// (key, 显示名, 链) —— 链字符串与 fntv_shader.lua PRESETS 逐字符一致。
fn shader_preset_table() -> Vec<(&'static str, &'static str, &'static str)> {
    vec![
        ("aq_hq_a", "动漫 A4K HQ：Mode A（线条重建+放大）", "~~/shaders/Anime4K_Clamp_Highlights.glsl;~~/shaders/Anime4K_Restore_CNN_VL.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_VL.glsl;~~/shaders/Anime4K_AutoDownscalePre_x2.glsl;~~/shaders/Anime4K_AutoDownscalePre_x4.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_M.glsl"),
        ("aq_hq_b", "动漫 A4K HQ：Mode B（柔和重建+放大）", "~~/shaders/Anime4K_Clamp_Highlights.glsl;~~/shaders/Anime4K_Restore_CNN_Soft_VL.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_VL.glsl;~~/shaders/Anime4K_AutoDownscalePre_x2.glsl;~~/shaders/Anime4K_AutoDownscalePre_x4.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_M.glsl"),
        ("aq_hq_c", "动漫 A4K HQ：Mode C（降噪放大·噪点多）", "~~/shaders/Anime4K_Clamp_Highlights.glsl;~~/shaders/Anime4K_Upscale_Denoise_CNN_x2_VL.glsl;~~/shaders/Anime4K_AutoDownscalePre_x2.glsl;~~/shaders/Anime4K_AutoDownscalePre_x4.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_M.glsl"),
        ("aq_hq_aa", "动漫 A4K HQ：Mode A+A（二次重建·极追求线条）", "~~/shaders/Anime4K_Clamp_Highlights.glsl;~~/shaders/Anime4K_Restore_CNN_VL.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_VL.glsl;~~/shaders/Anime4K_AutoDownscalePre_x2.glsl;~~/shaders/Anime4K_AutoDownscalePre_x4.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_M.glsl;~~/shaders/Anime4K_Restore_CNN_M.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_M.glsl"),
        ("aq_hq_bb", "动漫 A4K HQ：Mode B+B（二次柔和重建）", "~~/shaders/Anime4K_Clamp_Highlights.glsl;~~/shaders/Anime4K_Restore_CNN_Soft_VL.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_VL.glsl;~~/shaders/Anime4K_AutoDownscalePre_x2.glsl;~~/shaders/Anime4K_AutoDownscalePre_x4.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_M.glsl;~~/shaders/Anime4K_Restore_CNN_Soft_M.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_M.glsl"),
        ("aq_hq_ca", "动漫 A4K HQ：Mode C+A（降噪+重建）", "~~/shaders/Anime4K_Clamp_Highlights.glsl;~~/shaders/Anime4K_Upscale_Denoise_CNN_x2_VL.glsl;~~/shaders/Anime4K_AutoDownscalePre_x2.glsl;~~/shaders/Anime4K_AutoDownscalePre_x4.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_M.glsl;~~/shaders/Anime4K_Restore_CNN_M.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_M.glsl"),
        ("aq_ft_a", "动漫 A4K Fast：Mode A（轻量线条重建+放大）", "~~/shaders/Anime4K_Clamp_Highlights.glsl;~~/shaders/Anime4K_Restore_CNN_M.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_M.glsl;~~/shaders/Anime4K_AutoDownscalePre_x2.glsl;~~/shaders/Anime4K_AutoDownscalePre_x4.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_S.glsl"),
        ("aq_ft_b", "动漫 A4K Fast：Mode B（轻量柔和重建）", "~~/shaders/Anime4K_Clamp_Highlights.glsl;~~/shaders/Anime4K_Restore_CNN_Soft_M.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_M.glsl;~~/shaders/Anime4K_AutoDownscalePre_x2.glsl;~~/shaders/Anime4K_AutoDownscalePre_x4.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_S.glsl"),
        ("aq_ft_c", "动漫 A4K Fast：Mode C（降噪放大）", "~~/shaders/Anime4K_Clamp_Highlights.glsl;~~/shaders/Anime4K_Upscale_Denoise_CNN_x2_M.glsl;~~/shaders/Anime4K_AutoDownscalePre_x2.glsl;~~/shaders/Anime4K_AutoDownscalePre_x4.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_S.glsl"),
        ("aq_ft_aa", "动漫 A4K Fast：Mode A+A（二次轻量重建）", "~~/shaders/Anime4K_Clamp_Highlights.glsl;~~/shaders/Anime4K_Restore_CNN_M.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_M.glsl;~~/shaders/Anime4K_Restore_CNN_S.glsl;~~/shaders/Anime4K_AutoDownscalePre_x2.glsl;~~/shaders/Anime4K_AutoDownscalePre_x4.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_S.glsl"),
        ("aq_ft_bb", "动漫 A4K Fast：Mode B+B（二次轻量柔和重建）", "~~/shaders/Anime4K_Clamp_Highlights.glsl;~~/shaders/Anime4K_Restore_CNN_Soft_M.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_M.glsl;~~/shaders/Anime4K_AutoDownscalePre_x2.glsl;~~/shaders/Anime4K_AutoDownscalePre_x4.glsl;~~/shaders/Anime4K_Restore_CNN_Soft_S.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_S.glsl"),
        ("aq_ft_ca", "动漫 A4K Fast：Mode C+A（降噪+轻量重建）", "~~/shaders/Anime4K_Clamp_Highlights.glsl;~~/shaders/Anime4K_Upscale_Denoise_CNN_x2_M.glsl;~~/shaders/Anime4K_AutoDownscalePre_x2.glsl;~~/shaders/Anime4K_AutoDownscalePre_x4.glsl;~~/shaders/Anime4K_Restore_CNN_S.glsl;~~/shaders/Anime4K_Upscale_CNN_x2_S.glsl"),
        ("aq_dtdd", "动漫 A4K：A4K-DTDD（去噪·去模糊·细化·加深）", "~~/shaders/Anime4K_Denoise_Bilateral_Mode.glsl;~~/shaders/Anime4K_Deblur_DoG.glsl;~~/shaders/Anime4K_Thin_HQ.glsl;~~/shaders/Anime4K_Darken_HQ.glsl"),
        ("fsrcnnx_2", "真人 FSRCNNX：2x2+Krig（轻量·弱显卡）", "~~/shaders/FSRCNNX_x2_2_12_0_4_1_v1_fastv2.glsl;~~/shaders/KrigBilateral.glsl"),
        ("fsrcnnx_8", "真人 FSRCNNX：2x8+Krig（均衡·推荐）", "~~/shaders/FSRCNNX_x2_8-0-4-1.glsl;~~/shaders/KrigBilateral.glsl"),
        ("fsrcnnx_16", "真人 FSRCNNX：2x16+SSim+Krig（高质量）", "~~/shaders/FSRCNNX_x2_16-0-4-1.glsl;~~/shaders/SSimSuperRes_RT.glsl;~~/shaders/KrigBilateral.glsl"),
        ("fsrcnnx_56", "真人 FSRCNNX：2x56+SSim+Krig（极致·高配置）", "~~/shaders/FSRCNNX_x2_56_16_4_1.glsl;~~/shaders/SSimSuperRes_RT.glsl;~~/shaders/KrigBilateral.glsl"),
        ("artcnn_32_ravu4", "ArtCNN：/32+RAVU-LITE-R4", "~~/shaders/ArtCNN/ArtCNN_C4F32.glsl;~~/shaders/ravu-lite-ar-r4.hook"),
        ("artcnn_16", "ArtCNN：/16（中等）", "~~/shaders/ArtCNN/ArtCNN_C4F16.glsl"),
        ("artcnn_16ds", "ArtCNN：/16DS（降噪+锐化）", "~~/shaders/ArtCNN/ArtCNN_C4F16_DS.glsl"),
        ("artcnn_16dn", "ArtCNN：/16DN（强降噪）", "~~/shaders/ArtCNN/ArtCNN_C4F16_DN.glsl"),
        ("artcnn_32", "ArtCNN：/32（高质量）", "~~/shaders/ArtCNN/ArtCNN_C4F32.glsl"),
        ("artcnn_32ds", "ArtCNN：/32DS（降噪+锐化）", "~~/shaders/ArtCNN/ArtCNN_C4F32_DS.glsl"),
        ("artcnn_32dn", "ArtCNN：/32DN（强降噪）", "~~/shaders/ArtCNN/ArtCNN_C4F32_DN.glsl"),
        ("artcnn_48", "ArtCNN：/48（极高质量·高配置）", "~~/shaders/ArtCNN/ArtCNN_v0_C4F8.glsl"),
        ("artcnn_48ds", "ArtCNN：/48DS（极高质量+降噪）", "~~/shaders/ArtCNN/ArtCNN_v0_C4F8_DS.glsl"),
        ("artcnn_48ds_cmp", "ArtCNN：/48DS_CMP（+压缩伪影修复）", "~~/shaders/ArtCNN/ArtCNN_v0_C4F8_DS_CMP.glsl"),
        ("cunny_faster", "动漫 CuNNy：faster（极轻量）", "~~/shaders/CuNNy/CuNNy-faster-DS.glsl"),
        ("cunny_fast", "动漫 CuNNy：fast（轻量）", "~~/shaders/CuNNy/CuNNy-fast-DS.glsl"),
        ("cunny_2x12", "动漫 CuNNy：2x12（入门）", "~~/shaders/CuNNy/CuNNy-2x12-DS.glsl"),
        ("cunny_3x12", "动漫 CuNNy：3x12（低端）", "~~/shaders/CuNNy/CuNNy-3x12-DS.glsl"),
        ("cunny_4x12", "动漫 CuNNy：4x12（中低端）", "~~/shaders/CuNNy/CuNNy-4x12-DS.glsl"),
        ("cunny_4x16", "动漫 CuNNy：4x16（均衡）", "~~/shaders/CuNNy/CuNNy-4x16-DS.glsl"),
        ("cunny_4x24", "动漫 CuNNy：4x24（中高端）", "~~/shaders/CuNNy/CuNNy-4x24-DS.glsl"),
        ("cunny_4x32", "动漫 CuNNy：4x32（高端）", "~~/shaders/CuNNy/CuNNy-4x32-DS.glsl"),
        ("cunny_8x32", "动漫 CuNNy：8x32（极致·极高开销）", "~~/shaders/CuNNy/CuNNy-8x32-DS.glsl"),
        ("sw_nnedi3_x4", "单开关：LUMA NNEDI3/x4", "~~/shaders/nnedi3_nns128_win8x4.glsl"),
        ("sw_nnedi3_x6", "单开关：LUMA NNEDI3/x6", "~~/shaders/nnedi3_nns128_win8x6.glsl"),
        ("sw_fsrcnnx_16", "单开关：LUMA FSRCNNX/2x16", "~~/shaders/FSRCNNX_x2_16-0-4-1.glsl"),
        ("sw_ravu_r2", "单开关：LUMA RAVU-ZOOM-R2", "~~/shaders/ravu_zoom_r2.glsl"),
        ("sw_ravu_r3", "单开关：LUMA RAVU-ZOOM-R3", "~~/shaders/ravu-zoom-ar-r3.hook"),
        ("sw_ravu_r4", "单开关：LUMA RAVU-LITE-R4", "~~/shaders/ravu-lite-ar-r4.hook"),
        ("sw_ssim_sr", "单开关：SSimSuperRes（放大后修正）", "~~/shaders/SSimSuperRes_RT.glsl"),
        ("sw_ssim_ds", "单开关：SSimDownscaler（高→低下采样）", "~~/shaders/SSimDownscaler_RT.glsl"),
        ("sw_cfl", "单开关：CHROMA CFL（色度放大）", "~~/shaders/CfL_Prediction_RT.glsl"),
        ("sw_krig", "单开关：CHROMA Krig（色度放大）", "~~/shaders/KrigBilateral.glsl"),
        ("sw_fsr_easu", "单开关：AMD FSR_EASU（放大）", "~~/shaders/AMD_FSR_EASU_rgb_RT.glsl"),
        ("sw_fsr_rgb", "单开关：AMD FSR_RGB（放大）", "~~/shaders/AMD_FSR_rgb_RT.glsl"),
        ("sw_aq_restore", "单开关：Anime4K 重建", "~~/shaders/Anime4K_Restore_CNN_M.glsl"),
        ("sw_aq_gan", "单开关：Anime4K 放大（GAN）", "~~/shaders/Anime4K_Upscale_GAN_x2_M.glsl"),
        ("sw_sharpen", "单开关：自适应锐化", "~~/shaders/adaptive_sharpen_RT.glsl"),
        ("sw_fakehdr", "单开关：伪HDR（SDR 提亮观感）", "~~/shaders/fake_hdr.glsl"),
    ]
}

fn shader_conf_path(app: &AppHandle) -> Option<std::path::PathBuf> {
    use tauri::Manager;
    app.path().app_data_dir().ok().map(|d| d.join("anibox-shaders.conf"))
}

/// 读当前着色器配置：preset=命中的预设键（""=空/关闭），raw=conf 里的原始链，
/// custom=true 表示链不匹配任何预设（播放器菜单/外部设置的自定义链，仅展示）。
#[tauri::command]
async fn shader_settings_get(app: AppHandle) -> Result<Value, String> {
    let path = shader_conf_path(&app);
    let (raw, needs_heal) = path
        .as_ref()
        .and_then(|p| std::fs::read_to_string(p).ok())
        .map(|text| {
            let (parsed, heal) = shader_config::parse_shader_conf(&text);
            (parsed.unwrap_or_default(), heal)
        })
        .unwrap_or((String::new(), false));
    // 发现旧版 `\\n` 损坏文件或残留运行时玻璃 shader 时原地治愈，避免后续 mpv 恢复失败
    if needs_heal {
        if let Some(p) = &path {
            let _ = std::fs::write(p, shader_config::format_shader_conf(&raw));
        }
    }
    let table = shader_preset_table();
    let hit = table.iter().find(|(_, _, chain)| *chain == raw);
    Ok(json!({
        "preset": hit.map(|(k, _, _)| k.to_string()).unwrap_or_default(),
        "custom": hit.is_none() && !raw.is_empty(),
        "raw": raw,
    }))
}

/// [lc-2009] 单开关叠加 toggle：把 sw_* 预设的单文件追加到当前链，已在链中则移除。
/// 面板「滤镜速查」弹窗的单开关表用（对齐 mpv.config 新版「CHROMA 需手动叠加」用法）。
#[tauri::command]
async fn shader_switch_toggle(
    state: State<'_, AppState>,
    app: AppHandle,
    preset: String,
) -> Result<Value, String> {
    let frag = shader_preset_table()
        .into_iter()
        .find(|(k, _, _)| *k == preset)
        .map(|(_, _, c)| c.to_string())
        .ok_or_else(|| format!("未知着色器预设: {preset}"))?;
    let path = shader_conf_path(&app).ok_or("拿不到 app_data_dir")?;
    let raw = std::fs::read_to_string(&path)
        .ok()
        .and_then(|text| shader_config::parse_shader_conf(&text).0)
        .unwrap_or_default();
    let (chain, removed) = shader_config::toggle_shader_fragment(&raw, &frag);
    let body = shader_config::format_shader_conf(&chain);
    if let Some(d) = path.parent() {
        std::fs::create_dir_all(d).map_err(|e| format!("建目录失败: {e}"))?;
    }
    std::fs::write(&path, body).map_err(|e| format!("写着色器配置失败: {e}"))?;
    let mut applied = false;
    let session = state.mpv.lock().await.clone();
    if let Some(m) = session {
        applied = m
            .command(json!(["set", "glsl-shaders", chain]))
            .await
            .is_ok();
    }
    Ok(json!({ "removed": removed, "applied": applied, "preset": preset, "chain": chain }))
}

/// 设着色器预设：空串=关闭；写 conf + mpv 在播实时生效。
#[tauri::command]
async fn shader_settings_set(
    state: State<'_, AppState>,
    app: AppHandle,
    preset: String,
) -> Result<Value, String> {
    let chain = if preset.is_empty() {
        String::new()
    } else {
        shader_preset_table()
            .into_iter()
            .find(|(k, _, _)| *k == preset)
            .map(|(_, _, c)| c.to_string())
            .ok_or_else(|| format!("未知着色器预设: {preset}"))?
    };
    let body = shader_config::format_shader_conf(&chain);
    let p = shader_conf_path(&app).ok_or("拿不到 app_data_dir")?;
    if let Some(d) = p.parent() {
        std::fs::create_dir_all(d).map_err(|e| format!("建目录失败: {e}"))?;
    }
    std::fs::write(&p, body).map_err(|e| format!("写着色器配置失败: {e}"))?;
    // mpv 在播：实时应用（空闲会话失败不致命——下次启动由 lua 恢复）
    let mut applied = false;
    let session = state.mpv.lock().await.clone();
    if let Some(m) = session {
        applied = m
            .command(json!(["set", "glsl-shaders", chain]))
            .await
            .is_ok();
    }
    Ok(json!({ "applied": applied, "preset": preset, "chain": chain }))
}

// [lc-2015] set_picture_preset 已删除：设置页与播放器菜单两处「画面预设」入口均已移除，
// 着色器/超分/补帧各走自己的入口（fntv_shader preset / fntv-superres-set /
// fntv-interp-engine），无需一键编排层。

#[tauri::command]
async fn detect_mpv_local() -> Result<Value, String> {
    Ok(json!({ "path": player::detect_mpv_local_path().unwrap_or_default() }))
}

/// [lc-1798] 校验本机 mpv 路径（valid=false 不抛错，前端即时提示）。
#[tauri::command]
async fn validate_mpv_local_path(path: String) -> Result<Value, String> {
    match player::validate_mpv_local_path(&path) {
        Ok(resolved) => Ok(json!({ "valid": true, "resolved": resolved })),
        Err(_) => Ok(json!({ "valid": false, "resolved": "" })),
    }
}

#[tauri::command]
async fn detect_potplayer() -> Result<Value, String> {
    Ok(json!({ "path": player::detect_potplayer_path().unwrap_or_default() }))
}

/// [player] 校验用户选择的 PotPlayer 路径：返回 `{ valid, resolved }`。
/// 不合法时 valid=false 且 resolved 为空（不抛错，方便前端即时提示）。
#[tauri::command]
async fn validate_potplayer_path(path: String) -> Result<Value, String> {
    match player::validate_potplayer_path(&path) {
        Ok(resolved) => Ok(json!({ "valid": true, "resolved": resolved })),
        Err(_) => Ok(json!({ "valid": false, "resolved": "" })),
    }
}

/// [lc-1434] 启动页：**登录成功后、首页数据加载前**被调用（前端路由据此决定落点）。
/// 独立成一条命令而不是复用 get_settings：它要能被"最小可用"地调用，
/// 不依赖前端已把整份设置读回来（登录流程早期就用到）。
#[tauri::command]
async fn get_launch_page(state: State<'_, AppState>) -> Result<String, String> {
    Ok(state.config.read().await.launch_page.clone())
}

/// [lc-1436] 开机自启：Windows 走 HKCU\...\Run 注册表（**不引入 auto-launch crate**：
/// 一行注册表键就是它的全部实现，多一个依赖只为省 20 行不值）。
/// 值 = 当前 exe 全路径（`current_exe`）——dev 下是 target/debug 里的 exe，
/// 自启后指向开发构建属预期（用户从 dev 开的自启，就该由 dev 的 exe 承担）。
#[tauri::command]
async fn set_autostart(enabled: bool) -> Result<(), String> {
    if store_edition::IS_STORE_EDITION || store_edition::is_msix_runtime() {
        let _ = enabled;
        return Err("商店版请在 Windows「设置 → 应用 → 启动」中管理开机自启。".into());
    }
    #[cfg(target_os = "windows")]
    {
        use windows_sys::Win32::System::Registry::{
            RegCloseKey, RegCreateKeyExW, RegDeleteValueW, RegSetValueExW, HKEY, HKEY_CURRENT_USER,
            KEY_SET_VALUE, REG_SZ,
        };
        const RUN_KEY: &str = r"Software\Microsoft\Windows\CurrentVersion\Run";
        const VALUE_NAME: &str = "AniBox";
        let to_wide = |s: &str| -> Vec<u16> { s.encode_utf16().chain(std::iter::once(0)).collect() };

        let subkey = to_wide(RUN_KEY);
        let mut hkey: HKEY = std::ptr::null_mut();
        let rc = unsafe {
            RegCreateKeyExW(
                HKEY_CURRENT_USER,
                subkey.as_ptr(),
                0,
                std::ptr::null_mut(),
                0, // REG_OPTION_NON_VOLATILE
                KEY_SET_VALUE,
                std::ptr::null_mut(),
                &mut hkey,
                std::ptr::null_mut(),
            )
        };
        if rc != 0 {
            return Err(format!("打开注册表 Run 键失败（错误码 {rc}）"));
        }
        // 旧版（FntvPlus）留下的自启值指向已不存在的旧 exe，顺手清掉；rc=2 表示本来就没有
        let legacy = to_wide("FntvPlus");
        unsafe { RegDeleteValueW(hkey, legacy.as_ptr()) };
        let vname = to_wide(VALUE_NAME);
        let result = if enabled {
            let exe = std::env::current_exe()
                .map_err(|e| format!("取当前程序路径失败：{e}"))?
                .to_string_lossy()
                .to_string();
            // 带引号：路径里有空格时（Program Files）不带引号会被系统截断成错误的命令
            let quoted = format!("\"{exe}\"");
            let data = to_wide(&quoted);
            let bytes = unsafe {
                std::slice::from_raw_parts(
                    data.as_ptr() as *const u8,
                    data.len() * std::mem::size_of::<u16>(),
                )
            };
            let rc = unsafe {
                RegSetValueExW(hkey, vname.as_ptr(), 0, REG_SZ, bytes.as_ptr(), bytes.len() as u32)
            };
            if rc != 0 {
                Err(format!("写自启注册表失败（错误码 {rc}）"))
            } else {
                libmpv::trace(&format!("[lc-1436] 开机自启已开启 → {quoted}"));
                Ok(())
            }
        } else {
            // 删不存在的值会返回 ERROR_FILE_NOT_FOUND(2)：那就是"本来没开"，当成功处理
            let rc = unsafe { RegDeleteValueW(hkey, vname.as_ptr()) };
            unsafe { RegCloseKey(hkey) };
            if rc != 0 && rc != 2 {
                return Err(format!("删自启注册表失败（错误码 {rc}）"));
            }
            libmpv::trace("[lc-1436] 开机自启已关闭");
            return Ok(());
        };
        unsafe { RegCloseKey(hkey) };
        result
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = enabled;
        Ok(()) // 非 Windows 暂不实现（本软件当前只发 Windows）
    }
}

/// [lc-1436] 诊断：在文件管理器里打开日志/缓存/数据目录。
/// kind 白名单三选一 —— 不接受任意路径（那等于给前端一个"打开任意位置"的能力，没必要）。
#[tauri::command]
async fn open_path(app: AppHandle, kind: String) -> Result<(), String> {
    use tauri_plugin_opener::OpenerExt;
    let path: std::path::PathBuf = match kind.as_str() {
        "log" => {
            let p = libmpv::log_path();
            if !p.exists() {
                return Err("诊断日志尚未生成（本进程还没写过日志）".into());
            }
            p
        }
        "cache" => {
            let p = disk_cache::root_path().ok_or("缓存目录尚未初始化")?;
            if !p.exists() {
                return Err("缓存目录尚未生成".into());
            }
            p
        }
        "app" => {
            use tauri::Manager;
            app.path()
                .app_data_dir()
                .map_err(|e| format!("无法解析数据目录：{e}"))?
        }
        other => return Err(format!("未知的打开目标：{other}（只允许 log/cache/app）")),
    };
    app.opener()
        .open_path(path.to_string_lossy().to_string(), None::<&str>)
        .map_err(|e| format!("打开目录失败：{e}"))
}

/// [lc-1435] 关闭询问的**回答**：exit_mode == "ask" 时窗口拦截了关闭并 emit `close-ask`，
/// 前端弹确认框后回调这里。exit 走 app.exit(0) —— 与托盘退出同一条路，
/// 保证 RunEvent::Exit 的退场清理（杀 mpv/代理子进程）一定会跑到。
#[tauri::command]
async fn resolve_close(app: AppHandle, action: String) -> Result<(), String> {
    match action.as_str() {
        "exit" => {
            libmpv::trace("[lc-1435] 用户选择退出程序");
            app.exit(0);
            Ok(())
        }
        "hide" => {
            use tauri::Manager;
            if let Some(w) = app.get_webview_window("main") {
                let _ = w.hide();
                mpv_integrated::set_main_webview_visible(&w, false);
            }
            libmpv::trace("[lc-1435] 用户选择最小化到托盘");
            Ok(())
        }
        other => Err(format!("未知的关闭动作：{other}（只允许 exit/hide）")),
    }
}

// ───────────────────────── 入口 ─────────────────────────

/// [lc-2151] 唤出主窗口：托盘左键 / 托盘「显示主窗口」/ 重复启动的第二实例，三处共用。
///
/// 为什么单独抽出来：`show()` 单独用不够 —— 窗口可能处于**最小化**（`show` 不会还原）
/// 或被播放器隐藏（lc-2057 隐藏主窗），还可能压在别的窗口下面。三步齐全才叫"叫出来了"。
fn show_main_window(app: &tauri::AppHandle) {
    // 一体播放期托盘/单实例唤起：直接把正在播放的 mpv 窗拉回前台，不把隐藏主窗叠出来串层
    if mpv_integrated::focus_active_player() {
        return;
    }
    mpv_integrated::bring_main_to_front(app);
}

/// [lc-1435] 系统托盘：左键点击显示主窗口；右键菜单「显示主窗口 / 退出」。
/// 为什么要托盘：设置面板的「关闭按钮 → 最小化到托盘」需要一个能回来的入口，
/// 没有托盘的话隐藏窗口 = 应用"消失"（只能去任务管理器杀进程）。
/// 退出菜单项直接 app.exit(0) —— 与 resolve_close("exit") 同一条路，退场清理必然执行。
fn install_tray(app: &tauri::AppHandle) -> Result<(), Box<dyn std::error::Error>> {
    use tauri::menu::{Menu, MenuItem};
    use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};

    let show_i = MenuItem::with_id(app, "show", "显示主窗口", true, None::<&str>)?;
    let quit_i = MenuItem::with_id(app, "quit", "退出", true, None::<&str>)?;
    let menu = Menu::with_items(app, &[&show_i, &quit_i])?;

    let mut builder = TrayIconBuilder::with_id("main-tray")
        .menu(&menu)
        // 左键单击不弹菜单（Windows 习惯：左键=显示窗口，右键=菜单）
        .show_menu_on_left_click(false)
        .on_menu_event(|app, ev| match ev.id().as_ref() {
            "show" => show_main_window(app),
            "quit" => {
                libmpv::trace("[lc-1435] 托盘菜单 → 退出");
                app.exit(0);
            }
            _ => {}
        })
        .on_tray_icon_event(|tray, ev| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = ev
            {
                show_main_window(tray.app_handle());
            }
        });
    // 图标：用应用自身图标（tauri.conf.json 的 bundle icon）；取不到就不带图标建托盘
    // （Windows 上没图标的托盘项仍然可点，只是没有图案）
    if let Some(icon) = app.default_window_icon().cloned() {
        builder = builder.icon(icon);
    }
    builder.build(app)?;
    libmpv::trace("[lc-1435] 系统托盘已创建");
    Ok(())
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
// ───────────────────────── 窗口视觉：SWCA 动态模糊 + OS 级圆角 ─────────────────────────
// windowEffects 的 acrylic 在 Win11 走 DWM 系统底板（自带系统圆角/边框，lc-029 已弃用）。
// 这里改用 SWCA（SetWindowCompositionAttribute， undocumented API，无系统边框副作用），
// 再用 SetWindowRgn 把整个窗口（含模糊层）裁成圆角矩形——模糊不会从方角露出。

#[cfg(target_os = "windows")]
mod winvisual {
    /// SWCA 会重新启用 DWM 边框（且边框跟随 SetWindowRgn 圆角轮廓 → 圆角外白线），必须在其后关掉
    pub fn disable_dwm_border(hwnd: isize) {
        use windows_sys::Win32::Graphics::Dwm::DwmSetWindowAttribute;
        let color_none: u32 = 0xFFFF_FFFE; // DWMWA_COLOR_NONE
        unsafe {
            DwmSetWindowAttribute(
                hwnd as _,
                34, // DWMWA_BORDER_COLOR
                &color_none as *const u32 as *const core::ffi::c_void,
                4,
            );
        }
    }

    /// DWM 系统亚克力底板（DWMSBT_TRANSIENTWINDOW）：DWM 原生绘制、无 SWCA 的 1px 白边；
    /// 明暗由 DWMWA_USE_IMMERSIVE_DARK_MODE 跟随应用主题。
    /// 返回是否成功启用（Win10 / Win11 21H2 不支持属性 38 时返回 false）。
    pub fn set_backdrop(hwnd: isize, dark: bool) -> bool {
        use windows_sys::Win32::Graphics::Dwm::DwmSetWindowAttribute;
        let hr = unsafe {
            let dark_flag: u32 = if dark { 1 } else { 0 };
            DwmSetWindowAttribute(
                hwnd as _,
                20, // DWMWA_USE_IMMERSIVE_DARK_MODE
                &dark_flag as *const u32 as *const core::ffi::c_void,
                4,
            );
            let backdrop: u32 = 3; // DWMSBT_TRANSIENTWINDOW（亚克力）
            DwmSetWindowAttribute(
                hwnd as _,
                38, // DWMWA_SYSTEMBACKDROP_TYPE
                &backdrop as *const u32 as *const core::ffi::c_void,
                4,
            )
        };
        disable_dwm_border(hwnd);
        hr == 0
    }

    /// DWM 系统圆角（DWMWCP_ROUND）：抗锯齿完美、自动跟随窗口尺寸；
    /// 返回是否成功启用（Win10 不支持属性 33 时返回 false，前端据此回退 CSS 圆角）。
    pub fn set_system_round_corner(hwnd: isize) -> bool {
        use windows_sys::Win32::Graphics::Dwm::DwmSetWindowAttribute;
        let pref: u32 = 2; // DWMWCP_ROUND
        let hr = unsafe {
            DwmSetWindowAttribute(
                hwnd as _,
                33, // DWMWA_WINDOW_CORNER_PREFERENCE
                &pref as *const u32 as *const core::ffi::c_void,
                4,
            )
        };
        disable_dwm_border(hwnd);
        hr == 0
    }

    pub fn hwnd_isize(win: &tauri::Window) -> Option<isize> {
        win.hwnd().ok().map(|h| h.0 as isize)
    }

    pub fn hwnd_isize_wv(win: &tauri::WebviewWindow) -> Option<isize> {
        win.hwnd().ok().map(|h| h.0 as isize)
    }
}

/// dev 诊断：eval 进来的 JS 用它把观测写回诊断日志（可视验证/自动化反馈通道）
#[tauri::command]
fn dev_log(msg: String) {
    libmpv::trace(&format!("JS: {}", msg));
}

#[tauri::command]
fn get_window_visual_caps(state: State<'_, AppState>) -> serde_json::Value {
    use std::sync::atomic::Ordering;
    serde_json::json!({
        "systemRoundCorner": state.win_system_round_corner.load(Ordering::Relaxed),
        "systemBackdrop": state.win_system_backdrop.load(Ordering::Relaxed),
    })
}

#[tauri::command]
fn set_acrylic_tint(
    window: tauri::Window,
    state: State<'_, AppState>,
    light: bool,
) -> Result<(), String> {
    *state.last_light.lock().unwrap() = Some(light);
    #[cfg(target_os = "windows")]
    {
        use std::sync::atomic::Ordering;
        use winvisual::{hwnd_isize, set_backdrop};
        let no_acrylic = std::env::var("FNTV_NO_ACRYLIC").ok().as_deref() == Some("1");
        if !no_acrylic {
            if let Some(hwnd) = hwnd_isize(&window) {
                let ok = set_backdrop(hwnd, !light);
                state.win_system_backdrop.store(ok, Ordering::Relaxed);
            }
        }
    }
    #[cfg(not(target_os = "windows"))]
    let _ = (window, light);
    Ok(())
}

pub fn run() {
    // [lc-1440] 改名迁移（Fntv-Plus Tauri2 → AniBox）**必须在 Builder 之前**：
    //   identifier 变了 ⇒ app_data_dir / WebView profile 目录全换路径，
    //   而 WebView2 一创建就会锁住它的 profile（EBWebView 里的 leveldb），那时再搬就晚了。
    //   详见 migrate.rs 头部。
    let mig = migrate::run();
    // 日志系统此时还没建（libmpv::trace 走的是追加写文件，无需初始化，可以直接用）
    if let Some(d) = &mig.appdata {
        libmpv::trace(&format!("[lc-1440] 数据目录迁移 APPDATA → {d}"));
    }
    if let Some(d) = &mig.localappdata {
        libmpv::trace(&format!("[lc-1440] 数据目录迁移 LOCALAPPDATA → {d}"));
    }
    // [upgrade-3.9] 旧 Electron 版（≤3.9.0）用户数据：字段映射 + 缓存/封面/Cookie 归档
    if let Some(d) = &mig.electron {
        libmpv::trace(&format!("[upgrade-3.9] 旧 Electron 数据迁移: {d}"));
    }
    if mig.appdata.is_none() && mig.localappdata.is_none() && mig.electron.is_none() {
        libmpv::trace("[lc-1440] 无需迁移（新目录已存在，或旧目录不存在）");
    }

    // 商店纯净版（--features store）不注册成人与内置第三方资源源命令，
    // 公共命令集中放在宏里保证零重复维护（:tt 透传兼容 tauri::generate_handler! 宏解析）。
    macro_rules! anibox_invoke_handler {
        ($($extra:tt)*) => {
            tauri::generate_handler![
                store_edition::get_store_edition,
                set_acrylic_tint,
                get_window_visual_caps,
                dev_log,
                mpv_input,
                tmdb::tmdb_show_details,
                // [lc-128] 演员表**主源 = TMDB**（trim_id 精确锚点 → IMDb find → 标题搜索带相似度门槛），
                // 结果落盘缓存；飞牛/Bangumi 侧只在 TMDB 无数据时兜底（前端负责展示优先级）
                tmdb::tmdb_credits,
                // [lc-123] 发现页：TMDB 当季热门/即将播出（一条命令带 mode 参数）
                tmdb::tmdb_discover,
                tmdb::tmdb_polaris_shelf,
                // [lc-1577] 发现页左栏「媒体库」搜索框（真实 TMDB 搜索）
                tmdb::tmdb_search,
                // [lc-1582] AniList 官方 API：当日放送表（补 BGM 缺的「几点更新」→ 右栏行的「第 N 话 · HH:MM」）
                anilist::anilist_day_schedule,
                // [lc-1589] AniList：往季番表（「总表查询」弹窗：选年份+季度看该季列表）
                anilist::anilist_season,
                // 跨站动漫 ID 桥接（AniList + Fribb）与 AniSkip OP/ED 区间查询
                anime_ids::anime_bridge_lookup,
                anime_ids::aniskip_times,
                // [lc-1576] 评分分布（详情页「评分透视」兜底：BGM 无 rating.count 时改用 TMDB 的）
                tmdb::tmdb_rating_details,
                // 演员/人物页：TMDB 人物详情 + 参演作品（combined_credits 去重排序）
                tmdb::tmdb_person,
                // 详情页单集封面兜底：飞牛缺单集海报时按季拉 TMDB 剧照（镜像优先，120 天落盘）
                tmdb::tmdb_season_stills,
                // [lc-119] Bangumi（全线走自建镜像，见 bgm.rs 头部说明）
                bgm::bgm_match,
                bgm::bgm_search,
                bgm::bgm_match_override,
                bgm::bgm_match_clear,
                bgm::bgm_subject,
                bgm::bgm_episodes,
                bgm::bgm_characters,
                bgm::bgm_persons,
                // 人物（演员/制作人员）详情 + 参演作品
                bgm::bgm_person,
                bgm::bgm_person_works,
                bgm::bgm_comments,
                // [lc-2417] 详情页「图片偏好」（照 WWPlayer 的 detailArtworkStore）
                detail_artwork_cmd::read_detail_artwork,
                detail_artwork_cmd::set_detail_artwork,
                detail_artwork_cmd::read_detail_artwork_batch,
                // [lc-1412] 评论（长影评，/p1/.../reviews）：与「吐槽」分开的两个数据源
                bgm::bgm_reviews,
                // [lc-1401] 关联条目（详情页「关联条目」标签页：片头曲/原声集/游戏/画集…按关系分组）
                bgm::bgm_related,
                // [lc-123] 发现页右栏：每日新番表（镜像 /calendar 路由，见 bgm.rs）
                bgm::bgm_calendar,
                // [lc-1605] 发现页右栏「总表查询」弹窗：往季番表（镜像 /v0/subjects?year&month 路由）
                bgm::bgm_season,
                // [lc-1720] 手动获取元数据（TMDB + BGM 镜像搜索；选定后仅本地保存）
                metadata_override::metadata_search,
                metadata_override::metadata_get_override,
                metadata_override::metadata_set_override,
                metadata_override::metadata_clear_override,
                get_config,
                save_config,
                // [lc-1561] 自建弹幕接口连通测试（设置面板）
                test_danmu_api,
                // [bili-account] B 站账号 Cookie 读写/体检
                bili_account::bili_account_status,
                bili_account::bili_set_cookie,
                bili_account::bili_clear_cookie,
                // [bili-qr] B 站二维码扫码登录
                bili_qr::bili_qr_generate,
                bili_qr::bili_qr_poll,
                // [danmaku] 自建弹幕源 Rust 版：只跑三跳的调试命令
                danmaku::danmaku_fetch_selfhosted,
                // [danmaku-diagnose] 设置面板「诊断」：Node / 自建源 / 业务匹配 / shim / Cookie / 播放上下文
                danmaku::diagnose::danmaku_diagnose,
                // 详情页弹幕三源数据摘要（自建源 / B站 / 弹弹play）
                danmaku::summary::danmaku_detail_summary,
                // [lc-1434] 设置面板（通用/外观）：白名单子集读写 + 启动页查询
                get_settings,
                set_settings,
                // [gamepad] 全局手柄：当前状态 / 触发一次检测
                gamepad::gamepad_status,
                gamepad::gamepad_detect,
                // [player] 播放器选择：自动探测 / 路径校验
                detect_mpv_local,
                shader_settings_get,
                shader_settings_set,
                shader_switch_toggle,
                enhance::ai_enhance_set_tscale,
                enhance::ai_enhance_check_update,
                validate_mpv_local_path,
                detect_potplayer,
                validate_potplayer_path,
                get_launch_page,
                // [lc-1436] 诊断：打开日志/缓存/数据目录；开机自启
                open_path,
                set_autostart,
                // [lc-1599] 应用内反馈（工单制）：提交（日志尾部脱敏 + 环境块）/ 列表（本地索引+远端状态合并）/
                // 会话（原样透传）/ 回复
                feedback::feedback_submit,
                feedback::feedback_list,
                feedback::feedback_thread,
                feedback::feedback_reply,
                // [lc-1599] 设置面板「日志/诊断」迁移到反馈面板：日志信息 / 打开日志或目录 /
                // 读取脱敏日志（复制）/ 诊断信息 / 导出诊断包 / 手动日志文件上传
                feedback::feedback_log_info,
                feedback::feedback_open_log,
                feedback::feedback_read_log,
                feedback::feedback_diagnostics,
                feedback::feedback_export_diagnostics,
                // [lc-1661] 日志设置（调试开关 + 组件过滤，持久化到 config.json）
                feedback::feedback_log_settings_get,
                feedback::feedback_log_settings_set,
                // [lc-1662] 匿名使用统计开关（默认开）
                // [lc-1663] 心跳上报链路在 usage_stats 模块内（启动 20s 后首报，之后 6h 检查）
                usage_stats::usage_stats_get,
                usage_stats::usage_stats_set,
                // [lc-1435] 关闭询问的回答（exit → 走 RunEvent::Exit 退场清理）
                resolve_close,
                // [update] 应用信息 / 全量更新（自建下载器 + NSIS）/ 前端热补丁（商店版内部已禁用自更新）
                update::app_info,
                // [webview2] 设置「关于」页：WebView2 Runtime 检测（缺失时给下载入口）
                webview2::check_webview2,
                update::update_check,
                update::update_get_ready,
                update::update_source_probe,
                update::update_download,
                update::update_cancel,
                update::update_install,
                update::patch_check,
                update::patch_apply,
                update::patch_rollback,
                // 缓存面板三要素：占用 / 上限 / 清理
                cache_stats,
                cache_set_limit,
                cache_clear,
                login,
                logout,
                check_session,
                // [lc-1993] 运行期会话探针：区分「偶发抖动」与「真过期」
                probe_session,
                get_media_libs,
                get_media_sum,
                // [library-cover] 首页媒体库卡片自定义封面（保存/读取/恢复默认）
                libcover::get_library_covers,
                libcover::save_library_cover,
                libcover::reset_library_cover,
                get_favorites,
                favorites::favorites_guids,
                favorites::favorite_get,
                favorites::favorite_toggle,
                // [lc-1654] 海报卡「已看」切换（飞牛 item/watched，失败降级本地 watched.json）
                watched::watched_get_all,
                watched::set_item_watched,
                get_items_global,
                mdb_tags_get,
                get_items,
                // [lc-1725] 全局聚合搜索（顶栏胶囊：GET /v/api/v1/search/list?q=）
                search_items,
                // [lc-1701] 演员页「入库状态」批量匹配
                match_library_works,
                get_continue_watching,
                // [lc-1615] 观影记录：飞牛 play/list ∪ 本机播放历史（合并/富化见 history.rs）
                get_watch_history,
                get_my_rating,
                set_my_rating,
                // [lc-1631] 年度报告数据源 + 播放结束回填真实观看时长
                get_watch_report,
                record_watch_session,
                report_watch_progress,
                get_seasons,
                get_episodes,
                get_edit_detail,
                save_edit_detail,
                refresh_item,
                scrap_search,
                scrap_rescrap,
                scrap_unscrap,
                delete_play_record,
                get_item_files,
                delete_media_item,
                get_item_detail,
                get_carousel_items,
                // [版本] 同一剧/集的多版本（多文件）：stream/list 的 video_streams
                get_media_versions,
                play_item,
                cloud115::cloud115_qr_start,
                cloud115::cloud115_qr_poll,
                cloud115::cloud115_status,
                cloud115::cloud115_logout,
                cloud115::cloud115_list,
                cloud115::cloud115_play,
                // [lc-1810] 多云盘资源库（115 之外六家 + 统一入口）
                cloud::cloud_providers,
                cloud::cloud_sources_status,
                cloud::cloud_qr_start,
                cloud::cloud_qr_poll,
                // [lc-2616] 阿里云盘：桌面 OAuth 登录（内嵌 webview + secp256k1 设备签名）。
                // 网页扫码通道已失效，这是阿里唯一可用的登录路径。
                aliyun_oauth::aliyun_oauth_login,
                // [lc-2616] 开放平台登录：115 设备码 + 百度/123 浏览器授权码
                cloud_oauth::cloud_oauth_start_115,
                cloud_oauth::cloud_oauth_poll_115,
                cloud_oauth::cloud_oauth_login_baidu,
                cloud_oauth::cloud_oauth_login_123,
                // [lc-2621] 百度设备码模式（不需要回调地址，桌面/无浏览器场景首选）
                cloud_oauth::cloud_baidu_device_start,
                cloud_oauth::cloud_baidu_device_poll,
                cloud::cloud_logout,
                // [lc-2232] Cookie 手工登录（百度扫码在本机实测被上游回通用 310005，改走可验证路径）
                cloud::cloud_login_cookie,
                cloud::cloud_list,
                cloud::cloud_play,
                cloud_library::cloud_library_all,
                cloud_library::cloud_library_items,
                cloud_library::cloud_library_set_roots,
                cloud_library::cloud_library_add_root,
                cloud_library::cloud_library_scan,
                cloud_library::cloud_library_remove,
                cloud_library::cloud_library_scrape,
                // [lc-2572] 媒体库页的网盘虚拟库：总览 + 按剧取详情
                cloud_library::cloud_library_overview,
                cloud_library::cloud_library_title,
                // [lc-2573] 收藏即入库 + 定时重扫的状态查询/触发
                cloud_library::cloud_library_health,
                // [lc-2600] 运行时诊断：网盘库映射出来的封面到底是什么
                cloud_as_fn::cloud_as_fn_debug,
                // [lc-2614] 运行时诊断：媒体服务器（Emby/Jellyfin）映射出来的库/账号是什么
                emby_as_fn::emby_as_fn_debug,
                cloud_library::cloud_library_auto_scan_tick,
                // [lc-2580] 目录收藏即入库（收藏 = 加入媒体库 + 立刻扫描）
                cloud_library::cloud_library_favorite_folder,
                cloud_library::cloud_library_favorites,
                // [lc-2595] 勾选多个目录一次性刮削入库（替代「收藏此目录」）
                cloud_library::cloud_library_scrape_paths,
                // [lc-2588] 文件管理器式的统一浏览：网盘/WebDAV/媒体服务器同形状（带修改时间）
                cloud_source::cloud_browse,
                cloud::cloud_rename,
                cloud_proxy::cloud_ffmpeg_available,
                // [lc-1907] JavHub 番号库与自动扫描设置（商店版与官网版一致保留）
                jav_library::jav_library_all,
                jav_settings::jav_settings_get,
                jav_settings::jav_settings_set,
                jav_settings::jav_auto_scan_run,
                jav_library::jav_entry_rate,
                jav_library::jav_entry_scrape,
                jav_library::jav_fnos_libs,
                jav_library::jav_fnos_set_lib,
                jav_library::jav_fnos_scan,
                jav_library::jav_local_scan,
                jav_library::jav_local_play,
                jav_library::jav_library_items,
                jav_library::jav_library_scrape,
                jav_library::jav_ai_translate,
                fnid::fn_id_login,
                enhance::ai_enhance_status,
                enhance::ai_enhance_set_engine,
                enhance::ai_enhance_set_superres,
                enhance::ai_enhance_download,
                enhance::ai_enhance_delete,
                rtx::rtx_video_status,
                rtx::rtx_video_set,
                community::community_status,
                community::community_list,
                community::community_post,
                community::community_delete,
                community::community_mine,
                community::community_set_nick,
                // [lc-2402] 社区 v2 账号（design §4.1–4.3）
                community_auth::community_v2_register,
                community_auth::community_v2_resend,
                community_auth::community_v2_verify,
                community_auth::community_v2_login,
                community_auth::community_v2_logout,
                community_auth::community_v2_session,
                community_auth::community_v2_set_nick,
                community_auth::community_v2_set_preset_avatar,
                community_auth::community_v2_clear_avatar,
                community_auth::community_v2_devices,
                community_auth::community_v2_revoke_device,
                community_auth::community_v2_revoke_others,
                community_auth::community_v2_change_password,
                community_auth::community_v2_delete_account,
                community_auth::community_v2_reset_request,
                community_auth::community_v2_reset_confirm,
                community_auth::community_v2_user_profile,
                // [lc-2442] 社区图片管线
                community_images::community_prepare_image,
                community_images::community_upload_image,
                community_images::community_v2_set_avatar,
                community_images::community_discard_prepared,
                community_images::community_feedback_image_data,
                // [lc-2445] 社区 v2 内容
                community_content::community_v2_post,
                community_content::community_v2_feed,
                community_content::community_v2_work,
                community_content::community_v2_post_detail,
                community_content::community_v2_delete_post,
                community_content::community_v2_comment,
                community_content::community_v2_mine_posts,
                community_content::community_v2_notifications,
                community_content::community_v2_read_notifications,
                community_content::community_v2_me,
                community_content::community_v2_post_replies,
                community_content::community_v2_post_reply_send,
                community_content::community_v2_delete_reply,
                community_content::community_v2_plan_batch,
                community_content::community_v2_react_batch,
                community_content::community_v2_react_toggle,
                tmdb::tmdb_mini_batch,
                // [lc-2446] 社区 v2 P4：举报 + 管理
                community_admin::community_v2_report,
                community_admin::community_admin_reports,
                community_admin::community_admin_report_handle,
                community_admin::community_admin_retract_post,
                community_admin::community_admin_unretract_post,
                community_admin::community_admin_delete_post,
                community_admin::community_admin_retract_comment,
                community_admin::community_admin_delete_comment,
                community_admin::community_admin_delete_image,
                community_admin::community_admin_ban_account,
                community_admin::community_admin_unban_account,
                community_admin::community_admin_mute_account,
                community_admin::community_admin_ban_device,
                community_admin::community_admin_audit,
                community_admin::community_admin_stats,
                community_admin::community_admin_set_plan,
                // [lc-2442] v2 反馈（随社区账号；附图）
                feedback::feedback_submit_v2,
                feedback::feedback_mine_v2,
                feedback::feedback_thread_v2,
                feedback::feedback_reply_v2,
                webdav::webdav_accounts,
                webdav::webdav_account_add,
                webdav::webdav_account_del,
                webdav::webdav_list,
                webdav::webdav_play,
                // [lc-2345] Emby / Jellyfin 媒体服务器
                emby::media_server_accounts,
                emby::media_server_login,
                emby::media_server_del,
                emby::media_server_views,
                emby::media_server_list,
                emby::media_server_play,
                danmaku_sources::danmaku_sources_get,
                danmaku_sources::danmaku_sources_set,
                // [lc-2348] 弹幕屏蔽：类型（top/bottom/scroll/reverse/advanced/color）+ 屏蔽词
                // （每行一条 Lua pattern）。写盘后 script-message 热通知运行中的会话。
                danmaku_filter::danmaku_filter_get,
                danmaku_filter::danmaku_filter_set,
                danmaku_filter::danmaku_filter_count,
                // [lc-2354] 画廊：外网图库分页拉取 + 本地图片列举（显示走 fntvimg 的 /__gallery/）
                gallery::gallery_local,
                // [lc-2356] Pixiv：排行/搜索（都不需登录）+ 详情（含多图 URL，供图集浏览）
                pixiv::pixiv_ranking,
                pixiv::pixiv_search,
                pixiv::pixiv_detail,
                pixiv::pixiv_auth_status,
                pixiv::pixiv_following,
                pixiv::pixiv_login_window,
                // [lc-2362] 测试代理/直连是否通（面板上立刻看到结果，不用切页面等加载）
                pixiv::pixiv_test,
                pixiv::pixiv_logout,
                subtitle_sources::subtitle_sources_get,
                subtitle_sources::subtitle_sources_set,
                subtitle_sources::subtitle_search,
                subtitle_sources::subtitle_download,
                open_browser_window,
                player_stop,
                mpv_integrated_cancel,
                // [lc-2305] 切清晰度（前端收到 anibox-quality-switch 事件后调）
                apply_quality_switch,
                // 播放器底栏切版本（前端收到 anibox-version-switch 事件后调）
                apply_version_switch,
                mpv_toggle_pause,
                player_source,
                nas_service::nas_service_get_config,
                nas_service::nas_service_save_config,
                nas_service::nas_service_activate,
                nas_service::nas_service_get_segments,
                nas_service::nas_service_analyze_season,
                nas_service::nas_service_analysis_status,
                nas_service::nas_service_debug_danmu,
                nas_service::nas_service_api_call,
                nas_iptv::nas_iptv_channels_get,
                nas_iptv::nas_iptv_debug,
                nas_iptv::nas_iptv_play,
                nas_duanju::nas_duanju_status,
                nas_duanju::nas_duanju_api,
                nas_duanju::nas_duanju_play,
                nas_duanju::nas_duanju_auto_next,
                lat_trace,
                mpv_set_ui_fullscreen,
                mpv_seek,
                mpv_set_volume,
                mpv_set_rate,
                // [playlist] 整季播放列表：上下集操作 + 当前位置查询
                mpv_next_episode,
                mpv_prev_episode,
                mpv_playlist_info,
                // [lc-1515] Bangumi 账号绑定 + 追番状态同步（Kazumi 同款）
                bgm_account::bgm_account_status,
                bgm_account::bgm_account_bind,
                bgm_account::bgm_account_unbind,
                bgm_account::bgm_account_set_remember,
                bgm_account::bgm_collect_set,
                bgm_account::bgm_collect_get,
                bgm_account::bgm_sync_now,
                bgm_account::bgm_collect_stats,
                bgm_account::bgm_collect_season,
                bgm_account::bgm_watching_covers,
                // [lc-1597] 观看进度过 80% → 把该集在 BGM 标「看过」（PUT .../episodes/{id} {type:2}）
                bgm_account::bgm_episode_watched,
                // [discover-hub] 桌面端 Trakt 接入
                trakt::trakt_status,
                trakt::trakt_set_credentials,
                trakt::trakt_clear_credentials,
                trakt::trakt_device_start,
                trakt::trakt_device_poll,
                trakt::trakt_disconnect,
                trakt::trakt_discover,
                trakt::trakt_comments,
                trakt_sync::trakt_tracking_overview,
                trakt_sync::trakt_calendar_week,
                trakt_sync::trakt_toggle_watch,
                trakt_sync::trakt_dismiss_continue,
                trakt_sync::trakt_watch_history,
                trakt_sync::trakt_user_stats,
                trakt_sync::trakt_sync_history,
                trakt_sync::trakt_scrobble,
                trakt_sync::trakt_scrobble_guid,
                // [mdblist] 多平台聚合评分（走自建中转统一缓存）
                mdblist::mdblist_ratings,
                $($extra)*
            ]
        };
    }

    let builder = tauri::Builder::default()
        // [lc-2151] 单实例**必须是第一个插件**：插件按注册顺序初始化，而重复启动的那个
        // 实例是在插件的 `setup` 里当场 `process::exit(0)` 的 —— 排在它前面的插件/逻辑
        // 会先跑一遍（抢端口、抢 WebView profile），排在后面才真正"还没轮到就退出了"。
        //
        // 重复启动时的行为：**唤起已运行的主窗**（show + unminimize + set_focus），
        // 然后把第二个进程立刻结束。不走「新窗口 / 新标签页」形态 —— 本应用的界面状态
        // 全在 WebView 内存里，无法从一个空进程接管，唤起才是用户预期。
        .plugin(tauri_plugin_single_instance::init(|app, _argv, _cwd| {
            libmpv::trace("[lc-2151] 检测到重复启动 → 唤起已运行的主窗，本进程退出");
            show_main_window(app);
        }))
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_dialog::init())
        .manage(AppState::default())
        // 协议名沿用 "fntvimg" 不改名：图片 URL 会进 WebView 缓存与 localStorage，改名 = 老缓存全 404
        .register_asynchronous_uri_scheme_protocol("fntvimg", |ctx, request, responder| {
            // 带会话鉴权的图片代理：WebView 里 <img> 直连 NAS 不带 Cookie 会全裂图
            let app = ctx.app_handle().clone();
            tauri::async_runtime::spawn(async move {
                let response = imgproto::handle(app, request).await;
                responder.respond(response);
            });
        })
        // [lc-2417] 图片偏好协议：只读、只认已存偏好文件（照 WWPlayer 的 ww-image:// 语义）。
        // 路径 artwork://preferred/<sha256(owner)>/<role>?v=<mtime>
        .register_asynchronous_uri_scheme_protocol("artwork", |ctx, request, responder| {
            let app = ctx.app_handle().clone();
            tauri::async_runtime::spawn(async move {
                let response = detail_artwork_cmd::handle_request(app, request).await;
                responder.respond(response);
            });
        })
        // [update] 前端资源覆盖层协议：补丁目录优先，缺失回退内嵌资源（见 update.rs）
        .register_asynchronous_uri_scheme_protocol("fntvweb", |ctx, request, responder| {
            let app = ctx.app_handle().clone();
            tauri::async_runtime::spawn(async move {
                let response = update::handle_web_asset(app, request).await;
                responder.respond(response);
            });
        })

        .setup(|app| {
            // VEH 崩溃记录器：任意致命异常（D3D 视频输出崩因定位）写出异常码+故障模块+偏移，
            // 落 %TEMP%/anibox.log（lc-082 视频输出专项）
            libmpv::install_crash_logger();
            // [lc-1900] Windows 关机/注销兜底窗口（必须在主线程建窗，且尽早注册）：
            // tao 不处理 WM_QUERYENDSESSION、WM_ENDSESSION 时直接 process::exit(0)，
            // 没有这层就会留 mpv 孤儿 + 被系统判「阻止关机」。
            #[cfg(target_os = "windows")]
            winshutdown::install();
            // [lc-1811] app_data_dir 全局快照：云盘凭据仓 / 115 Cookie / WebDAV 账号
            // 都从续签代理等无 AppHandle 的上下文取路径，setup 时固化一次
            cloud::init_app_data(app.handle());
            // [lc-1907] JavHub 定时扫描调度（jav-settings.json 里默认关闭，关闭时零动作）
            jav_settings::spawn_auto_scan(app.handle().clone());
            // [lc-2001] 覆盖层已退役（播放器改回 lc-1907 独立 mpv 窗口），不再预建窗口/看门狗。
            // [lc-1784] OpenSubtitles 内置共享 Key 落地（供 mpv 侧 sub-assrt.lua 读；空则清理）
            subtitle_sources::sync_builtin_key(app.handle());
            // [update] 载入前端补丁覆盖层指针；release 且存在补丁时切到 fntvweb 协议
            update::init(app.handle());
            // 启动时从磁盘读回配置（token/路径），否则每次重启都要重新登录
            let cfg = tauri::async_runtime::block_on(config::load(app.handle()));
            // [lc-1661] 日志分流设置：必须在任何模块开始写日志前注入（migrate 阶段用的是默认值）
            libmpv::apply_settings(cfg.log_debug, cfg.log_modules.clone());
            // [lc-1663] 匿名使用统计心跳：20s 后首报，之后每 6h 检查；失败静默、不阻塞启动
            usage_stats::spawn(app.handle().clone());
            // 图片/数据落盘缓存：目录在应用数据目录（不是 %TEMP%），上限来自 config，启动即按上限淘汰一次
            {
                let root = app
                    .path()
                    .app_data_dir()
                    .map(|d| d.join("cache"))
                    .unwrap_or_else(|_| std::env::temp_dir().join("anibox-cache"));
                disk_cache::init(root, cfg.cache_limit_mb);
            }
            *app.state::<AppState>().config.blocking_write() = cfg.clone();
            // [progress] 上次进程被强杀（任务管理器 / kill）前落盘的最后进度：启动时补报一次。
            // 必须在 config 就绪之后（补报要读 token / 服务器地址）。
            fnos_progress::replay_pending(app.handle());
            // [gamepad] 全局手柄轮询（默认关闭；后台线程，退出时由 RunEvent::Exit 停止）
            gamepad::spawn(app.handle().clone(), gamepad::GamepadSettings::from(&cfg));
            // [lc-1561] 自建弹幕接口配置桥（Node 侧每次读盘 ⇒ 这里先写一份，后续 save_config
            // 再覆盖；保证 shim 一启动就能读到「启用/地址」，不会误判为未启用）。
            if let Err(e) = danmaku_shim::write_danmu_config(&cfg) {
                libmpv::trace(&format!("[danmaku-shim] 写自建源配置失败（不影响内置 B站）: {e}"));
            }
            danmaku_shim::sync_lua_gate_for_app(
                app.handle(),
                &cfg.mpv_path,
                crate::danmaku::is_self_hosted_active(&cfg),
                &crate::danmaku::effective_base(&cfg),
            );
            // 弹幕服务已全面转为纯 Rust 并按需懒启动（不再启动任何 Node.js 子进程）。
            // [lc-1552] Go 代理冷启动 2.5s 且内存极小（已加 GOMEMLIMIT=64MiB），保留后台预热保障首次起播秒开。
            {
                let h = app.handle().clone();
                tauri::async_runtime::spawn(async move {
                    let st = h.state::<AppState>();
                    let path = st.config.read().await.proxy_path.clone();
                    let holder = &st.proxy_child;
                    if let Err(e) = proxy::ensure(&path, holder).await {
                        libmpv::trace(&format!("[warmup] Go 代理预热失败（不影响使用）: {e}"));
                    }
                });
            }
            // Win11 会给窗口画一圈系统细边框 —— 用户眼中的「外面又包了一层线条」，
            // DWMWA_BORDER_COLOR(34) 设为 DWMWA_COLOR_NONE(0xFFFFFFFE) 关掉（旧系统调用失败无副作用）
            #[cfg(target_os = "windows")]
            if let Some(win) = app.get_webview_window("main") {
                use windows_sys::Win32::Graphics::Dwm::DwmSetWindowAttribute;
                if let Ok(hwnd) = win.hwnd() {
                    let color_none: u32 = 0xFFFF_FFFE;
                    unsafe {
                        DwmSetWindowAttribute(
                            hwnd.0 as _,
                            34, // DWMWA_BORDER_COLOR
                            &color_none as *const u32 as *const core::ffi::c_void,
                            4,
                        );
                    }
                }
            }
            // dev 期开 DevTools（9222）：**改为按需开启**，不再每次启动都弹（用户反馈）。
// 需要时用 `set FNTV_DEVTOOLS=1` 再跑 dev.cmd，或运行时在窗口里按 F12 / Ctrl+Shift+I。
// [lc-115] 原来是无条件 open_devtools()，每次 dev 启动都会弹一个开发者工具窗。
            #[cfg(debug_assertions)]
            if std::env::var("FNTV_DEVTOOLS").ok().as_deref() == Some("1") {
                if let Some(wv) = app.get_webview_window("main") {
                    let _ = wv.open_devtools();
                    libmpv::trace("DevTools 已开启（FNTV_DEVTOOLS=1）");
                }
            }
            // SWCA 动态模糊 + 窗口级圆角（默认浅色 tint；主题切换由前端 set_acrylic_tint 更新）
            //
            // [lc-1414] **可用 FNTV_NO_ACRYLIC=1 关掉亚克力底板**（排障/观感二选一）。
            //   为什么加这个开关：用户在「演职人员」页看到背景有个**大椭圆遮挡**，截图里是一段巨大的
            //   弧形边界 + 半透明浅紫灰内部。我把 App.css 全量扫过一遍（clip-path / 各类 gradient /
            //   border-radius / mask / filter:blur 逐条列出），**没有任何规则能画出那个形状** ——
            //   唯一能画弧的是 .theme-veil 的 clip-path:circle()，而它已加"三保险"清理（lc-1406）。
            //   因此最可能是**窗口级 DWM 亚克力的模糊层边界**：窗口 transparent:true，
            //   内容一旦半透明，亚克力底板就透出来，其模糊边界呈弧形。
            //   关掉它即可判定：椭圆消失 ⇒ 就是亚克力；仍在 ⇒ 另有来源（那就要 DevTools 点选确认）。
            #[cfg(target_os = "windows")]
            if let Some(win) = app.get_webview_window("main") {
                // 启动时将主窗设为标准 16:9 比例、占整个屏幕 60%（小屏保底 1280×720）、工作区居中（visible:false 下静默落位）
                mpv_integrated::apply_startup_16_9_geometry(&win);
                use std::sync::atomic::Ordering;
                use winvisual::{hwnd_isize_wv, set_backdrop, set_system_round_corner};
                if let Some(hwnd) = hwnd_isize_wv(&win) {
                    let st = app.state::<AppState>();
                    let no_acrylic = std::env::var("FNTV_NO_ACRYLIC").ok().as_deref() == Some("1");
                    let backdrop_ok = if no_acrylic {
                        libmpv::trace("FNTV_NO_ACRYLIC=1 → 跳过亚克力底板（仅保留系统圆角）");
                        false
                    } else {
                        set_backdrop(hwnd, false) // 默认浅色
                    };
                    let round_ok = set_system_round_corner(hwnd);
                    st.win_system_backdrop.store(backdrop_ok, Ordering::Relaxed);
                    st.win_system_round_corner.store(round_ok, Ordering::Relaxed);
                    libmpv::trace(&format!(
                        "[winvisual] system_round_corner={round_ok} system_backdrop={backdrop_ok}"
                    ));
                }
            }
            // 窗口以 visible:false 创建：延迟到透明化/圆角区域/模糊全部就位后再显示，
            // 消除首帧残留（圆角外露白/旧画面）。
            // [lc-106 修复] 此块在 lc-106 清理挖洞代码时被误删 ⇒ 窗口永远不 show ⇒ "dev 启动后窗口没了"。
            let h2 = app.handle().clone();
            tauri::async_runtime::spawn(async move {
                tokio::time::sleep(std::time::Duration::from_millis(400)).await;
                if let Some(win) = h2.get_webview_window("main") {
                    let _ = win.show();
                    let _ = win.set_focus();
                }
            });
            // dev 无人值守复现钩子（lc-082 视频输出崩溃专项）：FNTV_AUTOPLAY_TEST=<guid> 时
            // 启动 5s 后直接走与前端相同的 play_item 真链路（含 bounds 预置），结果写诊断日志。
            #[cfg(debug_assertions)]
            if let Ok(guid) = std::env::var("FNTV_AUTOPLAY_TEST") {
                let h3 = app.handle().clone();
                tauri::async_runtime::spawn(async move {
                    tokio::time::sleep(std::time::Duration::from_millis(5000)).await;
                    match play_item(h3.state::<AppState>(), h3.clone(), guid, None, None).await {
                        Ok(_) => libmpv::trace("AUTOPLAY: play_item ok"),
                        Err(e) => libmpv::trace(&format!("AUTOPLAY play_item err: {}", e)),
                    }
                });
            }
            // dev 诊断钩子：FNTV_EVAL_JS=<js> 启动 5s 后在主 webview 执行（配合 AUTOPLAY 做可视验证）
            #[cfg(debug_assertions)]
            if let Ok(js) = std::env::var("FNTV_EVAL_JS") {
                let h4 = app.handle().clone();
                tauri::async_runtime::spawn(async move {
                    tokio::time::sleep(std::time::Duration::from_millis(5000)).await;
                    if let Some(win) = h4.get_webview_window("main") {
                        let _ = win.eval(&js);
                        libmpv::trace("EVAL_JS executed");
                    }
                });
            }
            install_tray(app.handle())?;
            Ok(())
        })
        .on_window_event(|window, event| {
            // [lc-2001] 播放器回到 lc-1907 独立 mpv 窗口形态：主窗不再跟随/收编 mpv，
            // 覆盖层整套退役，窗口事件与播放无联动。
            let _ = &window;
            // [lc-1435] 关闭按钮三态：exit 放行 / tray 隐藏 / ask 交给前端弹框。
            // 为什么用 on_window_event 而不是前端拦：WebView 里拦不住原生关闭按钮
            // （那是 OS 的窗口消息，不经过 JS），必须在这一层拦。
            if let tauri::WindowEvent::CloseRequested { api, .. } = event {
                use tauri::Manager;
                let app = window.app_handle();
                let mode = tauri::async_runtime::block_on(async {
                    app.state::<AppState>().config.read().await.exit_mode.clone()
                });
                match mode.as_str() {
                    "exit" => {
                        libmpv::trace("[lc-1435] CloseRequested → exit（直接退出）");
                    }
                    "tray" => {
                        api.prevent_close();
                        let _ = window.hide();
                        if let Some(w) = app.get_webview_window("main") {
                            mpv_integrated::set_main_webview_visible(&w, false);
                        }
                        libmpv::trace("[lc-1435] CloseRequested → tray（隐藏到托盘）");
                    }
                    _ => {
                        // "ask"（含非法值兜底）：拦住并问前端；前端回 resolve_close 决定去向
                        api.prevent_close();
                        let _ = app.emit("close-ask", ());
                        libmpv::trace("[lc-1435] CloseRequested → ask（已 emit close-ask）");
                    }
                }
            }
        });

    #[cfg(not(feature = "store"))]
    let builder = builder.invoke_handler(anibox_invoke_handler![
        // [lc-2190] 发现页 IPTV 栏：自托管 iPTV（akiralereal/iptv）播放列表（取列表 + 播放 + 源测试）
        iptv::iptv_channels_get,
        iptv::iptv_play,
        iptv::iptv_sources_test,
        // [lc-2336] TVBox 配置导入（单链接 → 苹果CMS 采集源 + 直播源；csp/jar 源如实跳过）
        tvbox::tvbox_import,
        // [lc-2629] 资源搜索（PanHub 聚合）+ 资源站点导航
        resource_search::resource_search,
        resource_search::resource_hot_searches,
        // [lc-2634] 预热 /health 源列表，把冷启动挪出搜索路径
        resource_search::resource_prewarm_sources,
        resource_search::resource_sites,
        resource_search::resource_sites_refresh,
        resource_search::resource_open_site,
        // [lc-2631] 资源站点**软件内**打开：Tauri 原生子 webview（add_child）
        resource_search::resource_site_open,
        resource_search::resource_site_bounds,
        resource_search::resource_site_close,
        resource_search::resource_site_nav,
        // [lc-2078] 短剧车道（guoapp 核心 FFI）
        duanju::duanju_init,
        duanju::duanju_categories,
        duanju::duanju_catalog,
        duanju::duanju_cached,
        // [lc-2299] 榜单：清单（纯本地）+ 某榜某页
        duanju::duanju_ranking_boards,
        duanju::duanju_rankings,
        duanju::duanju_danmaku_info,
        duanju::duanju_detail,
        duanju::duanju_resolve,
        duanju::duanju_release,
        duanju::duanju_account_status,
        duanju::duanju_captcha,
        duanju::duanju_login,
        duanju::duanju_logout,
        duanju::duanju_play,
        duanju::duanju_history,
        duanju::duanju_history_one,
        duanju::duanju_history_remove,
        duanju::duanju_history_clear,
        duanju::duanju_history_update,
        duanju::duanju_auto_next,
        // [lc-1500] 在线资源（Kazumi 规则源）：发现页无源条目 → 搜索/选集/解析直链 → mpv
        // [lc-1501] 多源聚合搜索 + 用户加源/删源（Kazumi「播放来源 / 我的规则」同款）
        #[cfg(not(feature = "store"))]
        sorani::sorani_account_status,
        #[cfg(not(feature = "store"))]
        sorani::sorani_login_config,
        #[cfg(not(feature = "store"))]
        sorani::sorani_register_config,
        #[cfg(not(feature = "store"))]
        sorani::sorani_captcha,
        #[cfg(not(feature = "store"))]
        sorani::sorani_send_code,
        #[cfg(not(feature = "store"))]
        sorani::sorani_register,
        #[cfg(not(feature = "store"))]
        sorani::sorani_login,
        #[cfg(not(feature = "store"))]
        sorani::sorani_logout,
        webrs::webrs_rules,
        webrs::webrs_search,
        webrs::webrs_search_multi,
        webrs::webrs_add_rule,
        webrs::webrs_remove_rule,
        webrs::webrs_chapters,
        webrs::webrs_resolve,
        webrs::webrs_play,
        // [lc-1606] 反爬验证闭环（图片验证码 / 自动点击 / 自定义 JS）
        webrs::webrs_captcha_start,
        webrs::webrs_captcha_submit,
        webrs::webrs_captcha_cancel,
        // [lc-1747] 可见窗手动验证兜底（隐藏窗自动验证兜不住的交互挑战）
        webrs::webrs_captcha_visible,
        // [lc-1608] 在线规则目录 + 一键更新（拉 KazumiRules index.json / 装/更新单条 / 查可更新）
        webrs::webrs_catalog,
        webrs::webrs_install_rule,
        webrs::webrs_update_rule,
        webrs::webrs_check_updates,
        // [lc-1757] 在线采集源目录（TMDB 剧集侧，上游 = 本仓库 docs/maccms-catalog/）
        webrs::webrs_maccms_catalog,
        webrs::webrs_maccms_install
    ]);

    #[cfg(feature = "store")]
    let builder = builder.invoke_handler(anibox_invoke_handler![]);

    builder
        .build(tauri::generate_context!())
        .expect("error while building tauri application")
        .run(|app_handle, event| {
            // [lc-1901] 退出链路打点：窗口关掉后事件循环却没退（dev 版 anibox.exe 变僵尸、
            // 占住 target 产物导致下一次 cargo build 报 os error 32）时，靠这三行定位卡在
            // ExitRequested 还是 Exit 清理里。
            match &event {
                tauri::RunEvent::ExitRequested { .. } => {
                    libmpv::trace("[lc-1901] ExitRequested（窗口已全关）")
                }
                _ => {}
            }
            if let tauri::RunEvent::Exit = event {
                libmpv::trace("[lc-1901] RunEvent::Exit 清理开始");
                // [lc-1747] 销毁 webrs 常驻隐藏窗（嗅探 / 验证单例），别把 WebView2 进程留到退出后
                #[cfg(not(feature = "store"))]
                {
                    webrs_webview::shutdown_webviews(app_handle);
                    libmpv::trace("[lc-1901] webrs 隐藏窗已销毁");
                }
                // [lc-1900] 会话结束（关机/注销）路径：跳过需要联网的进度 flush（上限 3s），
                // 先保证会话能尽快结束 —— 系统给应用的关机时间窗很短，拖过时限就会被列进
                // 「这些应用阻止关机」。正常退出（RunEvent::Exit）仍照旧 flush。
                if !winproc::session_ending() {
                    // [progress][fix] 退出前**同步** flush 最后一次进度（网络上限 3s），
                    // 必须放在杀 mpv / 丢异步运行时之前 —— 否则 `flush_on_exit` spawn 出去的任务
                    // 根本没机会跑，这就是「直接关掉软件最后一次进度丢失」的根因。
                    let _ =
                        tauri::async_runtime::block_on(fnos_progress::flush_on_exit_sync(app_handle));
                }
                // 退出时清场：mpv 子进程 + 嵌入窗口 + Go 代理
                let st = app_handle.state::<AppState>();
                // [gamepad] 停止手柄轮询线程（≤8ms 自行退出）
                gamepad::stop();
                // 停止一体播放窗口钩子线程
                mpv_integrated::reset_and_stop_hook();
                if let Ok(mut slot) = st.mpv.try_lock() {
                    if let Some(m) = slot.as_ref() {
                        let _ = tauri::async_runtime::block_on(m.shutdown());
                    }
                    *slot = None;
                }
                libmpv::trace("[lc-1901] 进度 flush / mpv 收尾完成");
                // 停掉纯 Rust 弹幕服务监听线程，并兜底清理可能遗留的兼容句柄
                if let Some(mut dc) = st.danmaku_child.blocking_lock().take() {
                    let _ = dc.kill();
                }
                danmaku::stop_engine();
                // [player] PotPlayer 子进程（不 emit 事件：应用正在退出）
                let _ = tauri::async_runtime::block_on(player::stop_potplayer(
                    app_handle,
                    &st,
                    false,
                ));
                let mut pc = st.proxy_child.blocking_lock();
                if let Some(c) = pc.as_mut() {
                    let _ = c.kill();
                }
                drop(pc);
                libmpv::trace("[lc-1901] 退出清理完成（进程即将结束）");
            }
        });
}

#[cfg(test)]
mod tests {
    /// [lc-2423] `get_settings` 必须返回 `set_settings` 能写的**每一个**键。
    ///
    /// 起因（用户报「设置里那个是摆设吗 / 打开又变回原海报样式」）：
    /// `set_settings` 的返回体有 `carouselStyle`，但 `get_settings` 漏了它。
    /// 结果：设置当下生效（用的 set 的返回值），**重启后读不到** → 回落到
    /// localStorage 或默认值 → 用户看到"设置没保存"。
    ///
    /// 这条断言从源码里抓两边的 `"...": cfg.xxx` 键名做集合比较 ——
    /// 以后任何人新增一个设置项只接了其中一边，这里会立刻红。
    #[test]
    fn get_settings_covers_every_set_settings_key() {
        let src = include_str!("lib.rs");
        let get_i = src.find("async fn get_settings").expect("get_settings 必须存在");
        let set_i = src.find("async fn set_settings").expect("set_settings 必须存在");
        // get_settings 块 = 从它的定义到 set_settings 定义（两者相邻，顺序固定）
        let get_block = &src[get_i..set_i];
        // set_settings 块 = 从它到下一个顶层 fn（用测试模块的 cfg 标记兜底）
        let set_end = src[set_i..]
            .find("#[cfg(test)]")
            .map(|o| set_i + o)
            .unwrap_or(src.len());
        let set_block = &src[set_i..set_end];

        let keys_of = |b: &str| -> std::collections::BTreeSet<String> {
            let mut out = std::collections::BTreeSet::new();
            let bytes = b.as_bytes();
            let mut i = 0;
            // 手写扫描：找 `"key": cfg.` 形态（避免引入 regex 依赖）
            while let Some(q) = b[i..].find("\": cfg.") {
                let at = i + q;
                // 向前找键名起始引号
                if let Some(open) = b[..at].rfind('"') {
                    let key = &b[open + 1..at];
                    if !key.is_empty()
                        && key.chars().all(|c| c.is_ascii_alphanumeric() || c == '_')
                    {
                        out.insert(key.to_string());
                    }
                }
                i = at + 6;
                if i >= bytes.len() {
                    break;
                }
            }
            out
        };

        let get_keys = keys_of(get_block);
        let set_keys = keys_of(set_block);
        assert!(!get_keys.is_empty(), "没解析到 get_settings 的键（扫描逻辑坏了）");
        assert!(!set_keys.is_empty(), "没解析到 set_settings 的键（扫描逻辑坏了）");

        let missing: Vec<_> = set_keys.difference(&get_keys).cloned().collect();
        assert!(
            missing.is_empty(),
            "get_settings 缺少这些键（会导致重启后设置读不回来）：{missing:?}"
        );
        // 反向也守一下：get 里有、set 里没有的多半是遗忘（允许，但要有意识地加白名单）
        let extra: Vec<_> = get_keys.difference(&set_keys).cloned().collect();
        assert!(
            extra.is_empty(),
            "get_settings 多出这些键（set_settings 写不到，需确认是否故意只读）：{extra:?}"
        );
    }

    /// [lc-2365] 哨兵：`play/info` 的续播点在**顶层 `ts`**，不在 `item.ts`。
    /// 反例（读 `item.ts`）必须为 0 —— 这正是 lc-1841~4.4.0 的线上缺陷：
    /// 服务端进度恒 0 → 只剩 watch-later 一层 → 重装/换链后「每次都从 0 开始」。
    #[test]
    fn play_secs_reads_top_level_ts_not_item_ts() {
        use serde_json::json;
        // 真实形状：进度在顶层 ts，item 里放 watched_ts（没有 ts）
        let real = json!({
            "guid": "ep1",
            "ts": 734,
            "type": "Episode",
            "item": { "guid": "ep1", "watched_ts": 734, "duration": 1440 }
        });
        assert_eq!(super::play_secs_from_play_info(&real), 734.0);

        // 关键反例：item 里塞 ts（lc-1841 的误读口径）不得被当作顶层进度
        let only_item_ts = json!({ "item": { "ts": 500 } });
        assert_eq!(
            super::play_secs_from_play_info(&only_item_ts),
            0.0,
            "item.ts 不是飞牛字段，读它会静默恒 0"
        );

        // 顶层缺 ts → 退 watched_ts（顶层优先于 item）
        let watched = json!({ "watched_ts": 120, "item": { "watched_ts": 60 } });
        assert_eq!(super::play_secs_from_play_info(&watched), 120.0);
        // 只有 item.watched_ts 时也能取到
        let item_only = json!({ "item": { "watched_ts": 61 } });
        assert_eq!(super::play_secs_from_play_info(&item_only), 61.0);
        // 字符串数字兼容 + 负数按 0 + 空响应不炸
        assert_eq!(super::play_secs_from_play_info(&json!({ "ts": "88" })), 88.0);
        assert_eq!(super::play_secs_from_play_info(&json!({ "ts": -5 })), 0.0);
        assert_eq!(super::play_secs_from_play_info(&json!({})), 0.0);
    }

    /// [lc-2121] 登录失败文案：-15 必须说清「先核对密码 + 不要连点」，并附原文错误码；
    /// 不能再出现旧版那种把「密码错」与「被锁」混在一句里的模糊说法。
    #[test]
    fn friendly_login_error_minus15_advice() {
        let raw = "HTTP 200 code=-15: Password Incorrect";
        let msg = super::friendly_login_error(raw);
        assert!(msg.contains("核对密码"), "必须引导核对密码：{msg}");
        assert!(msg.contains("不要连续点击"), "必须明确禁止连点：{msg}");
        assert!(msg.contains("code=-15"), "必须保留原始错误码便于排查：{msg}");
        // 其他码保持各自语义，不被 -15 分支吞掉
        assert!(super::friendly_login_error("code=-6: Not Found").contains("账号不存在"));
    }

    /// [lc-2121] 密码指纹只用于判断「是不是同一份凭据」：同密码同值、异密码异值。
    #[test]
    fn pw_fingerprint_distinguishes_passwords() {
        assert_eq!(super::pw_fingerprint("abc123"), super::pw_fingerprint("abc123"));
        assert_ne!(super::pw_fingerprint("abc123"), super::pw_fingerprint("abc124"));
        assert_ne!(super::pw_fingerprint(""), super::pw_fingerprint("a"));
    }

    /// 登录冷却键归一化：用户输入 `192.168.3.8:5666`、全角冒号、大小写协议或带尾斜杠时，
    /// 必须与端口探测/归一化后的 `http://192.168.3.8:5666` 命中同一个键；用户名首尾空白一并归一化。
    #[test]
    fn login_cooldown_key_normalizes_server_and_username() {
        let canonical = super::login_cooldown_key("http://192.168.3.8:5666", "alice");
        assert_eq!(canonical, "http://192.168.3.8:5666|alice");
        assert_eq!(super::login_cooldown_key("192.168.3.8:5666", "alice"), canonical);
        assert_eq!(super::login_cooldown_key(" 192.168.3.8：5666/v ", " alice "), canonical);
        assert_eq!(super::login_cooldown_key("HTTP://192.168.3.8:5666/", "alice"), canonical);
        assert_ne!(super::login_cooldown_key("http://192.168.3.8:5666", "bob"), canonical);
    }

    /// 冷却状态机双向验证：
    /// 1. 同一凭据在 30s 内重复提交（含裸 IP → 探测端口后跨键命中）必须拦截；
    /// 2. 改过密码或超过 30s 必须立即放行并清理旧记录；
    /// 3. 登录成功清零后同一凭据也不再被拦。
    #[test]
    fn login_cooldown_blocks_same_creds_and_releases_on_change_or_expiry() {
        let mut map = std::collections::HashMap::new();
        let t0 = std::time::Instant::now();
        let fp1 = super::pw_fingerprint("secret1");
        let fp2 = super::pw_fingerprint("secret2");
        let raw_key = super::login_cooldown_key("192.168.3.8", "alice");
        let final_key = super::login_cooldown_key("http://192.168.3.8:5666", "alice");

        super::record_login_cooldown(&mut map, &[raw_key.as_str(), final_key.as_str()], fp1, t0);

        // 1 秒后分别用裸 IP 和带端口地址重登同一密码 → 均应拦截（剩余 29s）
        let t1 = t0 + std::time::Duration::from_secs(1);
        assert_eq!(super::check_login_cooldown(&mut map, &[raw_key.as_str()], fp1, t1), Err(29));
        let typed_port_key = super::login_cooldown_key("192.168.3.8:5666", " alice ");
        assert_eq!(
            super::check_login_cooldown(&mut map, &[typed_port_key.as_str()], fp1, t1),
            Err(29)
        );

        // 改密码后立即放行，并清除对应旧记录
        assert_eq!(super::check_login_cooldown(&mut map, &[raw_key.as_str(), final_key.as_str()], fp2, t1), Ok(()));
        assert!(map.is_empty());

        // 再次记录，30 秒到期后自动放行并清理
        super::record_login_cooldown(&mut map, &[final_key.as_str()], fp1, t0);
        let t30 = t0 + std::time::Duration::from_secs(super::LOGIN_COOLDOWN_SECS);
        assert_eq!(super::check_login_cooldown(&mut map, &[final_key.as_str()], fp1, t30), Ok(()));
        assert!(map.is_empty());

        // 登录成功清零
        super::record_login_cooldown(&mut map, &[raw_key.as_str(), final_key.as_str()], fp1, t0);
        super::clear_login_cooldown(&mut map, &[raw_key.as_str(), final_key.as_str()]);
        assert_eq!(super::check_login_cooldown(&mut map, &[raw_key.as_str(), final_key.as_str()], fp1, t1), Ok(()));
    }

    /// 飞牛会话空态守卫：server 或 token 任一为空/纯空白时判定无有效会话，
    /// 避免首页命令把空 server 拼成 `http:///v/api/v1/...` 触发无效 DNS 请求（os error 11001）。
    #[test]
    fn has_fnos_session_requires_non_empty_server_and_token() {
        assert!(!super::has_fnos_session("", ""));
        assert!(!super::has_fnos_session("   ", "tok"));
        assert!(!super::has_fnos_session("http://192.168.3.8:5666", ""));
        assert!(!super::has_fnos_session("http://192.168.3.8:5666", "   "));
        assert!(super::has_fnos_session("http://192.168.3.8:5666", "tok"));
    }

    /// [lc-1727] 媒体库分页终止条件（纯函数）：60 一页 + 滚动加载更多的判停口径。
    /// 背景：v4.0.0 里库列表只请求了第 1 页（60 条）就再也不翻页，
    /// 超过 60 条的库从第 61 条起永远看不到 —— 这条测试锁住「什么时候该继续翻」。
    #[test]
    fn item_pagination_stop_rules() {
        // 首页整页、总数更多 → 继续
        assert!(super::should_load_more(60, Some(151), 60));
        // total 已知且已达标 → 停（即使刚好整页）
        assert!(!super::should_load_more(120, Some(120), 60));
        assert!(!super::should_load_more(180, Some(151), 60));
        // 最后一页不足一页 → 停（total 缺失时同样能停）
        assert!(!super::should_load_more(151, Some(151), 60));
        assert!(!super::should_load_more(151, None, 60));
        // total 缺失且刚好整页 → 继续（可能还有下一页）
        assert!(super::should_load_more(120, None, 60));
        // total=0 视为未知
        assert!(super::should_load_more(60, Some(0), 60));
        // 防御：page_size=0 不翻页
        assert!(!super::should_load_more(60, Some(600), 0));
    }

    /// [lc-1727] page_size 收敛：默认 60，正数夹到 [1, 200]，非法值回默认。
    #[test]
    fn item_list_page_size_clamps() {
        assert_eq!(super::item_list_page_size(None), 60);
        assert_eq!(super::item_list_page_size(Some(0)), 60);
        assert_eq!(super::item_list_page_size(Some(-5)), 60);
        assert_eq!(super::item_list_page_size(Some(30)), 30);
        assert_eq!(super::item_list_page_size(Some(200)), 200);
        assert_eq!(super::item_list_page_size(Some(5000)), 200);
    }

    /// [lc-1578] 哨兵：**季/集列表**的 TTL 必须远短于 item 详情（10 分钟 vs 120 天）。
    /// 反过来（列表也挂 120 天）正是用户报的「飞牛里三集、软件只显示两集」——这条测试让它变红。
    /// 真机取证（2026-10-15）：`detail:episodes` 缓存 17:04 写入（当时 2 集）、23:25 仍被命中返回，
    /// 而飞牛侧已是 3 集。
    #[test]
    fn detail_list_ttl_stays_short() {
        assert_eq!(super::DETAIL_LIST_TTL_SECS, 600, "集数刷新节奏：10 分钟一刷");
        assert!(
            super::DETAIL_LIST_TTL_SECS * 1000 < super::DETAIL_TTL_SECS,
            "列表 TTL 必须远小于 item 详情 TTL（否则新集长时间不可见）"
        );
    }

    /// [live] 直播线路挑选：优先可播线路；全部不可播时退回第一条有 path 的；
    /// 没有 live_channels / 没有 path 时返回 None（普通媒体继续走 Go 代理）。
    #[test]
    fn pick_live_channel_rules() {
        use serde_json::json;
        // 第一条 can_play=0，第二条可播 → 选第二条
        let v = json!({ "live_channels": [
            { "path": "http://gw/1", "file_name": "线路1", "can_play": 0 },
            { "path": "http://gw/2", "file_name": "线路2", "can_play": 1 },
        ]});
        assert_eq!(
            super::pick_live_channel(&v),
            Some(("http://gw/2".to_string(), Some("线路2".to_string())))
        );
        // 全部不可播 → 仍退回第一条有 path 的（避免直播完全播不了）
        let v = json!({ "live_channels": [
            { "path": "http://gw/1", "can_play": 0 },
            { "path": "http://gw/2", "can_play": 0 },
        ]});
        assert_eq!(
            super::pick_live_channel(&v),
            Some(("http://gw/1".to_string(), None))
        );
        // 缺省 can_play 视为可播
        let v = json!({ "live_channels": [ { "path": " http://gw/9 ", "file_name": "CCTV" } ]});
        assert_eq!(
            super::pick_live_channel(&v),
            Some(("http://gw/9".to_string(), Some("CCTV".to_string())))
        );
        // 空 path / 无 live_channels → None
        let v = json!({ "live_channels": [ { "path": "  ", "can_play": 1 } ]});
        assert_eq!(super::pick_live_channel(&v), None);
        assert_eq!(super::pick_live_channel(&json!({ "type": "Movie" })), None);
    }

    /// [playlist] 单集标题拼接：完整季集号 / 只有番名+集名 / 只有集名 三种形态。
    #[test]
    fn playlist_episode_title_shapes() {
        assert_eq!(
            super::playlist_episode_title("番名", 1, 5, "集名"),
            "番名 - S1E5: 集名"
        );
        // 集标题缺失：保留 SxxExx，不留裸的 ": "。
        assert_eq!(
            super::playlist_episode_title("番名", 1, 5, ""),
            "番名 - S1E5"
        );
        // 特别篇/未分季：季号缺省为 0 时仍要带集号（旧写法会整段丢掉）。
        assert_eq!(
            super::playlist_episode_title("番名", 0, 3, "集名"),
            "番名 - S0E3: 集名"
        );
        // 电影/个人视频：集号 0 → 不出现 S0E0。
        assert_eq!(
            super::playlist_episode_title("电影", 0, 0, ""),
            "电影"
        );
        assert_eq!(
            super::playlist_episode_title("番名", 0, 0, "集名"),
            "番名 - 集名"
        );
        assert_eq!(
            super::playlist_episode_title("", 1, 5, "集名"),
            "S1E5: 集名"
        );
        assert_eq!(super::playlist_episode_title("", 0, 0, "集名"), "集名");
    }

    /// [title] 繁体剧名/集名 → 简体，且格式严格保持 `剧名 - S1E3: 集名`。
    #[test]
    fn playlist_episode_title_converts_traditional() {
        assert_eq!(
            super::playlist_episode_title(
                "亂世千金倪亞．利斯頓轉生為嬌弱千金的弒神武人華麗無雙錄",
                1,
                3,
                "舞台落幕之後"
            ),
            "乱世千金倪亚．利斯顿转生为娇弱千金的弑神武人华丽无双录 - S1E3: 舞台落幕之后"
        );
        // 集名缺失：`剧名 - S1E3`，不出现裸冒号。
        assert_eq!(
            super::playlist_episode_title("愛蜜莉雅", 1, 3, ""),
            "爱蜜莉雅 - S1E3"
        );
        // 特别篇：S0Exx 同样保留。
        assert_eq!(
            super::playlist_episode_title("繁體番名", 0, 7, "特別篇"),
            "繁体番名 - S0E7: 特别篇"
        );
        // 电影：无 SxxExx，只拼 `剧名 - 集名`。
        assert_eq!(
            super::playlist_episode_title("劇場版", 0, 0, "覺醒"),
            "剧场版 - 觉醒"
        );
        // 非中文原样保留（英文/数字/假名/拉丁标点）。
        assert_eq!(
            super::playlist_episode_title("Re:Zero", 1, 3, "Memory Snow"),
            "Re:Zero - S1E3: Memory Snow"
        );
        assert_eq!(
            super::playlist_episode_title("この素晴らしい世界に祝福を！", 0, 0, "第1話"),
            "この素晴らしい世界に祝福を！ - 第1话"
        );
    }

    /// [playlist] 整季 M3U：每条一个 #EXTINF + 本机代理 URL，顺序与条目一致。
    #[test]
    fn playlist_m3u_has_every_entry_in_order() {
        let cfg = crate::config::Config::default();
        let entries = vec![
            super::PlaylistEntry {
                guid: "ep1".into(),
                title: "番名 - S1E1: 第一集".into(),
                duration_secs: 1440.0,
                season: 1,
                episode: 1,
            },
            super::PlaylistEntry {
                guid: "ep2".into(),
                title: "番名 - S1E2: 第二集".into(),
                duration_secs: 0.0,
                season: 1,
                episode: 2,
            },
        ];
        let out = super::build_playlist_m3u(&cfg, &entries);
        assert!(out.starts_with("#EXTM3U\n"));
        let lines: Vec<&str> = out.lines().collect();
        assert_eq!(lines.len(), 5, "首行 + 2×(EXTINF+URL)");
        assert_eq!(lines[1], "#EXTINF:1440,番名 - S1E1: 第一集");
        assert!(lines[2].contains("/api/v1/playvideo/ep1?"));
        assert_eq!(lines[3], "#EXTINF:-1,番名 - S1E2: 第二集");
        assert!(lines[4].contains("/api/v1/playvideo/ep2?"));
    }

    /// [folder-playlist] 个人视频文件夹按文件名自然序：数字段按数值比，2 在 10 前；
    /// 大小写不敏感；strip_ext 只去掉最后一个扩展名。
    #[test]
    fn folder_video_natural_sort_and_strip_ext() {
        use std::cmp::Ordering;
        assert_eq!(super::natural_cmp("ep2.mp4", "ep10.mp4"), Ordering::Less);
        assert_eq!(super::natural_cmp("Ep2.MKV", "ep10.mkv"), Ordering::Less);
        assert_eq!(super::natural_cmp("01.mp4", "1.mp4"), Ordering::Equal);
        assert_eq!(super::natural_cmp("a", "A"), Ordering::Equal);
        assert_eq!(super::natural_cmp("第2话.mkv", "第10话.mkv"), Ordering::Less);
        assert_eq!(super::natural_cmp("b.mp4", "a.mp4"), Ordering::Greater);
        assert_eq!(super::strip_ext("01.个人视频.mp4"), "01.个人视频");
        assert_eq!(super::strip_ext("无扩展名"), "无扩展名");
        assert_eq!(super::strip_ext(".hidden"), ".hidden");
    }

    /// [theintrodb] skip-metadata 载荷：整季按 guid 分集、单条用 play_guid、
    /// 无 TMDB 锚点（空/非数字）时下发空表（不误触发兜底）。
    #[test]
    fn skip_metadata_maps_each_episode_by_guid() {
        let entries = vec![
            super::PlaylistEntry {
                guid: "ep1".into(),
                title: "S1E1".into(),
                duration_secs: 0.0,
                season: 1,
                episode: 1,
            },
            super::PlaylistEntry {
                guid: "ep2".into(),
                title: "S1E2".into(),
                duration_secs: 0.0,
                season: 1,
                episode: 2,
            },
        ];
        let m = super::build_skip_metadata("12345", "ep1", 1, 1, &entries);
        assert_eq!(m.pointer("/ep1/tmdb").and_then(|v| v.as_str()), Some("12345"));
        assert_eq!(m.pointer("/ep1/season").and_then(|v| v.as_i64()), Some(1));
        assert_eq!(m.pointer("/ep2/episode").and_then(|v| v.as_i64()), Some(2));

        // 单条（电影/单集）：用 play_guid 作键；季集号 0 时省略，避免拼 S0E0。
        let single = super::build_skip_metadata("777", "movie-guid", 0, 0, &[]);
        assert_eq!(
            single.pointer("/movie-guid/tmdb").and_then(|v| v.as_str()),
            Some("777")
        );
        assert!(single.pointer("/movie-guid/season").is_none());

        // 没有 TMDB id / 非数字：空对象（Lua 侧当作「暂无元数据」）。
        for bad in ["", "  ", "tt123", "bg456"] {
            let empty = super::build_skip_metadata(bad, "g", 1, 1, &[]);
            assert_eq!(empty.as_object().map(|o| o.len()), Some(0), "{bad:?}");
        }

        // 纯 BGM 无 TMDB 但有 MAL id：仍需产出含 mal 字段的载荷供 AniSkip 精确跳 OP/ED
        let mal_only = super::build_skip_metadata_with_mal("", 52991, "ep1", 1, 1, &entries);
        assert!(mal_only.pointer("/ep1/tmdb").is_none());
        assert_eq!(mal_only.pointer("/ep1/mal").and_then(|v| v.as_i64()), Some(52991));
        assert_eq!(mal_only.pointer("/ep2/episode").and_then(|v| v.as_i64()), Some(2));
    }

    /// [lc-2614] `merge_libs` 必须覆盖飞牛 `mediadb/list` 的**全部**响应形态。
    ///
    /// 这是真实事故的回归锁：`cloud_as_fn` 上一版写的是 `else { None }`，
    /// `Null` 形态（token 为空时上游不解包）直接静默丢弃 —— 表现就是
    /// 「首页媒体库那一栏没有网盘库」，且日志里一个字都没有。
    /// 现在网盘与媒体服务器共用这一个函数，任何一条形态漏掉都会同时打坏两者。
    #[test]
    fn merge_libs_handles_every_response_shape() {
        use serde_json::{json, Value};
        let libs = || vec![json!({"guid": "fnemby:lib:ms-1:3", "title": "番剧"})];

        // ① 裸数组（fnapi 正常解包后的形态）
        let mut v = json!([{"guid": "fnos-1", "title": "飞牛库"}]);
        super::merge_libs(&mut v, libs(), "test");
        assert_eq!(v.as_array().map(|a| a.len()), Some(2), "裸数组要追加");
        assert_eq!(v[1]["guid"], "fnemby:lib:ms-1:3");

        // ② Null（token 为空 / 上游不解包）—— 上一版就是在这里丢库的
        let mut v = Value::Null;
        super::merge_libs(&mut v, libs(), "test");
        assert_eq!(v.as_array().map(|a| a.len()), Some(1), "Null 必须被改成数组，不能丢库");
        assert_eq!(v[0]["title"], "番剧");

        // ③ {data: [...]}
        let mut v = json!({"code": 0, "data": [{"guid": "fnos-1", "title": "飞牛库"}]});
        super::merge_libs(&mut v, libs(), "test");
        assert_eq!(v.pointer("/data").and_then(|d| d.as_array()).map(|a| a.len()), Some(2));

        // ④ {list: [...]}
        let mut v = json!({"list": [{"guid": "fnos-1", "title": "飞牛库"}]});
        super::merge_libs(&mut v, libs(), "test");
        assert_eq!(v.pointer("/list").and_then(|d| d.as_array()).map(|a| a.len()), Some(2));

        // ⑤ 空批次：不改变任何形态（避免空数组把 Null 变成 []，那会让前端以为「有响应但没库」）
        let mut v = Value::Null;
        super::merge_libs(&mut v, vec![], "test");
        assert!(v.is_null(), "空批次不该动响应");

        // ⑥ 不认识的形状：不 panic、不丢原响应（只打日志）
        let mut v = json!({"unexpected": true});
        super::merge_libs(&mut v, libs(), "test");
        assert_eq!(v["unexpected"], true, "不认识时保持原响应");
        assert!(v.get("data").is_none());
    }

    /// [lc-2615] 前端取库的口径必须与 `merge_libs` 完全对称。
    ///
    /// **这条是用户「登录了 Emby 首页还是没有媒体库」的另一半真因**：
    /// 后端 `merge_libs` 会为四种响应形态都正确并进库，但前端 `loadHome` 原来写的是
    /// `Array.isArray(libData) ? libData : []` —— 只要后端因飞牛响应形状把库并进
    /// `{data:[]}` 或 `{list:[]}`，前端就整体丢弃成空数组，**且日志里毫无痕迹**
    /// （后端全部成功，前端静默丢）。
    ///
    /// 这里锁住前端那段提取逻辑（与 App.tsx 同实现）。
    #[test]
    fn frontend_extracts_libs_from_every_shape() {
        use serde_json::{json, Value};
        // 与 src/App.tsx 的 libsArr 提取逻辑同口径的 Rust 版
        fn extract(raw: &Value) -> Vec<String> {
            if let Some(a) = raw.as_array() {
                return a.iter().filter_map(|x| x.get("title").and_then(|t| t.as_str()).map(|s| s.to_string())).collect();
            }
            if let Some(o) = raw.as_object() {
                for key in ["data", "list"] {
                    if let Some(a) = o.get(key).and_then(|d| d.as_array()) {
                        return a.iter().filter_map(|x| x.get("title").and_then(|t| t.as_str()).map(|s| s.to_string())).collect();
                    }
                }
            }
            Vec::new()
        }

        // 后端 merge_libs 在每种形态下的最终输出，前端都必须能取到库
        let en = json!([{"title": "番剧"}]);
        // ① Null 被改成数组
        let mut v = Value::Null;
        super::merge_libs(&mut v, serde_json::from_value::<Vec<Value>>(en.clone()).unwrap(), "test");
        assert_eq!(extract(&v), vec!["番剧"], "① Null→数组 后前端必须取到");
        // ② 裸数组
        let mut v: Value = serde_json::from_value(json!([{"title": "飞牛库"}])).unwrap();
        super::merge_libs(&mut v, serde_json::from_value::<Vec<Value>>(en.clone()).unwrap(), "test");
        assert_eq!(extract(&v), vec!["飞牛库", "番剧"], "② 裸数组 后前端必须取到两者");
        // ③ {data:[]}
        let mut v = json!({"data": [{"title": "飞牛库"}]});
        super::merge_libs(&mut v, serde_json::from_value::<Vec<Value>>(en.clone()).unwrap(), "test");
        assert_eq!(extract(&v), vec!["飞牛库", "番剧"], "③ data 形态 后前端必须取到两者");
        // ④ {list:[]}
        let mut v = json!({"list": [{"title": "飞牛库"}]});
        super::merge_libs(&mut v, serde_json::from_value::<Vec<Value>>(en.clone()).unwrap(), "test");
        assert_eq!(extract(&v), vec!["飞牛库", "番剧"], "④ list 形态 后前端必须取到两者");

        // 反例：旧前端写法（只认裸数组）在 ③④ 下必然丢掉全部 —— 锁住「不能退回旧写法」
        let old_frontend = |raw: &Value| -> Vec<String> {
            match raw.as_array() {
                Some(a) => a.iter().filter_map(|x| x.get("title").and_then(|t| t.as_str()).map(|s| s.to_string())).collect(),
                None => Vec::new(), // ← 旧写法的病根
            }
        };
        let v = json!({"data": [{"title": "飞牛库"}, {"title": "番剧"}]});
        assert!(old_frontend(&v).is_empty(), "旧写法确实会丢掉全部（这就是原 bug）");
        assert_eq!(extract(&v).len(), 2, "新写法必须能取到");
    }
}
