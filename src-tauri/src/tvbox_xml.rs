//! TVBox `type: 0`（苹果CMS XML 采集接口）解析与请求模块。
//!
//! 适用接口：形如 `https://host/api.php/provide/vod/at/xml/` 或其它遵循
//! 苹果CMS XML 规范（`<rss><list><video>...</video></list></rss>`）的采集站。
//!
//! 职责边界：纯 HTTP 请求 + XML 解析，不依赖外部 XML crate（接口结构极其规整，
//! 用可控的标签提取 + CDATA/实体解码即可覆盖全部实际形态，零新增依赖）。

use serde_json::{json, Value};
use std::sync::OnceLock;

/// 解析出的一条播放线路及其选集列表。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct XmlRoad {
    pub name: String,
    pub episodes: Vec<(String, String)>,
}

fn http_client() -> Result<reqwest::Client, String> {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    Ok(CLIENT
        .get_or_init(|| {
            reqwest::Client::builder()
                .danger_accept_invalid_certs(true)
                .connect_timeout(std::time::Duration::from_secs(10))
                .timeout(std::time::Duration::from_secs(20))
                .build()
                .unwrap_or_else(|_| reqwest::Client::new())
        })
        .clone())
}

/// 往基准 API 地址追加 query 参数（保留原有参数）。
fn build_url(api: &str, pairs: &[(&str, &str)]) -> Result<String, String> {
    let mut u = url::Url::parse(api.trim()).map_err(|e| format!("XML 接口地址无效: {e}"))?;
    {
        let mut q = u.query_pairs_mut();
        for (k, v) in pairs {
            q.append_pair(k, v);
        }
    }
    Ok(u.to_string())
}

async fn fetch_xml(url: &str, ua: &str, referer: &str) -> Result<String, String> {
    let client = http_client()?;
    let mut rb = client.get(url);
    if !ua.trim().is_empty() {
        rb = rb.header("user-agent", ua.trim());
    }
    if !referer.trim().is_empty() {
        rb = rb.header("referer", referer.trim());
    }
    let resp = rb.send().await.map_err(|e| format!("XML 请求失败: {e}"))?;
    let status = resp.status();
    let text = resp.text().await.map_err(|e| format!("XML 读取响应失败: {e}"))?;
    if !status.is_success() {
        return Err(format!("XML 接口返回 HTTP {status}"));
    }
    Ok(text)
}

/// 搜索：先查 `ac=list&wd=`，若无结果回退 `ac=videolist&wd=`。
pub async fn search(
    api: &str,
    keyword: &str,
    ua: &str,
    referer: &str,
) -> Result<Vec<(String, String)>, String> {
    let u1 = build_url(api, &[("ac", "list"), ("wd", keyword)])?;
    let body1 = fetch_xml(&u1, ua, referer).await?;
    let items = parse_search_xml(&body1);
    if !items.is_empty() {
        return Ok(items);
    }
    let u2 = build_url(api, &[("ac", "videolist"), ("wd", keyword)])?;
    if let Ok(body2) = fetch_xml(&u2, ua, referer).await {
        let items2 = parse_search_xml(&body2);
        if !items2.is_empty() {
            return Ok(items2);
        }
    }
    Ok(Vec::new())
}

/// 详情选集：先查 `ac=videolist&ids=`，若未命中 `<dl>` 回退 `ac=detail&ids=`。
pub async fn chapters(
    api: &str,
    vod_id: &str,
    ua: &str,
    referer: &str,
) -> Result<Value, String> {
    let id = vod_id.trim();
    if id.is_empty() {
        return Err("缺少资源 id".into());
    }
    let u1 = build_url(api, &[("ac", "videolist"), ("ids", id)])?;
    let body1 = fetch_xml(&u1, ua, referer).await?;
    let mut roads = parse_detail_xml(&body1);
    if roads.is_empty() {
        let u2 = build_url(api, &[("ac", "detail"), ("ids", id)])?;
        if let Ok(body2) = fetch_xml(&u2, ua, referer).await {
            roads = parse_detail_xml(&body2);
        }
    }
    if roads.is_empty() {
        return Err("没解析到播放线路（XML 采集源）".into());
    }
    let out: Vec<Value> = roads
        .into_iter()
        .enumerate()
        .map(|(idx, r)| {
            let eps: Vec<Value> = r
                .episodes
                .into_iter()
                .map(|(n, u)| json!({ "name": n, "url": u }))
                .collect();
            json!({ "name": r.name, "index": idx, "episodes": eps })
        })
        .collect();
    Ok(json!({ "roads": out, "pageUrl": id }))
}

