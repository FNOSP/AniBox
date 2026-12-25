//! 在线源规则模型、内置种子、目录加载、HTTP 连接池、每规则 Cookie 与收割缓存。

use super::xpath::eval_nodes;
use serde::Deserialize;
use serde_json::Value;
use std::collections::HashMap;
use std::sync::OnceLock;
use tauri::{AppHandle, Manager};
use url::Url;

// ───────────────────────── 规则结构 ─────────────────────────

/// [lc-1500] Kazumi 规则 JSON（字段名与 KazumiRules 仓库逐一对齐；老规则只写
/// 前几个字段，全部带 default 宽容解析）。
#[derive(Debug, Clone, Deserialize, Default)]
#[serde(default)]
pub struct Rule {
    pub api: String,
    #[serde(rename = "type")]
    pub kind: String,
    pub name: String,
    pub version: String,
    #[serde(rename = "baseURL", alias = "baseUrl")]
    pub base_url: String,
    #[serde(rename = "searchURL")]
    pub search_url: String,
    #[serde(rename = "searchList")]
    pub search_list: String,
    #[serde(rename = "searchName")]
    pub search_name: String,
    #[serde(rename = "searchResult")]
    pub search_result: String,
    #[serde(rename = "chapterRoads")]
    pub chapter_roads: String,
    #[serde(rename = "chapterResult")]
    pub chapter_result: String,
    #[serde(rename = "userAgent")]
    pub user_agent: String,
    #[serde(default)]
    pub referer: String,
    #[serde(rename = "usePost")]
    pub use_post: bool,
    #[serde(rename = "useLegacyParser")]
    pub use_legacy_parser: bool,
    #[serde(rename = "searchMode")]
    pub search_mode: String, // "xpath"（默认）| "api"
    #[serde(rename = "chapterMode")]
    pub chapter_mode: String, // "xpath"（默认）| "api"
    #[serde(rename = "searchApiConfig")]
    pub search_api_config: Option<ApiSearchConfig>,
    #[serde(rename = "chapterApiConfig")]
    pub chapter_api_config: Option<ApiChapterConfig>,
    /// [lc-1606] 反爬验证配置（对齐 Kazumi AntiCrawlerConfig）。
    #[serde(rename = "antiCrawlerConfig")]
    pub anti_crawler_config: AntiCrawlerConfig,
    /// TVBox 扩展源配置（XML / T4 / drpy JS）。
    #[serde(rename = "tvboxConfig")]
    pub tvbox_config: Option<crate::tvbox_t4::TvboxRuleConfig>,
    /// Animeko 订阅源配置（`web-selector` / `json-api`）。
    #[serde(rename = "animekoConfig")]
    pub animeko_config: Option<crate::animeko_source::AnimekoRuleConfig>,
}

/// [lc-1606] 反爬验证配置（逐字段对齐 Kazumi `lib/plugins/anti_crawler_config.dart`）。
///
/// 仅当 XPath 搜索响应被判为「验证挑战页」时才启用：用隐藏 WebView 加载搜索页，
/// 按 `captchaType` 完成验证并保存 cookie + UA，随后自动重试检索。三型：
/// - 1 imageCaptcha：抓验证码图 → 前端弹窗输入 → 回填提交（`captchaImage`/`captchaInput`/`captchaButton`）；
/// - 2 autoClickButton：定位 `captchaButton` 自动点击（如「我不是机器人」），无需用户交互；
/// - 3 customJavaScript：执行规则自带的 `captchaScript`（配 `window.KazumiCaptcha` 桥）。
///
/// `captchaDetectType`：1 xpath / 2 text / 3 regex，配合 `captchaDetectValue` 判定挑战页。
#[derive(Debug, Clone, Deserialize)]
#[serde(default)]
pub struct AntiCrawlerConfig {
    pub enabled: bool,
    #[serde(rename = "captchaType")]
    pub captcha_type: u32,
    #[serde(rename = "captchaImage")]
    pub captcha_image: String,
    #[serde(rename = "captchaInput")]
    pub captcha_input: String,
    #[serde(rename = "captchaButton")]
    pub captcha_button: String,
    #[serde(rename = "captchaDetectType")]
    pub captcha_detect_type: u32,
    #[serde(rename = "captchaDetectValue")]
    pub captcha_detect_value: String,
    #[serde(rename = "captchaScript")]
    pub captcha_script: String,
}

