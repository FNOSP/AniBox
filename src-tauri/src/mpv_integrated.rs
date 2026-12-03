//! 软件内一体播放窗口引擎（路线 A：整窗 1:1 原位无缝交接 + Win32 原生单窗拖动）。
//!
//! 设计要点：
//!   1. **完整保留 mpv 原生能力与 UI**：仍由独立 `mpv.exe` 自己跑完整消息循环，
//!      `modernz` / `uosc` / 右键菜单 / 缩略图 / 着色器 / VapourSynth / RTX / HDR PQ /
//!      三源弹幕 / 飞牛字幕 100% 原生可用，不走 `--wid`（lc-087 实测会废掉 mpv 鼠标悬停）
//!      也不盖 WebView2 透明覆盖层（lc-2001 已证实在高 DPI / 全屏 MPO 上代价过高）。
//!   2. **进播完整连贯、零闪屏、零桌面露出**：
//!      · 点播第 0ms 采样主窗物理矩形 + 最大化态，前端在主窗原位淡入纯黑加载幕；
//!      · mpv 以 `--no-keepaspect-window` + 主窗精确 `--geometry` 启动（或复用热驻留窗口），
//!        先 `DWMWA_CLOAK` 隐身完成圆角/无动画/原位贴合；
//!      · 等 `file-loaded`（或 900ms 兜底）后重新校对主窗最新矩形 → mpv 无动画原位盖稳 →
//!        35ms 后隐藏主窗，肉眼始终只有一个窗口在原位切换画面。
//!   3. **拖动与缩放 100% OS 原生流畅**：
//!      · 播放期屏幕上只有 mpv 这一个单窗，拖动 / 缩放 / 跨屏 / 最大化 / 全屏完全由 DWM
//!        单窗合成，零双窗跟拖残影；
//!      · 独立低开销 `SetWinEventHook` 线程仅监听 mpv PID 的 `EVENT_OBJECT_LOCATIONCHANGE`，
//!        在非全屏/非最小化时实时记录最新物理矩形与最大化态。
//!   4. **点右上角 ✕ 原位秒回主窗 + 热驻留**：
//!      · 一体模式下 Lua 拦截右上角 ✕ / `q`，先写 watch-later 再通知 Rust；
//!      · Rust 先把主窗对齐到 mpv 的最新位置/尺寸/最大化态（全屏态则回退到全屏前几何），
//!        无动画置前显形盖稳后，再 `stop` + `SW_HIDE` 隐藏 mpv 热驻留，二次点播秒开；
//!      · 若 mpv 被 Alt+F4 / 外部强杀，`on_mpv_died` 兜底恢复主窗。
//!   5. **双轨隔离**：仅 `cfg.player_integrated && kind=="mpv" && !vertical` 走本模块；
//!      原有独立窗口模式、PotPlayer、短剧竖屏窗口完全不动。

use serde_json::json;
use std::sync::{Mutex, OnceLock};
use tauri::{AppHandle, Emitter, Manager};
use tokio::sync::Notify;

/// 物理屏幕矩形（像素，与 Win32 `RECT` 同口径）。
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct WinRect {
    pub left: i32,
    pub top: i32,
    pub right: i32,
    pub bottom: i32,
}

impl WinRect {
    pub fn width(&self) -> i32 {
        self.right - self.left
    }

    pub fn height(&self) -> i32 {
        self.bottom - self.top
    }

    /// 过滤 Windows 最小化假坐标（-32000,-32000）与异常退化尺寸。
    pub fn is_valid(&self) -> bool {
        self.width() >= 200
            && self.height() >= 160
            && self.left > -20_000
            && self.top > -20_000
    }

    /// 转为 mpv `--geometry=WxH+X+Y` 字符串（正确处理副屏负坐标）。
    pub fn to_mpv_geometry(&self) -> String {
        let sx = if self.left >= 0 {
            format!("+{}", self.left)
        } else {
            format!("{}", self.left)
        };
        let sy = if self.top >= 0 {
            format!("+{}", self.top)
        } else {
            format!("{}", self.top)
        };
        format!("{}x{}{}{}", self.width(), self.height(), sx, sy)
    }
}

/// 主窗口进入播放时的几何快照。
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct WindowSnapshot {
    pub rect: WinRect,
    pub normal_rect: Option<WinRect>,
    pub maximized: bool,
}

