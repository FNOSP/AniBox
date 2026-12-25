//! 媒体库列表、分页浏览、筛选维度、作品库匹配、全局聚合搜索与首页轮播命令。

use crate::{cloud_as_fn, emby_as_fn, fnapi, libmatch, metadata_override, AppState};
use serde_json::{json, Value};
use tauri::{AppHandle, State};

// ───────────────────────── 媒体库 / 条目 ─────────────────────────

#[tauri::command]
pub async fn get_media_libs(state: State<'_, AppState>) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    let fnos = if !crate::commands::auth::has_fnos_session(&cfg.server, &cfg.token) {
        // [lc-2614] 未登录飞牛但接了 Emby：仍要能列出媒体库，不能因为飞牛侧失败整条空掉。
        Err("未登录飞牛".to_string())
    } else {
        client
            .call(&cfg.server, "/v/api/v1/mediadb/list", "GET", &cfg.token, None)
            .await
    };
    /* [lc-2597] 网盘库追进同一份列表。
       用户要求「媒体库显示和下面具体的媒体库卡片样式全部都和飞牛那样的」——
       唯一能做到「卡片样式一模一样」的方式就是**真的放进同一个数组**：
       首页媒体库条、库页、库横排全部走既有渲染，零分支。
       失败/没有网盘时保持原样返回（不因为网盘侧异常把飞牛库一起拖垮）。 */
    let mut v = match fnos {
        Ok(v) => v,
        Err(e) => {
            /* [lc-2614] 飞牛侧不可用（未登录 / 会话失效 / NAS 不通）时：
               **只要还有媒体服务器（或网盘）能出库，就返回它们的库**，
               而不是把错误抛给前端把整个首页打成错误态。
               用户报障「登录了 emby 但没有变成媒体库在首页展示」里就有一半是这个：
               仅靠 Emby 时 get_media_libs 直接 reject，首页一个字都不显示。

               一个来源都没有 → 原样把飞牛的错误抛上去（这才是真的没内容可看）。 */
            let mut only: Vec<Value> = Vec::new();
            only.extend(emby_as_fn::libs_as_json().await);
            only.extend(cloud_as_fn::libs_as_json());
            if only.is_empty() {
                return Err(e);
            }
            crate::libmpv::trace(&format!(
                "[lc-2614] 飞牛 mediadb/list 失败（{e}），仅返回媒体服务器/网盘库 {} 个",
                only.len()
            ));
            Value::Array(only)
        }
    };
    append_cloud_libs(&mut v);
    // [lc-2614] Emby/Jellyfin 库（与网盘库一样并进同一数组，前端零分支）
    append_emby_libs(&mut v).await;
    Ok(v)
}

/// [lc-2614] 把媒体服务器库追加到同一份库数组里（与 `append_cloud_libs` 同形状、同兜错）。
async fn append_emby_libs(v: &mut Value) {
    let libs = emby_as_fn::libs_as_json().await;
    /* [lc-2615] 无条件留痕：这里为空就意味着首页媒体库条不会有媒体服务器卡，
       而线上排查只能看到「首页什么都没有」。日志里必须能区分三种情况 ——
       ① 没配账号；② 配了但连不上（libs_as_json 内部已单独打点）；③ 算出来了但没并进响应。 */
    crate::libmpv::trace(&format!(
        "[lc-2615] append_emby_libs: 算出 {} 个库；响应形状 {}",
        libs.len(),
        match v {
            Value::Array(_) => "数组",
            Value::Null => "null",
            _ => "对象",
        }
    ));
    if libs.is_empty() {
        return;
    }
    merge_libs(v, libs, "emby_as_fn");
}

/// 把一批库条目并进「库数组」形态的响应（含 `null` / `{data:[]}` / `{list:[]}` 三种兜底）。
///
/// [lc-2614] 从 `append_cloud_libs` 里抽出 —— 网盘与媒体服务器走**同一套**合并逻辑，
/// 形状判定只维护一处（上一版 `cloud_as_fn` 就因为形状判定漏了 `Null` 而静默丢失）。
pub(crate) fn merge_libs(v: &mut Value, libs: Vec<Value>, who: &str) {
    if libs.is_empty() {
        return;
    }
    if v.is_null() {
        *v = Value::Array(libs);
        return;
    }
    let target = if v.get("data").map(|d| d.is_array()).unwrap_or(false) {
        v.get_mut("data")
    } else if v.get("list").map(|d| d.is_array()).unwrap_or(false) {
        v.get_mut("list")
    } else if v.is_array() {
        Some(v)
    } else {
        None
    };
    match target.and_then(|t| t.as_array_mut()) {
        Some(arr) => arr.extend(libs),
        None => {
            crate::libmpv::trace(&format!(
                "[{who}] mediadb/list 响应形状意外，{} 个库未能并入",
                libs.len()
            ));
        }
    }
}

