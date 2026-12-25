//! AniBox NAS 增强服务客户端（ABK1_ 授权码协议）。
//!
//! 对接部署在用户飞牛 NAS 上的 AniBox FPK（v1.5.60+）`/api/v1/**` 接口：
//!   · 协议：ABK1_ 授权码 → HKDF-SHA256 派生签名密钥 → HMAC-SHA256 请求签名（X-Anibox-Auth）
//!   · 能力：设备激活/版本探测、NAS 本地智能片头片尾分析与查询、一键接入内置 danmu_api 弹幕源

use base64::Engine as _;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

fn runtime_nas_config() -> &'static Mutex<Option<crate::config::Config>> {
    static CFG: OnceLock<Mutex<Option<crate::config::Config>>> = OnceLock::new();
    CFG.get_or_init(|| Mutex::new(None))
}

/// 缓存最新 NAS 增强服务配置，供 127.0.0.1:22347 本地服务（mpv smart_skip）直接读取。
pub fn cache_runtime_config(cfg: &crate::config::Config) {
    if let Ok(mut g) = runtime_nas_config().lock() {
        *g = Some(cfg.clone());
    }
}

pub fn get_cached_runtime_config() -> Option<crate::config::Config> {
    runtime_nas_config().lock().ok().and_then(|g| g.clone())
}

const ABK1_PREFIX: &str = "ABK1_";
const ABK1_HKDF_SALT: &[u8] = b"anibox";
const ABK1_SIGN_KEY_INFO: &[u8] = b"anibox_sign_v1";

// ───────────────────────── RFC 2104 HMAC-SHA256 & RFC 5869 HKDF-SHA256 ─────────────────────────

fn hmac_sha256(key: &[u8], msg: &[u8]) -> [u8; 32] {
    const BLOCK_SIZE: usize = 64;
    let mut k = [0u8; BLOCK_SIZE];
    if key.len() > BLOCK_SIZE {
        let digest = Sha256::digest(key);
        k[..32].copy_from_slice(&digest);
    } else {
        k[..key.len()].copy_from_slice(key);
    }
    let mut ipad = [0x36u8; BLOCK_SIZE];
    let mut opad = [0x5cu8; BLOCK_SIZE];
    for i in 0..BLOCK_SIZE {
        ipad[i] ^= k[i];
        opad[i] ^= k[i];
    }
    let mut inner = Sha256::new();
    inner.update(ipad);
    inner.update(msg);
    let inner_hash = inner.finalize();

    let mut outer = Sha256::new();
    outer.update(opad);
    outer.update(inner_hash);
    outer.finalize().into()
}

fn hkdf_sha256(ikm: &[u8], salt: &[u8], info: &[u8], len: usize) -> Vec<u8> {
    let prk = hmac_sha256(salt, ikm);
    let mut out = Vec::with_capacity(len);
    let mut prev: Vec<u8> = Vec::new();
    let mut counter: u8 = 1;
    while out.len() < len {
        let mut data = Vec::with_capacity(prev.len() + info.len() + 1);
        data.extend_from_slice(&prev);
        data.extend_from_slice(info);
        data.push(counter);
        let block = hmac_sha256(&prk, &data);
        prev = block.to_vec();
        out.extend_from_slice(&block);
        counter = counter.wrapping_add(1);
    }
    out.truncate(len);
    out
}

fn hex_lower(bytes: &[u8]) -> String {
    const LUT: &[u8; 16] = b"0123456789abcdef";
    let mut s = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        s.push(LUT[(b >> 4) as usize] as char);
        s.push(LUT[(b & 0x0f) as usize] as char);
    }
    s
}

pub struct ParsedAbk1 {
    pub key_id_hex: String,
    pub sign_key: Vec<u8>,
}

pub fn parse_abk1(code: &str) -> Result<ParsedAbk1, String> {
    let trimmed = code.trim();
    let Some(encoded) = trimmed.strip_prefix(ABK1_PREFIX) else {
        return Err("授权码格式无效（应以 ABK1_ 开头）".into());
    };
    let secret = base64::engine::general_purpose::URL_SAFE_NO_PAD
        .decode(encoded)
        .map_err(|_| "授权码 Base64URL 解码失败".to_string())?;
    if secret.len() != 32 {
        return Err("授权码长度无效".into());
    }
    let key_id_hex = hex_lower(&Sha256::digest(trimmed.as_bytes()));
    let sign_key = hkdf_sha256(&secret, ABK1_HKDF_SALT, ABK1_SIGN_KEY_INFO, 32);
    Ok(ParsedAbk1 {
        key_id_hex,
        sign_key,
    })
}

pub fn build_data_md5(query: Option<&BTreeMap<String, String>>, body: Option<&[u8]>) -> String {
    if let Some(b) = body {
        if !b.is_empty() {
            return format!("{:x}", md5::compute(b));
        }
    }
    if let Some(q) = query {
        if !q.is_empty() {
            let joined = q
                .iter()
                .map(|(k, v)| format!("{k}={v}"))
                .collect::<Vec<_>>()
                .join("&");
            return format!("{:x}", md5::compute(joined.as_bytes()));
        }
    }
    format!("{:x}", md5::compute(b""))
}

