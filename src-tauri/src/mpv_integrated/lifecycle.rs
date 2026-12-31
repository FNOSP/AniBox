//! 软件内一体播放窗口交接、预隐身、热驻留退出与主窗焦点恢复生命周期。

use serde_json::json;
use tauri::{AppHandle, Emitter, Manager};
use super::geometry::*;
#[cfg(target_os = "windows")]
use super::win32;

/// 当前是否处于一体播放期（包含正在过渡进入与正在播放）。
pub fn is_active() -> bool {
    let g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
    matches!(g.phase, Phase::Entering | Phase::Playing)
}

/// 当前是否有已记录的一体播放会话处于热驻留或活跃状态。
pub fn has_session() -> bool {
    let g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
    g.mpv_pid.is_some()
}

/// `mpv.rs` 在 `file-loaded` 到达时调用：立刻唤醒正在等待原位交接的过渡流程。
pub fn notify_file_loaded() {
    {
        let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
        g.file_loaded = true;
    }
    loaded_notify().notify_waiters();
}

/// `mpv.rs` 在 `id=6 (fullscreen)` 变化时调用：同步全屏标记，并即时切换/撤销窗口圆角裁剪。
pub fn set_fullscreen(on: bool) {
    let (prev, active, hwnd) = {
        let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
        let prev = g.fullscreen;
        g.fullscreen = on;
        (
            prev,
            matches!(g.phase, Phase::Playing | Phase::Entering),
            g.mpv_hwnd,
        )
    };
    if prev != on && active {
        crate::libmpv::trace(&format!("[mpv/integrated] fullscreen={on}"));
        #[cfg(target_os = "windows")]
        if let Some(h) = hwnd.filter(|&h| win32::is_valid_window(h)) {
            win32::sync_round_corner(h, on);
        }
    }
}

/// 进入一体播放流程第 0 步：采样主窗快照、推进代际号、通知前端拉起无缝过渡幕。
pub fn begin_enter(app: &AppHandle, title: &str) -> (u64, Option<WindowSnapshot>) {
    let snap = capture_main_snapshot(app);
    let seq = {
        let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
        g.seq = g.seq.wrapping_add(1);
        g.phase = Phase::Entering;
        g.entered_at = Some(std::time::Instant::now());
        g.file_loaded = false;
        g.fullscreen = false;
        g.parked = false;
        if let Some(s) = snap {
            if s.rect.is_valid() {
                g.last_rect = Some(s.rect);
            }
            if let Some(nr) = s.normal_rect.filter(|r| r.is_valid()) {
                g.last_normal_rect = Some(nr);
                g.enter_main_size = Some((nr.width(), nr.height()));
            } else if !s.maximized && s.rect.is_valid() {
                g.last_normal_rect = Some(s.rect);
                g.enter_main_size = Some((s.rect.width(), s.rect.height()));
            }
            g.last_maximized = s.maximized;
        }
        g.seq
    };
    let _ = app.emit(
        "mpv-integrated-phase",
        json!({ "phase": "entering", "title": title }),
    );
    crate::libmpv::trace(&format!(
        "[mpv/integrated] begin_enter seq={seq} snap={snap:?} title={title}"
    ));
    (seq, snap)
}

/// 启动/加载失败或用户取消起播时中止进入流程：仅在仍处于 Entering 过渡阶段时撤除过渡幕，
/// 避免播放中途断流误撤已交接的播放态。
pub fn abort_enter(app: &AppHandle, expected_seq: Option<u64>, reason: &str) {
    let should_emit = {
        let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
        if let Some(es) = expected_seq {
            if g.seq != es {
                return;
            }
        }
        if g.phase != Phase::Entering {
            return;
        }
        g.seq = g.seq.wrapping_add(1);
        g.phase = Phase::Idle;
        g.entered_at = None;
        true
    };
    if should_emit {
        bring_main_to_front(app);
        let _ = app.emit(
            "mpv-integrated-phase",
            json!({ "phase": "returned", "reason": reason }),
        );
        crate::libmpv::trace(&format!("[mpv/integrated] abort_enter reason={reason}"));
    }
}

