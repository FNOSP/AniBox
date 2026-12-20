//! 腾讯视频弹幕源（纯 Rust）：360kan 搜索取 vid → `dm.video.qq.com/barrage/segment` 分段 JSON → XML。

use crate::danmaku::ext_common::{
    parse_season, strip_html_tags, title_sim, write_dm_xml, DmItem, ACCEPT_SIM, UA_CHROME,
};
use regex::Regex;
use serde_json::Value;
use std::sync::OnceLock;
use std::time::{Duration, Instant};

const SEG_MS: u64 = 120_000;
const MAX_SEG: usize = 300;

fn http_client() -> &'static reqwest::Client {
    static C: OnceLock<reqwest::Client> = OnceLock::new();
    C.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent(UA_CHROME)
            .timeout(Duration::from_secs(15))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
}

pub fn extract_vid(u: &str) -> String {
    static R1: OnceLock<Regex> = OnceLock::new();
    static R2: OnceLock<Regex> = OnceLock::new();
    static R3: OnceLock<Regex> = OnceLock::new();
    let r1 = R1.get_or_init(|| Regex::new(r"/x/cover/[^/]+/([A-Za-z0-9]+)\.html").unwrap());
    let r2 = R2.get_or_init(|| Regex::new(r"/x/page/([A-Za-z0-9]+)\.html").unwrap());
    let r3 = R3.get_or_init(|| Regex::new(r"(?i)/([a-z]\d{4}[a-z0-9]{4,})\.html").unwrap());
    for re in [r1, r2, r3] {
        if let Some(c) = re.captures(u) {
            return c[1].to_string();
        }
    }
    String::new()
}

pub struct ExtOutcome {
    pub ok: bool,
    pub count: i64,
    pub matched_title: String,
    #[allow(dead_code)]
    pub video_found: Option<bool>,
    pub error: String,
}

async fn find_qq_vid(title: &str, season_num: u32) -> Result<(String, String), String> {
    let kw = title.trim();
    if kw.is_empty() {
        return Err("番名为空".into());
    }
    let url = format!(
        "https://api.so.360kan.com/index?force_v=1&kw={}",
        urlencoding::encode(kw)
    );
    let resp = http_client()
        .get(&url)
        .timeout(Duration::from_secs(15))
        .send()
        .await
        .map_err(|e| format!("360kan 搜索失败: {e}"))?;
    let j: Value = resp
        .json()
        .await
        .map_err(|_| "360kan 响应非 JSON".to_string())?;
    if j.get("code").and_then(|v| v.as_i64()) != Some(0) {
        return Err("360kan 返回非 0 状态".into());
    }
    let rows = j
        .get("data")
        .and_then(|d| d.get("longData"))
        .and_then(|l| l.get("rows"))
        .and_then(|r| r.as_array())
        .cloned()
        .unwrap_or_default();
    if rows.is_empty() {
        return Err("360kan 无搜索结果".into());
    }
    let mut cands: Vec<(String, String, f64, u32)> = Vec::new();
    for row in &rows {
        let Some(qq_url) = row
            .get("playlinks")
            .and_then(|p| p.get("qq"))
            .and_then(|v| v.as_str())
        else {
            continue;
        };
        let raw = row
            .get("titleTxt")
            .or_else(|| row.get("title"))
            .and_then(|v| v.as_str())
            .map(strip_html_tags)
            .unwrap_or_default();
        let sim = title_sim(kw, &raw);
        let s = {
            let ps = parse_season(&raw);
            if ps > 0 { ps } else { parse_season(kw) }
        };
        cands.push((raw, qq_url.to_string(), sim, s));
    }
    if cands.is_empty() {
        return Err("360kan 无腾讯播放页（该番腾讯未上架）".into());
    }
    let srank = |s: u32| -> u8 {
        if season_num > 0 && s == season_num {
            0
        } else if season_num > 0 && s > 0 {
            2
        } else {
            1
        }
    };
    cands.sort_by(|a, b| {
        srank(a.3)
            .cmp(&srank(b.3))
            .then_with(|| b.2.partial_cmp(&a.2).unwrap_or(std::cmp::Ordering::Equal))
    });
    let best = &cands[0];
    if best.2 < ACCEPT_SIM {
        return Err(format!(
            "腾讯《{}》相似度仅 {:.2}（阈值 {ACCEPT_SIM:.2}），疑似非同片，不采用",
            best.0, best.2
        ));
    }
    let vid = extract_vid(&best.1);
    if vid.is_empty() {
        return Err(format!("360kan 播放页 URL 里取不到 vid: {}", best.1));
    }
    Ok((vid, best.0.clone()))
}

