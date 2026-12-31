//! 飞牛影视 API 客户端。对齐 Fntv-Plus `src/modules/fn_api/request.ts`：
//! - POST/PUT 在 body 末尾追加 nonce 防重放（签名对最终 body 字节计算）
//! - 鉴权双通道：Authorization 头 + Cookie: mode=relay; Trim-MC-token=<token>
//! - 3xx 手动跟随（重签新路径）；code==5000 invalid sign 重试；code!=0 视为业务错误
//! - 自签证书：内网 NAS 预期自签，PoC 直接 accept_invalid_certs（对齐 lc-286 私有地址免验）

use serde_json::{json, Value};
use std::collections::BTreeMap;
use std::sync::{Mutex, OnceLock};

/* ───────────────────────── 网关 Cookie 会话 ─────────────────────────
 * AniBox 是纯 Rust HTTP 客户端（不像旧项目 Electron 有 persist:fntv 会话）。
 * fnOS 的「应用访问码」网关授权靠 Set-Cookie 建立，后续 /v/api/ 请求必须带上，
 * 否则会被门禁拦成门户 HTML。这里用进程内按 host 保存的简单 Cookie 表等价实现：
 *   · 每个响应（含 3xx）都调用 capture_cookies 落表；
 *   · 发请求时把同 host 的 Cookie 拼进 Cookie 头（Trim-MC-token / mode 由显式逻辑负责，
 *     这里跳过，避免重复与覆盖）。
 * 只保存 name=value，不落盘、不写日志。 */
fn cookie_store() -> &'static Mutex<BTreeMap<String, BTreeMap<String, String>>> {
    static STORE: OnceLock<Mutex<BTreeMap<String, BTreeMap<String, String>>>> = OnceLock::new();
    STORE.get_or_init(|| Mutex::new(BTreeMap::new()))
}

fn url_host(url: &str) -> Option<String> {
    url::Url::parse(url).ok().and_then(|u| u.host_str().map(|h| h.to_ascii_lowercase()))
}

/// 记录响应中的 Set-Cookie（按 host 保存）。敏感值只驻留内存。
pub(crate) fn capture_cookies(url: &str, headers: &reqwest::header::HeaderMap) {
    let Some(host) = url_host(url) else { return };
    let Ok(mut store) = cookie_store().lock() else { return };
    let entry = store.entry(host).or_default();
    for value in headers.get_all(reqwest::header::SET_COOKIE).iter() {
        let Ok(raw) = value.to_str() else { continue };
        let first = raw.split(';').next().unwrap_or("").trim();
        let Some(eq) = first.find('=') else { continue };
        let name = first[..eq].trim();
        let val = first[eq + 1..].trim();
        if name.is_empty() {
            continue;
        }
        let lower = raw.to_ascii_lowercase();
        if val.is_empty() || lower.contains("max-age=0") {
            entry.remove(name);
        } else {
            entry.insert(name.to_string(), val.to_string());
        }
    }
}

/// 取该 URL 同 host 的 Cookie 串（不含显式鉴权字段）。
pub(crate) fn gateway_cookies(url: &str) -> String {
    let Some(host) = url_host(url) else { return String::new() };
    let Ok(store) = cookie_store().lock() else { return String::new() };
    let Some(map) = store.get(&host) else { return String::new() };
    map.iter()
        .filter(|(name, _)| {
            !name.eq_ignore_ascii_case("Trim-MC-token") && !name.eq_ignore_ascii_case("mode")
        })
        .map(|(name, value)| format!("{name}={value}"))
        .collect::<Vec<_>>()
        .join("; ")
}

/* ───────────────────────── fnOS 端口自动探测 ─────────────────────────
 * 对齐旧项目 auth.ts detectFnOsPort：飞牛影视挂在 fnOS 系统 Web 端口 /v 下，
 * 系统默认 5666 / 5667，公测遗留 8000 / 8001，80 仅作重定向兜底。
 * 仅当用户裸填「私有地址且未带端口」时触发；命中返回端口，否则 None 回落手填。 */
fn is_private_host(host: &str) -> bool {
    let h = host.trim().to_ascii_lowercase();
    if h == "localhost"
        || h == "127.0.0.1"
        || h == "::1"
        || h.ends_with(".local")
        || h.ends_with(".lan")
        || h.ends_with(".home")
        || h.ends_with(".internal")
    {
        return true;
    }
    let octets: Vec<u8> = h.split('.').filter_map(|p| p.parse::<u8>().ok()).collect();
    if octets.len() == 4 {
        return matches!(octets[0], 10 | 127)
            || (octets[0] == 100 && (64..=127).contains(&octets[1])) // Tailscale / CGNAT 100.64.0.0/10
            || (octets[0] == 172 && (16..=31).contains(&octets[1]))
            || (octets[0] == 192 && octets[1] == 168);
    }
    h.starts_with("fe80:") || h.starts_with("fc") || h.starts_with("fd")
}

async fn probe_port(client: &reqwest::Client, host: &str, port: u16) -> bool {
    let url = format!("http://{host}:{port}/v");
    let Ok(resp) = client.get(&url).send().await else { return false };
    if resp.status().as_u16() >= 500 {
        return false;
    }
    let ct = resp
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .to_ascii_lowercase();
    if !ct.is_empty() && !ct.contains("text/html") {
        return false;
    }
    let body = resp.text().await.unwrap_or_default();
    let lower = body.to_ascii_lowercase();
    lower.contains("fnos") || lower.contains("trim") || body.contains("飞牛")
}

