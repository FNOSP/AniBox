//! 网盘媒体库：扫描 + 文件名解析 + 本地索引（lc-1890，设计见 docs/cloud-first-design.md §二）。
//!
//! 定位：把「网盘文件树」变成「可刮削的资源库」的第一步——先落**库索引**：
//!   · 只扫用户指定的媒体根目录（每盘可多个），深度受限 + 每目录页数受限，绝不全量递归（API 限额）；
//!   · 识别（零请求）：文件名解析 标题/年份/季集/集名，兼容中文主流命名（SxxEyy / 第x季第x集 / EPxx / `剧名 - S1E28: 集名`）；
//!   · TMDB 刮削、详情页接入、进度聚合在后续 lc 接到本索引上（cloud_metadata.json 与索引分离）。
//!
//! 存储：`app_data_dir/cloud-library.json`，凭据不落这里（凭据在各自既有文件）。

use serde::{Deserialize, Serialize};
use std::collections::HashSet;
use serde_json::{json, Value};
use std::path::PathBuf;
use tauri::AppHandle;

/// 扫描预算（防 API 限额）：单次扫描最多发起的列目录请求次数。
/// 60 次扫不完一个真实网盘库（用户反馈"空壳"）——提升到 400，扫不完的部分
/// 落断点游标（`cursor`），前端提示"继续扫描"接着跑，不再白扫一遍。
const MAX_LIST_CALLS: usize = 400;
/// 单个目录最多收的条目数（防异常超大目录拖死扫描）
const MAX_ENTRIES_PER_DIR: usize = 300;
/// 单次扫描的时间上限（秒）：预算和时间双闸，到点保存断点返回
const TIME_BUDGET_SECS: u64 = 90;

fn lib_path() -> Option<PathBuf> {
    crate::cloud::app_data_dir().map(|d| d.join("cloud-library.json"))
}

/// 用户为某个网盘指定的媒体根目录
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct CloudRoot {
    pub fid: String,
    pub name: String,
}

