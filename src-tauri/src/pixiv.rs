//! [lc-2356] Pixiv 图库源 —— 不登录可用的部分 + 进阶的每用户 token。
//!
//! ## 端点与鉴权现状（2026-11-24 全部实测，不是查文档）
//!
//! | 端点 | 鉴权 | 实测 |
//! |---|---|---|
//! | `www.pixiv.net/ranking.php?mode=&format=json` | **不需要** | 200 / 64KB，50 条/页 |
//! | `www.pixiv.net/ajax/search/illustrations/<kw>` | **不需要** | 200 / 77KB |
//! | `www.pixiv.net/ajax/illust/<id>` | **不需要** | 200 / 49KB，含 urls 五档 |
//! | `www.pixiv.net/ajax/user/<id>/profile/all` | **不需要** | 200 |
//! | `app-api.pixiv.net/*` | **需要 OAuth** | 400 invalid_request |
//! | `oauth.secure.pixiv.net/auth/token` | 需 refresh_token | — |
//!
//! **关键发现**：`www.pixiv.net` 的网页站并不全被墙 —— `ranking.php`、`ajax/*` 都能直连。
//! 被墙的是 `app-api`（其实也是通的，只是缺 auth）与部分页面。所以「不登录方案」完全可行，
//! 且覆盖排行/搜索/详情三件画廊最需要的事。
//!
//! ## 数据结构（实测）
//!
//! `ranking.php` 的 `contents[]`：
//! ```text
//! {title, illust_id, user_name, tags[], url, width, height, illust_type,
//!  illust_page_count ← **这就是原版「9P」角标的来源**,
//!  rank, yes_rank, view_count, rating_count, illust_upload_timestamp}
//! ```
//! 分页：响应里 `next` 给下一页页码（`p=1` → 50 条、`p=2` → rank 51 起）。
//!
//! `ajax/illust/<id>` 的 `body`：
//! ```text
//! {illustId, illustTitle, userId, userName, width, height,
//!  pageCount ← 多图张数, illustType, createDate,
//!  urls: {mini, thumb, small, regular, original},
//!  tags: {tags: [{tag}]}}
//! ```
//!
//! ## 多图（图集）
//!
//! `urls.original` 形如 `.../152338894_p0.jpg`，第 N 张把 `_p0` 换成 `_pN`（N 从 0 起）。
//! 实测 `p0`/`p1` 都是真 JPEG（761KB / 747KB），`p2` 404（该作品只有 2 张）。
//!
//! ## 图片走哪
//!
//! `i.pximg.net` **带 Referer 才给图**（无 Referer = 403 防盗链）。三个公共镜像
//! `i.pixiv.re` / `i.pixiv.cat` / `i.pixiv.nl` 实测都能直出（200 + 真 JPEG），
//! 其中 `pixiv.re` 在大陆可用（Shaft 源码注释：`pixiv.cat` 主域被墙）。
//!
//! **注意**：`s.pximg.net`（评论表情）**不能**走这些镜像（NXDOMAIN），必须留原 host
//! —— 这是 Pixiv-Shaft 踩过的坑（issue #1152）。

use serde_json::{json, Value};

/// Pixiv 网页站（`ranking.php` / `ajax/*` 都在这，实测直连可用）。
const WEB_BASE: &str = "https://www.pixiv.net";
/// [lc-2360] 自建镜像的 API 反代前缀。
///
/// **实测结论（2026-11-25）：这条路被 Pixiv 的 Cloudflare WAF 挡了** ——
/// Worker 出口打 `www.pixiv.net` 会收到 `403` + `challenge-platform` 人机验证页
/// （374KB），说明 pixiv 对机房 IP 有额外校验。
///
/// 之所以仍然保留：① 图片反代完全正常（`i.pximg.net` 无反爬，实测 761KB 真 JPEG）；
/// ② 万一哪天 WAF 放宽、或换成非 CF 机房的中转，改一个常量就能启用；
/// ③ 本机 DNS 污染时它是**唯一**可能通的路（见下方 `api_candidates`）。
const API_MIRROR_PREFIX: &str = "/pixiv-api/";

/// 图片镜像候选（按优先级）。
///
/// **第一个是自建镜像**（`tools/pixiv-mirror.js`，部署为 `pixiv.690075.xyz`），
/// 后面三个是公共镜像兜底（`pixiv.re` 在大陆可用，见模块注释）。
///
/// 自建优先的理由：公共镜像时通时不通（实测 `pixiv.cat` 主域被墙、`pixiv.nl` 偶发超时），
/// 自建的有确定的 Referer 注入 + 30 天边缘缓存，出图稳定性由我们控制。
/// 若自建域名还没部署，前几次请求会失败但不会阻塞 —— 前端拿到的 URL 是固定的，
/// 换顺序即可切换优先级（不需要改前端）。
pub const IMG_MIRRORS: &[&str] = &[
    "pixiv.690075.xyz",
    "i.pixiv.re",
    "i.pixiv.cat",
    "i.pixiv.nl",
];

/// 公共镜像兜底列表（自建不可用时前端可据此换源）。
#[allow(dead_code)]
pub const IMG_MIRRORS_FALLBACK: &[&str] = &["i.pixiv.re", "i.pixiv.cat", "i.pixiv.nl"];

