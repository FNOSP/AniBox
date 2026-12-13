//! 多格式 IPTV 直播源解析模块（纯函数、无 I/O）。
//!
//! 统一支持以下常见空壳 / TVBox / 自托管格式：
//! - 标准 M3U / M3U8（`#EXTINF`），保留 `#EXTVLCOPT` 的 UA / Referer
//! - TVBox TXT 频道表（`分组,#genre#` + `频道,URL#备线`），兼容中文逗号与 `$备注` 后缀
//! - JSON 直播源（分组频道数组、扁平频道数组、TVBox `lives` 内联/引用配置）
//! - 单路 HLS 播放列表（`#EXTM3U` + `#EXT-X-`，不含 `#EXTINF`）兜底
//! - 管道符内联请求头：`https://host/live.m3u8|User-Agent=xxx&Referer=yyy`

use serde_json::{json, Value};
use std::collections::HashMap;

/// 管道符或 `#EXTVLCOPT` 携带的请求头（频道级）。
#[derive(Debug, Default, Clone)]
pub struct ChannelHeaders {
    pub ua: Option<String>,
    pub referer: Option<String>,
}

/// TVBox `lives` JSON 里的外部子源引用。
#[derive(Debug, Clone)]
pub struct LiveRef {
    pub url: String,
    pub ua: Option<String>,
    pub referer: Option<String>,
}

/// 解析结果：直接得到的分组频道表，或需要上层跟进拉取的外部 `lives` 引用列表。
pub enum ParsedSource {
    Groups(Vec<Value>),
    LiveRefs(Vec<LiveRef>),
}

/// 剥离 `url$线路备注` 与 `url|Header1=val1&Header2=val2`。
/// 返回 `(干净 URL, 解析出的请求头)`。
pub fn split_url_and_headers(raw: &str) -> (String, ChannelHeaders) {
    let mut s = raw.trim().trim_start_matches('\u{feff}');
    let mut headers = ChannelHeaders::default();

    // 先拆管道符请求头（允许 `|` 后带 `User-Agent=xxx&Referer=yyy`）
    if let Some((before, after)) = s.split_once('|') {
        s = before.trim();
        for pair in after.split('&') {
            let pair = pair.trim();
            if pair.is_empty() {
                continue;
            }
            if let Some((k, v)) = pair.split_once('=') {
                let key = k.trim().to_ascii_lowercase();
                let val = v.trim();
                if val.is_empty() {
                    continue;
                }
                match key.as_str() {
                    "user-agent" | "ua" | "http-user-agent" => {
                        headers.ua = Some(val.to_string());
                    }
                    "referer" | "referrer" | "http-referer" | "http-referrer" => {
                        headers.referer = Some(val.to_string());
                    }
                    _ => {}
                }
            }
        }
    }

    // 再剥离 TVBox 常见的 `$线路名` 后缀（仅当 `$` 在 query 之外或紧跟中文/备注时安全处理：
    // 实际上直播源几乎不会在 URL 查询参数里使用 `$` 作值，取第一个 `$` 之前即可）。
    if let Some((before, _label)) = s.split_once('$') {
        let candidate = before.trim();
        if candidate.starts_with("http://") || candidate.starts_with("https://") {
            s = candidate;
        }
    }

    (s.to_string(), headers)
}

/// 判断是否是可接受的 HTTP(S) 播放地址。
fn is_http_url(s: &str) -> bool {
    s.starts_with("http://") || s.starts_with("https://")
}

/// 读 `key="value"` 形态的 EXTINF 属性（tvg-name / tvg-logo / group-title）。
fn ext_attr(attrs: &str, key: &str) -> String {
    let pat = format!("{key}=\"");
    if let Some(i) = attrs.find(&pat) {
        let rest = &attrs[i + pat.len()..];
        if let Some(j) = rest.find('"') {
            return rest[..j].trim().to_string();
        }
    }
    String::new()
}