pub async fn detect_fn_os_port(raw: &str) -> Option<u16> {
    let s = raw.trim().replace('：', ":");
    let s = s.trim_start_matches("http://").trim_start_matches("https://");
    let hostport = s.split('/').next().unwrap_or("");
    // 已带端口 / IPv6（含冒号）不探测
    if hostport.contains(':') || hostport.is_empty() || !is_private_host(hostport) {
        return None;
    }
    let candidates = [5666u16, 8000, 5667, 8001, 80];
    let Ok(client) = reqwest::Client::builder()
        .no_proxy()
        .danger_accept_invalid_certs(true)
        .redirect(reqwest::redirect::Policy::none())
        .timeout(std::time::Duration::from_millis(1500))
        .build()
    else {
        return None;
    };
    let mut set = tokio::task::JoinSet::new();
    for port in candidates {
        let client = client.clone();
        let host = hostport.to_string();
        set.spawn(async move { (port, probe_port(&client, &host, port).await) });
    }
    let mut hit = std::collections::HashSet::new();
    while let Some(joined) = set.join_next().await {
        if let Ok((port, true)) = joined {
            hit.insert(port);
        }
    }
    candidates.iter().copied().find(|p| hit.contains(p))
}

/* ─────────────────── [lc-2427] macOS 本地网络权限提示 ───────────────────
 * 背景：macOS 15 Sequoia 起，**访问局域网地址的对外 TCP 连接**纳入本地网络隐私管辖
 * （Apple TN3179）。未获授权时系统直接拦掉连接 → reqwest 报 `is_connect()` 失败。
 * 后果：用户看到的是「确认 NAS 地址与端口 / 防火墙放行」，去查地址、端口、防火墙，
 * 而真正要动的是「系统设置 → 隐私与安全性 → 本地网络」里给 AniBox 打勾。
 *
 * 实测症状：同一账号同一地址在 Sonoma 正常，升级到 Sequoia 后立刻登录不上。
 * 这是唯一能解释「升级即坏、回退即好」的机制，故在连接类错误后面追加该提示。
 *
 * 只在 macOS 追加：Windows / Linux 没有这套机制，多一句会误导用户。
 * 用 `cfg!` 而非 `#[cfg]`，保证非 macOS 也编译这段（避免 dead_code 告警差异）。
 */
pub(crate) fn local_network_denied_hint() -> &'static str {
    if cfg!(target_os = "macos") {
        "。macOS 15+ 还需在「系统设置 → 隐私与安全性 → 本地网络」允许 AniBox；若开关已开启仍报错（常见于未公证版本覆盖更新后系统沿用旧签名授权），请先关闭开关再重开并完全退出（Cmd+Q）重启，或在终端执行 tccutil reset LocalNetwork com.anibox.app 后重启重新授权"
    } else {
        ""
    }
}

/// 从错误链提取最具体的底层原因（不含 URL/凭据），便于排查 OS 错误码（如 os error 65 / 61 / DNS / TLS）。
pub(crate) fn root_error_cause(err: &(dyn std::error::Error + 'static)) -> String {
    let mut deepest: Option<String> = None;
    let mut cur = err.source();
    while let Some(src) = cur {
        let s = src.to_string();
        if !s.trim().is_empty() {
            deepest = Some(s);
        }
        cur = src.source();
    }
    deepest.unwrap_or_else(|| err.to_string())
}

/// 统一格式化 `reqwest` 传输层错误（供 `fnapi` 与 `access_code` 共用）：
/// 1. 把脱敏后的底层错误链写入诊断日志（便于区分本地网络拦截 os error 65 与端口/TLS/DNS 失败）；
/// 2. 对连接失败/超时追加 macOS 本地网络授权与假开关重置提示，并附简短底层原因。
pub(crate) fn format_reqwest_transport_error(
    scope: &str,
    err: reqwest::Error,
    connect_msg: &str,
    timeout_msg: &str,
    other_prefix: &str,
) -> String {
    let clean = err.without_url();
    let detail = root_error_cause(&clean);
    let short_detail: String = detail.chars().take(160).collect();
    crate::libmpv::trace(&format!("[{scope}] 传输失败: {clean} | 根因: {detail}"));
    if clean.is_connect() {
        format!(
            "{connect_msg}{}（原因：{short_detail}）",
            local_network_denied_hint()
        )
    } else if clean.is_timeout() {
        format!(
            "{timeout_msg}{}（原因：{short_detail}）",
            local_network_denied_hint()
        )
    } else {
        format!("{other_prefix}: {short_detail}")
    }
}

pub struct FnClient {
    /// [nas-subtitle] pub(crate)：字幕下载（/subtitle/dl 返回二进制）要复用同一套
    /// 客户端（默认头 x-trim-client / 超时 / 自签证书放行），call() 只回 JSON 不够用。
    pub(crate) http: reqwest::Client,
}

/// 服务器地址归一化：宽容处理用户输入（思路对齐主仓库 auth.ts）——
/// 全角冒号转半角、去引号/空白、无协议头自动补 http://、去掉端口后的路径。
/// 用户输入 `192.168.1.10`（裸 IP）即可用，等价 http://192.168.1.10（默认 80 端口）。
pub fn normalize_server(input: &str) -> String {
    let mut s = input.trim().to_string();
    s = s.replace('：', ":");
    s = s
        .trim_matches(|c: char| c == '"' || c == '\'' || c == ' ')
        .to_string();
    let lower = s.to_lowercase();
    if !lower.starts_with("http://") && !lower.starts_with("https://") {
        s = format!("http://{}", s);
    }
    if let Some(idx) = s.find("://") {
        let rest = &s[idx + 3..];
        if let Some(slash) = rest.find('/') {
            s = format!("{}{}", &s[..idx + 3], &rest[..slash]);
        }
    }
    s
}

fn shared_http_client() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        // x-trim-client 头缺失时服务端会隐藏 IPTV 媒体库（飞鲸 auth_interceptor 同坑）
        let mut extra = reqwest::header::HeaderMap::new();
        extra.insert("x-trim-client", reqwest::header::HeaderValue::from_static("web"));
        extra.insert(
            "x-trim-client-version",
            reqwest::header::HeaderValue::from_static("616"),
        );
        // 飞牛 NAS 请求始终直连，绕过系统代理：避免 Clash 等本地代理劫持 Tailscale(100.64.0.0/10)/内网 IP 返回 HTTP 502。
        // 复用全局连接池（reqwest::Client 内部为 Arc）：避免每次请求重建 TLS/连接池，显著降低首屏并发延迟与内存抖动。
        reqwest::Client::builder()
            .no_proxy()
            .danger_accept_invalid_certs(true)
            .redirect(reqwest::redirect::Policy::none())
            .connect_timeout(std::time::Duration::from_secs(8))
            .timeout(std::time::Duration::from_secs(20))
            .pool_idle_timeout(std::time::Duration::from_secs(60))
            .pool_max_idle_per_host(8)
            .default_headers(extra)
            .build()
            .expect("reqwest client build")
    })
}

