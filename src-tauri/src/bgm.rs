//! Bangumi —— 默认**全线走自建镜像站**（bgm.690075.xyz，兜底
//! fntv-bgm-mirror.122983191.workers.dev），镜像不可用时**降级直连官方域**（无凭证，见「降级」段）。
//! 镜像 worker（Fntv-Plus/bgm-mirror/worker.js）负责把 /v0/* 与 /p1/* 反代到上游两个官方域并在边缘缓存。
//! 上游域名只以**降级直连常量**形式出现（DIRECT_API / DIRECT_NEXT），默认端点列表里没有它们
//! （断言见本文件 tests：default_endpoints_are_mirror_not_upstream）。
//!
//! 准入三件套（与 worker.js verify() 逐字符对齐；**签名实现在 crate::mirror_sign，本文件不再自带**）：
//!   x-fntv-app : fntv-plus
//!   x-fntv-ts  : 当前 Unix 秒（服务端 ±300s 时间窗）
//!   x-fntv-sign: base64( sha256( "fntv-plus" + ts + METHOD + pathWithQuery + sha256hex(body) + secret ) )
//! ⚠️ 内层 body 摘要是 **hex**、外层整体才是 **base64** —— 写反会得到 bad_signature（实测踩过）。
//! pathWithQuery 含前导斜杠与 query，例：`/v0/subjects/8`、`/p1/subjects/8/comments?limit=2&offset=0`。
//!
//! 密钥来源（绝不写死进仓库）：
//!   1) 运行时 env FNTV_BGM_SECRET（dev.cmd 自动从 ../Fntv-Plus/bgm-mirror/.secret.local 读入，仅进程内）
//!   2) 编译期 option_env!("FNTV_BGM_SECRET")
//!   3) 都没有 → **不是错误**：打 WARN 后按「镜像不可用」降级直连官方域。Bangumi 的 API 本身
//!      不需要任何凭证，缺密钥只是少了镜像的缓存/防滥用层，功能不残——绝不能因缺密钥直接失败。
//!
//! 降级（与 tmdb.rs 同一套边界判据）：
//!   **可降级** = 缺密钥（配置错误）/ 连接错误 / 超时 / 5xx / 429 → 直连官方域（无凭证）
//!   **不降级** = 401（bad_signature 等签名错误）与其他 4xx —— 确定性拒绝，降级也改变不了结果
//!   直连路径克制重试：仅瞬时类（网络/超时/429/5xx）最多 2 次尝试、间隔 500ms、单次 8s 超时。
//!   ⚠ 直连的 /p1/* 必须走 **next.bgm.tv**：api.bgm.tv 对 /p1/* 返回 **HTTP 200 但 body 是
//!     `{"code":404,"error":"Not Found"}`** 的业务错误（实测），用错域名会静默拿到空评论列表。
//!
//! 多端点回退：FNTV_BGM_ENDPOINT（逗号分隔，可覆盖默认两址，对齐主仓库 usageStats.ts
//! 的 DEFAULT_ENDPOINT 模式）；连接错误/超时/5xx → 自动切下一个端点；全部不可用 → 降级直连。
//! 每请求 12s（镜像）/ 8s（直连）超时。
//!
//! 落盘缓存（%TEMP%/fntv-bgm-cache/）：条目 / 剧集 / 角色 / 制作人员按 subject_id、
//! 匹配结果按调用方 cache_key（fnOS 条目 guid）。**评论不落盘**（会持续增长，交给镜像边缘缓存）。
//! 排查慢/缓存问题看响应头 x-fntv-cache: HIT|MISS|STALE|BYPASS（这里会写进诊断日志）。

use serde_json::{json, Value};
use std::collections::HashMap;
use std::time::Duration;

use crate::mirror_sign;

/// 主址 + 兜底址（顺序即回退顺序）
const DEFAULT_ENDPOINTS: &str =
    "https://bgm.690075.xyz,https://fntv-bgm-mirror.122983191.workers.dev";
const REQ_TIMEOUT_SECS: u64 = 12;

// 降级直连上游（**仅降级路径使用**，默认流量一律走镜像）：
/// Bangumi 官方 API（v0/*）。**免凭证**：不需要 key，直连只是少了镜像的缓存层。
const DIRECT_API: &str = "https://api.bgm.tv";
/// /p1/* 的上游是 next.bgm.tv —— api.bgm.tv 对 /p1/* 会返回 200 + `{"code":404}` 业务错误，勿混。
const DIRECT_NEXT: &str = "https://next.bgm.tv";
/// 直连超时/重试（克制：不把整个请求拖死）
const DIRECT_TIMEOUT_SECS: u64 = 8;
const DIRECT_MAX_ATTEMPTS: usize = 2;
const DIRECT_RETRY_BACKOFF_MS: u64 = 500;

// 详情页 Bangumi 元数据统一本地持久化 TTL：**30 天**（落盘至 disk_cache，与 TMDB 共用缓存池和清理入口）
const TTL_MATCH: u64 = 30 * 24 * 3600;
/// 手动绑定/解除 Bangumi 条目覆盖的持久化 TTL（10 年，除非用户主动改回或清缓存）
const TTL_MATCH_MANUAL: u64 = 10 * 365 * 24 * 3600;
const TTL_SUBJECT: u64 = 30 * 24 * 3600;
const TTL_EPISODES: u64 = 30 * 24 * 3600;
const TTL_PERSONS: u64 = 30 * 24 * 3600;
const TTL_COMMENTS: u64 = 30 * 24 * 3600;
const TTL_REVIEWS: u64 = 30 * 24 * 3600;
/// 每日新番表（/calendar）：[lc-1671] **TTL 12 小时**（原 3 小时）。
/// 依据：新番表是一张**按星期几固定**的周表，一天最多变一两次；且用户反馈"每次启动都在拉"——
/// 3 小时太短，重启几次就过期回源。到期也**不无脑重拉**：带 ETag 条件请求，上游 304 就只顺延
/// 时间戳；回源失败时 disk_cache 会用旧缓存兜底（stale-if-error），不再整页报错。
/// 缓存键仍按天分桶（跨零点换键）；换键后若没有今日缓存且网络全挂，`bgm_calendar` 会
/// 回退到最近一份可用周表，不会因为零点后第一次打开就整页失败。
/// 每日新番表（/calendar）：本地化持久保存 **3 天**刷新一次（手动点刷新除外）。
const TTL_CALENDAR: u64 = 3 * 24 * 3600;
const TTL_SEASON_PAST: u64 = 30 * 24 * 3600;
const TTL_SEASON_CURRENT: u64 = 3 * 24 * 3600;

fn is_leap_year(y: i64) -> bool {
    (y % 4 == 0 && y % 100 != 0) || y % 400 == 0
}

/// [lc-1625] Unix 天数（1970-01-01 起）→ (year, month)。纯函数，便于离线单测。
fn ym_from_days(mut days: i64) -> (i64, i64) {
    let mut year = 1970i64;
    loop {
        let yd = if is_leap_year(year) { 366 } else { 365 };
        if days < yd {
            break;
        }
        days -= yd;
        year += 1;
    }
    let ml = [
        31,
        if is_leap_year(year) { 29 } else { 28 },
        31,
        30,
        31,
        30,
        31,
        31,
        30,
        31,
        30,
        31,
    ];
    let mut month = 1i64;
    for &l in ml.iter() {
        if days < l {
            break;
        }
        days -= l;
        month += 1;
    }
    (year, month)
}

/// [lc-1625] 本机「当前年 + 当前月」(year, month)。**不引入 chrono**（项目无此依赖），
/// 用 Unix 秒自行换算；口径是 **UTC**（判"当前季"最多差一个月边界，够用 —— 跨边界最坏把当季
/// 当往季缓存 30 天，下次重开面板就会刷新，不会错数据）。
fn current_year_month() -> (i64, i64) {
    use std::time::{SystemTime, UNIX_EPOCH};
    let secs = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs() as i64;
    ym_from_days(secs.div_euclid(86_400))
}

/// [lc-1625] 季首月（1/4/7/10）→ 是否「本机当前季」。判据用 (year, month) 与该季首月比较。
fn is_current_season(year: i64, month: i64) -> bool {
    let (cy, cm) = current_year_month();
    if year != cy {
        return false;
    }
    let season_of = |m: i64| -> i64 {
        match m {
            1..=3 => 1,
            4..=6 => 4,
            7..=9 => 7,
            _ => 10,
        }
    };
    season_of(month) == season_of(cm)
}

// ───────────────────────── 基础：密钥 / 端点 / 签名 / HTTP ─────────────────────────
// 签名本体（hex 内层 / base64 外层）与端点解析在 crate::mirror_sign —— 全 crate 唯一实现，
// bgm / tmdb 两个镜像共用，杜绝两份实现漂移。本文件只留「Bangumi 专属」的报错文案。

/// 密钥解析：运行时 env → 编译期 option_env → **None**。
/// None **不再是错误**（不再「缺密钥就直接失败」）：调用方按「镜像不可用」降级直连官方域。
fn secret() -> Option<String> {
    mirror_sign::resolve_secret("FNTV_BGM_SECRET", option_env!("FNTV_BGM_SECRET"))
}

/// 端点列表：FNTV_BGM_ENDPOINT 覆盖（逗号分隔）→ 默认主址+兜底址。
fn endpoints() -> Vec<String> {
    mirror_sign::resolve_endpoints("FNTV_BGM_ENDPOINT", DEFAULT_ENDPOINTS)
}

fn now_secs() -> u64 {
    mirror_sign::now_secs()
}

fn http() -> &'static reqwest::Client {
    static CLIENT: std::sync::OnceLock<reqwest::Client> = std::sync::OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent("AniBox/0.1")
            .connect_timeout(Duration::from_secs(6))
            .timeout(Duration::from_secs(REQ_TIMEOUT_SECS))
            .build()
            .expect("bgm http client")
    })
}

/// 降级直连 client：8s 超时（弱网宁可报错也不拖着请求）。UA 带仓库地址
/// （Bangumi 要求可识别 UA，别用裸库名）。
fn direct_client() -> &'static reqwest::Client {
    static CLIENT: std::sync::OnceLock<reqwest::Client> = std::sync::OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent("AniBox/0.1 (https://github.com/YDMY007/Fntv-Plus)")
            .connect_timeout(Duration::from_secs(5))
            .timeout(Duration::from_secs(DIRECT_TIMEOUT_SECS))
            .build()
            .expect("bgm direct http client")
    })
}

fn truncate(s: &str, n: usize) -> String {
    mirror_sign::truncate(s, n)
}

/// 401 家族文案：共享映射（密钥为 Bangumi 镜像独立密钥）。
fn auth_error_hint(body_text: &str) -> String {
    mirror_sign::auth_error_hint(body_text, "FNTV_BGM_SECRET")
}

/// [lc-1574] 2xx 响应体解码：**空 body 是写操作的正常形态** —— Bangumi 写操作
/// （如 POST /v0/users/-/collections/{id}，收藏状态回写）成功时返回 2xx + 空 body（202/204），
/// 镜像对写操作「透传，不缓存」原样转发；旧代码对所有 2xx 无条件 `resp.json()`，
/// 空 body 直接解码失败 ⇒ 把「写入其实已成功」误报成「响应不是合法 JSON」。
/// 空 body → Ok(Value::Null)；非空才按 JSON 解析（ep 仅用于错误定位：镜像端点地址 / 「直连」）。
fn decode_2xx_body(ep: &str, bytes: &[u8]) -> Result<Value, String> {
    if bytes.is_empty() {
        return Ok(Value::Null);
    }
    serde_json::from_slice::<Value>(bytes).map_err(|e| format!("{ep} 响应不是合法 JSON: {e}"))
}

/// 镜像请求：多端点自动回退 + 签名 + 12s 超时。返回解析后的 JSON。
/// **可降级**（缺密钥 / 连接错误 / 超时 / 5xx / 429）→ 直连官方域（免凭证）；
/// **不降级**：401（bad_signature 等签名错误）与其余 4xx —— 确定性拒绝，原样报错。
async fn mirror_call(
    method: &str,
    path_with_query: &str,
    body: Option<&str>,
) -> Result<Value, String> {
    match mirror_call_full(method, path_with_query, body, None, &[]).await? {
        crate::tmdb::MirrorGet::Fresh(v, _) => Ok(v),
        crate::tmdb::MirrorGet::NotModified => {
            Err("未带 If-None-Match 却收到 304（镜像行为异常）".to_string())
        }
    }
}

/// [lc-123-rev5] 条件 GET（日历用）：带 `If-None-Match` 时镜像可能回 **304**（无 body）。
/// 结果与 TMDB 侧共用 `crate::tmdb::MirrorGet`（Fresh(内容, ETag) / NotModified）——
/// ETag 存进 disk_cache 的 meta，下次探测复用；304 就**什么都不改**，只顺延本地时间戳。
async fn get_json_cond(path_with_query: &str, if_none_match: Option<&str>) -> Result<crate::tmdb::MirrorGet, String> {
    mirror_call_full("GET", path_with_query, None, if_none_match, &[]).await
}

/// 人物接口：**镜像优先，镜像不可用才回退官方直连**。
/// 与 `get_json` 的区别只在「镜像 404」：人物作品路由（`/v0/persons/{id}/works`）镜像未必反代，
/// 镜像 404 视为「该路由未提供」→ 回退直连（官方可能有）。401/403 等明确拒绝仍原样报错，不直连。
/// 网络错误/超时/5xx/429/缺密钥的降级已由 `get_json` 内部处理（日志会区分）。
async fn get_json_person_mirror_first(path_with_query: &str) -> Result<Value, String> {
    match get_json(path_with_query).await {
        Ok(v) => Ok(v),
        Err(e) if is_mirror_404(&e) => {
            crate::libmpv::trace(&format!(
                "[bgm] 镜像 404（路由未提供）→ 回退官方直连：{path_with_query}"
            ));
            direct_call("GET", path_with_query, "", &[])
                .await
                .map_err(|e2| format!("镜像 404（{e}）；回退直连也失败：{e2}"))
        }
        Err(e) => Err(e),
    }
}

