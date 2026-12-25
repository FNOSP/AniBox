//! Bangumi 门面入口：镜像/直连客户端、标题匹配引擎与 Tauri 命令。
//! 子模块按职责拆至 bgm/{client,matching,commands,tests}.rs。

mod client;
mod commands;
mod matching;
#[cfg(test)]
mod tests;

pub(crate) use client::mirror_call_authed;
pub use commands::*;
pub(crate) use matching::{norm, title_sim, year_score};