/// 退出播放时主窗口应当恢复的目标形态。
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RestoreTarget {
    Normal(WinRect),
    Maximized {
        /// 用于确保主窗在正确的显示器上最大化（取 mpv 所在显示器的锚点矩形）。
        anchor_rect: Option<WinRect>,
        normal_rect: Option<WinRect>,
    },
    /// 拿不到有效几何时的保守兜底（只恢复可见，不乱改坐标）。
    KeepCurrent,
}

/// 一体播放状态机阶段。
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Phase {
    Idle,
    /// 已起播、主窗正在显示无缝过渡幕，等待 mpv 就位交接。
    Entering,
    /// mpv 已原位盖稳且主窗已隐藏，处于单窗播放态。
    Playing,
}

#[derive(Default)]
struct IntegratedState {
    phase: Phase,
    seq: u64,
    /// 当前这次进播是否已收到 `file-loaded`（避免比 `reveal_impl` 抢先到达时白等超时）。
    file_loaded: bool,
    mpv_pid: Option<u32>,
    mpv_hwnd: Option<isize>,
    fullscreen: bool,
    last_rect: Option<WinRect>,
    last_normal_rect: Option<WinRect>,
    last_maximized: bool,
    /// 当前是否处于热驻留隐藏态（mpv 进程活着但窗口已 `SW_HIDE`）。
    parked: bool,
    /// WinEventHook 线程 ID，用于干净退出消息循环。
    hook_thread_id: Option<u32>,
}

impl Default for Phase {
    fn default() -> Self {
        Phase::Idle
    }
}

fn state_cell() -> &'static Mutex<IntegratedState> {
    static CELL: OnceLock<Mutex<IntegratedState>> = OnceLock::new();
    CELL.get_or_init(|| Mutex::new(IntegratedState::default()))
}

fn loaded_notify() -> &'static Notify {
    static N: OnceLock<Notify> = OnceLock::new();
    N.get_or_init(Notify::new)
}

/// 纯函数：根据主窗快照构造一体模式专属的 mpv 启动参数。
///
/// - 始终带 `--no-keepaspect-window`：防止宽银幕/4:3 片源擅自改变窗口形状，
///   保证进播→换集→退播全程外框纹丝不动。
/// - 始终带 `--script-opts-append=anibox_integrated-enabled=yes`：激活右上角 ✕ 原位退播。
pub fn mpv_startup_args(snap: Option<WindowSnapshot>) -> Vec<String> {
    let mut args = vec![
        "--no-keepaspect-window".to_string(),
        "--script-opts-append=anibox_integrated-enabled=yes".to_string(),
    ];
    if let Some(s) = snap {
        if s.maximized {
            // 先给定锚点坐标（优先当前工作区矩形），保证 mpv 出生在主窗所在的同一个显示器。
            if s.rect.is_valid() {
                args.push(format!("--geometry={}", s.rect.to_mpv_geometry()));
            } else if let Some(nr) = s.normal_rect.filter(|r| r.is_valid()) {
                args.push(format!("--geometry={}", nr.to_mpv_geometry()));
            }
            args.push("--window-maximized=yes".to_string());
        } else if s.rect.is_valid() {
            args.push(format!("--geometry={}", s.rect.to_mpv_geometry()));
        }
    }
    args
}

/// 纯函数：裁决退出播放时主窗口要恢复到的目标位置/形态。
///
/// 核心不变量：
///   · 正常窗口化/最大化态下，优先采用退出那一刻实测的 `live_rect` / `live_maximized`；
///   · **全屏或最小化态下，绝不采用 `live_rect`**（全屏矩形会盖住任务栏，最小化是 -32000 假坐标），
///     而是回退到进入全屏/最小化前追踪记录的 `tracked_*`。
pub fn resolve_restore_target(
    live_rect: Option<WinRect>,
    live_maximized: bool,
    live_minimized: bool,
    is_fullscreen: bool,
    tracked_rect: Option<WinRect>,
    tracked_normal: Option<WinRect>,
    tracked_maximized: bool,
) -> RestoreTarget {
    let valid_live = live_rect.filter(|r| r.is_valid());
    let valid_tracked = tracked_rect.filter(|r| r.is_valid());
    let valid_normal = tracked_normal.filter(|r| r.is_valid());

    if !is_fullscreen && !live_minimized {
        if live_maximized {
            return RestoreTarget::Maximized {
                anchor_rect: valid_live.or(valid_tracked),
                normal_rect: valid_normal,
            };
        }
        if let Some(r) = valid_live {
            return RestoreTarget::Normal(r);
        }
    }

    if tracked_maximized {
        RestoreTarget::Maximized {
            anchor_rect: valid_tracked.or(valid_live),
            normal_rect: valid_normal,
        }
    } else if let Some(r) = valid_normal.or(valid_tracked) {
        RestoreTarget::Normal(r)
    } else {
        RestoreTarget::KeepCurrent
    }
}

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

