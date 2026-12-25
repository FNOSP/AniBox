//! TVBox `type: 4`（T4 远程爬虫源，如 drpy-node / hipy-server / 公开 T4 网关）。
//!
//! 标准协议（对齐 CatVod / FongMi / hipy）：
//!   1. 搜索：`GET {api}?wd={keyword}&quick=false&pg=1`（按需附带 `ext`）→ JSON `list[*]`
//!   2. 详情：`GET {api}?ac=detail&ids={vod_id}` → JSON `list[0]` 的 `vod_play_from` + `vod_play_url`
//!   3. 选集解析：`GET {api}?play={id}&flag={flag}` → JSON `{ url, parse, jx, header, ua }`
//!      - `parse == 0` 且返回可播地址 → 直接透传给播放器（带返回的 Referer / UA）；
//!      - `parse == 1`（或返回网页地址）→ 交由 `webrs_resolve` 走 HTTP 正则 + 隐藏 WebView 嗅探。

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::sync::OnceLock;

/// T4 选集引用前缀：把 `(flag, raw_id)` 无损打包进 episode.url，resolve 阶段拆回。
const T4_PLAY_PREFIX: &str = "t4play://";

/// 存入规则 JSON `tvboxConfig` 字段的配置（T4 / XML / drpy 共用可选结构）。
#[derive(Debug, Clone, Deserialize, Serialize, Default)]
#[serde(default)]
pub struct TvboxRuleConfig {
    /// 源类型："xml" | "t4" | "drpy"
    pub kind: String,
    /// 接口地址（XML 接口 / T4 接口 / drpy 引擎 JS 地址）
    pub api: String,
    /// 扩展参数（T4 的 ext 字符串 / drpy 的规则脚本 URL 或内联配置）
    pub ext: String,
    /// 来源 TVBox 配置 URL（用于相对路径补全与溯源）
    #[serde(rename = "configUrl")]
    pub config_url: String,
}

/// T4 播放解析输出。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct T4PlayResult {
    pub url: String,
    pub referer: String,
    pub ua: String,
    /// true 表示目标仍是网页/需二次嗅探；false 表示可直接交给播放器。
    pub needs_parse: bool,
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

/// 打包 T4 选集 `(flag, id)` 为不透明引用串。
pub fn encode_play_ref(flag: &str, id: &str) -> String {
    let enc_flag = urlencoding::encode(flag);
    format!("{T4_PLAY_PREFIX}{enc_flag}/{id}")
}

/// 解包 T4 选集引用串；非 `t4play://` 前缀时视为 `(空 flag, 原串)`。
pub fn decode_play_ref(raw: &str) -> (String, String) {
    if let Some(rest) = raw.strip_prefix(T4_PLAY_PREFIX) {
        if let Some((f, id)) = rest.split_once('/') {
            let flag = urlencoding::decode(f)
                .map(|c| c.into_owned())
                .unwrap_or_else(|_| f.to_string());
            return (flag, id.to_string());
        }
    }
    (String::new(), raw.to_string())
}

/// 组装 T4 请求 URL：保留 `api` 已有 query，不重复追加已存在的 `ext`。
pub fn build_t4_url(api: &str, ext: &str, pairs: &[(&str, &str)]) -> Result<String, String> {
    let mut u = url::Url::parse(api.trim()).map_err(|e| format!("T4 接口地址无效: {e}"))?;
    let has_ext = u.query_pairs().any(|(k, _)| k == "ext");
    {
        let mut q = u.query_pairs_mut();
        for (k, v) in pairs {
            q.append_pair(k, v);
        }
        if !ext.trim().is_empty() && !has_ext {
            q.append_pair("ext", ext.trim());
        }
    }
    Ok(u.to_string())
}

async fn fetch_json(url: &str, ua: &str, referer: &str) -> Result<Value, String> {
    let client = http_client()?;
    let mut rb = client.get(url);
    let eff_ua = if ua.trim().is_empty() {
        "okhttp/3.15"
    } else {
        ua.trim()
    };
    rb = rb.header("user-agent", eff_ua);
    if !referer.trim().is_empty() {
        rb = rb.header("referer", referer.trim());
    }
    let resp = rb.send().await.map_err(|e| format!("T4 请求失败: {e}"))?;
    let status = resp.status();
    let text = resp.text().await.map_err(|e| format!("T4 读取响应失败: {e}"))?;
    if !status.is_success() {
        return Err(format!("T4 接口返回 HTTP {status}"));
    }
    serde_json::from_str(text.trim_start_matches('\u{feff}').trim())
        .map_err(|e| format!("T4 返回的不是 JSON: {e}"))
}

fn val_to_string(v: Option<&Value>) -> String {
    match v {
        Some(Value::String(s)) => s.trim().to_string(),
        Some(Value::Number(n)) => n.to_string(),
        _ => String::new(),
    }
}

/// T4 搜索：返回 `[(vod_name, vod_id)]`。
pub async fn search(
    api: &str,
    ext: &str,
    keyword: &str,
    ua: &str,
    referer: &str,
) -> Result<Vec<(String, String)>, String> {
    let url = build_t4_url(api, ext, &[("wd", keyword), ("quick", "false"), ("pg", "1")])?;
    let v = fetch_json(&url, ua, referer).await?;
    Ok(parse_search_json(&v))
}

