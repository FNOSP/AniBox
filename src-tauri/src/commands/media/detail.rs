//! 作品详情、季/集列表、多版本、文件清单与元数据编辑/刮削命令。

use super::{DETAIL_LIST_TTL_SECS, DETAIL_TTL_SECS};
use crate::{cloud_as_fn, disk_cache, emby_as_fn, fnapi, metadata_override, AppState};
use serde_json::{json, Value};
use tauri::{AppHandle, State};

/// 季列表：GET /v/api/v1/season/list/{剧guid}
/// 注意：episode/list 的入参是**季** guid —— 传剧 guid 实测返回 data:null。
/// [lc-1578] 缓存 TTL = DETAIL_LIST_TTL_SECS（10 分钟），**不是** item 详情那档 120 天。
/// [lc-1595] `force` = **跳过缓存读**（仍然写回）：播放结束/窗口回焦时前端用它拿最新状态。
#[tauri::command]
pub async fn get_seasons(
    state: State<'_, AppState>,
    guid: String,
    force: Option<bool>,
) -> Result<Value, String> {
    /* [lc-2597] 网盘条目分流：季列表由本地索引现场算（有哪些季取决于实际入库了哪些集）。
       不写 disk_cache —— 网盘库重扫/新集入库后，缓存的季列表会立刻过期。 */
    if let Some(cloud_as_fn::CloudGuid::Show { provider, title }) = cloud_as_fn::parse(&guid) {
        return cloud_as_fn::seasons_as_json(&provider, &title)
            .ok_or_else(|| format!("网盘库里找不到「{title}」"));
    }
    if let Some(cloud_as_fn::CloudGuid::Season { provider, title, .. }) = cloud_as_fn::parse(&guid) {
        // 季 guid 也能当入口（详情页拿到季 guid 时）。返回该剧的全部季，
        // 让详情页的季列表照常渲染。
        return cloud_as_fn::seasons_as_json(&provider, &title)
            .ok_or_else(|| format!("网盘库里找不到「{title}」"));
    }
    /* [lc-2614] 媒体服务器条目：季列表直接问 Emby（`Shows/{id}/Seasons`）。
       剧 guid 与季 guid 都接受 —— 详情页两种都可能传进来。 */
    match emby_as_fn::parse(&guid) {
        Some(emby_as_fn::EmbyGuid::Show { account, item_id })
        | Some(emby_as_fn::EmbyGuid::Season { account, item_id }) => {
            return emby_as_fn::seasons_as_json(&account, &item_id)
                .await
                .ok_or_else(|| "媒体服务器上找不到该作品的季".to_string());
        }
        _ => {}
    }
    let cfg = state.config.read().await.clone();
    let key = format!("detail:seasons:{}", guid);
    if !force.unwrap_or(false) {
        if let Some(v) = disk_cache::json_get(&key, DETAIL_LIST_TTL_SECS) {
            return Ok(v);
        }
    }
    let client = fnapi::new_client();
    let path = format!("/v/api/v1/season/list/{}", guid);
    let v = client.call(&cfg.server, &path, "GET", &cfg.token, None).await?;
    disk_cache::json_put(&key, &v);
    Ok(v)
}

