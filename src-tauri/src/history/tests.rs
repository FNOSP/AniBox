use serde_json::json;
use std::collections::{BTreeMap, BTreeSet};
use super::days::*;
use super::merge::*;
use super::store::*;
fn rec(guid: &str, played_at: u64) -> WatchRecord {
    WatchRecord {
        guid: guid.into(),
        title: format!("T-{guid}"),
        played_at,
        source: "fnos".into(),
        ..Default::default()
    }
}

#[test]
fn apply_progress_merges_monotonically() {
    let mut r = rec("g1", 1);
    // 起播：时长未知，位置 30s → 进度按已知时长算（0 时不写 progress）
    assert!(apply_progress(&mut r, 30_000, 0));
    assert_eq!(r.watched_ms, 30_000);
    assert_eq!(r.progress, 0.0);
    // 拿到总时长（20 分钟）→ 进度 2.5%
    assert!(apply_progress(&mut r, 30_000, 1_200_000));
    assert_eq!(r.duration_ms, 1_200_000);
    assert!((r.progress - 0.025).abs() < 1e-9);
    // 往回 seek 不应把已有进度/观看时长冲小
    assert!(!apply_progress(&mut r, 10_000, 1_200_000));
    assert_eq!(r.watched_ms, 30_000);
    assert!((r.progress - 0.025).abs() < 1e-9);
    // 播到 98% 以上 → finished
    assert!(apply_progress(&mut r, 1_190_000, 1_200_000));
    assert!(r.finished);
    assert!(r.progress >= 0.98);
    // 已 finished 后重复上报同一位置 → 无变化（避免频繁写盘）
    assert!(!apply_progress(&mut r, 1_190_000, 1_200_000));
}

#[test]
fn series_upsert_keeps_single_record() {
    // 纯逻辑层面：apply_progress 只改传入记录；这里断言「同一部剧再次起播不新增记录」
    // （update_progress 只 find 不 insert 由实现保证，单测不依赖 AppHandle）。
    let mut list = vec![rec("g1", 1)];
    let before = list.len();
    let series = series_key_of(&list[0]);
    upsert(
        &mut list,
        WatchRecord {
            guid: "g2".into(),
            title: "T-g1".into(),
            played_at: 2,
            source: "fnos".into(),
            series_key: series,
            ..Default::default()
        },
    );
    // 同一部剧第二次起播仍是同一条记录（剧级去重），不是新增
    assert_eq!(list.len(), before);
}

#[test]
fn episode_label_variants() {
    assert_eq!(episode_label(2, 1), "S2E1");
    assert_eq!(episode_label(0, 5), "第5集");
    assert_eq!(episode_label(0, 0), "");
}

#[test]
fn history_visibility_policy() {
    // [lc-1747] 在线源恢复：不再按 source 隐藏，与库内条目同口径可见
    assert!(visible_in_history("webrs", ""));
    assert!(visible_in_history("Movie", "/p.webp"));
    // 个人视频：取不到封面 → 不计算；有封面则保留（[lc-1667]）
    assert!(!visible_in_history("Video", ""));
    assert!(!visible_in_history("Directory", "  "));
    assert!(visible_in_history("Video", "/p.webp"));
    // 正规影视条目缺海报（刮削失败）仍保留，避免误伤
    assert!(visible_in_history("Movie", ""));
    assert!(visible_in_history("Episode", ""));
}

#[test]
fn trim_id_parse() {
    assert_eq!(parse_trim_ids("tm1315772"), ("1315772".to_string(), String::new()));
    assert_eq!(parse_trim_ids("bg123"), (String::new(), "123".to_string()));
    // tt*（IMDb）不落：本软件用 TMDB/BGM 定位
    assert_eq!(parse_trim_ids("tt206630"), (String::new(), String::new()));
    // 纯数字按 TMDB 兜底（对齐前端口径）
    assert_eq!(parse_trim_ids("12345"), ("12345".to_string(), String::new()));
    assert_eq!(parse_trim_ids(""), (String::new(), String::new()));
}

