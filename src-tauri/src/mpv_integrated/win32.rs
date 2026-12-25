//! Windows 平台 Win32/DWM/WinEventHook 一体播放底层操作。

use super::geometry::{compute_play_rect, state_cell, RestoreTarget, WinRect, WindowSnapshot};
use windows_sys::Win32::Foundation::{BOOL, HWND, LPARAM, RECT};
use windows_sys::Win32::Graphics::Dwm::DwmSetWindowAttribute;
use windows_sys::Win32::Graphics::Gdi::{
    CreateRoundRectRgn, DeleteObject, GetMonitorInfoW, MonitorFromWindow, SetWindowRgn,
    MONITORINFO, MONITOR_DEFAULTTONEAREST,
};
use windows_sys::Win32::System::Threading::{AttachThreadInput, GetCurrentThreadId};
use windows_sys::Win32::UI::Accessibility::{SetWinEventHook, UnhookWinEvent, HWINEVENTHOOK};
use windows_sys::Win32::UI::HiDpi::GetDpiForWindow;
use windows_sys::Win32::UI::Input::KeyboardAndMouse::{SetActiveWindow, SetFocus};
use windows_sys::Win32::UI::WindowsAndMessaging::{
    AllowSetForegroundWindow, BringWindowToTop, EnumWindows, GetClassNameW,
    GetForegroundWindow, GetMessageW, GetWindowPlacement, GetWindowRect,
    GetWindowThreadProcessId, IsIconic, IsWindow, IsWindowVisible, IsZoomed,
    PostThreadMessageW, SetForegroundWindow, SetWindowPlacement, SetWindowPos, ShowWindow,
    ASFW_ANY, EVENT_OBJECT_LOCATIONCHANGE, HWND_NOTOPMOST, HWND_TOP, HWND_TOPMOST, MSG,
    OBJID_WINDOW, SWP_NOACTIVATE, SWP_NOMOVE, SWP_NOSIZE, SWP_NOZORDER, SWP_SHOWWINDOW,
    SW_HIDE, SW_RESTORE, SW_SHOW, SW_SHOWMAXIMIZED, SW_SHOWNORMAL, WINDOWPLACEMENT,
    WINEVENT_OUTOFCONTEXT, WINEVENT_SKIPOWNPROCESS, WM_QUIT,
};

const DWMWA_TRANSITIONS_FORCEDISABLED: u32 = 3;
const DWMWA_CLOAK: u32 = 13;
const DWMWA_USE_IMMERSIVE_DARK_MODE: u32 = 20;
/// 无边框 mpv 普通窗口态圆角半径（CSS 像素，按实时显示器 DPI 换算物理像素）。
/// 对齐主窗 `.app-shell` 的 10px 圆角弧度，切换时四角视觉一致。
const ROUND_RADIUS_CSS_PX: f64 = 10.0;

pub fn is_valid_window(hwnd: isize) -> bool {
    hwnd != 0 && unsafe { IsWindow(hwnd as _) != 0 }
}

pub fn is_window_visible(hwnd: isize) -> bool {
    hwnd != 0 && unsafe { IsWindowVisible(hwnd as _) != 0 }
}

pub fn foreground_hwnd() -> isize {
    unsafe { GetForegroundWindow() as isize }
}

pub fn is_foreground(hwnd: isize) -> bool {
    hwnd != 0 && foreground_hwnd() == hwnd
}

pub fn allow_set_foreground(pid: u32) {
    unsafe {
        let _ = AllowSetForegroundWindow(pid);
    }
}

pub fn is_zoomed(hwnd: isize) -> bool {
    unsafe { IsZoomed(hwnd as _) != 0 }
}

pub fn is_iconic(hwnd: isize) -> bool {
    unsafe { IsIconic(hwnd as _) != 0 }
}

pub fn get_window_rect(hwnd: isize) -> Option<WinRect> {
    let mut rc = RECT {
        left: 0,
        top: 0,
        right: 0,
        bottom: 0,
    };
    if unsafe { GetWindowRect(hwnd as _, &mut rc) } == 0 {
        return None;
    }
    Some(WinRect {
        left: rc.left,
        top: rc.top,
        right: rc.right,
        bottom: rc.bottom,
    })
}

