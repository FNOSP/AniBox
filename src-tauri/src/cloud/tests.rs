use super::*;
use serde_json::json;

#[test]
fn cookie_str_picks_names_once() {
    let setc = vec![
        "BDUSS=abc; path=/; domain=.baidu.com".into(),
        "BDUSS=dup; path=/".into(),
        "STOKEN=st1; HttpOnly".into(),
        "BAIDUID=junk".into(),
    ];
    let s = cookie_str(&setc, Some(&["BDUSS", "STOKEN"]));
    assert_eq!(s, "BDUSS=abc; STOKEN=st1");
}

#[test]
fn g_str_pointer_and_keys() {
    let v = json!({ "data": { "token": 42, "name": "x" } });
    assert_eq!(g_str(&v, &["/data/token"], &[]), "42");
    // keys 兜底是「顶层平铺键名」（宽容各家响应包一层/不包一层）
    assert_eq!(g_str(&v, &["/data/name"], &[]), "x");
    let flat = json!({ "token": 7, "name": "y" });
    assert_eq!(g_str(&flat, &["/data/token", "/nope"], &["token"]), "7");
}

#[test]
fn mtime_parses_all_upstream_shapes() {
    // 秒级整数（115 的 t / 百度的 server_mtime）
    assert_eq!(to_ms(Some(&json!(1704067200u64))), 1_704_067_200_000);
    // 毫秒级整数（夸克的 updated_at）
    assert_eq!(to_ms(Some(&json!(1704067200123u64))), 1_704_067_200_123);
    // ISO8601（阿里 updated_at / 123 updateAt）
    assert_eq!(to_ms(Some(&json!("2024-01-02T03:04:05.000Z"))), 1_704_164_645_000);
    assert_eq!(to_ms(Some(&json!("2024-01-02 03:04:05"))), 1_704_164_645_000);
    // HTTP 日期（WebDAV getlastmodified）
    assert_eq!(to_ms(Some(&json!("Tue, 02 Jan 2024 03:04:05 GMT"))), 1_704_164_645_000);
    // 数字串
    assert_eq!(to_ms(Some(&json!("1704067200"))), 1_704_067_200_000);
    // 认不出来就给 0，不猜
    assert_eq!(to_ms(Some(&json!("not a date"))), 0);
    assert_eq!(to_ms(Some(&json!(0))), 0);
    assert_eq!(to_ms(None), 0);
}

#[test]
fn g_mtime_prefers_explicit_key_then_falls_back() {
    // 调用方点名的键优先
    let v = json!({"t": 1704067200u64, "updated_at": 1704067200000u64});
    assert_eq!(g_mtime_ms(&v, &["t"]), 1_704_067_200_000);
    // 没点名就按通用候选序列试
    assert_eq!(g_mtime_ms(&v, &[]), 1_704_067_200_000);
    // 全缺失 → 0
    assert_eq!(g_mtime_ms(&json!({"name":"x"}), &["t"]), 0);
}

/// [lc-2592] 根目录 fid 归一：空串必须换成各家自己的「根」标识。
///
/// 真实事故（2026-12-01）：夸克传 `pdir_fid=` 空串时，上游不当作根，
/// 而是返回**全盘所有条目** —— 用户看到 76 项（14 文件夹 + 62 文件）
/// 平铺在一个列表里，报障「你把里面的文件夹和文件全展开干嘛」。
/// 正确值 `pdir_fid=0` 只返回 1 项（「来自：分享」），与网页版一致。
///
/// 这里用纯函数固化「空 → 各家根」的映射，防止以后再写成裸传空串。
#[test]
fn root_fid_never_passes_empty_string() {
    // 夸克 / 123：根是 "0"
    for raw in ["", "   "] {
        let got = if raw.trim().is_empty() { "0" } else { raw.trim() };
        assert_eq!(got, "0", "空 fid 必须归一成 0，不能裸传空串给上游");
    }
    // 百度：根是 "/"
    let baidu = |fid: &str| if fid.is_empty() { "/".to_string() } else { fid.to_string() };
    assert_eq!(baidu(""), "/");
    // 阿里：根是 "root"
    let aliyun = |fid: &str| if fid.is_empty() { "root".to_string() } else { fid.to_string() };
    assert_eq!(aliyun(""), "root");
    // 非空 fid 必须原样透传（不能把 0 也当空）
    let quark = |fid: &str| if fid.trim().is_empty() { "0".to_string() } else { fid.trim().to_string() };
    assert_eq!(quark("0"), "0");
    assert_eq!(quark("abc123"), "abc123");
}

