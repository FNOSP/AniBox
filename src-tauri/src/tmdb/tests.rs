use super::{
    aired_episodes, auth_params, build_image_pool, get_json, pick_hero_path, pick_title_logos,
    quarter_bounds, today_ymd, DEFAULT_ENDPOINTS,
};
use serde_json::json;

/// 默认主图挑选规则（离线、零网络）：默认为 TMDB 首张图片。
/// 优先取顶层主图字段（backdrop_path / poster_path）；顶层缺失时取 images 列表首张非空项，
/// 避免因面积并列取到列表末尾的冷门图。
#[test]
fn hero_path_picks_tmdb_primary_first_then_list_first() {
    let d = json!({
        "backdrop_path": "/primary-bd.jpg",
        "poster_path": "/primary-poster.jpg",
        "images": {
            "backdrops": [
                {"file_path": "/first-bd.jpg", "width": 1920, "height": 1080},
                {"file_path": "/big-3840x2160.jpg", "width": 3840, "height": 2160}
            ],
            "posters": [
                {"file_path": "/p-first.jpg", "width": 1000, "height": 1500},
                {"file_path": "/p-last.jpg", "width": 2000, "height": 3000}
            ]
        }
    });
    assert_eq!(pick_hero_path(&d, "backdrops", "backdrop_path"), "/primary-bd.jpg");
    assert_eq!(pick_hero_path(&d, "posters", "poster_path"), "/primary-poster.jpg");
    assert_ne!(pick_hero_path(&d, "backdrops", "backdrop_path"), "/primary-poster.jpg");

    // 顶层缺失时取 images 首张非空图（绝不取末尾图）
    let no_primary = json!({
        "images": {
            "backdrops": [
                {"file_path": "", "width": 3840, "height": 2160},
                {"file_path": "/first-valid.jpg", "width": 1920, "height": 1080},
                {"file_path": "/last-valid.jpg", "width": 3840, "height": 2160}
            ],
            "posters": [
                {"file_path": "/p-1.jpg", "width": 1000, "height": 1500},
                {"file_path": "/p-2.jpg", "width": 2000, "height": 3000}
            ]
        }
    });
    assert_eq!(pick_hero_path(&no_primary, "backdrops", "backdrop_path"), "/first-valid.jpg");
    assert_eq!(pick_hero_path(&no_primary, "posters", "poster_path"), "/p-1.jpg");
}

/// 艺术图候选池：默认首图置顶且不去重丢失，其余保留 TMDB 原序并过滤极小宽图。
#[test]
fn image_pool_keeps_primary_first_and_dedupes() {
    let d = json!({
        "backdrop_path": "/main.jpg",
        "images": {
            "backdrops": [
                {"file_path": "/alt1.jpg", "width": 3840, "height": 2160},
                {"file_path": "/main.jpg", "width": 1920, "height": 1080},
                {"file_path": "/tiny.jpg", "width": 200, "height": 112},
                {"file_path": "/alt2.jpg", "width": 1920, "height": 1080}
            ]
        }
    });
    let pool = build_image_pool(&d, "backdrops", "/main.jpg", Some(400));
    assert_eq!(pool, vec!["/main.jpg", "/alt1.jpg", "/alt2.jpg"]);
}

/// 回退链：顶层主图存在 → 直接返回；顶层缺失且列表空/全空 → 返回空串（前端回退飞牛）。
#[test]
fn hero_path_falls_back_to_single_then_empty() {
    // ① 没有 images → 用主图字段
    let d = json!({"backdrop_path": "/only.jpg"});
    assert_eq!(pick_hero_path(&d, "backdrops", "backdrop_path"), "/only.jpg");

    // ② images 是空数组 → 用主图字段
    let d = json!({"backdrop_path": "/only.jpg", "images": {"backdrops": []}});
    assert_eq!(pick_hero_path(&d, "backdrops", "backdrop_path"), "/only.jpg");

    // ③ 列表里全是空 file_path → 用主图字段（不能选中空串）
    let d = json!({
        "backdrop_path": "/only.jpg",
        "images": {"backdrops": [{"file_path": "", "width": 9999, "height": 9999}]}
    });
    assert_eq!(pick_hero_path(&d, "backdrops", "backdrop_path"), "/only.jpg");

    // ④ 两边都没有 → 空串（前端回退飞牛）
    let d = json!({});
    assert_eq!(pick_hero_path(&d, "backdrops", "backdrop_path"), "");
    let d = json!({"images": {"backdrops": []}});
    assert_eq!(pick_hero_path(&d, "backdrops", "backdrop_path"), "");
}

/// [lc-2385] 标题 Logo 挑选：**至少要有，不能为空**（用户明确要求）。
/// 起因：「冷淡的佐藤同学只对我撒娇」TMDB 明明有 logo，轮播却退成文字标题 ——
/// 因为原实现只认飞牛自带的 logos 字段，飞牛没有就永久空白、没有任何兜底。
#[test]
fn title_logo_prefers_zh_then_area() {
    // 中文优先：即使英文那张更大，也选中文
    let d = json!({"images": {"logos": [
        {"file_path": "/en-big.png", "iso_639_1": "en", "width": 2000, "height": 400},
        {"file_path": "/zh-small.png", "iso_639_1": "zh", "width": 430, "height": 71}
    ]}});
    let (primary, alt) = pick_title_logos(&d);
    assert_eq!(primary, "/zh-small.png");
    // alt 必须与 primary **语种不同**（供「中文版是白字、浅色主题」时兜底）
    assert_eq!(alt, "/en-big.png");

    // 同语种内按面积挑最大（把大的放后面，取首位的错误实现会失败）
    let d = json!({"images": {"logos": [
        {"file_path": "/zh-small.png", "iso_639_1": "zh", "width": 100, "height": 20},
        {"file_path": "/zh-big.png", "iso_639_1": "zh", "width": 800, "height": 160}
    ]}});
    assert_eq!(pick_title_logos(&d).0, "/zh-big.png");
}

