//! 应用信息、更新检测、检测源探测、断点续传下载与安装包拉起命令。

use super::overlay::{app_data_dir, clear_web_overlay};
use super::source::*;
use super::version::*;
use crate::libmpv::trace;
use crate::update_cache;
use std::path::PathBuf;
use std::sync::atomic::Ordering;
use tauri::{AppHandle, Manager};
use tokio::io::AsyncWriteExt;

// ───────────────────────── 命令：应用信息 ─────────────────────────

#[tauri::command]
pub fn app_info(app: AppHandle) -> AppInfo {
    let pkg = app.package_info();
    let desc = if pkg.description.trim().is_empty() {
        APP_DESCRIPTION_PLACEHOLDER.to_string()
    } else {
        pkg.description.to_string()
    };
    AppInfo {
        name: pkg.name.clone(),
        version: pkg.version.to_string(),
        repo_url: REPO_URL_PLACEHOLDER.to_string(),
        description: desc,
        build_time: build_time_local(),
    }
}

/// [lc-2635] 构建时间（`YYYY-MM-DD HH:MM`，本地时区）。
///
/// `ANIBOX_BUILD_EPOCH` 由 build.rs 在编译期注入；缺失（例如用 `cargo build --cfg`
/// 绕过 build script 的通道）时返回空串，前端据此不显示括号内容 ——
/// **不编造**当前时间，否则会误报成「构建时间 = 打开设置的时间」。
pub(super) fn build_time_local() -> String {
    let raw = option_env!("ANIBOX_BUILD_EPOCH").unwrap_or("");
    let Ok(secs) = raw.parse::<i64>() else {
        return String::new();
    };
    format_local_minute(secs)
}

/// UNIX 秒 → 本地时区 `YYYY-MM-DD HH:MM`。
/// Windows 走系统时区（含夏令时，复用与 `history.rs` 同一组 Win32 API）；
/// 其它平台退化为 UTC（本软件主交付形态是 Windows）。
#[cfg(target_os = "windows")]
pub(super) fn format_local_minute(unix_secs: i64) -> String {
    use windows_sys::Win32::Foundation::FILETIME;
    use windows_sys::Win32::System::Time::{FileTimeToSystemTime, SystemTimeToTzSpecificLocalTime};
    // FILETIME = 100ns 间隔，起点 1601-01-01；先加 Unix epoch 差值再换算。
    let ft_val = (unix_secs as i128 + 11_644_473_600i128) * 10_000_000i128;
    let filetime = FILETIME {
        dwLowDateTime: (ft_val & 0xFFFF_FFFF) as u32,
        dwHighDateTime: ((ft_val >> 32) & 0xFFFF_FFFF) as u32,
    };
    let mut utc_st: windows_sys::Win32::Foundation::SYSTEMTIME = unsafe { std::mem::zeroed() };
    if unsafe { FileTimeToSystemTime(&filetime, &mut utc_st) } == 0 {
        return String::new();
    }
    let mut local_st: windows_sys::Win32::Foundation::SYSTEMTIME = unsafe { std::mem::zeroed() };
    if unsafe { SystemTimeToTzSpecificLocalTime(std::ptr::null(), &utc_st, &mut local_st) } == 0 {
        return String::new();
    }
    format!(
        "{:04}-{:02}-{:02} {:02}:{:02}",
        local_st.wYear, local_st.wMonth, local_st.wDay, local_st.wHour, local_st.wMinute
    )
}

#[cfg(not(target_os = "windows"))]
pub(super) fn format_local_minute(unix_secs: i64) -> String {
    let days = unix_secs.div_euclid(86_400);
    let secs_of_day = unix_secs.rem_euclid(86_400);
    let hh = secs_of_day / 3600;
    let mm = (secs_of_day % 3600) / 60;
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + if m <= 2 { 1 } else { 0 };
    format!("{y:04}-{m:02}-{d:02} {hh:02}:{mm:02}")
}

// ───────────────────────── 命令：更新检查 ─────────────────────────

