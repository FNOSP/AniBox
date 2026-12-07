//! [lc-1820] AI 增强可选组件（RIFE Vulkan 补帧运行时）——「软件内下载、按需启用」。
//!
//! 组件布局（`app_data_dir/ai-enhance/`，不进安装目录，卸载不拖泥带水）：
//! ```text
//! ai-enhance/
//! ├── manifest.json          ← 版本/来源/时间（本模块写）
//! ├── vs/rife.vpy            ← VapourSynth 滤镜脚本（mpv --vf=vapoursynth 挂载）
//! ├── runtime/               ← Python3.12 + VapourSynth R79 + librife(ncnn Vulkan) + rife-v4.6
//! └── licenses/              ← RIFE/Python/VS-LGPL/ncnn 全套许可
//! ```
//!
//! 运行时素材取自 mpv-Yaozhi 1.0.6-2 主整合包的 rife-ncnn-vulkan 组件（48MB，全套
//! license 随附）；内核已换 yaozhi 自编译 mpv（带 VapourSynth 滤镜，third_party 内）。
//!
//! 分发：R2 桶放组件 zip + 远端 manifest（版本/sha256）；应用按远端 manifest 下载、
//! 校验、解压、原子替换。**真机验证**：RTX 5070 上 720p24 → RIFE 2× 每帧推理 ~31ms
//!（含引擎初始化摊销，96 帧增量 3.0s），实时可行（tests 对照：bare 4.31s / rife 7.35s）。
//!
//! 环境注入：组件就绪时 `mpv.rs` 的 MpvSession::launch 给 mpv 进程注入
//! VSSCRIPT_PATH / PYTHONNOUSERSITE / PATH(runtime 前置)——mpv 的 vapoursynth
//! 滤镜经 VSScript.dll 加载 runtime 里的 Python（进程启动前设好，运行时切引擎无需
//! 再动环境）。vf 挂载由 fntv_interp.lua 的 rife 档运行时完成（组件未就绪时档位隐藏）。

use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::path::PathBuf;
use std::time::Duration;
use tauri::{AppHandle, Emitter, Manager};

use crate::AppState;

/// 远端 manifest 地址（部署 R2 后替换为正式地址；含 zipUrl/zipSha256/version/sizeBytes）。
/// 占位指向 AniBox 官方桶的约定路径，桶未就绪时下载入口报「服务未配置」而不是空转。
pub const AI_ENHANCE_MANIFEST_URL: &str = "https://ai.690075.xyz/manifest.json";

/// 实际使用的远端 manifest 地址：优先环境变量 `ANIBOX_AI_MANIFEST_URL`；
/// 否则仅官方构建（含准入密钥）使用 `AI_ENHANCE_MANIFEST_URL`，fork 构建不连官方桶。
fn resolve_manifest_url() -> Result<String, String> {
    if let Ok(v) = std::env::var("ANIBOX_AI_MANIFEST_URL") {
        let t = v.trim();
        if !t.is_empty() {
            return Ok(t.to_string());
        }
    }
    if crate::mirror_sign::has_official_service_access() {
        Ok(AI_ENHANCE_MANIFEST_URL.to_string())
    } else {
        Err("当前为非官方构建，未启用官方 AI 增强组件源；如需使用请自行部署并设置环境变量 ANIBOX_AI_MANIFEST_URL".into())
    }
}

/// 组件根目录。
pub fn enhance_root(app: &AppHandle) -> Option<PathBuf> {
    app.path().app_data_dir().ok().map(|d| d.join("ai-enhance"))
}

/// 就绪判定：runtime 关键文件齐备（对齐 fntv_interp.lua 的同名判定，口径一致）。
pub const REQUIRED_FILES: &[&str] = &[
    "vs/rife.vpy",
    "vs/superres.vpy",
    "runtime/Lib/site-packages/vapoursynth/vsscript.dll",
    "runtime/libvapoursynth.dll",
    "runtime/plugins/librife.dll",
    "runtime/plugins/MiscFilters.dll",
    "runtime/models/rife-v4.6/flownet.bin",
    "runtime/models/rife-v4.6/flownet.param",
];

