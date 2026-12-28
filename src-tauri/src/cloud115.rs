//! [lc-1779] 115 网盘直连：扫码登录 + 文件浏览 + 播放（直链优先，不兼容编码走
//! `115.com/api/video/m3u8` **服务端转码 HLS**，本地零转码 CPU）。
//!
//! 端点口径来自 LumiPlayer 2.2.1 逆向（direct_cloud.rs 的字符串证据）+ 115 web 端公开行为：
//!   · 扫码：qrcodeapi.115.com/api/1.0/web/1.0/{token,qrcode,status}
//!           → passportapi.115.com/app/1.0/web/1.0/login/qrcode 抓 Set-Cookie（UID/CID/SEID）
//!   · 列表：aps.115.com/natsort/files.php（UA 带 115Browser 标识；pickcode = 字段 pc）
//!   · 直链：webapi.115.com/files/download?pickcode=…（JSON 带 url / 302 Location 两种形态）
//!   · 转码：115.com/api/video/m3u8?pickcode=…（返回 .m3u8?definition=… 的 HLS 地址）
//!
//! 安全口径：Cookie 只落本机 `app_data_dir/cloud115.json`（与登录凭据同级待遇），
//! 绝不入库、不进日志；未登录调用一律明确报错而不是空转。
//!
//! 与 fnOS 播放链路的关系：不走 Go 代理、不回传飞牛进度（同直播直链口径），
//! 播放历史也不落本机记录（115 条目没有 fnOS guid，记录页点开无法回放——
//! 等后续做统一「云盘来源」记录时再接入）。

use serde_json::{json, Value};
use std::time::Duration;
use tauri::{AppHandle, Emitter};

/// 115 对 web 端口有 UA 校验的接口（aps/proapi）认 "115Browser" 标识；
/// qrcodeapi/webapi 较宽松，统一带上无害。
pub(crate) const UA_115: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) 115Browser/27.0.5.7 Chrome/122.0.0.0 Safari/537.36";

const LIST_LIMIT: usize = 100;

// ───────────────────────── Cookie 存取（app_data_dir/cloud115.json） ─────────────────────────

#[derive(serde::Serialize, serde::Deserialize, Clone)]
pub(crate) struct CookieJar {
    pub(crate) uid: String,
    pub(crate) cid: String,
    pub(crate) seid: String,
    user_name: String,
    saved_at_ms: u64,
}

/// [lc-1811] 路径改走全局快照（续签代理无 AppHandle，与 cloud.rs 同一来源）。
fn jar_path() -> Option<std::path::PathBuf> {
    crate::cloud::app_data_dir().map(|d| d.join("cloud115.json"))
}

pub(crate) fn load_jar() -> Option<CookieJar> {
    let p = jar_path()?;
    let s = std::fs::read_to_string(p).ok()?;
    let j: CookieJar = serde_json::from_str(&s).ok()?;
    if j.uid.is_empty() || j.cid.is_empty() || j.seid.is_empty() {
        return None;
    }
    Some(j)
}

fn save_jar(jar: &CookieJar) -> Result<(), String> {
    let p = jar_path().ok_or("app_data_dir 未初始化")?;
    if let Some(dir) = p.parent() {
        std::fs::create_dir_all(dir).map_err(|e| format!("创建配置目录失败: {e}"))?;
    }
    let s = serde_json::to_string_pretty(jar).map_err(|e| format!("序列化 Cookie 失败: {e}"))?;
    std::fs::write(&p, s).map_err(|e| format!("写 Cookie 文件失败: {e}"))
}

fn require_jar() -> Result<CookieJar, String> {
    load_jar().ok_or_else(|| "未登录 115（请先扫码）".into())
}

fn cookie_header(jar: &CookieJar) -> String {
    format!("UID={}; CID={}; SEID={}", jar.uid, jar.cid, jar.seid)
}

// ───────────────────────── HTTP ─────────────────────────

fn client() -> &'static reqwest::Client {
    static CLIENT: std::sync::OnceLock<reqwest::Client> = std::sync::OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent(UA_115)
            .connect_timeout(Duration::from_secs(8))
            .timeout(Duration::from_secs(20))
            .build()
            .expect("cloud115 http client")
    })
}

