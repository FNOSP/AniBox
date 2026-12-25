//! 前端资源热补丁覆盖层：目录指针、自定义协议 fntvweb、补丁检查/应用与回滚命令。

use super::source::{fetch_manifest, fetch_patch, fetch_patch_with_progress};
use crate::update_cache;
use std::sync::atomic::Ordering;
use super::version::*;
use crate::libmpv::trace;
use std::path::PathBuf;
use tauri::http::{Request, Response};
use tauri::{AppHandle, Manager};

// ───────────────────────── 目录 / 指针 ─────────────────────────

pub(super) fn app_data_dir(app: &AppHandle) -> Result<PathBuf, String> {
    app.path()
        .app_data_dir()
        .map_err(|e| format!("无法解析数据目录: {e}"))
}

pub(super) fn web_root(app: &AppHandle) -> Result<PathBuf, String> {
    Ok(app_data_dir(app)?.join("web"))
}

pub(super) fn active_path(app: &AppHandle) -> Result<PathBuf, String> {
    Ok(web_root(app)?.join("active.json"))
}

pub(super) fn read_active_blocking(app: &AppHandle) -> ActivePointer {
    let Ok(p) = active_path(app) else {
        return ActivePointer::default();
    };
    let Ok(bytes) = std::fs::read(&p) else {
        return ActivePointer::default();
    };
    serde_json::from_slice(&bytes).unwrap_or_default()
}

pub(super) async fn read_active(app: &AppHandle) -> ActivePointer {
    let Ok(p) = active_path(app) else {
        return ActivePointer::default();
    };
    let Ok(bytes) = tokio::fs::read(&p).await else {
        return ActivePointer::default();
    };
    serde_json::from_slice(&bytes).unwrap_or_default()
}

pub(super) async fn write_active(app: &AppHandle, ptr: &ActivePointer) -> Result<(), String> {
    let p = active_path(app)?;
    if let Some(parent) = p.parent() {
        tokio::fs::create_dir_all(parent)
            .await
            .map_err(|e| format!("创建补丁目录失败: {e}"))?;
    }
    let s = serde_json::to_string_pretty(ptr).map_err(|e| e.to_string())?;
    let tmp = p.with_extension("json.tmp");
    tokio::fs::write(&tmp, s)
        .await
        .map_err(|e| format!("写补丁指针失败: {e}"))?;
    tokio::fs::rename(&tmp, &p)
        .await
        .map_err(|e| format!("替换补丁指针失败: {e}"))
}

/// 启动时载入覆盖层指针；release 且存在补丁时切到自定义协议。
pub fn init(app: &AppHandle) {
    // Microsoft Store 商店版（政策 10.2.5）：严禁从商店外加载热更新前端资源，直接早退。
    if crate::store_edition::IS_STORE_EDITION {
        trace("[update] 商店版已禁用前端热补丁覆盖层");
        return;
    }
    if let Some(win) = app.get_webview_window("main") {
        if let Ok(u) = win.url() {
            *original_window_url().write().unwrap() = Some(u.to_string());
        }
    }
    let ptr = read_active_blocking(app);
    let active = ptr.version.as_deref().and_then(|v| {
        let dir_name = version_dir_name(v);
        let root = app_data_dir(app).ok()?.join("web").join(&dir_name);
        if root.is_dir() {
            Some(dir_name)
        } else {
            None
        }
    });
    if let Some(v) = &active {
        trace(&format!("[update] 已应用前端补丁覆盖层: web/{v}"));
    }
    *web_active().write().unwrap() = active.clone();

    // 启动自检清理 updates/ 目录：已升级完成（<= 当前版本）的旧安装包自动清理；
    // 若存在更高版本且校验完整的未安装包则保留，清掉其余残留。
    let cleanup_app = app.clone();
    let current_ver = app.package_info().version.to_string();
    tauri::async_runtime::spawn(async move {
        if let Ok(base) = app_data_dir(&cleanup_app) {
            let updates_dir = base.join("updates");
            let removed = update_cache::reconcile_on_startup(&updates_dir, &current_ver).await;
            if removed > 0 {
                trace(&format!(
                    "[update] 启动自动清理过期安装包 {removed} 个（当前版本 {current_ver}）"
                ));
            }
        }
    });

    #[cfg(not(debug_assertions))]
    if active.is_some() {
        // 延迟一点点，避开 WebView 首次加载与 navigate 的竞态（窗口此时仍是隐藏的）
        let h = app.clone();
        tauri::async_runtime::spawn(async move {
            tokio::time::sleep(std::time::Duration::from_millis(50)).await;
            if let Some(win) = h.get_webview_window("main") {
                match win.navigate(web_entry_url()) {
                    Ok(_) => trace("[update] 已切换到 fntvweb 覆盖层协议"),
                    Err(e) => trace(&format!("[update] 切换覆盖层协议失败（回退内置资源）: {e}")),
                }
            }
        });
    }
}

