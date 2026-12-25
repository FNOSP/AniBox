//! Bangumi 标题归一化、Dice 相似度、年份/类型/集数/热度打分与多标题联合搜索。

use serde_json::{json, Value};
use std::collections::HashMap;
use super::client::*;

// ───────────────────────── 匹配打分（标题相似度 + 年份 + 类型） ─────────────────────────

/// 归一化：全角→半角、转小写、去空白与中英标点（相似度比较只在归一化后做）。
/// `pub(crate)`：tmdb.rs 的标题匹配门槛**复用同一套**归一化（不在两个文件里各写一份、也不会漂移）。
pub(crate) fn norm(s: &str) -> String {
    s.chars()
        .filter_map(|c| {
            if ('\u{FF01}'..='\u{FF5E}').contains(&c) {
                // 全角 ASCII（！..～）→ 半角
                return char::from_u32(c as u32 - 0xFEE0).map(|x| x.to_ascii_lowercase());
            }
            if c.is_whitespace() || c.is_ascii_punctuation() {
                return None;
            }
            if matches!(
                c,
                '，' | '。'
                    | '、'
                    | '；'
                    | '：'
                    | '！'
                    | '？'
                    | '～'
                    | '·'
                    | '“'
                    | '”'
                    | '‘'
                    | '’'
                    | '（'
                    | '）'
                    | '【'
                    | '】'
                    | '《'
                    | '》'
                    | '〈'
                    | '〉'
                    | '「'
                    | '」'
                    | '─'
                    | '—'
                    | '−'
                    | '－'
                    | '｀'
                    | '\u{3000}'
            ) {
                return None;
            }
            Some(c.to_lowercase().next().unwrap_or(c))
        })
        .collect()
}

pub(super) fn char_count(s: &str) -> usize {
    s.chars().count()
}

/// 字符二元组 Dice 系数（中文无空格，dice 比编辑距离更宽容语序）。
pub(super) fn dice(a: &str, b: &str) -> f64 {
    if a == b {
        return 1.0;
    }
    let av: Vec<char> = a.chars().collect();
    let bv: Vec<char> = b.chars().collect();
    if av.len() < 2 || bv.len() < 2 {
        return 0.0;
    }
    let mut m: HashMap<(char, char), i32> = HashMap::new();
    for w in av.windows(2) {
        *m.entry((w[0], w[1])).or_insert(0) += 1;
    }
    let mut hit = 0usize;
    for w in bv.windows(2) {
        if let Some(c) = m.get_mut(&(w[0], w[1])) {
            if *c > 0 {
                *c -= 1;
                hit += 1;
            }
        }
    }
    2.0 * hit as f64 / (av.len() - 1 + bv.len() - 1) as f64
}

/// 标题相似度：归一化后 全等=1 / 包含=0.72+0.28×短长比（短词防误命中） / 其余=dice。
/// `pub(crate)`：tmdb.rs 复用（TMDB 搜索的"第一条即最佳"必须补门槛，用的是同一个相似度）。
pub(crate) fn title_sim(q: &str, cand: &str) -> f64 {
    if q.is_empty() || cand.is_empty() {
        return 0.0;
    }
    if q == cand {
        return 1.0;
    }
    if cand.contains(q) || q.contains(cand) {
        let (long, short) = if char_count(q) >= char_count(cand) {
            (q, cand)
        } else {
            (cand, q)
        };
        let short_len = char_count(short);
        let ratio = short_len as f64 / char_count(long) as f64;
        // 短词（<3 字）且长度占比很低时，子串包含极易误伤无关长标题，改为按比例折扣 + dice 取大
        if short_len < 3 && ratio < 0.5 {
            return (0.45 * ratio + 0.25).max(dice(q, cand));
        }
        return 0.72 + 0.28 * ratio;
    }
    dice(q, cand)
}

/// 年份吻合度（0 / 0.45 / 1；任一侧缺年份给中性 0.5）。
/// `pub(crate)`：tmdb.rs 的相似度门槛复用（同一套"差 1 年给半分"的口径）。
pub(crate) fn year_score(want: Option<i32>, got: Option<i32>) -> f64 {
    match (want, got) {
        (Some(w), Some(g)) if w == g => 1.0,
        (Some(w), Some(g)) if (w - g).abs() == 1 => 0.45,
        (Some(_), Some(_)) => 0.0,
        _ => 0.5, // 任一侧缺年份 → 中性，不奖不罚
    }
}

