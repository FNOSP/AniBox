//! 构建脚本：注入飞牛 fnOS 影视客户端的签名材料（公开客户端凭据，**不入库**）。
//!
//! 来源文件：`<repo>/secrets/fn-authx.local`（被 `.gitignore` 忽略；示例见同目录
//! `fn-authx.local.example`）。解析后以 `cargo:rustc-env` 注入编译期环境变量
//! `ANIBOX_FN_AUTHX_KEY` / `ANIBOX_FN_AUTHX_SECRET`，运行时由
//! `authx.rs` / `danmaku_shim.rs` 通过 `option_env!` 读取。
//!
//! 文件缺失或字段为空时**不中断构建**，只打印 `cargo:warning`：相关功能（NAS 字幕
//! 搜索/下载等需要飞牛网关签名的接口）降级为「不带 Authx 头」，请求照常发出。

use std::path::{Path, PathBuf};

/// 允许在 local 文件里出现的键名 → 目标编译期环境变量名。
const KEYS: &[(&str, &str)] = &[
    ("KEY", "ANIBOX_FN_AUTHX_KEY"),
    ("ANIBOX_FN_AUTHX_KEY", "ANIBOX_FN_AUTHX_KEY"),
    ("SECRET", "ANIBOX_FN_AUTHX_SECRET"),
    ("ANIBOX_FN_AUTHX_SECRET", "ANIBOX_FN_AUTHX_SECRET"),
];

/// [lc-2616] 网盘**开放平台**应用凭据的（源键名 → 目标环境变量名）。
///
/// [lc-2624] 必须是**全局**常量：`parse()` 要用它判断某行是否属于网盘凭据，
/// 而 `emit_cloud_app_credentials()` 要用它遍历。曾经这个表只定义在后者内部，
/// 导致 `parse()` 匹配到的是上面那份飞牛 authx 的 `KEYS` —— 网盘六个键
/// 一个都匹配不上，于是永远「未注入」。
const CLOUD_APP_KEYS: &[(&str, &str)] = &[
    ("DRIVE115_CLIENT_ID", "ANIBOX_115_CLIENT_ID"),
    ("DRIVE115_CLIENT_SECRET", "ANIBOX_115_CLIENT_SECRET"),
    ("BAIDU_APP_ID", "ANIBOX_BAIDU_APP_ID"),
    ("BAIDU_APP_SECRET", "ANIBOX_BAIDU_APP_SECRET"),
    ("CLOUD123_CLIENT_ID", "ANIBOX_123_CLIENT_ID"),
    ("CLOUD123_CLIENT_SECRET", "ANIBOX_123_CLIENT_SECRET"),
];

fn main() {
    emit_authx_materials();
    emit_opensub_key();
    emit_cloud_app_credentials();
    emit_common_controls_dependency();
    emit_build_epoch();
    tauri_build::build()
}

/// [lc-2635] 注入**本次构建的 UNIX 秒**（`cargo:rustc-env=ANIBOX_BUILD_EPOCH`）。
///
/// 语义（别改成"运行时取当前时间"）：取的是 build script 执行时刻 = 这个二进制被编译
/// 出来的时间。cargo 只在 build.rs 自身或它声明的 rerun-if-changed 变化时才重跑本脚本，
/// 所以增量构建下它保持不变 —— 这正是「安装包构建时间」应有的行为。
/// 若在运行时取 `now()`，显示的会是「打开设置页的时刻」，毫无意义。
///
/// **只注入 UTC 秒，不在这里做时区换算**：build 脚本做 Windows 时区 FFI 风险高、
/// 且项目里已有验证过的本地方案（`history.rs` 的 `SystemTimeToTzSpecificLocalTime`）。
/// 换算放到运行时，见 `update::app_info`。
fn emit_build_epoch() {
    let secs = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    println!("cargo:rustc-env=ANIBOX_BUILD_EPOCH={secs}");
}

