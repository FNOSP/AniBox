//! TMDB 镜像/直连 HTTP 客户端、429 分类退避与降级、日期窗口算术与请求路径构造。

use crate::mirror_sign;
use serde_json::Value;
use std::sync::OnceLock;
use std::time::Duration;

/// 上游官方 API —— **仅降级直连路径使用**；正常流量一律走镜像（默认端点里不含这个域名）。
pub(super) const DIRECT_API: &str = "https://api.themoviedb.org/3";
/// 镜像主址 + 兜底址（同一 worker 的 workers.dev 入口；顺序即回退顺序）
pub(super) const DEFAULT_ENDPOINTS: &str =
    "https://tmdb.690075.xyz,https://fntv-tmdb-mirror.122983191.workers.dev";
pub(super) const MIRROR_TIMEOUT_SECS: u64 = 10;
/// 降级直连：克制的超时/重试（不把整个请求拖死）
pub(super) const DIRECT_TIMEOUT_SECS: u64 = 8;
pub(super) const DIRECT_MAX_ATTEMPTS: usize = 2;
pub(super) const DIRECT_RETRY_BACKOFF_MS: u64 = 500;

/// 语言参数（**镜像不再注入**，客户端每个请求都显式带）
pub(super) const LANG: &str = "zh-CN";
/// 图片语言：zh-CN + zh + en + ja + ko + null
/// （zh-CN 单独用会把 images 过滤成 0 条；漏掉 ja/ko 会导致日漫/日韩剧只有原语种 Logo 时被滤空）
pub(super) const INCLUDE_IMAGE_LANG: &str = "zh-CN,zh,en,ja,ko,null";
/// 视频（预告片）语言：en/ja 是绝大多数预告片的语言，null 收住无语言视频
pub(super) const INCLUDE_VIDEO_LANG: &str = "zh-CN,en,ja,null";

/// 镜像「每 IP 短时上限」的退避重试：最多 4 次尝试、指数退避 600ms 起
pub(super) const THROTTLE_MAX_ATTEMPTS: usize = 4;
pub(super) const THROTTLE_BASE_BACKOFF_MS: u64 = 600;
pub(super) const THROTTLE_MAX_BACKOFF_MS: u64 = 8_000;

/// 详情页 TMDB 元数据统一落盘 TTL：**30 天**（用户指定：点进剧集详情页拉取的元数据本地保存 30 天，不重复拉取）。
/// 覆盖：演职员表（CREDITS）、条目详情（SHOW）、单集剧照（SEASON_STILLS）、评分分布（RATING）、演职员人物详情。
/// 想立刻更新 → 详情页顶栏 ⟳ 强制刷新或设置面板「清理缓存」。
pub(super) const CREDITS_TTL_SECS: u64 = 30 * 24 * 3600;
/// 条目详情（tmdb_show_details）的 TTL（30 天）
pub(super) const SHOW_TTL_SECS: u64 = 30 * 24 * 3600;
/// 单集剧照（tmdb_season_stills，`/3/tv/{id}/season/{n}`）的落盘 TTL：**30 天**（新集出现或手动刷新时前端传 `force: true` 覆盖）。
pub(super) const SEASON_STILLS_TTL_SECS: u64 = 30 * 24 * 3600;

/// [lc-1576] 评分分布（tmdb_rating_details，镜像 /rating-details 路由）的落盘 TTL：**30 天**。
pub(super) const RATING_TTL_SECS: u64 = 30 * 24 * 3600;

/// [lc-123-rev5] 发现页落盘缓存 TTL（用户反馈"刷得太频繁，想要"检测新增才刷新"）：
///   · 当季 12 小时 / 即将播出 24 小时 —— 这类榜单一天最多变一两次，镜像侧还有自己的边缘缓存；
///   · 到期也**不无脑重拉**：带 ETag 条件请求，上游 304 就只顺延时间戳（见 disk_cache::json_cached_conditional）；
///   · 手动刷新 force 只跳过本地 TTL 检查，条件头照带（"检测新增"才叫刷新）。
/// 发现页数据本地持久化落盘 TTL：统一 **3 天**（用户要求：本地化持久保存，3 天刷新一次，手动点刷新除外）。
pub(super) const DISCOVER_TTL_SEASON_SECS: u64 = 3 * 24 * 3600;
pub(super) const DISCOVER_TTL_UPCOMING_SECS: u64 = 3 * 24 * 3600;
pub(super) const DISCOVER_TTL_TRENDING_SECS: u64 = 3 * 24 * 3600;


