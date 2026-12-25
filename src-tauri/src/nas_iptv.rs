//! 桌面端 NAS 增强服务 IPTV 直播源模块（与手机端对齐）：
//! - 绑定飞牛 NAS 增强服务（ABK1_ 授权码协议）并开启「自动接入 NAS 直播源」后，
//!   自动通过 `/api/v1/iptv/channels?relay=2` 拉取 NAS 内置 `akiralereal/iptv` 全量频道；
//! - 本地磁盘缓存 30 分钟（按 NAS 地址分桶隔离），网络波动时回吐过期缓存防白屏；
//! - 直播播放统一走 `player::launch(..., direct = true)`（绕过飞牛转码代理、不记录观影进度）。

use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::BTreeMap;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const NAS_IPTV_CACHE_PREFIX: &str = "nas_iptv:v1";
const NAS_IPTV_TTL_SECS: u64 = 30 * 60;
const MIN_LIVE_BPS: u64 = 300 * 1024;

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct NasIptvChannel {
    pub name: String,
    #[serde(default)]
    pub logo: String,
    pub url: String,
    #[serde(default)]
    pub urls: Vec<String>,
    #[serde(default)]
    pub ua: String,
    #[serde(default)]
    pub referer: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(rename_all = "camelCase")]
pub struct NasIptvGroup {
    pub name: String,
    #[serde(default)]
    pub channels: Vec<NasIptvChannel>,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct NasIptvCatalogResponse {
    /// "ready" | "unpaired" | "disabled" | "initializing" | "error"
    pub status: String,
    #[serde(default)]
    pub message: String,
    #[serde(default)]
    pub nas_url: String,
    #[serde(default)]
    pub updated: u64,
    #[serde(default)]
    pub stale: bool,
    #[serde(default)]
    pub groups: Vec<NasIptvGroup>,
    #[serde(default)]
    pub total_channels: usize,
    #[serde(default)]
    pub multi_line: usize,
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct NasIptvDebugReport {
    pub ok: bool,
    pub nas_url: String,
    pub iptv_running: bool,
    pub iptv_version: String,
    pub group_count: usize,
    pub channel_count: usize,
    pub elapsed_ms: u64,
    pub summary: String,
    pub detail: String,
}

fn fnv1a(s: &str) -> u64 {
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    for b in s.as_bytes() {
        h ^= *b as u64;
        h = h.wrapping_mul(0x0000_0100_0000_01b3);
    }
    h
}

fn cache_key(nas_base: &str) -> String {
    format!("{NAS_IPTV_CACHE_PREFIX}:{:016x}", fnv1a(nas_base))
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

/// 将相对路径（如 `/iptv/proxy/xxx.m3u8`）补全为基于 NAS 基址的绝对 URL。
pub(crate) fn absolutize_nas_url(nas_base: &str, raw: &str) -> String {
    let t = raw.trim();
    if t.is_empty() {
        return String::new();
    }
    if t.starts_with("http://") || t.starts_with("https://") {
        return t.to_string();
    }
    let base = nas_base.trim().trim_end_matches('/');
    if base.is_empty() {
        return t.to_string();
    }
    if t.starts_with('/') {
        format!("{base}{t}")
    } else {
        format!("{base}/{t}")
    }
}

/// 解析 `/api/v1/iptv/channels` 的 `data` JSON 为规范分组列表，自动补全相对 URL 与去重线路。
pub(crate) fn parse_nas_channels_payload(
    nas_base: &str,
    data: &Value,
) -> (Vec<NasIptvGroup>, usize, usize, u64) {
    let updated = data
        .get("updated")
        .and_then(|v| v.as_u64())
        .filter(|&u| u > 0)
        .unwrap_or_else(now_ms);

    let mut groups: Vec<NasIptvGroup> = Vec::new();
    let mut total_channels = 0usize;
    let mut multi_line = 0usize;

    let Some(raw_groups) = data.get("groups").and_then(|v| v.as_array()) else {
        return (groups, 0, 0, updated);
    };

    for g in raw_groups {
        let gname = g
            .get("name")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("其他")
            .to_string();
        let Some(raw_chans) = g.get("channels").and_then(|v| v.as_array()) else {
            continue;
        };
        let mut channels: Vec<NasIptvChannel> = Vec::new();
        for c in raw_chans {
            let name = c
                .get("name")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .unwrap_or("")
                .to_string();
            if name.is_empty() {
                continue;
            }
            let mut urls: Vec<String> = Vec::new();
            if let Some(arr) = c.get("urls").and_then(|v| v.as_array()) {
                for u in arr {
                    if let Some(s) = u.as_str() {
                        let abs = absolutize_nas_url(nas_base, s);
                        if !abs.is_empty() && !urls.iter().any(|x| x == &abs) {
                            urls.push(abs);
                        }
                    }
                }
            }
            if let Some(u) = c.get("url").and_then(|v| v.as_str()) {
                let abs = absolutize_nas_url(nas_base, u);
                if !abs.is_empty() && !urls.iter().any(|x| x == &abs) {
                    urls.insert(0, abs);
                }
            }
            let Some(primary) = urls.first().cloned() else {
                continue;
            };
            if urls.len() > 1 {
                multi_line += 1;
            }
            let logo = c
                .get("logo")
                .and_then(|v| v.as_str())
                .map(|s| absolutize_nas_url(nas_base, s))
                .unwrap_or_default();
            let ua = c
                .get("ua")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .unwrap_or("")
                .to_string();
            let referer = c
                .get("referer")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .unwrap_or("")
                .to_string();

            channels.push(NasIptvChannel {
                name,
                logo,
                url: primary,
                urls,
                ua,
                referer,
            });
        }
        if !channels.is_empty() {
            total_channels += channels.len();
            groups.push(NasIptvGroup {
                name: gname,
                channels,
            });
        }
    }

    (groups, total_channels, multi_line, updated)
}

fn empty_response(status: &str, message: impl Into<String>, nas_url: String) -> NasIptvCatalogResponse {
    NasIptvCatalogResponse {
        status: status.to_string(),
        message: message.into(),
        nas_url,
        updated: 0,
        stale: false,
        groups: Vec::new(),
        total_channels: 0,
        multi_line: 0,
    }
}

fn is_initializing_error(err: &str) -> bool {
    err.contains("初始化") || err.contains("503") || err.contains("尚未就绪")
}

/// 读取当前绑定 NAS 增强服务的直播频道表（自动缓存 30 分钟，force=true 强制从 NAS 刷新）。
#[tauri::command]
pub async fn nas_iptv_channels_get(
    state: tauri::State<'_, crate::AppState>,
    force: Option<bool>,
) -> Result<NasIptvCatalogResponse, String> {
    let cfg = state.config.read().await.clone();
    let nas_base = crate::nas_service::normalize_base_url(&cfg.nas_service_url);
    let auth_code = cfg.nas_service_auth_code.trim().to_string();

    if !cfg.nas_service_enabled || nas_base.is_empty() || auth_code.is_empty() {
        return Ok(empty_response(
            "unpaired",
            "绑定 AniBox NAS 增强服务后，将自动同步 NAS 直播源频道",
            nas_base,
        ));
    }
    if !cfg.nas_service_use_iptv {
        return Ok(empty_response(
            "disabled",
            "已在 NAS 服务设置中关闭直播源自动接入",
            nas_base,
        ));
    }

    let key = cache_key(&nas_base);
    let force_refresh = force.unwrap_or(false);
    if !force_refresh {
        if let Some(cached) = crate::disk_cache::json_get(&key, NAS_IPTV_TTL_SECS) {
            if let Ok(resp) = serde_json::from_value::<NasIptvCatalogResponse>(cached) {
                if !resp.groups.is_empty() {
                    return Ok(resp);
                }
            }
        }
    }

    let inst = if cfg.nas_service_instance_id.trim().is_empty() {
        crate::nas_service::generate_instance_id()
    } else {
        cfg.nas_service_instance_id.clone()
    };

    let mut q = BTreeMap::new();
    q.insert("relay".to_string(), "2".to_string());

    match crate::nas_service::signed_request::<Value>(
        &nas_base,
        &auth_code,
        &inst,
        "GET",
        "/api/v1/iptv/channels",
        Some(&q),
        None,
        Duration::from_secs(20),
    )
    .await
    {
        Ok(data) => {
            let (groups, total_channels, multi_line, updated) =
                parse_nas_channels_payload(&nas_base, &data);
            if groups.is_empty() {
                return Ok(empty_response(
                    "initializing",
                    "NAS 直播源引擎正在抓取频道列表，请稍候自动刷新",
                    nas_base,
                ));
            }
            let resp = NasIptvCatalogResponse {
                status: "ready".into(),
                message: String::new(),
                nas_url: nas_base,
                updated,
                stale: false,
                groups,
                total_channels,
                multi_line,
            };
            if let Ok(val) = serde_json::to_value(&resp) {
                crate::disk_cache::json_put(&key, &val);
            }
            crate::libmpv::trace(&format!(
                "[nas-iptv] 已从 NAS 同步 {total_channels} 个频道（{} 个分组，{multi_line} 个多线路）",
                resp.groups.len()
            ));
            Ok(resp)
        }
        Err(err) => {
            if !is_initializing_error(&err) {
                if let Some(cached) = crate::disk_cache::json_get(&key, 0) {
                    if let Ok(mut resp) = serde_json::from_value::<NasIptvCatalogResponse>(cached) {
                        if !resp.groups.is_empty() {
                            resp.stale = true;
                            resp.message = format!("NAS 暂时连接失败，当前展示本地缓存（{err}）");
                            return Ok(resp);
                        }
                    }
                }
            }
            let status = if is_initializing_error(&err) {
                "initializing"
            } else {
                "error"
            };
            Ok(empty_response(status, err, nas_base))
        }
    }
}

/// 一键诊断 NAS 直播源接口（供设置页「NAS 服务」排查连通性）。
#[tauri::command]
pub async fn nas_iptv_debug(
    state: tauri::State<'_, crate::AppState>,
) -> Result<NasIptvDebugReport, String> {
    let t0 = Instant::now();
    let cfg = state.config.read().await.clone();
    let nas_base = crate::nas_service::normalize_base_url(&cfg.nas_service_url);
    let auth_code = cfg.nas_service_auth_code.trim().to_string();
    if !cfg.nas_service_enabled || nas_base.is_empty() || auth_code.is_empty() {
        return Ok(NasIptvDebugReport {
            ok: false,
            nas_url: nas_base,
            iptv_running: false,
            iptv_version: String::new(),
            group_count: 0,
            channel_count: 0,
            elapsed_ms: t0.elapsed().as_millis() as u64,
            summary: "尚未启用或未完成 NAS 增强服务绑定".into(),
            detail: "请先填写 NAS 服务地址与 ABK1_ 授权码并点击「测试并激活」".into(),
        });
    }

    let inst = if cfg.nas_service_instance_id.trim().is_empty() {
        crate::nas_service::generate_instance_id()
    } else {
        cfg.nas_service_instance_id.clone()
    };

    #[derive(Deserialize, Default)]
    #[serde(rename_all = "camelCase")]
    struct VerResp {
        #[serde(default)]
        version: String,
        #[serde(default)]
        iptv: bool,
        #[serde(default)]
        iptv_version: String,
    }

    let ver = crate::nas_service::signed_request::<VerResp>(
        &nas_base,
        &auth_code,
        &inst,
        "GET",
        "/api/v1/server/version",
        None,
        None,
        Duration::from_secs(8),
    )
    .await
    .unwrap_or_default();

    let mut q = BTreeMap::new();
    q.insert("relay".to_string(), "2".to_string());
    match crate::nas_service::signed_request::<Value>(
        &nas_base,
        &auth_code,
        &inst,
        "GET",
        "/api/v1/iptv/channels",
        Some(&q),
        None,
        Duration::from_secs(20),
    )
    .await
    {
        Ok(data) => {
            let (groups, total, multi, _) = parse_nas_channels_payload(&nas_base, &data);
            let elapsed = t0.elapsed().as_millis() as u64;
            let ok = total > 0;
            Ok(NasIptvDebugReport {
                ok,
                nas_url: nas_base.clone(),
                iptv_running: ver.iptv || ok,
                iptv_version: ver.iptv_version.clone(),
                group_count: groups.len(),
                channel_count: total,
                elapsed_ms: elapsed,
                summary: if ok {
                    format!(
                        "已连通 NAS v{}，同步到 {} 个分组共 {} 个频道（{} 个含多条线路）",
                        ver.version,
                        groups.len(),
                        total,
                        multi
                    )
                } else {
                    "接口已响应但频道列表为空，引擎可能仍在初始化".into()
                },
                detail: format!(
                    "endpoint={nas_base}/api/v1/iptv/channels?relay=2\niptv_running={} iptv_version={} elapsed={}ms",
                    ver.iptv, ver.iptv_version, elapsed
                ),
            })
        }
        Err(e) => Ok(NasIptvDebugReport {
            ok: false,
            nas_url: nas_base.clone(),
            iptv_running: ver.iptv,
            iptv_version: ver.iptv_version,
            group_count: 0,
            channel_count: 0,
            elapsed_ms: t0.elapsed().as_millis() as u64,
            summary: format!("拉取频道接口失败：{e}"),
            detail: format!("endpoint={nas_base}/api/v1/iptv/channels?relay=2"),
        }),
    }
}

async fn probe_stream_bps(url: &str, custom_ua: Option<&str>, custom_ref: Option<&str>) -> u64 {
    let Ok(c) = crate::nas_service::shared_http_client() else {
        return 0;
    };
    let mut req = c.get(url).timeout(Duration::from_secs(5));
    if let Some(ua) = custom_ua.map(str::trim).filter(|s| !s.is_empty()) {
        req = req.header("user-agent", ua);
    } else {
        req = req.header("user-agent", "AniBox/1.0");
    }
    if let Some(rf) = custom_ref.map(str::trim).filter(|s| !s.is_empty()) {
        req = req.header("referer", rf);
    }
    let Ok(resp) = req.send().await else {
        return 0;
    };
    if !resp.status().is_success() {
        return 0;
    }
    let final_url = resp.url().clone();
    let Ok(text) = resp.text().await else {
        return 0;
    };
    if !text.contains("#EXT") {
        let head = text.trim_start().to_ascii_lowercase();
        if head.starts_with("<!doctype") || head.starts_with("<html") {
            return 0;
        }
        return u64::MAX / 2;
    }
    let Some(seg) = text
        .lines()
        .map(str::trim)
        .find(|l| !l.is_empty() && !l.starts_with('#'))
    else {
        return 0;
    };
    let Ok(full) = final_url.join(seg) else {
        return 0;
    };
    let t1 = Instant::now();
    let mut seg_req = c
        .get(full.as_str())
        .timeout(Duration::from_secs(5))
        .header("Range", "bytes=0-131071");
    if let Some(ua) = custom_ua.map(str::trim).filter(|s| !s.is_empty()) {
        seg_req = seg_req.header("user-agent", ua);
    } else {
        seg_req = seg_req.header("user-agent", "AniBox/1.0");
    }
    if let Some(rf) = custom_ref.map(str::trim).filter(|s| !s.is_empty()) {
        seg_req = seg_req.header("referer", rf);
    }
    let Ok(seg_resp) = seg_req.send().await else {
        return 0;
    };
    if !seg_resp.status().is_success() {
        return 0;
    }
    let Ok(bytes) = seg_resp.bytes().await else {
        return 0;
    };
    if bytes.is_empty() {
        return 0;
    }
    let secs = t1.elapsed().as_secs_f64().max(0.001);
    (bytes.len() as f64 / secs) as u64
}

/// 播放 NAS IPTV 频道（direct=true 跳过飞牛转码代理、不记录观影进度）。
/// `exact_url == true` 时直接使用指定 `url` 起播（用户手动选择线路）；
/// 若地址已是 NAS 代理中转流（`/iptv/proxy/`）则直接秒播首条，避免并发打满 NAS 代理；
/// 否则当有多条外部直链时并发测速择优。
#[tauri::command]
pub async fn nas_iptv_play(
    state: tauri::State<'_, crate::AppState>,
    app: tauri::AppHandle,
    title: String,
    url: String,
    urls: Option<Vec<String>>,
    ua: Option<String>,
    referer: Option<String>,
    exact_url: Option<bool>,
) -> Result<(), String> {
    let cfg = state.config.read().await.clone();
    let nas_base = crate::nas_service::normalize_base_url(&cfg.nas_service_url);
    let eff_ua = ua.map(|s| s.trim().to_string()).filter(|s| !s.is_empty());
    let eff_ref = referer
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty());

    crate::fnos_progress::begin("", "");

    let primary = absolutize_nas_url(&nas_base, &url);
    let mut cands: Vec<String> = urls
        .unwrap_or_default()
        .into_iter()
        .map(|u| absolutize_nas_url(&nas_base, &u))
        .filter(|u| !u.is_empty())
        .collect();
    if !primary.is_empty() && !cands.iter().any(|u| u == &primary) {
        cands.insert(0, primary.clone());
    }
    if cands.is_empty() {
        return Err("频道播放地址为空".into());
    }

    let mut picked = if !primary.is_empty() {
        primary
    } else {
        cands[0].clone()
    };

    let is_nas_proxy_stream = picked.contains("/iptv/proxy/")
        || (!nas_base.is_empty() && picked.starts_with(&format!("{nas_base}/iptv/")));

    if !exact_url.unwrap_or(false) && !is_nas_proxy_stream && cands.len() > 1 {
        const PROBE_MAX: usize = 6;
        let mut set = tokio::task::JoinSet::new();
        for (i, u) in cands.iter().take(PROBE_MAX).enumerate() {
            let u = u.clone();
            let ua_c = eff_ua.clone();
            let rf_c = eff_ref.clone();
            set.spawn(async move {
                (i, probe_stream_bps(&u, ua_c.as_deref(), rf_c.as_deref()).await)
            });
        }
        let mut best: Option<(usize, u64)> = None;
        while let Some(r) = set.join_next().await {
            if let Ok((i, bps)) = r {
                if bps == 0 {
                    continue;
                }
                match best {
                    Some((_, b)) if b >= bps => {}
                    _ => best = Some((i, bps)),
                }
            }
        }
        if let Some((i, bps)) = best {
            picked = cands[i].clone();
            crate::libmpv::trace(&format!(
                "[nas-iptv] 择优线路 #{i}（{}KB/s，阈值 {}KB/s）: {}",
                bps / 1024,
                MIN_LIVE_BPS / 1024,
                picked
            ));
        }
    }

    let headers = crate::player::HttpHeaders::new(eff_ref, eff_ua);
    let header_ref = if headers.needs_relay() {
        Some(&headers)
    } else {
        None
    };

    crate::player::launch(
        &app,
        &state,
        &cfg,
        &picked,
        title.trim(),
        0.0,
        0.0,
        header_ref,
        &[],
        None,
        true,
    )
    .await
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn absolutize_resolves_relative_and_keeps_absolute() {
        assert_eq!(
            absolutize_nas_url("http://192.168.31.170:22350/", "/iptv/proxy/1.m3u8"),
            "http://192.168.31.170:22350/iptv/proxy/1.m3u8"
        );
        assert_eq!(
            absolutize_nas_url("http://192.168.31.170:22350", "https://cdn.ex/a.png"),
            "https://cdn.ex/a.png"
        );
        assert_eq!(absolutize_nas_url("http://192.168.31.170:22350", ""), "");
    }

    #[test]
    fn parse_payload_dedups_urls_and_absolutizes() {
        let payload = json!({
            "updated": 1798180000000u64,
            "groups": [
                {
                    "name": "央视",
                    "channels": [
                        {
                            "name": "CCTV1综合",
                            "logo": "/iptv/logo/cctv1.png",
                            "url": "/iptv/proxy/c1.m3u8",
                            "urls": ["/iptv/proxy/c1.m3u8", "http://192.168.31.170:22350/iptv/proxy/c1-b.m3u8"]
                        },
                        {
                            "name": "空链接跳过",
                            "url": ""
                        }
                    ]
                }
            ]
        });
        let (groups, total, multi, updated) =
            parse_nas_channels_payload("http://192.168.31.170:22350", &payload);
        assert_eq!(updated, 1798180000000);
        assert_eq!(groups.len(), 1);
        assert_eq!(total, 1);
        assert_eq!(multi, 1);
        let ch = &groups[0].channels[0];
        assert_eq!(ch.logo, "http://192.168.31.170:22350/iptv/logo/cctv1.png");
        assert_eq!(ch.url, "http://192.168.31.170:22350/iptv/proxy/c1.m3u8");
        assert_eq!(ch.urls.len(), 2);
    }

    #[test]
    fn initializing_error_detection_works() {
        assert!(is_initializing_error("内置直播源引擎正在初始化频道列表，请约 15 秒后刷新"));
        assert!(is_initializing_error("HTTP 503"));
        assert!(!is_initializing_error("连接 NAS 增强服务失败: timeout"));
    }
}
