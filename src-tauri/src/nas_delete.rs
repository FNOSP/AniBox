//! 飞牛 NAS 源视频与同目录同前缀字幕的彻底删除。
//!
//! 视频条目走现有媒体库删除接口（`DELETE /v/api/v1/item/:guid`，`delete_file=1`），
//! 同时通过 fnOS 系统 WebSocket `file.rm` 兜底删除物理文件；字幕按视频同目录 +
//! 同文件名前缀拼接常见字幕后缀，先 `file.ls` 过滤实际存在的文件，再逐个 `file.rm`。
//! 某个后缀不存在时直接忽略，不影响其它文件删除。

use crate::config::Config;
use crate::fnapi;
use base64::Engine as _;
use futures_util::StreamExt as _;
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};
use std::path::PathBuf;
use std::time::Duration;

const SUB_EXTS: &[&str] = &[
    "srt", "ass", "ssa", "vtt", "sub", "idx", "sup", "smi", "sami", "lrc",
];

const SUB_LANGS: &[&str] = &[
    "zh", "chs", "cht", "sc", "tc", "zh-cn", "zh-tw", "zh-hans", "zh-hant",
    "zh-hans-cn", "zh-hant-tw", "zh_cn", "zh_tw", "zh_hans", "zh_hant",
    "chi", "zho", "cmn", "en", "eng", "ja", "jpn", "ko", "kor",
    "chinese", "english", "simplified", "traditional", "default", "forced", "sdh", "cc",
];

#[derive(Clone, Debug, serde::Serialize, serde::Deserialize)]
pub struct DeleteContext {
    pub guid: String,
    #[serde(default)]
    pub media_guid: String,
    #[serde(default)]
    pub title: String,
}

/// 把 Lua 脚本与当前播放上下文写到临时目录，返回 `(脚本路径, 上下文路径)`。
/// 不修改用户自己的 mpv 配置目录；脚本通过 `--script=` 临时挂载。
pub fn prepare_mpv_delete_script(
    ctx: Option<&DeleteContext>,
) -> Result<(PathBuf, PathBuf), String> {
    let dir = std::env::temp_dir();
    let script = dir.join("anibox_delete.lua");
    let context = dir.join("anibox-delete-context.json");
    let lua = include_str!("mpv/anibox_delete.lua");
    if std::fs::read_to_string(&script).map(|s| s != lua).unwrap_or(true) {
        std::fs::write(&script, lua).map_err(|e| format!("写入 mpv 删除脚本失败: {e}"))?;
    }
    let body = match ctx {
        Some(c) if !c.guid.trim().is_empty() => {
            serde_json::to_string(c).map_err(|e| format!("序列化删除上下文失败: {e}"))?
        }
        _ => "{}".to_string(),
    };
    if std::fs::read_to_string(&context).map(|s| s != body).unwrap_or(true) {
        std::fs::write(&context, body).map_err(|e| format!("写入删除上下文失败: {e}"))?;
    }
    Ok((script, context))
}

