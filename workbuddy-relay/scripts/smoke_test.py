from __future__ import annotations

import argparse
import hashlib
import json
import os
import sqlite3
import sys
import tempfile
import time
from datetime import UTC, datetime
from pathlib import Path
from typing import Any
from urllib.parse import urlsplit

import httpx


def _now_iso() -> str:
    return datetime.now(UTC).isoformat(timespec="seconds")


def _chat(client: httpx.Client, headers: dict[str, str], payload: dict[str, Any]) -> httpx.Response:
    return client.post("/v1/chat/completions", headers=headers, json=payload)


def _chat_with_retry(
    client: httpx.Client, headers: dict[str, str], payload: dict[str, Any], attempts: int = 2
) -> tuple[httpx.Response, int]:
    last_response: httpx.Response | None = None
    for attempt in range(1, attempts + 1):
        response = _chat(client, headers, payload)
        last_response = response
        if response.status_code == 200 or response.status_code not in (429, 502, 503):
            return response, attempt
        if attempt < attempts:
            time.sleep(1.5)
    assert last_response is not None
    return last_response, attempts


def _backup_check(content: bytes) -> dict[str, Any]:
    with tempfile.NamedTemporaryFile(
        prefix="relay-smoke-backup-", suffix=".db", delete=False
    ) as handle:
        path = Path(handle.name)
        handle.write(content)
    try:
        conn = sqlite3.connect(path)
        try:
            integrity = str(conn.execute("PRAGMA integrity_check").fetchone()[0])
            tables = int(
                conn.execute(
                    "SELECT COUNT(*) FROM sqlite_master "
                    "WHERE type='table' AND name NOT LIKE 'sqlite_%'"
                ).fetchone()[0]
            )
            migrations = 0
            try:
                migrations = int(
                    conn.execute("SELECT COUNT(*) FROM schema_migrations").fetchone()[0]
                )
            except sqlite3.Error:
                migrations = 0
        finally:
            conn.close()
    finally:
        path.unlink(missing_ok=True)
    return {
        "bytes": len(content),
        "sha256": hashlib.sha256(content).hexdigest(),
        "integrity": integrity,
        "tableCount": tables,
        "migrationCount": migrations,
    }


