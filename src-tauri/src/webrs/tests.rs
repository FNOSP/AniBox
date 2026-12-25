use super::*;
use scraper::Html;
use serde_json::{json, Value};

#[test]
fn anticrawler_defaults_when_fields_missing() {
    // 只写 enabled：其余字段应走 Default（captchaType=1 / captchaDetectType=1），对齐 Kazumi
    let cfg: AntiCrawlerConfig = serde_json::from_str("{\"enabled\":true}").unwrap();
    assert!(cfg.enabled);
    assert_eq!(cfg.captcha_type, 1);
    assert_eq!(cfg.captcha_detect_type, 1);
    assert!(cfg.captcha_image.is_empty());
    assert!(cfg.captcha_script.is_empty());
}

#[test]
fn anticrawler_real_shape() {
    // dalvdm 的真实 antiCrawlerConfig
    let j = r#"{"enabled":true,"captchaType":1,
      "captchaImage":"//div[contains(@class, 'mac_msg_jump')]//img[contains(@class, 'mac_verify_img')]",
      "captchaInput":"//div[contains(@class, 'mac_msg_jump')]//input[@name='verify']",
      "captchaButton":"//div[contains(@class, 'mac_msg_jump')]//input[contains(@class, 'verify_submit')]",
      "captchaDetectType":1,
      "captchaDetectValue":"//div[contains(@class, 'mac_msg_jump')]//input[@name='verify']",
      "captchaScript":""}"#;
    let cfg: AntiCrawlerConfig = serde_json::from_str(j).unwrap();
    assert!(cfg.enabled);
    assert_eq!(cfg.captcha_type, 1);
    assert_eq!(cfg.captcha_detect_type, 1);
    assert!(cfg.captcha_detect_value.contains("mac_msg_jump"));
    assert!(cfg.captcha_image.contains("mac_verify_img"));
}

#[test]
fn rule_parses_anticrawler_config() {
    let j = r#"{"name":"x","searchURL":"http://a/@keyword",
      "antiCrawlerConfig":{"enabled":true,"captchaType":2,"captchaButton":"//button"}}"#;
    let r: Rule = serde_json::from_str(j).unwrap();
    assert!(r.anti_crawler_config.enabled);
    assert_eq!(r.anti_crawler_config.captcha_type, 2);
    assert_eq!(r.anti_crawler_config.captcha_button, "//button");
}

