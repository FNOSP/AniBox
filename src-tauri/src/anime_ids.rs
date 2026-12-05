//! 跨站动漫 ID 桥接引擎（BGM ↔ AniList ↔ MAL ↔ TMDB）+ AniSkip 兜底查询。
//!
//! 解决的核心问题：
//!   1. **消除 TMDB 假落空**：Bangumi 的第 2/3 季、OVA、剧场版或译名差异条目往往搜不到 TMDB；
//!      通过 `BGM 标题/原名 → AniList（一次拿 anilist_id + mal_id + bannerImage）→ Fribb/anime-lists`
//!      可 O(1) 精确拿到 `tmdb_id`、`media_type`、`tmdb_season` 与 `episode_offset`。
//!   2. **纯 BGM 高清横图补齐**：TMDB 确实无条目时，AniList `bannerImage` 可直接补齐高清横图。
//!   3. **mpv AniSkip 精确跳 OP/ED**：即便无 TMDB 条目，也能拿到 `mal_id` 下发给 `smart_skip`，
//!      触发 AniSkip 社区精确片头/片尾跳过。

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::{OnceLock, RwLock};
use std::time::Duration;

use crate::disk_cache;

/// Fribb/anime-lists 静态映射表（jsDelivr 主址 + GitHub Raw 兜底）。
const FRIBB_URLS: &[&str] = &[
    "https://cdn.jsdelivr.net/gh/Fribb/anime-lists@master/anime-list-full.json",
    "https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json",
];
const FRIBB_CACHE_KEY: &str = "json:anime_ids:fribb_full:v1";
const FRIBB_TTL_SECS: u64 = 7 * 24 * 3600;
const FRIBB_TIMEOUT_SECS: u64 = 18;

const ANISKIP_BASE: &str = "https://api.aniskip.com/v2/skip-times";
const ANISKIP_TTL_SECS: u64 = 24 * 3600;

/// 单条跨站 ID 映射记录（精简自 Fribb/anime-lists，剔除无用字段以控制内存占用）。
#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct AnimeIdEntry {
    pub anilist_id: i64,
    pub mal_id: i64,
    pub tmdb_id: i64,
    /// `"tv"` | `"movie"` | `""`
    pub media_type: String,
    pub tmdb_season: u32,
    pub episode_offset: u32,
    pub imdb_id: String,
}

/// 跨站桥接完整结果（兼含 AniList 横图/高清封面，供详情页、刮削与播放器复用）。
#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AnimeBridgeResult {
    pub anilist_id: i64,
    pub mal_id: i64,
    pub tmdb_id: i64,
    pub media_type: String,
    pub tmdb_season: u32,
    pub episode_offset: u32,
    pub imdb_id: String,
    pub banner_image: String,
    pub cover_image: String,
    pub title_native: String,
    pub title_romaji: String,
    pub title_english: String,
}

#[derive(Default)]
pub struct FribbIndex {
    pub by_anilist: HashMap<i64, AnimeIdEntry>,
    pub by_mal: HashMap<i64, AnimeIdEntry>,
    pub by_tmdb_tv: HashMap<i64, Vec<AnimeIdEntry>>,
    pub by_tmdb_movie: HashMap<i64, AnimeIdEntry>,
}

impl FribbIndex {
    pub fn lookup_by_anilist_or_mal(&self, anilist_id: i64, mal_id: i64) -> Option<AnimeIdEntry> {
        if anilist_id > 0 {
            if let Some(hit) = self.by_anilist.get(&anilist_id) {
                return Some(hit.clone());
            }
        }
        if mal_id > 0 {
            if let Some(hit) = self.by_mal.get(&mal_id) {
                return Some(hit.clone());
            }
        }
        None
    }