/// 解析后的单条媒体（文件）
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct CloudItem {
    pub provider: String,
    pub file_id: String,
    pub parent: String,
    pub name: String,
    #[serde(default)]
    pub size: u64,
    /// "movie" | "episode"
    pub kind: String,
    pub title: String,
    /// 剧集的集名（`剧名 - S1E28: 集名` 的冒号后段）；电影为空
    #[serde(default)]
    pub ep_title: String,
    #[serde(default)]
    pub year: u32,
    #[serde(default)]
    pub season: u32,
    #[serde(default)]
    pub episode: u32,
    /// [lc-2569] 扫描后的全部标题候选（首位 = title）。跨盘/同名不同版本的
    /// 兜底搜索按这个序列逐个退让；空 = 只有 title 一个候选（旧索引兼容）。
    #[serde(default)]
    pub search_titles: Vec<String>,
    /// [lc-2569] 父目录显示路径（`剧名/Season 1`），详情页与人工核对用。
    #[serde(default)]
    pub folder_path: String,
    /// [lc-2571] 刮削命中后回写的 TMDB id：详情页/前端可直接定位，免二次搜索。
    /// 0 = 未命中（未匹配或尚未刮削）。
    #[serde(default)]
    pub tmdb_id: i64,
    /// 刮削命中后回写的 Bangumi subject_id（动漫区/动画标签优先按 BGM 匹配）。
    /// 0 = 未命中。
    #[serde(default)]
    pub bgm_id: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct CloudLib {
    pub provider: String,
    #[serde(default)]
    pub roots: Vec<CloudRoot>,
    #[serde(default)]
    pub scanned_at_ms: u64,
    #[serde(default)]
    pub items: Vec<CloudItem>,
    /// 扫描断点（借鉴 JAVCloudHub 的 checkpoint 思路）：预算/时间用尽时保存剩余队列，
    /// 下次 scan(resume=true) 从这里接着跑，已扫到的条目不丢。
    #[serde(default)]
    pub cursor: Vec<ScanPos>,
    /// [lc-2571] 最近一次刮削回写索引的时间（ms）。0 = 从未刮削。
    #[serde(default)]
    pub scraped_at_ms: u64,
}

/// 断点游标的一个位置：(目录 fid, 目录名, 深度)
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct ScanPos {
    pub fid: String,
    pub name: String,
    pub depth: usize,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
pub struct CloudLibraryStore {
    #[serde(default)]
    pub libs: Vec<CloudLib>,
}

/* ───────────── [lc-2597] 暴露给 `cloud_as_fn` 的只读入口 ─────────────
   为什么包一层而不是直接把 `load_store` 改 pub：
   `load_store` 带副作用（解析器升级时就地重算并写盘），是本模块的内部维护行为；
   外部模块只需要「读一份最新的索引」，不该关心写盘。包一层也让将来的缓存策略
   只改这一处。 */
/// 读一份最新索引（供 `cloud_as_fn` 把网盘库映射成飞牛形状）。
pub fn load_index_for_as_fn() -> CloudLibraryStore {
    load_store()
}

/// 读一份元数据表（同上）。
pub fn load_meta_for_as_fn() -> std::collections::BTreeMap<String, CloudMeta> {
    load_meta()
}

/// 标题归一化（与内部 `normalize_title_key` 同一实现）。
pub fn normalize_title_key_pub(s: &str) -> String {
    normalize_title_key(s)
}

/// 元数据表键（与内部 `meta_key` 同一实现）。
pub fn meta_key_pub(title: &str, media: &str) -> String {
    meta_key(title, media)
}

fn load_store() -> CloudLibraryStore {
    let mut st = load_store_raw();
    // [lc-2586] 索引里存的是「扫描那一刻」的解析结果。解析器升级后旧索引仍是旧结论
    // （实测用户那份夸克索引 26 集全被旧解析器判成 movie、标题残留 `LIAR GAME - 01 [`），
    // 用户不重扫就永远看不到修复。这里在加载时用最新解析器重算一遍：
    //   · 零网络、零 IO 之外的开销（纯字符串处理，几千条毫秒级）；
    //   · **幂等** —— 已用新解析器扫过的条目重算结果完全相同，不会反复写盘。
    if refresh_parsed(&mut st) {
        let _ = save_store(&st);
    }
    st
}

fn load_store_raw() -> CloudLibraryStore {
    let Some(p) = lib_path() else { return CloudLibraryStore::default() };
    let Ok(s) = std::fs::read_to_string(p) else { return CloudLibraryStore::default() };
    serde_json::from_str(&s).unwrap_or_default()
}

/// 用最新解析器重算所有条目的标题/季集；有实际变化时返回 true。
///
/// 只重算「从文件名推导出来的字段」，不动 file_id / folder_path / tmdb_id
/// （前者是文件身份，后两者来自扫描与刮削，与解析器无关）。
fn refresh_parsed(st: &mut CloudLibraryStore) -> bool {
    let mut changed = false;
    for l in &mut st.libs {
        // 逐库记账：一个库的解析结果变了，不该把别的库也标成待重刮
        let mut lib_changed = false;
        for it in &mut l.items {
            let p = parse_with_folder(&it.name, Some(&it.parent));
            let kind = if p.is_episode { "episode" } else { "movie" };
            if it.title == p.title
                && it.kind == kind
                && it.year == p.year
                && it.season == p.season
                && it.episode == p.episode
                && it.ep_title == p.ep_title
            {
                // search_titles 是纯派生字段，不参与变更判定（旧索引可能为空，
                // 但只要标题一致，候选补全不值得单独写盘）
                continue;
            }
            it.title = p.title;
            it.kind = kind.into();
            it.year = p.year;
            it.season = p.season;
            it.episode = p.episode;
            it.ep_title = p.ep_title;
            it.search_titles = p.search_titles;
            lib_changed = true;
        }
        // 解析结果变了 → 旧的刮削结论可能不再对口，标记为待重刮
        if lib_changed {
            l.scraped_at_ms = 0;
            changed = true;
        }
    }
    changed
}

fn save_store(st: &CloudLibraryStore) -> Result<(), String> {
    let Some(p) = lib_path() else { return Err("app_data_dir 未初始化".into()) };
    if let Some(dir) = p.parent() {
        std::fs::create_dir_all(dir).map_err(|e| format!("创建配置目录失败: {e}"))?;
    }
    let s = serde_json::to_string_pretty(st).map_err(|e| format!("序列化库索引失败: {e}"))?;
    std::fs::write(&p, s).map_err(|e| format!("写库索引失败: {e}"))
}

fn now_ms() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

// ───────────────────────── 文件名解析（识别，零请求） ─────────────────────────
// [lc-2568] 解析器已拆到 cloud_parse.rs（可独立单测）。这里只保留窄封装：
//   · 老的 parse_name(raw) 保留签名给 JAV 分流等既有调用点；
//   · 扫描路径改用 parse_with_folder(raw, parent_name) —— 目录名参与识别，
//     "剧名/S01/01.mkv" 这种只靠文件名出不了标题的结构才能补上。

/// 老签名（无文件夹提示）。等价于不带文件夹调用 parse_with_folder。
#[allow(dead_code)]
pub fn parse_name(raw: &str) -> crate::cloud_parse::Parsed {
    crate::cloud_parse::parse(raw, None)
}

/// 带文件夹提示的解析：folder 是直接父目录名。
pub fn parse_with_folder(raw: &str, folder: Option<&str>) -> crate::cloud_parse::Parsed {
    crate::cloud_parse::parse(raw, folder)
}

// ───────────────────────── 扫描 ─────────────────────────

/// 列一个目录（自动翻页，页数受限）。返回 (items, next_fid)。
///
/// [lc-2575] 改走 `cloud_source::list_source`：网盘 / WebDAV / 媒体服务器
/// 统一成一个入口，扫描器不再写死「只有网盘能入库」。WebDAV 的 PROPFIND
/// 一次给整层（nextCursor 恒空），循环自然只跑一轮。
async fn list_dir_all(
    app: &AppHandle,
    provider: &str,
    fid: &str,
    budget: &mut usize,
) -> Result<(Vec<Value>, String), String> {
    let mut out: Vec<Value> = Vec::new();
    let mut cursor = String::new();
    loop {
        if *budget == 0 {
            break;
        }
        *budget -= 1;
        let page = crate::cloud_source::list_source(app, provider, fid, &cursor).await?;
        for e in page.entries {
            if out.len() >= MAX_ENTRIES_PER_DIR {
                break;
            }
            out.push(e.to_json());
        }
        cursor = page.next_cursor;
        if cursor.is_empty() || out.len() >= MAX_ENTRIES_PER_DIR {
            break;
        }
    }
    Ok((out, cursor))
}

/// 哪些盘配过媒体根目录（定时扫描 / JavHub 设置页用）
#[cfg_attr(feature = "store", allow(dead_code))]
pub(crate) fn providers_with_roots() -> Vec<String> {
    load_store().libs.iter().filter(|l| !l.roots.is_empty()).map(|l| l.provider.clone()).collect()
}

/// 视频文件的原始候选（分流前）：JAV 识别与正常解析共用同一批目录项，零额外请求
struct RawFile {
    file_id: String,
    /// 直接父目录名（当 folder hint 用；不是 fid）
    parent: String,
    /// 父目录显示路径（`剧名/Season 1`），给详情页与人工核对
    folder_path: String,
    name: String,
    size: u64,
}

async fn scan_provider(app: &AppHandle, lib: &mut CloudLib, resume: bool) -> (usize, usize, usize, usize, bool) {
    let start = std::time::Instant::now();
    // 商店纯净版裁掉 jav_settings / jav_library，使用标准视频扫描默认值，完整保留网盘入库能力。
    #[cfg(not(feature = "store"))]
    let (max_depth, skip_dirs, skip_prefixes, video_exts, prune_missing, merge_multipart) = {
        // [lc-1907] 扫描规则走设置（jav-settings.json）：深度/扩展名/跳过/合并/清理
        let js = crate::jav_settings::load();
        (
            js.scan.max_depth as usize,
            js.scan.skip_dirs.iter().map(|x| x.to_ascii_lowercase()).collect::<Vec<String>>(),
            js.scan.skip_prefixes.iter().map(|x| x.to_ascii_lowercase()).collect::<Vec<String>>(),
            js.scan
                .video_exts
                .iter()
                .map(|x| x.trim_start_matches('.').to_ascii_lowercase())
                .collect::<std::collections::HashSet<String>>(),
            js.scan.prune_missing,
            js.scan.merge_multipart,
        )
    };
    #[cfg(feature = "store")]
    let (max_depth, skip_dirs, skip_prefixes, video_exts) = {
        let skip_dirs: Vec<String> = [
            "@eadir", "#recycle", "$recycle.bin", "system volume information",
            ".trashes", ".thumbnails", "thumbs", "recycle", "回收站",
        ]
        .into_iter()
        .map(str::to_string)
        .collect();
        let skip_prefixes: Vec<String> = vec!["._".to_string()];
        let video_exts: std::collections::HashSet<String> = [
            "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "m4v",
            "ts", "m2ts", "rmvb", "mpg", "mpeg", "iso", "strm",
        ]
        .into_iter()
        .map(str::to_string)
        .collect();
        (6usize, skip_dirs, skip_prefixes, video_exts)
    };
    let should_skip = |name: &str| -> bool {
        let l = name.to_ascii_lowercase();
        l.starts_with('.') || skip_dirs.iter().any(|d| l == *d)
            || skip_prefixes.iter().any(|p| !p.is_empty() && l.starts_with(p.as_str()))
    };
    let is_video = |name: &str| -> bool {
        match name.rsplit_once('.').map(|(_, e)| e.to_ascii_lowercase()) {
            Some(e) => video_exts.contains(&e),
            None => false,
        }
    };
    // 断点续扫：条目从已有索引出发（按 file_id 去重追加），队列从游标接续
    let mut items: Vec<CloudItem> = if resume && !lib.cursor.is_empty() { lib.items.clone() } else { Vec::new() };
    let mut seen: HashSet<String> = items.iter().map(|i| i.file_id.clone()).collect();
    let mut raw: Vec<RawFile> = Vec::new();
    let mut budget = MAX_LIST_CALLS;
    // [lc-2568] BFS 队列带「显示路径」：`剧名/Season 1` 这类祖先链要落进 folder_path，
    // 既是详情页的展示信息，也是「同一部剧的多集属于同一组」的可靠依据。
    // 元组：(fid, 目录名, 显示路径, depth)
    type QueueEntry = (String, String, String, usize);
    let mut queue: std::collections::VecDeque<QueueEntry> = std::collections::VecDeque::new();
    if resume && !lib.cursor.is_empty() {
        for p in &lib.cursor {
            // 断点续扫时 display path 丢失（旧游标没这字段）→ 用目录名兜底
            queue.push_back((p.fid.clone(), p.name.clone(), p.name.clone(), p.depth));
        }
    } else {
        for r in &lib.roots {
            queue.push_back((r.fid.clone(), r.name.clone(), r.name.clone(), 0));
        }
    }
    while let Some((fid, parent, parent_path, depth)) = queue.pop_front() {
        if budget == 0
            || start.elapsed() >= std::time::Duration::from_secs(TIME_BUDGET_SECS)
            || raw.len() + items.len() >= MAX_ENTRIES_PER_DIR * MAX_LIST_CALLS
        {
            break;
        }
        let _ = max_depth;
        let Ok((entries, _)) = list_dir_all(app, &lib.provider, &fid, &mut budget).await else {
            continue;
        };
        for e in entries {
            let name = e.get("name").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let file_id = e
                .get("fileId")
                .and_then(|x| x.as_str())
                .map(|s| s.to_string())
                .or_else(|| e.get("file_id").and_then(|x| x.as_str()).map(|s| s.to_string()))
                .unwrap_or_default();
            if file_id.is_empty() || name.is_empty() {
                continue;
            }
            let is_dir = e.get("isDir").and_then(|x| x.as_bool()).unwrap_or(false);
            if is_dir {
                // 深度受限下钻（设置可调）+ 跳过回收站/缩略图缓存这类注定没有媒体的目录
                if depth < max_depth && !should_skip(&name) {
                    queue.push_back((file_id, name.clone(), format!("{parent_path}/{name}"), depth + 1));
                }
                continue;
            }
            if !is_video(&name) || !seen.insert(file_id.clone()) {
                continue;
            }
            raw.push(RawFile {
                file_id,
                parent: parent.clone(),
                folder_path: parent_path.clone(),
                name,
                size: e.get("size").and_then(|x| x.as_u64()).unwrap_or(0),
            });
        }
    }

    // ── 分流：标准版将番号命中改道 JAV 库；商店纯净版全部走普通影视解析 → TMDB ──
    #[cfg(not(feature = "store"))]
    let (normal_idx, jav_count) = {
        let cands: Vec<crate::jav_library::JavCandidate> = raw
            .iter()
            .map(|r| crate::jav_library::JavCandidate {
                file_id: r.file_id.clone(),
                parent: r.parent.clone(),
                name: r.name.clone(),
                size: r.size,
            })
            .collect();
        let (normal_idx, jav_matched) = crate::jav_library::split_candidates(&cands);
        // full + prune_missing=false → 只合并不丢条目（网盘上暂时看不到的文件保留原记录）
        let full = !(resume && !lib.cursor.is_empty()) && queue.is_empty();
        let jav_count = match crate::jav_library::ingest_scan(
            &lib.provider,
            &cands,
            &jav_matched,
            full && prune_missing,
            merge_multipart,
        ) {
            Ok(n) => n,
            Err(_) => 0, // 入库失败不挡正常库（下次扫描重试）
        };
        (normal_idx, jav_count)
    };
    #[cfg(feature = "store")]
    let (normal_idx, jav_count) = ((0..raw.len()).collect::<Vec<usize>>(), 0usize);

    for i in normal_idx {
        let r = &raw[i];
        // [lc-2568] 父目录名参与识别：`剧名/S01/01.mkv` 只有靠目录才能出标题。
        // parent 字段在本文件里一直是「直接父目录名」（队列第二项），正好当 folder hint。
        let p = parse_with_folder(&r.name, Some(&r.parent));
        items.push(CloudItem {
            provider: lib.provider.clone(),
            file_id: r.file_id.clone(),
            parent: r.parent.clone(),
            name: r.name.clone(),
            size: r.size,
            kind: if p.is_episode { "episode" } else { "movie" }.into(),
            search_titles: p.search_titles,
            folder_path: r.folder_path.clone(),
            title: p.title,
            ep_title: p.ep_title,
            year: p.year,
            season: p.season,
            episode: p.episode,
            // 扫描阶段还没有元数据匹配结果，由 scrape 回写
            tmdb_id: 0,
            bgm_id: 0,
        });
    }

    let resumable = !queue.is_empty()
        && (budget == 0 || start.elapsed() >= std::time::Duration::from_secs(TIME_BUDGET_SECS));
    lib.cursor = if resumable {
        queue.into_iter().map(|(fid, name, _path, depth)| ScanPos { fid, name, depth }).collect()
    } else {
        Vec::new()
    };
    let movies = items.iter().filter(|i| i.kind == "movie").count();
    let episodes = items.iter().filter(|i| i.kind == "episode").count();
    lib.items = items;
    (lib.items.len(), movies, episodes, jav_count, resumable)
}

fn upsert_lib<'a>(st: &'a mut CloudLibraryStore, provider: &str) -> &'a mut CloudLib {
    if let Some(i) = st.libs.iter().position(|l| l.provider == provider) {
        return &mut st.libs[i];
    }
    st.libs.push(CloudLib {
        provider: provider.to_string(),
        ..Default::default()
    });
    st.libs.last_mut().unwrap()
}