def run_smoke(
    *,
    base_url: str,
    api_key: str,
    share_url: str | None = None,
    backup_out: Path | None = None,
    skip_refresh: bool = False,
    timeout: float = 120.0,
    client: httpx.Client | None = None,
) -> dict[str, Any]:
    if not base_url.strip():
        raise ValueError("base_url 不能为空")
    if not api_key.strip():
        raise ValueError("RELAY_SMOKE_API_KEY 不能为空")
    own_client = client is None
    http_client = client or httpx.Client(
        base_url=base_url.rstrip("/"), timeout=timeout, follow_redirects=True, trust_env=False
    )
    checks: dict[str, Any] = {}
    details: dict[str, Any] = {}
    headers = {"x-relay-api-key": api_key.strip()}
    try:
        if share_url:
            share_resp = http_client.get(share_url, timeout=timeout)
            details["shareOpen"] = {
                "status": share_resp.status_code,
                "cookies": len(http_client.cookies),
            }
        health = http_client.get("/actuator/health")
        health_body = health.json() if health.status_code == 200 else {}
        checks["health_up"] = health.status_code == 200 and health_body.get("status") == "UP"
        info_resp = http_client.get("/actuator/info")
        info_body = info_resp.json() if info_resp.status_code == 200 else {}
        runtime = info_body.get("runtime") or {}
        build = info_body.get("build") or {}
        details["runtime"] = {
            "version": build.get("version"),
            "python": runtime.get("python"),
            "pid": runtime.get("pid"),
            "uptimeSeconds": runtime.get("uptimeSeconds"),
            "rssMb": runtime.get("rssMb"),
        }
        checks["info_version"] = bool(build.get("version"))

        unauth = http_client.get("/v1/models")
        checks["unauthenticated_401"] = unauth.status_code == 401

        models = http_client.get("/v1/models", headers=headers)
        model_rows = []
        if models.status_code == 200:
            payload = models.json()
            model_rows = payload.get("data") if isinstance(payload, dict) else payload
        details["models"] = {
            "status": models.status_code,
            "count": len(model_rows or []),
        }
        checks["models_list"] = models.status_code == 200 and len(model_rows or []) > 0

        if not skip_refresh:
            t0 = time.perf_counter()
            refresh = http_client.post("/v1/models/refresh", headers=headers)
            refresh_ms = round((time.perf_counter() - t0) * 1000, 2)
            refreshed_rows = []
            if refresh.status_code == 200:
                payload = refresh.json()
                if isinstance(payload, dict):
                    refreshed_rows = payload.get("data") or payload.get("models") or []
                elif isinstance(payload, list):
                    refreshed_rows = payload
            after = http_client.get("/v1/models", headers=headers)
            after_count = 0
            if after.status_code == 200:
                payload = after.json()
                rows = payload.get("data") if isinstance(payload, dict) else payload
                after_count = len(rows or [])
            details["modelsRefresh"] = {
                "status": refresh.status_code,
                "elapsedMs": refresh_ms,
                "returned": len(refreshed_rows),
                "modelsAfter": after_count,
            }
            checks["models_refresh"] = refresh.status_code == 200 and after_count > 0

        # 非流式
        t0 = time.perf_counter()
        non_stream, non_attempts = _chat_with_retry(
            http_client,
            headers,
            {
                "model": "auto",
                "max_tokens": 128,
                "messages": [{"role": "user", "content": "Reply with the single word: pong"}],
            },
        )
        non_elapsed = round((time.perf_counter() - t0) * 1000, 2)
        non_body = non_stream.json() if non_stream.status_code == 200 else {}
        content = ""
        choices = non_body.get("choices") if isinstance(non_body, dict) else None
        if isinstance(choices, list) and choices and isinstance(choices[0], dict):
            message = choices[0].get("message") or {}
            content = str(message.get("content") or "")
        x_relay = non_body.get("x_relay") if isinstance(non_body, dict) else None
        session_id = (x_relay or {}).get("session_id")
        details["nonStream"] = {
            "status": non_stream.status_code,
            "attempts": non_attempts,
            "elapsedMs": non_elapsed,
            "model": non_body.get("model") if isinstance(non_body, dict) else None,
            "contentPreview": content[:40],
            "xRelay": x_relay,
        }
        checks["non_stream_chat"] = (
            non_stream.status_code == 200
            and bool(content)
            and isinstance(x_relay, dict)
            and isinstance(x_relay.get("quota_used"), int)
            and bool(session_id)
        )

        # 流式
        t0 = time.perf_counter()
        stream_resp, stream_attempts = _chat_with_retry(
            http_client,
            headers,
            {
                "model": "auto",
                "stream": True,
                "max_tokens": 64,
                "messages": [{"role": "user", "content": "Reply with the single word: pong"}],
            },
        )
        stream_elapsed = round((time.perf_counter() - t0) * 1000, 2)
        stream_text = stream_resp.text
        data_lines = [line for line in stream_text.splitlines() if line.startswith("data:")]
        delta_chunks = 0
        for line in data_lines:
            payload_text = line[5:].strip()
            if payload_text == "[DONE]":
                continue
            try:
                node = json.loads(payload_text)
            except ValueError:
                continue
            if isinstance(node, dict) and node.get("choices"):
                delta_chunks += 1
        details["stream"] = {
            "status": stream_resp.status_code,
            "attempts": stream_attempts,
            "elapsedMs": stream_elapsed,
            "contentType": stream_resp.headers.get("content-type", ""),
            "dataEvents": len(data_lines),
            "contentChunks": delta_chunks,
            "hasDone": "[DONE]" in stream_text,
        }
        checks["stream_sse_done"] = (
            stream_resp.status_code == 200
            and "text/event-stream" in stream_resp.headers.get("content-type", "")
            and "[DONE]" in stream_text
            and delta_chunks >= 1
        )

        # 会话续接
        if session_id:
            follow, follow_attempts = _chat_with_retry(
                http_client,
                headers,
                {
                    "model": "auto",
                    "max_tokens": 16,
                    "session_id": session_id,
                    "messages": [{"role": "user", "content": "Now reply with: pong again"}],
                },
            )
            follow_body = follow.json() if follow.status_code == 200 else {}
            follow_x = follow_body.get("x_relay") if isinstance(follow_body, dict) else None
            session_detail = http_client.get(f"/v1/sessions/{session_id}", headers=headers)
            detail_body = session_detail.json() if session_detail.status_code == 200 else {}
            details["continuation"] = {
                "status": follow.status_code,
                "attempts": follow_attempts,
                "sameSession": isinstance(follow_x, dict)
                and follow_x.get("session_id") == session_id,
                "messageCount": len(detail_body.get("messages") or []),
            }
        checks["session_continuation"] = bool(
            session_id
            and details.get("continuation", {}).get("status") == 200
            and details["continuation"].get("sameSession")
            and details["continuation"].get("messageCount", 0) >= 4
        )

        # 在线 SQLite 备份下载与完整性
        backup = http_client.get("/v1/admin/backup/sqlite", headers=headers, timeout=timeout)
        if backup.status_code == 200:
            if backup_out is not None:
                backup_out.parent.mkdir(parents=True, exist_ok=True)
                backup_out.write_bytes(backup.content)
            backup_info = _backup_check(backup.content)
        else:
            backup_info = {"status": backup.status_code}
        if backup_out is not None and backup.status_code == 200:
            backup_info["savedTo"] = str(backup_out.resolve())
        details["backup"] = {"status": backup.status_code, **backup_info}
        checks["backup_download_integrity"] = (
            backup.status_code == 200 and backup_info.get("integrity") == "ok"
        )

        prometheus = http_client.get("/actuator/prometheus")
        prom_text = prometheus.text if prometheus.status_code == 200 else ""
        required_metrics = (
            "relay_chat_requests_total",
            "relay_upstream_attempts_total",
            "relay_model_switches_total",
            "relay_alert_active",
        )
        details["prometheus"] = {
            "status": prometheus.status_code,
            "hasMetrics": {name: name in prom_text for name in required_metrics},
        }
        checks["prometheus_metrics"] = prometheus.status_code == 200 and all(
            name in prom_text for name in required_metrics
        )
    finally:
        if own_client:
            http_client.close()

    failed = [name for name, value in checks.items() if not value]
    return {
        "format": "workbuddy-relay-smoke",
        "formatVersion": 1,
        "generatedAt": _now_iso(),
        "baseHost": urlsplit(base_url).netloc,
        "checks": checks,
        "details": details,
        "failedChecks": failed,
        "passed": not failed,
    }


