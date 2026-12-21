from __future__ import annotations

import json
import os
import subprocess
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]


def test_cutover_and_rollback_drill(tmp_path: Path) -> None:
    out = tmp_path / "drill"
    script = ROOT / "scripts" / "cutover_drill.py"
    result = subprocess.run(
        [
            sys.executable,
            str(script),
            "--output",
            str(out),
            "--requests",
            "3",
            "--interval-ms",
            "0",
        ],
        capture_output=True,
        text=True,
        cwd=str(ROOT),
        check=False,
        timeout=90,
    )
    assert result.returncode == 0, result.stderr
    summary = json.loads(result.stdout.strip().splitlines()[-1])
    assert summary["passed"] is True
    assert summary["failedChecks"] == []
    assert summary["rollbackPassed"] is True
    report_path = out / "report.json"
    report = json.loads(report_path.read_text(encoding="utf-8"))
    assert report["format"] == "workbuddy-relay-cutover-drill"
    checks = report["checks"]
    for name in (
        "health_up",
        "build_version",
        "unauthenticated_rejected",
        "legacy_password_login",
        "legacy_api_key_auth",
        "models_refresh",
        "switch_403_429_to_success",
        "non_stream_chat",
        "stream_sse_done",
        "session_continuation",
        "archived_session_restore",
        "online_backup_integrity",
        "governance_snapshot",
        "observation_zero_failures",
        "observation_locks_clean",
        "observation_memory_bounded",
    ):
        assert checks[name] is True, name
    assert report["cutover"]["etlPassed"] is True
    assert len(report["cutover"]["etlTables"]) == 8
    observation = report["observation"]
    assert observation["failures"] == 0
    assert observation["samePid"] is True
    assert observation["relayLocksResidual"] == 0
    rollback = report["rollback"]
    assert rollback["passed"] is True
    assert rollback["oldDatabase"]["unchanged"] is True
    assert rollback["oldDatabase"]["countsUnchanged"] is True
    assert rollback["oldDatabase"]["restoredCopyMatches"] is True
    assert rollback["newDataBackup"]["integrity"] == "ok"
    assert rollback["oldDatabase"]["oldServiceRuntimeAvailable"] is False
    # 演练记录不包含生成的旧用户口令或明文 API Key
    rendered = report_path.read_text(encoding="utf-8")
    assert "Drill-" not in rendered
    assert "ork_drill_" not in rendered


LEGACY_JAR = os.environ.get("RELAY_LEGACY_JAR", "").strip()
JAVA_BIN = os.environ.get("RELAY_JAVA_BIN", "").strip()


@pytest.mark.skipif(
    not (LEGACY_JAR and JAVA_BIN and Path(LEGACY_JAR).is_file() and Path(JAVA_BIN).is_file()),
    reason="未配置 RELAY_LEGACY_JAR / RELAY_JAVA_BIN（真实旧 Java 服务演练）",
)
def test_real_java_cutover_and_rollback_drill(tmp_path: Path) -> None:
    out = tmp_path / "java-drill"
    script = ROOT / "scripts" / "cutover_drill.py"
    result = subprocess.run(
        [
            sys.executable,
            str(script),
            "--output",
            str(out),
            "--requests",
            "2",
            "--interval-ms",
            "0",
            "--java-jar",
            LEGACY_JAR,
            "--java-bin",
            JAVA_BIN,
        ],
        capture_output=True,
        text=True,
        cwd=str(ROOT),
        check=False,
        timeout=180,
    )
    assert result.returncode == 0, result.stderr + result.stdout[-500:]
    summary = json.loads(result.stdout.strip().splitlines()[-1])
    assert summary["passed"] is True
    assert summary["rollbackPassed"] is True
    report = json.loads((out / "report.json").read_text(encoding="utf-8"))
    assert report["mode"] == "legacy-java"
    checks = report["checks"]
    for name in (
        "old_service_started",
        "old_service_register_and_key",
        "old_service_model_refresh",
        "old_service_create_key_audit",
        "old_service_non_stream",
        "old_service_stream",
        "legacy_password_login",
        "legacy_api_key_auth",
        "switch_403_429_to_success",
        "non_stream_chat",
        "stream_sse_done",
        "session_continuation",
        "archived_session_restore",
        "online_backup_integrity",
        "rollback_old_service_restarted_from_backup",
        "rollback_old_login",
        "rollback_old_key_auth",
        "rollback_old_chat",
    ):
        assert checks[name] is True, name
    rollback = report["rollback"]
    assert rollback["passed"] is True
    assert rollback["oldDatabase"]["unchanged"] is True
    assert rollback["oldDatabase"]["restoredCopyMatches"] is True
    assert rollback["oldDatabase"]["oldServiceRuntimeAvailable"] is True
    assert rollback["oldDatabase"]["restartedFromBackup"] is True
    restart_checks = rollback["oldDatabase"]["restartChecks"]
    assert restart_checks["old_service_healthy"] is True
    assert restart_checks["old_login"] is True
    assert restart_checks["old_key_auth"] is True
    assert restart_checks["old_chat"] is True
    assert restart_checks["old_stream_done"] is True
    rendered = (out / "report.json").read_text(encoding="utf-8")
    assert "Drill-" not in rendered
