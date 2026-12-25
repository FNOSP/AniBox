//! Trakt 同步与追剧闭环模块（结合 WWPlayer 1.3.20 拆解报告的最佳实践）：
//!   1. `trakt_tracking_overview`：6 步流水线（playback + watched + hidden 过滤 + 4 路并发 per-show progress 核查 next_episode 与剔除已看完脏暂停 + 14 日追剧日历 + 待看清单）
//!   2. `trakt_toggle_watch`：watchlist ↔ users/hidden/calendar 互斥追剧开关
//!   3. `trakt_dismiss_continue`：删除暂停记录 + hidden/progress_watched 隐藏整剧防复活
//!   4. `trakt_watch_history`：按年/月查询观看历史（Asia/Shanghai UTC+8 日界）与时长排行
//!   5. `trakt_user_stats`：非 VIP 统计（sync/watched + sync/ratings）
//!   6. `trakt_sync_history`：飞牛媒体库已识别作品同步到 Trakt
//!   7. `trakt_scrobble` & `trakt_scrobble_guid`：92% 完成阈值 + 完成门闩 + 失败降级 /sync/history

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::{Mutex, OnceLock};
use tauri::{AppHandle, Emitter, Manager, State};

use crate::trakt::{access_token, load_session, trakt_authed_req};
use crate::{disk_cache, fnapi, history, tmdb, AppState};

/// 追剧页日历、追踪概览与统计本地持久化 TTL：3 天刷新一次（手动刷新或增删追剧时主动清缓存更新）。
const TRACKING_TTL_SECS: u64 = 3 * 24 * 3600;
const LIB_ONGOING_TTL_SECS: u64 = 6 * 3600;
const STATS_TTL_SECS: u64 = 3 * 24 * 3600;
const HISTORY_TTL_SECS: u64 = 3 * 24 * 3600;
const ENRICH_CONCURRENCY: usize = 6;
const SHOW_PROGRESS_CONCURRENCY: usize = 4;
const COMPLETE_RATIO_PCT: f64 = 92.0;

#[derive(Clone, Debug)]
struct ResolvedPlayItem {
    tmdb_id: i64,
    is_episode: bool,
    season: i64,
    episode: i64,
}

fn resolved_play_cache() -> &'static Mutex<HashMap<String, ResolvedPlayItem>> {
    static CACHE: OnceLock<Mutex<HashMap<String, ResolvedPlayItem>>> = OnceLock::new();
    CACHE.get_or_init(|| Mutex::new(HashMap::new()))
}

/// 完成门闩（item_guid -> unix ms）：stop≥92% 在发请求前落闩，防止迟到 progress 重开会话。
fn completion_gate() -> &'static Mutex<HashMap<String, i64>> {
    static GATE: OnceLock<Mutex<HashMap<String, i64>>> = OnceLock::new();
    GATE.get_or_init(|| Mutex::new(HashMap::new()))
}

fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

fn slug_or_default(app: &AppHandle) -> String {
    let s = load_session(app);
    if s.user_slug.is_empty() {
        "me".to_string()
    } else {
        s.user_slug
    }
}

fn is_trakt_connected(app: &AppHandle) -> bool {
    let s = load_session(app);
    !access_token(&s).is_empty() || !s.refresh_token_enc.is_empty()
}

fn date_days_offset(days_offset: i64) -> String {
    let secs = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0);
    days_since_epoch_to_ymd((secs / 86_400) + days_offset)
}

fn days_since_epoch_to_ymd(days: i64) -> String {
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    let y_real = if m <= 2 { y + 1 } else { y };
    format!("{y_real:04}-{m:02}-{d:02}")
}