/// [lc-1823] AnimeJaNai 超分（DML 后端，基础包内）就绪文件。
pub const SUPERRES_DML_FILES: &[&str] = &[
    "vs/superres.vpy",
    "runtime/plugins/vsort.dll",
    "runtime/plugins/vsort/onnxruntime.dll",
    "runtime/plugins/vsort/DirectML.dll",
    "runtime/Lib/site-packages/vsmlrt.py",
    "runtime/models/animejanai/animejanai-v2-l1-x2-fp16.onnx",
];

/// MVTools 真实运动补偿补帧就绪文件：RIFE 跟不上实时时的降级目标（廉价、全显卡）。
/// `mvtools.dll` 为小体积 VS 插件（约 1–2MB），随基础增强包一并分发，落于基础组件根的
/// `runtime/plugins/`（与 rife 插件同目录）；`vs/mvtools.vpy` 同包。二者齐备才算就绪。
pub const MVTOOLS_FILES: &[&str] = &[
    "vs/mvtools.vpy",
    "runtime/plugins/mvtools.dll",
];

/// [lc-2012] open-svpflow 档（SVP 开源重写版 Z1xus/open-svpflow，OpenCL GPU 加速；
/// [lc-2265] vpy 已升级为按 display_fps 自适应取档，组件 1.3.1 起）。
/// 实测 5070：HQ 档 720p 6.68× / 1080p 5.76× 实时——性能最好的真实补帧引擎。
pub const SVP_FILES: &[&str] = &[
    "vs/open-svpflow.vpy",
    "runtime/plugins/svpflow1_vs.dll",
    "runtime/plugins/svpflow2_vs.dll",
];


/// [lc-1856] 显卡名探测；用于 AI 增强 UI 的「你的显卡：xxx」展示与 RIFE 硬性要求提示
/// （用户普遍不清楚自己的卡带不带得动——5070 实测 1080P RIFE 都跟不上）。
///
/// [lc-2244] 实现从「外调 pwsh 查注册表」换成进程内 Win32 `EnumDisplayDevicesW`
/// （见 gpu_info 模块）：pwsh 不是 Windows 自带组件，干净机器上探测静默失败、
/// 面板那行提示整块消失，且没有任何报错可循。
fn detect_gpu_name() -> String {
    static GPU: std::sync::OnceLock<String> = std::sync::OnceLock::new();
    GPU.get_or_init(crate::gpu_info::gpu_name).clone()
}

pub fn superres_dml_ready(app: &AppHandle) -> bool {
    let Some(root) = enhance_root(app) else { return false };
    SUPERRES_DML_FILES.iter().all(|rel| root.join(rel).is_file())
}

/// MVTools 真实补帧就绪判定（mvtools.vpy + 基础增强包内的 mvtools.dll）。
pub fn mvtools_ready(app: &AppHandle) -> bool {
    let Some(root) = enhance_root(app) else { return false };
    MVTOOLS_FILES.iter().all(|rel| root.join(rel).is_file())
}

/// [lc-2012] open-svpflow 就绪判定（vpy + svpflow 双 dll）。
pub fn svp_ready(app: &AppHandle) -> bool {
    let Some(root) = enhance_root(app) else { return false };
    SVP_FILES.iter().all(|rel| root.join(rel).is_file())
}

pub fn runtime_ready(app: &AppHandle) -> bool {
    let Some(root) = enhance_root(app) else { return false };
    REQUIRED_FILES
        .iter()
        .all(|rel| root.join(rel).is_file())
}

fn local_manifest(app: &AppHandle) -> Option<Value> {
    let p = enhance_root(app)?.join("manifest.json");
    let s = std::fs::read_to_string(p).ok()?;
    serde_json::from_str(&s).ok()
}

/// script-opts/fntv_interp.conf 路径（mpv 启动时读）。
fn interp_conf_path(app: &AppHandle) -> Option<PathBuf> {
    crate::config::mpv_portable_config_dir(app)
        .map(|d| d.join("script-opts").join("fntv_interp.conf"))
}

