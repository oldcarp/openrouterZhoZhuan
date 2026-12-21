from __future__ import annotations

import argparse
import hashlib
import json
import os
import secrets
import shutil
import socket
import sqlite3
import statistics
import subprocess
import sys
import threading
import time
from datetime import UTC, datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from zoneinfo import ZoneInfo

import bcrypt
import httpx

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from app.legacy_etl import export_legacy, import_legacy  # noqa: E402

LEGACY_DDL = """
CREATE TABLE users (
  id TEXT PRIMARY KEY, username TEXT NOT NULL, email TEXT NOT NULL,
  password_hash TEXT NOT NULL, role TEXT NOT NULL, tenant_id TEXT,
  enabled INTEGER NOT NULL, created_at TEXT, last_login_at TEXT
);
CREATE TABLE models (
  id TEXT PRIMARY KEY, name TEXT, context_length INTEGER, input_cost REAL, output_cost REAL,
  reasoning INTEGER, tools INTEGER, enabled INTEGER, modality TEXT, category TEXT,
  priority TEXT, tier TEXT, description TEXT, input_modalities TEXT,
  supported_parameters TEXT, china_available INTEGER, health_score REAL,
  updated_at TEXT, rate_limited_until TEXT, rate_limit_count INTEGER
);
CREATE TABLE api_keys (
  id TEXT PRIMARY KEY, key_hash TEXT NOT NULL, prefix TEXT NOT NULL,
  user_id TEXT NOT NULL, name TEXT NOT NULL, enabled INTEGER NOT NULL,
  monthly_quota INTEGER, used_quota INTEGER, rate_limit_rpm INTEGER,
  created_at TEXT, expires_at TEXT, last_used_at TEXT
);
CREATE TABLE sessions (
  id TEXT PRIMARY KEY, user_id TEXT NOT NULL, api_key_id TEXT, title TEXT,
  current_model TEXT NOT NULL, messages_json TEXT, status TEXT,
  message_count INTEGER, created_at TEXT, updated_at TEXT, expires_at TEXT
);
CREATE TABLE archived_sessions (
  id TEXT PRIMARY KEY, user_id TEXT NOT NULL, api_key_id TEXT, title TEXT,
  current_model TEXT NOT NULL, messages_json TEXT, message_count INTEGER,
  created_at TEXT, updated_at TEXT, expires_at TEXT, archived_at TEXT NOT NULL
);
CREATE TABLE api_key_quotas (
  id TEXT PRIMARY KEY, api_key_id TEXT NOT NULL, model_id TEXT NOT NULL,
  date TEXT NOT NULL, used_tokens INTEGER NOT NULL, token_limit INTEGER NOT NULL,
  request_window_used INTEGER NOT NULL, request_window_limit INTEGER NOT NULL
);
CREATE TABLE model_switches (
  id INTEGER PRIMARY KEY, switch_time TEXT NOT NULL, session_id TEXT,
  from_model TEXT, to_model TEXT, reason TEXT, status TEXT, user_id TEXT,
  api_key_id TEXT, upstream_status INTEGER, error_type TEXT, error_message TEXT,
  backoff_millis INTEGER, retry_count INTEGER
);
CREATE TABLE management_audit (
  id INTEGER PRIMARY KEY, created_at TEXT NOT NULL, actor_user_id TEXT,
  actor_api_key_id TEXT, action TEXT NOT NULL, target_type TEXT NOT NULL,
  target_id TEXT, detail_json TEXT
);
"""

MOCK_MODELS = [
    {
        "id": "z-ai/cut-a:free",
        "name": "Cutover Primary",
        "context_length": 128000,
        "pricing": {"prompt": "0", "completion": "0"},
        "architecture": {"input_modalities": ["text"]},
        "supported_parameters": ["tools", "reasoning", "temperature", "max_tokens"],
    },
    {
        "id": "z-ai/cut-b:free",
        "name": "Cutover Backup B",
        "context_length": 128000,
        "pricing": {"prompt": "0", "completion": "0"},
        "architecture": {"input_modalities": ["text"]},
        "supported_parameters": ["tools", "reasoning", "temperature", "max_tokens"],
    },
    {
        "id": "z-ai/cut-c:free",
        "name": "Cutover Backup C",
        "context_length": 128000,
        "pricing": {"prompt": "0", "completion": "0"},
        "architecture": {"input_modalities": ["text"]},
        "supported_parameters": ["tools", "reasoning", "temperature", "max_tokens"],
    },
]


class MockState:
    def __init__(self) -> None:
        self.lock = threading.Lock()
        self.failures: dict[str, list[int]] = {}
        self.calls = 0
        self.set_failures(
            {
                "z-ai/cut-a:free": [403],
                "z-ai/cut-b:free": [429, 429],
                "z-ai/cut-c:free": [],
            }
        )

    def set_failures(self, failures: dict[str, list[int]]) -> None:
        with self.lock:
            self.failures = {key: list(value) for key, value in failures.items()}
            self.calls = 0

    def next_failure(self, model: str) -> int | None:
        with self.lock:
            self.calls += 1
            queue = self.failures.get(model) or []
            if queue:
                return int(queue.pop(0))
            return None


class MockHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    state: MockState

    def log_message(self, *args: Any) -> None:
        return

    def _json(
        self, code: int, payload: dict[str, Any], headers: dict[str, str] | None = None
    ) -> None:
        body = json.dumps(payload).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        for key, value in (headers or {}).items():
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self) -> None:
        if self.path.rstrip("/") == "/models":
            self._json(200, {"data": MOCK_MODELS})
            return
        self._json(404, {"error": "not found"})

    def do_POST(self) -> None:
        if not self.path.startswith("/chat/completions"):
            self._json(404, {"error": "not found"})
            return
        length = int(self.headers.get("Content-Length") or 0)
        payload = json.loads(self.rfile.read(length) or b"{}")
        model = str(payload.get("model") or "")
        failure = self.state.next_failure(model)
        if failure == 403:
            self._json(403, {"error": {"message": "model not available in your region"}})
            return
        if failure == 429:
            self._json(429, {"error": {"message": "rate limit exceeded"}}, {"Retry-After": "0"})
            return
        if payload.get("stream"):
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Connection", "close")
            self.end_headers()
            for index in range(3):
                chunk = {
                    "id": "chatcmpl-drill",
                    "object": "chat.completion.chunk",
                    "model": model,
                    "choices": [
                        {"index": 0, "delta": {"content": f"tok{index} "}, "finish_reason": None}
                    ],
                }
                self.wfile.write(f"data: {json.dumps(chunk)}\n\n".encode())
                self.wfile.flush()
                time.sleep(0.005)
            usage = {
                "id": "chatcmpl-drill",
                "object": "chat.completion.chunk",
                "model": model,
                "choices": [],
                "usage": {"prompt_tokens": 8, "completion_tokens": 4, "total_tokens": 12},
            }
            self.wfile.write(f"data: {json.dumps(usage)}\n\n".encode())
            self.wfile.write(b"data: [DONE]\n\n")
            self.wfile.flush()
            self.close_connection = True
            return
        self._json(
            200,
            {
                "id": "chatcmpl-drill",
                "object": "chat.completion",
                "model": model,
                "choices": [
                    {
                        "index": 0,
                        "message": {"role": "assistant", "content": "pong"},
                        "finish_reason": "stop",
                    }
                ],
                "usage": {"prompt_tokens": 8, "completion_tokens": 4, "total_tokens": 12},
            },
        )


class MockServer(ThreadingHTTPServer):
    daemon_threads = True

    def handle_error(self, request: Any, client_address: Any) -> None:
        exc = sys.exc_info()[1]
        if isinstance(exc, (ConnectionResetError, ConnectionAbortedError, BrokenPipeError)):
            return
        super().handle_error(request, client_address)


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