fn ymd_to_days_since_epoch(ymd: &str) -> Option<i64> {
    let mut it = ymd.split('-');
    let y: i64 = it.next()?.parse().ok()?;
    let m: i64 = it.next()?.parse().ok()?;
    let d: i64 = it.next()?.parse().ok()?;
    let y_adj = if m <= 2 { y - 1 } else { y };
    let era = if y_adj >= 0 { y_adj } else { y_adj - 399 } / 400;
    let yoe = y_adj - era * 400;
    let doy = (153 * (m + if m > 2 { -3 } else { 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    Some(era * 146_097 + doe - 719_468)
}

fn add_days_ymd(ymd: &str, delta: i64) -> String {
    ymd_to_days_since_epoch(ymd)
        .map(|base| days_since_epoch_to_ymd(base + delta))
        .unwrap_or_else(|| ymd.to_string())
}

#[derive(Clone, Debug, Serialize, Deserialize)]
struct CalendarSub {
    tmdb_id: i64,
    media_type: String,
    added_at: i64,
}

fn subs_file_path(app: &AppHandle) -> Option<PathBuf> {
    app.path()
        .app_data_dir()
        .ok()
        .map(|d| d.join("trakt_calendar_subs.json"))
}

fn load_calendar_subs(app: &AppHandle) -> Vec<CalendarSub> {
    let Some(path) = subs_file_path(app) else {
        return Vec::new();
    };
    let Ok(raw) = std::fs::read_to_string(path) else {
        return Vec::new();
    };
    serde_json::from_str::<Vec<CalendarSub>>(&raw).unwrap_or_default()
}

fn save_calendar_subs(app: &AppHandle, subs: &[CalendarSub]) {
    let Some(path) = subs_file_path(app) else {
        return;
    };
    if let Some(parent) = path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    if let Ok(text) = serde_json::to_string_pretty(subs) {
        let _ = std::fs::write(path, text);
    }
}

/// 并发批量拉取 TMDB 排期摘要（含 nextEp / lastEp / releaseDate）。
async fn fetch_schedule_batch(items: &[(String, i64)]) -> HashMap<(String, i64), Value> {
    let sem = std::sync::Arc::new(tokio::sync::Semaphore::new(ENRICH_CONCURRENCY));
    let mut futs = Vec::with_capacity(items.len());
    for (mt, id) in items {
        let sem = sem.clone();
        let mt = mt.clone();
        let id = *id;
        futs.push(async move {
            let _permit = sem.acquire().await.ok();
            let v = tmdb::fetch_schedule_summary(&mt, id).await;
            ((mt, id), v)
        });
    }
    futures_util::future::join_all(futs)
        .await
        .into_iter()
        .filter_map(|(k, v)| v.map(|val| (k, val)))
        .collect()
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

fn collect_hidden_trakt_ids(arr: &[Value]) -> HashSet<i64> {
    let mut set = HashSet::new();
    for item in arr {
        if let Some(id) = item.pointer("/show/ids/trakt").and_then(|v| v.as_i64()) {
            set.insert(id);
        }
    }
    set
}

/// 追剧页签聚合数据（WWPlayer §2.4 六步流水线升级版）：
///   ① 并行拉 playback + watched/shows + hidden + 14 天日历 + watchlist（任一路失败不拖垮）
///   ② 过滤隐藏剧（progress_watched + dropped）
///   ③ 并发 4 路对在看剧集拉 /shows/{id}/progress/watched 计算真正的 next_episode，并剔除已完成集的脏暂停记录
///   ④ 批量补齐 TMDB 中文标题、海报、16:9 横图
#[tauri::command]
pub async fn trakt_tracking_overview(app: AppHandle, force: Option<bool>) -> Result<Value, String> {
    let force = force.unwrap_or(false);
    let slug = slug_or_default(&app);
    let cache_key = format!("json:trakt:tracking:v2:{slug}");

    if !force {
        if let Some(cached) = disk_cache::json_get(&cache_key, TRACKING_TTL_SECS) {
            return Ok(cached);
        }
    }

    let local_subs = load_calendar_subs(&app);
    // 未连接 Trakt 时返回本地追剧日历订阅列表（带 TMDB 排期），保证追剧状态与日历照常可用
    if !is_trakt_connected(&app) {
        let reqs: Vec<(String, i64)> = local_subs
            .iter()
            .filter(|s| s.tmdb_id > 0)
            .map(|s| (s.media_type.clone(), s.tmdb_id))
            .collect();
        let sched_map = fetch_schedule_batch(&reqs).await;
        let watchlist: Vec<Value> = local_subs
            .iter()
            .filter_map(|s| {
                let sc = sched_map.get(&(s.media_type.clone(), s.tmdb_id))?;
                let rd = sc.get("releaseDate").and_then(|v| v.as_str()).unwrap_or("");
                let year: String = rd.chars().take(4).collect();
                let year = if year.chars().count() >= 4 { year } else { String::new() };
                Some(json!({
                    "traktId": 0,
                    "tmdbId": s.tmdb_id,
                    "mediaType": s.media_type,
                    "title": sc.get("title").and_then(|v| v.as_str()).unwrap_or(""),
                    "poster": sc.get("poster").and_then(|v| v.as_str()).unwrap_or(""),
                    "backdropPath": sc.get("backdropPath").and_then(|v| v.as_str()).unwrap_or(""),
                    "year": year,
                    "listedAt": "",
                    "nextAirDate": sc.pointer("/nextEp/airDate").and_then(|v| v.as_str()).unwrap_or(""),
                    "lastAirDate": sc.pointer("/lastEp/airDate").and_then(|v| v.as_str()).unwrap_or(""),
                    "releaseDate": rd,
                }))
            })
            .collect();
        let out = json!({
            "upNext": [],
            "playback": [],
            "calendar": [],
            "watchlist": watchlist,
            "fetchedAt": now_ms(),
        });
        disk_cache::json_put(&cache_key, &out);
        return Ok(out);
    }

    let cal_start = date_days_offset(-2);
    let cal_path = format!("/calendars/my/shows/{cal_start}/14");

    let (pb_ep_res, pb_mv_res, ws_res, hid_pg_res, hid_dr_res, cal_res, wl_m_res, wl_s_res) = tokio::join!(
        trakt_authed_req(&app, reqwest::Method::GET, "/sync/playback/episodes?limit=30", None),
        trakt_authed_req(&app, reqwest::Method::GET, "/sync/playback/movies?limit=20", None),
        trakt_authed_req(&app, reqwest::Method::GET, "/sync/watched/shows?extended=noseasons", None),
        trakt_authed_req(&app, reqwest::Method::GET, "/users/hidden/progress_watched?type=show&limit=100", None),
        trakt_authed_req(&app, reqwest::Method::GET, "/users/hidden/dropped?type=show&limit=100", None),
        trakt_authed_req(&app, reqwest::Method::GET, &cal_path, None),
        trakt_authed_req(&app, reqwest::Method::GET, "/sync/watchlist/movies/added/asc?limit=40", None),
        trakt_authed_req(&app, reqwest::Method::GET, "/sync/watchlist/shows/added/asc?limit=40", None),
    );

    // 若授权无效立即返回错误
    for r in [&pb_ep_res, &ws_res, &cal_res] {
        if let Err(e) = r {
            if e.contains("未连接") || e.contains("失效") {
                return Err(e.clone());
            }
        }
    }

    let ok_arr = |res: Result<(u16, Value), String>| -> Vec<Value> {
        res.ok()
            .and_then(|(c, v)| if c < 400 { v.as_array().cloned() } else { None })
            .unwrap_or_default()
    };

    let pb_eps = ok_arr(pb_ep_res);
    let pb_mvs = ok_arr(pb_mv_res);
    let watched_shows = ok_arr(ws_res);
    let hidden_pg = collect_hidden_trakt_ids(&ok_arr(hid_pg_res));
    let hidden_dr = collect_hidden_trakt_ids(&ok_arr(hid_dr_res));
    let mut hidden_shows = hidden_pg;
    hidden_shows.extend(hidden_dr);
    let cal_arr = ok_arr(cal_res);
    let wl_m = ok_arr(wl_m_res);
    let wl_s = ok_arr(wl_s_res);

    // 挑选最近在看且未隐藏的剧集（最多前 16 部），并发 4 路核查 /shows/{id}/progress/watched
    let mut candidate_shows: Vec<Value> = watched_shows
        .into_iter()
        .filter(|w| {
            let tid = w.pointer("/show/ids/trakt").and_then(|v| v.as_i64()).unwrap_or(0);
            tid > 0 && !hidden_shows.contains(&tid)
        })
        .collect();
    candidate_shows.sort_by(|a, b| {
        let ta = a.get("last_watched_at").and_then(|v| v.as_str()).unwrap_or("");
        let tb = b.get("last_watched_at").and_then(|v| v.as_str()).unwrap_or("");
        tb.cmp(ta)
    });
    candidate_shows.truncate(16);

    let sem = std::sync::Arc::new(tokio::sync::Semaphore::new(SHOW_PROGRESS_CONCURRENCY));
    let mut prog_futs = Vec::with_capacity(candidate_shows.len());
    for w in &candidate_shows {
        let app_ref = &app;
        let sem = sem.clone();
        let tid = w.pointer("/show/ids/trakt").and_then(|v| v.as_i64()).unwrap_or(0);
        prog_futs.push(async move {
            let _permit = sem.acquire().await.ok();
            let path = format!("/shows/{tid}/progress/watched?hidden=false&specials=false");
            let res = trakt_authed_req(app_ref, reqwest::Method::GET, &path, None).await;
            (tid, res.ok().and_then(|(c, v)| if c < 400 { Some(v) } else { None }))
        });
    }
    let prog_results = futures_util::future::join_all(prog_futs).await;
    let prog_map: HashMap<i64, Value> = prog_results
        .into_iter()
        .filter_map(|(id, v)| v.map(|val| (id, val)))
        .collect();

    // 收集需 TMDB 元数据的 (mediaType, tmdbId)
    let mut need_meta: Vec<(String, i64)> = Vec::new();
    let mut push_need = |mt: &str, obj: &Value| {
        if let Some(id) = obj.pointer("/ids/tmdb").and_then(|v| v.as_i64()).filter(|&x| x > 0) {
            let key = (mt.to_string(), id);
            if !need_meta.contains(&key) {
                need_meta.push(key);
            }
        }
    };

    for w in &candidate_shows {
        if let Some(s) = w.get("show") {
            push_need("tv", s);
        }
    }
    for x in &pb_eps {
        if let Some(s) = x.get("show") {
            push_need("tv", s);
        }
    }
    for x in &pb_mvs {
        if let Some(m) = x.get("movie") {
            push_need("movie", m);
        }
    }
    for x in &cal_arr {
        if let Some(s) = x.get("show") {
            push_need("tv", s);
        }
    }
    for x in &wl_m {
        if let Some(m) = x.get("movie") {
            push_need("movie", m);
        }
    }
    for x in &wl_s {
        if let Some(s) = x.get("show") {
            push_need("tv", s);
        }
    }

    need_meta.truncate(56);
    let meta_map = enrich_tmdb_batch(&need_meta).await;

    // 组装 upNext（仅保留有下一集可追，或尚未看完全部已播集数的剧集）
    let mut up_next = Vec::new();
    // 记录每部剧已完成集集合 + last_watched_at，用于剔除脏暂停记录
    let mut completed_eps: HashMap<(i64, i64, i64), String> = HashMap::new();

    for w in candidate_shows {
        let show = w.get("show").unwrap_or(&Value::Null);
        let trakt_id = show.pointer("/ids/trakt").and_then(|v| v.as_i64()).unwrap_or(0);
        let tmdb_id = show.pointer("/ids/tmdb").and_then(|v| v.as_i64()).unwrap_or(0);
        let raw_title = show.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
        let meta = meta_map.get(&("tv".to_string(), tmdb_id));
        let last_watched_at = w.get("last_watched_at").and_then(|v| v.as_str()).unwrap_or("").to_string();

        if let Some(prog) = prog_map.get(&trakt_id) {
            // 索引该剧已完成各集，便于下一步剔除暂停脏卡
            if let Some(seasons) = prog.get("seasons").and_then(|v| v.as_array()) {
                for sea in seasons {
                    let s_num = sea.get("number").and_then(|v| v.as_i64()).unwrap_or(0);
                    if let Some(eps) = sea.get("episodes").and_then(|v| v.as_array()) {
                        for ep in eps {
                            if ep.get("completed").and_then(|v| v.as_bool()) == Some(true) {
                                let e_num = ep.get("number").and_then(|v| v.as_i64()).unwrap_or(0);
                                let lw = ep.get("last_watched_at").and_then(|v| v.as_str()).unwrap_or("").to_string();
                                completed_eps.insert((trakt_id, s_num, e_num), lw);
                            }
                        }
                    }
                }
            }
            let aired = prog.get("aired").and_then(|v| v.as_i64()).unwrap_or(0);
            let completed = prog.get("completed").and_then(|v| v.as_i64()).unwrap_or(0);
            let next_ep = prog.get("next_episode").filter(|v| !v.is_null());
            if let Some(ne) = next_ep {
                let s_num = ne.get("season").and_then(|v| v.as_i64()).unwrap_or(0);
                let e_num = ne.get("number").and_then(|v| v.as_i64()).unwrap_or(0);
                up_next.push(json!({
                    "traktId": trakt_id,
                    "tmdbId": tmdb_id,
                    "mediaType": "tv",
                    "title": meta_str(meta, "title", &raw_title),
                    "poster": meta_str(meta, "poster", ""),
                    "backdropPath": meta_str(meta, "backdropPath", ""),
                    "year": meta_str(meta, "year", ""),
                    "season": s_num,
                    "episode": e_num,
                    "episodeTitle": ne.get("title").and_then(|v| v.as_str()).unwrap_or(""),
                    "completed": completed,
                    "aired": aired,
                    "lastWatchedAt": last_watched_at,
                }));
            }
        } else {
            let plays = w.get("plays").and_then(|v| v.as_i64()).unwrap_or(0);
            up_next.push(json!({
                "traktId": trakt_id,
                "tmdbId": tmdb_id,
                "mediaType": "tv",
                "title": meta_str(meta, "title", &raw_title),
                "poster": meta_str(meta, "poster", ""),
                "backdropPath": meta_str(meta, "backdropPath", ""),
                "year": meta_str(meta, "year", ""),
                "season": 0,
                "episode": 0,
                "episodeTitle": "",
                "completed": plays,
                "aired": 0,
                "lastWatchedAt": last_watched_at,
            }));
        }
    }

    // 组装 playback（剔除已隐藏剧集，以及该集已在 watched 里 completed 且 last_watched_at >= paused_at 的脏卡）
    let mut playback = Vec::new();
    for x in pb_eps {
        let show = x.get("show").unwrap_or(&Value::Null);
        let ep = x.get("episode").unwrap_or(&Value::Null);
        let trakt_id = show.pointer("/ids/trakt").and_then(|v| v.as_i64()).unwrap_or(0);
        if hidden_shows.contains(&trakt_id) {
            continue;
        }
        let s_num = ep.get("season").and_then(|v| v.as_i64()).unwrap_or(0);
        let e_num = ep.get("number").and_then(|v| v.as_i64()).unwrap_or(0);
        let paused_at = x.get("paused_at").and_then(|v| v.as_str()).unwrap_or("");
        if let Some(lw) = completed_eps.get(&(trakt_id, s_num, e_num)) {
            if !lw.is_empty() && lw.as_str() >= paused_at {
                continue;
            }
        }
        let tmdb_id = show.pointer("/ids/tmdb").and_then(|v| v.as_i64()).unwrap_or(0);
        let meta = meta_map.get(&("tv".to_string(), tmdb_id));
        let raw_title = show.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
        playback.push(json!({
            "id": x.get("id").and_then(|v| v.as_i64()).unwrap_or(0),
            "traktId": trakt_id,
            "tmdbId": tmdb_id,
            "mediaType": "tv",
            "title": meta_str(meta, "title", &raw_title),
            "poster": meta_str(meta, "poster", ""),
            "backdropPath": meta_str(meta, "backdropPath", ""),
            "progress": x.get("progress").and_then(|v| v.as_f64()).unwrap_or(0.0),
            "pausedAt": paused_at,
            "season": s_num,
            "episode": e_num,
            "episodeTitle": ep.get("title").and_then(|v| v.as_str()).unwrap_or(""),
        }));
    }
    for x in pb_mvs {
        let mv = x.get("movie").unwrap_or(&Value::Null);
        let tmdb_id = mv.pointer("/ids/tmdb").and_then(|v| v.as_i64()).unwrap_or(0);
        let meta = meta_map.get(&("movie".to_string(), tmdb_id));
        let raw_title = mv.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
        playback.push(json!({
            "id": x.get("id").and_then(|v| v.as_i64()).unwrap_or(0),
            "traktId": mv.pointer("/ids/trakt").and_then(|v| v.as_i64()).unwrap_or(0),
            "tmdbId": tmdb_id,
            "mediaType": "movie",
            "title": meta_str(meta, "title", &raw_title),
            "poster": meta_str(meta, "poster", ""),
            "backdropPath": meta_str(meta, "backdropPath", ""),
            "progress": x.get("progress").and_then(|v| v.as_f64()).unwrap_or(0.0),
            "pausedAt": x.get("paused_at").and_then(|v| v.as_str()).unwrap_or(""),
            "season": 0,
            "episode": 0,
            "episodeTitle": "",
        }));
    }
    playback.sort_by(|a, b| {
        let pa = a.get("pausedAt").and_then(|v| v.as_str()).unwrap_or("");
        let pb = b.get("pausedAt").and_then(|v| v.as_str()).unwrap_or("");
        pb.cmp(pa)
    });

    // 组装 calendar（14 天追剧日历）
    let calendar: Vec<Value> = cal_arr
        .into_iter()
        .map(|x| build_calendar_entry(&x, &meta_map))
        .collect();

    // 组装 watchlist（Trakt Watchlist ∪ 本地手动订阅，并附带 TMDB 最新排期供日历跳转）
    let mut wl_reqs: Vec<(String, i64)> = Vec::new();
    let mut wl_seen: HashSet<(String, i64)> = HashSet::new();
    for (arr, mt, key) in [(&wl_m, "movie", "movie"), (&wl_s, "tv", "show")] {
        for x in arr {
            let tid = x.get(key).and_then(|o| o.pointer("/ids/tmdb")).and_then(|v| v.as_i64()).unwrap_or(0);
            if tid > 0 && wl_seen.insert((mt.to_string(), tid)) {
                wl_reqs.push((mt.to_string(), tid));
            }
        }
    }
    for sub in &local_subs {
        if sub.tmdb_id > 0 && wl_seen.insert((sub.media_type.clone(), sub.tmdb_id)) {
            wl_reqs.push((sub.media_type.clone(), sub.tmdb_id));
        }
    }
    wl_reqs.truncate(48);
    let sched_map = fetch_schedule_batch(&wl_reqs).await;

    let mut watchlist = Vec::new();
    let mut added_keys: HashSet<(String, i64)> = HashSet::new();
    for (arr, mt, key) in [(&wl_m, "movie", "movie"), (&wl_s, "tv", "show")] {
        for x in arr {
            let obj = x.get(key).unwrap_or(&Value::Null);
            let tmdb_id = obj.pointer("/ids/tmdb").and_then(|v| v.as_i64()).unwrap_or(0);
            let meta = meta_map.get(&(mt.to_string(), tmdb_id));
            let sc = sched_map.get(&(mt.to_string(), tmdb_id));
            let raw_title = obj.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
            let year_fallback = obj
                .get("year")
                .and_then(|v| v.as_i64())
                .map(|y| y.to_string())
                .unwrap_or_default();
            if tmdb_id > 0 {
                added_keys.insert((mt.to_string(), tmdb_id));
            }
            watchlist.push(json!({
                "traktId": obj.pointer("/ids/trakt").and_then(|v| v.as_i64()).unwrap_or(0),
                "tmdbId": tmdb_id,
                "mediaType": mt,
                "title": meta_str(meta, "title", &raw_title),
                "poster": meta_str(meta, "poster", ""),
                "backdropPath": meta_str(meta, "backdropPath", ""),
                "year": meta_str(meta, "year", &year_fallback),
                "listedAt": x.get("listed_at").and_then(|v| v.as_str()).unwrap_or(""),
                "nextAirDate": sc.and_then(|v| v.pointer("/nextEp/airDate")).and_then(|v| v.as_str()).unwrap_or(""),
                "lastAirDate": sc.and_then(|v| v.pointer("/lastEp/airDate")).and_then(|v| v.as_str()).unwrap_or(""),
                "releaseDate": sc.and_then(|v| v.get("releaseDate")).and_then(|v| v.as_str()).unwrap_or(""),
            }));
        }
    }
    for sub in &local_subs {
        if sub.tmdb_id <= 0 || added_keys.contains(&(sub.media_type.clone(), sub.tmdb_id)) {
            continue;
        }
        if let Some(sc) = sched_map.get(&(sub.media_type.clone(), sub.tmdb_id)) {
            let rd = sc.get("releaseDate").and_then(|v| v.as_str()).unwrap_or("");
            let year: String = rd.chars().take(4).collect();
            let year = if year.chars().count() >= 4 { year } else { String::new() };
            watchlist.push(json!({
                "traktId": 0,
                "tmdbId": sub.tmdb_id,
                "mediaType": sub.media_type,
                "title": sc.get("title").and_then(|v| v.as_str()).unwrap_or(""),
                "poster": sc.get("poster").and_then(|v| v.as_str()).unwrap_or(""),
                "backdropPath": sc.get("backdropPath").and_then(|v| v.as_str()).unwrap_or(""),
                "year": year,
                "listedAt": "",
                "nextAirDate": sc.pointer("/nextEp/airDate").and_then(|v| v.as_str()).unwrap_or(""),
                "lastAirDate": sc.pointer("/lastEp/airDate").and_then(|v| v.as_str()).unwrap_or(""),
                "releaseDate": rd,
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
        "fetchedAt": now_ms(),
    });
    disk_cache::json_put(&cache_key, &out);
    Ok(out)
}

/// 组装单条追剧日历项（附带 TMDB 中文名、原语标题及 Trakt 英文原名，供跨源标题去重）。
fn build_calendar_entry(x: &Value, meta_map: &HashMap<(String, i64), Value>) -> Value {
    let show = x.get("show").unwrap_or(&Value::Null);
    let ep = x.get("episode").unwrap_or(&Value::Null);
    let tmdb_id = show.pointer("/ids/tmdb").and_then(|v| v.as_i64()).unwrap_or(0);
    let meta = meta_map.get(&("tv".to_string(), tmdb_id));
    let raw_title = show.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
    json!({
        "traktId": show.pointer("/ids/trakt").and_then(|v| v.as_i64()).unwrap_or(0),
        "tmdbId": tmdb_id,
        "mediaType": "tv",
        "title": meta_str(meta, "title", &raw_title),
        "originalTitle": meta_str(meta, "originalTitle", ""),
        "rawTitle": raw_title,
        "poster": meta_str(meta, "poster", ""),
        "backdropPath": meta_str(meta, "backdropPath", ""),
        "firstAired": x.get("first_aired").and_then(|v| v.as_str()).unwrap_or(""),
        "season": ep.get("season").and_then(|v| v.as_i64()).unwrap_or(0),
        "episode": ep.get("number").and_then(|v| v.as_i64()).unwrap_or(0),
        "episodeTitle": ep.get("title").and_then(|v| v.as_str()).unwrap_or(""),
    })
}

/// 扫描飞牛媒体库中正在连载/近期更新的剧集 TMDB ID（用于未连接 Trakt/Bangumi 时自动上追剧日历）。
/// 结果走 6 小时磁盘缓存，手动刷新时绕过；未登录飞牛服务器时静默返回空列表。
async fn collect_ongoing_library_tv_ids(app: &AppHandle, force: bool) -> Vec<i64> {
    let cfg = app.state::<AppState>().config.read().await.clone();
    if cfg.server.trim().is_empty() || cfg.token.trim().is_empty() {
        return Vec::new();
    }
    let cache_key = "json:lib:ongoing_tv:v1";
    if !force {
        if let Some(cached) = disk_cache::json_get(cache_key, LIB_ONGOING_TTL_SECS) {
            if let Some(arr) = cached.as_array() {
                return arr.iter().filter_map(|v| v.as_i64()).filter(|&id| id > 0).collect();
            }
        }
    }

    let client = fnapi::new_client();
    let mut ongoing: Vec<i64> = Vec::new();
    let mut unknown: Vec<i64> = Vec::new();
    let mut seen: HashSet<i64> = HashSet::new();
    const PAGE_SIZE: usize = 60;
    const MAX_PAGES: usize = 4;

    for page in 1..=MAX_PAGES {
        let body = json!({
            "tags": { "type": ["TV"] },
            "sort_type": "DESC",
            "sort_column": "create_time",
            "exclude_grouped_video": 1,
            "page": page,
            "page_size": PAGE_SIZE,
        });
        let Ok(res) = client
            .call(&cfg.server, "/v/api/v1/item/list", "POST", &cfg.token, Some(body))
            .await
        else {
            break;
        };
        let list = res
            .pointer("/data/list")
            .or_else(|| res.get("list"))
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();
        let page_len = list.len();
        for it in list {
            let status = it
                .get("status")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim()
                .to_ascii_lowercase();
            // 明确已完结/取消的剧集直接跳过，不浪费 TMDB 排期查询配额
            if matches!(status.as_str(), "ended" | "canceled" | "cancelled" | "released") {
                continue;
            }
            let trim = it
                .get("trim_id")
                .or_else(|| it.get("trimId"))
                .and_then(|v| v.as_str())
                .unwrap_or("");
            let (tmdb_s, _) = history::parse_trim_ids(trim);
            let Ok(tmdb_id) = tmdb_s.parse::<i64>() else {
                continue;
            };
            if tmdb_id <= 0 || !seen.insert(tmdb_id) {
                continue;
            }
            if matches!(
                status.as_str(),
                "returning series" | "in production" | "planned" | "pilot"
            ) {
                ongoing.push(tmdb_id);
            } else if unknown.len() < 16 {
                // 部分旧版 fnOS 列表未带 status 字段：保留最近入库的少量剧集交给 TMDB 判定本周是否有更新
                unknown.push(tmdb_id);
            }
        }
        if page_len < PAGE_SIZE {
            break;
        }
    }

    ongoing.extend(unknown);
    ongoing.truncate(40);
    let val = Value::Array(ongoing.iter().map(|&id| json!(id)).collect());
    disk_cache::json_put(cache_key, &val);
    ongoing
}

/// 按指定起始日与天数拉取追剧周日历（Trakt 我的日历 ∪ 本地订阅/Watchlist ∪ 媒体库在更剧集的 TMDB 真实排期补齐）。
#[tauri::command]
pub async fn trakt_calendar_week(
    app: AppHandle,
    start_date: String,
    days: Option<i64>,
    force: Option<bool>,
) -> Result<Value, String> {
    let start = start_date.trim().to_string();
    if start.len() != 10 {
        return Err("start_date 须为 YYYY-MM-DD".into());
    }
    let days = days.unwrap_or(7).clamp(1, 31);
    let end = add_days_ymd(&start, days - 1);
    let force = force.unwrap_or(false);
    let slug = slug_or_default(&app);
    let cache_key = format!("json:trakt:cal:v4:{slug}:{start}:{days}");

    if !force {
        if let Some(cached) = disk_cache::json_get(&cache_key, TRACKING_TTL_SECS) {
            return Ok(cached);
        }
    }

    let mut items: Vec<Value> = Vec::new();
    let mut covered_shows: HashSet<i64> = HashSet::new();
    let mut candidate_subs: Vec<(String, i64)> = load_calendar_subs(&app)
        .into_iter()
        .filter(|s| s.tmdb_id > 0)
        .map(|s| (s.media_type, s.tmdb_id))
        .collect();
    let mut explicit_sub_ids: HashSet<i64> = candidate_subs.iter().map(|(_, id)| *id).collect();

    if is_trakt_connected(&app) {
        let cal_path = format!("/calendars/my/shows/{start}/{days}");
        let (cal_res, wl_res) = tokio::join!(
            trakt_authed_req(&app, reqwest::Method::GET, &cal_path, None),
            trakt_authed_req(&app, reqwest::Method::GET, "/sync/watchlist/shows/added/asc?limit=40", None),
        );
        let (code, val) = cal_res?;
        if code >= 400 {
            return Err(format!("获取 Trakt 周日历失败（HTTP {code}）"));
        }
        let arr = val.as_array().cloned().unwrap_or_default();

        let mut need_meta: Vec<(String, i64)> = Vec::new();
        for x in &arr {
            if let Some(id) = x.pointer("/show/ids/tmdb").and_then(|v| v.as_i64()).filter(|&n| n > 0) {
                covered_shows.insert(id);
                let key = ("tv".to_string(), id);
                if !need_meta.contains(&key) {
                    need_meta.push(key);
                }
            }
        }
        need_meta.truncate(60);
        let meta_map = enrich_tmdb_batch(&need_meta).await;

        for x in arr {
            items.push(build_calendar_entry(&x, &meta_map));
        }

        if let Ok((wl_code, wl_val)) = wl_res {
            if wl_code < 400 {
                for x in wl_val.as_array().cloned().unwrap_or_default() {
                    if let Some(tid) = x.pointer("/show/ids/tmdb").and_then(|v| v.as_i64()).filter(|&n| n > 0) {
                        explicit_sub_ids.insert(tid);
                        let pair = ("tv".to_string(), tid);
                        if !candidate_subs.contains(&pair) {
                            candidate_subs.push(pair);
                        }
                    }
                }
            }
        }
    }

    // 无论是否连接 Trakt：自动把飞牛媒体库中正在连载/更新的剧集纳入本周排期检查
    for tid in collect_ongoing_library_tv_ids(&app, force).await {
        let pair = ("tv".to_string(), tid);
        if !candidate_subs.contains(&pair) {
            candidate_subs.push(pair);
        }
    }

    // 对 Trakt 日历未下发的订阅/Watchlist/库内在更剧集，用 TMDB 真实排期（nextEp / lastEp / 当季集数 air_date）补齐本周日历
    let fallback_targets: Vec<(String, i64)> = candidate_subs
        .into_iter()
        .filter(|(_, tid)| !covered_shows.contains(tid))
        .take(56)
        .collect();
    if !fallback_targets.is_empty() {
        let sem = std::sync::Arc::new(tokio::sync::Semaphore::new(ENRICH_CONCURRENCY));
        let mut futs = Vec::with_capacity(fallback_targets.len());
        for (mt, tid) in fallback_targets {
            let sem = sem.clone();
            let s = start.clone();
            let e = end.clone();
            futs.push(async move {
                let _permit = sem.acquire().await.ok();
                (mt.clone(), tid, tmdb::schedule_entries_in_range(&mt, tid, &s, &e).await)
            });
        }
        for (mt, tid, sched_opt) in futures_util::future::join_all(futs).await {
            let Some(sched) = sched_opt else { continue };
            let from_library = !explicit_sub_ids.contains(&tid);
            let title = sched.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
            let orig = sched.get("originalTitle").and_then(|v| v.as_str()).unwrap_or("").to_string();
            let poster = sched.get("poster").and_then(|v| v.as_str()).unwrap_or("").to_string();
            let backdrop = sched.get("backdropPath").and_then(|v| v.as_str()).unwrap_or("").to_string();
            if let Some(eps) = sched.get("weekEpisodes").and_then(|v| v.as_array()) {
                for ep in eps {
                    let air_date = ep.get("airDate").and_then(|v| v.as_str()).unwrap_or("");
                    if air_date.is_empty() {
                        continue;
                    }
                    items.push(json!({
                        "traktId": 0,
                        "tmdbId": tid,
                        "mediaType": mt,
                        "title": title,
                        "originalTitle": orig,
                        "rawTitle": orig,
                        "poster": poster,
                        "backdropPath": backdrop,
                        "firstAired": air_date,
                        "season": ep.get("season").and_then(|v| v.as_i64()).unwrap_or(0),
                        "episode": ep.get("episode").and_then(|v| v.as_i64()).unwrap_or(0),
                        "episodeTitle": ep.get("episodeTitle").and_then(|v| v.as_str()).unwrap_or(""),
                        "fromLibrary": from_library,
                    }));
                }
            }
        }
    }

    let out = json!({
        "startDate": start,
        "days": days,
        "items": items,
    });
    disk_cache::json_put(&cache_key, &out);
    Ok(out)
}

/// 追剧开关（本地日历订阅 ∪ Trakt watchlist/hidden，确保添加后有更新立刻入历）：
#[tauri::command]
pub async fn trakt_toggle_watch(
    app: AppHandle,
    media_type: String,
    tmdb_id: i64,
    follow: bool,
) -> Result<Value, String> {
    if tmdb_id <= 0 {
        return Err("缺少有效 tmdb_id".into());
    }
    let mt = if media_type == "movie" { "movie" } else { "tv" };

    // 1) 同步维护本地日历订阅表（无论是否绑定 Trakt 均可即时生效）
    let mut subs = load_calendar_subs(&app);
    subs.retain(|s| !(s.tmdb_id == tmdb_id && s.media_type == mt));
    if follow {
        subs.insert(
            0,
            CalendarSub {
                tmdb_id,
                media_type: mt.to_string(),
                added_at: now_ms(),
            },
        );
    }
    save_calendar_subs(&app, &subs);

    // 2) 已连接 Trakt 时同步写入/移出 Trakt Watchlist 与隐藏列表
    let mut trakt_synced = false;
    if is_trakt_connected(&app) {
        let key = if mt == "movie" { "movies" } else { "shows" };
        let payload = json!({ key: [{ "ids": { "tmdb": tmdb_id } }] });
        if follow {
            let (c1, _) = trakt_authed_req(&app, reqwest::Method::POST, "/sync/watchlist", Some(&payload)).await?;
            let _ = trakt_authed_req(&app, reqwest::Method::POST, "/users/hidden/calendar/remove", Some(&payload)).await;
            if c1 == 420 {
                return Err("Trakt 待看清单已达非会员上限".into());
            }
            if c1 >= 400 {
                return Err(format!("加入追剧失败（HTTP {c1}）"));
            }
            trakt_synced = true;
        } else {
            let _ = trakt_authed_req(&app, reqwest::Method::POST, "/sync/watchlist/remove", Some(&payload)).await;
            if key == "shows" {
                let _ = trakt_authed_req(&app, reqwest::Method::POST, "/users/hidden/calendar", Some(&payload)).await;
            }
            trakt_synced = true;
        }
    }

    // 3) 立即失效周日历与追踪总览缓存
    disk_cache::invalidate_prefix("json:trakt:tracking:");
    disk_cache::invalidate_prefix("json:trakt:cal:");

    // 4) 查询 TMDB 排期摘要返回真实更新日期给前端提示
    let sched = if follow {
        tmdb::fetch_schedule_summary(mt, tmdb_id).await
    } else {
        None
    };

    Ok(json!({
        "ok": true,
        "following": follow,
        "traktSynced": trakt_synced,
        "nextAirDate": sched.as_ref().and_then(|v| v.pointer("/nextEp/airDate")).and_then(|v| v.as_str()).unwrap_or(""),
        "lastAirDate": sched.as_ref().and_then(|v| v.pointer("/lastEp/airDate")).and_then(|v| v.as_str()).unwrap_or(""),
        "releaseDate": sched.as_ref().and_then(|v| v.get("releaseDate")).and_then(|v| v.as_str()).unwrap_or(""),
    }))
}

/// 「不再继续」联动 Trakt（WWPlayer §2.8）：
///   1. 删除指定 playback_ids（DELETE /sync/playback/{id}）
///   2. 若传 show_tmdb_id，则调用 POST /users/hidden/progress_watched 隐藏整部剧的进度防复活
#[tauri::command]
pub async fn trakt_dismiss_continue(
    app: AppHandle,
    playback_ids: Option<Vec<i64>>,
    show_tmdb_id: Option<i64>,
) -> Result<Value, String> {
    for pid in playback_ids.unwrap_or_default() {
        if pid > 0 {
            let _ = trakt_authed_req(
                &app,
                reqwest::Method::DELETE,
                &format!("/sync/playback/{pid}"),
                None,
            )
            .await;
        }
    }
    if let Some(tid) = show_tmdb_id.filter(|&x| x > 0) {
        let payload = json!({ "shows": [{ "ids": { "tmdb": tid } }] });
        let (c, _) = trakt_authed_req(
            &app,
            reqwest::Method::POST,
            "/users/hidden/progress_watched",
            Some(&payload),
        )
        .await?;
        if c >= 400 {
            return Err(format!("隐藏追剧进度失败（HTTP {c}）"));
        }
    }
    Ok(json!({ "ok": true }))
}

/// Trakt 观看历史与时长统计（WWPlayer §2.5 口径：走非 VIP `/users/me/history`）。
#[tauri::command]
pub async fn trakt_watch_history(app: AppHandle, force: Option<bool>) -> Result<Value, String> {
    let force = force.unwrap_or(false);
    let slug = slug_or_default(&app);
    let cache_key = format!("json:trakt:history:v1:{slug}");

    if !force {
        if let Some(cached) = disk_cache::json_get(&cache_key, HISTORY_TTL_SECS) {
            return Ok(cached);
        }
    }

    let (code, val) = trakt_authed_req(
        &app,
        reqwest::Method::GET,
        "/users/me/history?extended=full&limit=100",
        None,
    )
    .await?;
    if code >= 400 {
        return Err(format!("获取 Trakt 观看历史失败（HTTP {code}）"));
    }
    let arr = val.as_array().cloned().unwrap_or_default();

    let mut total_minutes = 0i64;
    let mut movie_count = 0i64;
    let mut episode_count = 0i64;
    let mut days_set = HashSet::new();
    let mut by_title: HashMap<String, (String, i64, i64, String)> = HashMap::new();

    for entry in &arr {
        let tp = entry.get("type").and_then(|v| v.as_str()).unwrap_or("");
        let watched_at = entry.get("watched_at").and_then(|v| v.as_str()).unwrap_or("");
        if watched_at.len() >= 10 {
            days_set.insert(watched_at[..10].to_string());
        }
        let (title, runtime, key) = if tp == "episode" {
            episode_count += 1;
            let show = entry.get("show").unwrap_or(&Value::Null);
            let ep = entry.get("episode").unwrap_or(&Value::Null);
            let t = show.get("title").and_then(|v| v.as_str()).unwrap_or("未知剧集").to_string();
            let rt = ep
                .get("runtime")
                .and_then(|v| v.as_i64())
                .or_else(|| show.get("runtime").and_then(|v| v.as_i64()))
                .unwrap_or(0);
            let tid = show.pointer("/ids/trakt").and_then(|v| v.as_i64()).unwrap_or(0);
            (t.clone(), rt, format!("show:{tid}:{t}"))
        } else {
            movie_count += 1;
            let mv = entry.get("movie").unwrap_or(&Value::Null);
            let t = mv.get("title").and_then(|v| v.as_str()).unwrap_or("未知电影").to_string();
            let rt = mv.get("runtime").and_then(|v| v.as_i64()).unwrap_or(0);
            let tid = mv.pointer("/ids/trakt").and_then(|v| v.as_i64()).unwrap_or(0);
            (t.clone(), rt, format!("movie:{tid}:{t}"))
        };
        total_minutes += runtime;
        let rec = by_title
            .entry(key)
            .or_insert_with(|| (title, 0, 0, tp.to_string()));
        rec.1 += runtime;
        rec.2 += 1;
    }

    let mut top: Vec<Value> = by_title
        .into_values()
        .map(|(title, mins, plays, kind)| {
            json!({
                "title": title,
                "minutes": mins,
                "plays": plays,
                "type": kind,
            })
        })
        .collect();
    top.sort_by(|a, b| {
        let ma = a.get("minutes").and_then(|v| v.as_i64()).unwrap_or(0);
        let mb = b.get("minutes").and_then(|v| v.as_i64()).unwrap_or(0);
        mb.cmp(&ma)
    });
    top.truncate(10);

    let out = json!({
        "entries": arr.len(),
        "totalMinutes": total_minutes,
        "movies": movie_count,
        "episodes": episode_count,
        "activeDays": days_set.len(),
        "topTitles": top,
    });
    disk_cache::json_put(&cache_key, &out);
    Ok(out)
}

/// 解析 Trakt `/users/{slug}/stats` 官方「所有时间」统计响应。
fn parse_trakt_all_time_stats(v: &Value) -> Option<Value> {
    if !v.is_object() {
        return None;
    }
    let movies = v.get("movies");
    let shows = v.get("shows");
    let seasons = v.get("seasons");
    let episodes = v.get("episodes");
    let ratings = v.get("ratings");
    // 至少包含 movies / shows / episodes 之一才视为有效 stats 响应
    if movies.is_none() && shows.is_none() && episodes.is_none() {
        return None;
    }

    let get_i64 = |obj: Option<&Value>, key: &str| -> i64 {
        obj.and_then(|o| o.get(key)).and_then(|x| x.as_i64()).unwrap_or(0)
    };

    let watched_movies = get_i64(movies, "watched");
    let watched_shows = get_i64(shows, "watched");
    let watched_episodes = get_i64(episodes, "watched");
    let movie_plays = get_i64(movies, "plays");
    let episode_plays = get_i64(episodes, "plays");
    let total_plays = movie_plays + episode_plays;
    let total_minutes = get_i64(movies, "minutes") + get_i64(episodes, "minutes");
    let ratings_count = get_i64(ratings, "total");
    let comments_count = get_i64(movies, "comments")
        + get_i64(shows, "comments")
        + get_i64(seasons, "comments")
        + get_i64(episodes, "comments");

    let mut dist = [0i64; 5];
    if let Some(dobj) = ratings.and_then(|r| r.get("distribution")).and_then(|d| d.as_object()) {
        for (k, val) in dobj {
            if let (Ok(score), Some(cnt)) = (k.parse::<i64>(), val.as_i64()) {
                if (1..=10).contains(&score) && cnt > 0 {
                    let star = ((score + 1) / 2).clamp(1, 5) as usize;
                    dist[star - 1] += cnt;
                }
            }
        }
    }

    Some(json!({
        "watchedMovies": watched_movies,
        "watchedShows": watched_shows,
        "watchedEpisodes": watched_episodes,
        "totalPlays": total_plays,
        "totalMinutes": total_minutes,
        "ratingsCount": ratings_count,
        "commentsCount": comments_count,
        "ratingDist": dist,
    }))
}

/// 用户「所有时间」统计：
/// · 优先走官方轻量非 VIP 端点 `GET /users/{slug}/stats`；
/// · Trakt 上游对该端点有 1 小时公共 CDN 缓存（`s-maxage=3600`），同步后常返回 HTTP 200 的全 0 JSON；
///   因此当 stats 返回全 0（或请求失败）时，自动走实时鉴权接口 `/sync/watched/shows?extended=noseasons`
///   与 `/sync/watched/movies` 交叉核验并取较大值；且全 0 结果不落盘缓存。
#[tauri::command]
pub async fn trakt_user_stats(app: AppHandle, force: Option<bool>) -> Result<Value, String> {
    let force = force.unwrap_or(false);
    let slug = slug_or_default(&app);
    // v3 缓存键：自动淘汰旧版被 Trakt CDN 全 0 污染的缓存
    let cache_key = format!("json:trakt:stats:v3:{slug}");

    if !force {
        if let Some(cached) = disk_cache::json_get(&cache_key, STATS_TTL_SECS) {
            return Ok(cached);
        }
    }

    let primary_path = format!("/users/{slug}/stats");
    let mut stats_res = trakt_authed_req(&app, reqwest::Method::GET, &primary_path, None).await;
    if let Err(e) = &stats_res {
        if e.contains("未连接") || e.contains("失效") {
            return Err(e.clone());
        }
    }

    let primary_ok = matches!(&stats_res, Ok((c, _)) if *c < 400);
    if !primary_ok && slug != "me" {
        stats_res = trakt_authed_req(&app, reqwest::Method::GET, "/users/me/stats", None).await;
    }

    let parsed_stats = stats_res
        .ok()
        .and_then(|(code, val)| if code < 400 { parse_trakt_all_time_stats(&val) } else { None });

    if let Some(ref st) = parsed_stats {
        let plays = st.get("totalPlays").and_then(|v| v.as_i64()).unwrap_or(0);
        let shows = st.get("watchedShows").and_then(|v| v.as_i64()).unwrap_or(0);
        let movies = st.get("watchedMovies").and_then(|v| v.as_i64()).unwrap_or(0);
        if plays > 0 || shows > 0 || movies > 0 {
            disk_cache::json_put(&cache_key, st);
            return Ok(st.clone());
        }
    }

    // stats 失败或 Trakt CDN 返回全 0：走实时鉴权接口交叉核验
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

    let movies_opt = wm_res
        .ok()
        .and_then(|(c, v)| if c < 400 { v.as_array().cloned() } else { None });
    let shows_opt = ws_res
        .ok()
        .and_then(|(c, v)| if c < 400 { v.as_array().cloned() } else { None });
    let ratings_opt = rt_res
        .ok()
        .and_then(|(c, v)| if c < 400 { v.as_array().cloned() } else { None });

    if parsed_stats.is_none() && movies_opt.is_none() && shows_opt.is_none() && ratings_opt.is_none() {
        return Err("获取 Trakt 统计失败，请稍后重试".into());
    }

    let movies = movies_opt.unwrap_or_default();
    let shows = shows_opt.unwrap_or_default();
    let ratings = ratings_opt.unwrap_or_default();

    let rt_watched_movies = movies.len() as i64;
    let rt_watched_shows = shows.len() as i64;
    let rt_watched_episodes: i64 = shows
        .iter()
        .map(|x| x.get("plays").and_then(|v| v.as_i64()).unwrap_or(0))
        .sum();
    let rt_total_plays: i64 = movies
        .iter()
        .chain(shows.iter())
        .map(|x| x.get("plays").and_then(|v| v.as_i64()).unwrap_or(1))
        .sum();

    let mut dist = [0i64; 5];
    for r in &ratings {
        if let Some(score) = r.get("rating").and_then(|v| v.as_i64()) {
            let star = ((score + 1) / 2).clamp(1, 5) as usize;
            dist[star - 1] += 1;
        }
    }

    let base_get = |k: &str| -> i64 {
        parsed_stats
            .as_ref()
            .and_then(|s| s.get(k))
            .and_then(|v| v.as_i64())
            .unwrap_or(0)
    };

    let watched_movies = rt_watched_movies.max(base_get("watchedMovies"));
    let watched_shows = rt_watched_shows.max(base_get("watchedShows"));
    let watched_episodes = rt_watched_episodes.max(base_get("watchedEpisodes"));
    let total_plays = rt_total_plays.max(base_get("totalPlays"));
    let total_minutes = base_get("totalMinutes");
    let ratings_count = (ratings.len() as i64).max(base_get("ratingsCount"));
    let comments_count = base_get("commentsCount");

    let out = json!({
        "watchedMovies": watched_movies,
        "watchedShows": watched_shows,
        "watchedEpisodes": watched_episodes,
        "totalPlays": total_plays,
        "totalMinutes": total_minutes,
        "ratingsCount": ratings_count,
        "commentsCount": comments_count,
        "ratingDist": dist,
    });
    if total_plays > 0 || watched_shows > 0 || watched_movies > 0 || ratings_count > 0 || comments_count > 0 {
        disk_cache::json_put(&cache_key, &out);
    }
    Ok(out)
}

fn emit_sync_progress(app: &AppHandle, payload: Value) {
    let _ = app.emit("trakt:sync-progress", payload);
}

/// 将飞牛媒体库已识别作品同步到 Trakt（`POST /sync/history`），分阶段实时上报进度事件。
#[tauri::command]
pub async fn trakt_sync_history(app: AppHandle, state: State<'_, AppState>) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    if cfg.token.is_empty() || cfg.server.is_empty() {
        let msg = "请先登录飞牛账号再同步媒体库";
        emit_sync_progress(&app, json!({ "stage": "error", "message": msg, "percent": 0 }));
        return Err(msg.into());
    }

    const PAGE_SIZE: usize = 200;
    const MAX_PAGES: usize = 20;
    // 单批 25 部：剧集在 Trakt 服务端会展开成大量集记录，过大容易触发网关超时
    const BATCH_SIZE: usize = 25;

    emit_sync_progress(
        &app,
        json!({
            "stage": "scanning",
            "message": "正在扫描媒体库…",
            "scanned": 0,
            "total": 0,
            "percent": 2,
        }),
    );

    let client = fnapi::new_client();
    let mut all_items: Vec<Value> = Vec::new();
    let mut lib_total: usize = 0;

    for page in 1..=MAX_PAGES {
        let body = json!({
            "tags": { "type": ["Movie", "TV"] },
            "sort_type": "DESC",
            "sort_column": "create_time",
            "exclude_grouped_video": 1,
            "page": page,
            "page_size": PAGE_SIZE,
        });
        let res = match client
            .call(&cfg.server, "/v/api/v1/item/list", "POST", &cfg.token, Some(body))
            .await
        {
            Ok(v) => v,
            Err(e) => {
                emit_sync_progress(&app, json!({ "stage": "error", "message": &e, "percent": 0 }));
                return Err(e);
            }
        };
        if lib_total == 0 {
            lib_total = res
                .pointer("/data/total")
                .or_else(|| res.get("total"))
                .and_then(|v| v.as_u64())
                .unwrap_or(0) as usize;
        }
        let list = res
            .pointer("/data/list")
            .or_else(|| res.get("list"))
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();
        let page_len = list.len();
        all_items.extend(list);

        let scanned = all_items.len();
        let scan_pct = if lib_total > 0 {
            ((scanned * 15) / lib_total).clamp(3, 15)
        } else {
            (page * 3).min(15)
        };
        emit_sync_progress(
            &app,
            json!({
                "stage": "scanning",
                "message": if lib_total > 0 {
                    format!("正在扫描媒体库 {scanned}/{lib_total}…")
                } else {
                    format!("正在扫描媒体库（已扫描 {scanned} 项）…")
                },
                "scanned": scanned,
                "total": lib_total,
                "percent": scan_pct,
            }),
        );

        if page_len < PAGE_SIZE || (lib_total > 0 && scanned >= lib_total) {
            break;
        }
    }

    let mut seen_movies: HashSet<i64> = HashSet::new();
    let mut seen_shows: HashSet<i64> = HashSet::new();
    let mut movies = Vec::new();
    let mut shows = Vec::new();
    let mut skipped = 0usize;

    for it in all_items {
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
            if seen_movies.insert(tmdb_id) {
                movies.push(json!({ "ids": { "tmdb": tmdb_id } }));
            }
        } else if tp == "TV" && seen_shows.insert(tmdb_id) {
            shows.push(json!({ "ids": { "tmdb": tmdb_id } }));
        }
    }

    let submit_total = movies.len() + shows.len();
    if submit_total == 0 {
        emit_sync_progress(
            &app,
            json!({
                "stage": "done",
                "message": "没有可同步的已识别作品",
                "done": 0,
                "total": 0,
                "percent": 100,
                "addedMovies": 0,
                "addedEpisodes": 0,
                "notFound": 0,
                "skipped": skipped,
                "submittedMovies": 0,
                "submittedShows": 0,
            }),
        );
        return Ok(json!({
            "addedMovies": 0,
            "addedEpisodes": 0,
            "notFound": 0,
            "skipped": skipped,
            "submittedMovies": 0,
            "submittedShows": 0,
            "message": "没有可同步的已识别作品",
        }));
    }

    // 按批提交，向前端汇报真实上传进度
    let mut batches: Vec<(Vec<Value>, Vec<Value>)> = Vec::new();
    for chunk in movies.chunks(BATCH_SIZE) {
        batches.push((chunk.to_vec(), Vec::new()));
    }
    for chunk in shows.chunks(BATCH_SIZE) {
        batches.push((Vec::new(), chunk.to_vec()));
    }

    let mut done_items = 0usize;
    let mut added_movies = 0i64;
    let mut added_episodes = 0i64;
    let mut not_found = 0usize;

    for (m_batch, s_batch) in batches {
        let batch_len = m_batch.len() + s_batch.len();
        let pct_before = 15 + ((done_items * 85) / submit_total);
        emit_sync_progress(
            &app,
            json!({
                "stage": "uploading",
                "message": format!("正在同步到 Trakt {done_items}/{submit_total}…"),
                "done": done_items,
                "total": submit_total,
                "percent": pct_before.min(99),
                "addedMovies": added_movies,
                "addedEpisodes": added_episodes,
                "notFound": not_found,
                "skipped": skipped,
            }),
        );

        let payload = json!({ "movies": m_batch, "shows": s_batch });
        let (code, out) =
            match trakt_authed_req(&app, reqwest::Method::POST, "/sync/history", Some(&payload)).await {
                Ok(r) => r,
                Err(e) => {
                    emit_sync_progress(&app, json!({ "stage": "error", "message": &e, "percent": pct_before }));
                    return Err(e);
                }
            };
        if code >= 400 {
            let msg = format!("同步到 Trakt 失败（HTTP {code}）");
            emit_sync_progress(&app, json!({ "stage": "error", "message": &msg, "percent": pct_before }));
            return Err(msg);
        }

        added_movies += out.pointer("/added/movies").and_then(|v| v.as_i64()).unwrap_or(0);
        added_episodes += out.pointer("/added/episodes").and_then(|v| v.as_i64()).unwrap_or(0);
        let nf: usize = ["movies", "shows", "seasons", "episodes"]
            .iter()
            .filter_map(|k| out.pointer(&format!("/not_found/{k}")).and_then(|v| v.as_array()))
            .map(|a| a.len())
            .sum();
        not_found += nf;
        done_items += batch_len;

        let pct_after = 15 + ((done_items * 85) / submit_total);
        emit_sync_progress(
            &app,
            json!({
                "stage": "uploading",
                "message": format!("正在同步到 Trakt {done_items}/{submit_total}…"),
                "done": done_items,
                "total": submit_total,
                "percent": pct_after.min(99),
                "addedMovies": added_movies,
                "addedEpisodes": added_episodes,
                "notFound": not_found,
                "skipped": skipped,
            }),
        );
    }

    let summary = format!("同步完成：新增电影 {added_movies} 部 / 剧集 {added_episodes} 集");
    emit_sync_progress(
        &app,
        json!({
            "stage": "done",
            "message": summary,
            "done": submit_total,
            "total": submit_total,
            "percent": 100,
            "addedMovies": added_movies,
            "addedEpisodes": added_episodes,
            "notFound": not_found,
            "skipped": skipped,
            "submittedMovies": movies.len(),
            "submittedShows": shows.len(),
        }),
    );

    Ok(json!({
        "addedMovies": added_movies,
        "addedEpisodes": added_episodes,
        "notFound": not_found,
        "skipped": skipped,
        "submittedMovies": movies.len(),
        "submittedShows": shows.len(),
    }))
}

/// 实时播放打点（显式传 tmdb_id）。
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

/// 播放自动 Scrobble（由 `usePlaybackProgress` 触发，对齐 WWPlayer §2.3）：
///   · 未连接 Trakt 直接静默返回；
///   · ≥92% 的 start/pause 不发（防 Trakt 4xx，等 stop 落完成）；
///   · stop 且 ≥92% 时**在请求前落完成门闩**（24h 内不重复打开）；
///   · stop ≥92% 失败时自动降级 `POST /sync/history` 补报已看。
#[tauri::command]
pub async fn trakt_scrobble_guid(
    app: AppHandle,
    state: State<'_, AppState>,
    item_guid: String,
    action: String,
    progress: f64,
) -> Result<Value, String> {
    if access_token(&load_session(&app)).is_empty() {
        return Ok(json!({ "skipped": true, "reason": "not_connected" }));
    }
    let guid = item_guid.trim();
    if guid.is_empty() || guid.starts_with("webrs:") {
        return Ok(json!({ "skipped": true }));
    }
    let act = match action.trim() {
        "start" => "start",
        "pause" => "pause",
        "stop" => "stop",
        _ => return Ok(json!({ "skipped": true })),
    };
    let pct = progress.clamp(0.0, 100.0);
    if (act == "start" || act == "pause") && (pct < 1.0 || pct >= COMPLETE_RATIO_PCT) {
        return Ok(json!({ "skipped": true, "reason": "threshold" }));
    }

    // 检查完成门闩（24h 内同一 item 完成不再重复打点）
    let now = now_ms();
    if let Ok(mut gate) = completion_gate().lock() {
        if let Some(&ts) = gate.get(guid) {
            if now - ts < 24 * 3600 * 1000 {
                return Ok(json!({ "skipped": true, "reason": "completed_gate" }));
            }
        }
        if act == "stop" && pct >= COMPLETE_RATIO_PCT {
            gate.insert(guid.to_string(), now);
        }
    }

    // 解析 item_guid → tmdb_id + season/episode（优先缓存）
    let resolved = {
        let hit = resolved_play_cache().lock().ok().and_then(|g| g.get(guid).cloned());
        if let Some(r) = hit {
            Some(r)
        } else {
            let cfg = state.config.read().await.clone();
            if cfg.token.is_empty() || cfg.server.is_empty() {
                None
            } else {
                let client = fnapi::new_client();
                if let Ok(res) = client
                    .call(&cfg.server, "/v/api/v1/play/info", "POST", &cfg.token, Some(json!({ "item_guid": guid })))
                    .await
                {
                    let item = res.pointer("/data/item").unwrap_or(&res);
                    let trim = item.get("trim_id").and_then(|v| v.as_str()).unwrap_or("");
                    let (tmdb_s, _) = history::parse_trim_ids(trim);
                    let tmdb_id = tmdb_s.parse::<i64>().unwrap_or(0);
                    if tmdb_id > 0 {
                        let is_ep = item.get("type").and_then(|v| v.as_str()) == Some("Episode");
                        let r = ResolvedPlayItem {
                            tmdb_id,
                            is_episode: is_ep,
                            season: item.get("season_number").and_then(|v| v.as_i64()).unwrap_or(1),
                            episode: item.get("episode_number").and_then(|v| v.as_i64()).unwrap_or(1),
                        };
                        if let Ok(mut g) = resolved_play_cache().lock() {
                            g.insert(guid.to_string(), r.clone());
                        }
                        Some(r)
                    } else {
                        None
                    }
                } else {
                    None
                }
            }
        }
    };

    let Some(r) = resolved else {
        return Ok(json!({ "skipped": true, "reason": "no_tmdb_id" }));
    };

    let body = if r.is_episode {
        json!({
            "progress": pct,
            "show": { "ids": { "tmdb": r.tmdb_id } },
            "episode": { "season": r.season, "number": r.episode },
        })
    } else {
        json!({
            "progress": pct,
            "movie": { "ids": { "tmdb": r.tmdb_id } },
        })
    };

    let res = trakt_authed_req(&app, reqwest::Method::POST, &format!("/scrobble/{act}"), Some(&body)).await;
    match res {
        Ok((code, out)) if code < 400 => Ok(json!({ "ok": true, "action": act, "data": out })),
        _ if act == "stop" && pct >= COMPLETE_RATIO_PCT => {
            // stop 失败降级 /sync/history 补报已看（WWPlayer §2.3）
            let fb = if r.is_episode {
                json!({ "shows": [{ "ids": { "tmdb": r.tmdb_id }, "seasons": [{ "number": r.season, "episodes": [{ "number": r.episode }] }] }] })
            } else {
                json!({ "movies": [{ "ids": { "tmdb": r.tmdb_id } }] })
            };
            let _ = trakt_authed_req(&app, reqwest::Method::POST, "/sync/history", Some(&fb)).await;
            Ok(json!({ "ok": true, "fallback": "sync_history" }))
        }
        _ => Ok(json!({ "ok": false })),
    }
}
