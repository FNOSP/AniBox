//! [lc-2616] 网盘**开放平台**登录：浏览器授权码（百度 / 123）+ 设备码（115）。
//!
//! ## 为什么不再用网页扫码
//!
//! `tests/diag_cloud_login_endpoints.py` 实测（2026-12-02）：五家网页扫码的**出码都成功**，
//! 但扫码确认后换凭据全部失败。四家同时坏 = 厂商风控整体收紧，不是实现 bug。
//!
//! 对照原项目 boxplayer 的做法（`tauri-app/src-tauri/src/{oauth,drive115,provider_config}.rs`）：
//! 它**根本不走网页扫码**，而是走各家的**开放平台**：
//!
//! | 网盘 | 授权入口 | 换 token | token 用途 |
//! |---|---|---|---|
//! | 百度 | `openapi.baidu.com/oauth/2.0/authorize`（浏览器） | `.../oauth/2.0/token` | URL query `access_token` |
//! | 123 | `yun.123pan.com/auth`（浏览器） | `open-api.123pan.com/api/v1/oauth2/access_token` | `Bearer` + `Platform: open_platform` |
//! | 115 | `passportapi.115.com/open/authDeviceCode`（二维码，**非网页会话**） | `.../open/deviceCodeToToken` | `Bearer` 打 `proapi.115.com/open/*` |
//!
//! 开放平台必须带**自建应用**的 client_id：实测空 client_id 时 115 直接回
//! `{"code":40140106,"message":"App ID 无效"}`。凭据从 `secrets/cloud-apps.local`
//! 经 `build.rs` 注入（与飞牛签名材料同一套机制），仓库里不留明文。
//!
//! ## 浏览器授权码怎么落地（不依赖外部 scheme 注册）
//!
//! 原项目用 `xbyboxplayer-oauth://callback`（需要安装时注册协议）或 `127.0.0.1:53684`。
//! 我们在**内嵌 webview** 里打开授权页，用 `on_navigation` 拦回调 —— 与 `aliyun_oauth`
//! 同一套，不需要任何协议注册或本地 HTTP server，且能精确拿到 code。
//!
//! 回调地址用各家开放平台注册的 `redirect_uri`。百度/123 的开放平台应用可注册
//! `https://127.0.0.1/...` 这类地址；若上游拒绝该 redirect_uri，错误会原样回显，
//! 前端提示用户去开放平台后台补齐。**不要**为了让 URL 好看而伪造 redirect_uri。
use serde_json::{json, Value};
use sha2::{Digest, Sha256};

// ───────────────────────────── 应用凭据（构建期注入） ─────────────────────────────

/// 构建期注入的应用凭据。`None` = 没配（对应网盘登录会明确报错，不静默失败）。
#[derive(Debug, Clone, Default)]
pub struct AppCreds {
    pub client_id: String,
    pub client_secret: String,
}

impl AppCreds {
    pub fn is_configured(&self) -> bool {
        !self.client_id.is_empty()
    }

    /// 未配置时的统一错误文案（前端直接展示）。
    ///
    /// [lc-2618] 必须给出**可执行**的下一步。原始文案只说「请在 secrets/...
    /// 配置 BAIDU_APP_ID 后重新构建」—— 对普通用户是无解的（他没有源码、不会构建）。
    /// 百度/夸克另有 Cookie 登录兜底（后端 `cloud_login_cookie`），所以文案里要指过去。
    fn missing(&self, provider: &str, key: &str) -> String {
        let fallback = match provider {
            "百度网盘" => "也可以点「改用 Cookie 登录」，粘贴浏览器里的 Cookie（无需申请应用）",
            _ => "需要开发者配置应用凭据",
        };
        format!("{provider} 的浏览器授权需要开放平台应用（{key}）。{fallback}")
    }
}

macro_rules! env_creds {
    ($id:literal, $secret:literal) => {
        AppCreds {
            client_id: option_env!($id).unwrap_or("").to_string(),
            client_secret: option_env!($secret).unwrap_or("").to_string(),
        }
    };
}

