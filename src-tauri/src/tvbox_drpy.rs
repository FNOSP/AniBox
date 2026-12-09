//! TVBox 纯 JS 源（drpy / drpy2 / CatVod Open JS）沙箱执行引擎。
//!
//! 架构设计（零新增 C/Rust 重型依赖，完全复用既有 WebView2 基建）：
//!   1. 按需懒启动一个本地回环 HTTP 桥（`127.0.0.1:0`，随机 32 字节 hex token 鉴权）：
//!      - `GET /sandbox?token=...`：返回同源空白 HTML 并内嵌 `tvbox_drpy_runtime.js`；
//!      - `POST /req`（校验 `X-Drpy-Token`）：接收沙箱内同步 XHR 发起的 HTTP 请求，
//!        由 Rust `reqwest` 执行真实上游请求（无 CORS 限制、支持自定义 UA/Referer/Cookie/重定向控制）。
//!   2. 复用 `webrs_webview.rs` 的常驻隐藏 WebView2 单例（`DRPY_LABEL = "webrs-drpy"`）：
//!      - 全局异步互斥锁串行执行，避免并发互相污染沙箱；
//!      - 执行完毕自动 `park_webview`（120s 闲置自动销毁进程释放内存），App 退出统一清理。
//!   3. 脚本拉取自带公共 GitHub 反代容错（如 `ghproxy.net` 失效时自动回退直连 `raw.githubusercontent.com`）
//!      以及 10 分钟内存缓存，避免重复拉取。

use std::collections::HashMap;
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};

use serde_json::{json, Value};
use tauri::{AppHandle, Manager};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;

use crate::tvbox_t4::{decode_play_ref, encode_play_ref, parse_play_json, T4PlayResult};
use crate::webrs_webview::{
    ensure_persistent, eval_json_timeout, main_window_browser_args, park_webview, DRPY_LABEL,
    WEBVIEW_UA,
};

const DRPY_RUNTIME_JS: &str = include_str!("tvbox_drpy_runtime.js");

/// 规则脚本内存缓存 TTL（10 分钟）。
const SCRIPT_CACHE_TTL: Duration = Duration::from_secs(600);
/// 沙箱单次调用总超时（秒）。
const DRPY_EXEC_TIMEOUT_SECS: u64 = 25;

// ───────────────────────── 本地回环同步 HTTP 桥 ─────────────────────────

struct BridgeInfo {
    port: u16,
    token: String,
}

static BRIDGE: tokio::sync::OnceCell<BridgeInfo> = tokio::sync::OnceCell::const_new();

fn gen_token() -> String {
    let a: u64 = rand::random();
    let b: u64 = rand::random();
    format!("{a:016x}{b:016x}")
}

fn http_client(follow_redirect: bool, timeout_ms: u64) -> Result<reqwest::Client, String> {
    let policy = if follow_redirect {
        reqwest::redirect::Policy::limited(8)
    } else {
        reqwest::redirect::Policy::none()
    };
    reqwest::Client::builder()
        .danger_accept_invalid_certs(true)
        .redirect(policy)
        .connect_timeout(Duration::from_secs(8))
        .timeout(Duration::from_millis(timeout_ms.clamp(2_000, 20_000)))
        .build()
        .map_err(|e| format!("HTTP 客户端构建失败: {e}"))
}

async fn ensure_bridge() -> Result<&'static BridgeInfo, String> {
    BRIDGE
        .get_or_try_init(|| async {
            let listener = TcpListener::bind("127.0.0.1:0")
                .await
                .map_err(|e| format!("绑定 drpy 本地桥失败: {e}"))?;
            let port = listener
                .local_addr()
                .map_err(|e| format!("读取 drpy 桥端口失败: {e}"))?
                .port();
            let token = gen_token();
            let tok_clone = token.clone();
            tokio::spawn(async move {
                loop {
                    let Ok((stream, _)) = listener.accept().await else {
                        break;
                    };
                    let tok = tok_clone.clone();
                    tokio::spawn(async move {
                        let _ = handle_conn(stream, &tok).await;
                    });
                }
            });
            crate::libmpv::trace(&format!("[drpy] 本地同步代理桥已启动 127.0.0.1:{port}"));
            Ok(BridgeInfo { port, token })
        })
        .await
}