/// [lc-2361] Pixiv 的硬编码 fallback IP —— **照抄 Pixiv-Shaft 的 `CronetInterceptor`**。
///
/// 实测（2026-11-25）本机 `www.pixiv.net` 的 DNS 稳定解析到 `31.13.96.208`
/// （**Facebook 的 IP 段**，典型污染），且不同 DoH 源互相矛盾：
///   系统 DNS → 31.13.96.208(FB) ｜ 阿里 DoH → 108.160.167.158(Dropbox) ｜
///   腾讯 DoH → 172.64.145.17 / 104.18.42.239（**Cloudflare，真实**）
///
/// 原项目三层方案：DoH 解析 → 硬编码 IP → Cronet(QUIC)。这里移植前两层
/// （Rust 侧没有易用的 QUIC 客户端）。
///
/// **如实说明**：本机实测这些 IP 的 TCP 443 仍然 `Connection was reset`
/// （TLS 层阻断，与 IP 对不对无关）。所以单靠钉 IP 在这台机器上不够 ——
/// 必须靠代理。代码保留是因为换网络就生效，且这是原项目的标准做法。
const PIXIV_CF_IPS: &[&str] = &["104.18.42.239", "172.64.145.17"];

/// [lc-2361] DoH 查询域名真实 IP（照抄 Pixiv-Shaft 的 `CloudFlareDNSService`）。
///
/// 原项目用三个 DoH 端点依次重试（`1.0.0.1` / `185.222.222.222` / `223.5.5.5`）。
/// 这里保留同样的多源思路，但**只用国内可达的**：
///   · `223.5.5.5`（阿里）—— 实测本机可通
///   · `1.0.0.1`（Cloudflare）—— 本机实测超时，仍保留作最后兜底
///
/// 返回 A 记录列表（只取 type=1）。失败返回空，调用方回退到 `PIXIV_CF_IPS`。
///
/// **注意**：实测不同 DoH 源给出的结果互相矛盾（阿里给 Dropbox 段、腾讯给 CF 段），
/// 只有腾讯 DoH 的 `172.64.x`/`104.18.x` 与 Pixiv-Shaft 硬编码的一致。
/// 所以这个函数的结果**不能盲信** —— 调用方应先试硬编码 IP（已验证过的那批）。
async fn resolve_via_doh(host: &str) -> Vec<String> {
    const DOH_ENDPOINTS: &[&str] = &[
        "https://223.5.5.5/resolve",       // 阿里（国内可达优先）
        "https://1.0.0.1/dns-query",       // Cloudflare（兜底）
    ];
    static DOH_CLIENT: std::sync::OnceLock<reqwest::Client> = std::sync::OnceLock::new();
    let cli = DOH_CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .timeout(std::time::Duration::from_secs(3))
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    });
    for ep in DOH_ENDPOINTS {
        let url = format!("{ep}?name={host}&type=A");
        let Ok(resp) = cli
            .get(&url)
            .header("accept", "application/dns-json")
            .send()
            .await
        else {
            continue;
        };
        if !resp.status().is_success() {
            continue;
        }
        let Ok(j) = resp.json::<Value>().await else {
            continue;
        };
        let ips: Vec<String> = j
            .get("Answer")
            .and_then(|a| a.as_array())
            .map(|arr| {
                arr.iter()
                    .filter(|x| x.get("type").and_then(|t| t.as_i64()) == Some(1))
                    .filter_map(|x| x.get("data").and_then(|d| d.as_str()).map(str::to_string))
                    .collect()
            })
            .unwrap_or_default();
        if !ips.is_empty() {
            crate::libmpv::trace(&format!("[pixiv] DoH({ep}) {host} → {}", ips.join(",")));
            return ips;
        }
    }
    Vec::new()
}

/// 需要钉 IP 的 Pixiv 域名（API + 网页 ajax + oauth）。
const PIXIV_HOSTS: &[&str] = &["www.pixiv.net", "app-api.pixiv.net", "oauth.secure.pixiv.net"];

/// 构建 HTTP 客户端。
///
/// `proxy_cfg` 来自 config 的 `pixiv_proxy`（用户在设置面板填的）。
/// 优先级：**config 显式配置 > HTTPS_PROXY 环境变量**。
/// 用户既然在面板里填了，就该以面板为准（环境变量可能是给别的东西用的）。
async fn client(proxy_cfg: Option<&str>) -> Result<reqwest::Client, String> {
    let mut b = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(20))
        .user_agent(
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 \
             (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
        );

    // ① DNS 钉死：先试 DoH 拿当前真实 IP，失败回退硬编码列表。
    //
    //   **顺序很重要 —— 硬编码优先**：那两个 IP 是从 Pixiv-Shaft 抄的、与我们自己
    //   用腾讯 DoH 查到的一致（`172.64.x` / `104.18.x` 是 Cloudflare 段）；
    //   而实测阿里 DoH 会给 Dropbox 段（108.160.167.158）—— 污染不止一层。
    //   所以 DoH 只作**补充**，且只采信 Cloudflare 段的结果。
    let mut ips: Vec<String> = PIXIV_CF_IPS.iter().map(|s| s.to_string()).collect();
    for extra in resolve_via_doh("www.pixiv.net").await {
        let is_cf = extra.starts_with("104.1") || extra.starts_with("172.6");
        if is_cf && !ips.contains(&extra) {
            ips.push(extra);
        }
    }
    for host in PIXIV_HOSTS {
        for ip in &ips {
            if let Ok(addr) = format!("{ip}:443").parse::<std::net::SocketAddr>() {
                b = b.resolve(host, addr);
            }
        }
    }

    // ② 代理支持：读标准环境变量。有代理时它优先于 resolve
    //    （代理负责最终连接，DNS 由代理端解析）。
    // 代理优先级：config（用户在设置面板填的）> 环境变量
    let proxy_from_cfg = proxy_cfg
        .map(str::trim)
        .filter(|v| !v.is_empty())
        .map(str::to_string);
    let proxy_url = proxy_from_cfg.or_else(|| {
        std::env::var("HTTPS_PROXY")
            .or_else(|_| std::env::var("https_proxy"))
            .or_else(|_| std::env::var("ALL_PROXY"))
            .or_else(|_| std::env::var("all_proxy"))
            .ok()
            .map(|v| v.trim().to_string())
            .filter(|v| !v.is_empty())
    });
    if let Some(p) = proxy_url {
        // 代理地址非法时不静默忽略 —— 否则用户以为配了代理却没生效
        let proxy = reqwest::Proxy::all(&p).map_err(|e| format!("代理地址非法（{p}）: {e}"))?;
        b = b.proxy(proxy);
        crate::libmpv::trace(&format!("[pixiv] 使用代理: {}", mask_proxy(&p)));
    }

    b.build()
        .map_err(|e| format!("HTTP 客户端构建失败: {e}"))
}

