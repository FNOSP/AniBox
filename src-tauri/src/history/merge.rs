//! 飞牛 play/list 与本机历史融合、剧集聚合、季→剧元数据富化与年度观影报告。

use serde_json::{json, Value};
use tauri::AppHandle;
use super::days::{load_days, today_key};
use super::store::{load, WatchRecord, ENRICH_CONCURRENCY, ENRICH_MAX_FETCHES, MIN_VALID_MS};

/// 飞牛 play/list ∪ 本机记录 → 统一结构（camelCase，前端直接消费）。
/// 纯函数（不触网），单测覆盖去重/排序口径；「季→剧」富化见 [`enrich_series`]。
pub fn merge(fnos: Option<&Value>, local: Vec<WatchRecord>) -> Vec<Value> {
    let mut out: Vec<Value> = Vec::new();
    let mut idx: std::collections::HashMap<String, usize> = std::collections::HashMap::new();

    // ① 本机记录先入（都带真实时间戳）
    for r in local {
        if r.guid.is_empty() {
            continue;
        }
        idx.insert(r.guid.clone(), out.len());
        out.push(record_to_json(&r));
    }

    // ② 飞牛条目并入（同 guid 按「更新的那条」合并）
    if let Some(v) = fnos {
        for it in fnos_items(v) {
            let m = fnos_to_json(it);
            let guid = m.get("guid").and_then(|x| x.as_str()).unwrap_or("").to_string();
            if guid.is_empty() {
                continue;
            }
            match idx.get(&guid).copied() {
                Some(i) => merge_same_guid(&mut out[i], &m),
                None => {
                    idx.insert(guid, out.len());
                    out.push(m);
                }
            }
        }
    }

    // ③ 时间倒序；无时间戳的（played_at=0）保持插入序沉底（sort_by 是稳定排序）
    out.sort_by(|a, b| played_at_of(b).cmp(&played_at_of(a)));
    out
}

/// 观影记录可见口径：
///   · [lc-1667] **个人视频（type=Video/Directory）取不到封面（poster 为空）** → 默认不计算；
///     正规影视条目即便暂时缺海报仍保留，避免误伤刮削失败的内容。
///   · [lc-1747] 在线源（webrs）功能恢复：不再按 source 整条隐藏，列表 / 年度报告同口径可见。
pub fn visible_in_history(media_type: &str, poster: &str) -> bool {
    !(matches!(media_type, "Video" | "Directory") && poster.trim().is_empty())
}

