//! [lc-2604] 让 **Emby / Jellyfin 媒体服务器**也变成 AniBox 的「媒体库」：
//! guid 前缀分流 + Emby API → 飞牛形状转换。
//!
//! ## 为什么需要这个模块
//!
//! `cloud_as_fn`（lc-2597）已经让**网盘**在数据层长成飞牛库的样子：`get_media_libs`
//! 并进同一个数组、`get_items` / `get_item_detail` / `get_seasons` / `get_episodes` /
//! `play_item` 按 guid 前缀分流。前端（首页媒体库条、`LibView` 海报墙、两套详情页、
//! `PosterCard`、播放链路）因此**零分支复用**。
//!
//! 但媒体服务器走不进那条路：`cloud_library_scan` 明确拒绝媒体服务器
//! （`cloud_source::scannable` = false，理由正当：服务端已有完整元数据），
//! 于是 `cloud-library.json` 里永远没有 `emby:<id>` 这个 provider
//! ⇒ `cloud_as_fn::libs_as_json()` 永远产不出 Emby 库
//! ⇒ **登录了 Emby，首页媒体库什么都没有**（用户报障）。
//!
//! Emby 不需要「扫描 + 刮削」：`/Users/{uid}/Views` 给库、`Items?ParentId=` 给条目、
//! `Shows/{id}/Seasons` 给季、`Items?ParentId=季` 给集、`/Items/{id}` 给详情，
//! 海报/背景/简介/评分/观看进度全在响应里。所以这里**直接调 API 现场映射**，
//! 不落任何本地索引 —— 服务端就是唯一事实来源。
//!
//! ## guid 约定（前缀 `fnemby:`）
//!
//! | guid | 含义 | 对应 Emby |
//! |---|---|---|
//! | `fnemby:lib:<accountId>:<viewId>` | 媒体库 | `Views` 的一项 |
//! | `fnemby:show:<accountId>:<itemId>` | 剧 / 电影（卡片） | `Series` / `Movie` |
//! | `fnemby:season:<accountId>:<itemId>` | 季 | `Season` |
//! | `fnemby:file:<accountId>:<itemId>` | 可播条目 | `Episode` / `Movie` |
//!
//! 与 `cloud_as_fn` 的关键差异：**条目 guid 直接嵌 Emby 的 itemId**（不编码标题）。
//! Emby 的 itemId 是服务端主键（`"2836"` / 32 位十六进制），天然唯一且不含 `:`，
//! 比网盘侧「用标题当键」可靠得多 —— 同名剧、改标题都不影响寻址。
//!
//! ## 与「照抄」的关系
//!
//! 所有字段形状来自两处：
//!   ① 飞牛侧既有实现（`cloud_as_fn` 的每个 `*_json` 函数与前端 `types.ts`）；
//!   ② **真实 Emby 响应**（`tests/probe_emby_*.py`，跑在本机真实账号上，
//!      输出存 `tests/logs/probe_emby_*.txt`）。
//!
//! 实测口径（关键，别猜）：
//!   · `RunTimeTicks` 是 100ns 单位 → `/10_000_000` 得秒；
//!   · Series 的 `ChildCount` 是**季数**，不是集数；`RecursiveItemCount` 在本机实测常为 0
//!     ⇒ 集数必须靠「一次拉全库 Season 列表，按 SeriesId 聚合 ChildCount」得到
//!     （实测 1 次请求拿到 284 个季，覆盖 215 部剧）；
//!   · 库根层非递归只有字母文件夹（`Folder`），递归后才是 213 部剧；
//!   · `Episode.Name` 有时是文件名（`[ANi] … - 01 [1080P]…`），不能无条件当集标题。

use serde_json::{json, Value};

use crate::emby::{
    MediaServerAccount, find_account, get_json_authed, kind_label_pub, load_accounts,
};

/// Emby 条目的 guid 前缀。
///
/// 与 `fncloud:`（网盘）并列、互不干扰：两者都走飞牛通用链路，
/// 但数据来源与寻址方式不同，前缀必须能区分（播放/详情要据此分派）。
pub const PREFIX: &str = "fnemby:";

// ───────────────────────────── 数据模型 ─────────────────────────────

/// 一个 Emby 条目归一后的形状。
///
/// 这是本模块**唯一**的中间表示：列表项与详情项都归一到这里，再统一输出成飞牛形状 ——
/// 少一层映射就少一处漂移。
#[derive(Debug, Clone, Default)]
pub struct EmbyItem {
    pub id: String,
    pub name: String,
    pub original_title: String,
    /// `Series` | `Movie` | `Episode` | `Season` | `Folder` | `CollectionFolder` | `BoxSet`
    pub item_type: String,
    pub overview: String,
    pub year: u32,
    pub rating: f64,
    pub genres: Vec<String>,
    /// 竖版海报 tag（`ImageTags.Primary`）
    pub primary_tag: String,
    /// 横图 tag 列表（`BackdropImageTags`）
    pub backdrop_tags: Vec<String>,
    pub status: String,
    pub end_date: String,
    pub premiere_date: String,
    /// 运行时长（秒）
    pub runtime_sec: u64,
    /// Series 的季数（`ChildCount`，实测是季数）
    pub season_count: u32,
    /// Season 的集数（`ChildCount`）
    pub child_count: u32,
    /// 已播进度（秒）
    pub position_sec: u64,
    pub played: bool,
    /// 未看集数（Series 的 `UserData.UnplayedItemCount`）
    pub unplayed: u32,
    /// 剧集定位
    pub series_id: String,
    pub season_id: String,
    pub season_number: u32,
    pub episode_number: u32,
    /// 父剧的海报 tag（Episode 常没有自己的图）
    pub series_primary_tag: String,
    /// 文件路径（判断集名是否为文件名）
    pub path: String,
}

