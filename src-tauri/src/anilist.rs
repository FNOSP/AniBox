//! [lc-1582] AniList **官方 GraphQL API**（`POST https://graphql.anilist.co`，免费、**无需 key**）
//! —— 只用来补 BGM 缺的「**具体放送时刻**」。
//!
//! 背景：BGM 的 /calendar 每条只有 `air_weekday`（星期）与 `air_date`（首播日），**没有"几点更新"**；
//! AniList 的 `Page.airingSchedules(airingAt_greater, airingAt_lesser, sort: TIME)` 一次就能拿到
//! **某一天**所有番的精确放送时刻（`airingAt` = UTC 秒）+ 集号。实测（2026-10-16）：
//! 药屋少女的呢喃 第3季 → 第 3 话 `airingAt=1792159200`（本地 22:00）。
//!
//! 为什么**直连、不走自建镜像**：实测本机（用户网络）可直连 `graphql.anilist.co`（不像 bgm/tmdb 被墙），
//! 且无需 key —— 走镜像只是多一跳。**失败时前端静默不显示时刻**（降级安全，不影响列表本身）。
//!
//! 条款（docs.anilist.co/guide/terms-of-use）：非商业免费；**禁止**把 API 当备份/存储服务、
//! **禁止大批量囤数据** ⇒ 我们只按"某一天"按需取 + 按天落盘缓存，绝不预抓整季/全站。
//! 限流：正常 90/分，**当前降级 30/分**（响应头 X-RateLimit-*）；超限 429 + Retry-After。
//! 所以：**一次拿一整天**（最多 4 页 × 50）、按天缓存。

use serde_json::{json, Value};
use std::sync::OnceLock;
use std::time::Duration;

use crate::disk_cache;

const ENDPOINT: &str = "https://graphql.anilist.co";
const REQ_TIMEOUT_SECS: u64 = 10;
/// 每页 50（AniList 上限）× 最多 4 页 = 200 条/天（一天的放送表通常十几~一百多条）
const PER_PAGE: usize = 50;
const MAX_PAGES: usize = 4;
/// 落盘 TTL：本地持久化保存 **3 天**。
const TTL_SECS: u64 = 3 * 24 * 3600;

const QUERY: &str = r#"
query ($a: Int, $b: Int, $p: Int) {
  Page(page: $p, perPage: 50) {
    pageInfo { hasNextPage }
    airingSchedules(airingAt_greater: $a, airingAt_lesser: $b, sort: TIME) {
      episode
      airingAt
      media { id title { native romaji english } }
    }
  }
}
"#;

/// [lc-1589] 往季番表查询：`Page.media(season, seasonYear, sort: POPULARITY_DESC)`。
/// 弹窗「总表查询」用（选年份 + 季度 → 该季番剧列表）。最多取 2 页（100 条，按人气排序足够）。
const SEASON_QUERY: &str = r#"
query ($y: Int, $s: MediaSeason, $p: Int) {
  Page(page: $p, perPage: 50) {
    pageInfo { hasNextPage }
    media(season: $s, seasonYear: $y, type: ANIME, sort: POPULARITY_DESC, isAdult: false) {
      id
      title { native romaji english }
      coverImage { medium }
      bannerImage
      episodes
      format
      status
      averageScore
      genres
    }
  }
}
"#;
const SEASON_MAX_PAGES: usize = 2;

fn client() -> reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT
        .get_or_init(|| {
            reqwest::Client::builder()
                .timeout(Duration::from_secs(REQ_TIMEOUT_SECS))
                .build()
                .unwrap_or_else(|_| reqwest::Client::new())
        })
        .clone()
}

