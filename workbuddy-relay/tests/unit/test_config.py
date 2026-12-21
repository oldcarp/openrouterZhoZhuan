from __future__ import annotations

import pytest
from pydantic import ValidationError

from app.config import ConfigurationError, Settings


def test_production_guard_rejects_missing_secret_and_unsafe_defaults() -> None:
    invalid = Settings(
        runtime_mode="production",
        openrouter_api_key="",
        relay_admin_username="admin",
        database_url="postgresql://relay:secret@db.example.test/relay",
    )
    with pytest.raises(ConfigurationError, match="OPENROUTER_API_KEY"):
        invalid.validate_production()

    invalid = Settings(
        runtime_mode="production",
        openrouter_api_key="sk-or-v1-real-key",
        relay_admin_username="admin",
        database_url="postgresql://relay:secret@db.example.test/relay",
        relay_compat_anonymous_loopback=True,
    )
    with pytest.raises(ConfigurationError, match="ANONYMOUS_LOOPBACK"):
        invalid.validate_production()

    invalid = Settings(
        runtime_mode="production",
        openrouter_api_key="sk-or-v1-real-key",
        relay_admin_username="admin",
        database_url="postgresql://relay:secret@db.example.test/relay",
        relay_governance_archive_mode="none",
    )
    with pytest.raises(ConfigurationError, match="ARCHIVE_MODE"):
        invalid.validate_production()


def test_production_guard_accepts_complete_configuration() -> None:
    settings = Settings(
        runtime_mode="production",
        openrouter_api_key="sk-or-v1-real-key",
        relay_admin_username="relay-admin",
        database_url="postgresql://relay:secret@db.example.test/relay",
        relay_compat_anonymous_loopback=False,
        relay_governance_archive_mode="local",
    )
    settings.validate_production()


def test_production_sqlite_requires_explicit_opt_in(tmp_path) -> None:
    settings = Settings(
        runtime_mode="production",
        openrouter_api_key="sk-or-v1-real-key",
        relay_admin_username="relay-admin",
        data_dir=tmp_path,
    )
    with pytest.raises(ConfigurationError, match="DATABASE_URL"):
        settings.validate_production()
    settings.relay_allow_sqlite_production = True
    settings.validate_production()


def test_sqlalchemy_url_normalizes_postgres_prefixes() -> None:
    assert (
        Settings(database_url="postgres://u:p@host/db")
        .sqlalchemy_url()
        .startswith("postgresql+psycopg://")
    )
    assert (
        Settings(database_url="postgresql://u:p@host/db")
        .sqlalchemy_url()
        .startswith("postgresql+psycopg://")
    )


def test_runtime_limits_reject_invalid_values() -> None:
    with pytest.raises(ValidationError):
        Settings(relay_upstream_max_concurrency=0)
    with pytest.raises(ValidationError):
        Settings(relay_upstream_queue_wait_ms=-1)
    with pytest.raises(ValidationError):
        Settings(relay_session_archive_batch_size=0)


def test_production_guard_failure_matrix(tmp_path) -> None:
    base = {
        "runtime_mode": "production",
        "openrouter_api_key": "sk-or-v1-real-key",
        "relay_admin_username": "relay-admin",
        "data_dir": tmp_path,
        "relay_allow_sqlite_production": True,
        "relay_compat_anonymous_loopback": False,
        "relay_governance_archive_mode": "local",
    }
    cases = [
        ({"openrouter_api_key": ""}, "OPENROUTER_API_KEY"),
        ({"openrouter_api_key": "replace-with-openrouter-key"}, "OPENROUTER_API_KEY"),
        ({"relay_admin_username": ""}, "RELAY_ADMIN_USERNAME"),
        ({"relay_admin_username": "your-admin"}, "RELAY_ADMIN_USERNAME"),
        ({"relay_allow_sqlite_production": False}, "DATABASE_URL"),
        ({"relay_compat_anonymous_loopback": True}, "ANONYMOUS_LOOPBACK"),
        ({"relay_governance_archive_mode": "none"}, "ARCHIVE_MODE"),
        (
            {"relay_governance_archive_mode": "s3", "governance_s3_endpoint": ""},
            "GOVERNANCE_S3_ENDPOINT",
        ),
        (
            {
                "relay_governance_archive_mode": "s3",
                "governance_s3_endpoint": "https://s3.example.test",
            },
            "GOVERNANCE_S3_BUCKET",
        ),
        (
            {
                "relay_governance_archive_mode": "s3",
                "governance_s3_endpoint": "https://s3.example.test",
                "governance_s3_bucket": "relay-archive",
            },
            "GOVERNANCE_S3_ACCESS_KEY",
        ),
        (
            {
                "relay_governance_archive_mode": "s3",
                "governance_s3_endpoint": "https://s3.example.test",
                "governance_s3_bucket": "relay-archive",
                "governance_s3_access_key": "access-key",
            },
            "GOVERNANCE_S3_SECRET_KEY",
        ),
    ]
    for overrides, expected in cases:
        settings = Settings(**{**base, **overrides})
        with pytest.raises(ConfigurationError, match=expected):
            settings.validate_production()

    s3_ready = Settings(
        **{
            **base,
            "relay_governance_archive_mode": "s3",
            "governance_s3_endpoint": "https://s3.example.test",
            "governance_s3_bucket": "relay-archive",
            "governance_s3_access_key": "access-key",
            "governance_s3_secret_key": "secret-key",
        }
    )
    s3_ready.validate_production()


def test_port_rejects_invalid_values() -> None:
    with pytest.raises(ValidationError):
        Settings(port=0)
    with pytest.raises(ValidationError):
        Settings(port=70000)


def test_relay_runtime_mode_env_activates_production_guard(monkeypatch, tmp_path) -> None:
    """回归：RELAY_RUNTIME_MODE 曾被忽略（字段名只匹配 RUNTIME_MODE），导致生产守卫被跳过。"""
    monkeypatch.setenv("RELAY_RUNTIME_MODE", "production")
    settings = Settings(
        _env_file=None,
        openrouter_api_key="",
        relay_admin_username="admin",
        data_dir=tmp_path,
    )
    assert settings.runtime_mode == "production"
    with pytest.raises(ConfigurationError, match="OPENROUTER_API_KEY"):
        settings.validate_production()

    monkeypatch.delenv("RELAY_RUNTIME_MODE")
    monkeypatch.setenv("RUNTIME_MODE", "production")
    assert Settings(_env_file=None).runtime_mode == "production"
