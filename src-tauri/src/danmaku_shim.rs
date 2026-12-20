//! [lc-1560] 弹幕 shim 守护：给 MPV 的 uosc_danmaku Lua 脚本提供 127.0.0.1:22347 的 HTTP 端点。
//!
//! 背景（迁移遗留）：主仓库用 Electron 主进程内的 `playbackShim.ts` 提供这组端点
//! （Lua 侧硬编码 `127.0.0.1:22347`，见 uosc_danmaku 的 main.lua / menu.lua / apis/extra.lua）。
//! Tauri2 迁移时这部分没带过来 ⇒ B站弹幕下载失败 ⇒ 弹幕只剩弹弹play 兜底
//! （mpv 日志实证：「自动补源：B站弹幕下载失败（确认本地代理 127.0.0.1:22347 已随应用启动）」）。
//!
//! 做法：**不重写 B站 逻辑**，直接复用 mpv 便携配置里现成的 `bili_danmaku.js`
//! （纯 Node 内置模块，实测可独立 require）。Rust 侧只负责：
//!   ① 找到脚本目录（由 `mpv_path` 推导：<mpv 目录>/portable_config/scripts/uosc_danmaku）
//!   ② 用系统 node 拉起 `assets/danmaku-shim.js`（HTTP 路由 → 调 JS → 回 JSON）
//!   ③ 探活端口；退出时收掉子进程
//!
//! 端口分工：22347 = 弹幕 shim（本模块）；webrs 的嗅探 beacon 从 22348 起找
//! （[22348,22349,22350]，见 webrs.rs::ensure_beacon）—— 所以 Rust 引擎下 Node 内部端口
//! 固定用 22351，**必须避开 beacon 候选范围**，否则 beacon 先占 22348 时 Node 起不来。

use std::path::{Path, PathBuf};
use std::process::Stdio;

pub const SHIM_PORT: u16 = 22347;
/// Rust 引擎开启时 Node shim 退到内部端口（B站/字幕反代目标）。
/// 22351 刻意避开 webrs beacon 的候选范围 [22348,22349,22350]。
pub const NODE_INTERNAL_PORT: u16 = 22351;

/// shim 脚本本体（随 bin 打包，见 tauri.conf.json 的 resources）
const SHIM_JS: &str = include_str!("../assets/danmaku-shim.cjs");

/// [authx-inject] 解析飞牛签名材料：运行时环境变量优先，回退构建期注入值（`option_env!`）。
/// 空串视为未设置。返回 `None` 表示不注入（shim 侧不加 Authx 头）。
fn resolve_authx_material(name: &str, compiled: Option<&'static str>) -> Option<String> {
    if let Ok(v) = std::env::var(name) {
        let v = v.trim();
        if !v.is_empty() {
            return Some(v.to_string());
        }
    }
    compiled
        .map(str::trim)
        .filter(|v| !v.is_empty())
        .map(str::to_string)
}

fn port_ready(port: u16) -> bool {
    std::net::TcpStream::connect(("127.0.0.1", port)).is_ok()
}

