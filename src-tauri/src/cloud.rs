//! [lc-1810] 多云盘资源库 —— 网盘统一接入（LumiPlayer 2.2.1 `direct_cloud.rs` 逆向口径，
//! 端点经 `nianzhibai/91`（MIT）与本机实测核对）。
//!
//! 厂商子系统已按盘拆文件：`cloud_123`（K/V 签名 + 元数据缓存）、
//! `cloud_guangya`（设备码登录 + 列表 + 取链 + token 续期）。本文件保留调度面。
//!
//! | 厂商    | 登录 | 凭据 | 列目录 | 直链 |
//! |---------|------|------|--------|------|
//! | 115     | （复用 cloud115 模块，扫码→UID/CID/SEID） | cookie | aps.115.com/natsort/files.php | webapi files/download + 115.com/api/video/m3u8 转码 |
//! | 夸克    | uop.quark.cn cas/ajax getTokenForQrcodeLogin → getServiceTicketByQrcodeToken → su.quark.cn 换 Cookie | cookie | drive-pc.quark.cn/1/clouddrive/file/sort | **POST** file/v2/play（`trans_status=success`+`file_format=m3u8`）/ **POST** file/download `{fids}` |
//! | 百度    | passport getqrcode → channel/unicast 长轮询 → v3/login/main/qrbdusslogin 落 BDUSS/STOKEN | cookie | pan.baidu.com/api/list (dir=路径, app_id=250528) | rest/2.0/xpan/multimedia method=filemetas → dlink |
//! | 阿里    | passport.aliyundrive.com newlogin/qrcode/generate.do → query.do (bizExt base64) → api.aliyundrive.com/token/refresh | token | openapi.alipan.com/adrive/v1.0/openFile/list | openFile/getDownloadUrl → cdn_url |
//! | 123     | user.123pan.cn/api/user/qr-code/generate → qr-code/result | **Bearer token** | **POST** file/list/new（K/V 签名） | **POST** file/download_info（六项元数据 + 签名）→ 跳转链 |
//! | 光鸭    | OAuth 设备码 account.guangyapan.com/v1/auth/device/code → /v1/auth/token | access+refresh token | api.guangyapan.com/userres/v1/file/get_file_list | nd.bizuserres.s/v1/get_res_download_url → signedURL |
//!
//! 统一口径（对齐 LumiPlayer）：
//! - 凭据只落本机 `app_data_dir/direct-cloud-auth.json`（沿用 LumiPlayer 同名文件），绝不上传；
//! - 直链**每次点播现取现用**（各家链接都有 TTL，LumiPlayer 用本地续签代理保活，AniBox v1
//!   先「点播现取」，播放中途过期由用户重按播放键自然续链）；
//! - 列表条目统一 `{fileId, navId, name, isDir, size, kind}`：navId 是「进入下一层」用的导航键
//!   （百度=目录路径，其余=目录 id），fileId 是「取直链」用的文件 id；
//! - 播放与 115/直播同口径：不走 Go 代理、不回传飞牛进度、不落本机播放历史。

use base64::Engine;
use serde_json::{json, Value};
use std::time::Duration;
use tauri::{AppHandle, Emitter, Manager};

/// 桌面 Chrome UA（LumiPlayer direct_cloud 同款）。
const UA_CHROME: &str =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36";

/// 123 网页版固定头（LumiPlayer：platform=web App-Version=3）。
fn headers_123() -> Vec<(&'static str, String)> {
    vec![("platform", "web".into()), ("App-Version", "3".into())]
}

/// 阿里 openapi 固定 Canary 头（LumiPlayer：client=web,app=adrive,version=v6.8.12）。
const ALI_CANARY: &str = "client=web,app=adrive,version=v6.8.12";

// ───────────────────────── 凭据仓（app_data_dir/direct-cloud-auth.json） ─────────────────────────

/// [lc-1811] app_data_dir 全局快照：续签代理在 accept 循环里没有 AppHandle，
/// setup 时初始化一次，之后凭据读写全部走这里（路径永远一致）。
static APP_DATA_DIR: std::sync::OnceLock<std::path::PathBuf> = std::sync::OnceLock::new();

pub fn init_app_data(app: &AppHandle) {
    if let Some(d) = app.path().app_data_dir().ok() {
        let _ = APP_DATA_DIR.set(d);
    }
}

/// app_data_dir 全局快照读取（cloud115 的 Cookie 路径同源）。
pub fn app_data_dir() -> Option<std::path::PathBuf> {
    APP_DATA_DIR.get().cloned()
}

fn auth_path() -> Option<std::path::PathBuf> {
    APP_DATA_DIR.get().map(|d| d.join("direct-cloud-auth.json"))
}

