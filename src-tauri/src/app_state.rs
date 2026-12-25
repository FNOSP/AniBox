//! 桌面端全局运行时状态（由 Tauri `manage()` 持有）。
//!
//! 从 `lib.rs` 抽离，作为所有命令模块与后台服务的共享状态基座，避免与命令实现和入口引导强耦合。

use crate::config::Config;
use crate::mpv;
use std::sync::Arc;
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