pub fn new_client() -> FnClient {
    FnClient {
        http: shared_http_client().clone(),
    }
}

/// 拆绝对 Location 为 (base, path)；相对 Location 返回 (base, location)
fn split_redirect(base: &str, location: &str) -> (String, String) {
    if let Some(idx) = location.find("://") {
        let after = &location[idx + 3..];
        match after.find('/') {
            Some(slash) => (format!("{}{}", &location[..idx + 3], &after[..slash]), after[slash..].to_string()),
            None => (location.to_string(), "/".to_string()),
        }
    } else {
        (base.to_string(), location.to_string())
    }
}

/// GET 查询串的签名载荷。
///
/// 飞牛 `Authx` 的 dataMd5 规则（对齐 FlyNarwhal `auth_interceptor.dart`）：
/// - 有 JSON body → md5(实际发送的 body 序列化串)
/// - 无 body 但有 query → md5(按 key 升序拼接的 `k=v&k=v`，**用原始值，不做 URL 编码**)
/// - 都没有 → md5("")
///
/// 因此 GET 带参请求不能复用 `call()`（它按 md5("") 签名），需要单独带上这里的 sign。
#[derive(Clone)]
struct QuerySpec {
    /// 真正拼进 URL 的查询串（已 URL 编码，不含前导 `?`）
    url: String,
    /// 参与签名的原始 `k=v&k=v` 串（key 升序）
    sign: String,
}

fn build_query(query: &[(&str, String)]) -> QuerySpec {
    let mut pairs: Vec<(&str, &String)> = query.iter().map(|(k, v)| (*k, v)).collect();
    pairs.sort_by(|a, b| a.0.cmp(b.0));
    let sign = pairs
        .iter()
        .map(|(k, v)| format!("{k}={v}"))
        .collect::<Vec<_>>()
        .join("&");
    let url = pairs
        .iter()
        .map(|(k, v)| format!("{}={}", urlencoding::encode(k), urlencoding::encode(v)))
        .collect::<Vec<_>>()
        .join("&");
    QuerySpec { url, sign }
}

/* ───────────── [lc-1993] 会话失效（Auth Expired）统一归类 ─────────────
 * 飞牛对「token 过期」的回包是 **HTTP 200 + 业务 code=-2 + msg="Auth Expired"**。
 * 旧实现把它当普通业务错误拼成 `HTTP 200 code=-2: Auth Expired` 原样透传，首页
 * `loadHome` 的 Promise.all catch 又直接 `setErr`，于是首页顶栏糊出一条内部报文。
 * 这里在**请求层唯一入口** `call_inner` 归为「会话失效」语义：原始报文只写诊断
 * 日志（trace 的 ERROR 级落盘），返回给上层的是用户可读提示。 */
pub(crate) const ERR_AUTH_EXPIRED: &str = "登录已过期，请重新登录";

/// `code=5000 invalid sign` 是否还该重试：**最多一次**。
///
/// 飞牛的 5000 多是随机数/时序偶发冲突，重试一次通常就好；但如果服务端**持续**回 5000
/// （例如签名材料缺失/失效的构建），旧实现在同一 `depth` 上无限递归 `call_inner`，
/// 每一层都再套一层 future，栈一路涨到 `0xC00000FD`（stack overflow）→ 进程闪退。
/// 这里把「重试一次」真正落到实现上：第二次起不再重试，按普通业务错误上抛。
fn should_retry_sign(code: i64, already_retried: bool) -> bool {
    code == 5000 && !already_retried
}

