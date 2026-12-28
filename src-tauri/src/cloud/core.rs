//! 多云盘底层公共设施：凭据仓、复用 HTTP 客户端、JSON/时间解析、CookieJar 与二维码生成。

use base64::Engine;
use serde_json::{json, Value};
use std::time::Duration;
use tauri::{AppHandle, Manager};

/// 桌面 Chrome UA（LumiPlayer direct_cloud 同款）。
pub(super) const UA_CHROME: &str =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36";

/// 123 网页版固定头（LumiPlayer：platform=web App-Version=3）。
pub(super) fn headers_123() -> Vec<(&'static str, String)> {
    vec![("platform", "web".into()), ("App-Version", "3".into())]
}

/// 阿里 openapi 固定 Canary 头（LumiPlayer：client=web,app=adrive,version=v6.8.12）。
pub(super) const ALI_CANARY: &str = "client=web,app=adrive,version=v6.8.12";

// ───────────────────────── 凭据仓（app_data_dir/direct-cloud-auth.json） ─────────────────────────

/// [lc-1811] app_data_dir 全局快照：续签代理在 accept 循环里没有 AppHandle，
/// setup 时初始化一次，之后凭据读写全部走这里（路径永远一致）。
pub(super) static APP_DATA_DIR: std::sync::OnceLock<std::path::PathBuf> = std::sync::OnceLock::new();

pub fn init_app_data(app: &AppHandle) {
    if let Some(d) = app.path().app_data_dir().ok() {
        let _ = APP_DATA_DIR.set(d);
    }
}

/// app_data_dir 全局快照读取（cloud115 的 Cookie 路径同源）。
pub fn app_data_dir() -> Option<std::path::PathBuf> {
    APP_DATA_DIR.get().cloned()
}

pub(super) fn auth_path() -> Option<std::path::PathBuf> {
    APP_DATA_DIR.get().map(|d| d.join("direct-cloud-auth.json"))
}

pub(super) fn load_auth() -> serde_json::Map<String, Value> {
    let Some(p) = auth_path() else { return Default::default() };
    let Ok(s) = std::fs::read_to_string(p) else { return Default::default() };
    serde_json::from_str::<Value>(&s)
        .ok()
        .and_then(|v| v.as_object().cloned())
        .unwrap_or_default()
}

/// [lc-2616] 读某家已落盘的凭据（不存在 → None）。供 `aliyun_oauth` 恢复设备身份用：
/// 同一账号重复登录要复用原来的 secp256k1 密钥，换新密钥上游会判成新设备。
pub(crate) fn load_provider_auth(provider: &str) -> Option<Value> {
    load_auth().get(provider).cloned()
}

/// 同步判断任意网盘 / WebDAV 来源当前是否处于有效登录态：
/// - `"115"`：115 CookieJar 文件有效；
/// - `"webdav:<id>"`：对应 WebDAV 账号仍存在；
/// - 其余云盘（`baidu`/`quark`/`aliyun`/`123`/`guangyapan`）：`direct-cloud-auth.json` 中存在对应凭据。
/// 供 `cloud_library` 与 `cloud_as_fn` 做统一登录态总闸门过滤，确保已退出登录的网盘媒体库与剧集绝不残留展示。
pub(crate) fn is_provider_logged(provider: &str) -> bool {
    let p = provider.trim();
    if p.is_empty() {
        return false;
    }
    if p == "115" {
        return crate::cloud115::is_logged_in();
    }
    if let Some(wd_id) = p.strip_prefix("webdav:") {
        return crate::webdav::has_account(wd_id);
    }
    load_provider_auth(p).is_some()
}

pub(crate) fn save_provider_auth(provider: &str, cred: Value) -> Result<(), String> {
    let p = auth_path().ok_or("app_data_dir 未初始化")?;
    if let Some(dir) = p.parent() {
        std::fs::create_dir_all(dir).map_err(|e| format!("创建配置目录失败: {e}"))?;
    }
    let mut all = load_auth();
    all.insert(provider.to_string(), cred);
    let s = serde_json::to_string_pretty(&Value::Object(all.clone()))
        .map_err(|e| format!("序列化凭据失败: {e}"))?;
    std::fs::write(&p, s).map_err(|e| format!("写凭据文件失败: {e}"))
}