/// 用户自己的 key（可选）：env FNTV_TMDB_KEY → 主仓库 fn_config/config.json 的 tmdbApiKey。
/// 只在降级直连时用；镜像路径不需要 key。
pub(super) fn api_key() -> Option<String> {
    static KEY: OnceLock<Option<String>> = OnceLock::new();
    KEY.get_or_init(|| {
        if let Ok(k) = std::env::var("FNTV_TMDB_KEY") {
            if !k.trim().is_empty() {
                return Some(k.trim().to_string());
            }
        }
        // 主仓库 fn_config/config.json（Tauri2 PoC 复用主仓库配置，登录信息同源）
        let p = std::path::Path::new(&std::env::var("APPDATA").ok()?)
            .join("fntv/config.json");
        let s = std::fs::read_to_string(p).ok()?;
        let v: Value = serde_json::from_str(&s).ok()?;
        v.get("tmdbApiKey")
            .and_then(|k| k.as_str())
            .filter(|k| !k.trim().is_empty())
            .map(|k| k.trim().to_string())
    })
    .clone()
}

/// 镜像 client：10s 超时（镜像自带边缘缓存，正常响应很快）。
pub(super) fn mirror_client() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent("AniBox/0.1 (tmdb-mirror)")
            .connect_timeout(Duration::from_secs(5))
            .timeout(Duration::from_secs(MIRROR_TIMEOUT_SECS))
            .build()
            .expect("tmdb mirror http client")
    })
}

/// 降级直连 client：更短的 8s 超时（弱网下宁可报错也不拖着请求）。
pub(super) fn direct_client() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")
            .connect_timeout(Duration::from_secs(5))
            .timeout(Duration::from_secs(DIRECT_TIMEOUT_SECS))
            .build()
            .expect("tmdb direct http client")
    })
}

/// 镜像取数的失败分类：
///   Degradable —— 不可达/镜像故障/上游限流（可降级直连）
///   Fatal      —— 确定性拒绝（签名/路由/配置错误；降级只会掩盖问题）
///   Throttled  —— **镜像自己的每 IP 短时上限**（429 `{"error":"throttled"}`）：
///                 先退避重试（见 get_json），**不**按"上游限流"直接降级。
pub(super) enum FetchError {
    Degradable(String),
    Fatal(String),
    Throttled(String, u64),
}

/// 镜像 429 的两种语义（**绝不能混**，混了就会"被自己镜像限流 → 立刻改用用户 key 直连上游"）。
#[derive(Debug, PartialEq, Eq)]
pub(crate) enum Throttle429 {
    /// 我们镜像的每 IP 短时上限 → 退避重试
    MirrorThrottled,
    /// 上游 TMDB 429（镜像统计记 RATE_LIMIT）→ 立刻降级直连用户 key
    UpstreamRateLimited,
    /// 结构不认识：按"上游限流"的老行为处理（保守：不无限重试）
    Unknown,
}

/// 429 正文 → 语义分类。只认镜像 worker 的两个结构化 error。
pub(crate) fn classify_429(body: &str) -> Throttle429 {
    let err = serde_json::from_str::<Value>(body)
        .ok()
        .and_then(|v| v.get("error").and_then(|e| e.as_str()).map(|s| s.to_string()))
        .unwrap_or_default();
    match err.as_str() {
        "throttled" => Throttle429::MirrorThrottled,
        "upstream_rate_limited" => Throttle429::UpstreamRateLimited,
        _ => Throttle429::Unknown,
    }
}

/// Retry-After（秒）→ 退避毫秒；非法/过大 → None（走指数退避）
pub(super) fn retry_after_ms(headers: &reqwest::header::HeaderMap) -> Option<u64> {
    let s = headers.get("retry-after")?.to_str().ok()?.trim().to_string();
    let secs: u64 = s.parse().ok()?;
    Some((secs * 1000).min(THROTTLE_MAX_BACKOFF_MS))
}

pub(crate) fn year_of(s: &str) -> String {
    s.chars().take(4).collect()
}

/* ────────────── 日期算术（只为算「当季/下季」的日期窗口） ──────────────
   为什么不引 chrono/time：这里只需要「今天的日期」与「某季度的首末日期」，
   两个纯函数（Howard Hinnant 的 civil_from_days / days_from_civil 常数算法）就够，
   而且能**离线单测**（见本文件 tests）。TMDB 的 first_air_date 是**日期粒度**，
   用 UTC 日期（本机时区最多偏 8h，即中国凌晨 0-8 点会算作"昨天"）不会影响正确性：
   该窗口只决定"取哪些条目"，边界差一天在结果上只是多/少一条相邻条目。 */