/// 把网盘库追加到飞牛 `mediadb/list` 的响应里。
///
/// `mediadb/list` 的 `data` 直接是库数组（`get_media_libs` 前端按 `Lib[]` 消费），
/// 但个别版本会包成 `{list:[...]}` —— 两种形态都处理（判定见 `merge_libs`）。
fn append_cloud_libs(v: &mut Value) {
    // [lc-2600] 形态判定要覆盖全部可能（`Null` / `{data}` / `{list}` / 数组本身）——
    // 上一版 `else { None }` 会让库静默丢失，表现就是「首页媒体库那一栏没有网盘库」。
    merge_libs(v, cloud_as_fn::libs_as_json(), "cloud_as_fn");
}

/// [lc-1727] item/list 单页条数：默认 60（历史值），上限 200。
/// 前端「滚动加载更多」逐页取；这里只做区间收敛，避免误传 0/负数/巨大值把 NAS 拖死。
const ITEM_LIST_PAGE_SIZE: i64 = 60;
const ITEM_LIST_PAGE_SIZE_MAX: i64 = 200;

/// [lc-1727] 单页条数收敛：缺省/非法 → 60；正数 → 夹到 [1, 200]。
pub(crate) fn item_list_page_size(raw: Option<i64>) -> i64 {
    match raw {
        Some(n) if n > 0 => n.min(ITEM_LIST_PAGE_SIZE_MAX),
        _ => ITEM_LIST_PAGE_SIZE,
    }
}

/// [lc-1727] 分页终止判定（纯函数，前端 `shouldLoadMore` 同口径）：
/// - `loaded`：已累计的条目数（含本页）
/// - `total`：服务端返回的总数（None/0 = 未知）
/// - `page_size`：每页条数
///
/// 返回 true = 还应继续翻页。规则：
/// 1. total 已知（>0）且 loaded 已达标 → 停；
/// 2. 本页不足一页（loaded 不是 page_size 的整数倍）→ 停（最后一页）；
/// 3. 其余继续。
/// 空页（本页 0 条）由调用方直接判停 —— loaded 不变时这里无法区分「空页」与「整页」。
pub(crate) fn should_load_more(loaded: usize, total: Option<i64>, page_size: usize) -> bool {
    if page_size == 0 {
        return false;
    }
    if let Some(t) = total {
        if t > 0 && loaded as i64 >= t {
            return false;
        }
    }
    loaded % page_size == 0
}