async fn fetch_segment(vid: &str, start_ms: u64) -> Vec<DmItem> {
    let url = format!(
        "https://dm.video.qq.com/barrage/segment/{}/t/v1/{}/{}",
        urlencoding::encode(vid),
        start_ms,
        start_ms + SEG_MS
    );
    let Ok(resp) = http_client()
        .get(&url)
        .header("Referer", "https://v.qq.com/")
        .timeout(Duration::from_secs(12))
        .send()
        .await
    else {
        return Vec::new();
    };
    if !resp.status().is_success() {
        return Vec::new();
    }
    let Ok(j) = resp.json::<Value>().await else {
        return Vec::new();
    };
    let Some(list) = j.get("barrage_list").and_then(|v| v.as_array()) else {
        return Vec::new();
    };
    let mut out = Vec::with_capacity(list.len());
    for it in list {
        let text = match it.get("content") {
            Some(Value::String(s)) if !s.is_empty() => s.clone(),
            _ => continue,
        };
        let off = it
            .get("time_offset")
            .and_then(|v| {
                v.as_i64()
                    .or_else(|| v.as_str().and_then(|s| s.parse::<i64>().ok()))
            })
            .unwrap_or(start_ms as i64);
        let rick = it
            .get("rick_type")
            .and_then(|v| {
                v.as_i64()
                    .or_else(|| v.as_str().and_then(|s| s.parse::<i64>().ok()))
            })
            .unwrap_or(0);
        out.push(DmItem {
            t: (off.max(0) as f64) / 1000.0,
            mode: if rick > 1 { 5 } else { 1 },
            color: 16_777_215,
            text,
        });
    }
    out
}

pub async fn run(title: &str, season: u32, out: &str, budget: Duration) -> ExtOutcome {
    let start = Instant::now();
    let (vid, matched_title) = match tokio::time::timeout(
        Duration::from_secs(20).min(budget),
        find_qq_vid(title, season),
    )
    .await
    {
        Ok(Ok(pair)) => pair,
        Ok(Err(e)) => {
            return ExtOutcome {
                ok: false,
                count: 0,
                matched_title: String::new(),
                video_found: Some(false),
                error: e,
            };
        }
        Err(_) => {
            return ExtOutcome {
                ok: false,
                count: 0,
                matched_title: String::new(),
                video_found: Some(false),
                error: "360kan 搜索超时".into(),
            };
        }
    };

    let mut all = Vec::new();
    let mut empty_streak = 0usize;
    for seg in 0..MAX_SEG {
        if start.elapsed() >= budget {
            break;
        }
        let part = fetch_segment(&vid, (seg as u64) * SEG_MS).await;
        if part.is_empty() {
            empty_streak += 1;
            if empty_streak >= 2 {
                break;
            }
        } else {
            empty_streak = 0;
            all.extend(part);
        }
    }
    if all.is_empty() {
        return ExtOutcome {
            ok: false,
            count: 0,
            matched_title,
            video_found: Some(true),
            error: "腾讯未返回任何弹幕（vid 可能无弹幕池）".into(),
        };
    }
    match write_dm_xml(out, &all) {
        Ok(n) => ExtOutcome {
            ok: true,
            count: n,
            matched_title,
            video_found: Some(true),
            error: String::new(),
        },
        Err(e) => ExtOutcome {
            ok: false,
            count: 0,
            matched_title,
            video_found: Some(true),
            error: format!("写腾讯弹幕 XML 失败: {e}"),
        },
    }
}
