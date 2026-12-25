//! [lc-2336] TVBox 配置导入（单链接）。
//!
//! 支持提取并落库的 TVBox 源类型（无需 Android 运行时）：
//!   1. 苹果CMS JSON 采集源（`type:1`，`api.php/provide/vod`）→ delimited 规则；
//!   2. 苹果CMS XML 采集源（`type:0`，`at/xml` 等标准 XML 采集接口）→ `tvbox-xml`；
//!   3. T4 远程爬虫源（`type:4`，hipy / drpy-node 等标准 HTTP T4 网关）→ `tvbox-t4`；
//!   4. drpy / CatVod 纯 JS 源（`type:3`，`.js` / `drpy`）→ `tvbox-drpy`（本地 WebView2 沙箱执行）；
//!   5. `lives` 直播源（`type:0`，支持 M3U / TXT `#genre#` / `.php` 网关 + 自定义 `ua`）→ 发现页 IPTV。
//!
//! 真正无法原生接入的只有 `csp_*` / `jar` 安卓插件源（依赖 Android Dalvik + ARM `.so` 加壳，
//! 如实统计并在界面展示跳过数量）。
//!
//! 抓取契约（实测于 2026-11-24）：
//!   · 该站按 UA 分流：浏览器 UA 得到导航 HTML，`okhttp/*` 得到一张 JPEG；
//!   · 真正的配置**以 base64 拼在 JPEG 的 `FFD9` 之后**（CatVod 常见隐写手法）；
//!   · 配置 JSON 允许 `//` 行注释与尾逗号（CatVod 的宽容解析）。
//!
//! 本模块只做纯逻辑（抓取 + 解码 + 抽取），落库由 `tvbox_import` 命令按既有
//! `webrs_add_rule` / `webrs_maccms` 口径写入，不新增存储位置。

use base64::Engine as _;
use serde_json::{json, Value};
use std::sync::OnceLock;

/// 抓取用的 UA：与 TVBox 客户端一致（该站按 UA 分流，浏览器 UA 只会拿到导航页）。
const TVBOX_UA: &str = "okhttp/3.12.0";
/// 配置体积上限（防止误填大文件地址把内存打满）。
const MAX_CONFIG_BYTES: usize = 8 * 1024 * 1024;

fn client() -> Result<reqwest::Client, String> {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    Ok(CLIENT
        .get_or_init(|| {
            reqwest::Client::builder()
                .danger_accept_invalid_certs(true)
                .user_agent(TVBOX_UA)
                .connect_timeout(std::time::Duration::from_secs(10))
                .timeout(std::time::Duration::from_secs(25))
                .build()
                .unwrap_or_else(|_| reqwest::Client::new())
        })
        .clone())
}

/// 归一化用户填的链接：裸主机补 `http://`，只接受 http(s)。
pub fn normalize_url(raw: &str) -> Result<String, String> {
    let s = raw.trim();
    if s.is_empty() {
        return Err("地址为空".into());
    }
    let with_scheme = if s.contains("://") {
        s.to_string()
    } else {
        format!("http://{s}")
    };
    let u = url::Url::parse(&with_scheme).map_err(|e| format!("地址无效：{e}"))?;
    if !matches!(u.scheme(), "http" | "https") {
        return Err(format!("{}: 只支持 http/https", u.scheme()));
    }
    if u.host_str().unwrap_or("").is_empty() {
        return Err("缺少主机名".into());
    }
    Ok(u.to_string())
}

/// 从响应体里取出配置文本：明文 JSON 直接用；否则尝试「图片尾部 base64 隐写」。
///
/// 隐写判据：图片尾部跟一段 base64。**不依赖具体的图片格式前缀，也不假设偏移** ——
/// 把所有足够长的 base64 连续串从后往前试解，第一个「解出来是 JSON 对象」的即采纳
/// （隐写的在尾部，所以从后往前；阈值取 64 而不是几百，小配置也能认出来）。
pub fn extract_config_text(bytes: &[u8]) -> Result<String, String> {
    // 1) 明文 JSON（部分配置直接是文本）
    if let Ok(s) = std::str::from_utf8(bytes) {
        let t = s.trim_start_matches('\u{feff}').trim_start();
        if t.starts_with('{') {
            return Ok(s.to_string());
        }
    }
    // 2) 图片尾部的 base64 块
    let runs = base64_runs(bytes, 64);
    let mut last_err = String::from("返回内容既不是 JSON，也没有找到可解码的数据块");
    for run in runs.iter().rev() {
        let cleaned: Vec<u8> = run
            .iter()
            .copied()
            .filter(|b| !matches!(*b, b'\r' | b'\n' | b' ' | b'\t'))
            .collect();
        let Ok(decoded) = base64::engine::general_purpose::STANDARD.decode(pad_b64(&cleaned)) else {
            continue;
        };
        let Ok(text) = String::from_utf8(decoded) else {
            continue;
        };
        if text.trim_start().starts_with('{') {
            return Ok(text);
        }
        last_err = "解码结果不是 TVBox 配置 JSON".into();
    }
    Err(last_err)
}

/// 补 `=` padding 到 4 的倍数（base64 标准库要求严格长度）。
fn pad_b64(b: &[u8]) -> Vec<u8> {
    let mut out = b.to_vec();
    while out.len() % 4 != 0 {
        out.push(b'=');
    }
    out
}