/// 在 `mpv.exe` 刚刚 spawn 拿到 `pid` 的第 0ms 立即启动抢先隐身探测：
/// 5ms 高频枚举类名 `"mpv"` 的窗口（含尚未 `ShowWindow` 的新建句柄），在它第一次上屏前就施加
/// `DWMWA_CLOAK = 1`、关闭 DWM 动画与暗色无边框属性，彻底消灭冷启 200ms 闪出第二个窗口的现象。
pub fn spawn_pre_cloak(pid: u32) {
    #[cfg(target_os = "windows")]
    {
        let seq = {
            let g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            if g.phase != Phase::Entering {
                return;
            }
            g.seq
        };
        tauri::async_runtime::spawn(async move {
            for _ in 0..600u32 {
                if current_seq() != seq {
                    return;
                }
                if let Some(h) = win32::find_mpv_hwnd_any(pid) {
                    win32::set_dwm_transitions_disabled(h, true);
                    win32::set_dwm_cloak(h, true);
                    win32::set_dwm_dark_mode(h);
                    crate::winvisual::disable_dwm_border(h);
                    let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
                    if g.seq == seq {
                        g.mpv_pid = Some(pid);
                        g.mpv_hwnd = Some(h);
                        crate::libmpv::trace(&format!(
                            "[mpv/integrated] pre_cloak 命中 seq={seq} pid={pid} hwnd={h}"
                        ));
                    } else {
                        drop(g);
                        win32::hide_window(h);
                        win32::set_dwm_cloak(h, false);
                    }
                    return;
                }
                tokio::time::sleep(std::time::Duration::from_millis(5)).await;
            }
        });
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = pid;
    }
}

/// 在 mpv 进程已就绪后异步完成「隐身对齐 → 等首帧 → 原位显形 → 隐藏主窗」的原子视觉交接。
pub fn spawn_reveal(app: AppHandle, pid: u32, seq: u64, is_reuse: bool) {
    tauri::async_runtime::spawn(async move {
        reveal_impl(app, pid, seq, is_reuse).await;
    });
}

