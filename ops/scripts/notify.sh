#!/usr/bin/env bash
set -Eeuo pipefail

event="${1:?event is required}"
status="${2:?status is required}"
message="${3:-}"
[[ "$event" =~ ^[A-Za-z0-9._-]+$ ]] || { echo "Invalid event name" >&2; exit 2; }
[[ "$status" =~ ^[A-Za-z0-9._-]+$ ]] || { echo "Invalid status" >&2; exit 2; }

json_escape() {
  printf '%s' "$1" | tr '\r\n\t' '   ' | tr -d '\000-\010\013\014\016-\037' | sed 's/\\/\\\\/g; s/"/\\"/g'
}

timestamp="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
host="$(hostname 2>/dev/null || printf 'unknown')"
escaped_host="$(json_escape "$host")"
escaped_event="$(json_escape "$event")"
escaped_status="$(json_escape "$status")"
escaped_message="$(json_escape "$message")"
summary="[openrouter-relay] host=${host} event=${event} status=${status}${message:+ message=${message}}"
escaped_summary="$(json_escape "$summary")"
payload="{\"source\":\"openrouter-relay\",\"timestamp\":\"${timestamp}\",\"host\":\"${escaped_host}\",\"event\":\"${escaped_event}\",\"status\":\"${escaped_status}\",\"message\":\"${escaped_message}\",\"text\":\"${escaped_summary}\",\"content\":\"${escaped_summary}\"}"

if [[ "${NOTIFY_DRY_RUN:-0}" == "1" ]]; then
  printf '%s\n' "$payload"
  exit 0
fi

if [[ -z "${ALERT_WEBHOOK_URL:-}" ]]; then
  echo "notification_skipped=no_webhook event=${event} status=${status}"
  exit 0
fi

command -v curl >/dev/null 2>&1 || { echo "curl is required for alert webhook" >&2; exit 1; }
curl_args=(-fsS --max-time "${ALERT_WEBHOOK_TIMEOUT_SECONDS:-10}" -X POST -H 'Content-Type: application/json' --data "$payload")
if [[ -n "${ALERT_WEBHOOK_TOKEN:-}" ]]; then
  curl_args+=(-H "Authorization: Bearer ${ALERT_WEBHOOK_TOKEN}")
fi
curl "${curl_args[@]}" "$ALERT_WEBHOOK_URL" >/dev/null
echo "notification_sent=yes event=${event} status=${status}"