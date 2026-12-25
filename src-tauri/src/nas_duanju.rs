//! AniBox 桌面端 NAS 红果短剧客户端（走 ABK1_ 授权码链路对接 FPK `/api/v1/duanju/*`）。
//!
//! 职责：
//!   1. 替代原维护成本较高的 Windows 专属本地 `duanju_core.dll`，统一连接用户飞牛 NAS 上
//!      内置托管的 `sunnysky123/hongguo-web` 引擎（支持 NAS 端自动热更新上游内核）；
//!   2. 所有列表/搜索/详情/选集/分享解析请求由 Rust 端签名后转发，封面 URL 在 Rust 侧自动改写为
//!      带短期同源代理令牌的 NAS `/api/v1/duanju/img` 地址（前端零接触明文 ABK1_ 授权码）；
//!   3. 播放直接复用桌面端现有内置 `mpv`（`player::launch`，竖屏自适应 + 自动连播下一集 + 后台 `/prewarm` 预热）。

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::BTreeMap;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Mutex, OnceLock};
use std::time::Duration;
use tauri::Emitter;

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct NasDuanjuStatusResp {
    pub status: String, // "unpaired" | "disabled" | "initializing" | "ready" | "error"
    pub message: String,
    pub nas_url: String,
    pub version: String,
    pub updating: bool,
    pub update_phase: String,
    pub ffmpeg_available: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct NasDuanjuEpisode {
    #[serde(default)]
    pub index: i64,
    pub vid: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub duration: i64,
}

#[derive(Clone)]
struct NasDuanjuQueue {
    series_id: String,
    series_title: String,
    episodes: Vec<NasDuanjuEpisode>,
    index: usize,
}

static QUEUE: OnceLock<Mutex<Option<NasDuanjuQueue>>> = OnceLock::new();
static ACTIVE: AtomicBool = AtomicBool::new(false);
static AUTO_NEXT_BUSY: AtomicBool = AtomicBool::new(false);

fn queue_slot() -> &'static Mutex<Option<NasDuanjuQueue>> {
    QUEUE.get_or_init(|| Mutex::new(None))
}

pub fn clear_queue() {
    ACTIVE.store(false, Ordering::Release);
    AUTO_NEXT_BUSY.store(false, Ordering::Release);
    if let Ok(mut g) = queue_slot().lock() {
        *g = None;
    }
}

pub fn has_next() -> bool {
    if !ACTIVE.load(Ordering::Acquire) {
        return false;
    }
    let Ok(g) = queue_slot().lock() else {
        return false;
    };
    g.as_ref()
        .map(|q| q.index + 1 < q.episodes.len())
        .unwrap_or(false)
}

fn is_allowed_duanju_subpath(sub: &str) -> bool {
    matches!(
        sub,
        "/health"
            | "/rank"
            | "/latest"
            | "/filters"
            | "/browse"
            | "/search"
            | "/search/page"
            | "/episodes"
            | "/seasons"
            | "/metrics/batch"
            | "/video_url"
            | "/prewarm"
            | "/share/resolve"
            | "/transcode/start"
            | "/transcode/status"
    )
}

fn build_nas_img_proxy(nas_base: &str, auth_code: &str, raw_url: &str) -> String {
    let trimmed = raw_url.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    let base = nas_base.trim_end_matches('/');
    let tok = urlencoding::encode(auth_code);
    if trimmed.starts_with("/api/v1/duanju/img?") {
        return format!("{base}{trimmed}&token={tok}");
    }
    if let Some(rest) = trimmed.strip_prefix("/img?") {
        return format!("{base}/api/v1/duanju/img?{rest}&token={tok}");
    }
    if trimmed.starts_with("http://") || trimmed.starts_with("https://") {
        // 已是本站代理地址则保持
        if trimmed.starts_with(&format!("{base}/api/v1/duanju/img")) {
            return trimmed.to_string();
        }
        return format!(
            "{base}/api/v1/duanju/img?url={}&token={tok}",
            urlencoding::encode(trimmed)
        );
    }
    trimmed.to_string()
}

/// 递归把返回 JSON 中红果封面 URL 改写为经 NAS 代理的可访问地址。
fn rewrite_cover_urls(val: &mut Value, nas_base: &str, auth_code: &str) {
    match val {
        Value::Object(map) => {
            for (k, v) in map.iter_mut() {
                if matches!(k.as_str(), "cover" | "thumb" | "thumb_url" | "poster") {
                    if let Some(s) = v.as_str() {
                        if !s.trim().is_empty() {
                            *v = Value::String(build_nas_img_proxy(nas_base, auth_code, s));
                        }
                    }
                } else {
                    rewrite_cover_urls(v, nas_base, auth_code);
                }
            }
        }
        Value::Array(arr) => {
            for it in arr.iter_mut() {
                rewrite_cover_urls(it, nas_base, auth_code);
            }
        }
        _ => {}
    }
}