pub(super) async fn reveal_impl(app: AppHandle, pid: u32, seq: u64, is_reuse: bool) {
    #[cfg(target_os = "windows")]
    {
        // 1) 找到 mpv 顶层窗口（热复用或 pre_cloak 可能已命中缓存句柄；否则 10ms 步进探窗，上限 5s）
        let mut hwnd = {
            let g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            if g.seq != seq {
                crate::libmpv::trace(&format!(
                    "[mpv/integrated] reveal_impl seq 过期提前返回 want={seq} cur={}",
                    g.seq
                ));
                return;
            }
            g.mpv_hwnd
                .filter(|&h| g.mpv_pid == Some(pid) && win32::is_valid_window(h))
        };
        if hwnd.is_none() {
            for _ in 0..500u32 {
                if current_seq() != seq {
                    return;
                }
                if let Some(h) = win32::find_mpv_hwnd_any(pid) {
                    hwnd = Some(h);
                    break;
                }
                tokio::time::sleep(std::time::Duration::from_millis(10)).await;
            }
        }
        let Some(mpv_hwnd) = hwnd else {
            crate::libmpv::trace(&format!(
                "[mpv/integrated] 5s 内未找到 mpv 窗口 pid={pid}，放弃无缝交接"
            ));
            abort_enter(&app, Some(seq), "window-not-found");
            return;
        };

        // 2) 立刻关掉 DWM 动画 + Cloak 隐身 + 暗色属性 + 预对齐到 16:9 居中播放框（或同屏最大化）
        win32::set_dwm_transitions_disabled(mpv_hwnd, true);
        win32::set_dwm_cloak(mpv_hwnd, true);
        win32::set_dwm_dark_mode(mpv_hwnd);
        crate::winvisual::disable_dwm_border(mpv_hwnd);

        let snap_pre = capture_main_snapshot(&app);
        if let Some(s) = snap_pre {
            win32::align_window_to_play_snapshot(mpv_hwnd, s, false);
            win32::sync_round_corner(mpv_hwnd, s.maximized);
        }

        // 登记句柄与 PID，并启动 WinEventHook 追踪（若未针对此 PID 启动）
        let need_hook = {
            let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            if g.seq != seq {
                // 已被取消：保持隐藏并撤退
                win32::hide_window(mpv_hwnd);
                win32::set_dwm_cloak(mpv_hwnd, false);
                return;
            }
            let pid_changed = g.mpv_pid != Some(pid) || g.hook_thread_id.is_none();
            g.mpv_pid = Some(pid);
            g.mpv_hwnd = Some(mpv_hwnd);
            pid_changed
        };
        if need_hook {
            win32::restart_location_hook(pid);
        }

        // 3) 等待 file-loaded 让首帧/黑场渐显准备好（若已抢先到达则 0ms 直接切入；慢源 750/950ms 兜底）
        let timeout_ms = if is_reuse { 750 } else { 950 };
        let notified = loaded_notify().notified();
        tokio::pin!(notified);
        notified.as_mut().enable();
        let already_loaded = {
            let g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            g.seq == seq && g.file_loaded
        };
        if !already_loaded {
            let _ = tokio::time::timeout(std::time::Duration::from_millis(timeout_ms), notified).await;
        }
        // 给 mpv 原生 keepaspect-window 一帧时间按真实视频宽高比（如 21:9 / 4:3）收齐尺寸
        tokio::time::sleep(std::time::Duration::from_millis(20)).await;

        // 保证前端「影院熄灯聚焦」进入过渡至少完成 250ms，避免高速本地源 60ms 闪切缺少过渡感
        const ENTER_MIN_MS: u64 = 250;
        let entered_at = {
            let g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            if g.seq != seq {
                win32::hide_window(mpv_hwnd);
                win32::set_dwm_cloak(mpv_hwnd, false);
                return;
            }
            g.entered_at
        };
        if let Some(t0) = entered_at {
            let elapsed = t0.elapsed();
            let min_dur = std::time::Duration::from_millis(ENTER_MIN_MS);
            if elapsed < min_dur {
                tokio::time::sleep(min_dur - elapsed).await;
            }
        }

        if current_seq() != seq {
            win32::hide_window(mpv_hwnd);
            win32::set_dwm_cloak(mpv_hwnd, false);
            return;
        }

        // 4) 交接瞬间重新采样主窗最新中心（防加载期间拖窗），保持 mpv 贴合视频比例的真实宽高（不拉回 16:10）
        let final_snap = capture_main_snapshot(&app).or(snap_pre);
        if let Some(s) = final_snap {
            let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            if let Some(nr) = s.normal_rect.filter(|r| r.is_valid()) {
                g.enter_main_size = Some((nr.width(), nr.height()));
            } else if !s.maximized && s.rect.is_valid() {
                g.enter_main_size = Some((s.rect.width(), s.rect.height()));
            }
            g.last_maximized = s.maximized;
            drop(g);

            if s.maximized {
                win32::align_window_to_play_snapshot(mpv_hwnd, s, true);
                win32::sync_round_corner(mpv_hwnd, true);
            } else {
                // 取 mpv 此刻已被 keepaspect-window 贴合好的真实宽高，超工作区时等比收边后按主窗最新中心居中
                let live_mpv = win32::get_window_rect(mpv_hwnd).filter(|r| r.is_valid());
                let fallback = compute_play_rect(s.rect, s.work_area);
                let (raw_w, raw_h) = match live_mpv {
                    Some(r) => (r.width(), r.height()),
                    None => (fallback.width(), fallback.height()),
                };
                let (w, h) = WinRect::fit_within_area(raw_w, raw_h, s.work_area);
                let (cx, cy) = s.rect.center();
                let target = WinRect::centered_at(cx, cy, w, h, s.work_area);
                win32::place_normal_window(mpv_hwnd, target, true);
                // 解除 cloak 之前先裁出精准圆角 + 关 DWM 边框，确保首帧即是柔和圆角无白边
                win32::sync_round_corner(mpv_hwnd, false);
                let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
                g.last_rect = Some(target);
                g.last_normal_rect = Some(target);
            }
        } else {
            win32::show_normal(mpv_hwnd);
            win32::sync_round_corner(mpv_hwnd, false);
        }

        // 5) 授权子进程前台权 + 解除 cloak + 置前盖稳主窗 → 25ms 让 DWM 合成完新帧 → 隐藏主窗
        win32::allow_set_foreground(pid);
        win32::set_dwm_cloak(mpv_hwnd, false);
        let _ = win32::bring_to_front_reliable(mpv_hwnd);
        tokio::time::sleep(std::time::Duration::from_millis(25)).await;

        if current_seq() != seq {
            return;
        }

        if let Some(main_hwnd) = main_hwnd_of(&app) {
            win32::set_dwm_transitions_disabled(main_hwnd, true);
            // 同步通过 Tauri WebviewWindow::hide()、Win32 SW_HIDE 与 WebView2 SetIsVisible(false)
            // 彻底挂起后台合成与 GPU 帧提交，避免播片期间主窗空烧 CPU/GPU
            if let Some(w) = app.get_webview_window("main") {
                let _ = w.hide();
                set_main_webview_visible(&w, false);
            }
            win32::hide_window(main_hwnd);
            win32::set_dwm_transitions_disabled(main_hwnd, false);
        }
        // 播放期恢复正常系统最小化/还原过渡体验
        win32::set_dwm_transitions_disabled(mpv_hwnd, false);

        {
            let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            if g.seq != seq {
                return;
            }
            g.phase = Phase::Playing;
            g.parked = false;
        }
        let _ = app.emit("mpv-integrated-phase", json!({ "phase": "playing" }));
        crate::libmpv::trace(&format!(
            "[mpv/integrated] 原位交接完成 seq={seq} pid={pid} hwnd={mpv_hwnd} reuse={is_reuse}"
        ));
    }

    #[cfg(not(target_os = "windows"))]
    {
        let _ = (app, pid, seq, is_reuse);
    }
}

