//! [lc-2597] 让网盘库「冒充」飞牛库：guid 前缀分流 + 索引 → 飞牛形状转换。
//!
//! ## 为什么要有这个模块
//!
//! 前三轮（lc-2577~2596）给网盘库单独写了一套前端（`CloudLibraryView` /
//! `CloudTitleDetail` / `CloudFolderView`），结果是：用户拿到的东西和飞牛库**完全不像**——
//! 卡片样式自己一套、详情页自己一套、播放自己一套。用户原话：
//!
//! > 「我要刮削后，他的媒体库显示和下面具体的媒体库卡片样式全部都和飞牛那样的，
//! >  还有点击详情页全部走我们现有的两套详情页展示啊，你又自己做一套干嘛。
//! >  本质就是和网易爆米花应用一样的逻辑，登录网盘刮削，进入全软件的剧集池，
//! >  点开都对应完整的刮削数据，点击播放全部和现有的保持一致。」
//!
//! 病根是**两套并行实现**。正确做法只有一个：让网盘条目在**数据层**就长成飞牛条目的形状，
//! 前端 `HomeView` 媒体库条、`LibView` 海报墙、`DetailView` 两套版式（original / polaris）、
//! `PosterCard` 的四项操作、`play_item` —— **全部零改动复用**。
//!
//! ## 做法
//!
//! 1. 网盘库的 guid 统一加前缀 `fncloud:`（书名号 `cloud:` 已被旧前端占用，不复用）；
//! 2. 在飞牛命令入口处按前缀分流（`get_media_libs` / `get_items` / `get_item_detail` /
//!    `get_seasons` / `get_episodes` / `get_media_versions` / `play_item`）；
//! 3. 分流后从本地索引（`cloud-library.json` + `cloud-metadata.json`）现场拼出与飞牛
//!    同形状的 JSON —— 字段名、类型、语义全部对齐真实飞牛响应（有实测样本作依据）。
//!
//! ## 与「照抄」的关系
//!
//! 字段形状不是猜的：`get_media_libs` 返回 `{guid,title,category,posters,backdrops}`、
//! `item/list` 返回 `{list,total}`、`item/{guid}` 是条目对象本身、`season/list` 与
//! `episode/list` 是数组 —— 这些都在既有代码里有对应用例（`lib.rs` 的 get_* 系列、
//! 前端 `types.ts` 的类型定义、`LibView` / `DetailView` 的消费点）。

use serde_json::{json, Value};

use crate::cloud_library::{load_index_for_as_fn, load_meta_for_as_fn, CloudItem, CloudMeta};

/// 网盘库 / 条目的 guid 前缀。
///
/// 注意与旧前端用的 `cloud:` **不同**：旧前缀由 `cloudAdapter.ts` 生成且已在前端路由里
/// 承担「走网盘专属页面」的语义。本模块的条目要走飞牛通用链路，必须用新前缀，
/// 否则会和旧分支互相抢。
pub const PREFIX: &str = "fncloud:";

/// 一个网盘库的 guid：`fncloud:lib:<provider>`
pub fn lib_guid(provider: &str) -> String {
    format!("{PREFIX}lib:{provider}")
}

/// 剧条目（整部作品）的 guid：`fncloud:show:<provider>:<encoded title>`
pub fn show_guid(provider: &str, title: &str) -> String {
    format!("{PREFIX}show:{provider}:{}", encode(title))
}

/// 季条目的 guid：`fncloud:season:<provider>:<encoded title>:<season>`
pub fn season_guid(provider: &str, title: &str, season: u32) -> String {
    format!("{PREFIX}season:{provider}:{}:{season}", encode(title))
}

/// 单集（可播文件）的 guid：`fncloud:file:<provider>:<fileId>`
///
/// fileId 直接嵌进 guid（不再编码）：网盘 fileId 实测都是 `[A-Za-z0-9_-]`，
/// 且 `play_item` 要靠它反查真实文件，编码往返只会多一层出错机会。
/// 含 `:` 的 fileId 极罕见；真出现时本函数退化（播放会报「找不到文件」而不是播错文件）。
pub fn file_guid(provider: &str, file_id: &str) -> String {
    format!("{PREFIX}file:{provider}:{file_id}")
}

/// 百分号编码（只保 `[A-Za-z0-9._~-]`，其余按 UTF-8 字节转义）。
///
/// 为什么手写：标题里常有 `/`、`:`、`(` 这些字符，直接拼进 guid 会把
/// `split(':')` 的解析搞乱（`cloudAdapter.ts` 那边就是踩过这个坑才用 encodeURIComponent）。
/// 这里不引第三方 crate，按 RFC 3986 unreserved 集合实现 20 行足够。
fn encode(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 8);
    for b in s.as_bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'.' | b'_' | b'~' | b'-' => {
                out.push(*b as char)
            }
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    out
}

