//! Bangumi Tauri 命令层（条目匹配、搜索、详情、分集、人物、评论、放送表与季番表）。

use serde_json::{json, Value};
use super::client::*;
use super::matching::*;

// ───────────────────────── Tauri 命令 ─────────────────────────

/// 匹配：POST /v0/search/subjects（filter.type=[2] 动画），多标题联合搜索 + 综合打分选最佳。
/// 结果优先读取手动覆盖（match_manual），其次读自动匹配缓存（match_v2，30 天）。
/// 返回 { subject_id, name, name_cn, date, score, rank, images, matched_by }（手动解除时返回 null）。
#[tauri::command]
pub async fn bgm_match(
    query: String,
    year: Option<String>,
    media_type: Option<String>,
    cache_key: Option<String>,
    original_title: Option<String>,
    episode_count: Option<i64>,
    is_anime: Option<bool>,
    force: Option<bool>,
) -> Result<Value, String> {
    let q = query.trim().to_string();
    let orig = original_title
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty() && norm(s) != norm(&q))
        .map(str::to_string);
    if q.is_empty() && orig.is_none() {
        return Err("匹配标题为空".into());
    }
    let ck = cache_key.as_deref().map(str::trim).filter(|s| !s.is_empty());
    let force_refresh = force.unwrap_or(false);
    // 同一条目并发调用 bgm_match 时串行执行：首个写完 match_v2 缓存后，后续直接命中缓存
    let lock_key = ck.map(str::to_string).unwrap_or_else(|| format!("q:{q}"));
    let key_mutex = match_key_lock(&lock_key);
    let _flight_guard = key_mutex.lock().await;

    if let Some(ck) = ck {
        if let Some(manual) = cache_get("match_manual", ck, TTL_MATCH_MANUAL).await {
            if manual.get("disabled").and_then(|v| v.as_bool()) == Some(true) {
                return Ok(Value::Null);
            }
            if manual.get("subject_id").and_then(|v| v.as_i64()).unwrap_or(0) > 0 {
                return Ok(manual);
            }
        }
        if !force_refresh {
            if let Some(v) = cache_get("match_v2", ck, TTL_MATCH).await {
                return Ok(v);
            }
        }
    }

    let want_year = year
        .as_deref()
        .and_then(|y| y.trim().get(0..4))
        .and_then(|y| y.parse::<i32>().ok());
    let mt = media_type.as_deref();

    let mut queries: Vec<String> = Vec::new();
    if !q.is_empty() {
        queries.push(q.clone());
    }
    if let Some(ref o) = orig {
        queries.push(o.clone());
    }

    let primary_kw = queries[0].clone();
    let mut items: Vec<Value> = Vec::new();
    let arr1 = search_subjects_raw(&primary_kw).await?;
    merge_candidates(&mut items, arr1);

    let mut picked = pick_best_v2(&items, &queries, want_year, mt, episode_count, is_anime);

    // 若有原名（日文/英文）且当前未命中或置信度不够高 → 用原名补搜并合并候选池
    if let Some(ref o) = orig {
        if picked.as_ref().map(|(s, _, _)| *s < 0.85).unwrap_or(true) {
            crate::libmpv::trace(&format!("[bgm] 使用原名补搜: {o}"));
            if let Ok(arr2) = search_subjects_raw(o).await {
                merge_candidates(&mut items, arr2);
                picked = pick_best_v2(&items, &queries, want_year, mt, episode_count, is_anime);
            }
        }
    }

    // 仍未命中或低分，且标题含「第 N 季」后缀 → 去季后缀补搜一次
    if picked.as_ref().map(|(s, _, _)| *s < 0.70).unwrap_or(true) {
        if let Some(alt) = strip_season_suffix(&q) {
            crate::libmpv::trace(&format!("[bgm] 去季标题补搜: {alt}"));
            if let Ok(arr3) = search_subjects_raw(&alt).await {
                merge_candidates(&mut items, arr3);
                let mut queries_with_alt = queries.clone();
                queries_with_alt.push(alt);
                picked = pick_best_v2(
                    &items,
                    &queries_with_alt,
                    want_year,
                    mt,
                    episode_count,
                    is_anime,
                );
            }
        }
    }

    let (_, item, matched_by) = picked.ok_or_else(|| {
        format!("Bangumi 未找到与「{primary_kw}」足够相似的条目（候选 {} 条）", items.len())
    })?;
    let hit_id = item.get("id").and_then(|v| v.as_i64()).unwrap_or(0);
    crate::libmpv::trace(&format!(
        "[bgm] match 「{primary_kw}」 → {hit_id} ({matched_by})"
    ));

    // 若命中条目来自老版 GET 兜底（缺 score 或 date），尝试用 bgm_subject 补全完整字段
    let mut out = format_match_item(&item, &matched_by);
    if hit_id > 0 && out.get("score").map(|v| v.is_null()).unwrap_or(true) {
        if let Ok(full) = bgm_subject(hit_id).await {
            if full.get("id").and_then(|v| v.as_i64()).unwrap_or(0) > 0 {
                out = format_match_item(&full, &matched_by);
            }
        }
    }
    if let Some(ck) = ck {
        cache_put("match_v2", ck, &out).await;
    }
    Ok(out)
}

