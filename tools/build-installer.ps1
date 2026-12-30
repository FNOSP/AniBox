#!/usr/bin/env pwsh
#Requires -Version 7.0
<#
.SYNOPSIS
    AniBox 稳定打包脚本（PowerShell 7）。

.DESCRIPTION
    根治 `tauri build` 偶发 "os error 32 / 另一个程序正在使用此文件" 的问题：

    1. 从 secrets/ 读取并注入构建期密钥（已设置的保留，绝不打印值）。
    2. 构建前清理残留进程：anibox.exe（打包期间它会锁住构建产物，
       [用户要求 2026-11-27] 检测到直接自动结束，不再提示人工关闭）+ 构建工具
       残留（cargo / rustc / makensis / link）。
    3. 失败时自动清理残留进程后重试，最多 3 次；占用类错误必重试，
       其它错误若连续两次文本相同（确定性错误）才放弃。
    4. 成功后把 NSIS 安装包复制到 release/，打印路径、大小、SHA-256。
    5. 全程追加写入 release/build.log（带时间戳，不覆盖历史）。

.PARAMETER StopApp
    已废弃（保留兼容 GUI 旧调用）：现在默认就会自动结束 anibox.exe。

.PARAMETER MaxAttempts
    最大构建尝试次数，默认 3。

.PARAMETER RetryDelaySeconds
    文件占用类失败后等待的秒数，默认 15。
#>
[CmdletBinding()]
param(
    [switch]$StopApp,
    [int]$MaxAttempts = 3,
    [int]$RetryDelaySeconds = 15,
    [switch]$AllowDegradedAuthx,
    [switch]$AllowDegradedMirrors,
    [switch]$NoCopyToRelease
)

$ErrorActionPreference = 'Stop'
$utf8NoBom = [System.Text.UTF8Encoding]::new($false)
try {
    [Console]::OutputEncoding = $utf8NoBom
    [Console]::InputEncoding  = $utf8NoBom
} catch {}
$OutputEncoding = $utf8NoBom
$isRedirected = [Console]::IsOutputRedirected
if ($isRedirected -and $PSStyle) {
    $PSStyle.OutputRendering = 'PlainText'
}

$RepoRoot   = Split-Path -Parent $PSScriptRoot          # tools/ -> 仓库根
$ReleaseDir = Join-Path $RepoRoot 'release'
$LogFile    = Join-Path $ReleaseDir 'build.log'

New-Item -ItemType Directory -Force -Path $ReleaseDir | Out-Null
Set-Location -LiteralPath $RepoRoot

# ------------------------------------------------------------------ logging
function Write-Log {
    param(
        [Parameter(Mandatory = $true)][string]$Message,
        [ValidateSet('INFO', 'WARN', 'ERROR', 'OK')][string]$Level = 'INFO'
    )
    $ts   = Get-Date -Format 'yyyy-MM-dd HH:mm:ss'
    $line = "[$ts] [$Level] $Message"
    $color = switch ($Level) {
        'WARN'  { 'Yellow' }
        'ERROR' { 'Red' }
        'OK'    { 'Green' }
        default { 'Gray' }
    }
    if ($isRedirected) {
        [Console]::Out.WriteLine($line)
        [Console]::Out.Flush()
    } else {
        Write-Host $line -ForegroundColor $color
    }
    # [lc-1817] build.log 被别的进程占用（编辑器/资源管理器预览/上次构建残留）时
    # 重试一次再放弃 —— 日志只是佐证，绝不让它中断构建本身。
    try {
        Add-Content -LiteralPath $LogFile -Value $line -Encoding utf8 -ErrorAction Stop
    } catch {
        Start-Sleep -Milliseconds 150
        try { Add-Content -LiteralPath $LogFile -Value $line -Encoding utf8 -ErrorAction Stop } catch {}
    }
}

function Write-Section {
    param([string]$Title)
    Write-Log ('-' * 72)
    Write-Log $Title
    Write-Log ('-' * 72)
}