pub fn sign_abk1(
    code: &str,
    method: &str,
    path: &str,
    instance_id: &str,
    ts: &str,
    nonce: &str,
    query: Option<&BTreeMap<String, String>>,
    body: Option<&[u8]>,
) -> Result<String, String> {
    let parsed = parse_abk1(code)?;
    let data_md5 = build_data_md5(query, body);
    let msg = format!(
        "ABK1_{}_{}_{}_{}_{}_{}",
        method.to_uppercase(),
        path,
        ts,
        nonce,
        data_md5,
        instance_id
    );
    let sig = hex_lower(&hmac_sha256(&parsed.sign_key, msg.as_bytes()));
    Ok(format!(
        "keyid={}&ts={}&nonce={}&sig={}",
        parsed.key_id_hex, ts, nonce, sig
    ))
}

pub fn generate_instance_id() -> String {
    let host = std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .unwrap_or_else(|_| "desktop".into());
    let clean_host: String = host
        .to_lowercase()
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-')
        .take(16)
        .collect();
    let suffix: [u8; 3] = rand::random();
    let os_tag = if cfg!(target_os = "windows") {
        "windows"
    } else if cfg!(target_os = "macos") {
        "macos"
    } else {
        "linux"
    };
    format!(
        "{}-{}-anibox-{}",
        os_tag,
        if clean_host.is_empty() {
            "pc"
        } else {
            &clean_host
        },
        hex_lower(&suffix)
    )
}

pub(crate) fn normalize_base_url(raw: &str) -> String {
    let s = raw.trim().trim_end_matches('/');
    if s.is_empty() {
        return String::new();
    }
    if s.starts_with("http://") || s.starts_with("https://") {
        s.to_string()
    } else {
        format!("http://{s}")
    }
}

/// 当开启 NAS 增强服务且启用内置弹幕联动时，生成可直接对接的弹幕源地址。
pub fn effective_nas_danmu_base(cfg: &crate::config::Config) -> Option<String> {
    if !cfg.nas_service_enabled || !cfg.nas_service_use_danmu {
        return None;
    }
    let base = normalize_base_url(&cfg.nas_service_url);
    if base.is_empty() {
        return None;
    }
    Some(format!("{base}/danmu-api"))
}