/// [lc-1561] Node 侧要落盘的源码：shim 本体 + 移植的两个模块 + 支撑桩。
///
/// 全部 `include_str!` 编进二进制（打包不需要额外的 resources 条目），首次运行写出；
/// 之后按**内容**判断是否需要刷新（比长度可靠：改注释长度不变也要重写）。
const NODE_FILES: &[(&str, &str)] = &[
    ("anibox-danmaku-shim.cjs", SHIM_JS),
    // 主仓库 danmuApi.ts / biliRunner.ts 的 tsc 转译产物（业务逻辑一字未改）
    (
        "anibox-danmu-api.cjs",
        include_str!("../assets/danmu-api.cjs"),
    ),
    (
        "anibox-bili-runner.cjs",
        include_str!("../assets/bili-runner.cjs"),
    ),
    // [lc-2347] 腾讯视频弹幕源（第四源）：360kan 取 vid → dm.video.qq.com 拉取。
    // bili-runner 以 `require("./tencent-danmaku.cjs")` 加载，必须与它落盘在同目录。
    (
        "anibox-tencent-danmaku.cjs",
        include_str!("../assets/tencent-danmaku.cjs"),
    ),
    // [lc-2350] 爱奇艺弹幕源（第五源）：search.video.iqiyi.com 搜索取 tvId（单集粒度）
    // → cmts.iqiyi.com 拉 zlib 压缩 XML。**全程无签名无登录**。
    (
        "anibox-iqiyi-danmaku.cjs",
        include_str!("../assets/iqiyi-danmaku.cjs"),
    ),
    // [lc-2351] 优酷弹幕源（第六源）：cna + _m_h5_tk + MD5 签名 → mopen.youku.danmu.list。
    // **本源只能按 vid 拉**（优酷搜索需额外签名，未实现），只在调用方给 vid 时参与。
    (
        "anibox-youku-danmaku.cjs",
        include_str!("../assets/youku-danmaku.cjs"),
    ),
    // 上述两者的环境桩（electron/logger/fn_config/proxyAgent + 脚本目录通道）
    (
        "anibox-danmu-deps.cjs",
        include_str!("../assets/danmu-api-deps.cjs"),
    ),
];

/// 由 mpv 路径推导 uosc_danmaku 脚本目录：<mpv 目录>/portable_config/scripts/uosc_danmaku
pub fn script_dir_from_mpv(mpv_path: &str) -> Option<PathBuf> {
    let exe = Path::new(mpv_path);
    if let Some(dir) = exe.parent() {
        let cand = dir.join("portable_config").join("scripts").join("uosc_danmaku");
        if cand.join("bili_danmaku.js").is_file() {
            return Some(cand);
        }
        // 兜底：便携配置也可能叫 scripts（少数布局）；再试一层根目录下的 scripts
        let cand2 = dir.join("scripts").join("uosc_danmaku");
        if cand2.join("bili_danmaku.js").is_file() {
            return Some(cand2);
        }
    }
    // 非 Windows：系统 mpv 的配置目录。`config::ensure_portable_config` 启动时已把
    // 随包的 portable_config 复制到 `~/.config/mpv`，脚本目录就在这里。
    #[cfg(not(target_os = "windows"))]
    {
        if let Some(home) = std::env::var_os("HOME") {
            let cand = PathBuf::from(home)
                .join(".config")
                .join("mpv")
                .join("scripts")
                .join("uosc_danmaku");
            if cand.join("bili_danmaku.js").is_file() {
                return Some(cand);
            }
        }
    }
    None
}

/// [lc-1561] 移植产物之间的相互 require 用的是**中性文件名**（anibox-danmu-api.cjs 等），
/// 所以落盘时统一改名 —— 保留 assets 里带语义的原文件名便于对照上游。
/// 顺序：shim 引 `bili-runner` → `danmu-api` → `deps`，全部先落盘再启动。
fn rewrite_requires(src: &str) -> String {
    src.replace("./danmu-api.cjs", "./anibox-danmu-api.cjs")
        .replace("./bili-runner.cjs", "./anibox-bili-runner.cjs")
        .replace("./danmu-api-deps.cjs", "./anibox-danmu-deps.cjs")
        // [lc-2347] 腾讯源：落盘名为 anibox-tencent-danmaku.cjs，runner 里的 require 也要跟着改
        .replace("./tencent-danmaku.cjs", "./anibox-tencent-danmaku.cjs")
        // [lc-2350/2351] 爱奇艺、优酷源同理
        .replace("./iqiyi-danmaku.cjs", "./anibox-iqiyi-danmaku.cjs")
        .replace("./youku-danmaku.cjs", "./anibox-youku-danmaku.cjs")
}

