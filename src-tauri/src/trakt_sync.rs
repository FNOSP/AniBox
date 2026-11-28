//! Trakt 同步与数据聚合模块（授权后可用）：
//!   1. `trakt_tracking_overview`：追剧页签（接着看 Up Next / 续播点 Playback / 我的日历 / 想看清单）
//!   2. `trakt_user_stats`：个人面板统计（已看电影/剧集 + 评分分布，不碰 VIP-only 端点）
//!   3. `trakt_sync_history`：本地已观看 / 飞牛库已识别作品 → `POST /sync/history`
//!   4. `trakt_scrobble`：实时打点（start / pause / stop）
//!
//! 增量原则（doc §5）：优先用 `GET /sync/last_activities` 检查各维度时间戳，配合 `disk_cache` 降频。

use serde_json::{json, Value};
use std::collections::HashMap;
use tauri::{AppHandle, State};

use crate::trakt::{load_session, trakt_authed_req};
use crate::{disk_cache, fnapi, history, tmdb, AppState};

const TRACKING_TTL_SECS: u64 = 5 * 60;
const STATS_TTL_SECS: u64 = 10 * 60;
const ENRICH_CONCURRENCY: usize = 6;

fn slug_or_default(app: &AppHandle) -> String {
    let s = load_session(app);
    if s.user_slug.is_empty() {
        "me".to_string()
    } else {
        s.user_slug
    }
}

async fn enrich_tmdb_batch(items: &[(String, i64)]) -> HashMap<(String, i64), Value> {
    let sem = std::sync::Arc::new(tokio::sync::Semaphore::new(ENRICH_CONCURRENCY));
    let mut futs = Vec::with_capacity(items.len());
    for (mt, id) in items {
        let sem = sem.clone();
        let mt = mt.clone();
        let id = *id;
        futs.push(async move {
            let _permit = sem.acquire().await.ok();
            let m = tmdb::mini_meta(&mt, id).await;
            ((mt, id), m)
        });
    }
    let res = futures_util::future::join_all(futs).await;
    let mut map = HashMap::new();
    for (k, v) in res {
        if let Some(m) = v {
            map.insert(k, m);
        }
    }
    map
}

fn meta_str(m: Option<&Value>, k: &str, fallback: &str) -> String {
    m.and_then(|v| v.get(k))
        .and_then(|x| x.as_str())
        .filter(|s| !s.is_empty())
        .unwrap_or(fallback)
        .to_string()
}

