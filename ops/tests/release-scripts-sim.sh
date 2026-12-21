#!/usr/bin/env bash
set -Eeuo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "$SCRIPT_DIR/../.." && pwd)"
work="$(mktemp -d "${TMPDIR:-/tmp}/relay-release-sim.XXXXXX")"
case "$work" in
  "${TMPDIR:-/tmp}"/relay-release-sim.*) ;;
  *) echo "Unexpected temp directory: $work" >&2; exit 1 ;;
esac
cleanup() { rm -rf -- "$work"; }
trap cleanup EXIT

mkdir -p "$work/bin" "$work/state"
cat > "$work/bin/docker" <<'FAKE'
#!/usr/bin/env bash
set -Eeuo pipefail
state="${FAKE_STATE_FILE:?}"
if [[ "${1:-}" == "image" && "${2:-}" == "inspect" ]]; then
  image="${@: -1}"
  if [[ "$*" == *"org.opencontainers.image.version"* ]]; then
    ref="${image%%@*}"
    printf '%s\n' "${ref##*:}"
  else
    printf 'abc123\n'
  fi
  exit 0
fi
if [[ "${1:-}" == "compose" ]]; then
  action=""
  for arg in "$@"; do
    case "$arg" in pull|up) action="$arg" ;; esac
  done
  if [[ "$action" == "up" ]]; then
    printf '%s\n' "${RELAY_IMAGE:-}" > "$state"
  fi
  exit 0
fi
exit 1
FAKE
cat > "$work/bin/curl" <<'FAKE'
#!/usr/bin/env bash
set -Eeuo pipefail
url="${@: -1}"
image="$(cat "${FAKE_STATE_FILE:?}")"
if [[ "$url" == *"/actuator/info" ]]; then
  ref="${image%%@*}"
  version="${ref##*:}"
  printf '{"build": {"artifact": "openrouter-relay", "version": "%s"}}\n' "$version"
  exit 0
fi
if [[ "$url" == *"/healthz" || "$url" == *"/actuator/health" || "$url" == *"/actuator/prometheus" ]]; then
  if [[ -n "${FAIL_IMAGE:-}" && "$image" == "$FAIL_IMAGE" ]]; then
    exit 22
  fi
  exit 0
fi
exit 1
FAKE
chmod +x "$work/bin/docker" "$work/bin/curl"
printf 'name: fake\nservices: {}\n' > "$work/compose.yml"
printf 'RELAY_PORT=18080\n' > "$work/.env"

export PATH="$work/bin:$PATH"
export FAKE_STATE_FILE="$work/state/current-image"
export COMPOSE_FILE="$work/compose.yml"
export ENV_FILE="$work/.env"
export RELEASE_STATE_DIR="$work/state"
export HEALTH_ATTEMPTS=1
export HEALTH_INTERVAL_SECONDS=0
export SKIP_PULL=0

RELAY_IMAGE="registry.example/relay:1.0.0" EXPECTED_VERSION="1.0.0" \
  bash "$REPO_ROOT/ops/scripts/deploy-release.sh" >/dev/null
[[ "$(sed -n 's/^RELEASE_IMAGE=//p' "$work/state/current.env")" == "registry.example/relay:1.0.0" ]]

RELAY_IMAGE="registry.example/relay:2.0.0" EXPECTED_VERSION="2.0.0" \
  bash "$REPO_ROOT/ops/scripts/deploy-release.sh" >/dev/null
[[ "$(sed -n 's/^RELEASE_IMAGE=//p' "$work/state/current.env")" == "registry.example/relay:2.0.0" ]]
[[ "$(sed -n 's/^RELEASE_IMAGE=//p' "$work/state/previous.env")" == "registry.example/relay:1.0.0" ]]

if FAIL_IMAGE="registry.example/relay:3.0.0" RELAY_IMAGE="registry.example/relay:3.0.0" EXPECTED_VERSION="3.0.0" \
    bash "$REPO_ROOT/ops/scripts/deploy-release.sh" >"$work/failed.out" 2>"$work/failed.err"; then
  echo "Expected failed deployment" >&2
  exit 1
fi
grep -q "rolled back to registry.example/relay:2.0.0" "$work/failed.err"
[[ "$(cat "$FAKE_STATE_FILE")" == "registry.example/relay:2.0.0" ]]
[[ "$(sed -n 's/^RELEASE_IMAGE=//p' "$work/state/current.env")" == "registry.example/relay:2.0.0" ]]
grep -q "action=rollback image=registry.example/relay:2.0.0 result=success note=automatic" "$work/state/history.log"

bash "$REPO_ROOT/ops/scripts/rollback-release.sh" --yes >/dev/null
[[ "$(sed -n 's/^RELEASE_IMAGE=//p' "$work/state/current.env")" == "registry.example/relay:1.0.0" ]]
[[ "$(sed -n 's/^RELEASE_IMAGE=//p' "$work/state/previous.env")" == "registry.example/relay:2.0.0" ]]

bash "$REPO_ROOT/ops/scripts/rollback-release.sh" --image "registry.example/relay:2.5.0" --yes >/dev/null
[[ "$(sed -n 's/^RELEASE_IMAGE=//p' "$work/state/current.env")" == "registry.example/relay:2.5.0" ]]
[[ "$(cat "$FAKE_STATE_FILE")" == "registry.example/relay:2.5.0" ]]

set +e
bash "$REPO_ROOT/ops/scripts/rollback-release.sh" >/dev/null 2>"$work/confirm.err"
code=$?
set -e
[[ "$code" == "2" ]]
grep -q "requires --yes" "$work/confirm.err"

if RELAY_IMAGE="registry.example/relay:1.0.0-SNAPSHOT" EXPECTED_VERSION="1.0.0-SNAPSHOT" \
    bash "$REPO_ROOT/ops/scripts/deploy-release.sh" >"$work/snapshot.out" 2>"$work/snapshot.err"; then
  echo "Expected SNAPSHOT deployment rejection" >&2
  exit 1
fi
grep -q "refusing to deploy SNAPSHOT version" "$work/snapshot.err"

echo "RELEASE_SCRIPT_SIM_OK"
