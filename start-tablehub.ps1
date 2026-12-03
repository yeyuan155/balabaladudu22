# 一键启动 tablehub
# 默认：只起后端 8080，页面由 jar 内的前端静态资源提供（正式发布形态）
# 开发：.\start-tablehub.ps1 -Dev   同时起 Vite 5173（改前端代码热更新用）
param(
    [int]$BackendPort  = 8080,
    [int]$FrontendPort = 5173,
    [switch]$Dev
)

$ErrorActionPreference = 'Stop'
$root     = $PSScriptRoot
# 两种部署形态都支持：
#   工程目录：tablehub\backend\target\tablehub-*.jar，数据在 backend\data
#   发布包：  解压目录\tablehub-*.jar，数据在解压目录\data（jar 与脚本放在一起）
$backend  = if (Test-Path -LiteralPath (Join-Path $root 'backend')) { Join-Path $root 'backend' } else { $root }
$frontend = Join-Path $root 'frontend'
$jar      = Get-ChildItem -Path @(
                (Join-Path $backend 'target\tablehub-*.jar'),
                (Join-Path $root 'app\tablehub-*.jar'),
                (Join-Path $root 'tablehub-*.jar')
            ) -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1
$logDir   = Join-Path $backend 'logs'
$outLog   = Join-Path $logDir 'boot.out.log'
$errLog   = Join-Path $logDir 'boot.err.log'

function Resolve-Java {
    if ($env:JAVA_HOME) {
        $p = Join-Path $env:JAVA_HOME 'bin\java.exe'
        if (Test-Path -LiteralPath $p) { return $p }
    }
    $cmd = Get-Command java.exe -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    throw '找不到 JDK 17。请先把 JAVA_HOME 指向 JDK 17，或把 java 加入 PATH'
}

function Test-PortBusy([int]$port) {
    return [bool](Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue)
}

# ---------- 密钥与库口令 ----------
# 两项都不写进仓库：库口令存 data/.db-password，令牌密钥存 data/.auth-secret，启动时以环境变量注入
$dataDir        = Join-Path $backend 'data'
$dbFile         = Join-Path $dataDir 'tablehub.mv.db'
$dbPassFile     = Join-Path $dataDir '.db-password'
$authSecretFile = Join-Path $dataDir '.auth-secret'

if (-not (Test-Path -LiteralPath $dataDir)) {
    New-Item -ItemType Directory -Path $dataDir | Out-Null
}
if (-not (Test-Path -LiteralPath $logDir)) {
    New-Item -ItemType Directory -Path $logDir | Out-Null
}

function New-RandomSecret([int]$byteLength) {
    $bytes = New-Object byte[] $byteLength
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    return ([Convert]::ToBase64String($bytes)).Replace('+', '').Replace('/', '').Replace('=', '')
}

if (-not (Test-Path -LiteralPath $dbPassFile)) {
    if (Test-Path -LiteralPath $dbFile) {
        throw "库文件 $dbFile 已存在，但缺少 $dbPassFile（库口令文件）：无法得知这个库的口令。请从备份恢复该文件后再启动。"
    }
    Set-Content -LiteralPath $dbPassFile -Value (New-RandomSecret 24) -NoNewline -Encoding ascii
    Write-Host "已生成新的数据库口令：$dbPassFile" -ForegroundColor Cyan
}
$env:TABLEHUB_DB_PASSWORD = (Get-Content -LiteralPath $dbPassFile -Raw).Trim()

if (-not (Test-Path -LiteralPath $authSecretFile)) {
    Set-Content -LiteralPath $authSecretFile -Value (New-RandomSecret 48) -NoNewline -Encoding ascii
    Write-Host "已生成新的令牌签名密钥：$authSecretFile（旧登录态会失效，需重新登录）" -ForegroundColor Cyan
}
$env:TABLEHUB_AUTH_SECRET = (Get-Content -LiteralPath $authSecretFile -Raw).Trim()

# 日志落盘目录（应用内 logback 也写这里，按天滚动）
$env:TABLEHUB_LOG_DIR = $logDir

