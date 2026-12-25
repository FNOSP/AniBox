//! 本机播放历史与评分模型（history.json / ratings.json）、剧级去重与进度回填。

use serde::{Deserialize, Serialize};
use serde_json::json;
use tauri::{AppHandle, Emitter};
use super::days::{bump_day, file_path, load_days, ratings_path, save_days, today_key};

/// [lc-1631] 容量上限：原为 500，但年度报告要能算「整年」——年初的记录会被挤掉，
/// 导致「1 月的观看」在 12 月时消失。这里两条一起上：
///   ① 上限抬到 [`MAX_ENTRIES`]（对齐原项目观看事件台账的 3000 上限）；
///   ② 另存**日级台账** `watch_days.json`（只记每天看了几部，永不裁剪）——
///      即便条目级记录滚动淘汰，报告仍能还原「哪些天在看 / 活跃天数 / 连续天数 / 月度节奏」。
/// 3000 条 JSON 约 1MB，读写仍是一次文件操作，可接受。
pub const MAX_ENTRIES: usize = 3000;

/// 富化阶段（季→剧）最多允许的**网络**请求数；缓存命中不计。
/// 兜底闸门：万一 play/list 异常大，不至于把「打开观影记录页」拖成批量拉取。
pub(super) const ENRICH_MAX_FETCHES: usize = 100;
/// 富化并发（对齐 disk_cache 的图片闸门思路：别把 NAS 压出错误页）
pub(super) const ENRICH_CONCURRENCY: usize = 6;
/// 2000-01-01 前的时间戳一律视为脏数据（epoch 0 / 进度值误当时间），对齐主仓库 MIN_VALID_TS
pub(super) const MIN_VALID_MS: u64 = 946_684_800_000;

/// 一条本机播放记录（history.json 的数组元素）
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
pub struct WatchRecord {
    /// 播放条目 guid（库内 = 集/电影 guid；在线源 = `webrs:<集页面 URL>`）。
    /// ⚠ 这不是去重键：仅用于「播放结束回填」对位与打开详情。去重见 [`series_key_of`]。
    pub guid: String,
    /// [lc-1710] **剧级去重键**：同一部剧/番剧/电影只保留一条记录。
    /// 旧 history.json 没有该键（空串）→ 读取时由 [`series_key_of`] 现算并归一化，
    /// 向后兼容、无需迁移脚本。
    #[serde(default)]
    pub series_key: String,
    /// 显示标题（剧名/电影名/番剧名）
    pub title: String,
    /// 集号标签（"S2E1"；电影为空）
    #[serde(default)]
    pub episode: String,
    /// 海报（NAS 相对路径；前端统一走 imgUrl 归一；在线源为空）
    #[serde(default)]
    pub poster: String,
    #[serde(default)]
    pub tmdb_id: String,
    #[serde(default)]
    pub bgm_id: String,
    /// 类型：Movie / Episode / ...（库内取 play/info 的 type；在线源固定 "webrs"）
    #[serde(default, rename = "type")]
    pub media_type: String,
    /// 播放时刻（毫秒时间戳）
    pub played_at: u64,
    /// 来源标记："fnos"（库内）| "webrs"（在线源）
    pub source: String,
    /// 来源名（在线源 = 规则名；库内为空）
    #[serde(default)]
    pub source_name: String,
    /// 所属季 guid（剧集；由 play/info 的 parent_guid 得到。剧 guid 在富化时补全）
    #[serde(default)]
    pub parent_guid: String,
    // ── [lc-1631] 年度报告所需字段（全部 #[serde(default)]：旧 history.json 缺这些键也能读，向后兼容）──
    /// 条目**总时长**（ms；0 = 未知）。play/info 的 `duration`（秒）折算，落盘时即有。
    #[serde(default)]
    pub duration_ms: u64,
    /// 本次**实际观看时长**（ms；0 = 未知）。播放结束时由前端回填（见 [`backfill_session`]）——
    /// 起播那一刻拿不到，如实留 0，报告侧再按「进度 × 总时长」折算（原项目同口径）。
    #[serde(default)]
    pub watched_ms: u64,
    /// 观看进度 0..1（0 = 未知）。来自飞牛 play/list 的 ts/duration，或播放结束回填。
    #[serde(default)]
    pub progress: f64,
    /// 是否看完（进度达阈值，或飞牛 watched=1）。
    #[serde(default)]
    pub finished: bool,
}

