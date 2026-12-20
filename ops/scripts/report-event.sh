#!/usr/bin/env bash
set -Eeuo pipefail

event="${1:?event is required}"
status="${2:?status is required}"
message="${3:-}"
[[ "$event" =~ ^[a-z0-9._-]{1,32}$ ]] || { echo "Invalid event type" >&2; exit 2; }
[[ "$status" =~ ^(success|degraded|warning|failed)$ ]] || { echo "Invalid event status" >&2; exit 2; }

json_escape() {
  printf '%s' "$1" | tr '\r\n\t' '   ' | tr -d '\000-\010\013\014\016-\037' | sed 's/\\/\\\\/g; s/"/\\"/g'
}

source_name="$(hostname 2>/dev/null || printf 'unknown')"
escaped_source="$(json_escape "$source_name")"
escaped_message="$(json_escape "$message")"
payload="{\"eventType\":\"${event}\",\"status\":\"${status}\",\"source\":\"${escaped_source}\",\"details\":{\"message\":\"${escaped_message}\"}}"

if [[ "${EVENT_DRY_RUN:-0}" == "1" ]]; then
  printf '%s\n' "$payload"
  exit 0
fi
if [[ -z "${OPS_EVENT_URL:-}" || -z "${RELAY_ADMIN_API_KEY:-}" ]]; then
  echo "event_report=skipped event=${event} status=${status}"
  exit 0
fi

command -v curl >/dev/null 2>&1 || { echo "curl is required for event reporting" >&2; exit 1; }
curl -fsS --max-time "${OPS_EVENT_TIMEOUT_SECONDS:-10}" \
  -X POST -H 'Content-Type: application/json' \
  -H "Authorization: Bearer ${RELAY_ADMIN_API_KEY}" \
  --data "$payload" "$OPS_EVENT_URL" >/dev/null
echo "event_report=sent event=${event} status=${status}"