//! 网盘/云端媒体库双源智能匹配引擎（TMDB + Bangumi）。
//!
//! 匹配优先级规则（用户定稿）：
//!   1. **动漫区**（目录路径含动漫/动画/番剧等标识）：
//!      · TMDB 与 Bangumi **同时并发匹配**，并在单边落空时利用另一边的原名/译名交叉补搜提高命中率；
//!      · **BGM 权限最大**：只要 BGM 命中，主标题/封面/评分/简介/标签均以 BGM 为主，同时保留 TMDB
//!        的 `tmdb_id` 与高清横图 `backdrop` 做补充；
//!      · 若 TMDB 落空，完全按 BGM 来（含 BGM 分集名称与简介）；
//!      · 若 BGM 落空而 TMDB 命中，则以 TMDB 兜底。
//!   2. **非动漫区，但命中动漫/动画标签**（TMDB 返回 `genres` 含「动画/动漫/Animation」等）：
//!      · 立即触发 BGM 匹配（带中文名 + TMDB 原名 + 年份），BGM 命中后**升级为 BGM 优先**；
//!      · BGM 未命中则保留 TMDB 结果。
//!   3. **其余普通剧集 / 电影**（非动漫区且无动漫/动画标签）：
//!      · **按 TMDB 的来**（`source = "tmdb"`），不让 BGM 抢权；
//!      · 仅当 TMDB 彻底落空时，用严格相似度门槛尝试 BGM 兜底，避免混放目录里的番剧丢失。

use serde_json::{json, Value};

use crate::cloud_library::{CloudEpisode, CloudMeta, CloudSeason};

/// 动漫区路径关键词（按目录名/路径段匹配，全小写比对）。
const ANIME_PATH_KEYWORDS: &[&str] = &[
    "动漫",
    "动画",
    "番剧",
    "新番",
    "旧番",
    "追番",
    "国漫",
    "日漫",
    "美漫",
    "里番",
    "剧场版动画",
    "二次元",
    "anime",
    "animation",
    "bangumi",
    "donghua",
    "acg",
];

/// 判断路径或父目录名是否属于「动漫区」。
pub fn is_anime_path(folder_path: &str, parent: &str) -> bool {
    for raw in [folder_path, parent] {
        for seg in raw.split(['/', '\\']) {
            let s = seg.trim().to_lowercase();
            if s.is_empty() {
                continue;
            }
            for kw in ANIME_PATH_KEYWORDS {
                if kw.is_ascii() {
                    // ASCII 词按非字母数字分隔的 token 判定，避免把 "animal" 等误判为 anime
                    if s.split(|c: char| !c.is_ascii_alphanumeric()).any(|tok| tok == *kw) {
                        return true;
                    }
                } else if s.contains(kw) {
                    return true;
                }
            }
        }
    }
    false
}

/// 判断题材/标签列表是否命中「动漫 / 动画」标签。
pub fn has_anime_tag(genres: &[String]) -> bool {
    genres.iter().any(|g| {
        let s = g.trim().to_lowercase();
        s.contains("动画")
            || s.contains("动漫")
            || s.contains("番剧")
            || s == "animation"
            || s == "anime"
    })
}

/// 归一化标题（去空白与标点、转小写），供 TMDB 候选择优使用。
fn norm_cmp(s: &str) -> String {
    s.chars()
        .filter(|c| c.is_alphanumeric())
        .flat_map(|c| c.to_lowercase())
        .collect()
}

/// 二元组 Dice 相似度（0.0..=1.0），用于 TMDB 多候选标题打分。
fn title_similarity(a: &str, b: &str) -> f64 {
    let na = norm_cmp(a);
    let nb = norm_cmp(b);
    if na.is_empty() || nb.is_empty() {
        return 0.0;
    }
    if na == nb {
        return 1.0;
    }
    let ca: Vec<char> = na.chars().collect();
    let cb: Vec<char> = nb.chars().collect();
    let min_len = ca.len().min(cb.len());
    let max_len = ca.len().max(cb.len());
    if min_len >= 2 && (na.contains(&nb) || nb.contains(&na)) {
        return (0.72 + 0.25 * (min_len as f64 / max_len as f64)).min(0.97);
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
        if let Some(cnt) = bag.get_mut(&(w[0], w[1])) {
            if *cnt > 0 {
                overlap += 1;
                *cnt -= 1;
            }
        }
    }
    (2.0 * overlap as f64) / ((ca.len() - 1 + cb.len() - 1) as f64)
}

