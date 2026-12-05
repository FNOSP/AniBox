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

    /// 中心点物理坐标。
    pub fn center(&self) -> (i32, i32) {
        (
            self.left + self.width() / 2,
            self.top + self.height() / 2,
        )
    }

    /// 以 `(cx, cy)` 为中心构造给定宽高的矩形，并在给定工作区内做安全钳制（防顶出屏幕）。
    pub fn centered_at(
        cx: i32,
        cy: i32,
        width: i32,
        height: i32,
        clamp_area: Option<WinRect>,
    ) -> Self {
        let w = width.max(200);
        let h = height.max(160);
        let mut left = cx - w / 2;
        let mut top = cy - h / 2;
        if let Some(area) = clamp_area.filter(|a| a.width() >= 200 && a.height() >= 160) {
            if w <= area.width() {
                left = left.clamp(area.left, area.right - w);
            } else {
                left = area.left;
            }
            if h <= area.height() {
                top = top.clamp(area.top, area.bottom - h);
            } else {
                top = area.top;
            }
        }
        Self {
            left,
            top,
            right: left + w,
            bottom: top + h,
        }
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
    pub work_area: Option<WinRect>,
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
    /// 进入播放过渡开始时刻：确保本地秒开时前端影院熄灯动画也至少播完 250ms 不突兀跳帧。
    entered_at: Option<std::time::Instant>,
    /// 当前这次进播是否已收到 `file-loaded`（避免比 `reveal_impl` 抢先到达时白等超时）。
    file_loaded: bool,
    mpv_pid: Option<u32>,
    mpv_hwnd: Option<isize>,
    fullscreen: bool,
    last_rect: Option<WinRect>,
    last_normal_rect: Option<WinRect>,
    last_maximized: bool,
    /// 进入播放前主窗（非最大化态）的原始宽高：退出时保住主窗尺寸，避免被 16:9 / 21:9 视频窗压扁。
    enter_main_size: Option<(i32, i32)>,
    /// 上一次施加圆角裁剪的缓存 `(hwnd, width, height, radius)`；`None` 表示当前无圆角裁剪。
    rgn_state: Option<(isize, i32, i32, i32)>,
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

/// 纯函数：计算应用主窗口启动时的目标物理矩形——**标准 16:9 比例、占整个屏幕 60%、屏幕居中**。
///
/// 这样主窗既与标准 16:9 影视内容 1:1 同比例（进退播放零上下黑边、外框零跳动），又保持紧凑精致的桌面画框比例：
///   · 4K 屏 (3840×2160) → 2304×1296（逻辑 1536×864 @150% DPI）居中；
///   · 2K 屏 (2560×1440) → 1536×864 居中；
///   · 1080p 屏 (1920×1080) → 保底 1280×720（720p 舒适阅读下限，不超过工作区 90%）居中；
///   · 非 16:9 屏（如 16:10 / 21:9）在屏幕 60% 包围盒内严格内切 16:9，且不超过工作区 90%。
pub fn compute_startup_window_rect(monitor_size: (i32, i32), work_area: WinRect) -> WinRect {
    const ASPECT: f64 = 16.0 / 9.0;
    const SCREEN_RATIO: f64 = 0.60;
    const WORK_MAX_RATIO: f64 = 0.90;
    const MIN_COMFORT_W: f64 = 1280.0;

    let (mw, mh) = (monitor_size.0.max(640), monitor_size.1.max(360));
    let mut box_w = (mw as f64 * SCREEN_RATIO).max(MIN_COMFORT_W);
    let mut box_h = (mh as f64 * SCREEN_RATIO).max(MIN_COMFORT_W / ASPECT);
    if work_area.width() >= 640 && work_area.height() >= 360 {
        box_w = box_w.min(work_area.width() as f64 * WORK_MAX_RATIO);
        box_h = box_h.min(work_area.height() as f64 * WORK_MAX_RATIO);
    }

    let mut w = box_w;
    let mut h = w / ASPECT;
    if h > box_h {
        h = box_h;
        w = h * ASPECT;
    }

    // 尽量对齐偶数像素，保证 16:9 比例与高清渲染最工整
    let mut pw = (w.round() as i32).max(960);
    let mut ph = ((pw as f64 / ASPECT).round() as i32).max(540);
    if pw % 2 != 0 {
        pw -= 1;
        ph = ((pw as f64 / ASPECT).round() as i32).max(540);
    }
    if ph % 2 != 0 {
        ph -= 1;
    }

    let (cx, cy) = work_area.center();
    WinRect::centered_at(cx, cy, pw, ph, Some(work_area))
}

/// 同步 Windows WebView2 控制器的底层可见态（`ICoreWebView2Controller::SetIsVisible`）。
///
/// Tauri 的 `WebviewWindow::hide()` 只对宿主 HWND 调了 `SW_HIDE`，不会通知 WebView2 内核停止
/// 合成与帧提交（实测 `document.hidden` 仍为 `false`、`gpu-process` 仍在烧 15%+ GPU 与 6%+ CPU）。
/// 在隐藏主窗后同步置 `SetIsVisible(false)`，Chromium 才会真正停止渲染并触发后台显存/工作集回收；
/// 恢复显示主窗前必须先置 `SetIsVisible(true)` 以确保零白屏瞬时衔接。
pub fn set_main_webview_visible(w: &tauri::WebviewWindow, visible: bool) {
    #[cfg(target_os = "windows")]
    {
        let _ = w.with_webview(move |wv| unsafe {
            let _ = wv.controller().SetIsVisible(visible.into());
        });
        if !visible {
            unsafe {
                use windows_sys::Win32::System::Threading::{
                    GetCurrentProcess, SetProcessWorkingSetSize,
                };
                let _ = SetProcessWorkingSetSize(GetCurrentProcess(), usize::MAX, usize::MAX);
            }
        }
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = (w, visible);
    }
}

/// 启动阶段（窗口 `visible: false` 尚未 show 前）将主窗口调整为标准 16:9、占屏幕 60%、工作区居中。
pub fn apply_startup_16_9_geometry(win: &tauri::WebviewWindow) {
    #[cfg(target_os = "windows")]
    {
        let Ok(hwnd) = win.hwnd() else { return };
        let h = hwnd.0 as isize;
        let Some((mon_size, work_area)) = win32::get_monitor_metrics(h) else {
            return;
        };
        let target = compute_startup_window_rect(mon_size, work_area);
        win32::place_hidden_window(h, target);
        crate::libmpv::trace(&format!(
            "[mpv/integrated] 主窗初始化 16:9 60% 居中：{}x{}+{}+{}（屏幕 {}x{}，工作区 {}x{}）",
            target.width(),
            target.height(),
            target.left,
            target.top,
            mon_size.0,
            mon_size.1,
            work_area.width(),
            work_area.height()
        ));
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = win;
    }
}

/// 纯函数：由主窗矩形推算无上下黑边的 16:9 起播窗口矩形（与主窗同宽同中心）。
///
/// 原因：AniBox 主窗默认 1440×900（16:10），直接按 16:10 锁定 mpv 会让 16:9 影片
/// 上下各多出 ~45px 黑边。按主窗物理宽度 × 16:9 反推高度并居中于主窗原位（超工作区 94%
/// 时等比收边），16:9 片源零黑边；再配合 mpv 原生 `keepaspect-window=yes`，21:9 电影与
/// 4:3 老番也会自动贴合真实比例、零黑边。
pub fn compute_play_rect(main_rect: WinRect, work_area: Option<WinRect>) -> WinRect {
    const ASPECT: f64 = 16.0 / 9.0;
    const AREA_USE: f64 = 0.94;
    let mut w = main_rect.width().max(320) as f64;
    let mut h = w / ASPECT;
    if let Some(area) = work_area.filter(|a| a.width() >= 320 && a.height() >= 200) {
        let max_w = area.width() as f64 * AREA_USE;
        let max_h = area.height() as f64 * AREA_USE;
        if w > max_w {
            w = max_w;
            h = w / ASPECT;
        }
        if h > max_h {
            h = max_h;
            w = h * ASPECT;
        }
    }
    let (cx, cy) = main_rect.center();
    WinRect::centered_at(
        cx,
        cy,
        (w.round() as i32).max(320),
        (h.round() as i32).max(180),
        work_area,
    )
}

/// 纯函数：根据主窗快照构造一体模式专属的 mpv 启动参数。
///
/// - 不传 `--no-keepaspect-window`（保留 mpv 原生 `keepaspect-window=yes`）：
///   窗口化起播按主窗宽度 × 16:9 居中打开，16:9 / 21:9 / 4:3 片源均严丝合缝零黑边。
/// - 始终带 `--script-opts-append=anibox_integrated-enabled=yes`：激活右上角 ✕ 原位退播。
pub fn mpv_startup_args(snap: Option<WindowSnapshot>) -> Vec<String> {
    let mut args = vec!["--script-opts-append=anibox_integrated-enabled=yes".to_string()];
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
            let play = compute_play_rect(s.rect, s.work_area);
            args.push(format!("--geometry={}", play.to_mpv_geometry()));
        }
    }
    args
}

