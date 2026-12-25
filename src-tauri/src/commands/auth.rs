//! 飞牛账号登录、会话校验、运行期探针与自动重登命令层（从 lib.rs 拆出）。

use crate::{access_code, config, fnapi, AppState};
use config::Config;
use serde_json::{json, Value};
use tauri::{AppHandle, State};

// ───────────────────────── 登录 / 会话 ─────────────────────────

/// [lc-2121] 登录失败冷却（按 `server|username` 记最近一次 -15 的时刻）。
/// 目的只有一个：**阻止客户端把账号试到封禁**。飞牛对连续密码错误会临时封禁账号，
/// 封禁期间即使密码正确也一律 -15 —— 用户看到的就是「更新后怎么都登不进去」。
///
/// 键 = `server|username`，值 = (失败时刻, 失败时用的密码指纹)。**指纹参与判定**：
/// 用户改了密码立刻放行（那正是我们要引导的动作），只有「同一份凭据连点」才被挡。
static LOGIN_FAIL_AT: std::sync::OnceLock<
    std::sync::Mutex<std::collections::HashMap<String, (std::time::Instant, u64)>>,
> = std::sync::OnceLock::new();
fn login_fail_map(
) -> &'static std::sync::Mutex<std::collections::HashMap<String, (std::time::Instant, u64)>> {
    LOGIN_FAIL_AT.get_or_init(|| std::sync::Mutex::new(std::collections::HashMap::new()))
}
/// 密码指纹：只需判断「是不是同一份凭据」，不用于安全用途。
pub(crate) fn pw_fingerprint(pw: &str) -> u64 {
    use std::hash::{Hash, Hasher};
    let mut h = std::collections::hash_map::DefaultHasher::new();
    pw.hash(&mut h);
    h.finish()
}
/// 冷却时长：30 秒足够让用户核对一次密码，又不至于像「2 分钟」那样劝退。
pub(crate) const LOGIN_COOLDOWN_SECS: u64 = 30;

/// 登录冷却键：统一按归一化服务器地址（全角冒号/首尾空白/去路径/补 http:// + 小写）
/// 与裁剪后的用户名构造，确保用户输入 `192.168.3.8:5666` 与端口探测/归一化后的
/// `http://192.168.3.8:5666` 在读写冷却表时始终命中同一个键。
pub(crate) fn login_cooldown_key(server: &str, username: &str) -> String {
    let norm = fnapi::normalize_server(server).to_ascii_lowercase();
    format!("{}|{}", norm.trim_end_matches('/'), username.trim())
}

/// 检查指定冷却键列表是否命中同凭据冷却；命中返回剩余等待秒数，过期或密码已改则自动清理。
pub(crate) fn check_login_cooldown(
    map: &mut std::collections::HashMap<String, (std::time::Instant, u64)>,
    keys: &[&str],
    fp: u64,
    now: std::time::Instant,
) -> Result<(), u64> {
    let mut blocked_remaining: Option<u64> = None;
    let mut stale_keys: Vec<String> = Vec::new();
    for &key in keys {
        if let Some((t, last_fp)) = map.get(key).copied() {
            let waited = now.saturating_duration_since(t).as_secs();
            if waited < LOGIN_COOLDOWN_SECS && last_fp == fp {
                let rem = LOGIN_COOLDOWN_SECS - waited;
                blocked_remaining = Some(blocked_remaining.map_or(rem, |prev| prev.max(rem)));
            } else {
                stale_keys.push(key.to_string());
            }
        }
    }
    for k in stale_keys {
        map.remove(&k);
    }
    match blocked_remaining {
        Some(rem) => Err(rem),
        None => Ok(()),
    }
}

/// 写入 `-15` 登录失败冷却（同时覆盖原始归一化键与探测/重定向后的最终键）。
pub(crate) fn record_login_cooldown(
    map: &mut std::collections::HashMap<String, (std::time::Instant, u64)>,
    keys: &[&str],
    fp: u64,
    now: std::time::Instant,
) {
    for &key in keys {
        if !key.is_empty() {
            map.insert(key.to_string(), (now, fp));
        }
    }
}