/// [lc-1616] 作品级聚合：把「集」条目按作品归并成一张卡（纯函数，单测覆盖）。
///
/// 为什么：play/list 与本机历史都是**集**级 —— 同一部剧看 8 集就出 8 张卡；用户要「按部算」，
/// 一张卡 = 一部作品。
///
/// 作品键口径：优先用 [`enrich_series`] 补出的**剧 guid**（`seriesGuid`）；电影/在线源没有
/// `seriesGuid`，退化为条目自身 guid（在线源是 `webrs:<url>` 前缀键，天然不与飞牛 guid 相撞）。
/// ⚠ 富化失败（网络超限/无 token）的剧集条目 `seriesGuid` 为空 → 会退化成「每集一张卡」，
/// 这是**降级**而非错误（页面本身仍可用）；重新打开/有网后富化成功即自动并回一张。
///
/// 每部作品保留的字段：
///   · 海报/标题/锚点 id（tmdbId/bgmId）/来源名：取组内**首个非空**（海报已由富化换成竖版剧海报）；
///   · `playedAt` = 组内 max（最近观看时间）；
///   · `progress`/`episode` = **最近一次**那条（比 max 更准：看完第1集(1.0)再看第2集(0.2)
///     应显示"看到第2集 · 20%"而不是 1.0；据此判「已看完/在观看」也符合直觉）；
///   · `episodeCount` = 组内**不同集号标签**数（"看了几集"；电影/无集号为 0）；
///   · `sessions` = 组内全部条目按时间倒序（详情浮层的「播放记录」：时间 + 进度）。
pub fn aggregate_by_series(items: &[Value]) -> Vec<Value> {
    // 先按作品键分组（保持首次出现顺序，最后统一按时间倒序）
    let mut order: Vec<String> = Vec::new();
    let mut groups: std::collections::HashMap<String, Vec<Value>> = std::collections::HashMap::new();
    for it in items {
        let series = it.get("seriesGuid").and_then(|x| x.as_str()).unwrap_or("");
        let guid = it.get("guid").and_then(|x| x.as_str()).unwrap_or("");
        let key = if !series.is_empty() { series } else { guid };
        if key.is_empty() {
            continue;
        }
        if !groups.contains_key(key) {
            order.push(key.to_string());
        }
        groups.entry(key.to_string()).or_default().push(it.clone());
    }

    let mut out: Vec<Value> = Vec::new();
    for key in order {
        let Some(mut g) = groups.remove(&key) else { continue };
        // 组内按时间倒序 → g[0] = 最近一次
        g.sort_by(|a, b| played_at_of(b).cmp(&played_at_of(a)));
        let first_nonempty = |k: &str| -> String {
            g.iter()
                .find_map(|v| v.get(k).and_then(|x| x.as_str()).filter(|s| !s.is_empty()))
                .unwrap_or("")
                .to_string()
        };
        // 类型：任一条目是 Movie 即电影（剧集条目 type 为 Episode/TV/Season）
        let is_movie = g
            .iter()
            .any(|v| v.get("type").and_then(|x| x.as_str()) == Some("Movie"));
        let media_type = if is_movie {
            "Movie".to_string()
        } else {
            first_nonempty("type")
        };
        let source = g
            .iter()
            .find_map(|v| v.get("source").and_then(|x| x.as_str()).filter(|s| !s.is_empty()))
            .unwrap_or("fnos")
            .to_string();
        // 不同集号标签数（"看了几集"）
        let mut eps: Vec<String> = g
            .iter()
            .filter_map(|v| {
                v.get("episode")
                    .and_then(|x| x.as_str())
                    .filter(|s| !s.is_empty())
                    .map(|s| s.to_string())
            })
            .collect();
        eps.sort();
        eps.dedup();
        let latest = &g[0];
        let sessions: Vec<Value> = g
            .iter()
            .map(|v| {
                json!({
                    "playedAt": played_at_of(v),
                    "episode": v.get("episode").and_then(|x| x.as_str()).unwrap_or(""),
                    "progress": progress_of(v),
                })
            })
            .collect();
        out.push(json!({
            "guid": key.clone(),
            "seriesGuid": key,
            "title": first_nonempty("title"),
            "episode": latest.get("episode").and_then(|x| x.as_str()).unwrap_or(""),
            "episodeCount": eps.len(),
            "poster": first_nonempty("poster"),
            "tmdbId": first_nonempty("tmdbId"),
            "bgmId": first_nonempty("bgmId"),
            "type": media_type,
            "playedAt": g.iter().map(played_at_of).max().unwrap_or(0),
            "source": source,
            "sourceName": first_nonempty("sourceName"),
            "progress": progress_of(latest),
            // [lc-1631] 作品级时长（组内最大，通常每集相同）/ 是否有任一条目看完
            "durationMs": g.iter()
                .map(|v| v.get("durationMs").and_then(|x| x.as_u64()).unwrap_or(0))
                .max()
                .unwrap_or(0),
            "finished": g.iter().any(|v| v.get("finished").and_then(|x| x.as_bool()).unwrap_or(false)),
            "sessions": sessions,
        }));
    }
    // 作品间也按最近观看时间倒序（无时间的沉底，稳定排序保持插入序）
    out.sort_by(|a, b| played_at_of(b).cmp(&played_at_of(a)));
    out
}

/// 兼容两种形态：data 直接是数组（2026-10-16 实测如此）；防御 {list:[...]} 包装。
pub(super) fn fnos_items(v: &Value) -> &[Value] {
    if let Some(arr) = v.as_array() {
        return arr;
    }
    v.get("list")
        .and_then(|x| x.as_array())
        .map(|a| a.as_slice())
        .unwrap_or(&[])
}

pub(super) fn played_at_of(v: &Value) -> u64 {
    v.get("playedAt").and_then(|x| x.as_u64()).unwrap_or(0)
}

pub(super) fn progress_of(v: &Value) -> f64 {
    v.get("progress").and_then(|x| x.as_f64()).unwrap_or(0.0)
}