/// 追剧页签聚合数据：接着看 + 未看完续播点 + 我的 7 日放送日历 + 想看清单。
#[tauri::command]
pub async fn trakt_tracking_overview(app: AppHandle, force: Option<bool>) -> Result<Value, String> {
    let force = force.unwrap_or(false);
    let slug = slug_or_default(&app);
    let cache_key = format!("json:trakt:tracking:v1:{slug}");

    if !force {
        if let Some(cached) = disk_cache::json_get(&cache_key, TRACKING_TTL_SECS) {
            return Ok(cached);
        }
    }

    let today = tmdb::today_ymd();
    let cal_path = format!("/calendars/my/shows/{today}/7");

    // 4 路并行拉取（任一路失败不拖垮其它路）
    let (up_res, pb_res, cal_res, wl_movies_res, wl_shows_res) = tokio::join!(
        trakt_authed_req(&app, reqwest::Method::GET, "/sync/progress/up_next?limit=20", None),
        trakt_authed_req(&app, reqwest::Method::GET, "/sync/playback?limit=20", None),
        trakt_authed_req(&app, reqwest::Method::GET, &cal_path, None),
        trakt_authed_req(&app, reqwest::Method::GET, "/sync/watchlist/movies/added/asc?limit=30", None),
        trakt_authed_req(&app, reqwest::Method::GET, "/sync/watchlist/shows/added/asc?limit=30", None),
    );

    // 若全部都未授权，直接报错
    if let Err(e) = &up_res {
        if e.contains("未连接") || e.contains("失效") {
            return Err(e.clone());
        }
    }

    // 收集需要 TMDB 补齐中文标题/海报的 (media_type, tmdb_id)
    let mut need_meta: Vec<(String, i64)> = Vec::new();
    let mut push_need = |mt: &str, obj: &Value| {
        if let Some(id) = obj.pointer("/ids/tmdb").and_then(|v| v.as_i64()).filter(|&x| x > 0) {
            let key = (mt.to_string(), id);
            if !need_meta.contains(&key) {
                need_meta.push(key);
            }
        }
    };

    let up_arr = up_res
        .ok()
        .and_then(|(c, v)| if c < 400 { v.as_array().cloned() } else { None })
        .unwrap_or_default();
    for x in &up_arr {
        if let Some(s) = x.get("show") {
            push_need("tv", s);
        }
    }

    // 若 up_next 返回为空，兜底取最近观看过的剧集（watched/shows）
    let watched_fallback: Vec<Value> = if up_arr.is_empty() {
        trakt_authed_req(&app, reqwest::Method::GET, "/sync/watched/shows?extended=noseasons", None)
            .await
            .ok()
            .and_then(|(c, v)| if c < 400 { v.as_array().cloned() } else { None })
            .unwrap_or_default()
            .into_iter()
            .take(15)
            .collect()
    } else {
        Vec::new()
    };
    for x in &watched_fallback {
        if let Some(s) = x.get("show") {
            push_need("tv", s);
        }
    }

    let pb_arr = pb_res
        .ok()
        .and_then(|(c, v)| if c < 400 { v.as_array().cloned() } else { None })
        .unwrap_or_default();
    for x in &pb_arr {
        let tp = x.get("type").and_then(|v| v.as_str()).unwrap_or("");
        if tp == "episode" {
            if let Some(s) = x.get("show") {
                push_need("tv", s);
            }
        } else if let Some(m) = x.get("movie") {
            push_need("movie", m);
        }
    }

    let cal_arr = cal_res
        .ok()
        .and_then(|(c, v)| if c < 400 { v.as_array().cloned() } else { None })
        .unwrap_or_default();
    for x in &cal_arr {
        if let Some(s) = x.get("show") {
            push_need("tv", s);
        }
    }

    let wl_m = wl_movies_res
        .ok()
        .and_then(|(c, v)| if c < 400 { v.as_array().cloned() } else { None })
        .unwrap_or_default();
    for x in &wl_m {
        if let Some(m) = x.get("movie") {
            push_need("movie", m);
        }
    }

    let wl_s = wl_shows_res
        .ok()
        .and_then(|(c, v)| if c < 400 { v.as_array().cloned() } else { None })
        .unwrap_or_default();
    for x in &wl_s {
        if let Some(s) = x.get("show") {
            push_need("tv", s);
        }
    }

    // 限制单次富化数量避免极端账户首次请求过慢
    need_meta.truncate(48);
    let meta_map = enrich_tmdb_batch(&need_meta).await;

    // 组装 upNext
    let mut up_next = Vec::new();
    if !up_arr.is_empty() {
        for x in up_arr {
            let show = x.get("show").unwrap_or(&Value::Null);
            let tmdb_id = show.pointer("/ids/tmdb").and_then(|v| v.as_i64()).unwrap_or(0);
            let raw_title = show.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
            let meta = meta_map.get(&("tv".to_string(), tmdb_id));
            let next_ep = x.get("next_episode").or_else(|| x.get("episode")).unwrap_or(&Value::Null);
            let s_num = next_ep.get("season").and_then(|v| v.as_i64()).unwrap_or(0);
            let e_num = next_ep.get("number").and_then(|v| v.as_i64()).unwrap_or(0);
            let completed = x.get("completed").and_then(|v| v.as_i64()).unwrap_or(0);
            let aired = x.get("aired").and_then(|v| v.as_i64()).unwrap_or(0);
            up_next.push(json!({
                "tmdbId": tmdb_id,
                "mediaType": "tv",
                "title": meta_str(meta, "title", &raw_title),
                "poster": meta_str(meta, "poster", ""),
                "year": meta_str(meta, "year", ""),
                "season": s_num,
                "episode": e_num,
                "episodeTitle": next_ep.get("title").and_then(|v| v.as_str()).unwrap_or(""),
                "completed": completed,
                "aired": aired,
                "lastWatchedAt": x.get("last_watched_at").and_then(|v| v.as_str()).unwrap_or(""),
            }));
        }
    } else {
        for x in watched_fallback {
            let show = x.get("show").unwrap_or(&Value::Null);
            let tmdb_id = show.pointer("/ids/tmdb").and_then(|v| v.as_i64()).unwrap_or(0);
            let raw_title = show.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
            let meta = meta_map.get(&("tv".to_string(), tmdb_id));
            let plays = x.get("plays").and_then(|v| v.as_i64()).unwrap_or(0);
            up_next.push(json!({
                "tmdbId": tmdb_id,
                "mediaType": "tv",
                "title": meta_str(meta, "title", &raw_title),
                "poster": meta_str(meta, "poster", ""),
                "year": meta_str(meta, "year", ""),
                "season": 0,
                "episode": 0,
                "episodeTitle": "",
                "completed": plays,
                "aired": 0,
                "lastWatchedAt": x.get("last_watched_at").and_then(|v| v.as_str()).unwrap_or(""),
            }));
        }
    }

    // 组装 playback
    let mut playback = Vec::new();
    for x in pb_arr {
        let tp = x.get("type").and_then(|v| v.as_str()).unwrap_or("");
        let is_ep = tp == "episode";
        let obj = if is_ep { x.get("show") } else { x.get("movie") }.unwrap_or(&Value::Null);
        let tmdb_id = obj.pointer("/ids/tmdb").and_then(|v| v.as_i64()).unwrap_or(0);
        let mt = if is_ep { "tv" } else { "movie" };
        let meta = meta_map.get(&(mt.to_string(), tmdb_id));
        let raw_title = obj.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
        let ep = x.get("episode").unwrap_or(&Value::Null);
        playback.push(json!({
            "id": x.get("id").and_then(|v| v.as_i64()).unwrap_or(0),
            "tmdbId": tmdb_id,
            "mediaType": mt,
            "title": meta_str(meta, "title", &raw_title),
            "poster": meta_str(meta, "poster", ""),
            "progress": x.get("progress").and_then(|v| v.as_f64()).unwrap_or(0.0),
            "pausedAt": x.get("paused_at").and_then(|v| v.as_str()).unwrap_or(""),
            "season": ep.get("season").and_then(|v| v.as_i64()).unwrap_or(0),
            "episode": ep.get("number").and_then(|v| v.as_i64()).unwrap_or(0),
            "episodeTitle": ep.get("title").and_then(|v| v.as_str()).unwrap_or(""),
        }));
    }

    // 组装 calendar
    let mut calendar = Vec::new();
    for x in cal_arr {
        let show = x.get("show").unwrap_or(&Value::Null);
        let ep = x.get("episode").unwrap_or(&Value::Null);
        let tmdb_id = show.pointer("/ids/tmdb").and_then(|v| v.as_i64()).unwrap_or(0);
        let meta = meta_map.get(&("tv".to_string(), tmdb_id));
        let raw_title = show.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
        calendar.push(json!({
            "tmdbId": tmdb_id,
            "mediaType": "tv",
            "title": meta_str(meta, "title", &raw_title),
            "poster": meta_str(meta, "poster", ""),
            "firstAired": x.get("first_aired").and_then(|v| v.as_str()).unwrap_or(""),
            "season": ep.get("season").and_then(|v| v.as_i64()).unwrap_or(0),
            "episode": ep.get("number").and_then(|v| v.as_i64()).unwrap_or(0),
            "episodeTitle": ep.get("title").and_then(|v| v.as_str()).unwrap_or(""),
        }));
    }

    // 组装 watchlist（电影+剧集合并按 listed_at 倒序）
    let mut watchlist = Vec::new();
    for (arr, mt, key) in [(&wl_m, "movie", "movie"), (&wl_s, "tv", "show")] {
        for x in arr {
            let obj = x.get(key).unwrap_or(&Value::Null);
            let tmdb_id = obj.pointer("/ids/tmdb").and_then(|v| v.as_i64()).unwrap_or(0);
            let meta = meta_map.get(&(mt.to_string(), tmdb_id));
            let raw_title = obj.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
            let year_fallback = obj
                .get("year")
                .and_then(|v| v.as_i64())
                .map(|y| y.to_string())
                .unwrap_or_default();
            watchlist.push(json!({
                "tmdbId": tmdb_id,
                "mediaType": mt,
                "title": meta_str(meta, "title", &raw_title),
                "poster": meta_str(meta, "poster", ""),
                "year": meta_str(meta, "year", &year_fallback),
                "listedAt": x.get("listed_at").and_then(|v| v.as_str()).unwrap_or(""),
            }));
        }
    }
    watchlist.sort_by(|a, b| {
        let ta = a.get("listedAt").and_then(|v| v.as_str()).unwrap_or("");
        let tb = b.get("listedAt").and_then(|v| v.as_str()).unwrap_or("");
        tb.cmp(ta)
    });

    let out = json!({
        "upNext": up_next,
        "playback": playback,
        "calendar": calendar,
        "watchlist": watchlist,
        "fetchedAt": std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0),
    });
    disk_cache::json_put(&cache_key, &out);
    Ok(out)
}

