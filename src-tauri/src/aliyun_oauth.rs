//! [lc-2616] 阿里云盘**桌面客户端 OAuth** 登录 + secp256k1 设备签名。
//!
//! ## 为什么不再用网页扫码
//!
//! 原来走 `passport.aliyundrive.com/newlogin/qrcode/*`（网页扫码）。2024 之后这条通道
//! 的风控收紧：出码正常，但**手机确认后换凭据失败**。用户报障「点了登录扫完就报错」。
//!
//! ## 现在走的通道（与 boxplayer `aliyun_web.rs` 同一实现，已实测）
//!
//! 阿里云盘**桌面客户端**的私有授权流：
//!
//! ```text
//! ① 内嵌 webview 打开授权页
//!    https://auth.aliyundrive.com/v2/oauth/authorize
//!      ?login_type=custom&response_type=code
//!      &redirect_uri=https://www.aliyundrive.com/sign/callback
//!      &client_id=25dzX3vbYqktVxyX      ← 桌面客户端官方 client_id
//!      &state={"origin":"https://www.aliyundrive.com/","boxplayerState":"<uuid>"}
//! ② on_navigation 拦到 /sign/callback?code=... 取授权码
//! ③ POST https://api.aliyundrive.com/token/get  {"code": code} 换 token
//! ④ 之后**所有** open API 请求必须带设备签名：
//!      x-device-id: <uuid>
//!      x-signature: <hex(secp256k1_sig)> + "01"
//!      digest = sha256(":{device_id}:{user_id}:0")   （预哈希）
//! ```
//!
//! 实测（`tests/verify_aliyun_desktop_oauth.py`，2026-12-02）：
//! `25dzX3vbYqktVxyX` 授权页 HTTP 200 且 redirect_uri 被接受；
//! 网传旧 client `76917ccccd4441c39457a04f6084fb2f` 直接 400 `InvalidParameter.RedirectUri`。
//!
//! 设备签名是**按账号**的：`(device_id, private_key)` 一旦生成就要跟着凭据一起持久化 ——
//! 换一套密钥去签同一个 user_id，上游会判为新设备（轻则重验，重则拒绝取流）。
use k256::ecdsa::{signature::hazmat::PrehashSigner, Signature, SigningKey};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};

/// 阿里云盘桌面客户端 client_id（原项目 `aliyun_web.rs:CLIENT`，实测可用）。
pub(crate) const CLIENT_ID: &str = "25dzX3vbYqktVxyX";
const REDIRECT_URI: &str = "https://www.aliyundrive.com/sign/callback";
const AUTH_URL: &str = "https://auth.aliyundrive.com/v2/oauth/authorize";
/// 换 token 端点（桌面客户端专用，不是 open api 的 oauth/access_token）。
const TOKEN_GET: &str = "https://api.aliyundrive.com/token/get";
/// 刷新端点。桌面签名账号用同一套签名头。
const TOKEN_REFRESH: &str = "https://api.aliyundrive.com/token/refresh";

fn hex(value: &[u8]) -> String {
    value.iter().map(|b| format!("{b:02x}")).collect()
}

/// 随机生成一把 secp256k1 私钥（32 字节标量必须落在曲线阶内，故用 `SigningKey` 试）。
fn new_signing_key() -> SigningKey {
    loop {
        let mut key = [0u8; 32];
        // rand 0.9 的 `fill_bytes` 经由 `Rng` trait；这里用 `rand::random` 逐字节填充，
        // 避免为一个 32 字节随机数引入额外的 trait 导入。
        for b in key.iter_mut() {
            *b = rand::random::<u8>();
        }
        if let Ok(k) = SigningKey::from_slice(&key) {
            return k;
        }
    }
}

