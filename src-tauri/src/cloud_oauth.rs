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
//!
//! ## [lc-2621] 百度改走**设备码模式**（不再依赖回调地址）
//!
//! 实测（2026-12-02）：百度的「授权码模式」需要后台登记 `redirect_uri`，
//! 而「个人使用」类应用的后台不一定暴露「安全设置」；相比之下**设备码模式**
//! （`openapi.baidu.com/oauth/2.0/device/code`）：
//! · **完全不需要 redirect_uri** —— 用户拿 user_code 去 `openapi.baidu.com/device` 输入，
//!   或用手机百度 App 扫 qrcode_url；
//! · 对桌面/无浏览器场景更稳（官方就是给弱输入设备设计的）。
//! 实测真实 AppKey 下 `device/code` 返回 200 并下发 device_code / user_code /
//! verification_url / qrcode_url / expires_in / interval，可用。
//!
//! 所以百度默认走设备码；授权码模式保留为备选（后台登记了回调地址时可用）。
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
        /* [lc-2624] 区分「没配」和「配了但没编进去」—— 两种情况处理动作完全不同：
           · 没配 → 去 secrets/cloud-apps.local 填；
           · 配了但没编进去 → build.rs 没重跑（rustc-env 只在构建脚本重跑时更新），
             必须 touch build.rs 再编。用户上一轮正是卡在第二种：
             文件填好了、界面仍报「少东西」。 */
        let injected_hint = if key_in_secrets_file(key) {
            "\n⚠️ 检测到 secrets/cloud-apps.local 里已有该键 —— 说明不是没配，\
             而是**构建期没注入**。请 touch src-tauri/build.rs 后重新编译（增量编译不会更新 rustc-env）。"
        } else {
            ""
        };
        format!("{provider} 的浏览器授权需要开放平台应用（{key}）。{fallback}{injected_hint}")
    }
}