pub(super) fn drop_provider_auth(provider: &str) {
    if let Some(p) = auth_path() {
        let mut all = load_auth();
        all.remove(provider);
        if let Ok(s) = serde_json::to_string_pretty(&Value::Object(all)) {
            let _ = std::fs::write(&p, s);
        }
    }
}

pub(crate) fn require_cred(provider: &str, keys: &[&str]) -> Result<Value, String> {
    let all = load_auth();
    let Some(c) = all.get(provider).cloned() else {
        return Err(format!("未登录（请先扫码）"));
    };
    for k in keys {
        let v = c.get(*k).and_then(|x| x.as_str()).unwrap_or("");
        if v.is_empty() {
            return Err(format!("登录凭据不完整（缺 {k}），请重新扫码"));
        }
    }
    Ok(c)
}

// ───────────────────────── HTTP ─────────────────────────

/// 通用 HTTP client（光鸭等模块复用；UA 是桌面 Chrome）。
pub(crate) fn client() -> &'static reqwest::Client {
    static CLIENT: std::sync::OnceLock<reqwest::Client> = std::sync::OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent(UA_CHROME)
            .connect_timeout(Duration::from_secs(8))
            .timeout(Duration::from_secs(20))
            .build()
            .expect("cloud http client")
    })
}

pub(super) fn client_noredir() -> &'static reqwest::Client {
    static CLIENT: std::sync::OnceLock<reqwest::Client> = std::sync::OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent(UA_CHROME)
            .redirect(reqwest::redirect::Policy::none())
            .connect_timeout(Duration::from_secs(8))
            .timeout(Duration::from_secs(20))
            .build()
            .expect("cloud noredir http client")
    })
}

/// [lc-2616] 供 `aliyun_oauth` 等子模块复用的 POST JSON（实现与 `post_json` 同一套，
/// 只是暴露成 `pub(crate)` —— 阿里桌面 OAuth 的 `/token/get` 与 `/token/refresh`
/// 必须带设备签名头，不能另写一份 HTTP 逻辑）。
pub(crate) async fn post_json_pub(
    url: &str,
    body: Value,
    hdrs: &[(String, String)],
) -> Result<Value, String> {
    post_json(url, body, hdrs).await
}

/// [lc-2616] 供子模块复用的 GET（同上）。
pub(crate) async fn get_json_with_headers_pub(
    url: &str,
    hdrs: &[(String, String)],
) -> Result<Value, String> {
    get_json(url, hdrs).await
}

pub(super) async fn get_json(url: &str, hdrs: &[(String, String)]) -> Result<Value, String> {
    let mut req = client().get(url);
    for (k, v) in hdrs {
        req = req.header(k.as_str(), v.as_str());
    }
    let resp = req.send().await.map_err(|e| format!("请求失败: {e}"))?;
    let status = resp.status();
    let text = resp.text().await.map_err(|e| format!("响应读取失败: {e}"))?;
    if !status.is_success() {
        return Err(format!("上游 HTTP {}", status.as_u16()));
    }
    // [lc-1902] 百度 channel/unicast 等接口回的是 JSONP（`bd__cbs__xxx({...})`），
    // 这里必须和 post_form 走同一套剥壳逻辑，否则整条扫码轮询永远解析失败。
    jsonp_or_json(&text)
}

/// 带自定义超时的 GET（百度 channel/unicast 是 30s 长轮询，默认 20s 全局超时会把它掐断）。
pub(super) async fn get_json_timeout(
    url: &str,
    hdrs: &[(String, String)],
    timeout: Duration,
) -> Result<Value, String> {
    let mut req = client().get(url).timeout(timeout);
    for (k, v) in hdrs {
        req = req.header(k.as_str(), v.as_str());
    }
    let resp = req.send().await.map_err(|e| format!("请求失败: {e}"))?;
    let status = resp.status();
    let text = resp.text().await.map_err(|e| format!("响应读取失败: {e}"))?;
    if !status.is_success() {
        return Err(format!("上游 HTTP {}", status.as_u16()));
    }
    jsonp_or_json(&text)
}

