//! 多云盘文件浏览、阿里 token 续期、播放直链/转码解析与续签、起播及重命名命令。

use super::core::*;
use serde_json::{json, Value};
use tauri::{AppHandle, Emitter};

// ───────────────────────── 文件浏览 ─────────────────────────

/// 统一列目录。cursor 语义各厂商不同（页号 / marker / offset），对前端透明：
/// 返回 nextCursor 为空串 = 没有更多。navId = 进入下一层的键（百度=目录路径）。
#[tauri::command]
pub async fn cloud_list(
    app: AppHandle,
    provider: String,
    fid: Option<String>,
    cursor: Option<String>,
) -> Result<Value, String> {
    let fid = fid.filter(|s| !s.is_empty()).unwrap_or_default();
    let cursor = cursor.filter(|s| !s.is_empty()).unwrap_or_default();
    match provider.as_str() {
        // 115：委托自家模块（cursor = offset）
        "115" => {
            let offset: u32 = cursor.parse().unwrap_or(0);
            let r = crate::cloud115::cloud115_list(app, Some(fid.clone()), Some(offset)).await?;
            let has_more = r.get("hasMore").and_then(|x| x.as_bool()).unwrap_or(false);
            let next_cursor = if has_more { (offset + 100).to_string() } else { String::new() };
            return Ok(json!({
                "items": r.get("items").cloned().unwrap_or(json!([])),
                "nextCursor": next_cursor,
                "count": r.get("count").cloned().unwrap_or(json!(0)),
            }));
        }
        // 夸克：file/sort（cursor = 页号，_page 从 1 起）
        "quark" => {
            let cred = require_cred("quark", &["cookies"])?;
            let cookies = cred.get("cookies").and_then(|x| x.as_str()).unwrap_or("");
            let page: u32 = if cursor.is_empty() { 1 } else { cursor.parse().unwrap_or(1) };
            // [lc-2592] **根目录必须传 pdir_fid=0，不能传空串**。
            // 实测（2026-12-01，真实账号）：
            //   pdir_fid=0  → 1 项（「来自：分享」）= 网页版根目录
            //   pdir_fid=空 → 76 项（14 文件夹 + 62 文件，全盘所有层级被摊平）
            // 传空串时夸克不当作「根」，而是返回不带父目录过滤的全集 ——
            // 这就是用户看到的「文件夹和文件全被展开」
            // （`我把里面的文件夹和文件全展开干嘛，这些东西都是在文件夹里要一层层打开才显示的`）。
            let pdir = if fid.trim().is_empty() { "0" } else { fid.trim() };
            let url = format!(
                "https://drive-pc.quark.cn/1/clouddrive/file/sort?pr=ucpro&fr=pc&pdir_fid={}&_page={page}&_size=100&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type%3Aasc%2Cfile_name%3Aasc",
                urlencoding::encode(pdir)
            );
            let v = get_json(
                &url,
                &[
                    ("Cookie".into(), cookies.to_string()),
                    ("Referer".into(), "https://pan.quark.cn/".into()),
                ],
            )
            .await?;
            if v.pointer("/status").and_then(|x| x.as_i64()) != Some(200) && v.get("data").is_none() {
                return Err(format!("夸克列目录被拒: {v}"));
            }
            let list = v
                .pointer("/data/list")
                .and_then(|x| x.as_array())
                .cloned()
                .unwrap_or_default();
            let next_marker = g_str(&v, &["/data/data/next_marker", "/data/list/data/next_marker"], &["next_marker"]);
            let next_cursor = if next_marker.is_empty() && list.len() >= 100 {
                (page + 1).to_string()
            } else {
                String::new()
            };
            Ok(json!({ "items": quark_items(&list), "nextCursor": next_cursor }))
        }
        // 百度：**两条通道**（[lc-2616] 开放平台 OAuth 账号 / 老网页 Cookie 账号）
        "baidu" => {
            let cred = load_provider_auth("baidu").ok_or("未登录百度网盘（请先登录）")?;
            let page: u32 = if cursor.is_empty() { 1 } else { cursor.parse().unwrap_or(1) };
            // ① 开放平台通道：`oauth_access_token` → `xpan/file`（dir 参数 = 绝对路径）
            if let Some(tok) = cred
                .get("oauth_access_token")
                .and_then(|x| x.as_str())
                .filter(|s| !s.is_empty())
            {
                /* [lc-2616] 开放平台按**路径**寻址（`dir=`），所以：
                   · 下钻可能收到「父层给的路径」（以 `/` 开头）→ 直接用；
                   · 也可能收到 fs_id（老索引里的 fid）→ 无法反查路径，明确报错而不是静默列空表。
                   为了让下钻永远传路径，下面输出时把 `fileId` 也设成路径（与网页版区分：
                   网页版 fileId 是纯数字 fs_id）。取流链路另有 `fsId` 字段兜底。 */
                let dir_owned;
                let dir = if fid.is_empty() {
                    "/"
                } else if fid.starts_with('/') {
                    fid.as_str()
                } else {
                    // 拿 fs_id 来当 dir 是无效的：xpan 会回 errno=2（目录不存在）
                    return Err(
                        "百度目录标识无效（该条目来自旧索引，请刷新媒体库后重试）".into(),
                    );
                };
                dir_owned = dir.to_string();
                let url = format!(
                    "https://pan.baidu.com/rest/2.0/xpan/file?method=list&access_token={}&dir={}&start={}&limit=100&order=name&web=1",
                    urlencoding::encode(tok),
                    urlencoding::encode(&dir_owned),
                    (page.saturating_sub(1)) * 100
                );
                let v = get_json(
                    &url,
                    &[
                        ("User-Agent".into(), "pan.baidu.com".into()),
                        ("Referer".into(), "https://pan.baidu.com/".into()),
                    ],
                )
                .await?;
                let errno = v.get("errno").and_then(|x| x.as_i64()).unwrap_or(-1);
                if errno == -6 || errno == 111 {
                    return Err("百度授权已过期，请重新登录".into());
                }
                if errno != 0 {
                    let msg = v.get("errmsg").and_then(|x| x.as_str()).unwrap_or("未知错误");
                    return Err(format!("百度列目录失败 errno={errno}（{msg}）"));
                }
                let list = v.get("list").and_then(|x| x.as_array()).cloned().unwrap_or_default();
                /* xpan 条目与网页版同形，复用 `baidu_items`（fs_id→fileId、path→navId）。
                   开放平台下钻要路径：把它同时写进 fileId，并把 fs_id 另存 `fsId`
                   供取流链路使用。 */
                let mut out = baidu_items(&list);
                for (row, it) in out.iter_mut().zip(list.iter()) {
                    let path = g_str(it, &["/path"], &["path"]);
                    let fs_id = g_str(it, &["/fs_id"], &["fs_id"]);
                    if !fs_id.is_empty() {
                        row["fsId"] = json!(fs_id);
                    }
                    if !path.is_empty() {
                        row["fileId"] = json!(path.clone());
                        row["navId"] = json!(path);
                    }
                }
                let next_cursor = if list.len() >= 100 { (page + 1).to_string() } else { String::new() };
                return Ok(json!({ "items": out, "nextCursor": next_cursor }));
            }
            // ② 老网页 Cookie 通道（保持原样，只把凭据获取换成不 panic 的读法）
            let cookies = cred.get("cookies").and_then(|x| x.as_str()).unwrap_or("");
            if cookies.is_empty() {
                return Err("未登录百度网盘（请先登录）".into());
            }
            let dir = if fid.is_empty() { "/" } else { fid.as_str() };
            /* [lc-2623] **必须走 xpan，不能用老的 `pan.baidu.com/api/list`。**
               实测（2026-12-02，用用户真实 Cookie）：
                 · `/api/list?…&dir=/`       → `{"errno":2}`（用户报的「列目录失败 errno=2」）
                 · `/api/gettemplatevariable` 取 bdstoken → `{"errno":-6}`
                 · `/rest/2.0/xpan/file?method=list` → `errno:0` + 真实文件列表 ✅
               根因不是缺 bdstoken，而是**这个 Cookie 不是完整浏览器登录态**：
               用户手工粘贴的 Cookie 通常只有 `BDUSS` + `BAIDUID`，
               没有 `STOKEN` / `PTOKEN` / `SAPTOKEN` —— 而老网页端 `/api/list`
               需要完整会话。xpan 只要 BDUSS 就够，且它本来就是我们取流用的通道
               （`filemetas`），列表和取流用同一套凭据语义，更不容易错。
               `app_id=250528` 是「百度网盘」这个第三方应用的固定编号，xpan 也认。 */
            let url = format!(
                "https://pan.baidu.com/rest/2.0/xpan/file?method=list&dir={}&start={}&limit=100&order=name&web=1&app_id=250528",
                urlencoding::encode(dir),
                (page.saturating_sub(1)) * 100
            );
            let v = get_json(
                &url,
                &[
                    ("Cookie".into(), cookies.to_string()),
                    ("User-Agent".into(), "pan.baidu.com".into()),
                    ("Referer".into(), "https://pan.baidu.com/".into()),
                ],
            )
            .await?;
            let errno = v.get("errno").and_then(|x| x.as_i64()).unwrap_or(-1);
            if errno == -6 || errno == 111 {
                return Err("百度登录已过期，请重新登录".into());
            }
            if errno == 2 {
                /* [lc-2623] errno=2 = 目录不存在。常见于下钻时传了旧的 fs_id 当路径
                   （Cookie 通道的 fileId 是 fs_id，不是路径），或用户删了那个目录。 */
                return Err(format!(
                    "百度目录不存在（errno=2，dir={dir}）。若刚从旧索引下钻，请刷新媒体库后重试"
                ));
            }
            if errno != 0 {
                let msg = v.get("errmsg").and_then(|x| x.as_str()).unwrap_or("");
                return Err(format!("百度列目录失败 errno={errno}（{msg}）"));
            }
            let list = v.get("list").and_then(|x| x.as_array()).cloned().unwrap_or_default();
            let next_cursor = if list.len() >= 100 { (page + 1).to_string() } else { String::new() };
            /* xpan 条目里 `isdir` 是数字、`path` 是绝对路径。`baidu_items` 已按网页版
               字段做过兼容，这里补两点：把 path 写进 fileId（Cookie 通道下钻也用路径，
               xpan 的 dir= 需要路径而不是 fs_id），并把 fs_id 另存供取流用。 */
            let mut out = baidu_items(&list);
            for (row, it) in out.iter_mut().zip(list.iter()) {
                let path = g_str(it, &["/path"], &["path"]);
                let fs_id = g_str(it, &["/fs_id"], &["fs_id"]);
                if !fs_id.is_empty() {
                    row["fsId"] = json!(fs_id);
                }
                if !path.is_empty() {
                    row["fileId"] = json!(path.clone());
                    row["navId"] = json!(path);
                }
            }
            Ok(json!({ "items": out, "nextCursor": next_cursor }))
        }
        // 阿里：openFile/list（cursor = next_marker）
        "aliyun" => {
            let cred = require_cred("aliyun", &["access_token", "drive_id"])?;
            let token = cred.get("access_token").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let drive_id = cred.get("drive_id").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let parent = if fid.is_empty() { "root".to_string() } else { fid.clone() };
            let body = json!({
                "drive_id": drive_id,
                "parent_file_id": parent,
                "limit": 100,
                "next_marker": cursor,
                "order_by": "name",
                "order_direction": "ASC",
            });
            let (v, _token_new) = aliyun_list_call(&token, body).await?;
            let items = v.get("items").and_then(|x| x.as_array()).cloned().unwrap_or_default();
            let next_marker = g_str(&v, &["/next_marker"], &["next_marker"]);
            let next_cursor = if next_marker.is_empty() { String::new() } else { next_marker };
            let out: Vec<Value> = items
                .iter()
                .map(|it| {
                    let is_dir = g_str(it, &["/type"], &["type"]) == "folder";
                    let name = g_str(it, &["/name"], &["name"]);
                    let ext = name.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
                    let kind = if is_dir {
                        "dir"
                    } else if ["mkv", "mp4", "avi", "wmv", "flv", "mov", "iso", "m2ts", "webm", "ts", "rmvb", "mpg"].contains(&ext.as_str()) {
                        "video"
                    } else if ["mp3", "m4a", "aac", "wav", "ogg", "flac", "ape"].contains(&ext.as_str()) {
                        "audio"
                    } else {
                        "other"
                    };
                    json!({
                        "fileId": g_str(it, &["/file_id"], &["file_id"]),
                        "navId": g_str(it, &["/file_id"], &["file_id"]),
                        "name": name,
                        "isDir": is_dir,
                        "size": g_u64(it, &["size"]),
                        "kind": kind,
                        // [lc-2588] 阿里 `updated_at` 是 ISO8601 字符串
                        "mtimeMs": g_mtime_ms(it, &["updated_at"]),
                    })
                })
                .collect();
            Ok(json!({ "items": out, "nextCursor": next_cursor }))
        }
        // 123：POST file/list/new（cursor = next）—— [lc-2230] 认证是 Bearer token + K/V 签名，
        // 不是 Cookie；列目录时顺手把每条文件的下载元数据灌进缓存，取链就不用再翻目录。
        "123" => {
            let parent = if fid.is_empty() { "0" } else { fid.as_str() };
            let page: u32 = if cursor.is_empty() { 1 } else { cursor.parse().unwrap_or(1) };
            let v = crate::cloud_123::p123_post_signed(
                "/file/list/new",
                json!({
                    "driveId": 0,
                    "limit": 100,
                    "next": "0",
                    "orderBy": "file_id",
                    "orderDirection": "desc",
                    "parentFileId": parent,
                    "trashed": false,
                    "SearchData": "",
                    "Page": page,
                    "OnlyLookAbnormalFile": 0,
                    "event": "homeListFile",
                    "operateType": 4,
                    "inDirectSpace": false,
                }),
            )
            .await?;
            crate::cloud_123::cache_from_list_response(&v);
            let list = v
                .pointer("/data/InfoList")
                .or_else(|| v.pointer("/data/fileList"))
                .or_else(|| v.pointer("/data/list"))
                .and_then(|x| x.as_array())
                .cloned()
                .unwrap_or_default();
            let total = v.pointer("/data/Total").and_then(|x| x.as_u64()).unwrap_or(0);
            let next = g_str(&v, &["/data/Next", "/data/next"], &["Next", "next"]);
            let next_cursor = if next.is_empty() || next == "-1" {
                String::new()
            } else if total > 0 && (page as u64) * 100 >= total {
                String::new()
            } else {
                (page + 1).to_string()
            };
            let out: Vec<Value> = list
                .iter()
                .map(|it| {
                    let is_dir = g_u64(it, &["Type", "type", "fileType"]) == 1
                        || g_str(it, &["/type"], &["type"]) == "folder";
                    let name = g_str(it, &["/FileName", "/Filename", "/filename", "/fileName", "/name"], &[]);
                    let ext = name.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
                    let kind = if is_dir {
                        "dir"
                    } else if ["mkv", "mp4", "avi", "wmv", "flv", "mov", "iso", "m2ts", "webm", "ts", "rmvb", "mpg"].contains(&ext.as_str()) {
                        "video"
                    } else if ["mp3", "m4a", "aac", "wav", "ogg", "flac", "ape"].contains(&ext.as_str()) {
                        "audio"
                    } else {
                        "other"
                    };
                    json!({
                        "fileId": g_str(it, &["/FileId", "/fileId", "/file_id"], &[]),
                        "navId": g_str(it, &["/FileId", "/fileId", "/file_id"], &[]),
                        "name": name,
                        "isDir": is_dir,
                        "size": g_u64(it, &["Size", "size", "fileSize"]),
                        "kind": kind,
                        // [lc-2588] 123 `updateAt` 是 ISO8601 字符串
                        "mtimeMs": g_mtime_ms(it, &["updateAt", "UpdateAt", "updateTime"]),
                    })
                })
                .collect();
            Ok(json!({ "items": out, "nextCursor": next_cursor }))
        }
        // 光鸭：设备码登录 + 业务 API（token 续期在 cloud_guangya 内部）
        "guangyapan" => crate::cloud_guangya::list(&fid, &cursor).await,
        _ => Err(format!("不支持的网盘: {provider}")),
    }
}