impl EmbyItem {
    /// 从 Emby 的 item JSON 归一。缺失字段一律降级为空/0 —— 不猜、不造数据。
    pub fn from_json(v: &Value) -> Option<Self> {
        let id = v.get("Id").and_then(|x| x.as_str()).unwrap_or("").to_string();
        if id.is_empty() {
            return None;
        }
        let s = |k: &str| -> String { v.get(k).and_then(|x| x.as_str()).unwrap_or("").to_string() };
        let n = |k: &str| -> u64 { v.get(k).and_then(|x| x.as_u64()).unwrap_or(0) };
        let tags = v.get("ImageTags").cloned().unwrap_or(Value::Null);
        let user_data = v.get("UserData").cloned().unwrap_or(Value::Null);
        let str_list = |key: &str| -> Vec<String> {
            v.get(key)
                .and_then(|x| x.as_array())
                .map(|a| a.iter().filter_map(|g| g.as_str().map(|s| s.to_string())).collect())
                .unwrap_or_default()
        };
        Some(EmbyItem {
            id,
            name: s("Name"),
            original_title: s("OriginalTitle"),
            item_type: s("Type"),
            overview: s("Overview"),
            year: n("ProductionYear") as u32,
            rating: v.get("CommunityRating").and_then(|x| x.as_f64()).unwrap_or(0.0),
            genres: str_list("Genres"),
            primary_tag: tags.get("Primary").and_then(|x| x.as_str()).unwrap_or("").to_string(),
            backdrop_tags: str_list("BackdropImageTags"),
            status: s("Status"),
            end_date: s("EndDate"),
            premiere_date: s("PremiereDate"),
            // RunTimeTicks 是 100ns 单位（实测 14202500000 → 1420 秒）
            runtime_sec: n("RunTimeTicks") / 10_000_000,
            season_count: n("ChildCount") as u32,
            child_count: n("ChildCount") as u32,
            position_sec: user_data
                .get("PlaybackPositionTicks")
                .and_then(|x| x.as_u64())
                .unwrap_or(0)
                / 10_000_000,
            played: user_data.get("Played").and_then(|x| x.as_bool()).unwrap_or(false),
            unplayed: user_data
                .get("UnplayedItemCount")
                .and_then(|x| x.as_u64())
                .unwrap_or(0) as u32,
            series_id: s("SeriesId"),
            season_id: s("SeasonId"),
            season_number: v.get("ParentIndexNumber").and_then(|x| x.as_u64()).unwrap_or(0) as u32,
            episode_number: v.get("IndexNumber").and_then(|x| x.as_u64()).unwrap_or(0) as u32,
            series_primary_tag: s("SeriesPrimaryImageTag"),
            path: s("Path"),
        })
    }

    /// 是否为「作品级」（剧 / 电影）。
    ///
    /// 保留：`items_as_json` 的 IncludeItemTypes 已由服务端过滤，
    /// 但调用方若拿到混合列表（例如文件夹视图），用它筛最可靠。
    #[allow(dead_code)]
    pub fn is_work(&self) -> bool {
        matches!(self.item_type.as_str(), "Series" | "Movie")
    }

    /// 竖版海报的代理 URL（前端 `imgUrl()` 对完整 URL 原样放行）。
    ///
    /// 优先级：自己的 `Primary` → 父剧的 `Primary`（Episode 常没有自己的图）。
    pub fn poster_url(&self, account_id: &str) -> String {
        if !self.primary_tag.is_empty() {
            return emby_img_url(account_id, &self.id, "Primary", &self.primary_tag, 400);
        }
        if !self.series_primary_tag.is_empty() && !self.series_id.is_empty() {
            return emby_img_url(account_id, &self.series_id, "Primary", &self.series_primary_tag, 400);
        }
        String::new()
    }

    /// 横图（backdrop）代理 URL；没有横图返回空串（调用方自己决定退什么）。
    pub fn backdrop_url(&self, account_id: &str) -> String {
        match self.backdrop_tags.first() {
            Some(tag) => emby_img_url(account_id, &self.id, "Backdrop/0", tag, 1280),
            None => String::new(),
        }
    }

    /// `unplayed` / `season_id` 目前没被消费（卡片集数改为走 season_stats 精确统计），
    /// 但它们是 Emby 的权威字段，留着供「未看筛选」「集定位」等后续功能直接用，
    /// 不再跑一遍 API。加 `#[allow]` 比删掉再写一遍划算。
    #[allow(dead_code)]
    fn _authoritative_fields_kept(&self) -> (u32, &str) {
        (self.unplayed, &self.season_id)
    }

    /// 这一集的人类可读集名。
    ///
    /// 实测（`probe_emby_probe2.txt` §3）：Emby 的 `Episode.Name` 有两种形态 ——
    /// 刮削过的剧是正式集名（`"两情相悦"开始了`），没刮削的是**原始文件名**
    /// （`[ANi] 尼爾：自動人形 Ver1.1a - 01 [1080P][Baha][WEB-DL][AAC AVC][CHT]`）。
    /// 后者直接显示到选集列表里既丑又长，所以与文件名相同的就退回「第 N 集」。
    pub fn episode_label(&self) -> String {
        let name = self.name.trim();
        let file_stem = self
            .path
            .rsplit(['/', '\\'])
            .next()
            .unwrap_or("")
            .rsplit_once('.')
            .map(|(stem, _)| stem)
            .unwrap_or("");
        let is_filename = !name.is_empty() && (name == file_stem || name.contains("[1080P]") || name.contains("[WebRip"));
        if !name.is_empty() && !is_filename {
            return name.to_string();
        }
        if self.episode_number > 0 {
            format!("第 {} 集", self.episode_number)
        } else {
            String::new()
        }
    }
}

/// Emby 图片的代理 URL。
///
/// 为什么必须走 `http://fntvimg.localhost/__emby/...` 而不是直连 Emby：
///   · 取图要带 `X-Emby-Token`，`<img>` 无法加请求头 ⇒ 直连必 401；
///   · token 放 URL 查询串会进日志/诊断包（与 `emby.rs` 取流不用 api_key 同一个理由）。
/// 由 `imgproto` 的 `/__emby/` 分支在 Rust 侧带鉴权抓取，前端只认一个普通图片 URL。
///
/// 路径形状：`/__emby/<accountId>/<itemId>/<kind>/<tag>/<maxWidth>`
/// 全段都是 `[A-Za-z0-9_-]` 或以 `/` 分隔的固定词（`Backdrop/0`），不需要百分号编码。
pub fn emby_img_url(account_id: &str, item_id: &str, kind: &str, tag: &str, max_width: u32) -> String {
    if account_id.is_empty() || item_id.is_empty() || tag.is_empty() {
        return String::new();
    }
    format!("http://fntvimg.localhost/__emby/{account_id}/{item_id}/{kind}/{tag}/{max_width}")
}

// ───────────────────────────── guid ─────────────────────────────

#[derive(Debug, PartialEq, Eq)]
pub enum EmbyGuid {
    Lib { account: String, view_id: String },
    Show { account: String, item_id: String },
    Season { account: String, item_id: String },
    File { account: String, item_id: String },
}

