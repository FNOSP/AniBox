//! mpv 请求头归一化、窗口归属绑定与横/竖屏启动窗口几何计算。

use serde_json::json;
use tauri::{AppHandle, Manager};

/// [lc-1621] 归一化在线源 HTTP 头：去空白、滤空值，并额外拼出 `http-header-fields` 串。
///
/// 返回 `(referrer, user_agent, header_fields)`，供两处共用：
///   ① 新建 mpv 会话时 → `http_header_args()` 拼成命令行参数；
///   ② 复用 mpv 会话时 → IPC `set referrer/user-agent/http-header-fields`。
/// 两处必须用**同一套**头，否则「首次播」（新建）与「连续播下一集」（复用）表现不一致。
///
/// [lc-1748] `http-header-fields` 的两条硬约束（本机 mpv 实测，探针见 tests/artifacts）：
///   ① **字段间分隔符必须是 `,`（不带空格）**——`, ` 会让第二个字段带前导空格，
///     ffmpeg 拼请求头时把它按 obs-fold 折进上一个头的值里：实测 `Referer` 变成
///     `"https://x/\r\n User-Agent: …"`，防盗链 CDN 看到**畸形 Referer** 直接
///     403/404（这是「同源 Kazumi 能播、AniBox 显示 404 / 播放失败」的主根因）；
///   ② **User-Agent 绝不能进 http-header-fields**——UA 值自带逗号
///     （`KHTML, like Gecko`），mpv 的 string-list 按逗号切分会把 UA 撕成碎字段。
///     UA 由 `--user-agent` / IPC `user-agent` 单独下发即可（实测 ffmpeg(hls) 的
///     **分片**请求同样带上，不需要在 header-fields 里重复）。
/// 值里含逗号的头一律不进 http-header-fields（进去了必然被撕碎，宁缺毋滥）。
#[allow(dead_code)]
pub fn normalize_http_headers(
    referrer: Option<&str>,
    ua: Option<&str>,
) -> (Option<String>, Option<String>, Option<String>) {
    normalize_http_headers_extra(referrer, ua, &[])
}

/// [lc-2230] 带额外头版本：某些源（夸克转码 HLS）在播放请求上**必须**带账号 Cookie，
/// 而 Cookie 不能进 URL。这类头只能随 `http-header-fields` 下发。
///
/// 与 Referer 同一套过滤规则：值里含逗号的头一律丢弃（会被 mpv 的 string-list 撕碎，
/// 变成畸形头反而害了整个请求）；`User-Agent` / `Referer` 由专用参数承载，即便误传也跳过。
pub fn normalize_http_headers_extra(
    referrer: Option<&str>,
    ua: Option<&str>,
    extra: &[(String, String)],
) -> (Option<String>, Option<String>, Option<String>) {
    let r = referrer
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);
    let u = ua
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);
    // [lc-1506][lc-1748] http-header-fields：ffmpeg(hls) 的分段请求走它
    // （mpv 的 `referrer` 属性只覆盖部分加载路径，缺了它分段会被源站 403）。
    // 只装「值里没有逗号」的头（见上方两条硬约束），分隔符用 `,`。
    let mut hf: Vec<String> = Vec::new();
    if let Some(r) = &r {
        if !r.contains(',') {
            hf.push(format!("Referer: {r}"));
        }
    }
    for (k, v) in extra {
        let key = k.trim();
        let val = v.trim();
        if key.is_empty() || val.is_empty() || val.contains(',') {
            continue;
        }
        // 这两个有专用参数，重复塞进 header-fields 只会打架
        if key.eq_ignore_ascii_case("user-agent") || key.eq_ignore_ascii_case("referer") {
            continue;
        }
        if hf.iter().any(|h| {
            h.split(':')
                .next()
                .map(|n| n.trim().eq_ignore_ascii_case(key))
                .unwrap_or(false)
        }) {
            continue;
        }
        hf.push(format!("{key}: {val}"));
    }
    let hf = if hf.is_empty() { None } else { Some(hf.join(",")) };
    (r, u, hf)
}

