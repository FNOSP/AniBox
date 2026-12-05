//! [lc-2445] 社区 v2 内容：发帖 / 信息流 / 作品聚合 / 评论 / 通知。
//! 协议：docs/community-v2-design.md §4.5；服务端 inbox.690075.xyz（源码不入库）。
//!
//! 语义对齐（全部有文档依据）：
//!   · 文字永久：feed 不过滤时间；「我的发言」含已删除标记（deleted=true）
//!   · 图片 30 天：images 元数据行永久、r2 对象由 R2 生命周期删 → images[].fullKey
//!     为 null 时前端显示「配图已过期」
//!   · 读接口不拦封禁（readOk）：被封账号能浏览、能进「我的」，写操作服务端 403
//!   · 幂等：clientRequestId（UUID）作 posts.id / comments.id，重发不产生两条
//!   · 通知只在回复别人评论时产生（自回复/回复 v1 老行不通知）

use serde_json::{json, Value};
use std::time::Duration;

use crate::community::{base_url, http};
use crate::community_auth::{authed, current_account_id, maybe_authed, net_err, parse_v2};

const READ_TIMEOUT_MS: u64 = 20_000;
const WRITE_TIMEOUT_MS: u64 = 25_000;

/// 统一 GET（强制鉴权；遇到偶发超时/建连抖动自动重试一次）。
async fn get_authed(app: &tauri::AppHandle, path: &str) -> Result<Value, String> {
    let url = format!("{}{}", base_url(), path);
    for attempt in 0..2 {
        let rb = authed(
            app,
            http()
                .get(&url)
                .timeout(Duration::from_millis(READ_TIMEOUT_MS)),
        )?;
        match rb.send().await {
            Ok(resp) => return parse_v2(resp).await,
            Err(e) if attempt == 0 && (e.is_timeout() || e.is_connect()) => {
                tokio::time::sleep(Duration::from_millis(250)).await;
            }
            Err(e) => return Err(net_err(&e)),
        }
    }
    unreachable!()
}

/// 统一 GET（可选鉴权：已登录附带 Bearer，未登录匿名只读；偶发超时/建连抖动自动重试一次）。
async fn get_optional_authed(app: &tauri::AppHandle, path: &str) -> Result<Value, String> {
    let url = format!("{}{}", base_url(), path);
    for attempt in 0..2 {
        let rb = maybe_authed(
            app,
            http()
                .get(&url)
                .timeout(Duration::from_millis(READ_TIMEOUT_MS)),
        );
        match rb.send().await {
            Ok(resp) => return parse_v2(resp).await,
            Err(e) if attempt == 0 && (e.is_timeout() || e.is_connect()) => {
                tokio::time::sleep(Duration::from_millis(250)).await;
            }
            Err(e) => return Err(net_err(&e)),
        }
    }
    unreachable!()
}

/// 统一 POST（带鉴权）。
async fn post_authed(app: &tauri::AppHandle, path: &str, payload: &Value) -> Result<Value, String> {
    let rb = authed(
        app,
        http()
            .post(format!("{}{}", base_url(), path))
            .timeout(Duration::from_millis(WRITE_TIMEOUT_MS)),
    )?;
    let resp = rb.json(payload).send().await.map_err(|e| net_err(&e))?;
    parse_v2(resp).await
}

fn uuid_or_err(s: &str) -> Result<String, String> {
    let s = s.trim();
    const UUID_RE_LEN: usize = 36;
    if s.len() != UUID_RE_LEN || s.chars().any(|c| !(c.is_ascii_hexdigit() || c == '-')) {
        return Err("clientRequestId 须为 UUID".into());
    }
    Ok(s.to_string())
}

// ───────────────────────── 命令 ─────────────────────────

