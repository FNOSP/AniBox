//! 更新模块门面入口：全量更新（自建下载器 + NSIS）与前端资源热补丁覆盖层。
//!
//! 按职责拆分为四个子模块：
//! - `version`  —— 契约结构体、版本比较、安全路径校验、平台架构映射与源竞速
//! - `source`   —— CNB / 自建镜像 / 官网 API / GitHub 清单拉取与复用 HTTP 连接池
//! - `overlay`  —— `fntvweb` 自定义协议覆盖层、启动初始化与热补丁命令
//! - `download` —— 应用信息、更新检测、源探测、断点续传下载与安装拉起命令

pub mod download;
pub mod overlay;
mod source;
pub mod version;

pub use download::*;
pub use overlay::*;
pub use version::*;

#[cfg(test)]
use source::*;

#[cfg(test)]
mod tests;