pub(super) fn quark_items(list: &[Value]) -> Vec<Value> {
    list.iter()
        .map(|it| {
            let is_dir = g_bool(it, &["dir"]);
            let name = g_str(it, &["/file_name"], &["file_name"]);
            let ext = name.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
            let cat = g_str(it, &["/obj_category"], &["obj_category"]);
            let kind = if is_dir {
                "dir"
            } else if cat == "video" || ["mkv", "mp4", "avi", "wmv", "flv", "mov", "iso", "m2ts", "webm", "ts", "rmvb", "mpg"].contains(&ext.as_str()) {
                "video"
            } else if cat == "audio" || ["mp3", "m4a", "aac", "wav", "ogg", "flac", "ape"].contains(&ext.as_str()) {
                "audio"
            } else {
                "other"
            };
            json!({
                "fileId": g_str(it, &["/fid"], &["fid"]),
                "navId": g_str(it, &["/fid"], &["fid"]),
                "name": name,
                "isDir": is_dir,
                "size": g_u64(it, &["file_size", "size"]),
                "kind": kind,
                // [lc-2588] 夸克 `updated_at` 是毫秒
                // [lc-2594] 实测上游还给了 `l_created_at`（创建）、`include_items`（目录内项数）、
                // `duration`（视频时长秒）—— 能显示的全部透出，不在前端猜
                "mtimeMs": g_mtime_ms(it, &["updated_at", "l_updated_at"]),
                "ctimeMs": g_mtime_ms(it, &["l_created_at", "created_at"]),
                "itemCount": g_u64(it, &["include_items"]),
                "durationSec": g_u64(it, &["duration"]),
                "ext": ext,
            })
        })
        .collect()
}

