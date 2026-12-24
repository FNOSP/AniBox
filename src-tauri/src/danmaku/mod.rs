//! 弹幕子系统 —— 纯 Rust 实现，全面替代 Node.js shim。
//!
//! 监听 127.0.0.1:22347（Lua 硬编码端口），原生承接：
//!   · 自建源（`danmu_api`，含多元聚合、平台白名单、单集条数上限）
//!   · 内置 B 站弹幕（Cookie 体检、WBI 签名、两轮搜索、分P、protobuf seg.so 解析）
//!   · 外部源（腾讯视频、爱奇艺；优酷保留按 vid 拉取模块）
//!   · NAS 外挂字幕代理（`/nas-subtitles*`，直接复用 `crate::nas_subtitle`）

pub mod bilibili;
pub mod builtin;
pub mod client;
// [danmaku-diagnose] 设置面板「诊断」：逐项检查弹幕服务 / 自建源 / 业务匹配 / Cookie / 播放上下文
pub mod diagnose;
pub mod ext_common;
pub mod iqiyi;
pub mod matching;
pub mod memory;
pub mod nas_sub_http;
pub mod orchestrator;
pub mod server;
// [lc-2330] 弹幕共享映射（inbox.690075.xyz）：一季选对一次，同组设备自动命中
pub mod shared_map;
// 详情页弹幕三源数据摘要（自建源 / B站 / 弹弹play）
pub mod summary;
pub mod tencent;
pub mod types;
pub mod xml;
pub mod youku;

use serde_json::{json, Value};
use std::path::PathBuf;
use std::sync::Mutex;
use types::SelfHostedOutcome;

/// Lua 硬编码的弹幕服务端口（纯 Rust 原生监听）。
pub const LISTEN_PORT: u16 = 22347;

static SCRIPT_DIR: Mutex<Option<PathBuf>> = Mutex::new(None);

/// 设置/更新 `uosc_danmaku` 脚本目录（用于读取 `bili_cookie.txt`、`danmaku_block_types.json` 等）。
pub fn set_script_dir(dir: Option<PathBuf>) {
    *SCRIPT_DIR.lock().unwrap_or_else(|e| e.into_inner()) = dir;
}

/// 读取当前记录的 `uosc_danmaku` 脚本目录。
pub fn current_script_dir() -> Option<PathBuf> {
    SCRIPT_DIR.lock().unwrap_or_else(|e| e.into_inner()).clone()
}

/// 当前弹幕引擎（已全量迁移至纯 Rust，不再启动 Node.js）。
pub fn resolve_engine(_cfg: &crate::config::Config) -> &'static str {
    "rust"
}

pub fn start_engine(script_dir: Option<PathBuf>) -> Result<(), String> {
    if script_dir.is_some() {
        set_script_dir(script_dir);
    }
    server::start(LISTEN_PORT)
}

pub fn stop_engine() {
    server::stop();
}

/// 用户**显式填写**的地址列表（去空/去尾斜杠/去重）。
pub fn user_bases(cfg: &crate::config::Config) -> Vec<String> {
    let mut list: Vec<String> = cfg
        .danmu_api_bases
        .iter()
        .map(|b| b.trim().trim_end_matches('/').to_string())
        .filter(|b| !b.is_empty())
        .collect();
    if list.is_empty() {
        let single = cfg.danmu_api_base.trim().trim_end_matches('/').to_string();
        if !single.is_empty() {
            list.push(single);
        }
    }
    let mut seen = std::collections::HashSet::new();
    list.retain(|b| seen.insert(b.clone()));
    list
}

/// 生效的自建源地址列表：
///   - 若「自建弹幕接口」开关开启，包含用户手动填写的 `danmu_api_bases`；
///   - 若「NAS 服务 → 共享内置多平台弹幕源」开启，独立并入 NAS 内置弹幕地址（不受手动自建开关关停影响）。
pub fn effective_bases(cfg: &crate::config::Config) -> Vec<String> {
    let mut list = if cfg.danmu_api_enabled {
        user_bases(cfg)
    } else {
        Vec::new()
    };
    if let Some(nas_base) = crate::nas_service::effective_nas_danmu_base(cfg) {
        if !list.iter().any(|u| u == &nas_base) {
            list.push(nas_base);
        }
    }
    list
}

/// 是否存在任意已启用的弹幕 API 源（手动自建或 NAS 内置共享）。
pub fn is_self_hosted_active(cfg: &crate::config::Config) -> bool {
    !effective_bases(cfg).is_empty()
}

/// 首个生效地址（Lua 闸门同步用）。
pub fn effective_base(cfg: &crate::config::Config) -> String {
    effective_bases(cfg).into_iter().next().unwrap_or_default()
}

