#!/bin/sh
set -eu

template=/etc/alertmanager/alertmanager.yml.template
target=/tmp/alertmanager.yml
url="${ALERT_WEBHOOK_URL:-}"

case "$url" in
  http://*|https://*) ;;
  *) echo "ALERT_WEBHOOK_URL must start with http:// or https://" >&2; exit 1 ;;
esac
case "$url" in
  *"'"*) echo "ALERT_WEBHOOK_URL must not contain single quotes" >&2; exit 1 ;;
esac
case "$url" in
  *example.test*|*replace-with*) echo "ALERT_WEBHOOK_URL still uses the example placeholder" >&2; exit 1 ;;
esac

while IFS= read -r line || [ -n "$line" ]; do
  case "$line" in
    *__ALERT_WEBHOOK_URL__*)
      printf '%s%s%s\n' "${line%%__ALERT_WEBHOOK_URL__*}" "$url" "${line#*__ALERT_WEBHOOK_URL__}"
      ;;
    *)
      printf '%s\n' "$line"
      ;;
  esac
done < "$template" > "$target"

exec /bin/alertmanager --config.file="$target" --storage.path=/alertmanager "$@"
