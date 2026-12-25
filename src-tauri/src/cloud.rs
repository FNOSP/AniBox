//! [lc-1810] 多云盘资源库统一调度门面入口。
//!
//! 按职责拆分为三个子模块：
//! - `core`  —— 本地凭据仓、复用 HTTP 客户端、CookieJar、时间解析与二维码/设备码编码
//! - `auth`  —— 厂商状态清单、Cookie 登录、登出与各厂商扫码启动/轮询命令
//! - `media` —— 统一目录浏览、阿里 token 续期、播放直链解析/续签、起播与改名命令

pub mod auth;
pub mod core;
pub mod media;

pub use auth::*;
pub use core::*;
pub use media::*;

#[cfg(test)]
mod tests;
