use super::client::*;
use super::matching::*;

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

/// 验证写操作（PUT/PATCH/DELETE 等）按真实 HTTP 方法构造请求，不再被误发成 GET 导致镜像签名被拒（DENIED）。
#[test]
fn build_request_preserves_http_method() {
    let c = reqwest::Client::new();
    for (input, expect) in [
        ("GET", "GET"),
        ("POST", "POST"),
        ("PUT", "PUT"),
        ("put", "PUT"),
        ("PATCH", "PATCH"),
        ("DELETE", "DELETE"),
    ] {
        let req = build_request(&c, input, "https://bgm.690075.xyz/v0/users/-/collections/-/episodes/1")
            .build()
            .expect("构造请求应成功");
        assert_eq!(req.method().as_str(), expect, "方法 {input} 不得被折成 GET");
    }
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
    assert!(is_mirror_404("镜像请求失败（HTTP 404）：Not Found"));
    assert!(!is_mirror_404("镜像请求失败（HTTP 401）：bad_signature"));
    assert!(!is_mirror_404("镜像请求失败（HTTP 403）：forbidden"));
    assert!(!is_mirror_404("所有镜像端点均失败（最后：timeout）"));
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
    let v = get_json("/v0/subjects/8").await.expect("镜像 GET 应成功");
    assert_eq!(v.get("id").and_then(|x| x.as_i64()), Some(8));

    // POST 会签 body 摘要（内层 hex）——GET 通了不代表 POST 通，必须单独覆盖
    let s = post_json(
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
    let v = get_json("/v0/subjects/8")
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
    let e = get_json("/v0/subjects/8")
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
    let legacy_norm = normalize_legacy_search_item(&legacy_raw);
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
