//! 详情页弹幕三源摘要（自建源 / B站 / 弹弹play）。
//!
//! 职责：
//!   · 面向剧集/电影详情页「技术规格」区的弹幕卡片，聚合当前分集的三源真实数据：
//!     1. 自建源（danmu_api）：是否启用、是否命中、条数与匹配标题
//!     2. B 站（bilibili）：是否命中、条数、匹配标题与 Cookie 登录态
//!     3. 弹弹play（dandanplay）：已启用源数量、共享映射命中状态（播放时由 MPV 自动叠加）
//!   · 复用运行中的本地弹幕 shim（127.0.0.1:22347/danmaku，带 preview=1 防串剧），
//!     shim 未就绪时优雅降级到 Rust 自建源直连，绝不阻塞详情页渲染。
//!   · 进程内 10 分钟 TTL 缓存（按 title|season|episode），切回同一剧集零重复请求；
//!     临时 XML 读完响应后立即删除，不留缓存垃圾。

use std::collections::HashMap;
use std::hash::{Hash, Hasher};
use std::path::PathBuf;
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};

use serde::Serialize;
use serde_json::Value;
use tauri::{AppHandle, State};

use crate::danmaku::{client, effective_bases, shared_map};
use crate::danmaku_sources;
use crate::AppState;

const CACHE_TTL: Duration = Duration::from_secs(10 * 60);
const SHIM_TIMEOUT: Duration = Duration::from_secs(15);

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DanmakuSourceSummary {
    pub id: String,
    pub label: String,
    /// hit | mapped | ready | miss | disabled | error
    pub status: String,
    pub count: Option<i64>,
    pub detail: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DanmakuSummary {
    pub total_count: i64,
    pub hit_sources: usize,
    pub ready_sources: usize,
    pub episode_label: String,
    pub sources: Vec<DanmakuSourceSummary>,
    pub extra_count: i64,
    pub bili_logged_in: Option<bool>,
}

fn shared_http() -> &'static reqwest::Client {
    static HTTP: OnceLock<reqwest::Client> = OnceLock::new();
    HTTP.get_or_init(|| {
        reqwest::Client::builder()
            .timeout(SHIM_TIMEOUT)
            .build()
            .unwrap_or_else(|_| reqwest::Client::new())
    })
}

fn cache_store() -> &'static Mutex<HashMap<String, (Instant, DanmakuSummary)>> {
    static C: OnceLock<Mutex<HashMap<String, (Instant, DanmakuSummary)>>> = OnceLock::new();
    C.get_or_init(|| Mutex::new(HashMap::new()))
}

fn cache_key(title: &str, season: u32, episode: i64) -> String {
    format!("{}|{}|{}", title.trim().to_lowercase(), season, episode)
}

fn format_episode_label(season: u32, episode: i64) -> String {
    if season > 0 && episode > 0 {
        format!("S{season}E{episode}")
    } else if episode > 0 {
        format!("第 {episode} 集")
    } else {
        String::new()
    }
}

fn preview_xml_path(key: &str) -> PathBuf {
    let mut h = std::collections::hash_map::DefaultHasher::new();
    key.hash(&mut h);
    let ts = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis())
        .unwrap_or(0);
    std::env::temp_dir()
        .join("fnos-danmaku")
        .join(format!("preview-{:x}-{}.xml", h.finish(), ts))
}

/// 零网络开销读取本地 B 站 Cookie 体检缓存（`bili_cookie_status.json`）。
async fn read_bili_logged_in(state: &AppState) -> Option<bool> {
    let dir = crate::bili_account::script_dir_async(state).await?;
    let raw = std::fs::read_to_string(dir.join("bili_cookie_status.json")).ok()?;
    let v: Value = serde_json::from_str(&raw).ok()?;
    if let Some(b) = v.get("ok").and_then(|x| x.as_bool()) {
        return Some(b);
    }
    if let Some(b) = v.get("loggedIn").and_then(|x| x.as_bool()) {
        return Some(b);
    }
    v.get("status")
        .and_then(|x| x.as_str())
        .map(|s| s == "valid")
}