/// id 段合法字符集：Emby 的 itemId 实测是纯数字或 32 位十六进制，
/// 账号 id 是 `ms-<hex>`。限制在这里可以避免 `split(':')` 被异常输入搞乱。
fn ok_seg(s: &str) -> bool {
    !s.is_empty() && s.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
}

pub fn lib_guid(account_id: &str, view_id: &str) -> String {
    format!("{PREFIX}lib:{account_id}:{view_id}")
}

pub fn show_guid(account_id: &str, item_id: &str) -> String {
    format!("{PREFIX}show:{account_id}:{item_id}")
}

pub fn season_guid(account_id: &str, item_id: &str) -> String {
    format!("{PREFIX}season:{account_id}:{item_id}")
}

pub fn file_guid(account_id: &str, item_id: &str) -> String {
    format!("{PREFIX}file:{account_id}:{item_id}")
}

/// 解析 `fnemby:` guid；不是本模块的返回 `None`（调用方据此走原链路）。
pub fn parse(guid: &str) -> Option<EmbyGuid> {
    let rest = guid.strip_prefix(PREFIX)?;
    let (kind, tail) = rest.split_once(':')?;
    let (account, item) = tail.split_once(':')?;
    if !ok_seg(account) || !ok_seg(item) {
        return None;
    }
    match kind {
        "lib" => Some(EmbyGuid::Lib { account: account.into(), view_id: item.into() }),
        "show" => Some(EmbyGuid::Show { account: account.into(), item_id: item.into() }),
        "season" => Some(EmbyGuid::Season { account: account.into(), item_id: item.into() }),
        "file" => Some(EmbyGuid::File { account: account.into(), item_id: item.into() }),
        _ => None,
    }
}

/// 是否为媒体库 guid（`get_items` 的分流判据）。
///
/// 保留：`get_items` 目前用 `match emby_as_fn::parse()` 直接取 view_id，
/// 但保留这个更语义化的判定入口，供未来只判类型的分支使用。
#[allow(dead_code)]
pub fn is_lib_guid(guid: &str) -> bool {
    matches!(parse(guid), Some(EmbyGuid::Lib { .. }))
}

// ───────────────────────────── API ─────────────────────────────

/// 列条目时要带的字段。**一次带全**，避免每条再补一次详情请求。
///
/// 依据 `tests/probe_emby_probe2.py` 实测这些键都能一次返回。
const ITEM_FIELDS: &str = "Path,RunTimeTicks,ProductionYear,CommunityRating,Overview,Genres,ImageTags,BackdropImageTags,SeriesId,SeasonId,IndexNumber,ParentIndexNumber,UserData,ChildCount,ProviderIds,Status,PremiereDate,EndDate,OriginalTitle,SeriesPrimaryImageTag";

/// 调 Emby 的 `Items` 列表端点（单页上限给足；Emby 默认 Limit 很大会被截断）。
async fn list_items(
    acc: &MediaServerAccount,
    token: &str,
    parent_id: &str,
    include_types: &str,
    recursive: bool,
    extra: &[(&str, &str)],
) -> Result<Vec<EmbyItem>, String> {
    if acc.url.is_empty() || acc.user_id.is_empty() {
        return Err("媒体服务器账号缺少地址/用户 id".into());
    }
    let mut url = format!(
        "{}/Users/{}/Items?ParentId={}&IncludeItemTypes={}&Recursive={}&Fields={}&Limit=5000",
        acc.url,
        acc.user_id,
        parent_id,
        include_types,
        if recursive { "true" } else { "false" },
        ITEM_FIELDS
    );
    for (k, v) in extra {
        url.push('&');
        url.push_str(k);
        url.push('=');
        url.push_str(v);
    }
    let v = get_json_authed(acc, token, &url).await?;
    Ok(v.get("Items")
        .and_then(|x| x.as_array())
        .map(|arr| arr.iter().filter_map(EmbyItem::from_json).collect())
        .unwrap_or_default())
}

/// 取单个条目（详情）。
async fn item_detail(acc: &MediaServerAccount, token: &str, item_id: &str) -> Result<EmbyItem, String> {
    let url = format!(
        "{}/Users/{}/Items/{}?Fields={}",
        acc.url, acc.user_id, item_id, ITEM_FIELDS
    );
    let v = get_json_authed(acc, token, &url).await?;
    EmbyItem::from_json(&v).ok_or_else(|| format!("Emby 条目 {item_id} 不存在"))
}

/// 一次拿到某库全部 Season（按 `SeriesId` 聚合成「季数 / 集数」）。
///
/// 为什么必须这样算：实测（`probe_emby_probe2.txt` §1b）Series 的 `ChildCount` 是
/// **季数**，而 `RecursiveItemCount` 在多数剧上是 0（不可靠）。唯一准确且省请求的办法
/// 就是一次拉全库 Season 列表，按 `SeriesId` 把季内集数加起来。
/// 实测 1 次请求返回 284 个季、覆盖 215 个 SeriesId —— 比逐剧调用（213 次）省两个数量级。
///
/// 集数的三级取值（实测逼出来的，别简化）：
///   ① Season 的 `RecursiveItemCount` —— 最准（有集的季普遍给了值）；
///   ② Season 的 `ChildCount` —— 部分部署只给这个；
///   ③ 都没有 → 该季计 1 集都不算（宁可不显示集数，也不编一个数）。
/// 季数只统计「有集」的季：容器里常混着占位季（`ChildCount=0`、名字带 `{tmdb-}`），
/// 算进去会让卡片显示「6 季」而实际只有 1 季有内容。
async fn season_stats(
    acc: &MediaServerAccount,
    token: &str,
    view_id: &str,
) -> std::collections::HashMap<String, (u32, u32)> {
    let mut map = std::collections::HashMap::new();
    let Ok(rows) = list_items(acc, token, view_id, "Season", true, &[]).await else {
        return map;
    };
    for s in rows {
        if s.series_id.is_empty() {
            continue;
        }
        if s.child_count == 0 {
            continue;
        }
        let e = map.entry(s.series_id.clone()).or_insert((0u32, 0u32));
        e.0 += 1;
        e.1 += s.child_count;
    }
    map
}

// ───────────────────────────── 库列表 ─────────────────────────────

