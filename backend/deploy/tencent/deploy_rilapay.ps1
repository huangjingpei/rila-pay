#Requires -Version 5.1
<#
.SYNOPSIS
    Rilapay 生产发布（Windows → 1.15.51.79 / rilapay.graddu.com）

.DESCRIPTION
    构建 jar → 上传 → 原子切换软链 → 重启 → 本地与公网双端健康检查 → 失败自动回滚。
    依赖：本机 OpenSSH 客户端（Windows 10+ 自带）、已配置到服务器的免密登录。

.EXAMPLE
    .\deploy_rilapay.ps1
    构建并发布后端。

.EXAMPLE
    .\deploy_rilapay.ps1 -SyncConfig
    先推送 config\rilapay.env 与 config\certs\*.pem，再发布。

.EXAMPLE
    .\deploy_rilapay.ps1 -SyncNginx
    同步 Nginx 配置并 reload。

.EXAMPLE
    .\deploy_rilapay.ps1 -Rollback
    回滚到上一个版本。
#>
[CmdletBinding()]
param(
    [string]$ServerIp = "1.15.51.79",
    [string]$ServerUser = "rilapay",
    [int]$SshPort = 22,
    [string]$Domain = "rilapay.graddu.com",
    [int]$AppPort = 8080,
    [switch]$SkipBuild,
    [switch]$SyncConfig,
    [switch]$SyncNginx,
    [switch]$Rollback,
    [switch]$Bootstrap
)

$ErrorActionPreference = 'Stop'
$deployDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$backendDir = Split-Path -Parent (Split-Path -Parent $deployDir)
$rootDir = Split-Path -Parent $backendDir
$appRoot = "/opt/rilapay"
$sshOpts = @("-o", "StrictHostKeyChecking=accept-new", "-o", "ConnectTimeout=15", "-p", "$SshPort")
$target = "$ServerUser@$ServerIp"

# 首次初始化与 Nginx 写入属系统级操作，必须 root；日常发布用低权限用户 rilapay
if (($Bootstrap -or $SyncNginx) -and $ServerUser -ne 'root') {
    Fail "该操作需要 root：请显式传 -ServerUser root（日常发布/回滚保持默认 rilapay 即可）"
}

function Say($msg, $color = 'Gray') { Write-Host $msg -ForegroundColor $color }
function Step($msg) { Write-Host ""; Write-Host "=== $msg " -ForegroundColor Cyan -NoNewline; Write-Host ("=" * [Math]::Max(0, 56 - $msg.Length)) -ForegroundColor DarkGray }
function Fail($msg) { Write-Host "[FAIL] $msg" -ForegroundColor Red; exit 1 }

function Run-Ssh([string]$cmd) {
    $out = & ssh @sshOpts $target $cmd 2>&1
    $code = $LASTEXITCODE
    return @{ Output = ($out -join "`n"); Code = $code }
}

function Wait-Health([int]$port, [int]$times = 20) {
    # 用 /healthz 而不是 /v1/capabilities：后者被 ApiSecurityFilter 保护，
    # 缺 X-Timestamp / X-Nonce 一律 401，会永远等不到 200
    for ($i = 1; $i -le $times; $i++) {
        $r = Run-Ssh "curl -s -o /dev/null -w '%{http_code}' --max-time 5 http://127.0.0.1:$port/healthz"
        if ($r.Output.Trim() -eq '200') { return $true }
        Start-Sleep -Seconds 3
        Say ("  等待服务就绪 " + $i + "/" + $times + " ...") 'DarkGray'
    }
    return $false
}

Say "Rilapay 发布 → $target" 'White'
Say "域名 https://$Domain  服务端口 $AppPort" 'DarkGray'