    /// 按 TMDB ID 与季号反查最匹配的 MAL ID（供 mpv AniSkip 使用）。
    pub fn lookup_mal_by_tmdb(&self, tmdb_id: i64, season: u32, is_movie: bool) -> Option<AnimeIdEntry> {
        if tmdb_id <= 0 {
            return None;
        }
        if is_movie {
            if let Some(m) = self.by_tmdb_movie.get(&tmdb_id) {
                if m.mal_id > 0 {
                    return Some(m.clone());
                }
            }
        }
        if let Some(list) = self.by_tmdb_tv.get(&tmdb_id) {
            let want = season.max(1);
            // 优先精确季号且无集号偏移的主季条目
            if let Some(exact) = list
                .iter()
                .find(|e| e.mal_id > 0 && e.tmdb_season == want && e.episode_offset == 0)
            {
                return Some(exact.clone());
            }
            if let Some(exact_any) = list.iter().find(|e| e.mal_id > 0 && e.tmdb_season == want) {
                return Some(exact_any.clone());
            }
            // 回退第一条带 mal_id 的记录（部分长番全并入 TMDB 第 1 季）
            if let Some(first) = list.iter().find(|e| e.mal_id > 0) {
                return Some(first.clone());
            }
        }
        if !is_movie {
            if let Some(m) = self.by_tmdb_movie.get(&tmdb_id) {
                if m.mal_id > 0 {
                    return Some(m.clone());
                }
            }
        }
        None
    }
}

fn as_i64(v: Option<&Value>) -> i64 {
    match v {
        Some(Value::Number(n)) => n.as_i64().unwrap_or(0),
        Some(Value::String(s)) => s.trim().parse::<i64>().unwrap_or(0),
        _ => 0,
    }
}

/// 解析单条 Fribb 记录里的 `themoviedb_id`（支持 `{"tv": 209867}`、`{"movie": 123}`、数字或字符串）。
fn extract_tmdb_pair(v: &Value) -> (i64, String) {
    let type_hint = v
        .get("type")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_ascii_uppercase();
    let default_mt = if type_hint == "MOVIE" { "movie" } else { "tv" };

    match v.get("themoviedb_id") {
        Some(Value::Object(map)) => {
            let tv_id = as_i64(map.get("tv"));
            if tv_id > 0 {
                return (tv_id, "tv".to_string());
            }
            let mv_id = as_i64(map.get("movie"));
            if mv_id > 0 {
                return (mv_id, "movie".to_string());
            }
            (0, String::new())
        }
        Some(other) => {
            let id = as_i64(Some(other));
            if id > 0 {
                (id, default_mt.to_string())
            } else {
                (0, String::new())
            }
        }
        None => (0, String::new()),
    }
}

fn extract_imdb_id(v: &Value) -> String {
    match v.get("imdb_id") {
        Some(Value::String(s)) => s.trim().to_string(),
        Some(Value::Array(arr)) => arr
            .iter()
            .filter_map(|x| x.as_str().map(str::trim))
            .find(|s| s.starts_with("tt"))
            .unwrap_or("")
            .to_string(),
        _ => String::new(),
    }
}

/// 将 Fribb `anime-list-full.json` 原文解析成内存 O(1) 索引表（纯函数，便于单测）。
pub fn parse_fribb_json(raw: &str) -> Result<FribbIndex, String> {
    let val: Value = serde_json::from_str(raw).map_err(|e| format!("解析 Fribb JSON 失败: {e}"))?;
    parse_fribb_value(&val)
}