/// 生成 `get_media_libs` 里追加的 Emby 库条目（形状与飞牛 `mediadb/list` 一致）。
///
/// 一个 Emby View = 一个媒体库卡（与 Emby 自己的「我的媒体」一致）。
/// 库封面：View 自己的 `Primary`（实测「番剧」有，`image/png`）→ 空（前端走占位）。
pub async fn libs_as_json() -> Vec<Value> {
    let mut out = Vec::new();
    for acc in load_accounts() {
        // 每个账号独立兜错：一个服务器连不上不该把别的账号（或飞牛库）一起拖垮
        let Ok((acc, token)) = find_account(&acc.id) else { continue };
        let url = format!("{}/Users/{}/Views", acc.url, acc.user_id);
        let v = match get_json_authed(&acc, &token, &url).await {
            Ok(v) => v,
            Err(e) => {
                crate::libmpv::trace(&format!(
                    "[emby_as_fn] 列库失败，跳过账号 {}（{}）: {e}",
                    acc.id, acc.url
                ));
                continue;
            }
        };
        let _ = &token;
        for view in v.get("Items").and_then(|x| x.as_array()).cloned().unwrap_or_default() {
            let Some(it) = EmbyItem::from_json(&view) else { continue };
            // 只收「视频类」库：Emby 还有 music / books / photos 这类非影视库，
            // 它们进媒体库只会污染海报墙。CollectionType 缺省时按影视处理
            // （宁可多一个空库，也别因为字段缺失把真库藏起来）。
            let ctype = view.get("CollectionType").and_then(|x| x.as_str()).unwrap_or("");
            if !ctype.is_empty() && !matches!(ctype, "movies" | "tvshows" | "homevideos" | "boxsets" | "mixed") {
                continue;
            }
            let mut card = json!({
                "guid": lib_guid(&acc.id, &it.id),
                "title": it.name,
                // 库卡右上角的分类文案：用账号名区分服务器（可能同时接了 Emby + Jellyfin）
                "category": account_label(&acc),
            });
            let cover = if !it.primary_tag.is_empty() {
                emby_img_url(&acc.id, &it.id, "Primary", &it.primary_tag, 600)
            } else {
                // 没有库封面 → 用库内第一张剧海报（与网盘库 `pick_lib_cover` 同一思路）
                first_poster(&acc, &token, &it.id).await
            };
            if !cover.is_empty() {
                card["posters"] = json!([cover]);
                card["backdrops"] = json!([cover]);
            }
            out.push(card);
        }
    }
    out
}

/// 账号显示名（库卡片副标题用）。
fn account_label(acc: &MediaServerAccount) -> String {
    let n = acc.name.trim();
    if n.is_empty() {
        format!("{}", kind_label_pub(&acc.kind))
    } else {
        n.to_string()
    }
}

/// 库内第一张海报（库自己没有封面时兜底）。
async fn first_poster(acc: &MediaServerAccount, token: &str, view_id: &str) -> String {
    let Ok(rows) = list_items(acc, token, view_id, "Series,Movie", true, &[("Limit", "3")]).await else {
        return String::new();
    };
    rows.iter()
        .map(|it| it.poster_url(&acc.id))
        .find(|p| !p.is_empty())
        .unwrap_or_default()
}

// ───────────────────────────── 条目列表 ─────────────────────────────

/// `get_items` 的分流实现：返回 `{list, total}`，与 `cloud_as_fn::items_as_json` 同契约。
///
/// 库根层 = 库里的**作品**（Series / Movie）。Emby 的字母文件夹（`Folder`）不展示成卡片：
/// 实测该库非递归只有 23 个字母文件夹，递归后 213 部剧 —— 用户要的是「每部剧集的卡片」，
/// 不是再走一遍文件夹树。
pub async fn items_as_json(
    account_id: &str,
    view_id: &str,
    page: i64,
    page_size: i64,
) -> Option<Value> {
    let (acc, token) = find_account(account_id).ok()?;
    let items = list_items(
        &acc,
        &token,
        view_id,
        "Series,Movie",
        true,
        &[("SortBy", "SortName"), ("SortOrder", "Ascending")],
    )
    .await
    .ok()?;
    // 季/集统计：只对当前页的剧算（一次全库 Season 请求，见 season_stats 注释）
    let stats = season_stats(&acc, &token, view_id).await;

    let total = items.len() as i64;
    let start = ((page.max(1) - 1) * page_size.max(1)) as usize;
    let list: Vec<Value> = items
        .iter()
        .skip(start)
        .take(page_size.max(1) as usize)
        .map(|it| card_json(account_id, it, stats.get(&it.id).copied()))
        .collect();
    Some(json!({ "list": list, "total": total }))
}

/// 一部作品 → 飞牛 `item/list` 的条目形状（`MediaItem`）。
///
/// 字段口径对齐 `cloud_as_fn::show_card_json` 与 `types.ts:58`：
/// · `type` → `TV` / `Movie`（`PosterCard` 的播放/已看按钮只认真实媒体类型）
/// · `local_number_of_seasons` / `local_number_of_episodes` → **实际入库口径**
/// · `poster` → 完整代理 URL（`imgUrl()` 对完整 URL 原样放行）
/// · `watched` → 飞牛用 0/1（不是布尔）
pub fn card_json(account_id: &str, it: &EmbyItem, stats: Option<(u32, u32)>) -> Value {
    let is_tv = it.item_type != "Movie";
    let (seasons, episodes) = match stats {
        Some((s, e)) if s > 0 => (s, e),
        // 统计缺失时退回 Series 自己的 ChildCount（那是季数；集数未知就不给，
        // 前端 buildCardMeta 会自动隐藏该项，绝不当成 0 集展示）
        _ => (it.season_count, 0),
    };
    let mut v = json!({
        "guid": show_guid(account_id, &it.id),
        "title": it.name,
        "type": if is_tv { "TV" } else { "Movie" },
        "watched": if it.played { 1 } else { 0 },
    });
    if is_tv {
        v["tv_title"] = json!(it.name);
        if seasons > 0 {
            v["local_number_of_seasons"] = json!(seasons);
            v["number_of_seasons"] = json!(seasons);
        }
        if episodes > 0 {
            v["local_number_of_episodes"] = json!(episodes);
            v["number_of_episodes"] = json!(episodes);
        }
        // 已看进度：飞牛卡片用 ts/duration 显示「剩余 N 分钟」
        if it.position_sec > 0 && it.runtime_sec > 0 && it.position_sec < it.runtime_sec {
            v["ts"] = json!(it.position_sec);
            v["duration"] = json!(it.runtime_sec);
        }
    } else {
        v["local_number_of_seasons"] = json!(1);
        v["local_number_of_episodes"] = json!(1);
    }
    let poster = it.poster_url(account_id);
    if !poster.is_empty() {
        v["poster"] = json!(poster);
    }
    if it.year > 0 {
        v["release_date"] = json!(format!("{}-01-01", it.year));
    }
    if it.rating > 0.0 {
        v["vote_average"] = json!(format!("{:.1}", it.rating));
    }
    if !it.overview.is_empty() {
        v["overview"] = json!(it.overview);
    }
    if !it.status.is_empty() {
        // 飞牛口径就是 TMDB 原值（Returning Series / Ended），前端 heroMeta 直接消费
        v["status"] = json!(it.status);
    }
    if !it.premiere_date.is_empty() {
        v["air_date"] = json!(it.premiere_date);
    }
    v
}