async fn handle_conn(mut stream: tokio::net::TcpStream, expected_token: &str) -> Result<(), ()> {
    let mut buf = Vec::with_capacity(4096);
    let mut tmp = [0u8; 4096];
    let header_end;
    loop {
        let n = stream.read(&mut tmp).await.map_err(|_| ())?;
        if n == 0 {
            return Ok(());
        }
        buf.extend_from_slice(&tmp[..n]);
        if let Some(pos) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            header_end = pos + 4;
            break;
        }
        if buf.len() > 256 * 1024 {
            return Ok(());
        }
    }
    let header_str = String::from_utf8_lossy(&buf[..header_end]).to_string();
    let mut lines = header_str.lines();
    let req_line = lines.next().unwrap_or("");
    let mut parts = req_line.split_whitespace();
    let method = parts.next().unwrap_or("");
    let path = parts.next().unwrap_or("");

    let mut content_len = 0usize;
    let mut req_token = String::new();
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            let lk = k.trim().to_ascii_lowercase();
            if lk == "content-length" {
                content_len = v.trim().parse().unwrap_or(0);
            } else if lk == "x-drpy-token" {
                req_token = v.trim().to_string();
            }
        }
    }

    if method == "GET" && path.starts_with("/sandbox") {
        let ok_tok = path
            .split_once("token=")
            .map(|(_, t)| t.split('&').next().unwrap_or("") == expected_token)
            .unwrap_or(false);
        if !ok_tok {
            write_http(&mut stream, "403 Forbidden", "text/plain", b"forbidden").await;
            return Ok(());
        }
        let html = format!(
            "<!doctype html><html><head><meta charset=\"utf-8\"></head><body>\
             <script>window.__DRPY_TOKEN__={tok};</script>\
             <script>{js}</script>\
             </body></html>",
            tok = serde_json::to_string(expected_token).unwrap_or_else(|_| "\"\"".into()),
            js = DRPY_RUNTIME_JS.replace("</script>", "<\\/script>"),
        );
        write_http(&mut stream, "200 OK", "text/html; charset=utf-8", html.as_bytes()).await;
        return Ok(());
    }

    if method == "POST" && path == "/req" {
        if req_token != expected_token {
            write_http(&mut stream, "403 Forbidden", "application/json", b"{\"error\":\"forbidden\"}").await;
            return Ok(());
        }
        if content_len > 2 * 1024 * 1024 {
            write_http(&mut stream, "413 Payload Too Large", "application/json", b"{\"error\":\"too large\"}").await;
            return Ok(());
        }
        while buf.len() < header_end + content_len {
            let n = stream.read(&mut tmp).await.map_err(|_| ())?;
            if n == 0 {
                break;
            }
            buf.extend_from_slice(&tmp[..n]);
        }
        let body_bytes = &buf[header_end..buf.len().min(header_end + content_len)];
        let resp_json = execute_proxy_req(body_bytes).await;
        let out = serde_json::to_vec(&resp_json).unwrap_or_else(|_| b"{}".to_vec());
        write_http(&mut stream, "200 OK", "application/json; charset=utf-8", &out).await;
        return Ok(());
    }

    write_http(&mut stream, "404 Not Found", "text/plain", b"not found").await;
    Ok(())
}

async fn write_http(stream: &mut tokio::net::TcpStream, status: &str, ct: &str, body: &[u8]) {
    let head = format!(
        "HTTP/1.1 {status}\r\nContent-Type: {ct}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len()
    );
    let _ = stream.write_all(head.as_bytes()).await;
    let _ = stream.write_all(body).await;
}

