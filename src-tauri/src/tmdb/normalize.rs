//! TMDB 锚点解析、搜索择优匹配以及详情/演职员/剧照/人物/发现页归一化。

use super::client::*;
use serde_json::{json, Value};

/* ══════════ fnOS 条目锚点（trim_id）→ TMDB id ══════════
   飞牛条目上的 `trim_id` 形如 `tm63578`（TMDB id）/ `tt325158`（IMDb id）/ `bg456080`（Bangumi）。
   能精确锚定就直接锚（省一次搜索，也不会像标题搜索那样认错片子），锚不到才回落标题搜索。 */

#[derive(Debug, PartialEq, Eq)]
pub(crate) enum Anchor {
    Tmdb(i64),
    Imdb(String),
    /// Bangumi 源（飞牛对中国动画常用）—— **没有 TMDB id**，只能回落标题搜索
    Bangumi(i64),
    None,
}

/// trim_id 解析（大小写不敏感；也兼容纯数字——老口径把纯数字当 TMDB id）
pub(crate) fn parse_trim_id(raw: &str) -> Anchor {
    let s = raw.trim().to_ascii_lowercase();
    if s.is_empty() {
        return Anchor::None;
    }
    let digits = |d: &str| -> Option<i64> {
        if !d.is_empty() && d.chars().all(|c| c.is_ascii_digit()) && d.len() <= 12 {
            d.parse::<i64>().ok()
        } else {
            None
        }
    };
    if let Some(d) = s.strip_prefix("tm") {
        if let Some(n) = digits(d) {
            return Anchor::Tmdb(n);
        }
    }
    if let Some(d) = s.strip_prefix("bg") {
        if let Some(n) = digits(d) {
            return Anchor::Bangumi(n);
        }
    }
    if let Some(d) = s.strip_prefix("tt") {
        if digits(d).is_some() {
            return Anchor::Imdb(format!("tt{d}"));
        }
    }
    if let Some(n) = digits(&s) {
        return Anchor::Tmdb(n);
    }
    Anchor::None
}

/// 锚点解析结果
pub(super) struct Resolved {
    pub(super) id: i64,
    pub(super) matched_by: String,
}

pub(super) fn year_num(date: &str) -> Option<i32> {
    date.get(0..4).and_then(|y| y.parse::<i32>().ok())
}

/// TMDB 搜索结果选最佳 —— **补上"取第一条、无任何校验"缺的门槛**：
/// 标题相似度（多语言标题取最高）+ 年份加权；标题相似度 < 0.5 直接淘汰（宁可匹配失败，
/// 也不把「某部同名烂片」的演员表贴到用户条目上）。相似度/年份口径与 bgm.rs 共用。
pub(super) fn pick_best_search(items: &[Value], query: &str, want_year: Option<i32>, mt: &str) -> Option<(i64, String)> {
    const MIN_TITLE_SIM: f64 = 0.50;
    const MIN_TOTAL: f64 = 0.50;
    let qn = crate::bgm::norm(query);
    if qn.is_empty() {
        return None;
    }
    let mut best: Option<(f64, i64, String)> = None;
    for it in items {
        let (zh_key, orig_key) = if mt == "movie" {
            ("title", "original_title")
        } else {
            ("name", "original_name")
        };
        let names = [it.get(zh_key), it.get(orig_key)]
            .into_iter()
            .flatten()
            .filter_map(|v| v.as_str())
            .filter(|s| !s.is_empty())
            .collect::<Vec<_>>();
        if names.is_empty() {
            continue;
        }
        let mut sim = 0.0f64;
        let mut which = zh_key;
        for cand in &names {
            let s = crate::bgm::title_sim(&qn, &crate::bgm::norm(cand));
            if s > sim {
                sim = s;
                which = if cand == &names[0] { zh_key } else { orig_key };
            }
        }
        if sim < MIN_TITLE_SIM {
            continue;
        }
        let date = it
            .get(if mt == "movie" { "release_date" } else { "first_air_date" })
            .and_then(|v| v.as_str())
            .unwrap_or("");
        let got_year = year_num(date);
        let ys = crate::bgm::year_score(want_year, got_year);
        let total = if want_year.is_some() {
            0.72 * sim + 0.28 * ys
        } else {
            sim
        };
        if total < MIN_TOTAL {
            continue;
        }
        let Some(id) = it.get("id").and_then(|v| v.as_i64()) else { continue };
        let votes = it.get("vote_count").and_then(|v| v.as_i64()).unwrap_or(0);
        let matched_by = format!(
            "title={sim:.2}({which}) year={}/{} votes={votes} total={total:.2}",
            want_year.map(|y| y.to_string()).unwrap_or_else(|| "—".into()),
            got_year.map(|y| y.to_string()).unwrap_or_else(|| "—".into()),
        );
        // 同分取票数高的（同名条目里"没人看过"的那个大概率不是用户要的）
        let better = match &best {
            None => true,
            Some((b, _, _)) => total > b + 1e-9 || ((total - b).abs() < 1e-9 && votes > 0),
        };
        if better {
            best = Some((total, id, matched_by));
        }
    }
    best.map(|(_, id, mb)| (id, mb))
}