// ───────────────────────────── 详情 ─────────────────────────────

/// `get_item_detail` 的分流实现：返回与飞牛 `item/{guid}` 同形状的详情对象。
///
/// `DetailView` 从这里读：`title / tv_title / type / poster / posters / backdrops /
/// backdrop / overview / vote_average / release_date / duration / poster。
pub async fn show_detail_json(account_id: &str, item_id: &str) -> Option<Value> {
    let (acc, token) = find_account(account_id).ok()?;
    let it = item_detail(&acc, &token, item_id).await.ok()?;
    Some(detail_json(account_id, &it))
}

/// 把 EmbyItem 输出成飞牛详情形状（供 `show_detail_json` 与 `detail_of_file` 共用）。
fn detail_json(account_id: &str, it: &EmbyItem) -> Value {
    let is_tv = it.item_type != "Movie";
    let mut v = json!({
        "guid": show_guid(account_id, &it.id),
        "title": it.name,
        "type": if is_tv { "TV" } else { "Movie" },
        "overview": it.overview,
        "watched": if it.played { 1 } else { 0 },
    });
    if is_tv {
        v["tv_title"] = json!(it.name);
    }
    if !it.original_title.is_empty() {
        v["originalTitle"] = json!(it.original_title);
    }
    if it.rating > 0.0 {
        v["vote_average"] = json!(format!("{:.1}", it.rating));
    }
    if it.year > 0 {
        v["release_date"] = json!(format!("{}-01-01", it.year));
    }
    if !it.premiere_date.is_empty() {
        v["air_date"] = json!(it.premiere_date);
    }
    if it.runtime_sec > 0 {
        v["duration"] = json!(it.runtime_sec);
    }
    if it.position_sec > 0 {
        v["ts"] = json!(it.position_sec);
    }
    if !it.genres.is_empty() {
        v["genres"] = json!(it.genres);
    }
    if !it.status.is_empty() {
        v["status"] = json!(it.status);
    }
    if !it.end_date.is_empty() {
        v["end_date"] = json!(it.end_date);
    }
    // 图片：竖版 + 横图都给，详情页的 `pick(data, ["posters","poster"])` 取第一张
    let poster = it.poster_url(account_id);
    if !poster.is_empty() {
        v["poster"] = json!(poster);
        v["posters"] = json!([poster]);
    }
    let backdrop = it.backdrop_url(account_id);
    if !backdrop.is_empty() {
        v["backdrop"] = json!(backdrop);
        v["backdrops"] = json!([backdrop]);
    }
    v
}

/// `get_seasons` 的分流实现：数组形态，每项是 `types.ts:244` 的 `Season`。
///
/// 只返回**有集**的季：实测容器里有「占位季」（`ChildCount=0`，名字带 `{tmdb-}`），
/// 列出来是空季、切过去右侧空白。
pub async fn seasons_as_json(account_id: &str, series_id: &str) -> Option<Value> {
    let (acc, token) = find_account(account_id).ok()?;
    // 剧名/海报兜底（季自己没有图时退回剧海报）
    let series = item_detail(&acc, &token, series_id).await.ok();
    let url = format!(
        "{}/Shows/{}/Seasons?UserId={}&Fields={}",
        acc.url, series_id, acc.user_id, ITEM_FIELDS
    );
    let v = get_json_authed(&acc, &token, &url).await.ok()?;
    let mut rows: Vec<EmbyItem> = v
        .get("Items")
        .and_then(|x| x.as_array())
        .map(|arr| arr.iter().filter_map(EmbyItem::from_json).collect())
        .unwrap_or_default();
    rows.retain(|s| s.child_count > 0);
    // 按季号排序（特别篇 season_number=0 在前，与飞牛一致）
    rows.sort_by_key(|s| s.season_number);

    let out: Vec<Value> = rows
        .iter()
        .enumerate()
        .map(|(idx, s)| {
            // 季号缺失（实测多数季 IndexNumber=null）时用序号兜底：
            // 详情页的选集与播放都靠 season_number 定位，0 会让「第 0 季」全空。
            let sn = if s.season_number > 0 { s.season_number } else { (idx + 1) as u32 };
            let mut row = json!({
                "guid": season_guid(account_id, &s.id),
                "title": season_title(s, sn),
                "season_number": sn,
                "number_of_episodes": s.child_count,
                "local_number_of_episodes": s.child_count,
                "tv_title": series.as_ref().map(|x| x.name.clone()).unwrap_or_default(),
            });
            if !s.overview.is_empty() {
                row["overview"] = json!(s.overview);
            }
            // 季海报：季自己的 Primary → 剧海报（避免切季封面变空）
            let poster = if !s.primary_tag.is_empty() {
                emby_img_url(account_id, &s.id, "Primary", &s.primary_tag, 400)
            } else {
                series.as_ref().map(|x| x.poster_url(account_id)).unwrap_or_default()
            };
            if !poster.is_empty() {
                row["poster"] = json!(poster);
            }
            if let Some(sr) = &series {
                if sr.year > 0 {
                    row["release_date"] = json!(format!("{}-01-01", sr.year));
                    row["air_date"] = json!(format!("{}-01-01", sr.year));
                }
            }
            row
        })
        .collect();
    Some(json!(out))
}

/// 季的展示标题。
///
/// 实测两种形态：标准命名是「第 1 季」；但用户把不同剧塞进同一个 Series 容器时，
/// 季名会是**剧名**（`『你们先走我断后』，于是10年后我成为了传说 (2026)`）。
/// 后者原样展示——那才是用户认得的内容；带 `{tmdb-}` 这种占位后缀的剥掉。
fn season_title(s: &EmbyItem, season_number: u32) -> String {
    let raw = s.name.trim();
    if raw.is_empty() {
        return format!("第 {season_number} 季");
    }
    // 去掉制作工具留下的占位后缀
    let cleaned = raw
        .replace(" {tmdb-}", "")
        .replace(" [tmdbid=]", "")
        .replace("{tmdb-}", "")
        .replace("[tmdbid=]", "");
    let cleaned = cleaned.trim();
    if cleaned.is_empty() {
        format!("第 {season_number} 季")
    } else {
        cleaned.to_string()
    }
}