/// 集列表：GET /v/api/v1/episode/list/{guid} —— guid 必须是季 guid（见 get_seasons 注释）
/// [lc-1578] 缓存 TTL = DETAIL_LIST_TTL_SECS（10 分钟）：**这是"集数不刷新"事故的正主**
/// （见该常量注释）—— 新集入库后最多 10 分钟就能看到。
/// [lc-1595] `force` = **跳过缓存读**（仍然写回）：观看进度（`ts`/`watched`）随每次播放变化，
/// 播放结束/窗口回焦时必须拿最新的一份，否则详情页停在旧进度（用户实测：看完第 3 集退出仍是旧状态）。
#[tauri::command]
pub async fn get_episodes(
    app: AppHandle,
    state: State<'_, AppState>,
    guid: String,
    force: Option<bool>,
    series_guid: Option<String>,
) -> Result<Value, String> {
    /* [lc-2597] 网盘条目分流：集列表 = 该季下实际入库的文件。
       入参 guid 是**季** guid（飞牛口径），所以从季 guid 里取 title/season。 */
    if let Some(cloud_as_fn::CloudGuid::Season { provider, title, season }) =
        cloud_as_fn::parse(&guid)
    {
        return cloud_as_fn::episodes_as_json(&provider, &title, season)
            .ok_or_else(|| format!("网盘库里找不到「{title}」第 {season} 季"));
    }
    // 剧 guid 进来（部分调用点直接拿剧 guid 当季用）：返回第一季，避免空列表
    if let Some(cloud_as_fn::CloudGuid::Show { provider, title }) = cloud_as_fn::parse(&guid) {
        let first = cloud_as_fn::first_season(&provider, &title).unwrap_or(1);
        return cloud_as_fn::episodes_as_json(&provider, &title, first)
            .ok_or_else(|| format!("网盘库里找不到「{title}」"));
    }
    /* [lc-2614] 媒体服务器：集列表 = 该季下的 Episode（`Items?ParentId=季id`）。
       剧 guid 进来时先取第一季（与网盘侧同口径，避免空列表）。 */
    match emby_as_fn::parse(&guid) {
        Some(emby_as_fn::EmbyGuid::Season { account, item_id }) => {
            return emby_as_fn::episodes_as_json(&account, &item_id)
                .await
                .ok_or_else(|| "媒体服务器上找不到该季的集".to_string());
        }
        Some(emby_as_fn::EmbyGuid::Show { account, item_id }) => {
            return match emby_as_fn::first_season_id(&account, &item_id).await {
                Some(sid) => Ok(emby_as_fn::episodes_as_json(&account, &sid)
                    .await
                    .unwrap_or_else(|| json!([]))),
                None => Ok(json!([])),
            };
        }
        _ => {}
    }
    let cfg = state.config.read().await.clone();
    let key = format!("detail:episodes:{}", guid);
    let mut v = if !force.unwrap_or(false) {
        match disk_cache::json_get(&key, DETAIL_LIST_TTL_SECS) {
            Some(v) => v,
            None => {
                let client = fnapi::new_client();
                let path = format!("/v/api/v1/episode/list/{}", guid);
                let v = client.call(&cfg.server, &path, "GET", &cfg.token, None).await?;
                disk_cache::json_put(&key, &v);
                v
            }
        }
    } else {
        let client = fnapi::new_client();
        let path = format!("/v/api/v1/episode/list/{}", guid);
        let v = client.call(&cfg.server, &path, "GET", &cfg.token, None).await?;
        disk_cache::json_put(&key, &v);
        v
    };
    // [lc-1720] 集列表：补剧级标题/封面/简介（不覆盖集标题与集号）
    if let Some(sg) = series_guid.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        if let Some(list) = v.as_array_mut() {
            metadata_override::apply_to_list(&app, list, sg);
        }
    }
    Ok(v)
}

/* ───────────────── [lc-1629] 飞牛「每集/条目自定义元数据」写接口 ─────────────────
   背景：飞牛有时把集数/条目识别错，用户在飞牛网页端可以「编辑元数据 / 手动匹配影片 /
   解除匹配影片 / 刷新元数据」，改完飞牛侧会重新匹配成正确元数据。本组命令把这几件事搬进
   App 详情页（只读的展示早已接入，这里补上**写**）。
   接口形状来自飞牛影视 Web 前端 bundle（`/v/assets/` 下的 JS 路由表）与 Fntv-Plus 参考实现，
   并用只读探针实测核对（getEditDetail / scrap.search 已实打确认；写命令未对用户库发起真实写入）：
     · 读   POST /item/getEditDetail  body {item_guid}         → 完整可编辑元数据（含 *_locked 字段）
     · 写   POST /item/saveEditDetail body = 上面那份全量对象（改哪些填哪些）+ 对应 `*_locked:true`
     · 刷新 POST /item/refresh        body {item_guid, refresh_mode}
     · 搜   POST /scrap/search        body {source, source_keyword, lan, item_guid?}
     · 匹配 POST /scrap/rescrap       body {item_guid, source_id, source, type, media_guids,
                                            season_number, episode_number, scrap_tv_type}
     · 解除 DELETE /scrap/:guid
   鉴权与其它接口一致（Authorization + Cookie + Authx 签名；nonce 由 fnapi 统一追加）。
   ⚠ 写命令只做「提交」，**不在此做任何批量/自动写**，全部由用户在前端点按钮触发。
   [lc-1632] rescrap 的请求体已由用户从飞牛网页端 F12 **实测抓包**逐字段确认（不再是推断）：
     source 实测为 "trim_id"、source_id 即 trim id（如 tt220542），两者均由前端把**选中的那条
     搜索结果原样透传**；media_guids 实测为 []；集级匹配带 season_number/episode_number（对话框
     输入）与 scrap_tv_type="SingleEpisode"。实测请求另带 `x-trim-client: web` /
     `x-trim-client-version` 两个头 —— 那是网页端客户端标识，**鉴权不依赖**它，故此处不加；
     仅在实测出现写入被拒时再补（见 fnapi 的请求头拼装）。 */

