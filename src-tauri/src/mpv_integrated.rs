//! 软件内一体播放窗口引擎门面入口。
//! 子模块按职责拆至 mpv_integrated/{geometry,lifecycle,win32,tests}.rs。

mod geometry;
mod lifecycle;
#[cfg(target_os = "windows")]
mod win32;
#[cfg(test)]
mod tests;

pub use geometry::{
    apply_startup_16_9_geometry, compute_play_rect, mpv_startup_args, set_main_webview_visible,
    WindowSnapshot,
};
pub use lifecycle::{
    abort_enter, begin_enter, bring_main_to_front, clear_stale_session, exit_to_main,
    focus_active_player, has_session, hide_main_with_transition, is_active, notify_file_loaded,
    on_mpv_died, reset_and_stop_hook, restore_hidden_main_with_transition, set_fullscreen,
    spawn_pre_cloak, spawn_reveal,
};