/// 落盘全部 Node 源码（内容变化的文件才重写），返回 shim 主文件路径。
fn materialize_node_files() -> Result<PathBuf, String> {
    let dir = std::env::temp_dir();
    let mut shim_path = dir.join("anibox-danmaku-shim.cjs");
    for (name, src) in NODE_FILES {
        let path = dir.join(name);
        let body = rewrite_requires(src);
        let need_write = match std::fs::read(&path) {
            Ok(existing) => existing != body.as_bytes(),
            Err(_) => true,
        };
        if need_write {
            std::fs::write(&path, body).map_err(|e| format!("写出 {name} 失败: {e}"))?;
        }
        if *name == "anibox-danmaku-shim.cjs" {
            shim_path = path;
        }
    }
    Ok(shim_path)
}

/// [macos] 解析 node 可执行文件。
///
/// 从 Finder / Launchpad 启动的 macOS 应用继承的是 launchd 的最小 PATH
/// （`/usr/bin:/bin:/usr/sbin:/sbin`），Homebrew 的 `/opt/homebrew/bin` 不在其中，
/// 直接 `Command::new("node")` 会 ENOENT → 弹幕 shim 起不来（B站弹幕降级为弹弹play）。
/// 因此先按 Homebrew / 常见安装位固定查找，再退回 PATH。
fn node_bin() -> PathBuf {
    if let Ok(p) = std::env::var("ANIBOX_NODE_PATH") {
        let p = PathBuf::from(p);
        if p.is_file() {
            return p;
        }
    }
    #[cfg(not(target_os = "windows"))]
    {
        for c in ["/opt/homebrew/bin/node", "/usr/local/bin/node", "/usr/bin/node"] {
            let p = PathBuf::from(c);
            if p.is_file() {
                return p;
            }
        }
    }
    PathBuf::from("node")
}

/// 就绪则直接返回；否则拉起 node 跑 shim 并等待端口监听（最长 10s）。
///
/// `mpv_path`：本机 mpv.exe 路径（用于推导脚本目录）。
/// `holder`：会话级子进程槽（进程常驻，退出时由调用方收）。
/// `engine`：`"node"`（默认，Node 监听 22347）| `"rust"`（Rust 监听 22347，Node 退到 22348）。
pub async fn ensure(
    mpv_path: &str,
    holder: &tokio::sync::Mutex<Option<std::process::Child>>,
    engine: &str,
) -> Result<(), String> {
    let rust_mode = engine.eq_ignore_ascii_case("rust");
    let node_port = if rust_mode { NODE_INTERNAL_PORT } else { SHIM_PORT };

    // Rust 引擎：先确保 Rust HTTP 服务已接管 22347（幂等）
    if rust_mode {
        crate::danmaku::start_engine(NODE_INTERNAL_PORT)?;
    }

    // Node 侧已在跑 → 复用
    if port_ready(node_port) {
        return Ok(());
    }
    // 已持有子进程但端口没通 → 先收掉再重拉（避免僵尸占位）
    {
        let mut g = holder.lock().await;
        if let Some(mut c) = g.take() {
            let _ = c.kill();
        }
    }

    let dir = script_dir_from_mpv(mpv_path)
        .ok_or_else(|| format!("未找到 uosc_danmaku 脚本目录（由 mpv 路径推导）：{mpv_path}"))?;
    let js = materialize_node_files()?;

    crate::libmpv::trace(&format!(
        "[danmaku-shim] 拉起 node {} {}（脚本目录 {}，引擎 {}）",
        js.display(),
        node_port,
        dir.display(),
        if rust_mode { "rust" } else { "node" }
    ));

    // [lc-1560] shim 的输出**落日志文件**而不是 null：它的诊断只在 stderr/stdout 里
    // （B站 搜索/分P/cid 解析、Cookie 体检、异常栈）。原实现丢进 Stdio::null 导致
    // 弹幕出问题时"应用日志里一个字都没有"，只能靠进程列表猜 —— 迁移期这个盲区
    // 正是本模块被漏掉整轮的原因。文件与 mpv 日志同级（%TEMP%），追加写。
    let shim_log = std::env::temp_dir().join("anibox-danmaku-shim.log");
    let out = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(&shim_log)
        .ok();
    let err = out.as_ref().and_then(|f| f.try_clone().ok());
    let child = {
        let mut cmd = std::process::Command::new(node_bin());
        // [perf-mem] 限制 Node V8 堆上限，防止长驻弹幕 shim 无限涨内存；
        // 384MB 可安全容纳热门电影多平台聚合（实测《沙丘》14.5w 条时 96MB 直接 OOM 崩溃）。
        cmd.arg("--max-old-space-size=384")
            .arg(&js)
            .arg(&dir)
            .arg(node_port.to_string())
            // stdin 用 piped：JS 侧监听 stdin end → 父进程（我们）退出时自动跟退，不留孤儿
            .stdin(Stdio::piped())
            .stdout(out.map(Stdio::from).unwrap_or_else(Stdio::null))
            .stderr(err.map(Stdio::from).unwrap_or_else(Stdio::null));
        // CREATE_NO_WINDOW 仅 Windows 有；其它平台无需处理。
        #[cfg(target_os = "windows")]
        {
            use std::os::windows::process::CommandExt as _;
            cmd.creation_flags(0x0800_0000);
        }
        // [authx-inject] 飞牛签名材料：运行时环境变量优先，回退构建期注入值；
        // 都缺失则**不注入**（shim 侧随之不加 Authx 头）。绝不把明文写进脚本。
        for (name, compiled) in [
            ("ANIBOX_FN_AUTHX_KEY", option_env!("ANIBOX_FN_AUTHX_KEY")),
            ("ANIBOX_FN_AUTHX_SECRET", option_env!("ANIBOX_FN_AUTHX_SECRET")),
        ] {
            if let Some(v) = resolve_authx_material(name, compiled) {
                cmd.env(name, v);
            }
        }
        cmd.spawn().map_err(|e| {
            format!("拉起弹幕 shim 失败（需要系统装有 Node.js）: {e}")
        })?
    };
    *holder.lock().await = Some(child);

    for _ in 0..50 {
        if port_ready(node_port) {
            crate::libmpv::trace(&format!(
                "[danmaku-shim] 就绪（127.0.0.1:{node_port} 已监听）"
            ));
            return Ok(());
        }
        tokio::time::sleep(std::time::Duration::from_millis(200)).await;
    }
    Err(format!(
        "弹幕 shim 启动超时（127.0.0.1:{node_port} 未监听）"
    ))
}

