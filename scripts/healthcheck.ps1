param(
    [string]$Url = "http://127.0.0.1:8090/api/health",
    [int]$TimeoutSec = 5
)

$ProjectRoot = Split-Path -Parent $PSScriptRoot
$LogFile = Join-Path $ProjectRoot "logs\maintenance.log"
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $LogFile) | Out-Null

try {
    $resp = Invoke-RestMethod -Uri $Url -Method Get -TimeoutSec $TimeoutSec
    $line = "[$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')] HEALTHCHECK OK -> status=$($resp.status) uptime=$($resp.uptimeSegundos)s heapPct=$($resp.jvm.heapUsoPct)%"
    Add-Content -Path $LogFile -Value $line
    Write-Host $line
    if ($resp.status -ne "UP") { exit 1 }
    exit 0
} catch {
    $line = "[$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')] HEALTHCHECK ERROR -> $($_.Exception.Message)"
    Add-Content -Path $LogFile -Value $line
    Write-Error $line
    exit 1
}