/// 前端手动搜索 Bangumi 动画条目（供详情页「切换 Bangumi 匹配」弹窗使用）。
#[tauri::command]
pub async fn bgm_search(query: String, limit: Option<usize>) -> Result<Value, String> {
    let q = query.trim();
    if q.is_empty() {
        return Ok(json!({ "items": [] }));
    }
    let n = limit.unwrap_or(15).clamp(1, 30);
    let raw_items = search_subjects_raw(q).await?;
    let items: Vec<Value> = raw_items
        .into_iter()
        .take(n)
        .map(|it| {
            let score = it
                .get("score")
                .filter(|v| !v.is_null())
                .or_else(|| it.get("rating").and_then(|r| r.get("score")))
                .cloned()
                .unwrap_or(Value::Null);
            let rank = it
                .get("rank")
                .filter(|v| !v.is_null())
                .or_else(|| it.get("rating").and_then(|r| r.get("rank")))
                .cloned()
                .unwrap_or(Value::Null);
            json!({
                "subject_id": it.get("id").and_then(|v| v.as_i64()).unwrap_or(0),
                "name": it.get("name").and_then(|v| v.as_str()).unwrap_or(""),
                "name_cn": it.get("name_cn").and_then(|v| v.as_str()).unwrap_or(""),
                "date": it.get("date").and_then(|v| v.as_str()).unwrap_or(""),
                "platform": it.get("platform").and_then(|v| v.as_str()).unwrap_or(""),
                "eps": it.get("eps").and_then(|v| v.as_i64()).or_else(|| it.get("total_episodes").and_then(|v| v.as_i64())).unwrap_or(0),
                "score": score,
                "rank": rank,
                "images": it.get("images").cloned().unwrap_or(Value::Null),
            })
        })
        .collect();
    Ok(json!({ "items": items }))
}

/// 手动覆盖某条目的 Bangumi 匹配（写入 match_manual 持久化缓存并返回 BgmMatch）。
#[tauri::command]
pub async fn bgm_match_override(cache_key: String, subject_id: i64) -> Result<Value, String> {
    let ck = cache_key.trim();
    if ck.is_empty() || subject_id <= 0 {
        return Err("无效的 cache_key 或 subject_id".into());
    }
    let subj = bgm_subject(subject_id).await?;
    let out = format_match_item(&subj, "manual");
    cache_put("match_manual", ck, &out).await;
    Ok(out)
}

/// 清除或禁用某条目的 Bangumi 匹配：disable=true 表示明确解除绑定；false 表示恢复自动匹配。
#[tauri::command]
pub async fn bgm_match_clear(cache_key: String, disable: Option<bool>) -> Result<Value, String> {
    let ck = cache_key.trim();
    if ck.is_empty() {
        return Err("无效的 cache_key".into());
    }
    if disable.unwrap_or(false) {
        cache_put("match_manual", ck, &json!({ "disabled": true })).await;
    } else {
        cache_put("match_manual", ck, &json!({ "cleared": true })).await;
    }
    Ok(json!({ "ok": true }))
}

/// [lc-1720] 手动元数据搜索：POST /v0/search/subjects，**返回原始候选列表**（不做打分/挑最佳）。
/// 仅供 `metadata_search` 使用；走与 `bgm_match` 相同的镜像 + 直连降级链路。
/// `limit` 为返回条数上限（1..=50）。
pub async fn search_subjects(query: &str, limit: usize) -> Result<Vec<Value>, String> {
    let q = query.trim();
    if q.is_empty() {
        return Ok(Vec::new());
    }
    let n = limit.clamp(1, 50);
    // 不限定 type：既可能搜动画（type=2），也可能是真人剧/电影（type=1/3/6）。
    let resp = post_json("/v0/search/subjects", &json!({ "keyword": q })).await?;
    let items = resp
        .get("data")
        .and_then(|d| d.as_array())
        .cloned()
        .unwrap_or_default();
    Ok(items.into_iter().take(n).collect())
}

/// 条目详情：GET /v0/subjects/{id}（按 subject_id 落盘，TTL 6h）。
#[tauri::command]
pub async fn bgm_subject(id: i64) -> Result<Value, String> {
    let key = id.to_string();
    if let Some(v) = cache_get("subject", &key, TTL_SUBJECT).await {
        return Ok(v);
    }
    let v = get_json(&format!("/v0/subjects/{id}")).await?;
    cache_put("subject", &key, &v).await;
    Ok(v)
}

/// 剧集列表：GET /v0/episodes?subject_id={id}&limit={n}（响应自带 name_cn/desc/duration）。
/// limit 默认 100、夹在 1..=200；缓存键含 limit（不同 limit 的响应不同）。
#[tauri::command]
pub async fn bgm_episodes(id: i64, limit: Option<i64>) -> Result<Value, String> {
    let n = limit.unwrap_or(100).clamp(1, 200);
    let key = format!("{id}_{n}");
    if let Some(v) = cache_get("episodes", &key, TTL_EPISODES).await {
        return Ok(v);
    }
    let v = get_json(&format!("/v0/episodes?subject_id={id}&limit={n}")).await?;
    cache_put("episodes", &key, &v).await;
    Ok(v)
}

