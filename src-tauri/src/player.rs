//! 统一播放启动封装（mpv / 本机 PotPlayer）。
//!
//! 设计目标：
//!   · **mpv**（随包自带，默认）：完全复用 `mpv::MpvSession` 的既有逻辑
//!     （库内 m3u8 / 在线源头参数 / 会话复用），行为与接入前一致。
//!   · **PotPlayer**（可选本机安装）：PotPlayer 没有 IPC，只能靠命令行参数
//!     （`<url>` + `/seek=HH:MM:SS` + 重复 `-sub=`）启动；进度回传依赖随包
//!     `potctl.exe info` 轮询，转换成现有 `mpv-event`（id=1 位置 / id=2 时长）。
//!
//! 在线源的 Referer/UA 无法通过 PotPlayer 命令行传递 → 由本模块内置的
//! **本地 HTTP relay**（127.0.0.1:22349）代转，透传 Range 以支持拖动/续播。
//!
//! 约定：`launch` 是唯一入口；调用方只负责把「最终要播的 URL + 标题 + 续播点」
//! 准备好，不再关心底层播放器差异。

use crate::config::Config;
use crate::AppState;
use serde_json::{json, Value};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex as StdMutex, OnceLock};
use tauri::{AppHandle, Emitter, Manager};

/// relay 监听端口。刻意避开 22346（Go 代理）与 22347（弹幕 shim）。
pub const RELAY_PORT: u16 = 22349;

/// PotPlayer 本地流转发复用 HTTP 客户端（所有 HLS/TS 分片与 Range 请求复用连接池，
/// 避免单场电影数百个 TS 分片反复重建 TLS 证书库与握手；不设总超时以支持长片流式转发）。
fn relay_http_client() -> Result<&'static reqwest::Client, String> {
    static C: OnceLock<reqwest::Client> = OnceLock::new();
    if let Some(c) = C.get() {
        return Ok(c);
    }
    let built = reqwest::Client::builder()
        .redirect(reqwest::redirect::Policy::limited(10))
        // [lc-1749] 口径对齐：webrs 的 http() 与 mpv/ffmpeg 默认都不校验证书，
        // 在线源 CDN 常见自签/过期证书 —— relay 若校验，就会出现「mpv 能播、
        // PotPlayer 502(证书错误)」的分叉。只留连接超时，**不设总超时**。
        .danger_accept_invalid_certs(true)
        .connect_timeout(std::time::Duration::from_secs(10))
        .pool_idle_timeout(std::time::Duration::from_secs(60))
        .build()
        .map_err(|e| e.to_string())?;
    let _ = C.set(built);
    C.get().ok_or_else(|| "relay HTTP 客户端未初始化".to_string())
}

/// PotPlayer 常见安装位置（按优先级）。
const POTPLAYER_CANDIDATES: [&str; 2] = [
    r"C:\Program Files\DAUM\PotPlayer\PotPlayerMini64.exe",
    r"C:\Program Files (x86)\DAUM\PotPlayer\PotPlayerMini64.exe",
];

/// 在线源 HTTP 头（只保留当前调用方实际会提供的内容）。
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct HttpHeaders {
    pub referer: Option<String>,
    pub user_agent: Option<String>,
    /// 预留：规则源自定义头（PotPlayer 模式经 relay 透传）。
    pub extra: Vec<(String, String)>,
    /// [lc-2100] 额外的 **mpv 命令行选项**（不是 HTTP 头）。首个用途：短剧 CENC 流的
    /// `--demuxer-lavf-o=decryption_key=...`（红果 HEVC 加密，不给 key mpv 解出乱码 NAL）。
    /// 只在新建会话时随命令行下发；复用会话时经 IPC 逐项 set（见 launch_mpv 两处分支）。
    pub mpv_opts: Vec<String>,
    /// [lc-2101] 竖屏片源（短剧）：启动窗口走 `--autofit=高`，宽度跟随视频真实比例，
    /// 避免固定 16:9 窗口给竖屏留下左右黑边。
    pub vertical: bool,
}

impl HttpHeaders {
    pub fn new(referer: Option<String>, user_agent: Option<String>) -> Self {
        let norm = |s: Option<String>| {
            s.map(|x| x.trim().to_string())
                .filter(|x| !x.is_empty())
        };
        HttpHeaders {
            referer: norm(referer),
            user_agent: norm(user_agent),
            extra: Vec::new(),
            mpv_opts: Vec::new(),
            vertical: false,
        }
    }

    /// 是否含有任何需要 relay 代转的头。
    pub fn needs_relay(&self) -> bool {
        self.referer.is_some() || self.user_agent.is_some() || !self.extra.is_empty()
    }

    /// [lc-2100] 是否带 mpv 选项（需要走 mpv 启动参数/IPC set，与 HTTP 头无关）。
    pub fn has_mpv_opts(&self) -> bool {
        !self.mpv_opts.is_empty()
    }
}

// ───────────────────────── 路径探测 / 校验 ─────────────────────────

/// 校验并规范化一个 PotPlayer 路径：必须存在、是文件、扩展名为 .exe。
/// 返回去掉 Windows `\\?\` 前缀的绝对路径。
pub fn validate_potplayer_path(path: &str) -> Result<String, String> {
    let raw = path.trim();
    if raw.is_empty() {
        return Err("PotPlayer 路径为空".into());
    }
    let p = Path::new(raw);
    if !p.exists() {
        return Err(format!("PotPlayer 不存在：{raw}"));
    }
    if !p.is_file() {
        return Err(format!("不是可执行文件：{raw}"));
    }
    let is_exe = p
        .extension()
        .and_then(|e| e.to_str())
        .map(|e| e.eq_ignore_ascii_case("exe"))
        .unwrap_or(false);
    if !is_exe {
        return Err(format!("不是 .exe 文件：{raw}"));
    }
    let abs = std::fs::canonicalize(p).unwrap_or_else(|_| p.to_path_buf());
    Ok(strip_verbatim_prefix(&abs.to_string_lossy()))
}