/// 读当前引擎档与默认开关（文件缺失 → 默认 auto/false）。
/// [lc-2012] 同时读 tscale（内置平滑三档：oversample/sphinx/bicubic，缺失=sphinx）。
fn read_interp_opts(app: &AppHandle) -> (String, bool) {
    let mut engine = "auto".into();
    let mut default_on = false;
    if let Some(p) = interp_conf_path(app) {
        if let Ok(text) = std::fs::read_to_string(&p) {
            for line in text.lines() {
                let l = line.trim();
                if let Some(v) = l.strip_prefix("engine=") {
                    engine = v.trim().to_string();
                } else if let Some(v) = l.strip_prefix("default_on=") {
                    default_on = v.trim() == "yes";
                }
            }
        }
    }
    (engine, default_on)
}

/// [lc-2012] 读内置平滑 tscale 档（缺失=sphinx 动漫档）。
fn read_tscale(app: &AppHandle) -> String {
    if let Some(p) = interp_conf_path(app) {
        if let Ok(text) = std::fs::read_to_string(&p) {
            for line in text.lines() {
                if let Some(v) = line.trim().strip_prefix("tscale=") {
                    let v = v.trim();
                    if matches!(v, "oversample" | "sphinx" | "bicubic") {
                        return v.to_string();
                    }
                }
            }
        }
    }
    "sphinx".into()
}

/// [lc-1896] 补帧是否"起播即开"。播放器起播时据此决定要不要强制下发 off
/// （用户口径：补帧每次默认关闭；显式把 default_on 设成 yes 才保留）。
pub(crate) fn interp_default_on(app: &AppHandle) -> bool {
    read_interp_opts(app).1
}

/// [lc-1833] 写完 conf 后把改动同步到**正在运行**的播放器会话（与右键菜单同一
/// script-message 端点；lua 收到后即改即生效，并回写同一份 conf——两边默认值一致）。
/// 会话不在/已死则静默跳过（conf 已落盘，下次起播生效）。
async fn push_to_live_mpv(state: &tauri::State<'_, AppState>, args: &[&str]) {
    let Some(sess) = state.mpv.lock().await.clone() else { return };
    if sess.is_dead().await {
        return;
    }
    let cmd: Vec<Value> = std::iter::once(json!("script-message"))
        .chain(args.iter().map(|a| json!(a)))
        .collect();
    sess.command_no_reply(Value::Array(cmd)).await;
}

/// [lc-1822] 设置插帧引擎与默认开关：重写 script-opts/fntv_interp.conf
/// （mpv 启动时读取——改动对「下次播放」生效；当前会话用播放器插帧按钮切）。
/// [lc-1833] default_on=yes 时同时推送到运行中的会话立即切引擎（「起播即开」语义
/// 下引擎自然当下生效）；default_on=no 只改默认、不动当前会话——避免「面板换个
/// 引擎档，播放中的画面突然开始插帧」的意外副作用。
#[tauri::command]
pub async fn ai_enhance_set_engine(
    state: tauri::State<'_, AppState>,
    app: AppHandle,
    engine: String,
    default_on: Option<bool>,
) -> Result<Value, String> {
    let e = engine.trim().to_lowercase();
    if !matches!(e.as_str(), "auto" | "builtin" | "rife" | "mvtools" | "svp") {
        return Err(format!("未知引擎档 {e}（只允许 auto/builtin/rife/mvtools/svp）"));
    }
    // [lc-2004] nvidia / rife_dml 档已删除：前者实测与内核 Vulkan 呈现上下文冲突
    // （紫屏/黑屏，永不支持）；后者 ONNX 会话初始化异常（实测死链，ncnn 覆盖同功能）。
    if e == "rife" && !runtime_ready(&app) {
        return Err("AI 增强组件未就绪，无法选择 RIFE 档（先下载组件）".into());
    }
    if e == "mvtools" && !mvtools_ready(&app) {
        return Err("MVTools 补帧资源未就绪（缺 mvtools.vpy / mvtools.dll）".into());
    }
    if e == "svp" && !svp_ready(&app) {
        return Err("SVP 补帧资源未就绪（更新 AI 增强组件到 1.3.1+，自适应取档）".into());
    }
    let Some(dir) = crate::config::mpv_portable_config_dir(&app) else {
        return Err("找不到 mpv 配置目录".into());
    };
    let so = dir.join("script-opts");
    std::fs::create_dir_all(&so).map_err(|err| format!("创建 script-opts 失败: {err}"))?;
    let (_, cur_default) = read_interp_opts(&app);
    let new_engine = if e == "auto" { "auto" } else { e.as_str() };
    let new_default = default_on.unwrap_or(cur_default);
    let tscale = read_tscale(&app);
    let body = format!(
        "# AniBox 插帧配置（设置面板「AI 增强」写入，请勿手动编辑）
# 引擎档：auto(=builtin) / builtin / rife(=AI 2× ncnn，仅 720P 及以下源实时) / mvtools
# rife = RIFE v4.6 AI 2×（VapourSynth ncnn Vulkan），需 AI 增强组件就绪；跟不上实时自动降级 MVTools。
# mvtools = MVTools 真实运动补偿补帧（廉价全显卡）。
# 内置平滑 tscale 档：oversample(电影) / sphinx(动漫) / bicubic(丝滑)——仅 builtin 引擎生效。

engine={new_engine}
tscale={tscale}
# 启动播放时即开启插帧（默认关=否）
default_on={}
",
        if new_default { "yes" } else { "no" }
    );
    std::fs::write(so.join("fntv_interp.conf"), body)
        .map_err(|err| format!("写入配置失败（安装目录可能只读）: {err}"))?;
    if new_default && new_engine != "auto" {
        push_to_live_mpv(&state, &["fntv-interp-engine", new_engine]).await;
    }
    Ok(json!({ "engine": new_engine, "defaultOn": new_default }))
}