/// 检查 `secrets/cloud-apps.local` 里是否已有某个键（只看**键名**，不读值）。
///
/// [lc-2624] 用途只有一个：区分「没配」与「配了但构建期没注入」，好给出正确的修复动作。
/// 找不到文件就返回 false（那就按「没配」处理）。
fn key_in_secrets_file(key: &str) -> bool {
    // 兼容两种工作目录：cargo 在 src-tauri/ 下跑，或从仓库根跑
    for p in ["../secrets/cloud-apps.local", "secrets/cloud-apps.local"].map(std::path::Path::new) {
        let Ok(body) = std::fs::read_to_string(p) else { continue };
        return body.lines().any(|l| {
            let l = l.trim();
            !l.starts_with('#')
                && l.split_once('=')
                    .map(|(k, v)| k.trim() == key && !v.trim().is_empty())
                    .unwrap_or(false)
        });
    }
    false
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
        // [lc-2621] `invalid_client` 是百度最常见的卡点，且原文提示极容易被忽略。
        // 实测：真实 AppKey 与伪造 key 报错**完全一致**，说明上游按「应用是否存在/启用」
        // 判定，而不是按 key 格式。所以这里必须把可执行的两条路直接讲清楚。
        if err.contains("invalid_client") || err.contains("unknown client id") {
            return Err(format!(
                "百度开放平台拒绝了这个应用（{err}）。两种情况：\n\
                 ① 应用还没「上线」—— 即使选了「个人使用（免审核）」，也要在控制台\n\
                    把应用置为上线状态；审核/上线前 OAuth 一律返回「应用不存在」。\n\
                 ② client_id 填错了 —— 必须是后台「应用凭证」里的 **AppKey**，\n\
                    不是 AppID、也不是 SignKey。\n\
                 另外确认后台【安全设置 → 授权回调地址】已登记 http://127.0.0.1/callback。"
            ));
        }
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
                if let Some(s) = nav_tx.lock().unwrap_or_else(|e| e.into_inner()).take() {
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
            if let Some(s) = close_tx.lock().unwrap_or_else(|e| e.into_inner()).take() {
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

/// 百度授权前的连通性预检。
///
/// [lc-2621] 为什么需要它：百度在 client 不可用（未注册 / 未启用 / key 抄错）时，
/// authorize **不返回 4xx，也不跳转**，而是渲染一张 200 的中文错误页
/// （「您遇到了错误 错误码：invalid_client …应用不存在」）。
/// 于是 `on_navigation` 永远等不到回调，用户看到的是「窗口开着但什么也没发生」，
/// 300 秒后报「授权超时」—— 完全无法定位。
///
/// 这里先自己发一次 GET，把错误页里的错误码抠出来，换成可执行的提示。
/// 只在**确认是 invalid_client** 时才拦；网络抖动等其它情况一律放行，
/// 不让预检本身成为新的失败点。
async fn preflight_baidu_authorize(url: &str) -> Result<(), String> {
    let resp = match crate::cloud::client()
        .get(url)
        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
        .send()
        .await
    {
        Ok(r) => r,
        // 预检失败不阻断主流程（可能只是网络问题，窗口里还能重试）
        Err(_) => return Ok(()),
    };
    let body = resp.text().await.unwrap_or_default();
    if !body.contains("invalid_client") && !body.contains("unknown client id") {
        return Ok(());
    }
    Err(
        "百度开放平台不认识这个应用（invalid_client / unknown client id）。\n\n\
         请到 https://pan.baidu.com/union/console/applist 检查三点：\n\
         ① 应用状态是否为「已上线」——「个人使用」类应用创建后虽免审核，\n\
            但若状态还停在「开发中」，OAuth 会一律当作应用不存在；\n\
         ② client_id 必须是【应用凭证】里的 AppKey（不是 AppID，也不是 SignKey）；\n\
         ③ 【安全设置 → 授权回调地址】必须已登记 http://127.0.0.1/callback。\n\n\
         改完后改动最多 1 小时生效，可先用这条命令自测：\n\
         tests/probe_baidu_client.py"
            .into(),
    )
}

/// 百度开放平台登录（授权码模式）。
///
/// [lc-2621] 补两处关键修正：
///
/// 1. **client_id 用 AppKey**（不是 AppID）。百度返回 `invalid_client` /
///    `unknown client id` 时原文提示「请开发者确认传递的 client_id 参数（即 api key）」。
///    官方「授权码模式」文档给的示例也是 `client_id=您应用的AppKey`，
///    而 `device_id` 才对应 AppID。
/// 2. **申请凭据后在 OAuth 服务里可能有一段时间不可见**。实测过程中
///    真实 AppKey 与伪造 key 的报错**完全一致**（`client_credentials` 探针亦然），
///    说明上游是按「应用是否已在 OAuth 侧注册」判的，不是按 key 格式。
///    这种情况下唯一能做的就是回控制台核对应用状态，等生效后重测。
///
/// 回调 host 用 `127.0.0.1`。百度文档未禁止 http/本机地址，但后台
/// 「安全设置 → 授权回调地址」必须显式登记同一个值，否则会被拒。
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
    // [lc-2621] 预检：应用未上线/未登记回调时，百度授权页会**直接渲染一屏中文错误**
    // （「您遇到了错误 错误码：invalid_client …应用不存在」），而不会跳任何 URL，
    // 于是 on_navigation 永远等不到回调 —— 用户只会看到一个卡住的窗口。
    // 先花一次 HTTP GET 把这种情况拦下来，报可执行的原因。
    preflight_baidu_authorize(&url).await?;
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

// ───────────────────────────── 百度：设备码模式 ─────────────────────────────

/// 百度设备码会话（前端原样回传，轮询时解出）。
///
/// 打包格式：`device_code|interval`，base64url 编码，避免前端自行拼接出错。
#[derive(Debug, Clone)]
pub struct DeviceBaidu {
    pub device_code: String,
    pub interval: u64,
}

/// 解析 `device/code` 响应。
///
/// 实测真实响应：
/// `{"device_code":"784b…","user_code":"gwudzksh",
///   "verification_url":"https://openapi.baidu.com/device",
///   "qrcode_url":"https://openapi.baidu.com/device/qrcode/<hash>/<code>",
///   "expires_in":300,"interval":5}`
pub fn parse_device_baidu(
    v: &Value,
) -> Result<(DeviceBaidu, String, String, String, u64), String> {
    let err = |what: &str| -> String {
        let e = v
            .get("error_description")
            .or_else(|| v.get("error"))
            .and_then(|x| x.as_str())
            .unwrap_or("未知错误");
        format!("百度设备码申请失败（{what}）：{e}")
    };
    if v.get("error").is_some() {
        return Err(err("上游报错"));
    }
    let get = |k: &str| v.get(k).and_then(|x| x.as_str()).unwrap_or("").to_string();
    let device_code = get("device_code");
    if device_code.is_empty() {
        return Err(format!("百度设备码响应缺少 device_code：{v}"));
    }
    let user_code = get("user_code");
    let verify_url = get("verification_url");
    let qrcode_url = get("qrcode_url");
    let expires_in = v.get("expires_in").and_then(|x| x.as_i64()).unwrap_or(300) as u64;
    let interval = v.get("interval").and_then(|x| x.as_i64()).unwrap_or(5) as u64;
    /* [lc-2627] **不要**把 qrcode_url 当文本再编码成二维码。
       百度的 `qrcode_url` 指向一张现成的 PNG（实测 1205 字节、\x89PNG 开头），
       它的内容不是可编码文本。早期实现把 URL 文本喂给 `qr_svg_data_uri`，
       生成出「内容是一段网址」的二维码 —— 用户扫出来是网址、不是登录确认。
       这里把「是否有图片 URL」这个事实原样带出去，由调用方决定怎么取图。 */
    let qr_image_url = if qrcode_url.is_empty() {
        String::new()
    } else {
        qrcode_url.clone()
    };
    // 仅在没有图片 URL 时，才退化成「验证页 + 用户码」这类**可编码文本**
    let qr_text = format!("{verify_url}?code={user_code}");
    Ok((
        DeviceBaidu { device_code, interval },
        user_code,
        qr_image_url,
        qr_text,
        expires_in,
    ))
}

/// 百度设备码登录：**取码**。
///
/// 相比授权码模式的优点：**不需要回调地址**，用户在手机百度 App 扫码，
/// 或把 `user_code` 输入到 `https://openapi.baidu.com/device` 即可。
#[tauri::command]
pub async fn cloud_baidu_device_start() -> Result<Value, String> {
    let creds = creds_baidu();
    if !creds.is_configured() {
        return Err(creds.missing("百度网盘", "BAIDU_APP_ID"));
    }
    let mut u = url::Url::parse("https://openapi.baidu.com/oauth/2.0/device/code")
        .map_err(|e| format!("设备码 URL 非法: {e}"))?;
    u.query_pairs_mut().extend_pairs([
        ("response_type", "device_code"),
        ("client_id", creds.client_id.as_str()),
        ("scope", "basic,netdisk"),
    ]);
    let resp = crate::cloud::client()
        .get(u.as_str())
        .header("User-Agent", "pan.baidu.com")
        .send()
        .await
        .map_err(|e| format!("请求百度设备码失败: {e}"))?;
    let v: Value = resp
        .json()
        .await
        .map_err(|e| format!("百度设备码响应不是 JSON: {e}"))?;
    let (dev, user_code, qr_image_url, qr_text, expires_in) = parse_device_baidu(&v)?;

    /* [lc-2627] 二维码来源分两种，不能混：
       · 百度给了 qrcode_url（**一张现成 PNG 的地址**）→ 把它下载下来直接用；
         绝不能把 URL 文本当内容再编码一次（那会扫出网址）。
       · 万一只给了 verification_url → 才用可编码文本自绘。 */
    let (qrcode, content) = if !qr_image_url.is_empty() {
        (
            crate::cloud::qr_image_url_to_data_uri(&qr_image_url).await?,
            qr_image_url,
        )
    } else {
        (
            crate::cloud::qr_svg_data_uri(&qr_text)?,
            qr_text,
        )
    };

    // 状态串：device_code|interval（base64url）
    let packed = b64url(format!("{}|{}", dev.device_code, dev.interval).as_bytes());
    Ok(json!({
        "qrcode": qrcode,
        "content": content,
        "userCode": user_code,
        "verifyUrl": "https://openapi.baidu.com/device",
        "state": packed,
        "hint": "用手机百度 App 扫码，或把下方验证码填到 openapi.baidu.com/device",
        "expiresAtMs": crate::cloud::now_ms_pub() + expires_in * 1000,
        "ttlMs": expires_in * 1000,
        "intervalMs": dev.interval * 1000,
    }))
}

/// 百度设备码登录：**轮询**。拿到 token 就落盘。
///
/// 上游语义：未授权返回 `{"error":"authorization_pending"}`；
/// 用户已授权后同一次轮询即返回 access_token。间隔必须 ≥ interval（默认 5s）。
#[tauri::command]
pub async fn cloud_baidu_device_poll(state: String) -> Result<Value, String> {
    use base64::Engine;
    let raw = base64::engine::general_purpose::URL_SAFE_NO_PAD
        .decode(state.trim())
        .map_err(|e| format!("状态串损坏: {e}"))?;
    let raw = String::from_utf8(raw).map_err(|e| format!("状态串不是 UTF-8: {e}"))?;
    let parts: Vec<&str> = raw.splitn(2, '|').collect();
    if parts.len() != 2 {
        return Err("状态串字段不全（device_code|interval）".into());
    }
    let (device_code, _interval) = (parts[0], parts[1]);

    let creds = creds_baidu();
    let body = vec![
        ("grant_type".to_string(), "device_token".to_string()),
        ("code".to_string(), device_code.to_string()),
        ("client_id".to_string(), creds.client_id.clone()),
        ("client_secret".to_string(), creds.client_secret.clone()),
    ];
    /* [lc-2626] **必须用 keep_body 版本**：百度未授权时回的是
       `400 {"error":"authorization_pending"}` —— 非 2xx 但带业务语义。
       普通 `post_form_pub` 会直接抛 `Err("上游 HTTP 400")`，
       响应体丢掉后下面这段 error 判断永远走不到，
       用户看到的就是「查询扫码状态失败（授权）：上游 HTTP 400」——
       明明只是「你还没扫码」。 */
    let v = crate::cloud::post_form_keep_body_pub(
        "https://openapi.baidu.com/oauth/2.0/token",
        &body,
        &[],
    )
    .await?;

    // 未授权：上游用 error 字段表达，不是 HTTP 错误（状态码是 400）
    if let Some(e) = v.get("error").and_then(|x| x.as_str()) {
        return Ok(json!({
            "status": match e {
                "authorization_pending" => 0,   // 继续等
                "expired_token" | "invalid_grant" => 3, // 过期/失效
                "access_denied" => 3,
                _ => 0,
            },
            "error": e,
        }));
    }
    if v.get("access_token").and_then(|x| x.as_str()).is_none() {
        return Ok(json!({ "status": 0 }));
    }
    let cred = cred_baidu_from_token(&v)?;
    crate::cloud::save_provider_auth("baidu", cred)?;
    crate::libmpv::trace("[lc-2621] baidu 设备码登录成功");
    Ok(json!({
        "status": 2,
        "ok": true,
        "userName": "百度网盘",
    }))
}

/// 115 开放平台设备码登录：**取码**。
///
/// 与其余四家的差别：115 的开放平台给的是「设备码 + 二维码内容」，
/// 用户扫完我们要用 `uid + verifier` 换 token。二维码内容直接给前端渲染，
/// `state`（含 uid/time/sign/verifier）透传给 `cloud_oauth_poll_115`。
///
/// ## 能力边界（[lc-2621] 已按官方文档核实，早先「不能取流」的结论是错的）
///
/// 115 开放平台是**能播放的**。官方文档 `open.115.com/doc/` 的「视频播放」
/// 分类下明确提供：
/// · `proapi.115.com/open/video/play` —— 带 `Authorization: Bearer <access_token>`
///   与 `pick_code`，返回 `data.video_url`（多档清晰度）
/// · `open/video/history`、`open/video/subtitle`、`open/video/transcode` 等配套接口
/// · `proapi.115.com/open/ufile/files` —— 列目录
///
/// 早期版本误判为「只能浏览不能播放」，是因为原项目 boxplayer 的 115 驱动
/// 标了 `downloadFile: false` —— 那是**它的实现取舍**，不是平台限制。
///
/// 未在真机验证前，`proapi` 的播放地址取用仍属 **UNVERIFIED**：拿到 AppID 后
/// 必须先跑一次真实请求确认，不要直接当作已支持。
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

    /// [lc-2624] **构建期注入的自检**。
    ///
    /// 这个测试的存在意义：`build.rs` 曾因键名不匹配（`parse()` 返回目标环境变量名，
    /// 调用方却按源键名查）导致六个凭据全部静默失败 —— 构建只 warn 一行，
    /// 界面表现为「点百度登录说少东西」，而 `secrets/cloud-apps.local` 明明填好了。
    ///
    /// 断言方式：**不打印明文**，只校验长度与首尾特征。凭据文件里没填时，
    /// 这里会失败并明确告诉你是「没配」还是「没注入」。
    #[test]
    fn baidu_creds_injected_at_build_time() {
        let c = creds_baidu();
        // 允许开发者本机没配（CI / 干净 clone），但一旦 secrets 文件里有值，
        // 就必须已经在编译期注入 —— 否则就是 build.rs 坏了。
        if !key_in_secrets_file("BAIDU_APP_ID") {
            eprintln!("跳过：secrets/cloud-apps.local 里没有 BAIDU_APP_ID（本机未配置）");
            return;
        }
        assert!(
            c.is_configured(),
            "secrets/cloud-apps.local 有 BAIDU_APP_ID，但编译期没注入 —— \
             build.rs 的 parse/emit 键名不一致，或增量编译没重跑构建脚本"
        );
        assert_eq!(c.client_id.len(), 32, "百度 AppKey 是 32 位");
        assert!(c.client_id.starts_with("o1xs"), "前缀不对：{}", &c.client_id[..4.min(c.client_id.len())]);
        assert!(!c.client_secret.is_empty(), "SecretKey 也必须注入");
        assert_eq!(c.client_secret.len(), 32, "百度 SecretKey 是 32 位");
    }

    /// [lc-2621] 百度设备码解析：真实响应形状必须能完整取出关键字段。
    ///
    /// 响应样本是从上游**实测**抄来的（2026-12-02），不是猜的。
    #[test]
    fn baidu_device_code_parse() {
        let v = json!({
            "device_code": "bc1eec2de8e9953cee360102a9a68c0f",
            "user_code": "vxfxid54",
            "verification_url": "https://openapi.baidu.com/device",
            "qrcode_url": "https://openapi.baidu.com/device/qrcode/e386d244/vxfxid54",
            "expires_in": 300,
            "interval": 5
        });
        let (dev, user_code, img_url, _text, expires_in) =
            parse_device_baidu(&v).expect("必须解析成功");
        assert_eq!(dev.device_code, "bc1eec2de8e9953cee360102a9a68c0f");
        assert_eq!(dev.interval, 5, "轮询间隔用于前端节流");
        assert_eq!(user_code, "vxfxid54", "短验证码要展示给用户");
        /* [lc-2627] **这条断言是 bug 的回归锁**：
           qrcode_url 是「一张现成 PNG 的地址」，必须原样作为**图片 URL** 带出去。
           早期实现把它当文本喂给 qr_svg_data_uri，生成出「内容是一段网址」的二维码，
           用户扫出来是网址而不是登录确认。 */
        assert_eq!(
            img_url, "https://openapi.baidu.com/device/qrcode/e386d244/vxfxid54",
            "有 qrcode_url 时必须原样作为图片地址用（不能当文本再编码）"
        );
        assert_eq!(expires_in, 300);
    }

    /// 没有 qrcode_url 时才退化成「验证页 + 用户码」文本，且**不能**是空的
    /// （空内容会让 `qr_svg_data_uri` 生成一张扫不出东西的码）。
    #[test]
    fn baidu_device_code_falls_back_to_verify_url() {
        let v = json!({
            "device_code": "dev123",
            "user_code": "abcd1234",
            "verification_url": "https://openapi.baidu.com/device",
            "expires_in": 300,
            "interval": 5
        });
        let (_dev, _uc, img_url, text, _e) = parse_device_baidu(&v).unwrap();
        assert!(img_url.is_empty(), "没有 qrcode_url 时图片地址必须为空（让调用方走自绘）");
        assert!(text.contains("openapi.baidu.com/device"), "{text}");
        assert!(text.contains("abcd1234"), "退化文本必须带上用户码: {text}");
    }

    /// 上游报错（error 字段）时必须返回 Err，不能当成成功解析出空 device_code。
    #[test]
    fn baidu_device_code_rejects_error() {
        let v = json!({
            "error": "invalid_client",
            "error_description": "unknown client id"
        });
        let r = parse_device_baidu(&v);
        assert!(r.is_err(), "带 error 的响应必须失败");
        let msg = r.unwrap_err();
        assert!(msg.contains("unknown client id"), "错误要带上游原文: {msg}");
    }
}