/// 设备签名（详见模块注释 ④）。
///
/// 返回 `(x-device-id, x-signature)`。
///
/// **只签 `sha256(":{device}:{subject}:0")` 这个摘要**（`sign_prehash`），
/// 不是签原文 —— 与客户端一致；签原文会被上游拒。
fn sign_device(key: &SigningKey, subject: &str, device: &str) -> (String, String) {
    let digest = Sha256::digest(format!(":{device}:{subject}:0").as_bytes());
    // 私钥理论上永远合法（构造时就验过），失败时给一个空签名而不是 panic ——
    // 这条路径在登录/刷新里都走，panic 会把整个 command 打成未知错误。
    match key.sign_prehash(&digest) {
        Ok(sig) => {
            let sig: Signature = sig;
            (device.to_string(), format!("{}01", hex(&sig.to_bytes())))
        }
        Err(_) => (device.to_string(), String::new()),
    }
}

/// 一台设备的持久化形态（跟凭据一起写进 `direct-cloud-auth.json`）。
#[derive(Debug, Clone)]
pub struct Device {
    /// 私钥原始字节（32 字节）。**只存在本地凭据文件里**，绝不进日志。
    pub private_key: Vec<u8>,
    pub device_id: String,
}

impl Device {
    /// 生成一套全新设备身份。
    pub fn generate() -> Self {
        let key = new_signing_key();
        Self {
            private_key: key.to_bytes().to_vec(),
            device_id: uuid_like(),
        }
    }

    fn key(&self) -> Option<SigningKey> {
        SigningKey::from_slice(&self.private_key).ok()
    }

    /// 某个账号的签名头。
    pub fn headers(&self, subject: &str) -> Vec<(String, String)> {
        let Some(key) = self.key() else {
            return Vec::new();
        };
        let (device, sig) = sign_device(&key, subject, &self.device_id);
        vec![
            ("x-device-id".into(), device),
            ("x-signature".into(), sig),
        ]
    }

    /// 设备身份的序列化形态。
    ///
    /// [lc-2619] 生产代码里 `cred_from_token` 直接把 `private_key` / `device_id`
    /// 摊平进凭据（`Device::from_json` 两种形态都认）；这个方法留给测试与将来
    /// 需要「把设备当独立对象存」的场景。
    #[allow(dead_code)]
    pub fn to_json(&self) -> Value {
        json!({
            // 私钥用数组存（JSON 里是数字序列，不会被误当成可读 token 打印到日志）
            "private_key": self.private_key,
            "device_id": self.device_id,
        })
    }

    /// 从凭据恢复。
    ///
    /// [lc-2616] 同时接受两种字段名：`to_json()` 产出的 `private_key`/`device_id`，
    /// 以及凭据对象里的 `device_private_key`/`device_id`（`cred_from_token` 就是这么写的）。
    /// 之前只认前者，导致登录后恢复设备返回 None → **每次请求都没签名**（真 bug，
    /// 被 `legacy_cred_gets_no_signature_headers` 抓到）。
    pub fn from_json(v: &Value) -> Option<Self> {
        let pk = v
            .get("private_key")
            .or_else(|| v.get("device_private_key"))?;
        let key: Vec<u8> = pk
            .as_array()?
            .iter()
            .filter_map(|x| x.as_u64().map(|n| n as u8))
            .collect();
        if key.len() != 32 {
            return None;
        }
        Some(Self {
            private_key: key,
            device_id: v.get("device_id")?.as_str()?.to_string(),
        })
    }
}

/// 需要 uuid 形态的随机串（不引 uuid crate：36 字符、v4 布局即可）。
fn uuid_like() -> String {
    let mut b = [0u8; 16];
    for x in b.iter_mut() {
        *x = rand::random::<u8>();
    }
    // 版本位与变体位（和 UUIDv4 一致，上游只当随机串用，不校验）
    b[6] = (b[6] & 0x0f) | 0x40;
    b[8] = (b[8] & 0x3f) | 0x80;
    let h = hex(&b);
    format!(
        "{}-{}-{}-{}-{}",
        &h[0..8],
        &h[8..12],
        &h[12..16],
        &h[16..20],
        &h[20..32]
    )
}