/// 是否为客户端侧超时（长轮询「没有新事件」在 HTTP 层就长这样，不能当错误处理）。
pub(super) fn is_timeout(e: &str) -> bool {
    let l = e.to_ascii_lowercase();
    l.contains("timed out") || l.contains("timeout") || l.contains("超时")
}

pub(super) async fn post_json(url: &str, body: Value, hdrs: &[(String, String)]) -> Result<Value, String> {
    let mut req = client()
        .post(url)
        .header("Content-Type", "application/json")
        .json(&body);
    for (k, v) in hdrs {
        req = req.header(k.as_str(), v.as_str());
    }
    let resp = req.send().await.map_err(|e| format!("请求失败: {e}"))?;
    let status = resp.status();
    let text = resp.text().await.map_err(|e| format!("响应读取失败: {e}"))?;
    if !status.is_success() {
        return Err(format!("上游 HTTP {}", status.as_u16()));
    }
    serde_json::from_str(&text).map_err(|_| {
        format!("返回非 JSON：{}", text.chars().take(120).collect::<String>())
    })
}

/// [lc-2616] 供 `cloud_oauth` 复用（百度/123/115 的开放平台换 token 都是表单 POST）。
/// 丢掉第二个返回值（Set-Cookie 列表）：开放平台通道不靠 Cookie 鉴权。
pub(crate) async fn post_form_pub(
    url: &str,
    form: &[(String, String)],
    hdrs: &[(String, String)],
) -> Result<Value, String> {
    post_form(url, form, hdrs).await.map(|(v, _)| v)
}

/// [lc-2626] 同 `post_form_pub`，但**非 2xx 也解析响应体**。
///
/// 为什么需要：百度设备码轮询用 HTTP 状态码表达业务语义 ——
/// 未授权时上游回 `400 {"error":"authorization_pending"}`，
/// 过期/无效回 `400 {"error":"invalid_grant"}`。
/// 普通版在 `!status.is_success()` 时直接返回 `Err("上游 HTTP 400")`，
/// 响应体被丢掉，调用方就永远看不到 `authorization_pending`，
/// 于是「用户还没扫码」被当成「请求失败」报给用户（实测踩到）。
///
/// 本函数只在**确实拿不到 JSON**时才报错；带 error 字段的 JSON 原样返回，
/// 由调用方按自己的语义解释。
pub(crate) async fn post_form_keep_body_pub(
    url: &str,
    form: &[(String, String)],
    hdrs: &[(String, String)],
) -> Result<Value, String> {
    let mut req = client()
        .post(url)
        .header("Content-Type", "application/x-www-form-urlencoded");
    for (k, v) in hdrs {
        req = req.header(k.as_str(), v.as_str());
    }
    let body: Vec<String> = form
        .iter()
        .map(|(k, v)| format!("{}={}", urlencoding::encode(k), urlencoding::encode(v)))
        .collect();
    let resp = req
        .body(body.join("&"))
        .send()
        .await
        .map_err(|e| format!("请求失败: {e}"))?;
    let status = resp.status();
    let text = resp.text().await.map_err(|e| format!("响应读取失败: {e}"))?;
    jsonp_or_json(&text).map_err(|e| {
        format!(
            "上游 HTTP {} 且响应不是 JSON（{e}）：{}",
            status.as_u16(),
            text.chars().take(160).collect::<String>()
        )
    })
}

pub(super) async fn post_form(url: &str, form: &[(String, String)], hdrs: &[(String, String)]) -> Result<(Value, Vec<String>), String> {
    let mut req = client().post(url).header("Content-Type", "application/x-www-form-urlencoded");
    for (k, v) in hdrs {
        req = req.header(k.as_str(), v.as_str());
    }
    let body: Vec<String> = form.iter().map(|(k, v)| format!("{}={}", urlencoding::encode(k), urlencoding::encode(v))).collect();
    let resp = req.body(body.join("&")).send().await.map_err(|e| format!("请求失败: {e}"))?;
    let status = resp.status();
    let cookies: Vec<String> = resp
        .headers()
        .get_all(reqwest::header::SET_COOKIE)
        .iter()
        .filter_map(|h| h.to_str().ok().map(|s| s.to_string()))
        .collect();
    let text = resp.text().await.map_err(|e| format!("响应读取失败: {e}"))?;
    if !status.is_success() {
        return Err(format!("上游 HTTP {}", status.as_u16()));
    }
    let v = jsonp_or_json(&text)?;
    Ok((v, cookies))
}