#[test]
fn merge_dedupes_same_guid_keeps_timestamped_local() {
    // 飞牛条目无时间戳（实测）；本机记录有时间 → 保留本机，进度/集号从飞牛补齐
    let fnos = json!([{
        "guid": "g1", "tv_title": "剧名", "title": "集名", "type": "Episode",
        "ts": 50, "duration": 100, "season_number": 1, "episode_number": 2
    }]);
    let local = vec![WatchRecord {
        guid: "g1".into(),
        title: "剧名".into(),
        episode: "S1E2".into(),
        played_at: 1000,
        source: "fnos".into(),
        ..Default::default()
    }];
    let out = merge(Some(&fnos), local);
    assert_eq!(out.len(), 1);
    assert_eq!(out[0]["playedAt"], json!(1000));
    assert!((out[0]["progress"].as_f64().unwrap() - 0.5).abs() < 1e-9);
    assert_eq!(out[0]["episode"], json!("S1E2"));
}

#[test]
fn merge_prefers_newer_fnos_when_timestamped() {
    // 飞牛条目带真实时间戳且更新 → 飞牛胜（兼容接口未来补时间戳的情况）
    let fnos = json!([{
        "guid": "g1", "tv_title": "飞牛标题", "type": "Movie", "lastPlayed": 1700000000u64
    }]);
    let local = vec![WatchRecord {
        guid: "g1".into(),
        title: "本机标题".into(),
        played_at: 1600000000000,
        source: "fnos".into(),
        ..Default::default()
    }];
    let out = merge(Some(&fnos), local);
    assert_eq!(out.len(), 1);
    assert_eq!(out[0]["title"], json!("飞牛标题"));
    assert_eq!(out[0]["playedAt"], json!(1700000000000u64));
}

#[test]
fn merge_sorts_desc_and_untimed_last() {
    // 有时间的倒序在前；无时间戳的保持 play/list 原始顺序沉底
    let fnos = json!([
        { "guid": "a", "title": "飞牛A", "type": "Movie" },
        { "guid": "b", "title": "飞牛B", "type": "Movie" }
    ]);
    let local = vec![rec("c", 300), rec("d", 200)];
    let out = merge(Some(&fnos), local);
    let guids: Vec<&str> = out.iter().map(|v| v["guid"].as_str().unwrap()).collect();
    assert_eq!(guids, vec!["c", "d", "a", "b"]);
}

#[test]
fn merge_webrs_and_fnos_never_collide() {
    let fnos = json!([{ "guid": "webrs-shared", "title": "飞牛同名", "type": "Movie" }]);
    let local = vec![WatchRecord {
        guid: "webrs:https://example.com/ep1".into(),
        title: "在线源".into(),
        played_at: 500,
        source: "webrs".into(),
        ..Default::default()
    }];
    let out = merge(Some(&fnos), local);
    assert_eq!(out.len(), 2);
    assert_eq!(out[0]["source"], json!("webrs"));
    assert_eq!(out[1]["source"], json!("fnos"));
}

#[test]
fn upsert_updates_and_caps() {
    let mut list = Vec::new();
    for i in 0..(MAX_ENTRIES + 10) {
        upsert(&mut list, rec(&format!("g{i}"), i as u64 + 1));
    }
    assert_eq!(list.len(), MAX_ENTRIES);
    // 最旧的被裁掉
    assert!(!list.iter().any(|r| r.guid == "g0"));
    // 同 guid 更新：不新增、时间刷新、排到最前
    upsert(&mut list, rec("g500", 9_999_999));
    assert_eq!(list.iter().filter(|r| r.guid == "g500").count(), 1);
    assert_eq!(list[0].guid, "g500");
    // 重放时元数据变少（如海报为空）→ 旧值保留
    let mut w = WatchRecord {
        guid: "keep".into(),
        title: "标题".into(),
        poster: "/p1.webp".into(),
        played_at: 10,
        ..Default::default()
    };
    w.source = "fnos".into();
    let mut l2 = vec![w];
    upsert(
        &mut l2,
        WatchRecord {
            guid: "keep".into(),
            title: "标题".into(),
            played_at: 20,
            source: "fnos".into(),
            ..Default::default()
        },
    );
    assert_eq!(l2.len(), 1);
    assert_eq!(l2[0].poster, "/p1.webp");
    assert_eq!(l2[0].played_at, 20);
}

