from __future__ import annotations

import json
import logging
import threading
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

logger = logging.getLogger(__name__)
_LOCK = threading.Lock()
_MAX_FILE_BYTES = 2_000_000
_MAX_MESSAGE_CHARS = 300
_MAX_ITEMS = 500


def failure_log_path(data_dir: Any) -> Path:
    return Path(str(data_dir)) / "chat_failures.jsonl"


def record_chat_failure(
    data_dir: Any,
    *,
    stage: str,
    error_code: str,
    message: str,
    model_id: str | None = None,
    upstream_status: int | None = None,
    modality: str | None = None,
    session_id: str | None = None,
) -> None:
    """把聊天/流式失败的错误码与摘要追加写入本地 JSONL，供后续排查。"""
    entry: dict[str, Any] = {
        "time": datetime.now(UTC).isoformat(timespec="seconds"),
        "stage": stage,
        "errorCode": error_code,
        "message": (message or "")[:_MAX_MESSAGE_CHARS],
    }
    if model_id:
        entry["modelId"] = model_id
    if upstream_status is not None:
        entry["upstreamStatus"] = upstream_status
    if modality:
        entry["modality"] = modality
    if session_id:
        entry["sessionId"] = session_id
    line = json.dumps(entry, ensure_ascii=False, separators=(",", ":")) + "\n"
    path = failure_log_path(data_dir)
    try:
        with _LOCK:
            path.parent.mkdir(parents=True, exist_ok=True)
            if path.exists() and path.stat().st_size > _MAX_FILE_BYTES:
                tail = path.read_text(encoding="utf-8", errors="replace").splitlines()[
                    -_MAX_ITEMS:
                ]
                path.write_text("\n".join(tail) + "\n", encoding="utf-8")
            with path.open("a", encoding="utf-8") as handle:
                handle.write(line)
    except OSError:
        logger.debug("failed to persist chat failure record", exc_info=True)


def read_chat_failures(data_dir: Any, limit: int = 100) -> list[dict[str, Any]]:
    path = failure_log_path(data_dir)
    if not path.exists():
        return []
    try:
        lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError:
        return []
    items: list[dict[str, Any]] = []
    for line in reversed(lines):
        try:
            value = json.loads(line)
        except json.JSONDecodeError:
            continue
        if isinstance(value, dict):
            items.append(value)
        if len(items) >= limit:
            break
    return items
