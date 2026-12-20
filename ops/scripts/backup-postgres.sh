#!/usr/bin/env bash
set -euo pipefail
umask 077

: "${PGDATABASE:?PGDATABASE is required}"
: "${PGUSER:?PGUSER is required}"

BACKUP_DIR="${BACKUP_DIR:-./backups}"
RETENTION_DAYS="${RETENTION_DAYS:-14}"
MODEL_SNAPSHOT_FILE="${MODEL_SNAPSHOT_FILE:-}"

command -v pg_dump >/dev/null 2>&1 || { echo "pg_dump is required" >&2; exit 1; }
command -v pg_restore >/dev/null 2>&1 || { echo "pg_restore is required" >&2; exit 1; }

mkdir -p "$BACKUP_DIR"
chmod 700 "$BACKUP_DIR"
timestamp="$(date -u +%Y%m%dT%H%M%SZ)"
dump_file="${BACKUP_DIR}/relay-${PGDATABASE}-${timestamp}.dump"
snapshot_file="${dump_file}.model-snapshot.json"

pg_dump --format=custom --no-owner --no-acl --file="$dump_file" "$PGDATABASE"
pg_restore --list "$dump_file" >/dev/null

if [[ -n "$MODEL_SNAPSHOT_FILE" && -f "$MODEL_SNAPSHOT_FILE" ]]; then
  cp -p "$MODEL_SNAPSHOT_FILE" "$snapshot_file"
fi

if command -v sha256sum >/dev/null 2>&1; then
  (cd "$BACKUP_DIR" && sha256sum "$(basename "$dump_file")" > "$(basename "$dump_file").sha256")
fi

if [[ "$RETENTION_DAYS" =~ ^[0-9]+$ ]] && (( RETENTION_DAYS > 0 )); then
  find "$BACKUP_DIR" -maxdepth 1 -type f -name 'relay-*.dump*' -mtime +"$RETENTION_DAYS" -delete
fi

echo "backup=${dump_file}"
echo "checksum=${dump_file}.sha256"