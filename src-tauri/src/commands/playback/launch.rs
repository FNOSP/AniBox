//! 统一播放启动、页面内播源获取、清晰度与多版本热切换命令。

use super::playlist::{
    build_playlist_m3u, build_skip_metadata, build_skip_metadata_with_mal, playlist_episode_title,
    push_skip_metadata, resolve_play_guid, season_episode_values, strip_ext, video_folder_values,
    video_sort_key, PlaylistEntry,
};
use crate::{
    cloud_as_fn, danmaku_shim, emby_as_fn, fnapi, fnos_progress, history, libmpv, nas_service,
    player, potplayer_track, proxy, AppState,
};
use serde_json::{json, Value};
use tauri::{AppHandle, Emitter, Manager, State};

/// [lc-105] **页面内播放（B站/爱奇艺式真内嵌）**的直链 + 元信息。
/// 前端把返回的 url 直接喂给页面里的 `<video>` —— 视频成为 DOM 的一部分：
/// 随页面滚动/圆角/裁剪，HTML 控件随便盖，没有窗口套窗口、没有挖洞。
/// 代理吐的是标准 HTTP MP4 且支持 Range（lc-103 修好 guid 之后实测），浏览器可直接播。
/// 浏览器不支持的容器（MKV 等）由前端 onError 回退到 mpv 路径。
/// [lc-1943] 前端延迟采样落盘（`[lat]` 前缀）：会话失效探活等前端埋点写进 anibox.log。
#[tauri::command]
pub fn lat_trace(msg: String) {
    crate::libmpv::trace(&format!("[lat] {msg}"));
}

#[tauri::command]
pub async fn player_source(
    state: State<'_, AppState>,
    app: AppHandle,
    guid: String,
) -> Result<Value, String> {
    let mut cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录".into());
    }
    let res = resolve_play_guid(&app, &state, &mut cfg, &guid, None).await?;
    // [live] 直播直链不走 Go 代理（当前前端未使用本入口，仍保持一致语义）。
    let url = match res.live_url.clone() {
        Some(live) => live,
        None => {
            proxy::ensure(&cfg.proxy_path, &state.proxy_child).await?;
            proxy::play_url(&cfg, &res.play_guid)
        }
    };
    Ok(json!({
        "url": url,
        "guid": res.play_guid,
        "type": res.kind,
    }))
}