/// 天数（自 1970-01-01，UTC）→ (年, 月, 日)
pub(super) fn civil_from_days(z: i64) -> (i64, u32, u32) {
    let z = z + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097; // [0, 146096]
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365; // [0, 399]
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100); // [0, 365]
    let mp = (5 * doy + 2) / 153; // [0, 11]
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32; // [1, 31]
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (if m <= 2 { y + 1 } else { y }, m, d)
}

/// (年, 月, 日) → 天数（自 1970-01-01，UTC）
pub(super) fn days_from_civil(y: i64, m: u32, d: u32) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400; // [0, 399]
    let mp = if m > 2 { m - 3 } else { m + 9 } as i64; // [0, 11]
    let doy = (153 * mp + 2) / 5 + d as i64 - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

/// 今天（UTC）的 YYYY-MM-DD —— discover 的日期窗口与"是否已开播"判据都用它
pub(crate) fn today_ymd() -> String {
    let (y, m, d) = civil_from_days((mirror_sign::now_secs() / 86_400) as i64);
    format!("{y:04}-{m:02}-{d:02}")
}

/// 某季度的首末日期（`next=false` 当季、`true` 下季；季度按 1-3/4-6/7-9/10-12 划分）。
/// 末日期取该季度最后一天的**真实天数**（2 月 28/29、大小月 30/31 都由日历算，不写死）。
pub(super) fn quarter_bounds(y: i64, m: u32, next: bool) -> (String, String) {
    let mut start_m = (m - 1) / 3 * 3 + 1; // 1 → 4 → 7 → 10
    let mut year = y;
    if next {
        start_m += 3;
        if start_m > 12 {
            start_m -= 12;
            year += 1;
        }
    }
    let end_m = start_m + 2;
    let (ny, nm) = if end_m == 12 { (year + 1, 1) } else { (year, end_m + 1) };
    let last_day = (days_from_civil(ny, nm, 1) - days_from_civil(year, end_m, 1)) as u32;
    (
        format!("{year:04}-{start_m:02}-01"),
        format!("{year:04}-{end_m:02}-{last_day:02}"),
    )
}

/// 主仓库 authFor：v4 JWT → Bearer 头；v3 → query 参数（**仅降级直连路径使用**）
pub(super) fn auth_params(key: &str) -> (Vec<(String, String)>, Vec<(String, String)>) {
    // (query 参数, header)。v4 JWT 走 Bearer 头；v3 走 api_key query
    if key.starts_with("eyJ") {
        (vec![], vec![("Authorization".into(), format!("Bearer {}", key))])
    } else {
        (vec![("api_key".into(), key.into())], vec![])
    }
}

/// 镜像 GET 的两种结局（[lc-123-rev5] 条件请求）：
///   NotModified = 带 `If-None-Match` 时镜像回 **304**（没变化，连 body 都没有）；
///   Fresh = 200 的正文 + 本次响应的 `ETag`（有就存进 disk_cache 的 meta，供下次探测）。
pub(crate) enum MirrorGet {
    NotModified,
    Fresh(Value, Option<String>),
}