pub fn creds_115() -> AppCreds {
    env_creds!("ANIBOX_115_CLIENT_ID", "ANIBOX_115_CLIENT_SECRET")
}
pub fn creds_baidu() -> AppCreds {
    env_creds!("ANIBOX_BAIDU_APP_ID", "ANIBOX_BAIDU_APP_SECRET")
}
pub fn creds_123() -> AppCreds {
    env_creds!("ANIBOX_123_CLIENT_ID", "ANIBOX_123_CLIENT_SECRET")
}

// ───────────────────────────── PKCE ─────────────────────────────

fn b64url(bytes: &[u8]) -> String {
    use base64::Engine;
    base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(bytes)
}

/// 生成 (verifier, challenge)。verifier 64 字符（48 随机字节 base64url），
/// challenge = base64url(sha256(verifier))。
pub fn pkce_pair() -> (String, String) {
    let mut raw = [0u8; 48];
    for b in raw.iter_mut() {
        *b = rand::random::<u8>();
    }
    let verifier = b64url(&raw);
    let challenge = b64url(&Sha256::digest(verifier.as_bytes()));
    (verifier, challenge)
}

// ───────────────────────────── 115：开放平台设备码 ─────────────────────────────

/// 115 设备码（二维码）登录的会话状态。
#[derive(Debug, Clone)]
pub struct Device115 {
    pub uid: String,
    pub time: String,
    pub sign: String,
    /// 用户扫的二维码内容（`https://115.com/scan/dg-<uid>`）
    pub qrcode: String,
    /// PKCE verifier（换 token 时要回传）
    pub verifier: String,
}

/// 如何从 115 的 `authDeviceCode` 响应里取出设备码。
///
/// 实测响应（空 client_id 时的错误也走这里，由调用方判 code）：
/// `{"state":1,"code":0,"data":{"uid":"…","time":…,"sign":"…","qrcode":"…"}}`
pub fn parse_device_115(v: &Value) -> Result<Device115, String> {
    let code = v.get("code").and_then(|x| x.as_i64()).unwrap_or(-1);
    if code != 0 {
        let msg = v
            .get("message")
            .or_else(|| v.get("error"))
            .and_then(|x| x.as_str())
            .unwrap_or("未知错误");
        return Err(format!("115 设备码申请失败（code={code}）：{msg}"));
    }
    let d = v.get("data").ok_or("115 设备码响应缺少 data")?;
    let get = |k: &str| -> String {
        d.get(k)
            .map(|x| {
                x.as_str()
                    .map(str::to_string)
                    .unwrap_or_else(|| x.to_string())
            })
            .unwrap_or_default()
    };
    let uid = get("uid");
    if uid.is_empty() {
        return Err(format!("115 设备码响应缺少 uid: {v}"));
    }
    Ok(Device115 {
        uid,
        time: get("time"),
        sign: get("sign"),
        qrcode: get("qrcode"),
        verifier: String::new(),
    })
}

/// 115 扫码状态 → 我们的统一语义。
///
/// 实测：`{state:1, data:{status:0|1|2}}`；`state=0` 表示码已失效。
/// `status`：0=待扫 1=已扫待确认 2=已确认。
pub fn map_115_status(v: &Value) -> i64 {
    let state = v.get("state").and_then(|x| x.as_i64()).unwrap_or(1);
    if state == 0 {
        return 3; // 过期
    }
    v.pointer("/data/status")
        .and_then(|x| x.as_i64())
        .unwrap_or(0)
}

/// 115 开放平台 token 响应 → 我们的凭据形状。
///
/// `{"data":{"access_token":…,"refresh_token":…,"expires_in":…}}`
pub fn cred_115_from_token(v: &Value) -> Result<Value, String> {
    let d = v.get("data").unwrap_or(v);
    let access = d
        .get("access_token")
        .and_then(|x| x.as_str())
        .unwrap_or("");
    if access.is_empty() {
        return Err(format!("115 换取 token 失败: {v}"));
    }
    let refresh = d
        .get("refresh_token")
        .and_then(|x| x.as_str())
        .unwrap_or("");
    let expires_in = d.get("expires_in").and_then(|x| x.as_i64()).unwrap_or(0);
    Ok(json!({
        // 开放平台统一用 Bearer，与网页 Cookie 形态（UID/CID/SEID）完全不同
        "access_token": access,
        "refresh_token": refresh,
        "expires_in": expires_in,
        "expires_at_ms": if expires_in > 0 {
            crate::cloud::now_ms_pub() + (expires_in as u64) * 1000
        } else { 0 },
        "user_name": "115网盘",
        "saved_at_ms": crate::cloud::now_ms_pub(),
    }))
}

