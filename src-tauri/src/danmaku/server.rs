//! 纯 Rust 本地 HTTP/1.1 弹幕与 NAS 字幕服务（监听 `127.0.0.1:22347`）。
//!
//! 全面替代 Node.js `danmaku-shim.cjs`，零反代、零 Node 子进程：
//!   GET /health                  → { ok: true, ready: true, engine: "rust" }
//!   GET /danmaku                 → 自建源 + B站 + 腾讯 + 爱奇艺 并发编排与合并
//!   GET /danmaku-candidates      → 自建源候选置顶 + B站四路候选
//!   GET /danmaku-pages           → B站分P列表
//!   GET /danmaku-by-bvid         → 手动选定 `bvid` / `pgc:` / `dmapi:` / `dmapi-all:` 直取
//!   GET /danmaku-cookie-status   → B站 Cookie 体检并刷新 `bili_cookie_status.json`
//!   GET /nas-subtitles           → NAS 外挂字幕列表
//!   GET /nas-subtitle-file       → 下载并缓存单条 NAS 外挂字幕
//!   GET /nas-subtitle-search     → fnOS 在线字幕搜索
//!   GET /nas-subtitle-download   → fnOS 在线字幕下载并缓存
//!   POST /nas-delete             → 彻底删除当前 NAS 源视频及同目录同前缀字幕（mpv KP_DEL）

use crate::danmaku::bilibili;
use crate::danmaku::nas_sub_http;
use crate::danmaku::orchestrator;
use crate::danmaku::types::DanmuConfigFile;
use crate::danmaku::xml;
use serde_json::{json, Value};
use std::collections::HashMap;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

struct ServerHandle {
    stop: Arc<AtomicBool>,
    join: Option<std::thread::JoinHandle<()>>,
}

static SERVER: Mutex<Option<ServerHandle>> = Mutex::new(None);

#[allow(dead_code)]
pub fn is_running() -> bool {
    SERVER.lock().unwrap_or_else(|e| e.into_inner()).is_some()
}

/// 启动纯 Rust 弹幕服务（幂等）。
pub fn start(listen: u16) -> Result<(), String> {
    let mut guard = SERVER.lock().unwrap_or_else(|e| e.into_inner());
    if guard.is_some() {
        return Ok(());
    }
    let listener = TcpListener::bind(("127.0.0.1", listen))
        .map_err(|e| format!("Rust 弹幕服务绑定 127.0.0.1:{listen} 失败: {e}"))?;
    let _ = listener.set_nonblocking(true);
    let stop = Arc::new(AtomicBool::new(false));
    let stop_thread = stop.clone();
    let join = std::thread::spawn(move || {
        while !stop_thread.load(Ordering::SeqCst) {
            match listener.accept() {
                Ok((stream, _addr)) => {
                    std::thread::spawn(move || {
                        let _ = stream.set_read_timeout(Some(Duration::from_secs(30)));
                        let _ = stream.set_write_timeout(Some(Duration::from_secs(200)));
                        handle_conn(stream);
                    });
                }
                Err(ref e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                    std::thread::sleep(Duration::from_millis(50));
                }
                Err(_) => break,
            }
        }
    });
    *guard = Some(ServerHandle {
        stop,
        join: Some(join),
    });
    // 启动时异步刷新一次 B站 Cookie 状态文件（供 Lua 面板读取，不阻塞监听）
    tauri::async_runtime::spawn(async move {
        let dir = crate::danmaku::current_script_dir();
        let _ = bilibili::refresh_cookie_status_file(dir.as_deref()).await;
    });
    crate::libmpv::trace(&format!(
        "[danmaku] 纯 Rust 弹幕服务已监听 127.0.0.1:{listen}"
    ));
    Ok(())
}