fn parse_fribb_value(val: &Value) -> Result<FribbIndex, String> {
    let Some(items) = val.as_array() else {
        return Err("Fribb 数据不是数组".to_string());
    };
    let mut idx = FribbIndex::default();
    for item in items {
        let anilist_id = as_i64(item.get("anilist_id"));
        let mal_id = as_i64(item.get("mal_id"));
        let (tmdb_id, media_type) = extract_tmdb_pair(item);
        if anilist_id <= 0 && mal_id <= 0 && tmdb_id <= 0 {
            continue;
        }
        let tmdb_season = item
            .get("season")
            .and_then(|s| s.get("tmdb").or_else(|| s.get("tvdb")))
            .and_then(|x| x.as_u64())
            .unwrap_or(0) as u32;
        let episode_offset = item
            .get("episode_offset")
            .and_then(|s| s.get("tmdb"))
            .and_then(|x| x.as_u64())
            .unwrap_or(0) as u32;
        let entry = AnimeIdEntry {
            anilist_id,
            mal_id,
            tmdb_id,
            media_type: media_type.clone(),
            tmdb_season,
            episode_offset,
            imdb_id: extract_imdb_id(item),
        };
        if anilist_id > 0 {
            idx.by_anilist.entry(anilist_id).or_insert_with(|| entry.clone());
        }
        if mal_id > 0 {
            idx.by_mal.entry(mal_id).or_insert_with(|| entry.clone());
        }
        if tmdb_id > 0 {
            if media_type == "movie" {
                idx.by_tmdb_movie.entry(tmdb_id).or_insert(entry);
            } else {
                idx.by_tmdb_tv.entry(tmdb_id).or_default().push(entry);
            }
        }
    }
    for list in idx.by_tmdb_tv.values_mut() {
        list.sort_by_key(|e| (e.tmdb_season, e.episode_offset, e.mal_id));
    }
    Ok(idx)
}

static FRIBB_MEM: OnceLock<RwLock<Option<std::sync::Arc<FribbIndex>>>> = OnceLock::new();
static FRIBB_FETCH_LOCK: OnceLock<tokio::sync::Mutex<()>> = OnceLock::new();

fn mem_slot() -> &'static RwLock<Option<std::sync::Arc<FribbIndex>>> {
    FRIBB_MEM.get_or_init(|| RwLock::new(None))
}

fn http_client(timeout_secs: u64) -> reqwest::Client {
    reqwest::Client::builder()
        .timeout(Duration::from_secs(timeout_secs))
        .user_agent("AniBox/4.6 (https://github.com/FNOSP/AniBox)")
        .build()
        .expect("anime_ids client build")
}

/// 获取内存/磁盘缓存的 Fribb 跨站索引；网络失败时返回 None（绝不阻塞主流程）。
pub async fn get_fribb_index() -> Option<std::sync::Arc<FribbIndex>> {
    if let Ok(g) = mem_slot().read() {
        if let Some(ref arc) = *g {
            return Some(arc.clone());
        }
    }

    // 单飞互斥，避免并发刮削或详情页同时触发多次 7MB JSON 下载
    let _guard = FRIBB_FETCH_LOCK
        .get_or_init(|| tokio::sync::Mutex::new(()))
        .lock()
        .await;

    if let Ok(g) = mem_slot().read() {
        if let Some(ref arc) = *g {
            return Some(arc.clone());
        }
    }

    // ① 先读 7 天磁盘缓存（Fribb 约 7MB，直接存原始字节文本避免 Value 二次展开）
    let now_s = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    if let Some((v, _, created)) = disk_cache::json_get_full(FRIBB_CACHE_KEY) {
        if now_s.saturating_sub(created) <= FRIBB_TTL_SECS {
            if let Ok(parsed) = parse_fribb_value(&v) {
                let arc = std::sync::Arc::new(parsed);
                if let Ok(mut g) = mem_slot().write() {
                    *g = Some(arc.clone());
                }
                return Some(arc);
            }
        }
    }

    // ② 网络拉取（jsDelivr → GitHub Raw）
    let cli = http_client(FRIBB_TIMEOUT_SECS);
    for url in FRIBB_URLS {
        let Ok(resp) = cli.get(*url).send().await else {
            continue;
        };
        if !resp.status().is_success() {
            continue;
        }
        let Ok(text) = resp.text().await else {
            continue;
        };
        if let Ok(parsed) = parse_fribb_json(&text) {
            disk_cache::put(FRIBB_CACHE_KEY, "application/json", text.as_bytes());
            let arc = std::sync::Arc::new(parsed);
            if let Ok(mut g) = mem_slot().write() {
                *g = Some(arc.clone());
            }
            return Some(arc);
        }
    }

    // ③ 网络全挂时退回过期磁盘缓存（旧表仍覆盖绝大部分番剧）
    if let Some((v, _, _)) = disk_cache::json_get_full(FRIBB_CACHE_KEY) {
        if let Ok(parsed) = parse_fribb_value(&v) {
            let arc = std::sync::Arc::new(parsed);
            if let Ok(mut g) = mem_slot().write() {
                *g = Some(arc.clone());
            }
            return Some(arc);
        }
    }
    None
}

