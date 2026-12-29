//! 配置读写、缓存管理、应用设置、着色器配置、播放器探测、开机自启与诊断路径命令层（从 lib.rs 拆出）。

#[cfg(not(feature = "store"))]
use crate::iptv;
use crate::{
    config, danmaku_shim, disk_cache, gamepad, libmpv, mpv_integrated, mpv_profile, player,
    shader_config, store_edition, subtitle_config, AppState,
};
use config::Config;
use serde_json::{json, Value};
use tauri::{AppHandle, State};

// ───────────────────────── 配置 ─────────────────────────

/// [lc-1785] 内置浏览器窗口（可见 WebView）：打开外部注册/管理页（首个使用方：
/// OpenSubtitles Api-Key 注册）。同 label 单例复用——已开则导航到新 URL 并前置。
/// · additionalBrowserArgs 与主窗完全一致（0x8007139F 对齐红线，见 webrs_webview.rs）；
/// · 外部页面不经 IPC，capability 无需放行；关闭由用户自理（随 App 退出销毁）。
#[tauri::command]
pub async fn open_browser_window(app: AppHandle, url: String, title: String) -> Result<(), String> {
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
pub async fn get_config(state: State<'_, AppState>) -> Result<Config, String> {
    Ok(state.config.read().await.clone())
}

#[tauri::command]
pub async fn save_config(app: AppHandle, state: State<'_, AppState>, config: Config) -> Result<(), String> {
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
pub async fn test_danmu_api(_app: AppHandle, url: String) -> Result<String, String> {
    let base = url.trim().trim_end_matches('/');
    if base.is_empty() {
        return Err("已移除内置 Node.js danmu_api，请填写自建弹幕接口地址（留空时自动使用纯 Rust 的 B 站、腾讯、爱奇艺、弹弹play 弹幕）".into());
    }
    if !base.starts_with("http://") && !base.starts_with("https://") {
        return Err("地址需以 http:// 或 https:// 开头".into());
    }
    let api = format!("{base}/api/v2/search/anime?keyword=%E6%B5%8B%E8%AF%95");
    static TEST_CLIENT: std::sync::OnceLock<reqwest::Client> = std::sync::OnceLock::new();
    let client = TEST_CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .timeout(std::time::Duration::from_secs(12))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    });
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


// ───────────────────────── 缓存（图片/数据落盘） ─────────────────────────

/// 缓存统计：占用字节 / 条目数 / 上限(MB) / 目录。设置面板「缓存」一栏的三个要素之二。
#[tauri::command]
pub async fn cache_stats() -> Result<Value, String> {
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
pub async fn cache_set_limit(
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
pub async fn cache_clear() -> Result<Value, String> {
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
pub async fn get_settings(app: AppHandle, state: State<'_, AppState>) -> Result<Value, String> {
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
pub async fn set_settings(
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
pub async fn shader_settings_get(app: AppHandle) -> Result<Value, String> {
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
pub async fn shader_switch_toggle(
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
pub async fn shader_settings_set(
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

// ───────────────────────── MPV 字幕样式与调节持久化 ─────────────────────────
// 与 mpv 侧 scripts/anibox_subtitle.lua 共用 %APPDATA%\com.anibox.app\anibox-subtitle.json；
// 保存后若 mpv 正在播放，通过 IPC 发送 reload-config 即时生效（含 ASS 每样式 Margin 重算）。

fn subtitle_conf_path(app: &AppHandle) -> Option<std::path::PathBuf> {
    use tauri::Manager;
    app.path()
        .app_data_dir()
        .ok()
        .map(|d| d.join(subtitle_config::SUBTITLE_CONFIG_FILE))
}

#[tauri::command]
pub async fn subtitle_settings_get(app: AppHandle) -> Result<Value, String> {
    let cfg = subtitle_conf_path(&app)
        .and_then(|p| std::fs::read_to_string(p).ok())
        .map(|text| subtitle_config::SubtitleStyleConfig::from_json_str(&text))
        .unwrap_or_default();
    serde_json::to_value(cfg).map_err(|e| format!("读取字幕配置失败: {e}"))
}

#[tauri::command]
pub async fn subtitle_settings_set(
    state: State<'_, AppState>,
    app: AppHandle,
    config: subtitle_config::SubtitleStyleConfig,
) -> Result<Value, String> {
    let clean = config.sanitized();
    let body = clean.to_json_pretty()?;
    let p = subtitle_conf_path(&app).ok_or("拿不到 app_data_dir")?;
    if let Some(d) = p.parent() {
        std::fs::create_dir_all(d).map_err(|e| format!("建目录失败: {e}"))?;
    }
    std::fs::write(&p, body).map_err(|e| format!("写字幕配置失败: {e}"))?;
    let mut applied = false;
    let session = state.mpv.lock().await.clone();
    if let Some(m) = session {
        applied = m
            .command(json!([
                "script-message-to",
                "anibox_subtitle",
                "reload-config"
            ]))
            .await
            .is_ok();
    }
    Ok(json!({ "config": clean, "applied": applied }))
}

#[tauri::command]
pub async fn subtitle_settings_reset(
    state: State<'_, AppState>,
    app: AppHandle,
) -> Result<Value, String> {
    subtitle_settings_set(state, app, subtitle_config::SubtitleStyleConfig::default()).await
}

// [lc-2015] set_picture_preset 已删除：设置页与播放器菜单两处「画面预设」入口均已移除，
// 着色器/超分/补帧各走自己的入口（fntv_shader preset / fntv-superres-set /
// fntv-interp-engine），无需一键编排层。

#[tauri::command]
pub async fn detect_mpv_local() -> Result<Value, String> {
    Ok(json!({ "path": player::detect_mpv_local_path().unwrap_or_default() }))
}

/// [lc-1798] 校验本机 mpv 路径（valid=false 不抛错，前端即时提示）。
#[tauri::command]
pub async fn validate_mpv_local_path(path: String) -> Result<Value, String> {
    match player::validate_mpv_local_path(&path) {
        Ok(resolved) => Ok(json!({ "valid": true, "resolved": resolved })),
        Err(_) => Ok(json!({ "valid": false, "resolved": "" })),
    }
}

#[tauri::command]
pub async fn detect_potplayer() -> Result<Value, String> {
    Ok(json!({ "path": player::detect_potplayer_path().unwrap_or_default() }))
}

/// [player] 校验用户选择的 PotPlayer 路径：返回 `{ valid, resolved }`。
/// 不合法时 valid=false 且 resolved 为空（不抛错，方便前端即时提示）。
#[tauri::command]
pub async fn validate_potplayer_path(path: String) -> Result<Value, String> {
    match player::validate_potplayer_path(&path) {
        Ok(resolved) => Ok(json!({ "valid": true, "resolved": resolved })),
        Err(_) => Ok(json!({ "valid": false, "resolved": "" })),
    }
}

/// [lc-1434] 启动页：**登录成功后、首页数据加载前**被调用（前端路由据此决定落点）。
/// 独立成一条命令而不是复用 get_settings：它要能被"最小可用"地调用，
/// 不依赖前端已把整份设置读回来（登录流程早期就用到）。
#[tauri::command]
pub async fn get_launch_page(state: State<'_, AppState>) -> Result<String, String> {
    Ok(state.config.read().await.launch_page.clone())
}

/// [lc-1436] 开机自启：Windows 走 HKCU\...\Run 注册表（**不引入 auto-launch crate**：
/// 一行注册表键就是它的全部实现，多一个依赖只为省 20 行不值）。
/// 值 = 当前 exe 全路径（`current_exe`）——dev 下是 target/debug 里的 exe，
/// 自启后指向开发构建属预期（用户从 dev 开的自启，就该由 dev 的 exe 承担）。
#[tauri::command]
pub async fn set_autostart(enabled: bool) -> Result<(), String> {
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
pub async fn open_path(app: AppHandle, kind: String) -> Result<(), String> {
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