/// 用户统计（全走非 VIP 端点：`sync/watched` + `sync/ratings` + `last_activities`）。
#[tauri::command]
pub async fn trakt_user_stats(app: AppHandle, force: Option<bool>) -> Result<Value, String> {
    let force = force.unwrap_or(false);
    let slug = slug_or_default(&app);
    let cache_key = format!("json:trakt:stats:v1:{slug}");

    if !force {
        if let Some(cached) = disk_cache::json_get(&cache_key, STATS_TTL_SECS) {
            return Ok(cached);
        }
    }

    let (wm_res, ws_res, rt_res) = tokio::join!(
        trakt_authed_req(&app, reqwest::Method::GET, "/sync/watched/movies", None),
        trakt_authed_req(&app, reqwest::Method::GET, "/sync/watched/shows?extended=noseasons", None),
        trakt_authed_req(&app, reqwest::Method::GET, "/sync/ratings", None),
    );
    if let Err(e) = &wm_res {
        if e.contains("未连接") || e.contains("失效") {
            return Err(e.clone());
        }
    }

    let movies = wm_res
        .ok()
        .and_then(|(c, v)| if c < 400 { v.as_array().cloned() } else { None })
        .unwrap_or_default();
    let shows = ws_res
        .ok()
        .and_then(|(c, v)| if c < 400 { v.as_array().cloned() } else { None })
        .unwrap_or_default();
    let ratings = rt_res
        .ok()
        .and_then(|(c, v)| if c < 400 { v.as_array().cloned() } else { None })
        .unwrap_or_default();

    let total_plays: i64 = movies
        .iter()
        .chain(shows.iter())
        .map(|x| x.get("plays").and_then(|v| v.as_i64()).unwrap_or(1))
        .sum();

    // 将 Trakt 1-10 分折算为 1-5 星分桶，便于与本机 5 星体系对照
    let mut dist = [0i64; 5];
    for r in &ratings {
        if let Some(score) = r.get("rating").and_then(|v| v.as_i64()) {
            let star = ((score + 1) / 2).clamp(1, 5) as usize;
            dist[star - 1] += 1;
        }
    }

    let out = json!({
        "watchedMovies": movies.len(),
        "watchedShows": shows.len(),
        "totalPlays": total_plays,
        "ratingsCount": ratings.len(),
        "ratingDist": dist,
    });
    disk_cache::json_put(&cache_key, &out);
    Ok(out)
}