#[tauri::command]
pub async fn update_check(app: AppHandle) -> Result<UpdateInfo, String> {
    let current = app.package_info().version.to_string();
    if crate::store_edition::IS_STORE_EDITION {
        return Ok(UpdateInfo {
            has_update: false,
            current_version: current.clone(),
            latest_version: current,
            update_type: "full".into(),
            notes: "当前为 Microsoft Store 版本，应用更新由商店自动管理。".into(),
            published_at: String::new(),
            download_url: None,
            patch_url: None,
            html_url: String::new(),
            platform: target_os_slug().into(),
            arch: target_arch_slug().into(),
            source: "Microsoft Store".into(),
            cooldown_remaining: 0,
            from_cache: false,
            cached_download: None,
        });
    }

    // 冷却：30 秒内重复调用直接返回上次结果（启动自动检测也受此约束）
    let left = cooldown_left("check");
    if left > 0 {
        let cached_info = check_cache()
            .lock()
            .ok()
            .and_then(|c| c.as_ref().map(|(_, info)| info.clone()));
        if let Some(mut info) = cached_info {
            info.cooldown_remaining = left;
            info.from_cache = true;
            // 同步刷新本地已下载就绪包状态（避免 30s 内刚下载完或被清理导致状态过期）
            if info.has_update && !info.latest_version.is_empty() {
                if let Ok(base) = app_data_dir(&app) {
                    let updates_dir = base.join("updates");
                    info.cached_download = update_cache::inspect_ready_installer(
                        &updates_dir,
                        &info.latest_version,
                        0,
                    )
                    .await;
                }
            } else {
                info.cached_download = None;
            }
            trace(&format!("[update] 命中冷却缓存（剩余 {left}s），不重复请求更新源"));
            return Ok(info);
        }
    }
    cooldown_mark("check");

    let (m, source) = match fetch_manifest_ordered().await {
        Ok(v) => v,
        Err(e) => {
            // 与旧项目一致：清单不可达时静默视为“无更新”，不打扰用户
            trace(&format!("[update] 检查失败（视为无更新）: {e}"));
            let info = UpdateInfo {
                has_update: false,
                current_version: current,
                latest_version: String::new(),
                update_type: "full".into(),
                notes: String::new(),
                published_at: String::new(),
                download_url: None,
                patch_url: None,
                html_url: REPO_URL_PLACEHOLDER.to_string(),
                platform: target_os_slug().to_string(),
                arch: target_arch_slug().to_string(),
                source: String::new(),
                cooldown_remaining: 0,
                from_cache: false,
                cached_download: None,
            };
            if let Ok(mut cache) = check_cache().lock() {
                *cache = Some((std::time::Instant::now(), info.clone()));
            }
            return Ok(info);
        }
    };

    let latest_raw = m.raw_version();
    let latest = normalize_display_version(&latest_raw);
    let kind = classify_update(&current, &latest_raw);
    let has_update = kind.is_some();
    let update_type = kind.unwrap_or("full").to_string();
    trace(&format!(
        "[update] 当前 {current} / 最新 {latest} / 类型 {update_type} / hasUpdate={has_update} / 源 {source:?}"
    ));

    let os = target_os_slug();
    let arch = target_arch_slug();
    let mut download_url = if m.download_url.trim().is_empty() {
        None
    } else {
        Some(m.download_url.trim().to_string())
    };

    // 清单里的 downloadUrl 可能指向其它平台（例如 Windows exe 发给 mac/linux）。
    // 命中更新时先校验；不匹配就尝试按命名规则找本平台包，找不到则清空，避免前端误导。
    if has_update {
        if let Some(dl) = download_url.clone() {
            if let Err(e) = check_asset_for_platform(&dl, os, arch) {
                trace(&format!(
                    "[update] 清单 downloadUrl 不适用于当前平台（{os}/{arch}）: {e}；尝试按命名规则查找"
                ));
                download_url = resolve_platform_candidates(&latest, os, arch)
                    .await
                    .map(|(u, _)| u);
                if download_url.is_none() {
                    trace("[update] 未找到本平台候选安装包，downloadUrl 置空（请到 Releases 手动下载）");
                }
            }
        }
    }

    let patch_url = if m.patch_url.trim().is_empty() {
        None
    } else {
        Some(m.patch_url.trim().to_string())
    };
    let html_url = if !m.html_url.trim().is_empty() {
        m.html_url.trim().to_string()
    } else if let Some(d) = &download_url {
        d.clone()
    } else {
        REPO_URL_PLACEHOLDER.to_string()
    };

    // 与本地 updates/ 缓存对账：
    // - 若下一版已发布而本地留着上一版未装的旧包，立即删除旧包；
    // - 若后台正在下载旧版，同时发出取消信号；
    // - 若本地已存在当前 latest 的完整安装包，直接随 UpdateInfo 带回。
    if has_update && !latest.is_empty() {
        let downloading_stale = active_download()
            .lock()
            .ok()
            .and_then(|g| g.as_ref().map(|a| compare_versions(&a.version, &latest) != std::cmp::Ordering::Equal))
            .unwrap_or(false);
        if downloading_stale {
            trace(&format!("[update] 发现更新版本 {latest}，中断旧版本后台下载"));
            CANCEL.store(true, Ordering::SeqCst);
        }
    }
    let cached_download = if let Ok(base) = app_data_dir(&app) {
        let updates_dir = base.join("updates");
        let target_ver = if has_update && update_type == "full" && !latest.is_empty() {
            Some(latest.as_str())
        } else {
            None
        };
        let (cached, removed) = update_cache::reconcile_for_latest(&updates_dir, &current, target_ver).await;
        if removed > 0 {
            trace(&format!(
                "[update] 检查更新对账清理旧安装包 {removed} 个（目标版本: {}）",
                target_ver.unwrap_or("无")
            ));
        }
        cached
    } else {
        None
    };

    let published_at = m.effective_date().to_string();
    let info = UpdateInfo {
        has_update,
        current_version: current,
        latest_version: latest,
        update_type,
        notes: m.notes,
        published_at,
        download_url,
        patch_url,
        html_url,
        platform: os.to_string(),
        arch: arch.to_string(),
        source: source.label().to_string(),
        cooldown_remaining: 0,
        from_cache: false,
        cached_download,
    };
    if let Ok(mut cache) = check_cache().lock() {
        *cache = Some((std::time::Instant::now(), info.clone()));
    }
    Ok(info)
}

