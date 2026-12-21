from __future__ import annotations

import shutil
import sqlite3
import subprocess
import sys
from pathlib import Path

from fastapi.testclient import TestClient

from app.main import create_app
from tests.conftest import FakeProvider, make_settings, register_user

REPO_ROOT = Path(__file__).resolve().parents[2]


def test_sqlite_online_backup_and_restore_preserves_users(tmp_path) -> None:
    data_dir = tmp_path / "live"
    settings = make_settings(data_dir)
    app = create_app(settings, provider=FakeProvider())
    with TestClient(app) as client:
        register_user(client, "backup-user")
        source_path = data_dir / "relay.db"
        backup_path = tmp_path / "relay-backup.db"
        source = sqlite3.connect(source_path)
        target = sqlite3.connect(backup_path)
        try:
            source.backup(target)
            integrity = target.execute("PRAGMA integrity_check").fetchone()[0]
            users = target.execute("SELECT count(*) FROM users").fetchone()[0]
        finally:
            target.close()
            source.close()
        assert integrity == "ok"
        assert users == 1

    restore_dir = tmp_path / "restored"
    restore_dir.mkdir()
    shutil.copy2(backup_path, restore_dir / "relay.db")
    restored_app = create_app(make_settings(restore_dir), provider=FakeProvider())
    with TestClient(restored_app) as client:
        login = client.post(
            "/v1/auth/login",
            json={"username": "backup-user", "password": "password123"},
        )
        assert login.status_code == 200
        assert login.json()["username"] == "backup-user"


def test_backup_and_restore_cli_scripts(tmp_path) -> None:
    data_dir = tmp_path / "live"
    app = create_app(make_settings(data_dir), provider=FakeProvider())
    with TestClient(app) as client:
        register_user(client, "cli-user")
    backups_dir = tmp_path / "backups"
    backup_run = subprocess.run(
        [
            sys.executable,
            str(REPO_ROOT / "scripts" / "backup_sqlite.py"),
            "--source",
            str(data_dir / "relay.db"),
            "--output-dir",
            str(backups_dir),
            "--keep",
            "2",
        ],
        capture_output=True,
        text=True,
        timeout=30,
    )
    assert backup_run.returncode == 0, backup_run.stderr
    backups = list(backups_dir.glob("relay-sqlite-*.db"))
    assert len(backups) == 1

    restored_dir = tmp_path / "restored-cli"
    refused = subprocess.run(
        [
            sys.executable,
            str(REPO_ROOT / "scripts" / "restore_sqlite.py"),
            "--backup",
            str(backups[0]),
            "--target",
            str(restored_dir / "relay.db"),
        ],
        capture_output=True,
        text=True,
        timeout=30,
    )
    assert refused.returncode == 1
    assert "--yes" in refused.stderr

    restore_run = subprocess.run(
        [
            sys.executable,
            str(REPO_ROOT / "scripts" / "restore_sqlite.py"),
            "--backup",
            str(backups[0]),
            "--target",
            str(restored_dir / "relay.db"),
            "--yes",
        ],
        capture_output=True,
        text=True,
        timeout=30,
    )
    assert restore_run.returncode == 0, restore_run.stderr
    restored_app = create_app(make_settings(restored_dir), provider=FakeProvider())
    with TestClient(restored_app) as client:
        login = client.post(
            "/v1/auth/login",
            json={"username": "cli-user", "password": "password123"},
        )
        assert login.status_code == 200
