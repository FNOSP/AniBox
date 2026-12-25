//! mpv 独立进程会话与 IPC 控制门面入口。
//! 子模块按职责拆至 mpv/{ipc,window,session,tests}.rs。

mod ipc;
mod session;
mod window;
#[cfg(test)]
mod tests;

pub use ipc::{observed_properties, MpvSession};
pub use window::{
    http_header_args_extra, normalize_http_headers_extra, vertical_estimate_geometry,
};
