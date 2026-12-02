param(
    [switch]$Uninstall
)

$ErrorActionPreference = "Stop"
$ProjectRoot = Split-Path -Parent $PSScriptRoot

$tasks = @(
    @{ Name = "NexusDesk_Backup_Diario"; Script = "scripts\backup.ps1"; Schedule = "/SC DAILY /ST 02:00" },
    @{ Name = "NexusDesk_Healthcheck_5m"; Script = "scripts\healthcheck.ps1"; Schedule = "/SC MINUTE /MO 5" },
    @{ Name = "NexusDesk_Limpieza_Logs"; Script = "scripts\limpiar_logs.ps1"; Schedule = "/SC WEEKLY /D SUN /ST 03:30" }
)

foreach ($t in $tasks) {
    if ($Uninstall) {
        & schtasks /Delete /TN $t.Name /F 2>$null
        Write-Host "Tarea eliminada (si existía): $($t.Name)"
        continue
    }
    $scriptPath = Join-Path $ProjectRoot $t.Script
    $cmd = "powershell.exe -NoProfile -ExecutionPolicy Bypass -File `"$scriptPath`""
    $args = @("/Create", "/TN", $t.Name, "/TR", $cmd) + ($t.Schedule -split " ") + @("/F")
    & schtasks @args | Out-Null
    Write-Host "Tarea programada registrada: $($t.Name) [$($t.Schedule)]"
}
