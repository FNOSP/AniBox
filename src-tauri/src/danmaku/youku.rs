//! 优酷弹幕源（纯 Rust）：`cna` + `_m_h5_tk` + MD5 签名 → `mopen.youku.danmu.list`。
//! 只能按 vid 拉取（优酷无免签名搜索接口）。

use crate::danmaku::ext_common::{write_dm_xml, DmItem};
use crate::danmaku::tencent::ExtOutcome;
use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use regex::Regex;
use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::OnceLock;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const UA_FF: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Gecko/20100101 Firefox/108.0";
const APP_KEY: &str = "24679788";
const SECRET: &str = "MkmC9SoIw6xCkSKHhJ7b5D2r51kBiREr";
const OPENAPI_CLIENT: &str = "53e6cc67237fc59a";
const OPENAPI_PACKAGE: &str = "com.huawei.hwvplayer.youku";

fn http_client() -> &'static reqwest::Client {
    static C: OnceLock<reqwest::Client> = OnceLock::new();
    C.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent(UA_FF)
            .timeout(Duration::from_secs(15))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
}

fn md5_hex(s: &str) -> String {
    format!("{:x}", md5::compute(s.as_bytes()))
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn parse_set_cookies(headers: &reqwest::header::HeaderMap) -> HashMap<String, String> {
    let mut out = HashMap::new();
    for val in headers.get_all(reqwest::header::SET_COOKIE) {
        if let Ok(s) = val.to_str() {
            let first = s.split(';').next().unwrap_or("");
            if let Some((k, v)) = first.split_once('=') {
                out.insert(k.trim().to_string(), v.trim().to_string());
            }
        }
    }
    out
}

pub fn extract_vid(u: &str) -> String {
    static RE: OnceLock<Regex> = OnceLock::new();
    let re = RE.get_or_init(|| Regex::new(r"v_show/id_([A-Za-z0-9=+/]+)\.html").unwrap());
    re.captures(u).map(|c| c[1].to_string()).unwrap_or_default()
}

struct Tokens {
    cna: String,
    tk: String,
    tk_enc: String,
}

async fn fetch_tokens() -> Result<Tokens, String> {
    let r1 = http_client()
        .get("https://log.mmstat.com/eg.js")
        .send()
        .await
        .map_err(|e| format!("取 cna 失败: {e}"))?;
    let cna = parse_set_cookies(r1.headers())
        .remove("cna")
        .ok_or_else(|| "取 cna 失败：响应无 cna cookie".to_string())?;
    let r2 = http_client()
        .get(format!(
            "https://acs.youku.com/h5/mtop.com.youku.aplatform.weakget/1.0/?jsv=2.5.1&appKey={APP_KEY}"
        ))
        .send()
        .await
        .map_err(|e| format!("取 _m_h5_tk 失败: {e}"))?;
    let mut ck = parse_set_cookies(r2.headers());
    let tk = ck
        .remove("_m_h5_tk")
        .ok_or_else(|| "取 _m_h5_tk 失败：响应无该 cookie".to_string())?;
    let tk_enc = ck.remove("_m_h5_tk_enc").unwrap_or_default();
    Ok(Tokens { cna, tk, tk_enc })
}

async fn video_info(vid: &str) -> Result<(String, f64), String> {
    let url = format!(
        "https://openapi.youku.com/v2/videos/show.json?client_id={OPENAPI_CLIENT}&package={OPENAPI_PACKAGE}&ext=show&video_id={}",
        urlencoding::encode(vid)
    );
    let resp = http_client()
        .get(&url)
        .send()
        .await
        .map_err(|e| format!("openapi 请求失败: {e}"))?;
    let j: Value = resp
        .json()
        .await
        .map_err(|_| "openapi 响应非 JSON".to_string())?;
    let duration = j
        .get("duration")
        .and_then(|v| {
            v.as_f64()
                .or_else(|| v.as_str().and_then(|s| s.parse::<f64>().ok()))
        })
        .unwrap_or(0.0);
    if !duration.is_finite() || duration <= 0.0 {
        return Err("openapi 未返回有效时长（vid 可能无效）".into());
    }
    let title = j
        .get("title")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();
    Ok((title, duration))
}

async fn fetch_segment(tokens: &Tokens, vid: &str, seg: usize) -> Result<Vec<DmItem>, String> {
    let mut inner = json!({
        "ctime": now_ms().to_string(),
        "ctype": 10004,
        "cver": "v1.0",
        "guid": tokens.cna,
        "mat": seg,
        "mcount": 1,
        "pid": 0,
        "sver": "3.1.0",
        "type": 1,
        "vid": vid,
    });
    let inner_str = serde_json::to_string(&inner).unwrap_or_default();
    let msg_b64 = B64.encode(inner_str.as_bytes());
    let sign = md5_hex(&format!("{msg_b64}{SECRET}"));
    if let Some(obj) = inner.as_object_mut() {
        obj.insert("msg".into(), Value::String(msg_b64));
        obj.insert("sign".into(), Value::String(sign));
    }
    let data = serde_json::to_string(&inner).unwrap_or_default();
    let t = now_ms().to_string();
    let tk_prefix = tokens.tk.split('_').next().unwrap_or("");
    let t_sign = md5_hex(&format!("{tk_prefix}&{t}&{APP_KEY}&{data}"));

    let url = format!(
        "https://acs.youku.com/h5/mopen.youku.danmu.list/1.0/?jsv=2.5.6&appKey={APP_KEY}&t={t}&sign={t_sign}&api=mopen.youku.danmu.list&v=1.0&type=originaljson&dataType=jsonp&timeout=20000&jsonpIncPrefix=utility"
    );
    let cookie = format!(
        "_m_h5_tk={}; _m_h5_tk_enc={}; cna={}",
        tokens.tk, tokens.tk_enc, tokens.cna
    );
    let resp = http_client()
        .post(&url)
        .header("Content-Type", "application/x-www-form-urlencoded")
        .header("Cookie", cookie)
        .header("Referer", "https://v.youku.com")
        .body(format!("data={}", urlencoding::encode(&data)))
        .send()
        .await
        .map_err(|e| format!("弹幕请求失败: {e}"))?;
    let outer: Value = resp
        .json()
        .await
        .map_err(|_| "优酷弹幕响应非 JSON".to_string())?;
    if let Some(ret) = outer.get("ret").and_then(|v| v.as_array()) {
        if let Some(first) = ret.first().and_then(|v| v.as_str()) {
            if first.starts_with("FAIL_") {
                return Err(format!("优酷返回错误: {first}"));
            }
        }
    }
    let mid_val = outer.get("data").and_then(|d| d.get("result"));
    let mid: Value = match mid_val {
        Some(Value::String(s)) => serde_json::from_str(s).unwrap_or(Value::Null),
        Some(v) => v.clone(),
        None => Value::Null,
    };
    if mid.get("code").and_then(|c| c.as_i64()) != Some(1) {
        return Ok(Vec::new());
    }
    let Some(arr) = mid
        .get("data")
        .and_then(|d| d.get("result"))
        .and_then(|r| r.as_array())
    else {
        return Ok(Vec::new());
    };
    let mut out = Vec::with_capacity(arr.len());
    for dm in arr {
        let text = match dm.get("content").and_then(|v| v.as_str()) {
            Some(s) if !s.is_empty() => s.to_string(),
            _ => continue,
        };
        let ms = dm
            .get("playat")
            .and_then(|v| {
                v.as_i64()
                    .or_else(|| v.as_str().and_then(|s| s.parse::<i64>().ok()))
            })
            .unwrap_or(-1);
        if ms < 0 {
            continue;
        }
        let props: Value = match dm.get("propertis") {
            Some(Value::String(s)) => serde_json::from_str(s).unwrap_or(Value::Null),
            Some(v) => v.clone(),
            None => Value::Null,
        };
        let color = props
            .get("color")
            .and_then(|c| c.as_u64())
            .filter(|&c| c <= 0xFF_FFFF)
            .unwrap_or(16_777_215) as u32;
        let mode = match props.get("pos").and_then(|p| p.as_i64()).unwrap_or(0) {
            1 => 5,
            2 => 4,
            _ => 1,
        };
        out.push(DmItem {
            t: (ms as f64) / 1000.0,
            mode,
            color,
            text,
        });
    }
    Ok(out)
}

#[allow(dead_code)]
pub async fn run(vid_or_url: &str, out: &str, budget: Duration) -> ExtOutcome {
    let start = Instant::now();
    let raw = vid_or_url.trim();
    if raw.is_empty() {
        return ExtOutcome {
            ok: false,
            count: 0,
            matched_title: String::new(),
            video_found: Some(false),
            error: "vid/URL 为空".into(),
        };
    }
    let vid = if raw.contains("v_show") || raw.contains("youku.com") {
        let e = extract_vid(raw);
        if e.is_empty() {
            return ExtOutcome {
                ok: false,
                count: 0,
                matched_title: String::new(),
                video_found: Some(false),
                error: "从 URL 提取 vid 失败".into(),
            };
        }
        e
    } else {
        raw.to_string()
    };

    let tokens = match fetch_tokens().await {
        Ok(t) => t,
        Err(e) => {
            return ExtOutcome {
                ok: false,
                count: 0,
                matched_title: String::new(),
                video_found: Some(false),
                error: e,
            };
        }
    };
    let (title, duration) = match video_info(&vid).await {
        Ok(info) => info,
        Err(e) => {
            return ExtOutcome {
                ok: false,
                count: 0,
                matched_title: String::new(),
                video_found: Some(false),
                error: e,
            };
        }
    };
    let limit = ((duration / 60.0).floor() as usize + 1).clamp(1, 600);
    let mut all = Vec::new();
    let mut empty_streak = 0usize;
    for seg in 1..=limit {
        if start.elapsed() >= budget {
            break;
        }
        match fetch_segment(&tokens, &vid, seg).await {
            Ok(part) if !part.is_empty() => {
                empty_streak = 0;
                all.extend(part);
            }
            Ok(_) => {
                empty_streak += 1;
                if empty_streak >= 2 {
                    break;
                }
            }
            Err(e) if e.contains("TOKEN") || e.contains("SIGN") || e.contains("FAIL_") => {
                if all.is_empty() {
                    return ExtOutcome {
                        ok: false,
                        count: 0,
                        matched_title: title,
                        video_found: Some(true),
                        error: e,
                    };
                }
                break;
            }
            Err(_) => {
                empty_streak += 1;
                if empty_streak >= 2 {
                    break;
                }
            }
        }
    }
    if all.is_empty() {
        return ExtOutcome {
            ok: false,
            count: 0,
            matched_title: title,
            video_found: Some(true),
            error: "优酷未返回任何弹幕".into(),
        };
    }
    match write_dm_xml(out, &all) {
        Ok(n) => ExtOutcome {
            ok: true,
            count: n,
            matched_title: title,
            video_found: Some(true),
            error: String::new(),
        },
        Err(e) => ExtOutcome {
            ok: false,
            count: 0,
            matched_title: title,
            video_found: Some(true),
            error: format!("写优酷弹幕 XML 失败: {e}"),
        },
    }
}