// ───────────────────────── 数据模型 ─────────────────────────

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct NasServiceConfigView {
    pub enabled: bool,
    pub server_url: String,
    pub auth_code_set: bool,
    pub auth_code_masked: String,
    pub instance_id: String,
    pub use_danmu: bool,
    pub use_iptv: bool,
    pub use_duanju: bool,
    pub use_skip: bool,
    pub auto_skip_intro: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct NasServiceActivateResult {
    pub ok: bool,
    pub server_version: String,
    pub smart_skip: bool,
    pub danmu_api: bool,
    pub iptv: bool,
    pub iptv_version: String,
    pub iptv_endpoint: String,
    pub iptv_epg_endpoint: String,
    pub duanju: bool,
    pub duanju_version: String,
    pub duanju_endpoint: String,
    pub ffmpeg: bool,
    pub instance_id: String,
    pub message: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct NasSmartSkipSegment {
    #[serde(default)]
    pub episode_guid: String,
    #[serde(default)]
    pub season_guid: String,
    #[serde(default)]
    pub found: bool,
    #[serde(default)]
    pub intro_start: f64,
    #[serde(default)]
    pub intro_end: f64,
    #[serde(default)]
    pub credits_start: f64,
    #[serde(default)]
    pub credits_end: f64,
    #[serde(default)]
    pub duration: f64,
    #[serde(default)]
    pub confidence: f64,
    #[serde(default)]
    pub source: String,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct NasAnalyzeEpisodeInput {
    pub guid: String,
    pub file_path: String,
    pub episode_number: i32,
    pub duration: f64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct NasAnalysisTaskStatus {
    #[serde(default)]
    pub guid: String,
    #[serde(default, rename = "type")]
    pub task_type: String,
    #[serde(default)]
    pub status: String,
    #[serde(default)]
    pub progress: i32,
    #[serde(default)]
    pub total: i32,
    #[serde(default)]
    pub completed: i32,
    #[serde(default)]
    pub message: String,
}

#[derive(Deserialize)]
struct ApiEnvelope<T> {
    code: i32,
    #[serde(default)]
    msg: String,
    data: Option<T>,
}

// ───────────────────────── HTTP 签名请求核心 ─────────────────────────

/// 局域网 NAS 服务复用 HTTP 客户端（无系统代理、允许自签证书）；超时由各请求通过 `.timeout(...)` 指定。
pub(crate) fn shared_http_client() -> Result<&'static reqwest::Client, String> {
    static C: std::sync::OnceLock<reqwest::Client> = std::sync::OnceLock::new();
    if let Some(c) = C.get() {
        return Ok(c);
    }
    let built = reqwest::Client::builder()
        .danger_accept_invalid_certs(true)
        .no_proxy()
        .pool_idle_timeout(Duration::from_secs(60))
        .build()
        .map_err(|e| format!("构造 HTTP 客户端失败: {e}"))?;
    let _ = C.set(built);
    C.get().ok_or_else(|| "NAS HTTP 客户端未初始化".to_string())
}

pub(crate) async fn signed_request<T: for<'de> Deserialize<'de>>(
    server_url: &str,
    auth_code: &str,
    instance_id: &str,
    method: &str,
    path: &str,
    query: Option<&BTreeMap<String, String>>,
    body_json: Option<&serde_json::Value>,
    timeout: Duration,
) -> Result<T, String> {
    let base = normalize_base_url(server_url);
    if base.is_empty() {
        return Err("请先填写 AniBox NAS 服务地址".into());
    }
    let body_bytes = body_json
        .map(|v| serde_json::to_vec(v).map_err(|e| e.to_string()))
        .transpose()?;

    let ts = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis().to_string())
        .unwrap_or_else(|_| "0".into());
    let nonce_bytes: [u8; 8] = rand::random();
    let nonce = hex_lower(&nonce_bytes);
    let auth_header = sign_abk1(
        auth_code,
        method,
        path,
        instance_id,
        &ts,
        &nonce,
        query,
        body_bytes.as_deref(),
    )?;

    let mut full_url = format!("{base}{path}");
    if let Some(q) = query {
        if !q.is_empty() {
            let qs = q
                .iter()
                .map(|(k, v)| format!("{}={}", urlencoding::encode(k), urlencoding::encode(v)))
                .collect::<Vec<_>>()
                .join("&");
            full_url.push('?');
            full_url.push_str(&qs);
        }
    }

    let client = shared_http_client()?;
    let mut req = match method.to_uppercase().as_str() {
        "POST" => client.post(&full_url),
        _ => client.get(&full_url),
    }
    .timeout(timeout);
    req = req
        .header("X-Anibox-Auth", auth_header)
        .header("X-Anibox-Instance-Id", instance_id);
    if let Some(b) = body_bytes {
        req = req
            .header("Content-Type", "application/json; charset=utf-8")
            .body(b);
    }

    let resp = req
        .send()
        .await
        .map_err(|e| format!("连接 NAS 增强服务失败: {e}"))?;
    let status = resp.status();
    let text = resp
        .text()
        .await
        .map_err(|e| format!("读取响应失败: {e}"))?;

    let env: ApiEnvelope<T> = serde_json::from_str(&text)
        .map_err(|_| format!("服务端响应解析失败（HTTP {}）", status.as_u16()))?;
    if !status.is_success() || env.code != 0 {
        let msg = if env.msg.is_empty() {
            format!("HTTP {}", status.as_u16())
        } else {
            env.msg
        };
        return Err(msg);
    }
    env.data.ok_or_else(|| "服务端返回空数据".into())
}

pub fn mask_auth_code(code: &str) -> String {
    let s = code.trim();
    if s.is_empty() {
        return String::new();
    }
    let chars: Vec<char> = s.chars().collect();
    if chars.len() <= 14 {
        return "••••••••".into();
    }
    let head: String = chars[..9].iter().collect();
    let tail: String = chars[chars.len() - 6..].iter().collect();
    format!("{head}••••••••••••{tail}")
}

/// 激活设备并探测服务端能力（版本、智能跳过、内置弹幕）。
pub async fn activate_and_probe(
    server_url: &str,
    auth_code: &str,
    instance_id: &str,
    client_version: &str,
) -> Result<NasServiceActivateResult, String> {
    let label = std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .unwrap_or_else(|_| "AniBox Desktop".into());
    let platform = if cfg!(target_os = "windows") {
        "windows"
    } else if cfg!(target_os = "macos") {
        "macos"
    } else {
        "linux"
    };

    let act_body = serde_json::json!({
        "instanceId": instance_id,
        "instanceLabel": label,
        "clientVersion": client_version,
        "platform": platform,
    });
    let _: serde_json::Value = signed_request(
        server_url,
        auth_code,
        instance_id,
        "POST",
        "/api/v1/client/activate",
        None,
        Some(&act_body),
        Duration::from_secs(10),
    )
    .await?;

    #[derive(Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct VersionData {
        #[serde(default)]
        version: String,
        #[serde(default)]
        smart_skip: bool,
        #[serde(default)]
        danmu_api: bool,
        #[serde(default)]
        iptv: bool,
        #[serde(default)]
        iptv_version: String,
        #[serde(default)]
        iptv_endpoint: String,
        #[serde(default)]
        iptv_epg_endpoint: String,
        #[serde(default)]
        duanju: bool,
        #[serde(default)]
        duanju_version: String,
        #[serde(default)]
        duanju_endpoint: String,
        #[serde(default)]
        ffmpeg: bool,
    }
    let ver: VersionData = signed_request(
        server_url,
        auth_code,
        instance_id,
        "GET",
        "/api/v1/server/version",
        None,
        None,
        Duration::from_secs(8),
    )
    .await?;

    Ok(NasServiceActivateResult {
        ok: true,
        server_version: ver.version,
        smart_skip: ver.smart_skip,
        danmu_api: ver.danmu_api,
        iptv: ver.iptv,
        iptv_version: ver.iptv_version,
        iptv_endpoint: if ver.iptv_endpoint.trim().is_empty() {
            "/iptv/interface.m3u".into()
        } else {
            ver.iptv_endpoint
        },
        iptv_epg_endpoint: if ver.iptv_epg_endpoint.trim().is_empty() {
            "/iptv/playback.xml".into()
        } else {
            ver.iptv_epg_endpoint
        },
        duanju: ver.duanju,
        duanju_version: ver.duanju_version,
        duanju_endpoint: if ver.duanju_endpoint.trim().is_empty() {
            "/api/v1/duanju".into()
        } else {
            ver.duanju_endpoint
        },
        ffmpeg: ver.ffmpeg,
        instance_id: instance_id.to_string(),
        message: "连接并激活成功".into(),
    })
}

/// 快速拉取单集片头片尾分段（起播阶段使用，短超时不拖慢起播）。
pub async fn fetch_segments_quick(
    cfg: &crate::config::Config,
    episode_guid: &str,
) -> Option<NasSmartSkipSegment> {
    if !cfg.nas_service_enabled || !cfg.nas_service_use_skip {
        return None;
    }
    let url = cfg.nas_service_url.trim();
    let code = cfg.nas_service_auth_code.trim();
    let ep = episode_guid.trim();
    if url.is_empty() || code.is_empty() || ep.is_empty() {
        return None;
    }
    let inst = if cfg.nas_service_instance_id.trim().is_empty() {
        generate_instance_id()
    } else {
        cfg.nas_service_instance_id.clone()
    };
    let mut q = BTreeMap::new();
    q.insert("episodeGuid".into(), ep.into());
    match signed_request::<NasSmartSkipSegment>(
        url,
        code,
        &inst,
        "GET",
        "/api/v1/analysis/segments",
        Some(&q),
        None,
        Duration::from_millis(3500),
    )
    .await
    {
        Ok(seg) if seg.found && (seg.intro_end > seg.intro_start || seg.credits_start > 0.0) => {
            Some(seg)
        }
        _ => None,
    }
}

/// 将 mpv 播放器内手动打点同步写回 NAS smart-skip 服务端（供三端共享）。
pub async fn update_segment_quick(
    cfg: &crate::config::Config,
    episode_guid: &str,
    intro_start: f64,
    intro_end: f64,
    credits_start: f64,
    credits_end: f64,
) -> bool {
    if !cfg.nas_service_enabled || !cfg.nas_service_use_skip {
        return false;
    }
    let url = cfg.nas_service_url.trim();
    let code = cfg.nas_service_auth_code.trim();
    let ep = episode_guid.trim();
    if url.is_empty() || code.is_empty() || ep.is_empty() {
        return false;
    }
    let inst = if cfg.nas_service_instance_id.trim().is_empty() {
        generate_instance_id()
    } else {
        cfg.nas_service_instance_id.clone()
    };
    let body = serde_json::json!({
        "episodeGuid": ep,
        "introStart": intro_start.max(0.0),
        "introEnd": intro_end.max(0.0),
        "creditsStart": credits_start.max(0.0),
        "creditsEnd": credits_end.max(0.0),
        "applyToSeason": false,
    });
    signed_request::<serde_json::Value>(
        url,
        code,
        &inst,
        "POST",
        "/api/v1/analysis/segment/update",
        None,
        Some(&body),
        Duration::from_millis(4000),
    )
    .await
    .is_ok()
}

/// 提交整季本地分析任务到 NAS。
pub async fn submit_season_analysis(
    cfg: &crate::config::Config,
    season_guid: &str,
    episodes: Vec<NasAnalyzeEpisodeInput>,
) -> Result<NasAnalysisTaskStatus, String> {
    if !cfg.nas_service_enabled {
        return Err("尚未启用 NAS 增强服务".into());
    }
    let inst = if cfg.nas_service_instance_id.trim().is_empty() {
        generate_instance_id()
    } else {
        cfg.nas_service_instance_id.clone()
    };
    let body = serde_json::json!({
        "type": "SEASON",
        "seasonGuid": season_guid,
        "episodes": episodes,
    });
    signed_request(
        &cfg.nas_service_url,
        &cfg.nas_service_auth_code,
        &inst,
        "POST",
        "/api/v1/analysis/analyze",
        None,
        Some(&body),
        Duration::from_secs(12),
    )
    .await
}

/// 查询 NAS 分析任务状态。
pub async fn query_analysis_status(
    cfg: &crate::config::Config,
    season_guid: &str,
) -> Result<NasAnalysisTaskStatus, String> {
    if !cfg.nas_service_enabled {
        return Err("尚未启用 NAS 增强服务".into());
    }
    let inst = if cfg.nas_service_instance_id.trim().is_empty() {
        generate_instance_id()
    } else {
        cfg.nas_service_instance_id.clone()
    };
    let mut q = BTreeMap::new();
    q.insert("type".into(), "SEASON".into());
    q.insert("guid".into(), season_guid.trim().into());
    signed_request(
        &cfg.nas_service_url,
        &cfg.nas_service_auth_code,
        &inst,
        "GET",
        "/api/v1/analysis/status",
        Some(&q),
        None,
        Duration::from_secs(8),
    )
    .await
}

#[tauri::command]
pub async fn nas_service_get_config(
    state: tauri::State<'_, crate::AppState>,
) -> Result<NasServiceConfigView, String> {
    let mut cfg = state.config.write().await;
    if cfg.nas_service_instance_id.trim().is_empty() {
        cfg.nas_service_instance_id = generate_instance_id();
    }
    cache_runtime_config(&cfg);
    Ok(NasServiceConfigView {
        enabled: cfg.nas_service_enabled,
        server_url: cfg.nas_service_url.clone(),
        auth_code_set: !cfg.nas_service_auth_code.trim().is_empty(),
        auth_code_masked: mask_auth_code(&cfg.nas_service_auth_code),
        instance_id: cfg.nas_service_instance_id.clone(),
        use_danmu: cfg.nas_service_use_danmu,
        use_iptv: cfg.nas_service_use_iptv,
        use_duanju: cfg.nas_service_use_duanju,
        use_skip: cfg.nas_service_use_skip,
        auto_skip_intro: cfg.nas_service_auto_skip_intro,
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NasServiceSaveInput {
    pub enabled: Option<bool>,
    pub server_url: Option<String>,
    pub auth_code: Option<String>,
    pub use_danmu: Option<bool>,
    pub use_iptv: Option<bool>,
    pub use_duanju: Option<bool>,
    pub use_skip: Option<bool>,
    pub auto_skip_intro: Option<bool>,
}

#[tauri::command]
pub async fn nas_service_save_config(
    app: tauri::AppHandle,
    state: tauri::State<'_, crate::AppState>,
    input: NasServiceSaveInput,
) -> Result<NasServiceConfigView, String> {
    let snapshot = {
        let mut cfg = state.config.write().await;
        if cfg.nas_service_instance_id.trim().is_empty() {
            cfg.nas_service_instance_id = generate_instance_id();
        }
        if let Some(v) = input.enabled {
            cfg.nas_service_enabled = v;
        }
        if let Some(u) = input.server_url {
            cfg.nas_service_url = normalize_base_url(&u);
        }
        if let Some(code) = input.auth_code {
            let trimmed = code.trim();
            if !trimmed.is_empty() {
                parse_abk1(trimmed)?;
                cfg.nas_service_auth_code = trimmed.to_string();
            }
        }
        if let Some(v) = input.use_danmu {
            cfg.nas_service_use_danmu = v;
        }
        if let Some(v) = input.use_iptv {
            cfg.nas_service_use_iptv = v;
        }
        if let Some(v) = input.use_duanju {
            cfg.nas_service_use_duanju = v;
        }
        if let Some(v) = input.use_skip {
            cfg.nas_service_use_skip = v;
        }
        if let Some(v) = input.auto_skip_intro {
            cfg.nas_service_auto_skip_intro = v;
        }
        cfg.clone()
    };
    crate::config::save(&app, &snapshot).await?;
    cache_runtime_config(&snapshot);
    // 同步刷新弹幕运行时配置与 mpv Lua 闸门，使「共享 NAS 内置弹幕源」改动立即生效
    let _ = crate::danmaku_shim::write_danmu_config(&snapshot);
    crate::danmaku_shim::sync_lua_gate_for_app(
        &app,
        &snapshot.mpv_path,
        crate::danmaku::is_self_hosted_active(&snapshot),
        &crate::danmaku::effective_base(&snapshot),
    );
    Ok(NasServiceConfigView {
        enabled: snapshot.nas_service_enabled,
        server_url: snapshot.nas_service_url,
        auth_code_set: !snapshot.nas_service_auth_code.trim().is_empty(),
        auth_code_masked: mask_auth_code(&snapshot.nas_service_auth_code),
        instance_id: snapshot.nas_service_instance_id,
        use_danmu: snapshot.nas_service_use_danmu,
        use_iptv: snapshot.nas_service_use_iptv,
        use_duanju: snapshot.nas_service_use_duanju,
        use_skip: snapshot.nas_service_use_skip,
        auto_skip_intro: snapshot.nas_service_auto_skip_intro,
    })
}

#[tauri::command]
pub async fn nas_service_activate(
    app: tauri::AppHandle,
    state: tauri::State<'_, crate::AppState>,
    server_url: Option<String>,
    auth_code: Option<String>,
) -> Result<NasServiceActivateResult, String> {
    let (url, code, inst) = {
        let mut cfg = state.config.write().await;
        if cfg.nas_service_instance_id.trim().is_empty() {
            cfg.nas_service_instance_id = generate_instance_id();
        }
        let u = server_url
            .map(|s| normalize_base_url(&s))
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| cfg.nas_service_url.clone());
        let c = auth_code
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| cfg.nas_service_auth_code.clone());
        (u, c, cfg.nas_service_instance_id.clone())
    };
    let ver = app.package_info().version.to_string();
    let res = activate_and_probe(&url, &code, &inst, &ver).await?;
    let snapshot = {
        let mut cfg = state.config.write().await;
        cfg.nas_service_url = url;
        cfg.nas_service_auth_code = code;
        cfg.nas_service_enabled = true;
        cfg.clone()
    };
    let _ = crate::config::save(&app, &snapshot).await;
    let _ = crate::danmaku_shim::write_danmu_config(&snapshot);
    crate::danmaku_shim::sync_lua_gate_for_app(
        &app,
        &snapshot.mpv_path,
        crate::danmaku::is_self_hosted_active(&snapshot),
        &crate::danmaku::effective_base(&snapshot),
    );
    Ok(res)
}

#[tauri::command]
pub async fn nas_service_get_segments(
    state: tauri::State<'_, crate::AppState>,
    episode_guid: String,
) -> Result<Option<NasSmartSkipSegment>, String> {
    let cfg = state.config.read().await.clone();
    Ok(fetch_segments_quick(&cfg, &episode_guid).await)
}

#[tauri::command]
pub async fn nas_service_analyze_season(
    state: tauri::State<'_, crate::AppState>,
    season_guid: String,
    episodes: Vec<NasAnalyzeEpisodeInput>,
) -> Result<NasAnalysisTaskStatus, String> {
    let cfg = state.config.read().await.clone();
    submit_season_analysis(&cfg, &season_guid, episodes).await
}

#[tauri::command]
pub async fn nas_service_analysis_status(
    state: tauri::State<'_, crate::AppState>,
    season_guid: String,
) -> Result<NasAnalysisTaskStatus, String> {
    let cfg = state.config.read().await.clone();
    query_analysis_status(&cfg, &season_guid).await
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct NasDanmuDebugStep {
    pub step: String,
    pub ok: bool,
    pub ms: u64,
    pub summary: String,
    pub detail: String,
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct NasDanmuDebugReport {
    pub ok: bool,
    pub keyword: String,
    pub episode: i32,
    pub nas_danmu_base: String,
    pub effective_bases: Vec<String>,
    pub self_hosted_active: bool,
    pub steps: Vec<NasDanmuDebugStep>,
}

/// 逐跳测试 NAS 内置 danmu_api 匹配链路（配置状态 → search/anime → bangumi/{id} → comment/{epId}）。
#[tauri::command]
pub async fn nas_service_debug_danmu(
    state: tauri::State<'_, crate::AppState>,
    keyword: String,
    episode: Option<i32>,
) -> Result<NasDanmuDebugReport, String> {
    let cfg = state.config.read().await.clone();
    let kw = {
        let t = keyword.trim();
        if t.is_empty() {
            "凡人修仙传".to_string()
        } else {
            t.to_string()
        }
    };
    let ep_num = episode.unwrap_or(1).max(1);
    let nas_base = effective_nas_danmu_base(&cfg).unwrap_or_default();
    let eff_bases = crate::danmaku::effective_bases(&cfg);
    let active = crate::danmaku::is_self_hosted_active(&cfg);

    let mut steps: Vec<NasDanmuDebugStep> = Vec::new();
    steps.push(NasDanmuDebugStep {
        step: "0. 运行时开关与地址".into(),
        ok: !nas_base.is_empty() && active,
        ms: 0,
        summary: format!(
            "NAS共享={} / 手动自建开关={} / 生效源={} 个",
            if !nas_base.is_empty() { "开" } else { "关" },
            if cfg.danmu_api_enabled { "开" } else { "关" },
            eff_bases.len()
        ),
        detail: format!("nas_base={nas_base}\neffective_bases={eff_bases:?}"),
    });

    if nas_base.is_empty() {
        return Ok(NasDanmuDebugReport {
            ok: false,
            keyword: kw,
            episode: ep_num,
            nas_danmu_base: nas_base,
            effective_bases: eff_bases,
            self_hosted_active: active,
            steps,
        });
    }

    let client = shared_http_client()?;
    let debug_timeout = Duration::from_secs(15);

    // 第 1 跳：search/anime
    let t1 = std::time::Instant::now();
    let search_url = format!(
        "{}/api/v2/search/anime?keyword={}",
        nas_base.trim_end_matches('/'),
        urlencoding::encode(&kw)
    );
    let mut picked_anime_id: Option<i64> = None;
    let mut picked_anime_title = String::new();
    match client.get(&search_url).timeout(debug_timeout).send().await {
        Err(e) => {
            steps.push(NasDanmuDebugStep {
                step: "1. 搜索番剧 (search/anime)".into(),
                ok: false,
                ms: t1.elapsed().as_millis() as u64,
                summary: format!("网络请求失败: {e}"),
                detail: search_url,
            });
            return Ok(NasDanmuDebugReport {
                ok: false,
                keyword: kw,
                episode: ep_num,
                nas_danmu_base: nas_base,
                effective_bases: eff_bases,
                self_hosted_active: active,
                steps,
            });
        }
        Ok(resp) => {
            let st = resp.status().as_u16();
            let text = resp.text().await.unwrap_or_default();
            let parsed: serde_json::Value =
                serde_json::from_str(&text).unwrap_or(serde_json::Value::Null);
            let animes = parsed
                .get("animes")
                .and_then(|v| v.as_array())
                .cloned()
                .unwrap_or_default();
            let mut previews = Vec::new();
            for a in animes.iter().take(5) {
                let id = a.get("animeId").and_then(|v| v.as_i64()).unwrap_or(0);
                let title = a
                    .get("animeTitle")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string();
                let eps = a.get("episodeCount").and_then(|v| v.as_i64()).unwrap_or(0);
                if picked_anime_id.is_none() && id > 0 {
                    picked_anime_id = Some(id);
                    picked_anime_title = title.clone();
                }
                previews.push(format!("[{id}] {title} ({eps}集)"));
            }
            let ok = st == 200 && !animes.is_empty();
            steps.push(NasDanmuDebugStep {
                step: "1. 搜索番剧 (search/anime)".into(),
                ok,
                ms: t1.elapsed().as_millis() as u64,
                summary: format!("HTTP {st}，命中 {} 条候选", animes.len()),
                detail: if previews.is_empty() {
                    format!("URL: {search_url}\n响应前200字: {}", text.chars().take(200).collect::<String>())
                } else {
                    format!("URL: {search_url}\n前5候选:\n{}", previews.join("\n"))
                },
            });
            if !ok {
                return Ok(NasDanmuDebugReport {
                    ok: false,
                    keyword: kw,
                    episode: ep_num,
                    nas_danmu_base: nas_base,
                    effective_bases: eff_bases,
                    self_hosted_active: active,
                    steps,
                });
            }
        }
    }

    // 第 2 跳：bangumi/{animeId}
    let anime_id = picked_anime_id.unwrap_or(0);
    let t2 = std::time::Instant::now();
    let bangumi_url = format!("{}/api/v2/bangumi/{}", nas_base.trim_end_matches('/'), anime_id);
    let mut picked_ep_id: Option<i64> = None;
    let mut picked_ep_title = String::new();
    match client.get(&bangumi_url).timeout(debug_timeout).send().await {
        Err(e) => {
            steps.push(NasDanmuDebugStep {
                step: "2. 获取分集 (bangumi)".into(),
                ok: false,
                ms: t2.elapsed().as_millis() as u64,
                summary: format!("网络请求失败: {e}"),
                detail: bangumi_url,
            });
            return Ok(NasDanmuDebugReport {
                ok: false,
                keyword: kw,
                episode: ep_num,
                nas_danmu_base: nas_base,
                effective_bases: eff_bases,
                self_hosted_active: active,
                steps,
            });
        }
        Ok(resp) => {
            let st = resp.status().as_u16();
            let text = resp.text().await.unwrap_or_default();
            let parsed: serde_json::Value =
                serde_json::from_str(&text).unwrap_or(serde_json::Value::Null);
            let eps = parsed
                .get("bangumi")
                .and_then(|b| b.get("episodes"))
                .and_then(|v| v.as_array())
                .cloned()
                .unwrap_or_default();
            if let Some(ep_obj) = eps
                .iter()
                .find(|e| {
                    e.get("episodeNumber")
                        .and_then(|v| v.as_i64().or_else(|| v.as_str().and_then(|s| s.parse().ok())))
                        == Some(ep_num as i64)
                })
                .or_else(|| eps.get((ep_num as usize).saturating_sub(1)))
                .or_else(|| eps.first())
            {
                picked_ep_id = ep_obj.get("episodeId").and_then(|v| v.as_i64());
                picked_ep_title = ep_obj
                    .get("episodeTitle")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string();
            }
            let ok = st == 200 && picked_ep_id.is_some();
            steps.push(NasDanmuDebugStep {
                step: "2. 获取分集 (bangumi)".into(),
                ok,
                ms: t2.elapsed().as_millis() as u64,
                summary: format!(
                    "HTTP {st}，《{picked_anime_title}》共 {} 集，选中 episodeId={:?}",
                    eps.len(),
                    picked_ep_id
                ),
                detail: format!("URL: {bangumi_url}\n选中分集: {picked_ep_title}"),
            });
            if !ok {
                return Ok(NasDanmuDebugReport {
                    ok: false,
                    keyword: kw,
                    episode: ep_num,
                    nas_danmu_base: nas_base,
                    effective_bases: eff_bases,
                    self_hosted_active: active,
                    steps,
                });
            }
        }
    }

    // 第 3 跳：comment/{episodeId}?format=xml
    let ep_id = picked_ep_id.unwrap_or(0);
    let t3 = std::time::Instant::now();
    let comment_url = format!(
        "{}/api/v2/comment/{}?format=xml&withRelated=true",
        nas_base.trim_end_matches('/'),
        ep_id
    );
    let mut final_ok = false;
    match client.get(&comment_url).timeout(debug_timeout).send().await {
        Err(e) => {
            steps.push(NasDanmuDebugStep {
                step: "3. 拉取弹幕 (comment)".into(),
                ok: false,
                ms: t3.elapsed().as_millis() as u64,
                summary: format!("网络请求失败: {e}"),
                detail: comment_url,
            });
        }
        Ok(resp) => {
            let st = resp.status().as_u16();
            let text = resp.text().await.unwrap_or_default();
            let d_count = text.matches("<d ").count();
            final_ok = st == 200 && d_count > 0;
            steps.push(NasDanmuDebugStep {
                step: "3. 拉取弹幕 (comment)".into(),
                ok: final_ok,
                ms: t3.elapsed().as_millis() as u64,
                summary: format!("HTTP {st}，解析到 {d_count} 条弹幕（{} 字节）", text.len()),
                detail: format!(
                    "URL: {comment_url}\n响应前240字: {}",
                    text.chars().take(240).collect::<String>()
                ),
            });
        }
    }

    Ok(NasDanmuDebugReport {
        ok: final_ok,
        keyword: kw,
        episode: ep_num,
        nas_danmu_base: nas_base,
        effective_bases: eff_bases,
        self_hosted_active: active,
        steps,
    })
}

/// 通用 NAS 片头片尾管理代理命令（白名单仅限 `/api/v1/analysis/*`，走 ABK1_ 防重放签名）。
#[tauri::command]
pub async fn nas_service_api_call(
    state: tauri::State<'_, crate::AppState>,
    method: String,
    path: String,
    body: Option<serde_json::Value>,
) -> Result<serde_json::Value, String> {
    let trimmed_path = path.trim();
    if !trimmed_path.starts_with("/api/v1/analysis/") {
        return Err("不允许的 NAS API 路径".into());
    }
    let m = method.trim().to_ascii_uppercase();
    if m != "GET" && m != "POST" {
        return Err("仅支持 GET / POST".into());
    }
    let cfg = state.config.read().await.clone();
    if !cfg.nas_service_enabled {
        return Err("请先在「设置 → NAS 服务」中启用并连接 AniBox NAS 服务".into());
    }
    let url = normalize_base_url(&cfg.nas_service_url);
    let code = cfg.nas_service_auth_code.trim().to_string();
    let iid = cfg.nas_service_instance_id.trim().to_string();
    if url.is_empty() || code.is_empty() {
        return Err("尚未配置 NAS 服务地址或 ABK1_ 授权码".into());
    }
    let timeout = if trimmed_path.contains("scan-local") || trimmed_path.contains("analyze-season") {
        Duration::from_secs(60)
    } else {
        Duration::from_secs(15)
    };
    signed_request::<serde_json::Value>(
        &url,
        &code,
        &iid,
        &m,
        trimmed_path,
        None,
        body.as_ref(),
        timeout,
    )
    .await
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn abk1_parse_and_sign_is_deterministic() {
        // 32 字节全 0x11 的 Base64URL 编码
        let code = format!(
            "{}{}",
            ABK1_PREFIX,
            base64::engine::general_purpose::URL_SAFE_NO_PAD.encode([0x11u8; 32])
        );
        let parsed = parse_abk1(&code).expect("valid ABK1 code");
        assert_eq!(parsed.key_id_hex.len(), 64);
        assert_eq!(parsed.sign_key.len(), 32);

        let mut q = BTreeMap::new();
        q.insert("episodeGuid".into(), "ep-1".into());
        let h1 = sign_abk1(
            &code,
            "GET",
            "/api/v1/analysis/segments",
            "windows-pc-anibox-112233",
            "1735000000000",
            "deadbeef01020304",
            Some(&q),
            None,
        )
        .expect("sign");
        let h2 = sign_abk1(
            &code,
            "GET",
            "/api/v1/analysis/segments",
            "windows-pc-anibox-112233",
            "1735000000000",
            "deadbeef01020304",
            Some(&q),
            None,
        )
        .expect("sign");
        assert_eq!(h1, h2);
        assert!(h1.contains("keyid=") && h1.contains("&sig="));
    }
}
