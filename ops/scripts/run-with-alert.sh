#!/usr/bin/env bash
set -Eeuo pipefail

event="${1:?event is required}"
shift
if [[ "${1:-}" == "--" ]]; then
  shift
fi
[[ $# -gt 0 ]] || { echo "Usage: $0 <event> [--] <command...>" >&2; exit 2; }
script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"

started="$(date +%s)"
status=0
"$@" || status=$?
finished="$(date +%s)"
duration=$((finished - started))
command_name="$(basename "$1")"
event_status="success"
if (( status == 1 )); then
  event_status="degraded"
elif (( status > 1 )); then
  event_status="failed"
fi
detail="command=${command_name} exit_code=${status} duration_seconds=${duration}"

echo "ops_automation_event=${event}"
echo "ops_automation_status=${event_status}"
echo "${detail}"

if (( status != 0 )); then
  if ! bash "$script_dir/notify.sh" "$event" failed "$detail"; then
    echo "ops_automation_notification=failed" >&2
  fi
fi
if [[ -n "${OPS_EVENT_URL:-}" && -n "${RELAY_ADMIN_API_KEY:-}" ]]; then
  if ! bash "$script_dir/report-event.sh" "$event" "$event_status" "$detail"; then
    echo "ops_automation_event_report=failed" >&2
  fi
fi
exit "$status"