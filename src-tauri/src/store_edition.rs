//! Microsoft Store 商店纯净版与 MSIX 只读安装环境适配模块。
//!
//! 职责单一、集中管理两件事：
//! 1. **商店版特性门控**（`--features store`）：
//!    - 屏蔽应用内自更新与前端热补丁（统一经由 Microsoft Store 更新）
//!    - 剥离内置第三方在线资源源（在线资源 webrs / 短剧 / IPTV / TVBox / 资源搜索）
//!    - 完整保留核心私有云、JavHub 与多云盘功能（飞牛影视 / Emby / WebDAV / 多云盘 / JavHub）
//! 2. **MSIX / 只读安装目录适配**：
//!    - MSIX 安装于 `C:\Program Files\WindowsApps\...`，运行期目录严格只读；
//!    - 本模块检测只读安装环境并把随包 `portable_config` 增量同步到可写的
//!      `<app_data_dir>/mpv-portable-config`，同时保留用户写入的 `script-opts` 配置。

use serde_json::{json, Value};
use std::path::{Path, PathBuf};
use tauri::{AppHandle, Manager};

/// 编译期商店版开关（由 Cargo feature `store` 决定）。
pub const IS_STORE_EDITION: bool = cfg!(feature = "store");

/// 商店版应用展示名（与 Partner Center 预约名称对齐）。
pub const STORE_DISPLAY_NAME: &str = "AniBox Player";

/// 可写 mpv 配置目录名（位于 `app_data_dir` 下）。
const WRITABLE_MPV_CONFIG_DIR: &str = "mpv-portable-config";

/// 同步指纹文件名（位于可写 mpv 配置根目录）。
const SYNC_STAMP_FILE: &str = ".anibox-mpv-sync-stamp";

/// 主窗口（配置里首个设了 `additionalBrowserArgs` 的窗口）的浏览器参数。
/// 从 `webrs_webview` 抽离为公共函数，保证商店版裁掉 `webrs_webview` 后 `fnid` 与 `open_browser_window` 仍复用同一实现。
pub(crate) fn main_window_browser_args(app: &AppHandle) -> Option<String> {
    app.config()
        .app
        .windows
        .iter()
        .find_map(|w| w.additional_browser_args.clone())
}

/// 返回商店纯净版能力清单，供前端启动时查询与校验。
#[tauri::command]
pub fn get_store_edition() -> Value {
    edition_capabilities(IS_STORE_EDITION)
}

/// 纯函数：根据是否商店版构造能力标志（便于单测）。
pub fn edition_capabilities(is_store: bool) -> Value {
    json!({
        "isStoreEdition": is_store,
        "displayName": if is_store { STORE_DISPLAY_NAME } else { "AniBox" },
        "allowSelfUpdate": !is_store,
        "allowJavHub": true,
        "allowAdult": !is_store,
        "allowThirdPartySources": !is_store,
        "allowNetdisk": true,
        "allowRegistryAutostart": !is_store,
    })
}

/// 判定给定路径是否位于 Windows MSIX 只读包目录（`WindowsApps`）下。
pub fn is_windows_apps_path(path: &Path) -> bool {
    path.components().any(|c| {
        c.as_os_str()
            .to_string_lossy()
            .eq_ignore_ascii_case("WindowsApps")
    })
}

/// 判定当前进程是否处于 MSIX 打包环境（基于可执行文件路径判断，零外部依赖）。
pub fn is_msix_runtime() -> bool {
    std::env::current_exe()
        .map(|p| is_windows_apps_path(&p))
        .unwrap_or(false)
}

/// 探测目录是否可写：尝试创建并立刻删除临时探针文件。
pub fn is_dir_writable(dir: &Path) -> bool {
    if !dir.is_dir() {
        return false;
    }
    let probe = dir.join(format!(".anibox-write-probe-{}", std::process::id()));
    match std::fs::OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .open(&probe)
    {
        Ok(_) => {
            let _ = std::fs::remove_file(&probe);
            true
        }
        Err(_) => false,
    }
}