async fn execute_proxy_req(body_bytes: &[u8]) -> Value {
    let Ok(payload) = serde_json::from_slice::<Value>(body_bytes) else {
        return json!({ "code": 0, "headers": {}, "content": "" });
    };
    let url = payload.get("url").and_then(|v| v.as_str()).unwrap_or("").trim();
    if !(url.starts_with("http://") || url.starts_with("https://")) {
        return json!({ "code": 0, "headers": {}, "content": "" });
    }
    let method = payload
        .get("method")
        .and_then(|v| v.as_str())
        .unwrap_or("GET")
        .to_ascii_uppercase();
    let redirect = payload.get("redirect").and_then(|v| v.as_i64()).unwrap_or(1) != 0;
    let buffer_mode = payload.get("buffer").and_then(|v| v.as_i64()).unwrap_or(0);
    let timeout_ms = payload.get("timeout").and_then(|v| v.as_u64()).unwrap_or(15_000);

    let Ok(client) = http_client(redirect, timeout_ms) else {
        return json!({ "code": 0, "headers": {}, "content": "" });
    };
    let mut rb = match method.as_str() {
        "POST" => client.post(url),
        "PUT" => client.put(url),
        "HEAD" => client.head(url),
        _ => client.get(url),
    };
    if let Some(map) = payload.get("headers").and_then(|v| v.as_object()) {
        for (k, v) in map {
            if let Some(sv) = v.as_str() {
                if let Ok(hv) = reqwest::header::HeaderValue::from_str(sv) {
                    rb = rb.header(k.as_str(), hv);
                }
            }
        }
    }
    if method == "POST" || method == "PUT" {
        let body_str = payload.get("body").and_then(|v| v.as_str()).unwrap_or("");
        if !body_str.is_empty() {
            rb = rb.body(body_str.to_string());
        } else if let Some(data) = payload.get("data") {
            if let Some(s) = data.as_str() {
                rb = rb.body(s.to_string());
            } else if !data.is_null() {
                rb = rb
                    .header("content-type", "application/json")
                    .body(data.to_string());
            }
        }
    }

    let resp = match rb.send().await {
        Ok(r) => r,
        Err(_) => return json!({ "code": 0, "headers": {}, "content": "" }),
    };
    let code = resp.status().as_u16();
    let mut hdrs = serde_json::Map::new();
    for (k, v) in resp.headers() {
        if let Ok(sv) = v.to_str() {
            hdrs.insert(k.as_str().to_string(), json!(sv));
        }
    }
    let bytes = resp.bytes().await.unwrap_or_default();
    let content = if buffer_mode == 2 {
        use base64::Engine as _;
        base64::engine::general_purpose::STANDARD.encode(&bytes)
    } else {
        String::from_utf8_lossy(&bytes).into_owned()
    };
    json!({ "code": code, "headers": hdrs, "content": content })
}

// ───────────────────────── 规则脚本拉取、镜像回退与缓存 ─────────────────────────

fn script_cache() -> &'static Mutex<HashMap<String, (Instant, String)>> {
    static CACHE: OnceLock<Mutex<HashMap<String, (Instant, String)>>> = OnceLock::new();
    CACHE.get_or_init(|| Mutex::new(HashMap::new()))
}

/// 生成候选拉取地址：若原 URL 套了已失效的公共 GitHub 反代（如 ghproxy.net），
/// 自动附带剥离反代后的原始地址作为回退。
pub fn candidate_script_urls(raw: &str) -> Vec<String> {
    let u = raw.trim().to_string();
    let mut out = vec![u.clone()];
    // 形如 `https://ghproxy.net/https://raw.githubusercontent.com/...`
    for prefix in [
        "https://ghproxy.net/",
        "http://ghproxy.net/",
        "https://mirror.ghproxy.com/",
        "https://gh-proxy.com/",
        "https://ghfast.top/",
    ] {
        if let Some(rest) = u.strip_prefix(prefix) {
            if rest.starts_with("http://") || rest.starts_with("https://") {
                if !out.iter().any(|x| x == rest) {
                    out.push(rest.to_string());
                }
            }
        }
    }
    out
}