/// 状态查询（面板展示 + fntv_interp 侧同源自检）。
#[tauri::command]
pub async fn ai_enhance_status(app: AppHandle) -> Result<Value, String> {
    let ready = runtime_ready(&app);
    let manifest = local_manifest(&app);
    let (engine, default_on) = read_interp_opts(&app);
    Ok(json!({
        "installed": manifest.is_some(),
        "ready": ready,
        // ready 但 manifest 缺（手工放置的开发组件）也给出可读版本
        "version": manifest.as_ref()
            .and_then(|m| m.get("version"))
            .and_then(|v| v.as_str())
            .unwrap_or("dev"),
        "installedAt": manifest.as_ref()
            .and_then(|m| m.get("installed_at"))
            .and_then(|v| v.as_str())
            .unwrap_or(""),
        "engine": engine,
        "defaultOn": default_on,
        "superresDmlReady": superres_dml_ready(&app),
        "mvtoolsReady": mvtools_ready(&app),
        "svpReady": svp_ready(&app),
        "superresEngine": read_superres_engine(&app),
        // [lc-2012] 内置平滑 tscale 档（面板三选一回显）
        "tscale": read_tscale(&app),
        // [lc-1856] 显卡名（RIFE 硬性要求提示用；虚拟显卡已过滤）
        "gpu": detect_gpu_name(),
    }))
}

/// [lc-2013] 检查组件版本更新：拉远端 manifest 与本地版本比对。
/// 用户装了 1.1.0 而远端已 1.3.0 时，面板此前只显示「已就绪」——旧版缺 SVP 等新能力
/// 且旧版有缺陷也毫无提示。独立命令（8s 超时、失败静默返回 error），面板打开时与
/// status 并发调用，不拖慢首屏。
#[tauri::command]
pub async fn ai_enhance_check_update(app: AppHandle) -> Result<Value, String> {
    let local = local_manifest(&app)
        .and_then(|m| m.get("version").and_then(|v| v.as_str()).map(str::to_string))
        .unwrap_or_default();
    let client = reqwest::Client::builder()
        .user_agent(concat!("Mozilla/5.0 AniBox/", env!("CARGO_PKG_VERSION")))
        .danger_accept_invalid_certs(true)
        .connect_timeout(Duration::from_secs(5))
        .timeout(Duration::from_secs(8))
        .build()
        .map_err(|e| format!("构建客户端失败: {e}"))?;
    let resp = match client.get(AI_ENHANCE_MANIFEST_URL).send().await {
        Ok(r) => r,
        Err(e) => {
            return Ok(json!({ "local": local, "remote": "", "hasUpdate": false, "error": format!("{e}") }))
        }
    };
    let manifest: Value = match resp.json().await {
        Ok(v) => v,
        Err(e) => {
            return Ok(json!({ "local": local, "remote": "", "hasUpdate": false, "error": format!("{e}") }))
        }
    };
    let remote_ver = manifest
        .get("version")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();
    Ok(json!({
        "local": local,
        "remote": remote_ver,
        "hasUpdate": version_lt(&local, &remote_ver),
        "notes": manifest.get("notes").and_then(|v| v.as_str()).unwrap_or(""),
        // 旧版组件缺 SVP 文件：比"版本号不同"更可行动（用户能判断要不要更新）
        "missingSvp": !svp_ready(&app),
    }))
}

