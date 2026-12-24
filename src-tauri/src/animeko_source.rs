//! Animeko 数据源订阅协议与执行引擎（桌面端 Rust）：
//! - 兼容 `SubscriptionUpdateData`（`schemaVersion: 2` 及旧版 `exportedMediaSourceDataList.mediaSources`）；
//! - 支持 `web-selector`（CSS Selector + 正则：3 种 subjectFormat、2 种 channelFormat，纯 HTTP 优先 + 回落 webrs 隐藏 WebView 嗅探）；
//! - 支持 `json-api`（三阶段请求模板 + 轻量 JSONPath + 起播前延迟签发直链，API 请求头与视频 CDN 请求头严格隔离）。

use regex::Regex;
use scraper::{ElementRef, Html, Selector};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::HashSet;
use std::sync::OnceLock;
use std::time::Duration;

const DEFAULT_UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
const DEFAULT_MATCH_VIDEO_REGEX: &str = r"(?i)(^https?://.+(\.mp4|\.mkv|m3u8).*(\?.+)?)|(akamaized)|(bilivideo\.com)";

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(default)]
pub struct AnimekoRuleConfig {
    /// `"web-selector"` | `"json-api"`
    #[serde(rename = "factoryId")]
    pub factory_id: String,
    /// Animeko 源的完整 `arguments` 对象
    pub arguments: Value,
    #[serde(rename = "configUrl")]
    pub config_url: String,
}

#[derive(Debug, Clone)]
pub struct ExtractedAnimekoSource {
    pub name: String,
    pub factory_id: String,
    pub api: String,
    pub referer: String,
    pub tier: i64,
    pub rule_json: Value,
}

#[derive(Debug, Clone)]
pub struct AnimekoResolvedPlay {
    pub url: String,
    pub referer: String,
    pub ua: String,
    pub needs_parse: bool,
}

fn http_client() -> Result<&'static reqwest::Client, String> {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    Ok(CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .danger_accept_invalid_certs(true)
            .connect_timeout(Duration::from_secs(10))
            .timeout(Duration::from_secs(20))
            .build()
            .unwrap_or_default()
    }))
}

pub fn is_animeko_subscription(cfg: &Value) -> bool {
    let has_sites = cfg.get("sites").and_then(|v| v.as_array()).is_some();
    if has_sites {
        return false;
    }
    media_sources_array(cfg).is_some()
}

fn media_sources_array(cfg: &Value) -> Option<&Vec<Value>> {
    cfg.get("mediaSources")
        .and_then(|v| v.as_array())
        .or_else(|| {
            cfg.get("exportedMediaSourceDataList")
                .and_then(|v| v.get("mediaSources"))
                .and_then(|v| v.as_array())
        })
}

pub fn extract_subscription_sources(
    cfg: &Value,
    config_url: &str,
) -> (Vec<ExtractedAnimekoSource>, usize) {
    let Some(arr) = media_sources_array(cfg) else {
        return (Vec::new(), 0);
    };

    let mut out = Vec::new();
    let mut seen_names = HashSet::new();
    let mut skipped = 0usize;

    for item in arr {
        let factory_id = item
            .get("factoryId")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .to_ascii_lowercase();
        let Some(args) = item.get("arguments").filter(|v| v.is_object()) else {
            skipped += 1;
            continue;
        };
        let Some(search_cfg) = args.get("searchConfig").filter(|v| v.is_object()) else {
            skipped += 1;
            continue;
        };

        let raw_name = args
            .get("name")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim();
        let tier = args.get("tier").and_then(|v| v.as_i64()).unwrap_or(2);

        match factory_id.as_str() {
            "web-selector" => {
                let search_url = str_at(search_cfg, "searchUrl");
                if search_url.is_empty() {
                    skipped += 1;
                    continue;
                }
                let base_url = resolve_base_url(&str_at(search_cfg, "rawBaseUrl"), &search_url);
                let referer = search_cfg
                    .get("matchVideo")
                    .and_then(|v| v.get("addHeadersToVideo"))
                    .and_then(|v| v.get("referer"))
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .trim()
                    .to_string();
                let ua = resolve_selector_ua(search_cfg);
                let name = if raw_name.is_empty() {
                    host_of(&base_url)
                } else {
                    raw_name.to_string()
                };
                if !seen_names.insert(name.clone()) {
                    continue;
                }
                let rule_json = json!({
                    "name": name,
                    "version": "2.0.0",
                    "baseURL": base_url,
                    "referer": referer,
                    "userAgent": ua,
                    "searchMode": "animeko-selector",
                    "chapterMode": "animeko-selector",
                    "animekoConfig": {
                        "factoryId": "web-selector",
                        "arguments": args,
                        "configUrl": config_url,
                    }
                });
                out.push(ExtractedAnimekoSource {
                    name,
                    factory_id,
                    api: search_url,
                    referer,
                    tier,
                    rule_json,
                });
            }
            "json-api" => {
                let base_url = str_at(search_cfg, "baseUrl");
                let req_url = search_cfg
                    .get("search")
                    .and_then(|v| v.get("request"))
                    .and_then(|v| v.get("url"))
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .trim();
                let entry_url = resolve_abs_url(&base_url, req_url);
                if entry_url.is_empty() {
                    skipped += 1;
                    continue;
                }
                let ua = str_at(search_cfg, "userAgent");
                let name = if raw_name.is_empty() {
                    host_of(&entry_url)
                } else {
                    raw_name.to_string()
                };
                if !seen_names.insert(name.clone()) {
                    continue;
                }
                let rule_json = json!({
                    "name": name,
                    "version": "1.0.0",
                    "baseURL": if base_url.is_empty() { resolve_base_url("", &entry_url) } else { base_url },
                    "userAgent": ua,
                    "searchMode": "animeko-jsonapi",
                    "chapterMode": "animeko-jsonapi",
                    "animekoConfig": {
                        "factoryId": "json-api",
                        "arguments": args,
                        "configUrl": config_url,
                    }
                });
                out.push(ExtractedAnimekoSource {
                    name,
                    factory_id,
                    api: entry_url,
                    referer: String::new(),
                    tier,
                    rule_json,
                });
            }
            _ => skipped += 1,
        }
    }

    out.sort_by_key(|s| s.tier);
    (out, skipped)
}