def _sha256_file(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def _now_iso() -> str:
    return datetime.now(UTC).isoformat(timespec="seconds")


def _build_legacy_database(path: Path, password: str, raw_key: str) -> None:
    if path.exists():
        path.unlink()
    conn = sqlite3.connect(path)
    conn.executescript(LEGACY_DDL)
    password_hash = bcrypt.hashpw(password.encode("utf-8"), bcrypt.gensalt()).decode("utf-8")
    key_hash = hashlib.sha256(raw_key.encode("utf-8")).hexdigest()
    today = datetime.now(ZoneInfo("Asia/Shanghai")).date().isoformat()
    archived_messages = json.dumps(
        [
            {"role": "user", "content": "old question"},
            {"role": "assistant", "content": "old answer", "model": "z-ai/legacy:free"},
        ],
        ensure_ascii=False,
    )
    conn.execute(
        "INSERT INTO users VALUES (?,?,?,?,?,?,?,?,?)",
        (
            "u-drill-admin",
            "admin",
            "admin@drill.test",
            password_hash,
            "ADMIN",
            "default",
            1,
            "2026-12-21 00:30:00",
            None,
        ),
    )
    conn.execute(
        "INSERT INTO models VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        (
            "z-ai/legacy:free",
            "Legacy Disabled Model",
            131072,
            0.0,
            0.0,
            1,
            1,
            0,
            "text",
            "TEXT_PRIMARY",
            "0",
            "PRIMARY",
            "legacy row preserved for ETL",
            '["text"]',
            '["tools"]',
            1,
            50.0,
            "2026-12-21 08:00:00",
            None,
            1,
        ),
    )
    conn.execute(
        "INSERT INTO api_keys VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
        (
            "k-drill-1",
            key_hash,
            "ork_drill",
            "u-drill-admin",
            "cutover-admin",
            1,
            0,
            0,
            0,
            "2026-12-21 08:00:00",
            None,
            None,
        ),
    )
    conn.execute(
        "INSERT INTO sessions VALUES (?,?,?,?,?,?,?,?,?,?,?)",
        (
            "s-drill-active",
            "u-drill-admin",
            "k-drill-1",
            "legacy active",
            "z-ai/legacy:free",
            json.dumps(
                [
                    {"role": "user", "content": "legacy hi"},
                    {"role": "assistant", "content": "legacy hello", "model": "z-ai/legacy:free"},
                ],
                ensure_ascii=False,
            ),
            "active",
            2,
            "2026-12-21 09:00:00",
            "2026-12-21 09:05:00",
            None,
        ),
    )
    conn.execute(
        "INSERT INTO archived_sessions VALUES (?,?,?,?,?,?,?,?,?,?,?)",
        (
            "s-drill-archived",
            "u-drill-admin",
            "k-drill-1",
            "legacy archived",
            "z-ai/legacy:free",
            archived_messages,
            2,
            "2026-12-10 09:00:00",
            "2026-12-11 09:00:00",
            None,
            "2026-12-20 09:00:00",
        ),
    )
    conn.execute(
        "INSERT INTO api_key_quotas VALUES (?,?,?,?,?,?,?,?)",
        ("q-drill", "k-drill-1", "z-ai/legacy:free", today, 42, 1000, 2, 100),
    )
    conn.execute(
        "INSERT INTO model_switches VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        (
            1,
            "2026-12-21 10:00:00",
            "s-drill-active",
            "z-ai/legacy:free",
            "z-ai/backup:free",
            "region_blocked",
            "success",
            "u-drill-admin",
            "k-drill-1",
            403,
            "region_blocked",
            "legacy switch",
            0,
            1,
        ),
    )
    for audit_id in (1, 2):
        conn.execute(
            "INSERT INTO management_audit VALUES (?,?,?,?,?,?,?,?)",
            (
                audit_id,
                f"2026-12-21 0{audit_id}:00:00",
                "u-drill-admin",
                None,
                f"legacy.audit{audit_id}",
                "LEGACY",
                f"t-{audit_id}",
                '{"ok":true}',
            ),
        )
    conn.commit()
    conn.close()


def _sqlite_integrity(path: Path) -> str:
    conn = sqlite3.connect(path)
    try:
        return str(conn.execute("PRAGMA integrity_check").fetchone()[0])
    finally:
        conn.close()


def _sqlite_count(path: Path, table: str) -> int:
    conn = sqlite3.connect(path)
    try:
        return int(conn.execute(f'SELECT COUNT(*) FROM "{table}"').fetchone()[0])
    finally:
        conn.close()


def _wait_ready(client: httpx.Client, proc: subprocess.Popen, timeout: float = 40.0) -> None:
    deadline = time.time() + timeout
    while time.time() < deadline:
        if proc.poll() is not None:
            raise RuntimeError("relay exited before becoming ready")
        try:
            response = client.get("/actuator/health", timeout=2.0)
            if response.status_code == 200 and response.json().get("status") == "UP":
                return
        except Exception:
            pass
        time.sleep(0.25)
    raise TimeoutError("relay did not become ready")


def _chat(client: httpx.Client, headers: dict[str, str], payload: dict[str, Any]) -> httpx.Response:
    return client.post("/v1/chat/completions", headers=headers, json=payload, timeout=30.0)


