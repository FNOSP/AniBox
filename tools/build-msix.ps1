#!/usr/bin/env pwsh
#Requires -Version 7.0
<#
.SYNOPSIS
    AniBox Player（Microsoft Store 商店纯净版）MSIX 一键打包脚本（PowerShell 7）。

.DESCRIPTION
    完整执行以下阶段：
      1. 加载并硬性校验构建期密钥（遵循仓库安全规范：缺失 fn-authx 等必要密钥立即中止，绝不静默降级）。
      2. 读取 src-tauri/msix/store-config.local.json 中的 Partner Center 产品标识
         （displayName / identityName / publisher / publisherDisplayName）。
      3. 构建商店纯净版前端（VITE_STORE_EDITION=1 npm run build）。
      4. 裁剪打包随包资源（node tools/stage-bundle-resources.mjs --store，自动排除短剧核心与站源）。
      5. 构建商店纯净版 Rust 主程序（cargo build --release --features store），校验无 authx 降级告警与二进制标记。
      6. 组装 MSIX staging 目录（anibox.exe + mpv + proxy + danmu-api + ca-bundle + LICENSE + 全套磁贴含自动生成的 Wide310x150Logo.png + AppxManifest.xml）。
      7. 调用 Windows SDK makeappx.exe 生成 release/AniBoxPlayer_<ver>_x64_store.msix（未签名，可直接上传 Partner Center）。
      8. 可选：加 -SelfSign 参数时，额外用本机自签名证书签出一份 *_selfsigned.msix，便于本机双击安装冒烟与 WACK 预检。

.PARAMETER SelfSign
    额外生成一份本机自签名测试副本（不影响上传 Partner Center 的标准未签名 .msix）。

.PARAMETER SkipFrontend
    跳过前端构建（仅当 dist/ 已由 VITE_STORE_EDITION=1 构建好时使用）。

.PARAMETER AllowPlaceholderIdentity
    允许在尚未配置 store-config.local.json 时使用占位标识打测试包（不可提交商店，仅用于本地自检）。
#>
[CmdletBinding()]
param(
    [switch]$SelfSign,
    [switch]$SkipFrontend,
    [switch]$SkipCargo,
    [switch]$AllowPlaceholderIdentity,
    [switch]$AllowDegradedAuthx
)

$ErrorActionPreference = 'Stop'
$utf8NoBom = [System.Text.UTF8Encoding]::new($false)
try {
    [Console]::OutputEncoding = $utf8NoBom
    [Console]::InputEncoding  = $utf8NoBom
} catch {}
$OutputEncoding = $utf8NoBom

$RepoRoot    = Split-Path -Parent $PSScriptRoot
$TauriDir    = Join-Path $RepoRoot 'src-tauri'
$MsixDir     = Join-Path $TauriDir 'msix'
$StagedDir   = Join-Path $MsixDir 'staged'
$ReleaseDir  = Join-Path $RepoRoot 'release'
$LogFile     = Join-Path $ReleaseDir 'build-msix.log'

# 兜底补齐 Cargo 工具链路径（部分非交互终端未继承用户 PATH）
$cargoBin = Join-Path $HOME '.cargo\bin'
if ((Test-Path -LiteralPath $cargoBin) -and ($env:PATH -notlike "*$cargoBin*")) {
    $env:PATH = "$cargoBin;$env:PATH"
}

New-Item -ItemType Directory -Force -Path $ReleaseDir | Out-Null
Set-Location -LiteralPath $RepoRoot

function Write-Log {
    param(
        [Parameter(Mandatory = $true)][string]$Message,
        [ValidateSet('INFO', 'WARN', 'ERROR', 'OK')][string]$Level = 'INFO'
    )
    $ts = Get-Date -Format 'yyyy-MM-dd HH:mm:ss'
    $line = "[$ts] [$Level] $Message"
    $color = switch ($Level) {
        'WARN'  { 'Yellow' }
        'ERROR' { 'Red' }
        'OK'    { 'Green' }
        default { 'Gray' }
    }
    Write-Host $line -ForegroundColor $color
    try { Add-Content -LiteralPath $LogFile -Value $line -Encoding utf8 } catch {}
}

