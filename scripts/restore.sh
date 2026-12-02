#!/usr/bin/env bash
set -euo pipefail

if [ $# -lt 1 ]; then
  echo "Uso: $0 <ruta_backup.tar.gz>" >&2
  exit 1
fi

BACKUP_FILE="$1"
PROJECT_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DATA_DIR="${NEXUSDESK_DATA:-$PROJECT_ROOT/data}"

[ -f "$BACKUP_FILE" ] || { echo "ERROR: Archivo no encontrado: $BACKUP_FILE" >&2; exit 1; }

if [ -f "$BACKUP_FILE.sha256" ]; then
  sha256sum -c "$BACKUP_FILE.sha256"
fi

if [ -d "$DATA_DIR" ]; then
  PRE="$PROJECT_ROOT/backups/pre_restore_$(date +%Y%m%d_%H%M%S)"
  mkdir -p "$PRE"
  cp -a "$DATA_DIR/." "$PRE/" || true
  echo "Copia preventiva creada en $PRE"
fi

mkdir -p "$DATA_DIR" "$PROJECT_ROOT/logs"
tar -xzf "$BACKUP_FILE" -C "$DATA_DIR"

MSG="[$(date '+%Y-%m-%d %H:%M:%S')] RESTORE OK <- $BACKUP_FILE"
echo "$MSG" | tee -a "$PROJECT_ROOT/logs/maintenance.log"