impl Default for AntiCrawlerConfig {
    fn default() -> Self {
        // 缺省对齐 Kazumi 的 fromJson 兜底：captchaType=1(imageCaptcha)、captchaDetectType=1(xpath)。
        // 容器级 #[serde(default)] 会用这里的值填充 JSON 里缺失的字段。
        Self {
            enabled: false,
            captcha_type: 1,
            captcha_image: String::new(),
            captcha_input: String::new(),
            captcha_button: String::new(),
            captcha_detect_type: 1,
            captcha_detect_value: String::new(),
            captcha_script: String::new(),
        }
    }
}

/// [lc-1501] API 搜索配置（如 mutefun：`/index.php/ajax/suggest`、xfdmnext：PostgREST RPC）。
/// JSONPath 只实现子集：`$.list[*]` / `$[*]` 这类「字段名 + [*] 通配」。
#[derive(Debug, Clone, Deserialize, Default)]
#[serde(default)]
pub struct ApiSearchConfig {
    pub request: ApiRequest,
    #[serde(rename = "listPath")]
    pub list_path: String,
    #[serde(rename = "namePath")]
    pub name_path: String,
    #[serde(rename = "sourcePath")]
    pub source_path: String,
}

/// [lc-1501] API 选集配置（sorani / xfdmnext）：模板请求拿 JSON，roadsPath 逐线路、
/// episodesPath 逐集，episodePage.url 用 `@source` / `@episodeUrl` 拼出播放页。
/// nested 之外 [lc-1752] 实现 Kazumi 的 "delimited" 打包格式（苹果CMS 采集源的
/// `vod_play_url`：`$$$` 分线路、`#` 分集、`$` 分名/址），分隔符默认值对齐 Kazumi。
#[derive(Debug, Clone, Deserialize)]
#[serde(default)]
pub struct ApiChapterConfig {
    pub request: ApiRequest,
    pub format: String, // "nested" | "delimited"
    #[serde(rename = "roadsPath")]
    pub roads_path: String,
    #[serde(rename = "roadNamePath")]
    pub road_name_path: String,
    #[serde(rename = "episodesPath")]
    pub episodes_path: String,
    #[serde(rename = "episodeNamePath")]
    pub episode_name_path: String,
    #[serde(rename = "episodeUrlPath")]
    pub episode_url_path: String,
    #[serde(rename = "episodePage")]
    pub episode_page: ApiEpisodePage,
    /// delimited：线路名打包串（苹果CMS 的 `vod_play_from`），`$$$` 拆分对应各线路。
    #[serde(rename = "roadNamesPath")]
    pub road_names_path: String,
    /// delimited：剧集打包串（苹果CMS 的 `vod_play_url`）。
    #[serde(rename = "roadEpisodesPath")]
    pub road_episodes_path: String,
    #[serde(rename = "roadSeparator")]
    pub road_separator: String,
    #[serde(rename = "episodeSeparator")]
    pub episode_separator: String,
    #[serde(rename = "fieldSeparator")]
    pub field_separator: String,
}

impl Default for ApiChapterConfig {
    fn default() -> Self {
        // 分隔符缺省对齐 Kazumi api_rule_config.dart（$$$/#/$）；nested 分支不消费这些字段。
        Self {
            request: ApiRequest::default(),
            format: String::new(),
            roads_path: String::new(),
            road_name_path: String::new(),
            episodes_path: String::new(),
            episode_name_path: String::new(),
            episode_url_path: String::new(),
            episode_page: ApiEpisodePage::default(),
            road_names_path: String::new(),
            road_episodes_path: String::new(),
            road_separator: "$$$".to_string(),
            episode_separator: "#".to_string(),
            field_separator: "$".to_string(),
        }
    }
}

#[derive(Debug, Clone, Deserialize, Default)]
#[serde(default)]
pub struct ApiEpisodePage {
    pub url: String,
    pub query: std::collections::HashMap<String, Value>,
}

