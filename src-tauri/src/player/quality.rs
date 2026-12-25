//! 播放清晰度档位与多版本异步推送、以及画质/转码会话切换（switch_quality）。

use serde_json::json;
use tauri::{AppHandle, Manager};

/// [lc-2304] 起播后查询「这条目有几档清晰度」，多档才推给 mpv 底栏按钮。
///
/// 为什么放后台异步：代理要打一次飞牛 `stream/list`（有缓存，通常几十毫秒），
/// 但起播路径对延迟敏感，不该让它等。查到后写 `user-data/anibox/qualities`，
/// modernz 的观察器会 request_init 重建底栏 → 按钮出现。
///
/// **单档/空档一律写空串**（按钮不出现）：按用户要求不做假档位。
pub fn spawn_push_qualities(app: &AppHandle, cfg: &crate::config::Config, item_guid: &str) {
    if item_guid.is_empty() {
        return;
    }
    let url = crate::proxy::qualities_url(cfg, item_guid);
    let app2 = app.clone();
    tauri::async_runtime::spawn(async move {
        let Ok(client) = crate::proxy::shared_client() else {
            return;
        };
        let resp = match client.get(&url).timeout(std::time::Duration::from_secs(8)).send().await {
            Ok(r) => r,
            Err(e) => {
                crate::libmpv::trace(&format!("[quality] 查询清晰度失败（忽略）：{e}"));
                return;
            }
        };
        let body: serde_json::Value = match resp.json().await {
            Ok(v) => v,
            Err(e) => {
                crate::libmpv::trace(&format!("[quality] 解析清晰度响应失败：{e}"));
                return;
            }
        };
        let list = body
            .get("qualities")
            .and_then(|x| x.as_array())
            .cloned()
            .unwrap_or_default();

        // [lc-2305] 保存**完整档位明细**（照抄 FlyNarwhal：切换时要把
        // resolution + bitrate 原样回给 play/play，只留高度数字不够）。
        let mut tiers: Vec<QualityTier> = list
            .iter()
            .filter_map(|q| {
                let res = q.get("resolution").and_then(|x| x.as_str())?.trim().to_string();
                if res.is_empty() {
                    return None;
                }
                Some(QualityTier {
                    resolution: res.clone(),
                    bitrate: q.get("bitrate").and_then(|x| x.as_i64()).unwrap_or(0),
                    height: parse_quality_height(&res).unwrap_or(0),
                })
            })
            .filter(|t| t.height > 0)
            .collect();
        // 按高度降序（= 与飞牛 qualities[0] 是原画的口径一致：第一个即原画）
        tiers.sort_by(|a, b| b.height.cmp(&a.height).then(b.bitrate.cmp(&a.bitrate)));
        // 按**高度**去重：同高度不同码率（实测有 360@500k / 360@400k / 360@200k
        // 三档）对底栏是三个一模一样的「360p」，没有区分意义 —— 保留码率最高的那个。
        tiers.dedup_by(|a, b| a.height == b.height);

        // 存下来供 duanju_quality_request 用（切换时按档位重建转码会话）
        *quality_cache().lock().unwrap_or_else(|e| e.into_inner()) =
            tiers.iter().map(|t| (t.height, t.clone())).collect();

        let sess = {
            let st = app2.state::<crate::AppState>();
            let slot = st.mpv.lock().await;
            slot.as_ref().cloned()
        };
        let Some(sess) = sess else { return };
        if tiers.len() > 1 {
            let csv = tiers
                .iter()
                .map(|t| t.height.to_string())
                .collect::<Vec<_>>()
                .join(",");
            crate::libmpv::trace(&format!(
                "[quality] 飞牛给出 {} 档：{}（推给底栏）",
                tiers.len(),
                tiers
                    .iter()
                    .map(|t| format!("{}@{}k", t.resolution, t.bitrate / 1000))
                    .collect::<Vec<_>>()
                    .join(" / ")
            ));
            // [lc-2307] 记下 fileGuid —— play/play 的 media_guid 要的是
            // FileStream.guid（飞鲸 createPlayRequest 同口径），不是 VideoStream.MediaGUID。
            if let Some(fg) = body.get("fileGuid").and_then(|x| x.as_str()) {
                if !fg.is_empty() {
                    set_current_file_guid(fg);
                    crate::libmpv::trace(&format!("[quality] 记下 fileGuid={fg}"));
                }
            }
            // [lc-2309] 一并记下 video/audio guid（play/play 必传，空值会 System busy）
            if let Some(vg) = body.get("videoGuid").and_then(|x| x.as_str()) {
                if !vg.is_empty() {
                    set_current_video_guid(vg);
                }
            }
            if let Some(ag) = body.get("audioGuid").and_then(|x| x.as_str()) {
                if !ag.is_empty() {
                    set_current_audio_guid(ag);
                }
            }
            // [lc-2309] 源编码：按飞鲸规则选 video_encoder
            if let Some(cn) = body.get("codecName").and_then(|x| x.as_str()) {
                if !cn.is_empty() {
                    set_current_codec(cn);
                }
            }
            let _ = sess
                .command_no_reply(json!(["set", "user-data/anibox/qualities", csv]))
                .await;
            // [lc-2316] **不要无条件写 quality=0**：切档成功后重新起播会再触发
            // 本函数，无条件写 0 会把用户刚选的档位冲掉 —— 表现为「切换成功，
            // 但菜单里的勾又跳回原画（最高）」（实测日志：切 540 成功 8 秒后
            // `Set property: user-data/anibox/quality=0`）。
            // 只在当前值确实无效（空/负数/不在档位表里）时才重置为 0。
            let cur_str = sess
                .command(json!(["get_property", "user-data/anibox/quality"]))
                .await
                .ok()
                .and_then(|v| v.get("data").and_then(|d| d.as_str()).map(str::to_string))
                .unwrap_or_default();
            let cur: i64 = cur_str
                .trim()
                .trim_matches('"')
                .parse()
                .unwrap_or(0);
            let valid = cur == 0 || tiers.iter().any(|t| t.height == cur);
            if !valid {
                let _ = sess
                    .command_no_reply(json!(["set", "user-data/anibox/quality", "0"]))
                    .await;
            } else {
                crate::libmpv::trace(&format!("[quality] 保留当前档位 quality={cur}"));
            }
        } else {
            crate::libmpv::trace(&format!(
                "[quality] 单档/无档（{}）→ 不显示按钮",
                tiers
                    .first()
                    .map(|t| t.resolution.clone())
                    .unwrap_or_else(|| "空".into())
            ));
            let _ = sess
                .command_no_reply(json!(["set", "user-data/anibox/qualities", ""]))
                .await;
        }
    });
}

