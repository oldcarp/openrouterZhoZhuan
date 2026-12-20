#!/usr/bin/env bash
set -Eeuo pipefail
umask 077

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
: "${PGDATABASE:?PGDATABASE is required}"
: "${PGUSER:?PGUSER is required}"

for command_name in pg_dump pg_restore psql createdb dropdb; do
  command -v "$command_name" >/dev/null 2>&1 || {
    echo "required command not found: $command_name" >&2
    exit 1
  }
done

source_database="$PGDATABASE"
check_row_counts="${DRILL_CHECK_ROW_COUNTS:-1}"
allow_empty="${DRILL_ALLOW_EMPTY_DB:-0}"
timestamp="$(date -u +%Y%m%d%H%M%S)"
safe_base="$(printf '%s' "$source_database" | tr -c 'A-Za-z0-9_' '_' | cut -c1-32)"
drill_database="${DRILL_DATABASE:-${safe_base}_drill_${timestamp}}"
if (( ${#drill_database} > 63 )); then
  echo "drill database name exceeds PostgreSQL 63 byte limit: $drill_database" >&2
  exit 1
fi

work_dir="$(mktemp -d "${TMPDIR:-/tmp}/relay-pg-drill.XXXXXX")"
created_drill=0

cleanup() {
  if [[ "$created_drill" == "1" ]]; then
    dropdb --if-exists "$drill_database" >/dev/null 2>&1 || true
  fi
  rm -rf -- "$work_dir"
}
trap cleanup EXIT INT TERM

row_counts() {
  local database="$1"
  local table_name escaped_table count
  psql --dbname="$database" --no-psqlrc -At -v ON_ERROR_STOP=1 \
    -c "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE' ORDER BY table_name" |
  while IFS= read -r table_name; do
    [[ -n "$table_name" ]] || continue
    escaped_table="${table_name//\"/\"\"}"
    count="$(psql --dbname="$database" --no-psqlrc -At -v ON_ERROR_STOP=1 \
      -c "SELECT count(*) FROM public.\"${escaped_table}\"")"
    printf '%s=%s\n' "$table_name" "$count"
  done
}

started_at="$(date +%s)"
echo "source_database=${source_database}"
echo "drill_database=${drill_database}"

BACKUP_DIR="${work_dir}/backups" RETENTION_DAYS=0 PGDATABASE="$source_database" \
  bash "$SCRIPT_DIR/backup-postgres.sh" > "${work_dir}/backup.out"
cat "${work_dir}/backup.out"
dump_file="$(sed -n 's/^backup=//p' "${work_dir}/backup.out" | tail -n 1)"
[[ -n "$dump_file" && -f "$dump_file" ]] || { echo "backup file was not produced" >&2; exit 1; }

createdb "$drill_database"
created_drill=1

PGDATABASE="$drill_database" CONFIRM_RESTORE=yes \
  bash "$SCRIPT_DIR/restore-postgres.sh" "$dump_file" --yes > "${work_dir}/restore.out"
cat "${work_dir}/restore.out"

row_counts "$source_database" > "${work_dir}/source.counts"
row_counts "$drill_database" > "${work_dir}/drill.counts"
table_count="$(wc -l < "${work_dir}/drill.counts" | tr -d ' ')"
if [[ "$table_count" == "0" && "$allow_empty" != "1" ]]; then
  echo "source database has no public tables; set DRILL_ALLOW_EMPTY_DB=1 to permit an empty drill" >&2
  exit 1
fi

if [[ "$check_row_counts" == "1" ]]; then
  if ! diff -u "${work_dir}/source.counts" "${work_dir}/drill.counts" > "${work_dir}/counts.diff"; then
    echo "restored row counts differ from source; run during a write pause or set DRILL_CHECK_ROW_COUNTS=0" >&2
    cat "${work_dir}/counts.diff" >&2
    exit 1
  fi
  row_check="passed"
else
  row_check="skipped"
fi

backup_bytes="$(wc -c < "$dump_file" | tr -d ' ')"
ended_at="$(date +%s)"
duration_seconds=$((ended_at - started_at))
echo "postgres_backup_drill=success"
echo "tables=${table_count}"
echo "row_check=${row_check}"
echo "backup_bytes=${backup_bytes}"
echo "duration_seconds=${duration_seconds}"