/// 从 shim `/danmaku` 响应中提取某个源（`danmu_api` / `bilibili`）的规范摘要。
fn extract_shim_source(
    resp: &Value,
    id: &str,
    label: &str,
    enabled: bool,
    fallback_count: Option<i64>,
) -> DanmakuSourceSummary {
    if !enabled {
        return DanmakuSourceSummary {
            id: id.into(),
            label: label.into(),
            status: "disabled".into(),
            count: None,
            detail: format!("{label}已在设置中关闭"),
        };
    }

    let trace = resp
        .get("sources")
        .and_then(|v| v.as_array())
        .and_then(|arr| {
            arr.iter()
                .find(|s| s.get("id").and_then(|x| x.as_str()) == Some(id))
        });

    if let Some(t) = trace {
        let used = t.get("used").and_then(|x| x.as_bool()).unwrap_or(false);
        let status_raw = t.get("status").and_then(|x| x.as_str()).unwrap_or("");
        let count = t
            .get("count")
            .and_then(|x| x.as_i64())
            .filter(|&c| c > 0)
            .or_else(|| fallback_count.filter(|&c| c > 0));
        let detail = t
            .get("detail")
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .trim()
            .to_string();
        let err = t
            .get("error")
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .trim()
            .to_string();
        let skipped = t
            .get("skippedReason")
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .trim()
            .to_string();

        if used || status_raw == "success" || count.is_some() {
            let cnt = count.unwrap_or(0);
            let msg = if !detail.is_empty() {
                detail
            } else if cnt > 0 {
                format!("已命中 {cnt} 条弹幕")
            } else {
                "匹配成功".into()
            };
            return DanmakuSourceSummary {
                id: id.into(),
                label: label.into(),
                status: if cnt > 0 { "hit" } else { "miss" }.into(),
                count: if cnt > 0 { Some(cnt) } else { None },
                detail: msg,
            };
        }

        if status_raw == "failed" {
            return DanmakuSourceSummary {
                id: id.into(),
                label: label.into(),
                status: "error".into(),
                count: None,
                detail: if !err.is_empty() {
                    err
                } else {
                    format!("{label}查询失败")
                },
            };
        }

        let msg = if !err.is_empty() {
            err
        } else if !skipped.is_empty() {
            skipped
        } else {
            format!("{label}未命中当前分集")
        };
        return DanmakuSourceSummary {
            id: id.into(),
            label: label.into(),
            status: "miss".into(),
            count: None,
            detail: msg,
        };
    }

    if let Some(cnt) = fallback_count.filter(|&c| c > 0) {
        return DanmakuSourceSummary {
            id: id.into(),
            label: label.into(),
            status: "hit".into(),
            count: Some(cnt),
            detail: format!("已命中 {cnt} 条弹幕"),
        };
    }

    DanmakuSourceSummary {
        id: id.into(),
        label: label.into(),
        status: "miss".into(),
        count: None,
        detail: format!("{label}未命中当前分集"),
    }
}

/// 统计外部平台源（腾讯 / 爱奇艺 / 优酷等）额外贡献的条数。
fn sum_extra_sources(resp: &Value) -> i64 {
    let Some(arr) = resp.get("sources").and_then(|v| v.as_array()) else {
        return 0;
    };
    let mut extra = 0i64;
    for s in arr {
        let id = s.get("id").and_then(|x| x.as_str()).unwrap_or("");
        if matches!(id, "danmu_api" | "bilibili" | "dandanplay" | "") {
            continue;
        }
        let used = s.get("used").and_then(|x| x.as_bool()).unwrap_or(false);
        if used {
            if let Some(c) = s.get("count").and_then(|x| x.as_i64()) {
                if c > 0 {
                    extra += c;
                }
            }
        }
    }
    extra
}

async fn query_shim_preview(
    http: &reqwest::Client,
    title: &str,
    alt_title: &str,
    season: u32,
    episode: i64,
    series_guid: &str,
    key: &str,
) -> Option<Value> {
    let out_path = preview_xml_path(key);
    if let Some(dir) = out_path.parent() {
        let _ = std::fs::create_dir_all(dir);
    }
    let out_str = out_path.to_string_lossy().to_string();
    let mut url = format!(
        "http://127.0.0.1:{}/danmaku?title={}&ep={}&season={}&out={}&threshold=1500&preview=1",
        crate::danmaku::LISTEN_PORT,
        urlencoding::encode(title),
        episode,
        season,
        urlencoding::encode(&out_str),
    );
    if !series_guid.is_empty() {
        url.push_str("&guid=");
        url.push_str(&urlencoding::encode(series_guid));
        url.push_str("&series=");
        url.push_str(&urlencoding::encode(series_guid));
    }
    if !alt_title.is_empty() {
        url.push_str("&alt=");
        url.push_str(&urlencoding::encode(alt_title));
    }

    let resp = http.get(&url).timeout(SHIM_TIMEOUT).send().await;
    // 清理临时 XML（仅做数据探测，不留磁盘残留）
    let _ = std::fs::remove_file(&out_path);

    match resp {
        Ok(r) if r.status().is_success() => r.json::<Value>().await.ok(),
        _ => None,
    }
}