/// 镜像 GET：多端点回退 + 准入签名 + 10s 超时。`path_with_query` 以 `/3` 开头。
/// **429 分两种**（见 classify_429）：
///   · `throttled`（镜像自己的每 IP 上限）→ Throttled（调用方退避重试；不换端点：同一 worker 状态一致）
///   · `upstream_rate_limited`（上游 TMDB 429，镜像记 RATE_LIMIT）→ Degradable（原有的降级直连）
/// 5xx/连接错误 → 试下一个端点，全部失败后 Degradable；4xx（含 401）→ Fatal。
/// [lc-123-rev5] `if_none_match` 有值时透传 `If-None-Match`，镜像可能回 304 且**无 body**。
pub(super) async fn mirror_get_full(
    path_with_query: &str,
    if_none_match: Option<&str>,
) -> Result<MirrorGet, FetchError> {
    // 缺密钥 = **配置错误 → 可降级**（按「镜像不可用」处理），不再直接失败：没有密钥就签不了名，
    // 连端点都不用试（省掉一次必然 401 的往返）。边界：只有「缺密钥」走这里；密钥**存在但错误**
    // 会拿到 401 bad_signature，那是确定性拒绝，仍按 Fatal 原样报错。
    let Some(secret) = mirror_sign::resolve_secret("FNTV_TMDB_SECRET", option_env!("FNTV_TMDB_SECRET"))
    else {
        crate::libmpv::trace(
            "[tmdb] WARN 未配置 FNTV_TMDB_SECRET（镜像密钥缺失）→ 按镜像不可用处理，降级直连用户 key",
        );
        return Err(FetchError::Degradable(
            "未配置 TMDB 镜像密钥（FNTV_TMDB_SECRET）→ 按镜像不可用降级。修复：用 dev.cmd 启动，\
             或设置该环境变量（值 = Fntv-Plus/tmdb-mirror/.secret.local 中 `FNTV_TMDB_SECRET=` 之后的部分）"
                .to_string(),
        ));
    };
    let mut last_err = String::new();
    // [lc-2415] 同 bgm.rs：跳过熔断中的端点（连接层失败过的地址在冷却期内不再白等超时）
    let eps = mirror_sign::healthy_endpoints(mirror_sign::resolve_endpoints(
        "FNTV_TMDB_ENDPOINT",
        DEFAULT_ENDPOINTS,
    ));
    for ep in eps {
        let url_str = format!("{ep}{path_with_query}");
        let url = match reqwest::Url::parse(&url_str) {
            Ok(u) => u,
            Err(e) => {
                last_err = format!("{ep} URL 非法: {e}");
                continue;
            }
        };
        // ⚠ 参与签名的 path+query 从**解析后的 URL** 取：与实际发出的请求逐字节一致
        // （避免 url crate 的百分号规范化让"签名的串"与"发出的串"漂移）。
        let signed_pwq = match url.query() {
            Some(q) => format!("{}?{}", url.path(), q),
            None => url.path().to_string(),
        };
        let mut rb = mirror_sign::apply_auth(mirror_client().get(url), &secret, "GET", &signed_pwq, "")
            .header("accept", "application/json");
        // [lc-123-rev5] 条件请求：带上次存下的 ETag，没变就拿 304（几字节，省流量也省上游配额）
        if let Some(et) = if_none_match.filter(|e| !e.is_empty()) {
            rb = rb.header("if-none-match", et);
        }
        let resp = match rb.send().await {
            Ok(r) => r,
            Err(e) => {
                last_err = format!("{ep} 连接失败/超时: {e}");
                crate::libmpv::trace(&format!("[tmdb] GET {path_with_query} → {ep} 连接失败: {e}"));
                mirror_sign::mark_endpoint_down(&ep); // [lc-2415] 连接层失败 → 熔断
                continue; // 连接错误/超时 → 切下一个端点
            }
        };
        mirror_sign::mark_endpoint_up(&ep); // [lc-2415] 端点已响应 → 解除熔断
        let status = resp.status().as_u16();
        let cache_hdr = resp
            .headers()
            .get("x-fntv-cache")
            .and_then(|v| v.to_str().ok())
            .unwrap_or("-")
            .to_string();
        if status == 304 {
            // 条件请求命中：上游说"没变"——连 body 都没有，直接把 NotModified 交给缓存层
            crate::libmpv::trace(&format!(
                "[tmdb] GET {path_with_query} → {ep} 304 Not Modified cache={cache_hdr}"
            ));
            return Ok(MirrorGet::NotModified);
        }
        if (200..300).contains(&status) {
            // ETag 必须在 body 被取走前读（json() 会消费 resp）
            let etag = resp
                .headers()
                .get("etag")
                .and_then(|v| v.to_str().ok())
                .map(str::to_string)
                .filter(|s| !s.is_empty());
            let v: Value = resp.json().await.map_err(|e| {
                FetchError::Degradable(format!("{ep} 响应不是合法 JSON: {e}"))
            })?;
            crate::libmpv::trace(&format!(
                "[tmdb] GET {path_with_query} → {ep} {status} cache={cache_hdr} etag={}",
                etag.as_deref().unwrap_or("-")
            ));
            return Ok(MirrorGet::Fresh(v, etag));
        }
        // Retry-After 必须在把 body 取走之前读（resp.text() 会 move resp）
        let retry_after = retry_after_ms(resp.headers());
        let text = resp.text().await.unwrap_or_default();
        crate::libmpv::trace(&format!(
            "[tmdb] GET {path_with_query} → {ep} {status} cache={cache_hdr} body={}",
            mirror_sign::truncate(&text, 160)
        ));
        if status == 429 {
            match classify_429(&text) {
                // ★ 镜像自己的每 IP 短时上限：退避重试（不是上游限流，不该立刻降级直连）
                Throttle429::MirrorThrottled => {
                    return Err(FetchError::Throttled(
                        format!("镜像短时限流（429 throttled）：{}", mirror_sign::truncate(&text, 160)),
                        retry_after.unwrap_or(THROTTLE_BASE_BACKOFF_MS),
                    ));
                }
                // 上游 TMDB 429（镜像统计 = RATE_LIMIT）：换 key 可能就不限了 → 交调用方降级直连
                Throttle429::UpstreamRateLimited | Throttle429::Unknown => {
                    return Err(FetchError::Degradable(format!(
                        "镜像上游限流（HTTP 429 RATE_LIMIT）：{}",
                        mirror_sign::truncate(&text, 200)
                    )));
                }
            }
        }
        if status >= 500 {
            last_err = format!("{ep} HTTP {status}: {}", mirror_sign::truncate(&text, 160));
            continue; // 5xx → 切下一个端点
        }
        // 4xx：确定性拒绝（签名/路由问题），换端点结果相同，直接报错且不降级
        return Err(FetchError::Fatal(if status == 401 {
            mirror_sign::auth_error_hint(&text, "FNTV_TMDB_SECRET")
        } else {
            format!("镜像请求失败（HTTP {status}）：{}", mirror_sign::truncate(&text, 200))
        }));
    }
    Err(FetchError::Degradable(format!(
        "所有镜像端点均不可达（最后：{last_err}）"
    )))
}