# ------------------------------------------------------------- secret loading
function Import-SecretFile {
    <#
      读取单个密钥并注入到当前进程环境变量。
      - RawValue : 文件本身就是裸值（bgm-mirror/.secret.local，base64 结尾带 '='）
      否则按 NAME=value 解析，取第一个 '=' 之后的全部内容（保留 base64 padding）。
      已存在的环境变量一律保留，不覆盖、不打印值。
    #>
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$Name,
        [switch]$RawValue
    )

    if (-not [string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($Name, 'Process'))) {
        Write-Log "$Name 已存在于环境中，保留现有值（不覆盖、不打印）。"
        return
    }

    if (-not (Test-Path -LiteralPath $Path)) {
        Write-Log "$Name 未找到密钥文件：$Path" 'WARN'
        return
    }

    $content = Get-Content -LiteralPath $Path -Raw
    if ($null -eq $content) {
        Write-Log "$Name 密钥文件为空：$Path" 'WARN'
        return
    }

    $value = $null
    if ($RawValue) {
        $value = $content.Trim()
    }
    else {
        foreach ($line in ($content -split "`r?`n")) {
            if ($line -match '^\s*([^=]+?)\s*=(.*)$') {
                $key = $matches[1].Trim()
                if ($key -ieq $Name) {
                    $value = $matches[2].Trim()
                    break
                }
            }
        }
    }

    if ([string]::IsNullOrWhiteSpace($value)) {
        Write-Log "$Name 密钥文件存在但没有可用值：$Path" 'WARN'
        return
    }

    [Environment]::SetEnvironmentVariable($Name, $value, 'Process')
    Write-Log "$Name 已加载 <- $Path（值已隐藏）。"
}

# ------------------------------------------------------------ process helpers
$BuildToolNames = @('cargo', 'rustc', 'makensis', 'link')

function Get-BuildToolProcesses {
    $result = @()
    foreach ($name in $BuildToolNames) {
        $result += @(Get-Process -Name $name -ErrorAction SilentlyContinue)
    }
    return @($result)
}

function Stop-BuildToolProcesses {
    param([string]$Reason)
    $procs = Get-BuildToolProcesses
    if ($procs.Count -eq 0) {
        return
    }
    foreach ($p in $procs) {
        try {
            Write-Log "结束构建工具进程 $($p.ProcessName) (PID $($p.Id)) —— $Reason" 'WARN'
            Stop-Process -Id $p.Id -Force -ErrorAction Stop
        }
        catch {
            Write-Log "无法结束 PID $($p.Id)：$($_.Exception.Message)" 'WARN'
        }
    }
    Start-Sleep -Seconds 2
}

function Assert-AppNotRunning {
    # [用户要求 2026-11-27] 打包期间 anibox.exe 会锁住构建产物：检测到直接自动
    # 结束，不再要求人工关闭（此前「检测到只提示」的策略已废弃）。
    $app = @(Get-Process -Name 'anibox' -ErrorAction SilentlyContinue)
    if ($app.Count -eq 0) {
        return
    }
    $pids = ($app | ForEach-Object { $_.Id }) -join ', '
    Write-Log "检测到 anibox.exe (PID $pids) 正在运行，会锁住 src-tauri\target 构建产物，自动结束。" 'WARN'
    $app | Stop-Process -Force
    Start-Sleep -Seconds 2
}

# --------------------------------------------------------------- build logic
$RetryablePatterns = @(
    'os error 32',
    'os error 5',
    '另一个程序正在使用此文件',
    '拒绝访问',
    'Access is denied'
)

function Test-RetryableError {
    param([string]$Text)
    if ([string]::IsNullOrEmpty($Text)) { return $false }
    foreach ($pattern in $RetryablePatterns) {
        if ($Text -match [regex]::Escape($pattern)) {
            return $true
        }
    }
    return $false
}

# ================================================================== main flow
$startedAt = Get-Date

Write-Section "AniBox build-installer 启动  ($($startedAt.ToString('yyyy-MM-dd HH:mm:ss')))"
Write-Log "仓库根目录：$RepoRoot"
Write-Log "日志文件：$LogFile"
Write-Log "提示：若频繁出现文件被锁，可把 src-tauri\target 加入 Windows Defender 排除项（需管理员权限，本脚本不自动修改）。"

# --- 1. 密钥注入与预检 -----------------------------------------------------
Write-Section '步骤 1/4：注入并校验构建期密钥'
Import-SecretFile -Path (Join-Path $RepoRoot 'secrets/bgm-mirror/.secret.local')  -Name 'FNTV_BGM_SECRET'  -RawValue
Import-SecretFile -Path (Join-Path $RepoRoot 'secrets/tmdb-mirror/.secret.local') -Name 'FNTV_TMDB_SECRET'
Import-SecretFile -Path (Join-Path $RepoRoot 'secrets/gh-mirror/.secret.local')   -Name 'FNTV_GH_SECRET'