/// 将飞牛媒体库已识别作品同步到 Trakt（`POST /sync/history`）。
#[tauri::command]
pub async fn trakt_sync_history(app: AppHandle, state: State<'_, AppState>) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    if cfg.token.is_empty() || cfg.server.is_empty() {
        return Err("请先登录飞牛账号再同步媒体库".into());
    }
    let body = json!({
        "tags": { "type": ["Movie", "TV"] },
        "sort_type": "DESC",
        "sort_column": "create_time",
        "exclude_grouped_video": 1,
        "page": 1,
        "page_size": 200,
    });
    let client = fnapi::new_client();
    let res = client
        .call(&cfg.server, "/v/api/v1/item/list", "POST", &cfg.token, Some(body))
        .await?;
    let list = res
        .pointer("/data/list")
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();

    let mut movies = Vec::new();
    let mut shows = Vec::new();
    let mut skipped = 0usize;

    for it in list {
        let tp = it.get("type").and_then(|v| v.as_str()).unwrap_or("");
        let trim = it
            .get("trim_id")
            .or_else(|| it.get("trimId"))
            .and_then(|v| v.as_str())
            .unwrap_or("");
        let (tmdb_s, _) = history::parse_trim_ids(trim);
        let Ok(tmdb_id) = tmdb_s.parse::<i64>() else {
            skipped += 1;
            continue;
        };
        if tmdb_id <= 0 {
            skipped += 1;
            continue;
        }
        if tp == "Movie" {
            movies.push(json!({ "ids": { "tmdb": tmdb_id } }));
        } else if tp == "TV" {
            shows.push(json!({ "ids": { "tmdb": tmdb_id } }));
        }
    }

    if movies.is_empty() && shows.is_empty() {
        return Ok(json!({
            "addedMovies": 0,
            "addedEpisodes": 0,
            "notFound": 0,
            "skipped": skipped,
            "message": "没有可同步的已识别作品",
        }));
    }

    let payload = json!({ "movies": movies, "shows": shows });
    let (code, out) = trakt_authed_req(&app, reqwest::Method::POST, "/sync/history", Some(&payload)).await?;
    if code >= 400 {
        return Err(format!("同步到 Trakt 失败（HTTP {code}）"));
    }

    let added_movies = out.pointer("/added/movies").and_then(|v| v.as_i64()).unwrap_or(0);
    let added_episodes = out.pointer("/added/episodes").and_then(|v| v.as_i64()).unwrap_or(0);
    let not_found: usize = ["movies", "shows", "seasons", "episodes"]
        .iter()
        .filter_map(|k| out.pointer(&format!("/not_found/{k}")).and_then(|v| v.as_array()))
        .map(|a| a.len())
        .sum();

    // 刷新缓存标记
    let slug = slug_or_default(&app);
    disk_cache::json_put(&format!("json:trakt:dirty:{slug}"), &json!({ "ts": 1 }));

    Ok(json!({
        "addedMovies": added_movies,
        "addedEpisodes": added_episodes,
        "notFound": not_found,
        "skipped": skipped,
        "submittedMovies": movies.len(),
        "submittedShows": shows.len(),
    }))
}