// ───────────────────────── 纯函数 XML 解析 ─────────────────────────

/// 剥离 `<![CDATA[...]]>` 并还原常见 XML 字符实体。
pub fn clean_xml_text(raw: &str) -> String {
    let mut s = raw.trim().to_string();
    if let Some(rest) = s.strip_prefix("<![CDATA[") {
        if let Some(inner) = rest.strip_suffix("]]>") {
            s = inner.to_string();
        }
    } else if s.contains("<![CDATA[") {
        s = s.replace("<![CDATA[", "").replace("]]>", "");
    }
    decode_xml_entities(s.trim())
}

fn decode_xml_entities(s: &str) -> String {
    let mut out = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#39;", "'");
    // 简单处理十进制数字实体 `&#NNN;`
    let mut res = String::with_capacity(out.len());
    let mut rest = out.as_str();
    while let Some(pos) = rest.find("&#") {
        res.push_str(&rest[..pos]);
        let after = &rest[pos + 2..];
        if let Some(semi) = after.find(';') {
            let num = &after[..semi];
            let ch_opt = if let Some(hex) = num.strip_prefix('x').or_else(|| num.strip_prefix('X')) {
                u32::from_str_radix(hex, 16).ok().and_then(char::from_u32)
            } else {
                num.parse::<u32>().ok().and_then(char::from_u32)
            };
            if let Some(ch) = ch_opt {
                res.push(ch);
                rest = &after[semi + 1..];
                continue;
            }
        }
        res.push_str("&#");
        rest = after;
    }
    res.push_str(rest);
    out = res;
    out
}

/// 提取文档里所有 `<tag ...>inner</tag>` 片段（忽略大小写），返回 `(attrs, inner)`。
fn find_tags<'a>(xml: &'a str, tag: &str) -> Vec<(&'a str, &'a str)> {
    let low = xml.to_ascii_lowercase();
    let open_pat = format!("<{}", tag.to_ascii_lowercase());
    let close_pat = format!("</{}>", tag.to_ascii_lowercase());
    let mut out = Vec::new();
    let mut pos = 0usize;
    while let Some(rel) = low[pos..].find(&open_pat) {
        let start = pos + rel;
        let after_name = start + open_pat.len();
        // 避免 `<video>` 匹配 `<videolist>`：标签名后必须是 `>` / `/` / 空白
        let next_b = low.as_bytes().get(after_name).copied().unwrap_or(0);
        if !matches!(next_b, b'>' | b'/' | b' ' | b'\t' | b'\r' | b'\n') {
            pos = after_name;
            continue;
        }
        let Some(gt_rel) = low[after_name..].find('>') else {
            break;
        };
        let gt = after_name + gt_rel;
        // 自闭合标签 `<dd .../>`
        if low.as_bytes().get(gt.saturating_sub(1)) == Some(&b'/') {
            pos = gt + 1;
            continue;
        }
        let attrs = &xml[after_name..gt];
        let body_start = gt + 1;
        let Some(close_rel) = low[body_start..].find(&close_pat) else {
            break;
        };
        let body_end = body_start + close_rel;
        out.push((attrs, &xml[body_start..body_end]));
        pos = body_end + close_pat.len();
    }
    out
}

/// 从标签属性串里取指定属性值（支持双引号与单引号）。
fn tag_attr(attrs: &str, key: &str) -> String {
    let low = attrs.to_ascii_lowercase();
    let k = key.to_ascii_lowercase();
    for quote in ['"', '\''] {
        let pat = format!("{k}={quote}");
        if let Some(i) = low.find(&pat) {
            let start = i + pat.len();
            if let Some(end) = attrs[start..].find(quote) {
                return decode_xml_entities(attrs[start..start + end].trim());
            }
        }
    }
    String::new()
}