/// 条目分页查询（形状经测试 NAS 实测 + FlyNarwhal 源码互证）：
/// - 库根浏览：只传 ancestor_guid（parent_guid 传库 guid 服务端返回 0 条）；
///   实测同库白名单 151 条 vs 无过滤 2635 条剧集混排 —— Episode 全靠白名单滤掉，
///   tags.type 白名单不含 Season/Episode（对齐 FlyNarwhal libraryBrowseValues）。
/// - 文件夹钻取（未识别 Directory/fv_*）：只传 parent_guid，exclude_grouped_video=0
///   （FlyNarwhal 注释：钻取带 1 会让原始视频文件夹返回空），sort_title ASC 对齐网页。
/// - [lc-1727] 分页：`page`（1 起）+ `page_size`（默认 60，可传参，上限 200）。
///   响应里的 `total` 是**服务端总数**（不受本页条数限制），前端据此判断是否还有下一页。
#[tauri::command]
pub async fn get_items(
    app: AppHandle,
    state: State<'_, AppState>,
    ancestor_guid: Option<String>,
    parent_guid: Option<String>,
    page: Option<i64>,
    page_size: Option<i64>,
    filters: Option<Value>,
    sort_column: Option<String>,
    sort_type: Option<String>,
) -> Result<Value, String> {
    // [lc-1805c] 服务端排序白名单（真 NAS 实测四列全支持；钻取分支不受影响仍用 sort_title）
    const SORT_COLS: [&str; 4] = ["create_time", "release_date", "sort_title", "vote_average"];
    let sort_column = sort_column
        .and_then(|c| SORT_COLS.iter().find(|x| **x == c.as_str()).map(|x| x.to_string()))
        .unwrap_or_else(|| "create_time".to_string());
    let sort_type = if sort_type.as_deref() == Some("ASC") { "ASC" } else { "DESC" };
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    let browse_types = json!(["Movie", "TV", "Directory", "Video", "LiveChannel"]);
    let page = page.unwrap_or(1).max(1);
    let page_size = item_list_page_size(page_size);
    /* [lc-2597] 网盘库分流：`fncloud:lib:<provider>` 走本地索引，不请求 NAS。
       返回形状与飞牛 `item/list` 解包后的 `{list,total}` 完全一致 ——
       `LibView` / `fetchLibPage` 一行不用改。
       放在最前面：网盘库的 guid 不可能命中任何飞牛逻辑，早退也少一次无效请求。 */
    if let Some(ancestor) = ancestor_guid.as_deref() {
        if cloud_as_fn::is_lib_guid(ancestor) {
            return Ok(cloud_as_fn::items_as_json(ancestor, page, page_size)
                .unwrap_or_else(|| json!({ "list": [], "total": 0 })));
        }
        /* [lc-2614] 媒体服务器库同理：`fnemby:lib:<account>:<view>` 走 Emby API。
           返回形状与飞牛 `item/list` 解包后的 `{list,total}` 一致 —— LibView 零改动。 */
        if let Some(emby_as_fn::EmbyGuid::Lib { account, view_id }) = emby_as_fn::parse(ancestor) {
            return Ok(emby_as_fn::items_as_json(&account, &view_id, page, page_size)
                .await
                .unwrap_or_else(|| json!({ "list": [], "total": 0 })));
        }
    }
    /* [lc-2614] 防御闸门：网盘/媒体服务器的 guid 绝不能落到飞牛 `item/list`。
       当前 UI 只在 `type === "Directory"` 时下钻，而这两类来源给卡片的是 TV/Movie
       （不是 Directory），所以正常路径到不了这里。但一旦将来有人补了「按文件夹浏览」
       或外部入口直接把某个 `fn*:` guid 当 parent 传进来，飞牛会拿一个不存在的
       ancestor/parent 回一堆看不懂的错误 —— 不如在这里明确说清。
       （`fncloud:` 的 items_as_json 只接受库 guid，同理不支持目录下钻。） */
    if let Some(parent) = parent_guid.as_deref() {
        if cloud_as_fn::parse(parent).is_some() || emby_as_fn::parse(parent).is_some() {
            crate::libmpv::trace(&format!(
                "[lc-2614] 拒绝把网盘/媒体服务器 guid 当飞牛 parent 下钻: {parent}"
            ));
            return Ok(json!({ "list": [], "total": 0 }));
        }
    }
    // [lc-1805] 根层筛选维度透传（飞鲸口径；钻取分支不带）。
    // [lc-1805f] 白名单加 "type"：库页「影视类型」行选中即整体替换默认类型集
    // （飞鲸 _buildTags：types 默认全量，影视类型选中 → types=[value]）。
    let mut root_tags = json!({ "type": browse_types });
    if let Some(f) = &filters {
        if let (Some(dst), Some(src)) = (root_tags.as_object_mut(), f.as_object()) {
            for k in [
                "type", "genres", "resolution", "color_range", "audio_type", "locate",
                "decade", "recognition_status", "watched",
            ] {
                if let Some(v) = src.get(k) {
                    if !v.is_null() {
                        dst.insert(k.to_string(), v.clone());
                    }
                }
            }
        }
    }
    let body = if let Some(parent) = parent_guid {
        json!({
            "parent_guid": parent,
            "exclude_grouped_video": 0,
            "sort_type": "ASC",
            "sort_column": "sort_title",
            "page_size": page_size,
            "page": page,
            "tags": { "type": browse_types }
        })
    } else {
        json!({
            "ancestor_guid": ancestor_guid,
            "exclude_grouped_video": 1,
            "sort_type": sort_type,
            "sort_column": sort_column,
            "page_size": page_size,
            "page": page,
            "tags": root_tags
        })
    };
    let mut v = client
        .call(&cfg.server, "/v/api/v1/item/list", "POST", &cfg.token, Some(body))
        .await?;
    // [lc-1720] 本地手动元数据覆盖（只读叠加，不写飞牛）
    metadata_override::apply_response_list(&app, &mut v);
    Ok(v)
}

/// 媒体统计：GET /v/api/v1/mediadb/sum —— 一个接口给全所有计数
/// （库 guid→数量、favorite、movie/tv/live/video 分类数、total）
#[tauri::command]
pub async fn get_media_sum(state: State<'_, AppState>) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    if !crate::commands::auth::has_fnos_session(&cfg.server, &cfg.token) {
        return Ok(json!({}));
    }
    let client = fnapi::new_client();
    client
        .call(&cfg.server, "/v/api/v1/mediadb/sum", "GET", &cfg.token, None)
        .await
}