/// 某一天的放送表：`[start, end)` 为**本地时区**的 Unix 秒（**前端算好传进来** —— 不在 Rust 侧碰时区）。
/// 返回 `{ start, end, count, pages, items: [{anilistId, episode, airingAt, titles:[native,romaji,english]}] }`。
/// 前端按**标题**把 items 匹配到 BGM 日历行上，行上显示「第 N 话 · HH:MM」。
#[tauri::command]
pub async fn anilist_day_schedule(start: i64, end: i64) -> Result<Value, String> {
    if end <= start {
        return Err("时间范围非法".to_string());
    }
    let key = format!("json:anilist:day:v1|{start}|{end}");
    if let Some(v) = disk_cache::json_get(&key, TTL_SECS) {
        return Ok(v);
    }
    // ⚠ 查询窗口要在"本地那一天"上**前后各放宽 18 小时**：BGM 按**日本放送日**分组，而 airingAt 是
    // 绝对时刻 —— 深夜番（JST 24:53 这类）会落到本地隔天（实测东京复仇者 → 本地次日 00:53）。
    // 放宽后命中率 6/14 → 7/14；每周一集，3 天窗口内同一部不会出现两条，按标题匹配不会挑错集。
    // 缓存键仍按**本地那一天**（放宽量是常量，同一天永远同一把键）。
    const PAD_SECS: i64 = 18 * 3600;
    let (q_start, q_end) = (start - PAD_SECS, end + PAD_SECS);
    let http = client();
    let mut items: Vec<Value> = Vec::new();
    let mut pages = 0usize;
    for p in 1..=MAX_PAGES {
        let body = json!({ "query": QUERY, "variables": { "a": q_start, "b": q_end, "p": p } });
        let resp = http
            .post(ENDPOINT)
            .header("content-type", "application/json")
            .header("accept", "application/json")
            .json(&body)
            .send()
            .await
            .map_err(|e| format!("AniList 连接失败：{e}"))?;
        let status = resp.status().as_u16();
        let v: Value = resp
            .json()
            .await
            .map_err(|e| format!("AniList 响应不是合法 JSON：{e}"))?;
        if status != 200 {
            let msg = v.get("errors").map(|e| e.to_string()).unwrap_or_default();
            return Err(format!(
                "AniList HTTP {status}：{}",
                crate::mirror_sign::truncate(&msg, 160)
            ));
        }
        let page = v.pointer("/data/Page");
        let arr = page
            .and_then(|p| p.get("airingSchedules"))
            .and_then(|a| a.as_array());
        let Some(arr) = arr else { break };
        for s in arr {
            let Some(at) = s.get("airingAt").and_then(|x| x.as_i64()) else {
                continue;
            };
            let media = s.get("media").cloned().unwrap_or(Value::Null);
            let t = media.get("title").cloned().unwrap_or(Value::Null);
            // 三种标题都给前端（日文原名 / 罗马音 / 英文）——BGM 侧的名字可能是日文原名或中文，
            // 由前端用归一化标题（全等→前缀）去匹配，多给几种能显著提高命中率。
            let titles: Vec<String> = ["native", "romaji", "english"]
                .iter()
                .filter_map(|k| t.get(*k).and_then(|x| x.as_str()))
                .filter(|s| !s.is_empty())
                .map(|s| s.to_string())
                .collect();
            items.push(json!({
                "anilistId": media.get("id").and_then(|x| x.as_i64()).unwrap_or(0),
                "episode": s.get("episode").and_then(|x| x.as_i64()).unwrap_or(0),
                "airingAt": at,
                "titles": titles,
            }));
        }
        pages = p;
        let more = page
            .and_then(|p| p.pointer("/pageInfo/hasNextPage"))
            .and_then(|b| b.as_bool())
            .unwrap_or(false);
        if !more || arr.len() < PER_PAGE {
            break;
        }
    }
    let out = json!({
        "start": start, "end": end, "qStart": q_start, "qEnd": q_end,
        "count": items.len(), "pages": pages, "items": items,
    });
    disk_cache::json_put(&key, &out);
    crate::libmpv::trace(&format!(
        "[anilist] 当日放送表 {start}..{end}（查 {q_start}..{q_end}）→ {} 条（{pages} 页）",
        items.len()
    ));
    Ok(out)
}