/// 停止纯 Rust 弹幕服务并释放端口。
pub fn stop() {
    let handle = SERVER.lock().unwrap_or_else(|e| e.into_inner()).take();
    if let Some(mut h) = handle {
        h.stop.store(true, Ordering::SeqCst);
        if let Some(join) = h.join.take() {
            let _ = join.join();
        }
        crate::libmpv::trace("[danmaku] 纯 Rust 弹幕服务已停止");
    }
}

fn status_reason(status: u16) -> &'static str {
    match status {
        200 => "OK",
        400 => "Bad Request",
        403 => "Forbidden",
        404 => "Not Found",
        413 => "Payload Too Large",
        500 => "Internal Server Error",
        502 => "Bad Gateway",
        _ => "Status",
    }
}

fn write_response(stream: &mut TcpStream, status: u16, content_type: &str, body: &[u8]) {
    let head = format!(
        "HTTP/1.1 {status} {}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        status_reason(status),
        body.len()
    );
    let _ = stream.write_all(head.as_bytes());
    let _ = stream.write_all(body);
    let _ = stream.flush();
}

fn find_subsequence(haystack: &[u8], needle: &[u8]) -> Option<usize> {
    haystack.windows(needle.len()).position(|w| w == needle)
}

const MAX_HEADER_BYTES: usize = 64 * 1024;
const MAX_REQUEST_BODY: usize = 4 * 1024 * 1024;

fn read_request(
    stream: &mut TcpStream,
) -> Result<(String, String, Vec<u8>), (u16, &'static str)> {
    let mut data: Vec<u8> = Vec::new();
    let mut tmp = [0u8; 4096];
    let header_end;
    loop {
        let n = stream
            .read(&mut tmp)
            .map_err(|_| (400u16, "读取请求失败"))?;
        if n == 0 {
            return Err((400, "连接在请求头完成前关闭"));
        }
        data.extend_from_slice(&tmp[..n]);
        if data.len() > MAX_HEADER_BYTES {
            return Err((400, "请求头过大"));
        }
        if let Some(pos) = find_subsequence(&data, b"\r\n\r\n") {
            header_end = pos + 4;
            break;
        }
    }
    let head = String::from_utf8_lossy(&data[..header_end]).to_string();
    let mut lines = head.split("\r\n");
    let req_line = lines.next().unwrap_or("");
    let mut parts = req_line.split_whitespace();
    let method = parts.next().unwrap_or("GET").to_string();
    let target = parts.next().unwrap_or("/").to_string();
    let mut content_length = 0usize;
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            if k.trim().eq_ignore_ascii_case("content-length") {
                content_length = v.trim().parse().unwrap_or(0);
            }
        }
    }
    if content_length > MAX_REQUEST_BODY {
        return Err((413, "请求体过大"));
    }
    let mut body = data[header_end..].to_vec();
    while body.len() < content_length {
        let n = stream
            .read(&mut tmp)
            .map_err(|_| (400u16, "读取请求体失败"))?;
        if n == 0 {
            break;
        }
        body.extend_from_slice(&tmp[..n]);
    }
    if body.len() > content_length && content_length > 0 {
        body.truncate(content_length);
    }
    Ok((method, target, body))
}

fn handle_conn(mut stream: TcpStream) {
    let (method, target, body) = match read_request(&mut stream) {
        Ok(r) => r,
        Err((status, msg)) => {
            let value = json!({"ok": false, "error": msg});
            let bytes = serde_json::to_vec(&value).unwrap_or_default();
            write_response(
                &mut stream,
                status,
                "application/json; charset=utf-8",
                &bytes,
            );
            return;
        }
    };
    let (status, ctype, resp) = tauri::async_runtime::block_on(route(&method, &target, &body));
    write_response(&mut stream, status, &ctype, &resp);
}

fn json_body(status: u16, value: &Value) -> (u16, String, Vec<u8>) {
    (
        status,
        "application/json; charset=utf-8".into(),
        serde_json::to_vec(value).unwrap_or_else(|_| b"{\"ok\":false}".to_vec()),
    )
}