#[test]
fn rule_without_anticrawler_defaults_disabled() {
    let r: Rule = serde_json::from_str(r#"{"name":"y"}"#).unwrap();
    assert!(!r.anti_crawler_config.enabled);
    assert_eq!(r.anti_crawler_config.captcha_type, 1);
}

fn resp(status: u16, body: &str, cf: bool) -> HttpResp {
    HttpResp {
        status: reqwest::StatusCode::from_u16(status).unwrap(),
        body: body.to_string(),
        cf_mitigated: cf,
    }
}

#[test]
fn challenge_cf_mitigated_header() {
    let cfg = AntiCrawlerConfig {
        enabled: true,
        ..Default::default()
    };
    // 头命中即判真，即使 body 为空
    assert!(detects_captcha_challenge(&resp(403, "", true), &cfg));
}

#[test]
fn challenge_disabled_is_never_true() {
    let cfg = AntiCrawlerConfig {
        enabled: false,
        ..Default::default()
    };
    assert!(!detects_captcha_challenge(&resp(403, "challenge", true), &cfg));
}

#[test]
fn challenge_detect_text() {
    let cfg = AntiCrawlerConfig {
        enabled: true,
        captcha_detect_type: 2,
        captcha_detect_value: "Just a moment".into(),
        ..Default::default()
    };
    assert!(detects_captcha_challenge(
        &resp(503, "<title>Just a moment...</title>", false),
        &cfg
    ));
    assert!(!detects_captcha_challenge(&resp(200, "normal page", false), &cfg));
}

#[test]
fn challenge_detect_regex() {
    let cfg = AntiCrawlerConfig {
        enabled: true,
        captcha_detect_type: 3,
        captcha_detect_value: r"cf-\w+".into(),
        ..Default::default()
    };
    assert!(detects_captcha_challenge(
        &resp(403, "<div class=\"cf-challenge\">", false),
        &cfg
    ));
    assert!(!detects_captcha_challenge(&resp(403, "<div>nope</div>", false), &cfg));
}

#[test]
fn challenge_detect_xpath() {
    let cfg = AntiCrawlerConfig {
        enabled: true,
        captcha_detect_type: 1,
        captcha_detect_value: "//input[@name='verify']".into(),
        ..Default::default()
    };
    assert!(detects_captcha_challenge(
        &resp(403, "<div><input name='verify'></div>", false),
        &cfg
    ));
    assert!(!detects_captcha_challenge(
        &resp(403, "<div><input name='q'></div>", false),
        &cfg
    ));
}

#[test]
fn challenge_xpath_fallback_selectors() {
    // 未配 detectValue 时回退看 captchaImage / captchaButton 是否命中
    let cfg = AntiCrawlerConfig {
        enabled: true,
        captcha_detect_type: 1,
        captcha_detect_value: String::new(),
        captcha_image: "//img[@class='verify']".into(),
        ..Default::default()
    };
    assert!(detects_captcha_challenge(
        &resp(403, "<img class='verify'>", false),
        &cfg
    ));
    assert!(!detects_captcha_challenge(
        &resp(403, "<img class='x'>", false),
        &cfg
    ));
}

#[test]
fn cookie_header_join_and_overwrite() {
    let name = "unit-test-rule-cookie";
    save_cookies(
        name,
        vec![("a".into(), "1".into()), ("b".into(), "2".into())],
        Some("UA/1".into()),
    );
    assert_eq!(cookie_header_for(name), "a=1; b=2");
    // 同名覆盖，其余保留
    save_cookies(name, vec![("a".into(), "9".into())], None);
    assert_eq!(cookie_header_for(name), "a=9; b=2");
    assert_eq!(verified_ua(name).as_deref(), Some("UA/1"));
}

#[test]
fn effective_ua_overrides_after_verify() {
    let name = "unit-test-rule-ua";
    let rule = Rule {
        name: name.into(),
        user_agent: "RuleUA".into(),
        ..Default::default()
    };
    assert_eq!(effective_ua(&rule), "RuleUA");
    // 有 cookie + 验证 UA → 覆盖规则 UA（clearance cookie 与 UA 绑定）
    save_cookies(name, vec![("c".into(), "1".into())], Some("VerifiedUA".into()));
    assert_eq!(effective_ua(&rule), "VerifiedUA");
}

#[test]
fn challenge_detect_dalvdm_real_body() {
    // 用真机探针抓到的 dalvdm 挑战页形态（HTTP 200 + mac_msg_jump 结构）验证检测
    let cfg = AntiCrawlerConfig {
        enabled: true,
        captcha_type: 1,
        captcha_image: "//div[contains(@class, 'mac_msg_jump')]//img[contains(@class, 'mac_verify_img')]".into(),
        captcha_input: "//div[contains(@class, 'mac_msg_jump')]//input[@name='verify']".into(),
        captcha_button: "//div[contains(@class, 'mac_msg_jump')]//input[contains(@class, 'verify_submit')]".into(),
        captcha_detect_type: 1,
        captcha_detect_value: "//div[contains(@class, 'mac_msg_jump')]//input[@name='verify']".into(),
        captcha_script: String::new(),
    };
    let challenge = r#"<html><head><title>系统安全验证</title></head><body>
      <div class="mac_msg_jump"><img class="mac_verify_img" src="/v">
      <input name="verify" type="text"><input class="verify_submit" type="submit"></div></body></html>"#;
    // 200 也要能识别（dalvdm 挑战页就是 200）
    assert!(detects_captcha_challenge(&resp(200, challenge, false), &cfg));
    // 正常结果页不含验证码选择器 → 不误判
    let normal = r#"<html><body><div class="myui-vodbox-content"><div class="card-info">
      <div class="title">少女</div></div></div></body></html>"#;
    assert!(!detects_captcha_challenge(&resp(200, normal, false), &cfg));
}

// ───────────────────── [lc-1624] XPath 引擎：空步进容错 + 诊断 ─────────────────────

fn parse_doc(html: &str) -> Html {
    Html::parse_document(html)
}

#[test]
fn xpath_bare_double_slash_is_context_root() {
    // 内置 aafun 的 chapterRoads 就是 `//` —— 原实现报「空 XPath 步进」，整个源挂掉。
    // 现在应解析为「零步进 = 上下文本身」，即根节点为唯一"线路"。
    let d = parse_doc("<html><body><div class='x'><a href='/1'>ep</a></div></body></html>");
    let root = vec![d.tree.root().id()];
    let steps = parse_xpath("//").expect("`//` 应可解析");
    assert_eq!(steps.len(), 1);
    assert!(steps[0].is_empty(), "`//` 应解析为零步进（上下文本身）");
    let nodes = eval_nodes(&d, &root, "//").expect("`//` 应求值为节点");
    assert_eq!(nodes, root, "`//` 应返回上下文节点本身");
    // 以根为上下文时，aafun 的 chapterResult 仍能取到选集链接
    let links = eval_nodes(&d, &root, "//div[@class='x']/a").unwrap();
    assert_eq!(links.len(), 1);
}

#[test]
fn xpath_trailing_and_duplicate_separators_are_lenient() {
    let d = parse_doc("<html><body><div><span>x</span></div></body></html>");
    let root = vec![d.tree.root().id()];
    let base = eval_nodes(&d, &root, "//div").unwrap();
    assert_eq!(eval_nodes(&d, &root, "//div/").unwrap(), base, "末尾多写 / 应忽略");
    assert_eq!(eval_nodes(&d, &root, "//div//").unwrap(), base, "末尾多写 // 应忽略");
    // 相邻分隔符 //a///b 折叠成 //a/b（能解析就解析）
    assert_eq!(eval_nodes(&d, &root, "//div///span").unwrap().len(), 1);
}

#[test]
fn xpath_empty_union_branch_ignored_but_all_empty_errors() {
    let d = parse_doc("<html><body><p>a</p></body></html>");
    let root = vec![d.tree.root().id()];
    // 末尾多写 | → 空分支忽略
    assert_eq!(eval_nodes(&d, &root, "//p|").unwrap().len(), 1);
    // 全是空分支 / 空表达式 → 可诊断错误
    assert!(parse_xpath("|").is_err());
    assert!(parse_xpath("").is_err());
    assert!(parse_xpath("  |  | ").is_err());
}

#[test]
fn xpath_parent_axis_reports_diagnostic() {
    // 不支持的轴给**点名**的可诊断错误，而不是静默匹配不到
    let e = parse_xpath("//div/..").unwrap_err();
    assert!(e.contains(".."), "错误应点名 `..`：{e}");
    let e2 = parse_xpath("//div/ancestor::body").unwrap_err();
    assert!(e2.contains("ancestor::"), "错误应点名不支持的轴：{e2}");
}

#[test]
fn xpath_attr_step_rejects_garbage() {
    // `@attr` 混写谓词 / 路径不再被当成属性名静默失配
    assert!(parse_xpath("//a/@href[1]").is_err());
    assert!(parse_xpath("//a/@").is_err());
    // 正常属性步进仍可用
    assert!(parse_xpath("//a/@href").is_ok());
}

// ───────────────────── [lc-1608] 在线规则目录：单测（不触网） ─────────────────────

#[test]
fn catalog_parses_items_and_skips_bad_ones() {
    // 混入两条坏数据（非对象 / 缺 name），应被跳过，其余正常解析
    let text = r#"[
      {"name":"7sefun","version":"1.3","useNativePlayer":true,"author":"","lastUpdate":1786362131000},
      "not-an-object",
      {"version":"9.9"},
      {"name":"aafun","version":"1.2"}
    ]"#;
    let items = parse_catalog(text).unwrap();
    assert_eq!(items.len(), 2);
    assert_eq!(items[0].name, "7sefun");
    assert_eq!(items[0].version, "1.3");
    assert!(items[0].use_native_player);
    assert_eq!(items[0].last_update, 1786362131000);
    assert_eq!(items[1].name, "aafun");
    assert_eq!(items[1].version, "1.2");
}