/// 是否为「会话失效」：飞牛业务码 -2，或 msg 为 Auth Expired（大小写/前后缀容错）。
fn is_auth_expired(code: i64, msg: &str) -> bool {
    if code == -2 {
        return true;
    }
    let m = msg.trim().to_ascii_lowercase();
    m.contains("auth expired")
        || msg.contains("会话过期")
        || msg.contains("会话已过期")
        || msg.contains("登录已过期")
}

/// 判定请求是否允许在瞬时网关故障（HTTP 502/503/504）下自动退避重试：
///   - `GET` 天然幂等，全部放行；
///   - 只读查询类 `POST`（列表 / 收藏 / 播放信息）同样幂等，放行；
///   - 登录（`/login`）与写操作（`DELETE` / `PUT` / `PATCH` / 其它 `POST`）不走 502 重试，
///     避免重复触发登录节流或重复副作用。
fn is_idempotent_for_gateway_retry(method: &str, path: &str) -> bool {
    if method.eq_ignore_ascii_case("GET") {
        return true;
    }
    if method.eq_ignore_ascii_case("POST") {
        let p = path.trim();
        return matches!(
            p,
            "/v/api/v1/item/list"
                | "/v/api/v1/favorite/list"
                | "/v/api/v1/play/info"
                | "/v/api/v1/season/list"
                | "/v/api/v1/episode/list"
        );
    }
    false
}

/// 判定 `FnClient::call` 错误是否属于可自动短退避重试的瞬时网关/限流故障。
///   - 200+HTML / 非 JSON（NAS 偶发限流页）：保持原有可重试策略；
///   - 502/503/504 网关瞬时拒连（实测飞牛 NAS 冷启动并发轰炸时高频出现）：对幂等请求重试；
///   - 401/会话过期、-15 密码错、业务校验失败等绝不重试。
fn is_retryable_call_error(method: &str, path: &str, err: &str) -> bool {
    if err.contains("返回非 JSON") || err.contains("接口返回了网页") {
        return true;
    }
    let is_gateway_5xx = err.contains("HTTP 502")
        || err.contains("HTTP 503")
        || err.contains("HTTP 504")
        || err.contains("网关/代理不可达");
    is_gateway_5xx && is_idempotent_for_gateway_retry(method, path)
}

/// 重试退避加随机抖动（0..150ms），避免多路同时撞 502 后在同一毫秒再次惊群碰撞。
fn retry_backoff_with_jitter(base_ms: u64) -> u64 {
    use rand::Rng;
    base_ms + rand::rng().random_range(0..150u64)
}

/// 从单跳 HTTP 响应的 `Set-Cookie` 头中提取 `Trim-MC-token`（忽略空值与 Max-Age=0）。
fn extract_set_cookie_token(headers: &reqwest::header::HeaderMap) -> Option<String> {
    for value in headers.get_all(reqwest::header::SET_COOKIE).iter() {
        let Ok(raw) = value.to_str() else { continue };
        if raw.to_ascii_lowercase().contains("max-age=0") {
            continue;
        }
        let first = raw.split(';').next().unwrap_or("").trim();
        let Some(eq) = first.find('=') else { continue };
        let name = first[..eq].trim();
        let val = first[eq + 1..].trim().trim_matches('"');
        if name.eq_ignore_ascii_case("Trim-MC-token") && !val.is_empty() {
            return Some(val.to_string());
        }
    }
    None
}

impl FnClient {
    pub async fn call(
        &self,
        base: &str,
        path: &str,
        method: &str,
        token: &str,
        body: Option<Value>,
    ) -> Result<Value, String> {
        if base.trim().is_empty() {
            return Err("未配置飞牛服务器地址".into());
        }
        let base = normalize_server(base);
        // [lc-114] 可重试判定：
        //   1) NAS 偶发返回 200 + HTML（被限流/网关错误页），JSON 解析失败；
        //   2) 冷启动多接口并发时飞牛网关偶发返回 HTTP 502/503/504（实测并发 10 路可复现）。
        // 对幂等请求做两次带抖动的短退避重试，避免首页「继续观看」等接口被瞬时 502 直接打空。
        let mut last_err = String::new();
        for (i, backoff_ms) in [0u64, 350, 1000].iter().enumerate() {
            if i > 0 {
                let wait = retry_backoff_with_jitter(*backoff_ms);
                tokio::time::sleep(std::time::Duration::from_millis(wait)).await;
            }
            match self
                .call_inner(&base, path, method, token, body.clone(), None, 0, false)
                .await
            {
                Ok(v) => return Ok(v),
                Err(e) => {
                    if !is_retryable_call_error(method, path, &e) {
                        return Err(e);
                    }
                    last_err = e;
                }
            }
        }
        Err(format!("{last_err}（已重试 2 次，疑似 NAS 瞬时并发限流或网关过载）"))
    }