/// 读取条目/剧集的完整可编辑元数据（编辑元数据弹层的初始值来源）。
#[tauri::command]
pub async fn get_edit_detail(state: State<'_, AppState>, guid: String) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    client
        .call(
            &cfg.server,
            "/v/api/v1/item/getEditDetail",
            "POST",
            &cfg.token,
            Some(json!({ "item_guid": guid })),
        )
        .await
}

/// 保存条目/剧集元数据：`payload` = getEditDetail 返回的全量对象（前端只改 title/overview
/// 等目标字段并置 `xxx_locked:true`，其余原样回传，避免飞牛把没传的字段清空 —— 对齐参考实现）。
#[tauri::command]
pub async fn save_edit_detail(state: State<'_, AppState>, payload: Value) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    // nonce 由 fnapi::call 在最终 body 上追加（签名对最终字节计算）。
    client
        .call(
            &cfg.server,
            "/v/api/v1/item/saveEditDetail",
            "POST",
            &cfg.token,
            Some(payload),
        )
        .await
}

/// 刷新元数据：让飞牛按当前匹配重新刮削该条目。
/// [lc-1871] 实测（飞牛网页端抓包 + bundle 枚举 `Ol`）：`refresh_mode` 是**数字枚举**，
/// 0 = ReplaceAll（替换所有元数据）、1 = ComplementMissing（仅补充缺失）。
/// 真实请求 `POST /item/refresh {item_guid, refresh_mode:0}` 返回 code 0，页面提示
/// 「刷新元数据中，请稍后刷新页面」，随后轮询 `GET /task/running`。
/// 此前我们传字符串 "immediate" → 飞牛判为 Invalid Params，这就是点「刷新元数据」报错的原因。
#[tauri::command]
pub async fn refresh_item(
    state: State<'_, AppState>,
    guid: String,
    mode: Option<Value>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    // 兼容旧调用（字符串）与新调用（数字）；缺省 = 0 替换所有。
    let refresh_mode: i64 = match mode {
        Some(Value::Number(n)) => n.as_i64().unwrap_or(0),
        Some(Value::String(s)) => match s.trim() {
            "complement" | "missing" | "ComplementMissing" | "1" => 1,
            _ => 0,
        },
        _ => 0,
    };
    client
        .call(
            &cfg.server,
            "/v/api/v1/item/refresh",
            "POST",
            &cfg.token,
            Some(json!({
                "item_guid": guid,
                "refresh_mode": refresh_mode,
            })),
        )
        .await
}

/// 手动匹配影片 · 第一步：按标题/TMDB id/IMDB id 搜索刮削源。
/// `source` = "title"|"tmdb_id"|"imdb_id"（飞牛搜索源枚举），`keyword` 为搜索词。
#[tauri::command]
pub async fn scrap_search(
    state: State<'_, AppState>,
    source: String,
    keyword: String,
    lan: Option<String>,
    item_guid: Option<String>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    let mut body = json!({
        "source": source,
        "source_keyword": keyword,
        "lan": lan.unwrap_or_else(|| "zh-CN".into()),
    });
    if let Some(g) = item_guid {
        body["item_guid"] = json!(g);
    }
    client
        .call(&cfg.server, "/v/api/v1/scrap/search", "POST", &cfg.token, Some(body))
        .await
}