/// [lc-1501] 通用请求模板：query 值可为字符串/数字/布尔（"@keyword"/"@source" 只在
/// 字符串值里替换）；POST 支持 form 与 JSON 两种 body；headers 原样透传（规则自带
/// 的 apikey / Authorization，如 xfdmnext 的 PostgREST）。
#[derive(Debug, Clone, Deserialize, Default)]
#[serde(default)]
pub struct ApiRequest {
    pub method: String,
    pub url: String,
    pub headers: std::collections::HashMap<String, String>,
    #[serde(rename = "bodyType")]
    pub body_type: String, // "form"（默认）| "json"
    pub body: Value,
    pub query: std::collections::HashMap<String, Value>,
}

impl ApiRequest {
    /// query 的字符串值里替换占位符（非字符串原样保留）
    pub(super) fn query_pairs(&self, ph: &[(&str, &str)]) -> Vec<(String, String)> {
        self.query
            .iter()
            .map(|(k, v)| {
                let val = match v {
                    Value::String(s) => {
                        let mut s = s.clone();
                        for (p, r) in ph {
                            s = s.replace(p, r);
                        }
                        s
                    }
                    other => other.to_string(),
                };
                (k.clone(), val)
            })
            .collect()
    }

    /// body（仅 JSON body 用）：递归替换字符串值里的占位符
    pub(super) fn body_json(&self, ph: &[(&str, &str)]) -> Value {
        fn walk(v: &Value, ph: &[(&str, &str)]) -> Value {
            match v {
                Value::String(s) => {
                    let mut s = s.clone();
                    for (p, r) in ph {
                        s = s.replace(p, r);
                    }
                    Value::String(s)
                }
                Value::Array(a) => Value::Array(a.iter().map(|x| walk(x, ph)).collect()),
                Value::Object(o) => {
                    Value::Object(o.iter().map(|(k, x)| (k.clone(), walk(x, ph))).collect())
                }
                other => other.clone(),
            }
        }
        walk(&self.body, ph)
    }
}

// ───────────────────────── 内置规则（Predidit/KazumiRules 全量） ─────────────────────────

/// [lc-1501] 内置**全部 16 条**社区规则（7sefun/aafun/AGE/akianime/baimao/dalvdm/
/// DM84/ezdmw/giriGiriLove/mgnacg/moonci/mutefun/MXdm/sorani/xfdmneo/xfdmnext），
/// 打包成一个 JSON 数组随二进制分发；文件内容 = KazumiRules 仓库原文。
pub(super) const BUILTIN_RULES_JSON: &str = include_str!("../builtin_rules.json");

/// [lc-1756/lc-2337] 内置采集源（苹果CMS V10 标准接口）。
///
/// [lc-2337] 来源与筛活口径：本地拆解一批公开 TVBox 配置（`qist/tvbox`、`gaotianliuyun/gao`
/// 的 13 个根配置），抽出全部明文 `api.php/provide/vod` 候选（45 条），再逐条实测：
///   ① 三个关键词（庆余年 / 流浪地球 / 三体）搜索都要返回非空 list；
///   ② `ac=detail&ids=` 详情要返回可解析的 `vod_play_url`；
///   ③ 首集能解析出线路；④ 剔除成人站。
/// 最终 4 条全链路可用。工具留在 `tests/vbox_harvest_2337.cjs`（采集）、
/// `tests/vbox_final_2337.cjs`（筛活），下次换源照跑一遍即可。
///
/// 播种策略见 `seed_maccms`：只补缺失的同名源，**不覆盖**本地已有文件
/// （用户删掉的死源不会复活，用户改过的配置不会被冲掉）。
pub(super) const BUILTIN_MACCMS_JSON: &str = include_str!("../builtin_maccms.json");

pub fn rules_dir(app: &AppHandle) -> Result<std::path::PathBuf, String> {
    let dir = app
        .path()
        .app_data_dir()
        .map_err(|e| format!("无法解析数据目录: {e}"))?
        .join("webrs-rules");
    Ok(dir)
}

/// [lc-1755] 苹果CMS 采集源的独立目录（TMDB 剧集侧的源体系，与 Kazumi 规则完全分家：
/// 存储/删除/目录互不相干，只有 load 时合并出列表）。
pub fn maccms_dir(app: &AppHandle) -> Result<std::path::PathBuf, String> {
    let dir = app
        .path()
        .app_data_dir()
        .map_err(|e| format!("无法解析数据目录: {e}"))?
        .join("webrs-maccms");
    Ok(dir)
}

