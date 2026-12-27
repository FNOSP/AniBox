//! mpv 命名管道 / Unix Socket Peek 门控读行、观察属性表与 MpvSession 结构定义。

use serde_json::Value;
use std::collections::HashMap;
use std::io::Write;
use std::sync::atomic::AtomicU64;
use std::sync::{Arc, Mutex};
use tokio::sync::oneshot;

/// [lc-2233] mpv IPC 读线程是否「管道里有数据才读」。
///
/// **这是短剧不自动连播的根因修法。** mpv 的 IPC 句柄是 Windows **同步句柄**
/// （`std::fs::File`），内核会串行化同一句柄上的 I/O：读线程若长期挂在阻塞 `ReadFile`
/// 上（等下一个事件），任何 `WriteFile` 都要排在这条挂起的读之后。
///   · 播放中：`time-pos` 每 ~250ms 一个事件，等于不断给写开门 ⇒「命令能用但慢」；
///   · 播完停帧（`--keep-open=yes`）：事件流静止 ⇒ 写**永久卡住**，直到用户碰一下
///     窗口产生事件，积压的命令才一次性涌进 mpv。
/// 这就是用户报的「播完不自动切集，点一下控制栏中间按钮才开始播下一集」：
/// `[launch/step] 复用分支完成 4438ms/8612ms` 正是写管道被卡住的时长，mpv 日志里那批
/// `set/loadfile` 命令也恰好在他点击的同一毫秒才出现。
///
/// 双向对照已验证（`tests/spikes/lc2233_sync_pipe_stall.rs`）：
/// 挂起阻塞读 → 写 3s 超时未返回；Peek 门控读 → 写 5.6µs 返回。
pub(super) const IPC_PEEK_GATE: bool = true;

/// [lc-2233] Peek 门控轮询间隔（毫秒）。只在「管道为空」时才 sleep：
/// mpv 有事件时会被立刻读走（延迟 ≈ 0），空闲时最多多等这么久。
/// 取 8ms —— 比 `time-pos`（~250ms）密得多，用户感知不到；CPU 成本可忽略
/// （一次 PeekNamedPipe 是纯内核调用，不做数据拷贝）。
pub(super) const IPC_PEEK_IDLE_MS: u64 = 8;

/// [lc-2233] 在同步管道句柄上等「有数据可读」，并返回可读字节数。
///
/// 返回 `None` = 管道已断开（mpv 退出）；`Some(0)` = 暂时没数据（调用方稍后再问）。
/// Windows 走 `PeekNamedPipe`（不动数据、不产生挂起 I/O）；其它平台恒返回
/// `Some(1)`，让读线程退回阻塞读（Unix socket 无此串行化问题）。
// [lc-2456] 泛型参数适配两平台的 IpcStream：Windows 是命名管道 File，
// Linux/macOS 是 UnixStream —— 两者都支持 Read，门控读的语义各平台自洽。
#[cfg(target_os = "windows")]
pub(super) fn peek_available<S: std::os::windows::io::AsRawHandle>(file: &S) -> Option<usize> {
    use windows_sys::Win32::System::Pipes::PeekNamedPipe;
    let mut avail: u32 = 0;
    let ok = unsafe {
        PeekNamedPipe(
            file.as_raw_handle() as _,
            std::ptr::null_mut(),
            0,
            std::ptr::null_mut(),
            &mut avail,
            std::ptr::null_mut(),
        )
    };
    if ok == 0 {
        None // 管道断开 / 句柄失效 = mpv 已退出
    } else {
        Some(avail as usize)
    }
}

#[cfg(not(target_os = "windows"))]
pub(super) fn peek_available<S>(_file: &S) -> Option<usize> {
    Some(1) // 非 Windows：没有句柄串行化问题，直接阻塞读
}