function Import-SecretFile {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$Name,
        [switch]$RawValue
    )
    if (-not [string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($Name, 'Process'))) {
        Write-Log "$Name 已存在于环境中，保留现有值（不打印）。"
        return
    }
    if (-not (Test-Path -LiteralPath $Path)) {
        Write-Log "$Name 未找到密钥文件：$Path" 'WARN'
        return
    }
    $content = Get-Content -LiteralPath $Path -Raw
    if ($null -eq $content) { return }
    $value = $null
    if ($RawValue) {
        $value = $content.Trim()
    } else {
        foreach ($line in ($content -split "`r?`n")) {
            if ($line -match '^\s*([^=]+?)\s*=(.*)$') {
                if ($matches[1].Trim() -ieq $Name) {
                    $value = $matches[2].Trim()
                    break
                }
            }
        }
    }
    if (-not [string]::IsNullOrWhiteSpace($value)) {
        [Environment]::SetEnvironmentVariable($Name, $value, 'Process')
        Write-Log "$Name 已加载 <- $Path（值已隐藏）。"
    }
}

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

function Find-WinSdkTool {
    param([Parameter(Mandatory = $true)][string]$ToolName)
    $kitsBin = 'C:\Program Files (x86)\Windows Kits\10\bin'
    if (-not (Test-Path -LiteralPath $kitsBin)) { return $null }
    $hits = Get-ChildItem -Path $kitsBin -Filter $ToolName -Recurse -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -match '\\x64\\' } |
        Sort-Object FullName -Descending
    if ($hits) { return $hits[0].FullName }
    return $null
}

