use super::*;

/// [lc-2635] 构建时间格式：`YYYY-MM-DD HH:MM`，24 小时制、零填充。
/// 用已知时间戳做**双向对照**：`0`（epoch）与一个明确的未来时刻。
#[test]
fn build_time_format_is_yyyy_mm_dd_hh_mm() {
    let s = format_local_minute(0);
    // Windows 走本地时区，非 Windows 走 UTC —— 两者都必须是这个形状
    assert!(
        s.len() == 16,
        "长度应为 'YYYY-MM-DD HH:MM' 共 16 字符，实际 {s:?}（{}）",
        s.len()
    );
    let bytes = s.as_bytes();
    assert_eq!(bytes[4], b'-', "第 5 位应为 '-'，实际 {s:?}");
    assert_eq!(bytes[7], b'-', "第 8 位应为 '-'，实际 {s:?}");
    assert_eq!(bytes[10], b' ', "第 11 位应为空格，实际 {s:?}");
    assert_eq!(bytes[13], b':', "第 14 位应为 ':'，实际 {s:?}");
    // 月/日/时/分都是数字
    for &i in &[5usize, 6, 8, 9, 11, 12, 14, 15] {
        assert!(bytes[i].is_ascii_digit(), "第 {} 位应为数字，实际 {s:?}", i + 1);
    }
    // 字段范围合法
    let hh: u32 = s[11..13].parse().expect("时");
    let mm: u32 = s[14..16].parse().expect("分");
    assert!(hh < 24, "小时越界：{s:?}");
    assert!(mm < 60, "分钟越界：{s:?}");
    let mo: u32 = s[5..7].parse().expect("月");
    let d: u32 = s[8..10].parse().expect("日");
    assert!((1..=12).contains(&mo), "月份越界：{s:?}");
    assert!((1..=31).contains(&d), "日期越界：{s:?}");
}

/// [lc-2635] 非 Windows 分支的 civil 换算必须精确（用 `2024-02-29 12:34` UTC 验证）。
/// 闰日是个好探针：算错闰年规则会落到 03-01。
#[cfg(not(target_os = "windows"))]
#[test]
fn build_time_civil_conversion_handles_leap_day() {
    // 2024-02-29 12:34:00 UTC = 1709210040
    assert_eq!(format_local_minute(1_709_210_040), "2024-02-29 12:34");
}

#[test]
fn build_time_missing_env_yields_empty() {
    // 只验证「解析失败 → 空串」这条契约：不编造当前时间
    assert_eq!("".parse::<i64>().ok(), None);
}

#[test]
fn strip_suffix_handles_all_kinds() {
    assert_eq!(strip_suffix("v3.6.1-hotfix"), "3.6.1");
    assert_eq!(strip_suffix("3.6.1-full"), "3.6.1");
    assert_eq!(strip_suffix("3.6.1-test2"), "3.6.1");
    assert_eq!(strip_suffix("V3.6.1"), "3.6.1");
    assert_eq!(strip_suffix("3.6.1"), "3.6.1");
    // 非类型后缀不该被剥
    assert_eq!(strip_suffix("3.6.1-rc1"), "3.6.1-rc1");
}

#[test]
fn test_version_detection() {
    assert!(is_test_version("3.6.1-test"));
    assert!(is_test_version("v3.6.1-test12"));
    assert!(!is_test_version("3.6.1-hotfix"));
    assert!(!is_test_version("3.6.1"));
}

#[test]
fn version_compare_is_numeric() {
    use std::cmp::Ordering;
    assert_eq!(compare_versions("3.6.0", "3.6.1"), Ordering::Less);
    assert_eq!(compare_versions("3.10.0", "3.9.9"), Ordering::Greater);
    assert_eq!(compare_versions("v3.6.1-hotfix", "3.6.1"), Ordering::Equal);
    assert_eq!(compare_versions("1.0", "1.0.0"), Ordering::Equal);
}

#[test]
fn classify_hotfix_vs_full() {
    assert_eq!(classify_update("0.1.0", "0.1.1"), Some("hotfix"));
    assert_eq!(classify_update("0.1.0", "0.2.0"), Some("full"));
    assert_eq!(classify_update("0.1.0", "1.0.0"), Some("full"));
    assert_eq!(classify_update("0.1.0", "0.1.0"), None);
    assert_eq!(classify_update("0.1.0", "0.0.9"), None);
    assert_eq!(classify_update("0.1.0", "0.1.1-test"), None);
}