// ───────────────────────── 命令 ─────────────────────────

/// 库总览（每盘：根目录、条目数、上次扫描时间）
#[tauri::command]
pub async fn cloud_library_all() -> Result<Value, String> {
    let st = load_store();
    let libs: Vec<Value> = st
        .libs
        .iter()
        .map(|l| {
            json!({
                "provider": l.provider,
                "roots": l.roots,
                "scannedAtMs": l.scanned_at_ms,
                "count": l.items.len(),
            })
        })
        .collect();
    Ok(json!({ "libs": libs }))
}

/// 某盘的条目索引（给后续详情/刮削 UI 用）
///
/// [lc-2585] 新增可选 `root_name`：只返回该媒体根下的条目。
/// 前端每个「网盘库」都是按 root 打开，不带上这个就会看到整盘内容混在一起。
#[tauri::command]
pub async fn cloud_library_items(provider: String, root_name: Option<String>) -> Result<Value, String> {
    let st = load_store();
    let lib = st.libs.iter().find(|l| l.provider == provider);
    let root_prefix = root_name.as_deref().map(str::trim).filter(|s| !s.is_empty());
    let items: Vec<CloudItem> = match (lib, root_prefix) {
        (Some(l), Some(root)) => l
            .items
            .iter()
            .filter(|it| {
                if it.folder_path.is_empty() {
                    return true; // 旧索引无路径，不因此丢数据
                }
                it.folder_path == root || it.folder_path.starts_with(&format!("{root}/"))
            })
            .cloned()
            .collect(),
        (Some(l), None) => l.items.clone(),
        (None, _) => Vec::new(),
    };
    Ok(json!({
        "provider": provider,
        "roots": lib.map(|l| l.roots.clone()).unwrap_or_default(),
        "scannedAtMs": lib.map(|l| l.scanned_at_ms).unwrap_or(0),
        "scrapedAtMs": lib.map(|l| l.scraped_at_ms).unwrap_or(0),
        "items": items,
        // 全局元数据表（key=media|归一化标题，跨盘共享同名匹配）
        "meta": load_meta(),
    }))
}

/// [lc-2585] 网盘库总览：**每个「媒体根目录」= 一个独立媒体库**（用户要求）。
///
/// 之前的实现把整盘内容汇总成一张卡 —— 用户实测反馈「根目录里的文件在主页展开」，
/// 因为一个盘里往往混着多个不相干的目录（番剧 / 安装包 / 电子书），
/// 汇总成一张卡后要么平铺几十张海报，要么全都藏在一张卡里。
///
/// 现在：用户每收藏一个目录（`cloud_library_favorite_folder`），就产出一个库，
/// 名字取目录名，封面取该目录里第一部的 TMDB 海报 —— 与飞牛媒体库是同一种东西，
/// 在首页并列显示。
#[tauri::command]
pub async fn cloud_library_overview(provider_labels: Option<Value>) -> Result<Value, String> {
    let st = load_store();
    let meta = load_meta();
    let labels: std::collections::HashMap<String, String> = provider_labels
        .as_ref()
        .and_then(|v| v.as_object())
        .map(|o| {
            o.iter()
                .filter_map(|(k, v)| v.as_str().map(|s| (k.clone(), s.to_string())))
                .collect()
        })
        .unwrap_or_default();
    let mut out: Vec<Value> = Vec::new();

    for l in &st.libs {
        // [lc-2596] 厂商名的来源顺序：
        //   ① 前端传的 labels（最准，可含用户自定义名）
        //   ② 后端内置 PROVIDERS 表（「quark」→「夸克网盘」）
        //   ③ 退化用 provider 原始 id
        // 走 ② 是必须的：`fetchOverview()` 调用时不传 labels，
        // 上一版会直接落到 ③，首页卡片标题就变成「quark」而不是「夸克网盘」。
        let provider_label = labels
            .get(&l.provider)
            .cloned()
            .or_else(|| {
                crate::cloud::PROVIDERS
                    .iter()
                    .find(|(id, _)| *id == l.provider)
                    .map(|(_, label)| label.to_string())
            })
            .unwrap_or_else(|| l.provider.clone());
        // [lc-2595] 一张卡 = 一个网盘（用户要求「对应媒体库名字改成对应网盘的名称」）。
        // 之前是「一个媒体根一张卡」，用户勾选多个目录后首页会出现多张同类卡，
        // 名字也是目录名 —— 与用户的预期不符。现在同盘所有根合并统计，名字用厂商名。
        let mut poster = String::new();
        let mut titles = 0usize;
        let mut episodes = 0usize;
        let mut films = 0usize;
        let mut count = 0usize;
        let mut uniques: std::collections::HashSet<String> = Default::default();
        let mut root_names: Vec<String> = Vec::new();

        for root in &l.roots {
            let root_prefix = root.name.trim();
            if !root_prefix.is_empty() {
                root_names.push(root_prefix.to_string());
            }
            // 旧索引没有 folderPath 的条目归属不明，统一算进来（保持可见、不丢数据）
            let fallback_to_first = l.items.iter().all(|it| it.folder_path.is_empty());
            for it in &l.items {
                let belongs = if it.folder_path.is_empty() {
                    fallback_to_first
                } else {
                    it.folder_path == root_prefix
                        || it.folder_path.starts_with(&format!("{root_prefix}/"))
                };
                if !belongs {
                    continue;
                }
                count += 1;
                let media = if it.kind == "movie" { "movie" } else { "tv" };
                let key = meta_key(&it.title, media);
                if uniques.insert(key.clone()) {
                    titles += 1;
                    if it.kind == "movie" {
                        films += 1;
                    }
                }
                if it.kind == "episode" {
                    episodes += 1;
                }
                if poster.is_empty() {
                    if let Some(m) = meta.get(&key) {
                        if !m.poster.is_empty() {
                            poster = m.poster.clone();
                        }
                    }
                }
            }
        }

        if count == 0 {
            continue;
        }
        out.push(json!({
            "provider": l.provider,
            // [lc-2595] 库名 = 网盘厂商名（「夸克网盘」「115 网盘」…）
            "label": provider_label.clone(),
            "providerLabel": provider_label,
            // 保留 rootName 供「打开时限定目录」用；多根时为第一个（或空 = 不限）
            "rootName": root_names.first().cloned().unwrap_or_default(),
            // 该库包含的全部媒体根，前端可展示「来自 N 个目录」
            "rootNames": root_names,
            "fid": l.roots.first().map(|r| r.fid.clone()).unwrap_or_default(),
            "count": count,
            "titles": titles,
            "episodes": episodes,
            "films": films,
            "poster": poster,
            "scannedAtMs": l.scanned_at_ms,
            "scrapedAtMs": l.scraped_at_ms,
        }));
    }
    Ok(Value::Array(out))
}

