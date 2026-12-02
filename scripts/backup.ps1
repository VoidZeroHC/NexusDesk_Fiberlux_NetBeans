param(
    [string]$DataDir = "data",
    [string]$BackupDir = "backups",
    [int]$RetentionDays = 7
)

$ErrorActionPreference = "Stop"
$ProjectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $ProjectRoot

try {
    if (-not (Test-Path $DataDir)) {
        throw "No existe el directorio de datos: $DataDir"
    }
    New-Item -ItemType Directory -Force -Path $BackupDir | Out-Null
    New-Item -ItemType Directory -Force -Path "logs" | Out-Null

    $timestamp = Get-Date -Format "yyyyMMdd_HHmmss"
    $stageDir = Join-Path $BackupDir "stage_$timestamp"
    $zipFile = Join-Path $BackupDir "nexusdesk_backup_$timestamp.zip"
    New-Item -ItemType Directory -Force -Path $stageDir | Out-Null

    Copy-Item -Path (Join-Path $DataDir "*") -Destination $stageDir -Recurse -Force

    # Si MySQL está configurado en entorno y mysqldump existe, incluir dump SQL
    if ($env:DB_URL -and (Get-Command mysqldump -ErrorAction SilentlyContinue)) {
        $dbUser = if ($env:DB_USER) { $env:DB_USER } else { "app_fiberlux" }
        $dumpOut = Join-Path $stageDir "tickets_db.sql"
        if ($env:DB_PASSWORD) { $env:MYSQL_PWD = $env:DB_PASSWORD }
        & mysqldump -u $dbUser --single-transaction --routines --triggers tickets_db | Out-File -Encoding utf8 $dumpOut
        Remove-Item Env:\MYSQL_PWD -ErrorAction SilentlyContinue
    }

    Compress-Archive -Path (Join-Path $stageDir "*") -DestinationPath $zipFile -Force
    Remove-Item -Path $stageDir -Recurse -Force

    $hash = (Get-FileHash -Path $zipFile -Algorithm SHA256).Hash
    "$hash  $(Split-Path -Leaf $zipFile)" | Out-File -FilePath "$zipFile.sha256" -Encoding ascii

    # Rotación por antigüedad
    $cutoff = (Get-Date).AddDays(-$RetentionDays)
    Get-ChildItem -Path $BackupDir -Filter "nexusdesk_backup_*.zip*" | Where-Object { $_.LastWriteTime -lt $cutoff } | Remove-Item -Force

    $msg = "[$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')] BACKUP OK -> $zipFile (SHA256=$hash)"
    Add-Content -Path "logs\maintenance.log" -Value $msg
    Write-Host $msg
} finally {
    Pop-Location
}