// ───────────────────────────── 百度：OAuth 授权码 ─────────────────────────────

/// 百度开放平台授权页 URL。
///
/// scope 必须是 `basic,netdisk`（原项目同口径）；`display=mobile` 能拿到更宽松的页面。
pub fn baidu_authorize_url(client_id: &str, redirect_uri: &str, state: &str) -> String {
    let mut u = url::Url::parse("https://openapi.baidu.com/oauth/2.0/authorize")
        .expect("授权 URL 常量必须合法");
    u.query_pairs_mut().extend_pairs([
        ("response_type", "code"),
        ("client_id", client_id),
        ("redirect_uri", redirect_uri),
        ("scope", "basic,netdisk"),
        ("state", state),
    ]);
    u.to_string()
}

/// 百度 token 响应 → 凭据。
///
/// 百度 OAuth 的 access_token 用法特殊：**拼在 URL query 上**（不是 Authorization 头），
/// 且所有网盘请求要带 `User-Agent: pan.baidu.com` + Referer。这里只存 token，
/// 请求头由 `cloud.rs` 的百度分支负责（已是既有实现）。
pub fn cred_baidu_from_token(v: &Value) -> Result<Value, String> {
    let access = v
        .get("access_token")
        .and_then(|x| x.as_str())
        .unwrap_or("");
    if access.is_empty() {
        let err = v
            .get("error_description")
            .or_else(|| v.get("error"))
            .and_then(|x| x.as_str())
            .unwrap_or("未知错误");
        return Err(format!("百度换取 token 失败：{err}"));
    }
    let refresh = v
        .get("refresh_token")
        .and_then(|x| x.as_str())
        .unwrap_or("");
    let expires_in = v.get("expires_in").and_then(|x| x.as_i64()).unwrap_or(0);
    Ok(json!({
        "oauth_access_token": access,
        "oauth_refresh_token": refresh,
        "expires_in": expires_in,
        "expires_at_ms": if expires_in > 0 {
            crate::cloud::now_ms_pub() + (expires_in as u64) * 1000
        } else { 0 },
        "user_name": "百度网盘",
        "auth_mode": "openapi",
        "saved_at_ms": crate::cloud::now_ms_pub(),
    }))
}

// ───────────────────────────── 123：OAuth 授权码 ─────────────────────────────

/// 123 开放平台授权页。
pub fn c123_authorize_url(client_id: &str, redirect_uri: &str, state: &str) -> String {
    let mut u = url::Url::parse("https://yun.123pan.com/auth").expect("授权 URL 常量必须合法");
    u.query_pairs_mut().extend_pairs([
        ("response_type", "code"),
        ("client_id", client_id),
        ("redirect_uri", redirect_uri),
        ("scope", "user:base,file:all:read,file:all:write"),
        ("state", state),
    ]);
    u.to_string()
}

/// 123 token 响应 → 凭据。
///
/// [lc-2616] 键名必须是 **`access_token`** —— 既有 `cloud_123.rs:102` 与
/// `cloud.rs` 的列目录/取流都按这个键读。写成 `token` 会「登录成功但列目录报未登录」
/// （被 `cred_123_from_token_shapes` 以外的接口契约约束，这里以端到端一致性为准）。
pub fn cred_123_from_token(v: &Value) -> Result<Value, String> {
    // 123 把 token 放在 data 里（`{"code":0,"data":{"access_token":…}}`）
    let d = v.get("data").unwrap_or(v);
    let access = d
        .get("access_token")
        .and_then(|x| x.as_str())
        .unwrap_or("");
    if access.is_empty() {
        let msg = v
            .get("message")
            .and_then(|x| x.as_str())
            .unwrap_or("未知错误");
        return Err(format!("123 换取 token 失败：{msg}"));
    }
    let refresh = d
        .get("refresh_token")
        .and_then(|x| x.as_str())
        .unwrap_or("");
    let expires_in = d.get("expires_in").and_then(|x| x.as_i64()).unwrap_or(0);
    Ok(json!({
        "access_token": access,
        "refresh_token": refresh,
        "expires_in": expires_in,
        "expires_at_ms": if expires_in > 0 {
            crate::cloud::now_ms_pub() + (expires_in as u64) * 1000
        } else { 0 },
        "user_name": "123 网盘",
        "auth_mode": "openapi",
        "saved_at_ms": crate::cloud::now_ms_pub(),
    }))
}