/// [lc-2233] 从**读线程内部**往 IPC 写一行命令。
///
/// 读线程自己要写管道（标题回填、竖屏调窗、倍速同步、错误提示）。若这里阻塞，
/// 读线程就停止读取 → mpv 的回包堆积 → 写更堵，自锁。理论上有 `IPC_PEEK_GATE`
/// 之后不会再堵，但读线程是整条 IPC 的命脉，这里再加一道保险：
/// **写失败/阻塞都不抛错、不影响读循环**，最多丢一条非关键命令。
/// （`write_all` 走的是同步句柄，本次调用本身可能阻塞，所以先尽快释放锁；
/// 真正的阻塞风险由门控读消除，这里只保证「出错不炸读线程」。）
pub(super) fn write_from_reader(tx: &Arc<Mutex<Option<IpcStream>>>, line: &str) {
    let mut guard = match tx.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(), // 中毒也不放弃：写错一行远好过掐死读线程
    };
    if let Some(f) = guard.as_mut() {
        let _ = f.write_all(line.as_bytes());
        let _ = f.flush();
    }
}

/// [lc-2233] Peek 门控的逐行读取器（`for line in gated` / `gated.next()`）。
///
/// 与 `BufReader::lines()` 的区别：每次读之前先问「管道里有没有字节」，
/// 没有就 sleep 几毫秒再问 —— **绝不把 `read` 挂在一个异步才有数据的位置上**。
/// 这是修掉「同步管道句柄上挂起读阻塞同句柄写」的关键（见 `IPC_PEEK_GATE`）。
///
/// 退出条件：`PeekNamedPipe` 报管道断开（mpv 退出）或读到 0 字节 → 迭代结束。
///
/// 平台门控约束：Windows 上要求能取原始句柄（PeekNamedPipe 用），其它平台只需 Read+Send。
/// [lc-2456] 用 cfg 门控的辅助 trait 让 GatedLines 的各 impl 共用一份 bound，
/// 不必按平台复制整个实现体。
#[cfg(target_os = "windows")]
pub(super) trait GatePeek: std::io::Read + Send + std::os::windows::io::AsRawHandle {}
#[cfg(target_os = "windows")]
impl<T: std::io::Read + Send + std::os::windows::io::AsRawHandle> GatePeek for T {}

#[cfg(not(target_os = "windows"))]
pub(super) trait GatePeek: std::io::Read + Send {}
#[cfg(not(target_os = "windows"))]
impl<T: std::io::Read + Send> GatePeek for T {}

/// [lc-2456] `S` 适配两平台的 `IpcStream`（Windows=`File`、Linux/macOS=`UnixStream`），
/// 原先写死 `std::fs::File` 导致 unix 分支 E0308 编译失败（CI 挂、本地 Windows 构建看不见）。
pub(super) struct GatedLines<S: GatePeek> {
    file: S,
    buf: Vec<u8>,
    /// 已从管道读入但还没凑成完整行的原始字节（跨次拼接）。
    carry: Vec<u8>,
}

impl<S: GatePeek> GatedLines<S> {
    pub(super) fn new(file: S) -> Self {
        GatedLines {
            file,
            buf: vec![0u8; 64 * 1024],
            carry: Vec::new(),
        }
    }

    /// 从 `carry` 里切出一行（含 `\n` 的内容去掉换行符返回）。
    fn take_line(&mut self) -> Option<String> {
        let nl = self.carry.iter().position(|b| *b == b'\n')?;
        let mut line: Vec<u8> = self.carry.drain(..=nl).collect();
        if line.last() == Some(&b'\n') {
            line.pop();
        }
        if line.last() == Some(&b'\r') {
            line.pop();
        }
        Some(String::from_utf8_lossy(&line).into_owned())
    }
}

impl<S: GatePeek> Iterator for GatedLines<S> {
    type Item = std::io::Result<String>;