/// 从 `#EXTVLCOPT:` 行提取 UA / Referer。
fn parse_vlcopt(line: &str, hdr: &mut ChannelHeaders) {
    let Some(rest) = line.strip_prefix("#EXTVLCOPT:") else {
        return;
    };
    let Some((k, v)) = rest.split_once('=') else {
        return;
    };
    let key = k.trim().to_ascii_lowercase();
    let val = v.trim();
    if val.is_empty() {
        return;
    }
    match key.as_str() {
        "http-user-agent" | "user-agent" => {
            hdr.ua = Some(val.to_string());
        }
        "http-referrer" | "http-referer" | "referer" | "referrer" => {
            hdr.referer = Some(val.to_string());
        }
        _ => {}
    }
}

fn push_channel(
    groups: &mut Vec<(String, Vec<Value>)>,
    at: &mut HashMap<(String, String), (usize, usize)>,
    group: String,
    name: String,
    logo: String,
    urls: Vec<String>,
    hdr: ChannelHeaders,
) {
    if name.is_empty() || urls.is_empty() {
        return;
    }
    let key = (group.clone(), name.clone());
    if let Some(&(gi, ci)) = at.get(&key) {
        let ch = &mut groups[gi].1[ci];
        if let Some(arr) = ch.get_mut("urls").and_then(|v| v.as_array_mut()) {
            for u in urls {
                if !arr.iter().any(|x| x.as_str() == Some(u.as_str())) {
                    arr.push(json!(u));
                }
            }
        }
        if ch.get("logo").and_then(|v| v.as_str()).unwrap_or("").is_empty() && !logo.is_empty() {
            ch["logo"] = json!(logo);
        }
        if ch.get("ua").and_then(|v| v.as_str()).unwrap_or("").is_empty() {
            if let Some(ua) = hdr.ua {
                ch["ua"] = json!(ua);
            }
        }
        if ch.get("referer").and_then(|v| v.as_str()).unwrap_or("").is_empty() {
            if let Some(rf) = hdr.referer {
                ch["referer"] = json!(rf);
            }
        }
        return;
    }
    let first = urls[0].clone();
    let mut obj = serde_json::Map::new();
    obj.insert("name".into(), json!(name));
    obj.insert("logo".into(), json!(logo));
    obj.insert("url".into(), json!(first));
    obj.insert("urls".into(), json!(urls));
    if let Some(ua) = hdr.ua {
        if !ua.trim().is_empty() {
            obj.insert("ua".into(), json!(ua.trim()));
        }
    }
    if let Some(rf) = hdr.referer {
        if !rf.trim().is_empty() {
            obj.insert("referer".into(), json!(rf.trim()));
        }
    }
    let gi = match groups.iter().position(|(g, _)| *g == group) {
        Some(i) => i,
        None => {
            groups.push((group.clone(), Vec::new()));
            groups.len() - 1
        }
    };
    groups[gi].1.push(Value::Object(obj));
    at.insert(key, (gi, groups[gi].1.len() - 1));
}

fn finalize_groups(groups: Vec<(String, Vec<Value>)>) -> Vec<Value> {
    groups
        .into_iter()
        .map(|(name, channels)| json!({ "name": name, "channels": channels }))
        .collect()
}

