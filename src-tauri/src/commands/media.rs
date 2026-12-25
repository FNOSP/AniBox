//! 媒体库、条目分页、详情、季集、观影历史、收藏/标签、搜索、版本与元数据管理命令层（从 lib.rs 拆出）。

use crate::{
    cloud_as_fn, disk_cache, emby_as_fn, favorites, fnapi, fnos_progress, history,
    libmatch, libmpv, metadata_override, AppState,
};
use serde_json::{json, Value};
use tauri::{AppHandle, Emitter, State};

/// 详情页条目的落盘 TTL：**30 天**。
pub(crate) const DETAIL_TTL_SECS: u64 = 30 * 24 * 3600;
/// 季/集列表的落盘 TTL：**10 分钟**。
pub(crate) const DETAIL_LIST_TTL_SECS: u64 = 10 * 60;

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

/// 继续观看：GET /v/api/v1/play/list（实测为 snake_case 字段，前端读取时双格式兼容）
#[tauri::command]
pub async fn get_continue_watching(state: State<'_, AppState>) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    if !crate::commands::auth::has_fnos_session(&cfg.server, &cfg.token) {
        return Ok(json!([]));
    }
    let client = fnapi::new_client();
    let mut v = client
        .call(&cfg.server, "/v/api/v1/play/list", "GET", &cfg.token, None)
        .await?;
    // [lc-1774] 集条目的 parent_guid 是**季** guid，直接给详情页会整页渲染成
    // 「Season 1」。复用观影记录的 enrich_series（季 guid → item/detail →
    // 剧 guid），为每个集条目补 seriesGuid（剧级）；字段先归一到 camelCase。
    // play/list 的 data 直接就是条目数组（实测 {code,data:[...]}，无 list 包层）
    if let Some(list) = v.get_mut("data").and_then(|d| d.as_array_mut()) {
        for it in list.iter_mut() {
            let snake = it.get("parent_guid").and_then(|x| x.as_str()).unwrap_or("");
            let camel = it.get("parentGuid").and_then(|x| x.as_str()).unwrap_or("");
            if !snake.is_empty() && camel.is_empty() {
                it["parentGuid"] = json!(snake);
            }
        }
        crate::history::enrich_series(list, &cfg.server, &cfg.token).await;
        // [lc-1774] 富化出剧 guid 后**直接改写条目**为剧级形态（guid=剧、type=TV）：
        // 前端卡片原样透传即可，不再依赖它自己挑 guid 字段（挑错就是 Season 1 / 错剧）。
        // 保留 season/episode 号供详情页定位；电影条目（type=Movie/Video）不动。
        //
        // [lc-2368] **改写前先把原始条目 guid 存进 `playGuid`**：卡片中间的播放按钮
        // 必须用它续播，不能用剧级 guid —— `play/info` 对 TV/Season 会直接回
        // 「没有可播放的具体媒体」（lib.rs 的 resolve_play_guid），于是「点播放」要么
        // 报错、要么前端退回详情页，看起来就像"点播放进了详情"。
        // guid 仍改写成剧级（卡片点击进详情要用它），两个用途分开。
        for it in list.iter_mut() {
            let t = it.get("type").and_then(|x| x.as_str()).unwrap_or("");
            if t == "Episode" || t == "Season" {
                // 先把要用的字段全部读成 owned 值，再改 it（否则借用冲突）。
                let series = it
                    .get("seriesGuid")
                    .and_then(|x| x.as_str())
                    .unwrap_or("")
                    .to_string();
                if !series.is_empty() {
                    let original = it.get("guid").and_then(|x| x.as_str()).unwrap_or("").to_string();
                    if !original.is_empty() {
                        it["playGuid"] = json!(original);
                    }
                    it["guid"] = json!(series);
                    it["type"] = json!("TV");
                }
            }
        }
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

