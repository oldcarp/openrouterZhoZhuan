#!/usr/bin/env bash
set -Eeuo pipefail

BASE_URL="${APP_BASE_URL:-http://127.0.0.1:8080}"
BASE_URL="${BASE_URL%/}"
HTTP_TIMEOUT_SECONDS="${HTTP_TIMEOUT_SECONDS:-5}"
EXPECTED_VERSION="${EXPECTED_VERSION:-}"
DISK_PATH="${DISK_PATH:-}"
DISK_WARN_PERCENT="${DISK_WARN_PERCENT:-85}"
DISK_FAIL_PERCENT="${DISK_FAIL_PERCENT:-90}"
INSPECT_COMPOSE="${INSPECT_COMPOSE:-0}"
COMPOSE_SERVICE="${COMPOSE_SERVICE:-relay}"

PASSED=0
WARNED=0
FAILED=0
work_dir="$(mktemp -d "${TMPDIR:-/tmp}/relay-inspect.XXXXXX")"
case "$work_dir" in
  "${TMPDIR:-/tmp}"/relay-inspect.*) ;;
  *) echo "Unexpected temp directory: $work_dir" >&2; exit 2 ;;
esac
cleanup() { rm -rf -- "$work_dir"; }
trap cleanup EXIT INT TERM

pass_check() {
  PASSED=$((PASSED + 1))
  printf 'check.%s=ok%s\n' "$1" "${2:+ detail=$2}"
}

warn_check() {
  WARNED=$((WARNED + 1))
  printf 'check.%s=warning%s\n' "$1" "${2:+ detail=$2}"
}

fail_check() {
  FAILED=$((FAILED + 1))
  printf 'check.%s=failed%s\n' "$1" "${2:+ detail=$2}"
}

check_json_endpoint() {
  local name="$1"
  local path="$2"
  local expected="${3:-}"
  local body_file="${work_dir}/${name}.json"
  if ! curl -fsS --max-time "$HTTP_TIMEOUT_SECONDS" "${BASE_URL}${path}" > "$body_file" 2>/dev/null; then
    fail_check "$name" "request_failed"
    return
  fi
  local compact
  compact="$(tr -d '[:space:]' < "$body_file")"
  if [[ -n "$expected" ]] && ! printf '%s' "$compact" | grep -Fq "$expected"; then
    fail_check "$name" "expected_substring_missing"
    return
  fi
  pass_check "$name"
}

check_metrics() {
  local body_file="${work_dir}/prometheus.txt"
  if ! curl -fsS --max-time "$HTTP_TIMEOUT_SECONDS" "${BASE_URL}/actuator/prometheus" > "$body_file" 2>/dev/null; then
    fail_check "prometheus" "request_failed"
    fail_check "alert_metric" "prometheus_unavailable"
    return
  fi
  local missing=""
  for metric in relay_upstream_queue_active relay_alert_active; do
    if ! grep -q "^${metric}" "$body_file"; then
      missing="${missing:+${missing},}${metric}"
    fi
  done
  if [[ -n "$missing" ]]; then
    fail_check "prometheus" "missing_metrics=${missing}"
  else
    pass_check "prometheus" "required_metrics_present"
  fi

  local active_alerts
  active_alerts="$(awk '/^relay_alert_active\{/ { if (($NF + 0) > 0) count++ } END { print count + 0 }' "$body_file")"
  if [[ "$active_alerts" != "0" ]]; then
    fail_check "alert_metric" "active_metrics=${active_alerts}"
  else
    pass_check "alert_metric"
  fi
}

check_admin_alerts() {
  [[ -n "${RELAY_ADMIN_API_KEY:-}" ]] || { pass_check "admin_alerts" "skipped_no_admin_key"; return; }
  local body_file="${work_dir}/admin-alerts.json"
  local code
  code="$(curl -sS --max-time "$HTTP_TIMEOUT_SECONDS" -o "$body_file" -w '%{http_code}' \
    -H "Authorization: Bearer ${RELAY_ADMIN_API_KEY}" \
    "${BASE_URL}/v1/admin/alerts" 2>/dev/null || printf '000')"
  if [[ "$code" != "200" ]]; then
    fail_check "admin_alerts" "http_status=${code}"
    return
  fi
  local compact count
  compact="$(tr -d '[:space:]' < "$body_file")"
  count="$(printf '%s' "$compact" | grep -o '"active":true' | wc -l | tr -d ' ' || true)"
  if [[ "$count" != "0" ]]; then
    fail_check "admin_alerts" "active_alerts=${count}"
  else
    pass_check "admin_alerts"
  fi
}

check_disk() {
  [[ -n "$DISK_PATH" ]] || return 0
  if [[ ! -e "$DISK_PATH" ]]; then
    fail_check "disk" "path_missing"
    return
  fi
  local usage
  usage="$(df -P "$DISK_PATH" | awk 'NR == 2 { gsub("%", "", $5); print $5 }')"
  if [[ ! "$usage" =~ ^[0-9]+$ ]]; then
    fail_check "disk" "usage_unavailable"
  elif (( usage >= DISK_FAIL_PERCENT )); then
    fail_check "disk" "usage_percent=${usage}"
  elif (( usage >= DISK_WARN_PERCENT )); then
    warn_check "disk" "usage_percent=${usage}"
  else
    pass_check "disk" "usage_percent=${usage}"
  fi
}

check_compose() {
  [[ "$INSPECT_COMPOSE" == "1" ]] || return 0
  if ! command -v docker >/dev/null 2>&1; then
    fail_check "compose" "docker_unavailable"
    return
  fi
  if [[ -z "${COMPOSE_FILE:-}" || ! -f "${COMPOSE_FILE}" ]]; then
    fail_check "compose" "compose_file_missing"
    return
  fi
  local env_args=()
  if [[ -n "${ENV_FILE:-}" && -f "${ENV_FILE}" ]]; then
    env_args=(--env-file "$ENV_FILE")
  fi
  local services
  if ! services="$(docker compose -f "$COMPOSE_FILE" "${env_args[@]}" ps --status running --services 2>/dev/null)"; then
    fail_check "compose" "compose_ps_failed"
    return
  fi
  if printf '%s\n' "$services" | grep -Fxq "$COMPOSE_SERVICE"; then
    pass_check "compose" "service_running=${COMPOSE_SERVICE}"
  else
    fail_check "compose" "service_not_running=${COMPOSE_SERVICE}"
  fi
}

echo "inspection_base_url=${BASE_URL}"
if [[ -n "$EXPECTED_VERSION" ]]; then
  echo "expected_version=${EXPECTED_VERSION}"
fi
check_json_endpoint "healthz" "/healthz" '"status":"UP"'
check_json_endpoint "actuator_health" "/actuator/health" '"status":"UP"'
if [[ -n "$EXPECTED_VERSION" ]]; then
  check_json_endpoint "actuator_info" "/actuator/info" "\"version\":\"${EXPECTED_VERSION}\""
else
  check_json_endpoint "actuator_info" "/actuator/info"
fi
check_metrics
check_admin_alerts
check_disk
check_compose

if (( FAILED > 0 )); then
  status="failed"
  exit_code=2
elif (( WARNED > 0 )); then
  status="degraded"
  exit_code=1
else
  status="healthy"
  exit_code=0
fi
echo "inspection_status=${status}"
echo "checks_passed=${PASSED}"
echo "checks_warned=${WARNED}"
echo "checks_failed=${FAILED}"
exit "$exit_code"