/// 收集响应体里所有长度 ≥ `min` 的 base64 连续串（按出现顺序）。
fn base64_runs(bytes: &[u8], min: usize) -> Vec<Vec<u8>> {
    let is_b64 = |c: u8| c.is_ascii_alphanumeric() || matches!(c, b'+' | b'/' | b'=' | b'\r' | b'\n');
    let mut out = Vec::new();
    let mut cur: Vec<u8> = Vec::new();
    for &c in bytes {
        if is_b64(c) {
            cur.push(c);
        } else {
            push_run(&mut out, std::mem::take(&mut cur), min);
            cur.clear();
        }
    }
    push_run(&mut out, cur, min);
    out
}

fn push_run(out: &mut Vec<Vec<u8>>, run: Vec<u8>, min: usize) {
    let meaningful = run.iter().filter(|x| !matches!(**x, b'\r' | b'\n')).count();
    if meaningful >= min {
        out.push(run);
    }
}

/// 把 CatVod 风格的宽松 JSON 收严：去 `//` 行注释（不碰字符串内）、去尾逗号。
///
/// 只处理这两种实际出现的宽容语法；其余（`/* */`、单引号）宁可解析失败也不要猜。
pub fn strip_json_comments(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut in_str = false;
    let mut esc = false;
    let mut chars = raw.chars().peekable();
    while let Some(c) = chars.next() {
        if in_str {
            out.push(c);
            if esc {
                esc = false;
            } else if c == '\\' {
                esc = true;
            } else if c == '"' {
                in_str = false;
            }
            continue;
        }
        match c {
            '"' => {
                in_str = true;
                out.push(c);
            }
            '/' if chars.peek() == Some(&'/') => {
                // 跳过到行尾（换行保留，避免把两行粘成一个 token）
                while let Some(&n) = chars.peek() {
                    if n == '\n' {
                        break;
                    }
                    chars.next();
                }
            }
            _ => out.push(c),
        }
    }
    strip_trailing_commas(&out)
}

/// 去掉 `,` 后面只跟空白就遇到 `}` / `]` 的尾逗号（同样不碰字符串内）。
fn strip_trailing_commas(s: &str) -> String {
    let b: Vec<char> = s.chars().collect();
    let mut out = String::with_capacity(s.len());
    let mut in_str = false;
    let mut esc = false;
    for (i, &c) in b.iter().enumerate() {
        if in_str {
            out.push(c);
            if esc {
                esc = false;
            } else if c == '\\' {
                esc = true;
            } else if c == '"' {
                in_str = false;
            }
            continue;
        }
        if c == '"' {
            in_str = true;
            out.push(c);
            continue;
        }
        if c == ',' {
            let mut j = i + 1;
            while j < b.len() && b[j].is_whitespace() {
                j += 1;
            }
            if j < b.len() && matches!(b[j], '}' | ']') {
                continue; // 丢弃这个尾逗号
            }
        }
        out.push(c);
    }
    out
}

// ───────────────────────── 抽取：苹果CMS 采集源 ─────────────────────────

/// 抽出的苹果CMS 采集源（直接映射到 webrs 的 delimited 规则）。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MacSource {
    pub name: String,
    pub api: String,
    pub referer: String,
}

/// 抽出的苹果CMS XML 采集源（`type: 0`）。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct XmlSource {
    pub name: String,
    pub api: String,
    pub referer: String,
}

/// 抽出的 TVBox T4 远程爬虫源（`type: 4`）。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct T4Source {
    pub name: String,
    pub api: String,
    pub ext: String,
    pub referer: String,
}

/// 抽出的 drpy / CatVod 纯 JS 源。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DrpySource {
    pub name: String,
    pub api: String,
    pub ext: String,
    pub referer: String,
}

/// 抽出的直播源条目（保留自定义 UA）。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LiveSource {
    pub name: String,
    pub url: String,
    pub ua: String,
}

/// 基于 TVBox 配置链接把相对路径（如 `./js/a.js`）补全为绝对 http(s) URL。
pub fn resolve_rel_url(base_url: &str, raw: &str) -> String {
    let s = raw.trim();
    if s.is_empty() {
        return String::new();
    }
    if s.starts_with("http://") || s.starts_with("https://") {
        return s.to_string();
    }
    if s.starts_with("assets://") || s.starts_with("file://") {
        return s.to_string();
    }
    if let Ok(base) = url::Url::parse(base_url) {
        if let Ok(joined) = base.join(s) {
            return joined.to_string();
        }
    }
    s.to_string()
}

/// 判断是不是苹果CMS V10 XML 采集接口（`type:0` 且 http(s)，或路径含 `/at/xml`）。
pub fn is_xml_site(site: &Value, api: &str) -> bool {
    let low = api.to_ascii_lowercase();
    if !(low.starts_with("http://") || low.starts_with("https://")) {
        return false;
    }
    let ty = site.get("type").and_then(|v| v.as_i64()).unwrap_or(-1);
    if ty == 0 {
        return true;
    }
    low.contains("/at/xml")
}

