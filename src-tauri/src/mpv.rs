//! mpv 会话：**独立 mpv.exe 进程 + 独立窗口**（lc-106：不再 --wid 内嵌，与主仓库一致）+ 命名管道 IPC。
//!
//! 为什么放弃进程内 libmpv（lc-080~086 的教训）：libmpv 内嵌(wid)模式下 mpv 不跑自己的消息循环 →
//! 既不处理鼠标/键盘、也永远不置 `mouse-pos.hover` → uosc/OSC 底栏、悬停交互、右键菜单全废，
//! 只能靠「页面代做 + 另开窗口」绕，问题越积越多。
//! 独立 mpv.exe 自带消息循环 → uosc 底栏/原生鼠标/键盘/缩略图/弹幕等 Lua 脚本全部原生可用
//! （便携配置 portable_config 在 mpv.exe 同目录，自动生效，与主仓库完全同款）。
//!
//! 发起方式：pwsh Start-Process（lc-079 实测：Rust/tokio 直接 spawn 的 mpv 在应用内必死，
//! 经 powershell 中转存活；用 -PassThru 拿 PID 以便退出时清理）。
//! 控制与事件：`--input-ipc-server` 命名管道（JSON 行协议），前端协议保持
//! `mpv-event {event:"property-change", id, data}` 不变。

use serde_json::{json, Value};
use std::collections::HashMap;
use std::io::Write;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use tokio::sync::oneshot;
use tauri::{AppHandle, Emitter, Manager};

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
const IPC_PEEK_GATE: bool = true;

/// [lc-2233] Peek 门控轮询间隔（毫秒）。只在「管道为空」时才 sleep：
/// mpv 有事件时会被立刻读走（延迟 ≈ 0），空闲时最多多等这么久。
/// 取 8ms —— 比 `time-pos`（~250ms）密得多，用户感知不到；CPU 成本可忽略
/// （一次 PeekNamedPipe 是纯内核调用，不做数据拷贝）。
const IPC_PEEK_IDLE_MS: u64 = 8;