fn target_path(target: &str) -> &str {
    target.split('?').next().unwrap_or(target)
}

fn query_params(target: &str) -> HashMap<String, String> {
    let q = target.split_once('?').map(|(_, q)| q).unwrap_or("");
    url::form_urlencoded::parse(q.as_bytes())
        .into_owned()
        .collect()
}

fn read_danmu_config() -> DanmuConfigFile {
    let path = std::env::temp_dir().join("anibox-danmu-config.json");
    std::fs::read_to_string(path)
        .ok()
        .and_then(|s| serde_json::from_str::<DanmuConfigFile>(&s).ok())
        .unwrap_or_default()
}

fn read_series_key() -> String {
    let path = std::env::temp_dir().join("anibox-play-meta.json");
    let Ok(raw) = std::fs::read_to_string(path) else {
        return String::new();
    };
    let Ok(v) = serde_json::from_str::<Value>(&raw) else {
        return String::new();
    };
    for k in ["parentGuid", "episodeGuid"] {
        if let Some(s) = v.get(k).and_then(|x| x.as_str()) {
            if !s.is_empty() {
                return s.to_string();
            }
        }
    }
    String::new()
}

fn parse_i64(q: &HashMap<String, String>, key: &str) -> Option<i64> {
    q.get(key).and_then(|s| s.trim().parse::<i64>().ok())
}

fn parse_u32(q: &HashMap<String, String>, key: &str) -> u32 {
    q.get(key)
        .and_then(|s| s.trim().parse::<i64>().ok())
        .map(|v| if v > 0 { v as u32 } else { 0 })
        .unwrap_or(0)
}

async fn route(method: &str, target: &str, body: &[u8]) -> (u16, String, Vec<u8>) {
    let path = target_path(target);
    let q = query_params(target);
    if method == "POST" {
        return match path {
            "/skip-manual" => handle_skip_manual_post(body).await,
            "/skip-manual-config" => json_body(200, &json!({ "ok": true })),
            "/nas-delete" => handle_nas_delete_post(body).await,
            _ => json_body(404, &json!({ "ok": false, "error": "未知 POST 端点" })),
        };
    }
    if method != "GET" && method != "HEAD" {
        return json_body(404, &json!({ "ok": false, "error": "不支持的请求方法" }));
    }
    match path {
        "/health" => json_body(
            200,
            &json!({
                "ok": true,
                "ready": true,
                "engine": "rust",
            }),
        ),
        "/skip-manual" => handle_skip_manual_get(&q).await,
        "/danmaku" => handle_danmaku(&q).await,
        "/danmaku-candidates" => handle_candidates(&q).await,
        "/danmaku-pages" => handle_pages(&q).await,
        "/danmaku-by-bvid" => handle_by_bvid(&q).await,
        "/danmaku-cookie-status" => {
            let dir = crate::danmaku::current_script_dir();
            let v = bilibili::refresh_cookie_status_file(dir.as_deref()).await;
            json_body(200, &v)
        }
        "/nas-subtitles" => {
            let (st, v) = nas_sub_http::handle_list(&q).await;
            json_body(st, &v)
        }
        "/nas-subtitle-file" => {
            let (st, v) = nas_sub_http::handle_file(&q).await;
            json_body(st, &v)
        }
        "/nas-subtitle-search" => {
            let (st, v) = nas_sub_http::handle_search(&q).await;
            json_body(st, &v)
        }
        "/nas-subtitle-download" => {
            let (st, v) = nas_sub_http::handle_download(&q).await;
            json_body(st, &v)
        }
        _ => json_body(404, &json!({ "ok": false, "error": "未知端点" })),
    }
}