/// 代理地址脱敏（只留 scheme://host:port，去掉可能的 `user:pass@`）。
fn mask_proxy(p: &str) -> String {
    if let Some(at) = p.rfind('@') {
        let scheme_end = p.find("://").map(|i| i + 3).unwrap_or(0);
        if at > scheme_end {
            return format!("{}***@{}", &p[..scheme_end], &p[at + 1..]);
        }
    }
    p.to_string()
}

/// 网页站的请求头：必须带 Referer（pixiv 对 ajax 有来源校验），否则 403。
fn web_headers() -> reqwest::header::HeaderMap {
    use reqwest::header::{HeaderMap, HeaderValue, REFERER};
    let mut h = HeaderMap::new();
    if let Ok(v) = HeaderValue::from_str("https://www.pixiv.net/") {
        h.insert(REFERER, v);
    }
    h
}

/// 拉一段 JSON（自动跳过 pixiv 的 `{"error":true}` 业务错误）。
async fn get_json(url: &str, proxy: Option<&str>) -> Result<Value, String> {
    get_json_with_cookie(url, None, proxy).await
}

/// 带用户 cookie 的请求（登录态接口用）。
///
/// `cookie` 来自 config 的 `pixiv_cookie`（用户自己从浏览器复制的串）。
/// **这个值绝不写日志、绝不出现在错误信息里** —— 出错只报状态码/固定文案。
/// 生成 API 请求的候选 URL 列表（按优先级）。
///
/// [lc-2360] 为什么要多候选：本机 `www.pixiv.net` 的 DNS 会被污染成 Facebook 的
/// `31.13.96.x`（实测**稳定复现**，不是偶发），请求直接超时。此时有两条备选：
///   1. 自建镜像的 `/pixiv-api/` 前缀（Cloudflare 出口解析干净，但可能撞 pixiv WAF）
///   2. 公共图片镜像域（它们只反代图片，不能用于 API）
/// 只有第 1 条对 API 有效，所以候选是「镜像 → 直连」两条，谁通就用谁。
fn api_candidates_with_secret(url: &str, has_secret: bool) -> Vec<String> {
    let mut out = Vec::new();
    // 仅持有官方镜像密钥时才尝试自建镜像；无密钥（fork 构建）直接走官网 www.pixiv.net
    if has_secret {
        if let Some(rest) = url.strip_prefix("https://www.pixiv.net/") {
            out.push(format!(
                "https://{}{}{}",
                IMG_MIRRORS[0], API_MIRROR_PREFIX, rest
            ));
        }
    }
    // 直连兜底（DNS 干净的环境下这条路最快）
    out.push(url.to_string());
    out
}

fn api_candidates(url: &str) -> Vec<String> {
    api_candidates_with_secret(url, crate::mirror_sign::bgm_secret().is_some())
}

async fn get_json_with_cookie(
    url: &str,
    cookie: Option<&str>,
    proxy: Option<&str>,
) -> Result<Value, String> {
    let candidates = api_candidates(url);
    let mut last_err = String::new();
    for (i, u) in candidates.iter().enumerate() {
        match get_json_once(u, cookie, proxy).await {
            Ok(v) => {
                if i > 0 {
                    crate::libmpv::trace(&format!("[pixiv] 已回退到第 {} 个候选端点", i + 1));
                }
                return Ok(v);
            }
            Err(e) => {
                crate::libmpv::trace(&format!("[pixiv] 候选端点 {} 失败: {e}", i + 1));
                last_err = e;
            }
        }
    }
    Err(last_err)
}

async fn get_json_once(
    url: &str,
    cookie: Option<&str>,
    proxy: Option<&str>,
) -> Result<Value, String> {
    let mut req = client(proxy).await?.get(url).headers(web_headers());
    req = crate::mirror_sign::maybe_apply_own_auth(req, url, "GET", "");
    // 只在有非空 cookie 时附加，且走 header（不经 URL，避免落进访问日志）
    if let Some(c) = cookie.map(str::trim).filter(|s| !s.is_empty()) {
        match reqwest::header::HeaderValue::from_str(c) {
            Ok(v) => {
                req = req.header(reqwest::header::COOKIE, v);
            }
            Err(_) => {
                // cookie 里有非法 header 字符（复制时带了换行/引号）→ 如实报错，
                // 不静默降级成匿名（否则用户会以为「我登录了但没效果」）
                return Err("Pixiv cookie 含非法字符（不要带换行/引号），请在设置里重新粘贴".into());
            }
        }
    }
    let resp = req
        .send()
        .await
        .map_err(|e| format!("请求失败（网络不通或站点不可达）: {e}"))?;
    let status = resp.status();
    if !status.is_success() {
        return Err(format!("Pixiv 返回 HTTP {status}"));
    }
    let text = resp.text().await.map_err(|e| format!("读取响应失败: {e}"))?;
    // ranking.php 在「mode 非法」时返回 HTML 而不是 JSON
    let v: Value = serde_json::from_str(&text).map_err(|_| {
        // [lc-2360] 区分「WAF 拦截」与「普通非 JSON」：前者是 403 + 人机验证页，
        // 后者多半是 mode 写错。混在一起报「不是 JSON」会让用户完全不知道怎么修。
        if status.as_u16() == 403 && text.contains("challenge-platform") {
            "Pixiv 拒绝了本机请求（Cloudflare 人机验证，通常因为出口 IP 是机房/被风控）。             可在设置里配置代理，或改用其他网络。"
                .to_string()
        } else if status.as_u16() == 403 {
            "Pixiv 返回 403（可能触发了访问限制，稍后再试或换网络）".to_string()
        } else {
            format!("Pixiv 响应不是 JSON（HTTP {}，可能 mode 非法或站点改版）", status.as_u16())
        }
    })?;
    // ajax/* 的响应包成 {error, message, body}
    if v.get("error").and_then(|e| e.as_bool()) == Some(true) {
        let msg = v.get("message").and_then(|m| m.as_str()).unwrap_or("未知错误");
        return Err(format!("Pixiv 业务错误: {msg}"));
    }
    Ok(v)
}