fn strip_verbatim_prefix(s: &str) -> String {
    if let Some(rest) = s.strip_prefix(r"\\?\UNC\") {
        return format!(r"\\{rest}");
    }
    s.strip_prefix(r"\\?\").unwrap_or(s).to_string()
}

/// [lc-1798] 本机 mpv 路径校验（存在 + .exe），口径同 PotPlayer。
pub fn validate_mpv_local_path(path: &str) -> Result<String, String> {
    let raw = path.trim();
    if raw.is_empty() {
        return Err("mpv 路径为空".into());
    }
    let p = Path::new(raw);
    if !p.exists() {
        return Err(format!("mpv 不存在：{raw}"));
    }
    if !p.is_file() {
        return Err(format!("不是可执行文件：{raw}"));
    }
    let is_exe = p
        .extension()
        .and_then(|e| e.to_str())
        .map(|e| e.eq_ignore_ascii_case("exe"))
        .unwrap_or(false);
    if !is_exe {
        return Err(format!("不是 .exe 文件：{raw}"));
    }
    let abs = std::fs::canonicalize(p).unwrap_or_else(|_| p.to_path_buf());
    Ok(strip_verbatim_prefix(&abs.to_string_lossy()))
}

/// 本机 mpv 自动探测（config::detect_local_mpv：候选 + PATH）。
pub fn detect_mpv_local_path() -> Option<String> {
    crate::config::detect_local_mpv()
}

/// 常见安装位置探测（不访问注册表，避免额外依赖）。
pub fn detect_potplayer_path() -> Option<String> {
    let mut candidates: Vec<PathBuf> = POTPLAYER_CANDIDATES.iter().map(PathBuf::from).collect();
    if let Ok(local) = std::env::var("LOCALAPPDATA") {
        candidates.push(PathBuf::from(local).join(r"PotPlayer\PotPlayerMini64.exe"));
    }
    candidates
        .into_iter()
        .find(|p| p.is_file())
        .map(|p| strip_verbatim_prefix(&p.to_string_lossy()))
}

/// 解析实际使用的 PotPlayer 路径：配置优先，其次自动探测。
pub fn resolve_potplayer_path(configured: &str) -> Result<String, String> {
    if !configured.trim().is_empty() {
        return validate_potplayer_path(configured)
            .map_err(|e| format!("{e}（可在设置里重新选择 PotPlayer）"));
    }
    detect_potplayer_path().ok_or_else(|| {
        "未找到 PotPlayer，请安装 PotPlayer 或在设置中手动指定 PotPlayerMini64.exe".into()
    })
}

/// 解析播放器：返回 (kind, path)。kind 为 "mpv" | "potplayer"。
pub fn resolve_player(cfg: &Config) -> Result<(String, String), String> {
    // [macos/linux] PotPlayer 是 Windows 专属软件，非 Windows 平台没有可执行文件。
    // 若用户的 config.json 是从 Windows 迁移来的（player_kind=potplayer），在 mac 上
    // 会直接报「未找到 PotPlayer」→ 无法播放。这里统一降级为随包/系统 mpv，
    // 与参考项目 Fntv-Plus 在 mac 上只用 mpv 的行为一致。
    #[cfg(not(target_os = "windows"))]
    if cfg.player_kind.trim().eq_ignore_ascii_case("potplayer") {
        return if cfg.mpv_path.trim().is_empty() {
            Err(crate::config::mpv_missing_message())
        } else {
            Ok(("mpv".into(), cfg.mpv_path.clone()))
        };
    }
    match cfg.player_kind.trim() {
        // [lc-1794] mpv-local：本机 mpv（路径已在 resolve_bundled_paths 解析进 mpv_path）
        "" | "mpv" | "mpv-local" => {
            if cfg.mpv_path.trim().is_empty() {
                Err(crate::config::mpv_missing_message())
            } else {
                Ok(("mpv".into(), cfg.mpv_path.clone()))
            }
        }
        "potplayer" => Ok(("potplayer".into(), resolve_potplayer_path(&cfg.potplayer_path)?)),
        other => Err(format!(
            "未知播放器类型：{other}（只允许 mpv/mpv-local/potplayer）"
        )),
    }
}

// ───────────────────────── PotPlayer 参数构建（纯函数，可测） ─────────────────────────

/// 是否是 HLS 播放列表（PotPlayer 模式下若还要求 Referer/UA 则无法完整代理分段）。
pub fn looks_like_hls(url: &str) -> bool {
    let u = url.split('?').next().unwrap_or(url).to_ascii_lowercase();
    u.ends_with(".m3u8") || u.ends_with(".m3u")
}

/// 秒 → PotPlayer `/seek=` 需要的 `HH:MM:SS`。
/// PotPlayer 官方语法是 `hh:mm:ss.ms`，部分版本不认纯秒数，故统一转换。
pub fn format_seek(secs: f64) -> String {
    let s = if secs.is_finite() { secs.max(0.0).floor() as u64 } else { 0 };
    format!("{:02}:{:02}:{:02}", s / 3600, (s % 3600) / 60, s % 60)
}

/// 是否应该下发 `/seek=`：续播点 > 0，且离片尾不太近（≤98%）。
/// 时长未知（<=0）时仍允许 seek（续播优先）。
pub fn should_seek(resume_secs: f64, duration_secs: f64) -> bool {
    resume_secs > 0.0 && (duration_secs <= 0.0 || resume_secs <= 0.98 * duration_secs)
}

/// 构建 PotPlayer 命令行参数。
///
/// 顺序：`<url>` → `/seek=HH:MM:SS`（可选）→ 重复 `-sub=<path>`。
/// **不要手动加引号**：Windows 上 `Command` 会为含空格参数自动加引号，
/// 手动加反而会让引号变成路径里的字面字符（旧项目实测坑）。
pub fn build_potplayer_args(
    url: &str,
    resume_secs: f64,
    duration_secs: f64,
    subs: &[String],
) -> Vec<String> {
    let mut args = vec![url.to_string()];
    if resume_secs < 0.0 {
        args.push("/seek=00:00:00".into());
    } else if should_seek(resume_secs, duration_secs) {
        args.push(format!("/seek={}", format_seek(resume_secs)));
    }
    for s in subs {
        let s = s.trim();
        if !s.is_empty() {
            // 官方前缀是横杠 `-sub=`（斜杠 /sub= 常被静默忽略）；多字幕 = 重复该参数。
            args.push(format!("-sub={s}"));
        }
    }
    args
}

// ───────────────────────── 进程管理 ─────────────────────────

/// 全局代际号：每次启动/停止 PotPlayer 都自增，旧 watcher 据此退出。
static POTPLAYER_GEN: AtomicU64 = AtomicU64::new(0);

/// 停止并清理 PotPlayer。`emit_end=true` 时额外补一条 ended 事件
/// （`player_stop` 用；切换新集时传 false，避免旧会话的 ended 干扰新会话）。
pub async fn stop_potplayer(app: &AppHandle, state: &AppState, emit_end: bool) {
    POTPLAYER_GEN.fetch_add(1, Ordering::SeqCst);
    crate::potplayer_track::clear_all();
    let pid = state.potplayer_pid.lock().await.take();
    if let Some(pid) = pid {
        // [lc-1900] 退出路径禁止 spawn 外部进程（关机阶段 CreateProcess 会 0xc0000142
        // 弹出硬错误框、反而拖住关机）：改用 TerminateProcess 直接终止。
        let ok = crate::winproc::terminate(pid);
        if !ok {
            // PID 已失效/被重启：按镜像名兜底（只针对 PotPlayer 进程，实现同 taskkill /IM）
            crate::winproc::terminate_by_image_name("PotPlayerMini64.exe");
        }
        crate::winproc::untrack(pid);
    }
    if emit_end {
        let _ = app.emit("mpv-load", json!({ "phase": "ended", "reason": "stop" }));
    }
}

/// 清理全部播放器（退出 / player_stop 共用）。
pub async fn stop_all(app: &AppHandle, state: &AppState, emit_end: bool) {
    if crate::mpv_integrated::is_active() {
        crate::mpv_integrated::exit_to_main(app.clone(), "stop-all").await;
    } else if let Some(m) = state.mpv.lock().await.as_ref() {
        let _ = m.stop().await;
    }
    stop_potplayer(app, state, emit_end).await;
    // [lc-2057] 用户主动停止播放也算「播放器关闭」→ 把被自动隐藏的主窗收回来，
    // 否则窗口会一直藏着、只有托盘能叫出来。
    restore_main_window(app);
}

// ───────────────────── [lc-2057] 播放时自动隐藏主窗口（仅自带 mpv）─────────────────────

/// [lc-2057] 隐藏主窗口前先播放影院熄灯过渡，随后收起主窗（任务栏/托盘可再叫出来）。
async fn hide_main_window(app: &AppHandle, title: &str) {
    crate::mpv_integrated::hide_main_with_transition(app, title).await;
}

/// 播放器关闭后恢复主窗：
/// 彻底废除旧版会 1.2s 后反噬掉到桌面最底下的 `set_always_on_top(true/false)`，
/// 统一走主窗 UI 线程 `AttachThreadInput` 真前台激活 + 影院揭幕物理弹簧过渡 + 退播前台守护。
fn restore_main_window(app: &AppHandle) {
    crate::mpv_integrated::restore_hidden_main_with_transition(app.clone());
}

/// [lc-2057] 等 mpv 进程退出后恢复主窗（仅自带 mpv 这一支；PotPlayer 不参与）。
///
/// 为什么盯进程而不是 `mpv-load` 的 `phase=ended`：那个事件在**单集播完**（eof）时
/// 也会发，整季连播/切下一集都会误触发，主窗会在一集之间闪出来。mpv 是常驻会话
/// （`--idle=yes --keep-open=yes`），用户按 ✕ 才是真退出。
fn spawn_exit_watcher(app: AppHandle, pid: Option<u32>) {
    tauri::async_runtime::spawn(async move {
        let Some(pid) = pid else { return };
        // 起播失败会立刻退出：先等 1.5s，别在错误提示刚出现时把主窗闪回来。
        tokio::time::sleep(std::time::Duration::from_millis(1500)).await;
        loop {
            if crate::winproc::session_ending() {
                return; // 关机/注销：交给系统，别再动窗口
            }
            if !pid_alive(pid) {
                restore_main_window(&app);
                return;
            }
            tokio::time::sleep(std::time::Duration::from_millis(700)).await;
        }
    });
}

// ───────────────────────── 统一启动入口 ─────────────────────────

/// 统一播放启动。
///
/// - `url`：最终播放地址（库内为本地 m3u8；在线源为直链；PotPlayer+头时内部再包 relay）。
/// - `title`：媒体标题（仅 mpv 的 force-media-title 使用；PotPlayer 无对应参数）。
/// - `resume_secs` / `duration_secs`：续播点与总时长（仅 PotPlayer 的 `/seek` 使用）。
/// - `headers`：在线源 Referer/UA；mpv 走启动参数，PotPlayer 走 relay。
/// - `subs`：外挂字幕路径（仅 PotPlayer 使用，重复 `-sub=`）。
/// - `playlist_start`：`url` 是**多条目播放列表文件**时，从哪一条开始播（0 基）。
///   `None` = 单条媒体（沿用 force-media-title / loadfile 逻辑）。
/// - `direct`：`url` 是**源站直链**（电视直播 `live_channels[].path`）。为 `true` 时
///   PotPlayer 直接播该地址，不注册本地 relay（旧项目 lc-632：直播直链绕过 shim）。
#[allow(clippy::too_many_arguments)]
pub async fn launch(
    app: &AppHandle,
    state: &AppState,
    cfg: &Config,
    url: &str,
    title: &str,
    resume_secs: f64,
    duration_secs: f64,
    headers: Option<&HttpHeaders>,
    subs: &[String],
    playlist_start: Option<usize>,
    direct: bool,
) -> Result<(), String> {
    let (kind, path) = resolve_player(cfg)?;
    crate::libmpv::trace(&format!(
        "[player] launch kind={kind} path={path} url={url} resume={resume_secs} dur={duration_secs} playlist_start={playlist_start:?} direct={direct}"
    ));
    match kind.as_str() {
        "mpv" => {
            // 软件内一体模式：仅自带 mpv + 开关打开 + 非短剧竖屏片源（短剧与原有独立窗口完全不动）
            let is_vertical = headers.map(|h| h.vertical).unwrap_or(false);
            let use_integrated = cfg!(target_os = "windows")
                && cfg.player_integrated
                && !cfg.player_kind.trim().eq_ignore_ascii_case("mpv-local")
                && !is_vertical;

            if use_integrated {
                let (seq, snap) = crate::mpv_integrated::begin_enter(app, title);
                let r = launch_mpv(
                    app,
                    state,
                    cfg,
                    url,
                    title,
                    resume_secs,
                    duration_secs,
                    headers,
                    playlist_start,
                    direct,
                    true,
                    snap,
                )
                .await;
                match r {
                    Ok(is_reuse) => {
                        let pid = state
                            .mpv
                            .lock()
                            .await
                            .as_ref()
                            .and_then(|m| *m.pid.lock().unwrap());
                        if let Some(pid) = pid {
                            crate::mpv_integrated::spawn_reveal(app.clone(), pid, seq, is_reuse);
                        } else {
                            crate::mpv_integrated::abort_enter(app, Some(seq), "missing-pid");
                        }
                        Ok(())
                    }
                    Err(e) => {
                        crate::mpv_integrated::abort_enter(app, Some(seq), "launch-failed");
                        Err(e)
                    }
                }
            } else {
                let r = launch_mpv(
                    app,
                    state,
                    cfg,
                    url,
                    title,
                    resume_secs,
                    duration_secs,
                    headers,
                    playlist_start,
                    direct,
                    false,
                    None,
                )
                .await
                .map(|_| ());
                // [lc-2057] 起播成功后才隐藏主窗（失败要让用户看见错误），并盯进程退出恢复。
                if r.is_ok() && cfg.hide_main_on_play {
                    hide_main_window(app, title).await;
                    let pid = state
                        .mpv
                        .lock()
                        .await
                        .as_ref()
                        .and_then(|m| *m.pid.lock().unwrap());
                    spawn_exit_watcher(app.clone(), pid);
                }
                r
            }
        }
        "potplayer" => {
            // [lc-2057] PotPlayer 不参与「隐藏主窗」：只做自带 mpv 这一支（用户明确要求）。
            launch_potplayer(
                app,
                state,
                &path,
                url,
                title,
                resume_secs,
                duration_secs,
                headers,
                subs,
                direct,
            )
            .await
        }
        _ => unreachable!(),
    }
}

#[allow(clippy::too_many_arguments)]
async fn launch_mpv(
    app: &AppHandle,
    state: &AppState,
    cfg: &Config,
    url: &str,
    title: &str,
    resume_secs: f64,
    duration_secs: f64,
    headers: Option<&HttpHeaders>,
    playlist_start: Option<usize>,
    direct: bool,
    integrated: bool,
    integrated_snap: Option<crate::mpv_integrated::WindowSnapshot>,
) -> Result<bool, String> {
    // [lc-2123] 非短剧车道起播：清掉短剧会话（队列 + 活跃标记）。
    // 判据：旧本地短剧走 headers.vertical=true，新 NAS 红果短剧的 URL 恒含 `/api/v1/duanju/stream`。
    let is_nas_duanju_url = url.contains("/api/v1/duanju/stream");
    let t_enter = std::time::Instant::now();
    #[cfg(not(feature = "store"))]
    if !headers.map(|h| h.vertical).unwrap_or(false) && !is_nas_duanju_url {
        crate::duanju::clear_auto_next();
        crate::nas_duanju::clear_queue();
        // [lc-2301] 非短剧起播：清掉 mpv 侧的清晰度键（否则底栏残留短剧的清晰度按钮）
        // [lc-2313] **但清晰度切换自身的重新起播必须豁免** —— 否则刚设好的档位
        // 立刻被清空，菜单变成「当前片源无清晰度档位」，用户再也切不回去
        // （实测：切 720 成功后按钮直接消失）。
        // 判据用 URL：走本工程 hls 代理的就是转码流，属于同一条目的换档。
        // 直链（/api/v1/playvideo/…）照常清，防止跨条目残留。
        if !url.contains("/api/v1/hls/") {
            crate::duanju::clear_quality_keys(app).await;
        }
        // [lc-2128] 非短剧起播：恢复 modernz 的 ±10 秒跳转键（短剧播放时会关掉）
        crate::duanju::restore_modernz_jump_buttons(app);
    }
    crate::libmpv::trace(&format!("[launch/step] 入口 {:.0}ms", t_enter.elapsed().as_millis()));
    // 起播瞬间后台异步预热纯 Rust 弹幕服务（0 阻塞 mpv 启动）
    crate::danmaku_shim::spawn_warmup(app.clone());
    let mut extra = match headers {
        Some(h) if h.needs_relay() => crate::mpv::http_header_args_extra(
            h.referer.as_deref(),
            h.user_agent.as_deref(),
            &h.extra,
        ),
        _ => Vec::new(),
    };
    // [lc-2107] CENC 解密选项**先收集、不直接下发**：`--demuxer-lavf-o` 是同名选项，
    // 后出现的会整条覆盖前面的。下方 direct 分支也会写 `--demuxer-lavf-o=reconnect=...`，
    // 直接把 decryption_key 拼接在那条里（否则红果加密流丢 key → 有声音没画面）。
    // 实测症状：日志里 demuxer-lavf-o 只剩 reconnect=1,...，`Invalid NAL unit size` 归零
    // 但视频纯黑（数据是加密的，只是 NAL 头刚好没被识别成非法）。
    let mut cenc_opts = String::new();
    if let Some(h) = headers {
        for opt in &h.mpv_opts {
            // 只抽取 demuxer-lavf-o 的值，其余选项照旧追加
            if let Some(val) = opt.strip_prefix("--demuxer-lavf-o=") {
                if !cenc_opts.is_empty() {
                    cenc_opts.push(',');
                }
                cenc_opts.push_str(val);
            } else {
                extra.push(opt.clone());
            }
        }
    }
    // [playlist] 多条目播放列表：命令行 `--playlist-start=<idx>` 指定起播集，
    // 与「先启动再 IPC jump」不同，起播零 IPC 依赖（启动期 IPC 会卡数秒，见 lib.rs lc-1559）。
    if let Some(idx) = playlist_start {
        extra.push(format!("--playlist-start={idx}"));
    }
    // [lc-2093] 直播/直链网络流抗卡顿缓存：mpv 对直播流默认只预读 **1 秒**
    // （demuxer-readahead-secs 默认 1），网络一抖就「播一两秒 → 停下缓冲一会」。
    //
    // [lc-2096] 上一条把重连参数放错层（`--stream-lavf-o` 只作用于 http:// 流对象，
    // HLS 分片下载走 demuxer 层的 lavf 选项）—— 这里补 `--demuxer-lavf-o`，
    // 并显式给够缓存窗口：直播 playlist 常只有 3-5 段（~25 秒），`demuxer-max-bytes`
    // 才是真正的深度上限（默认 150MiB 在 4K 源下只够几秒，反而先撞上限）。
    if direct {
        extra.push("--demuxer-readahead-secs=15".into());
        extra.push("--demuxer-max-bytes=96MiB".into());
        extra.push("--demuxer-max-back-bytes=64MiB".into());
        // HLS/HTTP 分片的断线重连（demuxer 层才管分片；stream 层管整条流）
        // [lc-2107] 与 CENC 选项**合并成一条**：同名 --demuxer-lavf-o 后者覆盖前者。
        // 附带 http_persistent=0，规避 NAS 反代/内置 Node 代理对 FFmpeg HLS 复用连接返回 400。
        let reconnect = "reconnect=1,reconnect_streamed=1,reconnect_delay_max=5,http_persistent=0";
        extra.push(format!(
            "--demuxer-lavf-o={}{}{}",
            reconnect,
            if cenc_opts.is_empty() { "" } else { "," },
            cenc_opts
        ));
        extra.push(format!("--stream-lavf-o={reconnect}"));
    }
    // direct=false 但带 CENC 的流（短剧本地流走这条）：单独下发
    if !direct && !cenc_opts.is_empty() {
        extra.push(format!("--demuxer-lavf-o={cenc_opts}"));
    }
    // [lc-2319] 转码流**不要**改缓存参数。
    //
    // 实测教训：我一开始按 FlyNarwhal 的「非直链 120s/256MB」口径给转码流限预读，
    // 结果 59.9 秒起开始刷 `410 Gone` / `Failed to open segment`，63.8 秒到达
    // `EOF reached` —— 因为 mpv 只预读 120s 时，demuxer 会不断重新拉取播放列表并
    // 索要**尚未产出**的分片；飞牛转码是按需顺序产出，超前要就 410。
    //
    // 对照实测（同一条 720p 会话，各跑 90 秒，storyboard 关闭）：
    //   · mpv.conf 默认 400s  → 410=0、EOF=0、buffering=0，全程正常
    //   · 120s/256MB          → 410=208、EOF 提前触发
    // 所以这里刻意什么都不做，保持 mpv.conf 的全局口径。真正的元凶是 thumbz 的
    // storyboard（见 thumbz.lua 的 is_transcode_stream 禁用说明）。
    // [lc-1841] 续播点兜底：mpv 的 watch-later 在 Windows 强杀退出时会丢（见
    // mpv.rs shutdown 注释），显式 --start 用服务端进度保底起播；mpv.rs 会在首个
    // file-loaded 后把 start 清回 none，整季列表切下一集不会被误 seek。
    let force_restart = resume_secs < 0.0;
    if force_restart {
        // 「从头开始播放」：禁用本次 watch-later 自动恢复并强制从 0 秒起播
        extra.push("--no-resume-playback".into());
        extra.push("--start=0".into());
    } else if should_seek(resume_secs, duration_secs) {
        extra.push(format!("--start={}", format_seek(resume_secs)));
    }
    let mut slot = state.mpv.lock().await;
    let existing = match slot.as_ref() {
        Some(m) if !m.is_dead().await => {
            // 模式切换（一体 ↔ 独立/短剧）：两者启动参数与窗口策略不同，先收掉旧会话再按新模式重建
            if m.is_integrated() != integrated {
                crate::libmpv::trace(&format!(
                    "[player] 会话模式变化 ({} -> {})，重建 mpv 会话",
                    m.is_integrated(),
                    integrated
                ));
                if m.is_integrated() {
                    if integrated {
                        crate::mpv_integrated::clear_stale_session();
                    } else {
                        crate::mpv_integrated::reset_and_stop_hook();
                    }
                }
                m.shutdown().await;
                *slot = None;
                None
            } else {
                Some(m.clone())
            }
        }
        Some(m) => {
            if m.is_integrated() {
                // 关键：本次若正处于一体模式的 begin_enter → launch_mpv 流程中，只清失效句柄与旧钩子，
                // 绝不调用 reset_and_stop_hook() 覆盖本轮的 seq 与 Entering 状态（否则 reveal_impl 早退留双窗！）
                if integrated {
                    crate::mpv_integrated::clear_stale_session();
                } else {
                    crate::mpv_integrated::reset_and_stop_hook();
                }
            }
            m.shutdown().await;
            *slot = None;
            None
        }
        None => None,
    };
    let is_reuse = existing.is_some();
    // [lc-2137] **取到 session 后立刻释放 AppState.mpv 锁**：原实现整个复用分支都持锁，
    // 连播时后台的竖屏调窗任务（state.mpv.lock）与下一次 play 都会阻塞在这把锁上，
    // 表现为 launch 花 15s 返回（实际 IPC 都是即时的）。锁只需保护「取/建会话」这一步。
    drop(slot);
    let s = match existing {
        Some(m) => {
            // 软件内一体模式复用热驻留会话：清掉可能残留的全屏/暂停态，并按当前主窗预置 16:9 居中播放框
            //（避免上一部 21:9 电影或旧位置残留；loadfile 后由 mpv 原生 keepaspect-window 按新片精准收齐零黑边）
            if integrated {
                let _ = m.command_no_reply(json!(["set", "fullscreen", "no"])).await;
                let _ = m.command_no_reply(json!(["set", "pause", "no"])).await;
                if let Some(s) = integrated_snap {
                    if !s.maximized && s.rect.is_valid() {
                        let play = crate::mpv_integrated::compute_play_rect(s.rect, s.work_area);
                        let _ = m
                            .command_no_reply(json!(["set", "geometry", play.to_mpv_geometry()]))
                            .await;
                    }
                }
            }
            // 复用会话：mpv 已过启动期，IPC 不卡。标题先于 loadfile。
            // 多条目播放列表也先写「起播集」标题：容器 Title tag 会顶掉 #EXTINF，
            // 留空会让首集退化成容器标题（只剩剧名）。后续每一集由 mpv.rs 的
            // start-file/file-loaded 把该条 #EXTINF 标题逐集写回 force-media-title。
            let _ = m
                .command_no_reply(json!(["set", "force-media-title", title]))
                .await;
            // [lc-2108] 同步写标题栈：mpv.rs 的 file-loaded 兜底用它重设窗口 title
            m.set_title_hint(title);
            // [lc-2106] 窗口标题（mpv 的 `title` 属性）单独设：短剧单条 loadfile 时
            // 窗口标题会退化成 URL 末段的 hash（`39e097...mp4`）——用户直接看到「一串数字」。
            // media-title / force-media-title 都只影响 OSD 与脚本读到的标题，窗口标题栏
            // 由 `title` 属性决定（默认回退到文件名）。
            let _ = m
                .command_no_reply(json!(["set", "title", title]))
                .await;
            // [lc-1772] 在线源换片：先清弹幕脚本的会话内匹配缓存（弹弹play 干净标题等
            // 残留会把上一部片的弹幕搜给本片），必须在 loadfile 之前广播才赶在
            // file-loaded 自动流程之前生效。库内播放（headers=None）不广播：
            // NAS 连播场景弹幕自动跟随是既定行为。
            if headers.is_some() {
                m.command_no_reply(json!(["script-message", "reset-state"]))
                    .await;
            }
            if let Some(h) = headers {
                let (r, u, hf) = crate::mpv::normalize_http_headers_extra(
                    h.referer.as_deref(),
                    h.user_agent.as_deref(),
                    &h.extra,
                );
                // referrer 无论有没有都写（没有就清空），避免上一部在线源的头残留。
                let _ = m
                    .command_no_reply(json!(["set", "referrer", r.unwrap_or_default()]))
                    .await;
                if let Some(u) = u {
                    let _ = m.command_no_reply(json!(["set", "user-agent", u])).await;
                }
                if let Some(hf) = hf {
                    let _ = m
                        .command_no_reply(json!(["set", "http-header-fields", hf]))
                        .await;
                }
            } else {
                // 库内播放：清掉上一部在线源可能残留的头（fire-and-forget，不拖起播）。
                m.command_no_reply(json!(["set", "referrer", ""])).await;
                m.command_no_reply(json!(["set", "http-header-fields", ""]))
                    .await;
            }
            // [lc-2093] 复用会话播直播/直链：把缓存参数补写进会话（命令行参数只在首启
            // 生效；先看点播后看直播的场景就靠这里补齐）。
            // [lc-2096] **不碰 demuxer-lavf-o** —— 那个键被 lc-2100 的加密流
            // （decryption_key）独占，写重连会互相覆盖。直播只用 readahead + 内存上限，
            // 重连交给下面 stream-lavf-o（整条流层，不与 demuxer 选项冲突）。
            if direct {
                let _ = m
                    // [lc-2233] 值必须是**字符串** "15"：传 JSON 数字 15 会被 mpv 以
                    // `invalid parameter` 拒绝（探针实测），复用会话的直播预读就静默失效。
                    .command_no_reply(json!(["set", "demuxer-readahead-secs", "15"]))
                    .await;
                let _ = m
                    .command_no_reply(json!(["set", "demuxer-max-bytes", "96MiB"]))
                    .await;
                let _ = m
                    .command_no_reply(json!([
                        "set",
                        "stream-lavf-o",
                        "reconnect=1,reconnect_streamed=1,reconnect_delay_max=5"
                    ]))
                    .await;
            }
            // [lc-2319] 转码流**刻意不改**缓存参数（理由见命令行分支的长注释：
            // 限预读会导致 410/提前 EOF）。这里只在「从转码流切回原画」时不做任何
            // 恢复动作 —— 因为从未改过，全局口径一直有效。
            // 真正的修复在 thumbz.lua：转码流上彻底禁用缩略图预渲染。
            // [lc-2125] 复用会话时**重新注册全部属性观察**。
            // 根因：`observe_property` 只在 MpvSession::launch 新建会话时跑一次；mpv 是
            // 常驻进程，升级后复用旧会话（旧代码没有 id=14 eof-reached）⇒ 连播永远不触发。
            // observe_property 对同一 id 是幂等的（mpv 会替换旧的 watcher），重发无副作用。
            for (oid, prop) in crate::mpv::observed_properties() {
                let _ = m
                    .command_no_reply(json!(["observe_property", oid, prop]))
                    .await;
            }
            // [lc-2105] 竖屏片源：**loadfile 之前**就把窗口切成竖屏粗估尺寸。
            // 否则复用会话时窗口仍是上一部横屏片的 2160x1215，竖屏视频起播瞬间两侧
            // 大片黑边（用户实测「刚起播是横屏大黑边，过一会才正常」——那一段就是
            // 等 video-params 就绪再调窗的空窗期）。这里先用 9:16 粗估，精确值仍由
            // duanju_play 在解码就绪后按真实比例校正。
            if let Some(h) = headers {
                m.set_vertical(h.vertical);
                if h.vertical {
                    if let Some(geo) = crate::mpv::vertical_estimate_geometry(app, m.vertical_pixels().await) {
                        let _ = m.command_no_reply(json!(["set", "geometry", geo])).await;
                    }
                }
            }
            // [lc-2103] 双 UI 的修法已**移到 uosc/main.lua 的皮肤门控**（glass 时
            // Manager:disable('glass', ...) 禁掉全部可视元素，只留菜单 API）。
            // 这里原先发的运行时 `disable-elements` 消息无效：uosc 的 manage 只在初始化
            // 与 options 变更时 commit，且 --script-opts-append 的值会被 uosc.conf 同名键覆盖。
            // [lc-2100] 复用会话：mpv_opts 逐项 set（`--key=value` → set key value）。
            // demuxer-lavf-o 是**打开流时读取**的选项，loadfile 前设好即可生效；
            // 旧值残留会污染后续普通视频，故先清空再写本次的值。
            // [lc-2238] 启动期选项在复用会话里要延迟到 loadfile 之后处理（见 sub-add）
            let mut pending_subs: Vec<String> = Vec::new();
            if let Some(h) = headers {
                if h.has_mpv_opts() {
                    // [lc-2107] 合并写：demuxer-lavf-o 是同名选项，多次 set 后者覆盖前者。
                    // 把 CENC 的 decryption_key 与 short-land 直连所用的 reconnect 拼成一条，
                    // 避免「设完密钥又被重连参数覆盖」（红果有声音没画面正是这个）。
                    let mut lavf = String::new();
                    for opt in &h.mpv_opts {
                        let body = opt.trim_start_matches("--");
                        if let Some(v) = body.strip_prefix("demuxer-lavf-o=") {
                            if !lavf.is_empty() {
                                lavf.push(',');
                            }
                            lavf.push_str(v);
                        } else if let Some(v) = body.strip_prefix("sub-files=") {
                            // [lc-2238] `sub-files` 是**启动期**选项，复用会话时 set 无效。
                            // 运行时对应操作是 `sub-add`（每次 loadfile 后字幕列表会清空，
                            // 但同一会话连续换集时要在 loadfile **之后**再加，见下方 loadfile 分支）。
                            // 这里先记到会话待办，由 loadfile 之后的统一处理挂载。
                            pending_subs.push(v.to_string());
                        } else if let Some((k, v)) = body.split_once('=') {
                            let _ = m.command_no_reply(json!(["set", k, v])).await;
                        }
                    }
                    if direct {
                        let reconnect = "reconnect=1,reconnect_streamed=1,reconnect_delay_max=5,http_persistent=0";
                        if !lavf.is_empty() {
                            lavf.push(',');
                        }
                        lavf.push_str(reconnect);
                    }
                    let _ = m
                        .command_no_reply(json!(["set", "demuxer-lavf-o", lavf]))
                        .await;
                } else {
                    // 本次不是加密流：清掉上一部残留的 decryption_key；直连流补回重连参数
                    let lavf = if direct {
                        "reconnect=1,reconnect_streamed=1,reconnect_delay_max=5,http_persistent=0".to_string()
                    } else {
                        String::new()
                    };
                    let _ = m.command_no_reply(json!(["set", "demuxer-lavf-o", lavf]))
                        .await;
                }
            }
            // [lc-1841] 复用会话的续播点：loadfile 前把 start 写成进度（加载时消费），
            // file-loaded 后由 mpv.rs 事件循环清回 none；本地 watch-later 若存在，
            // 其恢复发生在加载时、会覆盖这里的值（两处进度本就同源近似）。
            if force_restart {
                // 复用热驻留会话「从头开始播放」：关闭 resume-playback 并强制从 0 秒加载
                let _ = m
                    .command_no_reply(json!(["set", "resume-playback", "no"]))
                    .await;
                let _ = m.command_no_reply(json!(["set", "start", "0"])).await;
            } else {
                let _ = m
                    .command_no_reply(json!(["set", "resume-playback", "yes"]))
                    .await;
                if should_seek(resume_secs, duration_secs) {
                    let _ = m
                        .command_no_reply(json!(["set", "start", format_seek(resume_secs)]))
                        .await;
                }
            }
            // [fix] 复用会话加载：
            // 1. 必须先经 `set_property` 重置 `playlist-start`（冷启动时的 `--playlist-start=N`
            //    会永久残留在热驻留 mpv 进程里，旧逻辑未重置且紧接着发 `["set","playlist-pos",idx]`
            //    ——mpv 的 `set` 命令只认字符串，传 JSON 数字被 `incompatible type` 静默拒收，
            //    导致选第 1 集却按残留的 `--playlist-start` 蹦去播其它集）。
            // 2. [lc-2131] loadlist/loadfile 保持 fire-and-forget，避免 eof+keep-open 下等回包卡死。
            for cmd in reuse_load_commands(url, playlist_start) {
                m.command_no_reply(cmd).await;
            }
            let _ = m.command_no_reply(json!(["set", "pause", "no"])).await;
            // [lc-2238] 复用会话的外挂字幕（短剧弹幕 ASS）：`sub-files` 是启动期选项，
            // 运行时只能 `sub-add`。必须在 loadfile **之后**调用才会关联到新文件
            // （命令是 fire-and-forget，mpv 按收到顺序处理 → 排在 loadfile 后面即生效）。
            for sub in &pending_subs {
                let _ = m
                    .command_no_reply(json!(["sub-add", sub.clone(), "select"]))
                    .await;
            }
            crate::libmpv::trace(&format!("[launch/step] 复用分支完成 {:.0}ms", t_enter.elapsed().as_millis()));
            m
        }
        None => {
            // 多条目播放列表：命令行仍带起播集标题（容器 Title tag 会顶掉 #EXTINF），
            // 后续每集由 mpv.rs 在 start-file/file-loaded 时按 #EXTINF 逐集写回。
            crate::mpv::MpvSession::launch(
                app.clone(),
                &cfg.mpv_path,
                Some(url.to_string()),
                Some(title.to_string()),
                extra,
                headers.map(|h| h.vertical).unwrap_or(false),
                integrated,
                integrated_snap,
            )
            .await?
        }
    };
    // [lc-1896] 「补帧每次默认关闭」：default_on=no 时静默下发一次 off。
    // 旧 conf / 画面预设残留（engine=mvtools、tier=balanced）会让起播就挂 MVTools 2× 补帧，
    // 且 balanced 基线会开 display-resample → 倍速必然音画不同步（mpv 限制）。
    // 这里按用户口径强制收敛；fntv-interp-off 只清 vf 与同步模式，不动 glsl-shaders，
    // 所以「只开着色器」不受影响。
    if !crate::enhance::interp_default_on(app) {
        s.command_no_reply(json!(["script-message", "fntv-interp-off"]))
            .await;
    }
    // [lc-2137] 写回会话时**重新短暂加锁**（不在整个分支里持有）。
    // 复用分支下 s 就是原会话，写回是幂等的；新建分支在这里落库。
    *state.mpv.lock().await = Some(s);
    Ok(is_reuse)
}

/// [lc-2304] 起播后查询「这条目有几档清晰度」，多档才推给 mpv 底栏按钮。
///
/// 为什么放后台异步：代理要打一次飞牛 `stream/list`（有缓存，通常几十毫秒），
/// 但起播路径对延迟敏感，不该让它等。查到后写 `user-data/anibox/qualities`，
/// modernz 的观察器会 request_init 重建底栏 → 按钮出现。
///
/// **单档/空档一律写空串**（按钮不出现）：按用户要求不做假档位。
pub fn spawn_push_qualities(app: &AppHandle, cfg: &crate::config::Config, item_guid: &str) {
    if item_guid.is_empty() {
        return;
    }
    let url = crate::proxy::qualities_url(cfg, item_guid);
    let app2 = app.clone();
    tauri::async_runtime::spawn(async move {
        let Ok(client) = crate::proxy::shared_client() else {
            return;
        };
        let resp = match client.get(&url).timeout(std::time::Duration::from_secs(8)).send().await {
            Ok(r) => r,
            Err(e) => {
                crate::libmpv::trace(&format!("[quality] 查询清晰度失败（忽略）：{e}"));
                return;
            }
        };
        let body: serde_json::Value = match resp.json().await {
            Ok(v) => v,
            Err(e) => {
                crate::libmpv::trace(&format!("[quality] 解析清晰度响应失败：{e}"));
                return;
            }
        };
        let list = body
            .get("qualities")
            .and_then(|x| x.as_array())
            .cloned()
            .unwrap_or_default();

        // [lc-2305] 保存**完整档位明细**（照抄 FlyNarwhal：切换时要把
        // resolution + bitrate 原样回给 play/play，只留高度数字不够）。
        let mut tiers: Vec<QualityTier> = list
            .iter()
            .filter_map(|q| {
                let res = q.get("resolution").and_then(|x| x.as_str())?.trim().to_string();
                if res.is_empty() {
                    return None;
                }
                Some(QualityTier {
                    resolution: res.clone(),
                    bitrate: q.get("bitrate").and_then(|x| x.as_i64()).unwrap_or(0),
                    height: parse_quality_height(&res).unwrap_or(0),
                })
            })
            .filter(|t| t.height > 0)
            .collect();
        // 按高度降序（= 与飞牛 qualities[0] 是原画的口径一致：第一个即原画）
        tiers.sort_by(|a, b| b.height.cmp(&a.height).then(b.bitrate.cmp(&a.bitrate)));
        // 按**高度**去重：同高度不同码率（实测有 360@500k / 360@400k / 360@200k
        // 三档）对底栏是三个一模一样的「360p」，没有区分意义 —— 保留码率最高的那个。
        tiers.dedup_by(|a, b| a.height == b.height);

        // 存下来供 duanju_quality_request 用（切换时按档位重建转码会话）
        *quality_cache().lock().unwrap_or_else(|e| e.into_inner()) =
            tiers.iter().map(|t| (t.height, t.clone())).collect();

        let sess = {
            let st = app2.state::<crate::AppState>();
            let slot = st.mpv.lock().await;
            slot.as_ref().cloned()
        };
        let Some(sess) = sess else { return };
        if tiers.len() > 1 {
            let csv = tiers
                .iter()
                .map(|t| t.height.to_string())
                .collect::<Vec<_>>()
                .join(",");
            crate::libmpv::trace(&format!(
                "[quality] 飞牛给出 {} 档：{}（推给底栏）",
                tiers.len(),
                tiers
                    .iter()
                    .map(|t| format!("{}@{}k", t.resolution, t.bitrate / 1000))
                    .collect::<Vec<_>>()
                    .join(" / ")
            ));
            // [lc-2307] 记下 fileGuid —— play/play 的 media_guid 要的是
            // FileStream.guid（飞鲸 createPlayRequest 同口径），不是 VideoStream.MediaGUID。
            if let Some(fg) = body.get("fileGuid").and_then(|x| x.as_str()) {
                if !fg.is_empty() {
                    set_current_file_guid(fg);
                    crate::libmpv::trace(&format!("[quality] 记下 fileGuid={fg}"));
                }
            }
            // [lc-2309] 一并记下 video/audio guid（play/play 必传，空值会 System busy）
            if let Some(vg) = body.get("videoGuid").and_then(|x| x.as_str()) {
                if !vg.is_empty() {
                    set_current_video_guid(vg);
                }
            }
            if let Some(ag) = body.get("audioGuid").and_then(|x| x.as_str()) {
                if !ag.is_empty() {
                    set_current_audio_guid(ag);
                }
            }
            // [lc-2309] 源编码：按飞鲸规则选 video_encoder
            if let Some(cn) = body.get("codecName").and_then(|x| x.as_str()) {
                if !cn.is_empty() {
                    set_current_codec(cn);
                }
            }
            let _ = sess
                .command_no_reply(json!(["set", "user-data/anibox/qualities", csv]))
                .await;
            // [lc-2316] **不要无条件写 quality=0**：切档成功后重新起播会再触发
            // 本函数，无条件写 0 会把用户刚选的档位冲掉 —— 表现为「切换成功，
            // 但菜单里的勾又跳回原画（最高）」（实测日志：切 540 成功 8 秒后
            // `Set property: user-data/anibox/quality=0`）。
            // 只在当前值确实无效（空/负数/不在档位表里）时才重置为 0。
            let cur_str = sess
                .command(json!(["get_property", "user-data/anibox/quality"]))
                .await
                .ok()
                .and_then(|v| v.get("data").and_then(|d| d.as_str()).map(str::to_string))
                .unwrap_or_default();
            let cur: i64 = cur_str
                .trim()
                .trim_matches('"')
                .parse()
                .unwrap_or(0);
            let valid = cur == 0 || tiers.iter().any(|t| t.height == cur);
            if !valid {
                let _ = sess
                    .command_no_reply(json!(["set", "user-data/anibox/quality", "0"]))
                    .await;
            } else {
                crate::libmpv::trace(&format!("[quality] 保留当前档位 quality={cur}"));
            }
        } else {
            crate::libmpv::trace(&format!(
                "[quality] 单档/无档（{}）→ 不显示按钮",
                tiers
                    .first()
                    .map(|t| t.resolution.clone())
                    .unwrap_or_else(|| "空".into())
            ));
            let _ = sess
                .command_no_reply(json!(["set", "user-data/anibox/qualities", ""]))
                .await;
        }
    });
}

fn format_version_size(bytes: i64) -> String {
    if bytes <= 0 {
        return String::new();
    }
    const GB: f64 = 1024.0 * 1024.0 * 1024.0;
    const MB: f64 = 1024.0 * 1024.0;
    let b = bytes as f64;
    if b >= GB {
        format!("{:.2} GB", b / GB)
    } else if b >= MB {
        format!("{:.0} MB", b / MB)
    } else {
        format!("{} KB", bytes / 1024)
    }
}

fn format_version_label(s: &serde_json::Value, file_name: &str, idx: usize) -> String {
    let str_of = |k: &str| -> String {
        s.get(k)
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .to_string()
    };
    let mut parts: Vec<String> = Vec::new();
    let res = str_of("resolution_type");
    if !res.is_empty() {
        parts.push(res.to_uppercase());
    } else {
        let h = s.get("height").and_then(|v| v.as_i64()).unwrap_or(0);
        if h >= 2100 {
            parts.push("4K".into());
        } else if h >= 1000 {
            parts.push("1080P".into());
        } else if h >= 700 {
            parts.push("720P".into());
        } else if h > 0 {
            parts.push(format!("{h}P"));
        }
    }
    let cr = str_of("color_range_type");
    if !cr.is_empty() && !cr.eq_ignore_ascii_case("SDR") {
        if cr.eq_ignore_ascii_case("DolbyVision") {
            parts.push("杜比视界".into());
        } else {
            parts.push(cr);
        }
    }
    let codec = str_of("codec_name");
    if !codec.is_empty() {
        parts.push(codec.to_uppercase());
    }
    let is_strm = s.get("ext1").and_then(|v| v.as_i64()).unwrap_or(0) == -1
        || file_name.to_ascii_lowercase().ends_with(".strm");
    if is_strm {
        parts.push("STRM".into());
    }
    if !parts.is_empty() {
        parts.join(" ")
    } else if !file_name.is_empty() {
        file_name.chars().take(28).collect()
    } else {
        format!("版本 {}", idx + 1)
    }
}

/// 起播后后台查询多版本清单（飞牛 `/v/api/v1/stream/list/{guid}`），
/// 存在 2 个及以上版本时推送给 mpv 底栏按钮（`user-data/anibox/versions` & `version`）；
/// 单版本或非飞牛源（云盘/Emby/直播）写入空串，底栏隐藏版本按钮（与手机端口径一致）。
pub fn spawn_push_versions(
    app: &AppHandle,
    cfg: &crate::config::Config,
    item_guid: &str,
    active_media_guid: &str,
) {
    let app2 = app.clone();
    let cfg_cloned = cfg.clone();
    let guid = item_guid.trim().to_string();
    let active_mg = active_media_guid.trim().to_string();

    tauri::async_runtime::spawn(async move {
        let clear_versions = |app_ref: &AppHandle| {
            let app3 = app_ref.clone();
            async move {
                let sess = {
                    let st = app3.state::<crate::AppState>();
                    let slot = st.mpv.lock().await;
                    slot.as_ref().cloned()
                };
                if let Some(sess) = sess {
                    let _ = sess
                        .command_no_reply(json!(["set", "user-data/anibox/versions", ""]))
                        .await;
                    let _ = sess
                        .command_no_reply(json!(["set", "user-data/anibox/version", ""]))
                        .await;
                }
            }
        };

        if guid.is_empty()
            || cfg_cloned.token.is_empty()
            || crate::cloud_as_fn::parse(&guid).is_some()
            || crate::emby_as_fn::parse(&guid).is_some()
        {
            clear_versions(&app2).await;
            return;
        }

        let client = crate::fnapi::new_client();
        let path = format!("/v/api/v1/stream/list/{}", guid);
        let raw = match client
            .call(&cfg_cloned.server, &path, "GET", &cfg_cloned.token, None)
            .await
        {
            Ok(v) => v,
            Err(e) => {
                crate::libmpv::trace(&format!("[version] 查询版本列表失败（忽略）：{e}"));
                clear_versions(&app2).await;
                return;
            }
        };
        let data = raw.get("data").cloned().unwrap_or(raw);
        let streams = data
            .get("video_streams")
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();
        if streams.len() < 2 {
            clear_versions(&app2).await;
            return;
        }

        let file_meta: std::collections::HashMap<String, (String, i64)> = data
            .get("files")
            .and_then(|v| v.as_array())
            .map(|files| {
                files
                    .iter()
                    .filter_map(|f| {
                        let g = f.get("guid").and_then(|v| v.as_str())?.trim().to_string();
                        if g.is_empty() {
                            return None;
                        }
                        let name = f
                            .get("file_name")
                            .and_then(|v| v.as_str())
                            .unwrap_or("")
                            .trim()
                            .to_string();
                        let size = ["file_size", "size", "bytes", "fsize", "fileSize"]
                            .iter()
                            .find_map(|k| {
                                f.get(*k).and_then(|v| {
                                    v.as_i64().or_else(|| {
                                        v.as_str().and_then(|s| s.trim().parse::<i64>().ok())
                                    })
                                })
                            })
                            .unwrap_or(0);
                        Some((g, (name, size)))
                    })
                    .collect()
            })
            .unwrap_or_default();

        let mut items: Vec<serde_json::Value> = Vec::with_capacity(streams.len());
        let mut seen = std::collections::HashSet::new();
        for (idx, s) in streams.iter().enumerate() {
            let mg = s
                .get("media_guid")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim()
                .to_string();
            if mg.is_empty() || !seen.insert(mg.clone()) {
                continue;
            }
            let (fname, fsize) = file_meta
                .get(&mg)
                .cloned()
                .unwrap_or_else(|| (String::new(), 0));
            let label = format_version_label(s, &fname, idx);
            let size_txt = format_version_size(fsize);
            let detail = match (size_txt.is_empty(), fname.is_empty()) {
                (false, false) => format!("{size_txt}  {fname}"),
                (false, true) => size_txt,
                (true, false) => fname,
                (true, true) => String::new(),
            };
            items.push(json!({
                "guid": mg,
                "label": label,
                "detail": detail,
            }));
        }

        if items.len() < 2 {
            clear_versions(&app2).await;
            return;
        }

        let current_mg = if !active_mg.is_empty()
            && items
                .iter()
                .any(|it| it.get("guid").and_then(|v| v.as_str()) == Some(active_mg.as_str()))
        {
            active_mg
        } else {
            items[0]
                .get("guid")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string()
        };

        let sess = {
            let st = app2.state::<crate::AppState>();
            let slot = st.mpv.lock().await;
            slot.as_ref().cloned()
        };
        let Some(sess) = sess else { return };
        let payload = serde_json::to_string(&items).unwrap_or_default();
        crate::libmpv::trace(&format!(
            "[version] 推送 {} 个可选版本给底栏（current={}）",
            items.len(),
            current_mg
        ));
        let _ = sess
            .command_no_reply(json!(["set", "user-data/anibox/version", current_mg]))
            .await;
        let _ = sess
            .command_no_reply(json!(["set", "user-data/anibox/versions", payload]))
            .await;
    });
}

/// [lc-2305] 一个清晰度档位（照抄 FlyNarwhal 的 QualityResponse 精简版）。
#[derive(Clone, Debug)]
pub struct QualityTier {
    /// 飞牛原样字符串（"1080p" / "4K" / "1920x1080"），切换时回传给 play/play
    pub resolution: String,
    /// 单位 bps
    pub bitrate: i64,
    /// 从 resolution 解析出的高度（用于排序与底栏显示）
    pub height: i64,
}

/// [lc-2307] 当前转码会话的 playLink（空 = 当前是直链播放）。
/// 原地换档（media.resetQuality）必须带上它，否则服务端不知道换哪个会话。
/// 与 quality_cache 分开存：后者是「这片的档位表」，这个是「我正挂在哪个会话上」。
/// [lc-2318] **必须是模块级唯一 static**：早先 getter/setter 各自在函数体内声明
/// `static LINK`，那是**两个独立的静态变量** —— 写进 A、读的是 B，永远读到空串。
/// 后果很严重且很隐蔽：
///   · 切回原画时 `was_transcoding` 判定为 false → 不换流 → 画面仍是 540p 转码流；
///   · 切档时 `oldPlayLink` 恒为空 → 不走 media.resetQuality，每次重建会话。
static TRANSCODE_LINK: std::sync::OnceLock<std::sync::Mutex<String>> =
    std::sync::OnceLock::new();

fn transcode_link_slot() -> &'static std::sync::Mutex<String> {
    TRANSCODE_LINK.get_or_init(|| std::sync::Mutex::new(String::new()))
}