#[tauri::command]
pub async fn play_item(
    state: State<'_, AppState>,
    app: AppHandle,
    guid: String,
    media_guid: Option<String>,
    from_start: Option<bool>,
) -> Result<(), String> {
    /* [lc-2597] 网盘条目分流：**播放走既有 `cloud_play`**，用户要求
       「点击播放全部和现有的保持一致」—— 网盘播放本来就有三档画质决策
       （直链续签代理 / 本地 remux / 服务端转码）与续签重连，全部在 cloud_play 里，
       这里只把 guid 拆回 (provider, fileId) 转交。
       剧/季 guid 进来（用户在详情页点「播放」但拿的是剧级 guid）→ 取第一集转交；
       一集都没有则明确报错，不做静默失败。 */
    if let Some(parsed) = cloud_as_fn::parse(&guid) {
        use cloud_as_fn::CloudGuid;
        /* [lc-2601] 目标 = (provider, fileId)；同时带上**刮削好的展示标题**。
           用户报障「播放的标题变成源文件名」—— 原始文件名长这样：
             `[Nekomoe kissaten&LoliHouse] LIAR GAME - 01 [WebRip 1080p HEVC-10bit AAC ASSx2].mkv`
           要做的是把它换成「剧名 - S1E01: 集名」（与飞牛链路同口径）。 */
        let (provider, file_id, display) = match parsed {
            CloudGuid::File { provider, file_id } => {
                let d = cloud_as_fn::play_display_title(&provider, &file_id);
                (provider, file_id, d)
            }
            CloudGuid::Show { provider, title } | CloudGuid::Season { provider, title, .. } => {
                let (p, f) = cloud_as_fn::first_playable(&provider, &title)
                    .ok_or_else(|| format!("「{title}」在网盘里没有可播文件"))?;
                let d = cloud_as_fn::play_display_title(&p, &f);
                (p, f, d)
            }
            CloudGuid::Lib { .. } => return Err("这是媒体库，不是可播放条目".into()),
        };
        let name = cloud_as_fn::file_name(&provider, &file_id).unwrap_or_default();
        return crate::cloud::cloud_play(app, state, provider, file_id, name, None, display)
            .await
            .map(|_| ());
    }
    /* [lc-2614] 媒体服务器条目：走 `emby::play_item_titled`（与网盘页同一套取流实现，
       static 直连原文件 + X-Emby-Token 头 + 自签证书开关）。
       剧/季/电影 guid 进来时先取第一集；标题用「剧名 - S1E05: 集名」，
       不用 Emby 的 Episode.Name（实测常是原始文件名）。 */
    if let Some(parsed) = emby_as_fn::parse(&guid) {
        use emby_as_fn::EmbyGuid;
        let (account, file_id, display) = match parsed {
            EmbyGuid::File { account, item_id } => {
                let d = emby_as_fn::play_display_title(&account, &item_id).await;
                (account, item_id, d)
            }
            EmbyGuid::Show { account, item_id } | EmbyGuid::Season { account, item_id } => {
                let f = emby_as_fn::first_playable(&account, &item_id)
                    .await
                    .ok_or_else(|| "该作品在媒体服务器上没有可播文件".to_string())?;
                let d = emby_as_fn::play_display_title(&account, &f).await;
                (account, f, d)
            }
            EmbyGuid::Lib { .. } => return Err("这是媒体库，不是可播放条目".into()),
        };
        let name = emby_as_fn::file_name(&account, &file_id).await.unwrap_or_default();
        return crate::emby::play_item_titled(
            &app,
            &state,
            &account,
            &file_id,
            &name,
            display.as_deref(),
        )
        .await
        .map(|_| ());
    }
    let mut cfg = state.config.read().await.clone();
    if cfg.token.is_empty() {
        return Err("未登录".into());
    }

    // [lc-1551] 顺序重排：**mpv 先起来**，网络准备全部并行。
    //
    // 实测耗时（anibox.log）：launch 开始 → file-loaded 共 3.26s，而 mpv 自报的
    // 加载只用 292ms、spawn 只用 259ms ⇒ 约 3s 全花在「等网络」（resolve_play_guid
    // 要飞牛 API 往返解析出真正的 Episode guid；probe 要等 Go 代理给出可播流）。
    // 原实现把这些**串行放在启动 mpv 之前**，用户点击后要干等数秒才看到窗口。
    //
    // 现在：点击 → 立刻拉起 mpv 窗口（用户马上有反馈）→ 同时并行解析 guid /
    // 起代理 / 预检直链 → 全部就绪后 loadfile。失败则回滚（关掉刚起的空窗）。
    // 保留 lc-109 的原意：失败仍给明确错误，而不是"开个空窗干等着"。
    let _ = app.emit("mpv-load", json!({ "phase": "start" }));

    // [lc-1551] 阶段计时：每步都记一条，下次「还慢」时有数可查（不再靠猜）。
    let t_play = std::time::Instant::now();
    let stage = |name: &str| {
        libmpv::trace(&format!("[play/stage] {name} @ {}ms", t_play.elapsed().as_millis()));
    };

    // ① [lc-1559] **先解析，再启动 mpv（URL 直接放进命令行）**——起播零 IPC 依赖。
    //
    // 为什么不再"先起窗口再 loadfile"：实测（stage 日志）mpv 启动/加载头几秒内
    // 事件循环被脚本、滤镜、D3D 初始化占住，**任何经 IPC 发送的命令都会卡到秒级**
    // （loadfile/no-reply 写管道也会阻塞）——这是 mpv --input-ipc-server 的固有行为，
    // 不是我们锁的问题（换 spawn_blocking 也一样卡）。
    //
    // 原项目（主仓库 mpv.ts）本来就是**先拼好 M3U8 播放列表、再把文件路径交给 mpv
    // 启动参数**——mpv 一启动就开始播，全程不依赖 IPC。本仓库 lc-106 改独立窗口时
    // 引入了"先 idle 启动 + IPC loadfile"的形态，正是本次一系列起播卡顿的根源。
    //
    // 现在回归主仓库形态：
    //   解析 guid（飞牛 API）→ 写单条目 M3U8（#EXTINF 标题 → media-title → 弹幕链）
    //   → mpv 命令行直接带该 M3U8 ⇒ 窗口出现即开始加载，无 idle 空窗。
    let res = resolve_play_guid(&app, &state, &mut cfg, &guid, media_guid.as_deref()).await?;
    stage("guid-resolved");
    // [live] 直播直链：不经 Go 代理，也不回传进度（直播没有 media_guid/duration）。
    let is_live = res.live_url.is_some();
    if is_live {
        fnos_progress::begin("", "");
    } else {
        // [progress] 起播即记住这一集的流 guid：首帧进度回传时无需再发一次 play/info。
        fnos_progress::remember(fnos_progress::PlayMeta {
            item_guid: res.play_guid.clone(),
            media_guid: res.media_guid.clone(),
            video_guid: res.video_guid.clone(),
            audio_guid: res.audio_guid.clone(),
            subtitle_guid: res.subtitle_guid.clone(),
        });
        // 退出兜底跟踪器：series guid = 本地历史记录键（下面 history::record 用的同一个 guid）。
        //
        // [speed] 同时算一个**剧级倍速键**（与 history 去重键同一套规则）：
        // 同一部剧的所有集共用一个键 → 任意一集调的倍速，切到同剧其它集沿用；
        // 换剧则用该剧自己的记录（无记录回 1.0）。拿不到剧级标识（直播 / 本地文件 /
        // 在线源）时为空串 → playback_speed 不持久化，保持 1.0。
        //   · guid 用 play/info 解析出的实际条目 guid（电影 = 自身）；
        //   · title 只取「剧名」层级（tv_title → 顶层 media_title），绝不用集标题 ——
        //     否则同剧各集会被拆成不同键，又退回「按集」。
        let speed_key = if !res.series_guid.is_empty() {
            // 有剧级 guid（跨季同一部剧）→ 最精确的剧级键。
            format!("series:{}", res.series_guid)
        } else {
            history::series_key_from_parts(
                &res.play_guid,
                &res.parent_guid,
                &res.kind,
                &res.tmdb_id,
                &res.bgm_id,
                if !res.tv_title.is_empty() {
                    &res.tv_title
                } else {
                    &res.media_title
                },
            )
        };
        fnos_progress::begin_with_speed_key(&guid, &res.play_guid, &speed_key);
    }
    let direct_url = if let Some(live) = res.live_url.clone() {
        live
    } else {
        // 同步缓存最新 NAS 增强服务配置，供 127.0.0.1:22347 本地服务在 mpv 切集/加载时读取 NAS 片头片尾
        nas_service::cache_runtime_config(&cfg);
        // 起播前幂等确保纯 Rust 弹幕本地服务（127.0.0.1:22347）与最新配置已就绪，
        // 避免 mpv Lua 自动补源时连不上或读到过期配置。
        let _ = danmaku_shim::write_danmu_config(&cfg);
        let _ = danmaku_shim::ensure(&cfg.mpv_path, &state.danmaku_child, "rust").await;
        proxy::ensure(&cfg.proxy_path, &state.proxy_child).await?;
        stage("proxy-ready");
        proxy::play_url(&cfg, &res.play_guid)
    };

    let display_title: String = res
        .media_title
        .replace(['\u{300E}', '\u{300F}', '\u{300C}', '\u{300D}', '\u{3010}', '\u{3011}', '\u{3014}', '\u{3015}', '\u{300A}', '\u{300B}', '\u{3008}', '\u{3009}', '\u{201C}', '\u{201D}', '\u{0027}', '\u{2019}'], "")
        .trim()
        .to_string();

    // 播放列表：剧集 → 拉整季 `episode/list` 构建多条目列表；电影/单集/列表拉取失败 →
    // 回退单条目（行为与修复前一致，确保单集电影不受影响）。
    let (kind, _player_path) = player::resolve_player(&cfg)?;
    let mut entries: Vec<PlaylistEntry> = Vec::new();
    let mut start_index = 0usize;
    // [lc-1841/lc-2365] 起播集续播点，**优先级照参考实现**
    // （`Fntv-Plus/src/main/handlers/plugins/media.ts` 的「续播修复」段）：
    //   ① `play/info` 顶层 `ts` —— 被点击集的真实进度（服务端只在这里回填）；
    //   ② `episode/list` 每集的 `ts` —— 往往没回填（只有 watched 标记），仅作兜底；
    // 顺序反过来的话，列表里那条陈旧值会顶掉真实进度。
    let restart = from_start.unwrap_or(false);
    let mut resume_secs = 0.0f64;
    if !is_live {
        if restart {
            // 「从头开始播放」：先归零飞牛服务端播放进度（对齐网页端 POST /play/record ts=0），
            // 并强制本地起播位置为 0，避免后续 episode/list 旧进度顶回。
            let client = fnapi::new_client();
            let _ = client
                .call(
                    &cfg.server,
                    "/v/api/v1/play/record",
                    "POST",
                    &cfg.token,
                    Some(json!({
                        "media_guid": res.media_guid,
                        "item_guid": res.play_guid,
                        "ts": 0,
                    })),
                )
                .await;
            resume_secs = -1.0;
        } else {
            resume_secs = res.pos_secs;
            // 若已连接 AniBox NAS 增强服务并开启自动跳过片头，且当前为新集起播（进度 < 5s），
            // 快速拉取 NAS 本地片头分析结果并直接跳到片头结束点。
            if resume_secs < 5.0
                && res.kind == "Episode"
                && cfg.nas_service_enabled
                && cfg.nas_service_use_skip
                && cfg.nas_service_auto_skip_intro
            {
                if let Some(seg) = nas_service::fetch_segments_quick(&cfg, &res.play_guid).await {
                    if seg.intro_end > 5.0 && (seg.duration <= 0.0 || seg.intro_end < seg.duration * 0.5) {
                        libmpv::trace(&format!(
                            "[nas-skip] 命中 NAS 片头分段 [{:.1}s ~ {:.1}s]，自动从 {:.1}s 起播",
                            seg.intro_start, seg.intro_end, seg.intro_end
                        ));
                        resume_secs = seg.intro_end;
                    }
                }
            }
        }
    }
    if res.kind == "Episode" && !res.parent_guid.is_empty() {
        match season_episode_values(&cfg, &res.parent_guid).await {
            Ok(list) if list.len() > 1 => {
                for ep in &list {
                    let g = ep
                        .get("guid")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .trim()
                        .to_string();
                    if g.is_empty() {
                        continue;
                    }
                    // [lc-2365] 只在①取不到且非从头播放时才用列表里的 ts（见上方优先级说明）
                    if !restart && resume_secs <= 0.0 && (g == res.play_guid || g == guid) {
                        resume_secs = ep.get("ts").and_then(|v| v.as_f64()).unwrap_or(0.0);
                    }
                    // [title] 逐集字段兼容：飞牛 `episode/list` 各版本字段名不一致
                    // （snake_case / camelCase），集标题还可能只在 `name` / `file_name` 上。
                    // 取不到时按「缺省」处理：季号回落起播集的季号，集号/集名留空
                    // （宁可只显示剧名，也不要凭空造一个集号去喂 skip-metadata）。
                    let num_of = |keys: &[&str]| -> Option<i64> {
                        keys.iter().find_map(|k| {
                            ep.get(*k).and_then(|v| {
                                v.as_i64().or_else(|| {
                                    v.as_str().and_then(|s| s.trim().parse::<i64>().ok())
                                })
                            })
                        })
                    };
                    let se = num_of(&["season_number", "seasonNumber"]).unwrap_or(res.season);
                    let no = num_of(&["episode_number", "episodeNumber"]).unwrap_or(0);
                    let t = ["title", "name", "file_name", "fileName"]
                        .iter()
                        .find_map(|k| {
                            ep.get(*k)
                                .and_then(|v| v.as_str())
                                .map(str::trim)
                                .filter(|s| !s.is_empty())
                        })
                        .unwrap_or("")
                        .to_string();
                    let dur = ep
                        .get("duration")
                        .and_then(|v| v.as_f64())
                        .unwrap_or(0.0);
                    entries.push(PlaylistEntry {
                        guid: g,
                        title: playlist_episode_title(&res.tv_title, se, no, &t),
                        duration_secs: dur,
                        season: se,
                        episode: no,
                    });
                }
                // 定位被点击的那一集：play/info 返回的 guid 与 episode/list 的 guid 通常一致；
                // 两者任一命中即可。找不到就整季回退单集，避免"点了 A 却从第 1 集播"。
                match entries
                    .iter()
                    .position(|e| e.guid == res.play_guid)
                    .or_else(|| entries.iter().position(|e| e.guid == guid))
                {
                    Some(idx) => start_index = idx,
                    None => {
                        libmpv::trace("[playlist] 当前集不在 episode/list 中，回退单集播放");
                        entries.clear();
                    }
                }
            }
            Ok(_) => {}
            Err(e) => libmpv::trace(&format!("[playlist] 拉取整季集列表失败，回退单集: {e}")),
        }
    } else if res.kind == "Video" && !is_live {
        // [folder-playlist] 个人视频：把「当前文件所在文件夹」里的全部视频建成播放列表，
        // 当前文件定位到正确索引（可上下集切换）。修复前只把单个文件塞进播放器。
        match video_folder_values(&cfg, &res, &guid).await {
            Ok(list) if list.len() > 1 => {
                for it in &list {
                    let g = it
                        .get("guid")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .trim()
                        .to_string();
                    if g.is_empty() {
                        continue;
                    }
                    let t = strip_ext(&video_sort_key(it));
                    let dur = it.get("duration").and_then(|v| v.as_f64()).unwrap_or(0.0);
                    entries.push(PlaylistEntry {
                        guid: g,
                        // 个人视频没有季/集号：`playlist_episode_title("",0,0,名)` 只留文件名。
                        title: playlist_episode_title("", 0, 0, &t),
                        duration_secs: dur,
                        season: 0,
                        episode: 0,
                    });
                }
                match entries
                    .iter()
                    .position(|e| e.guid == res.play_guid)
                    .or_else(|| entries.iter().position(|e| e.guid == guid))
                {
                    Some(idx) => start_index = idx,
                    None => {
                        libmpv::trace("[playlist] 当前视频不在文件夹列表中，回退单集播放");
                        entries.clear();
                    }
                }
            }
            Ok(_) => {}
            Err(e) => libmpv::trace(&format!("[playlist] 拉取文件夹视频列表失败，回退单集: {e}")),
        }
    }
    let multi = entries.len() > 1;
    // [lc-2365] 走到这里说明整季列表没命中起播集（或本来就不是剧集）：resume_secs 已在
    // 上面用 `play/info` 顶层 ts 预置为本集进度，这里只兜「电影 / 单人视频」那条路径
    // ——它同样走 res.pos_secs，所以此处不再重复赋值，只保留一句可查的 trace。
    if !is_live && !restart && resume_secs <= 0.0 && res.pos_secs > 0.0 {
        resume_secs = res.pos_secs;
    }

    // 自带 mpv：多条目 M3U（自然顺序 + --playlist-start 定位），单条沿用原单条目 M3U8；
    // PotPlayer：一律播「点击集」的代理直链（relay 包可读名）。
    //
    // [lc-1751] 旧版在 PotPlayer 多集时把**本地 m3u 文件路径**交给 player::launch ——
    // launch_potplayer 会把它注册进本地 relay，relay 再拿 reqwest 去取 `C:\...\anibox-playlist.m3u`
    // 这种 Windows 路径 → reqwest URL 构建直接报错 → 每个请求都 502，PotPlayer 窗口报
    // 「服务已关闭或地址错误」（真机日志：19 连发 `转发失败 … builder error for url`）。
    // 对标原项目 Fntv-Plus potplayer.ts（lc-297）：PotPlayer 起播只带**单集** shim URL，
    // 其余集在窗口就绪后用 `/Current /add` 追加进面板（见下方 panel append），从不喂 m3u 文件。
    let mut playlist_start: Option<usize> = None;
    let url = if is_live {
        // [live] 直播：直链原样交给播放器（mpv 自己跟随 302 拉 HLS；
        // PotPlayer 由 player::launch 的 direct 分支跳过 relay）。
        direct_url.clone()
    } else if kind == "potplayer" {
        // [lc-1751] PotPlayer（单集/多集一致）：播「点击集」的代理直链（launch 内经 relay
        // 包可读名 URL）；整季面板其余集在起播后经 `/Current /add` 追加（见下方 panel append）。
        direct_url.clone()
    } else if multi {
        let path = std::env::temp_dir().join("anibox-playlist.m3u");
        let m3u = build_playlist_m3u(&cfg, &entries);
        std::fs::write(&path, m3u).map_err(|e| format!("写播放列表失败: {e}"))?;
        playlist_start = Some(start_index);
        path.to_string_lossy().to_string()
    } else {
        let m3u8_path = std::env::temp_dir().join("anibox-play.m3u8");
        let m3u8 = format!("#EXTM3U\n#EXTINF:-1,{}\n{}\n", display_title, direct_url);
        std::fs::write(&m3u8_path, m3u8).map_err(|e| format!("写播放列表失败: {e}"))?;
        m3u8_path.to_string_lossy().to_string()
    };
    stage(if multi { "playlist-prepared" } else { "url-prepared" });

    // ② 统一入口：mpv 内部复用会话/新建；PotPlayer 逐集拉起。
    let duration_secs = if res.duration_ms > 0 {
        res.duration_ms as f64 / 1000.0
    } else {
        0.0
    };
    // [lc-1751] PotPlayer 的 relay 可读名（PotPlayer 把 URL 末段当标题显示）：多集时用
    // 「剧名 - S01E03: 集标题」逐集形态（对标原项目 shim 名），其余沿用剧名。
    let player_title = if kind == "potplayer" && !is_live && multi {
        entries
            .get(start_index)
            .map(|e| e.title.clone())
            .unwrap_or_else(|| display_title.clone())
    } else {
        display_title.clone()
    };
    let delete_ctx = if cfg!(target_os = "windows")
        && cfg.player_kind.trim().eq_ignore_ascii_case("mpv-local")
        && !is_live
    {
        Some(player::DeleteContext {
            guid: res.play_guid.clone(),
            media_guid: res.media_guid.clone(),
            title: display_title.clone(),
        })
    } else {
        None
    };
    let launch_res = player::with_delete_context(
        delete_ctx,
        player::launch(
            &app,
            &state,
            &cfg,
            &url,
            &player_title,
            resume_secs,
            duration_secs,
            None,
            &[],
            playlist_start,
            is_live,
        ),
    )
    .await;
    stage("player-launched");

    // [lc-2304] 起播后异步查一次清晰度档位：多档才在 mpv 底栏显示切换按钮。
    // 放这里（launch 已返回）而不是起播前，避免多打一次网络往返拖慢起播；
    // 直播没有 quality 概念，跳过。
    if !is_live {
        player::spawn_push_qualities(&app, &cfg, &res.play_guid);
        player::spawn_push_versions(&app, &cfg, &res.play_guid, &res.media_guid);
    }

    // [lc-1615] 落一笔本机播放历史（观影记录页数据源）：走到这里 = 已解析出可播地址并
    // 交给播放器（URL 已在启动参数里，mpv 一启动即开始加载）。
    // [lc-1710] 先记录、后传播播放器错误：mpv 的 IPC 连接超时（mpv.rs）或 PotPlayer
    // 启动失败时，用户其实已经看到播放窗口/已起播，若因 `?` 提前返回就会丢记录 ——
    // 新规则要求「只要起播就必须有观影记录」，故此处不再受 launch 结果影响。
    history::record(
        &app,
        history::WatchRecord {
            // 条目 guid：仅用于回填对位/打开详情；去重由 history 内部按剧级 series_key 完成
            guid: guid.clone(),
            title: if !res.tv_title.is_empty() {
                res.tv_title.clone()
            } else if !res.ep_title.is_empty() {
                res.ep_title.clone()
            } else {
                res.media_title.clone()
            },
            episode: history::episode_label(res.season, res.episode),
            poster: res.poster.clone(),
            tmdb_id: res.tmdb_id.clone(),
            bgm_id: res.bgm_id.clone(),
            media_type: res.kind.clone(),
            played_at: history::now_ms(),
            source: "fnos".into(),
            source_name: String::new(),
            parent_guid: res.parent_guid.clone(),
            // [lc-1631] 起播时能拿到的真实字段：条目总时长。实际观看时长（watched_ms）
            // 要播完才知道 → 留 0，由前端会话计时在播放结束回填（record_watch_session）。
            duration_ms: res.duration_ms,
            watched_ms: 0,
            progress: 0.0,
            finished: false,
            ..Default::default()
        },
    );
    // 记录已落盘，再决定是否向调用方报播放器启动错误。
    launch_res?;

    // [lc-1751] PotPlayer 整季面板追加（对标 Fntv-Plus potplayer.ts populatePlaylistPanel，
    // lc-297）：起播只带点击集；窗口就绪后把其余集以可读名 relay URL 经 `/Current /add`
    // 追加进 PotPlayer 播放列表面板 —— 面板显示整季、本集播完由 PotPlayer 顺序连播。
    // 库内播放经 Go 代理自带鉴权（token 在 URL 里），relay 目标无需额外播放头。
    // 延时 + 代次号双保险：窗口未就绪时 /Current 会丢；用户已切下一部时追加必须放弃。
    if kind == "potplayer" && multi && !is_live {
        let pot_gen = player::potplayer_generation();
        if let Some(cur) = entries.get(start_index) {
            potplayer_track::update_initial_episode_meta(
                pot_gen,
                &cur.guid,
                &history::episode_label(cur.season, cur.episode),
                cur.duration_secs,
            );
        }
        let urls: Vec<String> = player::panel_append_order(entries.len(), start_index)
            .into_iter()
            .filter_map(|i| entries.get(i))
            .map(|e| {
                let upstream = proxy::play_url(&cfg, &e.guid);
                let id = player::relay_register(player::RelayTarget {
                    url: upstream.clone(),
                    headers: player::HttpHeaders::default(),
                });
                potplayer_track::register_episode(
                    pot_gen,
                    potplayer_track::PotEpisode {
                        relay_id: id.clone(),
                        upstream_url: upstream,
                        item_guid: e.guid.clone(),
                        display_stem: player::sanitize_display_name(&e.title),
                        episode_label: history::episode_label(e.season, e.episode),
                        duration_secs: e.duration_secs,
                    },
                );
                player::relay_url_named_ext(&id, &e.title, "mp4")
            })
            .collect();
        if !urls.is_empty() {
            crate::libmpv::trace(&format!(
                "[playlist] PotPlayer 面板追加安排：{} 集（点击集={}）",
                urls.len(),
                start_index
            ));
            player::schedule_potplayer_panel_append(
                _player_path.clone(),
                urls,
                pot_gen,
            );
        }
    }

    // [theintrodb] 真实接入：把「guid → TMDB/季/集」下发给 mpv 内的 smart_skip 脚本。
    //
    // 触发链：这里 `script-message skip-metadata` → `scripts/smart_skip/main.lua`
    // 的 `register_script_message('skip-metadata')` → 写入 `skip_meta_map` →
    // `file-loaded` 时 `load_server_config` 在飞牛无跳过数据的情况下调用
    // `try_theintrodb_fallback` → `api.get_theintrodb` 请求 v4 `/media?tmdb_id=...`。
    //
    // 整季播放列表一次下发全部集：mpv 自动切集时 `path` 变成下一条代理 URL，
    // Lua 按 guid 查表自然取到新一集的季集号，不会沿用上一集。
    // 失败安全：消息只是「尽力而为」，mpv 未就绪/已退出都只影响兜底，不影响播放。
    if kind == "mpv" && !is_live {
        let payload = build_skip_metadata(
            &res.tmdb_id,
            &res.play_guid,
            res.season,
            res.episode,
            &entries,
        );
        push_skip_metadata(&state, payload).await;

        // 后台异步补齐 AniSkip 所需的 MAL ID（以及无 TMDB 条目时顺带尝试桥接 TMDB ID），
        // 不阻塞起播；命中后再次推送 skip-metadata，唤醒 smart_skip 的 AniSkip/TheIntroDB 兜底。
        let app_skip = app.clone();
        let tmdb_orig = res.tmdb_id.clone();
        let bgm_orig = res.bgm_id.clone();
        let play_guid = res.play_guid.clone();
        let season_no = res.season;
        let ep_no = res.episode;
        let is_movie = res.kind == "Movie";
        let play_title = if !res.tv_title.is_empty() {
            res.tv_title.clone()
        } else {
            res.media_title.clone()
        };
        let entries_bg = entries.clone();
        tokio::spawn(async move {
            // 若已知 bgm_id，先取 BGM 日文原名提高 AniList/Fribb 桥接命中率
            let mut orig_title = String::new();
            if let Ok(bid) = bgm_orig.trim().parse::<i64>() {
                if bid > 0 {
                    if let Ok(sub) = crate::bgm::bgm_subject(bid).await {
                        orig_title = sub
                            .get("name")
                            .and_then(|x| x.as_str())
                            .unwrap_or("")
                            .trim()
                            .to_string();
                    }
                }
            }
            let (mal_id, resolved_tmdb) = crate::anime_ids::resolve_skip_ids_for_play(
                &tmdb_orig,
                season_no,
                is_movie,
                &play_title,
                &orig_title,
            )
            .await;
            if mal_id > 0 || (tmdb_orig.trim().is_empty() && !resolved_tmdb.is_empty()) {
                let next_payload = build_skip_metadata_with_mal(
                    &resolved_tmdb,
                    mal_id,
                    &play_guid,
                    season_no,
                    ep_no,
                    &entries_bg,
                );
                if next_payload.is_object() {
                    let st = app_skip.state::<AppState>();
                    let session = st.mpv.lock().await.clone();
                    if let Some(m) = session {
                        m.command_no_reply(json!([
                            "script-message",
                            "skip-metadata",
                            next_payload.to_string()
                        ]))
                        .await;
                    }
                }
            }
        });
    }

    // ③ [lc-1557] probe 只在后台跑，**不挡起播**。
    //
    // probe 会对代理直链发一次真实 GET —— NAS/网络慢时要等 20s（reqwest 超时上限），
    // 期间用户对着 idle 品牌页干等。现在 loadfile 的入口是**本地 m3u8 文件**（秒开），
    // mpv 打开内层直链失败时本就会走 end-file error → 我们已有的错误展示链路，
    // probe 的"提前报错"价值不再值得它挡路。
    //
    // 两条路谁先到都行：probe 若先于 mpv 发现代理 500，照样把代理给的明确文案 emit 给前端。
    // [live] 直播不预检：源是持续流/302 网关，GET 预检没有意义，还可能误报错误。
    if !is_live {
        let probe_url = direct_url.clone();
        let app2 = app.clone();
        tokio::spawn(async move {
            if let Err(e) = proxy::probe(&probe_url).await {
                libmpv::trace(&format!("[probe] 直链预检失败: {e}"));
                let _ = app2.emit(
                    "mpv-load",
                    json!({ "phase": "error", "error": format!("直链预检失败：{e}") }),
                );
            }
        });
    }
    stage("probe-spawned");

    // 在线源站点头的清理由 player::launch 的复用分支负责（fire-and-forget），这里不再直接操作会话。
    Ok(())
}