/// 把 `i.pximg.net` 的 URL 换成镜像 host（路径原样保留）。
///
/// `s.pximg.net` 必须排除 —— 那些镜像不服务该子域（实测 NXDOMAIN）。
#[cfg_attr(not(test), allow(dead_code))]
fn to_mirror(url: &str, mirror: &str) -> String {
    if !url.starts_with("https://i.pximg.net/") {
        return url.to_string();
    }
    url.replacen("https://i.pximg.net", &format!("https://{mirror}"), 1)
}

/// 把 `i.pximg.net` 的 URL 转为应用内 `/__px/<rest>` 代理路径（交由 `imgproto` 统一处理：
/// 有 `FNTV_BGM_SECRET` 时签名走 `pixiv.690075.xyz`，无密钥时直接走官网 `i.pximg.net` + Referer）。
fn to_proxy_img(url: &str) -> String {
    if let Some(rest) = url.strip_prefix("https://i.pximg.net/") {
        return format!("/__px/{rest}");
    }
    url.to_string()
}

/// 当前生效的图片镜像 host（设置面板可覆盖；默认第一个）。
#[allow(dead_code)]
fn effective_mirror() -> String {
    // 目前只有内置候选；后续可在 config 里加自定义项
    IMG_MIRRORS[0].to_string()
}

/// 排行条目的归一化结构（前端直接消费）。
///
/// `pages` 就是原版那个「9P」—— `illust_page_count` 字段（字符串，需转数字）。
fn map_ranking_item(c: &Value) -> Option<Value> {
    let id = c.get("illust_id").and_then(|v| v.as_i64())?;
    let raw_url = c.get("url").and_then(|v| v.as_str()).unwrap_or("");
    if raw_url.is_empty() {
        return None;
    }
    let thumb = to_proxy_img(raw_url);
    // 原图：把 ranking 给的 `/c/480x960/img-master/...master1200.jpg` 换成原图路径。
    // ranking 的 url 带 `/c/480x960` 缩放段，原图要去掉该段并把 `_master1200` → 无后缀。
    let original = raw_url
        .replace("/c/480x960/img-master/", "/img-original/")
        .replace("_master1200", "");
    let full = to_proxy_img(&original);

    let tags: Vec<String> = c
        .get("tags")
        .and_then(|t| t.as_array())
        .map(|a| a.iter().filter_map(|x| x.as_str().map(str::to_string)).collect())
        .unwrap_or_default();

    let pages = c
        .get("illust_page_count")
        .and_then(|v| {
            v.as_i64()
                .or_else(|| v.as_str().and_then(|s| s.parse::<i64>().ok()))
        })
        .unwrap_or(1);

    Some(json!({
        "id": id,
        "title": c.get("title").and_then(|v| v.as_str()).unwrap_or(""),
        "user": c.get("user_name").and_then(|v| v.as_str()).unwrap_or(""),
        "userId": c.get("user_id").and_then(|v| v.as_str()).unwrap_or(""),
        "w": c.get("width").and_then(|v| v.as_i64()).unwrap_or(0),
        "h": c.get("height").and_then(|v| v.as_i64()).unwrap_or(0),
        "thumb": thumb,
        "full": full,
        "tags": tags,
        "pages": pages,
        "rank": c.get("rank").and_then(|v| v.as_i64()).unwrap_or(0),
        "views": c.get("view_count").and_then(|v| v.as_i64()).unwrap_or(0),
        "type": c.get("illust_type").and_then(|v| v.as_str()).unwrap_or("0"),
    }))
}

/// 排行分区 → pixiv 的 `mode` 参数。
///
/// 实测全部可用：daily/weekly/monthly/rookie/original/male/female（各 50 条/页）。
/// 映射到我们画廊的四个分区：
///   - 综合 → daily（日榜，最稳定）
///   - 插画 → original（原创作品，偏插画）
///   - COSPLAY → 不支持（pixiv 排行没有 cosplay 维度）→ 返回 daily 但前端会标注
fn mode_for_section(section: &str) -> &'static str {
    match section {
        "illust" => "original",
        "cosplay" => "daily", // pixiv 无 cosplay 榜
        _ => "daily",
    }
}