/// TMDB 归一化命中结构（纯数据，便于独立测试融合规则）。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct TmdbHit {
    pub tmdb_id: i64,
    pub media_type: String,
    pub title: String,
    pub original_title: String,
    pub poster: String,
    pub backdrop: String,
    pub year: u32,
    pub overview: String,
    pub rating: f64,
    pub genres: Vec<String>,
}

/// Bangumi 归一化命中结构（纯数据）。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct BgmHit {
    pub bgm_id: i64,
    pub title: String,
    pub original_title: String,
    pub poster: String,
    pub year: u32,
    pub overview: String,
    pub rating: f64,
    pub genres: Vec<String>,
}

/// 解析 TMDB 搜索单条结果（同时兼容 `backdropPath` 与 `backdrop`，以及 `year` 字符串/数字）。
pub fn parse_tmdb_item(v: &Value, media_type: &str) -> Option<TmdbHit> {
    let tmdb_id = v.get("tmdbId").and_then(|x| x.as_i64()).unwrap_or(0);
    if tmdb_id <= 0 {
        return None;
    }
    let title = v
        .get("title")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let original_title = v
        .get("originalTitle")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let poster = v
        .get("poster")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let backdrop = v
        .get("backdropPath")
        .or_else(|| v.get("backdrop"))
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let year = v
        .get("year")
        .and_then(|x| {
            x.as_u64()
                .map(|n| n as u32)
                .or_else(|| x.as_str().and_then(|s| s.get(..4)).and_then(|s| s.parse().ok()))
        })
        .or_else(|| {
            v.get("date")
                .and_then(|x| x.as_str())
                .and_then(|s| s.get(..4))
                .and_then(|s| s.parse().ok())
        })
        .unwrap_or(0);
    let overview = v
        .get("overview")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let rating = v.get("rating").and_then(|x| x.as_f64()).unwrap_or(0.0);
    let genres: Vec<String> = v
        .get("genres")
        .and_then(|x| x.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|g| g.as_str().map(|s| s.trim().to_string()))
                .filter(|s| !s.is_empty())
                .collect()
        })
        .unwrap_or_default();

    Some(TmdbHit {
        tmdb_id,
        media_type: media_type.to_string(),
        title,
        original_title,
        poster,
        backdrop,
        year,
        overview,
        rating,
        genres,
    })
}

/// 从 TMDB 搜索结果列表中挑出最佳命中（替代盲取 `items.first()`）：
/// - 标题相似度打底（最低 0.42，过滤完全无关噪点）；
/// - 年份一致加分、跨度过大扣分；
/// - `prefer_anime == true`（动漫区）时，命中「动画」标签的条目显著加分，避免被同名真人剧抢占。
pub fn pick_best_tmdb_item(
    items: &[Value],
    queries: &[String],
    want_year: u32,
    media_type: &str,
    prefer_anime: bool,
) -> Option<TmdbHit> {
    let mut best: Option<(f64, TmdbHit)> = None;
    for (idx, raw) in items.iter().enumerate() {
        let Some(hit) = parse_tmdb_item(raw, media_type) else {
            continue;
        };
        let mut sim = 0.0f64;
        for q in queries {
            if q.trim().is_empty() {
                continue;
            }
            sim = sim.max(title_similarity(q, &hit.title));
            if !hit.original_title.is_empty() {
                sim = sim.max(title_similarity(q, &hit.original_title));
            }
        }
        if sim < 0.42 {
            continue;
        }
        let mut score = sim;
        if want_year >= 1900 && hit.year >= 1900 {
            let diff = want_year.abs_diff(hit.year);
            if diff == 0 {
                score += 0.20;
            } else if diff == 1 {
                score += 0.08;
            } else if diff >= 3 && sim < 0.92 {
                score -= 0.18;
            }
        }
        if prefer_anime && has_anime_tag(&hit.genres) {
            score += 0.18;
        }
        if !hit.poster.is_empty() {
            score += 0.03;
        }
        // 轻微偏爱 TMDB 原始排序靠前的条目（同分打破平局）
        score -= (idx as f64) * 0.004;

        if score < 0.45 {
            continue;
        }
        if best.as_ref().map(|(s, _)| score > *s).unwrap_or(true) {
            best = Some((score, hit));
        }
    }
    best.map(|(_, h)| h)
}