/// 降级直连上游（用户自己的 key）：v4 JWT → Bearer；v3 → api_key query（保留原区分逻辑）。
/// 克制重试：仅网络错误/超时/429/5xx 重试，最多 DIRECT_MAX_ATTEMPTS 次，间隔 500ms；其余 4xx 直接报错。
pub(super) async fn direct_get(path_with_query: &str, key: &str) -> Result<Value, String> {
    // /3/search/tv?... → 直连域名已是 .../3，去掉镜像路径里的 /3 前缀
    let api_path = path_with_query.strip_prefix("/3").unwrap_or(path_with_query);
    let (query_auth, header_auth) = auth_params(key);
    let mut url = format!("{DIRECT_API}{api_path}");
    // v3 的 api_key 走 query：分隔符要看 url 有没有已经是 query（写死 '&' 时，
    // 无 query 的路径如 /3/configuration 会拼成 ".../configuration&api_key=..." → 400 非法 URL）。
    // 现有调用点都带 query，所以这条只在将来新增无 query 路径时才会显形——先修掉。
    let mut sep = if url.contains('?') { '&' } else { '?' };
    for (k, v) in &query_auth {
        url.push(sep);
        url.push_str(&format!("{}={}", k, urlencoding::encode(v)));
        sep = '&';
    }
    let mut last_err = String::new();
    for attempt in 1..=DIRECT_MAX_ATTEMPTS {
        if attempt > 1 {
            tokio::time::sleep(Duration::from_millis(DIRECT_RETRY_BACKOFF_MS)).await;
        }
        let mut rb = direct_client().get(&url).header("accept", "application/json");
        for (k, v) in &header_auth {
            rb = rb.header(k, v);
        }
        match rb.send().await {
            Ok(resp) => {
                let status = resp.status().as_u16();
                if (200..300).contains(&status) {
                    crate::libmpv::trace(&format!(
                        "[tmdb] 降级直连成功 {api_path} {status} (attempt {attempt})"
                    ));
                    return resp
                        .json()
                        .await
                        .map_err(|e| format!("直连响应不是合法 JSON: {e}"));
                }
                let text = resp.text().await.unwrap_or_default();
                if status == 429 || status >= 500 {
                    last_err = format!("直连 HTTP {status}: {}", mirror_sign::truncate(&text, 160));
                    continue; // 瞬时类 → 再试一次（上限 2 次），不做无限重试
                }
                return Err(format!(
                    "直连失败（HTTP {status}）：{}",
                    mirror_sign::truncate(&text, 200)
                ));
            }
            Err(e) => {
                last_err = format!("直连网络错误/超时: {e}");
                continue;
            }
        }
    }
    Err(format!("直连 TMDB 失败（{DIRECT_MAX_ATTEMPTS} 次尝试后）：{last_err}"))
}

/// 取数主入口（**/3/* 常规路径**）：镜像 + 短时限流退避重试 + 降级直连（骨架见 mirror_with_retry）。
/// [lc-123-rev5] `if_none_match` 有值时走**条件请求**（镜像可能回 304，交给调用方决定"不动内容"）。
/// 降级直连那条路径不带条件头（官方域是否支持 ETag 不确定）→ 结果按 Fresh(_, None) 处理。
pub(super) async fn get_json_cond(
    path_with_query: &str,
    if_none_match: Option<&str>,
) -> Result<MirrorGet, String> {
    mirror_with_retry(path_with_query, if_none_match, true).await
}