/// [lc-1616] 「我的评分 + 评语」—— 观影记录详情浮层里用户自己的评价。
///
/// 为什么落在 Rust 侧（`app_data_dir/ratings.json`）而不是 localStorage：
///   ① 本项目是 Tauri 桌面端，localStorage 会随 WebView 清缓存/换端而丢；
///   ② 与 history.json 同目录，读写路径一致，后续做「评分随历史一起备份/同步」也顺。
/// 键口径与作品聚合一致：作品 guid（剧 guid / 电影自身 guid / 在线源 `webrs:<url>`）。
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
pub struct MyRating {
    /// 5 星评分（0 = 未评；写入时夹到 0..=5）
    #[serde(default)]
    pub score: u8,
    /// 评语（可为空）
    #[serde(default)]
    pub review: String,
    /// 最后修改时刻（ms；用于展示"已保存"排序/未来增量同步）
    #[serde(default)]
    pub updated_at: u64,
}

pub fn now_ms() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

/// [lc-1710] **剧级稳定键**：同一部剧/番剧（跨集、跨季、重复观看）只算一次。
///
/// 优先级（前缀隔离，永不互撞）：
///   1. `bgm:<id>` / `tmdb:<id>` —— 作品级锚点，最稳定（跨季也同一部剧）；
///   2. `parent:<季 guid>` —— 剧集各集共用（play/info 的 parent_guid）；仅当它确实
///      不同于条目自身 guid 时才用（否则是「没有父级」的退化值，会变成按集去重）；
///   3. `title:<标题>` —— 番剧名兜底（在线源没有季 guid，只能按标题归并）；
///   4. `guid:<条目 guid>` —— 电影/个人视频等「自身即作品」的兜底。
///
/// 为什么不用条目 guid：它是**集**级，8 集就会出 8 条记录（旧实现的缺陷）。
pub fn series_key_of(r: &WatchRecord) -> String {
    if !r.series_key.trim().is_empty() {
        return r.series_key.trim().to_string();
    }
    series_key_from_parts(
        &r.guid,
        &r.parent_guid,
        &r.media_type,
        &r.tmdb_id,
        &r.bgm_id,
        &r.title,
    )
}

/// [`series_key_of`] 的字段级版本：**同一套规则**，供非历史记录场景复用
/// （例如 `lib.rs::play_item` 给 mpv 倍速持久化算剧级键，见 [`crate::playback_speed`]）。
pub fn series_key_from_parts(
    guid: &str,
    parent_guid: &str,
    media_type: &str,
    tmdb_id: &str,
    bgm_id: &str,
    title: &str,
) -> String {
    let bgm = bgm_id.trim();
    if !bgm.is_empty() {
        return format!("bgm:{bgm}");
    }
    let tmdb = tmdb_id.trim();
    if !tmdb.is_empty() {
        return format!("tmdb:{tmdb}");
    }
    let parent = parent_guid.trim();
    let guid = guid.trim();
    // 剧集类（Episode/TV/Season）与在线源：按「剧」聚合，而不是按集。
    let episodic = media_type.contains("Episode")
        || matches!(media_type, "TV" | "Season" | "webrs");
    if episodic {
        if !parent.is_empty() && parent != guid {
            return format!("parent:{parent}");
        }
        if !title.trim().is_empty() {
            return format!("title:{}", title.trim());
        }
    }
    if !guid.is_empty() {
        return format!("guid:{guid}");
    }
    if !parent.is_empty() {
        return format!("parent:{parent}");
    }
    if !title.trim().is_empty() {
        return format!("title:{}", title.trim());
    }
    String::new()
}