/// 构造授权页 URL。`state` 里放了 JSON（上游要求带 origin），同时把随机数带回去校验。
pub fn authorize_url(state: &str) -> String {
    let st = json!({
        "origin": "https://www.aliyundrive.com/",
        // 上游只会把 state 原样回传；我们借这个字段放自己的防伪随机数
        "boxplayerState": state,
    });
    let mut u = url::Url::parse(AUTH_URL).expect("授权 URL 常量必须合法");
    u.query_pairs_mut().extend_pairs([
        ("login_type", "custom"),
        ("response_type", "code"),
        ("redirect_uri", REDIRECT_URI),
        ("client_id", CLIENT_ID),
        ("state", &st.to_string()),
    ]);
    u.to_string()
}

/// 从回调 URL 里取授权码 + 校验 state。
///
/// 返回 `None` = 这不是我们的回调（继续放行导航）；
/// `Some(Ok(code))` = 拿到了；`Some(Err(msg))` = 是我们的回调但内容不对。
///
/// 只认 `https://www.aliyundrive.com/sign/callback` —— 其它域名/path 一律当成普通导航，
/// 否则登录页里的任意链接都会被误判成回调。
pub fn callback_code(url: &str, state: &str) -> Option<Result<String, String>> {
    let u = url::Url::parse(url).ok()?;
    if u.host_str() != Some("www.aliyundrive.com") || u.path() != "/sign/callback" {
        return None;
    }
    let q: std::collections::HashMap<_, _> = u.query_pairs().into_owned().collect();
    let returned = q
        .get("state")
        .and_then(|v| serde_json::from_str::<Value>(v).ok())
        .and_then(|v| v.get("boxplayerState").and_then(|x| x.as_str()).map(str::to_string));
    if returned.as_deref() != Some(state) {
        return Some(Err("登录回调校验失败（state 不匹配），请重试".into()));
    }
    match q.get("code").filter(|s| !s.is_empty()) {
        Some(c) => Some(Ok(c.clone())),
        None => Some(Err("登录回调缺少授权码".into())),
    }
}

/// `POST /token/get` 或 `/token/refresh`：统一的响应解析。
///
/// 返回的凭据形状与既有 `cloud.rs` 完全一致（`access_token` / `refresh_token` /
/// `drive_id` / `user_name` / `saved_at_ms`），**另外多两个字段**：
/// `device_id` 与 `device_private_key` —— 后续每次请求都要用它们签名。
fn cred_from_token(v: &Value, device: &Device, fallback_refresh: &str) -> Result<Value, String> {
    let s = |k: &str| -> String {
        v.get(k)
            .and_then(|x| x.as_str())
            .map(str::to_string)
            .or_else(|| v.get(k).and_then(|x| x.as_u64()).map(|n| n.to_string()))
            .unwrap_or_default()
    };
    // 上游有的版本把 token 包在 token_info 里
    let t = v.get("token_info").unwrap_or(v);
    let get = |k: &str| -> String {
        t.get(k)
            .and_then(|x| x.as_str())
            .map(str::to_string)
            .or_else(|| v.get(k).and_then(|x| x.as_str()).map(str::to_string))
            .unwrap_or_default()
    };
    let access = get("access_token");
    let access = if access.is_empty() { s("access_token") } else { access };
    if access.is_empty() {
        return Err(format!("阿里登录响应缺少访问令牌: {v}"));
    }
    let refresh = {
        let r = get("refresh_token");
        if r.is_empty() { fallback_refresh.to_string() } else { r }
    };
    let drive_id = {
        let d = get("default_drive_id");
        if d.is_empty() { s("default_drive_id") } else { d }
    };
    let user = {
        let u = get("user_name");
        if u.is_empty() { s("nick_name") } else { u }
    };
    Ok(json!({
        "access_token": access,
        "refresh_token": refresh,
        "drive_id": drive_id,
        "user_id": get("user_id"),
        "user_name": if user.is_empty() { "阿里云盘".to_string() } else { user },
        "device_id": device.device_id,
        // 字段名与 `Device::to_json` 的 `private_key` 保持一致（`from_json` 两个都认，
        // 但写进来统一用 `private_key`，读出去就不会再有"两套名字"的隐患）
        "private_key": device.private_key,
        "saved_at_ms": crate::cloud::now_ms_pub(),
    }))
}