/// [lc-1576] 镜像取数公共骨架（get_json_cond / get_json_mirror_only 共用，**避免两处退避逻辑漂移**）：
///   · **镜像短时限流（429 throttled）→ 指数退避重试**（最多 THROTTLE_MAX_ATTEMPTS 次；
///     这是*我们自己的*镜像闸门，不是上游限流，直接降级反而多打自己的配额）；
///   · 其余 Degradable（上游 429 RATE_LIMIT / 不可达 / 镜像故障）：
///     `degrade_direct=true`  → 有用户 key 就降级直连并打日志、没有 key 返回合并错误（/3/* 路径）；
///     `degrade_direct=false` → **原样报错**（镜像专属路由：上游没有这条路径，降级只会多打一次
///                              必然 404 的请求、还会把错误信息带偏）。
/// 退避重试耗尽后仍走同一判定 —— 只是不再"一撞就降"。
pub(super) async fn mirror_with_retry(
    path_with_query: &str,
    if_none_match: Option<&str>,
    degrade_direct: bool,
) -> Result<MirrorGet, String> {
    let mut throttle_cause = String::new();
    for attempt in 1..=THROTTLE_MAX_ATTEMPTS {
        match mirror_get_full(path_with_query, if_none_match).await {
            Ok(v) => return Ok(v),
            Err(FetchError::Fatal(e)) => return Err(e),
            Err(FetchError::Throttled(msg, wait)) => {
                // 第一次响应带 Retry-After 就用它；之后（或没带）按 600/1200/2400ms 指数退避
                let backoff = if attempt == 1 {
                    wait
                } else {
                    (THROTTLE_BASE_BACKOFF_MS << (attempt - 1)).min(THROTTLE_MAX_BACKOFF_MS)
                };
                throttle_cause = msg;
                if attempt == THROTTLE_MAX_ATTEMPTS {
                    break; // 退避用尽 → 落到下方的降级判定
                }
                crate::libmpv::trace(&format!(
                    "[tmdb] 镜像短时限流（throttled），{backoff}ms 后重试（第 {attempt}/{THROTTLE_MAX_ATTEMPTS} 次）"
                ));
                tokio::time::sleep(Duration::from_millis(backoff)).await;
                continue;
            }
            // 降级直连不带条件头（官方域支持与否不确定）→ 结果按 Fresh(_, None) 收下
            Err(FetchError::Degradable(cause)) => {
                if !degrade_direct {
                    return Err(cause);
                }
                return degrade_or_err(path_with_query, cause)
                    .await
                    .map(|v| MirrorGet::Fresh(v, None));
            }
        }
    }
    // 重试到上限仍被我们自己限流：这时才走降级判定（有 key 直连，无 key 报错并说明退避次数）
    let cause = format!("{throttle_cause}（已退避重试 {THROTTLE_MAX_ATTEMPTS} 次）");
    if degrade_direct {
        degrade_or_err(path_with_query, cause)
            .await
            .map(|v| MirrorGet::Fresh(v, None))
    } else {
        Err(cause)
    }
}

/// 无条件 GET（原有调用点用这个）：把 get_json_cond 的 Fresh 拆出来。
pub(super) async fn get_json(path_with_query: &str) -> Result<Value, String> {
    match get_json_cond(path_with_query, None).await? {
        MirrorGet::Fresh(v, _) => Ok(v),
        MirrorGet::NotModified => Err("未带条件头却收到 304（不应发生）".to_string()),
    }
}

/// [lc-1576] 镜像**专属路由**（上游官方 API 没有的路径，如 `/rating-details/...`）取数：
/// 与 get_json 同套（签名 + 多端点回退 + 429 分类 + throttled 退避重试），但**不做降级直连**。
pub(super) async fn get_json_mirror_only(path_with_query: &str) -> Result<Value, String> {
    match mirror_with_retry(path_with_query, None, false).await? {
        MirrorGet::Fresh(v, _) => Ok(v),
        MirrorGet::NotModified => Err("未带条件头却收到 304（不应发生）".to_string()),
    }
}