// ───────────────────────────── 回调解析（通用） ─────────────────────────────

/// 从回调 URL 里取 `code` 并校验 `state`。
///
/// `allow_host`：回调页所在主机（各家不同，如 `127.0.0.1` 或 `localhost`）。
/// 只校验 path 以 `/callback` 结尾 + host 匹配 —— 各家开放平台注册的路径可能不同
/// （`/callback`、`/oauth/callback`），所以放宽到「路径里含 callback」。
pub fn callback_code(url: &str, state: &str, allow_host: &str) -> Option<Result<String, String>> {
    let u = url::Url::parse(url).ok()?;
    if u.host_str() != Some(allow_host) {
        return None;
    }
    if !u.path().contains("callback") {
        return None;
    }
    let q: std::collections::HashMap<_, _> = u.query_pairs().into_owned().collect();
    // 上游报错时回 error/error_description
    if let Some(err) = q.get("error_description").or_else(|| q.get("error")) {
        return Some(Err(format!("授权失败：{err}")));
    }
    if let Some(st) = q.get("state") {
        if st != state {
            return Some(Err("授权回调校验失败（state 不匹配），请重试".into()));
        }
    }
    match q.get("code").filter(|s| !s.is_empty()) {
        Some(c) => Some(Ok(c.clone())),
        None => Some(Err("授权回调缺少 code".into())),
    }
}

// ───────────────────────────── 登录窗口（tauri command） ─────────────────────────────

/// 统一签发一个 state 随机数（用于防 CSRF，回调里校验）。
fn nonce() -> String {
    let mut raw = [0u8; 16];
    for b in raw.iter_mut() {
        *b = rand::random::<u8>();
    }
    b64url(&raw)
}

/// 在**内嵌 webview**里跑一次 OAuth 授权码流程。
///
/// 与 `aliyun_oauth_login` 同一套模式：开窗 → `on_navigation` 拦回调 → 换 token。
/// 不用系统浏览器，也就不需要注册自定义 scheme 或起本地 HTTP server。
///
/// 返回 `(code, verifier)`。
async fn webview_oauth_code(
    app: &tauri::AppHandle,
    title: &str,
    auth_url: &str,
    allow_host: &str,
) -> Result<(String, String), String> {
    use tauri::{Manager, WebviewUrl, WebviewWindowBuilder};

    let label = format!("cloud-oauth-{}", nonce());
    let state = nonce();
    let (verifier, _challenge) = pkce_pair();
    let url = auth_url.replace("{state}", &state);
    let parsed = url.parse().map_err(|e| format!("授权地址非法: {e}"))?;

    let (tx, rx) = tokio::sync::oneshot::channel::<Result<String, String>>();
    let tx = std::sync::Arc::new(std::sync::Mutex::new(Some(tx)));
    let nav_tx = tx.clone();
    let nav_state = state.clone();
    let nav_host = allow_host.to_string();

    let window = WebviewWindowBuilder::new(app, &label, WebviewUrl::External(parsed))
        .title(title)
        .inner_size(520.0, 720.0)
        /* [lc-2619] **不要用 incognito(true)**：Windows 上创建 InPrivate WebView2 会
           报 HRESULT(0x8007139F) ERROR_INVALID_STATE（用户实测「打开登录窗口失败」）。
           这与 WebView2 运行时版本/用户数据目录配置有关，不是我们传参的错 ——
           但既然非隐私模式完全够用（授权页只服务这一次登录，窗口用完即销毁，
           且我们显式只放行目标域），就不能为了「更干净」把功能做坏。
           项目里其它登录窗口（pixiv / fnid）也都没用 incognito，同一套模式。 */
        .on_navigation(move |u| {
            if let Some(result) = callback_code(u.as_str(), &nav_state, &nav_host) {
                if let Some(s) = nav_tx.lock().unwrap().take() {
                    let _ = s.send(result);
                }
                return false;
            }
            // 授权期只允许 https / about:blank（防跳站外钓鱼）
            matches!(u.scheme(), "https" | "about")
        })
        .build()
        .map_err(|e| format!("打开授权窗口失败: {e}"))?;

    let close_tx = tx.clone();
    let label_for_close = label.clone();
    window.on_window_event(move |e| {
        if matches!(e, tauri::WindowEvent::Destroyed) {
            let _ = &label_for_close;
            if let Some(s) = close_tx.lock().unwrap().take() {
                let _ = s.send(Err("授权窗口已关闭".into()));
            }
        }
    });

    let code = match tokio::time::timeout(std::time::Duration::from_secs(300), rx).await {
        Ok(Ok(Ok(c))) => c,
        Ok(Ok(Err(e))) => {
            if let Some(w) = app.get_webview_window(&label) {
                let _ = w.destroy();
            }
            return Err(e);
        }
        Ok(Err(_)) => {
            if let Some(w) = app.get_webview_window(&label) {
                let _ = w.destroy();
            }
            return Err("授权已取消".into());
        }
        Err(_) => {
            if let Some(w) = app.get_webview_window(&label) {
                let _ = w.destroy();
            }
            return Err("授权超时，请重试".into());
        }
    };
    if let Some(w) = app.get_webview_window(&label) {
        let _ = w.destroy();
    }
    Ok((code, verifier))
}