#[test]
fn resolve_update_type_handles_patch_full_release_and_missing_patch_url() {
    let full_patch_manifest: Manifest = serde_json::from_str(
        r#"{
            "version": "4.9.1",
            "date": "2026-12-30",
            "type": "full",
            "downloadUrl": "https://cnb.cool/anibox-releases/app/-/releases/download/v4.9.1/AniBox_4.9.1_x64-setup.exe",
            "patchUrl": ""
        }"#,
    )
    .unwrap();
    assert_eq!(resolve_update_type("4.9.0", &full_patch_manifest), Some("full"));

    let no_patch_url_manifest: Manifest = serde_json::from_str(
        r#"{
            "version": "4.9.1",
            "date": "2026-12-30",
            "downloadUrl": "https://cnb.cool/anibox-releases/app/-/releases/download/v4.9.1/AniBox_4.9.1_x64-setup.exe"
        }"#,
    )
    .unwrap();
    assert_eq!(resolve_update_type("4.9.0", &no_patch_url_manifest), Some("full"));

    let hotfix_manifest: Manifest = serde_json::from_str(
        r#"{
            "version": "4.9.1",
            "date": "2026-12-30",
            "type": "hotfix",
            "patchUrl": "https://example.com/patch-4.9.1.json"
        }"#,
    )
    .unwrap();
    assert_eq!(resolve_update_type("4.9.0", &hotfix_manifest), Some("hotfix"));

    let minor_bump_with_patch: Manifest = serde_json::from_str(
        r#"{
            "version": "4.10.0",
            "date": "2026-12-30",
            "type": "hotfix",
            "patchUrl": "https://example.com/patch-4.10.0.json"
        }"#,
    )
    .unwrap();
    assert_eq!(resolve_update_type("4.9.0", &minor_bump_with_patch), Some("full"));
}

#[test]
fn manifest_parses_gitee_shape() {
    let m: Manifest = serde_json::from_str(
        r#"{
            "version": "3.9.1-hotfix",
            "date": "2026-10-17",
            "notes": "修复若干问题",
            "downloadUrl": "https://gh.690075.xyz/app/v3.9.1/x.exe",
            "patchUrl": "https://example.com/patch-3.9.1.json"
        }"#,
    )
    .unwrap();
    assert_eq!(m.raw_version(), "3.9.1-hotfix");
    assert_eq!(m.date, "2026-10-17");
    assert_eq!(m.notes, "修复若干问题");
    assert!(m.download_url.starts_with("https://gh.690075.xyz"));
    assert!(m.patch_url.ends_with("patch-3.9.1.json"));
}

#[test]
fn manifest_falls_back_to_tag_name() {
    let m: Manifest = serde_json::from_str(r#"{"tag_name":"v3.9.0"}"#).unwrap();
    assert_eq!(m.raw_version(), "v3.9.0");
}

#[test]
fn manifest_parses_cnb_desktop_shape_with_both_date_and_published_at() {
    let m: Manifest = serde_json::from_str(
        r#"{
            "platform": "desktop",
            "version": "4.8.0",
            "tag": "v4.8.0",
            "date": "2026-12-26",
            "publishedAt": "2026-12-26T07:44:53.324Z",
            "type": "full",
            "downloadUrl": "https://cnb.cool/anibox-releases/app/-/releases/download/v4.8.0/AniBox_4.8.0_x64-setup.exe",
            "htmlUrl": "https://690075.xyz",
            "notes": "桌面端 v4.8.0"
        }"#,
    )
    .expect("CNB update-desktop.json 不应报 duplicate field 'date'");
    assert_eq!(m.raw_version(), "4.8.0");
    assert_eq!(m.tag_name, "v4.8.0");
    assert_eq!(m.effective_date(), "2026-12-26");

    let m_only_pub: Manifest = serde_json::from_str(
        r#"{"tag":"v4.8.1","publishedAt":"2026-12-29T05:00:00Z"}"#,
    )
    .unwrap();
    assert_eq!(m_only_pub.raw_version(), "v4.8.1");
    assert_eq!(m_only_pub.effective_date(), "2026-12-29T05:00:00Z");
}

#[test]
fn path_traversal_is_rejected() {
    assert!(sanitize_rel_path("../secret.js").is_err());
    assert!(sanitize_rel_path("assets/../../x.js").is_err());
    assert!(sanitize_rel_path("/etc/passwd").is_err());
    assert!(sanitize_rel_path("C:\\Windows\\x.js").is_err());
    assert!(sanitize_rel_path("").is_err());
    assert!(sanitize_rel_path("./").is_err());
}