/// [lc-1621] 在线源 HTTP 头 → mpv **命令行参数**（`--referrer` / `--user-agent` /
/// `--http-header-fields`，参数名与 mpv 属性名一致）。
///
/// 为什么走命令行而不是 IPC `set`（对齐库内 `play_item` 的 lc-1559 形态）：
/// `referrer` / `http-header-fields` 只在**打开 URL 那一刻**被读取；而 mpv 启动头几秒
/// 事件循环被脚本/滤镜/D3D 初始化占住，任何 IPC 命令都会卡到秒级（lc-1559 实测）。
/// 「先 idle 启动 + IPC 设头 + IPC loadfile」的老形态 ⇒ 头常常没设上就 loadfile 了 ⇒
/// 源站拒流 ⇒ **窗口起来但播不动、且没有任何报错**。改走启动参数后，
/// mpv 一启动就带着头去加载直链，全程零启动期 IPC。
#[allow(dead_code)]
pub fn http_header_args(referrer: Option<&str>, ua: Option<&str>) -> Vec<String> {
    http_header_args_extra(referrer, ua, &[])
}

/// [lc-2230] 带额外头的命令行参数版本（见 `normalize_http_headers_extra`）。
pub fn http_header_args_extra(
    referrer: Option<&str>,
    ua: Option<&str>,
    extra: &[(String, String)],
) -> Vec<String> {
    let (r, u, hf) = normalize_http_headers_extra(referrer, ua, extra);
    let mut a: Vec<String> = Vec::new();
    if let Some(r) = r {
        a.push(format!("--referrer={r}"));
    }
    if let Some(u) = u {
        a.push(format!("--user-agent={u}"));
    }
    if let Some(hf) = hf {
        a.push(format!("--http-header-fields={hf}"));
    }
    a
}

/// [lc-1907] mpv 窗口 owner 收编（原型 v1，仅 Windows）：把 mpv 独立窗口挂成主窗口的
/// owned window（跟随移动 + DWM 圆角），细节见 `mpvwin` 模块头。
///
/// 调用时机：IPC 管道连上之后（= mpv 进程已就绪）后台执行，**不阻塞 launch**。
/// mpv 窗口可能比 IPC 管道晚出现：有限重试 25 × 200ms；主窗口 HWND 拿不到（托盘启动
/// 早期等）同样在重试期内等，仍拿不到就放弃。任何失败只 trace 不报错、不 fail launch
/// —— 收编失败 = 今天的独立窗口行为。
#[cfg(target_os = "windows")]
pub(super) async fn adopt_window_owner(app: AppHandle, pid: u32) {
    use tauri::Manager;
    let enabled = app
        .state::<crate::AppState>()
        .config
        .read()
        .await
        .mpv_window_owner;
    if !enabled {
        crate::libmpv::trace("[lc-1907] mpv_window_owner=false → 跳过窗口收编（旧行为）");
        return;
    }
    // 会话复用防重：槽里已有活的 mpv hwnd 说明已收编过（正常路径 launch 只在无会话时
    // 走，这里兜底，保证复用/重入不会对同一窗口重复设 owner）。
    if crate::mpvwin::get_hwnd().is_some() {
        crate::libmpv::trace("[lc-1907] 已有收编中的 mpv 窗口，跳过重复收编");
        return;
    }
    for attempt in 0..25u32 {
        // 主窗口 HWND 每轮重取：托盘启动早期可能还没建好，等它出现
        let owner = app
            .get_webview_window("main")
            .and_then(|w| w.hwnd().ok().map(|h| h.0 as isize));
        if let Some(owner) = owner {
            if crate::mpvwin::find_mpv_hwnd(pid).is_some() {
                match crate::mpvwin::adopt(pid, owner) {
                    Ok(_) => {} // adopt 内已 trace pid+hwnd+owner
                    Err(e) => {
                        crate::libmpv::trace(&format!("[lc-1907] 收编失败（不影响播放）: {e}"))
                    }
                }
                return;
            }
        } else {
            crate::libmpv::trace(&format!(
                "[lc-1907] 主窗口 HWND 未就绪（第 {} 次重试）",
                attempt + 1
            ));
        }
        tokio::time::sleep(std::time::Duration::from_millis(200)).await;
    }
    crate::libmpv::trace("[lc-1907] 收编重试超时（mpv 窗口/主窗口 5s 内未就绪），放弃（旧行为）");
}

