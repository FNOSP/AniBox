//! AniBox —— 自绘 UI + 直调飞牛 API + mpv 双层窗口内嵌。
//! 命令面向前端：配置 / 登录 / 媒体库 / 播放控制。

mod ai_title;
mod anilist;
mod anime_ids;
mod animeko_source;
mod access_code;
mod authx;
mod secret_vault;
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
// 桌面端 MPV 字幕调节持久化配置模型与校验
mod subtitle_config;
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

// ── 分层解耦模块 ──
mod app_state;
mod commands;
mod window_visual;

pub use app_state::AppState;
pub(crate) use commands::media::DETAIL_TTL_SECS;
pub use commands::settings::open_browser_window;
#[cfg(target_os = "windows")]
pub use window_visual::winvisual;

use commands::auth::{check_session, login, logout, probe_session};
#[cfg(test)]
use commands::auth::{
    check_login_cooldown, clear_login_cooldown, friendly_login_error, has_fnos_session,
    login_cooldown_key, pw_fingerprint, record_login_cooldown,
};
use commands::media::{
    delete_media_item, delete_play_record, get_carousel_items, get_continue_watching,
    get_edit_detail, get_episodes, get_favorites, get_item_detail, get_item_files, get_items,
    get_items_global, get_media_libs, get_media_sum, get_media_versions, get_my_rating,
    get_seasons, get_watch_history, get_watch_report, match_library_works, mdb_tags_get,
    record_watch_session, refresh_item, report_watch_progress, save_edit_detail, scrap_rescrap,
    scrap_search, scrap_unscrap, search_items, set_my_rating,
};
#[cfg(test)]
use commands::media::{item_list_page_size, merge_libs, should_load_more};
use commands::playback::{
    apply_quality_switch, apply_version_switch, lat_trace, mpv_input, mpv_integrated_cancel,
    mpv_next_episode, mpv_playlist_info, mpv_prev_episode, mpv_seek, mpv_set_rate,
    mpv_set_ui_fullscreen, mpv_set_volume, mpv_toggle_pause, play_item, player_source, player_stop,
};
#[cfg(test)]
use commands::playback::{
    build_playlist_m3u, build_skip_metadata, build_skip_metadata_with_mal, natural_cmp,
    pick_live_channel, play_secs_from_play_info, playlist_episode_title, strip_ext, PlaylistEntry,
};
use commands::settings::{
    cache_clear, cache_set_limit, cache_stats, detect_mpv_local, detect_potplayer, get_config,
    get_launch_page, get_settings, open_path, save_config, set_autostart, set_settings,
    shader_settings_get, shader_settings_set, shader_switch_toggle, subtitle_settings_get,
    subtitle_settings_reset, subtitle_settings_set, test_danmu_api, validate_mpv_local_path,
    validate_potplayer_path,
};
use window_visual::{
    dev_log, get_window_visual_caps, install_tray, resolve_close, set_acrylic_tint,
    show_main_window,
};

use tauri::{Emitter, Manager};

pub fn run() {
    // 保活非敏感的密封舱注入验收标记（不含任何密钥字符），供打包器二进制核验
    let _ = secret_vault::seal_tag();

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
                subtitle_settings_get,
                subtitle_settings_set,
                subtitle_settings_reset,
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
        let src = include_str!("commands/settings.rs");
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
        let t30 = t0 + std::time::Duration::from_secs(crate::commands::auth::LOGIN_COOLDOWN_SECS);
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
        assert_eq!(crate::commands::media::DETAIL_LIST_TTL_SECS, 600, "集数刷新节奏：10 分钟一刷");
        assert!(
            crate::commands::media::DETAIL_LIST_TTL_SECS * 1000 < crate::commands::media::DETAIL_TTL_SECS,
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