// ───────────────────────── 统一搜索 / 选集 / 播放入口 ─────────────────────────

pub async fn search(cfg: &AnimekoRuleConfig, keyword: &str) -> Result<Vec<(String, String)>, String> {
    match cfg.factory_id.as_str() {
        "web-selector" => selector_search(&cfg.arguments, keyword).await,
        "json-api" => jsonapi_search(&cfg.arguments, keyword).await,
        other => Err(format!("不支持的 Animeko 数据源类型：{other}")),
    }
}

pub async fn chapters(cfg: &AnimekoRuleConfig, url_or_id: &str) -> Result<Value, String> {
    match cfg.factory_id.as_str() {
        "web-selector" => selector_chapters(&cfg.arguments, url_or_id).await,
        "json-api" => jsonapi_chapters(&cfg.arguments, url_or_id).await,
        other => Err(format!("不支持的 Animeko 数据源类型：{other}")),
    }
}

pub async fn resolve_play(
    cfg: &AnimekoRuleConfig,
    episode_url_or_token: &str,
) -> Result<AnimekoResolvedPlay, String> {
    match cfg.factory_id.as_str() {
        "web-selector" => selector_resolve_play(&cfg.arguments, episode_url_or_token).await,
        "json-api" => jsonapi_resolve_play(&cfg.arguments, episode_url_or_token).await,
        other => Err(format!("不支持的 Animeko 数据源类型：{other}")),
    }
}

// ───────────────────────── web-selector 实现 ─────────────────────────

async fn selector_search(args: &Value, keyword: &str) -> Result<Vec<(String, String)>, String> {
    let sc = args.get("searchConfig").ok_or("缺少 searchConfig")?;
    let search_url = build_search_url(&str_at(sc, "searchUrl"), keyword);
    if search_url.is_empty() {
        return Err("缺少 searchUrl".into());
    }
    let base_url = resolve_base_url(&str_at(sc, "rawBaseUrl"), &search_url);
    let ua = resolve_selector_ua(sc);
    let body = http_get(&search_url, &ua, &base_url).await?;

    let fmt = str_at(sc, "subjectFormatId");
    let mut out: Vec<(String, String)> = Vec::new();
    let mut seen = HashSet::new();

    match fmt.as_str() {
        "json-path-indexed" => {
            let sub = sc
                .get("selectorSubjectFormatJsonPathIndexed")
                .unwrap_or(&Value::Null);
            let root: Value =
                serde_json::from_str(body.trim()).map_err(|e| format!("搜索 JSON 解析失败: {e}"))?;
            let names_expr = str_or(sub, "selectNames", "$[*]['title','name']");
            let links_expr = str_or(sub, "selectLinks", "$[*]['url','link']");
            let tmpl = str_at(sub, "linkTemplate");
            let names = jsonpath_strings(&root, &names_expr);
            let links = jsonpath_strings(&root, &links_expr);
            for (n, l) in names.into_iter().zip(links.into_iter()) {
                let u = apply_link_template(&l, &base_url, &tmpl);
                if !n.is_empty() && !u.is_empty() && seen.insert(u.clone()) {
                    out.push((n, u));
                }
            }
        }
        "indexed" => {
            let sub = sc
                .get("selectorSubjectFormatIndexed")
                .unwrap_or(&Value::Null);
            let doc = Html::parse_document(&body);
            let names_sel = Selector::parse(&str_or(
                sub,
                "selectNames",
                ".search-box .thumb-content > .thumb-txt",
            ))
            .map_err(|e| format!("selectNames 选择器无效: {e:?}"))?;
            let links_sel = Selector::parse(&str_or(
                sub,
                "selectLinks",
                ".search-box .thumb-menu > a",
            ))
            .map_err(|e| format!("selectLinks 选择器无效: {e:?}"))?;
            let tmpl = str_at(sub, "linkTemplate");
            let names: Vec<String> = doc
                .select(&names_sel)
                .map(|el| collect_text(el))
                .filter(|s| !s.is_empty())
                .collect();
            let links: Vec<String> = doc
                .select(&links_sel)
                .filter_map(|el| el.value().attr("href").map(|s| s.trim().to_string()))
                .filter(|s| !s.is_empty())
                .collect();
            for (n, l) in names.into_iter().zip(links.into_iter()) {
                let u = apply_link_template(&l, &base_url, &tmpl);
                if !u.is_empty() && seen.insert(u.clone()) {
                    out.push((n, u));
                }
            }
        }
        _ => {
            let sub = sc.get("selectorSubjectFormatA").unwrap_or(&Value::Null);
            let doc = Html::parse_document(&body);
            let list_sel = Selector::parse(&str_or(sub, "selectLists", "div.video-info-header > a"))
                .map_err(|e| format!("selectLists 选择器无效: {e:?}"))?;
            let tmpl = str_at(sub, "linkTemplate");
            for a in doc.select(&list_sel) {
                let title_attr = a.value().attr("title").unwrap_or("").trim().to_string();
                let name = if title_attr.is_empty() {
                    collect_text(a)
                } else {
                    title_attr
                };
                let href = a.value().attr("href").unwrap_or("").trim();
                let u = apply_link_template(href, &base_url, &tmpl);
                if !name.is_empty() && !u.is_empty() && seen.insert(u.clone()) {
                    out.push((name, u));
                }
            }
        }
    }

    out.truncate(20);
    Ok(out)
}