/// [lc-2233] 在同步管道句柄上等「有数据可读」，并返回可读字节数。
///
/// 返回 `None` = 管道已断开（mpv 退出）；`Some(0)` = 暂时没数据（调用方稍后再问）。
/// Windows 走 `PeekNamedPipe`（不动数据、不产生挂起 I/O）；其它平台恒返回
/// `Some(1)`，让读线程退回阻塞读（Unix socket 无此串行化问题）。
// [lc-2456] 泛型参数适配两平台的 IpcStream：Windows 是命名管道 File，
// Linux/macOS 是 UnixStream —— 两者都支持 Read，门控读的语义各平台自洽。
#[cfg(target_os = "windows")]
fn peek_available<S: std::os::windows::io::AsRawHandle>(file: &S) -> Option<usize> {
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
fn peek_available<S>(_file: &S) -> Option<usize> {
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
fn write_from_reader(tx: &Arc<Mutex<Option<IpcStream>>>, line: &str) {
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
trait GatePeek: std::io::Read + Send + std::os::windows::io::AsRawHandle {}
#[cfg(target_os = "windows")]
impl<T: std::io::Read + Send + std::os::windows::io::AsRawHandle> GatePeek for T {}

#[cfg(not(target_os = "windows"))]
trait GatePeek: std::io::Read + Send {}
#[cfg(not(target_os = "windows"))]
impl<T: std::io::Read + Send> GatePeek for T {}

/// [lc-2456] `S` 适配两平台的 `IpcStream`（Windows=`File`、Linux/macOS=`UnixStream`），
/// 原先写死 `std::fs::File` 导致 unix 分支 E0308 编译失败（CI 挂、本地 Windows 构建看不见）。
struct GatedLines<S: GatePeek> {
    file: S,
    buf: Vec<u8>,
    /// 已从管道读入但还没凑成完整行的原始字节（跨次拼接）。
    carry: Vec<u8>,
}

impl<S: GatePeek> GatedLines<S> {
    fn new(file: S) -> Self {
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
const OBSERVED: [(u64, &str); 20] = [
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
const QUALITY_REQUEST_ID: u64 = 15;
/// 软件内一体模式退播请求观察 id（读一次就清空）。
const INTEGRATED_EXIT_ID: u64 = 16;
/// 播放器内切换「自建源多元聚合」观察 id（读一次就清空）。
const DANMU_MULTI_AGGREGATE_ID: u64 = 17;
/// 播放器内更新「多元聚合平台」观察 id（读一次就清空）。
const DANMU_MULTI_PLATFORMS_ID: u64 = 18;
/// 播放器内更新「单集聚合上限」观察 id（读一次就清空）。
const DANMU_MULTI_MAX_COUNT_ID: u64 = 19;
/// 播放器底栏切换多版本视频请求观察 id（读一次就清空）。
const VERSION_REQUEST_ID: u64 = 20;

/// [lc-2125] 对外暴露观察表：复用会话时要重注册（mpv 常驻，升级后旧会话缺新属性）。
pub fn observed_properties() -> &'static [(u64, &'static str)] {
    &OBSERVED
}

/// mpv IPC 连接类型：Windows 是命名管道（用 File 打开），
/// Linux/macOS 是 Unix domain socket（必须用 UnixStream 连接，open() 打不开 socket 文件）。
#[cfg(target_os = "windows")]
type IpcStream = std::fs::File;
#[cfg(not(target_os = "windows"))]
type IpcStream = std::os::unix::net::UnixStream;

pub struct MpvSession {
    /// IPC 写端（JSON 行）
    tx: Arc<Mutex<Option<IpcStream>>>,
    /// request_id → 回包等待者
    pending: Arc<Mutex<HashMap<u64, oneshot::Sender<Value>>>>,
    next_id: Arc<AtomicU64>,
    pub pid: Arc<Mutex<Option<u32>>>,
    /// [lc-093] 「App 全屏状态 → mpv fullscreen 属性」镜像的期望值。
    /// 观测到的值与它相同 ⇒ 是我们自己写进去的 → 不再抛给前端（防回声死循环）。
    /// 用「比对值」而非「布尔标记」：镜像值与当前值相同时 mpv 不发事件，残留的
    /// 布尔标记会把之后一次真实的用户操作误吞。
    fs_expect: Arc<Mutex<Option<bool>>>,
    /// [lc-2101] 竖屏片源标志（短剧）：file-loaded 后按视频真实比例精确设窗口。
    /// 会话常驻，复用会话切换横竖屏时由 `set_vertical` 更新（不用重启 mpv）。
    vertical: Arc<std::sync::atomic::AtomicBool>,
    /// [lc-2108] 期望的窗口标题：file-loaded 时 mpv 会把 `title` 重置成文件名
    /// （单条 loadfile = URL 末段 hash），事件循环用这个值重设。
    title_hint: Arc<Mutex<Option<String>>>,
    /// 本会话是否以「软件内一体模式」启动（与独立窗口/短剧会话隔离，切换时自动重建）。
    integrated: bool,
}

unsafe impl Send for MpvSession {}
unsafe impl Sync for MpvSession {}

/// mpv `--input-ipc-server` 的地址：
///   · Windows：命名管道 `\\.\pipe\<name>`；
///   · Linux/macOS：Unix domain socket 文件（mpv 只接受路径，不认 Windows 管道名）。
#[cfg(target_os = "windows")]
fn pipe_path(name: &str) -> String {
    format!(r"\\.\pipe\{}", name)
}

#[cfg(not(target_os = "windows"))]
fn pipe_path(name: &str) -> String {
    std::env::temp_dir()
        .join(format!("{name}.sock"))
        .to_string_lossy()
        .into_owned()
}

/// [lc-1621] 归一化在线源 HTTP 头：去空白、滤空值，并额外拼出 `http-header-fields` 串。
///
/// 返回 `(referrer, user_agent, header_fields)`，供两处共用：
///   ① 新建 mpv 会话时 → `http_header_args()` 拼成命令行参数；
///   ② 复用 mpv 会话时 → IPC `set referrer/user-agent/http-header-fields`。
/// 两处必须用**同一套**头，否则「首次播」（新建）与「连续播下一集」（复用）表现不一致。
///
/// [lc-1748] `http-header-fields` 的两条硬约束（本机 mpv 实测，探针见 tests/artifacts）：
///   ① **字段间分隔符必须是 `,`（不带空格）**——`, ` 会让第二个字段带前导空格，
///     ffmpeg 拼请求头时把它按 obs-fold 折进上一个头的值里：实测 `Referer` 变成
///     `"https://x/\r\n User-Agent: …"`，防盗链 CDN 看到**畸形 Referer** 直接
///     403/404（这是「同源 Kazumi 能播、AniBox 显示 404 / 播放失败」的主根因）；
///   ② **User-Agent 绝不能进 http-header-fields**——UA 值自带逗号
///     （`KHTML, like Gecko`），mpv 的 string-list 按逗号切分会把 UA 撕成碎字段。
///     UA 由 `--user-agent` / IPC `user-agent` 单独下发即可（实测 ffmpeg(hls) 的
///     **分片**请求同样带上，不需要在 header-fields 里重复）。
/// 值里含逗号的头一律不进 http-header-fields（进去了必然被撕碎，宁缺毋滥）。
#[allow(dead_code)]
pub fn normalize_http_headers(
    referrer: Option<&str>,
    ua: Option<&str>,
) -> (Option<String>, Option<String>, Option<String>) {
    normalize_http_headers_extra(referrer, ua, &[])
}

/// [lc-2230] 带额外头版本：某些源（夸克转码 HLS）在播放请求上**必须**带账号 Cookie，
/// 而 Cookie 不能进 URL。这类头只能随 `http-header-fields` 下发。
///
/// 与 Referer 同一套过滤规则：值里含逗号的头一律丢弃（会被 mpv 的 string-list 撕碎，
/// 变成畸形头反而害了整个请求）；`User-Agent` / `Referer` 由专用参数承载，即便误传也跳过。
pub fn normalize_http_headers_extra(
    referrer: Option<&str>,
    ua: Option<&str>,
    extra: &[(String, String)],
) -> (Option<String>, Option<String>, Option<String>) {
    let r = referrer
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);
    let u = ua
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);
    // [lc-1506][lc-1748] http-header-fields：ffmpeg(hls) 的分段请求走它
    // （mpv 的 `referrer` 属性只覆盖部分加载路径，缺了它分段会被源站 403）。
    // 只装「值里没有逗号」的头（见上方两条硬约束），分隔符用 `,`。
    let mut hf: Vec<String> = Vec::new();
    if let Some(r) = &r {
        if !r.contains(',') {
            hf.push(format!("Referer: {r}"));
        }
    }
    for (k, v) in extra {
        let key = k.trim();
        let val = v.trim();
        if key.is_empty() || val.is_empty() || val.contains(',') {
            continue;
        }
        // 这两个有专用参数，重复塞进 header-fields 只会打架
        if key.eq_ignore_ascii_case("user-agent") || key.eq_ignore_ascii_case("referer") {
            continue;
        }
        if hf.iter().any(|h| {
            h.split(':')
                .next()
                .map(|n| n.trim().eq_ignore_ascii_case(key))
                .unwrap_or(false)
        }) {
            continue;
        }
        hf.push(format!("{key}: {val}"));
    }
    let hf = if hf.is_empty() { None } else { Some(hf.join(",")) };
    (r, u, hf)
}

/// [lc-1621] 在线源 HTTP 头 → mpv **命令行参数**（`--referrer` / `--user-agent` /
/// `--http-header-fields`，参数名与 mpv 属性名一致）。
///
/// 为什么走命令行而不是 IPC `set`（对齐库内 `play_item` 的 lc-1559 形态）：
/// `referrer` / `http-header-fields` 只在**打开 URL 那一刻**被读取；而 mpv 启动头几秒
/// 事件循环被脚本/滤镜/D3D 初始化占住，任何 IPC 命令都会卡到秒级（lc-1559 实测）。
/// 「先 idle 启动 + IPC 设头 + IPC loadfile」的老形态 ⇒ 头常常没设上就 loadfile 了 ⇒
/// 源站拒流 ⇒ **窗口起来但播不动、且没有任何报错**。改走启动参数后，
/// mpv 一启动就带着头去加载直链，全程零启动期 IPC。
#[allow(dead_code)]
pub fn http_header_args(referrer: Option<&str>, ua: Option<&str>) -> Vec<String> {
    http_header_args_extra(referrer, ua, &[])
}

/// [lc-2230] 带额外头的命令行参数版本（见 `normalize_http_headers_extra`）。
pub fn http_header_args_extra(
    referrer: Option<&str>,
    ua: Option<&str>,
    extra: &[(String, String)],
) -> Vec<String> {
    let (r, u, hf) = normalize_http_headers_extra(referrer, ua, extra);
    let mut a: Vec<String> = Vec::new();
    if let Some(r) = r {
        a.push(format!("--referrer={r}"));
    }
    if let Some(u) = u {
        a.push(format!("--user-agent={u}"));
    }
    if let Some(hf) = hf {
        a.push(format!("--http-header-fields={hf}"));
    }
    a
}

/// [lc-1907] mpv 窗口 owner 收编（原型 v1，仅 Windows）：把 mpv 独立窗口挂成主窗口的
/// owned window（跟随移动 + DWM 圆角），细节见 `mpvwin` 模块头。
///
/// 调用时机：IPC 管道连上之后（= mpv 进程已就绪）后台执行，**不阻塞 launch**。
/// mpv 窗口可能比 IPC 管道晚出现：有限重试 25 × 200ms；主窗口 HWND 拿不到（托盘启动
/// 早期等）同样在重试期内等，仍拿不到就放弃。任何失败只 trace 不报错、不 fail launch
/// —— 收编失败 = 今天的独立窗口行为。
#[cfg(target_os = "windows")]
async fn adopt_window_owner(app: AppHandle, pid: u32) {
    use tauri::Manager;
    let enabled = app
        .state::<crate::AppState>()
        .config
        .read()
        .await
        .mpv_window_owner;
    if !enabled {
        crate::libmpv::trace("[lc-1907] mpv_window_owner=false → 跳过窗口收编（旧行为）");
        return;
    }
    // 会话复用防重：槽里已有活的 mpv hwnd 说明已收编过（正常路径 launch 只在无会话时
    // 走，这里兜底，保证复用/重入不会对同一窗口重复设 owner）。
    if crate::mpvwin::get_hwnd().is_some() {
        crate::libmpv::trace("[lc-1907] 已有收编中的 mpv 窗口，跳过重复收编");
        return;
    }
    for attempt in 0..25u32 {
        // 主窗口 HWND 每轮重取：托盘启动早期可能还没建好，等它出现
        let owner = app
            .get_webview_window("main")
            .and_then(|w| w.hwnd().ok().map(|h| h.0 as isize));
        if let Some(owner) = owner {
            if crate::mpvwin::find_mpv_hwnd(pid).is_some() {
                match crate::mpvwin::adopt(pid, owner) {
                    Ok(_) => {} // adopt 内已 trace pid+hwnd+owner
                    Err(e) => {
                        crate::libmpv::trace(&format!("[lc-1907] 收编失败（不影响播放）: {e}"))
                    }
                }
                return;
            }
        } else {
            crate::libmpv::trace(&format!(
                "[lc-1907] 主窗口 HWND 未就绪（第 {} 次重试）",
                attempt + 1
            ));
        }
        tokio::time::sleep(std::time::Duration::from_millis(200)).await;
    }
    crate::libmpv::trace("[lc-1907] 收编重试超时（mpv 窗口/主窗口 5s 内未就绪），放弃（旧行为）");
}

/// [lc-2053] mpv 启动窗口 = **和主窗差不多大，且严格 16:9**。
///
/// 演变：lc-2018/2020 用「主窗 × 0.75 按 16:9」→ 本机只有 1620x911（偏小）；
/// lc-2051 改成固定 1920x1280（3:2）→ 用户反馈「有上下黑边」（16:9 片源按宽铺满
/// 1920 后只有 1080 高，上下各留 100px）。所以这里取**主窗物理宽度**作为窗口宽度、
/// 高度按 16:9 反推 —— 主窗多宽窗口就多宽（本机 2160 → 2160x1215），
/// 16:9 片源正好铺满，不再有黑边。
///
/// mpv 的 `--geometry` 在 Windows 上按**物理像素**解释（150% 缩放实测：
/// geometry=1620x911 → `osd-dimensions` 就是 1620x911，`display-hidpi-scale=1.5`）。
/// [lc-2101] 竖屏精确调窗：按视频真实宽高比算窗口尺寸并下发 `set geometry`。
///
/// **为什么不用 --autofit / --geometry 命令行**：mpv 会话是常驻复用的，命令行参数只在
/// 进程首次启动时生效；第二次起播走 IPC loadfile，旧几何残留（实测横屏 2160x1215 卡在
/// 竖屏片上，两侧黑边）。所以竖屏必须在 file-loaded 后用 IPC 设置。
///
/// 尺寸口径：高度对齐主窗高度（不超过工作区 94%），宽度 = 高度 × 视频宽高比 —— 窗口
/// 与视频同比例、mpv 内部零留白，**任何比例的竖屏源都不会有黑边**。
/// 返回要写入 IPC 的一行 JSON；拿不到主窗/尺寸异常时返回 None（保持原窗口）。
fn vertical_window_cmd(app: AppHandle, vw: i64, vh: i64) -> Option<String> {
    if vw <= 0 || vh <= 0 || vw > 8192 || vh > 8192 {
        return None;
    }
    let win = app.get_webview_window("main")?;
    let size = win.inner_size().ok()?;
    let area = win
        .current_monitor()
        .ok()
        .flatten()
        .map(|m| (m.work_area().size.width, m.work_area().size.height));
    let h = vertical_height_for(size.height, area) as f64;
    let aspect = vw as f64 / vh as f64;
    let mut w = h * aspect;
    let mut hh = h;
    if let Some((aw, ah)) = area {
        if aw > 0 && ah > 0 {
            let max_w = aw as f64 * 0.94;
            let max_h = ah as f64 * 0.94;
            if w > max_w {
                w = max_w;
                hh = w / aspect;
            }
            if hh > max_h {
                hh = max_h;
                w = hh * aspect;
            }
        }
    }
    let (w, hh) = ((w.round() as u32).max(1), (hh.round() as u32).max(1));
    crate::libmpv::trace(&format!(
        "[lc-2101] 竖屏窗口按真实比例设为 {w}x{hh}（视频 {vw}x{vh}，比例 {aspect:.4}）"
    ));
    // geometry 是运行时属性：`WxH` 会把窗口设成该尺寸并按视频留边，配合
    // keepaspect-window=yes + 同比例尺寸 → 零黑边。
    Some(
        json!({ "command": ["set", "geometry", format!("{w}x{hh}")] }).to_string() + "
",
    )
}

/// [lc-2106] 判定「文件名式标题」：单条 loadfile 时 mpv 的 playlist title 会退化成
/// URL 末段（哈希.mp4 / 纯数字串），这类值当标题显示就是「一串数字」，必须丢弃、
/// 保留调用方设的 force-media-title。
fn looks_like_hash_name(s: &str) -> bool {
    let stem = s
        .rsplit_once('.')
        .map(|(a, _)| a)
        .unwrap_or(s)
        .trim();
    if stem.is_empty() {
        return true;
    }
    // 纯数字（如 1234567890）
    if stem.chars().all(|c| c.is_ascii_digit()) {
        return true;
    }
    // 长十六进制 / uuid 样式的无分隔长串（≥16 字符且全是 0-9a-f）
    let lower = stem.to_ascii_lowercase();
    if lower.len() >= 16 && lower.chars().all(|c| c.is_ascii_hexdigit()) {
        return true;
    }
    // 无空格且 ≥20 字符的字母数字串（短剧流 URL 的 hash 段）
    if lower.len() >= 20 && lower.chars().all(|c| c.is_ascii_alphanumeric()) {
        return true;
    }
    // uuid 形态：8-4-4-4-12 的十六进制分组
    let groups: Vec<&str> = lower.split('-').collect();
    if groups.len() == 5 {
        let want = [8usize, 4, 4, 4, 12];
        if groups
            .iter()
            .zip(want)
            .all(|(g, n)| g.len() == n && g.chars().all(|c| c.is_ascii_hexdigit()))
        {
            return true;
        }
    }
    false
}

/// [lc-2105] 竖屏**粗估**几何（9:16）：loadfile 之前先把窗口切成瘦高形状，
/// 避免复用会话时窗口还停在上一部横屏片的尺寸（起播瞬间两侧大黑边）。
/// 精确值由解码就绪后按 video-params 真实比例校正（duanju_play → apply_vertical_geometry）。
pub fn vertical_estimate_geometry(app: &AppHandle, vertical: bool) -> Option<String> {
    if !vertical {
        return None;
    }
    let win = app.get_webview_window("main")?;
    let size = win.inner_size().ok()?;
    if size.height < 200 {
        return None;
    }
    let area = win
        .current_monitor()
        .ok()
        .flatten()
        .map(|m| (m.work_area().size.width, m.work_area().size.height));
    const ASPECT: f64 = 9.0 / 16.0;
    let mut h = size.height.max(480) as f64;
    if let Some((aw, ah)) = area {
        if ah > 0 {
            let ah = ah as f64;
            h = h.max(ah * 0.90).min(ah * 0.94);
        }
        let mut w = h * ASPECT;
        if aw > 0 {
            let max_w = aw as f64 * 0.94;
            if w > max_w {
                w = max_w;
                h = w / ASPECT;
            }
        }
        let (w, h) = ((w.round() as u32).max(1), (h.round() as u32).max(1));
        // 居中：一次取出监视器位置/尺寸（避免临时值的借用逃逸）
        if let Some((px, py, sw, sh)) = win.current_monitor().ok().flatten().map(|m| {
            let p = m.position();
            let s = m.size();
            (p.x, p.y, s.width as i32, s.height as i32)
        }) {
            let x = px + ((sw - w as i32) / 2).max(0);
            let y = py + ((sh - h as i32) / 2).max(0);
            return Some(format!("{w}x{h}+{x}+{y}"));
        }
        return Some(format!("{w}x{h}"));
    }
    let w = (h * ASPECT).round() as u32;
    Some(format!("{}x{}", w.max(1), h.round() as u32))
}

fn startup_geometry(app: &AppHandle, vertical: bool) -> Option<String> {
    let win = app.get_webview_window("main")?;
    let size = win.inner_size().ok()?;
    if size.width < 200 || size.height < 200 {
        return None; // 窗口还没布局好，别算出一个荒谬的尺寸
    }
    // 显示器工作区（物理像素）：仅在窗口比屏幕还大时用于收边。
    let area = win
        .current_monitor()
        .ok()
        .flatten()
        .map(|m| (m.work_area().size.width, m.work_area().size.height));

    if vertical {
        // [lc-2101] 竖屏（短剧）：启动先用高度的**粗估**开窗（此时还不知道真实视频比例），
        // 真正的"零黑边"由 file-loaded 后的 set_vertical_window 按 video-params 精确设。
        // 为什么不用 --autofit：它是**启动期选项**，而 mpv 会话是常驻复用的——第二次起播
        // 走 IPC loadfile，命令行参数不重新生效，autofit 不会应用（实测 --geometry 残留
        // 横屏 2160x1215）。所以竖屏必须走"加载后 IPC 设窗口"这条路。
        let h = vertical_height_for(size.height, area);
        let w = (h as f64 * 9.0 / 16.0).round() as u32;
        crate::libmpv::trace(&format!(
            "[lc-2101] mpv 启动窗口 = {w}x{h}（竖屏粗估，加载后按实际比例精确调整；主窗 {}x{}）",
            size.width, size.height
        ));
        return Some(format!("--geometry={w}x{h}"));
    }

    let (w, h) = window_size_for(size.width, area);
    crate::libmpv::trace(&format!(
        "[lc-2101] mpv 启动窗口 = {w}x{h}（横屏；主窗 {}x{}，工作区 {area:?}）",
        size.width, size.height
    ));
    Some(format!("--geometry={w}x{h}"))
}

/// [lc-2101] 竖屏（短剧）窗口高度：对齐主窗高度，但不超过工作区的 94%。
/// 宽度不在这里算 —— 由 mpv 的 --autofit 按视频真实宽高比推导（零黑边）。
/// 纯函数，便于单测。
fn vertical_height_for(app_h: u32, area: Option<(u32, u32)>) -> u32 {
    const AREA_USE: f64 = 0.94;
    const MIN_H: u32 = 480;
    let mut h = app_h.max(MIN_H) as f64;
    if let Some((aw, ah)) = area {
        if aw > 0 && ah > 0 {
            let max_h = ah as f64 * AREA_USE;
            if h > max_h {
                h = max_h;
            }
            // 宽度也要装得下：竖屏窗口宽 = 高 × 视频比例，最宽的竖屏按 3:4 估上界，
            // 超过工作区宽 94% 时按宽度反推高度，避免窗口横向出屏。
            let widest = h * (3.0 / 4.0);
            let max_w = aw as f64 * AREA_USE;
            if widest > max_w {
                h = max_w / (3.0 / 4.0);
            }
        }
    }
    (h.round() as u32).max(MIN_H)
}

/// [lc-2053] 由主窗物理宽度推 mpv 窗口尺寸：宽度对齐主窗，高度按 16:9 反推。
///
/// 两条收边规则（只在大屏副屏/高缩放小屏才会触发）：
///   1. 宽度不超过工作区宽的 94%（留一点边，别顶满屏幕）；
///   2. 高度不超过工作区高的 94%，超出则按高度反推宽度（保持 16:9）。
/// 纯函数，便于单测。
fn window_size_for(app_w: u32, area: Option<(u32, u32)>) -> (u32, u32) {
    const ASPECT: f64 = 16.0 / 9.0;
    const AREA_USE: f64 = 0.94;
    const MIN_W: u32 = 320;

    let mut w = app_w.max(MIN_W) as f64;
    let mut h = w / ASPECT;
    if let Some((aw, ah)) = area {
        if aw > 0 && ah > 0 {
            let max_w = aw as f64 * AREA_USE;
            let max_h = ah as f64 * AREA_USE;
            if w > max_w {
                w = max_w;
                h = w / ASPECT;
            }
            if h > max_h {
                h = max_h;
                w = h * ASPECT;
            }
        }
    }
    ((w.round() as u32).max(1), (h.round() as u32).max(1))
}

impl MpvSession {
    /// [lc-2101] 设置竖屏标志（复用会话时切换横竖屏；下一次 file-loaded 生效）。
    pub fn set_vertical(&self, vertical: bool) {
        self.vertical
            .store(vertical, std::sync::atomic::Ordering::Release);
    }

    /// [lc-2108] 记录期望窗口标题（file-loaded 兜底重设用）。
    pub fn set_title_hint(&self, title: &str) {
        *self.title_hint.lock().unwrap_or_else(|e| e.into_inner()) = Some(title.to_string());
    }

    /// [lc-2105] 当前是否为竖屏片源会话。
    pub async fn vertical_pixels(&self) -> bool {
        self.vertical.load(std::sync::atomic::Ordering::Acquire)
    }

    /// 当前会话是否为软件内一体模式。
    pub fn is_integrated(&self) -> bool {
        self.integrated
    }

    /// 拉起独立 mpv 进程并连上 IPC（幂等：实例常驻，播放/停止只切播放状态）
    ///
    /// `initial_url`：启动即加载的播放列表/直链（None = idle 启动，等 loadfile）。
    /// `force_title`：**随命令行下发的 `--force-media-title`**。必须在命令行而不是靠
    /// IPC `set` —— 实测（探针）：IPC `set force-media-title` 只在设置那一刻生效，
    /// 而容器自带的 `Title` tag（我们这来源的 MP4 常带繁体标题）会在 **loadfile 后**覆盖
    /// media-title，于是 uosc_danmaku 读到的是无季集标记的容器标题 → 判「非剧集」跳过
    /// B站搜索。命令行下发的值优先级最高，容器 tag 不再能顶掉它。
    /// `extra_args`：追加的**启动参数**（如在线源的 `--referrer/--user-agent/--http-header-fields`，
    /// 见 `http_header_args`）。同样属于「打开那一刻才读」的东西，必须随命令行下发、不靠启动期 IPC。
    pub async fn launch(
        app: AppHandle,
        mpv_path: &str,
        initial_url: Option<String>,
        force_title: Option<String>,
        extra_args: Vec<String>,
        // [lc-2101] 竖屏（短剧）：窗口按 --autofit 高度自适应，宽度跟随视频真实比例（零黑边）
        vertical: bool,
        integrated: bool,
        integrated_snap: Option<crate::mpv_integrated::WindowSnapshot>,
    ) -> Result<Arc<MpvSession>, String> {
        let name = format!("anibox-mpv-{}", std::process::id());
        let path = pipe_path(&name);
        // [lc-2101] 竖屏标志：存进会话，每次 loadfile 前可更新（复用会话也能换横竖屏）
        let vertical_flag = Arc::new(std::sync::atomic::AtomicBool::new(vertical));
        let title_hint: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));
        crate::libmpv::trace_reset(&format!("launch(mpv.exe) pid={}", std::process::id()));

        // 播放器皮肤已强制锁定为透明悬浮（clear），起播前同步写入 anibox_skin.conf 覆盖任何老残余
        crate::config::apply_player_skin(&app, crate::config::PLAYER_SKIN_LOCKED);
        // [lc-2008/lc-2178] clear 属于 ModernGlass 家族：uosc 仍加载供 uosc_danmaku 菜单服务使用，
        // 但全部可视元素禁用，由 modernz 以透明悬浮形态绘制控件。
        let cfg_now = app.state::<crate::AppState>().config.read().await.clone();
        let modernz_skin = true;
        // [lc-2075] 玻璃模糊逃生开关：玻璃 shader 挂在 OUTPUT 上会引入全尺寸中间
        // pass，个别显卡/驱动呈现偏色（外部用户「画面发蓝」，uosc 皮肤不挂此
        // shader、无此现象，本机亦无法复现）。关掉即不挂载，渲染路径与 uosc 一致。
        let glass_blur = cfg_now.player_glass_blur;

        // ── 1) 启动 mpv.exe
        // [lc-1552] 改为 **Rust 直接 spawn**（原为 pwsh Start-Process 中转，白花 ~450ms）：
        //   · 实测：直接 Popen → 6ms 就返回；经 pwsh → 454ms（pwsh 冷启本身约 440ms）。
        //   · lc-079 当年记的「Rust/tokio 直接 spawn 必死」是 **--wid 内嵌时代**的结论；
        //     现在已是独立窗口（lc-106），实测直接 spawn 的 mpv 连播 8s 稳定存活、
        //     IPC 正常、窗口正常（本机验证）。
        //   · tokio 的 child.id() 本来就能拿 PID，不需要 pwsh -PassThru。
        //   · 用 kill_on_drop(false)：mpv 要活过本次调用（会话常驻，播放/停止只切状态）。
        let log_path = std::env::temp_dir().join("anibox-mpv.log");
        let args = [
            format!("--input-ipc-server={}", path),
            "--idle=yes".to_string(),
            "--keep-open=yes".to_string(),
            "--force-window=immediate".to_string(),
            "--terminal=no".to_string(),
            // [lc-101] 关掉 ytdl_hook：直链是我们的 Go 代理，永远不需要 yt-dlp；
            // 但加载失败时 mpv 会自动跑 `ytdl_hook/on_load_fail`（实测会去叫 yt-dlp，白折腾 0.3s+
            // 并污染日志）。关掉让失败路径干净。
            "--ytdl=no".to_string(),
            // 允许拖动画面/边缘移动窗口（border=no 时这是唯一的拖动方式）。
            // 之前关掉是为了避免误拖，但用户反馈窗口无法移动，这里恢复默认行为。
            "--window-dragging=yes".to_string(),
            format!("--log-file={}", log_path.to_string_lossy()),
            // [lc-2008/lc-2178] 玻璃/透明皮肤：uosc 只当菜单服务（全部可视元素禁用）
            (if modernz_skin {
                "--script-opts-append=uosc-disable_elements=top_bar,timeline,controls,volume,pause_indicator,buffering_indicator,window_border".to_string()
            } else {
                String::new()
            }),
        ];
        // [lc-1559] 启动即加载（可选）：命令行直接带 M3U8/URL ⇒ 无 idle 空窗，
        // 不依赖 IPC（启动头几秒 IPC 命令会卡，见 lib.rs lc-1559 注释）。
        let mut args = args.to_vec();
        // [store/msix] MSIX 安装目录严格只读（C:\Program Files\WindowsApps\...），
        // 需显式将 mpv 配置目录指向可写的 <app_data_dir>/mpv-portable-config。
        if let Some(cfg_dir) = crate::store_edition::mpv_config_dir_arg(&app) {
            args.push(format!("--config-dir={}", cfg_dir.to_string_lossy()));
        }
        // [lc-2365] 续播存档固定放**应用数据目录**，不再用安装目录下的
        // `portable_config/watch_later`。
        //
        // 为什么必须搬：mpv 默认把 watch-later 写在自己的配置目录里，而随包 mpv 的
        // 配置目录是**安装目录内**的 `third_party/fntv-mpv/portable_config`。卸载/
        // 覆盖安装会连同该目录一起清掉 → 续播点全丢（用户实测「重装后每次都从 0 开始」）。
        // 用户数据目录与 tauri identifier 同源，卸载默认保留（只有安装器里勾选
        // 「删除应用数据」才会清），符合「播放进度属于用户数据」的语义。
        //
        // 目录**必须预先创建**：mpv 不会自己建父目录，写不进去只会打一行
        // `Can't save state to …` 然后静默放弃（随包 mpv v0.41 实测）。
        {
            let dir = crate::fnos_progress::watch_later_dir(&app);
            let _ = std::fs::create_dir_all(&dir);
            args.push(format!("--watch-later-dir={}", dir.to_string_lossy()));
            // 老版本把续播点存在安装目录里：首次运行把它们迁移过来，否则老用户升级后
            // 仍会觉得「续播没了」。只补缺失文件、绝不覆盖已有（跨版本安全）。
            crate::fnos_progress::migrate_legacy_watch_later(&app, &dir);
        }
        // [lc-2053] 启动窗口 = 主窗物理宽度 × 16:9 反推高度：和软件差不多大，
        // 且 16:9 片源正好铺满不留上下黑边。装不进工作区时 window_size_for 收边。
        // 软件内一体模式改为直接对齐主窗真实矩形 + 最大化态 + 禁自动改窗比例（原独立模式不动）。
        if integrated {
            args.extend(crate::mpv_integrated::mpv_startup_args(integrated_snap));
        } else if let Some(geo) = startup_geometry(&app, vertical) {
            args.push(geo);
        }
        // [adaptive-profile] 硬件自适应渲染档位：按本机显卡/内存/CPU 及用户偏好生成覆盖参数
        // （命令行 flags=8 优先于 mpv.conf / mpv-user.conf 的 flags=4，确保低配机自动降级生效）。
        let hw = crate::mpv_profile::detect_hardware();
        let render_tier = crate::mpv_profile::resolve_tier(
            &cfg_now.mpv_render_profile,
            &hw,
            cfg_now.perf_mode,
        );
        crate::libmpv::trace(&format!(
            "[mpv/profile] gpu=\"{}\" mem={}MB cores={} requested={} perf_mode={} -> effective={}",
            hw.primary_gpu,
            hw.memory_mb,
            hw.cpu_cores,
            cfg_now.mpv_render_profile,
            cfg_now.perf_mode,
            render_tier.as_str()
        ));
        args.extend(crate::mpv_profile::build_mpv_profile_args(
            render_tier,
            glass_blur,
        ));
        // [lc-2320] 系统 HDR 状态传给 fntv_rtx.lua。
        // 为什么不在 Lua 里读：mpv 的 video-target-params/gamma 在 SDR 片源上恒为 srgb
        // ——即便系统 HDR 开着也不会变成 pq（它描述的是「这次输出用什么」，而 mpv 在
        // 没有 HDR 片源时不会把 swapchain 切到 PQ）。所以 RTX Video HDR 的开启条件
        // 只能在启动时由 Rust 问一次 Windows（DisplayConfig），经 script-opts 传进去。
        // 值变化（用户中途开 HDR）不会即时反映——重开一次播放即可，代价可接受。
        args.push(format!(
            "--script-opts-append=fntv_rtx-system_hdr={}",
            if crate::rtx::system_hdr_enabled() { "yes" } else { "no" }
        ));
        if let Some(t) = force_title {
            if !t.is_empty() {
                args.push(format!("--force-media-title={t}"));
            }
        }
        // [lc-1621] 在线源的头参数（--referrer/--user-agent/--http-header-fields）随命令行下发：
        // 与 initial_url 同属「打开那一刻才读」，必须启动前给到，不能靠启动期 IPC（会卡）。
        args.extend(extra_args);
        if let Some(u) = initial_url {
            args.push(u);
        }
        // 非 Windows：Unix socket 文件若残留（上次异常退出），mpv 会因 bind 失败而启动不了，
        // 先清掉旧文件。
        #[cfg(not(target_os = "windows"))]
        {
            let _ = std::fs::remove_file(&path);
        }
        let mut command = tokio::process::Command::new(mpv_path);
        // [lc-1781] 把应用自身路径带给 mpv：sub-assrt.lua 用它作哈希助手
        // （`<exe> --subtitle-hash <file>` → 迅雷 gcid / OpenSubtitles moviehash）。
        if let Ok(exe) = std::env::current_exe() {
            command.env("ANIBOX_EXE", exe);
        }
        // [lc-2195] 随包 CA 证书：mpv 的 ffmpeg/OpenSSL 在 Windows 找不到系统根证书，
        // 所有 HTTPS 源（IPTV relay/直链、在线影视）会 TLS 校验失败 → 黑屏。
        // 只给 mpv 子进程注入 SSL_CERT_FILE（随包 Mozilla CA），不关闭 TLS 校验。
        if let Some(ca) = crate::config::ca_bundle_path(&app) {
            command.env("SSL_CERT_FILE", ca);
        } else {
            crate::libmpv::trace("[lc-2195] 未找到随包 CA 证书（ca-bundle.crt），HTTPS 源可能 TLS 校验失败");
        }
        // [lc-1820] AI 增强组件就绪时注入 VapourSynth 运行环境：mpv 的 vapoursynth
        // 滤镜经 VSScript.dll（PATH 定位）加载组件内 Python；PATH 前置 runtime 与
        // vapoursynth 子目录。进程启动前设好，运行时切引擎无需再动环境。
        // [lc-2546] TRT 扩展大包已整体下线（下载/落位易翻车、收益仅 ~20%），相关
        // PATH 追加分流一并删除；超分只保留基础包 DML 档。
        if let Some(root) = crate::enhance::enhance_root(&app) {
            if crate::enhance::runtime_ready(&app) {
                let rt = root.join("runtime");
                let vs_py = rt.join("Lib").join("site-packages").join("vapoursynth");
                command.env("VSSCRIPT_PATH", vs_py.join("vsscript.dll"));
                command.env("PYTHONNOUSERSITE", "1");
                command.env("PYTHONDONTWRITEBYTECODE", "1");
                if let Ok(path_var) = std::env::var("PATH") {
                    let extra = format!("{};{}", rt.display(), vs_py.display());
                    command.env("PATH", format!("{};{}", extra, path_var));
                }
            }
        }
        command
            // [lc-2008] 玻璃皮肤非选中时上面的占位项为空串，过滤掉再传给 mpv
            .args(args.iter().filter(|a| !a.is_empty()).collect::<Vec<_>>())
            .stdin(std::process::Stdio::null())
            .stdout(std::process::Stdio::null())
            .stderr(std::process::Stdio::null());
        // CREATE_NO_WINDOW：别给 mpv 弹一个控制台窗口（pwsh 时代由 -WindowStyle Hidden 承担）。
        // 仅 Windows 有该方法；其它平台无需处理。
        #[cfg(target_os = "windows")]
        {
            command.creation_flags(0x0800_0000);
        }
        let child = command
            .spawn()
            .map_err(|e| format!("拉起 mpv 失败: {e}"))?;
        let pid = child.id();
        crate::libmpv::trace(&format!(
            "mpv.exe spawned pid={pid:?} args={args:?}（直接 spawn，无 pwsh 中转）"
        ));
        // 不持有 child：mpv 要活过本次 launch（会话常驻，播放/停止只切状态），
        // 退出统一走 shutdown() 的 TerminateProcess（它只认 pid，不需要句柄）。
        drop(child);
        // [lc-1900] 登记 PID + 挂进「句柄关闭即杀」的 job：关机时 tao 直接 process::exit(0)，
        // 本应用的退出钩子跑不到，靠 job 保证 mpv 不会留成孤儿（见 winproc 模块头）。
        if let Some(pid) = pid {
            crate::winproc::track(pid);
            crate::winproc::assign_kill_on_close_job(pid);
            // 一体模式：拿到 pid 的第 0ms 立即启动抢先 cloak 探窗，在 mpv 窗口首次 ShowWindow 上屏前罩住它
            if integrated {
                crate::mpv_integrated::spawn_pre_cloak(pid);
            }
        }

        // ── 2) 连 IPC（mpv 起得要一会儿，重试 ~20s）
        // Windows：命名管道 → File::open；Linux/macOS：Unix socket → UnixStream::connect。
        let mut file: Option<IpcStream> = None;
        for _ in 0..100 {
            let conn = {
                #[cfg(target_os = "windows")]
                {
                    std::fs::OpenOptions::new()
                        .read(true)
                        .write(true)
                        .open(&path)
                        .ok()
                }
                #[cfg(not(target_os = "windows"))]
                {
                    std::os::unix::net::UnixStream::connect(&path).ok()
                }
            };
            if let Some(f) = conn {
                file = Some(f);
                break;
            }
            tokio::time::sleep(std::time::Duration::from_millis(200)).await;
        }
        let file = file.ok_or_else(|| {
            format!(
                "连不上 mpv IPC 管道（mpv 是否已退出？见 {}）",
                log_path.display()
            )
        })?;

        // ── [lc-1907] mpv 窗口 owner 收编（原型 v1，仅 Windows）：IPC 连上 = mpv 已就绪，
        // 后台异步收编，不阻塞 launch（失败只 trace，行为退化为独立窗口）。
        // pid 在下方被 move 进 pid_slot，这里先取值（Option<u32> 是 Copy）。
        //
        // [lc-2334] 窗口/任务栏图标**不在这里设**。运行时对 mpv 窗口发 WM_SETICON 只会
        // 写窗口自己的图标槽，而 mpv 窗口类自带图标（GCLP_HICON，取自 exe 资源的
        // IDI_ICON1 组），Win11 任务栏按钮取的是类图标 —— 所以那条路日志显示"设成功"
        // 但任务栏纹丝不动。图标改由构建期 tools/patch-mpv-icon.mjs 写进 mpv.exe
        // 自身资源，运行时无需任何动作。
        #[cfg(target_os = "windows")]
        if !integrated {
            let app2 = app.clone();
            tauri::async_runtime::spawn(async move {
                if let Some(pid) = pid {
                    adopt_window_owner(app2, pid).await;
                }
            });
        }

        let tx = Arc::new(Mutex::new(Some(file)));
        let pending: Arc<Mutex<HashMap<u64, oneshot::Sender<Value>>>> =
            Arc::new(Mutex::new(HashMap::new()));
        let next_id = Arc::new(AtomicU64::new(1));
        let pid_slot = Arc::new(Mutex::new(pid));
        let fs_expect: Arc<Mutex<Option<bool>>> = Arc::new(Mutex::new(None));
        let session = Arc::new(MpvSession {
            tx: tx.clone(),
            pending: pending.clone(),
            next_id: next_id.clone(),
            pid: pid_slot.clone(),
            fs_expect: fs_expect.clone(),
            vertical: vertical_flag.clone(),
            title_hint: title_hint.clone(),
            integrated,
        });

        // ── 3) 读线程：事件 → tauri emit；回包 → 唤醒等待者
        {
            let read_file = tx
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .as_ref()
                .and_then(|f| f.try_clone().ok())
                .ok_or_else(|| "IPC 管道复制失败".to_string())?;
            let app2 = app.clone();
            let pending2 = pending.clone();
            let fs_expect2 = fs_expect.clone();
        // [lc-2101] 竖屏标志：会话常驻，每次 loadfile 前由 set_vertical 更新
        let vertical2 = vertical_flag.clone();
        let title_hint2 = title_hint.clone();
        // [lc-101] start-file → file-loaded 的耗时（"拉取半天"到底花在哪一步，有数可查）
        let load_started2: Arc<Mutex<Option<std::time::Instant>>> = Arc::new(Mutex::new(None));
        // [title] 逐集标题回填状态机（整季 M3U 专用，见下方 start-file/file-loaded 分支）：
        //   playlist-pos → playlist/<pos>/title → set force-media-title
        // 两个 request_id 记在这里，回包在同一个读线程里消化，不占用 pending 表。
        let next_id2 = next_id.clone();
        // [nas-subtitle] 当前集标题槽：标题状态机写回 force-media-title 的同一个值。
        // 字幕自动挂载任务按重试节奏重读（path 事件常先于标题回填到达）。
        let title_slot: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));
        let title_slot2 = title_slot.clone();
        // [nas-subtitle] 挂载任务的 IPC 写端（往命名管道写一行 JSON，fire-and-forget）。
        let tx_subtitle = Arc::clone(&tx);
            std::thread::spawn(move || {
                let first_event = std::sync::atomic::AtomicBool::new(true);
            // [lc-2123] 短剧历史落盘节流：上一次写入的 time-pos（秒）
            let duanju_hist_tick = std::sync::atomic::AtomicU64::new(u64::MAX);
            // [lc-2132] eof-reached 的上一次值（边沿触发用）
            let eof_prev = std::sync::atomic::AtomicBool::new(false);
                let mut pos_req: Option<u64> = None;
                let mut title_req: Option<u64> = None;
                // [lc-2101] 竖屏调窗状态机：file-loaded → 读 video-params → 精确设几何。
                let mut vwh_req: Option<u64> = None;
                let mut vwh_stage = 0u8; // 0=空闲 1=等 video-params/w 2=等 video-params/h
                let mut vwh_w: i64 = 0;
                #[allow(unused_assignments)]
                let mut vwh_h: i64 = 0;
                // [lc-2233] 读线程改 **Peek 门控**：管道里有数据才发 `read_line`，
                // 任何时候都不在句柄上留挂起的读 → 同句柄的写不再被串行化阻塞
                // （详见 `IPC_PEEK_GATE` 注释与 tests/spikes/lc2233_sync_pipe_stall.rs）。
                let reader = GatedLines::new(read_file);
                for line in reader {
                    let Ok(line) = line else { break };
                    if line.trim().is_empty() {
                        continue;
                    }
                    let Ok(v) = serde_json::from_str::<Value>(&line) else {
                        continue;
                    };
                    if let Some(rid) = v.get("request_id").and_then(|r| r.as_u64()) {
                        // [lc-2101] 竖屏调窗：先取 w 再取 h，两者齐了按真实比例设窗口。
                        if vwh_req == Some(rid) {
                            vwh_req = None;
                            let val = v.get("data").and_then(|d| d.as_i64()).unwrap_or(0);
                            if val > 0 {
                                if vwh_stage == 1 {
                                    vwh_w = val;
                                    vwh_stage = 2;
                                    let rid2 = next_id2.fetch_add(1, Ordering::SeqCst);
                                    vwh_req = Some(rid2);
                                    let line = json!({
                                        "command": ["get_property", "video-params/h"],
                                        "request_id": rid2,
                                    })
                                    .to_string()
                                        + "
";
                                    write_from_reader(&tx, &line);
                                } else if vwh_stage == 2 {
                                    vwh_h = val;
                                    vwh_stage = 0;
                                    if let Some(line) = vertical_window_cmd(app2.clone(), vwh_w, vwh_h) {
                                        write_from_reader(&tx, &line);
                                    }
                                }
                            } else {
                                vwh_stage = 0;
                            }
                            continue;
                        }
                        // [title] 逐集标题回填：pos 回包 → 取该条 #EXTINF 标题；标题回包 → 写回。
                        if pos_req == Some(rid) {
                            pos_req = None;
                            if let Some(pos) = v.get("data").and_then(|d| d.as_i64()) {
                                if pos >= 0 {
                                    let rid2 = next_id2.fetch_add(1, Ordering::SeqCst);
                                    title_req = Some(rid2);
                                    let line = json!({
                                        "command": ["get_property", format!("playlist/{pos}/title")],
                                        "request_id": rid2,
                                    })
                                    .to_string()
                                        + "\n";
                                    write_from_reader(&tx, &line);
                                }
                            }
                            continue;
                        }
                        if title_req == Some(rid) {
                            title_req = None;
                            let title = v
                                .get("data")
                                .and_then(|d| d.as_str())
                                .map(str::trim)
                                .filter(|s| !s.is_empty())
                                // [lc-2106] 单条 loadfile 的 playlist title 回退成 URL 文件名
                                // （短剧是本地流 `…/9137b473cc869d0047cbea45.mp4` → 标题变成
                                // 一串 hash）。这类不是真标题：① 看似 hex/uuid 的长串
                                // ② 无扩展名的纯 hash ③ 纯数字。命中就不回填，保留调用方
                                // 已设好的 force-media-title。
                                .filter(|s| !looks_like_hash_name(s));
                            if let Some(t) = title {
                                // 容器自带的 Title tag 会顶掉 #EXTINF，只有 force-media-title 优先级更高。
                                let line = json!({
                                    "command": ["set", "force-media-title", t],
                                })
                                .to_string()
                                    + "\n";
                                write_from_reader(&tx, &line);
                                // [nas-subtitle] 同步标题槽：字幕自动挂载按此做剧集防错配匹配。
                                *title_slot2.lock().unwrap_or_else(|e| e.into_inner()) =
                                    Some(t.to_string());
                                // [lc-2108] 同步期望标题（file-loaded 兜底与后续换集都用它）
                                *title_hint2.lock().unwrap_or_else(|e| e.into_inner()) =
                                    Some(t.to_string());
                            }
                            continue;
                        }
                        if let Some(tx) =
                            pending2.lock().unwrap_or_else(|e| e.into_inner()).remove(&rid)
                        {
                            let _ = tx.send(v);
                        }
                        continue;
                    }
                    let Some(ev) = v.get("event").and_then(|e| e.as_str()) else {
                        continue;
                    };
                    // [lc-101] 不能只转发 property-change：mpv 的**加载失败/结束全在事件里**
                    // （end-file 带 reason=error + 错误文本；eof/quit/stop 也走它）。
                    // 之前这一行把它们一律 continue 丢掉 —— 这就是"错误直接不显示"的根因：
                    // 页面永远停在"正在拉起 mpv…"，用户只看到无限转圈。
                    if ev != "property-change" {
                        match ev {
                            "start-file" => {
                                *load_started2.lock().unwrap_or_else(|e| e.into_inner()) =
                                    Some(std::time::Instant::now());
                                let _ = app2.emit("mpv-load", json!({ "phase": "start" }));
                            }
                            "file-loaded" => {
                                let took = load_started2
                                    .lock()
                                    .unwrap_or_else(|e| e.into_inner())
                                    .take()
                                    .map(|t| t.elapsed().as_millis())
                                    .unwrap_or(0);
                                crate::libmpv::trace(&format!("mpv file-loaded（媒体就绪，加载耗时 {took}ms）"));
                                let _ = app2.emit("mpv-load", json!({ "phase": "loaded" }));
                                if integrated {
                                    crate::mpv_integrated::notify_file_loaded();
                                }
                                // [lc-2108] 窗口标题兜底重设：mpv 在 file-loaded 时会把
                                // `title` 属性重置回文件名（单条 loadfile 时即 URL 末段 hash）。
                                // loadfile 前设一次、这里再设一次，才能保证标题栏不闪成数字。
                                {
                                    let cur = title_hint2
                                        .lock()
                                        .unwrap_or_else(|e| e.into_inner())
                                        .clone();
                                    if let Some(t) = cur.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
                                        let line = json!({
                                            "command": ["set", "title", t],
                                        })
                                        .to_string()
                                            + "
";
                                        write_from_reader(&tx, &line);
                                    }
                                }
                                // [lc-2101] 竖屏：按真实视频比例精确设窗口（零黑边）
                                if vertical2.load(std::sync::atomic::Ordering::Acquire) {
                                    let rid2 = next_id2.fetch_add(1, Ordering::SeqCst);
                                    vwh_req = Some(rid2);
                                    vwh_stage = 1;
                                    let line = json!({
                                        "command": ["get_property", "video-params/w"],
                                        "request_id": rid2,
                                    })
                                    .to_string()
                                        + "
";
                                    write_from_reader(&tx, &line);
                                }
                                // [lc-1841] start 只作用于本次加载（续播 seek 在加载时已消费）：
                                // file-loaded 即清回 none，整季列表自动切下一集不会被误 seek。
                                {
                                    let line = json!({
                                        "command": ["set_property", "start", "none"],
                                    })
                                    .to_string()
                                        + "
";
                                    write_from_reader(&tx, &line);
                                }
                            }
                            "end-file" => {
                                let reason = v.get("reason").and_then(|r| r.as_str()).unwrap_or("");
                                let err = v.get("error").and_then(|e| e.as_str()).unwrap_or("");
                                // [fix] 切集/停止/播完时**先结算当前集**（跟踪器里还是这一集的终值），
                                // 再把计数清零；否则下一集的 time-pos 会顶掉上一集的最后位置。
                                // `redirect` 是同一内容被内部重开（位置连续），不能当结束结算。
                                if reason != "redirect" {
                                    crate::fnos_progress::settle_current(&app2);
                                    // [speed] 单集结束/停止：把该剧最后一次调速落盘。
                                    crate::playback_speed::flush(&app2);
                                }
                                // 用户主动切片/停止/重定向不算失败，别弹错；
                                // 另外 "Opening failed or was aborted" / "Failed writing received
                                // data…" 是 `loadfile replace` 打断上一次加载留下的产物（实测日志里
                                // 与真实 500 混在一起），也不能拿去吓用户。
                                let benign = matches!(reason, "eof" | "quit" | "stop" | "redirect")
                                    || err.contains("aborted")
                                    || err.contains("Failed writing received data");
                                let is_fail = !benign && (reason == "error" || !err.is_empty());
                                crate::libmpv::trace(&format!("mpv end-file reason={reason} error={err}"));
                                if is_fail {
                                    let msg = if err.is_empty() {
                                        format!("播放失败（{reason}）")
                                    } else {
                                        format!("播放失败：{err}")
                                    };
                                    // 一体模式下若尚未切给 mpv（仍在主窗过渡幕），立即撤幕让主窗展示失败提示
                                    if integrated {
                                        crate::mpv_integrated::abort_enter(&app2, None, "load-error");
                                    }
                                    // ① 抛给页面（内嵌形态能看到 HTML 提示）
                                    let _ = app2.emit("mpv-end", json!({ "reason": reason, "error": err }));
                                    // ② 同时用 mpv 自己的 OSD 显示 —— 全页/全屏时「挖洞 = 整窗」，
                                    //    WebView 被整块裁掉，页面 HTML 一律不可见，只有 mpv 画的才看得见。
                                    //    同时发送 `stop keep-playlist` 立即中止 mpv 在多集 M3U 中遇到
                                    //    单集错误后自动顺延跳播后续剧集的行为（保留列表供用户手动选集）。
                                    let mut g = tx.lock().unwrap_or_else(|e| e.into_inner());
                                    if let Some(f) = g.as_mut() {
                                        let stop_line = json!({
                                            "command": ["stop", "keep-playlist"]
                                        })
                                        .to_string()
                                            + "\n";
                                        let _ = f.write_all(stop_line.as_bytes());
                                        let line = json!({
                                            "command": ["show-text", msg, 8000]
                                        })
                                        .to_string()
                                            + "\n";
                                        let _ = f.write_all(line.as_bytes());
                                        let _ = f.flush();
                                    }
                                    drop(g); // [lc-2233] 尽快释放写锁，别拖住后续读循环
                                } else {
                                    let _ = app2.emit("mpv-load", json!({ "phase": "ended", "reason": reason }));
                                    // [lc-2124] 连播触发**不在这里**：`--keep-open=yes` 时播完
                                    // 只把 `eof-reached` 置 true，**不发 end-file**（文件没被关闭）。
                                    // 实测端到端 end-file 0 次触发。真实触发点在属性回调的
                                    // id=14（eof-reached）分支。
                                }
                            }
                            _ => {}
                        }
                        // [title] 每个文件开始加载 / 加载完成时，把**该条 #EXTINF 标题**写回
                        // `force-media-title`。原因（实测 mpv v0.41）：media-title 的优先级是
                        // `force-media-title` → 容器 Title tag → 播放列表条目标题；fnOS 出的 MP4
                        // 自带繁体 `Title` tag，会把整季 M3U 的 #EXTINF（`剧名 - S1E3: 集名`）
                        // 整个顶掉，窗口标题只剩剧名。逐集写 force-media-title 既能把季/集/集名
                        // 带回来，又不会像命令行那样把**所有集**盖成同一个标题。
                        if matches!(ev, "start-file" | "file-loaded")
                            && pos_req.is_none()
                            && title_req.is_none()
                        {
                            let rid = next_id2.fetch_add(1, Ordering::SeqCst);
                            pos_req = Some(rid);
                            let line = json!({
                                "command": ["get_property", "playlist-pos"],
                                "request_id": rid,
                            })
                            .to_string()
                                + "\n";
                            write_from_reader(&tx, &line);
                        }
                        continue;
                    }
                    let Some(id) = v.get("id").and_then(|i| i.as_u64()) else {
                        continue;
                    };
                    // [progress] 退出兜底：在 Rust 侧维护最后位置/当前集（见 fnos_progress）。
                    match id {
                        1 => {
                            if let Some(d) = v.get("data").and_then(|x| x.as_f64()) {
                                crate::fnos_progress::tick(&app2, d, 0.0);
                                // [lc-2123] 短剧独立观看记录：直接用真实的 time-pos，
                                // 不用前端估算。节流到 ≥5s 增量才落盘（time-pos 默认
                                // 每 ~250ms 一次，不节流会把磁盘写爆）。
                                #[cfg(not(feature = "store"))]
                                if let Some((drama, index)) = crate::duanju::current_playing() {
                                    let key = drama
                                        .get("id")
                                        .and_then(|x| x.as_str())
                                        .unwrap_or("")
                                        .to_string();
                                    if !key.is_empty() {
                                        // 用 f64 位模式存（AtomicU64），首次哨兵 u64::MAX = 视为「从未写」
                                        let last = f64::from_bits(duanju_hist_tick.load(Ordering::Relaxed));
                                        let first = duanju_hist_tick.load(Ordering::Relaxed) == u64::MAX;
                                        if first || (d - last).abs() >= 5.0 {
                                            duanju_hist_tick.store(d.to_bits(), Ordering::Relaxed);
                                            crate::duanju::record_history(
                                                &app2, &drama, index, d, 0.0,
                                            );
                                        }
                                    }
                                }
                                #[cfg(feature = "store")]
                                let _ = &duanju_hist_tick;
                            }
                        }
                        2 => {
                            if let Some(d) = v.get("data").and_then(|x| x.as_f64()) {
                                crate::fnos_progress::tick(&app2, 0.0, d);
                            }
                        }
                        13 => {
                            if let Some(s) = v.get("data").and_then(|x| x.as_str()) {
                                // [speed] 切集前先把该剧最后一次调速落盘（防抖线程可能还没到点）。
                                crate::playback_speed::flush(&app2);
                                // 切集：结算上一集 + 重置本集计时（见 fnos_progress）。
                                crate::fnos_progress::set_item_from_url(&app2, s);
                                // [speed] 应用**本剧的**速度：有记录用它，没有就回 1.0。
                                // key 是剧级键（`fnos_progress::current_speed_key`，起播时按
                                // play/info 的剧级标识算好），同剧切集**沿用**、换剧才换记录 ——
                                // 这是本版相对上一版（按单集 item guid）的关键行为差异。
                                // 必须在 set_item_from_url 之后取（切集后 tracker 的 item_guid
                                // 已更新，但 speed_key 本就同剧不变）。
                                // 首帧（observe_property 的初始值）也会走这里，所以「打开 App 直接
                                // 播某集」同样能恢复速度，不依赖用户先切一次集。
                                let key = crate::fnos_progress::current_speed_key();
                                let speed = crate::playback_speed::speed_for(&app2, &key)
                                    .unwrap_or(crate::playback_speed::DEFAULT_SPEED);
                                // 同步更新跟踪器：若 mpv 因「速度未变」不发事件，快照里也不会
                                // 残留上一集的旧速度（set_item_from_url 已把 speed 重置为 1.0）。
                                crate::fnos_progress::set_speed(speed);
                                // [lc-1845] 记下主动套用值：随后 mpv 回发的 speed 事件
                                // 是回声，不再进 record_speed（防「查漏→套 1.0→回声覆盖」
                                // 把用户设过的倍速永久写坏）。
                                crate::fnos_progress::set_applied_speed(speed);
                                let line = json!({
                                    "command": ["set_property", "speed", speed],
                                })
                                .to_string()
                                    + "\n";
                                write_from_reader(&tx, &line);
                            }

                            // [nas-subtitle] NAS 外挂字幕自动挂载：path 变化（起播 / 整季自动切集）
                            // → 后台「stream/list → 选最佳外挂 → 下载 → sub-add select」。
                            // 库内媒体对 mpv 是代理 URL，sub-auto 永远扫不到 NAS 同目录字幕，
                            // 这条应用侧链路是对齐主仓库 mountSubtitlesWithRetry 的唯一自动挂载。
                            // 弹幕走副字幕轨（secondary-sid），sub-add select 只动主字幕轨，互不冲突；
                            // 非代理 URL（在线源/直播）在 parse_proxy_url 里就地返回，不触发。
                            if let Some(url_now) = v.get("data").and_then(|x| x.as_str()) {
                                let tx_sub = Arc::clone(&tx_subtitle);
                                let writer: crate::nas_subtitle::IpcWriter = Arc::new(move |line: &str| {
                                    let mut g = tx_sub.lock().unwrap_or_else(|e| e.into_inner());
                                    if let Some(f) = g.as_mut() {
                                        let _ = f.write_all(line.as_bytes());
                                        let _ = f.flush();
                                    }
                                });
                                let slot = Arc::clone(&title_slot);
                                let title_get: crate::nas_subtitle::TitleGetter = Arc::new(move || {
                                    slot.lock()
                                        .unwrap_or_else(|e| e.into_inner())
                                        .clone()
                                        .unwrap_or_default()
                                });
                                // [lc-1803] 字幕记忆挂载（用户手选下载的，晚于 NAS 自动挂载后挂为主轨）
                                {
                                    let writer2 = Arc::clone(&writer) as crate::nas_subtitle::IpcWriter;
                                    let app3: tauri::AppHandle = app2.clone();
                                    crate::subtitle_memory::spawn_mount(
                                        app3,
                                        url_now.to_string(),
                                        writer2,
                                    );
                                }
                                crate::nas_subtitle::spawn_mount(
                                    url_now,
                                    title_get,
                                    writer,
                                    // [lc-1763] 当前会话票兜底：URL 里的 token 是拼 URL 那刻的，
                                    // 重登录/长会话后可能滞后于配置里的新票
                                    app2.state::<crate::AppState>().config.blocking_read().token.clone(),
                                );
                            }
                        }
                        4 => {
                            // [speed] mpv 的 speed 变化（用户 uosc/快捷键/手柄调速，或我们自己
                            // 切集时 set_property 的回抛）。按**剧级键**记入本地持久化 →
                            // 同剧各集共享这一个倍速。
                            if let Some(d) = crate::playback_speed::speed_from_value(
                                v.get("data").unwrap_or(&Value::Null),
                            ) {
                                crate::fnos_progress::set_speed(d);
                                // [lc-2366] 只记**用户**调速，两层过滤：
                                //  ① 每条 speed 观察流的第一条是 mpv 启动时的初始回抛（1.0），
                                //     绝不是用户选择 —— 旧逻辑把它写进按剧记录，把该剧上次设的
                                //     1.25 覆盖成 1.0，于是「切下个视频又变回原 1 倍速」。
                                //     `mark_speed_seen` 返回 false 就是这一条，直接跳过。
                                //  ② 值等于我们刚 set 出去的值 → 回声，同样不记。
                                let key = crate::fnos_progress::current_speed_key();
                                if !key.is_empty()
                                    && crate::fnos_progress::mark_speed_seen()
                                    && !crate::fnos_progress::is_applied_speed(d)
                                {
                                    crate::playback_speed::record_speed(&app2, &key, d);
                                    // 记录后把「已套用值」同步成新值：否则用户从 1.5 调回 1.0
                                    // 会被下一条事件误判成回声而漏记。
                                    crate::fnos_progress::set_applied_speed(d);
                                }
                            }
                        }
                        // [lc-2127] 播放到结尾（keep-open=yes 下唯一可用的信号）。
                        // **绝对不能在读线程里 block_on 起播流程**：auto_play_next 要发 IPC
                        // 命令等回包，而回包必须由本线程读取 —— 自己等自己 = 死锁
                        // （实测：第 2 集 launch 打出后 file-loaded 永不到来，用户看到
                        // 「播完停在最后一帧」）。这里只 emit 事件，由前端调命令起播
                        // （普通命令线程，不占用读线程）。
                        14 => {
                            let reached = v.get("data").and_then(|x| x.as_bool()).unwrap_or(false);
                            // [lc-2132] **边沿触发**：只在 false→true 那一次发连播请求。
                            // eof-reached 会在 loadfile 完成到新文件开始播放之间反复刷新仍为
                            // true，逐次触发会疯狂推进集数（实测刷屏几十次「已自动播放下一集」、
                            // 画面直接乱跳）。用 prev 记录上一次的值，只认跳变。
                            let was = eof_prev.swap(reached, Ordering::AcqRel);
                            #[cfg(not(feature = "store"))]
                            if reached && !was {
                                let cur = crate::duanju::current_playing();
                                let has_next = crate::duanju::has_next();
                                crate::libmpv::trace(&format!(
                                    "[duanju] eof-reached=true 当前会话={} 有下一集={has_next}",
                                    cur.as_ref()
                                        .map(|(d, i)| format!(
                                            "{}(第{}集)",
                                            d.get("title").and_then(|x| x.as_str()).unwrap_or("?"),
                                            i + 1
                                        ))
                                        .unwrap_or_else(|| "无（非短剧）".into())
                                ));
                                // [lc-2140] **播完自动切下一集**（用户明确要求）。
                                // 自绘的「下一集」按钮已删除 —— 用户改为直接用控制栏中间的
                                // 播放按钮（他实测该按钮在播完时能接着播）。
                                if crate::nas_duanju::has_next() {
                                    let _ = app2.emit("nas-duanju-eof", json!({}));
                                } else if has_next {
                                    let _ = app2.emit("duanju-eof", json!({}));
                                }
                            }
                            #[cfg(feature = "store")]
                            let _ = (reached, was);
                        }
                        _ => {}
                    }
                    // [lc-2301] 短剧清晰度切换请求：modernz 底栏的清晰度菜单点某档时，
                    // 会把目标档位写进 `user-data/anibox/quality-request`（0 = 原画）。
                    // 这里只做转发 —— 重播需要前端的 drama/chapters（它才持有完整上下文），
                    // 所以 emit 事件让前端调 duanju_play（quality 由 duanju_play 写入队列）。
                    // 读完立刻清空，避免下一次观察把同一个请求重复触发（属性回抛）。
                    // [lc-2314] **去重**：连续点击时清空操作与下一次写入会交错，
                    // 实测同一个 height 会被连发两次（日志 `emit 成功 height=0` ×2，
                    // 间隔 1ms）→ 前端执行两遍切换，画面闪一下又跳回。
                    // 这里记「上次处理的值+时刻」，1.5s 内同值只处理一次。
                    if id == QUALITY_REQUEST_ID {
                        if let Some(raw) = v.get("data").and_then(|x| x.as_str()) {
                            let s = raw.trim().trim_matches('"');
                            if let Ok(q) = s.parse::<i64>() {
                                use std::sync::atomic::{AtomicI64, Ordering};
                                static LAST_Q: AtomicI64 = AtomicI64::new(i64::MIN);
                                static LAST_T: std::sync::OnceLock<std::sync::Mutex<std::time::Instant>> =
                                    std::sync::OnceLock::new();
                                let now = std::time::Instant::now();
                                let tslot = LAST_T.get_or_init(|| {
                                    std::sync::Mutex::new(now - std::time::Duration::from_secs(10))
                                });
                                let dup = {
                                    let mut t = tslot.lock().unwrap_or_else(|e| e.into_inner());
                                    let same = LAST_Q.load(Ordering::Relaxed) == q
                                        && now.duration_since(*t) < std::time::Duration::from_millis(1500);
                                    if !same {
                                        LAST_Q.store(q, Ordering::Relaxed);
                                        *t = now;
                                    }
                                    same
                                };
                                if dup {
                                    crate::libmpv::trace(&format!(
                                        "[quality] 忽略重复请求 height={q}（1.5s 内同值）"
                                    ));
                                } else {
                                    // [lc-2307] 只 emit，由前端调 apply_quality_switch 执行。
                                    // 为什么不在本读线程直接做：建转码会话要发多条 IPC 等回包，
                                    // 读线程自己等自己 = 死锁（lc-2127 的教训）。
                                    // 为什么不在读线程 spawn：player::launch 的 future 不是 Send
                                    // （内部持有非 Send 句柄），编译期就过不去。
                                    match app2.emit("anibox-quality-switch", json!({ "height": q })) {
                                        Ok(_) => crate::libmpv::trace(&format!(
                                            "[quality] emit 成功 height={q}，等前端调命令"
                                        )),
                                        Err(e) => crate::libmpv::trace(&format!(
                                            "[quality] emit 失败（前端可能收不到）：{e}"
                                        )),
                                    }
                                }
                            }
                            let line = json!({
                                "command": ["set_property", "user-data/anibox/quality-request", ""],
                            })
                            .to_string()
                                + "\n";
                            write_from_reader(&tx, &line);
                        }
                    }
                    // 播放器底栏「切换版本」请求：写入目标 media_guid，1.5s 内同值去重，转发前端调 apply_version_switch
                    if id == VERSION_REQUEST_ID {
                        if let Some(raw) = v.get("data").and_then(|x| x.as_str()) {
                            let mg = raw.trim().trim_matches('"').to_string();
                            if !mg.is_empty() {
                                static LAST_VER: std::sync::OnceLock<
                                    std::sync::Mutex<(String, std::time::Instant)>,
                                > = std::sync::OnceLock::new();
                                let now = std::time::Instant::now();
                                let slot = LAST_VER.get_or_init(|| {
                                    std::sync::Mutex::new((
                                        String::new(),
                                        now - std::time::Duration::from_secs(10),
                                    ))
                                });
                                let dup = {
                                    let mut guard = slot.lock().unwrap_or_else(|e| e.into_inner());
                                    let same = guard.0 == mg
                                        && now.duration_since(guard.1)
                                            < std::time::Duration::from_millis(1500);
                                    if !same {
                                        guard.0 = mg.clone();
                                        guard.1 = now;
                                    }
                                    same
                                };
                                if dup {
                                    crate::libmpv::trace(&format!(
                                        "[version] 忽略重复请求 media_guid={mg}（1.5s 内同值）"
                                    ));
                                } else {
                                    match app2.emit(
                                        "anibox-version-switch",
                                        json!({ "media_guid": mg }),
                                    ) {
                                        Ok(_) => crate::libmpv::trace(&format!(
                                            "[version] emit 成功 media_guid={mg}，等前端调命令"
                                        )),
                                        Err(e) => crate::libmpv::trace(&format!(
                                            "[version] emit 失败：{e}"
                                        )),
                                    }
                                }
                                let line = json!({
                                    "command": ["set_property", "user-data/anibox/version-request", ""],
                                })
                                .to_string()
                                    + "\n";
                                write_from_reader(&tx, &line);
                            }
                        }
                    }
                    // 软件内一体模式：右上角 ✕ / q 写入退播请求 → 异步原位切回主窗（绝不在读线程阻塞）
                    if id == INTEGRATED_EXIT_ID {
                        if let Some(raw) = v.get("data").and_then(|x| x.as_str()) {
                            let s = raw.trim().trim_matches('"');
                            if !s.is_empty() {
                                let line = json!({
                                    "command": ["set_property", "user-data/anibox/integrated-exit", ""],
                                })
                                .to_string()
                                    + "\n";
                                write_from_reader(&tx, &line);
                                if integrated {
                                    let app3 = app2.clone();
                                    let reason = s.to_string();
                                    tauri::async_runtime::spawn(async move {
                                        crate::mpv_integrated::exit_to_main(app3, &reason).await;
                                    });
                                }
                            }
                        }
                        continue;
                    }
                    // 播放器内「弹幕配置」菜单切换「自建源多元聚合」→ 持久化到 config.json 并广播给设置页
                    if id == DANMU_MULTI_AGGREGATE_ID {
                        if let Some(raw) = v.get("data").and_then(|x| x.as_str()) {
                            let s = raw.trim().trim_matches('"');
                            if s == "0" || s == "1" {
                                let enabled = s == "1";
                                let line = json!({
                                    "command": ["set_property", "user-data/anibox/danmu-multi-aggregate", ""],
                                })
                                .to_string()
                                    + "\n";
                                write_from_reader(&tx, &line);
                                let app3 = app2.clone();
                                tauri::async_runtime::spawn(async move {
                                    let st = app3.state::<crate::AppState>();
                                    let mut cfg = st.config.read().await.clone();
                                    if cfg.danmu_multi_aggregate != enabled {
                                        cfg.danmu_multi_aggregate = enabled;
                                        if let Err(e) = crate::config::save(&app3, &cfg).await {
                                            crate::libmpv::trace(&format!("[danmu] 播放器切换多元聚合落盘失败: {e}"));
                                        } else {
                                            *st.config.write().await = cfg.clone();
                                            let _ = crate::danmaku_shim::write_danmu_config(&cfg);
                                            let _ = app3.emit(
                                                "danmu-settings-changed",
                                                json!({ "danmuMultiAggregate": enabled }),
                                            );
                                            crate::libmpv::trace(&format!("[danmu] 播放器切换多元聚合 -> {enabled}"));
                                        }
                                    }
                                });
                            }
                        }
                        continue;
                    }
                    if id == DANMU_MULTI_PLATFORMS_ID {
                        if let Some(raw) = v.get("data").and_then(|x| x.as_str()) {
                            let s = raw.trim().trim_matches('"');
                            if !s.is_empty() {
                                let list: Vec<String> = if s == "__ALL__" {
                                    Vec::new()
                                } else {
                                    s.split(',')
                                        .map(|x| x.trim().to_ascii_lowercase())
                                        .filter(|x| !x.is_empty())
                                        .collect()
                                };
                                let line = json!({
                                    "command": ["set_property", "user-data/anibox/danmu-multi-platforms", ""],
                                })
                                .to_string()
                                    + "\n";
                                write_from_reader(&tx, &line);
                                let app3 = app2.clone();
                                tauri::async_runtime::spawn(async move {
                                    let st = app3.state::<crate::AppState>();
                                    let mut cfg = st.config.read().await.clone();
                                    cfg.danmu_multi_platforms = list.clone();
                                    if let Err(e) = crate::config::save(&app3, &cfg).await {
                                        crate::libmpv::trace(&format!("[danmu] 播放器更新聚合平台落盘失败: {e}"));
                                    } else {
                                        *st.config.write().await = cfg.clone();
                                        let _ = crate::danmaku_shim::write_danmu_config(&cfg);
                                        let _ = app3.emit(
                                            "danmu-settings-changed",
                                            json!({ "danmuMultiPlatforms": list }),
                                        );
                                        crate::libmpv::trace(&format!("[danmu] 播放器更新聚合平台 -> {:?}", cfg.danmu_multi_platforms));
                                    }
                                });
                            }
                        }
                        continue;
                    }
                    if id == DANMU_MULTI_MAX_COUNT_ID {
                        if let Some(raw) = v.get("data").and_then(|x| x.as_str()) {
                            let s = raw.trim().trim_matches('"');
                            if let Ok(n) = s.parse::<usize>() {
                                let capped = n.min(500_000);
                                let line = json!({
                                    "command": ["set_property", "user-data/anibox/danmu-multi-max-count", ""],
                                })
                                .to_string()
                                    + "\n";
                                write_from_reader(&tx, &line);
                                let app3 = app2.clone();
                                tauri::async_runtime::spawn(async move {
                                    let st = app3.state::<crate::AppState>();
                                    let mut cfg = st.config.read().await.clone();
                                    cfg.danmu_multi_max_count = capped;
                                    if let Err(e) = crate::config::save(&app3, &cfg).await {
                                        crate::libmpv::trace(&format!("[danmu] 播放器更新聚合上限落盘失败: {e}"));
                                    } else {
                                        *st.config.write().await = cfg.clone();
                                        let _ = crate::danmaku_shim::write_danmu_config(&cfg);
                                        let _ = app3.emit(
                                            "danmu-settings-changed",
                                            json!({ "danmuMultiMaxCount": capped }),
                                        );
                                        crate::libmpv::trace(&format!("[danmu] 播放器更新聚合上限 -> {capped}"));
                                    }
                                });
                            }
                        }
                        continue;
                    }
                    if id == 6 {
                        // [lc-093] fullscreen 现在承载两件事：① App 形态（内嵌/全页）的镜像；
                        // ② uosc 底栏双形态的判据（uosc 用 mp.get_property_bool('fullscreen')
                        //    决定显示「极简组」还是「完整组」，见 portable_config/script-opts/uosc.conf）。
                        // 嵌入窗（--wid）下 mpv 的 update_fullscreen_state 会 early-return，
                        // 所以改这个属性只是状态标记，不会动窗口几何（已实测：几何不变）。
                        let on = v.get("data").and_then(|d| d.as_bool()).unwrap_or(false);
                        if integrated {
                            crate::mpv_integrated::set_fullscreen(on);
                        }
                        let mirrored = {
                            let mut g = fs_expect2.lock().unwrap_or_else(|e| e.into_inner());
                            let hit = *g == Some(on);
                            *g = None; // 命中与否都清掉，避免过期期望吞掉后续的真实用户操作
                            hit
                        };
                        if !mirrored {
                            // 用户从 mpv 侧（按键 / uosc 全屏按钮）改的 → 抛给前端切「内嵌 ↔ 全页 + 窗口全屏」
                            let _ = app2.emit("mpv-fullscreen", json!({ "on": on }));
                        }
                        continue;
                    }
                    if !OBSERVED.iter().any(|(i, _)| *i == id) {
                        continue;
                    }
                    if first_event.swap(false, Ordering::SeqCst) {
                        crate::libmpv::trace(&format!("IPC 事件流已通（首个属性变化 id={id}）"));
                    }
                    let _ = app2.emit(
                        "mpv-event",
                        json!({ "event": "property-change", "id": id, "data": v.get("data").cloned().unwrap_or(Value::Null) }),
                    );
                }
                // [lc-104] mpv 退出（关窗 / 崩溃 / 被杀）→ **必须**隐藏宿主窗并撤洞。
                // 否则页面里会留下一个"坑"：洞还在挖，但宿主窗后面没人画（子窗消失后不会自动擦底），
                // 于是透出主窗的亚克力浅色底 —— 就是用户报的「把 mpv 窗口关闭后那里直接是个坑」。
                // [lc-106] 独立窗口模式：mpv 自己的窗没了就是没了，无需处理页面上的"坑"。
                //
                // [progress] 读线程结束 = mpv 已退出（关窗/崩溃/被杀）。此时 mpv 不可能再发
                // `end-file`，若不在这里补一个「结束」事件，前端最后一小段进度就永远不会 flush。
                // 统一走 `mpv-load {phase:"ended"}`（前端在 ended 里结算进度；重复结算幂等）。
                // [progress] 同时由 Rust 直接落盘一次（App 正在退出时前端 invoke 可能来不及）。
                // 立即清空所有未完成的请求回包通道，避免等待者空等 5s 超时
                pending2.lock().unwrap_or_else(|e| e.into_inner()).clear();
                crate::fnos_progress::flush_on_exit(app2.clone());
                // [speed] mpv 退出：把最后一次调速立即落盘（防抖线程可能被进程一起带走）。
                crate::playback_speed::flush(&app2);
                // 一体模式兜底：mpv 被 Alt+F4 / 外部结束时，把隐藏中的主窗按最后坐标恢复出来。
                if integrated {
                    crate::mpv_integrated::on_mpv_died(&app2);
                }
                let _ = app2.emit(
                    "mpv-load",
                    json!({ "phase": "ended", "reason": "ipc-closed" }),
                );
                crate::libmpv::trace("IPC 读线程结束（mpv 退出或管道断开）");
            });
        }

        // ── 4) 观察属性（id 与前端 switch 对齐）
        // [lc-2125] 逐条 trace：连播排障需要确认 id=14(eof-reached) 真的注册上了。
        for (id, prop) in OBSERVED {
            let r = session
                .command(json!(["observe_property", id, prop]))
                .await;
            if r.is_err() || prop == "eof-reached" {
                crate::libmpv::trace(&format!(
                    "observe_property id={id} prop={prop} -> {}",
                    if r.is_ok() { "ok" } else { "FAIL" }
                ));
            }
        }

        Ok(session)
    }

    /// [lc-1558] 发一条命令但**不等回包**（fire-and-forget）。
    ///
    /// 实测：mpv 启动/加载期事件循环被脚本、滤镜、D3D 初始化占住，等回包的命令
    /// 会卡数秒（单条 set 实测 2.7~3.5s，连 loadfile 也一样）。播放链路里那些
    /// "发了就完事"的命令（loadfile 本体、清理 referrer/header、set pause、
    /// set force-media-title）用这个发送 —— 成败由事件侧兜底（end-file error → mpv-end）。
    pub async fn command_no_reply(&self, cmd: Value) {
        let rid = self.next_id.fetch_add(1, Ordering::SeqCst);
        let line = json!({ "command": cmd, "request_id": rid }).to_string() + "
";
        let tx = Arc::clone(&self.tx);
        // [lc-1558] 写管道放**阻塞线程**（spawn_blocking）：mpv 启动/加载期事件循环被占、
        // 可能暂时不读管道 ⇒ 同步写在 async 上下文里会把 executor 线程一起拖住。
        // 交给 blocking 池后：最多占一个池线程，executor 与其它命令完全不受影响；
        // mpv 一腾出手就会读走数据，write 自然完成。
        let _ = tokio::task::spawn_blocking(move || {
            let mut guard = tx.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(f) = guard.as_mut() {
                let _ = f.write_all(line.as_bytes());
                let _ = f.flush();
            }
        })
        .await;
    }

    /// 发一条命令（JSON 数组）并等回包（5s 异步超时，不阻塞 Tokio executor 工作线程）
    pub async fn command(&self, cmd: Value) -> Result<Value, String> {
        let rid = self.next_id.fetch_add(1, Ordering::SeqCst);
        let (tx, rx) = oneshot::channel();
        self.pending
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(rid, tx);
        // [lc-2233] 写管道挪到 blocking 线程（与 command_no_reply 同口径）：
        // 同步句柄的写虽已由门控读消除长期阻塞，但任何一次写短暂等待都不该
        // 占住 async executor 线程。
        let line = json!({ "command": cmd, "request_id": rid }).to_string() + "\n";
        let wtx = Arc::clone(&self.tx);
        let wrote: Result<(), String> = tokio::task::spawn_blocking(move || {
            let mut guard = wtx.lock().unwrap_or_else(|e| e.into_inner());
            let Some(f) = guard.as_mut() else {
                return Err("mpv 进程已退出".to_string());
            };
            f.write_all(line.as_bytes())
                .and_then(|_| f.flush())
                .map_err(|e| format!("写 IPC 失败: {e}"))
        })
        .await
        .unwrap_or_else(|e| Err(format!("写 IPC 任务失败: {e}")));
        if let Err(e) = wrote {
            self.pending
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .remove(&rid);
            return Err(e);
        }
        match tokio::time::timeout(std::time::Duration::from_secs(5), rx).await {
            Ok(Ok(v)) => {
                let err = v.get("error").and_then(|e| e.as_str()).unwrap_or("success");
                if err == "success" {
                    Ok(v)
                } else {
                    Err(err.to_string())
                }
            }
            Ok(Err(_)) => {
                self.pending
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .remove(&rid);
                Err("mpv IPC 通道已关闭".into())
            }
            Err(_) => {
                self.pending
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .remove(&rid);
                Err("mpv 响应超时".into())
            }
        }
    }

    /// 进程是否已退出
    pub async fn is_dead(&self) -> bool {
        let pid = *self.pid.lock().unwrap_or_else(|e| e.into_inner());
        match pid {
            // [lc-1900] 不再 spawn tasklist：关机阶段 CreateProcess 会以 0xc0000142 失败并
            // 弹出「tasklist.exe - Application Error」模态框，反而把系统关机拖住。
            // 直接走 OpenProcess + GetExitCodeProcess（零外部进程）。
            Some(pid) => !crate::winproc::pid_alive(pid),
            None => true,
        }
    }

    /// 停止播放（回 idle），实例保留
    pub async fn stop(&self) -> Result<(), String> {
        self.command(json!(["stop"])).await.map(|_| ())
    }

    /// [lc-093] 把 App 形态（内嵌=false / 全页全屏=true）镜像到 mpv 的 `fullscreen` 属性。
    /// 该属性是 uosc 底栏「极简 / 完整」双形态的判据；嵌入窗下它只是状态标记，不动窗口几何。
    /// 写入前先记下期望值，观测线程据此识别「这是自己写的」而不回声给前端。
    pub async fn set_ui_fullscreen(&self, on: bool) -> Result<(), String> {
        *self.fs_expect.lock().unwrap_or_else(|e| e.into_inner()) = Some(on);
        let r = self
            .command(json!(["set", "fullscreen", if on { "yes" } else { "no" }]))
            .await;
        if r.is_err() {
            *self.fs_expect.lock().unwrap_or_else(|e| e.into_inner()) = None; // 写失败 → 清掉期望，别吞后续真实事件
        }
        r.map(|_| ())
    }

    /// 退出 mpv 并销毁内嵌子窗
    pub async fn shutdown(&self) {
        let pid_now = *self.pid.lock().unwrap_or_else(|e| e.into_inner());
        // [lc-1900] 会话正在结束（Windows 关机/注销）：连 IPC quit 都不发（最坏会卡 5s 等回包），
        // 直接 TerminateProcess 收掉，避免系统判「本程序阻止关机」。
        if crate::winproc::session_ending() {
            if let Some(pid) = pid_now {
                crate::winproc::terminate(pid);
                crate::winproc::untrack(pid);
            }
            *self.tx.lock().unwrap_or_else(|e| e.into_inner()) = None;
            return;
        }
        let _ = self.command(json!(["quit"])).await;
        if let Some(pid) = pid_now {
            #[cfg(target_os = "windows")]
            {
                // [lc-1841] Windows 也要给优雅退出机会（对齐下方 mac/linux 注释早已写明的坑）：
                // 200ms 后直接 taskkill /F 硬杀会跳过 auto-save-state.lua 的 on_unload
                // 保存钩子 → watch-later 丢失 → 下次从头播（用户实测「记录 70% 却从头开始」
                // 的根因之一；播放中的周期保存也只在暂停时才真正落盘）。
                // 顺序：IPC quit 已发 → 轮询等自退（≤1.2s）→ TerminateProcess 兜底
                // （[lc-1900] 不再 taskkill：退出路径禁止 spawn 外部进程，见 winproc 模块头）。
                for _ in 0..8 {
                    if self.is_dead().await {
                        break;
                    }
                    tokio::time::sleep(std::time::Duration::from_millis(150)).await;
                }
                if !self.is_dead().await {
                    // mpv 有独立的窗口消息循环，TerminateProcess 等价于原来的 taskkill /F。
                    crate::winproc::terminate(pid);
                }
            }
            // [macos/linux] 不要直接 `kill -9`：那会跳过 mpv 的正常退出流程（写 watch_later /
            // 关窗 / 落盘），下次起播可能丢续播点。顺序改为：
            //   ① 等 IPC `quit` 让 mpv 自己退（最多 ~1.2s）
            //   ② 仍在 → SIGTERM（再等最多 ~1s）
            //   ③ 还在 → 才 SIGKILL 兜底
            // 参考项目 node-mpv 也是「发 quit 命令 + 等进程退出」这一路。
            #[cfg(not(target_os = "windows"))]
            {
                for _ in 0..8 {
                    if self.is_dead().await {
                        break;
                    }
                    tokio::time::sleep(std::time::Duration::from_millis(150)).await;
                }
                if !self.is_dead().await {
                    let _ = tokio::process::Command::new("kill")
                        .args(["-TERM", &pid.to_string()])
                        .output()
                        .await;
                    for _ in 0..10 {
                        if self.is_dead().await {
                            break;
                        }
                        tokio::time::sleep(std::time::Duration::from_millis(100)).await;
                    }
                }
                if !self.is_dead().await {
                    let _ = tokio::process::Command::new("kill")
                        .args(["-9", &pid.to_string()])
                        .output()
                        .await;
                }
            }
            // 已收掉：从「退出时必须收掉」的名单里移除。
            crate::winproc::untrack(pid);
        }
        *self.tx.lock().unwrap_or_else(|e| e.into_inner()) = None;
    }
}