/// [lc-1710] 读取期归一化：补齐 `series_key` 并**按剧折叠**旧数据。
///
/// 旧 `history.json` 是「一条 guid（集）= 一条记录」，同一部剧看多集就有多条。
/// 这里按 [`series_key_of`] 分组、用 [`merge_record`] 合并（新者胜、旧字段互补），
/// 再按播放时间倒序 + 容量上限裁剪。纯函数、幂等，可在每次 `load` 安全调用；
/// 真正的落盘发生在下一次 `record`（读-改-写）。
pub fn normalize_records(list: Vec<WatchRecord>) -> Vec<WatchRecord> {
    // 先按时间升序处理，保证「后处理的更晚」→ merge_record 的 new 侧是更新的那条。
    let mut sorted: Vec<WatchRecord> = list
        .into_iter()
        .map(|mut r| {
            if r.series_key.trim().is_empty() {
                r.series_key = series_key_of(&r);
            }
            r
        })
        .collect();
    sorted.sort_by_key(|r| r.played_at);
    let mut out: Vec<WatchRecord> = Vec::new();
    let mut idx: std::collections::HashMap<String, usize> = std::collections::HashMap::new();
    for r in sorted {
        let key = r.series_key.clone();
        match idx.get(&key).copied() {
            Some(i) => {
                let old = std::mem::take(&mut out[i]);
                out[i] = merge_record(old, r);
            }
            None => {
                idx.insert(key, out.len());
                out.push(r);
            }
        }
    }
    out.sort_by(|a, b| b.played_at.cmp(&a.played_at));
    if out.len() > MAX_ENTRIES {
        out.truncate(MAX_ENTRIES);
    }
    out
}


/// 读写串行化：record 是「读-改-写」，两条播放命令几乎同时触发时不能互相覆盖。
pub(super) static LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());

/// 读取本机历史（文件不存在/损坏 → 空列表，绝不报错——观影记录页可以只显示飞牛部分）。
pub fn load(app: &AppHandle) -> Vec<WatchRecord> {
    let Some(p) = file_path(app) else {
        return Vec::new();
    };
    match std::fs::read_to_string(&p) {
        Ok(s) => normalize_records(serde_json::from_str::<Vec<WatchRecord>>(&s).unwrap_or_default()),
        Err(_) => Vec::new(),
    }
}

pub(super) fn save(app: &AppHandle, list: &[WatchRecord]) {
    let Some(p) = file_path(app) else {
        return;
    };
    if let Some(dir) = p.parent() {
        let _ = std::fs::create_dir_all(dir);
    }
    if let Ok(s) = serde_json::to_string_pretty(list) {
        let _ = std::fs::write(&p, s);
    }
}

/// 读取全部评分（文件不存在/损坏 → 空表，绝不报错）。
pub fn load_ratings(app: &AppHandle) -> std::collections::HashMap<String, MyRating> {
    let Some(p) = ratings_path(app) else {
        return Default::default();
    };
    match std::fs::read_to_string(&p) {
        Ok(s) => serde_json::from_str(&s).unwrap_or_default(),
        Err(_) => Default::default(),
    }
}

pub(super) fn save_ratings(app: &AppHandle, map: &std::collections::HashMap<String, MyRating>) {
    let Some(p) = ratings_path(app) else {
        return;
    };
    if let Some(dir) = p.parent() {
        let _ = std::fs::create_dir_all(dir);
    }
    if let Ok(s) = serde_json::to_string_pretty(map) {
        let _ = std::fs::write(&p, s);
    }
}

/// 取某作品的评分（无则 None）。
pub fn get_rating(app: &AppHandle, key: &str) -> Option<MyRating> {
    if key.is_empty() {
        return None;
    }
    load_ratings(app).remove(key)
}

/// 写某作品的评分：score 夹到 0..=5；score=0 且评语为空 → 视为「清除该条」。
/// 与 [`record`] 共用同一把锁：都是「读-改-写」，串行化避免并发互相覆盖。
pub fn set_rating(app: &AppHandle, key: &str, score: u8, review: String) {
    if key.is_empty() {
        return;
    }
    let _guard = LOCK.lock();
    let mut map = load_ratings(app);
    apply_rating(&mut map, key, score, &review);
    save_ratings(app, &map);
}

/// [`set_rating`] 的纯逻辑（供单测）：夹分 + 「空分空评语 = 删除」。
pub(super) fn apply_rating(map: &mut std::collections::HashMap<String, MyRating>, key: &str, score: u8, review: &str) {
    let score = score.min(5);
    let review = review.trim();
    if score == 0 && review.is_empty() {
        map.remove(key);
    } else {
        map.insert(
            key.to_string(),
            MyRating {
                score,
                review: review.to_string(),
                updated_at: now_ms(),
            },
        );
    }
}