/// [lc-1805] 媒体库筛选维度（照抄飞鲸影视 tag 三接口，动态选项 + label 映射）：
///   GET /v/api/v1/tag/genres?lan=zh-CN      → [{id, value}]（类型，选中传 tags.genres = id）
///   GET /v/api/v1/tag/list?ancestor_guid=&is_favorite=0 → 各维度该范围内实际可用值
///   GET /v/api/v1/tag/iso3166?lan=zh-CN      → [{key, value}]（国家码 → 名）
/// audio/decade/recognition 的中文 label 在此映射好，前端直显；value 保原始串。
#[tauri::command]
pub async fn mdb_tags_get(
    state: State<'_, AppState>,
    ancestor_guid: Option<String>,
    tag_type: Option<String>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    let ag = ancestor_guid.filter(|s| !s.trim().is_empty()).unwrap_or_default();

    let q = [("lan", "zh-CN".to_string())];
    // [lc-1805f] tag/list 按库范围拉（飞鲸口径：ancestor_guid + is_favorite=0）——
    // 探针实测各库 genres 不同（TV 库含 90001/90002、Mix 库含 18），
    // 全局拉会把别的库的维度混进来。直播分类页无库 guid，飞鲸用 type=LiveChannel
    // 收窄维度（只出直播类型 chips）；call_get_query 的 query 参与排序签名，可任意带参。
    let mut lq = vec![("is_favorite", "0".to_string()), ("lan", "zh-CN".to_string())];
    if !ag.is_empty() {
        lq.push(("ancestor_guid", ag));
    }
    if let Some(t) = tag_type.filter(|s| !s.trim().is_empty()) {
        lq.push(("type", t));
    }
    let list_fut = client.call_get_query(&cfg.server, "/v/api/v1/tag/list", &cfg.token, &lq);
    let genres_fut = client.call_get_query(&cfg.server, "/v/api/v1/tag/genres", &cfg.token, &q);
    let iso_fut = client.call_get_query(&cfg.server, "/v/api/v1/tag/iso3166", &cfg.token, &q);
    let (list, genres, iso) = tokio::join!(list_fut, genres_fut, iso_fut);

    let audio_label = |v: &str| -> String {
        match v {
            "DolbySurround" => "杜比环绕".into(),
            "DolbyAtmos" => "杜比全景声".into(),
            "Stereo" => "立体声".into(),
            "Others" => "其他".into(),
            x => x.to_string(),
        }
    };
    let decade_label = |v: &str| -> String {
        match v {
            "Recent" => "今年".into(),
            "Others" => "其他".into(),
            x if x.ends_with('s') => format!("{}年代", &x[..x.len() - 1]),
            x => x.to_string(),
        }
    };
    let rec_label = |v: i64| -> String {
        match v {
            1 => "未匹配".into(),
            2 => "已匹配".into(),
            3 => "NFO匹配".into(),
            x => x.to_string(),
        }
    };

    let empty = serde_json::Map::new();
    let tl = list.as_ref().map(|v| v.as_object().unwrap_or(&empty)).map(|m| m.clone()).unwrap_or_default();
    let arr = |m: &serde_json::Map<String, Value>, k: &str| -> Vec<Value> {
        m.get(k).and_then(|x| x.as_array()).cloned().unwrap_or_default()
    };
    let mut audio: Vec<Value> = arr(&tl, "audio_type")
        .iter()
        .map(|v| {
            let raw = v.as_str().unwrap_or("");
            json!({ "label": audio_label(raw), "value": raw })
        })
        .collect();
    audio.insert(0, json!({ "label": "全部", "value": null }));
    let mut decades: Vec<Value> = arr(&tl, "decades")
        .iter()
        .map(|v| {
            let raw = v.as_str().unwrap_or("");
            json!({ "label": decade_label(raw), "value": raw })
        })
        .collect();
    decades.insert(0, json!({ "label": "全部", "value": null }));
    let mut rec: Vec<Value> = arr(&tl, "recognition_status")
        .iter()
        .map(|v| {
            let raw = v.as_i64().unwrap_or(0);
            json!({ "label": rec_label(raw), "value": raw.to_string() })
        })
        .collect();
    rec.insert(0, json!({ "label": "全部", "value": null }));

    // [lc-1805f] 类型行：按 tag/list.genres 的 **id 顺序**（= 飞牛原生 chips 顺序）取
    // tag/genres 中文表名。**同名不去重**（一比一飞鲸 `_buildFilterGroups`：同名多 id
    // 各自出 chip、各用各的 id 过滤）——探针实测服务端 genres 按 id 精确匹配、同名 id
    // 不互通（「科幻奇幻」id9 剧集 25 部 / id90001 剧集 72 部），此前「去重取首 id」
    // 在剧集页永远用电影侧 id（18 → 剧集 0 部），表现为剧集筛选漏结果/空结果。
    let genre_zh: std::collections::HashMap<i64, String> = genres
        .as_ref()
        .ok()
        .and_then(|v| v.as_array().cloned())
        .unwrap_or_default()
        .iter()
        .filter_map(|g| {
            let id = g.get("id").and_then(|x| x.as_i64())?;
            let name = g.get("value").and_then(|x| x.as_str())?.to_string();
            Some((id, name))
        })
        .collect();
    let list_genre_ids: Vec<i64> = tl
        .get("genres")
        .and_then(|x| x.as_array())
        .map(|a| a.iter().filter_map(|x| x.as_i64()).collect())
        .unwrap_or_default();
    let genres_out: Vec<Value> = list_genre_ids
        .iter()
        .filter_map(|id| {
            let name = genre_zh.get(id)?;
            Some(json!({ "label": name, "value": *id }))
        })
        .collect();
    let mut genres_out = genres_out;
    genres_out.insert(0, json!({ "label": "全部", "value": null }));

    let iso_map: std::collections::HashMap<String, String> = iso
        .as_ref()
        .ok()
        .and_then(|v| v.as_array().cloned())
        .unwrap_or_default()
        .iter()
        .filter_map(|e| {
            let k = e.get("key").and_then(|x| x.as_str())?.to_string();
            let v = e.get("value").and_then(|x| x.as_str()).unwrap_or("").to_string();
            Some((k, v))
        })
        .collect();
    let mut locate: Vec<Value> = arr(&tl, "locate")
        .iter()
        .map(|v| {
            let code = v.as_str().unwrap_or("");
            json!({ "label": iso_map.get(code).cloned().unwrap_or_else(|| code.to_string()), "value": code })
        })
        .collect();
    locate.insert(0, json!({ "label": "全部", "value": null }));

    let with_all = |mut xs: Vec<Value>| -> Vec<Value> {
        xs.insert(0, json!({ "label": "全部", "value": null }));
        xs
    };
    let str_opts = |xs: Vec<Value>| -> Vec<Value> {
        xs.iter()
            .map(|v| json!({ "label": v.as_str().unwrap_or(""), "value": v.as_str().unwrap_or("") }))
            .collect()
    };
    // [lc-1805f] 动态范围中文 label（飞鲸同款：仅 DolbyVision 有中文名，其余直出）
    let cr_label = |v: &str| -> String {
        match v {
            "DolbyVision" => "杜比视界".into(),
            x => x.to_string(),
        }
    };
    let color_range: Vec<Value> = arr(&tl, "color_range")
        .iter()
        .map(|v| {
            let raw = v.as_str().unwrap_or("");
            json!({ "label": cr_label(raw), "value": raw })
        })
        .collect();

    Ok(json!({
        "genres": genres_out,
        "resolutions": with_all(str_opts(arr(&tl, "resolutions"))),
        "colorRange": with_all(color_range),
        "audioType": audio,
        "locate": locate,
        "decades": decades,
        "recognition": rec,
    }))
}

