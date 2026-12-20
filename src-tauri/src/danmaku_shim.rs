//! 弹幕服务守护：给 MPV 的 `uosc_danmaku` Lua 脚本提供 `127.0.0.1:22347` 的纯 Rust HTTP 端点。
//!
//! 已全量剔除 Node.js 子进程：本模块仅负责推导 `uosc_danmaku` 脚本目录、
//! 启动/停止纯 Rust 弹幕服务（`crate::danmaku::server`）、同步 Lua 闸门与配置桥。

use std::path::{Path, PathBuf};

pub const SHIM_PORT: u16 = 22347;

fn port_ready(port: u16) -> bool {
    std::net::TcpStream::connect(("127.0.0.1", port)).is_ok()
}

/// 由 mpv 路径推导 uosc_danmaku 脚本目录：<mpv 目录>/portable_config/scripts/uosc_danmaku
pub fn script_dir_from_mpv(mpv_path: &str) -> Option<PathBuf> {
    let exe = Path::new(mpv_path);
    if let Some(dir) = exe.parent() {
        let cand = dir.join("portable_config").join("scripts").join("uosc_danmaku");
        if cand.join("bili_danmaku.js").is_file() || cand.is_dir() {
            return Some(cand);
        }
        let cand2 = dir.join("scripts").join("uosc_danmaku");
        if cand2.join("bili_danmaku.js").is_file() || cand2.is_dir() {
            return Some(cand2);
        }
    }
    #[cfg(not(target_os = "windows"))]
    {
        if let Some(home) = std::env::var_os("HOME") {
            let cand = PathBuf::from(home)
                .join(".config")
                .join("mpv")
                .join("scripts")
                .join("uosc_danmaku");
            if cand.join("bili_danmaku.js").is_file() || cand.is_dir() {
                return Some(cand);
            }
        }
    }
    None
}

/// 确保纯 Rust 弹幕服务已监听 `127.0.0.1:22347`（幂等，不再拉起任何 Node.js 进程）。
pub async fn ensure(
    mpv_path: &str,
    holder: &tokio::sync::Mutex<Option<std::process::Child>>,
    _engine: &str,
) -> Result<(), String> {
    // 清理可能遗留的旧子进程句柄
    if let Some(mut c) = holder.lock().await.take() {
        let _ = c.kill();
    }
    let dir = script_dir_from_mpv(mpv_path);
    crate::danmaku::start_engine(dir)?;
    if port_ready(SHIM_PORT) {
        return Ok(());
    }
    for _ in 0..20 {
        if port_ready(SHIM_PORT) {
            return Ok(());
        }
        tokio::time::sleep(std::time::Duration::from_millis(50)).await;
    }
    Err(format!("纯 Rust 弹幕服务启动超时（127.0.0.1:{SHIM_PORT} 未监听）"))
}

/// [lc-1561] 同步「自建弹幕接口」开关到 uosc_danmaku 的 script-opts（Lua 侧闸门）。
///
/// 为什么需要：Lua 的自动补源判断是 `options.auto_load_extra or options.danmu_api_enabled`
/// （main.lua:909/972、apis/dandanplay.lua:368/466）。用户若关掉「B站弹幕搜索」而只开自建源，
/// 没有这个键 Lua 根本不会去请求本地 shim —— 自建源就永远不会被问到。
///
/// ⚠️ **绝不把服务地址写进 conf**（对齐主仓库 lc-1104）：portable_config 是 git 跟踪、
/// 随安装包分发的目录，写进去等于把用户的内网地址（含 TOKEN 路径）摊到工作区与发布目录。
/// 地址只留在应用自己的 config.json；Lua 侧也零读取（真正发请求的是 Node 客户端）。
/// 未启用或地址为空 → **删键**（options.lua 默认 false ⇒ 完全走内置 B站 链路）。
pub fn sync_lua_gate(mpv_path: &str, enabled: bool, base: &str) {
    let Some(script_dir) = script_dir_from_mpv(mpv_path) else {
        return;
    };
    // script-opts 与 scripts 同级
    let Some(portable) = script_dir.parent().and_then(|p| p.parent()) else {
        return;
    };
    sync_lua_gate_in_dir(portable, enabled, base);
}

/// 在指定的 `portable_config` 目录下同步自建弹幕源 Lua 闸门（优先使用可写目录，兼容 MSIX 只读安装）。
pub fn sync_lua_gate_in_dir(portable: &Path, enabled: bool, base: &str) {
    let conf_dir = portable.join("script-opts");
    let target = conf_dir.join("uosc_danmaku.conf");

    let on = enabled && !base.trim().is_empty();
    let mut lines: Vec<String> = std::fs::read_to_string(&target)
        .map(|s| s.lines().map(|l| l.to_string()).collect())
        .unwrap_or_default();
    // 清掉历史行（含地址行：老版本可能写过，升级后自动消失）
    lines.retain(|l| {
        let t = l.trim_start();
        !t.starts_with("danmu_api_enabled=")
            && !t.starts_with("danmu_api_base=")
            && !t.starts_with("# 自建弹幕接口")
    });
    while lines.last().map(|l| l.trim().is_empty()).unwrap_or(false) {
        lines.pop();
    }
    if on {
        lines.push("# 自建弹幕接口（danmu_api）：由应用设置面板控制，作为弹幕优选源；未命中自动降级内置B站弹幕".into());
        lines.push("danmu_api_enabled=yes".into());
    }
    if std::fs::create_dir_all(&conf_dir).is_err() {
        return;
    }
    let mut body = lines.join("\n");
    body.push('\n');
    if let Err(e) = std::fs::write(&target, body) {
        crate::libmpv::trace(&format!("[danmaku-shim] 写自建源闸门失败: {e}"));
    }
}