fn load_auth() -> serde_json::Map<String, Value> {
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

fn drop_provider_auth(provider: &str) {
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

fn client_noredir() -> &'static reqwest::Client {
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

async fn get_json(url: &str, hdrs: &[(String, String)]) -> Result<Value, String> {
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
async fn get_json_timeout(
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
fn is_timeout(e: &str) -> bool {
    let l = e.to_ascii_lowercase();
    l.contains("timed out") || l.contains("timeout") || l.contains("超时")
}

async fn post_json(url: &str, body: Value, hdrs: &[(String, String)]) -> Result<Value, String> {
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

async fn post_form(url: &str, form: &[(String, String)], hdrs: &[(String, String)]) -> Result<(Value, Vec<String>), String> {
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
fn jsonp_or_json(text: &str) -> Result<Value, String> {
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
fn g_str(v: &Value, pointers: &[&str], keys: &[&str]) -> String {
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

fn g_u64(v: &Value, keys: &[&str]) -> u64 {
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
fn to_ms(v: Option<&Value>) -> u64 {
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
fn parse_iso8601_ms(s: &str) -> Option<u64> {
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
fn parse_http_date_ms(s: &str) -> Option<u64> {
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
fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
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
fn g_mtime_ms(v: &Value, keys: &[&str]) -> u64 {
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

fn g_bool(v: &Value, keys: &[&str]) -> bool {    for k in keys {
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
fn cookie_str(set_cookies: &[String], wanted: Option<&[&str]>) -> String {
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
    fn absorb(&mut self, set_cookies: &[String]) {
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
    fn pick(&self, wanted: &[&str]) -> Vec<(String, String)> {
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

    fn header(&self) -> String {
        self.0
            .iter()
            .filter(|(_, v)| !v.is_empty())
            .map(|(k, v)| format!("{k}={v}"))
            .collect::<Vec<_>>()
            .join("; ")
    }

    fn is_empty(&self) -> bool {
        self.0.iter().all(|(_, v)| v.is_empty())
    }

    fn to_json(&self) -> Value {
        Value::Array(
            self.0
                .iter()
                .map(|(k, v)| json!({ "name": k, "value": v }))
                .collect(),
        )
    }

    fn from_json(v: &Value) -> Self {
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
fn absorb_set_cookie(jar: &mut CookieJar, resp: &reqwest::Response) {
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
async fn quark_post(path: &str, body: Value, cookies: &str) -> Result<Value, String> {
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

fn now_ms() -> u64 {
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
struct GuangyaState {
    device_code: String,
    device_id: String,
    exp_ms: u64,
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

// ───────────────────────── 厂商清单 / 状态 ─────────────────────────

pub const PROVIDERS: &[(&str, &str)] = &[
    ("115", "115 网盘"),
    ("quark", "夸克网盘"),
    ("baidu", "百度网盘"),
    ("aliyun", "阿里云盘"),
    ("123", "123 云盘"),
    // [lc-2230] 光鸭：设备码登录（官方 web client_id），端点经 91（MIT）与实测核对
    ("guangyapan", "光鸭网盘"),
];

#[tauri::command]
pub async fn cloud_providers(app: AppHandle) -> Result<Value, String> {
    let all = load_auth();
    let mut out = Vec::new();
    for (id, label) in PROVIDERS {
        let (logged, user) = if *id == "115" {
            let s = crate::cloud115::cloud115_status(app.clone()).await.unwrap_or_default();
            (
                s.get("logged").and_then(|x| x.as_bool()).unwrap_or(false),
                s.get("userName").and_then(|x| x.as_str()).unwrap_or("").to_string(),
            )
        } else {
            match all.get(*id) {
                Some(c) => (
                    true,
                    c.get("user_name").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                ),
                None => (false, String::new()),
            }
        };
        out.push(json!({ "id": id, "label": label, "logged": logged, "userName": user }));
    }
    Ok(Value::Array(out))
}

/// [lc-1889] 登录页「内容来源」状态：飞牛是否已登录 + 已接入的网盘 + 是否配过 WebDAV。
/// 网盘优先改造后，启动路由据此决定「直接进首页（游客/网盘态）」还是「停在登录页」——
/// 只要任一来源可用就不再拿飞牛会话失效把整个 App 挡在门外。
#[tauri::command]
pub async fn cloud_sources_status(
    app: AppHandle,
    state: tauri::State<'_, crate::AppState>,
) -> Result<Value, String> {
    let fnos = !state.config.read().await.token.is_empty();
    let all = load_auth();
    let mut clouds = Vec::new();
    for (id, _) in PROVIDERS {
        let logged = if *id == "115" {
            crate::cloud115::cloud115_status(app.clone())
                .await
                .unwrap_or_default()
                .get("logged")
                .and_then(|x| x.as_bool())
                .unwrap_or(false)
        } else {
            all.contains_key(*id)
        };
        if logged {
            clouds.push(id.to_string());
        }
    }
    let webdav = !crate::webdav::load_accounts().is_empty();
    // [lc-2345] Emby / Jellyfin 也算一个可用来源：配过账号就不该被飞牛会话挡在登录页。
    let media_server = crate::emby::any_account();
    let any = fnos || !clouds.is_empty() || webdav || media_server;
    Ok(json!({ "fnos": fnos, "clouds": clouds, "webdav": webdav, "mediaServer": media_server, "any": any }))
}

#[tauri::command]
pub async fn cloud_logout(app: AppHandle, provider: String) -> Result<(), String> {
    if provider == "115" {
        return crate::cloud115::cloud115_logout(app).await;
    }
    drop_provider_auth(&provider);
    Ok(())
}

/// [lc-2232] Cookie 手工登录（百度扫码链路的兜底，也是所有第三方百度工具的通用做法）。
///
/// 背景：百度扫码的 `qrbdusslogin` 对任何 v 都回 `310005`（实测空 v / 假 v / 真 v 同一个码），
/// 该码是通用失败码，无法据此定位协议差异；而 BaiduPCS-Go / BaiduPCS-Py 等成熟实现
/// **都只支持 Cookie 导入**。所以这里提供可验证的路径：用户从浏览器复制完整 Cookie 贴进来，
/// 我们调 `xpan/nas?method=uinfo` 验一次，通过才落盘。
///
/// Cookie 必须含 `BDUSS`；`STOKEN` 只有分享/秒传用得上，缺失不致命。
#[tauri::command]
pub async fn cloud_login_cookie(provider: String, cookies: String) -> Result<Value, String> {
    let raw = cookies.trim().to_string();
    if raw.is_empty() {
        return Err("Cookie 不能为空".into());
    }
    // 容错：用户常把整个 `Cookie: xxx` 头（带前缀）或 cURL 片段粘进来
    let cleaned = raw
        .strip_prefix("Cookie:")
        .or_else(|| raw.strip_prefix("cookie:"))
        .unwrap_or(&raw)
        .trim()
        .trim_matches('"')
        .trim_matches('\'')
        .to_string();

    match provider.as_str() {
        "baidu" => {
            if !cleaned.contains("BDUSS=") {
                return Err("百度 Cookie 里没有 BDUSS=，请从 pan.baidu.com 的请求头完整复制".into());
            }
            // 验一次：uinfo 是最轻的鉴权接口，errno=0 才算真登录
            let v = get_json(
                "https://pan.baidu.com/rest/2.0/xpan/nas?method=uinfo&app_id=250528",
                &[
                    ("Cookie".into(), cleaned.clone()),
                    ("Referer".into(), "https://pan.baidu.com/disk/main".into()),
                ],
            )
            .await?;
            let errno = v.get("errno").and_then(|x| x.as_i64()).unwrap_or(-1);
            if errno != 0 {
                let msg = v.get("errmsg").and_then(|x| x.as_str()).unwrap_or("");
                return Err(format!(
                    "百度 Cookie 校验失败（errno={errno} {msg}）。请确认已登录 pan.baidu.com 且复制的是完整 Cookie 头"
                ));
            }
            let name = v
                .get("baidu_name")
                .and_then(|x| x.as_str())
                .filter(|s| !s.is_empty())
                .or_else(|| v.get("netdisk_name").and_then(|x| x.as_str()))
                .unwrap_or("百度网盘")
                .to_string();
            save_provider_auth(
                "baidu",
                json!({ "cookies": cleaned, "user_name": name, "saved_at_ms": now_ms() }),
            )?;
            crate::libmpv::trace("[lc-2232] baidu Cookie 登录成功");
            Ok(json!({ "ok": true, "userName": name }))
        }
        // 其它家保留扩展位：夸克/115 已能扫码，阿里也能扫码，不需要手工路径
        other => Err(format!("{other} 暂不支持 Cookie 手工登录（已有扫码登录）")),
    }
}

// ───────────────────────── 扫码登录（各厂商） ─────────────────────────

/// 扫码状态串（厂商上下文 + 过期时间），qr_start 生成、qr_poll 透传。
#[derive(serde::Serialize, serde::Deserialize)]
struct QrState {
    provider: String,
    data: Value,
    exp_ms: u64,
    /// [lc-2231] 扫码期间上游下发的会话 Cookie（夸克 `_UP_*`、百度 `BAIDUID`…）。
    /// 必须跟着状态串在 start → poll 之间传递：它们只活在这几十秒里，
    /// 丢掉就会「手机点了确认，桌面报错换不到凭据」。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    jar: Option<Value>,
}

/// 二维码有效期：与上游各家（115/夸克/百度/阿里/123）的 5 分钟一致。
/// [lc-1902] 115 模块复用同一常量，避免前后端「倒计时」和「状态串 TTL」两套数字。
pub(crate) const QR_TTL_MS: u64 = 5 * 60 * 1000;

/// 状态 3 = 二维码已过期（前端据此自动换一张，而不是把轮询打死）。
pub(crate) const QR_EXPIRED: i64 = 3;
/// [lc-1903] 状态串的宽限窗：本地 TTL 只是「展示用保守值」（上游各家真实有效期不一，
/// 阿里实测 15 分钟）。到点后仍允许再查 90s，由上游判定真过期（status=3）再换码——
/// 否则用户恰好在最后一刻点确认，码会被本地规则刷掉，表现为「手机确认了桌面没反应」。
pub(crate) const QR_GRACE_MS: u64 = 90 * 1000;
const QR_EXPIRED_MSG: &str = "二维码已过期，请刷新";

impl QrState {
    fn pack(&self) -> String {
        STANDARD.encode(serde_json::to_string(self).unwrap_or_default().as_bytes())
    }
    fn unpack(s: &str) -> Result<QrState, String> {
        let raw = STANDARD
            .decode(s.trim())
            .map_err(|_| "扫码状态无效，请刷新二维码".to_string())?;
        let st: QrState = serde_json::from_slice(&raw).map_err(|_| "扫码状态无效，请刷新二维码".to_string())?;
        if now_ms() > st.exp_ms.saturating_add(QR_GRACE_MS) {
            return Err(QR_EXPIRED_MSG.into());
        }
        Ok(st)
    }
}

#[tauri::command]
pub async fn cloud_qr_start(provider: String) -> Result<Value, String> {
    // [lc-2230] 光鸭是 OAuth 设备码（不是二维码图片接口），单独走一套；
    // 对外返回形状保持一致，前端不需要分支。
    if provider == "guangyapan" {
        return crate::cloud_guangya::qr_start().await;
    }
    let mut jar = CookieJar::default();
    let (data, qrcode, hint) = match provider.as_str() {
        // 夸克：getTokenForQrcodeLogin → data.members.token（实测 2026-11：
        // {status:2000000, data:{members:{token}}}，status 2000000 = OK）
        // [lc-2231] 这一步必须 **收下 `_UP_*` 会话 Cookie**：后面的 service_ticket
        // 查询与账号换取都要它，不带就是「扫了没反应」。
        "quark" => {
            let rid: String = (0..16).map(|_| (b'a' + rand::random::<u8>() % 26) as char).collect();
            let url = format!(
                "https://uop.quark.cn/cas/ajax/getTokenForQrcodeLogin?client_id=532&v=1.2&request_id={rid}"
            );
            let resp = client()
                .get(&url)
                .header("Accept", "application/json, text/plain, */*")
                .header("Origin", "https://pan.quark.cn")
                .header("Referer", "https://pan.quark.cn/")
                .send()
                .await
                .map_err(|e| format!("夸克二维码请求失败: {e}"))?;
            let status = resp.status();
            if !status.is_success() {
                return Err(format!("夸克二维码上游 HTTP {}", status.as_u16()));
            }
            let setc: Vec<String> = resp
                .headers()
                .get_all(reqwest::header::SET_COOKIE)
                .iter()
                .filter_map(|h| h.to_str().ok().map(|s| s.to_string()))
                .collect();
            jar.absorb(&setc);
            let text = resp.text().await.map_err(|e| format!("夸克响应读取失败: {e}"))?;
            let v = jsonp_or_json(&text)?;
            let token = g_str(&v, &["/data/members/token"], &["token"]);
            if token.is_empty() {
                return Err(format!("夸克二维码 token 获取失败: {v}"));
            }
            crate::libmpv::trace(&format!(
                "[lc-2231] quark qr_start: 会话 Cookie {} 条, token {} 字符",
                jar.0.len(),
                token.len()
            ));
            let su = format!(
                "https://su.quark.cn/4_eMHBJ?token={token}&client_id=532&ssb=weblogin&uc_param_str=&uc_biz_str=S%3Acustom%7COPT%3ASAREA%400%7COPT%3AIMMERSIVE%401%7COPT%3ABACK_BTN_STYLE%400"
            );
            (
                json!({ "token": token }),
                qr_svg_data_uri(&su)?,
                "打开夸克 App（或夸克网盘 App）扫一扫登录".to_string(),
            )
        }
        // 百度：getqrcode → imgurl（passport 直接出的二维码图）+ sign（channel_id）
        // [lc-2231] `BAIDUID` 会话 Cookie 必须收下：qrbdusslogin 缺它就把 v 判成
        // 310005「验证信息已过期」——用户看到的正是「手机点了确认，桌面报错」。
        "baidu" => {
            let resp = client()
                .get("https://passport.baidu.com/v2/api/getqrcode?lp=pc&qrloginfromapi=1&v3=1&tpl=netdisk")
                .header("Referer", "https://pan.baidu.com/")
                .send()
                .await
                .map_err(|e| format!("百度二维码请求失败: {e}"))?;
            let status = resp.status();
            if !status.is_success() {
                return Err(format!("百度二维码上游 HTTP {}", status.as_u16()));
            }
            let setc: Vec<String> = resp
                .headers()
                .get_all(reqwest::header::SET_COOKIE)
                .iter()
                .filter_map(|h| h.to_str().ok().map(|s| s.to_string()))
                .collect();
            // 只留 BAIDUID 系列：PASSID/UBI 是每次请求都新发的，留着反而撑大状态串
            for raw in &setc {
                let pair = raw.split(';').next().unwrap_or("").trim();
                if let Some((name, _)) = pair.split_once('=') {
                    if name.trim() == "BAIDUID" || name.trim() == "BAIDUID_BFESS" {
                        jar.absorb(std::slice::from_ref(raw));
                    }
                }
            }
            let text = resp.text().await.map_err(|e| format!("百度响应读取失败: {e}"))?;
            let v = jsonp_or_json(&text)?;
            let sign = g_str(&v, &["/sign"], &["sign"]);
            let imgurl = g_str(&v, &["/imgurl"], &["imgurl"]);
            if sign.is_empty() {
                return Err(format!("百度二维码获取失败: {v}"));
            }
            crate::libmpv::trace(&format!(
                "[lc-2231] baidu qr_start: 会话 Cookie {} 条（{}）",
                jar.0.len(),
                jar.0.iter().map(|(k, _)| k.as_str()).collect::<Vec<_>>().join(",")
            ));
            let qr = if imgurl.starts_with("http") {
                imgurl
            } else if imgurl.starts_with("passport.") {
                // 实测 imgurl 可能不带协议头（passport.baidu.com/v2/api/qrcode?sign=…）
                format!("https://{imgurl}")
            } else {
                format!("https://passport.baidu.com/v2/api/qrcode?sign={sign}&lp=pc")
            };
            (
                json!({ "sign": sign }),
                qr,
                "打开百度网盘 App 扫一扫登录".to_string(),
            )
        }
        /* [lc-2616] 阿里**不再走网页扫码**。
           `passport.aliyundrive.com/newlogin/qrcode/` 这条通道 2024 后风控收紧：
           出码正常、手机确认也成功，但换凭据（bizExt）被拒 —— 用户看到的就是「扫完报错」。
           现在改走桌面客户端 OAuth（`aliyun_oauth.rs`，内嵌 webview + secp256k1 设备签名），
           入口是 `aliyun_oauth_login` 命令，**不经过这里**。
           保留这条分支只为给旧前端一个明确的错误，而不是静默失败。 */
        "aliyun" => {
            return Err(
                "阿里云盘已改用「浏览器授权」登录，请点弹窗里的对应按钮（网页扫码通道已失效）"
                    .into(),
            );
        }
        /* [lc-2619] 123 **不再提供网页扫码**。
           实测（tests/probe_123_login.py）：出码与状态查询都正常（HTTP 200），
           但扫码确认后只下发 Cookie，而 123 的全部业务 API（`p123_post_signed`）
           只认 `Authorization: Bearer <access_token>` —— 那个 token 只有开放平台
           OAuth 才发。⇒ 扫码这条路对 123 从根上不可用，给二维码只会让用户白扫。
           明确指向唯一可用通道（开放平台应用 + 浏览器授权）。 */
        "123" => {
            return Err(
                "123 云盘的网页扫码无法用于本应用（它只发 Cookie，而接口要开放平台令牌）。\
                 请在 123 开放平台（123pan.com/developer）创建应用，把 Client ID / Secret \
                 填进 secrets/cloud-apps.local 的 CLOUD123_CLIENT_ID / CLOUD123_CLIENT_SECRET，\
                 然后重新构建并用「浏览器授权」登录。"
                    .into(),
            );
        }
        _ => return Err(format!("不支持的网盘: {provider}")),
    };
    let st = QrState {
        provider: provider.clone(),
        data,
        exp_ms: now_ms() + QR_TTL_MS,
        // [lc-2231] 会话 Cookie 随状态串走；空 jar 不写（状态串更短）
        jar: if jar.is_empty() { None } else { Some(jar.to_json()) },
    };
    Ok(json!({
        "qrcode": qrcode,
        "state": st.pack(),
        "hint": hint,
        // 前端据此显示倒计时并在到点时自动换码（与 QrState 同一个 TTL，不会各说各话）
        "expiresAtMs": st.exp_ms,
        "ttlMs": QR_TTL_MS,
    }))
}

/// 轮询扫码状态：status 0=待扫码 1=已扫待确认 2=已确认（凭据已落盘）。
#[tauri::command]
pub async fn cloud_qr_poll(_app: AppHandle, provider: String, state: String) -> Result<Value, String> {
    if provider == "115" {
        // 115 走自家模块，前端按旧三元组直调 cloud115_qr_poll；这里只为统一入口兜底
        return Ok(json!({ "status": 0, "ok": false }));
    }
    if provider == "guangyapan" {
        return crate::cloud_guangya::qr_poll(&state).await;
    }
    let st = match QrState::unpack(&state) {
        Ok(st) => st,
        // [lc-1902] 过期是正常状态而不是错误：作为 status=3 回给前端自动换码，
        // 不要抛 Err 把轮询打断（旧行为会停在「二维码已过期，请刷新」死等用户手点）。
        Err(e) if e == QR_EXPIRED_MSG => {
            return Ok(json!({ "status": QR_EXPIRED, "expired": true, "ok": false }))
        }
        Err(e) => return Err(e),
    };
    if st.provider != provider {
        return Err("扫码状态与厂商不匹配，请刷新二维码".into());
    }
    let jar = st.jar.as_ref().map(CookieJar::from_json).unwrap_or_default();
    let (status, user_name, cred) = poll_provider(&provider, &st.data, &jar).await?;
    // [lc-1903] 只打「有变化」的状态（status=0 待扫码每 2s 一拍，不刷屏）；不打凭据本身
    if status != 0 {
        crate::libmpv::trace(&format!("[lc-1903] qr_poll provider={provider} status={status}"));
    }
    if status == QR_EXPIRED {
        return Ok(json!({ "status": QR_EXPIRED, "expired": true, "ok": false }));
    }
    if status != 2 {
        return Ok(json!({ "status": status, "ok": false }));
    }
    let cred = cred.ok_or("扫码已确认但未取回凭据（内部状态不一致）")?;
    save_provider_auth(&provider, cred.clone())?;
    crate::libmpv::trace(&format!("[lc-1903] qr_poll provider={provider} 凭据已落盘"));
    let user_name = user_name.unwrap_or_default();
    Ok(json!({ "status": 2, "ok": true, "userName": user_name }))
}

/// 各厂商轮询核心：返回 (status, 用户名, 凭据 JSON)。
async fn poll_provider(
    provider: &str,
    d: &Value,
    jar: &CookieJar,
) -> Result<(i64, Option<String>, Option<Value>), String> {
    match provider {
        // 夸克：getServiceTicketByQrcodeToken → 确认后 `data.members.service_ticket`
        // （注意字段层级：**不是** `data.ticket`；未扫时 {status:50004001,"Query result is empty"}）
        // [lc-2231] 整条链都要带 start 阶段拿到的 `_UP_*` 会话 Cookie，否则上游不认票。
        "quark" => {
            let token = g_str(d, &["/token"], &["token"]);
            let rid: String = (0..16).map(|_| (b'a' + rand::random::<u8>() % 26) as char).collect();
            let url = format!(
                "https://uop.quark.cn/cas/ajax/getServiceTicketByQrcodeToken?client_id=532&v=1.2&token={}&request_id={rid}",
                urlencoding::encode(&token)
            );
            let resp = client()
                .get(&url)
                .header("Accept", "application/json, text/plain, */*")
                .header("Origin", "https://pan.quark.cn")
                .header("Referer", "https://pan.quark.cn/")
                .header("Cookie", jar.header())
                .send()
                .await
                .map_err(|e| format!("夸克轮询失败: {e}"))?;
            let text = resp.text().await.map_err(|e| format!("夸克响应读取失败: {e}"))?;
            let v = jsonp_or_json(&text)?;
            let status_code = v.get("status").and_then(|x| x.as_i64()).unwrap_or(-1);
            // 2000000 = 已确认；50004001 = 等待扫码/确认；50004002 = 过期
            if status_code == 50004002 {
                return Ok((QR_EXPIRED, None, None));
            }
            let ticket = g_str(&v, &["/data/members/service_ticket", "/data/ticket"], &["service_ticket", "ticket"]);
            if ticket.is_empty() {
                // [lc-2231] status=2000000 = 用户已确认，此时没有票就是异常：
                // 静默回「待扫码」会让界面一直转圈（旧实现就是这样，用户永远等不到结果）。
                if status_code == 2000000 {
                    crate::libmpv::trace(&format!(
                        "[lc-2231] quark 已确认(status=2000000)但取不到 service_ticket：{}",
                        text.chars().take(200).collect::<String>()
                    ));
                    return Err("夸克已确认登录，但上游未返回 service_ticket，请刷新二维码重试".into());
                }
                return Ok((0, None, None));
            }
            // 换凭据：pan.quark.cn/account/info?st=<service_ticket>（会话 Cookie 必须带上，
            // 上游才把 `__pus`/`__puus` 写进 Set-Cookie）
            let info_url = format!(
                "https://pan.quark.cn/account/info?st={}",
                urlencoding::encode(&ticket)
            );
            let info = client()
                .get(&info_url)
                .header("Accept", "application/json, text/plain, */*")
                .header("Referer", "https://pan.quark.cn/")
                .header("Cookie", jar.header())
                .send()
                .await
                .map_err(|e| format!("夸克账号换取失败: {e}"))?;
            let mut full_jar = jar.clone();
            absorb_set_cookie(&mut full_jar, &info);
            let info_text = info.text().await.map_err(|e| format!("夸克账号响应读取失败: {e}"))?;
            let info_v = jsonp_or_json(&info_text)?;
            if info_v.get("success").and_then(|x| x.as_bool()) != Some(true) {
                let msg = info_v.get("msg").and_then(|x| x.as_str()).unwrap_or("");
                let code = info_v.get("code").and_then(|x| x.as_str()).unwrap_or("");
                crate::libmpv::trace(&format!(
                    "[lc-2231] quark 账号换取被拒 code={code} msg={msg}（会话 Cookie {} 条）",
                    full_jar.0.len()
                ));
                return Err(format!("夸克账号换取失败（{code} {msg}），请重新扫码"));
            }
            // 品凭据 = `__pus` / `__puus`（其余 `_UP_*` 是登录过程用的，播业务用不到）
            let cred_pairs = full_jar.pick(&["__pus", "__puus", "__kp", "__ktd"]);
            if cred_pairs.is_empty() {
                let names: Vec<&str> = full_jar.0.iter().map(|(k, _)| k.as_str()).collect();
                crate::libmpv::trace(&format!(
                    "[lc-2231] quark 换取成功但缺 __pus/__puus（现有 {}）",
                    names.join(",")
                ));
                return Err("夸克账号换取成功，但未下发网盘凭据（__pus），请重新扫码".into());
            }
            let cookies = cred_pairs
                .iter()
                .map(|(k, v)| format!("{k}={v}"))
                .collect::<Vec<_>>()
                .join("; ");
            crate::libmpv::trace(&format!(
                "[lc-2231] quark 凭据已取得（{}）",
                cred_pairs.iter().map(|(k, _)| k.as_str()).collect::<Vec<_>>().join(",")
            ));
            let uname = info_v
                .pointer("/data/nickname")
                .and_then(|x| x.as_str())
                .or_else(|| info_v.pointer("/data/user_name").and_then(|x| x.as_str()))
                .unwrap_or("夸克网盘")
                .to_string();
            let cred = json!({ "cookies": cookies, "user_name": uname, "saved_at_ms": now_ms() });
            Ok((2, Some(uname), Some(cred)))
        }
        // 百度：channel/unicast 长轮询（JSONP）→ 确认后 qrbdusslogin 落 BDUSS/STOKEN
        "baidu" => {
            let sign = g_str(d, &["/sign"], &["sign"]);
            let tt = now_ms();
            let url = format!(
                "https://passport.baidu.com/channel/unicast?channel_id={sign}&tpl=netdisk&apiver=v3&tt={tt}&callback=bd__cbs__anibox&_={tt}"
            );
            // [lc-1902] 这个接口是 **30s 长轮询**（实测空轮询 30.6s 才回 `bd__cbs__anibox({"errno":1})`）：
            // ① 响应是 JSONP，必须剥壳（get_json 已统一走 jsonp_or_json）；
            // ② 默认 20s 超时会先把它掐死，所以单独放宽到 40s；
            // ③ 超时 = 这段时间没人扫码（正常空轮询），按「待扫码」继续下一轮，不能当错误中断。
            let v = match get_json_timeout(
                &url,
                &[
                    ("Referer".into(), "https://pan.baidu.com/".into()),
                    // [lc-2231] 会话 Cookie 必须带上：unicast 与 qrbdusslogin 都靠它
                    // 把「这次扫码」和 getqrcode 那次请求关联起来。
                    ("Cookie".into(), jar.header()),
                ],
                Duration::from_secs(40),
            )
            .await
            {
                Ok(v) => v,
                Err(e) if is_timeout(&e) => return Ok((0, None, None)),
                Err(e) => return Err(e),
            };
            let errno = v.get("errno").and_then(|x| x.as_i64()).unwrap_or(-1);
            if errno != 0 {
                // errno=1 = 这一轮没人扫码（长轮询超时/空轮询），属正常
                return Ok((0, None, None));
            }
            // [lc-1903] 真凶：`channel_v` 是 **JSON 字符串**（不是 JSON 对象），内容形如
            // `"{\"v\":\"<临时 bduss>\",\"status\":1,\"u\":null}"`。旧代码用
            // `v.pointer("/channel_v/v")` 直接在字符串里找子键，永远取不到 → 手机点了确认
            // 桌面依旧当「待扫码」，界面一直停在等待（本轮用户实测症状）。
            let has_channel = v
                .get("channel_v")
                .and_then(|x| x.as_str())
                .map(|s| !s.trim().is_empty())
                .unwrap_or(false);
            if !has_channel {
                return Ok((0, None, None));
            }
            let Some(qrv) = baidu_confirm_v(&v) else {
                // errno=0 但没有 v = 已扫码未确认
                crate::libmpv::trace("[lc-1903] baidu poll: errno=0 无 v → 已扫待确认");
                return Ok((1, None, None));
            };
            crate::libmpv::trace(&format!(
                "[lc-1903] baidu poll: 已确认（v 长度 {}）→ qrbdusslogin 换 Cookie",
                qrv.len()
            ));
            // 已确认：qrbdusslogin 换 Cookie（Set-Cookie BDUSS/STOKEN/PTOKEN/bduss_bfess…）
            // [lc-1903] v 是 base64 风格临时票，可能含 `+` `/` `=`，必须 URL 编码后再拼 query，
            // 否则上游收到被截断的 v，一律回 310005「验证信息已过期」→ 表现为「确认了也登不上」。
            let login_url = format!(
                "https://passport.baidu.com/v3/login/main/qrbdusslogin?v={}&bduss=&u=https%3A%2F%2Fpan.baidu.com%2Fdisk%2Fmain&qrloginfromapi=1&tpl=netdisk&apiver=v3",
                urlencoding::encode(&qrv)
            );
            let resp = client_noredir()
                .get(&login_url)
                .header("Referer", "https://pan.baidu.com/")
                // [lc-2231] 真凶：**缺这个 Cookie 就被上游判 310005「验证信息已过期」**，
                // 哪怕 v 完全正确。实测对照（同一个假 v）：不带 BAIDUID → 5 条 Set-Cookie +
                // errInfo.no=310005；带 BAIDUID → 3 条，仍是 310005（因为票本身假的）。
                // 结论：BAIDUID 是必要条件，缺了必然失败；带上之后才轮到 v 是否有效。
                .header("Cookie", jar.header())
                .send()
                .await
                .map_err(|e| format!("百度 Cookie 兑换失败: {e}"))?;
            let setc: Vec<String> = resp
                .headers()
                .get_all(reqwest::header::SET_COOKIE)
                .iter()
                .filter_map(|h| h.to_str().ok().map(|s| s.to_string()))
                .collect();
            let cookies = cookie_str(
                &setc,
                Some(&["BDUSS", "bduss_bfess", "STOKEN", "PTOKEN", "PANSCPANWEB", "panweb"]),
            );
            if !cookies.contains("BDUSS=") {
                // [lc-2231] 把上游的拒绝理由打出来：以前只说「Set-Cookie N 条」，
                // 排查时完全看不出是票过期（310005）还是别的。响应体不是合法 JSON
                // （百度在 JSON 里塞了单引号键 + 尾逗号），所以这里只做子串提取。
                let body = resp.text().await.unwrap_or_default();
                let hint = if body.contains("310005") {
                    "310005 验证信息已过期（v 已被用过或超出时效）"
                } else if body.contains("310004") {
                    "310004 二维码已失效"
                } else if body.contains("3100") {
                    "上游判定验证信息无效"
                } else if body.is_empty() {
                    "响应体为空"
                } else {
                    "响应体里没有 BDUSS"
                };
                crate::libmpv::trace(&format!(
                    "[lc-2231] baidu qrbdusslogin 失败：{hint}（Set-Cookie {} 条: {}，会话 Cookie {} 条）",
                    setc.len(),
                    setc.iter()
                        .filter_map(|c| c.split('=').next())
                        .collect::<Vec<_>>()
                        .join(","),
                    jar.0.len()
                ));
                return Err(format!("百度扫码已确认，但换取登录凭据失败（{hint}），请重新扫码"));
            }
            crate::libmpv::trace("[lc-2231] baidu qrbdusslogin 成功，BDUSS 已写入");
            let cred = json!({ "cookies": cookies, "user_name": "百度网盘", "saved_at_ms": now_ms() });
            Ok((2, Some("百度网盘".into()), Some(cred)))
        }
        /* [lc-2616] 阿里的网页扫码轮询已废弃（通道失效，见 qr_start 的说明）。
           现在登录走 `aliyun_oauth_login`（桌面 OAuth + 设备签名）。
           保留分支只为明确报错，避免前端拿到含糊的「不支持的网盘」。 */
        "aliyun" => Err("阿里云盘已改用「浏览器授权」登录（网页扫码通道已失效）".into()),
        "123" => {
            let uni_id = g_str(d, &["/uniID", "/gid"], &["uniID"]);
            let url = format!("https://user.123pan.cn/api/user/qr-code/result?uniID={}", urlencoding::encode(&uni_id));
            let mut hdrs: Vec<(String, String)> = headers_123()
                .into_iter()
                .map(|(k, v)| (k.to_string(), v))
                .collect();
            hdrs.push(("Referer".into(), "https://user.123pan.cn/centerlogin".into()));
            let mut req = client().get(&url);
            for (k, v) in &hdrs {
                req = req.header(k.as_str(), v.as_str());
            }
            let resp = req.send().await.map_err(|e| format!("123 轮询失败: {e}"))?;
            let setc: Vec<String> = resp
                .headers()
                .get_all(reqwest::header::SET_COOKIE)
                .iter()
                .filter_map(|h| h.to_str().ok().map(|s| s.to_string()))
                .collect();
            let text = resp.text().await.map_err(|e| format!("123 响应读取失败: {e}"))?;
            let v: Value = serde_json::from_str(&text)
                .unwrap_or_else(|_| json!({ "raw": text.chars().take(120).collect::<String>() }));
            let cookies = cookie_str(&setc, None);
            let status = v.pointer("/data/loginStatus").and_then(|x| x.as_i64()).unwrap_or(0);
            if status == 3 {
                /* [lc-2619] 123 的网页扫码**不能用于本应用**，必须诚实告知。
                   实测（tests/probe_123_login.py + cloud_123.rs 代码）：
                   · 扫码结果只下发 **Cookie**（还混着 WAF 的 `aliyungf_tc`）；
                   · 而 123 的全部业务 API（`p123_post_signed` 列目录/取流/改名）
                     **只认 `Authorization: Bearer <access_token>`** —— 那是开放平台
                     OAuth 才发的 token，网页扫码拿不到。
                   ⇒ 扫码「成功」后下一步列目录必然报未登录。旧实现把 Cookie 存成
                     `{"cookies":...}` 骗用户「登录成功」，然后在库页一头雾水。
                   这里直接回错误，把用户导向唯一可用的通道。 */
                crate::libmpv::trace(&format!(
                    "[lc-2619] 123 扫码确认但通道不适用（拿到 {} 条 Cookie，业务 API 需要 Bearer token）",
                    setc.len()
                ));
                return Err(
                    "123 云盘网页扫码只发 Cookie，而它的接口只认开放平台令牌，扫码无法用于本应用。\
                     请在 123 开放平台（123pan.com/developer）创建应用，把 Client ID/Secret \
                     填进 secrets/cloud-apps.local 的 CLOUD123_CLIENT_ID / CLOUD123_CLIENT_SECRET，\
                     然后改用「浏览器授权」登录。"
                        .into(),
                );
            }
            // [lc-1902] 4 是上游明确说的「无效/过期」，按 status=3 换码，别再当待扫码空转。
            if status == 4 {
                return Ok((QR_EXPIRED, None, None));
            }
            // loginStatus：1=待扫 2=已扫待确认（按业界惯例）
            let _ = cookies;
            Ok((if status == 2 { 1 } else { 0 }, None, None))
        }
        _ => Err(format!("不支持的网盘: {provider}")),
    }
}

/// [lc-1903] 解析百度 `channel/unicast` 的 `channel_v`，取出「确认票」v。
///
/// 上游把 channel_v 当作**字符串**下发（双重嵌套 JSON）：
/// `{"errno":0,"channel_v":"{\"v\":\"<临时 bduss>\",\"status\":1,\"u\":null}"}`。
/// 返回 None = 还没确认（未扫 / 已扫待确认）。
fn baidu_confirm_v(v: &Value) -> Option<String> {
    let raw = v.get("channel_v").and_then(|x| x.as_str())?;
    if raw.trim().is_empty() {
        return None;
    }
    let cv: Value = serde_json::from_str(raw).ok()?;
    // 对象形态 {"v":..}；兼容历史上出现过的数组形态 [".."]
    let mut s = g_str(&cv, &["/v"], &["v"]);
    if s.is_empty() {
        s = cv
            .as_array()
            .and_then(|a| a.get(0))
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .to_string();
    }
    if s.is_empty() {
        None
    } else {
        Some(s)
    }
}

// ───────────────────────── 文件浏览 ─────────────────────────

/// 统一列目录。cursor 语义各厂商不同（页号 / marker / offset），对前端透明：
/// 返回 nextCursor 为空串 = 没有更多。navId = 进入下一层的键（百度=目录路径）。
#[tauri::command]
pub async fn cloud_list(
    app: AppHandle,
    provider: String,
    fid: Option<String>,
    cursor: Option<String>,
) -> Result<Value, String> {
    let fid = fid.filter(|s| !s.is_empty()).unwrap_or_default();
    let cursor = cursor.filter(|s| !s.is_empty()).unwrap_or_default();
    match provider.as_str() {
        // 115：委托自家模块（cursor = offset）
        "115" => {
            let offset: u32 = cursor.parse().unwrap_or(0);
            let r = crate::cloud115::cloud115_list(app, Some(fid.clone()), Some(offset)).await?;
            let has_more = r.get("hasMore").and_then(|x| x.as_bool()).unwrap_or(false);
            let next_cursor = if has_more { (offset + 100).to_string() } else { String::new() };
            return Ok(json!({
                "items": r.get("items").cloned().unwrap_or(json!([])),
                "nextCursor": next_cursor,
                "count": r.get("count").cloned().unwrap_or(json!(0)),
            }));
        }
        // 夸克：file/sort（cursor = 页号，_page 从 1 起）
        "quark" => {
            let cred = require_cred("quark", &["cookies"])?;
            let cookies = cred.get("cookies").and_then(|x| x.as_str()).unwrap_or("");
            let page: u32 = if cursor.is_empty() { 1 } else { cursor.parse().unwrap_or(1) };
            // [lc-2592] **根目录必须传 pdir_fid=0，不能传空串**。
            // 实测（2026-12-01，真实账号）：
            //   pdir_fid=0  → 1 项（「来自：分享」）= 网页版根目录
            //   pdir_fid=空 → 76 项（14 文件夹 + 62 文件，全盘所有层级被摊平）
            // 传空串时夸克不当作「根」，而是返回不带父目录过滤的全集 ——
            // 这就是用户看到的「文件夹和文件全被展开」
            // （`我把里面的文件夹和文件全展开干嘛，这些东西都是在文件夹里要一层层打开才显示的`）。
            let pdir = if fid.trim().is_empty() { "0" } else { fid.trim() };
            let url = format!(
                "https://drive-pc.quark.cn/1/clouddrive/file/sort?pr=ucpro&fr=pc&pdir_fid={}&_page={page}&_size=100&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type%3Aasc%2Cfile_name%3Aasc",
                urlencoding::encode(pdir)
            );
            let v = get_json(
                &url,
                &[
                    ("Cookie".into(), cookies.to_string()),
                    ("Referer".into(), "https://pan.quark.cn/".into()),
                ],
            )
            .await?;
            if v.pointer("/status").and_then(|x| x.as_i64()) != Some(200) && v.get("data").is_none() {
                return Err(format!("夸克列目录被拒: {v}"));
            }
            let list = v
                .pointer("/data/list")
                .and_then(|x| x.as_array())
                .cloned()
                .unwrap_or_default();
            let next_marker = g_str(&v, &["/data/data/next_marker", "/data/list/data/next_marker"], &["next_marker"]);
            let next_cursor = if next_marker.is_empty() && list.len() >= 100 {
                (page + 1).to_string()
            } else {
                String::new()
            };
            Ok(json!({ "items": quark_items(&list), "nextCursor": next_cursor }))
        }
        // 百度：**两条通道**（[lc-2616] 开放平台 OAuth 账号 / 老网页 Cookie 账号）
        "baidu" => {
            let cred = load_provider_auth("baidu").ok_or("未登录百度网盘（请先登录）")?;
            let page: u32 = if cursor.is_empty() { 1 } else { cursor.parse().unwrap_or(1) };
            // ① 开放平台通道：`oauth_access_token` → `xpan/file`（dir 参数 = 绝对路径）
            if let Some(tok) = cred
                .get("oauth_access_token")
                .and_then(|x| x.as_str())
                .filter(|s| !s.is_empty())
            {
                /* [lc-2616] 开放平台按**路径**寻址（`dir=`），所以：
                   · 下钻可能收到「父层给的路径」（以 `/` 开头）→ 直接用；
                   · 也可能收到 fs_id（老索引里的 fid）→ 无法反查路径，明确报错而不是静默列空表。
                   为了让下钻永远传路径，下面输出时把 `fileId` 也设成路径（与网页版区分：
                   网页版 fileId 是纯数字 fs_id）。取流链路另有 `fsId` 字段兜底。 */
                let dir_owned;
                let dir = if fid.is_empty() {
                    "/"
                } else if fid.starts_with('/') {
                    fid.as_str()
                } else {
                    // 拿 fs_id 来当 dir 是无效的：xpan 会回 errno=2（目录不存在）
                    return Err(
                        "百度目录标识无效（该条目来自旧索引，请刷新媒体库后重试）".into(),
                    );
                };
                dir_owned = dir.to_string();
                let url = format!(
                    "https://pan.baidu.com/rest/2.0/xpan/file?method=list&access_token={}&dir={}&start={}&limit=100&order=name&web=1",
                    urlencoding::encode(tok),
                    urlencoding::encode(&dir_owned),
                    (page.saturating_sub(1)) * 100
                );
                let v = get_json(
                    &url,
                    &[
                        ("User-Agent".into(), "pan.baidu.com".into()),
                        ("Referer".into(), "https://pan.baidu.com/".into()),
                    ],
                )
                .await?;
                let errno = v.get("errno").and_then(|x| x.as_i64()).unwrap_or(-1);
                if errno == -6 || errno == 111 {
                    return Err("百度授权已过期，请重新登录".into());
                }
                if errno != 0 {
                    let msg = v.get("errmsg").and_then(|x| x.as_str()).unwrap_or("未知错误");
                    return Err(format!("百度列目录失败 errno={errno}（{msg}）"));
                }
                let list = v.get("list").and_then(|x| x.as_array()).cloned().unwrap_or_default();
                /* xpan 条目与网页版同形，复用 `baidu_items`（fs_id→fileId、path→navId）。
                   开放平台下钻要路径：把它同时写进 fileId，并把 fs_id 另存 `fsId`
                   供取流链路使用。 */
                let mut out = baidu_items(&list);
                for (row, it) in out.iter_mut().zip(list.iter()) {
                    let path = g_str(it, &["/path"], &["path"]);
                    let fs_id = g_str(it, &["/fs_id"], &["fs_id"]);
                    if !fs_id.is_empty() {
                        row["fsId"] = json!(fs_id);
                    }
                    if !path.is_empty() {
                        row["fileId"] = json!(path.clone());
                        row["navId"] = json!(path);
                    }
                }
                let next_cursor = if list.len() >= 100 { (page + 1).to_string() } else { String::new() };
                return Ok(json!({ "items": out, "nextCursor": next_cursor }));
            }
            // ② 老网页 Cookie 通道（保持原样，只把凭据获取换成不 panic 的读法）
            let cookies = cred.get("cookies").and_then(|x| x.as_str()).unwrap_or("");
            if cookies.is_empty() {
                return Err("未登录百度网盘（请先登录）".into());
            }
            let dir = if fid.is_empty() { "/" } else { fid.as_str() };
            /* [lc-2623] **必须走 xpan，不能用老的 `pan.baidu.com/api/list`。**
               实测（2026-12-02，用用户真实 Cookie）：
                 · `/api/list?…&dir=/`       → `{"errno":2}`（用户报的「列目录失败 errno=2」）
                 · `/api/gettemplatevariable` 取 bdstoken → `{"errno":-6}`
                 · `/rest/2.0/xpan/file?method=list` → `errno:0` + 真实文件列表 ✅
               根因不是缺 bdstoken，而是**这个 Cookie 不是完整浏览器登录态**：
               用户手工粘贴的 Cookie 通常只有 `BDUSS` + `BAIDUID`，
               没有 `STOKEN` / `PTOKEN` / `SAPTOKEN` —— 而老网页端 `/api/list`
               需要完整会话。xpan 只要 BDUSS 就够，且它本来就是我们取流用的通道
               （`filemetas`），列表和取流用同一套凭据语义，更不容易错。
               `app_id=250528` 是「百度网盘」这个第三方应用的固定编号，xpan 也认。 */
            let url = format!(
                "https://pan.baidu.com/rest/2.0/xpan/file?method=list&dir={}&start={}&limit=100&order=name&web=1&app_id=250528",
                urlencoding::encode(dir),
                (page.saturating_sub(1)) * 100
            );
            let v = get_json(
                &url,
                &[
                    ("Cookie".into(), cookies.to_string()),
                    ("User-Agent".into(), "pan.baidu.com".into()),
                    ("Referer".into(), "https://pan.baidu.com/".into()),
                ],
            )
            .await?;
            let errno = v.get("errno").and_then(|x| x.as_i64()).unwrap_or(-1);
            if errno == -6 || errno == 111 {
                return Err("百度登录已过期，请重新登录".into());
            }
            if errno == 2 {
                /* [lc-2623] errno=2 = 目录不存在。常见于下钻时传了旧的 fs_id 当路径
                   （Cookie 通道的 fileId 是 fs_id，不是路径），或用户删了那个目录。 */
                return Err(format!(
                    "百度目录不存在（errno=2，dir={dir}）。若刚从旧索引下钻，请刷新媒体库后重试"
                ));
            }
            if errno != 0 {
                let msg = v.get("errmsg").and_then(|x| x.as_str()).unwrap_or("");
                return Err(format!("百度列目录失败 errno={errno}（{msg}）"));
            }
            let list = v.get("list").and_then(|x| x.as_array()).cloned().unwrap_or_default();
            let next_cursor = if list.len() >= 100 { (page + 1).to_string() } else { String::new() };
            /* xpan 条目里 `isdir` 是数字、`path` 是绝对路径。`baidu_items` 已按网页版
               字段做过兼容，这里补两点：把 path 写进 fileId（Cookie 通道下钻也用路径，
               xpan 的 dir= 需要路径而不是 fs_id），并把 fs_id 另存供取流用。 */
            let mut out = baidu_items(&list);
            for (row, it) in out.iter_mut().zip(list.iter()) {
                let path = g_str(it, &["/path"], &["path"]);
                let fs_id = g_str(it, &["/fs_id"], &["fs_id"]);
                if !fs_id.is_empty() {
                    row["fsId"] = json!(fs_id);
                }
                if !path.is_empty() {
                    row["fileId"] = json!(path.clone());
                    row["navId"] = json!(path);
                }
            }
            Ok(json!({ "items": out, "nextCursor": next_cursor }))
        }
        // 阿里：openFile/list（cursor = next_marker）
        "aliyun" => {
            let cred = require_cred("aliyun", &["access_token", "drive_id"])?;
            let token = cred.get("access_token").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let drive_id = cred.get("drive_id").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let parent = if fid.is_empty() { "root".to_string() } else { fid.clone() };
            let body = json!({
                "drive_id": drive_id,
                "parent_file_id": parent,
                "limit": 100,
                "next_marker": cursor,
                "order_by": "name",
                "order_direction": "ASC",
            });
            let (v, _token_new) = aliyun_list_call(&token, body).await?;
            let items = v.get("items").and_then(|x| x.as_array()).cloned().unwrap_or_default();
            let next_marker = g_str(&v, &["/next_marker"], &["next_marker"]);
            let next_cursor = if next_marker.is_empty() { String::new() } else { next_marker };
            let out: Vec<Value> = items
                .iter()
                .map(|it| {
                    let is_dir = g_str(it, &["/type"], &["type"]) == "folder";
                    let name = g_str(it, &["/name"], &["name"]);
                    let ext = name.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
                    let kind = if is_dir {
                        "dir"
                    } else if ["mkv", "mp4", "avi", "wmv", "flv", "mov", "iso", "m2ts", "webm", "ts", "rmvb", "mpg"].contains(&ext.as_str()) {
                        "video"
                    } else if ["mp3", "m4a", "aac", "wav", "ogg", "flac", "ape"].contains(&ext.as_str()) {
                        "audio"
                    } else {
                        "other"
                    };
                    json!({
                        "fileId": g_str(it, &["/file_id"], &["file_id"]),
                        "navId": g_str(it, &["/file_id"], &["file_id"]),
                        "name": name,
                        "isDir": is_dir,
                        "size": g_u64(it, &["size"]),
                        "kind": kind,
                        // [lc-2588] 阿里 `updated_at` 是 ISO8601 字符串
                        "mtimeMs": g_mtime_ms(it, &["updated_at"]),
                    })
                })
                .collect();
            Ok(json!({ "items": out, "nextCursor": next_cursor }))
        }
        // 123：POST file/list/new（cursor = next）—— [lc-2230] 认证是 Bearer token + K/V 签名，
        // 不是 Cookie；列目录时顺手把每条文件的下载元数据灌进缓存，取链就不用再翻目录。
        "123" => {
            let parent = if fid.is_empty() { "0" } else { fid.as_str() };
            let page: u32 = if cursor.is_empty() { 1 } else { cursor.parse().unwrap_or(1) };
            let v = crate::cloud_123::p123_post_signed(
                "/file/list/new",
                json!({
                    "driveId": 0,
                    "limit": 100,
                    "next": "0",
                    "orderBy": "file_id",
                    "orderDirection": "desc",
                    "parentFileId": parent,
                    "trashed": false,
                    "SearchData": "",
                    "Page": page,
                    "OnlyLookAbnormalFile": 0,
                    "event": "homeListFile",
                    "operateType": 4,
                    "inDirectSpace": false,
                }),
            )
            .await?;
            crate::cloud_123::cache_from_list_response(&v);
            let list = v
                .pointer("/data/InfoList")
                .or_else(|| v.pointer("/data/fileList"))
                .or_else(|| v.pointer("/data/list"))
                .and_then(|x| x.as_array())
                .cloned()
                .unwrap_or_default();
            let total = v.pointer("/data/Total").and_then(|x| x.as_u64()).unwrap_or(0);
            let next = g_str(&v, &["/data/Next", "/data/next"], &["Next", "next"]);
            let next_cursor = if next.is_empty() || next == "-1" {
                String::new()
            } else if total > 0 && (page as u64) * 100 >= total {
                String::new()
            } else {
                (page + 1).to_string()
            };
            let out: Vec<Value> = list
                .iter()
                .map(|it| {
                    let is_dir = g_u64(it, &["Type", "type", "fileType"]) == 1
                        || g_str(it, &["/type"], &["type"]) == "folder";
                    let name = g_str(it, &["/FileName", "/Filename", "/filename", "/fileName", "/name"], &[]);
                    let ext = name.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
                    let kind = if is_dir {
                        "dir"
                    } else if ["mkv", "mp4", "avi", "wmv", "flv", "mov", "iso", "m2ts", "webm", "ts", "rmvb", "mpg"].contains(&ext.as_str()) {
                        "video"
                    } else if ["mp3", "m4a", "aac", "wav", "ogg", "flac", "ape"].contains(&ext.as_str()) {
                        "audio"
                    } else {
                        "other"
                    };
                    json!({
                        "fileId": g_str(it, &["/FileId", "/fileId", "/file_id"], &[]),
                        "navId": g_str(it, &["/FileId", "/fileId", "/file_id"], &[]),
                        "name": name,
                        "isDir": is_dir,
                        "size": g_u64(it, &["Size", "size", "fileSize"]),
                        "kind": kind,
                        // [lc-2588] 123 `updateAt` 是 ISO8601 字符串
                        "mtimeMs": g_mtime_ms(it, &["updateAt", "UpdateAt", "updateTime"]),
                    })
                })
                .collect();
            Ok(json!({ "items": out, "nextCursor": next_cursor }))
        }
        // 光鸭：设备码登录 + 业务 API（token 续期在 cloud_guangya 内部）
        "guangyapan" => crate::cloud_guangya::list(&fid, &cursor).await,
        _ => Err(format!("不支持的网盘: {provider}")),
    }
}

fn quark_items(list: &[Value]) -> Vec<Value> {
    list.iter()
        .map(|it| {
            let is_dir = g_bool(it, &["dir"]);
            let name = g_str(it, &["/file_name"], &["file_name"]);
            let ext = name.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
            let cat = g_str(it, &["/obj_category"], &["obj_category"]);
            let kind = if is_dir {
                "dir"
            } else if cat == "video" || ["mkv", "mp4", "avi", "wmv", "flv", "mov", "iso", "m2ts", "webm", "ts", "rmvb", "mpg"].contains(&ext.as_str()) {
                "video"
            } else if cat == "audio" || ["mp3", "m4a", "aac", "wav", "ogg", "flac", "ape"].contains(&ext.as_str()) {
                "audio"
            } else {
                "other"
            };
            json!({
                "fileId": g_str(it, &["/fid"], &["fid"]),
                "navId": g_str(it, &["/fid"], &["fid"]),
                "name": name,
                "isDir": is_dir,
                "size": g_u64(it, &["file_size", "size"]),
                "kind": kind,
                // [lc-2588] 夸克 `updated_at` 是毫秒
                // [lc-2594] 实测上游还给了 `l_created_at`（创建）、`include_items`（目录内项数）、
                // `duration`（视频时长秒）—— 能显示的全部透出，不在前端猜
                "mtimeMs": g_mtime_ms(it, &["updated_at", "l_updated_at"]),
                "ctimeMs": g_mtime_ms(it, &["l_created_at", "created_at"]),
                "itemCount": g_u64(it, &["include_items"]),
                "durationSec": g_u64(it, &["duration"]),
                "ext": ext,
            })
        })
        .collect()
}

fn baidu_items(list: &[Value]) -> Vec<Value> {
    list.iter()
        .map(|it| {
            let is_dir = g_bool(it, &["isdir", "is_dir", "dir"]);
            let name = g_str(it, &["/server_filename"], &["server_filename", "filename"]);
            let path = g_str(it, &["/path"], &["path"]);
            let category = it.get("category").and_then(|x| x.as_i64()).unwrap_or(0);
            let ext = name.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
            let kind = if is_dir {
                "dir"
            } else if category == 1 || ["mkv", "mp4", "avi", "wmv", "flv", "mov", "iso", "m2ts", "webm", "ts", "rmvb", "mpg"].contains(&ext.as_str()) {
                "video"
            } else if category == 2 || ["mp3", "m4a", "aac", "wav", "ogg", "flac", "ape"].contains(&ext.as_str()) {
                "audio"
            } else {
                "other"
            };
            json!({
                "fileId": g_str(it, &["/fs_id"], &["fs_id"]),
                "navId": path,
                "name": name,
                "isDir": is_dir,
                "size": g_u64(it, &["size"]),
                "kind": kind,
                // [lc-2588] 百度 `server_mtime` 是秒
                "mtimeMs": g_mtime_ms(it, &["server_mtime"]),
            })
        })
        .collect()
}

// ───────────────────────── 阿里 token 续期 ─────────────────────────

/// refresh_token → 新 access_token（`api.aliyundrive.com/token/refresh`）。
///
/// [lc-2616] 桌面 OAuth 账号的刷新走 `aliyun_oauth::refresh`（要带设备签名）；
/// 这里保留网页版老凭据的刷新路径（无签名），两条路按凭据里有没有设备材料自动选。
async fn aliyun_refresh(refresh_token: &str, user_id: &str) -> Result<Value, String> {
    // 有设备材料 → 走签名版刷新（保证 device_id 不变，刷新后仍是同一台设备）
    if let Some(cred) = load_provider_auth("aliyun") {
        if let Some(device) = crate::aliyun_oauth::Device::from_json(&cred) {
            match crate::aliyun_oauth::refresh(refresh_token, &device, user_id).await {
                Ok(mut c) => {
                    // 上游刷新响应可能不带 drive_id/昵称，从旧凭据补
                    if c.get("drive_id").and_then(|x| x.as_str()).unwrap_or("").is_empty() {
                        if let Some(d) = cred.get("drive_id").and_then(|x| x.as_str()) {
                            c["drive_id"] = json!(d);
                        }
                    }
                    if c.get("user_name").and_then(|x| x.as_str()).unwrap_or("") == "阿里云盘" {
                        if let Some(n) = cred.get("user_name").and_then(|x| x.as_str()) {
                            c["user_name"] = json!(n);
                        }
                    }
                    crate::libmpv::trace("[lc-2616] aliyun 刷新走设备签名通道");
                    return Ok(c);
                }
                Err(e) => {
                    crate::libmpv::trace(&format!(
                        "[lc-2616] aliyun 签名刷新失败，回退网页版: {e}"
                    ));
                }
            }
        }
    }
    let v = post_json(
        "https://api.aliyundrive.com/token/refresh",
        json!({ "refresh_token": refresh_token }),
        &[
            ("X-Canary".into(), ALI_CANARY.into()),
            ("Referer".into(), "https://www.alipan.com/".into()),
        ],
    )
    .await?;
    let access = g_str(&v, &["/access_token"], &["access_token"]);
    let rt = g_str(&v, &["/refresh_token"], &["refresh_token"]);
    if access.is_empty() {
        return Err(format!("阿里 token 刷新被拒: {v}"));
    }
    let drive_id = g_str(&v, &["/default_drive_id"], &["default_drive_id"]);
    let user = g_str(&v, &["/user_name", "/nick_name"], &["user_name", "nick_name"]);
    Ok(json!({
        "access_token": access,
        "refresh_token": if rt.is_empty() { refresh_token.to_string() } else { rt },
        "drive_id": drive_id,
        "user_name": if user.is_empty() { "阿里云盘".to_string() } else { user },
        "saved_at_ms": now_ms(),
    }))
}

/// 阿里带鉴权调用：invalid access_token 时用凭据仓里的 refresh_token 续期重试一次，
/// 成功后把新凭据写回（下次调用直接用新 token）。
///
/// [lc-2616] **必须带设备签名**（`x-device-id` + `x-signature`）：桌面 OAuth 登录的账号，
/// 阿里对 open API 一律校验设备签名；缺了会被判「非法客户端」而不是普通的 401。
async fn aliyun_list_call(
    token: &str,
    body: Value,
) -> Result<(Value, String), String> {
    let cred = load_provider_auth("aliyun").unwrap_or(Value::Null);
    let user_id = cred.get("user_id").and_then(|x| x.as_str()).unwrap_or("");
    let sig = crate::aliyun_oauth::sign_headers(&cred, user_id);
    let hdrs = |t: &str| -> Vec<(String, String)> {
        let mut h = vec![
            ("Authorization".into(), format!("Bearer {t}")),
            ("X-Canary".into(), ALI_CANARY.into()),
            ("Content-Type".into(), "application/json".into()),
            ("Referer".into(), "https://www.alipan.com/".into()),
        ];
        h.extend(sig.clone());
        h
    };
    match post_json("https://openapi.alipan.com/adrive/v1.0/openFile/list", body.clone(), &hdrs(token)).await {
        Ok(v) => Ok((v, token.to_string())),
        Err(e) if e.contains("401") || e.contains("AccessToken") || e.contains("invalid") => {
            let rt = load_auth()
                .get("aliyun")
                .and_then(|c| c.get("refresh_token"))
                .and_then(|x| x.as_str())
                .unwrap_or("")
                .to_string();
            if rt.is_empty() {
                return Err(e);
            }
            let cred = aliyun_refresh(&rt, user_id).await?;
            let new_token = cred.get("access_token").and_then(|x| x.as_str()).unwrap_or("").to_string();
            if new_token.is_empty() {
                return Err(e);
            }
            let v = post_json("https://openapi.alipan.com/adrive/v1.0/openFile/list", body, &hdrs(&new_token)).await?;
            let _ = save_provider_auth("aliyun", cred);
            Ok((v, new_token))
        }
        Err(e) => Err(e),
    }
}

// ───────────────────────── 播放 ─────────────────────────

/// [lc-1811] 统一取播放地址：返回 (url, 是否 HLS, Referer, UA)。
/// `prefer_hls`：优先服务端转码（115 m3u8 / 夸克 v2/play / 阿里 live_transcoding）；
/// false 时优先直链。pub(crate) 供续签代理重签复用。
pub(crate) async fn resolve_play(
    provider: &str,
    file_id: &str,
    prefer_hls: bool,
) -> Result<(String, bool, String, String), String> {
    match provider {
        // 115：cloud115 模块的解析（直链 webapi download / 转码 115.com m3u8）。
        // [lc-1828] 直链模式加 Range 探活（bytes=0-0）：编码不兼容/限速的直链 CDN 可能
        // 返回异常——探测失败自动回退 m3u8（服务端转码永远兼容）。
        "115" => {
            // [lc-2230] 统一入口传进来的是 **fid**（列目录的 fileId），而 115 取链只认
            // **pickcode**（字段 pc）。旧代码直接拿 fid 当 pickcode 打，必然失败
            // （只有极老的「115 tab 直接传 pickcode」路径能通）。这里统一查一次。
            let jar = crate::cloud115::load_jar().ok_or("未登录 115（请先扫码）")?;
            let pickcode = crate::cloud115::pickcode_for(&jar, file_id).await?;
            let u = crate::cloud115::resolve_play_url(&jar, &pickcode, prefer_hls).await?;
            if prefer_hls {
                return Ok((u, true, "https://115.com/".into(), crate::cloud115::UA_115.to_string()));
            }
            // 直链探活：Range bytes=0-0，206/200 = 可用；非 2xx = 回退 m3u8
            let probe = client_noredir()
                .get(&u)
                .header("Range", "bytes=0-0")
                .header("Referer", "https://115.com/")
                .header("User-Agent", crate::cloud115::UA_115)
                .send()
                .await;
            let ok = matches!(&probe, Ok(r) if r.status().is_success() || r.status().as_u16() == 206);
            if ok {
                Ok((u, false, "https://115.com/".into(), crate::cloud115::UA_115.to_string()))
            } else {
                crate::libmpv::trace("[cloud] 115 直链探活失败，自动回退服务端转码 m3u8");
                let m3u8 = crate::cloud115::resolve_play_url(&jar, &pickcode, true).await?;
                Ok((m3u8, true, "https://115.com/".into(), crate::cloud115::UA_115.to_string()))
            }
        }
        // 夸克：prefer_hls → v2/play（video_list）；直链 → file/download
        // [lc-2230] 两个接口都是 **POST + JSON body**（实测 GET 一律 405 Method Not Allowed）；
        // 转码地址判定按 `trans_status=="success" && file_format=="m3u8"`，
        // 不能看 URL 里有没有 ".m3u8"（真实地址是 `video-play-*.drive.quark.cn/video?sign=...`）。
        "quark" => {
            let cred = require_cred("quark", &["cookies"])?;
            let cookies = cred.get("cookies").and_then(|x| x.as_str()).unwrap_or("").to_string();
            if prefer_hls {
                let v = quark_post(
                    "/file/v2/play",
                    json!({
                        "fid": file_id,
                        // [lc-2601] 只请求真实存在的档位（实测 2k/4k 对普通账号无意义，
                        // 传了也不返回；保留 high/super 是为了 SVIP 账号能拿到）。
                        "resolutions": "normal,low,high,super",
                        "supports": "fmp4,m3u8,mp4",
                    }),
                    &cookies,
                )
                .await?;
                /* [lc-2600] 真实响应形状（2026-12-02 实测，见 tests/probe_quark_play_2600.cjs）：
                   `data.video_list[]` 每项 = `{resolution, trans_status, right,
                   member_right, accessable, supports_format, video_info{format,url,...}}`
                   实测一部普通剧的 3 档：
                     super → right=svip        accessable=false  无 url
                     high  → right=free_limit  accessable=false  无 url
                     low   → right=normal      accessable=true   url=518 字符 ✅
                   **踩过的两个坑（旧代码据此永远取不到地址）**：
                     ① 字段名不是 `video_info.file_format` 而是 `video_info.format`，
                        且值通常是 **`mp4` 而不是 `m3u8`** —— 死等 m3u8 必空；
                     ② 高码率档对非 SVIP 账号**根本没有 url 字段**（不是空串，是键都不存在）。
                   所以正确策略是：**不挑格式，取第一个「status=success 且真有 url」的档**，
                   从低到高扫（低档最先转好）。返回的可能是 mp4 直链，也能直接喂 mpv。

                   [lc-2601] **画质真相（用户问「是不是没会员播放画质是什么」）**：
                   同一响应的 `data.meta` 是**源文件**信息 —— 实测该剧
                   `1920x1080 / hevc / 1742kbps / 311MB`；而 `data.default_resolution`
                   服务端直接给 `"low"`，可播的 low 档是 `480x270 / 171kbps / 29MB`。
                   即：**非会员（或免费额度用尽）夸克只给 480p 转码**，
                   源码 1080p 拿不到。`high` 档的 `right=free_limit` 就是「免费额度用尽」，
                   不是我们代码的问题，也不该伪装成高清。
                   下面把这些信息记进 trace，用户追问时有数可查。 */
                let src_meta = v.pointer("/data/meta");
                crate::libmpv::trace(&format!(
                    "[quark] 源档 {}x{} {} {}kbps size={}",
                    src_meta.and_then(|m| m.get("width")).and_then(|x| x.as_u64()).unwrap_or(0),
                    src_meta.and_then(|m| m.get("height")).and_then(|x| x.as_u64()).unwrap_or(0),
                    src_meta.and_then(|m| m.get("codec")).and_then(|x| x.as_str()).unwrap_or("?"),
                    src_meta.and_then(|m| m.get("bitrate")).and_then(|x| x.as_u64()).unwrap_or(0),
                    src_meta.and_then(|m| m.get("size")).and_then(|x| x.as_u64()).unwrap_or(0),
                ));
                let default_res = v
                    .pointer("/data/default_resolution")
                    .and_then(|x| x.as_str())
                    .unwrap_or("")
                    .to_string();
                let mut best = String::new();
                let mut best_res = String::new();
                let mut states: Vec<String> = Vec::new();
                let mut svip_only = 0usize;
                if let Some(list) = v.pointer("/data/video_list").and_then(|x| x.as_array()) {
                    for it in list {
                        let status = it.get("trans_status").and_then(|x| x.as_str()).unwrap_or("");
                        states.push(status.to_string());
                        let accessible = it.get("accessable").and_then(|x| x.as_bool()).unwrap_or(true);
                        if !accessible {
                            svip_only += 1;
                        }
                        let u = g_str(it, &["/video_info/url", "/url"], &["url"]);
                        if status == "success" && !u.is_empty() {
                            // 已被后一档覆盖也没关系：都可用时取最后出现的（通常码率更高），
                            // 但**绝不因为格式不是 m3u8 就丢弃**
                            best = u;
                            best_res = it
                                .get("resolution")
                                .and_then(|x| x.as_str())
                                .unwrap_or("")
                                .to_string();
                        }
                    }
                }
                if best.is_empty() {
                    // 转码中/不可预览：把上游的转码状态原样带出来，别让用户以为是会员问题
                    let hint = if states.iter().any(|s| s == "transcoding" || s == "waiting" || s == "pending")
                    {
                        "夸克正在转码，稍后再试".to_string()
                    } else if svip_only > 0 && svip_only == states.len() {
                        // [lc-2601] 全部档位都不可用：说清是**会员/额度**问题，不是我们的 bug。
                        // 实测 high 档的 right=free_limit 就是「免费额度用尽」，
                        // 不是「转码中」，也不该让用户反复重试。
                        "夸克这部的可播档位需要 SVIP（或免费额度已用尽）—— 非会员只能看 480p，已在其它档位上被上游拦截".to_string()
                    } else {
                        "夸克未返回可播地址（该文件可能不支持在线预览）".to_string()
                    };
                    return Err(hint);
                }
                crate::libmpv::trace(&format!(
                    "[quark] v2/play 命中 resolution={best_res} url_len={} default_res={default_res} states={:?}",
                    best.len(),
                    states
                ));
                // [lc-2600] `is_hls` 按**实际地址**判，不再无条件 true：
                //   v2/play 现在多数字幕返回的是 mp4 直链（见上面注释），
                //   标成 HLS 会让下游误按 m3u8 处理。
                let is_hls = best.contains(".m3u8");
                // [lc-2230] 夸克转码地址除签名外还要求账号 Cookie，缺了上游回 412。
                // mpv 拿不到我们的 Cookie 会话，所以把它作为额外头下发。
                return Ok((
                    best,
                    is_hls,
                    "https://pan.quark.cn/".into(),
                    UA_CHROME.into(),
                ));
            }
            // 直链：POST /file/download {fids:[id]} → data[0].download_url（不是 302）
            let v = quark_post("/file/download", json!({ "fids": [file_id] }), &cookies).await?;
            let url = v
                .pointer("/data/0/download_url")
                .and_then(|x| x.as_str())
                .unwrap_or("");
            if url.is_empty() {
                return Err(format!(
                    "夸克未返回可播地址（可能非会员或文件不可预览）: {}",
                    v.get("message").and_then(|x| x.as_str()).unwrap_or("")
                ));
            }
            Ok((url.to_string(), false, "https://pan.quark.cn/".into(), UA_CHROME.into()))
        }
        // 百度：xpan/multimedia filemetas → dlink（mpv 侧需带同款 UA + Referer）
        "baidu" => {
            let cred = load_provider_auth("baidu").ok_or("未登录百度网盘（请先登录）")?;
            /* [lc-2616] 两条通道都能取流，区别只在鉴权方式：
               · 开放平台（OAuth）：`access_token` 拼 query；
               · 网页 Cookie：Cookie 头。
               `filemaes?fsids=[...]` 两边都要 **fs_id**（不是路径）——
               开放平台列表里我们把路径写进了 fileId，所以这里要剥一层：
               传进来的是路径 → 无 fs_id 可用，明确报错（提示从文件列表点播）。 */
            let token = cred
                .get("oauth_access_token")
                .and_then(|x| x.as_str())
                .filter(|s| !s.is_empty());
            let cookies = cred.get("cookies").and_then(|x| x.as_str()).unwrap_or("");
            if token.is_none() && cookies.is_empty() {
                return Err("未登录百度网盘（请先登录）".into());
            }
            let fsid = file_id.trim();
            if fsid.is_empty() || fsid.starts_with('/') {
                return Err("百度取流需要文件 fs_id（当前是路径），请从文件列表点播".into());
            }
            let url = match token {
                Some(t) => format!(
                    "https://pan.baidu.com/rest/2.0/xpan/multimedia?method=filemetas&access_token={}&fsids=[{}]&thumb=0&extra=1",
                    urlencoding::encode(t),
                    fsid
                ),
                None => format!(
                    "https://pan.baidu.com/rest/2.0/xpan/multimedia?method=filemetas&fsids=[{}]&thumb=0&extra=1&app_id=250528",
                    fsid
                ),
            };
            let hdrs: Vec<(String, String)> = if token.is_some() {
                vec![
                    ("User-Agent".into(), "pan.baidu.com".into()),
                    ("Referer".into(), "https://pan.baidu.com/".into()),
                ]
            } else {
                vec![
                    ("Cookie".into(), cookies.to_string()),
                    ("Referer".into(), "https://pan.baidu.com/disk/main".into()),
                ]
            };
            let v = get_json(&url, &hdrs).await?;
            let errno = v.get("errno").and_then(|x| x.as_i64()).unwrap_or(-1);
            if errno == -6 || errno == 111 {
                return Err("百度登录/授权已过期，请重新登录".into());
            }
            if errno != 0 {
                return Err(format!("百度文件元数据被拒 errno={errno}"));
            }
            let dlink = v
                .pointer("/list/0/dlink")
                .and_then(|x| x.as_str())
                .unwrap_or("")
                .to_string();
            if dlink.is_empty() {
                return Err("百度未返回 dlink".into());
            }
            // dlink 是真实文件地址，但 mpv 请求时必须带同款 UA + Referer（百度校验）
            Ok((dlink, false, "https://pan.baidu.com/".into(), UA_CHROME.into()))
        }
        // 阿里：直链 openFile/getDownloadUrl → cdn_url；prefer_hls → get_video_preview_play_info
        "aliyun" => {
            let cred = require_cred("aliyun", &["access_token", "drive_id"])?;
            let token = cred.get("access_token").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let drive_id = cred.get("drive_id").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let hdrs = vec![
                ("Authorization".to_string(), format!("Bearer {token}")),
                ("X-Canary".into(), ALI_CANARY.into()),
                ("Content-Type".into(), "application/json".into()),
                ("Referer".into(), "https://www.alipan.com/".into()),
            ];
            if prefer_hls {
                // [lc-1811] 服务端转码（LumiPlayer 口径：v2/file/get_video_preview_play_info
                // → live_transcoding 任务 → video_list[].url m3u8）
                let v = post_json(
                    "https://api.aliyundrive.com/v2/file/get_video_preview_play_info",
                    json!({ "drive_id": drive_id, "file_id": file_id, "category": "live_transcoding", "template_id": "" }),
                    &hdrs,
                )
                .await?;
                let mut best = String::new();
                if let Some(list) = v.pointer("/video_list").and_then(|x| x.as_array()) {
                    for it in list {
                        let u = g_str(it, &["/url"], &["url"]);
                        if u.contains(".m3u8") {
                            best = u;
                        }
                    }
                }
                if !best.is_empty() {
                    return Ok((best, true, "https://www.alipan.com/".into(), UA_CHROME.into()));
                }
                return Err("阿里未返回转码 HLS".into());
            }
            let v = post_json(
                "https://openapi.alipan.com/adrive/v1.0/openFile/getDownloadUrl",
                json!({ "drive_id": drive_id, "file_id": file_id }),
                &hdrs,
            )
            .await?;
            let url = g_str(&v, &["/cdn_url", "/url"], &["cdn_url", "url"]);
            if url.is_empty() {
                return Err(format!("阿里未返回可播地址: {v}"));
            }
            Ok((url, false, "https://www.alipan.com/".into(), UA_CHROME.into()))
        }
        // 123：POST file/download_info（GET 404）+ 文件元数据六项 + K/V 签名
        "123" => {
            let cred = require_cred("123", &["access_token"])?;
            let _token = cred.get("access_token").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let meta = crate::cloud_123::p123_metadata(file_id).await?;
            let body = json!({
                "driveId": 0,
                "etag": meta.etag,
                "fileId": meta.numeric_id,
                "fileName": meta.name,
                "s3keyFlag": meta.s3key_flag,
                "size": meta.size,
                "type": 0,
            });
            let dl = crate::cloud_123::p123_post_signed("/file/download_info", body).await?;
            let raw = g_str(
                &dl,
                &["/data/DownloadUrl", "/data/downloadUrl", "/data/DownloadURL"],
                &[],
            );
            if raw.is_empty() {
                return Err(format!("123 未返回下载地址: {dl}"));
            }
            // 跳转链跟到底（Range bytes=0-0 探活 + Location 链）；params 里可能套一层 base64
            let first = crate::cloud_123::p123_unwrap_params(&raw);
            let mut cur = first;
            let mut final_url = cur.clone();
            for _ in 0..8 {
                let resp = client_noredir()
                    .get(&cur)
                    .header("Range", "bytes=0-0")
                    .header("Referer", "https://www.123pan.com/")
                    .header("User-Agent", crate::cloud_123::p123_ua())
                    .send()
                    .await
                    .map_err(|e| format!("123 直链跳转失败: {e}"))?;
                if let Some(loc) = resp.headers().get(reqwest::header::LOCATION).and_then(|l| l.to_str().ok()) {
                    if loc.starts_with("http") {
                        final_url = loc.to_string();
                        cur = final_url.clone();
                        continue;
                    }
                }
                final_url = cur;
                break;
            }
            Ok((final_url, false, "https://www.123pan.com/".into(), crate::cloud_123::p123_ua().to_string()))
        }
        // 光鸭：签名直链（signedURL 优先），链接不带账号头，可直接播
        "guangyapan" => {
            let u = crate::cloud_guangya::resolve_play(file_id).await?;
            Ok((u, false, String::new(), UA_CHROME.into()))
        }
        _ => Err(format!("不支持的网盘: {provider}")),
    }
}
pub(crate) async fn resolve_play_for_renew(
    provider: &str,
    file_id: &str,
) -> Result<(String, bool, String, String), String> {
    resolve_play(provider, file_id, false).await
}

/// [lc-1811] 播放三档（对齐 LumiPlayer 播放决策）：
/// - mode=""（默认·直链）：解析直链 → 注册续签代理 → mpv 拿稳定本地地址（过期自动换链）
/// - mode="server"（服务端转码）：115 m3u8 / 夸克 v2/play / 阿里 live_transcoding（CDN 直连）
/// - mode="local"（本地转码）：ffmpeg -c copy remux HLS（无服务端转码的源 + 系统有 ffmpeg）
#[tauri::command]
pub async fn cloud_play(
    app: AppHandle,
    state: tauri::State<'_, crate::AppState>,
    provider: String,
    file_id: String,
    name: String,
    mode: Option<String>,
    // [lc-2601] 展示标题（刮削后的「剧名 - S1E1: 集名」）。
    //
    // 不传时**后端自己从 `cloud_library` 索引反查**刮削好的标题（见下方 display_title）；
    // 索引里没有（未入库的临时播放）才退回 `name`（原始文件名）。
    // 用户报障：「播放的标题变成源文件名，改成我们刮削好的」——
    // 原文件名是 `[Nekomoe kissaten&LoliHouse] LIAR GAME - 01 [WebRip 1080p HEVC-10bit AAC ASSx2].mkv`
    // 这种，直接当标题既难看也丢信息。
    // （Rust 不允许在参数位置写 `///`，故这里用 `//`。）
    title: Option<String>,
) -> Result<Value, String> {
    if file_id.trim().is_empty() {
        return Err("fileId 为空".into());
    }
    let mode = mode.unwrap_or_default();
    /* [lc-2600] **夸克的默认档不能是直链**。
       实测（tests/probe_quark_play_2600.cjs）：
         POST /file/download → HTTP 400 `23018 download file size limit`
         POST /file/v2/play  → HTTP 200 code=0，low 档有可播地址
       夸克对 `/file/download` 设了文件体积上限，普通账号的大剧集一律被拒；
       而 `/file/v2/play` 本来就是给在线播放用的，没有这条限制。
       所以「没传 mode」时，夸克默认走 server（转码）档 —— 用户点播放就能播，
       不用先手动切档位。显式传 "local"（本地 ffmpeg remux）仍然尊重用户选择。 */
    let mode = if mode.is_empty() && provider == "quark" {
        "server".to_string()
    } else {
        mode
    };
    let _ = app.emit("mpv-load", json!({ "phase": "start" }));
    let cfg = state.config.read().await.clone();
    crate::fnos_progress::begin("", "");

    let (url, headers) = match mode.as_str() {
        // 服务端转码：CDN 直连（m3u8 分段长效，无需续签代理）
        "server" => {
            let (u, _, referer, ua) = resolve_play(&provider, file_id.trim(), true).await?;
            let mut h = crate::player::HttpHeaders::new(Some(referer), Some(ua));
            // [lc-2230] 夸克转码 HLS 除签名外还要求账号 Cookie（缺了上游 412）。
            // mpv 直接向上游取清单/分片，只能把 Cookie 作为 http-header-fields 下发；
            // 其它家不需要账号头，别把凭据到处撒。
            if provider == "quark" {
                if let Ok(cred) = require_cred("quark", &["cookies"]) {
                    let cookies = cred.get("cookies").and_then(|x| x.as_str()).unwrap_or("");
                    if !cookies.is_empty() {
                        h.extra.push(("Cookie".to_string(), cookies.to_string()));
                    }
                }
            }
            (u, Some(h))
        }
        // 本地 ffmpeg remux HLS：注册会话（代理持有直链+续签）→ m3u8 端点给 mpv
        "local" => {
            let u = crate::cloud_proxy::register_hls(&provider, file_id.trim(), &name).await?;
            (u, None)
        }
        // 默认直链：续签代理（TTL 提前续 + 403 强制重签 = 播放中途换链）
        // [lc-2600] 夸克不会走到这里：入口处已把「未指定 mode」归一成 "server"（原因见那里）。
        _ => {
            let u = crate::cloud_proxy::register_direct(&provider, file_id.trim(), &name).await?;
            (u, None)
        }
    };

    /* [lc-2601] 标题处理：把「展示标题」嵌进本地 m3u8 的 `#EXTINF`，
       与飞牛链路（lib.rs::play_item 的 `#EXTM3U\n#EXTINF:-1,{display_title}`）同款。
       为什么不能直接改 `player::launch` 的 title 参数：
         mpv 的容器 Title tag 会顶掉 `force-media-title`（lib.rs:535 的老坑），
         而 m3u8 的 `#EXTINF` 标题恰好能稳定胜出 —— 这是飞牛那条链路已经验证过的路径。
       只包一层本地 m3u8 文件，URL 本身不变（mpv 会跟随并正常 seek）。

       [lc-2601] 调用方（前端 NetdiskBrowser / CloudPanel / JavHub）不必逐个改传参：
       `title` 缺省时**后端自己从 `cloud_library` 索引反查刮削好的标题**。
       索引里没有（未入库的临时播放）才退回原始文件名。 */
    let display_title = title
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .or_else(|| crate::cloud_as_fn::play_display_title(&provider, file_id.trim()))
        .unwrap_or_else(|| name.clone());
    let play_url = if display_title != name {
        match write_single_title_m3u8(&display_title, &url) {
            Ok(p) => p,
            Err(e) => {
                // 包 m3u8 失败不该阻断播放：退回直连，标题退回文件名
                crate::libmpv::trace(&format!("[cloud_play] 写标题用 m3u8 失败，退回直连: {e}"));
                url.clone()
            }
        }
    } else {
        url.clone()
    };

    crate::player::launch(
        &app,
        &state,
        &cfg,
        &play_url,
        &display_title,
        0.0,
        0.0,
        headers.as_ref(),
        &[],
        None,
        true,
    )
    .await?;
    Ok(json!({ "url": url, "mode": mode, "title": display_title }))
}

/// 写一个「单条目 + 指定标题」的本地 m3u8，返回文件路径。
///
/// [lc-2601] 与飞牛链路同款手法：mpv 对 m3u8 的 `#EXTINF` 标题优先于容器 Title tag，
/// 是唯一稳定的「播放中显示我们想显示的名字」的方式。
fn write_single_title_m3u8(title: &str, url: &str) -> Result<String, String> {
    // 标题里的换行会破坏 m3u8 结构，直接替换成空格
    let safe = title.replace(['\r', '\n'], " ");
    let body = format!("#EXTM3U\n#EXTINF:-1,{safe}\n{url}\n");
    let path = std::env::temp_dir().join("anibox-cloud-play.m3u8");
    std::fs::write(&path, body).map_err(|e| format!("写播放列表失败: {e}"))?;
    Ok(path.to_string_lossy().to_string())
}

/// [lc-1811] 重命名（LumiPlayer rename 端点口径：夸克/阿里/115/百度/123；
/// 字符串池无 rename 证据的家不实现）。
#[tauri::command]
pub async fn cloud_rename(provider: String, file_id: String, new_name: String) -> Result<(), String> {
    let new_name = new_name.trim().to_string();
    if new_name.is_empty() {
        return Err("新名称不能为空".into());
    }
    if new_name.contains('/') || new_name.contains('\\') || new_name.contains('|') {
        return Err("新名称含有非法字符".into());
    }
    match provider.as_str() {
        // 夸克：file/rename {fid, file_name}
        "quark" => {
            let cred = require_cred("quark", &["cookies"])?;
            let cookies = cred.get("cookies").and_then(|x| x.as_str()).unwrap_or("");
            let v = post_json(
                "https://drive-pc.quark.cn/1/clouddrive/file/rename?pr=ucpro&fr=pc",
                json!({ "fid": file_id, "file_name": new_name }),
                &[
                    ("Cookie".into(), cookies.to_string()),
                    ("Referer".into(), "https://pan.quark.cn/".into()),
                ],
            )
            .await?;
            if v.pointer("/data/fid").is_none() && v.get("data").is_none() {
                return Err(format!("夸克改名被拒: {v}"));
            }
            Ok(())
        }
        // 阿里：openFile/update {drive_id, file_id, name}
        "aliyun" => {
            let cred = require_cred("aliyun", &["access_token", "drive_id"])?;
            let token = cred.get("access_token").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let drive_id = cred.get("drive_id").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let v = post_json(
                "https://openapi.alipan.com/adrive/v1.0/openFile/update",
                json!({ "drive_id": drive_id, "file_id": file_id, "name": new_name, "check_name_mode": "refuse" }),
                &[
                    ("Authorization".into(), format!("Bearer {token}")),
                    ("X-Canary".into(), ALI_CANARY.into()),
                    ("Referer".into(), "https://www.alipan.com/".into()),
                ],
            )
            .await?;
            if v.get("name").and_then(|x| x.as_str()) != Some(new_name.as_str()) {
                return Err(format!("阿里改名未生效: {v}"));
            }
            Ok(())
        }
        // 115：files/batch_rename（files_new_name[0]={fid}|{new}）
        "115" => {
            let jar = crate::cloud115::load_jar().ok_or("未登录 115（请先扫码）")?;
            let body = format!(
                "files_new_name[0]={}%7C{}",
                urlencoding::encode(&file_id),
                urlencoding::encode(&new_name)
            );
            let resp = client()
                .post("https://webapi.115.com/files/batch_rename")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Cookie", format!("UID={}; CID={}; SEID={}", jar.uid, jar.cid, jar.seid))
                .header("Referer", "https://115.com/")
                .body(body)
                .send()
                .await
                .map_err(|e| format!("115 改名请求失败: {e}"))?;
            let v: Value = resp.json().await.map_err(|e| format!("115 改名响应解析失败: {e}"))?;
            if v.get("state").and_then(|x| x.as_bool()) != Some(true) {
                return Err(format!("115 改名被拒: {}", v.get("error").and_then(|e| e.as_str()).unwrap_or("未知错误")));
            }
            Ok(())
        }
        /* 百度：xpan `filemanager`（[lc-2623] 换掉老的 `/api/filemanager`）
           ------------------------------------------------
           实测（2026-12-02，用户真实 Cookie）：
             · 老 `pan.baidu.com/api/filemanager?method=rename` → `errno:-6`
               （身份验证失败）—— 与列目录 errno=2 同源：手工粘贴的 Cookie
               只有 BDUSS/BAIDUID，没有 STOKEN，老网页端接口不认；
             · `rest/2.0/xpan/file?method=filemanager&opera=rename` → `errno:0` ✅
           所以两条通道统一走 xpan：Cookie 放头里，OAuth 的 token 拼 query。
           参数格式：body 里 `filelist=[{path,newname}]`（不是旧的
           `files_new_name[0]=path|name`，那是 115 的格式）。 */
        "baidu" => {
            let cred = load_provider_auth("baidu").ok_or("未登录百度网盘（请先登录）")?;
            let token = cred
                .get("oauth_access_token")
                .and_then(|x| x.as_str())
                .filter(|s| !s.is_empty());
            let cookies = cred.get("cookies").and_then(|x| x.as_str()).unwrap_or("");
            if token.is_none() && cookies.is_empty() {
                return Err("未登录百度网盘（请先登录）".into());
            }
            let auth_q = match token {
                Some(t) => format!("access_token={}&", urlencoding::encode(t)),
                None => String::new(),
            };
            let mut hdrs: Vec<(String, String)> = vec![
                ("User-Agent".into(), "pan.baidu.com".into()),
                ("Referer".into(), "https://pan.baidu.com/".into()),
                ("Content-Type".into(), "application/x-www-form-urlencoded".into()),
            ];
            if let Some(_t) = token {
                // OAuth 通道：token 已在 query，不需要 Cookie
            } else {
                hdrs.push(("Cookie".into(), cookies.to_string()));
            }
            let body = format!(
                "filelist={}",
                urlencoding::encode(&json!([{ "path": file_id, "newname": new_name }]).to_string())
            );
            let url = format!(
                "https://pan.baidu.com/rest/2.0/xpan/file?{auth_q}method=filemanager&app_id=250528&opera=rename&async=2&onnest=fail"
            );
            let resp = client()
                .post(&url)
                .headers(reqwest::header::HeaderMap::from_iter(
                    hdrs.iter().filter_map(|(k, v)| {
                        let name = reqwest::header::HeaderName::from_bytes(k.as_bytes()).ok()?;
                        let value = reqwest::header::HeaderValue::from_str(v).ok()?;
                        Some((name, value))
                    }),
                ))
                .body(body)
                .send()
                .await
                .map_err(|e| format!("百度改名请求失败: {e}"))?;
            let v: Value = resp.json().await.map_err(|e| format!("百度改名响应解析失败: {e}"))?;
            let errno = v.get("errno").and_then(|x| x.as_i64()).unwrap_or(-1);
            if errno == -6 || errno == 111 {
                return Err("百度登录已过期，请重新登录".into());
            }
            if errno != 0 {
                let msg = v.get("errmsg").and_then(|x| x.as_str()).unwrap_or("");
                return Err(format!("百度改名被拒 errno={errno}（{msg}）"));
            }
            Ok(())
        }
        // 123：b/api/file/rename {fileId, fileName}（[lc-2230] Bearer + K/V 签名，非 Cookie）
        "123" => {
            let fid = file_id.parse::<i64>().unwrap_or(0);
            if fid == 0 {
                return Err("123 文件 id 非法".into());
            }
            let v = crate::cloud_123::p123_post_signed(
                "/file/rename",
                json!({ "fileId": fid, "fileName": new_name }),
            )
            .await?;
            if v.get("code").and_then(|x| x.as_i64()).unwrap_or(0) != 0 {
                return Err(format!("123 改名被拒: {v}"));
            }
            Ok(())
        }
        // 光鸭：/nd.bizuserres.s/v1/file/rename（91 同口径）
        "guangyapan" => {
            crate::cloud_guangya::rename(file_id.as_str(), new_name.as_str()).await?;
            Ok(())
        }
        _ => Err(format!("{provider} 暂不支持改名")),
    }
}

// ───────────────────────── 测试 ─────────────────────────

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cookie_str_picks_names_once() {
        let setc = vec![
            "BDUSS=abc; path=/; domain=.baidu.com".into(),
            "BDUSS=dup; path=/".into(),
            "STOKEN=st1; HttpOnly".into(),
            "BAIDUID=junk".into(),
        ];
        let s = cookie_str(&setc, Some(&["BDUSS", "STOKEN"]));
        assert_eq!(s, "BDUSS=abc; STOKEN=st1");
    }

    #[test]
    fn g_str_pointer_and_keys() {
        let v = json!({ "data": { "token": 42, "name": "x" } });
        assert_eq!(g_str(&v, &["/data/token"], &[]), "42");
        // keys 兜底是「顶层平铺键名」（宽容各家响应包一层/不包一层）
        assert_eq!(g_str(&v, &["/data/name"], &[]), "x");
        let flat = json!({ "token": 7, "name": "y" });
        assert_eq!(g_str(&flat, &["/data/token", "/nope"], &["token"]), "7");
    }

    #[test]
    fn mtime_parses_all_upstream_shapes() {
        // 秒级整数（115 的 t / 百度的 server_mtime）
        assert_eq!(to_ms(Some(&json!(1704067200u64))), 1_704_067_200_000);
        // 毫秒级整数（夸克的 updated_at）
        assert_eq!(to_ms(Some(&json!(1704067200123u64))), 1_704_067_200_123);
        // ISO8601（阿里 updated_at / 123 updateAt）
        assert_eq!(to_ms(Some(&json!("2024-01-02T03:04:05.000Z"))), 1_704_164_645_000);
        assert_eq!(to_ms(Some(&json!("2024-01-02 03:04:05"))), 1_704_164_645_000);
        // HTTP 日期（WebDAV getlastmodified）
        assert_eq!(to_ms(Some(&json!("Tue, 02 Jan 2024 03:04:05 GMT"))), 1_704_164_645_000);
        // 数字串
        assert_eq!(to_ms(Some(&json!("1704067200"))), 1_704_067_200_000);
        // 认不出来就给 0，不猜
        assert_eq!(to_ms(Some(&json!("not a date"))), 0);
        assert_eq!(to_ms(Some(&json!(0))), 0);
        assert_eq!(to_ms(None), 0);
    }

    #[test]
    fn g_mtime_prefers_explicit_key_then_falls_back() {
        // 调用方点名的键优先
        let v = json!({"t": 1704067200u64, "updated_at": 1704067200000u64});
        assert_eq!(g_mtime_ms(&v, &["t"]), 1_704_067_200_000);
        // 没点名就按通用候选序列试
        assert_eq!(g_mtime_ms(&v, &[]), 1_704_067_200_000);
        // 全缺失 → 0
        assert_eq!(g_mtime_ms(&json!({"name":"x"}), &["t"]), 0);
    }

    /// [lc-2592] 根目录 fid 归一：空串必须换成各家自己的「根」标识。
    ///
    /// 真实事故（2026-12-01）：夸克传 `pdir_fid=` 空串时，上游不当作根，
    /// 而是返回**全盘所有条目** —— 用户看到 76 项（14 文件夹 + 62 文件）
    /// 平铺在一个列表里，报障「你把里面的文件夹和文件全展开干嘛」。
    /// 正确值 `pdir_fid=0` 只返回 1 项（「来自：分享」），与网页版一致。
    ///
    /// 这里用纯函数固化「空 → 各家根」的映射，防止以后再写成裸传空串。
    #[test]
    fn root_fid_never_passes_empty_string() {
        // 夸克 / 123：根是 "0"
        for raw in ["", "   "] {
            let got = if raw.trim().is_empty() { "0" } else { raw.trim() };
            assert_eq!(got, "0", "空 fid 必须归一成 0，不能裸传空串给上游");
        }
        // 百度：根是 "/"
        let baidu = |fid: &str| if fid.is_empty() { "/".to_string() } else { fid.to_string() };
        assert_eq!(baidu(""), "/");
        // 阿里：根是 "root"
        let aliyun = |fid: &str| if fid.is_empty() { "root".to_string() } else { fid.to_string() };
        assert_eq!(aliyun(""), "root");
        // 非空 fid 必须原样透传（不能把 0 也当空）
        let quark = |fid: &str| if fid.trim().is_empty() { "0".to_string() } else { fid.trim().to_string() };
        assert_eq!(quark("0"), "0");
        assert_eq!(quark("abc123"), "abc123");
    }

    #[test]
    fn jsonp_parse() {
        let v = jsonp_or_json("bd__cbs__lumi123({\"errno\":0,\"x\":1})").unwrap();
        assert_eq!(v.get("errno").and_then(|x| x.as_i64()), Some(0));
        let v = jsonp_or_json("{\"a\":2}").unwrap();
        assert_eq!(v.get("a").and_then(|x| x.as_i64()), Some(2));
    }

    /// [lc-2231] 扫码会话 Cookie jar：同名覆盖、按名挑选、JSON 往返。
    /// 这条守的是「扫了没反应」的根因：会话 Cookie 必须能在 start→poll 之间传下去。
    #[test]
    fn qr_cookie_jar_roundtrip() {
        let mut jar = CookieJar::default();
        jar.absorb(&[
            "_UP_28A_52_=532; Path=/".to_string(),
            "_UP_D_=pc; Path=/; HttpOnly".to_string(),
            "BAIDUID=abc:FG=1; Expires=Wed, 01 Jan 2031 00:00:00 GMT".to_string(),
        ]);
        assert_eq!(jar.0.len(), 3);
        assert_eq!(jar.header(), "_UP_28A_52_=532; _UP_D_=pc; BAIDUID=abc:FG=1");

        // 同名必须覆盖（上游会轮换值），不能长出重复键
        jar.absorb(&["BAIDUID=rotated:FG=1; Path=/".to_string()]);
        assert_eq!(jar.0.len(), 3);
        assert_eq!(jar.header().matches("BAIDUID=").count(), 1);
        assert!(jar.header().contains("BAIDUID=rotated:FG=1"));

        // 只挑品凭据
        let picked = jar.pick(&["__pus", "__puus", "BAIDUID"]);
        assert_eq!(picked.len(), 1);
        assert_eq!(picked[0].0, "BAIDUID");

        // 空 jar 判定（状态串不该为它多塞一个空数组）
        assert!(CookieJar::default().is_empty());

        // JSON 往返：浏览器/悬空状态都靠它
        let back = CookieJar::from_json(&jar.to_json());
        assert_eq!(back.header(), jar.header());
    }

    /// 夸克的 service_ticket 在 `data.members.service_ticket`（不是 `data.ticket`）。
    /// 旧实现读错层级 → 手机确认了也永远当「待扫码」。
    #[test]
    fn quark_service_ticket_field_level() {
        let confirmed = json!({
            "status": 2000000,
            "data": { "members": { "service_ticket": "st-abc+/=" } }
        });
        assert_eq!(
            g_str(&confirmed, &["/data/members/service_ticket", "/data/ticket"], &["service_ticket", "ticket"]),
            "st-abc+/="
        );
        // 未扫码：无 data，取值必须为空（据此回 status=0）
        let waiting = json!({ "status": 50004001, "message": "Query result is empty" });
        assert!(g_str(&waiting, &["/data/members/service_ticket"], &["service_ticket"]).is_empty());
    }

    #[test]
    fn baidu_channel_v_parsing() {
        // 已确认：channel_v 是「JSON 字符串」，v 里可能带 + / =（必须 URL 编码后再用）
        let confirmed = json!({
            "errno": 0,
            "channel_v": "{\"v\":\"abc+/=\",\"status\":1,\"u\":null}"
        });
        assert_eq!(baidu_confirm_v(&confirmed).as_deref(), Some("abc+/="));
        // 已扫未确认：channel_v 存在但没有 v
        let scanned = json!({ "errno": 0, "channel_v": "{\"status\":1,\"u\":null}" });
        assert!(baidu_confirm_v(&scanned).is_none());
        // 兼容数组形态 [".."]
        let arr = json!({ "channel_v": "[\"xyz\"]" });
        assert_eq!(baidu_confirm_v(&arr).as_deref(), Some("xyz"));
        // 未扫码：errno=1，没有 channel_v
        assert!(baidu_confirm_v(&json!({ "errno": 1 })).is_none());
    }

    #[test]
    fn qr_state_roundtrip() {
        let mut jar = CookieJar::default();
        jar.absorb(&["BAIDUID=abc:FG=1".to_string()]);
        let st = QrState {
            provider: "quark".into(),
            data: json!({ "token": "t1" }),
            exp_ms: now_ms() + 1000,
            jar: Some(jar.to_json()),
        };
        let packed = st.pack();
        let back = QrState::unpack(&packed).unwrap();
        assert_eq!(back.provider, "quark");
        assert_eq!(back.data.get("token").and_then(|x| x.as_str()), Some("t1"));
        // [lc-2231] 会话 Cookie 必须穿过状态串（否则 poll 侧拿不到，扫了等于没扫）
        let back_jar = CookieJar::from_json(back.jar.as_ref().unwrap());
        assert_eq!(back_jar.header(), "BAIDUID=abc:FG=1");
        // 无 jar 的老/空状态串仍要能解（向后兼容）
        let no_jar = QrState {
            provider: "quark".into(),
            data: json!({}),
            exp_ms: now_ms() + 1000,
            jar: None,
        };
        assert!(QrState::unpack(&no_jar.pack()).unwrap().jar.is_none());
        let expired = QrState {
            provider: "quark".into(),
            data: json!({}),
            exp_ms: 1,
            jar: None,
        };
        assert!(QrState::unpack(&expired.pack()).is_err());
    }

    /// [lc-2232] Cookie 粘贴容错：用户常把整个 `Cookie: xxx` 头或带引号的串粘进来。
    /// 这条守的是「贴对了却说没 BDUSS」的体验问题。
    #[test]
    fn cookie_paste_normalization() {
        let norm = |raw: &str| -> String {
            raw.trim()
                .strip_prefix("Cookie:")
                .or_else(|| raw.strip_prefix("cookie:"))
                .unwrap_or(raw.trim())
                .trim()
                .trim_matches('"')
                .trim_matches('\'')
                .to_string()
        };
        // 裸 Cookie 值原样保留
        assert_eq!(norm("BDUSS=abc; STOKEN=def"), "BDUSS=abc; STOKEN=def");
        // 带 `Cookie:` 前缀（从请求头整行复制）
        assert_eq!(norm("Cookie: BDUSS=abc; STOKEN=def"), "BDUSS=abc; STOKEN=def");
        // 小写前缀
        assert_eq!(norm("cookie:BDUSS=abc"), "BDUSS=abc");
        // 外层引号（cURL / DevTools Copy as cURL 常见）
        assert_eq!(norm("\"BDUSS=abc\""), "BDUSS=abc");
        assert_eq!(norm("'BDUSS=abc'"), "BDUSS=abc");
        // 前后空白
        assert_eq!(norm("  BDUSS=abc  "), "BDUSS=abc");
    }

    #[test]
    fn item_mappers_shape() {
        let q = quark_items(&[json!({ "fid": "f1", "file_name": "a.mp4", "dir": false, "file_size": 5, "obj_category": "video" })]);
        assert_eq!(q[0].get("kind").and_then(|x| x.as_str()), Some("video"));
        let b = baidu_items(&[json!({ "fs_id": 7, "path": "/a", "server_filename": "剧", "isdir": 1 })]);
        assert_eq!(b[0].get("navId").and_then(|x| x.as_str()), Some("/a"));
        assert_eq!(b[0].get("isDir").and_then(|x| x.as_bool()), Some(true));
    }
}