/// [lc-2390] **已播出集数**口径：多季要累加前面各季，绝不只取本季集号。
/// 这条是「更新至 N 集」的全部正确性来源，必须离线钉死（真机验证要联网 + 密钥）。
#[test]
fn aired_episodes_accumulates_previous_seasons() {
    // 单季连载中：第 1 季播到第 7 集 → 7（不是总集数 12）
    let d = json!({
        "number_of_episodes": 12,
        "seasons": [{"season_number": 1, "episode_count": 12}],
        "last_episode_to_air": {"season_number": 1, "episode_number": 7}
    });
    assert_eq!(aired_episodes(&d), 7, "连载中应报已播集数，而不是全剧总集数");

    // 多季：第 1 季 12 集已完结 + 第 2 季播到第 3 集 → 15（只取 3 是本季口径，错）
    let d = json!({
        "seasons": [
            {"season_number": 1, "episode_count": 12},
            {"season_number": 2, "episode_count": 12}
        ],
        "last_episode_to_air": {"season_number": 2, "episode_number": 3}
    });
    assert_eq!(aired_episodes(&d), 15);

    // 特别篇（season_number 0）不计入正片累计
    let d = json!({
        "seasons": [
            {"season_number": 0, "episode_count": 3},
            {"season_number": 1, "episode_count": 13}
        ],
        "last_episode_to_air": {"season_number": 2, "episode_number": 2}
    });
    assert_eq!(aired_episodes(&d), 15, "特别篇不应算进正片集数");

    // 未开播 / 电影 / 字段缺失 → 0（前端据此不显示集数标签，绝不显示「更新至 0 集」）
    assert_eq!(aired_episodes(&json!({"last_episode_to_air": null})), 0);
    assert_eq!(aired_episodes(&json!({})), 0);
    assert_eq!(aired_episodes(&json!({"last_episode_to_air": {"season_number": 1}})), 0);
}

/// [lc-2385] 没有中文 logo 时**必须退回其它语种**，绝不能返回空（「至少要有」）。
#[test]
fn title_logo_falls_back_to_other_language() {
    // 只有英文 → primary 就用英文，不能是空串
    let d = json!({"images": {"logos": [
        {"file_path": "/only-en.png", "iso_639_1": "en", "width": 500, "height": 100}
    ]}});
    let (primary, _alt) = pick_title_logos(&d);
    assert_eq!(primary, "/only-en.png", "只有非中文 logo 时也必须返回它，不能为空");

    // 真正没有任何 logo 时才空串（此时前端回退文字标题，是正确的降级）
    let d = json!({"images": {"logos": []}});
    assert_eq!(pick_title_logos(&d).0, "");
    let d = json!({});
    assert_eq!(pick_title_logos(&d).0, "");

    // 空 file_path 的项必须被跳过，不能当成有效 logo
    let d = json!({"images": {"logos": [
        {"file_path": "", "iso_639_1": "zh", "width": 999, "height": 999},
        {"file_path": "/real.png", "iso_639_1": "en", "width": 10, "height": 10}
    ]}});
    assert_eq!(pick_title_logos(&d).0, "/real.png");
}

/// 标题 Logo 优先选取横版，没有横版时直接回退选用竖版。
#[test]
fn title_logo_prefers_landscape_then_falls_back_to_portrait() {
    // 1. 即使竖版中文面积大得多，也优先选横版（避免大竖条撑坏横幅主舞台）
    let d = json!({"images": {"logos": [
        {"file_path": "/zh-vertical-huge.png", "iso_639_1": "zh", "width": 600, "height": 1000},
        {"file_path": "/zh-landscape.png", "iso_639_1": "zh", "width": 500, "height": 160}
    ]}});
    assert_eq!(pick_title_logos(&d).0, "/zh-landscape.png");

    // 2. 中文只有竖版、英文有横版 → 优先选横版
    let d = json!({"images": {"logos": [
        {"file_path": "/zh-vertical.png", "iso_639_1": "zh", "width": 400, "height": 800},
        {"file_path": "/en-landscape.png", "iso_639_1": "en", "width": 600, "height": 180}
    ]}});
    assert_eq!(pick_title_logos(&d).0, "/en-landscape.png");

    // 3. 标准宽横版（>=1.35）优先于近方轻横版（1.0~1.35）
    let d = json!({"images": {"logos": [
        {"file_path": "/zh-near-square.png", "iso_639_1": "zh", "width": 900, "height": 800},
        {"file_path": "/zh-wide.png", "iso_639_1": "zh", "width": 600, "height": 200}
    ]}});
    assert_eq!(pick_title_logos(&d).0, "/zh-wide.png");

    // 4. 全部都是竖版（无任何横版）→ 直接回退选用竖版（中文优先 → 面积降序）
    let d = json!({"images": {"logos": [
        {"file_path": "/en-vertical-big.png", "iso_639_1": "en", "width": 800, "height": 1200},
        {"file_path": "/zh-vertical-small.png", "iso_639_1": "zh", "width": 300, "height": 600},
        {"file_path": "/zh-vertical-big.png", "iso_639_1": "zh", "width": 500, "height": 900}
    ]}});
    assert_eq!(pick_title_logos(&d).0, "/zh-vertical-big.png");

    // 5. 缺少 width/height 但带 aspect_ratio 时同样准确识别横版
    let d = json!({"images": {"logos": [
        {"file_path": "/portrait-ratio.png", "iso_639_1": "zh", "aspect_ratio": 0.6},
        {"file_path": "/landscape-ratio.png", "iso_639_1": "zh", "aspect_ratio": 2.4}
    ]}});
    assert_eq!(pick_title_logos(&d).0, "/landscape-ratio.png");
}

/// 回退判定（不触网）：人物接口仅「镜像 404」允许回退直连；401/403 等明确拒绝不直连。
/// 网络/超时/5xx/429 的降级由 get_json 内部处理（镜像成功时不会触碰官方域）。
#[test]
fn person_fallback_only_on_mirror_404() {
    assert!(super::is_mirror_404("镜像请求失败（HTTP 404）：Not Found"));
    assert!(!super::is_mirror_404("镜像请求失败（HTTP 401）：bad_signature"));
    assert!(!super::is_mirror_404("镜像请求失败（HTTP 403）：forbidden"));
    assert!(!super::is_mirror_404("所有镜像端点均不可达（最后：timeout）"));
}