async fn selector_chapters(args: &Value, subject_url: &str) -> Result<Value, String> {
    let sc = args.get("searchConfig").ok_or("缺少 searchConfig")?;
    let base_url = resolve_base_url(&str_at(sc, "rawBaseUrl"), subject_url);
    let ua = resolve_selector_ua(sc);
    let html = http_get(subject_url, &ua, &base_url).await?;
    let doc = Html::parse_document(&html);
    let fmt = str_at(sc, "channelFormatId");
    let source_name = str_or(args, "name", "默认线路");

    let mut roads: Vec<Value> = Vec::new();
    if fmt == "index-grouped" {
        let ch_cfg = sc
            .get("selectorChannelFormatFlattened")
            .unwrap_or(&Value::Null);
        let ch_name_sel = Selector::parse(&str_or(
            ch_cfg,
            "selectChannelNames",
            ".anthology-tab > .swiper-wrapper a",
        ))
        .map_err(|e| format!("selectChannelNames 无效: {e:?}"))?;
        let ch_re = {
            let raw = str_at(ch_cfg, "matchChannelName");
            if raw.is_empty() {
                None
            } else {
                Regex::new(&raw).ok()
            }
        };
        let list_sel = Selector::parse(&str_or(ch_cfg, "selectEpisodeLists", ".anthology-list-box"))
            .map_err(|e| format!("selectEpisodeLists 无效: {e:?}"))?;
        let ep_sel = Selector::parse(&str_or(ch_cfg, "selectEpisodesFromList", "a"))
            .map_err(|e| format!("selectEpisodesFromList 无效: {e:?}"))?;
        let ep_link_sel = {
            let raw = str_at(ch_cfg, "selectEpisodeLinksFromList");
            if raw.is_empty() {
                None
            } else {
                Selector::parse(&raw).ok()
            }
        };

        let ch_names: Vec<String> = doc
            .select(&ch_name_sel)
            .map(|el| collect_text(el))
            .filter(|s| !s.is_empty())
            .map(|s| extract_channel_name(&s, ch_re.as_ref()))
            .collect();

        for (idx, container) in doc.select(&list_sel).enumerate() {
            let eps = extract_episodes_from_ref(container, &ep_sel, ep_link_sel.as_ref(), &base_url);
            if !eps.is_empty() {
                let ch_name = ch_names
                    .get(idx)
                    .cloned()
                    .filter(|s| !s.is_empty())
                    .unwrap_or_else(|| format!("线路 {}", idx + 1));
                roads.push(json!({ "name": ch_name, "episodes": eps }));
            }
        }
    } else {
        let no_ch = sc
            .get("selectorChannelFormatNoChannel")
            .unwrap_or(&Value::Null);
        let ep_sel_str = str_at(no_ch, "selectEpisodes");
        let ep_sel_str = if ep_sel_str.is_empty() {
            str_or(no_ch, "selectEpisodesFromList", "a")
        } else {
            ep_sel_str
        };
        let ep_sel =
            Selector::parse(&ep_sel_str).map_err(|e| format!("selectEpisodes 无效: {e:?}"))?;
        let ep_link_sel = {
            let raw = str_at(no_ch, "selectEpisodeLinks");
            if raw.is_empty() {
                None
            } else {
                Selector::parse(&raw).ok()
            }
        };
        let eps = extract_episodes_from_ref(
            doc.root_element(),
            &ep_sel,
            ep_link_sel.as_ref(),
            &base_url,
        );
        if !eps.is_empty() {
            roads.push(json!({ "name": source_name, "episodes": eps }));
        }
    }

    if roads.is_empty() {
        return Err("未解析到可用剧集列表".into());
    }
    Ok(json!({ "roads": roads }))
}