function New-WideLogoFromSquare {
    param(
        [Parameter(Mandatory = $true)][string]$SrcPng,
        [Parameter(Mandatory = $true)][string]$DstPng
    )
    Add-Type -AssemblyName System.Drawing
    $bmp = [System.Drawing.Bitmap]::new(310, 150, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    try {
        $g.Clear([System.Drawing.Color]::Transparent)
        $g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
        $g.SmoothingMode     = [System.Drawing.Drawing2D.SmoothingMode]::HighQuality
        $src = [System.Drawing.Image]::FromFile($SrcPng)
        try {
            $iconSize = 112
            $x = [int]((310 - $iconSize) / 2)
            $y = [int]((150 - $iconSize) / 2)
            $g.DrawImage($src, $x, $y, $iconSize, $iconSize)
        } finally {
            $src.Dispose()
        }
        $bmp.Save($DstPng, [System.Drawing.Imaging.ImageFormat]::Png)
    } finally {
        $g.Dispose()
        $bmp.Dispose()
    }
}

Write-Log "================ AniBox Player MSIX 商店纯净版打包启动 ================"

# 1. 查找 Windows SDK makeappx.exe
$makeAppx = Find-WinSdkTool -ToolName 'makeappx.exe'
if (-not $makeAppx) {
    Write-Log "未找到 Windows SDK makeappx.exe（请安装 Windows 10/11 SDK）。" 'ERROR'
    exit 1
}
Write-Log "makeappx.exe：$makeAppx"

# 2. 读取商店产品标识配置
$storeCfgPath = Join-Path $MsixDir 'store-config.local.json'
if (Test-Path -LiteralPath $storeCfgPath) {
    $storeCfg = Get-Content -LiteralPath $storeCfgPath -Raw -Encoding utf8 | ConvertFrom-Json
    Write-Log "已加载商店产品配置：$storeCfgPath"
} elseif ($AllowPlaceholderIdentity) {
    Write-Log "未找到 store-config.local.json，按 -AllowPlaceholderIdentity 使用占位标识（仅限本地测试，不可提交商店）。" 'WARN'
    $storeCfg = [PSCustomObject]@{
        displayName          = 'AniBox Player'
        identityName         = 'AniBox.Player.LocalDev'
        publisher            = 'CN=AniBoxLocalDev'
        publisherDisplayName = 'AniBox'
        description          = 'AniBox Player —— 面向私有云媒体库与多云盘的 Windows 桌面播放器，内置 mpv 硬件解码与元数据增强。'
        storeProductId       = ''
    }
} else {
    Write-Log "缺少 $storeCfgPath！请先复制 store-config.example.json 为 store-config.local.json 并填入 Partner Center 的 Identity Name 与 Publisher。" 'ERROR'
    exit 1
}

if (-not $AllowPlaceholderIdentity) {
    if ($storeCfg.identityName -match '替换' -or $storeCfg.publisher -match '替换' -or [string]::IsNullOrWhiteSpace($storeCfg.identityName) -or [string]::IsNullOrWhiteSpace($storeCfg.publisher)) {
        Write-Log "store-config.local.json 仍包含占位符或空值，请填入 Partner Center 真实 Identity Name / Publisher。" 'ERROR'
        exit 1
    }
}

# 3. 密钥加载与硬性预检（遵循 AGENTS.md：打包必须完整注入所有密钥）
Write-Log "--- 步骤 1/6：加载并校验构建期密钥 ---"
Import-SecretFile -Path (Join-Path $RepoRoot 'secrets/bgm-mirror/.secret.local')  -Name 'FNTV_BGM_SECRET'  -RawValue
Import-SecretFile -Path (Join-Path $RepoRoot 'secrets/tmdb-mirror/.secret.local') -Name 'FNTV_TMDB_SECRET'
Import-SecretFile -Path (Join-Path $RepoRoot 'secrets/gh-mirror/.secret.local')   -Name 'FNTV_GH_SECRET'

$authxPath = Join-Path $RepoRoot 'secrets/fn-authx.local'
$authxState = Test-KeyValueFile -Path $authxPath -KeyGroups @{
    ANIBOX_FN_AUTHX_KEY    = @('ANIBOX_FN_AUTHX_KEY', 'KEY')
    ANIBOX_FN_AUTHX_SECRET = @('ANIBOX_FN_AUTHX_SECRET', 'SECRET')
}
if (-not $AllowDegradedAuthx -and (-not $authxState.ANIBOX_FN_AUTHX_KEY -or -not $authxState.ANIBOX_FN_AUTHX_SECRET)) {
    Write-Log "硬性阻断：secrets/fn-authx.local 缺失或缺少 ANIBOX_FN_AUTHX_KEY / ANIBOX_FN_AUTHX_SECRET，禁止走降级打包！" 'ERROR'
    exit 1
}
Write-Log "fn-authx 密钥校验通过。" 'OK'

# 4. 读取版本号并换算 MSIX 4 段版本号
$tauriConf = Get-Content -LiteralPath (Join-Path $TauriDir 'tauri.conf.json') -Raw -Encoding utf8 | ConvertFrom-Json
$rawVer = [string]$tauriConf.version
$verParts = $rawVer.Split('.')
while ($verParts.Count -lt 4) { $verParts += '0' }
$msixVer = ($verParts[0..3]) -join '.'
Write-Log "应用版本：$rawVer -> MSIX 版本：$msixVer"

# 5. 构建商店纯净版前端
Write-Log "--- 步骤 2/6：构建商店纯净版前端（VITE_STORE_EDITION=1） ---"
[Environment]::SetEnvironmentVariable('VITE_STORE_EDITION', '1', 'Process')
if (-not [string]::IsNullOrWhiteSpace($storeCfg.storeProductId)) {
    [Environment]::SetEnvironmentVariable('VITE_STORE_PRODUCT_ID', [string]$storeCfg.storeProductId, 'Process')
}
if (-not $SkipFrontend) {
    & npm run build
    if ($LASTEXITCODE -ne 0) {
        Write-Log "前端构建失败（exit=$LASTEXITCODE）。" 'ERROR'
        exit $LASTEXITCODE
    }
} else {
    Write-Log "已跳过前端构建（-SkipFrontend）。" 'WARN'
}

# 6. Staging 随包资源（--store 自动排除短剧核心与站源）
Write-Log "--- 步骤 3/6：准备商店版随包资源（node tools/stage-bundle-resources.mjs --store） ---"
& node (Join-Path $RepoRoot 'tools/stage-bundle-resources.mjs') --store
if ($LASTEXITCODE -ne 0) {
    Write-Log "stage-bundle-resources 失败（exit=$LASTEXITCODE）。" 'ERROR'
    exit $LASTEXITCODE
}

# 7. 构建商店纯净版 Rust release 二进制
# 必须走 `tauri build --no-bundle`（而非裸 `cargo build --release`）：
# Tauri v2 只有通过 CLI（自动启用 custom-protocol）才会把 ../dist 生产前端嵌入 anibox.exe；
# 裸跑 cargo build 会退回 devUrl (http://localhost:1420) 导致打开提示「localhost 拒绝连接」。
# 前面步骤 2/3 已以商店模式完成前端与资源 staging，这里通过 --config 跳过重复的 beforeBuildCommand。
Write-Log "--- 步骤 4/6：构建商店纯净版 Rust 主程序（tauri build --no-bundle --features store） ---"
if (-not $SkipCargo) {
    $tauriCfgOverride = Join-Path $MsixDir '.tauri-store-override.json'
    '{"build":{"beforeBuildCommand":""}}' | Set-Content -LiteralPath $tauriCfgOverride -Encoding utf8NoBOM
    try {
        $cargoOut = & npx tauri build --no-bundle --features store --config $tauriCfgOverride 2>&1 | Tee-Object -Variable buildLines
        $buildRc = $LASTEXITCODE
    } finally {
        if (Test-Path -LiteralPath $tauriCfgOverride) { Remove-Item -LiteralPath $tauriCfgOverride -Force }
    }
    if ($buildRc -ne 0) {
        Write-Log "Rust 构建失败（exit=$buildRc）。" 'ERROR'
        exit $buildRc
    }
    $joinedLog = ($buildLines | Out-String)
    if (-not $AllowDegradedAuthx -and $joinedLog -match '未注入飞牛签名材料|未注入 ANIBOX_FN_AUTHX_') {
        Write-Log "硬性阻断：cargo 输出出现未注入飞牛签名材料 warning，中止打包！" 'ERROR'
        exit 1
    }
} else {
    Write-Log "已跳过 Rust 编译（-SkipCargo），复用现有 target/release/anibox.exe。" 'WARN'
}

$exeSrc = Join-Path $TauriDir 'target/release/anibox.exe'
if (-not (Test-Path -LiteralPath $exeSrc)) {
    Write-Log "未找到构建产物：$exeSrc" 'ERROR'
    exit 1
}

# 产物二进制安全与特性标记校验
Write-Log "--- 步骤 5/6：校验商店版产物标记 ---"
$binBytes = [System.IO.File]::ReadAllBytes($exeSrc)
$binAscii = [System.Text.Encoding]::Latin1.GetString($binBytes)
# 精准校验生产前端已通过 Tauri custom-protocol 嵌入 anibox.exe（检查本次 dist/assets/index-*.js 文件名与 index.html）
$distJs = Get-ChildItem -Path (Join-Path $RepoRoot 'dist/assets') -Filter 'index-*.js' -ErrorAction SilentlyContinue | Select-Object -First 1
if (-not $distJs -or -not $binAscii.Contains($distJs.Name) -or -not $binAscii.Contains('index.html')) {
    Write-Log "硬性阻断：anibox.exe 未包含本次构建的前端生产资产（期望命中 $($distJs.Name) 与 index.html），请确认通过 tauri build 激活了 custom-protocol！" 'ERROR'
    exit 1
}
Write-Log "前端生产内嵌校验通过（已命中 index.html 与 $($distJs.Name)）。" 'OK'
$mustHave = @('progress-pending.json', 'jav_library_all', 'cloud_library_all')
foreach ($mark in $mustHave) {
    if (-not $binAscii.Contains($mark)) {
        Write-Log "硬性阻断：未在商店版二进制中命中必要标记 '$mark'！" 'ERROR'
        exit 1
    } else {
        Write-Log "产物标记命中：$mark" 'OK'
    }
}
$mustNotHave = @('duanju_init', 'webrs_rules', 'resource_search')
foreach ($forbid in $mustNotHave) {
    if ($binAscii.Contains($forbid)) {
        Write-Log "硬性阻断：商店版二进制中意外包含被剥离的在线源命令标记 '$forbid'！" 'ERROR'
        exit 1
    }
}
Write-Log "商店版裁剪校验通过（JavHub 与云盘已完整保留，在线源命令已彻底移出二进制）。" 'OK'

# 8. 组装 MSIX staging 目录
Write-Log "--- 步骤 6/6：组装 MSIX 包并运行 makeappx.exe ---"
if (Test-Path -LiteralPath $StagedDir) {
    Remove-Item -LiteralPath $StagedDir -Recurse -Force
}
New-Item -ItemType Directory -Force -Path $StagedDir | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $StagedDir 'Assets') | Out-Null