def main() -> int:
    parser = argparse.ArgumentParser(
        description="WorkBuddy Relay 真实冒烟（非流式/流式/续接/备份）"
    )
    parser.add_argument("--base-url", default="", help="服务根地址，例如 http://127.0.0.1:8080")
    parser.add_argument("--share-url", default="", help="WorkBuddy 分享链接（用于获取访问 cookie）")
    parser.add_argument(
        "--api-key",
        default=os.environ.get("RELAY_SMOKE_API_KEY", ""),
        help="管理员 API Key（默认读环境变量 RELAY_SMOKE_API_KEY，不写入报告）",
    )
    parser.add_argument("--output", default="", help="JSON 报告输出路径")
    parser.add_argument("--backup-out", default="", help="将在线 SQLite 备份保存到此路径")
    parser.add_argument("--skip-refresh", action="store_true", help="跳过模型刷新")
    parser.add_argument("--timeout", type=float, default=120.0)
    args = parser.parse_args()
    base_url = args.base_url.strip()
    if not base_url and args.share_url:
        base_url = args.share_url.strip().split("/?")[0]
    if not base_url:
        print("smoke failed: 需要 --base-url 或 --share-url", file=sys.stderr)
        return 2
    try:
        report = run_smoke(
            base_url=base_url,
            api_key=args.api_key,
            share_url=args.share_url.strip() or None,
            backup_out=Path(args.backup_out) if args.backup_out else None,
            skip_refresh=args.skip_refresh,
            timeout=args.timeout,
        )
    except Exception as exc:
        print(f"smoke failed: {exc}", file=sys.stderr)
        return 1
    rendered = json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True) + "\n"
    if args.output:
        out_path = Path(args.output)
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(rendered, encoding="utf-8")
    summary = {
        "passed": report["passed"],
        "failedChecks": report["failedChecks"],
        "baseHost": report["baseHost"],
        "checks": report["checks"],
    }
    print(json.dumps(summary, ensure_ascii=False))
    return 0 if report["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
