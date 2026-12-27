//! 统一播放启动入口（launch）与 mpv 会话创建/复用管线（launch_mpv）。

use super::detect::*;
use super::potplayer::launch_potplayer;
use crate::config::Config;
use crate::AppState;
use serde_json::json;
use tauri::AppHandle;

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
                            .and_then(|m| *m.pid.lock().unwrap_or_else(|e| e.into_inner()));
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
                        .and_then(|m| *m.pid.lock().unwrap_or_else(|e| e.into_inner()));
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
pub(super) async fn launch_mpv(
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
    let delete_ctx = super::current_delete_context();
    #[cfg(not(target_os = "windows"))]
    let _ = &delete_ctx;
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
    #[cfg(target_os = "windows")]
    let delete_script_ready = match crate::nas_delete::prepare_mpv_delete_script(delete_ctx.as_ref()) {
        Ok((script, context)) => {
            extra.push(format!("--script={}", script.display()));
            extra.push(format!(
                "--script-opts-append=anibox_delete-context={}",
                context.display()
            ));
            true
        }
        Err(e) => {
            crate::libmpv::trace(&format!("[nas-delete] 准备 mpv 删除脚本失败: {e}"));
            false
        }
    };
    #[cfg(not(target_os = "windows"))]
    let delete_script_ready = false;
    let mut slot = state.mpv.lock().await;
    let existing = match slot.as_ref() {
        Some(m) if !m.is_dead().await && (!delete_script_ready || m.has_delete_script()) => {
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

/// 纯函数：生成复用 mpv 会话时的加载 IPC 命令序列（先重置 `playlist-start` 再加载，
/// 杜绝上次冷启动 `--playlist-start=N` 残留与 `set playlist-pos <number>` 类型被拒）。
pub(super) fn reuse_load_commands(url: &str, playlist_start: Option<usize>) -> Vec<serde_json::Value> {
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