/// 兼容 JSONP（bd__cbs__xxx({...})）与纯 JSON。
pub(super) fn jsonp_or_json(text: &str) -> Result<Value, String> {
    let t = text.trim();
    if let Some(s) = t.strip_prefix('(') {
        if let Some(inner) = s.strip_suffix(");").or_else(|| s.strip_suffix(')')) {
            if let Ok(v) = serde_json::from_str::<Value>(inner) {
                return Ok(v);
            }
        }
    }
    if let (Some(a), Some(b)) = (t.find('('), t.rfind(')')) {
        if a < b {
            if let Ok(v) = serde_json::from_str::<Value>(&t[a + 1..b]) {
                return Ok(v);
            }
        }
    }
    serde_json::from_str(t).map_err(|_| format!("返回非 JSON：{}", t.chars().take(120).collect::<String>()))
}

/// 多键宽容取字符串（LumiPlayer 同思路：/a/b 指针优先，再平铺键名）。
pub(super) fn g_str(v: &Value, pointers: &[&str], keys: &[&str]) -> String {
    for p in pointers {
        if let Some(s) = v.pointer(p).and_then(|x| x.as_str()) {
            return s.to_string();
        }
        if let Some(s) = v.pointer(p).and_then(|x| x.as_i64()).map(|n| n.to_string()) {
            return s;
        }
    }
    for k in keys {
        if let Some(s) = v.get(*k).and_then(|x| x.as_str()) {
            return s.to_string();
        }
        if let Some(n) = v.get(*k).and_then(|x| x.as_i64()) {
            return n.to_string();
        }
    }
    String::new()
}

pub(super) fn g_u64(v: &Value, keys: &[&str]) -> u64 {
    for k in keys {
        if let Some(n) = v.get(*k).and_then(|x| x.as_u64()) {
            return n;
        }
    }
    0
}

/// [lc-2588] 把上游各种时间形态归一成**毫秒时间戳**。0 = 无法识别。
///
/// 上游差异实测：
///   · 秒级整数（115 的 `t`、百度的 `server_mtime`）
///   · 毫秒级整数（夸克的 `updated_at`）
///   · ISO8601 字符串（阿里 `updated_at`、123 `updateAt`）：`2024-01-02T03:04:05.000Z`
///   · HTTP 日期（WebDAV `getlastmodified`）：`Tue, 02 Jan 2024 03:04:05 GMT`
///
/// 判定「秒还是毫秒」用数量级：阈值取 1e11（≈ 5138 年，以秒计不可能到这个数），
/// 小于它按秒，大于等于按毫秒。不依赖字段名，避免每家写一条规则。
pub(super) fn to_ms(v: Option<&Value>) -> u64 {
    let Some(v) = v else { return 0 };
    let raw = match v {
        Value::Number(n) => {
            let n = n.as_u64().unwrap_or(0);
            if n == 0 {
                return 0;
            }
            if n < 100_000_000_000 {
                return n.saturating_mul(1000); // 秒
            }
            return n; // 已是毫秒
        }
        Value::String(s) => s.trim().to_string(),
        _ => return 0,
    };
    if raw.is_empty() {
        return 0;
    }
    // 纯数字字符串（少数字段是字符串包着的秒/毫秒）
    if raw.chars().all(|c| c.is_ascii_digit()) {
        let n: u64 = raw.parse().unwrap_or(0);
        if n == 0 {
            return 0;
        }
        return if n < 100_000_000_000 { n.saturating_mul(1000) } else { n };
    }
    if let Some(ms) = parse_iso8601_ms(&raw) {
        return ms;
    }
    if let Some(ms) = parse_http_date_ms(&raw) {
        return ms;
    }
    0
}