/// 删除当前播放的 NAS 条目：媒体库条目 + 物理源视频 + 同目录同前缀字幕。
pub async fn delete_item(
    cfg: &Config,
    guid: &str,
    media_guid: Option<&str>,
) -> Result<Value, String> {
    let guid = guid.trim();
    if guid.is_empty() {
        return Err("缺少 guid".into());
    }
    if cfg.token.trim().is_empty() {
        return Err("未登录".into());
    }
    let client = fnapi::new_client();
    let item_files = client
        .call(
            &cfg.server,
            &format!("/v/api/v1/media/itemfile/{}", guid),
            "GET",
            &cfg.token,
            None,
        )
        .await;
    let stream = client
        .call(
            &cfg.server,
            &format!("/v/api/v1/stream/list/{}", guid),
            "GET",
            &cfg.token,
            None,
        )
        .await;

    let mut video_paths = Vec::new();
    let mut known_sub_paths = Vec::new();
    if let Ok(v) = &item_files {
        collect_item_files(v, media_guid, &mut video_paths);
    }
    if let Ok(v) = &stream {
        collect_stream_files(v, media_guid, &mut video_paths, &mut known_sub_paths);
    }
    dedup_paths(&mut video_paths);
    dedup_paths(&mut known_sub_paths);

    let media_guids: Vec<String> = media_guid
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| vec![s.to_string()])
        .unwrap_or_default();
    let media_res = client
        .call(
            &cfg.server,
            &format!("/v/api/v1/item/{}", guid),
            "DELETE",
            &cfg.token,
            Some(json!({
                "delete_file": 1,
                "media_guids": media_guids,
            })),
        )
        .await;

    let mut subtitle_candidates = Vec::new();
    for vp in &video_paths {
        subtitle_candidates.extend(subtitle_candidates_for_video(vp));
    }
    for sp in &known_sub_paths {
        if is_same_dir_same_prefix(sp, &video_paths) {
            subtitle_candidates.push(sp.clone());
        }
    }
    dedup_paths(&mut subtitle_candidates);

    let mut all_paths = video_paths.clone();
    all_paths.extend(subtitle_candidates.iter().cloned());
    dedup_paths(&mut all_paths);

    let file_report = delete_files_via_fnos(cfg, &all_paths).await;
    let (file_deleted, file_failed, file_error) = match file_report {
        Ok(r) => (r.deleted, r.failed, String::new()),
        Err(e) => (Vec::new(), Vec::new(), e),
    };

    let video_set: HashSet<&str> = video_paths.iter().map(String::as_str).collect();
    let sub_set: HashSet<&str> = subtitle_candidates.iter().map(String::as_str).collect();
    let mut video_deleted = media_res.is_ok();
    let mut subtitles_deleted = Vec::new();
    let mut subtitles_failed = Vec::new();
    for p in &file_deleted {
        if video_set.contains(p.as_str()) {
            video_deleted = true;
        } else if sub_set.contains(p.as_str()) {
            subtitles_deleted.push(p.clone());
        }
    }
    for (p, err) in &file_failed {
        if sub_set.contains(p.as_str()) {
            subtitles_failed.push(json!({ "path": p, "error": err }));
        }
    }

    let media_error = media_res.err().unwrap_or_default();
    let message = if video_deleted {
        if !file_error.is_empty() {
            format!("已删除源视频；字幕删除失败：{file_error}")
        } else if !subtitles_failed.is_empty() {
            "源视频已删除，部分字幕删除失败".to_string()
        } else {
            "已彻底删除 NAS 源视频及同名字幕".to_string()
        }
    } else if !media_error.is_empty() {
        format!("删除失败：{media_error}")
    } else {
        "删除失败".to_string()
    };

    Ok(json!({
        "ok": video_deleted,
        "video_deleted": video_deleted,
        "subtitles_deleted": subtitles_deleted,
        "subtitles_failed": subtitles_failed,
        "media_error": media_error,
        "file_delete_error": file_error,
        "message": message,
    }))
}

fn str_of(v: &Value, keys: &[&str]) -> String {
    keys.iter()
        .find_map(|k| v.get(*k).and_then(|x| x.as_str()))
        .unwrap_or("")
        .trim()
        .to_string()
}

fn find_array<'a>(v: &'a Value) -> Option<&'a Vec<Value>> {
    if let Some(a) = v.as_array() {
        return Some(a);
    }
    for key in ["data", "list", "files"] {
        if let Some(a) = v.get(key).and_then(|x| x.as_array()) {
            return Some(a);
        }
    }
    for key in ["data", "result"] {
        if let Some(obj) = v.get(key) {
            for sub in ["list", "files", "data"] {
                if let Some(a) = obj.get(sub).and_then(|x| x.as_array()) {
                    return Some(a);
                }
            }
        }
    }
    None
}