/// Windows 下是否需要把随包 `portable_config` 同步到可写 `app_data_dir`。
///
/// 触发条件（任一满足）：
/// 1. 编译期启用了 `store` feature；
/// 2. 当前进程运行在 `WindowsApps`（MSIX 包目录，严格只读）；
/// 3. 随包 `portable_config` 目录不可写（例如以标准用户安装在 `Program Files` 下）。
pub fn should_use_writable_mpv_config(bundled_portable_dir: &Path) -> bool {
    IS_STORE_EDITION || is_msix_runtime() || !is_dir_writable(bundled_portable_dir)
}

/// 返回可写 mpv 配置目录路径（`<app_data_dir>/mpv-portable-config`）。
pub fn writable_mpv_config_dir(app: &AppHandle) -> Option<PathBuf> {
    app.path()
        .app_data_dir()
        .ok()
        .map(|d| d.join(WRITABLE_MPV_CONFIG_DIR))
}

/// 如果当前环境需要只读隔离且随包配置存在，返回已就绪的可写 mpv 配置目录。
pub fn active_writable_mpv_config_dir(app: &AppHandle, bundled_dir: &Path) -> Option<PathBuf> {
    if !should_use_writable_mpv_config(bundled_dir) {
        return None;
    }
    writable_mpv_config_dir(app)
}

/// 判定可写 mpv 配置目录是否真正就绪（不能仅看目录存在：同步中途失败会留下空壳目录）。
pub fn is_writable_mpv_config_ready(dst: &Path) -> bool {
    dst.is_dir() && dst.join("mpv.conf").is_file()
}

/// 启动 `mpv.exe` 时是否需要显式传入 `--config-dir=<path>`。
///
/// 只有在启用可写 mpv 配置目录且该目录已就绪（含 `mpv.conf`）时返回 `Some(path)`；
/// 普通可写安装目录仍沿用 mpv 同目录自动发现 `portable_config` 的原行为。
#[cfg(target_os = "windows")]
pub fn mpv_config_dir_arg(app: &AppHandle) -> Option<PathBuf> {
    let bundled = crate::config::bundled_mpv_portable_config_dir(app)?;
    if !should_use_writable_mpv_config(&bundled) {
        return None;
    }
    let dst = writable_mpv_config_dir(app)?;
    if !is_writable_mpv_config_ready(&dst) {
        let _ = sync_readonly_mpv_config(&bundled, &dst);
    }
    if is_writable_mpv_config_ready(&dst) {
        Some(dst)
    } else {
        None
    }
}

#[cfg(not(target_os = "windows"))]
pub fn mpv_config_dir_arg(_app: &AppHandle) -> Option<PathBuf> {
    None
}

/// 计算随包只读 `portable_config` 的轻量指纹（版本号 + 文件数 + 总字节数），用于增量跳过。
fn compute_dir_stamp(src: &Path) -> String {
    fn walk_stats(dir: &Path, count: &mut u64, bytes: &mut u64) {
        let Ok(rd) = std::fs::read_dir(dir) else {
            return;
        };
        for ent in rd.flatten() {
            let p = ent.path();
            if p.is_dir() {
                walk_stats(&p, count, bytes);
            } else if let Ok(meta) = ent.metadata() {
                *count += 1;
                *bytes += meta.len();
            }
        }
    }
    let mut count = 0u64;
    let mut bytes = 0u64;
    walk_stats(src, &mut count, &mut bytes);
    format!("v={}|n={}|b={}", env!("CARGO_PKG_VERSION"), count, bytes)
}

/// 以普通文件流方式拷贝单个文件（不走 Win32 `CopyFileExW`）。
///
/// 为什么不用 `std::fs::copy`：Microsoft Store / MSIX 安装包位于 `WindowsApps` 目录，
/// 其中的文件常带有 NTFS EFS / AppX 加密属性与只读位。`std::fs::copy` 底层调用 `CopyFileExW`
/// 时会尝试把加密属性一并复制到目标路径，在家庭版 / 未启用 EFS / 跨盘复制（如 `D:\WindowsApps`
/// → `C:\Users\...\AppData\Roaming`）时会触发 `ERROR_ENCRYPTION_FAILED (os error 6000)`，
/// 导致整棵 `mpv-portable-config` 同步中断、mpv 丢失 `mpv.conf` 与全部脚本。
/// 改用普通流式读写仅复制文件内容，不继承源文件的加密与只读属性。
fn copy_file_plain(src: &Path, dst: &Path) -> std::io::Result<u64> {
    if let Ok(meta) = std::fs::metadata(dst) {
        let mut perms = meta.permissions();
        if perms.readonly() {
            perms.set_readonly(false);
            let _ = std::fs::set_permissions(dst, perms);
        }
    }
    let mut reader = std::fs::File::open(src)?;
    let mut writer = std::fs::File::create(dst)?;
    std::io::copy(&mut reader, &mut writer)
}

