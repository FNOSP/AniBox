//! 桌面端 Tauri 命令分层模块（按业务域解耦，取代原先 6900+ 行的单文件 lib.rs）。
//!
//! - `auth`     —— 飞牛登录 / 登出 / 会话恢复 / 运行期探针 / 自动重登
//! - `media`    —— 媒体库 / 条目分页 / 详情 / 季集 / 观影历史 / 收藏 / 搜索 / 元数据编辑
//! - `playback` —— 播放启动 / 选集 M3U / 跳过元数据 / 清晰度与版本切换 / mpv 遥控
//! - `settings` —— 配置读写 / 缓存统计清理 / 应用设置白名单 / 着色器 / 播放器探测 / 自启 / 诊断路径

pub mod auth;
pub mod media;
pub mod playback;
pub mod settings;