/// Pixiv 排行（无需登录）。
///
/// `page` 从 1 开始（pixiv 的 `p` 参数语义）。
/// `tag` 可选：pixiv 的 ranking.php 支持 `&tag=` 过滤（实测可用）。
#[tauri::command]
pub async fn pixiv_ranking(
    state: tauri::State<'_, crate::AppState>,
    page: Option<u32>,
    section: Option<String>,
    tag: Option<String>,
) -> Result<Value, String> {
    let proxy = state.config.read().await.pixiv_proxy.clone();
    let p = page.unwrap_or(1).max(1);
    let sec = section.unwrap_or_default();
    let mode = mode_for_section(&sec);
    let mut url = format!("{WEB_BASE}/ranking.php?mode={mode}&format=json&p={p}");
    if let Some(t) = tag.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        url.push_str("&tag=");
        url.push_str(&crate::gallery::urlencode_public(t));
    }

    let v = get_json(&url, Some(proxy.as_str())).await?;
    let items: Vec<Value> = v
        .get("contents")
        .and_then(|c| c.as_array())
        .map(|a| a.iter().filter_map(map_ranking_item).collect())
        .unwrap_or_default();
    let total = v.get("rank_total").and_then(|x| x.as_i64()).unwrap_or(0);
    let has_more = !items.is_empty() && (total == 0 || (p as i64) * 50 < total);

    Ok(json!({
        "items": items,
        "page": p,
        "hasMore": has_more,
        "total": total,
        "date": v.get("date").and_then(|x| x.as_str()).unwrap_or(""),
        "mode": mode,
        // pixiv 排行没有 cosplay 维度，如实标注（前端据此提示，不假装有）
        "cosplayUnsupported": sec == "cosplay",
    }))
}

/// Pixiv 搜索（无需登录）。
///
/// 实测 `ajax/search/illustrations/<kw>` 直连可用（77KB）。关键词要 URL 编码。
/// 返回体里 `body.illustManga.data[]` 是条目列表。
#[tauri::command]
pub async fn pixiv_search(
    state: tauri::State<'_, crate::AppState>,
    keyword: String,
    page: Option<u32>,
) -> Result<Value, String> {
    let proxy = state.config.read().await.pixiv_proxy.clone();
    let kw = keyword.trim();
    if kw.is_empty() {
        return Ok(json!({ "items": [], "page": 1, "hasMore": false }));
    }
    let p = page.unwrap_or(1).max(1);
    let enc = crate::gallery::urlencode_public(kw);
    // [lc-2356 实测坑] 参数不能贪多：
    //   带 `csw=0&s_mode=s_tag_full&type=all` → **HTTP 400**（pixiv 改了参数校验）。
    //   只保留 `word` 与 `p` → 200 + 60 条。
    // [lc-2356 实测坑 2] 数据路径是 `body.illust.data`，**不是** `body.illustManga.data`
    //   （`illustManga` 是 app-api 那边的键名，网页 ajax 用的是 `illust`）。
    let url = format!("{WEB_BASE}/ajax/search/illustrations/{enc}?word={enc}&p={p}");
    let v = get_json(&url, Some(proxy.as_str())).await?;
    let data = v
        .pointer("/body/illust/data")
        .and_then(|d| d.as_array())
        .cloned()
        .unwrap_or_default();
    let items: Vec<Value> = data
        .iter()
        .filter_map(|c| {
            let id = c.get("id").and_then(|v| v.as_str())?.parse::<i64>().ok()?;
            let thumb = c.get("url").and_then(|v| v.as_str()).unwrap_or("");
            if thumb.is_empty() {
                return None;
            }
            let full = thumb
                .replace("/c/250x250_80_a2/img-master/", "/img-original/")
                .replace("/c/540x540_70/img-master/", "/img-original/")
                .replace("_square1200", "")
                .replace("_master1200", "");
            Some(json!({
                "id": id,
                "title": c.get("title").and_then(|v| v.as_str()).unwrap_or(""),
                "user": c.get("userName").and_then(|v| v.as_str()).unwrap_or(""),
                "w": c.get("width").and_then(|v| v.as_i64()).unwrap_or(0),
                "h": c.get("height").and_then(|v| v.as_i64()).unwrap_or(0),
                "thumb": to_proxy_img(thumb),
                "full": to_proxy_img(&full),
                "tags": c.get("tags").and_then(|t| t.as_array())
                    .map(|a| a.iter().filter_map(|x| x.as_str().map(str::to_string)).collect::<Vec<_>>())
                    .unwrap_or_default(),
                "pages": c.get("pageCount").and_then(|v| v.as_i64()).unwrap_or(1),
                "rank": 0,
                "views": c.get("bookmarkCount").and_then(|v| v.as_i64()).unwrap_or(0),
                "type": "0",
            }))
        })
        .collect();
    // 搜索响应没有可靠的 total（`body.illust.total` 不总是存在）→ 用「本页是否满 60」判断
    let total = v
        .pointer("/body/illust/total")
        .and_then(|x| x.as_i64())
        .unwrap_or(0);
    Ok(json!({
        "items": items,
        "page": p,
        "hasMore": !items.is_empty() && (total == 0 || (p as i64) * 60 < total),
        "total": total,
    }))
}

