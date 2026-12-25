//! 在线源搜索、多源并发检索、线路/选集解析与规则增删命令。

use super::rules::*;
use super::xpath::*;
use serde_json::{json, Value};
use scraper::Html;
use tauri::{AppHandle, Emitter};
use url::Url;

// ───────────────────────── 搜索 ─────────────────────────

#[tauri::command]
pub async fn webrs_rules(app: AppHandle) -> Result<Vec<Value>, String> {
    let rules = load_rules(&app).await?;
    Ok(rules
        .iter()
        .map(|r| {
            // [lc-1754] 源分组：delimited 选集 = 苹果CMS 采集源（剧集类）；
            // 其余（xpath / api+nested）= Kazumi 规则源（番剧类）。前端按条目
            // 有无 BGM 编号决定挂哪组：有编号走 kazumi、无编号走 maccms。
            let kind = if r.tvbox_config.is_some()
                || matches!(
                    r.search_mode.as_str(),
                    "tvbox-xml" | "tvbox-t4" | "tvbox-drpy"
                )
                || r.chapter_api_config
                    .as_ref()
                    .map(|c| c.format.eq_ignore_ascii_case("delimited"))
                    .unwrap_or(false)
            {
                "maccms"
            } else {
                "kazumi"
            };
            json!({ "name": r.name, "version": r.version, "mode": r.search_mode, "kind": kind })
        })
        .collect())
}

/// [lc-1501] api 模板请求执行器：url / query / headers / body 字符串值里的占位符
/// 统一替换；GET 把 query 追加进 URL，POST 按 bodyType 走 form / JSON。
pub(super) async fn api_request(rule: &Rule, req: &ApiRequest, ph: &[(&str, &str)]) -> Result<String, String> {
    let ua = effective_ua(rule);
    let referer = rule_referer(rule);
    let mut url = req.url.clone();
    for (p, r) in ph {
        url = url.replace(p, r);
    }
    if !url.starts_with("http") {
        url = join_url(&rule.base_url, &url).ok_or_else(|| format!("模板 URL 无法拼接: {url}"))?;
    }
    let client = http()?;
    let is_post = req.method.eq_ignore_ascii_case("post");
    let mut builder = if is_post {
        client.post(&url)
    } else {
        let mut u = Url::parse(&url).map_err(|e| format!("URL 解析失败: {e}"))?;
        for (k, v) in req.query_pairs(ph) {
            u.query_pairs_mut().append_pair(&k, &v);
        }
        client.get(u.as_str())
    };
    builder = builder.header("user-agent", &ua).header("referer", &referer);
    // [lc-1606] 带上该规则验证后收获的 cookie（若已通过反爬验证）
    let cookie = cookie_header_for(&rule.name);
    if !cookie.is_empty() {
        builder = builder.header("cookie", cookie);
    }
    for (k, v) in &req.headers {
        if let Ok(hv) = reqwest::header::HeaderValue::from_str(v) {
            builder = builder.header(k.as_str(), hv);
        }
    }
    if is_post {
        if req.body_type.eq_ignore_ascii_case("json") {
            builder = builder.header("content-type", "application/json");
            builder = builder.body(serde_json::to_string(&req.body_json(ph)).unwrap_or_default());
        } else {
            builder = builder.form(&req.query_pairs(ph));
        }
    }
    let resp = builder.send().await.map_err(|e| format!("请求失败 {url}: {e}"))?;
    let status = resp.status();
    let text = resp.text().await.map_err(|e| format!("读响应失败: {e}"))?;
    if !status.is_success() {
        return Err(format!("请求返回 {status}: {url}"));
    }
    Ok(text)
}

/// [lc-1606] 检索错误：区分「需要人机验证」与普通错误，供上层触发/回退验证流程。
#[derive(Debug)]
pub(super) enum SearchError {
    Captcha,
    Other(String),
}

impl From<String> for SearchError {
    fn from(s: String) -> Self {
        SearchError::Other(s)
    }
}

impl From<&str> for SearchError {
    fn from(s: &str) -> Self {
        SearchError::Other(s.to_string())
    }
}