/// 全局分类浏览：不带 ancestor/parent，按 tags.type 过滤（电影/电视节目/直播/其他）
/// [lc-1805] filters：飞鲸口径的筛选维度透传（服务端过滤，分页继续走服务端）。
#[tauri::command]
pub async fn get_items_global(
    app: AppHandle,
    state: State<'_, AppState>,
    type_filter: Option<Vec<String>>,
    page: Option<i64>,
    filters: Option<Value>,
    sort_column: Option<String>,
    sort_type: Option<String>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    // [lc-1805] 筛选维度透传（飞鲸口径：tags 除 type 外的九个键，全部服务端过滤）
    // [lc-1805f] "type" 同入白名单：与 get_items 一套合并规则（影视类型行整体替换 type）
    let mut tags = json!({ "type": type_filter.unwrap_or_default() });
    if let Some(f) = filters {
        if let (Some(dst), Some(src)) = (tags.as_object_mut(), f.as_object()) {
            for k in [
                "type", "genres", "resolution", "color_range", "audio_type", "locate",
                "decade", "recognition_status", "watched",
            ] {
                if let Some(v) = src.get(k) {
                    if !v.is_null() {
                        dst.insert(k.to_string(), v.clone());
                    }
                }
            }
        }
    }
    let mut v = client
        .call(
            &cfg.server,
            "/v/api/v1/item/list",
            "POST",
            &cfg.token,
            Some(json!({
                "tags": tags,
                "sort_type": sort_type.as_deref().unwrap_or("DESC"),
                "sort_column": sort_column.as_deref().unwrap_or("create_time"),
                "exclude_grouped_video": 1,
                "page": page.unwrap_or(1),
                "page_size": 60
            })),
        )
        .await?;
    metadata_override::apply_response_list(&app, &mut v);
    Ok(v)
}