async fn selector_resolve_play(
    args: &Value,
    episode_url: &str,
) -> Result<AnimekoResolvedPlay, String> {
    let sc = args.get("searchConfig").ok_or("缺少 searchConfig")?;
    let mv = sc.get("matchVideo").unwrap_or(&Value::Null);
    let vh = mv.get("addHeadersToVideo").unwrap_or(&Value::Null);
    let ua = resolve_selector_ua(sc);
    let referer = str_at(vh, "referer");
    let out_referer = if referer.is_empty() {
        episode_url.to_string()
    } else {
        referer
    };
    let re_str = str_or(mv, "matchVideoUrl", DEFAULT_MATCH_VIDEO_REGEX);
    let video_re = Regex::new(&re_str)
        .or_else(|_| Regex::new(DEFAULT_MATCH_VIDEO_REGEX))
        .unwrap();

    if video_re.is_match(episode_url) {
        return Ok(AnimekoResolvedPlay {
            url: episode_url.to_string(),
            referer: out_referer,
            ua,
            needs_parse: false,
        });
    }

    // 1) 纯 HTTP 源码直提（多数站点直接写出 m3u8/mp4）
    if let Ok(html) = http_get(episode_url, &ua, &out_referer).await {
        if let Some(direct) = extract_direct_video_from_html(&html, &video_re) {
            return Ok(AnimekoResolvedPlay {
                url: direct,
                referer: out_referer,
                ua,
                needs_parse: false,
            });
        }
    }

    // 2) 未直提成功，交回 webrs.rs 现有隐藏 WebView 嗅探器（SNIFFER_LABEL）
    Ok(AnimekoResolvedPlay {
        url: episode_url.to_string(),
        referer: out_referer,
        ua,
        needs_parse: true,
    })
}

// ───────────────────────── json-api 实现 ─────────────────────────

async fn jsonapi_search(args: &Value, keyword: &str) -> Result<Vec<(String, String)>, String> {
    let sc = args.get("searchConfig").ok_or("缺少 searchConfig")?;
    let stage = sc.get("search").unwrap_or(&Value::Null);
    let page_size = stage
        .get("pageSize")
        .and_then(|v| v.as_i64())
        .unwrap_or(20)
        .to_string();
    let vars = [
        ("keyword", keyword),
        ("page", "1"),
        ("pageSize", page_size.as_str()),
    ];
    let root = execute_jsonapi_stage(sc, stage.get("request").unwrap_or(&Value::Null), &vars).await?;
    let items_expr = str_or(stage, "selectItems", "$[*]");
    let name_expr = str_or(stage, "selectName", "$.title");
    let id_expr = str_or(stage, "selectId", "$.id");

    let mut out = Vec::new();
    let mut seen = HashSet::new();
    for el in jsonpath_elements(&root, &items_expr) {
        let name = jsonpath_first_string(el, &name_expr);
        let id = jsonpath_first_string(el, &id_expr);
        if !name.is_empty() && !id.is_empty() && seen.insert(id.clone()) {
            out.push((name, id));
        }
    }
    out.truncate(20);
    Ok(out)
}