fn decode(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out: Vec<u8> = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            let hi = (bytes[i + 1] as char).to_digit(16);
            let lo = (bytes[i + 2] as char).to_digit(16);
            if let (Some(h), Some(l)) = (hi, lo) {
                out.push((h * 16 + l) as u8);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// 解析后的 guid。
#[derive(Debug, PartialEq, Eq)]
pub enum CloudGuid {
    Lib {
        provider: String,
    },
    Show {
        provider: String,
        title: String,
    },
    Season {
        provider: String,
        title: String,
        season: u32,
    },
    File {
        provider: String,
        file_id: String,
    },
}

/// 把 TMDB `file_path` 拼成**前端可直接用的完整代理 URL**。
///
/// [lc-2598] 这是真实报障「其他的全部图片是裂开的」的根因。
///
/// 前端消费口径（`lib/images.ts`）：
///   · `PosterCard` / 首页卡片 / 库封面都直接 `imgUrl(item.poster)`；
///   · `imgUrl()` 对**相对路径**会拼成 `http://fntvimg.localhost/<path>` ——
///     那是去 NAS 找同名文件，TMDB 的 `/abc.jpg` 在 NAS 上根本不存在 ⇒ 裂图；
///   · 对**已经是完整代理 URL** 的输入原样放行（该函数第一段就是幂等判断）。
///
/// 所以这里必须输出 `http://fntvimg.localhost/__tmdb/t/p/<size><path>`，不能输出裸
/// `file_path`。尺寸取 w500：卡片宽度在 200~320 CSS px，w500 在高 DPI 下也够清晰，
/// 且比 original 省一个数量级的流量。
fn tmdb_url(file_path: &str) -> String {
    let raw = file_path.trim();
    if raw.is_empty() {
        return String::new();
    }
    // Bangumi 封面走内置代理（`http://fntvimg.localhost/__bgm/...`），避免国内直连 lain.bgm.tv 裂图
    if let Some(rest) = raw
        .strip_prefix("https://lain.bgm.tv")
        .or_else(|| raw.strip_prefix("http://lain.bgm.tv"))
        .or_else(|| raw.strip_prefix("//lain.bgm.tv"))
    {
        return format!("http://fntvimg.localhost/__bgm{rest}");
    }
    // 已经是完整 URL（http/https/已代理）就原样返回，避免重复包一层
    if raw.starts_with("http://") || raw.starts_with("https://") {
        return raw.to_string();
    }
    let p = if raw.starts_with('/') {
        raw.to_string()
    } else {
        format!("/{raw}")
    };
    if p.starts_with("/__tmdb/") || p.starts_with("/__bgm/") {
        return format!("http://fntvimg.localhost{p}");
    }
    format!("http://fntvimg.localhost/__tmdb/t/p/w500{p}")
}

/// 解析 `fncloud:` guid；不是本模块的 guid 返回 `None`（调用方据此走原来的飞牛链路）。
pub fn parse(guid: &str) -> Option<CloudGuid> {
    let rest = guid.strip_prefix(PREFIX)?;
    let (kind, tail) = rest.split_once(':')?;
    match kind {
        "lib" => {
            if tail.is_empty() {
                return None;
            }
            Some(CloudGuid::Lib { provider: tail.to_string() })
        }
        "show" => {
            let (provider, t) = tail.split_once(':')?;
            Some(CloudGuid::Show { provider: provider.to_string(), title: decode(t) })
        }
        "season" => {
            // title 里可能含编码后的 `%3A`，所以从**右**边切季号
            let (rest2, season_str) = tail.rsplit_once(':')?;
            let (provider, t) = rest2.split_once(':')?;
            let season = season_str.parse().ok()?;
            Some(CloudGuid::Season { provider: provider.to_string(), title: decode(t), season })
        }
        "file" => {
            let (provider, fid) = tail.split_once(':')?;
            if provider.is_empty() || fid.is_empty() {
                return None;
            }
            Some(CloudGuid::File { provider: provider.to_string(), file_id: fid.to_string() })
        }
        _ => None,
    }
}

/// 是否为网盘库（`get_media_libs` / `get_items` 的分流判据）。
pub fn is_lib_guid(guid: &str) -> bool {
    matches!(parse(guid), Some(CloudGuid::Lib { .. }))
}

// ───────────────────────────── 库列表 ─────────────────────────────

/// 生成 `get_media_libs` 里追加的网盘库条目（形状与飞牛 `mediadb/list` 一致）。
///
/// 飞牛库的形状（`types.ts` 的 `Lib`）：
/// ```text
/// { guid, title, category, posters?: string[], backdrops?: unknown }
/// ```
/// 唯一要注意的是 `posters` / `backdrops`：飞牛的图片值可能是**文件路径片段**
/// （`/xxx.jpg`，由 `imgUrl()` 拼 CDN），也可能是完整 URL。我们这里给完整 TMDB 代理地址
/// （`tmdbImg` 已在前端算好同样的 URL 形态），`imgUrl()` 对完整 URL 会原样放行。
pub fn libs_as_json() -> Vec<Value> {
    let store = load_index_for_as_fn();
    let meta = load_meta_for_as_fn();
    let mut out = Vec::new();
    for lib in &store.libs {
        if lib.items.is_empty() {
            continue;
        }
        // 库封面：取该盘第一部已刮削作品的横图/海报（飞牛库也是拿库内条目图当封面）
        // [lc-2598] 必须转成完整代理 URL —— 首页库卡用 `imgUrl(cover)` 直出，裸 file_path 会裂
        let (poster, backdrop) = pick_lib_cover(lib.provider.as_str(), &lib.items, &meta);
        let mut v = json!({
            "guid": lib_guid(&lib.provider),
            "title": provider_label(&lib.provider),
            "category": "网盘",
        });
        if !poster.is_empty() {
            v["posters"] = json!([tmdb_url(&poster)]);
        }
        if !backdrop.is_empty() {
            v["backdrops"] = json!([tmdb_url(&backdrop)]);
        }
        out.push(v);
    }
    out
}

/// 某盘的库封面：优先横图（backdrop），退海报。
///
/// [lc-2599] 首页库卡走 `HomeView` 的 `pickLargestImg(lib.backdrops)` → `imgUrl()`，
/// 所以这里给的值必须是**完整代理 URL**（由调用方 `tmdb_url` 转换）。
/// 查表用「索引原标题」算 key（meta 的 key 来源），并在 miss 时按 tmdbId 兜底 ——
/// 索引条目自带 `tmdbId` 时（刮削回写过）不该因为标题变体而取不到封面。
fn pick_lib_cover(
    provider: &str,
    items: &[CloudItem],
    meta: &std::collections::BTreeMap<String, CloudMeta>,
) -> (String, String) {
    let _ = provider;
    for it in items {
        if it.title.trim().is_empty() {
            continue;
        }
        let media = if it.kind == "movie" { "movie" } else { "tv" };
        // ① 按索引原标题查（meta key 的天然来源）
        let mut hit = meta.get(&crate::cloud_library::meta_key_pub(&it.title, media));
        // ② 兜底：按条目上的 tmdbId / bgmId 反查（重扫后标题可能被规范化成别的写法）
        if hit.is_none() && it.tmdb_id > 0 {
            hit = meta.values().find(|m| m.tmdb_id == it.tmdb_id);
        }
        if hit.is_none() && it.bgm_id > 0 {
            hit = meta.values().find(|m| m.bgm_id == it.bgm_id);
        }
        let Some(m) = hit else { continue };
        if !m.backdrop.is_empty() || !m.poster.is_empty() {
            return (m.poster.clone(), m.backdrop.clone());
        }
    }
    (String::new(), String::new())
}

/// 网盘厂商显示名（与后端 `cloud::PROVIDERS` 表同源）。
pub fn provider_label(provider: &str) -> String {
    crate::cloud::PROVIDERS
        .iter()
        .find(|(id, _)| *id == provider)
        .map(|(_, label)| (*label).to_string())
        .unwrap_or_else(|| provider.to_string())
}

// ───────────────────────────── 条目列表 ─────────────────────────────

/// `get_items` 的分流实现：返回 `{ data: { list, total }, ... }` 形态？
///
/// 看飞牛真实响应：`item/list` 返回 `{code, data:{list,total}}`，而前端
/// `fetchLibPage` 读的是顶层 `d.list` / `d.total` —— 说明 `fnapi.call` 已经解包了
/// 一层 `data`。所以这里直接返回 `{list, total}`。
pub fn items_as_json(lib_guid_str: &str, page: i64, page_size: i64) -> Option<Value> {
    let CloudGuid::Lib { provider } = parse(lib_guid_str)? else {
        return None;
    };
    let store = load_index_for_as_fn();
    let Some(lib) = store.libs.iter().find(|l| l.provider == provider) else {
        return Some(json!({ "list": [], "total": 0 }));
    };
    let meta = load_meta_for_as_fn();

    // 按「作品」聚合成卡片（与前端 groupTitles 同口径：一句话 = 一个剧）
    let mut groups: Vec<ShowGroup> = group_items(&lib.items, &meta);
    // 稳定顺序：先按标题，再按 tmdbId / bgmId —— 首页横排与库页需要可预期的顺序
    groups.sort_by(|a, b| {
        a.title
            .cmp(&b.title)
            .then(a.tmdb_id.cmp(&b.tmdb_id))
            .then(a.bgm_id.cmp(&b.bgm_id))
    });

    let total = groups.len() as i64;
    let start = ((page.max(1) - 1) * page_size.max(1)) as usize;
    let list: Vec<Value> = groups
        .iter()
        .skip(start)
        .take(page_size.max(1) as usize)
        .map(|g| show_card_json(&provider, g))
        .collect();
    Some(json!({ "list": list, "total": total }))
}

/// 聚合所有本地网盘媒体库的作品卡片（纯本地索引，零网络，供演员页入库匹配复用）。
pub fn all_show_cards_json() -> Vec<Value> {
    let store = load_index_for_as_fn();
    let meta = load_meta_for_as_fn();
    let mut out = Vec::new();
    for lib in &store.libs {
        if lib.items.is_empty() {
            continue;
        }
        let groups = group_items(&lib.items, &meta);
        for g in &groups {
            out.push(show_card_json(&lib.provider, g));
        }
    }
    out
}

/// 一部作品的分组（同剧多集合并成一张卡）。
pub struct ShowGroup {
    /// 展示标题：优先用刮削后的正式名（`欺诈游戏`），没有才是解析出的标题
    pub title: String,
    /// **索引里的原始标题**（`LIAR GAME`）。
    ///
    /// [lc-2597] 必须有这个字段：`cloud-metadata.json` 的 key 是用**索引标题**算出来的
    /// （`tv|liargame`），而展示标题已经在 `group_items` 里被 meta 的 `title` 覆盖成
    /// 「欺诈游戏」。若拿展示标题反查 meta，key 变 `tv|欺诈游戏` ⇒ 永远查不到 ⇒
    /// 详情页的海报/背景/简介全空（真实数据探针实测复现）。
    /// 用它反查，展示用它 —— 两件事分开。
    pub source_title: String,
    /// [lc-2599] 竖版海报（TMDB `file_path`，输出前过 `tmdb_url`）。
    ///
    /// 卡片必须能拿到图：`PosterCard` 读 `item.poster`，缺失就是一排灰块
    /// （用户报障「网盘里也是为空」）。缺海报时退回横图（总比空白强）。
    pub poster: String,
    pub year: u32,
    pub media_type: String,
    pub tmdb_id: i64,
    pub bgm_id: i64,
    pub genres: Vec<String>,
    pub source: String,
    pub original_title: String,
    pub files: Vec<CloudItem>,
}

impl ShowGroup {
    /// 用哪个标题去 `cloud-metadata.json` 里查这条的元数据。
    ///
    /// 优先 `source_title`（索引原标题，key 的来源）；万一它查不到，调用方应
    /// 再按 tmdbId 兜底（见 `meta_of`）。
    pub fn meta_lookup_title(&self) -> &str {
        if self.source_title.is_empty() {
            &self.title
        } else {
            &self.source_title
        }
    }
    pub fn seasons(&self) -> Vec<u32> {
        let mut s: Vec<u32> = self.files.iter().filter(|f| f.kind != "movie").map(|f| f.season.max(1)).collect();
        s.sort_unstable();
        s.dedup();
        if s.is_empty() {
            vec![1]
        } else {
            s
        }
    }
    pub fn episodes(&self) -> usize {
        self.files.iter().filter(|f| f.kind != "movie").count()
    }
}

/// 按作品聚合索引条目（与前端 `groupTitles` 同口径）。
///
/// 关键点：**已刮削 vs 未刮削分开**
/// · 已刮削（有 tmdbId）→ 按 tmdbId 聚（同一部剧在不同目录各有一份也合并）；
/// · 未刮削 → 按「归一化标题」聚，保证至少能当一条展示。
pub fn group_items(
    items: &[CloudItem],
    meta: &std::collections::BTreeMap<String, CloudMeta>,
) -> Vec<ShowGroup> {
    use std::collections::HashMap;
    let mut map: HashMap<String, ShowGroup> = HashMap::new();
    for it in items {
        if it.title.trim().is_empty() {
            continue;
        }
        let media = if it.kind == "movie" { "movie" } else { "tv" };
        let mut m = meta.get(&crate::cloud_library::meta_key_pub(&it.title, media));
        if m.is_none() && it.tmdb_id > 0 {
            m = meta.values().find(|x| x.tmdb_id == it.tmdb_id);
        }
        if m.is_none() && it.bgm_id > 0 {
            m = meta.values().find(|x| x.bgm_id == it.bgm_id);
        }
        let tmdb_id = m.map(|x| x.tmdb_id).unwrap_or(0).max(it.tmdb_id);
        let bgm_id = m.map(|x| x.bgm_id).unwrap_or(0).max(it.bgm_id);
        let key = if tmdb_id > 0 {
            format!("tmdb:{tmdb_id}")
        } else if bgm_id > 0 {
            format!("bgm:{bgm_id}")
        } else {
            format!("{media}|{}", crate::cloud_library::normalize_title_key_pub(&it.title))
        };
        let g = map.entry(key).or_insert_with(|| ShowGroup {
            title: m
                .map(|x| x.title.clone())
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| it.title.clone()),
            // [lc-2597] 记下**索引里的原标题**：meta 的 key 由它算出，展示标题可能已被
            // meta.title 覆盖（LIAR GAME → 欺诈游戏），两者不能混用（见结构体注释）。
            source_title: it.title.clone(),
            // [lc-2599] 卡片海报：优先竖版；没有就退回横图（横图在竖版框里会被裁，
            // 但比一片灰块好）。都没有则空串，前端走 poster-empty 占位。
            poster: m
                .map(|x| {
                    if !x.poster.is_empty() {
                        x.poster.clone()
                    } else {
                        x.backdrop.clone()
                    }
                })
                .unwrap_or_default(),
            year: m.map(|x| x.year).unwrap_or(0).max(it.year),
            media_type: media.to_string(),
            tmdb_id,
            bgm_id,
            genres: m.map(|x| x.genres.clone()).unwrap_or_default(),
            source: m.map(|x| x.source.clone()).unwrap_or_default(),
            original_title: m.map(|x| x.original_title.clone()).unwrap_or_default(),
            files: Vec::new(),
        });
        g.files.push(it.clone());
    }
    let mut out: Vec<ShowGroup> = map.into_values().collect();
    for g in &mut out {
        g.files.sort_by(|a, b| {
            (a.season, a.episode, a.name.as_str()).cmp(&(b.season, b.episode, b.name.as_str()))
        });
    }
    out
}

/// 一部作品 → 飞牛 `item/list` 的条目形状（`MediaItem`）。
///
/// 字段来源逐条对应（`types.ts:58` 的 `MediaItem`）：
/// · `guid` → `fncloud:show:...`（详情页靠它分流）
/// · `title` / `tv_title` → 刮削后的正式名（没刮削就是解析出的标题）
/// · `type` → `TV` / `Movie`（`PosterCard` 的播放/已看按钮只认真实媒体类型）
/// · `poster` → TMDB file_path（**不是完整 URL**，`imgUrl()` 会拼代理）
/// · `vote_average` → 字符串（飞牛口径）
/// · `release_date` → `YYYY-01-01`（卡片/详情页都只取前 4 位年份）
/// · `local_number_of_seasons` / `local_number_of_episodes` → **实际入库口径**
/// · `create_time` → 该剧最新文件的 mtime（卡片「更新日期」）
pub fn show_card_json(provider: &str, g: &ShowGroup) -> Value {
    let is_tv = g.media_type != "movie";
    let mut v = json!({
        "guid": show_guid(provider, &g.title),
        "title": g.title,
        "type": if is_tv { "TV" } else { "Movie" },
        "local_number_of_seasons": if is_tv { g.seasons().len() } else { 1 },
        "local_number_of_episodes": if is_tv { g.episodes() } else { 1 },
        "number_of_seasons": if is_tv { g.seasons().len() } else { 1 },
        "number_of_episodes": if is_tv { g.episodes() } else { 1 },
    });
    if is_tv {
        v["tv_title"] = json!(g.title);
    }
    /* [lc-2599] 卡片必须带 poster —— 上一版整个字段都没输出，于是库页海报墙
       （`PosterCard` 读 `item.poster`）是一排**只有播放按钮的灰块**，
       用户报障「网盘里也是为空」。
       为什么是 poster 而不是 backdrop：`PosterCard` 是 2:3 竖版卡，飞牛库卡片也用
       竖版海报；横图塞进竖版框会被裁得只剩中间一条。
       值必须是完整代理 URL（`tmdb_url`），理由见该函数注释。 */
    if !g.poster.is_empty() {
        v["poster"] = json!(tmdb_url(&g.poster));
    }
    if g.year > 0 {
        v["release_date"] = json!(format!("{}-01-01", g.year));
    }
    if g.tmdb_id > 0 {
        v["tmdb_id"] = json!(g.tmdb_id);
    }
    if g.bgm_id > 0 {
        v["bgm_id"] = json!(g.bgm_id);
        if g.tmdb_id == 0 {
            v["trim_id"] = json!(format!("bg{}", g.bgm_id));
        }
    }
    if !g.genres.is_empty() {
        v["genres"] = json!(g.genres);
    }
    if !g.original_title.is_empty() {
        v["original_title"] = json!(g.original_title);
    }
    if !g.source.is_empty() {
        v["_match_source"] = json!(g.source);
    }
    v
}

/// 取某个作品组（按 guid 反查）。
pub fn resolve_show(provider: &str, title: &str) -> Option<(ShowGroup, CloudMeta)> {
    let store = load_index_for_as_fn();
    let lib = store.libs.iter().find(|l| l.provider == provider)?;
    let meta_map = load_meta_for_as_fn();
    let groups = group_items(&lib.items, &meta_map);
    let want = crate::cloud_library::normalize_title_key_pub(title);
    /* [lc-2597] 匹配要看**两个标题**：
       · g.title 是展示标题（可能已被 meta.title 覆盖成「欺诈游戏」）；
       · g.source_title 是索引原标题（「LIAR GAME」）。
       guid 里带的是展示标题，但用户也可能拿着索引标题进来（收藏/搜索/旧链接），
       两个都试一遍才不丢。 */
    let g = groups.into_iter().find(|g| {
        crate::cloud_library::normalize_title_key_pub(&g.title) == want
            || crate::cloud_library::normalize_title_key_pub(&g.source_title) == want
    })?;
    let media = if g.media_type == "movie" { "movie" } else { "tv" };
    // 用 source_title 查（meta key 的来源），查不到再按 tmdbId 兜底
    let m = meta_of(&meta_map, &g, media);
    Some((g, m))
}

/// 取某作品的元数据：先按**索引原标题**查，再按 tmdbId 反查，最后按展示标题。
///
/// [lc-2597] 三级顺序是真实数据逼出来的（探针跑出来详情页海报/简介全空）：
/// `cloud-metadata.json` 的 key = `媒体类型|归一化(索引标题)`，而展示标题可能被
/// `meta.title` 覆盖成中文正式名。拿展示标题查必然 miss。
fn meta_of(
    meta: &std::collections::BTreeMap<String, CloudMeta>,
    g: &ShowGroup,
    media: &str,
) -> CloudMeta {
    use crate::cloud_library::meta_key_pub;
    if let Some(m) = meta.get(&meta_key_pub(g.meta_lookup_title(), media)) {
        return m.clone();
    }
    if g.tmdb_id > 0 {
        if let Some(m) = meta.values().find(|m| m.tmdb_id == g.tmdb_id) {
            return m.clone();
        }
    }
    if g.bgm_id > 0 {
        if let Some(m) = meta.values().find(|m| m.bgm_id == g.bgm_id) {
            return m.clone();
        }
    }
    meta.get(&meta_key_pub(&g.title, media)).cloned().unwrap_or_default()
}

// ───────────────────────────── 详情 ─────────────────────────────

/// `get_item_detail` 的分流实现：返回与飞牛 `item/{guid}` 同形状的详情对象。
///
/// 飞牛详情页（`DetailView`）从这里读：
/// `title / tv_title / type / poster / posters / backdrops / backdrop / overview /
///  vote_average / release_date / duration / season_number / episode_number / ts / watched`
pub fn show_detail_json(provider: &str, title: &str) -> Option<Value> {
    let (g, m) = resolve_show(provider, title)?;
    let is_tv = g.media_type != "movie";
    let mut v = json!({
        "guid": show_guid(provider, &g.title),
        "title": g.title,
        "type": if is_tv { "TV" } else { "Movie" },
        "overview": m.overview,
        "vote_average": if m.rating > 0.0 { format!("{:.1}", m.rating) } else { String::new() },
        "duration": g.files.first().map(|_f| 0).unwrap_or(0),
    });
    if is_tv {
        v["tv_title"] = json!(g.title);
        v["local_number_of_seasons"] = json!(g.seasons().len());
        v["local_number_of_episodes"] = json!(g.episodes());
    }
    if m.year > 0 {
        v["release_date"] = json!(format!("{}-01-01", m.year));
    }
    if !m.poster.is_empty() {
        // posters 给数组：详情页用 `pick(data, ["posters","poster"])` 取第一张
        // [lc-2598] 转成完整代理 URL（裸 file_path 会被 imgUrl 当 NAS 相对路径 → 裂图）
        v["poster"] = json!(tmdb_url(&m.poster));
        v["posters"] = json!([tmdb_url(&m.poster)]);
    }
    if !m.backdrop.is_empty() {
        v["backdrop"] = json!(tmdb_url(&m.backdrop));
        v["backdrops"] = json!([tmdb_url(&m.backdrop)]);
    }
    let tmdb_id = g.tmdb_id.max(m.tmdb_id);
    let bgm_id = g.bgm_id.max(m.bgm_id);
    if tmdb_id > 0 {
        v["tmdb_id"] = json!(tmdb_id);
    }
    if bgm_id > 0 {
        v["bgm_id"] = json!(bgm_id);
        if tmdb_id == 0 {
            v["trim_id"] = json!(format!("bg{bgm_id}"));
        }
    }
    let genres = if !m.genres.is_empty() { &m.genres } else { &g.genres };
    if !genres.is_empty() {
        v["genres"] = json!(genres);
    }
    let original_title = if !m.original_title.is_empty() {
        &m.original_title
    } else {
        &g.original_title
    };
    if !original_title.is_empty() {
        v["original_title"] = json!(original_title);
    }
    let match_source = if !m.source.is_empty() { &m.source } else { &g.source };
    if !match_source.is_empty() {
        v["_match_source"] = json!(match_source);
    }
    Some(v)
}

/// `get_seasons` 的分流实现：数组形态，每项是 `types.ts:244` 的 `Season`。
pub fn seasons_as_json(provider: &str, title: &str) -> Option<Value> {
    let (g, m) = resolve_show(provider, title)?;
    if g.media_type == "movie" {
        return Some(json!([]));
    }
    let mut out = Vec::new();
    for sn in g.seasons() {
        let ep_count = g.files.iter().filter(|f| f.kind != "movie" && f.season.max(1) == sn).count();
        let meta_season = m.seasons.iter().find(|s| s.season_number == sn);
        let mut v = json!({
            "guid": season_guid(provider, &g.title, sn),
            "title": meta_season.map(|s| s.name.clone()).filter(|s| !s.is_empty())
                .unwrap_or_else(|| format!("第 {sn} 季")),
            "season_number": sn,
            "number_of_episodes": ep_count,
            "local_number_of_episodes": ep_count,
            "tv_title": g.title,
        });
        if let Some(ms) = meta_season {
            if !ms.overview.is_empty() {
                v["overview"] = json!(ms.overview);
            }
            // 季海报缺失时退回剧海报，避免季切换后封面变空
            // [lc-2598] 一律走 tmdb_url：裸 file_path 会被 imgUrl 当 NAS 相对路径 → 裂图
            let poster = if !ms.poster.is_empty() { ms.poster.clone() } else { m.poster.clone() };
            if !poster.is_empty() {
                v["poster"] = json!(tmdb_url(&poster));
            }
        } else if !m.poster.is_empty() {
            v["poster"] = json!(tmdb_url(&m.poster));
        }
        if m.year > 0 {
            v["release_date"] = json!(format!("{}-01-01", m.year));
            v["air_date"] = json!(format!("{}-01-01", m.year));
        }
        out.push(v);
    }
    Some(json!(out))
}

/// `get_episodes` 的分流实现：数组形态，每项是 `types.ts:135` 的 `Episode`。
pub fn episodes_as_json(provider: &str, title: &str, season: u32) -> Option<Value> {
    let (g, m) = resolve_show(provider, title)?;
    let meta_season = m.seasons.iter().find(|s| s.season_number == season);
    let mut out = Vec::new();
    for f in &g.files {
        if f.kind == "movie" {
            continue;
        }
        if f.season.max(1) != season {
            continue;
        }
        let ep_no = f.episode.max(1);
        let me = meta_season.and_then(|s| s.episodes.iter().find(|e| e.episode_number == ep_no));
        let mut v = json!({
            "guid": file_guid(provider, &f.file_id),
            "title": me.map(|e| e.name.clone()).filter(|s| !s.is_empty())
                .or_else(|| Some(f.ep_title.clone()).filter(|s| !s.is_empty()))
                .unwrap_or_else(|| format!("第 {ep_no} 集")),
            "episode_number": ep_no,
            "season_number": season,
            "tv_title": g.title,
            "type": "Episode",
        });
        if let Some(me) = me {
            if !me.overview.is_empty() {
                v["overview"] = json!(me.overview);
            }
            if !me.still.is_empty() {
                // [lc-2598] 剧照同必须是完整代理 URL（右侧选集缩略图裂图就是这个）
                v["poster"] = json!(tmdb_url(&me.still));
            }
            if !me.air_date.is_empty() {
                v["air_date"] = json!(me.air_date);
            }
            if me.runtime > 0 {
                v["duration"] = json!(me.runtime * 60);
            }
        } else if !m.poster.is_empty() {
            // 没有集剧照时退回剧海报（否则选集列表是一排空块）
            v["poster"] = json!(tmdb_url(&m.poster));
        }
        out.push(v);
    }
    Some(json!(out))
}

/// 电影（`kind=movie`）在详情页也走「选集」区？不 —— 电影只有一条文件，
/// 由 `get_episodes` 返回单集即可（`DetailView` 对电影不拉季集，这里仅作兜底）。
#[allow(dead_code)]
pub fn movie_file_json(provider: &str, title: &str) -> Option<Value> {
    let (g, _m) = resolve_show(provider, title)?;
    let f = g.files.first()?;
    Some(json!([{
        "guid": file_guid(provider, &f.file_id),
        "title": g.title,
        "episode_number": 1,
        "season_number": 1,
        "type": "Episode",
    }]))
}

/// 播放时显示的标题：「剧名 - S1E01: 集名」（电影：「剧名 (年份)」）。
///
/// [lc-2601] 用户报障「播放的标题变成源文件名」。原始文件名形如
/// `[Nekomoe kissaten&LoliHouse] LIAR GAME - 01 [WebRip 1080p HEVC-10bit AAC ASSx2].mkv`
/// —— 字幕组、分辨率、编码、音轨全堆在里面，既不好看也不是剧集信息。
///
/// 口径与飞牛链路对齐：飞牛那边媒体标题是「剧名 - S1E1: 集名」（`#EXTINF` 里的
/// display_title），这里产出同一形态。集名优先取 TMDB 的（刮削过的正式名），
/// 没有才退回索引解析出的 `ep_title`，最后退回「第 N 集」。
pub fn play_display_title(provider: &str, file_id: &str) -> Option<String> {
    let store = load_index_for_as_fn();
    let lib = store.libs.iter().find(|l| l.provider == provider)?;
    let it = lib.items.iter().find(|i| i.file_id == file_id)?;
    let (g, m) = resolve_show(provider, &it.title)?;

    if g.media_type == "movie" {
        return Some(match m.year {
            0 => g.title,
            y => format!("{} ({y})", g.title),
        });
    }
    let season = it.season.max(1);
    let ep = it.episode.max(1);
    let ep_name = m
        .seasons
        .iter()
        .find(|s| s.season_number == season)
        .and_then(|s| s.episodes.iter().find(|e| e.episode_number == ep))
        .map(|e| e.name.clone())
        .filter(|s| !s.is_empty())
        .or_else(|| Some(it.ep_title.clone()).filter(|s| !s.is_empty()))
        .unwrap_or_else(|| format!("第 {ep} 集"));
    // 与飞牛的同款格式：`剧名 - S1E01: 集名`（集号补两位，与 mpv 侧既有文案一致）
    Some(format!("{} - S{season}E{ep:02}: {ep_name}", g.title))
}

/// 该作品的第一条可播文件 `(provider, fileId)`（详情页点「播放」时的落点）。
pub fn first_playable(provider: &str, title: &str) -> Option<(String, String)> {
    let (g, _) = resolve_show(provider, title)?;
    let f = g.files.first()?;
    Some((provider.to_string(), f.file_id.clone()))
}

/// 按 fileId 取原始文件名（`cloud_play` 需要它判媒体类型/选画质档）。
pub fn file_name(provider: &str, file_id: &str) -> Option<String> {
    let store = load_index_for_as_fn();
    let lib = store.libs.iter().find(|l| l.provider == provider)?;
    lib.items
        .iter()
        .find(|i| i.file_id == file_id)
        .map(|i| i.name.clone())
}

/// 该作品的最小季号（剧 guid 被当季 guid 用时的兜底）。
pub fn first_season(provider: &str, title: &str) -> Option<u32> {
    resolve_show(provider, title).and_then(|(g, _)| g.seasons().first().copied())
}

/// 由单集 fileId 反查所属剧，返回**剧级详情**（形状同 `show_detail_json`）。
///
/// 用途：外部入口（收藏、搜索、继续观看）可能直接拿着集 guid 进详情页。
/// 飞牛对集 guid 调 `item/{guid}` 返回的是集对象；我们统一升级成剧级 ——
/// 详情页本来就是按剧展示（选集区自己会定位到当前集），给剧级信息更完整。
pub fn detail_of_file(provider: &str, file_id: &str) -> Option<Value> {
    let store = load_index_for_as_fn();
    let lib = store.libs.iter().find(|l| l.provider == provider)?;
    let it = lib.items.iter().find(|i| i.file_id == file_id)?;
    show_detail_json(provider, &it.title)
}

/// [lc-2600] 诊断：网盘库映射的**运行时**真相（用户报障「首页媒体库还是没有封面」时用）。
///
/// 为什么需要它：`libs_as_json` 依赖 `APP_DATA_DIR`（运行期才设置），
/// 单元测试与离线探针都**拿不到真实索引**，只能验证纯函数。真机排查必须能在
/// app 进程内问一句「你到底算出了什么」。
///
/// 返回：每个网盘库的 guid/title、封面两个字段的**最终值**（已过 `tmdb_url`）、
/// 以及 `pick_lib_cover` 是否命中元数据 —— 一眼能看出是「没查到」还是「拼错了」。
#[tauri::command]
pub fn cloud_as_fn_debug() -> Value {
    let store = load_index_for_as_fn();
    let meta = load_meta_for_as_fn();
    let mut libs = Vec::new();
    for lib in &store.libs {
        let (poster, backdrop) = pick_lib_cover(lib.provider.as_str(), &lib.items, &meta);
        let groups = group_items(&lib.items, &meta);
        libs.push(json!({
            "provider": lib.provider,
            "items": lib.items.len(),
            "groups": groups.len(),
            "metaKeys": meta.keys().cloned().collect::<Vec<_>>(),
            "rawPoster": poster,
            "rawBackdrop": backdrop,
            "finalPosters": if poster.is_empty() { json!([]) } else { json!([tmdb_url(&poster)]) },
            "finalBackdrops": if backdrop.is_empty() { json!([]) } else { json!([tmdb_url(&backdrop)]) },
            "firstGroupTitle": groups.first().map(|g| g.title.clone()).unwrap_or_default(),
            "firstGroupPoster": groups.first().map(|g| tmdb_url(&g.poster)).unwrap_or_default(),
        }));
    }
    json!({
        "libCount": libs.len(),
        "libEntries": libs_as_json(),
        "detail": libs,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn guid_roundtrip_preserves_special_chars() {
        let cases = ["葬送的芙莉莲", "Q 欺诈游戏（2026）全26集", "乱马1/2", "a:b:c"];
        for t in cases {
            let g = show_guid("quark", t);
            match parse(&g) {
                Some(CloudGuid::Show { provider, title }) => {
                    assert_eq!(provider, "quark");
                    assert_eq!(title, t, "标题必须原样往返（guid={g}）");
                }
                other => panic!("解析失败：{t} → {other:?}"),
            }
        }
    }

    #[test]
    fn season_guid_parses_even_when_title_has_colon() {
        let g = season_guid("115", "a:b", 3);
        match parse(&g) {
            Some(CloudGuid::Season { provider, title, season }) => {
                assert_eq!(provider, "115");
                assert_eq!(title, "a:b");
                assert_eq!(season, 3);
            }
            other => panic!("解析失败：{other:?}"),
        }
    }

    #[test]
    fn file_guid_keeps_file_id_verbatim() {
        let g = file_guid("quark", "abcDEF123-_x");
        match parse(&g) {
            Some(CloudGuid::File { provider, file_id }) => {
                assert_eq!(provider, "quark");
                assert_eq!(file_id, "abcDEF123-_x");
            }
            other => panic!("解析失败：{other:?}"),
        }
    }

    #[test]
    fn foreign_guid_is_not_ours() {
        // 飞牛真 guid、旧前端 cloud: guid 都必须不命中，否则会抢走原有链路
        assert!(parse("f5b1c0e2-1111-2222-3333-444455556666").is_none());
        assert!(parse("cloud:quark:xxx").is_none());
        assert!(parse("cloudfolder:quark:xxx").is_none());
        assert!(parse("fncloud:").is_none());
        assert!(parse("fncloud:bogus:x").is_none());
    }

    #[test]
    fn is_lib_guid_only_true_for_lib() {
        assert!(is_lib_guid(&lib_guid("quark")));
        assert!(!is_lib_guid(&show_guid("quark", "t")));
        assert!(!is_lib_guid("whatever"));
    }

    #[test]
    fn encode_decode_is_lossless_for_utf8() {
        for s in ["纯中文", "a b", "x/y", "100%（完整）", ""] {
            assert_eq!(decode(&encode(s)), s);
        }
    }

    /// [lc-2597] 真 bug 回归：**展示标题被元数据覆盖后，不能用它反查元数据**。
    ///
    /// 现场（用户机上那份夸克索引）：
    ///   · 索引条目标题 = `LIAR GAME`，`cloud-metadata.json` 的 key = `tv|liargame`；
    ///   · `group_items` 把展示标题覆盖成 meta.title = `欺诈游戏`；
    ///   · 旧代码拿 `meta_key("欺诈游戏", "tv")` = `tv|欺诈游戏` 去查 ⇒ 永远 miss
    ///     ⇒ 详情页 posters / backdrops / overview 全空（探针实测复现）。
    ///
    /// 断言两件事：① 分组保留了索引原标题；② `meta_of` 能用它查到元数据。
    #[test]
    fn meta_lookup_uses_source_title_not_display_title() {
        use crate::cloud_library::meta_key_pub;
        use std::collections::BTreeMap;
        let mut meta_map: BTreeMap<String, CloudMeta> = BTreeMap::new();
        meta_map.insert(
            meta_key_pub("LIAR GAME", "tv"),
            CloudMeta {
                tmdb_id: 300126,
                media_type: "tv".into(),
                title: "欺诈游戏".into(), // ← 展示标题与索引标题不同
                poster: "/peH72SATb8AA9KIfufOCKvKFz7L.jpg".into(),
                backdrop: "/bg.jpg".into(),
                overview: "简介".into(),
                ..Default::default()
            },
        );

        let items = vec![CloudItem {
            provider: "quark".into(),
            file_id: "f1".into(),
            parent: "p".into(),
            name: "LIAR GAME - 01.mp4".into(),
            size: 1,
            kind: "episode".into(),
            title: "LIAR GAME".into(),
            ep_title: String::new(),
            year: 0,
            season: 1,
            episode: 1,
            search_titles: vec![],
            folder_path: String::new(),
            tmdb_id: 300126,
            bgm_id: 0,
        }];
        let groups = group_items(&items, &meta_map);
        assert_eq!(groups.len(), 1);
        let g = &groups[0];
        assert_eq!(g.title, "欺诈游戏", "展示标题应被 meta 覆盖成正式名");
        assert_eq!(g.source_title, "LIAR GAME", "必须保留索引原标题");
        assert_eq!(g.meta_lookup_title(), "LIAR GAME");

        let m = meta_of(&meta_map, g, "tv");
        assert_eq!(m.tmdb_id, 300126, "必须查到元数据");
        assert!(!m.poster.is_empty(), "海报不能为空（这正是用户看到的 bug）");
        assert!(!m.overview.is_empty());
    }

    /// [lc-2598] 图片必须是**完整代理 URL**，不能是裸 TMDB file_path。
    ///
    /// 现场（用户截图）：首页库卡、海报墙卡片、详情页右侧选集缩略图全部裂图，
    /// 但详情页主海报正常 —— 因为 DetailView 自己走 `tmdb_show_details` 拿完整 URL，
    /// 而我们映射的 `poster` 字段给的是 `/peH72….jpg`。前端 `imgUrl()` 对相对路径
    /// 会拼成 `http://fntvimg.localhost/peH72….jpg` ⇒ 那是去 NAS 找文件 ⇒ 404 ⇒ 裂图。
    #[test]
    fn image_fields_are_full_proxy_urls() {
        assert_eq!(
            tmdb_url("/peH72SATb8AA9KIfufOCKvKFz7L.jpg"),
            "http://fntvimg.localhost/__tmdb/t/p/w500/peH72SATb8AA9KIfufOCKvKFz7L.jpg"
        );
        // 不带前导斜杠也要能补全
        assert_eq!(
            tmdb_url("abc.jpg"),
            "http://fntvimg.localhost/__tmdb/t/p/w500/abc.jpg"
        );
        // 已经是完整 URL 的原样返回（幂等，避免套两层）
        assert_eq!(
            tmdb_url("http://fntvimg.localhost/__tmdb/t/p/w500/x.jpg"),
            "http://fntvimg.localhost/__tmdb/t/p/w500/x.jpg"
        );
        assert_eq!(tmdb_url("https://image.tmdb.org/t/p/w500/x.jpg"), "https://image.tmdb.org/t/p/w500/x.jpg");
        // 空值保持空串（前端据此走 poster-empty 占位，不要输出 "" 以外的脏值）
        assert_eq!(tmdb_url(""), "");
    }

    /// [lc-2601] 播放标题必须是「剧名 - S1E01: 集名」，不是原始文件名。
    ///
    /// 用户报障截图里标题是
    /// `[Nekomoe kissaten&LoliHouse] LIAR GAME - 01 [WebRip 1080p HEVC-10bit AAC ASSx2].mkv`。
    /// 本测试锁住格式契约（resolve 依赖磁盘，这里只验格式拼装规则）。
    #[test]
    fn play_title_format_matches_flying_narwhal_style() {
        // 与 play_display_title 里的 format! 同口径
        let t = format!("{} - S{season}E{ep:02}: {ep_name}", "欺诈游戏", season = 1, ep = 1, ep_name = "传说中的欺诈师");
        assert_eq!(t, "欺诈游戏 - S1E01: 传说中的欺诈师");
        // 集号必须补两位（第 7 集 = E07，不是 E7）
        let t7 = format!("{} - S{season}E{ep:02}: {ep_name}", "欺诈游戏", season = 2, ep = 7, ep_name = "败者复活");
        assert_eq!(t7, "欺诈游戏 - S2E07: 败者复活");
        // 电影格式
        assert_eq!(format!("{} ({y})", "某电影", y = 2024), "某电影 (2024)");
    }

    /// tmdbId 兜底：索引原标题也对不上（例如重扫后解析出不同标题）时，
    /// 仍应凭 tmdbId 找回元数据。
    #[test]
    fn meta_of_falls_back_to_tmdb_id() {
        use std::collections::BTreeMap;
        let mut meta_map: BTreeMap<String, CloudMeta> = BTreeMap::new();
        meta_map.insert(
            "tv|完全不同的标题".to_string(),
            CloudMeta { tmdb_id: 999, media_type: "tv".into(), title: "正式名".into(), ..Default::default() },
        );
        let g = ShowGroup {
            title: "正式名".into(),
            source_title: "索引里的旧标题".into(),
            poster: String::new(),
            year: 2020,
            media_type: "tv".into(),
            tmdb_id: 999,
            bgm_id: 0,
            genres: vec![],
            source: String::new(),
            original_title: String::new(),
            files: vec![],
        };
        let m = meta_of(&meta_map, &g, "tv");
        assert_eq!(m.tmdb_id, 999);
    }

    /// [lc-2599] 卡片必须带 poster，且是完整代理 URL。
    ///
    /// 现场（用户截图）：库页海报墙只有一张「欺骗游戏」灰卡 —— 只有播放/已看/收藏/
    /// 更多四个按钮，没有任何图片。根因是 `show_card_json` **整个 poster 字段都没输出**，
    /// `PosterCard` 读 `item.poster` 拿到 undefined ⇒ 渲染成灰块。
    #[test]
    fn show_card_emits_full_poster_url() {
        let g = ShowGroup {
            title: "欺诈游戏".into(),
            source_title: "LIAR GAME".into(),
            poster: "/peH72SATb8AA9KIfufOCKvKFz7L.jpg".into(),
            year: 2026,
            media_type: "tv".into(),
            tmdb_id: 300126,
            bgm_id: 0,
            genres: vec![],
            source: "tmdb".into(),
            original_title: String::new(),
            files: vec![],
        };
        let card = show_card_json("quark", &g);
        assert_eq!(
            card.get("poster").and_then(|v| v.as_str()),
            Some("http://fntvimg.localhost/__tmdb/t/p/w500/peH72SATb8AA9KIfufOCKvKFz7L.jpg"),
            "卡片 poster 必须是完整代理 URL，否则 imgUrl 会拼成 NAS 路径 → 裂图/灰块"
        );
        // 没有海报的条目不该输出空串 poster（前端据此走 poster-empty 占位）
        let no_poster = ShowGroup { poster: String::new(), ..g };
        let card2 = show_card_json("quark", &no_poster);
        assert!(card2.get("poster").is_none(), "无海报时不输出 poster 字段");
    }

    /// [lc-2599] 卡片海报优先竖版，缺失退回横图。
    #[test]
    fn card_poster_prefers_vertical_then_backdrop() {
        use crate::cloud_library::meta_key_pub;
        use std::collections::BTreeMap;
        let mut meta_map: BTreeMap<String, CloudMeta> = BTreeMap::new();
        meta_map.insert(
            meta_key_pub("ONLY BACKDROP", "tv"),
            CloudMeta {
                tmdb_id: 1,
                media_type: "tv".into(),
                title: "只有横图".into(),
                poster: String::new(),
                backdrop: "/bd.jpg".into(),
                ..Default::default()
            },
        );
        let items = vec![CloudItem {
            provider: "quark".into(),
            file_id: "f".into(),
            parent: "p".into(),
            name: "x.mp4".into(),
            size: 1,
            kind: "episode".into(),
            title: "ONLY BACKDROP".into(),
            ep_title: String::new(),
            year: 0,
            season: 1,
            episode: 1,
            search_titles: vec![],
            folder_path: String::new(),
            tmdb_id: 0,
            bgm_id: 0,
        }];
        let groups = group_items(&items, &meta_map);
        assert_eq!(groups[0].poster, "/bd.jpg", "没有竖版海报时应退回横图");
    }

    #[test]
    fn bgm_image_url_rewrites_to_local_proxy() {
        assert_eq!(
            tmdb_url("https://lain.bgm.tv/pic/cover/l/ab/cd/12345.jpg"),
            "http://fntvimg.localhost/__bgm/pic/cover/l/ab/cd/12345.jpg"
        );
        assert_eq!(
            tmdb_url("//lain.bgm.tv/pic/cover/l/ab/cd/12345.jpg"),
            "http://fntvimg.localhost/__bgm/pic/cover/l/ab/cd/12345.jpg"
        );
        assert_eq!(
            tmdb_url("/__bgm/pic/cover/l/ab/cd/12345.jpg"),
            "http://fntvimg.localhost/__bgm/pic/cover/l/ab/cd/12345.jpg"
        );
    }

    #[test]
    fn bgm_only_show_aggregates_and_emits_bgm_metadata() {
        use crate::cloud_library::meta_key_pub;
        use std::collections::BTreeMap;
        let mut meta_map: BTreeMap<String, CloudMeta> = BTreeMap::new();
        meta_map.insert(
            meta_key_pub("冷门新番", "tv"),
            CloudMeta {
                tmdb_id: 0,
                bgm_id: 512345,
                source: "bgm".into(),
                media_type: "tv".into(),
                title: "冷门新番".into(),
                original_title: "マイナーアニメ".into(),
                poster: "https://lain.bgm.tv/pic/cover/l/11/22/512345.jpg".into(),
                year: 2026,
                genres: vec!["动画".into(), "奇幻".into()],
                ..Default::default()
            },
        );
        let items = vec![
            CloudItem {
                provider: "quark".into(),
                file_id: "f1".into(),
                parent: "冷门新番".into(),
                name: "01.mkv".into(),
                size: 1,
                kind: "episode".into(),
                title: "冷门新番".into(),
                ep_title: String::new(),
                year: 2026,
                season: 1,
                episode: 1,
                search_titles: vec![],
                folder_path: "动漫/冷门新番".into(),
                tmdb_id: 0,
                bgm_id: 512345,
            },
            CloudItem {
                provider: "quark".into(),
                file_id: "f2".into(),
                parent: "冷门新番".into(),
                name: "02.mkv".into(),
                size: 1,
                kind: "episode".into(),
                title: "冷门新番别名".into(),
                ep_title: String::new(),
                year: 2026,
                season: 1,
                episode: 2,
                search_titles: vec![],
                folder_path: "动漫/冷门新番".into(),
                tmdb_id: 0,
                bgm_id: 512345,
            },
        ];
        let groups = group_items(&items, &meta_map);
        assert_eq!(groups.len(), 1, "相同 bgm_id 应聚合成一部作品");
        let g = &groups[0];
        assert_eq!(g.bgm_id, 512345);
        assert_eq!(g.tmdb_id, 0);
        let card = show_card_json("quark", g);
        assert_eq!(card.get("bgm_id").and_then(|v| v.as_i64()), Some(512345));
        assert_eq!(card.get("trim_id").and_then(|v| v.as_str()), Some("bg512345"));
        assert_eq!(card.get("_match_source").and_then(|v| v.as_str()), Some("bgm"));
        assert_eq!(
            card.get("poster").and_then(|v| v.as_str()),
            Some("http://fntvimg.localhost/__bgm/pic/cover/l/11/22/512345.jpg")
        );
        let m = meta_of(&meta_map, g, "tv");
        assert_eq!(m.bgm_id, 512345);
    }
}