/// 作品详情（无需登录）—— 含多图 URL 列表，供「图集浏览」用。
///
/// `pageCount` 张图各自把 `urls.original` 的 `_p0` 换成 `_pN`。
#[tauri::command]
pub async fn pixiv_detail(
    state: tauri::State<'_, crate::AppState>,
    id: i64,
) -> Result<Value, String> {
    let proxy = state.config.read().await.pixiv_proxy.clone();
    if id <= 0 {
        return Err("作品 id 非法".into());
    }
    let url = format!("{WEB_BASE}/ajax/illust/{id}");
    let v = get_json(&url, Some(proxy.as_str())).await?;
    let b = v.get("body").ok_or("Pixiv 详情响应缺少 body")?;
    let pages = b.get("pageCount").and_then(|x| x.as_i64()).unwrap_or(1).max(1);
    let orig = b
        .pointer("/urls/original")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .to_string();
    if orig.is_empty() {
        return Err("Pixiv 详情未返回原图地址（可能已删除或受限）".into());
    }
    // 生成每张图的 URL：`..._p0.jpg` → `_p{0..pages-1}.jpg`
    let all: Vec<String> = (0..pages)
        .map(|i| {
            let u = if pages == 1 {
                orig.clone()
            } else {
                orig.replace("_p0.", &format!("_p{i}."))
            };
            to_proxy_img(&u)
        })
        .collect();
    let tags: Vec<Value> = b
        .pointer("/tags/tags")
        .and_then(|t| t.as_array())
        .map(|a| {
            a.iter()
                .filter_map(|x| x.get("tag").and_then(|s| s.as_str()).map(|s| json!(s)))
                .collect()
        })
        .unwrap_or_default();
    Ok(json!({
        "id": id,
        "title": b.get("illustTitle").and_then(|x| x.as_str()).unwrap_or(""),
        "user": b.get("userName").and_then(|x| x.as_str()).unwrap_or(""),
        "userId": b.get("userId").and_then(|x| x.as_str()).unwrap_or(""),
        "w": b.get("width").and_then(|x| x.as_i64()).unwrap_or(0),
        "h": b.get("height").and_then(|x| x.as_i64()).unwrap_or(0),
        "pages": pages,
        "images": all,
        "tags": tags,
        "type": b.get("illustType").and_then(|x| x.as_i64()).unwrap_or(0),
        "createDate": b.get("createDate").and_then(|x| x.as_str()).unwrap_or(""),
        "views": b.get("viewCount").and_then(|x| x.as_i64()).unwrap_or(0),
        "bookmarks": b.get("bookmarkCount").and_then(|x| x.as_i64()).unwrap_or(0),
        "likes": b.get("likeCount").and_then(|x| x.as_i64()).unwrap_or(0),
    }))
}

/// [进阶] Pixiv 登录态：**每用户自带 cookie**，绝不内置共享。
///
/// 实测（2026-11-25，用真实登录态在浏览器里验证）：
///   · 匿名 → `follow_latest/illust` **400**
///   · 已登录 → 同接口 **200 + 127KB**
/// 所以登录态确实解锁能力，但**不是画廊必需的**（排行/搜索/详情匿名即可）。
#[tauri::command]
pub async fn pixiv_auth_status(state: tauri::State<'_, crate::AppState>) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let has = !cfg.pixiv_cookie.trim().is_empty();
    // [lc-2364] 顺带回「有没有配代理」——前端据此决定**要不要真的发那个请求**。
    // 本机实测（2026-11-25）：www.pixiv.net 的 TCP 443 在 TLS 握手被 RST、
    // QUIC 也 ERR_QUIC_PROTOCOL_ERROR（Chrome 验证），除代理外无通路。
    // 没配代理时直接发请求只会得到一个必然失败的报错，不如在 UI 层拦住。
    let proxy_configured = !cfg.pixiv_proxy.trim().is_empty()
        || ["HTTPS_PROXY", "https_proxy", "ALL_PROXY", "all_proxy"]
            .iter()
            .any(|k| std::env::var(k).map(|v| !v.trim().is_empty()).unwrap_or(false));
    Ok(json!({
        "configured": has,
        "proxyConfigured": proxy_configured,
        // **只回 boolean，绝不回显 cookie 本身**（连长度都不给，避免侧信道）
        "hint": if has {
            "已配置 Pixiv 登录凭据"
        } else {
            "未配置。排行/搜索/详情无需登录即可用；关注新作需要你自己的 Pixiv cookie，本应用不内置任何账号。"
        }
    }))
}

/// [进阶] 关注的新作（**需要登录态**；匿名实测 400）。
///
/// 只在配置了 `pixiv_cookie` 时可用；否则如实报错并提示怎么配，
/// 不静默返回空列表（空列表会让用户以为「我关注的没人更新」）。
#[tauri::command]
pub async fn pixiv_following(
    state: tauri::State<'_, crate::AppState>,
    page: Option<u32>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let cookie = cfg.pixiv_cookie.trim().to_string();
    let proxy = cfg.pixiv_proxy.clone();
    if cookie.is_empty() {
        return Err("关注新作需要登录。请在设置 → 图库 → Pixiv 登录 里粘贴你的 Pixiv Cookie。".into());
    }
    let p = page.unwrap_or(1).max(1);
    let url = format!("{WEB_BASE}/ajax/follow_latest/illust?mode=all&p={p}&lang=zh");
    let v = get_json_with_cookie(&url, Some(&cookie), Some(proxy.as_str())).await?;
    // 实测结构：body.thumbnails.illust[]（不是 body.illust.data）
    let thumbs = v
        .pointer("/body/thumbnails/illust")
        .and_then(|d| d.as_array())
        .cloned()
        .unwrap_or_default();
    let items: Vec<Value> = thumbs
        .iter()
        .filter_map(|c| {
            let id = c.get("id").and_then(|v| v.as_str())?.parse::<i64>().ok()?;
            let thumb = c.get("url").and_then(|v| v.as_str()).unwrap_or("");
            if thumb.is_empty() {
                return None;
            }
            let full = thumb
                .replace("/c/250x250_80_a2/img-master/", "/img-original/")
                .replace("/c/540x540_70/img-master/", "/img-original/")
                .replace("_square1200", "")
                .replace("_master1200", "");
            Some(json!({
                "id": id,
                "title": c.get("title").and_then(|v| v.as_str()).unwrap_or(""),
                "user": c.get("userName").and_then(|v| v.as_str()).unwrap_or(""),
                "w": c.get("width").and_then(|v| v.as_i64()).unwrap_or(0),
                "h": c.get("height").and_then(|v| v.as_i64()).unwrap_or(0),
                "thumb": to_proxy_img(thumb),
                "full": to_proxy_img(&full),
                "tags": c.get("tags").and_then(|t| t.as_array())
                    .map(|a| a.iter().filter_map(|x| x.as_str().map(str::to_string)).collect::<Vec<_>>())
                    .unwrap_or_default(),
                "pages": c.get("pageCount").and_then(|v| v.as_i64()).unwrap_or(1),
                "rank": 0,
                "views": c.get("bookmarkCount").and_then(|v| v.as_i64()).unwrap_or(0),
                "type": "0",
            }))
        })
        .collect();
    Ok(json!({
        "items": items,
        "page": p,
        "hasMore": !items.is_empty(),
    }))
}