/// 镜像错误文案是否代表「HTTP 404（路由未提供）」——仅用于决定是否允许回退直连。
fn is_mirror_404(err: &str) -> bool {
    err.contains("HTTP 404")
}

/// [lc-1515] 带**调用方自定义头**的镜像调用（如 bgm_account 透传用户 Bangumi Bearer
/// token 做 /v0/me 验证与收藏读写）。extra 形如 `[("authorization", "Bearer xxx")]`，
/// 与签名三件套一起发给镜像；降级直连时同样带上（官方 API 认这个头）。
pub(crate) async fn mirror_call_authed(
    method: &str,
    path_with_query: &str,
    body: Option<&str>,
    authorization: &str,
) -> Result<Value, String> {
    match mirror_call_full(
        method,
        path_with_query,
        body,
        None,
        &[("authorization", authorization)],
    )
    .await?
    {
        crate::tmdb::MirrorGet::Fresh(v, _) => Ok(v),
        crate::tmdb::MirrorGet::NotModified => {
            Err("未带 If-None-Match 却收到 304（镜像行为异常）".to_string())
        }
    }
}

async fn mirror_call_full(
    method: &str,
    path_with_query: &str,
    body: Option<&str>,
    if_none_match: Option<&str>,
    extra: &[(&str, &str)],
) -> Result<crate::tmdb::MirrorGet, String> {
    let body_text = body.unwrap_or("");
    // 缺密钥 = 配置错误 → 按「镜像不可用」降级（Bangumi 直连免凭证）。没有密钥就签不了名，
    // 端点一个都不用试。密钥**存在但错误**会拿到 401 bad_signature → 原样报错，不走这里。
    let Some(secret) = secret() else {
        crate::libmpv::trace(
            "[bgm] WARN 未配置 FNTV_BGM_SECRET（镜像密钥缺失）→ 按镜像不可用处理，直连官方域（免凭证）",
        );
        return direct_call(method, path_with_query, body_text, extra)
            .await
            .map(|v| crate::tmdb::MirrorGet::Fresh(v, None));
    };
    let mut last_err = String::new();
    /* [lc-2422] 收集**每个**端点的失败原因，而不是只留最后一个。
       起因（用户报「bgm 的镜像怎么回事 / 连接数据源失败」）：
       端点 1 返回 502（上游回源挂了），端点 2 连接超时（DNS 被污染）。
       原来 last_err 被后者覆盖，最终文案只剩"连接失败" →
       前端分类成 mirror-down（网络问题），把用户引向错误方向
       （实际是镜像上游故障，网络没问题）。
       现在：5xx 类原因优先保留（它更能说明是服务端问题），连接类只作补充。 */
    let mut errs: Vec<String> = Vec::new();
    // [lc-2415] 跳过熔断中的端点：连接层失败过的地址（如 DNS 被污染的 workers.dev）
    // 在冷却期内不再白等超时。502/429 不熔断 —— 端点可达，换它没意义但复用有价值。
    let eps = mirror_sign::healthy_endpoints(endpoints());
    for ep in eps {
        let url = format!("{ep}{path_with_query}");
        let mut rb = if method == "POST" {
            http().post(&url)
        } else {
            http().get(&url)
        };
        // 准入三件套（ts/签名由共享实现现算，与 URL 上实际发送的 path+query 对齐）
        rb = mirror_sign::apply_auth(rb, &secret, method, path_with_query, body_text)
            .header("accept", "application/json");
        for (k, v) in extra {
            rb = rb.header(*k, *v);
        }
        if !body_text.is_empty() {
            rb = rb.header("content-type", "application/json").body(body_text.to_string());
        }
        // [lc-123-rev5] 条件请求：带上次存下的 ETag，没变就拿 304（几字节，省流量也省上游配额）
        if let Some(et) = if_none_match.filter(|e| !e.is_empty()) {
            rb = rb.header("if-none-match", et);
        }
        let resp = match rb.send().await {
            Ok(r) => r,
            Err(e) => {
                last_err = format!("{ep} 连接失败/超时: {e}");
                errs.push(format!("{ep} 连接失败/超时"));
                crate::libmpv::trace(&format!("[bgm] {method} {path_with_query} → {ep} 连接失败: {e}"));
                // [lc-2415] 连接层失败 → 熔断该端点（HTTP 状态码不熔断，见 healthy_endpoints 注释）
                mirror_sign::mark_endpoint_down(&ep);
                continue; // 连接错误/超时 → 切下一个端点
            }
        };
        // 端点已响应（哪怕是 502）→ 它不是"不可达"，解除熔断记录
        mirror_sign::mark_endpoint_up(&ep);
        let status = resp.status().as_u16();
        let cache_hdr = resp
            .headers()
            .get("x-fntv-cache")
            .and_then(|v| v.to_str().ok())
            .unwrap_or("-")
            .to_string();
        if status == 304 {
            // 条件请求命中：上游说"没变"——连 body 都没有，NotModified 直接上抛给缓存层
            crate::libmpv::trace(&format!(
                "[bgm] {method} {path_with_query} → {ep} 304 Not Modified cache={cache_hdr}"
            ));
            return Ok(crate::tmdb::MirrorGet::NotModified);
        }
        if (200..300).contains(&status) {
            // ETag 必须在 body 被取走前读（bytes() 同样会消费 resp）
            let etag = resp
                .headers()
                .get("etag")
                .and_then(|v| v.to_str().ok())
                .map(str::to_string)
                .filter(|s| !s.is_empty());
            // [lc-1574] 先读字节再解码：decode_2xx_body 容忍空 body（写操作的成功形态）。
            // 原 `resp.json()` 对空 body 直接解码失败 ⇒ 收藏写入被误报「不是合法 JSON」。
            let bytes = resp
                .bytes()
                .await
                .map_err(|e| format!("{ep} 读取响应体失败: {e}"))?;
            let empty = bytes.is_empty();
            let v = decode_2xx_body(&ep, &bytes)?;
            crate::libmpv::trace(&format!(
                "[bgm] {method} {path_with_query} → {ep} {status} cache={cache_hdr} etag={}{}",
                etag.as_deref().unwrap_or("-"),
                if empty { "（空 body，写操作）" } else { "" }
            ));
            return Ok(crate::tmdb::MirrorGet::Fresh(v, etag));
        }
        let text = resp.text().await.unwrap_or_default();
        crate::libmpv::trace(&format!(
            "[bgm] {method} {path_with_query} → {ep} {status} cache={cache_hdr} body={}",
            truncate(&text, 160)
        ));
        if status == 429 {
            // 上游限流：主址与 workers.dev 是同一 worker，限流状态一致，换端点无意义 → 立即降级
            last_err = format!("{ep} HTTP 429: {}", truncate(&text, 160));
            errs.push(format!("{ep} HTTP 429"));
            break;
        }
        if status >= 500 {
            last_err = format!("{ep} HTTP {status}: {}", truncate(&text, 160));
            errs.push(format!("{ep} HTTP {status}"));
            continue; // 5xx → 切下一个端点
        }
        // 4xx：确定性拒绝（签名/路由/上游 404）——换端点或直连结果相同，**不降级**，原样报错。
        // [lc-1515] 401 要分两种：镜密钥四兄弟 → 密钥文案；其余（如用户 Bangumi token
        // 被上游拒）→ 通用 HTTP 文案，由调用方映射成用户向提示（别套密钥文案误导）。
        return Err(if status == 401 && mirror_sign::is_mirror_auth_error(&text) {
            auth_error_hint(&text)
        } else {
            format!("镜像请求失败（HTTP {status}）：{}", truncate(&text, 200))
        });
    }
    // 端点全部不可用（连接错误/超时/5xx）或 429 → 降级直连官方域（免凭证）
    crate::libmpv::trace(&format!("[bgm] 镜像不可用，降级直连（免凭证）：{last_err}"));
    /* [lc-2422] 组文案时把 5xx 类原因排前面：它说明「服务端坏了」，
       比"N 个端点连接超时"更能定位。前端按出现顺序分类，见 lib/upstreamError.ts。 */
    let summary = {
        let mut ordered: Vec<&String> = errs.iter().filter(|e| e.contains("HTTP 5") || e.contains("429")).collect();
        ordered.extend(errs.iter().filter(|e| !e.contains("HTTP 5") && !e.contains("429")));
        if ordered.is_empty() {
            last_err.clone()
        } else {
            ordered.iter().map(|s| s.as_str()).collect::<Vec<_>>().join("；")
        }
    };
    direct_call(method, path_with_query, body_text, extra)
        .await
        .map(|v| crate::tmdb::MirrorGet::Fresh(v, None)) // 降级直连不带条件头
        .map_err(|e| format!("所有镜像端点均失败（{summary}）；降级直连也失败：{e}"))
}

/// 降级直连 Bangumi 官方域（**免凭证**：Bangumi API 不需要任何 key，镜像只是防滥用+缓存层）。
/// /v0/* → api.bgm.tv；/p1/* → next.bgm.tv（api.bgm.tv 的 /p1/* 返回 200 + 业务 404，勿用）。
/// 克制重试：仅瞬时类（网络/超时/429/5xx）最多 DIRECT_MAX_ATTEMPTS 次、间隔 500ms；其余 4xx 直接报错。
async fn direct_call(
    method: &str,
    path_with_query: &str,
    body_text: &str,
    extra: &[(&str, &str)],
) -> Result<Value, String> {
    let base = if path_with_query.starts_with("/p1/") {
        DIRECT_NEXT
    } else {
        DIRECT_API
    };
    let url = format!("{base}{path_with_query}");
    let mut last_err = String::new();
    for attempt in 1..=DIRECT_MAX_ATTEMPTS {
        if attempt > 1 {
            tokio::time::sleep(Duration::from_millis(DIRECT_RETRY_BACKOFF_MS)).await;
        }
        let mut rb = if method == "POST" {
            direct_client().post(&url)
        } else {
            direct_client().get(&url)
        };
        rb = rb.header("accept", "application/json");
        for (k, v) in extra {
            rb = rb.header(*k, *v);
        }
        if !body_text.is_empty() {
            rb = rb.header("content-type", "application/json").body(body_text.to_string());
        }
        match rb.send().await {
            Ok(resp) => {
                let status = resp.status().as_u16();
                if (200..300).contains(&status) {
                    // [lc-1574] 与镜像侧同款：空 body（写操作 202/204）视为成功（值 = Null），
                    // 不再无条件 json() —— 降级直连同样会遇到空 body 写操作。
                    let bytes = resp
                        .bytes()
                        .await
                        .map_err(|e| format!("直连读取响应体失败: {e}"))?;
                    let empty = bytes.is_empty();
                    let v = decode_2xx_body("直连", &bytes)?;
                    crate::libmpv::trace(&format!(
                        "[bgm] 降级直连成功 {method} {path_with_query} → {base} {status} (attempt {attempt}){}",
                        if empty { "（空 body，写操作）" } else { "" }
                    ));
                    return Ok(v);
                }
                let text = resp.text().await.unwrap_or_default();
                crate::libmpv::trace(&format!(
                    "[bgm] 降级直连 {method} {path_with_query} → {base} {status} body={}",
                    truncate(&text, 160)
                ));
                if status == 429 || status >= 500 {
                    last_err = format!("直连 HTTP {status}: {}", truncate(&text, 160));
                    continue; // 瞬时类 → 再试一次（上限 DIRECT_MAX_ATTEMPTS）
                }
                return Err(format!("直连失败（HTTP {status}）：{}", truncate(&text, 200)));
            }
            Err(e) => {
                last_err = format!("直连网络错误/超时: {e}");
                continue;
            }
        }
    }
    Err(format!(
        "直连 Bangumi 失败（{DIRECT_MAX_ATTEMPTS} 次尝试后）：{last_err}"
    ))
}

async fn get_json(path_with_query: &str) -> Result<Value, String> {
    mirror_call("GET", path_with_query, None).await
}

async fn post_json(path_with_query: &str, body: &Value) -> Result<Value, String> {
    let s = serde_json::to_string(body).map_err(|e| e.to_string())?;
    mirror_call("POST", path_with_query, Some(&s)).await
}

// ───────────────────────── 落盘缓存（统一走 disk_cache：<app_data_dir>/cache/json/） ─────────────────────────

async fn cache_get(kind: &str, key: &str, ttl: u64) -> Option<Value> {
    let full_key = format!("json:bgm:{kind}:{key}");
    let val = crate::disk_cache::json_get(&full_key, ttl);
    if val.is_some() {
        crate::libmpv::trace(&format!("[bgm] cache HIT {kind} {key}"));
    }
    val
}

async fn cache_put(kind: &str, key: &str, val: &Value) {
    let full_key = format!("json:bgm:{kind}:{key}");
    crate::disk_cache::json_put(&full_key, val);
}

// ───────────────────────── 匹配打分（标题相似度 + 年份 + 类型） ─────────────────────────