/// 解析 `YYYY-MM-DD[ T]HH:MM[:SS]` 形态（忽略小数秒与后缀时区）。
///
/// 不用 chrono：这里只需要「把字段摆进日历」这一个能力，引一个日期库
/// 只为一个展示字段不划算（项目既有依赖里也没有 chrono）。
pub(super) fn parse_iso8601_ms(s: &str) -> Option<u64> {
    let (date, time) = s.split_once(['T', ' '])?;
    let mut d = date.split('-');
    let y: i64 = d.next()?.parse().ok()?;
    let mo: i64 = d.next()?.parse().ok()?;
    let da: i64 = d.next()?.parse().ok()?;
    let mut t = time.split(':');
    let h: i64 = t.next()?.parse().ok()?;
    let mi: i64 = t.next().unwrap_or("0").parse().ok()?;
    let sec_raw = t.next().unwrap_or("0");
    // 去掉小数秒与 Z / +08:00 之类后缀
    let sec: i64 = sec_raw
        .split(['.', 'Z', '+', '-'])
        .next()
        .unwrap_or("0")
        .parse()
        .unwrap_or(0);
    if !(1970..=3000).contains(&y) || !(1..=12).contains(&mo) || !(1..=31).contains(&da) {
        return None;
    }
    let days = days_from_civil(y, mo, da);
    let secs = days * 86400 + h * 3600 + mi * 60 + sec;
    if secs <= 0 {
        return None;
    }
    Some((secs as u64).saturating_mul(1000))
}

/// `Tue, 02 Jan 2024 03:04:05 GMT` → ms
pub(super) fn parse_http_date_ms(s: &str) -> Option<u64> {
    let rest = s.split_once(',').map(|(_, r)| r.trim()).unwrap_or(s.trim());
    let mut parts = rest.split_whitespace();
    let da: i64 = parts.next()?.parse().ok()?;
    let mon = match parts.next()? {
        "Jan" => 1,
        "Feb" => 2,
        "Mar" => 3,
        "Apr" => 4,
        "May" => 5,
        "Jun" => 6,
        "Jul" => 7,
        "Aug" => 8,
        "Sep" => 9,
        "Oct" => 10,
        "Nov" => 11,
        "Dec" => 12,
        _ => return None,
    };
    let y: i64 = parts.next()?.parse().ok()?;
    let time = parts.next().unwrap_or("00:00:00");
    let mut t = time.split(':');
    let h: i64 = t.next().unwrap_or("0").parse().ok()?;
    let mi: i64 = t.next().unwrap_or("0").parse().ok()?;
    let sec: i64 = t.next().unwrap_or("0").parse().ok()?;
    if !(1970..=3000).contains(&y) {
        return None;
    }
    let days = days_from_civil(y, mon, da);
    let secs = days * 86400 + h * 3600 + mi * 60 + sec;
    if secs <= 0 {
        return None;
    }
    Some((secs as u64).saturating_mul(1000))
}

/// [lc-2588] 给 WebDAV 模块复用的 HTTP 日期解析（`Tue, 02 Jan 2024 03:04:05 GMT` → ms）。
pub(crate) fn http_date_to_ms(s: &str) -> Option<u64> {
    parse_http_date_ms(s)
}

/// 公历日期 → 距 1970-01-01 的天数（Howard Hinnant 的 civil_from_days 逆运算）。
pub(super) fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400; // [0, 399]
    let mp = (m + 9) % 12; // [0, 11]
    let doy = (153 * mp + 2) / 5 + d - 1; // [0, 365]
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy; // [0, 146096]
    era * 146097 + doe - 719468
}

/// [lc-2588] 给其它模块复用的时间归一入口（光鸭等）。
pub(crate) fn entry_mtime_ms(v: &Value, keys: &[&str]) -> u64 {
    g_mtime_ms(v, keys)
}

/// [lc-2588] 从条目里取时间：先试调用方给的键名，再试通用键名。
pub(super) fn g_mtime_ms(v: &Value, keys: &[&str]) -> u64 {
    for k in keys {
        if let Some(x) = v.get(*k) {
            let ms = to_ms(Some(x));
            if ms > 0 {
                return ms;
            }
        }
    }
    for k in ["mtimeMs", "updated_at", "server_mtime", "updateAt", "mtime", "t"] {
        if let Some(x) = v.get(k) {
            let ms = to_ms(Some(x));
            if ms > 0 {
                return ms;
            }
        }
    }
    0
}

pub(super) fn g_bool(v: &Value, keys: &[&str]) -> bool {    for k in keys {
        match v.get(*k) {
            Some(Value::Bool(b)) => return *b,
            Some(Value::Number(n)) if n.as_i64() == Some(1) => return true,
            Some(Value::String(s)) if s == "1" || s == "true" => return true,
            _ => {}
        }
    }
    false
}