fn resolve_paired_nas(cfg: &crate::config::Config) -> Result<(String, String, String), String> {
    let nas_base = crate::nas_service::normalize_base_url(&cfg.nas_service_url);
    let auth_code = cfg.nas_service_auth_code.trim().to_string();
    if !cfg.nas_service_enabled || nas_base.is_empty() || auth_code.is_empty() {
        return Err("请先在「设置 → NAS 服务」连接 AniBox NAS 服务".into());
    }
    if !cfg.nas_service_use_duanju {
        return Err("已在「设置 → NAS 服务」中关闭 NAS 短剧接入".into());
    }
    let inst = if cfg.nas_service_instance_id.trim().is_empty() {
        crate::nas_service::generate_instance_id()
    } else {
        cfg.nas_service_instance_id.clone()
    };
    Ok((nas_base, auth_code, inst))
}

fn build_http_client(timeout: Duration) -> Result<reqwest::Client, String> {
    reqwest::Client::builder()
        .timeout(timeout)
        .danger_accept_invalid_certs(true)
        .no_proxy()
        .build()
        .map_err(|e| format!("初始化 HTTP 客户端失败: {e}"))
}

async fn signed_raw_json(
    nas_base: &str,
    auth_code: &str,
    instance_id: &str,
    method: &str,
    api_path: &str,
    query: Option<&BTreeMap<String, String>>,
    body: Option<&Value>,
    timeout: Duration,
) -> Result<Value, String> {
    let base = nas_base.trim_end_matches('/');
    let mut url = format!("{base}{api_path}");
    if let Some(q) = query {
        if !q.is_empty() {
            let qs = q
                .iter()
                .map(|(k, v)| format!("{}={}", urlencoding::encode(k), urlencoding::encode(v)))
                .collect::<Vec<_>>()
                .join("&");
            url.push('?');
            url.push_str(&qs);
        }
    }

    let body_bytes: Option<Vec<u8>> = if let Some(b) = body {
        Some(serde_json::to_vec(b).map_err(|e| format!("序列化请求失败: {e}"))?)
    } else {
        None
    };

    let ts = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis()
        .to_string();
    let nonce_raw: [u8; 8] = rand::random();
    let nonce = nonce_raw
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect::<String>();

    let auth_header = crate::nas_service::sign_abk1(
        auth_code,
        method,
        api_path,
        instance_id,
        &ts,
        &nonce,
        query,
        body_bytes.as_deref(),
    )?;

    let client = build_http_client(timeout)?;
    let mut req = match method {
        "POST" => client.post(&url),
        _ => client.get(&url),
    };
    req = req
        .header("X-Anibox-Auth", auth_header)
        .header("X-Anibox-Instance-Id", instance_id);
    if let Some(bytes) = body_bytes {
        req = req
            .header("Content-Type", "application/json")
            .body(bytes);
    }

    let resp = req
        .send()
        .await
        .map_err(|e| format!("连接 NAS 短剧服务失败: {e}"))?;
    let status = resp.status();
    let text = resp
        .text()
        .await
        .map_err(|e| format!("读取 NAS 短剧响应失败: {e}"))?;
    let parsed: Value = serde_json::from_str(&text)
        .unwrap_or_else(|_| json!({ "error": text.chars().take(200).collect::<String>() }));

    if !status.is_success() {
        let msg = parsed
            .get("error")
            .or_else(|| parsed.get("detail"))
            .or_else(|| parsed.get("msg"))
            .and_then(|v| v.as_str())
            .unwrap_or("NAS 短剧服务返回异常");
        return Err(format!("{msg} (HTTP {})", status.as_u16()));
    }
    Ok(parsed)
}