/// 角色：GET /v0/subjects/{id}/characters（TTL 7 天）。
#[tauri::command]
pub async fn bgm_characters(id: i64) -> Result<Value, String> {
    let key = id.to_string();
    if let Some(v) = cache_get("chars", &key, TTL_PERSONS).await {
        return Ok(v);
    }
    let v = get_json(&format!("/v0/subjects/{id}/characters")).await?;
    cache_put("chars", &key, &v).await;
    Ok(v)
}

/// 制作人员：GET /v0/subjects/{id}/persons（TTL 7 天）。
#[tauri::command]
pub async fn bgm_persons(id: i64) -> Result<Value, String> {
    let key = id.to_string();
    if let Some(v) = cache_get("persons", &key, TTL_PERSONS).await {
        return Ok(v);
    }
    let v = get_json(&format!("/v0/subjects/{id}/persons")).await?;
    cache_put("persons", &key, &v).await;
    Ok(v)
}

// ───────────────────────── 人物（演员/制作人员）参演作品 ─────────────────────────

/// 日期串前 4 位（"YYYY-MM-DD" → "YYYY"）；非 4 位数字开头 → 空串。
pub(super) fn year_prefix(date: &str) -> String {
    let b = date.as_bytes();
    if b.len() >= 4 && b[..4].iter().all(|c| c.is_ascii_digit()) {
        date[..4].to_string()
    } else {
        String::new()
    }
}

/// Bangumi `subject.type` → 前端 mediaType：2 = anime，6 = real，其余 other。
pub(super) fn map_subject_type(t: i64) -> &'static str {
    match t {
        2 => "anime",
        6 => "real",
        _ => "other",
    }
}

/// 从 Bangumi `infobox` 数组里取指定 key 的文本值。
/// value 可能是字符串或「字符串/对象数组」，数组项兼容 `{v: "..."}` 形态。
pub(super) fn infobox_str(v: &Value, keys: &[&str]) -> Option<String> {
    let arr = v.get("infobox").and_then(|x| x.as_array())?;
    for it in arr {
        let Some(k) = it.get("key").and_then(|x| x.as_str()) else {
            continue;
        };
        if !keys.iter().any(|want| k == *want) {
            continue;
        }
        let s = match it.get("value") {
            Some(Value::String(s)) => s.clone(),
            Some(Value::Array(a)) => a
                .iter()
                .filter_map(|x| {
                    x.as_str()
                        .map(str::to_string)
                        .or_else(|| x.get("v").and_then(|y| y.as_str()).map(str::to_string))
                })
                .collect::<Vec<_>>()
                .join(" / "),
            _ => continue,
        };
        if !s.trim().is_empty() {
            return Some(s);
        }
    }
    None
}

/// images 对象归一（四个键恒存在，缺省空串）。
pub(super) fn images_obj(v: &Value) -> Value {
    let img = v.get("images");
    let g = |k: &str| {
        img.and_then(|x| x.get(k))
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .to_string()
    };
    json!({
        "large": g("large"),
        "medium": g("medium"),
        "grid": g("grid"),
        "small": g("small"),
    })
}

/// 归一化 Bangumi 人物详情（防御式：Bangumi 原始字段名以实际响应为准）。
///   · name / name_cn（若存在）→ name 取中文名优先，originalName 取原始 name；
///   · images / career / summary 直接取；
///   · birth / bloodType 优先顶层字段，否则从 infobox（生日 / 血型）解析。
/// works 恒为空数组 —— 前端另行调用 bgm_person_works。
pub(super) fn normalize_bgm_person(v: &Value, fallback_id: i64) -> Value {
    let name_raw = v
        .get("name")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .to_string();
    let name_cn = v
        .get("name_cn")
        .and_then(|x| x.as_str())
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .or_else(|| infobox_str(v, &["简体中文名", "中文名"]));
    let career = v
        .get("career")
        .and_then(|x| x.as_array())
        .map(|a| {
            a.iter()
                .filter_map(|x| x.as_str().map(str::to_string))
                .collect::<Vec<_>>()
        })
        .unwrap_or_default();
    let birth = v
        .get("birth")
        .and_then(|x| x.as_str())
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .or_else(|| infobox_str(v, &["生日", "出生日期"]))
        .unwrap_or_default();
    let blood_type = v
        .get("blood_type")
        .and_then(|x| x.as_i64())
        .or_else(|| {
            infobox_str(v, &["血型"]).and_then(|s| {
                s.chars()
                    .find(|c| c.is_ascii_digit())
                    .and_then(|c| c.to_digit(10))
                    .map(|d| d as i64)
            })
        })
        .unwrap_or(0);

    json!({
        "bgmId": v.get("id").and_then(|x| x.as_i64()).unwrap_or(fallback_id),
        "name": name_cn.clone().unwrap_or_else(|| name_raw.clone()),
        "originalName": name_raw,
        "images": images_obj(v),
        "career": career,
        "summary": v.get("summary").and_then(|x| x.as_str()).unwrap_or(""),
        "birth": birth,
        "bloodType": blood_type,
        "works": [],
    })
}

