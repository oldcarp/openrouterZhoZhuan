from __future__ import annotations

import json
import subprocess
import sys
from pathlib import Path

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