/// [lc-1755] 按规则内容判定归属目录：delimited 选集 = 采集源（webrs-maccms/），
/// 其余 = Kazumi 规则（webrs-rules/）。
pub(super) fn rule_home_dir(app: &AppHandle, v: &Value) -> Result<std::path::PathBuf, String> {
    if is_maccms_rule(v) {
        maccms_dir(app)
    } else {
        rules_dir(app)
    }
}

/// [lc-1755] delimited 选集格式 = 苹果CMS 采集源（TMDB 剧集侧），与 webrs_rules 的
/// kind 标记同一判定口径。TVBox 导入的 xml / t4 / drpy 源同样归入采集源目录。
pub(super) fn is_maccms_rule(v: &Value) -> bool {
    if v.get("tvboxConfig").and_then(|c| c.as_object()).is_some() {
        return true;
    }
    if let Some(m) = v.get("searchMode").and_then(|s| s.as_str()) {
        if matches!(m, "tvbox-xml" | "tvbox-t4" | "tvbox-drpy") {
            return true;
        }
    }
    v.get("chapterApiConfig")
        .and_then(|c| c.get("format"))
        .and_then(|f| f.as_str())
        .map(|f| f.eq_ignore_ascii_case("delimited"))
        .unwrap_or(false)
}

/// 把内置规则逐条补种进 webrs-rules/（**缺哪个补哪个**，已有同名文件不覆盖 ——
/// 尊重用户改动；用户删掉的内置源会在下次启动补回，行为等同"恢复默认"）。
pub(super) async fn seed_rules(app: &AppHandle) -> Result<(), String> {
    let dir = rules_dir(app)?;
    tokio::fs::create_dir_all(&dir)
        .await
        .map_err(|e| format!("创建规则目录失败: {e}"))?;
    for v in serde_json::from_str::<Vec<Value>>(BUILTIN_RULES_JSON).unwrap_or_default() {
        let Some(name) = v.get("name").and_then(|n| n.as_str()) else {
            continue;
        };
        if name.is_empty() {
            continue;
        }
        let p = dir.join(format!("{name}.json"));
        let mut need_write = !p.exists();
        // 平滑升级旧版 sorani.json（/api/video → 相关度排序更优的 /api/video/search）
        if !need_write && name.eq_ignore_ascii_case("sorani") {
            if let Ok(raw) = tokio::fs::read_to_string(&p).await {
                if let Ok(cur) = serde_json::from_str::<Value>(&raw) {
                    let cur_url = cur
                        .get("searchApiConfig")
                        .and_then(|c| c.get("request"))
                        .and_then(|r| r.get("url"))
                        .and_then(|u| u.as_str())
                        .unwrap_or("");
                    if cur_url == "https://api.sorani.cc/sorani-cms/api/video" {
                        need_write = true;
                    }
                }
            }
        }
        if need_write {
            // 原文落盘（Value 序列化），不经过 Rule 结构体 —— 免得丢掉未建模的字段
            let body = serde_json::to_string_pretty(&v).unwrap_or_default();
            let _ = tokio::fs::write(&p, body).await;
        }
    }
    Ok(())
}

/// [lc-1756/lc-2337] 采集源播种：**目录为空**时写入全部内置源；否则只补**缺失**的内置源。
///
/// [lc-2337] 原实现是「目录里有任意文件就完全不种」，导致升级后新增/换名的内置源
/// 对老用户永远不生效（本地已有旧文件 → 整段跳过）。改成逐条补种：
///   · 同名文件已存在 → 不动（尊重用户的删除与改动，删掉的死源不会复活）；
///   · 不存在 → 补上（新版本新增的内置源立即生效）。
pub(super) async fn seed_maccms(app: &AppHandle) -> Result<(), String> {
    let dir = maccms_dir(app)?;
    tokio::fs::create_dir_all(&dir)
        .await
        .map_err(|e| format!("创建采集源目录失败: {e}"))?;
    // 清理已知失效的旧版内置采集源（仅当文件内容仍指向旧失效域名时才移除/升级，不伤用户自定义源）
    for (legacy_name, legacy_host) in [
        ("非凡资源", "ffzy5.tv"),
        ("建安资源", "154.219.117.232:9981"),
    ] {
        let lp = dir.join(format!("{legacy_name}.json"));
        if let Ok(raw) = tokio::fs::read_to_string(&lp).await {
            if raw.contains(legacy_host) {
                let _ = tokio::fs::remove_file(&lp).await;
            }
        }
    }
    for v in serde_json::from_str::<Vec<Value>>(BUILTIN_MACCMS_JSON).unwrap_or_default() {
        let Some(name) = v.get("name").and_then(|n| n.as_str()) else {
            continue;
        };
        if name.is_empty() {
            continue;
        }
        let p = dir.join(format!("{name}.json"));
        let mut need_write = !tokio::fs::try_exists(&p).await.unwrap_or(false);
        if !need_write {
            // 若旧版同名内置源仍指向已超时域名（如 cj.lziapi.com），自动平滑升级为新版可用域名
            if let Ok(raw) = tokio::fs::read_to_string(&p).await {
                if raw.contains("cj.lziapi.com") || raw.contains("ffzy5.tv") {
                    need_write = true;
                }
            }
        }
        if !need_write {
            continue; // 已在本地：不覆盖用户改动，也不复活用户删掉的源
        }
        let body = serde_json::to_string_pretty(&v).unwrap_or_default();
        let _ = tokio::fs::write(&p, body).await;
    }
    Ok(())
}