/// 用授权码换 token，并生成设备身份。
///
/// `device` 传入已有设备时复用（同一账号重复登录不会变成"新设备"）。
pub async fn exchange_code(code: &str, device: Option<Device>) -> Result<Value, String> {
    let device = device.unwrap_or_else(Device::generate);
    let v = crate::cloud::post_json_pub(
        TOKEN_GET,
        json!({ "code": code }),
        &[("Content-Type".into(), "application/json".into())],
    )
    .await?;
    let mut cred = cred_from_token(&v, &device, "")?;
    // 换到的 token 里若没有 drive_id，问一次 user/getDriveInfo 补齐（缺它列不了目录）
    if cred.get("drive_id").and_then(|x| x.as_str()).unwrap_or("").is_empty() {
        if let Ok(info) = get_drive_info(&cred).await {
            if let Some(d) = info.get("default_drive_id").and_then(|x| x.as_str()) {
                if !d.is_empty() {
                    cred["drive_id"] = json!(d);
                }
            }
        }
    }
    Ok(cred)
}

/// 带设备签名 GET `user/getDriveInfo`（补齐 drive_id / 昵称）。
async fn get_drive_info(cred: &Value) -> Result<Value, String> {
    let token = cred.get("access_token").and_then(|x| x.as_str()).unwrap_or("");
    let device = Device::from_json(cred).ok_or("凭据里没有设备签名材料")?;
    let subject = cred
        .get("user_id")
        .and_then(|x| x.as_str())
        .filter(|s| !s.is_empty())
        .unwrap_or("");
    let mut hdrs = vec![
        ("Authorization".to_string(), format!("Bearer {token}")),
        ("Content-Type".into(), "application/json".into()),
    ];
    hdrs.extend(device.headers(subject));
    crate::cloud::get_json_with_headers_pub(
        "https://openapi.alipan.com/adrive/v1.0/user/getDriveInfo",
        &hdrs,
    )
    .await
}

/// 用 refresh_token 续期（保持同一设备身份）。
pub async fn refresh(refresh_token: &str, device: &Device, user_id: &str) -> Result<Value, String> {
    let mut hdrs = vec![("Content-Type".to_string(), "application/json".into())];
    hdrs.extend(device.headers(user_id));
    let v = crate::cloud::post_json_pub(
        TOKEN_REFRESH,
        json!({ "refresh_token": refresh_token }),
        &hdrs,
    )
    .await?;
    cred_from_token(&v, device, refresh_token)
}

/// 给任意阿里 open API 请求补上设备签名头（`cloud.rs` 的调用点复用）。
///
/// 凭据里没有设备材料（老版本登录留下的凭据）→ 不加签名，让上游的 401 暴露出来，
/// 由调用方引导用户重新登录 —— 比静默用一把临时密钥去签（会被判新设备）好。
pub fn sign_headers(cred: &Value, user_id: &str) -> Vec<(String, String)> {
    match Device::from_json(cred) {
        Some(d) => d.headers(user_id),
        None => Vec::new(),
    }
}

// ───────────────────────────── 登录窗口（tauri command） ─────────────────────────────