/// 判断目标 `modernz.conf` 是否属于会阻断呼出底栏导航条与顶栏关闭 `✗` 的历史老配置
/// （例如旧版 `deadzonesize=1.0` 仅贴底生效、`windowcontrols_independent=yes` 顶底分离）。
fn is_legacy_blocking_modernz_conf(dst: &Path) -> bool {
    let Ok(text) = std::fs::read_to_string(dst) else {
        return false;
    };
    for raw in text.lines() {
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if let Some((k, v)) = line.split_once('=') {
            let key = k.trim();
            let val = v.trim();
            if key == "deadzonesize" && val.parse::<f64>().map(|n| n > 0.25).unwrap_or(false) {
                return true;
            }
            if key == "windowcontrols_independent" && val.eq_ignore_ascii_case("yes") {
                return true;
            }
            if (key == "window_controls" || key == "showwindowed" || key == "showfullscreen")
                && val.eq_ignore_ascii_case("no")
            {
                return true;
            }
        }
    }
    false
}

/// 递归同步随包 `portable_config` 到可写目录。
///
/// 策略（兼顾升级更新与用户配置保留）：
/// - `script-opts/` 下的 `.conf` 文件：**默认仅补缺失，不覆盖已有**（保留用户 RTX/弹幕/插帧选项）；
///   但 `modernz.conf` 若检测到历史阻塞性配置（如 `deadzonesize=1.0` / `windowcontrols_independent=yes`）
///   或 `anibox_skin.conf` 偏离锁定皮肤，则自动迁移覆盖；
/// - 其它随包资产（`mpv.conf`、`input.conf`、`scripts/`、`script-modules/`、`script-assets/`、`shaders/`、`fonts/`）：
///   **随版本覆盖更新**，确保 MSIX 升级后新版脚本与着色器立即生效。
fn sync_tree(src: &Path, dst: &Path, preserve_existing: bool) -> Result<(), String> {
    std::fs::create_dir_all(dst)
        .map_err(|e| format!("创建可写 mpv 配置目录失败（{}）: {e}", dst.display()))?;
    let rd = std::fs::read_dir(src)
        .map_err(|e| format!("读取随包 mpv 配置目录失败（{}）: {e}", src.display()))?;
    for ent in rd.flatten() {
        let name = ent.file_name();
        let name_str = name.to_string_lossy();
        let sp = ent.path();
        let dp = dst.join(&name);
        let is_script_opts = name_str.eq_ignore_ascii_case("script-opts");
        if sp.is_dir() {
            sync_tree(&sp, &dp, preserve_existing || is_script_opts)?;
        } else if sp.is_file() {
            if preserve_existing && dp.exists() {
                let force_migrate = (name_str.eq_ignore_ascii_case("modernz.conf")
                    && is_legacy_blocking_modernz_conf(&dp))
                    || name_str.eq_ignore_ascii_case("anibox_skin.conf");
                if !force_migrate {
                    continue;
                }
            }
            if let Some(parent) = dp.parent() {
                let _ = std::fs::create_dir_all(parent);
            }
            copy_file_plain(&sp, &dp).map_err(|e| {
                format!(
                    "同步 mpv 配置文件失败（{} -> {}）: {e}",
                    sp.display(),
                    dp.display()
                )
            })?;
        }
    }
    Ok(())
}

