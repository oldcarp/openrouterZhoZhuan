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
IMAGE="${1:-${RELAY_IMAGE:-}}"

usage() {
  echo "Usage: RELAY_IMAGE=<image> $0 [image]" >&2
  echo "Optional: EXPECTED_VERSION=<version> EXPECTED_REVISION=<sha> PRE_DEPLOY_BACKUP_COMMAND=<command>" >&2
}
[[ -n "$IMAGE" ]] || { usage; exit 2; }

require_command docker
require_command curl
require_file "$COMPOSE_FILE"
require_file "$ENV_FILE"
validate_image_ref "$IMAGE"
acquire_release_lock
derive_health_urls

target_version="${EXPECTED_VERSION:-$(derive_image_version "$IMAGE")}"
validate_release_version "$target_version"
target_revision="${EXPECTED_REVISION:-unknown}"
old_image=""
if [[ -f "$CURRENT_STATE" ]]; then
  old_image="$(read_state_value "$CURRENT_STATE" RELEASE_IMAGE || true)"
fi

log_release "deploying image=$IMAGE version=$target_version"
run_pre_deploy_backup

if ! pull_release_image "$IMAGE"; then
  append_release_history deploy "$IMAGE" failed pull_failed
  die_release "image pull failed; current deployment was not changed"
fi
verify_image_labels "$IMAGE"

started=0
if ! start_release_image "$IMAGE"; then
  log_release "compose start failed"
else
  started=1
fi

if [[ "$started" == "1" ]] && wait_for_runtime; then
  backup_release_state "$CURRENT_STATE" "$PREVIOUS_STATE"
  write_release_state "$CURRENT_STATE" "$IMAGE" "$target_version" "$target_revision"
  append_release_history deploy "$IMAGE" success
  log_release "deployment succeeded: $IMAGE"
  echo "deployment=success"
  echo "image=$IMAGE"
  echo "version=$target_version"
  exit 0
fi

log_release "deployment verification failed for $IMAGE"
if [[ -n "$old_image" && "$old_image" != "$IMAGE" ]]; then
  log_release "attempting automatic rollback to $old_image"
  EXPECTED_VERSION=""
  EXPECTED_REVISION=""
  if pull_release_image "$old_image" && start_release_image "$old_image" && wait_for_runtime; then
    append_release_history deploy "$IMAGE" failed rollback_succeeded
    append_release_history rollback "$old_image" success automatic
    die_release "deployment failed and was rolled back to $old_image"
  fi
  append_release_history deploy "$IMAGE" failed rollback_failed
  die_release "deployment failed and automatic rollback to $old_image also failed"
fi

append_release_history deploy "$IMAGE" failed no_previous_release
die_release "deployment failed and no previous release is available for rollback"