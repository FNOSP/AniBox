//! 青空次元（sorani）账号与直链播放服务（在线源共用）。
//!
//! 职责：
//!   · 独立管理登录凭据（`<app_data_dir>/sorani-account.json`），不依赖 `duanju_core.dll`；
//!   · 提供登录/注册配置查询、滑块拼图验证码（Tianai-Captcha，支持 `login` 与 `register` 场景）、
//!     发送邮箱验证码、应用内注册、登录、自动续期、退出登录等 Tauri 命令；
//!   · 提供 `resolve_episode_play_url` 给 `webrs::webrs_resolve` 调用：
//!     将 `sorani` 播放页 URL（`.../anime/mal/<video_id>/episode/<order>`）直解为 m3u8 直链。

use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::path::PathBuf;
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tauri::{AppHandle, Manager};

pub const SITE_BASE_URL: &str = "https://www.sorani.net";
const API_BASE_URL: &str = "https://api.sorani.cc/sorani-cms/api";
const DEFAULT_LINE_CODE: &str = "anime_jp_m3u8";
const USER_AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
const RENEW_BEFORE_SECS: i64 = 5 * 60;
const SESSION_FILE: &str = "sorani-account.json";

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
struct SoraniSession {
    #[serde(default = "default_version")]
    version: u32,
    #[serde(default)]
    access_token: String,
    #[serde(default)]
    refresh_token: String,
    #[serde(default)]
    name: String,
    #[serde(default)]
    email: String,
}

fn default_version() -> u32 {
    1
}

static SESSION_LOCK: OnceLock<Mutex<()>> = OnceLock::new();

fn session_lock() -> &'static Mutex<()> {
    SESSION_LOCK.get_or_init(|| Mutex::new(()))
}

fn http_client() -> Result<reqwest::Client, String> {
    reqwest::Client::builder()
        .timeout(Duration::from_secs(15))
        .user_agent(USER_AGENT)
        .build()
        .map_err(|e| format!("创建 HTTP 客户端失败: {e}"))
}

fn session_path(app: &AppHandle) -> Option<PathBuf> {
    app.path()
        .app_data_dir()
        .ok()
        .map(|d| d.join(SESSION_FILE))
}

fn now_secs() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

fn token_expiry_secs(token: &str) -> i64 {
    let mut parts = token.split('.');
    let _hdr = match parts.next() {
        Some(v) if !v.is_empty() => v,
        _ => return 0,
    };
    let payload = match parts.next() {
        Some(v) if !v.is_empty() => v,
        _ => return 0,
    };
    let sig = match parts.next() {
        Some(v) if !v.is_empty() => v,
        _ => return 0,
    };
    if sig.is_empty() || parts.next().is_some() {
        return 0;
    }
    let decoded = match URL_SAFE_NO_PAD.decode(payload.trim_end_matches('=')) {
        Ok(b) => b,
        Err(_) => return 0,
    };
    let claims: Value = match serde_json::from_slice(&decoded) {
        Ok(v) => v,
        Err(_) => return 0,
    };
    claims.get("exp").and_then(|v| v.as_i64()).unwrap_or(0)
}

fn session_usable(s: &SoraniSession) -> bool {
    !s.refresh_token.is_empty()
        && token_expiry_secs(&s.access_token) > 0
        && now_secs() < token_expiry_secs(&s.refresh_token)
}

fn load_session(app: &AppHandle) -> SoraniSession {
    let Some(path) = session_path(app) else {
        return SoraniSession::default();
    };
    let Ok(raw) = std::fs::read_to_string(&path) else {
        return SoraniSession::default();
    };
    if raw.len() > 32 * 1024 {
        return SoraniSession::default();
    }
    match serde_json::from_str::<SoraniSession>(&raw) {
        Ok(s) if session_usable(&s) => s,
        _ => SoraniSession::default(),
    }
}

fn save_session(app: &AppHandle, s: &SoraniSession) {
    let Some(path) = session_path(app) else {
        return;
    };
    if s.refresh_token.is_empty() {
        let _ = std::fs::remove_file(&path);
        return;
    }
    if let Some(parent) = path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    if let Ok(raw) = serde_json::to_string_pretty(s) {
        let _ = std::fs::write(&path, raw);
    }
}

fn status_json(s: &SoraniSession) -> Value {
    json!({
        "loggedIn": session_usable(s),
        "name": if session_usable(s) { s.name.clone() } else { String::new() },
        "email": if session_usable(s) { s.email.clone() } else { String::new() },
    })
}