/// 判断是不是苹果CMS V10 标准的 `api.php/provide/vod` JSON 接口。
///
/// 只看路径（允许 `?ac=…` 查询串与尾斜杠），且 `vod` 之后必须是边界 ——
/// `provide/vod2` 这类变体不是标准接口，收进来只会得到一个必然失败的源。
/// `/at/xml` 走 XML 分支，不落进 JSON 采集源。
pub fn is_maccms_api(api: &str) -> bool {
    let low = api.to_ascii_lowercase();
    if !(low.starts_with("http://") || low.starts_with("https://")) {
        return false;
    }
    let path = low.split(['?', '#']).next().unwrap_or("");
    if !path.contains("api.php") || path.contains("/at/xml") {
        return false;
    }
    let Some(idx) = path.find("/provide/vod") else {
        return false;
    };
    let after = &path[idx + "/provide/vod".len()..];
    // 允许 '/', 空（结尾）; 不允许 '2' / 'x' 这类续写
    after.is_empty() || after.starts_with('/')
}

/// `type:1` 站点的 `api` 是接口地址本身；`ext` 可能是字符串（接口）或对象（带 `siteUrl`）。
/// 另外兼容 `api` 直接写接口、`ext` 写接口的两种社区写法。
fn maccms_api_of(site: &Value) -> Option<String> {
    let ty = site.get("type").and_then(|v| v.as_i64()).unwrap_or(-1);
    if ty == 0 || ty == 4 {
        return None;
    }
    let cand = |v: Option<&Value>| -> Option<String> {
        let s = v?.as_str()?.trim();
        if is_maccms_api(s) {
            Some(s.to_string())
        } else {
            None
        }
    };
    if let Some(a) = cand(site.get("api")) {
        return Some(a);
    }
    cand(site.get("ext"))
}

fn site_name_or_host(s: &Value, fallback_url: &str) -> String {
    s.get("name")
        .and_then(|n| n.as_str())
        .map(str::trim)
        .filter(|n| !n.is_empty())
        .map(clean_source_name)
        .unwrap_or_else(|| host_of(fallback_url))
}

fn site_referer(s: &Value) -> String {
    s.get("ext")
        .and_then(|e| e.get("siteUrl"))
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .to_string()
}

fn site_ext_string(s: &Value) -> String {
    match s.get("ext") {
        Some(Value::String(t)) => t.trim().to_string(),
        Some(Value::Object(m)) if !m.is_empty() => serde_json::to_string(m).unwrap_or_default(),
        _ => String::new(),
    }
}

/// 抽取苹果CMS XML 采集源（`type: 0`）。
pub fn extract_xml_sources(cfg: &Value) -> Vec<XmlSource> {
    let mut out: Vec<XmlSource> = Vec::new();
    let Some(sites) = cfg.get("sites").and_then(|v| v.as_array()) else {
        return out;
    };
    for s in sites {
        let api = s.get("api").and_then(|v| v.as_str()).unwrap_or("").trim();
        if !is_xml_site(s, api) {
            continue;
        }
        if out.iter().any(|x| x.api == api) {
            continue;
        }
        out.push(XmlSource {
            name: site_name_or_host(s, api),
            api: api.to_string(),
            referer: site_referer(s),
        });
    }
    out
}

/// 抽取 T4 远程爬虫源（`type: 4` 且 `api` 为 http(s) 地址）。
pub fn extract_t4_sources(cfg: &Value) -> Vec<T4Source> {
    let mut out: Vec<T4Source> = Vec::new();
    let Some(sites) = cfg.get("sites").and_then(|v| v.as_array()) else {
        return out;
    };
    for s in sites {
        let ty = s.get("type").and_then(|v| v.as_i64()).unwrap_or(-1);
        let api = s.get("api").and_then(|v| v.as_str()).unwrap_or("").trim();
        if ty != 4 || !(api.starts_with("http://") || api.starts_with("https://")) {
            continue;
        }
        let ext = site_ext_string(s);
        if out.iter().any(|x| x.api == api && x.ext == ext) {
            continue;
        }
        out.push(T4Source {
            name: site_name_or_host(s, api),
            api: api.to_string(),
            ext,
            referer: site_referer(s),
        });
    }
    out
}

/// 判断并抽取 drpy / CatVod 纯 JS 源（`api` 含 `.js` 或 `drpy`）。
fn is_js_api(api: &str) -> bool {
    let low = api.to_ascii_lowercase();
    low.contains(".js") || low.contains("drpy")
}

pub fn extract_drpy_sources(cfg: &Value, config_url: &str) -> Vec<DrpySource> {
    let mut out: Vec<DrpySource> = Vec::new();
    let Some(sites) = cfg.get("sites").and_then(|v| v.as_array()) else {
        return out;
    };
    for s in sites {
        let raw_api = s.get("api").and_then(|v| v.as_str()).unwrap_or("").trim();
        if !is_js_api(raw_api) {
            continue;
        }
        let api = resolve_rel_url(config_url, raw_api);
        let raw_ext = site_ext_string(s);
        let ext = if raw_ext.starts_with("./")
            || raw_ext.starts_with("../")
            || raw_ext.starts_with('/')
            || raw_ext.ends_with(".js")
        {
            resolve_rel_url(config_url, &raw_ext)
        } else {
            raw_ext
        };
        // 至少要有可远程拉取的脚本（ext 或 api 为 http(s)），纯 Android assets:// 且无外部脚本跳过
        let (target_script, _) = crate::tvbox_drpy::resolve_target_script_url(&api, &ext);
        if !(target_script.starts_with("http://") || target_script.starts_with("https://")) {
            continue;
        }
        if out.iter().any(|x| x.api == api && x.ext == ext) {
            continue;
        }
        out.push(DrpySource {
            name: site_name_or_host(s, &target_script),
            api,
            ext,
            referer: site_referer(s),
        });
    }
    out
}

