//! 播放器路径探测/校验、HttpHeaders、PotPlayer 参数纯函数、进程停播与主窗显隐。

use crate::config::Config;
use crate::AppState;
use serde_json::json;
use std::path::{Path, PathBuf};
use super::potplayer::pid_alive;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::OnceLock;
use tauri::{AppHandle, Emitter};

/// relay 监听端口。刻意避开 22346（Go 代理）与 22347（弹幕 shim）。
pub const RELAY_PORT: u16 = 22349;

/// PotPlayer 本地流转发复用 HTTP 客户端（所有 HLS/TS 分片与 Range 请求复用连接池，
/// 避免单场电影数百个 TS 分片反复重建 TLS 证书库与握手；不设总超时以支持长片流式转发）。
pub(super) fn relay_http_client() -> Result<&'static reqwest::Client, String> {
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
pub(super) const POTPLAYER_CANDIDATES: [&str; 2] = [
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

pub(super) fn strip_verbatim_prefix(s: &str) -> String {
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
pub(super) static POTPLAYER_GEN: AtomicU64 = AtomicU64::new(0);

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
pub(super) async fn hide_main_window(app: &AppHandle, title: &str) {
    crate::mpv_integrated::hide_main_with_transition(app, title).await;
}

/// 播放器关闭后恢复主窗：
/// 彻底废除旧版会 1.2s 后反噬掉到桌面最底下的 `set_always_on_top(true/false)`，
/// 统一走主窗 UI 线程 `AttachThreadInput` 真前台激活 + 影院揭幕物理弹簧过渡 + 退播前台守护。
pub(super) fn restore_main_window(app: &AppHandle) {
    crate::mpv_integrated::restore_hidden_main_with_transition(app.clone());
}

/// [lc-2057] 等 mpv 进程退出后恢复主窗（仅自带 mpv 这一支；PotPlayer 不参与）。
///
/// 为什么盯进程而不是 `mpv-load` 的 `phase=ended`：那个事件在**单集播完**（eof）时
/// 也会发，整季连播/切下一集都会误触发，主窗会在一集之间闪出来。mpv 是常驻会话
/// （`--idle=yes --keep-open=yes`），用户按 ✕ 才是真退出。
pub(super) fn spawn_exit_watcher(app: AppHandle, pid: Option<u32>) {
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

