use super::window::*;

/// [lc-2106] 「一串数字」标题判定：单条 loadfile 时 mpv 会把 URL 末段当标题
/// （短剧本地流 `…/9137b473cc869d0047cbea45.mp4`）。这类必须丢弃，保留真实标题。
#[test]
fn hash_like_titles_are_rejected() {
    // 应丢弃（URL 末段 / 纯数字）
    for bad in [
        "9137b473cc869d0047cbea45.mp4",
        "39e097037c20f2f78165a62d.mp4",
        "9137b473cc869d0047cbea45",
        "1234567890123",
        "550e8400-e29b-41d4-a716-446655440000",
    ] {
        assert!(looks_like_hash_name(bad), "应判定为文件名式标题: {bad}");
    }
    // 必须保留（真实剧集标题）
    for good in [
        "一口老井通三代我在九零年代带下岗女工翻身 第1集",
        "第1集",
        "50块钱的寿宴",
        "S01E03",
    ] {
        assert!(!looks_like_hash_name(good), "不应误伤真实标题: {good}");
    }
}

/// [lc-1748] http-header-fields 的 obs-fold 硬约束：字段分隔符必须是 `,` 而非 `, `。
/// 实测（本机 mpv + 本地 HTTP 探针）：`, ` 分隔时 ffmpeg 把带前导空格的第二个字段
/// 折进 Referer 的值（`"https://x/\r\n User-Agent: …"`）→ 防盗链 CDN 403/404。
#[test]
fn header_fields_join_without_space() {
    let (_, _, hf) = normalize_http_headers(Some("https://ref.test/"), Some("UA"));
    assert_eq!(hf.as_deref(), Some("Referer: https://ref.test/"));
    // 多字段也不允许出现 ", "（当前只有 Referer 一种，此处防回归写死）
    assert!(!hf.unwrap().contains(", "), "分隔符不得带空格（obs-fold 会折坏上一个头）");
}

/// [lc-1748] UA 不进 http-header-fields：UA 值自带逗号（KHTML, like Gecko），
/// mpv 的 string-list 按逗号切分会把 UA 撕碎 —— 只允许 --user-agent / IPC user-agent 下发。
#[test]
fn user_agent_never_rides_header_fields() {
    let ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
    let args = http_header_args(Some("https://ref.test/"), Some(ua));
    // 命令行形态：referrer/user-agent 各自一个参数；header-fields 只含 Referer
    assert!(args.contains(&format!("--referrer=https://ref.test/")));
    assert!(args.contains(&format!("--user-agent={ua}")));
    let hf = args.iter().find(|a| a.starts_with("--http-header-fields=")).unwrap();
    assert_eq!(hf, "--http-header-fields=Referer: https://ref.test/");
    assert!(!hf.contains("Mozilla"), "UA 值（含逗号）绝不能进 http-header-fields");
}

/// [lc-1748] 值里含逗号的 Referer 不进 http-header-fields（进去必被撕碎，宁缺毋滥；
/// mpv 侧仍带 --referrer，主流路径不受影响）。
#[test]
fn comma_in_referer_drops_header_fields_entry() {
    let (_, _, hf) = normalize_http_headers(Some("https://a.test/?x=1,y=2"), Some("UA"));
    assert!(hf.is_none(), "含逗号的值进 list 会被切碎，应整条丢弃");
}

/// 空头：什么参数都不出。
#[test]
fn empty_headers_produce_no_args() {
    assert!(http_header_args(None, None).is_empty());
    assert!(http_header_args(Some("  "), Some("")).is_empty());
}