/// [lc-1561] 同步「自建弹幕接口」开关到 uosc_danmaku 的 script-opts（Lua 侧闸门）。
///
/// 为什么需要：Lua 的自动补源判断是 `options.auto_load_extra or options.danmu_api_enabled`
/// （main.lua:909/972、apis/dandanplay.lua:368/466）。用户若关掉「B站弹幕搜索」而只开自建源，
/// 没有这个键 Lua 根本不会去请求本地 shim —— 自建源就永远不会被问到。
///
/// ⚠️ **绝不把服务地址写进 conf**（对齐主仓库 lc-1104）：portable_config 是 git 跟踪、
/// 随安装包分发的目录，写进去等于把用户的内网地址（含 TOKEN 路径）摊到工作区与发布目录。
/// 地址只留在应用自己的 config.json；Lua 侧也零读取（真正发请求的是 Node 客户端）。
/// 未启用或地址为空 → **删键**（options.lua 默认 false ⇒ 完全走内置 B站 链路）。
pub fn sync_lua_gate(mpv_path: &str, enabled: bool, base: &str) {
    let Some(script_dir) = script_dir_from_mpv(mpv_path) else {
        return;
    };
    // script-opts 与 scripts 同级
    let Some(portable) = script_dir.parent().and_then(|p| p.parent()) else {
        return;
    };
    sync_lua_gate_in_dir(portable, enabled, base);
}