/// [lc-2053] mpv 启动窗口 = **和主窗差不多大，且严格 16:9**。
///
/// 演变：lc-2018/2020 用「主窗 × 0.75 按 16:9」→ 本机只有 1620x911（偏小）；
/// lc-2051 改成固定 1920x1280（3:2）→ 用户反馈「有上下黑边」（16:9 片源按宽铺满
/// 1920 后只有 1080 高，上下各留 100px）。所以这里取**主窗物理宽度**作为窗口宽度、
/// 高度按 16:9 反推 —— 主窗多宽窗口就多宽（本机 2160 → 2160x1215），
/// 16:9 片源正好铺满，不再有黑边。
///
/// mpv 的 `--geometry` 在 Windows 上按**物理像素**解释（150% 缩放实测：
/// geometry=1620x911 → `osd-dimensions` 就是 1620x911，`display-hidpi-scale=1.5`）。
/// [lc-2101] 竖屏精确调窗：按视频真实宽高比算窗口尺寸并下发 `set geometry`。
///
/// **为什么不用 --autofit / --geometry 命令行**：mpv 会话是常驻复用的，命令行参数只在
/// 进程首次启动时生效；第二次起播走 IPC loadfile，旧几何残留（实测横屏 2160x1215 卡在
/// 竖屏片上，两侧黑边）。所以竖屏必须在 file-loaded 后用 IPC 设置。
///
/// 尺寸口径：高度对齐主窗高度（不超过工作区 94%），宽度 = 高度 × 视频宽高比 —— 窗口
/// 与视频同比例、mpv 内部零留白，**任何比例的竖屏源都不会有黑边**。
/// 返回要写入 IPC 的一行 JSON；拿不到主窗/尺寸异常时返回 None（保持原窗口）。
pub(super) fn vertical_window_cmd(app: AppHandle, vw: i64, vh: i64) -> Option<String> {
    if vw <= 0 || vh <= 0 || vw > 8192 || vh > 8192 {
        return None;
    }
    let win = app.get_webview_window("main")?;
    let size = win.inner_size().ok()?;
    let area = win
        .current_monitor()
        .ok()
        .flatten()
        .map(|m| (m.work_area().size.width, m.work_area().size.height));
    let h = vertical_height_for(size.height, area) as f64;
    let aspect = vw as f64 / vh as f64;
    let mut w = h * aspect;
    let mut hh = h;
    if let Some((aw, ah)) = area {
        if aw > 0 && ah > 0 {
            let max_w = aw as f64 * 0.94;
            let max_h = ah as f64 * 0.94;
            if w > max_w {
                w = max_w;
                hh = w / aspect;
            }
            if hh > max_h {
                hh = max_h;
                w = hh * aspect;
            }
        }
    }
    let (w, hh) = ((w.round() as u32).max(1), (hh.round() as u32).max(1));
    crate::libmpv::trace(&format!(
        "[lc-2101] 竖屏窗口按真实比例设为 {w}x{hh}（视频 {vw}x{vh}，比例 {aspect:.4}）"
    ));
    // geometry 是运行时属性：`WxH` 会把窗口设成该尺寸并按视频留边，配合
    // keepaspect-window=yes + 同比例尺寸 → 零黑边。
    Some(
        json!({ "command": ["set", "geometry", format!("{w}x{hh}")] }).to_string() + "
",
    )
}