/// 给定一组候选标题（优先日文原名 / 英文名 / 中文名），经 AniList + Fribb 桥接出完整跨站 ID 与高清横图。
pub async fn resolve_by_titles(titles: &[String], year: u32) -> Option<AnimeBridgeResult> {
    let al = crate::anilist::lookup_media_by_titles(titles, year).await?;
    let mut out = AnimeBridgeResult {
        anilist_id: al.anilist_id,
        mal_id: al.mal_id,
        banner_image: al.banner_image,
        cover_image: al.cover_image,
        title_native: al.title_native,
        title_romaji: al.title_romaji,
        title_english: al.title_english,
        ..Default::default()
    };

    if let Some(idx) = get_fribb_index().await {
        if let Some(hit) = idx.lookup_by_anilist_or_mal(out.anilist_id, out.mal_id) {
            if out.anilist_id == 0 {
                out.anilist_id = hit.anilist_id;
            }
            if out.mal_id == 0 {
                out.mal_id = hit.mal_id;
            }
            out.tmdb_id = hit.tmdb_id;
            out.media_type = hit.media_type;
            out.tmdb_season = hit.tmdb_season;
            out.episode_offset = hit.episode_offset;
            out.imdb_id = hit.imdb_id;
        }
    }
    Some(out)
}

/// 播放起播异步补齐 `(mal_id, optional_tmdb_id)` 供 mpv `smart_skip` 使用（支持无 TMDB 的纯 BGM 动漫）。
pub async fn resolve_skip_ids_for_play(
    tmdb_id: &str,
    season: i64,
    is_movie: bool,
    title: &str,
    original_title: &str,
) -> (i64, String) {
    let tmdb_num = tmdb_id.trim().parse::<i64>().unwrap_or(0);
    if tmdb_num > 0 {
        if let Some(idx) = get_fribb_index().await {
            if let Some(hit) = idx.lookup_mal_by_tmdb(tmdb_num, season.max(1) as u32, is_movie) {
                return (hit.mal_id, tmdb_num.to_string());
            }
        }
    }

    let mut titles: Vec<String> = Vec::new();
    for raw in [original_title, title] {
        let s = raw.trim();
        if !s.is_empty() && !titles.iter().any(|x| x == s) {
            titles.push(s.to_string());
        }
    }
    if titles.is_empty() {
        return (0, tmdb_id.trim().to_string());
    }
    if let Some(bridge) = resolve_by_titles(&titles, 0).await {
        let resolved_tmdb = if tmdb_num > 0 {
            tmdb_num.to_string()
        } else if bridge.tmdb_id > 0 {
            bridge.tmdb_id.to_string()
        } else {
            String::new()
        };
        return (bridge.mal_id, resolved_tmdb);
    }
    (0, tmdb_id.trim().to_string())
}