    /// GET + 查询串（按飞牛规则对 query 签名）。用于 `/search/list?q=...` 这类
    /// 官方网页端以 GET 参数调用的只读接口。
    pub async fn call_get_query(
        &self,
        base: &str,
        path: &str,
        token: &str,
        query: &[(&str, String)],
    ) -> Result<Value, String> {
        if base.trim().is_empty() {
            return Err("未配置飞牛服务器地址".into());
        }
        let base = normalize_server(base);
        let spec = build_query(query);
        let mut last_err = String::new();
        for (i, backoff_ms) in [0u64, 350, 1000].iter().enumerate() {
            if i > 0 {
                let wait = retry_backoff_with_jitter(*backoff_ms);
                tokio::time::sleep(std::time::Duration::from_millis(wait)).await;
            }
            match self
                .call_inner(&base, path, "GET", token, None, Some(spec.clone()), 0, false)
                .await
            {
                Ok(v) => return Ok(v),
                Err(e) => {
                    if !is_retryable_call_error("GET", path, &e) {
                        return Err(e);
                    }
                    last_err = e;
                }
            }
        }
        Err(format!("{last_err}（已重试 2 次，疑似 NAS 瞬时并发限流或网关过载）"))
    }

    /// 跟随 3xx 探测最终基址：fnOS 80 端口会把 /v/api/v1/* 302 到实际端口（实测 :17777）。
    /// 重定向跨 host 时 reqwest/浏览器都会剥鉴权头，因此必须在登录/会话检查时把最终基址固化下来。
    /// 若公网端口映射场景下 3xx 指向内网私有地址或未映射端口导致建连失败，保留最后一个可达地址。
    pub async fn resolve_final_base(&self, base: &str, token: &str) -> String {
        let mut last_reachable = normalize_server(base);
        let mut current = last_reachable.clone();
        let path = "/v/api/v1/user/info";
        for _ in 0..4 {
            let url = format!("{}{}", current, path);
            let mut cookie = format!("mode=relay; Trim-MC-token={}", token);
            let gateway = gateway_cookies(&url);
            if !gateway.is_empty() {
                cookie.push_str("; ");
                cookie.push_str(&gateway);
            }
            let mut req = self
                .http
                .get(&url)
                .header("Authorization", token)
                .header("Cookie", cookie);
            if let Some(a) = crate::authx::authx(path, None) {
                req = req.header("Authx", a);
            }
            let resp = req.send().await;
            let resp = match resp {
                Ok(r) => r,
                Err(_) => return last_reachable,
            };
            capture_cookies(&url, resp.headers());
            let st = resp.status().as_u16();
            if matches!(st, 301 | 302 | 303 | 307 | 308) {
                let loc = resp
                    .headers()
                    .get("location")
                    .and_then(|v| v.to_str().ok())
                    .unwrap_or("")
                    .to_string();
                if loc.is_empty() {
                    return current;
                }
                let (nb, _np) = split_redirect(&current, &loc);
                if nb.eq_ignore_ascii_case(&current) {
                    return current;
                }
                last_reachable = current;
                current = nb;
            } else if st < 500 {
                return current;
            } else {
                return last_reachable;
            }
        }
        last_reachable
    }