/// [lc-2358] 一键登录：开一个应用内窗口让用户登录 pixiv，登录成功后
/// **自动从 webview 的 cookie jar 取 `PHPSESSID` 写进 config**。
///
/// ## 为什么这么做（对齐原项目做法）
///
/// Pixiv-Shaft 的主推登录方式是「粘贴 refresh_token」（`FragmentLogin.startRefreshTokenLogin`），
/// 它也实现了 OAuth PKCE（`PixivLogin.startLoginUrl` + `handleCallback`）但没作为默认路径 ——
/// 因为 PKCE 要注册 redirect URI、回调要 intent-filter，对普通用户门槛高。
///
/// 我们的场景更简单：**只要 cookie 就够**（用于 `follow_latest` 这类网页 ajax）。
/// 所以直接复用项目已有的 webview cookie 读取能力（`webrs.rs:3339` 的 `cookies_for_url`）：
/// 用户点「登录」→ 弹窗打开 pixiv → 用户正常登录 → 关闭窗口时自动取 cookie 落盘。
/// **用户始终不知道 cookie 长什么样，也不需要复制任何东西。**
///
/// ## 隐私
///
/// 取到的 cookie 只落本机 `config.json`，**不回显给前端**（`pixiv_auth_status` 只回 boolean）。
#[tauri::command]
pub async fn pixiv_login_window(
    app: tauri::AppHandle,
    state: tauri::State<'_, crate::AppState>,
) -> Result<Value, String> {
    let _ = &state; // 只在 task 内部经 AppHandle 取，不在此持有借用
    use tauri::{Manager, WebviewUrl, WebviewWindowBuilder};

    const LABEL: &str = "pixiv-login";
    // 复残留窗（上次没关）：先销毁，避免复用旧会话
    if let Some(w) = app.get_webview_window(LABEL) {
        let _ = w.destroy();
    }

    let mut b = WebviewWindowBuilder::new(
        &app,
        LABEL,
        WebviewUrl::External(
            "https://accounts.pixiv.net/login"
                .parse()
                .map_err(|e| format!("登录地址非法: {e}"))?,
        ),
    )
    .title("登录 Pixiv（登录后关闭此窗口即可）")
    .inner_size(920.0, 760.0)
    .on_navigation(|u| {
        // 只放行 pixiv 域（避免用户在窗口里跳到站外钓鱼页）
        matches!(u.host_str(), Some(h) if h.ends_with("pixiv.net") || h.ends_with("pximg.net"))
    });

    // 窗口关闭时取 cookie（用户登录完自己关窗 —— 这是最自然的「完成」信号）
    let close_app = app.clone();
    b = b.on_page_load(move |_w, _p| {
        // 不用 on_page_load 取（那时可能还没登录完）；这里只做占位，
        // 真正的提取在下面的轮询里。
        let _ = &close_app;
    });

    let _window = b.build().map_err(|e| format!("打开登录窗口失败: {e}"))?;

    // 轮询等待用户登录完成：每 1.5s 检查一次 cookie 里有没有 PHPSESSID。
    // 最多等 5 分钟（够慢的人登录），期间窗口被用户关掉就提前退出。
    let poll_app = app.clone();
    // 不能把 `state.config` 的引用搬进 spawn（State 的借用不跨 task）。
    // 改在 task 内部用 AppHandle 重新取 State —— 同一个 managed 对象，同一把锁。
    tokio::spawn(async move {
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(300);
        loop {
            tokio::time::sleep(std::time::Duration::from_millis(1500)).await;
            if std::time::Instant::now() > deadline {
                break;
            }
            // 窗口被关了就退出（用户可能放弃了）
            let Some(w) = poll_app.get_webview_window(LABEL) else {
                return;
            };
            let url = "https://www.pixiv.net/";
            let Ok(u) = url.parse::<tauri::Url>() else {
                return;
            };
            let Ok(cs) = w.cookies_for_url(u) else {
                continue;
            };
            // 找 PHPSESSID（pixiv 的会话主键）
            let mut parts: Vec<String> = Vec::new();
            let mut hit = false;
            for c in cs {
                let name = c.name().to_string();
                let val = c.value().to_string();
                if name == "PHPSESSID" && !val.is_empty() {
                    hit = true;
                }
                parts.push(format!("{name}={val}"));
            }
            if !hit || parts.is_empty() {
                continue;
            }
            // 拼成标准 Cookie 串（服务端只认这个形状）
            let cookie = parts.join("; ");
            // 落盘（不回显）：锁内只改字段 + 取快照，锁外 await save
            //（save 是 async，持锁 await 会阻塞其它读 config 的地方）
            let snapshot = {
                use tauri::Manager;
                let st = poll_app.state::<crate::AppState>();
                let mut cfg = st.config.write().await;
                cfg.pixiv_cookie = cookie;
                cfg.clone()
            };
            if let Err(e) = crate::config::save(&poll_app, &snapshot).await {
                crate::libmpv::trace(&format!("[pixiv] 登录 cookie 落盘失败: {e}"));
            }
            crate::libmpv::trace("[pixiv] 登录成功，cookie 已保存（不回显）");
            if let Some(w) = poll_app.get_webview_window(LABEL) {
                let _ = w.close();
            }
            return;
        }
    });

    Ok(json!({ "ok": true, "hint": "已打开登录窗口，登录成功会自动保存并关闭" }))
}