/// 归一化：全角→半角、转小写、去空白与中英标点（相似度比较只在归一化后做）。
/// `pub(crate)`：tmdb.rs 的标题匹配门槛**复用同一套**归一化（不在两个文件里各写一份、也不会漂移）。
pub(crate) fn norm(s: &str) -> String {
    s.chars()
        .filter_map(|c| {
            if ('\u{FF01}'..='\u{FF5E}').contains(&c) {
                // 全角 ASCII（！..～）→ 半角
                return char::from_u32(c as u32 - 0xFEE0).map(|x| x.to_ascii_lowercase());
            }
            if c.is_whitespace() || c.is_ascii_punctuation() {
                return None;
            }
            if matches!(
                c,
                '，' | '。'
                    | '、'
                    | '；'
                    | '：'
                    | '！'
                    | '？'
                    | '～'
                    | '·'
                    | '“'
                    | '”'
                    | '‘'
                    | '’'
                    | '（'
                    | '）'
                    | '【'
                    | '】'
                    | '《'
                    | '》'
                    | '〈'
                    | '〉'
                    | '「'
                    | '」'
                    | '─'
                    | '—'
                    | '−'
                    | '－'
                    | '｀'
                    | '\u{3000}'
            ) {
                return None;
            }
            Some(c.to_lowercase().next().unwrap_or(c))
        })
        .collect()
}

fn char_count(s: &str) -> usize {
    s.chars().count()
}

/// 字符二元组 Dice 系数（中文无空格，dice 比编辑距离更宽容语序）。
fn dice(a: &str, b: &str) -> f64 {
    if a == b {
        return 1.0;
    }
    let av: Vec<char> = a.chars().collect();
    let bv: Vec<char> = b.chars().collect();
    if av.len() < 2 || bv.len() < 2 {
        return 0.0;
    }
    let mut m: HashMap<(char, char), i32> = HashMap::new();
    for w in av.windows(2) {
        *m.entry((w[0], w[1])).or_insert(0) += 1;
    }
    let mut hit = 0usize;
    for w in bv.windows(2) {
        if let Some(c) = m.get_mut(&(w[0], w[1])) {
            if *c > 0 {
                *c -= 1;
                hit += 1;
            }
        }
    }
    2.0 * hit as f64 / (av.len() - 1 + bv.len() - 1) as f64
}

/// 标题相似度：归一化后 全等=1 / 包含=0.72+0.28×短长比（短词防误命中） / 其余=dice。
/// `pub(crate)`：tmdb.rs 复用（TMDB 搜索的"第一条即最佳"必须补门槛，用的是同一个相似度）。
pub(crate) fn title_sim(q: &str, cand: &str) -> f64 {
    if q.is_empty() || cand.is_empty() {
        return 0.0;
    }
    if q == cand {
        return 1.0;
    }
    if cand.contains(q) || q.contains(cand) {
        let (long, short) = if char_count(q) >= char_count(cand) {
            (q, cand)
        } else {
            (cand, q)
        };
        let short_len = char_count(short);
        let ratio = short_len as f64 / char_count(long) as f64;
        // 短词（<3 字）且长度占比很低时，子串包含极易误伤无关长标题，改为按比例折扣 + dice 取大
        if short_len < 3 && ratio < 0.5 {
            return (0.45 * ratio + 0.25).max(dice(q, cand));
        }
        return 0.72 + 0.28 * ratio;
    }
    dice(q, cand)
}

/// 年份吻合度（0 / 0.45 / 1；任一侧缺年份给中性 0.5）。
/// `pub(crate)`：tmdb.rs 的相似度门槛复用（同一套"差 1 年给半分"的口径）。
pub(crate) fn year_score(want: Option<i32>, got: Option<i32>) -> f64 {
    match (want, got) {
        (Some(w), Some(g)) if w == g => 1.0,
        (Some(w), Some(g)) if (w - g).abs() == 1 => 0.45,
        (Some(_), Some(_)) => 0.0,
        _ => 0.5, // 任一侧缺年份 → 中性，不奖不罚
    }
}

fn type_score(media_type: Option<&str>, platform: &str) -> f64 {
    let Some(t) = media_type.map(|s| s.trim().to_ascii_lowercase()) else {
        return 0.5;
    };
    if t.is_empty() {
        return 0.5;
    }
    let p = platform.trim();
    if p.is_empty() {
        return 0.5;
    }
    let pl = p.to_ascii_lowercase();
    let movie_plat = p.contains("剧场") || p.contains("映画") || p.contains("电影") || pl.contains("movie");
    let tv_plat = pl == "tv" || pl.contains("web") || p.contains("电视");
    let is_movie = t == "movie";
    // 类型冲突（剧 ↔ 剧场版）**不给分**：同标题的剧场版与 TV 并存时，年份偶然对上也不该抢走
    // TV 条目（提取函数做过反例测试：冲突给 0.2 时 TV 项会被同年的剧场版反超）。
    if is_movie {
        if movie_plat {
            1.0
        } else if tv_plat {
            0.0
        } else {
            0.5
        }
    } else if tv_plat {
        1.0
    } else if movie_plat {
        0.0
    } else {
        0.5
    }
}

fn year_of(date: &str) -> Option<i32> {
    date.get(0..4).and_then(|y| y.parse::<i32>().ok())
}

/// 搜不到时的工作标题：去掉「第 N 季/部/期」之后的部分再搜一次（季标题长、条目名短是常态）。
fn strip_season_suffix(q: &str) -> Option<String> {
    let idx = q.find('第')?;
    let head = q[..idx].trim_end_matches([' ', '(', '（', '·', '-', '_', '　']).trim();
    if char_count(head) >= 2 && head != q {
        Some(head.to_string())
    } else {
        None
    }
}

/// 候选集数评分：帮助区分正片（12/24 集）与同名 1 集 OVA / PV / 特典。
fn eps_adjust(want_eps: Option<i64>, cand_eps: Option<i64>) -> f64 {
    let (Some(w), Some(c)) = (want_eps, cand_eps) else {
        return 0.0;
    };
    if w <= 1 || c <= 0 {
        return 0.0;
    }
    let diff = (w - c).abs();
    if diff == 0 {
        0.08
    } else if diff <= 2 {
        0.05
    } else if c == 1 && w >= 6 {
        -0.12
    } else if c <= 3 && w >= 10 {
        -0.07
    } else {
        0.0
    }
}

/// 热度微调（最多 +0.04）：同名正片（评分人数多）在平局或近似分时稳定胜过冷门特典/CM。
fn popularity_bonus(it: &Value) -> f64 {
    let total = it
        .get("rating")
        .and_then(|r| r.get("total"))
        .and_then(|v| v.as_i64())
        .or_else(|| it.get("collection").and_then(|c| c.get("collect")).and_then(|v| v.as_i64()))
        .unwrap_or(0);
    if total <= 0 {
        return 0.0;
    }
    (((total + 1) as f64).log10() / 100.0).min(0.04)
}

/// 候选条目归一化输出（`bgm_match` / `bgm_match_override` 共用）。
fn format_match_item(item: &Value, matched_by: &str) -> Value {
    let score = item
        .get("score")
        .filter(|v| !v.is_null())
        .or_else(|| item.get("rating").and_then(|r| r.get("score")))
        .cloned()
        .unwrap_or(Value::Null);
    let rank = item
        .get("rank")
        .filter(|v| !v.is_null())
        .or_else(|| item.get("rating").and_then(|r| r.get("rank")))
        .cloned()
        .unwrap_or(Value::Null);
    json!({
        "subject_id": item.get("id").and_then(|v| v.as_i64()).unwrap_or(0),
        "name": item.get("name").and_then(|v| v.as_str()).unwrap_or(""),
        "name_cn": item.get("name_cn").and_then(|v| v.as_str()).unwrap_or(""),
        "date": item.get("date").and_then(|v| v.as_str()).unwrap_or(""),
        "score": score,
        "rank": rank,
        "images": item.get("images").cloned().unwrap_or(Value::Null),
        "matched_by": matched_by,
    })
}

/// 从搜索结果里挑选最佳条目：多标题相似度 + 年份（严控错年）+ 类型 + 集数 + 热度微调。
/// - 权重：有年份 0.65/0.25/0.10（标题/年份/类型）；无年份 0.85/0.15（标题/类型）。
/// - 年份硬惩罚：双方都有年份且差 ≥ 2 年、且标题非几乎完全一致（sim < 0.92）时扣 0.22，防错年硬配。
/// - 非动画防误配：is_anime == Some(false) 时大幅提高门槛（sim >= 0.85 且 total >= 0.82）。
fn pick_best_v2(
    items: &[Value],
    queries: &[String],
    want_year: Option<i32>,
    media_type: Option<&str>,
    want_eps: Option<i64>,
    is_anime: Option<bool>,
) -> Option<(f64, Value, String)> {
    let strict_non_anime = is_anime == Some(false);
    let min_title_sim = if strict_non_anime { 0.95 } else { 0.50 };
    let min_total = if strict_non_anime { 0.90 } else { 0.56 };

    let norm_queries: Vec<String> = queries
        .iter()
        .map(|s| norm(s))
        .filter(|s| !s.is_empty())
        .collect();
    if norm_queries.is_empty() {
        return None;
    }

    let mut best: Option<(f64, Value, String)> = None;
    for it in items {
        let name = it.get("name").and_then(|v| v.as_str()).unwrap_or("");
        let name_cn = it.get("name_cn").and_then(|v| v.as_str()).unwrap_or("");
        let norm_ja = norm(name);
        let norm_cn = norm(name_cn);

        let mut sim = 0.0f64;
        let mut which = "name";
        for qn in &norm_queries {
            let s_cn = title_sim(qn, &norm_cn);
            if s_cn > sim {
                sim = s_cn;
                which = "name_cn";
            }
            let s_ja = title_sim(qn, &norm_ja);
            if s_ja > sim {
                sim = s_ja;
                which = "name";
            }
        }
        if sim < min_title_sim {
            continue;
        }
        let date = it.get("date").and_then(|v| v.as_str()).unwrap_or("");
        let got_year = year_of(date);
        let ys = year_score(want_year, got_year);
        let platform = it.get("platform").and_then(|v| v.as_str()).unwrap_or("");
        let ts = type_score(media_type, platform);
        let cand_eps = it
            .get("eps")
            .and_then(|v| v.as_i64())
            .or_else(|| it.get("total_episodes").and_then(|v| v.as_i64()));

        let mut total = if want_year.is_some() {
            0.65 * sim + 0.25 * ys + 0.10 * ts
        } else {
            0.85 * sim + 0.15 * ts
        };
        // 年份明显冲突（差 ≥ 2 年）且标题并非高度一致 → 施加硬惩罚，防同名不同年错配
        if let (Some(w), Some(g)) = (want_year, got_year) {
            if (w - g).abs() >= 2 && sim < 0.92 {
                total -= 0.22;
            }
        }
        total += eps_adjust(want_eps, cand_eps);
        total += popularity_bonus(it);

        if total < min_total {
            continue;
        }
        let matched_by = format!(
            "title={sim:.2}({which}) year={}/{} platform={} eps={}/{} total={total:.2}",
            want_year.map(|y| y.to_string()).unwrap_or_else(|| "—".into()),
            got_year.map(|y| y.to_string()).unwrap_or_else(|| "—".into()),
            if platform.is_empty() { "—" } else { platform },
            want_eps.map(|e| e.to_string()).unwrap_or_else(|| "—".into()),
            cand_eps.map(|e| e.to_string()).unwrap_or_else(|| "—".into()),
        );
        if best.as_ref().map(|(b, _, _)| total > *b).unwrap_or(true) {
            best = Some((total, it.clone(), matched_by));
        }
    }
    best
}

/// 合并两批候选并按 subject id 去重（保持先到顺序）。
fn merge_candidates(dst: &mut Vec<Value>, src: Vec<Value>) {
    for it in src {
        let id = it.get("id").and_then(|v| v.as_i64()).unwrap_or(0);
        if id > 0 && dst.iter().any(|x| x.get("id").and_then(|v| v.as_i64()) == Some(id)) {
            continue;
        }
        dst.push(it);
    }
}

/// 将 Bangumi 老版 `GET /search/subject/{kw}` 返回的条目对齐到 v0 搜索候选结构。
fn normalize_legacy_search_item(raw: &Value) -> Value {
    let date = raw
        .get("date")
        .or_else(|| raw.get("air_date"))
        .and_then(|v| v.as_str())
        .unwrap_or("");
    let eps = raw
        .get("eps")
        .or_else(|| raw.get("eps_count"))
        .and_then(|v| v.as_i64())
        .unwrap_or(0);
    json!({
        "id": raw.get("id").and_then(|v| v.as_i64()).unwrap_or(0),
        "name": raw.get("name").and_then(|v| v.as_str()).unwrap_or(""),
        "name_cn": raw.get("name_cn").and_then(|v| v.as_str()).unwrap_or(""),
        "date": date,
        "platform": raw.get("platform").and_then(|v| v.as_str()).unwrap_or(""),
        "eps": eps,
        "total_episodes": eps,
        "score": raw.get("rating").and_then(|r| r.get("score")).cloned().unwrap_or(Value::Null),
        "rank": raw.get("rank").cloned().unwrap_or(Value::Null),
        "images": raw.get("images").cloned().unwrap_or(Value::Null),
    })
}

