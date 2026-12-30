//! 更新契约结构、版本号解析比较、安全路径校验、平台架构映射与下载源竞速。

use super::source::{client, mirror_hosts};
use crate::libmpv::trace;
use serde::{Deserialize, Serialize};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{OnceLock, RwLock};
use tauri::{AppHandle, Emitter};

/// 腾讯 CNB 桌面端独立更新清单（公开免鉴权，国内三网直连）—— 第一源。
pub const CNB_DESKTOP_MANIFEST_URL: &str =
    "https://cnb.cool/anibox-releases/app/-/git/raw/main/update-desktop.json";
/// 原生 GitHub 清单（AniBox 仓库 main 分支——清单随仓库默认分支维护：`resource/wiki/update-check.json`）—— 第三源。
pub const NATIVE_MANIFEST_URL: &str =
    "https://raw.githubusercontent.com/FNOSP/AniBox/main/resource/wiki/update-check.json";
/// 自建 GitHub 镜像：主址 + workers.dev 兜底。
pub const DEFAULT_MIRRORS: [&str; 2] = [
    "https://gh.690075.xyz",
    "https://fntv-gh-mirror.122983191.workers.dev",
];
/// 官网版本 API：优先提供腾讯 CNB 国内满速直链（桌面端 .exe 与手机端 .apk 统一口径）。
pub(super) const OFFICIAL_APP_VERSION_API: &str = "https://690075.xyz/api/app-version";
/// 镜像的版本检测路径（worker 的 `/version/{owner}/{repo}`，读 raw 清单并归一化；签名轨）。
/// 注意：path+query 必须与签名时完全一致，否则镜像返回 bad_signature。
pub(super) const MIRROR_VERSION_PATH: &str = "/version/FNOSP/AniBox?branch=release";
/// 每个更新源的单次请求超时（启动检测不能卡住；三源最坏 15s）。
pub(super) const MANIFEST_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(5);
/// 项目地址（AniBox 正式仓库）。
pub const REPO_URL_PLACEHOLDER: &str = "https://github.com/FNOSP/AniBox";
/// 占位：软件说明（前端「关于」页展示）。
pub const APP_DESCRIPTION_PLACEHOLDER: &str = "AniBox —— 飞牛影视（fnOS）桌面客户端";

/// 自定义协议名（不要随意改：改了 = 旧补丁目录失效）。
#[allow(dead_code)]
pub const WEB_SCHEME: &str = "fntvweb";

pub(super) const PROGRESS_EVENT_UPDATE: &str = "update-progress";
pub(super) const PROGRESS_EVENT_PATCH: &str = "patch-progress";

pub(super) const MAX_PATCH_JSON_BYTES: usize = 16 * 1024 * 1024;
pub(super) const MAX_PATCH_FILE_BYTES: usize = 32 * 1024 * 1024;

// ───────────────────────── 取消标志 / 覆盖层状态 ─────────────────────────

pub(super) static CANCEL: AtomicBool = AtomicBool::new(false);
pub(super) static DOWNLOAD_GEN: AtomicU64 = AtomicU64::new(0);

pub(super) struct ActiveDownload {
    pub(super) version: String,
    pub(super) generation: u64,
    pub(super) tx: tokio::sync::broadcast::Sender<Result<DownloadResult, String>>,
}

pub(super) fn active_download() -> &'static std::sync::Mutex<Option<ActiveDownload>> {
    static A: OnceLock<std::sync::Mutex<Option<ActiveDownload>>> = OnceLock::new();
    A.get_or_init(|| std::sync::Mutex::new(None))
}

pub(super) fn download_lock() -> &'static tokio::sync::Mutex<()> {
    static L: OnceLock<tokio::sync::Mutex<()>> = OnceLock::new();
    L.get_or_init(|| tokio::sync::Mutex::new(()))
}