/// [lc-2572] 按「剧」取详情：给定 provider + 标题（或 tmdbId），返回该剧的分组
/// 元数据 + 全部可播文件（带季集）。媒体库详情页据此渲染，不必再点进网盘浏览。
///
/// [lc-2585] 新增可选 `root_name`：只在该媒体根的范围内匹配文件。
/// 不同目录里可能有同名剧（或同一部剧在多个目录各有一份），不限定就会串。
#[tauri::command]
pub async fn cloud_library_title(
    provider: String,
    title: String,
    tmdb_id: Option<i64>,
    root_name: Option<String>,
) -> Result<Value, String> {
    let st = load_store();
    let Some(lib) = st.libs.iter().find(|l| l.provider == provider) else {
        return Err("该网盘还没有库索引".into());
    };
    let meta = load_meta();
    let want_key = meta_key(&title, "tv");
    // 先按标题找，没有再按 tmdbId 反查（同一部剧可能被解析出多个标题变体）
    let mut resolved: Option<(String, CloudMeta)> = None;
    if let Some(m) = meta.get(&want_key) {
        resolved = Some((want_key.clone(), m.clone()));
    } else if let Some(id) = tmdb_id {
        for (k, m) in &meta {
            if m.tmdb_id == id {
                resolved = Some((k.clone(), m.clone()));
                break;
            }
        }
    }
    if let Some(m) = meta.get(&meta_key(&title, "movie")) {
        resolved = Some((meta_key(&title, "movie"), m.clone()));
    }

    let target_tmdb = resolved.as_ref().map(|(_, m)| m.tmdb_id).unwrap_or(0);
    let target_bgm = resolved.as_ref().map(|(_, m)| m.bgm_id).unwrap_or(0);
    let target_media = resolved
        .as_ref()
        .map(|(_, m)| m.media_type.clone())
        .unwrap_or_else(|| "tv".to_string());

    let root_prefix = root_name.as_deref().map(str::trim).filter(|s| !s.is_empty());

    // 收集属于该剧的所有文件：标题归一化相同，或 tmdbId / bgmId 相同
    let mut files: Vec<Value> = Vec::new();
    for it in &lib.items {
        // [lc-2585] 限定到某个媒体根
        if let Some(root) = root_prefix {
            let in_root = if it.folder_path.is_empty() {
                true // 旧索引无路径，不因此丢数据
            } else {
                it.folder_path == root || it.folder_path.starts_with(&format!("{root}/"))
            };
            if !in_root {
                continue;
            }
        }
        let media = if it.kind == "movie" { "movie" } else { "tv" };
        let mut belongs = normalize_title_key(&it.title) == normalize_title_key(&title);
        if !belongs && target_tmdb > 0 && it.tmdb_id == target_tmdb {
            belongs = true;
        }
        if !belongs && target_bgm > 0 && it.bgm_id == target_bgm {
            belongs = true;
        }
        if !belongs || media != target_media {
            continue;
        }
        files.push(json!({
            "fileId": it.file_id,
            "parent": it.parent,
            "name": it.name,
            "size": it.size,
            "kind": it.kind,
            "title": it.title,
            "epTitle": it.ep_title,
            "season": it.season,
            "episode": it.episode,
            "folderPath": it.folder_path,
            "tmdbId": it.tmdb_id,
            "bgmId": it.bgm_id,
        }));
    }
    files.sort_by(|a, b| {
        let sa = a.get("season").and_then(|v| v.as_u64()).unwrap_or(0);
        let sb = b.get("season").and_then(|v| v.as_u64()).unwrap_or(0);
        let ea = a.get("episode").and_then(|v| v.as_u64()).unwrap_or(0);
        let eb = b.get("episode").and_then(|v| v.as_u64()).unwrap_or(0);
        sa.cmp(&sb).then(ea.cmp(&eb)).then_with(|| {
            a.get("name").and_then(|v| v.as_str()).unwrap_or("").cmp(
                b.get("name").and_then(|v| v.as_str()).unwrap_or(""),
            )
        })
    });

    Ok(json!({
        "provider": provider,
        "title": title,
        "meta": resolved.as_ref().map(|(_, m)| m),
        "mediaType": target_media,
        "files": files,
    }))
}

// ───────────────────────── [lc-2573] 定时重扫 / 健康状态 ─────────────────────────

/// 自动重扫间隔：6 小时。网盘内容变化不频繁，扫一次预算 400 次列目录，
/// 6 小时一轮对 API 限额友好；用户随时可手动触发。
const AUTO_SCAN_INTERVAL_MS: u64 = 6 * 3600 * 1000;
/// 自动重扫的时间预算（比手动扫短）：后台任务不该长时间占 API 配额
const AUTO_SCAN_MAX_PROVIDERS: usize = 3;

/// 每个盘的库健康状态：前端「媒体库」页据此显示「上次扫描 / 上次刮削 / 是否该重扫」。
///
/// 对照 boxplayer 的 `scanScheduler`（`scanTargets` + localStorage 时间戳）思路，
/// 但状态落在库文件本身（`scannedAtMs`/`scrapedAtMs`），不依赖浏览器 localStorage ——
/// 前端换窗口/清缓存都不会丢进度。
#[tauri::command]
pub async fn cloud_library_health() -> Result<Value, String> {
    let st = load_store();
    let now = now_ms();
    let mut rows: Vec<Value> = Vec::new();
    for l in &st.libs {
        let since_scan = if l.scanned_at_ms == 0 { u64::MAX } else { now.saturating_sub(l.scanned_at_ms) };
        let since_scrape = if l.scraped_at_ms == 0 { u64::MAX } else { now.saturating_sub(l.scraped_at_ms) };
        // 未刮削数量：索引里既没有 tmdbId 也没有 bgmId 的条目（仅限于有标题的）
        let unscraped = l
            .items
            .iter()
            .filter(|i| !i.title.trim().is_empty() && i.tmdb_id == 0 && i.bgm_id == 0)
            .count();
        rows.push(json!({
            "provider": l.provider,
            "roots": l.roots.len(),
            "items": l.items.len(),
            "unscraped": unscraped,
            "scannedAtMs": l.scanned_at_ms,
            "scrapedAtMs": l.scraped_at_ms,
            "sinceScanMs": if since_scan == u64::MAX { Value::Null } else { json!(since_scan) },
            "sinceScrapeMs": if since_scrape == u64::MAX { Value::Null } else { json!(since_scrape) },
            "dueForScan": !l.roots.is_empty() && since_scan >= AUTO_SCAN_INTERVAL_MS,
            "dueForScrape": !l.items.is_empty() && unscraped > 0 && since_scrape >= AUTO_SCAN_INTERVAL_MS,
        }));
    }
    Ok(json!({ "intervalMs": AUTO_SCAN_INTERVAL_MS, "libraries": rows }))
}

/// 后台自动重扫一次：挑「有根目录且已过期」的盘，最多扫 `AUTO_SCAN_MAX_PROVIDERS` 个。
///
/// 由前端定时器（每 10 分钟）调用，**后端自己再判一次到期**——前端定时器不可信
/// （窗口切后台会被节流），真正的闸门在这里。扫完顺手做增量刮削（只补未匹配的）。
///
/// 返回本次实际处理的盘与结果摘要；无事可做返回 `{ scanned: [] }`。
#[tauri::command]
pub async fn cloud_library_auto_scan_tick(app: AppHandle) -> Result<Value, String> {
    let st = load_store();
    let now = now_ms();
    let mut due: Vec<String> = Vec::new();
    for l in &st.libs {
        if l.roots.is_empty() {
            continue;
        }
        let since = if l.scanned_at_ms == 0 { u64::MAX } else { now.saturating_sub(l.scanned_at_ms) };
        if since >= AUTO_SCAN_INTERVAL_MS {
            due.push(l.provider.clone());
        }
    }
    due.truncate(AUTO_SCAN_MAX_PROVIDERS);
    if due.is_empty() {
        return Ok(json!({ "scanned": [] }));
    }
    let mut results: Vec<Value> = Vec::new();
    for provider in due {
        let scan = cloud_library_scan(app.clone(), provider.clone(), None).await;
        let scrape = match &scan {
            Ok(_) => cloud_library_scrape(provider.clone(), None).await.ok(),
            Err(_) => None,
        };
        results.push(json!({
            "provider": provider,
            "scan": match scan {
                Ok(v) => json!({ "ok": true, "count": v.get("count").cloned().unwrap_or(json!(0)), "resumable": v.get("resumable").cloned().unwrap_or(json!(false)) }),
                Err(e) => json!({ "ok": false, "error": e }),
            },
            "scrape": scrape.map(|s| json!({
                "matched": s.get("matched").cloned().unwrap_or(json!(0)),
                "unmatched": s.get("unmatched").cloned().unwrap_or(json!([])),
            })),
        }));
    }
    Ok(json!({ "scanned": results }))
}

// ───────────────────────── [lc-2580] 收藏即入库 ─────────────────────────

/// 收藏一个网盘目录 = 把它加进媒体库根 + 立刻扫描。
///
/// 对照 boxplayer 的 `folderFavorites.ts`：它的「打星收藏」和「扫描媒体库」
/// 是**同一个动作**（`toggleFolderFavorite` 里 bookmark 后立刻 scanFolder），
/// 取消收藏会连带清理该目录刮削出来的条目。这才是「收藏了就能看」的体验。
///
/// AniBox 之前只有单独一个「加入媒体库」按钮，用户收藏了目录也不知道要再点一次扫描
/// —— 这是「登录了也没资源进媒体库」的直接原因之一。
///
/// 与既有 `cloud_library_add_root` 的区别：那个只加根不扫（给 UI 手动分步用），
/// 这个一步到位并返回扫描结果，供「收藏」按钮直接给反馈。
#[tauri::command]
pub async fn cloud_library_favorite_folder(
    app: AppHandle,
    provider: String,
    fid: String,
    name: String,
    favorite: Option<bool>,
) -> Result<Value, String> {
    let want = favorite.unwrap_or(true);
    let fid = fid.trim().to_string();
    if fid.is_empty() {
        return Err("目录为空，请先进入要收藏的目录".into());
    }
    if !crate::cloud_source::scannable(&provider) {
        return Err("媒体服务器由服务端提供媒体库，不需要收藏入库".into());
    }
    let mut st = load_store();
    if !want {
        // 取消收藏：只移除这个根，不删整个库（同 boxplayer 语义）
        let removed = {
            let lib = upsert_lib(&mut st, &provider);
            let before = lib.roots.len();
            lib.roots.retain(|r| r.fid != fid);
            before != lib.roots.len()
        };
        save_store(&st)?;
        return Ok(json!({ "ok": true, "favorited": false, "removed": removed }));
    }
    // 加收藏：root 去重后立刻扫描
    {
        let lib = upsert_lib(&mut st, &provider);
        if !lib.roots.iter().any(|r| r.fid == fid) {
            lib.roots.push(CloudRoot {
                fid: fid.clone(),
                name: if name.trim().is_empty() { "目录".into() } else { name.clone() },
            });
        }
    }
    save_store(&st)?;
    let scan = cloud_library_scan(app.clone(), provider.clone(), None).await?;
    // 扫完顺手增量刮削（失败不挡入库，只是没海报）
    let scrape = cloud_library_scrape(provider.clone(), None).await.ok();
    Ok(json!({
        "ok": true,
        "favorited": true,
        "scan": scan,
        "scrape": scrape.map(|s| json!({
            "matched": s.get("matched").cloned().unwrap_or(json!(0)),
            "unmatched": s.get("unmatched").cloned().unwrap_or(json!([])),
        })),
    }))
}