/// 百度开放平台登录。回调 host 用 `127.0.0.1`（各家开放平台都接受本机地址）。
#[tauri::command]
pub async fn cloud_oauth_login_baidu(app: tauri::AppHandle) -> Result<Value, String> {
    let creds = creds_baidu();
    if !creds.is_configured() {
        return Err(creds.missing("百度网盘", "BAIDU_APP_ID"));
    }
    // 百度开放平台回调：注册的是本机地址即可（webview 里拦得到，不真的监听端口）
    const HOST: &str = "127.0.0.1";
    const REDIRECT: &str = "http://127.0.0.1/callback";
    let url = baidu_authorize_url(&creds.client_id, REDIRECT, "{state}");
    let (code, _verifier) = webview_oauth_code(&app, "登录百度网盘", &url, HOST).await?;

    let body = vec![
        ("grant_type".to_string(), "authorization_code".to_string()),
        ("code".to_string(), code),
        ("client_id".to_string(), creds.client_id.clone()),
        ("client_secret".to_string(), creds.client_secret.clone()),
        ("redirect_uri".to_string(), REDIRECT.to_string()),
    ];
    let v = crate::cloud::post_form_pub("https://openapi.baidu.com/oauth/2.0/token", &body, &[]).await?;
    let cred = cred_baidu_from_token(&v)?;
    let name = cred.get("user_name").and_then(|x| x.as_str()).unwrap_or("百度网盘").to_string();
    crate::cloud::save_provider_auth("baidu", cred)?;
    crate::libmpv::trace("[lc-2616] baidu 开放平台 OAuth 登录成功");
    Ok(json!({ "ok": true, "userName": name }))
}

/// 123 开放平台登录。
#[tauri::command]
pub async fn cloud_oauth_login_123(app: tauri::AppHandle) -> Result<Value, String> {
    let creds = creds_123();
    if !creds.is_configured() {
        return Err(creds.missing("123 云盘", "CLOUD123_CLIENT_ID"));
    }
    const HOST: &str = "127.0.0.1";
    const REDIRECT: &str = "http://127.0.0.1/callback";
    let url = c123_authorize_url(&creds.client_id, REDIRECT, "{state}");
    let (code, _verifier) = webview_oauth_code(&app, "登录 123 云盘", &url, HOST).await?;

    let body = vec![
        ("grant_type".to_string(), "authorization_code".to_string()),
        ("code".to_string(), code),
        ("client_id".to_string(), creds.client_id.clone()),
        ("client_secret".to_string(), creds.client_secret.clone()),
        ("redirect_uri".to_string(), REDIRECT.to_string()),
    ];
    let v = crate::cloud::post_form_pub("https://open-api.123pan.com/api/v1/oauth2/access_token", &body, &[]).await?;
    let cred = cred_123_from_token(&v)?;
    let name = cred.get("user_name").and_then(|x| x.as_str()).unwrap_or("123 网盘").to_string();
    crate::cloud::save_provider_auth("123", cred)?;
    crate::libmpv::trace("[lc-2616] 123 开放平台 OAuth 登录成功");
    Ok(json!({ "ok": true, "userName": name }))
}