pub(super) fn baidu_items(list: &[Value]) -> Vec<Value> {
    list.iter()
        .map(|it| {
            let is_dir = g_bool(it, &["isdir", "is_dir", "dir"]);
            let name = g_str(it, &["/server_filename"], &["server_filename", "filename"]);
            let path = g_str(it, &["/path"], &["path"]);
            let category = it.get("category").and_then(|x| x.as_i64()).unwrap_or(0);
            let ext = name.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
            let kind = if is_dir {
                "dir"
            } else if category == 1 || ["mkv", "mp4", "avi", "wmv", "flv", "mov", "iso", "m2ts", "webm", "ts", "rmvb", "mpg"].contains(&ext.as_str()) {
                "video"
            } else if category == 2 || ["mp3", "m4a", "aac", "wav", "ogg", "flac", "ape"].contains(&ext.as_str()) {
                "audio"
            } else {
                "other"
            };
            json!({
                "fileId": g_str(it, &["/fs_id"], &["fs_id"]),
                "navId": path,
                "name": name,
                "isDir": is_dir,
                "size": g_u64(it, &["size"]),
                "kind": kind,
                // [lc-2588] 百度 `server_mtime` 是秒
                "mtimeMs": g_mtime_ms(it, &["server_mtime"]),
            })
        })
        .collect()
}

// ───────────────────────── 阿里 token 续期 ─────────────────────────