function Test-KeyValueFile {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][hashtable]$KeyGroups
    )
    $found = @{}
    foreach ($g in $KeyGroups.Keys) { $found[$g] = $false }
    if (Test-Path -LiteralPath $Path) {
        $raw = Get-Content -LiteralPath $Path -Raw -ErrorAction SilentlyContinue
        if ($raw) {
            foreach ($line in ($raw -split "`r?`n")) {
                $t = $line.Trim()
                if (-not $t -or $t.StartsWith('#')) { continue }
                if ($t -match '^([^=]+?)=(.*)$') {
                    $k = $matches[1].Trim()
                    $v = $matches[2].Trim().Trim('"').Trim("'").Trim()
                    if ([string]::IsNullOrWhiteSpace($v)) { continue }
                    foreach ($g in $KeyGroups.Keys) {
                        foreach ($alias in $KeyGroups[$g]) {
                            if ($k -ieq $alias) { $found[$g] = $true }
                        }
                    }
                }
            }
        }
    }
    foreach ($g in $KeyGroups.Keys) {
        if (-not $found[$g] -and -not [string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($g, 'Process'))) {
            $found[$g] = $true
        }
    }
    return $found
}

# 硬性校验飞牛签名材料（secrets/fn-authx.local -> build.rs 编译期注入）
$authxPath = Join-Path $RepoRoot 'secrets/fn-authx.local'
$authxState = Test-KeyValueFile -Path $authxPath -KeyGroups @{
    'ANIBOX_FN_AUTHX_KEY'    = @('ANIBOX_FN_AUTHX_KEY', 'KEY')
    'ANIBOX_FN_AUTHX_SECRET' = @('ANIBOX_FN_AUTHX_SECRET', 'SECRET')
}
$authxMissing = @($authxState.Keys | Where-Object { -not $authxState[$_] })
if ($authxMissing.Count -gt 0) {
    $msg = "缺少飞牛签名材料（$($authxMissing -join ', ')），请检查 secrets/fn-authx.local"
    if (-not $AllowDegradedAuthx) {
        Write-Log "$msg —— 已中止构建（禁止降级打包）。" 'ERROR'
        exit 2
    }
    Write-Log "$msg —— 已按参数放行降级打包。" 'WARN'
} else {
    Write-Log "ANIBOX_FN_AUTHX_KEY / ANIBOX_FN_AUTHX_SECRET 已就绪 <- $authxPath（值已隐藏）。" 'OK'
}

# 网盘开放平台凭据（build.rs 编译期注入）
$cloudPath = Join-Path $RepoRoot 'secrets/cloud-apps.local'
$cloudState = Test-KeyValueFile -Path $cloudPath -KeyGroups @{
    'ANIBOX_115_CLIENT_ID'     = @('DRIVE115_CLIENT_ID')
    'ANIBOX_115_CLIENT_SECRET' = @('DRIVE115_CLIENT_SECRET')
    'ANIBOX_BAIDU_APP_ID'      = @('BAIDU_APP_ID')
    'ANIBOX_BAIDU_APP_SECRET'  = @('BAIDU_APP_SECRET')
    'ANIBOX_123_CLIENT_ID'     = @('CLOUD123_CLIENT_ID')
    'ANIBOX_123_CLIENT_SECRET' = @('CLOUD123_CLIENT_SECRET')
}
$cloudMissing = @($cloudState.Keys | Where-Object { -not $cloudState[$_] })
if ($cloudMissing.Count -eq 0) {
    Write-Log "网盘开放平台凭据（6/6）已就绪 <- $cloudPath（值已隐藏）。" 'OK'
} else {
    Write-Log ("网盘开放平台凭据缺少 $($cloudMissing.Count)/6 项：" + ($cloudMissing -join ', ')) 'WARN'
}

# OpenSubtitles 内置 key（可选）
$openSubPath = Join-Path $RepoRoot 'secrets/opensubtitles.local'
$openSubOk = (-not [string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable('ANIBOX_OPENSUB_KEY', 'Process'))) -or
             ((Test-Path -LiteralPath $openSubPath) -and -not [string]::IsNullOrWhiteSpace((Get-Content -LiteralPath $openSubPath -Raw -ErrorAction SilentlyContinue)))
if ($openSubOk) {
    Write-Log "ANIBOX_OPENSUB_KEY 已就绪 <- $openSubPath（值已隐藏）。" 'OK'
} else {
    Write-Log "ANIBOX_OPENSUB_KEY 未配置（可选功能，其余字幕源不受影响）。" 'WARN'
}

