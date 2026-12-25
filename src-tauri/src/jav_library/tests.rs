use super::detect::*;
use super::scrape::*;
use super::store::*;

#[test]
fn parse_javbus_detail_page() {
    // [lc-1958] 选择器照抄 JAVCloudHub scraper_javbus；fixture 按真实页面结构缩写
    let html = r#"<!doctype html><html><head><title>SONE-123 真中文標題 - JavBus</title></head><body>
    <div class="container"><h3>SONE-123 真中文標題</h3></div>
    <div class="row movie"><div class="info">
    <p><span class="label">識別碼:</span> SONE-123</p>
    <p><span class="label">發行日期:</span> 2024-01-09</p>
    <p><span class="label">長度:</span> 120分鐘</p>
    <p><span class="label">製作:</span> <a href="https://www.javbus.com/studio/2b1">S1</a></p>
    <p><span class="label">系列:</span> <a href="https://www.javbus.com/series/aaa">中文系列</a></p>
    <span class="genre"><label><a href="/genre/g1">中文字幕</a></label><label><a href="/genre/g2">單體作品</a></label></span>
    </div></div>
    <a class="bigImage" href="/pics/cover/1_b.jpg"><img src="https://www.javbus.com/pics/cover/1_b.jpg" title="第一張"></a>
    <div class="star-name"><a href="/star/abc">女優名</a></div>
    </body></html>"#;
    let m = parse_javbus_html(html).unwrap();
    assert_eq!(m.title, "SONE-123 真中文標題");
    assert_eq!(m.release_date, "2024-01-09");
    assert_eq!(m.runtime, 120);
    assert_eq!(m.studio, "S1");
    assert_eq!(m.series, "中文系列");
    assert!(m.tags.contains(&"中文字幕".to_string()));
    assert_eq!(m.actors, vec!["女優名".to_string()]);
    assert_eq!(m.cover_url, "https://www.javbus.com/pics/cover/1_b.jpg");
}

#[test]
fn parse_javbus_rejects_blocked_or_missing() {
    // 年龄门/拦截页与搜索结果页都不能当详情解析
    assert!(parse_javbus_html("<html><head><title>搜尋結果 - JavBus</title></head><body></body></html>").is_err());
    assert!(parse_javbus_html("<html><head><title>404 Page</title></head><body></body></html>").is_err());
    assert!(parse_javbus_html("<html><head><title>age verify</title></head><body><div class=\"container\"><h3></h3></div></body></html>").is_err());
}

#[test]
fn detect_fc2_variants() {
    for name in ["FC2-PPV-4966160.mp4", "XXXXX.com＠FC2_PPV-4966160.mp4", "fc2_4966160.mkv"] {
        let d = detect(name, "").expect(name);
        assert_eq!(d.category, CATEGORY_FC2, "{name}");
        assert_eq!(d.code, "FC2-4966160", "{name}");
    }
}

#[test]
fn detect_censored_known_label() {
    let d = detect("SONE-123.mp4", "").unwrap();
    assert_eq!((d.code.as_str(), d.category), ("SONE-123", CATEGORY_CENSORED));
    assert_eq!(d.matched_by, "std-label");
}

#[test]
fn detect_censored_bare_code_and_cjk_tail() {
    // [lc-1907c] 放宽后的三种形态：裸番号、短后缀、番号+中日文标题
    assert!(detect("ROYD-123.mp4", "").is_some());
    assert!(detect("SNOS-332-UC.mp4", "").is_some());
    assert!(detect("NMSL-024 婚約者に強○され告訴した女への復讐.mp4", "").is_some());
    // 长英文标题 / 欧美日期串仍然不认定（remainder 太长且非 CJK）
    assert!(detect("BEAUTIFUL GIRL 123.mp4", "").is_none());
    // 欧美日期串：detect 返回 western（由扫描分流拦下，不进 JAV 库）
    assert_eq!(detect("BLACKEDRAW.19.01.22.Bunny.Colby.mp4", "").unwrap().category, CATEGORY_WESTERN);
}