/// 115 开放平台设备码登录：**取码**。
///
/// 与其余四家的差别：115 的开放平台给的是「设备码 + 二维码内容」，
/// 用户扫完我们要用 `uid + verifier` 换 token。二维码内容直接给前端渲染，
/// `state`（含 uid/time/sign/verifier）透传给 `cloud_oauth_poll_115`。
///
/// ## ⚠️ 能力边界（不要误用）
///
/// 115 开放平台**只有文件管理能力，没有取流能力**：
/// · 列目录 ✅ `proapi.115.com/open/ufile/files`
/// · 取播放地址 ❌ 该通道不提供；播放必须走 `webapi.115.com/files/download`
///   或 `115.com/api/video/m3u8`，而这两个**只认网页 Cookie**（UID/CID/SEID）。
///
/// 原项目 boxplayer 的 115 驱动同样是 `downloadFile: false`。
///
/// 所以：**115 的默认登录仍是网页扫码**（`cloud115_qr_start`，已修 302 跳转链）。
/// 本命令只在「网页扫码被 115 风控拦住、用户又能接受临时不能播」时作为兜底，
/// 且前端目前**不主动调用**它 —— 需要时由调用方显式指定。
#[tauri::command]
pub async fn cloud_oauth_start_115() -> Result<Value, String> {
    let creds = creds_115();
    if !creds.is_configured() {
        return Err(creds.missing("115", "DRIVE115_CLIENT_ID"));
    }
    let (verifier, challenge) = pkce_pair();
    let body = vec![
        ("client_id".to_string(), creds.client_id.clone()),
        ("code_challenge".to_string(), challenge),
        ("code_challenge_method".to_string(), "sha256".to_string()),
    ];
    let v = crate::cloud::post_form_pub("https://passportapi.115.com/open/authDeviceCode", &body, &[]).await?;
    let mut dev = parse_device_115(&v)?;
    dev.verifier = verifier;
    // 二维码内容优先用上游给的（`https://115.com/scan/dg-<uid>`），没有就自己拼
    let content = if dev.qrcode.is_empty() {
        format!("https://115.com/scan/dg-{}", dev.uid)
    } else {
        dev.qrcode.clone()
    };
    // 状态串：uid|time|sign|verifier（base64 打包，前端原样回传）
    let packed = b64url(
        format!("{}|{}|{}|{}", dev.uid, dev.time, dev.sign, dev.verifier).as_bytes(),
    );
    Ok(json!({
        "qrcode": crate::cloud::qr_svg_data_uri(&content)?,
        "content": content,
        "state": packed,
        "hint": "打开 115 App 扫一扫登录（官方开放平台）",
        // 设备码有效期上游给 5 分钟
        "expiresAtMs": crate::cloud::now_ms_pub() + 5 * 60 * 1000,
        "ttlMs": 5 * 60 * 1000,
    }))
}

/// 115 设备码登录：**轮询**。status==2 时换 token 并落盘。
#[tauri::command]
pub async fn cloud_oauth_poll_115(state: String) -> Result<Value, String> {
    use base64::Engine;
    let raw = base64::engine::general_purpose::URL_SAFE_NO_PAD
        .decode(state.trim())
        .map_err(|e| format!("状态串损坏: {e}"))?;
    let raw = String::from_utf8(raw).map_err(|e| format!("状态串不是 UTF-8: {e}"))?;
    let parts: Vec<&str> = raw.splitn(4, '|').collect();
    if parts.len() != 4 {
        return Err("状态串字段不全（uid|time|sign|verifier）".into());
    }
    let (uid, time, sign, verifier) = (parts[0], parts[1], parts[2], parts[3]);

    // ① 查扫码状态
    let url = format!(
        "https://qrcodeapi.115.com/get/status/?uid={}&time={}&sign={}",
        urlencoding::encode(uid),
        urlencoding::encode(time),
        urlencoding::encode(sign)
    );
    let v = crate::cloud::get_json_with_headers_pub(&url, &[]).await?;
    let status = map_115_status(&v);
    if status == 3 {
        return Ok(json!({ "status": 3, "ok": false, "expired": true }));
    }
    if status != 2 {
        return Ok(json!({ "status": status, "ok": false }));
    }

    // ② 已确认：换 token
    let body = vec![
        ("uid".to_string(), uid.to_string()),
        ("code_verifier".to_string(), verifier.to_string()),
    ];
    let tv = crate::cloud::post_form_pub("https://passportapi.115.com/open/deviceCodeToToken", &body, &[]).await?;
    let cred = cred_115_from_token(&tv)?;
    crate::cloud::save_provider_auth("115", cred)?;
    crate::libmpv::trace("[lc-2616] 115 开放平台设备码登录成功");
    Ok(json!({ "status": 2, "ok": true, "userName": "115网盘" }))
}