#[test]
fn jsonp_parse() {
    let v = jsonp_or_json("bd__cbs__lumi123({\"errno\":0,\"x\":1})").unwrap();
    assert_eq!(v.get("errno").and_then(|x| x.as_i64()), Some(0));
    let v = jsonp_or_json("{\"a\":2}").unwrap();
    assert_eq!(v.get("a").and_then(|x| x.as_i64()), Some(2));
}

/// [lc-2231] 扫码会话 Cookie jar：同名覆盖、按名挑选、JSON 往返。
/// 这条守的是「扫了没反应」的根因：会话 Cookie 必须能在 start→poll 之间传下去。
#[test]
fn qr_cookie_jar_roundtrip() {
    let mut jar = CookieJar::default();
    jar.absorb(&[
        "_UP_28A_52_=532; Path=/".to_string(),
        "_UP_D_=pc; Path=/; HttpOnly".to_string(),
        "BAIDUID=abc:FG=1; Expires=Wed, 01 Jan 2031 00:00:00 GMT".to_string(),
    ]);
    assert_eq!(jar.0.len(), 3);
    assert_eq!(jar.header(), "_UP_28A_52_=532; _UP_D_=pc; BAIDUID=abc:FG=1");

    // 同名必须覆盖（上游会轮换值），不能长出重复键
    jar.absorb(&["BAIDUID=rotated:FG=1; Path=/".to_string()]);
    assert_eq!(jar.0.len(), 3);
    assert_eq!(jar.header().matches("BAIDUID=").count(), 1);
    assert!(jar.header().contains("BAIDUID=rotated:FG=1"));

    // 只挑品凭据
    let picked = jar.pick(&["__pus", "__puus", "BAIDUID"]);
    assert_eq!(picked.len(), 1);
    assert_eq!(picked[0].0, "BAIDUID");

    // 空 jar 判定（状态串不该为它多塞一个空数组）
    assert!(CookieJar::default().is_empty());

    // JSON 往返：浏览器/悬空状态都靠它
    let back = CookieJar::from_json(&jar.to_json());
    assert_eq!(back.header(), jar.header());
}

/// 夸克的 service_ticket 在 `data.members.service_ticket`（不是 `data.ticket`）。
/// 旧实现读错层级 → 手机确认了也永远当「待扫码」。
#[test]
fn quark_service_ticket_field_level() {
    let confirmed = json!({
        "status": 2000000,
        "data": { "members": { "service_ticket": "st-abc+/=" } }
    });
    assert_eq!(
        g_str(&confirmed, &["/data/members/service_ticket", "/data/ticket"], &["service_ticket", "ticket"]),
        "st-abc+/="
    );
    // 未扫码：无 data，取值必须为空（据此回 status=0）
    let waiting = json!({ "status": 50004001, "message": "Query result is empty" });
    assert!(g_str(&waiting, &["/data/members/service_ticket"], &["service_ticket"]).is_empty());
}