/// [lc-2595] 把用户**在列表里勾选的若干目录**变成媒体库。
///
/// 与 `cloud_library_favorite_folder` 的区别（这是用户明确要求的新交互）：
///   · 旧路径 = 进到某个目录点一次 → 加根 + 全盘扫描 + 全盘刮削；
///   · 新路径 = 在列表里勾选多个目录 → 一次性把它们都加根 → 扫描 → 刮削。
///     勾选的是「要入库的文件夹」，不是「当前所在目录」，所以支持跨层多选。
///
/// `folders` 每项形如 `{ fid, name }`。已存在的根不会重复添加（幂等）。
/// 返回扫描与刮削统计，前端据此提示「识别 N 部 / 未匹配 M 部」。
#[tauri::command]
pub async fn cloud_library_scrape_paths(
    app: AppHandle,
    provider: String,
    folders: Vec<Value>,
) -> Result<Value, String> {
    if !crate::cloud_source::scannable(&provider) {
        return Err("媒体服务器由服务端提供媒体库，不需要刮削入库".into());
    }
    // 归一 + 去重 + 丢弃空 fid
    let mut picks: Vec<CloudRoot> = Vec::new();
    for f in &folders {
        let fid = f.get("fid").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
        if fid.is_empty() {
            continue;
        }
        let name = f
            .get("name")
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .trim()
            .to_string();
        let name = if name.is_empty() { "目录".to_string() } else { name };
        if !picks.iter().any(|p| p.fid == fid) {
            picks.push(CloudRoot { fid, name });
        }
    }
    if picks.is_empty() {
        return Err("没有选中任何文件夹".into());
    }

    // 1) 把这些目录加成媒体根（幂等）
    let mut added = 0usize;
    {
        let mut st = load_store();
        let lib = upsert_lib(&mut st, &provider);
        for p in &picks {
            if !lib.roots.iter().any(|r| r.fid == p.fid) {
                lib.roots.push(p.clone());
                added += 1;
            }
        }
        save_store(&st)?;
    }

    // 2) 扫描（走既有 cloud_library_scan，它只扫 lib.roots）
    let scan = cloud_library_scan(app.clone(), provider.clone(), None).await?;

    // 3) 刮削（既有增量刮削；按标题分组，选中的目录自然进入索引）
    let scrape = cloud_library_scrape(provider.clone(), None).await.ok();

    Ok(json!({
        "ok": true,
        "rootsAdded": added,
        "rootsTotal": picks.len(),
        "scan": scan,
        "scrape": scrape.map(|s| json!({
            "matched": s.get("matched").cloned().unwrap_or(json!(0)),
            "unmatched": s.get("unmatched").cloned().unwrap_or(json!([])),
            "seasonsFetched": s.get("seasonsFetched").cloned().unwrap_or(json!(0)),
        })),
    }))
}

/// 哪些目录已被收藏入库（前端给目录行画星 / 复选框预选状态用）。
#[tauri::command]
pub async fn cloud_library_favorites() -> Result<Value, String> {
    let st = load_store();
    let mut out: Vec<Value> = Vec::new();
    for l in &st.libs {
        for r in &l.roots {
            out.push(json!({
                "provider": l.provider,
                "fid": r.fid,
                "name": r.name,
            }));
        }
    }
    Ok(Value::Array(out))
}

/// [lc-1890] 追加一个媒体根目录（去重；不触发扫描）。给「网盘接入」页的「加入媒体库」按钮用。
#[tauri::command]
pub async fn cloud_library_add_root(provider: String, fid: String, name: String) -> Result<Value, String> {
    let fid = fid.trim().to_string();
    if fid.is_empty() {
        return Err("目录为空，请先进入要入库的媒体目录".into());
    }
    let mut st = load_store();
    let dup = {
        let lib = upsert_lib(&mut st, &provider);
        let dup = lib.roots.iter().any(|r| r.fid == fid);
        if !dup {
            lib.roots.push(CloudRoot {
                fid,
                name: if name.trim().is_empty() { "根目录".into() } else { name },
            });
        }
        dup
    };
    save_store(&st)?;
    Ok(json!({ "ok": true, "duplicate": dup }))
}

/// 设置某盘的媒体根目录（覆盖式；不触发扫描）
#[tauri::command]
pub async fn cloud_library_set_roots(provider: String, roots: Vec<Value>) -> Result<Value, String> {
    let mut st = load_store();
    let count = {
        let lib = upsert_lib(&mut st, &provider);
        lib.roots = roots
            .into_iter()
            .map(|r| CloudRoot {
                fid: r.get("fid").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                name: r.get("name").and_then(|x| x.as_str()).unwrap_or("根目录").to_string(),
            })
            .filter(|r| !r.fid.is_empty())
            .collect();
        lib.roots.len()
    };
    save_store(&st)?;
    Ok(json!({ "ok": true, "count": count }))
}

/// 扫描某盘全部根目录 → 重建索引（预算/时间双闸内扫不完的部分落断点，resume=true 接着跑）。
/// 分流：番号命中的文件进 JAV 库（jav-library.json），剧集/动漫走 TMDB 正常刮削。
///
/// [lc-2575] `provider` 现在同时接受网盘名与 `webdav:<账号 id>`。
/// 媒体服务器（`emby:`/`jellyfin:`）明确拒绝 —— 服务端已有媒体库，
/// 扫进来只会重复且丢服务端元数据（见 `cloud_source::scannable`）。
#[tauri::command]
pub async fn cloud_library_scan(app: AppHandle, provider: String, resume: Option<bool>) -> Result<Value, String> {
    if !crate::cloud_source::scannable(&provider) {
        return Err("媒体服务器由服务端提供媒体库，不参与本地扫描".into());
    }
    let resume = resume.unwrap_or(false);
    let mut st = load_store();
    let roots = {
        let lib = upsert_lib(&mut st, &provider);
        lib.roots.clone()
    };
    if roots.is_empty() {
        return Err("请先选择媒体目录（在来源页进入目录后点「加入媒体库」）".into());
    }
    // 断点续扫要求游标存在；否则从头扫
    let prev = st.libs.iter().find(|l| l.provider == provider);
    let has_cursor = prev.map(|l| !l.cursor.is_empty()).unwrap_or(false);
    let resume = resume && has_cursor;
    let mut lib = CloudLib {
        provider: provider.clone(),
        roots,
        scanned_at_ms: 0,
        items: if resume {
            prev.map(|l| l.items.clone()).unwrap_or_default()
        } else {
            Vec::new()
        },
        cursor: Vec::new(),
        scraped_at_ms: prev.map(|l| l.scraped_at_ms).unwrap_or(0),
    };
    let (count, movies, episodes, jav_count, resumable) = scan_provider(&app, &mut lib, resume).await;
    lib.scanned_at_ms = now_ms();
    st.libs.retain(|l| l.provider != provider);
    st.libs.push(lib);
    save_store(&st)?;
    Ok(json!({
        "ok": true, "count": count, "movies": movies, "episodes": episodes,
        "jav": jav_count, "resumable": resumable,
    }))
}

/// 移除某盘的库（含索引；不动网盘里的文件）
#[tauri::command]
pub async fn cloud_library_remove(provider: String) -> Result<Value, String> {
    let mut st = load_store();
    st.libs.retain(|l| l.provider != provider);
    save_store(&st)?;
    Ok(json!({ "ok": true }))
}

// ───────────────────────── TMDB 刮削（按标题去重，结果与索引分离） ─────────────────────────

/// 单标题的刮削结果。key = `媒体类型|归一化标题`（与具体 file_id 无关——同剧多集共享一条）。
/// 落 `cloud-metadata.json`：重新扫描不丢刮削结果（[lc-1889] 设计 §二.3）。
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct CloudMeta {
    pub tmdb_id: i64,
    pub media_type: String,
    pub title: String,
    #[serde(default)]
    pub poster: String,
    #[serde(default)]
    pub year: u32,
    /// [lc-2570] 季集详情：tv 类型刮削时一次性拉 `season/{n}` 落这里，
    /// 让「剧」能像媒体库条目一样展开季/集，而不是只有一行「S1 · N 集」。
    /// 空 = 尚未拉取（或电影）。
    #[serde(default)]
    pub seasons: Vec<CloudSeason>,
    /// [lc-2570] 季集详情拉取完成时间（ms）。0 = 没拉过。
    /// 用它做 TTL：新集出现后隔一段时间补拉，不必每次刮削都请求。
    #[serde(default)]
    pub seasons_at_ms: u64,
    /// [lc-2570] 背景图 / 简介 / 评分：详情页要用的最小字段集
    #[serde(default)]
    pub backdrop: String,
    #[serde(default)]
    pub overview: String,
    #[serde(default)]
    pub rating: f64,
    /// Bangumi subject_id（动漫区/动画标签双源融合时保留；TMDB 落空时可单独作为主键）
    #[serde(default)]
    pub bgm_id: i64,
    /// 最终裁决主源：`"bgm"` | `"tmdb"`（空串兼容历史缓存，按 TMDB 处理）
    #[serde(default)]
    pub source: String,
    /// 题材/标签（如 `["动画", "奇幻"]`），用于判定是否命中动漫/动画标签
    #[serde(default)]
    pub genres: Vec<String>,
    /// 原名（日文/英文原题），用于双源交叉补搜与详情页展示
    #[serde(default)]
    pub original_title: String,
}