// ───────────────────────── 单测（纯逻辑，不触网） ─────────────────────────

#[cfg(test)]
mod tests {
    use super::*;

    /// [lc-2106] 「一串数字」标题判定：单条 loadfile 时 mpv 会把 URL 末段当标题
    /// （短剧本地流 `…/9137b473cc869d0047cbea45.mp4`）。这类必须丢弃，保留真实标题。
    #[test]
    fn hash_like_titles_are_rejected() {
        // 应丢弃（URL 末段 / 纯数字）
        for bad in [
            "9137b473cc869d0047cbea45.mp4",
            "39e097037c20f2f78165a62d.mp4",
            "9137b473cc869d0047cbea45",
            "1234567890123",
            "550e8400-e29b-41d4-a716-446655440000",
        ] {
            assert!(looks_like_hash_name(bad), "应判定为文件名式标题: {bad}");
        }
        // 必须保留（真实剧集标题）
        for good in [
            "一口老井通三代我在九零年代带下岗女工翻身 第1集",
            "第1集",
            "50块钱的寿宴",
            "S01E03",
        ] {
            assert!(!looks_like_hash_name(good), "不应误伤真实标题: {good}");
        }
    }

    /// [lc-1748] http-header-fields 的 obs-fold 硬约束：字段分隔符必须是 `,` 而非 `, `。
    /// 实测（本机 mpv + 本地 HTTP 探针）：`, ` 分隔时 ffmpeg 把带前导空格的第二个字段
    /// 折进 Referer 的值（`"https://x/\r\n User-Agent: …"`）→ 防盗链 CDN 403/404。
    #[test]
    fn header_fields_join_without_space() {
        let (_, _, hf) = normalize_http_headers(Some("https://ref.test/"), Some("UA"));
        assert_eq!(hf.as_deref(), Some("Referer: https://ref.test/"));
        // 多字段也不允许出现 ", "（当前只有 Referer 一种，此处防回归写死）
        assert!(!hf.unwrap().contains(", "), "分隔符不得带空格（obs-fold 会折坏上一个头）");
    }

