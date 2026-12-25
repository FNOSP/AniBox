//! JAV 媒体库 Tauri 命令、内置 AI 标题汉化、飞牛媒体库与本地文件夹接入。

use serde_json::{json, Value};
use std::sync::OnceLock;
use tauri::AppHandle;
use super::detect::*;
use super::scrape::*;
use super::store::*;

/// 复用内置 AI 标题汉化请求的 HTTP 连接池（固定 90s 超时）
fn ai_http_client() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .timeout(std::time::Duration::from_secs(90))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
}

// ───────────────────────── 命令 ─────────────────────────

/// 单条条目 → 前端形状（coverUrl 走 fntvimg /__cover/ 协议）
pub(super) fn entry_view(e: &JavEntry) -> Value {
    json!({
        "code": e.code,
        "codeKey": e.code_key,
        "category": e.category,
        "categoryLabel": category_label(&e.category),
        "status": e.status,
        "title": e.title,
        "titleZh": e.title_zh,
        "actors": e.actors,
        "tags": e.tags,
        "tagsZh": crate::jav_dict::tag_zh_list(&e.tags),
        "releaseDate": e.release_date,
        "studio": e.studio,
        "series": e.series,
        "summary": e.summary,
        "runtime": e.runtime,
        "director": e.director,
        "rating": e.rating,
        "votes": e.votes,
        "cup": e.cup,
        "age": e.age,
        "height": e.height,
        "coverUrl": if e.cover.is_empty() { "".to_string() } else { format!("/__cover/{}", e.cover) },
        "attempts": e.attempts,
        "lastError": e.last_error,
        "files": e.files,
    })
}

/// 某盘的 JAV 条目（含文件清单与封面 URL）
#[tauri::command]
pub async fn jav_library_items(provider: String) -> Result<Value, String> {
    let st = load_store();
    let lib = st.libs.iter().find(|l| l.provider == provider);
    let entries: Vec<Value> = lib
        .map(|l| l.entries.iter().map(entry_view).collect())
        .unwrap_or_default();
    Ok(json!({
        "provider": provider,
        "scannedAtMs": lib.map(|l| l.scanned_at_ms).unwrap_or(0),
        "entries": entries,
    }))
}

/// 全部盘的 JAV 库总览（JavHub 页一次拉全；按 provider 分组）
#[tauri::command]
pub async fn jav_library_all() -> Result<Value, String> {
    let st = load_store();
    let js = crate::jav_settings::load();
    let libs: Vec<Value> = st
        .libs
        .iter()
        .map(|l| {
            // fnos:<媒体库guid> → 显示媒体库标题（tab 不再露一串 guid）
            let label = if let Some(rest) = l.provider.strip_prefix("fnos:") {
                js.fnos.libs.iter().find(|x| x.guid == rest).map(|x| x.title.clone())
            } else if let Some(rest) = l.provider.strip_prefix("local:") {
                // 本地源显示文件夹名
                std::path::Path::new(rest)
                    .file_name()
                    .map(|x| x.to_string_lossy().to_string())
                    .or_else(|| Some(rest.to_string()))
            } else {
                None
            };
            json!({
                "provider": l.provider,
                "label": label,
                "scannedAtMs": l.scanned_at_ms,
                "count": l.entries.len(),
                "entries": l.entries.iter().map(entry_view).collect::<Vec<_>>(),
            })
        })
        .collect();
    Ok(json!({ "libs": libs }))
}