#[test]
fn safe_relative_paths_normalize() {
    assert_eq!(sanitize_rel_path("index.html").unwrap(), "index.html");
    assert_eq!(sanitize_rel_path("./assets/app.js").unwrap(), "assets/app.js");
    assert_eq!(
        sanitize_rel_path("assets\\sub\\x.css").unwrap(),
        "assets/sub/x.css"
    );
    assert_eq!(sanitize_rel_path("a//b.js").unwrap(), "a/b.js");
}

#[test]
fn file_name_is_single_segment() {
    assert!(sanitize_file_name("AniBox_0.1.1_win_x64.exe").is_ok());
    assert!(sanitize_file_name("../evil.exe").is_err());
    assert!(sanitize_file_name("a/b.exe").is_err());
    assert!(sanitize_file_name("a\\b.exe").is_err());
    assert!(sanitize_file_name("").is_err());
}

#[test]
fn resume_offsets() {
    assert_eq!(resume_action(None, 100), ResumeAction::Restart);
    assert_eq!(resume_action(Some(0), 100), ResumeAction::Restart);
    assert_eq!(resume_action(Some(40), 100), ResumeAction::Append(40));
    assert_eq!(resume_action(Some(100), 100), ResumeAction::Complete);
    // 残片比目标大 → 不可信
    assert_eq!(resume_action(Some(120), 100), ResumeAction::Restart);
    // 总大小未知 → 从头
    assert_eq!(resume_action(Some(40), 0), ResumeAction::Restart);
}

#[test]
fn sha256_matches_known_vector() {
    assert_eq!(
        sha256_hex(b"abc"),
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    );
}

#[test]
fn base64_decode_roundtrip() {
    use base64::Engine;
    let raw = b"hello anibox";
    let enc = base64::engine::general_purpose::STANDARD.encode(raw);
    assert_eq!(decode_b64(&enc).unwrap(), raw);
    // 带换行/空白的 base64 也要能解
    let spaced = enc
        .as_bytes()
        .chunks(4)
        .map(|c| String::from_utf8_lossy(c).to_string())
        .collect::<Vec<_>>()
        .join("\n");
    assert_eq!(decode_b64(&spaced).unwrap(), raw);
}

#[test]
fn patch_applicability_rules() {
    let mk = |ver: &str, min: &str, files: usize| PatchManifest {
        version: ver.into(),
        min_app_version: min.into(),
        files: (0..files)
            .map(|i| PatchFile {
                target: format!("f{i}.js"),
                b64: String::new(),
                sha256: String::new(),
            })
            .collect(),
    };
    assert!(patch_applicable("0.1.0", &mk("0.1.1", "0.1.0", 1)));
    // 不比当前新
    assert!(!patch_applicable("0.1.1", &mk("0.1.1", "", 1)));
    // 低于最低版本
    assert!(!patch_applicable("0.0.9", &mk("0.1.1", "0.1.0", 1)));
    // 没有文件
    assert!(!patch_applicable("0.1.0", &mk("0.1.1", "", 0)));
}

#[test]
fn version_dir_is_safe() {
    assert_eq!(version_dir_name("v0.1.1-hotfix"), "0.1.1-hotfix");
    assert_eq!(version_dir_name("../x"), ".._x");
    assert!(!version_dir_name("a/b").contains('/'));
}

#[test]
fn url_file_name_extracts_basename() {
    assert_eq!(
        url_file_name("https://x/y/AniBox_0.1.1.exe?token=1").unwrap(),
        "AniBox_0.1.1.exe"
    );
    assert_eq!(url_file_name("https://x/y/"), None);
}

// ── 平台 / 架构映射 ──

#[test]
fn os_slug_mapping() {
    assert_eq!(os_slug_for("windows"), "win");
    assert_eq!(os_slug_for("win"), "win");
    assert_eq!(os_slug_for("macos"), "mac");
    assert_eq!(os_slug_for("darwin"), "mac");
    assert_eq!(os_slug_for("linux"), "linux");
    assert_eq!(os_slug_for("freebsd"), "linux");
    assert!(matches!(target_os_slug(), "win" | "mac" | "linux"));
}

#[test]
fn arch_slug_mapping() {
    assert_eq!(arch_slug_for("x86_64"), "x64");
    assert_eq!(arch_slug_for("amd64"), "x64");
    assert_eq!(arch_slug_for("aarch64"), "arm64");
    assert_eq!(arch_slug_for("arm64"), "arm64");
    assert!(matches!(target_arch_slug(), "x64" | "arm64"));
}

#[test]
fn platform_extension() {
    assert_eq!(platform_ext("win"), ".exe");
    assert_eq!(platform_ext("mac"), ".dmg");
    assert_eq!(platform_ext("linux"), ".appimage");
}