#[test]
fn aggregate_groups_episodes_by_series() {
    // 同一部剧的 3 集 → 1 张卡；电影各自成卡
    let items = vec![
        json!({"guid":"e3","seriesGuid":"S","title":"剧名","episode":"S1E3","poster":"/s.webp",
               "type":"Episode","playedAt":300,"progress":0.2,"source":"fnos","tmdbId":"9"}),
        json!({"guid":"e1","seriesGuid":"S","title":"剧名","episode":"S1E1","poster":"",
               "type":"Episode","playedAt":100,"progress":1.0,"source":"fnos"}),
        json!({"guid":"e2","seriesGuid":"S","title":"剧名","episode":"S1E2",
               "type":"Episode","playedAt":200,"progress":1.0,"source":"fnos"}),
        json!({"guid":"m1","title":"电影","type":"Movie","playedAt":50,"progress":0.5,"source":"fnos"}),
    ];
    let out = aggregate_by_series(&items);
    assert_eq!(out.len(), 2); // 剧(并 3 集) + 电影
    // 最近观看的剧排在前
    assert_eq!(out[0]["guid"], json!("S"));
    assert_eq!(out[0]["episode"], json!("S1E3")); // 最近一集
    assert_eq!(out[0]["episodeCount"], json!(3)); // 看了 3 集
    assert!((out[0]["progress"].as_f64().unwrap() - 0.2).abs() < 1e-9); // 最近一次进度（不是 max）
    assert_eq!(out[0]["playedAt"], json!(300)); // 取 max
    assert_eq!(out[0]["poster"], json!("/s.webp")); // 首个非空海报
    assert_eq!(out[0]["sessions"].as_array().unwrap().len(), 3); // 播放记录 = 全部集
    // 电影：自身成卡、无集号
    assert_eq!(out[1]["guid"], json!("m1"));
    assert_eq!(out[1]["type"], json!("Movie"));
    assert_eq!(out[1]["episodeCount"], json!(0));
}

#[test]
fn aggregate_keeps_untagged_items_separate() {
    // 无 seriesGuid 的条目（在线源集页 URL 各不相同）→ 各自成卡，且不与飞牛 guid 相撞
    let items = vec![
        json!({"guid":"webrs:https://x/ep1","title":"在线","type":"webrs","source":"webrs","playedAt":10}),
        json!({"guid":"webrs:https://x/ep2","title":"在线","type":"webrs","source":"webrs","playedAt":20}),
    ];
    let out = aggregate_by_series(&items);
    assert_eq!(out.len(), 2);
    assert_eq!(out[0]["source"], json!("webrs"));
    assert_eq!(out[1]["source"], json!("webrs"));
}

#[test]
fn rating_apply_clamps_and_clears() {
    let mut map: std::collections::HashMap<String, MyRating> = Default::default();
    // 夹到 5
    apply_rating(&mut map, "k", 9, "很棒");
    assert_eq!(map["k"].score, 5);
    assert_eq!(map["k"].review, "很棒");
    // 评语去首尾空白
    apply_rating(&mut map, "k", 3, "  还行  ");
    assert_eq!(map["k"].score, 3);
    assert_eq!(map["k"].review, "还行");
    // 空分 + 空评语 → 删除
    apply_rating(&mut map, "k", 0, "   ");
    assert!(!map.contains_key("k"));
}

// ── [lc-1631] 年度报告数据完整性 ──

#[test]
fn old_history_json_without_report_fields_still_parses() {
    // 旧 history.json（没有 duration_ms/watched_ms/progress/finished）必须能读，缺字段给默认值
    let old = r#"[{"guid":"g1","title":"旧记录","played_at":1700000000000,"source":"fnos"}]"#;
    let list: Vec<WatchRecord> = serde_json::from_str(old).unwrap();
    assert_eq!(list.len(), 1);
    assert_eq!(list[0].title, "旧记录");
    assert_eq!(list[0].duration_ms, 0);
    assert_eq!(list[0].watched_ms, 0);
    assert_eq!(list[0].progress, 0.0);
    assert!(!list[0].finished);
    // 再序列化回 JSON 不丢新键（未来可继续演进）
    let round: Vec<WatchRecord> =
        serde_json::from_str(&serde_json::to_string(&list).unwrap()).unwrap();
    assert_eq!(round[0].guid, "g1");
}

#[test]
fn merge_record_keeps_report_fields_monotonic() {
    // 新记录（重放、还没播完）不能把旧记录已有的真实时长/看完状态冲小
    let old = WatchRecord {
        guid: "g".into(),
        watched_ms: 3_600_000,
        duration_ms: 3_600_000,
        progress: 1.0,
        finished: true,
        played_at: 100,
        ..Default::default()
    };
    let new = WatchRecord {
        guid: "g".into(),
        played_at: 200,
        ..Default::default()
    };
    let m = merge_record(old, new);
    assert_eq!(m.watched_ms, 3_600_000);
    assert_eq!(m.duration_ms, 3_600_000);
    assert_eq!(m.progress, 1.0);
    assert!(m.finished);
    assert_eq!(m.played_at, 200);
}

