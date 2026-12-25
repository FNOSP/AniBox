use super::*;
use crate::config::Config;
use serde_json::json;

#[test]
fn seek_format_is_hh_mm_ss() {
    assert_eq!(format_seek(0.0), "00:00:00");
    assert_eq!(format_seek(59.9), "00:00:59");
    assert_eq!(format_seek(3661.0), "01:01:01");
    assert_eq!(format_seek(36000.0), "10:00:00");
    assert_eq!(format_seek(-5.0), "00:00:00");
    assert_eq!(format_seek(f64::NAN), "00:00:00");
}

#[test]
fn seek_skipped_near_end() {
    assert!(should_seek(10.0, 100.0));
    assert!(should_seek(98.0, 100.0)); // 恰好 98%
    assert!(!should_seek(99.0, 100.0)); // 太靠近片尾
    assert!(!should_seek(0.0, 100.0));
    // 时长未知时允许续播
    assert!(should_seek(10.0, 0.0));
}

#[test]
fn potplayer_args_order_and_subs() {
    let subs = vec![
        r"C:\a b\sub.vtt".to_string(),
        "  ".to_string(),
        r"D:\danmaku.ass".to_string(),
    ];
    let args = build_potplayer_args("http://x/y.mp4", 61.0, 600.0, &subs);
    assert_eq!(
        args,
        vec![
            "http://x/y.mp4".to_string(),
            "/seek=00:01:01".to_string(),
            r"-sub=C:\a b\sub.vtt".to_string(),
            r"-sub=D:\danmaku.ass".to_string(),
        ]
    );
}

#[test]
fn potplayer_args_without_seek_or_subs() {
    let args = build_potplayer_args("http://x/y.mp4", 0.0, 0.0, &[]);
    assert_eq!(args, vec!["http://x/y.mp4".to_string()]);
}

#[test]
fn player_kind_defaults_to_mpv_and_resolves() {
    // [bundle-mpv] 默认 mpv_path 为空，真实路径由 config::load 的
    // resolve_bundled_paths 注入；这里模拟已解析后的配置。
    let mut cfg = Config::default();
    cfg.mpv_path = "mpv.exe".into();
    let (kind, path) = resolve_player(&cfg).unwrap();
    assert_eq!(kind, "mpv");
    assert_eq!(path, cfg.mpv_path);

    let mut c2 = Config::default();
    c2.player_kind = "potplayer".into();
    c2.potplayer_path = String::new();
    // 没装 PotPlayer 的环境返回 Err；装了则 Ok。两者都接受，但不能 panic。
    let _ = resolve_player(&c2);

    let mut c3 = Config::default();
    c3.player_kind = "weird".into();
    assert!(resolve_player(&c3).is_err());
}

