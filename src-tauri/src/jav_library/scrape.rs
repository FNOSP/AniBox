//! JAV 多站点刮削引擎（JavBus / r18.dev / jav321 / mgstage / heyzo / FC2）、镜像代理与封面落盘。

use serde_json::Value;
use std::path::PathBuf;
use tauri::AppHandle;
use super::detect::*;
use super::store::*;

// ───────────────────────── 刮削引擎 ─────────────────────────

/// 引擎产出的元数据（对齐 scraper/meta.py 的 Meta 字段子集）
#[derive(Default, Debug)]
pub(super) struct Meta {
    pub(super) title: String,
    pub(super) actors: Vec<String>,
    pub(super) tags: Vec<String>,
    pub(super) release_date: String,
    pub(super) studio: String,
    pub(super) series: String,
    pub(super) summary: String,
    pub(super) runtime: u32,
    pub(super) director: String,
    pub(super) cover_url: String,
}

// ───────────────────────── 镜像轨（与 bgm/tmdb 镜像同一套准入签名） ─────────────────────────
// r18.dev / jav321 / mgstage / heyzo / FC2 国内直连全挂（DNS 污染 + 阻断），
// JAVCloudHub 原方案靠用户自己的梯子；这里由 jav.690075.xyz（Cloudflare Worker）代拉 ——
// 与 bgm.690075.xyz 治 lain.bgm.tv DNS 污染同一思路。签名协议逐字符对齐 mirror_sign.rs，
// 密钥复用 FNTV_BGM_SECRET（App 注入链路已有，不新增一条；轮换时两个 worker 一起换）。
pub(super) const MIRROR_BASES: &[&str] = &[
    "https://javmirror.690075.xyz",
    "https://fntv-jav-mirror2.122983191.workers.dev",
];

/// 站点 id → 直连上游（镜像不可用且没配密钥时的兜底，需要用户自己的代理）
pub(super) const SITE_BASES: &[(&str, &str)] = &[
    ("javbus", "https://www.javbus.com"),
    ("r18", "https://r18.dev"),
    ("j321", "https://www.jav321.com"),
    ("mgs", "https://www.mgstage.com"),
    ("heyzo", "https://www.heyzo.com"),
    ("fc2", "https://adult.contents.fc2.com"),
];

pub(super) fn site_base(site: &str) -> &'static str {
    SITE_BASES.iter().find(|(k, _)| *k == site).map(|(_, v)| *v).unwrap_or("")
}

pub(super) fn mirror_secret() -> Option<String> {
    crate::mirror_sign::resolve_secret("FNTV_BGM_SECRET", option_env!("FNTV_BGM_SECRET"))
}