/// 静态断言（不触网）：默认路径必须是**镜像**，绝不能是上游官方域名
/// （api.themoviedb.org 只允许出现在降级直连常量 DIRECT_API 里）。
#[test]
fn default_endpoint_is_mirror_not_upstream() {
    let eps =
        crate::mirror_sign::resolve_endpoints("FNTV_TMDB_ENDPOINT_UNSET_XYZ", DEFAULT_ENDPOINTS);
    assert_eq!(eps[0], "https://tmdb.690075.xyz");
    assert!(eps.iter().all(|e| !e.contains("api.themoviedb.org")));
    assert!(!DEFAULT_ENDPOINTS.contains("api.themoviedb.org"));
}

/// 降级直连的 key 形态分派（不触网）：v4 JWT → Bearer 头；v3 → api_key query。
/// v3 分支在本机没有可用的 v3 key，**没法真机覆盖**，所以由这条单元测试钉住
/// （缺了它就只剩 v4 一条被真机验过）。
#[test]
fn auth_params_splits_v4_jwt_from_v3_key() {
    let (q, h) = auth_params("eyJhbGciOiJIUzI1NiJ9.eyJzY29wZSI6ImFwaSJ9.sig");
    assert!(q.is_empty(), "v4 不应带 query 参数");
    assert_eq!(h.len(), 1);
    assert_eq!(h[0].0, "Authorization");
    assert!(h[0].1.starts_with("Bearer "), "v4 必须走 Bearer 头");

    let (q, h) = auth_params("0123456789abcdef0123456789abcdef");
    assert!(h.is_empty(), "v3 不应带 Authorization 头");
    assert_eq!(q.len(), 1);
    assert_eq!(q[0].0, "api_key");
    assert_eq!(q[0].1, "0123456789abcdef0123456789abcdef");
}

/// 日期算术（**不触网**）：往返自洽 + 已知锚点 + 季度边界。
/// 钉住的是"当季/下季窗口"这唯一一处日期逻辑：跨年（Q4→次 Q1）、季度分档（1/4/7/10）、
/// 以及大月 31 天与闰年 2 月的真实长度（30/31 写死在这里会静默多／少一天）。
#[test]
fn date_math_and_quarter_bounds() {
    // 锚点：1970-01-01 = 第 0 天；往返在含闰日的一段上自洽
    assert_eq!(super::civil_from_days(0), (1970, 1, 1));
    let a = super::days_from_civil(2024, 1, 1);
    let b = super::days_from_civil(2024, 3, 1);
    assert_eq!(b - a, 60, "2024 是闰年，1/1→3/1 应为 60 天");
    for z in a..b {
        let (y, m, d) = super::civil_from_days(z);
        assert_eq!(super::days_from_civil(y, m, d), z, "往返应自洽：{z}");
    }

    assert_eq!(quarter_bounds(2026, 10, false), ("2026-10-01".into(), "2026-12-31".into()));
    assert_eq!(quarter_bounds(2026, 10, true), ("2027-01-01".into(), "2027-03-31".into()));
    assert_eq!(quarter_bounds(2026, 12, true), ("2027-01-01".into(), "2027-03-31".into()));
    assert_eq!(quarter_bounds(2026, 1, false), ("2026-01-01".into(), "2026-03-31".into()));
    assert_eq!(quarter_bounds(2024, 1, false), ("2024-01-01".into(), "2024-03-31".into()));
    assert_eq!(quarter_bounds(2026, 7, false), ("2026-07-01".into(), "2026-09-30".into()));
    // 4 月/11 月是 30 天（写死 31 会多取/少取一天）
    assert_eq!(quarter_bounds(2026, 4, false), ("2026-04-01".into(), "2026-06-30".into()));

    // today_ymd 必须是可解析的 YYYY-MM-DD（discover 的日期窗口直接吃这个字符串）
    let t = today_ymd();
    assert_eq!(t.len(), 10);
    assert!(super::parse_ymd(&t).is_some(), "today_ymd 应可解析：{t}");
}

/// 真机冒烟（**默认忽略**）：发现页两条取数链打真镜像。跑法：
///   FNTV_TMDB_SECRET=<值> cargo test --lib tmdb::tests::live_mirror_discover -- --ignored --nocapture
#[tokio::test]
#[ignore = "live network + FNTV_TMDB_SECRET required"]
async fn live_mirror_discover_season_and_upcoming() {
    // 当季：窗口形态必须成立（gte ≤ lte、都是 YYYY-MM-DD）
    let s = super::tmdb_discover(serde_json::json!({"mode":"season","mediaType":"tv","season":"current"}))
        .await
        .expect("当季热门应成功");
    let gte = s["gte"].as_str().unwrap_or("").to_string();
    let lte = s["lte"].as_str().unwrap_or("").to_string();
    assert_eq!(gte.len(), 10, "gte 应是日期：{gte}");
    assert!(gte <= lte, "gte 不应晚于 lte：{gte} .. {lte}");
    println!("season items={} total={}", s["items"].as_array().map(|a| a.len()).unwrap_or(0), s["total"]);

    // 即将播出：**这条断言就是钉住那个坑** —— 一旦有人把 vote_count.gte 也加上，未开播条目
    // （vote_count=0）会被整片滤掉，这里立刻变空。
    let u = super::tmdb_discover(serde_json::json!({"mode":"upcoming"}))
        .await
        .expect("即将播出应成功");
    let n = u["items"].as_array().map(|a| a.len()).unwrap_or(0);
    assert!(n > 0, "即将播出不应为空（带 vote_count.gte 会滤空）: {u}");

    // 电影口味同一条命令
    let m = super::tmdb_discover(serde_json::json!({"mode":"season","mediaType":"movie"}))
        .await
        .expect("电影当季应成功");
    assert_eq!(m["mediaType"].as_str(), Some("movie"));

    // [lc-1577] 热门（全时段）：非空、无日期窗口、条目带题材
    let p = super::tmdb_discover(serde_json::json!({"mode":"popular","mediaType":"tv"}))
        .await
        .expect("热门应成功");
    let pn = p["items"].as_array().map(|a| a.len()).unwrap_or(0);
    assert!(pn > 0, "热门不应为空: {p}");
    assert_eq!(p["gte"].as_str(), Some(""), "热门不得带日期窗口: {p}");
    let with_genres = p["items"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|it| it["genres"].as_array().map(|g| !g.is_empty()).unwrap_or(false))
        .count();
    assert!(with_genres > 0, "热门条目应至少一条带题材: {p}");

    // [lc-1577] 搜索：真实 TMDB 搜索，返回同一套 item 形状（含 genres）
    let q = super::tmdb_search(serde_json::json!({"query":"三体","mediaType":"tv"}))
        .await
        .expect("搜索应成功");
    assert_eq!(q["query"].as_str(), Some("三体"));
    let qn = q["items"].as_array().map(|a| a.len()).unwrap_or(0);
    assert!(qn > 0, "搜索「三体」应有结果: {q}");
    assert!(q["items"][0].get("genres").is_some(), "搜索结果也应有 genres 字段: {q}");
    // 空查询不请求、直接空结果
    let e = super::tmdb_search(serde_json::json!({"query":"  "}))
        .await
        .expect("空查询应成功返回空");
    assert_eq!(e["items"].as_array().map(|a| a.len()).unwrap_or(9), 0, "空查询应回空: {e}");
}