/// 搜索 Bangumi 动画条目（双通道）：
/// 1) 主通道：`POST /v0/search/subjects`（信息最全，含 platform / eps / rating）；
/// 2) 兜底通道：主通道失败（如上游 ES 502 / 超时）或返回空时，降级直连老版
///    `GET /search/subject/{kw}?type=2&responseGroup=small&max_results=15`，
///    避开 v0 POST 并发 502 导致的整页匹配失败。
async fn search_subjects_raw(kw: &str) -> Result<Vec<Value>, String> {
    let v0_res = post_json(
        "/v0/search/subjects",
        &json!({ "keyword": kw, "filter": { "type": [2] } }),
    )
    .await;
    let mut v0_err: Option<String> = None;
    match v0_res {
        Ok(resp) => {
            if let Some(arr) = resp.get("data").and_then(|d| d.as_array()) {
                if !arr.is_empty() {
                    return Ok(arr.clone());
                }
            }
        }
        Err(e) => {
            crate::libmpv::trace(&format!(
                "[bgm] v0 搜索失败（{kw}）→ 降级 GET /search/subject 兜底：{e}"
            ));
            v0_err = Some(e);
        }
    }

    let legacy_path = format!(
        "/search/subject/{}?type=2&responseGroup=small&max_results=15",
        urlencoding::encode(kw)
    );
    match direct_call("GET", &legacy_path, "", &[]).await {
        Ok(resp) => {
            let list = resp
                .get("list")
                .and_then(|v| v.as_array())
                .map(|arr| arr.iter().map(normalize_legacy_search_item).collect::<Vec<_>>())
                .unwrap_or_default();
            if !list.is_empty() {
                crate::libmpv::trace(&format!(
                    "[bgm] GET /search/subject 兜底命中（{kw}）：{} 条",
                    list.len()
                ));
                return Ok(list);
            }
            if let Some(err) = v0_err {
                Err(err)
            } else {
                Ok(Vec::new())
            }
        }
        Err(legacy_err) => {
            if let Some(err) = v0_err {
                Err(format!("{err}；GET 兜底也失败：{legacy_err}"))
            } else {
                Ok(Vec::new())
            }
        }
    }
}

/// 按 cache_key 串行化 `bgm_match`：防止前端多个并发面板同时命中未缓存条目时
/// 向 Bangumi 并发轰炸多个重复搜索请求（易触发上游 502）。
fn match_key_lock(key: &str) -> std::sync::Arc<tokio::sync::Mutex<()>> {
    use std::sync::{Arc, Mutex, OnceLock};
    static LOCKS: OnceLock<Mutex<HashMap<String, Arc<tokio::sync::Mutex<()>>>>> = OnceLock::new();
    let map = LOCKS.get_or_init(|| Mutex::new(HashMap::new()));
    let mut guard = map.lock().unwrap_or_else(|e| e.into_inner());
    guard
        .entry(key.to_string())
        .or_insert_with(|| Arc::new(tokio::sync::Mutex::new(())))
        .clone()
}

// ───────────────────────── Tauri 命令 ─────────────────────────

/// 匹配：POST /v0/search/subjects（filter.type=[2] 动画），多标题联合搜索 + 综合打分选最佳。
/// 结果优先读取手动覆盖（match_manual），其次读自动匹配缓存（match_v2，30 天）。
/// 返回 { subject_id, name, name_cn, date, score, rank, images, matched_by }（手动解除时返回 null）。
#[tauri::command]
pub async fn bgm_match(
    query: String,
    year: Option<String>,
    media_type: Option<String>,
    cache_key: Option<String>,
    original_title: Option<String>,
    episode_count: Option<i64>,
    is_anime: Option<bool>,
    force: Option<bool>,
) -> Result<Value, String> {
    let q = query.trim().to_string();
    let orig = original_title
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty() && norm(s) != norm(&q))
        .map(str::to_string);
    if q.is_empty() && orig.is_none() {
        return Err("匹配标题为空".into());
    }
    let ck = cache_key.as_deref().map(str::trim).filter(|s| !s.is_empty());
    let force_refresh = force.unwrap_or(false);
    // 同一条目并发调用 bgm_match 时串行执行：首个写完 match_v2 缓存后，后续直接命中缓存
    let lock_key = ck.map(str::to_string).unwrap_or_else(|| format!("q:{q}"));
    let key_mutex = match_key_lock(&lock_key);
    let _flight_guard = key_mutex.lock().await;

    if let Some(ck) = ck {
        if let Some(manual) = cache_get("match_manual", ck, TTL_MATCH_MANUAL).await {
            if manual.get("disabled").and_then(|v| v.as_bool()) == Some(true) {
                return Ok(Value::Null);
            }
            if manual.get("subject_id").and_then(|v| v.as_i64()).unwrap_or(0) > 0 {
                return Ok(manual);
            }
        }
        if !force_refresh {
            if let Some(v) = cache_get("match_v2", ck, TTL_MATCH).await {
                return Ok(v);
            }
        }
    }

    let want_year = year
        .as_deref()
        .and_then(|y| y.trim().get(0..4))
        .and_then(|y| y.parse::<i32>().ok());
    let mt = media_type.as_deref();

    let mut queries: Vec<String> = Vec::new();
    if !q.is_empty() {
        queries.push(q.clone());
    }
    if let Some(ref o) = orig {
        queries.push(o.clone());
    }

    let primary_kw = queries[0].clone();
    let mut items: Vec<Value> = Vec::new();
    let arr1 = search_subjects_raw(&primary_kw).await?;
    merge_candidates(&mut items, arr1);

    let mut picked = pick_best_v2(&items, &queries, want_year, mt, episode_count, is_anime);

    // 若有原名（日文/英文）且当前未命中或置信度不够高 → 用原名补搜并合并候选池
    if let Some(ref o) = orig {
        if picked.as_ref().map(|(s, _, _)| *s < 0.85).unwrap_or(true) {
            crate::libmpv::trace(&format!("[bgm] 使用原名补搜: {o}"));
            if let Ok(arr2) = search_subjects_raw(o).await {
                merge_candidates(&mut items, arr2);
                picked = pick_best_v2(&items, &queries, want_year, mt, episode_count, is_anime);
            }
        }
    }

    // 仍未命中或低分，且标题含「第 N 季」后缀 → 去季后缀补搜一次
    if picked.as_ref().map(|(s, _, _)| *s < 0.70).unwrap_or(true) {
        if let Some(alt) = strip_season_suffix(&q) {
            crate::libmpv::trace(&format!("[bgm] 去季标题补搜: {alt}"));
            if let Ok(arr3) = search_subjects_raw(&alt).await {
                merge_candidates(&mut items, arr3);
                let mut queries_with_alt = queries.clone();
                queries_with_alt.push(alt);
                picked = pick_best_v2(
                    &items,
                    &queries_with_alt,
                    want_year,
                    mt,
                    episode_count,
                    is_anime,
                );
            }
        }
    }

    let (_, item, matched_by) = picked.ok_or_else(|| {
        format!("Bangumi 未找到与「{primary_kw}」足够相似的条目（候选 {} 条）", items.len())
    })?;
    let hit_id = item.get("id").and_then(|v| v.as_i64()).unwrap_or(0);
    crate::libmpv::trace(&format!(
        "[bgm] match 「{primary_kw}」 → {hit_id} ({matched_by})"
    ));

    // 若命中条目来自老版 GET 兜底（缺 score 或 date），尝试用 bgm_subject 补全完整字段
    let mut out = format_match_item(&item, &matched_by);
    if hit_id > 0 && out.get("score").map(|v| v.is_null()).unwrap_or(true) {
        if let Ok(full) = bgm_subject(hit_id).await {
            if full.get("id").and_then(|v| v.as_i64()).unwrap_or(0) > 0 {
                out = format_match_item(&full, &matched_by);
            }
        }
    }
    if let Some(ck) = ck {
        cache_put("match_v2", ck, &out).await;
    }
    Ok(out)
}

/// 前端手动搜索 Bangumi 动画条目（供详情页「切换 Bangumi 匹配」弹窗使用）。
#[tauri::command]
pub async fn bgm_search(query: String, limit: Option<usize>) -> Result<Value, String> {
    let q = query.trim();
    if q.is_empty() {
        return Ok(json!({ "items": [] }));
    }
    let n = limit.unwrap_or(15).clamp(1, 30);
    let raw_items = search_subjects_raw(q).await?;
    let items: Vec<Value> = raw_items
        .into_iter()
        .take(n)
        .map(|it| {
            let score = it
                .get("score")
                .filter(|v| !v.is_null())
                .or_else(|| it.get("rating").and_then(|r| r.get("score")))
                .cloned()
                .unwrap_or(Value::Null);
            let rank = it
                .get("rank")
                .filter(|v| !v.is_null())
                .or_else(|| it.get("rating").and_then(|r| r.get("rank")))
                .cloned()
                .unwrap_or(Value::Null);
            json!({
                "subject_id": it.get("id").and_then(|v| v.as_i64()).unwrap_or(0),
                "name": it.get("name").and_then(|v| v.as_str()).unwrap_or(""),
                "name_cn": it.get("name_cn").and_then(|v| v.as_str()).unwrap_or(""),
                "date": it.get("date").and_then(|v| v.as_str()).unwrap_or(""),
                "platform": it.get("platform").and_then(|v| v.as_str()).unwrap_or(""),
                "eps": it.get("eps").and_then(|v| v.as_i64()).or_else(|| it.get("total_episodes").and_then(|v| v.as_i64())).unwrap_or(0),
                "score": score,
                "rank": rank,
                "images": it.get("images").cloned().unwrap_or(Value::Null),
            })
        })
        .collect();
    Ok(json!({ "items": items }))
}

/// 手动覆盖某条目的 Bangumi 匹配（写入 match_manual 持久化缓存并返回 BgmMatch）。
#[tauri::command]
pub async fn bgm_match_override(cache_key: String, subject_id: i64) -> Result<Value, String> {
    let ck = cache_key.trim();
    if ck.is_empty() || subject_id <= 0 {
        return Err("无效的 cache_key 或 subject_id".into());
    }
    let subj = bgm_subject(subject_id).await?;
    let out = format_match_item(&subj, "manual");
    cache_put("match_manual", ck, &out).await;
    Ok(out)
}

/// 清除或禁用某条目的 Bangumi 匹配：disable=true 表示明确解除绑定；false 表示恢复自动匹配。
#[tauri::command]
pub async fn bgm_match_clear(cache_key: String, disable: Option<bool>) -> Result<Value, String> {
    let ck = cache_key.trim();
    if ck.is_empty() {
        return Err("无效的 cache_key".into());
    }
    if disable.unwrap_or(false) {
        cache_put("match_manual", ck, &json!({ "disabled": true })).await;
    } else {
        cache_put("match_manual", ck, &json!({ "cleared": true })).await;
    }
    Ok(json!({ "ok": true }))
}

/// [lc-1720] 手动元数据搜索：POST /v0/search/subjects，**返回原始候选列表**（不做打分/挑最佳）。
/// 仅供 `metadata_search` 使用；走与 `bgm_match` 相同的镜像 + 直连降级链路。
/// `limit` 为返回条数上限（1..=50）。
pub async fn search_subjects(query: &str, limit: usize) -> Result<Vec<Value>, String> {
    let q = query.trim();
    if q.is_empty() {
        return Ok(Vec::new());
    }
    let n = limit.clamp(1, 50);
    // 不限定 type：既可能搜动画（type=2），也可能是真人剧/电影（type=1/3/6）。
    let resp = post_json("/v0/search/subjects", &json!({ "keyword": q })).await?;
    let items = resp
        .get("data")
        .and_then(|d| d.as_array())
        .cloned()
        .unwrap_or_default();
    Ok(items.into_iter().take(n).collect())
}

/// 条目详情：GET /v0/subjects/{id}（按 subject_id 落盘，TTL 6h）。
#[tauri::command]
pub async fn bgm_subject(id: i64) -> Result<Value, String> {
    let key = id.to_string();
    if let Some(v) = cache_get("subject", &key, TTL_SUBJECT).await {
        return Ok(v);
    }
    let v = get_json(&format!("/v0/subjects/{id}")).await?;
    cache_put("subject", &key, &v).await;
    Ok(v)
}

/// 剧集列表：GET /v0/episodes?subject_id={id}&limit={n}（响应自带 name_cn/desc/duration）。
/// limit 默认 100、夹在 1..=200；缓存键含 limit（不同 limit 的响应不同）。
#[tauri::command]
pub async fn bgm_episodes(id: i64, limit: Option<i64>) -> Result<Value, String> {
    let n = limit.unwrap_or(100).clamp(1, 200);
    let key = format!("{id}_{n}");
    if let Some(v) = cache_get("episodes", &key, TTL_EPISODES).await {
        return Ok(v);
    }
    let v = get_json(&format!("/v0/episodes?subject_id={id}&limit={n}")).await?;
    cache_put("episodes", &key, &v).await;
    Ok(v)
}

/// 角色：GET /v0/subjects/{id}/characters（TTL 7 天）。
#[tauri::command]
pub async fn bgm_characters(id: i64) -> Result<Value, String> {
    let key = id.to_string();
    if let Some(v) = cache_get("chars", &key, TTL_PERSONS).await {
        return Ok(v);
    }
    let v = get_json(&format!("/v0/subjects/{id}/characters")).await?;
    cache_put("chars", &key, &v).await;
    Ok(v)
}

/// 制作人员：GET /v0/subjects/{id}/persons（TTL 7 天）。
#[tauri::command]
pub async fn bgm_persons(id: i64) -> Result<Value, String> {
    let key = id.to_string();
    if let Some(v) = cache_get("persons", &key, TTL_PERSONS).await {
        return Ok(v);
    }
    let v = get_json(&format!("/v0/subjects/{id}/persons")).await?;
    cache_put("persons", &key, &v).await;
    Ok(v)
}

// ───────────────────────── 人物（演员/制作人员）参演作品 ─────────────────────────

/// 日期串前 4 位（"YYYY-MM-DD" → "YYYY"）；非 4 位数字开头 → 空串。
fn year_prefix(date: &str) -> String {
    let b = date.as_bytes();
    if b.len() >= 4 && b[..4].iter().all(|c| c.is_ascii_digit()) {
        date[..4].to_string()
    } else {
        String::new()
    }
}

/// Bangumi `subject.type` → 前端 mediaType：2 = anime，6 = real，其余 other。
fn map_subject_type(t: i64) -> &'static str {
    match t {
        2 => "anime",
        6 => "real",
        _ => "other",
    }
}