/// 用户在一体模式下点击右上角 ✕ / 按 `q` 退出播放：
/// 1) 先通知前端切入纯黑承接幕 `exiting`（无缝承接暗色播映界面，零硬切白闪）；
/// 2) 在主窗 UI 线程原子对齐坐标 + `show()` + `AttachThreadInput` 真前台激活（把前台权从 mpv 合法过户给主窗）；
/// 3) Cloak+Hide 隐形 mpv 后立即复核前台，向前端发射 `returned` 触发「影院亮灯揭幕 + 主界面物理弹簧舒展」；
/// 4) 后台干净 `shutdown()` 退出 mpv 进程，并在进程销毁后的 450ms 安全窗口内守护前台防被系统压到底层。
pub async fn exit_to_main(app: AppHandle, reason: &str) {
    #[cfg(target_os = "windows")]
    {
        let (
            exit_seq,
            mpv_hwnd,
            is_fs,
            tracked_rect,
            tracked_normal,
            tracked_max,
            enter_main_size,
            should_run,
        ) = {
            let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            if g.phase == Phase::Idle {
                return;
            }
            g.seq = g.seq.wrapping_add(1);
            let exit_seq = g.seq;
            g.phase = Phase::Idle;
            g.entered_at = None;
            g.parked = false;
            g.mpv_pid = None;
            let hwnd = g.mpv_hwnd.take().filter(|&h| win32::is_valid_window(h));
            g.rgn_state = None;
            let was_fs = g.fullscreen;
            g.fullscreen = false;
            (
                exit_seq,
                hwnd,
                was_fs,
                g.last_rect,
                g.last_normal_rect,
                g.last_maximized,
                g.enter_main_size,
                true,
            )
        };
        if !should_run {
            return;
        }
        win32::stop_location_hook();

        // 1) 在隐藏 mpv 之前立刻采样此刻真实的窗口位置/最大化态与所在显示器工作区（零延迟、零漂移）
        let (live_rect, live_max, live_min, work_area) = match mpv_hwnd {
            Some(h) => (
                win32::get_window_rect(h),
                win32::is_zoomed(h),
                win32::is_iconic(h),
                win32::get_monitor_work_area(h),
            ),
            None => (None, false, false, None),
        };
        let target = resolve_restore_target(
            live_rect,
            live_max,
            live_min,
            is_fs,
            tracked_rect,
            tracked_normal,
            tracked_max,
            enter_main_size,
            work_area,
        );
        crate::libmpv::trace(&format!(
            "[mpv/integrated] exit_to_main reason={reason} fs={is_fs} live={live_rect:?} max={live_max} -> target={target:?}"
        ));

        // 2) 先唤醒 WebView2 并通知前端预置柔焦承接幕与主壳微缩预备帧（此时 mpv 仍在最顶层，用户零闪白）
        if let Some(w) = app.get_webview_window("main") {
            set_main_webview_visible(&w, true);
        }
        let _ = app.emit(
            "mpv-integrated-phase",
            json!({ "phase": "exiting", "reason": reason }),
        );
        tokio::time::sleep(std::time::Duration::from_millis(20)).await;

        // 3) 在主窗 UI 线程原子对齐 + show + AttachThreadInput 真前台激活，先把前台焦点合法接管过来
        let fg_ok_1 = restore_main_on_ui_thread(&app, Some(target), true).await;
        // 等 25ms 让 DWM 把主窗黑幕稳稳合成到最前，再隐藏 mpv
        tokio::time::sleep(std::time::Duration::from_millis(25)).await;

        // 4) 立刻对 mpv 施加 DWMWA_CLOAK=1 + SW_HIDE 双重隐形：
        //    即使 mpv 在退出/切 idle 瞬间调 ShowWindow 重绘「拖放到此处播放」，屏幕也绝对不可见！
        if let Some(h) = mpv_hwnd {
            win32::set_dwm_transitions_disabled(h, true);
            win32::set_dwm_cloak(h, true);
            win32::hide_window(h);
        }

        // 5) 隐藏 mpv 后立刻在主线程复核前台并恢复主窗正常 DWM 过渡，防系统趁 mpv 隐藏时切走焦点
        let fg_ok_2 = ensure_main_foreground_on_ui_thread(&app, true).await;
        crate::libmpv::trace(&format!(
            "[mpv/integrated] exit_to_main 前台交接 fg_before_hide={fg_ok_1} fg_after_hide={fg_ok_2}"
        ));

        // 6) 通知前端主窗已稳居最前 → 启动「影院黑幕淡出揭幕 + 主界面物理弹簧舒展回归」过渡动画
        let _ = app.emit(
            "mpv-integrated-phase",
            json!({ "phase": "returned", "reason": reason }),
        );

        // 7) 后台彻底退出 mpv 进程，并在进程销毁后的短暂窗口内守护前台不被系统重算压到底层
        let sess = app.state::<crate::AppState>().mpv.lock().await.take();
        let app_guard = app.clone();
        let exit_t0 = std::time::Instant::now();
        tauri::async_runtime::spawn(async move {
            if let Some(m) = sess {
                m.shutdown().await;
            }
            guard_foreground_after_exit(app_guard, Some(exit_seq), exit_t0).await;
        });
    }

    #[cfg(not(target_os = "windows"))]
    {
        let _ = (app, reason);
    }
}