/// 解析标准 M3U 文本 → 分组频道列表（保持出现顺序，支持 `#EXTVLCOPT` 与管道符请求头）。
pub fn parse_m3u(text: &str) -> Vec<Value> {
    let mut groups: Vec<(String, Vec<Value>)> = Vec::new();
    let mut at: HashMap<(String, String), (usize, usize)> = HashMap::new();
    let mut cur: Option<(String, String, String, ChannelHeaders)> = None;

    for raw_line in text.lines() {
        let line = raw_line.trim().trim_start_matches('\u{feff}');
        if line.is_empty() {
            continue;
        }
        if let Some(rest) = line.strip_prefix("#EXTINF") {
            let after = rest.split_once(':').map(|x| x.1).unwrap_or(rest);
            let (attrs, name) = match after.split_once(',') {
                Some((a, n)) => (a, n.trim()),
                None => (after, ""),
            };
            let name = if name.is_empty() {
                ext_attr(attrs, "tvg-name")
            } else {
                name.to_string()
            };
            let logo = ext_attr(attrs, "tvg-logo");
            let group = {
                let g = ext_attr(attrs, "group-title");
                if g.is_empty() { "其他".to_string() } else { g }
            };
            if group == "更新时间" || group == "公告" {
                cur = None;
                continue;
            }
            if name.contains("支持作者") || ext_attr(attrs, "tvg-id") == "izbds" {
                cur = None;
                continue;
            }
            cur = Some((name, logo, group, ChannelHeaders::default()));
            continue;
        }
        if line.starts_with("#EXTVLCOPT:") {
            if let Some((_, _, _, ref mut hdr)) = cur {
                parse_vlcopt(line, hdr);
            }
            continue;
        }
        if line.starts_with('#') {
            continue;
        }
        if let Some((name, logo, group, mut hdr)) = cur.take() {
            let (clean_url, inline_hdr) = split_url_and_headers(line);
            if clean_url.is_empty() {
                continue;
            }
            if hdr.ua.is_none() {
                hdr.ua = inline_hdr.ua;
            }
            if hdr.referer.is_none() {
                hdr.referer = inline_hdr.referer;
            }
            push_channel(
                &mut groups,
                &mut at,
                group,
                name,
                logo,
                vec![clean_url],
                hdr,
            );
        }
    }
    finalize_groups(groups)
}

/// 解析 TVBox TXT 频道列表格式：
/// - `央视频道,#genre#`（也兼容中文逗号 `，#genre#`）
/// - `CCTV1,http://...$线路1#http://...$线路2`
/// - 支持管道符请求头 `http://...|User-Agent=xxx&Referer=yyy`
pub fn parse_txt_channels(text: &str) -> Vec<Value> {
    let mut groups: Vec<(String, Vec<Value>)> = Vec::new();
    let mut at: HashMap<(String, String), (usize, usize)> = HashMap::new();
    let mut cur_group = "直播频道".to_string();

    for raw_line in text.lines() {
        let line = raw_line.trim().trim_start_matches('\u{feff}');
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let split = line.split_once(',').or_else(|| line.split_once('，'));
        let Some((left, right)) = split else {
            continue;
        };
        let left = left.trim();
        let right = right.trim();
        if right.eq_ignore_ascii_case("#genre#") {
            if !left.is_empty() {
                cur_group = left.to_string();
            }
            continue;
        }
        if left.is_empty() || right.is_empty() {
            continue;
        }
        if cur_group == "更新时间" || cur_group == "公告" || left.contains("支持作者") {
            continue;
        }
        let mut line_urls: Vec<String> = Vec::new();
        let mut merged_hdr = ChannelHeaders::default();
        for part in right.split('#') {
            let (clean, hdr) = split_url_and_headers(part);
            if !is_http_url(&clean) {
                continue;
            }
            if merged_hdr.ua.is_none() {
                merged_hdr.ua = hdr.ua;
            }
            if merged_hdr.referer.is_none() {
                merged_hdr.referer = hdr.referer;
            }
            if !line_urls.iter().any(|x| x == &clean) {
                line_urls.push(clean);
            }
        }
        if line_urls.is_empty() {
            continue;
        }
        push_channel(
            &mut groups,
            &mut at,
            cur_group.clone(),
            left.to_string(),
            String::new(),
            line_urls,
            merged_hdr,
        );
    }
    finalize_groups(groups)
}

fn str_field(obj: &serde_json::Map<String, Value>, keys: &[&str]) -> Option<String> {
    for k in keys {
        if let Some(s) = obj.get(*k).and_then(|v| v.as_str()) {
            let t = s.trim();
            if !t.is_empty() {
                return Some(t.to_string());
            }
        }
    }
    None
}