/// 精确锚点 → TMDB id：`arg.tmdbId` > trim_id(tm/纯数字) > trim_id(tt)/`arg.imdbId` 走 find >
/// 标题搜索（带门槛）。**命中方式（matched_by）随返回值一起给前端并写诊断日志**——
/// 用户/排查时能一眼看出这条数据是"精确锚定"还是"猜的"。
pub(super) async fn resolve_tmdb_id(arg: &Value, mt: &str, title: &str, year: &str) -> Result<Resolved, String> {
    // ① 前端显式给的 tmdbId（数字或纯数字串）
    let explicit_tmdb = arg
        .get("tmdbId")
        .map(|v| {
            if let Some(n) = v.as_i64() {
                Some(n)
            } else {
                v.as_str().and_then(|s| s.trim().parse::<i64>().ok())
            }
        })
        .flatten()
        .filter(|n| *n > 0);
    if let Some(id) = explicit_tmdb {
        return Ok(Resolved { id, matched_by: format!("arg.tmdbId={id}") });
    }

    // ② trim_id 精确锚（tm*/纯数字 = TMDB id；tt* = IMDb → find；bg* = Bangumi → 只能搜索）
    let trim_raw = arg
        .get("trimId")
        .or_else(|| arg.get("trim_id"))
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let mut implicit_imdb = String::new();
    match parse_trim_id(&trim_raw) {
        Anchor::Tmdb(id) => {
            return Ok(Resolved {
                id,
                matched_by: format!("trim_id={trim_raw}"),
            });
        }
        Anchor::Imdb(imdb) => implicit_imdb = imdb,
        Anchor::Bangumi(bg) => {
            crate::libmpv::trace(&format!(
                "[tmdb] trim_id={trim_raw} 是 Bangumi 源（#{bg}，无 TMDB id）→ 回落标题搜索"
            ));
        }
        Anchor::None => {}
    }
    // ③ 前端显式给的 imdbId / trim_id 推出的 IMDb id → /3/find
    let imdb = arg
        .get("imdbId")
        .and_then(|v| v.as_str())
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or(implicit_imdb);
    if !imdb.is_empty() {
        let f = get_json(&find_path(&imdb)).await?;
        let bucket = if mt == "movie" { "/movie_results" } else { "/tv_results" };
        if let Some(id) = f
            .pointer(bucket)
            .and_then(|v| v.as_array())
            .and_then(|a| a.first())
            .and_then(|r| r.get("id"))
            .and_then(|v| v.as_i64())
        {
            return Ok(Resolved {
                id,
                matched_by: format!("imdb={imdb}"),
            });
        }
        crate::libmpv::trace(&format!(
            "[tmdb] find {imdb} 无 {mt} 结果 → 回落标题搜索"
        ));
    }

    // ④ 标题搜索（带最低相似度门槛）
    if title.trim().is_empty() {
        return Err("缺少标题且无可用 tmdb/imdb 锚点，无法匹配 TMDB 条目".to_string());
    }
    let want_year = year_num(year);
    let sr = get_json(&search_path(mt, title, year)).await?;
    let empty = Vec::new();
    let items = sr.get("results").and_then(|r| r.as_array()).unwrap_or(&empty);
    if let Some((id, matched_by)) = pick_best_search(items, title, want_year, mt) {
        return Ok(Resolved { id, matched_by });
    }
    // 带年份搜不到就退纯名再搜一次（主仓库 tmdbSearchBest 的"先精确名+年，退纯名"；年份错标很常见）
    if !year.is_empty() {
        crate::libmpv::trace(&format!(
            "[tmdb] 搜索「{title}」({year}) 无达标候选（{} 条）→ 退纯名重搜",
            items.len()
        ));
        let sr2 = get_json(&search_path(mt, title, "")).await?;
        let items2 = sr2.get("results").and_then(|r| r.as_array()).unwrap_or(&empty);
        if let Some((id, matched_by)) = pick_best_search(items2, title, want_year, mt) {
            return Ok(Resolved {
                id,
                matched_by: format!("{matched_by} (no-year-retry)"),
            });
        }
    }
    Err(format!(
        "TMDB 未找到与「{title}」足够相似的条目（相似度门槛 0.50）"
    ))
}

/* ══════════ 详情字段归一化（演员表 / 地区分组 / 预告片） ══════════ */