/// 真机冒烟（**默认忽略**，不进 CI）：带 FNTV_TMDB_SECRET 直打 tmdb 镜像，
/// 验证「共享签名 + 请求构造 + JSON 解析」整链在真实链路上成立。
/// 手动跑：FNTV_TMDB_SECRET=<值> cargo test --lib tmdb -- --ignored --nocapture
#[tokio::test]
#[ignore = "live network + FNTV_TMDB_SECRET required"]
async fn live_mirror_get_configuration() {
    let v = get_json("/3/configuration?language=zh-CN")
        .await
        .expect("live mirror GET /3/configuration 应成功");
    assert!(v.get("images").is_some(), "configuration 应含 images 段");
}

/// 真机冒烟（**默认忽略**）：走**真实生产路径**——中文标题经 urlencoding 编码进搜索 query、
/// 详情的 append_to_response / include_image_language 都含**逗号**——验证「签名串取自解析后的
/// Url」在含中文百分号转义与逗号的 query 上不漂移（这是签名路径最容易翻车的编码差异）。
/// 手动跑：FNTV_TMDB_SECRET=<值> cargo test --lib tmdb -- --ignored --nocapture
#[tokio::test]
#[ignore = "live network + FNTV_TMDB_SECRET required"]
async fn live_mirror_detail_with_cjk_and_comma_query() {
    let search = format!(
        "/3/search/tv?query={}&language=zh-CN&first_air_date_year=2014",
        urlencoding::encode("画江湖之不良人")
    );
    let sr = get_json(&search).await.expect("搜索应成功");
    let id = sr
        .pointer("/results/0/id")
        .and_then(|v| v.as_i64())
        .expect("搜索结果应含 id");
    let detail = format!(
        "/3/tv/{id}?language=zh-CN&append_to_response=credits,external_ids,images\
         &include_image_language=zh-CN,en,null"
    );
    let d = get_json(&detail).await.expect("详情应成功");
    assert_eq!(d.get("id").and_then(|v| v.as_i64()), Some(id));
}

/// 降级链真机检查（**默认忽略**）：先把 FNTV_TMDB_ENDPOINT 指向一个不可达地址模拟镜像故障，
/// 预期日志出现「[tmdb] 镜像不可用，降级直连（用户 key）」，随后按直连结果成败（断网/被墙时
/// 报错也必须点明已尝试降级）。跑法：
///   FNTV_TMDB_ENDPOINT=http://127.0.0.1:9 cargo test --lib tmdb -- --ignored live_fallback --nocapture
#[tokio::test]
#[ignore = "needs FNTV_TMDB_ENDPOINT pointed at an unreachable host"]
async fn live_fallback_attempts_direct() {
    match get_json("/3/configuration?language=zh-CN").await {
        Ok(v) => assert!(v.get("images").is_some(), "降级直连应拿到 configuration"),
        Err(e) => assert!(e.contains("降级直连"), "错误应点明已尝试降级：{e}"),
    }
}

/// 缺密钥降级（**默认忽略**）：**必须先把 FNTV_TMDB_SECRET 置空**再跑，验证「缺密钥」不再直接失败
/// （旧行为：Fatal → 整个 TMDB 功能死掉，比改造前还糟），而是按「镜像不可用」降级直连。
/// 断言对有无个人 key 都成立：有 key 且直连通 → Ok；直连不通/无 key → 错误里必须点明已尝试降级。
/// 跑法（Git Bash）：
///   FNTV_TMDB_SECRET=" " cargo test --lib tmdb::tests::live_missing_secret_falls_back -- --ignored --nocapture
#[tokio::test]
#[ignore = "live network; run with FNTV_TMDB_SECRET blanked"]
async fn live_missing_secret_falls_back() {
    match get_json("/3/configuration?language=zh-CN").await {
        Ok(v) => assert!(v.get("images").is_some(), "降级直连应拿到 configuration"),
        Err(e) => assert!(e.contains("降级直连"), "错误应点明已尝试降级：{e}"),
    }
}

/* ────────── [lc-128] 静态断言（不触网）：语言参数 / 429 分类 / trim_id 锚点 ────────── */