pub(super) fn format_version_size(bytes: i64) -> String {
    if bytes <= 0 {
        return String::new();
    }
    const GB: f64 = 1024.0 * 1024.0 * 1024.0;
    const MB: f64 = 1024.0 * 1024.0;
    let b = bytes as f64;
    if b >= GB {
        format!("{:.2} GB", b / GB)
    } else if b >= MB {
        format!("{:.0} MB", b / MB)
    } else {
        format!("{} KB", bytes / 1024)
    }
}

pub(super) fn format_version_label(s: &serde_json::Value, file_name: &str, idx: usize) -> String {
    let str_of = |k: &str| -> String {
        s.get(k)
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .to_string()
    };
    let mut parts: Vec<String> = Vec::new();
    let res = str_of("resolution_type");
    if !res.is_empty() {
        parts.push(res.to_uppercase());
    } else {
        let h = s.get("height").and_then(|v| v.as_i64()).unwrap_or(0);
        if h >= 2100 {
            parts.push("4K".into());
        } else if h >= 1000 {
            parts.push("1080P".into());
        } else if h >= 700 {
            parts.push("720P".into());
        } else if h > 0 {
            parts.push(format!("{h}P"));
        }
    }
    let cr = str_of("color_range_type");
    if !cr.is_empty() && !cr.eq_ignore_ascii_case("SDR") {
        if cr.eq_ignore_ascii_case("DolbyVision") {
            parts.push("杜比视界".into());
        } else {
            parts.push(cr);
        }
    }
    let codec = str_of("codec_name");
    if !codec.is_empty() {
        parts.push(codec.to_uppercase());
    }
    let is_strm = s.get("ext1").and_then(|v| v.as_i64()).unwrap_or(0) == -1
        || file_name.to_ascii_lowercase().ends_with(".strm");
    if is_strm {
        parts.push("STRM".into());
    }
    if !parts.is_empty() {
        parts.join(" ")
    } else if !file_name.is_empty() {
        file_name.chars().take(28).collect()
    } else {
        format!("版本 {}", idx + 1)
    }
}