pub fn current_transcode_link() -> String {
    transcode_link_slot()
        .lock()
        .map(|g| g.clone())
        .unwrap_or_default()
}

/// 记录/清空当前转码会话链接（空串 = 回到直链）。
pub fn set_current_transcode_link(link: &str) {
    if let Ok(mut g) = transcode_link_slot().lock() {
        *g = link.to_string();
    }
}

/// [lc-2307] 当前条目的 FileStream.guid（`play/play` 的 media_guid 用它）。
/// 从代理 `/api/v1/qualities` 的 `fileGuid` 字段取，与 VideoStream.MediaGUID 不同。
// [lc-2318] 同 lc-2318 的教训：getter/setter **不能各自声明 static**（两个独立变量）。
// 这个槽尤其关键 —— 它是 play/play 的 media_guid 来源，一直是空 → 服务端
// 找不到文件流 → 泛化成 "System busy"。
pub fn current_file_guid() -> String {
    FILE_GUID_SLOT
        .get_or_init(|| std::sync::Mutex::new(String::new()))
        .lock()
        .map(|g| g.clone())
        .unwrap_or_default()
}

pub fn set_current_file_guid(guid: &str) {
    if let Ok(mut g) = FILE_GUID_SLOT
        .get_or_init(|| std::sync::Mutex::new(String::new()))
        .lock()
    {
        *g = guid.to_string();
    }
}