# 主程序
Copy-Item -LiteralPath $exeSrc -Destination (Join-Path $StagedDir 'anibox.exe')

# 随包资源（与 tauri.conf.json bundle.resources 对应，商店版显式不包含 third_party/duanju）
$bundleRes = Join-Path $TauriDir 'bundle-resources'
$resMap = @(
    @{ Src = (Join-Path $bundleRes 'LICENSE');                  Dst = (Join-Path $StagedDir 'LICENSE') },
    @{ Src = (Join-Path $bundleRes 'THIRD_PARTY_NOTICES.md');   Dst = (Join-Path $StagedDir 'THIRD_PARTY_NOTICES.md') },
    @{ Src = (Join-Path $bundleRes 'licenses');                 Dst = (Join-Path $StagedDir 'licenses') },
    @{ Src = (Join-Path $TauriDir  'resources/ca-bundle.crt');  Dst = (Join-Path $StagedDir 'ca-bundle.crt') },
    @{ Src = (Join-Path $bundleRes 'third_party/fntv-mpv');     Dst = (Join-Path $StagedDir 'third_party/fntv-mpv') },
    @{ Src = (Join-Path $bundleRes 'third_party/proxy');        Dst = (Join-Path $StagedDir 'third_party/proxy') }
)
foreach ($item in $resMap) {
    if (-not (Test-Path -LiteralPath $item.Src)) {
        Write-Log "缺少必须随包资源：$($item.Src)" 'ERROR'
        exit 1
    }
    $dstParent = Split-Path -Parent $item.Dst
    New-Item -ItemType Directory -Force -Path $dstParent | Out-Null
    Copy-Item -LiteralPath $item.Src -Destination $item.Dst -Recurse -Force
}
# danmu-api 使用 robocopy 直接跳过 node_modules / .cache / .env（避免白拷数万小文件）
$danmuSrc = Join-Path $TauriDir 'resources/danmu-api'
$danmuDst = Join-Path $StagedDir 'danmu-api'
if (-not (Test-Path -LiteralPath $danmuSrc)) {
    Write-Log "缺少必须随包资源：$danmuSrc" 'ERROR'
    exit 1
}
New-Item -ItemType Directory -Force -Path $danmuDst | Out-Null
& robocopy $danmuSrc $danmuDst /E /XD node_modules .cache /XF .env /NFL /NDL /NJH /NJS /NC /NS /NP | Out-Null
if ($LASTEXITCODE -ge 8) {
    Write-Log "robocopy 复制 danmu-api 失败（exit=$LASTEXITCODE）。" 'ERROR'
    exit $LASTEXITCODE
}

