#!/usr/bin/env bash
set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
RETENTION_DAYS="${LOG_RETENTION_DAYS:-30}"
mkdir -p "$PROJECT_ROOT/logs"

COUNT="$(find "$PROJECT_ROOT/logs" -type f -name 'nexusdesk.*.log*' -mtime +"$RETENTION_DAYS" -print -delete | wc -l)"
MSG="[$(date '+%Y-%m-%d %H:%M:%S')] LIMPIEZA_LOGS OK -> eliminados=$COUNT (retencion=${RETENTION_DAYS}d)"
echo "$MSG" | tee -a "$PROJECT_ROOT/logs/maintenance.log"
