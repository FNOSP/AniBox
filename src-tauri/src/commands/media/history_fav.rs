//! 继续观看、观影记录/报告/进度上报、本地评分、播放记录删除与收藏命令。

use crate::{favorites, fnapi, fnos_progress, history, libmpv, metadata_override, AppState};
use serde_json::{json, Value};
use tauri::{AppHandle, Emitter, State};

/// 从 `play/list` 响应中提取可变条目数组：
/// `fnapi::FnClient::call` 已解包外层 `{code, data}`，因此正常返回直接就是 `Value::Array([...])`；
/// 同步兼容 `{data: [...]}` / `{list: [...]}` 包装形态，彻底修复原先只查 `v.get_mut("data")` 恒为 None 的死分支。
fn continue_list_mut(v: &mut Value) -> Option<&mut Vec<Value>> {
    if v.is_array() {
        return v.as_array_mut();
    }
    if v.get("data").map(|d| d.is_array()).unwrap_or(false) {
        return v.get_mut("data").and_then(|d| d.as_array_mut());
    }
    if v.get("list").map(|d| d.is_array()).unwrap_or(false) {
        return v.get_mut("list").and_then(|d| d.as_array_mut());
    }
    None
}

/// 补齐 `parentGuid`（camelCase 别名），供 `enrich_series_continue` 按季反查剧 guid。
fn normalize_continue_parent_guids(list: &mut [Value]) {
    for it in list.iter_mut() {
        let snake = it.get("parent_guid").and_then(|x| x.as_str()).unwrap_or("");
        let camel = it.get("parentGuid").and_then(|x| x.as_str()).unwrap_or("");
        if !snake.is_empty() && camel.is_empty() {
            it["parentGuid"] = json!(snake);
        }
    }
}

/// 将已富化出 `seriesGuid` 的集/季条目改写为剧级形态（`guid = 剧`、`type = "TV"`），
/// 同时在改写前把原始单集 guid 存入 `playGuid` 供卡片播放按钮直接续播。
/// 电影条目或未能解析出 `seriesGuid` 的条目保持原样不动。
fn rewrite_continue_to_series(list: &mut [Value]) {
    for it in list.iter_mut() {
        let t = it.get("type").and_then(|x| x.as_str()).unwrap_or("");
        if t == "Episode" || t == "Season" {
            let series = it
                .get("seriesGuid")
                .and_then(|x| x.as_str())
                .unwrap_or("")
                .to_string();
            if !series.is_empty() {
                let original = it
                    .get("guid")
                    .and_then(|x| x.as_str())
                    .unwrap_or("")
                    .to_string();
                let has_play_guid = it
                    .get("playGuid")
                    .and_then(|x| x.as_str())
                    .map(|s| !s.is_empty())
                    .unwrap_or(false);
                if !original.is_empty() && !has_play_guid {
                    it["playGuid"] = json!(original);
                }
                it["guid"] = json!(series);
                it["type"] = json!("TV");
            }
        }
    }
}

/// 继续观看：GET /v/api/v1/play/list（实测为 snake_case 字段，前端读取时双格式兼容）
#[tauri::command]
pub async fn get_continue_watching(state: State<'_, AppState>) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    if !crate::commands::auth::has_fnos_session(&cfg.server, &cfg.token) {
        return Ok(json!([]));
    }
    let client = fnapi::new_client();
    let mut v = match client
        .call(&cfg.server, "/v/api/v1/play/list", "GET", &cfg.token, None)
        .await
    {
        Ok(v) => v,
        Err(e) => {
            libmpv::trace(&format!("[continue] 拉取 play/list 失败: {e}"));
            return Err(e);
        }
    };
    if let Some(list) = continue_list_mut(&mut v) {
        normalize_continue_parent_guids(list);
        // 仅补 seriesGuid / seriesPoster / tmdbId / bgmId，绝不覆盖单集 16:9 横版 poster
        crate::history::enrich_series_continue(list, &cfg.server, &cfg.token).await;
        rewrite_continue_to_series(list);
        return Ok(Value::Array(std::mem::take(list)));
    }
    if v.is_null() {
        return Ok(json!([]));
    }
    Ok(v)
}

