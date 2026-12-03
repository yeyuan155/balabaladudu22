# 备份 tablehub：数据库 + 原始文件 + 密钥文件
# 用法：.\backup-tablehub.ps1                备份到 backups\yyyyMMdd-HHmmss
#       .\backup-tablehub.ps1 -StopService   先停服务再备份（H2 独占，最稳）
# 说明：H2 是嵌入式库，服务运行中直接拷 .mv.db 可能拿到不一致的副本，
#       默认要求先停服；-Online 才会在不停服时调用 H2 的 BACKUP TO（需要 h2 jar）。
param(
    [string]$TargetDir = '',
    [switch]$StopService,
    [switch]$Online,
    [int]$Keep = 14
)

$ErrorActionPreference = 'Stop'
$root    = $PSScriptRoot
$backend = Join-Path $root 'backend'
$dataDir = Join-Path $backend 'data'
$storage = Join-Path $backend 'storage'
$dbFile  = Join-Path $dataDir 'tablehub.mv.db'

if (-not (Test-Path -LiteralPath $dbFile)) { throw "没有找到数据库文件：$dbFile" }

if (-not $TargetDir) {
    $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
    $TargetDir = Join-Path $root "backups\$stamp"
}
New-Item -ItemType Directory -Force -Path $TargetDir | Out-Null

if ($StopService) {
    Write-Host '先停止服务，避免拷贝到写一半的库文件...' -ForegroundColor Cyan
    & (Join-Path $root 'stop-tablehub.ps1')
    Start-Sleep -Seconds 2
}

function Copy-Tree([string]$from, [string]$to) {
    if (-not (Test-Path -LiteralPath $from)) { return }
    New-Item -ItemType Directory -Force -Path $to | Out-Null
    & robocopy $from $to /E /NFL /NDL /NJH /NJS /R:1 /W:1 | Out-Null
    if ($LASTEXITCODE -ge 8) { throw "复制失败：$from -> $to（robocopy 退出码 $LASTEXITCODE）" }
}

# 1) 数据库
if ($Online) {
    $h2 = Get-ChildItem (Join-Path $env:USERPROFILE '.m2\repository\com\h2database\h2') -Recurse -Filter 'h2-*.jar' -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending | Select-Object -First 1
    if (-not $h2) { throw '在线备份需要 H2 jar（~/.m2 里没找到）。请改用 -StopService' }
    $pw = (Get-Content -LiteralPath (Join-Path $dataDir '.db-password') -Raw).Trim()
    $java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { 'java' }
    $sql = "BACKUP TO '$($TargetDir -replace '\\','/')/tablehub.mv.db';"
    & $java -cp $h2.FullName org.h2.tools.Shell `
        -url "jdbc:h2:file:$dbFile;MODE=MySQL" -user sa -password $pw -sql $sql
    if ($LASTEXITCODE -ne 0) { throw '在线备份失败（H2 BACKUP TO 返回非 0）' }
} else {
    Copy-Item -LiteralPath $dbFile -Destination (Join-Path $TargetDir 'tablehub.mv.db') -Force
}

# 2) 原始文件
Copy-Tree $storage (Join-Path $TargetDir 'storage')

# 3) 密钥与初始化文件（恢复时必须一起还原，否则库打不开、旧令牌全失效）
foreach ($name in '.db-password', '.auth-secret', '.admin-init', '.super-admin') {
    $f = Join-Path $dataDir $name
    if (Test-Path -LiteralPath $f) {
        Copy-Item -LiteralPath $f -Destination (Join-Path $TargetDir $name) -Force
    }
}

# 4) 版本信息，方便回滚时知道备份的是哪一版
$jar = Join-Path $backend 'target\tablehub-backend-0.1.0.jar'
$info = @(
    "backup_at=$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')",
    "db_size=$((Get-Item -LiteralPath $dbFile).Length)",
    "jar=$jar",
    "jar_mtime=$((Get-Item -LiteralPath $jar -ErrorAction SilentlyContinue).LastWriteTime)"
)
Set-Content -LiteralPath (Join-Path $TargetDir 'backup-info.txt') -Value $info -Encoding utf8

# 5) 只保留最近 N 份
$backups = Get-ChildItem (Join-Path $root 'backups') -Directory -ErrorAction SilentlyContinue |
    Sort-Object Name -Descending
if ($Keep -gt 0 -and $backups.Count -gt $Keep) {
    $backups | Select-Object -Skip $Keep | ForEach-Object {
        Remove-Item -LiteralPath $_.FullName -Recurse -Force -ErrorAction SilentlyContinue
        Write-Host "已清理旧备份：$($_.Name)" -ForegroundColor DarkGray
    }
}

Write-Host "备份完成：$TargetDir" -ForegroundColor Green
if ($StopService) {
    Write-Host '需要恢复服务时执行：.\start-tablehub.ps1' -ForegroundColor Cyan
}
# robocopy 成功时也会返回 1，这里显式归零，免得计划任务把成功当失败
exit 0