/// 兜底：当 mpv 进程意外退出（Alt+F4 / 外部强杀 / 崩溃）时，用最后记录的几何把主窗真前台恢复出来并播放揭幕过渡。
pub fn on_mpv_died(app: &AppHandle) {
    #[cfg(target_os = "windows")]
    {
        let (was_active, exit_seq, tracked_rect, tracked_normal, tracked_max, enter_main_size) = {
            let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            let active = matches!(g.phase, Phase::Entering | Phase::Playing);
            g.seq = g.seq.wrapping_add(1);
            let exit_seq = g.seq;
            g.phase = Phase::Idle;
            g.entered_at = None;
            g.mpv_pid = None;
            g.mpv_hwnd = None;
            g.rgn_state = None;
            g.fullscreen = false;
            g.parked = false;
            (
                active,
                exit_seq,
                g.last_rect,
                g.last_normal_rect,
                g.last_maximized,
                g.enter_main_size,
            )
        };
        win32::stop_location_hook();
        if !was_active {
            return;
        }
        let main_work_area = main_hwnd_of(app).and_then(win32::get_monitor_work_area);
        let target = resolve_restore_target(
            None,
            false,
            false,
            false,
            tracked_rect,
            tracked_normal,
            tracked_max,
            enter_main_size,
            main_work_area,
        );
        crate::libmpv::trace(&format!(
            "[mpv/integrated] mpv 进程退出兜底恢复主窗 target={target:?}"
        ));
        let app2 = app.clone();
        tauri::async_runtime::spawn(async move {
            let exit_t0 = std::time::Instant::now();
            if let Some(w) = app2.get_webview_window("main") {
                set_main_webview_visible(&w, true);
            }
            let _ = app2.emit(
                "mpv-integrated-phase",
                json!({ "phase": "exiting", "reason": "mpv-died" }),
            );
            tokio::time::sleep(std::time::Duration::from_millis(18)).await;
            let fg_ok = restore_main_on_ui_thread(&app2, Some(target), true).await;
            let _ = ensure_main_foreground_on_ui_thread(&app2, true).await;
            crate::libmpv::trace(&format!("[mpv/integrated] on_mpv_died fg_ok={fg_ok}"));
            let _ = app2.emit(
                "mpv-integrated-phase",
                json!({ "phase": "returned", "reason": "mpv-died" }),
            );
            guard_foreground_after_exit(app2, Some(exit_seq), exit_t0).await;
        });
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = app;
    }
}