pub(super) fn type_score(media_type: Option<&str>, platform: &str) -> f64 {
    let Some(t) = media_type.map(|s| s.trim().to_ascii_lowercase()) else {
        return 0.5;
    };
    if t.is_empty() {
        return 0.5;
    }
    let p = platform.trim();
    if p.is_empty() {
        return 0.5;
    }
    let pl = p.to_ascii_lowercase();
    let movie_plat = p.contains("剧场") || p.contains("映画") || p.contains("电影") || pl.contains("movie");
    let tv_plat = pl == "tv" || pl.contains("web") || p.contains("电视");
    let is_movie = t == "movie";
    // 类型冲突（剧 ↔ 剧场版）**不给分**：同标题的剧场版与 TV 并存时，年份偶然对上也不该抢走
    // TV 条目（提取函数做过反例测试：冲突给 0.2 时 TV 项会被同年的剧场版反超）。
    if is_movie {
        if movie_plat {
            1.0
        } else if tv_plat {
            0.0
        } else {
            0.5
        }
    } else if tv_plat {
        1.0
    } else if movie_plat {
        0.0
    } else {
        0.5
    }
}

pub(super) fn year_of(date: &str) -> Option<i32> {
    date.get(0..4).and_then(|y| y.parse::<i32>().ok())
}

/// 搜不到时的工作标题：去掉「第 N 季/部/期」之后的部分再搜一次（季标题长、条目名短是常态）。
pub(super) fn strip_season_suffix(q: &str) -> Option<String> {
    let idx = q.find('第')?;
    let head = q[..idx].trim_end_matches([' ', '(', '（', '·', '-', '_', '　']).trim();
    if char_count(head) >= 2 && head != q {
        Some(head.to_string())
    } else {
        None
    }
}

/// 候选集数评分：帮助区分正片（12/24 集）与同名 1 集 OVA / PV / 特典。
pub(super) fn eps_adjust(want_eps: Option<i64>, cand_eps: Option<i64>) -> f64 {
    let (Some(w), Some(c)) = (want_eps, cand_eps) else {
        return 0.0;
    };
    if w <= 1 || c <= 0 {
        return 0.0;
    }
    let diff = (w - c).abs();
    if diff == 0 {
        0.08
    } else if diff <= 2 {
        0.05
    } else if c == 1 && w >= 6 {
        -0.12
    } else if c <= 3 && w >= 10 {
        -0.07
    } else {
        0.0
    }
}

/// 热度微调（最多 +0.04）：同名正片（评分人数多）在平局或近似分时稳定胜过冷门特典/CM。
pub(super) fn popularity_bonus(it: &Value) -> f64 {
    let total = it
        .get("rating")
        .and_then(|r| r.get("total"))
        .and_then(|v| v.as_i64())
        .or_else(|| it.get("collection").and_then(|c| c.get("collect")).and_then(|v| v.as_i64()))
        .unwrap_or(0);
    if total <= 0 {
        return 0.0;
    }
    (((total + 1) as f64).log10() / 100.0).min(0.04)
}

/// 候选条目归一化输出（`bgm_match` / `bgm_match_override` 共用）。
pub(super) fn format_match_item(item: &Value, matched_by: &str) -> Value {
    let score = item
        .get("score")
        .filter(|v| !v.is_null())
        .or_else(|| item.get("rating").and_then(|r| r.get("score")))
        .cloned()
        .unwrap_or(Value::Null);
    let rank = item
        .get("rank")
        .filter(|v| !v.is_null())
        .or_else(|| item.get("rating").and_then(|r| r.get("rank")))
        .cloned()
        .unwrap_or(Value::Null);
    json!({
        "subject_id": item.get("id").and_then(|v| v.as_i64()).unwrap_or(0),
        "name": item.get("name").and_then(|v| v.as_str()).unwrap_or(""),
        "name_cn": item.get("name_cn").and_then(|v| v.as_str()).unwrap_or(""),
        "date": item.get("date").and_then(|v| v.as_str()).unwrap_or(""),
        "score": score,
        "rank": rank,
        "images": item.get("images").cloned().unwrap_or(Value::Null),
        "matched_by": matched_by,
    })
}

