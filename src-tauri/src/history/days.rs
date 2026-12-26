//! 观影日级台账（watch_days.json）、热力统计与旧 Electron 数据迁移。

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
use std::path::PathBuf;
use tauri::{AppHandle, Manager};
use super::store::{WatchRecord, LOCK, MIN_VALID_MS};

pub(super) fn file_path(app: &AppHandle) -> Option<PathBuf> {
    app.path().app_data_dir().ok().map(|d| d.join("history.json"))
}

pub(super) fn ratings_path(app: &AppHandle) -> Option<PathBuf> {
    app.path().app_data_dir().ok().map(|d| d.join("ratings.json"))
}

/// [lc-1631] 日级台账文件（与 history.json 同目录）。
pub(super) fn days_path(app: &AppHandle) -> Option<PathBuf> {
    app.path().app_data_dir().ok().map(|d| d.join("watch_days.json"))
}

/// [lc-1631] 单日台账：只记「这天看了几部」，跨重启累积、**永不裁剪**。
/// 键 = `"Y-M-D"`（月份 **0 基**，与原项目 `fntv_wh_daycount_v1` 及前端热力图的
/// `getMonth()` 口径一致，避免 1 月/12 月差一位）。为什么不记时长：起播时拿不到真实
/// 观看时长，硬塞估算值会污染台账；时长在报告侧按记录/均值折算，台账只保「天数」这一
/// 永不丢失的事实。
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
pub struct DayStat {
    #[serde(default)]
    pub count: u32,
    /// [lc-1668] 热力图口径：当天播放过的**作品去重数**（同一部剧一天只算一次）。
    #[serde(default)]
    pub heat: u32,
    /// [lc-1668] 是否已按新口径记录过（旧 watch_days.json 没有该字段 → false，
    /// 热力图对旧数据回退用 count，避免历史天直接变空）。
    #[serde(default)]
    pub tracked: bool,
    /// [lc-1668] 当天已计过的作品键（标题），用于同一天去重；只存标题，不存路径。
    #[serde(default)]
    pub series: BTreeSet<String>,
}

/// 本地日期 `"Y-M-D"`（月份 0 基）。record 恒在「此刻」调用，故直接用系统本地时间；
/// 非 Windows 退化为 UTC（本软件当前只发 Windows，对齐 feedback.rs 的做法）。
pub(super) fn today_key() -> String {
    #[cfg(target_os = "windows")]
    {
        use windows_sys::Win32::System::SystemInformation::GetLocalTime;
        let mut st: windows_sys::Win32::Foundation::SYSTEMTIME = unsafe { std::mem::zeroed() };
        unsafe { GetLocalTime(&mut st) };
        // wMonth 是 1..12 → 减 1 得到 0 基，与前端一致
        format!("{}-{}-{}", st.wYear, st.wMonth as i32 - 1, st.wDay)
    }
    #[cfg(not(target_os = "windows"))]
    {
        let secs = super::store::now_ms() / 1000;
        let days = (secs / 86400) as i64;
        let z = days + 719_468;
        let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
        let doe = z - era * 146_097;
        let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365;
        let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
        let mp = (5 * doy + 2) / 153;
        let d = doy - (153 * mp + 2) / 5 + 1;
        let mo = if mp < 10 { mp + 3 } else { mp - 9 };
        let y = yoe + era * 400 + if mo <= 2 { 1 } else { 0 };
        format!("{}-{}-{}", y, mo - 1, d)
    }
}

/// 读取日级台账（文件缺失/损坏 → 空表，绝不报错）。
pub fn load_days(app: &AppHandle) -> BTreeMap<String, DayStat> {
    let Some(p) = days_path(app) else {
        return Default::default();
    };
    match std::fs::read_to_string(&p) {
        Ok(s) => serde_json::from_str::<BTreeMap<String, DayStat>>(&s).unwrap_or_default(),
        Err(_) => Default::default(),
    }
}

pub(super) fn save_days(app: &AppHandle, map: &BTreeMap<String, DayStat>) {
    let Some(p) = days_path(app) else {
        return;
    };
    if let Some(dir) = p.parent() {
        let _ = std::fs::create_dir_all(dir);
    }
    if let Ok(s) = serde_json::to_string(map) {
        let _ = std::fs::write(&p, s);
    }
}