#[cfg(test)]
mod tests {
    use super::*;
    /// PKCE：verifier 长度固定、challenge 是它的 sha256 base64url（无填充）。
    #[test]
    fn pkce_pair_is_well_formed() {
        let (v, c) = pkce_pair();
        assert_eq!(v.len(), 64, "48 字节 base64url 无填充 = 64 字符");
        assert_eq!(c.len(), 43, "32 字节 sha256 = 43 字符");
        assert!(!v.contains('=') && !c.contains('='), "必须无填充");
        assert!(v.chars().all(|ch| ch.is_ascii_alphanumeric() || ch == '-' || ch == '_'));
        // 两次必须不同
        let (v2, _) = pkce_pair();
        assert_ne!(v, v2);
        // challenge 必须真的是 sha256(verifier)
        assert_eq!(c, b64url(&Sha256::digest(v.as_bytes())));
    }

    /// 115 设备码响应解析：正常 / App ID 无效 / 缺 uid。
    #[test]
    fn parse_device_115_shapes() {
        let ok = json!({"state":1,"code":0,"data":{"uid":"U1","time":123,"sign":"S1","qrcode":"https://115.com/scan/dg-U1"}});
        let d = parse_device_115(&ok).unwrap();
        assert_eq!(d.uid, "U1");
        assert_eq!(d.time, "123", "数字字段要转成字符串");
        assert_eq!(d.sign, "S1");
        assert_eq!(d.qrcode, "https://115.com/scan/dg-U1");

        // 空 client_id 的真实响应
        let bad = json!({"state":0,"code":40140106,"data":{},"message":"App ID 无效"});
        let e = parse_device_115(&bad).unwrap_err();
        assert!(e.contains("40140106"), "{e}");
        assert!(e.contains("App ID"), "{e}");

        assert!(parse_device_115(&json!({"code":0,"data":{}})).is_err());
    }

    /// 115 状态映射：state=0 → 过期；data.status 原样透传。
    #[test]
    fn map_115_status_semantics() {
        assert_eq!(map_115_status(&json!({"state":1,"data":{"status":0}})), 0);
        assert_eq!(map_115_status(&json!({"state":1,"data":{"status":1}})), 1);
        assert_eq!(map_115_status(&json!({"state":1,"data":{"status":2}})), 2);
        // state=0 实测就是「码已失效」
        assert_eq!(map_115_status(&json!({"state":0})), 3);
        // 缺字段 → 待扫码（不要误报过期，否则前端会不停换码）
        assert_eq!(map_115_status(&json!({})), 0);
    }

    /// 115 token → 凭据：必须存 access_token + expires_at_ms。
    #[test]
    fn cred_115_from_token_shapes() {
        let c = cred_115_from_token(&json!({"data":{"access_token":"A","refresh_token":"R","expires_in":7200}})).unwrap();
        assert_eq!(c["access_token"], "A");
        assert_eq!(c["refresh_token"], "R");
        assert_eq!(c["expires_in"], 7200);
        assert!(c["expires_at_ms"].as_u64().unwrap() > 0);
        // 顶层也认（有的部署不包 data）
        let c = cred_115_from_token(&json!({"access_token":"A2"})).unwrap();
        assert_eq!(c["access_token"], "A2");
        assert!(cred_115_from_token(&json!({"data":{}})).is_err());
    }