/// 实时播放打点（start / pause / stop）。
#[tauri::command]
pub async fn trakt_scrobble(
    app: AppHandle,
    action: String,
    media_type: String,
    tmdb_id: i64,
    progress: f64,
    season: Option<i64>,
    episode: Option<i64>,
) -> Result<Value, String> {
    let act = match action.trim() {
        "start" => "start",
        "pause" => "pause",
        "stop" => "stop",
        _ => return Err("action 必须为 start|pause|stop".into()),
    };
    if tmdb_id <= 0 {
        return Err("缺少有效 tmdb_id".into());
    }
    let pct = progress.clamp(0.0, 100.0);
    let body = if media_type == "movie" {
        json!({
            "progress": pct,
            "movie": { "ids": { "tmdb": tmdb_id } },
        })
    } else {
        json!({
            "progress": pct,
            "show": { "ids": { "tmdb": tmdb_id } },
            "episode": {
                "season": season.unwrap_or(1),
                "number": episode.unwrap_or(1),
            },
        })
    };
    let (code, out) = trakt_authed_req(&app, reqwest::Method::POST, &format!("/scrobble/{act}"), Some(&body)).await?;
    if code >= 400 {
        return Err(format!("Trakt scrobble 失败（HTTP {code}）"));
    }
    Ok(out)
}
