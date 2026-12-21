#!/usr/bin/env bash

log_release() {
  printf '[release] %s\n' "$*" >&2
}

die_release() {
  printf '[release] ERROR: %s\n' "$*" >&2
  exit 1
}

require_command() {
  command -v "$1" >/dev/null 2>&1 || die_release "required command not found: $1"
}

require_file() {
  [[ -f "$1" ]] || die_release "required file not found: $1"
}

validate_image_ref() {
  local image="${1:-}"
  [[ -n "$image" ]] || die_release "image reference is required"
  [[ "$image" =~ ^[A-Za-z0-9][A-Za-z0-9._/:@-]*$ ]] || die_release "invalid image reference: $image"
}

validate_safe_value() {
  local label="$1"
  local value="${2:-}"
  [[ "$value" =~ ^[A-Za-z0-9._:/@+-]*$ ]] || die_release "invalid ${label}: $value"
}

validate_release_version() {
  local version="${1:-}"
  [[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+([.-][0-9A-Za-z.-]+)?$ ]] \
    || die_release "release version must be semantic: ${version:-<missing>}"
  [[ "${version^^}" != *-SNAPSHOT ]] \
    || die_release "refusing to deploy SNAPSHOT version: $version"
}

derive_image_version() {
  local image="${1%%@*}"
  local leaf="${image##*/}"
  if [[ "$leaf" == *:* ]]; then
    printf '%s\n' "${leaf##*:}"
  else
    printf '%s\n' "unknown"
  fi
}

acquire_release_lock() {
  mkdir -p "$RELEASE_STATE_DIR"
  chmod 700 "$RELEASE_STATE_DIR" 2>/dev/null || true
  LOCK_DIR="${RELEASE_STATE_DIR}/lock"
  if ! mkdir "$LOCK_DIR" 2>/dev/null; then
    local owner=""
    [[ -f "$LOCK_DIR/pid" ]] && owner="$(cat "$LOCK_DIR/pid" 2>/dev/null || true)"
    die_release "release lock exists at $LOCK_DIR${owner:+ (pid $owner)}; confirm no deployment is running and remove stale lock manually"
  fi
  printf '%s\n' "$$" > "$LOCK_DIR/pid"
  RELEASE_LOCK_ACQUIRED=1
  trap release_cleanup EXIT INT TERM
}

release_cleanup() {
  if [[ "${RELEASE_LOCK_ACQUIRED:-0}" == "1" && -n "${LOCK_DIR:-}" ]]; then
    rm -f "$LOCK_DIR/pid" 2>/dev/null || true
    rmdir "$LOCK_DIR" 2>/dev/null || true
  fi
}

write_release_state() {
  local file="$1"
  local image="$2"
  local version="$3"
  local revision="$4"
  local deployed_at
  deployed_at="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  validate_image_ref "$image"
  validate_safe_value "version" "$version"
  validate_safe_value "revision" "$revision"
  mkdir -p "$(dirname "$file")"
  local tmp="${file}.tmp.$$"
  {
    printf 'RELEASE_IMAGE=%s\n' "$image"
    printf 'RELEASE_VERSION=%s\n' "$version"
    printf 'RELEASE_REVISION=%s\n' "$revision"
    printf 'DEPLOYED_AT=%s\n' "$deployed_at"
  } > "$tmp"
  chmod 600 "$tmp" 2>/dev/null || true
  mv -f "$tmp" "$file"
}

read_state_value() {
  local file="$1"
  local key="$2"
  [[ -f "$file" ]] || return 1
  sed -n "s/^${key}=//p" "$file" | tail -n 1
}

backup_release_state() {
  local source_file="$1"
  local target_file="$2"
  if [[ -f "$source_file" ]]; then
    local tmp="${target_file}.tmp.$$"
    cp "$source_file" "$tmp"
    chmod 600 "$tmp" 2>/dev/null || true
    mv -f "$tmp" "$target_file"
  else
    rm -f "$target_file"
  fi
}

append_release_history() {
  local action="$1"
  local image="$2"
  local result="$3"
  local note="${4:-}"
  validate_image_ref "$image"
  validate_safe_value "result" "$result"
  mkdir -p "$RELEASE_STATE_DIR"
  printf '%s action=%s image=%s result=%s%s\n' \
    "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$action" "$image" "$result" \
    "${note:+ note=$note}" >> "${RELEASE_STATE_DIR}/history.log"
}