pub(super) fn record_to_json(r: &WatchRecord) -> Value {
    json!({
        "guid": r.guid.clone(),
        "title": r.title.clone(),
        "episode": r.episode.clone(),
        "poster": r.poster.clone(),
        "tmdbId": r.tmdb_id.clone(),
        "bgmId": r.bgm_id.clone(),
        "type": r.media_type.clone(),
        "playedAt": r.played_at,
        "source": r.source.clone(),
        "sourceName": r.source_name.clone(),
        "parentGuid": r.parent_guid.clone(),
        "seriesGuid": "",
        // [lc-1631] 本机记录也能带进度/时长/看完：播放结束回填后，卡片/统计/报告都用得到
        "progress": r.progress.clamp(0.0, 1.0),
        "durationMs": r.duration_ms,
        "watchedMs": r.watched_ms,
        "finished": r.finished,
    })
}

/// 飞牛 play/list 条目 → 统一结构。字段实测为 snake_case（guid/tv_title/title/type/poster/
/// season_number/episode_number/ts/duration/watched/parent_guid…），读取时做 camelCase 兼容。
pub(super) fn fnos_to_json(it: &Value) -> Value {
    let tv_title = str_of(it, &["tv_title", "tvTitle"]);
    let title = if tv_title.is_empty() {
        str_of(it, &["title"])
    } else {
        tv_title
    };
    let season = num_of(it, &["season_number", "seasonNumber"]) as i64;
    let episode = num_of(it, &["episode_number", "episodeNumber"]) as i64;
    let ts = num_of(it, &["ts"]);
    let duration = num_of(it, &["duration"]);
    let watched = num_of(it, &["watched"]) == 1.0;
    let mut progress = if duration > 0.0 {
        (ts / duration).clamp(0.0, 1.0)
    } else {
        0.0
    };
    if watched {
        progress = 1.0;
    }
    let (tmdb_id, bgm_id) = parse_trim_ids(&str_of(it, &["trim_id", "trimId"]));
    json!({
        "guid": str_of(it, &["guid"]),
        "title": title,
        "episode": episode_label(season, episode),
        "poster": pick_img(it.get("poster")),
        "tmdbId": tmdb_id,
        "bgmId": bgm_id,
        "type": str_of(it, &["type"]),
        "playedAt": parse_played_at(it),
        "source": "fnos",
        "sourceName": "",
        "parentGuid": str_of(it, &["parent_guid", "parentGuid"]),
        "seriesGuid": "",
        "progress": progress,
        // [lc-1631] 飞牛条目自带总时长（duration 秒）与 watched 标记 —— 报告按
        // 「进度 × 总时长」折算观看量时要用，别丢。
        "durationMs": if duration > 0.0 { (duration * 1000.0) as u64 } else { 0 },
        "watchedMs": 0,
        "finished": watched,
    })
}

/// 同 guid 合并（「取更新的那条」+ 空字段互补）：
/// 时间戳大的胜出；本机记录一定带时间戳、飞牛条目通常为 0 → 本机胜，飞牛补进度/海报等。
pub(super) fn merge_same_guid(existing: &mut Value, incoming: &Value) {
    let keep_incoming = played_at_of(incoming) > played_at_of(existing);
    let (mut keep, other) = if keep_incoming {
        (incoming.clone(), existing.clone())
    } else {
        (existing.clone(), incoming.clone())
    };
    for k in [
        "title", "episode", "poster", "tmdbId", "bgmId", "type", "sourceName", "parentGuid",
        "seriesGuid",
    ] {
        let cur = keep.get(k).and_then(|x| x.as_str()).unwrap_or("");
        if cur.is_empty() {
            if let Some(v) = other.get(k) {
                if v.as_str().map(|s| !s.is_empty()).unwrap_or(false) {
                    keep[k] = v.clone();
                }
            }
        }
    }
    // 进度取两者较大（飞牛侧为准；本机记录不记进度）
    keep["progress"] = json!(progress_of(&keep).max(progress_of(&other)));
    // [lc-1631] 总时长取较大（一方为 0 时用另一方的真实值）；看完状态取「或」
    let dur = |v: &Value| v.get("durationMs").and_then(|x| x.as_u64()).unwrap_or(0);
    keep["durationMs"] = json!(dur(&keep).max(dur(&other)));
    let fin = |v: &Value| v.get("finished").and_then(|x| x.as_bool()).unwrap_or(false);
    keep["finished"] = json!(fin(&keep) || fin(&other));
    *existing = keep;
}