/// 解析搜索 XML，返回 `[(vod_name, vod_id)]`。
pub fn parse_search_xml(xml: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    for (_attrs, video_body) in find_tags(xml, "video") {
        let id = find_tags(video_body, "id")
            .into_iter()
            .next()
            .map(|(_, s)| clean_xml_text(s))
            .unwrap_or_default();
        let name = find_tags(video_body, "name")
            .into_iter()
            .next()
            .map(|(_, s)| clean_xml_text(s))
            .unwrap_or_default();
        if !id.is_empty() && !name.is_empty() {
            out.push((name, id));
        }
    }
    out
}

/// 解析详情 XML 中的 `<dd flag="...">` 线路和选集。
pub fn parse_detail_xml(xml: &str) -> Vec<XmlRoad> {
    let mut roads = Vec::new();
    let dds = find_tags(xml, "dd");
    for (attrs, body) in dds {
        let raw_flag = tag_attr(attrs, "flag");
        let name = if raw_flag.is_empty() {
            format!("线路 {}", roads.len() + 1)
        } else {
            raw_flag
        };
        let content = clean_xml_text(body);
        if content.is_empty() {
            continue;
        }
        // 部分站会把多线路塞在单个 <dd> 里用 $$$ 分隔，做一层兜底拆分
        let segments: Vec<&str> = if content.contains("$$$") {
            content.split("$$$").collect()
        } else {
            vec![content.as_str()]
        };
        for (si, seg) in segments.into_iter().enumerate() {
            let mut eps = Vec::new();
            for chunk in seg.split('#') {
                let c = chunk.trim();
                if c.is_empty() {
                    continue;
                }
                let (ep_name, ep_url) = match c.split_once('$') {
                    Some((n, u)) => (n.trim().to_string(), u.trim().to_string()),
                    None => (format!("第{}集", eps.len() + 1), c.to_string()),
                };
                if ep_url.is_empty() {
                    continue;
                }
                let ep_name = if ep_name.is_empty() {
                    format!("第{}集", eps.len() + 1)
                } else {
                    ep_name
                };
                eps.push((ep_name, ep_url));
            }
            if !eps.is_empty() {
                let road_name = if si == 0 {
                    name.clone()
                } else {
                    format!("{name}-{}", si + 1)
                };
                roads.push(XmlRoad {
                    name: road_name,
                    episodes: eps,
                });
            }
        }
    }
    roads
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_search_xml_with_cdata_and_entities() {
        let xml = r#"<?xml version="1.0" encoding="utf-8"?>
        <rss version="5.1">
          <list page="1" pagecount="1">
            <video>
              <id>12345</id>
              <name><![CDATA[葬送的芙莉莲 &amp; 特别篇]]></name>
            </video>
            <video>
              <id>67890</id>
              <name>进击的巨人</name>
            </video>
          </list>
        </rss>"#;
        let res = parse_search_xml(xml);
        assert_eq!(res.len(), 2);
        assert_eq!(res[0], ("葬送的芙莉莲 & 特别篇".to_string(), "12345".to_string()));
        assert_eq!(res[1], ("进击的巨人".to_string(), "67890".to_string()));
    }

    #[test]
    fn parses_detail_xml_multiple_dd_roads() {
        let xml = r#"<rss><list><video>
          <id>123</id>
          <dl>
            <dd flag="bfzym3u8"><![CDATA[第01集$https://a.com/1.m3u8#第02集$https://a.com/2.m3u8]]></dd>
            <dd flag='yun'>正片$https://b.com/play.html</dd>
          </dl>
        </video></list></rss>"#;
        let roads = parse_detail_xml(xml);
        assert_eq!(roads.len(), 2);
        assert_eq!(roads[0].name, "bfzym3u8");
        assert_eq!(roads[0].episodes.len(), 2);
        assert_eq!(roads[0].episodes[0], ("第01集".into(), "https://a.com/1.m3u8".into()));
        assert_eq!(roads[1].name, "yun");
        assert_eq!(roads[1].episodes[0], ("正片".into(), "https://b.com/play.html".into()));
    }

    #[test]
    fn handles_bare_episode_url_without_dollar() {
        let xml = r#"<dl><dd flag="直链">https://a.com/live.m3u8</dd></dl>"#;
        let roads = parse_detail_xml(xml);
        assert_eq!(roads.len(), 1);
        assert_eq!(roads[0].episodes[0], ("第1集".into(), "https://a.com/live.m3u8".into()));
    }
}