/// 演员表：剧集用 `aggregate_credits`（跨季聚合，roles[].episode_count 能给出"演了几集"），
/// 电影用 `credits`。返回 (cast, crew)：cast ≤ 24 人、按 order 升序；crew 取导演/编剧/制片 ≤ 16 人。
pub(super) fn normalize_credits(d: &Value) -> (Vec<Value>, Vec<Value>) {
    let cast_src = d
        .pointer("/aggregate_credits/cast")
        .or_else(|| d.pointer("/credits/cast"))
        // [季级演员] /3/tv/{id}/season/{n}/credits 的 cast 在**顶层**，没有 credits 包装
        .or_else(|| d.pointer("/cast"))
        .and_then(|v| v.as_array());
    let mut cast = Vec::new();
    if let Some(arr) = cast_src {
        for c in arr.iter().take(40) {
            let Some(name) = c.get("name").and_then(|v| v.as_str()).filter(|s| !s.is_empty()) else {
                continue;
            };
            let mut roles: Vec<Value> = Vec::new();
            let mut episodes = 0i64;
            if let Some(rs) = c.get("roles").and_then(|v| v.as_array()) {
                let mut sorted: Vec<&Value> = rs.iter().collect();
                sorted.sort_by_key(|r| {
                    -r.get("episode_count").and_then(|v| v.as_i64()).unwrap_or(0)
                });
                for r in sorted.iter().take(3) {
                    let ch = r.get("character").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let ec = r.get("episode_count").and_then(|v| v.as_i64()).unwrap_or(0);
                    roles.push(json!({ "character": ch, "episodes": ec }));
                }
                episodes = rs
                    .iter()
                    .map(|r| r.get("episode_count").and_then(|v| v.as_i64()).unwrap_or(0))
                    .sum();
            }
            let character = c
                .get("character")
                .and_then(|v| v.as_str())
                .filter(|s| !s.is_empty())
                .map(|s| s.to_string())
                .unwrap_or_else(|| {
                    roles
                        .first()
                        .and_then(|r| r.get("character"))
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string()
                });
            if character.is_empty() && roles.is_empty() {
                roles.push(json!({ "character": "", "episodes": 0 }));
            }
            cast.push(json!({
                "id": c.get("id").and_then(|v| v.as_i64()).unwrap_or(0),
                "name": name,
                "character": character,
                "roles": roles,
                "episodes": episodes,
                "profile": c.get("profile_path").and_then(|v| v.as_str()).unwrap_or(""),
                "order": c.get("order").and_then(|v| v.as_i64()).unwrap_or(999),
            }));
        }
    }
    cast.sort_by_key(|c| c.get("order").and_then(|o| o.as_i64()).unwrap_or(999));
    cast.truncate(24);

    let crew_src = d
        .pointer("/aggregate_credits/crew")
        .or_else(|| d.pointer("/credits/crew"))
        .or_else(|| d.pointer("/crew"))
        .and_then(|v| v.as_array());
    let mut crew: Vec<Value> = Vec::new();
    let mut seen = std::collections::HashSet::new();
    if let Some(arr) = crew_src {
        for c in arr.iter() {
            let dept = c.get("department").and_then(|v| v.as_str()).unwrap_or("");
            if !matches!(dept, "Directing" | "Writing" | "Production") {
                continue;
            }
            let Some(name) = c.get("name").and_then(|v| v.as_str()).filter(|s| !s.is_empty()) else {
                continue;
            };
            // 剧集是 jobs[]（多个职务），电影是单个 job
            let mut jobs: Vec<(String, i64)> = Vec::new();
            if let Some(js) = c.get("jobs").and_then(|v| v.as_array()) {
                for j in js {
                    let job = j.get("job").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let ec = j.get("episode_count").and_then(|v| v.as_i64()).unwrap_or(0);
                    if !job.is_empty() {
                        jobs.push((job, ec));
                    }
                }
            } else if let Some(job) = c.get("job").and_then(|v| v.as_str()).filter(|s| !s.is_empty()) {
                jobs.push((job.to_string(), 0));
            }
            for (job, ec) in jobs.into_iter().take(2) {
                if !seen.insert((name.to_string(), job.clone())) {
                    continue;
                }
                crew.push(json!({
                    "id": c.get("id").and_then(|v| v.as_i64()).unwrap_or(0),
                    "name": name,
                    "job": job,
                    "jobLabel": job_label(&job),
                    "department": dept,
                    "episodes": ec,
                    "profile": c.get("profile_path").and_then(|v| v.as_str()).unwrap_or(""),
                }));
                if crew.len() >= 16 {
                    break;
                }
            }
            if crew.len() >= 16 {
                break;
            }
        }
    }
    (cast, crew)
}

/// 职务中文化（认不出就用原文，绝不硬编）
pub(super) fn job_label(job: &str) -> &'static str {
    match job {
        "Director" => "导演",
        "Writer" | "Screenplay" | "Story" => "编剧",
        "Producer" => "制片人",
        "Executive Producer" => "执行制片",
        "Creator" => "创作者",
        "Novel" | "Original Story" => "原作",
        "Director of Photography" => "摄影",
        "Original Music Composer" => "音乐",
        _ => "",
    }
}