/// [lc-2230] 额外头（夸克 HLS 的 Cookie）进 header-fields：两条硬约束同样适用——
/// 值含逗号丢弃、UA/Referer 不重复。Cookie 串本身没有逗号，正常通过。
#[test]
fn extra_headers_ride_header_fields() {
    let cookie = "__pus=abc; __puus=def";
    let args = http_header_args_extra(
        Some("https://pan.quark.cn/"),
        Some("Mozilla/5.0 (Windows NT 10.0) Chrome/139"),
        &[("Cookie".to_string(), cookie.to_string())],
    );
    let hf = args.iter().find(|a| a.starts_with("--http-header-fields=")).unwrap();
    assert_eq!(
        hf,
        &format!("--http-header-fields=Referer: https://pan.quark.cn/,Cookie: {cookie}")
    );
    // UA 仍走专用参数，不能被塞进 header-fields
    assert!(!hf.contains("Mozilla"));
}

#[test]
fn extra_headers_filter_dangerous_values() {
    // 值含逗号 → 丢弃（会被 mpv 的 string-list 撕碎）
    let (_, _, hf) = normalize_http_headers_extra(
        None,
        None,
        &[("X-Bad".to_string(), "a,b".to_string())],
    );
    assert!(hf.is_none());
    // UA / Referer 有专用参数，即便误传也不重复
    let (_, _, hf) = normalize_http_headers_extra(
        Some("https://r.test/"),
        None,
        &[
            ("User-Agent".to_string(), "UA".to_string()),
            ("Referer".to_string(), "https://dup.test/".to_string()),
            ("Cookie".to_string(), "k=v".to_string()),
        ],
    );
    let hf = hf.unwrap();
    assert_eq!(hf, "Referer: https://r.test/,Cookie: k=v");
    // 空值 / 空名不产生条目
    let (_, _, hf) = normalize_http_headers_extra(
        None,
        None,
        &[("Cookie".to_string(), "  ".to_string()), ("".to_string(), "v".to_string())],
    );
    assert!(hf.is_none());
}

/// [lc-2053] 启动窗口 = 主窗物理宽度、高按 16:9：和软件差不多大且无上下黑边。
/// 本机主窗 2160x1350（150% 下 1440x900）→ 2160x1215（严格 16:9）。
#[test]
fn window_size_matches_app_width_in_16_9() {
    let (w, h) = window_size_for(2160, Some((2560, 1440)));
    assert_eq!(w, 2160);
    assert_eq!(h, 1215);
    // 16:9 片源铺满宽度后，上下多余像素必须为 0（这是用户主诉的黑边）
    let content_h = w as f64 * 9.0 / 16.0;
    assert!((content_h - h as f64).abs() < 1.5, "上下黑边不为零：{w}x{h}");
}

/// [lc-2053] 窗口比屏幕还大 / 高超工作区时收边，且收边后仍是 16:9。
#[test]
fn window_size_clamps_to_work_area_keeping_16_9() {
    // 主窗比屏幕宽（外接小屏）：宽度收到工作区 94%
    let (w, h) = window_size_for(3000, Some((1920, 1080)));
    assert_eq!(w, (1920.0 * 0.94f64).round() as u32);
    let ratio = w as f64 / h as f64;
    assert!((ratio - 16.0 / 9.0).abs() < 0.02, "比例跑偏：{w}x{h}");
    // 高度吃紧（超宽屏主窗）：1400 宽按 16:9 得 787，工作区高 600*0.94=564 → 反推宽度
    let (w2, h2) = window_size_for(1400, Some((1200, 600)));
    assert_eq!(h2, (600.0 * 0.94f64).round() as u32);
    let ratio2 = w2 as f64 / h2 as f64;
    assert!((ratio2 - 16.0 / 9.0).abs() < 0.02, "比例跑偏：{w2}x{h2}");
}

/// [lc-2053] 取不到显示器信息 / 工作区为 0 时，直接按主窗宽度走（不能算不出尺寸）。
#[test]
fn window_size_works_without_monitor_info() {
    assert_eq!(window_size_for(2160, None), (2160, 1215));
    assert_eq!(window_size_for(2160, Some((0, 0))), (2160, 1215));
    // 主窗布局未完成（极小值）时给一个下限宽度，不产生荒谬尺寸
    let (w, h) = window_size_for(10, None);
    assert_eq!(w, 320);
    assert_eq!(h, 180);
}
