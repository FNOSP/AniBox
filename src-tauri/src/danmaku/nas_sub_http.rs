//! NAS 外挂字幕本地 HTTP 端点处理器（纯 Rust，替代 Node `danmaku-shim.cjs` 的 `/nas-subtitle*`）。
//!
//! 直接复用 `crate::nas_subtitle` 与 `crate::fnapi`，零重复实现、Authx 签名与主进程完全同源。

use crate::fnapi;
use crate::nas_subtitle::{self, NasCtx, SubStream};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::{Mutex, OnceLock};

fn media_guid_cache() -> &'static Mutex<HashMap<String, String>> {
    static C: OnceLock<Mutex<HashMap<String, String>>> = OnceLock::new();
    C.get_or_init(|| Mutex::new(HashMap::new()))
}

fn ctx_from_query(q: &HashMap<String, String>) -> Result<NasCtx, String> {
    let item_guid = q.get("itemGuid").cloned().unwrap_or_default();
    let token = q.get("token").cloned().unwrap_or_default();
    let domain = q.get("domain").cloned().unwrap_or_default();
    if item_guid.is_empty() || token.is_empty() || domain.is_empty() {
        return Err("缺少 itemGuid / token / domain 参数".into());
    }
    Ok(NasCtx {
        item_guid,
        token,
        domain,
        fallback_token: String::new(),
    })
}

fn sub_title_of(s: &SubStream, idx: usize) -> String {
    if !s.title.trim().is_empty() {
        return s.title.trim().to_string();
    }
    let lang = s.language.trim();
    if !lang.is_empty() && lang != "und" {
        format!("{lang} 字幕#{}", idx + 1)
    } else {
        format!("字幕#{}", idx + 1)
    }
}

async fn resolve_media_guid(ctx: &NasCtx) -> Result<String, String> {
    if let Some(hit) = media_guid_cache()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .get(&ctx.item_guid)
        .cloned()
    {
        return Ok(hit);
    }
    let cli = fnapi::new_client();
    let r = cli
        .call(
            &ctx.domain,
            "/v/api/v1/play/info",
            "POST",
            &ctx.token,
            Some(json!({ "item_guid": ctx.item_guid })),
        )
        .await?;
    let mg = r
        .get("data")
        .and_then(|d| d.get("media_guid"))
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();
    if mg.is_empty() {
        return Err("play/info 未返回 media_guid（无法换算字幕检索目标）".into());
    }
    media_guid_cache()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .insert(ctx.item_guid.clone(), mg.clone());
    Ok(mg)
}

pub async fn handle_list(q: &HashMap<String, String>) -> (u16, Value) {
    let ctx = match ctx_from_query(q) {
        Ok(c) => c,
        Err(e) => return (400, json!({ "ok": false, "error": e })),
    };
    match nas_subtitle::fetch_streams(&ctx).await {
        Ok(streams) => {
            let items: Vec<Value> = streams
                .iter()
                .filter(|s| s.external)
                .enumerate()
                .map(|(i, s)| {
                    json!({
                        "guid": s.guid,
                        "title": sub_title_of(s, i),
                        "format": if s.format.is_empty() { "srt" } else { &s.format },
                        "language": s.language,
                        "is_default": s.is_default,
                    })
                })
                .collect();
            (200, json!({ "ok": true, "items": items }))
        }
        Err(e) => (500, json!({ "ok": false, "error": e })),
    }
}

pub async fn handle_file(q: &HashMap<String, String>) -> (u16, Value) {
    let ctx = match ctx_from_query(q) {
        Ok(c) => c,
        Err(e) => return (400, json!({ "ok": false, "error": e })),
    };
    let guid = q.get("guid").cloned().unwrap_or_default();
    if guid.is_empty() {
        return (400, json!({ "ok": false, "error": "缺少 guid 参数" }));
    }
    let streams = match nas_subtitle::fetch_streams(&ctx).await {
        Ok(s) => s,
        Err(e) => return (200, json!({ "ok": false, "error": e })),
    };
    let (idx, target) = match streams.iter().enumerate().find(|(_, s)| s.guid == guid) {
        Some((i, s)) => (i, s.clone()),
        None => (
            0,
            SubStream {
                guid: guid.clone(),
                title: String::new(),
                format: "srt".into(),
                language: String::new(),
                is_default: 0,
                external: true,
            },
        ),
    };
    let title = sub_title_of(&target, idx);
    let mut sub = target;
    sub.title = title.clone();
    match nas_subtitle::download_subtitle(&ctx, &sub).await {
        Ok(path) => (
            200,
            json!({
                "ok": true,
                "path": path.to_string_lossy(),
                "title": title,
            }),
        ),
        Err(e) => (200, json!({ "ok": false, "error": e })),
    }
}