/// 从搜索结果里挑选最佳条目：多标题相似度 + 年份（严控错年）+ 类型 + 集数 + 热度微调。
/// - 权重：有年份 0.65/0.25/0.10（标题/年份/类型）；无年份 0.85/0.15（标题/类型）。
/// - 年份硬惩罚：双方都有年份且差 ≥ 2 年、且标题非几乎完全一致（sim < 0.92）时扣 0.22，防错年硬配。
/// - 非动画防误配：is_anime == Some(false) 时大幅提高门槛（sim >= 0.85 且 total >= 0.82）。
pub(super) fn pick_best_v2(
    items: &[Value],
    queries: &[String],
    want_year: Option<i32>,
    media_type: Option<&str>,
    want_eps: Option<i64>,
    is_anime: Option<bool>,
) -> Option<(f64, Value, String)> {
    let strict_non_anime = is_anime == Some(false);
    let min_title_sim = if strict_non_anime { 0.95 } else { 0.50 };
    let min_total = if strict_non_anime { 0.90 } else { 0.56 };

    let norm_queries: Vec<String> = queries
        .iter()
        .map(|s| norm(s))
        .filter(|s| !s.is_empty())
        .collect();
    if norm_queries.is_empty() {
        return None;
    }

    let mut best: Option<(f64, Value, String)> = None;
    for it in items {
        let name = it.get("name").and_then(|v| v.as_str()).unwrap_or("");
        let name_cn = it.get("name_cn").and_then(|v| v.as_str()).unwrap_or("");
        let norm_ja = norm(name);
        let norm_cn = norm(name_cn);

        let mut sim = 0.0f64;
        let mut which = "name";
        for qn in &norm_queries {
            let s_cn = title_sim(qn, &norm_cn);
            if s_cn > sim {
                sim = s_cn;
                which = "name_cn";
            }
            let s_ja = title_sim(qn, &norm_ja);
            if s_ja > sim {
                sim = s_ja;
                which = "name";
            }
        }
        if sim < min_title_sim {
            continue;
        }
        let date = it.get("date").and_then(|v| v.as_str()).unwrap_or("");
        let got_year = year_of(date);
        let ys = year_score(want_year, got_year);
        let platform = it.get("platform").and_then(|v| v.as_str()).unwrap_or("");
        let ts = type_score(media_type, platform);
        let cand_eps = it
            .get("eps")
            .and_then(|v| v.as_i64())
            .or_else(|| it.get("total_episodes").and_then(|v| v.as_i64()));

        let mut total = if want_year.is_some() {
            0.65 * sim + 0.25 * ys + 0.10 * ts
        } else {
            0.85 * sim + 0.15 * ts
        };
        // 年份明显冲突（差 ≥ 2 年）且标题并非高度一致 → 施加硬惩罚，防同名不同年错配
        if let (Some(w), Some(g)) = (want_year, got_year) {
            if (w - g).abs() >= 2 && sim < 0.92 {
                total -= 0.22;
            }
        }
        total += eps_adjust(want_eps, cand_eps);
        total += popularity_bonus(it);

        if total < min_total {
            continue;
        }
        let matched_by = format!(
            "title={sim:.2}({which}) year={}/{} platform={} eps={}/{} total={total:.2}",
            want_year.map(|y| y.to_string()).unwrap_or_else(|| "—".into()),
            got_year.map(|y| y.to_string()).unwrap_or_else(|| "—".into()),
            if platform.is_empty() { "—" } else { platform },
            want_eps.map(|e| e.to_string()).unwrap_or_else(|| "—".into()),
            cand_eps.map(|e| e.to_string()).unwrap_or_else(|| "—".into()),
        );
        if best.as_ref().map(|(b, _, _)| total > *b).unwrap_or(true) {
            best = Some((total, it.clone(), matched_by));
        }
    }
    best
}

/// 合并两批候选并按 subject id 去重（保持先到顺序）。
pub(super) fn merge_candidates(dst: &mut Vec<Value>, src: Vec<Value>) {
    for it in src {
        let id = it.get("id").and_then(|v| v.as_i64()).unwrap_or(0);
        if id > 0 && dst.iter().any(|x| x.get("id").and_then(|v| v.as_i64()) == Some(id)) {
            continue;
        }
        dst.push(it);
    }
}