pub(super) fn is_download_cancelled(my_gen: u64) -> bool {
    CANCEL.load(Ordering::SeqCst) || DOWNLOAD_GEN.load(Ordering::SeqCst) != my_gen
}

/// 检测冷却（内存态，重启即重置）：
///   · `check`        —— 整次 update_check（启动自动检测也走这里）
///   · `probe:<id>`   —— 单源探测
/// 同一 key 在 30 秒内只真正请求一次，其余请求直接返回剩余冷却时间。
pub(super) const CHECK_COOLDOWN: std::time::Duration = std::time::Duration::from_secs(30);

pub(super) fn cooldowns() -> &'static std::sync::Mutex<std::collections::HashMap<&'static str, std::time::Instant>> {
    static M: OnceLock<std::sync::Mutex<std::collections::HashMap<&'static str, std::time::Instant>>> =
        OnceLock::new();
    M.get_or_init(|| std::sync::Mutex::new(std::collections::HashMap::new()))
}

pub(super) fn cooldown_left(key: &'static str) -> u64 {
    let Ok(map) = cooldowns().lock() else {
        return 0;
    };
    match map.get(key) {
        Some(t) => {
            let elapsed = t.elapsed();
            if elapsed < CHECK_COOLDOWN {
                (CHECK_COOLDOWN - elapsed).as_secs() + 1
            } else {
                0
            }
        }
        None => 0,
    }
}

pub(super) fn cooldown_mark(key: &'static str) {
    if let Ok(mut map) = cooldowns().lock() {
        map.insert(key, std::time::Instant::now());
    }
}

/// update_check 的 30 秒结果缓存（避免启动检测 / 用户连点重复打源）。
pub(super) fn check_cache() -> &'static std::sync::Mutex<Option<(std::time::Instant, UpdateInfo)>> {
    static C: OnceLock<std::sync::Mutex<Option<(std::time::Instant, UpdateInfo)>>> = OnceLock::new();
    C.get_or_init(|| std::sync::Mutex::new(None))
}

pub(super) fn web_active() -> &'static RwLock<Option<String>> {
    static A: OnceLock<RwLock<Option<String>>> = OnceLock::new();
    A.get_or_init(|| RwLock::new(None))
}

pub(super) fn original_window_url() -> &'static RwLock<Option<String>> {
    static U: OnceLock<RwLock<Option<String>>> = OnceLock::new();
    U.get_or_init(|| RwLock::new(None))
}