    /// [lc-1748] UA 不进 http-header-fields：UA 值自带逗号（KHTML, like Gecko），
    /// mpv 的 string-list 按逗号切分会把 UA 撕碎 —— 只允许 --user-agent / IPC user-agent 下发。
    #[test]
    fn user_agent_never_rides_header_fields() {
        let ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
        let args = http_header_args(Some("https://ref.test/"), Some(ua));
        // 命令行形态：referrer/user-agent 各自一个参数；header-fields 只含 Referer
        assert!(args.contains(&format!("--referrer=https://ref.test/")));
        assert!(args.contains(&format!("--user-agent={ua}")));
        let hf = args.iter().find(|a| a.starts_with("--http-header-fields=")).unwrap();
        assert_eq!(hf, "--http-header-fields=Referer: https://ref.test/");
        assert!(!hf.contains("Mozilla"), "UA 值（含逗号）绝不能进 http-header-fields");
    }

    /// [lc-1748] 值里含逗号的 Referer 不进 http-header-fields（进去必被撕碎，宁缺毋滥；
    /// mpv 侧仍带 --referrer，主流路径不受影响）。
    #[test]
    fn comma_in_referer_drops_header_fields_entry() {
        let (_, _, hf) = normalize_http_headers(Some("https://a.test/?x=1,y=2"), Some("UA"));
        assert!(hf.is_none(), "含逗号的值进 list 会被切碎，应整条丢弃");
    }

