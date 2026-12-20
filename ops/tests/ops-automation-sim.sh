#!/usr/bin/env bash
set -Eeuo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "$SCRIPT_DIR/../.." && pwd)"
work="$(mktemp -d "${TMPDIR:-/tmp}/relay-ops-sim.XXXXXX")"
case "$work" in
  "${TMPDIR:-/tmp}"/relay-ops-sim.*) ;;
  *) echo "Unexpected temp directory: $work" >&2; exit 1 ;;
esac
cleanup() { rm -rf -- "$work"; }
trap cleanup EXIT

mkdir -p "$work/bin"
cat > "$work/bin/curl" <<'FAKE'
#!/usr/bin/env bash
set -Eeuo pipefail
mode="${FAKE_CURL_MODE:-inspect}"
url="${@: -1}"
out_file=""
write_out=""
previous=""
for arg in "$@"; do
  if [[ "$previous" == "-o" ]]; then out_file="$arg"; fi
  if [[ "$previous" == "-w" ]]; then write_out="$arg"; fi
  previous="$arg"
done
emit() {
  if [[ -n "$out_file" ]]; then
    printf '%s' "$1" > "$out_file"
    if [[ "$write_out" == *"%{http_code}"* ]]; then printf '200'; fi
  else
    printf '%s\n' "$1"
  fi
}
if [[ "$mode" == "health" ]]; then
  [[ "$(cat "${FAKE_HEALTH_FILE:?}")" == "healthy" ]] && exit 0
  exit 22
fi
case "$url" in
  */healthz|*/actuator/health) emit '{"status": "UP"}' ;;
  */actuator/info) emit '{"build": {"artifact": "openrouter-relay", "version": "1.2.3"}}' ;;
  */actuator/prometheus)
    alert_value="${FAKE_ALERT_METRIC:-0}"
    emit "relay_upstream_queue_active 0
relay_alert_active{alert=\"entry_rate_limit_rate\"} ${alert_value}
"
    ;;
  */v1/admin/alerts)
    if [[ "${FAKE_ADMIN_ACTIVE:-0}" == "1" ]]; then
      emit '{"alerts": [{"name": "entry_rate_limit_rate", "active": true}]}'
    else
      emit '{"alerts": [{"name": "entry_rate_limit_rate", "active": false}]}'
    fi
    ;;
  *) exit 22 ;;
esac
FAKE
chmod +x "$work/bin/curl"
export PATH="$work/bin:$PATH"
export APP_BASE_URL="http://127.0.0.1:18080"
export EXPECTED_VERSION="1.2.3"
export RELAY_ADMIN_API_KEY="test-admin-key"
export FAKE_CURL_MODE="inspect"

inspect_output="$(bash "$REPO_ROOT/ops/scripts/inspect-production.sh")"
grep -q '^inspection_status=healthy$' <<<"$inspect_output"
grep -q '^checks_failed=0$' <<<"$inspect_output"
grep -q '^check.admin_alerts=ok$' <<<"$inspect_output"

set +e
FAKE_ADMIN_ACTIVE=1 bash "$REPO_ROOT/ops/scripts/inspect-production.sh" > "$work/inspect-failed.out"
inspect_failed_code=$?
set -e
[[ "$inspect_failed_code" == "2" ]]
grep -q '^inspection_status=failed$' "$work/inspect-failed.out"
grep -q '^check.admin_alerts=failed detail=active_alerts=1$' "$work/inspect-failed.out"

export FAKE_CURL_MODE="health"
export FAKE_HEALTH_FILE="$work/health"
printf 'unhealthy\n' > "$FAKE_HEALTH_FILE"
export HEAL_STATE_DIR="$work/heal"
export HEAL_FAILURE_THRESHOLD=2
export HEAL_COOLDOWN_SECONDS=300
export HEAL_MAX_RESTARTS=3
export HEAL_WINDOW_SECONDS=3600
export HEAL_WAIT_ATTEMPTS=1
export HEAL_WAIT_INTERVAL_SECONDS=0
export HEAL_ENABLE=yes
export RESTART_COMMAND="printf 'healthy\\n' > '$work/health'"