/// 所有请求路径都必须**显式**带语言参数（镜像已不再注入 zh-CN）。
/// 这条是"以后新增端点又漏了 language"的哨兵：漏了就在这里红。
#[test]
fn every_request_path_carries_explicit_language() {
    let sp = super::search_path("tv", "画江湖之不良人", "2014");
    assert!(sp.starts_with("/3/search/tv?query="), "{sp}");
    assert!(sp.contains("language=zh-CN"), "搜索必须显式带 language：{sp}");

    let dp = super::detail_path("tv", 1399, "credits,images,videos");
    assert!(dp.starts_with("/3/tv/1399?"), "{dp}");
    assert!(dp.contains("language=zh-CN"), "详情必须显式带 language：{dp}");
    assert!(dp.contains("include_image_language=zh-CN,zh,en,ja,ko,null"), "图片语言：{dp}");
    assert!(
        dp.contains("include_video_language=zh-CN,en,ja,null"),
        "视频语言（不然预告片会被 zh-CN 滤空）：{dp}"
    );

    let cp = super::credits_path("movie", 550);
    assert!(cp.contains("language=zh-CN"), "演员表必须显式带 language：{cp}");
    assert!(cp.contains("append_to_response=credits"), "{cp}");
    // 剧集要 aggregate_credits（带 roles[].episode_count）
    assert!(super::credits_path("tv", 1399).contains("aggregate_credits"));

    let fp = super::find_path("tt325158");
    assert!(fp.contains("external_source=imdb_id"), "{fp}");
    assert!(fp.contains("language=zh-CN"), "find 也要带 language：{fp}");

    let dpc = super::discover_path("tv", "first_air_date.gte", "2026-10-01", "first_air_date.lte", "2026-12-31", true, 1);
    assert!(dpc.contains("language=zh-CN"), "发现页必须显式带 language：{dpc}");
    assert!(dpc.contains("vote_count.gte=5"), "{dpc}");
    // 即将播出**不能**带 vote_count.gte（未开播条目 vote_count=0 会被滤空）
    let up = super::discover_path("tv", "first_air_date.gte", "2026-10-12", "", "", false, 1);
    assert!(!up.contains("vote_count.gte"), "即将播出不得带 vote_count：{up}");

    // [lc-1577] 热门：显式 language + vote_count 下限 + **无日期窗口**
    let pop = super::popular_path("tv", 1);
    assert!(pop.contains("language=zh-CN"), "热门必须显式带 language：{pop}");
    assert!(pop.contains("vote_count.gte=100"), "{pop}");
    assert!(
        !pop.contains("first_air_date") && !pop.contains("primary_release_date"),
        "热门不得带日期窗口：{pop}"
    );

    // [lc-1600] 游客「最近热门」：trending 周榜 + 显式 language（响应与 discover 同形，复用 payload）
    let tr = super::trending_path("tv");
    assert_eq!(tr, "/3/trending/tv/week?language=zh-CN", "{tr}");
}

/// [lc-1577] 热门路径：全时段（无日期窗口）+ 页码透传
#[test]
fn popular_path_has_no_date_window() {
    let p = super::popular_path("movie", 3);
    assert!(p.starts_with("/3/discover/movie?sort_by=popularity.desc"), "{p}");
    assert!(p.contains("page=3"), "{p}");
}

/// [lc-1604] 最近热门番剧路径：动画题材 + 日本原作语言 + **近半年窗口** + vote_count 下限 + 显式 language
#[test]
fn anime_path_has_anime_filters() {
    let p = super::anime_path("2026-04-19", 1);
    assert!(p.contains("with_genres=16"), "必须限定动画题材：{p}");
    assert!(p.contains("with_original_language=ja"), "必须限定日本原作：{p}");
    assert!(p.contains("first_air_date.gte=2026-04-19"), "必须带近半年窗口下界：{p}");
    assert!(!p.contains("first_air_date.lte"), "不得带上界：{p}");
    assert!(p.contains("vote_count.gte=50"), "{p}");
    assert!(p.contains("language=zh-CN"), "必须显式带 language：{p}");
}

/// [lc-1577] `genre_ids` → 中文题材名：已知 id 映射、**保序去重**、未知 id 丢弃（不编名字）
#[test]
fn genre_ids_map_to_chinese_names() {
    let v = serde_json::json!([18, 80, 99999, 80, 10765]);
    assert_eq!(super::genre_names(Some(&v)), vec!["剧情", "犯罪", "科幻奇幻"]);
    // 非数字 / null 项：跳过、不 panic
    let bad = serde_json::json!(["x", null, 16]);
    assert_eq!(super::genre_names(Some(&bad)), vec!["动画"]);
    // 缺字段 / 非数组：空
    assert!(super::genre_names(None).is_empty());
    assert!(super::genre_names(Some(&serde_json::json!("nope"))).is_empty());
}

