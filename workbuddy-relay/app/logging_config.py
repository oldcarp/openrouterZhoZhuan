from __future__ import annotations

import json
import logging
import re
from datetime import UTC, datetime

REDACT_PATTERNS = (
    (
        re.compile(
            r"([?&](?:key|api_key|apikey|token|access_token|sharecode)=)[^&\s\"']+",
            re.IGNORECASE,
        ),
        r"\1[REDACTED]",
    ),
    (re.compile(r"(?i)(bearer\s+)[A-Za-z0-9._~+/=-]+"), r"\1[REDACTED]"),
    (re.compile(r"\b(?:ork_|sk-or-v1-)[A-Za-z0-9_\-]+"), "[REDACTED]"),
)


def redact_sensitive(text: str) -> str:
    value = text
    for pattern, replacement in REDACT_PATTERNS:
        value = pattern.sub(replacement, value)
    return value


class JsonFormatter(logging.Formatter):
    def format(self, record: logging.LogRecord) -> str:
        payload = {
            "timestamp": datetime.now(UTC).isoformat(timespec="milliseconds"),
            "level": record.levelname,
            "logger": record.name,
            "message": redact_sensitive(record.getMessage()),
        }
        for key in ("request_id", "method", "path", "status_code"):
            value = getattr(record, key, None)
            if value is not None:
                payload[key] = redact_sensitive(str(value)) if isinstance(value, str) else value
        if record.exc_info:
            payload["exception"] = redact_sensitive(self.formatException(record.exc_info))
        return json.dumps(payload, ensure_ascii=False)


def configure_logging(level: str = "INFO") -> None:
    handler = logging.StreamHandler()
    handler.setFormatter(JsonFormatter())
    root = logging.getLogger()
    root.handlers.clear()
    root.addHandler(handler)
    root.setLevel(level.upper())
    logging.getLogger("httpx").setLevel(logging.WARNING)
    logging.getLogger("httpcore").setLevel(logging.WARNING)