async fn api_call(
    method: reqwest::Method,
    route: &str,
    query: &[(&str, &str)],
    body: Option<Value>,
    bearer: Option<&str>,
) -> Result<Value, String> {
    let client = http_client()?;
    let url = format!("{API_BASE_URL}{route}");
    let mut req = client
        .request(method, &url)
        .header("Accept", "application/json, text/plain, */*")
        .header("Accept-Language", "zh-CN,zh;q=0.9")
        .header("Referer", format!("{SITE_BASE_URL}/"))
        .header("Origin", SITE_BASE_URL);
    if !query.is_empty() {
        req = req.query(query);
    }
    if let Some(token) = bearer.filter(|t| !t.trim().is_empty()) {
        req = req.header("Authorization", format!("Bearer {token}"));
    }
    if let Some(b) = body {
        req = req.json(&b);
    }
    let resp = req
        .send()
        .await
        .map_err(|e| format!("青空次元请求失败: {e}"))?;
    let status = resp.status();
    let text = resp
        .text()
        .await
        .map_err(|e| format!("青空次元读取响应失败: {e}"))?;
    let decoded: Value = serde_json::from_str(&text)
        .map_err(|_| format!("青空次元返回数据格式无效（HTTP {status}）"))?;

    let code_str = decoded
        .get("code")
        .map(|v| match v {
            Value::Number(n) => n.to_string(),
            Value::String(s) => s.trim().to_string(),
            _ => String::new(),
        })
        .unwrap_or_default();
    if !code_str.is_empty() && code_str != "200" {
        let msg = decoded
            .get("message")
            .or_else(|| decoded.get("msg"))
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("上游返回错误");
        return Err(format!("青空次元：{msg}"));
    }
    if !status.is_success() {
        return Err(format!("青空次元请求失败（HTTP {status}）"));
    }
    Ok(decoded
        .get("data")
        .cloned()
        .unwrap_or(Value::Object(serde_json::Map::new())))
}

fn valid_scene(scene: &str) -> &'static str {
    if scene.eq_ignore_ascii_case("register") {
        "register"
    } else {
        "login"
    }
}

fn valid_captcha_id(id: &str) -> bool {
    let s = id.trim();
    !s.is_empty()
        && s.len() <= 128
        && s.chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-')
}

fn valid_track(track: &Value) -> bool {
    let Some(obj) = track.as_object() else {
        return false;
    };
    let Some(list) = obj.get("trackList").and_then(|v| v.as_array()) else {
        return false;
    };
    list.len() >= 2 && list.len() <= 5000
}

async fn verify_captcha(scene: &str, captcha_id: &str, track: &Value) -> Result<String, String> {
    if !valid_captcha_id(captcha_id) || !valid_track(track) {
        return Err("安全验证数据无效，请重新拖动滑块".into());
    }
    let sc = valid_scene(scene);
    let data = api_call(
        reqwest::Method::POST,
        "/auth/behavior-captcha/verify",
        &[("scene", sc)],
        Some(json!({ "id": captcha_id.trim(), "data": track })),
        None,
    )
    .await
    .map_err(|e| {
        let msg = e.strip_prefix("青空次元：").unwrap_or(&e);
        format!("安全验证未通过（{msg}），请重新拖动滑块")
    })?;
    let token = data
        .get("token")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty() && s.len() <= 4096)
        .ok_or_else(|| "安全验证未通过，请重新拖动滑块".to_string())?;
    Ok(token.to_string())
}

fn session_from_login(data: &Value, fallback_name: &str, fallback_email: &str) -> Result<SoraniSession, String> {
    let access_token = data
        .get("token")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .unwrap_or_default()
        .to_string();
    let refresh_token = data
        .get("refreshToken")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .unwrap_or_default()
        .to_string();
    if token_expiry_secs(&access_token) == 0 || token_expiry_secs(&refresh_token) == 0 {
        return Err("青空次元未返回有效的登录凭证".into());
    }
    let user = data.get("user");
    let name = user
        .and_then(|u| u.get("displayName").or_else(|| u.get("username")))
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(fallback_name)
        .to_string();
    let email = user
        .and_then(|u| u.get("email"))
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(fallback_email)
        .to_string();
    Ok(SoraniSession {
        version: 1,
        access_token,
        refresh_token,
        name,
        email,
    })
}

