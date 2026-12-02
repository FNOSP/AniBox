//! [lc-2629] 资源搜索 / 资源站点（合并自 BoxPlayer 的「搜索 → 搜索全网」与「分享 → 资源网站」）。
//!
//! 两件事合在一个页面里，因此后端也只放这一个模块：
//!
//! **一、资源搜索（PanHub 聚合）**
//! 走 BoxPlayer 自建聚合服务（`https://api.boxplayer.cc/api`，PanSou 系部署）：
//!   · `GET /search?kw=&res=merged_by_type&src=plugin&plugins=<全部>` —— 插件源
//!   · `GET /search?kw=&res=merged_by_type&src=tg&channels=<全部>&conc=N` —— TG 频道源
//! 实测（2026-12-02）两个请求并发跑完约 6–7s，合并结果 355 + 189 条，
//! 覆盖 115/quark/aliyun/uc/baidu/xunlei/tianyi/123/guangya/magnet 等平台。
//!
//! 为什么**不照抄**它的「逐插件 / 逐批频道各发一个请求 + 客户端 AbortController 拼流」：
//!   · 那个设计是为了在 Electron 里做「先到先显示」的增量渲染；我们是 Rust 侧一把并发，
//!     上游本来就支持 `plugins=`/`channels=` 逗号并列，一次请求就能拿全量，少了 71+111 次
//!     往返，也不会因为浏览器并发上限被卡住。
//!   · 前端一次拿到完整结果即可（真机实测 6–7s，期间有骨架态），不需要流式。
//!
//! **二、资源站点导航**
//! 站点表来自上游 `shareSiteConfig.json`（gitee `zhannao/resource`，两级 base64 编码）。
//! 我们把它**解码后内嵌进二进制**（`assets/resource_sites.json`），原因：
//!   · 上游那个 gitee 仓库是别人的个人仓库，随时可能消失；站点表不是实时数据，
//!     内嵌后离线可用、不会因为上游改了就把功能弄坏。
//!   · `resource_sites_refresh` 允许用户手动从上游再拉一次（策略：拉成功就用新的、
//!     失败保留内置表），与 IPTV 的「内置默认 + 可自定义」同一套思路。
//!
//! 站点本身**只做导航**：点开交给内置浏览器窗口（`open_browser_window`，已有命令），
//! 不在我们进程里加载第三方页面、不注入脚本、不代登录 —— 与上游 Electron 版用
//! `<webview nodeintegration>` 加载第三方站点的做法相比，我们的边界更小。
//!
//! NOT IMPLEMENTED：站点表的定时自动刷新（只有手动刷新）、站点健康检查。
//! 上游的「资源站」还会在页面内拦截阿里云盘分享链接并自动弹「导入分享」；
//! 我们的网盘侧尚无分享转存（`cloud.rs` 没有 transfer 命令），因此不做该联动，
//! 站点页保持纯导航，链接由用户自己复制。

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::BTreeMap;
use std::sync::OnceLock;

/// 上游聚合服务。与 BoxPlayer 客户端同一地址（`Config.BOXPLAYER_API_URL`）。
const PANHUB_BASE: &str = "https://api.boxplayer.cc/api";
/// 站点表上游（两级 base64：外层是 gitee API 的 file 对象，内层才是真 JSON）。
const SITES_UPSTREAM: &str =
    "https://gitee.com/api/v5/repos/zhannao/resource/contents/shareSiteConfig.json";
/// 内置站点表（解码后的明文 JSON，随二进制分发）。
const SITES_BUILTIN: &str = include_str!("../assets/resource_sites.json");

/// [lc-2636] 上游源内并发数（实测最优点，见 `search_one` 注释）。
const TG_CONC: usize = 16;
const PLUGIN_CONC: usize = 4;

fn client() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent("AniBox/1.0")
            .timeout(std::time::Duration::from_secs(30))
            .build()
            .unwrap_or_default()
    })
}

// ───────────────────────── 资源搜索 ─────────────────────────

/// 搜索源集合：plugins / channels 由上游 `/health` 给出，拿不到时用内置兜底。
///
/// 兜底表是 2026-12-02 实测快照里**确认有召回**的那部分（`diduan`/`xiaokupan`/
/// `quarkres` 等）；不把 111 个频道名硬编码进来是因为上游频道增删很频繁，
/// 硬编码一份只会变成「明明上游有、我们却搜不到」。
const FALLBACK_PLUGINS: &[&str] = &[
    "diduan", "xiaokupan", "quarkres", "haitunsou", "duoduo", "erxiaopan", "aipan", "jutoushe",
];
const FALLBACK_CHANNELS: &[&str] = &[
    "shareAliyun",
    "Quark_Movies",
    "SharePanFilms",
    "yunpanxunlei",
    "yunpanquark",
    "Aliyun_4K_Movies",
];

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct ResourceSources {
    #[serde(default)]
    pub plugins: Vec<String>,
    #[serde(default)]
    pub channels: Vec<String>,
}

fn sources_cache_key() -> &'static str {
    "resource:panhub:sources:v1"
}

/// [lc-2636] single-flight：`/health` 实测 0.8–1.3s，且它**没法与搜索请求并发**
/// （得先拿到 plugins/channels 列表才能发搜索）。所以：
///   · 资源页一挂载就调 `resource_hot_searches`，那里顺带后台预热一次源列表；
///   · 本锁保证「预热」与「用户此刻正好点了搜索」不会重复打同一个请求。
fn sources_lock() -> &'static tokio::sync::Mutex<()> {
    static L: OnceLock<tokio::sync::Mutex<()>> = OnceLock::new();
    L.get_or_init(|| tokio::sync::Mutex::new(()))
}