// ───────────────────────── 前端契约结构 ─────────────────────────

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AppInfo {
    pub name: String,
    pub version: String,
    pub repo_url: String,
    pub description: String,
    /// [lc-2635] 本二进制的构建时间，`YYYY-MM-DD HH:MM`（本地时区）。
    /// 来源：build.rs 注入的编译期环境变量 `ANIBOX_BUILD_EPOCH`（UNIX 秒）。
    /// 空串 = 未注入（例如某些构建通道没走 build.rs），前端此时不显示括号内容。
    pub build_time: String,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateInfo {
    pub has_update: bool,
    pub current_version: String,
    pub latest_version: String,
    /// "hotfix" | "full"
    pub update_type: String,
    pub notes: String,
    pub published_at: String,
    pub download_url: Option<String>,
    pub patch_url: Option<String>,
    pub html_url: String,
    /// 当前平台标识（win / mac / linux）——前端据此展示，避免把其它平台包误当本机安装包。
    #[serde(default)]
    pub platform: String,
    /// 当前架构标识（x64 / arm64）。
    #[serde(default)]
    pub arch: String,
    /// 本次结果实际命中的更新源（腾讯 CNB / 自建镜像 / 原生 GitHub）。
    #[serde(default)]
    pub source: String,
    /// 冷却剩余秒数（命中缓存时 > 0）。
    #[serde(default)]
    pub cooldown_remaining: u64,
    /// 是否来自 30s 冷却缓存（未真正发起网络请求）。
    #[serde(default)]
    pub from_cache: bool,
    /// 本地已下载校验就绪的最新版安装包（命中则可直接安装，无需重复下载）。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub cached_download: Option<DownloadResult>,
}

/// `update_source_probe` 的单项结果。
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ProbeItem {
    pub id: String,
    pub label: String,
    pub url: String,
    pub ok: bool,
    /// HTTP 状态码（网络层失败时为 None）
    pub status: Option<u16>,
    pub elapsed_ms: u64,
    pub version: String,
    pub error: String,
    /// >0 表示本次因冷却被跳过（未发请求）
    pub cooldown_remaining: u64,
    pub skipped: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ProbeReport {
    pub items: Vec<ProbeItem>,
    /// 整个探测的冷却剩余秒数（>0 时前端禁用按钮）
    pub cooldown_remaining: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct DownloadResult {
    pub path: String,
    pub size: u64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PatchCheck {
    pub has_patch: bool,
    pub version: String,
    pub notes: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PatchApplyResult {
    pub applied: bool,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct Progress {
    pub(super) phase: String,
    pub(super) loaded: u64,
    pub(super) total: u64,
    pub(super) percent: u32,
    /// 瞬时速度（字节/秒）；非下载阶段为 0。
    pub(super) speed: u64,
    pub(super) message: String,
}

pub(super) fn emit_progress(
    app: &AppHandle,
    event: &str,
    phase: &str,
    loaded: u64,
    total: u64,
    speed: u64,
    message: impl Into<String>,
) {
    let percent = if total > 0 {
        ((loaded.saturating_mul(100)) / total).min(100) as u32
    } else {
        0
    };
    let _ = app.emit(
        event,
        Progress {
            phase: phase.to_string(),
            loaded,
            total,
            percent,
            speed,
            message: message.into(),
        },
    );
}

// ───────────────────────── 清单结构 ─────────────────────────

#[derive(Debug, Clone, Default, Deserialize)]
pub(super) struct Manifest {
    #[serde(default)]
    pub(super) version: String,
    #[serde(default, alias = "tag", alias = "tag_name", alias = "tagName")]
    pub(super) tag_name: String,
    #[serde(default)]
    pub(super) date: String,
    /// 兼容同时包含 `date` 与 `publishedAt` 的 CNB 更新清单，避免 serde `alias` 触发 `duplicate field 'date'` 失败。
    #[serde(default, rename = "publishedAt", alias = "published_at")]
    pub(super) published_at: String,
    /// 清单显式声明的更新类型（"full" | "hotfix"），可选。
    #[serde(default, rename = "type", alias = "updateType", alias = "update_type")]
    pub(super) update_type: String,
    #[serde(default, alias = "changelog")]
    pub(super) notes: String,
    #[serde(default, rename = "downloadUrl", alias = "download_url")]
    pub(super) download_url: String,
    #[serde(default, rename = "patchUrl", alias = "patch_url")]
    pub(super) patch_url: String,
    #[serde(default, rename = "htmlUrl", alias = "html_url")]
    pub(super) html_url: String,
}

impl Manifest {
    pub(super) fn raw_version(&self) -> String {
        if !self.version.trim().is_empty() {
            self.version.trim().to_string()
        } else {
            self.tag_name.trim().to_string()
        }
    }

    pub(super) fn effective_date(&self) -> &str {
        if !self.date.trim().is_empty() {
            self.date.trim()
        } else {
            self.published_at.trim()
        }
    }
}

#[derive(Debug, Clone, Deserialize)]
pub(super) struct PatchManifest {
    #[serde(default)]
    pub(super) version: String,
    #[serde(default, rename = "minAppVersion")]
    pub(super) min_app_version: String,
    #[serde(default)]
    pub(super) files: Vec<PatchFile>,
}

#[derive(Debug, Clone, Deserialize)]
pub(super) struct PatchFile {
    #[serde(default)]
    pub(super) target: String,
    #[serde(default)]
    pub(super) b64: String,
    #[serde(default)]
    pub(super) sha256: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub(super) struct ActivePointer {
    #[serde(default)]
    pub(super) version: Option<String>,
    #[serde(default)]
    pub(super) previous: Option<String>,
}

#[derive(Debug, Deserialize)]
pub(super) struct ResolveResp {
    #[serde(default)]
    pub(super) ok: bool,
    #[serde(default)]
    pub(super) file: String,
    #[serde(default)]
    pub(super) size: u64,
    #[serde(default)]
    pub(super) url: String,
    #[serde(default)]
    pub(super) error: Option<String>,
}

pub(super) struct Asset {
    pub(super) file: String,
    pub(super) size: u64,
    pub(super) url: String,
}

// ───────────────────────── 纯逻辑（可单测） ─────────────────────────

/// 剥掉历史类型后缀 `-hotfix` / `-full` / `-test`（允许带序号），并去掉前导 v。
pub fn strip_suffix(v: &str) -> String {
    let s = v.trim();
    let s = s
        .strip_prefix('v')
        .or_else(|| s.strip_prefix('V'))
        .unwrap_or(s);
    if let Some(i) = s.rfind('-') {
        let suffix = s[i + 1..].to_ascii_lowercase();
        if suffix.starts_with("hotfix") || suffix.starts_with("full") || suffix.starts_with("test") {
            return s[..i].to_string();
        }
    }
    s.to_string()
}

/// `-test` 版本绝不向用户推送。
pub fn is_test_version(v: &str) -> bool {
    let s = v.trim();
    let s = s
        .strip_prefix('v')
        .or_else(|| s.strip_prefix('V'))
        .unwrap_or(s);
    match s.rfind('-') {
        Some(i) => s[i + 1..].to_ascii_lowercase().starts_with("test"),
        None => false,
    }
}

/// 纯数字版本（缺失位按 0 处理）。
pub fn parse_version(v: &str) -> Vec<u64> {
    strip_suffix(v)
        .split('.')
        .map(|p| {
            let digits: String = p.chars().take_while(|c| c.is_ascii_digit()).collect();
            digits.parse::<u64>().unwrap_or(0)
        })
        .collect()
}

pub fn compare_versions(a: &str, b: &str) -> std::cmp::Ordering {
    let a = parse_version(a);
    let b = parse_version(b);
    let n = a.len().max(b.len());
    for i in 0..n {
        let x = *a.get(i).unwrap_or(&0);
        let y = *b.get(i).unwrap_or(&0);
        match x.cmp(&y) {
            std::cmp::Ordering::Equal => continue,
            other => return other,
        }
    }
    std::cmp::Ordering::Equal
}

pub(super) fn num_at(v: &[u64], i: usize) -> u64 {
    *v.get(i).unwrap_or(&0)
}

/// 判定更新类型：patch 位 +1 = hotfix；minor/major +1 = full；不更新/测试版 = None。
pub fn classify_update(current: &str, latest: &str) -> Option<&'static str> {
    if is_test_version(latest) {
        return None;
    }
    let l = parse_version(latest);
    let c = parse_version(current);
    if compare_versions(latest, current) != std::cmp::Ordering::Greater {
        return None;
    }
    let full = num_at(&l, 0) > num_at(&c, 0)
        || (num_at(&l, 0) == num_at(&c, 0) && num_at(&l, 1) > num_at(&c, 1));
    Some(if full { "full" } else { "hotfix" })
}

/// 结合清单声明与 patchUrl 实际可用性判定最终更新类型：
/// - 主/次版本提升始终为 `full`；
/// - 仅 patch 位提升时，若清单显式声明 `type="full"` 或未提供 `patchUrl`，降级为 `full`，
///   避免小版本全量发版误走热补丁分支报错。
pub(super) fn resolve_update_type(current: &str, manifest: &Manifest) -> Option<&'static str> {
    let inferred = classify_update(current, &manifest.raw_version())?;
    if inferred == "full" {
        return Some("full");
    }
    if manifest.update_type.trim().eq_ignore_ascii_case("full")
        || manifest.patch_url.trim().is_empty()
    {
        return Some("full");
    }
    Some("hotfix")
}

/// 补丁是否适用于当前应用版本（版本更新 + 最低版本满足 + 至少一个文件）。
pub(super) fn patch_applicable(current: &str, patch: &PatchManifest) -> bool {
    if patch.files.is_empty() || patch.version.trim().is_empty() {
        return false;
    }
    if compare_versions(&patch.version, current) != std::cmp::Ordering::Greater {
        return false;
    }
    if !patch.min_app_version.trim().is_empty()
        && compare_versions(current, &patch.min_app_version) == std::cmp::Ordering::Less
    {
        return false;
    }
    true
}

/// 只允许前端资源的相对路径；拒绝绝对路径、盘符、`..`、NUL。
pub fn sanitize_rel_path(target: &str) -> Result<String, String> {
    if target.trim().is_empty() {
        return Err("空路径".into());
    }
    if target.contains('\0') {
        return Err("路径包含 NUL".into());
    }
    let t = target.trim().replace('\\', "/");
    if t.starts_with('/') {
        return Err(format!("拒绝绝对路径: {target}"));
    }
    let bytes = t.as_bytes();
    if bytes.len() >= 2 && bytes[0].is_ascii_alphabetic() && bytes[1] == b':' {
        return Err(format!("拒绝盘符路径: {target}"));
    }
    let mut parts: Vec<&str> = Vec::new();
    for seg in t.split('/') {
        match seg {
            "" | "." => continue,
            ".." => return Err(format!("拒绝路径穿越: {target}")),
            s => parts.push(s),
        }
    }
    if parts.is_empty() {
        return Err(format!("空路径: {target}"));
    }
    Ok(parts.join("/"))
}

/// 安装包文件名只允许单段安全字符（避免 `../` 与路径分隔符）。
pub(crate) fn sanitize_file_name(name: &str) -> Result<String, String> {
    let name = name.trim();
    if name.is_empty() {
        return Err("空文件名".into());
    }
    if name.contains('/') || name.contains('\\') || name.contains("..") || name.contains('\0') {
        return Err(format!("非法文件名: {name}"));
    }
    if !name
        .chars()
        .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_' | '+'))
    {
        return Err(format!("文件名含非法字符: {name}"));
    }
    Ok(name.to_string())
}

pub(crate) fn normalize_display_version(v: &str) -> String {
    let s = v.trim();
    s.strip_prefix('v')
        .or_else(|| s.strip_prefix('V'))
        .unwrap_or(s)
        .to_string()
}

pub(super) fn version_dir_name(v: &str) -> String {
    normalize_display_version(v)
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_') {
                c
            } else {
                '_'
            }
        })
        .collect()
}

#[derive(Debug, PartialEq, Eq)]
pub(super) enum ResumeAction {
    /// 残片不存在或不可信：从头写。
    Restart,
    /// 从 `n` 字节续写。
    Append(u64),
    /// 残片长度已等于目标大小：直接收尾。
    Complete,
}

pub(super) fn resume_action(part_len: Option<u64>, total: u64) -> ResumeAction {
    match part_len {
        Some(n) if n > 0 => {
            if total > 0 && n == total {
                ResumeAction::Complete
            } else if total > 0 && n < total {
                ResumeAction::Append(n)
            } else {
                // n > total，或总大小未知 → 残片不可信
                ResumeAction::Restart
            }
        }
        _ => ResumeAction::Restart,
    }
}

pub(super) fn sha256_hex(bytes: &[u8]) -> String {
    use sha2::{Digest, Sha256};
    let mut h = Sha256::new();
    h.update(bytes);
    format!("{:x}", h.finalize())
}

pub(super) fn decode_b64(s: &str) -> Result<Vec<u8>, String> {
    use base64::Engine;
    let clean: String = s.chars().filter(|c| !c.is_whitespace()).collect();
    base64::engine::general_purpose::STANDARD
        .decode(&clean)
        .or_else(|_| base64::engine::general_purpose::STANDARD_NO_PAD.decode(&clean))
        .map_err(|e| format!("base64 解码失败: {e}"))
}

pub(super) fn url_file_name(url: &str) -> Option<String> {
    let no_query = url.split(['?', '#']).next().unwrap_or(url);
    let name = no_query.rsplit('/').next()?.trim();
    if name.is_empty() {
        None
    } else {
        let decoded = urlencoding::decode(name)
            .map(|c| c.into_owned())
            .unwrap_or_else(|_| name.to_string());
        Some(decoded)
    }
}

// ───────────────────────── 平台 / 架构映射 ─────────────────────────

/// 当前编译目标的平台标识（与镜像 worker `/app/resolve` 的 `os` 参数一致）。
pub fn target_os_slug() -> &'static str {
    os_slug_for(std::env::consts::OS)
}

/// 当前编译目标的架构标识（worker `arch` 参数：x64 / arm64）。
pub fn target_arch_slug() -> &'static str {
    arch_slug_for(std::env::consts::ARCH)
}