# ---------------------------------------------------------------- 首次初始化
if ($Bootstrap) {
    Step "首次初始化服务器（JDK17 + Nginx + systemd + HTTPS 证书）"
    Run-Ssh "mkdir -p $appRoot/scripts" | Out-Null

    & scp @sshOpts -r -q (Join-Path $deployDir ".") "${target}:$appRoot/scripts/deploy"
    if ($LASTEXITCODE -ne 0) { Fail "部署脚本上传失败" }
    Say "  脚本已上传到 $appRoot/scripts/deploy" 'Green'

    Say "  执行 install_rilapay.sh ..." 'DarkGray'
    $r = Run-Ssh "cd $appRoot/scripts/deploy/tencent && sed -i 's/\r$//' *.sh && bash install_rilapay.sh"
    Say $r.Output
    if ($r.Code -ne 0) { Fail "install_rilapay.sh 执行失败，见上面输出" }
    Say "[OK] 基础环境与 systemd 已就绪" 'Green'

    Say "  签发 HTTPS 证书（TLS-ALPN-01，会短暂停 nginx）..." 'DarkGray'
    $r = Run-Ssh "cd $appRoot/scripts/deploy/tencent && bash enable_https_rilapay.sh"
    Say $r.Output
    if ($r.Code -ne 0) {
        Say "证书签发失败。常见原因：" 'Yellow'
        Say "  1) 443 被安全组拦截 → 腾讯云控制台放行 443" 'Yellow'
        Say "  2) 域名未解析到 $ServerIp → 检查 DNS" 'Yellow'
        Say "  3) Let's Encrypt 频率限制 → 换 -Staging 或等 1 小时" 'Yellow'
        Fail "HTTPS 未启用"
    }
    Say "[OK] HTTPS 已启用：https://$Domain/" 'Green'

    Say ""
    Say "初始化完成。接下来填商户参数，然后重新发布：" 'White'
    Say "  vim $appRoot/config/rilapay.env   （或本地填好 config\rilapay.env 后 .\deploy_rilapay.ps1 -SyncConfig）" 'DarkGray'
    exit 0
}

# ---------------------------------------------------------------- 回滚
if ($Rollback) {
    Step "回滚到上一个版本"
    $r = Run-Ssh "ls -1t $appRoot/releases/*.jar 2>/dev/null | head -5"
    if ($r.Code -ne 0 -or [string]::IsNullOrWhiteSpace($r.Output)) { Fail "服务器上没有可回滚的版本" }
    $jars = $r.Output -split "`n" | Where-Object { $_.Trim() -ne "" }
    Say ("可用版本：" + ($jars -join ", ")) 'DarkGray'
    if ($jars.Count -lt 2) { Fail "只有一个版本，无法回滚" }
    $prev = $jars[1].Trim()
    Say "回滚目标：$prev" 'Yellow'
    $r = Run-Ssh "ln -sfn $prev $appRoot/current/rilapay-backend.jar && sudo -n systemctl restart rilapay && sleep 3 && systemctl is-active rilapay"
    Say $r.Output
    if ($r.Output -notmatch 'active') { Fail "回滚后服务未启动，请 ssh 上去看 $appRoot/logs/server.log" }
    Say "[OK] 已回滚" 'Green'
    exit 0
}