/// refresh_token → 新 access_token（`api.aliyundrive.com/token/refresh`）。
///
/// [lc-2616] 桌面 OAuth 账号的刷新走 `aliyun_oauth::refresh`（要带设备签名）；
/// 这里保留网页版老凭据的刷新路径（无签名），两条路按凭据里有没有设备材料自动选。
pub(super) async fn aliyun_refresh(refresh_token: &str, user_id: &str) -> Result<Value, String> {
    // 有设备材料 → 走签名版刷新（保证 device_id 不变，刷新后仍是同一台设备）
    if let Some(cred) = load_provider_auth("aliyun") {
        if let Some(device) = crate::aliyun_oauth::Device::from_json(&cred) {
            match crate::aliyun_oauth::refresh(refresh_token, &device, user_id).await {
                Ok(mut c) => {
                    // 上游刷新响应可能不带 drive_id/昵称，从旧凭据补
                    if c.get("drive_id").and_then(|x| x.as_str()).unwrap_or("").is_empty() {
                        if let Some(d) = cred.get("drive_id").and_then(|x| x.as_str()) {
                            c["drive_id"] = json!(d);
                        }
                    }
                    if c.get("user_name").and_then(|x| x.as_str()).unwrap_or("") == "阿里云盘" {
                        if let Some(n) = cred.get("user_name").and_then(|x| x.as_str()) {
                            c["user_name"] = json!(n);
                        }
                    }
                    crate::libmpv::trace("[lc-2616] aliyun 刷新走设备签名通道");
                    return Ok(c);
                }
                Err(e) => {
                    crate::libmpv::trace(&format!(
                        "[lc-2616] aliyun 签名刷新失败，回退网页版: {e}"
                    ));
                }
            }
        }
    }
    let v = post_json(
        "https://api.aliyundrive.com/token/refresh",
        json!({ "refresh_token": refresh_token }),
        &[
            ("X-Canary".into(), ALI_CANARY.into()),
            ("Referer".into(), "https://www.alipan.com/".into()),
        ],
    )
    .await?;
    let access = g_str(&v, &["/access_token"], &["access_token"]);
    let rt = g_str(&v, &["/refresh_token"], &["refresh_token"]);
    if access.is_empty() {
        return Err(format!("阿里 token 刷新被拒: {v}"));
    }
    let drive_id = g_str(&v, &["/default_drive_id"], &["default_drive_id"]);
    let user = g_str(&v, &["/user_name", "/nick_name"], &["user_name", "nick_name"]);
    Ok(json!({
        "access_token": access,
        "refresh_token": if rt.is_empty() { refresh_token.to_string() } else { rt },
        "drive_id": drive_id,
        "user_name": if user.is_empty() { "阿里云盘".to_string() } else { user },
        "saved_at_ms": now_ms(),
    }))
}

/// 阿里带鉴权调用：invalid access_token 时用凭据仓里的 refresh_token 续期重试一次，
/// 成功后把新凭据写回（下次调用直接用新 token）。
///
/// [lc-2616] **必须带设备签名**（`x-device-id` + `x-signature`）：桌面 OAuth 登录的账号，
/// 阿里对 open API 一律校验设备签名；缺了会被判「非法客户端」而不是普通的 401。
pub(super) async fn aliyun_list_call(
    token: &str,
    body: Value,
) -> Result<(Value, String), String> {
    let cred = load_provider_auth("aliyun").unwrap_or(Value::Null);
    let user_id = cred.get("user_id").and_then(|x| x.as_str()).unwrap_or("");
    let sig = crate::aliyun_oauth::sign_headers(&cred, user_id);
    let hdrs = |t: &str| -> Vec<(String, String)> {
        let mut h = vec![
            ("Authorization".into(), format!("Bearer {t}")),
            ("X-Canary".into(), ALI_CANARY.into()),
            ("Content-Type".into(), "application/json".into()),
            ("Referer".into(), "https://www.alipan.com/".into()),
        ];
        h.extend(sig.clone());
        h
    };
    match post_json("https://openapi.alipan.com/adrive/v1.0/openFile/list", body.clone(), &hdrs(token)).await {
        Ok(v) => Ok((v, token.to_string())),
        Err(e) if e.contains("401") || e.contains("AccessToken") || e.contains("invalid") => {
            let rt = load_auth()
                .get("aliyun")
                .and_then(|c| c.get("refresh_token"))
                .and_then(|x| x.as_str())
                .unwrap_or("")
                .to_string();
            if rt.is_empty() {
                return Err(e);
            }
            let cred = aliyun_refresh(&rt, user_id).await?;
            let new_token = cred.get("access_token").and_then(|x| x.as_str()).unwrap_or("").to_string();
            if new_token.is_empty() {
                return Err(e);
            }
            let v = post_json("https://openapi.alipan.com/adrive/v1.0/openFile/list", body, &hdrs(&new_token)).await?;
            let _ = save_provider_auth("aliyun", cred);
            Ok((v, new_token))
        }
        Err(e) => Err(e),
    }
}

// ───────────────────────── 播放 ─────────────────────────