/// [lc-2362] 测试 Pixiv 连通性（用指定的代理，或已保存的代理）。
///
/// 为什么要有这个命令：用户填完代理不知道有没有生效，切到画廊看列表才知道 ——
/// 中间还要等一次加载。这里直接打一次最轻的请求（ranking 第一页）返回结果，
/// 面板上立刻能看到「通/不通 + 原因」。
///
/// `proxy_override` 让用户在**保存前**先测（面板输入框的当前值），
/// 不传则用 config 里已保存的。
#[tauri::command]
pub async fn pixiv_test(
    state: tauri::State<'_, crate::AppState>,
    proxy_override: Option<String>,
) -> Result<Value, String> {
    let cfg = state.config.read().await.clone();
    let proxy = proxy_override
        .map(|v| v.trim().to_string())
        .filter(|v| !v.is_empty())
        .unwrap_or_else(|| cfg.pixiv_proxy.clone());

    let url = format!("{WEB_BASE}/ranking.php?mode=daily&format=json&p=1");
    let started = std::time::Instant::now();
    match get_json(&url, Some(proxy.as_str())).await {
        Ok(v) => {
            let n = v
                .get("contents")
                .and_then(|c| c.as_array())
                .map(|a| a.len())
                .unwrap_or(0);
            Ok(json!({
                "ok": true,
                "ms": started.elapsed().as_millis(),
                "items": n,
                "via": if proxy.is_empty() { "直连" } else { "代理" },
                // 代理地址脱敏后回显，让用户确认用的是哪个
                "proxy": if proxy.is_empty() { String::new() } else { mask_proxy(&proxy) },
            }))
        }
        Err(e) => Ok(json!({
            "ok": false,
            "ms": started.elapsed().as_millis(),
            "error": e,
            "via": if proxy.is_empty() { "直连" } else { "代理" },
            "proxy": if proxy.is_empty() { String::new() } else { mask_proxy(&proxy) },
        })),
    }
}

/// [lc-2358] 清除已保存的 Pixiv 登录凭据。
#[tauri::command]
pub async fn pixiv_logout(state: tauri::State<'_, crate::AppState>) -> Result<Value, String> {
    {
        let mut cfg = state.config.write().await;
        cfg.pixiv_cookie.clear();
        // 注意：这里拿不到 AppHandle（State 里没有），所以只清内存；
        // 前端调用后应随即触发一次 save_config（设置面板的 onSettings 路径会写盘）。
    }
    Ok(json!({ "ok": true }))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn to_mirror_only_rewrites_i_pximg() {
        // i.pximg.net 会被改写
        assert_eq!(
            to_mirror("https://i.pximg.net/img-original/img/x_p0.jpg", "i.pixiv.re"),
            "https://i.pixiv.re/img-original/img/x_p0.jpg"
        );
        // s.pximg.net 绝不改写（那些镜像不服务该子域，实测 NXDOMAIN）
        assert_eq!(
            to_mirror("https://s.pximg.net/common/x.gif", "i.pixiv.re"),
            "https://s.pximg.net/common/x.gif"
        );
        // 其它域名原样
        assert_eq!(
            to_mirror("https://www.pixiv.net/x", "i.pixiv.re"),
            "https://www.pixiv.net/x"
        );
        assert_eq!(
            to_proxy_img("https://i.pximg.net/img-original/img/x_p0.jpg"),
            "/__px/img-original/img/x_p0.jpg"
        );
        // 无密钥时跳过自建镜像，只直连官网
        assert_eq!(
            api_candidates_with_secret("https://www.pixiv.net/ranking.php", false),
            vec!["https://www.pixiv.net/ranking.php"]
        );
        let with_sec = api_candidates_with_secret("https://www.pixiv.net/ranking.php", true);
        assert_eq!(with_sec.len(), 2);
        assert!(with_sec[0].starts_with("https://pixiv.690075.xyz/pixiv-api/"));
    }

    #[test]
    fn map_ranking_item_extracts_pages_as_int() {
        // illust_page_count 在 JSON 里是**字符串**（实测 "2"），必须能转数字
        let c = json!({
            "illust_id": 152338894,
            "title": "🌸",
            "user_name": "作者",
            "url": "https://i.pximg.net/c/480x960/img-master/img/2026/11/22/02/28/17/152338894_p0_master1200.jpg",
            "width": 974, "height": 1380,
            "illust_page_count": "2",
            "tags": ["オリジナル"],
            "rank": 1, "view_count": 21967, "illust_type": "0"
        });
        let m = map_ranking_item(&c).unwrap();
        assert_eq!(m["pages"], 2);
        assert_eq!(m["id"], 152338894);
        // 原图路径：去掉缩放段 + 去掉 _master1200
        let full = m["full"].as_str().unwrap();
        assert!(full.contains("/img-original/"), "实际: {full}");
        assert!(!full.contains("_master1200"), "实际: {full}");
        assert!(!full.contains("/c/480x960"), "实际: {full}");
    }

    #[test]
    fn map_ranking_item_rejects_entry_without_url() {
        let c = json!({ "illust_id": 1, "url": "" });
        assert!(map_ranking_item(&c).is_none());
    }

    #[test]
    fn mode_for_section_maps_known_sections() {
        assert_eq!(mode_for_section("illust"), "original");
        assert_eq!(mode_for_section("cosplay"), "daily"); // pixiv 无 cosplay 榜
        assert_eq!(mode_for_section("all"), "daily");
        assert_eq!(mode_for_section(""), "daily");
    }
}