/// 首页「继续观看」富化的单次网络请求预算（缓存命中不计）：
/// 覆盖首屏与多页横向翻页，避免 80+ 条冷启动时瞬间刷爆 NAS 网关，剩余条目随后续刷新渐进落盘。
const CONTINUE_ENRICH_MAX_FETCHES: usize = 24;
/// 继续观看富化并发上限（保守设为 4，避免与首页其他并发请求叠加触发飞牛 502）。
const CONTINUE_ENRICH_CONCURRENCY: usize = 4;

/// 剧集条目富化（观影记录页用）：用「季 guid」（parentGuid）换出「剧 guid」（seriesGuid）+ 竖版海报。
///
/// 为什么必须富化：play/info 与 play/list 给的都是**集**条目 —— 集海报是横版剧照
/// （实测 1000×563，当 2:3 卡片封面会被裁得很难看）、guid 是集 guid（点开详情需剧 guid
/// 才能出季/集列表）。季条目的 parent_guid 就是剧 guid、posters 是竖版（实测 2000×2825）。
///
/// 缓存优先（复用详情页同款 `detail:item:{guid}` 落盘缓存 120 天）：首次打开约 0.7s 拉完，
/// 之后零网络；网络失败/超限的条目保持原样（前端点击退化为集详情，不影响页面本身）。
pub async fn enrich_series(items: &mut [Value], server: &str, token: &str) {
    enrich_series_inner(items, server, token, ENRICH_MAX_FETCHES, ENRICH_CONCURRENCY, true).await;
}

/// 首页「继续观看」专用富化：
///   - 同样按 `parentGuid` 解析出 `seriesGuid`、`tmdbId`、`bgmId` 与 `seriesPoster`；
///   - **绝不覆盖非空的单集 16:9 横版 `poster`**（对齐 Web 端 `continue_watching.go`，仅原 `poster` 为空时兜底）；
///   - 按季 `parentGuid` 去重并限制并发（4 路）与单次网络预算（24 个未缓存季），避免压出飞牛 502。
pub async fn enrich_series_continue(items: &mut [Value], server: &str, token: &str) {
    enrich_series_inner(
        items,
        server,
        token,
        CONTINUE_ENRICH_MAX_FETCHES,
        CONTINUE_ENRICH_CONCURRENCY,
        false,
    )
    .await;
}

async fn enrich_series_inner(
    items: &mut [Value],
    server: &str,
    token: &str,
    max_fetches: usize,
    concurrency: usize,
    overwrite_poster: bool,
) {
    if token.is_empty() {
        return;
    }
    // 收集待富化项并按季 guid（parentGuid）去重分组：同季多集只拉一次网络并批量应用
    let mut order: Vec<String> = Vec::new();
    let mut by_season: std::collections::HashMap<String, Vec<usize>> =
        std::collections::HashMap::new();
    for (i, it) in items.iter().enumerate() {
        let series = it.get("seriesGuid").and_then(|x| x.as_str()).unwrap_or("");
        let parent = it.get("parentGuid").and_then(|x| x.as_str()).unwrap_or("");
        if !series.is_empty() || parent.is_empty() {
            continue;
        }
        let t = it.get("type").and_then(|x| x.as_str()).unwrap_or("");
        if !(t.contains("Episode") || t == "TV" || t == "Season") {
            continue;
        }
        if !by_season.contains_key(parent) {
            order.push(parent.to_string());
        }
        by_season.entry(parent.to_string()).or_default().push(i);
    }

    // 1. 磁盘缓存命中的季全部零网络直接应用（不受网络预算限制）
    let mut uncached: Vec<String> = Vec::new();
    for sg in order {
        let key = format!("detail:item:{}", sg);
        if let Some(v) = crate::disk_cache::json_get(&key, crate::DETAIL_TTL_SECS) {
            // [lc-1774] 兼容完整响应外壳（{code,data}）与已解包对象
            let inner = v.get("data").unwrap_or(&v);
            if let Some(indices) = by_season.get(&sg) {
                for &i in indices {
                    apply_enrich_with_options(&mut items[i], inner, overwrite_poster);
                }
            }
        } else {
            uncached.push(sg);
        }
    }

    if uncached.is_empty() || max_fetches == 0 {
        return;
    }
    uncached.truncate(max_fetches);
    let chunk_size = concurrency.max(1);
    for chunk in uncached.chunks(chunk_size) {
        let mut set = tokio::task::JoinSet::new();
        for sg in chunk {
            let server = server.to_string();
            let token = token.to_string();
            let sg_owned = sg.clone();
            set.spawn(async move {
                let client = crate::fnapi::new_client();
                let r = client
                    .call(&server, &format!("/v/api/v1/item/{}", sg_owned), "GET", &token, None)
                    .await;
                (sg_owned, r)
            });
        }
        while let Some(joined) = set.join_next().await {
            if let Ok((sg, Ok(v))) = joined {
                crate::disk_cache::json_put(&format!("detail:item:{}", sg), &v);
                let inner = v.get("data").unwrap_or(&v);
                if let Some(indices) = by_season.get(&sg) {
                    for &i in indices {
                        apply_enrich_with_options(&mut items[i], inner, overwrite_poster);
                    }
                }
            }
        }
    }
}