/// 从配置 JSON 抽苹果CMS 采集源（`type:1`，以及少数把接口写在 `ext` 的站点）。
///
/// 去重口径：同接口地址只留第一条（不同名字指向同一接口在 TVBox 里很常见）。
pub fn extract_maccms_sources(cfg: &Value) -> Vec<MacSource> {
    let mut out: Vec<MacSource> = Vec::new();
    let Some(sites) = cfg.get("sites").and_then(|v| v.as_array()) else {
        return out;
    };
    for s in sites {
        let Some(api) = maccms_api_of(s) else {
            continue;
        };
        let name = s
            .get("name")
            .and_then(|n| n.as_str())
            .map(str::trim)
            .filter(|n| !n.is_empty())
            .map(clean_source_name)
            .unwrap_or_else(|| host_of(&api));
        if out.iter().any(|x| x.api == api) {
            continue;
        }
        // 防盗链：`ext` 对象里的 siteUrl 可作为 Referer（与源站同域时最稳）
        let referer = s
            .get("ext")
            .and_then(|e| e.get("siteUrl"))
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .to_string();
        out.push(MacSource { name, api, referer });
    }
    out
}

/// 站点名里常带 emoji 与竖线装饰（`🌞光影┃不卡`），去掉后才是能读的源名。
/// 规则源名会出现在源列表与搜索分组标题里，保持简短可读。
pub fn clean_source_name(raw: &str) -> String {
    let cleaned: String = raw
        .chars()
        .filter(|c| {
            !matches!(*c,
                '\u{1F300}'..='\u{1FAFF}'
                | '\u{2600}'..='\u{27BF}'
                | '\u{FE00}'..='\u{FE0F}'
                | '\u{1F000}'..='\u{1F2FF}'
                | '┃' | '｜' | '|'
            )
        })
        .collect();
    let trimmed = cleaned.trim().to_string();
    if trimmed.is_empty() {
        raw.trim().to_string()
    } else {
        trimmed
    }
}

fn host_of(url: &str) -> String {
    url::Url::parse(url)
        .ok()
        .and_then(|u| u.host_str().map(str::to_string))
        .unwrap_or_else(|| "TVBox 源".to_string())
}

// ───────────────────────── 抽取：直播源 ─────────────────────────

/// 抽 `lives` 段里可用的订阅地址（保留 `name` 与自定义 `ua`），相对路径基于配置链接补全。
pub fn extract_live_entries(cfg: &Value, config_url: &str) -> Vec<LiveSource> {
    let mut out: Vec<LiveSource> = Vec::new();
    let Some(lives) = cfg.get("lives").and_then(|v| v.as_array()) else {
        return out;
    };
    for l in lives {
        let ty = l.get("type").and_then(|v| v.as_i64()).unwrap_or(0);
        if ty != 0 {
            continue;
        }
        let Some(raw_u) = l.get("url").and_then(|v| v.as_str()).map(str::trim) else {
            continue;
        };
        let u = resolve_rel_url(config_url, raw_u);
        if !(u.starts_with("http://") || u.starts_with("https://")) {
            continue;
        }
        if out.iter().any(|x| x.url == u) {
            continue;
        }
        let name = l
            .get("name")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(clean_source_name)
            .unwrap_or_else(|| host_of(&u));
        let ua = l
            .get("ua")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .to_string();
        out.push(LiveSource { name, url: u, ua });
    }
    out
}

/// 兼容旧调用：只返回 URL 列表。
#[allow(dead_code)]
pub fn extract_live_sources(cfg: &Value) -> Vec<String> {
    extract_live_entries(cfg, "")
        .into_iter()
        .map(|x| x.url)
        .collect()
}

// ───────────────────────── 抽取：统计（如实报告跳过） ─────────────────────────

/// 源类型统计：区分可导入（maccms / xml / t4 / drpy）与需 Android 运行时跳过（csp / jar / other）。
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct SiteStats {
    /// 苹果CMS JSON 采集源（可导入）
    pub maccms: usize,
    /// 苹果CMS XML 采集源（可导入）
    pub xml: usize,
    /// T4 远程爬虫源（可导入）
    pub t4: usize,
    /// drpy / CatVod 纯 JS 源（可导入）
    pub drpy: usize,
    /// CSP 插件源（`csp_*`，需要 Android 运行时）
    pub csp: usize,
    /// jar 源（spider dict 里的 key，需要 Android 运行时）
    pub jar: usize,
    /// 兼容旧字段名：无法拉取或纯本地 assets 的 JS 源计数
    pub js: usize,
    /// 其它（无法判定）
    pub other: usize,
}