/// 台账 +1（纯逻辑，供单测）：脏键（年份 < 2000）丢弃，避免报告/热力图从脏年份起算。
/// [lc-1668] 同时维护热力图口径：
///   · `count` = 当天**去重作品数**（[lc-1710] 与 heat 同口径：同一部剧一天重复观看不重复计数）；
///   · `heat` = 当天**去重作品数**（同一部剧一天只算一次，剧级键作为作品键）；
///   · `count_for_heat=false`（在线源已搁置）不计入热力图，但仍保留一条计数痕迹。
pub(super) fn bump_day(map: &mut BTreeMap<String, DayStat>, key: &str, series_key: &str, count_for_heat: bool) {
    let y = key
        .split('-')
        .next()
        .and_then(|s| s.parse::<i32>().ok())
        .unwrap_or(0);
    if y < 2000 {
        return;
    }
    let st = map.entry(key.to_string()).or_default();
    // 旧台账迁移：没有 tracked 标记时，先把已有 count 作为热力图基数（历史无法回溯去重）
    if !st.tracked {
        st.heat = st.heat.max(st.count);
    }
    st.tracked = true;
    if count_for_heat {
        let k = series_key.trim();
        if k.is_empty() {
            st.count += 1;
        } else if st.series.insert(k.to_string()) {
            // 同一部剧当天首次出现 → count/heat 各 +1；重复观看不再计数。
            st.count += 1;
            st.heat += 1;
        }
    } else {
        st.count += 1;
    }
}

/// [lc-1668] 热力图数据：日级台账 → `[{y, m0, d, count}]`。
/// `count` = 当天**去重作品数**（同一部剧一天只算一次）；旧台账没有 `tracked` 标记时
/// 回退用原始播放次数，避免历史天直接变空（无法回溯去重，但至少保留活动痕迹）。
pub fn heat_days(map: &BTreeMap<String, DayStat>) -> Vec<Value> {
    let mut out = Vec::new();
    for (k, st) in map {
        let parts: Vec<&str> = k.split('-').collect();
        if parts.len() != 3 {
            continue;
        }
        let (Ok(y), Ok(m0), Ok(d)) = (
            parts[0].parse::<i32>(),
            parts[1].parse::<i32>(),
            parts[2].parse::<i32>(),
        ) else {
            continue;
        };
        if y < 2000 {
            continue;
        }
        let count = if st.tracked { st.heat } else { st.count };
        if count == 0 {
            continue;
        }
        out.push(json!({ "y": y, "m0": m0, "d": d, "count": count }));
    }
    out
}

/// [lc-1669] 毫秒时间戳 → 本地日期 `"Y-M-D"`（月份 0 基）。
/// 用于把旧 `history.json` 回填到日级台账；Windows 走系统本地时区（含夏令时），
/// 其他平台退化为 UTC（本软件当前只发 Windows）。
#[cfg(target_os = "windows")]
pub(super) fn local_day_key(ms: u64) -> Option<String> {
    use windows_sys::Win32::Foundation::{FILETIME, SYSTEMTIME};
    use windows_sys::Win32::System::Time::{FileTimeToSystemTime, SystemTimeToTzSpecificLocalTime};
    // FILETIME = 100ns 间隔，起点 1601-01-01；先加 Unix epoch 差值再换算。
    let ft_val = (ms as u128 + 11_644_473_600_000u128) * 10_000u128;
    let filetime = FILETIME {
        dwLowDateTime: (ft_val & 0xFFFF_FFFF) as u32,
        dwHighDateTime: (ft_val >> 32) as u32,
    };
    let mut utc_st: SYSTEMTIME = unsafe { std::mem::zeroed() };
    if unsafe { FileTimeToSystemTime(&filetime, &mut utc_st) } == 0 {
        return None;
    }
    let mut local_st: SYSTEMTIME = unsafe { std::mem::zeroed() };
    if unsafe { SystemTimeToTzSpecificLocalTime(std::ptr::null(), &utc_st, &mut local_st) } == 0 {
        return None;
    }
    Some(format!(
        "{}-{}-{}",
        local_st.wYear,
        local_st.wMonth as i32 - 1,
        local_st.wDay
    ))
}