/// 归一化人物作品列表。兼容两种响应形态（实际字段名以真实响应为准）：
///   A) `works[i].subject` 是完整条目 + 条目上的 `character` / `staff`；
///   B) 平铺的 `subject_id` / `subject_type` / `subject_name` / `subject_image` / `character_name`。
pub(super) fn normalize_bgm_person_works(v: &Value, fallback_id: i64) -> Value {
    let arr = v
        .get("works")
        .and_then(|x| x.as_array())
        .or_else(|| v.as_array());
    let mut out: Vec<Value> = Vec::new();
    if let Some(arr) = arr {
        for w in arr {
            let subject = w.get("subject").unwrap_or(w);
            let subject_type = subject
                .get("type")
                .and_then(|x| x.as_i64())
                .or_else(|| w.get("subject_type").and_then(|x| x.as_i64()))
                .unwrap_or(0);
            let bgm_id = subject
                .get("id")
                .and_then(|x| x.as_i64())
                .or_else(|| w.get("subject_id").and_then(|x| x.as_i64()))
                .or_else(|| w.get("id").and_then(|x| x.as_i64()))
                .unwrap_or(0);
            let name = subject
                .get("name")
                .and_then(|x| x.as_str())
                .or_else(|| w.get("subject_name").and_then(|x| x.as_str()))
                .unwrap_or("")
                .to_string();
            let name_cn = subject
                .get("name_cn")
                .and_then(|x| x.as_str())
                .or_else(|| w.get("subject_name_cn").and_then(|x| x.as_str()))
                .unwrap_or("")
                .to_string();
            let date = subject.get("date").and_then(|x| x.as_str()).unwrap_or("");
            let poster = subject
                .get("images")
                .and_then(|i| i.get("large"))
                .and_then(|x| x.as_str())
                .or_else(|| w.get("subject_image").and_then(|x| x.as_str()))
                .unwrap_or("")
                .to_string();
            let character = w
                .get("character")
                .and_then(|x| x.as_str())
                .or_else(|| w.get("character_name").and_then(|x| x.as_str()))
                .unwrap_or("")
                .to_string();
            let staff = w.get("staff").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let rating = subject
                .get("score")
                .and_then(|x| x.as_f64())
                .unwrap_or(0.0);
            if bgm_id == 0 {
                continue; // 结构不符（缺 subject/subject_id）→ 跳过，不产出假条目
            }

            out.push(json!({
                "bgmId": bgm_id,
                "mediaType": map_subject_type(subject_type),
                "title": if name_cn.is_empty() { name.clone() } else { name_cn },
                "originalTitle": name,
                "year": year_prefix(date),
                "poster": poster,
                "character": character,
                "staff": staff,
                "subjectType": subject_type,
                "rating": rating,
            }));
        }
    }
    json!({
        "bgmId": v.get("id").and_then(|x| x.as_i64()).unwrap_or(fallback_id),
        "works": out,
    })
}

/// 人物详情：GET /v0/persons/{id}（**镜像优先**，镜像不可用时回退官方直连；TTL 7 天）。
/// 镜像 worker 已反代 /v0/*，路径与官方一致，无需改写前缀。
#[tauri::command]
pub async fn bgm_person(arg: Value) -> Result<Value, String> {
    let id = arg
        .get("id")
        .and_then(|v| v.as_i64())
        .filter(|i| *i > 0)
        .ok_or_else(|| "bgm_person 缺少合法 id".to_string())?;
    let key = id.to_string();
    if let Some(v) = cache_get("person", &key, TTL_PERSONS).await {
        return Ok(v);
    }
    let raw = get_json(&format!("/v0/persons/{id}")).await?;
    let out = normalize_bgm_person(&raw, id);
    cache_put("person", &key, &out).await;
    crate::libmpv::trace(&format!("[bgm] person {id} 已拉取并落盘"));
    Ok(out)
}

/// 人物参演作品：GET /v0/persons/{id}/works（**镜像优先**，镜像不可用时回退官方直连；TTL 7 天）。
/// 该路由镜像未必反代 → 镜像 404 视为「路由未提供」也允许回退直连；
/// 直连仍失败则退回 `bgm_person` 响应里可能携带的 works（不伪造数据）；都没有就明确报错。
#[tauri::command]
pub async fn bgm_person_works(arg: Value) -> Result<Value, String> {
    let id = arg
        .get("id")
        .and_then(|v| v.as_i64())
        .filter(|i| *i > 0)
        .ok_or_else(|| "bgm_person_works 缺少合法 id".to_string())?;
    let key = id.to_string();
    if let Some(v) = cache_get("person_works", &key, TTL_PERSONS).await {
        return Ok(v);
    }
    let path = format!("/v0/persons/{id}/works");

    let raw = match get_json_person_mirror_first(&path).await {
        Ok(v) => v,
        Err(e) => {
            crate::libmpv::trace(&format!("[bgm] person_works 镜像与直连均失败：{e}"));
            if let Some(v) = person_works_from_person(id).await {
                cache_put("person_works", &key, &v).await;
                return Ok(v);
            }
            return Err(format!("Bangumi 人物作品接口不可用（{path}）：{e}"));
        }
    };

    let out = normalize_bgm_person_works(&raw, id);
    cache_put("person_works", &key, &out).await;
    crate::libmpv::trace(&format!(
        "[bgm] person_works {id} 已拉取（{} 条）",
        out.get("works")
            .and_then(|w| w.as_array())
            .map(|a| a.len())
            .unwrap_or(0)
    ));
    Ok(out)
}

