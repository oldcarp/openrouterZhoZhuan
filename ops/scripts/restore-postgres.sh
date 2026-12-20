#!/usr/bin/env bash
set -euo pipefail
umask 077

usage() {
  echo "Usage: PGDATABASE=<db> PGUSER=<user> $0 <backup.dump> [--yes]" >&2
  echo "Set CONFIRM_RESTORE=yes or pass --yes after stopping all relay instances." >&2
}

archive="${1:-}"
confirmation="${2:-}"
if [[ -z "$archive" ]]; then
  usage
  exit 2
fi
if [[ ! -f "$archive" ]]; then
  echo "Backup file not found: $archive" >&2
  exit 1
fi
if [[ "${CONFIRM_RESTORE:-}" != "yes" && "$confirmation" != "--yes" ]]; then
  echo "Refusing to restore without explicit confirmation." >&2
  usage
  exit 1
fi

: "${PGDATABASE:?PGDATABASE is required}"
: "${PGUSER:?PGUSER is required}"
command -v pg_restore >/dev/null 2>&1 || { echo "pg_restore is required" >&2; exit 1; }
command -v psql >/dev/null 2>&1 || { echo "psql is required" >&2; exit 1; }

if [[ -f "${archive}.sha256" ]] && command -v sha256sum >/dev/null 2>&1; then
  (cd "$(dirname "$archive")" && sha256sum -c "$(basename "${archive}.sha256")")
fi
pg_restore --list "$archive" >/dev/null

pg_restore --clean --if-exists --no-owner --no-acl --single-transaction \
  --dbname="$PGDATABASE" "$archive"
psql --dbname="$PGDATABASE" -v ON_ERROR_STOP=1 -c 'select 1' >/dev/null

model_snapshot_backup="${archive}.model-snapshot.json"
model_snapshot_target="${MODEL_SNAPSHOT_TARGET:-}"
if [[ -n "$model_snapshot_target" && -f "$model_snapshot_backup" ]]; then
  mkdir -p "$(dirname "$model_snapshot_target")"
  cp -p "$model_snapshot_backup" "$model_snapshot_target"
  echo "model_snapshot=${model_snapshot_target}"
fi

echo "restored=${PGDATABASE}"