$missing = @()
foreach ($n in @('FNTV_BGM_SECRET', 'FNTV_TMDB_SECRET', 'FNTV_GH_SECRET')) {
    if ([string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($n, 'Process'))) {
        $missing += $n
    }
}
if ($missing.Count -gt 0) {
    $mMsg = "缺少镜像密钥：" + ($missing -join ', ')
    if (-not $AllowDegradedMirrors) {
        Write-Log "$mMsg —— 已中止构建（正式 Windows 包必须完整注入三大自建镜像密钥，防降级）。" 'ERROR'
        exit 2
    }
    Write-Log "$mMsg —— 已按 -AllowDegradedMirrors 放行降级打包。" 'WARN'
}
else {
    Write-Log '三个镜像密钥均已就绪。' 'OK'
}

# --- 2. 构建前进程检查 -----------------------------------------------------
Write-Section '步骤 2/4：构建前进程检查'
Assert-AppNotRunning
Stop-BuildToolProcesses -Reason '构建前清理残留'

# --- 3. 构建（带重试）-----------------------------------------------------
Write-Section '步骤 3/4：执行构建（最多重试）'
Write-Log '命令：npm run tauri build -- --bundles nsis'

$buildSucceeded = $false
$attempt        = 0
$lastErrorText  = ''

while ($attempt -lt $MaxAttempts -and -not $buildSucceeded) {
    $attempt++
    Write-Section "构建尝试 $attempt / $MaxAttempts"
    Assert-AppNotRunning
    Stop-BuildToolProcesses -Reason "第 $attempt 次构建前清理"

    $attemptStart = Get-Date
    $lineBuffer = New-Object System.Collections.Generic.List[string]
    $authxDegradedWarn = $false
    # 实时逐行直出 stdout + 追加 build.log，确保无缓冲延迟且不丢任何一行
    & npm run tauri build -- --bundles nsis 2>&1 | ForEach-Object {
        $s = $_.ToString()
        [void]$lineBuffer.Add($s)
        if ($s -match '未注入飞牛签名材料|未注入 ANIBOX_FN_AUTHX_') {
            $authxDegradedWarn = $true
        }
        if ($isRedirected) {
            [Console]::Out.WriteLine($s)
            [Console]::Out.Flush()
        } else {
            Write-Host $s
        }
        try {
            Add-Content -LiteralPath $LogFile -Value $s -Encoding utf8 -ErrorAction Stop
        } catch {}
    }
    $exitCode = $LASTEXITCODE
    $elapsed  = (Get-Date) - $attemptStart
    $text     = ($lineBuffer -join "`n")

    if ($exitCode -eq 0) {
        if ($authxDegradedWarn -and -not $AllowDegradedAuthx) {
            Write-Log '检测到 build.rs 发出「未注入飞牛签名材料」警告，拒绝交付降级产物！' 'ERROR'
            exit 3
        }
        $buildSucceeded = $true
        Write-Log "第 $attempt 次构建成功，用时 $([int]$elapsed.TotalSeconds) 秒。" 'OK'
        break
    }

    Write-Log "第 $attempt 次构建失败（exit $exitCode），用时 $([int]$elapsed.TotalSeconds) 秒。" 'ERROR'

    # [用户要求 2026-11-27] 失败一律自动清理残留进程后重试，不再按错误类别「立即失败」；
    # 唯一例外是连续两次错误文本完全相同且非占用类 —— 那是确定性错误（如代码 bug），
    # 重试不会好，及时停下。
    $retryable  = Test-RetryableError $text
    $deterministic = (-not $retryable) -and ($text -eq $lastErrorText)
    $lastErrorText = $text

    if ($deterministic) {
        Write-Log '连续两次相同且非占用类错误，判定为确定性错误，不再重试。' 'ERROR'
        break
    }

    if ($attempt -lt $MaxAttempts) {
        if ($retryable) {
            Write-Log "检测到文件占用类错误，等待 $RetryDelaySeconds 秒后自动清理残留进程并重试。" 'WARN'
        }
        else {
            Write-Log "非占用类错误，仍自动清理残留进程并重试（最多 $MaxAttempts 次）。" 'WARN'
        }
        Start-Sleep -Seconds $RetryDelaySeconds
        Assert-AppNotRunning
        Stop-BuildToolProcesses -Reason "第 $attempt 次失败后重试清理"
    }
}

if (-not $buildSucceeded) {
    Write-Log "构建最终失败（共尝试 $attempt 次）。详见日志：$LogFile" 'ERROR'
    exit 1
}

# --- 4. 收集安装包 ---------------------------------------------------------
Write-Section '步骤 4/4：收集安装包'
$confPath = Join-Path $RepoRoot 'src-tauri/tauri.conf.json'
$version  = 'unknown'
try {
    $version = (Get-Content -LiteralPath $confPath -Raw | ConvertFrom-Json).version
}
catch {
    Write-Log "无法从 tauri.conf.json 读取版本：$($_.Exception.Message)" 'WARN'
}