/// `std::env::consts::OS` → worker 的 `os` 参数（windows→win、macos→mac、linux→linux）。
pub fn os_slug_for(os: &str) -> &'static str {
    match os.trim().to_ascii_lowercase().as_str() {
        "windows" | "win" => "win",
        "macos" | "mac" | "darwin" | "osx" => "mac",
        _ => "linux",
    }
}

/// `std::env::consts::ARCH` → worker 的 `arch` 参数（x86_64→x64、aarch64→arm64）。
pub fn arch_slug_for(arch: &str) -> &'static str {
    match arch.trim().to_ascii_lowercase().as_str() {
        "aarch64" | "arm64" => "arm64",
        _ => "x64",
    }
}

/// 平台对应的安装包扩展名（小写，带点）。
pub fn platform_ext(os: &str) -> &'static str {
    match os {
        "win" => ".exe",
        "mac" => ".dmg",
        _ => ".appimage",
    }
}

/// 架构在文件名里可能出现的写法（别名）。
pub fn arch_aliases(arch: &str) -> &'static [&'static str] {
    match arch {
        "arm64" => &["arm64", "aarch64"],
        _ => &["x64", "x86_64", "amd64"],
    }
}

/// 从文件名/URL 判断架构；无法判断时返回 None。
pub fn detect_url_arch(url: &str) -> Option<&'static str> {
    let name = url_file_name(url).unwrap_or_default().to_ascii_lowercase();
    for arch in ["arm64", "x64"] {
        if arch_aliases(arch).iter().any(|a| name.contains(a)) {
            return Some(arch);
        }
    }
    None
}