    /// 空头：什么参数都不出。
    #[test]
    fn empty_headers_produce_no_args() {
        assert!(http_header_args(None, None).is_empty());
        assert!(http_header_args(Some("  "), Some("")).is_empty());
    }

    /// [lc-2230] 额外头（夸克 HLS 的 Cookie）进 header-fields：两条硬约束同样适用——
    /// 值含逗号丢弃、UA/Referer 不重复。Cookie 串本身没有逗号，正常通过。
    #[test]
    fn extra_headers_ride_header_fields() {
        let cookie = "__pus=abc; __puus=def";
        let args = http_header_args_extra(
            Some("https://pan.quark.cn/"),
            Some("Mozilla/5.0 (Windows NT 10.0) Chrome/139"),
            &[("Cookie".to_string(), cookie.to_string())],
        );
        let hf = args.iter().find(|a| a.starts_with("--http-header-fields=")).unwrap();
        assert_eq!(
            hf,
            &format!("--http-header-fields=Referer: https://pan.quark.cn/,Cookie: {cookie}")
        );
        // UA 仍走专用参数，不能被塞进 header-fields
        assert!(!hf.contains("Mozilla"));
    }

    #[test]
    fn extra_headers_filter_dangerous_values() {
        // 值含逗号 → 丢弃（会被 mpv 的 string-list 撕碎）
        let (_, _, hf) = normalize_http_headers_extra(
            None,
            None,
            &[("X-Bad".to_string(), "a,b".to_string())],
        );
        assert!(hf.is_none());
        // UA / Referer 有专用参数，即便误传也不重复
        let (_, _, hf) = normalize_http_headers_extra(
            Some("https://r.test/"),
            None,
            &[
                ("User-Agent".to_string(), "UA".to_string()),
                ("Referer".to_string(), "https://dup.test/".to_string()),
                ("Cookie".to_string(), "k=v".to_string()),
            ],
        );
        let hf = hf.unwrap();
        assert_eq!(hf, "Referer: https://r.test/,Cookie: k=v");
        // 空值 / 空名不产生条目
        let (_, _, hf) = normalize_http_headers_extra(
            None,
            None,
            &[("Cookie".to_string(), "  ".to_string()), ("".to_string(), "v".to_string())],
        );
        assert!(hf.is_none());
    }