/// 前端调用入口：按候选标题（BGM 日文原名/中文名/别名）查跨站 ID（tmdbId/malId/anilistId）与 AniList 高清横图。
#[tauri::command]
pub async fn anime_bridge_lookup(titles: Vec<String>, year: Option<u32>) -> Result<Value, String> {
    let clean: Vec<String> = titles
        .into_iter()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .collect();
    if clean.is_empty() {
        return Ok(json!({ "found": false }));
    }
    match resolve_by_titles(&clean, year.unwrap_or(0)).await {
        Some(res) => Ok(json!({
            "found": true,
            "anilistId": res.anilist_id,
            "malId": res.mal_id,
            "tmdbId": res.tmdb_id,
            "mediaType": res.media_type,
            "tmdbSeason": res.tmdb_season,
            "episodeOffset": res.episode_offset,
            "imdbId": res.imdb_id,
            "bannerImage": res.banner_image,
            "coverImage": res.cover_image,
            "titleNative": res.title_native,
            "titleRomaji": res.title_romaji,
            "titleEnglish": res.title_english,
        })),
        None => Ok(json!({ "found": false })),
    }
}

/// 查询 AniSkip OP/ED 精确跳过区间（秒），24h 磁盘缓存。
#[tauri::command]
pub async fn aniskip_times(mal_id: i64, episode: u32) -> Result<Value, String> {
    if mal_id <= 0 || episode == 0 {
        return Ok(json!({ "found": false, "results": [] }));
    }
    let key = format!("json:aniskip:v2|{mal_id}|{episode}");
    if let Some(v) = disk_cache::json_get(&key, ANISKIP_TTL_SECS) {
        return Ok(v);
    }
    let url = format!("{ANISKIP_BASE}/{mal_id}/{episode}?types=op&types=ed&episodeLength=0");
    let resp = http_client(8)
        .get(&url)
        .send()
        .await
        .map_err(|e| format!("AniSkip 请求失败: {e}"))?;
    if resp.status().as_u16() == 404 {
        let empty = json!({ "found": false, "results": [] });
        disk_cache::json_put(&key, &empty);
        return Ok(empty);
    }
    if !resp.status().is_success() {
        return Err(format!("AniSkip HTTP {}", resp.status().as_u16()));
    }
    let doc: Value = resp
        .json()
        .await
        .map_err(|e| format!("AniSkip 响应解析失败: {e}"))?;
    disk_cache::json_put(&key, &doc);
    Ok(doc)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_fribb_handles_object_and_scalar_tmdb_ids() {
        let sample = r#"[
            {
                "type": "TV",
                "anilist_id": 154587,
                "mal_id": 52991,
                "imdb_id": ["tt22248376"],
                "themoviedb_id": {"tv": 209867},
                "season": {"tvdb": 1, "tmdb": 1}
            },
            {
                "type": "TV",
                "anilist_id": 182255,
                "mal_id": 59978,
                "themoviedb_id": {"tv": 209867},
                "season": {"tvdb": 2, "tmdb": 1},
                "episode_offset": {"tmdb": 28}
            },
            {
                "type": "MOVIE",
                "anilist_id": 199,
                "mal_id": 199,
                "themoviedb_id": 129
            }
        ]"#;
        let idx = parse_fribb_json(sample).expect("parse ok");

        let s1 = idx.lookup_by_anilist_or_mal(154587, 0).expect("s1 hit");
        assert_eq!(s1.tmdb_id, 209867);
        assert_eq!(s1.media_type, "tv");
        assert_eq!(s1.mal_id, 52991);
        assert_eq!(s1.tmdb_season, 1);
        assert_eq!(s1.imdb_id, "tt22248376");

        let s2 = idx.lookup_by_anilist_or_mal(0, 59978).expect("s2 hit");
        assert_eq!(s2.tmdb_id, 209867);
        assert_eq!(s2.episode_offset, 28);

        let mv = idx.lookup_by_anilist_or_mal(199, 199).expect("movie hit");
        assert_eq!(mv.tmdb_id, 129);
        assert_eq!(mv.media_type, "movie");

        // 反向按 TMDB 查 MAL（第 1 季优先无偏移主季条目）
        let rev = idx.lookup_mal_by_tmdb(209867, 1, false).expect("rev hit");
        assert_eq!(rev.mal_id, 52991);
        let rev_mv = idx.lookup_mal_by_tmdb(129, 1, true).expect("rev movie hit");
        assert_eq!(rev_mv.mal_id, 199);
    }
}