fn extract_channel_urls(obj: &serde_json::Map<String, Value>) -> (Vec<String>, ChannelHeaders) {
    let mut urls: Vec<String> = Vec::new();
    let mut hdr = ChannelHeaders {
        ua: str_field(obj, &["ua", "userAgent", "user_agent", "user-agent"]),
        referer: str_field(obj, &["referer", "referrer"]),
    };
    let mut push_one = |raw: &str| {
        let (clean, ih) = split_url_and_headers(raw);
        if !is_http_url(&clean) {
            return;
        }
        if hdr.ua.is_none() {
            hdr.ua = ih.ua;
        }
        if hdr.referer.is_none() {
            hdr.referer = ih.referer;
        }
        if !urls.iter().any(|x| x == &clean) {
            urls.push(clean);
        }
    };
    if let Some(arr) = obj.get("urls").and_then(|v| v.as_array()) {
        for item in arr {
            if let Some(s) = item.as_str() {
                push_one(s);
            }
        }
    }
    if let Some(u) = obj.get("url").and_then(|v| v.as_str()) {
        for part in u.split('#') {
            push_one(part);
        }
    }
    (urls, hdr)
}

/// 解析 JSON 直播源：
/// 1. `{ "lives": [...] }`：若内含 `channels` 则直接解析，否则提取 `url` 作为子源引用；
/// 2. `[{ "name"|"group", "channels": [...] }]`：分组频道 JSON；
/// 3. `[{ "group"|"category", "name"|"title", "url"|"urls", ... }]`：扁平频道 JSON。
pub fn parse_json_source(text: &str) -> Option<ParsedSource> {
    let trimmed = text.trim_start_matches('\u{feff}').trim();
    if !(trimmed.starts_with('{') || trimmed.starts_with('[')) {
        return None;
    }
    let val: Value = serde_json::from_str(trimmed).ok()?;

    let mut groups: Vec<(String, Vec<Value>)> = Vec::new();
    let mut at: HashMap<(String, String), (usize, usize)> = HashMap::new();
    let mut live_refs: Vec<LiveRef> = Vec::new();

    // 情况 1：{ "lives": [...] } 或顶层数组
    let root_arr = if let Some(arr) = val.get("lives").and_then(|v| v.as_array()) {
        arr
    } else if let Some(arr) = val.as_array() {
        arr
    } else {
        return None;
    };

    for item in root_arr {
        let Some(obj) = item.as_object() else {
            continue;
        };
        // 子情况 A：带 `channels` 数组（分组频道结构）
        if let Some(ch_arr) = obj.get("channels").and_then(|v| v.as_array()) {
            let gname = str_field(obj, &["group", "name", "title"]).unwrap_or_else(|| "直播频道".into());
            let group_ua = str_field(obj, &["ua", "userAgent", "user_agent"]);
            let group_ref = str_field(obj, &["referer", "referrer"]);
            for ch in ch_arr {
                let Some(co) = ch.as_object() else {
                    continue;
                };
                let cname = match str_field(co, &["name", "title"]) {
                    Some(n) => n,
                    None => continue,
                };
                let logo = str_field(co, &["logo", "icon", "tvg-logo"]).unwrap_or_default();
                let (urls, mut hdr) = extract_channel_urls(co);
                if hdr.ua.is_none() {
                    hdr.ua = group_ua.clone();
                }
                if hdr.referer.is_none() {
                    hdr.referer = group_ref.clone();
                }
                push_channel(&mut groups, &mut at, gname.clone(), cname, logo, urls, hdr);
            }
            continue;
        }
        // 子情况 B：TVBox `lives` 外部订阅引用（有 url、无 channels、或根是 `{ "lives": [...] }`）
        let is_lives_root = val.get("lives").is_some();
        if is_lives_root {
            if let Some(u) = str_field(obj, &["url"]) {
                let (clean, ih) = split_url_and_headers(&u);
                if is_http_url(&clean) && !live_refs.iter().any(|r| r.url == clean) {
                    live_refs.push(LiveRef {
                        url: clean,
                        ua: str_field(obj, &["ua", "userAgent"]).or(ih.ua),
                        referer: str_field(obj, &["referer", "referrer"]).or(ih.referer),
                    });
                }
            }
            continue;
        }
        // 子情况 C：扁平频道对象
        let cname = match str_field(obj, &["name", "title"]) {
            Some(n) => n,
            None => continue,
        };
        let gname = str_field(obj, &["group", "category", "type"]).unwrap_or_else(|| "直播频道".into());
        let logo = str_field(obj, &["logo", "icon", "tvg-logo"]).unwrap_or_default();
        let (urls, hdr) = extract_channel_urls(obj);
        push_channel(&mut groups, &mut at, gname, cname, logo, urls, hdr);
    }

    if !groups.is_empty() {
        return Some(ParsedSource::Groups(finalize_groups(groups)));
    }
    if !live_refs.is_empty() {
        return Some(ParsedSource::LiveRefs(live_refs));
    }
    None
}