/// [lc-1589] **往季番表**：`Page.media(season, seasonYear, sort: POPULARITY_DESC)` ——
/// 弹窗「总表查询」用（选年份 + 季度 → 看该季番剧列表，数据即 AniList 的季度表）。
/// 缓存 `json:anilist:season:v2|{year}|{season}`，TTL 24h（往季基本定型；当季评分/状态还会动）。
/// [lc-1600] v1→v2：条目新增 `banner` 字段（bannerImage，游客模式首页横图用）。键升版强制重取 ——
/// 否则旧缓存里没有 banner，游客 hero 只能退化成糊封面。
#[tauri::command]
pub async fn anilist_season(year: i64, season: String) -> Result<Value, String> {
    let s = season.trim().to_ascii_uppercase();
    if !matches!(s.as_str(), "WINTER" | "SPRING" | "SUMMER" | "FALL") {
        return Err(format!("season 只支持 WINTER/SPRING/SUMMER/FALL：{season}"));
    }
    if !(1940..=2100).contains(&year) {
        return Err(format!("year 非法：{year}"));
    }
    let key = format!("json:anilist:season:v2|{year}|{s}");
    if let Some(v) = disk_cache::json_get(&key, TTL_SECS) {
        return Ok(v);
    }
    let http = client();
    let mut items: Vec<Value> = Vec::new();
    for p in 1..=SEASON_MAX_PAGES {
        let body = json!({ "query": SEASON_QUERY, "variables": { "y": year, "s": s, "p": p } });
        let resp = http
            .post(ENDPOINT)
            .header("content-type", "application/json")
            .header("accept", "application/json")
            .json(&body)
            .send()
            .await
            .map_err(|e| format!("AniList 连接失败：{e}"))?;
        let status = resp.status().as_u16();
        let v: Value = resp
            .json()
            .await
            .map_err(|e| format!("AniList 响应不是合法 JSON：{e}"))?;
        if status != 200 {
            let msg = v.get("errors").map(|e| e.to_string()).unwrap_or_default();
            return Err(format!(
                "AniList HTTP {status}：{}",
                crate::mirror_sign::truncate(&msg, 160)
            ));
        }
        let page = v.pointer("/data/Page");
        let arr = page.and_then(|p| p.get("media")).and_then(|a| a.as_array());
        let Some(arr) = arr else { break };
        for m in arr {
            let t = m.get("title").cloned().unwrap_or(Value::Null);
            let titles: Vec<String> = ["native", "romaji", "english"]
                .iter()
                .filter_map(|k| t.get(*k).and_then(|x| x.as_str()))
                .filter(|s| !s.is_empty())
                .map(|s| s.to_string())
                .collect();
            let genres: Vec<String> = m
                .get("genres")
                .and_then(|g| g.as_array())
                .map(|a| a.iter().filter_map(|x| x.as_str()).map(|s| s.to_string()).collect())
                .unwrap_or_default();
            items.push(json!({
                "anilistId": m.get("id").and_then(|x| x.as_i64()).unwrap_or(0),
                "titles": titles,
                "cover": m.pointer("/coverImage/medium").and_then(|x| x.as_str()).unwrap_or(""),
                // [lc-1600] 横图（bannerImage，可能为空）：游客模式首页轮播用它当 hero 横图
                "banner": m.get("bannerImage").and_then(|x| x.as_str()).unwrap_or(""),
                "episodes": m.get("episodes").and_then(|x| x.as_i64()).unwrap_or(0),
                "format": m.get("format").and_then(|x| x.as_str()).unwrap_or(""),
                "status": m.get("status").and_then(|x| x.as_str()).unwrap_or(""),
                "score": m.get("averageScore").and_then(|x| x.as_i64()).unwrap_or(0),
                "genres": genres,
            }));
        }
        let more = page
            .and_then(|p| p.pointer("/pageInfo/hasNextPage"))
            .and_then(|b| b.as_bool())
            .unwrap_or(false);
        if !more || arr.len() < PER_PAGE {
            break;
        }
    }
    let out = json!({ "year": year, "season": s, "count": items.len(), "items": items });
    disk_cache::json_put(&key, &out);
    crate::libmpv::trace(&format!("[anilist] 往季番表 {year} {s} → {} 条", items.len()));
    Ok(out)
}

