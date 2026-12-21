from __future__ import annotations

import json
import logging

from app.logging_config import JsonFormatter, redact_sensitive


def test_redact_sensitive_masks_tokens_and_query_keys() -> None:
    raw = (
        'GET /v1/models?key=ork_0123456789abcdef&sharecode=SECRET123 HTTP/1.1 '
        "Bearer abc.def.ghi sk-or-v1-1234567890abcdef"
    )
    redacted = redact_sensitive(raw)
    for forbidden in (
        "ork_0123456789abcdef",
        "SECRET123",
        "abc.def.ghi",
        "sk-or-v1-1234567890abcdef",
    ):
        assert forbidden not in redacted
    assert "[REDACTED]" in redacted
    assert "sharecode=[REDACTED]" in redacted


def test_json_formatter_outputs_structured_and_redacted_logs() -> None:
    formatter = JsonFormatter()
    record = logging.LogRecord(
        name="uvicorn.access",
        level=logging.INFO,
        pathname=__file__,
        lineno=1,
        msg='%s - "%s %s HTTP/%s" %d',
        args=("127.0.0.1:1234", "GET", "/v1/models?key=ork_secret_value_123456", "1.1", 200),
        exc_info=None,
    )
    payload = json.loads(formatter.format(record))
    assert payload["level"] == "INFO"
    assert payload["logger"] == "uvicorn.access"
    assert "ork_secret_value_123456" not in payload["message"]
    assert "key=[REDACTED]" in payload["message"]
