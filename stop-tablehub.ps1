# 停止 tablehub：释放 8080 / 5173 端口
param(
    [int]$BackendPort  = 8080,
    [int]$FrontendPort = 5173
)

foreach ($port in @($BackendPort, $FrontendPort)) {
    $conn = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue
    if (-not $conn) { Write-Host "端口 $port 没有进程占用。" -ForegroundColor DarkGray; continue }
    foreach ($procId in ($conn | Select-Object -ExpandProperty OwningProcess -Unique)) {
        try {
            Stop-Process -Id $procId -Force
            Write-Host "已停止端口 $port 上的进程 $procId。" -ForegroundColor Green
        } catch {
            Write-Host "无法停止进程 $procId：$($_.Exception.Message)" -ForegroundColor Red
        }
    }
}