#[test]
fn catalog_root_must_be_array() {
    assert!(parse_catalog(r#"{"name":"x"}"#).is_err());
    assert!(parse_catalog("not json").is_err());
}

#[test]
fn version_compare_three_cases() {
    // 可更新：远端更大
    assert!(remote_is_newer("1.2", "1.3"));
    assert!(remote_is_newer("1.2", "1.2.1")); // 缺段补 0 → 1.2.0 < 1.2.1
    assert!(remote_is_newer("1.9", "1.10")); // 逐段整数比较，非字典序
    // 不可更新：相等
    assert!(!remote_is_newer("1.2", "1.2"));
    assert!(!remote_is_newer("1.2", "1.2.0")); // 补齐后相等
    // 本地更高：远端更小
    assert!(!remote_is_newer("2.0", "1.9"));
    assert!(!remote_is_newer("1.2.1", "1.2"));
}

#[test]
fn version_compare_non_numeric_falls_back_to_inequality() {
    // 某段不是整数 → 无法按段比，退回「整体字符串不等」
    assert!(remote_is_newer("1.0", "1.0-beta"));
    assert!(!remote_is_newer("1.0-beta", "1.0-beta"));
}

/// 唯一的临时目录（无 tempfile 依赖）：用进程 id + 纳秒后缀，测试完清掉。
fn temp_dir(tag: &str) -> std::path::PathBuf {
    let nanos = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    std::env::temp_dir().join(format!("webrs-cat-test-{tag}-{}-{nanos}", std::process::id()))
}

#[tokio::test]
async fn install_then_update_writes_and_overwrites() {
    let dir = temp_dir("install");
    let v1 = json!({"name":"demo","version":"1.0","searchURL":"http://a/@keyword"});
    let v2 = json!({"name":"demo","version":"2.0","searchURL":"http://a/@keyword"});

    // 安装：写入并回传版本
    let r = write_rule_file(&dir, "demo", &v1, false).await.unwrap();
    assert_eq!(r["version"], "1.0");
    let p = dir.join("demo.json");
    assert!(p.exists());
    let saved: Value = serde_json::from_str(&std::fs::read_to_string(&p).unwrap()).unwrap();
    assert_eq!(saved["version"], "1.0");

    // 已存在时再安装（overwrite=false）→ 报错，且不覆盖
    assert!(write_rule_file(&dir, "demo", &v2, false).await.is_err());
    let saved: Value = serde_json::from_str(&std::fs::read_to_string(&p).unwrap()).unwrap();
    assert_eq!(saved["version"], "1.0");

    // 更新（overwrite=true）→ 覆盖成功
    let r = write_rule_file(&dir, "demo", &v2, true).await.unwrap();
    assert_eq!(r["version"], "2.0");
    let saved: Value = serde_json::from_str(&std::fs::read_to_string(&p).unwrap()).unwrap();
    assert_eq!(saved["version"], "2.0");

    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn write_rule_rejects_name_mismatch_and_missing_name() {
    let dir = temp_dir("mismatch");
    // 内容里的 name 与请求名不一致 → 拒绝（对齐 Kazumi）
    let bad = json!({"name":"other","version":"1.0"});
    assert!(write_rule_file(&dir, "demo", &bad, true).await.is_err());
    // 缺 name → 拒绝
    let noname = json!({"version":"1.0"});
    assert!(write_rule_file(&dir, "demo", &noname, true).await.is_err());
    // 目录里不应留下任何文件
    assert!(!dir.join("demo.json").exists());
    let _ = std::fs::remove_dir_all(&dir);
}

// ───────────────── [lc-1747] 常驻窗 / 嗅探体验 / 收割页复用 ─────────────────

/// dalvdm 的真实搜索规则字段（builtin_rules.json 原文），fixture 与其配套。
fn dalvdm_like_rule() -> Rule {
    serde_json::from_str(
        r#"{
        "name": "dalvdm-test",
        "baseURL": "https://www.sbdl.cc/",
        "searchURL": "https://www.sbdl.cc/index.php/vod/search.html?wd=@keyword",
        "searchList": "//div[contains(@class, 'myui-vodbox-content')]",
        "searchName": "//div[@class='card-info']//div[@class='title']",
        "searchResult": "//a[contains(@href, '/index.php/vod/detail/')]"
    }"#,
    )
    .unwrap()
}

/// 嗅探总预算锁 20s（用户反馈 40s 太久；`webrs-sniff-status` 的 timeout 语义与此一致），
/// 早退窗口必须显著小于总预算（否则早退没有意义）。
#[test]
fn sniff_timeout_locked_at_20s() {
    assert_eq!(SNIFF_TIMEOUT_SECS, 20);
    assert!(SNIFF_EARLY_EXIT_AFTER_SECS < SNIFF_TIMEOUT_SECS as f64);
}

/// [lc-1747] 早退启发式：load 完成 ≥8s + 零网络活动 + 零 iframe + 未命中才早退。
#[test]
fn sniff_early_exit_rules() {
    // 满足全部条件 → 早退
    assert!(sniff_early_exit(Some(8.0), 0, 0, false));
    assert!(sniff_early_exit(Some(11.5), 0, 0, false));
    // 还没 load 完成 / 不满 8s → 不早退
    assert!(!sniff_early_exit(None, 0, 0, false));
    assert!(!sniff_early_exit(Some(7.9), 0, 0, false));
    // 有任何网络活动（连非 m3u8 的请求都算播放器在跑）→ 不早退
    assert!(!sniff_early_exit(Some(30.0), 3, 0, false));
    // 页面里有 iframe（播放器 iframe 算动静，保守不早退——legacy 站播放器就在 iframe 里）
    assert!(!sniff_early_exit(Some(30.0), 0, 1, false));
    // 已命中直链 → 不早退（正常返回路径）
    assert!(!sniff_early_exit(Some(30.0), 0, 0, true));
}

/// 收割缓存：按 (规则, 关键词) 存取、一次性消费、大小写不敏感、空结果不缓存。
#[test]
fn harvest_cache_is_one_shot_and_keyed_by_keyword() {
    let items = vec![("少女终末旅行".into(), "https://x/1.html".into())];
    set_harvest_cache("harvest-rule", "少女", items);
    // 同 (rule, keyword) 第一次命中（规则名大小写不敏感，与 find_rule 同口径）
    let got = take_harvest_cache("Harvest-Rule", "少女").expect("应命中收割缓存");
    assert_eq!(got.len(), 1);
    assert_eq!(got[0].0, "少女终末旅行");
    // 一次性消费：第二次 miss（走网络路径）
    assert!(take_harvest_cache("harvest-rule", "少女").is_none());
    // 不同关键词 miss（收割缓存只对触发验证的那次搜索有效）
    set_harvest_cache("harvest-rule2", "少女", vec![("a".into(), "https://x".into())]);
    assert!(take_harvest_cache("harvest-rule2", "别的").is_none());
    // 空结果不缓存（harvest 侧"解析不出不缓存"的哨兵）
    set_harvest_cache("harvest-rule3", "k", vec![]);
    assert!(take_harvest_cache("harvest-rule3", "k").is_none());
}

/// 「收割页 = 搜索结果页」：dalvdm 真实搜索规则 + 结果页结构 → 直接解析出条目
/// （Kazumi tryParseHarvestedSearch 的对齐验证：验证通过后免一次整源重搜）。
#[test]
fn parse_search_items_from_harvested_result_page() {
    let rule = dalvdm_like_rule();
    let harvested = r#"<html><body>
      <div class="myui-vodbox-content"><div class="card-info">
        <div class="title">少女终末旅行</div>
        <a href="/index.php/vod/detail/1.html">看</a></div></div>
      <div class="myui-vodbox-content"><div class="card-info">
        <div class="title">少女☆歌剧</div>
        <a href="https://www.sbdl.cc/index.php/vod/detail/2.html">看</a></div></div>
      </body></html>"#;
    let items = parse_search_items(&rule, harvested).unwrap();
    assert_eq!(items.len(), 2);
    assert_eq!(items[0].0, "少女终末旅行");
    // 相对 href 对 baseURL 做 join
    assert_eq!(items[0].1, "https://www.sbdl.cc/index.php/vod/detail/1.html");
    // 绝对 URL 原样保留
    assert_eq!(items[1].1, "https://www.sbdl.cc/index.php/vod/detail/2.html");
}

/// 收割到的还是挑战页（dalvdm 真实 mac_msg_jump 结构）→ 解析为空 → 不缓存，
/// 随后的搜索照旧走网络（复用逻辑对失败形态零副作用）。
#[test]
fn parse_search_items_ignores_challenge_page() {
    let rule = dalvdm_like_rule();
    let challenge = r#"<html><body><div class="mac_msg_jump">
      <img class="mac_verify_img" src="/v"><input name="verify" type="text">
      <input class="verify_submit" type="submit"></div></body></html>"#;
    let items = parse_search_items(&rule, challenge).unwrap();
    assert!(items.is_empty(), "挑战页不应解析出搜索结果");
}

/// 嗅探脚本无参化哨兵：不含按任务替换的 LEGACY 开关（单例 initialization_script
/// 一次注入的前提），iframe 改走运行期状态由 Rust 侧消费。
/// [lc-1748] 同时钉死两个新增钩子：fetch 本体命中 + 隐藏窗静音（autoplay 出声）。
#[test]
fn sniff_script_is_task_agnostic() {
    let s = sniff_script(22348);
    assert!(!s.contains("__LEGACY__"), "嗅探脚本不得再带任务参数 LEGACY");
    assert!(!s.contains("emitRaw"), "iframe 不再由 JS 直接回传（改记录 __aniboxSniffIframe）");
    assert!(s.contains("__aniboxSniffIframe"), "应记录 iframe URL 供 legacy 任务消费");
    assert!(s.contains("__aniboxSniffNet"), "应维护网络活动计数供早退判定");
    assert!(s.contains("22348"), "beacon 端口应注入");
    // [lc-1748] fetch 钩子：调用时按 URL 命中（对齐 XHR.open）
    assert!(s.contains("window.fetch = function"), "fetch 本体应挂钩（部分播放器全走 fetch）");
    // [lc-1748] 静音：隐藏窗 autoplay 出声 = 用户听到的「有声音但播放器拉不起」
    assert!(s.contains("function quietMedia"), "应有媒体静音函数");
    assert!(s.contains("me[q].muted = true"), "静音应写 muted");
    assert!(s.contains("me[q].pause()"), "静音应暂停在播媒体");
}

/// [lc-1748] 播放阶段 Referer 口径：只有规则**显式配置** referer 才下发，
/// 不用 baseURL 兜底（对齐 Kazumi 播放头；防盗链 CDN 空 Referer 放行、
/// 陌生 Referer 拒绝）。
#[test]
fn play_referer_only_when_rule_configured() {
    let mut rule = dalvdm_like_rule();
    // 未配置：空（哪怕 baseURL 存在）
    rule.referer = String::new();
    assert_eq!(play_referer(&rule), "");
    // 显式配置：原样下发（trim）
    rule.referer = " https://m.ezdmw.org/ ".into();
    assert_eq!(play_referer(&rule), "https://m.ezdmw.org/");
}

/// 页面请求 Referer（rule_referer）与播放 Referer（play_referer）口径分家：
/// 前者 baseURL 兜底（对齐 Kazumi rule_engine 的页面请求），后者不兜底。
#[test]
fn rule_referer_defaults_but_play_referer_does_not() {
    let rule = dalvdm_like_rule(); // baseURL=https://www.sbdl.cc/，referer 未配
    assert_eq!(rule_referer(&rule), "https://www.sbdl.cc/");
    assert_eq!(play_referer(&rule), "");
}

// ───────── [lc-1752] delimited 选集（苹果CMS 采集源） ─────────

/// 量子资源「凡人修仙传2020」detail 响应的真实形态（截段，多线路 + 大量分集）。
#[test]
fn delimited_parses_maccms_play_url() {
    let names = "lzm3u8$$$ykyun";
    let episodes = "第01集$https://v.cdnlz21.com/a/index.m3u8#第02集$https://vip.lz-cdn3.com/b/index.m3u8$$$第01集$https://ykyun.com/1.mp4";
    let roads = parse_delimited_roads(names, episodes, "$$$", "#", "$");
    assert_eq!(roads.len(), 2);
    assert_eq!(roads[0].0, "lzm3u8");
    assert_eq!(roads[0].1.len(), 2);
    assert_eq!(roads[0].1[0], ("第01集".into(), "https://v.cdnlz21.com/a/index.m3u8".into()));
    assert_eq!(roads[1].0, "ykyun");
    assert_eq!(roads[1].1.len(), 1);
}

/// 脏数据容忍：缺字段分隔符的条目、空段、无名条目（回退「第N集」）、
/// 空线路整体跳过、线路名数量不匹配按索引兜底。
#[test]
fn delimited_tolerates_dirty_input() {
    let episodes = "第1集$ok1.m3u8##坏条目无分隔符#$ok2.m3u8";
    let roads = parse_delimited_roads("", episodes, "$$$", "#", "$");
    assert_eq!(roads.len(), 1);
    assert_eq!(roads[0].0, "线路 1"); // names 空 → 兜底
    assert_eq!(roads[0].1.len(), 2);
    assert_eq!(roads[0].1[0].0, "第1集");
    assert_eq!(roads[0].1[1].0, "第2集"); // 无名条目回退按序号
    assert_eq!(roads[0].1[1].1, "ok2.m3u8");

    // 第二条线路全是坏条目 → 只剩一条线路
    let eps2 = "第1集$ok.m3u8$$$坏条目";
    let roads2 = parse_delimited_roads("线路A$$$线路B", eps2, "$$$", "#", "$");
    assert_eq!(roads2.len(), 1);
    assert_eq!(roads2[0].0, "线路A");

    // 空串 / 分隔符为空：返回空
    assert!(parse_delimited_roads("", "", "$$$", "#", "$").is_empty());
    assert!(parse_delimited_roads("a$b", "x", "", "#", "$").is_empty());
}

/// delimited 规则 JSON 按新字段反序列化（分隔符缺省对齐 Kazumi 的 $$$/#/$）。
#[test]
fn delimited_chapter_config_deserializes() {
    let cfg: ApiChapterConfig = serde_json::from_str(
        r#"{
            "request": {"method":"GET","url":"https://cj.lziapi.com/api.php/provide/vod","query":{"ac":"detail","ids":"@source"}},
            "format": "delimited",
            "roadNamesPath": "$.list[*].vod_play_from",
            "roadEpisodesPath": "$.list[*].vod_play_url"
        }"#,
    )
    .unwrap();
    assert_eq!(cfg.format, "delimited");
    assert_eq!(cfg.road_names_path, "$.list[*].vod_play_from");
    assert_eq!(cfg.road_episodes_path, "$.list[*].vod_play_url");
    assert_eq!(cfg.road_separator, "$$$");
    assert_eq!(cfg.episode_separator, "#");
    assert_eq!(cfg.field_separator, "$");
}

/// 采集源 detail 真实响应 → json_path 取打包串 → delimited 拆分 全链路（纯逻辑段）。
#[test]
fn delimited_end_to_end_from_fixture() {
    let body = r#"{"code":1,"list":[{"vod_id":397,"vod_name":"凡人修仙传2020",
        "vod_play_from":"lzm3u8","vod_play_url":"第01集$https://v.cdnlz21.com/648/index.m3u8#第02集$https://vip.lz-cdn3.com/1032/index.m3u8"}]}"#;
    let v: Value = serde_json::from_str(body).unwrap();
    let names = json_path_str(&v, "$.list[*].vod_play_from").unwrap();
    let episodes = json_path_str(&v, "$.list[*].vod_play_url").unwrap();
    assert_eq!(names, "lzm3u8");
    let roads = parse_delimited_roads(&names, &episodes, "$$$", "#", "$");
    assert_eq!(roads.len(), 1);
    assert_eq!(roads[0].1.len(), 2);
    assert!(roads[0].1[0].1.ends_with("index.m3u8"));
}