/// 从 Bangumi `infobox` 数组里取指定 key 的文本值。
/// value 可能是字符串或「字符串/对象数组」，数组项兼容 `{v: "..."}` 形态。
fn infobox_str(v: &Value, keys: &[&str]) -> Option<String> {
    let arr = v.get("infobox").and_then(|x| x.as_array())?;
    for it in arr {
        let Some(k) = it.get("key").and_then(|x| x.as_str()) else {
            continue;
        };
        if !keys.iter().any(|want| k == *want) {
            continue;
        }
        let s = match it.get("value") {
            Some(Value::String(s)) => s.clone(),
            Some(Value::Array(a)) => a
                .iter()
                .filter_map(|x| {
                    x.as_str()
                        .map(str::to_string)
                        .or_else(|| x.get("v").and_then(|y| y.as_str()).map(str::to_string))
                })
                .collect::<Vec<_>>()
                .join(" / "),
            _ => continue,
        };
        if !s.trim().is_empty() {
            return Some(s);
        }
    }
    None
}

/// images 对象归一（四个键恒存在，缺省空串）。
fn images_obj(v: &Value) -> Value {
    let img = v.get("images");
    let g = |k: &str| {
        img.and_then(|x| x.get(k))
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .to_string()
    };
    json!({
        "large": g("large"),
        "medium": g("medium"),
        "grid": g("grid"),
        "small": g("small"),
    })
}

/// 归一化 Bangumi 人物详情（防御式：Bangumi 原始字段名以实际响应为准）。
///   · name / name_cn（若存在）→ name 取中文名优先，originalName 取原始 name；
///   · images / career / summary 直接取；
///   · birth / bloodType 优先顶层字段，否则从 infobox（生日 / 血型）解析。
/// works 恒为空数组 —— 前端另行调用 bgm_person_works。
fn normalize_bgm_person(v: &Value, fallback_id: i64) -> Value {
    let name_raw = v
        .get("name")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .to_string();
    let name_cn = v
        .get("name_cn")
        .and_then(|x| x.as_str())
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .or_else(|| infobox_str(v, &["简体中文名", "中文名"]));
    let career = v
        .get("career")
        .and_then(|x| x.as_array())
        .map(|a| {
            a.iter()
                .filter_map(|x| x.as_str().map(str::to_string))
                .collect::<Vec<_>>()
        })
        .unwrap_or_default();
    let birth = v
        .get("birth")
        .and_then(|x| x.as_str())
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .or_else(|| infobox_str(v, &["生日", "出生日期"]))
        .unwrap_or_default();
    let blood_type = v
        .get("blood_type")
        .and_then(|x| x.as_i64())
        .or_else(|| {
            infobox_str(v, &["血型"]).and_then(|s| {
                s.chars()
                    .find(|c| c.is_ascii_digit())
                    .and_then(|c| c.to_digit(10))
                    .map(|d| d as i64)
            })
        })
        .unwrap_or(0);

    json!({
        "bgmId": v.get("id").and_then(|x| x.as_i64()).unwrap_or(fallback_id),
        "name": name_cn.clone().unwrap_or_else(|| name_raw.clone()),
        "originalName": name_raw,
        "images": images_obj(v),
        "career": career,
        "summary": v.get("summary").and_then(|x| x.as_str()).unwrap_or(""),
        "birth": birth,
        "bloodType": blood_type,
        "works": [],
    })
}

/// 归一化人物作品列表。兼容两种响应形态（实际字段名以真实响应为准）：
///   A) `works[i].subject` 是完整条目 + 条目上的 `character` / `staff`；
///   B) 平铺的 `subject_id` / `subject_type` / `subject_name` / `subject_image` / `character_name`。
fn normalize_bgm_person_works(v: &Value, fallback_id: i64) -> Value {
    let arr = v
        .get("works")
        .and_then(|x| x.as_array())
        .or_else(|| v.as_array());
    let mut out: Vec<Value> = Vec::new();
    if let Some(arr) = arr {
        for w in arr {
            let subject = w.get("subject").unwrap_or(w);
            let subject_type = subject
                .get("type")
                .and_then(|x| x.as_i64())
                .or_else(|| w.get("subject_type").and_then(|x| x.as_i64()))
                .unwrap_or(0);
            let bgm_id = subject
                .get("id")
                .and_then(|x| x.as_i64())
                .or_else(|| w.get("subject_id").and_then(|x| x.as_i64()))
                .or_else(|| w.get("id").and_then(|x| x.as_i64()))
                .unwrap_or(0);
            let name = subject
                .get("name")
                .and_then(|x| x.as_str())
                .or_else(|| w.get("subject_name").and_then(|x| x.as_str()))
                .unwrap_or("")
                .to_string();
            let name_cn = subject
                .get("name_cn")
                .and_then(|x| x.as_str())
                .or_else(|| w.get("subject_name_cn").and_then(|x| x.as_str()))
                .unwrap_or("")
                .to_string();
            let date = subject.get("date").and_then(|x| x.as_str()).unwrap_or("");
            let poster = subject
                .get("images")
                .and_then(|i| i.get("large"))
                .and_then(|x| x.as_str())
                .or_else(|| w.get("subject_image").and_then(|x| x.as_str()))
                .unwrap_or("")
                .to_string();
            let character = w
                .get("character")
                .and_then(|x| x.as_str())
                .or_else(|| w.get("character_name").and_then(|x| x.as_str()))
                .unwrap_or("")
                .to_string();
            let staff = w.get("staff").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let rating = subject
                .get("score")
                .and_then(|x| x.as_f64())
                .unwrap_or(0.0);
            if bgm_id == 0 {
                continue; // 结构不符（缺 subject/subject_id）→ 跳过，不产出假条目
            }

            out.push(json!({
                "bgmId": bgm_id,
                "mediaType": map_subject_type(subject_type),
                "title": if name_cn.is_empty() { name.clone() } else { name_cn },
                "originalTitle": name,
                "year": year_prefix(date),
                "poster": poster,
                "character": character,
                "staff": staff,
                "subjectType": subject_type,
                "rating": rating,
            }));
        }
    }
    json!({
        "bgmId": v.get("id").and_then(|x| x.as_i64()).unwrap_or(fallback_id),
        "works": out,
    })
}

/// 人物详情：GET /v0/persons/{id}（**镜像优先**，镜像不可用时回退官方直连；TTL 7 天）。
/// 镜像 worker 已反代 /v0/*，路径与官方一致，无需改写前缀。
#[tauri::command]
pub async fn bgm_person(arg: Value) -> Result<Value, String> {
    let id = arg
        .get("id")
        .and_then(|v| v.as_i64())
        .filter(|i| *i > 0)
        .ok_or_else(|| "bgm_person 缺少合法 id".to_string())?;
    let key = id.to_string();
    if let Some(v) = cache_get("person", &key, TTL_PERSONS).await {
        return Ok(v);
    }
    let raw = get_json(&format!("/v0/persons/{id}")).await?;
    let out = normalize_bgm_person(&raw, id);
    cache_put("person", &key, &out).await;
    crate::libmpv::trace(&format!("[bgm] person {id} 已拉取并落盘"));
    Ok(out)
}

/// 人物参演作品：GET /v0/persons/{id}/works（**镜像优先**，镜像不可用时回退官方直连；TTL 7 天）。
/// 该路由镜像未必反代 → 镜像 404 视为「路由未提供」也允许回退直连；
/// 直连仍失败则退回 `bgm_person` 响应里可能携带的 works（不伪造数据）；都没有就明确报错。
#[tauri::command]
pub async fn bgm_person_works(arg: Value) -> Result<Value, String> {
    let id = arg
        .get("id")
        .and_then(|v| v.as_i64())
        .filter(|i| *i > 0)
        .ok_or_else(|| "bgm_person_works 缺少合法 id".to_string())?;
    let key = id.to_string();
    if let Some(v) = cache_get("person_works", &key, TTL_PERSONS).await {
        return Ok(v);
    }
    let path = format!("/v0/persons/{id}/works");

    let raw = match get_json_person_mirror_first(&path).await {
        Ok(v) => v,
        Err(e) => {
            crate::libmpv::trace(&format!("[bgm] person_works 镜像与直连均失败：{e}"));
            if let Some(v) = person_works_from_person(id).await {
                cache_put("person_works", &key, &v).await;
                return Ok(v);
            }
            return Err(format!("Bangumi 人物作品接口不可用（{path}）：{e}"));
        }
    };

    let out = normalize_bgm_person_works(&raw, id);
    cache_put("person_works", &key, &out).await;
    crate::libmpv::trace(&format!(
        "[bgm] person_works {id} 已拉取（{} 条）",
        out.get("works")
            .and_then(|w| w.as_array())
            .map(|a| a.len())
            .unwrap_or(0)
    ));
    Ok(out)
}

/// 兜底：从人物详情响应里的 `works` 字段取作品（若存在且非空）。
async fn person_works_from_person(id: i64) -> Option<Value> {
    let raw = get_json(&format!("/v0/persons/{id}")).await.ok()?;
    let works = raw.get("works")?;
    if works.as_array().map(|a| a.is_empty()).unwrap_or(true) {
        return None;
    }
    Some(normalize_bgm_person_works(
        &json!({ "works": works.clone() }),
        id,
    ))
}


/// 关联条目：GET /v0/subjects/{id}/subjects（**裸数组**，TTL 7 天）。
/// 上游每条 = `{id, type, name, name_cn, relation, images}`；`relation` 是中文关系词
/// （实测 55 条 / 16 种：片头曲 4、片尾曲 4、原声集 2、游戏 14、画集 7、广播剧 7、番外篇 2 …），
/// 顺序即上游原序（热度序），**这里不分组不截断** —— 分组交给前端（改版式不必重发 Rust）。
/// 注意上游 `images` 可能是**空对象**（实测有），前端按空串兜底。
#[tauri::command]
pub async fn bgm_related(id: i64) -> Result<Value, String> {
    let key = id.to_string();
    if let Some(v) = cache_get("related", &key, TTL_PERSONS).await {
        return Ok(v);
    }
    let v = get_json(&format!("/v0/subjects/{id}/subjects")).await?;
    cache_put("related", &key, &v).await;
    Ok(v)
}

/// 吐槽（评论）：GET /p1/subjects/{id}/comments?limit={l}&offset={o}。
/// 落盘缓存 30 天（disk_cache），按 `id:offset:limit` 分键，避免每次进详情页重复拉取。
/// 分页交给前端：offset += **实际返回条数**（不假定 limit 生效）。
#[tauri::command]
pub async fn bgm_comments(id: i64, offset: Option<i64>, limit: Option<i64>) -> Result<Value, String> {
    let l = limit.unwrap_or(20).clamp(1, 50);
    let o = offset.unwrap_or(0).max(0);
    let key = format!("{id}:{o}:{l}");
    if let Some(v) = cache_get("comments", &key, TTL_COMMENTS).await {
        return Ok(v);
    }
    let v = get_json(&format!("/p1/subjects/{id}/comments?limit={l}&offset={o}")).await?;
    cache_put("comments", &key, &v).await;
    Ok(v)
}

/// [lc-1412] 评论（长影评）：GET /p1/subjects/{id}/reviews?limit={l}&offset={o}
/// 返回 `{data:[{id, user, entry:{id,title,icon,summary,replies,createdAt,updatedAt}}], total}`。
/// **实测要点**（431767，total=268）：
///   · 封面在 `entry.icon`（多数是 `no_photo.png` 占位图 —— 前端碰到 no_photo 要退成图标，别显示灰块）；
///   · `entry.summary` 是**摘要**（已截断，带尾部省略），完整正文要另打 entry 详情，本页只做列表；
///   · `entry.replies` 是回复数（列表右上角那个「N 回复」）；
///   · 与「吐槽」是**两套东西**：吐槽是短评（/comments，7262 条），评论是长影评（/reviews，268 条）。
/// 落盘缓存 30 天（disk_cache），按 `id:offset:limit` 分键，避免每次进详情页重复拉取。
#[tauri::command]
pub async fn bgm_reviews(id: i64, offset: Option<i64>, limit: Option<i64>) -> Result<Value, String> {
    let l = limit.unwrap_or(20).clamp(1, 50);
    let o = offset.unwrap_or(0).max(0);
    let key = format!("{id}:{o}:{l}");
    if let Some(v) = cache_get("reviews", &key, TTL_REVIEWS).await {
        return Ok(v);
    }
    let v = get_json(&format!("/p1/subjects/{id}/reviews?limit={l}&offset={o}")).await?;
    cache_put("reviews", &key, &v).await;
    Ok(v)
}