/// 一季的元数据（只保留展示需要的字段）
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct CloudSeason {
    pub season_number: u32,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub poster: String,
    #[serde(default)]
    pub overview: String,
    #[serde(default)]
    pub episodes: Vec<CloudEpisode>,
}

/// 一集的元数据（TMDB）
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct CloudEpisode {
    pub episode_number: u32,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub overview: String,
    #[serde(default)]
    pub still: String,
    #[serde(default)]
    pub air_date: String,
    #[serde(default)]
    pub runtime: u32,
}

fn meta_path() -> Option<PathBuf> {
    crate::cloud::app_data_dir().map(|d| d.join("cloud-metadata.json"))
}

type MetaMap = std::collections::BTreeMap<String, CloudMeta>;

fn load_meta() -> MetaMap {
    let Some(p) = meta_path() else { return MetaMap::new() };
    let Ok(s) = std::fs::read_to_string(p) else { return MetaMap::new() };
    serde_json::from_str(&s).unwrap_or_default()
}

fn save_meta(m: &MetaMap) -> Result<(), String> {
    let Some(p) = meta_path() else { return Err("app_data_dir 未初始化".into()) };
    if let Some(dir) = p.parent() {
        std::fs::create_dir_all(dir).map_err(|e| format!("创建配置目录失败: {e}"))?;
    }
    let s = serde_json::to_string_pretty(m).map_err(|e| format!("序列化元数据失败: {e}"))?;
    std::fs::write(&p, s).map_err(|e| format!("写元数据失败: {e}"))
}

fn normalize_title_key(s: &str) -> String {
    s.chars()
        .filter(|c| !matches!(c, ' ' | '.' | '_' | '-' | '～' | '~' | '·' | '　'))
        .flat_map(|c| c.to_lowercase())
        .collect()
}

fn meta_key(title: &str, media: &str) -> String {
    format!("{}|{}", media, normalize_title_key(title))
}

/// 季集详情缓存有效期：7 天。追更剧集新集上线后，最多一周补拉一次；
/// 用户手动「刷新元数据」时走 force=true 立刻重拉。
const SEASONS_TTL_MS: u64 = 7 * 24 * 3600 * 1000;
/// 单次刮削最多拉多少部剧的季集详情（防一次点下去打几百个 TMDB 请求）
const MAX_SEASON_FETCH_PER_SCRAPE: usize = 40;

/// 拉一部剧的季集详情，写进 meta。返回是否成功。
///
/// 数据源：`tmdb_season_stills`（`/3/tv/{id}/season/{n}`，已带 24h 磁盘缓存，
/// 命中即零请求）。季号取索引里该剧实际出现过的季 + TMDB 声明的常规季（1..=N，
/// 跳过 0 = 特别篇；索引里出现过 0 才拉）。
async fn fetch_seasons_for_meta(meta: &mut CloudMeta, wanted_seasons: &[u32]) {
    if meta.media_type != "tv" || (meta.tmdb_id <= 0 && meta.bgm_id <= 0) {
        return;
    }
    let bgm_primary = meta.source == "bgm";

    if meta.tmdb_id > 0 {
        // 剧级字段（简介/背景/评分）走 show_details 的同一次 append
        // 当 BGM 为主源时，只补缺失字段（尤其是横图 backdrop），绝不覆盖 BGM 的标题/简介/评分/封面
        if meta.overview.is_empty() || meta.backdrop.is_empty() || meta.genres.is_empty() {
            let mut arg = json!({ "tmdbId": meta.tmdb_id, "mediaType": "tv" });
            arg["title"] = json!(meta.title);
            if let Ok(d) = crate::tmdb::tmdb_show_details(arg).await {
                if meta.overview.is_empty() {
                    meta.overview = d.get("overview").and_then(|x| x.as_str()).unwrap_or("").to_string();
                }
                if meta.backdrop.is_empty() {
                    meta.backdrop = d
                        .get("backdrop")
                        .or_else(|| d.get("heroBackdrop"))
                        .and_then(|x| x.as_str())
                        .unwrap_or("")
                        .to_string();
                }
                if meta.rating == 0.0 {
                    meta.rating = d
                        .get("rating")
                        .and_then(|x| x.as_f64())
                        .or_else(|| d.get("voteAverage").and_then(|x| x.as_f64()))
                        .unwrap_or(0.0);
                }
                if meta.poster.is_empty() {
                    meta.poster = d.get("poster").and_then(|x| x.as_str()).unwrap_or("").to_string();
                }
                if meta.year == 0 {
                    meta.year = d
                        .get("year")
                        .and_then(|x| x.as_str())
                        .and_then(|s| s.get(..4))
                        .and_then(|s| s.parse::<u32>().ok())
                        .unwrap_or(0);
                }
                if meta.original_title.is_empty() {
                    meta.original_title = d
                        .get("originalTitle")
                        .or_else(|| d.get("original_title"))
                        .and_then(|x| x.as_str())
                        .unwrap_or("")
                        .to_string();
                }
                if !bgm_primary && meta.genres.is_empty() {
                    if let Some(arr) = d.get("genres").and_then(|x| x.as_array()) {
                        meta.genres = arr
                            .iter()
                            .filter_map(|x| x.as_str().map(str::trim))
                            .filter(|s| !s.is_empty())
                            .map(str::to_string)
                            .collect();
                    }
                }
            }
        }

        let mut seasons: Vec<CloudSeason> = Vec::new();
        for sn in wanted_seasons {
            let arg = json!({ "tmdbId": meta.tmdb_id, "seasonNumber": *sn });
            let Ok(season_doc) = crate::tmdb::tmdb_season_stills(arg).await else {
                continue;
            };
            let mut episodes: Vec<CloudEpisode> = Vec::new();
            if let Some(arr) = season_doc.get("episodes").and_then(|x| x.as_array()) {
                for e in arr {
                    let Some(num) = e.get("episodeNumber").and_then(|x| x.as_i64()) else {
                        continue;
                    };
                    if num <= 0 {
                        continue;
                    }
                    episodes.push(CloudEpisode {
                        episode_number: num as u32,
                        name: e.get("name").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                        overview: e.get("overview").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                        still: e.get("still").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                        air_date: e.get("airDate").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                        runtime: 0,
                    });
                }
            }
            if episodes.is_empty() {
                continue;
            }
            seasons.push(CloudSeason {
                season_number: *sn,
                name: if *sn == 0 { "特别篇".to_string() } else { format!("第 {sn} 季") },
                poster: String::new(),
                overview: String::new(),
                episodes,
            });
        }
        seasons.sort_by_key(|s| s.season_number);
        if !seasons.is_empty() {
            meta.seasons = seasons;
        }
    }

    // BGM 命中（纯 BGM 或双命中且 BGM 为主源）→ 拉取 BGM 本篇分集：
    //   · TMDB 落空时：直接构建完整季集（中文集名/简介/播出日）
    //   · 双命中时：保留 TMDB 单集剧照 still，同时用 BGM 中文集名/简介补齐与升权
    if meta.bgm_id > 0 && (bgm_primary || meta.seasons.is_empty()) {
        let target_season = wanted_seasons
            .iter()
            .copied()
            .find(|&s| s > 0)
            .unwrap_or(1);
        crate::cloud_match::fetch_bgm_episodes_for_meta(meta, target_season).await;
    }

    meta.seasons_at_ms = now_ms();
}