/// 在指定的 `portable_config` 目录下同步自建弹幕源 Lua 闸门（优先使用可写目录，兼容 MSIX 只读安装）。
pub fn sync_lua_gate_in_dir(portable: &Path, enabled: bool, base: &str) {
    let conf_dir = portable.join("script-opts");
    let target = conf_dir.join("uosc_danmaku.conf");

    let on = enabled && !base.trim().is_empty();
    let mut lines: Vec<String> = std::fs::read_to_string(&target)
        .map(|s| s.lines().map(|l| l.to_string()).collect())
        .unwrap_or_default();
    // 清掉历史行（含地址行：老版本可能写过，升级后自动消失）
    lines.retain(|l| {
        let t = l.trim_start();
        !t.starts_with("danmu_api_enabled=")
            && !t.starts_with("danmu_api_base=")
            && !t.starts_with("# 自建弹幕接口")
    });
    while lines.last().map(|l| l.trim().is_empty()).unwrap_or(false) {
        lines.pop();
    }
    if on {
        lines.push("# 自建弹幕接口（danmu_api）：由应用设置面板控制，作为弹幕优选源；未命中自动降级内置B站弹幕".into());
        lines.push("danmu_api_enabled=yes".into());
    }
    if std::fs::create_dir_all(&conf_dir).is_err() {
        return;
    }
    let mut body = lines.join("\n");
    body.push('\n');
    if let Err(e) = std::fs::write(&target, body) {
        crate::libmpv::trace(&format!("[danmaku-shim] 写自建源闸门失败: {e}"));
    }
}

/// 优先向可写 `mpv_portable_config_dir(app)` 同步闸门，缺失时回落按 `mpv_path` 推导。
pub fn sync_lua_gate_for_app(app: &tauri::AppHandle, mpv_path: &str, enabled: bool, base: &str) {
    if let Some(portable) = crate::config::mpv_portable_config_dir(app) {
        sync_lua_gate_in_dir(&portable, enabled, base);
        return;
    }
    sync_lua_gate(mpv_path, enabled, base);
}

/// 应用启动时后台预热（用户首次播放时 shim 已就绪，省一次冷启动等待）。
pub fn spawn_warmup(app: tauri::AppHandle) {
    tauri::async_runtime::spawn(async move {
        use tauri::Manager;
        let st = app.state::<crate::AppState>();
        let (mpv_path, engine) = {
            let cfg = st.config.read().await;
            (
                cfg.mpv_path.clone(),
                crate::danmaku::resolve_engine(&cfg).to_string(),
            )
        };
        if let Err(e) = ensure(&mpv_path, &st.danmaku_child, &engine).await {
            crate::libmpv::trace(&format!("[danmaku-shim] 预热失败（不影响本地播放）: {e}"));
        }
    });
}

/// 引擎切换（运行期）：收掉 Node 子进程、停 Rust 服务，再按新引擎重启。
///
/// 由 `save_config` 在检测到 `danmu_engine` 变化时触发。切换期间弹幕请求可能短暂失败
/// （Lua 侧有重试/降级），属预期。
pub fn spawn_reconfigure(app: tauri::AppHandle) {
    tauri::async_runtime::spawn(async move {
        use tauri::Manager;
        let st = app.state::<crate::AppState>();
        let (mpv_path, engine) = {
            let cfg = st.config.read().await;
            (
                cfg.mpv_path.clone(),
                crate::danmaku::resolve_engine(&cfg).to_string(),
            )
        };
        crate::libmpv::trace(&format!("[danmaku-shim] 引擎切换为 {engine}，正在重启服务"));
        if let Some(mut c) = st.danmaku_child.lock().await.take() {
            let _ = c.kill();
        }
        crate::danmaku::stop_engine();
        // 给旧端口一点释放时间
        tokio::time::sleep(std::time::Duration::from_millis(300)).await;
        if let Err(e) = ensure(&mpv_path, &st.danmaku_child, &engine).await {
            crate::libmpv::trace(&format!("[danmaku-shim] 引擎切换重启失败: {e}"));
        }
    });
}