// [lc-100] 自绘浮层控制条（bar.html / playerbar 窗口）已**整体删除**。
// 它从 lc-090 起就默认关闭且架构上无法被唤起（视频区内鼠标归 mpv），属于纯死代码：
// 一个额外窗口 + 一个额外页面 + 一条懒创建路径，还曾经自己冒出来（lc-090 的 bug）。
// 底栏统一由 mpv 原生 uosc 提供；需要的话从 git 历史里取回（lc-099 之前的版本）。

/// [lc-2305] 切换清晰度（照抄 FlyNarwhal 的 switchURL 流程）。
///
/// 由前端收到 `anibox-quality-switch` 事件后调用 —— 必须走普通命令线程，
/// 不能在上面的 mpv IPC 读线程里做（要发多条 IPC 命令等回包，自己等自己会死锁）。
///
/// `height = 0` 或等于最高档 → 回原始文件直读（不触发转码）；
/// 其它档 → 建 HLS 转码会话，拿到 play_link 后 loadfile。
#[tauri::command]
pub async fn apply_quality_switch(
    app: AppHandle,
    state: State<'_, AppState>,
    height: i64,
) -> Result<(), String> {
    let cfg = state.config.read().await.clone();
    // [lc-2307] 诊断：确认命令真的被调用、以及 meta 查得怎样
    libmpv::trace(&format!("[quality] apply_quality_switch 被调用 height={height}"));
    // 当前正在播的条目 guid（切换后要重新打开同一条）
    let item_guid = match fnos_progress::current_meta() {
        Some(m) => {
            libmpv::trace(&format!(
                "[quality] current_meta 命中 item_guid={} media_guid={} video_guid={}",
                m.item_guid, m.media_guid, m.video_guid));
            m.item_guid
        }
        None => {
            libmpv::trace("[quality] current_meta 返回 None → 无法切换");
            return Err("当前没有可切换的播放会话".into());
        }
    };

    // 记住当前位置：切档要重新 loadfile，不能把进度丢掉。
    // 直接从 mpv 读（tracker 里的 pos 是异步回传的，可能滞后几百毫秒）。
    let (pos, dur) = {
        let sess = {
            let slot = state.mpv.lock().await;
            slot.as_ref().cloned()
        };
        match sess {
            Some(s) => {
                // [lc-2319] `command()` 回的是**整个响应对象**
                // `{"data":<值>,"error":"success","request_id":N}`，直接 `as_f64()`
                // 永远拿到 None → pos/dur 恒为 0 → 切档重新 loadfile 时
                // `resume=0 dur=0`（实测日志正是这个），用户看到「切完画质从头播」。
                // 必须取 `.data`（lc-2314 修 media-title 时踩过同一个坑）。
                let get_num = |v: Value| -> f64 {
                    v.get("data").and_then(|d| d.as_f64()).unwrap_or(0.0)
                };
                let pos = s
                    .command(json!(["get_property", "time-pos"]))
                    .await
                    .map(get_num)
                    .unwrap_or(0.0);
                let dur = s
                    .command(json!(["get_property", "duration"]))
                    .await
                    .map(get_num)
                    .unwrap_or(0.0);
                crate::libmpv::trace(&format!(
                    "[quality] 记住当前位置 pos={pos:.1}s dur={dur:.1}s（切档后 resume）"
                ));
                (pos, dur)
            }
            None => (0.0, 0.0),
        }
    };

    let (url, need_reload) =
        player::switch_quality(&app, &state, &cfg, &item_guid, height, pos).await?;

    if need_reload {
        // [lc-2313] 切档要**沿用当前标题**：传空串会把 force-media-title 设成
        // ""，mpv 随即退回用 URL 当标题 → 标题变成一长串
        // 「100.66.1.2:17777&cookie=Trim-MC-token=...」（实测就是这个乱码）。
        let cur_title = {
            let slot = state.mpv.lock().await;
            match slot.as_ref() {
                Some(sess) => sess
                    .command(json!(["get_property", "media-title"]))
                    .await
                    .ok()
                    // [lc-2314] command() 回的是整个响应对象
                    // {"data":"标题","error":"success","request_id":N}，
                    // 直接 as_str() 永远是 None → 标题被写成空串 → mpv 用 URL 当标题。
                    // 必须取 .data。
                    .and_then(|v| {
                        v.get("data")
                            .and_then(|d| d.as_str())
                            .map(str::to_string)
                    })
                    .unwrap_or_default(),
                None => String::new(),
            }
        };
        // 换流（直链 ↔ 转码）：必须重新 loadfile，resume 用当前位置。
        player::launch(
            &app,
            &state,
            &cfg,
            &url,
            &cur_title,
            pos,
            dur,
            None,
            &[],
            None,
            false,
        )
        .await?;
    } else {
        // [lc-2307] 原地换档（media.resetQuality）：同一个 m3u8，服务端已换参数。
        // 飞鲸也是只更新状态、不重开流 —— reload 反而会打断播放并丢缓冲。
        libmpv::trace("[quality] 原地换档完成（不重开流）");
    }

    // 切完把当前档位写回（底栏图标/tooltip 跟着变）
    let sess = {
        let slot = state.mpv.lock().await;
        slot.as_ref().cloned()
    };
    if let Some(sess) = sess {
        let _ = sess
            .command_no_reply(json!(["set", "user-data/anibox/quality", height.to_string()]))
            .await;
    }
    // [lc-2310] 日志必须反映**实际走的路径**，不能按 height 瞎猜 ——
    // 上一版这里写 height<=0 判"原画直读"，导致用户点 540 也打印
    // 「已切到 540p（HLS 转码）」，而真正执行的是原画分支，排查时被这条
    // 假日志带偏了一整轮。
    libmpv::trace(&format!(
        "[quality] 切换流程结束 height={height} reload={need_reload}（{}）",
        if need_reload { "已重新起播" } else { "原地生效" }
    ));
    Ok(())
}