/// 手动匹配影片 · 第二步：把选中的搜索结果应用到条目（触发飞牛重新匹配）。
/// [lc-1632] 形参逐字段对齐飞牛网页端**实测**请求体（POST /scrap/rescrap）：
/// `item_guid` / `source_id` / `source` / `type` / `media_guids` / `season_number` /
/// `episode_number` / `scrap_tv_type` —— 字段名一律照实测，不改名、不省略。
/// 其中 `source`/`source_id`/`type` 由前端把**选中的那条搜索结果原样透传**（实测
/// source="trim_id"、source_id=trim id 如 tt220542、type="TV"），这里不做任何映射。
/// `item_guid` 是**被匹配条目自身**的 guid（不是搜索结果里的 id）。
#[tauri::command]
pub async fn scrap_rescrap(
    state: State<'_, AppState>,
    item_guid: String,
    source_id: String,
    source: String,
    r#type: String,
    media_guids: Vec<String>,
    season_number: Option<i64>,
    episode_number: Option<i64>,
    scrap_tv_type: Option<String>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    let mut body = json!({
        "item_guid": item_guid,
        "source_id": source_id,
        "source": source,
        "type": r#type,
        "media_guids": media_guids,
    });
    // [lc-1871] 对齐飞牛网页端 `kG()` 的语义：TV 类目标**始终**带 season_number /
    // episode_number（空值用 -1 哨兵，不是省略、也不是 0），并按季/集情况给 scrap_tv_type：
    //   季=-1 且 集=-1 → SingleEpisode（飞牛按文件名自行判断单集）
    //   季=-1 且 集为多集 → MultiEpisode
    //   其余 → MultiSeasonMultiEpisode
    let is_tv = matches!(r#type.as_str(), "TV" | "Season" | "Episode");
    if is_tv {
        let s = season_number.unwrap_or(-1);
        let e = episode_number.unwrap_or(-1);
        let tv_type = scrap_tv_type.unwrap_or_else(|| {
            if s == -1 && e != -1 {
                "MultiEpisode".into()
            } else if s == -1 && e == -1 {
                "SingleEpisode".into()
            } else {
                "SingleEpisode".into()
            }
        });
        body["season_number"] = json!(s);
        body["episode_number"] = json!(e);
        body["scrap_tv_type"] = json!(tv_type);
    }
    client
        .call(&cfg.server, "/v/api/v1/scrap/rescrap", "POST", &cfg.token, Some(body))
        .await
}

/// 解除匹配影片：删除该条目的刮削关联（`DELETE /scrap/:guid`）。
/// 支持可选 `media_guids`：为空时解除整个条目匹配，非空时仅解除指定版本的匹配（管理版本拆散）。
#[tauri::command]
pub async fn scrap_unscrap(
    state: State<'_, AppState>,
    guid: String,
    media_guids: Option<Vec<String>>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let client = fnapi::new_client();
    let path = format!("/v/api/v1/scrap/{}", guid);
    client
        .call(
            &cfg.server,
            &path,
            "DELETE",
            &cfg.token,
            Some(json!({ "media_guids": media_guids.unwrap_or_default() })),
        )
        .await
}

/// 查询条目关联的视频文件列表（`GET /v/api/v1/media/itemfile/:guid`），用于删除二次确认弹窗。
#[tauri::command]
pub async fn get_item_files(state: State<'_, AppState>, guid: String) -> Result<Value, String> {
    let guid = guid.trim().to_string();
    if guid.is_empty() {
        return Err("缺少 guid".into());
    }
    let cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录".into());
    }
    let client = fnapi::new_client();
    let path = format!("/v/api/v1/media/itemfile/{}", guid);
    client.call(&cfg.server, &path, "GET", &cfg.token, None).await
}