async fn refresh_session(app: &AppHandle, current: &SoraniSession) -> Result<SoraniSession, String> {
    match api_call(
        reqwest::Method::POST,
        "/auth/refresh",
        &[],
        None,
        Some(&current.refresh_token),
    )
    .await
    {
        Ok(data) => {
            let renewed = session_from_login(&data, &current.name, &current.email)?;
            let _guard = session_lock().lock().unwrap_or_else(|e| e.into_inner());
            save_session(app, &renewed);
            Ok(renewed)
        }
        Err(e) => {
            if e.contains("401") || e.contains("403") || e.contains("失效") || e.contains("过期") {
                let _guard = session_lock().lock().unwrap_or_else(|e| e.into_inner());
                save_session(app, &SoraniSession::default());
                return Err("青空次元登录已失效，请在 设置 → 源 → 点播源 中重新登录".into());
            }
            Err(e)
        }
    }
}

async fn ensure_access_token(app: &AppHandle) -> Result<String, String> {
    let sess = {
        let _guard = session_lock().lock().unwrap_or_else(|e| e.into_inner());
        load_session(app)
    };
    if !session_usable(&sess) {
        return Ok(String::new());
    }
    if token_expiry_secs(&sess.access_token) - now_secs() > RENEW_BEFORE_SECS {
        return Ok(sess.access_token);
    }
    let renewed = refresh_session(app, &sess).await?;
    Ok(renewed.access_token)
}

// ───────────────────────── Tauri 命令 ─────────────────────────

#[tauri::command]
pub async fn sorani_account_status(app: AppHandle) -> Result<Value, String> {
    let sess = {
        let _guard = session_lock().lock().unwrap_or_else(|e| e.into_inner());
        load_session(&app)
    };
    Ok(status_json(&sess))
}

#[tauri::command]
pub async fn sorani_login_config() -> Result<Value, String> {
    api_call(reqwest::Method::GET, "/auth/login/config", &[], None, None).await
}

#[tauri::command]
pub async fn sorani_register_config() -> Result<Value, String> {
    api_call(reqwest::Method::GET, "/auth/register/config", &[], None, None).await
}

#[tauri::command]
pub async fn sorani_captcha(scene: Option<String>) -> Result<Value, String> {
    let sc = valid_scene(scene.as_deref().unwrap_or("login"));
    let row = api_call(
        reqwest::Method::POST,
        "/auth/behavior-captcha/generate",
        &[("scene", sc)],
        Some(json!({})),
        None,
    )
    .await?;
    let kind = row.get("type").and_then(|v| v.as_str()).unwrap_or("");
    if kind != "SLIDER" {
        return Err(format!("青空次元返回了暂不支持的验证方式（{kind}），请稍后重试"));
    }
    let id = row.get("id").and_then(|v| v.as_str()).unwrap_or("");
    let bg = row
        .get("backgroundImage")
        .and_then(|v| v.as_str())
        .unwrap_or("");
    let tpl = row
        .get("templateImage")
        .and_then(|v| v.as_str())
        .unwrap_or("");
    let bg_w = row
        .get("backgroundImageWidth")
        .and_then(|v| v.as_i64())
        .unwrap_or(0);
    let bg_h = row
        .get("backgroundImageHeight")
        .and_then(|v| v.as_i64())
        .unwrap_or(0);
    let tpl_w = row
        .get("templateImageWidth")
        .and_then(|v| v.as_i64())
        .unwrap_or(0);
    let tpl_h = row
        .get("templateImageHeight")
        .and_then(|v| v.as_i64())
        .unwrap_or(0);
    if !valid_captcha_id(id)
        || !bg.starts_with("data:image/")
        || !tpl.starts_with("data:image/")
        || bg_w <= 0
        || bg_h <= 0
        || tpl_w <= 0
        || tpl_h <= 0
    {
        return Err("青空次元验证码数据无效，请重试".into());
    }
    Ok(json!({
        "id": id,
        "backgroundImage": bg,
        "templateImage": tpl,
        "backgroundWidth": bg_w,
        "backgroundHeight": bg_h,
        "templateWidth": tpl_w,
        "templateHeight": tpl_h,
    }))
}