#[test]
fn anime_ova_never_diverts() {
    assert!(detect("OVA-01.mp4", "").is_none());
    assert!(detect("NCOP-02.mp4", "").is_none());
}

#[test]
fn detect_uncensored_variants() {
    let d = detect("HEYZO-1234.mp4", "").unwrap();
    assert_eq!((d.code.as_str(), d.category), ("HEYZO-1234", CATEGORY_UNCENSORED));
    let d = detect("010123-001.mp4", "").unwrap();
    assert_eq!((d.code.as_str(), d.category), ("010123-001", CATEGORY_UNCENSORED));
    let d = detect("Tokyo Hot n0842.mp4", "").unwrap();
    assert_eq!(d.category, CATEGORY_UNCENSORED);
    assert!(d.code.starts_with("TH-"));
}

#[test]
fn part_from_filename() {
    let d = detect("SONE-123-2.mp4", "").unwrap();
    assert_eq!((d.part, d.part_hint), (2, true));
    let d = detect("FC2-PPV-4889513-1.mp4", "").unwrap();
    assert_eq!(d.part, 1);
    let d = detect("SONE-123 CD2.mkv", "").unwrap();
    assert_eq!((d.part, d.part_hint), (2, true));
    let d = detect("SONE-123.mp4", "").unwrap();
    assert_eq!(d.part, 0);
}

#[test]
fn ad_prefix_and_brackets() {
    let d = detect("XXXXX.com@FC2-PPV-4966160【独占】.mp4", "").unwrap();
    assert_eq!(d.code, "FC2-4966160");
}

#[test]
fn western_and_unknown_not_scrapable() {
    let d = detect("BlackedRaw.19.01.22.Bunny.Colby.XXX.1080p.mp4", "").unwrap();
    assert_eq!(d.category, CATEGORY_WESTERN);
    assert!(!is_scrapable(d.category));
    assert!(detect("2024年5月流出，B站清纯反差UP主.mp4", "").is_none());
}

#[test]
fn padded_code_alt() {
    assert_eq!(alt_code("SDMM-00201").as_deref(), Some("SDMM-201"));
    assert_eq!(alt_code("FC2-12345"), None);
    assert_eq!(alt_code("300MIUM-123"), None);
}

#[test]
fn physique_from_title() {
    let (cup, age, height) = extract_physique(&["【18歳】【Gカップ】【身長158cm】整った美少女"]);
    assert_eq!((cup.as_str(), age, height), ("G", 18, 158));
    let (cup, age, height) = extract_physique(&["20才 E cup 165公分"]);
    assert_eq!((cup.as_str(), age, height), ("E", 20, 165));
    // 不带单位的一概不认
    assert_eq!(extract_physique(&["G 158 18"]).0, "");
}

#[test]
fn rating_normalization() {
    assert!((rating_to_ten(4.32) - 8.6).abs() < 1e-9);
    assert!((rating_to_ten(8.6) - 8.6).abs() < 1e-9);
    assert!((rating_to_ten(85.0) - 8.5).abs() < 1e-9);
    assert_eq!(rating_to_ten(0.0), 0.0);
}

#[test]
fn code_key_normalization() {
    assert_eq!(code_key("sone_123"), "SONE123");
    assert_eq!(code_key("FC2-PPV-4966160"), "FC2PPV4966160");
}

#[test]
fn split_candidates_routes() {
    let mk = |id: &str, name: &str, parent: &str| JavCandidate { file_id: id.into(), parent: parent.into(), name: name.into(), size: 1 };
    let cands = vec![
        mk("1", "SONE-123.mp4", "jav"),
        mk("2", "葬送的芙莉莲 S01E24.mp4", "anime"),
        mk("3", "OVA-01.mp4", "anime"),
        mk("4", "FC2-PPV-4966160.mp4", "fc2"),
    ];
    let (normal, jav) = split_candidates(&cands);
    assert_eq!(normal, vec![1, 2]);
    assert_eq!(jav.iter().map(|(_, d)| d.code.as_str()).collect::<Vec<_>>(), vec!["SONE-123", "FC2-4966160"]);
}