/// [lc-1701] 演员页「入库状态」批量匹配。
/// 前端一次传入演员的全部作品（`works: [{ tmdbId?, bgmId?, title, originalTitle?, year?, mediaType }]`），
/// 后端分页拉取全局白名单（Movie/TV）媒体库后**本地一次性比对**，避免前端 N 次请求。
/// 返回 `{ owned: bool[], guids: (string|null)[], libraryCount }`，与入参下标一一对应。
/// 拉库失败直接返回 Err（前端据此隐藏徽章，不阻塞演员页）。
const LIB_MATCH_PAGE_SIZE: usize = 60;
const LIB_MATCH_MAX_PAGES: usize = 20; // 上限 1200 条（库内影视条目通常远低于此）

fn library_item_summary(it: &Value) -> Value {
    let s = |keys: &[&str]| -> String {
        for k in keys {
            if let Some(v) = it.get(*k).and_then(|x| x.as_str()) {
                let t = v.trim();
                if !t.is_empty() {
                    return t.to_string();
                }
            }
        }
        String::new()
    };
    let guid = s(&["guid", "Guid"]);
    let title = s(&["title", "name", "tv_title"]);
    let tv_title = s(&["tv_title", "tvTitle"]);
    let typ = s(&["type", "media_type"]);
    let poster = s(&["poster", "poster_path"]);
    let release_date = s(&["release_date", "air_date", "date"]);
    let vote_average = it
        .get("vote_average")
        .and_then(|v| {
            v.as_str()
                .map(|x| x.to_string())
                .or_else(|| v.as_f64().map(|n| format!("{n:.1}")))
        })
        .unwrap_or_default();
    let tmdb_id = it
        .get("tmdb_id")
        .or_else(|| it.get("tmdbId"))
        .and_then(|v| v.as_i64())
        .filter(|n| *n > 0);
    let mut obj = json!({
        "guid": guid,
        "title": title,
        "type": typ,
        "poster": poster,
        "release_date": release_date,
    });
    if !tv_title.is_empty() {
        obj["tv_title"] = json!(tv_title);
    }
    if !vote_average.is_empty() {
        obj["vote_average"] = json!(vote_average);
    }
    if let Some(tid) = tmdb_id {
        obj["tmdb_id"] = json!(tid);
    }
    obj
}