/// 人物接口：**镜像优先，镜像不可用才回退官方直连**（与 get_json 一致），
/// 额外把「镜像 404」视为「该路由未提供」→ 也允许回退直连（有用户 key 时）。
/// 401/403 等明确拒绝仍原样报错，不直连；镜像成功时不会触碰官方域。
pub(super) async fn get_json_person_mirror_first(path_with_query: &str) -> Result<Value, String> {
    match get_json(path_with_query).await {
        Ok(v) => Ok(v),
        Err(e) if is_mirror_404(&e) => {
            let Some(key) = api_key() else {
                return Err(format!(
                    "{e}；未配置个人 TMDB API Key（config.json 的 tmdbApiKey 或环境变量 FNTV_TMDB_KEY），无法回退直连"
                ));
            };
            crate::libmpv::trace(&format!(
                "[tmdb] 镜像 404（路由未提供）→ 回退官方直连：{path_with_query}"
            ));
            direct_get(path_with_query, &key)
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

/// Degradable → 有用户 key 就直连重试；没有 key 就返回「已尝试降级」的合并错误。
pub(super) async fn degrade_or_err(path_with_query: &str, cause: String) -> Result<Value, String> {
    let Some(key) = api_key() else {
        return Err(format!(
            "{cause}；未配置个人 TMDB API Key（config.json 的 tmdbApiKey 或环境变量 FNTV_TMDB_KEY），无法降级直连，请稍后重试"
        ));
    };
    crate::libmpv::trace(&format!("[tmdb] 镜像不可用，降级直连（用户 key）：{cause}"));
    direct_get(path_with_query, &key)
        .await
        .map_err(|e| format!("{cause}；降级直连也失败：{e}"))
}

pub(super) fn names_of(v: Option<&Value>) -> Vec<String> {
    match v.and_then(|v| v.as_array()) {
        Some(arr) => arr
            .iter()
            .filter_map(|x| {
                x.get("name")
                    .and_then(|n| n.as_str())
                    .filter(|s| !s.is_empty())
                    .map(|s| s.to_string())
            })
            .collect(),
        None => vec![],
    }
}

/// [lc-1577] TMDB 官方题材表（zh-CN）——**列表类端点**（discover / search）的结果对象只带
/// `genre_ids: [18, 80]`（数字），只有详情端点才带 `genres: [{id,name}]`（见 names_of）。
/// 这里补 id→中文名映射：电影/剧集共用一张表（同 id 在两边中文名一致，如 18=剧情、16=动画；
/// 10759 / 10762~10768 是剧集独有）。**认不出的 id 一律丢弃**（宁可少标，也不编名字）。
pub(super) fn genre_name(id: i64) -> Option<&'static str> {
    Some(match id {
        28 => "动作",
        12 => "冒险",
        16 => "动画",
        35 => "喜剧",
        80 => "犯罪",
        99 => "纪录",
        18 => "剧情",
        10751 => "家庭",
        14 => "奇幻",
        36 => "历史",
        27 => "恐怖",
        10402 => "音乐",
        9648 => "悬疑",
        10749 => "爱情",
        878 => "科幻",
        10770 => "电视电影",
        53 => "惊悚",
        10752 => "战争",
        37 => "西部",
        // —— 剧集独有 ——
        10759 => "动作冒险",
        10762 => "儿童",
        10763 => "新闻",
        10764 => "真人秀",
        10765 => "科幻奇幻",
        10766 => "肥皂剧",
        10767 => "脱口秀",
        10768 => "战争政治",
        _ => return None,
    })
}

/// `genre_ids: [18, 80, 99999]` → `["剧情", "犯罪"]`（保序、去重、未知 id 丢弃）
pub(super) fn genre_names(v: Option<&Value>) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    if let Some(arr) = v.and_then(|v| v.as_array()) {
        for x in arr {
            let Some(id) = x.as_i64() else { continue };
            if let Some(n) = genre_name(id) {
                let s = n.to_string();
                if !out.contains(&s) {
                    out.push(s);
                }
            }
        }
    }
    out
}

/* ══════════ 请求路径构造（纯函数）—— **显式语言参数只在这里拼**，单测逐条钉住 ══════════
   为什么集中：镜像是可替换的（worker 有兜底址、还能整个换成官方域），语言参数一旦散落在各
   调用点，就会在"镜像不再注入 zh-CN"之后静默退回英文——集中 + 单测能保证新增端点不会再漏。 */

/// 搜索路径：先精确名+年（TV 是 first_air_date_year），再退纯名（与主仓库 tmdbSearchBest 同序）
pub(super) fn search_path(mt: &str, title: &str, year: &str) -> String {
    let mut p = format!("/3/search/{mt}?query={}&language={LANG}", urlencoding::encode(title));
    if !year.is_empty() {
        let yk = if mt == "movie" { "year" } else { "first_air_date_year" };
        p.push_str(&format!("&{}={}", yk, urlencoding::encode(year)));
    }
    p
}

/// IMDb → TMDB 的 find 端点（`external_source=imdb_id`；结果按 movie_results/tv_results 分组）
pub(super) fn find_path(imdb_id: &str) -> String {
    format!(
        "/3/find/{}?external_source=imdb_id&language={LANG}",
        urlencoding::encode(imdb_id)
    )
}

/// 详情：`language` + `include_image_language` + `include_video_language` **全部显式**
/// （镜像已不再注入 language；图片/视频语言靠 include_* 收住 en/null，否则 zh-CN 会把它们滤空）
pub(super) fn detail_path(mt: &str, id: i64, append: &str) -> String {
    format!(
        "/3/{mt}/{id}?language={LANG}&append_to_response={append}\
         &include_image_language={INCLUDE_IMAGE_LANG}&include_video_language={INCLUDE_VIDEO_LANG}"
    )
}

/// 演员表路径：剧集要 `aggregate_credits`（roles[].episode_count 才有的"演了几集"），电影只需 credits
pub(super) fn credits_path(mt: &str, id: i64) -> String {
    let append = if mt == "tv" { "aggregate_credits,credits" } else { "credits" };
    format!(
        "/3/{mt}/{id}?language={LANG}&append_to_response={append}&include_image_language={INCLUDE_IMAGE_LANG}"
    )
}

/// [季级演员] 某一季的演员表：`/3/tv/{id}/season/{n}/credits`。
/// 注意 TMDB 的季 credits **只给 cast（本季登场演员），没有 crew**；制作人员仍用剧级
/// aggregate credits（见 tmdb_credits 的 crew 兜底）。这样切季后演员表按季变化，
/// 不会一直显示整部剧/第一季的聚合名单。
pub(super) fn season_credits_path(id: i64, season: i64) -> String {
    format!("/3/tv/{id}/season/{season}/credits?language={LANG}")
}

/// 发现页：`language` 同样显式；`vote_min` 只有"当季"能带（未开播条目 vote_count=0 会被滤空）
pub(super) fn discover_path(
    media_type: &str,
    gte_key: &str,
    gte: &str,
    lte_key: &str,
    lte: &str,
    vote_min: bool,
    page: i64,
) -> String {
    let mut p = format!("/3/discover/{media_type}?sort_by=popularity.desc&{gte_key}={gte}&language={LANG}");
    if !lte.is_empty() {
        p.push_str(&format!("&{lte_key}={lte}"));
    }
    if vote_min {
        p.push_str("&vote_count.gte=5");
    }
    p.push_str(&format!("&page={page}"));
    p
}

/// [lc-1577] 发现页「热门」榜：**全时段** popularity 排序，**不带日期窗口**（与当季/即将播出区分）。
/// `vote_count.gte=100` 滤掉刚建条目/零票垃圾 —— 比当季的 5 更严：没有日期窗口兜底，太松会混进冷门。
pub(super) fn popular_path(media_type: &str, page: i64) -> String {
    format!(
        "/3/discover/{media_type}?sort_by=popularity.desc&vote_count.gte=100&language={LANG}&page={page}"
    )
}

/// [lc-1600] 游客模式「最近热门」：TMDB 官方 trending 端点（**周榜**，`/3/trending/{tv|movie}/week`）。
/// 响应形状与 discover 一致（results[] 同一套字段：id/name/first_air_date/vote_average/
/// poster_path/backdrop_path/overview/genre_ids…），所以 discover_payload 直接复用；
/// 路径同样**显式带 language=zh-CN**（镜像不注入，漏了就退回英文标题）。
pub(super) fn trending_path(media_type: &str) -> String {
    format!("/3/trending/{media_type}/week?language={LANG}")
}

/// [lc-1604] 游客首页「最近热门番剧」：TMDB discover —— 动画题材(16) + 日本原作语言 + 人气排序。
/// `first_air_date.gte={gte}` = **近半年滚动窗口**（由调用方算 gte；无 lte）——
/// 没有窗口会取到"全站最热动画"（哆啦A梦/死神/宝可梦 这种常青老番），不符合"最近热门"；
/// vote_count.gte=50（比 popular_path 的 100 宽松：半年窗口已足够收窄，别把刚开播的当季新番滤掉）。
pub(super) fn anime_path(gte: &str, page: i64) -> String {
    format!("/3/discover/tv?sort_by=popularity.desc&with_genres=16&with_original_language=ja&first_air_date.gte={gte}&vote_count.gte=50&language={LANG}&page={page}")
}