# ---------------------------------------------------------------- 配置同步
if ($SyncConfig) {
    Step "同步运行配置与证书"
    $envFile = Join-Path $rootDir "backend\config\rilapay.env"
    if (-not (Test-Path -LiteralPath $envFile)) {
        Fail "本地缺少 backend\config\rilapay.env（先从 rilapay.env.example 复制并填写）"
    }
    Run-Ssh "mkdir -p $appRoot/config/certs" | Out-Null

    # 本地 env 里的相对证书路径在生产必须是绝对路径，推送前统一改写
    $tmp = Join-Path $env:TEMP "rilapay.env.remote"
    $lines = Get-Content -LiteralPath $envFile -Encoding UTF8 | ForEach-Object {
        $line = $_
        if ($line -match '^([A-Z0-9_]*_PATH)=config/certs/(.+)$') {
            $line = ($Matches[1] + "=" + $appRoot + "/config/certs/" + $Matches[2])
        }
        if ($line -match '^(RILAPAY_PUBLIC_BASE_URL|WECHAT_NOTIFY_URL|ALIPAY_NOTIFY_URL|WECHAT_H5_DOMAIN|ALIPAY_WAP_RETURN_URL)=(.*)$') {
            $line = $line -replace 'https://[^/\s]+', ("https://" + $Domain)
        }
        $line
    }
    Set-Content -LiteralPath $tmp -Value $lines -Encoding UTF8
    & scp @sshOpts -q $tmp "${target}:${appRoot}/config/rilapay.env"
    if ($LASTEXITCODE -ne 0) { Fail "env 上传失败" }
    Remove-Item -LiteralPath $tmp -Force

    $certDir = Join-Path $rootDir "backend\config\certs"
    if (Test-Path -LiteralPath $certDir) {
        $pems = Get-ChildItem -LiteralPath $certDir -Filter *.pem -File -ErrorAction SilentlyContinue
        if ($pems.Count -gt 0) {
            foreach ($p in $pems) {
                & scp @sshOpts -q $p.FullName "${target}:${appRoot}/config/certs/$($p.Name)"
                if ($LASTEXITCODE -ne 0) { Fail ("证书上传失败：" + $p.Name) }
            }
            Say ("  已上传证书 " + $pems.Count + " 个") 'Green'
        } else {
            Say "  本地 config\certs 无 .pem，跳过证书同步" 'Yellow'
        }
    }
    $r = Run-Ssh "chmod 700 $appRoot/config $appRoot/config/certs 2>/dev/null; chmod 600 $appRoot/config/rilapay.env $appRoot/config/certs/*.pem 2>/dev/null; ls -l $appRoot/config/certs/ 2>/dev/null | tail -n +2 | wc -l"
    Say ("  certs 目录文件数：" + $r.Output.Trim()) 'DarkGray'
    Say "[OK] 配置已同步" 'Green'
}

# ---------------------------------------------------------------- Nginx
if ($SyncNginx) {
    Step "同步 Nginx 配置"
    $conf = Join-Path $deployDir "..\nginx\$Domain.conf"
    if (-not (Test-Path -LiteralPath $conf)) { Fail "找不到 Nginx 配置：$conf" }
    & scp @sshOpts -q $conf "${target}:/etc/nginx/sites-available/$Domain"
    if ($LASTEXITCODE -ne 0) { Fail "Nginx 配置上传失败" }
    $r = Run-Ssh "ln -sfn /etc/nginx/sites-available/$Domain /etc/nginx/sites-enabled/$Domain && nginx -t && systemctl reload nginx"
    Say $r.Output
    if ($r.Output -notmatch 'syntax is ok') { Fail "Nginx 配置校验失败，见上面输出" }
    Say "[OK] Nginx 已重载" 'Green'
}

# ---------------------------------------------------------------- 构建
Step "构建后端"
$jar = Join-Path $backendDir "target\rilapay-backend-0.1.0.jar"
if ($SkipBuild) {
    if (-not (Test-Path -LiteralPath $jar)) { Fail "指定 SkipBuild 但 jar 不存在：$jar" }
    Say "  跳过构建，复用已有 jar" 'Yellow'
} else {
    Push-Location $backendDir
    try {
        & mvn -B -o -DskipTests package
        if ($LASTEXITCODE -ne 0) { Fail "mvn package 失败" }
    } finally { Pop-Location }
}
if (-not (Test-Path -LiteralPath $jar)) { Fail "构建产物不存在：$jar" }
$sizeMb = [Math]::Round((Get-Item -LiteralPath $jar).Length / 1MB, 1)
Say ("  jar 已就绪：" + $sizeMb + " MB") 'Green'

