//! 更新清单与安装包元数据拉取（CNB / 自建镜像 / 官网 API / 原生 GitHub，复用连接池）。

use super::version::*;
use crate::libmpv::trace;
use serde::Deserialize;
use std::sync::OnceLock;
use tauri::AppHandle;

// ───────────────────────── HTTP 客户端 ─────────────────────────

pub(super) fn client() -> reqwest::Client {
    static C: OnceLock<reqwest::Client> = OnceLock::new();
    C.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent(format!("AniBox/{}", env!("CARGO_PKG_VERSION")))
            .connect_timeout(std::time::Duration::from_secs(10))
            // 大文件用“读超时”（空闲 60s 才断），不要用总时长超时
            .read_timeout(std::time::Duration::from_secs(60))
            .pool_idle_timeout(std::time::Duration::from_secs(60))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
    .clone()
}

/// 更新源标识（用于日志与下载回退说明；顺序即优先级）。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(super) enum ManifestSource {
    OfficialCnb,
    Mirror,
    GitHub,
    Custom,
}

impl ManifestSource {
    pub(super) fn label(self) -> &'static str {
        match self {
            ManifestSource::OfficialCnb => "腾讯 CNB",
            ManifestSource::Mirror => "自建镜像",
            ManifestSource::GitHub => "原生 GitHub",
            ManifestSource::Custom => "自定义清单",
        }
    }
}

/// 有序候选源：腾讯 CNB → 自建镜像（主址 + workers 兜底）→ 原生 GitHub。
/// `FNTV_UPDATE_MANIFEST` 设置时只走该地址（本地调试 / 测试用）。
pub(super) fn manifest_candidates() -> Vec<(ManifestSource, String)> {
    if let Ok(u) = std::env::var("FNTV_UPDATE_MANIFEST") {
        let u = u.trim().to_string();
        if !u.is_empty() {
            return vec![(ManifestSource::Custom, u)];
        }
    }
    let mut out: Vec<(ManifestSource, String)> = Vec::new();
    out.push((ManifestSource::OfficialCnb, CNB_DESKTOP_MANIFEST_URL.to_string()));
    for host in mirror_hosts() {
        out.push((ManifestSource::Mirror, format!("{host}{MIRROR_VERSION_PATH}")));
    }
    out.push((ManifestSource::GitHub, NATIVE_MANIFEST_URL.to_string()));
    out
}

pub(super) fn mirror_hosts_with_secret(custom_env: Option<String>, has_secret: bool) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    if let Some(h) = custom_env {
        let h = h.trim().trim_end_matches('/').to_string();
        if !h.is_empty() {
            out.push(h);
        }
    }
    // 仅持有官方 GitHub 镜像密钥时才纳入自建镜像；无密钥（fork 构建）跳过自建镜像直走 CNB / GitHub 官方源
    if has_secret {
        for d in DEFAULT_MIRRORS {
            if !out.iter().any(|x| x == d) {
                out.push(d.to_string());
            }
        }
    }
    out
}

pub(super) fn mirror_hosts() -> Vec<String> {
    mirror_hosts_with_secret(std::env::var("FNTV_GH_MIRROR").ok(), crate::mirror_sign::has_gh_secret())
}

/// 镜像 `/version` 走签名轨；未配置 `FNTV_GH_SECRET` 时跳过自建镜像直走官方源。
pub(super) fn gh_secret() -> Option<crate::secret_vault::ZeroizingSecret> {
    crate::mirror_sign::gh_secret()
}

pub(super) fn manifest_request(source: ManifestSource, url: &str) -> reqwest::RequestBuilder {
    let mut req = client()
        .get(url)
        .header("Cache-Control", "no-cache")
        .timeout(MANIFEST_TIMEOUT);
    if source == ManifestSource::Mirror {
        if let Some(secret) = gh_secret() {
            req = crate::mirror_sign::apply_auth(req, &secret, "GET", MIRROR_VERSION_PATH, "");
        }
    }
    req
}