$cargoTargetDir = if ($env:CARGO_TARGET_DIR) {
    $env:CARGO_TARGET_DIR
} else {
    $cargoCfg = Join-Path $RepoRoot 'src-tauri/.cargo/config.toml'
    $cfgMatch = if (Test-Path -LiteralPath $cargoCfg) {
        Select-String -LiteralPath $cargoCfg -Pattern '^\s*target-dir\s*=\s*"([^"]+)"' | Select-Object -First 1
    } else { $null }
    if ($cfgMatch) { $cfgMatch.Matches[0].Groups[1].Value } else { Join-Path $RepoRoot 'src-tauri/target' }
}
$bundleDir = Join-Path $cargoTargetDir 'release/bundle/nsis'
$mainExe   = Join-Path $cargoTargetDir 'release/anibox.exe'

# 双向二进制安全验收：确认密封注入生效且绝无任何裸明文密钥落入 anibox.exe
if (Test-Path -LiteralPath $mainExe) {
    Write-Log "执行 anibox.exe 密封注入与零明文泄漏校验：$mainExe"
    $verifyScript = @"
import { verifyReleaseBinary } from './tools/packager/lib/artifact-verify.mjs';
const r = verifyReleaseBinary(process.argv[1], { authxWarningSeen: false });
for (const c of r.checks) {
  console.log((c.ok ? '[OK] ' : '[FAIL] ') + c.label);
}
if (!r.ok) process.exit(4);
"@
    $verifyOut = $verifyScript | & node --input-type=module - $mainExe 2>&1
    foreach ($line in $verifyOut) {
        $s = $line.ToString()
        Write-Log $s $(if ($s.StartsWith('[FAIL]')) { 'ERROR' } else { 'OK' })
    }
    if ($LASTEXITCODE -ne 0 -and -not $AllowDegradedAuthx -and -not $AllowDegradedMirrors) {
        Write-Log '二进制密封/防明文泄漏校验未通过，拒绝交付！' 'ERROR'
        exit 4
    }
}

$expected  = Join-Path $bundleDir "AniBox_${version}_x64-setup.exe"

if (-not (Test-Path -LiteralPath $expected)) {
    Write-Log "预期安装包不存在，回退为搜索 *setup.exe：$expected" 'WARN'
    $candidate = Get-ChildItem -LiteralPath $bundleDir -Filter '*setup.exe' -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($candidate) { $expected = $candidate.FullName }
}

if (-not (Test-Path -LiteralPath $expected)) {
    Write-Log "未找到任何安装包：$bundleDir" 'ERROR'
    exit 1
}

if ($NoCopyToRelease) {
    $sizeBytes = (Get-Item -LiteralPath $expected).Length
    $sizeMB    = [math]::Round($sizeBytes / 1MB, 2)
    $sha256    = (Get-FileHash -LiteralPath $expected -Algorithm SHA256).Hash
    $total     = (Get-Date) - $startedAt
    Write-Section '构建完成（交由打包器收割）'
    Write-Log "源安装包：$expected" 'OK'
    Write-Log "安装包大小：$sizeMB MB ($sizeBytes bytes)"
    Write-Log "SHA-256：$sha256"
    Write-Log "总耗时：$([int]$total.TotalMinutes) 分 $($total.Seconds) 秒（尝试 $attempt 次）"
    exit 0
}

$destName = Split-Path -Leaf $expected
$dest     = Join-Path $ReleaseDir $destName
Copy-Item -LiteralPath $expected -Destination $dest -Force

$sizeBytes = (Get-Item -LiteralPath $dest).Length
$sizeMB    = [math]::Round($sizeBytes / 1MB, 2)
$sha256    = (Get-FileHash -LiteralPath $dest -Algorithm SHA256).Hash
$total     = (Get-Date) - $startedAt

Write-Section '构建完成'
Write-Log "安装包路径：$dest" 'OK'
Write-Log "安装包大小：$sizeMB MB ($sizeBytes bytes)"
Write-Log "SHA-256：$sha256"
Write-Log "总耗时：$([int]$total.TotalMinutes) 分 $($total.Seconds) 秒（尝试 $attempt 次）"
Write-Log "日志：$LogFile"
Write-Host ''
Write-Host "打包完成 -> $dest" -ForegroundColor Green
Write-Host "SHA-256: $sha256" -ForegroundColor Green
exit 0