/// 列出全部可用规则（宽容解析：坏文件跳过）。
/// [lc-1755] 合并两个源体系：webrs-rules/（Kazumi 规则）+ webrs-maccms/（采集源）。
pub async fn load_rules(app: &AppHandle) -> Result<Vec<Rule>, String> {
    seed_rules(app).await?;
    seed_maccms(app).await?;
    let mut out = Vec::new();
    for dir in [rules_dir(app)?, maccms_dir(app)?] {
        read_rules_dir(&dir, &mut out).await?;
    }
    out.sort_by(|a, b| {
        let pa = if a.name.eq_ignore_ascii_case("sorani") { 0 } else { 1 };
        let pb = if b.name.eq_ignore_ascii_case("sorani") { 0 } else { 1 };
        pa.cmp(&pb).then_with(|| a.name.cmp(&b.name))
    });
    Ok(out)
}

/// 读单个规则目录（宽容：坏文件跳过，只 trace 日志）。
pub(super) async fn read_rules_dir(dir: &std::path::Path, out: &mut Vec<Rule>) -> Result<(), String> {
    if !dir.exists() {
        return Ok(());
    }
    let mut rd = match tokio::fs::read_dir(dir).await {
        Ok(rd) => rd,
        Err(e) => return Err(format!("读规则目录失败: {e}")),
    };
    while let Ok(Some(ent)) = rd.next_entry().await {
        let p = ent.path();
        if p.extension().and_then(|e| e.to_str()) != Some("json") {
            continue;
        }
        match tokio::fs::read_to_string(&p).await {
            Ok(s) => match serde_json::from_str::<Rule>(&s) {
                Ok(mut r) => {
                    if r.name.is_empty() {
                        r.name = p
                            .file_stem()
                            .and_then(|s| s.to_str())
                            .unwrap_or("unnamed")
                            .to_string();
                    }
                    // mode 归一化（对齐 Kazumi RuleMode::normalize）
                    if r.search_mode.is_empty() {
                        r.search_mode = "xpath".into();
                    }
                    if r.chapter_mode.is_empty() {
                        r.chapter_mode = "xpath".into();
                    }
                    out.push(r);
                }
                Err(e) => crate::libmpv::trace(&format!(
                    "[webrs] 规则 {} 解析失败: {e}",
                    p.display()
                )),
            },
            Err(e) => crate::libmpv::trace(&format!("[webrs] 规则 {} 读取失败: {e}", p.display())),
        }
    }
    Ok(())
}

pub(super) fn find_rule<'a>(rules: &'a [Rule], name: &str) -> Result<&'a Rule, String> {
    rules
        .iter()
        .find(|r| r.name.eq_ignore_ascii_case(name))
        .ok_or_else(|| format!("找不到规则「{name}」"))
}

// ───────────────────────── HTTP 客户端 ─────────────────────────

pub(super) const UA_POOL: &[&str] = &[
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36 Edg/125.0.0.0",
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
];

/// 随机 UA（Kazumi：规则没配 userAgent 时 getRandomUA()）
pub(super) fn random_ua() -> String {
    let i = rand::random::<u32>() as usize % UA_POOL.len();
    UA_POOL[i].to_string()
}