fn collect_item_files(v: &Value, media_guid: Option<&str>, out: &mut Vec<String>) {
    let Some(arr) = find_array(v) else {
        return;
    };
    let want = media_guid.map(str::trim).filter(|s| !s.is_empty());
    for it in arr {
        if let Some(s) = it.as_str() {
            let s = s.trim();
            if !s.is_empty() {
                out.push(s.to_string());
            }
            continue;
        }
        let mg = str_of(it, &["media_guid", "mediaGuid", "guid"]);
        if let Some(w) = want {
            if !mg.is_empty() && mg != w {
                continue;
            }
        }
        let path = str_of(
            it,
            &["path", "file_path", "filePath", "file", "full_path", "filepath"],
        );
        if !path.is_empty() {
            out.push(path);
        }
    }
}

fn collect_stream_files(
    v: &Value,
    media_guid: Option<&str>,
    video_paths: &mut Vec<String>,
    sub_paths: &mut Vec<String>,
) {
    let data = v.get("data").unwrap_or(v);
    let want = media_guid.map(str::trim).filter(|s| !s.is_empty());
    if let Some(files) = data.get("files").and_then(|x| x.as_array()) {
        for f in files {
            let mg = str_of(f, &["guid", "media_guid", "mediaGuid"]);
            if let Some(w) = want {
                if !mg.is_empty() && mg != w {
                    continue;
                }
            }
            let path = str_of(
                f,
                &["path", "file_path", "filepath", "full_path", "dir_path"],
            );
            let name = str_of(f, &["file_name", "filename", "name"]);
            let full = if !path.is_empty() {
                if path.ends_with('/') || path.ends_with('\\') {
                    format!("{path}{name}")
                } else {
                    path
                }
            } else if let Some(dir) = f.get("dir").and_then(|x| x.as_str()) {
                if !dir.is_empty() && !name.is_empty() {
                    format!("{}/{}", dir.trim_end_matches('/'), name)
                } else {
                    String::new()
                }
            } else {
                String::new()
            };
            if !full.is_empty() {
                video_paths.push(full);
            }
        }
    }
    if let Some(subs) = data.get("subtitle_streams").and_then(|x| x.as_array()) {
        for s in subs {
            let mg = str_of(s, &["media_guid", "mediaGuid"]);
            if let Some(w) = want {
                if !mg.is_empty() && mg != w {
                    continue;
                }
            }
            let path = str_of(s, &["filepath", "file_path", "path", "full_path"]);
            let name = str_of(s, &["origin_filename", "file_name", "filename", "name"]);
            let full = if !path.is_empty() {
                if path.ends_with('/') || path.ends_with('\\') {
                    format!("{path}{name}")
                } else {
                    path
                }
            } else {
                String::new()
            };
            if !full.is_empty() {
                sub_paths.push(full);
            }
        }
    }
}

fn normalize_nas_path(p: &str) -> String {
    let mut s = p.trim().replace('\\', "/");
    if !s.starts_with('/') {
        s.insert(0, '/');
    }
    s
}

fn split_nas_path(p: &str) -> (String, String) {
    let s = normalize_nas_path(p);
    match s.rsplit_once('/') {
        Some((dir, name)) => (
            if dir.is_empty() {
                "/".to_string()
            } else {
                dir.to_string()
            },
            name.to_string(),
        ),
        None => (String::new(), s),
    }
}

fn subtitle_candidates_for_video(video_path: &str) -> Vec<String> {
    let (dir, name) = split_nas_path(video_path);
    if dir.is_empty() || name.is_empty() {
        return Vec::new();
    }
    let stem = match name.rsplit_once('.') {
        Some((s, _)) if !s.is_empty() => s,
        _ => name.as_str(),
    };
    let dir = dir.trim_end_matches('/');
    let mut out = Vec::new();
    for ext in SUB_EXTS {
        out.push(format!("{dir}/{stem}.{ext}"));
        for lang in SUB_LANGS {
            out.push(format!("{dir}/{stem}.{lang}.{ext}"));
        }
    }
    out
}