/// 不跟随重定向的专用 client（直链接口 302 = Location 即答案，跟丢就没线索了）。
fn client_noredir() -> &'static reqwest::Client {
    static CLIENT: std::sync::OnceLock<reqwest::Client> = std::sync::OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent(UA_115)
            .redirect(reqwest::redirect::Policy::none())
            .connect_timeout(Duration::from_secs(8))
            .timeout(Duration::from_secs(20))
            .build()
            .expect("cloud115 noredir http client")
    })
}

async fn get_json_with_cookie(url: &str, jar: &CookieJar) -> Result<Value, String> {
    let resp = client()
        .get(url)
        .header(reqwest::header::COOKIE, cookie_header(jar))
        .header(reqwest::header::REFERER, "https://115.com/")
        .send()
        .await
        .map_err(|e| format!("115 请求失败: {e}"))?;
    let status = resp.status();
    let text = resp.text().await.map_err(|e| format!("115 响应读取失败: {e}"))?;
    if !status.is_success() {
        // 405/403 通常是 Cookie 失效
        return Err(format!("115 上游 {}（Cookie 可能已失效，请重新扫码）", status.as_u16()));
    }
    serde_json::from_str(&text)
        .map_err(|_| format!("115 返回了非 JSON 内容（登录态可能已失效）：{}", text.chars().take(120).collect::<String>()))
}

// ───────────────────────── 登录（扫码） ─────────────────────────

/// 开始扫码：返回二维码图片 URL（前端 <img> 直显）+ 轮询三元组。
/// 实测（2026-10）：必须 **GET**（POST 一律 302 到 www.115.com）；响应 data 里
/// 直接带 qrcode 图片地址；time 是数字（str/i64 两种都兼容）。
///
/// [lc-2619] **URL 必须带尾部斜杠**：`/api/1.0/web/1.0/token/`。
/// 不带斜杠虽然也回 200，但和原项目（boxplayer `pan115-qrcode-login.ts`，
/// 开源生态 AList/115driver/p115client 同口径）走的是不同路由分支。
/// 统一到有斜杠的形态，避免上游哪天把无斜杠那条关掉。
#[tauri::command]
pub async fn cloud115_qr_start() -> Result<Value, String> {
    let resp = client()
        .get("https://qrcodeapi.115.com/api/1.0/web/1.0/token/")
        .header("Referer", "https://115.com/")
        .header("Accept", "application/json, text/plain, */*")
        .send()
        .await
        .map_err(|e| format!("获取二维码 token 失败: {e}"))?;
    let v: Value = resp.json().await.map_err(|e| format!("解析 token 响应失败: {e}"))?;
    let d = v.get("data").ok_or("token 响应缺 data")?;
    let field = |name: &str| -> String {
        d.get(name)
            .and_then(|x| {
                x.as_str()
                    .map(|s| s.to_string())
                    .or_else(|| x.as_i64().map(|n| n.to_string()))
            })
            .unwrap_or_default()
    };
    let uid = field("uid");
    let time = field("time");
    let sign = field("sign");
    if uid.is_empty() || time.is_empty() || sign.is_empty() {
        return Err(format!("token 响应字段不齐: {v}"));
    }
    /* 二维码：优先用上游给的 `qrcode` 内容（`https://115.com/scan/dg-<uid>`）本地渲染 SVG。
       [lc-2619] 旧实现让前端 `<img>` 直指 `qrcodeapi.../qrcode?uid=` 拿 PNG，
       多一个上游依赖；原项目是拿内容本地渲染，少一次网络往返、也不会被图片端点限流。 */
    let content = {
        let c = field("qrcode");
        if c.is_empty() {
            format!("https://115.com/scan/dg-{uid}")
        } else {
            c
        }
    };
    let exp_ms = now_ms() + crate::cloud::QR_TTL_MS;
    Ok(json!({
        "qrcode": crate::cloud::qr_svg_data_uri(&content)?,
        "content": content,
        "uid": uid,
        "time": time,
        "sign": sign,
        "expiresAtMs": exp_ms,
        "ttlMs": crate::cloud::QR_TTL_MS,
    }))
}