/// 删除媒体库条目（`DELETE /v/api/v1/item/:guid`）。
/// `delete_file = false` 仅从媒体库移除；`delete_file = true` 彻底删除关联源文件。
#[tauri::command]
pub async fn delete_media_item(
    state: State<'_, AppState>,
    guid: String,
    delete_file: bool,
    media_guids: Option<Vec<String>>,
) -> Result<Value, String> {
    let guid = guid.trim().to_string();
    if guid.is_empty() {
        return Err("缺少 guid".into());
    }
    let cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录".into());
    }
    let client = fnapi::new_client();
    let path = format!("/v/api/v1/item/{}", guid);
    let body = json!({
        "delete_file": if delete_file { 1 } else { 0 },
        "media_guids": media_guids.unwrap_or_default(),
    });
    client
        .call(&cfg.server, &path, "DELETE", &cfg.token, Some(body))
        .await
}

/// 条目详情：端点与响应字段对齐 FlyNarwhal（GET /v/api/v1/item/{guid}，camelCase 字段）
/// [lc-1417] **落盘缓存 120 天**：这是详情页最重的一次请求（简介/海报/演职员/评分全在里面），
/// 原来每次进页面都重拉 —— 用户反馈"每次打开是重新拉了一遍数据吗，要等一会才出现"。
/// [lc-1629] `force` = **跳过缓存读**（仍然写回）：编辑元数据/手动匹配/刷新元数据后，
/// 飞牛侧内容已变，详情页必须拿最新一份，否则标题/简介停在旧值（缓存 120 天，不 force 就看不到改动）。
#[tauri::command]
pub async fn get_item_detail(
    app: AppHandle,
    state: State<'_, AppState>,
    guid: String,
    force: Option<bool>,
    series_guid: Option<String>,
) -> Result<Value, String> {
    /* [lc-2597] 网盘条目分流：详情从本地索引 + TMDB 元数据现场拼，形状与飞牛
       `item/{guid}` 一致 —— `DetailView` 的两套版式（original / polaris）直接复用。
       **不写 disk_cache**：网盘元数据由 `cloud-metadata.json` 自己管 TTL（刮削/刷新
       会更新它），再叠一层 120 天缓存只会让「刷新元数据」看起来没反应。 */
    if let Some(g) = cloud_as_fn::parse(&guid) {
        use cloud_as_fn::CloudGuid;
        return match g {
            CloudGuid::Show { provider, title } => cloud_as_fn::show_detail_json(&provider, &title)
                .ok_or_else(|| format!("网盘库里找不到「{title}」")),
            // 集条目被直接打开（外部跳转/收藏）：返回所属剧的详情，详情页据 tv_title 定位
            CloudGuid::File { provider, file_id } => {
                cloud_as_fn::detail_of_file(&provider, &file_id)
                    .ok_or_else(|| format!("网盘库里找不到文件 {file_id}"))
            }
            other => Err(format!("该 guid 不是可打开的条目：{other:?}")),
        };
    }
    /* [lc-2614] 媒体服务器：详情直接从 Emby 取（`/Items/{id}`），
       形状与飞牛 `item/{guid}` 一致 —— `DetailView` 的两套版式（original / polaris）直接复用。
       集 guid 进来时升级成剧级详情（详情页本来就按剧展示，选集区自己定位当前集）。 */
    match emby_as_fn::parse(&guid) {
        Some(emby_as_fn::EmbyGuid::Show { account, item_id }) => {
            return emby_as_fn::show_detail_json(&account, &item_id)
                .await
                .ok_or_else(|| "媒体服务器上找不到该作品".to_string());
        }
        Some(emby_as_fn::EmbyGuid::File { account, item_id }) => {
            return emby_as_fn::detail_of_file(&account, &item_id)
                .await
                .ok_or_else(|| "媒体服务器上找不到该集".to_string());
        }
        Some(emby_as_fn::EmbyGuid::Season { account, item_id }) => {
            // 季 guid 当入口：返回季对象本身（前端会据 season_number 定位）
            return emby_as_fn::show_detail_json(&account, &item_id)
                .await
                .ok_or_else(|| "媒体服务器上找不到该季".to_string());
        }
        _ => {}
    }
    let cfg = state.config.read().await.clone();
    let key = format!("detail:item:{}", guid);
    let mut v = if !force.unwrap_or(false) {
        match disk_cache::json_get(&key, DETAIL_TTL_SECS) {
            Some(v) => v,
            None => {
                let client = fnapi::new_client();
                let path = format!("/v/api/v1/item/{}", guid);
                let v = client.call(&cfg.server, &path, "GET", &cfg.token, None).await?;
                disk_cache::json_put(&key, &v);
                v
            }
        }
    } else {
        let client = fnapi::new_client();
        let path = format!("/v/api/v1/item/{}", guid);
        let v = client.call(&cfg.server, &path, "GET", &cfg.token, None).await?;
        disk_cache::json_put(&key, &v);
        v
    };
    // [lc-1720] 本地手动元数据覆盖（剧根条目全字段；集条目仅补剧级信息）
    metadata_override::apply_to_item(&app, &mut v, series_guid.as_deref());
    Ok(v)
}