/// 起播后后台查询多版本清单（飞牛 `/v/api/v1/stream/list/{guid}`），
/// 存在 2 个及以上版本时推送给 mpv 底栏按钮（`user-data/anibox/versions` & `version`）；
/// 单版本或非飞牛源（云盘/Emby/直播）写入空串，底栏隐藏版本按钮（与手机端口径一致）。
pub fn spawn_push_versions(
    app: &AppHandle,
    cfg: &crate::config::Config,
    item_guid: &str,
    active_media_guid: &str,
) {
    let app2 = app.clone();
    let cfg_cloned = cfg.clone();
    let guid = item_guid.trim().to_string();
    let active_mg = active_media_guid.trim().to_string();

    tauri::async_runtime::spawn(async move {
        let clear_versions = |app_ref: &AppHandle| {
            let app3 = app_ref.clone();
            async move {
                let sess = {
                    let st = app3.state::<crate::AppState>();
                    let slot = st.mpv.lock().await;
                    slot.as_ref().cloned()
                };
                if let Some(sess) = sess {
                    let _ = sess
                        .command_no_reply(json!(["set", "user-data/anibox/versions", ""]))
                        .await;
                    let _ = sess
                        .command_no_reply(json!(["set", "user-data/anibox/version", ""]))
                        .await;
                }
            }
        };

        if guid.is_empty()
            || cfg_cloned.token.is_empty()
            || crate::cloud_as_fn::parse(&guid).is_some()
            || crate::emby_as_fn::parse(&guid).is_some()
        {
            clear_versions(&app2).await;
            return;
        }

        let client = crate::fnapi::new_client();
        let path = format!("/v/api/v1/stream/list/{}", guid);
        let raw = match client
            .call(&cfg_cloned.server, &path, "GET", &cfg_cloned.token, None)
            .await
        {
            Ok(v) => v,
            Err(e) => {
                crate::libmpv::trace(&format!("[version] 查询版本列表失败（忽略）：{e}"));
                clear_versions(&app2).await;
                return;
            }
        };
        let data = raw.get("data").cloned().unwrap_or(raw);
        let streams = data
            .get("video_streams")
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();
        if streams.len() < 2 {
            clear_versions(&app2).await;
            return;
        }

        let file_meta: std::collections::HashMap<String, (String, i64)> = data
            .get("files")
            .and_then(|v| v.as_array())
            .map(|files| {
                files
                    .iter()
                    .filter_map(|f| {
                        let g = f.get("guid").and_then(|v| v.as_str())?.trim().to_string();
                        if g.is_empty() {
                            return None;
                        }
                        let name = f
                            .get("file_name")
                            .and_then(|v| v.as_str())
                            .unwrap_or("")
                            .trim()
                            .to_string();
                        let size = ["file_size", "size", "bytes", "fsize", "fileSize"]
                            .iter()
                            .find_map(|k| {
                                f.get(*k).and_then(|v| {
                                    v.as_i64().or_else(|| {
                                        v.as_str().and_then(|s| s.trim().parse::<i64>().ok())
                                    })
                                })
                            })
                            .unwrap_or(0);
                        Some((g, (name, size)))
                    })
                    .collect()
            })
            .unwrap_or_default();

        let mut items: Vec<serde_json::Value> = Vec::with_capacity(streams.len());
        let mut seen = std::collections::HashSet::new();
        for (idx, s) in streams.iter().enumerate() {
            let mg = s
                .get("media_guid")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim()
                .to_string();
            if mg.is_empty() || !seen.insert(mg.clone()) {
                continue;
            }
            let (fname, fsize) = file_meta
                .get(&mg)
                .cloned()
                .unwrap_or_else(|| (String::new(), 0));
            let label = format_version_label(s, &fname, idx);
            let size_txt = format_version_size(fsize);
            let detail = match (size_txt.is_empty(), fname.is_empty()) {
                (false, false) => format!("{size_txt}  {fname}"),
                (false, true) => size_txt,
                (true, false) => fname,
                (true, true) => String::new(),
            };
            items.push(json!({
                "guid": mg,
                "label": label,
                "detail": detail,
            }));
        }

        if items.len() < 2 {
            clear_versions(&app2).await;
            return;
        }

        let current_mg = if !active_mg.is_empty()
            && items
                .iter()
                .any(|it| it.get("guid").and_then(|v| v.as_str()) == Some(active_mg.as_str()))
        {
            active_mg
        } else {
            items[0]
                .get("guid")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string()
        };

        let sess = {
            let st = app2.state::<crate::AppState>();
            let slot = st.mpv.lock().await;
            slot.as_ref().cloned()
        };
        let Some(sess) = sess else { return };
        let payload = serde_json::to_string(&items).unwrap_or_default();
        crate::libmpv::trace(&format!(
            "[version] 推送 {} 个可选版本给底栏（current={}）",
            items.len(),
            current_mg
        ));
        let _ = sess
            .command_no_reply(json!(["set", "user-data/anibox/version", current_mg]))
            .await;
        let _ = sess
            .command_no_reply(json!(["set", "user-data/anibox/versions", payload]))
            .await;
    });
}