/// [lc-1501] 规则搜索核心（单源）：返回 [{name, src}]。api 模式走 JSONPath 子集，
/// tvbox-xml / tvbox-t4 / tvbox-drpy 分别委托对应独立模块，xpath 模式走 HTML 解析。
pub(super) async fn rule_search(
    app: &AppHandle,
    rule: &Rule,
    keyword: &str,
) -> Result<Vec<(String, String)>, SearchError> {
    let ua = effective_ua(rule);
    let referer = rule_referer(rule);
    let encoded = urlencoding::encode(keyword).to_string();

    if rule.search_mode == "tvbox-xml" {
        let cfg = rule
            .tvbox_config
            .as_ref()
            .ok_or("XML 规则缺少 tvboxConfig")?;
        return crate::tvbox_xml::search(&cfg.api, keyword, &ua, &referer)
            .await
            .map_err(SearchError::Other);
    }
    if rule.search_mode == "tvbox-t4" {
        let cfg = rule
            .tvbox_config
            .as_ref()
            .ok_or("T4 规则缺少 tvboxConfig")?;
        return crate::tvbox_t4::search(&cfg.api, &cfg.ext, keyword, &ua, &referer)
            .await
            .map_err(SearchError::Other);
    }
    if rule.search_mode == "tvbox-drpy" {
        let cfg = rule
            .tvbox_config
            .as_ref()
            .ok_or("drpy 规则缺少 tvboxConfig")?;
        return crate::tvbox_drpy::search(app, &cfg.api, &cfg.ext, keyword)
            .await
            .map_err(SearchError::Other);
    }
    if let Some(ani_cfg) = &rule.animeko_config {
        return crate::animeko_source::search(ani_cfg, keyword)
            .await
            .map_err(SearchError::Other);
    }

    let items: Vec<(String, String)> = if rule.search_mode == "api" {
        let cfg = rule
            .search_api_config
            .clone()
            .ok_or("规则缺少 searchApiConfig")?;
        let body = api_request(rule, &cfg.request, &[("@keyword", keyword)]).await?;
        let v: Value = serde_json::from_str(body.trim())
            .map_err(|e| format!("API 搜索返回的不是 JSON: {e}"))?;
        let list = json_path(&v, &cfg.list_path).ok_or("listPath 解析失败")?;
        let mut out = Vec::new();
        for item in list {
            let name = json_path_str(item, &cfg.name_path).unwrap_or_default();
            let src = json_path_str(item, &cfg.source_path).unwrap_or_default();
            if name.is_empty() || src.is_empty() {
                continue;
            }
            out.push((name, src));
        }
        out
    } else {
        if rule.search_url.is_empty() || rule.search_list.is_empty() {
            return Err("规则缺少 searchURL/searchList".into());
        }
        let url = rule.search_url.replace("@keyword", &encoded);
        let resp = fetch_text(&url, &ua, &referer, &rule.name).await?;
        if !resp.status.is_success() {
            // [lc-1606] 非 2xx 也要看正文：命中反爬挑战 → 上报「需要验证」（对齐 Kazumi）
            if detects_captcha_challenge(&resp, &rule.anti_crawler_config) {
                return Err(SearchError::Captcha);
            }
            return Err(SearchError::Other(format!("请求返回 {}: {url}", resp.status)));
        }
        // [lc-1606] 实测部分站点（如 dalvdm）挑战页也以 HTTP 200 返回 —— 对启用了反爬的
        // 规则，成功响应同样跑一次检测（detectValue/选择器是验证码专用，误判风险低）。
        if detects_captcha_challenge(&resp, &rule.anti_crawler_config) {
            return Err(SearchError::Captcha);
        }
        return parse_search_items(rule, &resp.body).map_err(SearchError::Other);
    };
    Ok(items)
}