/// 兜底：从人物详情响应里的 `works` 字段取作品（若存在且非空）。
pub(super) async fn person_works_from_person(id: i64) -> Option<Value> {
    let raw = get_json(&format!("/v0/persons/{id}")).await.ok()?;
    let works = raw.get("works")?;
    if works.as_array().map(|a| a.is_empty()).unwrap_or(true) {
        return None;
    }
    Some(normalize_bgm_person_works(
        &json!({ "works": works.clone() }),
        id,
    ))
}


/// 关联条目：GET /v0/subjects/{id}/subjects（**裸数组**，TTL 7 天）。
/// 上游每条 = `{id, type, name, name_cn, relation, images}`；`relation` 是中文关系词
/// （实测 55 条 / 16 种：片头曲 4、片尾曲 4、原声集 2、游戏 14、画集 7、广播剧 7、番外篇 2 …），
/// 顺序即上游原序（热度序），**这里不分组不截断** —— 分组交给前端（改版式不必重发 Rust）。
/// 注意上游 `images` 可能是**空对象**（实测有），前端按空串兜底。
#[tauri::command]
pub async fn bgm_related(id: i64) -> Result<Value, String> {
    let key = id.to_string();
    if let Some(v) = cache_get("related", &key, TTL_PERSONS).await {
        return Ok(v);
    }
    let v = get_json(&format!("/v0/subjects/{id}/subjects")).await?;
    cache_put("related", &key, &v).await;
    Ok(v)
}

/// 吐槽（评论）：GET /p1/subjects/{id}/comments?limit={l}&offset={o}。
/// 落盘缓存 30 天（disk_cache），按 `id:offset:limit` 分键，避免每次进详情页重复拉取。
/// 分页交给前端：offset += **实际返回条数**（不假定 limit 生效）。
#[tauri::command]
pub async fn bgm_comments(id: i64, offset: Option<i64>, limit: Option<i64>) -> Result<Value, String> {
    let l = limit.unwrap_or(20).clamp(1, 50);
    let o = offset.unwrap_or(0).max(0);
    let key = format!("{id}:{o}:{l}");
    if let Some(v) = cache_get("comments", &key, TTL_COMMENTS).await {
        return Ok(v);
    }
    let v = get_json(&format!("/p1/subjects/{id}/comments?limit={l}&offset={o}")).await?;
    cache_put("comments", &key, &v).await;
    Ok(v)
}

/// [lc-1412] 评论（长影评）：GET /p1/subjects/{id}/reviews?limit={l}&offset={o}
/// 返回 `{data:[{id, user, entry:{id,title,icon,summary,replies,createdAt,updatedAt}}], total}`。
/// **实测要点**（431767，total=268）：
///   · 封面在 `entry.icon`（多数是 `no_photo.png` 占位图 —— 前端碰到 no_photo 要退成图标，别显示灰块）；
///   · `entry.summary` 是**摘要**（已截断，带尾部省略），完整正文要另打 entry 详情，本页只做列表；
///   · `entry.replies` 是回复数（列表右上角那个「N 回复」）；
///   · 与「吐槽」是**两套东西**：吐槽是短评（/comments，7262 条），评论是长影评（/reviews，268 条）。
/// 落盘缓存 30 天（disk_cache），按 `id:offset:limit` 分键，避免每次进详情页重复拉取。
#[tauri::command]
pub async fn bgm_reviews(id: i64, offset: Option<i64>, limit: Option<i64>) -> Result<Value, String> {
    let l = limit.unwrap_or(20).clamp(1, 50);
    let o = offset.unwrap_or(0).max(0);
    let key = format!("{id}:{o}:{l}");
    if let Some(v) = cache_get("reviews", &key, TTL_REVIEWS).await {
        return Ok(v);
    }
    let v = get_json(&format!("/p1/subjects/{id}/reviews?limit={l}&offset={o}")).await?;
    cache_put("reviews", &key, &v).await;
    Ok(v)
}