/// 扩展名是否属于该平台。
pub fn ext_matches_platform(url: &str, os: &str) -> bool {
    url_file_name(url)
        .map(|n| n.to_ascii_lowercase().ends_with(platform_ext(os)))
        .unwrap_or(false)
}

/// 文件名明显属于其它架构时返回其架构（无法判断/一致时返回 None）。
pub fn arch_mismatch(url: &str, arch: &str) -> Option<&'static str> {
    match detect_url_arch(url) {
        Some(a) if a != arch => Some(a),
        _ => None,
    }
}

/// 校验下载地址是否适用于当前平台/架构（**不静默放过无法判断的情况**）。
pub fn check_asset_for_platform(url: &str, os: &str, arch: &str) -> Result<(), String> {
    if url.trim().is_empty() {
        return Err("下载地址为空".into());
    }
    if !ext_matches_platform(url, os) {
        let got = url_file_name(url)
            .and_then(|n| n.rsplit('.').next().map(|e| format!(".{}", e.to_ascii_lowercase())))
            .unwrap_or_else(|| "（无法解析）".into());
        return Err(format!(
            "安装包类型 {got} 与当前平台 {os} 不匹配（应为 {}）",
            platform_ext(os)
        ));
    }
    match detect_url_arch(url) {
        Some(a) if a == arch => Ok(()),
        Some(a) => Err(format!("安装包架构 {a} 与当前架构 {arch} 不匹配")),
        None => Err(format!(
            "无法从文件名判断安装包架构（当前 {arch}），为避免下错包已拒绝"
        )),
    }
}

