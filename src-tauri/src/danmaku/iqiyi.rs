//! 爱奇艺弹幕源（纯 Rust）：搜索取 tvId（单集粒度）→ `cmts.iqiyi.com` zlib 解压 XML。

use crate::danmaku::ext_common::{
    parse_episode, parse_season, strip_html_tags, title_sim, write_dm_xml, DmItem, ACCEPT_SIM,
    UA_CHROME,
};
use crate::danmaku::tencent::ExtOutcome;
use flate2::read::ZlibDecoder;
use regex::Regex;
use serde_json::Value;
use std::io::Read;
use std::sync::OnceLock;
use std::time::{Duration, Instant};

const MAX_SEG: usize = 40;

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

fn tvid_path(tvid: &str) -> (String, String) {
    let padded = format!("0000{tvid}");
    let chars: Vec<char> = padded.chars().collect();
    let n = chars.len();
    let s1: String = chars[n - 4..n - 2].iter().collect();
    let s2: String = chars[n - 2..].iter().collect();
    (s1, s2)
}

fn parse_iqiyi_xml(xml: &str) -> Vec<DmItem> {
    static RE_ITEM: OnceLock<Regex> = OnceLock::new();
    static RE_CONTENT: OnceLock<Regex> = OnceLock::new();
    static RE_TIME: OnceLock<Regex> = OnceLock::new();
    static RE_POS: OnceLock<Regex> = OnceLock::new();
    static RE_COLOR: OnceLock<Regex> = OnceLock::new();
    let re_item = RE_ITEM.get_or_init(|| Regex::new(r"(?s)<bulletInfo>(.*?)</bulletInfo>").unwrap());
    let re_content = RE_CONTENT.get_or_init(|| Regex::new(r"(?s)<content>(.*?)</content>").unwrap());
    let re_time = RE_TIME.get_or_init(|| Regex::new(r"(?s)<showTime>(.*?)</showTime>").unwrap());
    let re_pos = RE_POS.get_or_init(|| Regex::new(r"(?s)<position>(.*?)</position>").unwrap());
    let re_color = RE_COLOR.get_or_init(|| Regex::new(r"(?s)<color>(.*?)</color>").unwrap());

    let mut out = Vec::new();
    for cap in re_item.captures_iter(xml) {
        let body = &cap[1];
        let text = re_content
            .captures(body)
            .map(|c| c[1].trim().to_string())
            .unwrap_or_default();
        if text.is_empty() {
            continue;
        }
        let Ok(st) = re_time
            .captures(body)
            .map(|c| c[1].trim().parse::<f64>())
            .unwrap_or(Err("".parse::<f64>().unwrap_err()))
        else {
            continue;
        };
        if !st.is_finite() {
            continue;
        }
        let pos: i64 = re_pos
            .captures(body)
            .and_then(|c| c[1].trim().parse().ok())
            .unwrap_or(0);
        if pos == 100 || pos == 108 {
            continue;
        }
        let mode = match pos {
            1 => 5,
            200 => 4,
            _ => 1,
        };
        let hex = re_color
            .captures(body)
            .map(|c| c[1].trim().trim_start_matches('#').to_ascii_uppercase())
            .unwrap_or_else(|| "FFFFFF".into());
        let color = if hex.len() == 6 {
            u32::from_str_radix(&hex, 16).unwrap_or(16_777_215)
        } else {
            16_777_215
        };
        out.push(DmItem {
            t: st,
            mode,
            color,
            text,
        });
    }
    out
}