/// 供 mpv `smart_skip/api.lua` 读取当前集精准 4 值（优先拉取 NAS 已分析/手动微调的片头片尾区间）。
async fn handle_skip_manual_get(q: &HashMap<String, String>) -> (u16, String, Vec<u8>) {
    let guid = q.get("guid").map(|s| s.trim()).unwrap_or("");
    if guid.is_empty() {
        return json_body(200, &json!({ "empty": true }));
    }
    if let Some(cfg) = crate::nas_service::get_cached_runtime_config() {
        if let Some(seg) = crate::nas_service::fetch_segments_quick(&cfg, guid).await {
            let intro_start = seg.intro_start.max(0.0);
            let intro_end = if seg.intro_end > intro_start { seg.intro_end } else { 0.0 };
            let outro_start = seg.credits_start.max(0.0);
            let outro_end = if seg.credits_end > outro_start {
                seg.credits_end
            } else if outro_start > 0.0 && seg.duration > outro_start {
                seg.duration
            } else {
                0.0
            };
            if intro_end > intro_start || outro_end > outro_start {
                return json_body(
                    200,
                    &json!({
                        "introStart": intro_start,
                        "introEnd": intro_end,
                        "outroStart": outro_start,
                        "outroEnd": outro_end,
                        "scope": "episode",
                        "source": seg.source,
                    }),
                );
            }
        }
    }
    json_body(200, &json!({ "empty": true }))
}

/// 接收 mpv `smart_skip` 面板手动打点并异步写回 NAS smart-skip 服务端，实现三端共享。
async fn handle_skip_manual_post(body: &[u8]) -> (u16, String, Vec<u8>) {
    let v: Value = serde_json::from_slice(body).unwrap_or_default();
    let guid = v.get("guid").and_then(|x| x.as_str()).unwrap_or("").trim();
    if guid.is_empty() {
        return json_body(400, &json!({ "ok": false, "error": "缺少 guid" }));
    }
    let intro_start = v.get("introStart").and_then(|x| x.as_f64()).unwrap_or(0.0).max(0.0);
    let intro_end = v.get("introEnd").and_then(|x| x.as_f64()).unwrap_or(0.0).max(0.0);
    let total_dur = v.get("totalDuration").and_then(|x| x.as_f64()).unwrap_or(0.0).max(0.0);
    let outro_len = v.get("outroLen").and_then(|x| x.as_f64()).unwrap_or(0.0).max(0.0);
    let mut outro_start = v.get("outroStart").and_then(|x| x.as_f64()).unwrap_or(0.0).max(0.0);
    let mut outro_end = v.get("outroEnd").and_then(|x| x.as_f64()).unwrap_or(0.0).max(0.0);
    if outro_start <= 0.0 && outro_len > 0.0 && total_dur > outro_len {
        outro_start = total_dur - outro_len;
        if outro_end <= outro_start {
            outro_end = total_dur;
        }
    }
    let synced = if let Some(cfg) = crate::nas_service::get_cached_runtime_config() {
        crate::nas_service::update_segment_quick(
            &cfg,
            guid,
            intro_start,
            intro_end,
            outro_start,
            outro_end,
        )
        .await
    } else {
        false
    };
    json_body(200, &json!({ "ok": true, "syncedNas": synced }))
}

/// 接收 mpv `anibox_delete.lua` 的 KP_DEL 二次确认请求，彻底删除当前 NAS 源视频及同名字幕。
async fn handle_nas_delete_post(body: &[u8]) -> (u16, String, Vec<u8>) {
    let v: Value = serde_json::from_slice(body).unwrap_or_default();
    let guid = v.get("guid").and_then(|x| x.as_str()).unwrap_or("").trim();
    if guid.is_empty() {
        return json_body(400, &json!({ "ok": false, "error": "缺少 guid" }));
    }
    let media_guid = v
        .get("media_guid")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim();
    let Some(cfg) = crate::nas_service::get_cached_runtime_config() else {
        return json_body(500, &json!({ "ok": false, "error": "未找到 NAS 配置" }));
    };
    match crate::nas_delete::delete_item(
        &cfg,
        guid,
        if media_guid.is_empty() {
            None
        } else {
            Some(media_guid)
        },
    )
    .await
    {
        Ok(v) => json_body(200, &v),
        Err(e) => json_body(200, &json!({ "ok": false, "error": e })),
    }
}