/// 在线观看（watch/providers）：**按地区并列**返回，地区名由前端渲染成中文。
/// 地区顺序：常见区优先（PREFERRED_REGIONS 的顺序），其余按字母序兜底；只保留有数据的地区，
/// 最多 8 个。**不对 CN 做任何特判**——CN 没数据就自然不出现（不报错、不渲染空区块）。
pub(super) fn providers_by_region(d: &Value) -> Vec<Value> {
    const PREFERRED_REGIONS: [&str; 16] = [
        "HK", "TW", "JP", "KR", "SG", "MY", "TH", "US", "GB", "CA", "AU", "DE", "FR", "IN", "RU", "BR",
    ];
    let Some(results) = d.pointer("/watch~1providers/results").and_then(|v| v.as_object()) else {
        return vec![];
    };
    let mut regions: Vec<&String> = results.keys().collect();
    let rank = |r: &str| {
        PREFERRED_REGIONS
            .iter()
            .position(|p| *p == r)
            .unwrap_or(PREFERRED_REGIONS.len())
    };
    regions.sort_by_key(|r| (rank(r), (*r).clone()));
    let mut out = Vec::new();
    for region in regions {
        let Some(entry) = results.get(region) else { continue };
        let Some(arr) = entry.get("flatrate").and_then(|v| v.as_array()) else {
            continue; // 该区只有 rent/buy（付费点播）→ 与"在线观看"语义不符，跳过
        };
        let mut items: Vec<Value> = arr
            .iter()
            .filter_map(|p| {
                let name = p.get("provider_name").and_then(|v| v.as_str())?;
                if name.ends_with("with Ads") || name.ends_with(" with Ads") {
                    return None;
                }
                Some(json!({
                    "name": name,
                    "logo": p.get("logo_path").and_then(|v| v.as_str()).unwrap_or(""),
                    "priority": p.get("display_priority").and_then(|v| v.as_i64()).unwrap_or(999),
                }))
            })
            .collect();
        if items.is_empty() {
            continue;
        }
        items.sort_by_key(|i| i.get("priority").and_then(|v| v.as_i64()).unwrap_or(999));
        let mut seen = std::collections::HashSet::new();
        items.retain(|i| seen.insert(i.get("name").and_then(|v| v.as_str()).unwrap_or("").to_string()));
        out.push(json!({ "region": region, "items": items }));
        if out.len() >= 8 {
            break;
        }
    }
    out
}

/// 分级：tv 走 content_ratings（results[].rating），movie 走 release_dates
/// （release_dates[].certification，影院 version 优先）。**按地区并列**，空的地区不出现。
pub(super) fn ratings_by_region(d: &Value, mt: &str) -> Vec<Value> {
    let mut out = Vec::new();
    if mt == "tv" {
        let Some(arr) = d.pointer("/content_ratings/results").and_then(|v| v.as_array()) else {
            return vec![];
        };
        for r in arr {
            let region = r.get("iso_3166_1").and_then(|v| v.as_str()).unwrap_or("");
            let rating = r.get("rating").and_then(|v| v.as_str()).unwrap_or("");
            if region.is_empty() || rating.is_empty() {
                continue;
            }
            out.push(json!({ "region": region, "rating": rating }));
        }
    } else {
        let Some(arr) = d.pointer("/release_dates/results").and_then(|v| v.as_array()) else {
            return vec![];
        };
        for r in arr {
            let region = r.get("iso_3166_1").and_then(|v| v.as_str()).unwrap_or("");
            let Some(dates) = r.get("release_dates").and_then(|v| v.as_array()) else {
                continue;
            };
            // type 3 = 影院上映：优先取它；否则取第一条非空认证
            let mut cert = String::new();
            let mut theatrical = String::new();
            for rd in dates {
                let c = rd.get("certification").and_then(|v| v.as_str()).unwrap_or("");
                if c.is_empty() {
                    continue;
                }
                if cert.is_empty() {
                    cert = c.to_string();
                }
                if rd.get("type").and_then(|v| v.as_i64()) == Some(3) {
                    theatrical = c.to_string();
                    break;
                }
            }
            let rating = if theatrical.is_empty() { cert } else { theatrical };
            if region.is_empty() || rating.is_empty() {
                continue;
            }
            out.push(json!({ "region": region, "rating": rating }));
        }
    }
    // 常见区在前，其余保持上游顺序（上游已按"有数据的国家/地区"给全，这里不做地区特判）
    const PREFERRED: [&str; 16] = [
        "HK", "TW", "JP", "KR", "SG", "MY", "TH", "US", "GB", "CA", "AU", "DE", "FR", "IN", "RU", "BR",
    ];
    let rank = |r: &str| PREFERRED.iter().position(|p| *p == r).unwrap_or(PREFERRED.len());
    out.sort_by_key(|v| {
        let r = v.get("region").and_then(|x| x.as_str()).unwrap_or("");
        rank(r)
    });
    out.truncate(10);
    out
}

/// 预告片：YouTube 的 Trailer/Teaser，最多 4 条（顺序即 TMDB 给的先后）
pub(super) fn videos_of(d: &Value) -> Vec<Value> {
    let Some(arr) = d.pointer("/videos/results").and_then(|v| v.as_array()) else {
        return vec![];
    };
    arr.iter()
        .filter(|v| v.get("site").and_then(|s| s.as_str()) == Some("YouTube"))
        .filter(|v| matches!(v.get("type").and_then(|s| s.as_str()), Some("Trailer") | Some("Teaser")))
        .filter_map(|v| {
            let key = v.get("key").and_then(|s| s.as_str())?;
            if key.is_empty() {
                return None;
            }
            Some(json!({
                "key": key,
                "name": v.get("name").and_then(|s| s.as_str()).unwrap_or(""),
                "type": v.get("type").and_then(|s| s.as_str()).unwrap_or(""),
                "lang": v.get("iso_639_1").and_then(|s| s.as_str()).unwrap_or(""),
            }))
        })
        .take(4)
        .collect()
}

