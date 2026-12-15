//! MDBList 多平台评分客户端（走自建中转服务统一缓存）。
//!
//! 架构对齐 `trakt.rs` / `tmdb.rs`：
//!   · 主端点 + workers.dev 兜底，支持环境变量 `FNTV_MDBLIST_ENDPOINT` 覆盖（逗号分隔）；
//!   · 准入签名复用 `mirror_sign::bgm_secret()`（`FNTV_BGM_SECRET`）；
//!   · 非官方构建（无密钥）静默返回空数组，不打自建服务器、不报错打扰用户；
//!   · 本地复用 `disk_cache`（24h TTL）+ 失败短时冷却（5min），避免重复请求。

use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};

use crate::{disk_cache, mirror_sign};

/// 自建 MDBList 中转主址 + workers.dev 兜底址（可通过 `FNTV_MDBLIST_ENDPOINT` 覆盖）。
const DEFAULT_MDBLIST_ENDPOINTS: &str =
    "https://mdblist.690075.xyz,https://anibox-mdblist-mirror.122983191.workers.dev";

const CONNECT_TIMEOUT_SECS: u64 = 6;
const HTTP_TIMEOUT_SECS: u64 = 12;
const CACHE_TTL_SECS: u64 = 24 * 3600;
const FAIL_COOLDOWN_SECS: u64 = 5 * 60;

fn http_client() -> Result<&'static reqwest::Client, String> {
    static CLIENT: OnceLock<Result<reqwest::Client, String>> = OnceLock::new();
    CLIENT
        .get_or_init(|| {
            reqwest::Client::builder()
                .connect_timeout(Duration::from_secs(CONNECT_TIMEOUT_SECS))
                .timeout(Duration::from_secs(HTTP_TIMEOUT_SECS))
                .user_agent("AniBox/4.5 (+https://github.com/FNOSP/AniBox)")
                .build()
                .map_err(|e| format!("mdblist http client init failed: {e}"))
        })
        .as_ref()
        .map_err(|e| e.clone())
}

fn fail_cooldown_map() -> &'static Mutex<HashMap<String, Instant>> {
    static MAP: OnceLock<Mutex<HashMap<String, Instant>>> = OnceLock::new();
    MAP.get_or_init(|| Mutex::new(HashMap::new()))
}

fn in_fail_cooldown(cache_key: &str) -> bool {
    let Ok(mut map) = fail_cooldown_map().lock() else {
        return false;
    };
    if let Some(&ts) = map.get(cache_key) {
        if ts.elapsed().as_secs() < FAIL_COOLDOWN_SECS {
            return true;
        }
        map.remove(cache_key);
    }
    false
}

fn mark_fail_cooldown(cache_key: &str) {
    if let Ok(mut map) = fail_cooldown_map().lock() {
        if map.len() > 256 {
            map.retain(|_, ts| ts.elapsed().as_secs() < FAIL_COOLDOWN_SECS);
        }
        map.insert(cache_key.to_string(), Instant::now());
    }
}

fn parse_endpoints(raw: &str) -> Vec<String> {
    raw.split(',')
        .map(|s| s.trim().trim_end_matches('/').to_string())
        .filter(|s| !s.is_empty())
        .collect()
}

fn endpoints() -> Vec<String> {
    if let Ok(env_val) = std::env::var("FNTV_MDBLIST_ENDPOINT") {
        let list = parse_endpoints(&env_val);
        if !list.is_empty() {
            return list;
        }
    }
    parse_endpoints(DEFAULT_MDBLIST_ENDPOINTS)
}

fn normalize_media_type(raw: &str) -> Option<&'static str> {
    match raw.trim().to_ascii_lowercase().as_str() {
        "movie" | "film" => Some("movie"),
        "tv" | "show" | "series" => Some("show"),
        _ => None,
    }
}

fn empty_response(tmdb_id: u64, media_type: &str, configured: bool) -> Value {
    json!({
        "ok": false,
        "configured": configured,
        "tmdbId": tmdb_id,
        "mediaType": media_type,
        "ratings": [],
    })
}

/// 获取指定 TMDB 条目的多平台聚合评分（TMDB / IMDb / 烂番茄 / Letterboxd / Trakt）。
#[tauri::command]
pub async fn mdblist_ratings(tmdb_id: u64, media_type: String) -> Result<Value, String> {
    let Some(kind) = normalize_media_type(&media_type) else {
        return Ok(empty_response(tmdb_id, &media_type, true));
    };
    if tmdb_id == 0 {
        return Ok(empty_response(tmdb_id, kind, true));
    }

    let Some(secret) = mirror_sign::bgm_secret() else {
        return Ok(empty_response(tmdb_id, kind, false));
    };

    let cache_key = format!("json:mdblist:{kind}:{tmdb_id}");
    if let Some(cached) = disk_cache::json_get(&cache_key, CACHE_TTL_SECS) {
        return Ok(cached);
    }

    if in_fail_cooldown(&cache_key) {
        return Ok(empty_response(tmdb_id, kind, true));
    }

    let client = http_client()?;
    let path = format!("/tmdb/{kind}/{tmdb_id}");

    for base in endpoints() {
        let url = format!("{base}{path}");
        let req = mirror_sign::apply_auth(client.get(&url), &secret, "GET", &path, "");
        match req.send().await {
            Ok(resp) if resp.status().is_success() => {
                if let Ok(mut val) = resp.json::<Value>().await {
                    if let Some(obj) = val.as_object_mut() {
                        obj.entry("configured").or_insert(Value::Bool(true));
                    }
                    disk_cache::json_put(&cache_key, &val);
                    return Ok(val);
                }
            }
            Ok(resp) => {
                let code = resp.status().as_u16();
                // 401/403 属于配置或签名错误，直接尝试下一个端点或结束
                if code == 400 || code == 404 {
                    break;
                }
            }
            Err(_) => {
                // 网络异常，尝试下一个兜底端点
                continue;
            }
        }
    }

    mark_fail_cooldown(&cache_key);
    Ok(empty_response(tmdb_id, kind, true))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalize_media_type_maps_tv_and_movie() {
        assert_eq!(normalize_media_type("movie"), Some("movie"));
        assert_eq!(normalize_media_type("Movie"), Some("movie"));
        assert_eq!(normalize_media_type("tv"), Some("show"));
        assert_eq!(normalize_media_type("show"), Some("show"));
        assert_eq!(normalize_media_type("series"), Some("show"));
        assert_eq!(normalize_media_type("unknown"), None);
    }

    #[test]
    fn parse_endpoints_trims_slashes() {
        let list = parse_endpoints(" https://mdblist.690075.xyz/ , https://a.workers.dev ");
        assert_eq!(
            list,
            vec![
                "https://mdblist.690075.xyz".to_string(),
                "https://a.workers.dev".to_string()
            ]
        );
    }
}