/// [lc-2305] 一个清晰度档位（照抄 FlyNarwhal 的 QualityResponse 精简版）。
#[derive(Clone, Debug)]
pub struct QualityTier {
    /// 飞牛原样字符串（"1080p" / "4K" / "1920x1080"），切换时回传给 play/play
    pub resolution: String,
    /// 单位 bps
    pub bitrate: i64,
    /// 从 resolution 解析出的高度（用于排序与底栏显示）
    pub height: i64,
}

/// [lc-2307] 当前转码会话的 playLink（空 = 当前是直链播放）。
/// 原地换档（media.resetQuality）必须带上它，否则服务端不知道换哪个会话。
/// 与 quality_cache 分开存：后者是「这片的档位表」，这个是「我正挂在哪个会话上」。
/// [lc-2318] **必须是模块级唯一 static**：早先 getter/setter 各自在函数体内声明
/// `static LINK`，那是**两个独立的静态变量** —— 写进 A、读的是 B，永远读到空串。
/// 后果很严重且很隐蔽：
///   · 切回原画时 `was_transcoding` 判定为 false → 不换流 → 画面仍是 540p 转码流；
///   · 切档时 `oldPlayLink` 恒为空 → 不走 media.resetQuality，每次重建会话。
pub(super) static TRANSCODE_LINK: std::sync::OnceLock<std::sync::Mutex<String>> =
    std::sync::OnceLock::new();

pub(super) fn transcode_link_slot() -> &'static std::sync::Mutex<String> {
    TRANSCODE_LINK.get_or_init(|| std::sync::Mutex::new(String::new()))
}