wait_output="$(bash "$REPO_ROOT/ops/scripts/self-heal.sh")"
grep -q '^self_heal_action=wait$' <<<"$wait_output"
grep -q '^consecutive_failures=1$' <<<"$wait_output"

restart_output="$(bash "$REPO_ROOT/ops/scripts/self-heal.sh")"
grep -q '^self_heal_action=restarted$' <<<"$restart_output"
grep -q '^self_heal_result=recovered$' <<<"$restart_output"
grep -q '^RESTART_COUNT=1$' "$HEAL_STATE_DIR/state.env"

printf 'unhealthy\n' > "$FAKE_HEALTH_FILE"
now="$(date +%s)"
cat > "$HEAL_STATE_DIR/state.env" <<STATE
CONSECUTIVE_FAILURES=1
LAST_RESTART_EPOCH=${now}
WINDOW_STARTED_EPOCH=${now}
RESTART_COUNT=1
STATE
cooldown_output="$(bash "$REPO_ROOT/ops/scripts/self-heal.sh")"
grep -q '^self_heal_action=cooldown$' <<<"$cooldown_output"

cat > "$HEAL_STATE_DIR/state.env" <<STATE
CONSECUTIVE_FAILURES=1
LAST_RESTART_EPOCH=0
WINDOW_STARTED_EPOCH=${now}
RESTART_COUNT=3
STATE
set +e
bash "$REPO_ROOT/ops/scripts/self-heal.sh" > "$work/escalate.out"
escalate_code=$?
set -e
[[ "$escalate_code" == "2" ]]
grep -q '^self_heal_action=escalate$' "$work/escalate.out"

cat > "$HEAL_STATE_DIR/state.env" <<STATE
CONSECUTIVE_FAILURES=1
LAST_RESTART_EPOCH=0
WINDOW_STARTED_EPOCH=0
RESTART_COUNT=0
STATE
set +e
HEAL_ENABLE=no bash "$REPO_ROOT/ops/scripts/self-heal.sh" > "$work/disabled.out"
disabled_code=$?
set -e
[[ "$disabled_code" == "2" ]]
grep -q '^self_heal_action=disabled$' "$work/disabled.out"

payload="$(NOTIFY_DRY_RUN=1 bash "$REPO_ROOT/ops/scripts/notify.sh" backup-drill failed 'quote " slash \\ line')"
grep -Fq '"event":"backup-drill"' <<<"$payload"
grep -Fq '"status":"failed"' <<<"$payload"
grep -Fq 'quote \" slash \\\\ line' <<<"$payload"

set +e
wrapper_output="$(NOTIFY_DRY_RUN=1 bash "$REPO_ROOT/ops/scripts/run-with-alert.sh" test-event -- bash -c 'exit 7')"
wrapper_code=$?
set -e
[[ "$wrapper_code" == "7" ]]
grep -q '^ops_automation_status=failed$' <<<"$wrapper_output"
grep -Fq '"event":"test-event"' <<<"$wrapper_output"
grep -Fq '"status":"failed"' <<<"$wrapper_output"

event_payload="$(EVENT_DRY_RUN=1 bash "$REPO_ROOT/ops/scripts/report-event.sh" backup-drill failed 'event "quote" line')"
grep -Fq '"eventType":"backup-drill"' <<<"$event_payload"
grep -Fq '"status":"failed"' <<<"$event_payload"
grep -Fq 'event \"quote\" line' <<<"$event_payload"

printf 'healthy\n' > "$FAKE_HEALTH_FILE"
event_wrapper_output="$(OPS_EVENT_URL="http://127.0.0.1:18080/v1/admin/operations/events" RELAY_ADMIN_API_KEY="test-admin-key" bash "$REPO_ROOT/ops/scripts/run-with-alert.sh" backup-drill -- true)"
grep -q '^event_report=sent' <<<"$event_wrapper_output"
echo "OPS_AUTOMATION_SIM_OK"