/// [lc-2106] 判定「文件名式标题」：单条 loadfile 时 mpv 的 playlist title 会退化成
/// URL 末段（哈希.mp4 / 纯数字串），这类值当标题显示就是「一串数字」，必须丢弃、
/// 保留调用方设的 force-media-title。
pub(super) fn looks_like_hash_name(s: &str) -> bool {
    let stem = s
        .rsplit_once('.')
        .map(|(a, _)| a)
        .unwrap_or(s)
        .trim();
    if stem.is_empty() {
        return true;
    }
    // 纯数字（如 1234567890）
    if stem.chars().all(|c| c.is_ascii_digit()) {
        return true;
    }
    // 长十六进制 / uuid 样式的无分隔长串（≥16 字符且全是 0-9a-f）
    let lower = stem.to_ascii_lowercase();
    if lower.len() >= 16 && lower.chars().all(|c| c.is_ascii_hexdigit()) {
        return true;
    }
    // 无空格且 ≥20 字符的字母数字串（短剧流 URL 的 hash 段）
    if lower.len() >= 20 && lower.chars().all(|c| c.is_ascii_alphanumeric()) {
        return true;
    }
    // uuid 形态：8-4-4-4-12 的十六进制分组
    let groups: Vec<&str> = lower.split('-').collect();
    if groups.len() == 5 {
        let want = [8usize, 4, 4, 4, 12];
        if groups
            .iter()
            .zip(want)
            .all(|(g, n)| g.len() == n && g.chars().all(|c| c.is_ascii_hexdigit()))
        {
            return true;
        }
    }
    false
}

/// [lc-2105] 竖屏**粗估**几何（9:16）：loadfile 之前先把窗口切成瘦高形状，
/// 避免复用会话时窗口还停在上一部横屏片的尺寸（起播瞬间两侧大黑边）。
/// 精确值由解码就绪后按 video-params 真实比例校正（duanju_play → apply_vertical_geometry）。
pub fn vertical_estimate_geometry(app: &AppHandle, vertical: bool) -> Option<String> {
    if !vertical {
        return None;
    }
    let win = app.get_webview_window("main")?;
    let size = win.inner_size().ok()?;
    if size.height < 200 {
        return None;
    }
    let area = win
        .current_monitor()
        .ok()
        .flatten()
        .map(|m| (m.work_area().size.width, m.work_area().size.height));
    const ASPECT: f64 = 9.0 / 16.0;
    let mut h = size.height.max(480) as f64;
    if let Some((aw, ah)) = area {
        if ah > 0 {
            let ah = ah as f64;
            h = h.max(ah * 0.90).min(ah * 0.94);
        }
        let mut w = h * ASPECT;
        if aw > 0 {
            let max_w = aw as f64 * 0.94;
            if w > max_w {
                w = max_w;
                h = w / ASPECT;
            }
        }
        let (w, h) = ((w.round() as u32).max(1), (h.round() as u32).max(1));
        // 居中：一次取出监视器位置/尺寸（避免临时值的借用逃逸）
        if let Some((px, py, sw, sh)) = win.current_monitor().ok().flatten().map(|m| {
            let p = m.position();
            let s = m.size();
            (p.x, p.y, s.width as i32, s.height as i32)
        }) {
            let x = px + ((sw - w as i32) / 2).max(0);
            let y = py + ((sh - h as i32) / 2).max(0);
            return Some(format!("{w}x{h}+{x}+{y}"));
        }
        return Some(format!("{w}x{h}"));
    }
    let w = (h * ASPECT).round() as u32;
    Some(format!("{}x{}", w.max(1), h.round() as u32))
}