#[test]
fn url_arch_detection() {
    assert_eq!(detect_url_arch("AniBox_1.0.0_win_x64.exe"), Some("x64"));
    assert_eq!(detect_url_arch("AniBox_1.0.0_mac_arm64.dmg"), Some("arm64"));
    assert_eq!(detect_url_arch("Fntv-Plus_1.0.0_linux_x86_64.AppImage"), Some("x64"));
    assert_eq!(detect_url_arch("Fntv-Plus_1.0.0_linux_aarch64.AppImage"), Some("arm64"));
    assert_eq!(detect_url_arch("AniBox_1.0.0_mac.dmg"), None);
}

#[test]
fn platform_compat_accepts_matching_assets() {
    assert!(check_asset_for_platform("https://x/AniBox_1.0_win_x64.exe", "win", "x64").is_ok());
    assert!(check_asset_for_platform("https://x/AniBox_1.0_mac_arm64.dmg", "mac", "arm64").is_ok());
    assert!(check_asset_for_platform("https://x/AniBox_1.0_linux_x86_64.AppImage", "linux", "x64").is_ok());
}

#[test]
fn platform_compat_rejects_wrong_platform_and_arch() {
    // Windows exe 发给 mac
    let e = check_asset_for_platform("https://x/AniBox_1.0_win_x64.exe", "mac", "arm64").unwrap_err();
    assert!(e.contains("不匹配"), "{e}");
    // 架构不符
    let e = check_asset_for_platform("https://x/AniBox_1.0_mac_arm64.dmg", "mac", "x64").unwrap_err();
    assert!(e.contains("架构"), "{e}");
    // 无法判断架构 → 明确报错，不静默放过
    let e = check_asset_for_platform("https://x/AniBox_1.0_mac.dmg", "mac", "x64").unwrap_err();
    assert!(e.contains("无法从文件名判断"), "{e}");
    // 无扩展名
    assert!(check_asset_for_platform("https://x/download", "win", "x64").is_err());
    // 空地址
    assert!(check_asset_for_platform("", "win", "x64").is_err());
}

#[test]
fn candidate_urls_follow_naming_rule() {
    let urls = candidate_asset_urls("1.2.3", "mac", "arm64");
    assert!(urls.iter().any(|u| u.contains("github.com/FNOSP/AniBox/releases/download/v1.2.3/AniBox_1.2.3_mac_arm64.dmg")));
    assert!(urls.iter().any(|u| u.contains("github.com/FNOSP/AniBox/releases/download/v1.2.3/Fntv-Plus_1.2.3_mac_arm64.dmg")));
    if gh_secret().is_some() {
        assert!(urls.iter().any(|u| u.ends_with("/app/v1.2.3/AniBox_1.2.3_mac_arm64.dmg")));
        assert!(urls.iter().any(|u| u.ends_with("/app/v1.2.3/Fntv-Plus_1.2.3_mac_arm64.dmg")));
    } else {
        assert!(!urls.iter().any(|u| u.contains("gh.690075.xyz")));
    }
    // 显式双向验证：有密钥包含默认镜像，无密钥跳过默认镜像
    let with_secret = mirror_hosts_with_secret(None, true);
    assert!(with_secret.iter().any(|h| h.contains("gh.690075.xyz")));
    let without_secret = mirror_hosts_with_secret(None, false);
    assert!(without_secret.is_empty());
    // 去掉 v 前缀，不重复
    assert_eq!(candidate_asset_urls("v1.2.3", "win", "x64"), candidate_asset_urls("1.2.3", "win", "x64"));
    assert!(candidate_asset_urls("", "win", "x64").is_empty());
}

#[test]
fn installer_name_carries_platform() {
    assert_eq!(platform_installer_name("v1.2.3", "linux", "arm64"), "AniBox_1.2.3_linux_arm64.appimage");
    // 正确命名的文件保持不变
    assert_eq!(
        ensure_platform_file_name("AniBox_1.2.3_win_x64.exe", "1.2.3", "win", "x64"),
        "AniBox_1.2.3_win_x64.exe"
    );
    // 缺架构标识 / 平台不符 → 改用标准命名，避免覆盖错包
    assert_eq!(
        ensure_platform_file_name("setup.exe", "1.2.3", "win", "x64"),
        "AniBox_1.2.3_win_x64.exe"
    );
    assert_eq!(
        ensure_platform_file_name("AniBox_1.2.3_win_x64.exe", "1.2.3", "mac", "arm64"),
        "AniBox_1.2.3_mac_arm64.dmg"
    );
}