fn is_same_dir_same_prefix(path: &str, video_paths: &[String]) -> bool {
    let (dir, name) = split_nas_path(path);
    if dir.is_empty() || name.is_empty() {
        return false;
    }
    for vp in video_paths {
        let (vdir, vname) = split_nas_path(vp);
        if vdir != dir {
            continue;
        }
        let stem = match vname.rsplit_once('.') {
            Some((s, _)) if !s.is_empty() => s,
            _ => vname.as_str(),
        };
        if name.len() > stem.len()
            && name
                .get(..stem.len())
                .map(|p| p.eq_ignore_ascii_case(stem))
                .unwrap_or(false)
            && name.as_bytes().get(stem.len()) == Some(&b'.')
        {
            return true;
        }
    }
    false
}

fn dedup_paths(paths: &mut Vec<String>) {
    let mut seen = HashSet::new();
    paths.retain(|p| seen.insert(p.clone()));
}

#[derive(Default)]
struct DeleteReport {
    deleted: Vec<String>,
    failed: Vec<(String, String)>,
}

async fn delete_files_via_fnos(cfg: &Config, paths: &[String]) -> Result<DeleteReport, String> {
    if paths.is_empty() {
        return Ok(DeleteReport::default());
    }
    if cfg.username.trim().is_empty() || cfg.password.is_empty() {
        return Err("未保存 NAS 账号密码，无法调用飞牛文件删除接口".into());
    }
    let mut ws = FnosWs::connect(&cfg.server).await?;
    ws.login(cfg.username.trim(), &cfg.password).await?;

    let mut by_dir: BTreeMap<String, Vec<String>> = BTreeMap::new();
    for p in paths {
        let (dir, name) = split_nas_path(p);
        if dir.is_empty() || name.is_empty() {
            continue;
        }
        by_dir.entry(dir).or_default().push(name);
    }

    let mut report = DeleteReport::default();
    let mut listings: HashMap<String, Option<Vec<String>>> = HashMap::new();
    for (dir, names) in by_dir {
        let listing = if let Some(cached) = listings.get(&dir) {
            cached.clone()
        } else {
            let r = ws.list_dir(&dir).await.ok();
            listings.insert(dir.clone(), r.clone());
            r
        };
        let base = dir.trim_end_matches('/');
        match listing {
            Some(existing) => {
                let existing_set: BTreeSet<String> = existing.into_iter().collect();
                let mut to_delete = Vec::new();
                for name in names {
                    if existing_set.contains(&name) {
                        to_delete.push(format!("{base}/{name}"));
                    } else if let Some(hit) = existing_set
                        .iter()
                        .find(|e| e.as_str().eq_ignore_ascii_case(&name))
                    {
                        to_delete.push(format!("{base}/{hit}"));
                    }
                }
                for p in to_delete {
                    match ws.remove_files(std::slice::from_ref(&p)).await {
                        Ok(()) => report.deleted.push(p),
                        Err(e) => report.failed.push((p, e)),
                    }
                }
            }
            None => {
                let full: Vec<String> = names
                    .into_iter()
                    .map(|n| format!("{base}/{n}"))
                    .collect();
                if ws.remove_files(&full).await.is_ok() {
                    report.deleted.extend(full);
                } else {
                    // 目录列举失败时逐个尝试；不存在的字幕后缀直接忽略接口报错。
                    for p in full {
                        if ws.remove_files(std::slice::from_ref(&p)).await.is_ok() {
                            report.deleted.push(p);
                        }
                    }
                }
            }
        }
    }
    Ok(report)
}

struct FnosWs {
    ws: tokio_tungstenite::WebSocketStream<
        tokio_tungstenite::MaybeTlsStream<tokio::net::TcpStream>,
    >,
    sign_key: Option<Vec<u8>>,
    back_id: String,
    counter: u64,
}