#[cfg(not(target_os = "windows"))]
pub(super) fn local_day_key(ms: u64) -> Option<String> {
    let secs = (ms / 1000) as i64;
    let days = secs.div_euclid(86_400);
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let mo = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + if mo <= 2 { 1 } else { 0 };
    Some(format!("{}-{}-{}", y, mo - 1, d))
}

/// [lc-1669] 把旧 `history.json` 回填到日级台账（幂等，页面每次加载都可安全调用）。
/// 背景：热力图在 lc-1668 之前用「作品清单」倒推，老用户只有 history.json / 旧 watch_days；
/// 升级后把已有播放记录补成「按天 + 按作品去重」的台账，历史天才有数据。
pub fn migrate_days_from_history(app: &AppHandle, records: &[WatchRecord]) {
    if records.is_empty() {
        return;
    }
    // 按天聚合：count = 记录条数（history.json 一条 guid 只留最近一次，无法还原真实次数），
    // heat = 去重作品数；在线源已搁置，不参与。
    let mut rebuilt: BTreeMap<String, (u32, BTreeSet<String>)> = BTreeMap::new();
    for r in records {
        if r.played_at < MIN_VALID_MS || r.source == "webrs" {
            continue;
        }
        let Some(key) = local_day_key(r.played_at) else {
            continue;
        };
        let series = if r.title.trim().is_empty() {
            r.guid.clone()
        } else {
            r.title.clone()
        };
        let e = rebuilt.entry(key).or_default();
        e.0 += 1;
        e.1.insert(series);
    }
    if rebuilt.is_empty() {
        return;
    }
    let _guard = LOCK.lock();
    let mut days = load_days(app);
    if merge_rebuilt_days(rebuilt, &mut days) {
        save_days(app, &days);
    }
}

/// 纯逻辑：把回填数据并入台账。已有 `tracked` 的天保留（新口径数据更准），
/// 旧格式天用回填值补上（count 取较大者，heat/series 来自历史记录）。
pub(super) fn merge_rebuilt_days(
    rebuilt: BTreeMap<String, (u32, BTreeSet<String>)>,
    days: &mut BTreeMap<String, DayStat>,
) -> bool {
    let mut changed = false;
    for (key, (count, series)) in rebuilt {
        let st = days.entry(key).or_default();
        if st.tracked {
            continue;
        }
        st.count = st.count.max(count);
        st.heat = series.len() as u32;
        st.series = series;
        st.tracked = true;
        changed = true;
    }
    changed
}

/// [lc-1670] 旧 Electron 版热力图台账迁移。
/// 旧版把 `fntv_wh_daycount_v1`（形如 `{"2026-7-31":6}`，月份 0 基）存在
/// `%APPDATA%/fntv/Partitions/*/Local Storage/leveldb`；新版 localStorage 不同源读不到，
/// 这里直接扫描旧 LevelDB 的 .log/.ldb 原始字节提取该键（一次/进程，幂等）。
#[cfg(target_os = "windows")]
pub fn migrate_legacy_electron_days(app: &AppHandle) {
    use std::sync::Once;
    static ONCE: Once = Once::new();
    ONCE.call_once(|| {
        let Some(appdata) = std::env::var_os("APPDATA") else {
            return;
        };
        // 旧 Electron 版的 userData 目录名可能是 fntv / Fntv-Plus 等：
        // 扫描 %APPDATA% 下所有名字含 fntv 的目录，取其 Local Storage / Partitions。
        let mut dirs: Vec<PathBuf> = Vec::new();
        if let Ok(entries) = std::fs::read_dir(PathBuf::from(appdata)) {
            for e in entries.flatten() {
                let name = e.file_name().to_string_lossy().to_lowercase();
                if !name.contains("fntv") || !e.path().is_dir() {
                    continue;
                }
                let base = e.path();
                dirs.push(base.join("Local Storage").join("leveldb"));
                if let Ok(parts) = std::fs::read_dir(base.join("Partitions")) {
                    for p in parts.flatten() {
                        let p = p.path().join("Local Storage").join("leveldb");
                        if p.is_dir() {
                            dirs.push(p);
                        }
                    }
                }
            }
        }
        let mut legacy: BTreeMap<String, u32> = BTreeMap::new();
        for dir in dirs {
            let Ok(entries) = std::fs::read_dir(&dir) else {
                continue;
            };
            for e in entries.flatten() {
                let path = e.path();
                let ext = path.extension().and_then(|s| s.to_str()).unwrap_or("");
                if ext != "log" && ext != "ldb" {
                    continue;
                }
                if let Ok(bytes) = std::fs::read(&path) {
                    extract_legacy_daycounts(&bytes, &mut legacy);
                }
            }
        }
        if legacy.is_empty() {
            return;
        }
        let _guard = LOCK.lock();
        let mut days = load_days(app);
        let mut changed = false;
        for (key, count) in legacy {
            if !valid_day_key(&key) {
                continue;
            }
            let st = days.entry(key).or_default();
            // 新版已按「作品去重」记过的天不覆盖（旧数据只有次数，粒度更粗）
            if st.tracked {
                continue;
            }
            if count > st.count {
                st.count = count;
                changed = true;
            }
        }
        if changed {
            save_days(app, &days);
        }
    });
}