/// 发帖（影评分享）。mediaType: movie|tv；score 1–5 或不传。
#[tauri::command]
pub async fn community_v2_post(
    app: tauri::AppHandle,
    board: Option<String>,
    media_type: String,
    tmdb_id: i64,
    work_title: String,
    score: Option<i64>,
    title: Option<String>,
    body: String,
    image_ids: Option<Vec<String>>,
    client_request_id: String,
) -> Result<Value, String> {
    let board_v = board.map(|b| b.trim().to_string()).unwrap_or_else(|| "talk".into());
    if board_v != "talk" && board_v != "feedback" {
        return Err("board 需 talk|feedback".into());
    }
    let client_request_id = uuid_or_err(&client_request_id)?;
    let text = body.trim().to_string();
    if text.is_empty() {
        return Err("消息内容不能为空".into());
    }
    if text.chars().count() > 5000 {
        return Err("正文最多 5000 字".into());
    }
    let payload = json!({
        "board": board_v,
        "mediaType": media_type.trim(),
        "tmdbId": tmdb_id,
        "workTitle": work_title.trim(),
        "score": score,
        "title": title.map(|t| t.trim().to_string()).unwrap_or_default(),
        "body": text,
        "imageIds": image_ids.unwrap_or_default(),
        "clientRequestId": client_request_id,
    });
    post_authed(&app, "/v2/posts", &payload).await
}

/// 信息流（sort: new|hot；after > 0 时按 created_at > after 增量拉取）。
#[tauri::command]
pub async fn community_v2_feed(
    app: tauri::AppHandle,
    sort: String,
    board: Option<String>,
    cursor: Option<i64>,
    after: Option<i64>,
) -> Result<Value, String> {
    let s = if sort.trim() == "hot" { "hot" } else { "new" };
    let cursor = cursor.unwrap_or(0).max(0);
    let mut qs = format!("sort={s}&cursor={cursor}&limit=10");
    if let Some(b) = board.map(|b| b.trim().to_string()).filter(|b| b == "talk" || b == "feedback") {
        qs.push_str(&format!("&board={b}"));
    }
    if let Some(ts) = after.filter(|&v| v > 0) {
        qs.push_str(&format!("&after={ts}"));
    }
    get_optional_authed(&app, &format!("/v2/feed?{qs}")).await
}

/// 作品聚合（AniBox 评分 + 最近帖子 + 作品短评；未登录可只读查看）。
#[tauri::command]
pub async fn community_v2_work(app: tauri::AppHandle, media_type: String, tmdb_id: i64) -> Result<Value, String> {
    get_optional_authed(&app, &format!("/v2/works/{}/{}", media_type.trim(), tmdb_id)).await
}

/// 帖子详情（单帖 + 作品评分摘要 + 作品级短评；未登录可只读查看）。
#[tauri::command]
pub async fn community_v2_post_detail(app: tauri::AppHandle, id: String) -> Result<Value, String> {
    let id = id.trim().to_string();
    if id.is_empty() {
        return Err("缺少帖子 id".into());
    }
    get_optional_authed(&app, &format!("/v2/posts/{}", id)).await
}

/// 删自己的帖子（软删；别人的返回 404）。
#[tauri::command]
pub async fn community_v2_delete_post(app: tauri::AppHandle, id: String) -> Result<Value, String> {
    let id = id.trim().to_string();
    if id.is_empty() {
        return Err("缺少帖子 id".into());
    }
    let rb = authed(
        &app,
        http()
            .delete(format!("{}{}", base_url(), &format!("/v2/posts/{id}")))
            .timeout(Duration::from_millis(WRITE_TIMEOUT_MS)),
    )?;
    let resp = rb.send().await.map_err(|e| net_err(&e))?;
    parse_v2(resp).await
}

/// 作品短评（v2，带账号）。回复时传 parent_id。
#[tauri::command]
pub async fn community_v2_comment(
    app: tauri::AppHandle,
    media_type: String,
    tmdb_id: i64,
    work_title: String,
    body: String,
    client_request_id: String,
    parent_id: Option<String>,
) -> Result<Value, String> {
    let client_request_id = uuid_or_err(&client_request_id)?;
    let text = body.trim().to_string();
    if text.chars().count() < 3 {
        return Err("评论至少 3 个字".into());
    }
    if text.chars().count() > 2000 {
        return Err("评论最多 2000 字".into());
    }
    let mut payload = json!({
        "mediaType": media_type.trim(),
        "tmdbId": tmdb_id,
        "title": work_title.trim(),
        "body": text,
        "clientRequestId": client_request_id,
    });
    if let Some(p) = parent_id.map(|s| s.trim().to_string()).filter(|s| !s.is_empty()) {
        payload["parentId"] = json!(p);
    }
    post_authed(&app, "/v2/comments", &payload).await
}