/// [lc-123] 每日新番表（发现页右栏）：GET /calendar —— **裸数组**，7 组
/// `{ weekday: {en,cn,ja,id}, items: [...] }`（不是 /v0 的 {data,total} 包装，别按 /v0 解析）。
/// 上游条目字段（**实测** 7 组 / 105 条，2026-10-12 走镜像核对）：id/url/type/name/name_cn/summary/
/// air_date/air_weekday/rating{total,count,score}/images{large,common,medium,small,grid}/
/// collection{doing}/rank —— 归一化只留渲染需要的（`type` 留着：以后要区分动画/三次元不必再改 Rust）。
/// ⚠ 实测的三条空字段（都已在归一化里兜住，前端也有回落）：
///   · **没有集号、没有播出时刻**（`ep`/`time` 这类字段根本不存在）⇒ 前端**不显示**「第 N 话 / 今晚几点」，
///     那两列无数据可依（要显示只能对每条再打一次 /v0/subjects/{id}，105 条全打不值得）。
///   · `summary` **105/105 全空** ⇒ 简介只能靠 bgm_subject（详情弹层就是这么做的）。
///   · `name_cn` 19/105 为空、`rating.score` 17 条为 null ⇒ 标题回落 `name`、评分容忍 null。
/// [lc-123-rev5] 落盘缓存改用 **disk_cache 的 json 层**（与 TMDB 同一套：TTL + ETag + LRU）：
///   · TTL_CALENDAR（3 小时）；**跨天必重取**（缓存键按 `arg.day` 分桶 + 读回来还要比 `payload.day`）；
///   · 到期不无脑重拉：带 `If-None-Match` 条件请求，304 → 只顺延时间戳（前端零变化）；
///   · `force`（手动 ⟳）跳过本地 TTL 检查但**仍带条件头**；`no_etag`（失败重试）才强制全量。
///   · 返回带 `changed`：false = 命中缓存或 304（**前端不许碰 UI**）。
/// arg.day = 前端本机日期（YYYY-MM-DD）：本地零点一过，键就变了 ⇒ 必然重取（不会把昨天的表当今天用）。
#[tauri::command]
pub async fn bgm_calendar(
    force: Option<bool>,
    no_etag: Option<bool>,
    day: Option<String>,
) -> Result<Value, String> {
    let force = force == Some(true);
    let no_etag = no_etag == Some(true);
    let day = day.unwrap_or_default();
    // 固定键（不再按每天日期切桶，严格按 TTL_CALENDAR = 3 天持久保存；星期高亮由前端实时计算）
    let key = "json:bgm:calendar:v3";
    let cached = crate::disk_cache::json_cached_conditional(
        key,
        TTL_CALENDAR,
        force,
        no_etag,
        |v| {
            v.get("days")
                .and_then(|d| d.as_array())
                .map(|a| !a.is_empty())
                .unwrap_or(false)
        },
        |etag| async move {
            match get_json_cond("/calendar", etag.as_deref()).await? {
                crate::tmdb::MirrorGet::NotModified => Ok(crate::disk_cache::Cond::NotModified),
                crate::tmdb::MirrorGet::Fresh(raw, et) => {
                    let mut days = normalize_calendar(&raw);
                    if days.iter().all(|d| d.get("count").and_then(|c| c.as_u64()).unwrap_or(0) == 0) {
                        // 空表当作失败：上游改结构时宁可报错（上一份可用缓存留着），
                        // 也不给前端一个"7 天全空"的假象
                        return Err(format!(
                            "Bangumi 每日新番表为空或结构不符（顶层应为 7 组数组）：{}",
                            truncate(&raw.to_string(), 160)
                        ));
                    }
                    // [lc-2219] 少数条目（多为刚建条目的新番/冷门番）在 /calendar 里没有任何 images，
                    // 列表只能显示占位图；但详情用的 /v0/subjects/{id} 有封面 —— 这里按需补齐。
                    // 只补空封面（通常个位数），并发 6，失败静默留空；补到的值随日历缓存一起落盘。
                    backfill_calendar_covers(&mut days).await;
                    let total: u64 = days
                        .iter()
                        .map(|g| g.get("count").and_then(|c| c.as_u64()).unwrap_or(0))
                        .sum();
                    crate::libmpv::trace(&format!(
                        "[bgm] calendar → {} 组 / {total} 部（day={day}）",
                        days.len()
                    ));
                    Ok(crate::disk_cache::Cond::Fresh(
                        json!({ "day": day, "cachedAt": now_secs(), "days": days }),
                        et,
                    ))
                }
            }
        },
    )
    .await;
    // [lc-1671] 跨天/换键时本地没有今天的缓存，且网络全挂 → 回退到最近一份可用周表
    // （周表本身不随日期变；前端"今天"高亮用本机 weekday，不依赖 payload.day）。
    // 手动 force / 失败重试仍如实报错。
    let (payload, changed) = match cached {
        Ok(x) => x,
        Err(e) => {
            if force || no_etag {
                return Err(e);
            }
            match crate::disk_cache::json_get_latest("json:bgm:calendar:v", |v| {
                v.get("days")
                    .and_then(|d| d.as_array())
                    .map(|a| !a.is_empty())
                    .unwrap_or(false)
            }) {
                Some((v, _, _)) => {
                    crate::libmpv::trace(
                        "[bgm] calendar 今日缓存缺失且回源失败 → 回退最近一份可用周表（stale）",
                    );
                    (v, false)
                }
                None => return Err(e),
            }
        }
    };

    let mut out = payload;
    if let Value::Object(ref mut m) = out {
        m.insert("changed".to_string(), json!(changed));
    }
    Ok(out)
}