/// 决定本 drpy 源真正要执行的脚本地址：
/// - 常见 drpy2 配置中 `api` 指向 `drpy2.min.js`，`ext` 才是具体站点规则 `.js`（优先加载 `ext`）；
/// - 独立 CatVod JS 源中 `api` 本身就是站点脚本，直接加载 `api`。
pub fn resolve_target_script_url(api: &str, ext: &str) -> (String, String) {
    let api_t = api.trim();
    let ext_t = ext.trim();
    let api_is_drpy_engine = api_t.to_ascii_lowercase().contains("drpy");
    if api_is_drpy_engine && (ext_t.starts_with("http://") || ext_t.starts_with("https://")) {
        return (ext_t.to_string(), String::new());
    }
    if !api_t.is_empty() && (api_t.starts_with("http://") || api_t.starts_with("https://")) {
        return (api_t.to_string(), ext_t.to_string());
    }
    (ext_t.to_string(), String::new())
}

async fn load_script_text(url: &str) -> Result<String, String> {
    if let Ok(guard) = script_cache().lock() {
        if let Some((ts, txt)) = guard.get(url) {
            if ts.elapsed() < SCRIPT_CACHE_TTL {
                return Ok(txt.clone());
            }
        }
    }

    let client = http_client(true, 12_000)?;
    let cands = candidate_script_urls(url);
    let mut last_err = String::from("脚本拉取失败");
    for cand in &cands {
        match client
            .get(cand)
            .header("user-agent", "okhttp/3.15")
            .send()
            .await
        {
            Ok(resp) if resp.status().is_success() => {
                if let Ok(txt) = resp.text().await {
                    let t = txt.trim_start_matches('\u{feff}').to_string();
                    if !t.trim().is_empty() {
                        if let Ok(mut guard) = script_cache().lock() {
                            guard.insert(url.to_string(), (Instant::now(), t.clone()));
                        }
                        return Ok(t);
                    }
                }
            }
            Ok(resp) => {
                last_err = format!("拉取脚本 {cand} 返回 HTTP {}", resp.status());
            }
            Err(e) => {
                last_err = format!("拉取脚本 {cand} 失败: {e}");
            }
        }
    }
    Err(last_err)
}

// ───────────────────────── 隐藏 WebView2 沙箱调度 ─────────────────────────

fn drpy_exec_lock() -> &'static tokio::sync::Mutex<()> {
    static LOCK: OnceLock<tokio::sync::Mutex<()>> = OnceLock::new();
    LOCK.get_or_init(|| tokio::sync::Mutex::new(()))
}