#[test]
fn validate_potplayer_rejects_non_exe_and_missing() {
    assert!(validate_potplayer_path("").is_err());
    assert!(validate_potplayer_path(r"C:\definitely\missing\PotPlayerMini64.exe").is_err());

    let dir = std::env::temp_dir().join(format!("anibox-potplayer-test-{}", std::process::id()));
    let _ = std::fs::create_dir_all(&dir);
    let txt = dir.join("not-an-exe.txt");
    std::fs::write(&txt, b"x").unwrap();
    assert!(validate_potplayer_path(txt.to_string_lossy().as_ref()).is_err());

    let exe = dir.join("PotPlayerMini64.EXE");
    std::fs::write(&exe, b"MZ").unwrap();
    let resolved = validate_potplayer_path(exe.to_string_lossy().as_ref()).unwrap();
    assert!(resolved.to_lowercase().ends_with("potplayermini64.exe"));
    assert!(!resolved.starts_with(r"\\?\"));
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn relay_register_lookup_and_headers() {
    // [lc-1749] 不 clear 全局表（并行测试会互相清掉对方刚注册的目标 → e2e 随机 404）。
    let target = RelayTarget {
        url: "https://example.test/a.m3u8".into(),
        headers: HttpHeaders::new(Some(" https://ref.test/ ".into()), Some(" UA/1 ".into())),
    };
    let id = relay_register(target.clone());
    assert_eq!(id.len(), 16);
    assert!(relay_url(&id).ends_with(&format!("/relay/{id}")));

    let got = relay_lookup(&id).expect("应能查回目标");
    assert_eq!(got.url, "https://example.test/a.m3u8");
    assert_eq!(got.headers.referer.as_deref(), Some("https://ref.test/"));
    assert_eq!(got.headers.user_agent.as_deref(), Some("UA/1"));

    let hs = relay_upstream_headers(&got, Some("bytes=0-1023"));
    assert_eq!(
        hs,
        vec![
            ("referer".to_string(), "https://ref.test/".to_string()),
            ("user-agent".to_string(), "UA/1".to_string()),
            ("range".to_string(), "bytes=0-1023".to_string()),
        ]
    );
    assert!(relay_lookup("nope").is_none());
}

#[test]
fn headers_normalize_and_needs_relay() {
    let h = HttpHeaders::new(Some("  ".into()), None);
    assert!(!h.needs_relay());
    let h2 = HttpHeaders::new(None, Some("UA".into()));
    assert!(h2.needs_relay());
    assert_eq!(h2.user_agent.as_deref(), Some("UA"));
}

#[test]
fn hls_detection() {
    assert!(looks_like_hls("https://x/a.m3u8"));
    assert!(looks_like_hls("https://x/a.M3U8?token=1"));
    assert!(looks_like_hls("https://x/a.m3u"));
    assert!(!looks_like_hls("https://x/a.mp4"));
    assert!(!looks_like_hls("https://x/a.m3u8x"));
}

#[test]
fn display_name_sanitizes_and_falls_back() {
    assert_eq!(
        sanitize_display_name(" 葬送的芙莉莲 - S01E01: 冒险的终点 "),
        "葬送的芙莉莲 - S01E01_ 冒险的终点"
    );
    assert_eq!(
        sanitize_display_name(r#"a/b\c:d*e?f"g<h>i|j"#),
        "a_b_c_d_e_f_g_h_i_j"
    );
    assert_eq!(sanitize_display_name("   "), "video");
    assert_eq!(sanitize_display_name("..."), "video");
}

#[test]
fn relay_url_named_encodes_readable_name() {
    let u = relay_url_named("abc123", "剧名 - S01E04: 集标题");
    assert!(u.starts_with("http://127.0.0.1:22349/relay/abc123/"));
    assert!(u.ends_with(".mp4"));
    assert!(!u.contains(' '));
    let last = u.rsplit('/').next().unwrap();
    let stem = last.trim_end_matches(".mp4");
    let decoded = urlencoding::decode(stem).unwrap();
    assert_eq!(decoded.as_ref(), "剧名 - S01E04_ 集标题");
}

#[test]
fn relay_id_from_path_ignores_readable_tail() {
    assert_eq!(relay_id_from_path("/relay/abc"), Some("abc"));
    assert_eq!(relay_id_from_path("/relay/abc/%E5%89%A7%E5%90%8D.mp4"), Some("abc"));
    assert_eq!(relay_id_from_path("/relay/"), None);
    assert_eq!(relay_id_from_path("/other/abc"), None);
}

#[test]
fn hls_playlist_rewrites_relative_uris() {
    let base = url::Url::parse("https://cdn.test/hls/index.m3u8").unwrap();
    let body = "#EXTM3U\n#EXTINF:10,\nseg-1.ts\n/abs/seg-2.ts\nhttps://other/x.ts\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n";
    // 无头场景：绝对化直连源站（旧行为不变）
    let out = rewrite_hls_playlist(body, &base, None);
    assert!(out.contains("https://cdn.test/hls/seg-1.ts"));
    assert!(out.contains("https://cdn.test/abs/seg-2.ts"));
    assert!(out.contains("https://other/x.ts"));
    assert!(out.contains("URI=\"https://cdn.test/hls/key.bin\""));
    assert!(out.contains("#EXTINF:10,"));
    assert!(is_hls_content_type("application/vnd.apple.mpegurl"));
    assert!(!is_hls_content_type("video/mp4"));
}

#[test]
fn relay_sub_resource_parses_wrapped_and_ignores_names() {
    let enc = urlencoding::encode("https://cdn.test/hls/seg-1.ts?token=a b");
    assert_eq!(
        relay_sub_resource(&format!("/relay/abc/~u/{enc}"), "abc").as_deref(),
        Some("https://cdn.test/hls/seg-1.ts?token=a b")
    );
    assert_eq!(relay_sub_resource("/relay/abc/%E5%89%A7%E5%90%8D.mp4", "abc"), None);
    assert_eq!(relay_sub_resource("/relay/abc", "abc"), None);
    assert_eq!(relay_sub_resource("/relay/abc/~u/ftp://x", "abc"), None);
}

/// [lc-1751] 解码形态：播放器把百分号编码解码成原文再发请求时，`~u` 后是字面
/// URL（含 `?query`）。解析必须保留查询串（丢 token = 分段 403）。
#[test]
fn relay_sub_resource_keeps_query_in_decoded_form() {
    // 解码形态（字面 URL，查询串在 ? 之后）
    assert_eq!(
        relay_sub_resource("/relay/abc/~u/https://cdn.test/hls/seg-1.ts?token=ab&sig=1", "abc")
            .as_deref(),
        Some("https://cdn.test/hls/seg-1.ts?token=ab&sig=1")
    );
    // 编码形态（%3F 在路径里）——与旧行为一致
    let enc = urlencoding::encode("https://cdn.test/hls/seg-1.ts?token=ab");
    assert_eq!(
        relay_sub_resource(&format!("/relay/abc/~u/{enc}"), "abc").as_deref(),
        Some("https://cdn.test/hls/seg-1.ts?token=ab")
    );
    // 可读名段带了无关查询串也不影响（无 ~u → 播放列表本体）
    assert_eq!(
        relay_sub_resource("/relay/abc/%E5%89%A7%E5%90%8D.mp4?range=0-", "abc"),
        None
    );
}

/// [lc-1751] PotPlayer 面板追加顺序：自然集序尾部环绕（对标 Fntv-Plus rotate+/add）。
#[test]
fn panel_append_order_wraps_naturally() {
    assert_eq!(panel_append_order(0, 0), Vec::<usize>::new());
    assert_eq!(panel_append_order(1, 0), Vec::<usize>::new());
    assert_eq!(panel_append_order(3, 0), vec![1, 2]);
    assert_eq!(panel_append_order(3, 1), vec![2, 0]);
    assert_eq!(panel_append_order(3, 2), vec![0, 1]);
    assert_eq!(panel_append_order(5, 2), vec![3, 4, 0, 1]);
    // clicked 越界钳制到最后一个
    assert_eq!(panel_append_order(3, 9), vec![0, 1]);
}

#[test]
fn relay_url_named_ext_picks_hls_extension() {
    assert!(relay_url_named_ext("abc123", "ju", "m3u8").ends_with(".m3u8"));
}

/// [lc-1749] 有头场景：分片/密钥 URI 一律包回 relay（`~u`），分段请求才能带头。
#[test]
fn hls_playlist_wraps_uris_through_relay_when_headers() {
    let base = url::Url::parse("https://cdn.test/hls/index.m3u8").unwrap();
    let body = "#EXTM3U\n#EXTINF:10,\nseg-1.ts\nhttps://other/x.ts\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n";
    let prefix = "http://127.0.0.1:22349/relay/abcd0123abcd0123";
    let out = rewrite_hls_playlist(body, &base, Some(prefix));
    let wrap = |u: &str| format!("{prefix}/~u/{}", urlencoding::encode(u));
    assert!(out.contains(&wrap("https://cdn.test/hls/seg-1.ts")));
    assert!(out.contains(&wrap("https://other/x.ts")));
    assert!(out.contains(&format!("URI=\"{}\"", wrap("https://cdn.test/hls/key.bin"))));
    // 包装出的分片路径要能被 relay_sub_resource 完整还原（含查询串）
    let seg = wrap("https://cdn.test/hls/seg-1.ts");
    let path = seg.trim_start_matches("http://127.0.0.1:22349");
    assert_eq!(
        relay_sub_resource(path, "abcd0123abcd0123").as_deref(),
        Some("https://cdn.test/hls/seg-1.ts")
    );
}

#[test]
fn parse_http_request_head() {
    let head = "GET /relay/abc?x=1 HTTP/1.1\r\nRange: bytes=10-\r\nUser-Agent: test\r\n";
    let (method, target, headers) = parse_request(head).unwrap();
    assert_eq!(method, "GET");
    assert_eq!(target, "/relay/abc?x=1");
    assert_eq!(headers.get("range").map(String::as_str), Some("bytes=10-"));
    assert_eq!(headers.get("user-agent").map(String::as_str), Some("test"));
}

/// 端到端：本地 relay 把 Range 与 Referer/UA 转发给上游，并把 206 原样回给客户端。
/// [lc-1749] 追加 HLS 分段代转段：有头 HLS 的播放列表分片被包回 relay（`~u`），
/// 客户端（模拟 PotPlayer）请求包装后的分片地址时，relay 解码绝对地址并带**同一套
/// Referer/UA** 代取 —— 这是「HLS 在线源在 PotPlayer 模式可播」的关键（旧版在此
/// 直接拒播）。全部走 127.0.0.1，不触外网。
/// [lc-1751] 追加三段真实时序场景：
///   ⓪ **秒连竞态**：`ensure_relay` 返回后**立即**并发连接（模拟 PotPlayer 秒开）——
///      监听 bind 在 ensure_relay 内同步完成、accept 循环异步起步，连接先进内核
///      backlog，8 连发必须全部 200（此前真机 502 的怀疑方向之一，就此钉死）；
///   ③ **非 http(s) 目标回归**：本地文件路径被误注册成转发目标（lc-1751 修复前的
///      真机根因）必须立刻 400 + 明确文案，不再是含糊的 502 builder error；
///   ④ **无头 HLS 直通**（库内 NAS-HLS 经 Go 代理的形态）：无 Referer/UA 时分片
///      绝对化直连源站、不包 `~u`。
///
/// 注意：所有 e2e 流程合在**同一个** #[tokio::test] 里 —— relay 监听 22349 的
/// 生命周期跟所属 runtime 走，拆成多个测试在 `--test-threads=1` 下必挂（上一个
/// 测试的 runtime 连同监听一起销毁，端口又卡 TIME_WAIT，本测试重绑失败）。
#[tokio::test]
async fn relay_forwards_range_and_headers() {
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    // 假源站 ①：mp4 直链（Range 场景），收 1 个连接，请求头经 oneshot 回传。
    let listener = tokio::net::TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
    let addr = listener.local_addr().unwrap();
    let (tx, rx) = tokio::sync::oneshot::channel();
    tokio::spawn(async move {
        let (mut s, _) = listener.accept().await.unwrap();
        let mut buf = [0u8; 2048];
        let n = s.read(&mut buf).await.unwrap();
        let req = String::from_utf8_lossy(&buf[..n]).to_string();
        let _ = tx.send(req);
        let body = b"hello-range";
        let head = format!(
            "HTTP/1.1 206 Partial Content\r\nContent-Length: {}\r\nContent-Range: bytes 0-10/100\r\nContent-Type: video/mp4\r\n\r\n",
            body.len()
        );
        s.write_all(head.as_bytes()).await.unwrap();
        s.write_all(body).await.unwrap();
        s.flush().await.unwrap();
    });

    // 假源站 ②：/hls/index.m3u8 返回相对分片列表；其余路径返回分片字节。
    // 收 2 个连接（播放列表 + 分片），各记一份请求头。
    let hls_listener = tokio::net::TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
    let hls_addr = hls_listener.local_addr().unwrap();
    let seen = std::sync::Arc::new(std::sync::Mutex::new(Vec::<String>::new()));
    let seen_c = seen.clone();
    tokio::spawn(async move {
        for _ in 0..2 {
            let Ok((mut s, _)) = hls_listener.accept().await else { break };
            let mut buf = [0u8; 4096];
            let n = s.read(&mut buf).await.unwrap();
            let req = String::from_utf8_lossy(&buf[..n]).to_string();
            seen_c.lock().unwrap().push(req.to_ascii_lowercase());
            let is_playlist = req.contains("index.m3u8");
            let (ct, body) = if is_playlist {
                ("application/vnd.apple.mpegurl", "#EXTM3U\n#EXTINF:10,\nseg-1.ts\n")
            } else {
                ("video/mp2t", "SEGDATA")
            };
            let head = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: {ct}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                body.len()
            );
            s.write_all(head.as_bytes()).await.unwrap();
            s.write_all(body.as_bytes()).await.unwrap();
            s.flush().await.unwrap();
            drop(s);
        }
    });

    // 假源站 ③（秒连竞态用）：无限接受连接，每连接回 1 字节 mp4。
    let burst_listener = tokio::net::TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
    let burst_addr = burst_listener.local_addr().unwrap();
    tokio::spawn(async move {
        loop {
            let Ok((mut s, _)) = burst_listener.accept().await else { break };
            let mut buf = [0u8; 2048];
            let _ = s.read(&mut buf).await;
            let head = "HTTP/1.1 200 OK\r\nContent-Length: 1\r\nContent-Type: video/mp4\r\nConnection: close\r\n\r\n";
            let _ = s.write_all(head.as_bytes()).await;
            let _ = s.write_all(b"B").await;
            let _ = s.flush().await;
        }
    });

    // 假源站 ④（无头 HLS 直通用）：单连接，返回相对分片播放列表。
    let plain_listener = tokio::net::TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
    let plain_addr = plain_listener.local_addr().unwrap();
    tokio::spawn(async move {
        if let Ok((mut s, _)) = plain_listener.accept().await {
            let mut buf = [0u8; 4096];
            let _ = s.read(&mut buf).await;
            let body = "#EXTM3U\n#EXTINF:10,\nseg-x.ts\n";
            let head = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                body.len()
            );
            let _ = s.write_all(head.as_bytes()).await;
            let _ = s.write_all(body.as_bytes()).await;
            let _ = s.flush().await;
        }
    });

    // （[lc-1749] 不 clear 全局表：并行测试会互相清掉对方的目标 → 随机 404）

    // ── ⓪ [lc-1751] 秒连竞态：bind 完成后**零等待**并发连接，必须全部 200 ──
    let burst_id = relay_register(RelayTarget {
        url: format!("http://{burst_addr}/burst.mp4"),
        headers: HttpHeaders::default(),
    });
    ensure_relay().await.unwrap();
    let mut burst = Vec::new();
    for _ in 0..8 {
        let u = relay_url(&burst_id);
        burst.push(tokio::spawn(async move {
            reqwest::Client::new().get(&u).send().await.unwrap().status()
        }));
    }
    for h in burst {
        assert_eq!(
            h.await.unwrap(),
            reqwest::StatusCode::OK,
            "ensure_relay 返回后立即连接（PotPlayer 秒开时序）必须成功"
        );
    }

    // ── ① Range/头透传（原有断言，保持不变）──
    let id = relay_register(RelayTarget {
        url: format!("http://{addr}/video.mp4"),
        headers: HttpHeaders::new(Some("https://ref.test/".into()), Some("UA/9".into())),
    });
    // ⓪ 已 ensure 过：这里走 AddrInUse → 连接探测 → 复用路径（生产里每次播放都会经过）
    ensure_relay().await.unwrap();

    let resp = reqwest::Client::new()
        .get(relay_url(&id))
        .header("range", "bytes=0-10")
        .send()
        .await
        .unwrap();
    assert_eq!(resp.status(), reqwest::StatusCode::PARTIAL_CONTENT);
    assert_eq!(
        resp.headers().get("content-range").unwrap(),
        "bytes 0-10/100"
    );
    let body = resp.bytes().await.unwrap();
    assert_eq!(&body[..], b"hello-range");

    let upstream = rx.await.unwrap().to_ascii_lowercase();
    assert!(upstream.contains("range: bytes=0-10"), "Range 必须透传: {upstream}");
    assert!(upstream.contains("referer: https://ref.test/"), "Referer 必须转发: {upstream}");
    assert!(upstream.contains("user-agent: ua/9"), "UA 必须转发: {upstream}");

    // ── ② [lc-1749] 有头 HLS：分片包回 relay 代转 ──
    let hls_id = relay_register(RelayTarget {
        url: format!("http://{hls_addr}/hls/index.m3u8"),
        headers: HttpHeaders::new(Some("https://ref.test/".into()), Some("UA/9".into())),
    });
    // 播放列表：分片被包回 relay
    let resp = reqwest::Client::new().get(relay_url(&hls_id)).send().await.unwrap();
    assert_eq!(resp.status(), reqwest::StatusCode::OK);
    assert!(resp
        .headers()
        .get("content-type")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .contains("mpegurl"));
    let body = resp.text().await.unwrap();
    let seg_line = body
        .lines()
        .find(|l| l.starts_with(&format!("http://127.0.0.1:{RELAY_PORT}/")))
        .expect("分片 URI 应被包回 relay");
    let expected = format!(
        "http://127.0.0.1:{RELAY_PORT}/relay/{hls_id}/~u/{}",
        urlencoding::encode(&format!("http://{hls_addr}/hls/seg-1.ts"))
    );
    assert_eq!(seg_line, &expected, "播放列表分片应包装为 ~u 形态: {body}");

    // 请求包装后的分片地址 → relay 解码绝对地址代取，字节原样回传
    let resp2 = reqwest::Client::new().get(seg_line).send().await.unwrap();
    assert_eq!(resp2.status(), reqwest::StatusCode::OK);
    assert_eq!(&resp2.bytes().await.unwrap()[..], b"SEGDATA");

    // HLS 的两次上游请求（列表 + 分片）都必须带 Referer/UA
    let reqs = seen.lock().unwrap();
    assert_eq!(reqs.len(), 2, "应恰好发生两次上游请求: {reqs:?}");
    for r in reqs.iter() {
        assert!(r.contains("referer: https://ref.test/"), "Referer 必须代转: {r}");
        assert!(r.contains("user-agent: ua/9"), "UA 必须代转: {r}");
    }
    drop(reqs);

    // ── ③ [lc-1751] 回归：本地文件路径被误注册成转发目标（真机根因形态）→ 400 ──
    let bad_id = relay_register(RelayTarget {
        url: r"C:\Users\x\AppData\Local\Temp\anibox-playlist.m3u".into(),
        headers: HttpHeaders::default(),
    });
    let resp = reqwest::Client::new().get(relay_url(&bad_id)).send().await.unwrap();
    assert_eq!(
        resp.status(),
        reqwest::StatusCode::BAD_REQUEST,
        "非 http(s) 转发目标必须 400（修复前是 502 builder error → PotPlayer「服务已关闭或地址错误」）"
    );
    let body = resp.bytes().await.unwrap();
    assert_eq!(&body[..], b"relay target must be http(s)");

    // ── ④ [lc-1751] 无头 HLS 直通（库内 NAS-HLS 形态）：分片绝对化、不包 ~u ──
    let plain_id = relay_register(RelayTarget {
        url: format!("http://{plain_addr}/hls/index.m3u8"),
        headers: HttpHeaders::default(),
    });
    let resp = reqwest::Client::new().get(relay_url(&plain_id)).send().await.unwrap();
    assert_eq!(resp.status(), reqwest::StatusCode::OK);
    let body = resp.text().await.unwrap();
    assert_eq!(
        body.contains(&format!("http://{plain_addr}/hls/seg-x.ts")),
        true,
        "相对分片应绝对化为源站地址: {body}"
    );
    assert!(!body.contains("~u/"), "无头场景不应包 ~u: {body}");

    // ── ⑤ PotPlayer 切集 Relay 活跃流追踪：忽略 HEAD/小探针，仅真流（≥256KiB）触发切集 ──
    let stream_listener = tokio::net::TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
    let stream_addr = stream_listener.local_addr().unwrap();
    tokio::spawn(async move {
        loop {
            let Ok((mut s, _)) = stream_listener.accept().await else { break };
            let mut buf = [0u8; 4096];
            let Ok(n) = s.read(&mut buf).await else { continue };
            let req = String::from_utf8_lossy(&buf[..n]).to_string();
            let is_head = req.starts_with("HEAD ");
            let is_probe = req.to_ascii_lowercase().contains("range: bytes=0-65535");
            let payload_len = if is_head {
                0
            } else if is_probe {
                65536
            } else {
                (crate::potplayer_track::RELAY_ACTIVE_MIN_BYTES as usize) + 4096
            };
            let status = if is_probe {
                "206 Partial Content"
            } else {
                "200 OK"
            };
            let head = format!(
                "HTTP/1.1 {status}\r\nContent-Type: video/mp4\r\nContent-Length: {payload_len}\r\nConnection: close\r\n\r\n"
            );
            let _ = s.write_all(head.as_bytes()).await;
            if !is_head && payload_len > 0 {
                let body = vec![0x5Au8; payload_len];
                let _ = s.write_all(&body).await;
            }
            let _ = s.flush().await;
        }
    });

    let ep1_id = relay_register(RelayTarget {
        url: format!("http://{stream_addr}/ep1.mp4"),
        headers: HttpHeaders::default(),
    });
    let ep2_id = relay_register(RelayTarget {
        url: format!("http://{stream_addr}/ep2.mp4"),
        headers: HttpHeaders::default(),
    });
    let test_gen = 888_001u64;
    crate::potplayer_track::begin_session(
        test_gen,
        "series-g1",
        "fnos",
        crate::potplayer_track::PotEpisode {
            relay_id: ep1_id.clone(),
            upstream_url: "http://127.0.0.1:22346/api/v1/playvideo/ep1-guid?token=t".into(),
            item_guid: "ep1-guid".into(),
            display_stem: "测试剧 - S1E1".into(),
            episode_label: "S1E1".into(),
            duration_secs: 1440.0,
        },
    );
    crate::potplayer_track::register_episode(
        test_gen,
        crate::potplayer_track::PotEpisode {
            relay_id: ep2_id.clone(),
            upstream_url: "http://127.0.0.1:22346/api/v1/playvideo/ep2-guid?token=t".into(),
            item_guid: "ep2-guid".into(),
            display_stem: "测试剧 - S1E2".into(),
            episode_label: "S1E2".into(),
            duration_secs: 1440.0,
        },
    );

    let client = reqwest::Client::new();
    // HEAD 列表探测不能触发切集
    let _ = client.head(relay_url(&ep2_id)).send().await.unwrap();
    assert_eq!(
        crate::potplayer_track::resolve_active_episode(test_gen, Some("PotPlayer"))
            .unwrap()
            .episode
            .item_guid,
        "ep1-guid",
        "HEAD 请求绝不能误触发切集"
    );
    // 64KiB Range 探针不能触发切集
    let _ = client
        .get(relay_url(&ep2_id))
        .header("range", "bytes=0-65535")
        .send()
        .await
        .unwrap()
        .bytes()
        .await
        .unwrap();
    assert_eq!(
        crate::potplayer_track::resolve_active_episode(test_gen, Some("PotPlayer"))
            .unwrap()
            .episode
            .item_guid,
        "ep1-guid",
        "小 Range 元数据探针绝不能误触发切集"
    );
    // 真实视频流（> 256KiB）立刻触发切到第 2 集
    let _ = client
        .get(relay_url(&ep2_id))
        .send()
        .await
        .unwrap()
        .bytes()
        .await
        .unwrap();
    assert_eq!(
        crate::potplayer_track::resolve_active_episode(test_gen, Some("PotPlayer"))
            .unwrap()
            .episode
            .item_guid,
        "ep2-guid",
        "第 2 集进入视频流传输后必须自动切换追踪到第 2 集"
    );
    // 切回第 1 集也能再次识别
    let _ = client
        .get(relay_url(&ep1_id))
        .send()
        .await
        .unwrap()
        .bytes()
        .await
        .unwrap();
    assert_eq!(
        crate::potplayer_track::resolve_active_episode(test_gen, Some("PotPlayer"))
            .unwrap()
            .episode
            .item_guid,
        "ep1-guid",
        "切回第 1 集后必须切回追踪第 1 集"
    );
    crate::potplayer_track::clear_session(test_gen);
}

#[test]
fn reuse_load_commands_resets_playlist_start_before_loading() {
    let multi = reuse_load_commands(r"C:\Temp\anibox-playlist.m3u", Some(0));
    assert_eq!(
        multi,
        vec![
            json!(["set_property", "playlist-start", 0]),
            json!(["loadlist", r"C:\Temp\anibox-playlist.m3u", "replace"]),
        ]
    );

    let multi_ep3 = reuse_load_commands(r"C:\Temp\anibox-playlist.m3u", Some(2));
    assert_eq!(
        multi_ep3,
        vec![
            json!(["set_property", "playlist-start", 2]),
            json!(["loadlist", r"C:\Temp\anibox-playlist.m3u", "replace"]),
        ]
    );

    let single = reuse_load_commands(r"C:\Temp\anibox-play.m3u8", None);
    assert_eq!(
        single,
        vec![
            json!(["set_property", "playlist-start", "auto"]),
            json!(["loadfile", r"C:\Temp\anibox-play.m3u8", "replace"]),
        ]
    );
}