/// [lc-2219] 从 subject 详情里挑封面：与 `normalize_calendar` 同一套回退顺序（medium → common…）。
pub(super) fn pick_subject_cover(v: &Value) -> Option<String> {
    ["medium", "common", "large", "grid", "small"]
        .iter()
        .find_map(|k| {
            v.pointer(&format!("/images/{k}"))
                .and_then(|x| x.as_str())
                .filter(|s| !s.is_empty())
        })
        .map(|s| s.to_string())
}

/// 高清封面回退顺序（large → common → medium…），取自上游真实字段而不猜路径。
pub(super) fn pick_subject_cover_large(v: &Value) -> Option<String> {
    ["large", "common", "medium", "grid", "small"]
        .iter()
        .find_map(|k| {
            v.pointer(&format!("/images/{k}"))
                .and_then(|x| x.as_str())
                .filter(|s| !s.is_empty())
        })
        .map(|s| s.to_string())
}

/// [lc-2219] 给日历里空封面的条目补图（详见调用处注释）。
/// 并发上限 6（避免一次刷新打上游一串请求）；单条失败就留空，不阻断整表。
pub(super) async fn backfill_calendar_covers(days: &mut [Value]) {
    let mut todo: Vec<(usize, usize, i64)> = Vec::new();
    for (di, d) in days.iter().enumerate() {
        let Some(items) = d.get("items").and_then(|v| v.as_array()) else {
            continue;
        };
        for (ii, it) in items.iter().enumerate() {
            let empty = it
                .get("cover")
                .and_then(|v| v.as_str())
                .map(|s| s.is_empty())
                .unwrap_or(true);
            if let (true, Some(id)) = (empty, it.get("id").and_then(|v| v.as_i64())) {
                todo.push((di, ii, id));
            }
        }
    }
    if todo.is_empty() {
        return;
    }
    let sem = std::sync::Arc::new(tokio::sync::Semaphore::new(6));
    let mut set = tokio::task::JoinSet::new();
    for (di, ii, id) in todo {
        let sem = sem.clone();
        set.spawn(async move {
            let _permit = sem.acquire().await.ok()?;
            let v = get_json(&format!("/v0/subjects/{id}")).await.ok()?;
            let cover = pick_subject_cover(&v)?;
            let cover_large = pick_subject_cover_large(&v).unwrap_or_else(|| cover.clone());
            Some((di, ii, cover, cover_large))
        });
    }
    let mut filled = 0usize;
    while let Some(res) = set.join_next().await {
        let Ok(Some((di, ii, cover, cover_large))) = res else {
            continue;
        };
        if let Some(it) = days
            .get_mut(di)
            .and_then(|d| d.get_mut("items"))
            .and_then(|a| a.get_mut(ii))
        {
            it["cover"] = json!(cover);
            it["coverLarge"] = json!(cover_large);
            filled += 1;
        }
    }
    if filled > 0 {
        crate::libmpv::trace(&format!("[bgm] calendar 封面补齐 {filled} 条（/calendar 缺 images）"));
    }
}

/// /calendar 归一化：7 组原样保留 `weekday`（en/cn/ja/id），items 只留渲染字段。
/// `cover` 取 medium（列表用 46×62 小图，medium 足够）→ 逐级回退；上游给的是 **http://lain.bgm.tv**
/// （日历端点是 http 明链），前端 bgmImg() 会把 lain.bgm.tv 升到 https（混合内容会整片裂图）。
pub(super) fn normalize_calendar(raw: &Value) -> Vec<Value> {
    raw.as_array()
        .map(|groups| {
            groups
                .iter()
                .filter_map(|g| {
                    let wd = g.get("weekday")?;
                    let txt = |k: &str| wd.get(k).and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let items: Vec<Value> = g
                        .get("items")
                        .and_then(|v| v.as_array())
                        .map(|arr| {
                            arr.iter()
                                .filter_map(|it| {
                                    let id = it.get("id").and_then(|v| v.as_i64())?;
                                    let s = |k: &str| {
                                        it.get(k).and_then(|v| v.as_str()).unwrap_or("").to_string()
                                    };
                                    let cover = ["medium", "common", "large", "grid", "small"]
                                        .iter()
                                        .find_map(|k| {
                                            it.pointer(&format!("/images/{k}"))
                                                .and_then(|v| v.as_str())
                                                .filter(|s| !s.is_empty())
                                        })
                                        .unwrap_or("")
                                        .to_string();
                                    let cover_large = ["large", "common", "medium", "grid", "small"]
                                        .iter()
                                        .find_map(|k| {
                                            it.pointer(&format!("/images/{k}"))
                                                .and_then(|v| v.as_str())
                                                .filter(|s| !s.is_empty())
                                        })
                                        .unwrap_or("")
                                        .to_string();
                                    Some(json!({
                                        "id": id,
                                        "type": it.get("type").and_then(|v| v.as_i64()).unwrap_or(2),
                                        "name": s("name"),
                                        "name_cn": s("name_cn"),
                                        "air_date": s("air_date"),
                                        "air_weekday": it.get("air_weekday").and_then(|v| v.as_i64()),
                                        "score": it.pointer("/rating/score").cloned().unwrap_or(Value::Null),
                                        "votes": it.pointer("/rating/total").and_then(|v| v.as_i64()).unwrap_or(0),
                                        "doing": it.pointer("/collection/doing").and_then(|v| v.as_i64()).unwrap_or(0),
                                        "cover": cover,
                                        "coverLarge": cover_large,
                                    }))
                                })
                                .collect::<Vec<_>>()
                        })
                        .unwrap_or_default();
                    Some(json!({
                        "id": wd.get("id").and_then(|v| v.as_i64()).unwrap_or(0),
                        "cn": txt("cn"),
                        "en": txt("en"),
                        "ja": txt("ja"),
                        "count": items.len(),
                        "items": items,
                    }))
                })
                .collect::<Vec<_>>()
        })
        .unwrap_or_default()
}