/// 按标题查单条 AniList 媒体（同时拿到 `anilist_id`、`mal_id`、`bannerImage` 与高清封面）。
const MEDIA_LOOKUP_QUERY: &str = r#"
query ($s: String) {
  Page(page: 1, perPage: 6) {
    media(search: $s, type: ANIME) {
      id
      idMal
      title { native romaji english }
      synonyms
      bannerImage
      coverImage { extraLarge large }
      seasonYear
      startDate { year }
      format
      episodes
    }
  }
}
"#;

const MEDIA_LOOKUP_TTL_SECS: u64 = 7 * 24 * 3600;

/// AniList 单条媒体精简信息（供跨站 ID 桥接与纯 BGM 横图补齐复用）。
#[derive(Clone, Debug, Default, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AniListMediaInfo {
    pub anilist_id: i64,
    pub mal_id: i64,
    pub banner_image: String,
    pub cover_image: String,
    pub title_native: String,
    pub title_romaji: String,
    pub title_english: String,
    pub year: u32,
}

fn norm_al_title(s: &str) -> String {
    s.chars()
        .filter(|c| c.is_alphanumeric())
        .flat_map(|c| c.to_lowercase())
        .collect()
}

fn al_title_sim(a: &str, b: &str) -> f64 {
    let na = norm_al_title(a);
    let nb = norm_al_title(b);
    if na.is_empty() || nb.is_empty() {
        return 0.0;
    }
    if na == nb {
        return 1.0;
    }
    let ca: Vec<char> = na.chars().collect();
    let cb: Vec<char> = nb.chars().collect();
    let min_l = ca.len().min(cb.len());
    let max_l = ca.len().max(cb.len());
    if min_l >= 2 && (na.contains(&nb) || nb.contains(&na)) {
        return (0.72 + 0.25 * (min_l as f64 / max_l as f64)).min(0.96);
    }
    if ca.len() < 2 || cb.len() < 2 {
        return 0.0;
    }
    let mut bag: std::collections::HashMap<(char, char), usize> = Default::default();
    for w in ca.windows(2) {
        *bag.entry((w[0], w[1])).or_insert(0) += 1;
    }
    let mut overlap = 0usize;
    for w in cb.windows(2) {
        if let Some(c) = bag.get_mut(&(w[0], w[1])) {
            if *c > 0 {
                overlap += 1;
                *c -= 1;
            }
        }
    }
    (2.0 * overlap as f64) / ((ca.len() - 1 + cb.len() - 1) as f64)
}

/// 从 AniList 候选列表中按标题相似度 + 年份消歧选出最可靠条目（低于阈值返回 None，防错配）。
pub fn pick_best_anilist_media(
    candidates: &[Value],
    queries: &[String],
    year: u32,
) -> Option<AniListMediaInfo> {
    let mut best: Option<(f64, AniListMediaInfo)> = None;
    for m in candidates {
        let anilist_id = m.get("id").and_then(|x| x.as_i64()).unwrap_or(0);
        if anilist_id <= 0 {
            continue;
        }
        let native = m.pointer("/title/native").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
        let romaji = m.pointer("/title/romaji").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
        let english = m.pointer("/title/english").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
        let mut names: Vec<String> = vec![native.clone(), romaji.clone(), english.clone()];
        if let Some(syns) = m.get("synonyms").and_then(|x| x.as_array()) {
            for s in syns {
                if let Some(t) = s.as_str().map(str::trim).filter(|x| !x.is_empty()) {
                    names.push(t.to_string());
                }
            }
        }

        let mut sim = 0.0_f64;
        for q in queries {
            for nm in &names {
                sim = sim.max(al_title_sim(q, nm));
            }
        }
        if sim < 0.58 {
            continue;
        }

        let myear = m
            .get("seasonYear")
            .and_then(|x| x.as_u64())
            .or_else(|| m.pointer("/startDate/year").and_then(|x| x.as_u64()))
            .unwrap_or(0) as u32;
        let mut score = sim * 100.0;
        if year >= 1900 && myear >= 1900 {
            let diff = year.abs_diff(myear);
            if diff == 0 {
                score += 18.0;
            } else if diff == 1 {
                score += 6.0;
            } else if diff >= 3 {
                score -= 24.0;
            }
        }
        let banner = m.get("bannerImage").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
        if !banner.is_empty() {
            score += 3.0;
        }
        if score < 55.0 {
            continue;
        }
        let info = AniListMediaInfo {
            anilist_id,
            mal_id: m.get("idMal").and_then(|x| x.as_i64()).unwrap_or(0),
            banner_image: banner,
            cover_image: m
                .pointer("/coverImage/extraLarge")
                .or_else(|| m.pointer("/coverImage/large"))
                .and_then(|x| x.as_str())
                .unwrap_or("")
                .trim()
                .to_string(),
            title_native: native,
            title_romaji: romaji,
            title_english: english,
            year: myear,
        };
        if best.as_ref().map(|(s, _)| score > *s).unwrap_or(true) {
            best = Some((score, info));
        }
    }
    best.map(|(_, info)| info)
}

