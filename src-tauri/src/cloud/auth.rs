//! 多云盘厂商清单、登录态查询、Cookie 登录、登出与各厂商扫码认证流程。

use super::core::*;
use base64::{engine::general_purpose::STANDARD, Engine};
use serde_json::{json, Value};
use std::time::Duration;
use tauri::AppHandle;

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
    crate::cloud_library::clear_provider_index(&provider);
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
pub(super) struct QrState {
    pub(super) provider: String,
    pub(super) data: Value,
    pub(super) exp_ms: u64,
    /// [lc-2231] 扫码期间上游下发的会话 Cookie（夸克 `_UP_*`、百度 `BAIDUID`…）。
    /// 必须跟着状态串在 start → poll 之间传递：它们只活在这几十秒里，
    /// 丢掉就会「手机点了确认，桌面报错换不到凭据」。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(super) jar: Option<Value>,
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
pub(super) const QR_EXPIRED_MSG: &str = "二维码已过期，请刷新";

impl QrState {
    pub(super) fn pack(&self) -> String {
        STANDARD.encode(serde_json::to_string(self).unwrap_or_default().as_bytes())
    }
    pub(super) fn unpack(s: &str) -> Result<QrState, String> {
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
pub(super) async fn poll_provider(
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
pub(super) fn baidu_confirm_v(v: &Value) -> Option<String> {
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