/// [lc-1747] 用规则的搜索 XPath 在一段 HTML 上解析 `[(name, url)]`（**不发请求**）。
/// `rule_search` 的 xpath 分支与验证收割页复用（对齐 Kazumi tryParseHarvestedSearch）
/// 共用这一份解析体；收割场景对错误只关心「能不能解析出结果」，吞错即可。
pub(super) fn parse_search_items(rule: &Rule, html: &str) -> Result<Vec<(String, String)>, String> {
    if rule.search_list.is_empty() {
        return Err("规则缺少 searchList".into());
    }
    let doc = Html::parse_document(html);
    let root = vec![doc.tree.root().id()];
    // [lc-1624] 给 XPath 解析/求值错误带上**字段名**，坏源一眼可查；
    // 错误只影响这一个源（多源聚合里各源独立 catch），不会带崩整条链路。
    let list = eval_nodes(&doc, &root, &rule.search_list)
        .map_err(|e| format!("searchList 选择器失败：{e}"))?;
    let mut out = Vec::new();
    for node in list.into_iter().take(60) {
        let name = match eval_xpath(&doc, &[node], &parse_xpath(&rule.search_name)
            .map_err(|e| format!("searchName 选择器失败：{e}"))?)? {
            EvalOut::Str(v) => v.first().cloned().unwrap_or_default(),
            EvalOut::Nodes(v) => v.first().map(|n| text_of(&doc, *n)).unwrap_or_default(),
        };
        let href = match eval_xpath(&doc, &[node], &parse_xpath(&rule.search_result)
            .map_err(|e| format!("searchResult 选择器失败：{e}"))?)? {
            EvalOut::Str(v) => v.first().cloned().unwrap_or_default(),
            EvalOut::Nodes(v) => v.first().and_then(|n| attr_of(&doc, *n, "href")).unwrap_or_default(),
        };
        let name = name.trim().to_string();
        if name.is_empty() {
            continue;
        }
        let Some(full) = join_url(&rule.base_url, &href) else {
            continue;
        };
        out.push((name, full));
    }
    Ok(out)
}

/// [lc-1500] 单源搜索（保留给单源场景 / 调试）。
#[tauri::command]
pub async fn webrs_search(app: AppHandle, rule_name: String, keyword: String) -> Result<Value, String> {
    let rules = load_rules(&app).await?;
    let rule = find_rule(&rules, &rule_name)?.clone();
    let keyword = keyword.trim().to_string();
    if keyword.is_empty() {
        return Err("搜索词为空".into());
    }
    // [lc-1747] 收割缓存命中（一次性消费）：验证通过后的重搜直接返回收割页解析结果，
    // 免一次整源重搜。返回结构与网络路径完全一致（[{name,url}] 数组），前端契约不变。
    if let Some(items) = take_harvest_cache(&rule_name, &keyword) {
        crate::libmpv::trace(&format!("[webrs] 搜索命中收割缓存: {rule_name} · {keyword}"));
        return Ok(json!(items
            .into_iter()
            .map(|(name, url)| json!({ "name": name, "url": url }))
            .collect::<Vec<_>>()));
    }
    let items = match rule_search(&app, &rule, &keyword).await {
        Ok(v) => v,
        Err(SearchError::Captcha) => {
            return Err("该源需要人机验证，请在前端完成验证后重试".into())
        }
        Err(SearchError::Other(e)) => return Err(e),
    };
    if items.is_empty() {
        return Err("没有搜到结果，换个源或换关键词试试".into());
    }
    Ok(json!(items
        .into_iter()
        .map(|(name, url)| json!({ "name": name, "url": url }))
        .collect::<Vec<_>>()))
}