#[tauri::command]
pub async fn match_library_works(state: State<'_, AppState>, arg: Value) -> Result<Value, String> {
    let works = arg
        .get("works")
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();
    if works.is_empty() {
        return Ok(json!({ "owned": [], "guids": [], "items": [], "libraryCount": 0 }));
    }
    let cfg = state.config.read().await.clone();
    let mut items: Vec<Value> = Vec::new();
    let mut fn_err: Option<String> = None;
    if !cfg.server.trim().is_empty() && !cfg.token.trim().is_empty() {
        let client = fnapi::new_client();
        for page in 1..=LIB_MATCH_MAX_PAGES {
            match client
                .call(
                    &cfg.server,
                    "/v/api/v1/item/list",
                    "POST",
                    &cfg.token,
                    Some(json!({
                        "tags": { "type": ["Movie", "TV"] },
                        "sort_type": "DESC",
                        "sort_column": "create_time",
                        "exclude_grouped_video": 1,
                        "page": page,
                        "page_size": LIB_MATCH_PAGE_SIZE
                    })),
                )
                .await
            {
                Ok(v) => {
                    let list = v
                        .get("list")
                        .and_then(|x| x.as_array())
                        .cloned()
                        .unwrap_or_default();
                    let n = list.len();
                    items.extend(list);
                    // [lc-1727] 空页 / 本页不足一页 → 已到底（与前端 shouldLoadMore 同口径）
                    if n == 0 || !should_load_more(items.len(), None, LIB_MATCH_PAGE_SIZE) {
                        break;
                    }
                }
                Err(e) => {
                    fn_err = Some(e);
                    break;
                }
            }
        }
    }
    // 并入本地网盘媒体库作品（纯本地索引，零网络，支持未连飞牛时也能匹配网盘库）
    let cloud_items = cloud_as_fn::all_show_cards_json();
    items.extend(cloud_items);

    if items.is_empty() {
        if let Some(e) = fn_err {
            return Err(e);
        }
    }

    let mut by_guid: std::collections::HashMap<String, Value> =
        std::collections::HashMap::with_capacity(items.len());
    for it in &items {
        if let Some(g) = it
            .get("guid")
            .or_else(|| it.get("Guid"))
            .and_then(|x| x.as_str())
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
        {
            by_guid.entry(g.to_string()).or_insert_with(|| library_item_summary(it));
        }
    }

    let idx = libmatch::build_index(&items);
    let mut owned: Vec<bool> = Vec::with_capacity(works.len());
    let mut guids: Vec<Option<String>> = Vec::with_capacity(works.len());
    let mut matched_items: Vec<Option<Value>> = Vec::with_capacity(works.len());
    for w in &works {
        let key = libmatch::WorkKey::from_json(w);
        let g = libmatch::match_work(&idx, &key);
        let summary = g.as_ref().and_then(|guid| by_guid.get(guid).cloned());
        owned.push(g.is_some());
        guids.push(g);
        matched_items.push(summary);
    }
    Ok(json!({
        "owned": owned,
        "guids": guids,
        "items": matched_items,
        "libraryCount": items.len()
    }))
}

/// 全局聚合搜索（飞牛 `GET /v/api/v1/search/list?q=`，对齐 FlyNarwhal
/// `media_remote_data_source.dart:196` 的实际调用方式）。
///
/// 说明：
/// - 上游只接受 `q` 一个查询参数，**没有服务端分类过滤**；`category` 由前端在结果上过滤
///   （与 FlyNarwhal `capsule_search_box.dart:_filterItems` 一致）。这里仅透传回显，便于前端契约稳定。
/// - `page` 同理：该接口一次返回全部命中（`data` 是数组），不做分页；保留参数只为契约兼容。
/// - 返回统一视图：`guid/title/type/poster/year/rating/episodes/seasons/works/overview`，
///   并附 `item`（上游原始对象，供详情页直接复用）。缺失字段留空，不臆造。
#[tauri::command]
pub async fn search_items(
    app: AppHandle,
    state: State<'_, AppState>,
    query: String,
    category: Option<String>,
    page: Option<i64>,
) -> Result<Value, String> {
    let q = query.trim().to_string();
    if q.is_empty() {
        return Ok(json!({
            "list": [], "total": 0, "query": q,
            "category": category, "page": page.unwrap_or(1)
        }));
    }
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    let v = match client
        .call_get_query(
            &cfg.server,
            "/v/api/v1/search/list",
            &cfg.token,
            &[("q", q.clone())],
        )
        .await
    {
        Ok(v) => v,
        Err(e) => {
            // 兼容分支：个别 fnOS 版本的该路由只接受 POST body（历史网页实现）。
            // 仅在「路由未实现/方法不允许」时降级重试，网络/鉴权错误照常上报。
            let lower = e.to_ascii_lowercase();
            let method_rejected = lower.contains("not implemented")
                || lower.contains("method not allowed")
                || lower.contains("404")
                || lower.contains("405");
            if method_rejected {
                client
                    .call(
                        &cfg.server,
                        "/v/api/v1/search/list",
                        "POST",
                        &cfg.token,
                        Some(json!({ "q": q.clone() })),
                    )
                    .await?
            } else {
                return Err(e);
            }
        }
    };
    // 上游 data 直接是数组；兼容个别版本包成 { list: [...] } 的形态。
    let mut resp = if v.is_array() {
        json!({ "list": v })
    } else if v.get("list").is_some() {
        v
    } else {
        json!({ "list": [] })
    };
    // 本地手动元数据覆盖（只读叠加，与 get_items / get_items_global 同口径）
    metadata_override::apply_response_list(&app, &mut resp);
    let mut out: Vec<Value> = Vec::new();
    let mut seen = std::collections::HashSet::new();
    if let Some(list) = resp.get("list").and_then(|x| x.as_array()) {
        for raw in list {
            let view = search_item_view(raw);
            let guid = view.get("guid").and_then(|x| x.as_str()).unwrap_or("");
            // guid 缺失或重复：跳过（搜索接口偶发重复命中）
            if guid.is_empty() || seen.insert(guid.to_string()) {
                out.push(view);
            }
        }
    }
    let total = out.len();
    Ok(json!({
        "list": out,
        "total": total,
        "query": q,
        "category": category,
        "page": page.unwrap_or(1)
    }))
}