// ───────────────────────── 自定义协议：前端资源 ─────────────────────────

#[allow(dead_code)]
pub(super) fn web_entry_url() -> tauri::Url {
    #[cfg(target_os = "windows")]
    {
        tauri::Url::parse("http://fntvweb.localhost/index.html").expect("fntvweb url")
    }
    #[cfg(not(target_os = "windows"))]
    {
        tauri::Url::parse("fntvweb://localhost/index.html").expect("fntvweb url")
    }
}

pub(super) fn mime_for(path: &str) -> String {
    let ext = path
        .rsplit('.')
        .next()
        .unwrap_or("")
        .to_ascii_lowercase();
    let m = match ext.as_str() {
        "html" | "htm" => "text/html; charset=utf-8",
        "js" | "mjs" => "text/javascript; charset=utf-8",
        "css" => "text/css; charset=utf-8",
        "json" | "map" => "application/json",
        "svg" => "image/svg+xml",
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "gif" => "image/gif",
        "webp" => "image/webp",
        "ico" => "image/x-icon",
        "woff" => "font/woff",
        "woff2" => "font/woff2",
        "ttf" => "font/ttf",
        "otf" => "font/otf",
        "wasm" => "application/wasm",
        "txt" => "text/plain; charset=utf-8",
        _ => "application/octet-stream",
    };
    m.to_string()
}

pub(super) fn bytes_response(bytes: Vec<u8>, mime: &str) -> Response<Vec<u8>> {
    Response::builder()
        .status(200)
        .header("Content-Type", mime)
        .header("Access-Control-Allow-Origin", "*")
        .header("Cache-Control", "no-cache")
        .body(bytes)
        .unwrap_or_else(|_| plain(500, "response build failed"))
}

pub(super) fn plain(status: u16, msg: &str) -> Response<Vec<u8>> {
    Response::builder()
        .status(status)
        .header("Content-Type", "text/plain; charset=utf-8")
        .body(msg.as_bytes().to_vec())
        .unwrap_or_else(|_| Response::new(Vec::new()))
}

pub(super) async fn read_overlay(app: &AppHandle, rel: &str) -> Option<Vec<u8>> {
    let version = web_active().read().ok()?.clone()?;
    let root = web_root(app).ok()?.join(version);
    let file = root.join(rel);
    // 二次防护：确保解析后的路径仍在覆盖目录内
    let canon_root = tokio::fs::canonicalize(&root).await.ok()?;
    let canon_file = tokio::fs::canonicalize(&file).await.ok()?;
    if !canon_file.starts_with(&canon_root) {
        return None;
    }
    tokio::fs::read(canon_file).await.ok()
}

/// 自定义协议处理：覆盖层优先 → 内置资源 → SPA 兜底。
pub async fn handle_web_asset(app: AppHandle, request: Request<Vec<u8>>) -> Response<Vec<u8>> {
    let raw_path = request.uri().path();
    let decoded = urlencoding::decode(raw_path)
        .map(|c| c.into_owned())
        .unwrap_or_else(|_| raw_path.to_string());
    let trimmed = decoded.trim_start_matches('/');
    let rel = if trimmed.is_empty() {
        "index.html".to_string()
    } else {
        match sanitize_rel_path(trimmed) {
            Ok(p) => p,
            Err(_) => return plain(400, "bad path"),
        }
    };

    // 1) 补丁覆盖层
    if let Some(bytes) = read_overlay(&app, &rel).await {
        return bytes_response(bytes, &mime_for(&rel));
    }

    // 2) 内嵌前端资源
    if let Some(asset) = app.asset_resolver().get(rel.clone()) {
        return bytes_response(asset.bytes, &asset.mime_type);
    }

    // 3) SPA 兜底：无扩展名的路由一律回 index.html
    let last = rel.rsplit('/').next().unwrap_or("");
    if !last.contains('.') {
        if let Some(bytes) = read_overlay(&app, "index.html").await {
            return bytes_response(bytes, &mime_for("index.html"));
        }
        if let Some(asset) = app.asset_resolver().get("index.html".to_string()) {
            return bytes_response(asset.bytes, &asset.mime_type);
        }
    }

    plain(404, "not found")
}