/// 登录成功后清空关联的失败冷却记录。
pub(crate) fn clear_login_cooldown(
    map: &mut std::collections::HashMap<String, (std::time::Instant, u64)>,
    keys: &[&str],
) {
    for &key in keys {
        map.remove(key);
    }
}

/// 当前配置是否具备可调用飞牛 API 的有效会话（server 与 token 均非空）。
pub(crate) fn has_fnos_session(server: &str, token: &str) -> bool {
    !server.trim().is_empty() && !token.trim().is_empty()
}

/// 把 `fnapi::call_inner` 透出的原始业务错误串（`HTTP 200 code=-15: Password Incorrect` 之类）
/// 翻译成用户能看懂的登录提示。飞牛错误码见 fnOS 影视接口：
///   -15 PasswordIncorrect / -6 账号不存在 / -1 参数非法 / 5000 invalid sign。
/// 未识别的码原样返回（保留排查信息，不吞细节）。
pub(crate) fn friendly_login_error(raw: &str) -> String {
    let has = |c: &str| raw.contains(c);
    if has("code=-15") {
        // 飞牛对 -15 只有一句 `Password Incorrect`，**它本身不区分「密码错」和「被节流锁定」**
        // （锁定态体现在 manager/user/list 的 is_banned/banned_until，我们并没有查询它）。
        //
        // [lc-2121] 旧文案是「密码错误，或账号因多次登录失败被临时锁定……请等待约 2 分钟后再试」，
        // 它把两种完全不同的原因混在一句里，且隐含「等一下就好」——实测最坏后果是：
        // 用户密码确实错了 → 被引导反复试 → 触发/延长飞牛按账号的失败节流 → 连正确的密码
        // 也开始报 -15（"更新后无法登录" 的多例都是这条链）。所以这里改为：
        //   · 明确首选动作是**核对密码**（多数情况就是密码问题，尤其刚改过 NAS 密码）；
        //   · 明确「不要连续重试」，并给出确定性的等待时长；
        //   · 附上原始错误码，便于用户反馈时定位。
        return format!(
            "登录被拒绝（{}）。请先核对密码是否正确（NAS 网页端改过密码时要填新密码）。\
如果密码确认无误，可能是短时间内失败次数过多触发了飞牛账号节流：请停止尝试，等待约 10 分钟后再试一次，不要连续点击登录。",
            raw
        );
    }
    if has("code=-6") {
        return "账号不存在或未找到，请检查用户名。".to_string();
    }
    if has("code=-1") {
        return "用户名或密码格式不正确，请检查后重试。".to_string();
    }
    if has("code=5000") {
        return "请求签名失效，请重试。".to_string();
    }
    if has("HTTP 502") || has("HTTP 503") || has("HTTP 504") || has("网关/代理不可达") {
        return "无法连接到飞牛影视服务（HTTP 502/503/504 网关错误），请检查 NAS 是否在线、端口是否正确，以及 Tailscale/局域网连通状态。".to_string();
    }
    // 访问码门禁：接口被网关拦成门户 HTML（不是 JSON）。
    if has("返回了网页") || has("返回非 JSON") {
        return "登录被访问码门禁拦截（服务器返回网页）。请在登录页填写「访问码」后重试。".to_string();
    }
    raw.to_string()
}

