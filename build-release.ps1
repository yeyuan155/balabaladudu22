# 打正式发布包：前端构建 -> 后端打包（前端产物进 jar） -> 冒烟提示
# 用法：.\build-release.ps1            带测试打包
#       .\build-release.ps1 -SkipTests  跳过测试（只用于紧急出包）
param(
    [switch]$SkipTests
)

$ErrorActionPreference = 'Stop'
$root     = $PSScriptRoot
$frontend = Join-Path $root 'frontend'
$backend  = Join-Path $root 'backend'

function Resolve-JavaHome {
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) { return $env:JAVA_HOME }
    throw '找不到 JDK 17，请先把 JAVA_HOME 指向 JDK 17'
}

$env:JAVA_HOME = Resolve-JavaHome
if (-not (Get-Command mvn -ErrorAction SilentlyContinue)) {
    throw '找不到 mvn，请先安装 Maven 3.9+ 并加入 PATH'
}
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"

Write-Host '[1/4] 构建前端...' -ForegroundColor Cyan
Push-Location $frontend
try {
    npm run build
} finally {
    Pop-Location
}

Write-Host '[2/4] 打包后端（前端 dist 会复制进 jar 的 static/）...' -ForegroundColor Cyan
Push-Location $backend
try {
    if ($SkipTests) {
        & mvn -B -q -DskipTests package
    } else {
        & mvn -B -q package
    }
    if ($LASTEXITCODE -ne 0) { throw "maven 打包失败（退出码 $LASTEXITCODE）" }
} finally {
    Pop-Location
}

$jar = Join-Path $backend 'target\tablehub-backend-0.1.0.jar'
$size = [math]::Round((Get-Item -LiteralPath $jar).Length / 1MB, 1)
Write-Host "[3/4] 后端完成：$jar（$size MB）" -ForegroundColor Green

Write-Host '[4/4] 组装发布包...' -ForegroundColor Cyan
$stamp  = Get-Date -Format 'yyyyMMdd-HHmm'
$dist   = Join-Path $root "dist\tablehub-$stamp"
New-Item -ItemType Directory -Force -Path $dist | Out-Null
Copy-Item -LiteralPath $jar -Destination (Join-Path $dist 'tablehub-backend-0.1.0.jar') -Force
foreach ($s in 'start-tablehub.ps1', 'stop-tablehub.ps1', 'backup-tablehub.ps1', 'README.md') {
    $src = Join-Path $root $s
    if (Test-Path -LiteralPath $src) { Copy-Item -LiteralPath $src -Destination (Join-Path $dist $s) -Force }
}
# 反代模板：开放局域网时照抄改域名即可
$deploySrc = Join-Path $root 'deploy'
if (Test-Path -LiteralPath $deploySrc) {
    Copy-Item -LiteralPath $deploySrc -Destination (Join-Path $dist 'deploy') -Recurse -Force
}
$zip = "$dist.zip"
if (Test-Path -LiteralPath $zip) { Remove-Item -LiteralPath $zip -Force }
Compress-Archive -Path (Join-Path $dist '*') -DestinationPath $zip -CompressionLevel Optimal
$zipSize = [math]::Round((Get-Item -LiteralPath $zip).Length / 1MB, 1)
Write-Host "发布包：$zip（$zipSize MB）" -ForegroundColor Green
Write-Host '解压后目录里只有 jar 与几个脚本，首次启动会自动生成 data/storage/logs，页面在 http://127.0.0.1:8080/' -ForegroundColor Cyan