/// 把只读随包 `portable_config` 增量同步到可写目录。
///
/// 返回 `Ok(true)` 表示本次执行了同步；`Ok(false)` 表示指纹未变直接跳过。
pub fn sync_readonly_mpv_config(src: &Path, dst: &Path) -> Result<bool, String> {
    if !src.is_dir() {
        return Ok(false);
    }
    let stamp = compute_dir_stamp(src);
    let stamp_file = dst.join(SYNC_STAMP_FILE);
    if is_writable_mpv_config_ready(dst) {
        if let Ok(prev) = std::fs::read_to_string(&stamp_file) {
            if prev.trim() == stamp {
                return Ok(false);
            }
        }
    }
    sync_tree(src, dst, false)?;
    let _ = std::fs::write(&stamp_file, format!("{stamp}\n"));
    Ok(true)
}

/// 启动时按需确保可写 mpv 配置目录完成同步（失败仅打日志，不阻断启动）。
pub fn ensure_writable_mpv_config(app: &AppHandle, bundled_dir: &Path) {
    if !should_use_writable_mpv_config(bundled_dir) {
        return;
    }
    let Some(dst) = writable_mpv_config_dir(app) else {
        return;
    };
    match sync_readonly_mpv_config(bundled_dir, &dst) {
        Ok(true) => crate::libmpv::trace(&format!(
            "[store/msix] 已同步 mpv 可写配置目录 -> {}",
            dst.display()
        )),
        Ok(false) => crate::libmpv::trace(&format!(
            "[store/msix] mpv 可写配置目录已是最新 -> {}",
            dst.display()
        )),
        Err(e) => crate::libmpv::trace(&format!("[store/msix] 同步 mpv 可写配置目录失败: {e}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn edition_capabilities_match_store_rules() {
        let store = edition_capabilities(true);
        assert_eq!(store["isStoreEdition"], true);
        assert_eq!(store["displayName"], "AniBox Player");
        assert_eq!(store["allowSelfUpdate"], false);
        assert_eq!(store["allowJavHub"], true, "商店版必须保留 JavHub 能力");
        assert_eq!(store["allowAdult"], false);
        assert_eq!(store["allowThirdPartySources"], false);
        assert_eq!(store["allowNetdisk"], true, "商店版必须保留网盘能力");
        assert_eq!(store["allowRegistryAutostart"], false);

        let full = edition_capabilities(false);
        assert_eq!(full["isStoreEdition"], false);
        assert_eq!(full["allowSelfUpdate"], true);
        assert_eq!(full["allowJavHub"], true);
        assert_eq!(full["allowAdult"], true);
        assert_eq!(full["allowThirdPartySources"], true);
        assert_eq!(full["allowNetdisk"], true);
    }

    #[test]
    fn windows_apps_path_detection_is_case_insensitive() {
        assert!(is_windows_apps_path(Path::new(
            r"C:\Program Files\WindowsApps\AniBox.Player_4.6.0.0_x64__abc\anibox.exe"
        )));
        assert!(is_windows_apps_path(Path::new(
            r"C:\Program Files\windowsapps\pkg\anibox.exe"
        )));
        assert!(!is_windows_apps_path(Path::new(
            r"C:\Users\demo\AppData\Local\AniBox\anibox.exe"
        )));
    }

    #[test]
    fn sync_readonly_mpv_config_updates_scripts_and_preserves_user_script_opts() {
        let base = std::env::temp_dir().join(format!(
            "anibox-store-sync-test-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&base);
        let src = base.join("src");
        let dst = base.join("dst");

        std::fs::create_dir_all(src.join("scripts")).unwrap();
        std::fs::create_dir_all(src.join("script-opts")).unwrap();
        std::fs::write(src.join("mpv.conf"), "vo=gpu-next\n").unwrap();
        std::fs::write(src.join("scripts/main.lua"), "-- v1\n").unwrap();
        std::fs::write(src.join("script-opts/fntv_rtx.conf"), "vsr=no\n").unwrap();

        // 首次同步：执行复制
        assert_eq!(sync_readonly_mpv_config(&src, &dst).unwrap(), true);
        assert_eq!(
            std::fs::read_to_string(dst.join("scripts/main.lua")).unwrap(),
            "-- v1\n"
        );
        assert_eq!(
            std::fs::read_to_string(dst.join("script-opts/fntv_rtx.conf")).unwrap(),
            "vsr=no\n"
        );

        // 二次同步（源未变）：跳过
        assert_eq!(sync_readonly_mpv_config(&src, &dst).unwrap(), false);

        // 模拟用户改了 script-opts，且随包脚本升级为 v2
        std::fs::write(dst.join("script-opts/fntv_rtx.conf"), "vsr=yes\nhdr=yes\n").unwrap();
        std::fs::write(src.join("scripts/main.lua"), "-- v2 upgraded script\n").unwrap();

        // 再次同步：脚本更新为 v2，用户 script-opts 完整保留
        assert_eq!(sync_readonly_mpv_config(&src, &dst).unwrap(), true);
        assert_eq!(
            std::fs::read_to_string(dst.join("scripts/main.lua")).unwrap(),
            "-- v2 upgraded script\n"
        );
        assert_eq!(
            std::fs::read_to_string(dst.join("script-opts/fntv_rtx.conf")).unwrap(),
            "vsr=yes\nhdr=yes\n"
        );

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn sync_recovers_from_partial_empty_dir_and_clears_readonly_target() {
        let base = std::env::temp_dir().join(format!(
            "anibox-store-sync-recover-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&base);
        let src = base.join("src");
        let dst = base.join("dst");

        std::fs::create_dir_all(src.join("fonts")).unwrap();
        std::fs::write(src.join("mpv.conf"), "hwdec=auto\n").unwrap();
        std::fs::write(src.join("fonts/test.ttc"), b"font-bytes-v2").unwrap();

        // 模拟历史同步中断留下的空壳目录（有目录和只读残片，但缺少 mpv.conf）
        std::fs::create_dir_all(dst.join("fonts")).unwrap();
        let ro_file = dst.join("fonts/test.ttc");
        std::fs::write(&ro_file, b"old-readonly").unwrap();
        let mut perms = std::fs::metadata(&ro_file).unwrap().permissions();
        perms.set_readonly(true);
        std::fs::set_permissions(&ro_file, perms).unwrap();

        assert!(!is_writable_mpv_config_ready(&dst));
        assert_eq!(sync_readonly_mpv_config(&src, &dst).unwrap(), true);
        assert!(is_writable_mpv_config_ready(&dst));
        assert_eq!(std::fs::read(&ro_file).unwrap(), b"font-bytes-v2");
        assert!(!std::fs::metadata(&ro_file).unwrap().permissions().readonly());

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn sync_migrates_legacy_blocking_modernz_conf_but_keeps_other_opts() {
        let base = std::env::temp_dir().join(format!(
            "anibox-store-sync-modernz-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&base);
        let src = base.join("src");
        let dst = base.join("dst");

        std::fs::create_dir_all(src.join("script-opts")).unwrap();
        std::fs::create_dir_all(dst.join("script-opts")).unwrap();
        std::fs::write(src.join("mpv.conf"), "border=no\n").unwrap();
        std::fs::write(
            src.join("script-opts/modernz.conf"),
            "deadzonesize=0.0\nwindowcontrols_independent=no\n",
        )
        .unwrap();
        std::fs::write(src.join("script-opts/fntv_rtx.conf"), "vsr=no\n").unwrap();

        // 目标已有老版本阻塞配置 + 用户自定 RTX 配置
        std::fs::write(dst.join("mpv.conf"), "border=no\n").unwrap();
        std::fs::write(
            dst.join("script-opts/modernz.conf"),
            "deadzonesize=1.0\nwindowcontrols_independent=yes\n",
        )
        .unwrap();
        std::fs::write(dst.join("script-opts/fntv_rtx.conf"), "vsr=yes\n").unwrap();

        assert_eq!(sync_readonly_mpv_config(&src, &dst).unwrap(), true);
        let migrated = std::fs::read_to_string(dst.join("script-opts/modernz.conf")).unwrap();
        assert!(migrated.contains("deadzonesize=0.0"));
        assert!(migrated.contains("windowcontrols_independent=no"));
        // 其它用户 script-opts 原样保留
        assert_eq!(
            std::fs::read_to_string(dst.join("script-opts/fntv_rtx.conf")).unwrap(),
            "vsr=yes\n"
        );

        let _ = std::fs::remove_dir_all(&base);
    }
}