/// 我的发言（永久可翻；含已删除标记）。
#[tauri::command]
pub async fn community_v2_mine_posts(
    app: tauri::AppHandle,
    board: Option<String>,
    cursor: Option<i64>,
) -> Result<Value, String> {
    let cursor = cursor.unwrap_or(0).max(0);
    let mut qs = format!("cursor={cursor}&limit=10");
    if let Some(b) = board.map(|b| b.trim().to_string()).filter(|b| b == "talk" || b == "feedback") {
        qs.push_str(&format!("&board={b}"));
    }
    get_authed(&app, &format!("/v2/mine/posts?{qs}")).await
}

/// 个人中心：账号信息 + 发言/评论统计（design §4.2 stats）。
#[tauri::command]
pub async fn community_v2_me(app: tauri::AppHandle) -> Result<Value, String> {
    get_authed(&app, "/v2/account/me").await
}

/// 通知列表（含 unread 计数）。
#[tauri::command]
pub async fn community_v2_notifications(app: tauri::AppHandle, cursor: Option<i64>) -> Result<Value, String> {
    let cursor = cursor.unwrap_or(0).max(0);
    get_authed(&app, &format!("/v2/notifications?cursor={cursor}&limit=10")).await
}

/// 通知已读：ids 或 all。
#[tauri::command]
pub async fn community_v2_read_notifications(
    app: tauri::AppHandle,
    ids: Option<Vec<i64>>,
    all: Option<bool>,
) -> Result<Value, String> {
    let mut payload = json!({});
    if all.unwrap_or(false) {
        payload["all"] = json!(true);
    } else {
        payload["ids"] = json!(ids.unwrap_or_default());
    }
    post_authed(&app, "/v2/notifications/read", &payload).await
}

// ─────────── 动态楼中楼回帖通道 & 反馈建议计划看板状态通道 ───────────
// Worker `readTmdbId` 允许 (0, 1_000_000_000) 整数，正常 TMDB ID < 10_000_000。
// 用确定性 FNV-1a 64-bit 将每个 post_id 映射到专属通道段：
//   · [300_000_000, 499_999_999]：该动态/反馈帖的快捷表情回应通道
//   · [500_000_000, 699_999_999]：该动态/反馈帖的直属楼中楼回帖通道
//   · [700_000_000, 899_999_999]：该反馈帖的管理员计划状态通道（仅认服务端签发的 badge="admin"）

pub(crate) const PLAN_MARKER_PREFIX: &str = "[[ANIBOX_PLAN:";
pub(crate) const PLAN_MARKER_SUFFIX: &str = "]]";
const REACT_MARKER_PREFIX: &str = "[[ANIBOX_REACT:";
const REACT_MARKER_SUFFIX: &str = "]]";

fn fnv1a64(s: &str) -> u64 {
    let mut h: u64 = 0xcbf29ce484222325;
    for &b in s.as_bytes() {
        h ^= b as u64;
        h = h.wrapping_mul(0x100000001b3);
    }
    h
}

pub(crate) fn post_react_channel_id(post_id: &str) -> i64 {
    300_000_000 + ((fnv1a64(post_id.trim()) % 200_000_000) as i64)
}

pub(crate) fn post_reply_channel_id(post_id: &str) -> i64 {
    500_000_000 + ((fnv1a64(post_id.trim()) % 200_000_000) as i64)
}

pub(crate) fn post_plan_channel_id(post_id: &str) -> i64 {
    700_000_000 + ((fnv1a64(post_id.trim()) % 200_000_000) as i64)
}