/// `mpv.rs` 在 `id=6 (fullscreen)` 变化时调用：同步全屏标记，避免全屏矩形污染还原坐标。
pub fn set_fullscreen(on: bool) {
    let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
    let prev = g.fullscreen;
    g.fullscreen = on;
    if prev != on && matches!(g.phase, Phase::Playing | Phase::Entering) {
        crate::libmpv::trace(&format!("[integrated] fullscreen={on}"));
    }
}

/// 进入一体播放流程第 0 步：采样主窗快照、推进代际号、通知前端拉起无缝过渡幕。
pub fn begin_enter(app: &AppHandle, title: &str) -> (u64, Option<WindowSnapshot>) {
    let snap = capture_main_snapshot(app);
    let seq = {
        let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
        g.seq = g.seq.wrapping_add(1);
        g.phase = Phase::Entering;
        g.file_loaded = false;
        g.fullscreen = false;
        g.parked = false;
        if let Some(s) = snap {
            if s.rect.is_valid() {
                g.last_rect = Some(s.rect);
            }
            if let Some(nr) = s.normal_rect.filter(|r| r.is_valid()) {
                g.last_normal_rect = Some(nr);
            } else if !s.maximized && s.rect.is_valid() {
                g.last_normal_rect = Some(s.rect);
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
        "[integrated] begin_enter seq={seq} snap={snap:?} title={title}"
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
        true
    };
    if should_emit {
        ensure_main_visible_fallback(app);
        let _ = app.emit(
            "mpv-integrated-phase",
            json!({ "phase": "idle", "reason": reason }),
        );
        crate::libmpv::trace(&format!("[integrated] abort_enter reason={reason}"));
    }
}

/// 在 mpv 进程已就绪后异步完成「隐身对齐 → 等首帧 → 原位显形 → 隐藏主窗」的原子视觉交接。
pub fn spawn_reveal(app: AppHandle, pid: u32, seq: u64, is_reuse: bool) {
    tauri::async_runtime::spawn(async move {
        reveal_impl(app, pid, seq, is_reuse).await;
    });
}

async fn reveal_impl(app: AppHandle, pid: u32, seq: u64, is_reuse: bool) {
    #[cfg(target_os = "windows")]
    {
        // 1) 找到 mpv 顶层窗口（热复用可能直接命中缓存句柄；冷启高频探测 15ms 步进，上限 5s）
        let mut hwnd = {
            let g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            if g.seq != seq {
                return;
            }
            g.mpv_hwnd
                .filter(|&h| g.mpv_pid == Some(pid) && win32::is_valid_window(h))
        };
        if hwnd.is_none() {
            for _ in 0..330u32 {
                if current_seq() != seq {
                    return;
                }
                if let Some(h) = win32::find_mpv_hwnd_any(pid) {
                    hwnd = Some(h);
                    break;
                }
                tokio::time::sleep(std::time::Duration::from_millis(15)).await;
            }
        }
        let Some(mpv_hwnd) = hwnd else {
            crate::libmpv::trace(&format!(
                "[integrated] 5s 内未找到 mpv 窗口 pid={pid}，放弃无缝交接"
            ));
            abort_enter(&app, Some(seq), "window-not-found");
            return;
        };

        // 2) 立刻关掉 DWM 动画 + Cloak 隐身 + 设 Win11 原生圆角 + 预对齐到主窗
        win32::set_dwm_transitions_disabled(mpv_hwnd, true);
        win32::set_dwm_cloak(mpv_hwnd, true);
        crate::winvisual::set_system_round_corner(mpv_hwnd);

        let snap_pre = capture_main_snapshot(&app);
        if let Some(s) = snap_pre {
            win32::align_window_to_snapshot(mpv_hwnd, s, false);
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

        if current_seq() != seq {
            win32::hide_window(mpv_hwnd);
            win32::set_dwm_cloak(mpv_hwnd, false);
            return;
        }

        // 4) 交接瞬间重新采样主窗最新矩形（防加载这半秒内用户拖过主窗！）
        let final_snap = capture_main_snapshot(&app).or(snap_pre);
        if let Some(s) = final_snap {
            let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            if s.rect.is_valid() {
                g.last_rect = Some(s.rect);
            }
            if let Some(nr) = s.normal_rect.filter(|r| r.is_valid()) {
                g.last_normal_rect = Some(nr);
            } else if !s.maximized && s.rect.is_valid() {
                g.last_normal_rect = Some(s.rect);
            }
            g.last_maximized = s.maximized;
            drop(g);
            win32::align_window_to_snapshot(mpv_hwnd, s, true);
        } else {
            win32::show_normal(mpv_hwnd);
        }

        // 5) 解除 cloak + 置前盖稳主窗 → 35ms 让 DWM 合成完新帧 → 隐藏主窗（零闪桌面！）
        win32::set_dwm_cloak(mpv_hwnd, false);
        win32::bring_to_front_clean(mpv_hwnd);
        tokio::time::sleep(std::time::Duration::from_millis(35)).await;

        if current_seq() != seq {
            return;
        }

        if let Some(main_hwnd) = main_hwnd_of(&app) {
            win32::set_dwm_transitions_disabled(main_hwnd, true);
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
            "[integrated] 原位交接完成 seq={seq} pid={pid} hwnd={mpv_hwnd} reuse={is_reuse}"
        ));
    }

    #[cfg(not(target_os = "windows"))]
    {
        let _ = (app, pid, seq, is_reuse);
    }
}

/// 用户在一体模式下点击右上角 ✕ / 按 `q` 退出播放：
/// 0ms 零闪桌面原位切回主窗（精确同步最新位置/尺寸/最大化态），mpv 停止解码并隐藏热驻留。
pub async fn exit_to_main(app: AppHandle, reason: &str) {
    #[cfg(target_os = "windows")]
    {
        let (mpv_hwnd, is_fs, tracked_rect, tracked_normal, tracked_max, should_run) = {
            let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            if g.phase == Phase::Idle {
                return;
            }
            g.seq = g.seq.wrapping_add(1);
            g.phase = Phase::Idle;
            g.parked = true;
            let was_fs = g.fullscreen;
            g.fullscreen = false;
            (
                g.mpv_hwnd.filter(|&h| win32::is_valid_window(h)),
                was_fs,
                g.last_rect,
                g.last_normal_rect,
                g.last_maximized,
                true,
            )
        };
        if !should_run {
            return;
        }

        // 1) 在隐藏 mpv 之前立刻采样此刻真实的窗口位置/最大化态（零延迟、零漂移）
        let (live_rect, live_max, live_min) = match mpv_hwnd {
            Some(h) => (
                win32::get_window_rect(h),
                win32::is_zoomed(h),
                win32::is_iconic(h),
            ),
            None => (None, false, false),
        };
        let target = resolve_restore_target(
            live_rect,
            live_max,
            live_min,
            is_fs,
            tracked_rect,
            tracked_normal,
            tracked_max,
        );
        crate::libmpv::trace(&format!(
            "[integrated] exit_to_main reason={reason} fs={is_fs} live={live_rect:?} max={live_max} -> target={target:?}"
        ));

        // 2) 通知前端立刻撤掉过渡幕，确保主窗露出来时直接是干净的详情页/首页
        let _ = app.emit(
            "mpv-integrated-phase",
            json!({ "phase": "idle", "reason": reason }),
        );

        // 3) 先让 mpv 停播（触发进度结算 & 倍速落盘）；若在全屏态则一并退出全屏以免残留状态
        if let Some(sess) = app.state::<crate::AppState>().mpv.lock().await.clone() {
            if is_fs {
                sess.command_no_reply(json!(["set", "fullscreen", "no"])).await;
            }
            sess.command_no_reply(json!(["stop"])).await;
        }

        // 4) 主窗无动画对齐到 mpv 的最终位置并置前显形（此时 mpv 仍在下方垫底，绝不闪桌面！）
        if let Some(main_hwnd) = main_hwnd_of(&app) {
            win32::set_dwm_transitions_disabled(main_hwnd, true);
            win32::apply_restore_target(main_hwnd, target);
            win32::bring_to_front_clean(main_hwnd);
            // 等 35ms 让 DWM 把主窗盖在最前面后再隐藏 mpv
            tokio::time::sleep(std::time::Duration::from_millis(35)).await;
            win32::set_dwm_transitions_disabled(main_hwnd, false);
        }

        // 5) 隐藏 mpv 窗口进入热驻留（关动画防止关闭残影）
        if let Some(h) = mpv_hwnd {
            win32::set_dwm_transitions_disabled(h, true);
            win32::hide_window(h);
            win32::set_dwm_transitions_disabled(h, false);
        }
    }

    #[cfg(not(target_os = "windows"))]
    {
        let _ = (app, reason);
    }
}

/// 兜底：当 mpv 进程意外退出（Alt+F4 / 外部强杀 / 崩溃）时，用最后记录的几何把主窗恢复出来。
pub fn on_mpv_died(app: &AppHandle) {
    #[cfg(target_os = "windows")]
    {
        let (was_active, tracked_rect, tracked_normal, tracked_max) = {
            let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            let active = matches!(g.phase, Phase::Entering | Phase::Playing);
            g.seq = g.seq.wrapping_add(1);
            g.phase = Phase::Idle;
            g.mpv_pid = None;
            g.mpv_hwnd = None;
            g.fullscreen = false;
            g.parked = false;
            (active, g.last_rect, g.last_normal_rect, g.last_maximized)
        };
        win32::stop_location_hook();
        if !was_active {
            return;
        }
        let target = resolve_restore_target(
            None,
            false,
            false,
            false,
            tracked_rect,
            tracked_normal,
            tracked_max,
        );
        crate::libmpv::trace(&format!(
            "[integrated] mpv 进程退出兜底恢复主窗 target={target:?}"
        ));
        let _ = app.emit(
            "mpv-integrated-phase",
            json!({ "phase": "idle", "reason": "mpv-died" }),
        );
        if let Some(main_hwnd) = main_hwnd_of(app) {
            win32::set_dwm_transitions_disabled(main_hwnd, true);
            win32::apply_restore_target(main_hwnd, target);
            win32::bring_to_front_clean(main_hwnd);
            win32::set_dwm_transitions_disabled(main_hwnd, false);
        }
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
            win32::bring_to_front_clean(h);
            return true;
        }
        false
    }
    #[cfg(not(target_os = "windows"))]
    {
        false
    }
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
        g.fullscreen = false;
        g.parked = false;
    }
    #[cfg(target_os = "windows")]
    win32::stop_location_hook();
}