/// [lc-2616] 注入网盘**开放平台**应用凭据（115 / 百度 / 123）。
///
/// 为什么需要：网页扫码通道 2024 后风控收紧（出码正常、扫码确认也成功，但换不到凭据）。
/// 官方通道（115 `open/authDeviceCode`、百度 `openapi.baidu.com/oauth/2.0`、
/// 123 `open-api.123pan.com/api/v1/oauth2`）**必须带自建应用的 client_id** ——
/// 实测空 client_id 直接回 `{"code":40140106,"message":"App ID 无效"}`。
///
/// 来源：`<repo>/secrets/cloud-apps.local`（gitignore 覆盖），`KEY=value` 每行一项：
///
/// ```text
/// DRIVE115_CLIENT_ID=...
/// DRIVE115_CLIENT_SECRET=...
/// BAIDU_APP_ID=...
/// BAIDU_APP_SECRET=...
/// CLOUD123_CLIENT_ID=...
/// CLOUD123_CLIENT_SECRET=...
/// ```
///
/// 缺失时**不中断构建**，只 warn：对应网盘的登录会明确提示「需配置应用凭据」，
/// 阿里（内置桌面 client）与夸克不受影响。
fn emit_cloud_app_credentials() {
    let manifest = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap_or_default());
    let repo_root = manifest.parent().map(Path::to_path_buf).unwrap_or(manifest);
    let file = repo_root.join("secrets").join("cloud-apps.local");
    if file.is_file() {
        println!("cargo:rerun-if-changed={}", file.display());
    }
    let parsed = std::fs::read_to_string(&file).ok().map(|b| parse(&b));
    let mut missing: Vec<&str> = Vec::new();
    for (src_key, env_key) in CLOUD_APP_KEYS {
        // 文件 → 构建进程环境变量（同名）→ 空
        let from_file = parsed.as_ref().and_then(|m| {
            m.iter()
                .find(|(k, _)| k == src_key)
                .map(|(_, v)| v.clone())
        });
        let value = from_file
            .or_else(|| std::env::var(env_key).ok())
            .map(|v| v.trim().to_string())
            .filter(|v| !v.is_empty());
        match value {
            Some(v) => println!("cargo:rustc-env={env_key}={v}"),
            None => missing.push(src_key),
        }
    }
    if !missing.is_empty() {
        println!(
            "cargo:warning=未注入网盘开放平台凭据 {:?}（secrets/cloud-apps.local 缺失或缺该字段）：\
             对应网盘将无法登录（阿里/夸克不受影响）",
            missing
        );
    }
}

/// [lc-1749] 给链接器补 Common-Controls v6 清单依赖（Windows/MSVC）。
///
/// 背景：正式 `anibox.exe` 的清单由 tauri_build 经 winres 嵌入（含
/// Microsoft.Windows.Common-Controls v6，tray-icon/muda 引入的 `TaskDialogIndirect`
/// 等导入需要它）。但 **lib 单测可执行文件没有清单** —— 一旦（因代码引用或链接器
/// GC 的边际变化）测试二进制引用到那些导入，加载器解析到 comctl32 v5.82，找不到
/// `TaskDialogIndirect`，进程直接以 `STATUS_ENTRYPOINT_NOT_FOUND (0xc0000139)` 退出，
/// `cargo test --lib` 整体跑不起来，且换个写法又"自愈"，极难定位。
/// 链接器会把该依赖并入清单（对正式 exe 是与 winres 嵌入清单的同名去重合并，不改变行为）。
fn emit_common_controls_dependency() {
    let target_os = std::env::var("CARGO_CFG_TARGET_OS").unwrap_or_default();
    let target_env = std::env::var("CARGO_CFG_TARGET_ENV").unwrap_or_default();
    if target_os != "windows" || target_env != "msvc" {
        return;
    }
    println!(
        "cargo:rustc-link-arg=/MANIFESTDEPENDENCY:type='win32' \
         name='Microsoft.Windows.Common-Controls' version='6.0.0.0' \
         publicKeyToken='6595b64144ccf1df' language='*' processorArchitecture='*'"
    );
}

