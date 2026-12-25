//! Trakt 桌面端基础层：OAuth 设备流授权、令牌加密落盘、401 自动刷新（单次有效 refresh_token）、
//! 以及无需用户授权的公开发现榜单（Trending / Popular / Anticipated）。
//!
//! 对齐口径：
//!   · `docs/trakt-api-capabilities.md`
//!   · `fpk/src/go/internal/bridge/bridge.go` Trakt 模块（Production App 279547「AniBox」）
//!   · 凭证落盘：`app_data_dir/trakt-session.json`，token 与可选 secret 走 `config::seal` 加密
//!   · 安全红线：token 原文绝不回传前端，也绝不写入任何日志

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::error::Error as _;
use std::sync::{Mutex, OnceLock};
use std::time::Duration;
use tauri::{AppHandle, Manager};

use crate::config::{seal, unseal};
use crate::{disk_cache, mirror_sign, tmdb};

/// 自建 Trakt 镜像主址 + workers.dev 兜底址（与 bgm.690075.xyz / tmdb.690075.xyz 同款架构；
/// 可通过环境变量 `FNTV_TRAKT_ENDPOINT` 逗号分隔覆盖）。
const DEFAULT_TRAKT_ENDPOINTS: &str =
    "https://trakt.690075.xyz,https://anibox-trakt-mirror.122983191.workers.dev";

/// 降级直连上游（仅在全部镜像不可用或未注入密钥时回退使用）。
pub(crate) const TRAKT_API: &str = "https://api.trakt.tv";
pub(crate) const TRAKT_AUTH: &str = "https://auth.trakt.tv";

/// AniBox 官方应用 Client ID（Trakt 开发者后台 Production App ID 279547，审核即批）。
/// 公开标识符，设备授权流无需 Client Secret。
pub(crate) const BUILTIN_CLIENT_ID: &str = "T6sdwAyHzJGBOZNMiyfrb_7sTy2bRCuXhQdl1YMA-wE";

const SESSION_FILE: &str = "trakt-session.json";
const CONNECT_TIMEOUT_SECS: u64 = 10;
const HTTP_TIMEOUT_SECS: u64 = 25;
const SYNC_WRITE_TIMEOUT_SECS: u64 = 45;
const DISCOVER_TTL_SECS: u64 = 3 * 24 * 3600;
const ENRICH_CONCURRENCY: usize = 6;

/// 读取当前生效的代理地址（环境变量 > Windows 系统代理）。
fn detect_proxy_url() -> Option<String> {
    for key in ["HTTPS_PROXY", "https_proxy", "ALL_PROXY", "all_proxy", "HTTP_PROXY", "http_proxy"] {
        if let Ok(v) = std::env::var(key) {
            let trimmed = v.trim();
            if !trimmed.is_empty() {
                return Some(normalize_proxy_url(trimmed));
            }
        }
    }
    #[cfg(target_os = "windows")]
    {
        if let Some(sys_proxy) = read_windows_system_proxy() {
            return Some(sys_proxy);
        }
    }
    None
}

fn normalize_proxy_url(raw: &str) -> String {
    let s = raw.trim();
    if s.contains("://") {
        return s.to_string();
    }
    // Windows ProxyServer 可能是 `http=127.0.0.1:7890;https=127.0.0.1:7890` 或裸 `127.0.0.1:7890`
    if s.contains('=') {
        let mut https_val = None;
        let mut http_val = None;
        let mut socks_val = None;
        for part in s.split(';') {
            if let Some((k, v)) = part.split_once('=') {
                let k = k.trim().to_ascii_lowercase();
                let v = v.trim();
                if v.is_empty() {
                    continue;
                }
                match k.as_str() {
                    "https" => https_val = Some(v),
                    "http" => http_val = Some(v),
                    "socks" | "socks5" => socks_val = Some(v),
                    _ => {}
                }
            }
        }
        if let Some(v) = https_val.or(http_val) {
            return if v.contains("://") { v.to_string() } else { format!("http://{v}") };
        }
        if let Some(v) = socks_val {
            return if v.contains("://") { v.to_string() } else { format!("socks5://{v}") };
        }
    }
    format!("http://{s}")
}