/// [lc-1501] 多源聚合搜索（对齐 Kazumi「播放来源」）：并发跑**全部**规则，
/// 按源分组回传 status：ok（有结果）/ empty（无结果）/ error（检索失败，带 error 文案）。
/// 传入 `search_id` 时每完成一个源立刻 `emit("webrs-search-chunk", ...)` 实现“先搜出来的先展示”。
#[tauri::command]
pub async fn webrs_search_multi(
    app: AppHandle,
    keyword: String,
    rules: Option<Vec<String>>,
    search_id: Option<String>,
) -> Result<Value, String> {
    let keyword = keyword.trim().to_string();
    if keyword.is_empty() {
        return Err("搜索词为空".into());
    }
    // [lc-1502] 只搜用户勾选的源；不传 = 全部（兜底）
    let all = load_rules(&app).await?;
    let picked: Vec<Rule> = match &rules {
        Some(names) if !names.is_empty() => all
            .into_iter()
            .filter(|r| names.iter().any(|n| n.eq_ignore_ascii_case(&r.name)))
            .collect(),
        _ => all,
    };
    let rules = picked;
    if rules.is_empty() {
        return Err("没有已启用的源 —— 点 ⚙ 勾选要用的源".into());
    }
    let total = rules.len();
    let mut set: tokio::task::JoinSet<Value> = tokio::task::JoinSet::new();
    for rule in rules {
        let keyword = keyword.clone();
        let app_c = app.clone();
        set.spawn(async move {
            let name = rule.name.clone();
            // [lc-1747] 收割缓存命中（一次性消费）：验证通过后的自动重搜直接返回
            // 收割页解析结果。分组对象多带一个可选 `via:"harvest"` 字段（JSON 天然兼容）。
            if let Some(items) = take_harvest_cache(&rule.name, &keyword) {
                crate::libmpv::trace(&format!("[webrs] 搜索命中收割缓存: {name} · {keyword}"));
                return json!({
                    "name": name,
                    "status": "ok",
                    "error": "",
                    "via": "harvest",
                    "items": items
                        .into_iter()
                        .take(20)
                        .map(|(n, u)| json!({ "name": n, "url": u }))
                        .collect::<Vec<_>>()
                });
            }
            match tokio::time::timeout(
                std::time::Duration::from_secs(8),
                rule_search(&app_c, &rule, &keyword),
            )
            .await
            {
                Err(_) => json!({ "name": name, "status": "error", "error": "超时", "items": [] }),
                Ok(Ok(items)) if items.is_empty() => {
                    json!({ "name": name, "status": "empty", "error": "", "items": [] })
                }
                Ok(Ok(items)) => json!({
                    "name": name,
                    "status": "ok",
                    "error": "",
                    "items": items
                        .into_iter()
                        .take(20)
                        .map(|(n, u)| json!({ "name": n, "url": u }))
                        .collect::<Vec<_>>()
                }),
                // [lc-1606] 需要人机验证：单独 status，前端据此弹出验证流程
                Ok(Err(SearchError::Captcha)) => {
                    json!({ "name": name, "status": "captcha", "error": "需要人机验证", "items": [] })
                }
                Ok(Err(SearchError::Other(e))) => {
                    json!({ "name": name, "status": "error", "error": e, "items": [] })
                }
            }
        });
    }
    let sid = search_id.unwrap_or_default();
    let mut groups = Vec::with_capacity(total);
    let mut done = 0usize;
    while let Some(res) = set.join_next().await {
        if let Ok(v) = res {
            done += 1;
            if !sid.is_empty() {
                let _ = app.emit(
                    "webrs-search-chunk",
                    json!({
                        "searchId": sid,
                        "group": v,
                        "done": done,
                        "total": total,
                    }),
                );
            }
            groups.push(v);
        }
    }
    groups.sort_by(|a, b| {
        let na = a.get("name").and_then(|n| n.as_str()).unwrap_or("");
        let nb = b.get("name").and_then(|n| n.as_str()).unwrap_or("");
        let sa = a.get("status").and_then(|s| s.as_str()).unwrap_or("");
        let sb = b.get("status").and_then(|s| s.as_str()).unwrap_or("");
        // 青空（sorani）番剧源优先置顶：有结果时永远排第 1
        let rank = |name: &str, status: &str| {
            let is_sorani = name.eq_ignore_ascii_case("sorani");
            match (is_sorani, status == "ok") {
                (true, true) => 0,
                (false, true) => 1,
                (true, false) => 2,
                (false, false) => 3,
            }
        };
        rank(na, sa).cmp(&rank(nb, sb)).then_with(|| na.cmp(nb))
    });
    Ok(json!(groups))
}