static FILE_GUID_SLOT: std::sync::OnceLock<std::sync::Mutex<String>> =
    std::sync::OnceLock::new();

/// [lc-2309] 当前条目的 video/audio guid（`play/play` 必传）。
/// 从代理 `/api/v1/qualities` 取，比 PlayMeta 里的更可靠（后者在
/// 某些路径下是空串，实测空值会让飞牛回 "System busy"）。
// [lc-2318] 每个槽必须有**模块级唯一** static。早先 getter/setter 各自在函数体内
// 声明 `static G`，那是两个独立变量 —— 写进 A、读的是 B，永远读到空串。
// 宏里用 concat_idents 不可用（stable 无此宏），改为展开成「模块级 static + 两个访问函数」：
//   guid_slot!(槽名, current_fn, set_fn)
macro_rules! guid_slot {
    ($slot:ident, $slotfn:ident, $get:ident, $set:ident) => {
        static $slot: std::sync::OnceLock<std::sync::Mutex<String>> =
            std::sync::OnceLock::new();

        fn $slotfn() -> &'static std::sync::Mutex<String> {
            $slot.get_or_init(|| std::sync::Mutex::new(String::new()))
        }

        pub fn $get() -> String {
            $slotfn().lock().map(|g| g.clone()).unwrap_or_default()
        }

        pub fn $set(guid: &str) {
            if let Ok(mut g) = $slotfn().lock() {
                *g = guid.to_string();
            }
        }
    };
}
guid_slot!(VIDEO_GUID, video_guid_slot, current_video_guid, set_current_video_guid);
guid_slot!(CODEC_NAME, codec_slot, current_codec, set_current_codec);
guid_slot!(AUDIO_GUID, audio_guid_slot, current_audio_guid, set_current_audio_guid);

fn quality_cache() -> &'static std::sync::Mutex<std::collections::HashMap<i64, QualityTier>> {
    static CACHE: std::sync::OnceLock<
        std::sync::Mutex<std::collections::HashMap<i64, QualityTier>>,
    > = std::sync::OnceLock::new();
    CACHE.get_or_init(|| std::sync::Mutex::new(std::collections::HashMap::new()))
}

/// 解析清晰度高度：`1080p` / `1080` / `1920x1080` / `4K`。
/// 返回 None 表示无法识别（该档位会被丢弃，不参与切换）。
fn parse_quality_height(s: &str) -> Option<i64> {
    let t = s.trim();
    // 常见别名
    match t.to_ascii_lowercase().as_str() {
        "4k" | "uhd" => return Some(2160),
        "2k" => return Some(1440),
        "8k" => return Some(4320),
        _ => {}
    }
    // "1080p" / "1080P" / "1080"
    let bare = t.trim_end_matches(['p', 'P']);
    if let Ok(n) = bare.parse::<i64>() {
        return (n > 0).then_some(n);
    }
    // "1920x1080"
    if let Some((_, h)) = t.split_once(['x', 'X']) {
        if let Ok(n) = h.trim().parse::<i64>() {
            return (n > 0).then_some(n);
        }
    }
    None
}

/// [lc-2305] 切换清晰度（照抄 FlyNarwhal 的 switchURL 流程）。
///
/// 规则（与飞鲸 supportsDirectLink 完全一致）：
///   · `height == 0` 或 `height == 最原始档` → **原画**，走原始文件直读
///     （重新 loadfile `/api/v1/playvideo/<guid>`，不触发 NAS 转码）；
///   · 其它档 → 向代理请求转码会话，拿到 `play_link`（HLS）后 loadfile。
///
/// 为什么原画要特殊处理：飞鲸的注释写得很清楚 —— 直链只对原画可用，
/// 选其它档必须转码；反过来，用户从 720p 切回原画时也应该回到直链，
/// 否则会一直挂着一个转码会话白烧 CPU。
pub async fn switch_quality(
    app: &AppHandle,
    state: &crate::AppState,
    cfg: &crate::config::Config,
    item_guid: &str,
    height: i64,
    start_secs: f64,
) -> Result<(String, bool), String> { // (url_or_link, need_reload)
    // 一次性取出「该档位」与「最高档」—— Mutex 非重入，嵌套拿锁会死锁。
    let (tier, max_height) = {
        let guard = quality_cache().lock().unwrap_or_else(|e| e.into_inner());
        let tier = guard.get(&height).cloned();
        let max = guard.values().map(|x| x.height).max().unwrap_or(0);
        (tier, max)
    };

    // 原画判定（与 FlyNarwhal supportsDirectLink 同口径）：
    //   height = 0（菜单里的"原画"）或该档就是最高档 → 走原始文件直读。
    let is_original = height <= 0 || tier.as_ref().map(|t| t.height >= max_height).unwrap_or(true);
    // [lc-2310] 诊断：把判定依据打出来（排查"点了都走原画"）
    {
        let guard = quality_cache().lock().unwrap_or_else(|e| e.into_inner());
        let keys: Vec<i64> = { let mut k: Vec<i64> = guard.keys().copied().collect(); k.sort(); k };
        crate::libmpv::trace(&format!(
            "[quality] switch_quality height={height} tier_hit={} max={max_height} is_original={is_original} cache_keys={keys:?}",
            tier.as_ref().map(|t| t.height.to_string()).unwrap_or_else(|| "MISS".into())
        ));
    }

    if is_original {
        crate::libmpv::trace("[quality] 切到原画 → 回原始文件直读（不转码）");
        // [lc-2307] 回直链：旧转码会话作废（服务端会自行回收）
        // 从转码回直链必须换流（m3u8 → range），所以要 reload
        let was_transcoding = !current_transcode_link().is_empty();
        set_current_transcode_link("");
        return Ok((crate::proxy::play_url(cfg, item_guid), was_transcoding));
    }

    let Some(tier) = tier else {
        return Err(format!("没有 {height}p 这个档位"));
    };

    // 当前播放元信息（video_guid / audio_guid / subtitle_guid 都要传给 play/play）
    let meta = crate::fnos_progress::current_meta()
        .ok_or_else(|| "缺少当前播放信息，无法切换清晰度".to_string())?;

    // 释放旧转码会话（若有）+ 建新会话，都在代理侧完成
    let url = crate::proxy::transcode_url(cfg);
    // [lc-2309] video/audio guid 优先用 qualities 接口带回的（PlayMeta 可能是空）
    let vg = {
        let v = current_video_guid();
        if v.is_empty() { meta.video_guid.clone() } else { v }
    };
    let ag = {
        let a = current_audio_guid();
        if a.is_empty() { meta.audio_guid.clone() } else { a }
    };
    // [lc-2309] 照抄飞鲸 createPlayRequest 的编码器规则：
    //   hevc/av1/vp8/vp9 → 转 hevc；其余 → h264。
    //   传源编码本身（如 av1）会被服务端以 ParameterError 8192 拒。
    let enc = {
        let c = current_codec().to_lowercase();
        if matches!(c.as_str(), "hevc" | "av1" | "vp8" | "vp9") {
            "hevc"
        } else {
            "h264"
        }
    };
    let body = json!({
        // [lc-2311] 代理的 TranscodePlayHandler 第一件事就校验这三个字段，
        // 缺了直接 400 "missing required parameters"。之前漏传 → 请求必然失败。
        "domain": cfg.server.trim_end_matches('/'),
        "token": cfg.token,
        "cookie": format!("Trim-MC-token={}", cfg.token),
        "skipVerify": 1,
        "itemGuid": item_guid,
        "mediaGuid": meta.media_guid,
        // [lc-2307] play/play 真正要的是 FileStream.guid
        "fileGuid": current_file_guid(),
        "videoGuid": vg,
"videoEncoder": enc,
        "resolution": tier.resolution,
        "bitrate": tier.bitrate,
        "audioGuid": ag,
        "subtitleGuid": meta.subtitle_guid,
        "startSeconds": start_secs as i64,
        "forcedSdr": 0,
        "oldPlayLink": current_transcode_link(),
    });
    // [lc-2311] 发请求前先打点：上一版请求卡满 30s 却没有任何日志，
    // 完全看不出是"发不出去"还是"飞牛不回"。现在两段都有记录，
    // 且超时缩到 12s —— 让用户干等半分钟必然以为没反应。
    crate::libmpv::trace(&format!(
        "[quality] → 请求转码会话: {} @ {}{}（domain={}）",
        tier.resolution,
        tier.bitrate / 1000,
        "kbps",
        cfg.server
    ));
    let client = crate::proxy::shared_client()?;
    let resp = client
        .post(&url)
        .json(&body)
        .timeout(std::time::Duration::from_secs(12))
        .send()
        .await
        .map_err(|e| format!("请求转码会话失败（12s 超时或连接失败）：{e}"))?;
    crate::libmpv::trace(&format!("[quality] ← 转码会话响应 HTTP {}", resp.status()));
    let v: serde_json::Value = resp
        .json()
        .await
        .map_err(|e| format!("解析转码响应失败：{e}"))?;
    let link = v
        .get("playLink")
        .and_then(|x| x.as_str())
        .filter(|s| !s.is_empty())
        .ok_or_else(|| {
            format!(
                "代理未返回转码地址：{}",
                v.get("error").and_then(|x| x.as_str()).unwrap_or("未知错误")
            )
        })?;
    let in_place = v.get("inPlace").and_then(|x| x.as_bool()).unwrap_or(false);
    // [lc-2307] 记下会话链接：下次换档要带它去 media.resetQuality。
    // 原地换档时 link 仍是同一地址，重建时是新地址 —— 两者都直接覆盖。
    set_current_transcode_link(link);
    crate::libmpv::trace(&format!(
        "[quality] {} {} 转码会话：{link}",
        if in_place { "原地换档到" } else { "已建" },
        tier.resolution
    ));
    let _ = state; // 目前用不到，保留参数便于后续加锁控制
    let _ = app;
    // [lc-2307] 原地换档：同一个 m3u8，服务端已换参数，**不必重新 loadfile**
    // （飞鲸 `_switchQualityWithSessionFlow` 的 resetQuality 分支就不重开流）。
    // 只有新建会话（直链→转码）才需要 reload。
    Ok((link.to_string(), !in_place))
}

