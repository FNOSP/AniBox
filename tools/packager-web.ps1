#!/usr/bin/env pwsh
#Requires -Version 7.0
<#
.SYNOPSIS
    AniBox 打包网页版 GUI（cmd 启动器闪没 → 本地 HTTP 服务 → 自动开浏览器）。
.DESCRIPTION
    形态回归网页打包器（fpk 时代 build-fpk.exe --serve 的同款交互）：
      · 打包GUI.cmd 用 start -WindowStyle Hidden 启动本脚本，cmd 即退无黑框；
      · 本脚本起 HttpListener（http://localhost:8201/，端口占用则顺延）并自动开浏览器；
      · 页面表单（版本号 / 出包位置 / 覆盖开关）+ 终端风日志区实时滚动；
      · 构建子进程 stdout+stderr 双管道，各挂一个 C# 泵任务（Add-Type 内联编译，
        线程池执行纯 .NET 代码，无 runspace 依赖）实时读进内存行缓冲——管道永有
        读端（lc-1814 死锁根因是无读端），且不用 cmd 重定向落盘：实测 cmd 的
        重定向句柄不共享读，构建期间父进程 ReadAllBytes 必抛「正由另一进程使用」；
      · 子 pwsh 内设 UTF8 输出 + PlainText 渲染（lc-1817）；
      · /api/poll 按块号增量回放（offset=已消费块数），\r 进度行由前端做行内替换；
      · 构建结束收割：收集 NSIS 安装包到出包位置（覆盖 / 时间戳命名）+ SHA-256，
        收集过程同样进日志缓冲，完整展示到网页。
    ANIBOX_PACKAGER_BUILD_SCRIPT 环境变量可替换被调构建脚本（测试用），默认
    tools/build-installer.ps1（密钥注入 / 失败重试 / 产物校验逻辑不变）。
    仅本地构建，无任何上传动作。
#>
[CmdletBinding()]
param(
    [int]$Port = 8201,       # 起始端口，被占用则顺延（最多试 8 个）
    [switch]$NoBrowser
)
$ErrorActionPreference = 'Stop'

# 直接 `pwsh -File` 运行时兜底藏 console（cmd 启动器场景本身已无窗口）
Add-Type -Name U32 -Namespace Native -MemberDefinition '
[DllImport("kernel32.dll")] public static extern IntPtr GetConsoleWindow();
[DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int cmd);'
$consoleH = [Native.U32]::GetConsoleWindow()
if ($consoleH -ne [IntPtr]::Zero) { [Native.U32]::ShowWindow($consoleH, 0) | Out-Null }   # 0 = SW_HIDE

# 构建输出的泵任务：线程池里逐块读管道写进共享缓冲（纯 C#，不需要 runspace）
if (-not ('AniBoxPackager.LogPump' -as [type])) {
    Add-Type -TypeDefinition @'
namespace AniBoxPackager {
    public static class LogPump {
        public static System.Threading.Tasks.Task Start(System.IO.TextReader reader,
            System.Collections.Generic.List<string> sink, object gate) {
            return System.Threading.Tasks.Task.Run(() => {
                try {
                    var buf = new char[8192];
                    while (true) {
                        int n = reader.Read(buf, 0, buf.Length);
                        if (n <= 0) break;
                        var s = new string(buf, 0, n);
                        lock (gate) { sink.Add(s); }
                    }
                } catch { }
            });
        }
    }
}
'@
}

$RepoRoot  = Split-Path -Parent $PSScriptRoot
$HtmlPath  = Join-Path $PSScriptRoot 'packager-web.html'
$StateFile = Join-Path $env:APPDATA 'com.anibox.app\packager-gui.json'
$Utf8NoBom = New-Object System.Text.UTF8Encoding($false)