/// [lc-1605] 往季番表（「总表查询」弹窗）：GET /v0/subjects?type=2&year={year}&month={month}
/// &sort=rank&limit=25&offset=0 —— **换掉原来的 anilist_season**（AniList 标题只有日语原生，
/// 用户投诉「名称全是日语」）。选 BGM 的理由：中文库（name_cn）、**每季当独立条目**（语义与
/// AniList season 一致）、条目自带 subject id 可直接复用现有 BGM 详情链路。
/// ⚠️ `sort` 只认 **rank**（实测 trends → HTTP 400 unknown sort）；`month` 只会有 1/4/7/10。
/// 返回 `{ items: [{ id, name, name_cn, date, score, rank, eps, cover }] }`，落盘 7 天（键含 year+month）。
#[tauri::command]
pub async fn bgm_season(year: i64, month: i64) -> Result<Value, String> {
    let key = format!("{year}-{month}");
    // [lc-1625] 当季用短 TTL（评分/排名天天变），往季用长 TTL（基本定型，30 天）。
    // 命中即返回，**不打网络** —— 这是"拉过就本地缓存、下次秒开"的数据层。
    let ttl = if is_current_season(year, month) {
        TTL_SEASON_CURRENT
    } else {
        TTL_SEASON_PAST
    };
    if let Some(v) = cache_get("season", &key, ttl).await {
        return Ok(v);
    }
    let path =
        format!("/v0/subjects?type=2&year={year}&month={month}&sort=rank&limit=25&offset=0");
    let raw = get_json(&path).await?;
    // 上游结构变了（拿不到 data 数组）→ 宁可报错，也不给前端一个"空季"的假象
    if raw.get("data").and_then(|d| d.as_array()).is_none() {
        return Err(format!(
            "Bangumi 往季番表结构不符（缺 data 数组）：{}",
            truncate(&raw.to_string(), 160)
        ));
    }
    let items = normalize_season(&raw);
    crate::libmpv::trace(&format!(
        "[bgm] season {year}-{month} → {} 部（TTL {}s）",
        items.len(),
        ttl
    ));
    let out = json!({ "items": items });
    cache_put("season", &key, &out).await;
    Ok(out)
}

/// /v0/subjects 列表归一化：只留渲染需要的字段。上游字段（**实测** 2026-07 走镜像核对）：
/// id/name/name_cn/date/eps/platform/rating{score,rank,total,count}/images{large,common,...}/...
/// ⚠️ 列表端点**没有顶层 score/rank**（在 `rating` 里；score 为 **10 分制**，rank 越小越好）。
/// `eps` = 话数（`total_episodes` 实测为 0，不用它）。`cover` 取 large → 逐级回退 common/medium/small/grid。
pub(super) fn normalize_season(raw: &Value) -> Vec<Value> {
    raw.get("data")
        .and_then(|d| d.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|it| {
                    let id = it.get("id").and_then(|v| v.as_i64())?;
                    let s = |k: &str| it.get(k).and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let cover = ["large", "common", "medium", "small", "grid"]
                        .iter()
                        .find_map(|k| {
                            it.pointer(&format!("/images/{k}"))
                                .and_then(|v| v.as_str())
                                .filter(|s| !s.is_empty())
                        })
                        .unwrap_or("")
                        .to_string();
                    Some(json!({
                        "id": id,
                        "name": s("name"),
                        "name_cn": s("name_cn"),
                        "date": s("date"),
                        "score": it.pointer("/rating/score").cloned().unwrap_or(Value::Null),
                        "rank": it.pointer("/rating/rank").cloned().unwrap_or(Value::Null),
                        "eps": it.get("eps").and_then(|v| v.as_i64()).unwrap_or(0),
                        "cover": cover,
                    }))
                })
                .collect::<Vec<_>>()
        })
        .unwrap_or_default()
}