/// 内置 Node.js 实例已全量剔除，恒返回 false。
#[allow(dead_code)]
pub fn uses_builtin(_cfg: &crate::config::Config) -> bool {
    false
}

/// 与 shim `/danmaku` 同构的结果 JSON。
pub fn result_json(o: &SelfHostedOutcome) -> Value {
    if !o.ok {
        return json!({
            "ok": false,
            "error": o.error.clone().unwrap_or_else(|| "未命中".into()),
            "sources": o.traces,
        });
    }
    json!({
        "ok": true,
        "bvid": Value::Null,
        "title": o.title,
        "matched_title": o.matched_title.clone().unwrap_or_default(),
        "sim": 1,
        "danmaku_count": o.danmaku_count,
        "source": client::SOURCE_LABEL,
        "cid": Value::Null,
        "aggregated_from": o.aggregated_from.clone(),
        "cookie_status": Value::Null,
        "season_id": Value::Null,
        "epid": Value::Null,
        "season_mismatch": false,
        "sources": o.traces,
        "self_count": o.danmaku_count,
        "bilibili_count": Value::Null,
    })
}

/// 调试命令：只跑自建源三跳，返回与 shim 同构的 JSON 并写 XML。
#[tauri::command]
pub async fn danmaku_fetch_selfhosted(
    state: tauri::State<'_, crate::AppState>,
    title: String,
    ep: Option<i64>,
    season: Option<i64>,
    out: String,
    threshold: Option<i64>,
) -> Result<Value, String> {
    if title.trim().is_empty() || out.trim().is_empty() {
        return Err("缺少 title 或 out 参数".into());
    }
    if !xml::is_safe_path(&out) {
        return Err("out 路径不在允许的弹幕缓存目录内".into());
    }
    let _ = threshold;
    let cfg = state.config.read().await.clone();
    if !cfg.danmu_api_enabled {
        return Err("自建弹幕接口未启用".into());
    }
    let bases = effective_bases(&cfg);
    if bases.is_empty() {
        return Err("未配置自建弹幕接口地址".into());
    }
    let client = client::SelfHostedClient::new(bases).with_multi_aggregate(cfg.danmu_multi_aggregate);
    let ep = ep.unwrap_or(0);
    let season = season.unwrap_or(0).max(0) as u32;
    let series = {
        let path = std::env::temp_dir().join("anibox-play-meta.json");
        std::fs::read_to_string(path)
            .ok()
            .and_then(|s| serde_json::from_str::<Value>(&s).ok())
            .and_then(|v| {
                v.get("parentGuid")
                    .or_else(|| v.get("episodeGuid"))
                    .and_then(|x| x.as_str())
                    .map(|s| s.to_string())
            })
            .unwrap_or_default()
    };
    match client
        .auto_fetch(&title, ep, &out, season, "", &series, "")
        .await
    {
        Some(o) => Ok(result_json(&o)),
        None => Ok(result_json(&SelfHostedOutcome::miss(
            client.last_fail_reason(),
        ))),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use types::SelfHostedOutcome;

    #[test]
    fn hit_contract_has_all_fields() {
        let o = SelfHostedOutcome::hit(123, "番名 - 第1集".into(), "番名".into());
        let v = result_json(&o);
        for key in [
            "ok",
            "bvid",
            "title",
            "matched_title",
            "sim",
            "danmaku_count",
            "source",
            "cid",
            "aggregated_from",
            "cookie_status",
            "season_id",
            "epid",
            "season_mismatch",
            "sources",
            "self_count",
            "bilibili_count",
        ] {
            assert!(v.get(key).is_some(), "契约缺少字段 {key}");
        }
        assert_eq!(v["ok"], json!(true));
        assert_eq!(v["danmaku_count"], json!(123));
        assert_eq!(v["source"], json!("自建源(danmu_api)"));
        assert_eq!(v["sources"].as_array().unwrap().len(), 3);
        assert_eq!(v["sources"][0]["id"], json!("danmu_api"));
        assert_eq!(v["sources"][0]["used"], json!(true));
    }

    #[test]
    fn miss_contract_has_error_and_sources() {
        let o = SelfHostedOutcome::miss("未命中".into());
        let v = result_json(&o);
        assert_eq!(v["ok"], json!(false));
        assert_eq!(v["error"], json!("未命中"));
        assert!(v["sources"].is_array());
    }

    #[test]
    fn engine_resolution_always_rust() {
        let mut cfg = crate::config::Config::default();
        assert_eq!(resolve_engine(&cfg), "rust");
        cfg.danmu_engine = "node".into();
        assert_eq!(resolve_engine(&cfg), "rust");
        assert!(!uses_builtin(&cfg));
        assert!(effective_bases(&cfg).is_empty());
    }
}