/// 对某盘的 JAV 条目做番号刮削（增量：status=1 跳过；force=true 重刮全部）。
#[tauri::command]
pub async fn jav_library_scrape(app: AppHandle, provider: String, force: Option<bool>) -> Result<Value, String> {
    let force = force.unwrap_or(false);
    let mut st = load_store();
    let Some(pos) = st.libs.iter().position(|l| l.provider == provider) else {
        return Err("该网盘还没有 JAV 库，请先「加入媒体库」扫描".into());
    };
    let settings = crate::jav_settings::load();
    // 设置里关掉的分类直接不刮（无番号 unknown 本就不在列表里）
    let cats: Vec<&str> = settings.scrape.categories.iter().map(|x| x.as_str()).collect();
    let ctx = Ctx::new(settings.clone());
    let mut scraped = 0usize;
    let mut failed = 0usize;
    let mut skipped = 0usize;
    let cap = 500usize; // 单轮上限：防止几千条的库把一次调用拖到十分钟以上
    let mut done = 0usize;
    let entries = st.libs[pos].entries.clone();
    let mut updated = entries.clone();
    for (i, e) in entries.iter().enumerate() {
        // [lc-1966] 已刮削且有标签才跳过；缺标签的参与本轮补齐（补到就不再进循环）
        if e.status == 1 && !force && !e.tags.is_empty() {
            skipped += 1;
            continue;
        }
        if !cats.contains(&e.category.as_str()) {
            skipped += 1;
            continue;
        }
        if done >= cap {
            break;
        }
        done += 1;
        let mut cur = e.clone();
        if scrape_one(&ctx, &app, &mut cur, force).await {
            scraped += 1;
        } else if cur.status == 2 {
            failed += 1;
        } else {
            skipped += 1;
        }
        updated[i] = cur;
        // 站点礼貌间隔（设置可调）：批量刮削最怕把第一个站打挂，剩下 2000 条全红
        let gap = (settings.scrape.interval_seconds as f64).clamp(0.2, 60.0);
        tokio::time::sleep(std::time::Duration::from_millis((gap * 1000.0) as u64)).await;
    }
    st.libs[pos].entries = updated;
    st.libs[pos].scanned_at_ms = st.libs[pos].scanned_at_ms.max(now_ms());
    save_store(&st)?;
    // [lc-1959] 刮完自动汉化（JAVCloudHub 同款「一点就出中文」）：
    // 只对本轮新刮成功的条目跑，AI 未配 Key 自动走 Google gtx 免 Key 兜底
    let mut translated = 0usize;
    let mut translate_engine = "";
    let mut translate_error: Option<String> = None;
    if scraped > 0 {
        let mut todo: Vec<(usize, String, String)> = Vec::new();
        for (i, e) in st.libs[pos].entries.iter().enumerate() {
            if e.status == 1 && !e.title.trim().is_empty() && e.title_zh.trim().is_empty() {
                todo.push((i, e.title.clone(), e.actors.join(", ")));
                if todo.len() >= 30 {
                    break;
                }
            }
        }
        if !todo.is_empty() {
            let (res, engine, err) = translate_titles_impl(&settings, &todo).await;
            translate_engine = engine;
            translate_error = err;
            for (i, zh) in res.into_iter().enumerate() {
                if let Some(zh) = zh {
                    let (idx, _, _) = &todo[i];
                    st.libs[pos].entries[*idx].title_zh = zh;
                    translated += 1;
                }
            }
            if translated > 0 {
                save_store(&st)?;
            }
        }
    }
    let mut out = json!({ "scraped": scraped, "failed": failed, "skipped": skipped, "translated": translated });
    if !translate_engine.is_empty() {
        out["translateEngine"] = json!(translate_engine);
    }
    if let Some(e) = translate_error {
        out["translateError"] = json!(e);
    }
    Ok(out)
}


// ───────────────────────── 内置 AI：标题汉化 ─────────────────────────

pub(super) const GOOGLE_TRANSLATE_ENDPOINT: &str = "https://translate.googleapis.com/translate_a/single";

/// 把演员名替换成占位符（照抄 JAVCloudHub mask_actors：防止女优名被翻译音译）
pub(super) fn mask_actors(title: &str, actors: &str) -> (String, Vec<String>) {
    let mut masked = title.to_string();
    let mut used = Vec::new();
    for (i, a) in actors.split([',', '，', '、']).map(|x| x.trim()).filter(|x| x.chars().count() >= 2).enumerate() {
        if masked.contains(a) {
            masked = masked.replace(a, &format!("{{ACTOR_{}}}", i));
            used.push(a.to_string());
        }
    }
    (masked, used)
}

/// 占位符换回演员原名
pub(super) fn restore_actors(text: &str, used: &[String]) -> String {
    let mut out = text.to_string();
    for (i, a) in used.iter().enumerate() {
        out = out.replace(&format!("{{ACTOR_{}}}", i), a);
    }
    out
}