#[test]
fn day_ledger_accumulates_and_drops_dirty() {
    let mut m: BTreeMap<String, DayStat> = Default::default();
    bump_day(&mut m, "2026-0-5", "剧A", true); // 2026 年 1 月 5 日（0 基月）
    bump_day(&mut m, "2026-0-5", "剧A", true); // 同一部剧同一天：count+1，heat 不增
    bump_day(&mut m, "2026-0-5", "剧B", true);
    bump_day(&mut m, "2026-11-31", "电影C", true);
    bump_day(&mut m, "2026-11-31", "在线源", false); // 在线源不计热力图
    bump_day(&mut m, "1970-0-1", "脏", true); // 脏键：年份 < 2000 → 丢弃
    let d = m.get("2026-0-5").unwrap();
    // [lc-1710] 同一部剧当天重复观看不重复计数：剧A + 剧B = 2
    assert_eq!(d.count, 2);
    assert_eq!(d.heat, 2);
    let e = m.get("2026-11-31").unwrap();
    assert_eq!(e.count, 2);
    assert_eq!(e.heat, 1);
    assert!(!m.contains_key("1970-0-1"));
}

#[test]
fn heat_days_uses_dedup_count_and_legacy_fallback() {
    let mut m: BTreeMap<String, DayStat> = Default::default();
    bump_day(&mut m, "2026-9-17", "剧A", true);
    bump_day(&mut m, "2026-9-17", "剧B", true);
    bump_day(&mut m, "2026-9-17", "剧A", true);
    let h = heat_days(&m);
    assert_eq!(h.len(), 1);
    assert_eq!(h[0]["count"], json!(2));
    assert_eq!(h[0]["y"], json!(2026));
    assert_eq!(h[0]["m0"], json!(9));
    assert_eq!(h[0]["d"], json!(17));

    // 旧台账没有 tracked 标记 → 回退用原始 count，历史天不会变空
    let mut legacy: BTreeMap<String, DayStat> = Default::default();
    legacy.insert(
        "2026-9-18".into(),
        DayStat { count: 1, ..Default::default() },
    );
    assert_eq!(heat_days(&legacy)[0]["count"], json!(1));
}

#[test]
fn local_day_key_matches_today_key() {
    // 同一时刻的本地日期转换应与 record 用的 today_key 口径一致
    assert_eq!(local_day_key(now_ms()).unwrap(), today_key());
}

#[test]
fn migration_rebuilds_legacy_days_without_overwriting_new() {
    let mut days: BTreeMap<String, DayStat> = Default::default();
    // 旧格式天：只有 count，没有 tracked/series
    days.insert(
        "2026-9-17".into(),
        DayStat { count: 1, ..Default::default() },
    );
    // 新格式天：已有去重数据，迁移不能覆盖
    days.insert(
        "2026-9-18".into(),
        DayStat {
            count: 5,
            heat: 2,
            tracked: true,
            series: ["剧X".to_string(), "剧Y".to_string()].into_iter().collect(),
        },
    );
    let mut rebuilt: BTreeMap<String, (u32, BTreeSet<String>)> = Default::default();
    rebuilt.insert(
        "2026-9-17".into(),
        (2, ["剧A".to_string(), "剧B".to_string()].into_iter().collect()),
    );
    rebuilt.insert(
        "2026-9-18".into(),
        (1, ["新剧".to_string()].into_iter().collect()),
    );
    assert!(merge_rebuilt_days(rebuilt, &mut days));
    let d = days.get("2026-9-17").unwrap();
    assert_eq!(d.count, 2);
    assert_eq!(d.heat, 2);
    assert!(d.tracked);
    assert_eq!(d.series.len(), 2);
    // 新格式天保持原样
    let e = days.get("2026-9-18").unwrap();
    assert_eq!(e.count, 5);
    assert_eq!(e.heat, 2);
    assert_eq!(e.series.len(), 2);
}

#[test]
fn legacy_electron_daycount_extraction() {
    // 模拟 Chromium localStorage 的 UTF-16LE 原始字节（键后跟 JSON 值，取最新较大值）
    let payload = "fntv_wh_daycount_v1\u{1}{\"2026-7-31\":3}\u{0}fntv_wh_daycount_v1\u{1}{\"2026-7-31\":6}";
    let bytes: Vec<u8> = payload.encode_utf16().flat_map(|u| u.to_le_bytes()).collect();
    let mut out: BTreeMap<String, u32> = Default::default();
    extract_legacy_daycounts(&bytes, &mut out);
    assert_eq!(out.get("2026-7-31"), Some(&6));
    assert!(valid_day_key("2026-7-31"));
    assert!(!valid_day_key("2026-13-1"));
    assert!(!valid_day_key("垃圾"));
}