/// 轮询扫码状态。status：0=待扫码 1=已扫待确认 2=已确认（此时完成登录并落盘 Cookie）
/// 3=二维码已过期（上游 code 90033，前端应自动换码）。
#[tauri::command]
pub async fn cloud115_qr_poll(
    _app: AppHandle,
    uid: String,
    time: String,
    sign: String,
) -> Result<Value, String> {
    let (status, cookies) = qr_poll_core(&uid, &time, &sign).await?;
    // [lc-1903] 只打「有变化」的状态（0=待扫码每 2s 一拍，不刷屏）；不打 Cookie
    if status != 0 {
        crate::libmpv::trace(&format!("[lc-1903] 115 qr_poll status={status}"));
    }
    if status != 2 {
        // status=3：上游明确说过期（code 90033），前端据此自动换一张码
        let expired = status == crate::cloud::QR_EXPIRED;
        return Ok(json!({ "status": status, "expired": expired, "ok": false }));
    }
    let (uid_c, cid_c, seid_c, user_name) =
        cookies.ok_or("扫码已确认但未取回 Cookie（内部状态不一致）")?;
    let jar = CookieJar {
        uid: uid_c,
        cid: cid_c,
        seid: seid_c,
        user_name,
        saved_at_ms: now_ms(),
    };
    save_jar(&jar)?;
    crate::libmpv::trace("[lc-1903] 115 登录 Cookie 已落盘");
    Ok(json!({ "status": 2, "ok": true, "userName": jar.user_name }))
}

/// 115 status 响应 → 内部状态：0=待扫码 1=已扫待确认 2=已确认 3=已过期。
///
/// ## [lc-2619] 两个端点响应形态不同，都要认
///
/// `/get/status/`（原项目口径，现在的主路径）：
///   · 未扫码：`{"state":1,"code":0,"data":{}}` —— **`data.status` 缺省就是待扫码**
///   · 已扫码：`data.status=1`；已确认：`data.status=2`；过期：`data.status` 为负
///
/// `/api/1.0/web/1.0/status`（旧端点，保留兼容）：
///   · 未扫码 `code=90038`；过期 `code=90033`；确认时带 `data.status`
///
/// **关键**：不能把「`data.status` 缺省 + `state:true`」当已确认 ——
/// `/get/status/` 在**待扫码**时就回 `state:1, data:{}`。旧实现那句
/// `if state == true { 2 }` 会让待扫码立刻变成「已确认」，然后去换 Cookie
/// 必然失败（→ 用户看到的各种奇怪的换取失败）。
///
/// [lc-1902] 旧逻辑只认 90038，把 90033 误判成「待扫码」—— 码过期后界面一直停在
/// 「等待扫码」，用户怎么扫都没反应。抽成纯函数便于单测。
fn map_status(v: &Value) -> i64 {
    // ① 有 data.status 就是最权威的信号
    if let Some(s) = v.pointer("/data/status").and_then(|x| x.as_i64()) {
        // 负数是上游明确说的过期/取消
        if s < 0 {
            return crate::cloud::QR_EXPIRED;
        }
        return s;
    }
    let code = v.get("code").and_then(|c| c.as_i64()).unwrap_or(0);
    let msg = v.get("message").and_then(|m| m.as_str()).unwrap_or("");
    if code == 90033 || msg.contains("过期") {
        crate::cloud::QR_EXPIRED
    } else if code == 90038 {
        0 // 旧端点：请扫描二维码
    } else if msg.contains("确认") || msg.contains("已扫") {
        1
    } else {
        /* 走到这里：没有 data.status、没有明确的 code/message。
           `/get/status/` 待扫码时正是这个形态（`state:1, code:0, data:{}`）
           ⇒ **返回 0（待扫码）**，绝不能因为 state:true 就判成已确认。 */
        0
    }
}