pub fn parse_search_json(v: &Value) -> Vec<(String, String)> {
    let mut out = Vec::new();
    let Some(list) = v.get("list").and_then(|x| x.as_array()) else {
        return out;
    };
    for item in list {
        let name = val_to_string(item.get("vod_name"));
        let id = val_to_string(item.get("vod_id"));
        if !name.is_empty() && !id.is_empty() {
            out.push((name, id));
        }
    }
    out
}

/// T4 详情：解析 `vod_play_from` / `vod_play_url`，把每集打包为 `t4play://` 引用。
pub async fn chapters(
    api: &str,
    ext: &str,
    vod_id: &str,
    ua: &str,
    referer: &str,
) -> Result<Value, String> {
    let id = vod_id.trim();
    if id.is_empty() {
        return Err("缺少资源 id".into());
    }
    let url = build_t4_url(api, ext, &[("ac", "detail"), ("ids", id)])?;
    let v = fetch_json(&url, ua, referer).await?;
    parse_chapters_json(&v, id)
}

pub fn parse_chapters_json(v: &Value, vod_id: &str) -> Result<Value, String> {
    let item = v
        .get("list")
        .and_then(|x| x.as_array())
        .and_then(|a| a.first())
        .or_else(|| if v.get("vod_play_url").is_some() { Some(v) } else { None })
        .ok_or_else(|| "T4 详情未返回有效条目".to_string())?;
    let play_from = val_to_string(item.get("vod_play_from"));
    let play_url = val_to_string(item.get("vod_play_url"));
    if play_url.is_empty() {
        return Err("T4 详情缺少 vod_play_url".into());
    }
    let names: Vec<&str> = if play_from.is_empty() {
        Vec::new()
    } else {
        play_from.split("$$$").collect()
    };
    let mut roads: Vec<Value> = Vec::new();
    for (ri, seg) in play_url.split("$$$").enumerate() {
        let rname = names
            .get(ri)
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
            .map(str::to_string)
            .unwrap_or_else(|| format!("线路 {}", ri + 1));
        let mut eps: Vec<Value> = Vec::new();
        for chunk in seg.split('#') {
            let c = chunk.trim();
            if c.is_empty() {
                continue;
            }
            let (ep_name, ep_id) = match c.split_once('$') {
                Some((n, u)) => (n.trim().to_string(), u.trim().to_string()),
                None => (format!("第{}集", eps.len() + 1), c.to_string()),
            };
            if ep_id.is_empty() {
                continue;
            }
            let ep_name = if ep_name.is_empty() {
                format!("第{}集", eps.len() + 1)
            } else {
                ep_name
            };
            eps.push(json!({
                "name": ep_name,
                "url": encode_play_ref(&rname, &ep_id),
            }));
        }
        if !eps.is_empty() {
            roads.push(json!({
                "name": rname,
                "index": roads.len(),
                "episodes": eps,
            }));
        }
    }
    if roads.is_empty() {
        return Err("T4 未解析到可用选集".into());
    }
    Ok(json!({ "roads": roads, "pageUrl": vod_id }))
}

/// T4 播放解析：调用 `{api}?play={id}&flag={flag}` 并提取直链与请求头。
pub async fn resolve_play(
    api: &str,
    ext: &str,
    play_ref: &str,
    default_ua: &str,
    default_referer: &str,
) -> Result<T4PlayResult, String> {
    let (flag, raw_id) = decode_play_ref(play_ref);
    if raw_id.is_empty() {
        return Err("T4 播放参数为空".into());
    }
    let url = build_t4_url(api, ext, &[("play", &raw_id), ("flag", &flag)])?;
    match fetch_json(&url, default_ua, default_referer).await {
        Ok(v) => parse_play_json(&v, &raw_id, default_ua, default_referer),
        Err(err) => {
            // 若远程 play 端点未实现但原始 id 本身就是 http(s) 媒体直链，优雅回退直播
            let low = raw_id.to_ascii_lowercase();
            if (low.starts_with("http://") || low.starts_with("https://"))
                && (low.contains(".m3u8") || low.contains(".mp4") || low.contains(".flv"))
            {
                Ok(T4PlayResult {
                    url: raw_id,
                    referer: default_referer.to_string(),
                    ua: default_ua.to_string(),
                    needs_parse: false,
                })
            } else {
                Err(err)
            }
        }
    }
}