/// 两种 429 **必须是两种处理**：
///   throttled（我们镜像每 IP 限）→ 退避重试；upstream_rate_limited（上游 = RATE_LIMIT）→ 降级直连。
#[test]
fn classify_429_separates_mirror_throttle_from_upstream_rate_limit() {
    assert_eq!(
        super::classify_429(r#"{"error":"throttled"}"#),
        super::Throttle429::MirrorThrottled,
        "镜像自己的短时限流必须与上游限流分开"
    );
    assert_eq!(
        super::classify_429(r#"{"error":"upstream_rate_limited","hint":"上游限流，请稍后重试"}"#),
        super::Throttle429::UpstreamRateLimited,
        "上游 429（镜像统计 RATE_LIMIT）走原有降级路径"
    );
    // 结构不认识（老镜像/网关页）→ 保守：按上游限流处理，不无限重试
    assert_eq!(super::classify_429("<html>429</html>"), super::Throttle429::Unknown);
}

/// trim_id 锚点解析：tm* = TMDB id、tt* = IMDb、bg* = Bangumi（无 TMDB id）、纯数字按老口径当 TMDB id。
#[test]
fn trim_id_anchor_parsing() {
    use super::{parse_trim_id, Anchor};
    assert_eq!(parse_trim_id("tm63578"), Anchor::Tmdb(63578));
    assert_eq!(parse_trim_id("TM63578"), Anchor::Tmdb(63578));
    assert_eq!(parse_trim_id("tt325158"), Anchor::Imdb("tt325158".into()));
    assert_eq!(parse_trim_id("bg456080"), Anchor::Bangumi(456080));
    assert_eq!(parse_trim_id("1399"), Anchor::Tmdb(1399));
    assert_eq!(parse_trim_id("  tt0137523 "), Anchor::Imdb("tt0137523".into()));
    assert_eq!(parse_trim_id(""), Anchor::None);
    assert_eq!(parse_trim_id("mystery-token"), Anchor::None);
}

/// 搜索门槛：相似的能选中；不相似的**必须拒绝**（旧行为是"取第一条"，会把同名烂片贴上去）。
#[test]
fn search_gate_rejects_dissimilar_first_result() {
    let items = serde_json::json!([
        {"id": 1, "name": "完全不相干的另一部剧", "original_name": "Totally Unrelated", "first_air_date": "2019-01-01", "vote_count": 9000},
        {"id": 2, "name": "画江湖之不良人", "original_name": "Hua Jianghu", "first_air_date": "2014-07-31", "vote_count": 40}
    ]);
    let hit = super::pick_best_search(items.as_array().unwrap(), "画江湖之不良人", Some(2014), "tv")
        .expect("同名条目应当选中");
    assert_eq!(hit.0, 2, "应当选相似度高的那一条，而不是搜索结果第一条");
    assert!(hit.1.contains("total="), "matched_by 应可读：{}", hit.1);

    // 全部候选都不像（比如标题是长描述）→ 拒绝，绝不给"最像的烂片"
    let junk = serde_json::json!([
        {"id": 7, "name": "zzz", "first_air_date": "2020-01-01", "vote_count": 5}
    ]);
    assert!(
        super::pick_best_search(junk.as_array().unwrap(), "画江湖之不良人", Some(2014), "tv").is_none(),
        "相似度不达标必须拒绝"
    );
}

/// 演员表归一化：剧集走 aggregate_credits（roles[].episode_count 汇总成"演了几集"），
/// 电影走 credits；crew 只留导演/编剧/制片并给中文职务。
#[test]
fn credits_normalization_tv_and_movie() {
    let tv = serde_json::json!({
        "aggregate_credits": {
            "cast": [
                {"id": 1, "name": "演员甲", "profile_path": "/a.jpg", "order": 1,
                 "roles": [{"character": "角色一", "episode_count": 6}, {"character": "角色二", "episode_count": 2}]},
                {"id": 2, "name": "演员乙", "order": 0, "roles": [{"character": "主角", "episode_count": 8}]}
            ],
            "crew": [
                {"id": 9, "name": "导演甲", "department": "Directing", "jobs": [{"job": "Director", "episode_count": 8}]},
                {"id": 10, "name": "灯光师", "department": "Lighting", "jobs": [{"job": "Gaffer"}]}
            ]
        }
    });
    let (cast, crew) = super::normalize_credits(&tv);
    assert_eq!(cast.len(), 2);
    assert_eq!(cast[0]["name"], "演员乙", "order 小的排前面");
    assert_eq!(cast[1]["character"], "角色一", "取集数最多的角色");
    assert_eq!(cast[1]["episodes"], 8, "roles 的 episode_count 汇总");
    assert_eq!(crew.len(), 1, "只保留导演/编剧/制片（灯光不在内）");
    assert_eq!(crew[0]["jobLabel"], "导演");

    let movie = serde_json::json!({
        "credits": {
            "cast": [{"id": 3, "name": "演员丙", "character": "主角", "order": 0}],
            "crew": [{"id": 4, "name": "编剧甲", "department": "Writing", "job": "Screenplay"}]
        }
    });
    let (mcast, mcrew) = super::normalize_credits(&movie);
    assert_eq!(mcast.len(), 1);
    assert_eq!(mcast[0]["character"], "主角");
    assert_eq!(mcrew[0]["jobLabel"], "编剧");
}

/// 地区分组：多个国家/地区并列返回；没数据的地区（如 CN）自然不出现，不做特判。
#[test]
fn providers_and_ratings_are_grouped_by_region_without_cn_special_case() {
    let d = serde_json::json!({
        "watch/providers": { "results": {
            "JP": {"flatrate": [{"provider_name": "Netflix", "display_priority": 1}]},
            "US": {"flatrate": [{"provider_name": "Hulu", "display_priority": 2},
                                {"provider_name": "Hulu with Ads", "display_priority": 3}]},
            "HK": {"flatrate": [{"provider_name": "Disney+", "display_priority": 1}]},
            "DE": {"rent": [{"provider_name": "Apple TV"}]}
        }},
        "content_ratings": { "results": [
            {"iso_3166_1": "US", "rating": "TV-MA"},
            {"iso_3166_1": "JP", "rating": "TV-14"},
            {"iso_3166_1": "HK", "rating": ""}
        ]}
    });
    let regions = super::providers_by_region(&d);
    let codes: Vec<String> = regions
        .iter()
        .map(|r| r.get("region").and_then(|v| v.as_str()).unwrap_or("").to_string())
        .collect();
    assert_eq!(
        codes,
        vec!["HK".to_string(), "JP".to_string(), "US".to_string()],
        "常见区优先 + 只留有数据的区（DE 只有租买、不出现）"
    );
    assert!(codes.iter().all(|c| c != "CN"), "CN 无数据 → 自然缺省，不特判也不报错");
    let us = regions.iter().find(|r| r["region"] == "US").unwrap();
    assert_eq!(us["items"].as_array().unwrap().len(), 1, "带 Ads 的促销条目滤掉");

    let ratings = super::ratings_by_region(&d, "tv");
    let rcodes: Vec<String> = ratings
        .iter()
        .map(|r| r["region"].as_str().unwrap_or("").to_string())
        .collect();
    assert_eq!(rcodes, vec!["JP".to_string(), "US".to_string()], "HK 的空分级不出现");
    assert_eq!(ratings[0]["rating"], "TV-14");
}

/// 边界哨兵（**默认忽略**）：密钥**存在但错误** → 镜像 401 bad_signature = 确定性拒绝，
/// 必须**原样报错、不降级**（降级改变不了结果，只会掩盖问题）。与
/// `live_missing_secret_falls_back` 构成一对：缺密钥 → 降级；密钥错 → 报错。
/// 跑法（Git Bash）：
///   FNTV_TMDB_SECRET=definitely-wrong cargo test --lib tmdb::tests::live_wrong_secret_is_fatal -- --ignored --nocapture
#[tokio::test]
#[ignore = "live network; run with FNTV_TMDB_SECRET set to a WRONG value"]
async fn live_wrong_secret_is_fatal() {
    let e = get_json("/3/configuration?language=zh-CN")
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

/* ────────── 真机冒烟（**默认忽略**）：语言参数改造 + 演员表主源（锚点定位 + 落盘缓存） ──────────
   跑法（Git Bash）：
     FNTV_TMDB_SECRET=<值> cargo test --lib tmdb::tests::live_language_and_credits_by_anchor -- --ignored --nocapture
   它把本轮改造的**真实链路**一次走通：签名请求（含逗号/中文 query）→ 显式 language=zh-CN 生效
   → include_image_language / include_video_language 让剧照与预告片不为空 → trim_id=tm1399 精确锚点
   → 演员表（aggregate_credits 的 roles/episodes）→ 结果**落盘**且第二次调用命中缓存（不重复请求）。 */
#[tokio::test]
#[ignore = "live network + FNTV_TMDB_SECRET required"]
async fn live_language_and_credits_by_anchor() {
    // 落盘缓存：用**独立临时目录**初始化（别污染真实 app_data），顺手验证「第二次不重复请求」
    let dir = std::env::temp_dir().join("anibox-test-cache");
    let _ = std::fs::remove_dir_all(&dir);
    crate::disk_cache::init(dir.clone(), 64);

    let d = super::get_json(&super::detail_path(
        "tv",
        1399,
        "aggregate_credits,credits,videos,watch/providers,content_ratings,images",
    ))
    .await
    .expect("详情应成功");
    assert_eq!(d.get("id").and_then(|v| v.as_i64()), Some(1399));

    // ① language=zh-CN 生效：中文标题（不传 language 会是英文 "Game of Thrones"）
    let name = d.get("name").and_then(|v| v.as_str()).unwrap_or("");
    println!("detail name={name}");
    assert!(
        name.chars().any(|c| ('\u{4e00}'..='\u{9fff}').contains(&c)),
        "language=zh-CN 应给中文标题：{name}"
    );

    // ② include_video_language=zh-CN,en,ja,null：实测单独用 zh-CN 时 /videos 是 0 条
    let videos = super::videos_of(&d);
    println!("videos={}", videos.len());
    assert!(!videos.is_empty(), "带 include_video_language 后预告片不应为空：{videos:?}");

    // ③ include_image_language=zh-CN,en,null：单独用 zh-CN 会把 images 过滤成 0 条
    let backdrops = d
        .pointer("/images/backdrops")
        .and_then(|v| v.as_array())
        .map(|a| a.len())
        .unwrap_or(0);
    println!("backdrops={backdrops}");
    assert!(backdrops > 0, "带 include_image_language 后剧照不应为空");

    let regions = super::providers_by_region(&d);
    let ratings = super::ratings_by_region(&d, "tv");
    println!(
        "providers regions={:?} ratings regions={:?}",
        regions.iter().map(|r| r["region"].clone()).collect::<Vec<_>>(),
        ratings.iter().map(|r| r["region"].clone()).collect::<Vec<_>>()
    );
    assert!(
        !regions.is_empty() || !ratings.is_empty(),
        "权力的游戏应有分级或在线观看数据（按地区并列）"
    );

    // ④ 演员表主源：trim_id=tm1399 精确锚点（不搜索）
    let first = super::tmdb_credits(serde_json::json!({
        "mediaType": "tv", "trimId": "tm1399", "title": "权力的游戏"
    }))
    .await
    .expect("credits 应成功");
    assert_eq!(first["tmdbId"].as_i64(), Some(1399));
    assert_eq!(first["matchedBy"].as_str(), Some("trim_id=tm1399"), "精确锚点不应回落搜索");
    assert_eq!(first["cached"].as_bool(), Some(false), "首拉不是缓存");
    let cast = first["cast"].as_array().cloned().unwrap_or_default();
    println!("cast={} crew={}", cast.len(), first["crew"].as_array().map(|a| a.len()).unwrap_or(0));
    assert!(cast.len() >= 5, "权力的游戏应有多名演员");
    assert!(
        cast[0]["roles"].as_array().map(|a| !a.is_empty()).unwrap_or(false),
        "剧集演员应带 roles[].episode_count：{}",
        cast[0]
    );

    // ⑤ 落盘 + 命中本地不再请求：磁盘上有文件，第二次调用直接吃缓存
    let mut files = 0;
    for e in walkdir(&dir) {
        files += 1;
        let _ = e;
    }
    assert!(files >= 2, "演员表应落盘（.bin + .meta）：{dir:?} 文件数={files}");
    let second = super::tmdb_credits(serde_json::json!({
        "mediaType": "tv", "trimId": "tm1399", "title": "权力的游戏"
    }))
    .await
    .expect("credits 第二次应成功");
    assert_eq!(second["cached"].as_bool(), Some(true), "第二次应命中本地缓存（不重复请求）");
    assert_eq!(second["cast"].as_array().map(|a| a.len()), Some(cast.len()));

    let _ = std::fs::remove_dir_all(&dir);
}

/// 测试用：递归列目录（只看文件数，不引 walkdir 依赖）
fn walkdir(dir: &std::path::Path) -> Vec<std::path::PathBuf> {
    let mut out = Vec::new();
    let Ok(rd) = std::fs::read_dir(dir) else { return out };
    for e in rd.flatten() {
        let p = e.path();
        if p.is_dir() {
            out.extend(walkdir(&p));
        } else {
            out.push(p);
        }
    }
    out
}

/// 演员作品归一化（**离线、零网络**）：cast + crew 合并去重、非 movie/tv 过滤、
/// cast 优先保留 character / crew 保留 job、vote_count 降序 + 年份降序。
#[test]
fn normalize_person_dedups_and_sorts_works() {
    let d = json!({
        "id": 287,
        "name": "布拉德·皮特",
        "original_name": "Brad Pitt",
        "profile_path": "/p.jpg",
        "biography": "bio",
        "birthday": "1963-12-18",
        "deathday": null,
        "place_of_birth": "Shawnee",
        "known_for_department": "Acting",
        "combined_credits": {
            "cast": [
                {"id": 550, "media_type": "movie", "title": "搏击俱乐部", "original_title": "Fight Club",
                 "release_date": "1999-10-15", "poster_path": "/a.jpg", "backdrop_path": "/ab.jpg",
                 "character": "Tyler Durden", "vote_average": 8.4, "vote_count": 25000},
                {"id": 1399, "media_type": "tv", "name": "权力的游戏", "original_name": "Game of Thrones",
                 "first_air_date": "2011-04-17", "poster_path": "/g.jpg", "backdrop_path": "",
                 "character": "Jaime", "vote_average": 8.4, "vote_count": 20000, "episode_count": 73},
                // 非 movie/tv → 必须被过滤
                {"id": 999, "media_type": "person", "name": "x", "vote_count": 99999}
            ],
            "crew": [
                // 与 cast 的 550 同作品：合并 job，character 保留
                {"id": 550, "media_type": "movie", "job": "Producer", "department": "Production",
                 "title": "搏击俱乐部", "release_date": "1999-10-15", "vote_average": 8.4, "vote_count": 25000},
                {"id": 777, "media_type": "movie", "title": "导演作品", "original_title": "Directed",
                 "release_date": "2015-01-01", "job": "Director", "vote_average": 7.0, "vote_count": 100}
            ]
        }
    });
    let out = super::normalize_person(&d, 287);
    assert_eq!(out["tmdbId"], 287);
    assert_eq!(out["originalName"], "Brad Pitt");
    assert_eq!(out["deathday"], "", "deathday=null → 空串");
    assert_eq!(out["knownFor"], "Acting");

    let works = out["works"].as_array().unwrap();
    assert_eq!(works.len(), 3, "550 合并后 + 1399 + 777；person 类型被过滤");
    let f = works.iter().find(|w| w["tmdbId"] == 550).unwrap();
    assert_eq!(f["character"], "Tyler Durden", "cast 优先保留 character");
    assert_eq!(f["job"], "Producer", "crew 的 job 合并进来");
    assert_eq!(f["mediaType"], "movie");

    // 排序：votes 25000 → 20000 → 100
    assert_eq!(works[0]["tmdbId"], 550);
    assert_eq!(works[1]["tmdbId"], 1399);
    assert_eq!(works[2]["tmdbId"], 777);
    // tv 字段取 name/first_air_date，year 取前 4 位
    assert_eq!(works[1]["mediaType"], "tv");
    assert_eq!(works[1]["title"], "权力的游戏");
    assert_eq!(works[1]["year"], "2011");
    assert_eq!(works[1]["episodeCount"], 73);
}

#[test]
fn pick_search_person_prefers_exact_name_then_popularity() {
    let sr = json!({
        "results": [
            {"id": 100, "name": "张艺谋助理", "popularity": 90.0},
            {"id": 200, "name": "张艺谋", "popularity": 25.0},
            {"id": 300, "name": "张艺谋", "popularity": 42.0}
        ]
    });
    assert_eq!(super::pick_search_person_id(&sr, "张艺谋"), Some(300));
    let sr2 = json!({
        "results": [
            {"id": 11, "name": "Alpha", "popularity": 3.2},
            {"id": 22, "name": "Beta", "popularity": 18.5}
        ]
    });
    assert_eq!(super::pick_search_person_id(&sr2, "Gamma"), Some(22));
}

/// 季度剧照归一化（**离线、零网络**）：按 episode_number 升序、still 取 still_path、
/// 缺字段降级空串、没有 episode_number 的条目被丢弃。
#[test]
fn normalize_season_stills_sorts_and_defaults() {
    let d = json!({
        "id": 1399,
        "season_number": 1,
        "episodes": [
            // 刻意乱序：输入顺序 3 → 1 → 2
            {"episode_number": 3, "still_path": "/e3.jpg", "name": "第三集", "overview": "ov3"},
            {"episode_number": 1, "still_path": null, "name": "第一集"},
            {"episode_number": 2, "name": "第二集", "overview": null},
            // 缺 episode_number → 丢弃
            {"still_path": "/bad.jpg", "name": "坏数据"}
        ]
    });
    let out = super::normalize_season_stills(&d, 1399, 1);
    assert_eq!(out["tmdbId"], 1399);
    assert_eq!(out["seasonNumber"], 1);
    let eps = out["episodes"].as_array().unwrap();
    assert_eq!(eps.len(), 3, "缺 episode_number 的条目被丢弃");
    assert_eq!(eps[0]["episodeNumber"], 1);
    assert_eq!(eps[1]["episodeNumber"], 2);
    assert_eq!(eps[2]["episodeNumber"], 3);
    assert_eq!(eps[0]["still"], "", "still_path=null → 空串");
    assert_eq!(eps[0]["overview"], "", "overview 缺失 → 空串");
    assert_eq!(eps[1]["still"], "", "still_path 缺失 → 空串");
    assert_eq!(eps[1]["overview"], "", "overview=null → 空串");
    assert_eq!(eps[2]["still"], "/e3.jpg");
    assert_eq!(eps[2]["name"], "第三集");
}

/// 空/异常响应也必须给出稳定结构（前端按空映射处理，不报错）。
#[test]
fn normalize_season_stills_handles_empty_and_missing() {
    let out = super::normalize_season_stills(&json!({}), 42, 2);
    assert_eq!(out["tmdbId"], 42);
    assert_eq!(out["seasonNumber"], 2);
    assert_eq!(out["episodes"].as_array().unwrap().len(), 0);
    // episodes 非数组同样降级为空
    let out = super::normalize_season_stills(&json!({"episodes": "oops"}), 42, 2);
    assert_eq!(out["episodes"].as_array().unwrap().len(), 0);
}
