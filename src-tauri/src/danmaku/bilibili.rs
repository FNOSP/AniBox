//! B 站弹幕原生 Rust 客户端（完整替代 `uosc_danmaku/bili_danmaku.js`）。
//!
//! 能力：
//!   · Cookie 读取（`bili_cookie.txt`）+ `nav` 体检（10min 缓存，Cookie 变更立即失效）+ 写 `bili_cookie_status.json`
//!   · WBI 签名（官方 ENC 表 + MD5）
//!   · 两轮搜索：番剧区(WBI, type=1) / 国创区(WBI, type=4) / 番剧区(all/v2) → 视频区(UP主搬运)
//!   · 分P `view` API（单P/多P/中文集号/顺序对位/非正片过滤）与 `list_pages`
//!   · `seg.so` protobuf 原生解析 + 并发批拉 + 0 条空段退避复核
//!   · 弹幕屏蔽类型过滤（`danmaku_block_types.json`）+ 源锁定缓存（`danmaku_source_cache.json`）
//!   · 自动匹配 `run` / 手动候选搜索 `search_candidates` / 指定 `bvid` 或 `pgc:` 直取 `run_by_bvid`

use crate::danmaku::ext_common::{write_dm_xml, DmItem};
use regex::Regex;
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const UA: &str = "Mozilla/5.0";
const REFERER: &str = "https://www.bilibili.com";
const ENC: [usize; 64] = [
    46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35, 27, 43, 5, 49, 33, 9, 42, 19,
    29, 28, 14, 39, 12, 38, 41, 13, 37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
    22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52,
];

const BAD_TITLE: &[&str] = &[
    "reaction", "反应", "杂谈", "吐槽", "解说", "盘点", "二创", "mad", "amv", "空降", "切片",
    "速看", "高能", "op", "ed", "ost", "pv", "预告", "花絮", "cos", "直播", "歌词", "致敬",
    "混剪", "剪辑", "有声轻小说", "广播剧", "有声书", "有声小说", "一口气看完", "一口气蹲坑",
    "看完这", "解析", "精讲", "讲解", "速览", "合集", "总集",
];
const FILLER: &[&str] = &[
    "高清", "1080p", "720p", "480p", "4k", "合集", "全集", "更新", "熟肉", "生肉", "字幕组",
    "官方", "独家", "番剧", "动画", "动漫", "国语", "日语", "中字", "双语", "无修", "无删减",
    "精校", "完结", "第", "话", "集", "全",
];
const SIM_HIGH: f64 = 0.90;
const SIM_LOW: f64 = 0.30;
const VIDEO_SIM_FLOOR: f64 = 0.30;
const NAV_TTL: Duration = Duration::from_secs(10 * 60);

fn http_client() -> &'static reqwest::Client {
    static C: OnceLock<reqwest::Client> = OnceLock::new();
    C.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent(UA)
            .gzip(true)
            .timeout(Duration::from_secs(15))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
}

fn nav_cache() -> &'static Mutex<Option<(Instant, String, Value)>> {
    static N: OnceLock<Mutex<Option<(Instant, String, Value)>>> = OnceLock::new();
    N.get_or_init(|| Mutex::new(None))
}

fn md5_hex(s: &str) -> String {
    format!("{:x}", md5::compute(s.as_bytes()))
}

fn now_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

pub fn load_cookie(script_dir: Option<&Path>) -> Option<String> {
    let dir = script_dir?;
    let raw = std::fs::read_to_string(dir.join("bili_cookie.txt")).ok()?;
    let c = raw.trim().to_string();
    if c.is_empty() { None } else { Some(c) }
}

async fn get_bytes_timeout(
    url: &str,
    cookie: Option<&str>,
    timeout: Option<Duration>,
) -> Result<Vec<u8>, String> {
    let mut rb = http_client()
        .get(url)
        .header("Referer", REFERER)
        .header("Cache-Control", "no-cache");
    if let Some(t) = timeout {
        rb = rb.timeout(t);
    }
    if let Some(c) = cookie {
        rb = rb.header("Cookie", c);
    }
    let resp = rb.send().await.map_err(|e| e.to_string())?;
    let bytes = resp.bytes().await.map_err(|e| e.to_string())?;
    Ok(bytes.to_vec())
}

async fn get_bytes(url: &str, cookie: Option<&str>) -> Result<Vec<u8>, String> {
    get_bytes_timeout(url, cookie, None).await
}

async fn get_json(url: &str, cookie: Option<&str>) -> Result<Value, String> {
    let bytes = get_bytes(url, cookie).await?;
    serde_json::from_slice(&bytes).map_err(|e| e.to_string())
}

async fn get_json_timeout(url: &str, cookie: Option<&str>, timeout: Duration) -> Result<Value, String> {
    let bytes = get_bytes_timeout(url, cookie, Some(timeout)).await?;
    serde_json::from_slice(&bytes).map_err(|e| e.to_string())
}

async fn get_nav(cookie: Option<&str>) -> Result<Value, String> {
    let key = cookie.unwrap_or("").to_string();
    {
        let guard = nav_cache().lock().unwrap_or_else(|e| e.into_inner());
        if let Some((at, ref ck, ref val)) = *guard {
            if ck == &key && at.elapsed() < NAV_TTL {
                return Ok(val.clone());
            }
        }
    }
    let val = get_json("https://api.bilibili.com/x/web-interface/nav", cookie).await?;
    *nav_cache().lock().unwrap_or_else(|e| e.into_inner()) = Some((Instant::now(), key, val.clone()));
    Ok(val)
}

#[derive(Debug, Clone)]
pub struct CookieCheck {
    pub ok: bool,
    pub status: &'static str,
    pub uname: Option<String>,
    pub reason: Option<String>,
}

pub async fn verify_cookie(script_dir: Option<&Path>) -> CookieCheck {
    let cookie = load_cookie(script_dir);
    let Some(ck) = cookie.as_deref() else {
        return CookieCheck {
            ok: false,
            status: "missing",
            uname: None,
            reason: Some("missing".into()),
        };
    };
    match get_nav(Some(ck)).await {
        Ok(nav) => {
            let data = nav.get("data").cloned().unwrap_or(Value::Null);
            let is_login = data.get("isLogin").and_then(|v| v.as_bool()).unwrap_or(false);
            let uname = data
                .get("uname")
                .and_then(|v| v.as_str())
                .map(|s| s.to_string());
            CookieCheck {
                ok: is_login,
                status: if is_login { "valid" } else { "expired" },
                uname,
                reason: if is_login {
                    None
                } else {
                    Some("expired_or_invalid".into())
                },
            }
        }
        Err(e) => CookieCheck {
            ok: false,
            status: "error",
            uname: None,
            reason: Some(format!("nav_request_failed: {e}")),
        },
    }
}

pub async fn refresh_cookie_status_file(script_dir: Option<&Path>) -> Value {
    let cv = verify_cookie(script_dir).await;
    let payload = json!({
        "status": cv.status,
        "ok": cv.ok,
        "uname": cv.uname,
        "reason": cv.reason,
        "checked_at": chrono_iso_now(),
    });
    if let Some(dir) = script_dir {
        if let Ok(s) = serde_json::to_string_pretty(&payload) {
            let _ = std::fs::write(dir.join("bili_cookie_status.json"), s);
        }
    }
    payload
}