    /// [lc-2053] 启动窗口 = 主窗物理宽度、高按 16:9：和软件差不多大且无上下黑边。
    /// 本机主窗 2160x1350（150% 下 1440x900）→ 2160x1215（严格 16:9）。
    #[test]
    fn window_size_matches_app_width_in_16_9() {
        let (w, h) = window_size_for(2160, Some((2560, 1440)));
        assert_eq!(w, 2160);
        assert_eq!(h, 1215);
        // 16:9 片源铺满宽度后，上下多余像素必须为 0（这是用户主诉的黑边）
        let content_h = w as f64 * 9.0 / 16.0;
        assert!((content_h - h as f64).abs() < 1.5, "上下黑边不为零：{w}x{h}");
    }

    /// [lc-2053] 窗口比屏幕还大 / 高超工作区时收边，且收边后仍是 16:9。
    #[test]
    fn window_size_clamps_to_work_area_keeping_16_9() {
        // 主窗比屏幕宽（外接小屏）：宽度收到工作区 94%
        let (w, h) = window_size_for(3000, Some((1920, 1080)));
        assert_eq!(w, (1920.0 * 0.94f64).round() as u32);
        let ratio = w as f64 / h as f64;
        assert!((ratio - 16.0 / 9.0).abs() < 0.02, "比例跑偏：{w}x{h}");
        // 高度吃紧（超宽屏主窗）：1400 宽按 16:9 得 787，工作区高 600*0.94=564 → 反推宽度
        let (w2, h2) = window_size_for(1400, Some((1200, 600)));
        assert_eq!(h2, (600.0 * 0.94f64).round() as u32);
        let ratio2 = w2 as f64 / h2 as f64;
        assert!((ratio2 - 16.0 / 9.0).abs() < 0.02, "比例跑偏：{w2}x{h2}");
    }

    /// [lc-2053] 取不到显示器信息 / 工作区为 0 时，直接按主窗宽度走（不能算不出尺寸）。
    #[test]
    fn window_size_works_without_monitor_info() {
        assert_eq!(window_size_for(2160, None), (2160, 1215));
        assert_eq!(window_size_for(2160, Some((0, 0))), (2160, 1215));
        // 主窗布局未完成（极小值）时给一个下限宽度，不产生荒谬尺寸
        let (w, h) = window_size_for(10, None);
        assert_eq!(w, 320);
        assert_eq!(h, 180);
    }
}