#[test]
fn fnos_duration_and_watched_map_to_report_fields() {
    // 飞牛条目：duration(秒) → durationMs；watched=1 → finished
    let it = json!({ "guid":"g1","title":"片","type":"Movie","ts":600,"duration":1200,"watched":1 });
    let j = fnos_to_json(&it);
    assert_eq!(j["durationMs"], json!(1_200_000u64));
    assert_eq!(j["finished"], json!(true));
    assert!((j["progress"].as_f64().unwrap() - 1.0).abs() < 1e-9);
}

#[test]
fn max_entries_covers_a_full_year() {
    // 上限必须足够容纳一整年（原 500 会把年初挤掉 → 报告算不出整年）
    assert!(MAX_ENTRIES >= 3000);
}

// ── [lc-1710] 剧级去重（新规则：起播即记录；同一部剧只算一次）──

fn ep(guid: &str, parent: &str, title: &str, episode: &str, played_at: u64) -> WatchRecord {
    WatchRecord {
        guid: guid.into(),
        title: title.into(),
        episode: episode.into(),
        media_type: "Episode".into(),
        source: "fnos".into(),
        parent_guid: parent.into(),
        played_at,
        ..Default::default()
    }
}

#[test]
fn series_key_prefers_stable_show_anchors() {
    // BGM/TMDB 作品级锚点最优先（跨季仍是同一部剧）
    let mut r = ep("e1", "season1", "剧A", "S1E1", 1);
    r.bgm_id = "123".into();
    r.tmdb_id = "456".into();
    assert_eq!(series_key_of(&r), "bgm:123");
    r.bgm_id.clear();
    assert_eq!(series_key_of(&r), "tmdb:456");
    // 无锚点 → 季 guid（同剧各集共用）
    r.tmdb_id.clear();
    assert_eq!(series_key_of(&r), "parent:season1");
    // 没有父级（parent == guid）→ 退到番剧名
    let r2 = ep("e1", "e1", "剧A", "S1E1", 1);
    assert_eq!(series_key_of(&r2), "title:剧A");
    // 电影/个人视频：自身即作品
    let movie = WatchRecord {
        guid: "m1".into(),
        title: "电影".into(),
        media_type: "Movie".into(),
        ..Default::default()
    };
    assert_eq!(series_key_of(&movie), "guid:m1");
    // 在线源没有季 guid → 按番剧名归并
    let web = WatchRecord {
        guid: "webrs:https://x/ep1".into(),
        title: "在线番".into(),
        media_type: "webrs".into(),
        source: "webrs".into(),
        ..Default::default()
    };
    assert_eq!(series_key_of(&web), "title:在线番");
}

/// [speed] 倍速持久化复用同一套剧级规则：同剧不同集得到**同一个**键，不同剧不同键。
#[test]
fn series_key_from_parts_matches_record_rule() {
    // 同一部剧的第 1 集 / 第 2 集（不同条目 guid、同一季 guid）→ 同键
    let k1 = series_key_from_parts("e1", "season1", "Episode", "", "", "剧A");
    let k2 = series_key_from_parts("e2", "season1", "Episode", "", "", "剧A");
    assert_eq!(k1, "parent:season1");
    assert_eq!(k1, k2);
    // 另一部剧 → 不同键
    assert_eq!(
        series_key_from_parts("e9", "season9", "Episode", "", "", "剧B"),
        "parent:season9"
    );
    // 与 series_key_of 完全一致
    let r = ep("e1", "season1", "剧A", "S1E1", 1);
    assert_eq!(
        series_key_from_parts(&r.guid, &r.parent_guid, &r.media_type, &r.tmdb_id, &r.bgm_id, &r.title),
        series_key_of(&r)
    );
    // 电影：自身即作品
    assert_eq!(
        series_key_from_parts("m1", "", "Movie", "", "", "电影"),
        "guid:m1"
    );
    // 全空 → 空串（调用方据此决定不持久化倍速）
    assert_eq!(series_key_from_parts("", "", "", "", "", ""), "");
}

#[test]
fn first_play_creates_one_record() {
    let mut list = Vec::new();
    upsert(&mut list, ep("e1", "s1", "剧A", "S1E1", 100));
    assert_eq!(list.len(), 1);
    assert_eq!(list[0].guid, "e1");
    assert_eq!(list[0].series_key, "parent:s1");
}