    fn call_inner<'a>(
        &'a self,
        base: &'a str,
        path: &'a str,
        method: &'a str,
        token: &'a str,
        body: Option<Value>,
        query: Option<QuerySpec>,
        depth: u32,
        sign_retried: bool,
    ) -> std::pin::Pin<Box<dyn std::future::Future<Output = Result<Value, String>> + Send + 'a>>
    {
        Box::pin(async move {
        if depth > 3 {
            return Err("重定向次数过多".into());
        }        // POST/PUT/PATCH 追加 nonce 并以最终序列化字符串为签名依据（字节级一致，见模块注释）
        // [lc-1629] 原来只认 POST —— 飞牛写接口里 `DELETE /scrap/:guid`（解除匹配）等非 GET 方法
        //   之前会被当成 GET 发出去（req 分支写死 post/get），必须按 method 正确构造。
        //   带 body 的方法 = POST/PUT/PATCH（飞牛约定它们都要 nonce）；GET 无 body。
        // [lc-1654] DELETE 也可能带 JSON body：飞牛 `DELETE /item/watched` 实测需要
        //   `{ item_guid }`，网页端同样对 DELETE 的 body 参与签名。仅在调用方显式传 body
        //   时才带，既有「无 body 的 DELETE」行为不变。
        let has_body = method.eq_ignore_ascii_case("post")
            || method.eq_ignore_ascii_case("put")
            || method.eq_ignore_ascii_case("patch")
            || (method.eq_ignore_ascii_case("delete") && body.is_some());
        let body_json: String = if has_body {
            let mut obj = body
                .as_ref()
                .and_then(|v| v.as_object())
                .cloned()
                .unwrap_or_default();
            obj.insert("nonce".into(), json!(crate::authx::rand6()));
            Value::Object(obj).to_string()
        } else {
            String::new()
        };

        // 签名依据：有 query 用 query 的原始 k=v 串，否则用 body（无 body 即 md5("")）。
        let (url, sign_data) = match &query {
            Some(q) if !q.url.is_empty() => (format!("{}{}?{}", base, path, q.url), q.sign.clone()),
            _ => (format!("{}{}", base, path), body_json.clone()),
        };
        let authx = crate::authx::authx(path, if sign_data.is_empty() { None } else { Some(sign_data.as_str()) });
        // 显式鉴权 Cookie + 网关授权 Cookie（访问码）合并；后者来自 Set-Cookie 会话表。
        let mut cookie = if token.is_empty() {
            "mode=relay".to_string()
        } else {
            format!("mode=relay; Trim-MC-token={}", token)
        };
        let gateway = gateway_cookies(&url);
        if !gateway.is_empty() {
            cookie.push_str("; ");
            cookie.push_str(&gateway);
        }

        // [lc-1629] 按 method 正确构造请求（原来只区分 post/get，PUT/DELETE 会被错发成 GET）。
        //   reqwest 的 post/put/patch/get/delete 都返回 RequestBuilder，故可统一 match。
        let mut req = match method.to_ascii_uppercase().as_str() {
            "POST" => self.http.post(&url).body(body_json),
            "PUT" => self.http.put(&url).body(body_json),
            "PATCH" => self.http.patch(&url).body(body_json),
            "DELETE" => self.http.delete(&url).body(body_json),
            _ => self.http.get(&url),
        };
        req = req
            .header("Content-Type", "application/json")
            .header("Authorization", token)
            .header("Cookie", cookie)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox");
        // [authx-inject] 未注入飞牛签名材料时不加 Authx 头，请求照常发出（网关按未签名处理）。
        match authx {
            Some(a) => req = req.header("Authx", a),
            None => crate::libmpv::trace(&format!(
                "[fnapi] 未注入飞牛签名材料（ANIBOX_FN_AUTHX_KEY/SECRET），本次请求不带 Authx 头: {path}"
            )),
        }

        let resp = req.send().await.map_err(|e| {
            if e.is_builder() {
                "服务器地址格式无效。示例：http://192.168.31.170:18888 或 192.168.1.10:18888（英文冒号；不带端口时默认 80）".to_string()
            } else {
                format_reqwest_transport_error(
                    "fnapi",
                    e,
                    "无法连接服务器：请确认 NAS 地址与端口、本机与 NAS 网络互通（Tailscale 需已连接）、防火墙放行",
                    "连接超时：网络不可达或 NAS 未响应",
                    "网络错误",
                )
            }
        })?;
        // 先记录 Set-Cookie（访问码网关授权 / 会话 Cookie），再处理状态与重定向
        capture_cookies(&url, resp.headers());
        let cookie_token = extract_set_cookie_token(resp.headers());
        let status = resp.status().as_u16();

        if matches!(status, 301 | 302 | 303 | 307 | 308) {
            let loc = resp
                .headers()
                .get("location")
                .and_then(|v| v.to_str().ok())
                .unwrap_or("")
                .to_string();
            if !loc.is_empty() {
                let (nb, np) = split_redirect(base, &loc);
                return self
                .call_inner(&nb, &np, method, token, body, query, depth + 1, sign_retried)
                .await;
            }
        }

        let ct = resp
            .headers()
            .get("content-type")
            .and_then(|v| v.to_str().ok())
            .unwrap_or("")
            .to_lowercase();
        let text = resp.text().await.unwrap_or_default();
        // [lc-1993] 401 = 未授权（会话失效的 HTTP 形态），归一为同一条用户可读提示；
        // 但若登录接口误连 AniBox Web 端（fpk）端口，显式提示改填飞牛影视原生端口。
        if status == 401 {
            crate::libmpv::trace(&format!(
                "[lc-1993] 会话失效 HTTP 401: {method} {path} body={text}"
            ));
            if path.starts_with("/v/api/v1/login") && text.contains("尚未登录飞牛影视") {
                return Err(
                    "当前地址指向 AniBox Web 端端口而非飞牛影视原生端口，请改填飞牛 NAS 原生端口（如 5666 / 5667 / 8005）后重试".to_string(),
                );
            }
            return Err(ERR_AUTH_EXPIRED.to_string());
        }
        if matches!(status, 502 | 503 | 504) {
            crate::libmpv::trace(&format!(
                "[fnapi] 网关错误 HTTP {status}: {method} {path}"
            ));
            return Err(format!("HTTP {status} 网关/代理不可达（请确认 NAS 在线且端口可达）"));
        }
        if ct.contains("text/html") {
            return Err(format!(
                "HTTP {} 接口返回了网页(HTML)而非 JSON——服务器地址/端口可能填错",
                status
            ));
        }
        let v: Value =
            serde_json::from_str(&text).map_err(|_| format!("HTTP {} 返回非 JSON 数据", status))?;

        let code = v.get("code").and_then(|c| c.as_i64()).unwrap_or(-1);
        if should_retry_sign(code, sign_retried) {
            // invalid sign：随机数/时序偶发冲突，重试一次（对齐 request.ts 重试逻辑）。
            // **只重试一次**：服务端持续回 5000 时（例如签名材料缺失/失效的构建），
            // 原来的同 depth 递归会无限套下去 → 栈溢出（0xC00000FD）→ 进程闪退；
            // 重试过一次仍失败就落到下面的 `code != 0` 分支，按普通业务错误上抛。
            return self
                .call_inner(base, path, method, token, body, query, depth, true)
                .await;
        }
        if code != 0 {
            // [lc-1654] 飞牛部分未实现路由回的是 `{"message":"Not Implemented..."}`（没有 `msg`），
            //   只读 `msg` 会把真实原因吞成「未知业务错误」，降级判定也就无从谈起。
            let msg = v
                .get("msg")
                .or_else(|| v.get("message"))
                .or_else(|| v.get("error"))
                .and_then(|m| m.as_str())
                .unwrap_or("未知业务错误")
                .to_string();
            // [lc-1862] 把 HTTP 状态码与业务 code 一并带回错误串，前端才能分辨到底是
            //   401/404/400 还是飞牛字段校验/任务冲突（如 rescrap 的 `code=-14 Task duplicate`、
            //   `code=-6 Not Found`、`code=-1 Invalid Params`），而不是只剩一句「保存失败」。
            //   业务错误通常仍是 HTTP 200 + code!=0，这里保留原始 msg 原文便于排查。
            // [lc-1993] 唯一的例外：会话失效不再上抛原始报文（用户看不懂 `code=-2`），
            //   原文进日志，上层只拿到可读提示，前端据此走重登/跳登录。
            if is_auth_expired(code, &msg) {
                crate::libmpv::trace(&format!(
                    "[lc-1993] 会话失效: HTTP {status} code={code} msg={msg} ({method} {path})"
                ));
                return Err(ERR_AUTH_EXPIRED.to_string());
            }
            return Err(format!("HTTP {} code={}: {}", status, code, msg));
        }
        let mut data = v.get("data").cloned().unwrap_or(Value::Null);
        // 兼容部分版本/网关在 `/v/api/v1/login` 与 `/v/api/v1/auth` 仅通过 Set-Cookie 下发 Trim-MC-token 或 data 直接为字符串
        if path.starts_with("/v/api/v1/login") || path.starts_with("/v/api/v1/auth") {
            let has_body_token = data
                .get("token")
                .and_then(|t| t.as_str())
                .map(|s| !s.trim().is_empty())
                .unwrap_or(false);
            if !has_body_token {
                let fallback_token = data
                    .as_str()
                    .map(|s| s.trim().to_string())
                    .filter(|s| !s.is_empty())
                    .or_else(|| {
                        data.get("access_token")
                            .or_else(|| data.get("accessToken"))
                            .or_else(|| data.get("jwt"))
                            .and_then(|t| t.as_str())
                            .map(|s| s.trim().to_string())
                            .filter(|s| !s.is_empty())
                    })
                    .or_else(|| {
                        v.get("token")
                            .and_then(|t| t.as_str())
                            .map(|s| s.trim().to_string())
                            .filter(|s| !s.is_empty())
                    })
                    .or(cookie_token);
                if let Some(tok) = fallback_token {
                    match &mut data {
                        Value::Object(map) => {
                            map.insert("token".into(), Value::String(tok));
                        }
                        _ => {
                            data = json!({ "token": tok });
                        }
                    }
                }
            }
        }
        Ok(data)
        })
    }
}