pub(super) fn rule_ua(rule: &Rule) -> String {
    if rule.user_agent.trim().is_empty() {
        random_ua()
    } else {
        rule.user_agent.trim().to_string()
    }
}

/// referer：规则显式配置优先，否则 baseUrl + '/'（对齐 Kazumi rule_engine）
pub(super) fn rule_referer(rule: &Rule) -> String {
    if !rule.referer.trim().is_empty() {
        return rule.referer.trim().to_string();
    }
    if rule.base_url.trim().is_empty() {
        return String::new();
    }
    format!("{}/", rule.base_url.trim_end_matches('/'))
}

/// [lc-1748] **播放阶段**的 Referer：只有规则显式配置 `referer` 才下发，**不用**
/// baseURL 兜底 —— 与 Kazumi 对齐（video_controller 的播放头只在
/// `currentPlugin.referer.isNotEmpty` 时加 referer，未配置就一个都不发）。
///
/// 为什么搜索/选集（`rule_referer`）和播放（本函数）口径不同：
/// · 规则页请求（搜索/详情/播放页 HTML）Kazumi 的 rule_engine 确实默认带
///   `referer: baseURL/`（发页面请求讨好站点）；
/// · 直链/CDN 请求相反 —— 防盗链 CDN 普遍「空 Referer 放行、陌生 Referer 拒绝
///   （403/404）」，我们凭空发一个站点 Referer 反而中招。真机实测「同源
///   Kazumi 能播、AniBox 显示 404」的差异点之一就在这。
pub(super) fn play_referer(rule: &Rule) -> String {
    rule.referer.trim().to_string()
}

/// [lc-1624] HTTP 客户端构建**返回 Result**（绝不 expect 崩进程）并经 OnceLock 全局复用连接池，
/// 避免多源并发搜索/选集/测试时重复初始化 TLS 根证书库与放弃 HTTP Keep-Alive。
pub(super) fn http() -> Result<reqwest::Client, String> {
    static C: OnceLock<reqwest::Client> = OnceLock::new();
    if let Some(c) = C.get() {
        return Ok(c.clone());
    }
    let built = reqwest::Client::builder()
        .danger_accept_invalid_certs(true)
        .connect_timeout(std::time::Duration::from_secs(10))
        .timeout(std::time::Duration::from_secs(20))
        .pool_idle_timeout(std::time::Duration::from_secs(45))
        .build()
        .map_err(|e| format!("HTTP 客户端初始化失败: {e}"))?;
    let _ = C.set(built.clone());
    Ok(C.get().cloned().unwrap_or(built))
}

// ───────────────────────── [lc-1606] 每规则 cookie 收割 / 复用 ─────────────────────────

/// 某条规则验证成功后收获的 cookie + UA（对齐 Kazumi `plugin_cookie_manager.dart`）。
/// **仅内存**：进程重启即失效，需重新验证（与 Kazumi 一致，避免把站点的 clearance
/// cookie 落到磁盘上长期留存）。
#[derive(Debug, Clone, Default)]
pub(super) struct RuleCookie {
    pub(super) cookies: Vec<(String, String)>,
    pub(super) user_agent: String,
}

pub(super) static COOKIE_STORE: OnceLock<std::sync::Mutex<HashMap<String, RuleCookie>>> = OnceLock::new();

pub(super) fn cookie_store() -> &'static std::sync::Mutex<HashMap<String, RuleCookie>> {
    COOKIE_STORE.get_or_init(|| std::sync::Mutex::new(HashMap::new()))
}

/// 存 cookie + UA（按 name 覆盖同名，保留其它）。UA 非空才更新。
pub(super) fn save_cookies(rule_name: &str, cookies: Vec<(String, String)>, user_agent: Option<String>) {
    let Ok(mut g) = cookie_store().lock() else { return };
    let entry = g.entry(rule_name.to_string()).or_default();
    if let Some(ua) = user_agent {
        let ua = ua.trim();
        if !ua.is_empty() {
            entry.user_agent = ua.to_string();
        }
    }
    for (k, v) in cookies {
        if k.is_empty() {
            continue;
        }
        match entry.cookies.iter_mut().find(|(n, _)| n == &k) {
            Some(slot) => slot.1 = v,
            None => entry.cookies.push((k, v)),
        }
    }
}