#[test]
fn replay_same_show_does_not_add_record() {
    let mut list = Vec::new();
    upsert(&mut list, ep("e1", "s1", "剧A", "S1E1", 100));
    // 同一部剧的第二集：应更新原记录（不新增），并刷新最近观看时间/集号
    upsert(&mut list, ep("e2", "s1", "剧A", "S1E2", 200));
    assert_eq!(list.len(), 1, "同一部剧只能有一条记录");
    assert_eq!(list[0].guid, "e2");
    assert_eq!(list[0].episode, "S1E2");
    assert_eq!(list[0].played_at, 200);
    // 重复观看同一集：仍只有一条，时间刷新
    upsert(&mut list, ep("e2", "s1", "剧A", "S1E2", 300));
    assert_eq!(list.len(), 1);
    assert_eq!(list[0].played_at, 300);
}

#[test]
fn different_shows_create_separate_records() {
    let mut list = Vec::new();
    upsert(&mut list, ep("e1", "s1", "剧A", "S1E1", 100));
    upsert(&mut list, ep("e9", "s2", "剧B", "S1E1", 200));
    assert_eq!(list.len(), 2);
    // 倒序：最近的在前
    assert_eq!(list[0].title, "剧B");
    assert_eq!(list[1].title, "剧A");
}

#[test]
fn normalize_merges_legacy_episode_records() {
    // 旧 history.json：同一部剧 3 集 = 3 条（没有 series_key 字段）
    let legacy = vec![
        ep("e1", "s1", "剧A", "S1E1", 100),
        ep("e3", "s1", "剧A", "S1E3", 300),
        ep("e2", "s1", "剧A", "S1E2", 200),
        ep("x1", "s2", "剧B", "S1E1", 50),
    ];
    let out = normalize_records(legacy);
    assert_eq!(out.len(), 2, "旧数据按剧折叠");
    let a = out.iter().find(|r| r.title == "剧A").unwrap();
    assert_eq!(a.series_key, "parent:s1");
    assert_eq!(a.played_at, 300); // 最近一次
    assert_eq!(a.episode, "S1E3");
    assert_eq!(a.guid, "e3");
}

#[test]
fn normalize_is_idempotent() {
    let once = normalize_records(vec![
        ep("e1", "s1", "剧A", "S1E1", 100),
        ep("e2", "s1", "剧A", "S1E2", 200),
    ]);
    let twice = normalize_records(once.clone());
    assert_eq!(once.len(), twice.len());
    assert_eq!(once[0].series_key, twice[0].series_key);
    assert_eq!(once[0].played_at, twice[0].played_at);
}

#[test]
fn apply_enrich_respects_overwrite_poster_option() {
    let season = json!({
        "parent_guid": "series-99",
        "posters": ["/vertical-season.webp"],
        "trim_id": "tm54321"
    });

    // 继续观看模式（overwrite_poster = false）：保留原 16:9 横图，竖版海报单独写入 seriesPoster
    let mut cw = json!({
        "guid": "ep-1",
        "parentGuid": "season-1",
        "type": "Episode",
        "poster": "/wide-still.webp"
    });
    apply_enrich_with_options(&mut cw, &season, false);
    assert_eq!(cw["seriesGuid"], json!("series-99"));
    assert_eq!(cw["poster"], json!("/wide-still.webp"));
    assert_eq!(cw["seriesPoster"], json!("/vertical-season.webp"));
    assert_eq!(cw["tmdbId"], json!("54321"));

    // 继续观看原 poster 为空时才用季海报兜底
    let mut cw_empty = json!({
        "guid": "ep-2",
        "parentGuid": "season-1",
        "type": "Episode",
        "poster": ""
    });
    apply_enrich_with_options(&mut cw_empty, &season, false);
    assert_eq!(cw_empty["poster"], json!("/vertical-season.webp"));
    assert_eq!(cw_empty["seriesPoster"], json!("/vertical-season.webp"));

    // 观影记录模式（overwrite_poster = true）：沿用竖版海报覆盖行为
    let mut hist = json!({
        "guid": "ep-3",
        "parentGuid": "season-1",
        "type": "Episode",
        "poster": "/wide-still.webp"
    });
    apply_enrich(&mut hist, &season);
    assert_eq!(hist["poster"], json!("/vertical-season.webp"));
    assert_eq!(hist["seriesGuid"], json!("series-99"));
}