impl FnosWs {
    async fn connect(server: &str) -> Result<Self, String> {
        let base = server.trim().trim_end_matches('/');
        let ws_base = if let Some(rest) = base.strip_prefix("https://") {
            format!("wss://{rest}")
        } else if let Some(rest) = base.strip_prefix("http://") {
            format!("ws://{rest}")
        } else {
            format!("ws://{base}")
        };
        let url = format!("{ws_base}/websocket?type=main");
        let tls = native_tls::TlsConnector::builder()
            .danger_accept_invalid_certs(true)
            .build()
            .map_err(|e| format!("初始化 TLS 失败: {e}"))?;
        let connector = tokio_tungstenite::Connector::NativeTls(tls);
        let (ws, _) =
            tokio_tungstenite::connect_async_tls_with_config(url.as_str(), None, false, Some(connector))
                .await
                .map_err(|e| format!("连接 fnOS WebSocket 失败: {e}"))?;
        Ok(Self {
            ws,
            sign_key: None,
            back_id: "0000000000000000".to_string(),
            counter: 0,
        })
    }

    fn next_reqid(&mut self) -> String {
        let secs = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);
        self.counter = self.counter.wrapping_add(1);
        let back = if self.back_id.len() == 16 {
            self.back_id.clone()
        } else {
            format!("{:0>16}", self.back_id)
        };
        let back: String = back.chars().take(16).collect();
        format!(
            "{:08x}{}{:04x}",
            secs & 0xffff_ffff,
            back,
            self.counter & 0xffff
        )
    }

    async fn send_text(&mut self, text: String) -> Result<(), String> {
        self.ws
            .send(tokio_tungstenite::tungstenite::Message::Text(text.into()))
            .await
            .map_err(|e| format!("发送 fnOS WebSocket 消息失败: {e}"))
    }

    async fn send_signed(&mut self, mut value: Value) -> Result<String, String> {
        let reqid = self.next_reqid();
        value["reqid"] = Value::String(reqid.clone());
        let json_str = serde_json::to_string(&value).map_err(|e| e.to_string())?;
        let req = value.get("req").and_then(|v| v.as_str()).unwrap_or("");
        let message = if let Some(key) = &self.sign_key {
            if !matches!(req, "encrypted" | "util.getSI" | "util.crypto.getRSAPub") {
                let sig = hmac_sha256_b64(key, json_str.as_bytes());
                format!("{sig}{json_str}")
            } else {
                json_str
            }
        } else {
            json_str
        };
        self.send_text(message).await?;
        Ok(reqid)
    }

    async fn recv_json(&mut self, timeout: Duration) -> Result<Value, String> {
        let deadline = tokio::time::Instant::now() + timeout;
        loop {
            let remaining = deadline.saturating_duration_since(tokio::time::Instant::now());
            if remaining.is_zero() {
                return Err("等待 fnOS WebSocket 响应超时".into());
            }
            let msg = tokio::time::timeout(remaining, self.ws.next())
                .await
                .map_err(|_| "等待 fnOS WebSocket 响应超时".to_string())?
                .ok_or_else(|| "fnOS WebSocket 连接已关闭".to_string())?
                .map_err(|e| format!("读取 fnOS WebSocket 消息失败: {e}"))?;
            match msg {
                tokio_tungstenite::tungstenite::Message::Text(t) => {
                    if let Ok(v) = serde_json::from_str::<Value>(t.as_str()) {
                        return Ok(v);
                    }
                }
                tokio_tungstenite::tungstenite::Message::Binary(b) => {
                    if let Ok(v) = serde_json::from_slice::<Value>(&b) {
                        return Ok(v);
                    }
                }
                tokio_tungstenite::tungstenite::Message::Ping(p) => {
                    let _ = self
                        .ws
                        .send(tokio_tungstenite::tungstenite::Message::Pong(p))
                        .await;
                }
                tokio_tungstenite::tungstenite::Message::Close(_) => {
                    return Err("fnOS WebSocket 连接已关闭".into());
                }
                _ => {}
            }
        }
    }

    async fn recv_matching(&mut self, reqid: &str, timeout: Duration) -> Result<Value, String> {
        let deadline = tokio::time::Instant::now() + timeout;
        loop {
            let remaining = deadline.saturating_duration_since(tokio::time::Instant::now());
            if remaining.is_zero() {
                return Err("等待 fnOS 响应超时".into());
            }
            let v = self.recv_json(remaining).await?;
            let rid = v.get("reqid").and_then(|x| x.as_str());
            if rid == Some(reqid)
                || (rid.is_none()
                    && (v.get("result").is_some()
                        || v.get("errno").is_some()
                        || v.get("files").is_some()
                        || v.get("pub").is_some()
                        || v.get("token").is_some()))
            {
                return Ok(v);
            }
        }
    }

    async fn request_unsigned(
        &mut self,
        req: &str,
        payload: Value,
        timeout: Duration,
    ) -> Result<Value, String> {
        let mut v = payload;
        v["req"] = Value::String(req.to_string());
        let reqid = self.send_signed(v).await?;
        self.recv_matching(&reqid, timeout).await
    }

    async fn login(&mut self, username: &str, password: &str) -> Result<(), String> {
        let r = self
            .request_unsigned(
                "util.crypto.getRSAPub",
                json!({}),
                Duration::from_secs(8),
            )
            .await?;
        let pub_key = r
            .get("pub")
            .and_then(|v| v.as_str())
            .ok_or("fnOS 未返回 RSA 公钥")?;
        let si = match r.get("si") {
            Some(Value::String(s)) => s.clone(),
            Some(Value::Number(n)) => n.to_string(),
            _ => String::new(),
        };
        if si.is_empty() {
            return Err("fnOS 未返回 si".into());
        }
        let key = random_alnum(32);
        let iv: [u8; 16] = rand::random();
        let reqid = self.next_reqid();
        let login_payload = json!({
            "reqid": reqid,
            "user": username,
            "password": password,
            "stay": false,
            "deviceType": "Browser",
            "deviceName": "Windows-Google Chrome",
            "req": "user.login",
            "si": si,
        });
        let json_str = serde_json::to_string(&login_payload).map_err(|e| e.to_string())?;
        let aes = aes_cbc_encrypt(key.as_bytes(), &iv, json_str.as_bytes())?;
        let rsa = rsa_encrypt(pub_key, key.as_bytes())?;
        let enc = json!({
            "req": "encrypted",
            "iv": base64::engine::general_purpose::STANDARD.encode(iv),
            "rsa": base64::engine::general_purpose::STANDARD.encode(rsa),
            "aes": base64::engine::general_purpose::STANDARD.encode(aes),
        });
        let enc_str = serde_json::to_string(&enc).map_err(|e| e.to_string())?;
        self.send_text(enc_str).await?;
        let resp = self.recv_matching(&reqid, Duration::from_secs(12)).await?;
        if resp.get("result").and_then(|v| v.as_str()) != Some("succ") {
            return Err(format!("fnOS 系统登录失败: {resp}"));
        }
        if resp.get("token").and_then(|v| v.as_str()).is_none() {
            if resp.get("isBindTwofaSecret").and_then(|v| v.as_bool()) == Some(true)
                || resp.get("isTwofaEnforced").and_then(|v| v.as_bool()) == Some(true)
            {
                return Err("NAS 账号开启了两步验证，无法自动登录删除文件".into());
            }
            return Err(format!("fnOS 系统登录未返回 token: {resp}"));
        }
        let secret = resp
            .get("secret")
            .and_then(|v| v.as_str())
            .ok_or("fnOS 系统登录未返回 secret")?;
        let secret_bytes = base64::engine::general_purpose::STANDARD
            .decode(secret)
            .map_err(|e| format!("secret base64 解码失败: {e}"))?;
        let decrypted = aes_cbc_decrypt(key.as_bytes(), &iv, &secret_bytes)?;
        self.sign_key = Some(decrypted);
        if let Some(b) = resp.get("backId").and_then(|v| v.as_str()) {
            if !b.is_empty() {
                self.back_id = b.to_string();
            }
        }
        Ok(())
    }

    async fn list_dir(&mut self, path: &str) -> Result<Vec<String>, String> {
        let reqid = self
            .send_signed(json!({ "req": "file.ls", "path": path }))
            .await?;
        let deadline = tokio::time::Instant::now() + Duration::from_secs(8);
        let mut names = Vec::new();
        loop {
            let remaining = deadline.saturating_duration_since(tokio::time::Instant::now());
            if remaining.is_zero() {
                return Err("file.ls 超时".into());
            }
            let v = self.recv_matching(&reqid, remaining).await?;
            if let Some(arr) = v.get("files").and_then(|x| x.as_array()) {
                for f in arr {
                    if let Some(name) = f.get("name").and_then(|x| x.as_str()) {
                        names.push(name.to_string());
                    }
                }
            }
            if v.get("result").is_some() || v.get("errno").is_some() {
                let failed = v.get("result").and_then(|x| x.as_str()) == Some("fail")
                    || v.get("errno").and_then(|x| x.as_i64()).unwrap_or(0) != 0;
                if failed {
                    return Err(format!("file.ls 失败: {v}"));
                }
                return Ok(names);
            }
        }
    }

    async fn remove_files(&mut self, paths: &[String]) -> Result<(), String> {
        if paths.is_empty() {
            return Ok(());
        }
        let reqid = self
            .send_signed(json!({
                "req": "file.rm",
                "files": paths,
                "moveToTrashbin": false,
            }))
            .await?;
        let deadline = tokio::time::Instant::now() + Duration::from_secs(10);
        loop {
            let remaining = deadline.saturating_duration_since(tokio::time::Instant::now());
            if remaining.is_zero() {
                return Err("file.rm 超时".into());
            }
            let v = self.recv_matching(&reqid, remaining).await?;
            if v.get("result").is_some() || v.get("errno").is_some() {
                let failed = v.get("result").and_then(|x| x.as_str()) == Some("fail")
                    || v.get("errno").and_then(|x| x.as_i64()).unwrap_or(0) != 0;
                if failed {
                    return Err(format!("file.rm 失败: {v}"));
                }
                return Ok(());
            }
        }
    }
}