/// 播放器底栏「切换版本」命令（由前端收到 `anibox-version-switch` 事件后调用）：
/// 按选中的 `media_guid` 重新调用飞牛 `play/info` 绑定新版本流，保留当前播放进度原位续播，
/// 并同步刷新清晰度档位与底栏选中态。
#[tauri::command]
pub async fn apply_version_switch(
    app: AppHandle,
    state: State<'_, AppState>,
    media_guid: String,
) -> Result<(), String> {
    let target_mg = media_guid.trim().to_string();
    if target_mg.is_empty() {
        return Err("缺少目标版本 media_guid".into());
    }
    let mut cfg = state.config.read().await.clone();
    let meta = fnos_progress::current_meta().ok_or_else(|| "当前没有可切换版本的播放会话".to_string())?;
    let item_guid = meta.item_guid.clone();
    if meta.media_guid == target_mg {
        libmpv::trace(&format!("[version] 目标版本与当前一致，跳过重复切换 media_guid={target_mg}"));
        return Ok(());
    }
    libmpv::trace(&format!(
        "[version] apply_version_switch item_guid={item_guid} {} -> {target_mg}",
        meta.media_guid
    ));

    // 读取当前播放进度与标题，切版本后无缝续播
    let (pos, dur, cur_title) = {
        let sess = {
            let slot = state.mpv.lock().await;
            slot.as_ref().cloned()
        };
        match sess {
            Some(s) => {
                let get_num = |v: Value| -> f64 {
                    v.get("data").and_then(|d| d.as_f64()).unwrap_or(0.0)
                };
                let pos = s
                    .command(json!(["get_property", "time-pos"]))
                    .await
                    .map(get_num)
                    .unwrap_or(0.0);
                let dur = s
                    .command(json!(["get_property", "duration"]))
                    .await
                    .map(get_num)
                    .unwrap_or(0.0);
                let title = s
                    .command(json!(["get_property", "media-title"]))
                    .await
                    .ok()
                    .and_then(|v| v.get("data").and_then(|d| d.as_str()).map(str::to_string))
                    .unwrap_or_default();
                let _ = s
                    .command_no_reply(json!(["show-text", "正在切换版本…", "2500"]))
                    .await;
                (pos, dur, title)
            }
            None => (0.0, 0.0, String::new()),
        }
    };

    // 绑定新版本 media_guid 到飞牛服务端 play/info
    let res = resolve_play_guid(&app, &state, &mut cfg, &item_guid, Some(&target_mg)).await?;
    fnos_progress::remember(fnos_progress::PlayMeta {
        item_guid: res.play_guid.clone(),
        media_guid: res.media_guid.clone(),
        video_guid: res.video_guid.clone(),
        audio_guid: res.audio_guid.clone(),
        subtitle_guid: res.subtitle_guid.clone(),
    });

    proxy::ensure(&cfg.proxy_path, &state.proxy_child).await?;
    let base_url = proxy::play_url(&cfg, &res.play_guid);
    let url = format!("{base_url}&ver={}", urlencoding::encode(&target_mg));
    let title = if !cur_title.is_empty() {
        cur_title
    } else {
        res.media_title.clone()
    };

    player::launch(
        &app,
        &state,
        &cfg,
        &url,
        &title,
        pos,
        dur,
        None,
        &[],
        None,
        false,
    )
    .await?;

    let sess = {
        let slot = state.mpv.lock().await;
        slot.as_ref().cloned()
    };
    if let Some(sess) = sess {
        let _ = sess
            .command_no_reply(json!(["set", "user-data/anibox/version", target_mg.clone()]))
            .await;
        let _ = sess
            .command_no_reply(json!(["set", "user-data/anibox/quality", "0"]))
            .await;
        let _ = sess
            .command_no_reply(json!(["show-text", "已切换版本", "2500"]))
            .await;
    }
    // 切换版本后刷新清晰度档位与版本选中状态
    player::spawn_push_qualities(&app, &cfg, &res.play_guid);
    player::spawn_push_versions(&app, &cfg, &res.play_guid, &res.media_guid);
    libmpv::trace(&format!(
        "[version] 切换完成 item_guid={} media_guid={} resume={pos:.1}s",
        res.play_guid, res.media_guid
    ));
    Ok(())
}