/// 取上游源集合。缓存 6h —— `/health` 返回 71 插件 + 111 频道，字段不多但不是每次搜索
/// 都值得重拉一次（搜索本身已经几秒了，不能再叠一次往返）。
async fn panhub_sources() -> ResourceSources {
    if let Some(v) = crate::disk_cache::json_get(sources_cache_key(), 6 * 3600) {
        if let Ok(s) = serde_json::from_value::<ResourceSources>(v) {
            if !s.plugins.is_empty() || !s.channels.is_empty() {
                return s;
            }
        }
    }
    // 到这里说明缓存没有/过期。拿锁再查一次缓存（等锁期间别的请求可能已经填好了）。
    let _guard = sources_lock().lock().await;
    if let Some(v) = crate::disk_cache::json_get(sources_cache_key(), 6 * 3600) {
        if let Ok(s) = serde_json::from_value::<ResourceSources>(v) {
            if !s.plugins.is_empty() || !s.channels.is_empty() {
                return s;
            }
        }
    }
    let url = format!("{PANHUB_BASE}/health");
    if let Ok(resp) = client().get(&url).send().await {
        if resp.status().is_success() {
            if let Ok(v) = resp.json::<Value>().await {
                let pick = |k: &str| -> Vec<String> {
                    v.get(k)
                        .and_then(|x| x.as_array())
                        .map(|a| {
                            a.iter()
                                .filter_map(|i| i.as_str())
                                .map(|s| s.trim().to_string())
                                .filter(|s| !s.is_empty())
                                .collect()
                        })
                        .unwrap_or_default()
                };
                let s = ResourceSources { plugins: pick("plugins"), channels: pick("channels") };
                if !s.plugins.is_empty() || !s.channels.is_empty() {
                    crate::disk_cache::json_put(
                        sources_cache_key(),
                        &serde_json::to_value(&s).unwrap_or(Value::Null),
                    );
                    return s;
                }
            }
        }
    }
    ResourceSources {
        plugins: FALLBACK_PLUGINS.iter().map(|s| s.to_string()).collect(),
        channels: FALLBACK_CHANNELS.iter().map(|s| s.to_string()).collect(),
    }
}

/// 单条结果（前端只认这几个字段，与上游对齐）。
#[derive(Debug, Clone, Serialize)]
pub struct ResourceLink {
    pub url: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub password: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub note: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub datetime: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub source: String,
}

/// 把上游 `merged_by_type` 归一化成 `平台 -> 链接[]`，同时按 url 去重。
///
/// 去重的必要性：插件源与频道源覆盖面重叠（同一个夸克链接常被两三个 TG 频道同时转），
/// 两个请求合并后必然出现重复；上游自己只做单请求内的去重。
fn normalize_merged(v: &Value) -> BTreeMap<String, Vec<ResourceLink>> {
    let mut out: BTreeMap<String, Vec<ResourceLink>> = BTreeMap::new();
    let Some(map) = v.get("merged_by_type").and_then(|x| x.as_object()) else {
        return out;
    };
    for (platform, arr) in map {
        let Some(items) = arr.as_array() else { continue };
        let bucket = out.entry(platform.clone()).or_default();
        for item in items {
            let Some(url) = item.get("url").and_then(|x| x.as_str()) else { continue };
            if url.trim().is_empty() {
                continue;
            }
            if bucket.iter().any(|e| e.url == url) {
                continue;
            }
            let s = |k: &str| {
                item.get(k).and_then(|x| x.as_str()).unwrap_or("").trim().to_string()
            };
            bucket.push(ResourceLink {
                url: url.trim().to_string(),
                password: s("password"),
                note: s("note"),
                datetime: s("datetime"),
                source: s("source"),
            });
        }
        if bucket.is_empty() {
            out.remove(platform);
        }
    }
    out
}

/// 一个请求打全量插件（或频道），返回归一化后的 `平台 -> 链接[]`。
///
/// [lc-2636] `conc` = 上游的**源内并发数**（同时打几个插件/频道）。实测同一份关键词、
/// 同一批源，只调这个参数就差一倍：
///   · tg：conc=8 → 1687ms；conc=16 → 1033ms；conc=32/64 → 反而回升到 1.3s
///   · plugin：conc=4 → 941ms；conc=8/16 → 1.9–2.1s（插件源本身慢，加了没用）
/// 所以两个源族分别取值，不搞「一个大值通吃」。
async fn search_one(kind: &str, keyword: &str, names: &[String]) -> Result<Value, String> {
    if names.is_empty() {
        return Ok(Value::Null);
    }
    let joined = names.join(",");
    let url = match kind {
        "tg" => format!("{PANHUB_BASE}/search?kw={}&res=merged_by_type&src=tg&channels={}&conc={TG_CONC}",
            urlencode(keyword), urlencode(&joined)),
        _ => format!("{PANHUB_BASE}/search?kw={}&res=merged_by_type&src=plugin&plugins={}&conc={PLUGIN_CONC}",
            urlencode(keyword), urlencode(&joined)),
    };
    let resp = client().get(&url).send().await.map_err(|e| format!("搜索请求失败: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("搜索失败: HTTP {}", resp.status()));
    }
    let v = resp.json::<Value>().await.map_err(|e| format!("搜索结果解析失败: {e}"))?;
    if let Some(code) = v.get("code").and_then(|c| c.as_i64()) {
        if code != 0 {
            let msg = v.get("message").and_then(|m| m.as_str()).unwrap_or("未知错误");
            return Err(format!("搜索失败: {msg}"));
        }
    }
    Ok(v.get("data").cloned().unwrap_or(v))
}

/// 极简 URL 编码（只处理搜索词与逗号分隔的源名，避免为一个函数引 url crate）。
fn urlencode(s: &str) -> String {
    let mut out = String::with_capacity(s.len() * 3);
    for b in s.as_bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' | b',' => {
                out.push(*b as char)
            }
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    out
}

