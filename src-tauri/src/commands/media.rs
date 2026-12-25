//! 媒体域 Tauri 命令入口（按媒体库、详情/元数据、观影记录/收藏三子模块分层）。

/// 详情页条目的落盘 TTL：**30 天**。
pub(crate) const DETAIL_TTL_SECS: u64 = 30 * 24 * 3600;
/// 季/集列表的落盘 TTL：**10 分钟**。
pub(crate) const DETAIL_LIST_TTL_SECS: u64 = 10 * 60;

pub mod detail;
pub mod history_fav;
pub mod library;

pub use detail::*;
pub use history_fav::*;
pub use library::*;