derive_health_urls() {
  local configured_port="${RELAY_PORT:-}"
  if [[ -z "$configured_port" && -f "$ENV_FILE" ]]; then
    configured_port="$(sed -n 's/^RELAY_PORT=//p' "$ENV_FILE" | tail -n 1 | tr -d '\r' | sed -e 's/"//g' -e "s/'//g")"
  fi
  configured_port="${configured_port:-8080}"
  local base="http://127.0.0.1:${configured_port}"
  APP_HEALTH_URL="${APP_HEALTH_URL:-${base}/healthz}"
  ACTUATOR_HEALTH_URL="${ACTUATOR_HEALTH_URL:-${base}/actuator/health}"
  METRICS_URL="${METRICS_URL:-${base}/actuator/prometheus}"
  INFO_URL="${INFO_URL:-${base}/actuator/info}"
}

compose_with_image() {
  local image="$1"
  shift
  validate_image_ref "$image"
  export RELAY_IMAGE="$image"
  docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE" "$@"
}

verify_image_labels() {
  local image="$1"
  local expected_revision="${EXPECTED_REVISION:-}"
  local expected_version="${EXPECTED_VERSION:-}"
  if [[ -z "$expected_revision" && -z "$expected_version" ]]; then
    return 0
  fi
  local revision version
  revision="$(docker image inspect --format '{{ index .Config.Labels "org.opencontainers.image.revision"}}' "$image" 2>/dev/null || true)"
  version="$(docker image inspect --format '{{ index .Config.Labels "org.opencontainers.image.version"}}' "$image" 2>/dev/null || true)"
  if [[ -n "$expected_revision" && "$revision" != "$expected_revision" ]]; then
    die_release "image revision mismatch: expected=$expected_revision actual=${revision:-<missing>}"
  fi
  if [[ -n "$expected_version" && "$version" != "$expected_version" ]]; then
    die_release "image version mismatch: expected=$expected_version actual=${version:-<missing>}"
  fi
}

pull_release_image() {
  local image="$1"
  if [[ "${SKIP_PULL:-0}" == "1" ]]; then
    log_release "skipping image pull for $image"
    return 0
  fi
  compose_with_image "$image" pull "$COMPOSE_SERVICE"
}

start_release_image() {
  local image="$1"
  compose_with_image "$image" up -d --no-build "$COMPOSE_SERVICE"
}

check_runtime_once() {
  curl -fsS --max-time "${HEALTH_TIMEOUT_SECONDS:-5}" "$APP_HEALTH_URL" >/dev/null 2>&1 || return 1
  curl -fsS --max-time "${HEALTH_TIMEOUT_SECONDS:-5}" "$ACTUATOR_HEALTH_URL" >/dev/null 2>&1 || return 1
  curl -fsS --max-time "${HEALTH_TIMEOUT_SECONDS:-5}" "$METRICS_URL" >/dev/null 2>&1 || return 1
  if [[ -n "${EXPECTED_VERSION:-}" && "${EXPECTED_VERSION:-unknown}" != "unknown" ]]; then
    local info normalized
    info="$(curl -fsS --max-time "${HEALTH_TIMEOUT_SECONDS:-5}" "$INFO_URL" 2>/dev/null)" || return 1
    normalized="$(printf '%s' "$info" | tr -d '[:space:]')"
    printf '%s' "$normalized" | grep -Fq "\"version\":\"${EXPECTED_VERSION}\"" || return 1
  fi
  return 0
}

wait_for_runtime() {
  local attempts="${HEALTH_ATTEMPTS:-45}"
  local interval="${HEALTH_INTERVAL_SECONDS:-2}"
  local attempt
  for ((attempt = 1; attempt <= attempts; attempt++)); do
    if check_runtime_once; then
      log_release "runtime health verified on attempt ${attempt}/${attempts}"
      return 0
    fi
    sleep "$interval"
  done
  return 1
}

run_pre_deploy_backup() {
  if [[ -n "${PRE_DEPLOY_BACKUP_COMMAND:-}" ]]; then
    log_release "running pre-deploy backup command"
    bash -o pipefail -c "$PRE_DEPLOY_BACKUP_COMMAND"
  fi
}