/// 落一条播放记录：同 guid 覆盖更新（保留旧记录里更全的字段），超上限裁最旧。
/// [lc-1631] 同时：① 日级台账 +1；② 广播 `history-recorded`（前端据此把「播放结束回填的
/// 真实观看时长」对位到这条记录 —— 见前端 WatchHistoryView 模块级会话计时）。
pub fn record(app: &AppHandle, rec: WatchRecord) {
    if rec.guid.is_empty() {
        return;
    }
    let _guard = LOCK.lock();
    let mut list = load(app);
    // [lc-1710] 去重粒度 = 剧：同一部剧重复起播只更新、不新增（见 upsert / series_key_of）。
    let series_key = series_key_of(&rec);
    upsert(&mut list, rec.clone());
    save(app, &list);
    // 日级台账：只记「今天看了几部」，永不裁剪（报告整年可算的关键）。
    // [lc-1668] 同时记热力图去重键：作品键 = 剧级键（同一部剧各集/重看共用）。
    let mut days = load_days(app);
    bump_day(&mut days, &today_key(), &series_key, rec.source != "webrs");
    save_days(app, &days);
    // 通知前端「刚起播的是哪一条」：mpv 事件流不带 guid，前端靠这条事件知道该把时长回填给谁。
    // [progress] 一并带上 source / seriesKey：前端据此决定要不要回传飞牛（webrs 不回传）。
    let _ = app.emit(
        "history-recorded",
        json!({
            "guid": rec.guid,
            "playedAt": rec.played_at,
            "source": rec.source,
            "seriesKey": series_key,
        }),
    );
}

/// [lc-1631] 播放结束回填：把前端统计到的真实观看时长/进度/看完状态补进对应记录。
/// 起播那一刻这些量都不存在（时长要播完才知道），所以只能事后回填；
/// 回填用 max/或 累积语义，避免重放/乱序把已有数据冲小。
pub fn backfill_session(app: &AppHandle, guid: &str, watched_ms: u64, progress: f64, finished: bool) {
    if guid.is_empty() {
        return;
    }
    let _guard = LOCK.lock();
    let mut list = load(app);
    if let Some(r) = list.iter_mut().find(|r| r.guid == guid) {
        r.watched_ms = r.watched_ms.max(watched_ms);
        r.progress = r.progress.max(progress.clamp(0.0, 1.0));
        r.finished = r.finished || finished;
        save(app, &list);
    }
}

/// [progress] 进度上报纯逻辑（供单测）：把「当前位置 / 总时长」合并进一条记录。
///
/// 语义（与 [`backfill_session`] 一致，只增不减，避免 seek/乱序把数据冲小）：
///   · `duration_ms`：仅在拿到更大值时补齐（起播时可能未知）；
///   · `watched_ms`：取 `max(旧, position)` —— 位置是「实际看到哪」的下界；
///   · `progress`：`position / duration` 夹到 0..1，取较大值；
///   · `finished`：进度 ≥ 98% 时置真（与前端 92% 阈值口径独立，后端只做兜底）。
///
/// 返回是否有字段变化（调用方据此决定要不要落盘）。
pub(super) fn apply_progress(r: &mut WatchRecord, position_ms: u64, duration_ms: u64) -> bool {
    let mut changed = false;
    if duration_ms > r.duration_ms {
        r.duration_ms = duration_ms;
        changed = true;
    }
    if position_ms > r.watched_ms {
        r.watched_ms = position_ms;
        changed = true;
    }
    let dur = if duration_ms > 0 {
        duration_ms
    } else {
        r.duration_ms
    };
    if dur > 0 {
        let p = (position_ms as f64 / dur as f64).clamp(0.0, 1.0);
        if p > r.progress {
            r.progress = p;
            changed = true;
        }
        if p >= 0.98 && !r.finished {
            r.finished = true;
            changed = true;
        }
    }
    changed
}

