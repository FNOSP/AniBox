//! 软件内一体播放几何模型、启动 16:9 适配、状态机结构与恢复目标决策。

use std::sync::{Mutex, OnceLock};
use tokio::sync::Notify;
#[cfg(target_os = "windows")]
use super::win32;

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

    /// 按工作区最大占比等比收边，保证 4K / 4:3 / 竖屏等片源绝不超出屏幕工作区
    /// （防止顶栏右上角关闭 `✗` 或底栏导航条被撑到屏幕边缘外侧）。
    pub fn fit_within_area(
        width: i32,
        height: i32,
        clamp_area: Option<WinRect>,
    ) -> (i32, i32) {
        let mut w = width.max(200) as f64;
        let mut h = height.max(160) as f64;
        if let Some(area) = clamp_area.filter(|a| a.width() >= 200 && a.height() >= 160) {
            let max_w = (area.width() as f64 * 0.96).max(200.0);
            let max_h = (area.height() as f64 * 0.96).max(160.0);
            if w > max_w || h > max_h {
                let scale = (max_w / w).min(max_h / h);
                w *= scale;
                h *= scale;
            }
        }
        ((w.round() as i32).max(200), (h.round() as i32).max(160))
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
pub(super) enum Phase {
    Idle,
    /// 已起播、主窗正在显示无缝过渡幕，等待 mpv 就位交接。
    Entering,
    /// mpv 已原位盖稳且主窗已隐藏，处于单窗播放态。
    Playing,
}

#[derive(Default)]
pub(super) struct IntegratedState {
    pub(super) phase: Phase,
    pub(super) seq: u64,
    /// 进入播放过渡开始时刻：确保本地秒开时前端影院熄灯动画也至少播完 250ms 不突兀跳帧。
    pub(super) entered_at: Option<std::time::Instant>,
    /// 当前这次进播是否已收到 `file-loaded`（避免比 `reveal_impl` 抢先到达时白等超时）。
    pub(super) file_loaded: bool,
    pub(super) mpv_pid: Option<u32>,
    pub(super) mpv_hwnd: Option<isize>,
    pub(super) fullscreen: bool,
    pub(super) last_rect: Option<WinRect>,
    pub(super) last_normal_rect: Option<WinRect>,
    pub(super) last_maximized: bool,
    /// 进入播放前主窗（非最大化态）的原始宽高：退出时保住主窗尺寸，避免被 16:9 / 21:9 视频窗压扁。
    pub(super) enter_main_size: Option<(i32, i32)>,
    /// 上一次施加圆角裁剪的缓存 `(hwnd, width, height, radius)`；`None` 表示当前无圆角裁剪。
    pub(super) rgn_state: Option<(isize, i32, i32, i32)>,
    /// 当前是否处于热驻留隐藏态（mpv 进程活着但窗口已 `SW_HIDE`）。
    pub(super) parked: bool,
    /// WinEventHook 线程 ID，用于干净退出消息循环。
    pub(super) hook_thread_id: Option<u32>,
}

impl Default for Phase {
    fn default() -> Self {
        Phase::Idle
    }
}

pub(super) fn state_cell() -> &'static Mutex<IntegratedState> {
    static CELL: OnceLock<Mutex<IntegratedState>> = OnceLock::new();
    CELL.get_or_init(|| Mutex::new(IntegratedState::default()))
}

pub(super) fn loaded_notify() -> &'static Notify {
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
            // 配合 keepaspect-window=yes：遇到 4K / 4:3 / 竖屏片源时限制自动适配不超过工作区 94%，
            // 避免窗口被撑出屏幕导致右上角关闭 ✗ 与底栏导航条落出可见区。
            args.push("--autofit-larger=94%x94%".to_string());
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