# ---------------------------------------------------------------- 上传
$stamp = Get-Date -Format "yyyyMMddHHmmss"
$remoteJar = "$appRoot/releases/rilapay-backend-$stamp.jar"
Step "上传到 $remoteJar"
Run-Ssh "mkdir -p $appRoot/releases $appRoot/logs $appRoot/data" | Out-Null
& scp @sshOpts -q $jar "${target}:$remoteJar"
if ($LASTEXITCODE -ne 0) { Fail "jar 上传失败" }
Say "  上传完成" 'Green'

# 记录切换前的版本，用于失败回滚
$before = Run-Ssh "readlink -f $appRoot/current/rilapay-backend.jar 2>/dev/null || echo ''"
$previous = $before.Output.Trim()

# ---------------------------------------------------------------- 切换并重启
Step "原子切换并重启"
$r = Run-Ssh "ln -sfn $remoteJar $appRoot/current/rilapay-backend.jar && sudo -n systemctl restart rilapay && sleep 2 && systemctl is-active rilapay"
Say $r.Output
if ($r.Output -notmatch 'active') {
    Say "服务未启动，打印日志尾部：" 'Red'
    $log = Run-Ssh "tail -n 40 $appRoot/logs/server.log"
    Say $log.Output 'Yellow'
    if ($previous -ne "") {
        Say "自动回滚到 $previous" 'Yellow'
        Run-Ssh "ln -sfn $previous $appRoot/current/rilapay-backend.jar && sudo -n systemctl restart rilapay" | Out-Null
    }
    Fail "发布失败，已回滚"
}

# ---------------------------------------------------------------- 双端健康检查
Step "健康检查"
if (-not (Wait-Health $AppPort)) {
    $log = Run-Ssh "tail -n 60 $appRoot/logs/server.log"
    Say $log.Output 'Yellow'
    Fail "127.0.0.1:$AppPort 未就绪"
}
Say "  内网 127.0.0.1:$AppPort/healthz -> 200" 'Green'

# /v1/** 需要秒级时间戳 + 一次性 nonce，裸 curl 会 401
$caps = Run-Ssh "curl -s --max-time 8 -H 'X-Timestamp: `$(date +%s)' -H 'X-Nonce: ps-`$(date +%s%N)' http://127.0.0.1:$AppPort/v1/capabilities"
Say "  渠道状态：" 'White'
Say $caps.Output

if ($caps.Output -match '"mode"\s*:\s*"MOCK"') {
    Say ""
    Say "!! 检测到 MOCK 渠道：当前不会产生真实资金 !!" 'Red'
    Say "!! 看上面 reasonMessage 缺了什么，补完 config/rilapay.env 后重新发布 !!" 'Red'
}

$pubHealth = & curl.exe -s -o NUL -w "%{http_code}" --max-time 15 "https://$Domain/healthz"
if ($pubHealth -eq '200') {
    Say "  公网 https://$Domain/healthz -> 200（TLS + Nginx + 后端全链路通）" 'Green'
} else {
    Say ("  公网 https://$Domain/healthz -> HTTP " + $pubHealth) 'Yellow'
    Say "  公网不通通常是 Nginx/证书未就绪：先跑 enable_https_rilapay.sh" 'Yellow'
}

$pubTs = [int][double]::Parse((Get-Date -UFormat %s))
$pub = & curl.exe -s -o NUL -w "%{http_code}" --max-time 15 `
    -H "X-Timestamp: $pubTs" -H "X-Nonce: pub-$pubTs-$PID" `
    "https://$Domain/v1/capabilities"
if ($pub -eq '200') {
    Say "  公网 https://$Domain/v1/capabilities -> 200" 'Green'
} else {
    Say ("  公网 https://$Domain/v1/capabilities -> HTTP " + $pub) 'Yellow'
}

Step "完成"
Say "版本：$stamp" 'White'
Say "日志：ssh $target `"tail -f $appRoot/logs/server.log`"" 'DarkGray'
Say "回滚：.\deploy_rilapay.ps1 -Rollback" 'DarkGray'
