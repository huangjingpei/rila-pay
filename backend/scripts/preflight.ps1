#Requires -Version 5.1
<#
  Rilapay 真实渠道上线自检（企业公户：微信支付 + 支付宝）

  用法：
      powershell -ExecutionPolicy Bypass -File backend\scripts\preflight.ps1
      powershell -ExecutionPolicy Bypass -File backend\scripts\preflight.ps1 -EnvFile config\my.env -SkipNetwork

  只做检查，不改任何东西。退出码 = FAIL 数量（0 表示可以启动）。
#>
[CmdletBinding()]
param(
    [string]$EnvFile = "",
    [switch]$SkipNetwork
)

$ErrorActionPreference = 'Stop'
try { [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12 } catch { }

# ---------------- 路径定位 ----------------
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$backendDir = Split-Path -Parent $scriptDir
if ([string]::IsNullOrWhiteSpace($EnvFile)) { $EnvFile = Join-Path $backendDir "config\rilapay.env" }
$EnvFile = [System.IO.Path]::GetFullPath($EnvFile)

function Resolve-Relative([string]$p) {
    if ([string]::IsNullOrWhiteSpace($p)) { return "" }
    if ([System.IO.Path]::IsPathRooted($p)) { return $p }
    return [System.IO.Path]::GetFullPath((Join-Path $backendDir $p))
}

# ---------------- 结果收集 ----------------
$script:Results = New-Object System.Collections.ArrayList
function Add-Result([string]$level, [string]$item, [string]$detail) {
    [void]$script:Results.Add([pscustomobject]@{ Level = $level; Item = $item; Detail = $detail })
    $color = 'Gray'
    if ($level -eq 'OK')   { $color = 'Green' }
    if ($level -eq 'WARN') { $color = 'Yellow' }
    if ($level -eq 'FAIL') { $color = 'Red' }
    Write-Host ("  [{0,-4}] {1,-34} {2}" -f $level, $item, $detail) -ForegroundColor $color
}
function OK([string]$i, [string]$d)   { Add-Result 'OK'   $i $d }
function WARN([string]$i, [string]$d) { Add-Result 'WARN' $i $d }
function FAIL([string]$i, [string]$d) { Add-Result 'FAIL' $i $d }
function Section([string]$t) {
    $bar = "=" * [Math]::Max(0, 60 - $t.Length)
    Write-Host ("`n== $t $bar") -ForegroundColor Cyan
}

Write-Host ""
Write-Host "Rilapay 真实渠道自检" -ForegroundColor White
Write-Host "配置文件: $EnvFile" -ForegroundColor DarkGray

# ---------------- 读取 env ----------------
Section "配置文件"
if (-not (Test-Path -LiteralPath $EnvFile)) {
    FAIL "env 文件" "不存在：$EnvFile（先复制 config\rilapay.env.example）"
    Write-Host ""
    Write-Host "自检中止：没有配置文件。" -ForegroundColor Red
    exit 1
}
OK "env 文件" (Get-Item -LiteralPath $EnvFile).FullName

$Env = @{}
$lineNo = 0
Get-Content -LiteralPath $EnvFile -Encoding UTF8 | ForEach-Object {
    $lineNo++
    $line = $_.Trim()
    if ($line -eq "" -or $line.StartsWith("#")) { return }
    $idx = $line.IndexOf('=')
    if ($idx -lt 1) { WARN "第 $lineNo 行" "不是 KEY=VALUE，已忽略：$line"; return }
    $k = $line.Substring(0, $idx).Trim()
    $v = $line.Substring($idx + 1).Trim()
    if ($v.StartsWith('"') -and $v.EndsWith('"') -and $v.Length -ge 2) { $v = $v.Substring(1, $v.Length - 2) }
    if ($v.StartsWith("'") -and $v.EndsWith("'") -and $v.Length -ge 2) { $v = $v.Substring(1, $v.Length - 2) }
    $Env[$k] = $v
}
OK "解析变量" ("共 " + $Env.Count + " 项")

function Get-Env([string]$name) {
    if ($Env.ContainsKey($name)) { return [string]$Env[$name] }
    return ""
}
function Has-Env([string]$name) {
    return (-not [string]::IsNullOrWhiteSpace((Get-Env $name)))
}

# ---------------- 全局 ----------------
Section "全局与对外地址"
$mode = Get-Env 'RILAPAY_CHANNEL_MODE'
if ($mode -eq 'real') { OK "RILAPAY_CHANNEL_MODE" "real（强制真实渠道，缺失会回落 MOCK 并 ERROR）" }
elseif ($mode -eq 'auto') { WARN "RILAPAY_CHANNEL_MODE" "auto（按渠道独立判断，建议首批用 real 以便暴露问题）" }
elseif ($mode -eq 'mock') { FAIL "RILAPAY_CHANNEL_MODE" "mock（不会产生真实资金，改收款必须设 real）" }
else { FAIL "RILAPAY_CHANNEL_MODE" "未设置或非法：'$mode'（应为 real）" }

$baseUrl = Get-Env 'RILAPAY_PUBLIC_BASE_URL'
if ([string]::IsNullOrWhiteSpace($baseUrl)) {
    WARN "RILAPAY_PUBLIC_BASE_URL" "未设置：二维码/跳转返回会用 127.0.0.1，手机扫不了"
} elseif (-not $baseUrl.StartsWith('https://')) {
    FAIL "RILAPAY_PUBLIC_BASE_URL" "不是 https：$baseUrl"
} else {
    OK "RILAPAY_PUBLIC_BASE_URL" $baseUrl
}

$secret = Get-Env 'RILAPAY_EVENT_SECRET'
if ($secret -eq 'dev-event-secret-change-me' -or [string]::IsNullOrWhiteSpace($secret)) {
    WARN "RILAPAY_EVENT_SECRET" "仍是默认值，上线前必须替换"
} else { OK "RILAPAY_EVENT_SECRET" "已自定义" }

# ---------------- 微信 ----------------
Section "微信支付 APIv3"
$wxMch = Get-Env 'WECHAT_MCH_ID'
if ($wxMch -match '^\d{8,12}$') { OK "WECHAT_MCH_ID" $wxMch }
elseif ([string]::IsNullOrWhiteSpace($wxMch)) { FAIL "WECHAT_MCH_ID" "未填写" }
else { FAIL "WECHAT_MCH_ID" "格式不对（应为 8~12 位数字）：$wxMch" }

$v3 = Get-Env 'WECHAT_API_V3_KEY'
if ($v3.Length -eq 32) { OK "WECHAT_API_V3_KEY" "长度 32" }
elseif ([string]::IsNullOrWhiteSpace($v3)) { FAIL "WECHAT_API_V3_KEY" "未填写" }
else { FAIL "WECHAT_API_V3_KEY" ("长度应为 32，实际 " + $v3.Length + "（复制时多/少了字符）") }

$serial = Get-Env 'WECHAT_MERCHANT_SERIAL_NUMBER'
if ($serial -match '^[0-9A-Fa-f]{16,64}$') { OK "WECHAT_MERCHANT_SERIAL_NUMBER" ($serial.Substring(0, [Math]::Min(16, $serial.Length)) + "...") }
elseif ([string]::IsNullOrWhiteSpace($serial)) { FAIL "WECHAT_MERCHANT_SERIAL_NUMBER" "未填写" }
else { FAIL "WECHAT_MERCHANT_SERIAL_NUMBER" "应为十六进制串（40 位）：$serial" }

$keyPath = Resolve-Relative (Get-Env 'WECHAT_MERCHANT_PRIVATE_KEY_PATH')
if ([string]::IsNullOrWhiteSpace($keyPath)) {
    FAIL "WECHAT_MERCHANT_PRIVATE_KEY_PATH" "未填写"
} elseif (-not (Test-Path -LiteralPath $keyPath)) {
    FAIL "WECHAT_MERCHANT_PRIVATE_KEY_PATH" "文件不存在：$keyPath"
} else {
    $txt = Get-Content -LiteralPath $keyPath -Raw
    if ($txt -match 'BEGIN RSA PRIVATE KEY') {
        FAIL "apiclient_key.pem" "是 PKCS1（BEGIN RSA PRIVATE KEY），必须转 PKCS8：openssl pkcs8 -topk8 -inform PEM -in apiclient_key.pem -outform PEM -nocrypt -out key8.pem"
    } elseif ($txt -match 'BEGIN PRIVATE KEY') {
        OK "apiclient_key.pem" "PKCS8 格式，存在"
    } else {
        FAIL "apiclient_key.pem" "看不到 PEM 头，不是合法私钥文件"
    }
}

$pubPath = Resolve-Relative (Get-Env 'WECHAT_PLATFORM_PUBLIC_KEY_PATH')
$pubId = Get-Env 'WECHAT_PLATFORM_PUBLIC_KEY_ID'
$certPath = Resolve-Relative (Get-Env 'WECHAT_PLATFORM_CERTIFICATE_PATH')
if (-not [string]::IsNullOrWhiteSpace($pubPath) -or -not [string]::IsNullOrWhiteSpace($pubId)) {
    if ([string]::IsNullOrWhiteSpace($pubPath) -or -not (Test-Path -LiteralPath $pubPath)) {
        FAIL "WECHAT_PLATFORM_PUBLIC_KEY_PATH" "公钥文件不存在：$pubPath"
    } else {
        $pubTxt = Get-Content -LiteralPath $pubPath -Raw
        if ($pubTxt -match 'BEGIN PUBLIC KEY') { OK "微信支付公钥" "pub_key.pem 存在（公钥模式）" }
        else { FAIL "微信支付公钥" "不是 PEM 公钥（缺 BEGIN PUBLIC KEY）" }
    }
    if ($pubId -match '^PUB_KEY_ID_') { OK "WECHAT_PLATFORM_PUBLIC_KEY_ID" $pubId }
    elseif ([string]::IsNullOrWhiteSpace($pubId)) { FAIL "WECHAT_PLATFORM_PUBLIC_KEY_ID" "公钥模式必填（PUB_KEY_ID_ 开头）" }
    else { FAIL "WECHAT_PLATFORM_PUBLIC_KEY_ID" "格式应为 PUB_KEY_ID_ 开头：$pubId" }
    if (-not [string]::IsNullOrWhiteSpace($certPath)) {
        WARN "平台证书模式" "公钥模式与证书模式同时配置，建议只留公钥模式（删掉 WECHAT_PLATFORM_CERTIFICATE_PATH）"
    }
} elseif (-not [string]::IsNullOrWhiteSpace($certPath)) {
    WARN "微信平台证书模式" "新商户（2024-10 之后）不再下发平台证书，会初始化失败回落 MOCK，建议改公钥模式"
} else {
    FAIL "微信平台公钥/证书" "两者都没配：公钥模式需要 PATH + ID"
}

$wxNotify = Get-Env 'WECHAT_NOTIFY_URL'
if ($wxNotify -like 'https://*/v1/notify/wechat') { OK "WECHAT_NOTIFY_URL" $wxNotify }
elseif ([string]::IsNullOrWhiteSpace($wxNotify)) { FAIL "WECHAT_NOTIFY_URL" "未填写" }
else { FAIL "WECHAT_NOTIFY_URL" "必须是 https://域名/v1/notify/wechat：$wxNotify" }

$wxApp = Get-Env 'WECHAT_APP_ID_NATIVE'
if ($wxApp -match '^wx[0-9a-zA-Z]{16}$') { OK "WECHAT_APP_ID_NATIVE" $wxApp }
elseif ([string]::IsNullOrWhiteSpace($wxApp)) {
    if ((Get-Env 'WECHAT_APP_ID_H5') -or (Get-Env 'WECHAT_APP_ID_APP') -or (Get-Env 'WECHAT_APP_ID_JSAPI')) {
        WARN "WECHAT_APP_ID_NATIVE" "未填，Native 扫码下单会报 APPID_MISSING"
    } else { FAIL "WECHAT_APP_ID_*" "一个 AppID 都没配，微信渠道必然不可用" }
} else { WARN "WECHAT_APP_ID_NATIVE" "不是 wx 开头的 18 位：$wxApp（公众号/开放平台应用 AppID 一般 wx + 16 位）" }

# ---------------- 支付宝 ----------------
Section "支付宝开放平台"
$aliApp = Get-Env 'ALIPAY_APP_ID'
if ($aliApp -match '^\d{16}$') { OK "ALIPAY_APP_ID" $aliApp }
elseif ([string]::IsNullOrWhiteSpace($aliApp)) { FAIL "ALIPAY_APP_ID" "未填写" }
else { WARN "ALIPAY_APP_ID" "支付宝 APPID 一般是 16 位数字：$aliApp" }

$aliPriv = Resolve-Relative (Get-Env 'ALIPAY_APP_PRIVATE_KEY_PATH')
if ([string]::IsNullOrWhiteSpace($aliPriv)) {
    FAIL "ALIPAY_APP_PRIVATE_KEY_PATH" "未填写"
} elseif (-not (Test-Path -LiteralPath $aliPriv)) {
    FAIL "ALIPAY_APP_PRIVATE_KEY_PATH" "文件不存在：$aliPriv"
} else {
    $t = Get-Content -LiteralPath $aliPriv -Raw
    if ($t -match 'BEGIN RSA PRIVATE KEY') {
        FAIL "应用私钥" "PKCS1 格式，支付宝只认 PKCS8，需 openssl pkcs8 转换"
    } elseif ($t -match 'BEGIN PRIVATE KEY') { OK "应用私钥" "PKCS8，存在" }
    else { FAIL "应用私钥" "无 PEM 头" }
}

$aliPub = Resolve-Relative (Get-Env 'ALIPAY_PUBLIC_KEY_PATH')
if ([string]::IsNullOrWhiteSpace($aliPub)) {
    FAIL "ALIPAY_PUBLIC_KEY_PATH" "未填写"
} elseif (-not (Test-Path -LiteralPath $aliPub)) {
    FAIL "ALIPAY_PUBLIC_KEY_PATH" "文件不存在：$aliPub"
} else {
    $t = Get-Content -LiteralPath $aliPub -Raw
    if ($t -match 'BEGIN PUBLIC KEY') { OK "支付宝公钥" "存在（确认是「支付宝公钥」而非应用公钥）" }
    elseif ($t -match 'BEGIN RSA PUBLIC KEY') { FAIL "支付宝公钥" "PKCS1 公钥，需转 X.509（openssl rsa -pubin -in ... -RSAPublicKey_out 的反向转换）" }
    else { FAIL "支付宝公钥" "无 PEM 头" }
}

$aliNotify = Get-Env 'ALIPAY_NOTIFY_URL'
if ($aliNotify -like 'https://*/v1/notify/alipay') { OK "ALIPAY_NOTIFY_URL" $aliNotify }
elseif ([string]::IsNullOrWhiteSpace($aliNotify)) { FAIL "ALIPAY_NOTIFY_URL" "未填写" }
else { FAIL "ALIPAY_NOTIFY_URL" "必须是 https://域名/v1/notify/alipay：$aliNotify" }

$aliGw = Get-Env 'ALIPAY_GATEWAY_URL'
if ($aliGw -like 'https://openapi.alipay.com/*') { OK "ALIPAY_GATEWAY_URL" "生产网关" }
elseif ($aliGw -like '*sandbox*') { WARN "ALIPAY_GATEWAY_URL" "沙箱网关（沙箱不产生真实资金）：$aliGw" }
else { WARN "ALIPAY_GATEWAY_URL" $aliGw }

# ---------------- 网络 ----------------
if (-not $SkipNetwork) {
    Section "网络可达性（回调必须公网可访问）"
    try {
        $ip = (Invoke-RestMethod -Uri 'https://api.ipify.org' -TimeoutSec 10).Trim()
        OK "本机出口公网 IP" $ip
    } catch {
        WARN "本机出口公网 IP" "查询失败（可能被限制），不影响后续"
    }

    foreach ($pair in @(@('微信回调', $wxNotify), @('支付宝回调', $aliNotify))) {
        $name = $pair[0]; $u = $pair[1]
        if ([string]::IsNullOrWhiteSpace($u) -or -not $u.StartsWith('https://')) {
            WARN $name "地址非法，跳过探活"
            continue
        }
        try {
            $hostName = ([Uri]$u).Host
            $dns = [System.Net.Dns]::GetHostAddresses($hostName) | ForEach-Object { $_.IPAddressToString }
            OK ($name + " DNS") ($hostName + " -> " + ($dns -join ", "))
        } catch {
            FAIL ($name + " DNS") ("解析失败：" + $u); continue
        }
        try {
            # 用 POST 空 JSON 探活：平台回调都是 POST，返回 4xx/5xx 也证明「公网可达 + 走到了应用」
            $resp = Invoke-WebRequest -Uri $u -Method POST -Body '{"probe":true}' `
                -ContentType 'application/json' -TimeoutSec 15 -UseBasicParsing
            OK ($name + " 可达") ("HTTP " + [int]$resp.StatusCode)
        } catch {
            $code = $null
            if ($null -ne $_.Exception.Response) { $code = [int]$_.Exception.Response.StatusCode }
            if ($null -ne $code) {
                OK ($name + " 可达") ("HTTP " + $code + "（有响应即已通到服务，验签失败属正常）")
            } else {
                FAIL ($name + " 可达") ("连不上：" + $_.Exception.Message + "  → 检查域名解析、HTTPS 证书、反代是否转发到 8080")
            }
        }
    }
} else {
    Section "网络可达性"
    WARN "已跳过" "（-SkipNetwork）"
}

# ---------------- 汇总 ----------------
$failCount = @($script:Results | Where-Object { $_.Level -eq 'FAIL' }).Count
$warnCount = @($script:Results | Where-Object { $_.Level -eq 'WARN' }).Count
$okCount   = @($script:Results | Where-Object { $_.Level -eq 'OK' }).Count

Write-Host ""
Write-Host ("汇总：OK=" + $okCount + "  WARN=" + $warnCount + "  FAIL=" + $failCount) -ForegroundColor White
if ($failCount -eq 0) {
    Write-Host "结论：可以启动真实渠道。" -ForegroundColor Green
    Write-Host "  powershell -ExecutionPolicy Bypass -File backend\scripts\run-real.ps1" -ForegroundColor DarkGray
} else {
    Write-Host "结论：还有 $failCount 项阻塞，修完再启动（FAIL 会直接导致该渠道回落 MOCK）。" -ForegroundColor Red
}
Write-Host ""
exit $failCount