/// 托盘左键 / 重复启动唤起时调用：若正在一体播放，直接唤起 mpv 窗口而非把隐藏的主窗拉出来叠层。
/// 返回 `true` 表示已由一体播放接管唤起，调用方无需再 show 主窗。
pub fn focus_active_player() -> bool {
    #[cfg(target_os = "windows")]
    {
        let hwnd = {
            let g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            if g.phase != Phase::Playing {
                return false;
            }
            g.mpv_hwnd.filter(|&h| win32::is_valid_window(h))
        };
        if let Some(h) = hwnd {
            if win32::is_iconic(h) {
                win32::restore_window(h);
            }
            let _ = win32::bring_to_front_reliable(h);
            return true;
        }
        false
    }
    #[cfg(not(target_os = "windows"))]
    {
        false
    }
}

/// 统一真前台唤起主窗口（托盘左键 / 重复启动 / 取消起播共用），绝不使用会反噬掉底的定时置顶。
pub fn bring_main_to_front(app: &AppHandle) {
    if !is_active() {
        let _ = app.emit(
            "mpv-integrated-phase",
            json!({ "phase": "returned", "reason": "manual-show" }),
        );
    }
    let app2 = app.clone();
    let _ = app.run_on_main_thread(move || {
        if let Some(w) = app2.get_webview_window("main") {
            set_main_webview_visible(&w, true);
            let _ = w.show();
            let _ = w.unminimize();
            #[cfg(target_os = "windows")]
            if let Ok(hwnd) = w.hwnd() {
                let _ = win32::bring_to_front_reliable(hwnd.0 as isize);
                return;
            }
            let _ = w.set_focus();
        }
    });
}

/// 独立窗口 +「播放时隐藏主窗」模式：先播 220ms 影院熄灯过渡再隐藏主窗，避免突兀瞬间消失。
pub async fn hide_main_with_transition(app: &AppHandle, title: &str) {
    let _ = app.emit(
        "mpv-integrated-phase",
        json!({ "phase": "entering", "title": title }),
    );
    tokio::time::sleep(std::time::Duration::from_millis(220)).await;
    let app2 = app.clone();
    let (tx, rx) = tokio::sync::oneshot::channel::<()>();
    let _ = app.run_on_main_thread(move || {
        if let Some(w) = app2.get_webview_window("main") {
            set_main_webview_visible(&w, true);
            #[cfg(target_os = "windows")]
            let hwnd = w.hwnd().ok().map(|h| h.0 as isize);
            #[cfg(target_os = "windows")]
            if let Some(h) = hwnd {
                win32::set_dwm_transitions_disabled(h, true);
            }
            if let Err(e) = w.hide() {
                crate::libmpv::trace(&format!("[lc-2057] 隐藏主窗失败（不影响播放）: {e}"));
            } else {
                set_main_webview_visible(&w, false);
                crate::libmpv::trace("[lc-2057] 已隐藏主窗，等播放器关闭后恢复");
            }
            #[cfg(target_os = "windows")]
            if let Some(h) = hwnd {
                win32::set_dwm_transitions_disabled(h, false);
            }
        }
        let _ = tx.send(());
    });
    let _ = rx.await;
    // 隐藏完成后释放过渡态，避免用户播放期间手动点托盘恢复主窗时被黑幕挡住
    let _ = app.emit(
        "mpv-integrated-phase",
        json!({ "phase": "idle", "reason": "hidden" }),
    );
}