    fn next(&mut self) -> Option<Self::Item> {
        loop {
            if let Some(line) = self.take_line() {
                return Some(Ok(line));
            }
            // 门控：管道里没数据就不发 read（避免留下挂起的读把同句柄的写锁死）
            match peek_available(&self.file) {
                None => return None, // 管道断开 = mpv 退出
                Some(0) => {
                    if IPC_PEEK_GATE {
                        std::thread::sleep(std::time::Duration::from_millis(IPC_PEEK_IDLE_MS));
                        continue;
                    }
                }
                Some(_) => {}
            }
            match self.file.read(&mut self.buf) {
                Ok(0) => return None, // EOF
                Ok(n) => {
                    self.carry.extend_from_slice(&self.buf[..n]);
                    // 一次读进来可能包含多行：先切一行返回，剩下的留在 carry。
                    continue;
                }
                Err(e) if e.kind() == std::io::ErrorKind::Interrupted => continue,
                Err(e) => return Some(Err(e)),
            }
        }
    }
}

/// 观察 id ↔ 属性名（前端 switch 依赖这些 id；6=fullscreen 只用于镜像到 Tauri 窗口）
pub(super) const OBSERVED: [(u64, &str); 20] = [
    (1, "time-pos"),
    (2, "duration"),
    (3, "pause"),
    (4, "speed"),
    (5, "volume"),
    (6, "fullscreen"),
    // [lc-101] 加载/缓冲可见性：让页面能显示"缓冲中 / 空闲 / 播完"，而不是干等一个转圈
    (7, "paused-for-cache"),
    (8, "cache-buffering-state"),
    (9, "idle-active"),
    // [playlist] 当前播放列表位置/总数：整季播放列表下，前端与 uosc 都能据此显示「第 N/M 集」。
    (10, "playlist-pos"),
    (11, "playlist-count"),
    // [progress] 百分比进度（0..100，mpv 在时长已知后才会给出）：前端可直接用于展示/上报，
    // 但进度回传仍以 time-pos/duration 为准（percent-pos 在时长为 0 时是 null）。
    (12, "percent-pos"),
    // [progress] 当前播放条目的**完整 URL**：整季播放列表自动切集后，前端据此解析出
    // 「当前正在播的是哪一集（guid）」，把进度回传给飞牛对应的 item（旧项目同做法：
    // 从 `/api/v1/playvideo/<guid>` 的 URL 里取 guid）。
    // [fix] 必须观察 `path` 而不是 `filename`：`filename` 是 URL 的最后一段（basename），
    // `/api/v1/playvideo/` 前缀会被剥掉 → 解析永远为空（切集进度记到第一集上的根因）。
    // 参照随包 Lua 脚本 `fntv_nas_sub.lua` 也是用 `path` 匹配 `/playvideo/`。
    (13, "path"),
    // [lc-2124] 播放到结尾：`--keep-open=yes` 时 mpv **不会**发 end-file（文件没被关闭，
    // 只是停在最后一帧），只把 `eof-reached` 置 true。短剧连播必须挂这里 —— 之前挂在
    // end-file 上，实测端到端 0 次触发（用户「播完就不动」的根因）。
    (14, "eof-reached"),
    // [lc-2301] 短剧清晰度切换请求（modernz 底栏菜单写入，Rust 转成事件给前端重播）。
    // 独立 id：不并进上面的 match 分支，读一次就清空（见下面的处理块）。
    (15, "user-data/anibox/quality-request"),
    // 软件内一体模式：右上角 ✕ / q 触发原地退播回主窗（不杀进程，热驻留）。
    (16, "user-data/anibox/integrated-exit"),
    // 播放器「弹幕配置」菜单切换「自建源多元聚合」→ 宿主持久化并通知设置页同步。
    (17, "user-data/anibox/danmu-multi-aggregate"),
    // 播放器「弹幕聚合设置」菜单更新平台白名单（逗号分隔）。
    (18, "user-data/anibox/danmu-multi-platforms"),
    // 播放器「弹幕聚合设置」菜单更新单集条数上限。
    (19, "user-data/anibox/danmu-multi-max-count"),
    // 播放器底栏「版本」菜单切换视频版本请求（写入目标 media_guid，读一次即清空）。
    (20, "user-data/anibox/version-request"),
];