/// 查询本地 `updates/` 目录中是否已存在指定版本且完整校验通过的安装包。
#[tauri::command]
pub async fn update_get_ready(app: AppHandle, version: String) -> Result<Option<DownloadResult>, String> {
    if crate::store_edition::IS_STORE_EDITION {
        return Ok(None);
    }
    let dir = app_data_dir(&app)?.join("updates");
    Ok(update_cache::inspect_ready_installer(&dir, &version, 0).await)
}

// ───────────────────────── 命令：检测源探测 ─────────────────────────

pub(super) async fn probe_one(
    id: &'static str,
    label: &'static str,
    source: ManifestSource,
    url: &str,
    respect_cooldown: bool,
) -> ProbeItem {
    // 同一源 30 秒内只真正请求一次
    if respect_cooldown {
        let left = cooldown_left(id);
        if left > 0 {
            return ProbeItem {
                id: id.to_string(),
                label: label.to_string(),
                url: url.to_string(),
                ok: false,
                status: None,
                elapsed_ms: 0,
                version: String::new(),
                error: String::new(),
                cooldown_remaining: left,
                skipped: true,
            };
        }
        cooldown_mark(id);
    }

    let started = std::time::Instant::now();
    let resp = match manifest_request(source, url).send().await {
        Ok(r) => r,
        Err(e) => {
            return ProbeItem {
                id: id.to_string(),
                label: label.to_string(),
                url: url.to_string(),
                ok: false,
                status: None,
                elapsed_ms: started.elapsed().as_millis() as u64,
                version: String::new(),
                error: format!("请求失败: {e}"),
                cooldown_remaining: 0,
                skipped: false,
            };
        }
    };
    let status = resp.status();
    let elapsed_ms = started.elapsed().as_millis() as u64;
    if !status.is_success() {
        return ProbeItem {
            id: id.to_string(),
            label: label.to_string(),
            url: url.to_string(),
            ok: false,
            status: Some(status.as_u16()),
            elapsed_ms,
            version: String::new(),
            error: format!("HTTP {status}"),
            cooldown_remaining: 0,
            skipped: false,
        };
    }
    let text = match resp.text().await {
        Ok(t) => t,
        Err(e) => {
            return ProbeItem {
                id: id.to_string(),
                label: label.to_string(),
                url: url.to_string(),
                ok: false,
                status: Some(status.as_u16()),
                elapsed_ms,
                version: String::new(),
                error: format!("读取失败: {e}"),
                cooldown_remaining: 0,
                skipped: false,
            };
        }
    };
    match serde_json::from_str::<Manifest>(&text) {
        Ok(m) if !m.raw_version().trim().is_empty() => ProbeItem {
            id: id.to_string(),
            label: label.to_string(),
            url: url.to_string(),
            ok: true,
            status: Some(status.as_u16()),
            elapsed_ms,
            version: m.raw_version(),
            error: String::new(),
            cooldown_remaining: 0,
            skipped: false,
        },
        Ok(_) => ProbeItem {
            id: id.to_string(),
            label: label.to_string(),
            url: url.to_string(),
            ok: false,
            status: Some(status.as_u16()),
            elapsed_ms,
            version: String::new(),
            error: "清单缺少版本号".into(),
            cooldown_remaining: 0,
            skipped: false,
        },
        Err(e) => ProbeItem {
            id: id.to_string(),
            label: label.to_string(),
            url: url.to_string(),
            ok: false,
            status: Some(status.as_u16()),
            elapsed_ms,
            version: String::new(),
            error: format!("JSON 解析失败: {e}"),
            cooldown_remaining: 0,
            skipped: false,
        },
    }
}