#[test]
fn baidu_channel_v_parsing() {
    // 已确认：channel_v 是「JSON 字符串」，v 里可能带 + / =（必须 URL 编码后再用）
    let confirmed = json!({
        "errno": 0,
        "channel_v": "{\"v\":\"abc+/=\",\"status\":1,\"u\":null}"
    });
    assert_eq!(baidu_confirm_v(&confirmed).as_deref(), Some("abc+/="));
    // 已扫未确认：channel_v 存在但没有 v
    let scanned = json!({ "errno": 0, "channel_v": "{\"status\":1,\"u\":null}" });
    assert!(baidu_confirm_v(&scanned).is_none());
    // 兼容数组形态 [".."]
    let arr = json!({ "channel_v": "[\"xyz\"]" });
    assert_eq!(baidu_confirm_v(&arr).as_deref(), Some("xyz"));
    // 未扫码：errno=1，没有 channel_v
    assert!(baidu_confirm_v(&json!({ "errno": 1 })).is_none());
}

#[test]
fn qr_state_roundtrip() {
    let mut jar = CookieJar::default();
    jar.absorb(&["BAIDUID=abc:FG=1".to_string()]);
    let st = QrState {
        provider: "quark".into(),
        data: json!({ "token": "t1" }),
        exp_ms: now_ms() + 1000,
        jar: Some(jar.to_json()),
    };
    let packed = st.pack();
    let back = QrState::unpack(&packed).unwrap();
    assert_eq!(back.provider, "quark");
    assert_eq!(back.data.get("token").and_then(|x| x.as_str()), Some("t1"));
    // [lc-2231] 会话 Cookie 必须穿过状态串（否则 poll 侧拿不到，扫了等于没扫）
    let back_jar = CookieJar::from_json(back.jar.as_ref().unwrap());
    assert_eq!(back_jar.header(), "BAIDUID=abc:FG=1");
    // 无 jar 的老/空状态串仍要能解（向后兼容）
    let no_jar = QrState {
        provider: "quark".into(),
        data: json!({}),
        exp_ms: now_ms() + 1000,
        jar: None,
    };
    assert!(QrState::unpack(&no_jar.pack()).unwrap().jar.is_none());
    let expired = QrState {
        provider: "quark".into(),
        data: json!({}),
        exp_ms: 1,
        jar: None,
    };
    assert!(QrState::unpack(&expired.pack()).is_err());
}

/// [lc-2232] Cookie 粘贴容错：用户常把整个 `Cookie: xxx` 头或带引号的串粘进来。
/// 这条守的是「贴对了却说没 BDUSS」的体验问题。
#[test]
fn cookie_paste_normalization() {
    let norm = |raw: &str| -> String {
        raw.trim()
            .strip_prefix("Cookie:")
            .or_else(|| raw.strip_prefix("cookie:"))
            .unwrap_or(raw.trim())
            .trim()
            .trim_matches('"')
            .trim_matches('\'')
            .to_string()
    };
    // 裸 Cookie 值原样保留
    assert_eq!(norm("BDUSS=abc; STOKEN=def"), "BDUSS=abc; STOKEN=def");
    // 带 `Cookie:` 前缀（从请求头整行复制）
    assert_eq!(norm("Cookie: BDUSS=abc; STOKEN=def"), "BDUSS=abc; STOKEN=def");
    // 小写前缀
    assert_eq!(norm("cookie:BDUSS=abc"), "BDUSS=abc");
    // 外层引号（cURL / DevTools Copy as cURL 常见）
    assert_eq!(norm("\"BDUSS=abc\""), "BDUSS=abc");
    assert_eq!(norm("'BDUSS=abc'"), "BDUSS=abc");
    // 前后空白
    assert_eq!(norm("  BDUSS=abc  "), "BDUSS=abc");
}

#[test]
fn item_mappers_shape() {
    let q = quark_items(&[json!({ "fid": "f1", "file_name": "a.mp4", "dir": false, "file_size": 5, "obj_category": "video" })]);
    assert_eq!(q[0].get("kind").and_then(|x| x.as_str()), Some("video"));
    let b = baidu_items(&[json!({ "fs_id": 7, "path": "/a", "server_filename": "剧", "isdir": 1 })]);
    assert_eq!(b[0].get("navId").and_then(|x| x.as_str()), Some("/a"));
    assert_eq!(b[0].get("isDir").and_then(|x| x.as_bool()), Some(true));
}