/// 查询当前 NAS 红果短剧引擎就绪状态。
#[tauri::command]
pub async fn nas_duanju_status(
    state: tauri::State<'_, crate::AppState>,
) -> Result<NasDuanjuStatusResp, String> {
    let cfg = state.config.read().await.clone();
    let nas_base = crate::nas_service::normalize_base_url(&cfg.nas_service_url);
    let auth_code = cfg.nas_service_auth_code.trim().to_string();

    if !cfg.nas_service_enabled || nas_base.is_empty() || auth_code.is_empty() {
        return Ok(NasDuanjuStatusResp {
            status: "unpaired".into(),
            message: "连接 AniBox NAS 增强服务后即可直接浏览和播放红果短剧".into(),
            nas_url: nas_base,
            version: String::new(),
            updating: false,
            update_phase: String::new(),
            ffmpeg_available: false,
        });
    }
    if !cfg.nas_service_use_duanju {
        return Ok(NasDuanjuStatusResp {
            status: "disabled".into(),
            message: "已在 NAS 服务设置中关闭短剧接入".into(),
            nas_url: nas_base,
            version: String::new(),
            updating: false,
            update_phase: String::new(),
            ffmpeg_available: false,
        });
    }

    let inst = if cfg.nas_service_instance_id.trim().is_empty() {
        crate::nas_service::generate_instance_id()
    } else {
        cfg.nas_service_instance_id.clone()
    };

    match crate::nas_service::signed_request::<Value>(
        &nas_base,
        &auth_code,
        &inst,
        "GET",
        "/api/v1/duanju/status",
        None,
        None,
        Duration::from_secs(8),
    )
    .await
    {
        Ok(data) => {
            let enabled = data.get("enabled").and_then(|v| v.as_bool()).unwrap_or(false);
            let running = data.get("running").and_then(|v| v.as_bool()).unwrap_or(false);
            let updating = data.get("updating").and_then(|v| v.as_bool()).unwrap_or(false);
            let update_phase = data
                .get("updatePhase")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string();
            let version = data
                .get("version")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string();
            let ffmpeg = data
                .get("ffmpegAvailable")
                .and_then(|v| v.as_bool())
                .unwrap_or(false);

            let (status, message) = if running {
                ("ready".to_string(), String::new())
            } else if updating {
                (
                    "initializing".to_string(),
                    if update_phase.is_empty() {
                        "NAS 红果内核正在自动更新中，请稍候…".to_string()
                    } else {
                        update_phase.clone()
                    },
                )
            } else if enabled {
                (
                    "initializing".to_string(),
                    "NAS 红果短剧引擎正在启动中，请稍候自动刷新".to_string(),
                )
            } else {
                (
                    "disabled".to_string(),
                    "NAS 端红果短剧引擎未开启，请在飞牛 Web 设置「NAS 服务」中开启".to_string(),
                )
            };

            Ok(NasDuanjuStatusResp {
                status,
                message,
                nas_url: nas_base,
                version,
                updating,
                update_phase,
                ffmpeg_available: ffmpeg,
            })
        }
        Err(e) => Ok(NasDuanjuStatusResp {
            status: "error".into(),
            message: format!("无法连接 NAS 红果引擎（请确认飞牛 AniBox FPK 已升级至最新版本）：{e}"),
            nas_url: nas_base,
            version: String::new(),
            updating: false,
            update_phase: String::new(),
            ffmpeg_available: false,
        }),
    }
}

/// 代理红果短剧内容接口（/rank、/latest、/filters、/browse、/search、/episodes、/seasons、/share/resolve 等）。
#[tauri::command]
pub async fn nas_duanju_api(
    state: tauri::State<'_, crate::AppState>,
    path: String,
    method: Option<String>,
    query: Option<BTreeMap<String, String>>,
    body: Option<Value>,
) -> Result<Value, String> {
    let sub = path.trim();
    if !is_allowed_duanju_subpath(sub) {
        return Err(format!("不允许的短剧接口路径: {sub}"));
    }
    let m = method
        .as_deref()
        .unwrap_or("GET")
        .trim()
        .to_ascii_uppercase();
    if m != "GET" && m != "POST" {
        return Err("仅支持 GET / POST".into());
    }
    let cfg = state.config.read().await.clone();
    let (nas_base, auth_code, inst) = resolve_paired_nas(&cfg)?;
    let full_path = format!("/api/v1/duanju{sub}");
    let mut parsed = signed_raw_json(
        &nas_base,
        &auth_code,
        &inst,
        &m,
        &full_path,
        query.as_ref(),
        body.as_ref(),
        Duration::from_secs(25),
    )
    .await?;
    rewrite_cover_urls(&mut parsed, &nas_base, &auth_code);
    Ok(parsed)
}