/// 将 Bangumi 老版 `GET /search/subject/{kw}` 返回的条目对齐到 v0 搜索候选结构。
pub(super) fn normalize_legacy_search_item(raw: &Value) -> Value {
    let date = raw
        .get("date")
        .or_else(|| raw.get("air_date"))
        .and_then(|v| v.as_str())
        .unwrap_or("");
    let eps = raw
        .get("eps")
        .or_else(|| raw.get("eps_count"))
        .and_then(|v| v.as_i64())
        .unwrap_or(0);
    json!({
        "id": raw.get("id").and_then(|v| v.as_i64()).unwrap_or(0),
        "name": raw.get("name").and_then(|v| v.as_str()).unwrap_or(""),
        "name_cn": raw.get("name_cn").and_then(|v| v.as_str()).unwrap_or(""),
        "date": date,
        "platform": raw.get("platform").and_then(|v| v.as_str()).unwrap_or(""),
        "eps": eps,
        "total_episodes": eps,
        "score": raw.get("rating").and_then(|r| r.get("score")).cloned().unwrap_or(Value::Null),
        "rank": raw.get("rank").cloned().unwrap_or(Value::Null),
        "images": raw.get("images").cloned().unwrap_or(Value::Null),
    })
}

/// 搜索 Bangumi 动画条目（双通道）：
/// 1) 主通道：`POST /v0/search/subjects`（信息最全，含 platform / eps / rating）；
/// 2) 兜底通道：主通道失败（如上游 ES 502 / 超时）或返回空时，降级直连老版
///    `GET /search/subject/{kw}?type=2&responseGroup=small&max_results=15`，
///    避开 v0 POST 并发 502 导致的整页匹配失败。
pub(super) async fn search_subjects_raw(kw: &str) -> Result<Vec<Value>, String> {
    let v0_res = post_json(
        "/v0/search/subjects",
        &json!({ "keyword": kw, "filter": { "type": [2] } }),
    )
    .await;
    let mut v0_err: Option<String> = None;
    match v0_res {
        Ok(resp) => {
            if let Some(arr) = resp.get("data").and_then(|d| d.as_array()) {
                if !arr.is_empty() {
                    return Ok(arr.clone());
                }
            }
        }
        Err(e) => {
            crate::libmpv::trace(&format!(
                "[bgm] v0 搜索失败（{kw}）→ 降级 GET /search/subject 兜底：{e}"
            ));
            v0_err = Some(e);
        }
    }

    let legacy_path = format!(
        "/search/subject/{}?type=2&responseGroup=small&max_results=15",
        urlencoding::encode(kw)
    );
    match direct_call("GET", &legacy_path, "", &[]).await {
        Ok(resp) => {
            let list = resp
                .get("list")
                .and_then(|v| v.as_array())
                .map(|arr| arr.iter().map(normalize_legacy_search_item).collect::<Vec<_>>())
                .unwrap_or_default();
            if !list.is_empty() {
                crate::libmpv::trace(&format!(
                    "[bgm] GET /search/subject 兜底命中（{kw}）：{} 条",
                    list.len()
                ));
                return Ok(list);
            }
            if let Some(err) = v0_err {
                Err(err)
            } else {
                Ok(Vec::new())
            }
        }
        Err(legacy_err) => {
            if let Some(err) = v0_err {
                Err(format!("{err}；GET 兜底也失败：{legacy_err}"))
            } else {
                Ok(Vec::new())
            }
        }
    }
}

/// 按 cache_key 串行化 `bgm_match`：防止前端多个并发面板同时命中未缓存条目时
/// 向 Bangumi 并发轰炸多个重复搜索请求（易触发上游 502）。
pub(super) fn match_key_lock(key: &str) -> std::sync::Arc<tokio::sync::Mutex<()>> {
    use std::sync::{Arc, Mutex, OnceLock};
    static LOCKS: OnceLock<Mutex<HashMap<String, Arc<tokio::sync::Mutex<()>>>>> = OnceLock::new();
    let map = LOCKS.get_or_init(|| Mutex::new(HashMap::new()));
    let mut guard = map.lock().unwrap_or_else(|e| e.into_inner());
    guard
        .entry(key.to_string())
        .or_insert_with(|| Arc::new(tokio::sync::Mutex::new(())))
        .clone()
}