/// 发起登录，返回登录响应 JSON（含 token）。
///
/// 与飞牛官方客户端（FlyNarwhal `login_view_model.dart`）、Fntv-Plus、本项目 Go 代理
/// 完全一致：`POST /v/api/v1/login`，body `{ app_name:"trimemedia-web", username,
/// password: **明文** }`（非明文密码在后端做 hash，客户端发原文）。
///
/// [lc-1876] 回归 v1 明文。曾一度改成「≥0.9.5 走 /v/api/v2/user/loginByPassword +
/// SHA-256」，但实测：① 该 v2 接口对 sha256 一律回 `-15 Password Incorrect`（不是 -1，
/// 说明它把这串当成密码比对了，算法根本不匹配）；② 旧版 fallback 判定用
/// `e.contains("code=-1")`，而 `code=-15` 恰好包含子串 `code=-1`，于是每次点登录都会
/// 先发 v2 再误判回退发一次 v1 明文——一次点击打两次，短时间内触发飞牛「多次登录失败
/// 临时封禁」，封禁期内即使密码正确也一律 -15。这就是「网页/官方 App 能登、本客户端
/// 一直报密码错」的真正成因。官方客户端至今仍是 v1 明文，故回退到单次明文登录。
async fn request_login_token(
    client: &fnapi::FnClient,
    server: &str,
    username: &str,
    password: &str,
) -> Result<Value, String> {
    let res = client
        .call(
            server,
            "/v/api/v1/login",
            "POST",
            "",
            Some(json!({ "app_name": "trimemedia-web", "username": username, "password": password })),
        )
        .await;
    if let Err(ref e) = res {
        crate::libmpv::trace(&format!("[login] v1 明文登录失败 (server={server}): {e}"));
    }
    res
}

#[tauri::command]
pub async fn login(
    app: AppHandle,
    state: State<'_, AppState>,
    server: String,
    username: String,
    password: String,
    access_code: Option<String>,
) -> Result<Value, String> {
    let raw = server.trim().to_string();
    let username = username.trim().to_string();
    if raw.is_empty() || username.is_empty() || password.is_empty() {
        return Err("请提供完整的登录信息。".into());
    }

    // [lc-2121] 本地失败节流闸门：飞牛对同一账号的连续密码错误会**临时封禁**
    // （封禁期间即使密码正确也一律 -15），一旦撞上就是「更新后一直登不进去」的体验。
    // 因此把「连续失败」管在客户端这一侧：**同一份凭据**在 -15 之后 30 秒内不再放行，
    // 逼用户停下来核对密码，而不是点在同一个封禁窗口里反复重试。
    // 密码一改就立刻放行（这正是我们要引导的动作）；不同账号互不影响；成功即清零。
    // 冷却键统一经 `login_cooldown_key` 归一化，避免用户输入 `192.168.3.8:5666` 与
    // 写入时的 `http://192.168.3.8:5666` 键不一致导致冷却失效。
    let fp = pw_fingerprint(&password);
    let raw_key = login_cooldown_key(&raw, &username);
    {
        let mut map = login_fail_map().lock().unwrap_or_else(|e| e.into_inner());
        if let Err(rem) = check_login_cooldown(&mut map, &[raw_key.as_str()], fp, std::time::Instant::now()) {
            return Err(format!(
                "刚才用同一份密码登录失败过，请先核对密码再试。为避免触发飞牛账号临时封禁，若密码确认无误请等待 {} 秒后再试一次（不要连续点击）。",
                rem
            ));
        }
    }

    // [端口探测] 对齐旧项目 auth.ts：裸填私有 IP 且未带端口时，试 fnOS 常见端口。
    let mut server = match fnapi::detect_fn_os_port(&raw).await {
        Some(port) => {
            let stripped = raw.replace('：', ":");
            let stripped = stripped
                .trim_start_matches("http://")
                .trim_start_matches("https://");
            let host = stripped.split('/').next().unwrap_or("").split(':').next().unwrap_or("");
            format!("http://{host}:{port}")
        }
        None => fnapi::normalize_server(&raw),
    };

    // [访问码] 与旧项目一致：非空时先向 fnOS 网关 /access_code_verify 预验证并建立会话；
    // 网关授权 Cookie 由 fnapi 的进程内会话表携带到后续登录/API 请求。
    let access_code = access_code.unwrap_or_default().trim().to_string();
    if !access_code.is_empty() {
        match access_code::establish(&server, &access_code).await {
            Ok(resolved) if !resolved.is_empty() => server = resolved,
            Ok(_) => {}
            Err(access_code::AccessCodeError::Rejected) => {
                return Err("访问码错误，请检查后重试。".into());
            }
            Err(access_code::AccessCodeError::Network(e)) => {
                return Err(format!(
                    "无法连接到访问码验证服务，请检查地址、证书或网络连接。（{e}）"
                ));
            }
        }
    }

    // 端口探测或访问码重定向可能改写最终地址：若与初始归一化键不同，发登录请求前再复核一次。
    let final_key = login_cooldown_key(&server, &username);
    if final_key != raw_key {
        let mut map = login_fail_map().lock().unwrap_or_else(|e| e.into_inner());
        if let Err(rem) = check_login_cooldown(
            &mut map,
            &[raw_key.as_str(), final_key.as_str()],
            fp,
            std::time::Instant::now(),
        ) {
            return Err(format!(
                "刚才用同一份密码登录失败过，请先核对密码再试。为避免触发飞牛账号临时封禁，若密码确认无误请等待 {} 秒后再试一次（不要连续点击）。",
                rem
            ));
        }
    }

    let client = fnapi::new_client();
    let data = match request_login_token(&client, &server, &username, &password).await {
        Ok(d) => {
            // 成功：清掉失败记录（初始输入键与最终地址键一并清理）
            let mut map = login_fail_map().lock().unwrap_or_else(|e| e.into_inner());
            clear_login_cooldown(&mut map, &[raw_key.as_str(), final_key.as_str()]);
            d
        }
        // 业务错误码（-15 密码错/临时锁定 / -6 账号不存在 / 门禁 HTML 等）统一翻成用户可读提示，
        // 不再把 `HTTP 200 code=-15: Password Incorrect` 这种原始串直接抛给前端。
        Err(e) => {
            // [lc-2121] **只对 -15 计冷却**：那是密码相关（含飞牛节流）的码，最怕反复重试；
            // -6/-1/5000/网络类不涉及账号节流，不该拖住用户。
            if e.contains("code=-15") {
                let mut map = login_fail_map().lock().unwrap_or_else(|e| e.into_inner());
                record_login_cooldown(
                    &mut map,
                    &[raw_key.as_str(), final_key.as_str()],
                    fp,
                    std::time::Instant::now(),
                );
            }
            return Err(friendly_login_error(&e));
        }
    };
    let token = data
        .get("token")
        .and_then(|t| t.as_str())
        .ok_or_else(|| "登录响应缺少 token".to_string())?
        .to_string();

    // 固化真实基址：80 端口会把 API 302 到实际端口（如 :17777），图片/播放都依赖它
    let server = client.resolve_final_base(&server, &token).await;

    let mut cfg = state.config.read().await.clone();
    cfg.server = server;
    cfg.username = username;
    cfg.token = token;
    cfg.access_code = access_code;
    config::save(&app, &cfg).await?;
    *state.config.write().await = cfg.clone();
    Ok(json!({ "ok": true }))
}