/// [lc-1561] 把设置面板的自建弹幕接口配置**桥接**给 Node 侧客户端。
///
/// shim 里的 `danmu-api-deps.cjs` 每次读盘，所以这里只要在配置变化时覆盖写一次即可 ——
/// 用户在设置面板改完**立即生效**，不需要重启应用、也不需要重启 shim（与主仓库 fnConfig
/// 的「每次读 config.json」行为等价）。
///
/// 写在 %TEMP%（与 shim 自身的落点一致）。注意：**不含任何第三方凭据**，只有用户自建的
/// 服务地址（用户自己的内网地址，本来也要落进 config.json）。
pub fn write_danmu_config(cfg: &crate::config::Config) -> Result<(), String> {
    let path = std::env::temp_dir().join("anibox-danmu-config.json");
    // 零配置：用户没填地址时自动指向内置实例（含 TOKEN 路径前缀）。
    let bases = crate::danmaku::effective_bases(cfg);
    let base = crate::danmaku::effective_base(cfg);
    let payload = serde_json::json!({
        "enabled": cfg.danmu_api_enabled,
        // [auto-dd] 用户是否**显式配置**了自建源（开关打开且至少填了一个地址）。
        // 注意不能看上面的 base/bases：地址留空时 Rust 会回落内置实例（127.0.0.1:22352），
        // Lua 侧据此无法区分「用户填的」和「内置兜底」。保留 userConfigured 兼容旧消费者。
        "userConfigured": cfg.danmu_api_enabled && !crate::danmaku::user_bases(cfg).is_empty(),
        // 自建源是否已启用且有可用地址（含零配置内置实例 127.0.0.1:22352）。
        // Lua 侧 dd_self_hosted_configured 优先读此字段，避免内置零配置源被 DD_AUTO_PREFERRED 误跳过。
        "selfHostedReady": cfg.danmu_api_enabled && !bases.is_empty(),
        // 自建源多元聚合开关（默认开启）：同作品命中多平台官方条目时并发拉取并去重合并。
        "multiAggregate": cfg.danmu_multi_aggregate,
        "multiPlatforms": cfg.danmu_multi_platforms,
        "multiMaxCount": cfg.danmu_multi_max_count,
        // [lc-2166] ddFallbackBelow（兜底阈值）已随「三源全拉」退役：弹弹play 恒拉叠加，
        // Lua 侧不再读该键，配置桥不再下发。
        "base": base,
        "bases": bases,
        // [lc-2353] 外部平台弹幕源开关（腾讯/爱奇艺/优酷）：bili-runner 的源描述符表据此门控。
        // 关掉的源不发起任何请求（不只是不合并）——优酷那两跳取 cna/_m_h5_tk 白耗几百毫秒。
        "tencentEnabled": cfg.danmu_tencent_enabled,
        "iqiyiEnabled": cfg.danmu_iqiyi_enabled,
        "youkuEnabled": cfg.danmu_youku_enabled,
        // 飞牛地址/令牌：系列记忆键解析（play-meta 缺失时的兜底）与自建源无关，仅供桩里的
        // readConfig 兼容主仓库形状；真源仍是 config.json 本身。
        "server": cfg.server,
        "token": cfg.token,
    });
    std::fs::write(
        &path,
        serde_json::to_string_pretty(&payload).map_err(|e| e.to_string())?,
    )
    .map_err(|e| format!("写自建源配置失败: {e}"))?;
    Ok(())
}

/// [lc-1561] 把本次播放的条目元信息写给 Node 侧：自建源的「系列级匹配记忆」需要季 guid
/// （原项目 `resolveSeriesKey` 要再发一次 play/info HTTP 才拿到；我们在 play_item 里已经
/// 解析过响应，直传更省一次往返）。
///
/// [danmaku-diagnose] 追加 `title/season/episode`：设置面板的「诊断」需要当前播放上下文
/// （番名/季/集）作为默认测试关键词。Node 侧只读 guid 字段，新增字段对其无影响。
pub fn write_play_meta(
    episode_guid: &str,
    parent_guid: &str,
    title: &str,
    season: i64,
    episode: i64,
    media_type: &str,
) {
    let path = std::env::temp_dir().join("anibox-play-meta.json");
    let payload = serde_json::json!({
        "episodeGuid": episode_guid,
        "parentGuid": parent_guid,
        "title": title,
        "season": season,
        "episode": episode,
        "mediaType": media_type,
    });
    if let Ok(s) = serde_json::to_string_pretty(&payload) {
        let _ = std::fs::write(&path, s);
    }
}