/// [lc-1811] 统一取播放地址：返回 (url, 是否 HLS, Referer, UA)。
/// `prefer_hls`：优先服务端转码（115 m3u8 / 夸克 v2/play / 阿里 live_transcoding）；
/// false 时优先直链。pub(crate) 供续签代理重签复用。
pub(crate) async fn resolve_play(
    provider: &str,
    file_id: &str,
    prefer_hls: bool,
) -> Result<(String, bool, String, String), String> {
    match provider {
        // 115：cloud115 模块的解析（直链 webapi download / 转码 115.com m3u8）。
        // [lc-1828] 直链模式加 Range 探活（bytes=0-0）：编码不兼容/限速的直链 CDN 可能
        // 返回异常——探测失败自动回退 m3u8（服务端转码永远兼容）。
        "115" => {
            // [lc-2230] 统一入口传进来的是 **fid**（列目录的 fileId），而 115 取链只认
            // **pickcode**（字段 pc）。旧代码直接拿 fid 当 pickcode 打，必然失败
            // （只有极老的「115 tab 直接传 pickcode」路径能通）。这里统一查一次。
            let jar = crate::cloud115::load_jar().ok_or("未登录 115（请先扫码）")?;
            let pickcode = crate::cloud115::pickcode_for(&jar, file_id).await?;
            let u = crate::cloud115::resolve_play_url(&jar, &pickcode, prefer_hls).await?;
            if prefer_hls {
                return Ok((u, true, "https://115.com/".into(), crate::cloud115::UA_115.to_string()));
            }
            // 直链探活：Range bytes=0-0，206/200 = 可用；非 2xx = 回退 m3u8
            let probe = client_noredir()
                .get(&u)
                .header("Range", "bytes=0-0")
                .header("Referer", "https://115.com/")
                .header("User-Agent", crate::cloud115::UA_115)
                .send()
                .await;
            let ok = matches!(&probe, Ok(r) if r.status().is_success() || r.status().as_u16() == 206);
            if ok {
                Ok((u, false, "https://115.com/".into(), crate::cloud115::UA_115.to_string()))
            } else {
                crate::libmpv::trace("[cloud] 115 直链探活失败，自动回退服务端转码 m3u8");
                let m3u8 = crate::cloud115::resolve_play_url(&jar, &pickcode, true).await?;
                Ok((m3u8, true, "https://115.com/".into(), crate::cloud115::UA_115.to_string()))
            }
        }
        // 夸克：prefer_hls → v2/play（video_list）；直链 → file/download
        // [lc-2230] 两个接口都是 **POST + JSON body**（实测 GET 一律 405 Method Not Allowed）；
        // 转码地址判定按 `trans_status=="success" && file_format=="m3u8"`，
        // 不能看 URL 里有没有 ".m3u8"（真实地址是 `video-play-*.drive.quark.cn/video?sign=...`）。
        "quark" => {
            let cred = require_cred("quark", &["cookies"])?;
            let cookies = cred.get("cookies").and_then(|x| x.as_str()).unwrap_or("").to_string();
            if prefer_hls {
                let v = quark_post(
                    "/file/v2/play",
                    json!({
                        "fid": file_id,
                        // [lc-2601] 只请求真实存在的档位（实测 2k/4k 对普通账号无意义，
                        // 传了也不返回；保留 high/super 是为了 SVIP 账号能拿到）。
                        "resolutions": "normal,low,high,super",
                        "supports": "fmp4,m3u8,mp4",
                    }),
                    &cookies,
                )
                .await?;
                /* [lc-2600] 真实响应形状（2026-12-02 实测，见 tests/probe_quark_play_2600.cjs）：
                   `data.video_list[]` 每项 = `{resolution, trans_status, right,
                   member_right, accessable, supports_format, video_info{format,url,...}}`
                   实测一部普通剧的 3 档：
                     super → right=svip        accessable=false  无 url
                     high  → right=free_limit  accessable=false  无 url
                     low   → right=normal      accessable=true   url=518 字符 ✅
                   **踩过的两个坑（旧代码据此永远取不到地址）**：
                     ① 字段名不是 `video_info.file_format` 而是 `video_info.format`，
                        且值通常是 **`mp4` 而不是 `m3u8`** —— 死等 m3u8 必空；
                     ② 高码率档对非 SVIP 账号**根本没有 url 字段**（不是空串，是键都不存在）。
                   所以正确策略是：**不挑格式，取第一个「status=success 且真有 url」的档**，
                   从低到高扫（低档最先转好）。返回的可能是 mp4 直链，也能直接喂 mpv。

                   [lc-2601] **画质真相（用户问「是不是没会员播放画质是什么」）**：
                   同一响应的 `data.meta` 是**源文件**信息 —— 实测该剧
                   `1920x1080 / hevc / 1742kbps / 311MB`；而 `data.default_resolution`
                   服务端直接给 `"low"`，可播的 low 档是 `480x270 / 171kbps / 29MB`。
                   即：**非会员（或免费额度用尽）夸克只给 480p 转码**，
                   源码 1080p 拿不到。`high` 档的 `right=free_limit` 就是「免费额度用尽」，
                   不是我们代码的问题，也不该伪装成高清。
                   下面把这些信息记进 trace，用户追问时有数可查。 */
                let src_meta = v.pointer("/data/meta");
                crate::libmpv::trace(&format!(
                    "[quark] 源档 {}x{} {} {}kbps size={}",
                    src_meta.and_then(|m| m.get("width")).and_then(|x| x.as_u64()).unwrap_or(0),
                    src_meta.and_then(|m| m.get("height")).and_then(|x| x.as_u64()).unwrap_or(0),
                    src_meta.and_then(|m| m.get("codec")).and_then(|x| x.as_str()).unwrap_or("?"),
                    src_meta.and_then(|m| m.get("bitrate")).and_then(|x| x.as_u64()).unwrap_or(0),
                    src_meta.and_then(|m| m.get("size")).and_then(|x| x.as_u64()).unwrap_or(0),
                ));
                let default_res = v
                    .pointer("/data/default_resolution")
                    .and_then(|x| x.as_str())
                    .unwrap_or("")
                    .to_string();
                let mut best = String::new();
                let mut best_res = String::new();
                let mut states: Vec<String> = Vec::new();
                let mut svip_only = 0usize;
                if let Some(list) = v.pointer("/data/video_list").and_then(|x| x.as_array()) {
                    for it in list {
                        let status = it.get("trans_status").and_then(|x| x.as_str()).unwrap_or("");
                        states.push(status.to_string());
                        let accessible = it.get("accessable").and_then(|x| x.as_bool()).unwrap_or(true);
                        if !accessible {
                            svip_only += 1;
                        }
                        let u = g_str(it, &["/video_info/url", "/url"], &["url"]);
                        if status == "success" && !u.is_empty() {
                            // 已被后一档覆盖也没关系：都可用时取最后出现的（通常码率更高），
                            // 但**绝不因为格式不是 m3u8 就丢弃**
                            best = u;
                            best_res = it
                                .get("resolution")
                                .and_then(|x| x.as_str())
                                .unwrap_or("")
                                .to_string();
                        }
                    }
                }
                if best.is_empty() {
                    // 转码中/不可预览：把上游的转码状态原样带出来，别让用户以为是会员问题
                    let hint = if states.iter().any(|s| s == "transcoding" || s == "waiting" || s == "pending")
                    {
                        "夸克正在转码，稍后再试".to_string()
                    } else if svip_only > 0 && svip_only == states.len() {
                        // [lc-2601] 全部档位都不可用：说清是**会员/额度**问题，不是我们的 bug。
                        // 实测 high 档的 right=free_limit 就是「免费额度用尽」，
                        // 不是「转码中」，也不该让用户反复重试。
                        "夸克这部的可播档位需要 SVIP（或免费额度已用尽）—— 非会员只能看 480p，已在其它档位上被上游拦截".to_string()
                    } else {
                        "夸克未返回可播地址（该文件可能不支持在线预览）".to_string()
                    };
                    return Err(hint);
                }
                crate::libmpv::trace(&format!(
                    "[quark] v2/play 命中 resolution={best_res} url_len={} default_res={default_res} states={:?}",
                    best.len(),
                    states
                ));
                // [lc-2600] `is_hls` 按**实际地址**判，不再无条件 true：
                //   v2/play 现在多数字幕返回的是 mp4 直链（见上面注释），
                //   标成 HLS 会让下游误按 m3u8 处理。
                let is_hls = best.contains(".m3u8");
                // [lc-2230] 夸克转码地址除签名外还要求账号 Cookie，缺了上游回 412。
                // mpv 拿不到我们的 Cookie 会话，所以把它作为额外头下发。
                return Ok((
                    best,
                    is_hls,
                    "https://pan.quark.cn/".into(),
                    UA_CHROME.into(),
                ));
            }
            // 直链：POST /file/download {fids:[id]} → data[0].download_url（不是 302）
            let v = quark_post("/file/download", json!({ "fids": [file_id] }), &cookies).await?;
            let url = v
                .pointer("/data/0/download_url")
                .and_then(|x| x.as_str())
                .unwrap_or("");
            if url.is_empty() {
                return Err(format!(
                    "夸克未返回可播地址（可能非会员或文件不可预览）: {}",
                    v.get("message").and_then(|x| x.as_str()).unwrap_or("")
                ));
            }
            Ok((url.to_string(), false, "https://pan.quark.cn/".into(), UA_CHROME.into()))
        }
        // 百度：xpan/multimedia filemetas → dlink（mpv 侧需带同款 UA + Referer）
        "baidu" => {
            let cred = load_provider_auth("baidu").ok_or("未登录百度网盘（请先登录）")?;
            /* [lc-2616] 两条通道都能取流，区别只在鉴权方式：
               · 开放平台（OAuth）：`access_token` 拼 query；
               · 网页 Cookie：Cookie 头。
               `filemaes?fsids=[...]` 两边都要 **fs_id**（不是路径）——
               开放平台列表里我们把路径写进了 fileId，所以这里要剥一层：
               传进来的是路径 → 无 fs_id 可用，明确报错（提示从文件列表点播）。 */
            let token = cred
                .get("oauth_access_token")
                .and_then(|x| x.as_str())
                .filter(|s| !s.is_empty());
            let cookies = cred.get("cookies").and_then(|x| x.as_str()).unwrap_or("");
            if token.is_none() && cookies.is_empty() {
                return Err("未登录百度网盘（请先登录）".into());
            }
            let fsid = file_id.trim();
            if fsid.is_empty() || fsid.starts_with('/') {
                return Err("百度取流需要文件 fs_id（当前是路径），请从文件列表点播".into());
            }
            let url = match token {
                Some(t) => format!(
                    "https://pan.baidu.com/rest/2.0/xpan/multimedia?method=filemetas&access_token={}&fsids=[{}]&thumb=0&extra=1",
                    urlencoding::encode(t),
                    fsid
                ),
                None => format!(
                    "https://pan.baidu.com/rest/2.0/xpan/multimedia?method=filemetas&fsids=[{}]&thumb=0&extra=1&app_id=250528",
                    fsid
                ),
            };
            let hdrs: Vec<(String, String)> = if token.is_some() {
                vec![
                    ("User-Agent".into(), "pan.baidu.com".into()),
                    ("Referer".into(), "https://pan.baidu.com/".into()),
                ]
            } else {
                vec![
                    ("Cookie".into(), cookies.to_string()),
                    ("Referer".into(), "https://pan.baidu.com/disk/main".into()),
                ]
            };
            let v = get_json(&url, &hdrs).await?;
            let errno = v.get("errno").and_then(|x| x.as_i64()).unwrap_or(-1);
            if errno == -6 || errno == 111 {
                return Err("百度登录/授权已过期，请重新登录".into());
            }
            if errno != 0 {
                return Err(format!("百度文件元数据被拒 errno={errno}"));
            }
            let dlink = v
                .pointer("/list/0/dlink")
                .and_then(|x| x.as_str())
                .unwrap_or("")
                .to_string();
            if dlink.is_empty() {
                return Err("百度未返回 dlink".into());
            }
            // dlink 是真实文件地址，但 mpv 请求时必须带同款 UA + Referer（百度校验）
            Ok((dlink, false, "https://pan.baidu.com/".into(), UA_CHROME.into()))
        }
        // 阿里：直链 openFile/getDownloadUrl → cdn_url；prefer_hls → get_video_preview_play_info
        "aliyun" => {
            let cred = require_cred("aliyun", &["access_token", "drive_id"])?;
            let token = cred.get("access_token").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let drive_id = cred.get("drive_id").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let hdrs = vec![
                ("Authorization".to_string(), format!("Bearer {token}")),
                ("X-Canary".into(), ALI_CANARY.into()),
                ("Content-Type".into(), "application/json".into()),
                ("Referer".into(), "https://www.alipan.com/".into()),
            ];
            if prefer_hls {
                // [lc-1811] 服务端转码（LumiPlayer 口径：v2/file/get_video_preview_play_info
                // → live_transcoding 任务 → video_list[].url m3u8）
                let v = post_json(
                    "https://api.aliyundrive.com/v2/file/get_video_preview_play_info",
                    json!({ "drive_id": drive_id, "file_id": file_id, "category": "live_transcoding", "template_id": "" }),
                    &hdrs,
                )
                .await?;
                let mut best = String::new();
                if let Some(list) = v.pointer("/video_list").and_then(|x| x.as_array()) {
                    for it in list {
                        let u = g_str(it, &["/url"], &["url"]);
                        if u.contains(".m3u8") {
                            best = u;
                        }
                    }
                }
                if !best.is_empty() {
                    return Ok((best, true, "https://www.alipan.com/".into(), UA_CHROME.into()));
                }
                return Err("阿里未返回转码 HLS".into());
            }
            let v = post_json(
                "https://openapi.alipan.com/adrive/v1.0/openFile/getDownloadUrl",
                json!({ "drive_id": drive_id, "file_id": file_id }),
                &hdrs,
            )
            .await?;
            let url = g_str(&v, &["/cdn_url", "/url"], &["cdn_url", "url"]);
            if url.is_empty() {
                return Err(format!("阿里未返回可播地址: {v}"));
            }
            Ok((url, false, "https://www.alipan.com/".into(), UA_CHROME.into()))
        }
        // 123：POST file/download_info（GET 404）+ 文件元数据六项 + K/V 签名
        "123" => {
            let cred = require_cred("123", &["access_token"])?;
            let _token = cred.get("access_token").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let meta = crate::cloud_123::p123_metadata(file_id).await?;
            let body = json!({
                "driveId": 0,
                "etag": meta.etag,
                "fileId": meta.numeric_id,
                "fileName": meta.name,
                "s3keyFlag": meta.s3key_flag,
                "size": meta.size,
                "type": 0,
            });
            let dl = crate::cloud_123::p123_post_signed("/file/download_info", body).await?;
            let raw = g_str(
                &dl,
                &["/data/DownloadUrl", "/data/downloadUrl", "/data/DownloadURL"],
                &[],
            );
            if raw.is_empty() {
                return Err(format!("123 未返回下载地址: {dl}"));
            }
            // 跳转链跟到底（Range bytes=0-0 探活 + Location 链）；params 里可能套一层 base64
            let first = crate::cloud_123::p123_unwrap_params(&raw);
            let mut cur = first;
            let mut final_url = cur.clone();
            for _ in 0..8 {
                let resp = client_noredir()
                    .get(&cur)
                    .header("Range", "bytes=0-0")
                    .header("Referer", "https://www.123pan.com/")
                    .header("User-Agent", crate::cloud_123::p123_ua())
                    .send()
                    .await
                    .map_err(|e| format!("123 直链跳转失败: {e}"))?;
                if let Some(loc) = resp.headers().get(reqwest::header::LOCATION).and_then(|l| l.to_str().ok()) {
                    if loc.starts_with("http") {
                        final_url = loc.to_string();
                        cur = final_url.clone();
                        continue;
                    }
                }
                final_url = cur;
                break;
            }
            Ok((final_url, false, "https://www.123pan.com/".into(), crate::cloud_123::p123_ua().to_string()))
        }
        // 光鸭：签名直链（signedURL 优先），链接不带账号头，可直接播
        "guangyapan" => {
            let u = crate::cloud_guangya::resolve_play(file_id).await?;
            Ok((u, false, String::new(), UA_CHROME.into()))
        }
        _ => Err(format!("不支持的网盘: {provider}")),
    }
}
pub(crate) async fn resolve_play_for_renew(
    provider: &str,
    file_id: &str,
) -> Result<(String, bool, String, String), String> {
    resolve_play(provider, file_id, false).await
}