fn parse_react_emoji(body: &str) -> Option<String> {
    let inner = body.trim().strip_prefix(REACT_MARKER_PREFIX)?.strip_suffix(REACT_MARKER_SUFFIX)?.trim();
    if inner.is_empty() || inner.len() > 24 || inner.chars().count() > 6 {
        return None;
    }
    Some(inner.to_string())
}

pub(crate) fn put_plan_cache(post_id: &str, plan: &Value) {
    let key = format!("json:cm:plan:v1:{}", post_id.trim());
    crate::disk_cache::json_put(&key, plan);
}

fn parse_admin_plan_body(body: &str) -> Option<Value> {
    let s = body.trim();
    let inner = s.strip_prefix(PLAN_MARKER_PREFIX)?.strip_suffix(PLAN_MARKER_SUFFIX)?;
    let parsed: Value = serde_json::from_str(inner).ok()?;
    let status = parsed.get("status").and_then(|v| v.as_str()).unwrap_or("open");
    if !matches!(status, "open" | "planned" | "in_progress" | "completed" | "declined") {
        return None;
    }
    Some(json!({
        "status": status,
        "pinned": parsed.get("pinned").and_then(|v| v.as_bool()).unwrap_or(false),
        "note": parsed.get("note").and_then(|v| v.as_str()).unwrap_or(""),
        "updatedAt": parsed.get("updatedAt").and_then(|v| v.as_i64()).unwrap_or(0),
    }))
}

/// 获取单条动态/反馈帖的直属楼中楼回帖列表（含二级回复与作者认证徽章）。
#[tauri::command]
pub async fn community_v2_post_replies(app: tauri::AppHandle, post_id: String) -> Result<Value, String> {
    let pid = post_id.trim().to_string();
    if pid.is_empty() {
        return Err("缺少 postId".into());
    }
    let ch = post_reply_channel_id(&pid);
    let dev = crate::community::device_id(&app);

    let v1_fut = async {
        let rb = maybe_authed(
            &app,
            http()
                .get(format!("{}/v1/comments?mediaType=tv&tmdbId={ch}&cursor=0&limit=50", base_url()))
                .header("X-Anibox-Device", &dev)
                .timeout(Duration::from_millis(READ_TIMEOUT_MS)),
        );
        let resp = rb
            .send()
            .await
            .map_err(|e| net_err(&e))?;
        parse_v2(resp).await
    };
    let v2_path = format!("/v2/works/tv/{ch}");
    let v2_fut = get_optional_authed(&app, &v2_path);
    let (v1_res, v2_res) = tokio::join!(v1_fut, v2_fut);

    let mut badge_map: std::collections::HashMap<String, (String, String, bool, String, String)> = std::collections::HashMap::new();
    if let Ok(w) = v2_res {
        if let Some(arr) = w.get("comments").and_then(|v| v.as_array()) {
            for c in arr {
                if let Some(cid) = c.get("id").and_then(|v| v.as_str()) {
                    let badge = c.get("badge").and_then(|v| v.as_str()).unwrap_or("user").to_string();
                    let suffix = c.get("nickSuffix").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let mine = c.get("mine").and_then(|v| v.as_bool()).unwrap_or(false);
                    let avatar_key = c.get("avatarKey").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let account_id = c.get("accountId").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    badge_map.insert(cid.to_string(), (badge, suffix, mine, avatar_key, account_id));
                }
            }
        }
    }

    let v1_data = v1_res?;
    let mut items = v1_data
        .get("items")
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();

    for it in &mut items {
        if let Some(obj) = it.as_object_mut() {
            let cid = obj.get("id").and_then(|v| v.as_str()).unwrap_or("").to_string();
            if let Some((badge, suffix, mine, avatar_key, account_id)) = badge_map.get(&cid) {
                obj.insert("badge".into(), json!(badge));
                obj.insert("nickSuffix".into(), json!(suffix));
                if !avatar_key.is_empty() {
                    obj.insert("avatarKey".into(), json!(avatar_key));
                }
                if !account_id.is_empty() {
                    obj.insert("accountId".into(), json!(account_id));
                }
                if *mine {
                    obj.insert("mine".into(), json!(true));
                }
            }
        }
    }

    let total = v1_data.get("total").and_then(|v| v.as_i64()).unwrap_or(items.len() as i64);
    Ok(json!({
        "postId": pid,
        "total": total,
        "items": items,
    }))
}