pub(super) fn startup_geometry(app: &AppHandle, vertical: bool) -> Option<String> {
    let win = app.get_webview_window("main")?;
    let size = win.inner_size().ok()?;
    if size.width < 200 || size.height < 200 {
        return None; // 窗口还没布局好，别算出一个荒谬的尺寸
    }
    // 显示器工作区（物理像素）：仅在窗口比屏幕还大时用于收边。
    let area = win
        .current_monitor()
        .ok()
        .flatten()
        .map(|m| (m.work_area().size.width, m.work_area().size.height));

    if vertical {
        // [lc-2101] 竖屏（短剧）：启动先用高度的**粗估**开窗（此时还不知道真实视频比例），
        // 真正的"零黑边"由 file-loaded 后的 set_vertical_window 按 video-params 精确设。
        // 为什么不用 --autofit：它是**启动期选项**，而 mpv 会话是常驻复用的——第二次起播
        // 走 IPC loadfile，命令行参数不重新生效，autofit 不会应用（实测 --geometry 残留
        // 横屏 2160x1215）。所以竖屏必须走"加载后 IPC 设窗口"这条路。
        let h = vertical_height_for(size.height, area);
        let w = (h as f64 * 9.0 / 16.0).round() as u32;
        crate::libmpv::trace(&format!(
            "[lc-2101] mpv 启动窗口 = {w}x{h}（竖屏粗估，加载后按实际比例精确调整；主窗 {}x{}）",
            size.width, size.height
        ));
        return Some(format!("--geometry={w}x{h}"));
    }

    let (w, h) = window_size_for(size.width, area);
    crate::libmpv::trace(&format!(
        "[lc-2101] mpv 启动窗口 = {w}x{h}（横屏；主窗 {}x{}，工作区 {area:?}）",
        size.width, size.height
    ));
    Some(format!("--geometry={w}x{h}"))
}

/// [lc-2101] 竖屏（短剧）窗口高度：对齐主窗高度，但不超过工作区的 94%。
/// 宽度不在这里算 —— 由 mpv 的 --autofit 按视频真实宽高比推导（零黑边）。
/// 纯函数，便于单测。
pub(super) fn vertical_height_for(app_h: u32, area: Option<(u32, u32)>) -> u32 {
    const AREA_USE: f64 = 0.94;
    const MIN_H: u32 = 480;
    let mut h = app_h.max(MIN_H) as f64;
    if let Some((aw, ah)) = area {
        if aw > 0 && ah > 0 {
            let max_h = ah as f64 * AREA_USE;
            if h > max_h {
                h = max_h;
            }
            // 宽度也要装得下：竖屏窗口宽 = 高 × 视频比例，最宽的竖屏按 3:4 估上界，
            // 超过工作区宽 94% 时按宽度反推高度，避免窗口横向出屏。
            let widest = h * (3.0 / 4.0);
            let max_w = aw as f64 * AREA_USE;
            if widest > max_w {
                h = max_w / (3.0 / 4.0);
            }
        }
    }
    (h.round() as u32).max(MIN_H)
}

/// [lc-2053] 由主窗物理宽度推 mpv 窗口尺寸：宽度对齐主窗，高度按 16:9 反推。
///
/// 两条收边规则（只在大屏副屏/高缩放小屏才会触发）：
///   1. 宽度不超过工作区宽的 94%（留一点边，别顶满屏幕）；
///   2. 高度不超过工作区高的 94%，超出则按高度反推宽度（保持 16:9）。
/// 纯函数，便于单测。
pub(super) fn window_size_for(app_w: u32, area: Option<(u32, u32)>) -> (u32, u32) {
    const ASPECT: f64 = 16.0 / 9.0;
    const AREA_USE: f64 = 0.94;
    const MIN_W: u32 = 320;

    let mut w = app_w.max(MIN_W) as f64;
    let mut h = w / ASPECT;
    if let Some((aw, ah)) = area {
        if aw > 0 && ah > 0 {
            let max_w = aw as f64 * AREA_USE;
            let max_h = ah as f64 * AREA_USE;
            if w > max_w {
                w = max_w;
                h = w / ASPECT;
            }
            if h > max_h {
                h = max_h;
                w = h * ASPECT;
            }
        }
    }
    ((w.round() as u32).max(1), (h.round() as u32).max(1))
}