async fn launch_nas_duanju_episode(
    app: &tauri::AppHandle,
    state: &tauri::State<'_, crate::AppState>,
    series_id: &str,
    series_title: &str,
    episodes: &[NasDuanjuEpisode],
    index: usize,
    start_secs: Option<f64>,
) -> Result<(), String> {
    let ep = episodes
        .get(index)
        .ok_or_else(|| "选集索引超出范围".to_string())?;
    if ep.vid.trim().is_empty() {
        return Err("该分集缺少视频标识 vid".into());
    }

    let cfg = state.config.read().await.clone();
    let (nas_base, auth_code, inst) = resolve_paired_nas(&cfg)?;
    let base = nas_base.trim_end_matches('/');

    // 更新连播队列与活跃状态
    {
        let mut g = queue_slot().lock().unwrap_or_else(|e| e.into_inner());
        *g = Some(NasDuanjuQueue {
            series_id: series_id.to_string(),
            series_title: series_title.to_string(),
            episodes: episodes.to_vec(),
            index,
        });
    }
    ACTIVE.store(true, Ordering::Release);

    // 后台异步预热下一集，切集秒开
    if let Some(next_ep) = episodes.get(index + 1) {
        if !next_ep.vid.trim().is_empty() {
            let b_c = nas_base.clone();
            let c_c = auth_code.clone();
            let i_c = inst.clone();
            let next_vid = next_ep.vid.clone();
            tokio::spawn(async move {
                let mut q = BTreeMap::new();
                q.insert("vid".into(), next_vid);
                let _ = signed_raw_json(
                    &b_c,
                    &c_c,
                    &i_c,
                    "GET",
                    "/api/v1/duanju/prewarm",
                    Some(&q),
                    None,
                    Duration::from_secs(20),
                )
                .await;
            });
        }
    }

    let stream_url = format!(
        "{base}/api/v1/duanju/stream?vid={}&quality=best&token={}",
        urlencoding::encode(ep.vid.trim()),
        urlencoding::encode(&auth_code)
    );
    let ep_no = if ep.index > 0 {
        ep.index
    } else {
        (index + 1) as i64
    };
    let ep_title = if ep.title.trim().is_empty() {
        format!("第{ep_no}集")
    } else {
        ep.title.trim().to_string()
    };
    let display_title = if series_title.trim().is_empty() {
        ep_title
    } else {
        format!("{} {}", series_title.trim(), ep_title)
    };

    // 非飞牛片库播放，清空飞牛进度回写目标
    crate::fnos_progress::begin("", "");

    // 不强制 vertical=true：让一体播放模式 + mpv 原生 keepaspect-window 按实际视频横竖屏比例
    // （横屏短剧/竖屏短剧均完美贴合）自动适配并保留原位影院熄灯/揭幕过渡动画，彻底消除先竖屏再拉伸问题。
    let headers = crate::player::HttpHeaders::new(None, None);

    crate::player::launch(
        app,
        state,
        &cfg,
        &stream_url,
        &display_title,
        start_secs.unwrap_or(0.0),
        0.0,
        Some(&headers),
        &[],
        None,
        true,
    )
    .await?;

    let _ = app.emit(
        "nas-duanju-playing",
        json!({
            "seriesId": series_id,
            "index": index,
            "epNo": ep_no,
            "title": display_title,
        }),
    );
    Ok(())
}

/// 通过 NAS 红果短剧流起播指定集（复用桌面端内置 mpv，保留过渡动画并按片源真实横竖比例自适应）。
#[tauri::command]
pub async fn nas_duanju_play(
    app: tauri::AppHandle,
    state: tauri::State<'_, crate::AppState>,
    series_id: String,
    series_title: String,
    episodes: Vec<NasDuanjuEpisode>,
    index: usize,
    start_secs: Option<f64>,
) -> Result<(), String> {
    launch_nas_duanju_episode(&app, &state, &series_id, &series_title, &episodes, index, start_secs).await
}

/// 播完当前集后由前端收到 `nas-duanju-eof` 事件触发自动连播下一集。
#[tauri::command]
pub async fn nas_duanju_auto_next(
    app: tauri::AppHandle,
    state: tauri::State<'_, crate::AppState>,
) -> Result<bool, String> {
    if !ACTIVE.load(Ordering::Acquire) {
        return Ok(false);
    }
    if AUTO_NEXT_BUSY
        .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
        .is_err()
    {
        return Ok(false);
    }
    struct Guard;
    impl Drop for Guard {
        fn drop(&mut self) {
            AUTO_NEXT_BUSY.store(false, Ordering::Release);
        }
    }
    let _g = Guard;

    let next_job = {
        let g = queue_slot().lock().unwrap_or_else(|e| e.into_inner());
        g.as_ref().and_then(|q| {
            let next_idx = q.index + 1;
            if next_idx < q.episodes.len() {
                Some((
                    q.series_id.clone(),
                    q.series_title.clone(),
                    q.episodes.clone(),
                    next_idx,
                ))
            } else {
                None
            }
        })
    };

    let Some((sid, stitle, eps, next_idx)) = next_job else {
        return Ok(false);
    };

    launch_nas_duanju_episode(&app, &state, &sid, &stitle, &eps, next_idx, None).await?;
    Ok(true)
}