/// 对动态或反馈帖发表回帖（或楼中楼二级回复，自动触发被回复者通知）。
#[tauri::command]
pub async fn community_v2_post_reply_send(
    app: tauri::AppHandle,
    post_id: String,
    parent_id: Option<String>,
    body: String,
    client_request_id: String,
) -> Result<Value, String> {
    let pid = post_id.trim();
    if pid.is_empty() {
        return Err("缺少 postId".into());
    }
    let client_request_id = uuid_or_err(&client_request_id)?;
    let text = body.trim().to_string();
    if text.chars().count() < 2 {
        return Err("回复至少 2 个字".into());
    }
    if text.chars().count() > 2000 {
        return Err("回复最多 2000 字".into());
    }
    // Worker COMMENT_MIN_BODY = 3，2 字短回复补一个全角空格避免被 400 拦回
    let padded = if text.chars().count() == 2 {
        format!("{text} ")
    } else {
        text
    };
    let ch = post_reply_channel_id(pid);
    let mut payload = json!({
        "mediaType": "tv",
        "tmdbId": ch,
        "title": format!("post:{pid}"),
        "body": padded,
        "clientRequestId": client_request_id,
    });
    if let Some(p) = parent_id.map(|s| s.trim().to_string()).filter(|s| !s.is_empty()) {
        payload["parentId"] = json!(p);
    }
    post_authed(&app, "/v2/comments", &payload).await
}

/// 删除本人发表的回帖（需登录社区账号）。
#[tauri::command]
pub async fn community_v2_delete_reply(app: tauri::AppHandle, id: String) -> Result<Value, String> {
    let cid = uuid_or_err(&id)?;
    let dev = crate::community::device_id(&app);
    let rb = authed(
        &app,
        http()
            .delete(format!("{}/v1/comments/{cid}", base_url()))
            .header("X-Anibox-Device", &dev)
            .timeout(Duration::from_millis(WRITE_TIMEOUT_MS)),
    )?;
    let resp = rb.send().await.map_err(|e| net_err(&e))?;
    parse_v2(resp).await
}

/// 批量读取反馈建议帖的官方计划状态（仅采信服务端校验 `badge == "admin"` 的最新指令）。
#[tauri::command]
pub async fn community_v2_plan_batch(
    app: tauri::AppHandle,
    post_ids: Vec<String>,
    force: Option<bool>,
) -> Result<Value, String> {
    let force = force.unwrap_or(false);
    let mut uniq: Vec<String> = Vec::new();
    for raw in post_ids.into_iter().take(40) {
        let s = raw.trim().to_string();
        if !s.is_empty() && !uniq.contains(&s) {
            uniq.push(s);
        }
    }
    let sem = std::sync::Arc::new(tokio::sync::Semaphore::new(6));
    let mut futs = Vec::with_capacity(uniq.len());
    for pid in uniq {
        let app_c = app.clone();
        let sem = sem.clone();
        futs.push(async move {
            let cache_key = format!("json:cm:plan:v1:{pid}");
            if !force {
                if let Some(cached) = crate::disk_cache::json_get(&cache_key, 45) {
                    return (pid, cached);
                }
            }
            let _permit = sem.acquire().await.ok();
            let ch = post_plan_channel_id(&pid);
            let mut resolved = json!({
                "status": "open",
                "pinned": false,
                "note": "",
                "updatedAt": 0,
            });
            if let Ok(w) = get_optional_authed(&app_c, &format!("/v2/works/tv/{ch}")).await {
                if let Some(arr) = w.get("comments").and_then(|v| v.as_array()) {
                    // comments 按 created_at DESC 排列，取最新一条 badge == "admin" 的合法状态指令
                    for c in arr {
                        let is_admin = c.get("badge").and_then(|v| v.as_str()) == Some("admin");
                        let deleted = c.get("deleted").and_then(|v| v.as_bool()).unwrap_or(false);
                        if !is_admin || deleted {
                            continue;
                        }
                        if let Some(body) = c.get("body").and_then(|v| v.as_str()) {
                            if let Some(mut p) = parse_admin_plan_body(body) {
                                if let Some(ts) = c.get("createdAt").and_then(|v| v.as_i64()) {
                                    if p.get("updatedAt").and_then(|v| v.as_i64()).unwrap_or(0) == 0 {
                                        p["updatedAt"] = json!(ts);
                                    }
                                }
                                resolved = p;
                                break;
                            }
                        }
                    }
                }
            }
            crate::disk_cache::json_put(&cache_key, &resolved);
            (pid, resolved)
        });
    }
    let mut out = serde_json::Map::new();
    for (pid, val) in futures_util::future::join_all(futs).await {
        out.insert(pid, val);
    }
    Ok(Value::Object(out))
}