pub fn current_transcode_link() -> String {
    transcode_link_slot()
        .lock()
        .map(|g| g.clone())
        .unwrap_or_default()
}

/// 记录/清空当前转码会话链接（空串 = 回到直链）。
pub fn set_current_transcode_link(link: &str) {
    if let Ok(mut g) = transcode_link_slot().lock() {
        *g = link.to_string();
    }
}

/// [lc-2307] 当前条目的 FileStream.guid（`play/play` 的 media_guid 用它）。
/// 从代理 `/api/v1/qualities` 的 `fileGuid` 字段取，与 VideoStream.MediaGUID 不同。
// [lc-2318] 同 lc-2318 的教训：getter/setter **不能各自声明 static**（两个独立变量）。
// 这个槽尤其关键 —— 它是 play/play 的 media_guid 来源，一直是空 → 服务端
// 找不到文件流 → 泛化成 "System busy"。
pub fn current_file_guid() -> String {
    FILE_GUID_SLOT
        .get_or_init(|| std::sync::Mutex::new(String::new()))
        .lock()
        .map(|g| g.clone())
        .unwrap_or_default()
}

pub fn set_current_file_guid(guid: &str) {
    if let Ok(mut g) = FILE_GUID_SLOT
        .get_or_init(|| std::sync::Mutex::new(String::new()))
        .lock()
    {
        *g = guid.to_string();
    }
}

pub(super) static FILE_GUID_SLOT: std::sync::OnceLock<std::sync::Mutex<String>> =
    std::sync::OnceLock::new();

/// [lc-2309] 当前条目的 video/audio guid（`play/play` 必传）。
/// 从代理 `/api/v1/qualities` 取，比 PlayMeta 里的更可靠（后者在
/// 某些路径下是空串，实测空值会让飞牛回 "System busy"）。
// [lc-2318] 每个槽必须有**模块级唯一** static。早先 getter/setter 各自在函数体内
// 声明 `static G`，那是两个独立变量 —— 写进 A、读的是 B，永远读到空串。
// 宏里用 concat_idents 不可用（stable 无此宏），改为展开成「模块级 static + 两个访问函数」：
//   guid_slot!(槽名, current_fn, set_fn)
macro_rules! guid_slot {
    ($slot:ident, $slotfn:ident, $get:ident, $set:ident) => {
        static $slot: std::sync::OnceLock<std::sync::Mutex<String>> =
            std::sync::OnceLock::new();

        fn $slotfn() -> &'static std::sync::Mutex<String> {
            $slot.get_or_init(|| std::sync::Mutex::new(String::new()))
        }

        pub fn $get() -> String {
            $slotfn().lock().map(|g| g.clone()).unwrap_or_default()
        }

        pub fn $set(guid: &str) {
            if let Ok(mut g) = $slotfn().lock() {
                *g = guid.to_string();
            }
        }
    };
}
guid_slot!(VIDEO_GUID, video_guid_slot, current_video_guid, set_current_video_guid);
guid_slot!(CODEC_NAME, codec_slot, current_codec, set_current_codec);
guid_slot!(AUDIO_GUID, audio_guid_slot, current_audio_guid, set_current_audio_guid);

pub(super) fn quality_cache() -> &'static std::sync::Mutex<std::collections::HashMap<i64, QualityTier>> {
    static CACHE: std::sync::OnceLock<
        std::sync::Mutex<std::collections::HashMap<i64, QualityTier>>,
    > = std::sync::OnceLock::new();
    CACHE.get_or_init(|| std::sync::Mutex::new(std::collections::HashMap::new()))
}

