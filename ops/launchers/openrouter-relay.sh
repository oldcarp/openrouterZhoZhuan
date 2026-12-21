#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
JAR="$(find "$ROOT/target" "$ROOT" -maxdepth 1 -name 'openrouter-relay-*.jar' -type f 2>/dev/null | head -n 1 || true)"
if [[ -z "$JAR" ]]; then
  echo "未找到 openrouter-relay-*.jar，请先运行 ./mvnw package 或使用 release 包。" >&2
  exit 1
fi
JAVA_BIN="${JAVA_HOME:+$JAVA_HOME/bin/}java"
CONFIG="${OPENROUTER_RELAY_CONFIG:-${OPENROUTER_RELAY_HOME:-$HOME/.openrouter-relay}/config.properties}"
EXTRA=()
if [[ ! -f "$CONFIG" && "${OPENROUTER_RELAY_NO_SETUP:-0}" != "1" ]]; then
  EXTRA+=(--setup)
fi
cd "$ROOT"
exec "$JAVA_BIN" -jar "$JAR" "${EXTRA[@]}" "$@"