/// [lc-1615] 观影记录：飞牛 play/list ∪ 本机播放历史（history.rs）。
/// 合并规则见 history::merge（同 guid 取更新的那条；飞牛条目无时间戳时以本机时间为准）；
/// 剧集条目再做「季→剧 guid + 竖版海报」富化（缓存优先、并发受限）。
/// 飞牛拉取失败不整体报错：本机记录照常返回，前端据 fnosOk/fnosError 给出提示。
#[tauri::command]
pub async fn get_watch_history(app: AppHandle, state: State<'_, AppState>) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let local = history::load(&app);
    // [lc-1669] 老用户迁移：把旧 history.json 的播放记录回填到日级台账（热力图数据源）。
    // 幂等：只补 `tracked=false` 的旧天，新口径天不会被覆盖。
    history::migrate_days_from_history(&app, &local);
    // [lc-1670] 旧 Electron 版 localStorage 里的热力图台账（fntv_wh_daycount_v1）也补进来
    history::migrate_legacy_electron_days(&app);
    let mut fnos: Option<Value> = None;
    let mut fnos_error = String::new();
    if cfg.token.is_empty() {
        fnos_error = "未登录".into();
    } else {
        let client = fnapi::new_client();
        match client
            .call(&cfg.server, "/v/api/v1/play/list", "GET", &cfg.token, None)
            .await
        {
            Ok(v) => fnos = Some(v),
            Err(e) => {
                libmpv::trace(&format!("[lc-1615] play/list 拉取失败（仅返回本机记录）: {e}"));
                fnos_error = e;
            }
        }
    }
    let mut items = history::merge(fnos.as_ref(), local);
    // [lc-1667] 观影记录口径：无封面的个人视频默认不计算；[lc-1747] 在线源（webrs）恢复，不再按 source 过滤。
    // 在「富化 / 聚合」之前过滤 —— 省掉这些条目无谓的网络富化。
    items.retain(|it| {
        let s = |k: &str| it.get(k).and_then(|x| x.as_str()).unwrap_or("");
        history::visible_in_history(s("type"), s("poster"))
    });
    history::enrich_series(&mut items, &cfg.server, &cfg.token).await;
    // [lc-1616] 富化（拿到剧 guid）之后再按**作品**聚合：同一部剧只出一张卡。
    let mut items = history::aggregate_by_series(&items);
    // [lc-1728] 本地手动元数据覆盖在观影记录「作品卡」上也生效（标题/海报/评分/年份）。
    // 此前只在 item/list、item/detail 等链路应用，观影记录行永远显示飞牛原始标题 ——
    // 用户在弹窗里选定的元数据"看起来没反应"。
    metadata_override::apply_to_items(&app, &mut items);
    // 把用户自己的评分/评语（ratings.json）贴到作品上，前端浮层可零额外往返直接显示。
    let ratings = history::load_ratings(&app);
    for it in items.iter_mut() {
        if let Some(k) = it.get("guid").and_then(|x| x.as_str()) {
            if let Some(r) = ratings.get(k) {
                it["myRating"] = json!(r.score);
                it["myReview"] = json!(r.review);
            }
        }
    }
    // [lc-1668] 热力图数据：来自**日级台账**（播放过就算，同一部剧一天只算一次），
    // 与「作品清单」的过滤口径解耦 —— 个人视频即便因无封面不进列表，播放活动仍计入日历。
    let heat = history::heat_days(&history::load_days(&app));
    Ok(json!({
        "items": items,
        "fnosOk": fnos.is_some(),
        "fnosError": fnos_error,
        "heat": heat,
    }))
}

/// [lc-1616] 取某作品「我的评分/评语」（键 = 作品 guid；无则 null）。
#[tauri::command]
pub fn get_my_rating(app: AppHandle, key: String) -> Option<history::MyRating> {
    history::get_rating(&app, &key)
}

/// [lc-1631] 年度报告数据源：本机播放记录（事件级）+ 日级台账，**不触网**（秒开）。
/// 前端据 years 渲染年份下拉；events 算月度节奏/观影时刻/连续天数/TOP；days 兜底活跃天数。
/// 飞牛侧的作品级事实（看过哪些、进度）由前端复用 get_watch_history 的 items，不在此重复拉取。
#[tauri::command]
pub fn get_watch_report(app: AppHandle) -> Value {
    history::report_data(&app)
}

/// [lc-1631] 播放结束回填真实观看时长/进度/看完状态到对应记录（guid 由 history-recorded
/// 事件告知前端）。起播时这些量不存在，只能事后补；拿不到（播放器崩溃等）就保持 0，
/// 报告侧按「进度 × 总时长」折算，绝不编造。
#[tauri::command]
pub fn record_watch_session(app: AppHandle, guid: String, watched_ms: u64, progress: f64, finished: bool) {
    history::backfill_session(&app, &guid, watched_ms, progress, finished);
}