/// 从 T4 `play` 返回 JSON 里提取播放地址、Referer、UA 与是否需要嗅探。
pub fn parse_play_json(
    v: &Value,
    fallback_id: &str,
    default_ua: &str,
    default_referer: &str,
) -> Result<T4PlayResult, String> {
    // 1) 提取 url（兼容字符串与多画质数组 ["超清", "https://...", "高清", "https://..."]）
    let mut url = match v.get("url") {
        Some(Value::String(s)) => s.trim().to_string(),
        Some(Value::Array(arr)) => arr
            .iter()
            .filter_map(|x| x.as_str().map(str::trim))
            .find(|s| s.starts_with("http://") || s.starts_with("https://"))
            .unwrap_or("")
            .to_string(),
        _ => String::new(),
    };
    if url.is_empty() && (fallback_id.starts_with("http://") || fallback_id.starts_with("https://")) {
        url = fallback_id.to_string();
    }
    if url.is_empty() {
        return Err("T4 播放接口未返回有效播放地址".into());
    }

    // 2) 提取 header（兼容 Object 或 JSON 字符串）与顶层 ua 字段
    let mut referer = default_referer.to_string();
    let mut ua = default_ua.to_string();

    if let Some(top_ua) = v.get("ua").and_then(|x| x.as_str()).map(str::trim) {
        if !top_ua.is_empty() {
            ua = top_ua.to_string();
        }
    }
    let header_val: Option<Value> = match v.get("header") {
        Some(Value::Object(m)) => Some(Value::Object(m.clone())),
        Some(Value::String(s)) if !s.trim().is_empty() => serde_json::from_str(s.trim()).ok(),
        _ => None,
    };
    if let Some(Value::Object(map)) = header_val {
        for (k, val) in map {
            let Some(sv) = val.as_str().map(str::trim).filter(|x| !x.is_empty()) else {
                continue;
            };
            let lk = k.to_ascii_lowercase();
            if lk == "referer" || lk == "referrer" {
                referer = sv.to_string();
            } else if lk == "user-agent" {
                ua = sv.to_string();
            }
        }
    }

    // 3) 是否需要二级网页嗅探（parse==1 或 jx==1）
    let parse_flag = match v.get("parse") {
        Some(Value::Number(n)) => n.as_i64().unwrap_or(0) != 0,
        Some(Value::String(s)) => s.trim() == "1" || s.eq_ignore_ascii_case("true"),
        Some(Value::Bool(b)) => *b,
        _ => false,
    };
    let jx_flag = match v.get("jx") {
        Some(Value::Number(n)) => n.as_i64().unwrap_or(0) != 0,
        Some(Value::String(s)) => s.trim() == "1",
        Some(Value::Bool(b)) => *b,
        _ => false,
    };
    let path_only = url.split(['?', '#']).next().unwrap_or(&url).to_ascii_lowercase();
    let looks_direct = path_only.ends_with(".m3u8")
        || path_only.ends_with(".mp4")
        || path_only.ends_with(".flv")
        || path_only.ends_with(".mkv")
        || path_only.ends_with(".ts");
    let needs_parse = (parse_flag || jx_flag) && !looks_direct;

    Ok(T4PlayResult {
        url,
        referer,
        ua,
        needs_parse,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn encodes_and_decodes_play_ref_roundtrip() {
        let r = encode_play_ref("线路/超清#1", "https://ex.com/a?x=1&y=2");
        let (flag, id) = decode_play_ref(&r);
        assert_eq!(flag, "线路/超清#1");
        assert_eq!(id, "https://ex.com/a?x=1&y=2");
    }

    #[test]
    fn builds_t4_url_preserving_existing_ext() {
        let u1 = build_t4_url("https://t4.ex/api/site?ext=abc", "def", &[("wd", "三体")]).unwrap();
        assert!(u1.contains("ext=abc"));
        assert!(!u1.contains("ext=def"));
        let u2 = build_t4_url("https://t4.ex/api/site", "def", &[("wd", "三体")]).unwrap();
        assert!(u2.contains("ext=def"));
    }

    #[test]
    fn parses_t4_play_json_array_url_and_string_header() {
        let v = json!({
            "parse": 0,
            "url": ["原画", "https://cdn.ex/stream.m3u8", "标清", "https://cdn.ex/sd.m3u8"],
            "header": "{\"Referer\":\"https://site.ex/\",\"User-Agent\":\"CustomUA/1.0\"}"
        });
        let r = parse_play_json(&v, "", "DefaultUA", "").unwrap();
        assert_eq!(r.url, "https://cdn.ex/stream.m3u8");
        assert_eq!(r.referer, "https://site.ex/");
        assert_eq!(r.ua, "CustomUA/1.0");
        assert!(!r.needs_parse);
    }

    #[test]
    fn marks_needs_parse_when_parse_is_one_and_not_direct() {
        let v = json!({
            "parse": 1,
            "url": "https://site.ex/watch/123"
        });
        let r = parse_play_json(&v, "", "DefaultUA", "").unwrap();
        assert!(r.needs_parse);
    }

    #[test]
    fn parses_t4_chapters_into_encoded_refs() {
        let v = json!({
            "list": [{
                "vod_play_from": "蓝光$$$备用",
                "vod_play_url": "第1集$id_01#第2集$id_02$$$全集$id_99"
            }]
        });
        let out = parse_chapters_json(&v, "42").unwrap();
        let roads = out["roads"].as_array().unwrap();
        assert_eq!(roads.len(), 2);
        assert_eq!(roads[0]["name"], "蓝光");
        let ep0_url = roads[0]["episodes"][0]["url"].as_str().unwrap();
        assert_eq!(decode_play_ref(ep0_url), ("蓝光".into(), "id_01".into()));
    }
}
