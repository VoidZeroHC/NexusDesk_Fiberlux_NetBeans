#!/usr/bin/env bash
set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DATA_DIR="${NEXUSDESK_DATA:-$PROJECT_ROOT/data}"
BACKUP_DIR="${BACKUP_DIR:-$PROJECT_ROOT/backups}"
RETENTION_DAYS="${RETENTION_DAYS:-7}"

mkdir -p "$BACKUP_DIR" "$PROJECT_ROOT/logs"
[ -d "$DATA_DIR" ] || { echo "ERROR: No existe directorio de datos $DATA_DIR" >&2; exit 1; }

TS="$(date +%Y%m%d_%H%M%S)"
STAGE="$BACKUP_DIR/stage_$TS"
ARCHIVE="$BACKUP_DIR/nexusdesk_backup_$TS.tar.gz"
mkdir -p "$STAGE"

cp -a "$DATA_DIR/." "$STAGE/"

if [ -n "${DB_URL:-}" ] && command -v mysqldump >/dev/null 2>&1; then
  DB_USER="${DB_USER:-app_fiberlux}"
  MYSQL_PWD="${DB_PASSWORD:-}" mysqldump -u "$DB_USER" --single-transaction --routines --triggers tickets_db > "$STAGE/tickets_db.sql"
fi

tar -czf "$ARCHIVE" -C "$STAGE" .
rm -rf "$STAGE"

sha256sum "$ARCHIVE" > "$ARCHIVE.sha256"

# Rotación automática
find "$BACKUP_DIR" -type f -name 'nexusdesk_backup_*.tar.gz*' -mtime +"$RETENTION_DAYS" -delete

MSG="[$(date '+%Y-%m-%d %H:%M:%S')] BACKUP OK -> $ARCHIVE"
echo "$MSG" | tee -a "$PROJECT_ROOT/logs/maintenance.log"