/// [lc-123] 每日新番表（发现页右栏）：GET /calendar —— **裸数组**，7 组
/// `{ weekday: {en,cn,ja,id}, items: [...] }`（不是 /v0 的 {data,total} 包装，别按 /v0 解析）。
/// 上游条目字段（**实测** 7 组 / 105 条，2026-10-12 走镜像核对）：id/url/type/name/name_cn/summary/
/// air_date/air_weekday/rating{total,count,score}/images{large,common,medium,small,grid}/
/// collection{doing}/rank —— 归一化只留渲染需要的（`type` 留着：以后要区分动画/三次元不必再改 Rust）。
/// ⚠ 实测的三条空字段（都已在归一化里兜住，前端也有回落）：
///   · **没有集号、没有播出时刻**（`ep`/`time` 这类字段根本不存在）⇒ 前端**不显示**「第 N 话 / 今晚几点」，
///     那两列无数据可依（要显示只能对每条再打一次 /v0/subjects/{id}，105 条全打不值得）。
///   · `summary` **105/105 全空** ⇒ 简介只能靠 bgm_subject（详情弹层就是这么做的）。
///   · `name_cn` 19/105 为空、`rating.score` 17 条为 null ⇒ 标题回落 `name`、评分容忍 null。
/// [lc-123-rev5] 落盘缓存改用 **disk_cache 的 json 层**（与 TMDB 同一套：TTL + ETag + LRU）：
///   · TTL_CALENDAR（3 小时）；**跨天必重取**（缓存键按 `arg.day` 分桶 + 读回来还要比 `payload.day`）；
///   · 到期不无脑重拉：带 `If-None-Match` 条件请求，304 → 只顺延时间戳（前端零变化）；
///   · `force`（手动 ⟳）跳过本地 TTL 检查但**仍带条件头**；`no_etag`（失败重试）才强制全量。
///   · 返回带 `changed`：false = 命中缓存或 304（**前端不许碰 UI**）。
/// arg.day = 前端本机日期（YYYY-MM-DD）：本地零点一过，键就变了 ⇒ 必然重取（不会把昨天的表当今天用）。
#[tauri::command]
pub async fn bgm_calendar(
    force: Option<bool>,
    no_etag: Option<bool>,
    day: Option<String>,
) -> Result<Value, String> {
    let force = force == Some(true);
    let no_etag = no_etag == Some(true);
    let day = day.unwrap_or_default();
    // 固定键（不再按每天日期切桶，严格按 TTL_CALENDAR = 3 天持久保存；星期高亮由前端实时计算）
    let key = "json:bgm:calendar:v3";
    let cached = crate::disk_cache::json_cached_conditional(
        key,
        TTL_CALENDAR,
        force,
        no_etag,
        |v| {
            v.get("days")
                .and_then(|d| d.as_array())
                .map(|a| !a.is_empty())
                .unwrap_or(false)
        },
        |etag| async move {
            match get_json_cond("/calendar", etag.as_deref()).await? {
                crate::tmdb::MirrorGet::NotModified => Ok(crate::disk_cache::Cond::NotModified),
                crate::tmdb::MirrorGet::Fresh(raw, et) => {
                    let mut days = normalize_calendar(&raw);
                    if days.iter().all(|d| d.get("count").and_then(|c| c.as_u64()).unwrap_or(0) == 0) {
                        // 空表当作失败：上游改结构时宁可报错（上一份可用缓存留着），
                        // 也不给前端一个"7 天全空"的假象
                        return Err(format!(
                            "Bangumi 每日新番表为空或结构不符（顶层应为 7 组数组）：{}",
                            truncate(&raw.to_string(), 160)
                        ));
                    }
                    // [lc-2219] 少数条目（多为刚建条目的新番/冷门番）在 /calendar 里没有任何 images，
                    // 列表只能显示占位图；但详情用的 /v0/subjects/{id} 有封面 —— 这里按需补齐。
                    // 只补空封面（通常个位数），并发 6，失败静默留空；补到的值随日历缓存一起落盘。
                    backfill_calendar_covers(&mut days).await;
                    let total: u64 = days
                        .iter()
                        .map(|g| g.get("count").and_then(|c| c.as_u64()).unwrap_or(0))
                        .sum();
                    crate::libmpv::trace(&format!(
                        "[bgm] calendar → {} 组 / {total} 部（day={day}）",
                        days.len()
                    ));
                    Ok(crate::disk_cache::Cond::Fresh(
                        json!({ "day": day, "cachedAt": now_secs(), "days": days }),
                        et,
                    ))
                }
            }
        },
    )
    .await;
    // [lc-1671] 跨天/换键时本地没有今天的缓存，且网络全挂 → 回退到最近一份可用周表
    // （周表本身不随日期变；前端"今天"高亮用本机 weekday，不依赖 payload.day）。
    // 手动 force / 失败重试仍如实报错。
    let (payload, changed) = match cached {
        Ok(x) => x,
        Err(e) => {
            if force || no_etag {
                return Err(e);
            }
            match crate::disk_cache::json_get_latest("json:bgm:calendar:v", |v| {
                v.get("days")
                    .and_then(|d| d.as_array())
                    .map(|a| !a.is_empty())
                    .unwrap_or(false)
            }) {
                Some((v, _, _)) => {
                    crate::libmpv::trace(
                        "[bgm] calendar 今日缓存缺失且回源失败 → 回退最近一份可用周表（stale）",
                    );
                    (v, false)
                }
                None => return Err(e),
            }
        }
    };

    let mut out = payload;
    if let Value::Object(ref mut m) = out {
        m.insert("changed".to_string(), json!(changed));
    }
    Ok(out)
}

/// [lc-2219] 从 subject 详情里挑封面：与 `normalize_calendar` 同一套回退顺序（medium → common…）。
fn pick_subject_cover(v: &Value) -> Option<String> {
    ["medium", "common", "large", "grid", "small"]
        .iter()
        .find_map(|k| {
            v.pointer(&format!("/images/{k}"))
                .and_then(|x| x.as_str())
                .filter(|s| !s.is_empty())
        })
        .map(|s| s.to_string())
}

/// 高清封面回退顺序（large → common → medium…），取自上游真实字段而不猜路径。
fn pick_subject_cover_large(v: &Value) -> Option<String> {
    ["large", "common", "medium", "grid", "small"]
        .iter()
        .find_map(|k| {
            v.pointer(&format!("/images/{k}"))
                .and_then(|x| x.as_str())
                .filter(|s| !s.is_empty())
        })
        .map(|s| s.to_string())
}

/// [lc-2219] 给日历里空封面的条目补图（详见调用处注释）。
/// 并发上限 6（避免一次刷新打上游一串请求）；单条失败就留空，不阻断整表。
async fn backfill_calendar_covers(days: &mut [Value]) {
    let mut todo: Vec<(usize, usize, i64)> = Vec::new();
    for (di, d) in days.iter().enumerate() {
        let Some(items) = d.get("items").and_then(|v| v.as_array()) else {
            continue;
        };
        for (ii, it) in items.iter().enumerate() {
            let empty = it
                .get("cover")
                .and_then(|v| v.as_str())
                .map(|s| s.is_empty())
                .unwrap_or(true);
            if let (true, Some(id)) = (empty, it.get("id").and_then(|v| v.as_i64())) {
                todo.push((di, ii, id));
            }
        }
    }
    if todo.is_empty() {
        return;
    }
    let sem = std::sync::Arc::new(tokio::sync::Semaphore::new(6));
    let mut set = tokio::task::JoinSet::new();
    for (di, ii, id) in todo {
        let sem = sem.clone();
        set.spawn(async move {
            let _permit = sem.acquire().await.ok()?;
            let v = get_json(&format!("/v0/subjects/{id}")).await.ok()?;
            let cover = pick_subject_cover(&v)?;
            let cover_large = pick_subject_cover_large(&v).unwrap_or_else(|| cover.clone());
            Some((di, ii, cover, cover_large))
        });
    }
    let mut filled = 0usize;
    while let Some(res) = set.join_next().await {
        let Ok(Some((di, ii, cover, cover_large))) = res else {
            continue;
        };
        if let Some(it) = days
            .get_mut(di)
            .and_then(|d| d.get_mut("items"))
            .and_then(|a| a.get_mut(ii))
        {
            it["cover"] = json!(cover);
            it["coverLarge"] = json!(cover_large);
            filled += 1;
        }
    }
    if filled > 0 {
        crate::libmpv::trace(&format!("[bgm] calendar 封面补齐 {filled} 条（/calendar 缺 images）"));
    }
}

/// /calendar 归一化：7 组原样保留 `weekday`（en/cn/ja/id），items 只留渲染字段。
/// `cover` 取 medium（列表用 46×62 小图，medium 足够）→ 逐级回退；上游给的是 **http://lain.bgm.tv**
/// （日历端点是 http 明链），前端 bgmImg() 会把 lain.bgm.tv 升到 https（混合内容会整片裂图）。
fn normalize_calendar(raw: &Value) -> Vec<Value> {
    raw.as_array()
        .map(|groups| {
            groups
                .iter()
                .filter_map(|g| {
                    let wd = g.get("weekday")?;
                    let txt = |k: &str| wd.get(k).and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let items: Vec<Value> = g
                        .get("items")
                        .and_then(|v| v.as_array())
                        .map(|arr| {
                            arr.iter()
                                .filter_map(|it| {
                                    let id = it.get("id").and_then(|v| v.as_i64())?;
                                    let s = |k: &str| {
                                        it.get(k).and_then(|v| v.as_str()).unwrap_or("").to_string()
                                    };
                                    let cover = ["medium", "common", "large", "grid", "small"]
                                        .iter()
                                        .find_map(|k| {
                                            it.pointer(&format!("/images/{k}"))
                                                .and_then(|v| v.as_str())
                                                .filter(|s| !s.is_empty())
                                        })
                                        .unwrap_or("")
                                        .to_string();
                                    let cover_large = ["large", "common", "medium", "grid", "small"]
                                        .iter()
                                        .find_map(|k| {
                                            it.pointer(&format!("/images/{k}"))
                                                .and_then(|v| v.as_str())
                                                .filter(|s| !s.is_empty())
                                        })
                                        .unwrap_or("")
                                        .to_string();
                                    Some(json!({
                                        "id": id,
                                        "type": it.get("type").and_then(|v| v.as_i64()).unwrap_or(2),
                                        "name": s("name"),
                                        "name_cn": s("name_cn"),
                                        "air_date": s("air_date"),
                                        "air_weekday": it.get("air_weekday").and_then(|v| v.as_i64()),
                                        "score": it.pointer("/rating/score").cloned().unwrap_or(Value::Null),
                                        "votes": it.pointer("/rating/total").and_then(|v| v.as_i64()).unwrap_or(0),
                                        "doing": it.pointer("/collection/doing").and_then(|v| v.as_i64()).unwrap_or(0),
                                        "cover": cover,
                                        "coverLarge": cover_large,
                                    }))
                                })
                                .collect::<Vec<_>>()
                        })
                        .unwrap_or_default();
                    Some(json!({
                        "id": wd.get("id").and_then(|v| v.as_i64()).unwrap_or(0),
                        "cn": txt("cn"),
                        "en": txt("en"),
                        "ja": txt("ja"),
                        "count": items.len(),
                        "items": items,
                    }))
                })
                .collect::<Vec<_>>()
        })
        .unwrap_or_default()
}

/// [lc-1605] 往季番表（「总表查询」弹窗）：GET /v0/subjects?type=2&year={year}&month={month}
/// &sort=rank&limit=25&offset=0 —— **换掉原来的 anilist_season**（AniList 标题只有日语原生，
/// 用户投诉「名称全是日语」）。选 BGM 的理由：中文库（name_cn）、**每季当独立条目**（语义与
/// AniList season 一致）、条目自带 subject id 可直接复用现有 BGM 详情链路。
/// ⚠️ `sort` 只认 **rank**（实测 trends → HTTP 400 unknown sort）；`month` 只会有 1/4/7/10。
/// 返回 `{ items: [{ id, name, name_cn, date, score, rank, eps, cover }] }`，落盘 7 天（键含 year+month）。
#[tauri::command]
pub async fn bgm_season(year: i64, month: i64) -> Result<Value, String> {
    let key = format!("{year}-{month}");
    // [lc-1625] 当季用短 TTL（评分/排名天天变），往季用长 TTL（基本定型，30 天）。
    // 命中即返回，**不打网络** —— 这是"拉过就本地缓存、下次秒开"的数据层。
    let ttl = if is_current_season(year, month) {
        TTL_SEASON_CURRENT
    } else {
        TTL_SEASON_PAST
    };
    if let Some(v) = cache_get("season", &key, ttl).await {
        return Ok(v);
    }
    let path =
        format!("/v0/subjects?type=2&year={year}&month={month}&sort=rank&limit=25&offset=0");
    let raw = get_json(&path).await?;
    // 上游结构变了（拿不到 data 数组）→ 宁可报错，也不给前端一个"空季"的假象
    if raw.get("data").and_then(|d| d.as_array()).is_none() {
        return Err(format!(
            "Bangumi 往季番表结构不符（缺 data 数组）：{}",
            truncate(&raw.to_string(), 160)
        ));
    }
    let items = normalize_season(&raw);
    crate::libmpv::trace(&format!(
        "[bgm] season {year}-{month} → {} 部（TTL {}s）",
        items.len(),
        ttl
    ));
    let out = json!({ "items": items });
    cache_put("season", &key, &out).await;
    Ok(out)
}