#[cfg(target_os = "windows")]
fn read_windows_system_proxy() -> Option<String> {
    use windows_sys::Win32::System::Registry::{
        RegCloseKey, RegOpenKeyExW, RegQueryValueExW, HKEY, HKEY_CURRENT_USER, KEY_READ,
        REG_DWORD, REG_SZ,
    };

    let subkey: Vec<u16> = "Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings\0"
        .encode_utf16()
        .collect();
    let mut hkey: HKEY = std::ptr::null_mut();
    let status = unsafe { RegOpenKeyExW(HKEY_CURRENT_USER, subkey.as_ptr(), 0, KEY_READ, &mut hkey) };
    if status != 0 || hkey.is_null() {
        return None;
    }

    let result = (|| {
        let enable_name: Vec<u16> = "ProxyEnable\0".encode_utf16().collect();
        let mut val_type: u32 = 0;
        let mut enable: u32 = 0;
        let mut enable_len: u32 = std::mem::size_of::<u32>() as u32;
        let st = unsafe {
            RegQueryValueExW(
                hkey,
                enable_name.as_ptr(),
                std::ptr::null_mut(),
                &mut val_type,
                &mut enable as *mut u32 as *mut u8,
                &mut enable_len,
            )
        };
        if st != 0 || val_type != REG_DWORD || enable == 0 {
            return None;
        }

        let server_name: Vec<u16> = "ProxyServer\0".encode_utf16().collect();
        let mut buf = [0u16; 512];
        let mut buf_bytes: u32 = (buf.len() * std::mem::size_of::<u16>()) as u32;
        let mut s_type: u32 = 0;
        let st2 = unsafe {
            RegQueryValueExW(
                hkey,
                server_name.as_ptr(),
                std::ptr::null_mut(),
                &mut s_type,
                buf.as_mut_ptr() as *mut u8,
                &mut buf_bytes,
            )
        };
        if st2 != 0 || s_type != REG_SZ || buf_bytes < 2 {
            return None;
        }
        let u16_len = (buf_bytes as usize) / 2;
        let end = buf[..u16_len].iter().position(|&c| c == 0).unwrap_or(u16_len);
        let raw = String::from_utf16_lossy(&buf[..end]);
        let trimmed = raw.trim();
        if trimmed.is_empty() {
            None
        } else {
            Some(normalize_proxy_url(trimmed))
        }
    })();

    unsafe {
        RegCloseKey(hkey);
    }
    result
}

fn build_http_client(proxy_url: Option<&str>) -> reqwest::Client {
    let mut b = reqwest::Client::builder()
        .user_agent("AniBox/4.5 (trakt)")
        .connect_timeout(Duration::from_secs(CONNECT_TIMEOUT_SECS))
        .timeout(Duration::from_secs(HTTP_TIMEOUT_SECS))
        .pool_idle_timeout(Duration::from_secs(30));
    if let Some(p) = proxy_url {
        if let Ok(proxy) = reqwest::Proxy::all(p) {
            b = b.proxy(proxy);
        }
    }
    b.build().unwrap_or_else(|_| reqwest::Client::new())
}

/// 返回与当前系统/环境代理一致的 reqwest::Client（代理不变时复用连接池，变化时自动重建）。
pub(crate) fn http() -> reqwest::Client {
    static CACHE: OnceLock<Mutex<(Option<String>, reqwest::Client)>> = OnceLock::new();
    let cur_proxy = detect_proxy_url();
    let lock = CACHE.get_or_init(|| {
        let client = build_http_client(cur_proxy.as_deref());
        Mutex::new((cur_proxy.clone(), client))
    });
    let mut guard = lock.lock().unwrap_or_else(|e| e.into_inner());
    if guard.0 != cur_proxy {
        guard.1 = build_http_client(cur_proxy.as_deref());
        guard.0 = cur_proxy;
    }
    guard.1.clone()
}

fn format_trakt_req_err(e: &reqwest::Error, path: &str) -> String {
    let detail = e
        .source()
        .map(|s| format!(" ({s})"))
        .unwrap_or_default();
    if e.is_timeout() {
        format!(
            "Trakt 请求超时（{path}），国内直连 api.trakt.tv 可能需要开启系统代理或稍后重试{detail}"
        )
    } else if e.is_connect() {
        format!(
            "无法连接 Trakt（{path}），请检查网络或系统代理是否可用{detail}"
        )
    } else {
        format!("Trakt 请求失败（{path}）: {e}{detail}")
    }
}

fn is_retryable_reqwest_err(e: &reqwest::Error) -> bool {
    e.is_timeout() || e.is_connect() || e.is_request() || e.is_body()
}

fn mirror_endpoints() -> Vec<String> {
    mirror_sign::resolve_endpoints("FNTV_TRAKT_ENDPOINT", DEFAULT_TRAKT_ENDPOINTS)
}

fn mirror_secret() -> Option<String> {
    mirror_sign::resolve_secret("FNTV_BGM_SECRET", option_env!("FNTV_BGM_SECRET"))
}

fn is_mirror_gate_error(code: u16, text: &str) -> bool {
    if code == 401 {
        return text.contains("\"bad_signature\"")
            || text.contains("\"bad_app\"")
            || text.contains("\"stale_signature\"");
    }
    if code == 500 && text.contains("\"mirror_misconfigured\"") {
        return true;
    }
    false
}