/* ───────────────── [版本] 同一剧/集的多版本（多文件）─────────────────
   照抄 FlyNarwhal 的语义与展示方式（lib/ui/features/movie_detail/movie_detail_screen.dart
   的 `_MediaSourceBoxes` / `_initializeSelection` / `_onVideoStreamSelected`）：

   · **识别**：不是客户端按剧名/季集/文件名去猜，而是飞牛服务端已经把「同一剧集的两个版本」
     归到同一个 item 下；`GET /v/api/v1/stream/list/{guid}` 的 `video_streams[]` 会为每个
     媒体文件返回一条记录（各自的 `media_guid`）。客户端判定「多版本」= video_streams.len() > 1。
   · **展示**：详情页把每条视频流渲染成一个可点选的「版本盒子」，标签为
     `分辨率大写 + 色域`（`color_range_type == "DolbyVision"` 显示「杜比视界」）。
   · **默认版本**：`POST /v/api/v1/play/info {item_guid}` 返回的 `media_guid`
     （服务端记住的上次播放版本；无记录时是服务端默认版本）；没有则取第一条。
   · **播放**：把选中的 `media_guid` 回传给 `play/info`（见 resolve_play_guid），
     服务端据此返回该文件对应的拉流 guid / 音频字幕流。

   本命令只读，不写任何服务端状态。 */