/// 本平台安装包的标准命名（同时含平台与架构标识，避免覆盖错包）。
pub(super) fn platform_installer_name(version: &str, os: &str, arch: &str) -> String {
    let safe = version_dir_name(version);
    format!("AniBox_{safe}_{os}_{arch}{}", platform_ext(os))
}

/// 保证本地保存的文件名带平台/架构标识；缺标识时改用标准命名。
pub(super) fn ensure_platform_file_name(file: &str, version: &str, os: &str, arch: &str) -> String {
    let ext_ok = file.to_ascii_lowercase().ends_with(platform_ext(os));
    let arch_ok = detect_url_arch(file) == Some(arch);
    if ext_ok && arch_ok {
        file.to_string()
    } else {
        platform_installer_name(version, os, arch)
    }
}

/// 按已知命名规则构造本平台安装包候选地址：
/// 镜像 `/app/{tag}/{file}`（主址 + workers 兜底）→ GitHub Releases 直链。
pub fn candidate_asset_urls(version: &str, os: &str, arch: &str) -> Vec<String> {
    let v = normalize_display_version(version);
    if v.is_empty() {
        return Vec::new();
    }
    let tag = format!("v{v}");
    let ext = platform_ext(os);
    let files: Vec<String> = ["AniBox", "Fntv-Plus"]
        .iter()
        .map(|product| format!("{product}_{v}_{os}_{arch}{ext}"))
        .collect();
    let mut out: Vec<String> = Vec::new();
    for host in mirror_hosts() {
        for f in &files {
            out.push(format!("{host}/app/{tag}/{f}"));
        }
    }
    for f in &files {
        out.push(format!(
            "https://github.com/FNOSP/AniBox/releases/download/{tag}/{f}"
        ));
    }
    out
}