async fn handle_danmaku(q: &HashMap<String, String>) -> (u16, String, Vec<u8>) {
    let title = q.get("title").cloned().unwrap_or_default();
    let out = q.get("out").cloned().unwrap_or_default();
    if title.trim().is_empty() || out.trim().is_empty() {
        return json_body(400, &json!({"ok": false, "error": "缺少 title 或 out 参数"}));
    }
    if !xml::is_safe_path(&out) {
        return json_body(
            403,
            &json!({"ok": false, "error": "out 路径不在允许的弹幕缓存目录内"}),
        );
    }

    let cfg = read_danmu_config();
    let dir = crate::danmaku::current_script_dir();
    let ep = parse_i64(q, "ep").unwrap_or(0);
    let season = parse_u32(q, "season");
    let threshold = parse_i64(q, "threshold").unwrap_or(0);
    let alt = q.get("alt").cloned().unwrap_or_default();
    let is_preview = q.get("preview").map(|s| s == "1").unwrap_or(false);
    let mut series = q.get("guid").cloned().unwrap_or_default();
    if series.is_empty() && !is_preview {
        series = read_series_key();
    }

    let res = orchestrator::run_all(
        &cfg,
        dir.as_deref(),
        &title,
        ep,
        &out,
        threshold,
        season,
        &series,
        &alt,
    )
    .await;
    json_body(200, &res)
}

async fn handle_candidates(q: &HashMap<String, String>) -> (u16, String, Vec<u8>) {
    let title = q.get("title").cloned().unwrap_or_default();
    if title.trim().is_empty() {
        return json_body(400, &json!({"ok": false, "error": "缺少 title 参数"}));
    }
    let ep = parse_i64(q, "ep").unwrap_or(0);
    let season = parse_u32(q, "season");
    let cfg = read_danmu_config();
    let dir = crate::danmaku::current_script_dir();
    let res = orchestrator::candidates(&cfg, dir.as_deref(), &title, ep, season).await;
    json_body(200, &res)
}

async fn handle_pages(q: &HashMap<String, String>) -> (u16, String, Vec<u8>) {
    let bvid = q.get("bvid").cloned().unwrap_or_default();
    if bvid.trim().is_empty() {
        return json_body(400, &json!({"ok": false, "error": "缺少 bvid 参数"}));
    }
    let dir = crate::danmaku::current_script_dir();
    let res = bilibili::list_pages(dir.as_deref(), &bvid).await;
    json_body(200, &res)
}

async fn handle_by_bvid(q: &HashMap<String, String>) -> (u16, String, Vec<u8>) {
    let title = q.get("title").cloned().unwrap_or_default();
    let bvid = q.get("bvid").cloned().unwrap_or_default();
    let out = q.get("out").cloned().unwrap_or_default();
    if bvid.trim().is_empty() || out.trim().is_empty() {
        return json_body(400, &json!({"ok": false, "error": "缺少 bvid 或 out 参数"}));
    }
    if !xml::is_safe_path(&out) {
        return json_body(
            403,
            &json!({"ok": false, "error": "out 路径不在允许的弹幕缓存目录内"}),
        );
    }
    let ep = parse_i64(q, "ep").unwrap_or(0);
    let cid = parse_i64(q, "cid").unwrap_or(0);
    let mut series = q.get("guid").cloned().unwrap_or_default();
    if series.is_empty() {
        series = read_series_key();
    }
    let cfg = read_danmu_config();
    let dir = crate::danmaku::current_script_dir();
    let res = orchestrator::fetch_by_bvid(
        &cfg,
        dir.as_deref(),
        &title,
        &bvid,
        &out,
        ep,
        cid,
        &series,
    )
    .await;
    json_body(200, &res)
}