/// 解析清晰度高度：`1080p` / `1080` / `1920x1080` / `4K`。
/// 返回 None 表示无法识别（该档位会被丢弃，不参与切换）。
pub(super) fn parse_quality_height(s: &str) -> Option<i64> {
    let t = s.trim();
    // 常见别名
    match t.to_ascii_lowercase().as_str() {
        "4k" | "uhd" => return Some(2160),
        "2k" => return Some(1440),
        "8k" => return Some(4320),
        _ => {}
    }
    // "1080p" / "1080P" / "1080"
    let bare = t.trim_end_matches(['p', 'P']);
    if let Ok(n) = bare.parse::<i64>() {
        return (n > 0).then_some(n);
    }
    // "1920x1080"
    if let Some((_, h)) = t.split_once(['x', 'X']) {
        if let Ok(n) = h.trim().parse::<i64>() {
            return (n > 0).then_some(n);
        }
    }
    None
}

/// [lc-2305] 切换清晰度（照抄 FlyNarwhal 的 switchURL 流程）。
///
/// 规则（与飞鲸 supportsDirectLink 完全一致）：
///   · `height == 0` 或 `height == 最原始档` → **原画**，走原始文件直读
///     （重新 loadfile `/api/v1/playvideo/<guid>`，不触发 NAS 转码）；
///   · 其它档 → 向代理请求转码会话，拿到 `play_link`（HLS）后 loadfile。
///
/// 为什么原画要特殊处理：飞鲸的注释写得很清楚 —— 直链只对原画可用，
/// 选其它档必须转码；反过来，用户从 720p 切回原画时也应该回到直链，
/// 否则会一直挂着一个转码会话白烧 CPU。
pub async fn switch_quality(
    app: &AppHandle,
    state: &crate::AppState,
    cfg: &crate::config::Config,
    item_guid: &str,
    height: i64,
    start_secs: f64,
) -> Result<(String, bool), String> { // (url_or_link, need_reload)
    // 一次性取出「该档位」与「最高档」—— Mutex 非重入，嵌套拿锁会死锁。
    let (tier, max_height) = {
        let guard = quality_cache().lock().unwrap_or_else(|e| e.into_inner());
        let tier = guard.get(&height).cloned();
        let max = guard.values().map(|x| x.height).max().unwrap_or(0);
        (tier, max)
    };

    // 原画判定（与 FlyNarwhal supportsDirectLink 同口径）：
    //   height = 0（菜单里的"原画"）或该档就是最高档 → 走原始文件直读。
    let is_original = height <= 0 || tier.as_ref().map(|t| t.height >= max_height).unwrap_or(true);
    // [lc-2310] 诊断：把判定依据打出来（排查"点了都走原画"）
    {
        let guard = quality_cache().lock().unwrap_or_else(|e| e.into_inner());
        let keys: Vec<i64> = { let mut k: Vec<i64> = guard.keys().copied().collect(); k.sort(); k };
        crate::libmpv::trace(&format!(
            "[quality] switch_quality height={height} tier_hit={} max={max_height} is_original={is_original} cache_keys={keys:?}",
            tier.as_ref().map(|t| t.height.to_string()).unwrap_or_else(|| "MISS".into())
        ));
    }

    if is_original {
        crate::libmpv::trace("[quality] 切到原画 → 回原始文件直读（不转码）");
        // [lc-2307] 回直链：旧转码会话作废（服务端会自行回收）
        // 从转码回直链必须换流（m3u8 → range），所以要 reload
        let was_transcoding = !current_transcode_link().is_empty();
        set_current_transcode_link("");
        return Ok((crate::proxy::play_url(cfg, item_guid), was_transcoding));
    }

    let Some(tier) = tier else {
        return Err(format!("没有 {height}p 这个档位"));
    };

    // 当前播放元信息（video_guid / audio_guid / subtitle_guid 都要传给 play/play）
    let meta = crate::fnos_progress::current_meta()
        .ok_or_else(|| "缺少当前播放信息，无法切换清晰度".to_string())?;

    // 释放旧转码会话（若有）+ 建新会话，都在代理侧完成
    let url = crate::proxy::transcode_url(cfg);
    // [lc-2309] video/audio guid 优先用 qualities 接口带回的（PlayMeta 可能是空）
    let vg = {
        let v = current_video_guid();
        if v.is_empty() { meta.video_guid.clone() } else { v }
    };
    let ag = {
        let a = current_audio_guid();
        if a.is_empty() { meta.audio_guid.clone() } else { a }
    };
    // [lc-2309] 照抄飞鲸 createPlayRequest 的编码器规则：
    //   hevc/av1/vp8/vp9 → 转 hevc；其余 → h264。
    //   传源编码本身（如 av1）会被服务端以 ParameterError 8192 拒。
    let enc = {
        let c = current_codec().to_lowercase();
        if matches!(c.as_str(), "hevc" | "av1" | "vp8" | "vp9") {
            "hevc"
        } else {
            "h264"
        }
    };
    let body = json!({
        // [lc-2311] 代理的 TranscodePlayHandler 第一件事就校验这三个字段，
        // 缺了直接 400 "missing required parameters"。之前漏传 → 请求必然失败。
        "domain": cfg.server.trim_end_matches('/'),
        "token": cfg.token,
        "cookie": format!("Trim-MC-token={}", cfg.token),
        "skipVerify": 1,
        "itemGuid": item_guid,
        "mediaGuid": meta.media_guid,
        // [lc-2307] play/play 真正要的是 FileStream.guid
        "fileGuid": current_file_guid(),
        "videoGuid": vg,
"videoEncoder": enc,
        "resolution": tier.resolution,
        "bitrate": tier.bitrate,
        "audioGuid": ag,
        "subtitleGuid": meta.subtitle_guid,
        "startSeconds": start_secs as i64,
        "forcedSdr": 0,
        "oldPlayLink": current_transcode_link(),
    });
    // [lc-2311] 发请求前先打点：上一版请求卡满 30s 却没有任何日志，
    // 完全看不出是"发不出去"还是"飞牛不回"。现在两段都有记录，
    // 且超时缩到 12s —— 让用户干等半分钟必然以为没反应。
    crate::libmpv::trace(&format!(
        "[quality] → 请求转码会话: {} @ {}{}（domain={}）",
        tier.resolution,
        tier.bitrate / 1000,
        "kbps",
        cfg.server
    ));
    let client = crate::proxy::shared_client()?;
    let resp = client
        .post(&url)
        .json(&body)
        .timeout(std::time::Duration::from_secs(12))
        .send()
        .await
        .map_err(|e| format!("请求转码会话失败（12s 超时或连接失败）：{e}"))?;
    crate::libmpv::trace(&format!("[quality] ← 转码会话响应 HTTP {}", resp.status()));
    let v: serde_json::Value = resp
        .json()
        .await
        .map_err(|e| format!("解析转码响应失败：{e}"))?;
    let link = v
        .get("playLink")
        .and_then(|x| x.as_str())
        .filter(|s| !s.is_empty())
        .ok_or_else(|| {
            format!(
                "代理未返回转码地址：{}",
                v.get("error").and_then(|x| x.as_str()).unwrap_or("未知错误")
            )
        })?;
    let in_place = v.get("inPlace").and_then(|x| x.as_bool()).unwrap_or(false);
    // [lc-2307] 记下会话链接：下次换档要带它去 media.resetQuality。
    // 原地换档时 link 仍是同一地址，重建时是新地址 —— 两者都直接覆盖。
    set_current_transcode_link(link);
    crate::libmpv::trace(&format!(
        "[quality] {} {} 转码会话：{link}",
        if in_place { "原地换档到" } else { "已建" },
        tier.resolution
    ));
    let _ = state; // 目前用不到，保留参数便于后续加锁控制
    let _ = app;
    // [lc-2307] 原地换档：同一个 m3u8，服务端已换参数，**不必重新 loadfile**
    // （飞鲸 `_switchQualityWithSessionFlow` 的 resetQuality 分支就不重开流）。
    // 只有新建会话（直链→转码）才需要 reload。
    Ok((link.to_string(), !in_place))
}