/// [lc-1433] 从 TMDB 详情响应里挑**面积最大**的一张图（横图/竖图通用）。
/// 取值顺序：`images.<list>` 里 w*h 最大 → 主图字段 `images.<list>` 之外的单值字段 → 空串。
/// 从 TMDB 详情中选取默认主图（剧照 / 海报）。
///
/// 规则（默认为 TMDB 首张图片，与官网及 discover/trending 保持完全一致）：
///   1. 优先取顶层主图字段（`backdrop_path` / `poster_path`）—— 这是 TMDB 官方默认首图；
///   2. 顶层主图为空时，按 TMDB 原始排序取 `/images/{list_key}` 的第一张非空 `file_path`；
///   3. 均为空则返回 `""`（前端据此回退飞牛自带图）。
pub(super) fn pick_hero_path(d: &Value, list_key: &str, single_key: &str) -> String {
    let primary = d
        .get(single_key)
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|p| !p.is_empty());
    if let Some(p) = primary {
        return p.to_string();
    }
    d.pointer(&format!("/images/{list_key}"))
        .and_then(|b| b.as_array())
        .and_then(|arr| {
            arr.iter().find_map(|b| {
                b.get("file_path")
                    .and_then(|v| v.as_str())
                    .map(str::trim)
                    .filter(|p| !p.is_empty())
                    .map(str::to_string)
            })
        })
        .unwrap_or_default()
}

/// 构造艺术图候选池（保留 TMDB 原始顺序并确保默认首图位于第 0 位、去重不漏图）。
///
/// 以前 `backdrops` 曾过滤掉 `backdrop_path` 且 `posters` 按面积重排，导致：
///   · 只有 1 张背景图的作品艺术图列表为空；
///   · 默认图与候选池首张对不上。
/// 现在统一把 `primary` 置顶首位，再按 TMDB 原序追加其余有效图片。
pub(super) fn build_image_pool(
    d: &Value,
    list_key: &str,
    primary: &str,
    min_width: Option<i64>,
) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    let mut seen: std::collections::HashSet<String> = std::collections::HashSet::new();
    let p0 = primary.trim();
    if !p0.is_empty() && seen.insert(p0.to_string()) {
        out.push(p0.to_string());
    }
    if let Some(arr) = d.pointer(&format!("/images/{list_key}")).and_then(|v| v.as_array()) {
        for item in arr {
            let Some(p) = item
                .get("file_path")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
            else {
                continue;
            };
            if let Some(mw) = min_width {
                let width_ok = item
                    .get("width")
                    .and_then(|w| w.as_i64())
                    .map(|w| w >= mw)
                    .unwrap_or(true);
                if !width_ok {
                    continue;
                }
            }
            if seen.insert(p.to_string()) {
                out.push(p.to_string());
            }
        }
    }
    out
}

/// [lc-2390] **已播出集数**（整部剧累计）—— 首页 hero 标签「更新至 N 集」用。
///
/// 为什么不直接用 `number_of_episodes`：那是**全剧总集数**（含尚未播出的），
/// 连载中的番拿它显示会把没播的说成已播，正好与「更新至」的语义相反。
/// 为什么不只取 `last_episode_to_air.episode_number`：那是**本季**集号，
/// 多季剧（第 2 季第 3 集）会显示成「更新至 3 集」，比实际少一整季。
///
/// 口径：`last_episode_to_air.season_number` 之前**各正季**（season_number ≥ 1，
/// 特别篇 0 不计）的 `episode_count` 之和 ＋ 最新那集的集号。
/// 拿不到 `last_episode_to_air`（未开播/电影）→ 0，前端此时不显示集数标签。
pub(super) fn aired_episodes(d: &Value) -> i64 {
    let last = match d.get("last_episode_to_air") {
        Some(v) if !v.is_null() => v,
        _ => return 0,
    };
    let last_season = last.get("season_number").and_then(|v| v.as_i64()).unwrap_or(0);
    let last_ep = last.get("episode_number").and_then(|v| v.as_i64()).unwrap_or(0);
    if last_season <= 0 || last_ep <= 0 {
        return 0;
    }
    let before: i64 = d
        .get("seasons")
        .and_then(|s| s.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|s| {
                    let n = s.get("season_number").and_then(|v| v.as_i64()).unwrap_or(0);
                    // 特别篇（0）不计入正片集数；最新季及之后也不计（后者靠 last_ep 表示）
                    if n <= 0 || n >= last_season {
                        return None;
                    }
                    s.get("episode_count").and_then(|v| v.as_i64())
                })
                .sum()
        })
        .unwrap_or(0);
    before + last_ep
}

/// 计算 Logo 的横竖版优先级：
///   2 = 典型横版（aspect_ratio >= 1.35，标准横幅标题 Logo，最优先）；
///   1 = 轻横版（1.0 < aspect_ratio < 1.35）；
///   0 = 竖版 / 正方 / 缺失尺寸信息（无横版时直接回退选用）。
pub(super) fn logo_orientation_rank(l: &Value) -> u8 {
    let w = l.get("width").and_then(|v| v.as_i64()).unwrap_or(0);
    let h = l.get("height").and_then(|v| v.as_i64()).unwrap_or(0);
    let ratio = if w > 0 && h > 0 {
        w as f64 / h as f64
    } else {
        l.get("aspect_ratio").and_then(|v| v.as_f64()).unwrap_or(0.0)
    };
    if ratio >= 1.35 {
        2
    } else if ratio > 1.0 {
        1
    } else {
        0
    }
}