/// 轮询核心（不碰 AppHandle，便于实测）：status==2 时四元组 Some((UID, CID, SEID, user_name))。
///
/// ## [lc-2619] 三处端点口径按原项目对齐（旧实现全错）
///
/// 对照 boxplayer `upstream/pan115-qrcode-login.ts`（注释写明口径来自开源生态
/// AList / 115driver / p115client，无需应用密钥）：
///
/// | 步骤 | 旧实现（错） | 正解 |
/// |---|---|---|
/// | 状态查询 | `qrcodeapi.115.com/api/1.0/web/1.0/status?...` | **`qrcodeapi.115.com/get/status/?...`** |
/// | 换 Cookie | `GET passportapi.../app/1.0/web/1.0/login/qrcode?query` 读 Set-Cookie | **`POST /app/1.0/{app}/1.0/login/qrcode/`**，body=`account=&app=`，读 **JSON 的 `data.cookie`** |
/// | app | `web`（会踢掉用户浏览器会话） | **`alipaymini`**（小程序型长期有效、不与浏览器会话冲突） |
///
/// 实测证据（`tests/probe_115_boxplayer_flow.py`）：
/// · `/get/status/` 未扫码 → `{"state":1,"data":{}}`（`data.status` 缺省 = 待扫码）
/// · 旧 `/api/1.0/web/1.0/status` → `{"state":false,"code":90038}`（也能用，但口径不同）
/// · `POST .../login/qrcode/` 假 uid → `{"errno":40101017,"error":"老乡验证失败！"}`
///   —— 证明**端点存在且真校验**，且响应是 JSON 而不是 Set-Cookie。
///
/// 旧实现读 Set-Cookie 只能拿到 WAF 的 `acw_tc` / `USERSESSIONID`（日志实证：
/// 「累计 Cookie 2 条: USERSESSIONID,acw_tc」），UID/CID/SEID 永远为空 ——
/// 这就是用户看到的「115 已确认扫码，但上游未下发登录 Cookie」。
async fn qr_poll_core(
    uid: &str,
    time: &str,
    sign: &str,
) -> Result<(i64, Option<(String, String, String, String)>), String> {
    // ① 状态查询：`/get/status/`（不是 /api/1.0/web/1.0/status）
    let q = format!("uid={uid}&time={time}&sign={sign}&_={}", now_ms());
    let resp = client()
        .get(format!("https://qrcodeapi.115.com/get/status/?{q}"))
        .header("Referer", "https://115.com/")
        .header("Accept", "application/json, text/plain, */*")
        // 该端点会挂起约 30s（长轮询），默认超时不够
        .timeout(Duration::from_secs(35))
        .send()
        .await
        .map_err(|e| format!("查询扫码状态失败: {e}"))?;
    let v: Value = resp.json().await.map_err(|e| format!("解析扫码状态失败: {e}"))?;
    let status = map_status(&v);
    if status != 2 {
        return Ok((status, None));
    }

    /* ② 换 Cookie：**POST**，读 JSON 的 `data.cookie` 对象。
       旧实现读 Set-Cookie，只能拿到 WAF 的两个临时 Cookie（见上方说明）。 */
    let app = "alipaymini";
    let resp = client()
        .post(format!(
            "https://passportapi.115.com/app/1.0/{app}/1.0/login/qrcode/"
        ))
        .header("Referer", "https://115.com/")
        .header("Accept", "application/json, text/plain, */*")
        .header("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
        .body(format!(
            "account={}&app={}",
            urlencoding::encode(uid),
            urlencoding::encode(app)
        ))
        .send()
        .await
        .map_err(|e| format!("登录请求失败: {e}"))?;
    let v: Value = resp
        .json()
        .await
        .map_err(|e| format!("解析登录响应失败: {e}"))?;

    // `data.cookie` 是对象：{UID, CID, SEID, KID}
    let cookie_obj = v.pointer("/data/cookie");
    let pick = |k: &str| -> String {
        cookie_obj
            .and_then(|c| c.get(k))
            .map(|x| {
                x.as_str()
                    .map(str::to_string)
                    .unwrap_or_else(|| x.to_string())
            })
            .unwrap_or_default()
    };
    let (uid_c, cid_c, seid_c) = (pick("UID"), pick("CID"), pick("SEID"));
    if uid_c.is_empty() || cid_c.is_empty() || seid_c.is_empty() {
        let code = v.get("code").and_then(|x| x.as_i64()).unwrap_or(0);
        let msg = v
            .get("message")
            .or_else(|| v.get("error"))
            .and_then(|x| x.as_str())
            .unwrap_or("");
        crate::libmpv::trace(&format!(
            "[lc-2619] 115 换 Cookie 失败：code={code} msg={msg} data.cookie 键={:?}",
            cookie_obj
                .and_then(|c| c.as_object())
                .map(|o| o.keys().cloned().collect::<Vec<_>>())
                .unwrap_or_default()
        ));
        // 40101017 = 老乡验证失败（uid 无效/已被用过）；其余按上游原文回显
        let hint = match code {
            40101017 => "（验证失败：二维码已失效或已被使用，请刷新后重扫）",
            _ => "",
        };
        return Err(format!(
            "115 扫码已确认，但换取登录凭据失败{hint}{}",
            if msg.is_empty() {
                String::new()
            } else {
                format!("：{msg}")
            }
        ));
    }
    let user_name = v
        .pointer("/data/user_name")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .to_string();
    Ok((2, Some((uid_c, cid_c, seid_c, user_name))))
}

/// 同步判断 115 网盘当前是否已登录（零网络 IO，供 cloud_as_fn 过滤已退出网盘库）。
pub(crate) fn is_logged_in() -> bool {
    load_jar().is_some()
}

/// 登录状态（不打网络，只看本地 Cookie + 名称）。
#[tauri::command]
pub async fn cloud115_status(_app: AppHandle) -> Result<Value, String> {
    let logged = is_logged_in();
    let user = load_jar().map(|j| j.user_name).unwrap_or_default();
    Ok(json!({ "logged": logged, "userName": user }))
}

#[tauri::command]
pub async fn cloud115_logout(_app: AppHandle) -> Result<(), String> {
    if let Some(p) = jar_path() {
        let _ = std::fs::remove_file(p);
    }
    crate::cloud_library::clear_provider_index("115");
    Ok(())
}

// ───────────────────────── 文件浏览 ─────────────────────────

const VIDEO_EXTS: &[&str] = &[
    "mkv", "mp4", "avi", "wmv", "flv", "mov", "iso", "m2ts", "webm", "ts", "rmvb", "mpg",
];

/// 列目录。cid=0 为根；返回条目（文件夹 + 视频/音频文件）、总数、是否还有下一页。
#[tauri::command]
pub async fn cloud115_list(
    _app: AppHandle,
    cid: Option<String>,
    offset: Option<u32>,
) -> Result<Value, String> {
    let jar = require_jar()?;
    let cid = cid.filter(|c| !c.is_empty()).unwrap_or_else(|| "0".into());
    let offset = offset.unwrap_or(0);
    let url = format!(
        "https://aps.115.com/natsort/files.php?aid=1&cid={cid}&o=user_ptime&asc=0&offset={offset}\
&show_dir=1&limit={LIST_LIMIT}&code=&scid=&snap=0&natsort=1&record_open_time=1\
&count_folders=1&type=&source=&format=json&fc_mix=1"
    );
    let v = get_json_with_cookie(&url, &jar).await?;
    if v.get("state").and_then(|s| s.as_bool()) != Some(true) {
        let err = v.get("error").and_then(|e| e.as_str()).unwrap_or("未知错误");
        return Err(format!("115 列目录失败: {err}（Cookie 失效请重新扫码）"));
    }
    let data = v.get("data").cloned().unwrap_or(Value::Null);
    let count = data.get("count").and_then(|c| c.as_u64()).unwrap_or(0);
    let mut items = Vec::new();
    if let Some(list) = data.get("list").and_then(|l| l.as_array()) {
        for it in list {
            let name = it.get("n").and_then(|n| n.as_str()).unwrap_or("").to_string();
            if name.is_empty() {
                continue;
            }
            // pickcode（pc）存在 = 文件；缺失 = 文件夹
            let pc = it.get("pc").and_then(|p| p.as_str()).unwrap_or("");
            let is_dir = pc.is_empty();
            let fid = it
                .get("fid")
                .and_then(|f| {
                    f.as_str()
                        .map(|s| s.to_string())
                        .or_else(|| f.as_i64().map(|x| x.to_string()))
                })
                .unwrap_or_default();
            let size = it.get("s").and_then(|s| s.as_u64()).unwrap_or(0);
            let ext = name.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
            let vtype = it.get("vtype").and_then(|x| x.as_str()).unwrap_or("");
            let is_video = !is_dir
                && (!vtype.is_empty()
                    || VIDEO_EXTS.contains(&ext.as_str()));
            let is_audio = !is_dir && !is_video && vtype.starts_with("audio");
            if is_dir || is_video || is_audio {
                items.push(json!({
                    "fileId": fid,
                    "name": name,
                    "isDir": is_dir,
                    "size": size,
                    "pickcode": if is_dir { "" } else { pc },
                    "kind": if is_dir { "dir" } else if is_video { "video" } else { "audio" },
                    // [lc-2588] 115 的 `t` 是秒级修改时间
                    "mtimeMs": it.get("t").and_then(|x| x.as_u64()).unwrap_or(0).saturating_mul(1000),
                }));
            }
        }
    }
    let has_more = (offset as u64 + LIST_LIMIT as u64) < count;
    // [lc-2230] 顺手缓存 fid→pickcode，取链时不用再查 get_info
    remember_pickcodes(&items);
    Ok(json!({
        "cid": cid,
        "count": count,
        "offset": offset,
        "hasMore": has_more,
        "items": items,
    }))
}

// ───────────────────────── 播放 ─────────────────────────

/// [lc-2230] fid → pickcode 查表（带进程内缓存）。
///
/// 统一入口 `cloud_list` 返回的 `fileId` 是 **fid**，而 115 的取链接口
/// （`webapi/files/download`、`115.com/api/video/m3u8`）只认 **pickcode**（列表里的 `pc`）。
/// 旧代码把 fid 直接塞进 `pickcode=`，取链必然失败 —— 只有「从列表直接拿 pc 传给
/// `cloud115_play`」的老路径能通。这里按 91 的 `lookupPickCode` 口径补上查表：
/// `webapi.115.com/files/get_info?file_id=` → `data[0].pc`。
///
/// 输入本身像 pickcode（115 的 pc 是 10~30 位 base36 风格串，与纯数字 fid 不同）
/// 时直接透传，兼容老调用方。
pub(crate) async fn pickcode_for(jar: &CookieJar, file_id: &str) -> Result<String, String> {
    let id = file_id.trim();
    if id.is_empty() {
        return Err("115 文件 id 为空".into());
    }
    if let Some(pc) = pickcode_cache().lock().ok().and_then(|g| g.get(id).cloned()) {
        return Ok(pc);
    }
    let t = ts();
    let url = format!("https://webapi.115.com/files/get_info?file_id={id}&_={t}");
    let v = get_json_with_cookie(&url, jar).await?;
    let items = v
        .get("data")
        .and_then(|d| d.as_array())
        .cloned()
        .unwrap_or_default();
    // get_info 单条时 data 可能是对象而不是数组
    let first = items
        .first()
        .cloned()
        .or_else(|| v.get("data").filter(|d| d.is_object()).cloned());
    let Some(item) = first else {
        return Err(format!("115 查 {id} 的 pickcode 失败：文件不存在或无权限"));
    };
    let pc = item
        .get("pc")
        .and_then(|x| x.as_str())
        .or_else(|| item.get("pick_code").and_then(|x| x.as_str()))
        .unwrap_or("")
        .trim()
        .to_string();
    if pc.is_empty() {
        return Err(format!("115 文件 {id} 未返回 pickcode（可能是目录或已删除）"));
    }
    if let Ok(mut g) = pickcode_cache().lock() {
        if g.len() > 4096 {
            g.clear();
        }
        g.insert(id.to_string(), pc.clone());
    }
    Ok(pc)
}

fn pickcode_cache() -> &'static std::sync::Mutex<std::collections::HashMap<String, String>> {
    static C: std::sync::OnceLock<std::sync::Mutex<std::collections::HashMap<String, String>>> =
        std::sync::OnceLock::new();
    C.get_or_init(|| std::sync::Mutex::new(std::collections::HashMap::new()))
}

