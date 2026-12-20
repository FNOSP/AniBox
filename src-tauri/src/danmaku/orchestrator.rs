//! 纯 Rust 多源弹幕并发编排器（完整替代 Node `bili-runner.cjs`）。
//!
//! 链路：
//!   · 主链路：自建源（`danmu_api`，支持多元聚合/平台白名单/上限采样） + 内置 B 站（按 threshold 合并）
//!   · 外部源（并发）：腾讯视频 + 爱奇艺（按设置开关门控）
//!   · 合并去重：流式读写 XML，按 `<d p="...">text</d>` 去重并遵循单集上限
//!   · 候选合并：自建源候选置顶 + B 站四路候选

use crate::danmaku::bilibili;
use crate::danmaku::client::SelfHostedClient;
use crate::danmaku::iqiyi;
use crate::danmaku::tencent;
use crate::danmaku::types::DanmuConfigFile;
use crate::danmaku::xml;
use serde_json::{json, Value};
use std::collections::HashSet;
use std::path::Path;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

fn now_iso_lite() -> String {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs().to_string())
        .unwrap_or_default()
}

fn norm_trace(
    id: &str,
    attempted: bool,
    used: bool,
    detail: Option<String>,
    error: Option<String>,
    skipped_reason: Option<String>,
    count: i64,
) -> Value {
    let status = if used {
        "success"
    } else if attempted {
        let e = error.as_deref().unwrap_or("");
        if e.contains("未命中")
            || e.contains("未找到")
            || e.contains("未收录")
            || e.contains("无匹配")
            || e.contains("无结果")
            || e.contains("0 条")
            || e.contains("为空")
        {
            "no-result"
        } else {
            "failed"
        }
    } else {
        "skipped"
    };
    let mut obj = json!({
        "id": id,
        "attempted": attempted,
        "used": used,
        "status": status,
        "count": count,
        "error": error,
        "time": now_iso_lite(),
    });
    if let Some(m) = obj.as_object_mut() {
        if let Some(d) = detail {
            m.insert("detail".into(), Value::String(d));
        }
        if let Some(s) = skipped_reason {
            m.insert("skippedReason".into(), Value::String(s));
        }
    }
    obj
}

fn read_all_lines(path: &str) -> Vec<String> {
    xml::read_lines(path)
}

fn merge_xml_files_capped(out: &str, srcs: &[String], max_count: usize) -> Result<i64, String> {
    let mut seen: HashSet<String> = HashSet::new();
    let mut uniq: Vec<String> = Vec::new();
    for s in srcs {
        for line in read_all_lines(s) {
            if seen.insert(line.clone()) {
                uniq.push(line);
            }
        }
    }
    if max_count > 0 && uniq.len() > max_count {
        let total = uniq.len();
        let mut sampled = Vec::with_capacity(max_count);
        for i in 0..max_count {
            sampled.push(uniq[(i * total) / max_count].clone());
        }
        uniq = sampled;
    }
    xml::merge_and_write(out, &uniq).map_err(|e| format!("写入合并弹幕 XML 失败: {e}"))
}