/// [lc-2385] 从 `images.logos` 里挑标题 Logo，返回 `(primary, alt)`。
///
/// 排序口径：
///   **横版优先（无横版直接用竖版）→ 中文优先 → 面积大优先 → vote_average 高优先**。
///   · `primary`：优先横版且同档中文优先、面积最大的那张；所有语种都无横版时直接回退选用竖版；
///   · `alt`：语种与 primary **不同**的一张（同样优先横版），供详情页「中文版是白字、当前浅色主题」兜底。
///
/// 抽成独立函数是为了能**离线单测**：原来内联在 `tmdb_show_details` 的流程里，
/// 没有任何测试覆盖 —— 而「TMDB 有 logo 但前端拿到空」正是用户报过的问题类型。
pub(super) fn pick_title_logos(d: &Value) -> (String, String) {
    let mut ranked: Vec<(u8, bool, i64, f64, String)> = Vec::new();
    if let Some(arr) = d.pointer("/images/logos").and_then(|v| v.as_array()) {
        for l in arr {
            let p = l.get("file_path").and_then(|v| v.as_str()).unwrap_or("");
            if p.is_empty() {
                continue;
            }
            let orient = logo_orientation_rank(l);
            let is_zh = l.get("iso_639_1").and_then(|v| v.as_str()) == Some("zh");
            let w = l.get("width").and_then(|v| v.as_i64()).unwrap_or(0);
            let h = l.get("height").and_then(|v| v.as_i64()).unwrap_or(0);
            let vote = l.get("vote_average").and_then(|v| v.as_f64()).unwrap_or(0.0);
            ranked.push((orient, is_zh, w * h, vote, p.to_string()));
        }
    }
    // 横版优先 → 中文在前 → 面积降序 → 票数降序
    ranked.sort_by(|a, b| {
        b.0.cmp(&a.0)
            .then(b.1.cmp(&a.1))
            .then(b.2.cmp(&a.2))
            .then(b.3.partial_cmp(&a.3).unwrap_or(std::cmp::Ordering::Equal))
    });
    let primary = ranked.first().map(|x| x.4.clone()).unwrap_or_default();
    let primary_is_zh = ranked.first().map(|x| x.1).unwrap_or(false);
    let alt = ranked
        .iter()
        .find(|x| x.1 != primary_is_zh)
        .map(|x| x.4.clone())
        .unwrap_or_default();
    (primary, alt)
}


pub(super) fn pick_search_person_id(d: &Value, name: &str) -> Option<i64> {
    let arr = d.get("results").and_then(|v| v.as_array())?;
    let needle = name.trim().to_lowercase();
    let mut best: Option<(bool, f64, i64)> = None;
    for item in arr {
        let Some(id) = item.get("id").and_then(|v| v.as_i64()).filter(|i| *i > 0) else {
            continue;
        };
        let nm = item.get("name").and_then(|v| v.as_str()).unwrap_or("").trim().to_lowercase();
        let orig = item.get("original_name").and_then(|v| v.as_str()).unwrap_or("").trim().to_lowercase();
        let exact = !needle.is_empty() && (nm == needle || orig == needle);
        let pop = item.get("popularity").and_then(|v| v.as_f64()).unwrap_or(0.0);
        let better = match best {
            None => true,
            Some((b_exact, b_pop, _)) => (exact && !b_exact) || (exact == b_exact && pop > b_pop),
        };
        if better {
            best = Some((exact, pop, id));
        }
    }
    best.map(|(_, _, id)| id)
}


pub(super) fn normalize_season_stills(d: &Value, tmdb_id: i64, season_number: i64) -> Value {
    let mut episodes: Vec<Value> = Vec::new();
    if let Some(arr) = d.get("episodes").and_then(|v| v.as_array()) {
        for e in arr {
            let Some(num) = e.get("episode_number").and_then(|v| v.as_i64()) else {
                continue;
            };
            episodes.push(json!({
                "episodeNumber": num,
                "still": str_of(e, "still_path"),
                "name": str_of(e, "name"),
                "overview": str_of(e, "overview"),
            }));
        }
    }
    episodes.sort_by_key(|e| e.get("episodeNumber").and_then(|v| v.as_i64()).unwrap_or(0));
    json!({
        "tmdbId": tmdb_id,
        "seasonNumber": season_number,
        "episodes": episodes,
    })
}

/// 取字符串字段（缺失/非字符串 → 空串）。
pub(super) fn str_of(v: &Value, k: &str) -> String {
    v.get(k).and_then(|x| x.as_str()).unwrap_or("").to_string()
}