async fn jsonapi_chapters(args: &Value, subject_id: &str) -> Result<Value, String> {
    let sc = args.get("searchConfig").ok_or("缺少 searchConfig")?;
    let stage = sc.get("subject").unwrap_or(&Value::Null);
    let vars = [("id", subject_id)];
    let root = execute_jsonapi_stage(sc, stage.get("request").unwrap_or(&Value::Null), &vars).await?;

    let ep_cfg = stage.get("episodes").unwrap_or(&Value::Null);
    let ep_items = str_or(ep_cfg, "selectItems", "$.episodes[*]");
    let ep_name = str_or(ep_cfg, "selectName", "$.name");
    let ep_id = str_or(ep_cfg, "selectId", "$.id");
    let ep_video = str_at(ep_cfg, "selectVideoUrl");
    let ch_mode = str_at(stage, "channelFormat");
    let source_name = str_or(args, "name", "默认线路");

    let mut roads = Vec::new();
    if ch_mode == "grouped" {
        let grp = stage.get("groupedChannels").unwrap_or(&Value::Null);
        let ch_expr = str_or(grp, "selectChannels", "$[*]");
        let ch_name_expr = str_or(grp, "selectChannelName", "$.name");
        for (idx, ch_el) in jsonpath_elements(&root, &ch_expr).into_iter().enumerate() {
            let ch_name = {
                let n = jsonpath_first_string(ch_el, &ch_name_expr);
                if n.is_empty() {
                    format!("线路 {}", idx + 1)
                } else {
                    n
                }
            };
            let eps = extract_jsonapi_episodes(
                ch_el,
                &ep_items,
                &ep_name,
                &ep_id,
                &ep_video,
                subject_id,
                &ch_name,
            );
            if !eps.is_empty() {
                roads.push(json!({ "name": ch_name, "episodes": eps }));
            }
        }
    } else if ch_mode == "declared" {
        let decl_lines: Vec<(String, String)> = stage
            .get("declaredChannels")
            .and_then(|v| v.get("channels"))
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .lines()
            .filter_map(|line| {
                let t = line.trim();
                if t.is_empty() {
                    return None;
                }
                if let Some((a, b)) = t.split_once('=') {
                    Some((a.trim().to_string(), b.trim().to_string()))
                } else {
                    Some((t.to_string(), t.to_string()))
                }
            })
            .collect();
        if decl_lines.is_empty() {
            let eps =
                extract_jsonapi_episodes(&root, &ep_items, &ep_name, &ep_id, &ep_video, subject_id, "");
            if !eps.is_empty() {
                roads.push(json!({ "name": source_name, "episodes": eps }));
            }
        } else {
            for (ch_name, ch_key) in decl_lines {
                let eps = extract_jsonapi_episodes(
                    &root, &ep_items, &ep_name, &ep_id, &ep_video, subject_id, &ch_key,
                );
                if !eps.is_empty() {
                    roads.push(json!({ "name": ch_name, "episodes": eps }));
                }
            }
        }
    } else {
        let eps =
            extract_jsonapi_episodes(&root, &ep_items, &ep_name, &ep_id, &ep_video, subject_id, "");
        if !eps.is_empty() {
            roads.push(json!({ "name": source_name, "episodes": eps }));
        }
    }

    if roads.is_empty() {
        return Err("未解析到可用剧集列表".into());
    }
    Ok(json!({ "roads": roads }))
}

async fn jsonapi_resolve_play(
    args: &Value,
    token: &str,
) -> Result<AnimekoResolvedPlay, String> {
    let sc = args.get("searchConfig").ok_or("缺少 searchConfig")?;
    let play_stage = sc.get("play").unwrap_or(&Value::Null);
    let ua = str_or(sc, "userAgent", DEFAULT_UA);
    let referer = str_at(play_stage, "referer");

    if let Some(direct) = token.strip_prefix("direct:") {
        return Ok(AnimekoResolvedPlay {
            url: direct.to_string(),
            referer,
            ua,
            needs_parse: false,
        });
    }

    let (subject_id, ep_id, ch_key) = decode_episode_token(token);
    let req = play_stage.get("request").unwrap_or(&Value::Null);
    if str_at(req, "url").is_empty() {
        return Err("该 JSON API 源未配置播放签发接口".into());
    }
    let vars = [
        ("id", ep_id.as_str()),
        ("episodeId", ep_id.as_str()),
        ("subjectId", subject_id.as_str()),
    ];
    let root = execute_jsonapi_stage(sc, req, &vars).await?;
    let url_expr = str_or(play_stage, "selectVideoUrl", "$.url");
    let cand_expr = str_at(play_stage, "selectCandidates");
    let cand_ch_expr = str_at(play_stage, "selectCandidateChannel");

    let resolved = if !cand_expr.is_empty() {
        let cands = jsonpath_elements(&root, &cand_expr);
        let picked = if !ch_key.is_empty() && !cand_ch_expr.is_empty() {
            cands
                .iter()
                .copied()
                .find(|el| jsonpath_first_string(el, &cand_ch_expr).eq_ignore_ascii_case(&ch_key))
                .or_else(|| cands.first().copied())
        } else {
            cands.first().copied()
        };
        picked
            .map(|el| jsonpath_first_string(el, &url_expr))
            .unwrap_or_default()
    } else {
        jsonpath_first_string(&root, &url_expr)
    };

    if resolved.is_empty() {
        return Err("接口未返回有效视频播放地址".into());
    }
    Ok(AnimekoResolvedPlay {
        url: resolved,
        referer,
        ua,
        needs_parse: false,
    })
}

// ───────────────────────── 公共工具 ─────────────────────────

async fn http_get(url: &str, ua: &str, referer: &str) -> Result<String, String> {
    let mut req = http_client()?.get(url).header("User-Agent", ua);
    if !referer.is_empty() {
        req = req.header("Referer", referer);
    }
    let resp = req.send().await.map_err(|e| format!("请求失败: {e}"))?;
    let status = resp.status();
    let text = resp.text().await.map_err(|e| format!("读取响应失败: {e}"))?;
    if !status.is_success() {
        return Err(format!("HTTP {}: {}", status.as_u16(), text.chars().take(120).collect::<String>()));
    }
    Ok(text)
}