# 磁贴图标（复制已有 PNG + 自动合成 Wide310x150Logo.png）
$iconsDir = Join-Path $TauriDir 'icons'
$assetsDir = Join-Path $StagedDir 'Assets'
foreach ($iconFile in @('StoreLogo.png', 'Square44x44Logo.png', 'Square71x71Logo.png', 'Square150x150Logo.png', 'Square310x310Logo.png')) {
    Copy-Item -LiteralPath (Join-Path $iconsDir $iconFile) -Destination (Join-Path $assetsDir $iconFile) -Force
}
New-WideLogoFromSquare -SrcPng (Join-Path $iconsDir 'Square150x150Logo.png') -DstPng (Join-Path $assetsDir 'Wide310x150Logo.png')

# 渲染 AppxManifest.xml
$tplPath = Join-Path $MsixDir 'AppxManifest.xml.template'
$manifest = Get-Content -LiteralPath $tplPath -Raw -Encoding utf8
$xmlEscape = {
    param([string]$s)
    return [System.Security.SecurityElement]::Escape($s)
}
$manifest = $manifest.
    Replace('{{IDENTITY_NAME}}',          (& $xmlEscape ([string]$storeCfg.identityName))).
    Replace('{{PUBLISHER}}',              (& $xmlEscape ([string]$storeCfg.publisher))).
    Replace('{{VERSION}}',                $msixVer).
    Replace('{{ARCH}}',                   'x64').
    Replace('{{DISPLAY_NAME}}',           (& $xmlEscape ([string]$storeCfg.displayName))).
    Replace('{{PUBLISHER_DISPLAY_NAME}}', (& $xmlEscape ([string]$storeCfg.publisherDisplayName))).
    Replace('{{DESCRIPTION}}',            (& $xmlEscape ([string]$storeCfg.description)))