/// combined_credits 的单条 → 归一化作品项。`mt` 只接受 movie/tv。
pub(super) fn person_work_from(e: &Value, mt: &str) -> Value {
    let is_movie = mt == "movie";
    let title = if is_movie { str_of(e, "title") } else { str_of(e, "name") };
    let original = if is_movie {
        str_of(e, "original_title")
    } else {
        str_of(e, "original_name")
    };
    let date = if is_movie {
        str_of(e, "release_date")
    } else {
        str_of(e, "first_air_date")
    };
    json!({
        "tmdbId": e.get("id").and_then(|v| v.as_i64()).unwrap_or(0),
        "mediaType": mt,
        "title": title,
        "originalTitle": original,
        "year": year_of(&date),
        "poster": str_of(e, "poster_path"),
        "backdrop": str_of(e, "backdrop_path"),
        "character": str_of(e, "character"),
        "job": str_of(e, "job"),
        "rating": e.get("vote_average").and_then(|v| v.as_f64()).unwrap_or(0.0),
        "votes": e.get("vote_count").and_then(|v| v.as_i64()).unwrap_or(0),
        "episodeCount": e.get("episode_count").and_then(|v| v.as_i64()).unwrap_or(0),
    })
}

/// 把 src 里「目标为空」的字段补进 dst（不覆盖已有值）；`prefer` 字段（job）由 src 覆盖。
pub(super) fn merge_work(dst: &mut Value, src: &Value, override_fields: &[&str]) {
    let (Some(d), Some(s)) = (dst.as_object_mut(), src.as_object()) else {
        return;
    };
    for (k, v) in s {
        let empty = match d.get(k) {
            None | Some(Value::Null) => true,
            Some(Value::String(x)) => x.is_empty(),
            Some(Value::Array(x)) => x.is_empty(),
            Some(Value::Number(n)) => n.as_f64() == Some(0.0),
            _ => false,
        };
        let force = override_fields.contains(&k.as_str());
        if empty || force {
            if let Some(x) = v.as_str() {
                if force && x.is_empty() {
                    continue;
                }
            }
            d.insert(k.clone(), v.clone());
        }
    }
}

/// 归一化 person 响应（纯函数，可单测）。
pub(super) fn normalize_person(d: &Value, fallback_id: i64) -> Value {
    let mut works: Vec<Value> = Vec::new();
    let mut idx: std::collections::HashMap<(String, i64), usize> =
        std::collections::HashMap::new();

    let key_of = |e: &Value| -> Option<(String, i64)> {
        let mt = e.get("media_type").and_then(|v| v.as_str()).unwrap_or("");
        if mt != "movie" && mt != "tv" {
            return None;
        }
        let id = e.get("id").and_then(|v| v.as_i64())?;
        Some((mt.to_string(), id))
    };

    // cast 优先：先落 character / 主要元数据
    if let Some(arr) = d
        .pointer("/combined_credits/cast")
        .and_then(|v| v.as_array())
    {
        for e in arr {
            let Some((mt, id)) = key_of(e) else { continue };
            let key = (mt.clone(), id);
            if idx.contains_key(&key) {
                continue;
            }
            idx.insert(key, works.len());
            works.push(person_work_from(e, &mt));
        }
    }
    // crew：同一作品只补 job（以及 cast 缺的字段），不覆盖 character
    if let Some(arr) = d
        .pointer("/combined_credits/crew")
        .and_then(|v| v.as_array())
    {
        for e in arr {
            let Some((mt, id)) = key_of(e) else { continue };
            let key = (mt.clone(), id);
            if let Some(&pos) = idx.get(&key) {
                let merged = person_work_from(e, &mt);
                // crew 的 job 一定以 crew 为准（cast 条目通常没有 job）
                merge_work(&mut works[pos], &merged, &["job"]);
            } else {
                idx.insert(key, works.len());
                works.push(person_work_from(e, &mt));
            }
        }
    }

    // 排序：vote_count 降序 → 年份降序
    works.sort_by(|a, b| {
        let va = a.get("votes").and_then(|v| v.as_i64()).unwrap_or(0);
        let vb = b.get("votes").and_then(|v| v.as_i64()).unwrap_or(0);
        vb.cmp(&va).then_with(|| {
            let ya = a
                .get("year")
                .and_then(|v| v.as_str())
                .and_then(|s| s.parse::<i64>().ok())
                .unwrap_or(0);
            let yb = b
                .get("year")
                .and_then(|v| v.as_str())
                .and_then(|s| s.parse::<i64>().ok())
                .unwrap_or(0);
            yb.cmp(&ya)
        })
    });

    let also_known_as: Vec<String> = d
        .get("also_known_as")
        .and_then(|v| v.as_array())
        .map(|arr| {
            let mut seen = std::collections::HashSet::new();
            let mut out = Vec::new();
            for item in arr {
                if let Some(s) = item.as_str().map(|x| x.trim()).filter(|x| !x.is_empty()) {
                    if seen.insert(s.to_string()) {
                        out.push(s.to_string());
                        if out.len() >= 4 {
                            break;
                        }
                    }
                }
            }
            out
        })
        .unwrap_or_default();

    json!({
        "tmdbId": d.get("id").and_then(|v| v.as_i64()).unwrap_or(fallback_id),
        "name": str_of(d, "name"),
        "originalName": str_of(d, "original_name"),
        "profile": str_of(d, "profile_path"),
        "biography": str_of(d, "biography"),
        "birthday": str_of(d, "birthday"),
        "deathday": str_of(d, "deathday"),
        "placeOfBirth": str_of(d, "place_of_birth"),
        "knownFor": str_of(d, "known_for_department"),
        "gender": d.get("gender").and_then(|v| v.as_i64()).unwrap_or(0),
        "alsoKnownAs": also_known_as,
        "works": works,
    })
}