/// 合并标签（保序去重，上限 8 个）。
fn merge_genres(primary: &[String], secondary: &[String], ensure_anime: bool) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    let push_uniq = |out: &mut Vec<String>, s: &str| {
        let t = s.trim();
        if t.is_empty() || out.len() >= 8 {
            return;
        }
        if !out.iter().any(|x| x.eq_ignore_ascii_case(t)) {
            out.push(t.to_string());
        }
    };
    if ensure_anime && !has_anime_tag(primary) && !has_anime_tag(secondary) {
        push_uniq(&mut out, "动画");
    }
    for g in primary {
        push_uniq(&mut out, g);
    }
    for g in secondary {
        push_uniq(&mut out, g);
    }
    out
}

/// 核心双源融合裁决（纯函数，全规则可离线单测）：
/// - `anime_priority` = 路径属于动漫区 || TMDB 结果命中动漫/动画标签；
/// - 只要 `anime_priority` 为真且 BGM 命中 → **BGM 权限最大**（标题/封面/评分/年份/简介/标签按 BGM，
///   保留 TMDB 的 `tmdb_id` 与高清横图 `backdrop` 作补充）；
/// - TMDB 落空但 BGM 命中 → 完全按 BGM 来；
/// - 非动漫区且无动漫/动画标签 → **按 TMDB 的来**（即使外部误传 BGM 也不覆盖）。
pub fn merge_dual_hit(
    tmdb: Option<TmdbHit>,
    bgm: Option<BgmHit>,
    media_type: &str,
    anime_path: bool,
) -> Option<CloudMeta> {
    let tmdb_is_anime = tmdb.as_ref().map(|t| has_anime_tag(&t.genres)).unwrap_or(false);
    let anime_priority = anime_path || tmdb_is_anime;

    match (tmdb, bgm) {
        // 两者同时命中
        (Some(t), Some(b)) => {
            if anime_priority {
                // 动漫区 / 命中动漫或动画标签：BGM 权限最大，保留 TMDB id 与横图补充
                let genres = merge_genres(&b.genres, &t.genres, true);
                Some(CloudMeta {
                    tmdb_id: t.tmdb_id,
                    bgm_id: b.bgm_id,
                    source: "bgm".to_string(),
                    media_type: media_type.to_string(),
                    title: if !b.title.is_empty() { b.title } else { t.title },
                    original_title: if !b.original_title.is_empty() {
                        b.original_title
                    } else {
                        t.original_title
                    },
                    poster: if !b.poster.is_empty() { b.poster } else { t.poster },
                    year: if b.year > 0 { b.year } else { t.year },
                    backdrop: t.backdrop,
                    overview: if !b.overview.is_empty() { b.overview } else { t.overview },
                    rating: if b.rating > 0.0 { b.rating } else { t.rating },
                    genres,
                    ..Default::default()
                })
            } else {
                // 其余剧集/电影：按 TMDB 的来
                Some(CloudMeta {
                    tmdb_id: t.tmdb_id,
                    bgm_id: 0,
                    source: "tmdb".to_string(),
                    media_type: media_type.to_string(),
                    title: t.title,
                    original_title: t.original_title,
                    poster: t.poster,
                    year: t.year,
                    backdrop: t.backdrop,
                    overview: t.overview,
                    rating: t.rating,
                    genres: t.genres,
                    ..Default::default()
                })
            }
        }
        // TMDB 落空、BGM 命中 → 按 BGM 的来
        (None, Some(b)) => {
            let genres = merge_genres(&b.genres, &[], true);
            Some(CloudMeta {
                tmdb_id: 0,
                bgm_id: b.bgm_id,
                source: "bgm".to_string(),
                media_type: media_type.to_string(),
                title: b.title,
                original_title: b.original_title,
                poster: b.poster,
                year: b.year,
                backdrop: String::new(),
                overview: b.overview,
                rating: b.rating,
                genres,
                ..Default::default()
            })
        }
        // BGM 落空、TMDB 命中 → 用 TMDB
        (Some(t), None) => {
            let genres = if anime_priority {
                merge_genres(&t.genres, &[], true)
            } else {
                t.genres
            };
            Some(CloudMeta {
                tmdb_id: t.tmdb_id,
                bgm_id: 0,
                source: "tmdb".to_string(),
                media_type: media_type.to_string(),
                title: t.title,
                original_title: t.original_title,
                poster: t.poster,
                year: t.year,
                backdrop: t.backdrop,
                overview: t.overview,
                rating: t.rating,
                genres,
                ..Default::default()
            })
        }
        (None, None) => None,
    }
}

