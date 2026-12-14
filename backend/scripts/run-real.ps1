#Requires -Version 5.1
<#
  Rilapay 真实渠道启动脚本：加载 config\rilapay.env 后启动 Spring Boot。

  用法：
      powershell -ExecutionPolicy Bypass -File backend\scripts\run-real.ps1
      powershell -ExecutionPolicy Bypass -File backend\scripts\run-real.ps1 -EnvFile config\test.env -Port 8080
#>
[CmdletBinding()]
param(
    [string]$EnvFile = "",
    [int]$Port = 8080,
    [switch]$SkipChecks
)

$ErrorActionPreference = 'Stop'
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$backendDir = Split-Path -Parent $scriptDir
if ([string]::IsNullOrWhiteSpace($EnvFile)) { $EnvFile = Join-Path $backendDir "config\rilapay.env" }
$EnvFile = [System.IO.Path]::GetFullPath($EnvFile)

if (-not (Test-Path -LiteralPath $EnvFile)) {
    Write-Host "找不到配置文件：$EnvFile" -ForegroundColor Red
    Write-Host "先执行：copy backend\config\rilapay.env.example backend\config\rilapay.env" -ForegroundColor Yellow
    exit 1
}

# 1) 先跑自检
if (-not $SkipChecks) {
    & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $scriptDir 'preflight.ps1') -EnvFile $EnvFile
    if ($LASTEXITCODE -ne 0) {
        Write-Host ""
        Write-Host "自检未通过（FAIL=$LASTEXITCODE），已中止启动。" -ForegroundColor Red
        Write-Host "确需强行启动可加 -SkipChecks，但渠道大概率会回落 MOCK。" -ForegroundColor Yellow
        exit $LASTEXITCODE
    }
    Write-Host ""
}

# 2) 注入环境变量（只影响本次进程，不污染系统环境变量）
$count = 0
Get-Content -LiteralPath $EnvFile -Encoding UTF8 | ForEach-Object {
    $line = $_.Trim()
    if ($line -eq "" -or $line.StartsWith("#")) { return }
    $idx = $line.IndexOf('=')
    if ($idx -lt 1) { return }
    $k = $line.Substring(0, $idx).Trim()
    $v = $line.Substring($idx + 1).Trim()
    if ($v.StartsWith('"') -and $v.EndsWith('"') -and $v.Length -ge 2) { $v = $v.Substring(1, $v.Length - 2) }
    # 证书路径相对 backend 目录，转成绝对路径，避免工作目录不同导致「文件不存在」
    if ($k -like '*_PATH' -and $v -ne "" -and -not [System.IO.Path]::IsPathRooted($v)) {
        $v = [System.IO.Path]::GetFullPath((Join-Path $backendDir $v))
    }
    [Environment]::SetEnvironmentVariable($k, $v, 'Process')
    $script:count++
}

Write-Host ("已注入 " + $count + " 个环境变量（进程级）") -ForegroundColor Green
Write-Host ("启动模式：" + [Environment]::GetEnvironmentVariable('RILAPAY_CHANNEL_MODE','Process')) -ForegroundColor Cyan
Write-Host "启动日志里请核对这两行：" -ForegroundColor DarkGray
Write-Host "  渠道 X 使用真实适配器（官方 SDK 直连）   <- 出现才算真通" -ForegroundColor DarkGray
Write-Host "  存在 MOCK 渠道：不会产生真实资金        <- 出现说明还在模拟" -ForegroundColor DarkGray
Write-Host ""

# 3) 启动（工作目录固定为 backend，H2 数据文件落在 backend/data）
Push-Location $backendDir
try {
    $env:SERVER_PORT = "$Port"
    & mvn -B spring-boot:run
    $code = $LASTEXITCODE
} finally {
    Pop-Location
}
exit $code