pub(super) async fn clear_web_overlay(app: &AppHandle) {
    if let Ok(root) = web_root(app) {
        let _ = tokio::fs::remove_dir_all(&root).await;
    }
    *web_active().write().unwrap() = None;
}

// ───────────────────────── 命令：热补丁 ─────────────────────────

#[tauri::command]
pub async fn patch_check(app: AppHandle) -> Result<PatchCheck, String> {
    if crate::store_edition::IS_STORE_EDITION {
        return Ok(PatchCheck {
            has_patch: false,
            version: String::new(),
            notes: String::new(),
        });
    }
    let current = app.package_info().version.to_string();
    let m = fetch_manifest().await?;
    let patch_url = m.patch_url.trim().to_string();
    if patch_url.is_empty() {
        return Ok(PatchCheck {
            has_patch: false,
            version: String::new(),
            notes: String::new(),
        });
    }
    let patch = match fetch_patch(&patch_url).await {
        Ok(p) => p,
        Err(e) => {
            trace(&format!("[patch] 检查失败（视为无补丁）: {e}"));
            return Ok(PatchCheck {
                has_patch: false,
                version: String::new(),
                notes: String::new(),
            });
        }
    };
    let applicable = patch_applicable(&current, &patch);
    Ok(PatchCheck {
        has_patch: applicable,
        version: normalize_display_version(&patch.version),
        notes: m.notes,
    })
}

#[tauri::command]
pub async fn patch_apply(app: AppHandle, version: String) -> Result<PatchApplyResult, String> {
    if crate::store_edition::IS_STORE_EDITION {
        return Err("商店版已禁用前端热补丁，请通过 Microsoft Store 获取更新。".into());
    }
    CANCEL.store(false, Ordering::SeqCst);
    let res = patch_apply_inner(&app, &version).await;
    match &res {
        Ok(_) => {}
        Err(e) => {
            emit_progress(&app, PROGRESS_EVENT_PATCH, "error", 0, 0, 0, e.clone());
            trace(&format!("[patch] 应用失败: {e}"));
        }
    }
    res
}

pub(super) async fn patch_apply_inner(app: &AppHandle, version: &str) -> Result<PatchApplyResult, String> {
    emit_progress(
        app,
        PROGRESS_EVENT_PATCH,
        "checking",
        0,
        0,
        0,
        "正在获取补丁清单…",
    );

    let current = app.package_info().version.to_string();
    let m = fetch_manifest().await?;
    let patch_url = m.patch_url.trim().to_string();
    if patch_url.is_empty() {
        return Err("更新清单未提供 patchUrl".into());
    }

    let patch = fetch_patch_with_progress(Some(app), &patch_url).await?;

    let want = normalize_display_version(version);
    let got = normalize_display_version(&patch.version);
    if !want.is_empty() && want != got {
        return Err(format!("补丁版本不匹配（请求 {want}，清单 {got}）"));
    }
    if !patch_applicable(&current, &patch) {
        return Err(format!(
            "补丁不适用于当前版本 {current}（补丁 {}，最低 {})",
            patch.version, patch.min_app_version
        ));
    }

    emit_progress(
        app,
        PROGRESS_EVENT_PATCH,
        "applying",
        0,
        patch.files.len() as u64,
        0,
        "正在写入补丁文件…",
    );

    let root = web_root(app)?;
    let ver_dir = version_dir_name(&got);
    let staging = root.join(format!(".staging-{ver_dir}-{}", std::process::id()));
    if staging.exists() {
        let _ = tokio::fs::remove_dir_all(&staging).await;
    }
    tokio::fs::create_dir_all(&staging)
        .await
        .map_err(|e| format!("创建补丁暂存目录失败: {e}"))?;

    // 写入 + 校验（任一步失败：清暂存，原覆盖层保持不变）
    let apply_res = write_patch_files(&staging, &patch).await;
    if let Err(e) = apply_res {
        let _ = tokio::fs::remove_dir_all(&staging).await;
        return Err(e);
    }

    // 原子切换：旧版本目录删掉，暂存目录 rename 成正式目录
    let final_dir = root.join(&ver_dir);
    if final_dir.exists() {
        let _ = tokio::fs::remove_dir_all(&final_dir).await;
    }
    tokio::fs::rename(&staging, &final_dir)
        .await
        .map_err(|e| format!("启用补丁目录失败: {e}"))?;

    // 记录指针（previous 用于回滚）
    let prev = read_active(app).await;
    let previous = prev
        .version
        .as_deref()
        .map(version_dir_name)
        .filter(|v| v != &ver_dir && root.join(v).is_dir());
    write_active(
        app,
        &ActivePointer {
            version: Some(ver_dir.clone()),
            previous,
        },
    )
    .await?;
    *web_active().write().unwrap() = Some(ver_dir.clone());

    emit_progress(
        app,
        PROGRESS_EVENT_PATCH,
        "done",
        patch.files.len() as u64,
        patch.files.len() as u64,
        0,
        "补丁已应用",
    );
    trace(&format!(
        "[patch] 已应用补丁 {got}（{} 个文件）",
        patch.files.len()
    ));

    reload_or_navigate(app);
    Ok(PatchApplyResult { applied: true })
}

