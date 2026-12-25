//! 播放域 Tauri 命令入口（按播单解析/跳过元数据、起播/热切换、mpv 遥控三子模块分层）。

pub mod controls;
pub mod launch;
pub mod playlist;

pub use controls::*;
pub use launch::*;
#[cfg(test)]
pub(crate) use playlist::*;