/// 独立窗口 +「播放时隐藏主窗」模式退出恢复：
/// 彻底移除旧版会 1.2s 后反噬掉底的 `set_always_on_top(true/false)`，
/// 改为在主窗 UI 线程执行 `AttachThreadInput` 真前台激活 + 影院揭幕物理弹簧过渡 + 进程退出前台守护。
pub fn restore_hidden_main_with_transition(app: AppHandle) {
    let Some(w) = app.get_webview_window("main") else {
        return;
    };
    if w.is_visible().unwrap_or(false) {
        return;
    }
    tauri::async_runtime::spawn(async move {
        let exit_t0 = std::time::Instant::now();
        if let Some(w) = app.get_webview_window("main") {
            set_main_webview_visible(&w, true);
        }
        let _ = app.emit(
            "mpv-integrated-phase",
            json!({ "phase": "exiting", "reason": "player-closed" }),
        );
        tokio::time::sleep(std::time::Duration::from_millis(18)).await;
        let fg_ok = restore_main_on_ui_thread(&app, None, true).await;
        let _ = ensure_main_foreground_on_ui_thread(&app, true).await;
        crate::libmpv::trace(&format!(
            "[lc-2057] 播放器已关闭 → 主线程真前台恢复主窗 fg_ok={fg_ok}"
        ));
        let _ = app.emit(
            "mpv-integrated-phase",
            json!({ "phase": "returned", "reason": "player-closed" }),
        );
        #[cfg(target_os = "windows")]
        guard_foreground_after_exit(app, None, exit_t0).await;
    });
}

/// 在主窗 UI 线程内原子执行「关 DWM 动画 → 对齐几何(可选) → show/unminimize → 真前台激活」。
pub(super) async fn restore_main_on_ui_thread(
    app: &AppHandle,
    target: Option<RestoreTarget>,
    disable_dwm: bool,
) -> bool {
    let app2 = app.clone();
    let (tx, rx) = tokio::sync::oneshot::channel::<bool>();
    let dispatched = app.run_on_main_thread(move || {
        let mut ok = false;
        if let Some(w) = app2.get_webview_window("main") {
            set_main_webview_visible(&w, true);
            #[cfg(target_os = "windows")]
            if let Ok(hwnd) = w.hwnd() {
                let h = hwnd.0 as isize;
                if disable_dwm {
                    win32::set_dwm_transitions_disabled(h, true);
                }
                if let Some(t) = target {
                    win32::apply_restore_target(h, t);
                }
                let _ = w.show();
                let _ = w.unminimize();
                ok = win32::bring_to_front_reliable(h);
            } else {
                let _ = w.show();
                let _ = w.unminimize();
                let _ = w.set_focus();
            }
            #[cfg(not(target_os = "windows"))]
            {
                let _ = (target, disable_dwm);
                let _ = w.show();
                let _ = w.unminimize();
                ok = w.set_focus().is_ok();
            }
        }
        let _ = tx.send(ok);
    });
    if dispatched.is_err() {
        return false;
    }
    rx.await.unwrap_or(false)
}

/// 在主窗 UI 线程复核主窗是否为前台并可选恢复正常 DWM 过渡动画。
pub(super) async fn ensure_main_foreground_on_ui_thread(app: &AppHandle, reenable_dwm: bool) -> bool {
    let app2 = app.clone();
    let (tx, rx) = tokio::sync::oneshot::channel::<bool>();
    let dispatched = app.run_on_main_thread(move || {
        let mut ok = false;
        if let Some(w) = app2.get_webview_window("main") {
            set_main_webview_visible(&w, true);
            #[cfg(target_os = "windows")]
            if let Ok(hwnd) = w.hwnd() {
                let h = hwnd.0 as isize;
                ok = if win32::is_foreground(h) {
                    true
                } else {
                    win32::bring_to_front_reliable(h)
                };
                if reenable_dwm {
                    win32::set_dwm_transitions_disabled(h, false);
                }
            }
            #[cfg(not(target_os = "windows"))]
            {
                let _ = reenable_dwm;
                ok = w.set_focus().is_ok();
            }
        }
        let _ = tx.send(ok);
    });
    if dispatched.is_err() {
        return false;
    }
    rx.await.unwrap_or(false)
}

