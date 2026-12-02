#!/usr/bin/env bash
set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
URL="${HEALTH_URL:-http://127.0.0.1:8090/api/health}"
LOG_FILE="$PROJECT_ROOT/logs/maintenance.log"
mkdir -p "$PROJECT_ROOT/logs"

if RESP="$(curl -fsS --max-time 5 "$URL")"; then
  echo "[$(date '+%Y-%m-%d %H:%M:%S')] HEALTHCHECK OK -> $RESP" | tee -a "$LOG_FILE"
  exit 0
else
  echo "[$(date '+%Y-%m-%d %H:%M:%S')] HEALTHCHECK ERROR -> No responde $URL" | tee -a "$LOG_FILE" >&2
  exit 1
fi
