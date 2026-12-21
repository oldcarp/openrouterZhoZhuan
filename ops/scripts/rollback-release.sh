#!/usr/bin/env bash
set -Eeuo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "$SCRIPT_DIR/../.." && pwd)"
# shellcheck source=ops/scripts/release-common.sh
source "$SCRIPT_DIR/release-common.sh"

COMPOSE_FILE="${COMPOSE_FILE:-$REPO_ROOT/ops/docker/docker-compose.yml}"
ENV_FILE="${ENV_FILE:-$REPO_ROOT/ops/docker/.env}"
RELEASE_STATE_DIR="${RELEASE_STATE_DIR:-$REPO_ROOT/backups/releases}"
COMPOSE_SERVICE="${COMPOSE_SERVICE:-relay}"
CURRENT_STATE="${RELEASE_STATE_DIR}/current.env"
PREVIOUS_STATE="${RELEASE_STATE_DIR}/previous.env"

usage() {
  echo "Usage: $0 [--image <image>] --yes" >&2
  echo "Without --image, rolls back to the previous successful release state." >&2
  echo "Set ROLLBACK_CONFIRM=yes instead of --yes for non-interactive use." >&2
}

target_image=""
confirmed="${ROLLBACK_CONFIRM:-}"
while [[ $# -gt 0 ]]; do
  case "$1" in
    --image)
      [[ $# -ge 2 ]] || { usage; exit 2; }
      target_image="$2"
      shift 2
      ;;
    --yes)
      confirmed="yes"
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      usage
      exit 2
      ;;
  esac
done
[[ "$confirmed" == "yes" ]] || { echo "Rollback requires --yes or ROLLBACK_CONFIRM=yes." >&2; exit 2; }

require_command docker
require_command curl
require_file "$COMPOSE_FILE"
require_file "$ENV_FILE"
[[ -f "$CURRENT_STATE" ]] || die_release "current release state not found: $CURRENT_STATE"

current_image="$(read_state_value "$CURRENT_STATE" RELEASE_IMAGE || true)"
validate_image_ref "$current_image"
target_source="explicit"
if [[ -z "$target_image" ]]; then
  [[ -f "$PREVIOUS_STATE" ]] || die_release "previous release state not found: $PREVIOUS_STATE"
  target_image="$(read_state_value "$PREVIOUS_STATE" RELEASE_IMAGE || true)"
  target_source="previous"
fi
validate_image_ref "$target_image"
[[ "$target_image" != "$current_image" ]] || die_release "target image is already the current release"

acquire_release_lock
derive_health_urls
if [[ -z "${EXPECTED_VERSION:-}" && "$target_source" == "previous" ]]; then
  previous_version="$(read_state_value "$PREVIOUS_STATE" RELEASE_VERSION || true)"
  if [[ -n "$previous_version" && "$previous_version" != "unknown" ]]; then
    EXPECTED_VERSION="$previous_version"
  fi
fi
target_version="${EXPECTED_VERSION:-$(derive_image_version "$target_image")}"
validate_release_version "$target_version"
if [[ -z "${EXPECTED_VERSION:-}" && "$target_version" != "unknown" ]]; then
  EXPECTED_VERSION="$target_version"
fi
if [[ -n "${EXPECTED_REVISION:-}" ]]; then
  target_revision="$EXPECTED_REVISION"
elif [[ "$target_source" == "previous" ]]; then
  target_revision="$(read_state_value "$PREVIOUS_STATE" RELEASE_REVISION 2>/dev/null || printf 'unknown')"
else
  target_revision="unknown"
fi

log_release "rolling back current=$current_image target=$target_image source=$target_source"
run_pre_deploy_backup

if ! pull_release_image "$target_image"; then
  append_release_history rollback "$target_image" failed pull_failed
  die_release "rollback image pull failed; current release was not changed"
fi
verify_image_labels "$target_image"

if ! start_release_image "$target_image" || ! wait_for_runtime; then
  append_release_history rollback "$target_image" failed health_check_failed
  die_release "rollback target failed health verification; release state was not changed"
fi

backup_release_state "$CURRENT_STATE" "$PREVIOUS_STATE"
write_release_state "$CURRENT_STATE" "$target_image" "$target_version" "$target_revision"
append_release_history rollback "$target_image" success "$target_source"
log_release "rollback succeeded: $target_image"
echo "rollback=success"
echo "image=$target_image"
echo "version=$target_version"
echo "source=$target_source"