async fn run_in_sandbox(app: &AppHandle, task: Value) -> Result<Value, String> {
    let _guard = drpy_exec_lock().lock().await;
    let bridge = ensure_bridge().await?;
    let sandbox_url = format!("http://127.0.0.1:{}/sandbox?token={}", bridge.port, bridge.token);
    let parsed_url = url::Url::parse(&sandbox_url).map_err(|e| format!("沙箱 URL 无效: {e}"))?;

    let browser_args = main_window_browser_args(app);
    let u_init = parsed_url.clone();
    let (label, created) = ensure_persistent(app, DRPY_LABEL, move |a, lbl| {
        let mut b = tauri::WebviewWindowBuilder::new(
            a,
            lbl,
            tauri::WebviewUrl::External(u_init.clone()),
        )
        .visible(false)
        .skip_taskbar(true)
        .inner_size(320.0, 240.0)
        .user_agent(WEBVIEW_UA);
        if let Some(args) = &browser_args {
            b = b.additional_browser_args(args);
        }
        b.build().map(|_| ())
    })
    .await?;

    let w = app
        .get_webview_window(&label)
        .ok_or_else(|| "drpy 沙箱窗口不可用".to_string())?;

    if !created {
        let _ = w.navigate(parsed_url);
    }

    // 等待沙箱运行时挂载完成（最多 5s）
    let mut ready = false;
    for _ in 0..50 {
        if let Some(s) = eval_json_timeout(&w, "typeof window.__ANIBOX_DRPY__ === 'object'", 2).await {
            if s.trim() == "true" {
                ready = true;
                break;
            }
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    if !ready {
        park_webview(app, &label);
        return Err("drpy JS 沙箱初始化超时".into());
    }

    let task_json = serde_json::to_string(&task).map_err(|e| format!("任务序列化失败: {e}"))?;
    let start_expr = format!("JSON.stringify(window.__ANIBOX_DRPY__.start({task_json}))");
    let raw_start = eval_json_timeout(&w, &start_expr, DRPY_EXEC_TIMEOUT_SECS).await;

    let res_val: Result<Value, String> = async {
        let raw_s = raw_start.ok_or_else(|| "drpy 规则执行超时".to_string())?;
        let first: Value = unwrap_eval_json(&raw_s)?;
        if first.get("done").and_then(|v| v.as_bool()).unwrap_or(false) {
            return extract_task_result(&first);
        }
        // 异步模块轮询（CatVod Open JS）
        let tid = first.get("id").and_then(|v| v.as_str()).unwrap_or("");
        let poll_expr = format!(
            "JSON.stringify(window.__ANIBOX_DRPY__.poll({}))",
            serde_json::to_string(tid).unwrap_or_else(|_| "\"\"".into())
        );
        let deadline = Instant::now() + Duration::from_secs(DRPY_EXEC_TIMEOUT_SECS);
        while Instant::now() < deadline {
            tokio::time::sleep(Duration::from_millis(120)).await;
            if let Some(p) = eval_json_timeout(&w, &poll_expr, 5).await {
                let pv = unwrap_eval_json(&p)?;
                if pv.get("done").and_then(|v| v.as_bool()).unwrap_or(false) {
                    return extract_task_result(&pv);
                }
            }
        }
        Err("JS 爬虫异步执行超时".into())
    }
    .await;

    park_webview(app, &label);
    res_val
}

/// WebView2 `eval_with_callback` 对字符串返回值会再包一层 JSON 引号，这里做两层解包。
fn unwrap_eval_json(raw: &str) -> Result<Value, String> {
    let v: Value = serde_json::from_str(raw.trim())
        .map_err(|e| format!("解析沙箱返回失败: {e}"))?;
    if let Some(inner) = v.as_str() {
        serde_json::from_str(inner).map_err(|e| format!("解析沙箱内层 JSON 失败: {e}"))
    } else {
        Ok(v)
    }
}

fn extract_task_result(v: &Value) -> Result<Value, String> {
    if v.get("ok").and_then(|b| b.as_bool()).unwrap_or(false) {
        Ok(v.get("data").cloned().unwrap_or(Value::Null))
    } else {
        let msg = v
            .get("error")
            .and_then(|s| s.as_str())
            .unwrap_or("JS 规则执行失败");
        Err(msg.to_string())
    }
}

// ───────────────────────── 对外标准接口（供 webrs.rs 调用） ─────────────────────────

pub async fn search(
    app: &AppHandle,
    api: &str,
    ext: &str,
    keyword: &str,
) -> Result<Vec<(String, String)>, String> {
    let (script_url, ext_param) = resolve_target_script_url(api, ext);
    if script_url.is_empty() {
        return Err("drpy 规则缺少脚本地址".into());
    }
    let script = load_script_text(&script_url).await?;
    let data = run_in_sandbox(
        app,
        json!({
            "action": "search",
            "script": script,
            "extParam": ext_param,
            "keyword": keyword,
        }),
    )
    .await?;

    let mut out = Vec::new();
    if let Some(arr) = data.as_array() {
        for it in arr {
            let name = it
                .get("vod_name")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim();
            let id = match it.get("vod_id") {
                Some(Value::String(s)) => s.trim().to_string(),
                Some(Value::Number(n)) => n.to_string(),
                _ => String::new(),
            };
            if !name.is_empty() && !id.is_empty() {
                out.push((name.to_string(), id));
            }
        }
    }
    Ok(out)
}

pub async fn chapters(
    app: &AppHandle,
    api: &str,
    ext: &str,
    vod_id: &str,
) -> Result<Value, String> {
    let (script_url, ext_param) = resolve_target_script_url(api, ext);
    if script_url.is_empty() {
        return Err("drpy 规则缺少脚本地址".into());
    }
    let script = load_script_text(&script_url).await?;
    let data = run_in_sandbox(
        app,
        json!({
            "action": "detail",
            "script": script,
            "extParam": ext_param,
            "vodId": vod_id,
        }),
    )
    .await?;

    let play_from = data
        .get("vod_play_from")
        .and_then(|v| v.as_str())
        .unwrap_or("线路 1");
    let play_url = data
        .get("vod_play_url")
        .and_then(|v| v.as_str())
        .unwrap_or("");
    if play_url.trim().is_empty() {
        return Err("drpy 详情未解析到选集".into());
    }

    let names: Vec<&str> = play_from.split("$$$").collect();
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
            eps.push(json!({
                "name": if ep_name.is_empty() { format!("第{}集", eps.len() + 1) } else { ep_name },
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
        return Err("drpy 未解析到可用线路".into());
    }
    Ok(json!({ "roads": roads, "pageUrl": vod_id }))
}

pub async fn resolve_play(
    app: &AppHandle,
    api: &str,
    ext: &str,
    play_ref: &str,
    default_ua: &str,
    default_referer: &str,
) -> Result<T4PlayResult, String> {
    let (flag, raw_id) = decode_play_ref(play_ref);
    if raw_id.is_empty() {
        return Err("drpy 播放参数为空".into());
    }
    let (script_url, ext_param) = resolve_target_script_url(api, ext);
    if script_url.is_empty() {
        return Err("drpy 规则缺少脚本地址".into());
    }
    let script = load_script_text(&script_url).await?;
    let data = run_in_sandbox(
        app,
        json!({
            "action": "play",
            "script": script,
            "extParam": ext_param,
            "flag": flag,
            "playId": raw_id,
        }),
    )
    .await?;
    parse_play_json(&data, &raw_id, default_ua, default_referer)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn builds_github_proxy_fallback_candidates() {
        let c = candidate_script_urls(
            "https://ghproxy.net/https://raw.githubusercontent.com/fantaiying7/EXT/refs/heads/main/a.js",
        );
        assert_eq!(c.len(), 2);
        assert_eq!(
            c[1],
            "https://raw.githubusercontent.com/fantaiying7/EXT/refs/heads/main/a.js"
        );
    }

    #[test]
    fn picks_ext_script_for_drpy_engine_api() {
        let (url, param) = resolve_target_script_url(
            "https://ex.com/drpy2.min.js",
            "https://ex.com/rules/huya.js",
        );
        assert_eq!(url, "https://ex.com/rules/huya.js");
        assert!(param.is_empty());

        let (url2, param2) = resolve_target_script_url(
            "https://ex.com/catvod_site.js",
            "{\"site\":\"demo\"}",
        );
        assert_eq!(url2, "https://ex.com/catvod_site.js");
        assert_eq!(param2, "{\"site\":\"demo\"}");
    }

    #[test]
    fn unwraps_double_encoded_webview_eval_json() {
        let raw = r#""{\"done\":true,\"ok\":true,\"data\":[1,2]}""#;
        let v = unwrap_eval_json(raw).unwrap();
        assert_eq!(v["ok"], true);
        assert_eq!(v["data"][1], 2);
    }
}