/// 统一底层发送：自建镜像优先（带 `mirror_sign` 准入三件套 + 端点熔断），
/// 镜像全部不可用或未注入密钥时自动降级直连官方域（含系统代理感知与退避重试）。
async fn send_trakt_raw(
    is_auth: bool,
    method: reqwest::Method,
    path: &str,
    client_id: Option<&str>,
    bearer: Option<&str>,
    body: Option<&Value>,
    timeout: Duration,
) -> Result<(u16, String), String> {
    let body_str = match body {
        Some(v) => serde_json::to_string(v).map_err(|e| format!("序列化 Trakt 请求体失败: {e}"))?,
        None => String::new(),
    };
    let mut last_err = String::new();

    // ① 优先走自建镜像（国内免代理直连）
    if let Some(secret) = mirror_secret() {
        let mirror_path = if is_auth {
            format!("/auth{path}")
        } else {
            path.to_string()
        };
        let endpoints = mirror_sign::healthy_endpoints(mirror_endpoints());
        for ep in endpoints {
            let url = format!("{ep}{mirror_path}");
            let mut rb = http()
                .request(method.clone(), &url)
                .timeout(timeout)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json");
            if let Some(cid) = client_id {
                if !cid.is_empty() {
                    rb = rb
                        .header("trakt-api-version", "2")
                        .header("trakt-api-key", cid);
                }
            }
            if let Some(tok) = bearer {
                if !tok.is_empty() {
                    rb = rb.bearer_auth(tok);
                }
            }
            rb = mirror_sign::apply_auth(rb, &secret, method.as_str(), &mirror_path, &body_str);
            if !body_str.is_empty() {
                rb = rb.body(body_str.clone());
            }

            match rb.send().await {
                Ok(resp) => {
                    let code = resp.status().as_u16();
                    let text = resp.text().await.unwrap_or_default();
                    if is_mirror_gate_error(code, &text) {
                        last_err = format!("Trakt 镜像鉴权拒绝（HTTP {code}），尝试降级直连");
                        continue;
                    }
                    if code >= 500 {
                        last_err = format!("Trakt 镜像返回 HTTP {code}");
                        continue;
                    }
                    mirror_sign::mark_endpoint_up(&ep);
                    return Ok((code, text));
                }
                Err(e) => {
                    mirror_sign::mark_endpoint_down(&ep);
                    last_err = format_trakt_req_err(&e, path);
                }
            }
        }
    }

    // ② 降级直连官方域（自动走系统代理/环境变量代理 + 退避重试）
    let direct_base = if is_auth { TRAKT_AUTH } else { TRAKT_API };
    let direct_url = format!("{direct_base}{path}");
    let backoffs_ms = [600u64, 1400u64];
    for attempt in 0..=backoffs_ms.len() {
        let mut rb = http()
            .request(method.clone(), &direct_url)
            .timeout(timeout)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json");
        if let Some(cid) = client_id {
            if !cid.is_empty() {
                rb = rb
                    .header("trakt-api-version", "2")
                    .header("trakt-api-key", cid);
            }
        }
        if let Some(tok) = bearer {
            if !tok.is_empty() {
                rb = rb.bearer_auth(tok);
            }
        }
        if !body_str.is_empty() {
            rb = rb.body(body_str.clone());
        }
        match rb.send().await {
            Ok(resp) => {
                let code = resp.status().as_u16();
                let text = resp.text().await.unwrap_or_default();
                if code >= 500 && attempt < backoffs_ms.len() {
                    tokio::time::sleep(Duration::from_millis(backoffs_ms[attempt])).await;
                    continue;
                }
                return Ok((code, text));
            }
            Err(e) => {
                last_err = format_trakt_req_err(&e, path);
                if attempt < backoffs_ms.len() && is_retryable_reqwest_err(&e) {
                    tokio::time::sleep(Duration::from_millis(backoffs_ms[attempt])).await;
                    continue;
                }
                return Err(last_err);
            }
        }
    }
    Err(last_err)
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
pub(crate) struct TraktStoredSession {
    #[serde(default = "default_ver")]
    pub v: u32,
    #[serde(default)]
    pub custom_client_id: String,
    #[serde(default)]
    pub custom_secret_enc: String,
    #[serde(default)]
    pub access_token_enc: String,
    #[serde(default)]
    pub refresh_token_enc: String,
    #[serde(default)]
    pub expires_at_ms: i64,
    #[serde(default)]
    pub username: String,
    #[serde(default)]
    pub user_slug: String,
}

fn default_ver() -> u32 {
    1
}

fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

fn session_path(app: &AppHandle) -> Option<std::path::PathBuf> {
    app.path().app_data_dir().ok().map(|d| d.join(SESSION_FILE))
}

pub(crate) fn load_session(app: &AppHandle) -> TraktStoredSession {
    let Some(p) = session_path(app) else {
        return TraktStoredSession::default();
    };
    let Ok(text) = std::fs::read_to_string(&p) else {
        return TraktStoredSession::default();
    };
    serde_json::from_str::<TraktStoredSession>(&text).unwrap_or_default()
}

pub(crate) fn save_session(app: &AppHandle, s: &TraktStoredSession) -> Result<(), String> {
    let p = session_path(app).ok_or_else(|| "无法解析应用数据目录".to_string())?;
    if let Some(dir) = p.parent() {
        std::fs::create_dir_all(dir).map_err(|e| format!("创建目录失败: {e}"))?;
    }
    let body = serde_json::to_string_pretty(s).map_err(|e| format!("序列化 Trakt 会话失败: {e}"))?;
    std::fs::write(&p, body).map_err(|e| format!("保存 Trakt 会话失败: {e}"))
}

pub(crate) fn effective_client_id(s: &TraktStoredSession) -> String {
    let c = s.custom_client_id.trim();
    if !c.is_empty() {
        c.to_string()
    } else {
        BUILTIN_CLIENT_ID.to_string()
    }
}

pub(crate) fn effective_secret(s: &TraktStoredSession) -> String {
    unseal(&s.custom_secret_enc)
}

pub(crate) fn access_token(s: &TraktStoredSession) -> String {
    unseal(&s.access_token_enc)
}

fn public_status(s: &TraktStoredSession) -> Value {
    let tk = access_token(s);
    let source = if !s.custom_client_id.trim().is_empty() && s.custom_client_id.trim() != BUILTIN_CLIENT_ID {
        "custom"
    } else {
        "builtin"
    };
    json!({
        "configured": true,
        "connected": !tk.is_empty(),
        "username": s.username,
        "userSlug": s.user_slug,
        "clientSource": source,
        "customClientId": s.custom_client_id,
        "expiresAt": s.expires_at_ms,
    })
}

/// 令牌刷新（refresh_token 单次有效：成功必须同时替换存储 access_token + refresh_token）。
pub(crate) async fn refresh_token(app: &AppHandle) -> bool {
    let mut s = load_session(app);
    let rt = unseal(&s.refresh_token_enc);
    let cid = effective_client_id(&s);
    if rt.is_empty() || cid.is_empty() {
        return false;
    }
    let mut payload = json!({
        "refresh_token": rt,
        "client_id": cid,
        "redirect_uri": "urn:ietf:wg:oauth:2.0:oob",
        "grant_type": "refresh_token",
    });
    let sec = effective_secret(&s);
    if !sec.is_empty() {
        payload["client_secret"] = json!(sec);
    }
    let Ok((code, text)) = send_trakt_raw(
        true,
        reqwest::Method::POST,
        "/oauth/token",
        None,
        None,
        Some(&payload),
        Duration::from_secs(HTTP_TIMEOUT_SECS),
    )
    .await
    else {
        return false;
    };
    let Ok(out) = serde_json::from_str::<Value>(&text) else {
        return false;
    };
    if code >= 400 {
        if code == 400 || code == 401 {
            // refresh token 失效（invalid_grant）：清理失效 token
            s.access_token_enc.clear();
            s.refresh_token_enc.clear();
            s.expires_at_ms = 0;
            let _ = save_session(app, &s);
            crate::libmpv::trace("[trakt] refresh_token 已失效，已清理本地授权");
        }
        return false;
    }
    let Some(new_at) = out.get("access_token").and_then(|v| v.as_str()).filter(|x| !x.is_empty()) else {
        return false;
    };
    s.access_token_enc = seal(new_at);
    if let Some(new_rt) = out.get("refresh_token").and_then(|v| v.as_str()).filter(|x| !x.is_empty()) {
        s.refresh_token_enc = seal(new_rt);
    }
    if let Some(ei) = out.get("expires_in").and_then(|v| v.as_i64()).filter(|&x| x > 0) {
        s.expires_at_ms = now_ms() + ei * 1000;
    }
    save_session(app, &s).is_ok()
}

/// 公开 GET（仅需 Client ID；走自建镜像优先，不可用自动降级直连）。
pub(crate) async fn trakt_public_get(app: Option<&AppHandle>, path: &str) -> Result<Value, String> {
    let cid = app
        .map(|a| effective_client_id(&load_session(a)))
        .unwrap_or_else(|| BUILTIN_CLIENT_ID.to_string());
    let (code, text) = send_trakt_raw(
        false,
        reqwest::Method::GET,
        path,
        Some(&cid),
        None,
        None,
        Duration::from_secs(HTTP_TIMEOUT_SECS),
    )
    .await?;
    if code == 429 {
        return Err("Trakt 请求过于频繁，请稍后重试".into());
    }
    if code >= 400 {
        return Err(format!("Trakt 返回错误（HTTP {code}）"));
    }
    if text.trim().is_empty() {
        return Ok(Value::Null);
    }
    serde_json::from_str(&text).map_err(|e| format!("解析 Trakt JSON 失败: {e}"))
}

/// 带用户授权调用 Trakt API（镜像优先 + 降级直连；401 自动刷新一次重试；
/// 写接口 `/sync/*` 使用更长超时避免大批量提交超时）。
pub(crate) async fn trakt_authed_req(
    app: &AppHandle,
    method: reqwest::Method,
    path: &str,
    body: Option<&Value>,
) -> Result<(u16, Value), String> {
    let is_write_sync = method == reqwest::Method::POST && path.starts_with("/sync/");
    let req_timeout = Duration::from_secs(if is_write_sync {
        SYNC_WRITE_TIMEOUT_SECS
    } else {
        HTTP_TIMEOUT_SECS
    });

    let call = |tok: String, cid: String| {
        let method = method.clone();
        async move {
            let (code, text) = send_trakt_raw(
                false,
                method,
                path,
                Some(&cid),
                if tok.is_empty() { None } else { Some(&tok) },
                body,
                req_timeout,
            )
            .await?;
            let val = if text.trim().is_empty() {
                Value::Null
            } else {
                serde_json::from_str(&text).unwrap_or(Value::Null)
            };
            Ok::<(u16, Value), String>((code, val))
        }
    };

    let s = load_session(app);
    let cid = effective_client_id(&s);
    let tok = access_token(&s);
    if tok.is_empty() {
        return Err("Trakt 未连接".into());
    }
    let (mut code, mut val) = call(tok, cid.clone()).await?;
    if code == 401 && refresh_token(app).await {
        let s2 = load_session(app);
        let tok2 = access_token(&s2);
        if !tok2.is_empty() {
            let (c2, v2) = call(tok2, effective_client_id(&s2)).await?;
            code = c2;
            val = v2;
        }
    }
    if code == 401 {
        return Err("Trakt 授权已失效，请重新连接".into());
    }
    if code == 429 {
        return Err("Trakt 请求过于频繁，请稍后再试".into());
    }
    Ok((code, val))
}

async fn fetch_and_save_profile(app: &AppHandle) {
    if let Ok((200, v)) = trakt_authed_req(app, reqwest::Method::GET, "/users/settings", None).await {
        let uname = v
            .pointer("/user/name")
            .and_then(|x| x.as_str())
            .filter(|x| !x.is_empty())
            .or_else(|| v.pointer("/user/username").and_then(|x| x.as_str()))
            .unwrap_or_default()
            .to_string();
        let slug = v
            .pointer("/user/ids/slug")
            .and_then(|x| x.as_str())
            .unwrap_or_default()
            .to_string();
        let mut s = load_session(app);
        s.username = uname;
        s.user_slug = slug;
        let _ = save_session(app, &s);
    }
}

// ───────────────────────── 命令：账号与授权 ─────────────────────────

#[tauri::command]
pub async fn trakt_status(app: AppHandle) -> Result<Value, String> {
    let s = load_session(&app);
    Ok(public_status(&s))
}

#[tauri::command]
pub async fn trakt_set_credentials(
    app: AppHandle,
    client_id: String,
    client_secret: Option<String>,
) -> Result<Value, String> {
    let cid = client_id.trim().to_string();
    if cid.is_empty() {
        return Err("Client ID 不能为空".into());
    }
    let sec = client_secret.unwrap_or_default().trim().to_string();
    let mut s = load_session(&app);
    if effective_client_id(&s) != cid {
        s.access_token_enc.clear();
        s.refresh_token_enc.clear();
        s.expires_at_ms = 0;
        s.username.clear();
        s.user_slug.clear();
    }
    s.custom_client_id = cid;
    s.custom_secret_enc = if sec.is_empty() { String::new() } else { seal(&sec) };
    save_session(&app, &s)?;
    Ok(public_status(&s))
}

#[tauri::command]
pub async fn trakt_clear_credentials(app: AppHandle) -> Result<Value, String> {
    let s = TraktStoredSession::default();
    save_session(&app, &s)?;
    Ok(public_status(&s))
}

#[tauri::command]
pub async fn trakt_device_start(app: AppHandle) -> Result<Value, String> {
    let s = load_session(&app);
    let cid = effective_client_id(&s);
    let payload = json!({ "client_id": cid });
    let (code, text) = send_trakt_raw(
        true,
        reqwest::Method::POST,
        "/oauth/device/code",
        None,
        None,
        Some(&payload),
        Duration::from_secs(HTTP_TIMEOUT_SECS),
    )
    .await
    .map_err(|e| format!("请求设备码失败: {e}"))?;
    let val: Value =
        serde_json::from_str(&text).map_err(|e| format!("解析设备码响应失败: {e}"))?;
    if code >= 400 {
        return Err(format!("获取 Trakt 设备码失败（HTTP {code}）"));
    }
    Ok(val)
}

#[tauri::command]
pub async fn trakt_device_poll(app: AppHandle, device_code: String) -> Result<Value, String> {
    let code = device_code.trim();
    if code.is_empty() {
        return Err("缺少 device_code".into());
    }
    let mut s = load_session(&app);
    let cid = effective_client_id(&s);
    let mut payload = json!({ "code": code, "client_id": cid });
    let sec = effective_secret(&s);
    if !sec.is_empty() {
        payload["client_secret"] = json!(sec);
    }
    let (http_code, text) = send_trakt_raw(
        true,
        reqwest::Method::POST,
        "/oauth/device/token",
        None,
        None,
        Some(&payload),
        Duration::from_secs(HTTP_TIMEOUT_SECS),
    )
    .await
    .map_err(|e| format!("轮询授权状态失败: {e}"))?;
    let val: Value = serde_json::from_str(&text).unwrap_or(Value::Null);
    match http_code {
        200 => {
            let Some(at) = val.get("access_token").and_then(|v| v.as_str()).filter(|x| !x.is_empty()) else {
                return Err("授权成功但未返回 access_token".into());
            };
            s.access_token_enc = seal(at);
            if let Some(rt) = val.get("refresh_token").and_then(|v| v.as_str()).filter(|x| !x.is_empty()) {
                s.refresh_token_enc = seal(rt);
            }
            if let Some(ei) = val.get("expires_in").and_then(|v| v.as_i64()).filter(|&x| x > 0) {
                s.expires_at_ms = now_ms() + ei * 1000;
            }
            save_session(&app, &s)?;
            fetch_and_save_profile(&app).await;
            let latest = load_session(&app);
            crate::libmpv::trace("[trakt] 设备流授权成功");
            Ok(json!({ "status": "ok", "session": public_status(&latest) }))
        }
        400 => Ok(json!({ "status": "pending" })),
        429 => Ok(json!({ "status": "slow_down" })),
        410 => Ok(json!({ "status": "expired" })),
        418 => Ok(json!({ "status": "denied" })),
        404 => Ok(json!({ "status": "expired" })),
        _ => Err(format!("授权轮询异常（HTTP {http_code}）")),
    }
}

#[tauri::command]
pub async fn trakt_disconnect(app: AppHandle) -> Result<Value, String> {
    let mut s = load_session(&app);
    let tk = access_token(&s);
    if !tk.is_empty() {
        let mut payload = json!({
            "token": tk,
            "client_id": effective_client_id(&s),
        });
        let sec = effective_secret(&s);
        if !sec.is_empty() {
            payload["client_secret"] = json!(sec);
        }
        let _ = send_trakt_raw(
            true,
            reqwest::Method::POST,
            "/oauth/revoke",
            None,
            None,
            Some(&payload),
            Duration::from_secs(HTTP_TIMEOUT_SECS),
        )
        .await;
    }
    s.access_token_enc.clear();
    s.refresh_token_enc.clear();
    s.expires_at_ms = 0;
    s.username.clear();
    s.user_slug.clear();
    save_session(&app, &s)?;
    Ok(public_status(&s))
}

// ───────────────────────── 命令：公开发现榜单 ─────────────────────────

/// 发现页 Trakt 公开榜单（仅需 Client ID，无需用户授权）。
/// 返回结构与 `tmdb_discover` 完全对齐（`TmdbDiscoverItem[]`），复用三视图与详情页链路。
#[tauri::command]
pub async fn trakt_discover(app: AppHandle, arg: Value) -> Result<Value, String> {
    let media_raw = arg.get("mediaType").and_then(|v| v.as_str()).unwrap_or("tv");
    let is_movie = media_raw == "movie";
    let trakt_type = if is_movie { "movies" } else { "shows" };
    let tmdb_mt = if is_movie { "movie" } else { "tv" };
    let mode = match arg.get("mode").and_then(|v| v.as_str()) {
        Some("popular") => "popular",
        Some("anticipated") => "anticipated",
        _ => "trending",
    };
    let page = arg.get("page").and_then(|v| v.as_i64()).unwrap_or(1).clamp(1, 10);
    let force = arg.get("force").and_then(|v| v.as_bool()).unwrap_or(false);

    let cache_key = format!("json:trakt:discover:v1|{trakt_type}|{mode}|{page}");
    if !force {
        if let Some(cached) = disk_cache::json_get(&cache_key, DISCOVER_TTL_SECS) {
            let mut out = cached;
            if let Value::Object(ref mut m) = out {
                m.insert("changed".into(), json!(false));
            }
            return Ok(out);
        }
    }

    let path = format!("/{trakt_type}/{mode}?extended=full&page={page}&limit=20");
    let raw = trakt_public_get(Some(&app), &path).await?;
    let arr = raw.as_array().cloned().unwrap_or_default();

    struct Seed {
        tmdb_id: i64,
        title: String,
        year: String,
        date: String,
        rating: f64,
        votes: i64,
        overview: String,
        genres: Vec<String>,
        watchers: i64,
    }

    let today = tmdb::today_ymd();
    let mut seeds: Vec<Seed> = Vec::new();
    for entry in &arr {
        // trending/anticipated 包一层 {"watchers":..,"movie|show":{...}}；popular 直接是条目对象
        let obj = if mode == "popular" {
            entry
        } else {
            entry.get(if is_movie { "movie" } else { "show" }).unwrap_or(entry)
        };
        let Some(tmdb_id) = obj.pointer("/ids/tmdb").and_then(|v| v.as_i64()).filter(|&id| id > 0) else {
            continue;
        };
        let title = obj.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
        let year = obj
            .get("year")
            .and_then(|v| v.as_i64())
            .map(|y| y.to_string())
            .unwrap_or_default();
        let date = obj
            .get(if is_movie { "released" } else { "first_aired" })
            .and_then(|v| v.as_str())
            .map(|s| s.chars().take(10).collect::<String>())
            .unwrap_or_default();
        let rating = obj.get("rating").and_then(|v| v.as_f64()).unwrap_or(0.0);
        let votes = obj.get("votes").and_then(|v| v.as_i64()).unwrap_or(0);
        let overview = obj.get("overview").and_then(|v| v.as_str()).unwrap_or("").to_string();
        let genres = obj
            .get("genres")
            .and_then(|v| v.as_array())
            .map(|g| g.iter().filter_map(|x| x.as_str().map(str::to_string)).collect())
            .unwrap_or_default();
        let watchers = entry
            .get("watchers")
            .or_else(|| entry.get("list_count"))
            .and_then(|v| v.as_i64())
            .unwrap_or(0);
        seeds.push(Seed {
            tmdb_id,
            title,
            year,
            date,
            rating,
            votes,
            overview,
            genres,
            watchers,
        });
    }

    // 并发受限批量补齐 TMDB 中文标题/海报/横图（命中 30 天磁盘缓存时不发请求）
    let sem = std::sync::Arc::new(tokio::sync::Semaphore::new(ENRICH_CONCURRENCY));
    let mut futs = Vec::with_capacity(seeds.len());
    for s in &seeds {
        let sem = sem.clone();
        let id = s.tmdb_id;
        futs.push(async move {
            let _permit = sem.acquire().await.ok();
            tmdb::mini_meta(tmdb_mt, id).await
        });
    }
    let metas = futures_util::future::join_all(futs).await;

    let mut items = Vec::with_capacity(seeds.len());
    for (seed, meta_opt) in seeds.into_iter().zip(metas.into_iter()) {
        let m = meta_opt.unwrap_or(Value::Null);
        let str_of = |k: &str| m.get(k).and_then(|v| v.as_str()).unwrap_or("").to_string();
        let zh_title = str_of("title");
        let title = if !zh_title.is_empty() { zh_title } else { seed.title.clone() };
        let original = {
            let o = str_of("originalTitle");
            if !o.is_empty() { o } else { seed.title }
        };
        let date = {
            let d = str_of("date");
            if !d.is_empty() { d } else { seed.date }
        };
        let year = {
            let y = str_of("year");
            if !y.is_empty() { y } else { seed.year }
        };
        let overview = {
            let ov = str_of("overview");
            if !ov.is_empty() { ov } else { seed.overview }
        };
        let genres: Vec<String> = m
            .get("genres")
            .and_then(|v| v.as_array())
            .filter(|a| !a.is_empty())
            .map(|a| a.iter().filter_map(|x| x.as_str().map(str::to_string)).collect())
            .unwrap_or(seed.genres);
        let state = if date.is_empty() {
            "unknown"
        } else if date.as_str() > today.as_str() {
            "upcoming"
        } else {
            "airing"
        };
        let tmdb_rating = m.get("rating").and_then(|v| v.as_f64()).unwrap_or(0.0);
        let rating = if seed.rating > 0.0 { seed.rating } else { tmdb_rating };

        items.push(json!({
            "tmdbId": seed.tmdb_id,
            "title": title,
            "originalTitle": original,
            "year": year,
            "date": date,
            "state": state,
            "rating": rating,
            "votes": seed.votes,
            "popularity": seed.watchers as f64,
            "poster": str_of("poster"),
            "backdropPath": str_of("backdropPath"),
            "genres": genres,
            "overview": overview,
        }));
    }

    let out = json!({
        "mode": mode,
        "mediaType": tmdb_mt,
        "page": page,
        "total": items.len(),
        "totalPages": page + if items.len() >= 20 { 1 } else { 0 },
        "items": items,
        "changed": true,
    });
    disk_cache::json_put(&cache_key, &out);
    Ok(out)
}

const COMMENTS_TTL_SECS: u64 = 6 * 3600;

fn parse_trakt_comment_items(arr: &[Value]) -> Vec<Value> {
    let mut out = Vec::with_capacity(arr.len());
    for entry in arr {
        let comment = entry
            .get("comment")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim();
        if comment.is_empty() {
            continue;
        }
        let id = entry.get("id").and_then(|v| v.as_i64()).unwrap_or(0);
        let user_obj = entry.get("user");
        let name = user_obj
            .and_then(|u| u.get("name"))
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim();
        let username = user_obj
            .and_then(|u| u.get("username"))
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim();
        let author = if !name.is_empty() {
            name
        } else if !username.is_empty() {
            username
        } else {
            "Trakt 用户"
        };
        let rating = entry
            .get("user_stats")
            .and_then(|s| s.get("rating"))
            .and_then(|v| v.as_i64())
            .or_else(|| entry.get("user_rating").and_then(|v| v.as_i64()))
            .filter(|&r| r > 0);
        let spoiler = entry.get("spoiler").and_then(|v| v.as_bool()).unwrap_or(false);
        let likes = entry.get("likes").and_then(|v| v.as_i64()).unwrap_or(0).max(0);
        let replies = entry.get("replies").and_then(|v| v.as_i64()).unwrap_or(0).max(0);
        let created_at = entry
            .get("created_at")
            .and_then(|v| v.as_str())
            .map(|s| s.chars().take(10).collect::<String>())
            .unwrap_or_default();

        out.push(json!({
            "id": id,
            "author": author,
            "username": username,
            "rating": rating,
            "comment": comment,
            "spoiler": spoiler,
            "likes": likes,
            "replies": replies,
            "createdAt": created_at,
        }));
    }
    out
}

/// 获取指定 TMDB 条目的 Trakt 热门公开影评（免登录，走自建镜像 + 6h 落盘缓存）。
#[tauri::command]
pub async fn trakt_comments(
    app: AppHandle,
    tmdb_id: u64,
    media_type: String,
    limit: Option<u32>,
) -> Result<Value, String> {
    if tmdb_id == 0 {
        return Ok(json!({ "ok": false, "items": [] }));
    }
    let mt = media_type.trim().to_ascii_lowercase();
    let is_movie = mt == "movie" || mt == "film";
    let search_type = if is_movie { "movie" } else { "show" };
    let plural = if is_movie { "movies" } else { "shows" };
    let cap = limit.unwrap_or(12).clamp(1, 30);

    let cache_key = format!("json:trakt:comments:v1|{search_type}|{tmdb_id}|{cap}");
    if let Some(cached) = disk_cache::json_get(&cache_key, COMMENTS_TTL_SECS) {
        return Ok(cached);
    }

    let search_path = format!("/search/tmdb/{tmdb_id}?type={search_type}");
    let search_raw = match trakt_public_get(Some(&app), &search_path).await {
        Ok(v) => v,
        Err(_) => return Ok(json!({ "ok": false, "items": [] })),
    };

    let trakt_slug = search_raw
        .as_array()
        .and_then(|arr| arr.first())
        .and_then(|first| first.get(search_type))
        .and_then(|obj| {
            obj.pointer("/ids/slug")
                .and_then(|v| v.as_str())
                .filter(|s| !s.is_empty())
                .map(str::to_string)
                .or_else(|| {
                    obj.pointer("/ids/trakt")
                        .and_then(|v| v.as_i64())
                        .filter(|&id| id > 0)
                        .map(|id| id.to_string())
                })
        });

    let Some(id_or_slug) = trakt_slug else {
        let empty = json!({ "ok": true, "items": [] });
        disk_cache::json_put(&cache_key, &empty);
        return Ok(empty);
    };

    let comments_path = format!("/{plural}/{id_or_slug}/comments/likes?limit={cap}");
    let comments_raw = match trakt_public_get(Some(&app), &comments_path).await {
        Ok(v) => v,
        Err(_) => return Ok(json!({ "ok": false, "items": [] })),
    };

    let items = parse_trakt_comment_items(comments_raw.as_array().map(Vec::as_slice).unwrap_or(&[]));
    let out = json!({
        "ok": true,
        "tmdbId": tmdb_id,
        "mediaType": search_type,
        "items": items,
    });
    disk_cache::json_put(&cache_key, &out);
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn public_status_hides_tokens_and_secrets() {
        let s = TraktStoredSession {
            v: 1,
            custom_client_id: "my-cid".into(),
            custom_secret_enc: seal("super-secret"),
            access_token_enc: seal("my-access-token"),
            refresh_token_enc: seal("my-refresh-token"),
            expires_at_ms: 1_800_000_000_000,
            username: "tester".into(),
            user_slug: "tester".into(),
        };
        let v = public_status(&s);
        let text = v.to_string();
        assert!(!text.contains("super-secret"));
        assert!(!text.contains("my-access-token"));
        assert!(!text.contains("my-refresh-token"));
        assert!(!text.contains("enc:v1"));
        assert_eq!(v["connected"], true);
        assert_eq!(v["clientSource"], "custom");
        assert_eq!(v["username"], "tester");
    }

    #[test]
    fn effective_client_id_falls_back_to_builtin() {
        let mut s = TraktStoredSession::default();
        assert_eq!(effective_client_id(&s), BUILTIN_CLIENT_ID);
        s.custom_client_id = "  custom-id-123  ".into();
        assert_eq!(effective_client_id(&s), "custom-id-123");
    }
}