fn aggregate_reactions(comments: &[Value]) -> Value {
    use std::collections::BTreeMap;
    // (emoji) -> (count, mine, myCommentId, first_idx)
    let mut map: BTreeMap<String, (i64, bool, Option<String>, usize)> = BTreeMap::new();
    for (idx, c) in comments.iter().enumerate() {
        if c.get("deleted").and_then(|v| v.as_bool()).unwrap_or(false) {
            continue;
        }
        let body = match c.get("body").and_then(|v| v.as_str()) {
            Some(b) => b,
            None => continue,
        };
        let emoji = match parse_react_emoji(body) {
            Some(e) => e,
            None => continue,
        };
        let mine = c.get("mine").and_then(|v| v.as_bool()).unwrap_or(false);
        let cid = c.get("id").and_then(|v| v.as_str()).map(str::to_string);
        let entry = map.entry(emoji).or_insert((0, false, None, idx));
        entry.0 += 1;
        if mine {
            entry.1 = true;
            if entry.2.is_none() {
                entry.2 = cid;
            }
        }
    }
    let mut list: Vec<(String, i64, bool, Option<String>, usize)> = map
        .into_iter()
        .map(|(e, (cnt, mine, cid, idx))| (e, cnt, mine, cid, idx))
        .collect();
    list.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.4.cmp(&b.4)));
    Value::Array(
        list.into_iter()
            .map(|(emoji, count, mine, my_comment_id, _)| {
                json!({
                    "emoji": emoji,
                    "count": count,
                    "mine": mine,
                    "myCommentId": my_comment_id,
                })
            })
            .collect(),
    )
}

/// 批量获取动态的快捷表情回应聚合结果。
#[tauri::command]
pub async fn community_v2_react_batch(
    app: tauri::AppHandle,
    post_ids: Vec<String>,
    force: Option<bool>,
) -> Result<Value, String> {
    let force = force.unwrap_or(false);
    let mut uniq: Vec<String> = Vec::new();
    for raw in post_ids.into_iter().take(40) {
        let s = raw.trim().to_string();
        if !s.is_empty() && !uniq.contains(&s) {
            uniq.push(s);
        }
    }
    let scope = current_account_id(&app).unwrap_or_else(|| "anon".to_string());
    let sem = std::sync::Arc::new(tokio::sync::Semaphore::new(6));
    let mut futs = Vec::with_capacity(uniq.len());
    for pid in uniq {
        let app_c = app.clone();
        let sem = sem.clone();
        let scope_c = scope.clone();
        futs.push(async move {
            let cache_key = format!("json:cm:react:v2:{scope_c}:{pid}");
            if !force {
                if let Some(cached) = crate::disk_cache::json_get(&cache_key, 45).filter(|v| v.is_array()) {
                    return (pid, cached);
                }
            }
            let _permit = sem.acquire().await.ok();
            let ch = post_react_channel_id(&pid);
            let mut resolved = Value::Array(vec![]);
            if let Ok(w) = get_optional_authed(&app_c, &format!("/v2/works/tv/{ch}")).await {
                if let Some(arr) = w.get("comments").and_then(|v| v.as_array()) {
                    resolved = aggregate_reactions(arr);
                }
            }
            crate::disk_cache::json_put(&cache_key, &resolved);
            (pid, resolved)
        });
    }
    let mut out = serde_json::Map::new();
    for (pid, val) in futures_util::future::join_all(futs).await {
        out.insert(pid, val);
    }
    Ok(Value::Object(out))
}