/// 取窗口所在显示器的完整物理分辨率与工作区物理矩形（不含任务栏，支持多屏负坐标）。
pub fn get_monitor_metrics(hwnd: isize) -> Option<((i32, i32), WinRect)> {
    unsafe {
        let hmon = MonitorFromWindow(hwnd as _, MONITOR_DEFAULTTONEAREST);
        if hmon.is_null() {
            return None;
        }
        let mut mi: MONITORINFO = std::mem::zeroed();
        mi.cbSize = std::mem::size_of::<MONITORINFO>() as u32;
        if GetMonitorInfoW(hmon, &mut mi) == 0 {
            return None;
        }
        let mon = mi.rcMonitor;
        let mw = mon.right - mon.left;
        let mh = mon.bottom - mon.top;
        let r = mi.rcWork;
        let wr = WinRect {
            left: r.left,
            top: r.top,
            right: r.right,
            bottom: r.bottom,
        };
        if mw >= 640 && mh >= 360 && wr.is_valid() {
            Some(((mw, mh), wr))
        } else {
            None
        }
    }
}

/// 取窗口所在显示器的工作区物理矩形（不含任务栏，支持多屏负坐标）。
pub fn get_monitor_work_area(hwnd: isize) -> Option<WinRect> {
    get_monitor_metrics(hwnd).map(|(_, wa)| wa)
}

/// 在窗口尚未显示（`visible: false`）时静默设置启动位置与尺寸，不触发显示与焦点抢夺。
pub fn place_hidden_window(hwnd: isize, r: WinRect) {
    unsafe {
        SetWindowPos(
            hwnd as _,
            HWND_TOP,
            r.left,
            r.top,
            r.width(),
            r.height(),
            SWP_NOACTIVATE | SWP_NOZORDER,
        );
    }
}

/// 取窗口非最大化时的普通还原矩形（屏幕工作区坐标）。
pub fn get_normal_rect(hwnd: isize) -> Option<WinRect> {
    let mut wp: WINDOWPLACEMENT = unsafe { std::mem::zeroed() };
    wp.length = std::mem::size_of::<WINDOWPLACEMENT>() as u32;
    if unsafe { GetWindowPlacement(hwnd as _, &mut wp) } == 0 {
        return None;
    }
    let r = wp.rcNormalPosition;
    let wr = WinRect {
        left: r.left,
        top: r.top,
        right: r.right,
        bottom: r.bottom,
    };
    if wr.is_valid() {
        Some(wr)
    } else {
        None
    }
}

pub fn set_dwm_transitions_disabled(hwnd: isize, disabled: bool) {
    let val: i32 = if disabled { 1 } else { 0 };
    unsafe {
        DwmSetWindowAttribute(
            hwnd as _,
            DWMWA_TRANSITIONS_FORCEDISABLED,
            &val as *const i32 as *const core::ffi::c_void,
            std::mem::size_of::<i32>() as u32,
        );
    }
}

pub fn set_dwm_cloak(hwnd: isize, cloaked: bool) {
    let val: i32 = if cloaked { 1 } else { 0 };
    unsafe {
        DwmSetWindowAttribute(
            hwnd as _,
            DWMWA_CLOAK,
            &val as *const i32 as *const core::ffi::c_void,
            std::mem::size_of::<i32>() as u32,
        );
    }
}

pub fn set_dwm_dark_mode(hwnd: isize) {
    let val: i32 = 1;
    unsafe {
        DwmSetWindowAttribute(
            hwnd as _,
            DWMWA_USE_IMMERSIVE_DARK_MODE,
            &val as *const i32 as *const core::ffi::c_void,
            std::mem::size_of::<i32>() as u32,
        );
    }
}