/// 列目录时顺手把 fid→pickcode 关系灌进缓存：取链时零额外请求。
fn remember_pickcodes(items: &[Value]) {
    let Ok(mut g) = pickcode_cache().lock() else { return };
    for it in items {
        let fid = it.get("fileId").and_then(|x| x.as_str()).unwrap_or("");
        let pc = it.get("pickcode").and_then(|x| x.as_str()).unwrap_or("");
        if !fid.is_empty() && !pc.is_empty() {
            if g.len() > 4096 {
                g.clear();
            }
            g.insert(fid.to_string(), pc.to_string());
        }
    }
}

/// 取可播地址。hls=false → 直链（webapi files/download，JSON url 或 302 Location）；
/// hls=true → 115 服务端转码 HLS（115.com/api/video/m3u8，返回 …m3u8?definition=…）。
pub(crate) async fn resolve_play_url(jar: &CookieJar, pickcode: &str, hls: bool) -> Result<String, String> {
    if hls {
        let t = ts();
        let url = format!("https://115.com/api/video/m3u8?pickcode={pickcode}&share_id=0&pc=0&_={t}");
        let v = get_json_with_cookie(&url, jar).await?;
        let u = v
            .pointer("/data/url")
            .and_then(|x| x.as_str())
            .or_else(|| v.get("url").and_then(|x| x.as_str()))
            .unwrap_or("")
            .to_string();
        if u.is_empty() || !u.contains(".m3u8") {
            let err = v.get("error").and_then(|e| e.as_str()).unwrap_or("未返回 HLS 地址");
            return Err(format!("115 转码地址获取失败: {err}"));
        }
        return Ok(u);
    }
    // 直链：先按「不跟随重定向」打一发，302 的 Location 就是答案；
    // 200 JSON 则解析 url 字段（历史上有 url / file_url / fileUrl 多种形态）。
    let t = ts();
    let url = format!("https://webapi.115.com/files/download?pickcode={pickcode}&_={t}");
    let resp = client_noredir()
        .get(&url)
        .header(reqwest::header::COOKIE, cookie_header(jar))
        .header(reqwest::header::REFERER, "https://115.com/")
        .send()
        .await
        .map_err(|e| format!("115 直链请求失败: {e}"))?;
    if resp.status().is_redirection() {
        if let Some(loc) = resp.headers().get(reqwest::header::LOCATION) {
            let loc = loc.to_str().unwrap_or("").to_string();
            if loc.starts_with("http") {
                return Ok(loc);
            }
        }
        return Err("115 直链 302 但缺 Location".into());
    }
    let status = resp.status();
    let text = resp.text().await.unwrap_or_default();
    if !status.is_success() {
        return Err(format!("115 直链上游 {}", status.as_u16()));
    }
    let v: Value = serde_json::from_str(&text).map_err(|_| {
        format!("115 直链返回非 JSON（登录态可能失效）：{}", text.chars().take(120).collect::<String>())
    })?;
    let u = ["url", "file_url", "fileUrl", "file_url_302"]
        .iter()
        .find_map(|k| v.get(*k).and_then(|x| x.as_str()))
        .or_else(|| v.pointer("/data/url").and_then(|x| x.as_str()))
        .unwrap_or("")
        .to_string();
    if u.is_empty() {
        let err = v.get("error").and_then(|e| e.as_str()).unwrap_or("未返回地址");
        return Err(format!("115 直链获取失败: {err}"));
    }
    Ok(u)
}