/// 季条目 → 补到集条目上：剧 guid + 海报（按调用方场景决定是否覆盖已有横图）+ 锚点 id 兜底。
pub(super) fn apply_enrich_with_options(
    item: &mut Value,
    season: &Value,
    overwrite_poster: bool,
) {
    let series = str_of(season, &["parent_guid", "parentGuid"]);
    if !series.is_empty() {
        item["seriesGuid"] = json!(series);
    }
    let mut poster = pick_img(season.get("posters"));
    if poster.is_empty() {
        poster = pick_img(season.get("poster"));
    }
    if !poster.is_empty() {
        item["seriesPoster"] = json!(poster);
        let cur_poster = item.get("poster").and_then(|x| x.as_str()).unwrap_or("").trim();
        if overwrite_poster || cur_poster.is_empty() {
            item["poster"] = json!(poster);
        }
    }
    let (tm, bg) = parse_trim_ids(&str_of(season, &["trim_id", "trimId"]));
    if !tm.is_empty() && item.get("tmdbId").and_then(|x| x.as_str()).unwrap_or("").is_empty() {
        item["tmdbId"] = json!(tm);
    }
    if !bg.is_empty() && item.get("bgmId").and_then(|x| x.as_str()).unwrap_or("").is_empty() {
        item["bgmId"] = json!(bg);
    }
}

/// 季条目 → 补到集条目上（观影记录页默认覆盖竖版海报）。
#[cfg(test)]
pub(super) fn apply_enrich(item: &mut Value, season: &Value) {
    apply_enrich_with_options(item, season, true);
}

/// 季集号 → 展示标签（"S2E1"；只有集号时"第5集"；都没有为空）。
pub fn episode_label(season: i64, episode: i64) -> String {
    if season > 0 && episode > 0 {
        format!("S{season}E{episode}")
    } else if episode > 0 {
        format!("第{episode}集")
    } else {
        String::new()
    }
}

/// 飞牛锚点 trim_id → (tmdb_id, bgm_id)：`tm12345` → TMDB、`bg12345` → Bangumi；
/// `tt*`（IMDb）与其它形态不落（本软件用 TMDB/BGM 定位，IMDb 由详情页链路自行解析）；
/// 纯数字按 TMDB 兜底（对齐前端 App.tsx 的同款口径）。
pub fn parse_trim_ids(trim: &str) -> (String, String) {
    let t = trim.trim();
    if t.is_empty() {
        return (String::new(), String::new());
    }
    let digits = |s: &str| !s.is_empty() && s.bytes().all(|b| b.is_ascii_digit());
    if let Some(rest) = t.strip_prefix("tm") {
        if digits(rest) {
            return (rest.to_string(), String::new());
        }
    }
    if let Some(rest) = t.strip_prefix("bg") {
        if digits(rest) {
            return (String::new(), rest.to_string());
        }
    }
    if digits(t) {
        return (t.to_string(), String::new());
    }
    (String::new(), String::new())
}