# ── 状态记忆（沿用 packager-gui.json，与旧 WinForms 版互通）──
$prefs = @{ OutDir = Join-Path $RepoRoot 'release'; Overwrite = $true; LastVersion = '' }
if (Test-Path -LiteralPath $StateFile) {
    try {
        $j = Get-Content -LiteralPath $StateFile -Raw | ConvertFrom-Json
        if ($j.outDir)     { $prefs.OutDir     = $j.outDir }
        if ($null -ne $j.overwrite) { $prefs.Overwrite = [bool]$j.overwrite }
        if ($j.lastVersion) { $prefs.LastVersion = $j.lastVersion }
    } catch {}
}
function Save-Prefs {
    try {
        $dir = Split-Path -Parent $StateFile
        if (-not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
        @{ outDir = $prefs.OutDir; overwrite = $prefs.Overwrite; lastVersion = $prefs.LastVersion } |
            ConvertTo-Json | Set-Content -LiteralPath $StateFile -Encoding utf8
    } catch {}
}

function Get-ConfVersion {
    try {
        return (Get-Content -LiteralPath (Join-Path $RepoRoot 'src-tauri/tauri.conf.json') -Raw |
            ConvertFrom-Json).version
    } catch { return '4.1.0' }
}

function Get-CrateTotal {
    # cargo 在管道下不输出 Building [x/y] 进度条（TTY 专属），网页端进度靠 Compiling
    # 行计数，此总数（Cargo.lock 的 [[package]] 数）作分母
    try {
        $cargo = Get-Content -LiteralPath (Join-Path $RepoRoot 'src-tauri/Cargo.lock') -Raw
        return ([regex]::Matches($cargo, '(?m)^\[\[package\]\]')).Count
    } catch { return 0 }
}

# ── 运行态（单构建互斥：$Run.State 即状态机）──
$script:Run = @{
    State     = 'idle'      # idle | building | success | failed
    Proc      = $null
    LogLines  = New-Object System.Collections.Generic.List[string]   # 输出块（含原始 \r\n）
    LogLock   = New-Object object
    ReadTasks = @()
    Version   = ''
    OutDir    = $prefs.OutDir
    Overwrite = [bool]$prefs.Overwrite
    Crates    = 0
    ExitCode  = $null
    StartedAt = $null       # DateTime
    EndedAt   = $null
    Artifact  = $null       # @{ path; sizeMB; sha256 }
}
$script:StopRequested = $false

function Append-Log([string]$text) {
    # 构建流程旁路信息（版本写入 / 收集产物 / 失败原因）与子进程输出同缓冲 → 网页完整可见。
    # PowerShell 无 lock 语句；Monitor 与 C# 泵侧 lock(gate) 同一对象互斥。
    [System.Threading.Monitor]::Enter($script:Run.LogLock)
    try { [void]$script:Run.LogLines.Add($text + "`r`n") } finally { [System.Threading.Monitor]::Exit($script:Run.LogLock) }
}

function Complete-Build {
    # 子进程已退出：等泵任务排干尾段再收割（幂等，只在 building 态进入）
    if ($script:Run.ReadTasks.Count -gt 0) {
        try { [void][System.Threading.Tasks.Task]::WaitAll($script:Run.ReadTasks.ToArray(), 3000) } catch {}
    }
    $script:Run.ExitCode = $script:Run.Proc.ExitCode
    $script:Run.EndedAt  = Get-Date
    if ($script:Run.ExitCode -ne 0) {
        $script:Run.State = 'failed'
        Append-Log "构建失败（code $($script:Run.ExitCode)，详见上方日志）"
        return
    }
    Append-Log "3/4 收集安装包到 $($script:Run.OutDir) …"
    try {
        $out = $script:Run.OutDir
        if (-not (Test-Path -LiteralPath $out)) { New-Item -ItemType Directory -Force -Path $out | Out-Null }
        $ver  = $script:Run.Version
        $name = "AniBox_${ver}_x64-setup.exe"
        $src  = Join-Path $RepoRoot "src-tauri\target\release\bundle\nsis\$name"
        if (-not (Test-Path -LiteralPath $src)) {
            $src = Get-ChildItem -LiteralPath (Join-Path $RepoRoot 'src-tauri\target\release\bundle\nsis') -Filter '*setup.exe' |
                Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
        }
        if (-not $src -or -not (Test-Path -LiteralPath $src)) {
            Append-Log '未找到安装包产物'
            $script:Run.State = 'failed'
            return
        }
        $dest = Join-Path $out $name
        if ((Test-Path -LiteralPath $dest) -and -not $script:Run.Overwrite) {
            $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
            $dest  = Join-Path $out "AniBox_${ver}_x64-setup.$stamp.exe"
            Append-Log '同名安装包存在：改用时间戳文件名'
        }
        Copy-Item -LiteralPath $src -Destination $dest -Force
        $sha = (Get-FileHash -LiteralPath $dest -Algorithm SHA256).Hash
        $mb  = [math]::Round((Get-Item -LiteralPath $dest).Length / 1MB, 2)
        $script:Run.Artifact = @{ path = $dest; sizeMB = $mb; sha256 = $sha }
        Append-Log "4/4 完成：$dest"
        Append-Log ("大小 {0} MB，SHA-256 {1}" -f $mb, $sha)
        $script:Run.State = 'success'
        $prefs.OutDir = $out; $prefs.Overwrite = [bool]$script:Run.Overwrite; $prefs.LastVersion = $ver
        Save-Prefs
    } catch {
        Append-Log "收集安装包异常：$($_.Exception.Message)"
        $script:Run.State = 'failed'
    }
}

function Start-Build([string]$ver, [bool]$over, [string]$out) {
    if ($script:Run.State -eq 'building') { throw '构建进行中，请等待完成' }
    if ($ver -notmatch '^\d+(\.\d+){1,3}$') { throw '版本号格式：数字点分（如 4.1.0）' }
    if (-not $out) { throw '出包位置不能为空' }

    [System.Threading.Monitor]::Enter($script:Run.LogLock)
    try { $script:Run.LogLines.Clear() } finally { [System.Threading.Monitor]::Exit($script:Run.LogLock) }
    $script:Run.Version   = $ver
    $script:Run.OutDir    = $out
    $script:Run.Overwrite = $over
    $script:Run.Crates    = Get-CrateTotal
    $script:Run.ExitCode  = $null
    $script:Run.EndedAt   = $null
    $script:Run.Artifact  = $null

    $confVer = Get-ConfVersion
    if ($ver -ne $confVer) {
        Append-Log "1/4 写入版本号 $ver（tauri.conf.json + Cargo.toml）…"
        # 同值跳过改写（防 JSON 被无谓重排——lc-1814 顺修）
        $confP = Join-Path $RepoRoot 'src-tauri/tauri.conf.json'
        $conf = Get-Content -LiteralPath $confP -Raw | ConvertFrom-Json
        $conf.version = $ver
        $conf | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath $confP -Encoding utf8
        $cargoP = Join-Path $RepoRoot 'src-tauri/Cargo.toml'
        $cargo  = Get-Content -LiteralPath $cargoP -Raw
        $cargo  = [regex]::Replace($cargo, '(?m)^(version\s*=\s*)"[^"]+"', "`$1`"$ver`"", 1)
        Set-Content -LiteralPath $cargoP -Value $cargo -Encoding utf8
    } else {
        Append-Log "1/4 版本与 tauri.conf.json 一致（$ver），跳过改写"
    }
    Append-Log "2/4 运行构建脚本（密钥注入 + 重试 + SHA-256）…"

    # 双管道 + 双泵：stdout/stderr 都有专用读任务（lc-1814 死锁根因是 stderr 无读端）；
    # [lc-1817] 子 pwsh 内设 UTF8 输出（-File 不支持前置语句，用 -Command 包装），
    #           PlainText 渲染剥离 Write-Host 的 ANSI 色序列。
    $buildScript = if ($env:ANIBOX_PACKAGER_BUILD_SCRIPT) { $env:ANIBOX_PACKAGER_BUILD_SCRIPT }
                   else { "$RepoRoot/tools/build-installer.ps1" }
    $inner = "[Console]::OutputEncoding=[System.Text.Encoding]::UTF8; " +
             "`$PSStyle.OutputRendering='PlainText'; & '$buildScript'"
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = 'pwsh'
    $psi.Arguments = "-NoProfile -ExecutionPolicy Bypass -Command `"$inner`""
    $psi.WorkingDirectory = $RepoRoot
    $psi.UseShellExecute  = $false
    $psi.CreateNoWindow   = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError  = $true
    $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8
    $psi.StandardErrorEncoding  = [System.Text.Encoding]::UTF8
    $proc = [System.Diagnostics.Process]::Start($psi)
    $script:Run.Proc = $proc
    $t1 = [AniBoxPackager.LogPump]::Start($proc.StandardOutput, $script:Run.LogLines, $script:Run.LogLock)
    $t2 = [AniBoxPackager.LogPump]::Start($proc.StandardError,  $script:Run.LogLines, $script:Run.LogLock)
    $script:Run.ReadTasks = @($t1, $t2)
    $script:Run.StartedAt = Get-Date
    $script:Run.State     = 'building'

    $prefs.OutDir = $out; $prefs.Overwrite = $over; $prefs.LastVersion = $ver
    Save-Prefs
}

# ── HTTP 响应小工具 ──
function Send-Json($ctx, [int]$status, $obj) {
    $bytes = [Text.Encoding]::UTF8.GetBytes(($obj | ConvertTo-Json -Depth 8 -Compress))
    $ctx.Response.StatusCode = $status
    $ctx.Response.ContentType = 'application/json; charset=utf-8'
    $ctx.Response.ContentLength64 = $bytes.Length
    $ctx.Response.OutputStream.Write($bytes, 0, $bytes.Length)
    $ctx.Response.OutputStream.Close()
}
function Read-BodyJson($req) {
    $reader = New-Object System.IO.StreamReader($req.InputStream, [Text.Encoding]::UTF8)
    $raw = $reader.ReadToEnd()
    if (-not $raw) { return $null }
    return ($raw | ConvertFrom-Json)
}

function Invoke-Poll($ctx) {
    # 收割检查（幂等）：轮询请求即收割触发点
    if ($script:Run.State -eq 'building' -and $script:Run.Proc -and $script:Run.Proc.HasExited) {
        Complete-Build
    }
    # offset = 已消费的块号（绝对计数）；缓冲裁剪后可读起点右移，客户端重放请求自动落到起点
    $idx = 0
    try { $idx = [int]$ctx.Request.QueryString['offset'] } catch { $idx = 0 }
    $chunk = ''
    $total = 0
    # 注意：scriptblock 经 & 调用是新子作用域，块内赋值不回写调用者变量 → 内联 Monitor
    [System.Threading.Monitor]::Enter($script:Run.LogLock)
    try {
        $total = $script:Run.LogLines.Count
        if ($idx -lt 0 -or $idx -gt $total) { $idx = $total }
        if ($idx -lt $total) {
            $chunk = -join $script:Run.LogLines.GetRange($idx, $total - $idx)
        }
    } finally { [System.Threading.Monitor]::Exit($script:Run.LogLock) }
    Send-Json $ctx 200 @{
        state      = $script:Run.State
        confVersion = (Get-ConfVersion)
        lastVersion = $prefs.LastVersion
        version    = $script:Run.Version
        outDir     = $script:Run.OutDir
        overwrite  = [bool]$script:Run.Overwrite
        crates     = $script:Run.Crates
        exitCode   = $script:Run.ExitCode
        startedAt  = $(if ($script:Run.StartedAt) { $script:Run.StartedAt.ToString('o') } else { $null })
        endedAt    = $(if ($script:Run.EndedAt)   { $script:Run.EndedAt.ToString('o') }   else { $null })
        artifact   = $script:Run.Artifact
        logOffset  = $total
        chunk      = $chunk
    }
}

function Invoke-Start($ctx) {
    $body = Read-BodyJson $ctx.Request
    $ver  = [string]$body.version
    $over = [bool]$body.overwrite
    $out  = [string]$body.outDir
    try {
        Start-Build $ver $over $out
        Send-Json $ctx 200 @{ ok = $true }
    } catch {
        $code = if ($_.Exception.Message -match '构建进行中') { 409 } else { 400 }
        Send-Json $ctx $code @{ error = $_.Exception.Message }
    }
}

function Invoke-Stop($ctx) {
    # 停止当前构建：杀启动的进程树（构建入口 pwsh 及其 npm/tauri/cargo/rustc 后代）
    if ($script:Run.State -ne 'building' -or -not $script:Run.Proc) {
        Send-Json $ctx 409 @{ error = '当前没有进行中的构建' }; return
    }
    try { $script:Run.Proc.Kill($true) } catch {}
    Send-Json $ctx 200 @{ ok = $true }   # 收割由下一次 poll 触发（HasExited → failed）
}

function Invoke-OpenDir($ctx) {
    $body = Read-BodyJson $ctx.Request
    $path = [string]$body.path
    if (-not ($path -and (Test-Path -LiteralPath $path))) {
        Send-Json $ctx 400 @{ error = '路径不存在' }; return
    }
    Start-Process explorer.exe "/select,`"$path`""
    Send-Json $ctx 200 @{ ok = $true }
}

# ── 监听端口：占用则顺延（最多 8 个）──
$listener = $null
$boundPort = 0
foreach ($p in ($Port..($Port + 7))) {
    $l = New-Object System.Net.HttpListener
    $l.Prefixes.Add("http://localhost:$p/")
    try { $l.Start(); $listener = $l; $boundPort = $p; break }
    catch { try { $l.Close() } catch {} }
}
if (-not $listener) {
    Write-Error "端口 $Port..$($Port + 7) 全部被占用，无法启动打包服务"
    exit 1
}

if (-not $NoBrowser) { Start-Process "http://localhost:$boundPort/" }

try {
    while ($listener.IsListening -and -not $script:StopRequested) {
        $ctx = $listener.GetContext()
        try {
            $path = $ctx.Request.Url.AbsolutePath
            switch ($path) {
                '/' {
                    $html = [IO.File]::ReadAllText($HtmlPath)
                    $bytes = [Text.Encoding]::UTF8.GetBytes($html)
                    $ctx.Response.ContentType = 'text/html; charset=utf-8'
                    $ctx.Response.ContentLength64 = $bytes.Length
                    $ctx.Response.OutputStream.Write($bytes, 0, $bytes.Length)
                    $ctx.Response.OutputStream.Close()
                }
                '/api/poll'    { Invoke-Poll $ctx }
                '/api/start'   {
                    if ($ctx.Request.HttpMethod -eq 'POST') { Invoke-Start $ctx }
                    else { Send-Json $ctx 405 @{ error = 'method not allowed' } }
                }
                '/api/stop'    {
                    if ($ctx.Request.HttpMethod -eq 'POST') { Invoke-Stop $ctx }
                    else { Send-Json $ctx 405 @{ error = 'method not allowed' } }
                }
                '/api/opendir' {
                    if ($ctx.Request.HttpMethod -eq 'POST') { Invoke-OpenDir $ctx }
                    else { Send-Json $ctx 405 @{ error = 'method not allowed' } }
                }
                '/api/shutdown' {
                    if ($script:Run.State -eq 'building') {
                        Send-Json $ctx 409 @{ error = '构建进行中，完成后再退出服务' }
                    } else {
                        Send-Json $ctx 200 @{ ok = $true }
                        $script:StopRequested = $true
                        try { $listener.Stop() } catch {}
                    }
                }
                default {
                    $ctx.Response.StatusCode = 404
                    $ctx.Response.OutputStream.Close()
                }
            }
        } catch {
            try { Send-Json $ctx 500 @{ error = $_.Exception.Message } } catch {}
        }
    }
} finally {
    try { $listener.Stop() } catch {}
}
[Environment]::Exit(0)   # GetContext 可能滞留等待中的连接请求，显式收掉进程