/// 播放 115 文件：解析地址（直链/转码 HLS）→ 单条目 M3U8 → player::launch（mpv 复用会话）。
/// 与直播同口径：不走 Go 代理、不回传飞牛进度、不落本机播放历史。
#[tauri::command]
pub async fn cloud115_play(
    app: AppHandle,
    state: tauri::State<'_, crate::AppState>,
    pickcode: String,
    name: String,
    hls: Option<bool>,
) -> Result<Value, String> {
    let jar = require_jar()?;
    if pickcode.trim().is_empty() {
        return Err("pickcode 为空".into());
    }
    let use_hls = hls.unwrap_or(false);
    let _ = app.emit("mpv-load", json!({ "phase": "start" }));
    let url = resolve_play_url(&jar, pickcode.trim(), use_hls).await?;
    let cfg = state.config.read().await.clone();
    // 直链失败（非 VIP 限速到不可播 / 编码不兼容）时前端可自动降级 hls=true 重试，
    // 这里把成功用的模式带回，便于前端提示「当前：转码播放」。
    crate::fnos_progress::begin("", "");
    crate::player::launch(
        &app,
        &state,
        &cfg,
        &url,
        &name,
        0.0,
        0.0,
        Some(&crate::player::HttpHeaders::new(
            Some("https://115.com/".into()),
            Some(UA_115.into()),
        )),
        &[],
        None,
        true,
    )
    .await?;
    Ok(json!({ "url": url, "hls": use_hls }))
}