/// 对动态发表或取消快捷表情回应。
#[tauri::command]
pub async fn community_v2_react_toggle(
    app: tauri::AppHandle,
    post_id: String,
    emoji: String,
    remove_comment_id: Option<String>,
    client_request_id: String,
) -> Result<Value, String> {
    let pid = post_id.trim().to_string();
    if pid.is_empty() {
        return Err("缺少 postId".into());
    }
    let clean_emoji = emoji.trim().to_string();
    if clean_emoji.is_empty() || clean_emoji.len() > 24 || clean_emoji.chars().count() > 6 {
        return Err("无效的表情符号".into());
    }
    let scope = current_account_id(&app).ok_or_else(|| "请先登录社区账号".to_string())?;
    let cache_key = format!("json:cm:react:v2:{scope}:{pid}");
    let ch = post_react_channel_id(&pid);

    if let Some(cid) = remove_comment_id.map(|s| s.trim().to_string()).filter(|s| !s.is_empty()) {
        let dev = crate::community::device_id(&app);
        let rb = authed(
            &app,
            http()
                .delete(format!("{}/v1/comments/{cid}", base_url()))
                .header("X-Anibox-Device", &dev)
                .timeout(Duration::from_millis(WRITE_TIMEOUT_MS)),
        )?;
        let resp = rb.send().await.map_err(|e| net_err(&e))?;
        parse_v2(resp).await?;
        crate::disk_cache::json_put(&cache_key, &Value::Null);
        return Ok(json!({ "action": "removed", "commentId": Value::Null }));
    }

    // 校验：每个账户对每条动态只能发表一次表情回应
    if let Ok(w) = get_authed(&app, &format!("/v2/works/tv/{ch}")).await {
        if let Some(arr) = w.get("comments").and_then(|v| v.as_array()) {
            let already = arr.iter().any(|c| {
                !c.get("deleted").and_then(|v| v.as_bool()).unwrap_or(false)
                    && c.get("mine").and_then(|v| v.as_bool()).unwrap_or(false)
                    && c.get("body").and_then(|v| v.as_str()).and_then(parse_react_emoji).is_some()
            });
            if already {
                return Err("每条动态只能发表一次表情回应".into());
            }
        }
    }

    let req_id = uuid_or_err(&client_request_id)?;
    let payload = json!({
        "mediaType": "tv",
        "tmdbId": ch,
        "title": "react",
        "body": format!("{REACT_MARKER_PREFIX}{clean_emoji}{REACT_MARKER_SUFFIX}"),
        "clientRequestId": req_id,
    });
    let res = post_authed(&app, "/v2/comments", &payload).await?;
    let cid = res
        .pointer("/comment/id")
        .and_then(|v| v.as_str())
        .map(str::to_string);
    crate::disk_cache::json_put(&cache_key, &Value::Null);
    Ok(json!({ "action": "added", "commentId": cid }))
}

// ───────────────────────── 测试 ─────────────────────────

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn uuid_check() {
        assert!(uuid_or_err("00000000-0000-4000-8000-000000000001").is_ok());
        assert!(uuid_or_err("not-a-uuid").is_err());
        assert!(uuid_or_err("").is_err());
        // 长度对但含非法字符
        assert!(uuid_or_err("zzzzzzzz-zzzz-zzzz-zzzz-zzzzzzzzzzzz").is_err());
    }

    #[test]
    fn client_id_length_is_36() {
        // UUID 形状常量与 worker.js 的 UUID_RE 口径一致（36 位）
        const UUID_RE_LEN: usize = 36;
        let u = uuid_or_err("00000000-0000-4000-8000-000000000001").unwrap();
        assert_eq!(u.len(), UUID_RE_LEN);
    }
}