/// 按多候选标题（优先日文原名/罗马音/英文名/中文名）查询 AniList 单条媒体，带 7 天磁盘缓存。
pub async fn lookup_media_by_titles(titles: &[String], year: u32) -> Option<AniListMediaInfo> {
    let mut queries: Vec<String> = Vec::new();
    for t in titles {
        let s = t.trim();
        if !s.is_empty() && !queries.iter().any(|x| x.eq_ignore_ascii_case(s)) {
            queries.push(s.to_string());
        }
    }
    if queries.is_empty() {
        return None;
    }

    let cache_key = format!(
        "json:anilist:media_lookup:v1|{}|{}",
        norm_al_title(&queries[0]),
        year
    );
    if let Some(cached) = disk_cache::json_get(&cache_key, MEDIA_LOOKUP_TTL_SECS) {
        if cached.get("miss").and_then(|x| x.as_bool()) == Some(true) {
            return None;
        }
        if let Ok(info) = serde_json::from_value::<AniListMediaInfo>(cached) {
            if info.anilist_id > 0 {
                return Some(info);
            }
        }
    }

    let http = client();
    for q in queries.iter().take(3) {
        let body = json!({ "query": MEDIA_LOOKUP_QUERY, "variables": { "s": q } });
        let Ok(resp) = http
            .post(ENDPOINT)
            .header("content-type", "application/json")
            .header("accept", "application/json")
            .json(&body)
            .send()
            .await
        else {
            continue;
        };
        if resp.status().as_u16() != 200 {
            continue;
        }
        let Ok(v) = resp.json::<Value>().await else {
            continue;
        };
        let Some(arr) = v.pointer("/data/Page/media").and_then(|x| x.as_array()) else {
            continue;
        };
        if let Some(hit) = pick_best_anilist_media(arr, &queries, year) {
            if let Ok(jv) = serde_json::to_value(&hit) {
                disk_cache::json_put(&cache_key, &jv);
            }
            return Some(hit);
        }
    }

    // 未命中也短缓存（同键避免同一番剧反复撞 AniList 限流）
    disk_cache::json_put(&cache_key, &json!({ "miss": true }));
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pick_best_anilist_prefers_exact_native_and_year() {
        let cands = vec![
            json!({
                "id": 1001,
                "idMal": 1001,
                "title": { "native": "葬送のフリーレン 特別編", "romaji": "Sousou no Frieren OVA" },
                "seasonYear": 2020,
                "bannerImage": ""
            }),
            json!({
                "id": 154587,
                "idMal": 52991,
                "title": { "native": "葬送のフリーレン", "romaji": "Sousou no Frieren", "english": "Frieren" },
                "synonyms": ["葬送的芙莉莲"],
                "seasonYear": 2023,
                "bannerImage": "https://s4.anilist.co/banner/154587.jpg"
            }),
        ];
        let hit = pick_best_anilist_media(&cands, &["葬送のフリーレン".into()], 2023).expect("hit");
        assert_eq!(hit.anilist_id, 154587);
        assert_eq!(hit.mal_id, 52991);
        assert_eq!(hit.banner_image, "https://s4.anilist.co/banner/154587.jpg");
    }
}