#[cfg(not(target_os = "windows"))]
pub fn migrate_legacy_electron_days(_app: &AppHandle) {}

/// 从 LevelDB 原始字节里提取旧键 `fntv_wh_daycount_v1` 的 JSON 值（UTF-16LE / UTF-8 都试）。
pub(super) fn extract_legacy_daycounts(bytes: &[u8], out: &mut BTreeMap<String, u32>) {
    const KEY: &str = "fntv_wh_daycount_v1";
    // UTF-16LE 解码（Chromium localStorage 字符串按 UTF-16 存）
    let utf16: Vec<u16> = bytes
        .chunks_exact(2)
        .map(|c| u16::from_le_bytes([c[0], c[1]]))
        .collect();
    let text16 = String::from_utf16_lossy(&utf16);
    extract_json_after_key(&text16, KEY, out);
    // 兜底：部分旧版本/工具写入的是 UTF-8
    if let Ok(text8) = std::str::from_utf8(bytes) {
        extract_json_after_key(text8, KEY, out);
    }
}

/// 在文本里找 `key`，取其后第一个平衡的 `{...}` 解析成 `日期 → 次数`，同键取较大值。
pub(super) fn extract_json_after_key(text: &str, key: &str, out: &mut BTreeMap<String, u32>) {
    let mut from = 0usize;
    while let Some(pos) = text[from..].find(key) {
        let after = from + pos + key.len();
        let window = &text[after..];
        if let Some(rel) = window.find('{') {
            // 键和值之间可能有少量二进制字符；只在前 200 个字符内找 JSON 起点
            if rel <= 200 {
                if let Some(json) = balanced_json(&window[rel..]) {
                    if let Ok(map) = serde_json::from_str::<BTreeMap<String, u32>>(json) {
                        for (k, v) in map {
                            out.entry(k).and_modify(|x| *x = (*x).max(v)).or_insert(v);
                        }
                    }
                }
            }
        }
        from = after;
    }
}

/// 取字符串开头第一个平衡的 `{...}`（正确处理 JSON 字符串内的花括号/转义）。
pub(super) fn balanced_json(s: &str) -> Option<&str> {
    let mut depth = 0i32;
    let mut in_str = false;
    let mut esc = false;
    for (i, c) in s.char_indices() {
        if in_str {
            if esc {
                esc = false;
            } else if c == '\\' {
                esc = true;
            } else if c == '"' {
                in_str = false;
            }
        } else {
            match c {
                '"' => in_str = true,
                '{' => depth += 1,
                '}' => {
                    depth -= 1;
                    if depth == 0 {
                        return Some(&s[..=i]);
                    }
                }
                _ => {}
            }
        }
    }
    None
}

/// 合法日期键（`Y-M-D`，月份 0 基）：挡掉 localStorage 里的脏数据。
pub(super) fn valid_day_key(k: &str) -> bool {
    let parts: Vec<&str> = k.split('-').collect();
    if parts.len() != 3 {
        return false;
    }
    let (Ok(y), Ok(m), Ok(d)) = (
        parts[0].parse::<i32>(),
        parts[1].parse::<i32>(),
        parts[2].parse::<i32>(),
    ) else {
        return false;
    };
    y >= 2000 && (0..=11).contains(&m) && (1..=31).contains(&d)
}