#[allow(clippy::too_many_arguments)]
async fn launch_potplayer(
    app: &AppHandle,
    state: &AppState,
    path: &str,
    url: &str,
    title: &str,
    resume_secs: f64,
    duration_secs: f64,
    headers: Option<&HttpHeaders>,
    subs: &[String],
    direct: bool,
) -> Result<(), String> {
    // 1) 新播放前清理上一个 PotPlayer（PotPlayer 默认单实例，残留会抢新参数）。
    stop_potplayer(app, state, false).await;

    // [lc-1749] 旧版在这里「HLS + 需要头 → 直接报错拒播」：webrs 的 UA 恒非空
    // （effective_ua 有随机兜底），needs_relay() 恒真 ⇒ **所有 m3u8 在线源**在
    // PotPlayer 模式下一律失败（用户报的「调用 potplayer 播放失败」主根因）。
    // 现在 relay 会把 HLS 分段/密钥也一并代转（带同一套头，见 handle_relay_conn），
    // 不再需要前置拦截；真正的失败由 potplayer-relay-error 事件回传面板。

    // 2) 常规媒体：经本地 relay 转发，并在 URL 路径里附带可读文件名：
    //    PotPlayer 把 URL 末段当作标题/播放列表项名，直链（GUID/查询串）会显示成一串字符。
    //    与旧项目 playbackShim 同思路：`/relay/<id>/<剧名 - 集名>.mp4`，relay 仍只按 id 转发。
    //    无 Referer/UA 时 relay 仅做本机逐字节转发（Range 透传），不影响 /seek、-sub。
    //
    //    [live] `direct=true`（电视直播）：旧项目 lc-632 实测直播直链必须**原样**交给
    //    PotPlayer —— 直播源是 1905 网关 302 → 外部 CDN HLS，经 relay 包一层既无必要，
    //    还会把播放列表地址变成 relay 地址，源站 302/分片鉴权容易失败。
    let mut initial_relay_id: Option<String> = None;
    let play_url = if direct {
        crate::libmpv::trace(&format!(
            "[player] potplayer 直播直链（跳过 relay）: {url}（title={title:?}）"
        ));
        url.to_string()
    } else {
        ensure_relay_with(app).await?;
        let relay_headers = headers.cloned().unwrap_or_default();
        let id = relay_register(RelayTarget {
            url: url.to_string(),
            headers: relay_headers,
        });
        // [lc-1749] 上游是 HLS 就用 .m3u8 扩展名（PotPlayer 按 URL 扩展挑分离器）。
        let ext = if looks_like_hls(url) { "m3u8" } else { "mp4" };
        let u = relay_url_named_ext(&id, title, ext);
        initial_relay_id = Some(id);
        crate::libmpv::trace(&format!(
            "[player] potplayer relay 注册: {url} -> {u}（referer={:?} ua={:?} title={title:?}）",
            headers.and_then(|h| h.referer.as_deref()),
            headers.and_then(|h| h.user_agent.as_deref()),
        ));
        u
    };

    // 3) 构建参数并启动（不等待，记录 PID）。
    let args = build_potplayer_args(&play_url, resume_secs, duration_secs, subs);
    let _ = app.emit("mpv-load", json!({ "phase": "start" }));
    let mut command = std::process::Command::new(path);
    command
        .args(&args)
        .stdin(std::process::Stdio::null())
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null());
    #[cfg(target_os = "windows")]
    {
        use std::os::windows::process::CommandExt as _;
        // CREATE_NO_WINDOW：不额外弹控制台（PotPlayer 自己的 GUI 窗口不受影响）
        command.creation_flags(0x0800_0000);
    }
    let child = command
        .spawn()
        .map_err(|e| format!("拉起 PotPlayer 失败（{path}）：{e}"))?;
    let pid = child.id();
    drop(child); // 不等待：PotPlayer 要活过本次调用
    *state.potplayer_pid.lock().await = Some(pid);
    // [lc-1900] 登记进「退出/会话结束时必须收掉」的名单（关机兜底见 winshutdown）。
    crate::winproc::track(pid);
    crate::libmpv::trace(&format!(
        "[player] PotPlayer spawned pid={pid} args={args:?}"
    ));

    // 4) 登记本次 PotPlayer 会话的首播集，并启动进度/切集/结束 watcher。
    let generation = POTPLAYER_GEN.fetch_add(1, Ordering::SeqCst) + 1;
    if !direct {
        let (session_guid, session_item_guid) = crate::fnos_progress::current_session();
        let session_source = if session_guid.starts_with("webrs:") {
            "webrs"
        } else {
            "fnos"
        };
        let parsed_guid = crate::fnos_progress::parse_item_guid(url);
        let item_guid = if !parsed_guid.is_empty() {
            parsed_guid
        } else {
            session_item_guid
        };
        crate::potplayer_track::begin_session(
            generation,
            &session_guid,
            session_source,
            crate::potplayer_track::PotEpisode {
                relay_id: initial_relay_id.unwrap_or_default(),
                upstream_url: url.to_string(),
                item_guid,
                display_stem: sanitize_display_name(title),
                episode_label: String::new(),
                duration_secs,
            },
        );
    }
    let potctl = potctl_path(app);
    spawn_potplayer_watcher(app.clone(), pid, generation, potctl);
    Ok(())
}

/// potctl.exe 路径解析：resources / exe 同级 / dev 目录 / 旧项目目录兜底。
pub fn potctl_path(app: &AppHandle) -> Option<PathBuf> {
    // potctl 是 Windows 专用助手（PotPlayer 只有 Windows 版），非 Windows 直接跳过。
    if !cfg!(target_os = "windows") {
        return None;
    }
    let mut candidates: Vec<PathBuf> = Vec::new();
    if let Ok(dir) = app.path().resource_dir() {
        candidates.push(dir.join("potctl.exe"));
        candidates.push(dir.join("resources").join("potctl.exe"));
    }
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            candidates.push(dir.join("potctl.exe"));
            candidates.push(dir.join("resources").join("potctl.exe"));
            candidates.push(dir.join("third_party").join("proxy").join("potctl.exe"));
        }
    }
    // dev 形态：src-tauri/resources/potctl.exe
    candidates.push(
        PathBuf::from(env!("CARGO_MANIFEST_DIR"))
            .join("resources")
            .join("potctl.exe"),
    );
    candidates.push(PathBuf::from(r"D:\GitHub\AniBox\third_party\proxy\potctl.exe"));
    candidates.into_iter().find(|p| p.is_file())
}

fn spawn_potplayer_watcher(app: AppHandle, pid: u32, generation: u64, potctl: Option<PathBuf>) {
    tauri::async_runtime::spawn(async move {
        let mut miss = 0u32;
        let mut ended_sent = false;
        let mut initial_path_emitted = false;
        let mut current_ep = crate::potplayer_track::session_snapshot(generation)
            .and_then(|(_, _, ep)| ep);
        let mut last_pos = 0.0f64;
        let mut last_dur = 0.0f64;
        let mut switch_guard: Option<crate::potplayer_track::SwitchGuard> = None;

        loop {
            tokio::time::sleep(std::time::Duration::from_millis(1000)).await;
            if POTPLAYER_GEN.load(Ordering::SeqCst) != generation {
                return; // 已被新一次启动/停止取代
            }
            // [lc-1900] 会话正在结束：不再 spawn potctl.exe（关机阶段 CreateProcess 会弹
            // 0xc0000142 硬错误框），直接退出轮询，把清理交给 winshutdown / job 对象。
            if crate::winproc::session_ending() {
                crate::libmpv::trace("[player] 会话结束中，停止 PotPlayer watcher");
                return;
            }

            let alive = pid_alive(pid);
            // potctl 一次查询同时用于「窗口是否仍在」与进度。
            let info = match potctl.as_ref() {
                Some(p) => potctl_info(p).await,
                None => None,
            };
            let found = info
                .as_ref()
                .and_then(|v| v.get("found"))
                .and_then(|b| b.as_bool())
                .unwrap_or(false);

            if !alive && !found {
                miss += 1;
                if miss >= 2 {
                    crate::libmpv::trace(&format!(
                        "[player] PotPlayer 窗口已关闭 pid={pid} → flush & emit ended"
                    ));
                    // 兜底把最后一集进度写本地并回传飞牛（与 mpv.rs 退出链路一致）。
                    crate::fnos_progress::flush_on_exit(app.clone());
                    let _ = app.emit(
                        "mpv-load",
                        json!({ "phase": "ended", "reason": "ipc-closed" }),
                    );
                    // 只有仍是本次会话时才清 PID，避免误清新实例。
                    let st = app.state::<AppState>();
                    let mut slot = st.potplayer_pid.lock().await;
                    if *slot == Some(pid) {
                        *slot = None;
                    }
                    drop(slot);
                    crate::winproc::untrack(pid);
                    crate::potplayer_track::clear_session(generation);
                    return;
                }
                continue;
            }
            miss = 0;

            // 单实例转发：spawn 出来的进程可能立刻退出，把参数转交给已在运行的 PotPlayer。
            // 此时 pid 已死但窗口还在 → 清掉 PID（避免误杀用户手动开的实例），继续轮询进度。
            if !alive && found {
                let st = app.state::<AppState>();
                let mut slot = st.potplayer_pid.lock().await;
                if *slot == Some(pid) {
                    *slot = None;
                }
                drop(slot);
                crate::winproc::untrack(pid);
            }

            // potctl info → 切集检测 + 进度事件（PotPlayer 无 IPC，进度轮询 + 窗口标题/relay 双通道切集识别）
            if found {
                let win_title = crate::potplayer_track::query_potplayer_window_title();
                let detected =
                    crate::potplayer_track::resolve_active_episode(generation, win_title.as_deref());

                // 首次就绪补发一次 id=13（当前集完整代理 URL），把前端 itemGuid 校正为真实单集 guid
                // （防止用户从详情页剧级播放按钮起播时，itemGuid 停留在剧级 guid 上）。
                if !initial_path_emitted {
                    if let Some(ep) = detected.as_ref().map(|d| &d.episode).or(current_ep.as_ref()) {
                        if !ep.upstream_url.is_empty() {
                            let _ = app.emit(
                                "mpv-event",
                                json!({ "event": "property-change", "id": 13, "data": ep.upstream_url }),
                            );
                            initial_path_emitted = true;
                        }
                    }
                }

                // 检测 PotPlayer 内切集（手动上下集 / 列表选集 / 自动连播）。
                if let Some(det) = detected {
                    let switched = match current_ep.as_ref() {
                        Some(cur) => {
                            det.episode.relay_id != cur.relay_id
                                && ((!det.episode.item_guid.is_empty()
                                    && det.episode.item_guid != cur.item_guid)
                                    || det.episode.upstream_url != cur.upstream_url)
                        }
                        None => true,
                    };
                    if switched {
                        let prev_guid = current_ep
                            .as_ref()
                            .map(|c| c.item_guid.as_str())
                            .unwrap_or("");
                        let (session_guid, session_source) =
                            crate::potplayer_track::session_snapshot(generation)
                                .map(|(g, s, _)| (g, s))
                                .unwrap_or_default();
                        crate::libmpv::trace(&format!(
                            "[player] PotPlayer 切集检测({}): {} -> {} (title={:?})",
                            det.source.as_str(),
                            prev_guid,
                            det.episode.item_guid,
                            win_title
                        ));
                        // 1) 结算上一集（若尚未在片尾结算）
                        if !ended_sent {
                            crate::fnos_progress::settle_current(&app);
                            let _ = app.emit(
                                "mpv-load",
                                json!({ "phase": "ended", "reason": "eof" }),
                            );
                        }
                        // 2) 解除片尾冻结并启用切集防串集护栏
                        ended_sent = false;
                        switch_guard = crate::potplayer_track::SwitchGuard::arm(last_pos, last_dur);
                        last_pos = 0.0;
                        last_dur = 0.0;
                        // 3) 切换后端进度跟踪器与本地观影记录集号
                        crate::fnos_progress::set_item_from_url(&app, &det.episode.upstream_url);
                        if !session_guid.is_empty() && !det.episode.episode_label.is_empty() {
                            crate::history::update_episode(
                                &app,
                                &session_guid,
                                &det.episode.episode_label,
                            );
                        }
                        // 4) 按与 mpv 相同的协议通知前端切集（附带 guid/source，防片尾超时后会话已清空）
                        let _ = app.emit(
                            "mpv-load",
                            json!({
                                "phase": "start",
                                "guid": session_guid,
                                "source": session_source,
                            }),
                        );
                        let _ = app.emit(
                            "mpv-event",
                            json!({
                                "event": "property-change",
                                "id": 13,
                                "data": det.episode.upstream_url,
                            }),
                        );
                        let _ = app.emit("mpv-load", json!({ "phase": "loaded" }));
                        initial_path_emitted = true;
                        current_ep = Some(det.episode);
                    }
                }

                if let Some(info) = info.as_ref() {
                    let pos_ms = info.get("position").and_then(|v| v.as_f64()).unwrap_or(0.0);
                    let dur_ms = info.get("duration").and_then(|v| v.as_f64()).unwrap_or(0.0);
                    let state = info.get("state").and_then(|v| v.as_i64()).unwrap_or(0);
                    let pos = (pos_ms / 1000.0).floor();
                    let dur = (dur_ms / 1000.0).floor();
                    if dur > 0.0 {
                        // 切集过渡期护栏：丢弃切集瞬间 potctl 残留的上一集高位进度，防串集污染。
                        if let Some(guard) = switch_guard.as_mut() {
                            if guard.should_skip(pos, dur) {
                                crate::libmpv::trace(&format!(
                                    "[player] PotPlayer 切集过渡期跳过疑似旧集残留进度 pos={pos}s dur={dur}s"
                                ));
                                continue;
                            }
                            switch_guard = None;
                        }
                        last_pos = pos;
                        last_dur = dur;
                        if !ended_sent {
                            crate::fnos_progress::tick(&app, pos, dur);
                        }
                        let _ = app.emit(
                            "mpv-event",
                            json!({ "event": "property-change", "id": 1, "data": pos }),
                        );
                        let _ = app.emit(
                            "mpv-event",
                            json!({ "event": "property-change", "id": 2, "data": dur }),
                        );
                        let _ = app.emit(
                            "mpv-event",
                            json!({ "event": "property-change", "id": 3, "data": state == 1 }),
                        );
                        // 播到片尾（PotPlayer 停在最后一帧时）立即结算本集并补一条 ended；
                        // 随后若 PotPlayer 自动连播或用户手切下一集，上方切集检测会解除 ended_sent。
                        if !ended_sent && pos >= dur - 3.0 {
                            ended_sent = true;
                            crate::fnos_progress::settle_current(&app);
                            let _ = app.emit(
                                "mpv-load",
                                json!({ "phase": "ended", "reason": "eof" }),
                            );
                        }
                    }
                }
            }
        }
    });
}

// ───────────────────────── [lc-1751] PotPlayer 整季面板 ─────────────────────────

/// PotPlayer 整季面板追加顺序：点击集（索引 `clicked`）已在播，其余集按**自然集序**
/// 尾部环绕排列 —— `[clicked+1..len, 0..clicked]`。对标 Fntv-Plus potplayer.ts 的
/// rotate（`slice(pos) + slice(0, pos)`）后 `/add` 除首集外全部：本集播完 PotPlayer
/// 顺着面板连播到下一集，而不是从头一集。
pub fn panel_append_order(len: usize, clicked: usize) -> Vec<usize> {
    if len == 0 {
        return Vec::new();
    }
    let c = clicked.min(len - 1);
    ((c + 1)..len).chain(0..c).collect()
}

/// 当前 PotPlayer 代次号（`launch_potplayer`/`stop_potplayer` 每次自增）。
/// 面板追加任务延时结束后据此判断「本集会话是否已被下一次播放/停止取代」。
pub fn potplayer_generation() -> u64 {
    POTPLAYER_GEN.load(Ordering::SeqCst)
}

/// [lc-1751] 把整季其余集经 `/Current /add` 追加进**正在运行**的 PotPlayer 播放列表面板
/// （对标 Fntv-Plus populatePlaylistPanel，display + PotPlayer 原生顺序连播）。
///
/// · 延时 ~1.2s：起播实例刚 spawn 时单实例握手未就绪，立刻 `/Current` 会丢参数
///   （原项目实测用 900ms，这里稍放宽）。
/// · 代次号校验：延时期间用户点了别的集 / 停止播放 → 本次追加作废，避免把旧剧的
///   集追加进新会话的面板。
/// · 转发进程（PotPlayerMini64.exe /Current …）把参数交给运行中的实例后自行退出，
///   不跟踪、不等待（与原项目 spawn + unref 同款）。
pub fn schedule_potplayer_panel_append(path: String, urls: Vec<String>, generation: u64) {
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(std::time::Duration::from_millis(1200)).await;
        if POTPLAYER_GEN.load(Ordering::SeqCst) != generation {
            crate::libmpv::trace("[player] PotPlayer 面板追加取消：播放会话已切换");
            return;
        }
        // [lc-1900] 会话正在结束：不再拉起转发进程（关机阶段 CreateProcess 会弹 0xc0000142）。
        if crate::winproc::session_ending() {
            crate::libmpv::trace("[player] PotPlayer 面板追加取消：会话结束中");
            return;
        }
        let mut args: Vec<String> = Vec::with_capacity(urls.len() * 2 + 1);
        args.push("/Current".into());
        for u in &urls {
            args.push("/add".into());
            args.push(u.clone());
        }
        let mut command = std::process::Command::new(&path);
        command
            .args(&args)
            .stdin(std::process::Stdio::null())
            .stdout(std::process::Stdio::null())
            .stderr(std::process::Stdio::null());
        #[cfg(target_os = "windows")]
        {
            use std::os::windows::process::CommandExt as _;
            command.creation_flags(0x0800_0000);
        }
        match command.spawn() {
            Ok(child) => {
                let pid = child.id();
                drop(child); // 转发进程自己退出，不等待
                crate::libmpv::trace(&format!(
                    "[player] PotPlayer 面板追加已转发 pid={pid}（{} 集）",
                    urls.len()
                ));
            }
            Err(e) => {
                crate::libmpv::trace(&format!(
                    "[player] PotPlayer 面板追加拉起失败（不影响当前播放）: {e}"
                ));
            }
        }
    });
}

/// [lc-1900] 进程探活：直接走 Win32 API，不再每 1s spawn 一次 tasklist。
/// （关机阶段 tasklist 初始化会 0xc0000142 弹错误框，是「阻止关机」的直接帮凶。）
fn pid_alive(pid: u32) -> bool {
    crate::winproc::pid_alive(pid)
}

async fn potctl_info(potctl: &Path) -> Option<Value> {
    let mut cmd = tokio::process::Command::new(potctl);
    cmd.arg("info")
        .stdin(std::process::Stdio::null())
        .stderr(std::process::Stdio::null());
    #[cfg(target_os = "windows")]
    cmd.creation_flags(0x0800_0000);
    let out = cmd.output().await.ok()?;
    let text = String::from_utf8_lossy(&out.stdout);
    serde_json::from_str::<Value>(text.trim()).ok()
}

// ───────────────────────── 本地 HTTP relay ─────────────────────────

#[derive(Clone, Debug)]
pub struct RelayTarget {
    pub url: String,
    pub headers: HttpHeaders,
}

static RELAYS: OnceLock<StdMutex<HashMap<String, RelayTarget>>> = OnceLock::new();

fn relay_map() -> &'static StdMutex<HashMap<String, RelayTarget>> {
    RELAYS.get_or_init(|| StdMutex::new(HashMap::new()))
}

/// 注册一个转发目标，返回 id。
pub fn relay_register(target: RelayTarget) -> String {
    let id = format!("{:016x}", rand::random::<u64>());
    relay_map().lock().unwrap().insert(id.clone(), target);
    id
}

pub fn relay_lookup(id: &str) -> Option<RelayTarget> {
    relay_map().lock().unwrap().get(id).cloned()
}

