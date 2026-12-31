//! MpvSession 进程拉起、IPC 连接、异步命令派发与事件监听循环实现。

use serde_json::{json, Value};
use std::collections::HashMap;
use std::io::Write;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use tokio::sync::oneshot;
use tauri::{AppHandle, Emitter, Manager};
use super::ipc::*;
use super::window::*;

impl MpvSession {
    /// [lc-2101] 设置竖屏标志（复用会话时切换横竖屏；下一次 file-loaded 生效）。
    pub fn set_vertical(&self, vertical: bool) {
        self.vertical
            .store(vertical, std::sync::atomic::Ordering::Release);
    }

    /// [lc-2108] 记录期望窗口标题（file-loaded 兜底重设用）。
    pub fn set_title_hint(&self, title: &str) {
        *self.title_hint.lock().unwrap_or_else(|e| e.into_inner()) = Some(title.to_string());
    }

    /// [lc-2105] 当前是否为竖屏片源会话。
    pub async fn vertical_pixels(&self) -> bool {
        self.vertical.load(std::sync::atomic::Ordering::Acquire)
    }

    /// 当前会话是否为软件内一体模式。
    pub fn is_integrated(&self) -> bool {
        self.integrated
    }

    /// 拉起独立 mpv 进程并连上 IPC（幂等：实例常驻，播放/停止只切播放状态）
    ///
    /// `initial_url`：启动即加载的播放列表/直链（None = idle 启动，等 loadfile）。
    /// `force_title`：**随命令行下发的 `--force-media-title`**。必须在命令行而不是靠
    /// IPC `set` —— 实测（探针）：IPC `set force-media-title` 只在设置那一刻生效，
    /// 而容器自带的 `Title` tag（我们这来源的 MP4 常带繁体标题）会在 **loadfile 后**覆盖
    /// media-title，于是 uosc_danmaku 读到的是无季集标记的容器标题 → 判「非剧集」跳过
    /// B站搜索。命令行下发的值优先级最高，容器 tag 不再能顶掉它。
    /// `extra_args`：追加的**启动参数**（如在线源的 `--referrer/--user-agent/--http-header-fields`，
    /// 见 `http_header_args`）。同样属于「打开那一刻才读」的东西，必须随命令行下发、不靠启动期 IPC。
    pub async fn launch(
        app: AppHandle,
        mpv_path: &str,
        initial_url: Option<String>,
        force_title: Option<String>,
        extra_args: Vec<String>,
        // [lc-2101] 竖屏（短剧）：窗口按 --autofit 高度自适应，宽度跟随视频真实比例（零黑边）
        vertical: bool,
        integrated: bool,
        integrated_snap: Option<crate::mpv_integrated::WindowSnapshot>,
    ) -> Result<Arc<MpvSession>, String> {
        let name = format!("anibox-mpv-{}", std::process::id());
        let path = pipe_path(&name);
        // [lc-2101] 竖屏标志：存进会话，每次 loadfile 前可更新（复用会话也能换横竖屏）
        let vertical_flag = Arc::new(std::sync::atomic::AtomicBool::new(vertical));
        let title_hint: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));
        crate::libmpv::trace_reset(&format!("launch(mpv.exe) pid={}", std::process::id()));

        // 播放器皮肤已强制锁定为透明悬浮（clear），起播前同步写入 anibox_skin.conf 覆盖任何老残余
        crate::config::apply_player_skin(&app, crate::config::PLAYER_SKIN_LOCKED);
        // [lc-2008/lc-2178/lc-3170] 仅随包 mpv（含 MSIX 可写配置重定向）才禁用 uosc 可视元素并启用
        // modernz 命令行护栏：外置 mpv-local 未必装有随包 modernz.lua，盲目传 uosc-disable_elements
        // 会把用户外置 mpv 的导航条与顶栏关闭 ✗ 一起禁用成光秃秃无控件窗口。
        let cfg_now = app.state::<crate::AppState>().config.read().await.clone();
        let store_cfg_dir = crate::store_edition::mpv_config_dir_arg(&app);
        let uses_bundled_mpv = store_cfg_dir.is_some()
            || cfg_now.player_kind != "mpv-local"
            || std::path::Path::new(mpv_path)
                .parent()
                .map(|p| p.join("portable_config").join("scripts").join("modernz.lua").is_file())
                .unwrap_or(false);
        // [lc-2075] 玻璃模糊逃生开关：玻璃 shader 挂在 OUTPUT 上会引入全尺寸中间
        // pass，个别显卡/驱动呈现偏色（外部用户「画面发蓝」，uosc 皮肤不挂此
        // shader、无此现象，本机亦无法复现）。关掉即不挂载，渲染路径与 uosc 一致。
        let glass_blur = cfg_now.player_glass_blur;

        // ── 1) 启动 mpv.exe
        // [lc-1552] 改为 **Rust 直接 spawn**（原为 pwsh Start-Process 中转，白花 ~450ms）：
        //   · 实测：直接 Popen → 6ms 就返回；经 pwsh → 454ms（pwsh 冷启本身约 440ms）。
        //   · lc-079 当年记的「Rust/tokio 直接 spawn 必死」是 **--wid 内嵌时代**的结论；
        //     现在已是独立窗口（lc-106），实测直接 spawn 的 mpv 连播 8s 稳定存活、
        //     IPC 正常、窗口正常（本机验证）。
        //   · tokio 的 child.id() 本来就能拿 PID，不需要 pwsh -PassThru。
        //   · 用 kill_on_drop(false)：mpv 要活过本次调用（会话常驻，播放/停止只切状态）。
        let log_path = std::env::temp_dir().join("anibox-mpv.log");
        let mut args = vec![
            format!("--input-ipc-server={}", path),
            "--idle=yes".to_string(),
            "--keep-open=yes".to_string(),
            "--force-window=immediate".to_string(),
            "--terminal=no".to_string(),
            // [lc-101] 关掉 ytdl_hook：直链是我们的 Go 代理，永远不需要 yt-dlp；
            // 但加载失败时 mpv 会自动跑 `ytdl_hook/on_load_fail`（实测会去叫 yt-dlp，白折腾 0.3s+
            // 并污染日志）。关掉让失败路径干净。
            "--ytdl=no".to_string(),
            // 允许拖动画面/边缘移动窗口（border=no 时这是唯一的拖动方式）。
            // 之前关掉是为了避免误拖，但用户反馈窗口无法移动，这里恢复默认行为。
            "--window-dragging=yes".to_string(),
            format!("--log-file={}", log_path.to_string_lossy()),
        ];
        if uses_bundled_mpv {
            // [lc-2008/lc-2178] 玻璃/透明皮肤：uosc 只当菜单服务（全部可视元素禁用）
            args.push(
                "--script-opts-append=uosc-disable_elements=top_bar,timeline,controls,volume,pause_indicator,buffering_indicator,window_border"
                    .to_string(),
            );
            // [lc-3170] 命令行级皮肤门控 + modernz 核心热区/顶栏护栏（免疫旧 modernz.conf 残留与只读目录）
            args.extend(crate::mpv_profile::build_modernz_guard_args());
        }
        // [store/msix] MSIX 安装目录严格只读（C:\Program Files\WindowsApps\...），
        // 需显式将 mpv 配置目录指向可写的 <app_data_dir>/mpv-portable-config。
        if let Some(cfg_dir) = store_cfg_dir {
            args.push(format!("--config-dir={}", cfg_dir.to_string_lossy()));
        }
        // [lc-2365] 续播存档固定放**应用数据目录**，不再用安装目录下的
        // `portable_config/watch_later`。
        //
        // 为什么必须搬：mpv 默认把 watch-later 写在自己的配置目录里，而随包 mpv 的
        // 配置目录是**安装目录内**的 `third_party/fntv-mpv/portable_config`。卸载/
        // 覆盖安装会连同该目录一起清掉 → 续播点全丢（用户实测「重装后每次都从 0 开始」）。
        // 用户数据目录与 tauri identifier 同源，卸载默认保留（只有安装器里勾选
        // 「删除应用数据」才会清），符合「播放进度属于用户数据」的语义。
        //
        // 目录**必须预先创建**：mpv 不会自己建父目录，写不进去只会打一行
        // `Can't save state to …` 然后静默放弃（随包 mpv v0.41 实测）。
        {
            let dir = crate::fnos_progress::watch_later_dir(&app);
            let _ = std::fs::create_dir_all(&dir);
            args.push(format!("--watch-later-dir={}", dir.to_string_lossy()));
            // 老版本把续播点存在安装目录里：首次运行把它们迁移过来，否则老用户升级后
            // 仍会觉得「续播没了」。只补缺失文件、绝不覆盖已有（跨版本安全）。
            crate::fnos_progress::migrate_legacy_watch_later(&app, &dir);
        }
        // [lc-2053] 启动窗口 = 主窗物理宽度 × 16:9 反推高度：和软件差不多大，
        // 且 16:9 片源正好铺满不留上下黑边。装不进工作区时 window_size_for 收边。
        // 软件内一体模式改为直接对齐主窗真实矩形 + 最大化态 + 禁自动改窗比例（原独立模式不动）。
        if integrated {
            args.extend(crate::mpv_integrated::mpv_startup_args(integrated_snap));
        } else if let Some(geo) = startup_geometry(&app, vertical) {
            args.push(geo);
            args.push("--autofit-larger=94%x94%".to_string());
        }
        // [adaptive-profile] 硬件自适应渲染档位：按本机显卡/内存/CPU 及用户偏好生成覆盖参数
        // （命令行 flags=8 优先于 mpv.conf / mpv-user.conf 的 flags=4，确保低配机自动降级生效）。
        let hw = crate::mpv_profile::detect_hardware();
        let render_tier = crate::mpv_profile::resolve_tier(
            &cfg_now.mpv_render_profile,
            &hw,
            cfg_now.perf_mode,
        );
        crate::libmpv::trace(&format!(
            "[mpv/profile] gpu=\"{}\" mem={}MB cores={} requested={} perf_mode={} -> effective={}",
            hw.primary_gpu,
            hw.memory_mb,
            hw.cpu_cores,
            cfg_now.mpv_render_profile,
            cfg_now.perf_mode,
            render_tier.as_str()
        ));
        args.extend(crate::mpv_profile::build_mpv_profile_args(
            render_tier,
            glass_blur,
        ));
        // [lc-2320] 系统 HDR 状态传给 fntv_rtx.lua。
        // 为什么不在 Lua 里读：mpv 的 video-target-params/gamma 在 SDR 片源上恒为 srgb
        // ——即便系统 HDR 开着也不会变成 pq（它描述的是「这次输出用什么」，而 mpv 在
        // 没有 HDR 片源时不会把 swapchain 切到 PQ）。所以 RTX Video HDR 的开启条件
        // 只能在启动时由 Rust 问一次 Windows（DisplayConfig），经 script-opts 传进去。
        // 值变化（用户中途开 HDR）不会即时反映——重开一次播放即可，代价可接受。
        args.push(format!(
            "--script-opts-append=fntv_rtx-system_hdr={}",
            if crate::rtx::system_hdr_enabled() { "yes" } else { "no" }
        ));
        if let Some(t) = force_title {
            if !t.is_empty() {
                args.push(format!("--force-media-title={t}"));
            }
        }
        // [lc-1621] 在线源的头参数（--referrer/--user-agent/--http-header-fields）随命令行下发：
        // 与 initial_url 同属「打开那一刻才读」，必须启动前给到，不能靠启动期 IPC（会卡）。
        args.extend(extra_args);
        if let Some(u) = initial_url {
            args.push(u);
        }
        // 非 Windows：Unix socket 文件若残留（上次异常退出），mpv 会因 bind 失败而启动不了，
        // 先清掉旧文件。
        #[cfg(not(target_os = "windows"))]
        {
            let _ = std::fs::remove_file(&path);
        }
        let mut command = tokio::process::Command::new(mpv_path);
        // [lc-1781] 把应用自身路径带给 mpv：sub-assrt.lua 用它作哈希助手
        // （`<exe> --subtitle-hash <file>` → 迅雷 gcid / OpenSubtitles moviehash）。
        if let Ok(exe) = std::env::current_exe() {
            command.env("ANIBOX_EXE", exe);
        }
        // [lc-2195] 随包 CA 证书：mpv 的 ffmpeg/OpenSSL 在 Windows 找不到系统根证书，
        // 所有 HTTPS 源（IPTV relay/直链、在线影视）会 TLS 校验失败 → 黑屏。
        // 只给 mpv 子进程注入 SSL_CERT_FILE（随包 Mozilla CA），不关闭 TLS 校验。
        if let Some(ca) = crate::config::ca_bundle_path(&app) {
            command.env("SSL_CERT_FILE", ca);
        } else {
            crate::libmpv::trace("[lc-2195] 未找到随包 CA 证书（ca-bundle.crt），HTTPS 源可能 TLS 校验失败");
        }
        // [lc-1820] AI 增强组件就绪时注入 VapourSynth 运行环境：mpv 的 vapoursynth
        // 滤镜经 VSScript.dll（PATH 定位）加载组件内 Python；PATH 前置 runtime 与
        // vapoursynth 子目录。进程启动前设好，运行时切引擎无需再动环境。
        // [lc-2546] TRT 扩展大包已整体下线（下载/落位易翻车、收益仅 ~20%），相关
        // PATH 追加分流一并删除；超分只保留基础包 DML 档。
        if let Some(root) = crate::enhance::enhance_root(&app) {
            if crate::enhance::runtime_ready(&app) {
                let rt = root.join("runtime");
                let vs_py = rt.join("Lib").join("site-packages").join("vapoursynth");
                command.env("VSSCRIPT_PATH", vs_py.join("vsscript.dll"));
                command.env("PYTHONNOUSERSITE", "1");
                command.env("PYTHONDONTWRITEBYTECODE", "1");
                if let Ok(path_var) = std::env::var("PATH") {
                    let extra = format!("{};{}", rt.display(), vs_py.display());
                    command.env("PATH", format!("{};{}", extra, path_var));
                }
            }
        }
        command
            // [lc-2008] 玻璃皮肤非选中时上面的占位项为空串，过滤掉再传给 mpv
            .args(args.iter().filter(|a| !a.is_empty()).collect::<Vec<_>>())
            .stdin(std::process::Stdio::null())
            .stdout(std::process::Stdio::null())
            .stderr(std::process::Stdio::null());
        // CREATE_NO_WINDOW：别给 mpv 弹一个控制台窗口（pwsh 时代由 -WindowStyle Hidden 承担）。
        // 仅 Windows 有该方法；其它平台无需处理。
        #[cfg(target_os = "windows")]
        {
            command.creation_flags(0x0800_0000);
        }
        let child = command
            .spawn()
            .map_err(|e| format!("拉起 mpv 失败: {e}"))?;
        let pid = child.id();
        crate::libmpv::trace(&format!(
            "mpv.exe spawned pid={pid:?} args={args:?}（直接 spawn，无 pwsh 中转）"
        ));
        // 不持有 child：mpv 要活过本次 launch（会话常驻，播放/停止只切状态），
        // 退出统一走 shutdown() 的 TerminateProcess（它只认 pid，不需要句柄）。
        drop(child);
        // [lc-1900] 登记 PID + 挂进「句柄关闭即杀」的 job：关机时 tao 直接 process::exit(0)，
        // 本应用的退出钩子跑不到，靠 job 保证 mpv 不会留成孤儿（见 winproc 模块头）。
        if let Some(pid) = pid {
            crate::winproc::track(pid);
            crate::winproc::assign_kill_on_close_job(pid);
            // 一体模式：拿到 pid 的第 0ms 立即启动抢先 cloak 探窗，在 mpv 窗口首次 ShowWindow 上屏前罩住它
            if integrated {
                crate::mpv_integrated::spawn_pre_cloak(pid);
            }
        }

        // ── 2) 连 IPC（mpv 起得要一会儿，重试 ~20s）
        // Windows：命名管道 → File::open；Linux/macOS：Unix socket → UnixStream::connect。
        let mut file: Option<IpcStream> = None;
        for _ in 0..100 {
            let conn = {
                #[cfg(target_os = "windows")]
                {
                    std::fs::OpenOptions::new()
                        .read(true)
                        .write(true)
                        .open(&path)
                        .ok()
                }
                #[cfg(not(target_os = "windows"))]
                {
                    std::os::unix::net::UnixStream::connect(&path).ok()
                }
            };
            if let Some(f) = conn {
                file = Some(f);
                break;
            }
            tokio::time::sleep(std::time::Duration::from_millis(200)).await;
        }
        let file = file.ok_or_else(|| {
            format!(
                "连不上 mpv IPC 管道（mpv 是否已退出？见 {}）",
                log_path.display()
            )
        })?;

        // ── [lc-1907] mpv 窗口 owner 收编（原型 v1，仅 Windows）：IPC 连上 = mpv 已就绪，
        // 后台异步收编，不阻塞 launch（失败只 trace，行为退化为独立窗口）。
        // pid 在下方被 move 进 pid_slot，这里先取值（Option<u32> 是 Copy）。
        //
        // [lc-2334] 窗口/任务栏图标**不在这里设**。运行时对 mpv 窗口发 WM_SETICON 只会
        // 写窗口自己的图标槽，而 mpv 窗口类自带图标（GCLP_HICON，取自 exe 资源的
        // IDI_ICON1 组），Win11 任务栏按钮取的是类图标 —— 所以那条路日志显示"设成功"
        // 但任务栏纹丝不动。图标改由构建期 tools/patch-mpv-icon.mjs 写进 mpv.exe
        // 自身资源，运行时无需任何动作。
        #[cfg(target_os = "windows")]
        if !integrated {
            let app2 = app.clone();
            tauri::async_runtime::spawn(async move {
                if let Some(pid) = pid {
                    adopt_window_owner(app2, pid).await;
                }
            });
        }

        let tx = Arc::new(Mutex::new(Some(file)));
        let pending: Arc<Mutex<HashMap<u64, oneshot::Sender<Value>>>> =
            Arc::new(Mutex::new(HashMap::new()));
        let next_id = Arc::new(AtomicU64::new(1));
        let pid_slot = Arc::new(Mutex::new(pid));
        let fs_expect: Arc<Mutex<Option<bool>>> = Arc::new(Mutex::new(None));
        let session = Arc::new(MpvSession {
            tx: tx.clone(),
            pending: pending.clone(),
            next_id: next_id.clone(),
            pid: pid_slot.clone(),
            fs_expect: fs_expect.clone(),
            vertical: vertical_flag.clone(),
            title_hint: title_hint.clone(),
            integrated,
        });

        // ── 3) 读线程：事件 → tauri emit；回包 → 唤醒等待者
        {
            let read_file = tx
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .as_ref()
                .and_then(|f| f.try_clone().ok())
                .ok_or_else(|| "IPC 管道复制失败".to_string())?;
            let app2 = app.clone();
            let pending2 = pending.clone();
            let fs_expect2 = fs_expect.clone();
        // [lc-2101] 竖屏标志：会话常驻，每次 loadfile 前由 set_vertical 更新
        let vertical2 = vertical_flag.clone();
        let title_hint2 = title_hint.clone();
        // [lc-101] start-file → file-loaded 的耗时（"拉取半天"到底花在哪一步，有数可查）
        let load_started2: Arc<Mutex<Option<std::time::Instant>>> = Arc::new(Mutex::new(None));
        // [title] 逐集标题回填状态机（整季 M3U 专用，见下方 start-file/file-loaded 分支）：
        //   playlist-pos → playlist/<pos>/title → set force-media-title
        // 两个 request_id 记在这里，回包在同一个读线程里消化，不占用 pending 表。
        let next_id2 = next_id.clone();
        // [nas-subtitle] 当前集标题槽：标题状态机写回 force-media-title 的同一个值。
        // 字幕自动挂载任务按重试节奏重读（path 事件常先于标题回填到达）。
        let title_slot: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));
        let title_slot2 = title_slot.clone();
        // [nas-subtitle] 挂载任务的 IPC 写端（往命名管道写一行 JSON，fire-and-forget）。
        let tx_subtitle = Arc::clone(&tx);
            std::thread::spawn(move || {
                let first_event = std::sync::atomic::AtomicBool::new(true);
            // [lc-2123] 短剧历史落盘节流：上一次写入的 time-pos（秒）
            let duanju_hist_tick = std::sync::atomic::AtomicU64::new(u64::MAX);
            // [lc-2132] eof-reached 的上一次值（边沿触发用）
            let eof_prev = std::sync::atomic::AtomicBool::new(false);
                let mut pos_req: Option<u64> = None;
                let mut title_req: Option<u64> = None;
                // [lc-2101] 竖屏调窗状态机：file-loaded → 读 video-params → 精确设几何。
                let mut vwh_req: Option<u64> = None;
                let mut vwh_stage = 0u8; // 0=空闲 1=等 video-params/w 2=等 video-params/h
                let mut vwh_w: i64 = 0;
                #[allow(unused_assignments)]
                let mut vwh_h: i64 = 0;
                // [lc-2233] 读线程改 **Peek 门控**：管道里有数据才发 `read_line`，
                // 任何时候都不在句柄上留挂起的读 → 同句柄的写不再被串行化阻塞
                // （详见 `IPC_PEEK_GATE` 注释与 tests/spikes/lc2233_sync_pipe_stall.rs）。
                let reader = GatedLines::new(read_file);
                for line in reader {
                    let Ok(line) = line else { break };
                    if line.trim().is_empty() {
                        continue;
                    }
                    let Ok(v) = serde_json::from_str::<Value>(&line) else {
                        continue;
                    };
                    if let Some(rid) = v.get("request_id").and_then(|r| r.as_u64()) {
                        // [lc-2101] 竖屏调窗：先取 w 再取 h，两者齐了按真实比例设窗口。
                        if vwh_req == Some(rid) {
                            vwh_req = None;
                            let val = v.get("data").and_then(|d| d.as_i64()).unwrap_or(0);
                            if val > 0 {
                                if vwh_stage == 1 {
                                    vwh_w = val;
                                    vwh_stage = 2;
                                    let rid2 = next_id2.fetch_add(1, Ordering::SeqCst);
                                    vwh_req = Some(rid2);
                                    let line = json!({
                                        "command": ["get_property", "video-params/h"],
                                        "request_id": rid2,
                                    })
                                    .to_string()
                                        + "
";
                                    write_from_reader(&tx, &line);
                                } else if vwh_stage == 2 {
                                    vwh_h = val;
                                    vwh_stage = 0;
                                    if let Some(line) = vertical_window_cmd(app2.clone(), vwh_w, vwh_h) {
                                        write_from_reader(&tx, &line);
                                    }
                                }
                            } else {
                                vwh_stage = 0;
                            }
                            continue;
                        }
                        // [title] 逐集标题回填：pos 回包 → 取该条 #EXTINF 标题；标题回包 → 写回。
                        if pos_req == Some(rid) {
                            pos_req = None;
                            if let Some(pos) = v.get("data").and_then(|d| d.as_i64()) {
                                if pos >= 0 {
                                    let rid2 = next_id2.fetch_add(1, Ordering::SeqCst);
                                    title_req = Some(rid2);
                                    let line = json!({
                                        "command": ["get_property", format!("playlist/{pos}/title")],
                                        "request_id": rid2,
                                    })
                                    .to_string()
                                        + "\n";
                                    write_from_reader(&tx, &line);
                                }
                            }
                            continue;
                        }
                        if title_req == Some(rid) {
                            title_req = None;
                            let title = v
                                .get("data")
                                .and_then(|d| d.as_str())
                                .map(str::trim)
                                .filter(|s| !s.is_empty())
                                // [lc-2106] 单条 loadfile 的 playlist title 回退成 URL 文件名
                                // （短剧是本地流 `…/9137b473cc869d0047cbea45.mp4` → 标题变成
                                // 一串 hash）。这类不是真标题：① 看似 hex/uuid 的长串
                                // ② 无扩展名的纯 hash ③ 纯数字。命中就不回填，保留调用方
                                // 已设好的 force-media-title。
                                .filter(|s| !looks_like_hash_name(s));
                            if let Some(t) = title {
                                // 容器自带的 Title tag 会顶掉 #EXTINF，只有 force-media-title 优先级更高。
                                let line = json!({
                                    "command": ["set", "force-media-title", t],
                                })
                                .to_string()
                                    + "\n";
                                write_from_reader(&tx, &line);
                                // [nas-subtitle] 同步标题槽：字幕自动挂载按此做剧集防错配匹配。
                                *title_slot2.lock().unwrap_or_else(|e| e.into_inner()) =
                                    Some(t.to_string());
                                // [lc-2108] 同步期望标题（file-loaded 兜底与后续换集都用它）
                                *title_hint2.lock().unwrap_or_else(|e| e.into_inner()) =
                                    Some(t.to_string());
                            }
                            continue;
                        }
                        if let Some(tx) =
                            pending2.lock().unwrap_or_else(|e| e.into_inner()).remove(&rid)
                        {
                            let _ = tx.send(v);
                        }
                        continue;
                    }
                    let Some(ev) = v.get("event").and_then(|e| e.as_str()) else {
                        continue;
                    };
                    // [lc-101] 不能只转发 property-change：mpv 的**加载失败/结束全在事件里**
                    // （end-file 带 reason=error + 错误文本；eof/quit/stop 也走它）。
                    // 之前这一行把它们一律 continue 丢掉 —— 这就是"错误直接不显示"的根因：
                    // 页面永远停在"正在拉起 mpv…"，用户只看到无限转圈。
                    if ev != "property-change" {
                        match ev {
                            "start-file" => {
                                *load_started2.lock().unwrap_or_else(|e| e.into_inner()) =
                                    Some(std::time::Instant::now());
                                let _ = app2.emit("mpv-load", json!({ "phase": "start" }));
                            }
                            "file-loaded" => {
                                let took = load_started2
                                    .lock()
                                    .unwrap_or_else(|e| e.into_inner())
                                    .take()
                                    .map(|t| t.elapsed().as_millis())
                                    .unwrap_or(0);
                                crate::libmpv::trace(&format!("mpv file-loaded（媒体就绪，加载耗时 {took}ms）"));
                                let _ = app2.emit("mpv-load", json!({ "phase": "loaded" }));
                                if integrated {
                                    crate::mpv_integrated::notify_file_loaded();
                                }
                                // [lc-2108] 窗口标题兜底重设：mpv 在 file-loaded 时会把
                                // `title` 属性重置回文件名（单条 loadfile 时即 URL 末段 hash）。
                                // loadfile 前设一次、这里再设一次，才能保证标题栏不闪成数字。
                                {
                                    let cur = title_hint2
                                        .lock()
                                        .unwrap_or_else(|e| e.into_inner())
                                        .clone();
                                    if let Some(t) = cur.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
                                        let line = json!({
                                            "command": ["set", "title", t],
                                        })
                                        .to_string()
                                            + "
";
                                        write_from_reader(&tx, &line);
                                    }
                                }
                                // [lc-2101] 竖屏：按真实视频比例精确设窗口（零黑边）
                                if vertical2.load(std::sync::atomic::Ordering::Acquire) {
                                    let rid2 = next_id2.fetch_add(1, Ordering::SeqCst);
                                    vwh_req = Some(rid2);
                                    vwh_stage = 1;
                                    let line = json!({
                                        "command": ["get_property", "video-params/w"],
                                        "request_id": rid2,
                                    })
                                    .to_string()
                                        + "
";
                                    write_from_reader(&tx, &line);
                                }
                                // [lc-1841] start 只作用于本次加载（续播 seek 在加载时已消费）：
                                // file-loaded 即清回 none，整季列表自动切下一集不会被误 seek。
                                {
                                    let line = json!({
                                        "command": ["set_property", "start", "none"],
                                    })
                                    .to_string()
                                        + "
";
                                    write_from_reader(&tx, &line);
                                }
                            }
                            "end-file" => {
                                let reason = v.get("reason").and_then(|r| r.as_str()).unwrap_or("");
                                let err = v.get("error").and_then(|e| e.as_str()).unwrap_or("");
                                // [fix] 切集/停止/播完时**先结算当前集**（跟踪器里还是这一集的终值），
                                // 再把计数清零；否则下一集的 time-pos 会顶掉上一集的最后位置。
                                // `redirect` 是同一内容被内部重开（位置连续），不能当结束结算。
                                if reason != "redirect" {
                                    crate::fnos_progress::settle_current(&app2);
                                    // [speed] 单集结束/停止：把该剧最后一次调速落盘。
                                    crate::playback_speed::flush(&app2);
                                }
                                // 用户主动切片/停止/重定向不算失败，别弹错；
                                // 另外 "Opening failed or was aborted" / "Failed writing received
                                // data…" 是 `loadfile replace` 打断上一次加载留下的产物（实测日志里
                                // 与真实 500 混在一起），也不能拿去吓用户。
                                let benign = matches!(reason, "eof" | "quit" | "stop" | "redirect")
                                    || err.contains("aborted")
                                    || err.contains("Failed writing received data");
                                let is_fail = !benign && (reason == "error" || !err.is_empty());
                                crate::libmpv::trace(&format!("mpv end-file reason={reason} error={err}"));
                                if is_fail {
                                    let msg = if err.is_empty() {
                                        format!("播放失败（{reason}）")
                                    } else {
                                        format!("播放失败：{err}")
                                    };
                                    // 一体模式下若尚未切给 mpv（仍在主窗过渡幕），立即撤幕让主窗展示失败提示
                                    if integrated {
                                        crate::mpv_integrated::abort_enter(&app2, None, "load-error");
                                    }
                                    // ① 抛给页面（内嵌形态能看到 HTML 提示）
                                    let _ = app2.emit("mpv-end", json!({ "reason": reason, "error": err }));
                                    // ② 同时用 mpv 自己的 OSD 显示 —— 全页/全屏时「挖洞 = 整窗」，
                                    //    WebView 被整块裁掉，页面 HTML 一律不可见，只有 mpv 画的才看得见。
                                    //    同时发送 `stop keep-playlist` 立即中止 mpv 在多集 M3U 中遇到
                                    //    单集错误后自动顺延跳播后续剧集的行为（保留列表供用户手动选集）。
                                    let mut g = tx.lock().unwrap_or_else(|e| e.into_inner());
                                    if let Some(f) = g.as_mut() {
                                        let stop_line = json!({
                                            "command": ["stop", "keep-playlist"]
                                        })
                                        .to_string()
                                            + "\n";
                                        let _ = f.write_all(stop_line.as_bytes());
                                        let line = json!({
                                            "command": ["show-text", msg, 8000]
                                        })
                                        .to_string()
                                            + "\n";
                                        let _ = f.write_all(line.as_bytes());
                                        let _ = f.flush();
                                    }
                                    drop(g); // [lc-2233] 尽快释放写锁，别拖住后续读循环
                                } else {
                                    let _ = app2.emit("mpv-load", json!({ "phase": "ended", "reason": reason }));
                                    // [lc-2124] 连播触发**不在这里**：`--keep-open=yes` 时播完
                                    // 只把 `eof-reached` 置 true，**不发 end-file**（文件没被关闭）。
                                    // 实测端到端 end-file 0 次触发。真实触发点在属性回调的
                                    // id=14（eof-reached）分支。
                                }
                            }
                            _ => {}
                        }
                        // [title] 每个文件开始加载 / 加载完成时，把**该条 #EXTINF 标题**写回
                        // `force-media-title`。原因（实测 mpv v0.41）：media-title 的优先级是
                        // `force-media-title` → 容器 Title tag → 播放列表条目标题；fnOS 出的 MP4
                        // 自带繁体 `Title` tag，会把整季 M3U 的 #EXTINF（`剧名 - S1E3: 集名`）
                        // 整个顶掉，窗口标题只剩剧名。逐集写 force-media-title 既能把季/集/集名
                        // 带回来，又不会像命令行那样把**所有集**盖成同一个标题。
                        if matches!(ev, "start-file" | "file-loaded")
                            && pos_req.is_none()
                            && title_req.is_none()
                        {
                            let rid = next_id2.fetch_add(1, Ordering::SeqCst);
                            pos_req = Some(rid);
                            let line = json!({
                                "command": ["get_property", "playlist-pos"],
                                "request_id": rid,
                            })
                            .to_string()
                                + "\n";
                            write_from_reader(&tx, &line);
                        }
                        continue;
                    }
                    let Some(id) = v.get("id").and_then(|i| i.as_u64()) else {
                        continue;
                    };
                    // [progress] 退出兜底：在 Rust 侧维护最后位置/当前集（见 fnos_progress）。
                    match id {
                        1 => {
                            if let Some(d) = v.get("data").and_then(|x| x.as_f64()) {
                                crate::fnos_progress::tick(&app2, d, 0.0);
                                // [lc-2123] 短剧独立观看记录：直接用真实的 time-pos，
                                // 不用前端估算。节流到 ≥5s 增量才落盘（time-pos 默认
                                // 每 ~250ms 一次，不节流会把磁盘写爆）。
                                #[cfg(not(feature = "store"))]
                                if let Some((drama, index)) = crate::duanju::current_playing() {
                                    let key = drama
                                        .get("id")
                                        .and_then(|x| x.as_str())
                                        .unwrap_or("")
                                        .to_string();
                                    if !key.is_empty() {
                                        // 用 f64 位模式存（AtomicU64），首次哨兵 u64::MAX = 视为「从未写」
                                        let last = f64::from_bits(duanju_hist_tick.load(Ordering::Relaxed));
                                        let first = duanju_hist_tick.load(Ordering::Relaxed) == u64::MAX;
                                        if first || (d - last).abs() >= 5.0 {
                                            duanju_hist_tick.store(d.to_bits(), Ordering::Relaxed);
                                            crate::duanju::record_history(
                                                &app2, &drama, index, d, 0.0,
                                            );
                                        }
                                    }
                                }
                                #[cfg(feature = "store")]
                                let _ = &duanju_hist_tick;
                            }
                        }
                        2 => {
                            if let Some(d) = v.get("data").and_then(|x| x.as_f64()) {
                                crate::fnos_progress::tick(&app2, 0.0, d);
                            }
                        }
                        13 => {
                            if let Some(s) = v.get("data").and_then(|x| x.as_str()) {
                                // [speed] 切集前先把该剧最后一次调速落盘（防抖线程可能还没到点）。
                                crate::playback_speed::flush(&app2);
                                // 切集：结算上一集 + 重置本集计时（见 fnos_progress）。
                                crate::fnos_progress::set_item_from_url(&app2, s);
                                // [speed] 应用**本剧的**速度：有记录用它，没有就回 1.0。
                                // key 是剧级键（`fnos_progress::current_speed_key`，起播时按
                                // play/info 的剧级标识算好），同剧切集**沿用**、换剧才换记录 ——
                                // 这是本版相对上一版（按单集 item guid）的关键行为差异。
                                // 必须在 set_item_from_url 之后取（切集后 tracker 的 item_guid
                                // 已更新，但 speed_key 本就同剧不变）。
                                // 首帧（observe_property 的初始值）也会走这里，所以「打开 App 直接
                                // 播某集」同样能恢复速度，不依赖用户先切一次集。
                                let key = crate::fnos_progress::current_speed_key();
                                let speed = crate::playback_speed::speed_for(&app2, &key)
                                    .unwrap_or(crate::playback_speed::DEFAULT_SPEED);
                                // 同步更新跟踪器：若 mpv 因「速度未变」不发事件，快照里也不会
                                // 残留上一集的旧速度（set_item_from_url 已把 speed 重置为 1.0）。
                                crate::fnos_progress::set_speed(speed);
                                // [lc-1845] 记下主动套用值：随后 mpv 回发的 speed 事件
                                // 是回声，不再进 record_speed（防「查漏→套 1.0→回声覆盖」
                                // 把用户设过的倍速永久写坏）。
                                crate::fnos_progress::set_applied_speed(speed);
                                let line = json!({
                                    "command": ["set_property", "speed", speed],
                                })
                                .to_string()
                                    + "\n";
                                write_from_reader(&tx, &line);
                            }

                            // [nas-subtitle] NAS 外挂字幕自动挂载：path 变化（起播 / 整季自动切集）
                            // → 后台「stream/list → 选最佳外挂 → 下载 → sub-add select」。
                            // 库内媒体对 mpv 是代理 URL，sub-auto 永远扫不到 NAS 同目录字幕，
                            // 这条应用侧链路是对齐主仓库 mountSubtitlesWithRetry 的唯一自动挂载。
                            // 弹幕走副字幕轨（secondary-sid），sub-add select 只动主字幕轨，互不冲突；
                            // 非代理 URL（在线源/直播）在 parse_proxy_url 里就地返回，不触发。
                            if let Some(url_now) = v.get("data").and_then(|x| x.as_str()) {
                                let tx_sub = Arc::clone(&tx_subtitle);
                                let writer: crate::nas_subtitle::IpcWriter = Arc::new(move |line: &str| {
                                    let mut g = tx_sub.lock().unwrap_or_else(|e| e.into_inner());
                                    if let Some(f) = g.as_mut() {
                                        let _ = f.write_all(line.as_bytes());
                                        let _ = f.flush();
                                    }
                                });
                                let slot = Arc::clone(&title_slot);
                                let title_get: crate::nas_subtitle::TitleGetter = Arc::new(move || {
                                    slot.lock()
                                        .unwrap_or_else(|e| e.into_inner())
                                        .clone()
                                        .unwrap_or_default()
                                });
                                // [lc-1803] 字幕记忆挂载（用户手选下载的，晚于 NAS 自动挂载后挂为主轨）
                                {
                                    let writer2 = Arc::clone(&writer) as crate::nas_subtitle::IpcWriter;
                                    let app3: tauri::AppHandle = app2.clone();
                                    crate::subtitle_memory::spawn_mount(
                                        app3,
                                        url_now.to_string(),
                                        writer2,
                                    );
                                }
                                crate::nas_subtitle::spawn_mount(
                                    url_now,
                                    title_get,
                                    writer,
                                    // [lc-1763] 当前会话票兜底：URL 里的 token 是拼 URL 那刻的，
                                    // 重登录/长会话后可能滞后于配置里的新票
                                    app2.state::<crate::AppState>().config.blocking_read().token.clone(),
                                );
                            }
                        }
                        4 => {
                            // [speed] mpv 的 speed 变化（用户 uosc/快捷键/手柄调速，或我们自己
                            // 切集时 set_property 的回抛）。按**剧级键**记入本地持久化 →
                            // 同剧各集共享这一个倍速。
                            if let Some(d) = crate::playback_speed::speed_from_value(
                                v.get("data").unwrap_or(&Value::Null),
                            ) {
                                crate::fnos_progress::set_speed(d);
                                // [lc-2366] 只记**用户**调速，两层过滤：
                                //  ① 每条 speed 观察流的第一条是 mpv 启动时的初始回抛（1.0），
                                //     绝不是用户选择 —— 旧逻辑把它写进按剧记录，把该剧上次设的
                                //     1.25 覆盖成 1.0，于是「切下个视频又变回原 1 倍速」。
                                //     `mark_speed_seen` 返回 false 就是这一条，直接跳过。
                                //  ② 值等于我们刚 set 出去的值 → 回声，同样不记。
                                let key = crate::fnos_progress::current_speed_key();
                                if !key.is_empty()
                                    && crate::fnos_progress::mark_speed_seen()
                                    && !crate::fnos_progress::is_applied_speed(d)
                                {
                                    crate::playback_speed::record_speed(&app2, &key, d);
                                    // 记录后把「已套用值」同步成新值：否则用户从 1.5 调回 1.0
                                    // 会被下一条事件误判成回声而漏记。
                                    crate::fnos_progress::set_applied_speed(d);
                                }
                            }
                        }
                        // [lc-2127] 播放到结尾（keep-open=yes 下唯一可用的信号）。
                        // **绝对不能在读线程里 block_on 起播流程**：auto_play_next 要发 IPC
                        // 命令等回包，而回包必须由本线程读取 —— 自己等自己 = 死锁
                        // （实测：第 2 集 launch 打出后 file-loaded 永不到来，用户看到
                        // 「播完停在最后一帧」）。这里只 emit 事件，由前端调命令起播
                        // （普通命令线程，不占用读线程）。
                        14 => {
                            let reached = v.get("data").and_then(|x| x.as_bool()).unwrap_or(false);
                            // [lc-2132] **边沿触发**：只在 false→true 那一次发连播请求。
                            // eof-reached 会在 loadfile 完成到新文件开始播放之间反复刷新仍为
                            // true，逐次触发会疯狂推进集数（实测刷屏几十次「已自动播放下一集」、
                            // 画面直接乱跳）。用 prev 记录上一次的值，只认跳变。
                            let was = eof_prev.swap(reached, Ordering::AcqRel);
                            #[cfg(not(feature = "store"))]
                            if reached && !was {
                                let cur = crate::duanju::current_playing();
                                let has_next = crate::duanju::has_next();
                                crate::libmpv::trace(&format!(
                                    "[duanju] eof-reached=true 当前会话={} 有下一集={has_next}",
                                    cur.as_ref()
                                        .map(|(d, i)| format!(
                                            "{}(第{}集)",
                                            d.get("title").and_then(|x| x.as_str()).unwrap_or("?"),
                                            i + 1
                                        ))
                                        .unwrap_or_else(|| "无（非短剧）".into())
                                ));
                                // [lc-2140] **播完自动切下一集**（用户明确要求）。
                                // 自绘的「下一集」按钮已删除 —— 用户改为直接用控制栏中间的
                                // 播放按钮（他实测该按钮在播完时能接着播）。
                                if crate::nas_duanju::has_next() {
                                    let _ = app2.emit("nas-duanju-eof", json!({}));
                                } else if has_next {
                                    let _ = app2.emit("duanju-eof", json!({}));
                                }
                            }
                            #[cfg(feature = "store")]
                            let _ = (reached, was);
                        }
                        _ => {}
                    }
                    // [lc-2301] 短剧清晰度切换请求：modernz 底栏的清晰度菜单点某档时，
                    // 会把目标档位写进 `user-data/anibox/quality-request`（0 = 原画）。
                    // 这里只做转发 —— 重播需要前端的 drama/chapters（它才持有完整上下文），
                    // 所以 emit 事件让前端调 duanju_play（quality 由 duanju_play 写入队列）。
                    // 读完立刻清空，避免下一次观察把同一个请求重复触发（属性回抛）。
                    // [lc-2314] **去重**：连续点击时清空操作与下一次写入会交错，
                    // 实测同一个 height 会被连发两次（日志 `emit 成功 height=0` ×2，
                    // 间隔 1ms）→ 前端执行两遍切换，画面闪一下又跳回。
                    // 这里记「上次处理的值+时刻」，1.5s 内同值只处理一次。
                    if id == QUALITY_REQUEST_ID {
                        if let Some(raw) = v.get("data").and_then(|x| x.as_str()) {
                            let s = raw.trim().trim_matches('"');
                            if let Ok(q) = s.parse::<i64>() {
                                use std::sync::atomic::{AtomicI64, Ordering};
                                static LAST_Q: AtomicI64 = AtomicI64::new(i64::MIN);
                                static LAST_T: std::sync::OnceLock<std::sync::Mutex<std::time::Instant>> =
                                    std::sync::OnceLock::new();
                                let now = std::time::Instant::now();
                                let tslot = LAST_T.get_or_init(|| {
                                    std::sync::Mutex::new(now - std::time::Duration::from_secs(10))
                                });
                                let dup = {
                                    let mut t = tslot.lock().unwrap_or_else(|e| e.into_inner());
                                    let same = LAST_Q.load(Ordering::Relaxed) == q
                                        && now.duration_since(*t) < std::time::Duration::from_millis(1500);
                                    if !same {
                                        LAST_Q.store(q, Ordering::Relaxed);
                                        *t = now;
                                    }
                                    same
                                };
                                if dup {
                                    crate::libmpv::trace(&format!(
                                        "[quality] 忽略重复请求 height={q}（1.5s 内同值）"
                                    ));
                                } else {
                                    // [lc-2307] 只 emit，由前端调 apply_quality_switch 执行。
                                    // 为什么不在本读线程直接做：建转码会话要发多条 IPC 等回包，
                                    // 读线程自己等自己 = 死锁（lc-2127 的教训）。
                                    // 为什么不在读线程 spawn：player::launch 的 future 不是 Send
                                    // （内部持有非 Send 句柄），编译期就过不去。
                                    match app2.emit("anibox-quality-switch", json!({ "height": q })) {
                                        Ok(_) => crate::libmpv::trace(&format!(
                                            "[quality] emit 成功 height={q}，等前端调命令"
                                        )),
                                        Err(e) => crate::libmpv::trace(&format!(
                                            "[quality] emit 失败（前端可能收不到）：{e}"
                                        )),
                                    }
                                }
                            }
                            let line = json!({
                                "command": ["set_property", "user-data/anibox/quality-request", ""],
                            })
                            .to_string()
                                + "\n";
                            write_from_reader(&tx, &line);
                        }
                    }
                    // 播放器底栏「切换版本」请求：写入目标 media_guid，1.5s 内同值去重，转发前端调 apply_version_switch
                    if id == VERSION_REQUEST_ID {
                        if let Some(raw) = v.get("data").and_then(|x| x.as_str()) {
                            let mg = raw.trim().trim_matches('"').to_string();
                            if !mg.is_empty() {
                                static LAST_VER: std::sync::OnceLock<
                                    std::sync::Mutex<(String, std::time::Instant)>,
                                > = std::sync::OnceLock::new();
                                let now = std::time::Instant::now();
                                let slot = LAST_VER.get_or_init(|| {
                                    std::sync::Mutex::new((
                                        String::new(),
                                        now - std::time::Duration::from_secs(10),
                                    ))
                                });
                                let dup = {
                                    let mut guard = slot.lock().unwrap_or_else(|e| e.into_inner());
                                    let same = guard.0 == mg
                                        && now.duration_since(guard.1)
                                            < std::time::Duration::from_millis(1500);
                                    if !same {
                                        guard.0 = mg.clone();
                                        guard.1 = now;
                                    }
                                    same
                                };
                                if dup {
                                    crate::libmpv::trace(&format!(
                                        "[version] 忽略重复请求 media_guid={mg}（1.5s 内同值）"
                                    ));
                                } else {
                                    match app2.emit(
                                        "anibox-version-switch",
                                        json!({ "media_guid": mg }),
                                    ) {
                                        Ok(_) => crate::libmpv::trace(&format!(
                                            "[version] emit 成功 media_guid={mg}，等前端调命令"
                                        )),
                                        Err(e) => crate::libmpv::trace(&format!(
                                            "[version] emit 失败：{e}"
                                        )),
                                    }
                                }
                                let line = json!({
                                    "command": ["set_property", "user-data/anibox/version-request", ""],
                                })
                                .to_string()
                                    + "\n";
                                write_from_reader(&tx, &line);
                            }
                        }
                    }
                    // 软件内一体模式：右上角 ✕ / q 写入退播请求 → 异步原位切回主窗（绝不在读线程阻塞）
                    if id == INTEGRATED_EXIT_ID {
                        if let Some(raw) = v.get("data").and_then(|x| x.as_str()) {
                            let s = raw.trim().trim_matches('"');
                            if !s.is_empty() {
                                let line = json!({
                                    "command": ["set_property", "user-data/anibox/integrated-exit", ""],
                                })
                                .to_string()
                                    + "\n";
                                write_from_reader(&tx, &line);
                                if integrated {
                                    let app3 = app2.clone();
                                    let reason = s.to_string();
                                    tauri::async_runtime::spawn(async move {
                                        crate::mpv_integrated::exit_to_main(app3, &reason).await;
                                    });
                                }
                            }
                        }
                        continue;
                    }
                    // 播放器内「弹幕配置」菜单切换「自建源多元聚合」→ 持久化到 config.json 并广播给设置页
                    if id == DANMU_MULTI_AGGREGATE_ID {
                        if let Some(raw) = v.get("data").and_then(|x| x.as_str()) {
                            let s = raw.trim().trim_matches('"');
                            if s == "0" || s == "1" {
                                let enabled = s == "1";
                                let line = json!({
                                    "command": ["set_property", "user-data/anibox/danmu-multi-aggregate", ""],
                                })
                                .to_string()
                                    + "\n";
                                write_from_reader(&tx, &line);
                                let app3 = app2.clone();
                                tauri::async_runtime::spawn(async move {
                                    let st = app3.state::<crate::AppState>();
                                    let mut cfg = st.config.read().await.clone();
                                    if cfg.danmu_multi_aggregate != enabled {
                                        cfg.danmu_multi_aggregate = enabled;
                                        if let Err(e) = crate::config::save(&app3, &cfg).await {
                                            crate::libmpv::trace(&format!("[danmu] 播放器切换多元聚合落盘失败: {e}"));
                                        } else {
                                            *st.config.write().await = cfg.clone();
                                            let _ = crate::danmaku_shim::write_danmu_config(&cfg);
                                            let _ = app3.emit(
                                                "danmu-settings-changed",
                                                json!({ "danmuMultiAggregate": enabled }),
                                            );
                                            crate::libmpv::trace(&format!("[danmu] 播放器切换多元聚合 -> {enabled}"));
                                        }
                                    }
                                });
                            }
                        }
                        continue;
                    }
                    if id == DANMU_MULTI_PLATFORMS_ID {
                        if let Some(raw) = v.get("data").and_then(|x| x.as_str()) {
                            let s = raw.trim().trim_matches('"');
                            if !s.is_empty() {
                                let list: Vec<String> = if s == "__ALL__" {
                                    Vec::new()
                                } else {
                                    s.split(',')
                                        .map(|x| x.trim().to_ascii_lowercase())
                                        .filter(|x| !x.is_empty())
                                        .collect()
                                };
                                let line = json!({
                                    "command": ["set_property", "user-data/anibox/danmu-multi-platforms", ""],
                                })
                                .to_string()
                                    + "\n";
                                write_from_reader(&tx, &line);
                                let app3 = app2.clone();
                                tauri::async_runtime::spawn(async move {
                                    let st = app3.state::<crate::AppState>();
                                    let mut cfg = st.config.read().await.clone();
                                    cfg.danmu_multi_platforms = list.clone();
                                    if let Err(e) = crate::config::save(&app3, &cfg).await {
                                        crate::libmpv::trace(&format!("[danmu] 播放器更新聚合平台落盘失败: {e}"));
                                    } else {
                                        *st.config.write().await = cfg.clone();
                                        let _ = crate::danmaku_shim::write_danmu_config(&cfg);
                                        let _ = app3.emit(
                                            "danmu-settings-changed",
                                            json!({ "danmuMultiPlatforms": list }),
                                        );
                                        crate::libmpv::trace(&format!("[danmu] 播放器更新聚合平台 -> {:?}", cfg.danmu_multi_platforms));
                                    }
                                });
                            }
                        }
                        continue;
                    }
                    if id == DANMU_MULTI_MAX_COUNT_ID {
                        if let Some(raw) = v.get("data").and_then(|x| x.as_str()) {
                            let s = raw.trim().trim_matches('"');
                            if let Ok(n) = s.parse::<usize>() {
                                let capped = n.min(500_000);
                                let line = json!({
                                    "command": ["set_property", "user-data/anibox/danmu-multi-max-count", ""],
                                })
                                .to_string()
                                    + "\n";
                                write_from_reader(&tx, &line);
                                let app3 = app2.clone();
                                tauri::async_runtime::spawn(async move {
                                    let st = app3.state::<crate::AppState>();
                                    let mut cfg = st.config.read().await.clone();
                                    cfg.danmu_multi_max_count = capped;
                                    if let Err(e) = crate::config::save(&app3, &cfg).await {
                                        crate::libmpv::trace(&format!("[danmu] 播放器更新聚合上限落盘失败: {e}"));
                                    } else {
                                        *st.config.write().await = cfg.clone();
                                        let _ = crate::danmaku_shim::write_danmu_config(&cfg);
                                        let _ = app3.emit(
                                            "danmu-settings-changed",
                                            json!({ "danmuMultiMaxCount": capped }),
                                        );
                                        crate::libmpv::trace(&format!("[danmu] 播放器更新聚合上限 -> {capped}"));
                                    }
                                });
                            }
                        }
                        continue;
                    }
                    if id == 6 {
                        // [lc-093] fullscreen 现在承载两件事：① App 形态（内嵌/全页）的镜像；
                        // ② uosc 底栏双形态的判据（uosc 用 mp.get_property_bool('fullscreen')
                        //    决定显示「极简组」还是「完整组」，见 portable_config/script-opts/uosc.conf）。
                        // 嵌入窗（--wid）下 mpv 的 update_fullscreen_state 会 early-return，
                        // 所以改这个属性只是状态标记，不会动窗口几何（已实测：几何不变）。
                        let on = v.get("data").and_then(|d| d.as_bool()).unwrap_or(false);
                        if integrated {
                            crate::mpv_integrated::set_fullscreen(on);
                        }
                        let mirrored = {
                            let mut g = fs_expect2.lock().unwrap_or_else(|e| e.into_inner());
                            let hit = *g == Some(on);
                            *g = None; // 命中与否都清掉，避免过期期望吞掉后续的真实用户操作
                            hit
                        };
                        if !mirrored {
                            // 用户从 mpv 侧（按键 / uosc 全屏按钮）改的 → 抛给前端切「内嵌 ↔ 全页 + 窗口全屏」
                            let _ = app2.emit("mpv-fullscreen", json!({ "on": on }));
                        }
                        continue;
                    }
                    if !OBSERVED.iter().any(|(i, _)| *i == id) {
                        continue;
                    }
                    if first_event.swap(false, Ordering::SeqCst) {
                        crate::libmpv::trace(&format!("IPC 事件流已通（首个属性变化 id={id}）"));
                    }
                    let _ = app2.emit(
                        "mpv-event",
                        json!({ "event": "property-change", "id": id, "data": v.get("data").cloned().unwrap_or(Value::Null) }),
                    );
                }
                // [lc-104] mpv 退出（关窗 / 崩溃 / 被杀）→ **必须**隐藏宿主窗并撤洞。
                // 否则页面里会留下一个"坑"：洞还在挖，但宿主窗后面没人画（子窗消失后不会自动擦底），
                // 于是透出主窗的亚克力浅色底 —— 就是用户报的「把 mpv 窗口关闭后那里直接是个坑」。
                // [lc-106] 独立窗口模式：mpv 自己的窗没了就是没了，无需处理页面上的"坑"。
                //
                // [progress] 读线程结束 = mpv 已退出（关窗/崩溃/被杀）。此时 mpv 不可能再发
                // `end-file`，若不在这里补一个「结束」事件，前端最后一小段进度就永远不会 flush。
                // 统一走 `mpv-load {phase:"ended"}`（前端在 ended 里结算进度；重复结算幂等）。
                // [progress] 同时由 Rust 直接落盘一次（App 正在退出时前端 invoke 可能来不及）。
                // 立即清空所有未完成的请求回包通道，避免等待者空等 5s 超时
                pending2.lock().unwrap_or_else(|e| e.into_inner()).clear();
                crate::fnos_progress::flush_on_exit(app2.clone());
                // [speed] mpv 退出：把最后一次调速立即落盘（防抖线程可能被进程一起带走）。
                crate::playback_speed::flush(&app2);
                // 一体模式兜底：mpv 被 Alt+F4 / 外部结束时，把隐藏中的主窗按最后坐标恢复出来。
                if integrated {
                    crate::mpv_integrated::on_mpv_died(&app2);
                }
                let _ = app2.emit(
                    "mpv-load",
                    json!({ "phase": "ended", "reason": "ipc-closed" }),
                );
                crate::libmpv::trace("IPC 读线程结束（mpv 退出或管道断开）");
            });
        }

        // ── 4) 观察属性（id 与前端 switch 对齐）
        // [lc-2125] 逐条 trace：连播排障需要确认 id=14(eof-reached) 真的注册上了。
        for (id, prop) in OBSERVED {
            let r = session
                .command(json!(["observe_property", id, prop]))
                .await;
            if r.is_err() || prop == "eof-reached" {
                crate::libmpv::trace(&format!(
                    "observe_property id={id} prop={prop} -> {}",
                    if r.is_ok() { "ok" } else { "FAIL" }
                ));
            }
        }

        Ok(session)
    }

    /// [lc-1558] 发一条命令但**不等回包**（fire-and-forget）。
    ///
    /// 实测：mpv 启动/加载期事件循环被脚本、滤镜、D3D 初始化占住，等回包的命令
    /// 会卡数秒（单条 set 实测 2.7~3.5s，连 loadfile 也一样）。播放链路里那些
    /// "发了就完事"的命令（loadfile 本体、清理 referrer/header、set pause、
    /// set force-media-title）用这个发送 —— 成败由事件侧兜底（end-file error → mpv-end）。
    pub async fn command_no_reply(&self, cmd: Value) {
        let rid = self.next_id.fetch_add(1, Ordering::SeqCst);
        let line = json!({ "command": cmd, "request_id": rid }).to_string() + "
";
        let tx = Arc::clone(&self.tx);
        // [lc-1558] 写管道放**阻塞线程**（spawn_blocking）：mpv 启动/加载期事件循环被占、
        // 可能暂时不读管道 ⇒ 同步写在 async 上下文里会把 executor 线程一起拖住。
        // 交给 blocking 池后：最多占一个池线程，executor 与其它命令完全不受影响；
        // mpv 一腾出手就会读走数据，write 自然完成。
        let _ = tokio::task::spawn_blocking(move || {
            let mut guard = tx.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(f) = guard.as_mut() {
                let _ = f.write_all(line.as_bytes());
                let _ = f.flush();
            }
        })
        .await;
    }

    /// 发一条命令（JSON 数组）并等回包（5s 异步超时，不阻塞 Tokio executor 工作线程）
    pub async fn command(&self, cmd: Value) -> Result<Value, String> {
        let rid = self.next_id.fetch_add(1, Ordering::SeqCst);
        let (tx, rx) = oneshot::channel();
        self.pending
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(rid, tx);
        // [lc-2233] 写管道挪到 blocking 线程（与 command_no_reply 同口径）：
        // 同步句柄的写虽已由门控读消除长期阻塞，但任何一次写短暂等待都不该
        // 占住 async executor 线程。
        let line = json!({ "command": cmd, "request_id": rid }).to_string() + "\n";
        let wtx = Arc::clone(&self.tx);
        let wrote: Result<(), String> = tokio::task::spawn_blocking(move || {
            let mut guard = wtx.lock().unwrap_or_else(|e| e.into_inner());
            let Some(f) = guard.as_mut() else {
                return Err("mpv 进程已退出".to_string());
            };
            f.write_all(line.as_bytes())
                .and_then(|_| f.flush())
                .map_err(|e| format!("写 IPC 失败: {e}"))
        })
        .await
        .unwrap_or_else(|e| Err(format!("写 IPC 任务失败: {e}")));
        if let Err(e) = wrote {
            self.pending
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .remove(&rid);
            return Err(e);
        }
        match tokio::time::timeout(std::time::Duration::from_secs(5), rx).await {
            Ok(Ok(v)) => {
                let err = v.get("error").and_then(|e| e.as_str()).unwrap_or("success");
                if err == "success" {
                    Ok(v)
                } else {
                    Err(err.to_string())
                }
            }
            Ok(Err(_)) => {
                self.pending
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .remove(&rid);
                Err("mpv IPC 通道已关闭".into())
            }
            Err(_) => {
                self.pending
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .remove(&rid);
                Err("mpv 响应超时".into())
            }
        }
    }

    /// 进程是否已退出
    pub async fn is_dead(&self) -> bool {
        let pid = *self.pid.lock().unwrap_or_else(|e| e.into_inner());
        match pid {
            // [lc-1900] 不再 spawn tasklist：关机阶段 CreateProcess 会以 0xc0000142 失败并
            // 弹出「tasklist.exe - Application Error」模态框，反而把系统关机拖住。
            // 直接走 OpenProcess + GetExitCodeProcess（零外部进程）。
            Some(pid) => !crate::winproc::pid_alive(pid),
            None => true,
        }
    }

    /// 停止播放（回 idle），实例保留
    pub async fn stop(&self) -> Result<(), String> {
        self.command(json!(["stop"])).await.map(|_| ())
    }

    /// [lc-093] 把 App 形态（内嵌=false / 全页全屏=true）镜像到 mpv 的 `fullscreen` 属性。
    /// 该属性是 uosc 底栏「极简 / 完整」双形态的判据；嵌入窗下它只是状态标记，不动窗口几何。
    /// 写入前先记下期望值，观测线程据此识别「这是自己写的」而不回声给前端。
    pub async fn set_ui_fullscreen(&self, on: bool) -> Result<(), String> {
        *self.fs_expect.lock().unwrap_or_else(|e| e.into_inner()) = Some(on);
        let r = self
            .command(json!(["set", "fullscreen", if on { "yes" } else { "no" }]))
            .await;
        if r.is_err() {
            *self.fs_expect.lock().unwrap_or_else(|e| e.into_inner()) = None; // 写失败 → 清掉期望，别吞后续真实事件
        }
        r.map(|_| ())
    }

    /// 退出 mpv 并销毁内嵌子窗
    pub async fn shutdown(&self) {
        let pid_now = *self.pid.lock().unwrap_or_else(|e| e.into_inner());
        // [lc-1900] 会话正在结束（Windows 关机/注销）：连 IPC quit 都不发（最坏会卡 5s 等回包），
        // 直接 TerminateProcess 收掉，避免系统判「本程序阻止关机」。
        if crate::winproc::session_ending() {
            if let Some(pid) = pid_now {
                crate::winproc::terminate(pid);
                crate::winproc::untrack(pid);
            }
            *self.tx.lock().unwrap_or_else(|e| e.into_inner()) = None;
            return;
        }
        let _ = self.command(json!(["quit"])).await;
        if let Some(pid) = pid_now {
            #[cfg(target_os = "windows")]
            {
                // [lc-1841] Windows 也要给优雅退出机会（对齐下方 mac/linux 注释早已写明的坑）：
                // 200ms 后直接 taskkill /F 硬杀会跳过 auto-save-state.lua 的 on_unload
                // 保存钩子 → watch-later 丢失 → 下次从头播（用户实测「记录 70% 却从头开始」
                // 的根因之一；播放中的周期保存也只在暂停时才真正落盘）。
                // 顺序：IPC quit 已发 → 轮询等自退（≤1.2s）→ TerminateProcess 兜底
                // （[lc-1900] 不再 taskkill：退出路径禁止 spawn 外部进程，见 winproc 模块头）。
                for _ in 0..8 {
                    if self.is_dead().await {
                        break;
                    }
                    tokio::time::sleep(std::time::Duration::from_millis(150)).await;
                }
                if !self.is_dead().await {
                    // mpv 有独立的窗口消息循环，TerminateProcess 等价于原来的 taskkill /F。
                    crate::winproc::terminate(pid);
                }
            }
            // [macos/linux] 不要直接 `kill -9`：那会跳过 mpv 的正常退出流程（写 watch_later /
            // 关窗 / 落盘），下次起播可能丢续播点。顺序改为：
            //   ① 等 IPC `quit` 让 mpv 自己退（最多 ~1.2s）
            //   ② 仍在 → SIGTERM（再等最多 ~1s）
            //   ③ 还在 → 才 SIGKILL 兜底
            // 参考项目 node-mpv 也是「发 quit 命令 + 等进程退出」这一路。
            #[cfg(not(target_os = "windows"))]
            {
                for _ in 0..8 {
                    if self.is_dead().await {
                        break;
                    }
                    tokio::time::sleep(std::time::Duration::from_millis(150)).await;
                }
                if !self.is_dead().await {
                    let _ = tokio::process::Command::new("kill")
                        .args(["-TERM", &pid.to_string()])
                        .output()
                        .await;
                    for _ in 0..10 {
                        if self.is_dead().await {
                            break;
                        }
                        tokio::time::sleep(std::time::Duration::from_millis(100)).await;
                    }
                }
                if !self.is_dead().await {
                    let _ = tokio::process::Command::new("kill")
                        .args(["-9", &pid.to_string()])
                        .output()
                        .await;
                }
            }
            // 已收掉：从「退出时必须收掉」的名单里移除。
            crate::winproc::untrack(pid);
        }
        *self.tx.lock().unwrap_or_else(|e| e.into_inner()) = None;
    }
}