fn random_alnum(len: usize) -> String {
    use rand::Rng as _;
    const CHARS: &[u8] = b"0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
    let mut rng = rand::rng();
    (0..len)
        .map(|_| CHARS[rng.random_range(0..CHARS.len())] as char)
        .collect()
}

fn aes_cbc_encrypt(key: &[u8], iv: &[u8], plain: &[u8]) -> Result<Vec<u8>, String> {
    use cbc::cipher::{block_padding::Pkcs7, BlockEncryptMut, KeyIvInit};
    let enc = cbc::Encryptor::<aes::Aes256>::new_from_slices(key, iv)
        .map_err(|e| format!("AES 初始化失败: {e}"))?;
    Ok(enc.encrypt_padded_vec_mut::<Pkcs7>(plain))
}

fn aes_cbc_decrypt(key: &[u8], iv: &[u8], cipher: &[u8]) -> Result<Vec<u8>, String> {
    use cbc::cipher::{block_padding::Pkcs7, BlockDecryptMut, KeyIvInit};
    let dec = cbc::Decryptor::<aes::Aes256>::new_from_slices(key, iv)
        .map_err(|e| format!("AES 初始化失败: {e}"))?;
    dec.decrypt_padded_vec_mut::<Pkcs7>(cipher)
        .map_err(|e| format!("AES 解密失败: {e}"))
}

fn rsa_encrypt(pem: &str, plain: &[u8]) -> Result<Vec<u8>, String> {
    use rsa::pkcs8::DecodePublicKey;
    use rsa::{Pkcs1v15Encrypt, RsaPublicKey};
    let key = RsaPublicKey::from_public_key_pem(pem)
        .map_err(|e| format!("解析 RSA 公钥失败: {e}"))?;
    let mut rng = rand_core::OsRng;
    key.encrypt(&mut rng, Pkcs1v15Encrypt, plain)
        .map_err(|e| format!("RSA 加密失败: {e}"))
}

fn hmac_sha256_b64(key: &[u8], msg: &[u8]) -> String {
    use hmac::{Hmac, Mac};
    use sha2::Sha256;
    let mut mac = <Hmac<Sha256> as Mac>::new_from_slice(key).expect("HMAC 密钥长度任意");
    mac.update(msg);
    let out = mac.finalize().into_bytes();
    base64::engine::general_purpose::STANDARD.encode(out)
}