/// 退播后的短暂前台守护（仅在 550ms 安全窗口内、且 `seq` 未变、主窗可见未最小化时生效）：
/// 防止 `mpv.exe` 销毁窗口/释放 DXGI SwapChain 瞬间 Windows 把焦点错交给桌面上排在后面的其他软件。
#[cfg(target_os = "windows")]
pub(super) async fn guard_foreground_after_exit(
    app: AppHandle,
    expected_seq: Option<u64>,
    exit_t0: std::time::Instant,
) {
    for wait_ms in [0u64, 70, 140] {
        if wait_ms > 0 {
            tokio::time::sleep(std::time::Duration::from_millis(wait_ms)).await;
        }
        if exit_t0.elapsed() > std::time::Duration::from_millis(550) {
            return;
        }
        if let Some(es) = expected_seq {
            if current_seq() != es {
                return;
            }
        }
        let Some(main_hwnd) = main_hwnd_of(&app) else {
            return;
        };
        if !win32::is_window_visible(main_hwnd) || win32::is_iconic(main_hwnd) {
            return;
        }
        if !win32::is_foreground(main_hwnd) {
            let fg_before = win32::foreground_hwnd();
            let recovered = ensure_main_foreground_on_ui_thread(&app, false).await;
            crate::libmpv::trace(&format!(
                "[mpv/integrated] 退播前台守护触发(+{}ms) fg_before={fg_before} main={main_hwnd} recovered={recovered}",
                exit_t0.elapsed().as_millis()
            ));
        }
    }
}

/// 清理失效/已死的旧一体 mpv 句柄并停止旧钩子，但**绝不破坏当前正在进行的 `Entering` 事务**
///（保留 `seq` 与 `phase`，防止 `launch_mpv` 重建死会话时误杀本轮 `reveal_impl` 导致主窗不隐藏）。
pub fn clear_stale_session() {
    {
        let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
        g.mpv_pid = None;
        g.mpv_hwnd = None;
        g.rgn_state = None;
        g.fullscreen = false;
        g.parked = false;
    }
    #[cfg(target_os = "windows")]
    win32::stop_location_hook();
}

/// 切换回独立窗口 / 播放短剧 / 应用退出时的彻底清理（停钩子 + 重置状态）。
pub fn reset_and_stop_hook() {
    {
        let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
        g.seq = g.seq.wrapping_add(1);
        g.phase = Phase::Idle;
        g.file_loaded = false;
        g.mpv_pid = None;
        g.mpv_hwnd = None;
        g.rgn_state = None;
        g.fullscreen = false;
        g.parked = false;
    }
    #[cfg(target_os = "windows")]
    win32::stop_location_hook();
}

pub(super) fn current_seq() -> u64 {
    state_cell().lock().unwrap_or_else(|e| e.into_inner()).seq
}

pub(super) fn main_hwnd_of(app: &AppHandle) -> Option<isize> {
    #[cfg(target_os = "windows")]
    {
        app.get_webview_window("main")
            .and_then(|w| w.hwnd().ok().map(|h| h.0 as isize))
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = app;
        None
    }
}

pub(super) fn capture_main_snapshot(app: &AppHandle) -> Option<WindowSnapshot> {
    #[cfg(target_os = "windows")]
    {
        let hwnd = main_hwnd_of(app)?;
        if win32::is_iconic(hwnd) {
            return None;
        }
        let rect = win32::get_window_rect(hwnd)?;
        let maximized = win32::is_zoomed(hwnd);
        let normal_rect = if maximized {
            win32::get_normal_rect(hwnd)
        } else {
            Some(rect)
        };
        let work_area = win32::get_monitor_work_area(hwnd);
        Some(WindowSnapshot {
            rect,
            normal_rect,
            work_area,
            maximized,
        })
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = app;
        None
    }
}