// ───────────────────────── 小工具 ─────────────────────────

fn now_ms() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn ts() -> u64 {
    now_ms() / 1000
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Cookie 串与落盘往返。
    #[test]
    fn cookie_jar_roundtrip() {
        let jar = CookieJar {
            uid: "u1".into(),
            cid: "c1".into(),
            seid: "s1".into(),
            user_name: "测试".into(),
            saved_at_ms: 1,
        };
        assert_eq!(cookie_header(&jar), "UID=u1; CID=c1; SEID=s1");
        let s = serde_json::to_string(&jar).unwrap();
        let back: CookieJar = serde_json::from_str(&s).unwrap();
        assert_eq!(back.user_name, "测试");
    }

    /// [lc-2619] 状态映射必须同时认 `/get/status/` 与旧 `/api/1.0/web/1.0/status`。
    ///
    /// **最要紧的一条**：`/get/status/` 在**待扫码**时回 `{"state":1,"code":0,"data":{}}`
    /// —— 没有 data.status。旧实现把 `state:true` 判成「已确认」，于是待扫码阶段
    /// 就去换 Cookie，必然失败。这条断言把那个错误形态锁死。
    #[test]
    fn status_mapping_covers_both_endpoints() {
        let cases: Vec<(Value, i64, &str)> = vec![
            // ── /get/status/（主路径）──
            (json!({"state":1,"code":0,"data":{}}), 0, "待扫码：data.status 缺省"),
            (json!({"state":1,"code":0,"data":{"status":0}}), 0, "待扫码（显式 0）"),
            (json!({"state":1,"code":0,"data":{"status":1}}), 1, "已扫待确认"),
            (json!({"state":1,"code":0,"data":{"status":2}}), 2, "已确认"),
            (json!({"state":1,"code":0,"data":{"status":-1}}), 3, "过期（负数）"),
            (json!({"state":1,"code":0,"data":{"status":-2}}), 3, "已取消（负数）"),
            // ── 旧 /api/1.0/web/1.0/status ──
            (json!({"state":false,"code":90038,"message":"请扫描二维码"}), 0, "旧端点待扫码"),
            (json!({"state":false,"code":90033,"message":"二维码已过期 请刷新"}), 3, "旧端点过期"),
            (json!({"state":false,"message":"二维码已过期"}), 3, "过期（仅中文文案）"),
        ];
        for (v, want, why) in cases {
            assert_eq!(map_status(&v), want, "{why}: {v}");
        }

        /* 回归锁：**任何**没有 data.status 的响应都不能被判成「已确认」。
           这是 lc-2619 修掉的真实 bug（旧 `if state == true { 2 }`）。 */
        for v in [
            json!({"state":true}),
            json!({"state":true,"code":0}),
            json!({"state":true,"data":{}}),
            json!({"state":1,"code":0}),
        ] {
            assert_ne!(
                map_status(&v),
                2,
                "没有 data.status 的响应绝不能判为已确认（会让待扫码阶段就去换 Cookie）: {v}"
            );
        }
    }

    #[test]
    fn video_ext_matrix() {
        for (name, video) in [
            ("a.MKV", true),
            ("b.mp4", true),
            ("c.txt", false),
            ("d.简体&英文.ass", false),
            ("noext", false),
        ] {
            let ext = name.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
            let is_video = name != "noext" && VIDEO_EXTS.contains(&ext.as_str());
            assert_eq!(is_video, video, "{name}");
        }
    }
}