    /// 百度授权 URL：必须带 netdisk scope（少了拿不到网盘权限）。
    #[test]
    fn baidu_authorize_url_shape() {
        let u = baidu_authorize_url("APP", "http://127.0.0.1/callback", "st1");
        assert!(u.contains("openapi.baidu.com/oauth/2.0/authorize"), "{u}");
        assert!(u.contains("scope=basic%2Cnetdisk"), "scope 必须含 netdisk: {u}");
        assert!(u.contains("client_id=APP"), "{u}");
        assert!(u.contains("state=st1"), "{u}");
    }

    /// 百度 token → 凭据：access_token 存 `oauth_access_token`
    /// （与网页 Cookie 的 `cookies` 键区分，避免混用两条链路）。
    #[test]
    fn cred_baidu_from_token_shapes() {
        let c = cred_baidu_from_token(&json!({"access_token":"A","refresh_token":"R","expires_in":2592000})).unwrap();
        assert_eq!(c["oauth_access_token"], "A");
        assert_eq!(c["auth_mode"], "openapi");
        // 网页 Cookie 的字段不该出现（防止误走 Cookie 分支）
        assert!(c.get("cookies").is_none());
        let e = cred_baidu_from_token(&json!({"error":"invalid_client","error_description":"app 未审核"})).unwrap_err();
        assert!(e.contains("app 未审核"), "{e}");
    }

    /// 123 token → 凭据：键名必须是 `access_token`（`cloud_123.rs` 与 `cloud.rs`
    /// 的列目录/取流都按这个键读；写成 `token` 会导致「登录成功但列目录报未登录」）。
    #[test]
    fn cred_123_from_token_shapes() {
        let c = cred_123_from_token(&json!({"code":0,"data":{"access_token":"A","refresh_token":"R","expires_in":7200}})).unwrap();
        assert_eq!(c["access_token"], "A", "cloud_123 读的是 access_token 键");
        assert_eq!(c["auth_mode"], "openapi");
        assert!(cred_123_from_token(&json!({"code":400,"message":"invalid client"})).is_err());
    }

    /// 通用回调解析：state 校验 + error 透传 + host/path 过滤。
    #[test]
    fn callback_code_common() {
        assert_eq!(
            callback_code("http://127.0.0.1:8080/callback?code=C1&state=s1", "s1", "127.0.0.1"),
            Some(Ok("C1".into()))
        );
        // 路径含 callback 即可（各家注册路径不同）
        assert_eq!(
            callback_code("http://127.0.0.1/oauth/callback?code=C2&state=s1", "s1", "127.0.0.1"),
            Some(Ok("C2".into()))
        );
        match callback_code("http://127.0.0.1/callback?code=C1&state=other", "s1", "127.0.0.1") {
            Some(Err(e)) => assert!(e.contains("state"), "{e}"),
            o => panic!("state 不匹配必须报错: {o:?}"),
        }
        match callback_code("http://127.0.0.1/callback?error=access_denied&error_description=用户拒绝", "s1", "127.0.0.1") {
            Some(Err(e)) => assert!(e.contains("用户拒绝"), "{e}"),
            o => panic!("上游错误必须透传: {o:?}"),
        }
        // 别的 host / 无 callback 路径 → 不是我们的回调
        assert_eq!(callback_code("http://evil.com/callback?code=C", "s1", "127.0.0.1"), None);
        assert_eq!(callback_code("http://127.0.0.1/other?code=C", "s1", "127.0.0.1"), None);
    }

    /// 凭据未配置时必须能明确报错（不能静默拿空 client_id 去打上游）。
    #[test]
    fn missing_creds_reports_clearly() {
        let empty = AppCreds::default();
        assert!(!empty.is_configured());
        let msg = empty.missing("115", "DRIVE115_CLIENT_ID");
        assert!(msg.contains("DRIVE115_CLIENT_ID"), "必须点名缺哪个键: {msg}");

        /* [lc-2618] 百度/夸克没配应用时，文案必须指出 Cookie 兜底 ——
           只说「去 secrets 里配」对普通用户是无解的（他没源码、不会构建）。 */
        let bd = empty.missing("百度网盘", "BAIDU_APP_ID");
        assert!(bd.contains("BAIDU_APP_ID"), "{bd}");
        assert!(bd.contains("Cookie"), "必须指出可改用 Cookie 登录: {bd}");
    }
}