/// 依次 HEAD 探测候选地址，命中（2xx）即返回 (url, 大小)。
pub(super) async fn resolve_platform_candidates(version: &str, os: &str, arch: &str) -> Option<(String, u64)> {
    for url in candidate_asset_urls(version, os, arch) {
        let resp = client()
            .head(&url)
            .timeout(std::time::Duration::from_secs(6))
            .send()
            .await;
        match resp {
            Ok(r) if r.status().is_success() => {
                let size = r.content_length().unwrap_or(0);
                trace(&format!("[update] 本平台候选安装包命中: {url}（{size}B）"));
                return Some((url, size));
            }
            Ok(r) => trace(&format!("[update] 候选安装包不可用（HTTP {}）: {url}", r.status())),
            Err(e) => trace(&format!("[update] 候选安装包探测失败（{e}）: {url}")),
        }
    }
    None
}

/// 根据已知下载 URL、版本和文件名，展开「自建镜像 + Workers 镜像 + GitHub 直连」候选线路列表。
pub(super) fn expand_download_source_candidates(
    primary_url: &str,
    version: &str,
    raw_file_name: &str,
) -> Vec<(String, String)> {
    let mut out: Vec<(String, String)> = Vec::new();
    let mut seen = std::collections::HashSet::<String>::new();
    let mut push_unique = |label: String, url: String| {
        let trimmed = url.trim().to_string();
        if !trimmed.is_empty() && seen.insert(trimmed.clone()) {
            out.push((label, trimmed));
        }
    };

    let v = normalize_display_version(version);
    let file_name = if raw_file_name.trim().is_empty() {
        url_file_name(primary_url).unwrap_or_default()
    } else {
        raw_file_name.trim().to_string()
    };

    if !v.is_empty() && !file_name.is_empty() {
        let tag = format!("v{v}");
        for (idx, host) in mirror_hosts().into_iter().enumerate() {
            let label = if idx == 0 {
                "自建镜像".to_string()
            } else {
                format!("镜像备用 {}", idx + 1)
            };
            push_unique(label, format!("{host}/app/{tag}/{file_name}"));
        }
        push_unique(
            "GitHub 直连".to_string(),
            format!("https://github.com/FNOSP/AniBox/releases/download/{tag}/{file_name}"),
        );
    }

    push_unique("默认线路".to_string(), primary_url.to_string());
    out
}