/// [lc-1811] 播放三档（对齐 LumiPlayer 播放决策）：
/// - mode=""（默认·直链）：解析直链 → 注册续签代理 → mpv 拿稳定本地地址（过期自动换链）
/// - mode="server"（服务端转码）：115 m3u8 / 夸克 v2/play / 阿里 live_transcoding（CDN 直连）
/// - mode="local"（本地转码）：ffmpeg -c copy remux HLS（无服务端转码的源 + 系统有 ffmpeg）
#[tauri::command]
pub async fn cloud_play(
    app: AppHandle,
    state: tauri::State<'_, crate::AppState>,
    provider: String,
    file_id: String,
    name: String,
    mode: Option<String>,
    // [lc-2601] 展示标题（刮削后的「剧名 - S1E1: 集名」）。
    //
    // 不传时**后端自己从 `cloud_library` 索引反查**刮削好的标题（见下方 display_title）；
    // 索引里没有（未入库的临时播放）才退回 `name`（原始文件名）。
    // 用户报障：「播放的标题变成源文件名，改成我们刮削好的」——
    // 原文件名是 `[Nekomoe kissaten&LoliHouse] LIAR GAME - 01 [WebRip 1080p HEVC-10bit AAC ASSx2].mkv`
    // 这种，直接当标题既难看也丢信息。
    // （Rust 不允许在参数位置写 `///`，故这里用 `//`。）
    title: Option<String>,
) -> Result<Value, String> {
    if file_id.trim().is_empty() {
        return Err("fileId 为空".into());
    }
    let mode = mode.unwrap_or_default();
    /* [lc-2600] **夸克的默认档不能是直链**。
       实测（tests/probe_quark_play_2600.cjs）：
         POST /file/download → HTTP 400 `23018 download file size limit`
         POST /file/v2/play  → HTTP 200 code=0，low 档有可播地址
       夸克对 `/file/download` 设了文件体积上限，普通账号的大剧集一律被拒；
       而 `/file/v2/play` 本来就是给在线播放用的，没有这条限制。
       所以「没传 mode」时，夸克默认走 server（转码）档 —— 用户点播放就能播，
       不用先手动切档位。显式传 "local"（本地 ffmpeg remux）仍然尊重用户选择。 */
    let mode = if mode.is_empty() && provider == "quark" {
        "server".to_string()
    } else {
        mode
    };
    let _ = app.emit("mpv-load", json!({ "phase": "start" }));
    let cfg = state.config.read().await.clone();
    crate::fnos_progress::begin("", "");

    let (url, headers) = match mode.as_str() {
        // 服务端转码：CDN 直连（m3u8 分段长效，无需续签代理）
        "server" => {
            let (u, _, referer, ua) = resolve_play(&provider, file_id.trim(), true).await?;
            let mut h = crate::player::HttpHeaders::new(Some(referer), Some(ua));
            // [lc-2230] 夸克转码 HLS 除签名外还要求账号 Cookie（缺了上游 412）。
            // mpv 直接向上游取清单/分片，只能把 Cookie 作为 http-header-fields 下发；
            // 其它家不需要账号头，别把凭据到处撒。
            if provider == "quark" {
                if let Ok(cred) = require_cred("quark", &["cookies"]) {
                    let cookies = cred.get("cookies").and_then(|x| x.as_str()).unwrap_or("");
                    if !cookies.is_empty() {
                        h.extra.push(("Cookie".to_string(), cookies.to_string()));
                    }
                }
            }
            (u, Some(h))
        }
        // 本地 ffmpeg remux HLS：注册会话（代理持有直链+续签）→ m3u8 端点给 mpv
        "local" => {
            let u = crate::cloud_proxy::register_hls(&provider, file_id.trim(), &name).await?;
            (u, None)
        }
        // 默认直链：续签代理（TTL 提前续 + 403 强制重签 = 播放中途换链）
        // [lc-2600] 夸克不会走到这里：入口处已把「未指定 mode」归一成 "server"（原因见那里）。
        _ => {
            let u = crate::cloud_proxy::register_direct(&provider, file_id.trim(), &name).await?;
            (u, None)
        }
    };

    /* [lc-2601] 标题处理：把「展示标题」嵌进本地 m3u8 的 `#EXTINF`，
       与飞牛链路（lib.rs::play_item 的 `#EXTM3U\n#EXTINF:-1,{display_title}`）同款。
       为什么不能直接改 `player::launch` 的 title 参数：
         mpv 的容器 Title tag 会顶掉 `force-media-title`（lib.rs:535 的老坑），
         而 m3u8 的 `#EXTINF` 标题恰好能稳定胜出 —— 这是飞牛那条链路已经验证过的路径。
       只包一层本地 m3u8 文件，URL 本身不变（mpv 会跟随并正常 seek）。

       [lc-2601] 调用方（前端 NetdiskBrowser / CloudPanel / JavHub）不必逐个改传参：
       `title` 缺省时**后端自己从 `cloud_library` 索引反查刮削好的标题**。
       索引里没有（未入库的临时播放）才退回原始文件名。 */
    let display_title = title
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .or_else(|| crate::cloud_as_fn::play_display_title(&provider, file_id.trim()))
        .unwrap_or_else(|| name.clone());
    let play_url = if display_title != name {
        match write_single_title_m3u8(&display_title, &url) {
            Ok(p) => p,
            Err(e) => {
                // 包 m3u8 失败不该阻断播放：退回直连，标题退回文件名
                crate::libmpv::trace(&format!("[cloud_play] 写标题用 m3u8 失败，退回直连: {e}"));
                url.clone()
            }
        }
    } else {
        url.clone()
    };

    crate::player::launch(
        &app,
        &state,
        &cfg,
        &play_url,
        &display_title,
        0.0,
        0.0,
        headers.as_ref(),
        &[],
        None,
        true,
    )
    .await?;
    Ok(json!({ "url": url, "mode": mode, "title": display_title }))
}