# 超级管理员：文件第一行账号、第二行口令；不写进源码，只在启动时注入
$superAdminFile = Join-Path $dataDir '.super-admin'
if (Test-Path -LiteralPath $superAdminFile) {
    $lines = @(Get-Content -LiteralPath $superAdminFile)
    if ($lines.Count -ge 2 -and $lines[0].Trim() -and $lines[1].Trim()) {
        $env:TABLEHUB_SUPER_ADMIN_USER     = $lines[0].Trim()
        $env:TABLEHUB_SUPER_ADMIN_PASSWORD = $lines[1].Trim()
    } else {
        Write-Host "data\.super-admin 格式不对（第一行账号、第二行口令），本次不初始化超级管理员。" -ForegroundColor Yellow
    }
}

# ---------- 后端 ----------
if (Test-PortBusy $BackendPort) {
    Write-Host "后端 $BackendPort 已在监听，跳过启动。" -ForegroundColor Yellow
} else {
    if (-not $jar) {
        throw "没找到 tablehub-*.jar，请先在 backend 目录执行 mvn package（或运行 build-release.ps1）"
    }
    $java = Resolve-Java
    # 关键：把 stdout/stderr 落到文件，否则隐藏窗口的进程日志会直接丢失
    Start-Process -FilePath $java `
        -ArgumentList '-Xmx512m', '-Dfile.encoding=UTF-8', '-jar', $jar.FullName, "--server.port=$BackendPort" `
        -WorkingDirectory $backend -WindowStyle Hidden `
        -RedirectStandardOutput $outLog -RedirectStandardError $errLog
    $ok = $false
    for ($i = 0; $i -lt 60; $i++) {
        Start-Sleep -Seconds 2
        try {
            $r = Invoke-RestMethod -Uri "http://127.0.0.1:$BackendPort/api/health" -TimeoutSec 3
            if ($r.data -eq 'up') { $ok = $true; break }
        } catch { }
    }
    if (-not $ok) { throw "后端 120 秒内没有起来，看 $outLog 与 $logDir\tablehub.log" }
    Write-Host "后端已启动：http://127.0.0.1:$BackendPort/api/health -> up" -ForegroundColor Green
}

# ---------- 前端（仅开发模式） ----------
if ($Dev) {
    if (Test-PortBusy $FrontendPort) {
        Write-Host "前端 $FrontendPort 已在监听，跳过启动。" -ForegroundColor Yellow
    } else {
        if (-not (Test-Path -LiteralPath (Join-Path $frontend 'node_modules'))) {
            Write-Host '首次启动，安装前端依赖（约 1-2 分钟）...' -ForegroundColor Cyan
            Push-Location $frontend
            npm install --registry=https://registry.npmmirror.com
            Pop-Location
        }
        Start-Process -FilePath 'node' `
            -ArgumentList 'node_modules/vite/bin/vite.js', '--host', '127.0.0.1', '--port', "$FrontendPort", '--strictPort' `
            -WorkingDirectory $frontend -WindowStyle Hidden `
            -RedirectStandardOutput (Join-Path $logDir 'vite.out.log') `
            -RedirectStandardError (Join-Path $logDir 'vite.err.log')
        Start-Sleep -Seconds 8
        try {
            $r = Invoke-WebRequest -Uri "http://127.0.0.1:$FrontendPort/" -UseBasicParsing -TimeoutSec 5
            if ($r.StatusCode -ne 200) { throw "前端返回 $($r.StatusCode)" }
            Write-Host "前端（开发模式）已启动：http://127.0.0.1:$FrontendPort/" -ForegroundColor Green
        } catch {
            throw "前端启动失败：$($_.Exception.Message)（看 $logDir\vite.err.log）"
        }
    }
}

Write-Host ''
if ($Dev) {
    Write-Host '打开浏览器：http://127.0.0.1:5173（开发模式，热更新）' -ForegroundColor Cyan
} else {
    Write-Host "打开浏览器：http://127.0.0.1:$BackendPort/（前后端同一个端口）" -ForegroundColor Cyan
}
Write-Host "日志：$logDir\tablehub.log、$outLog"
Write-Host '停止：.\stop-tablehub.ps1'