#[cfg(test)]
mod lc1993_tests {
    use super::*;

    // [lc-2427] macOS 本地网络权限提示：按平台开关，双向锚定。
    #[test]
    fn local_network_hint_only_on_macos() {
        let hint = local_network_denied_hint();
        if cfg!(target_os = "macos") {
            assert!(hint.contains("本地网络"), "macOS 必须提示本地网络权限：{hint}");
            assert!(hint.contains("隐私与安全性"), "macOS 必须给出系统设置路径：{hint}");
            assert!(hint.contains("tccutil reset LocalNetwork"), "macOS 必须给出假开关重置命令：{hint}");
            assert!(hint.starts_with('。'), "必须以句号开头以便直接拼在提示后：{hint}");
        } else {
            assert!(hint.is_empty(), "非 macOS 不得追加该提示（会误导用户）：{hint}");
        }
    }

    #[test]
    fn root_error_cause_prefers_deepest_source() {
        #[derive(Debug)]
        struct Inner;
        impl std::fmt::Display for Inner {
            fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
                write!(f, "No route to host (os error 65)")
            }
        }
        impl std::error::Error for Inner {}

        #[derive(Debug)]
        struct Outer(Inner);
        impl std::fmt::Display for Outer {
            fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
                write!(f, "error sending request")
            }
        }
        impl std::error::Error for Outer {
            fn source(&self) -> Option<&(dyn std::error::Error + 'static)> {
                Some(&self.0)
            }
        }

        assert_eq!(root_error_cause(&Outer(Inner)), "No route to host (os error 65)");
        assert_eq!(root_error_cause(&Inner), "No route to host (os error 65)");
    }

    // [lc-2427] 拼接后的错误串形态：连接类错误必须保留原有诊断信息，且 hint 只出现一次。
    #[test]
    fn connect_error_message_appends_hint_once() {
        let msg = format!("无法连接服务器：请确认 NAS 地址与端口{}", local_network_denied_hint());
        assert!(msg.starts_with("无法连接服务器"), "原有文案不能被替换：{msg}");
        assert!(msg.contains("NAS 地址与端口"), "原有诊断信息必须保留：{msg}");
        assert_eq!(msg.matches("本地网络").count(), if cfg!(target_os = "macos") { 1 } else { 0 });
    }

    // [lc-1993] 会话失效归类：双向验证 —— 会话类必须命中，其它业务码必须保持原样上抛。
    #[test]
    fn auth_expired_by_code() {
        assert!(is_auth_expired(-2, "Auth Expired"));
        assert!(is_auth_expired(-2, ""));
        assert!(is_auth_expired(-2, "任意文案"));
    }

    #[test]
    fn auth_expired_by_message() {
        assert!(is_auth_expired(-1, "Auth Expired"));
        assert!(is_auth_expired(0, "auth expired"));
        assert!(is_auth_expired(-9, "会话已过期，请重新登录"));
    }

    #[test]
    fn other_business_errors_are_not_auth_expired() {
        assert!(!is_auth_expired(-15, "Password Incorrect"));
        assert!(!is_auth_expired(-6, "Not Found"));
        assert!(!is_auth_expired(-1, "Invalid Params"));
        assert!(!is_auth_expired(-14, "Task duplicate"));
        assert!(!is_auth_expired(0, "ok"));
    }

    /// `code=5000 invalid sign` **只重试一次**：重试过仍失败必须放弃。
    /// 否则服务端持续回 5000 时（签名材料缺失/失效的构建），`call_inner` 会在同一 depth
    /// 上无限递归 → 栈溢出（0xC00000FD）→ 进程闪退。
    #[test]
    fn sign_retry_is_bounded_to_once() {
        assert!(should_retry_sign(5000, false), "第一次遇到 5000 应重试");
        assert!(
            !should_retry_sign(5000, true),
            "已经重试过一次就必须放弃（否则无限递归 → 栈溢出）"
        );
        assert!(!should_retry_sign(0, false), "成功响应不重试");
        assert!(!should_retry_sign(-6, false), "其它业务码不重试");
    }

    /// 空服务器地址必须在发起 HTTP 请求前即被拒绝，避免拼出 `http:///v/api/v1/...` 触发无效 DNS 解析。
    #[tokio::test]
    async fn call_rejects_empty_base_before_network() {
        let client = new_client();
        let err = client
            .call("   ", "/v/api/v1/play/list", "GET", "", None)
            .await
            .expect_err("空服务器地址不得发起网络请求");
        assert!(err.contains("未配置飞牛服务器地址"), "错误信息不符：{err}");
        let err_q = client
            .call_get_query("", "/v/api/v1/tag/list", "", &[("lan", "zh-CN".into())])
            .await
            .expect_err("空服务器地址不得发起网络请求");
        assert!(err_q.contains("未配置飞牛服务器地址"), "错误信息不符：{err_q}");
    }

    /// 归一化与绝对重定向拆分不得重复拼接 `//`（此前 `&s[..idx + 3]` 已含 `://` 导致产出 `http:////...`）。
    #[test]
    fn normalize_server_and_split_redirect_keep_single_scheme_slashes() {
        assert_eq!(normalize_server("192.168.3.8:5666/v"), "http://192.168.3.8:5666");
        assert_eq!(normalize_server("https://192.168.3.8:5667/v/"), "https://192.168.3.8:5667");
        assert_eq!(
            split_redirect("http://192.168.3.8:5666", "https://192.168.3.8:5667/v/api/v1/login"),
            ("https://192.168.3.8:5667".to_string(), "/v/api/v1/login".to_string())
        );
    }

    /// 瞬时 502/503/504 网关错误仅对幂等请求自动重试；登录与写接口、业务错误与 401 绝不重试。
    #[test]
    fn gateway_5xx_retry_policy_is_bidirectional() {
        let e502 = "HTTP 502 网关/代理不可达（请确认 NAS 在线且端口可达）";
        let e503 = "HTTP 503 网关/代理不可达（请确认 NAS 在线且端口可达）";
        let e504 = "HTTP 504 网关/代理不可达（请确认 NAS 在线且端口可达）";
        assert!(is_retryable_call_error("GET", "/v/api/v1/play/list", e502));
        assert!(is_retryable_call_error("GET", "/v/api/v1/mediadb/list", e503));
        assert!(is_retryable_call_error("POST", "/v/api/v1/item/list", e504));
        assert!(is_retryable_call_error("POST", "/v/api/v1/favorite/list", e502));
        assert!(is_retryable_call_error("POST", "/v/api/v1/play/info", e502));
        // 登录与写操作不得因 502 自动重发
        assert!(!is_retryable_call_error("POST", "/v/api/v1/login", e502));
        assert!(!is_retryable_call_error("POST", "/v/api/v1/play/record", e502));
        assert!(!is_retryable_call_error("DELETE", "/v/api/v1/play/record", e502));
        // 业务错误与会话过期绝不重试
        assert!(!is_retryable_call_error("GET", "/v/api/v1/play/list", ERR_AUTH_EXPIRED));
        assert!(!is_retryable_call_error("POST", "/v/api/v1/login", "HTTP 200 code=-15: Password Incorrect"));
        assert!(!is_retryable_call_error("GET", "/v/api/v1/play/list", "HTTP 200 code=-6: Not Found"));
        // 非 JSON / 门户 HTML 维持原可重试口径
        assert!(is_retryable_call_error("GET", "/v/api/v1/play/list", "HTTP 200 返回非 JSON 数据"));
        assert!(is_retryable_call_error("GET", "/v/api/v1/play/list", "HTTP 200 接口返回了网页(HTML)而非 JSON"));
    }

    #[test]
    fn extract_set_cookie_token_parses_and_ignores_expired() {
        let mut hdrs = reqwest::header::HeaderMap::new();
        hdrs.append(
            reqwest::header::SET_COOKIE,
            "Trim-MC-token=expired; Path=/; Max-Age=0".parse().unwrap(),
        );
        assert_eq!(extract_set_cookie_token(&hdrs), None);

        hdrs.append(
            reqwest::header::SET_COOKIE,
            "Trim-MC-token=tok_abc_123; Path=/; HttpOnly".parse().unwrap(),
        );
        assert_eq!(extract_set_cookie_token(&hdrs).as_deref(), Some("tok_abc_123"));
    }
}