/// 详情页弹幕三源数据摘要。
#[tauri::command]
pub async fn danmaku_detail_summary(
    app: AppHandle,
    state: State<'_, AppState>,
    title: String,
    alt_title: Option<String>,
    season: Option<u32>,
    episode: Option<i64>,
    parent_guid: Option<String>,
    force: Option<bool>,
) -> Result<DanmakuSummary, String> {
    let title_clean = title.trim().to_string();
    if title_clean.is_empty() {
        return Err("缺少作品标题".into());
    }
    let alt_clean = alt_title.unwrap_or_default().trim().to_string();
    let season_num = season.unwrap_or(0);
    let ep_num = episode.unwrap_or(0).max(0);
    let series_guid = parent_guid.unwrap_or_default().trim().to_string();
    let key = cache_key(&title_clean, season_num, ep_num);

    if !force.unwrap_or(false) {
        let store = cache_store().lock().unwrap_or_else(|e| e.into_inner());
        if let Some((at, cached)) = store.get(&key) {
            if at.elapsed() < CACHE_TTL {
                return Ok(cached.clone());
            }
        }
    }

    let cfg = state.config.read().await.clone();
    let self_enabled = cfg.danmu_api_enabled;
    let dd_sources = danmaku_sources::read_sources(&app);
    let dd_enabled: Vec<_> = dd_sources.into_iter().filter(|s| s.enabled).collect();
    let bili_logged_in = read_bili_logged_in(&state).await;

    // [perf-mem] 弹幕子进程已改为按需懒启动：首次打开详情页查弹幕时异步预热，不阻塞首屏且省去浏览态常驻 Node 进程
    crate::danmaku_shim::spawn_warmup(app.clone());
    crate::danmaku::builtin::spawn_warmup(app.clone());

    let http = shared_http();

    // 并发：shim 探测（自建源 + B站 + 外部源）与弹弹play 共享映射解析同时跑
    let (shim_res, shared_res) = tokio::join!(
        query_shim_preview(
            http,
            &title_clean,
            &alt_clean,
            season_num,
            ep_num,
            &series_guid,
            &key,
        ),
        async {
            if season_num > 0 && ep_num > 0 {
                shared_map::resolve(
                    http,
                    shared_map::effective_base(),
                    &title_clean,
                    season_num,
                    ep_num,
                )
                .await
            } else {
                None
            }
        }
    );

    let (self_src, bili_src, total_count, extra_count) = if let Some(resp) = shim_res {
        let self_cnt = resp.get("self_count").and_then(|x| x.as_i64());
        let bili_cnt = resp.get("bilibili_count").and_then(|x| x.as_i64());
        let self_item = extract_shim_source(&resp, "danmu_api", "自建源", self_enabled, self_cnt);
        let mut bili_item = extract_shim_source(&resp, "bilibili", "B站", true, bili_cnt);
        if bili_logged_in == Some(false) && bili_item.status == "miss" {
            bili_item.detail = format!("{}（未登录 B 站账号，可登录提升命中率）", bili_item.detail);
        }
        let extra = sum_extra_sources(&resp);
        let merged = resp
            .get("danmaku_count")
            .and_then(|x| x.as_i64())
            .filter(|&c| c > 0)
            .unwrap_or_else(|| {
                self_item.count.unwrap_or(0) + bili_item.count.unwrap_or(0) + extra
            });
        (self_item, bili_item, merged, extra)
    } else {
        // shim 未就绪：降级直连 Rust 自建源，保证页面不报错且尽可能给出真实数据
        let self_item = if !self_enabled {
            DanmakuSourceSummary {
                id: "danmu_api".into(),
                label: "自建源".into(),
                status: "disabled".into(),
                count: None,
                detail: "自建源已在设置中关闭".into(),
            }
        } else {
            let bases = effective_bases(&cfg);
            let out_path = preview_xml_path(&format!("{key}|fallback"));
            let out_str = out_path.to_string_lossy().to_string();
            let cli = client::SelfHostedClient::new(bases);
            let outcome = cli
                .auto_fetch(
                    &title_clean,
                    ep_num,
                    &out_str,
                    season_num,
                    "",
                    &series_guid,
                    &alt_clean,
                )
                .await;
            let _ = std::fs::remove_file(&out_path);
            match outcome {
                Some(o) if o.ok && o.danmaku_count > 0 => DanmakuSourceSummary {
                    id: "danmu_api".into(),
                    label: "自建源".into(),
                    status: "hit".into(),
                    count: Some(o.danmaku_count),
                    detail: o
                        .matched_title
                        .map(|t| format!("命中《{t}》"))
                        .unwrap_or_else(|| format!("已命中 {} 条弹幕", o.danmaku_count)),
                },
                _ => DanmakuSourceSummary {
                    id: "danmu_api".into(),
                    label: "自建源".into(),
                    status: "miss".into(),
                    count: None,
                    detail: {
                        let r = cli.last_fail_reason();
                        if r.is_empty() {
                            "自建源未命中当前分集".into()
                        } else {
                            r
                        }
                    },
                },
            }
        };
        let bili_item = DanmakuSourceSummary {
            id: "bilibili".into(),
            label: "B站".into(),
            status: "error".into(),
            count: None,
            detail: "本地弹幕服务未就绪，播放时将自动拉取".into(),
        };
        let total = self_item.count.unwrap_or(0);
        (self_item, bili_item, total, 0)
    };

    // 第三源：弹弹play（播放时由 MPV Lua 自动拉取；这里展示启用源数与共享映射命中态）
    let dd_src = if dd_enabled.is_empty() {
        DanmakuSourceSummary {
            id: "dandanplay".into(),
            label: "弹弹play".into(),
            status: "disabled".into(),
            count: None,
            detail: "未启用任何弹弹play 兼容源".into(),
        }
    } else if let Some(m) = shared_res {
        let ep_hint = m
            .episode_title
            .filter(|s| !s.trim().is_empty())
            .map(|t| format!("（{t}）"))
            .unwrap_or_default();
        DanmakuSourceSummary {
            id: "dandanplay".into(),
            label: "弹弹play".into(),
            status: "mapped".into(),
            count: None,
            detail: format!(
                "已命中共享映射 #{}{}，播放时自动叠加",
                m.episode_id, ep_hint
            ),
        }
    } else {
        let primary = dd_enabled
            .first()
            .map(|s| s.name.as_str())
            .unwrap_or("弹弹play 官方");
        DanmakuSourceSummary {
            id: "dandanplay".into(),
            label: "弹弹play".into(),
            status: "ready".into(),
            count: None,
            detail: if dd_enabled.len() > 1 {
                format!("已启用 {} 个兼容源（默认 {primary}），播放时自动叠加", dd_enabled.len())
            } else {
                format!("已启用 {primary}，播放时自动叠加")
            },
        }
    };

    let sources = vec![self_src, bili_src, dd_src];
    let hit_sources = sources.iter().filter(|s| s.status == "hit").count();
    let ready_sources = sources
        .iter()
        .filter(|s| matches!(s.status.as_str(), "hit" | "mapped" | "ready"))
        .count();

    let summary = DanmakuSummary {
        total_count,
        hit_sources,
        ready_sources,
        episode_label: format_episode_label(season_num, ep_num),
        sources,
        extra_count,
        bili_logged_in,
    };

    {
        let mut store = cache_store().lock().unwrap_or_else(|e| e.into_inner());
        store.retain(|_, (at, _)| at.elapsed() < CACHE_TTL);
        store.insert(key, (Instant::now(), summary.clone()));
    }

    Ok(summary)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn episode_label_formats_correctly() {
        assert_eq!(format_episode_label(1, 6), "S1E6");
        assert_eq!(format_episode_label(0, 3), "第 3 集");
        assert_eq!(format_episode_label(0, 0), "");
    }

    #[test]
    fn extract_shim_source_handles_hit_and_miss() {
        let resp = json!({
            "ok": true,
            "danmaku_count": 3200,
            "sources": [
                { "id": "danmu_api", "used": true, "status": "success", "count": 2100, "detail": "命中《测试番》" },
                { "id": "bilibili", "used": false, "status": "no-result", "count": 0, "error": "未找到匹配" },
                { "id": "tencent", "used": true, "status": "success", "count": 1100 }
            ]
        });
        let s1 = extract_shim_source(&resp, "danmu_api", "自建源", true, Some(2100));
        assert_eq!(s1.status, "hit");
        assert_eq!(s1.count, Some(2100));
        assert_eq!(s1.detail, "命中《测试番》");

        let s2 = extract_shim_source(&resp, "bilibili", "B站", true, None);
        assert_eq!(s2.status, "miss");
        assert_eq!(s2.count, None);

        let s3 = extract_shim_source(&resp, "danmu_api", "自建源", false, Some(2100));
        assert_eq!(s3.status, "disabled");

        assert_eq!(sum_extra_sources(&resp), 1100);
    }
}