// [lc-1749] 不再提供 relay_clear()：单测并行跑时，一个测试 clear 全局表会与另一个
// 测试的 register→lookup 窗口交错（实测表现为 relay e2e 随机 404「target expired」，
// 15 次里中 1~2 次，干净分支同样复现）。各测试用随机 id 注册、只查自己的 id 即可，
// 表在本进程内多留几条测试目标没有影响。

/// 不带可读名的 relay URL（保留给测试/调试；播放路径统一用 [`relay_url_named`]）。
#[allow(dead_code)]
pub fn relay_url(id: &str) -> String {
    format!("http://127.0.0.1:{RELAY_PORT}/relay/{id}")
}

/// 把可读标题整理成可安全放进 URL 路径的文件名基名（不含扩展名）。
///
/// 对齐旧项目 `playbackShim.makeUrl`：先替换 Windows 文件名非法字符
/// `\ / : * ? " < > |` 为 `_`，再由 [`relay_url_named`] 整段 URL 编码。
/// 编码结果是纯 ASCII 百分号序列，PotPlayer 解码后仍显示正确中文。
pub fn sanitize_display_name(title: &str) -> String {
    let mut out = String::with_capacity(title.len());
    for ch in title.chars() {
        // 控制字符（含 \r\n\t）与 Windows 非法文件名统一替换，避免破坏 URL/文件名。
        if ch.is_control() || matches!(ch, '\\' | '/' | ':' | '*' | '?' | '"' | '<' | '>' | '|') {
            out.push('_');
        } else {
            out.push(ch);
        }
    }
    let out = out.trim().trim_matches('.').trim().to_string();
    if out.is_empty() {
        "video".to_string()
    } else {
        out
    }
}

/// 生成带可读文件名的 relay URL：`http://127.0.0.1:22349/relay/<id>/<可读名>.mp4`。
///
/// PotPlayer 会把 URL 末段当作显示标题，因此把剧名/集名编码进路径即可让它显示中文名，
/// 而不是一串 GUID/查询串。relay 路由只取 `/relay/` 后的**第一段**作为 id，
/// 后续文件名段被忽略，仍按 id 转发（见 [`relay_id_from_path`]）。
/// （播放路径已改用 [`relay_url_named_ext`] 按内容挑扩展名；本函数保留给测试/调试。）
#[allow(dead_code)]
pub fn relay_url_named(id: &str, display_name: &str) -> String {
    relay_url_named_ext(id, display_name, "mp4")
}

/// 从请求路径中取出 relay id：`/relay/<id>` 与 `/relay/<id>/<可读名>.mp4` 都返回 `<id>`。
pub fn relay_id_from_path(path: &str) -> Option<&str> {
    let rest = path.strip_prefix("/relay/")?;
    let id = rest.split('/').next().unwrap_or("");
    if id.is_empty() {
        None
    } else {
        Some(id)
    }
}

/// 上游响应的 Content-Type 是否表示 HLS 播放列表。
pub fn is_hls_content_type(ct: &str) -> bool {
    let c = ct.to_ascii_lowercase();
    c.contains("mpegurl") || c.contains("vnd.apple.mpegurl")
}

/// 把 HLS 播放列表里的相对 URI 重写为绝对 URL；有 `wrap_prefix` 时再包一层 relay。
///
/// 经 relay 转发后，PotPlayer 看到的播放列表地址是 `http://127.0.0.1:22349/relay/<id>/<名>.mp4`，
/// 若列表里是相对分片 URI，PotPlayer 会向 `/relay/<id>/xxx.ts` 请求，被 relay 误当成同 id 的
/// 播放列表请求。这里按最终上游地址（`base`，含 302 后的地址）解析成绝对 URL，再按需包装：
/// · `wrap_prefix = None`（无头场景）：让 PotPlayer 直接去源站取分片，省一层本机转发；
/// · `wrap_prefix = Some("http://127.0.0.1:22349/relay/<id>")`（[lc-1749] 有头场景）：
///   分片/密钥/子播放列表改写成 `<prefix>/~u/<percent-encoded 绝对URL>` —— PotPlayer
///   仍请求 relay，relay 解码出绝对地址后**带同一套 Referer/UA** 代取（对齐 mpv 链路：
///   ffmpeg(hls) 的分段请求同样带播放头）。没有这层包装，防盗链 CDN 会对分段 403，
///   表现为「列表能打开、一播就失败」。
pub fn rewrite_hls_playlist(body: &str, base: &url::Url, wrap_prefix: Option<&str>) -> String {
    let abs = |u: &str| -> String {
        match base.join(u) {
            Ok(a) => match wrap_prefix {
                Some(p) => format!("{p}/~u/{}", urlencoding::encode(a.as_str())),
                None => a.to_string(),
            },
            Err(_) => u.to_string(),
        }
    };
    let mut out = String::with_capacity(body.len() + 64);
    for line in body.lines() {
        let t = line.trim();
        if t.is_empty() {
            out.push_str(line);
        } else if t.starts_with('#') {
            // #EXT-X-KEY / #EXT-X-MAP 的 URI="..." 也可能是相对地址（加密密钥、fMP4 初始化段）。
            out.push_str(&rewrite_uri_attributes(line, &abs));
        } else {
            out.push_str(&abs(t));
        }
        out.push('\n');
    }
    out
}

fn rewrite_uri_attributes(line: &str, abs: &dyn Fn(&str) -> String) -> String {
    let mut out = String::with_capacity(line.len() + 32);
    let mut rest = line;
    while let Some(pos) = rest.find("URI=\"") {
        let (before, after) = rest.split_at(pos + 5);
        out.push_str(before);
        if let Some(endq) = after.find('"') {
            let uri = &after[..endq];
            out.push_str(&abs(uri));
            out.push('"');
            rest = &after[endq + 1..];
        } else {
            out.push_str(after);
            rest = "";
        }
    }
    out.push_str(rest);
    out
}

/// [lc-1749] 从请求目标中解析 relay 子资源（HLS 分段/密钥/子播放列表）：
/// `/relay/<id>/~u/<percent-encoded 绝对URL>` → 还原出绝对地址。
/// 不带 `~u/` 段（纯 id 或可读文件名）→ None = 播放列表本体，按 id 转发注册地址。
/// 可读文件名经 [`urlencoding::encode`] 后是单个路径段、不以 `~u/` 开头，无歧义。
///
/// [lc-1751] 入参改为**未截断的原始请求目标**（`target`，含查询串）：部分播放器
/// （含 PotPlayer 的部分形态）会把百分号编码先解码成原文再发请求 —— 包装后的绝对
/// URL 变成 `~u/https://x/a.ts?tok=1`，查询串在 `?` 之后。若调用方先按 `?` 截断，
/// token 会被整段丢掉（上游 403）。这里取 `~u/` 之后的**全部剩余内容**再解码：
/// · 编码形态：`%3Ftok%3D1` 在路径里，解码后还原成 `?tok=1`（与旧行为一致）；
/// · 解码形态：字面 `?tok=1` 原样保留。
pub fn relay_sub_resource(target: &str, id: &str) -> Option<String> {
    let rest = target.strip_prefix(&format!("/relay/{id}/"))?;
    let enc = rest.strip_prefix("~u/")?;
    let decoded = urlencoding::decode(enc).ok()?.to_string();
    if decoded.starts_with("http://") || decoded.starts_with("https://") {
        Some(decoded)
    } else {
        None
    }
}

/// [lc-1749] 指定扩展名版本：上游是 HLS 时用 `.m3u8`（PotPlayer 按 URL 扩展名挑
/// 分离器，`.mp4` 名字配 m3u8 内容依赖内容嗅探；给对扩展名不赌运气）。
pub fn relay_url_named_ext(id: &str, display_name: &str, ext: &str) -> String {
    let stem = sanitize_display_name(display_name);
    let encoded = urlencoding::encode(&stem);
    format!("http://127.0.0.1:{RELAY_PORT}/relay/{id}/{encoded}.{ext}")
}

/// 构建转发给源站的请求头（纯函数，可测）。
pub fn relay_upstream_headers(target: &RelayTarget, incoming_range: Option<&str>) -> Vec<(String, String)> {
    let mut out = Vec::new();
    if let Some(r) = target.headers.referer.as_deref().filter(|s| !s.is_empty()) {
        out.push(("referer".into(), r.to_string()));
    }
    if let Some(u) = target.headers.user_agent.as_deref().filter(|s| !s.is_empty()) {
        out.push(("user-agent".into(), u.to_string()));
    }
    for (k, v) in &target.headers.extra {
        out.push((k.clone(), v.clone()));
    }
    if let Some(r) = incoming_range.filter(|s| !s.is_empty()) {
        out.push(("range".into(), r.to_string()));
    }
    out
}

/// [lc-1749] relay 服务持有的 AppHandle：转发失败/上游拒流时 emit
/// `potplayer-relay-error` 给前端（PotPlayer 自己不会把错误报到面板）。
static RELAY_APP: OnceLock<StdMutex<Option<AppHandle>>> = OnceLock::new();

fn relay_app_handle() -> Option<AppHandle> {
    RELAY_APP
        .get_or_init(|| StdMutex::new(None))
        .lock()
        .ok()
        .and_then(|g| g.clone())
}

/// 带 AppHandle 的 [`ensure_relay`]：注册转发失败事件所需的句柄（播放路径统一走这个）。
pub async fn ensure_relay_with(app: &AppHandle) -> Result<(), String> {
    if let Ok(mut g) = RELAY_APP
        .get_or_init(|| StdMutex::new(None))
        .lock()
    {
        if g.is_none() {
            *g = Some(app.clone());
        }
    }
    ensure_relay().await
}

/// 惰性启动 relay 服务（幂等、自愈）。端口已被占用时视为已有实例在跑。
///
/// [lc-1749] 不再用「OnceLock/AtomicBool 记住已启动」的短路标志：accept 循环可能
/// 随所属 runtime 一起消亡（单测里每个 `#[tokio::test]` 一个 runtime，上一次测试
/// 结束后监听就没了），旧标志却仍声称服务在跑 → 后续请求一律连接被拒且永不自愈。
/// 现在每次调用都**尝试重新 bind**：端口仍被占（服务还活着）→ 视为已有实例；
/// 端口空闲（旧循环已死）→ 重新起一个。bind 一次的开销可忽略（每次播放才调一次）。
pub async fn ensure_relay() -> Result<(), String> {
    let listener = match tokio::net::TcpListener::bind(("127.0.0.1", RELAY_PORT)).await {
        Ok(l) => l,
        Err(e) if e.kind() == std::io::ErrorKind::AddrInUse => {
            // 已有监听则复用。真伪校验：连一下，能通 = 有活实例（本进程旧循环或另一
            // 个 AniBox）；连不上 = 端口被 TIME_WAIT 之类的残连接占着（刚退出/刚跑过
            // 单测的 60s 内常见），此时绝不能谎报成功，否则后续请求全部落空。
            match tokio::net::TcpStream::connect(("127.0.0.1", RELAY_PORT)).await {
                Ok(_) => return Ok(()),
                Err(_) => {
                    return Err(format!(
                        "播放转发端口 127.0.0.1:{RELAY_PORT} 被占用且无服务应答（可能是刚退出的残留连接，稍等约 1 分钟再试）"
                    ))
                }
            }
        }
        Err(e) => return Err(format!("启动播放转发服务失败（127.0.0.1:{RELAY_PORT}）：{e}")),
    };
    // [lc-1749] 用 tokio::spawn（当前 runtime）而不是 tauri::async_runtime::spawn：
    // 生产里两者等价（ensure_relay 只会在 tauri 命令上下文被调）；但 listener 是在
    // **当前 runtime** 上 bind 的，跨 runtime 轮询 IO 会随机失效（单测里每个
    // #[tokio::test] 一个 runtime，全局 runtime 上的 accept 任务摸着别的 runtime 的
    // listener，服务一两个连接后就死 → 连接被拒）。同 runtime 内 spawn 才稳定。
    tokio::spawn(async move {
        loop {
            match listener.accept().await {
                Ok((stream, _)) => {
                    tokio::spawn(async move {
                        let _ = handle_relay_conn(stream).await;
                    });
                }
                Err(_) => break,
            }
        }
    });
    crate::libmpv::trace(&format!("[relay] 本地转发服务已启动 127.0.0.1:{RELAY_PORT}"));
    Ok(())
}

fn parse_request(head: &str) -> Option<(String, String, HashMap<String, String>)> {
    let mut lines = head.split("\r\n");
    let first = lines.next()?;
    let mut parts = first.split_whitespace();
    let method = parts.next()?.to_ascii_uppercase();
    let target = parts.next()?.to_string();
    let mut headers = HashMap::new();
    for line in lines {
        if line.is_empty() {
            break;
        }
        if let Some((k, v)) = line.split_once(':') {
            headers.insert(k.trim().to_ascii_lowercase(), v.trim().to_string());
        }
    }
    Some((method, target, headers))
}

async fn handle_relay_conn(mut stream: tokio::net::TcpStream) {
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    // 读请求头（上限 64KB，10s 超时）
    let mut buf: Vec<u8> = Vec::with_capacity(4096);
    let mut tmp = [0u8; 4096];
    let header_end = loop {
        if let Some(pos) = find_double_crlf(&buf) {
            break Some(pos);
        }
        if buf.len() > 64 * 1024 {
            break None;
        }
        match tokio::time::timeout(std::time::Duration::from_secs(10), stream.read(&mut tmp)).await
        {
            Ok(Ok(0)) => break None,
            Ok(Ok(n)) => buf.extend_from_slice(&tmp[..n]),
            _ => break None,
        }
    };
    let Some(end) = header_end else {
        let _ = write_plain(&mut stream, 400, "Bad Request", b"").await;
        return;
    };
    let head = String::from_utf8_lossy(&buf[..end]);
    let Some((method, target_path, headers)) = parse_request(&head) else {
        let _ = write_plain(&mut stream, 400, "Bad Request", b"").await;
        return;
    };
    if method != "GET" && method != "HEAD" {
        let _ = write_plain(&mut stream, 405, "Method Not Allowed", b"").await;
        return;
    }
    let path = target_path.split('?').next().unwrap_or("");
    // 只取 `/relay/` 后第一段作为 id：可读文件名段（`/relay/<id>/<名>.mp4`）仅用于显示。
    let Some(id) = relay_id_from_path(path) else {
        let _ = write_plain(&mut stream, 404, "Not Found", b"relay target missing").await;
        return;
    };
    let Some(t) = relay_lookup(id) else {
        let _ = write_plain(&mut stream, 404, "Not Found", b"relay target expired").await;
        return;
    };

    // [lc-1749] 子资源（`~u`）：HLS 分段/密钥/子播放列表的代取地址；无 `~u` 段则
    // 转发注册的原始地址（播放列表本体）。两类请求带**同一套** Referer/UA —— 与
    // mpv 链路一致（ffmpeg(hls) 分段请求也带播放头）。
    // [lc-1751] 子资源解析改用**未截断的原始 target**（含查询串）：PotPlayer 若把
    // 百分号编码解码成原文再发请求，`~u/https://x/a.ts?tok=1` 的 `?tok=1` 是查询串，
    // 先按 `?` 截断再解析会丢 token → 分段 403。见 [`relay_sub_resource`]。
    let sub = relay_sub_resource(&target_path, id);
    let upstream_url = sub.clone().unwrap_or_else(|| t.url.clone());
    // [lc-1751] 防御性校验：转发目标必须是 http/https。真机事故根因（lc-1751 修复前）：
    // 多集库播放把本地 m3u **文件路径**注册成 relay 目标，reqwest 构建 URL 直接失败，
    // 每个请求都 502，PotPlayer 只会报「服务已关闭或地址错误」。这里把同类错误前置成
    // 可诊断的 400 + potplayer-relay-error 事件，不再让播放器只看到含糊的 502。
    if !upstream_url.starts_with("http://") && !upstream_url.starts_with("https://") {
        crate::libmpv::trace(&format!(
            "[relay] 转发失败拦截：目标不是 http/https 地址: {}",
            t.url
        ));
        if sub.is_none() {
            emit_relay_error(&t.url, "转发目标不是 http/https 地址（本地文件路径不可经 relay 转发）".into());
        }
        let _ = write_plain(&mut stream, 400, "Bad Request", b"relay target must be http(s)").await;
        return;
    }

    let client = match relay_http_client() {
        Ok(c) => c,
        Err(e) => {
            let _ = write_plain(&mut stream, 502, "Bad Gateway", e.as_bytes()).await;
            return;
        }
    };
    let upstream_method = if method == "HEAD" {
        reqwest::Method::HEAD
    } else {
        reqwest::Method::GET
    };
    let mut req = client.request(upstream_method, &upstream_url);
    for (k, v) in relay_upstream_headers(&t, headers.get("range").map(|s| s.as_str())) {
        req = req.header(k, v);
    }
    let resp = match req.send().await {
        Ok(r) => r,
        Err(e) => {
            crate::libmpv::trace(&format!("[relay] 转发失败 {upstream_url}: {e}"));
            if sub.is_none() {
                emit_relay_error(&t.url, format!("转发失败: {e}"));
            }
            let _ = write_plain(&mut stream, 502, "Bad Gateway", format!("转发失败: {e}").as_bytes())
                .await;
            return;
        }
    };
    // 播放列表本体被上游拒绝（4xx/5xx）→ PotPlayer 只会在自己窗口里报错，面板一无所知。
    // 回传一条失败事件（分段级失败不回传，避免几百个分片刷屏）。
    if sub.is_none() && !resp.status().is_success() {
        let status = resp.status();
        crate::libmpv::trace(&format!("[relay] 上游拒绝 {} → {status}", t.url));
        emit_relay_error(&t.url, format!("上游返回 {status}"));
    }

    // HLS：播放列表里的 URI 要重写，否则 PotPlayer 会把 `/relay/<id>/xxx.ts`
    // 当成同一 id 再请求一次播放列表。有头场景把 URI 包回 relay（`~u`，分段也带头）；
    // 无头场景绝对化直连源站（省一层本机转发）。
    let upstream_ct = resp
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .to_string();
    let upstream_is_hls = is_hls_content_type(&upstream_ct)
        || looks_like_hls(upstream_url.as_str())
        || looks_like_hls(resp.url().as_str());
    if upstream_is_hls && resp.status().is_success() && method != "HEAD" {
        let base = resp.url().clone();
        match resp.text().await {
            Ok(text) => {
                let wrap_prefix = t
                    .headers
                    .needs_relay()
                    .then(|| format!("http://127.0.0.1:{RELAY_PORT}/relay/{id}"));
                let rewritten = rewrite_hls_playlist(&text, &base, wrap_prefix.as_deref());
                let body = rewritten.as_bytes();
                let head = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    body.len()
                );
                if stream.write_all(head.as_bytes()).await.is_ok() {
                    if stream.write_all(body).await.is_ok() {
                        let _ = stream.flush().await;
                        if sub.is_none() {
                            crate::potplayer_track::note_relay_stream_active(id);
                        }
                    }
                }
            }
            Err(e) => {
                crate::libmpv::trace(&format!("[relay] 读取 HLS 播放列表失败 {}: {e}", t.url));
                let _ = write_plain(&mut stream, 502, "Bad Gateway", format!("读取播放列表失败: {e}").as_bytes())
                    .await;
            }
        }
        return;
    }

    let status = resp.status();
    let content_length = resp
        .headers()
        .get(reqwest::header::CONTENT_LENGTH)
        .and_then(|v| v.to_str().ok())
        .map(str::to_string);
    let mut out_headers: Vec<(String, String)> = Vec::new();
    for name in [
        reqwest::header::CONTENT_TYPE,
        reqwest::header::CONTENT_RANGE,
        reqwest::header::ACCEPT_RANGES,
        reqwest::header::LAST_MODIFIED,
        reqwest::header::ETAG,
        reqwest::header::CACHE_CONTROL,
    ] {
        if let Some(v) = resp.headers().get(&name).and_then(|v| v.to_str().ok()) {
            out_headers.push((name.as_str().to_string(), v.to_string()));
        }
    }
    if let Some(cl) = &content_length {
        out_headers.push(("content-length".into(), cl.clone()));
    } else {
        out_headers.push(("transfer-encoding".into(), "chunked".into()));
    }
    out_headers.push(("connection".into(), "close".into()));

    let reason = status.canonical_reason().unwrap_or("");
    let mut head_out = format!("HTTP/1.1 {} {}\r\n", status.as_u16(), reason);
    for (k, v) in &out_headers {
        head_out.push_str(&format!("{k}: {v}\r\n"));
    }
    head_out.push_str("\r\n");
    if stream.write_all(head_out.as_bytes()).await.is_err() {
        return;
    }
    if method == "HEAD" {
        return;
    }

    // body：有 Content-Length 直接透传；没有则用 chunked 编码，避免整段缓冲。
    let chunked = content_length.is_none();
    let track_stream = method == "GET" && sub.is_none() && status.is_success();
    let has_range = headers.contains_key("range");
    let mut written_bytes: u64 = 0;
    let mut relay_activated = false;
    let mut resp = resp;
    loop {
        match resp.chunk().await {
            Ok(Some(chunk)) => {
                if chunked {
                    let prefix = format!("{:x}\r\n", chunk.len());
                    if stream.write_all(prefix.as_bytes()).await.is_err()
                        || stream.write_all(&chunk).await.is_err()
                        || stream.write_all(b"\r\n").await.is_err()
                    {
                        return;
                    }
                } else if stream.write_all(&chunk).await.is_err() {
                    return;
                }
                if track_stream && !relay_activated {
                    written_bytes = written_bytes.saturating_add(chunk.len() as u64);
                    if written_bytes >= crate::potplayer_track::RELAY_ACTIVE_MIN_BYTES {
                        relay_activated = true;
                        crate::potplayer_track::note_relay_stream_active(id);
                    }
                }
            }
            Ok(None) => {
                if track_stream && !relay_activated && written_bytes > 0 && !has_range {
                    crate::potplayer_track::note_relay_stream_active(id);
                }
                break;
            }
            Err(e) => {
                crate::libmpv::trace(&format!("[relay] 读取上游中断: {e}"));
                break;
            }
        }
    }
    if chunked {
        let _ = stream.write_all(b"0\r\n\r\n").await;
    }
    let _ = stream.flush().await;
}

