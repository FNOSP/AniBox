//! Windows DWM 窗口视觉能力（亚克力底板、圆角、去边框）与系统托盘/主窗唤起。
//!
//! 从 `lib.rs` 抽离，让主入口专注模块装配与生命周期编排。

use crate::{libmpv, mpv_integrated, AppState};
use tauri::{AppHandle, Manager, State};

/// [lc-2151] 唤出主窗口：托盘左键 / 托盘「显示主窗口」/ 重复启动的第二实例，三处共用。
pub fn show_main_window(app: &AppHandle) {
    // 一体播放期托盘/单实例唤起：直接把正在播放的 mpv 窗拉回前台，不把隐藏主窗叠出来串层
    if mpv_integrated::focus_active_player() {
        return;
    }
    mpv_integrated::bring_main_to_front(app);
}

/// [lc-1435] 系统托盘：左键点击显示主窗口；右键菜单「显示主窗口 / 退出」。
pub fn install_tray(app: &AppHandle) -> Result<(), Box<dyn std::error::Error>> {
    use tauri::menu::{Menu, MenuItem};
    use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};

    let show_i = MenuItem::with_id(app, "show", "显示主窗口", true, None::<&str>)?;
    let quit_i = MenuItem::with_id(app, "quit", "退出", true, None::<&str>)?;
    let menu = Menu::with_items(app, &[&show_i, &quit_i])?;

    let mut builder = TrayIconBuilder::with_id("main-tray")
        .menu(&menu)
        // 左键单击不弹菜单（Windows 习惯：左键=显示窗口，右键=菜单）
        .show_menu_on_left_click(false)
        .on_menu_event(|app, ev| match ev.id().as_ref() {
            "show" => show_main_window(app),
            "quit" => {
                libmpv::trace("[lc-1435] 托盘菜单 → 退出");
                app.exit(0);
            }
            _ => {}
        })
        .on_tray_icon_event(|tray, ev| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = ev
            {
                show_main_window(tray.app_handle());
            }
        });
    if let Some(icon) = app.default_window_icon().cloned() {
        builder = builder.icon(icon);
    }
    builder.build(app)?;
    libmpv::trace("[lc-1435] 系统托盘已创建");
    Ok(())
}

#[cfg(target_os = "windows")]
pub mod winvisual {
    /// SWCA 会重新启用 DWM 边框（且边框跟随 SetWindowRgn 圆角轮廓 → 圆角外白线），必须在其后关掉
    pub fn disable_dwm_border(hwnd: isize) {
        use windows_sys::Win32::Graphics::Dwm::DwmSetWindowAttribute;
        let color_none: u32 = 0xFFFF_FFFE; // DWMWA_COLOR_NONE
        unsafe {
            DwmSetWindowAttribute(
                hwnd as _,
                34, // DWMWA_BORDER_COLOR
                &color_none as *const u32 as *const core::ffi::c_void,
                4,
            );
        }
    }

    /// DWM 系统亚克力底板（DWMSBT_TRANSIENTWINDOW）：DWM 原生绘制、无 SWCA 的 1px 白边；
    /// 明暗由 DWMWA_USE_IMMERSIVE_DARK_MODE 跟随应用主题。
    /// 返回是否成功启用（Win10 / Win11 21H2 不支持属性 38 时返回 false）。
    pub fn set_backdrop(hwnd: isize, dark: bool) -> bool {
        use windows_sys::Win32::Graphics::Dwm::DwmSetWindowAttribute;
        let hr = unsafe {
            let dark_flag: u32 = if dark { 1 } else { 0 };
            DwmSetWindowAttribute(
                hwnd as _,
                20, // DWMWA_USE_IMMERSIVE_DARK_MODE
                &dark_flag as *const u32 as *const core::ffi::c_void,
                4,
            );
            let backdrop: u32 = 3; // DWMSBT_TRANSIENTWINDOW（亚克力）
            DwmSetWindowAttribute(
                hwnd as _,
                38, // DWMWA_SYSTEMBACKDROP_TYPE
                &backdrop as *const u32 as *const core::ffi::c_void,
                4,
            )
        };
        disable_dwm_border(hwnd);
        hr == 0
    }

    /// DWM 系统圆角（DWMWCP_ROUND）：抗锯齿完美、自动跟随窗口尺寸；
    /// 返回是否成功启用（Win10 不支持属性 33 时返回 false，前端据此回退 CSS 圆角）。
    pub fn set_system_round_corner(hwnd: isize) -> bool {
        use windows_sys::Win32::Graphics::Dwm::DwmSetWindowAttribute;
        let pref: u32 = 2; // DWMWCP_ROUND
        let hr = unsafe {
            DwmSetWindowAttribute(
                hwnd as _,
                33, // DWMWA_WINDOW_CORNER_PREFERENCE
                &pref as *const u32 as *const core::ffi::c_void,
                4,
            )
        };
        disable_dwm_border(hwnd);
        hr == 0
    }

    pub fn hwnd_isize(win: &tauri::Window) -> Option<isize> {
        win.hwnd().ok().map(|h| h.0 as isize)
    }

    pub fn hwnd_isize_wv(win: &tauri::WebviewWindow) -> Option<isize> {
        win.hwnd().ok().map(|h| h.0 as isize)
    }
}

/// dev 诊断：eval 进来的 JS 用它把观测写回诊断日志（可视验证/自动化反馈通道）
#[tauri::command]
pub fn dev_log(msg: String) {
    libmpv::trace(&format!("JS: {}", msg));
}

#[tauri::command]
pub fn get_window_visual_caps(state: State<'_, AppState>) -> serde_json::Value {
    use std::sync::atomic::Ordering;
    serde_json::json!({
        "systemRoundCorner": state.win_system_round_corner.load(Ordering::Relaxed),
        "systemBackdrop": state.win_system_backdrop.load(Ordering::Relaxed),
    })
}

#[tauri::command]
pub fn set_acrylic_tint(
    window: tauri::Window,
    state: State<'_, AppState>,
    light: bool,
) -> Result<(), String> {
    *state.last_light.lock().unwrap_or_else(|e| e.into_inner()) = Some(light);
    #[cfg(target_os = "windows")]
    {
        use std::sync::atomic::Ordering;
        use winvisual::{hwnd_isize, set_backdrop};
        let no_acrylic = std::env::var("FNTV_NO_ACRYLIC").ok().as_deref() == Some("1");
        if !no_acrylic {
            if let Some(hwnd) = hwnd_isize(&window) {
                let ok = set_backdrop(hwnd, !light);
                state.win_system_backdrop.store(ok, Ordering::Relaxed);
            }
        }
    }
    #[cfg(not(target_os = "windows"))]
    let _ = (window, light);
    Ok(())
}

/// [lc-1435] 关闭询问的回答：exit 走 app.exit(0)，hide 隐藏到托盘。
#[tauri::command]
pub async fn resolve_close(app: AppHandle, action: String) -> Result<(), String> {
    match action.as_str() {
        "exit" => {
            libmpv::trace("[lc-1435] 用户选择退出程序");
            app.exit(0);
            Ok(())
        }
        "hide" => {
            if let Some(w) = app.get_webview_window("main") {
                let _ = w.hide();
                mpv_integrated::set_main_webview_visible(&w, false);
            }
            libmpv::trace("[lc-1435] 用户选择最小化到托盘");
            Ok(())
        }
        other => Err(format!("未知的关闭动作：{other}（只允许 exit/hide）")),
    }
}
