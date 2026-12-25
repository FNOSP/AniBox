//! PotPlayer 启动、potctl 进度轮询 watcher、整季面板追加与本地 HTTP Relay 转发服务。

use super::detect::*;
use crate::AppState;
use serde_json::{json, Value};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::Ordering;
use std::sync::{Mutex as StdMutex, OnceLock};
use tauri::{AppHandle, Emitter, Manager};

#[allow(clippy::too_many_arguments)]
pub(super) async fn launch_potplayer(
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

pub(super) fn spawn_potplayer_watcher(app: AppHandle, pid: u32, generation: u64, potctl: Option<PathBuf>) {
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
pub(super) fn pid_alive(pid: u32) -> bool {
    crate::winproc::pid_alive(pid)
}

pub(super) async fn potctl_info(potctl: &Path) -> Option<Value> {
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

pub(super) static RELAYS: OnceLock<StdMutex<HashMap<String, RelayTarget>>> = OnceLock::new();

pub(super) fn relay_map() -> &'static StdMutex<HashMap<String, RelayTarget>> {
    RELAYS.get_or_init(|| StdMutex::new(HashMap::new()))
}

/// 注册一个转发目标，返回 id。
pub fn relay_register(target: RelayTarget) -> String {
    let id = format!("{:016x}", rand::random::<u64>());
    relay_map().lock().unwrap_or_else(|e| e.into_inner()).insert(id.clone(), target);
    id
}

pub fn relay_lookup(id: &str) -> Option<RelayTarget> {
    relay_map().lock().unwrap_or_else(|e| e.into_inner()).get(id).cloned()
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

pub(super) fn rewrite_uri_attributes(line: &str, abs: &dyn Fn(&str) -> String) -> String {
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
pub(super) static RELAY_APP: OnceLock<StdMutex<Option<AppHandle>>> = OnceLock::new();

pub(super) fn relay_app_handle() -> Option<AppHandle> {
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

pub(super) fn parse_request(head: &str) -> Option<(String, String, HashMap<String, String>)> {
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

pub(super) async fn handle_relay_conn(mut stream: tokio::net::TcpStream) {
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

pub(super) fn find_double_crlf(buf: &[u8]) -> Option<usize> {
    buf.windows(4).position(|w| w == b"\r\n\r\n")
}

pub(super) async fn write_plain(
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
pub(super) fn emit_relay_error(url: &str, error: String) {
    if let Some(app) = relay_app_handle() {
        let _ = app.emit("potplayer-relay-error", json!({ "url": url, "error": error }));
    }
}