fn find_double_crlf(buf: &[u8]) -> Option<usize> {
    buf.windows(4).position(|w| w == b"\r\n\r\n")
}

async fn write_plain(
    stream: &mut tokio::net::TcpStream,
    code: u16,
    reason: &str,
    body: &[u8],
) -> std::io::Result<()> {
    use tokio::io::AsyncWriteExt;
    let head = format!(
        "HTTP/1.1 {code} {reason}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len()
    );
    stream.write_all(head.as_bytes()).await?;
    stream.write_all(body).await?;
    stream.flush().await
}

/// [lc-1749] relay 播放列表级失败 → 前端（PotPlayer 链路没有 mpv-end，失败原本
/// 只能靠用户肉眼看 PotPlayer 窗口里的报错）。WebrsPanel 按 60s 起播窗口归因展示。
fn emit_relay_error(url: &str, error: String) {
    if let Some(app) = relay_app_handle() {
        let _ = app.emit("potplayer-relay-error", json!({ "url": url, "error": error }));
    }
}

// ───────────────────────── 单测（纯逻辑，不触网） ─────────────────────────

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn seek_format_is_hh_mm_ss() {
        assert_eq!(format_seek(0.0), "00:00:00");
        assert_eq!(format_seek(59.9), "00:00:59");
        assert_eq!(format_seek(3661.0), "01:01:01");
        assert_eq!(format_seek(36000.0), "10:00:00");
        assert_eq!(format_seek(-5.0), "00:00:00");
        assert_eq!(format_seek(f64::NAN), "00:00:00");
    }

    #[test]
    fn seek_skipped_near_end() {
        assert!(should_seek(10.0, 100.0));
        assert!(should_seek(98.0, 100.0)); // 恰好 98%
        assert!(!should_seek(99.0, 100.0)); // 太靠近片尾
        assert!(!should_seek(0.0, 100.0));
        // 时长未知时允许续播
        assert!(should_seek(10.0, 0.0));
    }

    #[test]
    fn potplayer_args_order_and_subs() {
        let subs = vec![
            r"C:\a b\sub.vtt".to_string(),
            "  ".to_string(),
            r"D:\danmaku.ass".to_string(),
        ];
        let args = build_potplayer_args("http://x/y.mp4", 61.0, 600.0, &subs);
        assert_eq!(
            args,
            vec![
                "http://x/y.mp4".to_string(),
                "/seek=00:01:01".to_string(),
                r"-sub=C:\a b\sub.vtt".to_string(),
                r"-sub=D:\danmaku.ass".to_string(),
            ]
        );
    }

    #[test]
    fn potplayer_args_without_seek_or_subs() {
        let args = build_potplayer_args("http://x/y.mp4", 0.0, 0.0, &[]);
        assert_eq!(args, vec!["http://x/y.mp4".to_string()]);
    }

    #[test]
    fn player_kind_defaults_to_mpv_and_resolves() {
        // [bundle-mpv] 默认 mpv_path 为空，真实路径由 config::load 的
        // resolve_bundled_paths 注入；这里模拟已解析后的配置。
        let mut cfg = Config::default();
        cfg.mpv_path = "mpv.exe".into();
        let (kind, path) = resolve_player(&cfg).unwrap();
        assert_eq!(kind, "mpv");
        assert_eq!(path, cfg.mpv_path);

        let mut c2 = Config::default();
        c2.player_kind = "potplayer".into();
        c2.potplayer_path = String::new();
        // 没装 PotPlayer 的环境返回 Err；装了则 Ok。两者都接受，但不能 panic。
        let _ = resolve_player(&c2);

        let mut c3 = Config::default();
        c3.player_kind = "weird".into();
        assert!(resolve_player(&c3).is_err());
    }

    #[test]
    fn validate_potplayer_rejects_non_exe_and_missing() {
        assert!(validate_potplayer_path("").is_err());
        assert!(validate_potplayer_path(r"C:\definitely\missing\PotPlayerMini64.exe").is_err());

        let dir = std::env::temp_dir().join(format!("anibox-potplayer-test-{}", std::process::id()));
        let _ = std::fs::create_dir_all(&dir);
        let txt = dir.join("not-an-exe.txt");
        std::fs::write(&txt, b"x").unwrap();
        assert!(validate_potplayer_path(txt.to_string_lossy().as_ref()).is_err());

        let exe = dir.join("PotPlayerMini64.EXE");
        std::fs::write(&exe, b"MZ").unwrap();
        let resolved = validate_potplayer_path(exe.to_string_lossy().as_ref()).unwrap();
        assert!(resolved.to_lowercase().ends_with("potplayermini64.exe"));
        assert!(!resolved.starts_with(r"\\?\"));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn relay_register_lookup_and_headers() {
        // [lc-1749] 不 clear 全局表（并行测试会互相清掉对方刚注册的目标 → e2e 随机 404）。
        let target = RelayTarget {
            url: "https://example.test/a.m3u8".into(),
            headers: HttpHeaders::new(Some(" https://ref.test/ ".into()), Some(" UA/1 ".into())),
        };
        let id = relay_register(target.clone());
        assert_eq!(id.len(), 16);
        assert!(relay_url(&id).ends_with(&format!("/relay/{id}")));

        let got = relay_lookup(&id).expect("应能查回目标");
        assert_eq!(got.url, "https://example.test/a.m3u8");
        assert_eq!(got.headers.referer.as_deref(), Some("https://ref.test/"));
        assert_eq!(got.headers.user_agent.as_deref(), Some("UA/1"));

        let hs = relay_upstream_headers(&got, Some("bytes=0-1023"));
        assert_eq!(
            hs,
            vec![
                ("referer".to_string(), "https://ref.test/".to_string()),
                ("user-agent".to_string(), "UA/1".to_string()),
                ("range".to_string(), "bytes=0-1023".to_string()),
            ]
        );
        assert!(relay_lookup("nope").is_none());
    }

    #[test]
    fn headers_normalize_and_needs_relay() {
        let h = HttpHeaders::new(Some("  ".into()), None);
        assert!(!h.needs_relay());
        let h2 = HttpHeaders::new(None, Some("UA".into()));
        assert!(h2.needs_relay());
        assert_eq!(h2.user_agent.as_deref(), Some("UA"));
    }

    #[test]
    fn hls_detection() {
        assert!(looks_like_hls("https://x/a.m3u8"));
        assert!(looks_like_hls("https://x/a.M3U8?token=1"));
        assert!(looks_like_hls("https://x/a.m3u"));
        assert!(!looks_like_hls("https://x/a.mp4"));
        assert!(!looks_like_hls("https://x/a.m3u8x"));
    }

    #[test]
    fn display_name_sanitizes_and_falls_back() {
        assert_eq!(
            sanitize_display_name(" 葬送的芙莉莲 - S01E01: 冒险的终点 "),
            "葬送的芙莉莲 - S01E01_ 冒险的终点"
        );
        assert_eq!(
            sanitize_display_name(r#"a/b\c:d*e?f"g<h>i|j"#),
            "a_b_c_d_e_f_g_h_i_j"
        );
        assert_eq!(sanitize_display_name("   "), "video");
        assert_eq!(sanitize_display_name("..."), "video");
    }

    #[test]
    fn relay_url_named_encodes_readable_name() {
        let u = relay_url_named("abc123", "剧名 - S01E04: 集标题");
        assert!(u.starts_with("http://127.0.0.1:22349/relay/abc123/"));
        assert!(u.ends_with(".mp4"));
        assert!(!u.contains(' '));
        let last = u.rsplit('/').next().unwrap();
        let stem = last.trim_end_matches(".mp4");
        let decoded = urlencoding::decode(stem).unwrap();
        assert_eq!(decoded.as_ref(), "剧名 - S01E04_ 集标题");
    }

    #[test]
    fn relay_id_from_path_ignores_readable_tail() {
        assert_eq!(relay_id_from_path("/relay/abc"), Some("abc"));
        assert_eq!(relay_id_from_path("/relay/abc/%E5%89%A7%E5%90%8D.mp4"), Some("abc"));
        assert_eq!(relay_id_from_path("/relay/"), None);
        assert_eq!(relay_id_from_path("/other/abc"), None);
    }

    #[test]
    fn hls_playlist_rewrites_relative_uris() {
        let base = url::Url::parse("https://cdn.test/hls/index.m3u8").unwrap();
        let body = "#EXTM3U\n#EXTINF:10,\nseg-1.ts\n/abs/seg-2.ts\nhttps://other/x.ts\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n";
        // 无头场景：绝对化直连源站（旧行为不变）
        let out = rewrite_hls_playlist(body, &base, None);
        assert!(out.contains("https://cdn.test/hls/seg-1.ts"));
        assert!(out.contains("https://cdn.test/abs/seg-2.ts"));
        assert!(out.contains("https://other/x.ts"));
        assert!(out.contains("URI=\"https://cdn.test/hls/key.bin\""));
        assert!(out.contains("#EXTINF:10,"));
        assert!(is_hls_content_type("application/vnd.apple.mpegurl"));
        assert!(!is_hls_content_type("video/mp4"));
    }

    #[test]
    fn relay_sub_resource_parses_wrapped_and_ignores_names() {
        let enc = urlencoding::encode("https://cdn.test/hls/seg-1.ts?token=a b");
        assert_eq!(
            relay_sub_resource(&format!("/relay/abc/~u/{enc}"), "abc").as_deref(),
            Some("https://cdn.test/hls/seg-1.ts?token=a b")
        );
        assert_eq!(relay_sub_resource("/relay/abc/%E5%89%A7%E5%90%8D.mp4", "abc"), None);
        assert_eq!(relay_sub_resource("/relay/abc", "abc"), None);
        assert_eq!(relay_sub_resource("/relay/abc/~u/ftp://x", "abc"), None);
    }

    /// [lc-1751] 解码形态：播放器把百分号编码解码成原文再发请求时，`~u` 后是字面
    /// URL（含 `?query`）。解析必须保留查询串（丢 token = 分段 403）。
    #[test]
    fn relay_sub_resource_keeps_query_in_decoded_form() {
        // 解码形态（字面 URL，查询串在 ? 之后）
        assert_eq!(
            relay_sub_resource("/relay/abc/~u/https://cdn.test/hls/seg-1.ts?token=ab&sig=1", "abc")
                .as_deref(),
            Some("https://cdn.test/hls/seg-1.ts?token=ab&sig=1")
        );
        // 编码形态（%3F 在路径里）——与旧行为一致
        let enc = urlencoding::encode("https://cdn.test/hls/seg-1.ts?token=ab");
        assert_eq!(
            relay_sub_resource(&format!("/relay/abc/~u/{enc}"), "abc").as_deref(),
            Some("https://cdn.test/hls/seg-1.ts?token=ab")
        );
        // 可读名段带了无关查询串也不影响（无 ~u → 播放列表本体）
        assert_eq!(
            relay_sub_resource("/relay/abc/%E5%89%A7%E5%90%8D.mp4?range=0-", "abc"),
            None
        );
    }

    /// [lc-1751] PotPlayer 面板追加顺序：自然集序尾部环绕（对标 Fntv-Plus rotate+/add）。
    #[test]
    fn panel_append_order_wraps_naturally() {
        assert_eq!(panel_append_order(0, 0), Vec::<usize>::new());
        assert_eq!(panel_append_order(1, 0), Vec::<usize>::new());
        assert_eq!(panel_append_order(3, 0), vec![1, 2]);
        assert_eq!(panel_append_order(3, 1), vec![2, 0]);
        assert_eq!(panel_append_order(3, 2), vec![0, 1]);
        assert_eq!(panel_append_order(5, 2), vec![3, 4, 0, 1]);
        // clicked 越界钳制到最后一个
        assert_eq!(panel_append_order(3, 9), vec![0, 1]);
    }

    #[test]
    fn relay_url_named_ext_picks_hls_extension() {
        assert!(relay_url_named_ext("abc123", "ju", "m3u8").ends_with(".m3u8"));
    }

    /// [lc-1749] 有头场景：分片/密钥 URI 一律包回 relay（`~u`），分段请求才能带头。
    #[test]
    fn hls_playlist_wraps_uris_through_relay_when_headers() {
        let base = url::Url::parse("https://cdn.test/hls/index.m3u8").unwrap();
        let body = "#EXTM3U\n#EXTINF:10,\nseg-1.ts\nhttps://other/x.ts\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n";
        let prefix = "http://127.0.0.1:22349/relay/abcd0123abcd0123";
        let out = rewrite_hls_playlist(body, &base, Some(prefix));
        let wrap = |u: &str| format!("{prefix}/~u/{}", urlencoding::encode(u));
        assert!(out.contains(&wrap("https://cdn.test/hls/seg-1.ts")));
        assert!(out.contains(&wrap("https://other/x.ts")));
        assert!(out.contains(&format!("URI=\"{}\"", wrap("https://cdn.test/hls/key.bin"))));
        // 包装出的分片路径要能被 relay_sub_resource 完整还原（含查询串）
        let seg = wrap("https://cdn.test/hls/seg-1.ts");
        let path = seg.trim_start_matches("http://127.0.0.1:22349");
        assert_eq!(
            relay_sub_resource(path, "abcd0123abcd0123").as_deref(),
            Some("https://cdn.test/hls/seg-1.ts")
        );
    }

    #[test]
    fn parse_http_request_head() {
        let head = "GET /relay/abc?x=1 HTTP/1.1\r\nRange: bytes=10-\r\nUser-Agent: test\r\n";
        let (method, target, headers) = parse_request(head).unwrap();
        assert_eq!(method, "GET");
        assert_eq!(target, "/relay/abc?x=1");
        assert_eq!(headers.get("range").map(String::as_str), Some("bytes=10-"));
        assert_eq!(headers.get("user-agent").map(String::as_str), Some("test"));
    }

    /// 端到端：本地 relay 把 Range 与 Referer/UA 转发给上游，并把 206 原样回给客户端。
    /// [lc-1749] 追加 HLS 分段代转段：有头 HLS 的播放列表分片被包回 relay（`~u`），
    /// 客户端（模拟 PotPlayer）请求包装后的分片地址时，relay 解码绝对地址并带**同一套
    /// Referer/UA** 代取 —— 这是「HLS 在线源在 PotPlayer 模式可播」的关键（旧版在此
    /// 直接拒播）。全部走 127.0.0.1，不触外网。
    /// [lc-1751] 追加三段真实时序场景：
    ///   ⓪ **秒连竞态**：`ensure_relay` 返回后**立即**并发连接（模拟 PotPlayer 秒开）——
    ///      监听 bind 在 ensure_relay 内同步完成、accept 循环异步起步，连接先进内核
    ///      backlog，8 连发必须全部 200（此前真机 502 的怀疑方向之一，就此钉死）；
    ///   ③ **非 http(s) 目标回归**：本地文件路径被误注册成转发目标（lc-1751 修复前的
    ///      真机根因）必须立刻 400 + 明确文案，不再是含糊的 502 builder error；
    ///   ④ **无头 HLS 直通**（库内 NAS-HLS 经 Go 代理的形态）：无 Referer/UA 时分片
    ///      绝对化直连源站、不包 `~u`。
    ///
    /// 注意：所有 e2e 流程合在**同一个** #[tokio::test] 里 —— relay 监听 22349 的
    /// 生命周期跟所属 runtime 走，拆成多个测试在 `--test-threads=1` 下必挂（上一个
    /// 测试的 runtime 连同监听一起销毁，端口又卡 TIME_WAIT，本测试重绑失败）。
    #[tokio::test]
    async fn relay_forwards_range_and_headers() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};

        // 假源站 ①：mp4 直链（Range 场景），收 1 个连接，请求头经 oneshot 回传。
        let listener = tokio::net::TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
        let addr = listener.local_addr().unwrap();
        let (tx, rx) = tokio::sync::oneshot::channel();
        tokio::spawn(async move {
            let (mut s, _) = listener.accept().await.unwrap();
            let mut buf = [0u8; 2048];
            let n = s.read(&mut buf).await.unwrap();
            let req = String::from_utf8_lossy(&buf[..n]).to_string();
            let _ = tx.send(req);
            let body = b"hello-range";
            let head = format!(
                "HTTP/1.1 206 Partial Content\r\nContent-Length: {}\r\nContent-Range: bytes 0-10/100\r\nContent-Type: video/mp4\r\n\r\n",
                body.len()
            );
            s.write_all(head.as_bytes()).await.unwrap();
            s.write_all(body).await.unwrap();
            s.flush().await.unwrap();
        });

        // 假源站 ②：/hls/index.m3u8 返回相对分片列表；其余路径返回分片字节。
        // 收 2 个连接（播放列表 + 分片），各记一份请求头。
        let hls_listener = tokio::net::TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
        let hls_addr = hls_listener.local_addr().unwrap();
        let seen = std::sync::Arc::new(std::sync::Mutex::new(Vec::<String>::new()));
        let seen_c = seen.clone();
        tokio::spawn(async move {
            for _ in 0..2 {
                let Ok((mut s, _)) = hls_listener.accept().await else { break };
                let mut buf = [0u8; 4096];
                let n = s.read(&mut buf).await.unwrap();
                let req = String::from_utf8_lossy(&buf[..n]).to_string();
                seen_c.lock().unwrap().push(req.to_ascii_lowercase());
                let is_playlist = req.contains("index.m3u8");
                let (ct, body) = if is_playlist {
                    ("application/vnd.apple.mpegurl", "#EXTM3U\n#EXTINF:10,\nseg-1.ts\n")
                } else {
                    ("video/mp2t", "SEGDATA")
                };
                let head = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: {ct}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    body.len()
                );
                s.write_all(head.as_bytes()).await.unwrap();
                s.write_all(body.as_bytes()).await.unwrap();
                s.flush().await.unwrap();
                drop(s);
            }
        });

        // 假源站 ③（秒连竞态用）：无限接受连接，每连接回 1 字节 mp4。
        let burst_listener = tokio::net::TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
        let burst_addr = burst_listener.local_addr().unwrap();
        tokio::spawn(async move {
            loop {
                let Ok((mut s, _)) = burst_listener.accept().await else { break };
                let mut buf = [0u8; 2048];
                let _ = s.read(&mut buf).await;
                let head = "HTTP/1.1 200 OK\r\nContent-Length: 1\r\nContent-Type: video/mp4\r\nConnection: close\r\n\r\n";
                let _ = s.write_all(head.as_bytes()).await;
                let _ = s.write_all(b"B").await;
                let _ = s.flush().await;
            }
        });

        // 假源站 ④（无头 HLS 直通用）：单连接，返回相对分片播放列表。
        let plain_listener = tokio::net::TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
        let plain_addr = plain_listener.local_addr().unwrap();
        tokio::spawn(async move {
            if let Ok((mut s, _)) = plain_listener.accept().await {
                let mut buf = [0u8; 4096];
                let _ = s.read(&mut buf).await;
                let body = "#EXTM3U\n#EXTINF:10,\nseg-x.ts\n";
                let head = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    body.len()
                );
                let _ = s.write_all(head.as_bytes()).await;
                let _ = s.write_all(body.as_bytes()).await;
                let _ = s.flush().await;
            }
        });

        // （[lc-1749] 不 clear 全局表：并行测试会互相清掉对方的目标 → 随机 404）

        // ── ⓪ [lc-1751] 秒连竞态：bind 完成后**零等待**并发连接，必须全部 200 ──
        let burst_id = relay_register(RelayTarget {
            url: format!("http://{burst_addr}/burst.mp4"),
            headers: HttpHeaders::default(),
        });
        ensure_relay().await.unwrap();
        let mut burst = Vec::new();
        for _ in 0..8 {
            let u = relay_url(&burst_id);
            burst.push(tokio::spawn(async move {
                reqwest::Client::new().get(&u).send().await.unwrap().status()
            }));
        }
        for h in burst {
            assert_eq!(
                h.await.unwrap(),
                reqwest::StatusCode::OK,
                "ensure_relay 返回后立即连接（PotPlayer 秒开时序）必须成功"
            );
        }

        // ── ① Range/头透传（原有断言，保持不变）──
        let id = relay_register(RelayTarget {
            url: format!("http://{addr}/video.mp4"),
            headers: HttpHeaders::new(Some("https://ref.test/".into()), Some("UA/9".into())),
        });
        // ⓪ 已 ensure 过：这里走 AddrInUse → 连接探测 → 复用路径（生产里每次播放都会经过）
        ensure_relay().await.unwrap();

        let resp = reqwest::Client::new()
            .get(relay_url(&id))
            .header("range", "bytes=0-10")
            .send()
            .await
            .unwrap();
        assert_eq!(resp.status(), reqwest::StatusCode::PARTIAL_CONTENT);
        assert_eq!(
            resp.headers().get("content-range").unwrap(),
            "bytes 0-10/100"
        );
        let body = resp.bytes().await.unwrap();
        assert_eq!(&body[..], b"hello-range");

        let upstream = rx.await.unwrap().to_ascii_lowercase();
        assert!(upstream.contains("range: bytes=0-10"), "Range 必须透传: {upstream}");
        assert!(upstream.contains("referer: https://ref.test/"), "Referer 必须转发: {upstream}");
        assert!(upstream.contains("user-agent: ua/9"), "UA 必须转发: {upstream}");

        // ── ② [lc-1749] 有头 HLS：分片包回 relay 代转 ──
        let hls_id = relay_register(RelayTarget {
            url: format!("http://{hls_addr}/hls/index.m3u8"),
            headers: HttpHeaders::new(Some("https://ref.test/".into()), Some("UA/9".into())),
        });
        // 播放列表：分片被包回 relay
        let resp = reqwest::Client::new().get(relay_url(&hls_id)).send().await.unwrap();
        assert_eq!(resp.status(), reqwest::StatusCode::OK);
        assert!(resp
            .headers()
            .get("content-type")
            .and_then(|v| v.to_str().ok())
            .unwrap_or("")
            .contains("mpegurl"));
        let body = resp.text().await.unwrap();
        let seg_line = body
            .lines()
            .find(|l| l.starts_with(&format!("http://127.0.0.1:{RELAY_PORT}/")))
            .expect("分片 URI 应被包回 relay");
        let expected = format!(
            "http://127.0.0.1:{RELAY_PORT}/relay/{hls_id}/~u/{}",
            urlencoding::encode(&format!("http://{hls_addr}/hls/seg-1.ts"))
        );
        assert_eq!(seg_line, &expected, "播放列表分片应包装为 ~u 形态: {body}");

        // 请求包装后的分片地址 → relay 解码绝对地址代取，字节原样回传
        let resp2 = reqwest::Client::new().get(seg_line).send().await.unwrap();
        assert_eq!(resp2.status(), reqwest::StatusCode::OK);
        assert_eq!(&resp2.bytes().await.unwrap()[..], b"SEGDATA");

        // HLS 的两次上游请求（列表 + 分片）都必须带 Referer/UA
        let reqs = seen.lock().unwrap();
        assert_eq!(reqs.len(), 2, "应恰好发生两次上游请求: {reqs:?}");
        for r in reqs.iter() {
            assert!(r.contains("referer: https://ref.test/"), "Referer 必须代转: {r}");
            assert!(r.contains("user-agent: ua/9"), "UA 必须代转: {r}");
        }
        drop(reqs);

        // ── ③ [lc-1751] 回归：本地文件路径被误注册成转发目标（真机根因形态）→ 400 ──
        let bad_id = relay_register(RelayTarget {
            url: r"C:\Users\x\AppData\Local\Temp\anibox-playlist.m3u".into(),
            headers: HttpHeaders::default(),
        });
        let resp = reqwest::Client::new().get(relay_url(&bad_id)).send().await.unwrap();
        assert_eq!(
            resp.status(),
            reqwest::StatusCode::BAD_REQUEST,
            "非 http(s) 转发目标必须 400（修复前是 502 builder error → PotPlayer「服务已关闭或地址错误」）"
        );
        let body = resp.bytes().await.unwrap();
        assert_eq!(&body[..], b"relay target must be http(s)");

        // ── ④ [lc-1751] 无头 HLS 直通（库内 NAS-HLS 形态）：分片绝对化、不包 ~u ──
        let plain_id = relay_register(RelayTarget {
            url: format!("http://{plain_addr}/hls/index.m3u8"),
            headers: HttpHeaders::default(),
        });
        let resp = reqwest::Client::new().get(relay_url(&plain_id)).send().await.unwrap();
        assert_eq!(resp.status(), reqwest::StatusCode::OK);
        let body = resp.text().await.unwrap();
        assert_eq!(
            body.contains(&format!("http://{plain_addr}/hls/seg-x.ts")),
            true,
            "相对分片应绝对化为源站地址: {body}"
        );
        assert!(!body.contains("~u/"), "无头场景不应包 ~u: {body}");

        // ── ⑤ PotPlayer 切集 Relay 活跃流追踪：忽略 HEAD/小探针，仅真流（≥256KiB）触发切集 ──
        let stream_listener = tokio::net::TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
        let stream_addr = stream_listener.local_addr().unwrap();
        tokio::spawn(async move {
            loop {
                let Ok((mut s, _)) = stream_listener.accept().await else { break };
                let mut buf = [0u8; 4096];
                let Ok(n) = s.read(&mut buf).await else { continue };
                let req = String::from_utf8_lossy(&buf[..n]).to_string();
                let is_head = req.starts_with("HEAD ");
                let is_probe = req.to_ascii_lowercase().contains("range: bytes=0-65535");
                let payload_len = if is_head {
                    0
                } else if is_probe {
                    65536
                } else {
                    (crate::potplayer_track::RELAY_ACTIVE_MIN_BYTES as usize) + 4096
                };
                let status = if is_probe {
                    "206 Partial Content"
                } else {
                    "200 OK"
                };
                let head = format!(
                    "HTTP/1.1 {status}\r\nContent-Type: video/mp4\r\nContent-Length: {payload_len}\r\nConnection: close\r\n\r\n"
                );
                let _ = s.write_all(head.as_bytes()).await;
                if !is_head && payload_len > 0 {
                    let body = vec![0x5Au8; payload_len];
                    let _ = s.write_all(&body).await;
                }
                let _ = s.flush().await;
            }
        });

        let ep1_id = relay_register(RelayTarget {
            url: format!("http://{stream_addr}/ep1.mp4"),
            headers: HttpHeaders::default(),
        });
        let ep2_id = relay_register(RelayTarget {
            url: format!("http://{stream_addr}/ep2.mp4"),
            headers: HttpHeaders::default(),
        });
        let test_gen = 888_001u64;
        crate::potplayer_track::begin_session(
            test_gen,
            "series-g1",
            "fnos",
            crate::potplayer_track::PotEpisode {
                relay_id: ep1_id.clone(),
                upstream_url: "http://127.0.0.1:22346/api/v1/playvideo/ep1-guid?token=t".into(),
                item_guid: "ep1-guid".into(),
                display_stem: "测试剧 - S1E1".into(),
                episode_label: "S1E1".into(),
                duration_secs: 1440.0,
            },
        );
        crate::potplayer_track::register_episode(
            test_gen,
            crate::potplayer_track::PotEpisode {
                relay_id: ep2_id.clone(),
                upstream_url: "http://127.0.0.1:22346/api/v1/playvideo/ep2-guid?token=t".into(),
                item_guid: "ep2-guid".into(),
                display_stem: "测试剧 - S1E2".into(),
                episode_label: "S1E2".into(),
                duration_secs: 1440.0,
            },
        );

        let client = reqwest::Client::new();
        // HEAD 列表探测不能触发切集
        let _ = client.head(relay_url(&ep2_id)).send().await.unwrap();
        assert_eq!(
            crate::potplayer_track::resolve_active_episode(test_gen, Some("PotPlayer"))
                .unwrap()
                .episode
                .item_guid,
            "ep1-guid",
            "HEAD 请求绝不能误触发切集"
        );
        // 64KiB Range 探针不能触发切集
        let _ = client
            .get(relay_url(&ep2_id))
            .header("range", "bytes=0-65535")
            .send()
            .await
            .unwrap()
            .bytes()
            .await
            .unwrap();
        assert_eq!(
            crate::potplayer_track::resolve_active_episode(test_gen, Some("PotPlayer"))
                .unwrap()
                .episode
                .item_guid,
            "ep1-guid",
            "小 Range 元数据探针绝不能误触发切集"
        );
        // 真实视频流（> 256KiB）立刻触发切到第 2 集
        let _ = client
            .get(relay_url(&ep2_id))
            .send()
            .await
            .unwrap()
            .bytes()
            .await
            .unwrap();
        assert_eq!(
            crate::potplayer_track::resolve_active_episode(test_gen, Some("PotPlayer"))
                .unwrap()
                .episode
                .item_guid,
            "ep2-guid",
            "第 2 集进入视频流传输后必须自动切换追踪到第 2 集"
        );
        // 切回第 1 集也能再次识别
        let _ = client
            .get(relay_url(&ep1_id))
            .send()
            .await
            .unwrap()
            .bytes()
            .await
            .unwrap();
        assert_eq!(
            crate::potplayer_track::resolve_active_episode(test_gen, Some("PotPlayer"))
                .unwrap()
                .episode
                .item_guid,
            "ep1-guid",
            "切回第 1 集后必须切回追踪第 1 集"
        );
        crate::potplayer_track::clear_session(test_gen);
    }

    #[test]
    fn reuse_load_commands_resets_playlist_start_before_loading() {
        let multi = reuse_load_commands(r"C:\Temp\anibox-playlist.m3u", Some(0));
        assert_eq!(
            multi,
            vec![
                json!(["set_property", "playlist-start", 0]),
                json!(["loadlist", r"C:\Temp\anibox-playlist.m3u", "replace"]),
            ]
        );

        let multi_ep3 = reuse_load_commands(r"C:\Temp\anibox-playlist.m3u", Some(2));
        assert_eq!(
            multi_ep3,
            vec![
                json!(["set_property", "playlist-start", 2]),
                json!(["loadlist", r"C:\Temp\anibox-playlist.m3u", "replace"]),
            ]
        );

        let single = reuse_load_commands(r"C:\Temp\anibox-play.m3u8", None);
        assert_eq!(
            single,
            vec![
                json!(["set_property", "playlist-start", "auto"]),
                json!(["loadfile", r"C:\Temp\anibox-play.m3u8", "replace"]),
            ]
        );
    }
}

/// 纯函数：生成复用 mpv 会话时的加载 IPC 命令序列（先重置 `playlist-start` 再加载，
/// 杜绝上次冷启动 `--playlist-start=N` 残留与 `set playlist-pos <number>` 类型被拒）。
fn reuse_load_commands(url: &str, playlist_start: Option<usize>) -> Vec<serde_json::Value> {
    match playlist_start {
        Some(idx) => vec![
            json!(["set_property", "playlist-start", idx]),
            json!(["loadlist", url, "replace"]),
        ],
        None => vec![
            json!(["set_property", "playlist-start", "auto"]),
            json!(["loadfile", url, "replace"]),
        ],
    }
}