/// 媒体直链短路：.m3u8/.mp4/.flv 后缀（带 query 也认），页面/分片路径不误判。
#[test]
fn media_direct_url_short_circuit() {
    assert!(is_media_direct_url("https://v.cdnlz21.com/a/index.m3u8"));
    assert!(is_media_direct_url("https://x.com/v.mp4?sign=abc"));
    assert!(is_media_direct_url("http://x.com/v.FLV"));
    assert!(!is_media_direct_url("https://www.7sefun.com/search?q=1"));
    assert!(!is_media_direct_url("https://x.com/v.m3u8.ts")); // ts 分片不是完整媒体
    assert!(!is_media_direct_url("https://x.com/play/index.html"));
}

/// [lc-1755] 存储分家路由：delimited → 采集源目录；xpath/api+nested → Kazumi 规则目录。
#[test]
fn maccms_rule_routing_by_content() {
    let maccms: Value = serde_json::from_str(
        r#"{"name":"量子资源","chapterMode":"api","chapterApiConfig":{"format":"delimited","roadEpisodesPath":"$.list[*].vod_play_url"}}"#,
    )
    .unwrap();
    assert!(is_maccms_rule(&maccms));
    let kazumi_xpath: Value =
        serde_json::from_str(r#"{"name":"7sefun","searchMode":"xpath","searchList":"//div"}"#)
            .unwrap();
    assert!(!is_maccms_rule(&kazumi_xpath));
    let kazumi_api_nested: Value = serde_json::from_str(
        r#"{"name":"mutefun","searchMode":"api","chapterMode":"api","chapterApiConfig":{"format":"nested","roadsPath":"$.data.roads[*]"}}"#,
    )
    .unwrap();
    assert!(!is_maccms_rule(&kazumi_api_nested));
}

/// [lc-1757] 目录条目 → 完整 delimited 规则（在线安装用模板，与前端「＋ 采集源」同构）。
#[test]
fn maccms_rule_from_catalog_item() {
    let it = MaccmsCatalogItem {
        name: "量子资源".into(),
        version: "1.0.0".into(),
        api: "https://cj.lziapi.com/api.php/provide/vod/".into(),
        referer: " ".into(),
    };
    let r = maccms_rule_from_item(&it);
    assert_eq!(r["name"], "量子资源");
    assert_eq!(r["baseURL"], "https://cj.lziapi.com");
    assert_eq!(r["chapterApiConfig"]["format"], "delimited");
    assert_eq!(r["chapterApiConfig"]["request"]["query"]["ids"], "@source");
    assert_eq!(r["searchApiConfig"]["request"]["query"]["wd"], "@keyword");
    // 生成的规则能被 Rule 结构反序列化（落盘后可读回），且判定为采集源
    let rule: Rule = serde_json::from_value(r).unwrap();
    assert_eq!(rule.name, "量子资源");
    assert!(rule
        .chapter_api_config
        .as_ref()
        .map(|c| c.format.eq_ignore_ascii_case("delimited"))
        .unwrap_or(false));
}