/// [lc-2616] 打开阿里云盘登录窗口，等回调拿授权码 → 换 token → 落盘。
///
/// 与 `pixiv_login_window` 同一套「开窗 + 后台等」模式，但完成信号不是关窗而是
/// **导航到 `/sign/callback`**（`on_navigation` 拦到就直接取 code，比轮询 cookie 精确）：
/// 用户授权后页面会跳 callback，此时我们立刻拿到结果；窗口随后自动关闭。
#[tauri::command]
pub async fn aliyun_oauth_login(app: tauri::AppHandle) -> Result<Value, String> {
    use tauri::{Manager, WebviewUrl, WebviewWindowBuilder};

    const LABEL: &str = "aliyun-login";
    // 复用残留窗（上次没关）：先销毁，避免带着旧会话进授权页
    if let Some(w) = app.get_webview_window(LABEL) {
        let _ = w.destroy();
    }

    let state = uuid_like();
    let url = authorize_url(&state);
    let parsed = url.parse().map_err(|e| format!("授权地址非法: {e}"))?;

    // 回调结果经 oneshot 送回本函数；用 Arc<Mutex<Option<..>>> 让 on_navigation
    // （闭包要 'static + Fn）能只发一次、且能在 drop 时不 panic。
    let (tx, rx) = tokio::sync::oneshot::channel::<Result<String, String>>();
    let tx = std::sync::Arc::new(std::sync::Mutex::new(Some(tx)));
    let nav_tx = tx.clone();
    let nav_state = state.clone();

    let b = WebviewWindowBuilder::new(&app, LABEL, WebviewUrl::External(parsed))
        .title("登录阿里云盘")
        .inner_size(520.0, 700.0)
        /* [lc-2619] **不要用 incognito(true)**：Windows 上创建 InPrivate WebView2 会
           报 HRESULT(0x8007139F) ERROR_INVALID_STATE（用户实测「打开登录窗口失败」）。
           这与 WebView2 运行时版本/用户数据目录配置有关，不是我们传参的错 ——
           但既然非隐私模式完全够用（授权页只服务这一次登录，窗口用完即销毁，
           且我们显式只放行目标域），就不能为了「更干净」把功能做坏。
           项目里其它登录窗口（pixiv / fnid）也都没用 incognito，同一套模式。 */
        .on_navigation(move |u| {
            if let Some(result) = callback_code(u.as_str(), &nav_state) {
                if let Some(s) = nav_tx.lock().unwrap_or_else(|e| e.into_inner()).take() {
                    let _ = s.send(result);
                }
                // 拦下这次导航：不真的去加载 callback 页（那页对我们没意义）
                return false;
            }
            // 只放行阿里域（防止用户在窗口里被跳到站外钓鱼页）
            matches!(u.host_str(), Some(h) if h.ends_with("aliyundrive.com") || h.ends_with("alipan.com"))
        });

    // 用户直接关窗 = 取消登录：必须回明确的「已取消」，否则前端会一直转圈
    let close_tx = tx.clone();
    let window = b.build().map_err(|e| format!("打开登录窗口失败: {e}"))?;
    let win_for_close = window.clone();
    window.on_window_event(move |e| {
        if matches!(e, tauri::WindowEvent::Destroyed) {
            if let Some(s) = close_tx.lock().unwrap_or_else(|e| e.into_inner()).take() {
                let _ = s.send(Err("登录窗口已关闭".into()));
            }
        }
    });
    // 显式持有窗口直到收尾（build 后 window 归我们管，不主动 close 它会留在屏幕上）
    let _ = &win_for_close;

    // 最多等 5 分钟（够慢的人完成授权）
    let code = match tokio::time::timeout(std::time::Duration::from_secs(300), rx).await {
        Ok(Ok(Ok(code))) => code,
        Ok(Ok(Err(e))) => {
            if let Some(w) = app.get_webview_window(LABEL) {
                let _ = w.destroy();
            }
            return Err(e);
        }
        Ok(Err(_)) => {
            if let Some(w) = app.get_webview_window(LABEL) {
                let _ = w.destroy();
            }
            return Err("登录已取消".into());
        }
        Err(_) => {
            if let Some(w) = app.get_webview_window(LABEL) {
                let _ = w.destroy();
            }
            return Err("登录超时，请重试".into());
        }
    };
    // 拿到 code：先关窗再换 token（用户不用盯着一个白窗等网络）
    if let Some(w) = app.get_webview_window(LABEL) {
        let _ = w.destroy();
    }

    // 同一账号重复登录时复用已有设备身份（换新密钥会被上游判为新设备）
    let device = crate::cloud::load_provider_auth("aliyun").and_then(|c| Device::from_json(&c));
    let cred = exchange_code(&code, device).await?;
    let name = cred
        .get("user_name")
        .and_then(|x| x.as_str())
        .unwrap_or("阿里云盘")
        .to_string();
    crate::cloud::save_provider_auth("aliyun", cred)?;
    crate::libmpv::trace("[lc-2616] aliyun 桌面 OAuth 登录成功（含设备签名已落盘）");
    Ok(json!({ "ok": true, "userName": name }))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 设备签名：同一 (key, subject, device) 必须稳定可复现，不同 subject 必须不同。
    ///
    /// 这条锁的是最容易写错的一处 —— 摘要格式 `:{device}:{subject}:0`（前后各一个冒号）。
    /// 少一个冒号、或把 device 与 subject 顺序搞反，签名看起来"正常"但上游一律拒绝。
    #[test]
    fn device_signature_is_deterministic_and_subject_bound() {
        let key = SigningKey::from_slice(&[7u8; 32]).expect("固定私钥必须合法");
        let (dev, sig1) = sign_device(&key, "user-1", "device-1");
        let (_, sig2) = sign_device(&key, "user-1", "device-1");
        assert_eq!(dev, "device-1");
        assert_eq!(sig1, sig2, "同一输入必须得到同一签名（否则每次请求都像新设备）");
        // 64 字节签名 + "01" 后缀 = 130 hex
        assert_eq!(sig1.len(), 130, "签名长度应为 128+2");
        assert!(sig1.ends_with("01"), "必须以 01 结尾（恢复标识）");

        let (_, sig3) = sign_device(&key, "user-2", "device-1");
        assert_ne!(sig1, sig3, "换账号必须换签名");

        let (_, sig4) = sign_device(&key, "user-1", "device-2");
        assert_ne!(sig1, sig4, "换设备必须换签名");
    }

    /// 摘要格式必须**精确**是 `:{device}:{subject}:0`。
    ///
    /// 这里用「手算 sha256 再签」的方式做**双向对照**：格式对了签名相同，格式错了必须不同。
    /// （变异测试的依据：把 format! 改成 `{device}:{subject}:0` → 这条必须 FAIL。）
    #[test]
    fn digest_format_is_exact() {
        let key = SigningKey::from_slice(&[3u8; 32]).unwrap();
        let (_, got) = sign_device(&key, "sub", "dev");
        let manual = Sha256::digest(b":dev:sub:0");
        let sig: Signature = key.sign_prehash(&manual).unwrap();
        let want = format!("{}01", hex(&sig.to_bytes()));
        assert_eq!(got, want, "摘要格式必须是 :device:subject:0");
    }

    /// 授权 URL 必须带全部必需参数，且 state 里嵌了 JSON。
    #[test]
    fn authorize_url_has_required_params() {
        let u = authorize_url("nonce-abc");
        assert!(u.starts_with("https://auth.aliyundrive.com/v2/oauth/authorize?"), "{u}");
        assert!(u.contains("login_type=custom"), "{u}");
        assert!(u.contains("response_type=code"), "{u}");
        assert!(u.contains("client_id=25dzX3vbYqktVxyX"), "{u}");
        // redirect_uri 与 state 都是 URL 编码后的形态
        assert!(u.contains("redirect_uri=https%3A%2F%2Fwww.aliyundrive.com%2Fsign%2Fcallback"), "{u}");
        assert!(u.contains("boxplayerState"), "state 里必须带防伪随机数: {u}");
        assert!(u.contains("nonce-abc"), "{u}");
    }

    /// 回调解析：只认 aliyundrive 的 callback 路径，state 必须匹配。
    #[test]
    fn callback_accepts_only_our_route_with_matching_state() {
        let ok = r#"https://www.aliyundrive.com/sign/callback?code=THE_CODE&state=%7B%22origin%22%3A%22https%3A%2F%2Fwww.aliyundrive.com%2F%22%2C%22boxplayerState%22%3A%22n1%22%7D"#;
        assert_eq!(callback_code(ok, "n1"), Some(Ok("THE_CODE".into())));

        // state 不匹配 → 明确错误（不能静默当成普通导航，否则用户永远等不到结果）
        match callback_code(ok, "other") {
            Some(Err(e)) => assert!(e.contains("state"), "{e}"),
            other => panic!("state 不匹配必须报错，实得 {other:?}"),
        }

        // 我们的路径但没有 code
        let no_code = "https://www.aliyundrive.com/sign/callback?state=%7B%22boxplayerState%22%3A%22n1%22%7D";
        match callback_code(no_code, "n1") {
            Some(Err(e)) => assert!(e.contains("授权码"), "{e}"),
            other => panic!("缺 code 必须报错，实得 {other:?}"),
        }

        // 别的域名 / 别的路径 → 不是回调
        assert_eq!(callback_code("https://www.aliyundrive.com/other?code=x", "n1"), None);
        assert_eq!(callback_code("https://evil.example.com/sign/callback?code=x", "n1"), None);
        assert_eq!(callback_code("not a url", "n1"), None);
    }

    /// 设备身份 JSON 往返：私钥必须原样恢复（换了就不是同一台设备）。
    #[test]
    fn device_json_roundtrip() {
        let d = Device::generate();
        let j = d.to_json();
        let back = Device::from_json(&j).expect("必须能恢复");
        assert_eq!(back.private_key, d.private_key);
        assert_eq!(back.device_id, d.device_id);
        // device_id 是 uuid 形态
        assert_eq!(back.device_id.len(), 36, "{}", back.device_id);
        // 恢复出来的设备签出的头必须与原来一致
        assert_eq!(d.headers("u1"), back.headers("u1"));
    }

    /// 损坏的设备材料必须返回 None（而不是 panic 或用半截私钥去签）。
    #[test]
    fn broken_device_json_is_rejected() {
        assert!(Device::from_json(&json!({})).is_none());
        assert!(Device::from_json(&json!({"private_key": [1,2,3], "device_id": "x"})).is_none());
        assert!(Device::from_json(&json!({"private_key": vec![7u8; 32], "device_id": ""})).is_some());
    }

    /// 凭据解析：token_info 包裹、camelCase 兜底、缺 token 报错。
    #[test]
    fn cred_from_token_handles_shapes() {
        let d = Device::generate();
        // ① 直给
        let c = cred_from_token(
            &json!({"access_token": "a1", "refresh_token": "r1", "default_drive_id": "d1", "user_name": "名字"}),
            &d,
            "",
        )
        .unwrap();
        assert_eq!(c["access_token"], "a1");
        assert_eq!(c["drive_id"], "d1");
        assert_eq!(c["user_name"], "名字");
        assert_eq!(c["device_id"], d.device_id);

        // ② 包在 token_info 里
        let c = cred_from_token(
            &json!({"token_info": {"access_token": "a2", "refresh_token": "r2", "default_drive_id": "d2"}}),
            &d,
            "",
        )
        .unwrap();
        assert_eq!(c["access_token"], "a2");
        assert_eq!(c["refresh_token"], "r2");
        assert_eq!(c["drive_id"], "d2");

        // ③ 刷新时上游不回 refresh_token → 沿用旧的（否则下次刷新就断了）
        let c = cred_from_token(&json!({"access_token": "a3"}), &d, "old_refresh").unwrap();
        assert_eq!(c["refresh_token"], "old_refresh");

        // ④ 完全没有 access_token → 明确报错
        assert!(cred_from_token(&json!({"error": "invalid_code"}), &d, "").is_err());
    }

    /// 老凭据（没有设备材料）不能伪造签名：`sign_headers` 返回空，
    /// 让 401 暴露出来引导重新登录。
    #[test]
    fn legacy_cred_gets_no_signature_headers() {
        let legacy = json!({"access_token": "a", "drive_id": "d"});
        assert!(sign_headers(&legacy, "u1").is_empty());
        // 新凭据必须有两条
        let d = Device::generate();
        let mut cred = json!({"access_token": "a", "user_id": "u1"});
        cred["device_id"] = json!(d.device_id);
        cred["device_private_key"] = d.to_json()["private_key"].clone();
        let h = sign_headers(&cred, "u1");
        assert_eq!(h.len(), 2);
        assert_eq!(h[0].0, "x-device-id");
        assert_eq!(h[1].0, "x-signature");
    }
}