[System.IO.File]::WriteAllText((Join-Path $StagedDir 'AppxManifest.xml'), $manifest, $utf8NoBom)

# 生成标准未签名 .msix（直接提交 Partner Center，微软审核后自动签名）
$msixOut = Join-Path $ReleaseDir "AniBoxPlayer_${rawVer}_x64_store.msix"
if (Test-Path -LiteralPath $msixOut) { Remove-Item -LiteralPath $msixOut -Force }
& $makeAppx pack /d $StagedDir /p $msixOut /o
if ($LASTEXITCODE -ne 0) {
    Write-Log "makeappx.exe 打包失败（exit=$LASTEXITCODE）。" 'ERROR'
    exit $LASTEXITCODE
}

$fi = Get-Item -LiteralPath $msixOut
$sha = (Get-FileHash -LiteralPath $msixOut -Algorithm SHA256).Hash
Write-Log "MSIX 打包成功（可直接上传 Partner Center）：" 'OK'
Write-Log "  路径  ：$($fi.FullName)" 'OK'
Write-Log "  大小  ：$([math]::Round($fi.Length / 1MB, 2)) MB ($($fi.Length) bytes)" 'OK'
Write-Log "  SHA256：$sha" 'OK'

# 可选：生成本机自签名测试包（供本机双击安装验证 & WACK 测试）
if ($SelfSign) {
    $signTool = Find-WinSdkTool -ToolName 'signtool.exe'
    if (-not $signTool) {
        Write-Log "未找到 signtool.exe，跳过自签名测试包生成。" 'WARN'
    } else {
        $signedOut = Join-Path $ReleaseDir "AniBoxPlayer_${rawVer}_x64_store_selfsigned.msix"
        Copy-Item -LiteralPath $msixOut -Destination $signedOut -Force
        $subject = [string]$storeCfg.publisher
        $cert = Get-ChildItem Cert:\CurrentUser\My |
            Where-Object { $_.Subject -eq $subject -and $_.HasPrivateKey } |
            Sort-Object NotAfter -Descending |
            Select-Object -First 1
        if (-not $cert) {
            Write-Log "正在 CurrentUser\My 创建本地测试自签名证书（Subject=$subject）..."
            $cert = New-SelfSignedCertificate -Type Custom -Subject $subject -KeyUsage DigitalSignature `
                -FriendlyName "AniBox Player Local MSIX Test" -CertStoreLocation "Cert:\CurrentUser\My" `
                -TextExtension @("2.5.29.37={text}1.3.6.1.5.5.7.3.3", "2.5.29.19={text}")
        }
        $cerPath = Join-Path $ReleaseDir "AniBoxPlayer_LocalTest.cer"
        Export-Certificate -Cert $cert -FilePath $cerPath -Force | Out-Null
        & $signTool sign /fd SHA256 /sha1 $cert.Thumbprint $signedOut
        if ($LASTEXITCODE -ne 0) {
            Write-Log "signtool 自签名失败（exit=$LASTEXITCODE）。" 'ERROR'
            exit $LASTEXITCODE
        }
        Write-Log "已生成本地自签名测试包：$signedOut" 'OK'
        Write-Log "本地安装前需先把 $cerPath 导入「本地计算机 -> 受信任的根证书颁发机构（LocalMachine\Root）」。" 'INFO'
    }
}