/// 依次探测三个源（腾讯 CNB → 自建镜像 → 原生 GitHub），只读、不改更新状态。
#[tauri::command]
pub async fn update_source_probe() -> Result<ProbeReport, String> {
    if crate::store_edition::IS_STORE_EDITION {
        return Err("商店版更新由 Microsoft Store 自动管理，不支持外部更新源探测。".into());
    }
    let mut items: Vec<ProbeItem> = Vec::new();

    items.push(
        probe_one(
            "cnb",
            "腾讯 CNB",
            ManifestSource::OfficialCnb,
            CNB_DESKTOP_MANIFEST_URL,
            true,
        )
        .await,
    );

    // 自建镜像：主址失败再试 workers 兜底（同属一个「源」）
    let hosts = mirror_hosts();
    let mut mirror_item: Option<ProbeItem> = None;
    for (idx, host) in hosts.iter().enumerate() {
        let url = format!("{host}{MIRROR_VERSION_PATH}");
        let item = probe_one(
            "mirror",
            "自建镜像",
            ManifestSource::Mirror,
            &url,
            idx == 0,
        )
        .await;
        let stop = item.ok || item.skipped;
        mirror_item = Some(item);
        if stop {
            break;
        }
    }
    if let Some(item) = mirror_item {
        items.push(item);
    }

    items.push(
        probe_one(
            "github",
            "原生 GitHub",
            ManifestSource::GitHub,
            NATIVE_MANIFEST_URL,
            true,
        )
        .await,
    );

    let cooldown_remaining = items
        .iter()
        .map(|i| i.cooldown_remaining)
        .max()
        .unwrap_or(0)
        .max(if items.iter().any(|i| !i.skipped) {
            CHECK_COOLDOWN.as_secs()
        } else {
            0
        });
    trace(&format!(
        "[update] 源探测完成: {}",
        items
            .iter()
            .map(|i| format!(
                "{}={}",
                i.label,
                if i.skipped {
                    format!("冷却{}s", i.cooldown_remaining)
                } else if i.ok {
                    format!("OK({}ms)", i.elapsed_ms)
                } else {
                    format!("FAIL({})", i.error)
                }
            ))
            .collect::<Vec<_>>()
            .join(" / ")
    ));
    Ok(ProbeReport {
        items,
        cooldown_remaining,
    })
}

// ───────────────────────── 命令：全量下载 ─────────────────────────

#[tauri::command]
pub async fn update_cancel() {
    CANCEL.store(true, Ordering::SeqCst);
}