/// 同步无边框 mpv 窗口的真圆角裁剪（Win11 DWM 会忽略纯 WS_POPUP 窗口的 DWMWCP_ROUND，
/// 必须由 `CreateRoundRectRgn + SetWindowRgn` 裁出圆角，并同步关 DWM 边框防 1px 白线）。
///
/// - 全屏或最大化态：`SetWindowRgn(hwnd, NULL, TRUE)` 清除裁剪（四角填满 + MPO/HDR 零干扰）。
/// - 普通窗口态：按当前物理尺寸与显示器 DPI 计算圆角，带缓存去重（纯平移拖动 0 次重绘）。
pub fn sync_round_corner(hwnd: isize, force_disable: bool) {
    if !is_valid_window(hwnd) {
        return;
    }
    let disable = force_disable || is_zoomed(hwnd) || is_iconic(hwnd);
    if disable {
        let need_clear = {
            let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            let prev = g.rgn_state;
            g.rgn_state = None;
            prev.is_some()
        };
        if need_clear {
            unsafe {
                SetWindowRgn(hwnd as _, std::ptr::null_mut(), 1);
            }
        }
        return;
    }

    let Some(rc) = get_window_rect(hwnd).filter(|r| r.is_valid()) else {
        return;
    };
    let w = rc.width();
    let h = rc.height();
    let dpi = unsafe { GetDpiForWindow(hwnd as _) };
    let scale = if dpi > 0 { dpi as f64 / 96.0 } else { 1.0 };
    let radius = ((ROUND_RADIUS_CSS_PX * scale).round() as i32).clamp(8, 36);

    let key = (hwnd, w, h, radius);
    let unchanged = {
        let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
        if g.rgn_state == Some(key) {
            true
        } else {
            g.rgn_state = Some(key);
            false
        }
    };
    if unchanged {
        return;
    }

    unsafe {
        let diam = radius * 2;
        // Win32 GDI CreateRoundRectRgn 右/下界不包含且弧度对称需 +1
        let rgn = CreateRoundRectRgn(0, 0, w + 1, h + 1, diam, diam);
        if !rgn.is_null() {
            if SetWindowRgn(hwnd as _, rgn, 1) == 0 {
                DeleteObject(rgn);
            }
        }
    }
    crate::winvisual::disable_dwm_border(hwnd);
}

pub fn hide_window(hwnd: isize) {
    unsafe {
        ShowWindow(hwnd as _, SW_HIDE);
    }
}

pub fn show_normal(hwnd: isize) {
    unsafe {
        ShowWindow(hwnd as _, SW_SHOWNORMAL);
    }
}

pub fn restore_window(hwnd: isize) {
    unsafe {
        ShowWindow(hwnd as _, SW_RESTORE);
    }
}