/// [lc-2301] 「短剧清晰度切换请求」的观察 id（与 OBSERVED 里的条目对应）。
/// 单独抽成常量：处理块在 match 之外（读一次就清空，避免属性回抛重复触发）。
pub(super) const QUALITY_REQUEST_ID: u64 = 15;
/// 软件内一体模式退播请求观察 id（读一次就清空）。
pub(super) const INTEGRATED_EXIT_ID: u64 = 16;
/// 播放器内切换「自建源多元聚合」观察 id（读一次就清空）。
pub(super) const DANMU_MULTI_AGGREGATE_ID: u64 = 17;
/// 播放器内更新「多元聚合平台」观察 id（读一次就清空）。
pub(super) const DANMU_MULTI_PLATFORMS_ID: u64 = 18;
/// 播放器内更新「单集聚合上限」观察 id（读一次就清空）。
pub(super) const DANMU_MULTI_MAX_COUNT_ID: u64 = 19;
/// 播放器底栏切换多版本视频请求观察 id（读一次就清空）。
pub(super) const VERSION_REQUEST_ID: u64 = 20;

/// [lc-2125] 对外暴露观察表：复用会话时要重注册（mpv 常驻，升级后旧会话缺新属性）。
pub fn observed_properties() -> &'static [(u64, &'static str)] {
    &OBSERVED
}

/// mpv IPC 连接类型：Windows 是命名管道（用 File 打开），
/// Linux/macOS 是 Unix domain socket（必须用 UnixStream 连接，open() 打不开 socket 文件）。
#[cfg(target_os = "windows")]
pub(super) type IpcStream = std::fs::File;
#[cfg(not(target_os = "windows"))]
pub(super) type IpcStream = std::os::unix::net::UnixStream;

pub struct MpvSession {
    /// IPC 写端（JSON 行）
    pub(super) tx: Arc<Mutex<Option<IpcStream>>>,
    /// request_id → 回包等待者
    pub(super) pending: Arc<Mutex<HashMap<u64, oneshot::Sender<Value>>>>,
    pub(super) next_id: Arc<AtomicU64>,
    pub pid: Arc<Mutex<Option<u32>>>,
    /// [lc-093] 「App 全屏状态 → mpv fullscreen 属性」镜像的期望值。
    /// 观测到的值与它相同 ⇒ 是我们自己写进去的 → 不再抛给前端（防回声死循环）。
    /// 用「比对值」而非「布尔标记」：镜像值与当前值相同时 mpv 不发事件，残留的
    /// 布尔标记会把之后一次真实的用户操作误吞。
    pub(super) fs_expect: Arc<Mutex<Option<bool>>>,
    /// [lc-2101] 竖屏片源标志（短剧）：file-loaded 后按视频真实比例精确设窗口。
    /// 会话常驻，复用会话切换横竖屏时由 `set_vertical` 更新（不用重启 mpv）。
    pub(super) vertical: Arc<std::sync::atomic::AtomicBool>,
    /// [lc-2108] 期望的窗口标题：file-loaded 时 mpv 会把 `title` 重置成文件名
    /// （单条 loadfile = URL 末段 hash），事件循环用这个值重设。
    pub(super) title_hint: Arc<Mutex<Option<String>>>,
    /// 本会话是否以「软件内一体模式」启动（与独立窗口/短剧会话隔离，切换时自动重建）。
    pub(super) integrated: bool,
    /// 是否已通过 `--script=` 挂载 AniBox 的 NAS 删除 Lua 脚本（Windows 本地 mpv KP_DEL）。
    pub(super) delete_script_loaded: bool,
}

unsafe impl Send for MpvSession {}
unsafe impl Sync for MpvSession {}

/// mpv `--input-ipc-server` 的地址：
///   · Windows：命名管道 `\\.\pipe\<name>`；
///   · Linux/macOS：Unix domain socket 文件（mpv 只接受路径，不认 Windows 管道名）。
#[cfg(target_os = "windows")]
pub(super) fn pipe_path(name: &str) -> String {
    format!(r"\\.\pipe\{}", name)
}

#[cfg(not(target_os = "windows"))]
pub(super) fn pipe_path(name: &str) -> String {
    std::env::temp_dir()
        .join(format!("{name}.sock"))
        .to_string_lossy()
        .into_owned()
}