#[tauri::command]
pub async fn update_download(app: AppHandle, version: String) -> Result<DownloadResult, String> {
    if crate::store_edition::IS_STORE_EDITION {
        return Err("商店版已禁用应用内自更新下载，请通过 Microsoft Store 获取更新。".into());
    }
    let norm_ver = normalize_display_version(&version);

    // 1) 同版本并发下载合并：如果后台已在下同一版本，直接等待复用结果（避免重复流写坏 .part）；
    //    如果正在下旧版本，则先置位 CANCEL 打断旧版本，待旧锁释放后再清旧包下新版。
    let existing_rx = {
        let guard = active_download().lock().ok();
        match guard.as_deref().and_then(|o| o.as_ref()) {
            Some(act) if !norm_ver.is_empty() && compare_versions(&act.version, &norm_ver) == std::cmp::Ordering::Equal => {
                trace(&format!("[update] 复用正在进行的同版本下载: {norm_ver}"));
                Some(act.tx.subscribe())
            }
            Some(act) => {
                trace(&format!(
                    "[update] 检测到旧版本下载（{}），取消并切换至新版（{norm_ver}）",
                    act.version
                ));
                CANCEL.store(true, Ordering::SeqCst);
                None
            }
            None => None,
        }
    };
    if let Some(mut rx) = existing_rx {
        return match rx.recv().await {
            Ok(res) => res,
            Err(_) => Err("下载任务已结束，请重试".into()),
        };
    }

    // 2) 串行化下载执行：拿到互斥锁后登记新代际，防止并发写同一目录
    let _dl_guard = download_lock().lock().await;

    // 拿到锁后再查一次本地缓存：可能刚才排队的同版本已落盘就绪
    if let Ok(base) = app_data_dir(&app) {
        let updates_dir = base.join("updates");
        if let Some(ready) = update_cache::inspect_ready_installer(&updates_dir, &version, 0).await {
            emit_progress(
                &app,
                PROGRESS_EVENT_UPDATE,
                "done",
                ready.size,
                ready.size,
                0,
                "安装包已就绪",
            );
            trace(&format!(
                "[update] 命中已下载就绪安装包: {}（{} 字节）",
                ready.path, ready.size
            ));
            return Ok(ready);
        }
    }

    let my_gen = DOWNLOAD_GEN.fetch_add(1, Ordering::SeqCst) + 1;
    CANCEL.store(false, Ordering::SeqCst);
    let (tx, _) = tokio::sync::broadcast::channel(4);
    if let Ok(mut slot) = active_download().lock() {
        *slot = Some(ActiveDownload {
            version: norm_ver,
            generation: my_gen,
            tx: tx.clone(),
        });
    }

    emit_progress(&app, PROGRESS_EVENT_UPDATE, "checking", 0, 0, 0, "正在解析安装包…");
    let res = download_inner(&app, &version, my_gen).await;
    if let Err(e) = &res {
        emit_progress(&app, PROGRESS_EVENT_UPDATE, "error", 0, 0, 0, e.clone());
        trace(&format!("[update] 下载失败: {e}"));
    }

    if let Ok(mut slot) = active_download().lock() {
        if slot.as_ref().map(|a| a.generation) == Some(my_gen) {
            *slot = None;
        }
    }
    let _ = tx.send(res.clone());
    res
}