/// 全网资源搜索（插件源 + TG 频道源并发，合并去重）。
#[tauri::command]
pub async fn resource_search(keyword: String) -> Result<Value, String> {
    let kw = keyword.trim().to_string();
    if kw.len() < 1 {
        return Ok(json!({ "total": 0, "platforms": {} }));
    }
    let sources = panhub_sources().await;
    // 两个上游请求并发。任一成功即返回部分结果；两个都失败才报错 ——
    // 上游两个源族的可用性彼此独立（实测经常一边 0 一边几百条）。
    let (a, b) = tokio::join!(
        search_one("plugin", &kw, &sources.plugins),
        search_one("tg", &kw, &sources.channels),
    );
    let mut merged = BTreeMap::new();
    let mut ok_any = false;
    for r in [a, b] {
        match r {
            Ok(v) if !v.is_null() => {
                ok_any = true;
                for (k, items) in normalize_merged(&v) {
                    let bucket = merged.entry(k).or_insert_with(Vec::new);
                    for it in items {
                        if !bucket.iter().any(|e: &ResourceLink| e.url == it.url) {
                            bucket.push(it);
                        }
                    }
                }
            }
            Ok(_) => ok_any = true,
            Err(e) => {
                crate::libmpv::trace(&format!("[resource] 搜索源失败: {e}"));
            }
        }
    }
    if !ok_any {
        return Err("搜索源暂时不可用，请稍后重试".into());
    }
    // [lc-2636] 每个平台内按发布时间**降序**（新的在前）。上游两个源族各自按自己的顺序返回，
    // 合并后是乱的；用户要的是「先看新的」，所以排序必须在后端定一次，前端不再重排。
    // 上游 datetime 实测全部是 RFC3339（`2026-03-28T12:01:01Z`），423 条里 0 条不可解析；
    // 但仍有极老的脏值（`0001-01-01`），以及空串 —— 统一当「无时间」排到**最后**，
    // 而不是当成 1970 年最早。同时间戳的保持原有相对顺序（稳定排序）。
    for bucket in merged.values_mut() {
        bucket.sort_by(|a, b| {
            match (parse_dt(&a.datetime), parse_dt(&b.datetime)) {
                (Some(x), Some(y)) => y.cmp(&x),
                (Some(_), None) => std::cmp::Ordering::Less,
                (None, Some(_)) => std::cmp::Ordering::Greater,
                (None, None) => std::cmp::Ordering::Equal,
            }
        });
    }
    let total: usize = merged.values().map(|v| v.len()).sum();
    Ok(json!({ "total": total, "platforms": merged }))
}

/// 解析上游 `datetime` 成可比较的「秒级时间戳」（UTC）。
///
/// 实测上游混用三种格式（同一次请求里同时出现，2026-12-02 采样 468 条）：
///   · `2020-11-17T02:43:25Z`                         302 条（UTC，秒级）
///   · `2026-12-02T20:48:23+08:00`                    123 条（东八区，秒级）
///   · `2026-12-02T20:48:29.397226665+08:00`           43 条（东八区 + 纳秒）
/// 只认 `Z` 会把后两种当「不可解析」→ 全部垫底，排序静默失效（真机验证抓到的 bug）。
/// 因此必须：数字小数秒截断、`±HH:MM` 时区换算到 UTC。
///
/// 不引 chrono（项目零新增依赖），手写够用；解析失败返回 None。
fn parse_dt(s: &str) -> Option<i64> {
    let b = s.trim().as_bytes();
    // 最短形如 1970-01-01T00:00:00（19 字节；时区后缀可选）
    if b.len() < 19 || b[4] != b'-' || b[7] != b'-' || (b[10] != b'T' && b[10] != b' ') {
        return None;
    }
    let num = |from: usize, len: usize| -> Option<i64> {
        let mut v: i64 = 0;
        for i in from..from + len {
            let c = *b.get(i)?;
            if !c.is_ascii_digit() {
                return None;
            }
            v = v * 10 + (c - b'0') as i64;
        }
        Some(v)
    };
    let (y, mo, d) = (num(0, 4)?, num(5, 2)?, num(8, 2)?);
    let (h, mi, sec) = (num(11, 2)?, num(14, 2)?, num(17, 2)?);
    if !(1..=12).contains(&mo) || h > 23 || mi > 59 || sec > 60 {
        return None;
    }
    // 按真实月份天数校验（漏了这条 2023-02-29 会被算成 3-01，静默错一天）。
    // 秒=60（闰秒）也算合法，只做上限约束。
    let leap = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0;
    let dim: i64 = match mo {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        _ => {
            if leap {
                29
            } else {
                28
            }
        }
    };
    if !(1..=dim).contains(&d) {
        return None;
    }

    // 时区：从第 19 字节往后看。`Z`/空 = UTC；`±HH:MM` 换算成偏移秒。
    let mut off_sec: i64 = 0;
    let mut i = 19;
    if i < b.len() && b[i] == b'.' {
        // 跳过小数秒（可能是纳秒，9 位）——我们只要秒级精度
        i += 1;
        while i < b.len() && b[i].is_ascii_digit() {
            i += 1;
        }
    }
    if i < b.len() {
        match b[i] {
            b'Z' | b'z' => {}
            b'+' | b'-' => {
                let sign: i64 = if b[i] == b'-' { -1 } else { 1 };
                i += 1;
                // `+08:00` / `+0800` / `+08`
                let oh = num(i, 2)?;
                i += 2;
                if i < b.len() && b[i] == b':' {
                    i += 1;
                }
                let om = if i + 2 <= b.len() { num(i, 2)? } else { 0 };
                if oh > 23 || om > 59 {
                    return None;
                }
                off_sec = sign * (oh * 3600 + om * 60);
            }
            _ => return None,
        }
    }
    Some(days_from_civil(y, mo, d) * 86_400 + h * 3600 + mi * 60 + sec - off_sec)
}

/// 公历年月日 → 1970-01-01 起的天数（Howard Hinnant 的 days_from_civil 算法）。
/// 用整数运算避免手写闰年分支写错 —— 这段算法的正确性有成熟出处。
fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400; // [0, 399]
    let mp = (m + 9) % 12; // 3 月 -> 0
    let doy = (153 * mp + 2) / 5 + d - 1; // [0, 365]
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy; // [0, 146096]
    era * 146_097 + doe - 719_468
}

/// [lc-2636] 预热源列表（`/health`）。前端资源页一挂载就调，把 0.8–1.3s 的冷启动
/// 挪到用户还在看热搜/输入关键词的时候，搜索时直接用缓存。
///
/// 不阻塞 UI：即使失败也只是退化成「搜索时现取」，不影响功能。
#[tauri::command]
pub async fn resource_prewarm_sources() -> Result<(), String> {
    let _ = panhub_sources().await;
    Ok(())
}