def run_drill(
    output_dir: Path | str,
    *,
    observation_requests: int = 8,
    interval_ms: int = 40,
    keep_files: bool = True,
) -> dict[str, Any]:
    output = Path(output_dir)
    if output.exists():
        shutil.rmtree(output)
    output.mkdir(parents=True)
    timeline: list[dict[str, Any]] = []
    started_monotonic = time.perf_counter()

    def mark(name: str, details: dict[str, Any] | None = None) -> None:
        timeline.append(
            {
                "step": name,
                "elapsedMs": int((time.perf_counter() - started_monotonic) * 1000),
                "at": _now_iso(),
                "details": details or {},
            }
        )

    password = "Drill-" + secrets.token_urlsafe(12)
    raw_key = "ork_drill_" + secrets.token_urlsafe(24)
    legacy_db = output / "legacy-old.db"
    _build_legacy_database(legacy_db, password, raw_key)
    old_baseline_hash = _sha256_file(legacy_db)
    old_baseline_counts = {
        table: _sqlite_count(legacy_db, table)
        for table in (
            "users",
            "api_keys",
            "sessions",
            "archived_sessions",
            "api_key_quotas",
            "management_audit",
            "model_switches",
        )
    }
    mark("baseline", {"legacySha256": old_baseline_hash, "counts": old_baseline_counts})

    # ---- 切换前：只读导出 + ETL 导入新库
    export_dir = output / "export"
    manifest = export_legacy(str(legacy_db), export_dir, timezone_name="Asia/Shanghai")
    mark(
        "export",
        {
            "presentTables": sum(1 for item in manifest["tables"].values() if item["present"]),
            "totalRows": sum(int(item["rowCount"]) for item in manifest["tables"].values()),
        },
    )
    new_data_dir = output / "new-data"
    new_data_dir.mkdir(parents=True, exist_ok=True)
    new_db = new_data_dir / "relay.db"
    etl_report = import_legacy(
        export_dir,
        str(new_db),
        login_check=("admin", password),
        api_key_check=raw_key,
    )
    if not etl_report.get("passed"):
        raise RuntimeError("ETL verification failed during cutover drill")
    mark(
        "etl_import",
        {
            "passed": etl_report["passed"],
            "targetRows": sum(int(item["targetRows"]) for item in etl_report["tables"]),
            "rowCountsMatch": etl_report["checks"]["rowCountsMatch"],
            "rowHashesMatch": etl_report["checks"]["rowHashesMatch"],
        },
    )

    # ---- 启动新服务（生产模式 + 模拟上游）
    mock_state = MockState()

    class BoundMockHandler(MockHandler):
        state = mock_state

    mock_server = MockServer(("127.0.0.1", 0), BoundMockHandler)
    mock_port = mock_server.server_address[1]
    threading.Thread(target=mock_server.serve_forever, daemon=True).start()
    relay_port = _free_port()
    archive_dir = output / "archives"
    archive_dir.mkdir(exist_ok=True)
    log_path = output / "relay.log"
    env = {
        "PATH": os.environ.get("PATH", ""),
        "SYSTEMROOT": os.environ.get("SYSTEMROOT", ""),
        "TEMP": os.environ.get("TEMP", str(output)),
        "TMP": os.environ.get("TMP", str(output)),
        "PYTHONPATH": str(ROOT),
        "PYTHONIOENCODING": "utf-8",
        "PORT": str(relay_port),
        "RELAY_RUNTIME_MODE": "production",
        "OPENROUTER_API_KEY": "sk-or-v1-" + "d" * 32,
        "OPENROUTER_BASE_URL": f"http://127.0.0.1:{mock_port}",
        "RELAY_ADMIN_USERNAME": "admin",
        "DATA_DIR": str(new_data_dir),
        "RELAY_ALLOW_SQLITE_PRODUCTION": "true",
        "RELAY_SQLITE_SYNCHRONOUS": "FULL",
        "RELAY_GOVERNANCE_ARCHIVE_MODE": "local",
        "RELAY_GOVERNANCE_ARCHIVE_LOCAL_DIRECTORY": str(archive_dir),
        "RELAY_RATE_LIMIT_IP_RPM": "1000",
        "RELAY_RATE_LIMIT_GLOBAL_RPM": "1000",
        "RELAY_429_BACKOFF_MS": "0",
        "RELAY_BACKGROUND_TASKS_ENABLED": "true",
        "RELAY_DAILY_MODEL_CHECK_ENABLED": "false",
        "LOG_LEVEL": "INFO",
    }
    log_handle = log_path.open("w", encoding="utf-8")
    proc = subprocess.Popen(
        [sys.executable, "-m", "app"],
        cwd=str(output),
        env=env,
        stdout=log_handle,
        stderr=subprocess.STDOUT,
    )
    base = f"http://127.0.0.1:{relay_port}"
    checks: dict[str, Any] = {}
    smoke: dict[str, Any] = {}
    observation: dict[str, Any] = {}
    try:
        with httpx.Client(base_url=base, timeout=30.0, trust_env=False) as client:
            _wait_ready(client, proc)
            started_pid = client.get("/actuator/info").json()["runtime"]["pid"]
            mark("service_started", {"pid": started_pid, "port": relay_port})

            headers = {"x-relay-api-key": raw_key}
            health = client.get("/actuator/health")
            info = client.get("/actuator/info").json()
            unauth = client.get("/v1/models")
            login = client.post("/v1/auth/login", json={"username": "admin", "password": password})
            admin_models = client.get("/v1/admin/models", headers=headers)
            models_refresh = client.post("/v1/models/refresh", headers=headers)
            checks["health_up"] = health.status_code == 200 and health.json().get("status") == "UP"
            checks["build_version"] = bool((info.get("build") or {}).get("version"))
            checks["unauthenticated_rejected"] = unauth.status_code == 401
            checks["legacy_password_login"] = login.status_code == 200
            checks["legacy_api_key_auth"] = admin_models.status_code == 200
            checks["models_refresh"] = models_refresh.status_code == 200
            for model_id, priority in (
                ("z-ai/cut-a:free", 0),
                ("z-ai/cut-b:free", 1),
                ("z-ai/cut-c:free", 2),
            ):
                response = client.put(
                    "/v1/admin/models/priority",
                    headers=headers,
                    json={"modelId": model_id, "priority": priority},
                )
                if response.status_code != 200:
                    raise RuntimeError(f"priority update failed for {model_id}")
            mark("preflight_checks", {"checks": checks})

            # 失败切换冒烟：a(403 region) -> b(429x2) -> c 成功
            t0 = time.perf_counter()
            switch_chat = _chat(
                client,
                headers,
                {
                    "model": "auto",
                    "max_tokens": 16,
                    "messages": [{"role": "user", "content": "switch drill"}],
                },
            )
            switch_elapsed = (time.perf_counter() - t0) * 1000
            switch_body = switch_chat.json() if switch_chat.status_code == 200 else {}
            switch_payload = switch_body.get("x_relay") or {}
            switches_list = client.get("/v1/switches", headers=headers)
            switch_items = switches_list.json() if switches_list.status_code == 200 else []
            smoke["switch"] = {
                "status": switch_chat.status_code,
                "modelUsed": switch_payload.get("model_used"),
                "switched": bool(switch_payload.get("switched")),
                "elapsedMs": round(switch_elapsed, 2),
                "switchRecords": len(switch_items) if isinstance(switch_items, list) else 0,
            }
            checks["switch_403_429_to_success"] = (
                switch_chat.status_code == 200
                and smoke["switch"]["switched"] is True
                and smoke["switch"]["modelUsed"] == "z-ai/cut-c:free"
                and smoke["switch"]["switchRecords"] >= 1
            )

            # 非流式冒烟 + 会话 ID
            normal = _chat(
                client,
                headers,
                {
                    "model": "auto",
                    "max_tokens": 16,
                    "messages": [{"role": "user", "content": "Reply with pong"}],
                },
            )
            normal_body = normal.json() if normal.status_code == 200 else {}
            session_id = (normal_body.get("x_relay") or {}).get("session_id")
            normal_text = ""
            choices = normal_body.get("choices") if isinstance(normal_body, dict) else None
            if isinstance(choices, list) and choices and isinstance(choices[0], dict):
                message = choices[0].get("message") or {}
                normal_text = str(message.get("content") or "")
            smoke["nonStream"] = {
                "status": normal.status_code,
                "model": normal_body.get("model"),
                "content": normal_text[:40],
                "sessionIdPresent": bool(session_id),
                "xRelay": normal_body.get("x_relay"),
            }
            checks["non_stream_chat"] = (
                normal.status_code == 200
                and bool(normal_text)
                and bool(session_id)
                and isinstance((normal_body.get("x_relay") or {}).get("quota_used"), int)
            )

            # 流式 SSE 冒烟
            t0 = time.perf_counter()
            stream_resp = _chat(
                client,
                headers,
                {
                    "model": "auto",
                    "stream": True,
                    "max_tokens": 16,
                    "messages": [{"role": "user", "content": "stream drill"}],
                },
            )
            first_byte_ms = (time.perf_counter() - t0) * 1000
            stream_text = stream_resp.text
            data_lines = [line for line in stream_text.splitlines() if line.startswith("data:")]
            smoke["stream"] = {
                "status": stream_resp.status_code,
                "contentType": stream_resp.headers.get("content-type", ""),
                "dataEvents": len(data_lines),
                "hasDone": "[DONE]" in stream_text,
                "firstByteMs": round(first_byte_ms, 2),
            }
            checks["stream_sse_done"] = (
                stream_resp.status_code == 200
                and "text/event-stream" in stream_resp.headers.get("content-type", "")
                and "[DONE]" in stream_text
                and len(data_lines) >= 2
            )

            # 会话续接
            if session_id:
                cont = _chat(
                    client,
                    headers,
                    {
                        "model": "auto",
                        "max_tokens": 16,
                        "session_id": session_id,
                        "messages": [{"role": "user", "content": "follow up"}],
                    },
                )
                cont_body = cont.json() if cont.status_code == 200 else {}
                cont_sid = (cont_body.get("x_relay") or {}).get("session_id")
                session_detail = client.get(f"/v1/sessions/{session_id}", headers=headers)
                detail_body = session_detail.json() if session_detail.status_code == 200 else {}
                smoke["continuation"] = {
                    "status": cont.status_code,
                    "sameSession": cont_sid == session_id,
                    "messageCount": len(detail_body.get("messages") or []),
                }
            checks["session_continuation"] = bool(
                session_id
                and smoke.get("continuation", {}).get("status") == 200
                and smoke["continuation"].get("sameSession")
                and smoke["continuation"].get("messageCount", 0) >= 4
            )

            # 归档会话迁移后可读取并恢复
            archived = client.get("/v1/admin/sessions/archived", headers=headers).json()
            archived_total = int(archived.get("totalElements") or 0)
            restore_status = None
            active_read_status = None
            if archived_total > 0:
                sample_id = archived["items"][0]["id"]
                restore = client.post(
                    f"/v1/admin/sessions/archived/{sample_id}/restore", headers=headers
                )
                restore_status = restore.status_code
                active_read_status = client.get(
                    f"/v1/sessions/{sample_id}", headers=headers
                ).status_code
            smoke["archivedSession"] = {
                "archivedTotal": archived_total,
                "restoreStatus": restore_status,
                "activeReadStatus": active_read_status,
            }
            checks["archived_session_restore"] = (
                archived_total >= 1 and restore_status == 200 and active_read_status == 200
            )

            # 在线备份 + 治理快照
            backup_resp = client.get("/v1/admin/backup/sqlite", headers=headers)
            backup_path = output / "backups" / "pre-rollback.db"
            backup_path.parent.mkdir(parents=True, exist_ok=True)
            backup_path.write_bytes(backup_resp.content)
            backup_integrity = (
                _sqlite_integrity(backup_path) if backup_resp.status_code == 200 else "missing"
            )
            snapshot = client.post("/v1/admin/governance/snapshots", headers=headers)
            snapshot_body = snapshot.json() if snapshot.status_code == 200 else {}
            mark("smoke_complete", {"checks": checks, "smoke": smoke})
            checks["online_backup_integrity"] = (
                backup_resp.status_code == 200 and backup_integrity == "ok"
            )
            checks["governance_snapshot"] = (
                snapshot.status_code == 200 and snapshot_body.get("archiveStatus") == "ARCHIVED"
            )

            # ---- 观察窗口：混合非流式/流式请求，采样延迟/内存/指标/锁
            rss_before = client.get("/actuator/info").json()["runtime"].get("rssMb")
            latencies: list[float] = []
            failures = 0
            for index in range(max(1, observation_requests)):
                payload = {
                    "model": "auto",
                    "max_tokens": 16,
                    "stream": index % 3 == 2,
                    "messages": [{"role": "user", "content": f"observe {index}"}],
                }
                t0 = time.perf_counter()
                response = _chat(client, headers, payload)
                latencies.append((time.perf_counter() - t0) * 1000)
                if response.status_code != 200:
                    failures += 1
                if interval_ms > 0:
                    time.sleep(interval_ms / 1000)
            rss_after = client.get("/actuator/info").json()["runtime"].get("rssMb")
            prometheus = client.get("/actuator/prometheus").text
            info_after = client.get("/actuator/info").json()["runtime"]
            sorted_latencies = sorted(latencies)
            p95 = sorted_latencies[max(0, int(round(0.95 * (len(sorted_latencies) - 1))))]
            avg = statistics.mean(latencies) if latencies else 0.0
            observation = {
                "requests": observation_requests,
                "failures": failures,
                "avgLatencyMs": round(avg, 2),
                "p95LatencyMs": round(p95, 2),
                "maxLatencyMs": round(max(latencies) if latencies else 0.0, 2),
                "rssBeforeMb": rss_before,
                "rssAfterMb": rss_after,
                "rssDeltaMb": round(
                    (float(rss_after) - float(rss_before))
                    if rss_before is not None and rss_after is not None
                    else 0.0,
                    2,
                ),
                "samePid": info_after.get("pid") == started_pid,
                "uptimeSeconds": info_after.get("uptimeSeconds"),
                "prometheusChatTrue": 'relay_chat_requests_total{result="true"}' in prometheus,
                "prometheusUpstreamAttempts": "relay_upstream_attempts_total" in prometheus,
            }
            locks_conn = sqlite3.connect(new_db)
            try:
                observation["relayLocksResidual"] = int(
                    locks_conn.execute("SELECT COUNT(*) FROM relay_locks").fetchone()[0]
                )
            finally:
                locks_conn.close()
            checks["observation_zero_failures"] = failures == 0 and observation["samePid"]
            checks["observation_memory_bounded"] = abs(float(observation["rssDeltaMb"])) <= 50.0
            checks["observation_locks_clean"] = observation["relayLocksResidual"] == 0
            mark("observation_window", observation)
    finally:
        # ---- 回滚演练：停新版 -> 保存新版增量备份 -> 校验旧库未被污染/可回切
        stop_started = time.perf_counter()
        if proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=15)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=10)
        stop_seconds = round(time.perf_counter() - stop_started, 2)
        log_handle.close()
        mock_server.shutdown()
        mock_server.server_close()

    rollback_dir = output / "rollback"
    rollback_dir.mkdir(parents=True, exist_ok=True)
    # 新版停服后保存增量数据，未覆盖旧库
    new_data_backup = rollback_dir / "new-data-after-switch.db"
    src_conn = sqlite3.connect(new_db)
    dst_conn = sqlite3.connect(new_data_backup)
    try:
        src_conn.backup(dst_conn)
    finally:
        dst_conn.close()
        src_conn.close()
    new_backup_hash = _sha256_file(new_data_backup)
    new_backup_integrity = _sqlite_integrity(new_data_backup)
    # 旧库校验收尾：校验和/行数/完整性不变，恢复副本哈希一致
    old_after_hash = _sha256_file(legacy_db)
    old_integrity = _sqlite_integrity(legacy_db)
    old_counts_after = {table: _sqlite_count(legacy_db, table) for table in old_baseline_counts}
    restored_old = rollback_dir / "old-restored.db"
    shutil.copy2(legacy_db, restored_old)
    restored_hash = _sha256_file(restored_old)
    rollback = {
        "newServiceStopSeconds": stop_seconds,
        "newDataBackup": {
            "path": str(new_data_backup),
            "sha256": new_backup_hash,
            "integrity": new_backup_integrity,
            "bytes": new_data_backup.stat().st_size,
        },
        "oldDatabase": {
            "baselineSha256": old_baseline_hash,
            "afterSha256": old_after_hash,
            "unchanged": old_after_hash == old_baseline_hash,
            "integrity": old_integrity,
            "baselineCounts": old_baseline_counts,
            "afterCounts": old_counts_after,
            "countsUnchanged": old_counts_after == old_baseline_counts,
            "restoredCopySha256": restored_hash,
            "restoredCopyMatches": restored_hash == old_baseline_hash,
            "oldServiceRuntimeAvailable": False,
            "oldServiceNote": (
                "本机无 JDK/旧 Java 运行环境；演练验证旧库未被新版写入、备份可校验且可原样恢复，"
                "生产回切时由旧服务读取该只读保留库。"
            ),
        },
        "rollbackReadySeconds": stop_seconds,
        "passed": (
            old_after_hash == old_baseline_hash
            and old_integrity == "ok"
            and old_counts_after == old_baseline_counts
            and restored_hash == old_baseline_hash
            and new_backup_integrity == "ok"
        ),
    }
    mark("rollback_complete", rollback)
    failed_checks = [name for name, value in checks.items() if not value]
    report = {
        "format": "workbuddy-relay-cutover-drill",
        "formatVersion": 1,
        "generatedAt": _now_iso(),
        "durationSeconds": round(time.perf_counter() - started_monotonic, 2),
        "cutover": {
            "sourceKind": "legacy-sqlite-fixture",
            "targetKind": "sqlite-production-mode",
            "exportTables": sum(1 for item in manifest["tables"].values() if item["present"]),
            "etlPassed": etl_report["passed"],
            "etlTables": [
                {
                    "table": item["table"],
                    "status": item["status"],
                    "sourceRows": item["sourceRows"],
                    "targetRows": item["targetRows"],
                }
                for item in etl_report["tables"]
                if item["status"] == "imported"
            ],
        },
        "checks": checks,
        "smoke": smoke,
        "observation": observation,
        "rollback": rollback,
        "timeline": timeline,
        "failedChecks": failed_checks,
        "passed": not failed_checks and bool(rollback["passed"]),
    }
    (output / "report.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    if not keep_files:
        keep_only = {"report.json"}
        for child in output.iterdir():
            if child.name not in keep_only and child.is_dir():
                shutil.rmtree(child, ignore_errors=True)
            elif child.name not in keep_only:
                child.unlink(missing_ok=True)
    return report


def _sqlite_checkpoint(path: Path) -> None:
    conn = sqlite3.connect(path)
    try:
        conn.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        conn.commit()
    finally:
        conn.close()


def _start_java_service(
    java_bin: str,
    java_jar: Path,
    *,
    cwd: Path,
    port: int,
    db_path: Path,
    data_dir: Path,
    archive_dir: Path,
    mock_port: int,
    log_path: Path,
) -> tuple[subprocess.Popen, Any]:
    data_dir.mkdir(parents=True, exist_ok=True)
    archive_dir.mkdir(parents=True, exist_ok=True)
    db_path.parent.mkdir(parents=True, exist_ok=True)
    args = [
        java_bin,
        "-Xmx256m",
        "-jar",
        str(java_jar),
        "--no-setup",
        f"--server.port={port}",
        f"--spring.datasource.url=jdbc:sqlite:{db_path.as_posix()}?journal_mode=WAL&busy_timeout=5000",
        f"--relay.upstream.base-url=http://127.0.0.1:{mock_port}",
        "--relay.upstream.api-key=sk-or-v1-" + "d" * 32,
        "--relay.auth.admin-username=admin",
        f"--relay.storage.data-directory={data_dir.as_posix()}",
        "--relay.governance.archive.mode=local",
        f"--relay.governance.archive.local-directory={archive_dir.as_posix()}",
        "--relay.refresh.enabled=false",
        "--relay.health.probe-interval-millis=3600000",
        "--relay.rate-limit.ip-rpm=1000",
        "--relay.rate-limit.global-rpm=1000",
        "--relay.429.backoff-millis=0",
    ]
    handle = log_path.open("w", encoding="utf-8")
    proc = subprocess.Popen(args, cwd=str(cwd), stdout=handle, stderr=subprocess.STDOUT)
    return proc, handle


def _wait_java_ready(client: httpx.Client, proc: subprocess.Popen, timeout: float = 90.0) -> None:
    deadline = time.time() + timeout
    while time.time() < deadline:
        if proc.poll() is not None:
            raise RuntimeError("legacy java service exited before becoming ready")
        try:
            response = client.get("/healthz", timeout=2.0)
            if response.status_code == 200:
                return
        except Exception:
            pass
        time.sleep(0.4)
    raise TimeoutError("legacy java service did not become ready")


def _sqlite_backup(source: Path, destination: Path, attempts: int = 4) -> None:
    last_error: Exception | None = None
    for attempt in range(attempts):
        try:
            destination.unlink(missing_ok=True)
            src_conn = sqlite3.connect(str(source), timeout=10)
            dst_conn = sqlite3.connect(str(destination), timeout=10)
            try:
                src_conn.backup(dst_conn)
                dst_conn.commit()
            finally:
                dst_conn.close()
                src_conn.close()
            return
        except sqlite3.Error as exc:
            last_error = exc
            time.sleep(0.4 * (attempt + 1))
    assert last_error is not None
    raise last_error


def _stop_process(proc: subprocess.Popen | None, timeout: float = 20.0) -> float:
    started = time.perf_counter()
    if proc is not None and proc.poll() is None:
        proc.terminate()
        try:
            proc.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait(timeout=10)
    return round(time.perf_counter() - started, 2)


def run_java_drill(
    output_dir: Path | str,
    *,
    java_bin: str,
    java_jar: Path | str,
    observation_requests: int = 8,
    interval_ms: int = 40,
) -> dict[str, Any]:
    """使用真实旧 Java 服务 + 真实 SQLite 库执行切换与回滚演练。"""
    output = Path(output_dir)
    jar_path = Path(java_jar)
    if not jar_path.is_file():
        raise FileNotFoundError(f"旧 Java jar 不存在: {jar_path}")
    if output.exists():
        shutil.rmtree(output)
    output.mkdir(parents=True)
    timeline: list[dict[str, Any]] = []
    started_monotonic = time.perf_counter()

    def mark(name: str, details: dict[str, Any] | None = None) -> None:
        timeline.append(
            {
                "step": name,
                "elapsedMs": int((time.perf_counter() - started_monotonic) * 1000),
                "at": _now_iso(),
                "details": details or {},
            }
        )

    mock_state = MockState()
    mock_state.set_failures({})

    class BoundMockHandler(MockHandler):
        state = mock_state

    mock_server = MockServer(("127.0.0.1", 0), BoundMockHandler)
    mock_port = mock_server.server_address[1]
    threading.Thread(target=mock_server.serve_forever, daemon=True).start()

    password = "Drill-" + secrets.token_urlsafe(12)
    email = f"admin-{secrets.token_hex(4)}@drill.test"
    old_db = output / "old-data" / "relay.db"
    old_java_port = _free_port()
    old_base = f"http://127.0.0.1:{old_java_port}"
    old_log = output / "old-java.log"
    java_proc: subprocess.Popen | None = None
    java_handle: Any = None
    checks: dict[str, Any] = {}
    smoke: dict[str, Any] = {}
    observation: dict[str, Any] = {}
    java_summary: dict[str, Any] = {}
    try:
        # ---- 1) 启动真实旧 Java 服务并产生旧数据
        java_proc, java_handle = _start_java_service(
            java_bin,
            jar_path,
            cwd=output,
            port=old_java_port,
            db_path=old_db,
            data_dir=output / "old-data",
            archive_dir=output / "old-archives",
            mock_port=mock_port,
            log_path=old_log,
        )
        with httpx.Client(base_url=old_base, timeout=30.0, trust_env=False) as old_client:
            _wait_java_ready(old_client, java_proc)
            checks["old_service_started"] = True
            register = old_client.post(
                "/v1/auth/register",
                json={"username": "admin", "email": email, "password": password},
            )
            if register.status_code != 200:
                raise RuntimeError(
                    f"legacy register failed: {register.status_code} {register.text[:200]}"
                )
            reg_body = register.json()
            old_key = str(reg_body["apiKey"])
            old_user_id = str(reg_body["userId"])
            old_key_id = str(reg_body["apiKeyId"])
            old_headers = {"x-relay-api-key": old_key}
            refresh = old_client.post("/v1/models/refresh", headers=old_headers)
            create_key = old_client.post(
                "/v1/auth/keys", headers=old_headers, json={"name": "cutover-extra"}
            )
            old_chat = old_client.post(
                "/v1/chat/completions",
                headers=old_headers,
                json={
                    "model": "z-ai/cut-c:free",
                    "max_tokens": 16,
                    "messages": [{"role": "user", "content": "legacy hello"}],
                },
            )
            old_stream = old_client.post(
                "/v1/chat/completions",
                headers=old_headers,
                json={
                    "model": "z-ai/cut-c:free",
                    "stream": True,
                    "max_tokens": 16,
                    "messages": [{"role": "user", "content": "legacy stream"}],
                },
            )
            checks["old_service_register_and_key"] = register.status_code == 200
            checks["old_service_model_refresh"] = refresh.status_code == 200
            checks["old_service_create_key_audit"] = create_key.status_code == 200
            checks["old_service_non_stream"] = old_chat.status_code == 200
            checks["old_service_stream"] = (
                old_stream.status_code == 200 and "[DONE]" in old_stream.text
            )
            java_summary = {
                "jar": jar_path.name,
                "javaBin": Path(java_bin).name,
                "registerStatus": register.status_code,
                "refreshStatus": refresh.status_code,
                "refreshBody": refresh.json() if refresh.status_code == 200 else None,
                "createKeyStatus": create_key.status_code,
                "nonStreamStatus": old_chat.status_code,
                "streamStatus": old_stream.status_code,
                "streamHasDone": "[DONE]" in old_stream.text,
            }
            mark("legacy_java_smoke", java_summary)
        java_stop_seconds = _stop_process(java_proc)
        java_proc = None
        if java_handle is not None:
            java_handle.close()
            java_handle = None
        _sqlite_checkpoint(old_db)
        # 注入一条旧版归档会话（旧服务归档由定时任务产生，演练用同结构历史数据覆盖迁移/恢复）
        archived_messages = json.dumps(
            [
                {"role": "user", "content": "legacy archived question"},
                {
                    "role": "assistant",
                    "content": "legacy archived answer",
                    "model": "z-ai/cut-c:free",
                },
            ],
            ensure_ascii=False,
        )
        now_ms = int(time.time() * 1000)
        conn = sqlite3.connect(old_db)
        try:
            conn.execute(
                "INSERT INTO archived_sessions (id, user_id, api_key_id, title, current_model, "
                "messages_json, message_count, created_at, updated_at, expires_at, archived_at) "
                "VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                (
                    "s-java-archived-1",
                    old_user_id,
                    old_key_id,
                    "legacy archived",
                    "z-ai/cut-c:free",
                    archived_messages,
                    2,
                    now_ms - 86_400_000 * 10,
                    now_ms - 86_400_000 * 9,
                    None,
                    now_ms - 86_400_000,
                ),
            )
            conn.commit()
        finally:
            conn.close()
        _sqlite_checkpoint(old_db)
        old_baseline_hash = _sha256_file(old_db)
        old_baseline_counts = {
            table: _sqlite_count(old_db, table)
            for table in (
                "users",
                "api_keys",
                "sessions",
                "archived_sessions",
                "api_key_quotas",
                "management_audit",
                "model_switches",
            )
        }
        pre_cutover_backup = output / "backups" / "old-pre-cutover.db"
        pre_cutover_backup.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(old_db, pre_cutover_backup)
        mark(
            "legacy_frozen_and_backed_up",
            {
                "javaStopSeconds": java_stop_seconds,
                "legacySha256": old_baseline_hash,
                "backupSha256": _sha256_file(pre_cutover_backup),
                "counts": old_baseline_counts,
                "injectedArchivedSession": "s-java-archived-1",
            },
        )

        # ---- 2) 真实旧库只读导出 + ETL 导入新库
        export_dir = output / "export"
        manifest = export_legacy(str(old_db), export_dir, timezone_name="Asia/Shanghai")
        mark(
            "export",
            {
                "presentTables": sum(1 for item in manifest["tables"].values() if item["present"]),
                "totalRows": sum(int(item["rowCount"]) for item in manifest["tables"].values()),
                "ignoredSourceTables": manifest.get("ignoredSourceTables", []),
            },
        )
        new_data_dir = output / "new-data"
        new_data_dir.mkdir(parents=True, exist_ok=True)
        new_db = new_data_dir / "relay.db"
        etl_report = import_legacy(
            export_dir,
            str(new_db),
            login_check=("admin", password),
            api_key_check=old_key,
        )
        if not etl_report.get("passed"):
            raise RuntimeError(
                "ETL verification failed on real Java database: "
                + ",".join(
                    str(item)
                    for item in etl_report.get("checks", {}).items()
                    if not (
                        item[1] is True
                        or (isinstance(item[1], dict) and item[1].get("match", True))
                    )
                )
            )
        mark(
            "etl_import",
            {
                "passed": etl_report["passed"],
                "tables": sum(1 for item in etl_report["tables"] if item["status"] == "imported"),
                "rows": sum(int(item["targetRows"]) for item in etl_report["tables"]),
                "rowCountsMatch": etl_report["checks"]["rowCountsMatch"],
                "rowHashesMatch": etl_report["checks"]["rowHashesMatch"],
            },
        )

        # ---- 3) 启动新 Python 服务（production 模式 + 模拟上游）并冒烟
        mock_state.set_failures(
            {
                "z-ai/cut-a:free": [403],
                "z-ai/cut-b:free": [429, 429],
                "z-ai/cut-c:free": [],
            }
        )
        python_port = _free_port()
        archive_dir = output / "archives"
        archive_dir.mkdir(exist_ok=True)
        python_log = output / "relay.log"
        env = {
            "PATH": os.environ.get("PATH", ""),
            "SYSTEMROOT": os.environ.get("SYSTEMROOT", ""),
            "TEMP": os.environ.get("TEMP", str(output)),
            "TMP": os.environ.get("TMP", str(output)),
            "PYTHONPATH": str(ROOT),
            "PYTHONIOENCODING": "utf-8",
            "PORT": str(python_port),
            "RELAY_RUNTIME_MODE": "production",
            "OPENROUTER_API_KEY": "sk-or-v1-" + "d" * 32,
            "OPENROUTER_BASE_URL": f"http://127.0.0.1:{mock_port}",
            "RELAY_ADMIN_USERNAME": "admin",
            "DATA_DIR": str(new_data_dir),
            "RELAY_ALLOW_SQLITE_PRODUCTION": "true",
            "RELAY_SQLITE_SYNCHRONOUS": "FULL",
            "RELAY_GOVERNANCE_ARCHIVE_MODE": "local",
            "RELAY_GOVERNANCE_ARCHIVE_LOCAL_DIRECTORY": str(archive_dir),
            "RELAY_RATE_LIMIT_IP_RPM": "1000",
            "RELAY_RATE_LIMIT_GLOBAL_RPM": "1000",
            "RELAY_429_BACKOFF_MS": "0",
            "RELAY_BACKGROUND_TASKS_ENABLED": "true",
            "RELAY_DAILY_MODEL_CHECK_ENABLED": "false",
            "LOG_LEVEL": "INFO",
        }
        log_handle = python_log.open("w", encoding="utf-8")
        py_proc = subprocess.Popen(
            [sys.executable, "-m", "app"],
            cwd=str(output),
            env=env,
            stdout=log_handle,
            stderr=subprocess.STDOUT,
        )
        new_base = f"http://127.0.0.1:{python_port}"
        try:
            with httpx.Client(base_url=new_base, timeout=30.0, trust_env=False) as client:
                _wait_ready(client, py_proc)
                started_pid = client.get("/actuator/info").json()["runtime"]["pid"]
                mark("new_service_started", {"pid": started_pid, "port": python_port})
                headers = {"x-relay-api-key": old_key}
                health = client.get("/actuator/health")
                info = client.get("/actuator/info").json()
                unauth = client.get("/v1/models")
                login = client.post(
                    "/v1/auth/login", json={"username": "admin", "password": password}
                )
                admin_models = client.get("/v1/admin/models", headers=headers)
                models_refresh = client.post("/v1/models/refresh", headers=headers)
                checks["health_up"] = (
                    health.status_code == 200 and health.json().get("status") == "UP"
                )
                checks["build_version"] = bool((info.get("build") or {}).get("version"))
                checks["unauthenticated_rejected"] = unauth.status_code == 401
                checks["legacy_password_login"] = login.status_code == 200
                checks["legacy_api_key_auth"] = admin_models.status_code == 200
                checks["models_refresh"] = models_refresh.status_code == 200
                for model_id, priority in (
                    ("z-ai/cut-a:free", 0),
                    ("z-ai/cut-b:free", 1),
                    ("z-ai/cut-c:free", 2),
                ):
                    response = client.put(
                        "/v1/admin/models/priority",
                        headers=headers,
                        json={"modelId": model_id, "priority": priority},
                    )
                    if response.status_code != 200:
                        raise RuntimeError(f"priority update failed for {model_id}")
                mark("preflight_checks", {"checks": checks})

                switch_chat = _chat(
                    client,
                    headers,
                    {
                        "model": "auto",
                        "max_tokens": 16,
                        "messages": [{"role": "user", "content": "switch drill"}],
                    },
                )
                switch_body = switch_chat.json() if switch_chat.status_code == 200 else {}
                switch_payload = switch_body.get("x_relay") or {}
                switches_list = client.get("/v1/switches", headers=headers)
                switch_items = switches_list.json() if switches_list.status_code == 200 else []
                smoke["switch"] = {
                    "status": switch_chat.status_code,
                    "modelUsed": switch_payload.get("model_used"),
                    "switched": bool(switch_payload.get("switched")),
                    "switchRecords": len(switch_items) if isinstance(switch_items, list) else 0,
                }
                checks["switch_403_429_to_success"] = (
                    switch_chat.status_code == 200
                    and smoke["switch"]["switched"] is True
                    and smoke["switch"]["modelUsed"] == "z-ai/cut-c:free"
                    and smoke["switch"]["switchRecords"] >= 1
                )

                normal = _chat(
                    client,
                    headers,
                    {
                        "model": "auto",
                        "max_tokens": 16,
                        "messages": [{"role": "user", "content": "Reply with pong"}],
                    },
                )
                normal_body = normal.json() if normal.status_code == 200 else {}
                session_id = (normal_body.get("x_relay") or {}).get("session_id")
                normal_text = ""
                choices = normal_body.get("choices") if isinstance(normal_body, dict) else None
                if isinstance(choices, list) and choices and isinstance(choices[0], dict):
                    message = choices[0].get("message") or {}
                    normal_text = str(message.get("content") or "")
                smoke["nonStream"] = {
                    "status": normal.status_code,
                    "model": normal_body.get("model"),
                    "content": normal_text[:40],
                    "sessionIdPresent": bool(session_id),
                }
                checks["non_stream_chat"] = (
                    normal.status_code == 200
                    and bool(normal_text)
                    and bool(session_id)
                    and isinstance((normal_body.get("x_relay") or {}).get("quota_used"), int)
                )

                stream_resp = _chat(
                    client,
                    headers,
                    {
                        "model": "auto",
                        "stream": True,
                        "max_tokens": 16,
                        "messages": [{"role": "user", "content": "stream drill"}],
                    },
                )
                stream_text = stream_resp.text
                data_lines = [line for line in stream_text.splitlines() if line.startswith("data:")]
                smoke["stream"] = {
                    "status": stream_resp.status_code,
                    "contentType": stream_resp.headers.get("content-type", ""),
                    "dataEvents": len(data_lines),
                    "hasDone": "[DONE]" in stream_text,
                }
                checks["stream_sse_done"] = (
                    stream_resp.status_code == 200
                    and "text/event-stream" in stream_resp.headers.get("content-type", "")
                    and "[DONE]" in stream_text
                    and len(data_lines) >= 2
                )

                if session_id:
                    cont = _chat(
                        client,
                        headers,
                        {
                            "model": "auto",
                            "max_tokens": 16,
                            "session_id": session_id,
                            "messages": [{"role": "user", "content": "follow up"}],
                        },
                    )
                    cont_body = cont.json() if cont.status_code == 200 else {}
                    cont_sid = (cont_body.get("x_relay") or {}).get("session_id")
                    session_detail = client.get(f"/v1/sessions/{session_id}", headers=headers)
                    detail_body = session_detail.json() if session_detail.status_code == 200 else {}
                    smoke["continuation"] = {
                        "status": cont.status_code,
                        "sameSession": cont_sid == session_id,
                        "messageCount": len(detail_body.get("messages") or []),
                    }
                checks["session_continuation"] = bool(
                    session_id
                    and smoke.get("continuation", {}).get("status") == 200
                    and smoke["continuation"].get("sameSession")
                    and smoke["continuation"].get("messageCount", 0) >= 4
                )

                archived = client.get("/v1/admin/sessions/archived", headers=headers).json()
                archived_total = int(archived.get("totalElements") or 0)
                restore_status = None
                active_read_status = None
                restored_session_id = None
                if archived_total > 0:
                    sample = next(
                        (
                            item
                            for item in archived.get("items", [])
                            if item.get("id") == "s-java-archived-1"
                        ),
                        archived["items"][0],
                    )
                    restored_session_id = sample["id"]
                    restore = client.post(
                        f"/v1/admin/sessions/archived/{restored_session_id}/restore",
                        headers=headers,
                    )
                    restore_status = restore.status_code
                    active_read_status = client.get(
                        f"/v1/sessions/{restored_session_id}", headers=headers
                    ).status_code
                smoke["archivedSession"] = {
                    "archivedTotal": archived_total,
                    "restoredId": restored_session_id,
                    "restoreStatus": restore_status,
                    "activeReadStatus": active_read_status,
                }
                checks["archived_session_restore"] = (
                    archived_total >= 1 and restore_status == 200 and active_read_status == 200
                )

                backup_resp = client.get("/v1/admin/backup/sqlite", headers=headers)
                backup_path = output / "backups" / "new-pre-rollback.db"
                backup_path.write_bytes(backup_resp.content)
                backup_integrity = (
                    _sqlite_integrity(backup_path) if backup_resp.status_code == 200 else "missing"
                )
                snapshot = client.post("/v1/admin/governance/snapshots", headers=headers)
                snapshot_body = snapshot.json() if snapshot.status_code == 200 else {}
                mark("smoke_complete", {"checks": checks, "smoke": smoke})
                checks["online_backup_integrity"] = (
                    backup_resp.status_code == 200 and backup_integrity == "ok"
                )
                checks["governance_snapshot"] = (
                    snapshot.status_code == 200 and snapshot_body.get("archiveStatus") == "ARCHIVED"
                )

                rss_before = client.get("/actuator/info").json()["runtime"].get("rssMb")
                latencies: list[float] = []
                failures = 0
                for index in range(max(1, observation_requests)):
                    payload = {
                        "model": "auto",
                        "max_tokens": 16,
                        "stream": index % 3 == 2,
                        "messages": [{"role": "user", "content": f"observe {index}"}],
                    }
                    t0 = time.perf_counter()
                    response = _chat(client, headers, payload)
                    latencies.append((time.perf_counter() - t0) * 1000)
                    if response.status_code != 200:
                        failures += 1
                    if interval_ms > 0:
                        time.sleep(interval_ms / 1000)
                rss_after = client.get("/actuator/info").json()["runtime"].get("rssMb")
                promo = client.get("/actuator/prometheus").text
                info_after = client.get("/actuator/info").json()["runtime"]
                ordered = sorted(latencies)
                p95 = ordered[max(0, int(round(0.95 * (len(ordered) - 1))))]
                avg = statistics.mean(latencies) if latencies else 0.0
                observation = {
                    "requests": observation_requests,
                    "failures": failures,
                    "avgLatencyMs": round(avg, 2),
                    "p95LatencyMs": round(p95, 2),
                    "maxLatencyMs": round(max(latencies) if latencies else 0.0, 2),
                    "rssBeforeMb": rss_before,
                    "rssAfterMb": rss_after,
                    "rssDeltaMb": round(
                        (float(rss_after) - float(rss_before))
                        if rss_before is not None and rss_after is not None
                        else 0.0,
                        2,
                    ),
                    "samePid": info_after.get("pid") == started_pid,
                    "uptimeSeconds": info_after.get("uptimeSeconds"),
                    "prometheusChatTrue": 'relay_chat_requests_total{result="true"}' in promo,
                    "prometheusUpstreamAttempts": "relay_upstream_attempts_total" in promo,
                }
                locks_conn = sqlite3.connect(new_db)
                try:
                    observation["relayLocksResidual"] = int(
                        locks_conn.execute("SELECT COUNT(*) FROM relay_locks").fetchone()[0]
                    )
                finally:
                    locks_conn.close()
                checks["observation_zero_failures"] = failures == 0 and observation["samePid"]
                checks["observation_memory_bounded"] = abs(float(observation["rssDeltaMb"])) <= 50.0
                checks["observation_locks_clean"] = observation["relayLocksResidual"] == 0
                mark("observation_window", observation)
        finally:
            new_stop_seconds = _stop_process(py_proc)
            log_handle.close()

        # 新版停服后保存增量备份，旧库必须保持不变
        rollback_dir = output / "rollback"
        rollback_dir.mkdir(parents=True, exist_ok=True)
        new_data_backup = rollback_dir / "new-data-after-switch.db"
        try:
            _sqlite_checkpoint(new_db)
        except sqlite3.Error:
            pass
        _sqlite_backup(new_db, new_data_backup)
        new_backup_integrity = _sqlite_integrity(new_data_backup)
        old_after_hash = _sha256_file(old_db)
        old_integrity = _sqlite_integrity(old_db)
        old_counts_after = {table: _sqlite_count(old_db, table) for table in old_baseline_counts}
        rollback_started = time.perf_counter()

        # ---- 4) 真实回滚：用旧库备份副本重新启动旧 Java 服务
        restored_old = rollback_dir / "old-restored.db"
        shutil.copy2(pre_cutover_backup, restored_old)
        restored_hash = _sha256_file(restored_old)
        mock_state.set_failures({})
        rollback_java_port = _free_port()
        rollback_base = f"http://127.0.0.1:{rollback_java_port}"
        rollback_log = output / "rollback-java.log"
        rollback_proc: subprocess.Popen | None = None
        rollback_handle: Any = None
        rollback_checks: dict[str, Any] = {}
        try:
            rollback_proc, rollback_handle = _start_java_service(
                java_bin,
                jar_path,
                cwd=output,
                port=rollback_java_port,
                db_path=restored_old,
                data_dir=rollback_dir / "restored-data",
                archive_dir=rollback_dir / "restored-archives",
                mock_port=mock_port,
                log_path=rollback_log,
            )
            with httpx.Client(base_url=rollback_base, timeout=30.0, trust_env=False) as old_client:
                _wait_java_ready(old_client, rollback_proc)
                rollback_checks["old_service_healthy"] = True
                rb_login = old_client.post(
                    "/v1/auth/login", json={"username": "admin", "password": password}
                )
                rollback_checks["old_login"] = rb_login.status_code == 200
                rb_models = old_client.get("/v1/admin/models", headers={"x-relay-api-key": old_key})
                rollback_checks["old_key_auth"] = rb_models.status_code == 200
                rb_chat = old_client.post(
                    "/v1/chat/completions",
                    headers={"x-relay-api-key": old_key},
                    json={
                        "model": "z-ai/cut-c:free",
                        "max_tokens": 16,
                        "messages": [{"role": "user", "content": "rollback check"}],
                    },
                )
                rollback_checks["old_chat"] = rb_chat.status_code == 200
                rb_stream = old_client.post(
                    "/v1/chat/completions",
                    headers={"x-relay-api-key": old_key},
                    json={
                        "model": "z-ai/cut-c:free",
                        "stream": True,
                        "max_tokens": 16,
                        "messages": [{"role": "user", "content": "rollback stream"}],
                    },
                )
                rollback_checks["old_stream_done"] = (
                    rb_stream.status_code == 200 and "[DONE]" in rb_stream.text
                )
        finally:
            rollback_stop_seconds = _stop_process(rollback_proc)
            if rollback_handle is not None:
                rollback_handle.close()
        rollback_ready_seconds = round(time.perf_counter() - rollback_started, 2)
        checks["rollback_old_service_restarted_from_backup"] = bool(
            rollback_checks.get("old_service_healthy")
        )
        checks["rollback_old_login"] = bool(rollback_checks.get("old_login"))
        checks["rollback_old_key_auth"] = bool(rollback_checks.get("old_key_auth"))
        checks["rollback_old_chat"] = bool(
            rollback_checks.get("old_chat") and rollback_checks.get("old_stream_done")
        )
        rollback = {
            "newServiceStopSeconds": new_stop_seconds,
            "newDataBackup": {
                "path": str(new_data_backup),
                "sha256": _sha256_file(new_data_backup),
                "integrity": new_backup_integrity,
                "bytes": new_data_backup.stat().st_size,
            },
            "oldDatabase": {
                "baselineSha256": old_baseline_hash,
                "afterSha256": old_after_hash,
                "unchanged": old_after_hash == old_baseline_hash,
                "integrity": old_integrity,
                "baselineCounts": old_baseline_counts,
                "afterCounts": old_counts_after,
                "countsUnchanged": old_counts_after == old_baseline_counts,
                "restoredCopySha256": restored_hash,
                "restoredCopyMatches": restored_hash == old_baseline_hash,
                "oldServiceRuntimeAvailable": True,
                "restartedFromBackup": True,
                "restartChecks": rollback_checks,
                "restartStopSeconds": rollback_stop_seconds,
            },
            "rollbackReadySeconds": rollback_ready_seconds,
            "passed": (
                old_after_hash == old_baseline_hash
                and old_integrity == "ok"
                and old_counts_after == old_baseline_counts
                and restored_hash == old_baseline_hash
                and new_backup_integrity == "ok"
                and all(rollback_checks.values())
            ),
        }
        mark("rollback_complete", rollback)
    finally:
        if java_proc is not None:
            _stop_process(java_proc)
        if java_handle is not None:
            java_handle.close()
        mock_server.shutdown()
        mock_server.server_close()

    failed_checks = [name for name, value in checks.items() if not value]
    report = {
        "format": "workbuddy-relay-cutover-drill",
        "formatVersion": 1,
        "mode": "legacy-java",
        "generatedAt": _now_iso(),
        "durationSeconds": round(time.perf_counter() - started_monotonic, 2),
        "legacyJava": java_summary,
        "cutover": {
            "sourceKind": "real-legacy-java-sqlite",
            "targetKind": "sqlite-production-mode",
            "exportTables": sum(1 for item in manifest["tables"].values() if item["present"]),
            "etlPassed": etl_report["passed"],
            "etlTables": [
                {
                    "table": item["table"],
                    "status": item["status"],
                    "sourceRows": item["sourceRows"],
                    "targetRows": item["targetRows"],
                }
                for item in etl_report["tables"]
                if item["status"] == "imported"
            ],
        },
        "checks": checks,
        "smoke": smoke,
        "observation": observation,
        "rollback": rollback,
        "timeline": timeline,
        "failedChecks": failed_checks,
        "passed": not failed_checks and bool(rollback["passed"]),
    }
    (output / "report.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    return report


def main() -> int:
    parser = argparse.ArgumentParser(
        description="WP-7 切换与回滚自动化演练（本地生产模式 + 模拟上游）"
    )
    parser.add_argument(
        "--output",
        default=str(Path.home() / ".relay-cutover-drill"),
        help="演练输出目录（默认用户目录下临时目录）",
    )
    parser.add_argument("--requests", type=int, default=8, help="观察窗口请求数")
    parser.add_argument("--interval-ms", type=int, default=40, help="观察窗口请求间隔毫秒")
    parser.add_argument("--cleanup", action="store_true", help="仅保留 report.json")
    parser.add_argument(
        "--java-jar",
        default="",
        help="可选：旧 Java 服务可执行 jar；提供后启用真实旧服务切换/回滚演练",
    )
    parser.add_argument("--java-bin", default="java", help="java 可执行文件路径")
    args = parser.parse_args()
    try:
        if args.java_jar.strip():
            report = run_java_drill(
                Path(args.output),
                java_bin=args.java_bin,
                java_jar=args.java_jar.strip(),
                observation_requests=args.requests,
                interval_ms=args.interval_ms,
            )
        else:
            report = run_drill(
                Path(args.output),
                observation_requests=args.requests,
                interval_ms=args.interval_ms,
                keep_files=not args.cleanup,
            )
    except Exception as exc:  # pragma: no cover - CLI error path
        print(f"cutover drill failed: {exc}", file=sys.stderr)
        return 1
    summary = {
        "passed": report["passed"],
        "failedChecks": report["failedChecks"],
        "durationSeconds": report["durationSeconds"],
        "observation": report["observation"],
        "rollbackPassed": report["rollback"]["passed"],
        "rollbackReadySeconds": report["rollback"]["rollbackReadySeconds"],
        "report": str(Path(args.output).resolve() / "report.json"),
    }
    print(json.dumps(summary, ensure_ascii=False))
    return 0 if report["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