pub async fn handle_search(q: &HashMap<String, String>) -> (u16, Value) {
    let ctx = match ctx_from_query(q) {
        Ok(c) => c,
        Err(e) => return (400, json!({ "ok": false, "error": e })),
    };
    let lan = q
        .get("lan")
        .filter(|s| !s.is_empty())
        .cloned()
        .unwrap_or_else(|| "zh-CN".into());
    let mg = match resolve_media_guid(&ctx).await {
        Ok(m) => m,
        Err(e) => return (200, json!({ "ok": false, "error": e })),
    };
    let cli = fnapi::new_client();
    let r = match cli
        .call(
            &ctx.domain,
            "/v/api/v1/subtitle/search",
            "POST",
            &ctx.token,
            Some(json!({ "lan": lan, "media_guid": mg })),
        )
        .await
    {
        Ok(v) => v,
        Err(e) => return (200, json!({ "ok": false, "error": e })),
    };
    if r.get("code").and_then(|c| c.as_i64()) != Some(0) {
        let msg = r
            .get("msg")
            .or_else(|| r.get("message"))
            .and_then(|v| v.as_str())
            .unwrap_or("fnOS 在线字幕搜索失败");
        return (200, json!({ "ok": false, "error": msg }));
    }
    let items = r
        .get("data")
        .and_then(|d| d.get("subtitles"))
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();
    (200, json!({ "ok": true, "items": items }))
}

pub async fn handle_download(q: &HashMap<String, String>) -> (u16, Value) {
    let ctx = match ctx_from_query(q) {
        Ok(c) => c,
        Err(e) => return (400, json!({ "ok": false, "error": e })),
    };
    let trim_id = q.get("trimId").cloned().unwrap_or_default();
    if trim_id.is_empty() {
        return (400, json!({ "ok": false, "error": "缺少 trimId 参数" }));
    }
    let mg = match resolve_media_guid(&ctx).await {
        Ok(m) => m,
        Err(e) => return (200, json!({ "ok": false, "error": e })),
    };
    let cli = fnapi::new_client();
    let r = match cli
        .call(
            &ctx.domain,
            "/v/api/v1/subtitle/download",
            "POST",
            &ctx.token,
            Some(json!({
                "media_guid": mg,
                "trim_id": trim_id,
                "sync_download": 1,
            })),
        )
        .await
    {
        Ok(v) => v,
        Err(e) => return (200, json!({ "ok": false, "error": e })),
    };
    if r.get("code").and_then(|c| c.as_i64()) != Some(0) {
        let msg = r
            .get("msg")
            .or_else(|| r.get("message"))
            .and_then(|v| v.as_str())
            .unwrap_or("fnOS 在线字幕下载失败");
        return (200, json!({ "ok": false, "error": msg }));
    }
    let Some(data) = r.get("data") else {
        return (200, json!({ "ok": false, "error": "fnOS 未返回字幕信息" }));
    };
    let guid = data
        .get("guid")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();
    if guid.is_empty() {
        return (200, json!({ "ok": false, "error": "fnOS 未返回新字幕流的 guid" }));
    }
    let lang = data
        .get("language")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let raw_title = data
        .get("title")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let name = if !raw_title.is_empty() {
        raw_title
    } else if !lang.is_empty() {
        lang.clone()
    } else {
        "在线字幕".into()
    };
    let fmt = data
        .get("format")
        .and_then(|v| v.as_str())
        .unwrap_or("srt")
        .to_string();
    let sub = SubStream {
        guid: guid.clone(),
        title: name.clone(),
        format: fmt,
        language: lang,
        is_default: 0,
        external: true,
    };
    match nas_subtitle::download_subtitle(&ctx, &sub).await {
        Ok(path) => (
            200,
            json!({
                "ok": true,
                "path": path.to_string_lossy(),
                "title": name,
                "guid": guid,
            }),
        ),
        Err(e) => (200, json!({ "ok": false, "error": e })),
    }
}