/// 飞牛条目 → 播放时间（ms）。实测 play/list 无时间戳字段（全部为 0），保留多键探测以兼容
/// 接口演进；**绝不含 watched_ts/ts**（那是播放进度秒数、不是时间戳 —— 主仓库 lc-1230 已定性）。
pub(super) fn parse_played_at(item: &Value) -> u64 {
    for k in [
        "lastPlayed", "last_played", "lastPlayedAt", "last_played_at", "watchedAt", "watched_at",
        "updateTime", "update_time", "updatedAt", "updated_at",
    ] {
        let Some(v) = item.get(k) else { continue };
        let n = if let Some(n) = v.as_u64() {
            Some(n)
        } else if let Some(n) = v.as_f64() {
            Some(n as u64)
        } else {
            v.as_str().and_then(|s| s.parse::<u64>().ok())
        };
        let Some(n) = n else { continue };
        let ms = if n < 1_000_000_000_000 { n * 1000 } else { n };
        if ms >= MIN_VALID_MS {
            return ms;
        }
    }
    0
}

pub(super) fn str_of(v: &Value, keys: &[&str]) -> String {
    for k in keys {
        if let Some(s) = v.get(*k).and_then(|x| x.as_str()) {
            if !s.trim().is_empty() {
                return s.to_string();
            }
        }
    }
    String::new()
}

pub(super) fn num_of(v: &Value, keys: &[&str]) -> f64 {
    for k in keys {
        if let Some(n) = v.get(*k).and_then(|x| x.as_f64()) {
            return n;
        }
    }
    0.0
}

/// 图片字段归一：字符串直接用；数组取第一个；对象取 file_path/url/path/image/src。
/// 口径对齐主仓库 pickImg —— 只取「相对路径或完整 URL」的原始字符串，不做拼 host（前端 imgUrl 归一）。
pub fn pick_img(v: Option<&Value>) -> String {
    let Some(v) = v else {
        return String::new();
    };
    let extract = |x: &Value| -> String {
        if let Some(s) = x.as_str() {
            return s.to_string();
        }
        for k in ["file_path", "url", "path", "image", "src"] {
            if let Some(s) = x.get(k).and_then(|y| y.as_str()) {
                if !s.is_empty() {
                    return s.to_string();
                }
            }
        }
        String::new()
    };
    if let Some(arr) = v.as_array() {
        return arr.first().map(extract).unwrap_or_default();
    }
    extract(v)
}

/// [lc-1631] 年度报告数据源：本机播放记录（事件级，带真实墙钟时间）+ 日级台账。
/// **不触网**（报告要秒开；飞牛侧的作品级事实由前端复用 `get_watch_history` 的 items）。
/// 前端据 `years` 渲染年份下拉；`events` 算月度节奏/观影时刻/连续天数/TOP；
/// `days` 在记录被裁掉时兜底「活跃天数/月度节奏」。
pub fn report_data(app: &AppHandle) -> Value {
    let recs = load(app);
    let days = load_days(app);
    let mut years: std::collections::BTreeSet<u32> = std::collections::BTreeSet::new();
    // 当前年份（本地）：即便今年还没看过，下拉里也要能选到
    if let Some(y) = today_key().split('-').next().and_then(|s| s.parse::<u32>().ok()) {
        years.insert(y);
    }
    let events: Vec<Value> = recs
        .iter()
        // [lc-1667] 与观影记录同口径：无封面个人视频不计算；[lc-1747] 在线源恢复计入（年度报告同口径）
        .filter(|r| r.played_at >= MIN_VALID_MS && visible_in_history(&r.media_type, &r.poster))
        .map(|r| {
            json!({
                "ts": r.played_at,
                "guid": r.guid,
                "title": r.title,
                "type": r.media_type,
                "source": r.source,
                "ms": r.watched_ms,
                "durationMs": r.duration_ms,
                "progress": r.progress.clamp(0.0, 1.0),
                "finished": r.finished,
            })
        })
        .collect();
    let mut day_list: Vec<Value> = Vec::new();
    for (k, st) in &days {
        let parts: Vec<&str> = k.split('-').collect();
        if parts.len() != 3 {
            continue;
        }
        let (Ok(y), Ok(m0), Ok(d)) = (
            parts[0].parse::<i32>(),
            parts[1].parse::<i32>(),
            parts[2].parse::<i32>(),
        ) else {
            continue;
        };
        if y < 2000 || st.count == 0 {
            continue;
        }
        years.insert(y as u32);
        day_list.push(json!({ "y": y, "m0": m0, "d": d, "count": st.count }));
    }
    json!({
        "years": years.into_iter().collect::<Vec<u32>>(),
        "events": events,
        "days": day_list,
    })
}