pub(super) async fn fetch_manifest_at(source: ManifestSource, url: &str) -> Result<Manifest, String> {
    let resp = manifest_request(source, url)
        .send()
        .await
        .map_err(|e| format!("请求失败: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("HTTP {}", resp.status()));
    }
    let text = resp.text().await.map_err(|e| format!("读取失败: {e}"))?;
    let m: Manifest =
        serde_json::from_str(&text).map_err(|e| format!("JSON 解析失败: {e}"))?;
    if m.raw_version().trim().is_empty() {
        return Err("清单缺少版本号".into());
    }
    Ok(m)
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct OfficialDesktopNode {
    #[serde(default)]
    pub(super) tag: String,
    #[serde(default)]
    pub(super) version: String,
    #[serde(default)]
    pub(super) date: String,
    #[serde(default)]
    pub(super) published_at: String,
    #[serde(default)]
    pub(super) file: String,
    #[serde(default)]
    pub(super) url: String,
    #[serde(default)]
    pub(super) cnb_url: String,
    #[serde(default)]
    pub(super) notes: String,
    #[serde(default)]
    pub(super) size: u64,
}

#[derive(Deserialize)]
pub(super) struct OfficialAppVersionResp {
    #[serde(default)]
    pub(super) ok: bool,
    pub(super) desktop: Option<OfficialDesktopNode>,
}

/// 从官网 `/api/app-version` 获取桌面端最新版本与腾讯 CNB 国内满速直链。
pub(super) async fn fetch_official_desktop_node() -> Result<OfficialDesktopNode, String> {
    let resp = client()
        .get(OFFICIAL_APP_VERSION_API)
        .header("Cache-Control", "no-cache")
        .timeout(MANIFEST_TIMEOUT)
        .send()
        .await
        .map_err(|e| format!("官网版本接口请求失败: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("官网版本接口 HTTP {}", resp.status()));
    }
    let body: OfficialAppVersionResp = resp
        .json()
        .await
        .map_err(|e| format!("官网版本接口 JSON 解析失败: {e}"))?;
    if !body.ok {
        return Err("官网版本接口返回 ok=false".into());
    }
    let node = body.desktop.ok_or_else(|| "官网版本接口缺少 desktop 节点".to_string())?;
    if node.version.trim().is_empty() && node.tag.trim().is_empty() {
        return Err("官网 desktop 节点缺少版本号".into());
    }
    Ok(node)
}

/// 优先通过官网 API 解析腾讯 CNB 国内满速安装包直链（严格校验当前 OS 与架构，避免跨平台误下）。
pub(super) async fn resolve_asset_from_official_api(version: &str) -> Result<Asset, String> {
    let node = fetch_official_desktop_node().await?;
    let remote_ver = normalize_display_version(if node.version.trim().is_empty() {
        &node.tag
    } else {
        &node.version
    });
    let target_ver = normalize_display_version(version);
    if !target_ver.is_empty()
        && !remote_ver.is_empty()
        && compare_versions(&remote_ver, &target_ver) == std::cmp::Ordering::Less
    {
        return Err(format!(
            "官网 desktop 版本（{remote_ver}）低于目标版本（{target_ver}）"
        ));
    }
    let dl_url = if !node.cnb_url.trim().is_empty() {
        node.cnb_url.trim().to_string()
    } else {
        node.url.trim().to_string()
    };
    if dl_url.is_empty() {
        return Err("官网 desktop 节点缺少下载地址".into());
    }
    let os = target_os_slug();
    let arch = target_arch_slug();
    check_asset_for_platform(&dl_url, os, arch)?;
    let file = if !node.file.trim().is_empty() {
        node.file.trim().to_string()
    } else {
        url_file_name(&dl_url).unwrap_or_else(|| platform_installer_name(version, os, arch))
    };
    if let Some(other) = arch_mismatch(&file, arch) {
        return Err(format!(
            "官网返回安装包架构 {other} 与当前 {arch} 不匹配（{file}）"
        ));
    }
    Ok(Asset {
        url: dl_url,
        file,
        size: node.size,
    })
}

/// 依次尝试更新源清单：腾讯 CNB → 自建镜像 → 原生 GitHub（命中即停）。
/// - `FNTV_UPDATE_MANIFEST` 设置时只走自定义清单；
/// - 当三个清单源均失败时，额外尝试官网 `/api/app-version` 兜底。
pub(super) async fn fetch_manifest_ordered() -> Result<(Manifest, ManifestSource), String> {
    let custom_override = std::env::var("FNTV_UPDATE_MANIFEST")
        .ok()
        .map(|s| !s.trim().is_empty())
        .unwrap_or(false);

    let mut errors: Vec<String> = Vec::new();
    for (source, url) in manifest_candidates() {
        match fetch_manifest_at(source, &url).await {
            Ok(m) => {
                trace(&format!(
                    "[update] 使用更新源: {}（{}）→ 版本 {}",
                    source.label(),
                    url,
                    m.raw_version()
                ));
                return Ok((m, source));
            }
            Err(e) => {
                trace(&format!(
                    "[update] 更新源 {} 不可用（{}）: {e}",
                    source.label(),
                    url
                ));
                errors.push(format!("{}: {e}", source.label()));
            }
        }
    }

    if !custom_override {
        match fetch_official_desktop_node().await {
            Ok(node) => {
                let off_ver = normalize_display_version(if node.version.trim().is_empty() {
                    &node.tag
                } else {
                    &node.version
                });
                let off_url = if !node.cnb_url.trim().is_empty() {
                    node.cnb_url.trim().to_string()
                } else {
                    node.url.trim().to_string()
                };
                let off_pub = if !node.published_at.trim().is_empty() {
                    node.published_at.trim().to_string()
                } else {
                    node.date.trim().to_string()
                };
                let mut m: Manifest = serde_json::from_str("{}").unwrap_or_else(|_| unreachable!());
                m.version = off_ver.clone();
                m.tag_name = if node.tag.trim().is_empty() {
                    format!("v{off_ver}")
                } else {
                    node.tag.trim().to_string()
                };
                m.download_url = off_url;
                m.date = off_pub;
                m.notes = node.notes;
                m.html_url = "https://690075.xyz".to_string();
                trace(&format!(
                    "[update] 使用官网兜底源 (CNB) → 版本 {}",
                    m.version
                ));
                return Ok((m, ManifestSource::OfficialCnb));
            }
            Err(e) => {
                trace(&format!("[update] 官网兜底源暂不可用: {e}"));
                errors.push(format!("官网 (CNB): {e}"));
            }
        }
    }

    Err(format!("所有更新源均失败（{}）", errors.join("；")))
}

/// 兼容旧调用点：只要清单，不要源标识。
pub(super) async fn fetch_manifest() -> Result<Manifest, String> {
    fetch_manifest_ordered().await.map(|(m, _)| m)
}

pub(super) async fn resolve_asset(host: &str, version: &str) -> Result<Asset, String> {
    let v = normalize_display_version(version);
    let tag = format!("v{v}");
    // worker 的 os 参数只接受 win|mac|linux|fnos，arch 接受 x64|arm64（含别名）
    let os = target_os_slug();
    let arch = target_arch_slug();
    let path_with_query = format!(
        "/app/resolve?os={}&arch={}&tag={}",
        urlencoding::encode(os),
        urlencoding::encode(arch),
        urlencoding::encode(&tag)
    );
    let url = format!("{host}{path_with_query}");
    let mut rb = client()
        .get(&url)
        .timeout(std::time::Duration::from_secs(12));
    if crate::mirror_sign::is_own_service_url(&url) {
        if let Some(secret) = gh_secret() {
            rb = crate::mirror_sign::apply_auth(rb, &secret, "GET", &path_with_query, "");
        }
    }
    let resp = rb
        .send()
        .await
        .map_err(|e| format!("{host} 解析失败: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("{host} 解析 HTTP {}", resp.status()));
    }
    let d: ResolveResp = resp
        .json()
        .await
        .map_err(|e| format!("{host} 解析响应非法: {e}"))?;
    if !d.ok || d.url.trim().is_empty() || d.file.trim().is_empty() {
        return Err(format!(
            "{host} 解析失败: {}",
            d.error.unwrap_or_else(|| "缺少 url/file".into())
        ));
    }
    // 防御：worker 若返回了明显属于其它架构的包（如 arm64 机器拿到 x64 包），拒绝而不是静默下载
    if let Some(other) = arch_mismatch(&d.file, arch) {
        return Err(format!(
            "{host} 返回的安装包架构 {other} 与当前 {arch} 不匹配（{}）",
            d.file
        ));
    }
    Ok(Asset {
        file: d.file,
        size: d.size,
        url: d.url,
    })
}

pub(super) fn speed_bps(delta: u64, elapsed: std::time::Duration) -> u64 {
    let secs = elapsed.as_secs_f64();
    if secs > 0.05 {
        (delta as f64 / secs) as u64
    } else {
        0
    }
}

pub(super) async fn fetch_patch(url: &str) -> Result<PatchManifest, String> {
    fetch_patch_with_progress(None, url).await
}

/// 下载补丁清单；`app` 有值时推送 `patch-progress`（百分比 + 速度）。
pub(super) async fn fetch_patch_with_progress(
    app: Option<&AppHandle>,
    url: &str,
) -> Result<PatchManifest, String> {
    let mut resp = client()
        .get(url)
        .header("Cache-Control", "no-cache")
        .timeout(std::time::Duration::from_secs(20))
        .send()
        .await
        .map_err(|e| format!("补丁清单请求失败: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("补丁清单 HTTP {}", resp.status()));
    }
    let total = resp.content_length().unwrap_or(0);
    let mut bytes: Vec<u8> = Vec::new();
    let mut last_emit = tokio::time::Instant::now();
    let mut last_len = 0usize;
    loop {
        let chunk = match resp.chunk().await {
            Ok(Some(c)) => c,
            Ok(None) => break,
            Err(e) => return Err(format!("读取补丁清单失败: {e}")),
        };
        if chunk.is_empty() {
            continue;
        }
        bytes.extend_from_slice(&chunk);
        if bytes.len() > MAX_PATCH_JSON_BYTES {
            return Err("补丁清单过大".into());
        }
        if last_emit.elapsed() >= std::time::Duration::from_millis(150) {
            if let Some(app) = app {
                let delta = (bytes.len() - last_len) as u64;
                let speed = speed_bps(delta, last_emit.elapsed());
                emit_progress(
                    app,
                    PROGRESS_EVENT_PATCH,
                    "downloading",
                    bytes.len() as u64,
                    total,
                    speed,
                    "正在下载补丁…",
                );
            }
            last_emit = tokio::time::Instant::now();
            last_len = bytes.len();
        }
    }
    if let Some(app) = app {
        emit_progress(
            app,
            PROGRESS_EVENT_PATCH,
            "downloading",
            bytes.len() as u64,
            if total > 0 { total } else { bytes.len() as u64 },
            0,
            "补丁下载完成",
        );
    }
    serde_json::from_slice::<PatchManifest>(&bytes).map_err(|e| format!("补丁清单解析失败: {e}"))
}