/// 纯函数：裁决退出播放时主窗口要恢复到的目标位置/形态。
///
/// 核心不变量：
///   · 正常窗口化/最大化态下，优先采用退出那一刻实测的 `live_rect` / `live_maximized`；
///   · **全屏或最小化态下，绝不采用 `live_rect`**（全屏矩形会盖住任务栏，最小化是 -32000 假坐标），
///     而是回退到进入全屏/最小化前追踪记录的 `tracked_*`；
///   · 当提供了 `enter_main_size`（进入播放前主窗原始宽高）时，普通窗口还原会以 mpv 此刻中心点
///     为中心、保持主窗原本宽高（并钳制在工作区内），既跟随用户拖动/跨屏位置，又绝不把主窗压成
///     16:9 / 21:9 扁条。
#[allow(clippy::too_many_arguments)]
pub fn resolve_restore_target(
    live_rect: Option<WinRect>,
    live_maximized: bool,
    live_minimized: bool,
    is_fullscreen: bool,
    tracked_rect: Option<WinRect>,
    tracked_normal: Option<WinRect>,
    tracked_maximized: bool,
    enter_main_size: Option<(i32, i32)>,
    restore_work_area: Option<WinRect>,
) -> RestoreTarget {
    let valid_live = live_rect.filter(|r| r.is_valid());
    let valid_tracked = tracked_rect.filter(|r| r.is_valid());
    let valid_normal = tracked_normal.filter(|r| r.is_valid());
    let main_sz = enter_main_size.filter(|&(w, h)| w >= 320 && h >= 240);

    let fit_main = |anchor: WinRect| -> WinRect {
        if let Some((mw, mh)) = main_sz {
            let (cx, cy) = anchor.center();
            WinRect::centered_at(cx, cy, mw, mh, restore_work_area)
        } else {
            anchor
        }
    };

    if !is_fullscreen && !live_minimized {
        if live_maximized {
            return RestoreTarget::Maximized {
                anchor_rect: valid_live.or(valid_tracked),
                normal_rect: valid_normal.map(fit_main),
            };
        }
        if let Some(r) = valid_live {
            return RestoreTarget::Normal(fit_main(r));
        }
    }

    if tracked_maximized {
        RestoreTarget::Maximized {
            anchor_rect: valid_tracked.or(valid_live),
            normal_rect: valid_normal.map(fit_main),
        }
    } else if let Some(r) = valid_normal.or(valid_tracked) {
        RestoreTarget::Normal(fit_main(r))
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

async fn reveal_impl(app: AppHandle, pid: u32, seq: u64, is_reuse: bool) {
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
                // 取 mpv 此刻已被 keepaspect-window 贴合好的真实宽高，仅按主窗最新中心做对称居中
                let live_mpv = win32::get_window_rect(mpv_hwnd).filter(|r| r.is_valid());
                let fallback = compute_play_rect(s.rect, s.work_area);
                let (w, h) = match live_mpv {
                    Some(r) => (r.width(), r.height()),
                    None => (fallback.width(), fallback.height()),
                };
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
async fn restore_main_on_ui_thread(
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
async fn ensure_main_foreground_on_ui_thread(app: &AppHandle, reenable_dwm: bool) -> bool {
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
async fn guard_foreground_after_exit(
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

// ───────────────────────── Windows 底层实现 ─────────────────────────

#[cfg(target_os = "windows")]
mod win32 {
    use super::{compute_play_rect, state_cell, RestoreTarget, WinRect, WindowSnapshot};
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
    fn compute_play_rect_matches_16_9_and_centers_on_main_window() {
        // 默认主窗 1440x900 (16:10) → 播放窗同宽 1440x810 (16:9)，上下对称缩进 45px 零黑边
        let main = WinRect {
            left: 240,
            top: 90,
            right: 1680,
            bottom: 990,
        };
        let wa = WinRect {
            left: 0,
            top: 0,
            right: 1920,
            bottom: 1040,
        };
        let play = compute_play_rect(main, Some(wa));
        assert_eq!(play.width(), 1440);
        assert_eq!(play.height(), 810);
        assert_eq!(play.left, 240);
        assert_eq!(play.top, 135);
        assert_eq!(play.center(), main.center());
    }

    #[test]
    fn startup_args_use_16_9_geometry_and_keep_native_keepaspect() {
        let snap = WindowSnapshot {
            rect: WinRect {
                left: 100,
                top: 60,
                right: 1540,
                bottom: 960,
            },
            normal_rect: None,
            work_area: Some(WinRect {
                left: 0,
                top: 0,
                right: 1920,
                bottom: 1040,
            }),
            maximized: false,
        };
        let args = mpv_startup_args(Some(snap));
        assert!(!args.iter().any(|a| a.contains("no-keepaspect-window")));
        assert!(args.contains(&"--script-opts-append=anibox_integrated-enabled=yes".to_string()));
        assert!(args.contains(&"--geometry=1440x810+100+105".to_string()));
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
            work_area: Some(WinRect {
                left: 1920,
                top: 0,
                right: 3840,
                bottom: 1040,
            }),
            maximized: true,
        };
        let args = mpv_startup_args(Some(snap));
        assert!(args.contains(&"--window-maximized=yes".to_string()));
        assert!(args.contains(&"--geometry=1920x1040+1920+0".to_string()));
    }

    #[test]
    fn restore_centers_original_main_size_at_dragged_mpv_position() {
        // 播放窗（如 21:9 电影 1440x600）被拖到新中心 (1220, 600)
        let dragged = WinRect {
            left: 500,
            top: 300,
            right: 1940,
            bottom: 900,
        };
        let old = WinRect {
            left: 100,
            top: 100,
            right: 1540,
            bottom: 1000,
        };
        let wa = WinRect {
            left: 0,
            top: 0,
            right: 2560,
            bottom: 1400,
        };
        let target = resolve_restore_target(
            Some(dragged),
            false,
            false,
            false,
            Some(old),
            Some(old),
            false,
            Some((1440, 900)),
            Some(wa),
        );
        // 恢复主窗应维持 1440x900 原始舒适比例，且居中于拖动后的新位置 (1220, 600)
        assert_eq!(
            target,
            RestoreTarget::Normal(WinRect {
                left: 500,
                top: 150,
                right: 1940,
                bottom: 1050,
            })
        );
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
            bottom: 930,
        };
        let wa = WinRect {
            left: 0,
            top: 0,
            right: 3840,
            bottom: 2100,
        };
        let target = resolve_restore_target(
            Some(fullscreen_rect),
            false,
            false,
            true,
            Some(pre_fs),
            Some(pre_fs),
            false,
            Some((1440, 900)),
            Some(wa),
        );
        assert_eq!(
            target,
            RestoreTarget::Normal(WinRect {
                left: 240,
                top: 75,
                right: 1680,
                bottom: 975,
            })
        );

        // 若进入全屏前是最大化态，退播应恢复最大化而非普通窗
        let target_max = resolve_restore_target(
            Some(fullscreen_rect),
            false,
            false,
            true,
            Some(pre_fs),
            Some(pre_fs),
            true,
            Some((1440, 900)),
            Some(wa),
        );
        assert_eq!(
            target_max,
            RestoreTarget::Maximized {
                anchor_rect: Some(pre_fs),
                normal_rect: Some(WinRect {
                    left: 240,
                    top: 75,
                    right: 1680,
                    bottom: 975,
                }),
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
            None,
            None,
        );
        assert_eq!(target, RestoreTarget::Normal(tracked));
    }

    #[test]
    fn clear_stale_session_preserves_entering_seq_and_phase() {
        // 回归测试：第二次起播时若旧一体会话已死，launch_mpv 清理旧句柄绝不能破坏本轮 begin_enter 的 seq/phase
        let saved_seq = {
            let mut g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            g.seq = g.seq.wrapping_add(1);
            g.phase = Phase::Entering;
            g.mpv_pid = Some(99999);
            g.mpv_hwnd = Some(12345);
            g.seq
        };
        clear_stale_session();
        {
            let g = state_cell().lock().unwrap_or_else(|e| e.into_inner());
            assert_eq!(g.seq, saved_seq);
            assert_eq!(g.phase, Phase::Entering);
            assert_eq!(g.mpv_pid, None);
            assert_eq!(g.mpv_hwnd, None);
        }
        reset_and_stop_hook();
    }

    #[test]
    fn startup_window_rect_is_16_9_and_60_percent_centered() {
        // 4K 屏 (3840x2160, 任务栏 72px) → 2304x1296（逻辑 1536x864 @150%）严格 16:9，居中于工作区
        let wa_4k = WinRect {
            left: 0,
            top: 0,
            right: 3840,
            bottom: 2088,
        };
        let r4k = compute_startup_window_rect((3840, 2160), wa_4k);
        assert_eq!(r4k.width(), 2304);
        assert_eq!(r4k.height(), 1296);
        assert_eq!(r4k.center(), wa_4k.center());

        // 2K 屏 (2560x1440, 任务栏 48px) → 1536x864 严格 16:9，居中于工作区
        let wa_2k = WinRect {
            left: 0,
            top: 0,
            right: 2560,
            bottom: 1392,
        };
        let r2k = compute_startup_window_rect((2560, 1440), wa_2k);
        assert_eq!(r2k.width(), 1536);
        assert_eq!(r2k.height(), 864);
        assert_eq!(r2k.center(), wa_2k.center());

        // 1080p 屏 (1920x1080, 任务栏 40px) → 保底 1280x720 严格 16:9，居中于工作区
        let wa_1080 = WinRect {
            left: 0,
            top: 0,
            right: 1920,
            bottom: 1040,
        };
        let r1080 = compute_startup_window_rect((1920, 1080), wa_1080);
        assert_eq!(r1080.width(), 1280);
        assert_eq!(r1080.height(), 720);
        assert_eq!(r1080.center(), wa_1080.center());

        // 21:9 带鱼屏 (3440x1440) → 受 60% 高度 864 约束，内切严格 16:9 = 1536x864
        let wa_uw = WinRect {
            left: 0,
            top: 0,
            right: 3440,
            bottom: 1400,
        };
        let ruw = compute_startup_window_rect((3440, 1440), wa_uw);
        assert_eq!(ruw.width(), 1536);
        assert_eq!(ruw.height(), 864);
        assert_eq!(ruw.center(), wa_uw.center());

        // 16:10 屏 (2560x1600) → 宽 60% = 1536，严格 16:9 = 1536x864
        let wa_1610 = WinRect {
            left: 0,
            top: 0,
            right: 2560,
            bottom: 1540,
        };
        let r1610 = compute_startup_window_rect((2560, 1600), wa_1610);
        assert_eq!(r1610.width(), 1536);
        assert_eq!(r1610.height(), 864);
        assert_eq!(r1610.center(), wa_1610.center());
    }
}