fn search_str(o: &serde_json::Map<String, Value>, keys: &[&str]) -> String {
    for k in keys {
        if let Some(v) = o.get(*k) {
            if let Some(s) = v.as_str() {
                let s = s.trim();
                if !s.is_empty() {
                    return s.to_string();
                }
            } else if let Some(n) = v.as_i64() {
                return n.to_string();
            } else if let Some(n) = v.as_f64() {
                return n.to_string();
            }
        }
    }
    String::new()
}

fn search_num(o: &serde_json::Map<String, Value>, keys: &[&str]) -> Option<i64> {
    for k in keys {
        if let Some(v) = o.get(*k) {
            if let Some(n) = v.as_i64() {
                return Some(n);
            }
            if let Some(s) = v.as_str() {
                if let Ok(n) = s.trim().parse::<i64>() {
                    return Some(n);
                }
            }
        }
    }
    None
}

/// [lc-1726] 取第一个**正数**字段（0/缺失继续找下一个）。
/// 季/集数用：`local_*`（实际入库）为 0 时仍能回退到 `number_*`。
fn search_num_pos(o: &serde_json::Map<String, Value>, keys: &[&str]) -> Option<i64> {
    keys.iter().find_map(|k| search_num(o, &[*k]).filter(|n| *n > 0))
}

/// 把上游条目归一为搜索下拉用的统一视图；`item` 保留原始对象。
fn search_item_view(raw: &Value) -> Value {
    let empty = serde_json::Map::new();
    let o = raw.as_object().unwrap_or(&empty);
    let guid = search_str(o, &["guid", "id"]);
    let title = search_str(o, &["title", "name", "tv_title"]);
    let ty = search_str(o, &["type"]);
    let mut poster = search_str(o, &["poster", "profile", "avatar", "image"]);
    if poster.is_empty() {
        if let Some(first) = o
            .get("poster_list")
            .and_then(|v| v.as_array())
            .and_then(|a| a.first())
        {
            if let Some(s) = first.as_str() {
                poster = s.to_string();
            } else if let Some(p) = first.get("path").and_then(|x| x.as_str()) {
                poster = p.to_string();
            }
        }
    }
    let date = search_str(o, &["release_date", "first_air_date", "air_date", "date"]);
    let year = {
        let head: String = date.chars().take(4).collect();
        if head.len() == 4 && head.chars().all(|c| c.is_ascii_digit()) {
            head
        } else {
            String::new()
        }
    };
    let rating = search_str(o, &["vote_average", "rating"]);
    // [lc-1726] 季/集数与海报卡同口径：优先 local_*（实际入库），再回退 number_*。
    let episodes = search_num_pos(o, &["local_number_of_episodes", "number_of_episodes"]);
    let seasons = search_num_pos(o, &["local_number_of_seasons", "number_of_seasons"]);
    let works = search_num(o, &["number_of_item", "number_of_works"]);
    let overview = search_str(o, &["overview", "description", "biography"]);
    json!({
        "guid": guid,
        "title": title,
        "type": ty,
        "poster": poster,
        "year": year,
        "rating": rating,
        "episodes": episodes,
        "seasons": seasons,
        "works": works,
        "overview": overview,
        "item": raw.clone()
    })
}

/// 轮播数据：全局白名单查询（对齐主仓库 itemListApi.ts —— type:['Movie','TV']、
/// 最近更新在前、排除未识别/直播/个人视频），不限定库。
#[tauri::command]
pub async fn get_carousel_items(app: AppHandle, state: State<'_, AppState>) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    if !crate::commands::auth::has_fnos_session(&cfg.server, &cfg.token) {
        return Ok(json!({ "list": [], "total": 0 }));
    }
    let client = fnapi::new_client();
    let mut v = client
        .call(
            &cfg.server,
            "/v/api/v1/item/list",
            "POST",
            &cfg.token,
            Some(json!({
                "tags": { "type": ["Movie", "TV"] },
                "sort_type": "DESC",
                "sort_column": "create_time",
                "exclude_grouped_video": 1,
                "page": 1,
                "page_size": 24
            })),
        )
        .await?;
    metadata_override::apply_response_list(&app, &mut v);
    Ok(v)
}