#[allow(clippy::too_many_arguments)]
pub async fn run_all(
    cfg: &DanmuConfigFile,
    script_dir: Option<&Path>,
    title: &str,
    ep: i64,
    out: &str,
    threshold: i64,
    season: u32,
    series: &str,
    alt: &str,
) -> Value {
    let bases = cfg.effective_bases();
    let self_active = cfg.enabled && !bases.is_empty();
    let budget = Duration::from_secs(45);

    let tmp_self = format!("{out}.self.tmp.xml");
    let tmp_bili = format!("{out}.bili.tmp.xml");
    let tmp_tencent = format!("{out}.tencent.tmp.xml");
    let tmp_iqiyi = format!("{out}.iqiyi.tmp.xml");

    let tencent_on = cfg.tencent_enabled;
    let iqiyi_on = cfg.iqiyi_enabled;

    let self_fut = async {
        if !self_active {
            return (None, String::new());
        }
        let client = SelfHostedClient::new(bases.clone())
            .with_multi_aggregate(cfg.multi_aggregate)
            .with_multi_platforms(cfg.multi_platforms.clone())
            .with_multi_max_count(cfg.multi_max_count);
        let res = client.auto_fetch(title, ep, &tmp_self, season, "", series, alt).await;
        (res, client.last_fail_reason())
    };
    let bili_fut = bilibili::run(script_dir, title, ep, &tmp_bili, threshold, season, alt);
    let tc_fut = async {
        if tencent_on {
            Some(tencent::run(title, season, &tmp_tencent, budget).await)
        } else {
            None
        }
    };
    let iq_fut = async {
        if iqiyi_on {
            Some(iqiyi::run(title, season, ep, &tmp_iqiyi, budget).await)
        } else {
            None
        }
    };

    let ((self_res, self_fail), bili_res, tc_res, iq_res) =
        tokio::join!(self_fut, bili_fut, tc_fut, iq_fut);

    let mut traces: Vec<Value> = Vec::new();
    let mut usable_files: Vec<(String, String, i64)> = Vec::new(); // (id, path, count)
    let mut self_count: Option<i64> = None;
    let mut bili_count: Option<i64> = None;
    let mut matched_title = String::new();
    let mut aggregated_from: Option<String> = None;

    // 1. 自建源 trace
    if !self_active {
        traces.push(norm_trace(
            "danmu_api",
            false,
            false,
            None,
            None,
            Some("未启用（设置 → 弹幕 → 自建弹幕接口）".into()),
            0,
        ));
    } else if let Some(o) = self_res {
        if o.ok && o.danmaku_count > 0 {
            self_count = Some(o.danmaku_count);
            aggregated_from = o.aggregated_from.clone();
            let mt = o.matched_title.clone().unwrap_or_else(|| title.to_string());
            matched_title = mt.clone();
            let agg_hint = aggregated_from
                .as_deref()
                .map(|a| format!("，多元聚合：{a}"))
                .unwrap_or_default();
            traces.push(norm_trace(
                "danmu_api",
                true,
                true,
                Some(format!("命中《{mt}》（{agg_hint}）").replace("（，", "（")),
                None,
                None,
                o.danmaku_count,
            ));
            usable_files.push(("danmu_api".into(), tmp_self.clone(), o.danmaku_count));
        } else {
            traces.push(norm_trace(
                "danmu_api",
                true,
                false,
                None,
                Some(if self_fail.is_empty() { "未命中".into() } else { self_fail }),
                None,
                0,
            ));
        }
    } else {
        traces.push(norm_trace(
            "danmu_api",
            true,
            false,
            None,
            Some(if self_fail.is_empty() { "未命中".into() } else { self_fail }),
            None,
            0,
        ));
    }

    // 2. B 站 trace
    if bili_res.ok && bili_res.count > 0 {
        bili_count = Some(bili_res.count);
        if matched_title.is_empty() {
            matched_title = bili_res.matched_title.clone();
        }
        traces.push(norm_trace(
            "bilibili",
            true,
            true,
            Some(format!("命中《{}》", bili_res.matched_title)),
            None,
            None,
            bili_res.count,
        ));
        usable_files.push(("bilibili".into(), tmp_bili.clone(), bili_res.count));
    } else {
        traces.push(norm_trace(
            "bilibili",
            true,
            false,
            None,
            Some(if bili_res.error.is_empty() { "未命中".into() } else { bili_res.error.clone() }),
            None,
            0,
        ));
    }

    // 3. 弹弹play 占位（MPV Lua 侧拉取叠加）
    traces.push(norm_trace(
        "dandanplay",
        false,
        false,
        None,
        None,
        Some("弹弹play 由 MPV 弹幕脚本三源全拉叠加".into()),
        0,
    ));

    // 4. 腾讯 trace
    match tc_res {
        Some(r) if r.ok && r.count > 0 => {
            if matched_title.is_empty() {
                matched_title = r.matched_title.clone();
            }
            traces.push(norm_trace(
                "tencent",
                true,
                true,
                Some(format!("命中《{}》", r.matched_title)),
                None,
                None,
                r.count,
            ));
            usable_files.push(("tencent".into(), tmp_tencent.clone(), r.count));
        }
        Some(r) => {
            traces.push(norm_trace("tencent", true, false, None, Some(r.error), None, 0));
        }
        None => {
            traces.push(norm_trace(
                "tencent",
                false,
                false,
                None,
                None,
                Some("腾讯弹幕源已关闭".into()),
                0,
            ));
        }
    }

    // 5. 爱奇艺 trace
    match iq_res {
        Some(r) if r.ok && r.count > 0 => {
            if matched_title.is_empty() {
                matched_title = r.matched_title.clone();
            }
            traces.push(norm_trace(
                "iqiyi",
                true,
                true,
                Some(format!("命中《{}》", r.matched_title)),
                None,
                None,
                r.count,
            ));
            usable_files.push(("iqiyi".into(), tmp_iqiyi.clone(), r.count));
        }
        Some(r) => {
            traces.push(norm_trace("iqiyi", true, false, None, Some(r.error), None, 0));
        }
        None => {
            traces.push(norm_trace(
                "iqiyi",
                false,
                false,
                None,
                None,
                Some("爱奇艺弹幕源已关闭".into()),
                0,
            ));
        }
    }

    let cleanup = || {
        for p in [&tmp_self, &tmp_bili, &tmp_tencent, &tmp_iqiyi] {
            let _ = std::fs::remove_file(p);
        }
    };

    if usable_files.is_empty() {
        cleanup();
        return json!({
            "ok": false,
            "error": if bili_res.error.is_empty() { "各弹幕源均未命中".to_string() } else { bili_res.error },
            "sources": traces,
        });
    }

    let source_label = usable_files
        .iter()
        .map(|(id, _, _)| id.as_str())
        .collect::<Vec<_>>()
        .join("+");
    let paths: Vec<String> = usable_files.iter().map(|(_, p, _)| p.clone()).collect();
    let cap = cfg.multi_max_count;

    let merged_res = if paths.len() == 1 && cap == 0 {
        let single_path = &paths[0];
        let body = std::fs::read_to_string(single_path).unwrap_or_default();
        xml::write_raw(out, &body)
            .map(|_| usable_files[0].2)
            .map_err(|e| format!("写入弹幕 XML 失败: {e}"))
    } else {
        merge_xml_files_capped(out, &paths, cap)
    };
    cleanup();

    match merged_res {
        Ok(total) => json!({
            "ok": true,
            "bvid": bili_res.bvid,
            "title": title,
            "matched_title": matched_title,
            "sim": bili_res.sim.unwrap_or(1.0),
            "danmaku_count": total,
            "source": source_label,
            "cid": bili_res.cid,
            "aggregated_from": aggregated_from,
            "cookie_status": bili_res.cookie_status,
            "season_id": bili_res.season_id,
            "epid": bili_res.epid,
            "season_mismatch": bili_res.season_mismatch,
            "sources": traces,
            "self_count": self_count,
            "bilibili_count": bili_count,
        }),
        Err(e) => json!({
            "ok": false,
            "error": e,
            "sources": traces,
        }),
    }
}