async fn search_tvid(title: &str, season_num: u32, want_ep: i64) -> Result<(String, String, bool), String> {
    let kw = title.trim();
    if kw.is_empty() {
        return Err("番名为空".into());
    }
    let url = format!(
        "https://search.video.iqiyi.com/o?key={}&if=html5",
        urlencoding::encode(kw)
    );
    let resp = http_client()
        .get(&url)
        .header("Referer", "https://www.iqiyi.com/")
        .timeout(Duration::from_secs(15))
        .send()
        .await
        .map_err(|e| format!("爱奇艺搜索失败: {e}"))?;
    let j: Value = resp
        .json()
        .await
        .map_err(|_| "爱奇艺搜索响应非 JSON".to_string())?;
    let docinfos = j
        .get("data")
        .and_then(|d| d.get("docinfos"))
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();
    if docinfos.is_empty() {
        return Err("爱奇艺无搜索结果".into());
    }

    struct Cand {
        tvid: String,
        title: String,
        duration: i64,
        sim: f64,
        season: u32,
        ep: i64,
    }
    let mut cands = Vec::new();
    for doc in &docinfos {
        let Some(ai) = doc.get("albumDocInfo") else {
            continue;
        };
        let album_title = ai
            .get("albumTitle")
            .and_then(|v| v.as_str())
            .map(strip_html_tags)
            .unwrap_or_default();
        let Some(videos) = ai.get("videoinfos").and_then(|v| v.as_array()) else {
            continue;
        };
        for v in videos {
            let tvid = match v.get("tvId") {
                Some(Value::Number(n)) => n.to_string(),
                Some(Value::String(s)) if !s.is_empty() => s.clone(),
                _ => continue,
            };
            let tl = v.get("timeLength").and_then(|x| x.as_i64()).unwrap_or(0);
            let vt = v
                .get("itemshortTitle")
                .and_then(|x| x.as_str())
                .map(strip_html_tags)
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| album_title.clone());
            if tl <= 60 || vt.is_empty() {
                continue;
            }
            let sim = title_sim(kw, &vt).max(title_sim(kw, &album_title));
            let s = {
                let ps = parse_season(&vt);
                if ps > 0 {
                    ps
                } else {
                    let pa = parse_season(&album_title);
                    if pa > 0 { pa } else { parse_season(kw) }
                }
            };
            let ep = parse_episode(&vt);
            cands.push(Cand {
                tvid,
                title: vt,
                duration: tl,
                sim,
                season: s,
                ep,
            });
        }
    }
    if cands.is_empty() {
        return Err("爱奇艺无可用视频（结果里只有预告/花絮）".into());
    }
    let srank = |s: u32| -> u8 {
        if season_num == 0 {
            1
        } else if s == season_num {
            0
        } else if s == 0 {
            1
        } else {
            2
        }
    };
    let erank = |e: i64| -> u8 {
        if want_ep <= 0 {
            1
        } else if e == want_ep {
            0
        } else if e == 0 {
            1
        } else {
            2
        }
    };
    cands.sort_by(|a, b| {
        srank(a.season)
            .cmp(&srank(b.season))
            .then_with(|| erank(a.ep).cmp(&erank(b.ep)))
            .then_with(|| b.sim.partial_cmp(&a.sim).unwrap_or(std::cmp::Ordering::Equal))
            .then_with(|| b.duration.cmp(&a.duration))
    });
    let best = &cands[0];
    if best.sim < ACCEPT_SIM {
        return Err(format!(
            "爱奇艺《{}》相似度仅 {:.2}（阈值 {ACCEPT_SIM:.2}），疑似非同片，不采用",
            best.title, best.sim
        ));
    }
    let ep_mismatch = want_ep > 0 && best.ep > 0 && best.ep != want_ep;
    Ok((best.tvid.clone(), best.title.clone(), ep_mismatch))
}

async fn fetch_segment(tvid: &str, seg_idx: usize) -> Vec<DmItem> {
    let (s1, s2) = tvid_path(tvid);
    let url = format!("https://cmts.iqiyi.com/bullet/{s1}/{s2}/{tvid}_300_{seg_idx}.z");
    let Ok(resp) = http_client()
        .get(&url)
        .header("Referer", "https://www.iqiyi.com/")
        .timeout(Duration::from_secs(15))
        .send()
        .await
    else {
        return Vec::new();
    };
    if !resp.status().is_success() {
        return Vec::new();
    }
    let Ok(bytes) = resp.bytes().await else {
        return Vec::new();
    };
    if bytes.is_empty() || bytes.len() > 16 * 1024 * 1024 {
        return Vec::new();
    }
    let mut decoder = ZlibDecoder::new(&bytes[..]);
    let mut xml = String::new();
    if decoder.read_to_string(&mut xml).is_err() || !xml.contains("<bulletInfo>") {
        return Vec::new();
    }
    parse_iqiyi_xml(&xml)
}

pub async fn run(title: &str, season: u32, ep: i64, out: &str, budget: Duration) -> ExtOutcome {
    let start = Instant::now();
    let (tvid, mut matched_title, ep_mismatch) = match tokio::time::timeout(
        Duration::from_secs(20).min(budget),
        search_tvid(title, season, ep),
    )
    .await
    {
        Ok(Ok(t)) => t,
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
                error: "爱奇艺搜索超时".into(),
            };
        }
    };

    let mut all = Vec::new();
    let mut empty_streak = 0usize;
    for seg in 1..=MAX_SEG {
        if start.elapsed() >= budget {
            break;
        }
        let part = fetch_segment(&tvid, seg).await;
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
            error: "爱奇艺未返回任何弹幕（该视频可能无弹幕池）".into(),
        };
    }
    if ep_mismatch {
        matched_title.push_str("（集号与请求不符）");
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
            error: format!("写爱奇艺弹幕 XML 失败: {e}"),
        },
    }
}