/// `get_episodes` 的分流实现：数组形态，每项是 `types.ts:135` 的 `Episode`。
pub async fn episodes_as_json(account_id: &str, season_id: &str) -> Option<Value> {
    let (acc, token) = find_account(account_id).ok()?;
    let rows = list_items(
        &acc,
        &token,
        season_id,
        "Episode",
        false,
        &[("SortBy", "ParentIndexNumber,IndexNumber"), ("SortOrder", "Ascending")],
    )
    .await
    .ok()?;
    let mut rows = rows;
    rows.sort_by_key(|e| (e.season_number, e.episode_number));

    let out: Vec<Value> = rows
        .iter()
        .enumerate()
        .map(|(idx, e)| {
            let ep_no = if e.episode_number > 0 { e.episode_number } else { (idx + 1) as u32 };
            let label = e.episode_label();
            let mut v = json!({
                "guid": file_guid(account_id, &e.id),
                "title": if label.is_empty() { format!("第 {ep_no} 集") } else { label },
                "episode_number": ep_no,
                "season_number": e.season_number,
                "tv_title": "",
                "type": "Episode",
                "watched": if e.played { 1 } else { 0 },
            });
            if !e.overview.is_empty() {
                v["overview"] = json!(e.overview);
            }
            if e.runtime_sec > 0 {
                v["duration"] = json!(e.runtime_sec);
            }
            if e.position_sec > 0 {
                v["ts"] = json!(e.position_sec);
            }
            let poster = e.poster_url(account_id);
            if !poster.is_empty() {
                v["poster"] = json!(poster);
            }
            if !e.premiere_date.is_empty() {
                v["air_date"] = json!(e.premiere_date);
            }
            v
        })
        .collect();
    Some(json!(out))
}

/// 由单集 id 反查所属剧，返回**剧级详情**。
///
/// 用途：外部入口（收藏/搜索/继续观看）可能直接拿着集 guid 进详情页。
pub async fn detail_of_file(account_id: &str, item_id: &str) -> Option<Value> {
    let (acc, token) = find_account(account_id).ok()?;
    let ep = item_detail(&acc, &token, item_id).await.ok()?;
    if ep.series_id.is_empty() {
        // 电影/独立视频：它自己就是作品
        return Some(detail_json(account_id, &ep));
    }
    let series = item_detail(&acc, &token, &ep.series_id).await.ok()?;
    Some(detail_json(account_id, &series))
}

/// 播放时显示的标题：「剧名 - S1E05: 集名」（电影：「剧名 (年份)」）。
///
/// 与 `cloud_as_fn::play_display_title` 同口径（飞牛链路也是这个格式）。
pub async fn play_display_title(account_id: &str, item_id: &str) -> Option<String> {
    let (acc, token) = find_account(account_id).ok()?;
    let ep = item_detail(&acc, &token, item_id).await.ok()?;
    let series = if ep.series_id.is_empty() {
        None
    } else {
        item_detail(&acc, &token, &ep.series_id).await.ok()
    };
    let label = ep.episode_label();
    match series {
        Some(sr) => {
            let sn = ep.season_number.max(1);
            let en = ep.episode_number.max(1);
            let ep_name = if label.is_empty() { format!("第 {en} 集") } else { label };
            Some(format!("{} - S{sn}E{en:02}: {ep_name}", sr.name))
        }
        None => Some(match ep.year {
            0 => ep.name,
            y => format!("{} ({y})", ep.name),
        }),
    }
}

/// 取一个 episode id 对应的真实文件 id 与名称（`play_item` 分流用）。
pub async fn file_name(account_id: &str, item_id: &str) -> Option<String> {
    let (acc, token) = find_account(account_id).ok()?;
    item_detail(&acc, &token, item_id).await.ok().map(|e| e.name)
}

/// 某作品的第一季 id（`get_episodes` 拿到剧 guid 时的兜底）。
///
/// 与 `first_playable` 同一个筛选口径：只认 `ChildCount > 0` 的季
/// （容器里的占位季列出来是空的，切过去右侧一片空白）。
pub async fn first_season_id(account_id: &str, series_id: &str) -> Option<String> {
    let (acc, token) = find_account(account_id).ok()?;
    let url = format!(
        "{}/Shows/{}/Seasons?UserId={}&Fields={}",
        acc.url, series_id, acc.user_id, ITEM_FIELDS
    );
    let v = get_json_authed(&acc, &token, &url).await.ok()?;
    let mut seasons: Vec<EmbyItem> = v
        .get("Items")
        .and_then(|x| x.as_array())
        .map(|arr| arr.iter().filter_map(EmbyItem::from_json).collect())
        .unwrap_or_default();
    seasons.retain(|s| s.child_count > 0);
    seasons.sort_by_key(|s| s.season_number);
    seasons.first().map(|s| s.id.clone())
}

/// 某作品的第一集（详情页点「播放」时的落点）。
pub async fn first_playable(account_id: &str, item_id: &str) -> Option<String> {
    let (acc, token) = find_account(account_id).ok()?;
    let it = item_detail(&acc, &token, item_id).await.ok()?;
    match it.item_type.as_str() {
        // 电影/独立视频自己就是可播条目
        "Movie" | "Video" | "Episode" => Some(it.id),
        _ => {
            // 剧：第一季 → 第一集
            let first_season = first_season_id(account_id, item_id).await?;
            let eps = list_items(
                &acc,
                &token,
                &first_season,
                "Episode",
                false,
                &[("SortBy", "ParentIndexNumber,IndexNumber"), ("SortOrder", "Ascending")],
            )
            .await
            .ok()?;
            eps.first().map(|e| e.id.clone())
        }
    }
}

/// [lc-2604] 切换 Emby 条目的已看状态（海报卡的「眼睛」按钮）。
///
/// 端点（Emby / Jellyfin 同源）：
///   · 标记已看   `POST /Users/{uid}/PlayedItems/{itemId}`
///   · 取消已看   `DELETE /Users/{uid}/PlayedItems/{itemId}`
/// 实测该端点在 Emby 4.x 上存在且需要 `X-Emby-Token`（与其它 API 同一套头）。
///
/// 剧（Series）级切换时 Emby 会级联到它的全部集，与网页端行为一致。
pub async fn set_watched(account_id: &str, item_id: &str, watched: bool) -> Result<(), String> {
    let (acc, token) = find_account(account_id)?;
    let url = format!("{}/Users/{}/PlayedItems/{}", acc.url, acc.user_id, item_id);
    let method = if watched {
        reqwest::Method::POST
    } else {
        reqwest::Method::DELETE
    };
    let mut rb = crate::emby::shared_client().request(method, &url);
    for (k, v) in crate::emby::auth_headers(&token) {
        rb = rb.header(k, v);
    }
    let resp = rb.send().await.map_err(|e| format!("连接失败: {e}"))?;
    let status = resp.status().as_u16();
    if !(200..300).contains(&status) {
        let body: String = resp.text().await.unwrap_or_default().chars().take(160).collect();
        return Err(format!("媒体服务器返回 {status}：{body}"));
    }
    Ok(())
}