/// 搜索热度（首页展示的标签云数据）。
#[tauri::command]
pub async fn resource_hot_searches(limit: Option<u32>) -> Result<Value, String> {
    let n = limit.unwrap_or(25).clamp(1, 50);
    let key = format!("resource:panhub:hot:v1:{n}");
    if let Some(v) = crate::disk_cache::json_get(&key, 30 * 60) {
        return Ok(v);
    }
    let url = format!("{PANHUB_BASE}/hot-searches?limit={n}");
    let resp = client().get(&url).send().await.map_err(|e| format!("热搜请求失败: {e}"))?;
    let v = resp.json::<Value>().await.map_err(|e| format!("热搜解析失败: {e}"))?;
    let items = v
        .get("data")
        .and_then(|d| d.get("hotSearches"))
        .and_then(|h| h.as_array())
        .cloned()
        .unwrap_or_default();
    let list: Vec<Value> = items
        .iter()
        .filter_map(|i| {
            let term = i.get("term").and_then(|t| t.as_str())?.trim().to_string();
            if term.is_empty() {
                return None;
            }
            Some(json!({
                "term": term,
                "score": i.get("score").and_then(|s| s.as_f64()).unwrap_or(0.0),
            }))
        })
        .take(n as usize)
        .collect();
    let out = json!({ "items": list });
    crate::disk_cache::json_put(&key, &out);
    Ok(out)
}