#[cfg(test)]
mod live_tests {
    use super::*;

    /// 实测（网络）：token → 二维码 → status 轮询整条参数链（不扫码，status 应为 0/1）。
    /// 真正的 Cookie 捕获（status==2）只能由用户扫码完成，无法自动化。
    /// #[ignore]：依赖外网，离线构建/CI 不跑；验证时 `cargo test --lib cloud115 -- --ignored`。
    #[tokio::test]
    #[ignore]
    async fn qr_chain_live() {
        let resp = client()
            .get("https://qrcodeapi.115.com/api/1.0/web/1.0/token")
            .send()
            .await
            .expect("token 请求应通（GET）");
        let v: Value = resp.json().await.expect("token 应为 JSON");
        let d = v.get("data").expect("token 应带 data").clone();
        let field = |n: &str| -> String {
            d.get(n)
                .and_then(|x| {
                    x.as_str()
                        .map(|s| s.to_string())
                        .or_else(|| x.as_i64().map(|x| x.to_string()))
                })
                .unwrap_or_default()
        };
        let (uid, time, sign) = (field("uid"), field("time"), field("sign"));
        assert!(!uid.is_empty() && !time.is_empty() && !sign.is_empty(), "token 字段: {d}");

        // qrcode 端点直接回 PNG 二进制（magic bytes 验证）
        let qr = client()
            .get(format!("https://qrcodeapi.115.com/api/1.0/web/1.0/qrcode?uid={uid}"))
            .send()
            .await
            .expect("qrcode 请求应通");
        let bytes = qr.bytes().await.expect("qrcode 应有 body");
        assert_eq!(&bytes[..4], &[0x89u8, b'P', b'N', b'G'], "qrcode 应为 PNG 二进制");

        let (status, cookies) = qr_poll_core(&uid, &time, &sign)
            .await
            .expect("status 轮询应通（参数正确性由本断言背书）");
        assert!((0..=1).contains(&status), "未扫码 status 应为 0/1，实际 {status}");
        assert!(cookies.is_none());
        println!("QR 链路 OK: status={status}（0=待扫码）");
    }
}