/// 当用户直接填入单路 HLS `.m3u8` 播放列表（不含 `#EXTINF` 但含 `#EXTM3U` / `#EXT-X-`）时，
/// 兜底构造一个单频道分组，避免直接报错。
fn parse_single_hls(src: &str, text: &str) -> Option<Vec<Value>> {
    let up = text.trim_start_matches('\u{feff}');
    if !up.contains("#EXTM3U") && !up.contains("#EXT-X-") {
        return None;
    }
    let (clean, hdr) = split_url_and_headers(src);
    if !is_http_url(&clean) {
        return None;
    }
    let name = reqwest::Url::parse(&clean)
        .ok()
        .and_then(|u| {
            u.path_segments()
                .and_then(|s| s.last())
                .map(|seg| seg.trim_end_matches(".m3u8").trim_end_matches(".m3u").to_string())
        })
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "单路直播".into());
    let mut obj = serde_json::Map::new();
    obj.insert("name".into(), json!(name));
    obj.insert("logo".into(), json!(""));
    obj.insert("url".into(), json!(clean));
    obj.insert("urls".into(), json!([clean]));
    if let Some(ua) = hdr.ua {
        obj.insert("ua".into(), json!(ua));
    }
    if let Some(rf) = hdr.referer {
        obj.insert("referer".into(), json!(rf));
    }
    Some(vec![json!({
        "name": "单路直播",
        "channels": [Value::Object(obj)]
    })])
}

/// 给解析出的全部频道补挂源级 `ua` / `referer`（仅填补空缺，不覆盖频道级头）。
pub fn attach_headers_to_groups(groups: &mut [Value], ua: Option<&str>, referer: Option<&str>) {
    let eff_ua = ua.map(str::trim).filter(|s| !s.is_empty());
    let eff_ref = referer.map(str::trim).filter(|s| !s.is_empty());
    if eff_ua.is_none() && eff_ref.is_none() {
        return;
    }
    for g in groups.iter_mut() {
        if let Some(chs) = g.get_mut("channels").and_then(|v| v.as_array_mut()) {
            for ch in chs.iter_mut() {
                if let Some(obj) = ch.as_object_mut() {
                    if let Some(u) = eff_ua {
                        let empty = obj.get("ua").and_then(|v| v.as_str()).unwrap_or("").is_empty();
                        if empty {
                            obj.insert("ua".into(), json!(u));
                        }
                    }
                    if let Some(r) = eff_ref {
                        let empty = obj.get("referer").and_then(|v| v.as_str()).unwrap_or("").is_empty();
                        if empty {
                            obj.insert("referer".into(), json!(r));
                        }
                    }
                }
            }
        }
    }
}