/// 把 `bgm_match` / `bgm_subject` 返回的 JSON 归一成 `BgmHit`。
fn parse_bgm_value(v: &Value) -> Option<BgmHit> {
    let bgm_id = v
        .get("subject_id")
        .or_else(|| v.get("id"))
        .and_then(|x| x.as_i64())
        .unwrap_or(0);
    if bgm_id <= 0 {
        return None;
    }
    let name = v
        .get("name")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let name_cn = v
        .get("name_cn")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let title = if !name_cn.is_empty() { name_cn } else { name.clone() };
    let poster = v
        .get("images")
        .and_then(|im| {
            im.get("large")
                .or_else(|| im.get("common"))
                .or_else(|| im.get("medium"))
                .or_else(|| im.get("grid"))
        })
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let date = v.get("date").and_then(|x| x.as_str()).unwrap_or("");
    let year = date.get(..4).and_then(|s| s.parse::<u32>().ok()).unwrap_or(0);
    let overview = v
        .get("summary")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let rating = v
        .get("score")
        .and_then(|x| x.as_f64())
        .or_else(|| v.pointer("/rating/score").and_then(|x| x.as_f64()))
        .unwrap_or(0.0);
    let mut genres: Vec<String> = Vec::new();
    if let Some(arr) = v.get("tags").and_then(|x| x.as_array()) {
        for tag in arr.iter().take(6) {
            if let Some(nm) = tag.get("name").and_then(|x| x.as_str()).map(str::trim) {
                if !nm.is_empty() && !genres.iter().any(|x| x == nm) {
                    genres.push(nm.to_string());
                }
            }
        }
    }
    Some(BgmHit {
        bgm_id,
        title,
        original_title: name,
        poster,
        year,
        overview,
        rating,
        genres,
    })
}

/// 逐候选标题搜索 TMDB（先带年、无果退无年），选最佳匹配。
async fn search_tmdb_candidates(
    candidates: &[String],
    year: u32,
    media_type: &str,
    prefer_anime: bool,
) -> Option<TmdbHit> {
    for cand in candidates {
        let q = cand.trim();
        if q.is_empty() {
            continue;
        }
        for with_year in [true, false] {
            if with_year && year == 0 {
                continue;
            }
            let mut arg = json!({ "query": q, "mediaType": media_type });
            if with_year {
                arg["year"] = json!(year);
            }
            let Ok(res) = crate::tmdb::tmdb_search(arg).await else {
                continue;
            };
            let Some(items) = res.get("items").and_then(|x| x.as_array()) else {
                continue;
            };
            if let Some(hit) = pick_best_tmdb_item(items, candidates, year, media_type, prefer_anime) {
                return Some(hit);
            }
        }
    }
    None
}

