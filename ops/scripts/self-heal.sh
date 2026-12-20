#!/usr/bin/env bash
set -Eeuo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "$SCRIPT_DIR/../.." && pwd)"
BASE_URL="${APP_BASE_URL:-http://127.0.0.1:8080}"
BASE_URL="${BASE_URL%/}"
STATE_DIR="${HEAL_STATE_DIR:-$REPO_ROOT/backups/heal}"
STATE_FILE="${STATE_DIR}/state.env"
LOCK_DIR="${STATE_DIR}/lock"
FAILURE_THRESHOLD="${HEAL_FAILURE_THRESHOLD:-2}"
COOLDOWN_SECONDS="${HEAL_COOLDOWN_SECONDS:-300}"
MAX_RESTARTS="${HEAL_MAX_RESTARTS:-3}"
WINDOW_SECONDS="${HEAL_WINDOW_SECONDS:-3600}"
WAIT_ATTEMPTS="${HEAL_WAIT_ATTEMPTS:-30}"
WAIT_INTERVAL_SECONDS="${HEAL_WAIT_INTERVAL_SECONDS:-2}"
COMMAND_TIMEOUT_SECONDS="${HEAL_COMMAND_TIMEOUT_SECONDS:-60}"
HTTP_TIMEOUT_SECONDS="${HTTP_TIMEOUT_SECONDS:-3}"
HEAL_ENABLE="${HEAL_ENABLE:-no}"
RESTART_COMMAND="${RESTART_COMMAND:-}"

mkdir -p "$STATE_DIR"
chmod 700 "$STATE_DIR" 2>/dev/null || true
if ! mkdir "$LOCK_DIR" 2>/dev/null; then
  echo "self_heal_action=locked"
  exit 0
fi
trap 'rm -f "$LOCK_DIR/pid" 2>/dev/null || true; rmdir "$LOCK_DIR" 2>/dev/null || true' EXIT INT TERM
printf '%s\n' "$$" > "$LOCK_DIR/pid"

numeric_value() {
  local raw="$1"
  local fallback="$2"
  if [[ "$raw" =~ ^[0-9]+$ ]]; then
    printf '%s\n' "$raw"
  else
    printf '%s\n' "$fallback"
  fi
}

state_value() {
  local key="$1"
  local fallback="$2"
  local raw=""
  if [[ -f "$STATE_FILE" ]]; then
    raw="$(sed -n "s/^${key}=//p" "$STATE_FILE" | tail -n 1)"
  fi
  numeric_value "$raw" "$fallback"
}

write_state() {
  local failures="$1"
  local last_restart="$2"
  local window_started="$3"
  local restart_count="$4"
  local tmp="${STATE_FILE}.tmp.$$"
  {
    printf 'CONSECUTIVE_FAILURES=%s\n' "$failures"
    printf 'LAST_RESTART_EPOCH=%s\n' "$last_restart"
    printf 'WINDOW_STARTED_EPOCH=%s\n' "$window_started"
    printf 'RESTART_COUNT=%s\n' "$restart_count"
  } > "$tmp"
  chmod 600 "$tmp" 2>/dev/null || true
  mv -f "$tmp" "$STATE_FILE"
}

is_healthy() {
  curl -fsS --max-time "$HTTP_TIMEOUT_SECONDS" "${BASE_URL}/healthz" >/dev/null 2>&1 || return 1
  curl -fsS --max-time "$HTTP_TIMEOUT_SECONDS" "${BASE_URL}/actuator/health" >/dev/null 2>&1 || return 1
  return 0
}

failures="$(state_value CONSECUTIVE_FAILURES 0)"
last_restart="$(state_value LAST_RESTART_EPOCH 0)"
window_started="$(state_value WINDOW_STARTED_EPOCH 0)"
restart_count="$(state_value RESTART_COUNT 0)"
now="$(date +%s)"

if is_healthy; then
  if (( failures > 0 )); then
    write_state 0 "$last_restart" "$window_started" "$restart_count"
    echo "self_heal_action=recovered"
    echo "self_heal_result=healthy"
  else
    echo "self_heal_action=noop"
    echo "self_heal_result=healthy"
  fi
  exit 0
fi

failures=$((failures + 1))
if (( failures < FAILURE_THRESHOLD )); then
  write_state "$failures" "$last_restart" "$window_started" "$restart_count"
  echo "self_heal_action=wait"
  echo "self_heal_result=unhealthy"
  echo "consecutive_failures=${failures}"
  echo "failure_threshold=${FAILURE_THRESHOLD}"
  exit 0
fi

if [[ "$HEAL_ENABLE" != "yes" ]]; then
  write_state "$failures" "$last_restart" "$window_started" "$restart_count"
  echo "self_heal_action=disabled"
  echo "self_heal_result=unhealthy"
  exit 2
fi

if (( window_started == 0 || now - window_started >= WINDOW_SECONDS )); then
  window_started="$now"
  restart_count=0
fi

if (( restart_count >= MAX_RESTARTS )); then
  write_state "$failures" "$last_restart" "$window_started" "$restart_count"
  echo "self_heal_action=escalate"
  echo "self_heal_result=restart_limit_reached"
  echo "restart_count=${restart_count}"
  echo "max_restarts=${MAX_RESTARTS}"
  exit 2
fi

if (( last_restart > 0 && now - last_restart < COOLDOWN_SECONDS )); then
  write_state "$failures" "$last_restart" "$window_started" "$restart_count"
  echo "self_heal_action=cooldown"
  echo "self_heal_result=unhealthy"
  echo "cooldown_remaining_seconds=$((COOLDOWN_SECONDS - (now - last_restart)))"
  exit 0
fi

if [[ -z "$RESTART_COMMAND" ]]; then
  write_state "$failures" "$last_restart" "$window_started" "$restart_count"
  echo "self_heal_action=config_error"
  echo "self_heal_result=missing_restart_command"
  exit 2
fi

echo "self_heal_action=restarting"
if command -v timeout >/dev/null 2>&1; then
  restart_status=0
  timeout "$COMMAND_TIMEOUT_SECONDS" bash -o pipefail -c "$RESTART_COMMAND" || restart_status=$?
else
  restart_status=0
  bash -o pipefail -c "$RESTART_COMMAND" || restart_status=$?
fi

last_restart="$now"
restart_count=$((restart_count + 1))
for ((attempt = 1; attempt <= WAIT_ATTEMPTS; attempt++)); do
  if is_healthy; then
    write_state 0 "$last_restart" "$window_started" "$restart_count"
    echo "self_heal_action=restarted"
    echo "self_heal_result=recovered"
    echo "restart_command_status=${restart_status}"
    echo "restart_count=${restart_count}"
    exit 0
  fi
  sleep "$WAIT_INTERVAL_SECONDS"
done

write_state "$failures" "$last_restart" "$window_started" "$restart_count"
echo "self_heal_action=restarted"
echo "self_heal_result=still_unhealthy"
echo "restart_command_status=${restart_status}"
echo "restart_count=${restart_count}"
exit 2