#[tauri::command]
pub async fn logout(app: AppHandle, state: State<'_, AppState>) -> Result<(), String> {
    // [lc-1623] 退出登录 = **只清飞牛侧**（会话 token），绝不动 `bgm_token` 与任何 BGM 追番状态：
    //   BGM 的登录态是独立的（cfg.bgm_token，见 bgm_account.rs），它的绑定/解绑只由
    //   bgm_account_bind / bgm_account_unbind 触发 —— 飞牛退出不该牵连它。
    // [lc-autologin] 退出必须「清干净鉴权字段」，否则重启会被静默重登绕过开关：
    //   · token：会话凭据，清空；
    //   · password：记住的密码，清空（否则登录页会拿它静默重登，退出等于没退）；
    //   · auto_login：关掉（退出后本就不该自动登录）。
    //   仅保留 server / username 供重新登录预填与「曾配置过」路由信号；访问码 access_code
    //   属网关配置不参与自动登录，保留以免用户重登时还得再找一次访问码。
    let mut cfg = state.config.read().await.clone();
    cfg.token = String::new();
    cfg.password = String::new();
    cfg.auto_login = false;
    config::save(&app, &cfg).await?;
    *state.config.write().await = cfg;
    Ok(())
}

#[tauri::command]
pub async fn check_session(state: State<'_, AppState>, app: AppHandle) -> Result<Value, String> {
    let mut cfg = state.config.read().await.clone();
    if cfg.token.is_empty() || cfg.server.is_empty() {
        return Err("未登录".into());
    }
    // [lc-autologin] 「自动登录」关闭时，不跨重启恢复持久化会话：
    //   即使 config.json 里还留着上次登录的 token，启动也必须停在登录页重新输入账号密码。
    //   token 只代表「本次会话凭据」，是否跨重启复用由 auto_login 决定 ——
    //   原实现只看 token 是否存在，导致「关了自动登录仍然自动进首页」。
    if !cfg.auto_login {
        return Err("已关闭自动登录，请在登录页重新登录。".into());
    }
    // [访问码] 对齐旧项目 winctrl.setupCookieRestore：启动时用持久化访问码重建网关会话。
    // 进程内 Cookie 表随重启清空，不重建的话已开访问码的服务器会把 /user/info 拦成门户 HTML。
    // 被拒绝 → 会话不可用，回登录页；网络失败 → 同样回登录页（登录页会回填访问码，点一次登录即可）。
    if !cfg.access_code.is_empty() {
        match access_code::establish(&cfg.server, &cfg.access_code).await {
            Ok(base) if !base.is_empty() && base != cfg.server => {
                cfg.server = base;
                let _ = config::save(&app, &cfg).await;
                *state.config.write().await = cfg.clone();
            }
            Ok(_) => {}
            Err(access_code::AccessCodeError::Rejected) => {
                return Err("访问码错误，请检查后重试。".into());
            }
            Err(access_code::AccessCodeError::Network(e)) => {
                return Err(format!("访问码会话重建失败：{e}"));
            }
        }
    }
    let client = fnapi::new_client();
    let data = client
        .call(&cfg.server, "/v/api/v1/user/info", "GET", &cfg.token, None)
        .await?;
    // 会话有效时顺手把重定向后的真实基址固化（老配置可能还停在 80 端口）
    let final_base = client.resolve_final_base(&cfg.server, &cfg.token).await;
    if final_base != cfg.server {
        cfg.server = final_base;
        let _ = config::save(&app, &cfg);
        *state.config.write().await = cfg;
    }
    Ok(data)
}