/// [progress] 播放中定期 / 暂停 / 切集 / 退出时回传进度：**只更新已有记录，绝不新增**。
///
/// 为什么按 `guid` 找：`guid` 来自 `history-recorded`（起播时后端刚写的那条），
/// 而 `history::record` 已按剧级 `series_key` 去重 —— 因此这里命中的就是「这部剧」的唯一
/// 记录，同一部剧重复观看不会多出记录。找不到（记录已被裁剪/竞态）时静默忽略。
pub fn update_progress(app: &AppHandle, guid: &str, position_ms: u64, duration_ms: u64) -> bool {
    if guid.is_empty() {
        return false;
    }
    let _guard = LOCK.lock();
    let mut list = load(app);
    let Some(r) = list.iter_mut().find(|r| r.guid == guid) else {
        return false;
    };
    let changed = apply_progress(r, position_ms, duration_ms);
    let series_key = series_key_of(r);
    if changed {
        save(app, &list);
    }
    // [heat] 兜底：只要「有进度回传」就确保这部剧今天在日级台账里（按剧去重，重复不计数）。
    // 起播时 history::record 已经写过一次；这里只补「当时没写成/被裁掉」的缺口，
    // 正常路径下 `series` 已包含该键 → 不重复计数、也不额外写盘。
    if !series_key.trim().is_empty() {
        let today = today_key();
        let mut days = load_days(app);
        let already = days
            .get(&today)
            .map(|d| d.series.contains(series_key.trim()))
            .unwrap_or(false);
        if !already {
            bump_day(&mut days, &today, &series_key, true);
            save_days(app, &days);
        }
    }
    changed
}

/// 整季连播切集时同步更新本地历史记录的当前集号标签（如 `S1E1` → `S1E2`），
/// 保持 `r.guid` 定位键不变，避免影响后续 `update_progress` / `backfill_session`。
pub fn update_episode(app: &AppHandle, guid: &str, episode: &str) -> bool {
    let ep = episode.trim();
    if guid.is_empty() || ep.is_empty() {
        return false;
    }
    let _guard = LOCK.lock();
    let mut list = load(app);
    let Some(r) = list.iter_mut().find(|r| r.guid == guid) else {
        return false;
    };
    if r.episode == ep {
        return false;
    }
    r.episode = ep.to_string();
    r.played_at = now_ms();
    save(app, &list);
    true
}

/// 插入/更新（纯函数，供单测）：**同一部剧（series_key）**用新记录覆盖、空字段从旧记录补齐；
/// 之后按 played_at 倒序 + 裁到 [`MAX_ENTRIES`]。
///
/// [lc-1710] 去重键从「条目 guid（集）」改为「剧级 series_key」：
/// 同一部剧看第 2 集时更新原记录（刷新最近观看时间/集号/进度），而不是再插一条。
pub(super) fn upsert(list: &mut Vec<WatchRecord>, mut rec: WatchRecord) {
    if rec.series_key.trim().is_empty() {
        rec.series_key = series_key_of(&rec);
    }
    if let Some(pos) = list
        .iter()
        .position(|r| series_key_of(r) == rec.series_key)
    {
        let old = list.remove(pos);
        list.push(merge_record(old, rec));
    } else {
        list.push(rec);
    }
    list.sort_by(|a, b| b.played_at.cmp(&a.played_at));
    if list.len() > MAX_ENTRIES {
        list.truncate(MAX_ENTRIES);
    }
}

/// 同一 guid 的两条记录合并：played_at 取新的；旧记录有而新记录缺的字段保留
/// （重放时拿到的元数据可能更少，比如起播时详情页尚未刮削完成）。
/// [lc-1631] 年度报告字段：时长/进度/看完只增不减（新的那次可能还没播完 → 不能把
/// 上次看完整部的 watched_ms/finished 冲掉）。
pub(super) fn merge_record(old: WatchRecord, new: WatchRecord) -> WatchRecord {
    let keep = |n: String, o: String| if n.is_empty() { o } else { n };
    WatchRecord {
        guid: new.guid,
        series_key: keep(new.series_key, old.series_key),
        title: keep(new.title, old.title),
        episode: keep(new.episode, old.episode),
        poster: keep(new.poster, old.poster),
        tmdb_id: keep(new.tmdb_id, old.tmdb_id),
        bgm_id: keep(new.bgm_id, old.bgm_id),
        media_type: keep(new.media_type, old.media_type),
        played_at: new.played_at.max(old.played_at),
        source: keep(new.source, old.source),
        source_name: keep(new.source_name, old.source_name),
        parent_guid: keep(new.parent_guid, old.parent_guid),
        duration_ms: new.duration_ms.max(old.duration_ms),
        watched_ms: new.watched_ms.max(old.watched_ms),
        progress: new.progress.max(old.progress),
        finished: new.finished || old.finished,
    }
}