/// 拼 `name=value; name2=value2` 的 Cookie 头；无则空串。
pub(super) fn cookie_header_for(rule_name: &str) -> String {
    cookie_store()
        .lock()
        .ok()
        .and_then(|g| {
            g.get(rule_name).map(|c| {
                c.cookies
                    .iter()
                    .map(|(k, v)| format!("{k}={v}"))
                    .collect::<Vec<_>>()
                    .join("; ")
            })
        })
        .unwrap_or_default()
}

pub(super) fn verified_ua(rule_name: &str) -> Option<String> {
    cookie_store().lock().ok().and_then(|g| {
        g.get(rule_name).and_then(|c| {
            if c.user_agent.is_empty() {
                None
            } else {
                Some(c.user_agent.clone())
            }
        })
    })
}

/// 有效 UA：**验证过的 UA 覆盖规则 UA**（clearance cookie 与签发它的 UA 绑定，
/// 换一个 UA 会让站点重新发挑战页）。无验证记录时退回规则 UA。
pub(super) fn effective_ua(rule: &Rule) -> String {
    if !cookie_header_for(&rule.name).is_empty() {
        if let Some(ua) = verified_ua(&rule.name) {
            return ua;
        }
    }
    rule_ua(rule)
}

// ───────────────── [lc-1747] 收割页搜索结果缓存（对齐 Kazumi tryParseHarvestedSearch） ─────────────────
//
// 反爬验证通过后收割到的 outerHTML 通常**就是**那次搜索的结果页（验证页 URL =
// searchURL 替换 @keyword）。Kazumi 会直接按搜索规则解析它，省一次整源重搜；
// AniBox 旧实现是整源重发请求。这里把「用搜索 XPath 解析收割页」的结果按
// (规则名, 关键词) 存进内存缓存，**一次性消费**：前端在 verified 事件后用同一
// 关键词重搜（WebrsPanel 的自动重试链路）直接命中返回（multi 分组带 via:"harvest"），
// 第二次或换关键词自然 miss 走网络。解析不出（仍是挑战页 / 跳转中转页）不缓存。

pub(super) static HARVEST_CACHE: OnceLock<std::sync::Mutex<HashMap<String, Vec<(String, String)>>>> =
    OnceLock::new();

pub(super) fn harvest_cache() -> &'static std::sync::Mutex<HashMap<String, Vec<(String, String)>>> {
    HARVEST_CACHE.get_or_init(|| std::sync::Mutex::new(HashMap::new()))
}

pub(super) fn harvest_cache_key(rule_name: &str, keyword: &str) -> String {
    // 规则名大小写不敏感（find_rule 同口径）；\u{0} 分隔避免拼接歧义
    format!("{}\u{0}{}", rule_name.to_lowercase(), keyword)
}

/// 验证收割页解析出结果后写入（仅非空；覆盖同键旧值）。
pub(super) fn set_harvest_cache(rule_name: &str, keyword: &str, items: Vec<(String, String)>) {
    if items.is_empty() {
        return;
    }
    if let Ok(mut g) = harvest_cache().lock() {
        g.insert(harvest_cache_key(rule_name, keyword), items);
    }
}

/// 取走该 (规则, 关键词) 的收割缓存（一次性消费；miss 返回 None）。
pub(super) fn take_harvest_cache(rule_name: &str, keyword: &str) -> Option<Vec<(String, String)>> {
    harvest_cache()
        .lock()
        .ok()
        .and_then(|mut g| g.remove(&harvest_cache_key(rule_name, keyword)))
}

/// 一次 HTTP 取回的原始响应：状态码 + 正文 + `cf-mitigated: challenge` 标记。
/// 非 2xx 也**保留 body**（对齐 Kazumi `_isCaptchaChallengeResponse`：挑战页常以
/// 403/429/503 返回，需要正文才能跑检测）。
pub(super) struct HttpResp {
    pub(super) status: reqwest::StatusCode,
    pub(super) body: String,
    pub(super) cf_mitigated: bool,
}