/// 统一解析入口：自动识别 JSON / 单路 HLS / M3U / TVBox TXT。
pub fn parse_playlist(src: &str, text: &str) -> Option<ParsedSource> {
    if let Some(parsed) = parse_json_source(text) {
        return Some(parsed);
    }
    let is_media_hls = (text.contains("#EXT-X-TARGETDURATION")
        || text.contains("#EXT-X-MEDIA-SEQUENCE")
        || text.contains("#EXT-X-STREAM-INF"))
        && !text.contains("group-title=")
        && !text.contains("tvg-name=")
        && !text.contains("tvg-id=");
    if is_media_hls {
        if let Some(single) = parse_single_hls(src, text) {
            return Some(ParsedSource::Groups(single));
        }
    }
    if text.contains("#EXTINF") {
        let g = parse_m3u(text);
        if !g.is_empty() {
            return Some(ParsedSource::Groups(g));
        }
    }
    let txt_groups = parse_txt_channels(text);
    if !txt_groups.is_empty() {
        return Some(ParsedSource::Groups(txt_groups));
    }
    if let Some(single) = parse_single_hls(src, text) {
        return Some(ParsedSource::Groups(single));
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn split_url_parses_headers_and_label() {
        let (u, h) = split_url_and_headers(
            "http://a.example/live.m3u8$高清线路|User-Agent=okHttp/1.0&Referer=https://ref.example/",
        );
        assert_eq!(u, "http://a.example/live.m3u8");
        assert_eq!(h.ua.as_deref(), Some("okHttp/1.0"));
        assert_eq!(h.referer.as_deref(), Some("https://ref.example/"));
    }

    #[test]
    fn parse_m3u_keeps_vlcopt_and_inline_headers() {
        let m3u = concat!(
            "#EXTM3U\n",
            "#EXTINF:-1 group-title=\"央视\",CCTV1\n",
            "#EXTVLCOPT:http-user-agent=VlcUA/1.0\n",
            "#EXTVLCOPT:http-referrer=https://tv.example/\n",
            "http://a/1.m3u8\n",
            "#EXTINF:-1 group-title=\"卫视\",湖南卫视\n",
            "http://b/hn.m3u8|User-Agent=InlineUA&Referer=https://hn.example/\n",
        );
        let g = parse_m3u(m3u);
        assert_eq!(g.len(), 2);
        let c1 = &g[0]["channels"][0];
        assert_eq!(c1["ua"], "VlcUA/1.0");
        assert_eq!(c1["referer"], "https://tv.example/");
        let c2 = &g[1]["channels"][0];
        assert_eq!(c2["url"], "http://b/hn.m3u8");
        assert_eq!(c2["ua"], "InlineUA");
        assert_eq!(c2["referer"], "https://hn.example/");
    }

    #[test]
    fn parse_txt_strips_labels_and_chinese_comma() {
        let txt = concat!(
            "央视频道，#genre#\n",
            "CCTV1，http://a/1.m3u8$电信#http://a/2.m3u8$联通\n",
        );
        let g = parse_txt_channels(txt);
        assert_eq!(g.len(), 1);
        assert_eq!(g[0]["name"], "央视频道");
        let urls = g[0]["channels"][0]["urls"].as_array().unwrap();
        assert_eq!(urls.len(), 2);
        assert_eq!(urls[0], "http://a/1.m3u8");
        assert_eq!(urls[1], "http://a/2.m3u8");
    }

    #[test]
    fn parse_json_supports_grouped_and_live_refs() {
        let grouped = r#"[
          {"name":"央视","channels":[{"name":"CCTV1","urls":["http://a/1.m3u8"],"ua":"MyUA"}]}
        ]"#;
        match parse_playlist("http://x/list.json", grouped).unwrap() {
            ParsedSource::Groups(g) => {
                assert_eq!(g.len(), 1);
                assert_eq!(g[0]["channels"][0]["ua"], "MyUA");
            }
            _ => panic!("expected groups"),
        }

        let refs = r#"{"lives":[{"name":"主线","url":"http://x/live.txt","ua":"okHttp/Mod-1.5"}]}"#;
        match parse_playlist("http://x/box.json", refs).unwrap() {
            ParsedSource::LiveRefs(r) => {
                assert_eq!(r.len(), 1);
                assert_eq!(r[0].url, "http://x/live.txt");
                assert_eq!(r[0].ua.as_deref(), Some("okHttp/Mod-1.5"));
            }
            _ => panic!("expected live refs"),
        }
    }

    #[test]
    fn parse_single_hls_playlist_fallback() {
        let hls = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nseg1.ts\n";
        let g = parse_single_hls("https://cdn.example/live/fx_test.m3u8", hls).unwrap();
        assert_eq!(g[0]["name"], "单路直播");
        assert_eq!(g[0]["channels"][0]["name"], "fx_test");
    }
}