/// 语义化版本比较（a<b 为真）；支持 "1.2.0" / "10.8" / "1.0.0-xxx"。
fn version_lt(a: &str, b: &str) -> bool {
    if a.trim().is_empty() || b.trim().is_empty() {
        return false; // 任一侧未知不判定为「有更新」，避免误报
    }
    let parse = |s: &str| -> Vec<u64> {
        s.split(|c: char| c == '.' || c == '-')
            .take(3)
            .map(|p| {
                p.chars()
                    .take_while(|c| c.is_ascii_digit())
                    .collect::<String>()
                    .parse::<u64>()
                    .unwrap_or(0)
            })
            .collect()
    };
    let (va, vb) = (parse(a), parse(b));
    for i in 0..3 {
        let x = va.get(i).copied().unwrap_or(0);
        let y = vb.get(i).copied().unwrap_or(0);
        if x != y {
            return x < y;
        }
    }
    false
}

/// [lc-2012] 设内置平滑 tscale 档（oversample/sphinx/bicubic）——只改档位不改引擎，
/// 写 conf + 运行中的会话即时重应用。
#[tauri::command]
pub async fn ai_enhance_set_tscale(
    state: tauri::State<'_, AppState>,
    app: AppHandle,
    tscale: String,
) -> Result<Value, String> {
    let t = tscale.trim().to_lowercase();
    if !matches!(t.as_str(), "oversample" | "sphinx" | "bicubic") {
        return Err(format!("未知内置平滑档位 {t}（只允许 oversample/sphinx/bicubic）"));
    }
    let Some(dir) = crate::config::mpv_portable_config_dir(&app) else {
        return Err("找不到 mpv 配置目录".into());
    };
    let so = dir.join("script-opts");
    std::fs::create_dir_all(&so).map_err(|err| format!("创建 script-opts 失败: {err}"))?;
    let (engine, default_on) = read_interp_opts(&app);
    let body = format!(
        "# AniBox 插帧配置（设置面板「AI 增强」写入，请勿手动编辑）
# 引擎档：auto(=builtin) / builtin / rife(=AI 2× ncnn，仅 720P 及以下源实时) / mvtools
# 内置平滑 tscale 档：oversample(电影) / sphinx(动漫) / bicubic(丝滑)——仅 builtin 引擎生效。

engine={engine}
tscale={t}
default_on={}
",
        if default_on { "yes" } else { "no" }
    );
    std::fs::write(so.join("fntv_interp.conf"), body)
        .map_err(|err| format!("写入配置失败: {err}"))?;
    push_to_live_mpv(&state, &["fntv-interp-tscale", t.as_str()]).await;
    Ok(json!({ "tscale": t }))
}

/// 读超分引擎档（script-opts/fntv_superres.conf；缺失=off）。
/// [lc-2546] TRT 大包已砍：旧 conf 残留的 tensorrt 归一为 off（不挂载、面板回显关闭）。
fn read_superres_engine(app: &AppHandle) -> String {
    if let Some(p) = crate::config::mpv_portable_config_dir(app) {
        let f = p.join("script-opts").join("fntv_superres.conf");
        if let Ok(text) = std::fs::read_to_string(&f) {
            for line in text.lines() {
                if let Some(v) = line.trim().strip_prefix("superres_engine=") {
                    let e = v.trim();
                    if e == "tensorrt" {
                        return "off".into();
                    }
                    return e.to_string();
                }
            }
        }
    }
    "off".into()
}

