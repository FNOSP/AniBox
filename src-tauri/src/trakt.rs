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
use std::sync::OnceLock;
use std::time::Duration;
use tauri::{AppHandle, Manager};

use crate::config::{seal, unseal};
use crate::{disk_cache, tmdb};

pub(crate) const TRAKT_API: &str = "https://api.trakt.tv";
pub(crate) const TRAKT_AUTH: &str = "https://auth.trakt.tv";

/// AniBox 官方应用 Client ID（Trakt 开发者后台 Production App ID 279547，审核即批）。
/// 公开标识符，设备授权流无需 Client Secret。
pub(crate) const BUILTIN_CLIENT_ID: &str = "T6sdwAyHzJGBOZNMiyfrb_7sTy2bRCuXhQdl1YMA-wE";

const SESSION_FILE: &str = "trakt-session.json";
const HTTP_TIMEOUT_SECS: u64 = 12;
const DISCOVER_TTL_SECS: u64 = 3 * 24 * 3600;
const ENRICH_CONCURRENCY: usize = 6;

pub(crate) fn http() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent("AniBox/4.2 (trakt)")
            .connect_timeout(Duration::from_secs(5))
            .timeout(Duration::from_secs(HTTP_TIMEOUT_SECS))
            .build()
            .expect("trakt http client")
    })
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
    let Ok(resp) = http()
        .post(format!("{TRAKT_AUTH}/oauth/token"))
        .json(&payload)
        .send()
        .await
    else {
        return false;
    };
    let status = resp.status();
    let Ok(out) = resp.json::<Value>().await else {
        return false;
    };
    if !status.is_success() {
        if status.as_u16() == 400 || status.as_u16() == 401 {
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

/// 公开 GET（仅需 Client ID）。
pub(crate) async fn trakt_public_get(app: Option<&AppHandle>, path: &str) -> Result<Value, String> {
    let cid = app
        .map(|a| effective_client_id(&load_session(a)))
        .unwrap_or_else(|| BUILTIN_CLIENT_ID.to_string());
    let resp = http()
        .get(format!("{TRAKT_API}{path}"))
        .header("Content-Type", "application/json")
        .header("trakt-api-version", "2")
        .header("trakt-api-key", cid)
        .send()
        .await
        .map_err(|e| format!("Trakt 请求失败: {e}"))?;
    let status = resp.status();
    let text = resp.text().await.map_err(|e| format!("读取 Trakt 响应失败: {e}"))?;
    if status.as_u16() == 429 {
        return Err("Trakt 请求过于频繁，请稍后重试".into());
    }
    if !status.is_success() {
        return Err(format!("Trakt 返回错误（HTTP {status}）"));
    }
    if text.trim().is_empty() {
        return Ok(Value::Null);
    }
    serde_json::from_str(&text).map_err(|e| format!("解析 Trakt JSON 失败: {e}"))
}

/// 带用户授权调用 Trakt API（401 自动刷新一次重试；426=VIP only；420=限额）。
pub(crate) async fn trakt_authed_req(
    app: &AppHandle,
    method: reqwest::Method,
    path: &str,
    body: Option<&Value>,
) -> Result<(u16, Value), String> {
    let call = |tok: String, cid: String| {
        let method = method.clone();
        async move {
            let mut rb = http()
                .request(method, format!("{TRAKT_API}{path}"))
            .header("Content-Type", "application/json")
                .header("trakt-api-version", "2")
                .header("trakt-api-key", cid);
            if !tok.is_empty() {
                rb = rb.bearer_auth(tok);
            }
            if let Some(b) = body {
                rb = rb.json(b);
            }
            let resp = rb.send().await.map_err(|e| format!("Trakt 请求失败: {e}"))?;
            let code = resp.status().as_u16();
            let text = resp.text().await.unwrap_or_default();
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
    let resp = http()
        .post(format!("{TRAKT_AUTH}/oauth/device/code"))
        .json(&json!({ "client_id": cid }))
        .send()
        .await
        .map_err(|e| format!("请求设备码失败: {e}"))?;
    let status = resp.status();
    let val: Value = resp
        .json()
        .await
        .map_err(|e| format!("解析设备码响应失败: {e}"))?;
    if !status.is_success() {
        return Err(format!("获取 Trakt 设备码失败（HTTP {status}）"));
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
    let resp = http()
        .post(format!("{TRAKT_AUTH}/oauth/device/token"))
        .json(&payload)
        .send()
        .await
        .map_err(|e| format!("轮询授权状态失败: {e}"))?;
    let http_code = resp.status().as_u16();
    let val: Value = resp.json().await.unwrap_or(Value::Null);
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
        let _ = http()
            .post(format!("{TRAKT_AUTH}/oauth/revoke"))
            .json(&payload)
            .send()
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