fn current_seq() -> u64 {
    state_cell().lock().unwrap_or_else(|e| e.into_inner()).seq
}

fn main_hwnd_of(app: &AppHandle) -> Option<isize> {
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

fn capture_main_snapshot(app: &AppHandle) -> Option<WindowSnapshot> {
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
        Some(WindowSnapshot {
            rect,
            normal_rect,
            maximized,
        })
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = app;
        None
    }
}

fn ensure_main_visible_fallback(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.show();
        let _ = w.unminimize();
        let _ = w.set_focus();
    }
}

// ───────────────────────── Windows 底层实现 ─────────────────────────

#[cfg(target_os = "windows")]
mod win32 {
    use super::{state_cell, RestoreTarget, WinRect, WindowSnapshot};
    use windows_sys::Win32::Foundation::{BOOL, HWND, LPARAM, RECT};
    use windows_sys::Win32::Graphics::Dwm::DwmSetWindowAttribute;
    use windows_sys::Win32::System::Threading::GetCurrentThreadId;
    use windows_sys::Win32::UI::Accessibility::{SetWinEventHook, UnhookWinEvent, HWINEVENTHOOK};
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        EnumWindows, GetMessageW, GetWindowPlacement, GetWindowRect, GetWindowThreadProcessId,
        IsIconic, IsWindow, IsWindowVisible, IsZoomed, PostThreadMessageW, SetForegroundWindow,
        SetWindowPlacement, SetWindowPos, ShowWindow, EVENT_OBJECT_LOCATIONCHANGE, HWND_NOTOPMOST,
        HWND_TOP, HWND_TOPMOST, MSG, OBJID_WINDOW, SWP_NOACTIVATE, SWP_NOMOVE, SWP_NOSIZE,
        SWP_NOZORDER, SWP_SHOWWINDOW, SW_HIDE, SW_RESTORE, SW_SHOWMAXIMIZED, SW_SHOWNORMAL,
        WINDOWPLACEMENT, WINEVENT_OUTOFCONTEXT, WINEVENT_SKIPOWNPROCESS, WM_QUIT,
    };

    const DWMWA_TRANSITIONS_FORCEDISABLED: u32 = 3;
    const DWMWA_CLOAK: u32 = 13;

    pub fn is_valid_window(hwnd: isize) -> bool {
        hwnd != 0 && unsafe { IsWindow(hwnd as _) != 0 }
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

    /// 无常驻置顶副作用的强力置前：先 TOPMOST 压到旧窗正上方，激活焦点后立刻降回 NOTOPMOST。
    pub fn bring_to_front_clean(hwnd: isize) {
        unsafe {
            SetWindowPos(
                hwnd as _,
                HWND_TOPMOST,
                0,
                0,
                0,
                0,
                SWP_NOMOVE | SWP_NOSIZE | SWP_SHOWWINDOW,
            );
            SetForegroundWindow(hwnd as _);
            SetWindowPos(
                hwnd as _,
                HWND_NOTOPMOST,
                0,
                0,
                0,
                0,
                SWP_NOMOVE | SWP_NOSIZE,
            );
        }
    }

    /// 把窗口精确对齐到主窗快照（用于进入播放时的 mpv 窗口落位）。
    pub fn align_window_to_snapshot(hwnd: isize, snap: WindowSnapshot, show: bool) {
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
                    let mut wp: WINDOWPLACEMENT = std::mem::zeroed();
                    wp.length = std::mem::size_of::<WINDOWPLACEMENT>() as u32;
                    if GetWindowPlacement(hwnd as _, &mut wp) != 0 {
                        wp.rcNormalPosition = RECT {
                            left: nr.left,
                            top: nr.top,
                            right: nr.right,
                            bottom: nr.bottom,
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
                    snap.rect.left,
                    snap.rect.top,
                    snap.rect.width(),
                    snap.rect.height(),
                    flags,
                );
                if show {
                    ShowWindow(hwnd as _, SW_SHOWNORMAL);
                }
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
        found: Option<isize>,
    }

    /// 按 PID 找 mpv 顶层窗口（复用已存在 `mpvwin` 语义，优先选可见的 mpv 主窗）。
    unsafe extern "system" fn enum_mpv_proc(hwnd: HWND, lparam: LPARAM) -> BOOL {
        let ctx = unsafe { &mut *(lparam as *mut FindCtx) };
        let mut proc_id: u32 = 0;
        unsafe {
            GetWindowThreadProcessId(hwnd, &mut proc_id);
            if proc_id == ctx.pid && IsWindowVisible(hwnd) != 0 {
                // 过滤 0×0 隐藏辅助消息窗，只认真正的视频主窗
                let mut rc = RECT {
                    left: 0,
                    top: 0,
                    right: 0,
                    bottom: 0,
                };
                if GetWindowRect(hwnd, &mut rc) != 0 && (rc.right - rc.left) >= 100 {
                    ctx.found = Some(hwnd as isize);
                    return 0;
                }
            }
        }
        1
    }

    pub fn find_mpv_hwnd_any(pid: u32) -> Option<isize> {
        let mut ctx = FindCtx { pid, found: None };
        unsafe {
            EnumWindows(Some(enum_mpv_proc), &mut ctx as *mut FindCtx as LPARAM);
        }
        ctx.found
    }

    /// WinEventHook 回调：mpv 移动/缩放/最大化时实时刷新 `last_rect` / `last_maximized`。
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
        let Ok(mut g) = state_cell().try_lock() else {
            return;
        };
        if g.mpv_hwnd != Some(h) || g.fullscreen || g.parked {
            return;
        }
        if unsafe { IsWindowVisible(hwnd) == 0 || IsIconic(hwnd) != 0 } {
            return;
        }
        if let Some(rc) = get_window_rect(h).filter(|r| r.is_valid()) {
            let zoomed = is_zoomed(h);
            g.last_rect = Some(rc);
            g.last_maximized = zoomed;
            if !zoomed {
                g.last_normal_rect = Some(rc);
            }
        }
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
                crate::libmpv::trace("[integrated] SetWinEventHook 安装失败（退化为退出时现场采样）");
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
}

// ───────────────────────── 单测（纯逻辑，零外部依赖） ─────────────────────────

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn win_rect_formats_positive_and_negative_monitor_coords() {
        let main_mon = WinRect {
            left: 120,
            top: 80,
            right: 1560,
            bottom: 980,
        };
        assert_eq!(main_mon.to_mpv_geometry(), "1440x900+120+80");

        // 左侧副屏：X 坐标为负，mpv --geometry 必须直接写 `-1600` 而非 `+-1600`
        let left_mon = WinRect {
            left: -1600,
            top: 50,
            right: -160,
            bottom: 950,
        };
        assert_eq!(left_mon.to_mpv_geometry(), "1440x900-1600+50");
    }

    #[test]
    fn win_rect_rejects_minimized_fake_coords_and_tiny_boxes() {
        let minimized = WinRect {
            left: -32000,
            top: -32000,
            right: -31840,
            bottom: -31972,
        };
        assert!(!minimized.is_valid());
        let tiny = WinRect {
            left: 0,
            top: 0,
            right: 50,
            bottom: 50,
        };
        assert!(!tiny.is_valid());
    }

    #[test]
    fn startup_args_include_no_keepaspect_and_exact_geometry() {
        let snap = WindowSnapshot {
            rect: WinRect {
                left: 100,
                top: 60,
                right: 1540,
                bottom: 960,
            },
            normal_rect: None,
            maximized: false,
        };
        let args = mpv_startup_args(Some(snap));
        assert!(args.contains(&"--no-keepaspect-window".to_string()));
        assert!(args.contains(&"--script-opts-append=anibox_integrated-enabled=yes".to_string()));
        assert!(args.contains(&"--geometry=1440x900+100+60".to_string()));
        assert!(!args.iter().any(|a| a.contains("window-maximized")));
    }

    #[test]
    fn startup_args_preserve_maximized_state_and_monitor_anchor() {
        let snap = WindowSnapshot {
            rect: WinRect {
                left: 1920,
                top: 0,
                right: 3840,
                bottom: 1040,
            },
            normal_rect: Some(WinRect {
                left: 2000,
                top: 80,
                right: 3440,
                bottom: 980,
            }),
            maximized: true,
        };
        let args = mpv_startup_args(Some(snap));
        assert!(args.contains(&"--window-maximized=yes".to_string()));
        assert!(args.contains(&"--geometry=1920x1040+1920+0".to_string()));
    }

    #[test]
    fn restore_uses_live_dragged_rect_in_normal_mode() {
        let dragged = WinRect {
            left: 500,
            top: 200,
            right: 1940,
            bottom: 1100,
        };
        let old = WinRect {
            left: 100,
            top: 100,
            right: 1540,
            bottom: 1000,
        };
        let target = resolve_restore_target(
            Some(dragged),
            false,
            false,
            false,
            Some(old),
            Some(old),
            false,
        );
        assert_eq!(target, RestoreTarget::Normal(dragged));
    }

    #[test]
    fn restore_ignores_fullscreen_rect_and_returns_to_pre_fullscreen_geometry() {
        let fullscreen_rect = WinRect {
            left: 0,
            top: 0,
            right: 3840,
            bottom: 2160,
        };
        let pre_fs = WinRect {
            left: 240,
            top: 120,
            right: 1680,
            bottom: 1020,
        };
        let target = resolve_restore_target(
            Some(fullscreen_rect),
            false,
            false,
            true,
            Some(pre_fs),
            Some(pre_fs),
            false,
        );
        assert_eq!(target, RestoreTarget::Normal(pre_fs));

        // 若进入全屏前是最大化态，退播应恢复最大化而非普通窗
        let target_max = resolve_restore_target(
            Some(fullscreen_rect),
            false,
            false,
            true,
            Some(pre_fs),
            Some(pre_fs),
            true,
        );
        assert_eq!(
            target_max,
            RestoreTarget::Maximized {
                anchor_rect: Some(pre_fs),
                normal_rect: Some(pre_fs),
            }
        );
    }

    #[test]
    fn restore_ignores_minimized_fake_rect() {
        let fake = WinRect {
            left: -32000,
            top: -32000,
            right: -31840,
            bottom: -31972,
        };
        let tracked = WinRect {
            left: 300,
            top: 150,
            right: 1740,
            bottom: 1050,
        };
        let target = resolve_restore_target(
            Some(fake),
            false,
            true,
            false,
            Some(tracked),
            Some(tracked),
            false,
        );
        assert_eq!(target, RestoreTarget::Normal(tracked));
    }
}