/// 真正夺取 Windows 前台焦点的强力置前（根治关播放器后主窗被压到桌面软件最底下）：
///   1. 通过 `AttachThreadInput` 短暂附着当前前台窗口线程与目标窗口线程，合法跨过 Foreground Lock；
///   2. 配合 `AllowSetForegroundWindow(ASFW_ANY)` + `BringWindowToTop` + `SetWindowPos(HWND_TOP)`
///      + `SetForegroundWindow`（若已在目标 UI 线程再补 `SetActiveWindow` + `SetFocus`）；
///   3. 仅当首次仍未夺焦时再走 `TOPMOST → SetForegroundWindow → NOTOPMOST → HWND_TOP` 兜底，
///      确保摘掉置顶后紧补 `HWND_TOP`，绝不被系统甩到普通层窗口队列底端。
pub fn bring_to_front_reliable(hwnd: isize) -> bool {
    if !is_valid_window(hwnd) {
        return false;
    }
    unsafe {
        if is_iconic(hwnd) {
            ShowWindow(hwnd as _, SW_RESTORE);
        } else if IsWindowVisible(hwnd as _) == 0 {
            ShowWindow(hwnd as _, SW_SHOW);
        }

        let cur_tid = GetCurrentThreadId();
        let target_tid = GetWindowThreadProcessId(hwnd as _, std::ptr::null_mut());
        let fg_hwnd = GetForegroundWindow();
        let fg_tid = if !fg_hwnd.is_null() {
            GetWindowThreadProcessId(fg_hwnd, std::ptr::null_mut())
        } else {
            0
        };

        let attached_fg = fg_tid != 0
            && fg_tid != cur_tid
            && AttachThreadInput(cur_tid, fg_tid, 1) != 0;
        let attached_target = target_tid != 0
            && target_tid != cur_tid
            && target_tid != fg_tid
            && AttachThreadInput(cur_tid, target_tid, 1) != 0;

        let _ = AllowSetForegroundWindow(ASFW_ANY);
        BringWindowToTop(hwnd as _);
        SetWindowPos(
            hwnd as _,
            HWND_TOP,
            0,
            0,
            0,
            0,
            SWP_NOMOVE | SWP_NOSIZE | SWP_SHOWWINDOW,
        );
        let mut ok = SetForegroundWindow(hwnd as _) != 0;
        if cur_tid == target_tid {
            let _ = SetActiveWindow(hwnd as _);
            let _ = SetFocus(hwnd as _);
        }

        if !ok || GetForegroundWindow() != (hwnd as _) {
            SetWindowPos(
                hwnd as _,
                HWND_TOPMOST,
                0,
                0,
                0,
                0,
                SWP_NOMOVE | SWP_NOSIZE | SWP_SHOWWINDOW,
            );
            ok = SetForegroundWindow(hwnd as _) != 0;
            BringWindowToTop(hwnd as _);
            if cur_tid == target_tid {
                let _ = SetActiveWindow(hwnd as _);
                let _ = SetFocus(hwnd as _);
            }
            SetWindowPos(
                hwnd as _,
                HWND_NOTOPMOST,
                0,
                0,
                0,
                0,
                SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE,
            );
            // 关键：摘掉 NOTOPMOST 后显式补一次 HWND_TOP，绝不让 Windows 把它落回普通层最底端
            SetWindowPos(
                hwnd as _,
                HWND_TOP,
                0,
                0,
                0,
                0,
                SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE,
            );
        }

        if attached_target {
            AttachThreadInput(cur_tid, target_tid, 0);
        }
        if attached_fg {
            AttachThreadInput(cur_tid, fg_tid, 0);
        }

        ok || GetForegroundWindow() == (hwnd as _)
    }
}

/// 把普通窗口精确放到指定矩形（不拉回 16:10，支持只居中不改宽高）。
pub fn place_normal_window(hwnd: isize, r: WinRect, show: bool) {
    unsafe {
        if is_zoomed(hwnd) || is_iconic(hwnd) {
            ShowWindow(hwnd as _, SW_RESTORE);
        }
        let flags = if show {
            SWP_SHOWWINDOW
        } else {
            SWP_NOACTIVATE | SWP_NOZORDER
        };
        SetWindowPos(
            hwnd as _,
            HWND_TOP,
            r.left,
            r.top,
            r.width(),
            r.height(),
            flags,
        );
        if show {
            ShowWindow(hwnd as _, SW_SHOWNORMAL);
        }
    }
}

/// 把 mpv 窗口预对齐到起播目标形态（最大化态保持同屏最大化；普通态按 16:9 居中于主窗原位）。
pub fn align_window_to_play_snapshot(hwnd: isize, snap: WindowSnapshot, show: bool) {
    unsafe {
        if snap.maximized {
            // 先在目标显示器放好锚点位置，再 SW_SHOWMAXIMIZED，确保落在同一个显示器。
            if snap.rect.is_valid() {
                if is_zoomed(hwnd) {
                    ShowWindow(hwnd as _, SW_RESTORE);
                }
                SetWindowPos(
                    hwnd as _,
                    HWND_TOP,
                    snap.rect.left,
                    snap.rect.top,
                    snap.rect.width(),
                    snap.rect.height(),
                    SWP_NOACTIVATE | SWP_NOZORDER,
                );
            }
            if let Some(nr) = snap.normal_rect.filter(|r| r.is_valid()) {
                let play_nr = compute_play_rect(nr, snap.work_area);
                let mut wp: WINDOWPLACEMENT = std::mem::zeroed();
                wp.length = std::mem::size_of::<WINDOWPLACEMENT>() as u32;
                if GetWindowPlacement(hwnd as _, &mut wp) != 0 {
                    wp.rcNormalPosition = RECT {
                        left: play_nr.left,
                        top: play_nr.top,
                        right: play_nr.right,
                        bottom: play_nr.bottom,
                    };
                    wp.showCmd = if show {
                        SW_SHOWMAXIMIZED as u32
                    } else {
                        SW_SHOWNORMAL as u32
                    };
                    SetWindowPlacement(hwnd as _, &wp);
                }
            }
            if show {
                ShowWindow(hwnd as _, SW_SHOWMAXIMIZED);
            }
        } else if snap.rect.is_valid() {
            let play = compute_play_rect(snap.rect, snap.work_area);
            place_normal_window(hwnd, play, show);
        }
    }
}