#[tauri::command]
pub async fn sorani_send_code(
    email: String,
    captcha_id: Option<String>,
    track: Option<Value>,
) -> Result<Value, String> {
    let email = email.trim().to_string();
    if email.is_empty() || !email.contains('@') {
        return Err("请输入有效的邮箱地址".into());
    }
    let mut body = serde_json::Map::new();
    body.insert("email".into(), json!(email));
    if let (Some(cid), Some(trk)) = (captcha_id.as_deref(), track.as_ref()) {
        if !cid.trim().is_empty() {
            let token = verify_captcha("register", cid, trk).await?;
            body.insert("captchaToken".into(), json!(token));
        }
    }
    api_call(
        reqwest::Method::POST,
        "/auth/send-verification-code",
        &[],
        Some(Value::Object(body)),
        None,
    )
    .await
}

#[tauri::command]
#[allow(clippy::too_many_arguments)]
pub async fn sorani_register(
    username: String,
    nickname: Option<String>,
    email: String,
    password: String,
    confirm_password: String,
    email_verification_code: Option<String>,
    invitation_code: Option<String>,
    captcha_id: Option<String>,
    track: Option<Value>,
) -> Result<Value, String> {
    let username = username.trim().to_string();
    let email = email.trim().to_string();
    if username.is_empty() || email.is_empty() || password.is_empty() || confirm_password.is_empty()
    {
        return Err("请完整填写用户名、邮箱、密码和确认密码".into());
    }
    if password != confirm_password {
        return Err("两次输入的密码不一致".into());
    }
    let mut body = serde_json::Map::new();
    body.insert("username".into(), json!(username));
    body.insert("email".into(), json!(email));
    body.insert("password".into(), json!(password));
    body.insert("confirmPassword".into(), json!(confirm_password));
    if let Some(nick) = nickname.map(|s| s.trim().to_string()).filter(|s| !s.is_empty()) {
        body.insert("nickname".into(), json!(nick));
    }
    if let Some(code) = email_verification_code
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
    {
        body.insert("emailVerificationCode".into(), json!(code));
    }
    if let Some(inv) = invitation_code
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
    {
        body.insert("invitationCode".into(), json!(inv));
    }
    if let (Some(cid), Some(trk)) = (captcha_id.as_deref(), track.as_ref()) {
        if !cid.trim().is_empty() {
            let token = verify_captcha("register", cid, trk).await?;
            body.insert("captchaToken".into(), json!(token));
        }
    }
    api_call(
        reqwest::Method::POST,
        "/auth/register",
        &[],
        Some(Value::Object(body)),
        None,
    )
    .await
}

#[tauri::command]
pub async fn sorani_login(
    app: AppHandle,
    identifier: String,
    password: String,
    captcha_id: Option<String>,
    track: Option<Value>,
) -> Result<Value, String> {
    let identifier = identifier.trim().to_string();
    if identifier.is_empty() || identifier.len() > 128 {
        return Err("请输入青空次元用户名或邮箱".into());
    }
    if password.is_empty() || password.len() > 128 {
        return Err("请输入青空次元密码".into());
    }
    let mut body = serde_json::Map::new();
    body.insert("identifier".into(), json!(identifier));
    body.insert("password".into(), json!(password));
    if let (Some(cid), Some(trk)) = (captcha_id.as_deref(), track.as_ref()) {
        if !cid.trim().is_empty() {
            let token = verify_captcha("login", cid, trk).await?;
            body.insert("captchaToken".into(), json!(token));
        }
    }
    let data = api_call(
        reqwest::Method::POST,
        "/auth/login",
        &[],
        Some(Value::Object(body)),
        None,
    )
    .await?;
    let fallback_email = if identifier.contains('@') {
        identifier.as_str()
    } else {
        ""
    };
    let sess = session_from_login(&data, &identifier, fallback_email)?;
    {
        let _guard = session_lock().lock().unwrap_or_else(|e| e.into_inner());
        save_session(&app, &sess);
    }
    Ok(status_json(&sess))
}

#[tauri::command]
pub async fn sorani_logout(app: AppHandle) -> Result<Value, String> {
    let old_access = {
        let _guard = session_lock().lock().unwrap_or_else(|e| e.into_inner());
        let sess = load_session(&app);
        save_session(&app, &SoraniSession::default());
        sess.access_token
    };
    if !old_access.is_empty() {
        let _ = api_call(
            reqwest::Method::POST,
            "/auth/logout",
            &[],
            None,
            Some(&old_access),
        )
        .await;
    }
    Ok(json!({ "loggedIn": false, "name": "", "email": "" }))
}

// ───────────────────────── 在线源直链播放 ─────────────────────────