/// 逐候选标题匹配 Bangumi，命中后补全 `bgm_subject` 简介与标签。
async fn search_bgm_candidates(
    candidates: &[String],
    original_title: Option<&str>,
    year: u32,
    media_type: &str,
    episode_count: Option<i64>,
    is_anime: Option<bool>,
) -> Option<BgmHit> {
    let year_str = if year >= 1900 { Some(year.to_string()) } else { None };
    let mt = Some(if media_type == "movie" { "Movie" } else { "TV" }.to_string());

    for cand in candidates {
        let q = cand.trim();
        if q.is_empty() {
            continue;
        }
        let res = crate::bgm::bgm_match(
            q.to_string(),
            year_str.clone(),
            mt.clone(),
            None,
            original_title.map(str::to_string),
            episode_count,
            is_anime,
            None,
        )
        .await;
        let Ok(v) = res else { continue };
        let Some(mut hit) = parse_bgm_value(&v) else { continue };

        // 补全 summary 与 tags（走 bgm_subject 6h 磁盘缓存）
        if hit.overview.is_empty() || hit.genres.is_empty() {
            if let Ok(full) = crate::bgm::bgm_subject(hit.bgm_id).await {
                if let Some(fh) = parse_bgm_value(&full) {
                    if hit.title.is_empty() {
                        hit.title = fh.title;
                    }
                    if hit.original_title.is_empty() {
                        hit.original_title = fh.original_title;
                    }
                    if hit.poster.is_empty() {
                        hit.poster = fh.poster;
                    }
                    if hit.year == 0 {
                        hit.year = fh.year;
                    }
                    if hit.overview.is_empty() {
                        hit.overview = fh.overview;
                    }
                    if hit.rating == 0.0 {
                        hit.rating = fh.rating;
                    }
                    if hit.genres.is_empty() {
                        hit.genres = fh.genres;
                    }
                }
            }
        }
        return Some(hit);
    }
    None
}

/// 单个网盘作品组的完整双源刮削入口。
pub async fn scrape_group_dual(
    candidates: &[String],
    year: u32,
    media_type: &str,
    episode_count: Option<i64>,
    anime_path: bool,
) -> Option<CloudMeta> {
    if candidates.is_empty() {
        return None;
    }

    if anime_path {
        // ① 动漫区：TMDB 与 BGM 两者同时并发匹配提高命中率
        let (mut tmdb_hit, mut bgm_hit) = tokio::join!(
            search_tmdb_candidates(candidates, year, media_type, true),
            search_bgm_candidates(candidates, None, year, media_type, episode_count, Some(true))
        );

        // ② 双向交叉补搜：一边命中一边落空时，用命中方的原名/中文名补搜另一边
        if bgm_hit.is_none() {
            if let Some(ref th) = tmdb_hit {
                let extra = [th.original_title.clone(), th.title.clone()]
                    .into_iter()
                    .filter(|s| !s.is_empty())
                    .collect::<Vec<_>>();
                if !extra.is_empty() {
                    let orig = if !th.original_title.is_empty() {
                        Some(th.original_title.as_str())
                    } else {
                        None
                    };
                    bgm_hit = search_bgm_candidates(
                        &extra,
                        orig,
                        if th.year > 0 { th.year } else { year },
                        media_type,
                        episode_count,
                        Some(true),
                    )
                    .await;
                }
            }
        }
        if tmdb_hit.is_none() {
            if let Some(ref bh) = bgm_hit {
                let mut alt: Vec<String> = Vec::new();
                if !bh.original_title.is_empty() {
                    alt.push(bh.original_title.clone());
                }
                if !bh.title.is_empty() && !alt.contains(&bh.title) {
                    alt.push(bh.title.clone());
                }
                if !alt.is_empty() {
                    // 不强限年份防错标，提升 TMDB 补齐横图与 tmdb_id 的概率
                    tmdb_hit = search_tmdb_candidates(&alt, 0, media_type, true).await;
                }
            }
        }

        return merge_dual_hit(tmdb_hit, bgm_hit, media_type, true);
    }

    // 非动漫区：先走 TMDB
    let tmdb_hit = search_tmdb_candidates(candidates, year, media_type, false).await;

    if let Some(ref th) = tmdb_hit {
        if has_anime_tag(&th.genres) {
            // 只要命中动漫/动画标签 → 立即补搜 BGM 并按 BGM 优先
            let mut bgm_cands: Vec<String> = Vec::new();
            if !th.title.is_empty() {
                bgm_cands.push(th.title.clone());
            }
            for c in candidates {
                if !bgm_cands.contains(c) {
                    bgm_cands.push(c.clone());
                }
            }
            let orig = if !th.original_title.is_empty() {
                Some(th.original_title.as_str())
            } else {
                None
            };
            let bgm_hit = search_bgm_candidates(
                &bgm_cands,
                orig,
                if th.year > 0 { th.year } else { year },
                media_type,
                episode_count,
                Some(true),
            )
            .await;
            return merge_dual_hit(tmdb_hit, bgm_hit, media_type, false);
        }
        // 其余剧集/电影：完全按 TMDB 来
        return merge_dual_hit(tmdb_hit, None, media_type, false);
    }

    // TMDB 落空：用严格门槛尝试 BGM 兜底（防止混放目录里的冷门番剧漏刮）
    let bgm_hit = search_bgm_candidates(
        candidates,
        None,
        year,
        media_type,
        episode_count,
        Some(false),
    )
    .await;
    merge_dual_hit(None, bgm_hit, media_type, false)
}