/// Set-Cookie 列表 → cookie 头串（取 name=value，丢弃属性；同名只留第一条）。
pub(super) fn cookie_str(set_cookies: &[String], wanted: Option<&[&str]>) -> String {
    let mut out: Vec<String> = Vec::new();
    for raw in set_cookies {
        let pair = raw.split(';').next().unwrap_or("").trim().to_string();
        let Some((name, _)) = pair.split_once('=') else { continue };
        let name = name.trim();
        if let Some(w) = wanted {
            if !w.contains(&name) {
                continue;
            }
        }
        if out.iter().any(|c| c.split_once('=').map(|(n, _)| n) == Some(name)) {
            continue;
        }
        out.push(pair);
    }
    out.join("; ")
}

// ───────────────────────── 扫码会话 Cookie（简易 jar） ─────────────────────────

/// [lc-2231] 扫码链路必须把上游下发的会话 Cookie 带着走。
///
/// 两个真实的失败案例（2026-11-18 用户实测）：
/// - **夸克**：`getTokenForQrcodeLogin` 下发 `_UP_*` 会话 Cookie，后面的
///   `getServiceTicketByQrcodeToken` 与 `pan.quark.cn/account/info` 都要它。
///   不带 → 拿不到 service_ticket / 换不出 `__pus`；
/// - **百度**：`getqrcode` 下发 `BAIDUID`，`qrbdusslogin` 缺它就把 `v` 判成
///   310005「验证信息已过期」——表现正是「手机点了确认，桌面报错换不到 BDUSS」。
///
/// reqwest 的 `cookies` feature 没开（也不想为一个扫码流程引入 jar 依赖），
/// 这里就用手写的最小实现：只存 name=value，按上游返回顺序覆盖同名项。
/// 会话 Cookie 全部随 `QrState` 一起编码下发，**不进日志、不落盘**。
#[derive(Default, Clone)]
pub(crate) struct CookieJar(pub(crate) Vec<(String, String)>);

impl CookieJar {
    pub(super) fn absorb(&mut self, set_cookies: &[String]) {
        for raw in set_cookies {
            let pair = raw.split(';').next().unwrap_or("").trim();
            let Some((name, value)) = pair.split_once('=') else { continue };
            let name = name.trim();
            if name.is_empty() {
                continue;
            }
            match self.0.iter_mut().find(|(k, _)| k == name) {
                Some(slot) => slot.1 = value.trim().to_string(),
                None => self.0.push((name.to_string(), value.trim().to_string())),
            }
        }
    }

    /// 只要这些名字（顺序按 `wanted`），用于挑出品凭据。
    pub(super) fn pick(&self, wanted: &[&str]) -> Vec<(String, String)> {
        wanted
            .iter()
            .filter_map(|w| {
                self.0
                    .iter()
                    .find(|(k, v)| k == w && !v.is_empty())
                    .map(|(k, v)| (k.clone(), v.clone()))
            })
            .collect()
    }

    pub(super) fn header(&self) -> String {
        self.0
            .iter()
            .filter(|(_, v)| !v.is_empty())
            .map(|(k, v)| format!("{k}={v}"))
            .collect::<Vec<_>>()
            .join("; ")
    }

    pub(super) fn is_empty(&self) -> bool {
        self.0.iter().all(|(_, v)| v.is_empty())
    }

    pub(super) fn to_json(&self) -> Value {
        Value::Array(
            self.0
                .iter()
                .map(|(k, v)| json!({ "name": k, "value": v }))
                .collect(),
        )
    }

    pub(super) fn from_json(v: &Value) -> Self {
        let mut jar = CookieJar::default();
        if let Some(arr) = v.as_array() {
            for it in arr {
                let name = it.get("name").and_then(|x| x.as_str()).unwrap_or("");
                let value = it.get("value").and_then(|x| x.as_str()).unwrap_or("");
                if !name.is_empty() {
                    jar.0.push((name.to_string(), value.to_string()));
                }
            }
        }
        jar
    }
}