/// 从青空播放页 URL（`https://www.sorani.net/anime/mal/<video_id>/episode/<order>`）
/// 解析 `(video_id, episode_order)`。
pub fn parse_episode_page_url(page_url: &str) -> Option<(String, String)> {
    let parsed = url::Url::parse(page_url).ok()?;
    let segs: Vec<&str> = parsed.path_segments()?.collect();
    // ["anime", "mal", "<video_id>", "episode", "<order>"]
    let ep_pos = segs.iter().position(|s| *s == "episode")?;
    if ep_pos < 1 || ep_pos + 1 >= segs.len() {
        return None;
    }
    let video_id = segs[ep_pos - 1].trim();
    let order = segs[ep_pos + 1].trim();
    if video_id.is_empty() || order.is_empty() {
        return None;
    }
    Some((video_id.to_string(), order.to_string()))
}

fn match_episode_id(detail: &Value, target_order: &str) -> Option<String> {
    let eps = detail.get("episodes")?.as_array()?;
    let want_num = target_order.parse::<f64>().ok();
    for ep in eps {
        let enabled = ep.get("enabled").and_then(|v| v.as_bool()).unwrap_or(true);
        if !enabled {
            continue;
        }
        let ep_order = ep.get("episodeOrder");
        let matched = match (want_num, ep_order) {
            (Some(w), Some(Value::Number(n))) => n
                .as_f64()
                .map(|x| (x - w).abs() < 1e-6)
                .unwrap_or(false),
            (_, Some(Value::String(s))) => s.trim() == target_order,
            _ => false,
        };
        if matched {
            let id = ep
                .get("episodeId")
                .or_else(|| ep.get("id"))
                .map(|v| match v {
                    Value::String(s) => s.trim().to_string(),
                    Value::Number(n) => n.to_string(),
                    _ => String::new(),
                })
                .unwrap_or_default();
            if !id.is_empty() {
                return Some(id);
            }
        }
    }
    None
}

fn login_rejected(row: &Value) -> bool {
    let can_play = row.get("canPlay").and_then(|v| v.as_bool()).unwrap_or(true);
    let msg = row.get("message").and_then(|v| v.as_str()).unwrap_or("");
    !can_play && msg.contains("登录")
}

/// 将 `webrs` 的 `sorani` 播放页 URL 直解为播放直链（`m3u8` / `mp4`）。
pub async fn resolve_episode_play_url(app: &AppHandle, page_url: &str) -> Result<String, String> {
    let (video_id, ep_order) = parse_episode_page_url(page_url)
        .ok_or_else(|| "无法从青空播放页提取剧集编号".to_string())?;
    let detail = api_call(
        reqwest::Method::GET,
        &format!("/video/{}", urlencoding::encode(&video_id)),
        &[],
        None,
        None,
    )
    .await?;
    let episode_id = match_episode_id(&detail, &ep_order)
        .ok_or_else(|| format!("青空次元未找到第 {ep_order} 集对应分集 ID"))?;

    let mut token = ensure_access_token(app).await?;
    let route = format!("/video/episode/{}/play", urlencoding::encode(&episode_id));
    let mut row = api_call(
        reqwest::Method::GET,
        &route,
        &[("lineCode", DEFAULT_LINE_CODE)],
        None,
        if token.is_empty() { None } else { Some(&token) },
    )
    .await?;

    if !token.is_empty() && login_rejected(&row) {
        let sess = {
            let _guard = session_lock().lock().unwrap_or_else(|e| e.into_inner());
            load_session(app)
        };
        if session_usable(&sess) {
            let renewed = refresh_session(app, &sess).await?;
            token = renewed.access_token;
            row = api_call(
                reqwest::Method::GET,
                &route,
                &[("lineCode", DEFAULT_LINE_CODE)],
                None,
                Some(&token),
            )
            .await?;
        }
    }

    if row.get("canPlay").and_then(|v| v.as_bool()) == Some(false) {
        if login_rejected(&row) {
            return Err(if token.is_empty() {
                "青空次元需要登录后才能播放，请在 设置 → 源 → 点播源 中登录或注册青空账号".into()
            } else {
                "青空次元登录已失效，请在 设置 → 源 → 点播源 中重新登录".into()
            });
        }
        let msg = row
            .get("message")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("该分集暂不可播放");
        return Err(format!("青空次元：{msg}"));
    }

    let play_url = row
        .get("playUrl")
        .or_else(|| row.get("url"))
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .ok_or_else(|| format!("青空次元该分集暂无可用播放地址（线路 {DEFAULT_LINE_CODE}）"))?;
    Ok(play_url.to_string())
}