/// Google gtx 免 Key 翻译一句（照抄 JAVCloudHub _google_one：client=gtx&sl=auto&dt=t）。
/// 国内直连被墙 —— 走 Ctx 的代理链（手动代理 > 环境变量 > 系统代理），失败由上层兜底。
pub(super) async fn google_one(cli: &reqwest::Client, text: &str, target: &str) -> Result<String, String> {
    let resp = cli
        .get(GOOGLE_TRANSLATE_ENDPOINT)
        .query(&[("client", "gtx"), ("sl", "auto"), ("tl", target), ("dt", "t"), ("q", text)])
        .send()
        .await
        .map_err(|e| format!("Google 翻译连不上: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("Google 翻译 HTTP {}", resp.status().as_u16()));
    }
    let v: Value = resp.json().await.map_err(|_| "Google 翻译返回的不是 JSON".to_string())?;
    let segs = v.get(0).and_then(|x| x.as_array()).ok_or("Google 翻译返回结构不对")?;
    let out: String = segs
        .iter()
        .filter_map(|s| s.get(0).and_then(|x| x.as_str()))
        .collect::<Vec<_>>()
        .join("");
    let out = out.trim().to_string();
    if out.is_empty() {
        Err("Google 翻译返回空".into())
    } else {
        Ok(out)
    }
}

/// gtx 并发翻译一批（并发 8：原项目实测几十并发会 429）
pub(super) async fn google_translate_many(cli: &reqwest::Client, titles: Vec<String>, target: &str) -> Vec<Result<String, String>> {
    let mut out = Vec::with_capacity(titles.len());
    for chunk in titles.chunks(8) {
        let futs = chunk.iter().map(|t| google_one(cli, t, target));
        out.extend(futures_util::future::join_all(futs).await);
    }
    out
}

/// 翻译一批 (索引, 标题, 演员)：配了 AI key → AI 精翻；否则 → Google gtx 免 Key 兜底。
/// 返回与 todo 等长的结果（None=该条失败）、实际使用的引擎、末次失败原因。
pub(super) async fn translate_titles_impl(
    js: &crate::jav_settings::JavSettings,
    todo: &[(usize, String, String)],
) -> (Vec<Option<String>>, &'static str, Option<String>) {
    let target = match js.ai.target_lang.as_str() {
        "zh-TW" => "zh-TW",
        "en" => "en",
        "ja" => "ja",
        _ => "zh-CN",
    };
    let none_vec = || vec![None; todo.len()];
    // Google gtx：免 Key、零成本（JAVCloudHub 的默认引擎；「原项目一点就出中文」的正主）
    if !(js.ai.enabled && !js.ai.api_key.trim().is_empty()) {
        let ctx = Ctx::new(js.clone());
        let (masked, used_list): (Vec<String>, Vec<Vec<String>>) = todo
            .iter()
            .map(|(_, t, a)| {
                let (m, u) = mask_actors(t, a);
                (m, u)
            })
            .unzip();
        let rs = google_translate_many(&ctx.client, masked, target).await;
        let mut out = none_vec();
        let mut ok = 0usize;
        let mut last_err: Option<String> = None;
        for (i, r) in rs.into_iter().enumerate() {
            match r {
                Ok(zh) => {
                    out[i] = Some(restore_actors(&zh, &used_list[i]));
                    ok += 1;
                }
                Err(e) => last_err = Some(e),
            }
        }
        let engine: &'static str = if ok > 0 { "google" } else { "google-failed" };
        let err = if ok == 0 {
            last_err.map(|e| format!("{e}。这个接口在国内要挂代理 —— 到「设置 → 网络」把代理配好，或在「内置 AI」里填 Key 走 AI 精翻"))
        } else {
            last_err
        };
        return (out, engine, err);
    }
    // AI 精翻：提示词对齐 JAVCloudHub ai.py（番号与人名保留原字、≤30 字、严格 JSON）
    let lang = match js.ai.target_lang.as_str() {
        "zh-TW" => "繁體中文",
        "en" => "English",
        "ja" => "日本語",
        _ => "简体中文",
    };
    let items: Vec<Value> = todo
        .iter()
        .enumerate()
        .map(|(k, (_, t, actors))| json!({ "id": k + 1, "jp": t, "actors": actors }))
        .collect();
    let sys = format!(
        "你是日本成人影片资料库的编辑，任务是把日文标题翻译成简洁自然的{lang}。严格遵守：\n1. 输入是 JSON 数组，每项带 id 和 jp（日文标题）。只输出 JSON：{{\"items\":[{{\"id\":1,\"zh\":\"译名\"}}]}}，不要解释。\n2. 译名控制在 30 个字以内，不加书名号、引号、句号。\n3. 番号（FC2-PPV-123456、SONE-123）和人名（actors 字段里的人名）一律保留日文原字，不要音译。\n4. 输出的 id 必须与输入一一对应，条数一致。直接输出 JSON。"
    );
    let body = json!({
        "model": js.ai.model,
        "temperature": 0.3,
        "response_format": { "type": "json_object" },
        "messages": [ { "role": "system", "content": sys }, { "role": "user", "content": serde_json::to_string(&items).unwrap_or_default() } ],
    });
    let url = format!("{}/chat/completions", js.ai.base_url.trim().trim_end_matches('/'));
    let cli = ai_http_client();
    let resp = match cli.post(&url).bearer_auth(js.ai.api_key.trim()).json(&body).send().await {
        Ok(r) => r,
        Err(e) => return (none_vec(), "ai", Some(format!("连不上 AI 服务: {e}"))),
    };
    let st_code = resp.status().as_u16();
    let text = resp.text().await.unwrap_or_default();
    if st_code != 200 {
        return (none_vec(), "ai", Some(format!("AI 返回 HTTP {st_code}: {}", text.chars().take(200).collect::<String>())));
    }
    let v: Value = match serde_json::from_str(&text) {
        Ok(v) => v,
        Err(e) => return (none_vec(), "ai", Some(format!("AI 返回的不是 JSON: {e}"))),
    };
    let content = v["choices"][0]["message"]["content"].as_str().unwrap_or("").trim().to_string();
    if content.is_empty() {
        return (none_vec(), "ai", Some("AI 没有返回内容".into()));
    }
    let content = content
        .trim_start_matches("```json")
        .trim_start_matches("```")
        .trim_end_matches("```")
        .trim()
        .to_string();
    let parsed: Value = match serde_json::from_str(&content) {
        Ok(p) => p,
        Err(e) => return (none_vec(), "ai", Some(format!("AI 返回的 JSON 解析失败: {e}"))),
    };
    let mut out = none_vec();
    let mut ok = 0usize;
    if let Some(items) = parsed["items"].as_array() {
        for it in items {
            let id = it["id"].as_u64().unwrap_or(0) as usize;
            let zh = it["zh"].as_str().unwrap_or("").trim().to_string();
            if id == 0 || zh.is_empty() || id > todo.len() {
                continue;
            }
            out[id - 1] = Some(zh);
            ok += 1;
        }
    }
    (out, "ai", if ok == 0 { Some("AI 返回里没有可用译名".into()) } else { None })
}

/// 批量把已刮削条目的标题译成目标语言（设置：内置 AI 配了 Key 走 AI 精翻，
/// 否则自动用 Google gtx 免 Key 兜底 —— JAVCloudHub 同款「一点就出中文」）。
/// 只译 status=1 且 title_zh 为空的条目；单轮上限 30 条。
#[tauri::command]
pub async fn jav_ai_translate(
    app: AppHandle,
    provider: String,
    force: Option<bool>,
    code_key: Option<String>,
) -> Result<Value, String> {
    let js = crate::jav_settings::load();
    let force = force.unwrap_or(false);
    let mut st = load_store();
    let Some(pos) = st.libs.iter().position(|l| l.provider == provider) else {
        return Err("该网盘还没有 JAV 库".into());
    };
    // 取待译清单（指定 code_key = 详情抽屉的单条翻译，强制重译）
    let mut todo: Vec<(usize, String, String)> = Vec::new(); // (index, title, actors)
    for (i, e) in st.libs[pos].entries.iter().enumerate() {
        if let Some(ck) = &code_key {
            if &e.code_key != ck {
                continue;
            }
            if e.title.trim().is_empty() {
                continue;
            }
            todo.push((i, e.title.clone(), e.actors.join(", ")));
            break;
        }
        if e.status != 1 || e.title.trim().is_empty() {
            continue;
        }
        if !force && !e.title_zh.trim().is_empty() {
            continue;
        }
        if todo.len() >= 30 {
            break;
        }
        todo.push((i, e.title.clone(), e.actors.join(", ")));
    }
    if todo.is_empty() {
        return Ok(json!({ "translated": 0, "message": "没有待翻译的条目" }));
    }
    let (res, engine, err) = translate_titles_impl(&js, &todo).await;
    let mut translated = 0usize;
    for (i, zh) in res.into_iter().enumerate() {
        if let Some(zh) = zh {
            let (idx, _, _) = &todo[i];
            st.libs[pos].entries[*idx].title_zh = zh;
            translated += 1;
        }
    }
    save_store(&st)?;
    let _ = &app;
    let mut out = json!({ "translated": translated, "engine": engine });
    if let Some(e) = err {
        out["error"] = json!(e);
    }
    Ok(out)
}

// ───────────────────────── 飞牛媒体库接入（设置 → 数据源） ─────────────────────────

/// 飞牛媒体库清单 + 各库的 JAV 刮削开关现状
#[tauri::command]
pub async fn jav_fnos_libs(
    _app: AppHandle,
    state: tauri::State<'_, crate::AppState>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录飞牛".into());
    }
    let client = crate::fnapi::new_client();
    // fnapi::call 已解包 data；mediadb/list 的 data 是**数组**（前端 invoke<Lib[]> 同款），
    // 老版本可能给 {list:[…]}，两种都认
    let v = client
        .call(&cfg.server, "/v/api/v1/mediadb/list", "GET", &cfg.token, None)
        .await
        .map_err(|e| format!("读取媒体库失败: {e}"))?;
    let arr = match v.as_array().cloned() {
        Some(a) => a,
        None => v
            .get("list")
            .and_then(|x| x.as_array())
            .cloned()
            .unwrap_or_default(),
    };
    let saved = crate::jav_settings::load();
    let mut libs: Vec<Value> = Vec::new();
    for l in &arr {
        let guid = l.get("guid").and_then(|x| x.as_str()).unwrap_or("").to_string();
        if guid.is_empty() {
            continue;
        }
        let title = l
            .get("title")
            .or_else(|| l.get("name"))
            .and_then(|x| x.as_str())
            .unwrap_or("未命名媒体库")
            .to_string();
        let category = l
            .get("category")
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .to_string();
        let enabled = saved
            .fnos
            .libs
            .iter()
            .find(|x| x.guid == guid)
            .map(|x| x.enabled)
            .unwrap_or(false);
        libs.push(json!({ "guid": guid, "title": title, "category": category, "enabled": enabled }));
    }
    Ok(json!({ "libs": libs }))
}

