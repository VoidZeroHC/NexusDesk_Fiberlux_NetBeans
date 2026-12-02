param(
    [Parameter(Mandatory=$true)][string]$BackupFile,
    [string]$DataDir = "data"
)

$ErrorActionPreference = "Stop"
$ProjectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $ProjectRoot

try {
    if (-not (Test-Path $BackupFile)) {
        throw "No existe el archivo de respaldo: $BackupFile"
    }

    $shaFile = "$BackupFile.sha256"
    if (Test-Path $shaFile) {
        $expected = ((Get-Content $shaFile -TotalCount 1).Split(" ")[0]).Trim().ToUpperInvariant()
        $actual = (Get-FileHash -Path $BackupFile -Algorithm SHA256).Hash.ToUpperInvariant()
        if ($expected -ne $actual) {
            throw "Fallo de integridad SHA-256. Esperado=$expected Actual=$actual"
        }
        Write-Host "Integridad SHA-256 verificada correctamente."
    }

    if (Test-Path $DataDir) {
        $preRestore = "backups\pre_restore_$(Get-Date -Format 'yyyyMMdd_HHmmss')"
        New-Item -ItemType Directory -Force -Path $preRestore | Out-Null
        Copy-Item -Path (Join-Path $DataDir "*") -Destination $preRestore -Recurse -Force -ErrorAction SilentlyContinue
        Write-Host "Copia preventiva creada en $preRestore"
    }

    New-Item -ItemType Directory -Force -Path $DataDir | Out-Null
    Expand-Archive -Path $BackupFile -DestinationPath $DataDir -Force

    New-Item -ItemType Directory -Force -Path "logs" | Out-Null
    $msg = "[$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')] RESTORE OK <- $BackupFile"
    Add-Content -Path "logs\maintenance.log" -Value $msg
    Write-Host $msg
} finally {
    Pop-Location
}