/// 按 `RestoreTarget` 把主窗口恢复到与 mpv 离开时 1:1 完全重合的位置与形态。
pub fn apply_restore_target(hwnd: isize, target: RestoreTarget) {
    unsafe {
        match target {
            RestoreTarget::Normal(r) => {
                if is_zoomed(hwnd) || is_iconic(hwnd) {
                    ShowWindow(hwnd as _, SW_RESTORE);
                }
                SetWindowPos(
                    hwnd as _,
                    HWND_TOP,
                    r.left,
                    r.top,
                    r.width(),
                    r.height(),
                    SWP_SHOWWINDOW,
                );
                ShowWindow(hwnd as _, SW_SHOWNORMAL);
            }
            RestoreTarget::Maximized {
                anchor_rect,
                normal_rect,
            } => {
                if let Some(anchor) = anchor_rect.filter(|r| r.is_valid()) {
                    if is_zoomed(hwnd) {
                        ShowWindow(hwnd as _, SW_RESTORE);
                    }
                    // 先移到目标显示器再最大化，保证跨屏拖动后主窗也在同一块屏上最大化。
                    SetWindowPos(
                        hwnd as _,
                        HWND_TOP,
                        anchor.left,
                        anchor.top,
                        anchor.width(),
                        anchor.height(),
                        SWP_NOACTIVATE | SWP_NOZORDER,
                    );
                }
                if let Some(nr) = normal_rect.filter(|r| r.is_valid()) {
                    let mut wp: WINDOWPLACEMENT = std::mem::zeroed();
                    wp.length = std::mem::size_of::<WINDOWPLACEMENT>() as u32;
                    if GetWindowPlacement(hwnd as _, &mut wp) != 0 {
                        wp.rcNormalPosition = RECT {
                            left: nr.left,
                            top: nr.top,
                            right: nr.right,
                            bottom: nr.bottom,
                        };
                        wp.showCmd = SW_SHOWMAXIMIZED as u32;
                        SetWindowPlacement(hwnd as _, &wp);
                    }
                }
                ShowWindow(hwnd as _, SW_SHOWMAXIMIZED);
            }
            RestoreTarget::KeepCurrent => {
                if is_iconic(hwnd) {
                    ShowWindow(hwnd as _, SW_RESTORE);
                } else {
                    ShowWindow(hwnd as _, SW_SHOWNORMAL);
                }
            }
        }
    }
}

struct FindCtx {
    pid: u32,
    /// 第一优先：类名严格等于 `"mpv"` 的窗口（不要求已可见，便于 `ShowWindow` 前抢先 cloak）。
    by_class: Option<isize>,
    /// 兜底：同 PID 且可见、宽度 ≥ 100 的顶层窗口。
    by_visible: Option<isize>,
}

/// 按 PID 找 mpv 主窗口：优先认类名 `"mpv"`（可在 mpv 首次上屏前抓到并 cloak），再兜底可见窗口。
unsafe extern "system" fn enum_mpv_proc(hwnd: HWND, lparam: LPARAM) -> BOOL {
    let ctx = unsafe { &mut *(lparam as *mut FindCtx) };
    let mut proc_id: u32 = 0;
    unsafe {
        GetWindowThreadProcessId(hwnd, &mut proc_id);
        if proc_id == ctx.pid {
            let mut cls = [0u16; 32];
            let len = GetClassNameW(hwnd, cls.as_mut_ptr(), cls.len() as i32);
            if len == 3 && cls[0] == b'm' as u16 && cls[1] == b'p' as u16 && cls[2] == b'v' as u16 {
                ctx.by_class = Some(hwnd as isize);
                return 0;
            }
            if ctx.by_visible.is_none() && IsWindowVisible(hwnd) != 0 {
                let mut rc = RECT {
                    left: 0,
                    top: 0,
                    right: 0,
                    bottom: 0,
                };
                if GetWindowRect(hwnd, &mut rc) != 0 && (rc.right - rc.left) >= 100 {
                    ctx.by_visible = Some(hwnd as isize);
                }
            }
        }
    }
    1
}