#[tauri::command]
pub async fn get_media_versions(state: State<'_, AppState>, guid: String) -> Result<Value, String> {
    /* [lc-2597] 网盘条目分流：网盘侧没有「同一集多版本」这个模型（一个文件就是一条），
       返回空版本列表 —— `DetailView` 对空列表的处理就是「不显示版本盒子、直接播」，
       正是我们想要的。不返回错误，否则详情页会弹「版本加载失败」这种噪音。 */
    if cloud_as_fn::parse(&guid).is_some() {
        return Ok(json!({ "versions": [], "selected_media_guid": "" }));
    }
    /* [lc-2614] 媒体服务器同样没有「同一集多版本」模型（一个 Episode 就是一个文件），
       返回空版本列表 → `DetailView` 不显示版本盒子、直接播。 */
    if emby_as_fn::parse(&guid).is_some() {
        return Ok(json!({ "versions": [], "selected_media_guid": "" }));
    }
    let cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录".into());
    }
    let client = fnapi::new_client();
    let path = format!("/v/api/v1/stream/list/{}", guid);
    let raw = client
        .call(&cfg.server, &path, "GET", &cfg.token, None)
        .await?;
    // 兼容两种响应形态：{code,data:{...}} 或直接 {...}
    let data = raw.get("data").cloned().unwrap_or(raw);
    let streams = data
        .get("video_streams")
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();
    let str_of = |s: &Value, k: &str| {
        s.get(k)
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .to_string()
    };
    let num_of = |s: &Value, k: &str| {
        s.get(k)
            .and_then(|v| v.as_i64())
            .or_else(|| s.get(k).and_then(|v| v.as_f64()).map(|f| f as i64))
            .unwrap_or(0)
    };
    // [版本文案] 上游 `video_streams[].title` 实测恒为空、云端/STRM 条目分辨率与色域也空，
    // 唯一可区分信息在同响应的 `files[]`：`files[].guid === video_streams[].media_guid`。
    // [lc-2246] 同时取文件体积 `file_size`：详情页版本卡要显示「大小」这一项关键信息。
    // 上游字段名不确定（`file_size` / `size` / `bytes` 都见过），这里按顺序探测，
    // 数字与字符串两种形态都认。
    // [lc-2273] 同时取文件完整路径 `file_path`（editorial 详情页「文件位置」行展示）：
    // 上游字段名同样不确定，按序探测；取不到就是空串，前端整行不渲染。
    let file_meta: std::collections::HashMap<String, (String, i64, String)> = data
        .get("files")
        .and_then(|v| v.as_array())
        .map(|files| {
            files
                .iter()
                .filter_map(|f| {
                    let g = str_of(f, "guid");
                    if g.is_empty() {
                        return None;
                    }
                    let name = str_of(f, "file_name");
                    let size = ["file_size", "size", "bytes", "fsize", "fileSize"]
                        .iter()
                        .find_map(|k| {
                            f.get(*k).and_then(|v| {
                                v.as_i64().or_else(|| {
                                    v.as_str().and_then(|s| s.trim().parse::<i64>().ok())
                                })
                            })
                        })
                        .unwrap_or(0);
                    let path = ["path", "file_path", "filepath", "full_path", "dir_path", "dir"]
                        .iter()
                        .find_map(|k| {
                            f.get(*k)
                                .and_then(|v| v.as_str())
                                .map(|s| s.trim().to_string())
                                .filter(|s| !s.is_empty())
                        })
                        .unwrap_or_default();
                    Some((g, (name, size, path)))
                })
                .collect()
        })
        .unwrap_or_default();
    let versions: Vec<Value> = streams
        .iter()
        .map(|s| {
            let media_guid = str_of(s, "media_guid");
            let (file_name, file_size, file_path) = file_meta
                .get(&media_guid)
                .cloned()
                .unwrap_or_else(|| (String::new(), 0, String::new()));
            json!({
                "media_guid": media_guid,
                "file_name": file_name,
                // [lc-2246] 体积（字节；0 = 上游没给）。前端按 GB/MB 格式化展示。
                "file_size": file_size,
                // [lc-2273] 完整路径（上游没给就是空串，前端整行不渲染）。
                "file_path": file_path,
                "title": str_of(s, "title"),
                "resolution_type": str_of(s, "resolution_type"),
                "color_range_type": str_of(s, "color_range_type"),
                "codec_name": str_of(s, "codec_name"),
                "codec_type": str_of(s, "codec_type"),
                "width": num_of(s, "width"),
                "height": num_of(s, "height"),
                "bit_depth": num_of(s, "bit_depth"),
                "dv_profile": num_of(s, "dv_profile"),
                "bps": num_of(s, "bps"),
                "duration": num_of(s, "duration"),
                "is_bluray": s.get("is_bluray").and_then(|v| v.as_bool()).unwrap_or(false),
                // 与 FlyNarwhal `VideoStream.isNotExist` 同口径（ext1 == -1 为 STRM 等占位流）
                "is_not_exist": num_of(s, "ext1") == -1,
                // [lc-2396] Polaris 详情页「技术规格」区需要的额外字段（纯追加，老消费者不受影响）。
                // 上游 stream/list 的 video_streams 本身就带这些；字段名先按 fnOS web 前端实际
                // 读取的名字（codec_name / frame_rate / profile / color_* / channels），
                // 再补几个常见别名做探测 —— 取不到就是空/0，前端那一格显示「—」。
                "profile": str_of(s, "profile"),
                "color_primaries": str_of(s, "color_primaries"),
                "color_space": str_of(s, "color_space"),
                "color_transfer": str_of(s, "color_transfer"),
                "color_range": str_of(s, "color_range"),
                // 帧率：上游既可能是数字 "24" 也可能是 "23.976" 字符串，
                // 还可能是 {fps_num, fps_den} 对象，统一折算成 f64（取不到 = 0）。
                "frame_rate": s.get("frame_rate").and_then(|v| {
                    v.as_f64()
                        .or_else(|| v.as_str().and_then(|x| x.trim().parse::<f64>().ok()))
                        .or_else(|| {
                            let n = v.get("fps_num").and_then(|x| x.as_f64()).unwrap_or(0.0);
                            let d = v.get("fps_den").and_then(|x| x.as_f64()).unwrap_or(0.0);
                            if n > 0.0 && d > 0.0 { Some(n / d) } else { None }
                        })
                }).unwrap_or(0.0),
            })
        })
        .filter(|v| v.get("media_guid").and_then(|x| x.as_str()).map(|s| !s.is_empty()).unwrap_or(false))
        .collect();
    // 默认选中 = play/info 的 media_guid（服务端记住的上次播放版本）。
    // 失败不致命：前端回落到本地记忆 / 第一条。
    let selected_media_guid = client
        .call(
            &cfg.server,
            "/v/api/v1/play/info",
            "POST",
            &cfg.token,
            Some(json!({ "item_guid": guid })),
        )
        .await
        .ok()
        .and_then(|p| {
            p.get("media_guid")
                .and_then(|v| v.as_str())
                .map(|s| s.trim().to_string())
        })
        .unwrap_or_default();
    // [lc-2396] 技术规格区用的**当前版本附加信息**：音频流摘要 + 字幕流数量 + 容器格式。
    // 全部来自同一次 `stream/list` 响应的 `audio_streams` / `subtitle_streams` / `files[]`，
    // 不额外发请求。取不到的项留空，前端那一格显示「—」（不编数字）。
    let media_specs = {
        // 音频流：优先挑 play/info 记住的 audio_guid；没有就取第一条。
        let audio_arr = data
            .get("audio_streams")
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();
        let sub_count = data
            .get("subtitle_streams")
            .and_then(|v| v.as_array())
            .map(|a| a.len())
            .unwrap_or(0);
        // 容器格式：优先 files[].container / ext，其次从文件名后缀取。
        let container = data
            .get("files")
            .and_then(|v| v.as_array())
            .and_then(|files| {
                files.iter().find_map(|f| {
                    ["container", "format", "ext"]
                        .iter()
                        .find_map(|k| {
                            f.get(*k)
                                .and_then(|v| v.as_str())
                                .map(|s| s.trim().to_string())
                                .filter(|s| !s.is_empty())
                        })
                        .or_else(|| {
                            let name = str_of(f, "file_name");
                            name.rsplit_once('.')
                                .map(|(_, ext)| ext.trim().to_uppercase())
                                .filter(|e| !e.is_empty() && e.len() <= 5)
                        })
                })
            })
            .unwrap_or_default();
        let audio: Vec<Value> = audio_arr
            .iter()
            .map(|a| {
                json!({
                    "guid": str_of(a, "guid"),
                    "codec_name": str_of(a, "codec_name"),
                    "language": str_of(a, "language"),
                    "title": str_of(a, "title"),
                    // 声道数（上游 `channels`；fnOS web 前端也读这个名字）
                    "channels": num_of(a, "channels"),
                    "bit_rate": num_of(a, "bit_rate").max(num_of(a, "bps")),
                    "sample_rate": num_of(a, "sample_rate"),
                    "is_default": num_of(a, "is_default"),
                })
            })
            .filter(|v| {
                v.get("guid").and_then(|x| x.as_str()).map(|s| !s.is_empty()).unwrap_or(false)
                    || v.get("codec_name").and_then(|x| x.as_str()).map(|s| !s.is_empty()).unwrap_or(false)
            })
            .collect();
        // 记住的音频轨：play/info 的 audio_guid（失败不影响主流程，交给前端取第一条）。
        let selected_audio_guid = client
            .call(
                &cfg.server,
                "/v/api/v1/play/info",
                "POST",
                &cfg.token,
                Some(json!({ "item_guid": guid })),
            )
            .await
            .ok()
            .and_then(|p| {
                p.get("audio_guid")
                    .and_then(|v| v.as_str())
                    .map(|s| s.trim().to_string())
            })
            .unwrap_or_default();
        json!({
            "audio_streams": audio,
            "selected_audio_guid": selected_audio_guid,
            "subtitle_count": sub_count,
            "container": container,
        })
    };
    Ok(json!({
        "versions": versions,
        "selected_media_guid": selected_media_guid,
        // [lc-2396] Polaris 详情页技术规格区（纯追加字段；老调用方忽略即可）
        "specs": media_specs,
    }))
}