/// 将 `bgm_episodes` 返回的本篇分集转为 `CloudEpisode` 列表（纯函数，便于单测）。
pub fn parse_bgm_episodes(resp: &Value) -> Vec<CloudEpisode> {
    let mut eps: Vec<CloudEpisode> = Vec::new();
    let Some(arr) = resp.get("data").and_then(|x| x.as_array()) else {
        return eps;
    };
    for e in arr {
        // type == 0 为本篇剧集；跳过 SP/OP/ED/PV（1..）
        let ep_type = e.get("type").and_then(|x| x.as_i64()).unwrap_or(0);
        if ep_type != 0 {
            continue;
        }
        let num = e
            .get("ep")
            .and_then(|x| x.as_u64())
            .filter(|&n| n > 0)
            .or_else(|| e.get("sort").and_then(|x| x.as_u64()))
            .unwrap_or(0) as u32;
        if num == 0 {
            continue;
        }
        let name_cn = e.get("name_cn").and_then(|x| x.as_str()).unwrap_or("").trim();
        let name = e.get("name").and_then(|x| x.as_str()).unwrap_or("").trim();
        let title = if !name_cn.is_empty() { name_cn } else { name };
        let desc = e.get("desc").and_then(|x| x.as_str()).unwrap_or("").trim();
        let air_date = e.get("airdate").and_then(|x| x.as_str()).unwrap_or("").trim();
        eps.push(CloudEpisode {
            episode_number: num,
            name: title.to_string(),
            overview: desc.to_string(),
            still: String::new(),
            air_date: air_date.to_string(),
            runtime: 0,
        });
    }
    eps.sort_by_key(|x| x.episode_number);
    eps.dedup_by_key(|x| x.episode_number);
    eps
}

/// 将 BGM 分集数据合并到已有季集（若尚无季集则新建第 1 季；已有 TMDB 季集则保留 TMDB 剧照并优先补全 BGM 中文集名/简介）。
pub fn apply_bgm_episodes_to_seasons(
    seasons: &mut Vec<CloudSeason>,
    bgm_eps: Vec<CloudEpisode>,
    target_season: u32,
) {
    if bgm_eps.is_empty() {
        return;
    }
    let sn = target_season.max(1);
    if let Some(existing) = seasons.iter_mut().find(|s| s.season_number == sn) {
        for be in bgm_eps {
            if let Some(te) = existing
                .episodes
                .iter_mut()
                .find(|x| x.episode_number == be.episode_number)
            {
                if !be.name.is_empty() {
                    te.name = be.name;
                }
                if !be.overview.is_empty() {
                    te.overview = be.overview;
                }
                if te.air_date.is_empty() && !be.air_date.is_empty() {
                    te.air_date = be.air_date;
                }
            } else {
                existing.episodes.push(be);
            }
        }
        existing.episodes.sort_by_key(|x| x.episode_number);
    } else {
        seasons.push(CloudSeason {
            season_number: sn,
            name: format!("第 {sn} 季"),
            poster: String::new(),
            overview: String::new(),
            episodes: bgm_eps,
        });
        seasons.sort_by_key(|s| s.season_number);
    }
}