/// [lc-1993] 运行期会话探针：**不走** `check_session` 的启动策略（auto_login 开关、
/// 访问码重建都对运行中的会话无意义），只做一次 `/user/info` 鉴权探测。
/// 首页收到「登录已过期」时先用它分流：
///   · 通过 → 刚才只是单接口/网络偶发抖动，静默重拉首页即可；
///   · 失败 → 会话确实失效，跳登录页（登录页仍会按记住的密码静默重登一次）。
#[tauri::command]
pub async fn probe_session(state: State<'_, AppState>) -> Result<(), String> {
    let cfg = state.config.read().await.clone();
    if cfg.token.is_empty() || cfg.server.is_empty() {
        return Err(fnapi::ERR_AUTH_EXPIRED.to_string());
    }
    let client = fnapi::new_client();
    client
        .call(&cfg.server, "/v/api/v1/user/info", "GET", &cfg.token, None)
        .await
        .map(|_| ())
}


// 需要回看请用 git 历史（lc-105 及之前）。

/// [lc-102] 静默重登 —— 等价于主仓库 Electron 版播放前的 `refreshSessionCookie`（media.ts:537）。
/// 差别只在凭据来源：它从 Electron 的 `persist:fntv` 会话里读 Cookie 塞进代理 URL；
/// 我们没有那个会话，但配置文件里存着账号密码（含「记住密码/自动登录」）⇒ 直接重登拿新 token，
/// 新 token 会写回配置并用于后续代理 URL 的 `cookie=Trim-MC-token=...` 参数。
pub(crate) async fn relogin(app: &AppHandle, cfg: &Config) -> Result<Config, String> {
    let client = fnapi::new_client();
    let server = fnapi::normalize_server(&cfg.server);
    let data = request_login_token(&client, &server, cfg.username.trim(), &cfg.password)
        .await
        .map_err(|e| friendly_login_error(&e))?;
    let token = data
        .get("token")
        .and_then(|t| t.as_str())
        .ok_or("重登响应缺少 token")?
        .to_string();
    let server = client.resolve_final_base(&server, &token).await;
    let mut c = cfg.clone();
    c.server = server;
    c.token = token;
    config::save(app, &c).await?;
    Ok(c)
}
