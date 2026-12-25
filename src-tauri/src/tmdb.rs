//! TMDB 门面入口（默认全线走自建镜像站，限流/不可用自动降级直连）。
//!
//! 按职责拆分为三个子模块：
//! - `client`    —— 镜像/直连 HTTP 客户端、429 分类退避、日期算术与语言路径构造
//! - `normalize` —— 飞牛锚点解析、标题相似度匹配与详情/演职员/人物/发现页归一化
//! - `commands`  —— 全部 Tauri 命令与播映排期查询

mod client;
pub mod commands;
mod normalize;

pub(crate) use client::{classify_429, today_ymd, MirrorGet, Throttle429};
pub use commands::*;

#[cfg(test)]
use client::*;
#[cfg(test)]
use normalize::*;

#[cfg(test)]
mod tests;
