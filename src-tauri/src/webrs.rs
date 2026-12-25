//! [lc-1500] 在线资源源（Kazumi 规则 / 苹果CMS 采集源兼容）门面入口。
//!
//! 按职责拆分为五个子模块：
//! - `rules`   —— 规则 JSON 模型、内置种子、目录加载、Cookie 与收割缓存
//! - `xpath`   —— XPath 子集解析/求值引擎与 JSONPath 提取
//! - `search`  —— 单源/多源并发搜索、线路选集解析与规则增删
//! - `catalog` —— Kazumi 在线规则目录与苹果CMS 在线采集源目录安装/更新
//! - `sniff`   —— 直链提取、WebView 嗅探、反爬人机验证与播放启动

pub mod catalog;
pub mod rules;
pub mod search;
pub mod sniff;
mod xpath;

pub use catalog::*;
pub use rules::*;
pub use search::*;
pub use sniff::*;

#[cfg(test)]
use xpath::*;

#[cfg(test)]
mod tests;