/// 收一条响应的 Set-Cookie 进 jar。
pub(super) fn absorb_set_cookie(jar: &mut CookieJar, resp: &reqwest::Response) {
    let setc: Vec<String> = resp
        .headers()
        .get_all(reqwest::header::SET_COOKIE)
        .iter()
        .filter_map(|h| h.to_str().ok().map(|s| s.to_string()))
        .collect();
    jar.absorb(&setc);
}

/// 夸克 Cookie 轮换（实测：任意响应都可能轮换 `__puus` / `__pus`）。
/// 只替换这两个键的值，其余原样保留；不做合并就继续用旧串 → 播一会儿就 401。
pub(crate) fn merge_quark_cookies(current: &str, rotated: &[(String, String)]) -> Option<String> {
    if rotated.is_empty() {
        return None;
    }
    let mut parts: Vec<(String, String)> = current
        .split(';')
        .filter_map(|p| {
            let p = p.trim();
            let (k, v) = p.split_once('=')?;
            Some((k.trim().to_string(), v.trim().to_string()))
        })
        .collect();
    let mut changed = false;
    for (name, value) in rotated {
        if value.is_empty() {
            continue;
        }
        match parts.iter_mut().find(|(k, _)| k == name) {
            Some(slot) => {
                if &slot.1 != value {
                    slot.1 = value.clone();
                    changed = true;
                }
            }
            None => {
                parts.push((name.clone(), value.clone()));
                changed = true;
            }
        }
    }
    if !changed {
        return None;
    }
    Some(
        parts
            .iter()
            .map(|(k, v)| format!("{k}={v}"))
            .collect::<Vec<_>>()
            .join("; "),
    )
}

/// 夸克业务 POST：POST + JSON（GET 一律 405），顺带处理 Cookie 轮换并写回凭据仓。
pub(super) async fn quark_post(path: &str, body: Value, cookies: &str) -> Result<Value, String> {
    let url = format!("https://drive-pc.quark.cn/1/clouddrive{path}?pr=ucpro&fr=pc");
    let resp = client()
        .post(&url)
        .header("Content-Type", "application/json")
        .header("Cookie", cookies)
        .header("Referer", "https://pan.quark.cn/")
        .json(&body)
        .send()
        .await
        .map_err(|e| format!("夸克请求失败: {e}"))?;
    let status = resp.status();
    let rotated: Vec<(String, String)> = resp
        .headers()
        .get_all(reqwest::header::SET_COOKIE)
        .iter()
        .filter_map(|h| h.to_str().ok())
        .filter_map(|raw| {
            let pair = raw.split(';').next()?.trim();
            let (k, v) = pair.split_once('=')?;
            let k = k.trim();
            if ["__puus", "__pus", "__kp", "__ktd"].contains(&k) {
                Some((k.to_string(), v.trim().to_string()))
            } else {
                None
            }
        })
        .collect();
    if let Some(next) = merge_quark_cookies(cookies, &rotated) {
        persist_quark_cookies(&next);
    }
    let text = resp.text().await.map_err(|e| format!("夸克响应读取失败: {e}"))?;
    if !status.is_success() {
        return Err(format!(
            "夸克 HTTP {}（登录态可能失效）: {}",
            status.as_u16(),
            text.chars().take(160).collect::<String>()
        ));
    }
    serde_json::from_str(&text).map_err(|_| {
        format!("夸克返回非 JSON：{}", text.chars().take(120).collect::<String>())
    })
}

/// 轮换后的 Cookie 写回凭据仓（保留 userName / 其它字段）。
pub(crate) fn persist_quark_cookies(cookies: &str) {
    let all = load_auth();
    let mut cred = all.get("quark").cloned().unwrap_or_else(|| json!({}));
    if let Some(obj) = cred.as_object_mut() {
        obj.insert("cookies".to_string(), json!(cookies));
        obj.insert("saved_at_ms".to_string(), json!(now_ms()));
    }
    if let Err(e) = save_provider_auth("quark", cred) {
        crate::libmpv::trace(&format!("[quark] Cookie 轮换写盘失败: {e}"));
    }
}

