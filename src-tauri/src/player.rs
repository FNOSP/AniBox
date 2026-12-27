//! 统一播放启动封装（mpv / 本机 PotPlayer）门面入口。
//!
//! 按职责拆分为四个子模块：
//! - `detect`     —— 路径探测/校验、HttpHeaders、PotPlayer 参数构建、进程停播与主窗显隐
//! - `mpv_launch` —— 统一 `launch` 入口与 mpv 启动/会话复用管线
//! - `quality`    —— 清晰度/多版本后台推送与 `switch_quality` 转码切换
//! - `potplayer`  —— PotPlayer 启动、进度轮询 watcher、整季面板追加与本地 HTTP Relay

pub mod detect;
pub mod mpv_launch;
pub mod potplayer;
pub mod quality;

pub use detect::{
    detect_mpv_local_path, detect_potplayer_path, resolve_player, stop_all, stop_potplayer,
    validate_mpv_local_path, validate_potplayer_path, HttpHeaders,
};
pub use mpv_launch::launch;
pub use potplayer::{
    panel_append_order, potplayer_generation, relay_register, relay_url_named_ext,
    sanitize_display_name, schedule_potplayer_panel_append, RelayTarget,
};
pub use quality::{spawn_push_qualities, spawn_push_versions, switch_quality};

/// 当前播放的 NAS 条目删除上下文（仅 Windows 本地 mpv 的 KP_DEL 功能使用）。
#[derive(Clone, Debug, serde::Serialize, serde::Deserialize)]
pub struct DeleteContext {
    pub guid: String,
    #[serde(default)]
    pub media_guid: String,
    #[serde(default)]
    pub title: String,
}

tokio::task_local! {
    static DELETE_CTX: Option<DeleteContext>;
}

/// 在指定删除上下文内执行播放启动；其它调用方不设置上下文时保持 None。
pub async fn with_delete_context<F>(ctx: Option<DeleteContext>, fut: F) -> Result<(), String>
where
    F: std::future::Future<Output = Result<(), String>>,
{
    DELETE_CTX.scope(ctx, fut).await
}

pub(crate) fn current_delete_context() -> Option<DeleteContext> {
    DELETE_CTX.try_with(|c| c.clone()).ok().flatten()
}

#[cfg(test)]
use detect::{
    build_potplayer_args, format_seek, looks_like_hls, should_seek, RELAY_PORT,
};
#[cfg(test)]
use mpv_launch::reuse_load_commands;
#[cfg(test)]
use potplayer::*;

#[cfg(test)]
mod tests;