fn emit_authx_materials() {
    let manifest = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap_or_default());
    // src-tauri/ → 仓库根
    let repo_root = manifest.parent().map(Path::to_path_buf).unwrap_or(manifest);
    let secrets_dir = repo_root.join("secrets");
    let file = secrets_dir.join("fn-authx.local");

    // 只在路径存在时声明 rerun-if-changed（不存在的路径会导致每次构建都重跑脚本）。
    if secrets_dir.is_dir() {
        println!("cargo:rerun-if-changed={}", secrets_dir.display());
    }
    if file.is_file() {
        println!("cargo:rerun-if-changed={}", file.display());
    }

    let parsed = std::fs::read_to_string(&file).ok().map(|body| parse(&body));

    let mut emitted = 0usize;
    for env_name in ["ANIBOX_FN_AUTHX_KEY", "ANIBOX_FN_AUTHX_SECRET"] {
        let value = parsed
            .as_ref()
            .and_then(|m| m.iter().find(|(k, _)| k == env_name).map(|(_, v)| v.clone()))
            .map(|v| v.trim().to_string())
            .filter(|v| !v.is_empty())
            // 文件缺失时的兜底：构建进程环境变量（便于 `set ANIBOX_FN_AUTHX_KEY=... && 打包.cmd`）
            .or_else(|| {
                std::env::var(env_name)
                    .ok()
                    .map(|v| v.trim().to_string())
                    .filter(|v| !v.is_empty())
            });
        match value {
            Some(v) => {
                println!("cargo:rustc-env={env_name}={v}");
                emitted += 1;
            }
            None => println!(
                "cargo:warning=未注入 {env_name}（secrets/fn-authx.local 缺失或缺该字段）：\
                 飞牛签名相关功能（NAS 字幕搜索/下载）将降级为未签名请求"
            ),
        }
    }

    if emitted == 0 {
        println!(
            "cargo:warning=未注入飞牛签名材料（secrets/fn-authx.local 不存在或为空），\
             相关功能将不可用；配置方法见 docs/SECURITY-notes.md"
        );
    }
}

/// [lc-1784] OpenSubtitles 内置共享 Api-Key（可选功能，缺失不致命）。
/// 来源：`<repo>/secrets/opensubtitles.local`（**单行裸 key**，gitignore 覆盖；示例见
/// `opensubtitles.local.example`）。注入 `ANIBOX_OPENSUB_KEY` 供
/// subtitle_sources::BUILTIN_OPENSUB_KEY 编译期常量使用。
/// 官方口径（forum.opensubtitles.com t/8038）：应用内置消费级 key 是预期模式（一应用一 key）；
/// 匿名下载配额按 **IP + key** 计（每用户每天 ~5 次下载），不随用户数挤兑。
/// 注册注意：key 设置里必须开启「允许匿名下载」，否则 /download 一律 401。
fn emit_opensub_key() {
    let manifest = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap_or_default());
    let repo_root = manifest.parent().map(Path::to_path_buf).unwrap_or(manifest);
    let file = repo_root.join("secrets").join("opensubtitles.local");
    if file.is_file() {
        println!("cargo:rerun-if-changed={}", file.display());
    }
    let value = std::fs::read_to_string(&file)
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or_else(|| {
            std::env::var("ANIBOX_OPENSUB_KEY")
                .ok()
                .map(|v| v.trim().to_string())
                .filter(|v| !v.is_empty())
        });
    match value {
        Some(v) => println!("cargo:rustc-env=ANIBOX_OPENSUB_KEY={v}"),
        None => println!(
            "cargo:warning=未注入 ANIBOX_OPENSUB_KEY（secrets/opensubtitles.local 缺失）：\
             OpenSubtitles 字幕源将不可用（可选功能，其余源不受影响）"
        ),
    }
}

/// 解析 `KEY=value` 行；忽略空行与 `#` 注释；值两侧引号会被去掉。
///
/// 返回 **(源键名, 值)** —— 必须用源键名（`BAIDU_APP_ID`），不能换成目标环境变量名
/// （`ANIBOX_BAIDU_APP_ID`）：两个调用方都按源键名从结果里查。
///
/// ## 这个函数是两处共用的，别再收窄它
///
/// · `emit_authx_materials()`（飞牛签名）读 `secrets/fn-authx.local`，
///   查的是 `ANIBOX_FN_AUTHX_KEY` / `ANIBOX_FN_AUTHX_SECRET` 以及短名 `KEY` / `SECRET`；
/// · `emit_cloud_app_credentials()`（网盘开放平台）读 `secrets/cloud-apps.local`，
///   查的是 `BAIDU_APP_ID` 等六个源键名。
///
/// [lc-2624] 曾经把这里收窄成「只认网盘键」，结果飞牛的 `KEY=` / `SECRET=` 被整行过滤，
/// 构建日志刷屏「未注入飞牛签名材料」—— **收窄本函数会静默打断另一条注入链路**。
/// 所以这里放行两张表的并集；具体某个文件用不用得到某个键，由调用方自己判断。
fn parse(body: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    for raw in body.lines() {
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let Some((k, v)) = line.split_once('=') else {
            continue;
        };
        let k = k.trim();
        let known = KEYS.iter().chain(CLOUD_APP_KEYS.iter()).any(|(name, _)| name.eq_ignore_ascii_case(k));
        if known {
            let v = v.trim().trim_matches('"').trim_matches('\'').trim();
            out.push((k.to_string(), v.to_string()));
        }
    }
    out
}