pub fn site_stats(cfg: &Value, config_url: &str) -> SiteStats {
    let mut st = SiteStats::default();
    let Some(sites) = cfg.get("sites").and_then(|v| v.as_array()) else {
        return st;
    };
    for s in sites {
        let ty = s.get("type").and_then(|v| v.as_i64()).unwrap_or(-1);
        let api = s.get("api").and_then(|v| v.as_str()).unwrap_or("").trim();
        if maccms_api_of(s).is_some() {
            st.maccms += 1;
        } else if is_xml_site(s, api) {
            st.xml += 1;
        } else if ty == 4 && (api.starts_with("http://") || api.starts_with("https://")) {
            st.t4 += 1;
        } else if is_js_api(api) {
            let abs_api = resolve_rel_url(config_url, api);
            let raw_ext = site_ext_string(s);
            let abs_ext = if raw_ext.starts_with("./")
                || raw_ext.starts_with("../")
                || raw_ext.starts_with('/')
                || raw_ext.ends_with(".js")
            {
                resolve_rel_url(config_url, &raw_ext)
            } else {
                raw_ext
            };
            let (target, _) = crate::tvbox_drpy::resolve_target_script_url(&abs_api, &abs_ext);
            if target.starts_with("http://") || target.starts_with("https://") {
                st.drpy += 1;
            } else {
                st.js += 1;
            }
        } else if api.starts_with("csp_") {
            st.csp += 1;
        } else if !api.is_empty() && !api.starts_with("http") {
            st.jar += 1;
        } else {
            st.other += 1;
        }
    }
    st
}

// ───────────────────────── 抓取 ─────────────────────────

/// 抓一个 TVBox 配置链接，返回（配置 JSON, 原始字节长度, 是否走了隐写解码）。
pub async fn fetch_config(url: &str) -> Result<(Value, usize, bool), String> {
    let url = normalize_url(url)?;
    let resp = client()?
        .get(&url)
        .send()
        .await
        .map_err(|e| format!("请求失败：{e}"))?;
    let status = resp.status();
    if !status.is_success() {
        return Err(format!("HTTP {status}"));
    }
    let bytes = resp
        .bytes()
        .await
        .map_err(|e| format!("读取响应失败：{e}"))?;
    if bytes.len() > MAX_CONFIG_BYTES {
        return Err(format!(
            "配置过大（{}MB），已拒绝解析",
            bytes.len() / 1024 / 1024
        ));
    }
    let raw_len = bytes.len();
    let text = extract_config_text(&bytes)?;
    let stego = !text.trim_start().starts_with('{') || raw_len > text.len();
    let cleaned = strip_json_comments(&text);
    let cfg: Value = serde_json::from_str(&cleaned)
        .map_err(|e| format!("配置 JSON 解析失败：{e}（可能是私有加密格式）"))?;
    if !cfg.is_object() {
        return Err("配置不是 JSON 对象".into());
    }
    Ok((cfg, raw_len, stego))
}

// ───────────────────────── [lc-2336] 导入命令 ─────────────────────────

/// 预览结果里每条候选的动作字典（前端直接渲染，不二次判断）。
fn mac_rule_json(src: &MacSource) -> Value {
    let base = url::Url::parse(&src.api)
        .map(|u| u.origin().ascii_serialization())
        .unwrap_or_default();
    json!({
        "name": src.name,
        "version": "1.0.0",
        "baseURL": base,
        "referer": src.referer,
        "searchMode": "api",
        "searchApiConfig": {
            "request": { "method": "GET", "url": src.api, "query": { "ac": "videolist", "wd": "@keyword" } },
            "listPath": "$.list[*]",
            "namePath": "$.vod_name",
            "sourcePath": "$.vod_id"
        },
        "chapterMode": "api",
        "chapterApiConfig": {
            "request": { "method": "GET", "url": src.api, "query": { "ac": "detail", "ids": "@source" } },
            "format": "delimited",
            "roadNamesPath": "$.list[*].vod_play_from",
            "roadEpisodesPath": "$.list[*].vod_play_url"
        }
    })
}

fn xml_rule_json(src: &XmlSource, config_url: &str) -> Value {
    let base = url::Url::parse(&src.api)
        .map(|u| u.origin().ascii_serialization())
        .unwrap_or_default();
    json!({
        "name": src.name,
        "version": "1.0.0",
        "baseURL": base,
        "referer": src.referer,
        "searchMode": "tvbox-xml",
        "chapterMode": "tvbox-xml",
        "tvboxConfig": {
            "kind": "xml",
            "api": src.api,
            "ext": "",
            "configUrl": config_url
        }
    })
}

fn t4_rule_json(src: &T4Source, config_url: &str) -> Value {
    let base = url::Url::parse(&src.api)
        .map(|u| u.origin().ascii_serialization())
        .unwrap_or_default();
    json!({
        "name": src.name,
        "version": "1.0.0",
        "baseURL": base,
        "referer": src.referer,
        "searchMode": "tvbox-t4",
        "chapterMode": "tvbox-t4",
        "tvboxConfig": {
            "kind": "t4",
            "api": src.api,
            "ext": src.ext,
            "configUrl": config_url
        }
    })
}

fn drpy_rule_json(src: &DrpySource, config_url: &str) -> Value {
    let (target, _) = crate::tvbox_drpy::resolve_target_script_url(&src.api, &src.ext);
    let base = url::Url::parse(&target)
        .map(|u| u.origin().ascii_serialization())
        .unwrap_or_default();
    json!({
        "name": src.name,
        "version": "1.0.0",
        "baseURL": base,
        "referer": src.referer,
        "searchMode": "tvbox-drpy",
        "chapterMode": "tvbox-drpy",
        "tvboxConfig": {
            "kind": "drpy",
            "api": src.api,
            "ext": src.ext,
            "configUrl": config_url
        }
    })
}

