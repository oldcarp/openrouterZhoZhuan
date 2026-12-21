from __future__ import annotations

import sqlite3

from sqlalchemy import text

from tests.conftest import auth_headers, register_user


def test_password_change_flow(client_factory) -> None:
    client, _, _ = client_factory()
    token = register_user(client, "admin")
    user_token = register_user(client, "alice", password="password123")
    headers = auth_headers(user_token)

    anonymous = client.post(
        "/v1/auth/password",
        json={"oldPassword": "password123", "newPassword": "newpassword456"},
    )
    assert anonymous.status_code == 401

    wrong = client.post(
        "/v1/auth/password",
        headers=headers,
        json={"oldPassword": "wrong-pass", "newPassword": "newpassword456"},
    )
    assert wrong.status_code == 400

    short = client.post(
        "/v1/auth/password",
        headers=headers,
        json={"oldPassword": "password123", "newPassword": "short"},
    )
    assert short.status_code in (400, 422)

    too_long = client.post(
        "/v1/auth/password",
        headers=headers,
        json={"oldPassword": "password123", "newPassword": "x" * 80},
    )
    assert too_long.status_code == 400

    changed = client.post(
        "/v1/auth/password",
        headers=headers,
        json={"oldPassword": "password123", "newPassword": "newpassword456"},
    )
    assert changed.status_code == 200
    assert changed.json() == {"changed": True}

    old_login = client.post(
        "/v1/auth/login", json={"username": "alice", "password": "password123"}
    )
    assert old_login.status_code == 401
    new_login = client.post(
        "/v1/auth/login", json={"username": "alice", "password": "newpassword456"}
    )
    assert new_login.status_code == 200

    with client.app.state.services.database.engine.connect() as conn:
        actions = [
            row[0]
            for row in conn.execute(text("SELECT action FROM management_audit")).fetchall()
        ]
    assert "user.password.change" in actions

    # 管理员登录仍正常（密码未被误改）
    assert auth_headers(token)
    assert (
        client.post("/v1/auth/login", json={"username": "admin", "password": "password123"})
        .status_code
        == 200
    )


def test_admin_sqlite_backup_download(client_factory, tmp_path) -> None:
    client, _, _ = client_factory()
    admin = register_user(client, "admin")
    normal = register_user(client, "bob")

    assert client.get("/v1/admin/backup/sqlite").status_code == 401
    assert (
        client.get("/v1/admin/backup/sqlite", headers=auth_headers(normal)).status_code == 403
    )

    response = client.get("/v1/admin/backup/sqlite", headers=auth_headers(admin))
    assert response.status_code == 200
    assert response.headers["content-type"].startswith("application/octet-stream")
    assert "attachment" in response.headers.get("content-disposition", "")
    assert response.content[:16] == b"SQLite format 3\x00"

    restored = tmp_path / "pulled-backup.db"
    restored.write_bytes(response.content)
    conn = sqlite3.connect(str(restored))
    try:
        users = conn.execute("SELECT COUNT(*) FROM users").fetchone()[0]
        versions = [
            row[0] for row in conn.execute("SELECT version FROM schema_migrations ORDER BY version")
        ]
        integrity = conn.execute("PRAGMA integrity_check").fetchone()[0]
        api_keys = conn.execute("SELECT COUNT(*) FROM api_keys").fetchone()[0]
    finally:
        conn.close()
    assert users == 2
    assert api_keys == 2
    assert versions == [
        "0001_initial",
        "0002_wp1_indexes",
        "0003_wp1_health_probe_timestamp",
        "0004_wp1_operations_metrics",
        "0005_wp3_policies_scheduling",
        "0006_wp4_governance",
            "0007_wp5_calibration",
    ]
    assert str(integrity).lower() == "ok"

    with client.app.state.services.database.engine.connect() as db:
        actions = [
            row[0]
            for row in db.execute(text("SELECT action FROM management_audit")).fetchall()
        ]
    assert "backup.download" in actions