fn chrono_iso_now() -> String {
    let secs = now_secs();
    format!("{secs}")
}

async fn wbi_sign(params: &[(&str, &str)], cookie: Option<&str>) -> Result<String, String> {
    let nav = get_nav(cookie).await?;
    let wbi = nav
        .get("data")
        .and_then(|d| d.get("wbi_img"))
        .ok_or_else(|| "nav 缺少 wbi_img".to_string())?;
    let key_of = |field: &str| -> String {
        wbi.get(field)
            .and_then(|v| v.as_str())
            .and_then(|u| u.rsplit('/').next())
            .and_then(|f| f.split('.').next())
            .unwrap_or("")
            .to_string()
    };
    let raw = format!("{}{}", key_of("img_url"), key_of("sub_url"));
    let bytes = raw.as_bytes();
    let mixin: String = ENC
        .iter()
        .filter_map(|&i| bytes.get(i).map(|&b| b as char))
        .take(32)
        .collect();
    let wts = now_secs().to_string();
    let mut pairs: Vec<(String, String)> = params
        .iter()
        .map(|(k, v)| (k.to_string(), v.to_string()))
        .collect();
    pairs.push(("wts".into(), wts));
    pairs.sort_by(|a, b| a.0.cmp(&b.0));
    let qs = pairs
        .iter()
        .map(|(k, v)| format!("{}={}", urlencoding::encode(k), urlencoding::encode(v)))
        .collect::<Vec<_>>()
        .join("&");
    let w_rid = md5_hex(&format!("{qs}{mixin}"));
    Ok(format!("{qs}&w_rid={w_rid}"))
}

// ───────────────────────── 标题与集季工具 ─────────────────────────

fn strip_tags(s: &str) -> String {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"<[^>]+>").unwrap())
        .replace_all(s, "")
        .to_string()
}