pub(super) async fn fetch_text(url: &str, ua: &str, referer: &str, rule_name: &str) -> Result<HttpResp, String> {
    let client = http()?;
    let mut req = client.get(url).header("user-agent", ua);
    if !referer.is_empty() {
        req = req.header("referer", referer);
    }
    let cookie = cookie_header_for(rule_name);
    if !cookie.is_empty() {
        req = req.header("cookie", cookie);
    }
    let resp = req
        .send()
        .await
        .map_err(|e| format!("请求失败 {url}: {e}"))?;
    let status = resp.status();
    // Cloudflare 对 managed challenge 响应打此头（正文可能为空/压缩，头最可靠）
    let cf_mitigated = resp
        .headers()
        .get("cf-mitigated")
        .and_then(|v| v.to_str().ok())
        .map(|v| v.eq_ignore_ascii_case("challenge"))
        .unwrap_or(false);
    // 编码：这些站点多是 UTF-8，GBK 站点先用 lossless 兜底（latin1 丢字）——
    // reqwest 的 text() 默认按 header/UTF-8 解，乱码页面的搜索基本也匹配不上，先不管。
    let body = resp.text().await.map_err(|e| format!("读响应失败: {e}"))?;
    Ok(HttpResp {
        status,
        body,
        cf_mitigated,
    })
}

/// [lc-1606] 判定一次响应是否为「反爬验证挑战页」（对齐 Kazumi
/// `xpath_rule_strategy.dart:detectsCaptchaChallenge` + `rule_engine.dart:_isCaptchaChallengeResponse`）：
/// 1) `cf-mitigated: challenge` 头直接判真；
/// 2) 配了 `captchaDetectValue` 时按 captchaDetectType：1 xpath / 2 text(包含) / 3 regex；
/// 3) 未配 detectValue 时回退：看 captchaImage / captchaButton 选择器是否命中。
/// 未启用反爬（`enabled=false`）一律为假。
pub(super) fn detects_captcha_challenge(resp: &HttpResp, cfg: &AntiCrawlerConfig) -> bool {
    if !cfg.enabled {
        return false;
    }
    if resp.cf_mitigated {
        return true;
    }
    let raw = resp.body.as_str();
    if raw.trim().is_empty() {
        return false;
    }
    let detect = cfg.captcha_detect_value.trim();
    if !detect.is_empty() {
        match cfg.captcha_detect_type {
            2 => return raw.contains(detect),
            3 => {
                if let Ok(re) = regex::RegexBuilder::new(detect)
                    .case_insensitive(true)
                    .dot_matches_new_line(true)
                    .build()
                {
                    return re.is_match(raw);
                }
                return false;
            }
            // 1 或未知 → xpath
            _ => return xpath_hits(raw, detect),
        }
    }
    // 回退：没有 detectValue 时看验证码图/按钮选择器是否命中
    for sel in [cfg.captcha_image.trim(), cfg.captcha_button.trim()] {
        if !sel.is_empty() && xpath_hits(raw, sel) {
            return true;
        }
    }
    false
}

/// 用本项目的手写 XPath 子集在 HTML 上求值，命中（非空节点）即真；解析失败视为未命中。
pub(super) fn xpath_hits(html: &str, expr: &str) -> bool {
    let doc = scraper::Html::parse_document(html);
    let root = vec![doc.tree.root().id()];
    eval_nodes(&doc, &root, expr).map(|v| !v.is_empty()).unwrap_or(false)
}

/// 相对 URL 拼接（对齐 Kazumi normalizeEpisodeUrl 的常见形态）：
/// 绝对链接原样；`//host/...` 补协议；相对路径对 base 做 RFC3986 join。
/// 兼容 api 规则的 `名字$http://...` 打包格式（取 $ 后半段）。
pub(super) fn join_url(base: &str, href: &str) -> Option<String> {
    let mut h = href.trim();
    if h.is_empty() {
        return None;
    }
    if let Some(pos) = h.rfind('$') {
        let tail = h[pos + 1..].trim();
        if tail.starts_with("http://") || tail.starts_with("https://") {
            h = tail;
        }
    }
    if h.starts_with("http://") || h.starts_with("https://") {
        return Some(h.to_string());
    }
    if h.starts_with("javascript:") || h.starts_with('#') {
        return None;
    }
    let base = Url::parse(base.trim()).ok()?;
    if let Some(rest) = h.strip_prefix("//") {
        return Url::parse(&format!("{}://{}", base.scheme(), rest))
            .ok()
            .map(|u| u.to_string());
    }
    base.join(h).ok().map(|u| u.to_string())
}