/// 对某盘索引做 TMDB 刮削：按 (媒体类型, 归一化标题) 去重逐个搜；
/// 已有结果的默认跳过（force=true 重刮全部）；先带年份搜，0 结果退无年重试。
///
/// [lc-2569] 三处升级（对照 boxplayer catalog.ts 的 `processVideoRow` 思路）：
///   1. **多候选标题退让**：`CloudItem.search_titles` 逐位尝试，第一位（文件名标题）
///      失败就试文件夹名候选，而不是一次定死 → 网盘里 `剧名/Season 1/01.mkv`
///      这种「文件名没有标题」的结构才不会全军覆没。
///   2. **季集体检**：tv 命中后按索引里实际出现的季号拉 `/season/{n}`，落
///      `CloudMeta.seasons` —— 详情页因此能像媒体库条目一样展开季/集。
///   3. **结果复用**：命中即写回索引里的 `tmdb_id`（见 `apply_meta_to_items`），
///      下一轮扫描不用再搜；失败**不缓存**，下次重扫自动重试（对应 boxplayer 的
///      `scrapeRetrying` 语义，但不落盘，避免脏配置）。
#[tauri::command]
pub async fn cloud_library_scrape(provider: String, force: Option<bool>) -> Result<Value, String> {
    let mut st = load_store();
    let Some(lib_idx) = st.libs.iter().position(|l| l.provider == provider) else {
        return Err("该网盘还没有库索引，请先「加入媒体库」扫描".into());
    };
    // 分组：key -> (media, 展示标题, 年份, 候选标题列表, 该剧出现过的季号集合, 是否动漫区, 最大集数)
    struct Group {
        media: String,
        title: String,
        year: u32,
        candidates: Vec<String>,
        seasons: std::collections::BTreeSet<u32>,
        anime_path: bool,
        max_episode: u32,
    }
    let mut groups: std::collections::BTreeMap<String, Group> = Default::default();
    for it in &st.libs[lib_idx].items {
        if it.title.trim().is_empty() {
            continue;
        }
        let media = if it.kind == "movie" { "movie" } else { "tv" }.to_string();
        let key = meta_key(&it.title, &media);
        let entry = groups.entry(key).or_insert_with(|| Group {
            media: media.clone(),
            title: it.title.clone(),
            year: it.year,
            candidates: Vec::new(),
            seasons: Default::default(),
            anime_path: false,
            max_episode: 0,
        });
        // 候选来源：search_titles（新索引）+ 主标题（旧索引没有 searchTitles）
        if entry.candidates.is_empty() {
            if it.search_titles.is_empty() {
                entry.candidates.push(it.title.clone());
            } else {
                entry.candidates = it.search_titles.clone();
            }
        }
        if !entry.anime_path && crate::cloud_match::is_anime_path(&it.folder_path, &it.parent) {
            entry.anime_path = true;
        }
        if it.kind == "episode" {
            entry.seasons.insert(it.season.max(1));
            if it.season == 0 {
                entry.seasons.insert(1);
            }
            if it.episode > entry.max_episode {
                entry.max_episode = it.episode;
            }
        }
    }
    let force = force.unwrap_or(false);
    let mut meta = load_meta();
    let mut matched = 0usize;
    let mut bgm_matched = 0usize;
    let mut tmdb_matched = 0usize;
    let mut skipped = 0usize;
    let mut unmatched: Vec<String> = Vec::new();
    let mut seasons_fetched = 0usize;

    for (key, group) in &groups {
        // 已有结果：不重搜，但若属于动漫区或命中动画标签且尚未接入 BGM，则自动升级一次双源匹配；
        // 其余仅对缺季集的 tv 条目按 TTL 补拉（追更场景）
        if !force {
            if let Some(existing) = meta.get(key) {
                let needs_bgm_upgrade = existing.bgm_id == 0
                    && (group.anime_path || crate::cloud_match::has_anime_tag(&existing.genres));
                if !needs_bgm_upgrade {
                    let stale = existing.media_type == "tv"
                        && (existing.seasons.is_empty()
                            || now_ms().saturating_sub(existing.seasons_at_ms) > SEASONS_TTL_MS)
                        && seasons_fetched < MAX_SEASON_FETCH_PER_SCRAPE;
                    if !stale {
                        skipped += 1;
                        continue;
                    }
                    let mut m = existing.clone();
                    let mut wanted: Vec<u32> = group.seasons.iter().copied().collect();
                    wanted.sort_unstable();
                    wanted.dedup();
                    fetch_seasons_for_meta(&mut m, &wanted).await;
                    seasons_fetched += 1;
                    meta.insert(key.clone(), m);
                    skipped += 1;
                    continue;
                }
            }
        }

        // 双源智能匹配（动漫区 TMDB+BGM 并发 + 交叉补搜 + BGM 权限最大；
        // 命中动漫/动画标签优先 BGM；其余剧集/电影按 TMDB）
        let ep_hint = if group.max_episode > 0 {
            Some(group.max_episode as i64)
        } else {
            None
        };
        let hit = crate::cloud_match::scrape_group_dual(
            &group.candidates,
            group.year,
            &group.media,
            ep_hint,
            group.anime_path,
        )
        .await;

        if let Some(mut m) = hit {
            // tv 命中 → 立刻补季集（受单次上限约束）
            if m.media_type == "tv" && seasons_fetched < MAX_SEASON_FETCH_PER_SCRAPE {
                let mut wanted: Vec<u32> = group.seasons.iter().copied().collect();
                wanted.sort_unstable();
                wanted.dedup();
                if wanted.is_empty() {
                    wanted.push(1);
                }
                fetch_seasons_for_meta(&mut m, &wanted).await;
                seasons_fetched += 1;
            }
            if m.source == "bgm" || (m.tmdb_id == 0 && m.bgm_id > 0) {
                bgm_matched += 1;
            } else {
                tmdb_matched += 1;
            }
            meta.insert(key.clone(), m);
            matched += 1;
        } else {
            unmatched.push(group.title.clone());
        }
    }
    save_meta(&meta)?;

    // 把命中结果回写到索引条目（tmdb_id / bgm_id 供详情页/前端直接定位，免二次搜索）
    let mut applied = 0usize;
    for it in st.libs[lib_idx].items.iter_mut() {
        let media = if it.kind == "movie" { "movie" } else { "tv" };
        let key = meta_key(&it.title, media);
        if let Some(m) = meta.get(&key) {
            if m.tmdb_id > 0 || m.bgm_id > 0 {
                it.tmdb_id = m.tmdb_id;
                it.bgm_id = m.bgm_id;
                applied += 1;
            }
        }
    }
    if applied > 0 {
        st.libs[lib_idx].scraped_at_ms = now_ms();
        save_store(&st)?;
    }
    Ok(json!({
        "matched": matched,
        "bgmMatched": bgm_matched,
        "tmdbMatched": tmdb_matched,
        "skipped": skipped,
        "unmatched": unmatched,
        "seasonsFetched": seasons_fetched,
        "applied": applied,
    }))
}

// ───────────────────────── 测试 ─────────────────────────

#[cfg(test)]
mod tests {
    use super::*;

    // 解析器单测已迁到 cloud_parse.rs。这里只测「本文件特有的」聚合与回写逻辑。

    #[test]
    fn meta_key_normalizes_separators() {
        // 同一部剧的不同写法必须落到同一个 key，否则会重复刮削
        assert_eq!(meta_key("葬送的芙莉莲", "tv"), meta_key("葬送的 芙莉莲", "tv"));
        assert_eq!(meta_key("Frieren", "tv"), meta_key("frieren", "tv"));
        assert_ne!(meta_key("葬送的芙莉莲", "tv"), meta_key("葬送的芙莉莲", "movie"));
    }

    /// [lc-2595] 一张卡 = 一个网盘：同盘多个根必须合并统计，不能每个根出一张卡。
    ///
    /// 这段逻辑内联在 `cloud_library_overview` 里（依赖 AppHandle 与磁盘），
    /// 这里把「归属判定 + 去重计数」抽出来做等价验证 —— 保证算法本身是对的，
    /// 且双向可测：少算一个根 / 多算一个根都必须被发现。
    #[test]
    fn overview_merges_roots_per_provider() {
        use std::collections::HashSet;

        // 归属：条目属于某个根的条件（与 overview 内联实现一致）
        let belongs = |folder_path: &str, root_prefix: &str| -> bool {
            folder_path == root_prefix || folder_path.starts_with(&format!("{root_prefix}/"))
        };

        let roots = ["来自：分享", "动漫"];
        let items = [
            ("来自：分享/欺诈游戏", "LIAR GAME", "episode"),
            ("来自：分享/欺诈游戏", "LIAR GAME", "episode"),
            ("动漫/进击的巨人", "进击的巨人", "episode"),
            ("别的目录/千与千寻", "千与千寻", "movie"),
        ];

        let mut count = 0usize;
        let mut uniques: HashSet<String> = Default::default();
        for (path, title, kind) in items {
            if !roots.iter().any(|r| belongs(path, r)) {
                continue; // 不在任何根下的条目不进库
            }
            count += 1;
            uniques.insert(meta_key(title, if kind == "movie" { "movie" } else { "tv" }));
        }

        assert_eq!(count, 3, "两个根下共 3 条，第三个根外的条目不算");
        assert_eq!(uniques.len(), 2, "LIAR GAME 两集归一，进击的巨人一部");
        // 反例：只算第一个根的话会漏掉进击的巨人
        let only_first: usize = items
            .iter()
            .filter(|(p, _, _)| belongs(p, roots[0]))
            .count();
        assert_eq!(only_first, 2);
        assert_ne!(only_first, count, "合并多根后计数必须变大（证明不是只算一个根的 bug）");
    }

    /// [lc-2595] `cloud_library_scrape_paths` 的入参归一：去空 fid、去重、空名兜底。
    #[test]
    fn scrape_paths_normalizes_input() {
        let raw = vec![
            serde_json::json!({ "fid": " a ", "name": " 剧集 " }),
            serde_json::json!({ "fid": "a", "name": "重复" }), // 同 fid 去重
            serde_json::json!({ "fid": "", "name": "空 fid 丢弃" }),
            serde_json::json!({ "fid": "b", "name": "" }), // 空名兜底成「目录」
            serde_json::json!({ "name": "无 fid 丢弃" }),
        ];
        let mut picks: Vec<(String, String)> = Vec::new();
        for f in &raw {
            let fid = f.get("fid").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
            if fid.is_empty() {
                continue;
            }
            let name = f.get("name").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
            let name = if name.is_empty() { "目录".to_string() } else { name };
            if !picks.iter().any(|(p, _)| p == &fid) {
                picks.push((fid, name));
            }
        }
        assert_eq!(picks.len(), 2, "5 条输入应只剩 2 个有效目录");
        assert_eq!(picks[0], ("a".to_string(), "剧集".to_string()), "fid/name 要 trim");
        assert_eq!(picks[1], ("b".to_string(), "目录".to_string()), "空名兜底");
    }

    #[test]
    fn cloud_item_backward_compatible() {
        // 旧索引没有 searchTitles/folderPath/tmdbId —— 反序列化必须成功且字段为空
        let old = r#"{"provider":"115","fileId":"1","parent":"root","name":"a.mkv","kind":"movie","title":"测试"}"#;
        let it: CloudItem = serde_json::from_str(old).expect("旧索引要能读");
        assert_eq!(it.title, "测试");
        assert!(it.search_titles.is_empty());
        assert_eq!(it.tmdb_id, 0);
        assert_eq!(it.folder_path, "");
    }