pub fn find_mpv_hwnd_any(pid: u32) -> Option<isize> {
    let mut ctx = FindCtx {
        pid,
        by_class: None,
        by_visible: None,
    };
    unsafe {
        EnumWindows(Some(enum_mpv_proc), &mut ctx as *mut FindCtx as LPARAM);
    }
    ctx.by_class.or(ctx.by_visible)
}

/// WinEventHook 回调：mpv 移动/缩放/最大化时实时刷新 `last_rect` / `last_maximized`，
/// 并在尺寸、DPI 或最大化态变化时增量维护圆角裁剪（纯平移拖窗零重绘）。
unsafe extern "system" fn win_event_proc(
    _hook: HWINEVENTHOOK,
    event: u32,
    hwnd: HWND,
    id_object: i32,
    id_child: i32,
    _event_thread: u32,
    _event_time: u32,
) {
    if event != EVENT_OBJECT_LOCATIONCHANGE || id_object != OBJID_WINDOW || id_child != 0 {
        return;
    }
    let h = hwnd as isize;
    let is_fs = {
        let Ok(mut g) = state_cell().try_lock() else {
            return;
        };
        if g.mpv_hwnd != Some(h) || g.parked {
            return;
        }
        if unsafe { IsWindowVisible(hwnd) == 0 || IsIconic(hwnd) != 0 } {
            return;
        }
        let fs = g.fullscreen;
        if !fs {
            if let Some(rc) = get_window_rect(h).filter(|r| r.is_valid()) {
                let zoomed = is_zoomed(h);
                g.last_rect = Some(rc);
                g.last_maximized = zoomed;
                if !zoomed {
                    g.last_normal_rect = Some(rc);
                }
            }
        }
        fs
    };
    // 必须在释放 state_cell 锁之后再同步圆角区域，避免 SetWindowRgn 触发重入死锁
    sync_round_corner(h, is_fs);
}

pub fn stop_location_hook() {
    let tid = {
        let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
        g.hook_thread_id.take()
    };
    if let Some(tid) = tid {
        unsafe {
            PostThreadMessageW(tid, WM_QUIT, 0, 0);
        }
    }
}

/// 为指定 mpv PID 重建低开销 `SetWinEventHook` 消息循环线程（零轮询 CPU）。
pub fn restart_location_hook(pid: u32) {
    stop_location_hook();
    std::thread::spawn(move || unsafe {
        let tid = GetCurrentThreadId();
        {
            let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            // 若期间已切走 PID 则直接退出
            if g.mpv_pid != Some(pid) {
                return;
            }
            g.hook_thread_id = Some(tid);
        }
        let hook = SetWinEventHook(
            EVENT_OBJECT_LOCATIONCHANGE,
            EVENT_OBJECT_LOCATIONCHANGE,
            std::ptr::null_mut(),
            Some(win_event_proc),
            pid,
            0,
            WINEVENT_OUTOFCONTEXT | WINEVENT_SKIPOWNPROCESS,
        );
        if hook.is_null() {
            crate::libmpv::trace("[mpv/integrated] SetWinEventHook 安装失败（退化为退出时现场采样）");
            let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            if g.hook_thread_id == Some(tid) {
                g.hook_thread_id = None;
            }
            return;
        }
        let mut msg: MSG = std::mem::zeroed();
        while GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0) > 0 {}
        UnhookWinEvent(hook);
        let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
        if g.hook_thread_id == Some(tid) {
            g.hook_thread_id = None;
        }
    });
}