pub(super) async fn write_patch_files(staging: &std::path::Path, patch: &PatchManifest) -> Result<(), String> {
    for f in patch.files.iter() {
        if CANCEL.load(Ordering::SeqCst) {
            return Err("已取消".into());
        }
        let rel = sanitize_rel_path(&f.target)?;
        let bytes = decode_b64(&f.b64)?;
        if bytes.len() > MAX_PATCH_FILE_BYTES {
            return Err(format!("补丁文件过大: {rel}"));
        }
        if f.sha256.trim().is_empty() {
            return Err(format!("补丁文件缺少 sha256，拒绝应用: {rel}"));
        }
        let actual = sha256_hex(&bytes);
        if !actual.eq_ignore_ascii_case(f.sha256.trim()) {
            return Err(format!(
                "sha256 校验失败: {rel}（期望 {}，实际 {actual}）",
                f.sha256.trim()
            ));
        }
        let out = staging.join(&rel);
        if let Some(parent) = out.parent() {
            tokio::fs::create_dir_all(parent)
                .await
                .map_err(|e| format!("创建补丁子目录失败: {e}"))?;
        }
        tokio::fs::write(&out, &bytes)
            .await
            .map_err(|e| format!("写入补丁文件失败 {rel}: {e}"))?;
    }
    Ok(())
}

#[tauri::command]
pub async fn patch_rollback(app: AppHandle) -> Result<(), String> {
    if crate::store_edition::IS_STORE_EDITION {
        return Err("商店版未启用前端热补丁。".into());
    }
    let ptr = read_active(&app).await;
    let root = web_root(&app)?;

    if let Some(prev) = ptr.previous.as_deref().map(version_dir_name) {
        if root.join(&prev).is_dir() {
            write_active(
                &app,
                &ActivePointer {
                    version: Some(prev.clone()),
                    previous: None,
                },
            )
            .await?;
            *web_active().write().unwrap() = Some(prev.clone());
            trace(&format!("[patch] 已回滚到上一版补丁覆盖层: {prev}"));
            reload_or_navigate(&app);
            return Ok(());
        }
    }

    // 没有上一版 → 完全回退到内嵌前端
    let _ = tokio::fs::remove_file(active_path(&app)?).await;
    *web_active().write().unwrap() = None;
    trace("[patch] 已回滚到内嵌前端资源");

    #[cfg(not(debug_assertions))]
    if let Some(win) = app.get_webview_window("main") {
        let current_is_overlay = win
            .url()
            .map(|u| u.scheme() == WEB_SCHEME)
            .unwrap_or(false);
        if current_is_overlay {
            let target = original_window_url()
                .read()
                .ok()
                .and_then(|u| u.clone())
                .and_then(|u| tauri::Url::parse(&u).ok());
            if let Some(t) = target {
                let _ = win.navigate(t);
            }
        } else {
            let _ = win.reload();
        }
    }
    #[cfg(debug_assertions)]
    if let Some(win) = app.get_webview_window("main") {
        let _ = win.reload();
    }
    Ok(())
}

pub(super) fn reload_or_navigate(app: &AppHandle) {
    let Some(win) = app.get_webview_window("main") else {
        return;
    };
    #[cfg(debug_assertions)]
    {
        // dev 下前端由 Vite 提供，覆盖层不生效；仅刷新
        trace("[patch] dev 模式：补丁已落盘，但覆盖层只在 release 生效");
        let _ = win.reload();
    }
    #[cfg(not(debug_assertions))]
    {
        let on_overlay = win
            .url()
            .map(|u| u.scheme() == WEB_SCHEME)
            .unwrap_or(false);
        if on_overlay {
            let _ = win.reload();
        } else if let Err(e) = win.navigate(web_entry_url()) {
            trace(&format!("[patch] 切换覆盖层协议失败: {e}"));
        }
    }
}