/// [lc-1501] 用户加源：粘贴规则 JSON → 校验 → 落盘。返回规则名。同名已存在则报错（先删再加）。
/// [lc-1755] 按内容路由目录：delimited 采集源 → webrs-maccms/，其余 Kazumi 规则 → webrs-rules/；
/// 同名检查跨两个目录（两类源共用一个名字空间，避免搜索时同名歧义）。
#[tauri::command]
pub async fn webrs_add_rule(app: AppHandle, json_text: String) -> Result<String, String> {
    let v: Value = serde_json::from_str(json_text.trim())
        .map_err(|e| format!("不是合法 JSON: {e}"))?;
    let name = v
        .get("name")
        .and_then(|n| n.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    if name.is_empty() {
        return Err("规则缺少 name 字段".into());
    }
    serde_json::from_value::<Rule>(v.clone())
        .map_err(|e| format!("规则字段不合法: {e}"))?;
    for d in [rules_dir(&app)?, maccms_dir(&app)?] {
        if d.join(format!("{name}.json")).exists() {
            return Err(format!("规则「{name}」已存在，先删掉再加"));
        }
    }
    let dir = rule_home_dir(&app, &v)?;
    tokio::fs::create_dir_all(&dir)
        .await
        .map_err(|e| format!("创建规则目录失败: {e}"))?;
    let p = dir.join(format!("{name}.json"));
    tokio::fs::write(&p, serde_json::to_string_pretty(&v).unwrap_or_default())
        .await
        .map_err(|e| format!("写入规则失败: {e}"))?;
    crate::libmpv::trace(&format!("[webrs] 新增规则: {name} ({})", dir.display()));
    Ok(name)
}

/// [lc-1501] 用户删源。内置源删掉后下次启动会被补种（等同"恢复默认"）。
/// [lc-1755] 两个目录都找（采集源在 webrs-maccms/，Kazumi 规则在 webrs-rules/）。
#[tauri::command]
pub async fn webrs_remove_rule(app: AppHandle, rule_name: String) -> Result<(), String> {
    let name = rule_name.trim().to_string();
    if name.is_empty() || name.contains(['/', '\\', ':']) || name.contains("..") {
        return Err("规则名不合法".into());
    }
    for d in [maccms_dir(&app)?, rules_dir(&app)?] {
        let p = d.join(format!("{name}.json"));
        if tokio::fs::try_exists(&p).await.unwrap_or(false) {
            return tokio::fs::remove_file(&p)
                .await
                .map_err(|e| format!("删除失败: {e}"));
        }
    }
    Err(format!("没找到源「{name}」"))
}


// ───────────────────────── 线路 / 选集 ─────────────────────────

/// [lc-1752] delimited 打包串 → 线路/选集（对齐 Kazumi `_parseDelimited`）。
/// 苹果CMS 采集源的标准形态：`vod_play_from` 与 `vod_play_url` 都以 `$$$` 分线路，
/// 每条线路内 `#` 分集、每集 `集名$地址`。脏数据（缺分隔符/空段/空线路）逐条跳过，
/// 不让单条坏集拖垮整条线路。
pub(super) fn parse_delimited_roads(
    names: &str,
    episodes: &str,
    road_sep: &str,
    ep_sep: &str,
    field_sep: &str,
) -> Vec<(String, Vec<(String, String)>)> {
    if episodes.trim().is_empty() || road_sep.is_empty() || ep_sep.is_empty() || field_sep.is_empty()
    {
        return Vec::new();
    }
    let road_names: Vec<&str> = if names.trim().is_empty() {
        Vec::new()
    } else {
        names.split(road_sep).collect()
    };
    let mut out = Vec::new();
    for (idx, group) in episodes.split(road_sep).enumerate() {
        let mut eps = Vec::new();
        for entry in group.split(ep_sep) {
            let entry = entry.trim();
            if entry.is_empty() {
                continue;
            }
            match entry.find(field_sep) {
                Some(pos) => {
                    let name = entry[..pos].trim();
                    let url = entry[pos + field_sep.len()..].trim();
                    if url.is_empty() {
                        continue;
                    }
                    let name = if name.is_empty() {
                        format!("第{}集", eps.len() + 1)
                    } else {
                        name.to_string()
                    };
                    eps.push((name, url.to_string()));
                }
                None => continue, // 缺字段分隔符：坏条目跳过
            }
        }
        if eps.is_empty() {
            continue; // 整条线路没有有效集：跳过该线路
        }
        let configured = road_names
            .get(idx)
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
            .unwrap_or("");
        let road_name = if configured.is_empty() {
            format!("线路 {}", out.len() + 1)
        } else {
            configured.to_string()
        };
        out.push((road_name, eps));
    }
    out
}

/// [lc-1500] 详情页 → 线路 + 选集（对齐 Kazumi parseChapters：
/// chapterRoads 每个节点是一条线路，chapterResult 相对求值出每集的 href + 文本）。
#[tauri::command]
pub async fn webrs_chapters(app: AppHandle, rule_name: String, url: String) -> Result<Value, String> {
    let rules = load_rules(&app).await?;
    let rule = find_rule(&rules, &rule_name)?.clone();

    // ── TVBox 扩展选集（XML / T4 / drpy JS）──
    if rule.chapter_mode == "tvbox-xml" {
        let cfg = rule
            .tvbox_config
            .as_ref()
            .ok_or("XML 规则缺少 tvboxConfig")?;
        return crate::tvbox_xml::chapters(&cfg.api, &url, &effective_ua(&rule), &rule_referer(&rule)).await;
    }
    if rule.chapter_mode == "tvbox-t4" {
        let cfg = rule
            .tvbox_config
            .as_ref()
            .ok_or("T4 规则缺少 tvboxConfig")?;
        return crate::tvbox_t4::chapters(&cfg.api, &cfg.ext, &url, &effective_ua(&rule), &rule_referer(&rule)).await;
    }
    if rule.chapter_mode == "tvbox-drpy" {
        let cfg = rule
            .tvbox_config
            .as_ref()
            .ok_or("drpy 规则缺少 tvboxConfig")?;
        return crate::tvbox_drpy::chapters(&app, &cfg.api, &cfg.ext, &url).await;
    }
    if let Some(ani_cfg) = &rule.animeko_config {
        return crate::animeko_source::chapters(ani_cfg, &url).await;
    }

    // ── api 选集（sorani / xfdmnext）：模板请求拿 JSON，roadsPath/episodesPath 逐层抽取 ──
    if rule.chapter_mode == "api" {
        let cfg = rule
            .chapter_api_config
            .clone()
            .ok_or("规则缺少 chapterApiConfig")?;
        let src_id = url.trim().to_string();
        if src_id.is_empty() {
            return Err("缺少资源 id".into());
        }
        // [lc-1752] delimited 打包格式（苹果CMS 采集源）：roadNamesPath/roadEpisodesPath
        // 各取一条打包串（如 `$.list[*].vod_play_from` / `$.list[*].vod_play_url`），
        // 拆出线路与选集；地址通常是 m3u8 直链，episodePage 为空时直接可播（免嗅探）。
        if cfg.format.eq_ignore_ascii_case("delimited") {
            if cfg.road_episodes_path.trim().is_empty() {
                return Err("delimited 选集缺少 roadEpisodesPath".into());
            }
            let body = api_request(&rule, &cfg.request, &[("@source", &src_id)]).await?;
            let v: Value = serde_json::from_str(body.trim())
                .map_err(|e| format!("API 选集返回的不是 JSON: {e}"))?;
            let names = if cfg.road_names_path.trim().is_empty() {
                String::new()
            } else {
                json_path_str(&v, &cfg.road_names_path).unwrap_or_default()
            };
            let episodes =
                json_path_str(&v, &cfg.road_episodes_path).ok_or("roadEpisodesPath 解析失败")?;
            let parsed = parse_delimited_roads(
                &names,
                &episodes,
                &cfg.road_separator,
                &cfg.episode_separator,
                &cfg.field_separator,
            );
            if parsed.is_empty() {
                return Err("没解析到播放线路（delimited 选集）".into());
            }
            let mut roads: Vec<Value> = Vec::new();
            for (rname, eps) in parsed {
                let eps_json: Vec<Value> = eps
                    .into_iter()
                    .filter_map(|(name, eurl)| {
                        if !cfg.episode_page.url.is_empty() {
                            // 与 nested 分支同口径：配了 episodePage 就拼播放页（resolve 阶段嗅探）
                            let page = cfg
                                .episode_page
                                .url
                                .replace("@source", &src_id)
                                .replace("@episodeUrl", &eurl);
                            if page.is_empty() {
                                return None;
                            }
                            Some(json!({ "name": name, "url": page }))
                        } else {
                            Some(json!({ "name": name, "url": eurl }))
                        }
                    })
                    .collect();
                if eps_json.is_empty() {
                    continue;
                }
                roads.push(json!({ "name": rname, "index": roads.len(), "episodes": eps_json }));
            }
            if roads.is_empty() {
                return Err("没解析到播放线路（delimited 选集）".into());
            }
            return Ok(json!({ "roads": roads, "pageUrl": url }));
        }
        let body = api_request(&rule, &cfg.request, &[("@source", &src_id)]).await?;
        let v: Value = serde_json::from_str(body.trim())
            .map_err(|e| format!("API 选集返回的不是 JSON: {e}"))?;
        let roads_raw = json_path(&v, &cfg.roads_path).ok_or("roadsPath 解析失败")?;
        let mut roads: Vec<Value> = Vec::new();
        for road in roads_raw {
            let rname = if cfg.road_name_path.trim().is_empty() {
                String::new()
            } else {
                json_path_str(road, &cfg.road_name_path).unwrap_or_default()
            };
            let eps_raw = json_path(road, &cfg.episodes_path).unwrap_or_default();
            let mut eps: Vec<Value> = Vec::new();
            for ep in eps_raw {
                let ename = json_path_str(ep, &cfg.episode_name_path).unwrap_or_default();
                let eurl = json_path_str(ep, &cfg.episode_url_path).unwrap_or_default();
                if eurl.is_empty() {
                    continue;
                }
                // episodePage 模板：@source / @episodeUrl → 播放页（后面 resolve 阶段嗅探直链）
                let page = cfg
                    .episode_page
                    .url
                    .replace("@source", &src_id)
                    .replace("@episodeUrl", &eurl);
                if page.is_empty() {
                    continue;
                }
                let name = if ename.is_empty() {
                    format!("第{}集", eps.len() + 1)
                } else {
                    ename
                };
                eps.push(json!({ "name": name, "url": page }));
            }
            if eps.is_empty() {
                continue;
            }
            let rname = if rname.is_empty() {
                format!("线路 {}", roads.len() + 1)
            } else {
                rname
            };
            roads.push(json!({ "name": rname, "index": roads.len(), "episodes": eps }));
        }
        if roads.is_empty() {
            return Err("没解析到播放线路（api 选集）".into());
        }
        return Ok(json!({ "roads": roads, "pageUrl": url }));
    }

    if rule.chapter_mode != "xpath" {
        return Err(format!(
            "规则「{}」的选集模式是 {}，本版本只支持 xpath/api",
            rule.name, rule.chapter_mode
        ));
    }
    if rule.chapter_roads.is_empty() || rule.chapter_result.is_empty() {
        return Err("规则缺少 chapterRoads/chapterResult".into());
    }
    let ua = effective_ua(&rule);
    let referer = rule_referer(&rule);
    let page_url = join_url(&rule.base_url, &url).ok_or("详情页 URL 无效")?;
    // [lc-1606] 带上验证 cookie；非 2xx 直接报错（选集页一般不落挑战页）
    let resp = fetch_text(&page_url, &ua, &referer, &rule.name).await?;
    if !resp.status.is_success() {
        return Err(format!("请求返回 {}: {page_url}", resp.status));
    }
    let doc = Html::parse_document(&resp.body);
    let root = vec![doc.tree.root().id()];
    // [lc-1624] 字段名进错误文案；坏源只影响自己
    let road_nodes = eval_nodes(&doc, &root, &rule.chapter_roads)
        .map_err(|e| format!("chapterRoads 选择器失败：{e}"))?;
    if road_nodes.is_empty() {
        return Err(
            "没解析到播放线路 —— 该站选集很可能由脚本动态加载（如 baimao），HTTP 拿不到，换个源试试".into(),
        );
    }
    let mut roads: Vec<Value> = Vec::new();
    for (ri, road) in road_nodes.into_iter().enumerate() {
        let eps_ctx = vec![road];
        let ep_steps = match parse_xpath(&rule.chapter_result) {
            Ok(s) => s,
            Err(e) => {
                crate::libmpv::trace(&format!("[webrs] chapterResult 选择器失败: {e}"));
                continue;
            }
        };
        let ep_nodes = match eval_xpath(&doc, &eps_ctx, &ep_steps)? {
            EvalOut::Nodes(v) => v,
            EvalOut::Str(_) => continue,
        };
        let mut eps: Vec<Value> = Vec::new();
        for (ei, ep) in ep_nodes.into_iter().enumerate().take(500) {
            let Some(href) = attr_of(&doc, ep, "href") else {
                continue;
            };
            let Some(full) = join_url(&page_url, &href) else {
                continue;
            };
            let mut name = text_of(&doc, ep);
            name = name.split_whitespace().collect::<Vec<_>>().join("");
            if name.is_empty() {
                name = format!("第{}集", ei + 1);
            }
            eps.push(json!({ "name": name, "url": full }));
        }
        if eps.is_empty() {
            continue;
        }
        roads.push(json!({
            "name": format!("线路 {}", roads.len() + 1),
            "index": ri,
            "episodes": eps,
        }));
    }
    if roads.is_empty() {
        return Err("线路里没有可用选集（chapterResult 不匹配？）".into());
    }
    Ok(json!({ "roads": roads, "pageUrl": page_url }))
}