/// 组装一个请求（method/body/业务头；签名头由 apply_auth 在镜像轨上补）
pub(super) fn build_req(
    cli: &reqwest::Client,
    url: &str,
    method: &str,
    body: Option<&(&'static str, String)>,
    headers: &[(&str, &str)],
) -> reqwest::RequestBuilder {
    let rb = match method {
        "POST" => cli.post(url),
        "PUT" => cli.put(url),
        _ => cli.get(url),
    };
    let rb = if let Some((ct, b)) = body {
        rb.header("content-type", *ct).body(b.clone())
    } else {
        rb
    };
    let mut rb = rb;
    for (k, v) in headers {
        rb = rb.header(*k, *v);
    }
    rb
}

/// r18dev base 覆盖时的直连发送（镜像轨只认内置上游，覆盖域直连）
pub(super) async fn send_site_with(
    ctx: &Ctx,
    base: String,
    site: &str,
    method: &str,
    path_and_query: &str,
    body: Option<(&'static str, String)>,
    headers: &[(&str, &str)],
) -> Result<reqwest::Response, String> {
    let url = format!("{base}{path_and_query}");
    let rb = build_req(&ctx.client, &url, method, body.as_ref(), headers);
    rb.send().await.map_err(|e| format!("{site} 请求失败: {e}"))
}

/// 站点请求统一入口：有密钥 → 逐镜像端点（边缘代拉，国内直连）；全挂 → 直连上游。
/// 镜像会把上游状态码原样透传，引擎里的 404/403 分支逻辑不变。
pub(super) async fn send_site(
    ctx: &Ctx,
    site: &str,
    method: &str,
    path_and_query: &str,
    body: Option<(&'static str, String)>,
    headers: &[(&str, &str)],
) -> Result<reqwest::Response, String> {
    let cli = &ctx.client;
    // 用户给这个站填了自定义地址：跳过镜像，直连他的域（填自定义域多半就是为了直连可达）
    let override_base = ctx
        .settings
        .scrape
        .sites
        .iter()
        .find(|s| s.id == site)
        .map(|s| s.base.trim().trim_end_matches('/').to_string())
        .filter(|b| !b.is_empty());
    if let Some(base) = override_base {
        let url = format!("{base}{path_and_query}");
        let rb = build_req(&cli, &url, method, body.as_ref(), headers);
        return rb
            .send()
            .await
            .map_err(|e| format!("{site} 自定义地址直连失败: {e}"));
    }
    let mut blocked: Option<reqwest::Response> = None;
    if let Some(sec) = mirror_secret() {
        for base in MIRROR_BASES {
            let url = format!("{base}/{site}{path_and_query}");
            let pwq = format!("/{site}{path_and_query}");
            let bt = body.as_ref().map(|(_, b)| b.clone()).unwrap_or_default();
            let rb = build_req(&cli, &url, method, body.as_ref(), headers);
            let rb = crate::mirror_sign::apply_auth(rb, &sec, method, &pwq, &bt);
            match rb.send().await {
                // 站点 WAF 挡机房 IP（实测 mgstage/heyzo 403）：先记下，直连有代理时能救回
                Ok(r) if is_blocked_status(r.status().as_u16()) => {
                    if blocked.is_none() {
                        blocked = Some(r);
                    }
                }
                Ok(r) => return Ok(r),
                Err(_) => continue,
            }
        }
    }
    // 直连兜底：镜像不可达，或镜像被站点 WAF 挡且用户自己有代理
    let url = format!("{}{path_and_query}", site_base(site));
    let rb = build_req(&cli, &url, method, body.as_ref(), headers);
    match rb.send().await {
        Ok(r) => return Ok(r),
        Err(e) if blocked.is_none() => {
            return Err(format!("{site} 直连失败（该站点在国内需要代理，或等镜像端点可用）: {e}"))
        }
        Err(_) => {}
    }
    Ok(blocked.expect("blocked response"))
}

/// 封面 URL 能否走镜像的 /img/ 轨（host 在白名单内）
pub(super) fn img_mirror_path(url: &str) -> Option<String> {
    let rest = url
        .strip_prefix("https://")
        .or_else(|| url.strip_prefix("http://"))?;
    let (host, path) = rest.split_once('/')?;
    const IMG_HOSTS: &[&str] = &[
        "pics.dmm.co.jp", "p.dmm.co.jp", "c-pics.cdn-jav321.com", "www.mgstage.com",
        "www.heyzo.com", "r18.dev", "adult.contents.fc2.com", "www.jav321.com",
        "www.javbus.com", "pics.javbus.com", "www.javpic.com", "pics.javbus.info",
    ];
    if !IMG_HOSTS.contains(&host) {
        return None;
    }
    Some(format!("/img/{host}/{path}"))
}

/// 一次刮削会话的上下文：客户端按**设置**现建（改代理/UA/超时立即生效），站点表随行
pub struct Ctx {
    pub client: reqwest::Client,
    pub settings: crate::jav_settings::JavSettings,
}

impl Ctx {
    pub fn new(settings: crate::jav_settings::JavSettings) -> Self {
        let n = &settings.network;
        // 代理优先级（借鉴 JAVCloudHub netproxy）：手填 > 环境变量 > Windows 注册表系统代理
        //（Clash/v2rayN 开「系统代理」写的是 WinINET 注册表，不会给本进程塞环境变量）
        let proxy: Option<String> = if !n.proxy.trim().is_empty() {
            Some(normalize_proxy_input(&n.proxy))
        } else if n.trust_env {
            effective_proxy()
        } else {
            None
        };
        let mut b = reqwest::Client::builder()
            .user_agent(if n.user_agent.trim().is_empty() {
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
            } else {
                n.user_agent.trim()
            })
            .connect_timeout(std::time::Duration::from_secs(8))
            .timeout(std::time::Duration::from_secs(n.timeout_seconds.clamp(5, 120) as u64))
            .redirect(reqwest::redirect::Policy::limited(5));
        if let Some(p) = proxy {
            if let Ok(px) = reqwest::Proxy::all(&p) {
                b = b.proxy(px);
            }
        }
        Self {
            client: b.build().unwrap_or_else(|_| reqwest::Client::new()),
            settings,
        }
    }
}

/// 用户随手填的代理地址补协议头（127.0.0.1:10808 → http://…；本机默认 http，公网默认 https）
pub(super) fn normalize_proxy_input(raw: &str) -> String {
    let r = raw.trim();
    if r.contains("://") {
        return r.to_string();
    }
    let host = r.split('/').next().unwrap_or(r);
    if host.starts_with("127.") || host.starts_with("localhost") || host.starts_with("[") {
        format!("http://{r}")
    } else {
        format!("https://{r}")
    }
}

/// 环境变量 > Windows 系统代理（注册表 Internet Settings）
pub(super) fn effective_proxy() -> Option<String> {
    for k in ["HTTPS_PROXY", "https_proxy", "HTTP_PROXY", "http_proxy"] {
        if let Ok(v) = std::env::var(k) {
            let v = v.trim().to_string();
            if !v.is_empty() {
                return Some(v);
            }
        }
    }
    system_proxy()
}

#[cfg(windows)]
pub(super) fn system_proxy() -> Option<String> {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::System::Registry::{RegGetValueW, HKEY_CURRENT_USER, RRF_RT_REG_DWORD, RRF_RT_REG_SZ};

    fn w(s: &str) -> Vec<u16> {
        std::ffi::OsStr::new(s).encode_wide().chain(std::iter::once(0)).collect()
    }
    unsafe {
        let sub = w("Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings");
        let name = w("ProxyEnable");
        let mut enable: u32 = 0;
        let mut sz = 4u32;
        if RegGetValueW(HKEY_CURRENT_USER, sub.as_ptr(), name.as_ptr(), RRF_RT_REG_DWORD, std::ptr::null_mut(), &mut enable as *mut u32 as _, &mut sz) != 0 || enable == 0 {
            return None;
        }
        let name = w("ProxyServer");
        let mut buf = [0u16; 512];
        let mut sz = (buf.len() * 2) as u32;
        if RegGetValueW(HKEY_CURRENT_USER, sub.as_ptr(), name.as_ptr(), RRF_RT_REG_SZ, std::ptr::null_mut(), buf.as_mut_ptr() as _, &mut sz) != 0 {
            return None;
        }
        let raw = String::from_utf16_lossy(&buf[..((sz / 2) as usize)]).trim().to_string();
        if raw.is_empty() {
            return None;
        }
        // 形态一："127.0.0.1:7890"；形态二："http=…;https=…"（优先 https）
        let picked = if raw.contains('=') {
            raw.split(';')
                .filter_map(|kv| kv.split_once('='))
                .find(|(k, _)| k.eq_ignore_ascii_case("https"))
                .or_else(|| raw.split(';').filter_map(|kv| kv.split_once('=')).next())
                .map(|(_, v)| v.to_string())?
        } else {
            raw
        };
        if picked.is_empty() {
            return None;
        }
        if picked.contains("://") {
            Some(picked)
        } else {
            Some(format!("http://{picked}"))
        }
    }
}

#[cfg(not(windows))]
pub(super) fn system_proxy() -> Option<String> {
    None
}

pub(super) fn is_blocked_status(st: u16) -> bool {
    matches!(st, 403 | 429 | 501 | 503)
}

/// `//cdn...` → `https://cdn...`
pub(super) fn abs_url(u: &str) -> String {
    let u = u.trim();
    if u.starts_with("//") {
        format!("https:{u}")
    } else {
        u.to_string()
    }
}

pub(super) fn strip_tags(s: &str) -> String {
    let r = res();
    let no_a = r.anchor_a.replace_all(s, "$1");
    let plain = r.tags_a.replace_all(&no_a, "");
    let plain = plain.replace("</a>", "").replace("</b>", "");
    html_unescape(&plain)
}

pub(super) fn html_unescape(s: &str) -> String {
    s.replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&nbsp;", " ")
}

pub(super) fn norm_date(s: &str) -> String {
    if let Some(c) = res().date_ymd.captures(s) {
        return format!("{}-{:02}-{:02}", &c[1], c[2].parse::<u32>().unwrap_or(0), c[3].parse::<u32>().unwrap_or(0));
    }
    String::new()
}

pub(super) fn split_people(s: &str) -> Vec<String> {
    s.split([',', '，', '、', '/', '|'])
        .map(|x| x.trim().to_string())
        .filter(|x| !x.is_empty())
        .collect()
}

pub(super) fn uniq_keep_order(v: Vec<String>) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for x in v {
        if !x.is_empty() && !out.iter().any(|y| y == &x) {
            out.push(x);
        }
    }
    out
}

// ---------- JavBus：标题中文（繁体）的一手源 —— JAVCloudHub 默认启用它，这就是
// 「原软件标题都是中文」的正主；r18dev/jav321 只有英文/日文。年龄门 over18，走镜像轨。
// 解析选择器照抄 JAVCloudHub scraper_javbus：a.bigImage img / .star-name a /
// span.genre label a / .row.movie .info（發行日期 正则、/studio//series/ 链接）。 ----------

/// 纯解析（可单测）：javbus 详情页 HTML → Meta
pub(super) fn parse_javbus_html(html: &str) -> Result<Meta, String> {
    let doc = scraper::Html::parse_document(html);
    let first_text = |sel: &str| -> Option<String> {
        let s = scraper::Selector::parse(sel).ok()?;
        doc.select(&s).next().map(|el| {
            el.text().collect::<String>().split_whitespace().collect::<Vec<_>>().join(" ")
        })
    };
    let all_texts = |sel: &str| -> Vec<String> {
        match scraper::Selector::parse(sel) {
            Ok(s) => doc
                .select(&s)
                .map(|el| el.text().collect::<String>().trim().to_string())
                .filter(|t| !t.is_empty())
                .collect(),
            Err(_) => Vec::new(),
        }
    };
    let first_href_in = |scope: &str, marker: &str| -> String {
        let full = format!("{scope} a[href*='{marker}']");
        let Ok(s) = scraper::Selector::parse(&full) else { return String::new() };
        doc.select(&s).next().map(|el| el.text().collect::<String>().trim().to_string()).unwrap_or_default()
    };
    let raw_title = first_text(".container h3").or_else(|| first_text("h3")).unwrap_or_default();
    // 年龄门/拦截页与「没收录」都当 not-found，让引擎链落到下一个站点
    if raw_title.is_empty() || raw_title.contains("404") || raw_title.contains("搜尋") || raw_title.contains("搜索") {
        return Err("JavBus 没有这个番号（或被年龄门/盾拦下）".into());
    }
    let title = raw_title
        .trim_end_matches(" - JavBus")
        .trim_end_matches(['-', '_', '·', ' '])
        .trim()
        .to_string();
    if title.is_empty() {
        return Err("JavBus 返回页解析不出标题".into());
    }
    let info: String = all_texts(".row.movie .info p").join(" ");
    let runtime = regex::Regex::new(r"(\d+)\s*分鐘")
        .ok()
        .and_then(|r| r.captures(&info))
        .and_then(|c| c[1].parse::<u32>().ok())
        .unwrap_or(0);
    let cover_url = {
        let sel = scraper::Selector::parse("a.bigImage img").ok();
        sel.and_then(|s| doc.select(&s).next())
            .and_then(|el| el.value().attr("src"))
            .map(|u| abs_url(u))
            .unwrap_or_default()
    };
    Ok(Meta {
        title,
        actors: uniq_keep_order(all_texts(".star-name a")),
        tags: uniq_keep_order(all_texts("span.genre label a, .genre-item a")),
        release_date: norm_date(&info),
        studio: first_href_in(".row.movie .info", "/studio/"),
        series: first_href_in(".row.movie .info", "/series/"),
        director: first_href_in(".row.movie .info", "/director/"),
        runtime,
        summary: String::new(),
        cover_url,
    })
}

pub(super) async fn eng_javbus(ctx: &Ctx, code: &str, base_override: &str) -> Result<Meta, String> {
    let base = if base_override.is_empty() { "https://www.javbus.com" } else { base_override };
    let resp = send_site(
        ctx,
        "javbus",
        "GET",
        &format!("/{code}"),
        None,
        &[
            ("Referer", &format!("{base}/")),
            ("Cookie", "over18=1"),
            ("Accept-Language", "zh-TW,zh;q=0.9"),
        ],
    )
    .await
    .map_err(|e| format!("JavBus 请求失败: {e}"))?;
    let st = resp.status().as_u16();
    if is_blocked_status(st) {
        return Err(format!("JavBus 返回了拦截页（HTTP {st}）"));
    }
    if st == 404 {
        return Err(format!("JavBus 上找不到「{code}」"));
    }
    if !resp.status().is_success() {
        return Err(format!("JavBus 返回 HTTP {st}"));
    }
    let html = resp.text().await.map_err(|e| format!("JavBus 读取失败: {e}"))?;
    parse_javbus_html(&html).map_err(|e| e)
}

/// [lc-1966] 标签兜底：jav321 详情页没有ジャンル行（实测 field_b 只命中
/// 出演者/メーカー/品番/配信開始日/お気に入り），主引擎刮完仍无标签时用
/// javbus 补（繁体标签 → jav_dict 词典可翻简中）。失败静默返回 None。
pub(super) async fn enrich_tags(ctx: &Ctx, code: &str, category: &str) -> Option<Vec<String>> {
    if category != CATEGORY_CENSORED && category != CATEGORY_UNCENSORED {
        return None;
    }
    let resp = send_site(
        ctx,
        "javbus",
        "GET",
        &format!("/{code}"),
        None,
        &[("Cookie", "over18=1"), ("Referer", "https://www.javbus.com/")],
    )
    .await
    .ok()?;
    if !resp.status().is_success() {
        return None;
    }
    let html = resp.text().await.ok()?;
    parse_javbus_html(&html).ok().map(|m| m.tags).filter(|t| !t.is_empty())
}

// ---------- r18.dev：公开 JSON，最稳的一手（无 Cookie、无年龄门） ----------

pub(super) async fn eng_r18dev(ctx: &Ctx, code: &str, base_override: &str) -> Result<Meta, String> {
    let host = if base_override.is_empty() { "https://r18.dev" } else { base_override };
    let get = |path: String| {
        let path = path.clone();
        let host = host.to_string();
        let ctx_ref = ctx;
        async move {
            let resp = send_site_with(ctx_ref, host, "r18", "GET", &path, None, &[("Accept", "application/json")])
                .await
                .map_err(|e| format!("R18.dev 请求失败: {e}"))?;
            let st = resp.status().as_u16();
            if st == 404 {
                return Err("notfound".to_string());
            }
            if !resp.status().is_success() {
                return Err(format!("R18.dev 返回 HTTP {st}"));
            }
            let v: Value = resp.json().await.map_err(|_| "R18.dev 返回的不是 JSON".to_string())?;
            Ok(unwrap_movie(v))
        }
    };
    // dvd_id 优先（SONE-116），404 退 combined（部分番号只按 content_id 收录）
    let item = match get(format!("/videos/vod/movies/detail/-/dvd_id={code}/json")).await {
        Ok(v) => v,
        Err(e) if e == "notfound" => get(format!("/videos/vod/movies/detail/-/combined={code}/json")).await?,
        Err(e) => return Err(e),
    };
    if !item.is_object() || item.as_object().map(|o| o.is_empty()).unwrap_or(false) {
        return Err(format!("R18.dev 上找不到「{code}」"));
    }
    let s = |k: &str| item.get(k).and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
    let mut title = s("title");
    if title.is_empty() {
        title = s("title_en");
    }
    if title.is_empty() {
        return Err("R18.dev 有返回但解析不出任何字段".into());
    }
    let names = |keys: &[&str], prefer_en: bool| -> Vec<String> {
        for k in keys {
            if let Some(arr) = item.get(*k).and_then(|x| x.as_array()) {
                let mut out = Vec::new();
                for el in arr {
                    let v = if let Some(sv) = el.as_str() {
                        sv.to_string()
                    } else if let Some(o) = el.as_object() {
                        let order: &[&str] = if prefer_en {
                            &["name_en", "name_ja", "name", "name_romaji", "name_kanji"]
                        } else {
                            &["name_ja", "name", "name_kanji", "name_romaji"]
                        };
                        order.iter().find_map(|f| o.get(*f).and_then(|x| x.as_str()).filter(|s| !s.trim().is_empty()).map(|s| s.trim().to_string())).unwrap_or_default()
                    } else {
                        String::new()
                    };
                    if !v.trim().is_empty() {
                        out.push(v.trim().to_string());
                    }
                }
                if !out.is_empty() {
                    return out;
                }
            }
        }
        Vec::new()
    };
    let actors = names(&["actresses", "actress", "actors"], false);
    // 标签优先日文名 —— jav_dict 词典键是日文标签，展示层翻译成简中
    let tags = names(&["categories", "genres"], false);
    let obj_name = |k: &str| -> String {
        match item.get(k) {
            Some(Value::String(s)) => s.trim().to_string(),
            Some(v) => v.get("name").and_then(|x| x.as_str()).unwrap_or("").trim().to_string(),
            None => String::new(),
        }
    };
    let cover_url = item
        .get("images")
        .and_then(|im| im.get("jacket_image"))
        .and_then(|j| ["large2", "large", "thumb"].iter().find_map(|k| j.get(*k).and_then(|x| x.as_str()).filter(|s| !s.is_empty())))
        .unwrap_or("")
        .to_string();
    let runtime = item
        .get("runtime_minutes")
        .or_else(|| item.get("runtime"))
        .and_then(|x| x.as_u64())
        .unwrap_or(0) as u32;
    let director = match item.get("director") {
        Some(Value::Array(a)) => a
            .iter()
            .filter_map(|x| if let Some(s) = x.as_str() { Some(s.to_string()) } else { x.get("name").and_then(|n| n.as_str()).map(|s| s.to_string()) })
            .collect::<Vec<_>>()
            .join(", "),
        Some(Value::String(s)) => s.clone(),
        _ => String::new(),
    };
    Ok(Meta {
        title,
        actors,
        tags,
        release_date: norm_date(&s("release_date")),
        studio: obj_name("maker"),
        series: obj_name("series"),
        summary: {
            let d = s("description");
            if d.is_empty() { s("summary") } else { d }
        },
        runtime,
        director,
        cover_url: abs_url(&cover_url),
    })
}

/// 返回体可能裸对象、也可能套 {"result": …} / {"data": …}，往下钻一层
pub(super) fn unwrap_movie(v: Value) -> Value {
    match &v {
        Value::Array(a) => a.first().cloned().unwrap_or(Value::Null),
        Value::Object(o) => {
            for k in ["result", "data"] {
                if let Some(inner) = o.get(k) {
                    if inner.is_object() || inner.is_array() {
                        return unwrap_movie(inner.clone());
                    }
                }
            }
            v
        }
        _ => v,
    }
}

// ---------- jav321：POST 表单检索，不吃 Cloudflare，JavBus/JavDB 被盾时的兜底 ----------

pub(super) async fn eng_jav321(ctx: &Ctx, code: &str, base_override: &str) -> Result<Meta, String> {
    let base = if base_override.is_empty() { "https://www.jav321.com" } else { base_override };
    let body = format!("sn={}", urlencoding::encode(code));
    let resp = send_site(
        ctx,
        "j321",
        "POST",
        "/search",
        Some(("application/x-www-form-urlencoded", body)),
        &[("Referer", &format!("{base}/")), ("Cookie", "over18=1")],
    )
    .await
    .map_err(|e| format!("jav321 请求失败: {e}"))?;
    let st = resp.status().as_u16();
    if is_blocked_status(st) {
        return Err(format!("jav321 返回了拦截页（HTTP {st}）"));
    }
    if !resp.status().is_success() {
        return Err(format!("jav321 返回 HTTP {st}"));
    }
    let html = resp.text().await.map_err(|e| format!("jav321 读取失败: {e}"))?;
    let doc = scraper::Html::parse_document(&html);
    let first_text = |sel: &str| -> Option<String> {
        let s = scraper::Selector::parse(sel).ok()?;
        doc.select(&s).next().map(|el| {
            el.text()
                .collect::<String>()
                .split_whitespace()
                .collect::<Vec<_>>()
                .join(" ")
        })
    };
    let title = first_text("div.panel-heading h3").or_else(|| first_text("h3")).unwrap_or_default();
    if title.is_empty() || title.contains("検索結果") || title.contains("Not Found") {
        return Err(format!("jav321 搜不到「{code}」（这个站只覆盖日本有码片）"));
    }
    // 封面走 img 的 src 属性
    let cover_url = scraper::Selector::parse("div.col-md-3 img, div.panel-body img")
        .ok()
        .and_then(|s| doc.select(&s).next())
        .and_then(|el| el.value().attr("src").map(|s| abs_url(s)))
        .unwrap_or_default();

    let mut meta = Meta { title, cover_url, ..Default::default() };
    for c in res().field_b.captures_iter(&html) {
        let key = c[1].to_string();
        let val_raw = c[2].to_string();
        // `<a>名</a> / <a>名</a>` → 纯文本再拆
        let val = {
            let m = &res().anchor_a;
            if m.is_match(&val_raw) {
                m.captures_iter(&val_raw)
                    .map(|x| html_unescape(&x[1]))
                    .collect::<Vec<_>>()
                    .join(" / ")
            } else {
                strip_tags(&val_raw)
            }
        };
        let val = val.trim().to_string();
        if val.is_empty() {
            continue;
        }
        match key.as_str() {
            "出演者" | "出演" => meta.actors = split_people(&val),
            "ジャンル" | "類別" => meta.tags = split_people(&val),
            "メーカー" | "メーカー名" | "厂商" | "片商" => meta.studio = val,
            "配信開始日" | "発売日" | "配信日" => meta.release_date = norm_date(&val),
            "収録時間" => {
                let digits: String = val.chars().filter(|c| c.is_ascii_digit()).collect();
                meta.runtime = digits.parse().unwrap_or(0);
            }
            _ => {}
        }
    }
    Ok(meta)
}

// ---------- mgstage：片商官方站（SOD / MIDE / SIRO / GANA），数据最准但只覆盖自家 ----------

pub(super) async fn eng_mgstage(ctx: &Ctx, code: &str, base_override: &str) -> Result<Meta, String> {
    let base = if base_override.is_empty() { "https://www.mgstage.com" } else { base_override };
    let resp = send_site(
        ctx,
        "mgs",
        "GET",
        &format!("/product/product_detail/{code}/"),
        None,
        &[("Referer", &format!("{base}/")), ("Cookie", "adc=1")],
    )
    .await
    .map_err(|e| format!("MGStage 请求失败: {e}"))?;
    let st = resp.status().as_u16();
    if st == 404 {
        return Err(format!("MGStage 没有「{code}」这个作品（它只收录自家片商）"));
    }
    if is_blocked_status(st) {
        return Err(format!("MGStage 返回了拦截页（HTTP {st}）"));
    }
    if !resp.status().is_success() {
        return Err(format!("MGStage 返回 HTTP {st}"));
    }
    let html = resp.text().await.map_err(|e| format!("MGStage 读取失败: {e}"))?;
    let doc = scraper::Html::parse_document(&html);
    let text_of = |sel: &str| -> Option<String> {
        let s = scraper::Selector::parse(sel).ok()?;
        doc.select(&s)
            .next()
            .map(|el| el.text().collect::<String>().split_whitespace().collect::<Vec<_>>().join(" "))
    };
    let title = text_of("h1.tag").or_else(|| text_of("h1")).unwrap_or_default();
    let title = regex::Regex::new(r"^【[^】]*】\s*").unwrap().replace_all(&title, "").trim().to_string();
    if title.is_empty() {
        return Err(format!("MGStage 上没有「{code}」"));
    }
    let cover_url = {
        let s1 = scraper::Selector::parse("a.link_movie img").ok().and_then(|s| doc.select(&s).next().and_then(|el| el.value().attr("src").map(|x| x.to_string())));
        let s2 = scraper::Selector::parse("meta[property='og:image']").ok().and_then(|s| doc.select(&s).next().and_then(|el| el.value().attr("content").map(|x| x.to_string())));
        abs_url(&s1.or(s2).unwrap_or_default())
    };
    let mut meta = Meta { title, cover_url, ..Default::default() };
    // 官方站详情是 th/td 表格，拍平取值
    if let Ok(trs) = scraper::Selector::parse("table.detail tr, table tr") {
        for tr in doc.select(&trs) {
            let th = tr.select(&scraper::Selector::parse("th").unwrap()).next().map(|el| el.text().collect::<String>().trim().trim_end_matches([':', '：']).to_string());
            let Some(th) = th else { continue };
            let td = tr.select(&scraper::Selector::parse("td").unwrap()).next().map(|el| el.text().collect::<String>().split_whitespace().collect::<Vec<_>>().join(" ")).unwrap_or_default();
            if td.is_empty() {
                continue;
            }
            match th.as_str() {
                "出演" | "出演者" | "Actor" => meta.actors = split_people(&td),
                "ジャンル" => meta.tags = split_people(&td),
                "メーカー" | "レーベル" | "ブランド" => {
                    if meta.studio.is_empty() {
                        meta.studio = td
                    }
                }
                "シリーズ" => meta.series = td,
                "配信開始日" | "発売日" | "商品発売日" => {
                    if meta.release_date.is_empty() {
                        meta.release_date = norm_date(&td)
                    }
                }
                "収録時間" | "再生時間" => {
                    let digits: String = td.chars().filter(|c| c.is_ascii_digit()).collect();
                    if meta.runtime == 0 {
                        meta.runtime = digits.parse().unwrap_or(0)
                    }
                }
                _ => {}
            }
        }
    }
    Ok(meta)
}

// ---------- heyzo：片商官方站，专治 HEYZO-xxxx 无码片（无 Cookie、无年龄门） ----------

pub(super) async fn eng_heyzo(ctx: &Ctx, code: &str, _base_override: &str) -> Result<Meta, String> {
    let num = res().heyzo.captures(&code.to_uppercase()).and_then(|c| c.get(1)).map(|g| g.as_str().to_string()).unwrap_or_default();
    if num.is_empty() {
        return Err(format!("「{code}」不是 HEYZO 番号"));
    }
    let resp = send_site(
        ctx,
        "heyzo",
        "GET",
        &format!("/moviepages/{num}/index.html"),
        None,
        &[("Cookie", "adc=1")],
    )
    .await
    .map_err(|e| format!("HEYZO 请求失败: {e}"))?;
    let st = resp.status().as_u16();
    if st == 404 {
        return Err(format!("HEYZO 上没有 {code}"));
    }
    if is_blocked_status(st) {
        return Err(format!("HEYZO 页面被拦了（HTTP {st}）"));
    }
    if !resp.status().is_success() {
        return Err(format!("HEYZO 返回 HTTP {st}"));
    }
    let html = resp.text().await.map_err(|e| format!("HEYZO 读取失败: {e}"))?;
    let doc = scraper::Html::parse_document(&html);
    let text_of = |sel: &str| -> Option<String> {
        let s = scraper::Selector::parse(sel).ok()?;
        doc.select(&s)
            .next()
            .map(|el| el.text().collect::<String>().split_whitespace().collect::<Vec<_>>().join(" "))
    };
    let meta_attr = |sel: &str, attr: &str| -> Option<String> {
        let s = scraper::Selector::parse(sel).ok()?;
        doc.select(&s).next().and_then(|el| el.value().attr(attr).map(|x| x.to_string()))
    };
    let mut title = text_of("h1").or_else(|| meta_attr("meta[property='og:title']", "content")).unwrap_or_default();
    if title.is_empty() {
        return Err("HEYZO 页面上没找到标题".into());
    }
    let cover_url = abs_url(&meta_attr("meta[property='og:image']", "content").unwrap_or_default());
    let info = scraper::Selector::parse("table.movieInfo")
        .ok()
        .and_then(|s| doc.select(&s).next())
        .map(|el| {
            let raw: String = el.text().collect();
            raw.split_whitespace().collect::<Vec<_>>().join(" ")
        })
        .unwrap_or_default();
    let grab = |re: &str, text: &str| -> String {
        regex::Regex::new(re).ok().and_then(|r| r.captures(text)).map(|c| c[1].trim().to_string()).unwrap_or_default()
    };
    let actors_raw = grab(r"出演\s*(.+?)\s*(?:シリーズ|評価|投稿|女優タイプ|タグ|一括|$)", &info);
    let paren = regex::Regex::new(r"\s*[（(][^)）]*[)）]").unwrap();
    let actors: Vec<String> = actors_raw
        .split(|c: char| c.is_whitespace() || matches!(c, '、' | ',' | '，' | '/'))
        .map(|x| paren.replace_all(x.trim(), "").trim().to_string())
        .filter(|x| !x.is_empty())
        .collect();
    // h1 常写成「标题 - 演员名」，后半截和 actors 重复，切掉
    if let Some(a0) = actors.first() {
        if !a0.is_empty() && title.ends_with(a0.as_str()) {
            if let Some(i) = title.rfind(a0.as_str()) {
                let head = title[..i].trim_end();
                let head = head.trim_end_matches(['-', '–', '—', '|', ' ']);
                if !head.is_empty() {
                    title = head.to_string();
                }
            }
        }
    }
    let date_raw = grab(r"公開日\s*(\d{4}[-/]\d{1,2}[-/]\d{1,2})", &info);
    let tags_raw = grab(r"タグキーワード\s*(.+?)\s*(?:一括|$)", &info);
    let tags: Vec<String> = tags_raw.split(|c: char| c.is_whitespace() || matches!(c, '、' | ',' | '，' | '/')).map(|x| x.trim().to_string()).filter(|x| !x.is_empty()).collect();
    let series = grab(r"シリーズ\s*(.+?)\s*(?:評価|投稿|女優タイプ|タグ|$)", &info);
    let runtime = regex::Regex::new(r"(\d{1,2}):(\d{2}):(\d{2})")
        .ok()
        .and_then(|r| r.captures(&info))
        .map(|c| c[1].parse::<u32>().unwrap_or(0))
        .unwrap_or(0);
    Ok(Meta {
        title,
        actors,
        tags,
        release_date: norm_date(&date_raw),
        series,
        runtime,
        cover_url,
        ..Default::default()
    })
}

// ---------- FC2 官方站：FC2-PPV 一手来源（日本站，需代理） ----------

pub(super) async fn eng_fc2(ctx: &Ctx, code: &str, _base_override: &str) -> Result<Meta, String> {
    // 各种写法（FC2-4966160 / FC2-PPV-4966160 / fc2_4966160）都取最长数字段
    let num = code
        .chars()
        .filter(|c| c.is_ascii_digit())
        .collect::<String>();
    if num.len() < 4 {
        return Err(format!("从「{code}」里提取不出合法的 FC2 作品编号"));
    }
    let resp = send_site(
        ctx,
        "fc2",
        "GET",
        &format!("/article/{num}/"),
        None,
        &[("Referer", "https://adult.contents.fc2.com/"), ("Cookie", "adc=1")],
    )
    .await
    .map_err(|e| format!("FC2 请求失败: {e}"))?;
    let st = resp.status().as_u16();
    if st == 404 {
        return Err("FC2 官方站上没有这个作品（PPV 作品经常下架，下架后官方页是「未找到商品」）".into());
    }
    if is_blocked_status(st) {
        return Err(format!("FC2 返回了拦截页（HTTP {st}，可能需要代理）"));
    }
    if !resp.status().is_success() {
        return Err(format!("FC2 返回 HTTP {st}"));
    }
    let html = resp.text().await.map_err(|e| format!("FC2 读取失败: {e}"))?;
    if html.contains("お探しの商品") || html.contains("見つかりません") {
        return Err("FC2 官方站上没有这个作品（可能已下架或删除）".into());
    }
    let doc = scraper::Html::parse_document(&html);
    let meta_attr = |sel: &str, attr: &str| -> Option<String> {
        let s = scraper::Selector::parse(sel).ok()?;
        doc.select(&s).next().and_then(|el| el.value().attr(attr).map(|x| x.to_string()))
    };
    let text_of = |sel: &str| -> Option<String> {
        let s = scraper::Selector::parse(sel).ok()?;
        doc.select(&s)
            .next()
            .map(|el| el.text().collect::<String>().split_whitespace().collect::<Vec<_>>().join(" "))
    };
    // 标题：h3 优先（顺手摘掉 FC2 塞进标题里的反爬噪声 `***xjqnsqnjj`），og:title 兜底
    let mut title = text_of(".items_article_headerInfo h3").unwrap_or_default();
    if title.is_empty() {
        title = meta_attr("meta[property='og:title']", "content")
            .or_else(|| meta_attr("meta[name='twitter:title']", "content"))
            .unwrap_or_default();
    }
    title = res().noise_span.replace_all(&title, "").trim().to_string();
    if title.is_empty() {
        return Err("FC2 页面能打开，但解析不出标题（可能改版或触发了风控中间页）".into());
    }
    let cover_url = {
        let s1 = scraper::Selector::parse(".items_article_MainitemThumb img").ok().and_then(|s| doc.select(&s).next().and_then(|el| el.value().attr("src").map(|x| x.to_string())));
        let s2 = meta_attr("meta[property='og:image']", "content").or_else(|| meta_attr("meta[name='twitter:image']", "content"));
        abs_url(&s1.or(s2).unwrap_or_default())
    };
    let mut tags: Vec<String> = scraper::Selector::parse(".items_article_tag a[href*='/tags/'], a.tag.tagTag")
        .ok()
        .map(|s| doc.select(&s).map(|el| el.text().collect::<String>().trim().to_string()).filter(|t| !t.is_empty()).collect())
        .unwrap_or_default();
    tags.push("FC2".into());
    let tags = uniq_keep_order(tags);
    let actors: Vec<String> = scraper::Selector::parse("a[href*='/users/']")
        .ok()
        .map(|s| doc.select(&s).map(|el| el.text().collect::<String>().trim().to_string()).filter(|t| !t.is_empty()).collect())
        .unwrap_or_default();
    let date_raw = text_of(".items_article_Releasedate p, .items_article_softDevice p").unwrap_or_default();
    let summary = meta_attr("meta[property='og:description']", "content").unwrap_or_default();
    Ok(Meta {
        title,
        actors: uniq_keep_order(actors),
        tags,
        release_date: norm_date(&date_raw),
        summary,
        cover_url,
        ..Default::default()
    })
}

/// 某分类下的引擎尝试顺序：来自设置（站点顺序即优先级，停用/地址覆盖随设置）
pub(super) fn engine_order_ctx(ctx: &Ctx, category: &str) -> Vec<(String, String)> {
    crate::jav_settings::engine_order(&ctx.settings, category)
}

pub(super) async fn run_engine(ctx: &Ctx, name: &str, code: &str, base: &str) -> Result<Meta, String> {
    match name {
        "javbus" => eng_javbus(ctx, code, base).await,
        "r18dev" => eng_r18dev(ctx, code, base).await,
        "jav321" => eng_jav321(ctx, code, base).await,
        "mgstage" => eng_mgstage(ctx, code, base).await,
        "heyzo" => eng_heyzo(ctx, code, base).await,
        "fc2" => eng_fc2(ctx, code, base).await,
        _ => Err(format!("「{name}」的解析器不存在")),
    }
}

// ───────────────────────── 封面落盘 ─────────────────────────

pub(super) fn covers_dir() -> Result<PathBuf, String> {
    crate::cloud::app_data_dir()
        .map(|d| d.join("library-covers"))
        .ok_or_else(|| "app_data_dir 未初始化".into())
}

/// 按文件头魔数识别扩展名（不信任 URL / MIME）
pub(super) fn ext_of(bytes: &[u8], url: &str) -> &'static str {
    if bytes.starts_with(&[0x89, b'P', b'N', b'G']) {
        return "png";
    }
    if bytes.starts_with(&[b'R', b'I', b'F', b'F']) && bytes.len() > 11 && &bytes[8..12] == b"WEBP" {
        return "webp";
    }
    if bytes.starts_with(&[0xFF, 0xD8, 0xFF]) {
        return "jpg";
    }
    let lower = url.to_ascii_lowercase();
    if lower.ends_with(".png") {
        "png"
    } else if lower.ends_with(".webp") {
        "webp"
    } else {
        "jpg"
    }
}

pub(super) const MAX_COVER_BYTES: usize = 10 * 1024 * 1024;

pub(super) async fn download_cover(ctx: &Ctx, url: &str, referer: &str) -> Result<(Vec<u8>, String), String> {
    if url.is_empty() {
        return Err("没有封面地址".into());
    }
    let cli = &ctx.client;
    // 镜像 /img/ 轨优先（host 白名单内 + 有密钥）；全挂退直连（需代理）
    let mut last_err = String::new();
    if let (Some(p), Some(sec)) = (img_mirror_path(url), mirror_secret()) {
        for base in MIRROR_BASES {
            let rb = crate::mirror_sign::apply_auth(
                cli.get(format!("{base}{p}")).timeout(std::time::Duration::from_secs(40)),
                &sec,
                "GET",
                &p,
                "",
            );
            match rb.send().await {
                Ok(r) => return finish_cover(r).await,
                Err(e) => last_err = format!("镜像封面下载失败: {e}"),
            }
        }
    }
    let resp = cli
        .get(url)
        .header("Referer", referer)
        .timeout(std::time::Duration::from_secs(40))
        .send()
        .await
        .map_err(|e| if last_err.is_empty() { format!("封面下载失败: {e}") } else { format!("{last_err}；直连失败: {e}") })?;
    finish_cover(resp).await
}

/// 状态码检查（镜像与直连共用）
pub(super) async fn finish_cover(resp: reqwest::Response) -> Result<(Vec<u8>, String), String> {
    if !resp.status().is_success() {
        return Err(format!("封面下载 HTTP {}", resp.status().as_u16()));
    }
    if let Some(len) = resp.content_length() {
        if len as usize > MAX_COVER_BYTES {
            return Err("封面文件异常大，已跳过".into());
        }
    }
    let bytes = resp.bytes().await.map_err(|e| format!("封面下载失败: {e}"))?;
    if bytes.is_empty() {
        return Err("封面下载为空".into());
    }
    if bytes.len() > MAX_COVER_BYTES {
        return Err("封面文件异常大，已跳过".into());
    }
    let ext = ext_of(&bytes, "");
    Ok((bytes.to_vec(), ext.to_string()))
}

/// 封面写进 library-covers/（内容哈希命名，天然去重），返回文件名。
pub(super) fn save_cover(_app: &AppHandle, code_key: &str, bytes: &[u8], ext: &str) -> Result<String, String> {
    let dir = covers_dir()?;
    std::fs::create_dir_all(&dir).map_err(|e| format!("建封面目录失败: {e}"))?;
    let hash = format!("{:x}", md5::compute(bytes));
    let name = format!("jav-{}-{}.{}", code_key, &hash[..8.min(hash.len())], ext);
    let path = dir.join(&name);
    if !path.exists() {
        let tmp = dir.join(format!("jav-{code_key}-{}.tmp", now_ms()));
        std::fs::write(&tmp, bytes).map_err(|e| format!("写封面失败: {e}"))?;
        std::fs::rename(&tmp, &path).map_err(|e| format!("落封面失败: {e}"))?;
    }
    Ok(name)
}

// ───────────────────────── 刮削主流程 ─────────────────────────

/// 单条刮削：按分类引擎序依次降级，首个成功者胜出；封面永远落本机。
pub(super) async fn scrape_one(ctx: &Ctx, app: &AppHandle, entry: &mut JavEntry, force: bool) -> bool {
    // [lc-1966] status=1 但没标签的也算待办（jav321 详情页没有ジャンル行，历史条目普遍缺标签）
    if entry.status == 1 && !force && !entry.tags.is_empty() {
        return false;
    }
    if entry.files.is_empty() {
        return false;
    }
    entry.attempts += 1;
    let mut errors: Vec<String> = Vec::new();
    for (eng, base) in engine_order_ctx(ctx, &entry.category) {
        // 补零番号先试原样，再试备选（SDMM-00201 → SDMM-201）
        for code in [entry.code.clone(), alt_code(&entry.code).unwrap_or_default()] {
            if code.is_empty() {
                continue;
            }
            match run_engine(ctx, &eng, &code, &base).await {
                Ok(m) => {
                    if m.title.trim().is_empty() && m.cover_url.is_empty() {
                        errors.push(format!("{eng}: 返回内容为空"));
                        continue;
                    }
                    entry.title = if m.title.is_empty() { entry.code.clone() } else { m.title };
                    if !m.actors.is_empty() {
                        entry.actors = m.actors;
                    }
                    if !m.tags.is_empty() {
                        entry.tags = uniq_keep_order(m.tags);
                    }
                    if !m.release_date.is_empty() {
                        entry.release_date = m.release_date;
                    }
                    if !m.studio.is_empty() {
                        entry.studio = m.studio;
                    }
                    if !m.series.is_empty() {
                        entry.series = m.series;
                    }
                    if !m.summary.is_empty() {
                        entry.summary = m.summary;
                    }
                    if m.runtime > 0 {
                        entry.runtime = m.runtime;
                    }
                    if !m.director.is_empty() {
                        entry.director = m.director;
                    }
                    entry.cover_url = m.cover_url.clone();
                    // [lc-1966] 主引擎没给标签 → javbus 详情页兜底富化（繁体标签，词典可翻简中）
                    if entry.tags.is_empty() {
                        if let Some(t) = enrich_tags(ctx, &entry.code, &entry.category).await {
                            entry.tags = t;
                        }
                    }
                    // 素人片没有演员档案，身材数字只存在于标题/简介里（纯本地正则，零请求）
                    let (cup, age, height) = extract_physique(&[entry.title.as_str(), entry.summary.as_str()]);
                    if !cup.is_empty() {
                        entry.cup = cup;
                    }
                    if age > 0 {
                        entry.age = age;
                    }
                    if height > 0 {
                        entry.height = height;
                    }
                    // 封面下载：第三方图床有防盗链，落本机一次到位（引用站点首页当 Referer）
                    if !m.cover_url.is_empty() {
                        let referer = match eng.as_str() {
                            "fc2" => "https://adult.contents.fc2.com/",
                            "jav321" => "https://www.jav321.com/",
                            "mgstage" => "https://www.mgstage.com/",
                            "heyzo" => "https://www.heyzo.com/",
                            _ => "https://r18.dev/",
                        };
                        match download_cover(ctx, &m.cover_url, referer).await {
                            Ok((bytes, ext)) => match save_cover(app, &entry.code_key, &bytes, &ext) {
                                Ok(name) => entry.cover = name,
                                Err(e) => errors.push(format!("{eng}: 封面落盘失败 {e}")),
                            },
                            Err(e) => errors.push(format!("{eng}: {e}")),
                        }
                    }
                    entry.status = 1;
                    entry.last_error.clear();
                    entry.updated_at_ms = now_ms();
                    // [lc-1907c] 飞牛媒体库来源：把刮削结果同步进本地元数据覆盖层 ——
                    // 飞牛的列表/详情响应会叠加这份元数据（title/简介/日期/评分/封面），
                    // 全程只写本机 metadata_overrides.json，不调飞牛任何写接口。
                    let f0 = entry.files.first().cloned();
                    if let Some(f) = f0 {
                        if f.provider.starts_with("fnos:") && !f.file_id.is_empty() {
                            let choice = crate::metadata_override::MetadataChoice {
                                source: "javhub".into(),
                                id: entry.code_key.clone(),
                                title: if entry.title_zh.trim().is_empty() { entry.title.clone() } else { entry.title_zh.clone() },
                                original_title: entry.title.clone(),
                                year: entry.release_date.get(..4).unwrap_or("").to_string(),
                                date: entry.release_date.clone(),
                                overview: entry.summary.clone(),
                                rating: entry.rating.clamp(0.0, 10.0),
                                poster: if entry.cover.is_empty() { String::new() } else { format!("/__cover/{}", entry.cover) },
                                backdrop: String::new(),
                                seasons: 0,
                                episodes: 0,
                                updated_at: 0,
                            };
                            let _ = crate::metadata_override::metadata_set_override(app.clone(), f.file_id.clone(), choice).await;
                        }
                    }
                    return true;
                }
                Err(e) => errors.push(format!("{eng}: {e}")),
            }
        }
    }
    entry.status = 2;
    entry.last_error = errors.join("；");
    entry.updated_at_ms = now_ms();
    false
}