/// [progress] 播放中的进度上报（前端每 10s 一次 + 起播/暂停/切集/退出时立即一次）。
///
/// 两条链路一起走：
///   ① 本地：只更新**已存在**的那条记录（起播时由 [`play_item`] 写入），按剧级去重，绝不新增；
///   ② 飞牛：`POST /v/api/v1/play/record` —— 首页「继续观看」读的是服务端 `play/list`，
///      不回传这里就永远不会有进度/卡片（旧项目 Fntv-Plus 同链路）。
///
/// `guid` = 本地历史记录键（`history-recorded` 给的那条，整季自动切集时保持不变）；
/// `item_guid` = **当前正在播的那一集**（前端从 mpv `filename` 解析，切集后会变）；
/// 在线源（`webrs:`）不回传飞牛。
#[tauri::command]
pub async fn report_watch_progress(
    app: AppHandle,
    state: State<'_, AppState>,
    guid: String,
    item_guid: Option<String>,
    position_ms: u64,
    duration_ms: u64,
) -> Result<bool, String> {
    let local = history::update_progress(&app, &guid, position_ms, duration_ms);

    let cfg = state.config.read().await.clone();
    let item = item_guid
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(guid.as_str())
        .to_string();
    if !item.starts_with("webrs:") && !cfg.token.is_empty() && position_ms > 0 && duration_ms > 0 {
        match fnos_progress::report(
            &cfg,
            &item,
            position_ms as f64 / 1000.0,
            duration_ms as f64 / 1000.0,
        )
        .await
        {
            Ok(()) => {
                // 首页「继续观看」刷新信号（前端防抖后重新拉 play/list）。
                let _ = app.emit(
                    "watch-progress",
                    json!({
                        "guid": guid,
                        "itemGuid": item,
                        "positionMs": position_ms,
                        "durationMs": duration_ms,
                        // [speed] 当前播放速度（本地跟踪器；仅用于前端展示/调试，
                        // 飞牛 play/record 无速率字段，不随远程回传）。
                        "speed": fnos_progress::current_speed(),
                    }),
                );
            }
            Err(e) => libmpv::trace(&format!("[progress] 飞牛 play/record 失败: {e}")),
        }
    }
    Ok(local)
}

/// [lc-1616] 写某作品「我的评分/评语」：score 夹到 0..=5；score=0 且评语空 = 清除。
/// 只落本机 `app_data_dir/ratings.json`，**不**触碰任何第三方（BGM 同步由前端按需另调）。
#[tauri::command]
pub fn set_my_rating(app: AppHandle, key: String, score: u8, review: String) -> Result<Value, String> {
    history::set_rating(&app, &key, score, review);
    Ok(json!({ "ok": true }))
}

/// 从「继续观看」中移除：删除服务端播放记录（`DELETE /v/api/v1/play/record`）。
#[tauri::command]
pub async fn delete_play_record(state: State<'_, AppState>, guid: String) -> Result<Value, String> {
    let guid = guid.trim().to_string();
    if guid.is_empty() {
        return Err("缺少 item_guid".into());
    }
    let cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录".into());
    }
    let client = fnapi::new_client();
    client
        .call(
            &cfg.server,
            "/v/api/v1/play/record",
            "DELETE",
            &cfg.token,
            Some(json!({ "item_guid": guid })),
        )
        .await
}

