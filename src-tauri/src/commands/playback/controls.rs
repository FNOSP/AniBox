//! 播放器停止、内嵌窗取消与 mpv 遥控（暂停/全屏/跳转/音量/倍速/切集/播单）命令。

#[cfg(not(feature = "store"))]
use crate::duanju;
use crate::{libmpv, mpv_integrated, nas_duanju, player, AppState};
use serde_json::{json, Value};
use tauri::{AppHandle, State};

#[tauri::command]
pub async fn player_stop(app: AppHandle, state: State<'_, AppState>) -> Result<(), String> {
    // [lc-2123] 停止播放即清空短剧连播队列：否则用户关掉短剧后去看飞牛/云盘，
    // mpv 的 time-pos 观察回调仍会拿旧短剧的（剧, 集）把**别人的进度写进短剧历史**
    // （current_playing 会一直返回最后那部短剧）。必须在 stop 后立刻清。
    #[cfg(not(feature = "store"))]
    duanju::clear_auto_next();
    nas_duanju::clear_queue();
    // mpv：回 idle（实例保留）；PotPlayer：无 IPC，直接结束进程并补 ended 事件。
    player::stop_all(&app, &state, true).await;
    Ok(())
}

/// 软件内一体模式起播过渡幕点击右上角 ✕ 取消起播：中止交接、彻底关闭 mpv 进程并撤幕。
#[tauri::command]
pub async fn mpv_integrated_cancel(app: AppHandle, state: State<'_, AppState>) -> Result<(), String> {
    mpv_integrated::abort_enter(&app, None, "user-cancel");
    if let Some(m) = state.mpv.lock().await.take() {
        tauri::async_runtime::spawn(async move {
            m.shutdown().await;
        });
    }
    Ok(())
}

#[tauri::command]
pub async fn mpv_toggle_pause(state: State<'_, AppState>) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.command(json!(["cycle", "pause"])).await?;
    }
    Ok(())
}

/// [lc-093] App 形态（内嵌小窗 / 全页全屏）→ mpv 的 `fullscreen` 属性镜像。
/// uosc 用它当底栏双形态判据（小窗只留 播放暂停+上下一集 | 时间 | 全屏；全屏保持原样）。
#[tauri::command]
pub async fn mpv_set_ui_fullscreen(state: State<'_, AppState>, on: bool) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.set_ui_fullscreen(on).await?;
    }
    Ok(())
}

#[tauri::command]
pub async fn mpv_seek(state: State<'_, AppState>, seconds: f64, absolute: bool) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        let mode = if absolute { "absolute" } else { "relative" };
        m.command(json!(["seek", seconds, mode])).await?;
    }
    Ok(())
}

/// [lc-085] 输入转发：视频是原生子窗（浮在 WebView 之上）且 libmpv 内嵌模式下 mpv 不自行
/// 接收鼠标/键盘（它建的嵌入子窗是 disabled 的）——鼠标事件由页面代收后经此命令转成 mpv 的
/// `mouse` / `keypress` 命令。uosc 底栏出现、左键暂停、右键菜单、滚轮音量、双击全屏全靠这条通道。
/// 坐标语义：相对视频窗客户区的**设备像素**（前端已按 dpr 换算）。
/// 按钮编码同 mpv：0=左 1=中 2=右；负数=释放（-1 左 / -2 中 / -3 右）；滚轮 3=上 4=下。
#[tauri::command]
pub async fn mpv_input(
    state: State<'_, AppState>,
    kind: String,
    x: f64,
    y: f64,
    button: Option<i64>,
    key: Option<String>,
) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        let cmd = match kind.as_str() {
            "move" => json!(["mouse", x as i64, y as i64]),
            "button" | "wheel" => json!(["mouse", x as i64, y as i64, button.unwrap_or(0)]),
            "key" => json!(["keypress", key.unwrap_or_default()]),
            _ => return Ok(()),
        };
        if kind != "move" {
            libmpv::trace(&format!("input {} -> {:?}", kind, cmd)); // 低频事件留痕（move 太频繁不记）
        }
        // 鼠标位置偶发越界等返回非 success，属正常，不向页面冒错
        let _ = m.command(cmd).await;
    }
    Ok(())
}

#[tauri::command]
pub async fn mpv_set_volume(state: State<'_, AppState>, volume: f64) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.command(json!(["set_property", "volume", volume])).await?;
    }
    Ok(())
}

#[tauri::command]
pub async fn mpv_set_rate(state: State<'_, AppState>, rate: f64) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.command(json!(["set_property", "speed", rate])).await?;
    }
    Ok(())
}

/// [playlist] 下一集 / 上一集：直接操作 mpv 播放列表（uosc 底栏的「上一集/下一集」按钮
/// 走的就是 input.conf 里的 `playlist-prev`/`playlist-next`；这两个命令供手柄/页面调用）。
/// 单集场景下 mpv 的 playlist-next/prev 会返回 success 但不动作，属预期。
#[tauri::command]
pub async fn mpv_next_episode(state: State<'_, AppState>) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.command(json!(["playlist-next"])).await?;
    }
    Ok(())
}

#[tauri::command]
pub async fn mpv_prev_episode(state: State<'_, AppState>) -> Result<(), String> {
    let slot = state.mpv.lock().await;
    if let Some(m) = slot.as_ref() {
        m.command(json!(["playlist-prev"])).await?;
    }
    Ok(())
}

/// [playlist] 当前播放列表位置：`{ pos, count }`（pos 从 0 开始，-1 = 空闲）。
/// 前端/手柄可用于显示「第 N/M 集」或做边界判断。
#[tauri::command]
pub async fn mpv_playlist_info(state: State<'_, AppState>) -> Result<Value, String> {
    let slot = state.mpv.lock().await;
    let Some(m) = slot.as_ref() else {
        return Ok(json!({ "pos": -1, "count": 0 }));
    };
    let pos = m
        .command(json!(["get_property", "playlist-pos"]))
        .await
        .ok()
        .and_then(|v| v.get("data").and_then(|d| d.as_i64()))
        .unwrap_or(-1);
    let count = m
        .command(json!(["get_property", "playlist-count"]))
        .await
        .ok()
        .and_then(|v| v.get("data").and_then(|d| d.as_i64()))
        .unwrap_or(0);
    Ok(json!({ "pos": pos, "count": count }))
}