pub(super) async fn download_inner(app: &AppHandle, version: &str, my_gen: u64) -> Result<DownloadResult, String> {
    // 0) 优先走官网 API → 腾讯 CNB 国内满速直链（失败或非本平台自动回落 CF 自建镜像）
    let mut asset: Option<Asset> = match resolve_asset_from_official_api(version).await {
        Ok(a) => {
            trace(&format!(
                "[update] 下载源: 官网 (CNB 国内满速) → {} {}B",
                a.file, a.size
            ));
            Some(a)
        }
        Err(e) => {
            trace(&format!("[update] 官网 CNB 直链暂不可用，回退自建镜像: {e}"));
            None
        }
    };

    // 1) 镜像解析（逐个 host 试；`/app/resolve` 免签名）
    if asset.is_none() {
        for host in mirror_hosts() {
            match resolve_asset(&host, version).await {
                Ok(a) => {
                    trace(&format!(
                        "[update] 下载源: 自建镜像 {host} → {} {}B",
                        a.file, a.size
                    ));
                    asset = Some(a);
                    break;
                }
                Err(e) => trace(&format!("[update] 镜像不可用: {e}")),
            }
        }
    }

    // 2) 解析失败 → 清单 downloadUrl 兜底（清单本身也按 腾讯 CNB → 自建镜像 → 原生 GitHub 取）
    //    兜底时必须校验平台/架构，绝不把其它平台的包静默下给用户。
    let (url, file, size) = match asset {
        Some(a) => {
            let file = ensure_platform_file_name(
                &a.file,
                version,
                target_os_slug(),
                target_arch_slug(),
            );
            (a.url, file, a.size)
        }
        None => {
            let (m, source) = fetch_manifest_ordered()
                .await
                .map_err(|e| format!("镜像解析失败且清单不可用: {e}"))?;
            let dl = m.download_url.trim().to_string();
            let os = target_os_slug();
            let arch = target_arch_slug();
            let compat = if dl.is_empty() {
                Err("清单未提供 downloadUrl".to_string())
            } else {
                check_asset_for_platform(&dl, os, arch)
            };
            match compat {
                Ok(()) => {
                    let file = url_file_name(&dl)
                        .map(|n| ensure_platform_file_name(&n, version, os, arch))
                        .unwrap_or_else(|| platform_installer_name(version, os, arch));
                    trace(&format!(
                        "[update] 下载源: {}（清单 downloadUrl）→ {dl}",
                        source.label()
                    ));
                    (dl, file, 0)
                }
                Err(e) => {
                    trace(&format!(
                        "[update] 清单 downloadUrl 不可用（{os}/{arch}）: {e}；尝试按命名规则查找本平台安装包"
                    ));
                    match resolve_platform_candidates(version, os, arch).await {
                        Some((u, sz)) => {
                            let file = url_file_name(&u)
                                .map(|n| ensure_platform_file_name(&n, version, os, arch))
                                .unwrap_or_else(|| platform_installer_name(version, os, arch));
                            trace(&format!("[update] 下载源: 本平台候选安装包 → {u}"));
                            (u, file, sz)
                        }
                        None => {
                            return Err(format!(
                                "未找到适用于当前平台（{os}/{arch}）的安装包：{e}。\
                                 请前往 {REPO_URL_PLACEHOLDER}/releases 手动下载对应平台的安装包"
                            ));
                        }
                    }
                }
            }
        }
    };

    let raw_file_name = url_file_name(&url).unwrap_or_else(|| file.clone());
    let file = sanitize_file_name(&file)?;
    let dir = app_data_dir(app)?.join("updates");
    tokio::fs::create_dir_all(&dir)
        .await
        .map_err(|e| format!("创建下载目录失败: {e}"))?;
    let part_name = format!("{file}.part");
    let part = dir.join(&part_name);
    let final_path = dir.join(&file);

    // 2.5) 若已存在完整校验通过的同版本缓存包且大小吻合，直接清理多余旧包并秒返
    if let Some(ready) = update_cache::inspect_ready_installer(&dir, version, size).await {
        let _ = update_cache::prune_updates_dir(&dir, &[update_cache::READY_META_FILE, &file]).await;
        emit_progress(
            app,
            PROGRESS_EVENT_UPDATE,
            "done",
            ready.size,
            ready.size,
            0,
            "安装包已就绪",
        );
        trace(&format!(
            "[update] 复用已就绪安装包: {}（{} 字节）",
            ready.path, ready.size
        ));
        return Ok(ready);
    }

    // 2.6) 开始下载新版前自动清理旧版本安装包、旧断点与旧元数据（只保留当前目标与当前 .part）
    let removed_old = update_cache::cleanup_before_download(&dir, &file, &part_name).await;
    if removed_old > 0 {
        trace(&format!(
            "[update] 下载新版 {version} 前自动清理旧安装包/残留 {removed_old} 个"
        ));
    }

    if is_download_cancelled(my_gen) {
        return Err("已取消（断点已保留，可重试续传）".into());
    }

    // 3) 断点续传判定
    let existing = tokio::fs::metadata(&part).await.ok().map(|m| m.len());
    let mut start = match resume_action(existing, size) {
        ResumeAction::Complete => {
            let _ = tokio::fs::remove_file(&final_path).await;
            tokio::fs::rename(&part, &final_path)
                .await
                .map_err(|e| format!("保存安装包失败: {e}"))?;
            let _ = update_cache::mark_installer_ready(&dir, version, &file, size).await;
            emit_progress(
                app,
                PROGRESS_EVENT_UPDATE,
                "done",
                size,
                size,
                0,
                "安装包已就绪",
            );
            return Ok(DownloadResult {
                path: final_path.to_string_lossy().to_string(),
                size,
            });
        }
        ResumeAction::Append(n) => n,
        ResumeAction::Restart => {
            let _ = tokio::fs::remove_file(&part).await;
            0
        }
    };

    // 3.5) 并发测速直连与自建镜像，自动选择最快下载源
    let source_candidates = expand_download_source_candidates(&url, version, &raw_file_name);
    if source_candidates.len() > 1 {
        emit_progress(
            app,
            PROGRESS_EVENT_UPDATE,
            "downloading",
            start,
            size,
            0,
            "正在测速选择最快下载源…",
        );
    }
    let ordered_sources = select_fastest_download_sources(source_candidates).await;
    if is_download_cancelled(my_gen) {
        return Err("已取消（断点已保留，可重试续传）".into());
    }

    // 4) 发起请求（按测速结果从快到慢依次尝试，带 Range 续传）
    let mut selected_resp: Option<reqwest::Response> = None;
    let mut selected_label = String::new();
    let mut last_conn_err: Option<String> = None;
    for (label, cand_url, latency_ms) in ordered_sources {
        if is_download_cancelled(my_gen) {
            return Err("已取消（断点已保留，可重试续传）".into());
        }
        let mut req = client().get(&cand_url);
        if start > 0 {
            req = req.header("Range", format!("bytes={start}-"));
        }
        match req.send().await {
            Ok(r)
                if r.status() == reqwest::StatusCode::PARTIAL_CONTENT
                    || r.status() == reqwest::StatusCode::OK =>
            {
                let ct = r
                    .headers()
                    .get(reqwest::header::CONTENT_TYPE)
                    .and_then(|v| v.to_str().ok())
                    .unwrap_or("")
                    .to_ascii_lowercase();
                if ct.contains("text/html") {
                    trace(&format!("[update] 下载源「{label}」返回异常 HTML 内容，切换下一线路"));
                    last_conn_err = Some(format!("下载源「{label}」返回了异常网页内容"));
                    continue;
                }
                selected_label = match latency_ms {
                    Some(ms) => format!("{label} ({ms}ms)"),
                    None => label,
                };
                selected_resp = Some(r);
                break;
            }
            Ok(r) => {
                let st = r.status();
                trace(&format!("[update] 下载源「{label}」响应 HTTP {st}，尝试下一线路"));
                last_conn_err = Some(format!("下载失败: HTTP {st}"));
            }
            Err(e) => {
                trace(&format!("[update] 下载源「{label}」连接失败（{e}），尝试下一线路"));
                last_conn_err = Some(format!("下载请求失败: {e}"));
            }
        }
    }

    let mut resp = match selected_resp {
        Some(r) => r,
        None => return Err(last_conn_err.unwrap_or_else(|| "所有下载线路均不可用".into())),
    };

    emit_progress(
        app,
        PROGRESS_EVENT_UPDATE,
        "downloading",
        start,
        size,
        0,
        if start > 0 {
            format!("使用 {selected_label} 续传（已下 {start} 字节）")
        } else {
            format!("使用 {selected_label} 下载中…")
        },
    );

    let status = resp.status();
    let mut append = false;
    if status == reqwest::StatusCode::PARTIAL_CONTENT {
        append = start > 0;
        if !append {
            start = 0;
        }
    } else if status == reqwest::StatusCode::OK {
        // 服务端不支持续传 → 从头写
        if start > 0 {
            let _ = tokio::fs::remove_file(&part).await;
            start = 0;
        }
    }

    let total = if size > 0 {
        size
    } else {
        start + resp.content_length().unwrap_or(0)
    };

    let mut f = if append {
        tokio::fs::OpenOptions::new()
            .create(true)
            .append(true)
            .open(&part)
            .await
    } else {
        tokio::fs::OpenOptions::new()
            .create(true)
            .write(true)
            .truncate(true)
            .open(&part)
            .await
    }
    .map_err(|e| format!("打开临时文件失败: {e}"))?;

    let mut loaded = start;
    let mut last_emit = tokio::time::Instant::now();
    let mut last_loaded = start;
    loop {
        if is_download_cancelled(my_gen) {
            let _ = f.flush().await;
            return Err("已取消（断点已保留，可重试续传）".into());
        }
        let chunk = match resp.chunk().await {
            Ok(Some(c)) => c,
            Ok(None) => break,
            Err(e) => {
                let _ = f.flush().await;
                return Err(format!("下载中断（断点已保留）: {e}"));
            }
        };
        if chunk.is_empty() {
            continue;
        }
        f.write_all(&chunk)
            .await
            .map_err(|e| format!("写入安装包失败: {e}"))?;
        loaded += chunk.len() as u64;
        if last_emit.elapsed() >= std::time::Duration::from_millis(150) {
            let speed = speed_bps(loaded - last_loaded, last_emit.elapsed());
            emit_progress(
                app,
                PROGRESS_EVENT_UPDATE,
                "downloading",
                loaded,
                total,
                speed,
                "下载中…",
            );
            last_emit = tokio::time::Instant::now();
            last_loaded = loaded;
        }
    }
    f.flush()
        .await
        .map_err(|e| format!("刷新安装包失败: {e}"))?;
    drop(f);

    // 5) 长度校验
    let got = tokio::fs::metadata(&part)
        .await
        .map_err(|e| format!("读取临时文件失败: {e}"))?
        .len();
    if size > 0 && got != size {
        return Err(format!(
            "下载不完整（{got}/{size} 字节），已保留断点，可重试续传"
        ));
    }

    // 6) 原子收尾 + 登记 ready.json + 清理其它旧安装包
    let _ = tokio::fs::remove_file(&final_path).await;
    tokio::fs::rename(&part, &final_path)
        .await
        .map_err(|e| format!("保存安装包失败: {e}"))?;
    if let Ok(removed) = update_cache::mark_installer_ready(&dir, version, &file, got).await {
        if removed > 0 {
            trace(&format!("[update] 下载完成后清理冗余旧文件 {removed} 个"));
        }
    }

    emit_progress(
        app,
        PROGRESS_EVENT_UPDATE,
        "done",
        got,
        got,
        0,
        "安装包已就绪",
    );
    trace(&format!(
        "[update] 安装包已就绪: {}（{got} 字节）",
        final_path.display()
    ));
    Ok(DownloadResult {
        path: final_path.to_string_lossy().to_string(),
        size: got,
    })
}