pub(super) async fn probe_single_download_source(label: String, url: String) -> Option<(String, String, u64)> {
    let probe_timeout = std::time::Duration::from_secs(4);
    let start = std::time::Instant::now();
    let head_res = client().head(&url).timeout(probe_timeout).send().await;
    match head_res {
        Ok(resp) if resp.status().is_success() => {
            let ct = resp
                .headers()
                .get(reqwest::header::CONTENT_TYPE)
                .and_then(|v| v.to_str().ok())
                .unwrap_or("")
                .to_ascii_lowercase();
            if !ct.contains("text/html") {
                let ms = start.elapsed().as_millis().max(1) as u64;
                return Some((label, url, ms));
            }
            return None;
        }
        Ok(resp)
            if resp.status() == reqwest::StatusCode::METHOD_NOT_ALLOWED
                || resp.status() == reqwest::StatusCode::NOT_IMPLEMENTED => {}
        _ => return None,
    }

    // HEAD 不支持时回退轻量 Range GET 探测首字节
    let range_start = std::time::Instant::now();
    let get_res = client()
        .get(&url)
        .header("Range", "bytes=0-0")
        .timeout(probe_timeout)
        .send()
        .await;
    if let Ok(resp) = get_res {
        let status = resp.status();
        let ct = resp
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("")
            .to_ascii_lowercase();
        if (status.is_success() || status == reqwest::StatusCode::PARTIAL_CONTENT)
            && !ct.contains("text/html")
        {
            let ms = range_start.elapsed().as_millis().max(1) as u64;
            return Some((label, url, ms));
        }
    }
    None
}

/// 并发测速所有候选下载源，按响应延迟从快到慢排序返回；若全失败则按原候选列表兜底。
pub(super) async fn select_fastest_download_sources(
    candidates: Vec<(String, String)>,
) -> Vec<(String, String, Option<u64>)> {
    if candidates.len() <= 1 {
        return candidates
            .into_iter()
            .map(|(label, url)| (label, url, None))
            .collect();
    }

    let mut set = tokio::task::JoinSet::new();
    for (label, url) in candidates.clone() {
        set.spawn(async move { probe_single_download_source(label, url).await });
    }

    let mut ok_list: Vec<(String, String, u64)> = Vec::new();
    while let Some(res) = set.join_next().await {
        if let Ok(Some(hit)) = res {
            ok_list.push(hit);
        }
    }

    if ok_list.is_empty() {
        trace("[update] 并发测速未命中可用响应，回退默认顺序尝试下载");
        return candidates
            .into_iter()
            .map(|(label, url)| (label, url, None))
            .collect();
    }

    ok_list.sort_by_key(|(_, _, ms)| *ms);
    let summary = ok_list
        .iter()
        .map(|(label, _, ms)| format!("{label} {ms}ms"))
        .collect::<Vec<_>>()
        .join(" / ");
    trace(&format!(
        "[update] 下载源并发测速: {summary} → 自动选择「{}」",
        ok_list[0].0
    ));
    ok_list
        .into_iter()
        .map(|(label, url, ms)| (label, url, Some(ms)))
        .collect()
}