/// 收藏列表：本地收藏 ∪ 飞牛 `POST /v/api/v1/favorite/list`（响应 {total,list} 同 item/list）。
/// [lc-1651] 本机 NAS 的 `item/favorite` 路由未实现（返回 Not Implemented），收藏由客户端
/// `favorites.rs` 落盘；这里把两边合并、本地在前（按加入时间倒序），飞牛哪天支持了自动带上。
#[tauri::command]
pub async fn get_favorites(
    app: AppHandle,
    state: State<'_, AppState>,
    page: Option<i64>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let remote = if !crate::commands::auth::has_fnos_session(&cfg.server, &cfg.token) {
        None
    } else {
        let client = fnapi::new_client();
        client
            .call(
                &cfg.server,
                "/v/api/v1/favorite/list",
                "POST",
                &cfg.token,
                Some(json!({
                    "tags": { "type": [] },
                    "sort_type": "DESC",
                    "sort_column": "create_time",
                    "exclude_grouped_video": 1,
                    "page": page.unwrap_or(1),
                    "page_size": 60
                })),
            )
            .await
            .ok()
    };
    let local = favorites::list(&app);
    // 飞牛服务端 favorite/list 返回的是权威完整条目（含正确的竖版海报、评分、年份等）；
    // 同 guid 命中时优先用服务端条目覆盖本地简化快照（避免「继续观看」横图盖掉竖版海报），
    // 同时保留本地加入顺序。
    let mut remote_map: std::collections::HashMap<String, Value> = std::collections::HashMap::new();
    let mut remote_order: Vec<String> = Vec::new();
    if let Some(data) = remote {
        if let Some(arr) = data.get("list").and_then(|x| x.as_array()) {
            for it in arr {
                let g = it.get("guid").and_then(|x| x.as_str()).unwrap_or("").trim();
                if g.is_empty() {
                    continue;
                }
                if !remote_map.contains_key(g) {
                    remote_order.push(g.to_string());
                    remote_map.insert(g.to_string(), it.clone());
                }
            }
        }
    }
    let mut seen: std::collections::HashSet<String> = std::collections::HashSet::new();
    let mut list: Vec<Value> = Vec::new();
    for it in local {
        let g = it.get("guid").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
        if g.is_empty() || !seen.insert(g.clone()) {
            continue;
        }
        if let Some(auth_it) = remote_map.remove(&g) {
            list.push(auth_it);
        } else {
            list.push(it);
        }
    }
    for g in remote_order {
        if seen.insert(g.clone()) {
            if let Some(auth_it) = remote_map.remove(&g) {
                list.push(auth_it);
            }
        }
    }
    // [lc-1744] 收藏列表里的每一条**本来就是已收藏**：显式打上 `is_favorite: 1`。
    // 前端海报卡此前只靠逐卡 `favorite_get(guid)` 判定，收藏页一旦回查失败 / 键不一致，
    // 心形就会被刷成空心（用户报的「收藏页红心没点亮」）。列表标记作为权威信号，
    // 卡片据此直接点亮，不再依赖逐卡回查。
    for it in list.iter_mut() {
        if let Some(obj) = it.as_object_mut() {
            obj.insert("is_favorite".into(), json!(1));
        }
    }
    let mut out = json!({ "total": list.len(), "list": list });
    // [lc-1720] 收藏卡片同样吃本地元数据覆盖
    metadata_override::apply_response_list(&app, &mut out);
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn continue_list_mut_handles_array_data_and_list_shapes() {
        // 真实 fnapi::call 解包后的数组形态（此前 v.get_mut("data") 对此形态恒返回 None）
        let mut arr = json!([{ "guid": "ep1", "parent_guid": "s1" }]);
        let got = continue_list_mut(&mut arr).expect("数组形态必须命中");
        assert_eq!(got.len(), 1);

        let mut wrapped_data = json!({ "data": [{ "guid": "ep2" }] });
        assert_eq!(continue_list_mut(&mut wrapped_data).unwrap().len(), 1);

        let mut wrapped_list = json!({ "list": [{ "guid": "ep3" }] });
        assert_eq!(continue_list_mut(&mut wrapped_list).unwrap().len(), 1);

        let mut null_val = Value::Null;
        assert!(continue_list_mut(&mut null_val).is_none());
    }

    #[test]
    fn normalize_and_rewrite_continue_preserves_play_guid_and_movie() {
        let mut items = vec![
            json!({
                "guid": "ep-001",
                "parent_guid": "season-001",
                "seriesGuid": "tv-001",
                "type": "Episode",
                "poster": "/wide-still.webp"
            }),
            json!({
                "guid": "ep-no-series",
                "parent_guid": "season-002",
                "type": "Episode",
                "poster": "/wide-still-2.webp"
            }),
            json!({
                "guid": "movie-001",
                "type": "Movie",
                "poster": "/movie.webp"
            }),
        ];
        normalize_continue_parent_guids(&mut items);
        assert_eq!(items[0]["parentGuid"], json!("season-001"));
        assert_eq!(items[1]["parentGuid"], json!("season-002"));

        rewrite_continue_to_series(&mut items);
        // 有 seriesGuid 的剧集：guid 变剧级、原集 guid 进 playGuid、type=TV、横图不动
        assert_eq!(items[0]["guid"], json!("tv-001"));
        assert_eq!(items[0]["playGuid"], json!("ep-001"));
        assert_eq!(items[0]["type"], json!("TV"));
        assert_eq!(items[0]["poster"], json!("/wide-still.webp"));
        // 未解析出 seriesGuid 的剧集：保持原样不破坏
        assert_eq!(items[1]["guid"], json!("ep-no-series"));
        assert_eq!(items[1]["type"], json!("Episode"));
        // 电影条目：保持原样
        assert_eq!(items[2]["guid"], json!("movie-001"));
        assert_eq!(items[2]["type"], json!("Movie"));
    }
}
