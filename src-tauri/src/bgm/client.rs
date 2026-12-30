//! Bangumi 镜像/直连 HTTP 连接池、签名准入、降级重试与磁盘缓存。

use serde_json::Value;
use std::time::Duration;
use crate::mirror_sign;

/// 主址 + 兜底址（顺序即回退顺序）
pub(super) const DEFAULT_ENDPOINTS: &str =
    "https://bgm.690075.xyz,https://fntv-bgm-mirror.122983191.workers.dev";
pub(super) const REQ_TIMEOUT_SECS: u64 = 12;

// 降级直连上游（**仅降级路径使用**，默认流量一律走镜像）：
/// Bangumi 官方 API（v0/*）。**免凭证**：不需要 key，直连只是少了镜像的缓存层。
pub(super) const DIRECT_API: &str = "https://api.bgm.tv";
/// /p1/* 的上游是 next.bgm.tv —— api.bgm.tv 对 /p1/* 会返回 200 + `{"code":404}` 业务错误，勿混。
pub(super) const DIRECT_NEXT: &str = "https://next.bgm.tv";
/// 直连超时/重试（克制：不把整个请求拖死）
pub(super) const DIRECT_TIMEOUT_SECS: u64 = 8;
pub(super) const DIRECT_MAX_ATTEMPTS: usize = 2;
pub(super) const DIRECT_RETRY_BACKOFF_MS: u64 = 500;

// 详情页 Bangumi 元数据统一本地持久化 TTL：**30 天**（落盘至 disk_cache，与 TMDB 共用缓存池和清理入口）
pub(super) const TTL_MATCH: u64 = 30 * 24 * 3600;
/// 手动绑定/解除 Bangumi 条目覆盖的持久化 TTL（10 年，除非用户主动改回或清缓存）
pub(super) const TTL_MATCH_MANUAL: u64 = 10 * 365 * 24 * 3600;
pub(super) const TTL_SUBJECT: u64 = 30 * 24 * 3600;
pub(super) const TTL_EPISODES: u64 = 30 * 24 * 3600;
pub(super) const TTL_PERSONS: u64 = 30 * 24 * 3600;
pub(super) const TTL_COMMENTS: u64 = 30 * 24 * 3600;
pub(super) const TTL_REVIEWS: u64 = 30 * 24 * 3600;
/// 每日新番表（/calendar）：[lc-1671] **TTL 12 小时**（原 3 小时）。
/// 依据：新番表是一张**按星期几固定**的周表，一天最多变一两次；且用户反馈"每次启动都在拉"——
/// 3 小时太短，重启几次就过期回源。到期也**不无脑重拉**：带 ETag 条件请求，上游 304 就只顺延
/// 时间戳；回源失败时 disk_cache 会用旧缓存兜底（stale-if-error），不再整页报错。
/// 缓存键仍按天分桶（跨零点换键）；换键后若没有今日缓存且网络全挂，`bgm_calendar` 会
/// 回退到最近一份可用周表，不会因为零点后第一次打开就整页失败。
/// 每日新番表（/calendar）：本地化持久保存 **3 天**刷新一次（手动点刷新除外）。
pub(super) const TTL_CALENDAR: u64 = 3 * 24 * 3600;
pub(super) const TTL_SEASON_PAST: u64 = 30 * 24 * 3600;
pub(super) const TTL_SEASON_CURRENT: u64 = 3 * 24 * 3600;

pub(super) fn is_leap_year(y: i64) -> bool {
    (y % 4 == 0 && y % 100 != 0) || y % 400 == 0
}