/// 开/关某个飞牛媒体库的番号刮削
#[tauri::command]
pub async fn jav_fnos_set_lib(_app: AppHandle, guid: String, title: String, enabled: bool) -> Result<Value, String> {
    let mut js = crate::jav_settings::load();
    let guid = guid.trim().to_string();
    if guid.is_empty() {
        return Err("缺少媒体库 guid".into());
    }
    if let Some(x) = js.fnos.libs.iter_mut().find(|x| x.guid == guid) {
        x.enabled = enabled;
        if !title.trim().is_empty() {
            x.title = title;
        }
    } else {
        js.fnos.libs.push(crate::jav_settings::FnosLibCfg {
            guid,
            title: if title.trim().is_empty() { "未命名媒体库".into() } else { title },
            enabled,
        });
    }
    crate::jav_settings::save(&js)?;
    Ok(json!({ "ok": true }))
}

/// 扫描启用了番号刮削的飞牛媒体库：**递归下钻文件夹，把里面的视频文件拉出来**。
///
/// 飞牛的 JAV 库结构通常是「库 → 每部片一个文件夹（文件夹名=番号）→ 里面的视频文件」，
/// 顶层 item/list 看到的多是文件夹（类型还常标成 Movie）——只在顶层扫就等于对文件夹刮削。
/// 这里对每个顶层条目下钻（parent_guid + exclude_grouped_video=0），收集真实视频文件；
/// 识别优先级：文件名 → 所在文件夹名（JAV 库的文件夹名基本就是番号）。
/// 用户勾选库 = 全量入库：番号命中的按番号刮削，没命中的以「无番号」入库，
/// 刮削成功的每个视频在 JavHub 单独成卡。
#[tauri::command]
pub async fn jav_fnos_scan(_app: AppHandle, state: tauri::State<'_, crate::AppState>) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录飞牛".into());
    }
    let js = crate::jav_settings::load();
    let enabled: Vec<&crate::jav_settings::FnosLibCfg> = js.fnos.libs.iter().filter(|x| x.enabled).collect();
    if enabled.is_empty() {
        return Err("还没有启用任何飞牛媒体库（设置 → 数据源）".into());
    }
    let client = crate::fnapi::new_client();
    const PAGE_SIZE: i64 = 200;
    const MAX_PAGES_PER_DIR: i64 = 10;
    const MAX_DEPTH: usize = 4;
    const MAX_CALLS_PER_LIB: usize = 150; // 防异常大树拖死：每库最多 150 次列目录

    /// 列一个目录的全部条目（自动翻页）。mode: root=ancestor_guid 库根；dir=parent_guid 下钻
    async fn list_dir(
        client: &crate::fnapi::FnClient,
        server: &str,
        token: &str,
        mode: &str,
        guid: &str,
    ) -> Result<Vec<Value>, String> {
        let mut out: Vec<Value> = Vec::new();
        for page in 1..=MAX_PAGES_PER_DIR {
            let body = if mode == "root" {
                json!({
                    "ancestor_guid": guid,
                    "exclude_grouped_video": 1,
                    "sort_type": "ASC", "sort_column": "sort_title",
                    "page_size": PAGE_SIZE, "page": page,
                    "tags": { "type": ["Movie", "TV", "Directory", "Video", "LiveChannel"] }
                })
            } else {
                json!({
                    "parent_guid": guid,
                    "exclude_grouped_video": 0,
                    "sort_type": "ASC", "sort_column": "sort_title",
                    "page_size": PAGE_SIZE, "page": page,
                    "tags": { "type": ["Movie", "TV", "Directory", "Video", "LiveChannel"] }
                })
            };
            let v = client
                .call(server, "/v/api/v1/item/list", "POST", token, Some(body))
                .await?;
            let Some(list) = v.get("list").and_then(|x| x.as_array()) else { break };
            if list.is_empty() {
                break;
            }
            out.extend(list.iter().cloned());
            if (list.len() as i64) < PAGE_SIZE {
                break;
            }
        }
        Ok(out)
    }

    let mut results: Vec<Value> = Vec::new();
    for lib in enabled {
        let mut cands: Vec<JavCandidate> = Vec::new();
        let mut calls = 0usize;
        // 顶层枚举：每个顶层条目都是一个「片子容器」（文件夹），逐个下钻
        let tops = match list_dir(&client, &cfg.server, &cfg.token, "root", &lib.guid).await {
            Ok(v) => v,
            Err(e) => {
                results.push(json!({ "guid": lib.guid, "title": lib.title, "error": format!("读取条目失败: {e}") }));
                continue;
            }
        };
        calls += 1;
        for top in &tops {
            if calls >= MAX_CALLS_PER_LIB {
                break;
            }
            let guid = top.get("guid").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let title = top
                .get("title")
                .or_else(|| top.get("sort_title"))
                .and_then(|x| x.as_str())
                .unwrap_or("")
                .to_string();
            if guid.is_empty() {
                continue;
            }
            // 下钻收集这个容器里的视频文件（BFS，深度受限）
            let mut files: Vec<(String, String)> = Vec::new(); // (guid, 文件名)
            let mut queue: std::collections::VecDeque<(String, String, usize)> =
                std::collections::VecDeque::new();
            queue.push_back((guid.clone(), title.clone(), 0));
            while let Some((fguid, _fname, depth)) = queue.pop_front() {
                if calls >= MAX_CALLS_PER_LIB || depth >= MAX_DEPTH {
                    continue;
                }
                calls += 1;
                let Ok(items) = list_dir(&client, &cfg.server, &cfg.token, "dir", &fguid).await else { continue };
                if items.is_empty() {
                    continue;
                }
                for it in &items {
                    let ig = it.get("guid").and_then(|x| x.as_str()).unwrap_or("").to_string();
                    let ity = it.get("title").or_else(|| it.get("sort_title")).and_then(|x| x.as_str()).unwrap_or("").to_string();
                    if ig.is_empty() || ity.is_empty() {
                        continue;
                    }
                    let typ = it.get("type").and_then(|x| x.as_str()).unwrap_or("").to_string();
                    if typ.eq_ignore_ascii_case("Directory") {
                        queue.push_back((ig.clone(), ity, depth + 1));
                    } else {
                        files.push((ig, ity));
                    }
                }
            }
            if files.is_empty() {
                // 下钻没拿到文件：顶层条目可能本身就是单视频文件，按原条目收
                files.push((guid, title.clone()));
            }
            // 每个视频文件一个候选；识别用「文件名 + 所在文件夹名」两级
            for (fg, fname) in files {
                cands.push(JavCandidate { file_id: fg, parent: title.clone(), name: fname, size: 0 });
            }
        }
        // 用户明确勾选了这个媒体库 = 库里默认都是 JAV 内容：**只收番号命中的视频**，
        // 没命中的（录屏/游戏录像/无番号杂项）不进 JavHub —— 展示墙只留有海报数据的。
        // 识别优先级：文件名（附文件夹呼应）→ 文件夹名（JAV 库文件夹名=番号）。
        let matched_total = cands.len();
        let mut matched: Vec<(usize, Detection)> = Vec::new();
        for (i, c) in cands.iter().enumerate() {
            if let Some(d) = detect(&c.name, &c.parent)
                .filter(|d| d.category != CATEGORY_WESTERN)
                .or_else(|| detect(&c.parent, "").filter(|d| d.category != CATEGORY_WESTERN))
            {
                matched.push((i, d));
            }
        }
        let entries = ingest_scan(&format!("fnos:{}", lib.guid), &cands, &matched, false, true).unwrap_or(0);
        // 清掉历史遗留的无番号条目（旧版全量入库留下的）：JavHub 只展示有番号的
        let mut st = load_store();
        if let Some(pos) = st.libs.iter().position(|l| l.provider == format!("fnos:{}", lib.guid)) {
            let before = st.libs[pos].entries.len();
            st.libs[pos].entries.retain(|e| e.category != CATEGORY_UNKNOWN);
            if before != st.libs[pos].entries.len() {
                let _ = save_store(&st);
            }
        }
        results.push(json!({
            "guid": lib.guid, "title": lib.title,
            "videos": matched_total, "javDetected": matched.len(), "entries": entries,
        }));
        tokio::time::sleep(std::time::Duration::from_millis(300)).await;
    }
    Ok(json!({ "results": results }))
}