pub async fn candidates(
    cfg: &DanmuConfigFile,
    script_dir: Option<&Path>,
    title: &str,
    ep: i64,
    season: u32,
) -> Value {
    let bases = cfg.effective_bases();
    let self_active = cfg.enabled && !bases.is_empty();
    let self_fut = async {
        if !self_active {
            return Vec::new();
        }
        SelfHostedClient::new(bases.clone())
            .candidates(title, ep, season)
            .await
    };
    let bili_fut = bilibili::search_candidates(script_dir, title, ep, season);
    let (self_cands, bili_cands) = tokio::join!(self_fut, bili_fut);

    let self_count = self_cands.len();
    let mut merged = Vec::with_capacity(self_cands.len() + bili_cands.len());
    merged.extend(self_cands);
    merged.extend(bili_cands);
    for (i, c) in merged.iter_mut().enumerate() {
        if let Some(obj) = c.as_object_mut() {
            obj.insert("index".into(), json!(i));
        }
    }
    let status = json!({
        "active": self_active,
        "matched": self_count > 0,
        "count": self_count,
    });
    if merged.is_empty() {
        json!({ "ok": false, "error": "未找到候选", "selfHosted": status })
    } else {
        json!({ "ok": true, "candidates": merged, "selfHosted": status })
    }
}

pub async fn fetch_by_bvid(
    cfg: &DanmuConfigFile,
    script_dir: Option<&Path>,
    title: &str,
    bvid: &str,
    out: &str,
    ep: i64,
    force_cid: i64,
    series: &str,
) -> Value {
    if let Some(raw_all) = bvid.strip_prefix("dmapi-all:") {
        let bases = cfg.effective_bases();
        if !cfg.enabled || bases.is_empty() {
            return json!({ "ok": false, "error": "自建弹幕接口未启用" });
        }
        let client = SelfHostedClient::new(bases).with_multi_max_count(cfg.multi_max_count);
        return match client.fetch_by_ids(raw_all, title, out, series).await {
            Some(o) => json!({
                "ok": true,
                "bvid": bvid,
                "title": title,
                "matched_title": o.matched_title.unwrap_or_else(|| title.to_string()),
                "aggregated_from": o.aggregated_from,
                "danmaku_count": o.danmaku_count,
                "source": crate::danmaku::client::SOURCE_LABEL,
                "sources": o.traces,
            }),
            None => json!({ "ok": false, "error": client.last_fail_reason() }),
        };
    }
    if let Some(raw_id) = bvid.strip_prefix("dmapi:") {
        let bases = cfg.effective_bases();
        if !cfg.enabled || bases.is_empty() {
            return json!({ "ok": false, "error": "自建弹幕接口未启用" });
        }
        let client = SelfHostedClient::new(bases).with_multi_max_count(cfg.multi_max_count);
        return match client.fetch_by_ids(raw_id, title, out, series).await {
            Some(o) => json!({
                "ok": true,
                "bvid": bvid,
                "title": title,
                "matched_title": o.matched_title.unwrap_or_else(|| title.to_string()),
                "danmaku_count": o.danmaku_count,
                "source": crate::danmaku::client::SOURCE_LABEL,
                "sources": o.traces,
            }),
            None => json!({ "ok": false, "error": client.last_fail_reason() }),
        };
    }
    let r = bilibili::run_by_bvid(script_dir, title, bvid, out, ep, force_cid).await;
    if r.ok {
        let traces = vec![
            norm_trace("danmu_api", false, false, None, None, Some("手动选定 B站 条目".into()), 0),
            norm_trace("bilibili", true, true, Some("手动选定直取".into()), None, None, r.count),
            norm_trace("dandanplay", false, false, None, None, Some("手动选定 B站 条目".into()), 0),
        ];
        json!({
            "ok": true,
            "bvid": r.bvid,
            "title": r.title,
            "matched_title": r.matched_title,
            "danmaku_count": r.count,
            "source": r.source,
            "cid": r.cid,
            "cookie_status": r.cookie_status,
            "sources": traces,
        })
    } else {
        json!({ "ok": false, "error": r.error })
    }
}
