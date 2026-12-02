param(
    [int]$RetentionDays = 30
)

$ProjectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $ProjectRoot
try {
    New-Item -ItemType Directory -Force -Path "logs" | Out-Null
    $cutoff = (Get-Date).AddDays(-$RetentionDays)
    $removed = 0
    Get-ChildItem -Path "logs" -File | Where-Object {
        $_.Name -match '\d{4}-\d{2}-\d{2}' -and $_.LastWriteTime -lt $cutoff
    } | ForEach-Object {
        Remove-Item $_.FullName -Force
        $removed++
    }
    $msg = "[$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')] LIMPIEZA_LOGS OK -> eliminados=$removed (retencion=${RetentionDays}d)"
    Add-Content -Path "logs\maintenance.log" -Value $msg
    Write-Host $msg
} finally {
    Pop-Location
}