/// discover 原始响应 → 前端 payload（items[] + 窗口/分页元信息）。
/// **纯函数**：同一份原始响应永远得到同一份 payload —— 条件请求的 fetch 闭包与单测都复用这一份。
pub(super) fn discover_payload(
    d: &Value,
    is_movie: bool,
    today: &str,
    mode: &str,
    media_type: &str,
    next: bool,
    gte: &str,
    lte: &str,
    page: i64,
) -> Value {
    let s = |v: &Value, k: &str| v.get(k).and_then(|x| x.as_str()).unwrap_or("").to_string();
    let items: Vec<Value> = d
        .get("results")
        .and_then(|r| r.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|r| {
                    let id = r.get("id").and_then(|v| v.as_i64())?;
                    let title = if is_movie {
                        let t = s(r, "title");
                        if t.is_empty() { s(r, "original_title") } else { t }
                    } else {
                        let t = s(r, "name");
                        if t.is_empty() { s(r, "original_name") } else { t }
                    };
                    let original = if is_movie { s(r, "original_title") } else { s(r, "original_name") };
                    let date = if is_movie { s(r, "release_date") } else { s(r, "first_air_date") };
                    // 状态：discover **不返回 status**（那是详情端点才有）。这里只给一个**可辩护的**二态：
                    // 首播日期还没到 = 未开播；否则 = 已开播。**不编「连载中/已完结」**（discover 无从得知）。
                    let state = if date.is_empty() {
                        "unknown"
                    } else if date.as_str() > today {
                        "upcoming"
                    } else {
                        "airing"
                    };
                    Some(json!({
                        "tmdbId": id,
                        "title": title,
                        "originalTitle": original,
                        "year": year_of(&date),
                        "date": date,
                        "state": state,
                        "rating": r.get("vote_average").and_then(|v| v.as_f64()).unwrap_or(0.0),
                        "votes": r.get("vote_count").and_then(|v| v.as_i64()).unwrap_or(0),
                        "popularity": r.get("popularity").and_then(|v| v.as_f64()).unwrap_or(0.0),
                        "poster": s(r, "poster_path"),
                        // [lc-123-rev3] **横版大图**：TMDB 的标准结果对象本来就带 backdrop_path，
                        // 之前这一格漏映射 ⇒ 前端只能拿 2:3 海报硬裁进 16:9（用户截图里的"主体被切"）。
                        // 实测（带签名直打镜像，2026-10-13）：当季剧集 18/18、当季电影 20/20、
                        // 即将播出 18/20 —— 合计 56/58 = 96.6% 非空；缺失的 2 条连 poster 也没有。
                        "backdropPath": s(r, "backdrop_path"),
                        // [lc-1577] 题材：列表端点只有 genre_ids，用官方表映射成中文名（未知 id 丢弃）
                        "genres": genre_names(r.get("genre_ids")),
                        "overview": s(r, "overview"),
                    }))
                })
                .collect::<Vec<_>>()
        })
        .unwrap_or_default();

    crate::libmpv::trace(&format!(
        "[tmdb] discover mode={mode} media={media_type} season={} {gte}..{lte} page={page} → {} 条",
        if mode == "upcoming" {
            "upcoming"
        } else if mode == "popular" {
            "popular"
        } else if mode == "trending" {
            "trending"
        } else if mode == "anime" {
            // [lc-1604] 纯展示：让 trace/season 如实反映 anime 模式（不影响缓存键/路径）
            "anime"
        } else if next {
            "next"
        } else {
            "current"
        },
        items.len()
    ));

    json!({
        "mode": mode,
        "mediaType": media_type,
        "season": if mode == "upcoming" {
            "upcoming"
        } else if mode == "popular" {
            "popular"
        } else if mode == "trending" {
            "trending"
        } else if mode == "anime" {
            // [lc-1604] 纯展示：与 trace 同口径（anime 不再是 current）
            "anime"
        } else if next {
            "next"
        } else {
            "current"
        },
        "gte": gte,
        "lte": lte,
        "page": page,
        "total": d.get("total_results").and_then(|v| v.as_i64()).unwrap_or(0),
        "totalPages": d.get("total_pages").and_then(|v| v.as_i64()).unwrap_or(0),
        "items": items,
    })
}

/// 供 Trakt 等跨源模块复用的轻量中文元数据（30 天磁盘缓存；优先读缓存，缺失才打 TMDB 镜像）。

/// "YYYY-MM-DD" → (年, 月, 日)。日期算术的输入输出都用字符串（today_ymd 产出的形态），
/// 这里只作为**自测断言**的解析器（生产路径不经过它）。
#[cfg_attr(not(test), allow(dead_code))]
pub(super) fn parse_ymd(s: &str) -> Option<(i64, u32, u32)> {
    let b = s.as_bytes();
    if b.len() < 10 {
        return None;
    }
    let y: i64 = s.get(0..4)?.parse().ok()?;
    let m: u32 = s.get(5..7)?.parse().ok()?;
    let d: u32 = s.get(8..10)?.parse().ok()?;
    if !(1..=12).contains(&m) || !(1..=31).contains(&d) {
        return None;
    }
    Some((y, m, d))
}