/// 写一个「单条目 + 指定标题」的本地 m3u8，返回文件路径。
///
/// [lc-2601] 与飞牛链路同款手法：mpv 对 m3u8 的 `#EXTINF` 标题优先于容器 Title tag，
/// 是唯一稳定的「播放中显示我们想显示的名字」的方式。
pub(super) fn write_single_title_m3u8(title: &str, url: &str) -> Result<String, String> {
    // 标题里的换行会破坏 m3u8 结构，直接替换成空格
    let safe = title.replace(['\r', '\n'], " ");
    let body = format!("#EXTM3U\n#EXTINF:-1,{safe}\n{url}\n");
    let path = std::env::temp_dir().join("anibox-cloud-play.m3u8");
    std::fs::write(&path, body).map_err(|e| format!("写播放列表失败: {e}"))?;
    Ok(path.to_string_lossy().to_string())
}

/// [lc-1811] 重命名（LumiPlayer rename 端点口径：夸克/阿里/115/百度/123；
/// 字符串池无 rename 证据的家不实现）。
#[tauri::command]
pub async fn cloud_rename(provider: String, file_id: String, new_name: String) -> Result<(), String> {
    let new_name = new_name.trim().to_string();
    if new_name.is_empty() {
        return Err("新名称不能为空".into());
    }
    if new_name.contains('/') || new_name.contains('\\') || new_name.contains('|') {
        return Err("新名称含有非法字符".into());
    }
    match provider.as_str() {
        // 夸克：file/rename {fid, file_name}
        "quark" => {
            let cred = require_cred("quark", &["cookies"])?;
            let cookies = cred.get("cookies").and_then(|x| x.as_str()).unwrap_or("");
            let v = post_json(
                "https://drive-pc.quark.cn/1/clouddrive/file/rename?pr=ucpro&fr=pc",
                json!({ "fid": file_id, "file_name": new_name }),
                &[
                    ("Cookie".into(), cookies.to_string()),
                    ("Referer".into(), "https://pan.quark.cn/".into()),
                ],
            )
            .await?;
            if v.pointer("/data/fid").is_none() && v.get("data").is_none() {
                return Err(format!("夸克改名被拒: {v}"));
            }
            Ok(())
        }
        // 阿里：openFile/update {drive_id, file_id, name}
        "aliyun" => {
            let cred = require_cred("aliyun", &["access_token", "drive_id"])?;
            let token = cred.get("access_token").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let drive_id = cred.get("drive_id").and_then(|x| x.as_str()).unwrap_or("").to_string();
            let v = post_json(
                "https://openapi.alipan.com/adrive/v1.0/openFile/update",
                json!({ "drive_id": drive_id, "file_id": file_id, "name": new_name, "check_name_mode": "refuse" }),
                &[
                    ("Authorization".into(), format!("Bearer {token}")),
                    ("X-Canary".into(), ALI_CANARY.into()),
                    ("Referer".into(), "https://www.alipan.com/".into()),
                ],
            )
            .await?;
            if v.get("name").and_then(|x| x.as_str()) != Some(new_name.as_str()) {
                return Err(format!("阿里改名未生效: {v}"));
            }
            Ok(())
        }
        // 115：files/batch_rename（files_new_name[0]={fid}|{new}）
        "115" => {
            let jar = crate::cloud115::load_jar().ok_or("未登录 115（请先扫码）")?;
            let body = format!(
                "files_new_name[0]={}%7C{}",
                urlencoding::encode(&file_id),
                urlencoding::encode(&new_name)
            );
            let resp = client()
                .post("https://webapi.115.com/files/batch_rename")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Cookie", format!("UID={}; CID={}; SEID={}", jar.uid, jar.cid, jar.seid))
                .header("Referer", "https://115.com/")
                .body(body)
                .send()
                .await
                .map_err(|e| format!("115 改名请求失败: {e}"))?;
            let v: Value = resp.json().await.map_err(|e| format!("115 改名响应解析失败: {e}"))?;
            if v.get("state").and_then(|x| x.as_bool()) != Some(true) {
                return Err(format!("115 改名被拒: {}", v.get("error").and_then(|e| e.as_str()).unwrap_or("未知错误")));
            }
            Ok(())
        }
        /* 百度：xpan `filemanager`（[lc-2623] 换掉老的 `/api/filemanager`）
           ------------------------------------------------
           实测（2026-12-02，用户真实 Cookie）：
             · 老 `pan.baidu.com/api/filemanager?method=rename` → `errno:-6`
               （身份验证失败）—— 与列目录 errno=2 同源：手工粘贴的 Cookie
               只有 BDUSS/BAIDUID，没有 STOKEN，老网页端接口不认；
             · `rest/2.0/xpan/file?method=filemanager&opera=rename` → `errno:0` ✅
           所以两条通道统一走 xpan：Cookie 放头里，OAuth 的 token 拼 query。
           参数格式：body 里 `filelist=[{path,newname}]`（不是旧的
           `files_new_name[0]=path|name`，那是 115 的格式）。 */
        "baidu" => {
            let cred = load_provider_auth("baidu").ok_or("未登录百度网盘（请先登录）")?;
            let token = cred
                .get("oauth_access_token")
                .and_then(|x| x.as_str())
                .filter(|s| !s.is_empty());
            let cookies = cred.get("cookies").and_then(|x| x.as_str()).unwrap_or("");
            if token.is_none() && cookies.is_empty() {
                return Err("未登录百度网盘（请先登录）".into());
            }
            let auth_q = match token {
                Some(t) => format!("access_token={}&", urlencoding::encode(t)),
                None => String::new(),
            };
            let mut hdrs: Vec<(String, String)> = vec![
                ("User-Agent".into(), "pan.baidu.com".into()),
                ("Referer".into(), "https://pan.baidu.com/".into()),
                ("Content-Type".into(), "application/x-www-form-urlencoded".into()),
            ];
            if let Some(_t) = token {
                // OAuth 通道：token 已在 query，不需要 Cookie
            } else {
                hdrs.push(("Cookie".into(), cookies.to_string()));
            }
            let body = format!(
                "filelist={}",
                urlencoding::encode(&json!([{ "path": file_id, "newname": new_name }]).to_string())
            );
            let url = format!(
                "https://pan.baidu.com/rest/2.0/xpan/file?{auth_q}method=filemanager&app_id=250528&opera=rename&async=2&onnest=fail"
            );
            let resp = client()
                .post(&url)
                .headers(reqwest::header::HeaderMap::from_iter(
                    hdrs.iter().filter_map(|(k, v)| {
                        let name = reqwest::header::HeaderName::from_bytes(k.as_bytes()).ok()?;
                        let value = reqwest::header::HeaderValue::from_str(v).ok()?;
                        Some((name, value))
                    }),
                ))
                .body(body)
                .send()
                .await
                .map_err(|e| format!("百度改名请求失败: {e}"))?;
            let v: Value = resp.json().await.map_err(|e| format!("百度改名响应解析失败: {e}"))?;
            let errno = v.get("errno").and_then(|x| x.as_i64()).unwrap_or(-1);
            if errno == -6 || errno == 111 {
                return Err("百度登录已过期，请重新登录".into());
            }
            if errno != 0 {
                let msg = v.get("errmsg").and_then(|x| x.as_str()).unwrap_or("");
                return Err(format!("百度改名被拒 errno={errno}（{msg}）"));
            }
            Ok(())
        }
        // 123：b/api/file/rename {fileId, fileName}（[lc-2230] Bearer + K/V 签名，非 Cookie）
        "123" => {
            let fid = file_id.parse::<i64>().unwrap_or(0);
            if fid == 0 {
                return Err("123 文件 id 非法".into());
            }
            let v = crate::cloud_123::p123_post_signed(
                "/file/rename",
                json!({ "fileId": fid, "fileName": new_name }),
            )
            .await?;
            if v.get("code").and_then(|x| x.as_i64()).unwrap_or(0) != 0 {
                return Err(format!("123 改名被拒: {v}"));
            }
            Ok(())
        }
        // 光鸭：/nd.bizuserres.s/v1/file/rename（91 同口径）
        "guangyapan" => {
            crate::cloud_guangya::rename(file_id.as_str(), new_name.as_str()).await?;
            Ok(())
        }
        _ => Err(format!("{provider} 暂不支持改名")),
    }
}

