//! JAV 媒体库门面入口：番号识别、存储索引、多站刮削与 Tauri 命令。
//! 子模块按职责拆至 jav_library/{detect,store,scrape,commands,tests}.rs。

mod commands;
mod detect;
mod scrape;
mod store;
#[cfg(test)]
mod tests;

pub use commands::*;
pub use store::{ingest_scan, split_candidates, JavCandidate};