/// [lc-1823] 设置超分引擎档：off / dml（写 script-opts/fntv_superres.conf，
/// fntv_superres.lua 播放时读取挂载；dml 档前置就绪校验）。
#[tauri::command]
pub async fn ai_enhance_set_superres(
    state: tauri::State<'_, AppState>,
    app: AppHandle,
    engine: String,
) -> Result<Value, String> {
    let e = engine.trim().to_lowercase();
    if !matches!(e.as_str(), "off" | "dml") {
        return Err(format!("未知超分引擎 {e}（只允许 off/dml）"));
    }
    if e == "dml" && !superres_dml_ready(&app) {
        return Err("AI 增强组件未就绪（DML 超分文件缺失，请重新下载基础包）".into());
    }
    let Some(dir) = crate::config::mpv_portable_config_dir(&app) else {
        return Err("找不到 mpv 配置目录".into());
    };
    let so = dir.join("script-opts");
    std::fs::create_dir_all(&so).map_err(|err| format!("创建 script-opts 失败: {err}"))?;
    let body = "# AniBox AI 超分配置（设置面板写入）\n# 引擎档：off / dml（AnimeJaNai DirectML·全显卡）\nsuperres_engine=".to_string() + &e + "\n";
    std::fs::write(so.join("fntv_superres.conf"), body)
        .map_err(|err| format!("写入配置失败: {err}"))?;
    // [lc-1833] 超分档即改即挂载/卸载（evaluate 无插帧那类联动副作用），直接推运行会话
    push_to_live_mpv(&state, &["fntv-superres-set", e.as_str()]).await;
    Ok(json!({ "superresEngine": e }))
}