async fn execute_jsonapi_stage(
    sc: &Value,
    req_cfg: &Value,
    vars: &[(&str, &str)],
) -> Result<Value, String> {
    let base_url = str_at(sc, "baseUrl");
    let raw_url = substitute_template(&str_at(req_cfg, "url"), vars, true, false);
    let full_url = resolve_abs_url(&base_url, &raw_url);
    if full_url.is_empty() {
        return Err("JSON API 请求地址为空".into());
    }
    let method = str_or(req_cfg, "method", "GET").to_ascii_uppercase();
    let ua = str_or(sc, "userAgent", DEFAULT_UA);
    let client = http_client()?;
    let mut rb = if method == "POST" {
        client.post(&full_url)
    } else {
        client.get(&full_url)
    };
    rb = rb.header("User-Agent", ua);

    for (k, v) in parse_header_lines(&str_at(sc, "headers")) {
        rb = rb.header(k, v);
    }
    for (k, v) in parse_header_lines(&str_at(req_cfg, "headers")) {
        rb = rb.header(k, substitute_template(&v, vars, false, false));
    }
    if method == "POST" {
        let body = substitute_template(&str_at(req_cfg, "body"), vars, false, true);
        rb = rb
            .header("Content-Type", "application/json; charset=utf-8")
            .body(body);
    }
    let resp = rb.send().await.map_err(|e| format!("API 请求失败: {e}"))?;
    let status = resp.status();
    let text = resp.text().await.map_err(|e| format!("读取 API 响应失败: {e}"))?;
    if !status.is_success() {
        return Err(format!("HTTP {}: {}", status.as_u16(), text.chars().take(120).collect::<String>()));
    }
    serde_json::from_str(text.trim()).map_err(|e| format!("API 响应不是合法 JSON: {e}"))
}

fn extract_jsonapi_episodes(
    root: &Value,
    items_expr: &str,
    name_expr: &str,
    id_expr: &str,
    video_expr: &str,
    subject_id: &str,
    ch_key: &str,
) -> Vec<Value> {
    let mut eps = Vec::new();
    for (idx, el) in jsonpath_elements(root, items_expr).into_iter().enumerate() {
        let name = {
            let n = jsonpath_first_string(el, name_expr);
            if n.is_empty() {
                format!("第 {} 集", idx + 1)
            } else {
                n
            }
        };
        if !video_expr.is_empty() {
            let direct = jsonpath_first_string(el, video_expr);
            if direct.starts_with("http://") || direct.starts_with("https://") {
                eps.push(json!({ "name": name, "url": format!("direct:{direct}") }));
                continue;
            }
        }
        let ep_id = jsonpath_first_string(el, id_expr);
        if !ep_id.is_empty() {
            eps.push(json!({
                "name": name,
                "url": format!("aniapi|{subject_id}|{ep_id}|{ch_key}")
            }));
        }
    }
    eps
}

fn decode_episode_token(token: &str) -> (String, String, String) {
    if let Some(rest) = token.strip_prefix("aniapi|") {
        let mut parts = rest.splitn(3, '|');
        let s = parts.next().unwrap_or("").to_string();
        let e = parts.next().unwrap_or("").to_string();
        let c = parts.next().unwrap_or("").to_string();
        (s, e, c)
    } else {
        (String::new(), token.to_string(), String::new())
    }
}

fn extract_episodes_from_ref(
    root: ElementRef<'_>,
    ep_sel: &Selector,
    ep_link_sel: Option<&Selector>,
    base_url: &str,
) -> Vec<Value> {
    let mut out = Vec::new();
    if let Some(link_sel) = ep_link_sel {
        for (n_el, l_el) in root.select(ep_sel).zip(root.select(link_sel)) {
            let name = collect_text(n_el);
            let href = l_el.value().attr("href").unwrap_or("").trim();
            let abs = resolve_abs_url(base_url, href);
            if !name.is_empty() && !abs.is_empty() {
                out.push(json!({ "name": name, "url": abs }));
            }
        }
    } else {
        let a_sel = Selector::parse("a").unwrap();
        for el in root.select(ep_sel) {
            let name = collect_text(el);
            let href = el
                .value()
                .attr("href")
                .or_else(|| el.select(&a_sel).next().and_then(|a| a.value().attr("href")))
                .unwrap_or("")
                .trim();
            let abs = resolve_abs_url(base_url, href);
            if !name.is_empty() && !abs.is_empty() {
                out.push(json!({ "name": name, "url": abs }));
            }
        }
    }
    out
}

fn extract_channel_name(raw: &str, re: Option<&Regex>) -> String {
    let Some(re) = re else {
        return raw.to_string();
    };
    let Some(caps) = re.captures(raw) else {
        return raw.to_string();
    };
    if let Some(m) = caps.name("ch") {
        let s = m.as_str().trim();
        if !s.is_empty() {
            return s.to_string();
        }
    }
    if let Some(m) = caps.get(1) {
        let s = m.as_str().trim();
        if !s.is_empty() {
            return s.to_string();
        }
    }
    raw.to_string()
}