    #[test]
    fn cloud_meta_backward_compatible() {
        let old = r#"{"tmdbId":123,"mediaType":"tv","title":"测试"}"#;
        let m: CloudMeta = serde_json::from_str(old).expect("旧元数据要能读");
        assert_eq!(m.tmdb_id, 123);
        assert!(m.seasons.is_empty());
        assert_eq!(m.seasons_at_ms, 0);
    }

    #[test]
    fn season_ttl_is_seven_days() {
        assert_eq!(SEASONS_TTL_MS, 7 * 24 * 3600 * 1000);
    }

    #[test]
    fn season_fetch_cap_is_bounded() {
        // 单次刮削必须有上限，否则一次点击会上百个 TMDB 请求
        assert!(MAX_SEASON_FETCH_PER_SCRAPE > 0);
        assert!(MAX_SEASON_FETCH_PER_SCRAPE <= 100);
    }

    // [lc-2586] 索引加载时用最新解析器重算 —— 用户旧索引里 26 条被旧解析器判成 movie，
    // 升级后不重扫也要变成 26 集。这个测试双向验证：旧形态必须被改写，新形态必须幂等。
    fn item(name: &str, parent: &str, kind: &str, title: &str) -> CloudItem {
        CloudItem {
            provider: "quark".into(),
            file_id: name.into(),
            parent: parent.into(),
            name: name.into(),
            size: 0,
            kind: kind.into(),
            title: title.into(),
            ep_title: String::new(),
            year: 0,
            season: 0,
            episode: 0,
            search_titles: vec![],
            folder_path: String::new(),
            tmdb_id: 0,
            bgm_id: 0,
        }
    }

    #[test]
    fn refresh_parsed_rewrites_stale_index() {
        // 旧解析器的真实产物：26 集全是 movie、标题残留方括号
        let stale = "LIAR GAME - 01 [WebRip 1080p HEVC-10bit AAC ASSx2].mkv";
        let mut st = CloudLibraryStore {
            libs: vec![CloudLib {
                provider: "quark".into(),
                roots: vec![],
                scanned_at_ms: 1,
                items: vec![item(stale, "[喵萌奶茶屋&LoliHouse][简繁日内封字幕]", "movie", "LIAR GAME - 01 [")],
                cursor: vec![],
                scraped_at_ms: 999,
            }],
        };
        assert!(refresh_parsed(&mut st), "旧形态必须被识别为需要改写");
        let it = &st.libs[0].items[0];
        assert_eq!(it.kind, "episode", "26 集必须归一成剧集");
        assert_eq!(it.episode, 1, "- 01 形态要解析出集号");
        assert_eq!(it.title, "LIAR GAME", "标题不能残留方括号");
        assert!(it.season >= 1, "剧集必须有季号");
        assert_eq!(st.libs[0].scraped_at_ms, 0, "解析变了要标回待重刮");
    }

    #[test]
    fn refresh_parsed_is_idempotent() {
        // 用新解析器算出正确结果后再跑一次，必须不产生任何变化（否则每次启动都写盘）
        let name = "[Nekomoe kissaten&LoliHouse] LIAR GAME - 07 [WebRip 1080p].mkv";
        let parent = "Q 欺诈游戏（2026）全26集/[喵萌奶茶屋&LoliHouse][简繁日内封字幕]";
        let p = parse_with_folder(name, Some(parent));
        let mut st = CloudLibraryStore {
            libs: vec![CloudLib {
                provider: "quark".into(),
                roots: vec![],
                scanned_at_ms: 1,
                items: vec![CloudItem {
                    provider: "quark".into(),
                    file_id: name.into(),
                    parent: parent.into(),
                    name: name.into(),
                    size: 0,
                    kind: if p.is_episode { "episode".into() } else { "movie".into() },
                    title: p.title.clone(),
                    ep_title: p.ep_title.clone(),
                    year: p.year,
                    season: p.season,
                    episode: p.episode,
                    search_titles: p.search_titles.clone(),
                    folder_path: String::new(),
                    tmdb_id: 7,
                    bgm_id: 0,
                }],
                cursor: vec![],
                scraped_at_ms: 12345,
            }],
        };
        assert!(!refresh_parsed(&mut st), "已是最新解析结果时不应报告变更");
        assert_eq!(st.libs[0].scraped_at_ms, 12345, "幂等时不能清掉刮削时间");
        assert_eq!(st.libs[0].items[0].tmdb_id, 7, "重算不能动 tmdb_id");
    }

    #[test]
    fn refresh_parsed_isolates_libraries() {        // 一个库有变化不该把另一个库的刮削时间也清掉
        let stable = "千与千寻 (2001) [1080p].mkv";
        let sp = parse_with_folder(stable, Some("千与千寻 (2001)"));
        let mk = |items: Vec<CloudItem>, scraped: u64| CloudLib {
            provider: "quark".into(),
            roots: vec![],
            scanned_at_ms: 1,
            items,
            cursor: vec![],
            scraped_at_ms: scraped,
        };
        let mut st = CloudLibraryStore {
            libs: vec![
                mk(
                    vec![CloudItem {
                        provider: "quark".into(),
                        file_id: stable.into(),
                        parent: "千与千寻 (2001)".into(),
                        name: stable.into(),
                        size: 0,
                        kind: if sp.is_episode { "episode".into() } else { "movie".into() },
                        title: sp.title.clone(),
                        ep_title: sp.ep_title.clone(),
                        year: sp.year,
                        season: sp.season,
                        episode: sp.episode,
                        search_titles: sp.search_titles.clone(),
                        folder_path: String::new(),
                        tmdb_id: 9,
                        bgm_id: 0,
                    }],
                    111,
                ),
                mk(
                    vec![item("LIAR GAME - 01 [WebRip].mkv", "欺诈游戏", "movie", "LIAR GAME - 01 [")],
                    222,
                ),
            ],
        };
        assert!(refresh_parsed(&mut st));
        assert_eq!(st.libs[0].scraped_at_ms, 111, "无变化的库不该被清刮削时间");
        assert_eq!(st.libs[1].scraped_at_ms, 0, "有变化的库才清");
    }

    #[test]
    fn cloud_item_and_meta_backward_compatible_without_bgm_fields() {
        let old_item_json = r#"{"provider":"quark","fileId":"f1","parent":"p","name":"a.mkv","kind":"episode","title":"葬送的芙莉莲","tmdbId":209867}"#;
        let it: CloudItem = serde_json::from_str(old_item_json).expect("旧 CloudItem JSON 应平滑反序列化");
        assert_eq!(it.tmdb_id, 209867);
        assert_eq!(it.bgm_id, 0);

        let old_meta_json = r#"{"tmdbId":209867,"mediaType":"tv","title":"葬送的芙莉莲"}"#;
        let m: CloudMeta = serde_json::from_str(old_meta_json).expect("旧 CloudMeta JSON 应平滑反序列化");
        assert_eq!(m.tmdb_id, 209867);
        assert_eq!(m.bgm_id, 0);
        assert!(m.source.is_empty());
        assert!(m.genres.is_empty());
        assert!(m.original_title.is_empty());
    }

    /// 拿用户机器上的真实索引跑一次重算，验证「26 集归一成 1 部剧」。
    ///
    /// 标 `#[ignore]`：依赖本机绝对路径，CI/别人机器上没有这个文件。
    /// 手动跑：`cargo test --lib real_index_reparse -- --ignored --nocapture`
    #[test]
    #[ignore]
    fn real_index_reparse() {
        let p = r"C:\Users\24305\AppData\Roaming\com.anibox.app\cloud-library.json";
        let Ok(s) = std::fs::read_to_string(p) else {
            eprintln!("跳过：没有真实索引 {p}");
            return;
        };
        let mut st: CloudLibraryStore = serde_json::from_str(&s).expect("真实索引要能解析");
        let before: Vec<String> = st
            .libs
            .iter()
            .flat_map(|l| l.items.iter().map(|i| format!("{}|{}", i.kind, i.title)))
            .collect();
        let changed = refresh_parsed(&mut st);
        eprintln!("changed = {changed}");
        for l in &st.libs {
            let kinds: std::collections::BTreeMap<&str, usize> =
                l.items.iter().fold(Default::default(), |mut m, i| {
                    *m.entry(i.kind.as_str()).or_default() += 1;
                    m
                });
            let titles: std::collections::BTreeSet<&str> =
                l.items.iter().map(|i| i.title.as_str()).collect();
            eprintln!(
                "provider={} items={} kinds={kinds:?} distinct_titles={}",
                l.provider,
                l.items.len(),
                titles.len()
            );
            eprintln!("  titles={titles:?}");
            let eps: Vec<u32> = l.items.iter().filter(|i| i.kind == "episode").map(|i| i.episode).collect();
            if !eps.is_empty() {
                let mut sorted = eps.clone();
                sorted.sort_unstable();
                eprintln!("  episodes={sorted:?}");
            }
        }
        // 断言面向真实数据：凡是「同一个父目录下全是同一剧名」的库，必须归一成剧集
        for l in &st.libs {
            for it in &l.items {
                if it.name.contains("LIAR GAME") {
                    assert_eq!(it.kind, "episode", "LIAR GAME 必须识别为剧集: {}", it.name);
                    assert!(!it.title.contains('['), "标题不能带方括号: {}", it.title);
                    assert!(it.episode > 0, "集号必须解析出来: {}", it.name);
                }
            }
        }
        assert!(before.len() == st.libs.iter().map(|l| l.items.len()).sum::<usize>(), "条目数不能变");
    }
}