// ───────────────────────── 资源站点 ─────────────────────────

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ResourceSite {
    pub title: String,
    pub url: String,
    #[serde(default)]
    pub tip: String,
    #[serde(default)]
    pub group: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ResourceSiteGroup {
    pub group: String,
    pub title: String,
}

fn parse_site_table(v: &Value) -> (Vec<ResourceSiteGroup>, Vec<ResourceSite>) {
    let groups = v
        .get("groups")
        .and_then(|g| g.as_array())
        .map(|a| {
            a.iter()
                .filter_map(|i| {
                    Some(ResourceSiteGroup {
                        group: i.get("group")?.as_str()?.to_string(),
                        title: i.get("title")?.as_str()?.to_string(),
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    let sites = v
        .get("sites")
        .and_then(|s| s.as_array())
        .map(|a| {
            a.iter()
                .filter_map(|i| {
                    let title = i.get("title")?.as_str()?.trim().to_string();
                    let url = i.get("url")?.as_str()?.trim().to_string();
                    if title.is_empty() || url.is_empty() {
                        return None;
                    }
                    Some(ResourceSite {
                        title,
                        url,
                        tip: i.get("tip").and_then(|t| t.as_str()).unwrap_or("").to_string(),
                        group: i.get("group").and_then(|t| t.as_str()).unwrap_or("").to_string(),
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    (groups, sites)
}

/// 站点表：优先读「上次手动刷新落盘的那份」，没有就用内置快照。
fn site_table() -> (Vec<ResourceSiteGroup>, Vec<ResourceSite>) {
    if let Some(v) = crate::disk_cache::json_get(SITES_CACHE_KEY, 0) {
        let (g, s) = parse_site_table(&v);
        if !s.is_empty() {
            return (g, s);
        }
    }
    let builtin: Value = serde_json::from_str(SITES_BUILTIN).unwrap_or(Value::Null);
    let (g, s) = parse_site_table(&builtin);
    if s.is_empty() {
        // 内置表都解析不出来 = 打包缺文件（include_str 保证不会），返回空表不 panic。
        return (Vec::new(), Vec::new());
    }
    (g, s)
}

const SITES_CACHE_KEY: &str = "resource:sites:v1";

/// 资源站点列表（分组 + 站点）。
#[tauri::command]
pub async fn resource_sites() -> Result<Value, String> {
    let (groups, sites) = site_table();
    let counts: BTreeMap<&str, usize> = sites.iter().fold(BTreeMap::new(), |mut m, s| {
        *m.entry(s.group.as_str()).or_insert(0) += 1;
        m
    });
    let groups_out: Vec<Value> = groups
        .iter()
        .map(|g| {
            json!({
                "group": g.group,
                "title": g.title,
                "count": counts.get(g.group.as_str()).copied().unwrap_or(0),
            })
        })
        .collect();
    Ok(json!({ "groups": groups_out, "sites": sites }))
}

/// 从上游重新拉站点表（成功落盘并返回新表；失败保留现有表并报错）。
///
/// 上游是两级 base64：gitee 的 file 对象里 `content` 是 base64(JSON)，
/// 少数情况下上游直接给明文 JSON —— 两种都认。
#[tauri::command]
pub async fn resource_sites_refresh() -> Result<Value, String> {
    let resp = client()
        .get(SITES_UPSTREAM)
        .send()
        .await
        .map_err(|e| format!("拉取站点表失败: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("拉取站点表失败: HTTP {}", resp.status()));
    }
    let outer = resp.json::<Value>().await.map_err(|e| format!("站点表解析失败: {e}"))?;
    let inner: Value = if let Some(content) = outer.get("content").and_then(|c| c.as_str()) {
        // base64 里带换行，必须清掉再解。
        let cleaned: String = content.chars().filter(|c| !c.is_whitespace()).collect();
        let bytes = b64decode(&cleaned).ok_or_else(|| "站点表 base64 解码失败".to_string())?;
        let s = String::from_utf8(bytes).map_err(|_| "站点表不是合法 UTF-8".to_string())?;
        serde_json::from_str(&s).map_err(|e| format!("站点表 JSON 解析失败: {e}"))?
    } else if outer.get("SSList").is_some() {
        outer
    } else {
        return Err("站点表格式不认识（既不是 gitee file 对象也不是明文）".into());
    };
    // 上游的 url 可能是 base64（部分条目还带 `*`/`**` 填充痕迹），逐条归一化。
    let groups = inner
        .get("GroupList")
        .and_then(|g| g.as_array())
        .map(|a| {
            a.iter()
                .filter_map(|i| {
                    Some(ResourceSiteGroup {
                        group: i.get("group")?.as_str()?.to_string(),
                        title: i.get("title")?.as_str()?.to_string(),
                    })
                })
                .collect::<Vec<_>>()
        })
        .unwrap_or_default();
    let sites: Vec<ResourceSite> = inner
        .get("SSList")
        .and_then(|s| s.as_array())
        .map(|a| {
            a.iter()
                .filter_map(|i| {
                    let title = i.get("title")?.as_str()?.trim().to_string();
                    let raw = i.get("url").and_then(|u| u.as_str()).unwrap_or("");
                    let url = decode_site_url(raw);
                    if title.is_empty() || url.is_empty() {
                        return None;
                    }
                    Some(ResourceSite {
                        title,
                        url,
                        tip: i.get("tip").and_then(|t| t.as_str()).unwrap_or("").to_string(),
                        group: i.get("group").and_then(|t| t.as_str()).unwrap_or("").to_string(),
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    if sites.is_empty() {
        return Err("上游站点表为空".into());
    }
    let payload = json!({ "groups": groups, "sites": sites });
    crate::disk_cache::json_put(SITES_CACHE_KEY, &payload);
    let counts: BTreeMap<&str, usize> = sites.iter().fold(BTreeMap::new(), |mut m, s| {
        *m.entry(s.group.as_str()).or_insert(0) += 1;
        m
    });
    let groups_out: Vec<Value> = groups
        .iter()
        .map(|g| json!({ "group": g.group, "title": g.title,
            "count": counts.get(g.group.as_str()).copied().unwrap_or(0) }))
        .collect();
    Ok(json!({ "groups": groups_out, "sites": sites, "refreshed": true }))
}

/// 上游站点 url 的三种形态：明文 http(s) / base64(带 `*` 尾巴) / 带前导空格的 base64。
fn decode_site_url(raw: &str) -> String {
    let s = raw.trim();
    if s.is_empty() {
        return String::new();
    }
    if s.starts_with("http://") || s.starts_with("https://") {
        return s.to_string();
    }
    let trimmed = s.trim_end_matches('*').trim();
    if trimmed.is_empty() {
        return String::new();
    }
    if let Some(bytes) = b64decode(trimmed) {
        if let Ok(t) = String::from_utf8(bytes) {
            let t = t.trim().to_string();
            if t.starts_with("http://") || t.starts_with("https://") {
                return t;
            }
        }
    }
    String::new()
}

/// 标准 base64 解码（含 `-_` URL-safe 与缺 `=` 补齐）。只给站点表用，故内联实现。
fn b64decode(s: &str) -> Option<Vec<u8>> {
    fn val(c: u8) -> Option<u8> {
        match c {
            b'A'..=b'Z' => Some(c - b'A'),
            b'a'..=b'z' => Some(c - b'a' + 26),
            b'0'..=b'9' => Some(c - b'0' + 52),
            b'+' | b'-' => Some(62),
            b'/' | b'_' => Some(63),
            _ => None,
        }
    }
    let bytes: Vec<u8> = s.bytes().filter(|b| !b.is_ascii_whitespace()).collect();
    if bytes.is_empty() {
        return None;
    }
    let mut out = Vec::with_capacity(bytes.len() * 3 / 4);
    let mut buf: u32 = 0;
    let mut bits = 0u32;
    for b in bytes {
        if b == b'=' {
            break;
        }
        let v = val(b)?;
        buf = (buf << 6) | v as u32;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push(((buf >> bits) & 0xFF) as u8);
        }
    }
    if out.is_empty() { None } else { Some(out) }
}

/// 在系统默认浏览器/内置浏览器窗口里打开一个资源站。
///
/// 复用既有 `open_browser_window`（同 label 单例复用、浏览器参数与主窗一致），
/// 这样用户点十个站点也只多一个窗口，不会堆一屏。
#[tauri::command]
pub async fn resource_open_site(app: tauri::AppHandle, url: String, title: String) -> Result<(), String> {
    let u = url.trim();
    if !(u.starts_with("http://") || u.starts_with("https://")) {
        return Err("只能打开 http(s) 站点".into());
    }
    crate::open_browser_window(app, u.to_string(), title).await
}

// ───────────────────────── 内嵌站点（软件内打开） ─────────────────────────
//
// [lc-2631] 用户明确要求「资源那块都在软件内打开，不要开新窗口」。
//
// 为什么用 `Window::add_child` 而不是 `<iframe>`：
//   · 实测 93 个站点里 **3 个硬禁嵌入**（panyq.com CSP `frame-ancestors 'none'`、
//     pan.qianfan.app `X-Frame-Options: deny`、4kvm.net `SAMEORIGIN`）—— iframe 必然白屏；
//   · 另有 36 个站点在 curl 下请求失败但**浏览器能正常打开**（WAF 按 UA/JS 挑战拦），
//     这类站点 iframe 也大概率失败。
//   · `add_child` 是 Tauri 2 的原生子 webview：独立 WebView2 实例、独立进程/渲染，
//     站点自己认为自己在一个正常浏览器窗口里（可过大多数 UA/JS 挑战），
//     等价于 Electron 的 `<webview>`（BoxPlayer 的 ShareSiteRight.vue 正是用那个）。
//
// 坐标约定：前端传入的是**相对主窗客户区**的 CSS 像素矩形（x/y/w/h），
//   Tauri 的 `LogicalPosition/LogicalSize` 会按窗口 DPI 缩放 —— 用户屏幕 150% 缩放下
//   这个换算由框架负责，我们不做手写像素（详见记忆 user-screen-high-dpi）。
//
// 生命周期：整个 App 生命周期内只存在**一个**站点子 webview（label 固定）。
//   再次打开 = 复用同一个实例、导航到新 URL；关闭 = 缩到 1×1 并导航 about:blank 释放页面；
//   离开资源页 = 前端调 `resource_site_close`。
//   为什么不销毁重建：WebView2 反复建/销是已知脆弱路径（0x8007139F，见 webrs_webview.rs
//   头注释里 lc-1613 的血训），复用单例最稳。

/// 站点子 webview 的固定 label（单例）。
const SITE_VIEW_LABEL: &str = "resource-site";
/// 站点子 webview 的初始化脚本（每个文档创建时自动重放）：
///   1. **隐藏滚动条** —— 主窗全局 `scrollbar-width:none`（11-controls.css）只作用于
///      我们自己的文档；子 webview 是**独立文档**，站点自己的滚动条会露出来，与整窗
///      「无滚动条」的观感割裂（用户实机反馈「那个滚动条也不对啊」）。滚轮/触摸板不受影响。
///   2. **target=_blank 收到同窗** —— 否则站点里点外链会弹新窗口（用户明确不要新窗口）。
///
/// 注入方式说明（实测踩过）：单靠「插一个 <style> 到 head」不够稳 —— 不少站点是 SPA，
/// 会在挂载后整体替换 `<head>` 或 `<body>` 的内容，把我们的 style 节点带走（实测
/// wogg.net 上 `#__anibox_noscroll` 就查不到了，虽然 CSSOM 里规则还在）。
/// 因此这里**双保险**：
///   · 插 `<style>` 节点（正常路径，优先级最高、可被站点 CSS 覆盖时也能压住）；
///   · 同时用 **CSSStyleSheet.insertRule** 建一张独立 stylesheet 挂到 document.adoptedStyleSheets
///     —— 它不依赖 DOM 节点，站点替换 head/body 也带不走。
const SITE_VIEW_INIT_SCRIPT: &str = r#"
(function(){
  // ── 隐藏滚动条（与主窗同一观感；滚动能力保留）──
  var RULES = [
    'html,body,*{scrollbar-width:none!important;-ms-overflow-style:none!important}',
    '::-webkit-scrollbar{display:none!important;width:0!important;height:0!important}',
    '::-webkit-scrollbar-thumb,::-webkit-scrollbar-track,::-webkit-scrollbar-corner{display:none!important}'
  ];
  try {
    // 路径 A：独立 stylesheet（不受 DOM 替换影响）
    if (!window.__aniboxSheet) {
      var sheet = new CSSStyleSheet();
      for (var i = 0; i < RULES.length; i++) sheet.insertRule(RULES[i], sheet.cssRules.length);
      window.__aniboxSheet = sheet;
    }
    var adopted = document.adoptedStyleSheets || [];
    if (adopted.indexOf(window.__aniboxSheet) < 0) {
      document.adoptedStyleSheets = adopted.concat([window.__aniboxSheet]);
    }
  } catch (e) {}
  try {
    // 路径 B：<style> 节点（老内核/站点清空 adoptedStyleSheets 时兜底）
    var add = function(){
      if (document.getElementById('__anibox_noscroll')) return;
      var s = document.createElement('style');
      s.id = '__anibox_noscroll';
      s.textContent = RULES.join('');
      (document.head || document.documentElement).appendChild(s);
    };
    add();
    document.addEventListener('DOMContentLoaded', add, { once: true });
    setTimeout(add, 800);
    setTimeout(add, 2500);
  } catch (e) {}
  // ── 所有 target=_blank 都在同一实例里打开 ──
  try {
    if (window.__aniboxResourceSite) return;
    window.__aniboxResourceSite = true;
    document.addEventListener('click', function(e){
      var a = e.target && e.target.closest && e.target.closest('a[target]');
      if (a && a.target && a.target !== '_self') { a.target = '_self'; }
    }, true);
  } catch (e) {}
})();
"#;

fn site_view_position(x: f64, y: f64, w: f64, h: f64) -> (f64, f64, f64, f64) {
    // 负尺寸会让 wry 报错；给个最小 1px 的兜底（调用方在关闭时也走这条）。
    (x.max(0.0), y.max(0.0), w.max(1.0), h.max(1.0))
}

/// 打开（或复用）站点子 webview 并定位到给定矩形。
///
/// 参数全部是**相对主窗客户区的逻辑像素**，由前端用 `getBoundingClientRect()` 直接给出。
#[tauri::command]
pub async fn resource_site_open(
    app: tauri::AppHandle,
    url: String,
    x: f64,
    y: f64,
    width: f64,
    height: f64,
) -> Result<(), String> {
    use tauri::Manager;
    let u = url.trim().to_string();
    if !(u.starts_with("http://") || u.starts_with("https://")) {
        return Err("只能打开 http(s) 站点".into());
    }
    let parsed = u.parse().map_err(|e| format!("URL 非法: {e}"))?;
    let (px, py, pw, ph) = site_view_position(x, y, width, height);

    // 已有实例：直接导航 + 重设位置（复用，不重建）。
    if let Some(view) = app.get_webview(SITE_VIEW_LABEL) {
        crate::libmpv::trace(&format!("[resource] 复用站点视图 → {u} @ ({px},{py}) {pw}x{ph}"));
        view.navigate(parsed).map_err(|e| format!("站点导航失败: {e}"))?;
        view.set_position(tauri::LogicalPosition::new(px, py)).map_err(|e| format!("定位失败: {e}"))?;
        view.set_size(tauri::LogicalSize::new(pw, ph)).map_err(|e| format!("改尺寸失败: {e}"))?;
        let _ = view.set_focus();
        return Ok(());
    }

    // 首次：建在**主窗**里（不是新开顶层窗口）。
    crate::libmpv::trace(&format!("[resource] 新建站点视图 → {u} @ ({px},{py}) {pw}x{ph}"));
    let main = app
        .get_window("main")
        .ok_or_else(|| "找不到主窗口，无法内嵌站点".to_string())?;
    let mut builder = tauri::webview::WebviewBuilder::new(SITE_VIEW_LABEL, tauri::WebviewUrl::External(parsed))
        .auto_resize()
        .zoom_hotkeys_enabled(true)
        .initialization_script_for_all_frames(SITE_VIEW_INIT_SCRIPT);
    // 与主窗一致的浏览器参数（同一 user data folder 下 Environment 选项必须一致，
    // 否则 CreateCoreWebView2EnvironmentWithOptions 直接 0x8007139F —— 见
    // webrs_webview.rs 头注释那条红线）。
    if let Some(args) = crate::webrs_webview::main_window_browser_args(&app) {
        builder = builder.additional_browser_args(&args);
    }
    main.add_child(
        builder,
        tauri::LogicalPosition::new(px, py),
        tauri::LogicalSize::new(pw, ph),
    )
    .map_err(|e| {
        let msg = crate::webrs_webview::describe_webview_error(&e);
        crate::libmpv::trace(&format!("[resource] 建站点视图失败: {msg}"));
        format!("内嵌站点失败: {msg}")
    })?;
    crate::libmpv::trace("[resource] 站点视图已创建");
    Ok(())
}

/// 只改内嵌站点 webview 的位置/尺寸（窗口 resize、页面切 tab 时用）。
#[tauri::command]
pub async fn resource_site_bounds(
    app: tauri::AppHandle,
    x: f64,
    y: f64,
    width: f64,
    height: f64,
) -> Result<(), String> {
    use tauri::Manager;
    let Some(view) = app.get_webview(SITE_VIEW_LABEL) else {
        return Ok(());
    };
    let (px, py, pw, ph) = site_view_position(x, y, width, height);
    crate::libmpv::trace(&format!("[resource] 同步站点视图位置 → ({px},{py}) {pw}x{ph}"));
    view.set_position(tauri::LogicalPosition::new(px, py)).map_err(|e| format!("定位失败: {e}"))?;
    view.set_size(tauri::LogicalSize::new(pw, ph)).map_err(|e| format!("改尺寸失败: {e}"))?;
    Ok(())
}

/// 关闭内嵌站点（导航 about:blank 释放页面 + 缩到 1×1 藏起来）。
///
/// 不销毁实例：复用一个常驻子 webview 比反复建/销稳（0x8007139F 血训）。
#[tauri::command]
pub async fn resource_site_close(app: tauri::AppHandle) -> Result<(), String> {
    use tauri::Manager;
    let Some(view) = app.get_webview(SITE_VIEW_LABEL) else {
        return Ok(());
    };
    // 缩到 1×1 挪到角落 —— 隐藏 API 在子 webview 上不保证生效，改尺寸是最可靠的手段。
    let _ = view.set_size(tauri::LogicalSize::new(1.0, 1.0));
    let _ = view.set_position(tauri::LogicalPosition::new(-2.0, -2.0));
    if let Ok(blank) = "about:blank".parse() {
        let _ = view.navigate(blank);
    }
    Ok(())
}

/// 内嵌站点后退/前进/刷新（子 webview 自己不带 UI，按钮由我们画）。
#[tauri::command]
pub async fn resource_site_nav(app: tauri::AppHandle, action: String) -> Result<(), String> {
    use tauri::Manager;
    let Some(view) = app.get_webview(SITE_VIEW_LABEL) else {
        return Ok(());
    };
    // Tauri 2 的 Webview 没有暴露 history API，用 JS 走浏览器历史栈。
    let script = match action.as_str() {
        "back" => "history.back()",
        "forward" => "history.forward()",
        "reload" => "location.reload()",
        other => return Err(format!("未知导航动作: {other}")),
    };
    view.eval(script).map_err(|e| format!("执行导航失败: {e}"))?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn builtin_table_is_wellformed() {
        let (groups, sites) = site_table();
        assert!(!groups.is_empty(), "内置站点表必须有分组");
        assert!(sites.len() >= 80, "内置站点表应有 90+ 条，实际 {}", sites.len());
        for s in &sites {
            assert!(s.url.starts_with("http://") || s.url.starts_with("https://"),
                "站点 {} 的 url 不合法: {}", s.title, s.url);
            assert!(!s.title.is_empty());
        }
    }

    #[test]
    fn urlencode_keeps_comma_and_encodes_cjk() {
        assert_eq!(urlencode("a,b"), "a,b");
        assert_eq!(urlencode("流浪"), "%E6%B5%81%E6%B5%AA");
    }

    /// [lc-2636] `parse_dt` 是手写算法（不引 chrono），必须有用例钉住：
    /// 闰年、月末、跨年、以及上游的脏值形态。
    #[test]
    fn parse_dt_matches_known_timestamps() {
        // 纪元基准
        assert_eq!(parse_dt("1970-01-01T00:00:00Z"), Some(0));
        assert_eq!(parse_dt("1970-01-02T00:00:00Z"), Some(86_400));
        // 实测上游真实值：2026-03-28T12:01:01Z
        assert_eq!(parse_dt("2026-03-28T12:01:01Z"), Some(1_774_699_261));
        // 闰年：2024-02-29 存在，2023-02-29 不存在
        assert_eq!(parse_dt("2024-02-29T00:00:00Z"), Some(1_709_164_800));
        assert_eq!(parse_dt("2023-02-29T00:00:00Z"), None, "非闰年 2-29 必须拒绝");
        // 跨年边界（含 2000 年「百年闰」规则）
        assert_eq!(parse_dt("2000-01-01T00:00:00Z"), Some(946_684_800));
        assert_eq!(parse_dt("1999-12-31T23:59:59Z"), Some(946_684_799));
        // 上游脏值：Go 的零值时间，解析成很负的数 → 排序时自然落到最后
        let zero = parse_dt("0001-01-01T00:00:00Z").expect("零值时间本身格式合法");
        assert!(zero < 0);
        // 其它形态：空格分隔（部分源）、带毫秒（截断到秒）、纯日期（缺时间→拒绝）
        assert_eq!(parse_dt("2026-03-28 12:01:01"), parse_dt("2026-03-28T12:01:01Z"));
        assert_eq!(parse_dt("2026-03-28T12:01:01.123Z"), parse_dt("2026-03-28T12:01:01Z"));
        assert_eq!(parse_dt("2026-03-28"), None);
        // [lc-2636 真机 bug] 上游混用三种格式，带时区的必须能解析且与 Z 等价换算：
        //   `2026-12-02T20:48:23+08:00` == `2026-12-02T12:48:23Z`
        assert_eq!(
            parse_dt("2026-12-02T20:48:23+08:00"),
            parse_dt("2026-12-02T12:48:23Z"),
            "东八区时间必须换算成 UTC 后再比较"
        );
        // 纳秒精度（9 位小数）也要能解析，截断到秒
        assert_eq!(
            parse_dt("2026-12-02T20:48:29.397226665+08:00"),
            parse_dt("2026-12-02T12:48:29Z"),
            "纳秒级小数秒要截断，不能当非法"
        );
        // 负偏移（西半球）方向不能反
        assert_eq!(parse_dt("2026-12-02T04:48:23-08:00"), parse_dt("2026-12-02T12:48:23Z"));
        // 无冒号偏移也接受
        assert_eq!(parse_dt("2026-12-02T20:48:23+0800"), parse_dt("2026-12-02T12:48:23Z"));
        // 越界偏移必须拒绝
        assert_eq!(parse_dt("2026-12-02T20:48:23+25:00"), None);
        // 垃圾输入不能 panic
        for bad in ["", "x", "2026/03/28", "2026-13-01T00:00:00Z", "2026-01-32T00:00:00Z", "2026-01-01T25:00:00Z"] {
            assert_eq!(parse_dt(bad), None, "应拒绝: {bad:?}");
        }
    }

    /// [lc-2636] 排序规则：新的在前、无时间/脏值垫底、稳定。
    #[test]
    fn sort_orders_newest_first_with_unknown_last() {
        let mut v: Vec<ResourceLink> = ["", "2024-01-01T00:00:00Z", "0001-01-01T00:00:00Z", "2026-01-01T00:00:00Z"]
            .iter()
            .map(|dt| ResourceLink {
                url: format!("u{dt}"),
                password: String::new(),
                note: String::new(),
                datetime: dt.to_string(),
                source: String::new(),
            })
            .collect();
        v.sort_by(|a, b| match (parse_dt(&a.datetime), parse_dt(&b.datetime)) {
            (Some(x), Some(y)) => y.cmp(&x),
            (Some(_), None) => std::cmp::Ordering::Less,
            (None, Some(_)) => std::cmp::Ordering::Greater,
            (None, None) => std::cmp::Ordering::Equal,
        });
        assert_eq!(v[0].datetime, "2026-01-01T00:00:00Z");
        assert_eq!(v[1].datetime, "2024-01-01T00:00:00Z");
        // 0001（Go 零值）与空串都在尾部，二者内部相对顺序不重要
        assert!(v[2].datetime == "0001-01-01T00:00:00Z" || v[2].datetime.is_empty());
        assert!(v[3].datetime == "0001-01-01T00:00:00Z" || v[3].datetime.is_empty());
    }

    #[test]
    fn decode_site_url_handles_three_shapes() {
        assert_eq!(decode_site_url("https://a.b/c"), "https://a.b/c");
        // "https://x.com" 的 base64，带 ** 尾巴
        assert_eq!(decode_site_url("aHR0cHM6Ly94LmNvbQ**"), "https://x.com");
        assert_eq!(decode_site_url("  aHR0cHM6Ly94LmNvbQ  "), "https://x.com");
        assert_eq!(decode_site_url("not-base64!!"), "");
    }

    #[test]
    fn normalize_merged_dedupes_by_url() {
        let v = json!({
            "merged_by_type": {
                "quark": [
                    {"url": "https://pan.quark.cn/s/a", "note": "n1"},
                    {"url": "https://pan.quark.cn/s/a", "note": "dup"},
                    {"url": "https://pan.quark.cn/s/b"}
                ]
            }
        });
        let m = normalize_merged(&v);
        assert_eq!(m.get("quark").map(|v| v.len()), Some(2));
    }

    // ── 真实网络集成测试（`cargo test -- --ignored` 才跑）──
    //
    // 为什么单独标 `#[ignore]`：它打真实上游（6–8s，且依赖外网），不该污染
    // 常规 `cargo test` 的确定性。要跑端到端验证时显式指定。
    //
    // 这条测试覆盖的是「Rust 侧真正发请求 → 解析 → 归一化」这一整段，
    // 而不是像 tests/*.cjs 那样用 Node 等价实现 —— 两者一起才能证明
    // 「后端逻辑 + 上游契约」都对。

    #[tokio::test]
    #[ignore]
    async fn live_search_against_real_upstream() {
        let r = resource_search("庆余年".into()).await.expect("真实搜索不应失败");
        let total = r.get("total").and_then(|t| t.as_u64()).unwrap_or(0);
        assert!(total > 0, "真实搜索「庆余年」应有结果，实际 {total}");
        let platforms = r.get("platforms").and_then(|p| p.as_object()).expect("必须有 platforms");
        assert!(!platforms.is_empty(), "必须有平台分组");
        // 每条结果都必须有非空 url
        for (k, arr) in platforms {
            let list = arr.as_array().expect("每组必须是数组");
            assert!(!list.is_empty(), "平台 {k} 不该是空数组（应被移除）");
            for it in list {
                let u = it.get("url").and_then(|x| x.as_str()).unwrap_or("");
                assert!(u.starts_with("http") || u.starts_with("magnet:") || u.starts_with("ed2k:"),
                    "平台 {k} 的 url 不合法: {u}");
            }
        }
        println!("[live] total={total} platforms={}", platforms.len());
        // [lc-2636] 每个平台内必须是「新的在前」——否则前端展示的顺序就是错的
        for (k, arr) in platforms {
            let list = arr.as_array().unwrap();
            let mut prev = i64::MAX;
            for it in list {
                let dt = it.get("datetime").and_then(|x| x.as_str()).unwrap_or("");
                if let Some(ts) = parse_dt(dt) {
                    assert!(ts <= prev, "平台 {k} 排序错误：{dt} 排在了更新的条目之后");
                    prev = ts;
                }
            }
        }
        println!("[live] 各平台内降序（新优先）✓");
    }

    #[tokio::test]
    #[ignore]
    async fn live_sources_refresh_against_real_upstream() {
        let r = resource_sites_refresh().await.expect("真实刷新不应失败");
        let sites = r.get("sites").and_then(|s| s.as_array()).expect("必须有 sites");
        assert!(sites.len() >= 90, "上游站点应 90+，实际 {}", sites.len());
        println!("[live] refreshed sites={}", sites.len());
    }

    #[tokio::test]
    #[ignore]
    async fn live_hot_searches_against_real_upstream() {
        let r = resource_hot_searches(Some(5)).await.expect("真实热搜不应失败");
        let items = r.get("items").and_then(|i| i.as_array()).expect("必须有 items");
        assert!(!items.is_empty(), "热搜不该为空");
        for it in items {
            let term = it.get("term").and_then(|t| t.as_str()).unwrap_or("");
            assert!(!term.is_empty(), "热搜词不能为空");
        }
        println!("[live] hot={}", items.len());
    }
}