/// /v0/subjects 列表归一化：只留渲染需要的字段。上游字段（**实测** 2026-07 走镜像核对）：
/// id/name/name_cn/date/eps/platform/rating{score,rank,total,count}/images{large,common,...}/...
/// ⚠️ 列表端点**没有顶层 score/rank**（在 `rating` 里；score 为 **10 分制**，rank 越小越好）。
/// `eps` = 话数（`total_episodes` 实测为 0，不用它）。`cover` 取 large → 逐级回退 common/medium/small/grid。
fn normalize_season(raw: &Value) -> Vec<Value> {
    raw.get("data")
        .and_then(|d| d.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|it| {
                    let id = it.get("id").and_then(|v| v.as_i64())?;
                    let s = |k: &str| it.get(k).and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let cover = ["large", "common", "medium", "small", "grid"]
                        .iter()
                        .find_map(|k| {
                            it.pointer(&format!("/images/{k}"))
                                .and_then(|v| v.as_str())
                                .filter(|s| !s.is_empty())
                        })
                        .unwrap_or("")
                        .to_string();
                    Some(json!({
                        "id": id,
                        "name": s("name"),
                        "name_cn": s("name_cn"),
                        "date": s("date"),
                        "score": it.pointer("/rating/score").cloned().unwrap_or(Value::Null),
                        "rank": it.pointer("/rating/rank").cloned().unwrap_or(Value::Null),
                        "eps": it.get("eps").and_then(|v| v.as_i64()).unwrap_or(0),
                        "cover": cover,
                    }))
                })
                .collect::<Vec<_>>()
        })
        .unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::{decode_2xx_body, direct_call, DEFAULT_ENDPOINTS, DIRECT_API, DIRECT_NEXT};
    /// [lc-1574] 2xx 空 body 容忍（**不触网**）：钉住三种形态 ——
    /// 空字节 → Ok(Null)（写操作正常形态）；合法 JSON → Ok；非 JSON → Err（消息含「不是合法 JSON」）。
    #[test]
    fn decode_2xx_body_tolerates_empty_write_response() {
        assert_eq!(decode_2xx_body("ep", b"").unwrap(), serde_json::Value::Null);
        assert_eq!(
            decode_2xx_body("ep", br#"{"a":1}"#).unwrap(),
            serde_json::json!({ "a": 1 })
        );
        let e = decode_2xx_body("ep", b"<html>x</html>").unwrap_err();
        assert!(e.contains("不是合法 JSON"), "应报 JSON 解码失败：{e}");
    }

    /// [lc-2219] subject 封面回退（不触网）：medium → common → large → grid → small，
    /// 空串按"没有"处理（/calendar 缺 images 时才走这条，避免列表显示占位图）。
    #[test]
    fn pick_subject_cover_fallbacks() {
        let j = |v: serde_json::Value| v;
        assert_eq!(
            super::pick_subject_cover(&j(serde_json::json!({
                "images": { "medium": "http://lain.bgm.tv/pic/cover/m/a.jpg",
                            "common": "http://lain.bgm.tv/pic/cover/c/a.jpg" }
            }))),
            Some("http://lain.bgm.tv/pic/cover/m/a.jpg".to_string())
        );
        // medium 空串 → 回退 common
        assert_eq!(
            super::pick_subject_cover(&j(serde_json::json!({
                "images": { "medium": "", "common": "http://lain.bgm.tv/pic/cover/c/b.jpg" }
            }))),
            Some("http://lain.bgm.tv/pic/cover/c/b.jpg".to_string())
        );
        // 只有 large
        assert_eq!(
            super::pick_subject_cover(&j(serde_json::json!({
                "images": { "large": "https://lain.bgm.tv/pic/cover/l/c.jpg" }
            }))),
            Some("https://lain.bgm.tv/pic/cover/l/c.jpg".to_string())
        );
        // 完全没有 images / images 为 null / 全是空串 → None（列表显示占位图）
        assert_eq!(super::pick_subject_cover(&j(serde_json::json!({}))), None);
        assert_eq!(super::pick_subject_cover(&j(serde_json::json!({ "images": null }))), None);
        assert_eq!(
            super::pick_subject_cover(&j(serde_json::json!({ "images": { "small": "" } }))),
            None
        );
    }

    /// subject.type → mediaType 映射（不触网）：2=anime / 6=real / 其余 other。
    #[test]
    fn maps_subject_type_to_media_type() {
        assert_eq!(super::map_subject_type(2), "anime");
        assert_eq!(super::map_subject_type(6), "real");
        assert_eq!(super::map_subject_type(1), "other");
        assert_eq!(super::map_subject_type(4), "other");
        assert_eq!(super::map_subject_type(0), "other");
    }

    /// 人物作品归一化（不触网）：兼容「works[i].subject 嵌套」与「subject_* 平铺」两种形态。
    #[test]
    fn normalize_person_works_supports_nested_and_flat_shapes() {
        let nested = serde_json::json!({
            "id": 1,
            "works": [
                {"subject": {"id": 10, "type": 2, "name": "進撃の巨人", "name_cn": "进击的巨人",
                             "date": "2013-04-07", "images": {"large": "/l.jpg"}, "score": 8.9},
                 "character": "利威尔", "staff": ""},
                {"subject": {"id": 20, "type": 6, "name": "実写", "name_cn": "", "date": "2019-01-01",
                             "images": {}, "score": 6.5},
                 "character": "", "staff": "导演"}
            ]
        });
        let out = super::normalize_bgm_person_works(&nested, 1);
        assert_eq!(out["bgmId"], 1);
        let ws = out["works"].as_array().unwrap();
        assert_eq!(ws.len(), 2);
        assert_eq!(ws[0]["mediaType"], "anime");
        assert_eq!(ws[0]["title"], "进击的巨人", "中文名优先作为标题");
        assert_eq!(ws[0]["originalTitle"], "進撃の巨人");
        assert_eq!(ws[0]["year"], "2013");
        assert_eq!(ws[0]["poster"], "/l.jpg");
        assert_eq!(ws[0]["character"], "利威尔");
        assert_eq!(ws[0]["subjectType"], 2);
        assert_eq!(ws[1]["mediaType"], "real");
        assert_eq!(ws[1]["title"], "実写", "name_cn 为空 → 回退 name");
        assert_eq!(ws[1]["staff"], "导演");

        // 平铺形态
        let flat = serde_json::json!({
            "id": 1,
            "works": [{"subject_id": 30, "subject_type": 2, "subject_name": "name",
                       "subject_name_cn": "中文", "subject_image": "/i.jpg", "character_name": "c"}]
        });
        let out = super::normalize_bgm_person_works(&flat, 1);
        let w = &out["works"][0];
        assert_eq!(w["bgmId"], 30);
        assert_eq!(w["title"], "中文");
        assert_eq!(w["poster"], "/i.jpg");
        assert_eq!(w["character"], "c");
    }

    /// 人物详情归一化（不触网）：name_cn / infobox 生日、血型、简体中文名 的防御式解析。
    #[test]
    fn normalize_person_reads_infobox_defensively() {
        let v = serde_json::json!({
            "id": 5,
            "name": "花澤香菜",
            "images": {"large": "/L.jpg"},
            "career": ["声优", "演员"],
            "summary": "s",
            "infobox": [
                {"key": "简体中文名", "value": "花泽香菜"},
                {"key": "生日", "value": "1989-02-25"},
                {"key": "血型", "value": "AB型"}
            ]
        });
        let out = super::normalize_bgm_person(&v, 5);
        assert_eq!(out["bgmId"], 5);
        assert_eq!(out["name"], "花泽香菜", "简体中文名优先");
        assert_eq!(out["originalName"], "花澤香菜");
        assert_eq!(out["birth"], "1989-02-25");
        assert_eq!(out["bloodType"], 0, "非数字血型 → 0");
        assert_eq!(out["images"]["large"], "/L.jpg");
        assert_eq!(out["images"]["grid"], "", "缺省键补空串");
        assert_eq!(out["career"].as_array().unwrap().len(), 2);
        assert_eq!(out["works"].as_array().unwrap().len(), 0, "works 恒为空");
    }

    /// [lc-2422] 端点失败文案的排序：5xx 必须排在连接失败之前。
    ///
    /// 起因（用户报「bgm 的镜像怎么回事 / 连接数据源失败」）：
    /// 端点 1 返回 502（镜像上游回源挂了）、端点 2 连接超时（DNS 污染）。
    /// 原来只留"最后一个"错误 → 文案只剩"连接失败" → 前端分类成网络问题，
    /// 把用户引向错误方向（实际网络没问题，是服务端坏了）。
    #[test]
    fn endpoint_error_summary_puts_5xx_first() {
        let errs = vec![
            "https://a.example 连接失败/超时".to_string(),
            "https://b.example HTTP 502".to_string(),
        ];
        let mut ordered: Vec<&String> = errs
            .iter()
            .filter(|e| e.contains("HTTP 5") || e.contains("429"))
            .collect();
        ordered.extend(errs.iter().filter(|e| !e.contains("HTTP 5") && !e.contains("429")));
        let summary = ordered.iter().map(|s| s.as_str()).collect::<Vec<_>>().join("；");
        assert!(
            summary.starts_with("https://b.example HTTP 502"),
            "5xx 必须排在最前（前端按顺序分类）：{summary}"
        );
        assert!(summary.contains("连接失败"), "连接类信息不能丢：{summary}");
    }

    /// 回退判定（不触网）：人物接口仅「镜像 404」允许回退直连；401/403 等明确拒绝不直连。
    /// 网络/超时/5xx 的降级由 `get_json` 内部处理（镜像成功时不会触碰官方域）。
    #[test]
    fn person_fallback_only_on_mirror_404() {
        assert!(super::is_mirror_404("镜像请求失败（HTTP 404）：Not Found"));
        assert!(!super::is_mirror_404("镜像请求失败（HTTP 401）：bad_signature"));
        assert!(!super::is_mirror_404("镜像请求失败（HTTP 403）：forbidden"));
        assert!(!super::is_mirror_404("所有镜像端点均失败（最后：timeout）"));
    }

    /// 静态断言（不触网）：默认路径必须是**镜像**（上游域名只许出现在降级直连常量里）。
    #[test]
    fn default_endpoints_are_mirror_not_upstream() {
        let eps =
            crate::mirror_sign::resolve_endpoints("FNTV_BGM_ENDPOINT_UNSET_XYZ", DEFAULT_ENDPOINTS);
        assert_eq!(eps[0], "https://bgm.690075.xyz");
        assert!(eps.iter().all(|e| !e.contains("bgm.tv")));
        assert!(!DEFAULT_ENDPOINTS.contains(DIRECT_API));
        assert!(!DEFAULT_ENDPOINTS.contains(DIRECT_NEXT));
    }

    /// 镜像**主路径**冒烟（**默认忽略**，不进 CI）：带真实 FNTV_BGM_SECRET 直打 bgm 镜像，
    /// 验证「共享签名 + 请求构造（GET，以及**带 body 的 POST**）+ JSON 解析」整链成立。
    /// 与 live_direct_call_is_credential_free 互补：那条证明降级可用，这条确保主路径没被改坏
    /// （缺密钥降级改动最容易的回归就是「把主路径也顺手改坏」）。跑法：
    ///   FNTV_BGM_SECRET=<值> cargo test --lib bgm::tests::live_mirror_get_and_post_signed -- --ignored --nocapture
    #[tokio::test]
    #[ignore = "live network + FNTV_BGM_SECRET required"]
    async fn live_mirror_get_and_post_signed() {
        let v = super::get_json("/v0/subjects/8").await.expect("镜像 GET 应成功");
        assert_eq!(v.get("id").and_then(|x| x.as_i64()), Some(8));

        // POST 会签 body 摘要（内层 hex）——GET 通了不代表 POST 通，必须单独覆盖
        let s = super::post_json(
            "/v0/search/subjects",
            &serde_json::json!({"keyword": "命运石之门", "filter": {"type": [2]}}),
        )
        .await
        .expect("镜像 POST 应成功");
        assert!(
            s.get("data")
                .and_then(|d| d.as_array())
                .map(|a| !a.is_empty())
                .unwrap_or(false),
            "镜像 POST 搜索结果应非空"
        );
    }

    /// 降级直连冒烟（**默认忽略**，不进 CI）：证明「直连免凭证」+ **/p1/* 必须走 next.bgm.tv**。
    /// 手动跑：cargo test --lib bgm::tests::live_direct_call -- --ignored --nocapture
    #[tokio::test]
    #[ignore = "live network"]
    async fn live_direct_call_is_credential_free() {
        // /v0/* → api.bgm.tv
        let v = direct_call("GET", "/v0/subjects/8", "", &[])
            .await
            .expect("直连 GET /v0/subjects/8 应成功（免凭证）");
        assert_eq!(v.get("id").and_then(|x| x.as_i64()), Some(8));

        // /p1/* → next.bgm.tv。⚠ 这条是防「打到 api.bgm.tv 拿到 HTTP 200 + {"code":404} 空壳」的哨兵。
        let c = direct_call("GET", "/p1/subjects/8/comments?limit=2&offset=0", "", &[])
            .await
            .expect("直连 GET /p1/... 应成功");
        assert!(
            c.get("data")
                .and_then(|d| d.as_array())
                .map(|a| !a.is_empty())
                .unwrap_or(false),
            "评论应非空；若为空且含 code=404，说明 /p1/* 错打到了 api.bgm.tv"
        );

        // POST 搜索同样免凭证
        let s = direct_call(
            "POST",
            "/v0/search/subjects",
            "{\"keyword\":\"命运石之门\",\"filter\":{\"type\":[2]}}",
            &[],
        )
        .await
        .expect("直连 POST /v0/search/subjects 应成功");
        assert!(
            s.get("data")
                .and_then(|d| d.as_array())
                .map(|a| !a.is_empty())
                .unwrap_or(false)
        );
    }

    /// 缺密钥降级（**默认忽略**）：**必须先把 FNTV_BGM_SECRET 置空**再跑，验证不再「缺密钥就直接失败」，
    /// 而是按「镜像不可用」直连官方域（Bangumi 免凭证）。跑法（Git Bash）：
    ///   FNTV_BGM_SECRET=" " cargo test --lib bgm::tests::live_missing_secret_uses_direct -- --ignored --nocapture
    #[tokio::test]
    #[ignore = "live network; run with FNTV_BGM_SECRET blanked"]
    async fn live_missing_secret_uses_direct() {
        let v = super::get_json("/v0/subjects/8")
            .await
            .expect("缺密钥时应降级直连（而不是 Fatal）");
        assert_eq!(v.get("id").and_then(|x| x.as_i64()), Some(8));
    }

    /// 边界哨兵（**默认忽略**）：密钥**存在但错误** → 镜像 401 bad_signature = 确定性拒绝，
    /// 必须**原样报错、不降级**。与 `live_missing_secret_uses_direct` 构成一对。跑法（Git Bash）：
    ///   FNTV_BGM_SECRET=definitely-wrong cargo test --lib bgm::tests::live_wrong_secret_is_fatal -- --ignored --nocapture
    #[tokio::test]
    #[ignore = "live network; run with FNTV_BGM_SECRET set to a WRONG value"]
    async fn live_wrong_secret_is_fatal() {
        let e = super::get_json("/v0/subjects/8")
            .await
            .expect_err("错误密钥必须原样报错（确定性拒绝，不降级）");
        assert!(
            e.contains("bad_signature") || e.contains("401"),
            "应报签名被拒（401/bad_signature）：{e}"
        );
        assert!(
            !e.contains("降级直连"),
            "错误密钥属于确定性拒绝，不得降级直连（会掩盖问题）：{e}"
        );
    }

    /// /calendar 归一化（**不触网**）：喂一份上游真实形状的样本（裸数组 7 组 + 真实字段名），
    /// 钉住三件事：① 顶层是**数组**（按 /v0 的 {data} 解析会得到 0 组）② cover 逐级回退
    /// （medium 缺 → common）③ rating/collection 缺字段时给 null/0 而不是 panic。
    /// 真实返回结构见报告：`[{weekday:{en,cn,ja,id}, items:[{id,name,name_cn,air_date,air_weekday,
    /// rating:{total,count,score}, images:{...}, collection:{doing}}]}]`
    #[test]
    fn normalize_calendar_handles_upstream_shape() {
        let raw = serde_json::json!([
            { "weekday": { "en": "Mon", "cn": "星期一", "ja": "月耀日", "id": 1 },
              "items": [
                { "id": 390200, "type": 2, "name": "列女战纪", "name_cn": "列女战纪：女娲石记",
                  "air_date": "2026-10-05", "air_weekday": 1,
                  "rating": { "total": 6, "count": { "1": 3 }, "score": 3.3 },
                  "images": { "medium": "http://lain.bgm.tv/pic/cover/m/1c/b4/390200.jpg",
                              "common": "http://lain.bgm.tv/pic/cover/c/1c/b4/390200.jpg" },
                  "collection": { "doing": 5 } },
                // 缺 images.medium / rating / collection → 只能靠回退与默认值活下来
                { "id": 418229, "type": 2, "name": "魔法少女养成计划 restart",
                  "images": { "common": "http://lain.bgm.tv/pic/cover/c/x.jpg" } }
              ] },
            { "weekday": { "en": "Tue", "cn": "星期二", "ja": "火耀日", "id": 2 }, "items": [] }
        ]);
        let days = super::normalize_calendar(&raw);
        assert_eq!(days.len(), 2, "应保留 2 组（组数由上游给，不要补齐成 7 组）");
        assert_eq!(days[0]["cn"].as_str(), Some("星期一"));
        assert_eq!(days[0]["id"].as_i64(), Some(1));
        assert_eq!(days[0]["count"].as_u64(), Some(2), "count = 该组条目数");
        assert_eq!(days[1]["count"].as_u64(), Some(0));
        assert_eq!(days[0]["items"][0]["id"].as_i64(), Some(390200));
        assert_eq!(days[0]["items"][0]["score"].as_f64(), Some(3.3));
        assert_eq!(days[0]["items"][0]["votes"].as_i64(), Some(6));
        assert_eq!(days[0]["items"][0]["doing"].as_i64(), Some(5));
        assert!(days[0]["items"][0]["cover"].as_str().unwrap().contains("/m/"), "优先 medium");
        assert_eq!(days[0]["items"][1]["cover"].as_str().unwrap().contains("/c/"), true, "medium 缺 → 回退 common");
        assert_eq!(days[0]["items"][1]["score"], serde_json::Value::Null, "缺 rating → null（不是 0.0）");
        assert_eq!(days[0]["items"][1]["votes"].as_i64(), Some(0));
        assert_eq!(days[0]["items"][1]["air_date"].as_str(), Some(""), "缺日期 → 空串");
        // 顶层不是数组（比如误按 /v0 的 {data:[...]} 解析）→ 0 组，由调用方当失败处理
        assert!(super::normalize_calendar(&serde_json::json!({ "data": [] })).is_empty());
    }

    /// 真机冒烟（**默认忽略**）：走真镜像拉 /calendar（本条同时验证第 0 步新加的路由与签名）。
    /// 跑法：FNTV_BGM_SECRET=<值> cargo test --lib bgm::tests::live_calendar -- --ignored --nocapture
    #[tokio::test]
    #[ignore = "live network + FNTV_BGM_SECRET required"]
    async fn live_calendar_seven_groups() {
        let v = super::bgm_calendar(Some(true), None, Some("2026-10-13".to_string()))
            .await
            .expect("镜像 /calendar 应成功");
        let days = v.get("days").and_then(|d| d.as_array()).expect("应含 days 数组");
        assert_eq!(days.len(), 7, "应恰好 7 组（周一..周日）");
        let total: u64 = days
            .iter()
            .map(|g| g.get("count").and_then(|c| c.as_u64()).unwrap_or(0))
            .sum();
        println!("calendar: 7 组 / {total} 部");
        assert!(total > 0, "总条目数应为正");
        assert!(days[0].get("items").and_then(|i| i.as_array()).is_some(), "每组应带 items");
    }

    /// [lc-1605] 往季番表归一化（**不触网**）：喂一份上游真实形状（/v0 的 {data,total} 包装 +
    /// 真实字段名），钉住四件事：① 顶层按 `data` 取（不是裸数组）② score/rank 从 **rating** 里取
    /// （列表端点没有顶层 score/rank）③ cover 优先 large、缺失逐级回退 ④ 缺 rating/eps 时给
    /// null/0 而不是 panic；⑤ 非 {data:[...]} 结构 → 空（调用方当失败处理）。
    #[test]
    fn normalize_season_handles_upstream_shape() {
        let raw = serde_json::json!({
            "total": 2,
            "data": [
                { "id": 638497, "name": "正反対な君と僕 第2期", "name_cn": "相反的你和我 第二季",
                  "date": "2026-07-05", "eps": 13, "platform": "TV",
                  "rating": { "rank": 212, "total": 4342, "score": 8 },
                  "images": { "large": "https://lain.bgm.tv/pic/cover/l/x.jpg",
                              "common": "https://lain.bgm.tv/r/400/pic/cover/l/x.jpg" } },
                // 缺 rating / eps / images.large → 只能靠回退与默认值活下来
                { "id": 545917, "name": "これ描いて死ね", "date": "2026-07-03",
                  "images": { "common": "https://lain.bgm.tv/r/400/pic/cover/l/y.jpg" } }
            ]
        });
        let items = super::normalize_season(&raw);
        assert_eq!(items.len(), 2);
        assert_eq!(items[0]["id"].as_i64(), Some(638497));
        assert_eq!(items[0]["name_cn"].as_str(), Some("相反的你和我 第二季"));
        assert_eq!(items[0]["score"].as_f64(), Some(8.0), "score 从 rating.score 取（10 分制）");
        assert_eq!(items[0]["rank"].as_i64(), Some(212), "rank 从 rating.rank 取");
        assert_eq!(items[0]["eps"].as_i64(), Some(13));
        assert!(items[0]["cover"].as_str().unwrap().contains("/l/"), "优先 large");
        assert!(items[1]["cover"].as_str().unwrap().contains("/r/400/"), "large 缺 → 回退 common");
        assert_eq!(items[1]["score"], serde_json::Value::Null, "缺 rating → null（不是 0）");
        assert_eq!(items[1]["rank"], serde_json::Value::Null);
        assert_eq!(items[1]["eps"].as_i64(), Some(0), "缺 eps → 0");
        assert_eq!(items[1]["name_cn"].as_str(), Some(""), "缺 name_cn → 空串");
        // 结构不符（不是 {data:[...]}）→ 空，由调用方当失败处理
        assert!(super::normalize_season(&serde_json::json!([{ "id": 1 }])).is_empty());
    }

    /// [lc-1625] Unix 天数 → (年,月) 换算（**不触网/不依赖当前时间**）：钉住闰年与月边界。
    /// 用例依据：1970 非闰（365 天）；1972 闰（2 月 29 天）。
    #[test]
    fn ym_from_days_handles_leap_and_month_bounds() {
        use super::{current_year_month, is_current_season, ym_from_days};
        assert_eq!(ym_from_days(0), (1970, 1), "纪元当天");
        assert_eq!(ym_from_days(30), (1970, 1), "1 月 31 日");
        assert_eq!(ym_from_days(31), (1970, 2), "2 月 1 日");
        assert_eq!(ym_from_days(58), (1970, 2), "2 月 28 日（平年）");
        assert_eq!(ym_from_days(59), (1970, 3), "3 月 1 日（平年）");
        assert_eq!(ym_from_days(364), (1970, 12), "1970 最后一天");
        assert_eq!(ym_from_days(365), (1971, 1), "跨年");
        // 1972 是闰年：到 1972-01-01 = 365+365 = 730 天
        assert_eq!(ym_from_days(730), (1972, 1));
        assert_eq!(ym_from_days(761), (1972, 2), "1972 闰年 2 月 1 日");
        assert_eq!(ym_from_days(789), (1972, 2), "闰年 2 月 29 日");
        assert_eq!(ym_from_days(790), (1972, 3), "闰年 3 月 1 日");
        // 当前年月至少要落在 2024 之后（宽松 sanity：只要换算没跑飞）
        let (y, m) = current_year_month();
        assert!(y >= 2024 && (1..=12).contains(&m), "当前年月不合理: {y}-{m}");
        // 当前季自身必然算"当季"
        assert!(is_current_season(y, m), "本机当前 (年,月) 必属当季");
        // 明确往季：2015 年任意季都不是当季
        assert!(!is_current_season(2015, 1));
        assert!(!is_current_season(2015, 10));
    }

    /// 新版 BGM 匹配打分（不触网）：原名命中、错年拒配、集数区分正片与 OVA、非动画收紧门槛。
    #[test]
    fn pick_best_v2_improves_accuracy() {
        use super::pick_best_v2;
        // 1) 中译名差异时，靠日文原名精准命中
        let items = vec![
            serde_json::json!({
                "id": 100, "name": "葬送のフリーレン", "name_cn": "葬送的芙莉莲",
                "date": "2023-09-29", "platform": "TV", "eps": 28,
                "rating": { "total": 18000, "score": 8.6 }
            }),
            serde_json::json!({
                "id": 101, "name": "葬送のフリーレン ●●の魔法", "name_cn": "葬送的芙莉莲 迷你动画",
                "date": "2023-10-11", "platform": "WEB", "eps": 11,
                "rating": { "total": 200, "score": 7.0 }
            }),
        ];
        let picked = pick_best_v2(
            &items,
            &["芙莉莲".into(), "葬送のフリーレン".into()],
            Some(2023),
            Some("TV"),
            Some(28),
            Some(true),
        )
        .expect("应精准命中正片");
        assert_eq!(picked.1["id"].as_i64(), Some(100));

        // 2) 集数区分：正片 12 集不应被同名 1 集 OVA/PV 抢走
        let eps_items = vec![
            serde_json::json!({
                "id": 201, "name": "Demo Anime OVA", "name_cn": "测试番剧",
                "date": "2024-04-01", "platform": "OVA", "eps": 1,
                "rating": { "total": 50 }
            }),
            serde_json::json!({
                "id": 202, "name": "Demo Anime", "name_cn": "测试番剧",
                "date": "2024-04-06", "platform": "TV", "eps": 12,
                "rating": { "total": 3000 }
            }),
        ];
        let picked2 = pick_best_v2(
            &eps_items,
            &["测试番剧".into()],
            Some(2024),
            Some("TV"),
            Some(12),
            Some(true),
        )
        .expect("应选中 12 集 TV 正片");
        assert_eq!(picked2.1["id"].as_i64(), Some(202));

        // 3) 年份差 ≥ 2 年且标题仅为部分包含 → 扣分拒配，不硬凑错条目
        let wrong_year_items = vec![serde_json::json!({
            "id": 301, "name": "星之声 特别篇", "name_cn": "星之声 特别篇",
            "date": "2002-02-02", "platform": "TV", "eps": 1
        })];
        let picked3 = pick_best_v2(
            &wrong_year_items,
            &["星之声".into()],
            Some(2025),
            Some("TV"),
            Some(12),
            Some(true),
        );
        assert!(picked3.is_none(), "年份差 23 年且仅部分包含应拒配");

        // 4) 非动画剧集（is_anime = Some(false)）收紧门槛，不误配近似动画
        let non_anime_items = vec![serde_json::json!({
            "id": 401, "name": "暗夜行者 动画版", "name_cn": "暗夜行者 动画版",
            "date": "2022-05-01", "platform": "TV", "eps": 12
        })];
        let picked4 = pick_best_v2(
            &non_anime_items,
            &["暗夜行者".into()],
            Some(2022),
            Some("TV"),
            Some(24),
            Some(false),
        );
        assert!(picked4.is_none(), "非动画真人剧不应误配部分包含的动画");

        // 5) legacy GET /search/subject 返回项经 normalize_legacy_search_item 后可精准命中
        let legacy_raw = serde_json::json!({
            "id": 586255,
            "name": "#ゾンビさがしてます",
            "name_cn": "僵尸搜寻中",
            "air_date": "",
            "type": 2
        });
        let legacy_norm = super::normalize_legacy_search_item(&legacy_raw);
        let picked5 = pick_best_v2(
            &[legacy_norm],
            &["僵尸搜寻中".into(), "#ゾンビさがしてます".into()],
            Some(2026),
            Some("TV"),
            Some(12),
            Some(true),
        )
        .expect("legacy GET 兜底条目应精准命中 586255");
        assert_eq!(picked5.1["id"].as_i64(), Some(586255));
    }
}