/// 文本链接 → SVG 二维码 data URI（与 bili_qr 同款渲染；光鸭模块复用）。
pub(crate) fn qr_svg_data_uri(text: &str) -> Result<String, String> {
    use qrcode::render::svg;
    let code = qrcode::QrCode::new(text.as_bytes()).map_err(|e| format!("生成二维码失败: {e}"))?;
    let s = code
        .render::<svg::Color>()
        .min_dimensions(240, 240)
        .quiet_zone(true)
        .build();
    Ok(format!("data:image/svg+xml;base64,{}", STANDARD.encode(s.as_bytes())))
}

/// [lc-2627] 把**上游给的二维码图片 URL** 拉下来转成 data URI。
///
/// 为什么需要：百度 `device/code` 返回的 `qrcode_url` 指向**一张现成的 PNG**
/// （实测 1205 字节、`\x89PNG` 开头），它的**内容不是可再编码的文本**。
/// 早期实现把 `qrcode_url` 当文本又喂给 `qr_svg_data_uri`，
/// 于是生成了一张「内容是这串 URL」的二维码 —— 手机扫出来是一段网址，
/// 而不是登录确认（用户实测报障）。
///
/// 正确做法有两条，按顺序尝试：
///   ① 直接下载 qrcode_url 作为图片（百度就是这条路）；
///   ② 上游没给图、只给了「验证页 + 用户码」时，才用 `qr_svg_data_uri` 自绘
///      （下游 115 走的是这条，它的 `qrcode` 字段是可编码文本）。
pub(crate) async fn qr_image_url_to_data_uri(url: &str) -> Result<String, String> {
    let resp = client()
        .get(url)
        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
        .send()
        .await
        .map_err(|e| format!("下载二维码图片失败: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("下载二维码图片失败: 上游 HTTP {}", resp.status().as_u16()));
    }
    // 按魔数判定图片类型，不信 Content-Type（各家不规范）
    let bytes = resp.bytes().await.map_err(|e| format!("读取二维码图片失败: {e}"))?;
    let mime = if bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        "image/png"
    } else if bytes.starts_with(b"\xff\xd8") {
        "image/jpeg"
    } else if bytes.starts_with(b"GIF8") {
        "image/gif"
    } else if bytes.len() > 4 && &bytes[0..4] == b"<svg" || bytes.starts_with(b"<?xml") {
        // 少数上游直接回 SVG
        return Ok(format!("data:image/svg+xml;base64,{}", STANDARD.encode(&bytes)));
    } else {
        return Err(format!(
            "上游返回的不是图片（前 8 字节 {:?}）",
            &bytes[..bytes.len().min(8)]
        ));
    };
    Ok(format!("data:{mime};base64,{}", STANDARD.encode(&bytes)))
}

use base64::engine::general_purpose::STANDARD;

pub(super) fn now_ms() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

/// 光鸭等子模块需要的当前时间（避免每个模块各写一份）。
pub(crate) fn now_ms_pub() -> u64 {
    now_ms()
}

// ───────────────────────── 光鸭设备码状态串 ─────────────────────────

/// 光鸭登录状态串：device_code + 设备指纹 + 过期时间。
/// 设备 id 必须跟着 state 走 —— 确认 token 时上游按指纹绑定，换了指纹换不出 token。
#[derive(serde::Serialize, serde::Deserialize)]
pub(super) struct GuangyaState {
    pub(super) device_code: String,
    pub(super) device_id: String,
    pub(super) exp_ms: u64,
}

pub(crate) fn pack_guangya_state(device_code: &str, device_id: &str, ttl_ms: u64) -> String {
    let st = GuangyaState {
        device_code: device_code.to_string(),
        device_id: device_id.to_string(),
        exp_ms: now_ms() + ttl_ms,
    };
    STANDARD.encode(serde_json::to_string(&st).unwrap_or_default().as_bytes())
}

/// 解出 (device_code, device_id, 是否已过期)。光鸭的码只有 120s，
/// 过期本身就是正常轮询结果（status=3），不作为 Err 抛出。
pub(crate) fn unpack_guangya_state(s: &str) -> Result<(String, String, bool), String> {
    let raw = STANDARD
        .decode(s.trim())
        .map_err(|_| "光鸭登录状态无效，请刷新二维码".to_string())?;
    let st: GuangyaState =
        serde_json::from_slice(&raw).map_err(|_| "光鸭登录状态无效，请刷新二维码".to_string())?;
    Ok((st.device_code, st.device_id, now_ms() > st.exp_ms))
}