/// [lc-2336] TVBox 配置导入（单链接）。`apply=false` 只预览，`apply=true` 落库。
///
/// 落库口径（**不新增存储**）：
///   · 苹果CMS JSON / XML / T4 / drpy JS 源 → 写进 webrs-maccms/；
///   · 直播源 → 追加进 `config.iptv_sources`（并把自定义 `ua` 写入 `config.iptv_source_uas`）。
#[tauri::command]
pub async fn tvbox_import(
    app: tauri::AppHandle,
    state: tauri::State<'_, crate::AppState>,
    url: String,
    apply: Option<bool>,
) -> Result<Value, String> {
    let norm_url = normalize_url(&url)?;
    let (cfg, raw_len, stego) = fetch_config(&norm_url).await?;
    let apply = apply.unwrap_or(false);

    // 自动识别 Animeko 订阅 JSON（SubscriptionUpdateData / exportedMediaSourceDataList）
    if crate::animeko_source::is_animeko_subscription(&cfg) {
        let (ani_sources, skipped_other) =
            crate::animeko_source::extract_subscription_sources(&cfg, &norm_url);
        let existing = crate::webrs::load_rules(&app).await.unwrap_or_default();
        let mut installed: Vec<String> = existing.iter().map(|r| r.name.clone()).collect();
        let mut added_vod = 0usize;

        if apply {
            for src in &ani_sources {
                match crate::webrs::webrs_add_rule(app.clone(), src.rule_json.to_string()).await {
                    Ok(n) => {
                        added_vod += 1;
                        if !installed.iter().any(|x| x == &n) {
                            installed.push(n);
                        }
                    }
                    Err(e) => {
                        if e.contains("已存在") {
                            if !installed.iter().any(|x| x == &src.name) {
                                installed.push(src.name.clone());
                            }
                        } else {
                            return Err(format!("导入「{}」失败：{e}", src.name));
                        }
                    }
                }
            }
        }

        let is_inst = |name: &str| installed.iter().any(|n| n == name);
        let ani_out: Vec<Value> = ani_sources
            .iter()
            .map(|s| {
                json!({
                    "name": s.name,
                    "api": s.api,
                    "referer": s.referer,
                    "factoryId": s.factory_id,
                    "tier": s.tier,
                    "installed": is_inst(&s.name),
                })
            })
            .collect();
        let mut skipped = Vec::new();
        if skipped_other > 0 {
            skipped.push(format!("{skipped_other} 个其它类型源（如 RSS / 缺必填配置）"));
        }
        return Ok(json!({
            "url": norm_url,
            "rawBytes": raw_len,
            "stego": stego,
            "applied": apply,
            "addedVod": added_vod,
            "stats": {
                "total": ani_sources.len() + skipped_other,
                "maccms": ani_sources.len(),
                "xml": 0,
                "t4": 0,
                "drpy": 0,
                "csp": 0,
                "jar": 0,
                "js": 0,
                "other": skipped_other,
            },
            "maccms": ani_out,
            "animeko": ani_out,
            "xml": [],
            "t4": [],
            "drpy": [],
            "lives": [],
            "livesDetail": [],
            "iptvAdded": 0,
            "iptvOverflow": 0,
            "skipped": skipped,
        }));
    }

    let stats = site_stats(&cfg, &norm_url);
    let macs = extract_maccms_sources(&cfg);
    let xmls = extract_xml_sources(&cfg);
    let t4s = extract_t4_sources(&cfg);
    let drpys = extract_drpy_sources(&cfg, &norm_url);
    let live_entries = extract_live_entries(&cfg, &norm_url);
    let lives: Vec<String> = live_entries.iter().map(|l| l.url.clone()).collect();

    // 已装判定：按源名（与 webrs 的落盘文件名同一口径）
    let existing = crate::webrs::load_rules(&app).await.unwrap_or_default();
    let mut installed: Vec<String> = existing.iter().map(|r| r.name.clone()).collect();
    let mut added_vod = 0usize;

    if apply {
        let mut to_install: Vec<(String, Value)> = Vec::new();
        for src in &macs {
            to_install.push((src.name.clone(), mac_rule_json(src)));
        }
        for src in &xmls {
            to_install.push((src.name.clone(), xml_rule_json(src, &norm_url)));
        }
        for src in &t4s {
            to_install.push((src.name.clone(), t4_rule_json(src, &norm_url)));
        }
        for src in &drpys {
            to_install.push((src.name.clone(), drpy_rule_json(src, &norm_url)));
        }
        for (name, rule) in to_install {
            match crate::webrs::webrs_add_rule(app.clone(), rule.to_string()).await {
                Ok(n) => {
                    added_vod += 1;
                    if !installed.iter().any(|x| x == &n) {
                        installed.push(n);
                    }
                }
                Err(e) => {
                    if e.contains("已存在") {
                        if !installed.iter().any(|x| x == &name) {
                            installed.push(name);
                        }
                    } else {
                        return Err(format!("导入「{name}」失败：{e}"));
                    }
                }
            }
        }
    }

    // 直播源：合并进现有 IPTV 源（保留 .php/.txt 网关，不强拼 /interface.m3u，并持久化自定义 UA）
    let mut iptv_added = 0usize;
    let mut iptv_overflow = 0usize;
    if apply && !live_entries.is_empty() {
        let mut cfg_now = state.config.read().await.clone();
        let (current, _custom) = crate::iptv::resolve_sources(&cfg_now);
        let mut norm_lives: Vec<(String, String)> = Vec::new();
        for entry in &live_entries {
            if let Ok(nu) = crate::iptv::normalize_source(&entry.url) {
                norm_lives.push((nu, entry.ua.clone()));
            }
        }
        let mut merged = current.clone();
        for (u, ua) in &norm_lives {
            if !merged.iter().any(|x| x == u) {
                merged.push(u.clone());
            }
            if !ua.is_empty() {
                cfg_now.iptv_source_uas.insert(u.clone(), ua.clone());
            }
        }
        let normalized = crate::iptv::normalize_sources(&merged)?;
        iptv_added = norm_lives
            .iter()
            .filter(|(u, _)| normalized.contains(u) && !current.contains(u))
            .count();
        iptv_overflow = merged.len().saturating_sub(normalized.len());
        cfg_now.iptv_sources = normalized;
        crate::config::save(&app, &cfg_now).await?;
        *state.config.write().await = cfg_now;
    }

    let is_inst = |name: &str| installed.iter().any(|n| n == name);

    let mac_out: Vec<Value> = macs
        .iter()
        .map(|s| {
            json!({
                "name": s.name,
                "api": s.api,
                "referer": s.referer,
                "installed": is_inst(&s.name),
            })
        })
        .collect();
    let xml_out: Vec<Value> = xmls
        .iter()
        .map(|s| {
            json!({
                "name": s.name,
                "api": s.api,
                "referer": s.referer,
                "installed": is_inst(&s.name),
            })
        })
        .collect();
    let t4_out: Vec<Value> = t4s
        .iter()
        .map(|s| {
            json!({
                "name": s.name,
                "api": s.api,
                "ext": s.ext,
                "installed": is_inst(&s.name),
            })
        })
        .collect();
    let drpy_out: Vec<Value> = drpys
        .iter()
        .map(|s| {
            let (target, _) = crate::tvbox_drpy::resolve_target_script_url(&s.api, &s.ext);
            json!({
                "name": s.name,
                "api": target,
                "installed": is_inst(&s.name),
            })
        })
        .collect();
    let lives_detail: Vec<Value> = live_entries
        .iter()
        .map(|l| json!({ "name": l.name, "url": l.url, "ua": l.ua }))
        .collect();

    // 跳过说明：只列出真正依赖 Android 运行时或缺少有效外部脚本的源
    let mut skipped: Vec<String> = Vec::new();
    if stats.csp > 0 {
        skipped.push(format!("{} 个 csp 插件源（需 Android 运行时，无法接入）", stats.csp));
    }
    if stats.jar > 0 {
        skipped.push(format!("{} 个 jar 源（需 Android 运行时，无法接入）", stats.jar));
    }
    if stats.js > 0 {
        skipped.push(format!("{} 个本地 assets JS 源（缺少外部脚本地址）", stats.js));
    }
    if stats.other > 0 {
        skipped.push(format!("{} 个其它类型源（非标准接口）", stats.other));
    }

    Ok(json!({
        "url": norm_url,
        "rawBytes": raw_len,
        "stego": stego,
        "applied": apply,
        "addedVod": added_vod,
        "stats": {
            "maccms": stats.maccms,
            "xml": stats.xml,
            "t4": stats.t4,
            "drpy": stats.drpy,
            "csp": stats.csp,
            "jar": stats.jar,
            "js": stats.js,
            "other": stats.other,
        },
        "maccms": mac_out,
        "xml": xml_out,
        "t4": t4_out,
        "drpy": drpy_out,
        "lives": lives,
        "livesDetail": lives_detail,
        "iptvAdded": iptv_added,
        "iptvOverflow": iptv_overflow,
        "skipped": skipped,
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    /// 图片尾部 base64 隐写：从 JPEG 结束标记后重新解出配置。
    #[test]
    fn extracts_config_from_trailing_base64() {
        let cfg = r#"{"sites":[{"name":"测试源","type":1,"api":"https://a.com/api.php/provide/vod"}]}"#;
        let b64 = base64::engine::general_purpose::STANDARD.encode(cfg);
        let mut bytes = vec![0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10];
        bytes.extend_from_slice(b"JFIF-only-binary-not-base64-long-enough");
        bytes.extend_from_slice(&[0xFF, 0xD9]);
        bytes.extend_from_slice(b"**");
        bytes.extend_from_slice(b64.as_bytes());
        let text = extract_config_text(&bytes).expect("应解出配置");
        assert!(text.contains("api.php/provide/vod"));
    }

    /// 明文 JSON（含 BOM）原样返回，不走隐写分支。
    #[test]
    fn accepts_plain_json_with_bom() {
        let mut bytes = "\u{feff}".as_bytes().to_vec();
        bytes.extend_from_slice(br#"{"sites":[]}"#);
        let text = extract_config_text(&bytes).unwrap();
        assert!(text.contains("\"sites\""));
    }

    /// 既不是 JSON 也没有 base64 块 → 明确报错，不返回空配置。
    #[test]
    fn rejects_content_without_config() {
        assert!(extract_config_text(b"<html><body>not found</body></html>").is_err());
    }

    /// CatVod 宽容语法：`//` 注释（含行内注释里的引号）与尾逗号都能收严。
    #[test]
    fn strips_comments_and_trailing_commas() {
        let raw = "{\n // 这是注释, 带\"引号\"\n \"a\": 1, // 尾注释\n \"b\": [1, 2,],\n}";
        let cleaned = strip_json_comments(raw);
        let v: Value = serde_json::from_str(&cleaned).expect("应能解析");
        assert_eq!(v["a"], 1);
        assert_eq!(v["b"].as_array().unwrap().len(), 2);
    }

    /// 字符串里的 `//`（URL）不能被当注释吃掉。
    #[test]
    fn keeps_slashes_inside_strings() {
        let raw = r#"{"api":"https://a.com/api.php/provide/vod"}"#;
        assert_eq!(strip_json_comments(raw), raw);
    }

    /// 按类型分别抽出苹果CMS JSON / XML / T4 / drpy JS，csp / jar 如实跳过并计数。
    #[test]
    fn extracts_all_supported_tvbox_source_types() {
        let cfg: Value = serde_json::from_str(
            r#"{"sites":[
                {"name":"🌞光影┃不卡","type":3,"api":"csp_T4Guard","ext":"AAAA"},
                {"name":"量子资源","type":1,"api":"https://cj.lziapi.com/api.php/provide/vod/"},
                {"name":"重复同接口","type":1,"api":"https://cj.lziapi.com/api.php/provide/vod/"},
                {"name":"经典XML","type":0,"api":"https://xml.ex.com/api.php/provide/vod/at/xml/"},
                {"name":"远程T4","type":4,"api":"https://t4.ex.com/vod/site","ext":"abc"},
                {"name":"虎牙js","type":3,"api":"./lib/drpy2.min.js","ext":"./js/huya.js"},
                {"name":"内置key","type":3,"api":"douban"}
            ]}"#,
        )
        .unwrap();
        let base = "https://cfg.ex.com/tv/box.json";
        let srcs = extract_maccms_sources(&cfg);
        assert_eq!(srcs.len(), 1, "同接口应去重：{srcs:?}");
        assert_eq!(srcs[0].name, "量子资源");

        let xmls = extract_xml_sources(&cfg);
        assert_eq!(xmls.len(), 1);
        assert_eq!(xmls[0].name, "经典XML");

        let t4s = extract_t4_sources(&cfg);
        assert_eq!(t4s.len(), 1);
        assert_eq!(t4s[0].ext, "abc");

        let drpys = extract_drpy_sources(&cfg, base);
        assert_eq!(drpys.len(), 1);
        assert_eq!(drpys[0].api, "https://cfg.ex.com/tv/lib/drpy2.min.js");
        assert_eq!(drpys[0].ext, "https://cfg.ex.com/tv/js/huya.js");

        let st = site_stats(&cfg, base);
        assert_eq!(st.maccms, 2);
        assert_eq!(st.xml, 1);
        assert_eq!(st.t4, 1);
        assert_eq!(st.drpy, 1);
        assert_eq!(st.csp, 1);
        assert_eq!(st.jar, 1);
    }

    /// 苹果CMS 接口识别：只看路径，查询串不影响；非 http(s) 一律不算。
    #[test]
    fn detects_maccms_api_shapes() {
        assert!(is_maccms_api("https://a.com/api.php/provide/vod"));
        assert!(is_maccms_api("https://a.com/api.php/provide/vod/?ac=videolist"));
        assert!(is_maccms_api("HTTP://A.COM/API.PHP/PROVIDE/VOD"));
        assert!(!is_maccms_api("https://a.com/api.php/provide/vod2"));
        assert!(!is_maccms_api("csp_T4Guard"));
        assert!(!is_maccms_api("/api.php/provide/vod"));
    }

    /// 直播源：保留自定义 UA 与相对路径补全，跳过 type:1 非订阅格式。
    #[test]
    fn extracts_live_sources_with_ua_and_rel_join() {
        let cfg: Value = serde_json::from_str(
            r#"{"lives":[
                {"name":"A","type":0,"url":"https://sub.ottiptv.cc/a.m3u","ua":"okHttp/Mod-1.5"},
                {"name":"B","type":0,"url":"https://sub.ottiptv.cc/a.m3u"},
                {"name":"C","type":0,"url":"./list.txt"},
                {"name":"D","type":1,"url":"http://h/x#组#频道"}
            ]}"#,
        )
        .unwrap();
        let entries = extract_live_entries(&cfg, "https://cfg.ex.com/tv/box.json");
        assert_eq!(entries.len(), 2);
        assert_eq!(entries[0].url, "https://sub.ottiptv.cc/a.m3u");
        assert_eq!(entries[0].ua, "okHttp/Mod-1.5");
        assert_eq!(entries[1].url, "https://cfg.ex.com/tv/list.txt");
    }

    /// 源名清洗：去 emoji 与竖线装饰，保留可读中文。
    #[test]
    fn cleans_source_names() {
        assert_eq!(clean_source_name("🌞光影┃不卡"), "光影不卡");
        assert_eq!(clean_source_name("量子资源"), "量子资源");
        assert_eq!(clean_source_name("🎮"), "🎮"); // 全是装饰 → 回落原文
    }

    /// 裸主机补协议；非 http(s) 报错。
    #[test]
    fn normalizes_urls() {
        assert_eq!(normalize_url("example.com/tv").unwrap(), "http://example.com/tv");
        assert_eq!(
            normalize_url(" https://a.com/tv ").unwrap(),
            "https://a.com/tv"
        );
        assert!(normalize_url("ftp://a.com/x").is_err());
        assert!(normalize_url("   ").is_err());
    }
}
