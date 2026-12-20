//! 内置 Node.js `danmu_api` 模块（已全量剔除）。
//!
//! 桌面端弹幕已全面转化为纯 Rust 实现，不再启动任何 Node.js 子进程。
//! 留空自建源地址时自动走纯 Rust 的 B 站 + 腾讯 + 爱奇艺 + 弹弹play 链路。

use std::process::Child;
use tauri::AppHandle;

#[allow(dead_code)]
pub const BUILTIN_PORT: u16 = 22352;
#[allow(dead_code)]
pub const BUILTIN_PROXY_PORT: u16 = 22353;
#[allow(dead_code)]
pub const BUILTIN_TOKEN: &str = "anibox-local";

#[allow(dead_code)]
pub fn base() -> String {
    String::new()
}

#[allow(dead_code)]
pub async fn ensure(
    _app: &AppHandle,
    holder: &tokio::sync::Mutex<Option<Child>>,
) -> Result<(), String> {
    if let Some(mut c) = holder.lock().await.take() {
        let _ = c.kill();
    }
    Err("已移除内置 Node.js danmu_api，请填写自建弹幕接口地址（留空时自动使用纯 Rust 的 B 站 / 腾讯 / 爱奇艺 / 弹弹play）".into())
}

#[allow(dead_code)]
pub fn spawn_warmup(_app: AppHandle) {}

#[allow(dead_code)]
pub fn spawn_reconfigure(_app: AppHandle) {}