/// 单条刮削（详情抽屉的「重新刮削」）：强制重跑一遍引擎链
#[tauri::command]
pub async fn jav_entry_scrape(app: AppHandle, provider: String, code_key: String) -> Result<Value, String> {
    let settings = crate::jav_settings::load();
    let ctx = Ctx::new(settings.clone());
    let mut st = load_store();
    let Some(pos) = st.libs.iter().position(|l| l.provider == provider) else {
        return Err("该网盘还没有 JAV 库".into());
    };
    let Some(idx) = st.libs[pos].entries.iter().position(|e| e.code_key == code_key) else {
        return Err("条目不存在".into());
    };
    if st.libs[pos].entries[idx].files.is_empty() {
        return Err("该条目没有可播放的文件记录，请先重新扫描".into());
    }
    let mut cur = st.libs[pos].entries[idx].clone();
    scrape_one(&ctx, &app, &mut cur, true).await;
    st.libs[pos].entries[idx] = cur.clone();
    save_store(&st)?;
    Ok(json!({ "ok": cur.status == 1, "entry": entry_view(&cur) }))
}

/// 用户评分（1~10；0 = 清除）。与站点评分分开存，重刮不覆盖。
#[tauri::command]
pub async fn jav_entry_rate(provider: String, code_key: String, value: f64) -> Result<Value, String> {
    let mut st = load_store();
    let Some(pos) = st.libs.iter().position(|l| l.provider == provider) else {
        return Err("该网盘还没有 JAV 库".into());
    };
    let Some(idx) = st.libs[pos].entries.iter().position(|e| e.code_key == code_key) else {
        return Err("条目不存在".into());
    };
    st.libs[pos].entries[idx].user_rating = value.clamp(0.0, 10.0);
    st.libs[pos].entries[idx].updated_at_ms = now_ms();
    save_store(&st)?;
    Ok(json!({ "userRating": st.libs[pos].entries[idx].user_rating }))
}