/// 为命中 BGM 的 `CloudMeta` 拉取 BGM 单集信息并合并入 `seasons`。
pub async fn fetch_bgm_episodes_for_meta(meta: &mut CloudMeta, target_season: u32) {
    if meta.media_type != "tv" || meta.bgm_id <= 0 {
        return;
    }
    let Ok(resp) = crate::bgm::bgm_episodes(meta.bgm_id, Some(200)).await else {
        return;
    };
    let eps = parse_bgm_episodes(&resp);
    apply_bgm_episodes_to_seasons(&mut meta.seasons, eps, target_season);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn anime_path_detection_handles_cn_and_en_segments() {
        assert!(is_anime_path("动漫/葬送的芙莉莲/Season 1", "Season 1"));
        assert!(is_anime_path("新番/2026/某番", "某番"));
        assert!(is_anime_path("Media/Anime/Frieren", "Frieren"));
        assert!(is_anime_path("追番收藏/迷宫饭", "迷宫饭"));
        assert!(!is_anime_path("电视剧/狂飙", "狂飙"));
        assert!(!is_anime_path("纪录片/Animal Planet", "Animal Planet"));
    }

    #[test]
    fn anime_tag_detection_matches_tmdb_and_bgm_labels() {
        assert!(has_anime_tag(&["动画".into(), "奇幻".into()]));
        assert!(has_anime_tag(&["Animation".into(), "Drama".into()]));
        assert!(has_anime_tag(&["国漫".into(), "动漫".into()]));
        assert!(!has_anime_tag(&["剧情".into(), "悬疑".into(), "犯罪".into()]));
    }

    #[test]
    fn anime_zone_prefers_bgm_when_both_hit_and_keeps_tmdb_backdrop() {
        let t = TmdbHit {
            tmdb_id: 209867,
            media_type: "tv".into(),
            title: "葬送的芙莉莲 (TMDB)".into(),
            original_title: "葬送のフリーレン".into(),
            poster: "/tmdb_poster.jpg".into(),
            backdrop: "/tmdb_bg.jpg".into(),
            year: 2023,
            overview: "TMDB 简介".into(),
            rating: 8.8,
            genres: vec!["动画".into(), "剧情".into()],
        };
        let b = BgmHit {
            bgm_id: 400602,
            title: "葬送的芙莉莲".into(),
            original_title: "葬送のフリーレン".into(),
            poster: "https://lain.bgm.tv/pic/cover/l/13/c5/400602.jpg".into(),
            year: 2023,
            overview: "BGM 简介".into(),
            rating: 8.6,
            genres: vec!["奇幻".into(), "冒险".into()],
        };
        let m = merge_dual_hit(Some(t), Some(b), "tv", true).expect("应产出融合结果");
        assert_eq!(m.source, "bgm", "动漫区 BGM 权限最大");
        assert_eq!(m.bgm_id, 400602);
        assert_eq!(m.tmdb_id, 209867, "应保留 TMDB id 便于剧照与讨论区关联");
        assert_eq!(m.title, "葬送的芙莉莲");
        assert_eq!(m.poster, "https://lain.bgm.tv/pic/cover/l/13/c5/400602.jpg");
        assert_eq!(m.overview, "BGM 简介");
        assert_eq!(m.backdrop, "/tmdb_bg.jpg", "应保留 TMDB 高清横图");
        assert!(has_anime_tag(&m.genres), "应保留动画标签");
    }

    #[test]
    fn anime_zone_falls_back_to_bgm_when_tmdb_misses() {
        let b = BgmHit {
            bgm_id: 512345,
            title: "冷门新番".into(),
            original_title: "マイナーアニメ".into(),
            poster: "https://lain.bgm.tv/pic/cover/l/aa/bb/512345.jpg".into(),
            year: 2026,
            overview: "BGM 独有简介".into(),
            rating: 7.9,
            genres: vec!["日常".into()],
        };
        let m = merge_dual_hit(None, Some(b), "tv", true).expect("TMDB 落空必须按 BGM 来");
        assert_eq!(m.source, "bgm");
        assert_eq!(m.tmdb_id, 0);
        assert_eq!(m.bgm_id, 512345);
        assert_eq!(m.title, "冷门新番");
        assert!(has_anime_tag(&m.genres), "纯 BGM 命中也应携带动画标签");
    }

    #[test]
    fn non_anime_folder_with_animation_tag_switches_to_bgm_priority() {
        let t = TmdbHit {
            tmdb_id: 95479,
            media_type: "tv".into(),
            title: "咒术回战".into(),
            original_title: "呪術廻戦".into(),
            poster: "/t.jpg".into(),
            backdrop: "/b.jpg".into(),
            year: 2020,
            overview: "TMDB".into(),
            rating: 8.5,
            genres: vec!["动画".into(), "动作".into()],
        };
        let b = BgmHit {
            bgm_id: 294993,
            title: "咒术回战".into(),
            original_title: "呪術廻戦".into(),
            poster: "https://lain.bgm.tv/pic/cover/l/294993.jpg".into(),
            year: 2020,
            overview: "BGM".into(),
            rating: 7.7,
            genres: vec!["热血".into()],
        };
        let m = merge_dual_hit(Some(t), Some(b), "tv", false).expect("命中动画标签应优先按 BGM 来");
        assert_eq!(m.source, "bgm");
        assert_eq!(m.bgm_id, 294993);
        assert_eq!(m.overview, "BGM");
    }

    #[test]
    fn non_anime_drama_stays_strictly_tmdb() {
        let t = TmdbHit {
            tmdb_id: 300126,
            media_type: "tv".into(),
            title: "欺诈游戏".into(),
            original_title: "LIAR GAME".into(),
            poster: "/liar.jpg".into(),
            backdrop: "/liar_bg.jpg".into(),
            year: 2007,
            overview: "真人日剧".into(),
            rating: 8.1,
            genres: vec!["剧情".into(), "悬疑".into()],
        };
        let bogus_bgm = BgmHit {
            bgm_id: 999,
            title: "误配动画".into(),
            overview: "错误简介".into(),
            ..Default::default()
        };
        let m = merge_dual_hit(Some(t), Some(bogus_bgm), "tv", false).expect("应保留 TMDB");
        assert_eq!(m.source, "tmdb", "非动漫剧集必须按 TMDB 来");
        assert_eq!(m.bgm_id, 0);
        assert_eq!(m.title, "欺诈游戏");
        assert_eq!(m.overview, "真人日剧");
    }

    #[test]
    fn pick_best_tmdb_prefers_animation_in_anime_zone_and_reads_backdrop_path() {
        let items = vec![
            json!({
                "tmdbId": 1001,
                "title": "进击的巨人",
                "originalTitle": "Attack on Titan Live",
                "year": "2015",
                "poster": "/live.jpg",
                "backdropPath": "/live_bg.jpg",
                "genres": ["剧情", "动作"]
            }),
            json!({
                "tmdbId": 1429,
                "title": "进击的巨人",
                "originalTitle": "進撃の巨人",
                "year": "2013",
                "poster": "/anime.jpg",
                "backdropPath": "/anime_bg.jpg",
                "genres": ["动画", "动作"]
            }),
        ];
        let picked = pick_best_tmdb_item(&items, &["进击的巨人".into()], 0, "tv", true)
            .expect("应选中动画版本");
        assert_eq!(picked.tmdb_id, 1429);
        assert_eq!(picked.backdrop, "/anime_bg.jpg", "应正确读取 backdropPath 字段");
    }

    #[test]
    fn bgm_episodes_merge_preserves_tmdb_stills() {
        let mut seasons = vec![CloudSeason {
            season_number: 1,
            name: "第 1 季".into(),
            poster: String::new(),
            overview: String::new(),
            episodes: vec![CloudEpisode {
                episode_number: 1,
                name: "Episode 1".into(),
                overview: String::new(),
                still: "/ep1_still.jpg".into(),
                air_date: String::new(),
                runtime: 24,
            }],
        }];
        let resp = json!({
            "data": [
                { "type": 0, "ep": 1, "sort": 1, "name": "冒険の終わり", "name_cn": "冒险的终点", "desc": "第一话简介", "airdate": "2023-09-29" },
                { "type": 1, "ep": 1, "sort": 1, "name": "SP", "name_cn": "特别篇", "desc": "", "airdate": "" }
            ]
        });
        let bgm_eps = parse_bgm_episodes(&resp);
        assert_eq!(bgm_eps.len(), 1, "应跳过非本篇 SP");
        apply_bgm_episodes_to_seasons(&mut seasons, bgm_eps, 1);
        assert_eq!(seasons[0].episodes[0].name, "冒险的终点");
        assert_eq!(seasons[0].episodes[0].overview, "第一话简介");
        assert_eq!(seasons[0].episodes[0].still, "/ep1_still.jpg", "应保留 TMDB 剧照");
    }
}