fn extract_direct_video_from_html(html: &str, video_re: &Regex) -> Option<String> {
    let unescaped = html.replace("\\/", "/");
    let finder = Regex::new(r#"https?://[^\s"'<>\\]+"#).ok()?;
    for m in finder.find_iter(&unescaped) {
        let cand = m.as_str().trim_end_matches([',', ';', ')', ']']);
        let low = cand.to_ascii_lowercase();
        if low.ends_with(".js")
            || low.ends_with(".css")
            || low.ends_with(".png")
            || low.ends_with(".jpg")
            || low.ends_with(".jpeg")
            || low.ends_with(".webp")
        {
            continue;
        }
        if video_re.is_match(cand) {
            return Some(cand.to_string());
        }
    }
    None
}

fn collect_text(el: ElementRef<'_>) -> String {
    el.text().collect::<Vec<_>>().join(" ").split_whitespace().collect::<Vec<_>>().join(" ")
}

fn build_search_url(tmpl: &str, keyword: &str) -> String {
    let enc = urlencoding::encode(keyword);
    tmpl.replace("{keyword}", &enc)
        .replace("@keyword", &enc)
        .replace("%s", &enc)
}

fn substitute_template(
    tmpl: &str,
    vars: &[(&str, &str)],
    url_encode: bool,
    json_escape: bool,
) -> String {
    let mut out = tmpl.to_string();
    for (k, v) in vars {
        let rep = if url_encode {
            urlencoding::encode(v).into_owned()
        } else if json_escape {
            v.replace('\\', "\\\\")
                .replace('"', "\\\"")
                .replace('\n', "\\n")
        } else {
            (*v).to_string()
        };
        out = out.replace(&format!("{{{k}}}"), &rep);
    }
    out
}

fn parse_header_lines(raw: &str) -> Vec<(String, String)> {
    raw.lines()
        .filter_map(|line| {
            let (k, v) = line.split_once(':')?;
            let k = k.trim();
            let v = v.trim();
            if k.is_empty() {
                None
            } else {
                Some((k.to_string(), v.to_string()))
            }
        })
        .collect()
}

fn resolve_selector_ua(sc: &Value) -> String {
    let top = str_at(sc, "userAgent");
    if !top.is_empty() {
        return top;
    }
    let video_ua = sc
        .get("matchVideo")
        .and_then(|v| v.get("addHeadersToVideo"))
        .and_then(|v| v.get("userAgent"))
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim();
    if video_ua.is_empty() {
        DEFAULT_UA.to_string()
    } else {
        video_ua.to_string()
    }
}

fn resolve_base_url(raw_base: &str, fallback: &str) -> String {
    if !raw_base.trim().is_empty() {
        return raw_base.trim().trim_end_matches('/').to_string();
    }
    url::Url::parse(fallback)
        .map(|u| u.origin().ascii_serialization())
        .unwrap_or_else(|_| fallback.trim_end_matches('/').to_string())
}

fn apply_link_template(href: &str, base_url: &str, tmpl: &str) -> String {
    if href.trim().is_empty() {
        return String::new();
    }
    let raw = if tmpl.trim().is_empty() {
        href.to_string()
    } else {
        tmpl.replace("{value}", href.trim())
    };
    resolve_abs_url(base_url, &raw)
}

fn resolve_abs_url(base_url: &str, raw: &str) -> String {
    let s = raw.trim();
    if s.is_empty() {
        return String::new();
    }
    if s.starts_with("http://") || s.starts_with("https://") {
        return s.to_string();
    }
    if s.starts_with("//") {
        return format!("https:{s}");
    }
    if let Ok(base) = url::Url::parse(&format!("{}/", base_url.trim_end_matches('/'))) {
        if let Ok(joined) = base.join(s) {
            return joined.to_string();
        }
    }
    format!("{}/{}", base_url.trim_end_matches('/'), s.trim_start_matches('/'))
}

fn host_of(raw_url: &str) -> String {
    url::Url::parse(raw_url)
        .ok()
        .and_then(|u| u.host_str().map(|s| s.to_string()))
        .unwrap_or_else(|| "Animeko源".to_string())
}

fn str_at(v: &Value, key: &str) -> String {
    v.get(key)
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string()
}

fn str_or(v: &Value, key: &str, fallback: &str) -> String {
    let s = str_at(v, key);
    if s.is_empty() {
        fallback.to_string()
    } else {
        s
    }
}

// ───────────────────────── 轻量 JSONPath ─────────────────────────

#[derive(Debug)]
enum PathToken {
    Field(Vec<String>),
    Wildcard,
    Index(isize),
}

fn tokenize_jsonpath(raw: &str) -> Vec<PathToken> {
    let s = raw.trim().strip_prefix('$').unwrap_or(raw.trim());
    let chars: Vec<char> = s.chars().collect();
    let mut tokens = Vec::new();
    let mut i = 0usize;
    while i < chars.len() {
        match chars[i] {
            '.' => {
                i += 1;
                if i < chars.len() && chars[i] == '.' {
                    i += 1;
                }
                let start = i;
                while i < chars.len() && chars[i] != '.' && chars[i] != '[' {
                    i += 1;
                }
                let name: String = chars[start..i].iter().collect();
                let name = name.trim();
                if name == "*" {
                    tokens.push(PathToken::Wildcard);
                } else if !name.is_empty() {
                    tokens.push(PathToken::Field(vec![name.to_string()]));
                }
            }
            '[' => {
                let start = i + 1;
                let mut close = start;
                while close < chars.len() && chars[close] != ']' {
                    close += 1;
                }
                if close >= chars.len() {
                    break;
                }
                let inner: String = chars[start..close].iter().collect();
                let inner = inner.trim();
                if inner == "*" {
                    tokens.push(PathToken::Wildcard);
                } else if let Ok(idx) = inner.parse::<isize>() {
                    tokens.push(PathToken::Index(idx));
                } else {
                    let names: Vec<String> = inner
                        .split(',')
                        .map(|p| p.trim().trim_matches(['\'', '"']).to_string())
                        .filter(|p| !p.is_empty())
                        .collect();
                    if !names.is_empty() {
                        tokens.push(PathToken::Field(names));
                    }
                }
                i = close + 1;
            }
            _ => {
                let start = i;
                while i < chars.len() && chars[i] != '.' && chars[i] != '[' {
                    i += 1;
                }
                let name: String = chars[start..i].iter().collect();
                let name = name.trim();
                if !name.is_empty() {
                    tokens.push(PathToken::Field(vec![name.to_string()]));
                }
            }
        }
    }
    tokens
}

pub fn jsonpath_elements<'a>(root: &'a Value, expr: &str) -> Vec<&'a Value> {
    let tokens = tokenize_jsonpath(expr);
    if tokens.is_empty() {
        return vec![root];
    }
    let mut cur = vec![root];
    for tok in tokens {
        let mut next = Vec::new();
        for node in cur {
            match &tok {
                PathToken::Wildcard => match node {
                    Value::Array(arr) => next.extend(arr.iter()),
                    Value::Object(map) => next.extend(map.values()),
                    _ => {}
                },
                PathToken::Index(idx) => {
                    if let Value::Array(arr) = node {
                        let real = if *idx < 0 {
                            (arr.len() as isize + *idx) as usize
                        } else {
                            *idx as usize
                        };
                        if let Some(el) = arr.get(real) {
                            next.push(el);
                        }
                    }
                }
                PathToken::Field(names) => {
                    if let Value::Object(map) = node {
                        for n in names {
                            if let Some(v) = map.get(n) {
                                next.push(v);
                                if names.len() > 1 {
                                    break;
                                }
                            }
                        }
                    }
                }
            }
        }
        if next.is_empty() {
            return Vec::new();
        }
        cur = next;
    }
    cur
}