// ───────────────────────── 本地文件夹数据源 ─────────────────────────

/// 扫描设置里的本地视频文件夹：只读遍历（深度/扩展名/跳过目录走扫描规则设置），
/// 番号命中的入库（provider = "local:<目录绝对路径>"）；没命中的不收（与飞牛口径一致：
/// 海报墙只留有番号数据的）。播放走 jav_local_play 直投 mpv。
#[tauri::command]
pub async fn jav_local_scan(app: AppHandle) -> Result<Value, String> {
    let js = crate::jav_settings::load();
    let dirs = js.local.dirs.clone();
    if dirs.is_empty() {
        return Err("还没有添加本地文件夹（设置 → 数据源）".into());
    }
    let exts: Vec<String> = js
        .scan
        .video_exts
        .iter()
        .map(|x| x.trim_start_matches('.').to_ascii_lowercase())
        .collect();
    let skip: Vec<String> = js.scan.skip_dirs.iter().map(|x| x.to_ascii_lowercase()).collect();
    let prefixes: Vec<String> = js.scan.skip_prefixes.iter().map(|x| x.to_ascii_lowercase()).collect();
    let max_depth = js.scan.max_depth as usize;
    let _root_of = |provider: &str| provider.strip_prefix("local:").unwrap_or(provider).to_string();

    let results: Vec<Value> = tauri::async_runtime::spawn_blocking(move || {
        let mut results: Vec<Value> = Vec::new();
        for dir in &dirs {
            let provider = format!("local:{dir}");
            let mut cands: Vec<JavCandidate> = Vec::new();
            let mut stack: Vec<(std::path::PathBuf, usize)> = vec![(std::path::PathBuf::from(dir), 0)];
            while let Some((d, depth)) = stack.pop() {
                let Ok(rd) = std::fs::read_dir(&d) else { continue };
                for entry in rd.flatten() {
                    let name = entry.file_name().to_string_lossy().to_string();
                    let l = name.to_ascii_lowercase();
                    let p = entry.path();
                    if p.is_dir() {
                        if depth < max_depth
                            && !l.starts_with('.')
                            && !skip.iter().any(|x| l == *x)
                            && !prefixes.iter().any(|x| l.starts_with(x.as_str()))
                        {
                            stack.push((p, depth + 1));
                        }
                        continue;
                    }
                    let Some(ext) = p.extension().map(|x| x.to_string_lossy().to_ascii_lowercase()) else { continue };
                    if !exts.contains(&ext) {
                        continue;
                    }
                    let parent = d
                        .file_name()
                        .map(|x| x.to_string_lossy().to_string())
                        .unwrap_or_else(|| dir.clone());
                    cands.push(JavCandidate {
                        file_id: p.to_string_lossy().to_string(),
                        parent,
                        name,
                        size: entry.metadata().map(|m| m.len()).unwrap_or(0),
                    });
                }
            }
            let matched_total = cands.len();
            let (_, matched) = split_candidates(&cands);
            let entries =
                ingest_scan(&provider, &cands, &matched, false, js.scan.merge_multipart).unwrap_or(0);
            results.push(json!({
                "dir": dir, "videos": matched_total,
                "javDetected": matched.len(), "entries": entries,
            }));
        }
        results
    })
    .await
    .map_err(|e| format!("扫描任务失败: {e}"))?;
    let _ = &app;
    Ok(json!({ "results": results }))
}

/// 播放本地视频文件（绝对路径直投 mpv，无需代理/直链解析）
#[tauri::command]
pub async fn jav_local_play(
    app: AppHandle,
    state: tauri::State<'_, crate::AppState>,
    path: String,
) -> Result<(), String> {
    let p = std::path::PathBuf::from(path.trim());
    if !p.is_file() {
        return Err(format!("文件不存在或已移走：{}", p.display()));
    }
    let name = p
        .file_name()
        .map(|x| x.to_string_lossy().to_string())
        .unwrap_or_else(|| "video".into());
    let cfg = state.config.read().await.clone();
    crate::player::launch(&app, &state, &cfg, &p.to_string_lossy(), &name, 0.0, 0.0, None, &[], None, true)
        .await
}