/// 下载并安装：远端 manifest → zip 流式下载（进度事件）→ sha256 校验 →
/// 解压（[lc-2244] 进程内纯 Rust，不依赖 pwsh/Expand-Archive）→ 原子替换。
#[tauri::command]
pub async fn ai_enhance_download(
    state: tauri::State<'_, AppState>,
    app: AppHandle,
) -> Result<Value, String> {
    let emit = |downloaded: u64, total: u64| {
        let _ = app.emit(
            "ai-enhance-progress",
            json!({ "downloaded": downloaded, "total": total }),
        );
    };
    // [lc-2005] 占用预检：落位阶段要 rename 整个 ai-enhance 目录，mpv 进程只要加载过
    // 组件 DLL 就会 EPERM。**4.1.0 起 mpv 以 --idle=yes --keep-open=yes 常驻**（外部
    // 用户日志实锤）：用户关掉视频后进程仍挂着、且提示「关闭播放器」无法执行——
    // 只有空闲挂起（idle-active=yes）或播完停在尾帧（eof-reached=yes）时自动退出
    // 常驻会话再下载；真在播/暂停中才拒绝（避免误杀观看）。
    if let Some(s) = state.mpv.lock().await.clone() {
        if !s.is_dead().await {
            let get_prop =
                |name: &'static str| s.command(json!({ "command": ["get_property", name] }));
            let idle = get_prop("idle-active")
                .await
                .ok()
                .and_then(|v| v.get("data").and_then(|d| d.as_bool()))
                .unwrap_or(false);
            let eof = get_prop("eof-reached")
                .await
                .ok()
                .and_then(|v| v.get("data").and_then(|d| d.as_bool()))
                .unwrap_or(false);
            if idle || eof {
                s.shutdown().await;
                for _ in 0..40 {
                    if s.is_dead().await {
                        break;
                    }
                    tokio::time::sleep(Duration::from_millis(100)).await;
                }
                *state.mpv.lock().await = None;
            } else {
                return Err(
                    "检测到播放器正在播放视频——请先停止播放，再下载/更新组件".into(),
                );
            }
        }
    }
    // 1) 远端 manifest（非官方构建无密钥时不请求官方桶）
    let manifest_url = resolve_manifest_url()?;
    let client = reqwest::Client::builder()
        // CF 边缘会拦无 UA 的请求（实测 Python 裸 UA 403）——客户端固定 UA
        .user_agent(concat!("Mozilla/5.0 AniBox/", env!("CARGO_PKG_VERSION")))
        .danger_accept_invalid_certs(true)
        .connect_timeout(Duration::from_secs(10))
        .timeout(Duration::from_secs(600))
        .build()
        .map_err(|e| format!("构建下载客户端失败: {e}"))?;
    let manifest_req = crate::mirror_sign::maybe_apply_own_auth(
        client.get(&manifest_url),
        &manifest_url,
        "GET",
        "",
    );
    let manifest: Value = manifest_req
        .send()
        .await
        .map_err(|e| {
            format!("网络连接失败：拉不到组件清单（{e}）。请检查网络后重试")
        })?
        .json()
        .await
        .map_err(|e| format!("组件清单解析失败: {e}"))?;
    let version = manifest
        .get("version")
        .and_then(|v| v.as_str())
        .unwrap_or("unknown")
        .to_string();

    // 2) 流式下载到临时文件（单 zip；[lc-2546] TRT 大包分卷下载链路已随大包一起删除）。
    let tmp_zip = std::env::temp_dir().join(format!("anibox-ai-enhance-{}.zip", std::process::id()));
    use std::io::Write as _;
    use futures_util::StreamExt as _;

    let zip_url = manifest
        .get("zipUrl")
        .and_then(|v| v.as_str())
        .ok_or("清单缺 zipUrl")?
        .to_string();
    let want_sha = manifest
        .get("zipSha256")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    let mut file = std::fs::File::create(&tmp_zip).map_err(|e| format!("临时文件创建失败: {e}"))?;
    let mut hasher = Sha256::new();
    {
        let resp = client
            .get(&zip_url)
            .send()
            .await
            .map_err(|e| format!("组件包下载失败: {e}"))?;
        if !resp.status().is_success() {
            return Err(format!("组件包下载 HTTP {}", resp.status().as_u16()));
        }
        let total: u64 = resp
            .headers()
            .get(reqwest::header::CONTENT_LENGTH)
            .and_then(|v| v.to_str().ok())
            .and_then(|s| s.parse().ok())
            .unwrap_or(0);
        let mut stream = resp.bytes_stream();
        let mut downloaded: u64 = 0;
        let mut last_emit = 0u64;
        while let Some(chunk) = stream.next().await {
            let bytes = chunk.map_err(|e| format!("下载中断: {e}"))?;
            hasher.update(&bytes);
            file.write_all(&bytes).map_err(|e| format!("写临时文件失败: {e}"))?;
            downloaded += bytes.len() as u64;
            // 每 1MB 报一次进度（emit 有 IPC 开销，别逐 chunk）
            if downloaded - last_emit >= 1024 * 1024 || (total > 0 && downloaded >= total) {
                emit(downloaded, total);
                last_emit = downloaded;
            }
        }
        // 校验统一在收尾处（hasher.finalize 消费性）
    }

    drop(file);
    let done_total: u64 = std::fs::metadata(&tmp_zip).map(|m| m.len()).unwrap_or(0);
    let got_sha = format!("{:x}", hasher.finalize());
    // [lc-2005] 单 zip 分支此前不做 zipSha256 比对（损坏包直到解压才报「解压失败」，
    // 误导成磁盘/空间问题）——收尾统一校验。
    if !want_sha.is_empty() && got_sha != want_sha {
        let _ = std::fs::remove_file(&tmp_zip);
        return Err("组件包校验失败（SHA-256 不匹配，下载可能损坏）——请重试下载".into());
    }

    // 3) 解压到临时目录（[lc-2244] 进程内纯 Rust：原先外调 pwsh Expand-Archive，
    //    而 pwsh 是 PowerShell 7、Windows 不自带，干净机器上必然
    //    「启动解压失败: program not found」——下载 100% 失败）。
    let tmp_dir = std::env::temp_dir().join(format!("anibox-ai-enhance-unzip-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&tmp_dir);
    // 解压是同步阻塞 IO（几十 MB、上千条目）：放 spawn_blocking，别占 async 线程
    let unzip = {
        let zip_path = tmp_zip.clone();
        let dest = tmp_dir.clone();
        tokio::task::spawn_blocking(move || crate::zip_extract::extract_to(&zip_path, &dest))
            .await
            .map_err(|e| format!("解压任务异常: {e}"))?
    };
    let _ = std::fs::remove_file(&tmp_zip);
    match unzip {
        Ok(0) => {
            let _ = std::fs::remove_dir_all(&tmp_dir);
            return Err("组件包是空的（zip 内没有任何文件）——请重试下载".into());
        }
        Ok(_) => {}
        Err(e) => {
            let _ = std::fs::remove_dir_all(&tmp_dir);
            return Err(format!("组件包解压失败：{e}"));
        }
    }
    // zip 内可能是包一层目录（ai-enhance/…）或平铺：取「含 manifest.json 或 runtime/」的目录
    let src_root = if tmp_dir.join("runtime").is_dir() {
        tmp_dir.clone()
    } else if let Some(sub) = std::fs::read_dir(&tmp_dir)
        .ok()
        .and_then(|rd| {
            rd.filter_map(|e| e.ok())
                .find(|e| e.path().join("runtime").is_dir())
        })
    {
        sub.path()
    } else {
        let _ = std::fs::remove_dir_all(&tmp_dir);
        return Err("组件包结构异常（找不到 runtime/）".into());
    };

    // 4) 落位：整目录原子替换（[lc-2546] TRT 扩展包落位分支已随大包一起删除）
    let root = enhance_root(&app).ok_or("app_data_dir 不可用")?;
    let old = root.with_extension("old");
    let _ = std::fs::remove_dir_all(&old);
    if root.exists() && std::fs::rename(&root, &old).is_err() {
        let _ = std::fs::remove_dir_all(&tmp_dir);
        return Err("替换旧组件失败（文件可能被占用，请关闭播放器后重试）".into());
    }
    if let Err(e) = std::fs::rename(&src_root, &root) {
        // 回滚旧目录
        if old.exists() {
            let _ = std::fs::rename(&old, &root);
        }
        let _ = std::fs::remove_dir_all(&tmp_dir);
        return Err(format!("组件就位失败: {e}"));
    }
    let _ = std::fs::remove_dir_all(&old);
    // 写本地 manifest（版本/时间/来源 sha）
    let _ = std::fs::write(
        root.join("manifest.json"),
        serde_json::to_string_pretty(&json!({
            "version": version,
            "installed_at": chrono_now(),
            "zip_sha256": got_sha,
            "source": AI_ENHANCE_MANIFEST_URL,
        }))
        .unwrap_or_default(),
    );
    emit(done_total, done_total);
    Ok(json!({ "version": version, "ready": runtime_ready(&app) }))
}

/// 删除组件（释放 ~50MB；播放器若在用 RIFE 需重启播放器）。
#[tauri::command]
pub async fn ai_enhance_delete(app: AppHandle) -> Result<(), String> {
    let Some(root) = enhance_root(&app) else { return Ok(()) };
    if root.exists() && std::fs::remove_dir_all(&root).is_err() {
        return Err("删除失败（组件文件被播放器占用，请先关闭播放器）".into());
    }
    let old = root.with_extension("old");
    let _ = std::fs::remove_dir_all(&old);
    Ok(())
}

fn chrono_now() -> String {
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    // 简单 UTC 时间（面板只展示，不做时区）
    let days = now / 86400;
    let secs = now % 86400;
    let (h, m, s) = (secs / 3600, (secs % 3600) / 60, secs % 60);
    // 1970-01-01 起的天数转年月日（ Civil date 算法 ）
    let z = days as i64 + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let mth = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = if mth <= 2 { y + 1 } else { y };
    format!("{y:04}-{mth:02}-{d:02} {h:02}:{m:02}:{s:02} UTC")
}


#[cfg(test)]
mod tests {
    #[test]
    fn civil_date_math() {
        // 2026-10-25 12:00:00 UTC = 1792965600（近似校验算法正确性）
        let s = chrono_from_secs(1792965600);
        assert!(s.starts_with("2026-10-25"), "got {s}");
    }

    fn chrono_from_secs(now: u64) -> String {
        let days = now / 86400;
        let secs = now % 86400;
        let (h, m, s) = (secs / 3600, (secs % 3600) / 60, secs % 60);
        let z = days as i64 + 719_468;
        let era = z.div_euclid(146_097);
        let doe = z.rem_euclid(146_097);
        let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365;
        let y = yoe + era * 400;
        let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
        let mp = (5 * doy + 2) / 153;
        let d = doy - (153 * mp + 2) / 5 + 1;
        let mth = if mp < 10 { mp + 3 } else { mp - 9 };
        let y = if mth <= 2 { y + 1 } else { y };
        format!("{y:04}-{mth:02}-{d:02} {h:02}:{m:02}:{s:02} UTC")
    }
}