// ───────────────────────── 命令：安装 ─────────────────────────

#[tauri::command]
pub async fn update_install(app: AppHandle, path: String) -> Result<(), String> {
    if crate::store_edition::IS_STORE_EDITION {
        return Err("商店版已禁用应用内自更新安装，请通过 Microsoft Store 获取更新。".into());
    }
    let p = PathBuf::from(&path);
    if !p.is_file() {
        return Err(format!("安装包不存在: {path}"));
    }

    // 安装前清掉补丁覆盖层：否则旧补丁会影子覆盖新安装包的前端资源
    clear_web_overlay(&app).await;

    // 尽量停掉子进程（失败不阻塞安装）
    stop_children(&app).await;

    #[cfg(target_os = "windows")]
    {
        std::process::Command::new(&p)
            .spawn()
            .map_err(|e| format!("启动安装器失败: {e}"))?;
    }
    #[cfg(target_os = "macos")]
    {
        std::process::Command::new("open")
            .arg(&p)
            .spawn()
            .map_err(|e| format!("打开安装包失败: {e}"))?;
    }
    #[cfg(all(not(target_os = "windows"), not(target_os = "macos")))]
    {
        std::process::Command::new(&p)
            .spawn()
            .map_err(|e| format!("启动安装器失败: {e}"))?;
    }

    trace(&format!("[update] 已拉起安装器: {path}，应用即将退出"));
    // 给安装器一点启动时间再退出
    tokio::time::sleep(std::time::Duration::from_millis(300)).await;
    app.exit(0);
    Ok(())
}

pub(super) async fn stop_children(app: &AppHandle) {
    use crate::AppState;
    let st = app.state::<AppState>();
    if let Ok(mut slot) = st.mpv.try_lock() {
        if let Some(m) = slot.as_ref() {
            let _ = m.shutdown().await;
        }
        *slot = None;
    }
    if let Ok(mut pc) = st.proxy_child.try_lock() {
        if let Some(c) = pc.as_mut() {
            let _ = c.kill();
        }
        *pc = None;
    }
    if let Ok(mut dc) = st.danmaku_child.try_lock() {
        if let Some(c) = dc.as_mut() {
            let _ = c.kill();
        }
        *dc = None;
    }
}