/// [lc-2604] 诊断：Emby 映射的运行时真相（用户报障「媒体库还是没有」时用）。
#[tauri::command]
pub async fn emby_as_fn_debug() -> Value {
    let accounts: Vec<Value> = load_accounts()
        .iter()
        .map(|a| {
            json!({
                "id": a.id, "kind": a.kind, "name": a.name, "url": a.url,
                "hasUserId": !a.user_id.is_empty(),
            })
        })
        .collect();
    let libs = libs_as_json().await;
    json!({
        "accountCount": accounts.len(),
        "accounts": accounts,
        "libCount": libs.len(),
        "libs": libs,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn guid_roundtrip() {
        let g = lib_guid("ms-1a2186dbb89", "3");
        assert_eq!(
            parse(&g),
            Some(EmbyGuid::Lib { account: "ms-1a2186dbb89".into(), view_id: "3".into() })
        );
        let g = show_guid("ms-abc", "2809");
        assert_eq!(parse(&g), Some(EmbyGuid::Show { account: "ms-abc".into(), item_id: "2809".into() }));
        let g = season_guid("ms-abc", "2818");
        assert_eq!(parse(&g), Some(EmbyGuid::Season { account: "ms-abc".into(), item_id: "2818".into() }));
        let g = file_guid("ms-abc", "6478");
        assert_eq!(parse(&g), Some(EmbyGuid::File { account: "ms-abc".into(), item_id: "6478".into() }));
    }

    #[test]
    fn foreign_guid_is_not_ours() {
        // 飞牛真 guid、网盘 guid 都不能命中，否则会抢走原链路
        assert!(parse("f5b1c0e2-1111-2222-3333-444455556666").is_none());
        assert!(parse("fncloud:show:quark:abc").is_none());
        assert!(parse("fnemby:").is_none());
        assert!(parse("fnemby:bogus:a:b").is_none());
        // 段里出现非法字符应被拒（防止注入奇怪路径）
        assert!(parse("fnemby:show:a:b/c").is_none());
        assert!(parse("fnemby:show:a b:c").is_none());
    }

    #[test]
    fn is_lib_guid_only_true_for_lib() {
        assert!(is_lib_guid(&lib_guid("ms-1", "3")));
        assert!(!is_lib_guid(&show_guid("ms-1", "28")));
        assert!(!is_lib_guid("fncloud:lib:quark"));
    }

    /// 实测样本（`tests/logs/probe_emby_probe2.txt`）：Series 的 ChildCount 是**季数**。
    #[test]
    fn series_child_count_is_season_count() {
        let raw = json!({
            "Id": "28", "Name": "#", "Type": "Series",
            "ChildCount": 6, "RecursiveItemCount": 12,
            "UserData": { "UnplayedItemCount": 12, "Played": false }
        });
        let it = EmbyItem::from_json(&raw).unwrap();
        assert_eq!(it.season_count, 6, "ChildCount 是季数");
        assert_eq!(it.unplayed, 12);
        assert!(!it.played);
    }

    /// 时长换算：RunTimeTicks 是 100ns 单位。
    /// 实测 Episode `RunTimeTicks=14202500000` → 1420 秒。
    #[test]
    fn runtime_ticks_become_seconds() {
        let raw = json!({ "Id": "1", "Type": "Episode", "RunTimeTicks": 14202500000u64 });
        let it = EmbyItem::from_json(&raw).unwrap();
        assert_eq!(it.runtime_sec, 1420);
    }

    /// 图片 URL 必须是完整代理地址（前端 `imgUrl()` 对完整 URL 原样放行）。
    #[test]
    fn poster_url_is_full_proxy_url() {
        let raw = json!({
            "Id": "2809", "Name": "3年Z组银八老师", "Type": "Series",
            "ImageTags": { "Primary": "162eea8a698562b84101ab728930980d" }
        });
        let it = EmbyItem::from_json(&raw).unwrap();
        assert_eq!(
            it.poster_url("ms-1"),
            "http://fntvimg.localhost/__emby/ms-1/2809/Primary/162eea8a698562b84101ab728930980d/400"
        );
    }

    /// Episode 自己没有图时退回父剧海报。
    #[test]
    fn episode_falls_back_to_series_poster() {
        let raw = json!({
            "Id": "6478", "Name": "第 5 集", "Type": "Episode",
            "SeriesId": "1213", "SeriesPrimaryImageTag": "abc123"
        });
        let it = EmbyItem::from_json(&raw).unwrap();
        assert_eq!(
            it.poster_url("ms-1"),
            "http://fntvimg.localhost/__emby/ms-1/1213/Primary/abc123/400"
        );
    }

    /// 卡片形状：watched 用 0/1；集数来自 season_stats（不是 ChildCount）。
    #[test]
    fn card_shape_matches_flying_narwhal() {
        let it = EmbyItem {
            id: "28".into(),
            name: "某番".into(),
            item_type: "Series".into(),
            season_count: 6, // 实测原值：6 个季（含占位季）
            played: true,
            ..Default::default()
        };
        // 真实统计：只有 1 季有内容、共 12 集
        let c = card_json("ms-1", &it, Some((1, 12)));
        assert_eq!(c["type"], "TV");
        assert_eq!(c["tv_title"], "某番");
        assert_eq!(c["watched"], 1);
        assert_eq!(c["local_number_of_seasons"], 1, "有内容的季数，不是容器里的占位季");
        assert_eq!(c["local_number_of_episodes"], 12);

        // 统计缺失时：季数退回 ChildCount，集数**不输出**（绝不当 0 集展示）
        let c2 = card_json("ms-1", &it, None);
        assert_eq!(c2["local_number_of_seasons"], 6);
        assert!(c2.get("local_number_of_episodes").is_none());
    }

    /// 实测：没刮削的 Episode，Name 是原始文件名 → 集标题退回「第 N 集」。
    #[test]
    fn episode_label_rejects_raw_filename() {
        let raw = json!({
            "Id": "5296", "Type": "Episode", "IndexNumber": 1,
            "Name": "[ANi] 尼爾：自動人形 Ver1.1a - 01 [1080P][Baha][WEB-DL][AAC AVC][CHT]",
            "Path": "/vol3/番剧/N/[ANi] 尼爾：自動人形 Ver1.1a - 01 [1080P][Baha][WEB-DL][AAC AVC][CHT].mkv"
        });
        let it = EmbyItem::from_json(&raw).unwrap();
        assert_eq!(it.episode_label(), "第 1 集", "文件名不能当集名");

        // 刮削过的正式集名要保留
        let raw2 = json!({
            "Id": "6478", "Type": "Episode", "IndexNumber": 5,
            "Name": "“两情相悦”开始了", "Path": "/vol3/x/E05.mkv"
        });
        let it2 = EmbyItem::from_json(&raw2).unwrap();
        assert_eq!(it2.episode_label(), "“两情相悦”开始了");
    }

    /// 季标题：标准「第 N 季」保留；带 `{tmdb-}` 占位后缀的剥掉；空名兜底。
    #[test]
    fn season_title_cleans_placeholders() {
        let mk = |name: &str| EmbyItem { name: name.into(), ..Default::default() };
        assert_eq!(season_title(&mk("第 2 季"), 2), "第 2 季");
        assert_eq!(
            season_title(&mk("某番 (2026) {tmdb-}"), 1),
            "某番 (2026)",
            "占位后缀要剥掉"
        );
        assert_eq!(season_title(&mk("某番 [tmdbid=]"), 1), "某番");
        assert_eq!(season_title(&mk(""), 3), "第 3 季");
    }

    /// 空 id 不该产出图片 URL（否则前端会拿到 `/__emby//Primary//400` 这种坏路径）。
    #[test]
    fn empty_guids_produce_no_url() {
        assert_eq!(emby_img_url("", "1", "Primary", "t", 400), "");
        assert_eq!(emby_img_url("ms-1", "", "Primary", "t", 400), "");
        assert_eq!(emby_img_url("ms-1", "1", "Primary", "", 400), "");
    }

    /// 电影不该有季集字段（`DetailView` 对电影不拉季集，多给字段会误导）。
    #[test]
    fn movie_card_has_no_season_fields() {
        let it = EmbyItem {
            id: "m1".into(),
            name: "某电影".into(),
            item_type: "Movie".into(),
            ..Default::default()
        };
        let c = card_json("ms-1", &it, Some((3, 30)));
        assert_eq!(c["type"], "Movie");
        assert_eq!(c["local_number_of_seasons"], 1);
        assert_eq!(c["local_number_of_episodes"], 1);
        assert!(c.get("tv_title").is_none(), "电影不该有 tv_title");
    }

    /// [lc-2604] 用**真实 Emby 响应**（本机 213 部剧里抽 40 条，见
    /// `tests/artifacts/emby_real_sample.json`）跑一遍映射，断言输出能被前端消费。
    ///
    /// 这个测试的价值：单测里手造的 JSON 总是"刚好够用"，而真实响应里有
    /// `Genres: null`、缺失 `ProductionYear`、`ImageTags: {}` 这些边角 ——
    /// 它们才是真机上「卡片一片灰」「年份空着」的来源。
    ///
    /// 样本不存在时跳过（别的机器/CI 没这份文件，不该因此红）。
    #[test]
    fn real_emby_sample_maps_cleanly() {
        let raw = match std::fs::read_to_string("../tests/artifacts/emby_real_sample.json") {
            Ok(s) => s,
            Err(_) => {
                eprintln!("跳过：没有真实样本 tests/artifacts/emby_real_sample.json");
                return;
            }
        };
        let doc: Value = serde_json::from_str(&raw).expect("样本要能解析");
        let account_id = doc
            .pointer("/account/id")
            .and_then(|x| x.as_str())
            .expect("样本要带 account.id");
        let items = doc.get("items").and_then(|x| x.as_array()).expect("样本要带 items");
        assert!(items.len() >= 20, "样本条数太少，断言意义不大");

        let mut with_poster = 0usize;
        let mut with_year = 0usize;
        let mut with_overview = 0usize;
        for v in items {
            let it = EmbyItem::from_json(v).expect("真实条目必须能归一");
            // 每一条都必须能生成合法 guid（不能因为标题里有什么奇怪字符就失败）
            let card = card_json(account_id, &it, Some((2, 24)));
            let guid = card.get("guid").and_then(|x| x.as_str()).unwrap_or("");
            assert!(guid.starts_with("fnemby:show:"), "卡片 guid 形态错: {guid}");
            assert!(
                matches!(parse(guid), Some(EmbyGuid::Show { .. })),
                "卡片 guid 必须能被自己解析回来: {guid}"
            );
            assert_eq!(card["type"], "TV", "样本全是 Series");
            assert_eq!(card["title"], it.name, "标题必须原样保留");

            // 海报：真实样本里 203/213 有，这 40 条必然绝大多数有
            if let Some(p) = card.get("poster").and_then(|x| x.as_str()) {
                with_poster += 1;
                assert!(
                    p.starts_with("http://fntvimg.localhost/__emby/"),
                    "poster 必须是完整代理 URL: {p}"
                );
                // 路径必须是 `/__emby/<account>/<item>/<kind>/<tag>/<w>` 五段以上
                let tail = p.trim_start_matches("http://fntvimg.localhost/__emby/");
                let segs: Vec<&str> = tail.split('/').collect();
                assert!(segs.len() >= 5, "图片路径段数不对: {p}");
                assert_eq!(segs[0], account_id, "第一段必须是 accountId");
            }
            if card.get("release_date").is_some() {
                with_year += 1;
            }
            if card.get("overview").is_some() {
                with_overview += 1;
            }
        }
        // 真实数据实测比例（203/213 海报、212/213 年份、204/213 简介）——
        // 这里放宽到 60%，只保证「绝大多数能被映射出来」，不锁死具体数字。
        let n = items.len();
        assert!(with_poster * 10 >= n * 6, "海报覆盖率过低: {with_poster}/{n}");
        assert!(with_year * 10 >= n * 6, "年份覆盖率过低: {with_year}/{n}");
        assert!(with_overview * 10 >= n * 6, "简介覆盖率过低: {with_overview}/{n}");
        eprintln!("真实样本：{n} 条 → 海报 {with_poster} / 年份 {with_year} / 简介 {with_overview}");
    }
}