/// 优先向可写 `mpv_portable_config_dir(app)` 同步闸门，缺失时回落按 `mpv_path` 推导。
pub fn sync_lua_gate_for_app(app: &tauri::AppHandle, mpv_path: &str, enabled: bool, base: &str) {
    if let Some(portable) = crate::config::mpv_portable_config_dir(app) {
        sync_lua_gate_in_dir(&portable, enabled, base);
        return;
    }
    sync_lua_gate(mpv_path, enabled, base);
}

/// 应用启动时后台预热（用户首次播放时 shim 已就绪，省一次冷启动等待）。
pub fn spawn_warmup(app: tauri::AppHandle) {
    tauri::async_runtime::spawn(async move {
        use tauri::Manager;
        let st = app.state::<crate::AppState>();
        let (mpv_path, engine) = {
            let cfg = st.config.read().await;
            (
                cfg.mpv_path.clone(),
                crate::danmaku::resolve_engine(&cfg).to_string(),
            )
        };
        if let Err(e) = ensure(&mpv_path, &st.danmaku_child, &engine).await {
            crate::libmpv::trace(&format!("[danmaku-shim] 预热失败（不影响本地播放）: {e}"));
        }
    });
}

/// 引擎重配（已全面转为纯 Rust，仅重启本地 HTTP 服务以刷新脚本目录）。
#[allow(dead_code)]
pub fn spawn_reconfigure(app: tauri::AppHandle) {
    tauri::async_runtime::spawn(async move {
        use tauri::Manager;
        let st = app.state::<crate::AppState>();
        let mpv_path = st.config.read().await.mpv_path.clone();
        if let Some(mut c) = st.danmaku_child.lock().await.take() {
            let _ = c.kill();
        }
        crate::danmaku::stop_engine();
        tokio::time::sleep(std::time::Duration::from_millis(200)).await;
        if let Err(e) = ensure(&mpv_path, &st.danmaku_child, "rust").await {
            crate::libmpv::trace(&format!("[danmaku-shim] 服务重启失败: {e}"));
        }
    });
}

/// 把设置面板的自建弹幕接口配置写入 `%TEMP%/anibox-danmu-config.json`（供 Rust 弹幕服务与 Lua 读取）。
pub fn write_danmu_config(cfg: &crate::config::Config) -> Result<(), String> {
    let path = std::env::temp_dir().join("anibox-danmu-config.json");
    let bases = crate::danmaku::effective_bases(cfg);
    let base = crate::danmaku::effective_base(cfg);
    let ready = cfg.danmu_api_enabled && !bases.is_empty();
    let payload = serde_json::json!({
        "enabled": cfg.danmu_api_enabled,
        "userConfigured": ready,
        "selfHostedReady": ready,
        "multiAggregate": cfg.danmu_multi_aggregate,
        "multiPlatforms": cfg.danmu_multi_platforms,
        "multiMaxCount": cfg.danmu_multi_max_count,
        "base": base,
        "bases": bases,
        "tencentEnabled": cfg.danmu_tencent_enabled,
        "iqiyiEnabled": cfg.danmu_iqiyi_enabled,
        "youkuEnabled": cfg.danmu_youku_enabled,
        "server": cfg.server,
        "token": cfg.token,
    });
    std::fs::write(
        &path,
        serde_json::to_string_pretty(&payload).map_err(|e| e.to_string())?,
    )
    .map_err(|e| format!("写自建源配置失败: {e}"))?;
    Ok(())
}

/// [lc-1561] 把本次播放的条目元信息写给 Node 侧：自建源的「系列级匹配记忆」需要季 guid
/// （原项目 `resolveSeriesKey` 要再发一次 play/info HTTP 才拿到；我们在 play_item 里已经
/// 解析过响应，直传更省一次往返）。
///
/// [danmaku-diagnose] 追加 `title/season/episode`：设置面板的「诊断」需要当前播放上下文
/// （番名/季/集）作为默认测试关键词。Node 侧只读 guid 字段，新增字段对其无影响。
pub fn write_play_meta(
    episode_guid: &str,
    parent_guid: &str,
    title: &str,
    season: i64,
    episode: i64,
    media_type: &str,
) {
    let path = std::env::temp_dir().join("anibox-play-meta.json");
    let payload = serde_json::json!({
        "episodeGuid": episode_guid,
        "parentGuid": parent_guid,
        "title": title,
        "season": season,
        "episode": episode,
        "mediaType": media_type,
    });
    if let Ok(s) = serde_json::to_string_pretty(&payload) {
        let _ = std::fs::write(&path, s);
    }
}