/// [lc-1625] Unix 天数（1970-01-01 起）→ (year, month)。纯函数，便于离线单测。
pub(super) fn ym_from_days(mut days: i64) -> (i64, i64) {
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
pub(super) fn current_year_month() -> (i64, i64) {
    use std::time::{SystemTime, UNIX_EPOCH};
    let secs = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs() as i64;
    ym_from_days(secs.div_euclid(86_400))
}

/// [lc-1625] 季首月（1/4/7/10）→ 是否「本机当前季」。判据用 (year, month) 与该季首月比较。
pub(super) fn is_current_season(year: i64, month: i64) -> bool {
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

/// 密钥解析：统一经 `mirror_sign::bgm_secret()` 从编译期密封舱按需解封（用完即零化）。
/// None **不再是错误**（不再「缺密钥就直接失败」）：调用方按「镜像不可用」降级直连官方域。
pub(super) fn secret() -> Option<crate::secret_vault::ZeroizingSecret> {
    mirror_sign::bgm_secret()
}

/// 端点列表：FNTV_BGM_ENDPOINT 覆盖（逗号分隔）→ 默认主址+兜底址。
pub(super) fn endpoints() -> Vec<String> {
    mirror_sign::resolve_endpoints("FNTV_BGM_ENDPOINT", DEFAULT_ENDPOINTS)
}

pub(super) fn now_secs() -> u64 {
    mirror_sign::now_secs()
}

pub(super) fn http() -> &'static reqwest::Client {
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
pub(super) fn direct_client() -> &'static reqwest::Client {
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

pub(super) fn truncate(s: &str, n: usize) -> String {
    mirror_sign::truncate(s, n)
}

/// 401 家族文案：共享映射（密钥为 Bangumi 镜像独立密钥）。
pub(super) fn auth_error_hint(body_text: &str) -> String {
    mirror_sign::auth_error_hint(body_text, "FNTV_BGM_SECRET")
}

/// [lc-1574] 2xx 响应体解码：**空 body 是写操作的正常形态** —— Bangumi 写操作
/// （如 POST /v0/users/-/collections/{id}，收藏状态回写）成功时返回 2xx + 空 body（202/204），
/// 镜像对写操作「透传，不缓存」原样转发；旧代码对所有 2xx 无条件 `resp.json()`，
/// 空 body 直接解码失败 ⇒ 把「写入其实已成功」误报成「响应不是合法 JSON」。
/// 空 body → Ok(Value::Null)；非空才按 JSON 解析（ep 仅用于错误定位：镜像端点地址 / 「直连」）。
pub(super) fn decode_2xx_body(ep: &str, bytes: &[u8]) -> Result<Value, String> {
    if bytes.is_empty() {
        return Ok(Value::Null);
    }
    serde_json::from_slice::<Value>(bytes).map_err(|e| format!("{ep} 响应不是合法 JSON: {e}"))
}

/// 镜像请求：多端点自动回退 + 签名 + 12s 超时。返回解析后的 JSON。
/// **可降级**（缺密钥 / 连接错误 / 超时 / 5xx / 429）→ 直连官方域（免凭证）；
/// **不降级**：401（bad_signature 等签名错误）与其余 4xx —— 确定性拒绝，原样报错。
pub(super) async fn mirror_call(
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
pub(super) async fn get_json_cond(path_with_query: &str, if_none_match: Option<&str>) -> Result<crate::tmdb::MirrorGet, String> {
    mirror_call_full("GET", path_with_query, None, if_none_match, &[]).await
}

/// 人物接口：**镜像优先，镜像不可用才回退官方直连**。
/// 与 `get_json` 的区别只在「镜像 404」：人物作品路由（`/v0/persons/{id}/works`）镜像未必反代，
/// 镜像 404 视为「该路由未提供」→ 回退直连（官方可能有）。401/403 等明确拒绝仍原样报错，不直连。
/// 网络错误/超时/5xx/429/缺密钥的降级已由 `get_json` 内部处理（日志会区分）。
pub(super) async fn get_json_person_mirror_first(path_with_query: &str) -> Result<Value, String> {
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
pub(super) fn is_mirror_404(err: &str) -> bool {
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

/// 按方法名构造 reqwest RequestBuilder（支持 GET/POST/PUT/PATCH/DELETE/HEAD 等）。
/// 历史 Bug：此前仅区分 POST 与 GET，导致 `bgm_episode_watched` 传入 `"PUT"` 时签名用 PUT+body
/// 而实际发出 GET，服务端验签 100% 返回 401 bad_signature（DENIED）。
pub(super) fn build_request(
    client: &reqwest::Client,
    method: &str,
    url: &str,
) -> reqwest::RequestBuilder {
    let m = reqwest::Method::from_bytes(method.trim().to_ascii_uppercase().as_bytes())
        .unwrap_or(reqwest::Method::GET);
    client.request(m, url)
}

pub(super) async fn mirror_call_full(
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
        let method_upper = method.trim().to_ascii_uppercase();
        let mut rb = build_request(http(), &method_upper, &url);
        // 准入三件套（ts/签名由共享实现现算，method 与实际发出的 HTTP 方法完全一致）
        rb = mirror_sign::apply_auth(rb, &secret, &method_upper, path_with_query, body_text)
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
pub(super) async fn direct_call(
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
        let method_upper = method.trim().to_ascii_uppercase();
        let mut rb = build_request(direct_client(), &method_upper, &url);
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

pub(super) async fn get_json(path_with_query: &str) -> Result<Value, String> {
    mirror_call("GET", path_with_query, None).await
}

pub(super) async fn post_json(path_with_query: &str, body: &Value) -> Result<Value, String> {
    let s = serde_json::to_string(body).map_err(|e| e.to_string())?;
    mirror_call("POST", path_with_query, Some(&s)).await
}

// ───────────────────────── 落盘缓存（统一走 disk_cache：<app_data_dir>/cache/json/） ─────────────────────────

pub(super) async fn cache_get(kind: &str, key: &str, ttl: u64) -> Option<Value> {
    let full_key = format!("json:bgm:{kind}:{key}");
    let val = crate::disk_cache::json_get(&full_key, ttl);
    if val.is_some() {
        crate::libmpv::trace(&format!("[bgm] cache HIT {kind} {key}"));
    }
    val
}

pub(super) async fn cache_put(kind: &str, key: &str, val: &Value) {
    let full_key = format!("json:bgm:{kind}:{key}");
    crate::disk_cache::json_put(&full_key, val);
}