fn norm(t: &str) -> String {
    static RE_P: OnceLock<Regex> = OnceLock::new();
    static RE_EP: OnceLock<Regex> = OnceLock::new();
    static RE_S: OnceLock<Regex> = OnceLock::new();
    let re_p = RE_P.get_or_init(|| {
        Regex::new(r#"[\s\[\]【】()（）<>《》\-_~～.。,，!！?？:：/\\|'"'""'""…]"#).unwrap()
    });
    let re_ep = RE_EP.get_or_init(|| Regex::new(r"第\s*\d+\s*[话集話回季]").unwrap());
    let re_s = RE_S.get_or_init(|| Regex::new(r"^\d+\s*季").unwrap());
    let s = t.to_lowercase();
    let s = re_p.replace_all(&s, "");
    let s = re_ep.replace_all(&s, "");
    let mut s = re_s.replace_all(&s, "").to_string();
    for w in FILLER {
        s = s.replace(w, "");
    }
    s
}

fn lcs_ratio(a: &str, b: &str) -> f64 {
    let ac: Vec<char> = a.chars().collect();
    let bc: Vec<char> = b.chars().collect();
    let (m, n) = (ac.len(), bc.len());
    if m == 0 || n == 0 {
        return 0.0;
    }
    let mut prev = vec![0u32; n + 1];
    let mut cur = vec![0u32; n + 1];
    for i in 1..=m {
        cur[0] = 0;
        for j in 1..=n {
            cur[j] = if ac[i - 1] == bc[j - 1] {
                prev[j - 1] + 1
            } else {
                prev[j].max(cur[j - 1])
            };
        }
        std::mem::swap(&mut prev, &mut cur);
    }
    (2.0 * prev[n] as f64) / ((m + n) as f64)
}

fn title_sim(a: &str, b: &str) -> f64 {
    let x = norm(a);
    let y = norm(b);
    if x.is_empty() || y.is_empty() {
        return 0.0;
    }
    if x == y {
        return 1.0;
    }
    if x.contains(&y) || y.contains(&x) {
        return 0.92;
    }
    lcs_ratio(&x, &y)
}

fn cn_digit(c: char) -> u32 {
    match c {
        '零' => 0, '一' => 1, '二' | '两' => 2, '三' => 3, '四' => 4,
        '五' => 5, '六' => 6, '七' => 7, '八' => 8, '九' => 9, '十' => 10,
        _ => 0,
    }
}

fn cn_num(s: &str) -> i64 {
    if !s.is_empty() && s.chars().all(|c| c.is_ascii_digit()) {
        return s.parse().unwrap_or(0);
    }
    let Some(pos) = s.find('十') else {
        return s.chars().next().map(cn_digit).unwrap_or(0) as i64;
    };
    let head = &s[..pos];
    let tail = &s[pos + '十'.len_utf8()..];
    let h = if head.is_empty() {
        1
    } else {
        head.chars().next().map(cn_digit).unwrap_or(0)
    };
    let t = tail.chars().next().map(cn_digit).unwrap_or(0);
    (h * 10 + t) as i64
}

fn parse_season(t: &str) -> u32 {
    static R1: OnceLock<Regex> = OnceLock::new();
    static R2: OnceLock<Regex> = OnceLock::new();
    static R3: OnceLock<Regex> = OnceLock::new();
    static R4: OnceLock<Regex> = OnceLock::new();
    static R5: OnceLock<Regex> = OnceLock::new();
    let s = strip_tags(t);
    if let Some(c) = R1.get_or_init(|| Regex::new(r"第\s*(\d+)\s*[季部]").unwrap()).captures(&s) {
        if let Ok(v) = c[1].parse::<u32>() {
            if v > 0 { return v; }
        }
    }
    if let Some(c) = R2.get_or_init(|| Regex::new(r"第\s*([一二三四五六七八九十]+)\s*[季部]").unwrap()).captures(&s) {
        let v = cn_num(&c[1]) as u32;
        if v > 0 { return v; }
    }
    if let Some(c) = R3.get_or_init(|| Regex::new(r"([ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩ])").unwrap()).captures(&s) {
        let v = match c[1].chars().next().unwrap_or(' ') {
            'Ⅰ' => 1, 'Ⅱ' => 2, 'Ⅲ' => 3, 'Ⅳ' => 4, 'Ⅴ' => 5,
            'Ⅵ' => 6, 'Ⅶ' => 7, 'Ⅷ' => 8, 'Ⅸ' => 9, 'Ⅹ' => 10,
            _ => 0,
        };
        if v > 0 { return v; }
    }
    if let Some(c) = R4.get_or_init(|| Regex::new(r"(?i)season\s*(\d+)").unwrap()).captures(&s) {
        if let Ok(v) = c[1].parse::<u32>() {
            if v > 0 { return v; }
        }
    }
    if let Some(c) = R5.get_or_init(|| Regex::new(r"(?i)(\d+)(?:st|nd|rd|th)\s*season").unwrap()).captures(&s) {
        if let Ok(v) = c[1].parse::<u32>() {
            if v > 0 { return v; }
        }
    }
    0
}

fn is_season_hit(cand_season: u32, want: u32) -> bool {
    if want == 0 { return true; }
    if cand_season == 0 { return want == 1; }
    cand_season == want
}

fn parse_count(v: Option<&Value>) -> i64 {
    let Some(v) = v else { return 0 };
    if let Some(n) = v.as_i64() { return n; }
    if let Some(f) = v.as_f64() { return f as i64; }
    let Some(raw) = v.as_str() else { return 0 };
    let s = raw.trim().replace(',', "");
    if s.is_empty() || s == "--" || s == "无" || s == "—" { return 0; }
    if let Some(num) = s.strip_suffix('亿') {
        return (num.trim().parse::<f64>().unwrap_or(0.0) * 1e8) as i64;
    }
    if let Some(num) = s.strip_suffix('万') {
        return (num.trim().parse::<f64>().unwrap_or(0.0) * 1e4) as i64;
    }
    s.parse::<f64>().unwrap_or(0.0) as i64
}

fn is_bad_title(t: &str) -> bool {
    let low = t.to_lowercase();
    BAD_TITLE.iter().any(|k| low.contains(k))
}

fn is_compilation_title(t: &str) -> bool {
    static R1: OnceLock<Regex> = OnceLock::new();
    static R2: OnceLock<Regex> = OnceLock::new();
    static R3: OnceLock<Regex> = OnceLock::new();
    if R1.get_or_init(|| Regex::new(r"全\s*\d+\s*[集话]").unwrap()).is_match(t) { return true; }
    if t.contains("合集") || t.contains("总集") || t.contains("全集") { return true; }
    if R2.get_or_init(|| Regex::new(r"第\s*\d+\s*[~\-–至]\s*\d+\s*[话集]").unwrap()).is_match(t) { return true; }
    if R3.get_or_init(|| Regex::new(r"\d+\s*[~\-–至]\s*\d+\s*话").unwrap()).is_match(t) { return true; }
    false
}

fn ep_in_title(t: &str, ep_num: i64) -> bool {
    if ep_num <= 0 { return false; }
    static R_CN: OnceLock<Regex> = OnceLock::new();
    static R_EXPLICIT: OnceLock<Regex> = OnceLock::new();
    static R_RANGE: OnceLock<Regex> = OnceLock::new();
    static R_NOISE: OnceLock<Regex> = OnceLock::new();
    if let Some(c) = R_CN.get_or_init(|| Regex::new(r"第\s*([一二三四五六七八九十]{1,3})\s*[话集回話]").unwrap()).captures(t) {
        return cn_num(&c[1]) == ep_num;
    }
    if let Ok(re) = Regex::new(&format!(r"第\s*0*{ep_num}\s*[话集回話]")) {
        if re.is_match(t) { return true; }
    }
    if R_RANGE.get_or_init(|| Regex::new(r"\d\s*[~\-–至]\s*\d").unwrap()).is_match(t) {
        return false;
    }
    // 标题中已明确标出其他集号（如「第12集」），直接拒绝，避免被「10月新番」等数字误配成第10集
    let explicit_eps: Vec<i64> = R_EXPLICIT
        .get_or_init(|| Regex::new(r"第\s*(\d{1,4})\s*[话集回話]").unwrap())
        .captures_iter(t)
        .filter_map(|c| c[1].parse::<i64>().ok())
        .collect();
    if !explicit_eps.is_empty() {
        return explicit_eps.contains(&ep_num);
    }
    if let Ok(re) = Regex::new(&format!(r"(?i)(?:^|[^A-Za-z\d])(?:e\.?p\.?\s*|episode\s*|#\s*)\s*0*{ep_num}(?:[^\d]|$)")) {
        if re.is_match(t) { return true; }
    }
    // 裸数字匹配前剥离「10月新番 / 2026年 / 4K / 1080P / 60fps」等非集数干扰项
    let cleaned = R_NOISE
        .get_or_init(|| Regex::new(r"(?i)\d+\s*(?:月新番|月番|月|年|季|部|k|p|fps|bit|集全|话全)").unwrap())
        .replace_all(t, " ");
    if let Ok(re) = Regex::new(&format!(r"(?:^|[^\d])0*{ep_num}(?:[^\d]|$)")) {
        if re.is_match(&cleaned) { return true; }
    }
    false
}

fn parse_ep_from_title(t: &str) -> i64 {
    static R1: OnceLock<Regex> = OnceLock::new();
    static R2: OnceLock<Regex> = OnceLock::new();
    static R3: OnceLock<Regex> = OnceLock::new();
    if let Some(c) = R1.get_or_init(|| Regex::new(r"第\s*(\d+)\s*[话集回話]").unwrap()).captures(t) {
        return c[1].parse().unwrap_or(0);
    }
    if let Some(c) = R2.get_or_init(|| Regex::new(r"(?i)(?:^|[^A-Za-z])ep?\s*(\d+)").unwrap()).captures(t) {
        let n = c[1].parse::<i64>().unwrap_or(0);
        if n <= 2010 { return n; }
    }
    if let Some(c) = R3.get_or_init(|| Regex::new(r"[\(（]\s*(\d{1,4})\s*[\)）]").unwrap()).captures(t) {
        let n = c[1].parse::<i64>().unwrap_or(0);
        if n <= 2010 { return n; }
    }
    0
}

fn keyword_candidates(title: &str, alt_title: &str) -> Vec<String> {
    static RE_SPLIT: OnceLock<Regex> = OnceLock::new();
    let re = RE_SPLIT.get_or_init(|| Regex::new(r"\s*[-–—]\s*|\s*[:：]\s*").unwrap());
    let mut out = Vec::new();
    let mut push = |s: &str| {
        let v = s.trim();
        if !v.is_empty() && !out.iter().any(|x: &String| x == v) {
            out.push(v.to_string());
        }
    };
    push(title);
    if let Some(first) = re.split(title.trim()).next() {
        push(first);
    }
    push(alt_title);
    out
}

fn strip_trailing_year(title: &str) -> String {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\s*[\(（]\d{4}[\)）]\s*$").unwrap())
        .replace(title.trim(), "")
        .trim()
        .to_string()
}

// ───────────────────────── protobuf 解析 seg.so ─────────────────────────

fn read_varint(buf: &[u8], mut i: usize) -> Option<(u64, usize)> {
    let mut shift = 0u32;
    let mut val = 0u64;
    while i < buf.len() && shift < 64 {
        let x = buf[i];
        i += 1;
        val |= ((x & 0x7f) as u64) << shift;
        if (x & 0x80) == 0 {
            return Some((val, i));
        }
        shift += 7;
    }
    None
}

fn parse_pb(buf: &[u8]) -> Vec<(u64, u64, u64, &[u8])> {
    let mut out = Vec::new();
    let mut i = 0;
    while i < buf.len() {
        let Some((tag, ni)) = read_varint(buf, i) else { break };
        i = ni;
        let f = tag >> 3;
        let wt = tag & 7;
        match wt {
            2 => {
                let Some((ln, li)) = read_varint(buf, i) else { break };
                let ln = ln as usize;
                if li.saturating_add(ln) > buf.len() { break; }
                out.push((f, wt, 0, &buf[li..li + ln]));
                i = li + ln;
            }
            0 => {
                let Some((v, vi)) = read_varint(buf, i) else { break };
                out.push((f, wt, v, &[]));
                i = vi;
            }
            5 => {
                if i + 4 > buf.len() { break; }
                out.push((f, wt, 0, &buf[i..i + 4]));
                i += 4;
            }
            1 => {
                if i + 8 > buf.len() { break; }
                i += 8;
            }
            _ => break,
        }
    }
    out
}

fn extract_seg(raw: &[u8]) -> Vec<DmItem> {
    let mut out = Vec::new();
    for (f, wt, _, slice) in parse_pb(raw) {
        if f != 1 || wt != 2 { continue; }
        let mut pr = 0u64;
        let mut mode = 1i32;
        let mut col = 16_777_215u32;
        let mut text: Option<String> = None;
        for (ef, ewt, ev, es) in parse_pb(slice) {
            match (ef, ewt) {
                (2, 0) => pr = ev,
                (3, 0) => mode = ev as i32,
                (5, 0) => col = ev as u32,
                (5, 5) if es.len() == 4 => col = u32::from_le_bytes([es[0], es[1], es[2], es[3]]),
                (7, 2) => {
                    if let Ok(s) = std::str::from_utf8(es) {
                        if !s.is_empty() {
                            text = Some(s.to_string());
                        }
                    }
                }
                _ => {}
            }
        }
        if let Some(t) = text {
            out.push(DmItem {
                t: (pr as f64) / 1000.0,
                mode,
                color: col,
                text: t,
            });
        }
    }
    out
}

async fn fetch_seg(cid: i64, seg: usize, cookie: Option<&str>) -> Vec<u8> {
    let url = format!("https://api.bilibili.com/x/v2/dm/web/seg.so?type=1&oid={cid}&segment_index={seg}");
    for attempt in 0..3 {
        match get_bytes(&url, cookie).await {
            Ok(b) => return b,
            Err(_) => {
                if attempt < 2 {
                    tokio::time::sleep(Duration::from_secs(2)).await;
                }
            }
        }
    }
    Vec::new()
}

async fn try_fetch_danmaku(cid: i64, escalate: bool, cookie: Option<&str>) -> Vec<DmItem> {
    const BATCH: usize = 6;
    const MAX_SEG: usize = 40;
    let sem = std::sync::Arc::new(tokio::sync::Semaphore::new(3));
    let mut all = Vec::new();
    let mut seg = 1usize;
    while seg <= MAX_SEG {
        let futs = (0..BATCH).map(|off| {
            let sem = sem.clone();
            let s = seg + off;
            async move {
                let _permit = sem.acquire().await.ok();
                fetch_seg(cid, s, cookie).await
            }
        });
        let raws = futures_util::future::join_all(futs).await;
        let mut stop = false;
        for (i, raw) in raws.iter().enumerate() {
            let mut dm = if raw.is_empty() { Vec::new() } else { extract_seg(raw) };
            if dm.is_empty() {
                let later_full = raws[i + 1..].iter().any(|r| !extract_seg(r).is_empty());
                let empty_so_far = all.is_empty();
                if !later_full && !(empty_so_far && seg == 1) {
                    stop = true;
                    break;
                }
                let retries = if empty_so_far && seg == 1 && escalate { 2 } else { 1 };
                for r in 0..retries {
                    tokio::time::sleep(Duration::from_millis(if r == 0 { 2500 } else { 5000 })).await;
                    let again = fetch_seg(cid, seg + i, cookie).await;
                    let dm2 = extract_seg(&again);
                    if !dm2.is_empty() {
                        dm = dm2;
                        break;
                    }
                }
                if dm.is_empty() {
                    stop = true;
                    break;
                }
            }
            all.extend(dm);
        }
        if stop { break; }
        seg += BATCH;
    }
    all
}

// ───────────────────────── 屏蔽类型 & 源锁定缓存 ─────────────────────────

fn load_block_types(script_dir: Option<&Path>) -> HashSet<String> {
    let Some(dir) = script_dir else { return HashSet::new() };
    let Ok(raw) = std::fs::read_to_string(dir.join("danmaku_block_types.json")) else {
        return HashSet::new();
    };
    serde_json::from_str::<Vec<String>>(&raw)
        .unwrap_or_default()
        .into_iter()
        .collect()
}

fn filter_danmaku(dm: Vec<DmItem>, block: &HashSet<String>) -> Vec<DmItem> {
    if block.is_empty() {
        return dm;
    }
    dm.into_iter()
        .filter(|d| {
            let tag = match d.mode {
                1 => Some("scroll"),
                4 => Some("bottom"),
                5 => Some("top"),
                6 => Some("reverse"),
                7 | 8 => Some("advanced"),
                _ => None,
            };
            if let Some(t) = tag {
                if block.contains(t) { return false; }
            }
            if d.color != 16_777_215 && block.contains("color") {
                return false;
            }
            true
        })
        .collect()
}

fn source_cache_path(script_dir: &Path) -> PathBuf {
    script_dir.join("danmaku_source_cache.json")
}

fn load_source_cache(script_dir: Option<&Path>) -> HashMap<String, Value> {
    let Some(dir) = script_dir else { return HashMap::new() };
    let Ok(raw) = std::fs::read_to_string(source_cache_path(dir)) else {
        return HashMap::new();
    };
    serde_json::from_str::<Value>(&raw)
        .ok()
        .and_then(|v| v.get("v1").cloned())
        .and_then(|v| serde_json::from_value(v).ok())
        .unwrap_or_default()
}

fn save_source_cache(script_dir: Option<&Path>, map: &HashMap<String, Value>) {
    let Some(dir) = script_dir else { return };
    if let Ok(s) = serde_json::to_string(&json!({ "v1": map })) {
        let _ = std::fs::write(source_cache_path(dir), s);
    }
}

fn lock_source(script_dir: Option<&Path>, title: &str, bvid: &str, season_id: Option<i64>, epid: Option<i64>) {
    if title.trim().is_empty() || bvid.trim().is_empty() { return; }
    let mut map = load_source_cache(script_dir);
    let mut obj = json!({
        "bvid": bvid,
        "title": title,
        "at": now_secs() * 1000,
    });
    if let Some(m) = obj.as_object_mut() {
        if let Some(sid) = season_id { m.insert("season_id".into(), json!(sid)); }
        if let Some(eid) = epid { m.insert("epid".into(), json!(eid)); }
    }
    map.insert(title.trim().to_string(), obj);
    save_source_cache(script_dir, &map);
}

// ───────────────────────── 搜索与分P ─────────────────────────

#[derive(Clone, Debug)]
struct BiliCand {
    cid: i64,
    title: String,
    source: String,
    bvid: Option<String>,
    season_id: Option<i64>,
    epid: Option<i64>,
    sim: f64,
    season_match: bool,
    cand_season: u32,
    is_compilation: bool,
    bad_title: bool,
    comp_kind: Option<i32>,
}

async fn get_pgc_episodes(season_id: i64, cookie: Option<&str>) -> Vec<Value> {
    let urls = [
        format!("https://api.bilibili.com/pgc/view/web/season?season_id={season_id}"),
        format!("https://api.bilibili.com/pgc/web/season/section?season_id={season_id}"),
    ];
    for u in urls {
        if let Ok(d) = get_json(&u, cookie).await {
            if d.get("code").and_then(|c| c.as_i64()) == Some(0) {
                let res = d.get("result");
                let eps = res
                    .and_then(|r| r.get("main_section"))
                    .and_then(|ms| ms.get("episodes"))
                    .or_else(|| res.and_then(|r| r.get("episodes")))
                    .and_then(|v| v.as_array());
                if let Some(arr) = eps {
                    if !arr.is_empty() {
                        return arr.clone();
                    }
                }
            }
        }
    }
    Vec::new()
}

fn pick_pgc_ep(eps: &[Value], ep_num: i64) -> Option<&Value> {
    if eps.is_empty() { return None; }
    if ep_num >= 1 && (ep_num as usize) <= eps.len() {
        return Some(&eps[(ep_num - 1) as usize]);
    }
    if ep_num > 0 {
        for e in eps {
            let tt = format!(
                "{} {}",
                e.get("title").and_then(|v| v.as_str()).unwrap_or(""),
                e.get("long_title").and_then(|v| v.as_str()).unwrap_or("")
            );
            if ep_in_title(&tt, ep_num) {
                return Some(e);
            }
        }
    }
    eps.first()
}

async fn bangumi_ep_info(ep_id: i64, cookie: Option<&str>) -> Option<(i64, Option<i64>, String)> {
    let url = format!("https://api.bilibili.com/pgc/view/web/season?ep_id={ep_id}");
    let sd = get_json(&url, cookie).await.ok()?;
    if sd.get("code").and_then(|c| c.as_i64()) != Some(0) { return None; }
    let res = sd.get("result")?;
    let eps = res.get("episodes")?.as_array()?;
    let sid = res.get("season_id").and_then(|v| v.as_i64());
    let title = res.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
    for e in eps {
        let eid = e.get("ep_id").or_else(|| e.get("id")).and_then(|v| v.as_i64()).unwrap_or(0);
        if eid == ep_id {
            if let Some(cid) = e.get("cid").and_then(|v| v.as_i64()) {
                return Some((cid, sid, title));
            }
        }
    }
    None
}

async fn cid_from_bvid(bvid: &str, ep_num: i64, title_hint: &str, cookie: Option<&str>) -> Option<i64> {
    let url = format!("https://api.bilibili.com/x/web-interface/view?bvid={}", urlencoding::encode(bvid));
    let d = get_json(&url, cookie).await.ok()?;
    if d.get("code").and_then(|c| c.as_i64()) != Some(0) { return None; }
    let data = d.get("data")?;
    let pages = data.get("pages").and_then(|v| v.as_array()).cloned().unwrap_or_default();
    if pages.is_empty() {
        let cid = data.get("cid").and_then(|v| v.as_i64())?;
        if ep_num > 0 && is_compilation_title(title_hint) { return None; }
        return if ep_num == 0 || ep_in_title(title_hint, ep_num) { Some(cid) } else { None };
    }
    if pages.len() == 1 {
        let cid = pages[0].get("cid").and_then(|v| v.as_i64())?;
        if ep_num > 0 && is_compilation_title(title_hint) { return None; }
        return if ep_num == 0 || ep_in_title(title_hint, ep_num) { Some(cid) } else { None };
    }
    if ep_num > 0 {
        static RE_SKIP: OnceLock<Regex> = OnceLock::new();
        let re_skip = RE_SKIP.get_or_init(|| Regex::new(r"(?i)PV|预告|預告|OP|ED|特典|菜单|菜單|_menu").unwrap());
        let parts: Vec<&Value> = pages
            .iter()
            .filter(|p| !re_skip.is_match(p.get("part").and_then(|v| v.as_str()).unwrap_or("")))
            .collect();
        let mut best: Option<i64> = None;
        for p in &parts {
            let part = p.get("part").and_then(|v| v.as_str()).unwrap_or("");
            let hit = ep_in_title(part, ep_num) || {
                let pe = parse_ep_from_title(part);
                pe > 0 && pe == ep_num
            };
            if hit {
                let cid = p.get("cid").and_then(|v| v.as_i64());
                if part.contains("先行") || part.contains("预览") {
                    if best.is_none() { best = cid; }
                    continue;
                }
                return cid;
            }
        }
        let any_ep = parts.iter().any(|p| parse_ep_from_title(p.get("part").and_then(|v| v.as_str()).unwrap_or("")) > 0);
        if !any_ep && (ep_num as usize) <= parts.len() {
            return parts[(ep_num - 1) as usize].get("cid").and_then(|v| v.as_i64());
        }
        return best;
    }
    pages[0].get("cid").and_then(|v| v.as_i64())
}

async fn wbi_pgc_search(
    title: &str,
    ep_num: i64,
    season_num: u32,
    source_name: &str,
    season_type: i64,
    cookie: Option<&str>,
) -> Vec<BiliCand> {
    let Some(ck) = cookie else { return Vec::new() };
    let Ok(signed) = wbi_sign(&[("keyword", title), ("search_type", "media_bangumi")], Some(ck)).await else {
        return Vec::new();
    };
    let url = format!("https://api.bilibili.com/x/web-interface/wbi/search/type?{signed}");
    let Ok(d) = get_json(&url, Some(ck)).await else { return Vec::new() };
    if d.get("code").and_then(|c| c.as_i64()) != Some(0) { return Vec::new() };
    let Some(arr) = d.get("data").and_then(|x| x.get("result")).and_then(|r| r.as_array()) else {
        return Vec::new();
    };
    let mut cands = Vec::new();
    for item in arr {
        if item.get("season_type").and_then(|v| v.as_i64()) != Some(season_type) { continue; }
        let Some(sid) = item.get("season_id").and_then(|v| v.as_i64()) else { continue };
        let t = strip_tags(item.get("title").and_then(|v| v.as_str()).unwrap_or(""));
        let sim = title_sim(title, &t);
        let season = parse_season(&t);
        let sm = is_season_hit(season, season_num);
        cands.push((sid, t, sim, season, sm));
    }
    cands.sort_by(|a, b| {
        (if a.4 { 0 } else { 1 })
            .cmp(&(if b.4 { 0 } else { 1 }))
            .then_with(|| b.2.partial_cmp(&a.2).unwrap_or(std::cmp::Ordering::Equal))
    });
    let mut out = Vec::new();
    let mut seen = HashSet::new();
    for (sid, t, sim, season, sm) in cands {
        if sim < SIM_LOW { continue; }
        if out.len() >= 3 && (out.iter().any(|c: &BiliCand| c.season_match) || out.len() >= 6) {
            break;
        }
        let eps = get_pgc_episodes(sid, Some(ck)).await;
        let Some(ep) = pick_pgc_ep(&eps, ep_num) else { continue };
        let Some(cid) = ep.get("cid").and_then(|v| v.as_i64()) else { continue };
        if !seen.insert(cid) { continue; }
        let ep_id = ep.get("ep_id").or_else(|| ep.get("id")).and_then(|v| v.as_i64());
        let ep_t = ep.get("title").and_then(|v| v.as_str()).unwrap_or("");
        let ep_lt = ep.get("long_title").and_then(|v| v.as_str()).unwrap_or("");
        let ep_lbl = if !ep_lt.is_empty() { format!("{ep_t} {ep_lt}") } else { ep_t.to_string() };
        out.push(BiliCand {
            cid,
            title: if ep_lbl.is_empty() { t } else { format!("{t} ({ep_lbl})") },
            source: source_name.into(),
            bvid: None,
            season_id: Some(sid),
            epid: ep_id,
            sim,
            season_match: sm,
            cand_season: season,
            is_compilation: false,
            bad_title: false,
            comp_kind: None,
        });
    }
    out
}

async fn search_bangumi(title: &str, ep_num: i64, season_num: u32, cookie: Option<&str>) -> Vec<BiliCand> {
    let url = format!(
        "https://api.bilibili.com/x/web-interface/search/all/v2?keyword={}&search_type=media_bangumi",
        urlencoding::encode(title)
    );
    let Ok(d) = get_json(&url, cookie).await else { return Vec::new() };
    if d.get("code").and_then(|c| c.as_i64()) != Some(0) { return Vec::new() };
    let mut cands = Vec::new();
    if let Some(groups) = d.get("data").and_then(|x| x.get("result")).and_then(|r| r.as_array()) {
        for g in groups {
            if g.get("result_type").and_then(|v| v.as_str()) != Some("media_bangumi") { continue; }
            if let Some(arr) = g.get("data").and_then(|v| v.as_array()) {
                for anime in arr {
                    let t = strip_tags(anime.get("title").and_then(|v| v.as_str()).unwrap_or(""));
                    if t.contains("中配") { continue; }
                    let s = parse_season(&t);
                    cands.push((title_sim(title, &t), t, anime.clone(), s));
                }
            }
        }
    }
    cands.sort_by(|a, b| {
        (if is_season_hit(a.3, season_num) { 0 } else { 1 })
            .cmp(&(if is_season_hit(b.3, season_num) { 0 } else { 1 }))
            .then_with(|| b.0.partial_cmp(&a.0).unwrap_or(std::cmp::Ordering::Equal))
            .then_with(|| parse_count(b.2.get("video_review")).cmp(&parse_count(a.2.get("video_review"))))
    });
    let mut out = Vec::new();
    let mut seen = HashSet::new();
    for thr in [SIM_HIGH, SIM_LOW] {
        for (sim, t, anime, s) in &cands {
            if *sim < thr || out.len() >= 4 { continue; }
            let Some(eps) = anime.get("eps").and_then(|v| v.as_array()) else { continue };
            let Some(ep) = pick_pgc_ep(eps, ep_num) else { continue };
            let Some(ep_id) = ep.get("ep_id").or_else(|| ep.get("id")).and_then(|v| v.as_i64()) else { continue };
            let Some((cid, sid, _)) = bangumi_ep_info(ep_id, cookie).await else { continue };
            if !seen.insert(cid) { continue; }
            out.push(BiliCand {
                cid,
                title: t.clone(),
                source: "bangumi".into(),
                bvid: None,
                season_id: sid.or_else(|| anime.get("season_id").and_then(|v| v.as_i64())),
                epid: Some(ep_id),
                sim: *sim,
                season_match: is_season_hit(*s, season_num),
                cand_season: *s,
                is_compilation: false,
                bad_title: false,
                comp_kind: None,
            });
        }
    }
    out
}

async fn search_video_once(title: &str, keyword: &str, ep_num: i64, season_num: u32, cookie: Option<&str>) -> Vec<BiliCand> {
    let url = format!(
        "https://api.bilibili.com/x/web-interface/search/all/v2?keyword={}&search_type=video",
        urlencoding::encode(keyword)
    );
    let Ok(d) = get_json(&url, cookie).await else { return Vec::new() };
    if d.get("code").and_then(|c| c.as_i64()) != Some(0) { return Vec::new() };
    let mut pool = Vec::new();
    if let Some(groups) = d.get("data").and_then(|x| x.get("result")).and_then(|r| r.as_array()) {
        for g in groups {
            if g.get("result_type").and_then(|v| v.as_str()) != Some("video") { continue; }
            if let Some(arr) = g.get("data").and_then(|v| v.as_array()) {
                for v in arr {
                    let t = strip_tags(v.get("title").and_then(|x| x.as_str()).unwrap_or(""));
                    if let Some(bvid) = v.get("bvid").and_then(|x| x.as_str()) {
                        if !is_bad_title(&t) {
                            pool.push((t, bvid.to_string(), parse_count(v.get("video_review"))));
                        }
                    }
                }
            }
        }
    }
    let mut scored: Vec<(f64, i32, String, String, i64, u32)> = pool
        .into_iter()
        .map(|(t, bvid, vr)| {
            let kind = if ep_num > 0 && ep_in_title(&t, ep_num) && !is_compilation_title(&t) {
                0
            } else if is_compilation_title(&t) {
                2
            } else {
                1
            };
            let sim = title_sim(title, &t);
            let s = parse_season(&t);
            (sim, kind, t, bvid, vr, s)
        })
        .collect();
    scored.sort_by(|a, b| {
        a.1.cmp(&b.1)
            .then_with(|| b.4.cmp(&a.4))
            .then_with(|| b.0.partial_cmp(&a.0).unwrap_or(std::cmp::Ordering::Equal))
    });
    let mut out = Vec::new();
    for (sim, kind, t, bvid, _vr, s) in scored.into_iter().filter(|x| x.0 >= VIDEO_SIM_FLOOR).take(16) {
        if out.len() >= 8 { break; }
        let Some(cid) = cid_from_bvid(&bvid, ep_num, &t, cookie).await else { continue };
        let bad = is_bad_title(&t);
        out.push(BiliCand {
            cid,
            title: t,
            source: "video".into(),
            bvid: Some(bvid),
            season_id: None,
            epid: None,
            sim,
            season_match: is_season_hit(s, season_num),
            cand_season: s,
            is_compilation: kind == 2 || bad,
            bad_title: bad,
            comp_kind: Some(kind),
        });
    }
    out
}

async fn search_video(title: &str, ep_num: i64, season_num: u32, cookie: Option<&str>) -> Vec<BiliCand> {
    let mut results = search_video_once(title, title, ep_num, season_num, cookie).await;
    if results.len() < 3 && ep_num > 0 {
        let mut seen: HashSet<i64> = results.iter().map(|c| c.cid).collect();
        let h1 = format!("{title} 第{ep_num}话");
        let h2 = format!("{title} 第{ep_num}集");
        let h3 = format!("{title} 第{ep_num}");
        let (r1, r2, r3) = tokio::join!(
            search_video_once(title, &h1, ep_num, season_num, cookie),
            search_video_once(title, &h2, ep_num, season_num, cookie),
            search_video_once(title, &h3, ep_num, season_num, cookie),
        );
        for extra in [r1, r2, r3] {
            for c in extra {
                if seen.insert(c.cid) {
                    results.push(c);
                }
            }
            if results.len() >= 6 { break; }
        }
    }
    results
}

async fn search_cid(title: &str, ep_num: i64, season_num: u32, alt_title: &str, cookie: Option<&str>) -> Vec<BiliCand> {
    let t = strip_trailing_year(title);
    if t.is_empty() { return Vec::new(); }
    let ep = if ep_num > 0 { ep_num } else { parse_ep_from_title(&t) };
    let kws = keyword_candidates(&t, alt_title);
    for kw in &kws {
        let (bw, gw, bg) = tokio::join!(
            wbi_pgc_search(kw, ep, season_num, "bangumi", 1, cookie),
            wbi_pgc_search(kw, ep, season_num, "guochuang", 4, cookie),
            search_bangumi(kw, ep, season_num, cookie),
        );
        if !bw.is_empty() { return bw; }
        if !gw.is_empty() { return gw; }
        if !bg.is_empty() { return bg; }
    }
    for kw in &kws {
        let vid = search_video(kw, ep, season_num, cookie).await;
        if !vid.is_empty() { return vid; }
    }
    Vec::new()
}

// ───────────────────────── 对外主入口 ─────────────────────────

pub struct BiliOutcome {
    pub ok: bool,
    pub bvid: Option<String>,
    pub title: String,
    pub matched_title: String,
    pub sim: Option<f64>,
    pub count: i64,
    pub source: String,
    pub cid: Option<i64>,
    pub season_id: Option<i64>,
    pub epid: Option<i64>,
    pub season_mismatch: bool,
    pub cookie_status: String,
    pub error: String,
}

impl BiliOutcome {
    fn fail(msg: String, cookie_status: String, season_mismatch: bool) -> Self {
        Self {
            ok: false,
            bvid: None,
            title: String::new(),
            matched_title: String::new(),
            sim: None,
            count: 0,
            source: String::new(),
            cid: None,
            season_id: None,
            epid: None,
            season_mismatch,
            cookie_status,
            error: msg,
        }
    }
}

pub async fn run(
    script_dir: Option<&Path>,
    title: &str,
    ep_num: i64,
    out: &str,
    threshold: i64,
    season_num: u32,
    alt_title: &str,
) -> BiliOutcome {
    let cookie = load_cookie(script_dir);
    let cv = verify_cookie(script_dir).await;
    let ck_status = cv.status.to_string();
    let agg_threshold = if threshold <= 0 { 1500 } else { threshold };
    let block = load_block_types(script_dir);

    // 源锁定缓存命中
    if ep_num > 0 {
        let cache = load_source_cache(script_dir);
        if let Some(locked) = cache.get(title.trim()) {
            let bvid = locked.get("bvid").and_then(|v| v.as_str()).unwrap_or("").to_string();
            let ltitle = locked.get("title").and_then(|v| v.as_str()).unwrap_or(title).to_string();
            let is_pgc = bvid.starts_with("pgc:");
            let lcid = if is_pgc {
                let sid = locked.get("season_id").and_then(|v| v.as_i64()).unwrap_or(0);
                if sid > 0 {
                    let eps = get_pgc_episodes(sid, cookie.as_deref()).await;
                    pick_pgc_ep(&eps, ep_num).and_then(|e| e.get("cid").and_then(|v| v.as_i64()))
                } else {
                    None
                }
            } else {
                cid_from_bvid(&bvid, ep_num, &ltitle, cookie.as_deref()).await
            };
            if let Some(cid) = lcid {
                let dm = filter_danmaku(try_fetch_danmaku(cid, false, cookie.as_deref()).await, &block);
                if !dm.is_empty() {
                    if let Ok(n) = write_dm_xml(out, &dm) {
                        return BiliOutcome {
                            ok: true,
                            bvid: Some(bvid),
                            title: title.to_string(),
                            matched_title: ltitle,
                            sim: None,
                            count: n,
                            source: if is_pgc { "bangumi" } else { "video" }.into(),
                            cid: Some(cid),
                            season_id: locked.get("season_id").and_then(|v| v.as_i64()),
                            epid: locked.get("epid").and_then(|v| v.as_i64()),
                            season_mismatch: false,
                            cookie_status: ck_status,
                            error: String::new(),
                        };
                    }
                }
            }
            let mut cm = cache;
            cm.remove(title.trim());
            save_source_cache(script_dir, &cm);
        }
    }

    let cands = search_cid(title, ep_num, season_num, alt_title, cookie.as_deref()).await;
    if cands.is_empty() {
        return BiliOutcome::fail("未找到匹配的B站视频".into(), ck_status, false);
    }

    let mut fetched: Vec<(BiliCand, Vec<DmItem>, f64)> = Vec::new();
    for (idx, c) in cands.iter().take(8).enumerate() {
        let dm = try_fetch_danmaku(c.cid, idx == 0, cookie.as_deref()).await;
        if !dm.is_empty() {
            let max_t = dm.iter().map(|d| d.t).fold(0.0f64, f64::max);
            let done = c.season_match && !c.is_compilation && dm.len() as i64 >= agg_threshold;
            fetched.push((c.clone(), dm, max_t));
            if done { break; }
        }
    }
    if fetched.is_empty() {
        return BiliOutcome::fail(
            format!("已试 {} 个候选均无弹幕数据", cands.len()),
            ck_status,
            false,
        );
    }

    // 选择最优单源（季匹配优先、弹幕数最多）
    let mut best_idx = 0usize;
    let agg_limit = 4500.0;
    for i in 1..fetched.len() {
        let cur = &fetched[i];
        let best = &fetched[best_idx];
        let cur_rank = (if cur.0.season_match { 0 } else { 1 }, if cur.2 <= agg_limit { 0 } else { 1 });
        let best_rank = (if best.0.season_match { 0 } else { 1 }, if best.2 <= agg_limit { 0 } else { 1 });
        if cur_rank < best_rank || (cur_rank == best_rank && cur.1.len() > best.1.len()) {
            best_idx = i;
        }
    }
    let (best_cand, mut final_dm, _) = fetched.remove(best_idx);

    // 单源不足阈值时合并同季候选（时间窗口 ±2s 去重）
    if (final_dm.len() as i64) < agg_threshold {
        let mut buckets: HashMap<i64, HashSet<String>> = HashMap::new();
        for d in &final_dm {
            buckets
                .entry((d.t / 2.0).floor() as i64)
                .or_default()
                .insert(d.text.clone());
        }
        for (c, list, max_t) in fetched {
            if !c.season_match || max_t > agg_limit { continue; }
            for d in list {
                let bk = (d.t / 2.0).floor() as i64;
                if buckets.entry(bk).or_default().insert(d.text.clone()) {
                    final_dm.push(d);
                }
            }
            if final_dm.len() as i64 >= agg_threshold { break; }
        }
        final_dm.sort_by(|a, b| a.t.partial_cmp(&b.t).unwrap_or(std::cmp::Ordering::Equal));
    }

    let final_dm = filter_danmaku(final_dm, &block);
    let season_mismatch = season_num > 0 && !best_cand.season_match;
    let explicit_mismatch = season_mismatch && best_cand.cand_season > 0 && best_cand.cand_season != season_num;
    if explicit_mismatch {
        return BiliOutcome::fail(
            format!("B站候选为第{}季，与请求季数({season_num})不符", best_cand.cand_season),
            ck_status,
            true,
        );
    }
    let low_floor = (agg_threshold / 10).max(50);
    if season_mismatch && (final_dm.len() as i64) < low_floor {
        return BiliOutcome::fail(
            format!("B站候选与请求季数({season_num})不符且弹幕过少({}条)", final_dm.len()),
            ck_status,
            true,
        );
    }
    let count = match write_dm_xml(out, &final_dm) {
        Ok(n) => n,
        Err(e) => return BiliOutcome::fail(format!("写弹幕 XML 失败: {e}"), ck_status, season_mismatch),
    };
    if let Some(ref bv) = best_cand.bvid {
        if best_cand.source == "video" && !season_mismatch && count >= 50 {
            lock_source(script_dir, title, bv, None, None);
        }
    }
    BiliOutcome {
        ok: true,
        bvid: best_cand.bvid,
        title: title.to_string(),
        matched_title: best_cand.title,
        sim: Some(best_cand.sim),
        count,
        source: best_cand.source,
        cid: Some(best_cand.cid),
        season_id: best_cand.season_id,
        epid: best_cand.epid,
        season_mismatch,
        cookie_status: ck_status,
        error: String::new(),
    }
}

pub async fn search_candidates(script_dir: Option<&Path>, title: &str, ep_num: i64, season_num: u32) -> Vec<Value> {
    let t = strip_trailing_year(title);
    if t.is_empty() { return Vec::new(); }
    let cookie = load_cookie(script_dir);
    let ep = if ep_num > 0 { ep_num } else { parse_ep_from_title(&t) };
    let (bw, gw, bg, vid) = tokio::join!(
        wbi_pgc_search(&t, ep, season_num, "bangumi", 1, cookie.as_deref()),
        wbi_pgc_search(&t, ep, season_num, "guochuang", 4, cookie.as_deref()),
        search_bangumi(&t, ep, season_num, cookie.as_deref()),
        search_video(&t, ep, season_num, cookie.as_deref()),
    );
    let mut seen = HashSet::new();
    let mut merged = Vec::new();
    for list in [bw, gw, bg, vid] {
        for c in list {
            if seen.insert(c.cid) {
                merged.push(c);
            }
        }
    }
    merged.sort_by(|a, b| {
        (if a.is_compilation { 1 } else { 0 })
            .cmp(&(if b.is_compilation { 1 } else { 0 }))
            .then_with(|| b.sim.partial_cmp(&a.sim).unwrap_or(std::cmp::Ordering::Equal))
    });
    merged.truncate(24);

    let sem = std::sync::Arc::new(tokio::sync::Semaphore::new(8));
    let ck_ref = cookie.as_deref();
    let futs = merged.into_iter().enumerate().map(|(i, c)| {
        let sem = sem.clone();
        async move {
            let bv = c
                .bvid
                .clone()
                .or_else(|| c.epid.map(|e| format!("pgc:{e}")));
            let mut dm_count: Option<i64> = None;
            // 仅并发查询前 16 条非 pgc 候选的弹幕数，单条限时 3s，避免串行 24 次外网请求拖慢整个搜索
            if i < 16 {
                if let Some(ref b) = c.bvid {
                    if !b.starts_with("pgc:") && !b.starts_with("dmapi:") {
                        if let Ok(_permit) = sem.acquire().await {
                            let u = format!(
                                "https://api.bilibili.com/x/web-interface/view?bvid={}",
                                urlencoding::encode(b)
                            );
                            if let Ok(d) = get_json_timeout(&u, ck_ref, Duration::from_secs(3)).await {
                                if d.get("code").and_then(|x| x.as_i64()) == Some(0) {
                                    dm_count = d
                                        .get("data")
                                        .and_then(|x| x.get("stat"))
                                        .and_then(|s| s.get("danmaku"))
                                        .and_then(|n| n.as_i64());
                                }
                            }
                        }
                    }
                }
            }
            json!({
                "index": i,
                "cid": c.cid,
                "bvid": bv,
                "title": c.title,
                "source": c.source,
                "season": if c.season_match { season_num } else { 0 },
                "is_compilation": c.is_compilation,
                "bad_title": c.bad_title,
                "comp_kind": c.comp_kind,
                "epid": c.epid,
                "season_id": c.season_id,
                "sim": c.sim,
                "danmaku_count": dm_count,
            })
        }
    });
    futures_util::future::join_all(futs).await
}

pub async fn run_by_bvid(
    script_dir: Option<&Path>,
    title: &str,
    bvid: &str,
    out: &str,
    ep_num: i64,
    force_cid: i64,
) -> BiliOutcome {
    let cookie = load_cookie(script_dir);
    let cv = verify_cookie(script_dir).await;
    let ck_status = cv.status.to_string();
    let is_pgc = bvid.starts_with("pgc:");
    let mut season_id: Option<i64> = None;
    let mut epid: Option<i64> = None;

    let cid = if is_pgc {
        let ep_id = bvid[4..].parse::<i64>().unwrap_or(0);
        if ep_id <= 0 {
            return BiliOutcome::fail(format!("番剧候选 id 无效: {bvid}"), ck_status, false);
        }
        epid = Some(ep_id);
        let Some((c, sid, _)) = bangumi_ep_info(ep_id, cookie.as_deref()).await else {
            return BiliOutcome::fail(format!("无法解析 epid={ep_id} 的 cid"), ck_status, false);
        };
        season_id = sid;
        c
    } else if force_cid > 0 {
        force_cid
    } else {
        match cid_from_bvid(bvid, ep_num, title, cookie.as_deref()).await {
            Some(c) => c,
            None => return BiliOutcome::fail(format!("无法解析 bvid={bvid} 的 cid"), ck_status, false),
        }
    };

    let block = load_block_types(script_dir);
    let dm = filter_danmaku(try_fetch_danmaku(cid, true, cookie.as_deref()).await, &block);
    if dm.is_empty() {
        return BiliOutcome::fail(format!("bvid={bvid} 无弹幕数据"), ck_status, false);
    }
    let count = match write_dm_xml(out, &dm) {
        Ok(n) => n,
        Err(e) => return BiliOutcome::fail(format!("写弹幕 XML 失败: {e}"), ck_status, false),
    };
    lock_source(script_dir, title, bvid, season_id, epid);
    BiliOutcome {
        ok: true,
        bvid: Some(bvid.to_string()),
        title: title.to_string(),
        matched_title: title.to_string(),
        sim: None,
        count,
        source: if is_pgc { "bangumi" } else { "video" }.into(),
        cid: Some(cid),
        season_id,
        epid,
        season_mismatch: false,
        cookie_status: ck_status,
        error: String::new(),
    }
}

pub async fn list_pages(script_dir: Option<&Path>, bvid: &str) -> Value {
    let cookie = load_cookie(script_dir);
    let url = format!(
        "https://api.bilibili.com/x/web-interface/view?bvid={}",
        urlencoding::encode(bvid)
    );
    let Ok(d) = get_json(&url, cookie.as_deref()).await else {
        return json!({ "ok": false, "error": format!("视频信息获取失败(bvid={bvid})") });
    };
    if d.get("code").and_then(|c| c.as_i64()) != Some(0) {
        return json!({ "ok": false, "error": format!("视频信息获取失败(bvid={bvid})") });
    }
    let Some(data) = d.get("data") else {
        return json!({ "ok": false, "error": "响应缺少 data" });
    };
    let pages: Vec<Value> = data
        .get("pages")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .enumerate()
                .map(|(i, p)| {
                    let page = p.get("page").and_then(|v| v.as_i64()).filter(|&n| n > 0).unwrap_or((i + 1) as i64);
                    let part = p.get("part").and_then(|v| v.as_str()).filter(|s| !s.is_empty()).map(|s| s.to_string()).unwrap_or_else(|| format!("P{page}"));
                    json!({
                        "page": page,
                        "cid": p.get("cid").and_then(|v| v.as_i64()).unwrap_or(0),
                        "part": part,
                        "duration": p.get("duration").and_then(|v| v.as_i64()).unwrap_or(0),
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    json!({
        "ok": true,
        "bvid": bvid,
        "title": data.get("title").and_then(|v| v.as_str()).unwrap_or(""),
        "pages": pages,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ep_in_title_rejects_month_and_mismatched_explicit_ep() {
        assert!(!ep_in_title("【FX战士久留美】第12集有多炸裂？【10月新番】", 10));
        assert!(ep_in_title("【FX战士久留美】第12集有多炸裂？【10月新番】", 12));
        assert!(!ep_in_title("青之箱 10月新番 4K超清", 10));
        assert!(!ep_in_title("青之箱 4K超清 60fps", 4));
        assert!(ep_in_title("【FX战士久留美】第10话", 10));
        assert!(ep_in_title("10 4K", 10));
        assert!(ep_in_title("02", 2));
    }
}