fn collect_strings(v: &Value, out: &mut Vec<String>) {
    match v {
        Value::String(s) => {
            let t = s.trim();
            if !t.is_empty() {
                out.push(t.to_string());
            }
        }
        Value::Number(n) => out.push(n.to_string()),
        Value::Bool(b) => out.push(b.to_string()),
        Value::Array(arr) => {
            for item in arr {
                collect_strings(item, out);
            }
        }
        _ => {}
    }
}

pub fn jsonpath_strings(root: &Value, expr: &str) -> Vec<String> {
    if expr.trim().is_empty() {
        return Vec::new();
    }
    let mut out = Vec::new();
    for el in jsonpath_elements(root, expr) {
        collect_strings(el, &mut out);
    }
    out
}

pub fn jsonpath_first_string(root: &Value, expr: &str) -> String {
    jsonpath_strings(root, expr).into_iter().next().unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_animeko_subscription_and_sorts_by_tier() {
        let sub = json!({
            "schemaVersion": 2,
            "mediaSources": [
                {
                    "id": "slow-site",
                    "factoryId": "web-selector",
                    "version": 2,
                    "arguments": {
                        "name": "慢源",
                        "tier": 2,
                        "searchConfig": { "searchUrl": "https://slow.example/s?q={keyword}" }
                    }
                },
                {
                    "id": "fast-api",
                    "factoryId": "json-api",
                    "version": 1,
                    "arguments": {
                        "name": "快接口",
                        "tier": 0,
                        "searchConfig": {
                            "baseUrl": "https://api.example",
                            "search": { "request": { "url": "/v1/search?q={keyword}" } }
                        }
                    }
                },
                {
                    "id": "rss-only",
                    "factoryId": "rss",
                    "version": 1,
                    "arguments": { "name": "忽略RSS", "searchConfig": {} }
                }
            ]
        });
        assert!(is_animeko_subscription(&sub));
        let (sources, skipped) = extract_subscription_sources(&sub, "https://sub.example/ani.json");
        assert_eq!(sources.len(), 2);
        assert_eq!(skipped, 1);
        assert_eq!(sources[0].name, "快接口");
        assert_eq!(sources[1].name, "慢源");
    }

    #[test]
    fn jsonpath_supports_multi_key_and_wildcard() {
        let data = json!([
            {"title": "番剧A", "link": "/a/1"},
            {"name": "番剧B", "url": "/b/2"}
        ]);
        assert_eq!(
            jsonpath_strings(&data, "$[*]['title','name']"),
            vec!["番剧A", "番剧B"]
        );
        assert_eq!(
            jsonpath_strings(&data, "$[*]['url','link']"),
            vec!["/a/1", "/b/2"]
        );
    }
}
